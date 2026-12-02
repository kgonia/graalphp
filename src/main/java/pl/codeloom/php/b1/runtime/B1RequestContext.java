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
    private final Map<String, B1Callable> functions = new HashMap<>();
    private final Map<String, B1Callable> files = new HashMap<>();
    private final Map<String, ClassDef> classes = new HashMap<>();
    private LinkedHashMap<String, B1Ref> globals = new LinkedHashMap<>();
    final B1CycleCollector cycles = new B1CycleCollector();
    public int gcRootCount() { return cycles.rootCount(); }
    public long collectCycles() { return cycles.collect(this); }

    private Map<String,B1Ref> staticProperties = new LinkedHashMap<>();
    private boolean abortDestructors;
    boolean destructorsAborted() { return abortDestructors; }
    private final LinkedHashSet<B1Object> destructibles = new LinkedHashSet<>();
    /** Freed object handles, reused last-freed first (like php-src's objects_store free list). */
    private long[] freeObjectIds = new long[16];
    private int freeObjectCount;
    private long nextObjectId = 1;
    long acquireObjectId() { return freeObjectCount == 0 ? nextObjectId++ : freeObjectIds[--freeObjectCount]; }
    void releaseObjectId(long id) {
        if (freeObjectCount == freeObjectIds.length) freeObjectIds = Arrays.copyOf(freeObjectIds, freeObjectCount * 2);
        freeObjectIds[freeObjectCount++] = id;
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
    private int leafLine;
    private Object leafA0, leafA1, leafA2;

    /** The current PHP frame (a deferred leaf call gets its frame first). */
    B1Frame frame() {
        if (leaf != null) materializeLeaf();
        return current;
    }
    private void materializeLeaf() {
        B1Callable fn = leaf;
        leaf = null;
        B1Frame f = enterFast(fn, fn.declaredFile, fn.display);
        f.materialized(leafLine, fn.arity(), leafA0, leafA1, leafA2);
        leafA0 = leafA1 = leafA2 = null;
    }
    /** A leaf call's entry. -1: this call takes the ordinary frame path (a frame-based caller's sends, a fiber).
     * Otherwise flags: 1 the caller moved its arguments, 2 the caller discards the result. */
    public int enterLeaf(B1Callable fn) {
        B1Frame caller = current;
        // a caller-less call binding a closure (orphanClosure) takes the frame path, which binds it
        if (leaf != null || currentFiber != null || (caller != null ? caller.hasOutgoing() : orphanClosure != null)) return -1;
        int flags = 0;
        if (moved == fn) { moved = null; flags = 1; }
        if (caller != null) {
            caller.nextClosure = null;
            if (caller.takeDiscard(fn)) flags |= 2;
        }
        leafLine = fn.declaredLine;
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
    final ClassDef generatorClass;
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

    private String exceptionHandler;

    public record Property(String type, boolean isStatic, boolean initialized, Object initial) {}
    public record ClassDef(String name, List<String> props, Map<String, B1Callable> methods, Map<String,Integer> visibility, Map<String,Property> properties, pl.codeloom.php.ir.IrSourceSpan declaration,
                           Set<String> interfaces, boolean allowDynamicProperties, MethodSites sites) {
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
            if (sites == null) sites = new MethodSites(props, visibility, properties);
        }
        /** A method by its folded name and process-wide symbol id. Only found methods are cached. */
        @HotPath
        B1Callable methodAt(B1RequestContext ctx, String lower, int symbol) {
            B1Callable[] table = sites.table;
            if (symbol < table.length) {
                B1Callable fn = table[symbol];
                if (fn != null) return fn;
            }
            return sites.link(methods, lower, symbol);
        }
        boolean magicAccess() { return methods.containsKey("__get") || methods.containsKey("__isset"); }
        @HotPath(lookup = true)
        B1Callable method(B1RequestContext ctx,String lower) { return methods.get(lower); }
    }

    public B1RequestContext(OutputStream output) { this(output,true); }
    public B1RequestContext(OutputStream output,boolean displayErrors) {
        this.displayErrors = displayErrors;
        this.output = output;
        var methods = new HashMap<String, B1Callable>();
        for (String method : List.of("__construct", "getMessage", "getLine", "getPrevious", "getFile", "getCode", "getTrace", "getTraceAsString", "__toString")) {
            methods.put(pl.codeloom.php.ir.AsciiCase.lower(method), new ExceptionMethod(method));
        }
        for (String type : List.of("Exception", "Error", "TypeError", "ArgumentCountError", "ArithmeticError", "DivisionByZeroError", "ValueError", "ParseError", "CompileError", "FiberError", "ClosedGeneratorException", "JsonException",
                "Random\\RandomError", "Random\\BrokenRandomEngineError")) {
            classes.put(pl.codeloom.php.ir.AsciiCase.lower(type), new ClassDef(type,
                    List.of("message", "file", "line", "code", "trace", "previous"), methods));
        }
        classes.put("stdclass", new ClassDef("stdClass", List.of(), Map.of()));
        classes.put("mysqli_sql_exception", B1MysqliBuiltins.exceptionClass(methods));
        generatorClass = B1CoroutineMethod.definition("Generator","current","key","valid","rewind","next","send","throw","getreturn");
        classes.put("generator",generatorClass);
        classes.put("fiber",B1CoroutineMethod.definition("Fiber","__construct","start","resume","throw","getreturn","isstarted",
                "issuspended","isrunning","isterminated","suspend","getcurrent"));
        // the internal classes builtins create (CurlHandle, mysqli, ...), fresh for this request
        B1BuiltinRegistry.installClasses(classes);
        // PHP forbids redeclaring a builtin: the request's function table starts as the registry's
        functions.putAll(B1BuiltinRegistry.table());
    }

    /** The builtin functions this request links (folded names, sorted): {@link B1BuiltinRegistry}'s table, which the
     * constructor installs. A PHP declaration cannot replace one, so the function table's builtins are exactly these. */
    public Set<String> registeredBuiltins() {
        return B1BuiltinRegistry.names();
    }

    // ------------------------------------------------------------------ builtin state

    /** This request's builtin state (the shared core's, the output buffers, error_reporting()). */
    private final B1BuiltinState builtins = new B1BuiltinState(this);
    B1BuiltinState builtins() { return builtins; }
    /** The request's builtin state (the shared core's and B1's own). */
    public B1BuiltinState builtinState() { return builtins; }
    /** The shared builtin core's view of this request. */
    public pl.codeloom.php.core.PhpHost coreHost() { return builtins.host; }

    String exceptionHandler() { return exceptionHandler; }
    void exceptionHandler(String handler) { exceptionHandler = handler; }

    /** The interfaces PHP declares that B1 models (instanceof, interface_exists). */
    static final Set<String> BUILTIN_INTERFACES = Set.of("traversable", "iterator", "iteratoraggregate", "arrayaccess",
            "countable", "stringable", "throwable", "jsonserializable", "unitenum", "backedenum");

    /** Calls a PHP callable as an internal function does (array_map's callback, usort's comparison): the caller's
     * frame is marked internal for the call. Arguments are borrowed; the result is owned. */
    Object callInternal(Object callable, Object[] args) {
        B1Callable fn = callable(callable);
        B1Object self = receiver(callable);
        return callInternal(fn, self, args, callable instanceof B1Closure closure ? closure : null);
    }
    Object callInternal(B1Callable fn, B1Object self, Object[] args) { return callInternal(fn, self, args, null); }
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
    /** Whether the class (folded) implements the interface or is the class (B1 has no inheritance yet). */
    boolean classImplements(String lowerClass, String lowerTarget) {
        if (lowerClass.equals(lowerTarget)) return true;
        if (B1Thrown.throwable(lowerClass)) return B1Thrown.subtype(lowerClass, lowerTarget);
        ClassDef def = findClass(this, lowerClass);
        return def != null && def.interfaces().contains(lowerTarget);
    }
    /** The php-cli defaults (main.c's INI entries, php_cli.c's overrides) of the settings B1 answers ini_get for. */
    private static final Map<String, String> INI_DEFAULTS = iniDefaults();
    private static Map<String, String> iniDefaults() {
        HashMap<String, String> defaults = new HashMap<>();
        defaults.put("display_errors", "1");
        defaults.put("memory_limit", "128M");
        defaults.put("max_execution_time", "0");
        defaults.put("default_charset", "UTF-8");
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


        return Map.copyOf(defaults);
    }
    private Map<String, String> ini;
    /** The settings the request started with beyond php-cli's defaults (a snapshot's ini_set()s), for ini_restore(). */
    private Map<String, String> iniStart = Map.of();
    /** ini_get(): the request's value, false for a setting PHP doesn't have; B1 stops on one it doesn't model. */
    Object iniGet(String name) {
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
        int serialize = B1SerializeBuiltins.iniSetting(this, name, value); // W3-3b serialize: SerializeCore reads them
        if (serialize == 0) return Boolean.FALSE;
        if (serialize > 0) { if (ini == null) ini = new HashMap<>(); ini.put(name, value); return old; }
        // the settings whose change B1 does not need to apply (it enforces no limits and sends no headers)
        if (!Set.of("memory_limit", "max_execution_time", "html_errors", "default_charset", "implicit_flush",
                "max_input_time", "upload_max_filesize", "post_max_size").contains(name))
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

    public Object forward(Object value, Object source, Object offsetValue, Object lengthValue,boolean sliced) {
        // call_user_func_array($f, $args) and call_user_func_array($f, array_slice($args, int, ?int)) over a packed
        // array: the callee reads its arguments from the array's range; no slice is built and the callable is
        // resolved once. Everything else (hashed or named arguments, coercions, errors) takes forwardSlow.
        if (source instanceof B1Array args && args.packed()
                && (!sliced || offsetValue instanceof Long && (lengthValue == null || lengthValue instanceof Long))) {
            int start = 0, count = args.size();
            if (sliced) {
                start = args.sliceStart((Long) offsetValue);
                count = args.sliceLength(start, lengthValue == null ? Long.MAX_VALUE : (Long) lengthValue);
            }
            if (value instanceof B1Bytes name) return function(this, name.symbolKey(), name.symbol(this)).callSlice(this, null, args, start, count);
            if (value instanceof B1Closure closure) {
                frame().nextClosure = closure;
                return closure.body.callSlice(this, closure.self, args, start, count);
            }
            if (value instanceof B1Array pair && pair.size() == 2 && pair.get(1L) instanceof B1Bytes name) {
                // as stored: an object reached through a reference ([&$obj, 'method']) takes forwardSlow
                Object receiver = pair.rawGet(0L);
                if (receiver instanceof B1Object obj)
                    return resolve(obj, name.symbolKey(), name.toString(), name.symbol(this)).callSlice(this, obj, args, start, count);
                if (receiver instanceof B1Bytes) return callable(pair).callSlice(this, null, args, start, count);
            }
        }
        return forwardSlow(value, source, offsetValue, lengthValue, sliced);
    }
    /**
     * call_user_func_array($f, [...]) over an array the call owns (a temporary: ZEND_SEND_ARRAY copies its elements
     * into the callee's frame and frees it). A builtin callee gets them as its own arguments (B1Builtin, moved),
     * the array going first, so a converted object goes at its conversion as in a direct call. Any other callee
     * borrows them from the array, which goes when the call returns.
     */
    public Object forwardOwned(Object value, Object source) {
        B1Builtin builtin = value instanceof B1Bytes name && source instanceof B1Array
                && functions.get(name.symbolKey()) instanceof B1Builtin b ? b : null;
        Object result = null;
        Throwable pending = null;
        if (builtin == null) {
            try { result = forward(value, source, null, null, false); }
            catch (Throwable ex) { pending = ex; }
        } else {
            Object[] args;
            try { args = builtin.namedArguments(this, (B1Array) source, 0, ((B1Array) source).size()); }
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
        if (value instanceof B1Bytes s) return functions.containsKey(s.symbolKey());
        if (value instanceof String s) return functions.containsKey(folded(s));
        if (value instanceof B1Object obj) return obj.method(this,"__invoke") != null;
        if (value instanceof B1Array pair && pair.size() == 2 && pair.get(1L) instanceof B1Bytes name) {
            Object recv = pair.get(0L);
            if (recv instanceof B1Object obj) {
                B1Callable fn = obj.method(this,name.symbolKey());
                return fn != null && callableFromScope(fn);
            }
            if (recv instanceof B1Bytes cls) {
                B1Callable fn = method(cls.symbolKey(),name.symbolKey());
                return fn != null && fn.isStatic && callableFromScope(fn);
            }
        }
        return false;
    }
    public B1Callable callable(Object value) {
        if (value instanceof B1Object obj) return resolve(obj,"__invoke","__invoke");
        if (value instanceof B1Closure closure) return closure.body;
        if (value instanceof B1Bytes name) return function(this, name.symbolKey(), name.symbol(this));
        if (value instanceof String name) return function(this, folded(name));
        if (value instanceof B1Array pair && pair.size() == 2 && pair.get(1L) instanceof B1Bytes name) {
            Object receiver = pair.get(0L);
            if (receiver instanceof B1Object obj) return resolve(obj, name.symbolKey(), name.toString(), name.symbol(this));
            if (receiver instanceof B1Bytes cls) {
                ClassDef def = classAt(cls.symbolKey(), cls.symbol(this));
                B1Callable fn = def == null ? null : def.methodAt(this, name.symbolKey(), name.symbol(this));
                if (fn != null && fn.isStatic) { visible(fn); return fn; }
            }
        }
        throw error("Error", "Value is not callable");
    }
    public B1Object receiver(Object value) {
        if (value instanceof B1Closure closure) return closure.self;
        if (value instanceof B1Object obj) return obj;
        return value instanceof B1Array pair && pair.get(0L) instanceof B1Object obj ? obj : null;
    }
    public B1Object allocateDynamic(Object name) {
        String cls = string(name);
        return allocate(name instanceof B1Bytes bytes ? bytes.symbolKey() : folded(cls), cls);
    }
    public Object eval(Object code,B1Object self,int budget,boolean extended) {
        return pl.codeloom.php.b1.B1Compiler.eval(this, stringBytes(code), new pl.codeloom.php.ir.IrSourceSpan(frame().file, current.line),self,budget,extended);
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
        if (old instanceof B1Object obj && findClass(this,obj.type).interfaces().contains("arrayaccess"))
            throw unsupported("ArrayAccess dimension writes");
        if (old instanceof B1Object) throw error("Error","Cannot use object of type " + typeName(old) + " as array");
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
        if (base instanceof B1Array a && (key instanceof Long || key instanceof B1Bytes)) {
            Object v = a.getOrMissing(key instanceof B1Bytes text ? text.arrayKey() : key);
            if (v != B1Array.MISSING) return v;
        }
        return dimSlow(base, key, quiet);
    }
    private Object dimSlow(Object base, Object key, boolean quiet) {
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
        if (base instanceof B1Object obj && findClass(this,obj.type).interfaces().contains("arrayaccess"))
            throw unsupported("ArrayAccess dimension reads");
        if (!quiet) diagnostic("Warning", "Trying to access array offset on " + typeName(base));
        return null;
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
            if (x.size() != y.size()) return false;
            for (int i = 0; i < x.size(); i++) {
                if (!Objects.equals(x.keyAt(i),y.keyAt(i)) || !identical(x.valueAt(i),y.valueAt(i))) return false;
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
        return identicalTestSlow(a, b);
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

    int order(Object a, Object b) {
        if (a == b && !(a instanceof Double d && d.isNaN())) return 0;
        if (a instanceof Boolean || b instanceof Boolean) return Boolean.compare(truth(a),truth(b));
        if (a == null || b == null) {
            Object other = a == null ? b : a;
            int cmp = other instanceof String || other instanceof B1Bytes ? Integer.signum(stringBytes(other).length)
                    : Boolean.compare(truth(other),false); // zend_compare: null against a number compares as bool
            return a == null ? -cmp : cmp;
        }
        if (a instanceof B1Array x && b instanceof B1Array y) {
            if (x.size() != y.size()) return Integer.compare(x.size(),y.size());
            for (int i = 0; i < x.size(); i++) {
                Object key = x.keyAt(i);
                if (!y.contains(key)) return 1;
                int cmp = order(x.valueAt(i),y.get(key));
                if (cmp != 0) return cmp;
            }
            return 0;
        }
        if (a instanceof B1Array) return 1;
        if (b instanceof B1Array) return -1;
        if (a instanceof pl.codeloom.php.core.PhpResource || b instanceof pl.codeloom.php.core.PhpResource)
            return B1Resources.compare(this, a, b);
        Number x = number(a,false), y = number(b,false);
        if (x instanceof Long && y instanceof Long) return Long.compare(x.longValue(),y.longValue());
        if (x != null && y != null) {
            // ZEND_THREEWAY_COMPARE: NAN is neither smaller, nor equal.
            double d1 = x.doubleValue(), d2 = y.doubleValue();
            return d1 == d2 ? 0 : d1 < d2 ? -1 : 1;
        }
        return Arrays.compareUnsigned(stringBytes(a),stringBytes(b));
    }

    public boolean instanceOf(Object value, String lower) {
        if (value instanceof B1Closure) return lower.equals("closure");
        if (!(value instanceof B1Object obj)) return false;
        if (obj.type.equals(lower)) return true;
        if (B1Thrown.throwable(obj.type)) return B1Thrown.subtype(obj.type,lower) || lower.equals("stringable");
        if (obj instanceof B1Generator) return lower.equals("iterator") || lower.equals("traversable");
        ClassDef def = findClass(this,obj.type);
        return def != null && def.interfaces().contains(lower);
    }

    /** A static call: Class::method() or self::method(). */
    public B1Callable staticMethod(String lowerClass, String lowerMethod, String cls, String method) {
        ClassDef def = findClass(this,lowerClass);
        if (def == null) throw error("Error","Class \"" + cls + "\" not found");
        B1Callable fn = def.method(this,lowerMethod);
        if (fn == null) throw error("Error","Call to undefined method " + def.name() + "::" + method + "()");
        visible(fn);
        return fn;
    }
    /** A non-static method called statically keeps a compatible $this; PHP 8 rejects every other case. */
    public B1Object staticReceiver(B1Callable fn, B1Object self) {
        if (fn.isStatic) return null;
        if (self != null && self.type.equals(fn.scope)) return self;
        throw error("Error","Non-static method " + fn.display + "() cannot be called statically");
    }
    private void visible(B1Callable fn) {
        if (callableFromScope(fn)) return;
        throw error("Error","Call to " + (fn.visibility == 2 ? "protected" : "private") + " method " + fn.display + "() from " + scopeName());
    }
    /** Without inheritance a protected method is callable from its own class only, like a private one. */
    private boolean callableFromScope(B1Callable fn) { return fn.visibility == 1 || fn.scope.equals(scope()); }
    private String scopeName() { return scope() == null ? "global scope" : "scope " + findClass(this,scope()).name(); }

    public Object subtract(Object left, Object right) {
        if (left instanceof Long x && right instanceof Long y) {
            long a = x, b = y, diff = a - b;
            if (((a ^ b) & (a ^ diff)) >= 0) return diff;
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
            default -> throw new IllegalArgumentException(OPERATORS[opcode].name());
        };
    }
    static String describeKey(Object key) {
        return key instanceof String || key instanceof B1Bytes ? "\"" + key + "\"" : String.valueOf(key);
    }

    private Map<String,Object> constants = new HashMap<>();
    private final IdentityHashMap<B1Callable,LinkedHashMap<String,B1Ref>> staticVariables = new IdentityHashMap<>();
    /** Restored function statics ({@link B1Snapshot#staticKey}) whose function has not run in this request yet. */
    private Map<String,Map<String,Object>> unboundStatics = new HashMap<>();
    Map<String,B1Ref> staticVariables(B1Callable fn) {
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
        if (value instanceof B1Object || value instanceof B1Closure) throw unsupported("object constants");
        if (constants.containsKey(name) || pl.codeloom.php.ir.PhpIrLowerer.foldedConstant(name)
                || pl.codeloom.php.core.CoreConstants.value(name) != null) {
            diagnostic("Warning","Constant " + name + " already defined, this will be an error in PHP 9");
            return false;
        }
        if (pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(name)) throw unsupported("define() of a name PHP may define (" + name + ")");
        // the constant owns its value: an array's copy, or a counted resource's reference (its stream stays open)
        Object stored = value instanceof B1Array array
                ? array.constantCopy(this,Collections.newSetFromMap(new IdentityHashMap<>())) : B1Object.retain(value);
        constants.put(name, stored);
        return true;
    }
    /** defined(): a lookup strips one leading backslash, as zend_get_constant_ex does. */
    boolean defined(String name) {
        if (name.startsWith("\\")) name = name.substring(1);
        if (constants.containsKey(name) || pl.codeloom.php.ir.PhpIrLowerer.foldedConstant(name)
                || pl.codeloom.php.core.CoreConstants.value(name) != null) return true;
        if (pl.codeloom.php.ir.PhpIrLowerer.builtinConstant(name)) throw unsupported("defined() of the engine constant " + name);
        return false;
    }
    /** (array) and (float) casts. The result is owned by the caller. */
    public Object convert(Object value, String type) {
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
            throw unsupported("(float) casts of objects");
        }
        if (value instanceof B1Array array) { array.retain(); return array; }
        if (value == null) return new B1Array(0);
        if (value instanceof B1Object || value instanceof B1Closure) throw unsupported("(array) casts of objects");
        return new B1Array(1).append(this,value);
    }
    /** A constant this request defined. PHP's own constants are resolved when lowering, or not at all. */
    public Object constant(String name) {
        Object value = constants.get(name);
        if (value == null && !constants.containsKey(name)) {
            Object engine = engineConstant(name);
            if (engine != null) return engine;
            throw unsupported("the undefined (or engine) constant " + name);
        }
        return value;
    }
    /** A predefined constant of the shared table (CoreConstants) as a B1 value, or null. */
    static Object engineConstant(String name) {
        Object value = pl.codeloom.php.core.CoreConstants.value(name);
        return value instanceof String text ? B1Bytes.ofUtf8(text) : value;
    }
    /** constant(): a user constant, a predefined one, or the Error PHP throws for an undefined name. */
    Object constantByName(String name) {
        if (name.contains("::")) throw unsupported("constant() of a class constant");
        String lookup = name.startsWith("\\") ? name.substring(1) : name;
        Object value = constants.get(lookup);
        if (value != null || constants.containsKey(lookup)) return B1Object.retain(value);
        Object engine = engineConstant(lookup);
        if (engine != null) return engine;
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
    private final Set<String> included = new HashSet<>();
    /** Contexts sharing a cache reuse each other's hidden classes for identical includes and evals. */
    public void shareCode(pl.codeloom.php.b1.B1CodeCache cache) {
        if (ownSymbols != null) throw new IllegalStateException("share the code cache before linking code");
        code = cache;
    }
    private pl.codeloom.php.b1.B1Symbols ownSymbols;
    /** The registry of the symbol ids in this request's linked code: its code cache's, or its own. */
    public pl.codeloom.php.b1.B1Symbols symbols() {
        if (code != null) return code.symbols();
        if (ownSymbols == null) ownSymbols = new pl.codeloom.php.b1.B1Symbols();
        return ownSymbols;
    }
    public pl.codeloom.php.b1.B1CodeCache codeCache() { return code; }
    public boolean markIncluded(String realPath) { return included.add(realPath); }
    public boolean wasIncluded(String realPath) { return included.contains(realPath); }
    public boolean atTopLevel() { return frame() != null && current.isTop(); }
    public Object include(Object path, int kind, int budget) {
        return pl.codeloom.php.b1.B1Compiler.include(this, string(path), kind,
                new pl.codeloom.php.ir.IrSourceSpan(frame().file, current.line), budget);
    }
    /** Runs a linked file body like a CLI script, without the request shutdown. Returns the owned result. */
    public Object execute(B1Callable entry) { return entry.invoke0(this, null); }
    /** Calls a PHP callable from Java as an internal caller (like call_user_func). Returns the owned result. */
    public Object callHost(Object value, Object... args) {
        B1Callable target = callable(value);
        B1Object self = receiver(value);
        B1Frame host = new B1Frame(frame(), "[host]", "{host}", new String[0], 0, false, false);
        host.internalCall = true;
        current = host;
        try {
            if (value instanceof B1Closure closure) host.nextClosure = closure;
            return switch (args.length) {
                case 0 -> target.invoke0(this, self);
                case 1 -> target.invoke1(this, self, args[0]);
                case 2 -> target.invoke2(this, self, args[0], args[1]);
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
            String owner = self.type.equals("exception") ? "Exception" : "Error";
            if (name.equals("__construct")) {
                if (count > 3) throw ctx.error("ArgumentCountError",owner + "::__construct() expects at most 3 arguments, " + count + " given");
                if (previous != null && !(previous instanceof B1Object obj && B1Thrown.throwable(obj.type)))
                    throw ctx.error("TypeError",owner + "::__construct(): Argument #3 ($previous) must be of type ?Throwable, "
                            + ctx.typeName(previous) + " given");
                self.write(ctx,"message",message == null || message == OMITTED ? "" : ctx.string(message));
                if (count > 1 && code != OMITTED) self.write(ctx,"code",code);
                if (count > 2) self.write(ctx,"previous",previous);
                return null;
            }
            if (count != 0) throw ctx.error("ArgumentCountError",owner + "::" + name
                    + "() expects exactly 0 arguments, " + count + " given");
            if (name.equals("getTraceAsString")) return B1Exception.traceString(ctx,(B1Array)self.read("trace"));
            if (name.equals("__toString")) return B1Exception.format(ctx, self);
            return B1Object.retain(self.read(pl.codeloom.php.ir.AsciiCase.lower(name.substring(3))));
        }
    }

    public boolean hasFunction(String lower) { return functions.containsKey(lower); }
    public boolean hasClass(String lower) { return classes.containsKey(lower); }
    public void declareClass(B1Callable entry, int id, String lowerName) {
        ClassDef cls = entry.statementClasses.get(id);
        ClassDef previous = classes.putIfAbsent(lowerName, cls);
        if (previous != null) throw redeclared("class " + cls.name(), previous.declaration(), cls.declaration());
        initializeStatics(lowerName,cls);
    }

    /** Publish a fully linked unit to this request. PHP symbol keys have already been ASCII-folded. */
    public void install(String path, B1Callable entry, Map<String, B1Callable> declarations,
                        Map<String, ClassDef> types) {
        for (String key : declarations.keySet()) {
            if (functions.containsKey(key)) {
                B1Callable old = functions.get(key), next = declarations.get(key);
                throw redeclared("function " + next.display + "()",
                        old.declaredFile == null ? null : new pl.codeloom.php.ir.IrSourceSpan(old.declaredFile,old.declaredLine),
                        new pl.codeloom.php.ir.IrSourceSpan(path,next.declaredLine));
            }
        }
        classes.putAll(types);
        types.forEach(this::initializeStatics);
        functions.putAll(declarations);
        files.put(path, entry);
    }
    private pl.codeloom.php.ir.PhpCompileFatal redeclared(String name,pl.codeloom.php.ir.IrSourceSpan previous,
                                                           pl.codeloom.php.ir.IrSourceSpan at) {
        B1Array trace = B1Exception.trace(this,frame());
        try {
            String message = "Cannot redeclare " + name + (previous == null ? "" : " (previously declared in " +
                    previous.file() + ":" + previous.line() + ")");
            return new pl.codeloom.php.ir.PhpCompileFatal(message,at,B1Exception.traceString(this,trace));
        } finally { trace.release(this); }
    }
    public B1Callable file(String path) { return files.get(path); }
    /** Resolved direct-call targets by process-wide symbol id. A function, once declared, stays for the request. */
    private B1Callable[] functionSites = new B1Callable[256];
    @HotPath
    public static B1Callable function(B1RequestContext ctx, String lower, int symbol) {
        B1Callable[] sites = ctx.functionSites;
        if (symbol < sites.length) {
            B1Callable fn = sites[symbol];
            if (fn != null) return fn;
        }
        return ctx.linkFunction(lower, symbol);
    }
    private B1Callable linkFunction(String lower, int symbol) {
        B1Callable fn = function(this, lower);
        if (symbol >= functionSites.length) functionSites = Arrays.copyOf(functionSites, Math.max(symbol + 1, functionSites.length * 2));
        functionSites[symbol] = fn;
        return fn;
    }
    @HotPath(lookup = true)
    public static B1Callable function(B1RequestContext ctx, String lower) {
        var fn = ctx.functions.get(lower);
        if (fn == null) throw ctx.error("Error","Call to undefined function " + lower + "()");
        return fn;
    }
    @HotPath(lookup = true)
    private static ClassDef findClass(B1RequestContext ctx, String lower) { return ctx.classes.get(lower); }
    /** Declared classes by symbol id: a class, once declared, stays for the request. */
    private ClassDef[] classSites = new ClassDef[64];
    ClassDef classAt(String lower, int symbol) {
        if (symbol < classSites.length) {
            ClassDef def = classSites[symbol];
            if (def != null) return def;
        }
        ClassDef def = findClass(this, lower);
        if (def == null) return null;
        if (symbol >= classSites.length) classSites = Arrays.copyOf(classSites, Math.max(symbol + 1, classSites.length * 2));
        return classSites[symbol] = def;
    }
    public B1Callable method(String lowerClass,String lowerMethod) {
        ClassDef def = findClass(this,lowerClass);
        return def == null ? null : def.method(this,lowerMethod);
    }
    /** A class's resolved methods by symbol id. Class definitions are shared by contexts; the table only caches the
     * immutable method map, and a racing reader that misses a slot falls back to the map. */
    public static final class MethodSites {
        volatile B1Callable[] table = new B1Callable[0];
        /** The instance property layout: declared names (interned), their array keys, declarations, visibility. */
        final String[] names;
        final B1Bytes[] keys;
        final Property[] declarations;
        final int[] visibility;
        final HashMap<String,Integer> index = new HashMap<>();
        /** The initial slots of a new instance when every declared property is untyped, initialized and holds an
         * uncounted value (scalar or frozen literal array): a new object then clones them. Null otherwise. */
        final Object[] plainDefaults;
        private static Object[] plainDefaults(Property[] declarations) {
            Object[] values = new Object[declarations.length];
            for (int i = 0; i < declarations.length; i++) {
                Property p = declarations[i];
                if (p == null || p.type() != null || !p.initialized()) return null;
                Object v = p.initial();
                if (!(v == null || v instanceof Long || v instanceof B1Bytes || v instanceof Boolean || v instanceof Double
                        || v instanceof B1Array a && a.frozen())) return null;
                values[i] = v;
            }
            return values;
        }
        /** No two declared slots share a name (get_object_vars can skip the key lookups). */
        final boolean distinctNames;
        /** Declared slot by property-name symbol: 0 unknown, 1 not declared, slot + 2. */
        private volatile int[] slotTable = new int[0];
        int slotAt(String name, int symbol) {
            int[] table = slotTable;
            if (symbol < table.length) {
                int entry = table[symbol];
                if (entry != 0) return entry - 2;
            }
            return linkSlot(name, symbol);
        }
        private synchronized int linkSlot(String name, int symbol) {
            Integer i = index.get(name);
            int slot = i == null ? -1 : i;
            int[] current = slotTable;
            int[] next = symbol < current.length ? current.clone() : Arrays.copyOf(current, Math.max(symbol + 1, current.length * 2));
            next[symbol] = slot + 2;
            slotTable = next;
            return slot;
        }
        MethodSites(List<String> props, Map<String,Integer> visibilities, Map<String,Property> properties) {
            this(props, visibilities, properties, java.util.function.UnaryOperator.identity());
        }
        /** A layout whose property-name keys come from {@code intern} (the compiler's literal strings). */
        public MethodSites(List<String> props, Map<String,Integer> visibilities, Map<String,Property> properties,
                           java.util.function.UnaryOperator<B1Bytes> intern) {
            int n = props.size();
            names = new String[n]; keys = new B1Bytes[n]; declarations = new Property[n]; visibility = new int[n];
            for (int i = 0; i < n; i++) {
                String name = props.get(i).intern();
                names[i] = name;
                keys[i] = intern.apply(B1Bytes.ofUtf8(name));
                declarations[i] = properties.get(name);
                visibility[i] = visibilities.getOrDefault(name, 1);
                index.put(name, i);
            }
            distinctNames = index.size() == n;
            plainDefaults = plainDefaults(declarations);
            byteSlots = new int[Math.max(4, Integer.highestOneBit(Math.max(1, n) * 2) * 2)];
            for (int i = 0; i < n; i++) {
                int mask = byteSlots.length - 1, s = keys[i].hashCode() & mask;
                while (byteSlots[s] != 0) s = (s + 1) & mask;
                byteSlots[s] = i + 1;
            }
        }
        /** Declared slot of a property name given as bytes ($obj->$name): built once, never written after. */
        private final int[] byteSlots;
        int slotOf(B1Bytes name) {
            int mask = byteSlots.length - 1;
            for (int s = name.hashCode() & mask;; s = (s + 1) & mask) {
                int e = byteSlots[s];
                if (e == 0) return -1;
                B1Bytes key = keys[e - 1];
                if (key == name || key.equals(name)) return e - 1;
            }
        }
        synchronized B1Callable link(Map<String,B1Callable> methods, String lower, int symbol) {
            B1Callable fn = methods.get(lower);
            if (fn == null) return null;
            B1Callable[] current = table;
            B1Callable[] next = symbol < current.length ? current.clone() : Arrays.copyOf(current, Math.max(symbol + 1, current.length * 2));
            next[symbol] = fn;
            table = next;
            return fn;
        }
    }
    public B1Callable resolve(B1Object recv, String lowerName, String name, int symbol) {
        var target = recv.definition().methodAt(this, lowerName, symbol);
        if (target == null) throw recv.undefinedMethod(this, name);
        if (target.visibility != 1) visible(target);
        return target;
    }
    public B1Callable resolve(B1Object recv, String lowerName, String name) {
        var target = recv.method(this,lowerName);
        if (target == null) throw recv.undefinedMethod(this, name);
        if (target.visibility != 1) visible(target);
        return target;
    }
    /** zend_std_get_constructor: a non-public constructor is callable from its own class only. */
    public B1Callable constructor(B1Object recv) {
        B1Callable ctor = recv.method(this,"__construct");
        if (ctor != null && !callableFromScope(ctor))
            throw error("Error","Call to " + (ctor.visibility == 2 ? "protected" : "private") + " " + ctor.display + "() from " + scopeName());
        return ctor;
    }

    public B1Object allocate(String lower, String name) {
        var cls = findClass(this, lower);
        if (cls == null) throw error("Error", "Class \"" + name + "\" not found");
        if (lower.equals("fiber")) return track(new B1Fiber(this,cls));
        if (lower.equals("generator")) throw error("Error","The \"Generator\" class is reserved for internal use and cannot be manually instantiated");
        var obj = new B1Object(this,acquireObjectId(), lower, cls);
        if (cls.methods.containsKey("__destruct")) destructibles.add(obj);
        if (B1Thrown.throwable(lower)) {
            B1Frame at = frame();
            obj.write(this, "line", at == null ? 0L : (long) at.line);
            obj.write(this, "file", at == null ? "" : at.file);
            obj.write(this, "code", 0L);
            B1Array trace = B1Exception.trace(this,at);
            obj.write(this, "trace",trace);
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

    /** Fast frames outside fibers are strictly nested: the request reuses one frame per depth (grown on demand,
     * bounded by the deepest fast call stack of this request). */
    private B1Frame[] fastFrames = new B1Frame[32];
    private int fastDepth;
    /** A fast frame: CVs and temporaries live in the generated method. */
    public B1Frame enterFast(B1Callable fn, String file, String name) {
        // First: reading the caller can build a deferred leaf call's frame, which takes the pool slot below ours.
        B1Frame caller = frame();
        B1Frame[] pool = fastFrames;
        int depth = fastDepth;
        if (depth == pool.length) pool = fastFrames = java.util.Arrays.copyOf(pool, depth * 2);
        B1Frame f = pool[depth];
        if (f == null) f = pool[depth] = B1Frame.pooled();
        fastDepth = depth + 1;
        f.reenter(caller, file, name, fn);
        if (caller != null) {
            f.closure = caller.nextClosure;
            caller.nextClosure = null;
        } else if (currentFiber != null) f.closure = currentFiber.entryClosure();
        else if (orphanClosure != null) { f.closure = orphanClosure; orphanClosure = null; }
        current = f;
        return f;
    }
    public B1Frame enter(B1Callable fn, String file, String name, int temps, boolean top) {
        if (top && !fn.evalBody) for (String var : fn.locals) globals.putIfAbsent(var, null);
        B1Frame frame = new B1Frame(frame(), file, fn.evalBody ? "eval" : name, fn.locals, temps, top, fn.evalBody);
        current = frame;
        frame.strictTypes = fn.strictTypes;
        frame.staticCall = fn.isStatic;
        frame.scope = fn.evalBody && frame.caller != null ? frame.caller.scope : fn.scope;
        if (frame.caller != null) {
            frame.closure = frame.caller.nextClosure;
            frame.caller.nextClosure = null;
            if (fn.evalBody) frame.attachEval(this, frame.caller);
        }
        if (frame.caller == null && currentFiber != null) frame.closure = currentFiber.entryClosure();
        else if (frame.caller == null && orphanClosure != null) { frame.closure = orphanClosure; orphanClosure = null; }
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
    long globalVersion;
    B1Ref bindGlobal(String name,B1Ref slot) { globalVersion++; return globals.put(name,slot); }
    B1Ref removeGlobal(String name) { globalVersion++; return globals.remove(name); }
    B1Ref global(String name) { return globals.computeIfAbsent(name, unused -> new B1Ref()); }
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
    public B1Ref findGlobal(String name) { return globals.get(name); }

    private void initializeStatics(String owner,ClassDef cls) {
        initializeStatics(staticProperties,owner,cls);
    }

    private void initializeStatics(Map<String,B1Ref> slots,String owner,ClassDef cls) {
        cls.properties().forEach((name,p) -> {
            if (p.isStatic()) {
                String key = owner + "::$" + name;
                B1Ref slot = slots.computeIfAbsent(key,k -> new B1Ref());
                slot.declare(this,cls.name(),name,p);
            }
        });
    }
    public B1Ref staticProperty(String owner,String name) {
        var cls = findClass(this,owner);
        if (cls == null) throw error("Error","Class \"" + owner + "\" not found");
        if (cls.visibility().containsKey(name) && !owner.equals(scope()))
            throw error("Error","Cannot access " + (cls.visibility().get(name) == 2 ? "protected" : "private")
                    + " property " + cls.name() + "::$" + name);
        var slot = staticProperties.get(owner + "::$" + name);
        Property declaration = cls.properties().get(name);
        if (slot == null || declaration == null || !declaration.isStatic()) throw error("Error","Access to undeclared static property " + cls.name() + "::$" + name);
        return slot;
    }

    /**
     * Copy initialized data into an immutable image, rejecting objects and PHP aliases, with what the script set
     * in the builtins (error_reporting(), the timezone, ini_set(), ...; no output buffer may be open).
     */
    public B1Snapshot freezePureData() {
        Map<String,String> iniValues = ini == null ? Map.of() : Map.copyOf(ini);
        B1Snapshot.Settings settings = new B1Snapshot.Settings(builtins.baseline(), iniValues, exceptionHandler);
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
        if (current != null || leaf != null) throw new IllegalStateException("Cannot restore during PHP execution");
        Throwable pending = endRequest();
        abortDestructors = false;
        globalSitesOff = false;
        LinkedHashMap<String,B1Ref> nextGlobals = new LinkedHashMap<>();
        LinkedHashMap<String,B1Ref> nextStatics = new LinkedHashMap<>();
        classes.forEach((name,cls) -> initializeStatics(nextStatics,name,cls));
        snapshot.restore(this,nextGlobals,nextStatics);
        globals = nextGlobals;
        globalVersion++;
        staticProperties = nextStatics;
        unboundStatics = new HashMap<>(snapshot.staticVariables());
        constants = new HashMap<>(snapshot.constants());
        included.clear();
        included.addAll(snapshot.included());
        B1Snapshot.Settings settings = snapshot.settings();
        builtins.restore(settings.builtins());
        ini = settings.ini().isEmpty() ? null : new HashMap<>(settings.ini());
        iniStart = settings.ini();
        exceptionHandler = settings.exceptionHandler();
        outputStarted = false;
        B1Thrown.propagate(pending);
    }
    boolean strict() {
        if (leaf != null) return leaf.strictTypes;
        return current != null && !current.internalCall && current.strictTypes;
    }

    String scope() {
        if (leaf != null) return leaf.scope;
        return current == null ? null : current.scope;
    }

    public void echo(Object value) {
        byte[] bytes = stringBytes(value);
        if (!builtins.buffers.isEmpty()) { B1OutputBuiltins.buffer(this, bytes); return; }
        write(bytes);
    }
    /** Bytes for the SAPI (past every output buffer). */
    void write(byte[] bytes) {
        if (bytes.length != 0) outputStarted = true;
        try { output.write(bytes); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }
    private boolean outputStarted;
    /** headers_sent() under php-cli: output has reached the SAPI. */
    boolean outputStarted() { return outputStarted; }
    public B1Thrown compileError(String type,byte[] message,String file,int line) {
        B1Thrown result = error(type,"");
        result.exception.write(this,"message",B1Bytes.of(message));
        result.exception.write(this,"file",file);
        result.exception.write(this,"line",(long)line);
        return result;
    }
    B1Thrown error(String type, String message) {
        var obj = allocate(pl.codeloom.php.ir.AsciiCase.lower(type), type);
        obj.constructing = false;
        obj.write(this, "message", message);
        var thrown = new B1Thrown(obj);
        B1Object.release(this, obj);
        return thrown;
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

    void diagnostic(String level, String message) {
        B1Frame at = frame();
        // php_error_cb records every error for error_get_last(), shown or not
        builtins.lastErrorLevel = level;
        builtins.lastErrorMessage = message;
        builtins.lastErrorFile = at == null ? "Unknown" : at.file;
        builtins.lastErrorLine = at == null ? 0 : at.line;
        if (!displayErrors || (builtins.errorReporting & ErrorLevels.ofLabel(level)) == 0) return;
        // no PHP code runs (the request's shutdown, a restore): php_error_cb's "Unknown" and line 0
        echo("\n" + level + ": " + message + " in " + (at == null ? "Unknown" : at.file) + " on line "
                + (at == null ? 0 : at.line) + "\n");
    }

    /** isset/?? on $recv->name at a call site. */
    public static Object quietProperty(Object receiver,B1RequestContext ctx,String name,int symbol) {
        if (receiver instanceof B1Object obj) {
            Object visible = obj.quietAt(ctx, name, symbol);
            if (visible != B1Array.MISSING) return visible;
        }
        return quietProperty(receiver, ctx, name);
    }
    /** $recv->name at a call site. */
    public static Object readProperty(Object receiver, B1RequestContext ctx, String name, int symbol) {
        if (receiver instanceof B1Object obj) {
            Object visible = obj.readAt(ctx, name, symbol);
            if (visible != B1Array.MISSING) return visible;
        }
        return readPropertySlow(receiver, ctx, name);
    }
    public static Object quietProperty(Object receiver,B1RequestContext ctx,String name) {
        if (receiver instanceof B1Object obj && !(obj.has(name) && obj.accessible(ctx,name)) && obj.magicAccess())
            throw ctx.unsupported("__isset/__get dispatch");
        return receiver instanceof B1Object obj && obj.has(name) && obj.accessible(ctx,name) ? obj.read(name) : null;
    }
    public static Object readProperty(Object receiver, B1RequestContext ctx, String name) {
        if (receiver instanceof B1Object obj) {
            Object visible = obj.readVisible(ctx, name);
            if (visible != B1Array.MISSING) return visible;
        }
        return readPropertySlow(receiver, ctx, name);
    }
    private static Object readPropertySlow(Object receiver, B1RequestContext ctx, String name) {
        if (receiver instanceof B1Object obj) {
            if (!(obj.has(name) && obj.accessible(ctx,name)) && obj.magicAccess()) throw ctx.unsupported("__get dispatch");
            if (obj.has(name)) return obj.property(ctx,name).readProperty(ctx);
            ctx.diagnostic("Warning", "Undefined property: " + ctx.typeName(obj) + "::$" + name);
        } else ctx.diagnostic("Warning", "Attempt to read property \"" + name + "\" on " + ctx.typeName(receiver));
        return null;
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
        if (left instanceof B1Bytes l && right instanceof B1Bytes r) return B1Bytes.concat(l,r);
        return B1Bytes.concat(stringBytes(left),stringBytes(right));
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
        if (value instanceof B1Array a) return a.size() == 0 ? 0L : 1L;
        if (value instanceof pl.codeloom.php.core.PhpResource r) return (long) r.getId();
        if (value instanceof B1Object || value instanceof B1Closure) {
            // curl_cast_object: (int) of a CurlHandle or CurlMultiHandle is its object id
            if (value instanceof B1InternalObject obj && B1CurlBuiltins.castsToId(obj)) return obj.id;
            diagnostic("Warning","Object of class " + typeName(value) + " could not be converted to int");
            return 1L;
        }
        Number n = value instanceof B1Bytes || value instanceof String
                ? pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(value),true) : number(value,true);
        if (n instanceof Double d) {
            if (value instanceof Double) return floatToLong(d);
            if (!Double.isFinite(d)) return 0L;
        }
        return n == null ? 0L : n.longValue();
    }
    public Object multiply(Object left,Object right) {
        if (left instanceof Long x && right instanceof Long y) {
            long a = x, b = y, hi = Math.multiplyHigh(a, b), lo = a * b;
            if ((hi == 0 && lo >= 0) || (hi == -1 && lo < 0)) return lo;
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
        if (a instanceof Long x && b instanceof Long y && y != 0 && y != -1) return x % y;
        return modSlow(a, b);
    }
    private Object modSlow(Object a,Object b) {
        long left = modOperand(a,a,b), divisor = modOperand(b,a,b);
        if (divisor == 0) throw error("DivisionByZeroError","Modulo by zero");
        return left % divisor;
    }
    public Object add(Object left, Object right) {
        if (left instanceof Long x && right instanceof Long y) {
            long a = x, b = y, sum = a + b;
            if (((a ^ sum) & (b ^ sum)) >= 0) return sum;
        } else if (left instanceof Double x && right instanceof Double y) return x + y;
        return addSlow(left, right);
    }
    private Object addSlow(Object left, Object right) {
        Number a = number(left, true), b = number(right, true);
        if (a == null || b == null) throw error("TypeError", "Unsupported operand types: " + typeName(left) + " + " + typeName(right));
        if (a instanceof Long && b instanceof Long) {
            try { return Math.addExact(a.longValue(), b.longValue()); } catch (ArithmeticException overflow) { }
        }
        return a.doubleValue() + b.doubleValue();
    }

    private void handleUncaught(B1Thrown thrown) {
        String installed = exceptionHandler;
        if (installed == null) throw thrown;
        exceptionHandler = null;
        try {
            var handler = function(this, pl.codeloom.php.ir.AsciiCase.lower(installed));
            B1Object.release(this, handler.invoke1(this, null, thrown.exception));
            if (exceptionHandler == null) exceptionHandler = installed;
        } finally { B1Object.release(this, thrown.exception); }
    }

    public void runScript(B1Callable entry) {
        try { B1Object.release(this, entry.invoke0(this, null)); }
        catch (B1Thrown thrown) { handleUncaught(thrown); }
        finally { shutdown(); }
    }

    private void shutdownStep(Runnable release) {
        try { release.run(); }
        catch (B1Thrown thrown) { handleUncaught(thrown); }
    }

    public void shutdown() {
        Throwable pending = endRequest();
        builtins.close();
        for (B1FiberThread worker : fiberThreads) worker.retire();
        for (B1FiberThread worker : fiberThreads) worker.join();
        idleFibers.clear();
        fiberThreads.clear();
        if (current != null || leaf != null || fastDepth != 0 || liveDestructibleCount() != 0) throw new IllegalStateException("incomplete PHP shutdown");
        B1Thrown.propagate(pending);
    }

    /**
     * php_request_shutdown of the request that ran, up to the executor's end: its destructors while its globals are
     * there (zend_call_destructors), its output buffers (php_output_end_all), then its globals, statics, static
     * variables and constants freed, its cycles collected and what is left destructed. Returns the throw to raise.
     */
    private Throwable endRequest() {
        globalSitesOff = true;
        globalVersion++;
        Throwable pending = null;
        try {
            pl.codeloom.php.ir.D17Shutdown.destruct(globals,
                    slot -> !slot.reference() && slot.get() instanceof B1Object obj && obj.uniquelyHeld(),
                    key -> shutdownStep(() -> globals.remove(key).unbind(this)), destructibles, obj -> shutdownStep(() -> obj.destruct(this)));
        } catch (Throwable ex) { abortDestructors = true; pending = ex; }
        // php_request_shutdown: zend_call_destructors above, then php_output_end_all while the globals, statics and
        // constants are still there. An object a handler makes and leaves in one of them is never destructed:
        // zend_deactivate frees it with the executor off (EG(active)), so no PHP code runs for it.
        try { B1OutputBuiltins.endAll(this); } catch (Throwable ex) { pending = B1Thrown.chain(this,ex,pending); }
        pending = abandonDestructors(pending);
        while (!globals.isEmpty()) {
            B1Ref slot = globals.pollLastEntry().getValue();
            if (slot == null) continue;
            try { slot.unbind(this); } catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
        }
        for (B1Ref slot : staticProperties.values()) {
            try { slot.unbind(this); } catch (Throwable ex) { pending = B1Thrown.chain(this,ex,pending); }
        }
        staticProperties.clear();
        pending = dropStaticVariables(pending);
        unboundStatics = new HashMap<>();
        pending = dropConstants(constants,pending);
        try { collectCycles(); } catch (Throwable ex) { pending = B1Thrown.chain(this,ex,pending); }
        while (!destructibles.isEmpty()) {
            try { destructibles.getFirst().destruct(this); } catch (Throwable ex) { pending = B1Thrown.chain(this, ex, pending); }
        }
        return pending;
    }
}
