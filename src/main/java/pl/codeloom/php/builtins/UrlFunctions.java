package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.UrlCore;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.Str;

import java.util.ArrayList;

/** parse_url, parse_str and http_build_query: Truffle PHP's parameters over the shared core's UrlCore. */
final class UrlFunctions {
    private UrlFunctions() {
    }

    static final int SCHEME = UrlCore.SCHEME;
    static final int HOST = UrlCore.HOST;
    static final int USER = UrlCore.USER;
    static final int PASS = UrlCore.PASS;
    static final int PATH = UrlCore.PATH;
    static final int QUERY = UrlCore.QUERY;

    /**
     * php_url_parse_ex2 for FILTER_VALIDATE_URL: the components in UrlCore's order (TruffleStrings, the port a
     * Long; null where absent), or null when the URL is seriously malformed.
     */
    @TruffleBoundary
    static Object[] parse(byte[] url) {
        Object[] parts = UrlCore.parse(url);
        if (parts != null) {
            for (int i = 0; i < parts.length; i++) {
                if (parts[i] instanceof byte[] bytes) {
                    parts[i] = Str.of(bytes);
                }
            }
        }
        return parts;
    }

    /** parse_url() of a string and a component (-1: all), for the stream wrappers. */
    @TruffleBoundary
    static Object parseUrl(TruffleString url, long component) {
        return UrlCore.parseUrl(TruffleCoreHost.AMBIENT, Str.readBytes(url), component);
    }

    /** parse_url(string $url, int $component = -1). */
    @TruffleBoundary
    static Object parseUrl(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] url = CoreArgs.string(host, Args.get(a, 0, PhpNull.NULL), "parse_url", 1, "url");
        long component = Args.has(a, 1) ? CoreArgs.integer(host, Args.get(a, 1), "parse_url", 2, "component") : -1;
        return UrlCore.parseUrl(host, url, component);
    }

    /** parse_str(string $string, array &$result): the variables through filter.default (FilterFunctions). */
    @TruffleBoundary
    static Object parseStr(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] query = CoreArgs.string(host, Args.get(a, 0, PhpNull.NULL), "parse_str", 1, "string");
        UrlCore.parseStr(host, query, parsed -> FilterFunctions.parsedString(context, (PhpArray) parsed,
                Args.ref(a, 1)));
        return PhpNull.NULL;
    }

    /** The request's $_GET or $_POST variables from a query (PARSE_GET: its warnings are not raised). */
    @TruffleBoundary
    static PhpArray parseQuery(PhpContext context, byte[] query) {
        return (PhpArray) UrlCore.parseQuery(TruffleCoreHost.of(context), query, new ArrayList<>());
    }

    /** http_build_query(array|object $data, string $numeric_prefix = "", ?string $arg_separator, int $encoding_type). */
    @TruffleBoundary
    static TruffleString httpBuildQuery(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        Object data = Args.get(a, 0, PhpNull.NULL);
        if (!(data instanceof PhpArray) && !host.isObject(data)) {
            throw CoreArgs.typeError(host, "http_build_query", 1, "data", "array", data);
        }
        byte[] prefix = Args.has(a, 1) ? CoreArgs.string(host, Args.get(a, 1), "http_build_query", 2,
                "numeric_prefix") : null;
        byte[] separator = Args.has(a, 2) ? CoreArgs.nullableString(host, Args.get(a, 2), "http_build_query", 3,
                "arg_separator") : null;
        long encoding = Args.has(a, 3) ? CoreArgs.integer(host, Args.get(a, 3), "http_build_query", 4,
                "encoding_type") : 1;
        return Str.of(UrlCore.buildQuery(host, data, prefix, separator, encoding));
    }
}
