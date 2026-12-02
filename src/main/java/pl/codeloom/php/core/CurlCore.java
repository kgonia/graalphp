package pl.codeloom.php.core;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static pl.codeloom.php.core.CurlNative.CURLE_OK;

/**
 * ext/curl's easy handles (interface.c) over libcurl ({@link CurlNative}), shared by both runtimes: a CurlHandle
 * object carries an {@link Easy} (php_curl) as its internal state; the options are {@link CurlOptions}', the transfer
 * information {@link CurlInfo}'s, the multi and share handles {@link CurlMulti}'s and {@link CurlShare}'s. libcurl
 * calls the handle's callbacks synchronously on the thread inside the transfer, through {@link CurlUpcalls}; they reach
 * PHP through the host that made the handle.
 *
 * <p>A callback that throws leaves the exception pending, as EG(exception): libcurl carries on (no callback after it
 * runs PHP code, as zend_call_function runs none with an exception set) and the curl function throws it when libcurl
 * returns. The values a handle keeps (callables, private data, post fields, streams, its share handle) are counted as
 * php-src counts them and given up when its object is freed ({@link Easy#close}).
 */
public final class CurlCore {
    private CurlCore() {
    }

    // php_curl's write and read methods (curl_private.h)
    static final int STDOUT = 0;
    static final int FILE = 1;
    static final int USER = 2;
    static final int DIRECT = 3;
    static final int RETURN = 4;
    static final int IGNORE = 7;

    /** CURLINFO_HEADER_OUT: an option (curl_setopt) and an info (curl_getinfo) of PHP's. */
    static final int INFO_HEADER_OUT = 2;

    private static final Object MISSING = CoreValues.MISSING;
    private static final Object[] NONE = {};

    /**
     * A callable option's value as php-src's zend_fcall_info_cache keeps it after zend_fcc_addref: the host's
     * resolved target (what PhpHost#curlCall calls), and the values it counts while a handle keeps it (the bound object, the closure).
     */
    public record Callback(Object target, Object[] held) {
        /** A callback that counts nothing (a function, a static method, or a host that doesn't count). */
        public static Callback of(Object target) {
            return new Callback(target, NONE);
        }
    }

    /** php_curl_write: a write or header handler. */
    static final class Write {
        int method;
        Callback fcc;
        /** The stream of PHP_CURL_FILE (counted), and what writes to it. */
        PhpResource stream;
        CurlStream target;
        /** smart_str buf: null until something is appended (PHP_CURL_RETURN). */
        ByteSink buf;
    }

    /** php_curl_read. */
    static final class Read {
        int method;
        Callback fcc;
        /** CURLOPT_INFILE's stream (counted), and what reads from it. */
        PhpResource stream;
        CurlStream source;
    }

    /** What clones of a handle share and the last of them frees (php_curl's to_free and clone count). */
    static final class ToFree {
        /** The mime structures of CURLOPT_POSTFIELDS arrays (to_free->post). */
        final List<MemorySegment> post = new ArrayList<>();
        /** CURLFile parts' read state (to_free->stream). */
        final List<MimeSource> stream = new ArrayList<>();
        /** The slists: by option for an unshared handle, then appended for clones (to_free->slist). */
        final Map<Object, MemorySegment> slist = new LinkedHashMap<>();
        int clones = 1;
    }

    /** CURLFile's mime_data_cb_arg: the file a part reads, opened on demand. */
    static final class MimeSource {
        final long id;
        final PhpHost host;
        final byte[] filename;
        CurlStream stream;

        MimeSource(long id, PhpHost host, byte[] filename, CurlStream stream) {
            this.id = id;
            this.host = host;
            this.filename = filename;
            this.stream = stream;
        }

        void close() {
            CurlStream open = stream;
            if (open != null) {
                stream = null;
                open.close();
            }
        }
    }

    /**
     * CURLOPT_STDERR's FILE* over a PHP stream, which curl_easy_duphandle copies into each copy of the handle (and
     * libcurl into a pushed stream's): closed once no handle uses it, as php-src's FILE* is the stream's and every
     * copy counts the stream.
     */
    static final class Stderr {
        final CurlStream.Stdio file;
        int users = 1;

        Stderr(CurlStream.Stdio file) {
            this.file = file;
        }
    }

    /** The native part of a CurlHandle: what curl_free_obj releases. It refers to nothing of PHP's. */
    static final class EasyNative extends CurlState.Native {
        final long id;
        MemorySegment cp;
        final Arena arena;
        ToFree toFree = new ToFree();
        /** CURLOPT_STDERR's FILE* (shared with the handle's copies), or null. */
        Stderr stderr;

        EasyNative(long id, MemorySegment cp, Arena arena) {
            this.id = id;
            this.cp = cp;
            this.arena = arena;
        }

        @Override
        int order() {
            return 0;
        }

        @Override
        void free(CurlState state) {
            state.forgetEasy(id);
            if (cp != null) {
                CurlNative.easyCleanup(cp);
                cp = null;
            }
            // cURL destructors should be invoked only by the last curl handle
            if (--toFree.clones == 0) {
                for (MemorySegment mime : toFree.post) {
                    CurlNative.mimeFree(mime);
                }
                toFree.post.clear();
                for (MimeSource source : toFree.stream) {
                    state.forgetMimeSource(source.id);
                    source.close();
                }
                toFree.stream.clear();
                for (MemorySegment list : toFree.slist.values()) {
                    CurlNative.slistFreeAll(list);
                }
                toFree.slist.clear();
            }
            closeStderr();
            arena.close();
        }

        /** This handle lets CURLOPT_STDERR's FILE* go; the last of the handles sharing it closes it. */
        void closeStderr() {
            Stderr shared = stderr;
            if (shared != null) {
                stderr = null;
                if (--shared.users == 0) {
                    shared.file.close();
                }
            }
        }
    }

    /** php_curl: a CurlHandle's state. */
    public static final class Easy implements AutoCloseable, HeldValues {
        final CurlState state;
        /** The host of the request that made the handle: its callbacks call PHP through it. */
        final PhpHost host;
        final long id;
        /** The CurlHandle object: not counted, as php_curl is its zend_object's. */
        Object object;
        final EasyNative nat;
        /** err.str: CURL_ERROR_SIZE + 1 bytes libcurl writes its message to (CURLOPT_ERRORBUFFER). */
        final MemorySegment errorBuffer;
        int errNo;
        final Write write = new Write();
        final Write writeHeader = new Write();
        final Read read = new Read();
        /** CURLOPT_STDERR's stream (handlers.std_err, counted), or null. */
        PhpResource stdErr;
        Callback progress;
        Callback xferinfo;
        Callback fnmatch;
        Callback debug;
        Callback prereq;
        Callback sshHostkey;
        /** header.str: the request headers CURLINFO_HEADER_OUT saw, or null. */
        byte[] headerOut;
        boolean inCallback;
        /** The CURLOPT_POSTFIELDS array with files (counted, to rebuild the mime structure in a copy), or MISSING. */
        Object postfields = MISSING;
        /** CURLOPT_PRIVATE's value (counted), or MISSING. */
        Object privateData = MISSING;
        /** CURLOPT_SHARE's CurlShareHandle (counted, as ch->share), or null. */
        Object shareObject;
        /** Whether the object was freed: the values it counted are given up. */
        private boolean freed;

        Easy(CurlState state, PhpHost host, MemorySegment cp) {
            this.state = state;
            this.host = host;
            this.id = state.nextId();
            state.stubs(host);
            Arena arena = Arena.ofShared();
            this.errorBuffer = arena.allocate(CurlNative.ERROR_SIZE + 1);
            this.nat = new EasyNative(id, cp, arena);
        }

        /** The libcurl handle; null once freed, or once a denied server push left it to libcurl. */
        MemorySegment cp() {
            return nat.cp;
        }

        MemorySegment userdata() {
            return state.userdata(id);
        }

        MemorySegment stub(int kind) {
            return state.stubs(host).stub(kind);
        }

        /** The host the handle's request runs on (a clone of the handle is made there). */
        public PhpHost host() {
            return host;
        }

        /** The callable of a CurlUpcalls kind from PROGRESS to SSH_HOSTKEY (handlers.progress ... sshhostkey). */
        Callback callback(int kind) {
            return switch (kind) {
                case CurlUpcalls.PROGRESS -> progress;
                case CurlUpcalls.XFERINFO -> xferinfo;
                case CurlUpcalls.FNMATCH -> fnmatch;
                case CurlUpcalls.DEBUG -> debug;
                case CurlUpcalls.PREREQ -> prereq;
                default -> sshHostkey;
            };
        }

        void callback(int kind, Callback callback) {
            switch (kind) {
                case CurlUpcalls.PROGRESS -> progress = callback;
                case CurlUpcalls.XFERINFO -> xferinfo = callback;
                case CurlUpcalls.FNMATCH -> fnmatch = callback;
                case CurlUpcalls.DEBUG -> debug = callback;
                case CurlUpcalls.PREREQ -> prereq = callback;
                default -> sshHostkey = callback;
            }
        }

        /**
         * curl_free_obj: the native handle (after the transfer running, if a callback dropped it), then the values
         * the handle counted, in php-src's order; a destructor's exception goes on once all are given up.
         */
        @Override
        public void close() {
            state.free(nat);
            if (freed) {
                return;
            }
            freed = true;
            Throwable pending = null;
            pending = release(write.fcc, pending);
            write.fcc = null;
            pending = release(writeHeader.fcc, pending);
            writeHeader.fcc = null;
            pending = release(read.fcc, pending);
            read.fcc = null;
            pending = host.released(take(stdErr), pending);
            stdErr = null;
            pending = host.released(writeHeader.stream, pending);
            writeHeader.stream = null;
            pending = host.released(write.stream, pending);
            write.stream = null;
            pending = host.released(read.stream, pending);
            read.stream = null;
            pending = releaseCallbacks(pending);
            pending = host.released(take(postfields), pending);
            postfields = MISSING;
            pending = host.released(take(privateData), pending);
            privateData = MISSING;
            pending = host.released(shareObject, pending);
            shareObject = null;
            PhpHost.propagate(pending);
        }

        /** progress, xferinfo, fnmatch, debug, prereq and sshhostkey's fccs given up, in php-src's order. */
        Throwable releaseCallbacks(Throwable pending) {
            Callback[] callbacks = {progress, xferinfo, fnmatch, debug, prereq, sshHostkey};
            progress = xferinfo = fnmatch = debug = prereq = sshHostkey = null;
            for (Callback callback : callbacks) {
                pending = release(callback, pending);
            }
            return pending;
        }

        /** zend_fcc_dtor: the values a callback counts given up. */
        Throwable release(Callback callback, Throwable pending) {
            if (callback != null) {
                for (Object held : callback.held()) {
                    pending = host.released(held, pending);
                }
            }
            return pending;
        }

        /** zend_fcc_dup: the callback, counted again for another holder. */
        Callback dup(Callback callback) {
            if (callback != null) {
                for (Object held : callback.held()) {
                    host.retained(held);
                }
            }
            return callback;
        }

        /** get_gc: the callables, streams, post fields, private data and share handle the handle counts. */
        @Override
        public void heldValues(Consumer<Object> visit) {
            for (Callback callback : new Callback[] {write.fcc, writeHeader.fcc, read.fcc, progress, xferinfo, fnmatch,
                    debug, prereq, sshHostkey}) {
                if (callback != null) {
                    for (Object held : callback.held()) {
                        visit.accept(held);
                    }
                }
            }
            for (Object value : new Object[] {write.stream, writeHeader.stream, read.stream, stdErr, shareObject}) {
                if (value != null) {
                    visit.accept(value);
                }
            }
            if (postfields != MISSING) {
                visit.accept(postfields);
            }
            if (privateData != MISSING) {
                visit.accept(privateData);
            }
        }
    }

    /** A counted value, or null for MISSING (nothing to give up). */
    private static Object take(Object value) {
        return value == MISSING ? null : value;
    }

    // ------------------------------------------------------------------ parameters

    /** Z_PARAM_OBJECT_OF_CLASS(handle, curl_ce): the handle's state, or php-src's TypeError. */
    public static Easy easy(PhpHost host, Object value, String function, int position, String name) {
        if (host.internal(value) instanceof Easy ch) {
            return ch;
        }
        throw CoreArgs.typeError(host, function, position, name, "CurlHandle", value);
    }

    /** The request's curl state, the handles its objects no longer reach freed first. */
    static CurlState state(PhpHost host) {
        CurlState state = host.state().curl;
        state.drain();
        return state;
    }

    /** #[\Deprecated(since: '8.5', message: "as it has no effect since PHP 8.0")]: raised as the call starts. */
    public static void deprecatedFunction(PhpHost host, String function) {
        host.deprecated("Function " + function + "() is deprecated since 8.5, as it has no effect since PHP 8.0");
    }

    // ------------------------------------------------------------------ handles

    /** init_curl_handle_into_zval: a CurlHandle object around a libcurl handle; the object is owned. */
    static Easy newEasy(PhpHost host, CurlState state, MemorySegment cp) {
        Easy ch = new Easy(state, host, cp);
        ch.object = host.newInternalObject("CurlHandle", ch);
        state.register(ch);
        CurlState.Native nat = ch.nat;
        state.track(nat);
        host.curlTrack(ch, () -> state.queue(nat));
        return ch;
    }

    /** Frees a handle made by this call that it won't return (php-src's zval_ptr_dtor of its result). */
    static void discard(Easy ch) {
        ch.host.release(ch.object);
        ch.state.free(ch.nat);
    }

    /** _php_curl_set_default_options. */
    static void setDefaultOptions(Easy ch) {
        MemorySegment cp = ch.cp();
        CurlNative.setoptLong(cp, CurlNative.OPT_NOPROGRESS, 1);
        CurlNative.setoptLong(cp, CurlNative.OPT_VERBOSE, 0);
        CurlNative.setoptPointer(cp, CurlNative.OPT_ERRORBUFFER, ch.errorBuffer);
        CurlNative.setoptPointer(cp, CurlNative.OPT_WRITEFUNCTION, ch.stub(CurlUpcalls.WRITE));
        CurlNative.setoptPointer(cp, CurlNative.OPT_WRITEDATA, ch.userdata());
        CurlNative.setoptPointer(cp, CurlNative.OPT_READFUNCTION, ch.stub(CurlUpcalls.READ));
        CurlNative.setoptPointer(cp, CurlNative.OPT_READDATA, ch.userdata());
        CurlNative.setoptPointer(cp, CurlNative.OPT_HEADERFUNCTION, ch.stub(CurlUpcalls.HEADER));
        CurlNative.setoptPointer(cp, CurlNative.OPT_HEADERDATA, ch.userdata());
        CurlNative.setoptLong(cp, CurlNative.OPT_DNS_CACHE_TIMEOUT, 120);
        CurlNative.setoptLong(cp, CurlNative.OPT_MAXREDIRS, 20); // prevent infinite redirects
        String cainfo = ch.host.ini("openssl.cafile");
        if (cainfo == null || cainfo.isEmpty()) {
            cainfo = ch.host.ini("curl.cainfo");
        }
        if (cainfo != null && !cainfo.isEmpty()) {
            CurlNative.setoptString(cp, CurlNative.OPT_CAINFO, cainfo.getBytes(StandardCharsets.UTF_8));
        }
        // php-src sets this in ZTS builds: requests run on many threads, and the JVM keeps its signal handlers
        CurlNative.setoptLong(cp, CurlNative.OPT_NOSIGNAL, 1);
    }

    /** curl_init: a CurlHandle (owned), or false. */
    public static Object init(PhpHost host, byte[] url) {
        CurlState state = state(host);
        MemorySegment cp = CurlNative.easyInit();
        if (cp.equals(MemorySegment.NULL)) {
            host.warning("curl_init(): Could not initialize a new cURL handle");
            return Boolean.FALSE;
        }
        Easy ch = newEasy(host, state, cp);
        ch.write.method = STDOUT;
        ch.read.method = DIRECT;
        ch.writeHeader.method = IGNORE;
        setDefaultOptions(ch);
        if (url != null && !CurlOptions.url(ch, url, "curl_init")) {
            discard(ch);
            return Boolean.FALSE;
        }
        return ch.object;
    }

    /** curl_clone_obj ({@code clone $handle}): the copy (owned); an Exception when libcurl can't make one. */
    public static Object cloneHandle(Easy source) {
        PhpHost host = source.host;
        CurlState state = state(host);
        MemorySegment cp = CurlNative.easyDuphandle(source.cp());
        if (cp.equals(MemorySegment.NULL)) {
            throw host.error("Exception", "Failed to clone CurlHandle");
        }
        Easy clone = newEasy(host, state, cp);
        boolean built = false;
        try {
            setupEasyCopyHandlers(clone, source);
            built = source.postfields == MISSING
                    || CurlOptions.buildMimeStructure(clone, source.postfields, "curl_copy_handle");
        } finally {
            if (!built) {
                discard(clone);
            }
        }
        if (!built) {
            throw host.error("Exception", "Failed to clone CurlHandle");
        }
        return clone.object;
    }

    /** curl_copy_handle: the copy (owned), or false with a warning when cloning threw. */
    public static Object copyHandle(Easy source) {
        PhpHost host = source.host;
        try {
            return cloneHandle(source);
        } catch (RuntimeException | Error e) {
            // zend_clear_exception: whatever the clone threw is freed (an engine failure still goes on)
            Throwable raise = host.cleared(e);
            if (raise == e) {
                throw e;
            }
            PhpHost.propagate(raise);
            host.warning("curl_copy_handle(): Cannot duplicate cURL handle");
            return Boolean.FALSE;
        }
    }

    /** _php_setup_easy_copy_handlers: the clone counts the source's handlers, streams and private data again. */
    static void setupEasyCopyHandlers(Easy ch, Easy source) {
        PhpHost host = ch.host;
        ch.write.stream = (PhpResource) host.retained(source.write.stream);
        ch.write.target = source.write.target;
        ch.write.method = source.write.method;
        ch.read.stream = (PhpResource) host.retained(source.read.stream);
        ch.read.source = source.read.source;
        ch.read.method = source.read.method;
        ch.writeHeader.method = source.writeHeader.method;
        ch.writeHeader.stream = (PhpResource) host.retained(source.writeHeader.stream);
        ch.writeHeader.target = source.writeHeader.target;
        ch.stdErr = (PhpResource) host.retained(source.stdErr);
        // curl_easy_duphandle copied CURLOPT_STDERR's FILE*: the copy uses it too
        Stderr stderr = source.nat.stderr;
        if (stderr != null) {
            stderr.users++;
            ch.nat.stderr = stderr;
        }
        ch.read.fcc = ch.dup(source.read.fcc);
        ch.write.fcc = ch.dup(source.write.fcc);
        ch.writeHeader.fcc = ch.dup(source.writeHeader.fcc);
        MemorySegment cp = ch.cp();
        CurlNative.setoptPointer(cp, CurlNative.OPT_ERRORBUFFER, ch.errorBuffer);
        CurlNative.setoptPointer(cp, CurlNative.OPT_WRITEDATA, ch.userdata());
        CurlNative.setoptPointer(cp, CurlNative.OPT_READDATA, ch.userdata());
        CurlNative.setoptPointer(cp, CurlNative.OPT_HEADERDATA, ch.userdata());
        // php_curl_copy_fcc_with_option: the data pointer follows the new handle even with no callable set
        ch.progress = ch.dup(source.progress);
        CurlNative.setoptPointer(cp, CurlNative.OPT_PROGRESSDATA, ch.userdata());
        ch.xferinfo = ch.dup(source.xferinfo);
        CurlNative.setoptPointer(cp, CurlNative.OPT_XFERINFODATA, ch.userdata());
        ch.fnmatch = ch.dup(source.fnmatch);
        CurlNative.setoptPointer(cp, CurlNative.OPT_FNMATCH_DATA, ch.userdata());
        ch.debug = ch.dup(source.debug);
        CurlNative.setoptPointer(cp, CurlNative.OPT_DEBUGDATA, ch.userdata());
        ch.prereq = ch.dup(source.prereq);
        CurlNative.setoptPointer(cp, CurlNative.OPT_PREREQDATA, ch.userdata());
        ch.sshHostkey = ch.dup(source.sshHostkey);
        CurlNative.setoptPointer(cp, CurlNative.OPT_SSH_HOSTKEYDATA, ch.userdata());
        ch.privateData = source.privateData == MISSING ? MISSING : host.retained(source.privateData);
        // keep track of cloned copies to avoid invoking curl destructors for every clone
        ch.nat.toFree = source.nat.toFree;
        source.nat.toFree.clones++;
    }

    /** curl_close: nothing since PHP 8.0, but not from the handle's own callback. */
    public static void close(PhpHost host, Easy ch) {
        if (ch.inCallback) {
            throw host.error("Error", "curl_close(): Attempt to close cURL handle from a callback");
        }
    }

    /** curl_reset. */
    public static void reset(Easy ch) {
        PhpHost host = ch.host;
        state(host);
        if (ch.inCallback) {
            throw host.error("Error", "curl_reset(): Attempt to reset cURL handle from a callback");
        }
        CurlNative.easyReset(ch.cp());
        Throwable pending = resetHandlers(ch);
        setDefaultOptions(ch);
        PhpHost.propagate(pending);
    }

    /** _php_curl_reset_handlers: the streams and the callables but write's, header's and read's given up. */
    private static Throwable resetHandlers(Easy ch) {
        PhpHost host = ch.host;
        Throwable pending = null;
        pending = host.released(ch.write.stream, pending);
        ch.write.stream = null;
        ch.write.target = null;
        ch.write.method = STDOUT;
        pending = host.released(ch.writeHeader.stream, pending);
        ch.writeHeader.stream = null;
        ch.writeHeader.target = null;
        ch.writeHeader.method = IGNORE;
        pending = host.released(ch.read.stream, pending);
        ch.read.stream = null;
        ch.read.source = null;
        ch.read.method = DIRECT;
        pending = host.released(ch.stdErr, pending);
        ch.stdErr = null;
        ch.nat.closeStderr();
        return ch.releaseCallbacks(pending);
    }

    /**
     * _php_curl_verify_handlers: a stream closed since it was set is dropped (with a warning when reporting). php-src
     * returns nothing and its callers never look at EG(exception): it goes through all four with a warning handler's
     * exception pending, and so do they (curl_exec performs, curl_multi_add_handle adds, curl_multi_exec performs
     * and assigns). The throw is returned (pending, chained onto the one given) for the caller to raise at its end.
     */
    static Throwable verifyHandlers(Easy ch, boolean report, Throwable pending) {
        PhpHost host = ch.host;
        String function = ch.state.activeFunction;
        MemorySegment cp = ch.cp();
        if (ch.stdErr != null && ch.stdErr.isClosed()) {
            if (report) {
                pending = warn(host, function + "(): CURLOPT_STDERR resource has gone away, resetting to stderr",
                        pending);
            }
            Object stream = ch.stdErr;
            ch.stdErr = null;
            CurlNative.setoptPointer(cp, CurlNative.OPT_STDERR, MemorySegment.NULL);
            ch.nat.closeStderr();
            pending = host.released(stream, pending);
        }
        if (ch.read.stream != null && ch.read.stream.isClosed()) {
            if (report) {
                pending = warn(host, function + "(): CURLOPT_INFILE resource has gone away, resetting to default",
                        pending);
            }
            Object stream = ch.read.stream;
            ch.read.stream = null;
            ch.read.source = null;
            CurlNative.setoptPointer(cp, CurlNative.OPT_READDATA, ch.userdata());
            pending = host.released(stream, pending);
        }
        if (ch.writeHeader.stream != null && ch.writeHeader.stream.isClosed()) {
            if (report) {
                pending = warn(host, function + "(): CURLOPT_WRITEHEADER resource has gone away, resetting to "
                        + "default", pending);
            }
            Object stream = ch.writeHeader.stream;
            ch.writeHeader.stream = null;
            ch.writeHeader.target = null;
            ch.writeHeader.method = IGNORE;
            CurlNative.setoptPointer(cp, CurlNative.OPT_HEADERDATA, ch.userdata());
            pending = host.released(stream, pending);
        }
        if (ch.write.stream != null && ch.write.stream.isClosed()) {
            if (report) {
                pending = warn(host, function + "(): CURLOPT_FILE resource has gone away, resetting to default",
                        pending);
            }
            Object stream = ch.write.stream;
            ch.write.stream = null;
            ch.write.target = null;
            ch.write.method = STDOUT;
            CurlNative.setoptPointer(cp, CurlNative.OPT_WRITEDATA, ch.userdata());
            pending = host.released(stream, pending);
        }
        return pending;
    }

    /**
     * php_error_docref with a throw maybe pending (a handler the previous warning went through threw it): a throw
     * from the warning becomes the pending one. With one pending, zend_error calls no user error handler
     * (zend_call_function calls none while EG(exception) is set, so the warning isn't shown); without one the
     * warning is shown, past every output handler (which fails as a call with EG(exception) set does).
     */
    private static Throwable warn(PhpHost host, String message, Throwable pending) {
        if (pending == null) {
            try {
                host.warning(message);
                return null;
            } catch (RuntimeException | Error e) {
                return e;
            }
        }
        host.exceptionPending(true);
        try {
            host.warningWhilePending(message);
        } catch (RuntimeException | Error e) {
            return host.chained(e, pending);
        } finally {
            host.exceptionPending(false);
        }
        return pending;
    }

    /**
     * _php_curl_verify_handlers from a callback, inside the transfer: what it throws is kept as EG(exception) for
     * the curl function, and the callback goes on with its result as php-src's does.
     */
    static void verifyFromCallback(Easy ch) {
        Throwable thrown = verifyHandlers(ch, true, null);
        if (thrown != null) {
            ch.state.fail(ch.host, thrown);
        }
    }

    /** _php_curl_cleanup_handle: what the last transfer left. */
    static void cleanupHandle(Easy ch) {
        ch.write.buf = null;
        ch.headerOut = null;
        ch.errorBuffer.fill((byte) 0);
        ch.errNo = 0;
    }

    /** curl_exec: the body (CURLOPT_RETURNTRANSFER), true, or false. */
    public static Object exec(Easy ch) {
        PhpHost host = ch.host;
        CurlState state = state(host);
        String outer = state.activeFunction;
        state.activeFunction = "curl_exec";
        int error;
        try {
            // a warning handler's throw is EG(exception) for the transfer (no callback, no output handler runs) and
            // raised after it
            Throwable verified = verifyHandlers(ch, true, null);
            if (verified != null) {
                state.fail(host, verified);
                host.exceptionPending(true);
            }
            cleanupHandle(ch);
            state.enter();
            try {
                error = CurlNative.easyPerform(ch.cp());
            } finally {
                state.leave();
                if (verified != null) {
                    host.exceptionPending(false);
                }
            }
        } finally {
            state.activeFunction = outer;
        }
        ch.errNo = error;
        state.rethrowPending();
        if (error != CURLE_OK) {
            ch.write.buf = null;
            return Boolean.FALSE;
        }
        if (ch.write.method == RETURN && ch.write.buf != null) {
            return host.string(contents(ch.write.buf));
        }
        return ch.write.method == RETURN ? host.string(new byte[0]) : (Object) Boolean.TRUE;
    }

    /** RETURN_STR_COPY of the transfer's buffer: a copy the buffer never writes. */
    static byte[] contents(ByteSink buf) {
        byte[] bytes = buf.toByteArray();
        return bytes == buf.buffer() ? bytes.clone() : bytes;
    }

    /** curl_errno. */
    public static long errno(Easy ch) {
        return ch.errNo;
    }

    /** curl_error: libcurl's message of the last error, or its code's text; "" without one. */
    public static Object error(PhpHost host, Easy ch) {
        if (ch.errNo == 0) {
            return host.string(new byte[0]);
        }
        ch.errorBuffer.set(ValueLayout.JAVA_BYTE, CurlNative.ERROR_SIZE, (byte) 0);
        byte[] message = CurlNative.cBytes(ch.errorBuffer);
        return host.string(message.length > 0 ? message : CurlNative.easyStrerror(ch.errNo));
    }

    /** What curl_strerror, curl_multi_strerror and curl_share_strerror describe. */
    public static final int EASY = 0;
    public static final int MULTI = 1;
    public static final int SHARE = 2;

    /** curl_strerror and its multi and share kin: libcurl's text of a code, or null. */
    public static Object strerror(PhpHost host, long code, int kind) {
        byte[] message = switch (kind) {
            case EASY -> CurlNative.easyStrerror((int) code);
            case MULTI -> CurlNative.multiStrerror((int) code);
            default -> CurlNative.shareStrerror((int) code);
        };
        return message == null ? host.nil() : host.string(message);
    }

    /** curl_escape (escape) and curl_unescape: the result, or false. */
    public static Object escape(PhpHost host, Easy ch, byte[] string, boolean escape) {
        byte[] result = escape ? CurlNative.escape(ch.cp(), string) : CurlNative.unescape(ch.cp(), string);
        return result == null ? (Object) Boolean.FALSE : host.string(result);
    }

    /** curl_pause: libcurl's code; unpausing may deliver data to the callbacks. */
    public static long pause(Easy ch, long flags) {
        CurlState state = state(ch.host);
        String outer = state.activeFunction;
        state.activeFunction = "curl_pause";
        int result;
        state.enter();
        try {
            result = CurlNative.pause(ch.cp(), (int) flags);
        } finally {
            state.leave();
            state.activeFunction = outer;
        }
        state.rethrowPending();
        return result;
    }

    /** curl_upkeep. */
    public static boolean upkeep(Easy ch) {
        CurlState state = state(ch.host);
        String outer = state.activeFunction;
        state.activeFunction = "curl_upkeep";
        int error;
        state.enter();
        try {
            error = CurlNative.upkeep(ch.cp());
        } finally {
            state.leave();
            state.activeFunction = outer;
        }
        ch.errNo = error;
        state.rethrowPending();
        return error == CURLE_OK;
    }

    // ------------------------------------------------------------------ curl_file.c

    private static Object key(PhpHost host, String name) {
        return host.string(name.getBytes(StandardCharsets.US_ASCII));
    }

    /** curlfile_ctor: a CURLFile's name, and its mime type and posted file name when given (null: as they are). */
    public static void fileProperties(PhpHost host, Object file, byte[] filename, byte[] mime, byte[] postname) {
        host.setPropertyOwned(file, key(host, "name"), host.string(filename.clone()));
        if (mime != null) {
            host.setPropertyOwned(file, key(host, "mime"), host.string(mime.clone()));
        }
        if (postname != null) {
            host.setPropertyOwned(file, key(host, "postname"), host.string(postname.clone()));
        }
    }

    /** CURLStringFile::__construct: its data, posted file name and mime type (null: application/octet-stream). */
    public static void stringFileProperties(PhpHost host, Object file, byte[] data, byte[] postname, byte[] mime) {
        host.setPropertyOwned(file, key(host, "data"), host.string(data.clone()));
        host.setPropertyOwned(file, key(host, "postname"), host.string(postname.clone()));
        host.setPropertyOwned(file, key(host, "mime"), mime != null ? host.string(mime.clone())
                : host.string("application/octet-stream".getBytes(StandardCharsets.US_ASCII)));
    }

    // ------------------------------------------------------------------ callbacks (entered through CurlUpcalls)

    /**
     * php_curl_call_callback: the callable with the handle and the data, in_callback set; its object and closure
     * are held while it runs, whatever it does to its own option. The result is owned; MISSING (an undefined return
     * value) when it threw, the exception kept for the curl function, or when an earlier one did.
     */
    static Object callCallback(Easy ch, Callback fcc, Object... arguments) {
        CurlState state = ch.state;
        if (fcc == null || state.pending != null || state.closing) {
            return MISSING;
        }
        PhpHost host = ch.host;
        for (Object held : fcc.held()) {
            host.retained(held);
        }
        boolean wasInCallback = ch.inCallback;
        ch.inCallback = true;
        Object result = MISSING;
        try {
            result = host.curlCall(fcc.target(), arguments);
        } catch (RuntimeException | Error thrown) {
            state.fail(host, thrown);
        } finally {
            // destructors may also call back into curl, so the callback guard stays set
            for (Object held : fcc.held()) {
                state.release(host, held);
            }
            ch.inCallback = wasInCallback;
        }
        return result;
    }

    /** php_curl_get_long of a callback's result, which is given up. */
    static long longResult(Easy ch, Object result) {
        long value = longValue(ch.host, ch.state, result);
        ch.state.release(ch.host, result);
        return value;
    }

    /**
     * zval_get_long of a callback's result: a warning handler's throw (an object that isn't a number) is kept as
     * EG(exception), and php-src's value (1 for an object) goes on.
     */
    static long longValue(PhpHost host, CurlState state, Object result) {
        if (result instanceof Long n) {
            return n;
        }
        try {
            return host.toLong(result);
        } catch (RuntimeException | Error e) {
            state.fail(host, e);
            return host.isObject(result) ? 1 : 0;
        }
    }

    /** Writes a transfer's bytes to a PHP stream: the count written. */
    private static long writeStream(Write handler, byte[] bytes) {
        if (handler.stream == null || handler.stream.isClosed() || handler.target == null) {
            return 0;
        }
        return Math.max(handler.target.write(bytes), 0);
    }

    /** curl_write. */
    static long write(Easy ch, MemorySegment data, long length) {
        Write handler = ch.write;
        switch (handler.method) {
            case STDOUT -> ch.host.curlOutput(bytes(data, length));
            case FILE -> {
                return writeStream(handler, bytes(data, length));
            }
            case RETURN -> {
                if (length > 0) {
                    if (handler.buf == null) {
                        handler.buf = new ByteSink((int) Math.min(length * 2, 1 << 16));
                    }
                    handler.buf.write(bytes(data, length));
                }
            }
            case USER -> {
                return userWrite(ch, handler, data, length);
            }
            default -> {
            }
        }
        return length;
    }

    /** curl_write_header. */
    static long writeHeader(Easy ch, MemorySegment data, long length) {
        Write handler = ch.writeHeader;
        switch (handler.method) {
            case STDOUT -> {
                // handle special case write when we're returning the entire transfer
                if (ch.write.method == RETURN && length > 0) {
                    if (ch.write.buf == null) {
                        ch.write.buf = new ByteSink();
                    }
                    ch.write.buf.write(bytes(data, length));
                } else {
                    ch.host.curlOutput(bytes(data, length));
                }
            }
            case FILE -> {
                return writeStream(handler, bytes(data, length));
            }
            case USER -> {
                return userWrite(ch, handler, data, length);
            }
            case IGNORE -> {
                return length;
            }
            default -> {
                return -1;
            }
        }
        return length;
    }

    /** PHP_CURL_USER of curl_write and curl_write_header: the callable's count, or the length when it threw. */
    private static long userWrite(Easy ch, Write handler, MemorySegment data, long length) {
        PhpHost host = ch.host;
        Object handle = host.retained(ch.object);
        try {
            Object result = callCallback(ch, handler.fcc, handle, host.string(bytes(data, length)));
            if (result != MISSING) {
                verifyFromCallback(ch);
                length = longResult(ch, result);
            }
        } finally {
            ch.state.release(host, handle);
        }
        return length;
    }

    /** curl_read. */
    static long read(Easy ch, MemorySegment data, long size) {
        Read handler = ch.read;
        long length = 0;
        switch (handler.method) {
            case DIRECT -> {
                if (handler.stream != null && !handler.stream.isClosed() && handler.source != null) {
                    byte[] read = handler.source.read((int) Math.min(size, Integer.MAX_VALUE));
                    if (read != null) {
                        MemorySegment.copy(read, 0, data.reinterpret(size), ValueLayout.JAVA_BYTE, 0, read.length);
                        length = read.length;
                    }
                }
            }
            case USER -> {
                PhpHost host = ch.host;
                Object handle = host.retained(ch.object);
                Object stream = host.retained(handler.stream);
                try {
                    Object result = callCallback(ch, handler.fcc, handle, stream != null ? stream : host.nil(),
                            (long) (int) size);
                    if (result != MISSING) {
                        verifyFromCallback(ch);
                        try {
                            if (host.isString(result)) {
                                byte[] bytes = host.bytes(result);
                                length = Math.min(size, bytes.length);
                                MemorySegment.copy(bytes, 0, data.reinterpret(size), ValueLayout.JAVA_BYTE, 0,
                                        (int) length);
                            } else if (result instanceof Long n) {
                                length = n;
                            }
                        } finally {
                            ch.state.release(host, result);
                        }
                    }
                } finally {
                    ch.state.release(host, handle);
                    ch.state.release(host, stream);
                }
            }
            default -> {
            }
        }
        return length;
    }

    /** The bytes libcurl handed a callback. */
    static byte[] bytes(MemorySegment data, long length) {
        return length <= 0 ? new byte[0] : data.reinterpret(length).toArray(ValueLayout.JAVA_BYTE);
    }

    /** A C string libcurl handed a callback ("" for NULL). */
    static byte[] cString(MemorySegment pointer) {
        byte[] bytes = CurlNative.cBytes(pointer);
        return bytes == null ? new byte[0] : bytes;
    }
}
