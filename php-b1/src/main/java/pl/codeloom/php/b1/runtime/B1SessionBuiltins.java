package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CookieCore;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.FileCore;
import pl.codeloom.php.core.IniQuantity;
import pl.codeloom.php.core.PhpFile;
import pl.codeloom.php.core.PhpHost;
import pl.codeloom.php.core.RandomCore;
import pl.codeloom.php.core.SerializeCore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.OpenOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ext/session on B1 (ext/session/session.c with the files save handler, mod_files.c): the request's session lives in
 * {@link B1SessionState}; $_SESSION is the reference php_session_track_init binds; data is kept in
 * save_path/sess_ID, locked with an exclusive lock while the session is open, in the php (default) or php_serialize
 * format. A web SAPI request sends the cookie and the cache limiter's headers. The session is written at the
 * request's end ({@link #requestShutdown}). User save handlers (session_set_save_handler), the php_binary format and
 * trans-sid URL rewriting stop the request.
 */
final class B1SessionBuiltins extends B1Module {
    private static final int NAME = 1, MODULE_NAME = 2, SAVE_PATH = 3, ID = 4, CREATE_ID = 5, REGENERATE_ID = 6,
            DECODE = 7, ENCODE = 8, DESTROY = 9, UNSET = 10, GC = 11, GET_COOKIE_PARAMS = 12, WRITE_CLOSE = 13,
            ABORT = 14, RESET = 15, STATUS = 16, REGISTER_SHUTDOWN = 17, SET_SAVE_HANDLER = 18, CACHE_LIMITER = 19,
            CACHE_EXPIRE = 20, SET_COOKIE_PARAMS = 21, START = 22;
    /** PS_MAX_SID_LENGTH. */
    private static final int MAX_SID_LENGTH = 256;
    /** MAXPATHLEN on Linux. */
    private static final int MAXPATHLEN = 4096;
    private static final String FORBIDDEN = "=,;.[ \t\r\n\013\014";
    private static final byte[] HEXCONVTAB =
            "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ,-".getBytes(StandardCharsets.US_ASCII);
    private static final Set<OpenOption> OPEN = Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ,
            StandardOpenOption.WRITE);
    /** The settings the user can't change (PHP_INI_PERDIR). */
    private static final Set<String> PERDIR = Set.of("session.auto_start", "session.upload_progress.enabled",
            "session.upload_progress.cleanup", "session.upload_progress.prefix", "session.upload_progress.name",
            "session.upload_progress.freq", "session.upload_progress.min_freq");

    static void register(B1BuiltinRegistry.Builder b) {
        B1SessionBuiltins m = new B1SessionBuiltins();
        b.add("session_name", m, NAME);
        b.add("session_module_name", m, MODULE_NAME);
        b.add("session_save_path", m, SAVE_PATH);
        b.add("session_id", m, ID);
        b.add("session_create_id", m, CREATE_ID);
        b.add("session_regenerate_id", m, REGENERATE_ID);
        b.add("session_decode", m, DECODE);
        b.add("session_encode", m, ENCODE);
        b.add("session_destroy", m, DESTROY);
        b.add("session_unset", m, UNSET);
        b.add("session_gc", m, GC);
        b.add("session_get_cookie_params", m, GET_COOKIE_PARAMS);
        b.add("session_write_close", m, WRITE_CLOSE);
        b.add("session_commit", m, WRITE_CLOSE);
        b.add("session_abort", m, ABORT);
        b.add("session_reset", m, RESET);
        b.add("session_status", m, STATUS);
        b.add("session_register_shutdown", m, REGISTER_SHUTDOWN);
        b.add("session_set_save_handler", m, SET_SAVE_HANDLER);
        b.add("session_cache_limiter", m, CACHE_LIMITER);
        b.add("session_cache_expire", m, CACHE_EXPIRE);
        b.add("session_set_cookie_params", m, SET_COOKIE_PARAMS);
        b.add("session_start", m, START);
        b.addClass("SessionHandler", B1SessionBuiltins::sessionHandler);
    }

    /** SessionHandler: a user save handler's base, which B1 does not run (session_set_save_handler stops). */
    private static B1RequestContext.ClassDef sessionHandler() {
        B1Callable decline = new B1Callable(new boolean[0], new String[0]) {
            private RuntimeException decline(B1RequestContext ctx) { return ctx.unsupported("new SessionHandler"); }
            @Override public Object invoke0(B1RequestContext ctx, B1Object self) { throw decline(ctx); }
            @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { throw decline(ctx); }
            @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { throw decline(ctx); }
            @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { throw decline(ctx); }
        };
        decline.display = "SessionHandler::__construct";
        return new B1RequestContext.ClassDef("SessionHandler", List.of(), Map.of("__construct", decline));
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

    private static B1SessionState session(B1RequestContext ctx) {
        return state(ctx).session;
    }

    private static Object dispatch(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1SessionState s = session(ctx);
        String f = fn.name;
        switch (fn.id) {
            case NAME:
            case SAVE_PATH: {
                byte[] name = has(args, 0) && args[0] != null ? str(ctx, fn, args[0], 0) : null;
                if (name != null) FileCore.path(host(ctx), name, f, 1, fn.paramName(0));
                String setting = fn.id == NAME ? "session.name" : "session.save_path";
                if (name != null && !canChange(ctx, s, f, fn.id == NAME ? "name" : "save path", false)) return false;
                Object old = B1Bytes.ofUtf8(ctx.iniValue(setting));
                if (name != null) alterIni(ctx, f, setting, utf8(name));
                return old;
            }
            case MODULE_NAME: {
                byte[] name = has(args, 0) && args[0] != null ? str(ctx, fn, args[0], 0) : null;
                if (name != null && !canChange(ctx, s, f, "save handler module", false)) return false;
                Object old = B1Bytes.ofUtf8(ctx.iniValue("session.save_handler"));
                if (name != null) {
                    String module = utf8(name);
                    if (pl.codeloom.php.core.Ascii.lower(module).equals("user")) {
                        throw valueError(ctx, fn, 0, "cannot be \"user\"");
                    }
                    if (!module.equals("files")) {
                        ctx.diagnostic("Warning", pfx(f) + "Session handler module \"" + module + "\" cannot be found");
                        return false;
                    }
                    closeModule(s);
                    alterIni(ctx, f, "session.save_handler", module);
                }
                return old;
            }
            case ID: {
                byte[] id = has(args, 0) && args[0] != null ? str(ctx, fn, args[0], 0) : null;
                if (id != null && !canChange(ctx, s, f, "ID", true)) return false;
                Object old;
                if (s.id != null) {
                    // up to a NUL, as strlen() (session_id_error3.phpt)
                    int n = 0;
                    while (n < s.id.length && s.id[n] != 0) n++;
                    old = B1Bytes.wrap(Arrays.copyOf(s.id, n));
                } else {
                    old = B1Bytes.wrap(new byte[0]);
                }
                if (id != null) s.id = id.clone();
                return old;
            }
            case CREATE_ID:
                return createId(ctx, fn, s, args);
            case REGENERATE_ID:
                return regenerateId(ctx, f, s, bool(ctx, fn, args, 0, false));
            case DECODE: {
                byte[] data = str(ctx, fn, args[0], 0);
                if (s.status != B1SessionState.ACTIVE) {
                    ctx.diagnostic("Warning", pfx(f) + "Session data cannot be decoded when there is no active session");
                    return false;
                }
                return decode(ctx, f, s, data);
            }
            case ENCODE: {
                byte[] data = encode(ctx, f, s);
                return data == null ? Boolean.FALSE : B1Bytes.wrap(data);
            }
            case DESTROY:
                return destroy(ctx, f, s);
            case UNSET:
                if (s.status != B1SessionState.ACTIVE) return false;
                if (sessionArray(s) != null) clean(ctx, s);
                return true;
            case GC: {
                if (s.status != B1SessionState.ACTIVE) {
                    ctx.diagnostic("Warning", pfx(f) + "Session cannot be garbage collected when there is no active session");
                    return false;
                }
                long deleted = gc(ctx, f, s, true);
                return deleted < 0 ? Boolean.FALSE : (Object) deleted;
            }
            case GET_COOKIE_PARAMS: {
                B1Array params = new B1Array(7);
                params.put(ctx, B1Bytes.ofUtf8("lifetime"), number(ctx, "session.cookie_lifetime"));
                params.put(ctx, B1Bytes.ofUtf8("path"), B1Bytes.ofUtf8(ctx.iniValue("session.cookie_path")));
                params.put(ctx, B1Bytes.ofUtf8("domain"), B1Bytes.ofUtf8(ctx.iniValue("session.cookie_domain")));
                params.put(ctx, B1Bytes.ofUtf8("secure"), flag(ctx, "session.cookie_secure"));
                params.put(ctx, B1Bytes.ofUtf8("partitioned"), flag(ctx, "session.cookie_partitioned"));
                params.put(ctx, B1Bytes.ofUtf8("httponly"), flag(ctx, "session.cookie_httponly"));
                params.put(ctx, B1Bytes.ofUtf8("samesite"), B1Bytes.ofUtf8(ctx.iniValue("session.cookie_samesite")));
                return params;
            }
            case WRITE_CLOSE:
                if (s.status != B1SessionState.ACTIVE) return false;
                flush(ctx, f, s, true);
                return true;
            case ABORT:
                if (s.status != B1SessionState.ACTIVE) return false;
                abort(s);
                return true;
            case RESET:
                if (s.status != B1SessionState.ACTIVE) return false;
                initialize(ctx, f, s);
                return true;
            case STATUS:
                return (long) s.status;
            case REGISTER_SHUTDOWN:
                ctx.registerShutdownFunction(B1Bytes.ofUtf8("session_write_close"), new Object[0]);
                return null;
            case SET_SAVE_HANDLER:
                throw ctx.unsupported("session_set_save_handler()");
            case CACHE_LIMITER: {
                byte[] limiter = has(args, 0) && args[0] != null ? str(ctx, fn, args[0], 0) : null;
                if (limiter != null && s.status == B1SessionState.ACTIVE) {
                    alreadyStarted(ctx, s, f, "Warning", "Session cache limiter cannot be changed when a session is active");
                    return false;
                }
                if (limiter != null && ctx.outputStarted()) {
                    headersSent(ctx, f, "Session cache limiter cannot be changed after headers have already been sent");
                    return false;
                }
                Object old = B1Bytes.ofUtf8(ctx.iniValue("session.cache_limiter"));
                if (limiter != null) alterIni(ctx, f, "session.cache_limiter", utf8(limiter));
                return old;
            }
            case CACHE_EXPIRE: {
                Long expires = nullableLng(ctx, fn, args, 0);
                long old = number(ctx, "session.cache_expire");
                if (expires != null && s.status == B1SessionState.ACTIVE) {
                    alreadyStarted(ctx, s, f, "Warning", "Session cache expiration cannot be changed when a session is active");
                    return old;
                }
                if (expires != null && ctx.outputStarted()) {
                    headersSent(ctx, f, "Session cache expiration cannot be changed after headers have already been sent");
                    return false;
                }
                if (expires != null) alterIni(ctx, f, "session.cache_expire", Long.toString(expires));
                return old;
            }
            case SET_COOKIE_PARAMS:
                return setCookieParams(ctx, fn, s, args);
            case START:
                return start(ctx, fn, s, args);
            default:
                throw new IllegalStateException(f);
        }
    }

    // ------------------------------------------------------------------ settings

    private static String utf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** zend_ini_parse_bool: "true", "yes" and "on" in any case, else atoi() != 0. */
    static boolean parseBool(String value) {
        return value.equalsIgnoreCase("true") || value.equalsIgnoreCase("yes") || value.equalsIgnoreCase("on")
                || atol(value) != 0;
    }

    private static boolean flag(B1RequestContext ctx, String setting) {
        return parseBool(ctx.iniValue(setting));
    }

    /** OnUpdateLong's zend_ini_parse_quantity of a setting. */
    private static long number(B1RequestContext ctx, String setting) {
        return IniQuantity.parse(ctx.iniValue(setting));
    }

    /** atol(3): leading blanks, a sign, digits. */
    private static long atol(String text) {
        int i = 0, n = text.length();
        while (i < n && (text.charAt(i) == ' ' || text.charAt(i) >= '\t' && text.charAt(i) <= '\r')) i++;
        boolean negative = false;
        if (i < n && (text.charAt(i) == '+' || text.charAt(i) == '-')) negative = text.charAt(i++) == '-';
        long value = 0;
        for (; i < n && text.charAt(i) >= '0' && text.charAt(i) <= '9'; i++) {
            value = value * 10 + (text.charAt(i) - '0');
        }
        return negative ? -value : value;
    }

    /** ZEND_STRTOL(value, &endptr, 10) with *endptr == '\0': the whole value is the number; else null. */
    private static Long strtolWhole(String text) {
        int i = 0, n = text.length();
        while (i < n && (text.charAt(i) == ' ' || text.charAt(i) >= '\t' && text.charAt(i) <= '\r')) i++;
        int start = i;
        if (i < n && (text.charAt(i) == '+' || text.charAt(i) == '-')) i++;
        int digits = i;
        while (i < n && text.charAt(i) >= '0' && text.charAt(i) <= '9') i++;
        if (i == digits || i != n) return i == digits && start == n ? 0L : null;
        try {
            return Long.parseLong(text.substring(start, n).startsWith("+") ? text.substring(start + 1, n)
                    : text.substring(start, n));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** zend_alter_ini_entry from a session function: the setting's OnUpdate handler, then the value is stored. */
    private static boolean alterIni(B1RequestContext ctx, String function, String setting, String value) {
        if (!iniUpdate(ctx, function, setting, value)) return false;
        ctx.storeIni(setting, value);
        return true;
    }

    /**
     * The OnUpdate handler of a session.* setting changed at runtime (ini_set(), a session function): false, with
     * php-src's diagnostics, when it refuses the value.
     */
    static boolean iniUpdate(B1RequestContext ctx, String function, String setting, String value) {
        if (PERDIR.contains(setting)) return false;
        B1SessionState s = session(ctx);
        // SESSION_CHECK_UPLOAD_PROGRESS_STATE, SESSION_CHECK_ACTIVE_STATE, SESSION_CHECK_OUTPUT_STATE
        if (flag(ctx, "session.upload_progress.enabled")) {
            throw ctx.error("Error", "Session ini settings cannot be changed at runtime when session.upload_progress.enabled is On");
        }
        if (s.status == B1SessionState.ACTIVE) {
            alreadyStarted(ctx, s, function, "Warning", "Session ini settings cannot be changed when a session is active");
            return false;
        }
        if (ctx.outputStarted()) {
            headersSent(ctx, function, "Session ini settings cannot be changed after headers have already been sent");
            return false;
        }
        String p = pfx(function);
        switch (setting) {
            case "session.save_handler":
                if (value.equals("user")) {
                    ctx.diagnostic("Warning", p + "Session save handler \"user\" cannot be set by ini_set()");
                    return false;
                }
                if (!value.equals("files")) {
                    ctx.diagnostic("Warning", p + "Session save handler \"" + cText(value) + "\" cannot be found");
                    return false;
                }
                return true;
            case "session.serialize_handler":
                if (!value.equals("php") && !value.equals("php_serialize") && !value.equals("php_binary")) {
                    ctx.diagnostic("Warning", p + "Serialization handler \"" + cText(value) + "\" cannot be found");
                    return false;
                }
                return true;
            case "session.save_path":
                return value.indexOf('\0') < 0;
            case "session.name": {
                byte[] name = value.getBytes(StandardCharsets.UTF_8);
                boolean numeric = pl.codeloom.php.ir.PhpNumericString.parse(name, false) != null;
                boolean forbidden = false;
                for (byte b : name) if (FORBIDDEN.indexOf(b & 0xFF) >= 0) forbidden = true;
                if (name.length == 0 || value.indexOf('\0') >= 0 || numeric || forbidden) {
                    ctx.diagnostic("Warning", p + "session.name \"" + cText(value) + "\" must not be numeric, empty, "
                            + "contain null bytes or any of the following characters \"=,;.[ \\t\\r\\n\\013\\014\"");
                    return false;
                }
                return true;
            }
            case "session.cookie_lifetime": {
                long v = atol(value);
                if (v < 0) {
                    ctx.diagnostic("Warning", p + "CookieLifetime cannot be negative");
                    return false;
                }
                return true;
            }
            case "session.gc_probability":
                if (IniQuantity.parse(value) < 0) {
                    ctx.diagnostic("Warning", p + "session.gc_probability must be greater than or equal to 0");
                    return false;
                }
                return true;
            case "session.gc_divisor":
                if (IniQuantity.parse(value) <= 0) {
                    ctx.diagnostic("Warning", p + "session.gc_divisor must be greater than 0");
                    return false;
                }
                return true;
            case "session.sid_length":
            case "session.sid_bits_per_character": {
                boolean length = setting.equals("session.sid_length");
                Long v = strtolWhole(value);
                long parsed = v != null ? v : atol(value);
                if (parsed != (length ? 32 : 4)) {
                    ctx.diagnostic("Deprecated", p + setting + " INI setting is deprecated");
                }
                if (v != null && (length ? v >= 22 && v <= MAX_SID_LENGTH : v >= 4 && v <= 6)) return true;
                ctx.diagnostic("Warning", p + "session.configuration \"" + setting + "\" must be between "
                        + (length ? "22 and 256" : "4 and 6"));
                return false;
            }
            case "session.use_only_cookies":
                if (!parseBool(value)) ctx.diagnostic("Deprecated", p + "Disabling session.use_only_cookies INI setting is deprecated");
                return true;
            case "session.use_trans_sid":
                if (parseBool(value)) ctx.diagnostic("Deprecated", p + "Enabling session.use_trans_sid INI setting is deprecated");
                return true;
            case "session.referer_check":
                if (!value.isEmpty()) ctx.diagnostic("Deprecated", p + "Usage of session.referer_check INI setting is deprecated");
                return true;
            default:
                return true;
        }
    }

    /** %s of a C string: up to the first NUL. */
    private static String cText(String value) {
        int nul = value.indexOf('\0');
        return nul < 0 ? value : value.substring(0, nul);
    }

    // ------------------------------------------------------------------ diagnostics

    /** get_active_function_name() at RSHUTDOWN: php_error_docref's prefix is "PHP Request Shutdown: " then. */
    private static final String SHUTDOWN = "PHP Request Shutdown";

    /** php_error_docref's prefix: "function(): ". */
    static String pfx(String function) {
        return function.equals(SHUTDOWN) ? SHUTDOWN + ": " : function + "(): ";
    }

    /** php_session_session_already_started_error. */
    private static void alreadyStarted(B1RequestContext ctx, B1SessionState s, String function, String level, String message) {
        ctx.diagnostic(level, pfx(function) + message + (s.startedFile != null
                ? " (started from " + s.startedFile + " on line " + s.startedLine + ")" : ""));
    }

    /** php_session_headers_already_sent_error. */
    private static void headersSent(B1RequestContext ctx, String function, String message) {
        String file = ctx.outputStartFile();
        ctx.diagnostic("Warning", pfx(function) + message + (file != null
                ? " (sent from " + file + " on line " + ctx.outputStartLine() + ")" : ""));
    }

    /** php_can_change_session_setting. */
    private static boolean canChange(B1RequestContext ctx, B1SessionState s, String function, String setting, boolean checkCookies) {
        if (s.status == B1SessionState.ACTIVE) {
            alreadyStarted(ctx, s, function, "Warning", "Session " + setting + " cannot be changed when a session is active");
            return false;
        }
        if (ctx.outputStarted() && (!checkCookies || flag(ctx, "session.use_cookies"))) {
            headersSent(ctx, function, "Session " + setting + " cannot be changed after headers have already been sent");
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ $_SESSION

    /** IF_SESSION_VARS: the array $_SESSION's reference holds, or null. */
    private static B1Array sessionArray(B1SessionState s) {
        return s.vars != null && s.vars.get() instanceof B1Array array ? array : null;
    }

    /** php_session_track_init: $_SESSION is deleted and bound again to a new reference to an empty array. */
    private static void trackInit(B1RequestContext ctx, B1SessionState s) {
        B1Ref old = ctx.removeGlobal("_SESSION");
        if (old != null) old.unbind(ctx);
        dropVars(ctx, s);
        bindVars(ctx, s, new B1Array(0));
    }

    /** ZVAL_NEW_REF of the array (owned) as PS(http_session_vars), bound as $_SESSION too. */
    private static void bindVars(B1RequestContext ctx, B1SessionState s, Object owned) {
        B1Ref ref = new B1Ref();
        ref.adopt(owned);
        ref.markReference(ctx);
        ref.bind();
        s.vars = ref;
        B1Ref displaced = ctx.bindGlobal("_SESSION", ref);
        if (displaced != null) displaced.unbind(ctx);
    }

    /** zval_ptr_dtor(&PS(http_session_vars)). */
    private static void dropVars(B1RequestContext ctx, B1SessionState s) {
        B1Ref vars = s.vars;
        s.vars = null;
        if (vars != null) vars.unbind(ctx);
    }

    /** zend_hash_clean of $_SESSION's array (separated first). */
    private static void clean(B1RequestContext ctx, B1SessionState s) {
        s.vars.setOwned(ctx, new B1Array(0));
    }

    /** php_set_session_var: the value (owned, a reference for R:) under the name in $_SESSION's array. */
    private static void setVar(B1RequestContext ctx, B1SessionState s, byte[] name, Object owned) {
        if (sessionArray(s) == null) {
            B1Object.release(ctx, owned);
            return;
        }
        Object key = B1Bytes.wrap(name);
        if (owned instanceof B1Ref ref) {
            try { s.vars.bindElement(ctx, key, false, ref); }
            finally { ref.unbind(ctx); }
        } else {
            try { s.vars.writeElementValue(ctx, key, false, owned); }
            finally { B1Object.release(ctx, owned); }
        }
    }

    // ------------------------------------------------------------------ serializers

    private static String serializer(B1RequestContext ctx) {
        return ctx.iniValue("session.serialize_handler");
    }

    /** php_session_encode: the data, or null (after php-src's warning). */
    private static byte[] encode(B1RequestContext ctx, String function, B1SessionState s) {
        B1Array array = sessionArray(s);
        if (array == null) {
            ctx.diagnostic("Warning", pfx(function) + "Cannot encode non-existent session");
            return null;
        }
        PhpHost host = host(ctx);
        switch (serializer(ctx)) {
            case "php_serialize":
                return host.bytes(SerializeCore.serialize(host, array));
            case "php": {
                // PS_ENCODE_LOOP: walks a copy, reads the variables as they are (php_get_session_var)
                array.retain();
                Object data;
                try {
                    data = SerializeCore.encodeSession(host, array, key -> {
                        B1Array live = sessionArray(s);
                        if (live == null) return PhpHost.MISSING;
                        Object raw = live.getOrMissing(ctx.arrayKey(key));
                        return raw == B1Array.MISSING ? PhpHost.MISSING : raw;
                    }, pfx(function));
                } finally {
                    array.release(ctx);
                }
                return data == null ? null : host.bytes(data);
            }
            default:
                throw ctx.unsupported("session.serialize_handler " + serializer(ctx));
        }
    }

    /** php_session_decode: false after php_session_cancel_decode's warning when the data is malformed. */
    private static boolean decode(B1RequestContext ctx, String function, B1SessionState s, byte[] data) {
        PhpHost host = host(ctx);
        boolean ok;
        switch (serializer(ctx)) {
            case "php":
                ok = SerializeCore.decodeSession(host, data, (name, value) -> setVar(ctx, s, name, value));
                break;
            case "php_serialize": {
                Object value = SerializeCore.decodeWhole(host, data);
                // a malformed read leaves null; null ("N;" too) is bound as an empty array
                ok = value != PhpHost.MISSING || data.length == 0;
                dropVars(ctx, s);
                bindVars(ctx, s, value == null || value == PhpHost.MISSING ? new B1Array(0) : value);
                break;
            }
            default:
                throw ctx.unsupported("session.serialize_handler " + serializer(ctx));
        }
        if (!ok) {
            // php_session_cancel_decode
            destroy(ctx, function, s);
            trackInit(ctx, s);
            ctx.diagnostic("Warning", pfx(function) + "Failed to decode session object. Session has been destroyed");
        }
        return ok;
    }

    // ------------------------------------------------------------------ the files save handler (mod_files.c)

    /** PS_OPEN_FUNC(files): save_path is "[N;[MODE;]]dir", the temporary directory when empty. */
    private static boolean open(B1RequestContext ctx, String function, B1SessionState s) {
        String savePath = ctx.iniValue("session.save_path");
        if (savePath.isEmpty()) savePath = host(ctx).files().temporaryDirectory();
        String[] argv = new String[3];
        int argc = 0;
        String last = savePath;
        int p = savePath.indexOf(';');
        int from = 0;
        while (p >= 0) {
            argv[argc++] = savePath.substring(from, p);
            from = p + 1;
            last = savePath.substring(from);
            p = savePath.indexOf(';', from);
            if (argc > 1) break;
        }
        argv[argc++] = last;
        int dirdepth = 0;
        int filemode = 0600;
        if (argc > 1) {
            long depth = strtol(argv[0], 10);
            if (depth == Long.MIN_VALUE) {
                ctx.diagnostic("Warning", "The first parameter in session.save_path is invalid");
                return false;
            }
            dirdepth = (int) depth;
        }
        if (argc > 2) {
            long mode = strtol(argv[1], 8);
            if (mode == Long.MIN_VALUE || mode < 0 || mode > 07777) {
                ctx.diagnostic("Warning", "The second parameter in session.save_path is invalid");
                return false;
            }
            filemode = (int) mode;
        }
        closeModule(s);
        B1SessionState.Files data = new B1SessionState.Files();
        data.basedir = argv[argc - 1];
        data.dirdepth = dirdepth;
        data.filemode = filemode;
        s.mod = data;
        return true;
    }

    /** ZEND_STRTOL(text, NULL, base): Long.MIN_VALUE stands for ERANGE. */
    private static long strtol(String text, int base) {
        int i = 0, n = text.length();
        while (i < n && (text.charAt(i) == ' ' || text.charAt(i) >= '\t' && text.charAt(i) <= '\r')) i++;
        boolean negative = false;
        if (i < n && (text.charAt(i) == '+' || text.charAt(i) == '-')) negative = text.charAt(i++) == '-';
        long value = 0;
        for (; i < n; i++) {
            int digit = Character.digit(text.charAt(i), base);
            if (digit < 0) break;
            if (value > (Long.MAX_VALUE - digit) / base) return Long.MIN_VALUE;
            value = value * base + digit;
        }
        return negative ? -value : value;
    }

    /** PS_CLOSE_FUNC(files). */
    private static void closeModule(B1SessionState s) {
        if (s.mod != null) {
            s.mod.close();
            s.mod = null;
        }
    }

    /** php_session_valid_key: 1 to 256 of [a-zA-Z0-9,-]. */
    private static boolean validKey(byte[] key) {
        if (key.length == 0 || key.length > MAX_SID_LENGTH) return false;
        for (byte b : key) {
            if (!(b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z' || b >= '0' && b <= '9' || b == ',' || b == '-')) return false;
        }
        return true;
    }

    /** ps_files_path_create: basedir/[c/]...sess_KEY, or null for a key no longer than dirdepth or a long path. */
    private static String path(B1SessionState.Files d, byte[] key) {
        if (key.length <= d.dirdepth || d.basedir.getBytes(StandardCharsets.UTF_8).length + 2 * d.dirdepth + key.length
                + 5 + "sess_".length() + 1 > MAXPATHLEN) return null;
        StringBuilder sb = new StringBuilder(d.basedir).append('/');
        for (int i = 0; i < d.dirdepth; i++) sb.append((char) key[i]).append('/');
        return sb.append("sess_").append(new String(key, StandardCharsets.US_ASCII)).toString();
    }

    /**
     * ps_files_open: the data file of key, created when missing and locked exclusively (flock LOCK_EX: waits for
     * another request holding it); nothing (after php-src's warning) for an invalid key or a file that can't open.
     */
    private static void filesOpen(B1RequestContext ctx, String function, B1SessionState.Files d, byte[] key) {
        if (d.fd != null && d.lastKey != null && Arrays.equals(key, d.lastKey)) return;
        d.lastKey = null;
        d.close();
        if (!validKey(key)) {
            ctx.diagnostic("Warning", pfx(function) + "Session ID is too long or contains illegal characters. Only the "
                    + "A-Z, a-z, 0-9, \"-\", and \",\" characters are allowed");
            return;
        }
        String path = path(d, key);
        if (path == null) {
            ctx.diagnostic("Warning", pfx(function) + "Failed to create session data file path. Too short session ID, "
                    + "invalid save_path or path length exceeds " + MAXPATHLEN + " characters");
            return;
        }
        d.lastKey = key.clone();
        PhpFile file = host(ctx).files().file(path);
        boolean existed = file.exists(false);
        try {
            FileChannel channel = (FileChannel) file.open(OPEN);
            if (!existed) {
                try { file.setPermissions(d.filemode); } catch (IOException | UnsupportedOperationException ignored) { /* Windows */ }
            }
            d.fd = channel;
            d.lock = lock(channel);
        } catch (IOException e) {
            d.close();
            ctx.diagnostic("Warning", pfx(function) + "open(" + path + ", O_RDWR) failed: " + FileCore.strerror(e)
                    + " (" + FileCore.errno(e) + ")");
        }
    }

    /**
     * flock(fd, LOCK_EX): one byte far past the data (Windows enforces a locked range on reads and writes, where
     * flock is advisory), waiting while another request of this JVM holds it (FileChannel's locks are the JVM's).
     */
    private static FileLock lock(FileChannel channel) throws IOException {
        while (true) {
            try {
                return channel.lock(Long.MAX_VALUE - 1, 1, false);
            } catch (OverlappingFileLockException held) {
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("flock interrupted");
                }
            }
        }
    }

    /** PS_READ_FUNC(files): the file's bytes, or null (FAILURE). */
    private static byte[] filesRead(B1RequestContext ctx, String function, B1SessionState.Files d, byte[] key) {
        filesOpen(ctx, function, d, key);
        if (d.fd == null) return null;
        try {
            long size = d.fd.size();
            ByteBuffer buffer = ByteBuffer.allocate((int) size);
            long at = 0;
            while (buffer.hasRemaining()) {
                int n = d.fd.read(buffer, at);
                if (n < 0) break;
                at += n;
            }
            if (buffer.hasRemaining()) {
                ctx.diagnostic("Warning", pfx(function) + "Read returned less bytes than requested");
                return null;
            }
            return buffer.array();
        } catch (IOException e) {
            ctx.diagnostic("Warning", pfx(function) + "Read failed: " + FileCore.strerror(e) + " (" + FileCore.errno(e) + ")");
            return null;
        }
    }

    /** ps_files_write: the data replaces the file's. */
    private static boolean filesWrite(B1RequestContext ctx, String function, B1SessionState.Files d, byte[] key, byte[] data) {
        filesOpen(ctx, function, d, key);
        if (d.fd == null) return false;
        try {
            d.fd.truncate(0);
            ByteBuffer buffer = ByteBuffer.wrap(data);
            long at = 0;
            while (buffer.hasRemaining()) at += d.fd.write(buffer, at);
            return true;
        } catch (IOException e) {
            ctx.diagnostic("Warning", pfx(function) + "Write failed: " + FileCore.strerror(e) + " (" + FileCore.errno(e) + ")");
            return false;
        }
    }

    /** PS_UPDATE_TIMESTAMP_FUNC(files): the file's mtime is now; a missing file is written. */
    private static boolean filesUpdateTimestamp(B1RequestContext ctx, String function, B1SessionState.Files d, byte[] key, byte[] data) {
        String path = path(d, key);
        if (path == null) return false;
        long now = System.currentTimeMillis() / 1000;
        try {
            host(ctx).files().file(path).setTimes(now, now);
            return true;
        } catch (IOException e) {
            return filesWrite(ctx, function, d, key, data);
        }
    }

    /** PS_DESTROY_FUNC(files): the open data file is removed. */
    private static boolean filesDestroy(B1RequestContext ctx, B1SessionState.Files d, byte[] key) {
        String path = path(d, key);
        if (path == null) return false;
        if (d.fd != null) {
            d.close();
            PhpFile file = host(ctx).files().file(path);
            try {
                file.delete();
            } catch (IOException e) {
                if (file.exists(true)) return false;
            }
        }
        return true;
    }

    /** ps_files_key_exists. */
    private static boolean keyExists(B1RequestContext ctx, B1SessionState.Files d, byte[] key) {
        String path = path(d, key);
        return path != null && host(ctx).files().file(path).exists(true);
    }

    /** PS_GC_FUNC(files): the sess_ files of basedir not modified for maxlifetime seconds are deleted; -1 otherwise. */
    private static long filesGc(B1RequestContext ctx, String function, B1SessionState.Files d, long maxlifetime) {
        if (d.dirdepth != 0) return -1;
        PhpFile dir = host(ctx).files().file(d.basedir);
        List<String> names;
        try {
            names = dir.list();
        } catch (IOException e) {
            ctx.diagnostic("Notice", pfx(function) + "ps_files_cleanup_dir: opendir(" + d.basedir + ") failed: "
                    + FileCore.strerror(e) + " (" + FileCore.errno(e) + ")");
            return -1;
        }
        long now = System.currentTimeMillis() / 1000;
        long deleted = 0;
        for (String name : names) {
            if (!name.startsWith("sess_")) continue;
            PhpFile file = host(ctx).files().file(d.basedir + "/" + name);
            try {
                long[] stat = file.stat(true);
                if (now - stat[9] > maxlifetime) {
                    file.delete();
                    deleted++;
                }
            } catch (IOException ignored) {
                // a file that went away meanwhile
            }
        }
        return deleted;
    }

    /** php_session_create_id: sid_length random bytes as sid_bits_per_character characters each. */
    private static byte[] newId(B1RequestContext ctx) {
        int length = (int) atol(ctx.iniValue("session.sid_length"));
        int bits = (int) atol(ctx.iniValue("session.sid_bits_per_character"));
        byte[] random = RandomCore.randomBytes(host(ctx), length);
        byte[] out = new byte[length];
        int w = 0, have = 0, at = 0, mask = (1 << bits) - 1;
        for (int i = 0; i < length; i++) {
            if (have < bits) {
                w |= (random[at++] & 0xFF) << have;
                have += 8;
            }
            out[i] = HEXCONVTAB[w & mask];
            w >>>= bits;
            have -= bits;
        }
        return out;
    }

    /** PS_CREATE_SID_FUNC(files): a new id whose data file doesn't exist (three tries), or null. */
    private static byte[] filesCreateSid(B1RequestContext ctx, B1SessionState.Files d) {
        for (int tries = 0; tries < 4; tries++) {
            byte[] id = newId(ctx);
            if (d == null || !keyExists(ctx, d, id)) return id;
        }
        return null;
    }

    // ------------------------------------------------------------------ the session's life (session.c)

    /** php_session_initialize: false (FAILURE) when the session can't start; its status is then set. */
    private static boolean initialize(B1RequestContext ctx, String function, B1SessionState s) {
        s.status = B1SessionState.ACTIVE;
        if (!open(ctx, function, s)) {
            abort(s);
            ctx.diagnostic("Warning", pfx(function) + "Failed to initialize storage module: files (path: "
                    + ctx.iniValue("session.save_path") + ")");
            return false;
        }
        if (s.id == null || s.id.length == 0 || s.id[0] == 0) {
            s.id = filesCreateSid(ctx, s.mod);
            if (s.id == null) {
                abort(s);
                throw ctx.error("Error", "Failed to create session ID: files (path: " + ctx.iniValue("session.save_path") + ")");
            }
            if (flag(ctx, "session.use_cookies")) s.sendCookie = true;
        } else if (flag(ctx, "session.use_strict_mode") && !keyExists(ctx, s.mod, s.id)) {
            s.id = filesCreateSid(ctx, s.mod);
            if (s.id == null) {
                abort(s);
                throw ctx.error("Error", "Failed to create session ID: files (path: " + ctx.iniValue("session.save_path") + ")");
            }
            if (flag(ctx, "session.use_cookies")) s.sendCookie = true;
        }
        if (!resetId(ctx, function, s)) {
            abort(s);
            return false;
        }
        trackInit(ctx, s);
        byte[] data = filesRead(ctx, function, s.mod, s.id);
        if (data == null) {
            abort(s);
            ctx.diagnostic("Warning", pfx(function) + "Failed to read session data: files (path: "
                    + ctx.iniValue("session.save_path") + ")");
            return false;
        }
        gc(ctx, function, s, false);
        s.readData = flag(ctx, "session.lazy_write") ? data : null;
        if (data.length > 0) decode(ctx, function, s, data);
        B1Frame at = ctx.frame();
        s.startedFile = at == null ? null : at.file();
        s.startedLine = at == null ? 0 : at.line;
        return true;
    }

    /** php_session_gc: the number of files deleted, -1 when none was collected. */
    private static long gc(B1RequestContext ctx, String function, B1SessionState s, boolean immediate) {
        if (s.mod == null) return -1;
        boolean collect = immediate;
        long probability = number(ctx, "session.gc_probability");
        if (!collect && probability > 0) {
            if (s.random == null) s.random = new java.util.SplittableRandom();
            long divisor = number(ctx, "session.gc_divisor");
            // OnUpdateSessionDivisor refuses a divisor <= 0 (a php.ini/-d one too: the default stays)
            if (divisor <= 0) divisor = 100;
            collect = s.random.nextLong(divisor) < probability;
        }
        return collect ? filesGc(ctx, function, s.mod, number(ctx, "session.gc_maxlifetime")) : -1;
    }

    /** php_session_reset_id: the cookie (when due) and the SID constant; trans-sid rewriting stops. */
    private static boolean resetId(B1RequestContext ctx, String function, B1SessionState s) {
        if (s.id == null) {
            ctx.diagnostic("Warning", pfx(function) + "Cannot set session ID - session ID is not initialized");
            return false;
        }
        if (flag(ctx, "session.use_cookies") && s.sendCookie) {
            if (!sendCookie(ctx, function, s)) return false;
            s.sendCookie = false;
        }
        ctx.sessionSid(s.defineSid ? concat(ctx.iniValue("session.name").getBytes(StandardCharsets.UTF_8), s.id) : new byte[0]);
        if (flag(ctx, "session.use_trans_sid") && !flag(ctx, "session.use_only_cookies")) {
            B1Array cookies = ctx.findGlobal("_COOKIE") != null && ctx.findGlobal("_COOKIE").get() instanceof B1Array c ? c : null;
            boolean cookie = flag(ctx, "session.use_cookies") && cookies != null
                    && cookies.getOrMissing(ctx.arrayKey(B1Bytes.ofUtf8(ctx.iniValue("session.name")))) != B1Array.MISSING;
            if (!cookie) throw ctx.unsupported("session.use_trans_sid (URL rewriting)");
        }
        return true;
    }

    private static byte[] concat(byte[] name, byte[] id) {
        byte[] out = Arrays.copyOf(name, name.length + 1 + id.length);
        out[name.length] = '=';
        System.arraycopy(id, 0, out, name.length + 1, id.length);
        return out;
    }

    /** php_session_send_cookie: the session's Set-Cookie line replaces one already added for its name. */
    private static boolean sendCookie(B1RequestContext ctx, String function, B1SessionState s) {
        if (ctx.outputStarted()) {
            headersSent(ctx, function, "Session cookie cannot be sent after headers have already been sent");
            return false;
        }
        boolean secure = flag(ctx, "session.cookie_secure");
        boolean partitioned = flag(ctx, "session.cookie_partitioned");
        if (partitioned && !secure) {
            ctx.diagnostic("Warning", pfx(function) + "Partitioned session cookie cannot be used without also "
                    + "configuring it as secure");
            return false;
        }
        byte[] name = ctx.iniValue("session.name").getBytes(StandardCharsets.UTF_8);
        byte[] line = CookieCore.sessionCookieLine(name, s.id, number(ctx, "session.cookie_lifetime"),
                System.currentTimeMillis() / 1000, ctx.iniValue("session.cookie_path").getBytes(StandardCharsets.UTF_8),
                ctx.iniValue("session.cookie_domain").getBytes(StandardCharsets.UTF_8), secure, partitioned,
                flag(ctx, "session.cookie_httponly"), ctx.iniValue("session.cookie_samesite").getBytes(StandardCharsets.UTF_8));
        byte[] prefix = new byte[12 + name.length + 1];
        System.arraycopy("Set-Cookie: ".getBytes(StandardCharsets.US_ASCII), 0, prefix, 0, 12);
        System.arraycopy(name, 0, prefix, 12, name.length);
        prefix[prefix.length - 1] = '=';
        B1CoreBuiltins.removeHeaderPrefix(ctx, prefix);
        return B1CoreBuiltins.addHeader(ctx, line);
    }

    /** php_session_cache_limiter: 0, -1 (unknown limiter or no session), -2 (headers sent: the session aborts). */
    private static int cacheLimiter(B1RequestContext ctx, String function, B1SessionState s) {
        String limiter = ctx.iniValue("session.cache_limiter");
        if (limiter.isEmpty()) return 0;
        if (s.status != B1SessionState.ACTIVE) return -1;
        if (ctx.outputStarted()) {
            abort(s);
            headersSent(ctx, function, "Session cache limiter cannot be sent after headers have already been sent");
            return -2;
        }
        long expire = number(ctx, "session.cache_expire");
        switch (pl.codeloom.php.core.Ascii.lower(limiter)) {
            case "public": {
                long now = System.currentTimeMillis() / 1000 + expire * 60;
                header(ctx, "Expires: " + CookieCore.sessionGmtDate(now));
                header(ctx, "Cache-Control: public, max-age=" + expire * 60);
                lastModified(ctx);
                return 0;
            }
            case "private":
                header(ctx, "Expires: Thu, 19 Nov 1981 08:52:00 GMT");
                header(ctx, "Cache-Control: private, max-age=" + expire * 60);
                lastModified(ctx);
                return 0;
            case "private_no_expire":
                header(ctx, "Cache-Control: private, max-age=" + expire * 60);
                lastModified(ctx);
                return 0;
            case "nocache":
                header(ctx, "Expires: Thu, 19 Nov 1981 08:52:00 GMT");
                header(ctx, "Cache-Control: no-store, no-cache, must-revalidate");
                header(ctx, "Pragma: no-cache");
                return 0;
            default:
                return -1;
        }
    }

    private static void header(B1RequestContext ctx, String line) {
        B1CoreBuiltins.replaceHeader(ctx, line.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** last_modified: the script's (SG(request_info).path_translated) mtime. */
    private static void lastModified(B1RequestContext ctx) {
        String script = ctx.scriptPathTranslated();
        if (script == null) return;
        try {
            long[] stat = host(ctx).files().file(script).stat(true);
            header(ctx, "Last-Modified: " + CookieCore.sessionGmtDate(stat[9]));
        } catch (IOException ignored) {
            // VCWD_STAT failed: no header
        }
    }

    /** php_session_abort. */
    private static void abort(B1SessionState s) {
        if (s.status == B1SessionState.ACTIVE) {
            closeModule(s);
            s.status = B1SessionState.NONE;
        }
    }

    /** php_session_save_current_state then the status: the data is written (write) and the file closed. */
    private static void flush(B1RequestContext ctx, String function, B1SessionState s, boolean write) {
        if (s.status != B1SessionState.ACTIVE) return;
        try {
            if (write && sessionArray(s) != null && s.mod != null) {
                byte[] data = encode(ctx, function, s);
                boolean ok;
                if (data != null) {
                    ok = flag(ctx, "session.lazy_write") && s.readData != null && Arrays.equals(data, s.readData)
                            ? filesUpdateTimestamp(ctx, function, s.mod, s.id, data)
                            : filesWrite(ctx, function, s.mod, s.id, data);
                } else {
                    ok = filesWrite(ctx, function, s.mod, s.id, new byte[0]);
                }
                if (!ok && !host(ctx).exceptionPending()) {
                    ctx.diagnostic("Warning", pfx(function) + "Failed to write session data (files). Please verify that "
                            + "the current setting of session.save_path is correct (" + ctx.iniValue("session.save_path") + ")");
                }
            }
        } finally {
            closeModule(s);
            s.status = B1SessionState.NONE;
        }
    }

    /** php_session_destroy. */
    private static boolean destroy(B1RequestContext ctx, String function, B1SessionState s) {
        if (s.status != B1SessionState.ACTIVE) {
            ctx.diagnostic("Warning", pfx(function) + "Trying to destroy uninitialized session");
            return false;
        }
        boolean ok = true;
        if (s.id != null && s.mod != null && !filesDestroy(ctx, s.mod, s.id)) {
            ok = false;
            ctx.diagnostic("Warning", pfx(function) + "Session object destruction failed");
        }
        shutdownGlobals(ctx, s);
        return ok;
    }

    /** php_rshutdown_session_globals then php_rinit_session_globals: SID stays defined (its value too). */
    private static void shutdownGlobals(B1RequestContext ctx, B1SessionState s) {
        dropVars(ctx, s);
        closeModule(s);
        s.id = null;
        s.readData = null;
        s.startedFile = null;
        s.startedLine = 0;
        s.status = B1SessionState.NONE;
        s.defineSid = true;
    }

    /** session_regenerate_id(delete_old_session). */
    private static Object regenerateId(B1RequestContext ctx, String f, B1SessionState s, boolean delete) {
        if (s.status != B1SessionState.ACTIVE) {
            alreadyStarted(ctx, s, f, "Warning", "Session ID cannot be regenerated when there is no active session");
            return false;
        }
        if (ctx.outputStarted()) {
            headersSent(ctx, f, "Session ID cannot be regenerated after headers have already been sent");
            return false;
        }
        String savePath = ctx.iniValue("session.save_path");
        if (delete) {
            if (!filesDestroy(ctx, s.mod, s.id)) {
                closeModule(s);
                s.status = B1SessionState.NONE;
                ctx.diagnostic("Warning", pfx(f) + "Session object destruction failed. ID: files (path: " + savePath + ")");
                return false;
            }
        } else {
            byte[] data = encode(ctx, f, s);
            if (!filesWrite(ctx, f, s.mod, s.id, data == null ? new byte[0] : data)) {
                closeModule(s);
                s.status = B1SessionState.NONE;
                ctx.diagnostic("Warning", pfx(f) + "Session write failed. ID: files (path: " + savePath + ")");
                return false;
            }
        }
        closeModule(s);
        s.readData = null;
        s.id = null;
        if (!open(ctx, f, s)) {
            s.status = B1SessionState.NONE;
            throw ctx.error("Error", "Failed to open session: files (path: " + savePath + ")");
        }
        s.id = filesCreateSid(ctx, s.mod);
        if (s.id == null) {
            closeModule(s);
            s.status = B1SessionState.NONE;
            throw ctx.error("Error", "Failed to create new session ID: files (path: " + savePath + ")");
        }
        if (flag(ctx, "session.use_strict_mode")) {
            for (int limit = 3; limit-- > 0 && keyExists(ctx, s.mod, s.id);) {
                s.id = filesCreateSid(ctx, s.mod);
                if (s.id == null) {
                    closeModule(s);
                    s.status = B1SessionState.NONE;
                    throw ctx.error("Error", "Failed to create session ID by collision: files (path: " + savePath + ")");
                }
            }
        }
        if (filesRead(ctx, f, s.mod, s.id) == null) {
            closeModule(s);
            s.status = B1SessionState.NONE;
            throw ctx.error("Error", "Failed to create(read) session ID: files (path: " + savePath + ")");
        }
        if (flag(ctx, "session.use_cookies")) s.sendCookie = true;
        return resetId(ctx, f, s);
    }

    /** session_create_id(prefix): with the save handler's collision check while a session is active. */
    private static Object createId(B1RequestContext ctx, B1Builtin fn, B1SessionState s, Object[] args) {
        byte[] prefix = has(args, 0) ? str(ctx, fn, args[0], 0) : new byte[0];
        FileCore.path(host(ctx), prefix, fn.name, 1, fn.paramName(0));
        if (prefix.length > 0) {
            if (prefix.length > MAX_SID_LENGTH) throw valueError(ctx, fn, 0, "cannot be longer than " + MAX_SID_LENGTH + " characters");
            if (!validKey(prefix)) {
                ctx.diagnostic("Warning", pfx(fn.name) + "Prefix cannot contain special characters. Only the A-Z, a-z, "
                        + "0-9, \"-\", and \",\" characters are allowed");
                return false;
            }
        }
        byte[] id;
        if (s.status == B1SessionState.ACTIVE && s.mod != null) {
            id = null;
            for (int limit = 3; limit-- > 0;) {
                id = filesCreateSid(ctx, s.mod);
                if (id == null || !keyExists(ctx, s.mod, id)) break;
                id = null;
            }
        } else {
            id = newId(ctx);
        }
        if (id == null) {
            ctx.diagnostic("Warning", pfx(fn.name) + "Failed to create new ID");
            return false;
        }
        byte[] out = Arrays.copyOf(prefix, prefix.length + id.length);
        System.arraycopy(id, 0, out, prefix.length, id.length);
        return B1Bytes.wrap(out);
    }

    /** session_set_cookie_params(lifetime_or_options, path, domain, secure, httponly). */
    private static Object setCookieParams(B1RequestContext ctx, B1Builtin fn, B1SessionState s, Object[] args) {
        PhpHost host = host(ctx);
        String f = fn.name;
        B1Array options = args[0] instanceof B1Array array ? array : null;
        long lifetimeLong = options == null ? CoreArgs.integer(host, args[0], f, 1, fn.paramName(0), "array|int") : 0L;
        byte[] path = nullableStr(ctx, fn, args, 1);
        byte[] domain = nullableStr(ctx, fn, args, 2);
        Boolean secure = has(args, 3) && args[3] != null ? bool(ctx, fn, args[3], 3) : null;
        Boolean httponly = has(args, 4) && args[4] != null ? bool(ctx, fn, args[4], 4) : null;
        Boolean partitioned = null;
        byte[] lifetime = null, samesite = null;
        if (!flag(ctx, "session.use_cookies")) {
            ctx.diagnostic("Warning", pfx(f) + "Session cookies cannot be used when session.use_cookies is disabled");
            return false;
        }
        if (s.status == B1SessionState.ACTIVE) {
            alreadyStarted(ctx, s, f, "Warning", "Session cookie parameters cannot be changed when a session is active");
            return false;
        }
        if (ctx.outputStarted()) {
            headersSent(ctx, f, "Session cookie parameters cannot be changed after headers have already been sent");
            return false;
        }
        if (options != null) {
            if (path != null) throw valueError(ctx, fn, 1, "must be null when argument #1 ($lifetime_or_options) is an array");
            if (domain != null) throw valueError(ctx, fn, 2, "must be null when argument #1 ($lifetime_or_options) is an array");
            if (secure != null) throw valueError(ctx, fn, 3, "must be null when argument #1 ($lifetime_or_options) is an array");
            if (httponly != null) throw valueError(ctx, fn, 4, "must be null when argument #1 ($lifetime_or_options) is an array");
            int found = 0;
            for (int p = host.first(options); p >= 0; p = host.next(options, p)) {
                Object key = host.keyAt(options, p);
                Object value = host.valueAt(options, p);
                if (key instanceof Long) {
                    ctx.diagnostic("Warning", pfx(f) + "Argument #1 ($lifetime_or_options) cannot contain numeric keys");
                    continue;
                }
                String k = pl.codeloom.php.core.Ascii.lower(new String(host.bytes(key), StandardCharsets.ISO_8859_1));
                switch (k) {
                    case "lifetime" -> { lifetime = host.toBytes(value); found++; }
                    case "path" -> { path = host.toBytes(value); found++; }
                    case "domain" -> { domain = host.toBytes(value); found++; }
                    case "secure" -> { secure = B1RequestContext.truth(value); found++; }
                    case "partitioned" -> { partitioned = B1RequestContext.truth(value); found++; }
                    case "httponly" -> { httponly = B1RequestContext.truth(value); found++; }
                    case "samesite" -> { samesite = host.toBytes(value); found++; }
                    default -> ctx.diagnostic("Warning", pfx(f) + "Argument #1 ($lifetime_or_options) contains an "
                            + "unrecognized key \"" + cText(new String(host.bytes(key), StandardCharsets.UTF_8)) + "\"");
                }
            }
            if (found == 0) throw valueError(ctx, fn, 0, "must contain at least 1 valid key");
        } else {
            lifetime = Long.toString(lifetimeLong).getBytes(StandardCharsets.US_ASCII);
        }
        if (lifetime != null && !alterIni(ctx, f, "session.cookie_lifetime", utf8(lifetime))) return false;
        if (path != null && !alterIni(ctx, f, "session.cookie_path", utf8(path))) return false;
        if (domain != null && !alterIni(ctx, f, "session.cookie_domain", utf8(domain))) return false;
        if (secure != null && !alterIni(ctx, f, "session.cookie_secure", secure ? "1" : "0")) return false;
        if (partitioned != null && !alterIni(ctx, f, "session.cookie_partitioned", partitioned ? "1" : "0")) return false;
        if (httponly != null && !alterIni(ctx, f, "session.cookie_httponly", httponly ? "1" : "0")) return false;
        if (samesite != null && !alterIni(ctx, f, "session.cookie_samesite", utf8(samesite))) return false;
        return true;
    }

    /** session_start(options). */
    private static Object start(B1RequestContext ctx, B1Builtin fn, B1SessionState s, Object[] args) {
        String f = fn.name;
        B1Array options = has(args, 0) ? arr(ctx, fn, args[0], 0) : null;
        if (s.status == B1SessionState.ACTIVE) {
            alreadyStarted(ctx, s, f, "Notice", "Ignoring session_start() because a session is already active");
            return true;
        }
        if (flag(ctx, "session.use_cookies") && ctx.outputStarted()) {
            headersSent(ctx, f, "Session cannot be started after headers have already been sent");
            return false;
        }
        boolean readAndClose = false;
        if (options != null) {
            PhpHost host = host(ctx);
            for (int p = host.first(options); p >= 0; p = host.next(options, p)) {
                Object key = host.keyAt(options, p);
                Object value = host.valueAt(options, p);
                if (key instanceof Long) throw valueError(ctx, fn, 0, "must be of type array with keys as string");
                String name = new String(host.bytes(key), StandardCharsets.UTF_8);
                if (value instanceof B1Bytes || value instanceof Boolean || value instanceof Long) {
                    if (name.equals("read_and_close")) {
                        long tmp;
                        if (!(value instanceof B1Bytes)) {
                            tmp = (Long) ctx.castLong(value);
                        } else {
                            Number n = pl.codeloom.php.ir.PhpNumericString.parse(((B1Bytes) value).raw(), false);
                            if (!(n instanceof Long l)) {
                                throw ctx.error("TypeError", pfx(f) + "Option \"" + cText(name) + "\" value must be of "
                                        + "type compatible with int, \"" + cText(value.toString()) + "\" given");
                            }
                            tmp = l;
                        }
                        readAndClose = tmp > 0;
                    } else {
                        String setting = "session." + name;
                        String text = value instanceof Boolean b ? (b ? "1" : "") : value instanceof Long l
                                ? Long.toString(l) : value.toString();
                        boolean known = ctx.iniGet(setting) != Boolean.FALSE;
                        if (!known || !alterIni(ctx, f, setting, text)) {
                            ctx.diagnostic("Warning", pfx(f) + "Setting option \"" + cText(name) + "\" failed");
                        }
                    }
                } else {
                    throw ctx.error("TypeError", pfx(f) + "Option \"" + cText(name) + "\" must be of type "
                            + "string|int|bool, " + CoreArgs.valueName(host, value) + " given");
                }
            }
        }
        if (!phpSessionStart(ctx, f, s)) {
            s.status = B1SessionState.NONE;
            s.id = null;
        }
        if (s.status != B1SessionState.ACTIVE) {
            if (sessionArray(s) != null) clean(ctx, s);
            return false;
        }
        if (readAndClose) flush(ctx, f, s, false);
        return true;
    }

    /** php_session_start. */
    private static boolean phpSessionStart(B1RequestContext ctx, String f, B1SessionState s) {
        if (!serializer(ctx).equals("php") && !serializer(ctx).equals("php_serialize")) {
            throw ctx.unsupported("session.serialize_handler " + serializer(ctx));
        }
        boolean useCookies = flag(ctx, "session.use_cookies");
        boolean onlyCookies = flag(ctx, "session.use_only_cookies");
        s.defineSid = !onlyCookies;
        s.sendCookie = useCookies || onlyCookies;
        if (s.id == null) {
            byte[] name = ctx.iniValue("session.name").getBytes(StandardCharsets.UTF_8);
            if (useCookies && proposeFrom(ctx, s, "_COOKIE", name)) {
                s.sendCookie = false;
                s.defineSid = false;
            }
            if (!onlyCookies) {
                if (s.id == null) proposeFrom(ctx, s, "_GET", name);
                if (s.id == null) proposeFrom(ctx, s, "_POST", name);
                String referer = ctx.iniValue("session.referer_check");
                if (s.id != null && !referer.isEmpty() && externalReferer(ctx, referer)) s.id = null;
            }
        }
        if (s.id != null) {
            for (byte b : s.id) {
                if (b == 0) break;
                if ("\r\n\t <>'\"\\".indexOf(b & 0xFF) >= 0) {
                    s.id = null;
                    break;
                }
            }
        }
        return initialize(ctx, f, s) && cacheLimiter(ctx, f, s) != -2;
    }

    /** try_find_session_id_in_cookies / _in_global: true when the global array has the session name. */
    private static boolean proposeFrom(B1RequestContext ctx, B1SessionState s, String global, byte[] name) {
        B1Ref slot = ctx.findGlobal(global);
        if (slot == null || !(slot.get() instanceof B1Array array)) return false;
        Object value = array.getOrMissing(ctx.arrayKey(B1Bytes.wrap(name)));
        if (value == B1Array.MISSING) return false;
        if (value instanceof B1Ref ref) value = ref.get();
        // proposed_session_id_to_session_id
        if (value instanceof B1Bytes b) {
            s.id = b.raw().clone();
            s.sendCookie = false;
        } else {
            s.id = null;
            s.sendCookie = true;
        }
        return true;
    }

    /** should_invalidate_session_for_external_referer: $_SERVER['HTTP_REFERER'] doesn't contain the setting. */
    private static boolean externalReferer(B1RequestContext ctx, String check) {
        B1Ref slot = ctx.findGlobal("_SERVER");
        if (slot == null || !(slot.get() instanceof B1Array server)) return false;
        Object referer = server.getOrMissing(ctx.arrayKey(B1Bytes.ofUtf8("HTTP_REFERER")));
        if (referer instanceof B1Ref ref) referer = ref.get();
        if (!(referer instanceof B1Bytes b) || b.raw().length == 0) return false;
        return !b.toString().contains(check);
    }

    /**
     * RSHUTDOWN: an active session is written and closed, then the module's globals go (php_rshutdown_session_globals);
     * $_SESSION stays a global until the symbol table is freed.
     */
    static Throwable requestShutdown(B1RequestContext ctx, Throwable pending) {
        B1SessionState s = session(ctx);
        try {
            if (s.status == B1SessionState.ACTIVE) flush(ctx, SHUTDOWN, s, true);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        try {
            dropVars(ctx, s);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        s.reset();
        return pending;
    }
}
