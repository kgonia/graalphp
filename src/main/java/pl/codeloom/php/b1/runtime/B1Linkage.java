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
    public static final int ABSTRACT = 1, FINAL = 2, INTERFACE = 4, TRAIT = 8, READONLY = 16;
    /** The magic hooks and the interfaces the engine calls (php-src's ce->__get, ce->get_iterator, ...): one test of
     * {@link #magic} guards each, so classes without them pay nothing on the paths they hook. */
    public static final int MAGIC_GET = 1, MAGIC_SET = 2, MAGIC_ISSET = 4, MAGIC_UNSET = 8, MAGIC_CALL = 16,
            MAGIC_CALL_STATIC = 32, MAGIC_INVOKE = 64, MAGIC_CLONE = 128, MAGIC_TO_STRING = 256, MAGIC_DESTRUCT = 512,
            ARRAY_ACCESS = 1024, ITERATOR = 2048, AGGREGATE = 4096, COUNTABLE = 8192;

    /** A slot of an instance layout (see B1RequestContext.MethodSites). */
    public record Slot(String name, int visibility, String owner, String ownerName, String root,
                       B1RequestContext.Property declaration, boolean changed) {}

    /** A class constant: its value once known (a literal's at link time), else the expression to evaluate in the
     * declaring class's scope. */
    public record ConstDef(String name, String owner, String ownerName, int visibility, boolean isFinal, Object value,
                           IrUnit.Expr expr) {
        public boolean evaluated() { return value != UNEVALUATED; }
    }
    /** A constant whose expression a request evaluates on first use. */
    public static final Object UNEVALUATED = new Object() {
        @Override public String toString() { return "UNEVALUATED"; }
    };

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
    /** Every implemented interface's declared name, in php-src's ce->interfaces order. */
    final List<String> interfaceNames;
    /** The traits the class uses directly, by declared name. */
    final List<String> traitNames;
    final Map<String, ConstDef> constants;
    final int magic;
    final boolean throwable;
    /** Plain concrete class: no abstract/interface/trait, no __destruct, not Throwable/Fiber/Generator. */
    final boolean fastNew;
    /** Method names as declared (folded name -> name), in php-src's function table order. */
    final Map<String, String> methodNames;
    final Map<String, Abstract> abstracts;
    final List<Diagnostic> diagnostics;
    /** Whether a constant or property default needs a request to evaluate it. */
    final boolean deferred;
    /** The methods' signatures (own, inherited and trait methods) for the inheritance checks, by folded name. */
    Map<String, B1ClassDecl.Sig> signatures = Map.of();
    /** Own and composed trait properties' attributes by property name (for trait composition #[\Override] checks). */
    Map<String, List<IrUnit.Attribute>> propertyAttributes = Map.of();
    /** The declaration linked into this class (null: a builtin class). */
    B1ClassDecl decl;

    B1Linkage(B1RequestContext.ClassDef parent, String parentLower, int flags, String lower, Set<String> ancestors,
              List<String> interfaceNames, List<String> traitNames, Map<String, ConstDef> constants, int magic,
              boolean throwable, Map<String, String> methodNames, Map<String, Abstract> abstracts,
              List<Diagnostic> diagnostics, boolean deferred) {
        this.parent = parent;
        this.parentLower = parentLower;
        this.flags = flags;
        this.lower = lower.intern();
        this.ancestors = Set.copyOf(ancestors);
        this.interfaceNames = List.copyOf(interfaceNames);
        this.traitNames = List.copyOf(traitNames);
        this.constants = Collections.unmodifiableMap(new LinkedHashMap<>(constants));
        this.magic = magic;
        this.throwable = throwable;
        this.fastNew = (flags & (ABSTRACT | INTERFACE | TRAIT)) == 0 && (magic & MAGIC_DESTRUCT) == 0
                && !throwable && !this.lower.equals("fiber") && !this.lower.equals("generator")
                && !this.lower.equals("sensitiveparametervalue")
                && !this.ancestors.contains("datetimeinterface") && !this.ancestors.contains("datetimezone")
                && !this.ancestors.contains("dateinterval") && !this.ancestors.contains("dateperiod")
                && !this.lower.equals("internaliterator");
        this.methodNames = Collections.unmodifiableMap(new LinkedHashMap<>(methodNames));
        this.abstracts = Collections.unmodifiableMap(new LinkedHashMap<>(abstracts));
        this.diagnostics = List.copyOf(diagnostics);
        this.deferred = deferred;
    }

    // ---------------------------------------------------------------- the builtin hierarchy

    /** The builtin classes' parents (folded); the Throwable hierarchy and SPL's exceptions. */
    static final Map<String, String> BUILTIN_PARENTS;
    /** The builtin interfaces' parents (folded). */
    static final Map<String, List<String>> BUILTIN_INTERFACE_PARENTS = Map.of(
            "iterator", List.of("traversable"), "iteratoraggregate", List.of("traversable"),
            "throwable", List.of("stringable"), "backedenum", List.of("unitenum"));
    /** The builtin classes' declared names, by folded name (exceptions and interfaces). */
    static final Map<String, String> BUILTIN_NAMES;
    static {
        String[][] parents = {
                {"Exception", null}, {"Error", null}, {"ErrorException", "Exception"}, {"TypeError", "Error"},
                {"ValueError", "Error"}, {"ArithmeticError", "Error"}, {"DivisionByZeroError", "ArithmeticError"},
                {"ArgumentCountError", "TypeError"}, {"CompileError", "Error"}, {"ParseError", "CompileError"},
                {"UnhandledMatchError", "Error"}, {"FiberError", "Error"}, {"ClosedGeneratorException", "Exception"},
                {"JsonException", "Exception"}, {"Random\\RandomError", "Error"},
                {"Random\\BrokenRandomEngineError", "Random\\RandomError"},
                {"LogicException", "Exception"}, {"BadFunctionCallException", "LogicException"},
                {"BadMethodCallException", "BadFunctionCallException"}, {"DomainException", "LogicException"},
                {"InvalidArgumentException", "LogicException"}, {"LengthException", "LogicException"},
                {"OutOfRangeException", "LogicException"}, {"RuntimeException", "Exception"},
                {"OutOfBoundsException", "RuntimeException"}, {"OverflowException", "RuntimeException"},
                {"RangeException", "RuntimeException"}, {"UnderflowException", "RuntimeException"},
                {"UnexpectedValueException", "RuntimeException"}, {"mysqli_sql_exception", "RuntimeException"},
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
                "DateTimeInterface"))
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
        return plain(name, interfaces, methods, Map.of());
    }
    static B1Linkage plain(String name, Set<String> interfaces, Map<String, B1Callable> methods,
                           Map<String, ConstDef> constants) {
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
                : lower.equals("sensitiveparametervalue") || lower.equals("internaliterator") ? FINAL : 0;
        return new B1Linkage(null, BUILTIN_PARENTS.get(lower), flags, lower, ancestors, names, List.of(), constants,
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
        return builtinInterface(name, methods, Map.of());
    }
    static B1RequestContext.ClassDef builtinInterface(String name, String[][] methods, Map<String, ConstDef> constants) {
        String lower = AsciiCase.lower(name);
        Set<String> ancestors = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        ancestors.add(lower);
        for (String parent : BUILTIN_INTERFACE_PARENTS.getOrDefault(lower, List.of())) addInterface(parent, ancestors, names);
        Map<String, Abstract> abstracts = new LinkedHashMap<>();
        Map<String, String> methodNames = new LinkedHashMap<>();
        for (String[] m : methods) {
            List<IrUnit.Param> params = new ArrayList<>();
            for (int i = 2; i < m.length; i++) params.add(new IrUnit.Param(m[i], false, null, false, null, null));
            abstracts.put(AsciiCase.lower(m[0]), new Abstract(name, m[0], 1, params, m[1]));
            methodNames.put(AsciiCase.lower(m[0]), m[0]);
        }
        B1Linkage link = new B1Linkage(null, null, INTERFACE, lower, ancestors, names, List.of(), constants, 0,
                false, methodNames, abstracts, List.of(), false);
        return new B1RequestContext.ClassDef(name, List.of(), Map.of(), Map.of(), Map.of(), null, Set.copyOf(names.stream()
                .map(AsciiCase::lower).toList()), false, null, link);
    }

    static Map<String, ConstDef> dateTimeInterfaceConstants() {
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
                    B1Bytes.ofUtf8(e[1]), null));
        }
        return Collections.unmodifiableMap(out);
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
                builtinInterface("UnitEnum", new String[0][]),
                builtinInterface("BackedEnum", new String[0][]),
                builtinInterface("DateTimeInterface", new String[][]{{"format", "string", "format"},
                        {"getTimezone", "DateTimeZone|false"}, {"getOffset", "int"}, {"getTimestamp", "int"},
                        {"getMicrosecond", "int"}, {"diff", "DateInterval", "targetObject", "absolute"},
                        {"__wakeup", "void"}, {"__serialize", "array"}, {"__unserialize", "void", "data"}},
                        dateTimeInterfaceConstants()));
    }
}
