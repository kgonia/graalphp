package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.ErrorLevels;

import java.io.OutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** All mutable execution and linkage state belongs to this request. */
public final class B1RequestContext {
    private static final pl.codeloom.php.ir.IrUnit.Operator[] OPERATORS = pl.codeloom.php.ir.IrUnit.Operator.values();
    private final Map<String, String> foldedNames = new HashMap<>();
    /** Folded names, cached per request. Not interned: runtime names are compared with equals. */
    public String folded(String name) { return foldedNames.computeIfAbsent(name, pl.codeloom.php.ir.AsciiCase::lower); }
    private int emitted;
    public int lintedClasses() { return emitted; }
    private int largestMethod, outlineHelpers;
    public int largestMethod() { return largestMethod; }
    public int outlineHelpers() { return outlineHelpers; }
    public void linked(int count,int helpers,int max) {
        emitted += count; outlineHelpers += helpers; largestMethod = Math.max(largestMethod,max);
    }
    private final OutputStream output;
    private final boolean displayErrors;
    final Map<String, B1Callable> functions = new HashMap<>();
    private final Map<String, B1Callable> files = new HashMap<>();
    final Map<String, ClassDef> classes = new HashMap<>();
    LinkedHashMap<String, B1Ref> globals = new LinkedHashMap<>();
    final B1CycleCollector cycles = new B1CycleCollector();
    public int gcRootCount() { return cycles.rootCount(); }
    public String describeGcRoots(int limit) { return cycles.describeRoots(limit); }
    public void setWorkingDirectory(String dir) {
        if (dir != null) builtins.core.files.currentDirectory = B1FileSystem.phpPath(dir);
    }
    public long collectCycles() { return cycles.collect(this); }

    Map<String,B1Ref> staticProperties = new LinkedHashMap<>();
    /** Per declaring class (folded), its static properties whose default is a constant expression not evaluated
     * yet: php-src evaluates them when it first updates the class's constants (zend_update_class_constants, on its
     * first instantiation or static property access), not when it declares the class. */
    Map<String,List<String>> pendingStatics = new HashMap<>();
    private boolean abortDestructors;
    boolean destructorsAborted() { return abortDestructors; }
    private final LinkedHashSet<B1Object> destructibles = new LinkedHashSet<>();
    /** Freed object handles, reused last-freed first (like php-src's objects_store free list). */
    private long[] freeObjectIds = new long[16];
    private int freeObjectCount;
    private long nextObjectId = 1;
    /** WeakMap / WeakReference registry keyed by live target object id (cleared on notifyDead / restore). */
    HashMap<Long, B1WeakClasses.WeakEntry> weakObjects;
    long acquireObjectId() { return freeObjectCount == 0 ? nextObjectId++ : freeObjectIds[--freeObjectCount]; }
    /** Fast inline path (<= 35 B, C2 MaxInlineSize) when no WeakMap/WeakReference is active and free list has room. */
    void releaseObjectId(long id) {
        int n = freeObjectCount;
        long[] ids = freeObjectIds;
        if (weakObjects == null && n < ids.length) {
            ids[n] = id;
            freeObjectCount = n + 1;
            return;
        }
        releaseObjectIdSlow(id);
    }
    private void releaseObjectIdSlow(long id) {
        try {
            if (weakObjects != null) B1WeakClasses.notifyDead(this, id);
        } finally {
            if (freeObjectCount == freeObjectIds.length) freeObjectIds = Arrays.copyOf(freeObjectIds, freeObjectCount * 2);
            freeObjectIds[freeObjectCount++] = id;
        }
    }
    /** Clears a caller's discard marker targeting fn on a frameless fast path (B1GetterCallable), returning true if discarded. */
    boolean clearDiscard(B1Callable fn) {
        B1Frame caller = current;
        return caller != null && caller.hasDiscard() && caller.takeDiscard(fn);
    }
    /** Transfers move/discard call flags from a wrapper callable to its delegate before invoking the delegate. */
    void forwardCallState(B1Callable from, B1Callable to) {
        if (moved == from) moved = to;
        B1Frame caller = current;
        if (caller != null && caller.takeDiscard(from)) caller.discardCallResult(to);
    }
    /** The innermost materialized PHP frame. Read it through {@link #frame()}: a deferred leaf call is above it. */
    private B1Frame current;

    // ------------------------------------------------------------------ leaf calls
    // A leaf function (B1BytecodeEmit.Leaf: no PHP calls, no references to its CVs, exact positional
    // arguments) starts without a frame. It records only itself, its current line and its parameters' values here.
    // Whatever needs the frame chain (a diagnostic, an error and its trace, a destructor or any other PHP call)
    // reads it through frame(), which first builds the leaf's frame exactly as an ordinary fast entry would have.
    /** The deferred leaf call, or null. Never two: a leaf calls no PHP code before its frame exists. */
    private B1Callable leaf;
    private int leafLine, leafArity;
    private Object leafA0, leafA1, leafA2;

    /** The current PHP frame (a deferred leaf call gets its frame first). */
    B1Frame frame() {
        if (leaf != null) materializeLeaf();
        return current;
    }
    /** Materializes a deferred leaf frame on demand (used by cold return-type coercion/error paths in Leaf). */
    public B1Frame ensureFrame() { return frame(); }
    private void materializeLeaf() {
        B1Callable fn = leaf;
        leaf = null;
        B1Frame f = enterFast(fn);
        f.materialized(leafLine, leafArity, leafA0, leafA1, leafA2);
        leafA0 = leafA1 = leafA2 = null;
    }
    /** A leaf call's entry. -1: this call takes the ordinary frame path (a frame-based caller's sends, a fiber).
     * Otherwise flags: 1 the caller moved its arguments, 2 the caller discards the result. */
    /** Fast entry for pure read-only leaf functions: checks entry conditions and stores args in one call. */
    public boolean enterLeaf(B1Callable fn, Object a0, Object a1, Object a2) {
        B1Frame caller = current;
        if (leaf != null || currentFiber != null || diagnosticsRunCode || moved == fn
                || (caller != null ? caller.hasOutgoing() || caller.hasDiscard() || caller.nextClosure != null : orphanClosure != null)) return false;
        leafLine = fn.declaredLine;
        leafArity = a2 != B1Callable.OMITTED ? 3 : a1 != B1Callable.OMITTED ? 2 : a0 != B1Callable.OMITTED ? 1 : 0;
        leafA0 = a0; leafA1 = a1; leafA2 = a2;
        leaf = fn;
        return true;
    }
    /** Fast exit for pure read-only leaf functions when the frame never materialized and nothing threw. */
    public boolean exitLeafPure(B1Callable fn) {
        if (leaf != fn) return false;
        leaf = null;
        leafA0 = leafA1 = leafA2 = null;
        return true;
    }
    public int enterLeaf(B1Callable fn) { return enterLeaf(fn, fn.arity()); }
    public int enterLeafVar(B1Callable fn, Object a0, Object a1, Object a2) {
        int arity = a2 != B1Callable.OMITTED ? 3 : a1 != B1Callable.OMITTED ? 2 : a0 != B1Callable.OMITTED ? 1 : 0;
        return enterLeaf(fn, arity);
    }
    public int enterLeaf(B1Callable fn, int arity) {
        B1Frame caller = current;
        // a caller-less call binding a closure (orphanClosure) takes the frame path, which binds it;
        // a diagnostic that can run PHP code (diagnosticsRunCode) takes the full frame path too.
        if (leaf != null || currentFiber != null || diagnosticsRunCode
                || (caller != null ? caller.hasOutgoing() || caller.nextClosure != null : orphanClosure != null)) return -1;
        int flags = 0;
        if (moved == fn) { moved = null; flags = 1; }
        if (caller != null && caller.takeDiscard(fn)) flags |= 2;
        leafLine = fn.declaredLine;
        leafArity = arity;
        leaf = fn;
        return flags;
    }
    /** Parameter i's entry value (its trace argument) of the leaf call being entered. */
    public void leafArgument(int i, Object value) {
        switch (i) { case 0 -> leafA0 = value; case 1 -> leafA1 = value; default -> leafA2 = value; }
    }
    /** A leaf call's parameter changed: its trace argument follows, wherever the call's state lives now. */
    public void leafMirror(Object value, int i, B1Callable fn) {
        if (leaf == fn) leafArgument(i, value);
        else current.mirror(i, value);
    }
    /** A leaf call's current line. */
    public void leafLine(int line, B1Callable fn) {
        if (leaf == fn) leafLine = line;
        else current.line = line;
    }
    /** The leaf call leaves: null when it never needed a frame (it is unlinked now), else its frame. */
    public B1Frame leafFrame(B1Callable fn) {
        if (leaf == fn) {
            leaf = null;
            leafA0 = leafA1 = leafA2 = null;
            return null;
        }
        return current;
    }
    /** The callee about to receive owned arguments (set by a moving caller, cleared by the callee's entry). */
    public B1Callable moved;
    /** Extra string-keyed arguments from argument unpacking for a variadic callee or __call/__callStatic. */
    B1Array nextNamedExtras;
    /** The running builtin call's owned arguments when one is an object (see B1ArgFrame); null otherwise. */
    B1ArgFrame argFrame;

    /**
     * A string parameter of the running builtin (named function; null: the running builtin's own module) converted
     * argument index from value: its call frame gives value up now (zend_parse_arg_str_weak's OBJ_RELEASE).
     */
    void argumentConverted(String function, int index, Object value) {
        B1ArgFrame frame = argFrame;
        if (frame != null) frame.converted(this, function, index, value);
    }
    /** Releases a value the running builtin counted itself; a destructor's throw is pending when it has a frame. */
    void releaseHeld(Object value) {
        B1ArgFrame frame = argFrame;
        if (frame != null) frame.release(this, value);
        else B1Object.release(this, value);
    }
    /** Before PHP code runs for the running builtin (a __toString): a pending destructor throw ends the builtin. */
    void raisePending() {
        B1ArgFrame frame = argFrame;
        if (frame != null) B1Thrown.propagate(frame.pending());
    }
    /** The Generator class, one of {@link #builtinClasses}. */
    ClassDef generatorClass;
    B1Fiber currentFiber;
    /** Inside a fiber: frames may be parked with it (fast functions then run their frame-based body). */
    public boolean inFiber() { return currentFiber != null; }
    private final ArrayDeque<B1FiberThread> idleFibers = new ArrayDeque<>();
    private final ArrayList<B1FiberThread> fiberThreads = new ArrayList<>();

    B1FiberThread acquireFiberThread() {
        if (!idleFibers.isEmpty()) return idleFibers.pop();
        var worker = new B1FiberThread();
        fiberThreads.add(worker);
        return worker;
    }
    void recycle(B1FiberThread worker) { idleFibers.push(worker); }
    public int fiberThreadCount() { return fiberThreads.size(); }

    B1Frame swapFrame(B1Frame next) { B1Frame previous = frame(); current = next; return previous; }
    /** A fiber switch: the builtin call frame of the stack that runs next (see swapFrame); returns the previous. */
    B1ArgFrame swapArgFrame(B1ArgFrame next) { B1ArgFrame previous = argFrame; argFrame = next; return previous; }
    void attach(B1Frame resumed) { resumed.caller = frame(); current = resumed; }
    <T extends B1Object> T track(T object) { destructibles.add(object); return object; }

    /** EG(user_exception_handler): the installed handler (an owned callable), or null. */
    Object exceptionHandler;
    /** EG(user_exception_handlers): the handlers set_exception_handler() replaced (owned; null for none). */
    private final ArrayList<Object> exceptionHandlers = new ArrayList<>();

    /**
     * A declared property. owner: the folded name of the declaring class (null: the class itself, for the classes
     * built without inheritance); visibility: 1 public, 2 protected, 4 private. An initial value of
     * {@link B1Linkage.Deferred} is a constant expression the request evaluates.
     */
    public record Property(String type, boolean isStatic, boolean initialized, Object initial, String owner, int visibility,
                           boolean isReadonly, pl.codeloom.php.ir.IrUnit.PropertyAccess access) {
        public Property(String type, boolean isStatic, boolean initialized, Object initial, String owner, int visibility, boolean isReadonly) {
            this(type, isStatic, initialized, initial, owner, visibility, isReadonly, null);
        }
        public Property(String type, boolean isStatic, boolean initialized, Object initial) {
            this(type, isStatic, initialized, initial, null, 1, false);
        }
        public Property(String type, boolean isStatic, boolean initialized, Object initial, String owner, int visibility) {
            this(type, isStatic, initialized, initial, owner, visibility, false);
        }
    }
    /**
     * A linked class. methods: every method callable on it (its own, its traits', the inherited ones), each
     * B1Callable's scope its declaring class; props, visibility and properties describe the instance layout (sites)
     * and the static properties by name; link: the inheritance facts (parent, flags, ancestors, constants, magic);
     * nameBytes: the name as a PHP string (::class, get_class()), one sealed instance every request shares.
     */
    public record ClassDef(String name, List<String> props, Map<String, B1Callable> methods, Map<String,Integer> visibility, Map<String,Property> properties, pl.codeloom.php.ir.IrSourceSpan declaration,
                           Set<String> interfaces, boolean allowDynamicProperties, MethodSites sites, B1Linkage link, B1Bytes nameBytes) {
        public ClassDef(String name, List<String> props, Map<String, B1Callable> methods, Map<String,Integer> visibility, Map<String,Property> properties, pl.codeloom.php.ir.IrSourceSpan declaration,
                        Set<String> interfaces, boolean allowDynamicProperties, MethodSites sites, B1Linkage link) {
            this(name, props, methods, visibility, properties, declaration, interfaces, allowDynamicProperties, sites, link, null);
        }
        public ClassDef(String name, List<String> props, Map<String, B1Callable> methods, Map<String,Integer> visibility, Map<String,Property> properties, pl.codeloom.php.ir.IrSourceSpan declaration,
                        Set<String> interfaces, boolean allowDynamicProperties, MethodSites sites) {
            this(name, props, methods, visibility, properties, declaration, interfaces, allowDynamicProperties, sites, null);
        }
        public ClassDef(String name, List<String> props, Map<String, B1Callable> methods, Map<String,Integer> visibility, Map<String,Property> properties, pl.codeloom.php.ir.IrSourceSpan declaration,
                        Set<String> interfaces, boolean allowDynamicProperties) {
            this(name, props, methods, visibility, properties, declaration, interfaces, allowDynamicProperties, null);
        }
        public ClassDef(String name, List<String> props, Map<String, B1Callable> methods) {
            this(name, props, methods, Map.of(),Map.of(),null);
        }
        public ClassDef(String name, List<String> props, Map<String, B1Callable> methods, Map<String,Integer> visibility,
                        Map<String,Property> properties, pl.codeloom.php.ir.IrSourceSpan declaration) {
            this(name, props, methods, visibility, properties, declaration, Set.of(), false);
        }
        public ClassDef {
            props = List.copyOf(props);
            methods = Map.copyOf(methods);
            visibility = Map.copyOf(visibility);
            properties = Map.copyOf(properties);
            interfaces = Set.copyOf(interfaces);
            if (link == null) link = B1Linkage.plain(name, interfaces, methods);
            link.initOwnStatics(properties);
            if (sites == null) sites = new MethodSites(props, visibility, properties, methods);
            if (nameBytes == null) nameBytes = B1Bytes.ofUtf8(name).sealed();
        }
        /** The folded name. */
        public String lower() { return link.lower; }
        public ClassDef parent() { return link.parent; }
        Map<String, B1ClassDecl.Sig> signatures() { return link.signatures; }
        /** instanceof: the class itself, a parent class or an implemented interface (folded name). */
        public boolean isA(String lowerTarget) { return link.hasAncestor(lowerTarget); }
        public boolean isA(ClassDef other) { return this == other || link.hasAncestorInterned(other.link.lower); }
        public boolean isInterface() { return (link.flags & B1Linkage.INTERFACE) != 0; }
        public boolean isTrait() { return (link.flags & B1Linkage.TRAIT) != 0; }
        public boolean isAbstract() { return (link.flags & B1Linkage.ABSTRACT) != 0; }
        public boolean isReadonly() { return (link.flags & B1Linkage.READONLY) != 0; }
        public boolean isEnum() { return (link.flags & B1Linkage.ENUM) != 0; }
        public boolean isBackedEnum() { return isEnum() && link.backingType != null; }
        public String backingType() { return link.backingType; }
        /** Whether the class has one of the B1Linkage.MAGIC_* hooks. */
        boolean magic(int bits) { return (link.magic & bits) != 0; }
        /** A method by its folded name and process-wide symbol id. Only found methods are cached. */
        @HotPath
        B1Callable methodAtBytes(B1RequestContext ctx, B1Bytes name, int symbol) {
            Object fn = sites.methodAt(symbol);
            return fn != B1Array.MISSING ? (B1Callable) fn : sites.link(ctx, name.symbolKey(), symbol);
        }
        @HotPath
        B1Callable methodAt(B1RequestContext ctx, String lower, int symbol) {
            Object fn = sites.methodAt(symbol);
            return fn != B1Array.MISSING ? (B1Callable) fn : sites.link(ctx, lower, symbol);
        }
        boolean magicAccess() { return (link.magic & (B1Linkage.MAGIC_GET | B1Linkage.MAGIC_ISSET)) != 0; }
        /** value instanceof this declared class: an object of it, of a subclass or of an implementer (a generator
         * of Generator and its interfaces), a closure of Closure. */
        boolean admits(Object value) {
            return value instanceof B1Object obj ? obj.definition.isA(this) : admitsClosure(value);
        }
        private boolean admitsClosure(Object value) { return value instanceof B1Closure && link.lower == "closure"; }
        @HotPath(lookup = true)
        B1Callable method(B1RequestContext ctx, String lower) { return sites.method(lower); }
    }

    public B1RequestContext(OutputStream output) { this(output,true); }

    /**
     * The built-in classes and interfaces a context starts with (Throwables, stdClass, Generator, Fiber, the internal
     * classes builtins create, Reflection's, SPL's, ...). Their method and property caches are keyed by symbol ids, so
     * one set serves the contexts of one symbol registry: a context links its own until it shares a code cache
     * ({@link #shareCode}), whose set (B1CodeCache#builtinClasses) every context sharing it uses. Shared like the
     * user classes those contexts link: immutable but for their thread-safe caches ({@link MethodSites}).
     */
    public static final class BuiltinClasses {
        final Map<String, ClassDef> classes;
        final ClassDef generator;
        final List<ClassDef> withStatics;
        private BuiltinClasses(Map<String, ClassDef> classes, ClassDef generator) {
            this.classes = classes;
            this.generator = generator;
            List<ClassDef> statics = new ArrayList<>();
            for (ClassDef c : classes.values()) if (c.link().ownStaticProps != null) statics.add(c);
            this.withStatics = List.copyOf(statics);
        }
        public static BuiltinClasses create() {
            Map<String, ClassDef> all = new HashMap<>(builtinClasses());
            ClassDef generator = B1CoroutineMethod.definition("Generator","current","key","valid","rewind","next","send","throw","getreturn");
            all.put("generator",generator);
            all.put("fiber",B1CoroutineMethod.definition("Fiber","__construct","start","resume","throw","getreturn","isstarted",
                    "issuspended","isrunning","isterminated","suspend","getcurrent"));
            // the internal classes builtins create (CurlHandle, mysqli, ...)
            B1BuiltinRegistry.installClasses(all);
            return new BuiltinClasses(Map.copyOf(all), generator);
        }
        /** The classes by folded name. */
        public Map<String, ClassDef> classes() { return classes; }
    }
    /** The Throwable hierarchy (Exception, Error and SPL's), stdClass and the builtin interfaces. */
    private static Map<String, ClassDef> builtinClasses() {
        Map<String, B1Callable> methods = new HashMap<>();
        for (String method : List.of("__construct", "getMessage", "getLine", "getPrevious", "getFile", "getCode", "getTrace", "getTraceAsString", "__toString")) {
            methods.put(pl.codeloom.php.ir.AsciiCase.lower(method), new ExceptionMethod(method));
        }
        Map<String, ClassDef> shared = new HashMap<>();
        for (String lower : B1Linkage.builtinThrowables()) {
            if (lower.equals("mysqli_sql_exception")) continue;
            String name = B1Linkage.BUILTIN_NAMES.get(lower);
            if (lower.equals("domexception")) {
                ClassDef excParent = shared.get("exception");
                List<String> domExcProps = List.of("message", "file", "line", "code", "trace", "previous");
                Set<String> ancestors = new LinkedHashSet<>(excParent.link().ancestors);
                ancestors.add("domexception");
                Map<String, String> mNames = new LinkedHashMap<>(excParent.link().methodNames);
                B1Linkage link = new B1Linkage(excParent, "exception", B1Linkage.FINAL, "domexception", ancestors,
                        excParent.link().interfaceNames, List.of(), Map.of(),
                        B1Linkage.magicOf(methods.keySet(), ancestors), true, mNames, Map.of(), List.of(), false);
                shared.put(lower, new ClassDef(name, domExcProps, methods, Map.of(), Map.of(), null,
                        Set.of("throwable", "stringable"), false, null, link));
                continue;
            }
            String parentLower = B1Linkage.BUILTIN_PARENTS.get(lower);
            ClassDef parent = parentLower == null ? null : shared.get(parentLower);
            B1Linkage link = B1Linkage.plain(name, Set.of(), methods, parent);
            if (lower.equals("pdoexception")) {
                shared.put(lower, new ClassDef(name, List.of("message", "file", "line", "code", "trace", "previous", "errorInfo"),
                        methods, Map.of("message", 2, "file", 2, "line", 2, "code", 2, "trace", 4, "previous", 4),
                        Map.of("errorInfo", new Property("?array", false, true, null)),
                        null, Set.of(), false, null, link));
                continue;
            }
            shared.put(lower, new ClassDef(name, List.of("message", "file", "line", "code", "trace", "previous"),
                    methods, Map.of(), Map.of(), null, Set.of(), false, null, link));
        }
        Map<String, B1Callable> errorException = new HashMap<>(methods);
        errorException.put("__construct", new ErrorExceptionMethod(true));
        errorException.put("getseverity", new ErrorExceptionMethod(false));
        List<String> exceptionProps = List.of("message", "string", "code", "file", "line", "trace", "previous", "severity");
        Map<String,Integer> exceptionVisibility = Map.of("message", 2, "string", 4, "code", 2, "file", 2,
                "line", 2, "trace", 4, "previous", 4, "severity", 2);
        Map<String,Property> exceptionDefaults = Map.of("message", new Property(null, false, true, B1Bytes.ofUtf8("")),
                "string", new Property(null, false, true, B1Bytes.ofUtf8("")), "code", new Property(null, false, true, 0L),
                "severity", new Property(null, false, true, (long) ErrorLevels.E_ERROR));
        List<B1Linkage.Slot> exceptionSlots = new ArrayList<>();
        for (String prop : exceptionProps) {
            boolean own = prop.equals("severity");
            exceptionSlots.add(new B1Linkage.Slot(prop, exceptionVisibility.get(prop), own ? "errorexception" : "exception",
                    own ? "ErrorException" : "Exception", null, exceptionDefaults.get(prop), false));
        }
        B1Linkage errorLink = B1Linkage.plain("ErrorException", Set.of(), errorException, shared.get("exception"));
        shared.put("errorexception", new ClassDef("ErrorException", exceptionProps, errorException, exceptionVisibility,
                exceptionDefaults, null, Set.of(), false,
                new MethodSites(exceptionSlots, java.util.function.UnaryOperator.identity(), errorException), errorLink));
        shared.put("stdclass", new ClassDef("stdClass", List.of(), Map.of()));
        shared.put("sensitiveparametervalue", SensitiveValueMethod.definition());
        shared.put("mysqli_sql_exception", B1MysqliBuiltins.exceptionClass(methods));
        for (ClassDef iface : B1Linkage.builtinInterfaces()) shared.put(iface.lower(), iface);
        B1Reflection.install(shared);
        return Map.copyOf(shared);
    }
    public B1RequestContext(OutputStream output,boolean displayErrors) {
        this.displayErrors = displayErrors;
        this.output = output;
        // the builtin classes and interfaces (their definitions hold no request state beyond symbol-keyed caches)
        useBuiltinClasses(BuiltinClasses.create());
        // PHP forbids redeclaring a builtin: the request's function table starts as the registry's
        functions.putAll(B1BuiltinRegistry.table());
        initializeSuperglobals();
    }

    /** The builtin functions this request links (folded names, sorted): {@link B1BuiltinRegistry}'s table, which the
     * constructor installs. A PHP declaration cannot replace one, so the function table's builtins are exactly these. */
    public Set<String> registeredBuiltins() {
        return B1BuiltinRegistry.names();
    }

    // ------------------------------------------------------------------ builtin state

    /** This request's builtin state (the shared core's, the output buffers, error_reporting()). */
    final B1BuiltinState builtins = new B1BuiltinState(this);
    B1BuiltinState builtins() { return builtins; }
    /** The request's builtin state (the shared core's and B1's own). */
    public B1BuiltinState builtinState() { return builtins; }
    /** The shared builtin core's view of this request. */
    public pl.codeloom.php.core.PhpHost coreHost() { return builtins.host; }

    /** set_exception_handler(): the previous handler (owned) is returned and pushed; callback (null: none) is
     * installed. */
    Object setExceptionHandler(Object callback) {
        Object previous = B1Object.retain(exceptionHandler);
        exceptionHandlers.add(exceptionHandler);
        exceptionHandler = B1Object.retain(callback);
        return previous;
    }
    /** restore_exception_handler(): the replaced handler is released, the last pushed one comes back. */
    void restoreExceptionHandler() {
        Object old = exceptionHandler;
        exceptionHandler = exceptionHandlers.isEmpty() ? null : exceptionHandlers.remove(exceptionHandlers.size() - 1);
        B1Object.release(this, old);
    }

    /** The interfaces PHP declares that B1 models (instanceof, interface_exists). */
    static final Set<String> BUILTIN_INTERFACES = Set.of("traversable", "iterator", "iteratoraggregate", "arrayaccess",
            "countable", "stringable", "throwable", "jsonserializable", "unitenum", "backedenum");

    /** Calls a PHP callable as an internal function does (array_map's callback, usort's comparison): the caller's
     * frame is marked internal for the call. Arguments are borrowed; the result is owned. */
    Object callInternal(Object callable, Object[] args) {
        callable = closureCallback(callable);
        B1Callable fn = callable(callable);
        B1Object self = receiver(callable);
        B1Closure closure = callable instanceof B1Closure c ? c : null;
        B1Object held = referencedReceiver(callable, self);
        if (held == null) return callInternal(fn, self, args, closure);
        Object result = null;
        Throwable pending = null;
        try { result = callInternal(fn, self, args, closure); }
        catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(this, held, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(this, result, pending));
        return result;
    }
    Object callInternal(B1Callable fn, B1Object self, Object[] args) { return callInternal(fn, self, args, null); }
    /** Calls a closure from a builtin (Closure::call) with its $this, scope, captures and statics. */
    Object callClosure(B1Closure closure, Object[] args) { return callInternal(closure.body.linked(this), closure.self, args, closure); }
    /** The closure a call made with no PHP frame (an output handler at the request's shutdown) binds. */
    private B1Closure orphanClosure;
    private Object callInternal(B1Callable fn, B1Object self, Object[] args, B1Closure closure) {
        // zend_call_function calls nothing while an exception is pending (a destructor's, see B1ArgFrame)
        if (argFrame != null && argFrame.pending() != null) return null;
        B1Frame caller = frame();
        if (caller == null) {
            orphanClosure = closure;
            try { return callableResult(fn, self, args); }
            finally { orphanClosure = null; }
        }
        boolean previous = caller.internalCall;
        caller.internalCall = true;
        try {
            if (closure != null) caller.nextClosure = closure;
            return callableResult(fn, self, args);
        } finally { caller.internalCall = previous; }
    }
    private Object callableResult(B1Callable fn, B1Object self, Object[] args) {
        return switch (args.length) {
            case 0 -> fn.invoke0(this, self);
            case 1 -> fn.invoke1(this, self, args[0]);
            case 2 -> fn.invoke2(this, self, args[0], args[1]);
            case 3 -> fn.invoke3(this, self, args[0], args[1], args[2]);
            default -> fn.invoke(this, self, args.clone());
        };
    }

    /** $a == $b. */
    boolean looseEquals(Object a, Object b) { return truth(compare(a, b, OP_EQ)); }
    /**
     * Calls a callback a builtin checked as from an internal function: its method and the object that binds
     * (self), both resolved once when it was checked (zend_fcall_info_cache), whatever the calls do to the
     * variables they came from.
     */
    Object callChecked(B1Callable fn, B1Object self, Object callback, Object[] args) {
        return callInternal(fn, self, args, callback instanceof B1Closure closure ? closure : null);
    }
    /** Whether the calling scope may call the method (zend_is_callable's visibility check). */
    boolean callableFromScopeOf(B1Callable fn) { return callableFromScope(fn); }

    /** A class definition by folded name, or null. */
    ClassDef classDefinition(String lower) { return findClass(this, lower); }
    /** Whether the class (folded) is the target class, extends it or implements it. */
    boolean classImplements(String lowerClass, String lowerTarget) {
        if (lowerClass.equals(lowerTarget)) return true;
        ClassDef def = findClass(this, lowerClass);
        return def != null && def.isA(lowerTarget);
    }
    /** This request's class runtime (autoloaders, evaluated constants, late static binding). */
    // Parent and interface identities are available while mutually dependent signatures are being linked.
    final Map<String, List<ClassDef>> linkingParents = new HashMap<>();
    final B1ClassRuntime classRuntime = new B1ClassRuntime(this);
    /** The php-cli defaults (main.c's INI entries, php_cli.c's overrides) of the settings B1 answers ini_get for. */
    private static final Map<String, String> INI_DEFAULTS = iniDefaults();
    private static Map<String, String> iniDefaults() {
        HashMap<String, String> defaults = new HashMap<>();
        defaults.put("display_errors", "1");
        defaults.put("expose_php", "1");
        defaults.put("memory_limit", "128M");
        defaults.put("max_execution_time", "0");
        defaults.put("default_charset", "UTF-8");
        defaults.put("zend.assertions", "1");
        defaults.put("precision", "14");
        defaults.put("serialize_precision", "-1");
        defaults.put("html_errors", "0");
        defaults.put("implicit_flush", "1");
        defaults.put("output_buffering", "0");
        defaults.put("date.timezone", "");
        defaults.put("max_input_time", "-1");
        defaults.put("upload_max_filesize", "2M");
        defaults.put("post_max_size", "8M");
        defaults.put("file_uploads", "1");
        defaults.put("allow_url_fopen", "1");
        defaults.put("pcre.backtrack_limit", "1000000");
        defaults.put("pcre.recursion_limit", "100000");
        defaults.put("pcre.jit", "1");
        defaults.put("default_mimetype", "text/html");
        defaults.put("disable_functions", "");
        defaults.put("upload_tmp_dir", "");
        defaults.put("log_errors", "0");
        defaults.put("error_log", "");
        defaults.put("error_prepend_string", "");
        defaults.put("error_append_string", "");
        // W3-3b: each extension's settings below its marker (php-cli's defaults; keep the markers)
        // W3-3b serialize
        defaults.put("unserialize_max_depth", "4096");
        defaults.put("unserialize_callback_func", "");

        // W3-3b date

        // W3-3b files

        // W3-3b mysqli
        defaults.put("mysqli.allow_local_infile", "0");
        defaults.put("mysqli.local_infile_directory", "");
        defaults.put("mysqli.allow_persistent", "1");
        defaults.put("mysqli.max_persistent", "-1");
        defaults.put("mysqli.max_links", "-1");
        defaults.put("mysqli.default_port", "3306");
        defaults.put("mysqli.default_socket", "");
        defaults.put("mysqli.default_host", "");
        defaults.put("mysqli.default_user", "");
        defaults.put("mysqli.default_pw", "");
        defaults.put("mysqli.rollback_on_cached_plink", "0");

        // W3-3b curl
        defaults.put("curl.cainfo", "");
        defaults.put("openssl.cafile", "");
        defaults.put("open_basedir", "");

        // W3-3b misc
        defaults.put("arg_separator.input", "&");
        defaults.put("arg_separator.output", "&");
        defaults.put("max_input_vars", "1000");
        defaults.put("max_input_nesting_level", "64");

        // W3-3b random

        // W4 filter
        defaults.put("filter.default", "unsafe_raw");
        defaults.put("filter.default_flags", "");

        // W5-7 web production pack: ext/zlib, ext/openssl, ext/session (php-cli 8.5.13's values)
        defaults.put("zlib.output_compression", "0");
        defaults.put("zlib.output_compression_level", "-1");
        defaults.put("zlib.output_handler", "");
        defaults.put("openssl.capath", "");
        defaults.put("openssl.libctx", "custom");
        defaults.put("session.auto_start", "0");
        defaults.put("session.cache_expire", "180");
        defaults.put("session.cache_limiter", "nocache");
        defaults.put("session.cookie_domain", "");
        defaults.put("session.cookie_httponly", "0");
        defaults.put("session.cookie_lifetime", "0");
        defaults.put("session.cookie_partitioned", "0");
        defaults.put("session.cookie_path", "/");
        defaults.put("session.cookie_samesite", "");
        defaults.put("session.cookie_secure", "0");
        defaults.put("session.gc_divisor", "100");
        defaults.put("session.gc_maxlifetime", "1440");
        defaults.put("session.gc_probability", "1");
        defaults.put("session.lazy_write", "1");
        defaults.put("session.name", "PHPSESSID");
        defaults.put("session.referer_check", "");
        defaults.put("session.save_handler", "files");
        defaults.put("session.save_path", "");
        defaults.put("session.serialize_handler", "php");
        defaults.put("session.sid_bits_per_character", "4");
        defaults.put("session.sid_length", "32");
        defaults.put("session.upload_progress.cleanup", "1");
        defaults.put("session.upload_progress.enabled", "0");
        defaults.put("session.upload_progress.freq", "1%");
        defaults.put("session.upload_progress.min_freq", "1");
        defaults.put("session.upload_progress.name", "PHP_SESSION_UPLOAD_PROGRESS");
        defaults.put("session.upload_progress.prefix", "upload_progress_");
        defaults.put("session.use_cookies", "1");
        defaults.put("session.use_only_cookies", "1");
        defaults.put("session.use_strict_mode", "0");
        defaults.put("session.use_trans_sid", "0");
        defaults.put("zend.enable_gc", "1");

        return Map.copyOf(defaults);
    }
    Map<String, String> ini;
    /** The settings the request started with beyond php-cli's defaults (a snapshot's ini_set()s), for ini_restore(). */
    Map<String, String> iniStart = Map.of();
    /**
     * A booted worker's session.* settings ({@link #finishWorkerBoot}): each of its requests starts from them, as
     * FrankenPHP resets the session INI between worker requests; null before the boot, then iniStart's are used.
     */
    private Map<String, String> workerSessionIni;
    /** ini_get(): the request's value, false for a setting PHP doesn't have (B1IniNames); B1 stops on one it doesn't
     * model. */
    Object iniGet(String name) {
        if (!INI_DEFAULTS.containsKey(name) && !B1IniNames.known(name)) return Boolean.FALSE;
        return B1Bytes.ofUtf8(iniValue(name));
    }
    /** A setting's value as the shared core reads it (PhpHost#ini); B1 stops on one it doesn't model. */
    String iniValue(String name) {
        String value = ini != null && ini.containsKey(name) ? ini.get(name) : INI_DEFAULTS.get(name);
        if (value == null) throw unsupported("ini_get(\"" + name + "\")");
        return value;
    }
    /** ini_set(): the old value; B1 stops on a setting it doesn't model or whose change it would not apply. */
    Object iniSet(String name, String value) {
        Object old = iniGet(name);
        if (name.equals("zend.assertions") && (value.startsWith("-") || old.toString().startsWith("-"))) {
            diagnostic("Warning", "zend.assertions may be completely enabled or disabled only in php.ini");
            return false;
        }
        if (name.equals("filter.default") || name.equals("filter.default_flags")) return Boolean.FALSE;
        int serialize = B1SerializeBuiltins.iniSetting(this, name, value); // W3-3b serialize: SerializeCore reads them
        if (serialize == 0) return Boolean.FALSE;
        if (serialize > 0) { if (ini == null) ini = new HashMap<>(); ini.put(name, value); return old; }
        if (old == Boolean.FALSE) return Boolean.FALSE; // php_ini: a setting PHP doesn't have is not set
        // W5-7: ext/session's OnUpdate handlers; openssl.* are PHP_INI_PERDIR; zlib's output compression B1 does not do
        if (name.startsWith("session.")) {
            if (!B1SessionBuiltins.iniUpdate(this, "ini_set", name, value)) return Boolean.FALSE;
            storeIni(name, value);
            return old;
        }
        if (name.startsWith("openssl.")) return Boolean.FALSE;
        if (name.equals("zlib.output_compression_level") || name.equals("zlib.output_handler")
                || name.equals("zlib.output_compression") && !iniBool(value.trim())) {
            storeIni(name, value);
            return old;
        }
        if (name.equals("zlib.output_compression")) throw unsupported("ini_set(\"zlib.output_compression\") on");
        if (name.equals("display_errors") && (value.equalsIgnoreCase("stderr") || iniBytes(value) == 2))
            throw unsupported("sending display_errors to stderr");
        // B1 writes no error log: logging may stay off (error_log is read only while it is on)
        if (name.equals("log_errors") && iniBool(value.trim())) throw unsupported("ini_set(\"log_errors\") on (error logging)");
        // the settings whose change B1 does not need to apply (it enforces no limits and sends no headers)
        if (!Set.of("display_errors", "zend.assertions", "zend.enable_gc", "precision", "memory_limit", "max_execution_time", "html_errors", "default_charset", "implicit_flush",
                "max_input_time", "upload_max_filesize", "post_max_size", "log_errors", "error_log").contains(name))
            throw unsupported("ini_set(\"" + name + "\")");
        // B1 enforces no memory limit: a raised one (wp_raise_memory_limit) changes nothing, a lowered one would
        // end the script where PHP does
        if (name.equals("memory_limit") && iniBytes(value) != -1
                && (iniBytes(old.toString()) == -1 || iniBytes(value) < iniBytes(old.toString())))
            throw unsupported("ini_set(\"memory_limit\") below the current limit");
        if (ini == null) ini = new HashMap<>();
        ini.put(name, value);
        return old;
    }
    /** zend_alter_ini_entry's store once a setting's OnUpdate handler took the value. */
    void storeIni(String name, String value) {
        if (ini == null) ini = new HashMap<>();
        ini.put(name, value);
    }
    private boolean displaysErrors() {
        if (!displayErrors) return false;
        String value = iniValue("display_errors");
        return value.equalsIgnoreCase("stdout") || iniBool(value);
    }
    /** zend_ini_parse_bool: on, yes and true (any case), else the number's value is non-zero. */
    private static boolean iniBool(String value) {
        return value.equalsIgnoreCase("on") || value.equalsIgnoreCase("yes") || value.equalsIgnoreCase("true")
                || iniBytes(value) != 0;
    }
    /** ini_restore(): the setting's value at the request's start again (nothing for one B1 never changed). */
    void iniRestore(String name) {
        if (ini == null) return;
        String start = iniStart.get(name);
        if (start != null) ini.put(name, start);
        else ini.remove(name);
    }
    /** zend_atol of a size setting ("128M", "2G", "512K", bytes); -1 is unlimited. */
    private static long iniBytes(String value) {
        String v = value.trim();
        if (v.equals("-1")) return -1;
        long factor = 1;
        char unit = v.isEmpty() ? ' ' : Character.toUpperCase(v.charAt(v.length() - 1));
        if (unit == 'K' || unit == 'M' || unit == 'G') {
            factor = unit == 'K' ? 1L << 10 : unit == 'M' ? 1L << 20 : 1L << 30;
            v = v.substring(0, v.length() - 1).trim();
        }
        Number n = pl.codeloom.php.ir.PhpNumericString.parse(v.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), true);
        return n == null ? 0 : n.longValue() * factor;
    }

    private static boolean needsClosureBinding(B1Closure closure) {
        return closure.hasCaptures() || closure.called != null
                || !closure.body.staticDecls.isEmpty()
                || closure.scope != closure.body.scope && !Objects.equals(closure.scope, closure.body.scope);
    }

    private void setNextClosure(B1Closure closure) {
        B1Frame f = frame();
        if (f != null) f.nextClosure = closure;
        else orphanClosure = closure;
    }

    /** Zero-alloc direct positional fast paths for call_user_func($cb, ...). */
    Object callUserFunc0(B1Builtin fn, Object callback) {
        if (nextNamedExtras != null) return callUserFuncExtras(fn, callback, 0, null, null, null);
        return callUserFuncPositional(fn, callback, 0, null, null, null);
    }
    Object callUserFunc1(B1Builtin fn, Object callback, Object a) {
        if (nextNamedExtras != null) return callUserFuncExtras(fn, callback, 1, a, null, null);
        return callUserFuncPositional(fn, callback, 1, a, null, null);
    }
    Object callUserFunc2(B1Builtin fn, Object callback, Object a, Object b) {
        if (nextNamedExtras != null) return callUserFuncExtras(fn, callback, 2, a, b, null);
        return callUserFuncPositional(fn, callback, 2, a, b, null);
    }
    Object callUserFunc3(B1Builtin fn, Object callback, Object a, Object b, Object c) {
        if (nextNamedExtras != null) return callUserFuncExtras(fn, callback, 3, a, b, c);
        return callUserFuncPositional(fn, callback, 3, a, b, c);
    }

    private Object callUserFuncPositional(B1Builtin fn, Object callback, int argc, Object a, Object b, Object c) {
        boolean direct = takeDirectCall(fn);
        B1Frame caller = leaf == null ? current : frame();
        boolean discard = caller != null && caller.hasDiscard() && caller.takeDiscard(fn) && direct;
        returnRef = false;
        B1Callable target = null;
        B1Object self = null;
        B1Closure boundClosure = null;
        if (callback instanceof B1Closure closure) {
            target = closure.body.linked(this);
            self = closure.self;
            if (needsClosureBinding(closure)) boundClosure = closure;
        } else if (callback instanceof B1Array pair) {
            return callUserFuncPair(fn, pair, caller, discard, argc, a, b, c);
        } else if (callback instanceof B1Bytes name) {
            if (!scopedName(name) && !name.symbolKey().startsWith("\\")) target = tryFunctionBytes(name);
        } else if (callback instanceof B1Object obj) {
            B1Callable found = obj.definition().methodAt(this, "__invoke", invokableSymbol());
            if (found != null && found.access == 1) { target = found; self = obj; }
        }
        if (target == null) return callUserFuncSlow(fn, callback, discard, argc, a, b, c);
        if (target.hasByRef || discard || discardNextCall) {
            return forwardUserFuncSlow(target, self, boundClosure, discard, argc, a, b, c);
        }
        if (boundClosure != null) {
            if (caller != null) caller.nextClosure = boundClosure;
            else orphanClosure = boundClosure;
        }
        return forwardFixed(target, self, argc, a, b, c);
    }

    private Object callUserFuncPair(B1Builtin fn, B1Array pair, B1Frame caller, boolean discard,
                                    int argc, Object a, Object b, Object c) {
        B1Callable target = null;
        B1Object self = null;
        B1Closure boundClosure = null;
        if (pair.size() == 2) {
            boolean packed = pair.packed();
            Object fnName = packed ? pair.valueAt(1) : pair.get(1L);
            if (fnName instanceof B1Bytes name) {
                Object recv = packed ? pair.rawAt(0) : pair.rawGet(0L);
                if (recv instanceof B1Object obj) {
                    target = tryResolveBytes(obj, name);
                    self = obj;
                } else if (recv instanceof B1Bytes cls) {
                    ClassDef def = classAtBytes(cls);
                    B1Callable found = def == null ? null : def.methodAtBytes(this, name, name.symbol(this));
                    if (found != null && found.isStatic && (found.visibility == 1 || callableFromScope(found))) {
                        if (found.usesCalled && !def.lower().equals(found.scope))
                            return forwardStaticUserFunc(found, def, discard, argc, a, b, c);
                        target = found;
                    }
                } else if (recv instanceof B1Closure closure && name.symbolKey().equals("__invoke")) {
                    target = closure.body.linked(this);
                    self = closure.self;
                    if (needsClosureBinding(closure)) boundClosure = closure;
                }
            }
        }
        if (target == null) return callUserFuncSlow(fn, pair, discard, argc, a, b, c);
        if (target.hasByRef || discard || discardNextCall) {
            return forwardUserFuncSlow(target, self, boundClosure, discard, argc, a, b, c);
        }
        if (boundClosure != null) {
            if (caller != null) caller.nextClosure = boundClosure;
            else orphanClosure = boundClosure;
        }
        return forwardFixed(target, self, argc, a, b, c);
    }

    private Object forwardFixed(B1Callable target, B1Object self, int argc, Object a, Object b, Object c) {
        return switch (argc) {
            case 0 -> target.invoke0(this, self);
            case 1 -> target.invoke1(this, self, a);
            case 2 -> target.invoke2(this, self, a, b);
            default -> target.invoke3(this, self, a, b, c);
        };
    }

    private Object forwardUserFuncSlow(B1Callable target, B1Object self, B1Closure boundClosure,
                                       boolean discard, int argc, Object a, Object b, Object c) {
        boolean prev = discardNextCall;
        discardNextCall = discard;
        try {
            if (target.hasByRef) target.warnByRefValues(this, argc);
            if (boundClosure != null) setNextClosure(boundClosure);
            return switch (argc) {
                case 0 -> target.invoke0(this, self);
                case 1 -> target.invoke1(this, self, a);
                case 2 -> target.invoke2(this, self, a, b);
                default -> target.invoke3(this, self, a, b, c);
            };
        } finally {
            discardNextCall = prev;
        }
    }

    private Object forwardStaticUserFunc(B1Callable target, ClassDef calledDef,
                                         boolean discard, int argc, Object a, Object b, Object c) {
        boolean prev = discardNextCall;
        discardNextCall = discard;
        try {
            if (target.hasByRef) target.warnByRefValues(this, argc);
            classRuntime.prepareCallable(target, calledDef);
            return switch (argc) {
                case 0 -> target.invoke0(this, null);
                case 1 -> target.invoke1(this, null, a);
                case 2 -> target.invoke2(this, null, a, b);
                default -> target.invoke3(this, null, a, b, c);
            };
        } finally {
            discardNextCall = prev;
        }
    }

    private Object callUserFuncSlow(B1Builtin fn, Object callback, boolean discard,
                                    int argc, Object a, Object b, Object c) {
        ResolvedCallable relative = resolveRelativeCallable(fn, callback, 0);
        B1Callable target;
        B1Object self;
        B1Object held = null;
        Object invoked = callback;
        if (relative != null) {
            target = relative.target();
            self = relative.self();
            invoked = null;
        } else {
            target = B1ArrayBuiltins.callback(this, fn, callback, 0, false);
            invoked = closureCallback(callback);
            self = receiver(invoked);
            held = referencedReceiver(invoked, self);
        }
        Object result = null;
        Throwable pending = null;
        boolean prev = discardNextCall;
        discardNextCall = discard;
        try {
            if (target.hasByRef) target.warnByRefValues(this, argc);
            if (invoked instanceof B1Closure closure) setNextClosure(closure);
            result = switch (argc) {
                case 0 -> target.invoke0(this, self);
                case 1 -> target.invoke1(this, self, a);
                case 2 -> target.invoke2(this, self, a, b);
                default -> target.invoke3(this, self, a, b, c);
            };
        } catch (Throwable ex) {
            pending = ex;
        } finally {
            discardNextCall = prev;
        }
        if (held != null) pending = B1Thrown.released(this, held, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(this, result, pending));
        return result;
    }

    Object callUserFuncMany(B1Builtin fn, Object[] args) {
        boolean direct = takeDirectCall(fn);
        B1Frame caller = leaf == null ? current : frame();
        boolean discard = caller != null && caller.hasDiscard() && caller.takeDiscard(fn) && direct;
        returnRef = false;
        Object callback = args[0];
        ResolvedCallable relative = resolveRelativeCallable(fn, callback, 0);
        B1Callable target;
        B1Object self;
        B1Object held = null;
        Object invoked = callback;
        if (relative != null) {
            target = relative.target();
            self = relative.self();
            invoked = null;
        } else {
            target = B1ArrayBuiltins.callback(this, fn, callback, 0, false);
            invoked = closureCallback(callback);
            self = receiver(invoked);
            held = referencedReceiver(invoked, self);
        }
        Object[] userArgs = Arrays.copyOfRange(args, 1, args.length);
        Object result = null;
        Throwable pending = null;
        boolean prev = discardNextCall;
        discardNextCall = discard;
        try {
            if (target.hasByRef) target.warnByRefValues(this, userArgs.length);
            if (invoked instanceof B1Closure closure) setNextClosure(closure);
            result = target.invoke(this, self, userArgs);
        } catch (Throwable ex) {
            pending = ex;
        } finally {
            discardNextCall = prev;
        }
        if (held != null) pending = B1Thrown.released(this, held, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(this, result, pending));
        return result;
    }

    private Object callUserFuncExtras(B1Builtin fn, Object callback, int argc, Object a, Object b, Object c) {
        Object[] args = switch (argc) {
            case 0 -> new Object[] {callback};
            case 1 -> new Object[] {callback, a};
            case 2 -> new Object[] {callback, a, b};
            default -> new Object[] {callback, a, b, c};
        };
        return callUserFuncWithExtras(fn, args);
    }

    Object callUserFuncWithExtras(B1Builtin fn, Object[] args) {
        boolean direct = takeDirectCall(fn);
        B1Frame caller = frame();
        boolean discard = caller != null && caller.takeDiscard(fn) && direct;
        B1Array extra = nextNamedExtras;
        nextNamedExtras = null;
        Object callback = args[0];
        B1Array fwdArgs = null;
        ResolvedCallable relative = null;
        try {
            relative = resolveRelativeCallable(fn, callback, 0);
            if (relative == null) B1ArrayBuiltins.callback(this, fn, callback, 0, false);
            int posCount = args.length - 1;
            fwdArgs = new B1Array(posCount + (extra == null ? 0 : extra.size()));
            for (int i = 1; i < args.length; i++) fwdArgs.append(this, args[i]);
            if (extra != null) {
                for (int i = 0; i < extra.size(); i++) fwdArgs.putInit(this, extra.keyAt(i), extra.valueAt(i));
            }
        } catch (Throwable ex) {
            Throwable pending = ex;
            if (fwdArgs != null) pending = B1Thrown.released(this, fwdArgs, pending);
            if (extra != null) pending = B1Thrown.released(this, extra, pending);
            B1Thrown.propagate(pending);
            return null;
        }
        if (extra != null) {
            try { extra.release(this); }
            catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(this, fwdArgs, ex));
                return null;
            }
        }
        boolean previous = discardNextCall;
        discardNextCall = discard;
        try {
            if (relative != null) return forwardResolvedOwned(relative.target(), relative.self(), fwdArgs);
            return forwardOwned(callback, fwdArgs);
        } finally {
            discardNextCall = previous;
        }
    }

    public Object forward(Object value, Object source, Object offsetValue, Object lengthValue, boolean sliced) {
        returnRef = false;
        // call_user_func_array($f, $args) and call_user_func_array($f, array_slice($args, int, ?int)) over a packed
        // array: the callee reads its arguments directly for 0..3 args without callSlice; everything else takes forwardSlow.
        if (!(source instanceof B1Array args && args.packed())) {
            return forwardSlow(value, source, offsetValue, lengthValue, sliced);
        }
        if (sliced) {
            if (!(offsetValue instanceof Long) || (lengthValue != null && !(lengthValue instanceof Long))) {
                return forwardSlow(value, source, offsetValue, lengthValue, true);
            }
            int start = args.sliceStart((Long) offsetValue);
            int count = args.sliceLength(start, lengthValue == null ? Long.MAX_VALUE : (Long) lengthValue);
            return forwardPackedSlice(value, args, start, count, offsetValue, lengthValue, true);
        }
        return forwardPackedSlice(value, args, 0, args.size(), null, null, false);
    }

    private Object forwardPackedSlice(Object value, B1Array args, int start, int count,
                                      Object offsetValue, Object lengthValue, boolean sliced) {
        B1Callable target = null;
        B1Object self = null;
        B1Closure boundClosure = null;
        if (value instanceof B1Closure closure) {
            target = closure.body.linked(this);
            self = closure.self;
            if (needsClosureBinding(closure)) boundClosure = closure;
        } else if (value instanceof B1Array pair && pair.size() == 2) {
            return forwardPairPacked(pair, args, start, count, offsetValue, lengthValue, sliced);
        } else if (value instanceof B1Bytes name && !scopedName(name) && !name.symbolKey().startsWith("\\")) {
            target = functionBytes(name);
        } else if (value instanceof B1Object obj) {
            B1Callable fn = obj.definition().methodAt(this, "__invoke", invokableSymbol());
            if (fn != null && fn.access == 1) { target = fn; self = obj; }
        }
        if (target == null) return forwardSlow(value, args, offsetValue, lengthValue, sliced);
        return forwardPackedTarget(target, self, boundClosure, null, args, start, count);
    }

    private Object forwardPairPacked(B1Array pair, B1Array args, int start, int count,
                                     Object offsetValue, Object lengthValue, boolean sliced) {
        boolean packed = pair.packed();
        Object fnName = packed ? pair.valueAt(1) : pair.get(1L);
        if (!(fnName instanceof B1Bytes name)) return forwardSlow(pair, args, offsetValue, lengthValue, sliced);
        // as stored: an object reached through a reference ([&$obj, 'method']) takes forwardSlow
        Object receiver = packed ? pair.rawAt(0) : pair.rawGet(0L);
        B1Callable target;
        B1Object self = null;
        B1Closure boundClosure = null;
        ClassDef calledDef = null;
        if (receiver instanceof B1Object obj) {
            target = resolveBytes(obj, name);
            self = obj;
        } else if (receiver instanceof B1Bytes cls) {
            ClassDef def = classAtBytes(cls);
            B1Callable fn = def == null ? null : def.methodAtBytes(this, name, name.symbol(this));
            if (fn != null && fn.isStatic && (fn.visibility == 1 || callableFromScope(fn))) {
                if (!fn.usesCalled || def.lower().equals(fn.scope)) {
                    target = fn;
                } else if (!fn.hasByRef) {
                    target = fn;
                    calledDef = def;
                } else {
                    target = callable(pair);
                }
            } else {
                target = callable(pair);
            }
        } else if (receiver instanceof B1Closure closure && name.symbolKey().equals("__invoke")) {
            target = closure.body.linked(this);
            self = closure.self;
            if (needsClosureBinding(closure)) boundClosure = closure;
        } else {
            return forwardSlow(pair, args, offsetValue, lengthValue, sliced);
        }
        return forwardPackedTarget(target, self, boundClosure, calledDef, args, start, count);
    }

    private Object forwardPackedTarget(B1Callable target, B1Object self, B1Closure boundClosure,
                                       ClassDef calledDef, B1Array args, int start, int count) {
        if (target.hasByRef) return forwardByRef(target, self, boundClosure, args, start, count);
        if (boundClosure != null) setNextClosure(boundClosure);
        if (calledDef != null) classRuntime.prepareCallable(target, calledDef);
        return switch (count) {
            case 0 -> target.invoke0(this, self);
            case 1 -> target.invoke1(this, self, args.valueAt(start));
            case 2 -> target.invoke2(this, self, args.valueAt(start), args.valueAt(start + 1));
            case 3 -> target.invoke3(this, self, args.valueAt(start), args.valueAt(start + 1), args.valueAt(start + 2));
            default -> target.callSlice(this, self, args, start, count);
        };
    }

    private Object forwardByRef(B1Callable target, B1Object self, B1Closure boundClosure,
                                B1Array args, int start, int count) {
        return switch (count) {
            case 0 -> {
                if (boundClosure != null) setNextClosure(boundClosure);
                yield target.invoke0(this, self);
            }
            case 1 -> {
                Object a0 = target.forwarded(this, args, start, 0);
                if (boundClosure != null) setNextClosure(boundClosure);
                yield target.invoke1(this, self, a0);
            }
            case 2 -> {
                Object a0 = target.forwarded(this, args, start, 0);
                Object a1 = target.forwarded(this, args, start + 1, 1);
                if (boundClosure != null) setNextClosure(boundClosure);
                yield target.invoke2(this, self, a0, a1);
            }
            case 3 -> {
                Object a0 = target.forwarded(this, args, start, 0);
                Object a1 = target.forwarded(this, args, start + 1, 1);
                Object a2 = target.forwarded(this, args, start + 2, 2);
                if (boundClosure != null) setNextClosure(boundClosure);
                yield target.invoke3(this, self, a0, a1, a2);
            }
            default -> {
                Object[] vals = new Object[count];
                for (int i = 0; i < count; i++) vals[i] = target.forwarded(this, args, start + i, i);
                if (boundClosure != null) setNextClosure(boundClosure);
                yield target.invoke(this, self, vals);
            }
        };
    }

    /**
     * call_user_func_array($f, [...]) over an array the call owns (a temporary: ZEND_SEND_ARRAY copies its elements
     * into the callee's frame and frees it). A builtin callee gets them as its own arguments (B1Builtin, moved),
     * the array going first, so a converted object goes at its conversion as in a direct call. Any other callee
     * borrows them from the array, which goes when the call returns.
     */
    public Object forwardOwned(Object value, Object source) {
        returnRef = false;
        if (source instanceof B1Array args && args.packed()) {
            B1Callable target = null;
            B1Object self = null;
            B1Closure boundClosure = null;
            if (value instanceof B1Closure closure) {
                target = closure.body.linked(this);
                self = closure.self;
                if (needsClosureBinding(closure)) boundClosure = closure;
            } else if (value instanceof B1Array pair && pair.size() == 2) {
                return forwardOwnedPairPacked(pair, args);
            } else if (value instanceof B1Bytes name && !scopedName(name) && !name.symbolKey().startsWith("\\")) {
                target = tryFunctionBytes(name);
                if (target instanceof B1Builtin builtin) return forwardOwnedBuiltinPacked(builtin, args);
            } else if (value instanceof B1Object obj) {
                B1Callable found = obj.definition().methodAt(this, "__invoke", invokableSymbol());
                if (found != null && found.access == 1) { target = found; self = obj; }
            }
            if (target != null) return forwardOwnedPacked(target, self, boundClosure, null, args);
        }
        return forwardOwnedSlow(value, source);
    }

    private Object forwardOwnedPairPacked(B1Array pair, B1Array args) {
        boolean packed = pair.packed();
        Object fnName = packed ? pair.valueAt(1) : pair.get(1L);
        if (fnName instanceof B1Bytes name) {
            Object recv = packed ? pair.rawAt(0) : pair.rawGet(0L);
            if (recv instanceof B1Object obj) {
                B1Callable target = tryResolveBytes(obj, name);
                if (target != null) return forwardOwnedPacked(target, obj, null, null, args);
            } else if (recv instanceof B1Bytes cls) {
                ClassDef def = classAtBytes(cls);
                B1Callable found = def == null ? null : def.methodAtBytes(this, name, name.symbol(this));
                if (found != null && found.isStatic && (found.visibility == 1 || callableFromScope(found))) {
                    if (!found.usesCalled || def.lower().equals(found.scope))
                        return forwardOwnedPacked(found, null, null, null, args);
                    if (!found.hasByRef)
                        return forwardOwnedPacked(found, null, null, def, args);
                }
            } else if (recv instanceof B1Closure closure && name.symbolKey().equals("__invoke")) {
                B1Closure bound = needsClosureBinding(closure) ? closure : null;
                return forwardOwnedPacked(closure.body.linked(this), closure.self, bound, null, args);
            }
        }
        return forwardOwnedSlow(pair, args);
    }

    private Object forwardOwnedBuiltinPacked(B1Builtin builtin, B1Array args) {
        if (builtin.hasByRef) return forwardOwnedBuiltinSlow(builtin, args);
        int n = args.size();
        if (n == 0) {
            B1Object.release(this, args);
            moved = builtin;
            return builtin.invoke0(this, null);
        }
        if (n == 1) {
            Object a0 = B1Object.retain(args.valueAt(0));
            B1Object.release(this, args);
            moved = builtin;
            return builtin.invoke1(this, null, a0);
        }
        if (n == 2) {
            Object a0 = B1Object.retain(args.valueAt(0));
            Object a1 = B1Object.retain(args.valueAt(1));
            B1Object.release(this, args);
            moved = builtin;
            return builtin.invoke2(this, null, a0, a1);
        }
        if (n == 3) {
            Object a0 = B1Object.retain(args.valueAt(0));
            Object a1 = B1Object.retain(args.valueAt(1));
            Object a2 = B1Object.retain(args.valueAt(2));
            B1Object.release(this, args);
            moved = builtin;
            return builtin.invoke3(this, null, a0, a1, a2);
        }
        return forwardOwnedBuiltinSlow(builtin, args);
    }

    private Object forwardOwnedBuiltinSlow(B1Builtin builtin, B1Array source) {
        Object[] args;
        try { args = builtin.namedArguments(this, source, 0, source.size()); }
        catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(this, source, ex)); throw ex; }
        for (Object arg : args) if (arg != B1Callable.OMITTED) B1Object.retain(arg);
        B1Object.release(this, source); // every element is counted again, so no destructor runs here
        moved = builtin;
        return switch (args.length) {
            case 0 -> builtin.invoke0(this, null);
            case 1 -> builtin.invoke1(this, null, args[0]);
            case 2 -> builtin.invoke2(this, null, args[0], args[1]);
            case 3 -> builtin.invoke3(this, null, args[0], args[1], args[2]);
            default -> builtin.invoke(this, null, args);
        };
    }

    private Object forwardOwnedPacked(B1Callable target, B1Object self, B1Closure boundClosure,
                                      ClassDef calledDef, B1Array args) {
        Object result = null;
        Throwable pending = null;
        try {
            if (target.hasByRef) {
                result = forwardByRef(target, self, boundClosure, args, 0, args.size());
            } else {
                if (boundClosure != null) setNextClosure(boundClosure);
                if (calledDef != null) classRuntime.prepareCallable(target, calledDef);
                int n = args.size();
                result = switch (n) {
                    case 0 -> target.invoke0(this, self);
                    case 1 -> target.invoke1(this, self, args.valueAt(0));
                    case 2 -> target.invoke2(this, self, args.valueAt(0), args.valueAt(1));
                    case 3 -> target.invoke3(this, self, args.valueAt(0), args.valueAt(1), args.valueAt(2));
                    default -> target.callSlice(this, self, args, 0, n);
                };
            }
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = B1Thrown.released(this, args, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(this, result, pending));
        return result;
    }

    private Object forwardOwnedSlow(Object value, Object source) {
        value = closureCallback(value);
        B1Builtin builtin = value instanceof B1Bytes name && source instanceof B1Array
                && functions.get(name.symbolKey()) instanceof B1Builtin b ? b : null;
        if (builtin != null) return forwardOwnedBuiltinSlow(builtin, (B1Array) source);
        Object result = null;
        Throwable pending = null;
        try { result = forward(value, source, null, null, false); }
        catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(this, source, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(this, result, pending));
        return result;
    }
    /**
     * The object of a [&$obj, 'method'] callable (its first element a reference), counted for the call as
     * ZEND_INIT_USER_CALL holds $this (ZEND_CALL_RELEASE_THIS): clearing $obj meanwhile destroys nothing in use. Null
     * for any other callable, whose object its callable value holds.
     */
    private B1Object referencedReceiver(Object value, B1Object self) {
        return self != null && value instanceof B1Array pair && pair.rawGet(0L) instanceof B1Ref
                ? (B1Object) B1Object.retain(self) : null;
    }
    private Object forwardSlow(Object value, Object source, Object offsetValue, Object lengthValue,boolean sliced) {
        if (!(source instanceof B1Array args)) throw error("TypeError",(sliced ? "array_slice(): Argument #1 ($array)" :
                "call_user_func_array(): Argument #2 ($args)") + " must be of type array, " + argumentType(source) + " given");
        int start = args.sliceStart(!sliced ? 0 : integral(offsetValue,"array_slice()",2,"offset"));
        int count = args.sliceLength(start,lengthValue == null ? Long.MAX_VALUE : integral(lengthValue,"array_slice()",3,"length","?int"));
        B1Callable target = callable(value);
        B1Object self = receiver(value);
        B1Object held = referencedReceiver(value, self);
        if (held == null) return forwardCall(target, self, value, args, start, count);
        Object result = null;
        Throwable pending = null;
        try { result = forwardCall(target, self, value, args, start, count); }
        catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(this, held, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(this, result, pending));
        return result;
    }
    record ResolvedCallable(B1Callable target, B1Object self) {}

    /**
     * Resolves a relative class callable ('self::m', 'static::m', 'parent::m', or ['self'|'static'|'parent', 'm'])
     * in the active caller's scope and called class, emitting PHP 8.2+'s deprecation diagnostic. Returns null when
     * {@code callback} does not name a relative class keyword.
     */
    ResolvedCallable resolveRelativeCallable(B1Builtin fn, Object callback, int index) {
        return resolveRelativeCallable(fn, callback, index, false);
    }
    /** nullable: the parameter takes null too (Z_PARAM_FUNC_OR_NULL: "a valid callback or null"). */
    ResolvedCallable resolveRelativeCallable(B1Builtin fn, Object callback, int index, boolean nullable) {
        Object resolved = relativeCallable(callback);
        if (resolved instanceof String reason) throw invalidCallback(fn, callback, index, nullable, reason);
        return (ResolvedCallable) resolved;
    }
    /**
     * zend_is_callable_ex of a relative callable: null when callback names no relative class, else the
     * {@link ResolvedCallable} (its deprecation emitted), or the reason (a String) it is not callable here.
     */
    Object relativeCallable(Object callback) {
        String rawClass, method;
        if (callback instanceof B1Bytes || callback instanceof String) {
            String text = callback.toString();
            int separator = text.indexOf("::");
            if (separator <= 0) return null;
            rawClass = text.substring(0, separator);
            method = text.substring(separator + 2);
        } else if (callback instanceof B1Array pair && pair.size() == 2 && pair.contains(0L) && pair.contains(1L)) {
            Object first = pair.get(0L), second = pair.get(1L);
            if (!(first instanceof B1Bytes || first instanceof String)
                    || !(second instanceof B1Bytes || second instanceof String)) return null;
            rawClass = first.toString();
            method = second.toString();
        } else {
            return null;
        }
        String rel = pl.codeloom.php.ir.AsciiCase.lower(rawClass);
        if (!rel.equals("self") && !rel.equals("static") && !rel.equals("parent")) return null;
        String scope = scope();
        ClassDef scopeDef = scope == null ? null : classDefinition(scope);
        if (scopeDef == null) {
            return "cannot access \"" + rel + "\" when no class scope is active";
        }
        ClassDef currentCalled = classRuntime.calledOrNull();
        if (rel.equals("parent") && scopeDef.parent() == null)
            return "cannot access \"parent\" when current class scope has no parent";
        ClassDef def = switch (rel) {
            case "self" -> scopeDef;
            case "parent" -> scopeDef.parent();
            default -> currentCalled != null ? currentCalled : scopeDef;
        };
        diagnostic("Deprecated", "Use of \"" + rel + "\" in callables is deprecated");
        ClassDef calledScope = currentCalled != null && currentCalled.isA(def) ? currentCalled : def;
        B1Frame active = frame();
        B1Object callerThis = active != null ? active.calledThis : null;
        B1Object recv = callerThis != null && callerThis.definition().isA(def) ? callerThis : null;
        String foldedMethod = folded(method);
        B1Callable found = def.method(this, foldedMethod);
        if ((found == null || (found.visibility == 4 && !scope.equals(found.scope))) && def.isA(scopeDef)) {
            B1Callable own = scopeDef.method(this, foldedMethod);
            if (own != null && own.visibility == 4 && scope.equals(own.scope)) found = own;
        }
        if (found == null) {
            B1Linkage.Abstract abs = def.link().abstracts.get(foldedMethod);
            if (abs != null) {
                return "cannot call abstract method " + abs.ownerName() + "::" + abs.name() + "()";
            }
            ResolvedCallable magic = relativeMagic(def, method, recv, calledScope);
            if (magic != null) return magic;
            return "class " + def.name() + " does not have a method \"" + method + "\"";
        }
        if (!callableFromScope(found)) {
            ResolvedCallable magic = relativeMagic(def, method, recv, calledScope);
            if (magic != null) return magic;
            return "cannot access "
                    + (found.visibility == 2 ? "protected" : "private") + " method " + found.display + "()";
        }
        if (!found.isStatic) {
            if (recv != null) return new ResolvedCallable(found, recv);
            return "non-static method " + found.display + "() cannot be called statically";
        }
        return new ResolvedCallable(B1CalledCallable.of(found, calledScope), null);
    }

    private ResolvedCallable relativeMagic(ClassDef def, String method, B1Object recv, ClassDef calledScope) {
        if (recv != null) {
            B1Callable call = def.sites().magicCall(this, method);
            if (call != null) return new ResolvedCallable(call, recv);
        }
        B1Callable callStatic = def.sites().magicCallStatic(this, method);
        if (callStatic != null) return new ResolvedCallable(B1CalledCallable.of(callStatic, calledScope), null);
        return null;
    }

    /** fn null: zend_call_function's "Invalid callback" of a callable it was given as a value (no parameter). */
    private B1Thrown invalidCallback(B1Builtin fn, Object callback, int index, boolean nullable, String reason) {
        if (fn == null) {
            String name = callback instanceof B1Array pair ? pair.get(0L) + "::" + pair.get(1L) : callback.toString();
            return error("Error", "Invalid callback " + name + ", " + reason);
        }
        return error("TypeError", fn.name + "(): Argument #" + (index + 1) + " ($" + fn.paramName(index)
                + ") must be a valid callback" + (nullable ? " or null" : "") + ", " + reason);
    }

    /** Forwards an owned argument array directly to a pre-resolved callable and receiver. */
    Object forwardResolvedOwned(B1Callable target, B1Object self, B1Array source) {
        Object result = null;
        Throwable pending = null;
        try { result = forwardCall(target, self, null, source, 0, source.size()); }
        catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(this, source, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(this, result, pending));
        return result;
    }

    /** Reflection invokes through Zend's internal caller. An attribute constructor instead gets the
     * type mode and diagnostic location of the attribute expression in its declaring file. */
    Object callReflected(B1Callable target, B1Object self, B1Closure closure, B1Array args,
                         pl.codeloom.php.ir.IrSourceSpan attribute) {
        B1Frame caller = frame();
        if (attribute != null || caller == null) {
            String file = attribute == null ? "[internal]" : attribute.file();
            B1Callable source = files.get(file);
            boolean strict = attribute != null && source != null && source.strictTypes;
            B1Frame host = B1Frame.host(caller, file, "newInstance", strict);
            host.internalCall = attribute == null;
            host.line = attribute == null ? 0 : attribute.line();
            current = host;
            try { return forwardCall(target, self, closure, args, 0, args.size()); }
            finally { pop(host); }
        }
        boolean internal = caller.internalCall;
        B1Closure pending = caller.nextClosure;
        caller.internalCall = true;
        try { return forwardCall(target, self, closure, args, 0, args.size()); }
        finally {
            caller.internalCall = internal;
            caller.nextClosure = pending;
        }
    }

    private Object forwardCall(B1Callable target, B1Object self, Object value, B1Array args, int start, int count) {
        if (value instanceof B1Closure closure) frame().nextClosure = closure;
        if (!args.packed()) {
            for (int i = start; i < start + count; i++) {
                if (args.keyAt(i) instanceof B1Bytes) return target.named(this,self,args,start,count);
            }
        }
        return target.callSlice(this,self,args,start,count);
    }
    /** The runtime declines a construct it does not model; neither a PHP error nor an internal fault. */
    public static final class Unsupported extends UnsupportedOperationException {
        Unsupported(String message) { super(message); }
    }
    /** The B1 runtime stops a request which reaches PHP behaviour it does not implement, instead of deviating. */
    public UnsupportedOperationException unsupported(String what) {
        return new Unsupported("B1 runtime does not implement " + what);
    }

    boolean isCallable(Object value) {
        if (value instanceof B1Closure) return true;
        if (value instanceof B1Bytes s) {
            String text = s.toString();
            int separator = text.indexOf("::");
            if (separator > 0) return staticCallableFromScope(text.substring(0, separator), text.substring(separator + 2));
            String key = s.symbolKey();
            return functions.containsKey(key.startsWith("\\") ? key.substring(1) : key);
        }
        if (value instanceof String s) {
            String key = folded(s);
            return functions.containsKey(key.startsWith("\\") ? key.substring(1) : key);
        }
        if (value instanceof B1Object obj) return obj.method(this,"__invoke") != null;
        if (value instanceof B1Array pair && pair.size() == 2 && pair.get(1L) instanceof B1Bytes name) {
            Object recv = pair.get(0L);
            if (recv instanceof B1Closure closure) return name.symbolKey().equals("__invoke")
                    || B1Reflection.closureMethod(this, closure, name.symbolKey()) != null;
            if (recv instanceof B1Object obj) {
                String lowerName = name.symbolKey();
                B1Callable fn = obj.method(this, lowerName);
                if (fn != null && callableFromScope(fn)) return true;
                String scope = scope();
                if (scope != null && (fn == null || !scope.equals(fn.scope)) && !scope.equals(obj.type)) {
                    ClassDef scopeDef = findClass(this, scope);
                    if (scopeDef != null && obj.definition().isA(scopeDef)) {
                        B1Callable own = scopeDef.method(this, lowerName);
                        if (own != null && own.visibility == 4 && scope.equals(own.scope)) return true;
                    }
                }
                return obj.method(this, "__call") != null;
            }
            if (recv instanceof B1Bytes cls) return staticCallableFromScope(cls.toString(), name.toString());
        }
        return false;
    }
    /** [$closure, '__invoke'] calls the closure itself (zend_closure_get_method): its $this, scope and captures. */
    static Object closureCallback(Object value) {
        if (value instanceof B1Array pair && pair.size() == 2 && pair.get(0L) instanceof B1Closure closure) {
            Object name = pair.get(1L);
            if ((name instanceof B1Bytes || name instanceof String) && name.toString().equalsIgnoreCase("__invoke")) return closure;
        }
        return value;
    }
    /**
     * zend_is_callable_ex at the calling user frame, as is_callable() asks it: relative class names (self, parent,
     * static) resolve against the caller's scope and called class with their deprecations, a method name may be
     * class-qualified ('parent::f'), and a Closure's methods include __invoke (zend_closure_get_method).
     */
    boolean isCallableAtFrame(Object value) {
        if (value instanceof B1Ref ref) value = ref.get();
        if (value instanceof B1Bytes || value instanceof String) {
            String text = value.toString();
            // a function name has no "::"; zend_is_callable_check_func splits a method's at the last one
            if (text.indexOf("::") < 0) return isCallable(value);
            return callableMethod(text, null, null, false);
        }
        if (value instanceof B1Array pair) {
            if (pair.size() != 2 || !pair.contains(0L) || !pair.contains(1L)) return false;
            Object target = pair.get(0L), method = pair.get(1L);
            if (!(method instanceof B1Bytes || method instanceof String)) return false;
            if (target instanceof B1Bytes || target instanceof String) {
                CallableClass named = callableClass(target.toString(), scopeDefinition(), null, false);
                return named != null && callableMethod(method.toString(), named.calling, named.object, named.strict, named.calling);
            }
            if (target instanceof B1Closure) {
                String name = method.toString();
                if (name.indexOf("::") < 0) {
                    String lower = folded(name);
                    return lower.equals("__invoke") || classDefinition("closure").method(this, lower) != null;
                }
                return callableMethod(name, classDefinition("closure"), null, false, classDefinition("closure"));
            }
            if (target instanceof B1Object obj) return callableMethod(method.toString(), obj.definition(), obj, false, obj.definition());
            return false;
        }
        return isCallable(value);
    }
    private ClassDef scopeDefinition() {
        String scope = scope();
        return scope == null ? null : classDefinition(scope);
    }
    /** The caller's $this (zend_get_this_object), when its frame keeps it. */
    private B1Object frameThis() {
        B1Frame at = frame();
        return at == null ? null : at.calledThis;
    }
    /** zend_is_callable_check_class's outcome: the calling scope, the object it binds and strict_class. */
    private record CallableClass(ClassDef calling, B1Object object, boolean strict) {
    }
    /** zend_is_callable_check_class: null when the class cannot be named here. */
    private CallableClass callableClass(String name, ClassDef scope, B1Object object, boolean suppress) {
        String lower = folded(name);
        switch (lower) {
            case "self" -> {
                if (scope == null) return null;
                if (!suppress) diagnostic("Deprecated", "Use of \"self\" in callables is deprecated");
                return new CallableClass(scope, object != null ? object : frameThis(), false);
            }
            case "parent" -> {
                if (scope == null || scope.parent() == null) return null;
                if (!suppress) diagnostic("Deprecated", "Use of \"parent\" in callables is deprecated");
                return new CallableClass(scope.parent(), object != null ? object : frameThis(), true);
            }
            case "static" -> {
                ClassDef called = classRuntime.calledOrNull();
                if (called == null) return null;
                if (!suppress) diagnostic("Deprecated", "Use of \"static\" in callables is deprecated");
                return new CallableClass(called, object != null ? object : frameThis(), true);
            }
            default -> {
                ClassDef def = classRuntime.lookup(name, true);
                if (def == null) return null;
                ClassDef frameScope = scopeDefinition();
                if (frameScope != null && object == null) {
                    B1Object self = frameThis();
                    if (self != null && self.definition().isA(frameScope) && frameScope.isA(def)) object = self;
                }
                return new CallableClass(def, object, true);
            }
        }
    }
    private boolean callableMethod(String callable, ClassDef origin, B1Object object, boolean strict) {
        return callableMethod(callable, origin, object, strict, origin);
    }
    /** zend_is_callable_check_func for a method: origin (ce_org) is the class an array callback names, or null. */
    private boolean callableMethod(String callable, ClassDef origin, B1Object object, boolean strict, ClassDef calling) {
        int colon = callable.lastIndexOf("::");
        String method;
        if (colon >= 0 && callable.indexOf(':', colon + 2) < 0) {
            if (colon == 0) return false;
            ClassDef scope = origin != null ? origin : scopeDefinition();
            CallableClass named = callableClass(callable.substring(0, colon), scope, object, origin != null);
            if (named == null) return false;
            if (origin != null && !origin.isA(named.calling)) return false;
            if (origin != null) {
                diagnostic("Deprecated", "Callables of the form [\"" + origin.name() + "\", \"" + callable + "\"] are deprecated");
            }
            calling = named.calling;
            object = named.object;
            strict = named.strict;
            method = callable.substring(colon + 2);
        } else if (origin != null) {
            method = callable;
        } else {
            return false;
        }
        String lower = folded(method);
        B1Callable fn = calling.method(this, lower);
        if (strict && lower.equals("__construct")) return fn != null;
        if (fn == null && calling.link().abstracts.containsKey(lower)) return false;
        if (fn != null && !strict) {
            // ZEND_ACC_CHANGED: the scope's own private method of that name, which a subclass redeclared
            ClassDef scope = scopeDefinition();
            ClassDef owner = fn.scope == null ? null : classDefinition(fn.scope);
            if (scope != null && owner != null && owner != scope && owner.isA(scope)) {
                B1Callable own = scope.method(this, lower);
                if (own != null && own.visibility == 4 && scope.lower().equals(own.scope)) fn = own;
            }
        }
        if (fn != null && fn.visibility != 1 && (object != null ? calling.method(this, "__call") != null
                : calling.method(this, "__callstatic") != null) && !callableFromScope(fn)) fn = null;
        if (fn == null) {
            // get_function_via_handler: __call on the object a callback names, else zend_std_get_static_method
            if (object != null && calling == origin) {
                if (origin.lower().equals("closure")) return lower.equals("__invoke");
                return calling.method(this, "__call") != null;
            }
            B1Object self = frameThis();
            return calling.method(this, "__call") != null && self != null && self.definition().isA(calling)
                    || calling.method(this, "__callstatic") != null;
        }
        if (object == null && !fn.isStatic) return false;
        return callableFromScope(fn);
    }
    private boolean staticCallableFromScope(String cls, String method) {
        ClassDef def = classRuntime.lookup(cls, true);
        if (def == null) return false;
        String foldedMethod = folded(method);
        B1Callable fn = def.method(this, foldedMethod);
        if (fn != null) {
            if (callableFromScope(fn)) return fn.isStatic;
            return def.method(this, "__callstatic") != null;
        }
        if (def.link().abstracts.containsKey(foldedMethod)) return false;
        return def.method(this, "__callstatic") != null;
    }
    /** A callable string naming a method ('Class::method'). */
    static boolean scopedName(B1Bytes name) { return name.isScoped(); }
    /** The callable a value names, ready to call: a lazily linked function comes back linked (see B1LazyCallable), so
     * a closure's or a callback's warm call does not pass through its stub. */
    public B1Callable callable(Object value) {
        if (value instanceof B1Object obj) return resolve(obj,"__invoke","__invoke");
        if (value instanceof B1Closure closure) return closure.body.linked(this);
        if (value instanceof B1Bytes name && scopedName(name)) {
            int separator = name.toString().indexOf("::");
            if (separator > 0) {
                B1Callable fn = staticCallable(name.toString().substring(0, separator), name.toString().substring(separator + 2));
                if (fn != null) return fn;
                throw error("Error", "Value of type " + typeName(value) + " is not callable");
            }
            throw error("Error", "Value of type " + typeName(value) + " is not callable");
        }
        if (value instanceof B1Bytes name) {
            String key = name.symbolKey();
            return key.startsWith("\\") ? function(this, key.substring(1)).linked(this) : function(this, key, name.symbol(this));
        }
        if (value instanceof String name) {
            String key = folded(name);
            return function(this, key.startsWith("\\") ? key.substring(1) : key).linked(this);
        }
        if (value instanceof B1Array pair && pair.size() == 2 && pair.get(1L) instanceof B1Bytes name) {
            Object receiver = pair.get(0L);
            if (receiver instanceof B1Closure closure) {
                if (name.symbolKey().equals("__invoke")) return closure.body.linked(this);
                B1Callable method = B1Reflection.closureMethod(this, closure, name.symbolKey());
                if (method != null) return method;
            }
            if (receiver instanceof B1Object obj) return resolve(obj, name.symbolKey(), name.toString(), name.symbol(this));
            if (receiver instanceof B1Bytes cls) {
                ClassDef def = classAt(cls.symbolKey(), cls.symbol(this));
                B1Callable fn = def == null ? null : def.methodAt(this, name.symbolKey(), name.symbol(this));
                if (fn != null && fn.isStatic && callableFromScope(fn)) return B1CalledCallable.of(fn, def);
                fn = staticCallable(cls.toString(), name.toString());
                if (fn != null) return fn;
            }
        }
        if (value instanceof B1BoundCallable bound) return bound.target;
        throw error("Error", "Value of type " + typeName(value) + " is not callable");
    }
    /** 'Class::method' or [Class, 'method'] of a static method (the class autoloads): zend_is_callable's errors. */
    private B1Callable staticCallable(String cls, String method) {
        ClassDef def = classRuntime.reference(cls, true);
        String foldedMethod = folded(method);
        B1Callable fn = def.method(this, foldedMethod);
        if (fn == null) {
            B1Linkage.Abstract abs = def.link().abstracts.get(foldedMethod);
            if (abs != null) throw error("Error", "Cannot call abstract method " + abs.ownerName() + "::" + abs.name() + "()");
            B1Callable magic = def.sites().magicCallStatic(this, method);
            if (magic != null) return B1CalledCallable.of(magic, def);
            throw error("Error", "Call to undefined method " + def.name() + "::" + method + "()");
        }
        if (!callableFromScope(fn)) {
            B1Callable magic = def.sites().magicCallStatic(this, method);
            if (magic != null) return B1CalledCallable.of(magic, def);
            visible(fn);
        }
        if (!fn.isStatic) throw error("Error", "Non-static method " + fn.display + "() cannot be called statically");
        return B1CalledCallable.of(fn, def);
    }
    public B1Object receiver(Object value) {
        if (value instanceof B1Closure closure) return closure.self;
        if (value instanceof B1Object obj) return obj;
        if (value instanceof B1BoundCallable bound) return bound.self;
        return value instanceof B1Array pair && pair.get(0L) instanceof B1Object obj ? obj : null;
    }
    public B1Object allocateDynamic(Object name) {
        String cls = string(name);
        return allocate(name instanceof B1Bytes bytes ? bytes.symbolKey() : folded(cls), cls);
    }
    public Object eval(Object code,B1Object self,int budget,boolean extended) {
        return pl.codeloom.php.b1.B1Compiler.eval(this, stringBytes(code), new pl.codeloom.php.ir.IrSourceSpan(frame().file(), current.line),self,budget,extended);
    }
    public static boolean truth(Object value) {
        if (value instanceof Boolean flag) return flag;
        if (value instanceof Long n) return n != 0;
        return truthSlow(value);
    }
    private static boolean truthSlow(Object value) {
        if (value == null) return false;
        if (value instanceof B1Bytes text) return text.truth();
        if (value instanceof B1Array a) return a.size() != 0;
        if (value instanceof Double d) return d != 0;
        if (value instanceof String text) return !text.isEmpty() && !text.equals("0");
        if (value instanceof Number n) return n.doubleValue() != 0;
        if (value instanceof B1InternalObject obj && obj.internal() instanceof B1XmlState.SxeHandle sxe)
            return B1SimpleXmlClasses.boolCast(sxe);
        return true;
    }
    public B1Array occupiedAppend() { throw error("Error",B1Array.OCCUPIED); }
    B1Array writableArray(Object old) {
        if (old instanceof B1Array a) return a.writable();
        if (old == null) return new B1Array(0);
        if (Boolean.FALSE.equals(old)) {
            diagnostic("Deprecated","Automatic conversion of false to array is deprecated");
            return new B1Array(0);
        }
        if (old instanceof B1Object || old instanceof B1Closure) throw error("Error","Cannot use object of type " + typeName(old) + " as array");
        if (old instanceof B1Bytes || old instanceof String) throw error("Error","[] operator not supported for strings");
        throw error("Error","Cannot use a scalar value as an array");
    }
    Object arrayKey(Object key) {
        if (key instanceof Long) return key;
        if (key instanceof B1Bytes b) return b.arrayKey();
        if (key instanceof B1Array || key instanceof B1Object || key instanceof B1Closure)
            throw error("TypeError","Cannot access offset of type " + typeName(key) + " on array");
        if (key instanceof pl.codeloom.php.core.PhpResource r) return B1Resources.offset(this, r);
        if (key instanceof Double d) integer(d);
        return B1Array.key(key);
    }

    public Object dim(Object base, Object key, boolean quiet) {
        if (base instanceof B1Array a) return a.dim(this, key, quiet);
        return dimSlow(base, key, quiet);
    }
    /** Fast array dim read for a compile-time B1Bytes literal key (avoids Long/Object dispatch in hot loops). */
    public Object dimBytes(Object base, B1Bytes key, boolean quiet) {
        if (base instanceof B1Array a) return a.dimBytes(this, key, quiet);
        return dimSlow(base, key, quiet);
    }
    public Object dimLong(Object base, long key, boolean quiet) {
        if (base instanceof B1Array a) return a.dimLong(this, key, quiet);
        return dimSlow(base, Long.valueOf(key), quiet);
    }
    Object dimMissing(Object key, boolean quiet) {
        if (!quiet) {
            Object canonical = key instanceof Long ? key : key instanceof B1Bytes b ? b.arrayKey() : key;
            diagnostic("Warning", "Undefined array key " +
                    (canonical instanceof String || canonical instanceof B1Bytes ? "\"" + canonical + "\"" : canonical));
        }
        return null;
    }
    Object dimSlow(Object base, Object key, boolean quiet) {
        if (base instanceof B1Array a) {
            key = arrayKey(key);
            Object v = a.getOrMissing(key);
            if (v != B1Array.MISSING) return v;
            if (!quiet) diagnostic("Warning", "Undefined array key " +
                    (key instanceof String || key instanceof B1Bytes ? "\"" + key + "\"" : key));
            return null;
        }
        if (base instanceof B1Bytes || base instanceof String) {
            byte[] bytes = B1Bytes.bytes(base);
            Long offset = stringOffset(key,quiet);
            if (offset == null) {
                if (quiet) return null;
                throw error("TypeError","Cannot access offset of type " + typeName(key) + " on string");
            }
            long index = offset < 0 ? bytes.length + offset : offset;
            if (index >= 0 && index < bytes.length) return B1Bytes.of(new byte[]{bytes[(int)index]});
            if (quiet) return null;
            diagnostic("Warning","Uninitialized string offset " + offset);
            return B1Bytes.ofUtf8("");
        }
        if (base instanceof B1Object || base instanceof B1Closure) {
            if (base instanceof B1InternalObject in) {
                Object state = in.internal();
                if (state instanceof B1XmlState.SxeHandle) return B1SimpleXmlClasses.readDim(this, in, key, quiet);
                if (state instanceof B1XmlState.DomListHandle || state instanceof B1XmlState.DomMapHandle)
                    return B1DomProps.readDim(this, in, key);
            }
            if (base instanceof B1PdoRow row) return row.column(string(key));
            // zend_std_read_dimension: BP_VAR_IS asks offsetExists first
            B1Object obj = arrayAccess(base);
            return !quiet || offsetExists(obj, key) ? offsetGet(obj, key) : null;
        }
        if (!quiet) diagnostic("Warning", "Trying to access array offset on " + typeName(base));
        return null;
    }
    /** ZEND_ISSET_ISEMPTY_DIM_OBJ for isset(): arrays check the table directly; ArrayAccess asks offsetExists. */
    public boolean issetDimBytes(Object base, B1Bytes key) {
        if (base instanceof B1Array a) return a.issetBytes(this, key);
        return issetDimSlow(base, key);
    }
    public boolean issetDim(Object base, Object key) {
        if (base instanceof B1Array a) {
            if (key instanceof B1Bytes text) return a.issetBytes(this, text);
            return issetArrayNonBytes(a, key);
        }
        return issetDimSlow(base, key);
    }
    public boolean issetDimLong(Object base, long key) {
        if (base instanceof B1Array a) { Object v = a.getLongOrMissing(key); return v != B1Array.MISSING && v != null; }
        return issetDimSlow(base, Long.valueOf(key));
    }
    /** 1-entry array lookup cache: eliminates the second hash probe in isset($a[$k])/$a[$k] and array_key_exists/$a[$k]. */
    B1Array lastArray;
    B1Bytes lastKey;
    int lastVersion, lastPos;
    /** Small packed-array freelist (capacity 2..4) to recycle short-lived variadic/magic/preg/trace arrays. */
    private final B1Array[] smallArrayPool = new B1Array[16];
    private int smallArrayTop;
    B1Array borrowSmallArray() {
        int top = smallArrayTop;
        if (top > 0) {
            B1Array a = smallArrayPool[--top];
            smallArrayPool[top] = null;
            smallArrayTop = top;
            return a;
        }
        return new B1Array(4);
    }
    void recycleSmallArray(B1Array a) {
        int top = smallArrayTop;
        if (top < smallArrayPool.length) {
            smallArrayPool[top] = a;
            smallArrayTop = top + 1;
        }
    }

    /** LIFO freelist for short-lived spread / named-arg B1ArgCollector instances (safe under recursion). */
    private final B1ArgCollector[] argCollectorPool = new B1ArgCollector[16];
    private int argCollectorTop;
    B1ArgCollector borrowArgCollector() {
        int top = argCollectorTop;
        if (top > 0) {
            B1ArgCollector c = argCollectorPool[--top];
            argCollectorPool[top] = null;
            argCollectorTop = top;
            return c;
        }
        return new B1ArgCollector();
    }
    void recycleArgCollector(B1ArgCollector c) {
        int top = argCollectorTop;
        if (top < argCollectorPool.length) {
            argCollectorPool[top] = c;
            argCollectorTop = top + 1;
        }
    }

    /** Cached symbol id for "__invoke" in this request's symbol registry (-1 until first invokable object lookup). */
    private int invokableSym = -1;
    private int invokableSymbol() {
        int id = invokableSym;
        return id >= 0 ? id : (invokableSym = symbols().of("__invoke"));
    }

    /** Per-context bounded cache of sealed B1Bytes for property/method names passed to magic handlers. */
    private static final int MAGIC_NAME_CACHE_MAX = 4096;
    private String[] magicNameKeys;
    private B1Bytes[] magicNameVals;
    private int magicNameCount;

    B1Bytes magicNameBytes(String name) {
        if (name.isEmpty()) return B1Bytes.EMPTY;
        String[] ks = magicNameKeys;
        if (ks != null) {
            int mask = ks.length - 1;
            int h = name.hashCode();
            int s = (h ^ (h >>> 16)) & mask;
            for (String k; (k = ks[s]) != null; s = (s + 1) & mask) {
                if (k == name || k.equals(name)) return magicNameVals[s];
            }
        }
        return magicNameBytesSlow(name);
    }

    private B1Bytes magicNameBytesSlow(String name) {
        B1Bytes bytes = B1Bytes.ofUtf8(name).sealed();
        if (magicNameCount >= MAGIC_NAME_CACHE_MAX) return bytes;
        if (magicNameKeys == null) {
            magicNameKeys = new String[64];
            magicNameVals = new B1Bytes[64];
        } else if ((magicNameCount + 1) * 2 > magicNameKeys.length) {
            int nextCap = magicNameKeys.length * 2;
            String[] nk = new String[nextCap];
            B1Bytes[] nv = new B1Bytes[nextCap];
            int nm = nextCap - 1;
            for (int i = 0; i < magicNameKeys.length; i++) {
                String k = magicNameKeys[i];
                if (k == null) continue;
                int h = k.hashCode();
                int at = (h ^ (h >>> 16)) & nm;
                while (nk[at] != null) at = (at + 1) & nm;
                nk[at] = k;
                nv[at] = magicNameVals[i];
            }
            magicNameKeys = nk;
            magicNameVals = nv;
        }
        int mask = magicNameKeys.length - 1;
        int h = name.hashCode();
        int at = (h ^ (h >>> 16)) & mask;
        while (magicNameKeys[at] != null) at = (at + 1) & mask;
        magicNameKeys[at] = name;
        magicNameVals[at] = bytes;
        magicNameCount++;
        return bytes;
    }

    private boolean issetArrayNonBytes(B1Array a, Object key) {
        Object v = key instanceof Long n ? a.getLongOrMissing(n.longValue()) : a.getOrMissing(arrayKey(key));
        return v != B1Array.MISSING && v != null;
    }
    private boolean issetDimSlow(Object base, Object key) {
        if (base instanceof B1Object || base instanceof B1Closure) {
            if (base instanceof B1InternalObject in) {
                Object state = in.internal();
                if (state instanceof B1SplArrayState) return B1SplArrays.issetDim(this, in, key);
                if (state instanceof B1XmlState.SxeHandle) return B1SimpleXmlClasses.issetDim(this, in, key);
                if (state instanceof B1XmlState.DomListHandle || state instanceof B1XmlState.DomMapHandle)
                    return B1DomProps.issetDim(this, in, key);
            }
            if (base instanceof B1PdoRow row) return row.column(string(key)) != null;
            return offsetExists(arrayAccess(base), key);
        }
        return dimSlow(base, key, true) != null;
    }

    // ================================================================ ArrayAccess (zend_std_*_dimension)

    /** The ArrayAccess object behind a dimension; any other object cannot be used as an array. */
    B1Object arrayAccess(Object base) {
        if (base instanceof B1Object obj && instanceOf(obj, "arrayaccess")) return obj;
        throw error("Error", "Cannot use object of type " + typeName(base) + " as array");
    }
    /** Calls one ArrayAccess method with the object held for the call. Returns the owned result. */
    private Object offsetCall(B1Object obj, String method, Object key, Object value, boolean withValue) {
        B1Callable fn = obj.method(this, method);
        B1Object.retain(obj);
        Throwable pending = null;
        Object result = null;
        try { result = withValue ? fn.invoke2(this, obj, key, value) : fn.invoke1(this, obj, key); }
        catch (Throwable ex) { pending = ex; }
        try { B1Object.release(this, obj); } catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
        if (pending != null) {
            try { B1Object.release(this, result); } catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
            B1Thrown.propagate(pending);
        }
        return result;
    }
    /** offsetGet's result, borrowed (the frame keeps it). */
    Object offsetGet(B1Object obj, Object key) {
        if (B1WeakClasses.isMap(obj)) return keep(B1WeakClasses.readDimension(this, (B1InternalObject) obj, key));
        Object got = keep(offsetCall(obj, "offsetget", key, null, false));
        return got instanceof B1Ref ref ? ref.get() : got;
    }
    boolean offsetExists(B1Object obj, Object key) {
        if (B1WeakClasses.isMap(obj)) return B1WeakClasses.hasDimension(this, (B1InternalObject) obj, key);
        Object result = offsetCall(obj, "offsetexists", key, null, false);
        try { return truth(result instanceof B1Ref ref ? ref.get() : result); } finally { B1Object.release(this, result); }
    }
    void offsetSet(Object base, Object key, Object value) { offsetSet(base, key, key == null, value); }
    /** write_dimension: an append ($obj[] = v) passes ArrayAccess::offsetSet a null offset, as an explicit null does;
     * a WeakMap tells the two apart. */
    void offsetSet(Object base, Object key, boolean append, Object value) {
        finishDiagnostic();
        if (base instanceof B1PdoRow) throw error("Error", append ? "Cannot append to PDORow offset" : "Cannot write to PDORow offset");
        if (base instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.writeDim(this, in, append ? null : key, value);
            return;
        }
        if (B1WeakClasses.isMap(base)) {
            if (append) B1WeakClasses.append(this, (B1InternalObject) base);
            B1WeakClasses.writeDimension(this, (B1InternalObject) base, key, value);
            return;
        }
        B1Object.release(this, offsetCall(arrayAccess(base), "offsetset", append ? null : key, value, true));
    }
    public B1Ref temporaryPlace(Object value) {
        if (value instanceof B1Ref ref) return ref;
        B1Ref place = new B1Ref();
        place.adopt(B1Object.retain(value));
        return keep(place);
    }
    public void offsetUnset(Object base, Object key) {
        if (base instanceof B1PdoRow) throw error("Error", "Cannot unset PDORow offset");
        if (base instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.unsetDim(this, in, key);
            return;
        }
        if (B1WeakClasses.isMap(base)) {
            B1WeakClasses.unsetDimension(this, (B1InternalObject) base, key);
            return;
        }
        B1Object.release(this, offsetCall(arrayAccess(base), "offsetunset", key, null, false));
    }
    /** FETCH_DIM_W/RW/UNSET of an ArrayAccess element: offsetGet's result in a temporary place, so a write
     * through it changes nothing unless offsetGet returned a reference or an object. */
    B1Ref offsetPlace(Object base, Object key) {
        return offsetPlace(base, key, false);
    }
    /** FETCH_DIM_W of an append ($obj[][k] = v, $obj[] as a place): offsetGet(null), a WeakMap's Error. */
    B1Ref offsetAppendPlace(Object base) {
        if (B1WeakClasses.isMap(base)) return B1WeakClasses.dimPlace(this, (B1InternalObject) base, null, true);
        return offsetPlace(base, null, false);
    }
    /** FETCH_DIM_UNSET of an object's element (unset($obj[k][...])). */
    B1Ref offsetUnsetPlace(Object base, Object key) {
        if (B1WeakClasses.isMap(base)) return B1WeakClasses.unsetPlace(this, (B1InternalObject) base, key);
        return offsetPlace(base, key);
    }
    B1Ref offsetPlace(Object base, Object key, boolean rw) {
        if (base instanceof B1InternalObject in) {
            if (B1SplArrays.hasNativeOffsetGet(this, in)) return B1SplArrays.dimPlace(this, in, key, rw);
            if (in.internal() instanceof B1XmlState.SxeHandle) return B1SimpleXmlClasses.dimPlace(this, in, key);
            if (in.internal() instanceof B1WeakClasses.WeakMapState) return B1WeakClasses.dimPlace(this, in, key, false);
        }
        B1Object obj = arrayAccess(base);
        B1Callable fn = obj.method(this, "offsetget");
        returnRef = fn != null && fn.returnsByRef;
        Object got;
        try {
            got = offsetCall(obj, "offsetget", key, null, false);
        } finally {
            returnRef = false;
        }
        if (got instanceof B1Ref ref) return keep(ref);
        if (!(got instanceof B1Object)) diagnostic("Notice", "Indirect modification of overloaded element of "
                + obj.definition().name() + " has no effect");
        B1Ref temp = new B1Ref();
        temp.adopt(got);
        return keep(temp);
    }
    /** zend_binary_assign_op_obj_dim: offsetGet, the operator, offsetSet. The result is borrowed. */
    Object offsetCompound(Object base, Object key, int opcode, Object value) {
        if (B1WeakClasses.isMap(base)) return B1WeakClasses.compound(this, (B1InternalObject) base, key, false, opcode, value);
        B1Object obj = arrayAccess(base);
        Object result = keep(arithmetic(opcode, offsetGet(obj, key), value));
        offsetSet(obj, key, result);
        return result;
    }
    Long stringOffset(Object key,boolean quiet) {
        if (key instanceof Long index) return index;
        if (key instanceof B1Bytes || key instanceof String) {
            byte[] bytes = B1Bytes.bytes(key);
            if (pl.codeloom.php.ir.PhpNumericString.parse(bytes,false) instanceof Long index) return index;
            if (!quiet && pl.codeloom.php.ir.PhpNumericString.parse(bytes,true) instanceof Long index) {
                diagnostic("Warning","Illegal string offset \"" + key + "\""); return index;
            }
            return null;
        }
        if (key == null || key instanceof Boolean || key instanceof Double) {
            if (!quiet) diagnostic("Warning","String offset cast occurred");
            if (key instanceof Double d) return quiet ? integer(d) : (long)d.doubleValue();
            return Boolean.TRUE.equals(key) ? 1L : 0L;
        }
        return null;
    }
    byte[] stringBytes(Object value) {
        if (value instanceof B1Bytes b) return b.raw();
        if (value instanceof Long n) return B1Bytes.ofLong(n).raw();
        if (!(value instanceof B1Object obj)) return B1Bytes.bytes(value instanceof B1Bytes ? value : string(value));
        Object result = convertObject(obj);
        try { return B1Bytes.bytes(result instanceof B1Bytes ? result : string(result)); }
        finally { B1Object.release(this,result); }
    }
    private static boolean identical(Object a, Object b) {
        if (a == b) return !(a instanceof Double d && d.isNaN());
        // IEEE equality: NAN !== NAN, 0.0 === -0.0 (Double.equals compares bits).
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() == y.doubleValue();
        if (a instanceof String && b instanceof B1Bytes || a instanceof B1Bytes && b instanceof String)
            return Arrays.equals(B1Bytes.bytes(a),B1Bytes.bytes(b));
        if (a instanceof B1Array x && b instanceof B1Array y) {
            int n = x.size();
            if (n != y.size()) return false;
            if (x.packed() && y.packed()) {
                if (x.hasLongs() && y.hasLongs()) {
                    for (int i = 0; i < n; i++) if (x.longAt(i) != y.longAt(i)) return false;
                    return true;
                }
                for (int i = 0; i < n; i++) if (!identical(x.valueAt(i), y.valueAt(i))) return false;
                return true;
            }
            for (int i = 0; i < n; i++) {
                if (!x.sameKeyAt(y, i) || !identical(x.valueAt(i), y.valueAt(i))) return false;
            }
            return true;
        }
        return Objects.equals(a,b);
    }

    // Comparison opcodes as static final ints: generated code passes a constant opcode, so once compare/test
    // inline, C2 folds these if-chains to one compare (a switch over OPERATORS[opcode] loads the array, the enum
    // and the switch map on every call).
    private static final int OP_IDENTICAL = pl.codeloom.php.ir.IrUnit.Operator.IDENTICAL.ordinal(),
            OP_NOT_IDENTICAL = pl.codeloom.php.ir.IrUnit.Operator.NOT_IDENTICAL.ordinal(),
            OP_EQ = pl.codeloom.php.ir.IrUnit.Operator.EQ.ordinal(), OP_NE = pl.codeloom.php.ir.IrUnit.Operator.NE.ordinal(),
            OP_LT = pl.codeloom.php.ir.IrUnit.Operator.LT.ordinal(), OP_LE = pl.codeloom.php.ir.IrUnit.Operator.LE.ordinal(),
            OP_GT = pl.codeloom.php.ir.IrUnit.Operator.GT.ordinal(), OP_GE = pl.codeloom.php.ir.IrUnit.Operator.GE.ordinal();
    public Object compare(Object a, Object b, int opcode) {
        if (a instanceof Long x && b instanceof Long y) {
            long l = x, r = y;
            if (opcode == OP_LT) return l < r;
            if (opcode == OP_LE) return l <= r;
            if (opcode == OP_GT) return l > r;
            if (opcode == OP_GE) return l >= r;
            if (opcode == OP_IDENTICAL || opcode == OP_EQ) return l == r;
            if (opcode == OP_NOT_IDENTICAL || opcode == OP_NE) return l != r;
            throw new IllegalArgumentException(OPERATORS[opcode].name());
        }
        return compareSlow(a, b, opcode);
    }
    public Object spaceship(Object a, Object b) {
        if (a instanceof Long x && b instanceof Long y) {
            int cmp = Long.compare(x.longValue(), y.longValue());
            return cmp == 0 ? B1Frame.L0 : cmp > 0 ? B1Frame.L1 : Long.valueOf(-1L);
        }
        int cmp = order(a, b);
        return cmp == 0 ? B1Frame.L0 : cmp > 0 ? B1Frame.L1 : Long.valueOf(-1L);
    }
    /** A comparison in a branch condition. */
    public boolean test(Object a, Object b, int opcode) {
        if (a instanceof Long x && b instanceof Long y) return testLongs(x, y, opcode);
        if (a instanceof Double x && b instanceof Double y && opcode != OP_IDENTICAL && opcode != OP_NOT_IDENTICAL)
            return testDoubles(x, y, opcode);
        return truth(compareSlow(a, b, opcode));
    }
    private static boolean testLongs(long l, long r, int opcode) {
        if (opcode == OP_LT) return l < r;
        if (opcode == OP_LE) return l <= r;
        if (opcode == OP_GT) return l > r;
        if (opcode == OP_GE) return l >= r;
        if (opcode == OP_IDENTICAL || opcode == OP_EQ) return l == r;
        if (opcode == OP_NOT_IDENTICAL || opcode == OP_NE) return l != r;
        throw new IllegalArgumentException(OPERATORS[opcode].name());
    }
    private static boolean testDoubles(double l, double r, int opcode) {
        if (opcode == OP_LT) return l < r;
        if (opcode == OP_LE) return l <= r;
        if (opcode == OP_GT) return l > r;
        if (opcode == OP_GE) return l >= r;
        if (opcode == OP_EQ) return l == r;
        if (opcode == OP_NE) return l != r;
        throw new IllegalArgumentException(OPERATORS[opcode].name());
    }
    public static boolean identicalTest(Object a, Object b) {
        if (a instanceof Long x) return b instanceof Long y && x.longValue() == y.longValue();
        if (a == null || b == null || a instanceof Boolean || b instanceof Boolean) return a == b;
        return identicalTestSlow(a, b);
    }
    /** Fast comparison of a boxed Object against an unboxed long (avoids boxing right in e.g. $a['n'] >= $count). */
    public boolean testObjLong(Object left, long right, int opcode) {
        if (left instanceof Long x) return testLongs(x.longValue(), right, opcode);
        return test(left, B1Frame.boxLong(right), opcode);
    }
    public static boolean identicalObjLong(Object left, long right) {
        return left instanceof Long x && x.longValue() == right;
    }
    private static boolean identicalTestSlow(Object a, Object b) {
        if (a == b) return !(a instanceof Double d && d.isNaN());
        if (a == null || b == null) return false;
        return identical(a, b);
    }
    /** === and !== */
    public static Object identical(Object a, Object b, boolean same) {
        if (a == b) return (a instanceof Double d && d.isNaN()) != same;
        if (a == null || b == null) return !same;
        if (a instanceof Long x) return (b instanceof Long y && x.longValue() == y.longValue()) == same;
        return identical(a, b) == same;
    }
    private Object compareSlow(Object a, Object b, int opcode) {
        var op = OPERATORS[opcode];
        if (op == pl.codeloom.php.ir.IrUnit.Operator.IDENTICAL || op == pl.codeloom.php.ir.IrUnit.Operator.NOT_IDENTICAL)
            return identical(a,b) == (op == pl.codeloom.php.ir.IrUnit.Operator.IDENTICAL);
        // zend_compile_greater: $a > $b is $b < $a, and $a >= $b is $b <= $a.
        return switch (op) {
            case LT -> order(a,b) < 0;
            case LE -> order(a,b) <= 0;
            case GT -> order(b,a) < 0;
            case GE -> order(b,a) <= 0;
            case EQ -> order(a,b) == 0;
            case NE -> order(a,b) != 0;
            default -> throw new IllegalArgumentException(op.name());
        };
    }

    /** zend_std_compare_objects: against a non-object the object casts to its type (a failed cast is greater);
     * objects of one class compare their properties in order; other pairs are uncomparable (1). */
    private int compareObjects(Object a, Object b) {
        if ((a instanceof B1InternalObject ia && ia.internal() instanceof B1XmlState.SxeHandle)
                || (b instanceof B1InternalObject ib && ib.internal() instanceof B1XmlState.SxeHandle)) {
            return B1SimpleXmlClasses.compare(this, a, b);
        }
        boolean lhs = a instanceof B1Object || a instanceof B1Closure;
        Object object = lhs ? a : b, value = lhs ? b : a;
        if (!(value instanceof B1Object || value instanceof B1Closure)) {
            if (object instanceof B1Object enumObj && enumObj.definition().isEnum()) {
                if (value instanceof Boolean) return lhs ? order(Boolean.TRUE, value) : order(value, Boolean.TRUE);
                if (value == null) return lhs ? 1 : -1;
                return 1;
            }
            Object casted;
            if (value instanceof Boolean) casted = Boolean.TRUE;
            else if (value != null && B1InternalObject.notComparable(object)) return 1;
            else if (value instanceof B1Bytes || value instanceof String) {
                if (!(object instanceof B1Object obj) || obj.method(this, "__tostring") == null) return lhs ? 1 : -1;
                casted = B1Bytes.of(stringBytes(object));
            } else if (value instanceof Long || value instanceof Double) {
                diagnostic("Notice", "Object of class " + typeName(object) + " could not be converted to "
                        + (value instanceof Long ? "int" : "float"));
                casted = value instanceof Long ? (Object) 1L : (Object) 1.0;
            } else return lhs ? 1 : -1;
            return lhs ? order(casted, value) : order(value, casted);
        }
        if (a == b) return 0;
        // zend_objects_not_comparable
        if (B1InternalObject.notComparable(a) || B1InternalObject.notComparable(b)) return 1;
        if (a instanceof B1Closure ca && b instanceof B1Closure cb) return ca.fakeEquals(cb) ? 0 : 1;
        if (a instanceof B1Object x && b instanceof B1Object y && B1DateState.handlesCompare(x, y))
            return B1DateState.compare(this, x, y);
        if (!(a instanceof B1Object x) || !(b instanceof B1Object y) || x.definition() != y.definition()) return 1;
        if (x.definition().isEnum()) return 1;
        return x.compareMembers(this, y);
    }

    private int compareArrays(B1Array x, B1Array y) {
        if (x.comparing > 0) throw error("Error", "Nesting level too deep - recursive dependency?");
        if (x.size() != y.size()) return Integer.compare(x.size(), y.size());
        boolean markX = !x.isFrozen();
        if (markX) x.comparing++;
        try {
            boolean packed = x.packed();
            for (int i = 0; i < x.size(); i++) {
                Object other = packed ? y.getLongOrMissing(i) : y.getOrMissing(x.keyAt(i));
                if (other == B1Array.MISSING) return 1;
                int cmp = order(x.valueAt(i), other);
                if (cmp != 0) return cmp;
            }
            return 0;
        } finally {
            if (markX) x.comparing--;
        }
    }

    int order(Object a, Object b) {
        if (a == b && !(a instanceof Double d && d.isNaN())) return 0;
        if (a instanceof B1Object || b instanceof B1Object || a instanceof B1Closure || b instanceof B1Closure) return compareObjects(a, b);
        if (a instanceof Boolean || b instanceof Boolean) return Boolean.compare(truth(a),truth(b));
        if (a == null || b == null) {
            Object other = a == null ? b : a;
            int cmp = other instanceof String || other instanceof B1Bytes ? Integer.signum(stringBytes(other).length)
                    : Boolean.compare(truth(other),false); // zend_compare: null against a number compares as bool
            return a == null ? -cmp : cmp;
        }
        if (a instanceof B1Array x && b instanceof B1Array y) return compareArrays(x, y);
        if (a instanceof B1Array) return 1;
        if (b instanceof B1Array) return -1;
        if (a instanceof pl.codeloom.php.core.PhpResource || b instanceof pl.codeloom.php.core.PhpResource)
            return B1Resources.compare(this, a, b);
        if (a instanceof Double d && d.isNaN() || b instanceof Double d2 && d2.isNaN()) return 1;
        Number x = number(a,false), y = number(b,false);
        if (x instanceof Long && y instanceof Long) return Long.compare(x.longValue(),y.longValue());
        if (x != null && y != null) {
            // ZEND_THREEWAY_COMPARE: NAN is neither smaller, nor equal.
            double d1 = x.doubleValue(), d2 = y.doubleValue();
            return d1 == d2 ? 0 : d1 < d2 ? -1 : 1;
        }
        return Arrays.compareUnsigned(stringBytes(a),stringBytes(b));
    }

    /** instanceof against a class name, or "self", "parent", "static" (never autoloads: an unknown class matches nothing). */
    public boolean instanceOf(Object value, String lower) {
        if (value instanceof B1Closure) return lower.equals("closure");
        if (!(value instanceof B1Object obj)) return false;
        if (obj.type.equals(lower)) return true;
        if (obj instanceof B1Generator) return lower.equals("iterator") || lower.equals("traversable");
        if (lower.equals("self") || lower.equals("parent") || lower.equals("static"))
            return obj.definition().isA(classRuntime.reference(lower, false));
        ClassDef def = obj.definition();
        // an ancestor's own name needs no class table probe; an alias (class_alias) is found through the table
        if (def.isA(lower)) return true;
        ClassDef target = classDefinition(lower);
        return target != null && def.isA(target);
    }
    /** instanceof a literal class name (not self, parent or static) by the name's symbol id: the class table slot
     * {@link #classAt} fills (a declared class stays for the request); the miss path never autoloads. */
    @HotPath
    public static boolean instanceOfAt(B1RequestContext ctx, Object value, int symbol) {
        ClassDef[] sites = ctx.classSites;
        if (symbol < sites.length) {
            ClassDef target = sites[symbol];
            if (target != null) return target.admits(value);
        }
        return ctx.instanceOfLink(value, symbol);
    }
    /** The slot not filled yet: a value of no class (not an object or a closure) is of none, in two type tests. */
    private boolean instanceOfLink(Object value, int symbol) {
        return (value instanceof B1Object || value instanceof B1Closure) && admitsDeclared(value, symbol);
    }
    /** An object or a closure against a class declared now fills its slot and is tested as
     * {@link #instanceOfDynamic} tests a resolved class (so through a class_alias of Closure or Generator too). Every
     * class an object is of (its own, its parents, its interfaces, the builtin ones Closure, Generator, Iterator,
     * Traversable, Stringable, UnitEnum, ...) is in the class table, so a name not declared (yet) admits nothing. */
    private boolean admitsDeclared(Object value, int symbol) {
        ClassDef target = classAt(symbols().name(symbol), symbol);
        return target != null && target.admits(value);
    }
    /** Declared types parsed by their text: pure functions of it (and of the context's symbol registry), kept for
     * the context's life. */
    private final HashMap<String, B1Types.Parsed> parsedTypes = new HashMap<>();
    B1Types.Parsed parsedType(String type) {
        B1Types.Parsed parsed = parsedTypes.get(type);
        if (parsed == null) parsedTypes.put(type, parsed = new B1Types.Parsed(type, symbols()));
        return parsed;
    }
    /** The parsed types of the emitted type checks by their type id (B1Symbols.ofType), for the context's life. */
    private B1Types.Parsed[] typeSites = new B1Types.Parsed[64];
    B1Types.Parsed parsedTypeAt(int symbol) {
        B1Types.Parsed[] sites = typeSites;
        if (symbol < sites.length) {
            B1Types.Parsed parsed = sites[symbol];
            if (parsed != null) return parsed;
        }
        return linkType(symbol);
    }
    private B1Types.Parsed linkType(int symbol) {
        B1Types.Parsed parsed = parsedType(symbols().type(symbol));
        if (symbol >= typeSites.length) typeSites = Arrays.copyOf(typeSites, Math.max(symbol + 1, typeSites.length * 2));
        return typeSites[symbol] = parsed;
    }
    /** $value instanceof $class: the class an object or a name string. */
    public boolean instanceOfDynamic(Object value, Object cls) {
        if (cls instanceof B1Object target) return value instanceof B1Object obj && obj.definition().isA(target.definition());
        if (cls instanceof B1Closure) return value instanceof B1Closure;
        if (!(cls instanceof B1Bytes || cls instanceof String)) throw error("Error", "Class name must be a valid object or a string");
        ClassDef def = classRuntime.lookup(cls.toString(), false);
        if (def == null) return false;
        if (value instanceof B1Closure) return def.lower().equals("closure");
        return value instanceof B1Object obj && obj.definition().isA(def);
    }

    /** Class::NAME, Class::class (cls a name, or self, parent, static) and get_called_class(), get_class(),
     * get_parent_class() without arguments ("#called", "#scope", "#parent"). Borrowed. */
    public Object classConstant(String cls, String name) {
        if (name.startsWith("#deprecated")) {
            // const NAME = ...; declared #[\Deprecated]: its fetches report it (zend_deprecated_constant)
            if (deprecatedConstants == null) deprecatedConstants = new HashMap<>();
            deprecatedConstants.put(pl.codeloom.php.ir.PhpIrLowerer.foldNamespace(cls),
                    "Constant " + cls + " is deprecated" + name.substring("#deprecated".length()));
            // a read of it reports it from now on: no site keeps a value it resolved before
            clearConstantSites();
            return null;
        }
        switch (name) {
            case "#called": {
                ClassDef called = classRuntime.calledOrNull();
                if (called == null) {
                    diagnostic("Warning", "get_called_class() called from outside a class");
                    return Boolean.FALSE;
                }
                return called.nameBytes();
            }
            case "#getclass":
                diagnostic("Deprecated", "Calling get_class() without arguments is deprecated");
            case "#scope": {
                String scope = scope();
                if (scope == null) throw error("Error", "get_class() without arguments must be called from within a class");
                return findClass(this, scope).nameBytes();
            }
            case "#getparent":
                diagnostic("Deprecated", "Calling get_parent_class() without arguments is deprecated");
            case "#parent": {
                String scope = scope();
                ClassDef parent = scope == null ? null : findClass(this, scope).parent();
                return parent == null ? Boolean.FALSE : parent.nameBytes();
            }
            default: break;
        }
        if (name.equals("class")) return classNamed(cls).nameBytes();
        return classRuntime.constant(classRuntime.reference(cls, true), name);
    }
    /** ZEND_FETCH_CLASS_NAME: Class::class, self::class, parent::class, static::class (no autoloading). */
    private String className(String cls) { return classNamed(cls).name(); }
    /** The class Class::class, self::class, parent::class or static::class names. */
    private ClassDef classNamed(String cls) {
        switch (cls) {
            case "self", "parent" -> {
                String scope = scope();
                if (scope == null) throw error("Error", "Cannot use \"" + cls + "\" in the global scope");
                ClassDef def = findClass(this, scope);
                if (cls.equals("self")) return def;
                if (def.parent() == null) throw error("Error", "Cannot use \"parent\" when current class scope has no parent");
                return def.parent();
            }
            case "static" -> {
                ClassDef called = classRuntime.calledOrNull();
                if (called == null) throw error("Error", "Cannot use \"static\" in the global scope");
                return called;
            }
            default -> { return classRuntime.reference(cls, true); }
        }
    }
    /** Class::NAME reads' values by their compact id (B1Symbols.ofClassConstant): a public, not deprecated constant
     * or enum case of a class that is no trait reads one value from every scope for the rest of the request, once
     * evaluated; a site whose scope is fixed (its key's scope: self::NAME, parent::NAME or its own class's in a method
     * of one class) reads one value whatever its visibility (the check the read passed once always passes there).
     * Borrowed, like {@link #classConstant}'s: cleared before
     * the class runtime releases them. */
    private Object[] classConstSites = new Object[64];
    private int classConstSitesUsed;
    /** Class::NAME at a site naming a class (or self or parent in a fixed scope, not static): an array load once its
     * value is kept. */
    @HotPath
    public static Object classConstantAt(B1RequestContext ctx, int symbol) {
        Object[] sites = ctx.classConstSites;
        if (symbol < sites.length) {
            Object value = sites[symbol];
            if (value != null) return value;
        }
        return ctx.linkClassConstant(symbol);
    }
    /** The read as {@link #classConstant} does it for a class name (visibility, deprecation and evaluation errors
     * included), the class resolved once. */
    private Object linkClassConstant(int symbol) {
        pl.codeloom.php.b1.B1Symbols.ClassConstantKey key = symbols().classConstant(symbol);
        ClassDef def = classRuntime.reference(key.cls(), true);
        Object value = classRuntime.constant(def, key.name());
        if (value != null && !valueSitesOff && classRuntime.keepsConstant(def, key.name(), key.scope() != null)) {
            if (symbol >= classConstSites.length) classConstSites = Arrays.copyOf(classConstSites, Math.max(symbol + 1, classConstSites.length * 2));
            classConstSites[symbol] = value;
            if (symbol >= classConstSitesUsed) classConstSitesUsed = symbol + 1;
        }
        return value;
    }
    /** Class::{expr} and $obj::{expr} (ZEND_FETCH_CLASS_CONSTANT with a TMP name): the class is fetched first, then
     * the name must be a string; "class" in any case is the class's name. cls: a class name as written (self, parent
     * and static included), or the value of an expression. */
    public Object dynamicClassConstant(Object cls, Object name) {
        ClassDef def;
        if (cls instanceof String written) def = switch (written) {
            case "self", "parent", "static" -> classRuntime.reference(className(written), true);
            default -> classRuntime.reference(written, true);
        };
        else if (cls instanceof B1Object obj) def = obj.definition();
        else if (cls instanceof B1Closure) def = classRuntime.reference("Closure", true);
        else if (cls instanceof B1Bytes || cls instanceof String) def = classRuntime.reference(cls.toString(), true);
        else throw error("Error", "Class name must be a valid object or a string");
        if (name instanceof B1Ref ref) name = ref.get();
        if (!(name instanceof B1Bytes || name instanceof String)) throw invalidClassConstantName(name);
        String constant = name.toString();
        if (pl.codeloom.php.ir.AsciiCase.lower(constant).equals("class")) return def.nameBytes();
        return classRuntime.constant(def, constant);
    }
    /** Class::{expr} with a pre-resolved class definition (from fetchDynamicClass): class validated before name. */
    public Object dynamicClassConstantResolved(Object clsDef, Object name) {
        ClassDef def = (ClassDef) clsDef;
        if (name instanceof B1Ref ref) name = ref.get();
        if (!(name instanceof B1Bytes || name instanceof String)) throw invalidClassConstantName(name);
        String constant = name.toString();
        if (pl.codeloom.php.ir.AsciiCase.lower(constant).equals("class")) return def.nameBytes();
        return classRuntime.constant(def, constant);
    }
    /** zend_invalid_class_constant_type_error. */
    B1Thrown invalidClassConstantName(Object name) {
        String type = switch (name) {
            case null -> "null";
            case Boolean _ -> "bool";
            case Long _ -> "int";
            case Double _ -> "float";
            case B1Array _ -> "array";
            default -> "object";
        };
        return error("TypeError", "Cannot use value of type " + type + " as class constant name");
    }
    /** $obj::NAME and $obj::class (a name string names the class for a constant). */
    public Object objectClassConstant(Object value, String name) {
        if (value instanceof B1Object obj) {
            if (name.equals("class")) return obj.definition().nameBytes();
            return classRuntime.constant(obj.definition(), name);
        }
        if (name.equals("class")) throw error("TypeError", "Cannot use \"::class\" on " + typeName(value));
        if (value instanceof B1Bytes || value instanceof String) return classConstant(value.toString(), name);
        throw error("Error", "Class name must be a valid object or a string");
    }

    /** PHP 8.5's first-class callable in a constant expression, f(...) or Cls::m(...) (zend_ast_evaluate's
     * ZEND_AST_CALL / ZEND_AST_STATIC_CALL), resolved in the class scope the expression belongs to (folded, or null). */
    public B1Closure constCallableConvert(pl.codeloom.php.ir.IrUnit.Target target, String scopeOwner) {
        if (target.kind() == pl.codeloom.php.ir.IrUnit.Dispatch.FUNCTION) {
            String lower = folded(target.name());
            B1Callable fn = functions.get(lower);
            if (fn == null && target.receiver() instanceof pl.codeloom.php.ir.IrUnit.Literal(Object fallback))
                fn = functions.get(folded((String) fallback));
            if (fn == null) throw undefinedFunction(target.name());
            return callableConvertFunction(fn.linked(this));
        }
        String written = (String) ((pl.codeloom.php.ir.IrUnit.Literal) target.receiver()).value();
        ClassDef scope = scopeOwner == null ? null : findClass(this, scopeOwner);
        ClassDef def = switch (folded(written)) {
            case "self" -> {
                if (scope == null) throw error("Error", "Cannot use \"self\" when no class scope is active");
                yield scope;
            }
            case "parent" -> {
                if (scope == null) throw error("Error", "Cannot use \"parent\" when no class scope is active");
                if (scope.parent() == null) throw error("Error", "Cannot use \"parent\" when current class scope has no parent");
                yield scope.parent();
            }
            default -> classRuntime.reference(written, true);
        };
        String lowerMethod = folded(target.name());
        B1Callable fn = def.method(this, lowerMethod);
        if (fn == null) {
            B1Linkage.Abstract abs = def.link().abstracts.get(lowerMethod);
            if (abs != null) throw error("Error", "Cannot call abstract method " + abs.ownerName() + "::" + abs.name() + "()");
        }
        boolean visible = fn != null && (fn.visibility == 1 || scope != null && fn.scope != null
                && (fn.scope.equals(scope.lower()) || fn.visibility == 2 && classRuntime.visibleFrom(2, fn.root(), scope.lower())));
        if (!visible && def.method(this, "__callstatic") != null)
            throw error("Error", "Creating a callable for the magic __callStatic() method is not supported in constant expressions");
        if (fn == null) throw error("Error", "Call to undefined method " + def.name() + "::" + target.name() + "()");
        if (!visible) throw error("Error", "Call to " + (fn.visibility == 2 ? "protected" : "private") + " method " + fn.display
                + "() from " + (scope == null ? "global scope" : "scope " + scope.name()));
        if (!fn.isStatic) throw error("Error", "Non-static method " + fn.display + "() cannot be called statically");
        if (def.isTrait()) diagnostic("Deprecated", "Calling static trait method " + fn.display
                + " is deprecated, as it should only be called on a class using the trait");
        return new B1Closure(this, fn.linked(this), null, def, true);
    }
    /** PHP 8.5's static closure in a constant expression (zend_ast_evaluate's ZEND_AST_OP_ARRAY): the function id of
     * the unit that declared the class scopeOwner (folded), or looked up from closureFunctions when a trait
     * constant carries its declaring unit's functions. */
    public B1Closure constClosure(int id, String scopeOwner) { return constClosure(id, scopeOwner, null); }
    public B1Closure constClosure(int id, String scopeOwner, java.util.List<B1Callable> closureFunctions) {
        java.util.List<B1Callable> functions = closureFunctions;
        if (functions == null) {
            B1ClassDecl decl = scopeOwner == null ? null : findClass(this, scopeOwner).link().decl;
            if (decl == null || decl.unitFunctions == null) throw unsupported("closure in a constant expression outside a class");
            functions = decl.unitFunctions;
        }
        B1Callable body = functions.get(id);
        ClassDef calledDef = scopeOwner != null && (body.usesCalled || body.scope != null) ? findClass(this, scopeOwner) : null;
        return new B1Closure(this, body, scopeOwner, calledDef);
    }

    /** A static call: Class::method(), self::, parent::, static:: (with __callStatic, or __call with a compatible
     * $this, for a method the scope cannot call or the class lacks). */
    public B1Callable staticMethod(String lowerClass, String lowerMethod, String cls, String method) {
        ClassDef def = staticCallClass(cls, lowerMethod);
        if (lowerMethod.length() > 1 && lowerMethod.charAt(0) == '$' && lowerMethod.indexOf("::") > 0)
            return parentPropertyHook(def, lowerMethod, method);
        return staticMethodOf(def, lowerMethod, method, null);
    }
    public B1Callable staticMethod(String lowerClass, String lowerMethod, String cls, String method, B1Object self) {
        ClassDef def = staticCallClass(cls, lowerMethod);
        if (lowerMethod.length() > 1 && lowerMethod.charAt(0) == '$' && lowerMethod.indexOf("::") > 0)
            return parentPropertyHook(def, lowerMethod, method);
        return staticMethodOf(def, lowerMethod, method, self);
    }
    /** Static calls' callables by their compact id (B1Symbols.ofStaticMethod): Class::method() of a public static
     * method the class itself has (not __callStatic's or __call's fallback), of a class that is no trait, resolves
     * to one callable from every scope and $this for the rest of the request; a site whose scope is fixed (its key's
     * scope: self::, parent:: or its own class's name in a method of one class) resolves one callable for any method
     * the class has that the scope may call, static or not (staticMethodOf returns it whatever $this is; the receiver
     * and the called class are each call's). */
    private B1Callable[] staticSites = new B1Callable[64];
    private int staticSitesUsed;
    /** {@link #staticMethod} at a site naming a class (or self or parent in a fixed scope, not static) and a method:
     * an array load once kept. self: the caller's $this (null outside an object). */
    @HotPath
    public static B1Callable staticMethodAt(B1RequestContext ctx, B1Object self, int symbol) {
        B1Callable[] sites = ctx.staticSites;
        if (symbol < sites.length) {
            B1Callable fn = sites[symbol];
            if (fn != null) return fn;
        }
        return ctx.linkStaticMethod(self, symbol);
    }
    /** The call as {@link #staticMethod} links it for a class name and a method name (staticCallClass is the class's
     * reference with autoloading), the class and the method resolved once. The callable is kept (see {@link
     * #staticSites}) for a method of a class that is no trait when no scope or $this changes it: a public static
     * method at any site; at a site whose key has a fixed scope, any method the class has that the scope may call,
     * static or not, public or not (the receiver, the called class and the static-call check stay each call's). A
     * missing or abstract method, one the scope may not call and a __call/__callStatic fallback are never kept. */
    private B1Callable linkStaticMethod(B1Object self, int symbol) {
        pl.codeloom.php.b1.B1Symbols.StaticMethodKey key = symbols().staticMethod(symbol);
        ClassDef def = classRuntime.reference(key.cls(), true);
        B1Callable own = def.method(this, key.lowerMethod());
        boolean fixed = key.scope() != null;
        // staticMethodOf's own case: a method the scope may call is the call's, as linked
        if (own == null || own.visibility != 1 && !(fixed && callableFromScope(own)))
            return staticMethodOf(def, own, key.lowerMethod(), key.method(), self);
        B1Callable fn = own.linked(this);
        if ((own.isStatic || fixed) && !def.isTrait()) {
            if (symbol >= staticSites.length) staticSites = Arrays.copyOf(staticSites, Math.max(symbol + 1, staticSites.length * 2));
            staticSites[symbol] = fn;
            if (symbol >= staticSitesUsed) staticSitesUsed = symbol + 1;
        }
        return fn;
    }
    /** A static call's class; parent::$prop::get() (a "$prop::hook" method) names ZEND_INIT_PARENT_PROPERTY_HOOK_CALL's
     * parent of the scope. */
    private ClassDef staticCallClass(String cls, String lowerMethod) {
        if (lowerMethod.isEmpty() || lowerMethod.charAt(0) != '$' || !cls.equals("parent")) return classRuntime.reference(cls, true);
        String scope = scope();
        ClassDef parent = scope == null ? null : findClass(this, scope).parent();
        if (parent == null) throw error("Error", "Cannot use \"parent\" when current class scope has no parent");
        return parent;
    }
    private B1Callable staticMethodOf(ClassDef def, String lowerMethod, String method, B1Object self) {
        return staticMethodOf(def, def.method(this, lowerMethod), lowerMethod, method, self);
    }
    /** fn: def's method lowerMethod (null for none). */
    private B1Callable staticMethodOf(ClassDef def, B1Callable fn, String lowerMethod, String method, B1Object self) {
        // the linked callable: a warm call does not pass through the lazily linked function's stub
        if (fn != null && (fn.visibility == 1 || callableFromScope(fn))) return fn.linked(this);
        if (fn == null) {
            B1Linkage.Abstract abs = def.link().abstracts.get(lowerMethod);
            if (abs != null) throw error("Error", "Cannot call abstract method " + abs.ownerName() + "::" + abs.name() + "()");
        }
        B1Callable fallback = staticFallback(def, method, self);
        if (fallback != null) return fallback;
        if (fn == null) throw error("Error","Call to undefined method " + def.name() + "::" + method + "()");
        visible(fn);
        return fn;
    }
    /** ZEND_INIT_PARENT_PROPERTY_HOOK_CALL: parent::$prop::get()/set() (method "$Prop::get" case-preserving,
     * lowerMethod "$prop::get" folded), the parent property's hook, else a trampoline reading or writing the
     * property as $this->prop does in the hook. */
    private B1Callable parentPropertyHook(ClassDef def, String lowerMethod, String method) {
        int sep = method.indexOf("::");
        String property = method.substring(1, sep);
        MethodSites sites = def.sites();
        Property declaration = null;
        for (int k = sites.names.length - 1; k >= 0 && declaration == null; k--)
            if (sites.names[k].equals(property)) declaration = sites.declarations[k];
        if (declaration == null || (declaration.visibility() == 4 && !declaration.owner().equals(def.lower())))
            throw error("Error", "Undefined property " + def.name() + "::$" + property);
        if (declaration.visibility() == 4)
            throw error("Error", "Cannot access private property " + def.name() + "::$" + property);
        boolean isGet = lowerMethod.endsWith("::get");
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = declaration.access();
        if (access != null) {
            if (isGet && access.is(pl.codeloom.php.ir.IrUnit.PropertyAccess.ABSTRACT_GET))
                throw error("Error", "Cannot call abstract method " + def.name() + "::$" + property + "::get()");
            if (!isGet && access.is(pl.codeloom.php.ir.IrUnit.PropertyAccess.ABSTRACT_SET))
                throw error("Error", "Cannot call abstract method " + def.name() + "::$" + property + "::set()");
        }
        B1Callable hook = def.method(this, lowerMethod);
        if (hook != null) return hook.linked(this);
        return new B1PropertyHookTrampoline(def.name(), property, !isGet, def.lower());
    }
    /** get_static_method_fallback: __call when $this is an instance of the class, else __callStatic. */
    private B1Callable staticFallback(ClassDef def, String method, B1Object self) {
        if (self != null && def.sites().hasMagicCall && self.definition().isA(def))
            return def.sites().magicCall(this, method);
        return def.sites().magicCallStatic(this, method);
    }
    /** $class::method(): the class an object (its class) or a name string. */
    public B1Callable dynamicStaticMethod(Object cls, String lowerMethod, String method, B1Object self) {
        return staticMethodOf(dynamicClass(cls), lowerMethod, method, self);
    }
    /** Cls::$method(), self::$method(), parent::$method(), static::$method(). */
    public B1Callable staticMethodDynamic(String cls, Object nameValue, B1Object self) {
        ClassDef def = classRuntime.reference(cls, true);
        if (!(nameValue instanceof B1Bytes || nameValue instanceof String))
            throw error("Error", "Method name must be a string");
        String name = nameValue.toString();
        return staticMethodOf(def, nameValue instanceof B1Bytes b ? b.symbolKey() : folded(name), name, self);
    }
    /** Validates and resolves a dynamic class expression (ZEND_FETCH_CLASS) before evaluating method name. */
    public Object fetchDynamicClass(Object cls) {
        return dynamicClass(cls);
    }
    /** Resolves a dynamic static method against a pre-resolved class definition (from fetchDynamicClass). */
    public B1Callable staticMethodOfClass(Object clsDef, Object nameValue, B1Object self) {
        if (!(nameValue instanceof B1Bytes || nameValue instanceof String))
            throw error("Error", "Method name must be a string");
        String name = nameValue.toString();
        return staticMethodOf((ClassDef) clsDef, nameValue instanceof B1Bytes b ? b.symbolKey() : folded(name), name, self);
    }
    /** $class::$method(): class checked first, then method name must be a string. */
    public B1Callable dynamicStaticMethodDynamic(Object cls, Object nameValue, B1Object self) {
        ClassDef def = dynamicClass(cls);
        if (!(nameValue instanceof B1Bytes || nameValue instanceof String))
            throw error("Error", "Method name must be a string");
        String name = nameValue.toString();
        return staticMethodOf(def, nameValue instanceof B1Bytes b ? b.symbolKey() : folded(name), name, self);
    }
    /** $obj->$method(): method name must be a string (no __toString), checked before receiver type. */
    public B1Callable resolveDynamicMethod(Object rawRecv, Object nameValue) {
        if (!(nameValue instanceof B1Bytes || nameValue instanceof String))
            throw error("Error", "Method name must be a string");
        String name = nameValue.toString();
        if (rawRecv instanceof B1Closure closure) {
            if (name.equalsIgnoreCase("__invoke")) return closure.body.linked(this);
            B1Callable method = B1Reflection.closureMethod(this, closure, folded(name));
            if (method != null) return method;
            throw error("Error", "Call to undefined method Closure::" + name + "()");
        }
        if (!(rawRecv instanceof B1Object obj))
            throw error("Error", "Call to a member function " + name + "() on " + typeName(rawRecv));
        if (nameValue instanceof B1Bytes bytes) return resolveBytes(obj, bytes);
        return resolve(obj, folded(name), name);
    }
    /** Receiver object for a dynamic method call (unwraps Closure::$self or returns the B1Object). */
    public B1Object dynamicMethodReceiver(Object rawRecv) {
        return rawRecv instanceof B1Closure closure ? closure.self : (B1Object) rawRecv;
    }

    /** Resolves a statically named method call on any receiver (object, Closure::__invoke, or non-object error). */
    public B1Callable resolveMethod(Object rawRecv, String lowerName, String name, int symbol) {
        if (rawRecv instanceof B1Object obj) return resolve(obj, lowerName, name, symbol);
        if (rawRecv instanceof B1Closure closure) {
            if (lowerName.equals("__invoke")) return closure.body.linked(this);
            B1Callable method = B1Reflection.closureMethod(this, closure, lowerName);
            if (method != null) return method;
            throw error("Error", "Call to undefined method Closure::" + name + "()");
        }
        throw error("Error", "Call to a member function " + name + "() on " + typeName(rawRecv));
    }

    /** PHP 8 match expression fallback: throws UnhandledMatchError with exact PHP 8.5.13 zend_match_unhandled_error text. */
    public static Object unhandledMatch(B1RequestContext ctx, Object value) {
        String formatted;
        if (value == null) formatted = "NULL";
        else if (value instanceof Boolean b) formatted = b ? "true" : "false";
        else if (value instanceof Long l) formatted = Long.toString(l);
        else if (value instanceof Double d) {
            String text = pl.codeloom.php.ir.PhpFloatFormat.formatDouble(d, 14);
            formatted = Double.isFinite(d) && text.indexOf('.') < 0 && text.indexOf('E') < 0 ? text + ".0" : text;
        } else if (value instanceof B1Bytes || value instanceof String) {
            formatted = B1Exception.quoted(value);
        } else if (value instanceof B1Object obj && obj.definition().isEnum()) {
            formatted = obj.definition().name() + "::" + obj.read("name");
        } else {
            formatted = "of type " + ctx.typeName(value);
        }
        throw ctx.error("UnhandledMatchError", "Unhandled match case " + formatted);
    }

    /** First-class callable: f(...). */
    public B1Closure callableConvertFunction(B1Callable fn) {
        return new B1Closure(this, fn, null, null, true);
    }

    /** First-class callable: $fn(...), [$o, 'm'](...), 'Cls::m'(...). */
    public B1Closure callableConvertDynamic(Object value) {
        if (value instanceof B1Closure closure) {
            closure.retain();
            return closure;
        }
        B1Callable fn = callable(value);
        B1Object recv = receiver(value);
        ClassDef called = null;
        if (fn.isStatic) {
            if (recv != null) called = recv.definition();
            else if (fn instanceof B1CalledCallable cc) called = cc.called();
            else if (value instanceof B1Bytes name && scopedName(name)) {
                int sep = name.toString().indexOf("::");
                if (sep > 0) called = classRuntime.reference(name.toString().substring(0, sep), false);
            } else if (value instanceof B1Array pair && pair.size() == 2 && pair.get(0L) instanceof B1Bytes cls) {
                called = classRuntime.reference(cls.toString(), false);
            } else if (fn.scope != null) {
                called = findClass(this, fn.scope);
            }
        }
        return new B1Closure(this, fn, recv, called, true);
    }

    /** First-class callable: $obj->m(...). */
    public B1Closure callableConvertMethod(Object rawRecv, String lowerName, String name, int symbol) {
        if (rawRecv instanceof B1Closure closure) {
            if (lowerName.equals("__invoke")) {
                closure.retain();
                return closure;
            }
            throw error("Error", "Call to undefined method Closure::" + name + "()");
        }
        if (!(rawRecv instanceof B1Object obj)) {
            throw error("Error", "Call to a member function " + name + "() on " + typeName(rawRecv));
        }
        B1Callable fn = symbol >= 0 ? resolve(obj, lowerName, name, symbol) : resolve(obj, lowerName, name);
        ClassDef called = fn.isStatic ? obj.definition() : null;
        return new B1Closure(this, fn, fn.isStatic ? null : obj, called, true);
    }

    /** First-class callable: $obj->$m(...). */
    public B1Closure callableConvertDynamicMethod(Object rawRecv, Object nameValue) {
        if (!(nameValue instanceof B1Bytes || nameValue instanceof String)) {
            throw error("Error", "Method name must be a string");
        }
        String name = nameValue.toString();
        String lower = nameValue instanceof B1Bytes b ? b.symbolKey() : folded(name);
        int sym = nameValue instanceof B1Bytes b ? b.symbol(this) : -1;
        return callableConvertMethod(rawRecv, lower, name, sym);
    }

    /** First-class callable: Cls::m(...), self::m(...), parent::m(...), static::m(...). */
    public B1Closure callableConvertStatic(String cls, String lowerMethod, String method, B1Object self) {
        ClassDef def = classRuntime.reference(cls, true);
        return finishStaticCallableConvert(def, cls, lowerMethod, method, self);
    }

    /** First-class callable: Cls::$m(...), self::$m(...), parent::$m(...), static::$m(...). */
    public B1Closure callableConvertStaticDynamic(String cls, Object nameValue, B1Object self) {
        ClassDef def = classRuntime.reference(cls, true);
        if (!(nameValue instanceof B1Bytes || nameValue instanceof String)) {
            throw error("Error", "Method name must be a string");
        }
        String name = nameValue.toString();
        String lower = nameValue instanceof B1Bytes b ? b.symbolKey() : folded(name);
        return finishStaticCallableConvert(def, cls, lower, name, self);
    }

    /** First-class callable: $cls::m(...). */
    public B1Closure callableConvertDynamicStatic(Object clsVal, String lowerMethod, String method, B1Object self) {
        ClassDef def = dynamicClass(clsVal);
        return finishStaticCallableConvert(def, "", lowerMethod, method, self);
    }

    /** First-class callable: $cls::$m(...). */
    public B1Closure callableConvertDynamicStaticDynamic(Object clsVal, Object nameValue, B1Object self) {
        ClassDef def = dynamicClass(clsVal);
        if (!(nameValue instanceof B1Bytes || nameValue instanceof String)) {
            throw error("Error", "Method name must be a string");
        }
        String name = nameValue.toString();
        String lower = nameValue instanceof B1Bytes b ? b.symbolKey() : folded(name);
        return finishStaticCallableConvert(def, "", lower, name, self);
    }

    private B1Closure finishStaticCallableConvert(ClassDef def, String clsRef, String lowerMethod, String method, B1Object self) {
        B1Callable fn = staticMethodOf(def, lowerMethod, method, self);
        B1Object boundSelf = null;
        if (!fn.isStatic) {
            if (self != null && self.definition().isA(def)) boundSelf = self;
            else throw error("Error", "Non-static method " + fn.display + "() cannot be called statically");
        }
        ClassDef called = null;
        if (boundSelf == null) {
            if (clsRef.equals("self") || clsRef.equals("parent") || clsRef.equals("static")) {
                ClassDef cur = self != null ? self.definition() : classRuntime.calledOrNull();
                called = cur != null && cur.isA(def) ? cur : def;
            } else {
                called = def;
            }
        }
        return new B1Closure(this, fn, boundSelf, called, true);
    }
    private ClassDef dynamicClass(Object cls) {
        if (cls instanceof B1Object obj) return obj.definition();
        if (cls instanceof B1Closure) return classRuntime.reference("Closure", true);
        if (cls instanceof B1Bytes || cls instanceof String) return classRuntime.reference(cls.toString(), true);
        throw error("Error", "Class name must be a valid object or a string");
    }
    /** A non-static method called statically keeps a compatible $this; PHP 8 rejects every other case. */
    public B1Object staticReceiver(B1Callable fn, B1Object self) {
        if (fn.isStatic) return null;
        if (self != null && (fn.scope == null || self.definition().isA(fn.scope))) return self;
        throw error("Error","Non-static method " + fn.display + "() cannot be called statically");
    }
    /** ZEND_INIT_STATIC_METHOD_CALL's object: $this when the method is not static and $this is an instance of the
     * class the call names. */
    public B1Object staticReceiver(B1Callable fn, B1Object self, String cls) {
        if (fn.isStatic) return null;
        if (self != null && self.definition().isA(classRuntime.reference(cls, false))) return self;
        throw error("Error","Non-static method " + fn.display + "() cannot be called statically");
    }
    public B1Object dynamicStaticReceiver(B1Callable fn, B1Object self, Object cls) {
        if (fn.isStatic) return null;
        if (self != null && self.definition().isA(dynamicClass(cls))) return self;
        throw error("Error","Non-static method " + fn.display + "() cannot be called statically");
    }
    /** Before a static call's invocation: the callee's called class (late static binding). */
    public void prepareStatic(B1Callable fn, String cls, B1Object receiver, B1Object self) {
        if (fn.usesCalled) prepareCalled(fn, cls, receiver, self);
    }
    private void prepareCalled(B1Callable fn, String cls, B1Object receiver, B1Object self) {
        classRuntime.prepare(fn, classRuntime.reference(cls, false), cls, receiver, self);
    }
    public void prepareDynamicStatic(B1Callable fn, Object cls, B1Object receiver) {
        if (fn.usesCalled) classRuntime.prepare(fn, dynamicClass(cls), "", receiver, null);
    }
    /** The prologue of a function that reads its called class (static::, new static, get_called_class()). */
    public void takeCalled(B1Frame frame, B1Object self) { classRuntime.takeCalled(frame, self); }
    /** The running call's called class, or null outside a class. */
    ClassDef calledClassOrNull() { return classRuntime.calledOrNull(); }

    private void visible(B1Callable fn) {
        if (callableFromScope(fn)) return;
        throw error("Error","Call to " + (fn.visibility == 2 ? "protected" : "private") + " method " + fn.display + "() from " + scopeName());
    }
    /** zend_check_protected: a protected method is callable from its prototype root's hierarchy, a private one from its class. */
    private boolean callableFromScope(B1Callable fn) {
        if (fn.visibility == 1) return true;
        String scope = scope();
        if (scope == null || fn.scope == null) return false;
        if (fn.scope.equals(scope)) return true;
        return fn.visibility == 2 && classRuntime.visibleFrom(2, fn.root(), scope);
    }
    String scopeName() {
        if (scope() == null) return "global scope";
        String n = findClass(this, scope()).name();
        int nul = n.indexOf('\0');
        return "scope " + (nul >= 0 ? n.substring(0, nul) : n);
    }

    public Object subtract(Object left, Object right) {
        if (left instanceof Long x && right instanceof Long y) {
            long a = x, b = y, diff = a - b;
            if (((a ^ b) & (a ^ diff)) >= 0) return B1Frame.boxLong(diff);
        } else if (left instanceof Double x && right instanceof Double y) return x - y;
        return subtractSlow(left, right);
    }
    private Object subtractSlow(Object left, Object right) {
        Number a = number(left, true), b = number(right, true);
        if (a == null || b == null) throw error("TypeError", "Unsupported operand types: " + typeName(left) + " - " + typeName(right));
        if (a instanceof Long && b instanceof Long) {
            try { return Math.subtractExact(a.longValue(), b.longValue()); } catch (ArithmeticException overflow) { }
        }
        return a.doubleValue() - b.doubleValue();
    }
    public Object divide(Object left, Object right) {
        if (left instanceof Double x && right instanceof Double y && y != 0) return x / y;
        return divideSlow(left, right);
    }
    private Object divideSlow(Object left, Object right) {
        Number a = number(left, true), b = number(right, true);
        if (a == null || b == null) throw error("TypeError", "Unsupported operand types: " + typeName(left) + " / " + typeName(right));
        if (b instanceof Long ? b.longValue() == 0 : b.doubleValue() == 0) throw error("DivisionByZeroError","Division by zero");
        if (a instanceof Long x && b instanceof Long y) {
            if (!(x == Long.MIN_VALUE && y == -1) && x % y == 0) return x / y;
            return (double)x / (double)y;
        }
        return a.doubleValue() / b.doubleValue();
    }
    public Object shiftLeft(Object left, Object right) {
        long a = integerOperand(left,left,right,"<<"), b = integerOperand(right,left,right,"<<");
        if (b < 0) throw error("ArithmeticError","Bit shift by negative number");
        return b >= 64 ? 0L : a << b;
    }
    public Object shiftRight(Object left, Object right) {
        long a = integerOperand(left,left,right,">>"), b = integerOperand(right,left,right,">>");
        if (b < 0) throw error("ArithmeticError","Bit shift by negative number");
        return b >= 64 ? (a < 0 ? -1L : 0L) : a >> b;
    }
    public Object bitAnd(Object left, Object right) { return bitwise(left,right,'&'); }
    public Object bitOr(Object left, Object right) { return bitwise(left,right,'|'); }
    public Object bitXor(Object left, Object right) { return bitwise(left,right,'^'); }
    public Object bitNot(Object value) {
        if (value instanceof Long l) return B1Frame.boxLong(~l.longValue());
        if (value instanceof Double d) {
            double dv = d.doubleValue();
            long integer = floatToLong(dv);
            if (Double.isNaN(dv) || (dv >= -0x1p63 && dv < 0x1p63 && (double) integer != dv)) {
                diagnostic("Deprecated", "Implicit conversion from float " + string(d) + " to int loses precision");
            }
            return B1Frame.boxLong(~integer);
        }
        if (value instanceof B1Bytes || value instanceof String) {
            byte[] src = B1Bytes.bytes(value);
            byte[] out = new byte[src.length];
            for (int i = 0; i < src.length; i++) out[i] = (byte) ~src[i];
            return B1Bytes.wrap(out);
        }
        throw error("TypeError", "Cannot perform bitwise not on " + argumentType(value));
    }
    public Object pow(Object left, Object right) {
        Number a = number(left, true);
        Number b = number(right, true);
        if (a == null || b == null) {
            throw error("TypeError", "Unsupported operand types: " + typeName(left) + " ** " + typeName(right));
        }
        if (a instanceof Long la && b instanceof Long lb && lb.longValue() >= 0L) {
            long l1 = 1L;
            long l2 = la.longValue();
            long i = lb.longValue();
            if (i == 0L) return B1Frame.L1;
            if (l2 == 0L) return B1Frame.L0;
            while (i >= 1L) {
                if ((i & 1L) != 0L) {
                    --i;
                    long prod = l1 * l2;
                    if (Math.multiplyHigh(l1, l2) != (prod >> 63)) {
                        double dval = (double) l1 * (double) l2;
                        return Double.valueOf(dval * cPow((double) l2, (double) i));
                    }
                    l1 = prod;
                } else {
                    i >>>= 1;
                    long prod = l2 * l2;
                    if (Math.multiplyHigh(l2, l2) != (prod >> 63)) {
                        double dval = (double) l2 * (double) l2;
                        return Double.valueOf((double) l1 * cPow(dval, (double) i));
                    }
                    l2 = prod;
                }
            }
            return B1Frame.boxLong(l1);
        }
        double da = a.doubleValue();
        double db = b.doubleValue();
        if (da == 0.0 && db < 0.0) {
            diagnostic("Deprecated", "Power of base 0 and negative exponent is deprecated");
        }
        return Double.valueOf(cPow(da, db));
    }
    private static double cPow(double x, double y) {
        if (y == 0.0 || x == 1.0) return 1.0;
        if (x == -1.0 && Double.isInfinite(y)) return 1.0;
        return Math.pow(x, y);
    }
    private Object bitwise(Object left, Object right, char op) {
        if ((left instanceof B1Bytes || left instanceof String) && (right instanceof B1Bytes || right instanceof String)) {
            byte[] x = B1Bytes.bytes(left), y = B1Bytes.bytes(right);
            byte[] longer = x.length >= y.length ? x : y;
            byte[] out = op == '|' ? longer.clone() : new byte[Math.min(x.length,y.length)];
            for (int i = 0; i < Math.min(x.length,y.length); i++)
                out[i] = (byte)(op == '&' ? x[i] & y[i] : op == '|' ? x[i] | y[i] : x[i] ^ y[i]);
            return B1Bytes.of(out);
        }
        String symbol = String.valueOf(op);
        long a = integerOperand(left,left,right,symbol), b = integerOperand(right,left,right,symbol);
        return op == '&' ? a & b : op == '|' ? a | b : a ^ b;
    }
    /** The binary operator of a compound assignment, by IR operator ordinal. */
    public Object arithmetic(int opcode, Object left, Object right) {
        return switch (OPERATORS[opcode]) {
            case ADD -> add(left,right);
            case SUB -> subtract(left,right);
            case MUL -> multiply(left,right);
            case DIV -> divide(left,right);
            case MOD -> mod(left,right);
            case CONCAT -> concat(left,right);
            case SL -> shiftLeft(left,right);
            case SR -> shiftRight(left,right);
            case BW_AND -> bitAnd(left,right);
            case BW_OR -> bitOr(left,right);
            case BW_XOR -> bitXor(left,right);
            case POW -> pow(left,right);
            default -> throw new IllegalArgumentException(OPERATORS[opcode].name());
        };
    }
    static String describeKey(Object key) {
        return key instanceof String || key instanceof B1Bytes ? "\"" + key + "\"" : String.valueOf(key);
    }

    Map<String,Object> constants = new LinkedHashMap<>();
    private final IdentityHashMap<B1Callable,LinkedHashMap<String,B1Ref>> staticVariables = new IdentityHashMap<>();
    /** Restored function statics ({@link B1Snapshot#staticKey}) whose function has not run in this request yet. */
    Map<String,Map<String,Object>> unboundStatics = new HashMap<>();
    /** A function's static variables are keyed by the callable PHP sees ({@link B1Callable#canonical}): a lazily
     * linked function's frames run its linked callable, Reflection holds its stub. */
    Map<String,B1Ref> liveStaticVariables(B1Callable callable) {
        B1Callable fn = callable.canonical();
        LinkedHashMap<String,B1Ref> slots = staticVariables.get(fn);
        if (slots != null) return slots;
        return !unboundStatics.isEmpty() && unboundStatics.containsKey(B1Snapshot.staticKey(fn)) ? staticVariables(fn) : null;
    }
    Map<String,B1Ref> staticVariables(B1Callable callable) {
        B1Callable fn = callable.canonical();
        LinkedHashMap<String,B1Ref> slots = staticVariables.get(fn);
        if (slots != null) return slots;
        LinkedHashMap<String,B1Ref> created = new LinkedHashMap<>();
        Map<String,Object> restored = unboundStatics.isEmpty() ? null : unboundStatics.remove(B1Snapshot.staticKey(fn));
        if (restored != null) restored.forEach((name,value) -> {
            B1Ref slot = new B1Ref();
            slot.set(this,value);
            created.put(name,slot);
        });
        staticVariables.put(fn,created);
        return created;
    }
    /** Unbinds the function statics. Destructors that run meanwhile may bind new ones; those are drained as well. */
    private Throwable dropStaticVariables(Throwable pending) {
        while (!staticVariables.isEmpty()) {
            LinkedHashMap<String,B1Ref> slots = staticVariables.remove(staticVariables.keySet().iterator().next());
            while (!slots.isEmpty()) {
                B1Ref slot = slots.pollFirstEntry().getValue();
                try { slot.unbind(this); } catch (Throwable ex) { pending = B1Thrown.chain(this,ex,pending); }
            }
        }
        return pending;
    }
    /**
     * The shutdown's objects made after its destructor phase (by an output handler) and still alive: marked
     * destructed without their destructors, which php-src never calls for them.
     */
    private Throwable abandonDestructors(Throwable pending) {
        boolean aborted = abortDestructors;
        abortDestructors = true;
        try {
            while (!destructibles.isEmpty()) {
                try { destructibles.getFirst().destruct(this); } catch (Throwable ex) { pending = B1Thrown.chain(this,ex,pending); }
            }
        } finally { abortDestructors = aborted; }
        return pending;
    }
    /** Releases the defined constants, including any a destructor defines meanwhile. */
    private Throwable dropConstants(Map<String,Object> table,Throwable pending) {
        while (!table.isEmpty()) {
            String name = table.keySet().iterator().next();
            Object value = table.remove(name);
            try { B1Object.release(this,value); } catch (Throwable ex) { pending = B1Thrown.chain(this,ex,pending); }
        }
        return pending;
    }
    /** define()'s body (ZEND_FUNCTION(define), zend_register_constant). The name is kept as given: a leading
     * backslash is part of it. Arrays are copied without references; objects are not modelled. */
    Object define(String name, Object value, boolean caseInsensitive) {
        if (name.contains("::")) throw error("ValueError","define(): Argument #1 ($constant_name) cannot be a class constant");
        if (caseInsensitive) diagnostic("Warning","define(): Argument #3 ($case_insensitive) is ignored since declaration of case-insensitive constants is no longer supported");
        // zend_register_constant: the namespace part of the name is case-insensitive
        name = pl.codeloom.php.ir.PhpIrLowerer.foldNamespace(name);
        if (constants.containsKey(name) || pl.codeloom.php.ir.PhpIrLowerer.standardStream(name) || pl.codeloom.php.ir.PhpIrLowerer.foldedConstant(name)
                || pl.codeloom.php.core.CoreConstants.b1Value(name) != null || name.equals("SID") && builtins.session.sid != null) {
            diagnostic("Warning","Constant " + name + " already defined, this will be an error in PHP 9");
            return false;
        }
        if (pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(name)) throw unsupported("define() of a name PHP may define (" + name + ")");
        // the constant owns its value: an array's copy, or a counted resource's reference (its stream stays open)
        Object stored = value instanceof B1Array array
                ? array.constantCopy(this,Collections.newSetFromMap(new IdentityHashMap<>())) : B1Object.retain(value);
        constants.put(name, stored);
        // an unqualified read in this namespace finds this constant now, no longer its global fallback
        if (fallbackConstants && name.indexOf('\\') >= 0) clearConstantSites();
        return true;
    }
    /** defined(): supports Class::CONST (with autoloading and visibility) and global constants. */
    boolean defined(String name) {
        int separator = name.indexOf("::");
        if (separator >= 0) {
            String cls = name.substring(0, separator), constant = name.substring(separator + 2);
            if (constant.equals("class") || constant.startsWith("#")) return false;
            String folded = pl.codeloom.php.ir.AsciiCase.lower(cls);
            ClassDef def = folded.equals("self") || folded.equals("parent") || folded.equals("static")
                    ? classRuntime.reference(folded, false) : classRuntime.lookup(cls, true);
            if (def == null) return false;
            B1Linkage.ConstDef c = def.link().constants.get(constant);
            return c != null && (c.visibility() == 1 || classRuntime.visibleFrom(c.visibility(), c.owner(), scope()));
        }
        if (name.startsWith("\\")) name = name.substring(1);
        name = pl.codeloom.php.ir.PhpIrLowerer.foldNamespace(name);
        if (constants.containsKey(name) || pl.codeloom.php.ir.PhpIrLowerer.standardStream(name) || pl.codeloom.php.ir.PhpIrLowerer.foldedConstant(name)
                || pl.codeloom.php.core.CoreConstants.b1Value(name) != null
                || name.equals("SID") && builtins.session.sid != null) return true;
        if (pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(name)) throw unsupported("defined() of the engine constant " + name);
        return false;
    }
    /** A by-value argument $a[] (zend_use_undef_in_read_context_helper): the Error, before the call. */
    public Object appendRead() {
        throw error("Error", "Cannot use [] for reading");
    }
    /** (array) and (float) casts. The result is owned by the caller. */
    public Object convert(Object value, String type) {
        if (type.equals("object")) return toObject(value);
        if (type.equals("float")) {
            if (value instanceof Double || value == null) return value == null ? 0.0 : value;
            if (value instanceof Long n) return n.doubleValue();
            if (value instanceof Boolean flag) return flag ? 1.0 : 0.0;
            if (value instanceof B1Array array) return array.size() == 0 ? 0.0 : 1.0;
            if (value instanceof B1Bytes || value instanceof String) {
                Number n = pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(value),true);
                return n == null ? 0.0 : n.doubleValue();
            }
            if (value instanceof pl.codeloom.php.core.PhpResource r) return (double) r.getId();
            if (value instanceof B1InternalObject obj && obj.internal() instanceof B1XmlState.SxeHandle sxe)
                return Double.valueOf(B1SimpleXmlClasses.floatCast(sxe));
            throw unsupported("(float) casts of objects");
        }
        if (value instanceof B1Array array) { array.retain(); return array; }
        if (value == null) return new B1Array(0);
        if (value instanceof B1Object obj) return objectToArray(obj);
        if (value instanceof B1Closure) throw unsupported("(array) casts of closures");
        return new B1Array(1).append(this,value);
    }
    /**
     * Global constant reads' values by their compact id (B1Symbols.ofConstant: a name, or an unqualified name in a
     * namespace with its global fallback). A read that resolved keeps its value: a constant, once defined, keeps it
     * for the request. Never kept: null (the read resolves again), SID, a deprecated constant (each read reports it).
     * A fallback a read resolved to the global constant holds until a namespaced constant is defined
     * ({@link #fallbackConstants}). Borrowed from {@link #constants} or the engine table; cleared before they are freed.
     */
    private Object[] constantSites = new Object[64];
    private int constantSitesUsed;
    /** A kept value is an unqualified read's global fallback: define() of a namespaced name clears the table. */
    private boolean fallbackConstants;
    /** No value site is kept from the request's end (before its static properties, class constants and constants
     * are freed) until the next request's data is restored ({@link #restoreFrom}, {@link #restoreBootstrap}). */
    private boolean valueSitesOff;
    private void clearConstantSites() {
        if (constantSitesUsed > 0) { Arrays.fill(constantSites, 0, constantSitesUsed, null); constantSitesUsed = 0; }
        fallbackConstants = false;
    }
    private void clearValueSites() {
        clearConstantSites();
        if (classConstSitesUsed > 0) { Arrays.fill(classConstSites, 0, classConstSitesUsed, null); classConstSitesUsed = 0; }
        clearStaticPropSites();
    }
    /** A global constant read (FOO, NS\FOO, or an unqualified one in a namespace): an array load once kept. */
    @HotPath
    public static Object constantAt(B1RequestContext ctx, int symbol) {
        Object[] sites = ctx.constantSites;
        if (symbol < sites.length) {
            Object value = sites[symbol];
            if (value != null) return value;
        }
        return ctx.linkConstant(symbol);
    }
    /** The read as {@link #constant(String)} or {@link #constant(String, String)} does it (diagnostics and errors
     * included), keeping the value when every later read in the request resolves the same one silently. */
    private Object linkConstant(int symbol) {
        pl.codeloom.php.b1.B1Symbols.ConstantKey key = symbols().constant(symbol);
        String name = key.name(), fallback = key.fallback();
        String folded = pl.codeloom.php.ir.PhpIrLowerer.foldNamespace(name);
        boolean global = false;
        Object value;
        if (fallback == null) value = name.indexOf('\\') < 0 ? constant(name) : constant(name, null);
        else {
            // no PHP code runs before the value is kept (a diagnostic, which could define a constant, keeps nothing)
            global = !constants.containsKey(folded);
            value = constant(name, fallback);
            if (global) folded = fallback;
        }
        if (value != null && !valueSitesOff && keepsConstant(folded)) {
            if (symbol >= constantSites.length) constantSites = Arrays.copyOf(constantSites, Math.max(symbol + 1, constantSites.length * 2));
            constantSites[symbol] = value;
            if (symbol >= constantSitesUsed) constantSitesUsed = symbol + 1;
            if (global) fallbackConstants = true;
        }
        return value;
    }
    /** Whether a read of the constant (folded) resolves its value silently: not SID (the session changes it), not a
     * #[\Deprecated] one, not a deprecated engine constant. */
    private boolean keepsConstant(String folded) {
        if (folded.equals("SID")) return false;
        if (deprecatedConstants != null && deprecatedConstants.containsKey(folded)) return false;
        return constants.containsKey(folded) || pl.codeloom.php.core.CoreConstants.deprecation(folded) == null;
    }
    /** A constant this request defined, a predefined one, or the Error PHP throws for an undefined name (an engine
     * constant B1 does not model stops the request). */
    public Object constant(String name) {
        String folded = pl.codeloom.php.ir.PhpIrLowerer.foldNamespace(name);
        Object value = constants.get(folded);
        if (deprecatedConstants != null) deprecatedConstant(folded);
        if (value == null && !constants.containsKey(folded)) {
            Object engine = engineConstant(folded);
            if (engine != null) {
                String dep = pl.codeloom.php.core.CoreConstants.deprecation(folded);
                if (dep != null) diagnostic("Deprecated", dep);
                return engine;
            }
            if (pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(folded)) throw unsupported("the engine constant " + folded);
            throw error("Error", "Undefined constant \"" + name + "\"");
        }
        return value;
    }
    /** The deprecation diagnostics of the #[\Deprecated] constants this request declared, by folded name. */
    private Map<String, String> deprecatedConstants;
    private void deprecatedConstant(String folded) {
        String message = deprecatedConstants.get(folded);
        if (message != null && constants.containsKey(folded)) diagnostic("Deprecated", message);
    }
    /** A predefined constant of the shared table (CoreConstants) as a B1 value, or null. */
    private final pl.codeloom.php.core.PhpResource[] standardStreams = new pl.codeloom.php.core.PhpResource[3];
    private Object engineConstant(String name) {
        if (pl.codeloom.php.ir.PhpIrLowerer.standardStream(name)) {
            int fd = name.equals("STDIN") ? 0 : name.equals("STDOUT") ? 1 : 2;
            if (standardStreams[fd] == null) standardStreams[fd] = new pl.codeloom.php.core.PhpResource(fd + 1, "stream",
                    new pl.codeloom.php.core.PhpStreams.Standard(builtins.host, fd, fd == 0 ? "rb" : "wb", "php://" + folded(name)));
            return standardStreams[fd];
        }
        if (name.equals("PHP_SAPI")) return B1Bytes.ofUtf8(sapiName());
        if (name.equals("SID")) {
            byte[] sid = builtins.session.sid;
            return sid == null ? null : B1Bytes.wrap(sid.clone());
        }
        Object value = pl.codeloom.php.core.CoreConstants.b1Value(name);
        return value instanceof String text ? B1Bytes.ofUtf8(text) : value;
    }
    /** The number of constants the request defined (define(), const): where ext/session's SID comes in the list. */
    int userConstantCount() { return constants.size(); }

    /**
     * php_session_reset_id's SID: a constant the script defined first gets the value; otherwise the session's own
     * (deprecated) SID, listed after the user constants defined so far.
     */
    void sessionSid(byte[] value) {
        if (constants.containsKey("SID")) {
            Object old = constants.put("SID", B1Bytes.wrap(value.clone()));
            B1Object.release(this, old);
            return;
        }
        B1SessionState session = builtins.session;
        if (session.sid == null) session.sidPosition = constants.size();
        session.sid = value.clone();
    }

    /**
     * get_defined_constants(categorize): the reference php-cli's predefined constants of the extensions B1 loads, in
     * its order and categories ({@link pl.codeloom.php.core.DefinedConstants}), with B1's value where B1 has one and
     * the reference build's otherwise (listing them is all a script can do with those: reading one still stops),
     * then ext/session's SID and the request's own constants ("user").
     */
    B1Array definedConstants(boolean categorize) {
        List<pl.codeloom.php.core.DefinedConstants.Entry> entries = pl.codeloom.php.core.DefinedConstants.entries();
        LinkedHashMap<String,B1Array> groups = categorize ? new LinkedHashMap<>() : null;
        B1Array flat = categorize ? null : new B1Array(entries.size() + constants.size() + 1);
        for (pl.codeloom.php.core.DefinedConstants.Entry entry : entries) {
            Object value = listedConstant(entry);
            B1Array target = categorize ? groups.computeIfAbsent(entry.category(), c -> new B1Array(0)) : flat;
            target.put(this, B1Bytes.ofUtf8(entry.name()), value);
        }
        byte[] sid = builtins.session.sid;
        if (sid != null && categorize) groups.computeIfAbsent("session", c -> new B1Array(0)).put(this, B1Bytes.ofUtf8("SID"), B1Bytes.wrap(sid.clone()));
        B1Array user = categorize ? null : flat;
        int position = 0;
        for (Map.Entry<String,Object> constant : constants.entrySet()) {
            if (!categorize && sid != null && position == builtins.session.sidPosition) flat.put(this, B1Bytes.ofUtf8("SID"), B1Bytes.wrap(sid.clone()));
            if (user == null) user = groups.computeIfAbsent("user", c -> new B1Array(0));
            user.put(this, B1Bytes.ofUtf8(constant.getKey()), constant.getValue());
            position++;
        }
        if (!categorize) {
            if (sid != null && position <= builtins.session.sidPosition) flat.put(this, B1Bytes.ofUtf8("SID"), B1Bytes.wrap(sid.clone()));
            return flat;
        }
        B1Array result = new B1Array(groups.size());
        for (Map.Entry<String,B1Array> group : groups.entrySet()) {
            try { result.put(this, B1Bytes.ofUtf8(group.getKey()), group.getValue()); }
            finally { group.getValue().release(this); }
        }
        return result;
    }
    private Object listedConstant(pl.codeloom.php.core.DefinedConstants.Entry entry) {
        String name = entry.name();
        if (name.equals("TRUE") || name.equals("FALSE") || name.equals("NULL")) return entry.value();
        Object engine = engineConstant(name);
        if (engine != null || entry.value() == pl.codeloom.php.core.DefinedConstants.RESOURCE) return engine;
        Object value = entry.value();
        return value instanceof String text ? B1Bytes.wrap(text.getBytes(StandardCharsets.ISO_8859_1)) : value;
    }

    /** SG(request_info).path_translated: the script the request runs. */
    String scriptPathTranslated() { return entryFile != null ? entryFile : scriptPath; }

    /**
     * The SAPI's log_message (error_log() type 4, type 0 without an error_log file): the host's error log, else
     * the process's standard error, as php-cli writes it (the message and a newline).
     */
    void sapiLog(byte[] message) {
        if (errorLog != null) {
            errorLog.accept(new String(message, StandardCharsets.UTF_8));
            return;
        }
        byte[] line = Arrays.copyOf(message, message.length + 1);
        line[message.length] = '\n';
        System.err.write(line, 0, line.length);
        System.err.flush();
    }

    /** PHP_SAPI and php_sapi_name(): php -S's "cli-server" under a web SAPI host (B1HttpMain), else php-cli's. */
    String sapiName() { return builtins.httpSapi ? "cli-server" : "cli"; }
    /** constant(): a user constant, a predefined one, or the Error PHP throws for an undefined name. */
    Object constantByName(String name) {
        int separator = name.indexOf("::");
        if (separator >= 0) {
            // zend_get_class_constant_ex: the class (self, parent, static too) autoloads; visibility from the scope
            String cls = name.substring(0, separator), constant = name.substring(separator + 2);
            String folded = pl.codeloom.php.ir.AsciiCase.lower(cls);
            if (folded.equals("self") || folded.equals("parent") || folded.equals("static")) cls = folded;
            if (constant.equals("class") || constant.startsWith("#"))
                throw error("Error", "Undefined constant " + classRuntime.reference(cls, true).name() + "::" + constant);
            return B1Object.retain(classConstant(cls, constant));
        }
        String lookup = pl.codeloom.php.ir.PhpIrLowerer.foldNamespace(name.startsWith("\\") ? name.substring(1) : name);
        Object value = constants.get(lookup);
        if (deprecatedConstants != null) deprecatedConstant(lookup);
        if (value != null || constants.containsKey(lookup)) return B1Object.retain(value);
        Object engine = engineConstant(lookup);
        if (engine != null) {
            String dep = pl.codeloom.php.core.CoreConstants.deprecation(lookup);
            if (dep != null) diagnostic("Deprecated", dep);
            if ("DATE_RFC7231".equals(lookup)) {
                diagnostic("Deprecated",
                        "Constant DATE_RFC7231 is deprecated since 8.5, as this format ignores the associated timezone and always uses GMT");
            }
            return B1Object.retain(engine);
        }
        switch (pl.codeloom.php.ir.AsciiCase.lower(lookup)) {
            case "true": return Boolean.TRUE;
            case "false": return Boolean.FALSE;
            case "null": return null;
            default: break;
        }
        if (pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(lookup)) throw unsupported("constant() of the engine constant " + lookup);
        throw error("Error", "Undefined constant \"" + name + "\"");
    }

    // Host embedding: a benchmark or test drives linked PHP code without the CLI script lifecycle.
    private pl.codeloom.php.b1.B1CodeCache code;
    final Set<String> included = new HashSet<>();
    /** Contexts sharing a cache reuse each other's hidden classes for identical includes and evals, and its
     * built-in classes (so the user classes extending them are linked once for all of them). */
    public void shareCode(pl.codeloom.php.b1.B1CodeCache cache) {
        if (ownSymbols != null) throw new IllegalStateException("share the code cache before linking code");
        if (classes.size() != builtinCount) throw new IllegalStateException("share the code cache before declaring classes");
        code = cache;
        invokableSym = -1;
        useBuiltinClasses(cache.builtinClasses());
    }
    /** Shares a host-owned compiled PCRE2 pattern cache across workers; the host closes it after all workers shut down. */
    public void sharePcrePatterns(pl.codeloom.php.core.PcreCore.Patterns shared) {
        if (builtins.core.holdsNative()) throw new IllegalStateException("share PCRE patterns before PCRE2 is initialized");
        builtins.sharePcrePatterns(shared);
    }
    /** Native subject/scratch buffer bytes currently allocated by this context's PCRE2 engine (0 when unused/closed). */
    public long pcreNativeSubjectBytes() {
        return builtins.core.pcreNativeSubjectBytes();
    }
    /** How many classes {@link #useBuiltinClasses} declared. */
    private int builtinCount;
    private List<ClassDef> builtinWithStatics = List.of();
    private void useBuiltinClasses(BuiltinClasses builtin) {
        classes.putAll(builtin.classes);
        generatorClass = builtin.generator;
        builtinCount = classes.size();
        builtinWithStatics = builtin.withStatics;
    }
    private pl.codeloom.php.b1.B1Symbols ownSymbols;
    /** The registry of the symbol ids in this request's linked code: its code cache's, or its own. */
    public pl.codeloom.php.b1.B1Symbols symbols() {
        if (code != null) return code.symbols();
        if (ownSymbols == null) ownSymbols = new pl.codeloom.php.b1.B1Symbols();
        return ownSymbols;
    }
    /** Binds this request to the symbol registry a linked unit was emitted with, or rejects a mismatch. */
    public void useSymbols(pl.codeloom.php.b1.B1Symbols symbols) {
        if (symbols == null) return;
        if (code != null) {
            if (code.symbols() != symbols) throw new IllegalStateException("code linked with a different symbol registry");
            return;
        }
        if (ownSymbols == null) { ownSymbols = symbols; return; }
        if (ownSymbols != symbols) throw new IllegalStateException("code linked with a different symbol registry");
    }
    public pl.codeloom.php.b1.B1CodeCache codeCache() { return code; }
    private pl.codeloom.php.core.xml.XmlBackend ownXmlBackend;
    /** Host-wide XML backend: the shared code cache's engine-level instance, or selected once for this context. */
    public pl.codeloom.php.core.xml.XmlBackend xmlBackend() {
        if (code != null) return code.xmlBackend();
        if (ownXmlBackend == null) ownXmlBackend = pl.codeloom.php.core.xml.XmlBackend.select();
        return ownXmlBackend;
    }
    public boolean markIncluded(String realPath) { return included.add(B1FileSystem.phpPath(realPath)); }
    /** A script run under a logical name (B1Main's "/fixtures/x.php" for the real file): include paths in its
     * logical directory name the real one. */
    private String logicalDirectory, realDirectory;
    public void mapScriptDirectory(String logical, String real) {
        logicalDirectory = logical;
        realDirectory = real == null ? null : B1FileSystem.phpPath(real);
    }
    /** The logical name of a real file under the script's directory (its __FILE__ and diagnostics name), else itself. */
    public String logicalPath(String real) {
        String norm = B1FileSystem.phpPath(real);
        if (realDirectory == null || !norm.startsWith(realDirectory) || norm.length() <= realDirectory.length())
            return norm;
        if (norm.charAt(realDirectory.length()) != '/') return norm;
        return logicalDirectory + norm.substring(realDirectory.length());
    }
    /** An include path with the logical script directory replaced by the real one. */
    public String realIncludePath(String path) {
        if (logicalDirectory == null || !path.startsWith(logicalDirectory + "/")) return path;
        return realDirectory + path.substring(logicalDirectory.length());
    }
    public boolean wasIncluded(String realPath) { return included.contains(B1FileSystem.phpPath(realPath)); }
    /** include of a URL: null if a plain file include goes on; else what the include returns (a failure's false, or
     * {@link B1UserWrappers.Opened}, a user wrapper's stream for the file). */
    public Object openUrlForInclude(String path, int kind) { return B1UserWrappers.openForInclude(this, path, kind); }
    /** A user wrapper's included stream, by its name as given (included_files keeps it as it is). */
    public static String includedUrlName(Object opened) { return ((B1UserWrappers.Opened) opened).name; }
    public static byte[] readIncludedUrl(Object opened) { return ((B1UserWrappers.Opened) opened).readAll(); }
    public static void closeIncludedUrl(Object opened) { ((B1UserWrappers.Opened) opened).close(); }
    /** Closes the stream after the failure pending (no stream_close() runs then) and throws what that leaves. */
    public static void abandonIncludedUrl(Object opened, Throwable pending) {
        B1Thrown.propagate(((B1UserWrappers.Opened) opened).closeAfter(pending));
    }
    public boolean markIncludedUrl(String name) { return included.add(name); }
    public boolean wasIncludedUrl(String name) { return included.contains(name); }
    /** Global scope: every frame up the chain is a file top level (a class file an autoloader included is not). */
    public boolean atTopLevel() {
        B1Frame top = frame();
        if (top == null) return false;
        for (B1Frame f = top; f != null; f = f.caller) if (!f.isTop()) return false;
        return true;
    }
    public Object include(Object path, int kind, int budget, B1Object self) {
        String name = string(path);
        if (name.isEmpty()) {
            if (kind == 2 || kind == 8) throw error("ValueError", "Path must not be empty");
            // *_once resolves the empty name to the current directory before opening it (zend_resolve_path).
            return includeFailed(name, kind, builtins.files.currentDirectory().path(), "Inappropriate ioctl for device");
        }
        return pl.codeloom.php.b1.B1Compiler.include(this, name, kind,
                new pl.codeloom.php.ir.IrSourceSpan(frame().file(), current.line), budget, self);
    }
    /** The include path php-cli reports (the official image's default include_path). */
    private static final String INCLUDE_PATH = ".:/usr/local/lib/php";
    /** php_stream_open_for_zend failed: include warns and returns false; require throws. */
    public Object includeFailed(String path, int kind) {
        return includeFailed(path, kind, path, "No such file or directory");
    }
    Object includeFailed(String path, int kind, String opened, String reason) {
        String fn = switch (kind) { case 2 -> "include"; case 4 -> "include_once"; case 8 -> "require"; default -> "require_once"; };
        diagnostic("Warning", fn + "(" + opened + "): Failed to open stream: " + reason);
        if (kind == 8 || kind == 16)
            throw error("Error", "Failed opening required '" + path + "' (include_path='" + INCLUDE_PATH + "')");
        diagnostic("Warning", fn + "(): Failed opening '" + path + "' for inclusion (include_path='" + INCLUDE_PATH + "')");
        return Boolean.FALSE;
    }
    public B1Object thisObject(B1Object self) {
        if (self == null) throw error("Error", "Using $this when not in object context");
        return self;
    }
    /** The next file body entered runs in the including function's scope (an include inside a function). */
    private boolean scopedEntry;
    /** Runs a file body included inside a function: its variables are the caller's, $this is self. Owned result. */
    public Object executeScoped(B1Callable entry, B1Object self) {
        scopedEntry = true;
        try { return entry.invoke0(this, self); }
        finally { scopedEntry = false; }
    }
    /** Runs a linked file body like a CLI script, without the request shutdown. Returns the owned result. */
    public Object execute(B1Callable entry) { return entry.invoke0(this, null); }
    /** Calls a PHP callable from Java as an internal caller (like call_user_func). Returns the owned result. */
    public Object callHost(Object value, Object... args) {
        returnRef = false;
        B1Callable target = callable(value);
        B1Object self = receiver(value);
        B1Frame host = B1Frame.host(frame(), "[host]", "{host}", false);
        host.internalCall = true;
        current = host;
        try {
            if (value instanceof B1Closure closure) host.nextClosure = closure;
            return switch (args.length) {
                case 0 -> target.invoke0(this, self);
                case 1 -> target.invoke1(this, self, args[0]);
                case 2 -> target.invoke2(this, self, args[0], args[1]);
                case 3 -> target.invoke3(this, self, args[0], args[1], args[2]);
                default -> target.invoke(this, self, args.clone());
            };
        } finally { pop(host); }
    }
    public void setGlobal(String name, Object value) { global(name).set(this, value); }
    public Object globalValue(String name) {
        B1Ref slot = globals.get(name);
        return slot == null ? null : slot.get();
    }

    private static final class ExceptionMethod extends B1Callable {
        private final String name;
        ExceptionMethod(String name) {
            super(new boolean[name.equals("__construct") ? 3 : 0],new String[]{"message","code","previous"});
            this.name = name;
        }
        @Override public Object invoke0(B1RequestContext ctx,B1Object self) { return execute(ctx,self,0,null,null,null); }
        @Override public Object invoke1(B1RequestContext ctx,B1Object self,Object a) { return execute(ctx,self,1,a,null,null); }
        @Override public Object invoke2(B1RequestContext ctx,B1Object self,Object a,Object b) { return execute(ctx,self,2,a,b,null); }
        @Override public Object invoke(B1RequestContext ctx,B1Object self,Object[] args) {
            return execute(ctx,self,args.length,args.length > 0 ? args[0] : null,args.length > 1 ? args[1] : null,
                    args.length > 2 ? args[2] : null);
        }
        @Override Object sparse(B1RequestContext ctx,B1Object self,ShortNamed args) {
            return execute(ctx,self,args.count(),args.at(0),args.at(1),args.at(2));
        }
        private Object execute(B1RequestContext ctx,B1Object self,int count,Object message,Object code,Object previous) {
            String owner = self.definition().isA("exception") ? "Exception" : "Error";
            if (name.equals("__construct")) {
                if (count > 3) throw ctx.error("ArgumentCountError",owner + "::__construct() expects at most 3 arguments, " + count + " given");
                if (previous != null && !(previous instanceof B1Object obj && B1Thrown.throwable(obj)))
                    throw ctx.error("TypeError",owner + "::__construct(): Argument #3 ($previous) must be of type ?Throwable, "
                            + ctx.typeName(previous) + " given");
                self.writeInternal(ctx,"message",message == null || message == OMITTED ? B1Bytes.EMPTY : ctx.castString(message));
                if (count > 1 && code != OMITTED) self.writeInternal(ctx,"code",code);
                if (count > 2) self.writeInternal(ctx,"previous",previous);
                return null;
            }
            if (count != 0) throw ctx.error("ArgumentCountError",owner + "::" + name
                    + "() expects exactly 0 arguments, " + count + " given");
            if (name.equals("getTraceAsString")) return B1Bytes.ofUtf8(B1Exception.traceString(ctx,(B1Array)self.read("trace")));
            if (name.equals("__toString")) return B1Exception.format(ctx, self);
            return B1Object.retain(self.read(pl.codeloom.php.ir.AsciiCase.lower(name.substring(3))));
        }
    }

    /** SensitiveParameterValue's internal state: holds the wrapped value outside PHP's property table so (array),
     * var_export() and get_object_vars() expose zero entries while D17 refcounting and cycle collection stay exact. */
    static final class SensitiveValueState implements AutoCloseable, pl.codeloom.php.core.HeldValues {
        private final B1RequestContext ctx;
        private Object value;
        private boolean initialized;
        SensitiveValueState(B1RequestContext ctx) { this.ctx = ctx; }
        void init(Object val) {
            if (initialized) throw ctx.error("Error", "Cannot modify readonly property SensitiveParameterValue::$value");
            value = B1Object.retain(val);
            initialized = true;
        }
        Object get() {
            if (!initialized) throw ctx.error("Error", "Typed property SensitiveParameterValue::$value must not be accessed before initialization");
            return B1Object.retain(value);
        }
        Object peek() { return value; }
        boolean isInitialized() { return initialized; }
        @Override public void close() {
            Object old = value;
            value = null;
            initialized = false;
            B1Object.release(ctx, old);
        }
        @Override public void heldValues(java.util.function.Consumer<Object> visit) {
            if (value != null) visit.accept(value);
        }
    }

    /** SensitiveParameterValue (PHP 8.2): final class whose trace wrapper hides its private readonly value from
     * (array), var_export(), var_dump(), print_r() and get_object_vars(); __construct($value), getValue(). */
    private static final class SensitiveValueMethod extends B1Callable {
        private final String method;
        static ClassDef definition() {
            String lower = "sensitiveparametervalue", name = "SensitiveParameterValue";
            Map<String, B1Callable> methods = new HashMap<>();
            for (String method : List.of("__construct", "getValue", "__debugInfo"))
                methods.put(pl.codeloom.php.ir.AsciiCase.lower(method), new SensitiveValueMethod(method));
            List<B1Linkage.Slot> slots = List.of(new B1Linkage.Slot("value", 4, lower, name, null,
                    new Property("mixed", false, false, null, lower, 4), false));
            return new ClassDef(name, List.of("value"), methods, Map.of("value", 4), Map.of(), null, Set.of(), false,
                    new MethodSites(slots, java.util.function.UnaryOperator.identity(), methods));
        }
        private SensitiveValueMethod(String method) {
            super(new boolean[method.equals("__construct") ? 1 : 0], method.equals("__construct") ? new String[]{"value"} : new String[0]);
            this.method = method;
            display = "SensitiveParameterValue::" + method;
        }
        @Override public Object invoke0(B1RequestContext ctx, B1Object self) { return execute(ctx, self, 0, null); }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { return execute(ctx, self, 1, a); }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { return execute(ctx, self, 2, a); }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            return execute(ctx, self, args.length, args.length > 0 ? args[0] : null);
        }
        private Object execute(B1RequestContext ctx, B1Object self, int count, Object value) {
            int expected = method.equals("__construct") ? 1 : 0;
            if (count != expected) throw ctx.error("ArgumentCountError", display + "() expects exactly " + expected
                    + " argument" + (expected == 1 ? "" : "s") + ", " + count + " given");
            SensitiveValueState state = self instanceof B1InternalObject internal
                    && internal.internal() instanceof SensitiveValueState s ? s : null;
            return switch (method) {
                case "__construct" -> {
                    if (state != null) state.init(value);
                    yield null;
                }
                case "getValue" -> state != null ? state.get() : null;
                default -> new B1Array(0);
            };
        }
    }
    /** A SensitiveParameterValue holding value (zend_fetch_debug_backtrace's wrapping); the caller owns it. */
    B1Object sensitiveParameterValue(Object value) {
        SensitiveValueState state = new SensitiveValueState(this);
        state.init(value);
        return allocateInternal("SensitiveParameterValue", state);
    }

    /** ErrorException::__construct($message, $code, $severity = E_ERROR, $filename, $line, $previous) and
     * getSeverity(); its other methods are Exception's. */
    private static final class ErrorExceptionMethod extends B1Callable {
        private final boolean constructor;
        ErrorExceptionMethod(boolean constructor) {
            super(new boolean[constructor ? 6 : 0], constructor
                    ? new String[]{"message", "code", "severity", "filename", "line", "previous"} : new String[0]);
            this.constructor = constructor;
        }
        @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
            return execute(ctx, self, 0, OMITTED, OMITTED, OMITTED, OMITTED, OMITTED, OMITTED);
        }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return execute(ctx, self, 1, a, OMITTED, OMITTED, OMITTED, OMITTED, OMITTED);
        }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return execute(ctx, self, 2, a, b, OMITTED, OMITTED, OMITTED, OMITTED);
        }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            return execute(ctx, self, args.length, at(args, 0), at(args, 1), at(args, 2), at(args, 3), at(args, 4), at(args, 5));
        }
        @Override Object sparse(B1RequestContext ctx, B1Object self, ShortNamed args) {
            return execute(ctx, self, args.count(), args.at(0), args.at(1), args.at(2), args.at(3), args.at(4), args.at(5));
        }
        private static Object at(Object[] args, int i) { return i < args.length ? args[i] : OMITTED; }
        private Object execute(B1RequestContext ctx, B1Object self, int count, Object message, Object code, Object severity,
                               Object filename, Object line, Object previous) {
            if (!constructor) {
                if (count != 0) throw ctx.error("ArgumentCountError",
                        "ErrorException::getSeverity() expects exactly 0 arguments, " + count + " given");
                return B1Object.retain(self.read("severity"));
            }
            if (count > 6) throw ctx.error("ArgumentCountError",
                    "ErrorException::__construct() expects at most 6 arguments, " + count + " given");
            if (previous == OMITTED) previous = null;
            String function = "ErrorException::__construct";
            Object text = message == OMITTED ? "" : B1Bytes.of(pl.codeloom.php.core.CoreArgs.string(
                    ctx.builtins.host, message, function, 1, "message"));
            long number = code == OMITTED ? 0 : pl.codeloom.php.core.CoreArgs.integer(ctx.builtins.host, code, function, 2, "code");
            long level = severity == OMITTED ? ErrorLevels.E_ERROR : pl.codeloom.php.core.CoreArgs.integer(
                    ctx.builtins.host, severity, function, 3, "severity");
            Object file = filename == OMITTED || filename == null ? null : B1Bytes.of(pl.codeloom.php.core.CoreArgs.string(
                    ctx.builtins.host, filename, function, 4, "filename", "?string"));
            Long lineNumber = line == OMITTED || line == null ? null : pl.codeloom.php.core.CoreArgs.integer(
                    ctx.builtins.host, line, function, 5, "line", "?int");
            if (previous != null && !(previous instanceof B1Object obj && B1Thrown.throwable(obj)))
                throw ctx.error("TypeError", "ErrorException::__construct(): Argument #6 ($previous) must be of type ?Throwable, "
                        + ctx.typeName(previous) + " given");
            self.writeInternal(ctx, "message", text);
            self.writeInternal(ctx, "code", number);
            self.writeInternal(ctx, "severity", level);
            boolean hasLine = line != OMITTED && line != null;
            // zend ErrorException::__construct: a filename sets the file and the line (0 without one)
            if (filename != OMITTED && filename != null) {
                self.writeInternal(ctx, "file", file);
                self.writeInternal(ctx, "line", hasLine ? lineNumber : 0L);
            } else if (hasLine) self.writeInternal(ctx, "line", lineNumber);
            if (previous != null) self.writeInternal(ctx, "previous", previous);
            return null;
        }
    }

    public boolean hasFunction(String lower) { return functions.containsKey(lower); }
    boolean aliasClass(ClassDef original, String alias) {
        if (classes.putIfAbsent(folded(alias), original) == null) return true;
        diagnostic("Warning", "Cannot declare class " + alias + ", because the name is already in use");
        return false;
    }
    public boolean hasClass(String lower) { return classes.containsKey(lower); }
    final Set<String> runtimeFunctions = new HashSet<>();
    final Set<String> runtimeClasses = new HashSet<>();
    public void declareClass(B1Callable entry, int id, String lowerName) {
        declare(entry.statementClasses.get(id));
        runtimeClasses.add(lowerName);
    }
    /**
     * ZEND_DECLARE_CLASS (and early binding at install): links the declaration against this request's classes,
     * autoloading its parent, interfaces and traits, binds it and declares its own static properties.
     */
    ClassDef declare(B1ClassDecl decl) {
        ClassDef previous = classes.get(decl.lower);
        if (previous != null) throw redeclaredClass(decl, previous);
        ClassDef def;
        if (decl.standalone()) {
            def = decl.cachedStandalone();
            if (def == null) def = decl.linked(this, null, List.of(), List.of());
        } else if (decl.interfaces.isEmpty() && decl.traits.isEmpty()) {
            ClassDef parent = dependency(decl.parent, "Class");
            def = decl.cachedSingleParent(parent);
            if (def == null) {
                linkingParents.put(decl.lower, List.of(parent));
                try { def = decl.linked(this, parent, List.of(), List.of()); }
                finally { linkingParents.remove(decl.lower); }
            }
        } else {
            // zend_do_link_class's order: the parent, the traits, then the interfaces
            ClassDef parent = decl.parent == null ? null : dependency(decl.parent, "Class");
            List<ClassDef> traits;
            if (decl.traits.isEmpty()) traits = List.of();
            else {
                traits = new ArrayList<>();
                for (pl.codeloom.php.ir.IrUnit.TraitUse use : decl.traits)
                    for (String trait : use.traits()) {
                        ClassDef t = dependency(trait, "Trait");
                        if (!traits.contains(t)) traits.add(t);
                    }
            }
            List<ClassDef> ifaces;
            if (decl.interfaces.isEmpty()) ifaces = List.of();
            else {
                ifaces = new ArrayList<>(decl.interfaces.size());
                for (String iface : decl.interfaces) ifaces.add(dependency(iface, "Interface"));
            }
            def = decl.cachedFor(parent, ifaces, traits);
            if (def == null) {
                List<ClassDef> parents = new ArrayList<>(ifaces.size() + (parent != null ? 1 : 0));
                parents.addAll(ifaces);
                if (parent != null) parents.add(parent);
                linkingParents.put(decl.lower, parents);
                try { def = decl.linked(this, parent, ifaces, traits); }
                finally { linkingParents.remove(decl.lower); }
            }
        }
        previous = classes.putIfAbsent(decl.lower, def);
        if (previous != null) throw redeclaredClass(decl, previous);
        if (def.link().ownStaticProps != null) initializeStatics(staticProperties, pendingStatics, decl.lower, def);
        List<B1Linkage.Diagnostic> diags = def.link().diagnostics;
        if (!diags.isEmpty()) for (B1Linkage.Diagnostic d : diags) diagnosticAt(d.level(), d.message(), d.at());
        return def;
    }
    private ClassDef dependency(String name, String kind) {
        ClassDef def = classRuntime.lookup(name, true);
        if (def == null) throw error("Error", kind + " \"" + (name.startsWith("\\") ? name.substring(1) : name) + "\" not found");
        return def;
    }
    private RuntimeException redeclaredClass(B1ClassDecl decl, ClassDef previous) {
        // zend_class_redeclaration_error: the class already declared names the kind; a user one also its location
        String kind = previous.isInterface() ? "interface "
                : previous.isTrait() ? "trait "
                : previous.isEnum() && (decl.flags & B1Linkage.ENUM) != 0 ? "enum " : "class ";
        return redeclared(kind + previous.name(), previous.declaration(), decl.at);
    }
    /** A diagnostic at a declaration's location (a linking deprecation). */
    void diagnosticAt(String level, String message, pl.codeloom.php.ir.IrSourceSpan at) {
        builtins.lastErrorLevel = level;
        builtins.lastErrorMessage = message;
        builtins.lastErrorFile = at.file();
        builtins.lastErrorLine = at.line();
        if (!displaysErrors() || (builtins.errorReporting & ErrorLevels.ofLabel(level)) == 0) return;
        echo("\n" + level + ": " + message + " in " + at.file() + " on line " + at.line() + "\n");
    }

    /** Publish a fully linked unit to this request. PHP symbol keys have already been ASCII-folded. */
    public void install(String path, B1Callable entry, Map<String, B1Callable> declarations,
                        List<B1ClassDecl> types) {
        install(path, entry, declarations, types, List.of());
    }
    /** Publish a fully linked unit and replay its compile-time diagnostics. */
    public void install(String path, B1Callable entry, Map<String, B1Callable> declarations,
                        List<B1ClassDecl> types, List<pl.codeloom.php.ir.IrUnit.Diagnostic> diagnostics) {
        if (!diagnostics.isEmpty()) {
            for (pl.codeloom.php.ir.IrUnit.Diagnostic d : diagnostics) diagnosticAt(d.level(), d.message(), d.at());
        }
        if (!declarations.isEmpty()) {
            for (Map.Entry<String, B1Callable> e : declarations.entrySet()) {
                B1Callable old = functions.get(e.getKey());
                if (old != null) {
                    B1Callable next = e.getValue();
                    throw redeclared("function " + next.display + "()",
                            old.declaredFile == null ? null : new pl.codeloom.php.ir.IrSourceSpan(old.declaredFile, old.declaredLine),
                            new pl.codeloom.php.ir.IrSourceSpan(path, next.declaredLine));
                }
            }
        }
        boolean requestOwned = current != null || leaf != null || requestLinks;
        if (!types.isEmpty()) {
            for (B1ClassDecl type : types) {
                declare(type);
                if (requestOwned) runtimeClasses.add(type.lower);
            }
        }
        if (!declarations.isEmpty()) {
            functions.putAll(declarations);
            functionsVersion++;
            if (requestOwned) runtimeFunctions.addAll(declarations.keySet());
        }
        if (!entry.statementClasses.isEmpty()) {
            for (B1ClassDecl late : entry.statementClasses.values())
                if (late.lower.contains("@anonymous")) anonymousClasses.putIfAbsent(late.lower, late);
        }
        files.put(path, entry);
    }
    /** A fatal error linking a class (the inheritance, interface and trait checks php-src reports as compile errors). */
    pl.codeloom.php.ir.PhpCompileFatal linkFatal(String message,pl.codeloom.php.ir.IrSourceSpan at) {
        B1Array trace = B1Exception.trace(this,frame());
        try { return new pl.codeloom.php.ir.PhpCompileFatal(message,at,B1Exception.traceString(this,trace)); }
        finally { trace.release(this); }
    }
    private RuntimeException redeclared(String name,pl.codeloom.php.ir.IrSourceSpan previous,
                                                           pl.codeloom.php.ir.IrSourceSpan at) {
        B1Array trace = B1Exception.trace(this,frame());
        try {
            String message = "Cannot redeclare " + name + (previous == null ? "" : " (previously declared in " +
                    previous.file() + ":" + previous.line() + ")");
            pl.codeloom.php.ir.PhpCompileFatal fatal = new pl.codeloom.php.ir.PhpCompileFatal(message,at,B1Exception.traceString(this,trace));
            // Embedded hosts own compile-fatal reporting; php-cli reports the runtime fatal before shutdown.
            if (current == null && leaf == null || !cli) return fatal;
            fatalErrorStatus();
            if (displaysErrors()) echo(fatal.diagnostic());
            abortDestructors = true;
            uncaughtFatal = true;
            exitStatus = 255;
            return new B1Exit(255);
        } finally { trace.release(this); }
    }
    /**
     * A web request runs (beginHttpRequest): what the host links for it (its script, at no PHP frame) is the request's
     * too, and {@link #restoreFrom} removes it, so one script's functions and classes never reach another request.
     */
    private boolean requestLinks;
    /** The anonymous classes of the installed units, declared by their first new (ZEND_DECLARE_ANON_CLASS). */
    final Map<String, B1ClassDecl> anonymousClasses = new HashMap<>();
    private ClassDef declareAnonymous(String lower) {
        B1ClassDecl template = anonymousClasses.get(lower);
        if (template == null) return null;
        declare(template);
        return findClass(this, lower);
    }
    public B1Callable file(String path) { return files.get(path); }
    /** Resolved direct-call targets by process-wide symbol id. A function, once declared, stays for the request. */
    private B1Callable[] functionSites = new B1Callable[256];
    private int functionSitesUsed;
    private B1Callable functionBytes(B1Bytes name) {
        int symbol = name.symbol(this);
        B1Callable[] sites = functionSites;
        if (symbol < sites.length) {
            B1Callable fn = sites[symbol];
            if (fn != null) return fn;
        }
        return linkFunction(name.symbolKey(), symbol);
    }
    /** Non-throwing function lookup by bytes (returns null when undefined so call_user_func can throw TypeError). */
    private B1Callable tryFunctionBytes(B1Bytes name) {
        int symbol = name.symbol(this);
        B1Callable[] sites = functionSites;
        if (symbol < sites.length) {
            B1Callable fn = sites[symbol];
            if (fn != null) return fn;
        }
        String key = name.symbolKey();
        if (!functions.containsKey(key)) return null;
        return linkFunction(key, symbol);
    }
    @HotPath
    public static B1Callable function(B1RequestContext ctx, String lower, int symbol) {
        B1Callable[] sites = ctx.functionSites;
        if (symbol < sites.length) {
            B1Callable fn = sites[symbol];
            if (fn != null) return fn;
        }
        return ctx.linkFunction(lower, symbol);
    }
    /** Caches the function's linked callable (B1LazyCallable): a warm call runs it without passing through the stub. */
    private B1Callable linkFunction(String lower, int symbol) {
        B1Callable fn = function(this, lower).linked(this);
        if (symbol >= functionSites.length) functionSites = Arrays.copyOf(functionSites, Math.max(symbol + 1, functionSites.length * 2));
        functionSites[symbol] = fn;
        if (symbol >= functionSitesUsed) functionSitesUsed = symbol + 1;
        return fn;
    }
    /** An explicitly qualified namespaced function call (no global fallback; Error names it as written). */
    @HotPath
    public static B1Callable qualifiedFunction(B1RequestContext ctx, String lower, String name, int symbol) {
        B1Callable[] sites = ctx.functionSites;
        if (symbol < sites.length) {
            B1Callable fn = sites[symbol];
            if (fn != null) return fn;
        }
        return ctx.linkQualifiedFunction(lower, name, symbol);
    }
    private B1Callable linkQualifiedFunction(String lower, String name, int symbol) {
        B1Callable fn = functions.get(lower);
        if (fn == null) throw undefinedFunction(name);
        fn = fn.linked(this);
        if (symbol >= functionSites.length) functionSites = Arrays.copyOf(functionSites, Math.max(symbol + 1, functionSites.length * 2));
        functionSites[symbol] = fn;
        if (symbol >= functionSitesUsed) functionSitesUsed = symbol + 1;
        return fn;
    }
    @HotPath(lookup = true)
    public static B1Callable function(B1RequestContext ctx, String lower) {
        var fn = ctx.functions.get(lower);
        if (fn == null) throw ctx.undefinedFunction(lower);
        return fn;
    }
    private B1Thrown undefinedFunction(String name) {
        return error("Error","Call to undefined function " + name + "()");
    }
    /** INIT_NS_FCALL_BY_NAME: an unqualified call in a namespace, the namespaced function else the global one (a
     * namespaced name passes itself as the fallback, one probe). The Error names the function as written. Not a
     * single-probe lookup: namespaced code (WordPress has none) pays the fallback's second probe. */
    public static B1Callable namespacedFunction(B1RequestContext ctx, String lower, String fallback, String name) {
        B1Callable fn = ctx.functions.get(lower);
        if (fn == null && !fallback.equals(lower)) fn = ctx.functions.get(fallback);
        if (fn == null) throw ctx.error("Error","Call to undefined function " + name + "()");
        return fn;
    }
    /** Bumped whenever the function table changes: a resolution {@link #namespacedSites} holds is current while
     * its version is. */
    int functionsVersion;
    /** Namespaced calls' resolutions by the symbol id of the namespaced name, with the table version each was made at
     * (the namespaced function, or the global fallback while no function has been declared since). */
    private B1Callable[] namespacedSites = new B1Callable[64];
    private int[] namespacedVersions = new int[64];
    private int namespacedSitesUsed;
    /** namespacedFunction at a call site that names its symbol: an array load while the function table is unchanged. */
    @HotPath
    public static B1Callable namespacedFunction(B1RequestContext ctx, String lower, String fallback, String name, int symbol) {
        B1Callable[] sites = ctx.namespacedSites;
        if (symbol < sites.length) {
            B1Callable fn = sites[symbol];
            if (fn != null && ctx.namespacedVersions[symbol] == ctx.functionsVersion) return fn;
        }
        return ctx.linkNamespaced(lower, fallback, name, symbol);
    }
    private B1Callable linkNamespaced(String lower, String fallback, String name, int symbol) {
        B1Callable fn = namespacedFunction(this, lower, fallback, name).linked(this);
        if (symbol >= namespacedSites.length) {
            int size = Math.max(symbol + 1, namespacedSites.length * 2);
            namespacedSites = Arrays.copyOf(namespacedSites, size);
            namespacedVersions = Arrays.copyOf(namespacedVersions, size);
        }
        namespacedSites[symbol] = fn;
        namespacedVersions[symbol] = functionsVersion;
        if (symbol >= namespacedSitesUsed) namespacedSitesUsed = symbol + 1;
        return fn;
    }
    @HotPath(lookup = true)
    private static ClassDef findClass(B1RequestContext ctx, String lower) { return ctx.classes.get(lower); }
    /** Declared classes by symbol id: a class, once declared, stays for the request. */
    private ClassDef[] classSites = new ClassDef[64];
    private int classSitesUsed;
    private ClassDef classAtBytes(B1Bytes cls) {
        int symbol = cls.symbol(this);
        if (symbol < classSites.length) {
            ClassDef def = classSites[symbol];
            if (def != null) return def;
        }
        return classAt(cls.symbolKey(), symbol);
    }
    ClassDef classAt(String lower, int symbol) {
        if (symbol < classSites.length) {
            ClassDef def = classSites[symbol];
            if (def != null) return def;
        }
        ClassDef def = findClass(this, lower);
        if (def == null) return null;
        if (symbol >= classSites.length) classSites = Arrays.copyOf(classSites, Math.max(symbol + 1, classSites.length * 2));
        if (symbol >= classSitesUsed) classSitesUsed = symbol + 1;
        return classSites[symbol] = def;
    }
    public B1Callable method(String lowerClass,String lowerMethod) {
        ClassDef def = findClass(this,lowerClass);
        return def == null ? null : def.method(this,lowerMethod);
    }
    /** A class's resolved methods by symbol id. Class definitions are shared by contexts; the table only caches the
     * immutable method map, and a racing reader that misses a slot falls back to the map. */
    public static final class MethodSites {
        /**
         * The methods linked by symbol id so far: an open-addressed table (key symbol + 1, 0 empty) holding each
         * name's linked callable, or null for a name the class lacks (a miss is kept too: the method map is
         * immutable). Sized by the names actually called on the class, not by the registry; published whole
         * (copy-on-write under the lock), so a reader sees a complete table or the previous one.
         */
        private volatile MethodTable methods = new MethodTable(4);
        static final class MethodTable {
            final int[] keys;
            final B1Callable[] fns;
            final int mask;
            int size;
            MethodTable(int capacity) { keys = new int[capacity]; fns = new B1Callable[capacity]; mask = capacity - 1; }
            /** The slot of symbol's entry, or the empty slot where it goes. */
            int find(int symbol) {
                int key = symbol + 1, i = (symbol * 0x9E3779B1 >>> 16) & mask;
                while (keys[i] != 0 && keys[i] != key) i = (i + 1) & mask;
                return i;
            }
        }
        /** The method a symbol names: linked, null when the class has none; B1Array.MISSING when not yet linked. */
        Object methodAt(int symbol) {
            MethodTable t = methods;
            int[] keys = t.keys;
            int key = symbol + 1, i = (symbol * 0x9E3779B1 >>> 16) & t.mask;
            for (int k; (k = keys[i]) != 0; i = (i + 1) & t.mask) if (k == key) return t.fns[i];
            return B1Array.MISSING;
        }
        /** Immutable power-of-two flat table of the class's methods by interned folded name (eliminates MapN.probe). */
        static final class MethodMap {
            static final MethodMap EMPTY = new MethodMap(new String[0], new B1Callable[0]);
            final String[] keys;
            final B1Callable[] vals;
            final int mask;
            private MethodMap(String[] keys, B1Callable[] vals) {
                this.keys = keys;
                this.vals = vals;
                this.mask = keys.length - 1;
            }
            static MethodMap of(Map<String, B1Callable> methods) {
                int n = methods.size();
                if (n == 0) return EMPTY;
                int cap = Math.max(4, Integer.highestOneBit(n * 2) * 2);
                String[] ks = new String[cap];
                B1Callable[] vs = new B1Callable[cap];
                int m = cap - 1;
                for (Map.Entry<String, B1Callable> e : methods.entrySet()) {
                    String k = e.getKey().intern();
                    int s = k.hashCode() & m;
                    while (ks[s] != null) s = (s + 1) & m;
                    ks[s] = k;
                    vs[s] = e.getValue();
                }
                return new MethodMap(ks, vs);
            }
            B1Callable get(String lower) {
                String[] ks = keys;
                if (ks.length == 0) return null;
                int m = mask;
                int s = lower.hashCode() & m;
                for (String k; (k = ks[s]) != null; s = (s + 1) & m) {
                    if (k == lower || k.equals(lower)) return vals[s];
                }
                return null;
            }
        }
        private final MethodMap methodMap;
        B1Callable method(String lower) { return methodMap.get(lower); }
        /** The instance property layout: declared names (interned), their array keys, declarations, visibility. */
        final String[] names;
        final B1Bytes[] keys;
        final Property[] declarations;
        final int[] visibility;
        /** The initial slots of a new instance when every declared property holds an uncounted value (scalar or
         * frozen literal array) from the start: an untyped initialized one, or an inline typed one (its default
         * one its type takes as it is, or int to float; without a default {@link B1Object#UNINIT}). A new object
         * then clones them. Null otherwise. */
        final Object[] plainDefaults;
        /** Whether a declared default is a constant expression (B1Linkage.Deferred): it evaluates before the first
         * object exists (B1ClassRuntime.updateDefaults). */
        final boolean deferredDefaults;
        private static Object[] plainDefaults(Property[] declarations, boolean[] inlineTyped, byte[] typeKind) {
            Object[] values = new Object[declarations.length];
            for (int i = 0; i < declarations.length; i++) {
                Property p = declarations[i];
                if (p == null || p.type() != null && !inlineTyped[i]) return null;
                if (!p.initialized()) {
                    if (p.type() == null) return null;
                    values[i] = B1Object.UNINIT;
                    continue;
                }
                Object v = p.initial();
                if (!(v == null || v instanceof Long || v instanceof B1Bytes || v instanceof Boolean || v instanceof Double
                        || v instanceof B1Array a && a.frozen())) return null;
                if (p.type() != null) {
                    int kind = typeKind[i];
                    if (v == null) { if (!acceptsNull(p.type())) return null; }
                    else if ((kind & 7) == TYPE_FLOAT && v instanceof Long l) v = (double) l;
                    else if (!(kind != TYPE_OTHER && fastAccepts(kind, v))) return null;
                }
                values[i] = v;
            }
            return values;
        }
        /** Per slot: a typed property whose value the slot holds itself (or {@link B1Object#UNINIT}), its type
         * checked on each write from this layout; it becomes a typed B1Ref only when referenced, unset or reflected.
         * A readonly or hooked/asymmetric one keeps its B1Ref. */
        final boolean[] inlineTyped;
        /** Per inline typed slot: the TYPE_* of its type (with TYPE_NULLABLE) a write checks inline, TYPE_OTHER
         * for one B1Types decides. */
        final byte[] typeKind;
        static final int TYPE_OTHER = 0, TYPE_MIXED = 1, TYPE_INT = 2, TYPE_FLOAT = 3, TYPE_STRING = 4, TYPE_BOOL = 5,
                TYPE_ARRAY = 6, TYPE_NULLABLE = 8;
        public static int getterTypeKind(String type) {
            if (type == null || type.equals("mixed")) return TYPE_MIXED;
            return typeKind(type);
        }
        private static byte typeKind(String type) {
            if (type == null) return TYPE_OTHER;
            boolean nullable = type.startsWith("?");
            int kind = switch (nullable ? type.substring(1) : type) {
                case "mixed" -> nullable ? TYPE_OTHER : TYPE_MIXED;
                case "int" -> TYPE_INT;
                case "float" -> TYPE_FLOAT;
                case "string" -> TYPE_STRING;
                case "bool" -> TYPE_BOOL;
                case "array" -> TYPE_ARRAY;
                default -> TYPE_OTHER;
            };
            return (byte) (kind == TYPE_OTHER ? kind : nullable ? kind | TYPE_NULLABLE : kind);
        }
        /** ?T, mixed, or a union with null. */
        private static boolean acceptsNull(String type) {
            if (type.startsWith("?") || type.equals("mixed")) return true;
            for (String part : type.split("[|]")) if (part.equals("null")) return true;
            return false;
        }
        /** Whether a value of the kind's type as it is (no coercion). */
        static boolean fastAccepts(int kind, Object v) {
            if (v == null) return (kind & TYPE_NULLABLE) != 0 || kind == TYPE_MIXED;
            return switch (kind & 7) {
                case TYPE_MIXED -> true;
                case TYPE_INT -> v instanceof Long;
                case TYPE_FLOAT -> v instanceof Double;
                case TYPE_STRING -> v instanceof B1Bytes;
                case TYPE_BOOL -> v instanceof Boolean;
                case TYPE_ARRAY -> v instanceof B1Array;
                default -> false;
            };
        }
        /** No two declared slots share a name (get_object_vars can skip the key lookups). */
        final boolean distinctNames;
        /** True when any declared slot is readonly (guards __clone() reinitable scans). */
        final boolean hasReadonly;
        /** True when the class (or an ancestor) defines {@code __destruct}. */
        final boolean hasDestructor;
        /** True when the class (or an ancestor) defines {@code __call} or {@code __callStatic}. */
        final boolean hasMagicCall;
        final boolean hasMagicCallStatic;
        /** Lazily linked magic property and call handlers for this class (published once, immutable thereafter). */
        private volatile B1Callable magicGet, magicSet, magicIsset, magicUnset, magicCallFn, magicCallStaticFn;

        B1Callable magicPropertyHandler(B1RequestContext ctx, int kind) {
            B1Callable fn = switch (kind) {
                case B1Object.IN_GET -> magicGet;
                case B1Object.IN_SET -> magicSet;
                case B1Object.IN_ISSET -> magicIsset;
                case B1Object.IN_UNSET -> magicUnset;
                default -> null;
            };
            return fn != null ? fn : resolveMagicPropertyHandler(ctx, kind);
        }

        private B1Callable resolveMagicPropertyHandler(B1RequestContext ctx, int kind) {
            String name = switch (kind) {
                case B1Object.IN_GET -> "__get";
                case B1Object.IN_SET -> "__set";
                case B1Object.IN_ISSET -> "__isset";
                case B1Object.IN_UNSET -> "__unset";
                default -> throw new IllegalArgumentException("Unknown magic kind " + kind);
            };
            B1Callable fn = methodMap.get(name).linked(ctx);
            switch (kind) {
                case B1Object.IN_GET -> magicGet = fn;
                case B1Object.IN_SET -> magicSet = fn;
                case B1Object.IN_ISSET -> magicIsset = fn;
                case B1Object.IN_UNSET -> magicUnset = fn;
                default -> {}
            }
            return fn;
        }

        private static final int MAGIC_CALL_CACHE_MAX = 256;

        /** Immutable open-addressed cache of case-preserving B1MagicCall stand-ins for this class. */
        private static final class MagicCallTable {
            final String[] names;
            final B1MagicCall[] fns;
            final int mask;
            final int size;
            MagicCallTable(int capacity, int size) {
                this.names = new String[capacity];
                this.fns = new B1MagicCall[capacity];
                this.mask = capacity - 1;
                this.size = size;
            }
            B1MagicCall get(String name) {
                String[] ks = names;
                int m = mask;
                int h = name.hashCode();
                int s = (h ^ (h >>> 16)) & m;
                for (String k; (k = ks[s]) != null; s = (s + 1) & m) {
                    if (k == name || k.equals(name)) return fns[s];
                }
                return null;
            }
        }

        private volatile MagicCallTable magicCalls;
        private volatile MagicCallTable magicStaticCalls;

        B1MagicCall magicCall(B1RequestContext ctx, String name) {
            if (!hasMagicCall) return null;
            MagicCallTable table = magicCalls;
            if (table != null) {
                B1MagicCall hit = table.get(name);
                if (hit != null) return hit;
            }
            return linkMagicCall(ctx, name, false);
        }

        B1MagicCall magicCallStatic(B1RequestContext ctx, String name) {
            if (!hasMagicCallStatic) return null;
            MagicCallTable table = magicStaticCalls;
            if (table != null) {
                B1MagicCall hit = table.get(name);
                if (hit != null) return hit;
            }
            return linkMagicCall(ctx, name, true);
        }

        private B1MagicCall linkMagicCall(B1RequestContext ctx, String name, boolean isStatic) {
            B1Callable handler = isStatic ? magicCallStaticFn : magicCallFn;
            if (handler == null) {
                handler = methodMap.get(isStatic ? "__callstatic" : "__call").linked(ctx);
                if (isStatic) magicCallStaticFn = handler; else magicCallFn = handler;
            }
            B1Bytes sealed = ctx.magicNameBytes(name);
            B1MagicCall created = new B1MagicCall(handler, name, sealed, isStatic);
            return storeMagicCall(name, created, isStatic);
        }

        private synchronized B1MagicCall storeMagicCall(String name, B1MagicCall created, boolean isStatic) {
            MagicCallTable current = isStatic ? magicStaticCalls : magicCalls;
            if (current != null) {
                B1MagicCall existing = current.get(name);
                if (existing != null) return existing;
                if (current.size >= MAGIC_CALL_CACHE_MAX) return created;
            }
            int nextSize = current == null ? 1 : current.size + 1;
            int capacity = current == null ? 8 : current.names.length;
            while (nextSize * 2 > capacity) capacity *= 2;
            MagicCallTable next = new MagicCallTable(capacity, nextSize);
            int mask = next.mask;
            if (current != null) {
                for (int i = 0; i < current.names.length; i++) {
                    String k = current.names[i];
                    if (k == null) continue;
                    int h = k.hashCode();
                    int at = (h ^ (h >>> 16)) & mask;
                    while (next.names[at] != null) at = (at + 1) & mask;
                    next.names[at] = k;
                    next.fns[at] = current.fns[i];
                }
            }
            int h = name.hashCode();
            int at = (h ^ (h >>> 16)) & mask;
            while (next.names[at] != null) at = (at + 1) & mask;
            next.names[at] = name;
            next.fns[at] = created;
            if (isStatic) magicStaticCalls = next; else magicCalls = next;
            return created;
        }
        /** The declared slots' B1Ref declarations, built on first use for the class whose layout this is;
         * published copy-on-write via volatile holder so concurrent workers sharing ClassDef observe full slots. */
        private record RefDecls(ClassDef owner, B1Ref.Decl[] decls) {}
        private volatile RefDecls refDecls;
        B1Ref.Decl refDecl(int slot, ClassDef def) {
            RefDecls r = refDecls;
            return r != null && r.owner == def ? r.decls[slot] : null;
        }
        synchronized B1Ref.Decl keepRefDecl(int slot, ClassDef def, B1Ref.Decl decl) {
            RefDecls r = refDecls;
            if (r == null) {
                B1Ref.Decl[] next = new B1Ref.Decl[names.length];
                next[slot] = decl;
                refDecls = new RefDecls(def, next);
            } else if (r.owner == def && r.decls[slot] == null) {
                B1Ref.Decl[] next = r.decls.clone();
                next[slot] = decl;
                refDecls = new RefDecls(def, next);
            }
            return decl;
        }
        /** Declared slot by property-name symbol, open-addressed as {@link #methods}: keys symbol + 1 (0 empty),
         * values the slot or -1 (not declared); published whole. */
        private volatile int[][] slotTable = {new int[4], new int[4]};
        private int slotCount;
        int slotAt(String name, int symbol) {
            if (symbol < 0) return slotOf(name);
            int[][] table = slotTable;
            int[] keys = table[0];
            int mask = keys.length - 1, key = symbol + 1, i = (symbol * 0x9E3779B1 >>> 16) & mask;
            for (int k; (k = keys[i]) != 0; i = (i + 1) & mask) if (k == key) return table[1][i];
            return linkSlot(name, symbol);
        }
        private synchronized int linkSlot(String name, int symbol) {
            int slot = slotOf(name);
            int[][] current = slotTable;
            int capacity = current[0].length;
            while ((slotCount + 1) * 2 > capacity) capacity *= 2;
            int[] keys = new int[capacity], values = new int[capacity];
            int mask = capacity - 1;
            for (int j = 0; j < current[0].length; j++) {
                int k = current[0][j];
                if (k == 0 || k == symbol + 1) continue;
                int at = ((k - 1) * 0x9E3779B1 >>> 16) & mask;
                while (keys[at] != 0) at = (at + 1) & mask;
                keys[at] = k;
                values[at] = current[1][j];
            }
            int at = (symbol * 0x9E3779B1 >>> 16) & mask;
            while (keys[at] != 0) at = (at + 1) & mask;
            keys[at] = symbol + 1;
            values[at] = slot;
            int count = 0;
            for (int k : keys) if (k != 0) count++;
            slotCount = count;
            slotTable = new int[][]{keys, values};
            return slot;
        }
        /** Per slot: the declaring class (folded, interned; null for a class built without one, which then is
         * the object's own class) and its name as declared, and the class that first declared the property
         * (protected access checks compatibility with it). */
        final String[] owners, ownerNames, roots;
        /** Per slot: 1 for a public property any scope reaches through its name directly; otherwise its
         * visibility, with 8 added when a parent's private property of the same name exists (ZEND_ACC_CHANGED)
         * and {@link #SPECIAL} for a hooked or asymmetric-visibility one: those take {@link B1Object}'s
         * scope-aware lookup. */
        final int[] access;
        /** The access bit of a property with hooks or a set visibility: it takes no slot fast path. */
        static final int SPECIAL = 16;
        MethodSites(List<String> props, Map<String,Integer> visibilities, Map<String,Property> properties,
                    Map<String, B1Callable> methodTable) {
            this(slots(props, visibilities, properties), java.util.function.UnaryOperator.identity(), methodTable);
        }
        private static List<B1Linkage.Slot> slots(List<String> props, Map<String,Integer> visibilities,
                                                  Map<String,Property> properties) {
            List<B1Linkage.Slot> slots = new ArrayList<>(props.size());
            for (String name : props) slots.add(new B1Linkage.Slot(name, visibilities.getOrDefault(name, 1), null, null,
                    null, properties.get(name), false));
            return slots;
        }
        /** A layout of explicit slots (B1Linkage builds an inheriting class's): a name reaches its last slot. */
        public MethodSites(List<B1Linkage.Slot> slots, java.util.function.UnaryOperator<B1Bytes> intern,
                           Map<String, B1Callable> methodTable) {
            this.methodMap = methodTable.isEmpty() ? MethodMap.EMPTY : MethodMap.of(methodTable);
            this.hasDestructor = methodTable.containsKey("__destruct");
            this.hasMagicCall = methodTable.containsKey("__call");
            this.hasMagicCallStatic = methodTable.containsKey("__callstatic");
            int n = slots.size();
            names = new String[n]; keys = new B1Bytes[n]; declarations = new Property[n]; visibility = new int[n];
            owners = new String[n]; ownerNames = new String[n]; roots = new String[n]; access = new int[n];
            inlineTyped = new boolean[n]; typeKind = new byte[n];
            boolean ro = false;
            for (int i = 0; i < n; i++) {
                B1Linkage.Slot slot = slots.get(i);
                String name = slot.name().intern();
                names[i] = name;
                keys[i] = intern.apply(B1Bytes.ofUtf8(name));
                declarations[i] = slot.declaration();
                if (slot.declaration() != null && slot.declaration().isReadonly()) ro = true;
                visibility[i] = slot.visibility();
                owners[i] = slot.owner() == null ? null : slot.owner().intern();
                ownerNames[i] = slot.ownerName();
                roots[i] = slot.root() == null ? owners[i] : slot.root().intern();
                access[i] = slot.visibility() | (slot.changed() ? 8 : 0)
                        | (slot.declaration() != null && slot.declaration().access() != null
                                && slot.declaration().access().special() ? SPECIAL : 0);
                Property d = slot.declaration();
                inlineTyped[i] = d != null && d.type() != null && !d.isStatic() && !d.isReadonly()
                        && (d.access() == null || !d.access().special());
                typeKind[i] = inlineTyped[i] ? typeKind(d.type()) : TYPE_OTHER;
            }
            hasReadonly = ro;
            int cap = Math.max(4, Integer.highestOneBit(Math.max(1, n) * 2) * 2);
            int mask = cap - 1;
            nameSlots = new int[cap];
            int unique = 0;
            for (int i = 0; i < n; i++) {
                String name = names[i];
                int s = name.hashCode() & mask;
                while (nameSlots[s] != 0) {
                    if (names[nameSlots[s] - 1] == name) {
                        nameSlots[s] = i + 1;
                        unique--;
                        break;
                    }
                    s = (s + 1) & mask;
                }
                if (nameSlots[s] == 0) nameSlots[s] = i + 1;
                unique++;
            }
            distinctNames = unique == n;
            plainDefaults = plainDefaults(declarations, inlineTyped, typeKind);
            boolean deferred = false;
            for (Property p : declarations) if (p != null && p.initial() instanceof B1Linkage.Deferred) deferred = true;
            deferredDefaults = deferred;
            byteSlots = new int[cap];
            for (int i = 0; i < n; i++) {
                int s = keys[i].hashCode() & mask;
                while (byteSlots[s] != 0) s = (s + 1) & mask;
                byteSlots[s] = i + 1;
            }
        }
        /** Declared slot of a property name given as String (last slot when shadowed): built once, never written after. */
        private final int[] nameSlots;
        int slotOf(String name) {
            int[] tab = nameSlots;
            int mask = tab.length - 1;
            int s = name.hashCode() & mask;
            int e = tab[s];
            if (e == 0) return -1;
            if (names[e - 1] == name) return e - 1;
            return slotOfStringProbe(name, s, mask);
        }
        private int slotOfStringProbe(String name, int s, int mask) {
            int[] tab = nameSlots;
            String[] ns = names;
            for (;; s = (s + 1) & mask) {
                int e = tab[s];
                if (e == 0) return -1;
                String key = ns[e - 1];
                if (key == name || key.equals(name)) return e - 1;
            }
        }
        /** Declared slot of a property name given as bytes ($obj->$name): built once, never written after. */
        private final int[] byteSlots;
        int slotOf(B1Bytes name) {
            int[] tab = byteSlots;
            int mask = tab.length - 1;
            int s = name.hashCode() & mask;
            int e = tab[s];
            if (e == 0) return -1;
            if (keys[e - 1] == name) return e - 1;
            return slotOfProbe(name, s, mask);
        }
        private int slotOfProbe(B1Bytes name, int s, int mask) {
            int[] tab = byteSlots;
            B1Bytes[] ks = keys;
            for (;; s = (s + 1) & mask) {
                int e = tab[s];
                if (e == 0) return -1;
                B1Bytes key = ks[e - 1];
                if (key == name || key.equals(name)) return e - 1;
            }
        }
        /** Caches the method's linked callable (B1LazyCallable), or that the class has none: a warm call runs it
         * without passing through the stub, and a repeated miss (a __call method) probes no map. */
        B1Callable link(B1RequestContext ctx, String lower, int symbol) {
            B1Callable fn = methodMap.get(lower);
            return store(fn == null ? null : fn.linked(ctx), symbol);
        }
        private synchronized B1Callable store(B1Callable fn, int symbol) {
            MethodTable current = methods;
            int at = current.find(symbol);
            if (current.keys[at] != 0) return current.fns[at];
            if (fn == null && current.size >= 256) return null;
            int capacity = current.keys.length;
            while ((current.size + 1) * 2 > capacity) capacity *= 2;
            MethodTable next = new MethodTable(capacity);
            for (int j = 0; j < current.keys.length; j++) {
                int k = current.keys[j];
                if (k == 0) continue;
                int i = next.find(k - 1);
                next.keys[i] = k;
                next.fns[i] = current.fns[j];
            }
            int i = next.find(symbol);
            next.keys[i] = symbol + 1;
            next.fns[i] = fn;
            next.size = current.size + 1;
            methods = next;
            return fn;
        }
    }
    @HotPath
    public B1Callable resolve(B1Object recv, String lowerName, String name, int symbol) {
        ClassDef def = recv.definition();
        B1Callable target = def.methodAt(this, lowerName, symbol);
        if (target == null || target.access != 1) return scopedMethod(recv, def, target, lowerName, name, symbol);
        return target;
    }
    /** A method zend_std_get_method resolved through its slow path for a receiver's class, a method symbol and a
     * calling scope (null: none); a __call stand-in (B1MagicCall) names the method as the call wrote it, so it is
     * reused only by a call that wrote the same name (a call site's name is one constant string). */
    private record ScopedMethod(ClassDef cls, int symbol, String scope, B1Callable fn) {}
    /** The slow path's resolutions, direct-mapped by receiver class (identity) and method symbol: a result depends
     * only on those, the scope and the request's class hierarchy, which stays for the request (restoreFrom clears
     * the table; class definitions are shared by the contexts of a code cache, so the table is the context's). An
     * internal object's forwarded method is not kept. */
    private final ScopedMethod[] scopedMethods = new ScopedMethod[1 << 12];
    private boolean scopedMethodsDirty;
    private B1Callable scopedMethod(B1Object recv, ClassDef def, B1Callable target, String lowerName, String name, int symbol) {
        String scope = scope();
        int index = (System.identityHashCode(def) * 0x9E3779B1 + symbol * 0x7FEB352D) >>> 20;
        ScopedMethod hit = scopedMethods[index];
        if (hit != null && hit.cls() == def && hit.symbol() == symbol && java.util.Objects.equals(scope, hit.scope())) {
            B1Callable fn = hit.fn();
            if (!(fn instanceof B1MagicCall magic)) return fn;
            if (magic.name() == name || magic.name().equals(name)) return magic;
            B1MagicCall renamed = def.sites().magicCall(this, name);
            scopedMethods[index] = new ScopedMethod(def, symbol, scope, renamed);
            return renamed;
        }
        B1Callable fn = methodAccess(recv, target, lowerName, name);
        if (!(target == null && recv instanceof B1InternalObject)) {
            scopedMethods[index] = new ScopedMethod(def, symbol, scope, fn);
            scopedMethodsDirty = true;
        }
        return fn;
    }
    private B1Callable resolveBytes(B1Object recv, B1Bytes name) {
        B1Callable target = recv.definition().methodAtBytes(this, name, name.symbol(this));
        if (target == null || target.access != 1) return methodAccess(recv, target, name.symbolKey(), name.toString());
        return target;
    }
    /** Non-throwing method lookup for call_user_func / forwardOwned; returns null when not callable. */
    private B1Callable tryResolveBytes(B1Object recv, B1Bytes name) {
        B1Callable target = recv.definition().methodAtBytes(this, name, name.symbol(this));
        if (target != null && target.access == 1) return target;
        return tryResolveBytesSlow(recv, target, name);
    }
    private B1Callable tryResolveBytesSlow(B1Object recv, B1Callable target, B1Bytes name) {
        String lowerName = name.symbolKey();
        String scope = scope();
        if (scope != null && (target == null || !scope.equals(target.scope)) && !scope.equals(recv.type)) {
            ClassDef scopeDef = findClass(this, scope);
            if (scopeDef != null && recv.definition().isA(scopeDef)) {
                B1Callable own = scopeDef.method(this, lowerName);
                if (own != null && own.visibility == 4 && scope.equals(own.scope)) return own.linked(this);
            }
        }
        if (target != null && callableFromScope(target)) return target;
        return recv.layout.magicCall(this, name.toString());
    }
    public B1Callable resolve(B1Object recv, String lowerName, String name) {
        B1Callable target = recv.method(this,lowerName);
        if (target == null || target.access != 1) return methodAccess(recv, target, lowerName, name);
        return target;
    }
    /** zend_std_get_method's slow path: the scope's own private method of that name (a parent's, which the class
     * redeclared), the method when the scope may call it, else __call, else the error. */
    private B1Callable methodAccess(B1Object recv, B1Callable target, String lowerName, String name) {
        String scope = scope();
        if (scope != null && (target == null || !scope.equals(target.scope)) && !scope.equals(recv.type)) {
            ClassDef scopeDef = findClass(this, scope);
            if (scopeDef != null && recv.definition().isA(scopeDef)) {
                B1Callable own = scopeDef.method(this, lowerName);
                if (own != null && own.visibility == 4 && scope.equals(own.scope)) return own.linked(this);
            }
        }
        if (target != null && callableFromScope(target)) return target;
        B1Callable magic = recv.layout.magicCall(this, name);
        if (magic != null) return magic;
        if (target == null && recv instanceof B1InternalObject in) {
            B1Callable forwarded = B1SplIters.forwardedMethod(this, in, lowerName, name);
            if (forwarded != null) return forwarded;
        }
        if (target == null) throw recv.undefinedMethod(this, name);
        visible(target);
        return target;
    }
    /** zend_std_get_constructor: a non-public constructor is callable from its class (protected: its hierarchy). */
    public B1Callable constructor(B1Object recv) {
        B1Callable ctor = recv.method(this,"__construct");
        if (ctor != null && !callableFromScope(ctor))
            throw error("Error","Call to " + (ctor.visibility == 2 ? "protected" : "private") + " " + ctor.display + "() from " + scopeName());
        return ctor == null ? null : ctor.linked(this);
    }

    /** Fast-path new Class at a static site using the per-request classSites cache. */
    public B1Object allocateAt(String lower, String name, int symbol) {
        ClassDef[] sites = classSites;
        if (symbol < sites.length) {
            ClassDef cls = sites[symbol];
            if (cls != null && cls.link().fastNew && (pendingStatics.isEmpty() || staticsReady.contains(cls)))
                return new B1Object(this, acquireObjectId(), cls.lower(), cls);
        }
        return allocateAtSlow(lower, name, symbol);
    }
    private B1Object allocateAtSlow(String lower, String name, int symbol) {
        B1Object obj = allocate(lower, name);
        if (!lower.equals("self") && !lower.equals("parent") && !lower.equals("static") && !lower.contains("@anonymous")) {
            ClassDef def = obj.definition();
            if (symbol >= classSites.length) classSites = Arrays.copyOf(classSites, Math.max(symbol + 1, classSites.length * 2));
            if (symbol >= classSitesUsed) classSitesUsed = symbol + 1;
            classSites[symbol] = def;
        }
        return obj;
    }
    /** new Class (lower its folded name, or self, parent, static): the class autoloads; an abstract class, an
     * interface or a trait cannot be instantiated. */
    public B1Object allocate(String lower, String name) {
        ClassDef cls = lower.equals("self") || lower.equals("parent") || lower.equals("static")
                ? classRuntime.reference(lower, false) : findClass(this, lower);
        if (cls == null && lower.contains("@anonymous")) cls = declareAnonymous(lower);
        if (cls == null) cls = classRuntime.lookup(name, true);
        if (cls == null) throw error("Error", "Class \"" + name + "\" not found");
        lower = cls.lower();
        int flags = cls.link().flags;
        if ((flags & (B1Linkage.ABSTRACT | B1Linkage.INTERFACE | B1Linkage.TRAIT | B1Linkage.ENUM)) != 0)
            throw error("Error", "Cannot instantiate " + ((flags & B1Linkage.INTERFACE) != 0 ? "interface "
                    : (flags & B1Linkage.TRAIT) != 0 ? "trait "
                    : (flags & B1Linkage.ENUM) != 0 ? "enum " : "abstract class ") + cls.name());
        updateStatics(cls);
        if (cls.sites().deferredDefaults) classRuntime.updateDefaults(cls);
        if (lower.equals("closure")) throw error("Error", "Instantiation of class Closure is not allowed");
        if (lower.equals("fiber")) return track(new B1Fiber(this,cls));
        if (lower.equals("generator")) throw error("Error","The \"Generator\" class is reserved for internal use and cannot be manually instantiated");
        if (lower.equals("sensitiveparametervalue")) {
            B1InternalObject obj = new B1InternalObject(this, acquireObjectId(), lower, cls, new SensitiveValueState(this));
            obj.constructing = true;
            return obj;
        }
        if (lower.equals("weakmap")) {
            B1WeakClasses.WeakMapState state = new B1WeakClasses.WeakMapState(this);
            B1InternalObject map = new B1InternalObject(this, acquireObjectId(), lower, cls, state);
            state.owner = map;
            return map;
        }
        if (lower.equals("weakreference")) {
            B1InternalObject obj = new B1InternalObject(this, acquireObjectId(), lower, cls, null);
            obj.constructing = true;
            return obj;
        }
        if (cls.link().internalObject) {
            Object state = B1Linkage.isSplClass(cls) ? B1SplClasses.createState(this, cls) : null;
            B1InternalObject internal = new B1InternalObject(this, acquireObjectId(), lower, cls, state);
            if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) destructibles.add(internal);
            return internal;
        }
        if (B1DateClasses.needsDateState(cls)) {
            B1InternalObject obj = new B1InternalObject(this, acquireObjectId(), lower, cls,
                    B1DateClasses.newUninitState(this, cls));
            obj.constructing = true;
            if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) destructibles.add(obj);
            return obj;
        }
        B1Object obj = new B1Object(this, acquireObjectId(), lower, cls);
        if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) destructibles.add(obj);
        if (cls.link().throwable) {
            B1Frame at = frame();
            obj.writeInternal(this, "line", at == null ? 0L : (long) at.line);
            obj.writeInternal(this, "file", at == null ? B1Bytes.EMPTY : B1Bytes.ofUtf8(at.file()));
            if (obj.read("code") == null) obj.writeInternal(this, "code", 0L);
            B1Array trace = B1Exception.trace(this,at);
            obj.writeInternal(this, "trace",trace);
            B1Object.release(this,trace);
        }
        return obj;
    }
    /**
     * object_init_ex of an internal class (B1BuiltinRegistry.Builder#addClass) for a builtin: no constructor runs, and
     * the object carries the builtin's state (B1InternalObject), owned by the caller.
     */
    public B1InternalObject allocateInternal(String name, Object internal) {
        String lower = folded(name);
        ClassDef cls = findClass(this, lower);
        if (cls == null) throw new IllegalStateException("internal class " + name + " is not registered");
        return new B1InternalObject(this, acquireObjectId(), lower, cls, internal);
    }
    void forget(B1Object obj) { destructibles.remove(obj); }
    public int liveDestructibleCount() { return destructibles.size(); }

    /** Allocates a per-request enum case singleton with readonly $name (and $value for backed enums). */
    B1Object allocateEnumCase(ClassDef cls, String caseName, Object backingValue) {
        B1Object obj = new B1Object(this, acquireObjectId(), cls.lower(), cls);
        obj.initEnumCase(this, B1Bytes.ofUtf8(caseName), backingValue);
        return obj;
    }

    /** Synthesized UnitEnum::cases(), BackedEnum::from(), BackedEnum::tryFrom() static method callable. */
    public static B1Callable enumMethod(String enumName, String lowerEnum, String methodName) {
        int kind = methodName.equals("cases") ? 0 : methodName.equals("from") ? 1 : 2;
        String[] params = kind == 0 ? new String[0] : new String[]{"value"};
        B1Callable fn = new B1Callable(new boolean[params.length], params) {
            private Object dispatch(B1RequestContext ctx, int argc, Object a0) {
                if (kind == 0) {
                    if (argc != 0) throw ctx.error("ArgumentCountError",
                            enumName + "::cases() expects exactly 0 arguments, " + argc + " given");
                    return ctx.classRuntime.enumCases(ctx.classDefinition(lowerEnum));
                }
                if (argc != 1) throw ctx.error("ArgumentCountError",
                        enumName + "::" + methodName + "() expects exactly 1 argument, " + argc + " given");
                return ctx.classRuntime.enumFrom(ctx.classDefinition(lowerEnum), a0, kind == 2);
            }
            @Override public Object invoke0(B1RequestContext ctx, B1Object self) { return dispatch(ctx, 0, null); }
            @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
                if (a == OMITTED) return dispatch(ctx, 0, null);
                if (a instanceof ShortNamed sn) return dispatch(ctx, sn.count(), sn.at(0));
                return dispatch(ctx, 1, a);
            }
            @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { return dispatch(ctx, 2, a); }
            @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
                return dispatch(ctx, args.length, args.length > 0 ? args[0] : null);
            }
        };
        fn.isStatic = true;
        fn.visibility = 1;
        fn.access = 1;
        fn.requiredParams = params.length;
        fn.scope = lowerEnum;
        fn.root = kind == 0 ? "unitenum" : "backedenum";
        fn.display = enumName + "::" + methodName;
        return fn;
    }

    /** PHP 8.1 constant-expression new Class(...): resolves class and allocates object before evaluating arguments. */
    public B1Object constNewAlloc(String className, String scopeOwner) {
        return allocateConst(className, scopeOwner);
    }
    /** PHP 8.1 constant-expression new Class() with 0 arguments. Returns owned B1Object. */
    public B1Object constNew0(String className, String scopeOwner) {
        B1Object obj = allocateConst(className, scopeOwner);
        B1Callable ctor;
        try {
            ctor = constructor(obj);
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(this, obj, ex));
            throw ex;
        }
        if (ctor != null) {
            try {
                B1Object.release(this, ctor.invoke0(this, obj));
            } catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(this, obj, ex));
                throw ex;
            }
        }
        obj.constructing = false;
        return obj;
    }
    /** PHP 8.1 constant-expression new Class(...args) on a pre-allocated obj. Takes ownership of obj and args[] elements. */
    public B1Object constNewConstruct(B1Object obj, Object[] args, String[] names, boolean[] unpacks) {
        Throwable pending = null;
        try {
            B1Callable ctor = constructor(obj);
            if (ctor != null) {
                if (names == null && unpacks == null) {
                    Object res = switch (args.length) {
                        case 0 -> ctor.invoke0(this, obj);
                        case 1 -> ctor.invoke1(this, obj, args[0]);
                        case 2 -> ctor.invoke2(this, obj, args[0], args[1]);
                        case 3 -> ctor.invoke3(this, obj, args[0], args[1], args[2]);
                        default -> ctor.invoke(this, obj, args.clone());
                    };
                    B1Object.release(this, res);
                } else {
                    Object res;
                    B1ArgCollector col = B1ArgCollector.acquire(this, ctor, false);
                    try {
                        for (int i = 0; i < args.length; i++) {
                            if (unpacks != null && unpacks[i]) col.unpackValue(this, args[i]);
                            else if (names != null && names[i] != null) col.addNamedValue(this, names[i], args[i], false);
                            else col.addValueChecked(this, args[i], false);
                        }
                        res = col.invoke(this, obj, null, frame(), false, false, null, null);
                    } catch (Throwable ex) {
                        col.unwind(this, ex);
                        throw ex;
                    }
                    B1Object.release(this, res);
                }
            }
            obj.constructing = false;
        } catch (Throwable ex) {
            pending = ex;
        }
        for (Object v : args) pending = B1Thrown.released(this, v, pending);
        if (pending != null) {
            pending = B1Thrown.released(this, obj, pending);
            B1Thrown.propagate(pending);
        }
        return obj;
    }
    private B1Object allocateConst(String className, String scopeOwner) {
        if ("self".equals(className) && scopeOwner != null) {
            ClassDef def = findClass(this, scopeOwner);
            if (def != null) return allocate(def.lower(), def.name());
        }
        if ("parent".equals(className) && scopeOwner != null) {
            ClassDef def = findClass(this, scopeOwner);
            ClassDef parent = def == null ? null : def.parent();
            if (parent == null) throw error("Error", "Cannot access \"parent\" when current class scope has no parent");
            return allocate(parent.lower(), parent.name());
        }
        return allocate(folded(className), className);
    }
    /** Releases evaluated argument array elements and pre-allocated object on exception during ConstNew arg evaluation. */
    public Throwable releaseConstNewArgs(B1Object obj, Object[] values, Throwable pending) {
        for (Object v : values) {
            if (v != null) pending = B1Thrown.released(this, v, pending);
        }
        obj.constructing = false;
        pending = B1Thrown.released(this, obj, pending);
        return pending;
    }

    /** Whether the next called returnsByRef function should return its B1Ref directly instead of unwrapping. */
    boolean returnRef;
    /** The builtin a direct call site is about to call (B1BytecodeEmit.directFrameCall): any other call of a builtin
     * that refuses dynamic calls (zend_forbid_dynamic_call) is dynamic. */
    private B1Callable directCall;
    /** Whether a direct call_user_func() forwarding into a target discards its result (#[\NoDiscard]). */
    boolean discardNextCall;
    public void directCall(B1Callable fn) { directCall = fn; }
    /** A forwarding callable (B1LazyCallable) passes its call on to to: the caller's move and discard requests, made
     * for from, follow it (the caller is the current frame: a leaf's frame has not taken any). */
    void handOff(B1Callable from, B1Callable to) {
        if (moved == from) moved = to;
        B1Frame caller = current;
        if (caller != null) caller.transferDiscarded(from, to);
    }
    /** The entry of a function declared #[\Deprecated] (suffix deprecated) or #[\NoDiscard] (suffix noDiscard), in
     * the caller's frame: E_DEPRECATED for the call, then E_WARNING when the caller discards its result. */
    public void attributedCall(B1Callable fn, String deprecated, String noDiscard) {
        B1Frame caller = frame();
        boolean discarded = discardNextCall || (caller != null && caller.discards(fn));
        discardNextCall = false;
        boolean method = fn.scope != null && fn.display != null && fn.display.contains("::");
        if (deprecated != null) diagnostic("Deprecated", (method ? "Method " : "Function ") + fn.display + "() is deprecated" + deprecated);
        if (noDiscard != null && discarded)
            diagnostic("Warning", "The return value of " + (method ? "method " : "function ") + fn.display
                    + "() should either be used or intentionally ignored by casting it as (void)" + noDiscard);
    }
    boolean takeDirectCall(B1Callable fn) {
        boolean direct = directCall == fn;
        directCall = null;
        return direct;
    }
    public void wantReturnRef(boolean on) { returnRef = on; }
    public void wantReturnRef(B1Callable callee) { returnRef = callee != null && callee.returnsByRef; }
    boolean takeReturnRef() {
        boolean v = returnRef;
        returnRef = false;
        return v;
    }

    /** Fast frames outside fibers are strictly nested: the request reuses one frame per depth (grown on demand,
     * bounded by the deepest fast call stack of this request). */
    private B1Frame[] fastFrames = new B1Frame[32];
    private int fastDepth;
    /** A fast frame: CVs and temporaries live in the generated method. */
    public B1Frame enterFast(B1Callable fn) {
        // First: reading the caller can build a deferred leaf call's frame, which takes the pool slot below ours.
        B1Frame caller = leaf == null ? current : frame();
        B1Frame[] pool = fastFrames;
        int depth = fastDepth;
        B1Frame f;
        if (depth < pool.length && (f = pool[depth]) != null) fastDepth = depth + 1;
        else f = allocFastFrame(depth);
        f.reenter(caller, fn);
        returnRef = false;
        discardNextCall = false;
        if (caller != null) {
            B1Closure next = caller.nextClosure;
            if (next != null) {
                caller.nextClosure = null;
                // A builtin a closure wraps leaves nextClosure behind: only the closure's own body adopts it.
                if (next.enters(fn)) f.setClosure(next);
            }
        } else enterFastOrphan(f);
        current = f;
        return f;
    }
    private B1Frame allocFastFrame(int depth) {
        B1Frame[] pool = fastFrames;
        if (depth == pool.length) pool = fastFrames = java.util.Arrays.copyOf(pool, depth * 2);
        B1Frame f = pool[depth];
        if (f == null) f = pool[depth] = B1Frame.pooled();
        fastDepth = depth + 1;
        return f;
    }
    private void enterFastOrphan(B1Frame f) {
        if (currentFiber != null) {
            B1Closure c = currentFiber.entryClosure();
            if (c != null) f.setClosure(c);
        } else if (orphanClosure != null) { f.setClosure(orphanClosure); orphanClosure = null; }
    }
    /** Flat value stack for pooled frame-mode B1Frames (locals + temps), strictly LIFO outside fibers/generators. */
    private Object[] valueStack = new Object[256];
    private int valueSp;
    /** Pooled frame-mode B1Frames (reused strictly LIFO outside fibers/generators). */
    private B1Frame[] framePool = new B1Frame[32];
    private int frameDepth;
    private B1Frame allocPooledFrame(int depth) {
        B1Frame[] pool = framePool;
        if (depth == pool.length) pool = framePool = java.util.Arrays.copyOf(pool, depth * 2);
        B1Frame f = pool[depth];
        if (f == null) f = pool[depth] = B1Frame.pooledFrame();
        frameDepth = depth + 1;
        return f;
    }
    private Object[] growValueStack(int needed) {
        int cap = valueStack.length;
        while (cap < needed) cap *= 2;
        Object[] next = Arrays.copyOf(valueStack, cap);
        valueStack = next;
        for (int i = 0; i < frameDepth; i++) framePool[i].updateStack(next);
        return next;
    }
    public B1Frame enter(B1Callable fn, int temps, boolean top) {
        // a file body included inside a function shares the caller's variables, as an eval'd body does
        boolean scoped = top && scopedEntry;
        scopedEntry = false;
        // like an eval'd body's frame it stays top (leave() does not unbind the caller's slots it borrowed)
        if (top && !fn.evalBody && !scoped) for (String name : fn.locals) globals.putIfAbsent(name, null);
        boolean eval = fn.evalBody || scoped;
        B1Frame caller = frame();
        int localCount = fn.locals.length;
        B1Frame frame;
        if (currentFiber == null && !fn.generator) {
            int depth = frameDepth;
            B1Frame[] pool = framePool;
            if (depth < pool.length && (frame = pool[depth]) != null) frameDepth = depth + 1;
            else frame = allocPooledFrame(depth);
            int base = valueSp;
            int nextSp = base + localCount + temps;
            Object[] stack = valueStack;
            if (nextSp > stack.length) stack = growValueStack(nextSp);
            valueSp = nextSp;
            frame.reenterFrame(caller, fn, stack, base, localCount, temps, top, eval);
        } else {
            int total = localCount + temps;
            frame = new B1Frame(caller, fn, total == 0 ? B1Frame.NO_TEMPS : new Object[total], localCount, temps, top, eval);
        }
        current = frame;
        frame.returnRef = takeReturnRef() && fn.returnsByRef;
        discardNextCall = false;
        if (frame.caller != null) {
            B1Closure next = frame.caller.nextClosure;
            frame.caller.nextClosure = null;
            if (next != null && next.enters(fn)) frame.setClosure(next);
            if (eval) frame.attachEval(this, frame.caller);
        }
        if (frame.caller == null && currentFiber != null) {
            B1Closure c = currentFiber.entryClosure();
            if (c != null) frame.setClosure(c);
        } else if (frame.caller == null && orphanClosure != null) { frame.setClosure(orphanClosure); orphanClosure = null; }
        return frame;
    }
    void pop(B1Frame f) {
        if (current != f || leaf != null) throw new IllegalStateException("unbalanced PHP frame");
        current = f.caller;
    }
    /** The fast frame finished leaving (after its CVs were destructed): its pool slot is free again. */
    void release(B1Frame f) {
        if (fastFrames[--fastDepth] != f) throw new IllegalStateException("unbalanced fast PHP frame");
        f.retire();
    }
    /** The pooled frame-mode frame finished leaving: clear its stack slice and return the frame to the pool. */
    void releaseFrame(B1Frame f) {
        int nextDepth = frameDepth - 1;
        if (nextDepth < 0 || framePool[nextDepth] != f) throw new IllegalStateException("unbalanced pooled PHP frame");
        int base = f.localBase;
        int top = base + f.localCount + f.tempCount;
        if (valueSp != top) throw new IllegalStateException("unbalanced PHP value stack");
        frameDepth = nextDepth;
        if (top > base) Arrays.fill(valueStack, base, top, null);
        valueSp = base;
        f.retireFrame();
    }
    long globalVersion;
    B1Ref bindGlobal(String name,B1Ref slot) { globalVersion++; return globals.put(name,slot); }
    B1Ref removeGlobal(String name) { globalVersion++; return globals.remove(name); }
    B1Ref global(String name) {
        B1Ref slot = globals.get(name);
        if (slot != null) return slot;
        slot = new B1Ref();
        globals.put(name, slot);
        if (B1Frame.superglobal(name)) initializeSuperglobal(name, slot);
        return slot;
    }
    /** global $name at a call site: the slot by symbol id, valid until a global is rebound or removed. */
    private B1Ref[] globalSites = new B1Ref[64];
    private long globalSitesVersion = -1;
    private boolean globalSitesOff;
    B1Ref globalAt(String name, int symbol) {
        if (globalSitesVersion != globalVersion || globalSitesOff) {
            Arrays.fill(globalSites, null);
            globalSitesVersion = globalVersion;
            if (globalSitesOff) return global(name);
        }
        if (symbol < globalSites.length) {
            B1Ref slot = globalSites[symbol];
            if (slot != null) return slot;
        } else globalSites = Arrays.copyOf(globalSites, Math.max(symbol + 1, globalSites.length * 2));
        return globalSites[symbol] = global(name);
    }
    /** global $name for a non-superglobal: marks reference once on site miss, returns cached B1Ref directly on hit. */
    B1Ref globalRefAt(String name, int symbol, boolean isSuper) {
        if (globalSitesVersion == globalVersion && !globalSitesOff && symbol < globalSites.length) {
            B1Ref slot = globalSites[symbol];
            if (slot != null) {
                if (!isSuper && !slot.reference()) slot.markReference(this);
                return slot;
            }
        }
        B1Ref slot = globalAt(name, symbol);
        if (!isSuper) slot.markReference(this);
        return slot;
    }
    public B1Ref findGlobal(String name) {
        B1Ref slot = globals.get(name);
        return slot == null && B1Frame.superglobal(name) ? global(name) : slot;
    }
    boolean declaresGlobal(String name) { return globals.containsKey(name) || B1Frame.superglobal(name); }
    /** The CLI's arguments ($argv; the script first), or null when the host set none. */
    private List<String> argv;
    private String scriptPath;
    private String entryFile;
    /** php-cli's $argv and $argc (register_argc_argv), and the script $_SERVER describes. */
    public void setArgv(String script, List<String> args) {
        scriptPath = script;
        builtins.clearFilterServer(this);
        argv = new ArrayList<>();
        argv.add(script);
        argv.addAll(args);
        B1Array values = argvArray();
        try { global("argv").set(this, values); } finally { values.release(this); }
        global("argc").set(this, (long) argv.size());
        B1Ref server = globals.get("_SERVER");
        if (server != null) initializeSuperglobal("_SERVER", server);
    }
    B1Array cliServerInput() {
        B1Array input = new B1Array(5);
        String script = scriptPath != null ? scriptPath : entryFile;
        if (script != null) {
            B1Bytes s = B1Bytes.ofUtf8(script);
            for (String key : List.of("PHP_SELF", "SCRIPT_NAME", "SCRIPT_FILENAME", "PATH_TRANSLATED")) {
                input.put(this, B1Bytes.ofUtf8(key), s);
            }
        }
        input.put(this, B1Bytes.ofUtf8("DOCUMENT_ROOT"), B1Bytes.EMPTY);
        return input;
    }
    /** Cached UTF-8 encoded env pairs for the last process env map seen (identity-keyed; System.getenv() is immutable). */
    private Map<String, String> cachedEnvMap;
    private B1Bytes[] cachedEnvPairs;
    private B1Bytes[] envPairs(Map<String, String> envVars) {
        if (envVars == cachedEnvMap && cachedEnvPairs != null) return cachedEnvPairs;
        B1Bytes[] pairs = new B1Bytes[envVars.size() * 2];
        int i = 0;
        for (Map.Entry<String, String> entry : envVars.entrySet()) {
            pairs[i++] = B1Bytes.ofUtf8(entry.getKey());
            pairs[i++] = B1Bytes.ofUtf8(entry.getValue());
        }
        if (envVars == System.getenv()) {
            cachedEnvMap = envVars;
            cachedEnvPairs = pairs;
        }
        return pairs;
    }
    /** Populates CGI/HTTP superglobals and ext/filter's request input storage (IF_G(get_array)...). */
    public void installCgiRequest(Map<String, String> serverVars, byte[] body) {
        installCgiRequest(serverVars, System.getenv(), body);
    }
    public void installCgiRequest(Map<String, String> serverVars, Map<String, String> envVars, byte[] body) {
        builtins.clearFilterInput(this);
        builtins.cgiInput = true;
        String queryString = serverVars.getOrDefault("QUERY_STRING", "");
        List<String> warnings = queryString.isEmpty() ? null : new ArrayList<>();
        B1Array get = queryString.isEmpty() ? new B1Array(0)
                : (B1Array) pl.codeloom.php.core.UrlCore.parseQuery(
                        builtins.host, queryString.getBytes(StandardCharsets.UTF_8), warnings);
        String contentType = pl.codeloom.php.ir.AsciiCase.lower(serverVars.getOrDefault("CONTENT_TYPE", ""));
        byte[] postBytes = body == null ? new byte[0] : body;
        // sapi_activate reads form data only for a POST (SG(request_info).request_method)
        boolean postForm = "POST".equals(serverVars.get("REQUEST_METHOD")) && contentType.startsWith("application/x-www-form-urlencoded");
        B1Array post = postForm && postBytes.length > 0
                ? (B1Array) pl.codeloom.php.core.UrlCore.parseQuery(builtins.host, postBytes,
                        warnings == null ? new ArrayList<>() : warnings)
                : new B1Array(0);
        String cookieHeader = serverVars.getOrDefault("HTTP_COOKIE", "");
        B1Array cookies = cookieHeader.isEmpty() ? new B1Array(0)
                : parseCookies(cookieHeader.getBytes(StandardCharsets.UTF_8),
                        warnings == null ? new ArrayList<>() : warnings);
        // php_auto_globals_create_request: variables_order "EGPCS" (request_order unset) merges GET, POST, COOKIE
        B1Array request = new B1Array(get.size() + post.size() + cookies.size());
        if (get.size() > 0) mergeRequestInput(request, get);
        if (post.size() > 0) mergeRequestInput(request, post);
        if (cookies.size() > 0) mergeRequestInput(request, cookies);
        try { global("_REQUEST").set(this, request); } finally { request.release(this); }
        global("_GET").set(this, get);
        if (!queryString.isEmpty() && anyCgiFiltered(queryString, false)) builtins.filterGet = get;
        else get.release(this);
        global("_POST").set(this, post);
        if (postBytes.length > 0 && postForm) builtins.filterPost = post;
        else post.release(this);
        global("_COOKIE").set(this, cookies);
        if (!cookieHeader.isEmpty() && anyCgiFiltered(cookieHeader, true)) builtins.filterCookie = cookies;
        else cookies.release(this);
        B1Bytes[] envKv = envPairs(envVars);
        B1Array env = new B1Array(envKv.length / 2);
        for (int i = 0; i < envKv.length; i += 2) env.put(this, envKv[i], envKv[i + 1]);
        global("_ENV").set(this, env);
        builtins.filterEnv = env;
        B1Array server = new B1Array(envKv.length / 2 + serverVars.size() + 2);
        for (int i = 0; i < envKv.length; i += 2) server.put(this, envKv[i], envKv[i + 1]);
        B1Array filterServer = new B1Array(serverVars.size());
        for (Map.Entry<String, String> entry : serverVars.entrySet()) {
            B1Bytes k = B1Bytes.ofUtf8(entry.getKey());
            B1Bytes v = B1Bytes.ofUtf8(entry.getValue());
            server.put(this, k, v);
            if (!entry.getKey().equals("REQUEST_TIME") && !entry.getKey().equals("REQUEST_TIME_FLOAT")) {
                filterServer.put(this, k, v);
            }
        }
        long now = System.currentTimeMillis();
        server.put(this, B1Bytes.ofUtf8("REQUEST_TIME_FLOAT"), now / 1000.0);
        server.put(this, B1Bytes.ofUtf8("REQUEST_TIME"), now / 1000);
        try { global("_SERVER").set(this, server); } finally { server.release(this); }
        builtins.filterServer = filterServer;
    }
    /**
     * php_default_treat_data(PARSE_COOKIE): the header split at ';', each name's leading spaces skipped (an empty name
     * is no cookie), the name kept as sent and the value raw-url-decoded, then registered as php_register_variable_ex
     * registers a query's ("a[b]" nests, ' ' and '.' become '_'), except that a plain top-level cookie never replaces
     * an earlier one of its name. A new array (owned).
     */
    private B1Array parseCookies(byte[] header, List<String> warnings) {
        java.io.ByteArrayOutputStream query = new java.io.ByteArrayOutputStream(header.length * 3);
        B1Array seen = new B1Array(0);
        try {
            int at = 0;
            while (at <= header.length) {
                int end = at;
                while (end < header.length && header[end] != ';') end++;
                int name = at;
                while (name < end && (header[name] == ' ' || header[name] >= 9 && header[name] <= 13)) name++;
                int eq = name;
                while (eq < end && header[eq] != '=') eq++;
                if (name < end && eq != name) {
                    byte[] value = eq < end ? pl.codeloom.php.core.StringCore.urldecode(
                            Arrays.copyOfRange(header, eq + 1, end), false) : new byte[0];
                    byte[] token = cookieToken(Arrays.copyOfRange(header, name, eq), value);
                    // the cookie's top-level key and whether it is plain, from its registration alone
                    B1Array alone = (B1Array) pl.codeloom.php.core.UrlCore.parseQuery(builtins.host, token, new ArrayList<>());
                    try {
                        boolean keep = true;
                        if (alone.size() == 1) {
                            Object key = alone.keyAt(0);
                            keep = alone.valueAt(0) instanceof B1Array || !seen.contains(key);
                            seen.put(this, key, Boolean.TRUE);
                        }
                        if (keep) {
                            if (query.size() > 0) query.write('&');
                            query.writeBytes(token);
                        }
                    } finally { alone.release(this); }
                }
                at = end + 1;
            }
        } finally { seen.release(this); }
        return (B1Array) pl.codeloom.php.core.UrlCore.parseQuery(builtins.host, query.toByteArray(), warnings);
    }
    /** name=value with every byte percent-encoded, so parseQuery's url-decoding gives the bytes back. */
    private static byte[] cookieToken(byte[] name, byte[] value) {
        byte[] token = new byte[(name.length + value.length) * 3 + 1];
        int at = percentEncode(name, token, 0);
        token[at++] = '=';
        at = percentEncode(value, token, at);
        return Arrays.copyOf(token, at);
    }
    private static int percentEncode(byte[] bytes, byte[] into, int at) {
        for (byte b : bytes) {
            into[at++] = '%';
            into[at++] = (byte) Character.forDigit((b >> 4) & 0xF, 16);
            into[at++] = (byte) Character.forDigit(b & 0xF, 16);
        }
        return at;
    }
    /** php_autoglobal_merge: src's entries into dest; where both hold an array, merged into dest's separated copy. */
    private void mergeRequestInput(B1Array dest, B1Array src) {
        for (int i = 0; i < src.size(); i++) {
            Object key = src.keyAt(i);
            Object value = src.valueAt(i);
            if (value instanceof B1Array nested && dest.get(key) instanceof B1Array existing) {
                B1Array merged = existing.mutableCopy();
                try {
                    mergeRequestInput(merged, nested);
                    dest.put(this, key, merged);
                } finally { merged.release(this); }
            } else {
                dest.put(this, key, value);
            }
        }
    }
    private static boolean anyCgiFiltered(String input, boolean cookie) {
        for (String token : input.split(cookie ? ";" : "&")) {
            int start = 0;
            while (cookie && start < token.length() && " \t\n\u000b\f\r".indexOf(token.charAt(start)) >= 0) {
                start++;
            }
            if (start < token.length() && !(cookie && token.charAt(start) == '=')) {
                return true;
            }
        }
        return false;
    }
    private B1Array argvArray() {
        B1Array values = new B1Array(0);
        for (String arg : argv) values.append(this, B1Bytes.ofUtf8(arg));
        return values;
    }
    void initializeSuperglobals() {
        for (String name : List.of("_GET", "_POST", "_COOKIE", "_FILES", "_SERVER"))
            if (!globals.containsKey(name)) global(name);
    }
    /** A superglobal first used in the request: $_SERVER describes the CLI request, the others start empty. */
    private void initializeSuperglobal(String name, B1Ref slot) {
        // $_SESSION is an auto global without a value until session_start() binds it (php_session_track_init)
        if (name.equals("_SESSION")) return;
        B1Array value = new B1Array(0);
        try {
            if (name.equals("_SERVER") || name.equals("_ENV"))
                for (Map.Entry<String,String> entry : System.getenv().entrySet())
                    value.put(this, B1Bytes.ofUtf8(entry.getKey()), B1Bytes.ofUtf8(entry.getValue()));
            if (name.equals("_SERVER")) {
                long now = System.currentTimeMillis();
                if (scriptPath != null) {
                    for (String key : List.of("PHP_SELF", "SCRIPT_NAME", "SCRIPT_FILENAME", "PATH_TRANSLATED"))
                        value.put(this, B1Bytes.ofUtf8(key), B1Bytes.ofUtf8(scriptPath));
                }
                value.put(this, B1Bytes.ofUtf8("DOCUMENT_ROOT"), B1Bytes.ofUtf8(""));
                value.put(this, B1Bytes.ofUtf8("REQUEST_TIME_FLOAT"), now / 1000.0);
                value.put(this, B1Bytes.ofUtf8("REQUEST_TIME"), now / 1000);
                if (argv != null) {
                    B1Array args = argvArray();
                    try { value.put(this, B1Bytes.ofUtf8("argv"), args); } finally { args.release(this); }
                    value.put(this, B1Bytes.ofUtf8("argc"), (long) argv.size());
                }
            }
            if (!slot.defined()) {
                // A fresh superglobal takes the array's initial ownership: no artificial GC candidate is created.
                slot.adopt(value);
                value = null;
            } else slot.set(this, value);
        } finally { if (value != null) value.release(this); }
    }

    // ================================================================ W3-4b request lifecycle

    /** $GLOBALS read as a whole: PHP 8.1's read-only copy of the global symbol table. Owned. */
    public B1Array globalsArray() {
        B1Array copy = new B1Array(0);
        for (Map.Entry<String,B1Ref> e : globals.entrySet()) {
            B1Ref slot = e.getValue();
            if (slot != null && slot.defined()) copy.put(this, B1Bytes.ofUtf8(e.getKey()), slot.get());
        }
        return copy;
    }
    private String globalName(Object key) { return key instanceof B1Bytes text ? text.toString() : string(key); }
    /** $GLOBALS[key] (FETCH_R global): the borrowed value, or null with the undefined-global warning. */
    public Object globalRead(Object key) {
        String name = globalName(key);
        B1Ref slot = findGlobal(name);
        if (slot == null || !slot.defined()) { diagnostic("Warning", "Undefined global variable $" + name); return null; }
        return slot.get();
    }
    /** $GLOBALS[key] under isset/??/empty (FETCH_IS global). Borrowed. */
    public Object globalQuiet(Object key) {
        B1Ref slot = findGlobal(globalName(key));
        return slot == null ? null : slot.get();
    }
    /** $GLOBALS[key] as a place (FETCH_W global): the global's slot, created when missing. */
    public B1Ref localPlace(Object key) { return frame().symbol(this, globalName(key)); }
    public Object localQuiet(Object key) { return localPlace(key).get(); }
    public Object localRead(Object key) { return localPlaceRW(key).get(); }
    public B1Ref localPlaceRW(Object key) {
        String name = globalName(key);
        B1Ref slot = frame().symbol(this, name);
        if (!slot.defined()) diagnostic("Warning", "Undefined variable $" + name);
        return slot;
    }
    public void unsetLocal(Object key) { frame().unsetSymbol(this, globalName(key)); }
    public Object bindLocalRef(Object key, Object source, boolean emitNotice) {
        if (source instanceof B1Ref ref) {
            frame().bindSymbol(this, globalName(key), ref);
            return ref.get();
        }
        if (emitNotice) assignRefNotice();
        return localPlace(key).setValue(this, source);
    }
    public B1Ref globalPlace(Object key) { return global(globalName(key)); }
    /** $GLOBALS[key] read and written (FETCH_RW global): an undefined global warns, then is created. */
    public B1Ref globalPlaceRW(Object key) {
        String name = globalName(key);
        B1Ref slot = findGlobal(name);
        if (slot == null || !slot.defined()) diagnostic("Warning", "Undefined global variable $" + name);
        return global(name);
    }
    /** unset($GLOBALS[key]). */
    public void unsetGlobal(Object key) {
        B1Ref old = removeGlobal(globalName(key));
        if (old != null) old.unbind(this);
    }
    /** FETCH_LIST_R: an array's element (a missing key warns), an ArrayAccess offsetGet, else null (a scalar warns). Borrowed. */
    public Object listDim(Object base, Object key) {
        if (base instanceof B1Array) return dim(base, key, false);
        if (base instanceof B1Object || base instanceof B1Closure) return offsetGet(arrayAccess(base), key);
        // PHP 8.5: a scalar warns (null stays silent)
        if (base != null) diagnostic("Warning", "Cannot use " + typeName(base) + " as array");
        return null;
    }

    /** E_FATAL_ERRORS: the levels the @ operator leaves on. */
    private static final int FATAL_ERRORS = ErrorLevels.E_ERROR | ErrorLevels.E_CORE_ERROR | ErrorLevels.E_COMPILE_ERROR
            | ErrorLevels.E_USER_ERROR | ErrorLevels.E_RECOVERABLE_ERROR | ErrorLevels.E_PARSE;
    /** The active @ operators, innermost last: the frame each began in and the error_reporting it saved. */
    private B1Frame[] silenceFrames = new B1Frame[4];
    private int[] silenceSaved = new int[4];
    private int silenceDepth;
    /** ZEND_BEGIN_SILENCE: returns the saved error_reporting; only the fatal levels stay reported. */
    public int beginSilence() {
        int saved = (int) builtins.errorReporting;
        if (silenceDepth == silenceFrames.length) {
            silenceFrames = Arrays.copyOf(silenceFrames, silenceDepth * 2);
            silenceSaved = Arrays.copyOf(silenceSaved, silenceDepth * 2);
        }
        silenceFrames[silenceDepth] = frame();
        silenceSaved[silenceDepth++] = saved;
        if ((saved & ~FATAL_ERRORS) != 0) builtins.errorReporting = saved & FATAL_ERRORS;
        return saved;
    }
    /** ZEND_END_SILENCE: restores the saved level unless the silenced expression changed error_reporting itself. */
    public void endSilence(int saved) {
        if (silenceDepth > 0) silenceFrames[--silenceDepth] = null;
        restoreSilenced(saved);
    }
    private void restoreSilenced(int saved) {
        if ((builtins.errorReporting & ~FATAL_ERRORS) == 0 && (saved & ~FATAL_ERRORS) != 0) builtins.errorReporting = saved;
    }
    /** A catch block took an exception: the @ operators it unwound (ZEND_LIVE_SILENCE live ranges) end. */
    public void caught() { if (silenceDepth != 0) unwindSilence(frame()); }
    private void unwindSilence(B1Frame catching) {
        while (silenceDepth > 0 && !properAncestor(silenceFrames[silenceDepth - 1], catching)) {
            silenceFrames[--silenceDepth] = null;
            restoreSilenced(silenceSaved[silenceDepth]);
        }
    }
    private static boolean properAncestor(B1Frame candidate, B1Frame of) {
        for (B1Frame f = of == null ? null : of.caller; f != null; f = f.caller) if (f == candidate) return true;
        return false;
    }
    /** A PHP stack's active @ operators and its error_reporting (zend_fiber_vm_state): each fiber has its own. */
    record SilenceState(B1Frame[] frames, int[] saved, int depth, long errorReporting) {}
    /** Installs a stack's @ operators and error_reporting (null: a fiber starting, with none and the INI level) and
     * returns the running stack's. */
    SilenceState swapSilence(SilenceState next) {
        SilenceState running = new SilenceState(silenceFrames, silenceSaved, silenceDepth, builtins.errorReporting);
        if (next == null) {
            silenceFrames = new B1Frame[4];
            silenceSaved = new int[4];
            silenceDepth = 0;
            builtins.errorReporting = builtins.iniErrorReporting;
        } else {
            silenceFrames = next.frames();
            silenceSaved = next.saved();
            silenceDepth = next.depth();
            builtins.errorReporting = next.errorReporting();
        }
        return running;
    }
    /** The script exited or the request ended: every @ still active restores its level. */
    private void resetSilence() { unwindSilence(null); }

    /** set_error_handler's stack (EG(user_error_handlers)): the replaced handler and its levels. */
    private record ErrorHandler(Object callback, long levels) {}
    private final ArrayDeque<ErrorHandler> errorHandlers = new ArrayDeque<>();
    /** The user error handler (an owned callable), or null. */
    Object errorHandler;
    long errorHandlerLevels = ErrorLevels.E_ALL;
    /** Bumped by set/restore_error_handler: a handler that installs another one while it runs keeps it. */
    private int errorHandlerEpoch;
    /**
     * Whether a diagnostic can run PHP code: a user error handler is installed, or an output buffer has a handler
     * and a chunk size (a printed diagnostic that fills the chunk calls it). A leaf call then takes the frame path:
     * a pure leaf borrows its locals, which that code could release. Kept up to date by every change to either
     * ({@link #updateDiagnosticsRunCode}), so the leaf entry tests one field.
     */
    boolean diagnosticsRunCode;
    boolean diagnosticsRunCode() { return diagnosticsRunCode; }
    /** Recomputes {@link #diagnosticsRunCode} after the error handler or the output buffer stack changed. */
    void updateDiagnosticsRunCode() {
        boolean chunked = false;
        for (B1BuiltinState.OutputBuffer buffer : builtins.buffers) chunked |= buffer.callback != null && buffer.chunkSize > 0;
        diagnosticsRunCode = errorHandler != null || chunked;
    }
    /** set_error_handler(): installs callback (null: none) and returns the previous handler (owned). */
    Object setErrorHandler(Object callback, long levels) {
        Object previous = B1Object.retain(errorHandler);
        errorHandlers.push(new ErrorHandler(errorHandler, errorHandlerLevels));
        errorHandler = B1Object.retain(callback);
        errorHandlerLevels = levels;
        errorHandlerEpoch++;
        updateDiagnosticsRunCode();
        return previous;
    }
    /** restore_error_handler(): the previous handler comes back; the replaced one is released. */
    void restoreErrorHandler() {
        Object old = errorHandler;
        ErrorHandler previous = errorHandlers.poll();
        errorHandler = previous == null ? null : previous.callback();
        errorHandlerLevels = previous == null ? ErrorLevels.E_ALL : previous.levels();
        errorHandlerEpoch++;
        updateDiagnosticsRunCode();
        B1Object.release(this, old);
    }
    /** Releases every installed error handler (shutdown_executor, a snapshot restore). */
    private Throwable dropErrorHandlers(Throwable pending) {
        // zend_shutdown_executor_values' order: the error handler, the exception handler, then each one's stack
        List<Object> held = new ArrayList<>();
        if (errorHandler != null) held.add(errorHandler);
        if (exceptionHandler != null) held.add(exceptionHandler);
        for (ErrorHandler h : errorHandlers) if (h.callback() != null) held.add(h.callback());
        for (int i = exceptionHandlers.size() - 1; i >= 0; i--) if (exceptionHandlers.get(i) != null) held.add(exceptionHandlers.get(i));
        exceptionHandler = null;
        exceptionHandlers.clear();
        errorHandler = null;
        errorHandlerLevels = ErrorLevels.E_ALL;
        errorHandlers.clear();
        errorHandlerEpoch++;
        updateDiagnosticsRunCode();
        for (Object callback : held) pending = B1Thrown.released(this, callback, pending);
        return pending;
    }
    /** Releases the exception handler and its stack (a snapshot restore after the request ended: normally none). */
    Throwable dropExceptionHandlers(Throwable pending) {
        List<Object> held = new ArrayList<>();
        if (exceptionHandler != null) held.add(exceptionHandler);
        for (int i = exceptionHandlers.size() - 1; i >= 0; i--) if (exceptionHandlers.get(i) != null) held.add(exceptionHandlers.get(i));
        exceptionHandler = null;
        exceptionHandlers.clear();
        for (Object callback : held) pending = B1Thrown.released(this, callback, pending);
        return pending;
    }
    void forEachErrorHandler(java.util.function.BiConsumer<Object, Long> visitor) {
        for (ErrorHandler h : errorHandlers) visitor.accept(h.callback(), h.levels());
    }
    void forEachExceptionHandler(java.util.function.Consumer<Object> visitor) {
        for (Object h : exceptionHandlers) visitor.accept(h);
    }
    void pushExceptionHandler(Object handler) {
        Object previous = B1Object.retain(exceptionHandler);
        exceptionHandlers.add(exceptionHandler);
        exceptionHandler = handler;
    }
    void pushErrorHandler(Object callback, long levels) {
        errorHandlers.push(new ErrorHandler(errorHandler, errorHandlerLevels));
        errorHandler = callback;
        errorHandlerLevels = levels;
        errorHandlerEpoch++;
        updateDiagnosticsRunCode();
    }
    Throwable dropErrorHandlersOnly(Throwable pending) {
        List<Object> held = new ArrayList<>();
        if (errorHandler != null) held.add(errorHandler);
        for (ErrorHandler h : errorHandlers) if (h.callback() != null) held.add(h.callback());
        errorHandler = null;
        errorHandlerLevels = ErrorLevels.E_ALL;
        errorHandlers.clear();
        errorHandlerEpoch++;
        updateDiagnosticsRunCode();
        for (Object callback : held) pending = B1Thrown.released(this, callback, pending);
        return pending;
    }
    boolean isBuiltinClass(String lower) { return classes.containsKey(lower) && !runtimeClasses.contains(lower); }
    /** zend_error_impl's user-space branch: true when the handler took the error (it returned anything but false). */
    private boolean userErrorHandler(int type, String message, String file, int line) {
        Object handler = errorHandler;
        long levels = errorHandlerLevels;
        int epoch = ++errorHandlerEpoch;
        // the handler runs with no handler installed: an error it raises is displayed as PHP's own
        errorHandler = null;
        updateDiagnosticsRunCode();
        Object result = null;
        try {
            B1Bytes text = B1Bytes.ofUtf8(message), where = B1Bytes.ofUtf8(file);
            result = callKept(handler, new Object[] {(long) type, text, where, (long) line});
            return !Boolean.FALSE.equals(result);
        } finally {
            if (errorHandlerEpoch == epoch) { errorHandler = handler; errorHandlerLevels = levels; }
            else B1Object.release(this, handler);
            updateDiagnosticsRunCode();
            B1Object.release(this, result);
        }
    }
    /**
     * zend_call_function of a callable kept as it was given (EG(user_error_handler), EG(user_exception_handler)):
     * resolved where it runs, so a relative one ('self::h') resolves in that scope, with its deprecation, or is an
     * "Invalid callback" Error. Arguments are borrowed; the result is owned.
     */
    private Object callKept(Object handler, Object[] args) {
        ResolvedCallable relative = resolveRelativeCallable(null, handler, 0, false);
        return relative != null ? callInternal(relative.target(), relative.self(), args) : callInternal(handler, args);
    }
    /** The levels a user handler may take (zend_error_impl sends the others straight to php_error_cb). */
    private static final int HANDLEABLE = ErrorLevels.E_WARNING | ErrorLevels.E_NOTICE | ErrorLevels.E_USER_ERROR
            | ErrorLevels.E_USER_WARNING | ErrorLevels.E_USER_NOTICE | ErrorLevels.E_RECOVERABLE_ERROR
            | ErrorLevels.E_DEPRECATED | ErrorLevels.E_USER_DEPRECATED;
    /** The php_error_cb label of an E_* level. */
    static String errorLabel(int type) {
        return switch (type) {
            case ErrorLevels.E_WARNING, ErrorLevels.E_USER_WARNING, ErrorLevels.E_CORE_WARNING, ErrorLevels.E_COMPILE_WARNING -> "Warning";
            case ErrorLevels.E_NOTICE, ErrorLevels.E_USER_NOTICE -> "Notice";
            case ErrorLevels.E_DEPRECATED, ErrorLevels.E_USER_DEPRECATED -> "Deprecated";
            case ErrorLevels.E_RECOVERABLE_ERROR -> "Recoverable fatal error";
            default -> "Fatal error";
        };
    }
    /** trigger_error(): a user-level error, through the user handler; an unhandled E_USER_ERROR ends the script. */
    void userError(int type, String message, String function, Object[] args) {
        if (type == ErrorLevels.E_USER_ERROR)
            diagnostic(ErrorLevels.E_DEPRECATED, "Deprecated", "Passing E_USER_ERROR to trigger_error() is deprecated since 8.4, throw an exception or call exit with a string message instead");
        // a fatal error shows its backtrace (fatal_error_backtraces), from the internal function's own frame
        String trace = type == ErrorLevels.E_USER_ERROR ? internalTrace(function, args) : null;
        if (!diagnostic(type, errorLabel(type), message, trace) && type == ErrorLevels.E_USER_ERROR) {
            // php_error_cb: a fatal error bails out; no destructor runs after it (zend_objects_store_mark_destructed)
            abortDestructors = true;
            uncaughtFatal = true;
            exitStatus = 255;
            throw new B1Exit(255);
        }
    }

    /** The backtrace an internal function called from the current frame sees, as getTraceAsString() formats it. */
    private String internalTrace(String function, Object[] args) {
        B1Frame at = frame();
        B1Array trace = new B1Array(4);
        B1Array row = new B1Array(4);
        row.put(this, "file", at == null ? "Unknown" : at.file());
        row.put(this, "line", at == null ? 0L : (long) at.line);
        row.put(this, "function", function);
        B1Array passed = new B1Array(args.length);
        for (Object arg : args) passed.append(this, arg);
        row.put(this, "args", passed);
        B1Object.release(this, passed);
        trace.append(this, row);
        B1Object.release(this, row);
        B1Array frames = B1Exception.trace(this, at);
        for (int i = 0; i < frames.size(); i++) trace.append(this, frames.valueAt(i));
        B1Object.release(this, frames);
        try { return B1Exception.traceString(this, trace); }
        finally { B1Object.release(this, trace); }
    }

    /** register_shutdown_function's entries: the callable and its arguments, all owned. */
    private final List<Object[]> shutdownFunctions = new ArrayList<>();
    /** callback: the function to call, held (a relative one resolved, {@link B1BoundCallable}); args borrowed. */
    void registerShutdownFunction(Object callback, Object[] args) {
        Object[] entry = new Object[args.length + 1];
        entry[0] = B1Object.retain(callback);
        for (int i = 0; i < args.length; i++) entry[i + 1] = B1Object.retain(args[i]);
        shutdownFunctions.add(entry);
    }
    /** php_call_shutdown_functions: each runs in order (one registered meanwhile runs too); exit() in one ends them. */
    private void callShutdownFunctions() {
        for (int i = 0; i < shutdownFunctions.size(); i++) {
            Object[] entry = shutdownFunctions.get(i);
            try {
                B1Object.release(this, callInternal(entry[0], Arrays.copyOfRange(entry, 1, entry.length)));
            } catch (B1Thrown thrown) {
                handleUncaught(thrown);
                break;
            } catch (B1Exit exit) {
                exited(exit);
                break;
            }
        }
        Throwable pending = null;
        for (Object[] entry : shutdownFunctions) for (Object value : entry) pending = B1Thrown.released(this, value, pending);
        shutdownFunctions.clear();
        B1Thrown.propagate(pending);
    }

    /** exit()'s status (EG(exit_status)); 255 after a fatal error. */
    private int exitStatus;
    public int exitStatus() { return exitStatus; }
    private void exited(B1Exit exit) {
        exitStatus = exit.status;
        resetSilence();
    }
    /** exit()/die(): a string is printed, an int is the status; then the script unwinds (B1Exit). */
    void exit(Object status) {
        if (status == null) exitStatus = 0;
        if (status instanceof Long code) exitStatus = (int) (long) code;
        else if (status != null) echo(status);
        throw new B1Exit(exitStatus);
    }

    /** The function a nested or conditional declaration declares when it runs (ZEND_DECLARE_FUNCTION). */
    public void declareFunction(B1Callable from, int id, String lower) {
        B1Callable fn = from.siblings[id];
        B1Callable old = functions.get(lower);
        if (old != null) throw redeclared("function " + fn.display + "()",
                old.declaredFile == null ? null : new pl.codeloom.php.ir.IrSourceSpan(old.declaredFile, old.declaredLine),
                new pl.codeloom.php.ir.IrSourceSpan(fn.declaredFile, fn.declaredLine));
        functions.put(lower, fn);
        functionsVersion++;
        runtimeFunctions.add(lower);
    }
    /** A namespaced constant read unqualified: the namespaced one, else the global fallback. */
    public Object constant(String name, String fallback) {
        String folded = pl.codeloom.php.ir.PhpIrLowerer.foldNamespace(name);
        if (constants.containsKey(folded)) {
            if (deprecatedConstants != null) deprecatedConstant(folded);
            return constants.get(folded);
        }
        if (pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(folded))
            throw unsupported("the engine constant " + folded);
        if (fallback == null) throw error("Error", "Undefined constant \"" + name + "\"");
        if (!constants.containsKey(fallback) && engineConstant(fallback) == null
                && !pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(fallback))
            throw error("Error", "Undefined constant \"" + name + "\"");
        return constant(fallback);
    }

    /** Declares the class's own static properties (an inherited one is its declaring class's slot, shared); a
     * constant-expression default waits in pending for {@link #updateStatics}. */
    void initializeStatics(Map<String,B1Ref> slots,Map<String,List<String>> pending,String owner,ClassDef cls) {
        Property[] statics = cls.link().ownStaticProps;
        if (statics == null) return;
        String[] names = cls.link().ownStaticNames;
        String[] keys = cls.link().ownStaticKeys;
        boolean sameOwner = owner.equals(cls.lower());
        for (int i = 0; i < statics.length; i++) {
            Property p = statics[i];
            if (!sameOwner && p.owner() != null && !p.owner().equals(owner)) continue;
            String name = names[i];
            String key = sameOwner ? keys[i] : owner + "::$" + name;
            B1Ref slot = slots.computeIfAbsent(key, k -> new B1Ref());
            if (p.initialized() && p.initial() instanceof B1Linkage.Deferred) {
                slot.declareType(cls.name(), name, p);
                pending.computeIfAbsent(owner, k -> new ArrayList<>()).add(name);
            } else slot.declare(this, cls.name(), name, p);
        }
    }
    /** zend_update_class_constants' static members: the pending defaults of the class and its parents, the root
     * first. A default whose evaluation throws stays pending (PHP retries it on the next access). */
    void updateStatics(ClassDef cls) {
        if (pendingStatics.isEmpty() || staticsReady.contains(cls)) return;
        updateChain(cls);
        staticsReady.add(cls);
    }
    /** Classes whose chain has no pending static default left (a class declared later is no ancestor of theirs),
     * until the request's statics are replaced. */
    private final Set<ClassDef> staticsReady = Collections.newSetFromMap(new IdentityHashMap<>());
    /** updateStatics for a class and its parents, the root first. */
    private void updateChain(ClassDef c) {
        ClassDef parent = c.parent();
        if (parent != null) updateChain(parent);
        List<String> names = pendingStatics.get(c.lower());
        if (names == null) return;
        for (String name : names) {
            B1Ref slot = staticProperties.get(c.lower() + "::$" + name);
            if (slot != null && !slot.defined())
                slot.setProperty(this, classRuntime.propertyDefault(c.properties().get(name).initial()));
        }
        pendingStatics.remove(c.lower());
    }
    /** Static property slots by their declaration (one with its declaring class set names one owner::$name slot):
     * the slot staticProperties holds for it, dropped when a slot is rebound (=&) or the table is replaced. */
    private final IdentityHashMap<Property, B1Ref> staticSlots = new IdentityHashMap<>();
    private B1Ref staticSlot(Property declaration, String declaring, String name) {
        if (declaration.owner() == null) return staticProperties.get(declaring + "::$" + name);
        B1Ref slot = staticSlots.get(declaration);
        if (slot == null) {
            slot = staticProperties.get(declaring + "::$" + name);
            if (slot != null) staticSlots.put(declaration, slot);
        }
        return slot;
    }
    /** Class::$name (owner a class name, or self, parent, static): the declaring class's slot. */
    public B1Ref staticProperty(String owner,String name) {
        return staticPropertyOf(classRuntime.reference(owner, true), name);
    }
    /** Dynamic static property ($cls::$$name, $cls::$prop, Foo::$$name). */
    public B1Ref staticPropertyDyn(Object clsVal, Object nameVal) {
        ClassDef cls = clsVal instanceof String s ? classRuntime.reference(s, true) : dynamicClass(clsVal);
        String name = nameVal instanceof String s ? s : propertyName(nameVal);
        return staticPropertyOf(cls, name);
    }
    /**
     * Class::$name fetched for writing (FETCH_STATIC_PROP_W/RW/UNSET: a compound or ++ operation, a dimension
     * write or unset, a reference, a by-reference argument): a set visibility the scope lacks is
     * "Cannot indirectly modify", unless the property holds an object (only the object is written).
     */
    public B1Ref staticPropertyW(String owner, String name) {
        ClassDef cls = classRuntime.reference(owner, true);
        return checkStaticSet(cls, name, staticPropertyOf(cls, name), false);
    }
    public B1Ref staticPropertyDynW(Object clsVal, Object nameVal) {
        ClassDef cls = clsVal instanceof String s ? classRuntime.reference(s, true) : dynamicClass(clsVal);
        String name = nameVal instanceof String s ? s : propertyName(nameVal);
        return checkStaticSet(cls, name, staticPropertyOf(cls, name), false);
    }
    /** Class::$name = value (ZEND_ASSIGN_STATIC_PROP): a set visibility the scope lacks is "Cannot modify". */
    public B1Ref staticPropertyAssign(String owner, String name) {
        ClassDef cls = classRuntime.reference(owner, true);
        return checkStaticSet(cls, name, staticPropertyOf(cls, name), true);
    }
    public B1Ref staticPropertyDynAssign(Object clsVal, Object nameVal) {
        ClassDef cls = clsVal instanceof String s ? classRuntime.reference(s, true) : dynamicClass(clsVal);
        String name = nameVal instanceof String s ? s : propertyName(nameVal);
        return checkStaticSet(cls, name, staticPropertyOf(cls, name), true);
    }
    /**
     * zend_asymmetric_visibility_property_modification_error of a static property (cls::$name, its slot accessible):
     * the declaring class's name and the property's name as php-src keeps it, mangled (so empty) unless public.
     */
    private B1Ref checkStaticSet(ClassDef cls, String name, B1Ref slot, boolean direct) {
        return checkStaticSet(cls, cls.properties().get(name), name, slot, direct);
    }
    /** declaration: cls's static property name, its slot resolved. */
    private B1Ref checkStaticSet(ClassDef cls, Property declaration, String name, B1Ref slot, boolean direct) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = declaration.access();
        if (access == null || access.setVisibility() <= 1) return slot;
        String declaring = declaration.owner() == null ? cls.lower() : declaration.owner();
        if (classRuntime.visibleFrom(access.setVisibility(), declaring, scope())) return slot;
        if (!direct && slot.defined() && (slot.get() instanceof B1Object || slot.get() instanceof B1Closure)) return slot;
        ClassDef owner = cls;
        while (owner.parent() != null && !owner.lower().equals(declaring)) owner = owner.parent();
        throw error("Error", "Cannot " + (direct ? "modify " : "indirectly modify ")
                + (access.setVisibility() == 4 ? "private" : "protected") + "(set) property " + owner.name() + "::$"
                + (declaration.visibility() == 1 ? name : "") + " from " + scopeName());
    }
    @HotPath
    private B1Ref staticPropertyOf(ClassDef cls, String name) {
        return staticPropertyOf(cls, cls.properties().get(name), name);
    }
    /** declaration: cls's property name, null for none. */
    @HotPath
    private B1Ref staticPropertyOf(ClassDef cls, Property declaration, String name) {
        if (declaration == null || !declaration.isStatic()) throw undeclaredStatic(cls, name);
        String declaring = declaration.owner() == null ? cls.lower() : declaration.owner();
        if (declaration.visibility() != 1 && !(declaring.equals(scope())
                || declaration.visibility() == 2 && classRuntime.visibleFrom(2, declaring, scope())))
            throw inaccessibleStatic(cls, declaration, name);
        B1Ref slot = staticSlot(declaration, declaring, name);
        if (slot == null) throw undeclaredStatic(cls, name);
        updateStatics(cls);
        return slot;
    }
    /**
     * Static property accesses' slots by their compact id (B1Symbols.ofStaticProperty): Class::$name, its key's scope
     * the site's when that is fixed (a method of one class naming that class, self or parent). A site keeps the slot an access resolved
     * when each later read, write or assignment at it resolves that slot without a check failing: the class is no
     * trait, the property is public or the site's scope is fixed (the visibility check it passed once always
     * passes), and its set visibility admits writes from the site (no asymmetric visibility, public(set), or a fixed
     * scope it admits). Its static defaults were evaluated by that access (updateStatics: once ready, a class stays
     * ready for the request). The slots are {@link #staticProperties}'s: the table is cleared when one is rebound
     * (=&) or the statics are replaced, and no slot is kept from the request's end until the next one starts.
     */
    private B1Ref[] staticPropSites = new B1Ref[64];
    private int staticPropSitesUsed;
    private static final int STATIC_READ = 0, STATIC_WRITE = 1, STATIC_ASSIGN = 2;
    private void clearStaticPropSites() {
        if (staticPropSitesUsed > 0) { Arrays.fill(staticPropSites, 0, staticPropSitesUsed, null); staticPropSitesUsed = 0; }
    }
    /** {@link #staticProperty} at a site the table resolves (FETCH_STATIC_PROP_R): an array load once kept. */
    @HotPath
    public static B1Ref staticPropertyAt(B1RequestContext ctx, int symbol) {
        B1Ref[] sites = ctx.staticPropSites;
        if (symbol < sites.length) {
            B1Ref slot = sites[symbol];
            if (slot != null) return slot;
        }
        return ctx.linkStaticProperty(symbol, STATIC_READ);
    }
    /** {@link #staticPropertyW} at a site the table resolves (FETCH_STATIC_PROP_W/RW): an array load once kept. */
    @HotPath
    public static B1Ref staticPropertyWAt(B1RequestContext ctx, int symbol) {
        B1Ref[] sites = ctx.staticPropSites;
        if (symbol < sites.length) {
            B1Ref slot = sites[symbol];
            if (slot != null) return slot;
        }
        return ctx.linkStaticProperty(symbol, STATIC_WRITE);
    }
    /** {@link #staticPropertyAssign} at a site the table resolves (ASSIGN_STATIC_PROP): an array load once kept. */
    @HotPath
    public static B1Ref staticPropertyAssignAt(B1RequestContext ctx, int symbol) {
        B1Ref[] sites = ctx.staticPropSites;
        if (symbol < sites.length) {
            B1Ref slot = sites[symbol];
            if (slot != null) return slot;
        }
        return ctx.linkStaticProperty(symbol, STATIC_ASSIGN);
    }
    /** The access as {@link #staticProperty}, {@link #staticPropertyW} or {@link #staticPropertyAssign} (mode) does
     * it, errors included, the class and the declaration looked up once; the slot is kept as the table says. */
    private B1Ref linkStaticProperty(int symbol, int mode) {
        pl.codeloom.php.b1.B1Symbols.StaticPropertyKey key = symbols().staticProperty(symbol);
        ClassDef cls = classRuntime.reference(key.cls(), true);
        String name = key.name();
        Property declaration = cls.properties().get(name);
        B1Ref slot = staticPropertyOf(cls, declaration, name);
        if (mode != STATIC_READ) checkStaticSet(cls, declaration, name, slot, mode == STATIC_ASSIGN);
        if (!valueSitesOff && keepsStaticSlot(cls, declaration, key.scope() != null)) {
            if (symbol >= staticPropSites.length) staticPropSites = Arrays.copyOf(staticPropSites, Math.max(symbol + 1, staticPropSites.length * 2));
            staticPropSites[symbol] = slot;
            if (symbol >= staticPropSitesUsed) staticPropSitesUsed = symbol + 1;
        }
        return slot;
    }
    /** Whether a site that resolved the static property's slot (declaration, of cls) resolves it the same way at
     * every later read, write and assignment (see {@link #staticPropSites}); fixed: the site's scope is fixed. */
    private boolean keepsStaticSlot(ClassDef cls, Property declaration, boolean fixed) {
        if (cls.isTrait() || declaration.visibility() != 1 && !fixed) return false;
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = declaration.access();
        if (access == null || access.setVisibility() <= 1) return true;
        return fixed && classRuntime.visibleFrom(access.setVisibility(),
                declaration.owner() == null ? cls.lower() : declaration.owner(), scope());
    }
    private B1Thrown undeclaredStatic(ClassDef cls, String name) {
        return error("Error","Access to undeclared static property " + cls.name() + "::$" + name);
    }
    private B1Thrown inaccessibleStatic(ClassDef cls, Property declaration, String name) {
        return error("Error","Cannot access " + (declaration.visibility() == 2 ? "protected" : "private")
                + " property " + cls.name() + "::$" + name);
    }
    B1Ref reflectedStatic(ClassDef owner, String name) {
        updateStatics(owner);
        return staticProperties.get(owner.lower() + "::$" + name);
    }
    /** Quiet read of Class::$name (for ?? and ??=): returns null if undeclared, inaccessible, or uninitialized. */
    public Object quietStaticProperty(String owner, String name) {
        return quietStaticPropertyOf(classRuntime.reference(owner, true), name);
    }
    public Object quietStaticPropertyDyn(Object clsVal, Object nameVal) {
        ClassDef cls = clsVal instanceof String s ? classRuntime.reference(s, true) : dynamicClass(clsVal);
        String name = nameVal instanceof String s ? s : propertyName(nameVal);
        return quietStaticPropertyOf(cls, name);
    }
    private Object quietStaticPropertyOf(ClassDef cls, String name) {
        Property declaration = cls.properties().get(name);
        if (declaration == null || !declaration.isStatic()) return null;
        String declaring = declaration.owner() == null ? cls.lower() : declaration.owner();
        if (declaration.visibility() != 1 && !(declaring.equals(scope())
                || declaration.visibility() == 2 && classRuntime.visibleFrom(2, declaring, scope()))) return null;
        B1Ref slot = staticSlot(declaration, declaring, name);
        if (slot == null) return null;
        updateStatics(cls);
        return slot.defined() ? slot.get() : null;
    }
    /** isset(Class::$name): a declared, accessible static property holding a non-null value. */
    public boolean issetStaticProperty(String owner, String name) {
        return issetStaticPropertyOf(classRuntime.reference(owner, true), name);
    }
    public boolean issetStaticPropertyDyn(Object clsVal, Object nameVal) {
        ClassDef cls = clsVal instanceof String s ? classRuntime.reference(s, true) : dynamicClass(clsVal);
        String name = nameVal instanceof String s ? s : propertyName(nameVal);
        return issetStaticPropertyOf(cls, name);
    }
    private boolean issetStaticPropertyOf(ClassDef cls, String name) {
        Property declaration = cls.properties().get(name);
        if (declaration == null || !declaration.isStatic()) return false;
        String declaring = declaration.owner() == null ? cls.lower() : declaration.owner();
        if (declaration.visibility() != 1 && !(declaring.equals(scope())
                || declaration.visibility() == 2 && classRuntime.visibleFrom(2, declaring, scope()))) return false;
        B1Ref slot = staticSlot(declaration, declaring, name);
        if (slot == null) return false;
        updateStatics(cls);
        return slot.get() != null;
    }
    /** unset(Class::$name). */
    public void unsetStaticProperty(String owner, String name) {
        ClassDef cls = classRuntime.reference(owner, true);
        throw error("Error", "Attempt to unset static property " + cls.name() + "::$" + name);
    }
    public void unsetStaticPropertyDyn(Object clsVal, Object nameVal) {
        ClassDef cls = clsVal instanceof String s ? classRuntime.reference(s, true) : dynamicClass(clsVal);
        String name = nameVal instanceof String s ? s : propertyName(nameVal);
        throw error("Error", "Attempt to unset static property " + cls.name() + "::$" + name);
    }

    /** Emits Notice for assigning a non-variable by reference ($a = &fn()). */
    public void assignRefNotice() {
        diagnostic("Notice", "Only variables should be assigned by reference");
    }
    /** Binds an object property to an existing B1Ref (or assigns value on non-ref with optional notice). Returns borrowed value. */
    public Object bindPropertyRef(Object recv, String name, Object source, boolean emitNotice) {
        if (!(recv instanceof B1Object obj)) {
            throw error("Error", "Attempt to assign property \"" + name + "\" on " + typeName(recv));
        }
        if (source instanceof B1Ref ref) {
            obj.bindProperty(this, name, ref);
            return ref.get();
        }
        if (emitNotice) assignRefNotice();
        return obj.writeSlowValue(this, name, null, source);
    }
    public Object bindNamedPropertyRef(Object recv, Object nameVal, Object source, boolean emitNotice) {
        return bindPropertyRef(recv, propertyName(nameVal), source, emitNotice);
    }
    public Object bindStaticPropertyRef(Object clsVal, Object nameVal, Object source, boolean emitNotice) {
        ClassDef cls = clsVal instanceof String s ? classRuntime.reference(s, true) : dynamicClass(clsVal);
        String name = nameVal instanceof String s ? s : propertyName(nameVal);
        Property declaration = cls.properties().get(name);
        if (declaration == null || !declaration.isStatic())
            throw error("Error", "Access to undeclared static property " + cls.name() + "::$" + name);
        String declaring = declaration.owner() == null ? cls.lower() : declaration.owner();
        if (declaration.visibility() != 1 && !(declaring.equals(scope())
                || declaration.visibility() == 2 && classRuntime.visibleFrom(2, declaring, scope())))
            throw error("Error", "Cannot access " + (declaration.visibility() == 2 ? "protected" : "private")
                    + " property " + cls.name() + "::$" + name);
        String key = declaring + "::$" + name;
        B1Ref old = staticProperties.get(key);
        if (old == null) throw error("Error", "Access to undeclared static property " + cls.name() + "::$" + name);
        updateStatics(cls);
        checkStaticSet(cls, name, old, false); // ZEND_ASSIGN_STATIC_PROP_REF fetches the property for writing
        if (source instanceof B1Ref ref) {
            if (declaration.type() != null) {
                if (ref.defined()) {
                    Object coerced = B1Types.accept(this, ref.get(), declaration.type(), strict(), declaring);
                    if (coerced == B1Types.REJECT) {
                        throw error("TypeError", "Cannot assign " + typeName(ref.get())
                                + " to property " + cls.name() + "::$" + name
                                + " of type " + B1Types.display(this, declaration.type(), declaring));
                    }
                    if (coerced != ref.get()) ref.set(this, coerced);
                }
                ref.declareType(cls.name(), name, declaring, declaration);
            }
            ref.markReference(this);
            ref.bind();
            staticProperties.put(key, ref);
            staticSlots.clear();
            clearStaticPropSites();
            old.unbind(this);
            return ref.get();
        }
        if (emitNotice) assignRefNotice();
        return old.setPropertyValue(this, source);
    }
    public Object bindGlobalRef(Object nameVal, Object source, boolean emitNotice) {
        String key = string(nameVal);
        if (source instanceof B1Ref ref) {
            ref.markReference(this);
            ref.bind();
            B1Ref old = bindGlobal(key, ref);
            if (old != null) old.unbind(this);
            return ref.get();
        }
        if (emitNotice) assignRefNotice();
        return global(key).setValue(this, source);
    }
    public Object bindDimRef(B1Ref base, Object key, boolean append, Object source, boolean emitNotice) {
        if (source instanceof B1Ref ref) {
            ref.markReference(this);
            base.bindElement(this, key, append, ref);
            return ref.get();
        }
        if (emitNotice) assignRefNotice();
        return base.writeElementValue(this, key, append, source);
    }

    /**
     * Copy initialized data into an immutable image, rejecting objects and PHP aliases, with what the script set
     * in the builtins (error_reporting(), the timezone, ini_set(), ...; no output buffer may be open).
     */
    public B1Snapshot freezePureData() {
        Map<String,String> iniValues = ini == null ? Map.of() : Map.copyOf(ini);
        if (!exceptionHandlers.isEmpty() || exceptionHandler != null && !(exceptionHandler instanceof B1Bytes))
            throw new IllegalArgumentException("Snapshot of a request with an exception handler other than a function's name");
        B1Snapshot.Settings settings = new B1Snapshot.Settings(builtins.baseline(), iniValues,
                exceptionHandler == null ? null : exceptionHandler.toString());
        // the image holds every static property's value: the defaults still pending are evaluated now
        for (String lower : List.copyOf(pendingStatics.keySet())) {
            ClassDef cls = classes.get(lower);
            if (cls != null) updateStatics(cls);
        }
        return B1Snapshot.capture(globals,staticProperties,staticVariables,unboundStatics,constants,included,settings);
    }
    /**
     * Replace this idle request's data. Class and function definitions are linked by the request. The request that
     * ran ends first as {@link #shutdown} ends one, against its own data: its destructors and its output buffers'
     * handlers (php_output_end_all) see its globals, statics and constants, which are freed after them. Only then is
     * the snapshot's data published, and every per-request builtin setting starts from the snapshot's: nothing the
     * previous request did or set (json_last_error(), ini_set(), headers_sent(), ...) reaches the next.
     */
    public void restoreFrom(B1Snapshot snapshot) {
        if (current != null || leaf != null || fastDepth != 0 || frameDepth != 0 || valueSp != 0)
            throw new IllegalStateException("Cannot restore during PHP execution");
        Throwable pending = endRequest();
        freeObjectCount = 0;
        nextObjectId = 1;
        weakObjects = null;
        abortDestructors = false;
        exitStatus = 0;
        uncaughtFatal = false;
        requestLinks = false;
        clearDiagnostic();
        if (!runtimeFunctions.isEmpty()) {
            for (String name : runtimeFunctions) functions.remove(name);
            runtimeFunctions.clear();
        }
        functionsVersion++;
        if (!runtimeClasses.isEmpty()) {
            for (String name : runtimeClasses) classes.remove(name);
            runtimeClasses.clear();
        }
        if (functionSitesUsed > 0) { Arrays.fill(functionSites, 0, functionSitesUsed, null); functionSitesUsed = 0; }
        if (classSitesUsed > 0) { Arrays.fill(classSites, 0, classSitesUsed, null); classSitesUsed = 0; }
        if (namespacedSitesUsed > 0) { Arrays.fill(namespacedSites, 0, namespacedSitesUsed, null); namespacedSitesUsed = 0; }
        if (staticSitesUsed > 0) { Arrays.fill(staticSites, 0, staticSitesUsed, null); staticSitesUsed = 0; }
        // value sites stay off (endRequest turned them off) until the snapshot's data below has replaced what they
        // read: none keeps a value or a slot of a half-restored request
        clearValueSites();
        if (scopedMethodsDirty) { Arrays.fill(scopedMethods, null); scopedMethodsDirty = false; }
        classRuntime.forgetNames();
        if (!staticsReady.isEmpty()) staticsReady.clear();
        if (!staticSlots.isEmpty()) staticSlots.clear();
        if (parsedTypes.size() > 4096) parsedTypes.clear();
        if (magicNameCount >= MAGIC_NAME_CACHE_MAX) { magicNameKeys = null; magicNameVals = null; magicNameCount = 0; }
        globalSitesOff = false;
        LinkedHashMap<String,B1Ref> nextGlobals = new LinkedHashMap<>();
        LinkedHashMap<String,B1Ref> nextStatics = new LinkedHashMap<>();
        Map<String,List<String>> nextPending = new HashMap<>();
        if (classes.size() == builtinCount) {
            for (ClassDef cls : builtinWithStatics) initializeStatics(nextStatics, nextPending, cls.lower(), cls);
        } else {
            classes.forEach((name, cls) -> {
                if (cls.link().ownStaticProps != null) initializeStatics(nextStatics, nextPending, name, cls);
            });
        }
        snapshot.restore(this,nextGlobals,nextStatics);
        globals = nextGlobals;
        initializeSuperglobals();
        globalVersion++;
        staticProperties = nextStatics;
        pendingStatics = nextPending;
        unboundStatics = new HashMap<>(snapshot.staticVariables());
        constants = new LinkedHashMap<>(snapshot.constants());
        valueSitesOff = false;
        included.clear();
        included.addAll(snapshot.included());
        B1Snapshot.Settings settings = snapshot.settings();
        builtins.restore(settings.builtins());
        ini = settings.ini().isEmpty() ? null : new HashMap<>(settings.ini());
        iniStart = settings.ini();
        B1Thrown.propagate(dropExceptionHandlers(null));
        exceptionHandler = settings.exceptionHandler() == null ? null : B1Bytes.ofUtf8(settings.exceptionHandler());
        outputStarted = false;
        outputStartFile = null;
        outputStartLine = 0;
        B1Thrown.propagate(pending);
    }

    // ------------------------------------------------------------------ bootstrap freeze/restore

    /**
     * Captures the full post-bootstrap state into a thread-safe immutable {@link B1BootstrapSnapshot}. The context
     * must be idle (no PHP code running, no open output buffers, no open handles). The snapshot can then be shared
     * across all worker threads, and each worker calls {@link #restoreBootstrap} to get an isolated per-request clone.
     */
    public B1BootstrapSnapshot freezeBootstrap() {
        if (current != null || leaf != null || fastDepth != 0 || frameDepth != 0 || valueSp != 0)
            throw new IllegalStateException("Cannot freeze during PHP execution");
        return B1BootstrapSnapshot.capture(this);
    }

    /**
     * Replaces this idle request's data from a full bootstrap snapshot. The request that ran ends first, then the
     * snapshot's full graph (objects, closures, refs, arrays) is independently materialized, classes and functions
     * are re-installed, and all globals/statics/constants are populated with fresh copies.
     */
    public void restoreBootstrap(B1BootstrapSnapshot snapshot) {
        if (current != null || leaf != null || fastDepth != 0 || frameDepth != 0 || valueSp != 0)
            throw new IllegalStateException("Cannot restore during PHP execution");
        Throwable pending = endRequest();
        freeObjectCount = 0;
        nextObjectId = 1;
        weakObjects = null;
        abortDestructors = false;
        exitStatus = 0;
        uncaughtFatal = false;
        requestLinks = false;
        clearDiagnostic();
        if (!runtimeFunctions.isEmpty()) {
            for (String name : runtimeFunctions) functions.remove(name);
            runtimeFunctions.clear();
        }
        functionsVersion++;
        if (!runtimeClasses.isEmpty()) {
            for (String name : runtimeClasses) classes.remove(name);
            runtimeClasses.clear();
        }
        if (functionSitesUsed > 0) { Arrays.fill(functionSites, 0, functionSitesUsed, null); functionSitesUsed = 0; }
        if (classSitesUsed > 0) { Arrays.fill(classSites, 0, classSitesUsed, null); classSitesUsed = 0; }
        if (namespacedSitesUsed > 0) { Arrays.fill(namespacedSites, 0, namespacedSitesUsed, null); namespacedSitesUsed = 0; }
        if (staticSitesUsed > 0) { Arrays.fill(staticSites, 0, staticSitesUsed, null); staticSitesUsed = 0; }
        // value sites stay off (endRequest turned them off) until snapshot.restore below has run: it can run PHP
        // code (objects' and statics' pending defaults, autoloaders, destructors of the slots it rebinds)
        clearValueSites();
        if (scopedMethodsDirty) { Arrays.fill(scopedMethods, null); scopedMethodsDirty = false; }
        classRuntime.forgetNames();
        if (!staticsReady.isEmpty()) staticsReady.clear();
        if (!staticSlots.isEmpty()) staticSlots.clear();
        if (parsedTypes.size() > 4096) parsedTypes.clear();
        if (magicNameCount >= MAGIC_NAME_CACHE_MAX) { magicNameKeys = null; magicNameVals = null; magicNameCount = 0; }
        globalSitesOff = false;
        // fresh statics from builtins
        LinkedHashMap<String,B1Ref> nextStatics = new LinkedHashMap<>();
        Map<String,List<String>> nextPending = new HashMap<>();
        if (classes.size() == builtinCount) {
            for (ClassDef cls : builtinWithStatics) initializeStatics(nextStatics, nextPending, cls.lower(), cls);
        } else {
            classes.forEach((name, cls) -> {
                if (cls.link().ownStaticProps != null) initializeStatics(nextStatics, nextPending, name, cls);
            });
        }
        globals = new LinkedHashMap<>();
        staticProperties = nextStatics;
        pendingStatics = nextPending;
        constants = new LinkedHashMap<>();
        included.clear();
        globalVersion++;
        B1Thrown.propagate(dropExceptionHandlers(null));
        snapshot.restore(this);
        // the restore rebinds static properties to the bootstrap's references after evaluating pending defaults
        // (which can autoload): no slot resolved before that stays (staticSlots is filled whatever valueSitesOff says)
        if (!staticSlots.isEmpty()) staticSlots.clear();
        clearStaticPropSites();
        valueSitesOff = false;
        requestLinks = false;
        B1Thrown.propagate(pending);
    }

    /** Iterates bound static variables (callable -> map of name -> B1Ref). */
    void forEachBoundStaticVariable(java.util.function.BiConsumer<String, LinkedHashMap<String, B1Ref>> visitor) {
        staticVariables.forEach((callable, slots) -> visitor.accept(B1Snapshot.staticKey(callable), slots));
    }

    /** A snapshot of the current ini settings. */
    Map<String, String> iniSnapshot() { return ini == null ? Map.of() : Map.copyOf(ini); }

    /** The set of included files. */
    Set<String> includedFiles() { return Collections.unmodifiableSet(included); }

    /** Returns the unbound statics map. */
    Map<String, Map<String, Object>> unboundStatics() { return unboundStatics; }

    /** Returns the constants map. */
    Map<String, Object> constants() { return constants; }

    /**
     * Resolves a callable by its snapshot key (file\0line\0display). Used by {@link B1BootstrapSnapshot} to find
     * callables from the code cache that match the bootstrap's closures/functions.
     */
    boolean strict() {
        if (leaf != null) return leaf.strictTypes;
        return current != null && !current.internalCall && current.callee.strictTypes;
    }

    /** Per-stack owned results of magic handlers (php-src's TMP_VARs), released at the end of the consuming expression/statement. */
    static final class KeptStack {
        Object[] items = new Object[8];
        int size;
        void push(Object v) {
            if (size == items.length) items = Arrays.copyOf(items, size * 2);
            items[size++] = v;
        }
        void gcEdges(java.util.function.Consumer<Object> visit) {
            for (int i = 0; i < size; i++) visit.accept(items[i]);
        }
    }
    private KeptStack kept;
    private int keptSize;
    KeptStack swapKept(KeptStack next) {
        KeptStack previous = kept;
        kept = next;
        keptSize = next == null ? 0 : next.size;
        return previous;
    }
    /** Records a magic handler's owned result so the consuming expression/statement releases it via {@link #drainKept}. */
    <T> T keep(T owned) {
        if (!(owned instanceof B1Counted || owned instanceof pl.codeloom.php.core.PhpResource)) return owned;
        if (kept == null) kept = new KeptStack();
        kept.push(owned);
        keptSize = kept.size;
        return owned;
    }
    /** Current mark on the magic-temp stack; paired with {@link #drainKept} / {@link #unwindKept}. */
    public int keptMark() { return keptSize; }
    /** A borrowed @ result must outlive the operand temporaries consumed before END_SILENCE. */
    public Object keepSilenceResult(Object value) { return keep(B1Object.retain(value)); }
    /** Releases any magic-handler results pushed since {@code mark} in FIFO order. */
    public void drainKept(int mark) {
        if (keptSize > mark) drainKeptSlow(mark);
    }
    private void drainKeptSlow(int mark) {
        KeptStack stack = kept;
        int end = stack.size;
        stack.size = mark;
        keptSize = mark;
        if (end - mark == 1) {
            Object v = stack.items[mark];
            stack.items[mark] = null;
            if (v instanceof B1InternalObject io) io.clearReadonlySource();
            B1Object.release(this, v);
            return;
        }
        Object[] batch = Arrays.copyOfRange(stack.items, mark, end);
        Arrays.fill(stack.items, mark, end, null);
        Throwable pending = null;
        for (Object v : batch) {
            if (v instanceof B1InternalObject io) io.clearReadonlySource();
            try { B1Object.release(this, v); }
            catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
        }
        B1Thrown.propagate(pending);
    }
    /** Unwinds any magic-handler results pushed since {@code mark}, chaining destructor throws into {@code pending}. */
    public Throwable unwindKept(int mark, Throwable pending) {
        return keptSize > mark ? unwindKeptSlow(mark, pending) : pending;
    }
    private Throwable unwindKeptSlow(int mark, Throwable pending) {
        KeptStack stack = kept;
        int end = stack.size;
        stack.size = mark;
        keptSize = mark;
        if (end - mark == 1) {
            Object v = stack.items[mark];
            stack.items[mark] = null;
            if (v instanceof B1InternalObject io) io.clearReadonlySource();
            try { B1Object.release(this, v); } catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
            return pending;
        }
        Object[] batch = Arrays.copyOfRange(stack.items, mark, end);
        Arrays.fill(stack.items, mark, end, null);
        for (Object v : batch) {
            if (v instanceof B1InternalObject io) io.clearReadonlySource();
            try { B1Object.release(this, v); }
            catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
        }
        return pending;
    }
    String scope() {
        if (leaf != null) return leaf.scope;
        B1Frame f = current;
        if (f == null) return null;
        return f.closure == null && !f.eval ? f.callee.scope : scopeSlow(f);
    }
    private static String scopeSlow(B1Frame f) {
        return f.closure != null ? f.closure.scope : f.scope();
    }

    public void echo(Object value) {
        byte[] bytes = stringBytes(value);
        if (!builtins.buffers.isEmpty()) { B1OutputBuiltins.buffer(this, bytes); return; }
        write(bytes);
    }
    /** Bytes for the SAPI (past every output buffer). */
    void write(byte[] bytes) {
        if (bytes.length != 0 && !outputStarted) startOutput();
        try { output.write(bytes); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }
    /** php_output_header: the first output sends the headers and records where the script was (if it runs). */
    private void startOutput() {
        outputStarted = true;
        B1Frame at = frame();
        outputStartFile = at == null ? null : at.file();
        outputStartLine = at == null ? 0 : at.line;
        sendHttpHeaders();
    }
    /**
     * sapi_send_headers under a web SAPI, at the first output or the request's end: the default Content-type joins
     * the header lines unless the script set one (SG(sapi_headers).send_default_content_type).
     */
    private void sendHttpHeaders() {
        if (!builtins.httpSapi || !builtins.sendDefaultContentType) return;
        builtins.sendDefaultContentType = false;
        // get_default_content_type: default_mimetype (text/html, which B1 does not let a script change) and
        // default_charset
        String charset = iniValue("default_charset");
        builtins.responseHeaders.add(("Content-type: text/html" + (charset.isEmpty() ? "" : "; charset=" + charset))
                .getBytes(StandardCharsets.ISO_8859_1));
    }

    // ------------------------------------------------------------------ web SAPI (B1HttpMain)

    /**
     * Makes this context a web SAPI's for its whole life (php-fpm's, php -S's): header() keeps its lines for the
     * response and headers_list(), a request starts with response code 200, and an uncaught fatal error with
     * display_errors off answers 500. Call it before the first request.
     */
    public void useHttpSapi() {
        if (!builtins.httpSapi) functions.putAll(B1BuiltinRegistry.sapiTable());
        builtins.httpSapi = true;
    }

    /**
     * php_request_startup of an embedding host's php-cli request on this idle context
     * ({@code pl.codeloom.php.b1.api.PhpContext}), whose code the host runs piece by piece ({@link #runRequest}) with
     * no shutdown between them. As php_execute_script, an uncaught exception is PHP's fatal error instead of a throw to
     * the host; and as a web request's, what the host links for it is the request's, so {@link #restoreFrom} removes
     * it. Call it on a new context and after each {@link #restoreFrom}.
     */
    public void beginCliRequest() {
        if (current != null || leaf != null) throw new IllegalStateException("Cannot begin a request during PHP execution");
        cli = true;
        requestLinks = true;
    }

    /** SG(request_info).proto_num as php -S sets it: HTTP/major.minor is major * 100 + minor (0 when unknown). */
    private static int protocolNumber(String protocol) {
        if (protocol == null || protocol.length() != 8 || !protocol.startsWith("HTTP/") || protocol.charAt(6) != '.'
                || protocol.charAt(5) < '0' || protocol.charAt(5) > '9' || protocol.charAt(7) < '0' || protocol.charAt(7) > '9')
            return 0;
        return (protocol.charAt(5) - '0') * 100 + (protocol.charAt(7) - '0');
    }
    /** zend_ini_parse_bool of a setting: "on", "yes" and "true" (any case), else a non-zero number. */
    private boolean iniFlag(String name) {
        return iniBool(iniValue(name).trim());
    }
    /** A host-level php.ini setting (php -d name=value) of this context: a restored request starts from it. */
    public void setIni(String name, String value) {
        if (ini == null) ini = new HashMap<>();
        ini.put(name, value);
        Map<String, String> start = new HashMap<>(iniStart);
        start.put(name, value);
        iniStart = Map.copyOf(start);
    }

    /**
     * php_request_startup of a web SAPI request on this idle context: the SAPI state of the request before is gone
     * (its header lines, response code, status line, the output start that sent its headers), the response starts as
     * 200 with X-Powered-By (expose_php), and the request's superglobals and php://input are installed
     * ({@link #installCgiRequest}). A worker (B1HttpMain --mode=worker) calls it between the requests one booted
     * context serves; a php-fpm style host after {@link #restoreFrom}. workingDirectory is the script's directory,
     * which php_execute_script makes the request's (VCWD_CHDIR_FILE), or null to keep the current one.
     */
    public void beginHttpRequest(Map<String, String> serverVars, Map<String, String> envVars, byte[] body,
                                 String workingDirectory) {
        if (current != null || leaf != null) throw new IllegalStateException("Cannot begin a request during PHP execution");
        if (!builtins.buffers.isEmpty()) throw new IllegalStateException("output buffers are open");
        useHttpSapi();
        // php_execute_script reports an uncaught exception as PHP's fatal error instead of throwing to the host
        cli = true;
        requestLinks = true;
        exitStatus = 0;
        uncaughtFatal = false;
        outputStarted = false;
        outputStartFile = null;
        outputStartLine = 0;
        builtins.responseHeaders.clear();
        builtins.sendDefaultContentType = true;
        builtins.statusLine = false;
        builtins.statusLineText = null;
        builtins.responseCode = 200;
        builtins.requestMethod = serverVars.get("REQUEST_METHOD");
        builtins.protocolNumber = protocolNumber(serverVars.get("SERVER_PROTOCOL"));
        builtins.requestBody = body == null ? new byte[0] : body.clone();
        // OpenSSL's error queue is the request's: nothing a request before queued is read by this one
        builtins.openssl.reset();
        if (workingDirectory != null) builtins.core.files.currentDirectory = B1FileSystem.phpPath(workingDirectory);
        if (iniFlag("expose_php"))
            builtins.responseHeaders.add(("X-Powered-By: PHP/" + pl.codeloom.php.core.CoreConstants.PHP_VERSION)
                    .getBytes(StandardCharsets.ISO_8859_1));
        builtins.requestHeaders = requestHeaders(serverVars);
        installCgiRequest(serverVars, envVars, body);
    }

    /**
     * getallheaders() of a request (php-fpm's add_request_header over the request's variables): HTTP_X_Y as
     * "X-Y" with each word capitalized, CONTENT_TYPE and CONTENT_LENGTH as Content-Type and Content-Length.
     */
    private static List<byte[][]> requestHeaders(Map<String, String> serverVars) {
        List<byte[][]> headers = new ArrayList<>();
        for (Map.Entry<String, String> variable : serverVars.entrySet()) {
            String name = variable.getKey();
            String header;
            if (name.length() > 5 && name.startsWith("HTTP_")) {
                StringBuilder sb = new StringBuilder(name.length() - 5);
                sb.append(name.charAt(5));
                for (int i = 6; i < name.length(); i++) {
                    char c = name.charAt(i);
                    if (c == '_') {
                        sb.append('-');
                        if (i + 1 < name.length()) sb.append(name.charAt(++i));
                    } else sb.append(c >= 'A' && c <= 'Z' ? (char) (c - 'A' + 'a') : c);
                }
                header = sb.toString();
            } else if (name.equals("CONTENT_TYPE")) header = "Content-Type";
            else if (name.equals("CONTENT_LENGTH")) header = "Content-Length";
            else continue;
            String value = variable.getValue() == null ? "" : variable.getValue();
            headers.add(new byte[][]{header.getBytes(StandardCharsets.ISO_8859_1), value.getBytes(StandardCharsets.ISO_8859_1)});
        }
        return headers;
    }

    /**
     * Runs a request's code as php_execute_script runs the script: an exception no handler catches is PHP's
     * "Uncaught" fatal error and exit() ends it ({@link #exitStatus}), neither reaching the host. Returns the
     * code's owned result, or null when it ended that way. The request is not shut down ({@link #finishRequest}).
     */
    public Object runRequest(java.util.function.Supplier<Object> code) {
        if (current != null || leaf != null) throw new IllegalStateException("Cannot run a request during PHP execution");
        try { return code.get(); }
        catch (B1Thrown thrown) { resetSilence(); handleUncaught(thrown); return null; }
        catch (B1Exit exit) { exited(exit); return null; }
        catch (pl.codeloom.php.ir.PhpCompileFatal fatal) {
            // a compile-time fatal error linking the script (redeclare(), linkFatal()) before any of it ran: php_error_cb's
            // E_COMPILE_ERROR, then the request's shutdown. One from inside running code is the host's.
            if (current != null || leaf != null) throw fatal;
            resetSilence();
            builtins.lastErrorLevel = "Fatal error";
            fatalErrorStatus();
            String where = " in " + fatal.location.file() + " on line " + fatal.location.line();
            if (errorLog != null) errorLog.accept("PHP Fatal error:  " + fatal.getMessage() + where + "\nStack trace:\n" + fatal.trace);
            if (displaysErrors()) echo(fatal.diagnostic());
            abortDestructors = true;
            uncaughtFatal = true;
            exitStatus = 255;
            return null;
        }
    }

    /**
     * php_request_shutdown of a web SAPI request, short of freeing the context: shutdown functions, destructors,
     * output buffers flushed to the SAPI, then the request's globals, statics and constants freed and its cycles
     * collected. The context stays usable: the next request starts with {@link #restoreFrom}.
     */
    public void finishRequest() {
        if (current != null || leaf != null) throw new IllegalStateException("Cannot finish a request during PHP execution");
        scriptEnded();
        Throwable pending = endRequest();
        sendHttpHeaders();
        B1Thrown.propagate(pending);
    }

    /**
     * The end of one request a persistent worker serves (FrankenPHP's worker request shutdown): its output buffers
     * are flushed to the SAPI and its headers sent; the worker's globals, objects and shutdown functions stay.
     */
    public void finishWorkerRequest() {
        finishWorkerRequest(false);
    }

    /**
     * {@link #finishWorkerRequest} of the request that booted a worker (its script up to the request loop): the
     * session.* settings it left are the ones each request of the worker starts from.
     */
    public void finishWorkerBoot() {
        finishWorkerRequest(true);
    }

    private void finishWorkerRequest(boolean boot) {
        if (current != null || leaf != null) throw new IllegalStateException("Cannot finish a request during PHP execution");
        scriptEnded();
        try { B1OutputBuiltins.endAll(this); }
        catch (Throwable ex) { B1Thrown.propagate(outputEndFailure(ex, null, false)); }
        finally {
            sendHttpHeaders();
            // ext/session's RSHUTDOWN at the worker request's end: no session data crosses into the next request
            Throwable pending = B1SessionBuiltins.requestShutdown(this, null);
            B1Ref session = removeGlobal("_SESSION");
            if (session != null) {
                try { session.unbind(this); } catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
            }
            builtins.requestHeaders = List.of();
            // nothing of the request's OpenSSL errors or session settings reaches the next request
            builtins.openssl.reset();
            lastArray = null;
            lastKey = null;
            builtins.core.trimIdlePcre();
            if (parsedTypes.size() > 4096) parsedTypes.clear();
            if (frameDepth == 0 && valueSp == 0 && valueStack.length > 4096) valueStack = new Object[256];
            if (boot) workerSessionIni = sessionIni(ini);
            else restoreSessionIni();
            if (pending != null) B1Thrown.propagate(pending);
        }
    }

    /**
     * Lets go of the request's open session file and its lock (ps_files_close) without writing it: a host failure or
     * a timeout abandoned the request, and another request may wait for the lock. Callable while PHP code is on the
     * stack of an abandoned request.
     */
    public void releaseSession() {
        builtins.session.reset();
    }

    /** The session.* entries of a settings map. */
    private static Map<String, String> sessionIni(Map<String, String> settings) {
        Map<String, String> session = new HashMap<>();
        if (settings != null) {
            for (Map.Entry<String, String> entry : settings.entrySet())
                if (entry.getKey().startsWith("session.")) session.put(entry.getKey(), entry.getValue());
        }
        return Map.copyOf(session);
    }

    /** The session.* settings back at the worker's (else the request's start): ini_set() and session_*() undone. */
    private void restoreSessionIni() {
        Map<String, String> start = workerSessionIni != null ? workerSessionIni : sessionIni(iniStart);
        if (ini != null) ini.keySet().removeIf(name -> name.startsWith("session.") && !start.containsKey(name));
        for (Map.Entry<String, String> entry : start.entrySet()) storeIni(entry.getKey(), entry.getValue());
    }

    /**
     * php_cli_server_dispatch's step between the script and php_request_shutdown: a 304 gets no default
     * Content-type (headers the script's output already sent stay sent).
     */
    private void scriptEnded() {
        if (builtins.httpSapi && responseStatus() == 304) builtins.sendDefaultContentType = false;
    }

    /**
     * The response status a web SAPI answers with: the code of a header('HTTP/...') status line the script left
     * (sent as given), else http_response_code().
     */
    public int responseStatus() {
        byte[] line = builtins.statusLineText;
        if (builtins.statusLine && line != null) {
            for (int i = 0; i < line.length; i++) {
                if (line[i] == ' ') {
                    int code = 0, at = i + 1;
                    while (at < line.length && line[at] >= '0' && line[at] <= '9' && code < 1000) code = code * 10 + line[at++] - '0';
                    return code;
                }
            }
        }
        return (int) builtins.responseCode;
    }

    /** The response's header lines as the SAPI sends them (each "Name: value", in order); headers are sent. */
    public List<byte[]> responseHeaderLines() {
        sendHttpHeaders();
        List<byte[]> lines = new ArrayList<>(builtins.responseHeaders.size());
        for (byte[] line : builtins.responseHeaders) lines.add(line.clone());
        return lines;
    }

    /** log_errors' destination for the host (php -S logs to its console): uncaught fatal errors, or null. */
    private java.util.function.Consumer<String> errorLog;
    public void setErrorLog(java.util.function.Consumer<String> log) { errorLog = log; }
    private static String ctxString(Object value) {
        return value instanceof B1Bytes bytes ? bytes.toString() : String.valueOf(value);
    }

    /** PDO connections this request has open (0 once its PDO objects are freed). */
    public int openPdoConnectionCount() { return builtins.openPdoConnectionCount(); }

    /**
     * php_error_cb for a fatal error under a web SAPI: with display_errors off and nothing sent, a 200 response
     * becomes "HTTP/1.0 500 Internal Server Error" (SAPI_HEADER_REPLACE).
     */
    private void fatalErrorStatus() {
        if (builtins.httpSapi && !displaysErrors() && !outputStarted && builtins.responseCode == 200)
            B1CoreBuiltins.sapiHeader(this, "HTTP/1.0 500 Internal Server Error".getBytes(StandardCharsets.ISO_8859_1));
    }
    boolean outputStarted;
    /** php_output_get_start_filename / _lineno: null and 0 when the output started with no PHP code running. */
    String outputStartFile;
    int outputStartLine;
    /** headers_sent() under php-cli: output has reached the SAPI. */
    boolean outputStarted() { return outputStarted; }
    String outputStartFile() { return outputStartFile; }
    int outputStartLine() { return outputStartLine; }
    public B1Thrown compileError(String type,byte[] message,String file,int line) {
        B1Thrown result = error(type,"");
        result.exception.write(this,"message",B1Bytes.of(message));
        result.exception.write(this,"file",B1Bytes.ofUtf8(file));
        result.exception.write(this,"line",(long)line);
        return result;
    }
    B1Thrown error(String type, String message) {
        B1Object obj = allocate(pl.codeloom.php.ir.AsciiCase.lower(type), type);
        obj.constructing = false;
        obj.writeInternal(this, "message", B1Bytes.ofUtf8(message));
        B1Thrown thrown = new B1Thrown(obj);
        B1Object.release(this, obj);
        return thrown;
    }

    /** Allocates an error/exception whose trace starts with an internal function frame (e.g. assert()). */
    B1Thrown errorWithBuiltinFrame(String type, String message, String function, Object[] args) {
        B1Object obj = allocate(pl.codeloom.php.ir.AsciiCase.lower(type), type);
        obj.constructing = false;
        obj.write(this, "message", B1Bytes.ofUtf8(message));
        B1Array trace = internalTraceArray(function, args);
        obj.writeInternal(this, "trace", trace);
        B1Object.release(this, trace);
        B1Thrown thrown = new B1Thrown(obj);
        B1Object.release(this, obj);
        return thrown;
    }

    private B1Array internalTraceArray(String function, Object[] args) {
        B1Frame at = frame();
        B1Array trace = new B1Array(4);
        B1Array row = new B1Array(4);
        row.put(this, "file", B1Bytes.ofUtf8(at == null ? "Unknown" : at.file()));
        row.put(this, "line", at == null ? 0L : (long) at.line);
        row.put(this, "function", B1Bytes.ofUtf8(function));
        B1Array passed = new B1Array(args.length);
        for (Object arg : args) passed.append(this, arg);
        row.put(this, "args", passed);
        B1Object.release(this, passed);
        trace.append(this, row);
        B1Object.release(this, row);
        B1Array frames = B1Exception.trace(this, at);
        for (int i = 0; i < frames.size(); i++) trace.append(this, frames.valueAt(i));
        B1Object.release(this, frames);
        return trace;
    }

    String argumentType(Object value) { return value instanceof Boolean b ? b.toString() : typeName(value); }
    String typeName(Object value) {
        if (value instanceof B1Closure) return "Closure";
        if (value instanceof B1Object obj) return findClass(this, obj.type).name();
        if (value instanceof Map || value instanceof B1Array) return "array";
        if (value instanceof Long) return "int";
        if (value instanceof Double) return "float";
        if (value instanceof String || value instanceof B1Bytes) return "string";
        if (value instanceof pl.codeloom.php.core.PhpResource) return "resource";
        return value == null ? "null" : "bool";
    }

    private B1Thrown diagnosticException;
    private B1Frame diagnosticFrame;
    private final IdentityHashMap<B1Frame, B1Thrown> suspendedDiagnostics = new IdentityHashMap<>();
    private void clearDiagnostic() {
        B1Thrown held = diagnosticException;
        diagnosticException = null;
        diagnosticFrame = null;
        if (held != null) B1Object.release(this, held.exception);
        for (B1Thrown suspended : suspendedDiagnostics.values()) B1Object.release(this, suspended.exception);
        suspendedDiagnostics.clear();
    }
    void deferDiagnosticException(B1Thrown thrown) {
        B1Frame owner = frame();
        if (diagnosticException != null && diagnosticFrame != owner) {
            suspendedDiagnostics.put(diagnosticFrame, diagnosticException);
            diagnosticException = null;
        }
        if (diagnosticException == null) { diagnosticException = thrown; diagnosticFrame = frame(); }
        else diagnosticException = (B1Thrown) B1Thrown.chain(this, thrown, diagnosticException);
    }
    private B1Thrown takeDiagnostic() {
        if (diagnosticException == null && suspendedDiagnostics.isEmpty()) return null;
        if (diagnosticException == null || diagnosticFrame != frame()) return suspendedDiagnostics.remove(frame());
        B1Thrown held = diagnosticException;
        diagnosticException = null;
        diagnosticFrame = null;
        return held;
    }
    boolean hasDiagnostic() {
        if (diagnosticException == null && suspendedDiagnostics.isEmpty()) return false;
        return diagnosticException != null && diagnosticFrame == frame() || suspendedDiagnostics.containsKey(frame());
    }
    public Throwable failedDiagnostic(Throwable failure) {
        B1Thrown earlier = takeDiagnostic();
        if (earlier == null) return failure;
        return B1Thrown.chain(this, failure, earlier);
    }
    /** A frame must never carry an opcode's deferred diagnostic into its caller or a later request. */
    Throwable leavingDiagnostic(Throwable failure) {
        if (diagnosticException == null && suspendedDiagnostics.isEmpty()) return failure;
        B1Thrown held = takeDiagnostic();
        return held == null ? failure : failure == null ? held : B1Thrown.chain(this, failure, held);
    }
    void deferredDiagnostic(String level, String message) {
        // zend_error skips secondary diagnostics while this opcode holds a handler exception. The opcode
        // still completes its mutation and consumes that exception via finishDiagnostic/failedDiagnostic.
        // A nested PHP frame owns its own boundary and cannot overwrite its caller's held exception.
        if (hasDiagnostic()) return;
        try { diagnostic(level, message); }
        catch (B1Thrown thrown) { deferDiagnosticException(thrown); }
    }
    /** The generated opcode has completed its mutation; now transfer the handler's exception. */
    public void finishDiagnostic() {
        if (diagnosticException == null && suspendedDiagnostics.isEmpty()) return;
        B1Thrown thrown = takeDiagnostic();
        if (thrown != null) throw thrown;
    }
    boolean hasErrorHandler(int type) {
        return errorHandler != null && (HANDLEABLE & type) == type && (errorHandlerLevels & type) != 0;
    }
    void diagnostic(String level, String message) { diagnostic(ErrorLevels.ofLabel(level), level, message); }
    /** zend_error: the user error handler takes the error (returns true), or php_error_cb records and shows it. */
    boolean diagnostic(int type, String level, String message) { return diagnostic(type, level, message, null); }
    /** {@link #diagnostic(int,String,String)} of a fatal error shown with its backtrace (or null). */
    boolean diagnostic(int type, String level, String message, String trace) {
        B1Frame at = frame();
        // no PHP code runs (the request's shutdown, a restore): php_error_cb's "Unknown" and line 0
        String file = at == null ? "Unknown" : at.file();
        int line = at == null ? 0 : at.line;
        // zend_error_impl: a user handler sees every error of its levels, whatever error_reporting (and @) say
        if (errorHandler != null && (HANDLEABLE & type) == type && (errorHandlerLevels & type) != 0
                && userErrorHandler(type, message, file, line)) return true;
        // php_error_cb records every error for error_get_last(), shown or not
        builtins.lastErrorLevel = level;
        builtins.lastErrorMessage = message;
        builtins.lastErrorFile = file;
        builtins.lastErrorLine = line;
        if (!displaysErrors() || (builtins.errorReporting & type) == 0) return false;
        echo("\n" + level + ": " + message + " in " + file + " on line " + line + "\n"
                + (trace == null ? "" : "Stack trace:\n" + trace + "\n"));
        return false;
    }

    public static Object quietProperty(Object receiver,B1RequestContext ctx,String name) {
        return receiver instanceof B1Object obj ? obj.readSlow(ctx, name, true) : null;
    }
    public static Object readProperty(Object receiver, B1RequestContext ctx, String name) {
        if (receiver instanceof B1Object obj) {
            Object visible = obj.readVisible(ctx, name);
            if (visible != B1Array.MISSING) return visible;
        }
        return readPropertySlow(receiver, ctx, name);
    }
    /** Property fetch inside a constant expression (e.g. parameter default): only enums are allowed. */
    public static Object readConstProperty(Object receiver, B1RequestContext ctx, String name, boolean quiet, boolean owned) {
        Object result = null;
        Throwable pending = null;
        try {
            if (quiet && receiver == null) {
                result = null;
            } else {
                if (receiver instanceof B1Object bo && !bo.definition().isEnum()) {
                    throw ctx.error("Error", "Fetching properties on non-enums in constant expressions is not allowed");
                }
                result = readProperty(receiver, ctx, name);
            }
        } catch (Throwable ex) {
            pending = ex;
        }
        if (owned) pending = B1Thrown.released(ctx, receiver, pending);
        B1Thrown.propagate(pending);
        return result;
    }
    private static Object readPropertySlow(Object receiver, B1RequestContext ctx, String name) {
        if (receiver instanceof B1Object obj) return obj.readSlow(ctx, name, false);
        ctx.diagnostic("Warning", "Attempt to read property \"" + name + "\" on " + ctx.typeName(receiver));
        return null;
    }
    /** A property name given as a value ($obj->$name): its string. */
    private String propertyName(Object name) {
        return name instanceof B1Bytes bytes ? bytes.toString() : string(name);
    }
    /** $recv->$name (quiet: under isset/??). */
    public Object readNamedProperty(Object receiver, Object name, boolean quiet) {
        String key = propertyName(name);
        if (receiver instanceof B1Object obj) {
            Object visible = obj.readVisible(this, key);
            return visible != B1Array.MISSING ? visible : obj.readSlow(this, key, quiet);
        }
        if (!quiet) diagnostic("Warning", "Attempt to read property \"" + key + "\" on " + typeName(receiver));
        return null;
    }
    /** Dynamic property fetch as the intermediate receiver of a nested write. */
    public Object readNamedPropertyForWrite(Object receiver, Object name) {
        if (receiver instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.readPropertyForWrite(this, in, propertyName(name));
        }
        return readNamedProperty(receiver, name, false);
    }
    /** Dimension fetch as the intermediate receiver of a nested write ({@code $x->url[1]->loc = v}). */
    public Object readDimForWrite(Object base, Object key) {
        if (base instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.readDimForWrite(this, in, key);
        }
        return dim(base, key, false);
    }
    /** isset($recv->$name). */
    public boolean issetNamedProperty(Object receiver, Object name) {
        String key = propertyName(name);
        if (!(receiver instanceof B1Object obj)) return false;
        Object visible = obj.readVisible(this, key);
        return visible != B1Array.MISSING ? visible != null : obj.hasProperty(this, key, false);
    }
    /** $recv->$name as a place (FETCH_OBJ_W). */
    public B1Ref namedPropertyPlace(Object receiver, Object name) {
        String key = propertyName(name);
        if (receiver instanceof B1Object obj) return obj.property(this, key);
        throw error("Error", "Attempt to modify property \"" + key + "\" on " + typeName(receiver));
    }
    /** $recv->$name = value as an expression: returns the assigned (or coerced) value. */
    public Object writeNamedPropertyValue(Object receiver, Object nameValue, Object value) {
        if (receiver instanceof B1Object obj) return obj.writeNamedValue(this, nameValue, value);
        String key = propertyName(nameValue);
        throw error("Error", "Attempt to assign property \"" + key + "\" on " + typeName(receiver));
    }
    /** $recv->$name op= value. */
    public Object assignOpNamedProperty(Object receiver, Object name, int opcode, Object value) {
        String key = propertyName(name);
        if (receiver instanceof B1Object obj) return obj.assignOpProperty(this, key, opcode, value);
        throw error("Error", "Attempt to assign property \"" + key + "\" on " + typeName(receiver));
    }
    /** unset($recv->name): nothing for a non-object. */
    public void unsetProperty(Object receiver, String name) {
        if (receiver instanceof B1Object obj) obj.unsetProperty(this, name);
    }
    public void unsetNamedProperty(Object receiver, Object name) {
        String key = propertyName(name);
        if (receiver instanceof B1Object obj) obj.unsetProperty(this, key);
    }
    /** clone $value (ZEND_CLONE): the visibility of __clone, a shallow copy, then __clone on it. Owned. */
    public Object cloneValue(Object value) {
        if (!(value instanceof B1Object obj)) {
            if (value instanceof B1Closure closure) return closure.copy(this);
            throw error("TypeError", "clone(): Argument #1 ($object) must be of type object, " + typeName(value) + " given");
        }
        ClassDef cls = obj.definition();
        if (obj instanceof B1InternalObject in) {
            Object state = in.internal();
            if (state instanceof SensitiveValueState svState) {
                SensitiveValueState cloned = new SensitiveValueState(this);
                if (svState.isInitialized()) cloned.init(svState.peek());
                return allocateInternal("SensitiveParameterValue", cloned);
            }
            if (state instanceof B1WeakClasses.WeakMapState wmState) {
                B1WeakClasses.WeakMapState copy = wmState.copy();
                B1InternalObject map = allocateInternal("WeakMap", copy);
                copy.owner = map;
                return map;
            }
            if (state instanceof B1XmlState.DomNodeHandle) return B1DomProps.cloneDomNode(this, in);
            if (state instanceof B1XmlState.SxeHandle) return B1SimpleXmlClasses.cloneSxe(this, in);
            if (state instanceof B1SplState || B1Linkage.isSplClass(cls)) return cloneSpl(in, cls, state);
        }
        if (obj instanceof B1InternalObject internal && internal.internal() instanceof pl.codeloom.php.core.HashCore.Context state) {
            if (state.finalized()) throw error("ValueError", "Cannot clone a finalized HashContext");
            return allocateInternal("HashContext", state.copy());
        }
        if (obj instanceof B1InternalObject internal && internal.internal() instanceof B1DateState dateState) {
            B1Callable clone = obj.method(this, "__clone");
            if (clone != null && !callableFromScope(clone)) {
                String scope = scopeName();
                throw error("Error", "Call to " + (clone.visibility == 2 ? "protected" : "private") + " method "
                        + cls.name() + "::__clone() from " + scope);
            }
            B1InternalObject copy = new B1InternalObject(this, acquireObjectId(), obj.type, cls,
                    dateState.copyState(this));
            if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) destructibles.add(copy);
            obj.copyMembers(this, copy);
            if (clone != null) {
                boolean ro = copy.hasReadonly();
                if (ro) copy.setReinitable(true);
                try { B1Object.release(this, clone.invoke0(this, copy)); }
                catch (Throwable ex) {
                    if (ro) copy.setReinitable(false);
                    B1Thrown.propagate(B1Thrown.released(this, copy, ex));
                    throw ex;
                }
                if (ro) copy.setReinitable(false);
            }
            return copy;
        }
        if (obj.getClass() != B1Object.class || cls.link().throwable || cls.isEnum() || B1Random.uncloneable(cls.lower()))
            throw error("Error", "Trying to clone an uncloneable object of class " + cls.name());
        B1Callable clone = obj.method(this, "__clone");
        if (clone != null && !callableFromScope(clone)) {
            String scope = scopeName();
            throw error("Error", "Call to " + (clone.visibility == 2 ? "protected" : "private") + " method " + cls.name()
                    + "::__clone() from " + scope);
        }
        B1Object copy = new B1Object(this, acquireObjectId(), obj.type, cls);
        copy.constructing = false;
        if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) destructibles.add(copy);
        obj.copyMembers(this, copy);
        if (clone != null) {
            boolean ro = copy.hasReadonly();
            if (ro) copy.setReinitable(true);
            try { B1Object.release(this, clone.invoke0(this, copy)); }
            catch (Throwable ex) {
                if (ro) copy.setReinitable(false);
                B1Thrown.propagate(B1Thrown.released(this, copy, ex));
                throw ex;
            }
            if (ro) copy.setReinitable(false);
        }
        return copy;
    }

    /** clone of an SPL internal object: a separate native state, then the property table and __clone. */
    private Object cloneSpl(B1InternalObject obj, ClassDef cls, Object state) {
        Object copied = state instanceof B1SplState spl ? spl.copyFor(obj, cls) : null;
        B1InternalObject copy = new B1InternalObject(this, acquireObjectId(), obj.type, cls, copied);
        copy.constructing = false;
        if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) destructibles.add(copy);
        obj.copyMembers(this, copy);
        B1Callable clone = obj.method(this, "__clone");
        if (clone != null && !callableFromScope(clone)) {
            throw error("Error", "Call to " + (clone.visibility == 2 ? "protected" : "private") + " method " + cls.name()
                    + "::__clone() from " + scopeName());
        }
        if (clone != null) {
            try { B1Object.release(this, clone.invoke0(this, copy)); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(this, copy, ex)); }
        }
        return copy;
    }

    /** (object) $value: an object itself, an array's elements as an stdClass's properties, a scalar as its
     * "scalar" property, null as an empty stdClass. Owned. */
    private Object toObject(Object value) {
        if (value instanceof B1Object obj) { B1Object.retain(obj); return obj; }
        if (value instanceof B1Closure c) { c.retain(); return c; }
        B1Object result = allocate("stdclass", "stdClass");
        result.constructing = false;
        if (value instanceof B1Array array) {
            for (int i = 0; i < array.size(); i++) {
                Object raw = array.rawAt(i);
                if (raw == B1Array.MISSING) continue;
                if (raw instanceof B1Ref ref && !ref.shared()) raw = ref.get();
                Object key = array.keyAt(i);
                String name = key instanceof Long n ? Long.toString(n)
                        : new String(B1Bytes.bytes(key), java.nio.charset.StandardCharsets.ISO_8859_1);
                Object displaced = result.serialReplace(this, name, raw);
                if (displaced != pl.codeloom.php.core.PhpHost.MISSING) B1Object.release(this, displaced);
            }
        } else if (value != null) result.write(this, "scalar", value);
        return result;
    }
    /** (array) $object: its property table, mangled names as keys (a numeric one an integer key). Owned. */
    private B1Array objectToArray(B1Object obj) {
        if (obj instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle sxe) {
            return B1SimpleXmlClasses.propertyArray(this, sxe);
        }
        if (obj instanceof B1InternalObject spl && spl.internal() instanceof B1SplArrayState arrayState) {
            B1Array cast = B1SplProps.cast(this, arrayState);
            if (cast != null) return cast;
        }
        Object[] table = obj.propertyTable(this);
        B1Array result = new B1Array(table.length / 2);
        for (int i = 0; i < table.length; i += 2) {
            Object raw = table[i + 1];
            if (raw instanceof B1Ref ref && !(ref.reference() && ref.shared())) raw = ref.get();
            result.put(this, B1Bytes.of(((String) table[i]).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)), raw);
        }
        return result;
    }

    private Object convertObject(B1Object obj) {
        var convert = obj.method(this,"__tostring");
        if (convert == null) throw error("Error", "Object of class " + typeName(obj) + " could not be converted to string");
        // zend_std_cast_object_tostring's GC_ADDREF: the object outlives a __toString that drops its last holder
        B1Object.retain(obj);
        Object result;
        try { result = convert.invoke0(this,obj); }
        catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(this, obj, ex)); throw ex; }
        Throwable released = B1Thrown.released(this, obj, null);
        // a throw releasing the result too is chained onto the object's, not put in its place
        if (released != null) B1Thrown.propagate(B1Thrown.released(this, result, released));
        if (result instanceof String || result instanceof B1Bytes || result instanceof Number || result instanceof Boolean) return result;
        try { throw error("TypeError", typeName(obj) + "::__toString(): Return value must be of type string, "
                + typeName(result) + " returned"); }
        finally { B1Object.release(this,result); }
    }
    /** (string) cast returning B1Bytes: zero-alloc & binary-safe when already B1Bytes (avoids UTF-16 re-encoding). */
    public B1Bytes castString(Object value) {
        if (value instanceof B1Bytes b) return b;
        return castStringSlow(value);
    }
    private B1Bytes castStringSlow(Object value) {
        if (value == null) return B1Bytes.EMPTY;
        if (value instanceof Long n) return B1Bytes.ofLong(n.longValue());
        if (value instanceof Boolean flag) return flag ? B1Bytes.single((byte) '1') : B1Bytes.EMPTY;
        if (value instanceof B1Object obj) {
            Object result = convertObject(obj);
            try { return result instanceof B1Bytes b ? b : castStringSlow(result); }
            finally { B1Object.release(this, result); }
        }
        return B1Bytes.ofUtf8(string(value));
    }

    public String string(Object value) {
        if (value instanceof B1Object obj) {
            Object result = convertObject(obj);
            try { return string(result); }
            finally { B1Object.release(this,result); }
        }
        if (value instanceof Map || value instanceof B1Array) { diagnostic("Warning", "Array to string conversion"); return "Array"; }
        if (value instanceof Boolean flag) return flag ? "1" : "";
        if (value instanceof Double d) return pl.codeloom.php.ir.PhpFloatFormat.formatDouble(d, 14);
        if (value instanceof pl.codeloom.php.core.PhpResource r) return B1Resources.string(r);
        return value == null ? "" : value.toString();
    }

    public Object concat(Object left, Object right) {
        if (left instanceof B1Bytes l) {
            if (right instanceof B1Bytes r) return B1Bytes.concat(l, r);
            if (right instanceof Long n) return B1Bytes.concatLong(l, n.longValue());
        }
        return B1Bytes.concat(stringBytes(left),stringBytes(right));
    }
    public Object concat3(Object a, Object b, Object c) {
        if (a instanceof B1Bytes ba && c instanceof B1Bytes bc) {
            if (b instanceof B1Bytes bb) return B1Bytes.concat3(ba, bb, bc);
            if (b instanceof Long n) return B1Bytes.concatBytesLongBytes(ba, n.longValue(), bc);
        }
        return concat(concat(a, b), c);
    }
    public Object concatObjLong(Object left, long right) {
        if (left instanceof B1Bytes l) return B1Bytes.concatLong(l, right);
        return B1Bytes.concat(stringBytes(left), B1Bytes.ofLong(right).raw());
    }
    public Object concatLongObj(long left, Object right) {
        B1Bytes l = B1Bytes.ofLong(left);
        if (right instanceof B1Bytes r) return B1Bytes.concat(l, r);
        return B1Bytes.concat(l.raw(), stringBytes(right));
    }

    private Number number(Object value, boolean leading) {
        if (value instanceof Number n) return n;
        if (value instanceof Boolean flag) return flag ? 1L : 0L;
        if (value == null) return leading ? 0L : null;
        if (!(value instanceof String || value instanceof B1Bytes)) return null;
        byte[] bytes = B1Bytes.bytes(value);
        Number number = pl.codeloom.php.ir.PhpNumericString.parse(bytes, false);
        if (number == null && leading) {
            number = pl.codeloom.php.ir.PhpNumericString.parse(bytes, true);
            if (number != null) diagnostic("Warning", "A non-numeric value encountered");
        }
        return number;
    }

    private long integral(Object value,String function,int index,String name) {
        return integral(value,function,index,name,"int");
    }
    private long integral(Object value, String function, int index, String name, String type) {
        if (value == null && !strict()) {
            diagnostic("Deprecated",function + ": Passing null to parameter #" + index + " ($" + name + ") of type int is deprecated");
            return 0;
        }
        Long n = strict() && !(value instanceof Long) ? null : integer(value);
        if (n == null) throw error("TypeError",function + ": Argument #" + index + " ($" + name +
                ") must be of type " + type + ", " + argumentType(value) + " given");
        return n;
    }

    Long integer(Object value) {
        Number n = number(value, false);
        if (n instanceof Long l) return l;
        if (n == null || !(n.doubleValue() >= -0x1p63 && n.doubleValue() < 0x1p63)) return null;
        long l = n.longValue();
        if ((double)l != n.doubleValue()) diagnostic("Deprecated", "Implicit conversion from "
                + (value instanceof String || value instanceof B1Bytes ? "float-string \"" + value + "\"" : "float " + value)
                + " to int loses precision");
        return l;
    }

    public Object castLong(Object value) {
        return B1Frame.boxLong(castLongPrimitive(value));
    }
    public long castLongPrimitive(Object value) {
        if (value instanceof Long l) return l.longValue();
        if (value instanceof Double d) return floatToLong(d);
        return castLongSlow(value);
    }
    private long castLongSlow(Object value) {
        if (value instanceof B1Array a) return a.size() == 0 ? 0L : 1L;
        if (value instanceof pl.codeloom.php.core.PhpResource r) return r.getId();
        if (value instanceof B1Object || value instanceof B1Closure) {
            // curl_cast_object: (int) of a CurlHandle or CurlMultiHandle is its object id; SimpleXMLElement casts text
            if (value instanceof B1InternalObject obj) {
                if (obj.internal() instanceof B1XmlState.SxeHandle sxe) return B1SimpleXmlClasses.intCast(sxe);
                if (B1CurlBuiltins.castsToId(obj)) return obj.id;
            }
            diagnostic("Warning","Object of class " + typeName(value) + " could not be converted to int");
            return 1L;
        }
        Number n = value instanceof B1Bytes || value instanceof String
                ? pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(value),true) : number(value,true);
        if (n instanceof Double d) {
            if (!Double.isFinite(d)) return 0L;
        }
        return n == null ? 0L : n.longValue();
    }
    public Object multiply(Object left,Object right) {
        if (left instanceof Long x && right instanceof Long y) {
            long a = x, b = y, hi = Math.multiplyHigh(a, b), lo = a * b;
            if ((hi == 0 && lo >= 0) || (hi == -1 && lo < 0)) return B1Frame.boxLong(lo);
        } else if (left instanceof Double x && right instanceof Double y) return x * y;
        return multiplySlow(left, right);
    }
    private Object multiplySlow(Object left,Object right) {
        Number a = number(left,true), b = number(right,true);
        if (a == null || b == null) throw error("TypeError","Unsupported operand types: " + typeName(left) + " * " + typeName(right));
        if (a instanceof Long && b instanceof Long) {
            try { return Math.multiplyExact(a.longValue(),b.longValue()); } catch (ArithmeticException overflow) { }
        }
        return a.doubleValue() * b.doubleValue();
    }
    private long floatToLong(double value) {
        if (value >= -0x1p63 && value < 0x1p63) return (long)value;
        diagnostic("Warning","The float " + string(value) + " is not representable as an int, cast occurred");
        return pl.codeloom.php.ir.PhpFloatFormat.wrapToLong(value);
    }
    private long modOperand(Object value,Object a,Object b) { return integerOperand(value,a,b,"%"); }
    /** zendi_try_get_long for the integer operators. */
    private long integerOperand(Object value,Object a,Object b,String operator) {
        Number n = number(value,true);
        if (n == null) throw error("TypeError","Unsupported operand types: " + typeName(a) + " " + operator + " " + typeName(b));
        if (n instanceof Double d) {
            boolean isFloat = value instanceof Double;
            long integer = isFloat ? floatToLong(d) : Double.isFinite(d) ? d.longValue() : 0;
            boolean inRange = d >= -0x1p63 && d < 0x1p63;
            if ((!isFloat || inRange) && (!inRange || (double)integer != d)) {
                String source = isFloat ? "float " + string(d) : "float-string \"" + value + "\"";
                diagnostic("Deprecated","Implicit conversion from " + source + " to int loses precision");
            }
            return integer;
        }
        return n.longValue();
    }
    public Object mod(Object a,Object b) {
        if (a instanceof Long x && b instanceof Long y && y != 0 && y != -1) return B1Frame.boxLong(x % y);
        return modSlow(a, b);
    }
    private Object modSlow(Object a,Object b) {
        long left = modOperand(a,a,b), divisor = modOperand(b,a,b);
        if (divisor == 0) throw error("DivisionByZeroError","Modulo by zero");
        return left % divisor;
    }
    public Object addBorrowed(Object left, Object right) {
        return keep(add(left, right));
    }
    public Object add(Object left, Object right) {
        if (left instanceof Long x && right instanceof Long y) {
            long a = x, b = y, sum = a + b;
            if (((a ^ sum) & (b ^ sum)) >= 0) return B1Frame.boxLong(sum);
        } else if (left instanceof Double x && right instanceof Double y) return x + y;
        return addSlow(left, right);
    }
    private Object addSlow(Object left, Object right) {
        if (left instanceof B1Array first && right instanceof B1Array second) {
            if (second.size() == 0 && !first.hasCounted() && !first.hasWalks()) {
                first.retain();
                return first;
            }
            if (first.size() == 0 && !first.hasIntegerKey() && second.isFrozen() && !second.hasIntegerKey()) {
                return second;
            }
            B1Array result = first.mutableCopy(second.size());
            for (int i = 0; i < second.size(); i++) {
                Object key = second.keyAt(i);
                if (!result.contains(key)) result.putInit(this, key, B1ArrayBuiltins.elementValue(second, i));
            }
            return result;
        }
        Number a = number(left, true), b = number(right, true);
        if (a == null || b == null) throw error("TypeError", "Unsupported operand types: " + typeName(left) + " + " + typeName(right));
        if (a instanceof Long && b instanceof Long) {
            try { return Math.addExact(a.longValue(), b.longValue()); } catch (ArithmeticException overflow) { }
        }
        return a.doubleValue() + b.doubleValue();
    }

    /** Handles an uncaught exception via the installed user handler or PHP's fatal error. Returns true if it ended uncaught. */
    private boolean handleUncaught(B1Thrown thrown) {
        Object installed = exceptionHandler;
        if (installed == null) {
            if (!cli) throw thrown;
            uncaught(thrown);
            return true;
        }
        // zend_user_exception_handler: the handler is pushed and uninstalled while it runs; unless it installed
        // another one, the top of the stack comes back after
        exceptionHandlers.add(installed);
        exceptionHandler = null;
        B1Thrown fromHandler = null;
        String frameless = null;
        try {
            ResolvedCallable relative;
            try { relative = resolveRelativeCallable(null, installed, 0, false); }
            catch (B1Thrown invalid) {
                if (frame() != null) throw invalid;
                // zend_throw_error with no frame running (the script has ended) is zend_error(E_ERROR)
                frameless = ctxString(invalid.exception.read("message"));
                B1Object.release(this, invalid.exception);
                relative = null;
            }
            if (frameless == null) {
                Object[] args = {thrown.exception};
                B1Object.release(this, relative != null ? callInternal(relative.target(), relative.self(), args)
                        : callInternal(installed, args));
            }
        } catch (B1Thrown ex) {
            fromHandler = ex;
        } finally {
            if (exceptionHandler == null && !exceptionHandlers.isEmpty())
                exceptionHandler = exceptionHandlers.remove(exceptionHandlers.size() - 1);
            try { B1Object.release(this, thrown.exception); }
            catch (B1Thrown releasing) {
                if (fromHandler == null) fromHandler = releasing;
                else B1Object.release(this, releasing.exception);
            }
        }
        if (frameless != null) {
            framelessFatal(frameless);
            if (fromHandler != null) B1Object.release(this, fromHandler.exception);
            return true;
        }
        if (fromHandler != null) {
            if (!cli) throw fromHandler;
            uncaught(fromHandler);
            return true;
        }
        return false;
    }

    /** php_error_cb of an E_ERROR raised with no PHP code running: "Unknown", line 0, the empty backtrace. */
    private void framelessFatal(String message) {
        builtins.lastErrorLevel = "Fatal error";
        builtins.lastErrorMessage = message;
        builtins.lastErrorFile = "Unknown";
        builtins.lastErrorLine = 0;
        fatalErrorStatus();
        if (errorLog != null) errorLog.accept("PHP Fatal error:  " + message + " in Unknown on line 0\nStack trace:\n#0 {main}");
        if (displaysErrors()) echo("\nFatal error: " + message + " in Unknown on line 0\nStack trace:\n#0 {main}\n");
        abortDestructors = true;
        uncaughtFatal = true;
        exitStatus = 255;
    }

    /** zend_exception_error: the "Uncaught" fatal error (its __toString, then where it was thrown). An uncaught
     * exception is E_DONT_BAIL in php-src: release the exception first, then normal shutdown destructors still run. */
    private void uncaught(B1Thrown thrown) {
        B1Thrown next = thrown;
        while (next != null) {
            B1Object ex = next.exception;
            next = null;
            try {
                Object file = ex.read("file"), line = ex.read("line");
                String lower = ex.definition().lower();
                if (lower.equals("parseerror") || lower.equals("compileerror")) {
                    // zend_exception_error: a ParseError (E_PARSE) or CompileError (E_COMPILE_ERROR) of its exact
                    // class is reported as that error, its message alone
                    compileErrorReport(lower.equals("parseerror") ? "Parse error" : "Fatal error", ex.read("message"), file, line);
                    continue;
                }
                byte[] text = B1Bytes.bytes(B1Exception.format(this, ex));
                builtins.lastErrorLevel = "Fatal error";
                fatalErrorStatus();
                if (errorLog != null) {
                    errorLog.accept("PHP Fatal error:  Uncaught " + new String(text, StandardCharsets.UTF_8) + "\n  thrown in "
                            + (file == null ? "" : ctxString(file)) + " on line " + (line == null ? 0L : line));
                }
                if (displaysErrors()) {
                    echo("\nFatal error: Uncaught ");
                    echo(B1Bytes.of(text));
                    echo("\n  thrown in ");
                    echo(file == null ? "" : file);
                    echo(" on line " + (line == null ? 0L : line) + "\n");
                }
            } catch (B1Thrown formatting) {
                next = formatting;
            } finally {
                uncaughtFatal = true;
                exitStatus = 255;
                try { B1Object.release(this, ex); }
                catch (B1Thrown releasing) {
                    if (next == null) next = releasing;
                    else B1Object.release(this, releasing.exception);
                }
            }
        }
    }
    /** php_error_cb of a fatal E_PARSE or E_COMPILE_ERROR: the 500, the log line, the display. */
    private void compileErrorReport(String level, Object message, Object file, Object line) {
        String where = " in " + (file == null ? "" : ctxString(file)) + " on line " + (line == null ? 0L : line);
        builtins.lastErrorLevel = level;
        fatalErrorStatus();
        if (errorLog != null) errorLog.accept("PHP " + level + ":  " + ctxString(message) + where);
        if (displaysErrors()) {
            echo("\n" + level + ": ");
            echo(message == null ? "" : message);
            echo(where + "\n");
        }
    }
    private boolean uncaughtFatal, cli;
    /** The request ended with an uncaught exception (the CLI exits 255). */
    public boolean endedUncaught() { return uncaughtFatal; }

    /** Runs a script and shuts the request down; an exception no handler catches propagates. */
    public void runScript(B1Callable entry) {
        entryFile = entry.declaredFile;
        try { B1Object.release(this, entry.invoke0(this, null)); }
        catch (B1Thrown thrown) { resetSilence(); handleUncaught(thrown); }
        catch (B1Exit exit) { exited(exit); }
        finally { shutdown(); }
    }
    /** Runs a script as php-cli does: an exception no handler catches is reported as PHP's "Uncaught" fatal
     * error, its exception is released, and normal shutdown destructors run ({@link #endedUncaught}). */
    public void runCliScript(B1Callable entry) {
        cli = true;
        runScript(entry);
    }

    private void shutdownStep(Runnable release) {
        try { release.run(); }
        catch (B1Thrown thrown) {
            if (handleUncaught(thrown)) abortDestructors = true;
        } catch (B1Exit exit) {
            exited(exit);
            abortDestructors = true;
        }
    }

    /**
     * An output handler's throw in php_output_end_all at a web request's end. No PHP frame runs then, so
     * zend_call_function's zend_throw_exception_internal reports it at once as the "Uncaught" fatal error
     * (zend_exception_error, no user handler: a 500 when nothing was sent) and bails out of the request's shutdown
     * (no more destructors when bail). Other failures, and any under the CLI, go on as {@link #shutdownFailure}.
     */
    private Throwable outputEndFailure(Throwable failure, Throwable pending, boolean bail) {
        if (!builtins.httpSapi || !(failure instanceof B1Thrown thrown)) return shutdownFailure(failure, pending);
        resetSilence();
        uncaught(thrown);
        if (bail) abortDestructors = true;
        return pending;
    }

    /** PHP unwind_exit terminates PHP callbacks, but never escapes request teardown to its host. */
    Throwable shutdownFailure(Throwable failure, Throwable pending) {
        if (failure instanceof B1Exit exit) {
            exited(exit);
            abortDestructors = true;
            return pending;
        }
        return B1Thrown.chain(this, failure, pending);
    }

    /** Reports an uncaught PHP throwable to the error log/stdout and sets exitStatus 255 (for embedding hosts). */
    public void reportUncaught(B1Thrown thrown) {
        resetSilence();
        uncaught(thrown);
    }

    public void shutdown() {
        Throwable pending = endRequest();
        builtins.close();
        for (B1FiberThread worker : fiberThreads) worker.retire();
        for (B1FiberThread worker : fiberThreads) worker.join();
        idleFibers.clear();
        fiberThreads.clear();
        if (current != null || leaf != null || fastDepth != 0 || frameDepth != 0 || valueSp != 0 || liveDestructibleCount() != 0)
            throw new IllegalStateException("incomplete PHP shutdown");
        B1Thrown.propagate(pending);
    }

    /**
     * php_request_shutdown of the request that ran, up to the executor's end: its destructors while its globals are
     * there (zend_call_destructors), its output buffers (php_output_end_all), then its globals, statics, static
     * variables and constants freed, its cycles collected and what is left destructed. Returns the throw to raise.
     */
    private Throwable endRequest() {
        // php_call_shutdown_functions, then the @ operators exit() left active restore their levels
        Throwable pending = null;
        try { callShutdownFunctions(); } catch (Throwable ex) { pending = shutdownFailure(ex, pending); }
        resetSilence();
        returnRef = false;
        lastArray = null;
        lastKey = null;
        if (smallArrayTop > 0) {
            Arrays.fill(smallArrayPool, 0, smallArrayTop, null);
            smallArrayTop = 0;
        }
        globalSitesOff = true;
        globalVersion++;
        if (!globals.isEmpty() || !destructibles.isEmpty()) {
            try {
                pl.codeloom.php.ir.D17Shutdown.destruct(globals,
                        slot -> !slot.reference() && slot.get() instanceof B1Object obj && obj.uniquelyHeld(),
                        key -> shutdownStep(() -> globals.remove(key).unbind(this)), destructibles, obj -> shutdownStep(() -> obj.destruct(this)));
            } catch (Throwable ex) { abortDestructors = true; pending = shutdownFailure(ex,pending); }
        }
        // php_request_shutdown: zend_call_destructors above, then php_output_end_all while the globals, statics and
        // constants are still there. An object a handler makes and leaves in one of them is never destructed:
        // zend_deactivate frees it with the executor off (EG(active)), so no PHP code runs for it.
        if (!builtins.buffers.isEmpty()) {
            try { B1OutputBuiltins.endAll(this); } catch (Throwable ex) { pending = outputEndFailure(ex, pending, true); }
        }
        pending = B1SessionBuiltins.requestShutdown(this, pending);
        if (!destructibles.isEmpty()) pending = abandonDestructors(pending);
        while (!globals.isEmpty()) {
            B1Ref slot = globals.pollLastEntry().getValue();
            if (slot == null) continue;
            try { slot.unbind(this); } catch (Throwable ex) { pending = shutdownFailure(ex, pending); }
        }
        // the static properties, then the class constants' and constants' values are freed from here on: no site
        // keeps one any longer (a destructor running below resolves each access as the tables it reads say)
        valueSitesOff = true;
        clearValueSites();
        if (!staticProperties.isEmpty()) {
            for (B1Ref slot : staticProperties.values()) {
                try { slot.unbind(this); } catch (Throwable ex) { pending = shutdownFailure(ex,pending); }
            }
            staticProperties.clear();
        }
        pending = dropErrorHandlers(pending);
        pending = builtins.xml.releaseHeld(this, pending);
        if (!pendingStatics.isEmpty()) pendingStatics.clear();
        if (!staticSlots.isEmpty()) staticSlots.clear();
        if (!staticsReady.isEmpty()) staticsReady.clear();
        pending = unwindKept(0, pending);
        pending = classRuntime.release(pending);
        pending = dropStaticVariables(pending);
        if (!unboundStatics.isEmpty()) unboundStatics = new HashMap<>();
        if (!constants.isEmpty()) pending = dropConstants(constants,pending);
        try { builtins.clearFilterInput(this); } catch (Throwable ex) { pending = shutdownFailure(ex, pending); }
        entryFile = null;
        for (int pass = 0; pass < 8; pass++) {
            int before = cycles.rootCount();
            if (before > 0) {
                try { collectCycles(); } catch (Throwable ex) { pending = shutdownFailure(ex, pending); }
            }
            while (!destructibles.isEmpty()) {
                try { destructibles.getFirst().destruct(this); } catch (Throwable ex) { pending = shutdownFailure(ex, pending); }
            }
            int after = cycles.rootCount();
            if (after == 0 || after >= before) break;
        }
        // zend_deactivate frees every object still there (zend_objects_store_free_object_storage, no destructors):
        // a PDO object's free closes its connection, so none outlives the request
        if (openPdoConnectionCount() > 0) builtins.closePdoConnections();
        weakObjects = null;
        if (frameDepth == 0 && valueSp == 0 && valueStack.length > 4096) valueStack = new Object[256];
        return pending instanceof B1Exit ? shutdownFailure(pending, null) : pending;
    }
}
