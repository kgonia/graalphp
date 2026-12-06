package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.PackCore;

import java.util.Arrays;

/**
 * pack() and unpack() on B1: zend_parse_parameters through the shared CoreArgs, the bodies the shared PackCore
 * (Truffle PHP's Pack runs the same ones). pack() converts its values as it packs them (an object's __toString, a
 * conversion's warning), so they are held throughout, as php-src's frame holds them; a '*' string code's argument
 * goes once converted in place.
 */
final class B1BinaryBuiltins extends B1Module {
    private static final int PACK = 0, UNPACK = 1;

    static void register(B1BuiltinRegistry.Builder b) {
        B1BinaryBuiltins m = new B1BinaryBuiltins();
        b.add("pack", m, PACK);
        b.add("unpack", m, UNPACK);
    }

    private static boolean isText(Object value) {
        return value instanceof B1Bytes || value instanceof String;
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            case PACK -> pack(ctx, fn, args);
            case UNPACK -> unpack(ctx, fn, args);
            default -> throw new IllegalStateException(fn.name);
        };
    }

    /** pack(string $format, mixed ...$values). */
    private static Object pack(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object[] values = hold(Arrays.copyOfRange(args, 1, args.length));
        Object[] format = hold(args[0]);
        Object result = null;
        Throwable pending = null;
        try {
            byte[] bytes = str(ctx, fn, args[0], 0);
            converted(ctx, format, 0);
            result = text(PackCore.pack(host(ctx), bytes, values));
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, values, pending);
        B1Thrown.propagate(release(ctx, format, pending));
        return result;
    }

    /** unpack(string $format, string $string, int $offset = 0). */
    private static Object unpack(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (isText(args[0]) && isText(args[1]) && (!has(args, 2) || args[2] instanceof Long))
            return PackCore.unpack(host(ctx), B1Bytes.bytes(args[0]), B1Bytes.bytes(args[1]), lng(ctx, fn, args, 2, 0));
        Object[] held = hold(args[0], args[1], arg(args, 2));
        Object result = null;
        Throwable pending = null;
        try {
            byte[] format = str(ctx, fn, args[0], 0);
            converted(ctx, held, 0);
            byte[] data = str(ctx, fn, args[1], 1);
            converted(ctx, held, 1);
            result = PackCore.unpack(host(ctx), format, data, lng(ctx, fn, args, 2, 0));
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }
}
