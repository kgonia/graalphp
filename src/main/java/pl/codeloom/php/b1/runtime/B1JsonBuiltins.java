package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.JsonCore;

/** ext/json on B1: zend_parse_parameters here, the shared core's {@link JsonCore} (Truffle PHP's too) for the rest. */
final class B1JsonBuiltins extends B1Module {
    private static final int ENCODE = 0, DECODE = 1, LAST_ERROR = 2, LAST_ERROR_MSG = 3;

    static void register(B1BuiltinRegistry.Builder b) {
        B1JsonBuiltins m = new B1JsonBuiltins();
        b.add("json_encode", m, ENCODE);
        b.add("json_decode", m, DECODE);
        b.add("json_last_error", m, LAST_ERROR);
        b.add("json_last_error_msg", m, LAST_ERROR_MSG);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case ENCODE: {
                long flags = lng(ctx, fn, args, 1, 0);
                long depth = lng(ctx, fn, args, 2, 512);
                return JsonCore.encode(host(ctx), args[0], flags, depth);
            }
            case DECODE: {
                byte[] json = str(ctx, fn, args[0], 0);
                Boolean assoc = has(args, 1) && args[1] != null
                        ? (Boolean) CoreArgs.bool(host(ctx), args[1], fn.name, 2, fn.paramName(1)) : null;
                long depth = lng(ctx, fn, args, 2, 512);
                long flags = lng(ctx, fn, args, 3, 0);
                return JsonCore.decode(host(ctx), json, assoc, depth, flags);
            }
            case LAST_ERROR: return JsonCore.lastError(host(ctx));
            case LAST_ERROR_MSG: return text(JsonCore.lastErrorMessage(host(ctx)));
            default: throw new IllegalStateException(fn.name);
        }
    }
}
