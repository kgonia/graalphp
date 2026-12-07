package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CookieCore;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.DateCore;
import pl.codeloom.php.core.FileCore;
import pl.codeloom.php.core.PhpHost;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.core.StreamCore;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The web SAPI functions of W5-7 (ext/standard/head.c's setcookie() and setrawcookie(), php -S's getallheaders(),
 * apache_request_headers() and apache_response_headers()) and the ext/standard and Core functions next to them:
 * error_log(), sleep(), usleep(), get_defined_constants() and get_loaded_extensions().
 */
final class B1WebBuiltins extends B1Module {
    private static final int SETCOOKIE = 1, SETRAWCOOKIE = 2, ERROR_LOG = 3, SLEEP = 4, USLEEP = 5,
            GET_DEFINED_CONSTANTS = 6, GET_LOADED_EXTENSIONS = 7, GETALLHEADERS = 8, APACHE_RESPONSE_HEADERS = 9;

    private static final B1WebBuiltins MODULE = new B1WebBuiltins();

    static void register(B1BuiltinRegistry.Builder b) {
        b.add("setcookie", MODULE, SETCOOKIE);
        b.add("setrawcookie", MODULE, SETRAWCOOKIE);
        b.add("error_log", MODULE, ERROR_LOG);
        b.add("sleep", MODULE, SLEEP);
        b.add("usleep", MODULE, USLEEP);
        b.add("get_defined_constants", MODULE, GET_DEFINED_CONSTANTS);
        b.add("get_loaded_extensions", MODULE, GET_LOADED_EXTENSIONS);
    }

    /** php -S's functions (sapi/cli/php_cli_server.c), which only a web SAPI host's requests have. */
    static void registerSapi(B1BuiltinRegistry.Builder b) {
        b.addSapi("getallheaders", MODULE, GETALLHEADERS);
        b.addSapi("apache_request_headers", MODULE, GETALLHEADERS);
        b.addSapi("apache_response_headers", MODULE, APACHE_RESPONSE_HEADERS);
    }

    @Override
    protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = dispatch(ctx, fn, args);
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = release(ctx, held, pending);
        if (pending != null) {
            throw abandon(ctx, result, pending);
        }
        return result;
    }

    private static Object dispatch(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case SETCOOKIE:
            case SETRAWCOOKIE:
                return setcookie(ctx, fn, args, fn.id == SETRAWCOOKIE);
            case ERROR_LOG:
                return errorLog(ctx, fn, args);
            case SLEEP: {
                long seconds = lng(ctx, fn, args[0], 0);
                if (seconds < 0) throw valueError(ctx, fn, 0, "must be greater than or equal to 0");
                // php_sleep((unsigned int) num): the seconds left when a signal (here an interrupt) ends it early
                return sleep(seconds & 0xFFFFFFFFL, 1000L);
            }
            case USLEEP: {
                long micros = lng(ctx, fn, args[0], 0);
                if (micros < 0) throw valueError(ctx, fn, 0, "must be greater than or equal to 0");
                long left = (micros & 0xFFFFFFFFL);
                try {
                    Thread.sleep(left / 1000, (int) (left % 1000) * 1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
            case GET_DEFINED_CONSTANTS:
                return ctx.definedConstants(bool(ctx, fn, args, 0, false));
            case GET_LOADED_EXTENSIONS: {
                // B1 loads no zend_extension (the reference's is Zend OPcache, which B1 is not)
                if (bool(ctx, fn, args, 0, false)) return new B1Array(0);
                B1Array names = new B1Array(B1CoreBuiltins.LOADED_EXTENSIONS.size());
                for (String name : B1CoreBuiltins.LOADED_EXTENSIONS) names.append(ctx, B1Bytes.ofUtf8(name));
                return names;
            }
            case GETALLHEADERS: {
                List<byte[][]> headers = state(ctx).requestHeaders;
                B1Array result = new B1Array(headers.size());
                for (byte[][] header : headers) result.put(ctx, B1Bytes.wrap(header[0].clone()), B1Bytes.wrap(header[1].clone()));
                return result;
            }
            case APACHE_RESPONSE_HEADERS:
                return responseHeaders(ctx);
            default:
                throw new IllegalStateException(fn.name);
        }
    }

    /** php_sleep: the whole seconds still to sleep when interrupted, else 0. */
    private static Object sleep(long seconds, long unit) {
        long end = System.nanoTime() + seconds * unit * 1_000_000L;
        try {
            Thread.sleep(seconds * unit);
            return 0L;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            long left = end - System.nanoTime();
            return left <= 0 ? 0L : (left + 999_999_999L) / 1_000_000_000L;
        }
    }

    /**
     * php_setcookie_common: name, value, then the expiry or the options array (exactly three arguments then), path,
     * domain, secure, httponly; true when the line went to the SAPI.
     */
    private static Object setcookie(B1RequestContext ctx, B1Builtin fn, Object[] args, boolean raw) {
        PhpHost host = host(ctx);
        byte[] name = str(ctx, fn, args[0], 0);
        byte[] value = has(args, 1) ? str(ctx, fn, args[1], 1) : null;
        B1Array options = has(args, 2) && args[2] instanceof B1Array array ? array : null;
        long expires = has(args, 2) && options == null
                ? CoreArgs.integer(host, args[2], fn.name, 3, fn.paramName(2), "array|int") : 0L;
        byte[] path = has(args, 3) ? str(ctx, fn, args[3], 3) : null;
        byte[] domain = has(args, 4) ? str(ctx, fn, args[4], 4) : null;
        boolean secure = bool(ctx, fn, args, 5, false);
        boolean httponly = bool(ctx, fn, args, 6, false);
        byte[] samesite = null;
        boolean partitioned = false;
        if (options != null) {
            int count = 0;
            for (int i = 0; i < args.length; i++) if (args[i] != B1Callable.OMITTED) count = i + 1;
            if (count > 3) {
                throw (B1Thrown) host.error("ArgumentCountError", fn.name + "(): Expects exactly 3 arguments when "
                        + "argument #3 ($expires_or_options) is an array");
            }
            // php_head_parse_cookie_options_array
            for (int p = host.first(options); p >= 0; p = host.next(options, p)) {
                Object key = host.keyAt(options, p);
                Object option = host.valueAt(options, p);
                if (key instanceof Long) {
                    throw (B1Thrown) host.error("ValueError", fn.name + "(): option array cannot have numeric keys");
                }
                String k = pl.codeloom.php.core.Ascii.lower(new String(host.bytes(key), StandardCharsets.ISO_8859_1));
                switch (k) {
                    case "expires" -> expires = (Long) ctx.castLong(option);
                    case "path" -> path = host.toBytes(option);
                    case "domain" -> domain = host.toBytes(option);
                    case "secure" -> secure = B1RequestContext.truth(option);
                    case "httponly" -> httponly = B1RequestContext.truth(option);
                    case "samesite" -> samesite = host.toBytes(option);
                    case "partitioned" -> partitioned = B1RequestContext.truth(option);
                    default -> throw (B1Thrown) host.error("ValueError", fn.name + "(): option \""
                            + cText(host.bytes(key)) + "\" is invalid");
                }
            }
        }
        byte[] line = CookieCore.setCookieLine(host, fn.name, new CookieCore.Cookie(name, value, expires, path, domain,
                secure, httponly, samesite, partitioned), !raw, System.currentTimeMillis() / 1000);
        return B1CoreBuiltins.addHeader(ctx, line);
    }

    /** %s of a C string in a message: the bytes before the first NUL, as UTF-8 text. */
    private static String cText(byte[] s) {
        int n = 0;
        while (n < s.length && s[n] != 0) n++;
        return new String(s, 0, n, StandardCharsets.UTF_8);
    }

    /**
     * error_log(message, type, destination, headers) (_php_error_log_ex): 0 logs as php_log_err (the error_log
     * setting's file with a timestamp, else the SAPI's log), 3 appends to destination, 4 is the SAPI's log; 2 is
     * php-src's ValueError. Mail (1) B1 does not send.
     */
    private static Object errorLog(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        PhpHost host = host(ctx);
        byte[] message = str(ctx, fn, args[0], 0);
        long type = lng(ctx, fn, args, 1, 0L);
        byte[] destination = has(args, 2) && args[2] != null ? str(ctx, fn, args[2], 2) : null;
        String path = destination == null ? null : FileCore.path(host, destination, fn.name, 3, "destination");
        if (has(args, 3) && args[3] != null) str(ctx, fn, args[3], 3);
        switch ((int) type) {
            case 1:
                throw ctx.unsupported("error_log() with message_type 1 (mail)");
            case 2:
                throw (B1Thrown) host.error("ValueError", "TCP/IP option is not available for error logging");
            case 3: {
                if (path == null) path = "";
                PhpStream stream = StreamCore.open(host, fn.name, path, "a");
                if (stream == null) return Boolean.FALSE;
                int written;
                try {
                    written = stream.write(message);
                } finally {
                    StreamCore.close(host, stream);
                }
                return written == message.length;
            }
            case 4:
                ctx.sapiLog(message);
                return Boolean.TRUE;
            default:
                logError(ctx, message);
                return Boolean.TRUE;
        }
    }

    /**
     * php_log_err_with_severity: the error_log setting's file gets "[d-M-Y H:i:s e] message" and PHP_EOL (opened
     * O_CREAT|O_APPEND); without one (or when it can't be opened) the SAPI logs the message.
     */
    static void logError(B1RequestContext ctx, byte[] message) {
        String file = ctx.iniValue("error_log");
        if (!file.isEmpty()) {
            PhpHost host = host(ctx);
            PhpStream stream = StreamCore.openQuietly(host, file, "a");
            if (stream != null) {
                try {
                    String time = DateCore.formatLocal(host, "d-M-Y H:i:s e", System.currentTimeMillis() / 1000);
                    byte[] stamp = ("[" + time + "] ").getBytes(StandardCharsets.UTF_8);
                    byte[] line = new byte[stamp.length + message.length + 1];
                    System.arraycopy(stamp, 0, line, 0, stamp.length);
                    System.arraycopy(message, 0, line, stamp.length, message.length);
                    line[line.length - 1] = '\n';
                    stream.write(line);
                } finally {
                    StreamCore.close(host, stream);
                }
                return;
            }
        }
        ctx.sapiLog(message);
    }

    /**
     * php -S's apache_response_headers(): each header line as name => value (the name without trailing blanks, the
     * value after the colon's blanks; a later line of the same name replaces the earlier one's value).
     */
    private static Object responseHeaders(B1RequestContext ctx) {
        List<byte[]> lines = state(ctx).responseHeaders;
        B1Array result = new B1Array(lines.size());
        for (byte[] line : lines) {
            int colon = -1;
            for (int i = 0; i < line.length && colon < 0; i++) if (line[i] == ':') colon = i;
            if (colon <= 0) continue;
            int length = colon;
            while (length > 0 && (line[length - 1] == ' ' || line[length - 1] == '\t')) length--;
            if (length == 0) continue;
            int at = colon + 1;
            while (at < line.length && (line[at] == ' ' || line[at] == '\t')) at++;
            result.put(ctx, B1Bytes.wrap(java.util.Arrays.copyOf(line, length)),
                    B1Bytes.wrap(java.util.Arrays.copyOfRange(line, at, line.length)));
        }
        return result;
    }
}
