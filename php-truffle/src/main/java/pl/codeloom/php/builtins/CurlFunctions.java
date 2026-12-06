package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.CurlConstants;
import pl.codeloom.php.core.CurlCore;
import pl.codeloom.php.core.CurlInfo;
import pl.codeloom.php.core.CurlMulti;
import pl.codeloom.php.core.CurlNative;
import pl.codeloom.php.core.CurlOptions;
import pl.codeloom.php.core.CurlPhpStream;
import pl.codeloom.php.core.CurlShare;
import pl.codeloom.php.core.CurlStream;
import pl.codeloom.php.core.PhpHost;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.ffi.NativeLibrary;
import pl.codeloom.php.ffi.Upcall;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpClass;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpFunction;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.PhpObject;
import pl.codeloom.php.runtime.PhpRef;
import pl.codeloom.php.runtime.SourceLocation;
import pl.codeloom.php.runtime.Str;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.Cleaner;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

/**
 * ext/curl on Truffle PHP: zend_parse_parameters and the classes here, everything else in the shared core
 * ({@link CurlCore}, {@link CurlOptions}, {@link CurlInfo}, {@link CurlMulti}, {@link CurlShare}), the same code B1
 * runs. CurlHandle, CurlMultiHandle, CurlShareHandle and CurlSharePersistentHandle carry the core's state as their
 * internal; libcurl's callbacks come in through {@link CurlCallbacks}' direct upcalls.
 *
 * <p>php-src frees a handle when its refcount drops to zero; here a {@link Cleaner} notices the object is
 * unreachable and the context frees the native handle at its next curl call, or when it ends (php's request end).
 */
final class CurlFunctions {
    private CurlFunctions() {
    }

    /** Notices CurlHandle objects (and the others) nothing reaches: their native parts are then queued to free. */
    static final Cleaner CLEANER = Cleaner.create();

    // ---- registration ----

    static void register(Registry r) {
        r.fn("curl_close", CurlFunctions::curlClose);
        r.fn("curl_copy_handle", CurlFunctions::curlCopyHandle);
        r.fn("curl_errno", CurlFunctions::curlErrno);
        r.fn("curl_error", CurlFunctions::curlError);
        r.fn("curl_escape", (context, a) -> curlEscape(context, a, true));
        r.fn("curl_unescape", (context, a) -> curlEscape(context, a, false));
        r.fn("curl_multi_setopt", CurlFunctions::curlMultiSetopt);
        r.fn("curl_exec", CurlFunctions::curlExec);
        r.fn("curl_file_create", CurlFunctions::curlFileCreate);
        r.fn("curl_getinfo", CurlFunctions::curlGetinfo);
        r.fn("curl_init", CurlFunctions::curlInit);
        r.fn("curl_upkeep", CurlFunctions::curlUpkeep);
        r.fn("curl_multi_add_handle", CurlFunctions::curlMultiAddHandle);
        r.fn("curl_multi_get_handles", CurlFunctions::curlMultiGetHandles);
        r.fn("curl_multi_close", CurlFunctions::curlMultiClose);
        r.fn("curl_multi_errno", CurlFunctions::curlMultiErrno);
        r.fn("curl_multi_exec", "01", CurlFunctions::curlMultiExec);
        r.fn("curl_multi_getcontent", CurlFunctions::curlMultiGetcontent);
        r.fn("curl_multi_info_read", "01", CurlFunctions::curlMultiInfoRead);
        r.fn("curl_multi_init", CurlFunctions::curlMultiInit);
        r.fn("curl_multi_remove_handle", CurlFunctions::curlMultiRemoveHandle);
        r.fn("curl_multi_select", CurlFunctions::curlMultiSelect);
        r.fn("curl_multi_strerror", (context, a) -> strerror(context, a, "curl_multi_strerror", CurlCore.MULTI));
        r.fn("curl_pause", CurlFunctions::curlPause);
        r.fn("curl_reset", CurlFunctions::curlReset);
        r.fn("curl_setopt_array", CurlFunctions::curlSetoptArray);
        r.fn("curl_setopt", CurlFunctions::curlSetopt);
        r.fn("curl_share_close", CurlFunctions::curlShareClose);
        r.fn("curl_share_errno", CurlFunctions::curlShareErrno);
        r.fn("curl_share_init", CurlFunctions::curlShareInit);
        r.fn("curl_share_setopt", CurlFunctions::curlShareSetopt);
        r.fn("curl_share_strerror", (context, a) -> strerror(context, a, "curl_share_strerror", CurlCore.SHARE));
        r.fn("curl_share_init_persistent", CurlFunctions::curlShareInitPersistent);
        r.fn("curl_strerror", (context, a) -> strerror(context, a, "curl_strerror", CurlCore.EASY));
        r.fn("curl_version", CurlFunctions::curlVersion);
    }

    /** The methods of CURLFile and CURLStringFile (curl_file.c), built once per language. */
    record Methods(List<PhpFunction> curlFile, List<PhpFunction> curlStringFile) {
    }

    static Methods methods(Registry r) {
        List<PhpFunction> curlFile = List.of(
                r.method("CURLFile", "__construct", false, a -> {
                    curlFileConstruct(TruffleCoreHost.AMBIENT, a[PhpFunction.ARG_THIS], a, "CURLFile::__construct");
                    return PhpNull.NULL;
                }),
                r.method("CURLFile", "getFilename", false, a -> curlFileProperty(a, "getFilename", "name")),
                r.method("CURLFile", "getMimeType", false, a -> curlFileProperty(a, "getMimeType", "mime")),
                r.method("CURLFile", "getPostFilename", false, a -> curlFileProperty(a, "getPostFilename", "postname")),
                r.method("CURLFile", "setMimeType", false,
                        a -> curlFileSetProperty(a, "setMimeType", "mime", "mime_type")),
                r.method("CURLFile", "setPostFilename", false,
                        a -> curlFileSetProperty(a, "setPostFilename", "postname", "posted_filename")));
        List<PhpFunction> curlStringFile = List.of(
                r.method("CURLStringFile", "__construct", false, CurlFunctions::curlStringFileConstruct));
        return new Methods(curlFile, curlStringFile);
    }

    /** MINIT's classes: the handles (final, not constructible with new, not serializable) and the file classes. */
    static void declareClasses(PhpContext context, Methods methods) {
        handleClass(context, "CurlHandle", "Cannot directly construct CurlHandle, use curl_init() instead",
                CurlFunctions::cloneHandle);
        handleClass(context, "CurlMultiHandle",
                "Cannot directly construct CurlMultiHandle, use curl_multi_init() instead", null);
        handleClass(context, "CurlShareHandle",
                "Cannot directly construct CurlShareHandle, use curl_share_init() instead", null);
        PhpClass persistent = handleClass(context, "CurlSharePersistentHandle",
                "Cannot directly construct CurlSharePersistentHandle, use curl_share_init_persistent() instead",
                null);
        persistent.addProperty(new PhpClass.PropertyDecl("options", PhpNull.NULL, PhpClass.PropertyDecl.PUBLIC));
        PhpClass curlFile = new PhpClass("CURLFile", null, false, false, context.getLanguage().rootShape(),
                "CURLFile");
        curlFile.addProperty(new PhpClass.PropertyDecl("name", Str.EMPTY, PhpClass.PropertyDecl.PUBLIC));
        curlFile.addProperty(new PhpClass.PropertyDecl("mime", Str.EMPTY, PhpClass.PropertyDecl.PUBLIC));
        curlFile.addProperty(new PhpClass.PropertyDecl("postname", Str.EMPTY, PhpClass.PropertyDecl.PUBLIC));
        for (PhpFunction method : methods.curlFile()) {
            curlFile.addMethod(method);
        }
        curlFile.setHandlers(new PhpClass.ObjectHandlers(null, null, false, false, true, false));
        context.declareClass(curlFile);
        PhpClass curlStringFile = new PhpClass("CURLStringFile", null, false, false,
                context.getLanguage().rootShape(), "CURLStringFile");
        curlStringFile.addProperty(new PhpClass.PropertyDecl("data", PhpNull.NULL, PhpClass.PropertyDecl.PUBLIC));
        curlStringFile.addProperty(new PhpClass.PropertyDecl("postname", PhpNull.NULL,
                PhpClass.PropertyDecl.PUBLIC));
        curlStringFile.addProperty(new PhpClass.PropertyDecl("mime", PhpNull.NULL, PhpClass.PropertyDecl.PUBLIC));
        for (PhpFunction method : methods.curlStringFile()) {
            curlStringFile.addMethod(method);
        }
        context.declareClass(curlStringFile);
    }

    private static PhpClass handleClass(PhpContext context, String name, String constructError,
                                        UnaryOperator<PhpObject> clone) {
        PhpClass phpClass = new PhpClass(name, null, false, false, context.getLanguage().rootShape(), name);
        // curl_cast_object: CurlHandle and CurlMultiHandle cast to int as their resources did; the share handles don't
        boolean castsToId = name.equals("CurlHandle") || name.equals("CurlMultiHandle");
        phpClass.setHandlers(new PhpClass.ObjectHandlers(constructError, clone, clone == null, castsToId, true, true));
        context.declareClass(phpClass);
        return phpClass;
    }

    /** The constants, for Builtins' table. */
    static void constants(Map<String, Object> into) {
        into.putAll(CurlConstants.VALUES);
    }

    // ---- parameter parsing (zend_parse_parameters' rules for the types ext/curl takes) ----

    private static void arity(Object[] a, String function, int min, int max) {
        Args.arity(a, function, min, max);
    }

    private static PhpHost host(PhpContext context) {
        return TruffleCoreHost.of(context);
    }

    private static CurlCore.Easy easy(PhpContext context, Object[] a, int index, String function) {
        return CurlCore.easy(host(context), Args.get(a, index, PhpNull.NULL), function, index + 1, "handle");
    }

    private static CurlMulti.Multi multi(PhpContext context, Object[] a, String function) {
        return CurlMulti.multi(host(context), Args.get(a, 0, PhpNull.NULL), function, 1);
    }

    private static CurlShare.Share share(PhpContext context, Object[] a, String function) {
        return CurlShare.share(host(context), Args.get(a, 0, PhpNull.NULL), function, 1);
    }

    /** Z_PARAM_LONG(_OR_NULL) in coercive mode (zend_parse_arg_long_weak); null for a null the type allows. */
    private static Long longArg(PhpContext context, Object[] a, int index, String function, String name,
                                boolean nullable) {
        Object value = Args.get(a, index, PhpNull.NULL);
        String type = nullable ? "?int" : "int";
        if (value instanceof Long l) {
            return l;
        }
        if (value == PhpNull.NULL) {
            if (nullable) {
                return null;
            }
            Args.deprecateNull(context, function, index, name, "int");
            return 0L;
        }
        if (value instanceof Boolean b) {
            return b ? 1L : 0L;
        }
        if (value instanceof Double d) {
            return doubleToLong(context, d, null, function, index, name, type);
        }
        if (value instanceof TruffleString s) {
            Object number = Convert.numericValue(s);
            if (number instanceof Long l) {
                return l;
            }
            if (number instanceof Double d) {
                return doubleToLong(context, d, s, function, index, name, type);
            }
        }
        throw Args.typeError(function, index + 1, name, type, value);
    }

    private static long doubleToLong(PhpContext context, double d, TruffleString string, String function, int index,
                                     String name, String type) {
        if (!(d >= -9.223372036854775808E18 && d < 9.223372036854775807E18)) {
            throw Args.typeError(function, index + 1, name, type, string != null ? string : d);
        }
        long l = (long) d;
        if (l != d) {
            String message = string != null
                    ? "Implicit conversion from float-string \"" + Str.java(string) + "\" to int loses precision"
                    : "Implicit conversion from float " + Convert.doubleToRepr(d) + " to int loses precision";
            ErrorFunctions.raise(context, ErrorFunctions.E_DEPRECATED, Str.of(message), SourceLocation.current());
        }
        return l;
    }

    /** Z_PARAM_STR(_OR_NULL) in coercive mode; null for a null the type allows. */
    private static TruffleString stringArg(PhpContext context, Object[] a, int index, String function, String name,
                                           boolean nullable) {
        return Args.string(context, a, index, function, name, nullable);
    }

    private static PhpArray arrayArg(Object[] a, int index, String function, String name) {
        Object value = Args.get(a, index, PhpNull.NULL);
        if (value instanceof PhpArray array) {
            return array;
        }
        throw Args.typeError(function, index + 1, name, "array", value);
    }

    // ---- easy handles ----

    @TruffleBoundary
    private static Object curlInit(PhpContext context, Object[] a) {
        arity(a, "curl_init", 0, 1);
        TruffleString url = Args.has(a, 0) ? stringArg(context, a, 0, "curl_init", "url", true) : null;
        return CurlCore.init(host(context), url == null ? null : Str.bytes(url));
    }

    /** curl_clone_obj: {@code clone $handle}, on the handle's own request. */
    @TruffleBoundary
    private static PhpObject cloneHandle(PhpObject object) {
        return (PhpObject) CurlCore.cloneHandle((CurlCore.Easy) object.getInternal());
    }

    @TruffleBoundary
    private static Object curlCopyHandle(PhpContext context, Object[] a) {
        arity(a, "curl_copy_handle", 1, 1);
        return CurlCore.copyHandle(easy(context, a, 0, "curl_copy_handle"));
    }

    @TruffleBoundary
    private static Object curlClose(PhpContext context, Object[] a) {
        CurlCore.deprecatedFunction(host(context), "curl_close");
        arity(a, "curl_close", 1, 1);
        CurlCore.close(host(context), easy(context, a, 0, "curl_close"));
        return PhpNull.NULL;
    }

    @TruffleBoundary
    private static Object curlReset(PhpContext context, Object[] a) {
        arity(a, "curl_reset", 1, 1);
        CurlCore.reset(easy(context, a, 0, "curl_reset"));
        return PhpNull.NULL;
    }

    @TruffleBoundary
    private static Object curlExec(PhpContext context, Object[] a) {
        arity(a, "curl_exec", 1, 1);
        return CurlCore.exec(easy(context, a, 0, "curl_exec"));
    }

    @TruffleBoundary
    private static Object curlErrno(PhpContext context, Object[] a) {
        arity(a, "curl_errno", 1, 1);
        return CurlCore.errno(easy(context, a, 0, "curl_errno"));
    }

    @TruffleBoundary
    private static Object curlError(PhpContext context, Object[] a) {
        arity(a, "curl_error", 1, 1);
        return CurlCore.error(host(context), easy(context, a, 0, "curl_error"));
    }

    @TruffleBoundary
    private static Object strerror(PhpContext context, Object[] a, String function, int kind) {
        arity(a, function, 1, 1);
        long code = longArg(context, a, 0, function, "error_code", false);
        return CurlCore.strerror(host(context), code, kind);
    }

    @TruffleBoundary
    private static Object curlEscape(PhpContext context, Object[] a, boolean escape) {
        String function = escape ? "curl_escape" : "curl_unescape";
        arity(a, function, 2, 2);
        CurlCore.Easy ch = easy(context, a, 0, function);
        byte[] string = Str.bytes(stringArg(context, a, 1, function, "string", false));
        return CurlCore.escape(host(context), ch, string, escape);
    }

    @TruffleBoundary
    private static Object curlPause(PhpContext context, Object[] a) {
        arity(a, "curl_pause", 2, 2);
        CurlCore.Easy ch = easy(context, a, 0, "curl_pause");
        long flags = longArg(context, a, 1, "curl_pause", "flags", false);
        return CurlCore.pause(ch, flags);
    }

    @TruffleBoundary
    private static Object curlUpkeep(PhpContext context, Object[] a) {
        arity(a, "curl_upkeep", 1, 1);
        return CurlCore.upkeep(easy(context, a, 0, "curl_upkeep"));
    }

    @TruffleBoundary
    private static Object curlSetopt(PhpContext context, Object[] a) {
        arity(a, "curl_setopt", 3, 3);
        CurlCore.Easy ch = easy(context, a, 0, "curl_setopt");
        long option = longArg(context, a, 1, "curl_setopt", "option", false);
        return CurlOptions.setopt(ch, option, Args.get(a, 2));
    }

    @TruffleBoundary
    private static Object curlSetoptArray(PhpContext context, Object[] a) {
        arity(a, "curl_setopt_array", 2, 2);
        CurlCore.Easy ch = easy(context, a, 0, "curl_setopt_array");
        PhpArray options = arrayArg(a, 1, "curl_setopt_array", "options");
        return CurlOptions.setoptArray(ch, options);
    }

    @TruffleBoundary
    private static Object curlGetinfo(PhpContext context, Object[] a) {
        arity(a, "curl_getinfo", 1, 2);
        CurlCore.Easy ch = easy(context, a, 0, "curl_getinfo");
        Long option = Args.has(a, 1) ? longArg(context, a, 1, "curl_getinfo", "option", true) : null;
        return CurlInfo.getinfo(ch, option);
    }

    @TruffleBoundary
    private static Object curlVersion(PhpContext context, Object[] a) {
        arity(a, "curl_version", 0, 0);
        return CurlInfo.version(host(context));
    }

    // ---- multi.c ----

    @TruffleBoundary
    private static Object curlMultiInit(PhpContext context, Object[] a) {
        arity(a, "curl_multi_init", 0, 0);
        return CurlMulti.init(host(context));
    }

    @TruffleBoundary
    private static Object curlMultiAddHandle(PhpContext context, Object[] a) {
        arity(a, "curl_multi_add_handle", 2, 2);
        CurlMulti.Multi mh = multi(context, a, "curl_multi_add_handle");
        return CurlMulti.addHandle(mh, easy(context, a, 1, "curl_multi_add_handle"));
    }

    @TruffleBoundary
    private static Object curlMultiRemoveHandle(PhpContext context, Object[] a) {
        arity(a, "curl_multi_remove_handle", 2, 2);
        CurlMulti.Multi mh = multi(context, a, "curl_multi_remove_handle");
        return CurlMulti.removeHandle(mh, easy(context, a, 1, "curl_multi_remove_handle"));
    }

    @TruffleBoundary
    private static Object curlMultiGetHandles(PhpContext context, Object[] a) {
        arity(a, "curl_multi_get_handles", 1, 1);
        return CurlMulti.getHandles(multi(context, a, "curl_multi_get_handles"));
    }

    @TruffleBoundary
    private static Object curlMultiSelect(PhpContext context, Object[] a) {
        arity(a, "curl_multi_select", 1, 2);
        CurlMulti.Multi mh = multi(context, a, "curl_multi_select");
        double timeout = Args.has(a, 1) ? Args.dbl(context, a, 1, "curl_multi_select", "timeout") : 1.0;
        return CurlMulti.select(mh, timeout);
    }

    @TruffleBoundary
    private static Object curlMultiExec(PhpContext context, Object[] a) {
        arity(a, "curl_multi_exec", 2, 2);
        CurlMulti.Multi mh = multi(context, a, "curl_multi_exec");
        return CurlMulti.exec(mh, Args.ref(a, 1));
    }

    @TruffleBoundary
    private static Object curlMultiGetcontent(PhpContext context, Object[] a) {
        arity(a, "curl_multi_getcontent", 1, 1);
        return CurlMulti.getcontent(easy(context, a, 0, "curl_multi_getcontent"));
    }

    @TruffleBoundary
    private static Object curlMultiInfoRead(PhpContext context, Object[] a) {
        arity(a, "curl_multi_info_read", 1, 2);
        CurlMulti.Multi mh = multi(context, a, "curl_multi_info_read");
        return CurlMulti.infoRead(mh, Args.has(a, 1) ? Args.ref(a, 1) : null);
    }

    @TruffleBoundary
    private static Object curlMultiClose(PhpContext context, Object[] a) {
        arity(a, "curl_multi_close", 1, 1);
        CurlMulti.close(multi(context, a, "curl_multi_close"));
        return PhpNull.NULL;
    }

    @TruffleBoundary
    private static Object curlMultiErrno(PhpContext context, Object[] a) {
        arity(a, "curl_multi_errno", 1, 1);
        return CurlMulti.errno(multi(context, a, "curl_multi_errno"));
    }

    @TruffleBoundary
    private static Object curlMultiSetopt(PhpContext context, Object[] a) {
        arity(a, "curl_multi_setopt", 3, 3);
        CurlMulti.Multi mh = multi(context, a, "curl_multi_setopt");
        long option = longArg(context, a, 1, "curl_multi_setopt", "option", false);
        return CurlMulti.setopt(mh, option, Args.get(a, 2));
    }

    // ---- share.c ----

    @TruffleBoundary
    private static Object curlShareInit(PhpContext context, Object[] a) {
        arity(a, "curl_share_init", 0, 0);
        return CurlShare.init(host(context));
    }

    @TruffleBoundary
    private static Object curlShareClose(PhpContext context, Object[] a) {
        CurlCore.deprecatedFunction(host(context), "curl_share_close");
        arity(a, "curl_share_close", 1, 1);
        share(context, a, "curl_share_close");
        return PhpNull.NULL;
    }

    @TruffleBoundary
    private static Object curlShareSetopt(PhpContext context, Object[] a) {
        arity(a, "curl_share_setopt", 3, 3);
        CurlShare.Share sh = share(context, a, "curl_share_setopt");
        long option = longArg(context, a, 1, "curl_share_setopt", "option", false);
        return CurlShare.setopt(host(context), sh, option, Args.get(a, 2));
    }

    @TruffleBoundary
    private static Object curlShareErrno(PhpContext context, Object[] a) {
        arity(a, "curl_share_errno", 1, 1);
        return CurlShare.errno(share(context, a, "curl_share_errno"));
    }

    /**
     * curl_share_init_persistent's handles, by the set of options: module globals, which ZTS php-src keeps per
     * thread, as here; they live as long as the thread.
     */
    private static final ThreadLocal<PersistentShares> PERSISTENT_SHARES =
            ThreadLocal.withInitial(PersistentShares::new);

    /**
     * A thread's persistent share handles. The thread's end drops its thread-local values, and the cleaner then
     * cleans the handles up, as GSHUTDOWN destroys CURL_G(persistent_curlsh). By then every context that ran on the
     * thread has closed, so no easy handle uses them.
     */
    private static final class PersistentShares {
        /** Written on the owning thread, read by the cleaner's thread after that thread has ended. */
        final Map<Long, MemorySegment> handles = new ConcurrentHashMap<>();

        PersistentShares() {
            Map<Long, MemorySegment> handles = this.handles;
            CLEANER.register(this, () -> {
                for (MemorySegment handle : handles.values()) {
                    CurlNative.shareCleanup(handle);
                }
            });
        }
    }

    /** The current thread's persistent share handles, for a fiber's thread to share: they are its worker's. */
    static Object persistentShares() {
        return PERSISTENT_SHARES.get();
    }

    /** Makes shares, a {@link #persistentShares}, the current thread's. */
    static void sharePersistentShares(Object shares) {
        PERSISTENT_SHARES.set((PersistentShares) shares);
    }

    @TruffleBoundary
    private static Object curlShareInitPersistent(PhpContext context, Object[] a) {
        arity(a, "curl_share_init_persistent", 1, 1);
        PhpArray options = arrayArg(a, 0, "curl_share_init_persistent", "share_options");
        return CurlShare.initPersistent(host(context), options, PERSISTENT_SHARES.get().handles);
    }

    // ---- curl_file.c ----

    /** curlfile_ctor: CURLFile's properties from (filename, mime type, posted filename). */
    private static void curlFileConstruct(PhpHost host, Object file, Object[] a, String function) {
        arity(a, function, 1, 3);
        byte[] filename = CoreArgs.string(host, Args.get(a, 0, PhpNull.NULL), function, 1, "filename");
        for (byte b : filename) {
            if (b == 0) {
                throw new PhpError("ValueError", function + "(): Argument #1 ($filename) must not contain any null "
                        + "bytes");
            }
        }
        byte[] mime = Args.has(a, 1) ? CoreArgs.nullableString(host, Args.get(a, 1), function, 2, "mime_type") : null;
        byte[] postname = Args.has(a, 2) ? CoreArgs.nullableString(host, Args.get(a, 2), function, 3, "posted_filename")
                : null;
        CurlCore.fileProperties(host, file, filename, mime, postname);
    }

    @TruffleBoundary
    private static Object curlFileCreate(PhpContext context, Object[] a) {
        PhpObject file = context.getClass("CURLFile").instantiate();
        curlFileConstruct(host(context), file, a, "curl_file_create");
        return file;
    }

    @TruffleBoundary
    private static Object curlFileProperty(Object[] a, String method, String name) {
        arity(a, "CURLFile::" + method, 0, 0);
        Object value = PhpRef.deref(((PhpObject) a[PhpFunction.ARG_THIS]).getProperty(name));
        return value == null ? PhpNull.NULL : value;
    }

    @TruffleBoundary
    private static Object curlFileSetProperty(Object[] a, String method, String name, String parameter) {
        String function = "CURLFile::" + method;
        arity(a, function, 1, 1);
        byte[] value = CoreArgs.string(TruffleCoreHost.AMBIENT, Args.get(a, 0, PhpNull.NULL), function, 1, parameter);
        ((PhpObject) a[PhpFunction.ARG_THIS]).setProperty(name, Str.of(value));
        return PhpNull.NULL;
    }

    @TruffleBoundary
    private static Object curlStringFileConstruct(Object[] a) {
        String function = "CURLStringFile::__construct";
        arity(a, function, 2, 3);
        PhpHost host = TruffleCoreHost.AMBIENT;
        byte[] data = CoreArgs.string(host, Args.get(a, 0, PhpNull.NULL), function, 1, "data");
        byte[] postname = CoreArgs.string(host, Args.get(a, 1, PhpNull.NULL), function, 2, "postname");
        byte[] mime = Args.has(a, 2) ? CoreArgs.string(host, Args.get(a, 2), function, 3, "mime") : null;
        CurlCore.stringFileProperties(host, a[PhpFunction.ARG_THIS], data, postname, mime);
        return PhpNull.NULL;
    }

    // ---- PHP streams as the core sees them ----

    /**
     * A PHP stream behind curl's CURLOPT_FILE and its kin, or a CURLFile part's file: the core's adapter, with Truffle
     * PHP's close (the context closes what curl leaves open) and CURLOPT_STDERR's FILE* through fopencookie.
     */
    static final class Stream extends CurlPhpStream {
        Stream(PhpStream stream) {
            super(TruffleCoreHost.AMBIENT, stream);
        }

        @Override
        public void close() {
            FileFunctions.closeStream(stream);
        }

        @Override
        public Stdio stdio() {
            return StderrFile.open(stream);
        }
    }

    // ---- CURLOPT_STDERR: a FILE* over a PHP stream ----

    /**
     * What php_stream_cast(PHP_STREAM_AS_STDIO) gives libcurl for CURLOPT_STDERR: glibc's fopencookie over the
     * stream (as php-src makes for streams that aren't plain files), unbuffered, so libcurl's verbose text reaches the
     * stream as it is written.
     */
    static final class StderrFile implements CurlStream.Stdio {
        private static final AtomicLong IDS = new AtomicLong();
        private static final Map<Long, PhpStream> STREAMS = new ConcurrentHashMap<>();

        private final MemorySegment fp;
        private final long cookie;

        private StderrFile(MemorySegment fp, long cookie) {
            this.fp = fp;
            this.cookie = cookie;
        }

        /** A FILE* writing to the stream; null where the C library has no fopencookie. */
        static StderrFile open(PhpStream stream) {
            if (!Cookie.AVAILABLE) {
                return null;
            }
            long id = IDS.incrementAndGet();
            // the cookie's stream is known before the FILE* exists, and forgotten if none is made
            STREAMS.put(id, stream);
            MemorySegment fp = null;
            try {
                fp = Cookie.open(id);
            } finally {
                if (fp == null) {
                    STREAMS.remove(id);
                }
            }
            return fp == null ? null : new StderrFile(fp, id);
        }

        @Override
        public MemorySegment fp() {
            return fp;
        }

        @Override
        public void close() {
            try {
                Cookie.close(fp);
            } finally {
                STREAMS.remove(cookie);
            }
        }

        /** The cookie's write: the bytes to the PHP stream. */
        static long cookieWrite(MemorySegment cookie, MemorySegment buffer, long size) {
            PhpStream stream = STREAMS.get(cookie.address());
            if (stream == null) {
                return -1;
            }
            try {
                int written = stream.write(size <= 0 ? new byte[0]
                        : buffer.reinterpret(size).toArray(ValueLayout.JAVA_BYTE));
                return written < 0 ? -1 : written;
            } catch (Throwable t) {
                return -1;
            }
        }

        /**
         * glibc's fopencookie, setvbuf and fclose, and the cookie's write as a direct upcall: declared with the image
         * (NativeCallsFeature). The C library's lookup (Linker.defaultLookup) doesn't exist in a -H:+StaticExecutable
         * image.
         */
        private static final class Libc {
            static final StructLayout IO = MemoryLayout.structLayout(CurlNative.PTR.withName("read"),
                    CurlNative.PTR.withName("write"), CurlNative.PTR.withName("seek"),
                    CurlNative.PTR.withName("close"));
            static final MethodHandle FOPENCOOKIE = NativeLibrary.LIBC.downcall("fopencookie",
                    FunctionDescriptor.of(CurlNative.PTR, CurlNative.PTR, CurlNative.PTR, IO));
            static final MethodHandle SETVBUF = NativeLibrary.LIBC.downcall("setvbuf", FunctionDescriptor.of(
                    CurlNative.INT, CurlNative.PTR, CurlNative.PTR, CurlNative.INT, CurlNative.SIZE_T));
            static final MethodHandle FCLOSE = NativeLibrary.LIBC.downcall("fclose",
                    FunctionDescriptor.of(CurlNative.INT, CurlNative.PTR));
            static final Upcall COOKIE_WRITE = Upcall.of(MethodHandles.lookup(), StderrFile.class, "cookieWrite",
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, CurlNative.PTR, CurlNative.PTR, CurlNative.SIZE_T));

            private Libc() {
            }
        }

        /** Whether the C library has fopencookie, and its functions struct: native state, run time. */
        private static final class Cookie {
            static final boolean AVAILABLE;
            private static final MemorySegment FUNCTIONS;

            static {
                MemorySegment functions = null;
                try {
                    if (NativeLibrary.LIBC.has("fopencookie")) {
                        functions = Arena.global().allocate(Libc.IO);
                        functions.set(CurlNative.PTR, 8, Libc.COOKIE_WRITE.stub());
                    }
                } catch (Throwable t) {
                    functions = null;
                }
                FUNCTIONS = functions;
                AVAILABLE = functions != null;
            }

            static MemorySegment open(long id) {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment fp = (MemorySegment) Libc.FOPENCOOKIE.invokeExact(MemorySegment.ofAddress(id),
                            CurlNative.cString(arena, "w".getBytes(StandardCharsets.US_ASCII)), FUNCTIONS);
                    if (fp.equals(MemorySegment.NULL)) {
                        return null;
                    }
                    int ignored = (int) Libc.SETVBUF.invokeExact(fp, MemorySegment.NULL, 2, 0L); // _IONBF
                    return fp;
                } catch (Throwable t) {
                    throw CurlNative.failure(t);
                }
            }

            static void close(MemorySegment fp) {
                try {
                    int ignored = (int) Libc.FCLOSE.invokeExact(fp);
                } catch (Throwable t) {
                    throw CurlNative.failure(t);
                }
            }
        }
    }
}
