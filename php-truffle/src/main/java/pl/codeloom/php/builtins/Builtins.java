package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CurlNative;
import pl.codeloom.php.PhpLanguage;
import pl.codeloom.php.core.CoreConstants;
import pl.codeloom.php.core.DefinedConstants;
import pl.codeloom.php.runtime.Backtrace;
import pl.codeloom.php.runtime.ByteBuilder;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpClass;
import pl.codeloom.php.runtime.PhpFunction;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpObject;
import pl.codeloom.php.runtime.PhpRef;
import pl.codeloom.php.runtime.Str;

import static pl.codeloom.php.builtins.ErrorFunctions.E_ALL;
import static pl.codeloom.php.builtins.ErrorFunctions.E_COMPILE_ERROR;
import static pl.codeloom.php.builtins.ErrorFunctions.E_COMPILE_WARNING;
import static pl.codeloom.php.builtins.ErrorFunctions.E_CORE_ERROR;
import static pl.codeloom.php.builtins.ErrorFunctions.E_CORE_WARNING;
import static pl.codeloom.php.builtins.ErrorFunctions.E_DEPRECATED;
import static pl.codeloom.php.builtins.ErrorFunctions.E_ERROR;
import static pl.codeloom.php.builtins.ErrorFunctions.E_NOTICE;
import static pl.codeloom.php.builtins.ErrorFunctions.E_PARSE;
import static pl.codeloom.php.builtins.ErrorFunctions.E_RECOVERABLE_ERROR;
import static pl.codeloom.php.builtins.ErrorFunctions.E_STRICT;
import static pl.codeloom.php.builtins.ErrorFunctions.E_USER_DEPRECATED;
import static pl.codeloom.php.builtins.ErrorFunctions.E_USER_ERROR;
import static pl.codeloom.php.builtins.ErrorFunctions.E_USER_NOTICE;
import static pl.codeloom.php.builtins.ErrorFunctions.E_USER_WARNING;
import static pl.codeloom.php.builtins.ErrorFunctions.E_WARNING;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Predefined constants, built-in classes and built-in functions. The functions and methods are built once per
 * language ({@link Table}); each new context declares them, the constants and its own instances of the classes.
 */
public final class Builtins {
    /** The PHP release this one follows (PHP_VERSION). */
    public static final String PHP_VERSION = CoreConstants.PHP_VERSION;

    private Builtins() {
    }

    /** The language-level built-in functions, and the methods that each context's Exception and Error get. */
    public static final class Table {
        private final Map<String, Object> constants;
        private final List<PhpFunction> functions;
        private final List<PhpFunction> throwableMethods;
        private final List<PhpFunction> generatorMethods;
        private final List<PhpFunction> closureMethods;
        private final List<PhpFunction> weakReferenceMethods;
        private final Fibers.Methods fiberMethods;
        private final List<PhpFunction> enumMethods;
        /** CURLFile's and CURLStringFile's methods; null when libcurl isn't there (no curl extension). */
        private final CurlFunctions.Methods curlMethods;

        private Table(Map<String, Object> constants, List<PhpFunction> functions, List<PhpFunction> throwableMethods,
                      List<PhpFunction> generatorMethods, List<PhpFunction> closureMethods,
                      List<PhpFunction> weakReferenceMethods, Fibers.Methods fiberMethods,
                      List<PhpFunction> enumMethods, CurlFunctions.Methods curlMethods) {
            this.weakReferenceMethods = weakReferenceMethods;
            this.fiberMethods = fiberMethods;
            this.enumMethods = enumMethods;
            this.constants = constants;
            this.functions = functions;
            this.throwableMethods = throwableMethods;
            this.generatorMethods = generatorMethods;
            this.closureMethods = closureMethods;
            this.curlMethods = curlMethods;
        }

        /** Every enum's cases(), and a backed one's from() and tryFrom() (zend_enum_register_funcs). */
        public List<PhpFunction> enumMethods() {
            return enumMethods;
        }

        /** A predefined constant's value, or null: the same in every context, so the translator folds it. */
        public Object constant(String name) {
            return constants.get(name);
        }

        /** The deprecation of a deprecated predefined constant (zend_deprecated_constant's message), or null. */
        public String deprecation(String name) {
            return CoreConstants.deprecation(name);
        }
    }

    /** The built-in functions; debug adds the runtime's own tools (DebugFunctions, the PCRE measurements). */
    public static Table build(PhpLanguage language, boolean debug) {
        Registry registry = new Registry(language);
        CoreFunctions.register(registry);
        ErrorFunctions.register(registry);
        Ini.register(registry);
        StringFunctions.register(registry);
        ArrayFunctions.register(registry);
        PcreFunctions.register(registry);
        JsonFunctions.register(registry);
        MbFunctions.register(registry);
        RuntimeFunctions.register(registry);
        DateFunctions.register(registry);
        EncodingFunctions.register(registry);
        PasswordFunctions.register(registry);
        FileFunctions.register(registry);
        MysqliFunctions.register(registry);
        ReflectionFunctions.register(registry);
        FilterFunctions.register(registry);
        ExecFunctions.register(registry);
        MailFunctions.register(registry);
        DnsFunctions.register(registry);
        ZlibFunctions.register(registry);
        OpenSslFunctions.register(registry);
        // ext/curl is loaded when libcurl is (as an extension php was built without isn't)
        boolean curl = CurlNative.available();
        CurlFunctions.Methods curlMethods = null;
        if (curl) {
            CurlFunctions.register(registry);
            curlMethods = CurlFunctions.methods(registry);
        } else {
            RuntimeFunctions.EXTENSIONS.remove("curl");
        }
        if (debug) {
            DebugFunctions.register(registry);
            PcreFunctions.registerDebug(registry);
        }
        return new Table(constants(curl), List.copyOf(registry.functions()), throwableMethods(registry),
                generatorMethods(registry), ClosureMethods.methods(registry), WeakReferences.methods(registry),
                Fibers.methods(registry), enumMethods(registry), curlMethods);
    }

    /** The CLI SAPI's STDIN, STDOUT and STDERR. */
    public static void defineStdStreams(PhpContext context) {
        FileFunctions.defineStdStreams(context);
    }

    public static void install(PhpContext context, Table table) {
        for (Map.Entry<String, Object> constant : table.constants.entrySet()) {
            context.defineConstant(constant.getKey(), constant.getValue());
        }
        classes(context, table);
        for (PhpFunction function : table.functions) {
            context.declareFunction(function);
        }
    }

    private static Map<String, Object> constants(boolean curl) {
        Map<String, Object> constants = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : CoreConstants.base().entrySet()) {
            Object value = entry.getValue();
            constants.put(entry.getKey(), value instanceof String text ? Str.of(text) : value);
        }
        if (curl) {
            CurlFunctions.constants(constants);
        }
        SocketFunctions.constants(constants);
        StringFunctions.langinfoConstants(constants);
        extensionConstants(constants);
        return Collections.unmodifiableMap(constants);
    }

    /** The extensions whose constants php-core keeps out of {@link CoreConstants#base()} (B1's): ext/openssl, ext/zlib. */
    private static final java.util.Set<String> EXTENSION_CONSTANTS = java.util.Set.of("openssl", "zlib");

    /**
     * ext/openssl's and ext/zlib's constants in php-src's registration order (the reference php-cli's list,
     * {@link DefinedConstants}), with the shared core's value of each.
     */
    private static void extensionConstants(Map<String, Object> constants) {
        for (DefinedConstants.Entry entry : DefinedConstants.entries()) {
            if (EXTENSION_CONSTANTS.contains(entry.category())) {
                Object value = CoreConstants.b1Value(entry.name());
                if (value == null) {
                    value = entry.value();
                }
                constants.putIfAbsent(entry.name(), value instanceof String text
                        ? Str.of(text.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)) : value);
            }
        }
    }

    private static void classes(PhpContext context, Table table) {
        PhpClass traversable = declare(context, "Traversable", null, true);
        PhpClass iterator = declare(context, "Iterator", null, true);
        iterator.addInterface(traversable);
        PhpClass aggregate = declare(context, "IteratorAggregate", null, true);
        aggregate.addInterface(traversable);
        declare(context, "ArrayAccess", null, true);
        declare(context, "Countable", null, true);
        declare(context, "JsonSerializable", null, true);
        declare(context, "Serializable", null, true);
        PhpClass stringable = declare(context, "Stringable", null, true);
        PhpClass throwable = declare(context, "Throwable", null, true);
        throwable.addInterface(stringable);
        declare(context, "BackedEnum", null, true).addInterface(declare(context, "UnitEnum", null, true));
        declare(context, "stdClass", null, false);
        PhpClass generator = new PhpClass("Generator", null, false, false, context.getLanguage().rootShape(),
                "Generator");
        generator.addInterface(iterator);
        // zend_register_generator_ce: no `new`, no clone, no serialization
        generator.setHandlers(new PhpClass.ObjectHandlers(
                "The \"Generator\" class is reserved for internal use and cannot be manually instantiated", null,
                true, false, true, false));
        for (PhpFunction method : table.generatorMethods) {
            generator.addMethod(method);
        }
        context.declareClass(generator);
        PhpClass closure = new PhpClass("Closure", null, false, false, context.getLanguage().rootShape(), "Closure");
        closure.setHandlers(new PhpClass.ObjectHandlers("Instantiation of class Closure is not allowed", null,
                false, false, true, false));
        for (PhpFunction method : table.closureMethods) {
            closure.addMethod(method);
        }
        context.declareClass(closure);
        WeakReferences.declare(context, table.weakReferenceMethods);
        Fibers.declare(context, table.fiberMethods);
        declare(context, "mysqli", null, false);
        declare(context, "mysqli_result", null, false);
        declare(context, "mysqli_stmt", null, false);
        ZlibFunctions.declareClasses(context);
        OpenSslFunctions.declareClasses(context);
        if (table.curlMethods != null) {
            CurlFunctions.declareClasses(context, table.curlMethods);
        }

        throwableClass(context, table, "Exception", throwable);
        throwableClass(context, table, "Error", throwable);
        String[][] hierarchy = {
                {"ErrorException", "Exception"}, {"LogicException", "Exception"},
                {"BadFunctionCallException", "LogicException"}, {"BadMethodCallException", "BadFunctionCallException"},
                {"DomainException", "LogicException"}, {"InvalidArgumentException", "LogicException"},
                {"LengthException", "LogicException"}, {"OutOfRangeException", "LogicException"},
                {"RuntimeException", "Exception"}, {"OutOfBoundsException", "RuntimeException"},
                {"OverflowException", "RuntimeException"}, {"RangeException", "RuntimeException"},
                {"UnderflowException", "RuntimeException"}, {"UnexpectedValueException", "RuntimeException"},
                {"JsonException", "Exception"}, {"ClosedGeneratorException", "Exception"},
                {"CompileError", "Error"}, {"ParseError", "CompileError"},
                {"TypeError", "Error"}, {"ValueError", "Error"}, {"ArithmeticError", "Error"},
                {"DivisionByZeroError", "ArithmeticError"}, {"ArgumentCountError", "TypeError"},
                {"UnhandledMatchError", "Error"},
                {"Filter\\FilterException", "Exception"},
                {"Filter\\FilterFailedException", "Filter\\FilterException"},
        };
        for (String[] pair : hierarchy) {
            PhpClass phpClass = new PhpClass(pair[0], context.getClass(pair[1]), false, false,
                    context.getLanguage().rootShape(), pair[0]);
            context.declareClass(phpClass);
        }
        Fibers.declareError(context, table.fiberMethods);
    }

    private static PhpClass declare(PhpContext context, String name, PhpClass parent, boolean isInterface) {
        PhpClass phpClass = new PhpClass(name, parent, isInterface, false, context.getLanguage().rootShape(), name);
        context.declareClass(phpClass);
        return phpClass;
    }

    /** Exception and Error: their properties in php-src's order, with the usual getters. */
    private static void throwableClass(PhpContext context, Table table, String name, PhpClass throwable) {
        PhpClass phpClass = new PhpClass(name, null, false, false, context.getLanguage().rootShape(), name);
        phpClass.addInterface(throwable);
        int protectedProperty = PhpClass.PropertyDecl.PROTECTED;
        int privateProperty = PhpClass.PropertyDecl.PRIVATE;
        phpClass.addProperty(new PhpClass.PropertyDecl("message", Str.EMPTY, protectedProperty));
        phpClass.addProperty(new PhpClass.PropertyDecl("string", Str.EMPTY, privateProperty));
        phpClass.addProperty(new PhpClass.PropertyDecl("code", 0L, protectedProperty));
        phpClass.addProperty(new PhpClass.PropertyDecl("file", Str.EMPTY, protectedProperty));
        phpClass.addProperty(new PhpClass.PropertyDecl("line", 0L, protectedProperty));
        phpClass.addProperty(new PhpClass.PropertyDecl("trace", new PhpArray(), privateProperty));
        phpClass.addProperty(new PhpClass.PropertyDecl("previous", PhpNull.NULL, privateProperty));
        for (PhpFunction method : table.throwableMethods) {
            phpClass.addMethod(method);
        }
        context.declareClass(phpClass);
    }

    private static List<PhpFunction> enumMethods(Registry registry) {
        return List.of(
                registry.method("UnitEnum", "cases", true, a -> {
                    PhpClass phpClass = (PhpClass) a[PhpFunction.ARG_STATIC];
                    Args.arity(a, phpClass.getName() + "::cases", 0, 0);
                    PhpArray cases = new PhpArray();
                    for (String name : phpClass.caseNames()) {
                        cases.append(phpClass.getConstant(name));
                    }
                    return cases;
                }),
                registry.method("BackedEnum", "from", true, a -> enumFrom(a, false)),
                registry.method("BackedEnum", "tryFrom", true, a -> enumFrom(a, true)));
    }

    /** zend_enum_from_base: the case of a backing value; for one no case has, a ValueError, or null for tryFrom. */
    private static Object enumFrom(Object[] a, boolean tryFrom) {
        PhpClass phpClass = (PhpClass) a[PhpFunction.ARG_STATIC];
        String function = phpClass.getName() + (tryFrom ? "::tryFrom" : "::from");
        Args.arity(a, function, 1, 1);
        PhpContext context = PhpContext.get(null);
        boolean isInt = phpClass.backingType().equals("int");
        Object value = Args.get(a, 0);
        Object key = isInt ? (Object) Args.integer(context, a, 0, function, "value", "int")
                : value instanceof Long ? Convert.toStr(value) : Args.string(context, a, 0, function, "value", false);
        String name = phpClass.casesByValue().get(PhpClass.caseKey(key));
        if (name != null) {
            return phpClass.getConstant(name);
        }
        if (tryFrom) {
            return PhpNull.NULL;
        }
        throw new PhpError("ValueError", (isInt ? key.toString() : "\"" + Str.java((TruffleString) key) + "\"")
                + " is not a valid backing value for enum " + phpClass.getName());
    }

    private static List<PhpFunction> throwableMethods(Registry registry) {
        return List.of(
                registry.method("Exception", "__construct", false, arguments -> {
                    PhpObject self = (PhpObject) arguments[PhpFunction.ARG_THIS];
                    Object previous = Args.has(arguments, 2) ? Args.get(arguments, 2) : PhpNull.NULL;
                    if (previous != PhpNull.NULL && !(previous instanceof PhpObject obj && obj.getPhpClass().isSubclassOf("throwable"))) {
                        String owner = self.getPhpClass().isSubclassOf("error") ? "Error" : "Exception";
                        throw Args.typeError(owner + "::__construct", 3, "previous", "?Throwable", previous);
                    }
                    if (Args.has(arguments, 0)) {
                        self.setProperty("message", Args.str(arguments, 0));
                    }
                    if (Args.has(arguments, 1)) {
                        self.setProperty("code", Args.get(arguments, 1));
                    }
                    if (Args.has(arguments, 2)) {
                        self.setProperty("previous", Args.get(arguments, 2));
                    }
                    return PhpNull.NULL;
                }),
                // unserialize()'s check: a message that isn't a string or a code that isn't an int is unset
                registry.method("Exception", "__wakeup", false, arguments -> {
                    PhpObject self = (PhpObject) arguments[PhpFunction.ARG_THIS];
                    Object message = property(self, "message");
                    if (message != PhpNull.NULL && !(message instanceof TruffleString)) {
                        self.removeProperty("message");
                    }
                    Object code = property(self, "code");
                    if (code != PhpNull.NULL && !(code instanceof Long)) {
                        self.removeProperty("code");
                    }
                    return PhpNull.NULL;
                }),
                registry.method("Exception", "getMessage", false, arguments -> property(arguments, "message")),
                registry.method("Exception", "getCode", false, arguments -> property(arguments, "code")),
                registry.method("Exception", "getPrevious", false, arguments -> property(arguments, "previous")),
                registry.method("Exception", "getFile", false, arguments -> property(arguments, "file")),
                registry.method("Exception", "getLine", false, arguments -> property(arguments, "line")),
                registry.method("Exception", "getTrace", false, arguments -> property(arguments, "trace")),
                registry.method("Exception", "getTraceAsString", false,
                        arguments -> traceString((PhpObject) arguments[PhpFunction.ARG_THIS])),
                registry.method("Exception", "__toString", false,
                        arguments -> describe((PhpObject) arguments[PhpFunction.ARG_THIS])));
    }

    private static TruffleString traceString(PhpObject exception) {
        if (!(property(exception, "trace") instanceof PhpArray trace)) {
            throw new PhpError("TypeError", "Trace is not an array");
        }
        return Backtrace.traceToString(trace, true);
    }

    private static final TruffleString CALLED_IN = Str.of(", called in ");

    /**
     * Exception::__toString: the exception and those before it (getPrevious), the first one first, each with its
     * class, message, file, line and trace, joined by "Next".
     */
    @TruffleBoundary
    static TruffleString describe(PhpObject exception) {
        List<byte[]> parts = new java.util.ArrayList<>();
        Object current = exception;
        while (current instanceof PhpObject e && e.getPhpClass().isThrowable()) {
            ByteBuilder part = new ByteBuilder();
            part.write(Str.of(e.getPhpClass().getName()));
            TruffleString message = Convert.toStr(property(e, "message"));
            if (!message.isEmpty()) {
                part.writeAscii(": ");
                part.write(message);
                String name = e.getPhpClass().getLowerName();
                if ((name.equals("typeerror") || name.equals("argumentcounterror"))
                        && Str.indexOf(message, CALLED_IN, 0) >= 0) {
                    part.writeAscii(" and defined");
                }
            }
            part.writeAscii(" in ");
            part.write(Convert.toStr(property(e, "file")));
            part.write(':');
            part.writeLong(Convert.toLong(property(e, "line")));
            part.writeAscii("\nStack trace:\n");
            part.write(traceString(e));
            parts.add(part.toByteArray());
            current = property(e, "previous");
        }
        ByteBuilder text = new ByteBuilder();
        for (int i = parts.size() - 1; i >= 0; i--) {
            text.write(parts.get(i));
            if (i > 0) {
                text.writeAscii("\n\nNext ");
            }
        }
        return text.toStr();
    }

    /** A Throwable's property as its methods read it: null if unset. */
    static Object property(PhpObject object, String name) {
        Object value = PhpRef.deref(object.getProperty(name));
        return value == null ? PhpNull.NULL : value;
    }

    /** Generator: the Iterator methods plus send, throw and getReturn, on the object's PhpGenerator. */
    private static List<PhpFunction> generatorMethods(Registry registry) {
        return List.of(
                registry.method("Generator", "current", false, arguments -> generator(arguments).current()),
                registry.method("Generator", "key", false, arguments -> generator(arguments).key()),
                registry.method("Generator", "next", false, arguments -> {
                    generator(arguments).next();
                    return PhpNull.NULL;
                }),
                registry.method("Generator", "valid", false, arguments -> generator(arguments).valid()),
                registry.method("Generator", "rewind", false, arguments -> {
                    generator(arguments).rewind();
                    return PhpNull.NULL;
                }),
                registry.method("Generator", "send", false,
                        arguments -> generator(arguments).send(Args.get(arguments, 0))),
                registry.method("Generator", "getReturn", false, arguments -> generator(arguments).getReturn()),
                registry.method("Generator", "throw", false, arguments -> generator(arguments).throwInto(
                        new pl.codeloom.php.runtime.PhpException((PhpObject) Args.get(arguments, 0)))),
                registry.method("Generator", "__debugInfo", false, arguments -> {
                    PhpArray info = new PhpArray();
                    info.put(Str.of("function"), Str.of(generator(arguments).getFunctionName()));
                    return info;
                }));
    }

    private static pl.codeloom.php.runtime.PhpGenerator generator(Object[] arguments) {
        return (pl.codeloom.php.runtime.PhpGenerator) ((PhpObject) arguments[PhpFunction.ARG_THIS]).getInternal();
    }

    private static Object property(Object[] arguments, String name) {
        Object value = ((PhpObject) arguments[PhpFunction.ARG_THIS]).getProperty(name);
        return value == null ? PhpNull.NULL : value;
    }
}
