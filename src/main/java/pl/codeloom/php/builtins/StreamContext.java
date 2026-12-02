package pl.codeloom.php.builtins;

import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.StreamContextCore;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.PhpObject;
import pl.codeloom.php.runtime.PhpRef;

/**
 * The stream context functions (ext/standard/streamsfuncs.c) on Truffle PHP: Args parses, the shared core's
 * {@link StreamContextCore} (php_stream_context: options by wrapper, then by name, and its "stream-context"
 * resource) does the rest, as it does for B1.
 */
final class StreamContext {
    private StreamContext() {
    }

    /**
     * php_stream_context_from_zval for a function's context parameter (Z_PARAM_RESOURCE_OR_NULL, index 0-based):
     * the context given, or the default one (none with nocontext).
     */
    static StreamContextCore fromArgument(PhpContext context, Object[] a, int index, String function, String parameter,
                                          boolean nocontext) {
        return StreamContextCore.fromArgument(TruffleCoreHost.of(context), Args.get(a, index, PhpNull.NULL), function,
                index + 1, parameter, nocontext);
    }

    static void register(Registry r) {
        r.fn("stream_context_create", (context, a) -> {
            Object options = PhpRef.deref(Args.get(a, 0, PhpNull.NULL));
            Object params = PhpRef.deref(Args.get(a, 1, PhpNull.NULL));
            return StreamContextCore.create(TruffleCoreHost.of(context),
                    options == PhpNull.NULL ? null : Args.array(a, 0, "stream_context_create", "options"),
                    params == PhpNull.NULL ? null : Args.array(a, 1, "stream_context_create", "params"));
        });
        r.fn("stream_context_get_options", (context, a) -> StreamContextCore.decode(TruffleCoreHost.of(context),
                Args.get(a, 0, PhpNull.NULL), "stream_context_get_options").options());
        r.fn("stream_context_set_option", (context, a) -> StreamContextCore.setOption(TruffleCoreHost.of(context),
                Args.count(a), Args.get(a, 0, PhpNull.NULL), Args.get(a, 1), Args.get(a, 2, PhpNull.NULL), Args.has(a, 3),
                Args.get(a, 3, PhpNull.NULL)));
        r.fn("stream_context_set_options", (context, a) -> {
            StreamContextCore target = StreamContextCore.decode(TruffleCoreHost.of(context), Args.get(a, 0,
                    PhpNull.NULL), "stream_context_set_options");
            target.setOptions(Args.array(a, 1, "stream_context_set_options", "options"));
            return Boolean.TRUE;
        });
        r.fn("stream_context_get_default", (context, a) -> {
            Object options = PhpRef.deref(Args.get(a, 0, PhpNull.NULL));
            return StreamContextCore.getDefault(TruffleCoreHost.of(context),
                    options == PhpNull.NULL ? null : Args.array(a, 0, "stream_context_get_default", "options"));
        });
        r.fn("stream_context_set_default", (context, a) -> StreamContextCore.getDefault(TruffleCoreHost.of(context),
                Args.array(a, 0, "stream_context_set_default", "options")));
    }

    /** zend_zval_type_name, for TypeError messages. */
    static String typeName(Object value) {
        if (value instanceof PhpObject object) {
            return object.getPhpClass().getName();
        }
        return switch (Convert.typeName(value)) {
            case "integer" -> "int";
            case "double" -> "float";
            case "boolean" -> "bool";
            case "NULL" -> "null";
            default -> Convert.typeName(value);
        };
    }
}
