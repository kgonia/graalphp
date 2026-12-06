package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CurlCore;
import pl.codeloom.php.core.CurlInfo;
import pl.codeloom.php.core.CurlMulti;
import pl.codeloom.php.core.CurlNative;
import pl.codeloom.php.core.CurlOptions;
import pl.codeloom.php.core.CurlShare;

import java.util.List;

/**
 * ext/curl on B1: zend_parse_parameters here, everything else in the shared core ({@link CurlCore},
 * {@link CurlOptions}, {@link CurlInfo}, {@link CurlMulti}, {@link CurlShare}: the code Truffle PHP's CurlFunctions
 * calls). CurlHandle, CurlMultiHandle and CurlShareHandle objects are {@link B1InternalObject}s whose internal is the
 * core's state, freed (curl_easy_cleanup, curl_multi_cleanup) at the object's last release. libcurl's callbacks
 * run on the thread inside the transfer (the request's platform thread, a fiber's own one inside a fiber).
 *
 * <p>The builtins that can run PHP code (a callback, a destructor, an argument's __toString) hold their arguments
 * for the call as php-src's frame does; a callable option is checked when set and its object or closure counted
 * while the handle keeps it ({@link #callable}).
 */
final class B1CurlBuiltins extends B1Module {
    // plain: no PHP code runs
    private static final int ERRNO = 1, ERROR = 2, VERSION = 5, MULTI_INIT = 6, MULTI_GETCONTENT = 7,
            MULTI_ERRNO = 9, MULTI_GET_HANDLES = 11, SHARE_INIT = 12, SHARE_ERRNO = 14, SHARE_INIT_PERSISTENT = 16;
    // held: a callback, a destructor, a __toString, or a diagnostic's handler (an error handler, an output
    // handler the notice flushes through) may run
    private static final int HELD = 100, INIT = 100, SETOPT = 101, SETOPT_ARRAY = 102, EXEC = 103, RESET = 104,
            COPY_HANDLE = 105, ESCAPE = 106, UNESCAPE = 107, PAUSE = 108, UPKEEP = 109, MULTI_ADD_HANDLE = 110,
            MULTI_REMOVE_HANDLE = 111, MULTI_EXEC = 112, MULTI_INFO_READ = 113, MULTI_CLOSE = 114,
            MULTI_SETOPT = 115, SHARE_SETOPT = 116, FILE_CREATE = 117, CLOSE = 118, STRERROR = 119, GETINFO = 120,
            MULTI_SELECT = 121, MULTI_STRERROR = 122, SHARE_CLOSE = 123, SHARE_STRERROR = 124;

    static void register(B1BuiltinRegistry.Builder b) {
        B1CurlBuiltins m = new B1CurlBuiltins();
        b.add("curl_close", m, CLOSE);
        b.add("curl_errno", m, ERRNO);
        b.add("curl_error", m, ERROR);
        b.add("curl_strerror", m, STRERROR);
        b.add("curl_getinfo", m, GETINFO);
        b.add("curl_version", m, VERSION);
        b.add("curl_multi_init", m, MULTI_INIT);
        b.add("curl_multi_getcontent", m, MULTI_GETCONTENT);
        b.add("curl_multi_select", m, MULTI_SELECT);
        b.add("curl_multi_errno", m, MULTI_ERRNO);
        b.add("curl_multi_strerror", m, MULTI_STRERROR);
        b.add("curl_multi_get_handles", m, MULTI_GET_HANDLES);
        b.add("curl_share_init", m, SHARE_INIT);
        b.add("curl_share_close", m, SHARE_CLOSE);
        b.add("curl_share_errno", m, SHARE_ERRNO);
        b.add("curl_share_strerror", m, SHARE_STRERROR);
        b.add("curl_share_init_persistent", m, SHARE_INIT_PERSISTENT);
        b.add("curl_init", m, INIT);
        b.add("curl_setopt", m, SETOPT);
        b.add("curl_setopt_array", m, SETOPT_ARRAY);
        b.add("curl_exec", m, EXEC);
        b.add("curl_reset", m, RESET);
        b.add("curl_copy_handle", m, COPY_HANDLE);
        b.add("curl_escape", m, ESCAPE);
        b.add("curl_unescape", m, UNESCAPE);
        b.add("curl_pause", m, PAUSE);
        b.add("curl_upkeep", m, UPKEEP);
        b.add("curl_multi_add_handle", m, MULTI_ADD_HANDLE);
        b.add("curl_multi_remove_handle", m, MULTI_REMOVE_HANDLE);
        b.add("curl_multi_exec", m, MULTI_EXEC);
        b.add("curl_multi_info_read", m, MULTI_INFO_READ);
        b.add("curl_multi_close", m, MULTI_CLOSE);
        b.add("curl_multi_setopt", m, MULTI_SETOPT);
        b.add("curl_share_setopt", m, SHARE_SETOPT);
        b.add("curl_file_create", m, FILE_CREATE);
        b.addClass("CurlHandle", () -> B1BuiltinRegistry.internalClass("CurlHandle",
                "Cannot directly construct CurlHandle, use curl_init() instead", List.of()));
        b.addClass("CurlMultiHandle", () -> B1BuiltinRegistry.internalClass("CurlMultiHandle",
                "Cannot directly construct CurlMultiHandle, use curl_multi_init() instead", List.of()));
        b.addClass("CurlShareHandle", () -> B1BuiltinRegistry.internalClass("CurlShareHandle",
                "Cannot directly construct CurlShareHandle, use curl_share_init() instead", List.of()));
        b.addClass("CurlSharePersistentHandle", () -> B1BuiltinRegistry.internalClass("CurlSharePersistentHandle",
                "Cannot directly construct CurlSharePersistentHandle, use curl_share_init_persistent() instead",
                List.of("options")));
        b.addClass("CURLFile", B1CurlFile::curlFile);
        b.addClass("CURLStringFile", B1CurlFile::curlStringFile);
    }

    /** curl_cast_object: (int) of a CurlHandle or CurlMultiHandle is its object id, as their resources' were. */
    static boolean castsToId(B1InternalObject object) {
        return object.internal() instanceof CurlCore.Easy || object.internal() instanceof CurlMulti.Multi;
    }

    /**
     * ext/curl's callable options (PhpHost#curlCallable): checked as zend_is_callable_ex does (php-src's reason when
     * it isn't), the object it binds pinned in the same step, then counted as zend_fcc_addref counts it (the
     * closure, which holds its own $this, else the bound object) and the pin given up.
     */
    static Object callable(B1RequestContext ctx, Object value) {
        Object resolved = B1ArrayBuiltins.check(ctx, value);
        if (!(resolved instanceof B1Callable target)) return resolved;
        Checked pinned = pinned(ctx, target, value);
        B1Closure closure = value instanceof B1Closure c ? c : null;
        Object held = closure != null ? closure : pinned.self();
        B1Object.retain(held);
        B1Thrown.propagate(unpinned(ctx, pinned, null));
        return new CurlCore.Callback(new Checked(target, pinned.self(), closure),
                held == null ? new Object[0] : new Object[] {held});
    }

    private static void available(B1RequestContext ctx) {
        if (!CurlNative.available()) throw ctx.unsupported("ext/curl without libcurl");
    }

    private static CurlCore.Easy easy(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        return CurlCore.easy(host(ctx), value, fn.name, index + 1, fn.paramName(index));
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        available(ctx);
        if (fn.id >= HELD) return held(ctx, fn, args);
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case ERRNO: return CurlCore.errno(easy(ctx, fn, args[0], 0));
            case ERROR: return CurlCore.error(host, easy(ctx, fn, args[0], 0));
            case VERSION: return CurlInfo.version(host);
            case MULTI_INIT: return CurlMulti.init(host);
            case MULTI_GETCONTENT: return CurlMulti.getcontent(easy(ctx, fn, args[0], 0));
            case MULTI_ERRNO: return CurlMulti.errno(CurlMulti.multi(host, args[0], fn.name, 1));
            case MULTI_GET_HANDLES: return CurlMulti.getHandles(CurlMulti.multi(host, args[0], fn.name, 1));
            case SHARE_INIT: return CurlShare.init(host);
            case SHARE_ERRNO: return CurlShare.errno(CurlShare.share(host, args[0], fn.name, 1));
            case SHARE_INIT_PERSISTENT:
                // CURL_G(persistent_curlsh) outlives the request: B1 keeps no state across requests
                throw ctx.unsupported("curl_share_init_persistent (persistent share handles)");
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** The builtins that may run PHP code: their arguments held for the call, as php-src's frame holds them. */
    private Object held(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try { result = call(ctx, fn, held); }
        catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    private static Object call(B1RequestContext ctx, B1Builtin fn, Object[] held) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case INIT: return CurlCore.init(host, nullableString(ctx, fn, held, 0));
            case SETOPT: {
                CurlCore.Easy ch = easy(ctx, fn, held[0], 0);
                return CurlOptions.setopt(ch, lng(ctx, fn, held[1], 1), held[2]);
            }
            case SETOPT_ARRAY: {
                CurlCore.Easy ch = easy(ctx, fn, held[0], 0);
                return CurlOptions.setoptArray(ch, arr(ctx, fn, held[1], 1));
            }
            case EXEC: return CurlCore.exec(easy(ctx, fn, held[0], 0));
            case RESET: {
                CurlCore.reset(easy(ctx, fn, held[0], 0));
                return null;
            }
            case COPY_HANDLE: return CurlCore.copyHandle(easy(ctx, fn, held[0], 0));
            case ESCAPE, UNESCAPE: {
                CurlCore.Easy ch = easy(ctx, fn, held[0], 0);
                return CurlCore.escape(host, ch, string(ctx, fn, held, 1), fn.id == ESCAPE);
            }
            case PAUSE: {
                CurlCore.Easy ch = easy(ctx, fn, held[0], 0);
                return CurlCore.pause(ch, lng(ctx, fn, held[1], 1));
            }
            case UPKEEP: return CurlCore.upkeep(easy(ctx, fn, held[0], 0));
            case MULTI_ADD_HANDLE, MULTI_REMOVE_HANDLE: {
                CurlMulti.Multi mh = CurlMulti.multi(host, held[0], fn.name, 1);
                CurlCore.Easy ch = easy(ctx, fn, held[1], 1);
                return fn.id == MULTI_ADD_HANDLE ? CurlMulti.addHandle(mh, ch) : CurlMulti.removeHandle(mh, ch);
            }
            case MULTI_EXEC: return CurlMulti.exec(CurlMulti.multi(host, held[0], fn.name, 1), held[1]);
            case MULTI_INFO_READ: {
                CurlMulti.Multi mh = CurlMulti.multi(host, held[0], fn.name, 1);
                return CurlMulti.infoRead(mh, has(held, 1) ? held[1] : null);
            }
            case MULTI_CLOSE: {
                CurlMulti.close(CurlMulti.multi(host, held[0], fn.name, 1));
                return null;
            }
            case MULTI_SETOPT: {
                CurlMulti.Multi mh = CurlMulti.multi(host, held[0], fn.name, 1);
                return CurlMulti.setopt(mh, lng(ctx, fn, held[1], 1), held[2]);
            }
            case SHARE_SETOPT: {
                CurlShare.Share sh = CurlShare.share(host, held[0], fn.name, 1);
                return CurlShare.setopt(host, sh, lng(ctx, fn, held[1], 1), held[2]);
            }
            case FILE_CREATE: return B1CurlFile.create(ctx, fn, held);
            case CLOSE: {
                // #[\Deprecated]: the notice comes first, with the handle held
                CurlCore.deprecatedFunction(host, "curl_close");
                CurlCore.close(host, easy(ctx, fn, held[0], 0));
                return null;
            }
            case SHARE_CLOSE: {
                CurlCore.deprecatedFunction(host, "curl_share_close");
                CurlShare.share(host, held[0], fn.name, 1);
                return null;
            }
            case STRERROR: return CurlCore.strerror(host, lng(ctx, fn, held[0], 0), CurlCore.EASY);
            case MULTI_STRERROR: return CurlCore.strerror(host, lng(ctx, fn, held[0], 0), CurlCore.MULTI);
            case SHARE_STRERROR: return CurlCore.strerror(host, lng(ctx, fn, held[0], 0), CurlCore.SHARE);
            case GETINFO: {
                CurlCore.Easy ch = easy(ctx, fn, held[0], 0);
                return CurlInfo.getinfo(ch, nullableLng(ctx, fn, held, 1));
            }
            case MULTI_SELECT: {
                CurlMulti.Multi mh = CurlMulti.multi(host, held[0], fn.name, 1);
                return CurlMulti.select(mh, has(held, 1) ? dbl(ctx, fn, held[1], 1) : 1.0);
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /**
     * Z_PARAM_STR of a held argument: an object goes once converted, as zend_parse_arg_str_weak replaces it in
     * php-src's frame (its destructor runs then).
     */
    static byte[] string(B1RequestContext ctx, B1Builtin fn, Object[] held, int index) {
        Object value = held[index];
        if (value instanceof B1Bytes b) return b.raw();
        byte[] s = str(ctx, fn, value, index);
        converted(ctx, held, index);
        return s;
    }

    /** ?string of a held argument (null or not passed: null). */
    static byte[] nullableString(B1RequestContext ctx, B1Builtin fn, Object[] held, int index) {
        if (!has(held, index) || held[index] == null) return null;
        Object value = held[index];
        if (value instanceof B1Bytes b) return b.raw();
        byte[] s = pl.codeloom.php.core.CoreArgs.string(host(ctx), value, fn.name, index + 1, fn.paramName(index),
                "?string");
        converted(ctx, held, index);
        return s;
    }
}
