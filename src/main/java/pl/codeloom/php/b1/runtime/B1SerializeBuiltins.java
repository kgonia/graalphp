package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.Resources;
import pl.codeloom.php.core.SerializeCore;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ext/standard's serialize() and unserialize() on B1: zend_parse_parameters here, the shared core's
 * {@link SerializeCore} (Truffle PHP's too) for the rest, and the __PHP_Incomplete_Class unserialize() makes.
 */
final class B1SerializeBuiltins extends B1Module {
    private static final int SERIALIZE = 0, UNSERIALIZE = 1;

    static void register(B1BuiltinRegistry.Builder b) {
        B1SerializeBuiltins m = new B1SerializeBuiltins();
        b.add("serialize", m, SERIALIZE);
        b.add("unserialize", m, UNSERIALIZE);
        b.addClass(SerializeCore.INCOMPLETE_CLASS, B1SerializeBuiltins::incompleteClass);
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        return fn.id == SERIALIZE ? SerializeCore.serialize(host(ctx), a) : run(ctx, fn, new Object[] {a});
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case SERIALIZE: return SerializeCore.serialize(host(ctx), args[0]);
            case UNSERIALIZE: return unserialize(ctx, fn, args);
            default: throw new IllegalStateException(fn.name);
        }
    }

    /**
     * unserialize(string $data, array $options = []): the arguments are held while PHP code may run (a __toString
     * converting $data or an allowed_classes entry, the magic methods), the result is owned.
     */
    private static Object unserialize(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        boolean given = has(args, 1);
        Object options = given ? args[1] : null;
        Object[] held = hold(args[0], options);
        Object result = null;
        Throwable pending = null;
        try {
            byte[] data = str(ctx, fn, args[0], 0);
            converted(ctx, held, 0);
            if (given && !(options instanceof B1Array)) throw typeError(ctx, fn, 1, "array", options);
            result = SerializeCore.unserialize(host(ctx), data, options);
        } catch (RuntimeException | Error ex) {
            pending = ex;
        }
        pending = release(ctx, held, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(ctx, result, pending));
        return result;
    }

    /**
     * ini_set() of a setting SerializeCore reads on each call: 1 to store it, 0 when php-src refuses the value
     * (OnSetSerializePrecision below -1: ini_set() is false), -1 for any other setting. A number B1 would have to
     * parse as zend_ini_parse_quantity warns about (not a plain decimal) is declined.
     */
    static int iniSetting(B1RequestContext ctx, String name, String value) {
        switch (name) {
            case "serialize_precision":
            case "unserialize_max_depth":
                if (!value.matches("-?[0-9]{1,18}")) throw ctx.unsupported("ini_set(\"" + name + "\", \"" + value + "\")");
                return name.equals("serialize_precision") && Long.parseLong(value) < -1 ? 0 : 1;
            case "unserialize_callback_func":
                return 1;
            default:
                return -1;
        }
    }

    /**
     * __PHP_Incomplete_Class (PHP_IC_ENTRY): its objects are {@link B1IncompleteObject}s that only unserialize()
     * makes here; {@code new __PHP_Incomplete_Class} (which php-src allows) B1 declines.
     */
    static B1RequestContext.ClassDef incompleteClass() {
        B1Callable decline = new B1Callable(new boolean[0], new String[0]) {
            private RuntimeException decline(B1RequestContext ctx) { return ctx.unsupported("new " + SerializeCore.INCOMPLETE_CLASS); }
            @Override public Object invoke0(B1RequestContext ctx, B1Object self) { throw decline(ctx); }
            @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { throw decline(ctx); }
            @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { throw decline(ctx); }
            @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { throw decline(ctx); }
        };
        decline.display = SerializeCore.INCOMPLETE_CLASS + "::__construct";
        return new B1RequestContext.ClassDef(SerializeCore.INCOMPLETE_CLASS, List.of(), Map.of("__construct", decline));
    }

    /**
     * Whether the reference php-cli has a built-in class, interface or trait of the folded name (php-classes.txt:
     * get_declared_classes(), get_declared_interfaces() and get_declared_traits() at its start): unserialize()
     * naming one B1 doesn't define declines rather than make an incomplete object of it.
     */
    static boolean builtinClass(String lower) {
        return PhpClasses.NAMES.contains(lower);
    }

    private static final class PhpClasses {
        static final Set<String> NAMES = Set.copyOf(Arrays.stream(new String(Resources.read("php-classes.txt"),
                StandardCharsets.US_ASCII).split("\n")).filter(line -> !line.isEmpty()).toList());
    }
}
