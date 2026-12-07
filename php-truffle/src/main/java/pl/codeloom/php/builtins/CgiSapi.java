package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.runtime.ArrayKey;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.SourceLocation;
import pl.codeloom.php.runtime.Str;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The CGI SAPI (php.Sapi=cgi), as a server runs a script per request: the request comes as CGI variables in the
 * environment and the body on stdin; the response goes to stdout as a CGI response, the header block (a Status
 * line, then the headers) before the first byte of output. The embedder (launcher.HttpMain) speaks HTTP.
 */
public final class CgiSapi {
    private CgiSapi() {
    }

    /** Fills $_GET, $_POST, $_COOKIE and $_REQUEST (request_order "GP") from the request. */
    @TruffleBoundary
    public static void installRequest(PhpContext context, Map<String, String> environment, byte[] body) {
        PhpArray get = UrlFunctions.parseQuery(context, Str.readBytes(Str.of(environment.getOrDefault("QUERY_STRING", ""))));
        PhpArray post = new PhpArray();
        String contentType = Str.lower(environment.getOrDefault("CONTENT_TYPE", ""));
        if (contentType.startsWith("application/x-www-form-urlencoded")) {
            post = UrlFunctions.parseQuery(context, body);
        }
        PhpArray cookies = new PhpArray();
        for (String cookie : environment.getOrDefault("HTTP_COOKIE", "").split(";")) {
            int eq = cookie.indexOf('=');
            if (eq > 0) {
                String name = cookie.substring(0, eq).trim();
                Object key = ArrayKey.of(Str.of(name));
                if (!name.isEmpty() && !cookies.containsKey(key)) {
                    cookies.put(key, StringFunctions.urldecode(Str.of(cookie.substring(eq + 1).trim()), true));
                }
            }
        }
        // with filter.default, the superglobals have the values through the default filter, ext/filter the raw ones
        PhpArray getVariables = FilterFunctions.registeredArray(context, get, key -> true);
        PhpArray postVariables = FilterFunctions.registeredArray(context, post, key -> true);
        PhpArray request = getVariables.copy();
        for (int p = postVariables.firstPosition(); p >= 0; p = postVariables.nextPosition(p)) {
            request.put(postVariables.keyAt(p), postVariables.valueAt(p));
        }
        context.globalRef("_GET").set(getVariables);
        context.globalRef("_POST").set(postVariables);
        context.globalRef("_COOKIE").set(FilterFunctions.registeredArray(context, cookies, key -> true));
        context.globalRef("_REQUEST").set(request);
        // ext/filter's copies: one exists once a variable went through the input filter, even a variable whose
        // name registers nothing ("=x")
        FilterFunctions.Input input = context.builtinState().filterInput;
        input.get = anyFiltered(environment.getOrDefault("QUERY_STRING", ""), false) ? FilterFunctions.Input.kept(get)
                : null;
        input.post = body.length > 0 && contentType.startsWith("application/x-www-form-urlencoded")
                ? FilterFunctions.Input.kept(post) : null;
        input.cookie = anyFiltered(environment.getOrDefault("HTTP_COOKIE", ""), true)
                ? FilterFunctions.Input.kept(cookies) : null;
    }

    /**
     * Whether php_default_treat_data passes a variable of the query string (or Cookie header) to the input filter:
     * a token between separators that isn't empty; for a cookie, one with a name after the leading whitespace.
     */
    private static boolean anyFiltered(String input, boolean cookie) {
        for (String token : input.split(cookie ? ";" : "&")) {
            int start = 0;
            while (cookie && start < token.length() && " \t\n\u000b\f\r".indexOf(token.charAt(start)) >= 0) {
                start++;
            }
            if (start < token.length() && !(cookie && token.charAt(start) == '=')) {
                return true;
            }
        }
        return false;
    }

    /** The response's status and headers, as header(), setcookie() and http_response_code() leave them. */
    public static final class Response {
        private int status = 200;
        /** Header lines ("Name: value") in the order set. */
        private final List<String> headers = new ArrayList<>();
        private boolean sent;
        /** Where the output that sent the headers started (php_output_header); null outside PHP code. */
        private SourceLocation outputStart;

        public boolean isSent() {
            return sent;
        }

        public SourceLocation outputStart() {
            return outputStart;
        }

        public int status() {
            return status;
        }

        public void setStatus(int status) {
            this.status = status;
        }

        public List<String> headers() {
            return headers;
        }

        /** header(): php-src's sapi_header_op for SAPI_HEADER_REPLACE / ADD. */
        @TruffleBoundary
        public void header(String line, boolean replace, int code) {
            String header = line.stripTrailing();
            if (header.regionMatches(true, 0, "HTTP/", 0, 5)) {
                String[] parts = header.split(" ", 3);
                if (parts.length > 1 && parts[1].matches("\\d{3}")) {
                    status = Integer.parseInt(parts[1]);
                }
                return;
            }
            int colon = header.indexOf(':');
            if (colon <= 0 || header.indexOf('\n') >= 0 || header.indexOf('\r') >= 0) {
                return;
            }
            String name = header.substring(0, colon).trim();
            String value = header.substring(colon + 1).trim();
            if (name.equalsIgnoreCase("Status")) {
                if (value.length() >= 3 && value.substring(0, 3).matches("\\d{3}")) {
                    status = Integer.parseInt(value.substring(0, 3));
                }
                return;
            }
            if (name.equalsIgnoreCase("Location") && code == 0 && status != 201 && (status < 300 || status > 399)) {
                status = 302;
            }
            if (code > 0) {
                status = code;
            }
            if (replace) {
                remove(name);
            }
            headers.add(name + ": " + value);
        }

        /** header_remove(): one header by name, or all (name null). */
        @TruffleBoundary
        public void remove(String name) {
            if (name == null) {
                headers.clear();
                return;
            }
            headers.removeIf(h -> h.regionMatches(true, 0, name + ":", 0, name.length() + 1));
        }

        /**
         * The CGI header block, once: Status, the headers, a default Content-type, which sapi_send_headers adds to
         * the header list (headers_list() shows it after). start: where the output that sends them started.
         */
        @TruffleBoundary
        public byte[] block(SourceLocation start) {
            sent = true;
            outputStart = start;
            boolean contentType = false;
            for (String header : headers) {
                contentType |= header.regionMatches(true, 0, "Content-Type:", 0, 13);
            }
            if (!contentType) {
                headers.add("Content-type: text/html; charset=UTF-8");
            }
            StringBuilder block = new StringBuilder("Status: ").append(status).append("\r\n");
            for (String header : headers) {
                block.append(header).append("\r\n");
            }
            return block.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1);
        }
    }
}
