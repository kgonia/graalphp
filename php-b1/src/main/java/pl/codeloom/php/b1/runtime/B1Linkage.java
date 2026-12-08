package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrSourceSpan;
import pl.codeloom.php.ir.IrUnit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What linking a class decided (php-src's zend_do_link_class): its parent, kind, every class and interface it is an
 * instance of, its constants, the magic hooks it has and the deprecations its declaration reports. Immutable; a
 * linked {@link B1RequestContext.ClassDef} is shared by the requests that link the same declarations.
 */
public final class B1Linkage {
    public static final int ABSTRACT = 1, FINAL = 2, INTERFACE = 4, TRAIT = 8, READONLY = 16, ENUM = 32;
    /** Precomputed builtin-kind bits so allocation, SPL and DateTime checks take one AND instead of scanning ancestors. */
    static final int KIND_SPL = 1, KIND_DATETIME_IFACE = 2, KIND_DATETIME = 4, KIND_DATETIME_IMMUTABLE = 8,
            KIND_DATETIMEZONE = 16, KIND_DATEINTERVAL = 32, KIND_DATEPERIOD = 64, KIND_INTERNAL_ITERATOR = 128,
            KIND_DATE_STATE = KIND_DATETIME_IFACE | KIND_DATETIMEZONE | KIND_DATEINTERVAL | KIND_DATEPERIOD | KIND_INTERNAL_ITERATOR;
    /** The magic hooks and the interfaces the engine calls (php-src's ce->__get, ce->get_iterator, ...): one test of
     * {@link #magic} guards each, so classes without them pay nothing on the paths they hook. */
    public static final int MAGIC_GET = 1, MAGIC_SET = 2, MAGIC_ISSET = 4, MAGIC_UNSET = 8, MAGIC_CALL = 16,
            MAGIC_CALL_STATIC = 32, MAGIC_INVOKE = 64, MAGIC_CLONE = 128, MAGIC_TO_STRING = 256, MAGIC_DESTRUCT = 512,
            ARRAY_ACCESS = 1024, ITERATOR = 2048, AGGREGATE = 4096, COUNTABLE = 8192;

    /** A slot of an instance layout (see B1RequestContext.MethodSites). */
    public record Slot(String name, int visibility, String owner, String ownerName, String root,
                       B1RequestContext.Property declaration, boolean changed) {}


    /** A class constant: its value once known (a literal's at link time), else the expression to evaluate in the
     * declaring class's scope. closureFunctions: when a trait constant carries its declaring unit's function table
     * for constClosure lookups across compilation units (null when the owner's own unitFunctions suffice). */
    public record ConstDef(String name, String owner, String ownerName, int visibility, boolean isFinal, Object value,
                           IrUnit.Expr expr, String type, java.util.List<B1Callable> closureFunctions) {
        public ConstDef(String name, String owner, String ownerName, int visibility, boolean isFinal, Object value,
                        IrUnit.Expr expr, String type) { this(name, owner, ownerName, visibility, isFinal, value, expr, type, null); }
        public ConstDef(String name, String owner, String ownerName, int visibility, boolean isFinal, Object value,
                        IrUnit.Expr expr) { this(name, owner, ownerName, visibility, isFinal, value, expr, null, null); }
        public boolean evaluated() { return value != UNEVALUATED && value != ENUM_CASE; }
        public boolean isEnumCase() { return value == ENUM_CASE; }
    }
    /** A constant whose expression a request evaluates on first use. */
    public static final Object UNEVALUATED = new Object() {
        @Override public String toString() { return "UNEVALUATED"; }
    };
    /** Sentinel ConstDef.value marking an enum case constant (resolved via B1ClassRuntime.enumCase). */
    public static final Object ENUM_CASE = new Object() {
        @Override public String toString() { return "ENUM_CASE"; }
    };
    /** An enum case definition carried on B1ClassDecl / B1Linkage. */
    public record EnumCaseDef(String name, Object value, IrUnit.Expr expr, List<IrUnit.Attribute> attributes) {
        public EnumCaseDef {
            attributes = List.copyOf(attributes);
        }
        public boolean evaluated() { return value != UNEVALUATED; }
    }

    /** A property default that is a constant expression, evaluated per request in the scope of {@code owner}. */
    public record Deferred(IrUnit.Expr expr, String owner) {}

    /** An abstract method still to implement: its declaring class, declared name and signature. */
    public record Abstract(String ownerName, String name, int flags, List<IrUnit.Param> params, String returnType) {}

    /** A diagnostic linking reports each time the class is declared (a tentative return type's deprecation). */
    public record Diagnostic(String level, String message, IrSourceSpan at) {}

    final B1RequestContext.ClassDef parent;
    /** The parent's folded name, for a builtin class whose parent definition is another request's. */
    final String parentLower;
    final int flags;
    final String lower;
    final Set<String> ancestors;
    /** Open-addressed power-of-two table of interned ancestor folded names for O(1) instanceof / isA. */
    private final String[] ancestorTable;
    /** Every implemented interface's declared name, in php-src's ce->interfaces order. */
    final List<String> interfaceNames;
    /** The traits the class uses directly, by declared name. */
    final List<String> traitNames;
    final Map<String, ConstDef> constants;
    /** Open-addressed power-of-two constant table (interned keys), null when the class declares/inherits none. */
    private final String[] constKeys;
    private final ConstDef[] constDefs;
    final int magic;
    final int kindFlags;
    final boolean throwable;
    /** Whether this class (or an ancestor) uses the internal object layout (XML, SPL, PDO, or Reflection). */
    final boolean internalObject;
    /** Plain concrete class: no abstract/interface/trait/enum, no __destruct, ordinary object layout. */
    final boolean fastNew;
    /** Lazily built frozen B1Arrays for class_implements(), class_parents(), class_uses() (shared read-only across workers). */
    private volatile B1Array cachedImplements;
    private volatile B1Array cachedParents;
    private volatile B1Array cachedUses;
    /** Method names as declared (folded name -> name), in php-src's function table order. */
    final Map<String, String> methodNames;
    final Map<String, Abstract> abstracts;
    final List<Diagnostic> diagnostics;
    /** Whether a constant or property default needs a request to evaluate it. */
    final boolean deferred;
    /** The methods' signatures (own, inherited and trait methods) for the inheritance checks, by folded name. */
    Map<String, String> prototypes = Map.of();
    Map<String, B1ClassDecl.Sig> signatures = Map.of();
    /** Own and composed trait properties' attributes by property name (for trait composition #[\Override] checks). */
    Map<String, List<IrUnit.Attribute>> propertyAttributes = Map.of();
    /** The declaration linked into this class (null: a builtin class). */
    Map<String, List<IrUnit.Attribute>> constantAttributes = Map.of();
    Set<String> promoted = Set.of();
    List<String> ownProperties = List.of();
    B1ClassDecl decl;
    /** For an enum: "int", "string", or null (unit enum). */
    String backingType;
    /** For an enum: its declared cases in declaration order. */
    List<EnumCaseDef> enumCases = List.of();
    /** Precomputed own static properties (null when the class declares none) for O(1) initializeStatics. */
    String[] ownStaticNames;
    String[] ownStaticKeys;
    B1RequestContext.Property[] ownStaticProps;
    /** Immutable UTF-8 bytes of the class's declared name (set once when ClassDef is constructed). */
    B1Bytes nameBytes;

    void initNameBytes(String name) {
        if (nameBytes == null) nameBytes = B1Bytes.ofUtf8(name);
    }

    void initOwnStatics(Map<String, B1RequestContext.Property> properties) {
        if (properties.isEmpty()) return;
        int count = 0;
        for (B1RequestContext.Property p : properties.values()) {
            if (p.isStatic() && (p.owner() == null || p.owner().equals(lower))) count++;
        }
        if (count == 0) return;
        String[] names = new String[count];
        String[] keys = new String[count];
        B1RequestContext.Property[] props = new B1RequestContext.Property[count];
        int i = 0;
        for (Map.Entry<String, B1RequestContext.Property> e : properties.entrySet()) {
            B1RequestContext.Property p = e.getValue();
            if (p.isStatic() && (p.owner() == null || p.owner().equals(lower))) {
                names[i] = e.getKey();
                keys[i] = lower + "::$" + e.getKey();
                props[i] = p;
                i++;
            }
        }
        ownStaticNames = names;
        ownStaticKeys = keys;
        ownStaticProps = props;
    }

    B1Linkage(B1RequestContext.ClassDef parent, String parentLower, int flags, String lower, Set<String> ancestors,
              List<String> interfaceNames, List<String> traitNames, Map<String, ConstDef> constants, int magic,
              boolean throwable, Map<String, String> methodNames, Map<String, Abstract> abstracts,
              List<Diagnostic> diagnostics, boolean deferred) {
        this.parent = parent;
        this.parentLower = parentLower;
        this.flags = flags;
        this.lower = lower.intern();
        this.ancestors = Set.copyOf(ancestors);
        int an = this.ancestors.size();
        int acap = Math.max(4, Integer.highestOneBit(Math.max(1, an) * 2) * 2);
        String[] atab = new String[acap];
        int amask = acap - 1;
        for (String a : this.ancestors) {
            String interned = a.intern();
            int s = interned.hashCode() & amask;
            while (atab[s] != null) s = (s + 1) & amask;
            atab[s] = interned;
        }
        this.ancestorTable = atab;
        this.interfaceNames = List.copyOf(interfaceNames);
        this.traitNames = List.copyOf(traitNames);
        this.constants = Collections.unmodifiableMap(new LinkedHashMap<>(constants));
        int cn = this.constants.size();
        if (cn == 0) {
            this.constKeys = null;
            this.constDefs = null;
        } else {
            int ccap = Math.max(4, Integer.highestOneBit(cn * 2) * 2);
            String[] cks = new String[ccap];
            ConstDef[] cds = new ConstDef[ccap];
            int cmask = ccap - 1;
            for (Map.Entry<String, ConstDef> e : this.constants.entrySet()) {
                String k = e.getKey().intern();
                int s = k.hashCode() & cmask;
                while (cks[s] != null) s = (s + 1) & cmask;
                cks[s] = k;
                cds[s] = e.getValue();
            }
            this.constKeys = cks;
            this.constDefs = cds;
        }
        this.magic = magic;
        int kinds = 0;
        if (isSplAncestors(ancestors)) kinds |= KIND_SPL;
        if (hasAncestorInterned("datetimeinterface")) kinds |= KIND_DATETIME_IFACE;
        if (hasAncestorInterned("datetime")) kinds |= KIND_DATETIME;
        if (hasAncestorInterned("datetimeimmutable")) kinds |= KIND_DATETIME_IMMUTABLE;
        if (hasAncestorInterned("datetimezone")) kinds |= KIND_DATETIMEZONE;
        if (hasAncestorInterned("dateinterval")) kinds |= KIND_DATEINTERVAL;
        if (hasAncestorInterned("dateperiod")) kinds |= KIND_DATEPERIOD;
        if (this.lower == "internaliterator") kinds |= KIND_INTERNAL_ITERATOR;
        this.kindFlags = kinds;
        this.throwable = throwable;
        this.internalObject = (kinds & KIND_SPL) != 0 || isInternalXmlOnly(ancestors) || B1Reflection.internalLayout(ancestors);
        this.fastNew = (flags & (ABSTRACT | INTERFACE | TRAIT | ENUM)) == 0 && (magic & MAGIC_DESTRUCT) == 0
                && !throwable && !internalObject && (kinds & KIND_DATE_STATE) == 0
                && this.lower != "closure" && this.lower != "fiber" && this.lower != "generator"
                && this.lower != "sensitiveparametervalue";
        this.methodNames = Collections.unmodifiableMap(new LinkedHashMap<>(methodNames));
        this.abstracts = Collections.unmodifiableMap(new LinkedHashMap<>(abstracts));
        this.diagnostics = List.copyOf(diagnostics);
        this.deferred = deferred;
    }

    boolean hasAncestor(String lowerTarget) {
        String[] tab = ancestorTable;
        int mask = tab.length - 1;
        int s = lowerTarget.hashCode() & mask;
        for (String k; (k = tab[s]) != null; s = (s + 1) & mask) {
            if (k == lowerTarget || k.equals(lowerTarget)) return true;
        }
        return false;
    }

    boolean hasAncestorInterned(String internedTarget) {
        String[] tab = ancestorTable;
        int mask = tab.length - 1;
        int s = internedTarget.hashCode() & mask;
        for (String k; (k = tab[s]) != null; s = (s + 1) & mask) {
            if (k == internedTarget) return true;
        }
        return false;
    }

    ConstDef constant(String name) {
        String[] ks = constKeys;
        if (ks == null) return null;
        int mask = ks.length - 1;
        int s = name.hashCode() & mask;
        for (String k; (k = ks[s]) != null; s = (s + 1) & mask) {
            if (k == name || k.equals(name)) return constDefs[s];
        }
        return null;
    }

    B1Array implementsArray(B1RequestContext ctx) {
        B1Array a = cachedImplements;
        if (a != null) return a;
        a = frozenNameMap(ctx, interfaceNames);
        cachedImplements = a;
        return a;
    }

    B1Array usesArray(B1RequestContext ctx) {
        B1Array a = cachedUses;
        if (a != null) return a;
        a = frozenNameMap(ctx, traitNames);
        cachedUses = a;
        return a;
    }

    B1Array parentsArray(B1RequestContext ctx) {
        B1Array a = cachedParents;
        if (a != null) return a;
        if (parent == null) {
            cachedParents = B1Array.EMPTY_FROZEN;
            return B1Array.EMPTY_FROZEN;
        }
        B1Array out = new B1Array(4);
        for (B1RequestContext.ClassDef p = parent; p != null; p = p.parent()) {
            B1Bytes b = p.nameBytes();
            out.put(ctx, b, b);
        }
        out.freeze();
        cachedParents = out;
        return out;
    }

    private static B1Array frozenNameMap(B1RequestContext ctx, List<String> names) {
        if (names.isEmpty()) return B1Array.EMPTY_FROZEN;
        B1Array out = new B1Array(names.size());
        for (String n : names) {
            B1Bytes b = B1Bytes.ofUtf8(n).sealed();
            out.put(ctx, b, b);
        }
        out.freeze();
        return out;
    }

    // ---------------------------------------------------------------- the builtin hierarchy

    /** The builtin classes' parents (folded); the Throwable hierarchy and SPL's exceptions. */
    static final Map<String, String> BUILTIN_PARENTS;
    /** The builtin interfaces' parents (folded). */
    static final Map<String, List<String>> BUILTIN_INTERFACE_PARENTS = Map.of(
            "iterator", List.of("traversable"), "iteratoraggregate", List.of("traversable"),
            "throwable", List.of("stringable"), "backedenum", List.of("unitenum"),
            "random\\cryptosafeengine", List.of("random\\engine"));
    /** The builtin classes' declared names, by folded name (exceptions and interfaces). */
    static final Map<String, String> BUILTIN_NAMES;
    static {
        String[][] parents = {
                {"Exception", null}, {"Error", null}, {"ReflectionException", "Exception"}, {"ErrorException", "Exception"}, {"TypeError", "Error"},
                {"AssertionError", "Error"}, {"ValueError", "Error"}, {"ArithmeticError", "Error"}, {"DivisionByZeroError", "ArithmeticError"},
                {"ArgumentCountError", "TypeError"}, {"CompileError", "Error"}, {"ParseError", "CompileError"},
                {"UnhandledMatchError", "Error"}, {"FiberError", "Error"}, {"ClosedGeneratorException", "Exception"},
                {"JsonException", "Exception"}, {"Random\\RandomError", "Error"},
                {"Random\\BrokenRandomEngineError", "Random\\RandomError"},
                {"Filter\\FilterException", "Exception"},
                {"Filter\\FilterFailedException", "Filter\\FilterException"},
                {"LogicException", "Exception"}, {"BadFunctionCallException", "LogicException"},
                {"BadMethodCallException", "BadFunctionCallException"}, {"DomainException", "LogicException"},
                {"InvalidArgumentException", "LogicException"}, {"LengthException", "LogicException"},
                {"OutOfRangeException", "LogicException"}, {"RuntimeException", "Exception"},
                {"OutOfBoundsException", "RuntimeException"}, {"OverflowException", "RuntimeException"},
                {"RangeException", "RuntimeException"}, {"UnderflowException", "RuntimeException"},
                {"UnexpectedValueException", "RuntimeException"}, {"mysqli_sql_exception", "RuntimeException"},
                {"PDOException", "RuntimeException"}, {"DOMException", "Exception"},
                {"DateError", "Error"}, {"DateObjectError", "DateError"}, {"DateRangeError", "DateError"},
                {"DateException", "Exception"}, {"DateInvalidTimeZoneException", "DateException"},
                {"DateInvalidOperationException", "DateException"},
                {"DateMalformedStringException", "DateException"},
                {"DateMalformedIntervalStringException", "DateException"},
                {"DateMalformedPeriodStringException", "DateException"}};
        Map<String, String> map = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (String[] entry : parents) {
            map.put(AsciiCase.lower(entry[0]), entry[1] == null ? null : AsciiCase.lower(entry[1]));
            names.put(AsciiCase.lower(entry[0]), entry[0]);
        }
        for (String iface : List.of("Traversable", "Iterator", "IteratorAggregate", "ArrayAccess", "Countable",
                "Stringable", "Throwable", "JsonSerializable", "UnitEnum", "BackedEnum", "Serializable",
                "DateTimeInterface", "SessionHandlerInterface", "SessionIdInterface",
                "SessionUpdateTimestampHandlerInterface", "Random\\Engine", "Random\\CryptoSafeEngine"))
            names.put(AsciiCase.lower(iface), iface);
        BUILTIN_PARENTS = Collections.unmodifiableMap(map);
        BUILTIN_NAMES = Collections.unmodifiableMap(names);
    }
    /** The builtin throwable classes B1 declares, parents first. */
    static List<String> builtinThrowables() {
        List<String> order = new ArrayList<>();
        for (String lower : BUILTIN_PARENTS.keySet()) addParentsFirst(lower, order);
        return order;
    }
    private static void addParentsFirst(String lower, List<String> order) {
        if (lower == null || order.contains(lower)) return;
        addParentsFirst(BUILTIN_PARENTS.get(lower), order);
        order.add(lower);
    }

    /** The linkage of a class built without inheritance (the builtins, and the B1 internal classes): its builtin
     * parents and its interfaces with theirs. */
    static B1Linkage plain(String name, Set<String> interfaces, Map<String, B1Callable> methods) {
        return plain(name, interfaces, methods, null, Map.of());
    }

    static B1Linkage plain(String name, Set<String> interfaces, Map<String, B1Callable> methods,
                           B1RequestContext.ClassDef parent) {
        return plain(name, interfaces, methods, parent, Map.of());
    }

    static B1Linkage plain(String name, Set<String> interfaces, Map<String, B1Callable> methods,
                           Map<String, ConstDef> constants) {
        return plain(name, interfaces, methods, null, constants);
    }

    static B1Linkage plain(String name, Set<String> interfaces, Map<String, B1Callable> methods,
                           B1RequestContext.ClassDef parent, Map<String, ConstDef> constants) {
        String lower = AsciiCase.lower(name);
        Set<String> ancestors = new LinkedHashSet<>();
        ancestors.add(lower);
        boolean throwable = false;
        for (String p = BUILTIN_PARENTS.get(lower); p != null; p = BUILTIN_PARENTS.get(p)) ancestors.add(p);
        if (BUILTIN_PARENTS.containsKey(lower)) {
            throwable = true;
            ancestors.add("throwable");
            ancestors.add("stringable");
        }
        List<String> names = new ArrayList<>();
        for (String iface : interfaces) addInterface(iface, ancestors, names);
        if (throwable) { names.add("Throwable"); names.add("Stringable"); }
        if (methods.containsKey("__tostring") && !throwable) addInterface("stringable", ancestors, names);
        Map<String, String> methodNames = new LinkedHashMap<>();
        for (String m : methods.keySet()) methodNames.put(m, m);
        int flags = BUILTIN_NAMES.containsKey(lower) && !BUILTIN_PARENTS.containsKey(lower) ? INTERFACE
                : lower.equals("sensitiveparametervalue") || lower.equals("hashcontext")
                || lower.equals("deflatecontext") || lower.equals("inflatecontext")
                || lower.equals("opensslasymmetrickey") || lower.equals("opensslcertificate")
                || lower.equals("opensslcertificatesigningrequest")
                || lower.equals("internaliterator") || lower.equals("random\\randomizer")
                || lower.equals("random\\engine\\secure") ? FINAL : 0;
        return new B1Linkage(parent, BUILTIN_PARENTS.get(lower), flags, lower, ancestors, names, List.of(), constants,
                magicOf(methods.keySet(), ancestors), throwable, methodNames, Map.of(), List.of(), false);
    }
    private static void addInterface(String lower, Set<String> ancestors, List<String> names) {
        if (!ancestors.add(lower)) return;
        names.add(BUILTIN_NAMES.getOrDefault(lower, lower));
        for (String parent : BUILTIN_INTERFACE_PARENTS.getOrDefault(lower, List.of())) addInterface(parent, ancestors, names);
    }

    /** The MAGIC_* bits of a class with these (folded) methods that is an instance of these (folded) classes. */
    static int magicOf(Set<String> methods, Set<String> ancestors) {
        int magic = 0;
        if (methods.contains("__get")) magic |= MAGIC_GET;
        if (methods.contains("__set")) magic |= MAGIC_SET;
        if (methods.contains("__isset")) magic |= MAGIC_ISSET;
        if (methods.contains("__unset")) magic |= MAGIC_UNSET;
        if (methods.contains("__call")) magic |= MAGIC_CALL;
        if (methods.contains("__callstatic")) magic |= MAGIC_CALL_STATIC;
        if (methods.contains("__invoke")) magic |= MAGIC_INVOKE;
        if (methods.contains("__clone")) magic |= MAGIC_CLONE;
        if (methods.contains("__tostring")) magic |= MAGIC_TO_STRING;
        if (methods.contains("__destruct")) magic |= MAGIC_DESTRUCT;
        if (ancestors.contains("arrayaccess")) magic |= ARRAY_ACCESS;
        if (ancestors.contains("iterator")) magic |= ITERATOR;
        if (ancestors.contains("iteratoraggregate")) magic |= AGGREGATE;
        if (ancestors.contains("countable")) magic |= COUNTABLE;
        return magic;
    }

    /** A builtin interface: its methods' signatures (name, parameter names, tentative return type). */
    static B1RequestContext.ClassDef builtinInterface(String name, String[][] methods) {
        return builtinInterface(name, methods, Map.of(), Map.of());
    }
    static B1RequestContext.ClassDef builtinInterface(String name, String[][] methods, Map<String, ConstDef> constants,
                                                       Map<String, IrUnit.Param> typedParams) {
        String lower = AsciiCase.lower(name);
        Set<String> ancestors = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        ancestors.add(lower);
        for (String parent : BUILTIN_INTERFACE_PARENTS.getOrDefault(lower, List.of())) addInterface(parent, ancestors, names);
        Map<String, Abstract> abstracts = new LinkedHashMap<>();
        Map<String, String> methodNames = new LinkedHashMap<>();
        for (String[] m : methods) {
            List<IrUnit.Param> params = new ArrayList<>();
            for (int i = 2; i < m.length; i++) {
                IrUnit.Param param = typedParams.get(m[i]);
                params.add(param != null ? param : new IrUnit.Param(m[i], false, null, false, null, null));
            }
            abstracts.put(AsciiCase.lower(m[0]), new Abstract(name, m[0], 1, params, m[1]));
            methodNames.put(AsciiCase.lower(m[0]), m[0]);
        }
        B1Linkage link = new B1Linkage(null, null, INTERFACE, lower, ancestors, names, List.of(), constants, 0,
                false, methodNames, abstracts, List.of(), false);
        return new B1RequestContext.ClassDef(name, List.of(), Map.of(), Map.of(), Map.of(), null, Set.copyOf(names.stream()
                .map(AsciiCase::lower).toList()), false, null, link);
    }

    private static final String[] SPL_INTERNAL = {
            "arrayobject", "arrayiterator", "recursivearrayiterator", "splobjectstorage", "spldoublylinkedlist",
            "splstack", "splqueue", "emptyiterator", "iteratoriterator", "filteriterator", "callbackfilteriterator",
            "recursiveiteratoriterator", "appenditerator", "limititerator", "splfileinfo", "directoryiterator",
            "filesystemiterator", "recursivedirectoryiterator"
    };

    static boolean isSplClass(B1RequestContext.ClassDef cls) {
        return cls != null && cls.link() != null && (cls.link().kindFlags & KIND_SPL) != 0;
    }

    private static boolean isSplAncestors(Set<String> ancestors) {
        for (String name : SPL_INTERNAL) if (ancestors.contains(name)) return true;
        return false;
    }

    private static boolean isInternalXmlOnly(Set<String> ancestors) {
        return ancestors.contains("domnode") || ancestors.contains("domimplementation")
                || ancestors.contains("domnodelist") || ancestors.contains("domnamednodemap")
                || ancestors.contains("domxpath") || ancestors.contains("simplexmlelement")
                || ancestors.contains("pdo") || ancestors.contains("pdostatement")
                || ancestors.contains("domnamespacenode") || ancestors.contains("internaliterator")
                || ancestors.contains("weakmap") || ancestors.contains("weakreference");
    }

    /** Links a builtin class with inheritance, interfaces, constants and methods (for DOM / SimpleXML hierarchies). */
    static B1RequestContext.ClassDef builtinSubClass(
            String name, B1RequestContext.ClassDef parent, List<B1RequestContext.ClassDef> ifaces,
            Map<String, B1Callable> ownMethods, Map<String, String> ownMethodNames,
            Map<String, Object> ownConstants, List<String> props, int flags) {
        return builtinSubClass(name, parent, ifaces, ownMethods, ownMethodNames, ownConstants, props, flags,
                parent == null ? List.of() : parent.link().interfaceNames);
    }

    static B1RequestContext.ClassDef builtinSubClass(
            String name, B1RequestContext.ClassDef parent, List<B1RequestContext.ClassDef> ifaces,
            Map<String, B1Callable> ownMethods, Map<String, String> ownMethodNames,
            Map<String, Object> ownConstants, List<String> props, int flags, List<String> inheritedInterfaces) {
        String lower = AsciiCase.lower(name);
        Set<String> ancestors = new LinkedHashSet<>();
        ancestors.add(lower);
        List<String> ifaceNames = new ArrayList<>();
        Map<String, B1Callable> allMethods = new LinkedHashMap<>();
        Map<String, String> allMethodNames = new LinkedHashMap<>();
        Map<String, ConstDef> allConsts = new LinkedHashMap<>();
        if (parent != null) {
            ancestors.addAll(parent.link().ancestors);
            ifaceNames.addAll(inheritedInterfaces);
            allMethods.putAll(parent.methods());
            allMethodNames.putAll(parent.link().methodNames);
            allConsts.putAll(parent.link().constants);
        }
        for (B1RequestContext.ClassDef iface : ifaces) {
            if (ancestors.add(iface.lower())) {
                ifaceNames.add(iface.name());
            }
            for (String anc : iface.link().ancestors) {
                ancestors.add(anc);
            }
            for (String iname : iface.link().interfaceNames) {
                if (!ifaceNames.contains(iname)) {
                    ifaceNames.add(iname);
                }
            }
        }
        allMethods.putAll(ownMethods);
        allMethodNames.putAll(ownMethodNames);
        for (Map.Entry<String, Object> e : ownConstants.entrySet()) {
            allConsts.put(e.getKey(), new ConstDef(e.getKey(), lower, name, 1, false, e.getValue(), null));
        }
        Set<String> ifaceLowers = new LinkedHashSet<>();
        for (String iname : ifaceNames) {
            ifaceLowers.add(AsciiCase.lower(iname));
        }
        B1Linkage link = new B1Linkage(parent, parent == null ? null : parent.lower(), flags, lower, ancestors,
                ifaceNames, List.of(), allConsts, magicOf(allMethods.keySet(), ancestors), false,
                allMethodNames, Map.of(), List.of(), false);
        return new B1RequestContext.ClassDef(name, props, allMethods, Map.of(), Map.of(), null,
                ifaceLowers, !isSplAncestors(ancestors), null, link);
    }

    /** A builtin interface extending optional parent interfaces. */
    static B1RequestContext.ClassDef builtinSubInterface(String name, List<B1RequestContext.ClassDef> parents,
            String[][] methods) {
        String lower = AsciiCase.lower(name);
        Set<String> ancestors = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        ancestors.add(lower);
        Map<String, Abstract> abstracts = new LinkedHashMap<>();
        Map<String, String> methodNames = new LinkedHashMap<>();
        for (B1RequestContext.ClassDef p : parents) {
            if (ancestors.add(p.lower())) {
                names.add(p.name());
            }
            ancestors.addAll(p.link().ancestors);
            for (String pn : p.link().interfaceNames) {
                if (!names.contains(pn)) {
                    names.add(pn);
                }
            }
            abstracts.putAll(p.link().abstracts);
            methodNames.putAll(p.link().methodNames);
        }
        for (String[] m : methods) {
            List<IrUnit.Param> params = new ArrayList<>();
            for (int i = 2; i < m.length; i++) {
                params.add(new IrUnit.Param(m[i], false, null, false, null, null));
            }
            abstracts.put(AsciiCase.lower(m[0]), new Abstract(name, m[0], 1, params, m[1]));
            methodNames.put(AsciiCase.lower(m[0]), m[0]);
        }
        Set<String> parentLowers = new LinkedHashSet<>();
        for (String pn : names) {
            parentLowers.add(AsciiCase.lower(pn));
        }
        B1Linkage link = new B1Linkage(null, null, INTERFACE, lower, ancestors, names, List.of(), Map.of(), 0,
                false, methodNames, abstracts, List.of(), false);
        return new B1RequestContext.ClassDef(name, List.of(), Map.of(), Map.of(), Map.of(), null,
                parentLowers, false, null, link);
    }

    private static final Map<String, ConstDef> DATETIME_INTERFACE_CONSTANTS = buildDateTimeInterfaceConstants();
    static final ConstDef DATETIME_RFC7231 = DATETIME_INTERFACE_CONSTANTS.get("RFC7231");

    private static Map<String, ConstDef> buildDateTimeInterfaceConstants() {
        String[][] entries = {
                {"ATOM", "Y-m-d\\TH:i:sP"}, {"COOKIE", "l, d-M-Y H:i:s T"},
                {"ISO8601", "Y-m-d\\TH:i:sO"}, {"ISO8601_EXPANDED", "X-m-d\\TH:i:sP"},
                {"RFC822", "D, d M y H:i:s O"}, {"RFC850", "l, d-M-y H:i:s T"},
                {"RFC1036", "D, d M y H:i:s O"}, {"RFC1123", "D, d M Y H:i:s O"},
                {"RFC7231", "D, d M Y H:i:s \\G\\M\\T"}, {"RFC2822", "D, d M Y H:i:s O"},
                {"RFC3339", "Y-m-d\\TH:i:sP"}, {"RFC3339_EXTENDED", "Y-m-d\\TH:i:s.vP"},
                {"RSS", "D, d M Y H:i:s O"}, {"W3C", "Y-m-d\\TH:i:sP"}};
        Map<String, ConstDef> out = new LinkedHashMap<>();
        for (String[] e : entries) {
            out.put(e[0], new ConstDef(e[0], "datetimeinterface", "DateTimeInterface", 1, false,
                    B1Bytes.ofUtf8(e[1]).sealed(), null));
        }
        return Collections.unmodifiableMap(out);
    }

    static Map<String, ConstDef> dateTimeInterfaceConstants() {
        return DATETIME_INTERFACE_CONSTANTS;
    }

    /** The builtin interfaces B1 declares: name, then per method its name, tentative return type and parameters. */
    static List<B1RequestContext.ClassDef> builtinInterfaces() {
        return List.of(
                builtinInterface("Traversable", new String[0][]),
                builtinInterface("Iterator", new String[][]{{"current", "mixed"}, {"next", "void"}, {"key", "mixed"},
                        {"valid", "bool"}, {"rewind", "void"}}),
                builtinInterface("IteratorAggregate", new String[][]{{"getIterator", "Traversable"}}),
                builtinInterface("ArrayAccess", new String[][]{{"offsetExists", "bool", "offset"},
                        {"offsetGet", "mixed", "offset"}, {"offsetSet", "void", "offset", "value"},
                        {"offsetUnset", "void", "offset"}}),
                builtinInterface("Countable", new String[][]{{"count", "int"}}),
                builtinInterface("Stringable", new String[][]{{"__toString", null}}),
                builtinInterface("Throwable", new String[][]{{"getMessage", null}, {"getCode", null}, {"getFile", null},
                        {"getLine", null}, {"getTrace", null}, {"getPrevious", null}, {"getTraceAsString", null}}),
                builtinInterface("JsonSerializable", new String[][]{{"jsonSerialize", "mixed"}}),
                builtinInterface("Serializable", new String[][]{{"serialize", null}, {"unserialize", null, "data"}}),
                builtinEnumInterface("UnitEnum", new String[][]{{"cases", "array"}}),
                builtinEnumInterface("BackedEnum", new String[][]{{"from", "static", "value", "int|string"},
                        {"tryFrom", "?static", "value", "int|string"}}),
                builtinInterface("DateTimeInterface", new String[][]{{"format", "string", "format"},
                        {"getTimezone", "DateTimeZone|false"}, {"getOffset", "int"}, {"getTimestamp", "int"},
                        {"getMicrosecond", "int"}, {"diff", "DateInterval", "targetObject", "absolute"},
                        {"__wakeup", "void"}, {"__serialize", "array"}, {"__unserialize", "void", "data"}},
                        dateTimeInterfaceConstants(), Map.of(
                                "format", new IrUnit.Param("format", false, "string", false, null, null),
                                "targetObject", new IrUnit.Param("targetObject", false, "DateTimeInterface", false, null, null),
                                "absolute", new IrUnit.Param("absolute", false, "bool", false, new IrUnit.Literal(false), null),
                                "data", new IrUnit.Param("data", false, "array", false, null, null))),
                // ext/session's (php-cli has it built in): the interfaces only, user handlers implement them
                builtinInterface("SessionHandlerInterface", new String[][]{{"open", "bool", "path", "name"},
                        {"close", "bool"}, {"read", "string|false", "id"}, {"write", "bool", "id", "data"},
                        {"destroy", "bool", "id"}, {"gc", "int|false", "max_lifetime"}}, Map.of(), SESSION_PARAMS),
                builtinInterface("SessionIdInterface", new String[][]{{"create_sid", "string"}}),
                builtinInterface("SessionUpdateTimestampHandlerInterface", new String[][]{{"validateId", "bool", "id"},
                        {"updateTimestamp", "bool", "id", "data"}}, Map.of(), SESSION_PARAMS),
                // ext/random's engine interfaces (Random\Randomizer and Random\Engine\Secure: B1Random)
                builtinInterface("Random\\Engine", new String[][]{{"generate", "string"}}),
                builtinInterface("Random\\CryptoSafeEngine", new String[0][]));
    }
    /** ext/session's interface parameters (session.stub.php). */
    private static final Map<String, IrUnit.Param> SESSION_PARAMS = Map.of(
            "path", new IrUnit.Param("path", false, "string", false, null, null),
            "name", new IrUnit.Param("name", false, "string", false, null, null),
            "id", new IrUnit.Param("id", false, "string", false, null, null),
            "data", new IrUnit.Param("data", false, "string", false, null, null),
            "max_lifetime", new IrUnit.Param("max_lifetime", false, "int", false, null, null));

    /** Builtin enum interfaces (UnitEnum / BackedEnum) with public static methods and typed params. */
    private static B1RequestContext.ClassDef builtinEnumInterface(String name, String[][] methods) {
        String lower = AsciiCase.lower(name);
        Set<String> ancestors = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        ancestors.add(lower);
        for (String parent : BUILTIN_INTERFACE_PARENTS.getOrDefault(lower, List.of())) addInterface(parent, ancestors, names);
        Map<String, Abstract> abstracts = new LinkedHashMap<>();
        Map<String, String> methodNames = new LinkedHashMap<>();
        for (String[] m : methods) {
            List<IrUnit.Param> params = new ArrayList<>();
            for (int i = 2; i + 1 < m.length; i += 2) {
                params.add(new IrUnit.Param(m[i], false, m[i + 1], false, null, null));
            }
            abstracts.put(AsciiCase.lower(m[0]), new Abstract(name, m[0], 1 | 16, params, m[1]));
            methodNames.put(AsciiCase.lower(m[0]), m[0]);
        }
        B1Linkage link = new B1Linkage(null, null, INTERFACE, lower, ancestors, names, List.of(), Map.of(), 0,
                false, methodNames, abstracts, List.of(), false);
        return new B1RequestContext.ClassDef(name, List.of(), Map.of(), Map.of(), Map.of(), null,
                Set.copyOf(names.stream().map(AsciiCase::lower).toList()), false, null, link);
    }
}
