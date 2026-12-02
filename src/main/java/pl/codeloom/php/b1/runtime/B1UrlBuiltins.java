package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.UrlCore;

/**
 * parse_url(), parse_str() and http_build_query() on B1: zend_parse_parameters through the shared CoreArgs, the
 * bodies the shared UrlCore (Truffle PHP's UrlFunctions runs the same ones). An argument whose conversion runs PHP
 * code (an object's __toString, a deprecation's handler) has the arguments held meanwhile, as php-src's frame holds
 * them. parse_str() is the two-argument form PHP 8 has (its one-argument call is an ArgumentCountError).
 */
final class B1UrlBuiltins extends B1Module {
    private static final int PARSE_URL = 0, PARSE_STR = 1, HTTP_BUILD_QUERY = 2;

    static void register(B1BuiltinRegistry.Builder b) {
        B1UrlBuiltins m = new B1UrlBuiltins();
        b.add("parse_url", m, PARSE_URL);
        b.add("parse_str", m, PARSE_STR);
        b.add("http_build_query", m, HTTP_BUILD_QUERY);
    }

    private static boolean isText(Object value) {
        return value instanceof B1Bytes || value instanceof String;
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            case PARSE_URL -> parseUrl(ctx, fn, args);
            case PARSE_STR -> parseStr(ctx, fn, args);
            case HTTP_BUILD_QUERY -> buildQuery(ctx, fn, args);
            default -> throw new IllegalStateException(fn.name);
        };
    }

    /** parse_url(string $url, int $component = -1). */
    private static Object parseUrl(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (isText(args[0]) && (!has(args, 1) || args[1] instanceof Long))
            return UrlCore.parseUrl(host(ctx), B1Bytes.bytes(args[0]), lng(ctx, fn, args, 1, -1));
        Object[] held = hold(args[0], has(args, 1) ? args[1] : null);
        Object result = null;
        Throwable pending = null;
        try {
            byte[] url = str(ctx, fn, args[0], 0);
            converted(ctx, held, 0);
            result = UrlCore.parseUrl(host(ctx), url, lng(ctx, fn, args, 1, -1));
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    /** parse_str(string $string, array &$result): the result is assigned, then the parse's warnings follow. */
    private static Object parseStr(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object place = args[1];
        if (isText(args[0])) {
            UrlCore.parseStr(host(ctx), B1Bytes.bytes(args[0]), parsed -> assign(ctx, place, parsed));
            return null;
        }
        Object[] held = hold(args[0]);
        Throwable pending = null;
        try {
            byte[] query = str(ctx, fn, args[0], 0);
            converted(ctx, held, 0);
            UrlCore.parseStr(host(ctx), query, parsed -> assign(ctx, place, parsed));
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(release(ctx, held, pending));
        return null;
    }

    /** http_build_query(array|object $data, string $numeric_prefix = "", ?string $arg_separator, int $encoding_type). */
    private static Object buildQuery(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object data = args[0];
        if (!(data instanceof B1Array || data instanceof B1Object || data instanceof B1Closure))
            throw typeError(ctx, fn, 0, "array", data);
        Object[] held = hold(data, arg(args, 1), arg(args, 2), arg(args, 3));
        Object result = null;
        Throwable pending = null;
        try {
            byte[] prefix = has(args, 1) ? str(ctx, fn, args[1], 1) : null;
            converted(ctx, held, 1);
            byte[] separator = nullableStr(ctx, fn, args, 2);
            converted(ctx, held, 2);
            long encoding = lng(ctx, fn, args, 3, 1);
            result = text(UrlCore.buildQuery(host(ctx), data, prefix, separator, encoding));
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(release(ctx, held, pending));
        return result;
    }
}
