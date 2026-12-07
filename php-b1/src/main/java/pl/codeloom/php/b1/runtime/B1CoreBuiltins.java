package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreConstants;

/**
 * Zend/zend_builtin_functions.c and the runtime's own builtins on B1: var_dump, gc_collect_cycles, define,
 * defined, constant, the exception handler, object identity and the class and function lookups.
 */
final class B1CoreBuiltins extends B1Module {
    private static final int GC_COLLECT_CYCLES = 0, VAR_DUMP = 1, SET_EXCEPTION_HANDLER = 2, GET_OBJECT_VARS = 3,
            SPL_OBJECT_ID = 4, SPL_OBJECT_HASH = 5, DEFINE = 6, DEFINED = 7, CONSTANT = 8, FUNCTION_EXISTS = 9,
            CLASS_EXISTS = 10, INTERFACE_EXISTS = 11, TRAIT_EXISTS = 12, ENUM_EXISTS = 13, METHOD_EXISTS = 14,
            PROPERTY_EXISTS = 15, IS_A = 16, IS_SUBCLASS_OF = 17, GET_CLASS_METHODS = 18, PHPVERSION = 19,
            PHP_SAPI_NAME = 20, ZEND_VERSION = 21, EXTENSION_LOADED = 22, IS_CALLABLE = 23, ERROR_REPORTING = 24,
            INI_GET = 25, INI_SET = 26, SET_TIME_LIMIT = 27, HEADER = 28, HEADERS_SENT = 29, HTTP_RESPONSE_CODE = 30,
            GC_ENABLED = 31, IGNORE_USER_ABORT = 32, HEADERS_LIST = 33, HEADER_REMOVE = 34,
            EXIT = 35, SET_ERROR_HANDLER = 36, RESTORE_ERROR_HANDLER = 37, TRIGGER_ERROR = 38, REGISTER_SHUTDOWN_FUNCTION = 39,
            CALL_USER_FUNC = 40, GET_CFG_VAR = 41, PDO_DRIVERS = 42, RESTORE_EXCEPTION_HANDLER = 43;

    static void register(B1BuiltinRegistry.Builder b) {
        B1CoreBuiltins m = new B1CoreBuiltins();
        b.add("gc_collect_cycles", m, GC_COLLECT_CYCLES);
        b.add("pdo_drivers", m, PDO_DRIVERS);
        b.add("var_dump", m, VAR_DUMP);
        b.add("set_exception_handler", m, SET_EXCEPTION_HANDLER);
        b.add("get_object_vars", m, GET_OBJECT_VARS, B1BuiltinRegistry.INTRINSIC);
        b.add("spl_object_id", m, SPL_OBJECT_ID);
        b.add("spl_object_hash", m, SPL_OBJECT_HASH);
        b.add("define", m, DEFINE);
        b.add("defined", m, DEFINED);
        b.add("constant", m, CONSTANT);
        b.add("function_exists", m, FUNCTION_EXISTS);
        b.add("phpversion", m, PHPVERSION);
        b.add("php_sapi_name", m, PHP_SAPI_NAME);
        b.add("zend_version", m, ZEND_VERSION);
        b.add("extension_loaded", m, EXTENSION_LOADED);
        b.add("is_callable", m, IS_CALLABLE);
        b.add("error_reporting", m, ERROR_REPORTING);
        b.add("ini_get", m, INI_GET);
        b.add("get_cfg_var", m, GET_CFG_VAR);
        b.add("ini_set", m, INI_SET);
        b.add("set_time_limit", m, SET_TIME_LIMIT);
        b.add("header", m, HEADER);
        b.add("headers_sent", m, HEADERS_SENT);
        b.add("http_response_code", m, HTTP_RESPONSE_CODE);
        b.add("headers_list", m, HEADERS_LIST);
        b.add("header_remove", m, HEADER_REMOVE);
        b.add("gc_enabled", m, GC_ENABLED);
        b.add("ignore_user_abort", m, IGNORE_USER_ABORT);
        b.add("exit", m, EXIT);
        b.add("die", m, EXIT);
        b.add("set_error_handler", m, SET_ERROR_HANDLER);
        b.add("restore_error_handler", m, RESTORE_ERROR_HANDLER);
        b.add("restore_exception_handler", m, RESTORE_EXCEPTION_HANDLER);
        b.add("trigger_error", m, TRIGGER_ERROR);
        b.add("user_error", m, TRIGGER_ERROR);
        b.add("register_shutdown_function", m, REGISTER_SHUTDOWN_FUNCTION);
        b.add("call_user_func", m, CALL_USER_FUNC);
    }

    /**
     * The extensions loaded in the reference php-cli (PHP 8.5.13's `php -m`, lower case) whose functions B1
     * registers: extension_loaded() is true and phpversion() names the release.
     */
    private static final java.util.Set<String> EXTENSIONS = java.util.Set.of("core", "standard", "pcre", "json",
            "ctype", "date", "hash", "spl", "mbstring", "reflection"
            // W3-3b: an extension B1 now registers is added below its marker
            // W3-3b serialize
            // W3-3b date
            // W3-3b files
            // W3-3b mysqli
            , "mysqli", "pdo", "pdo_mysql", "pdo_sqlite"
            // W3-3b curl
            , "curl"
            // W3-3b misc
            // W3-3b random
            , "random"
            // W3-3b xml
            , "libxml", "dom", "simplexml"
            // W5-8 ext/xml
            , "xml"
            // W4 filter
            , "filter"
            // mysqli's driver: B1's mysqli is mysqlnd's (mysqli_get_client_info() names it)
            , "mysqlnd"
            // W5-7 web production pack
            , "zlib", "openssl", "session"
            );
    /**
     * extension_loaded() / phpversion() of an extension name (case-insensitive, as zend_hash_str_find_ptr_lc). B1 is
     * a php-cli built with {@link #EXTENSIONS} only: the reference's others (fileinfo, iconv, sodium, xml, ...) are
     * not loaded, and their functions, classes and constants do not exist.
     */
    private static boolean loaded(String name) {
        return EXTENSIONS.contains(pl.codeloom.php.core.Ascii.lower(name));
    }

    @Override protected Object run0(B1RequestContext ctx, B1Builtin fn) {
        return switch (fn.id) {
            case GC_COLLECT_CYCLES -> ctx.collectCycles();
            case PDO_DRIVERS -> B1Pdo.drivers(ctx);
            default -> run(ctx, fn, new Object[0]);
        };
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        return switch (fn.id) {
            case VAR_DUMP -> { new B1Dump(ctx).value(a, 0); yield null; }
            case GET_OBJECT_VARS -> {
                if (!(a instanceof B1Object obj)) throw typeError(ctx, fn, 0, "object", a);
                yield obj.publicProperties(ctx);
            }
            case SPL_OBJECT_ID -> {
                if (a instanceof B1Object obj) yield obj.id;
                if (a instanceof B1Closure closure) yield closure.id;
                throw typeError(ctx, fn, 0, "object", a);
            }
            case IS_CALLABLE -> ctx.isCallableAtFrame(a);
            case DEFINED -> ctx.defined(B1Bytes.of(str(ctx, fn, a, 0)).toString());
            case SET_EXCEPTION_HANDLER -> {
                // Z_PARAM_FUNC_OR_NULL: zend_is_callable's reason in the TypeError
                if (a != null) B1ArrayBuiltins.callback(ctx, fn, a, 0, true);
                yield ctx.setExceptionHandler(a);
            }
            default -> run(ctx, fn, new Object[] {a});
        };
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        if (fn.id == VAR_DUMP) {
            B1Dump dump = new B1Dump(ctx);
            dump.value(a, 0);
            dump.value(b, 0);
            return null;
        }
        return run(ctx, fn, new Object[] {a, b});
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            case GC_COLLECT_CYCLES -> ctx.collectCycles();
            case PDO_DRIVERS -> B1Pdo.drivers(ctx);
            case VAR_DUMP -> {
                B1Dump dump = new B1Dump(ctx);
                for (Object value : args) dump.value(value, 0);
                yield null;
            }
            case GET_OBJECT_VARS, SPL_OBJECT_ID, DEFINED, SET_EXCEPTION_HANDLER -> run1(ctx, fn, args[0]);
            case IS_CALLABLE -> isCallable(ctx, fn, args);
            case SPL_OBJECT_HASH -> {
                long id;
                if (args[0] instanceof B1Object obj) id = obj.id;
                else if (args[0] instanceof B1Closure closure) id = closure.id;
                else throw typeError(ctx, fn, 0, "object", args[0]);
                // php_spl_object_hash with SPL_G(hash_mask_init) off: the handle, then zeros
                yield ascii(String.format("%016x", id) + "0000000000000000");
            }
            case DEFINE -> {
                String constant = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                boolean ci = has(args, 2) && bool(ctx, fn, args[2], 2);
                yield ctx.define(constant, args[1], ci);
            }
            case CONSTANT -> ctx.constantByName(B1Bytes.of(str(ctx, fn, args[0], 0)).toString());
            case FUNCTION_EXISTS -> {
                String name = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                if (name.startsWith("\\")) name = name.substring(1);
                yield ctx.hasFunction(ctx.folded(name));
            }
            case PHPVERSION -> {
                if (has(args, 0) && args[0] != null) {
                    String ext = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                    if (!loaded(ext)) yield Boolean.FALSE;
                    // the module's version: mysqlnd's is its client info ("mysqlnd 8.5.x"), the others' PHP's
                    yield ascii(pl.codeloom.php.core.Ascii.lower(ext).equals("mysqlnd")
                            ? "mysqlnd " + CoreConstants.PHP_VERSION : CoreConstants.PHP_VERSION);
                }
                yield ascii(CoreConstants.PHP_VERSION);
            }
            case PHP_SAPI_NAME -> ascii(ctx.sapiName());
            case ZEND_VERSION -> ascii("4.5.12");
            case EXTENSION_LOADED -> loaded(B1Bytes.of(str(ctx, fn, args[0], 0)).toString());
            case ERROR_REPORTING -> {
                long previous = state(ctx).errorReporting;
                if (has(args, 0) && args[0] != null) state(ctx).errorReporting = state(ctx).iniErrorReporting = lng(ctx, fn, args[0], 0);
                yield previous;
            }
            case GET_CFG_VAR -> {
                str(ctx, fn, args[0], 0);
                // The standalone runtime has no startup php.ini file.
                yield false;
            }
            case INI_GET -> ctx.iniGet(B1Bytes.of(str(ctx, fn, args[0], 0)).toString());
            case INI_SET -> {
                String name = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                Object value = args[1];
                byte[] text = value instanceof Boolean flag ? (flag ? new byte[] {'1'} : new byte[0])
                        : value == null ? new byte[0] : str(ctx, fn, value, 1);
                yield ctx.iniSet(name, B1Bytes.of(text).toString());
            }
            case SET_TIME_LIMIT -> { lng(ctx, fn, args[0], 0); yield Boolean.TRUE; }
            case HEADER -> {
                byte[] line = str(ctx, fn, args[0], 0);
                boolean replace = !has(args, 1) || bool(ctx, fn, args[1], 1);
                long code = has(args, 2) ? lng(ctx, fn, args[2], 2) : 0L;
                header(ctx, line, replace, (int) code);
                yield null;
            }
            case HEADERS_SENT -> {
                // php-cli sends its (empty) headers with the first output that reaches the SAPI
                boolean sent = ctx.outputStarted();
                String file = sent ? ctx.outputStartFile() : null;
                if (has(args, 1)) {
                    B1Ref l = ref(args[1]);
                    if (l != null) l.set(ctx, Long.valueOf(sent ? ctx.outputStartLine() : 0));
                }
                if (has(args, 0)) {
                    B1Ref f = ref(args[0]);
                    if (f != null) f.set(ctx, B1Bytes.ofUtf8(file == null ? "" : file));
                }
                yield Boolean.valueOf(sent);
            }
            case HEADERS_LIST -> {
                // SG(sapi_headers).headers: a web SAPI's lines; php-cli's header handler keeps none
                java.util.ArrayList<byte[]> lines = state(ctx).responseHeaders;
                B1Array list = new B1Array(lines.size());
                for (byte[] line : lines) list.append(ctx, B1Bytes.wrap(line.clone()));
                yield list;
            }
            case HEADER_REMOVE -> {
                byte[] line = has(args, 0) && args[0] != null ? str(ctx, fn, args[0], 0) : null;
                headerRemove(ctx, line);
                yield null;
            }
            case HTTP_RESPONSE_CODE -> {
                B1BuiltinState state = state(ctx);
                long code = has(args, 0) ? lng(ctx, fn, args[0], 0) : 0L;
                if (code != 0) {
                    if (ctx.outputStarted()) {
                        String file = ctx.outputStartFile();
                        ctx.diagnostic("Warning", fn.name + "(): Cannot set response code - headers already sent"
                                + (file == null ? "" : " (output started at " + file + ":" + ctx.outputStartLine() + ")"));
                        yield Boolean.FALSE;
                    }
                    if (state.statusLine)
                        ctx.diagnostic("Warning", fn.name + "(): Calling http_response_code() after header('HTTP/...') has no effect");
                    long previous = state.responseCode;
                    state.responseCode = (int) code;
                    yield previous == 0 ? Boolean.TRUE : (Object) previous;
                }
                yield state.responseCode == 0 ? Boolean.FALSE : (Object) state.responseCode;
            }
            case GC_ENABLED -> Boolean.TRUE;
            case EXIT -> {
                Object status = has(args, 0) ? args[0] : null;
                if (status instanceof Boolean flag) status = flag ? 1L : 0L;
                else if (status == null && has(args, 0)) {
                    ctx.diagnostic("Deprecated", fn.name + "(): Passing null to parameter #1 ($status) of type string|int is deprecated");
                    status = 0L;
                } else if (status instanceof Double) status = lng(ctx, fn, status, 0);
                else if (status != null && !(status instanceof Long) && !(status instanceof B1Bytes) && !(status instanceof String))
                    if (status instanceof B1Object object && object.definition().magic(B1Linkage.MAGIC_TO_STRING))
                        status = B1Bytes.of(str(ctx, fn, status, 0));
                    else throw ctx.error("TypeError", fn.name + "(): Argument #1 ($status) must be of type string|int, " + ctx.typeName(status) + " given");
                ctx.exit(status);
                yield null;
            }
            case SET_ERROR_HANDLER -> {
                Object callback = args[0];
                B1ArrayBuiltins.callback(ctx, fn, callback, 0, true);
                long levels = has(args, 1) ? lng(ctx, fn, args[1], 1) : pl.codeloom.php.core.ErrorLevels.E_ALL;
                yield ctx.setErrorHandler(callback, levels);
            }
            case RESTORE_ERROR_HANDLER -> { ctx.restoreErrorHandler(); yield Boolean.TRUE; }
            case RESTORE_EXCEPTION_HANDLER -> { ctx.restoreExceptionHandler(); yield Boolean.TRUE; }
            case TRIGGER_ERROR -> {
                String message = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                long level = has(args, 1) ? lng(ctx, fn, args[1], 1) : pl.codeloom.php.core.ErrorLevels.E_USER_NOTICE;
                if (level != pl.codeloom.php.core.ErrorLevels.E_USER_ERROR && level != pl.codeloom.php.core.ErrorLevels.E_USER_WARNING
                        && level != pl.codeloom.php.core.ErrorLevels.E_USER_NOTICE && level != pl.codeloom.php.core.ErrorLevels.E_USER_DEPRECATED)
                    throw ctx.error("ValueError", fn.name + "(): Argument #2 ($error_level) must be one of E_USER_ERROR, E_USER_WARNING, E_USER_NOTICE, or E_USER_DEPRECATED");
                ctx.userError((int) level, message, fn.name, java.util.Arrays.copyOf(args, has(args, 1) ? 2 : 1));
                yield Boolean.TRUE;
            }
            case REGISTER_SHUTDOWN_FUNCTION -> {
                // php_shutdown_function_entry keeps the fcall_info_cache: a relative callable stays resolved
                B1BoundCallable bound = B1BoundCallable.resolved(ctx, fn, args[0], 0, false);
                if (bound == null) B1ArrayBuiltins.callback(ctx, fn, args[0], 0, false);
                try { ctx.registerShutdownFunction(bound != null ? bound : args[0], java.util.Arrays.copyOfRange(args, 1, args.length)); }
                finally { B1Object.release(ctx, bound); }
                yield null;
            }
            case IGNORE_USER_ABORT -> {
                if (has(args, 0) && args[0] != null) bool(ctx, fn, args[0], 0);
                yield 0L;
            }
            case CALL_USER_FUNC -> callUserFunc(ctx, fn, args);
            default -> throw new IllegalStateException(fn.name);
        };
    }

    private static Object callUserFunc(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        boolean direct = ctx.takeDirectCall(fn);
        B1Frame caller = ctx.frame();
        boolean discard = caller != null && caller.takeDiscard(fn) && direct;
        B1Array extra = ctx.nextNamedExtras;
        ctx.nextNamedExtras = null;
        Object callback = args[0];
        B1Array fwdArgs = null;
        B1RequestContext.ResolvedCallable relative = null;
        try {
            relative = ctx.resolveRelativeCallable(fn, callback, 0);
            if (relative == null) B1ArrayBuiltins.callback(ctx, fn, callback, 0, false);
            int posCount = args.length - 1;
            fwdArgs = new B1Array(posCount + (extra == null ? 0 : extra.size()));
            for (int i = 1; i < args.length; i++) fwdArgs.append(ctx, args[i]);
            if (extra != null) {
                for (int i = 0; i < extra.size(); i++) fwdArgs.putInit(ctx, extra.keyAt(i), extra.valueAt(i));
            }
        } catch (Throwable ex) {
            Throwable pending = ex;
            if (fwdArgs != null) pending = B1Thrown.released(ctx, fwdArgs, pending);
            if (extra != null) pending = B1Thrown.released(ctx, extra, pending);
            B1Thrown.propagate(pending);
            return null;
        }
        if (extra != null) {
            try { extra.release(ctx); }
            catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(ctx, fwdArgs, ex));
                return null;
            }
        }
        boolean previous = ctx.discardNextCall;
        ctx.discardNextCall = discard;
        try {
            if (relative != null) return ctx.forwardResolvedOwned(relative.target(), relative.self(), fwdArgs);
            return ctx.forwardOwned(callback, fwdArgs);
        } finally {
            ctx.discardNextCall = previous;
        }
    }

    /**
     * sapi_header_op for header() (SAPI_HEADER_REPLACE, or SAPI_HEADER_ADD when $replace is false). php-cli's header
     * handler drops every line, so there only the response code, the status line and the diagnostics are observable;
     * a web SAPI ({@link B1BuiltinState#httpSapi}) keeps the lines for the response and headers_list().
     */
    /** sapi_header_op(SAPI_HEADER_REPLACE or _ADD): false (FAILURE) when headers were sent or the line is refused. */
    private static boolean header(B1RequestContext ctx, byte[] raw, boolean replace, int responseCode) {
        if (headersSent(ctx) || raw.length == 0) return false;
        int length = trimmedLength(raw);
        for (int i = 0; i < length; i++) {
            if (raw[i] == '\n' || raw[i] == '\r') {
                ctx.diagnostic("Warning", "Header may not contain more than a single header, new line detected");
                return false;
            }
            if (raw[i] == 0) {
                ctx.diagnostic("Warning", "Header may not contain NUL bytes");
                return false;
            }
        }
        B1BuiltinState state = state(ctx);
        if (length >= 5 && regionMatches(raw, 0, "HTTP/")) {
            updateResponseCode(state, extractResponseCode(raw, length));
            state.statusLine = true;
            state.statusLineText = java.util.Arrays.copyOf(raw, length);
            return true;
        }
        byte[] line = java.util.Arrays.copyOf(raw, length);
        int colon = -1;
        for (int i = 0; i < length && colon < 0; i++) if (raw[i] == ':') colon = i;
        if (colon >= 0) {
            if (colon == 12 && regionMatches(raw, 0, "Content-Type")) {
                // the mime type after the colon's spaces; a text/ type without a charset gets default_charset's
                int at = colon + 1;
                while (at < length && raw[at] == ' ') at++;
                byte[] mimetype = java.util.Arrays.copyOfRange(raw, at, length);
                byte[] charset = defaultCharset(ctx, mimetype);
                if (charset != null) line = concat(CONTENT_TYPE_PREFIX, mimetype, CHARSET_PARAMETER, charset);
                state.sendDefaultContentType = false;
            } else if (colon == 8 && regionMatches(raw, 0, "Location")) {
                long code = state.responseCode;
                // a Found redirect, unless the script set a redirect code or 201; See Other for a request past
                // HTTP/1.0 (proto_num > 1000) that is neither GET nor HEAD (php-cli's requests have no method)
                if ((code < 300 || code > 399) && code != 201) {
                    String method = state.requestMethod;
                    updateResponseCode(state, responseCode != 0 ? responseCode
                            : state.protocolNumber > 1000 && method != null && !method.equals("HEAD")
                                    && !method.equals("GET") ? 303 : 302);
                }
            } else if (colon == 16 && regionMatches(raw, 0, "WWW-Authenticate")) {
                updateResponseCode(state, 401);
            }
        }
        if (responseCode != 0) updateResponseCode(state, responseCode);
        if (!state.httpSapi) return true;
        // sapi_header_add_op: a replacing line first removes every line of its name (up to its colon)
        if (replace) {
            int nameEnd = indexOf(line, (byte) ':');
            if (nameEnd >= 0) removeHeaders(state, line, nameEnd);
        }
        state.responseHeaders.add(line);
        return true;
    }

    /** sapi_header_op(SAPI_HEADER_ADD) from a builtin (setcookie(), the session cookie): false (FAILURE) when refused. */
    static boolean addHeader(B1RequestContext ctx, byte[] line) { return header(ctx, line, false, 0); }

    /** sapi_add_header(line, len, 1): SAPI_HEADER_REPLACE from a builtin (the session's cache limiter). */
    static boolean replaceHeader(B1RequestContext ctx, byte[] line) { return header(ctx, line, true, 0); }

    /**
     * sapi_header_op(SAPI_HEADER_DELETE_PREFIX) of "Set-Cookie: NAME=" (php_session_remove_cookie): every line longer
     * than the prefix that starts with it, any case. False (FAILURE) when headers were sent.
     */
    static boolean removeHeaderPrefix(B1RequestContext ctx, byte[] prefix) {
        if (headersSent(ctx)) return false;
        state(ctx).responseHeaders.removeIf(header -> header.length > prefix.length && startsWithIgnoreCase(header, prefix));
        return true;
    }

    private static boolean startsWithIgnoreCase(byte[] header, byte[] prefix) {
        for (int i = 0; i < prefix.length; i++) {
            int a = header[i] & 0xFF, b = prefix[i] & 0xFF;
            if (a >= 'A' && a <= 'Z') a += 32;
            if (b >= 'A' && b <= 'Z') b += 32;
            if (a != b) return false;
        }
        return true;
    }

    /** get_loaded_extensions(): the module names of {@link #EXTENSIONS} in the reference php-cli's load order. */
    static final java.util.List<String> LOADED_EXTENSIONS = java.util.List.of("Core", "date", "openssl", "pcre", "zlib",
            "ctype", "curl", "json", "filter", "hash", "SPL", "mbstring", "session", "standard", "PDO", "pdo_sqlite",
            "random", "Reflection", "libxml", "SimpleXML", "dom", "xml", "mysqlnd", "mysqli", "pdo_mysql");

    /** sapi_header_op(SAPI_HEADER_REPLACE) from the engine (php_error_cb's 500 status line). */
    static void sapiHeader(B1RequestContext ctx, byte[] line) { header(ctx, line, true, 0); }

    /** "Content-type: ", the prefix sapi_header_op gives a Content-Type line it rewrites. */
    private static final byte[] CONTENT_TYPE_PREFIX = "Content-type: ".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] CHARSET_PARAMETER = ";charset=".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    /**
     * sapi_apply_default_charset: default_charset for a text/ mime type that names no charset, or null (the line
     * stays as given).
     */
    private static byte[] defaultCharset(B1RequestContext ctx, byte[] mimetype) {
        byte[] charset = ctx.iniValue("default_charset").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        if (charset.length == 0 || mimetype.length < 5) return null;
        for (int i = 0; i < 5; i++) if (mimetype[i] != "text/".charAt(i)) return null;
        byte[] marker = "charset=".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        for (int i = 0; i + marker.length <= mimetype.length; i++) {
            if (java.util.Arrays.equals(mimetype, i, i + marker.length, marker, 0, marker.length)) return null;
        }
        return charset;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) length += part.length;
        byte[] result = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, at, part.length);
            at += part.length;
        }
        return result;
    }

    private static int indexOf(byte[] bytes, byte b) {
        for (int i = 0; i < bytes.length; i++) if (bytes[i] == b) return i;
        return -1;
    }

    /** sapi_remove_header: every line whose name (the bytes before its colon) is name's first length bytes, any case. */
    private static void removeHeaders(B1BuiltinState state, byte[] name, int length) {
        state.responseHeaders.removeIf(header -> header.length > length && header[length] == ':'
                && equalsIgnoreAsciiCase(header, name, length));
    }

    /** strncasecmp(a, b, length) == 0 for the bytes of two header lines. */
    private static boolean equalsIgnoreAsciiCase(byte[] a, byte[] b, int length) {
        for (int i = 0; i < length; i++) {
            int x = a[i] & 0xFF, y = b[i] & 0xFF;
            if (x >= 'A' && x <= 'Z') x += 32;
            if (y >= 'A' && y <= 'Z') y += 32;
            if (x != y) return false;
        }
        return true;
    }

    /** sapi_header_op for header_remove(): null removes every header (SAPI_HEADER_DELETE_ALL), a name its lines. */
    private static void headerRemove(B1RequestContext ctx, byte[] raw) {
        if (headersSent(ctx)) return;
        B1BuiltinState state = state(ctx);
        if (raw == null) {
            state.responseHeaders.clear();
            return;
        }
        if (raw.length == 0) return;
        int length = trimmedLength(raw);
        // strchr on the C string looks for the colon up to a NUL; the removal compares all length bytes
        for (int i = 0; i < length && raw[i] != 0; i++) {
            if (raw[i] == ':') {
                ctx.diagnostic("Warning", "Header to delete may not contain colon.");
                return;
            }
        }
        removeHeaders(state, raw, length);
    }

    /** sapi_header_op's first check: no header changes once the output started (sapi_error, no function prefix). */
    private static boolean headersSent(B1RequestContext ctx) {
        if (!ctx.outputStarted()) return false;
        String file = ctx.outputStartFile();
        ctx.diagnostic("Warning", "Cannot modify header information - headers already sent"
                + (file == null ? "" : " by (output started at " + file + ":" + ctx.outputStartLine() + ")"));
        return true;
    }

    /** The line without its trailing isspace() bytes. */
    private static int trimmedLength(byte[] raw) {
        int length = raw.length;
        while (length > 0 && (raw[length - 1] == ' ' || raw[length - 1] >= '\t' && raw[length - 1] <= '\r')) length--;
        return length;
    }

    /** strncasecmp(raw + at, ascii, ascii.length()) == 0. */
    private static boolean regionMatches(byte[] raw, int at, String ascii) {
        if (raw.length - at < ascii.length()) return false;
        for (int i = 0; i < ascii.length(); i++) {
            int b = raw[at + i] & 0xFF;
            if (Character.toLowerCase(b) != Character.toLowerCase(ascii.charAt(i))) return false;
        }
        return true;
    }

    /** sapi_update_response_code: a changed code drops the status line. */
    private static void updateResponseCode(B1BuiltinState state, int code) {
        if (state.responseCode == code) return;
        state.statusLine = false;
        state.statusLineText = null;
        state.responseCode = code;
    }

    /** sapi_extract_response_code: atoi after the first space not followed by a space, else 200. */
    private static int extractResponseCode(byte[] raw, int length) {
        for (int i = 0; i < length; i++) {
            if (raw[i] == ' ' && (i + 1 >= length || raw[i + 1] != ' ')) return atoi(raw, i + 1, length);
        }
        return 200;
    }

    /** glibc atoi: (int) strtol(s, NULL, 10), the long saturated on overflow. */
    private static int atoi(byte[] raw, int at, int length) {
        int i = at;
        while (i < length && (raw[i] == ' ' || raw[i] >= '\t' && raw[i] <= '\r')) i++;
        boolean negative = false;
        if (i < length && (raw[i] == '+' || raw[i] == '-')) negative = raw[i++] == '-';
        long value = 0;
        boolean overflow = false;
        for (; i < length && raw[i] >= '0' && raw[i] <= '9'; i++) {
            int digit = raw[i] - '0';
            if (value > (Long.MAX_VALUE - digit) / 10) overflow = true;
            else value = value * 10 + digit;
        }
        long result = overflow ? (negative ? Long.MIN_VALUE : Long.MAX_VALUE) : negative ? -value : value;
        return (int) result;
    }

    private static String asStr(Object v) {
        return v instanceof B1Bytes b ? b.toString() : (String) v;
    }

    /** is_callable($value, $syntax_only = false, &$callable_name = null) (zend_is_callable_ex). */
    private static Boolean isCallable(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object value = deref(args[0]);
        boolean syntaxOnly = has(args, 1) && bool(ctx, fn, args, 1, false);
        B1Ref nameOut = has(args, 2) ? ref(args[2]) : null;
        if (!syntaxOnly) {
            boolean ok = ctx.isCallableAtFrame(value);
            if (nameOut != null) {
                nameOut.set(ctx, B1Bytes.ofUtf8(callableName(ctx, value)));
            }
            return Boolean.valueOf(ok);
        }
        boolean ok;
        String name;
        if (value instanceof B1Bytes || value instanceof String) {
            ok = true;
            name = asStr(value);
        } else if (value instanceof B1Closure cl) {
            ok = true;
            name = cl.body.display;
        } else if (value instanceof B1Object obj) {
            ok = obj.method(ctx, "__invoke") != null;
            name = obj.definition().name() + "::__invoke";
        } else if (value instanceof B1Array arr) {
            Object raw0 = arr.size() == 2 ? arr.get(Long.valueOf(0L)) : B1Array.MISSING;
            Object raw1 = arr.size() == 2 ? arr.get(Long.valueOf(1L)) : B1Array.MISSING;
            if (raw0 != B1Array.MISSING && raw1 != B1Array.MISSING) {
                Object first = deref(raw0);
                Object second = deref(raw1);
                boolean firstOk = first instanceof B1Bytes || first instanceof String
                        || first instanceof B1Object || first instanceof B1Closure;
                boolean secondOk = second instanceof B1Bytes || second instanceof String;
                if (firstOk && secondOk) {
                    ok = true;
                    String cls = first instanceof B1Object o ? o.definition().name()
                            : first instanceof B1Closure ? "Closure"
                            : asStr(first);
                    name = cls + "::" + asStr(second);
                } else {
                    ok = false;
                    name = "Array";
                }
            } else {
                ok = false;
                name = "Array";
            }
        } else {
            ok = false;
            name = value == null ? ""
                    : value instanceof Boolean b ? (b.booleanValue() ? "1" : "")
                    : ctx.string(value);
        }
        if (nameOut != null) {
            nameOut.set(ctx, B1Bytes.ofUtf8(name));
        }
        return Boolean.valueOf(ok);
    }

    private static String callableName(B1RequestContext ctx, Object value) {
        if (value instanceof B1Bytes || value instanceof String) return asStr(value);
        if (value instanceof B1Closure cl) return cl.body.display;
        if (value instanceof B1Object obj) return obj.definition().name() + "::__invoke";
        if (value instanceof B1Array arr && arr.size() == 2) {
            Object raw0 = arr.get(Long.valueOf(0L));
            Object raw1 = arr.get(Long.valueOf(1L));
            if (raw0 != B1Array.MISSING && raw1 != B1Array.MISSING) {
                Object first = deref(raw0);
                Object second = deref(raw1);
                boolean firstOk = first instanceof B1Bytes || first instanceof String
                        || first instanceof B1Object || first instanceof B1Closure;
                boolean secondOk = second instanceof B1Bytes || second instanceof String;
                if (firstOk && secondOk) {
                    String cls = first instanceof B1Object o ? o.definition().name()
                            : first instanceof B1Closure ? "Closure"
                            : asStr(first);
                    return cls + "::" + asStr(second);
                }
            }
            return "Array";
        }
        if (value instanceof B1Array) return "Array";
        if (value == null) return "";
        if (value instanceof Boolean b) return b.booleanValue() ? "1" : "";
        return ctx.string(value);
    }
}
