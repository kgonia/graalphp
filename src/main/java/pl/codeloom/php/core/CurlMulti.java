package pl.codeloom.php.core;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import pl.codeloom.php.core.CurlCore.Easy;

import static pl.codeloom.php.core.CurlConstants.value;

/**
 * ext/curl's multi handles (multi.c): a CurlMultiHandle object carries a {@link Multi} (php_curlm), which counts the
 * CurlHandle objects added to it as php-src's easyh list does, and the server push callable.
 */
public final class CurlMulti {
    private CurlMulti() {
    }

    private static final List<Long> LONG_OPTIONS = List.of(value("CURLMOPT_PIPELINING"),
            value("CURLMOPT_MAXCONNECTS"), value("CURLMOPT_CHUNK_LENGTH_PENALTY_SIZE"),
            value("CURLMOPT_CONTENT_LENGTH_PENALTY_SIZE"), value("CURLMOPT_MAX_HOST_CONNECTIONS"),
            value("CURLMOPT_MAX_PIPELINE_LENGTH"), value("CURLMOPT_MAX_TOTAL_CONNECTIONS"),
            value("CURLMOPT_MAX_CONCURRENT_STREAMS"));
    private static final long MOPT_PIPELINING = value("CURLMOPT_PIPELINING");
    private static final int PUSH_DENY = (int) value("CURL_PUSH_DENY");
    private static final int PUSH_OK = (int) value("CURL_PUSH_OK");

    /** The native part of a CurlMultiHandle. */
    static final class MultiNative extends CurlState.Native {
        final long id;
        MemorySegment multi;

        MultiNative(long id, MemorySegment multi) {
            this.id = id;
            this.multi = multi;
        }

        @Override
        int order() {
            return 1;
        }

        @Override
        void free(CurlState state) {
            state.forgetMulti(id);
            if (multi != null) {
                CurlNative.multiCleanup(multi);
                multi = null;
            }
        }
    }

    /** php_curlm: a CurlMultiHandle's state. */
    public static final class Multi implements AutoCloseable, HeldValues {
        final long id;
        final CurlState state;
        final PhpHost host;
        final MultiNative nat;
        /** The CurlHandle objects added (easyh), counted. */
        final List<Object> easyh = new ArrayList<>();
        CurlCore.Callback serverPush;
        int errNo;
        private boolean freed;

        Multi(CurlState state, PhpHost host, MemorySegment multi) {
            this.state = state;
            this.host = host;
            this.id = state.nextId();
            state.stubs(host);
            this.nat = new MultiNative(id, multi);
        }

        MemorySegment multi() {
            return nat.multi;
        }

        /** curl_multi_free_obj: curl_multi_cleanup, then the handles and the push callable given up. */
        @Override
        public void close() {
            state.free(nat);
            if (freed) {
                return;
            }
            freed = true;
            Throwable pending = null;
            List<Object> handles = new ArrayList<>(easyh);
            easyh.clear();
            for (Object handle : handles) {
                pending = host.released(handle, pending);
            }
            CurlCore.Callback push = serverPush;
            serverPush = null;
            if (push != null) {
                for (Object held : push.held()) {
                    pending = host.released(held, pending);
                }
            }
            PhpHost.propagate(pending);
        }

        /** curl_multi_get_gc: the push callable and the handles. */
        @Override
        public void heldValues(Consumer<Object> visit) {
            if (serverPush != null) {
                for (Object held : serverPush.held()) {
                    visit.accept(held);
                }
            }
            for (Object handle : easyh) {
                visit.accept(handle);
            }
        }
    }

    /** Z_PARAM_OBJECT_OF_CLASS(multi_handle, curl_multi_ce). */
    public static Multi multi(PhpHost host, Object value, String function, int position) {
        if (host.internal(value) instanceof Multi mh) {
            return mh;
        }
        throw CoreArgs.typeError(host, function, position, "multi_handle", "CurlMultiHandle", value);
    }

    /** curl_multi_init: a CurlMultiHandle (owned). */
    public static Object init(PhpHost host) {
        CurlState state = CurlCore.state(host);
        MemorySegment handle = CurlNative.multiInit();
        if (handle.equals(MemorySegment.NULL)) {
            throw host.error("Error", "curl_multi_init(): Could not initialize a new cURL multi handle");
        }
        Multi mh = new Multi(state, host, handle);
        Object object = host.newInternalObject("CurlMultiHandle", mh);
        state.register(mh);
        CurlState.Native nat = mh.nat;
        state.track(nat);
        host.curlTrack(mh, () -> state.queue(nat));
        return object;
    }

    /**
     * curl_multi_add_handle: libcurl's code; the multi handle counts the easy one once added. A warning handler's
     * throw from the verification is pending: the handle is added all the same, and the throw raised after.
     */
    public static long addHandle(Multi mh, Easy ch) {
        CurlState state = CurlCore.state(mh.host);
        String outer = state.activeFunction;
        state.activeFunction = "curl_multi_add_handle";
        Throwable pending;
        try {
            pending = CurlCore.verifyHandlers(ch, true, null);
        } finally {
            state.activeFunction = outer;
        }
        CurlCore.cleanupHandle(ch);
        int error = CurlNative.multiAddHandle(mh.multi(), ch.cp());
        mh.errNo = error;
        if (error == CurlNative.CURLM_OK) {
            mh.easyh.add(mh.host.retained(ch.object));
        }
        PhpHost.propagate(pending);
        return error;
    }

    /** curl_multi_remove_handle: libcurl's code; the multi handle gives the easy one up once removed. */
    public static long removeHandle(Multi mh, Easy ch) {
        CurlState state = CurlCore.state(mh.host);
        int error;
        state.enter();
        try {
            error = CurlNative.multiRemoveHandle(mh.multi(), ch.cp());
        } finally {
            state.leave();
        }
        mh.errNo = error;
        // a callback's exception is pending meanwhile: a destructor's takes it as previous
        Throwable pending = state.takePending();
        if (error == CurlNative.CURLM_OK) {
            pending = forget(mh, ch.object, pending);
        }
        PhpHost.propagate(pending);
        return error;
    }

    /** zend_llist_del_element: the first entry of the object given up. */
    private static Throwable forget(Multi mh, Object object, Throwable pending) {
        for (int i = 0; i < mh.easyh.size(); i++) {
            if (mh.easyh.get(i) == object) {
                mh.easyh.remove(i);
                return mh.host.released(object, pending);
            }
        }
        return pending;
    }

    /** curl_multi_get_handles: the handles added, as a list (owned). */
    public static Object getHandles(Multi mh) {
        PhpHost host = mh.host;
        Object handles = host.newArray(mh.easyh.size());
        for (Object object : mh.easyh) {
            host.append(handles, object);
        }
        return handles;
    }

    /** curl_multi_select: the descriptors with activity, or -1. */
    public static long select(Multi mh, double timeout) {
        PhpHost host = mh.host;
        CurlCore.state(host);
        if (!(timeout >= 0.0 && timeout <= Integer.MAX_VALUE / 1000.0)) {
            throw host.error("ValueError", "curl_multi_select(): Argument #2 ($timeout) must be between 0 and "
                    + String.format(Locale.ROOT, "%f", Integer.MAX_VALUE / 1000.0));
        }
        int[] numfds = new int[1];
        int error = CurlNative.multiWait(mh.multi(), (int) (timeout * 1000.0), numfds);
        if (error != CurlNative.CURLM_OK) {
            mh.errNo = error;
            return -1;
        }
        return numfds[0];
    }

    /**
     * curl_multi_exec: libcurl's code; stillRunning (a by-reference argument) gets the transfers left. The handles
     * are verified as they were when it was called, each held meanwhile (a warning's handler may remove one and drop
     * its last reference). A warning handler's throw is pending, as EG(exception) is in php-src: every handle is
     * still verified, the transfers run (calling no callback) and stillRunning is assigned, then it is raised.
     */
    public static long exec(Multi mh, Object stillRunning) {
        PhpHost host = mh.host;
        CurlState state = CurlCore.state(host);
        String outer = state.activeFunction;
        state.activeFunction = "curl_multi_exec";
        List<Object> walked = new ArrayList<>(mh.easyh);
        for (Object object : walked) {
            host.retained(object);
        }
        int error;
        int[] running;
        Throwable verified = null;
        try {
            try {
                for (Object object : walked) {
                    verified = CurlCore.verifyHandlers((Easy) host.internal(object), true, verified);
                }
            } finally {
                Throwable held = null;
                for (Object object : walked) {
                    held = host.released(object, held);
                }
                if (held != null) {
                    verified = host.chained(held, verified);
                }
            }
            if (verified != null) {
                state.fail(host, verified);
                host.exceptionPending(true);
            }
            try {
                running = new int[] {(int) host.toLong(host.deref(stillRunning))};
                state.enter();
                try {
                    error = CurlNative.multiPerform(mh.multi(), running);
                } finally {
                    state.leave();
                }
            } finally {
                if (verified != null) {
                    host.exceptionPending(false);
                }
            }
        } catch (RuntimeException | Error e) {
            // a throw of the walk or the perform goes on with what was pending (verified or a callback's) as previous
            Throwable earlier = state.takePending();
            PhpHost.propagate(host.chained(e, earlier != null ? earlier : verified));
            throw e;
        } finally {
            state.activeFunction = outer;
        }
        mh.errNo = error;
        // ZEND_TRY_ASSIGN_REF_LONG with a callback's exception pending: the old value's destructor chains onto it
        PhpHost.propagate(host.assigned(stillRunning, (long) running[0], state.takePending()));
        return error;
    }

    /** curl_multi_getcontent: the body a CURLOPT_RETURNTRANSFER handle received, or null. */
    public static Object getcontent(Easy ch) {
        if (ch.write.method == CurlCore.RETURN) {
            return ch.write.buf == null ? ch.host.string(new byte[0]) : ch.host.string(CurlCore.contents(ch.write.buf));
        }
        return ch.host.nil();
    }

    /** curl_multi_info_read: the next message (owned array), or false; queued gets the messages left. */
    public static Object infoRead(Multi mh, Object queued) {
        PhpHost host = mh.host;
        CurlCore.state(host);
        int[] left = new int[1];
        CurlNative.Message message = CurlNative.multiInfoRead(mh.multi(), left);
        if (message == null) {
            return Boolean.FALSE;
        }
        if (queued != null) {
            host.assign(queued, (long) left[0]);
        }
        Object result = host.newHash(3);
        host.putOwned(result, key(host, "msg"), (long) message.msg());
        host.putOwned(result, key(host, "result"), (long) message.result());
        Object object = findEasy(mh, message.easy());
        if (object != null) {
            // we must save result to be able to read error message
            ((Easy) host.internal(object)).errNo = message.result();
            host.put(result, key(host, "handle"), object);
        }
        return result;
    }

    private static Object key(PhpHost host, String name) {
        return host.string(name.getBytes(StandardCharsets.US_ASCII));
    }

    /** _php_curl_multi_find_easy_handle: the added CurlHandle object of a libcurl handle, or null. */
    private static Object findEasy(Multi mh, MemorySegment easy) {
        for (Object object : mh.easyh) {
            MemorySegment cp = ((Easy) mh.host.internal(object)).cp();
            if (cp != null && cp.equals(easy)) {
                return object;
            }
        }
        return null;
    }

    /**
     * curl_multi_close: every handle removed and given up. The handles are walked as they were when it was called,
     * each held meanwhile (a warning handler may remove one or add another); php-src goes on after a handler threw,
     * calling no handler since (zend_call_function runs none with EG(exception) set): a later warning is shown past
     * the output handlers, unless a user error handler would take it.
     */
    public static void close(Multi mh) {
        PhpHost host = mh.host;
        CurlState state = CurlCore.state(host);
        String outer = state.activeFunction;
        state.activeFunction = "curl_multi_close";
        List<Object> walked = new ArrayList<>(mh.easyh);
        for (Object object : walked) {
            host.retained(object);
        }
        Throwable pending = null;
        try {
            state.enter();
            try {
                for (Object object : walked) {
                    Easy ch = (Easy) host.internal(object);
                    pending = CurlCore.verifyHandlers(ch, true, pending);
                    CurlNative.multiRemoveHandle(mh.multi(), ch.cp());
                }
            } finally {
                state.leave();
            }
        } finally {
            state.activeFunction = outer;
        }
        Throwable callback = state.takePending();
        if (callback != null) {
            pending = host.chained(callback, pending);
        }
        List<Object> handles = new ArrayList<>(mh.easyh);
        mh.easyh.clear();
        for (Object handle : handles) {
            pending = host.released(handle, pending);
        }
        for (Object object : walked) {
            pending = host.released(object, pending);
        }
        PhpHost.propagate(pending);
    }

    /** curl_multi_errno. */
    public static long errno(Multi mh) {
        return mh.errNo;
    }

    /** curl_multi_setopt. */
    public static boolean setopt(Multi mh, long option, Object value) {
        PhpHost host = mh.host;
        CurlCore.state(host);
        int error;
        if (LONG_OPTIONS.contains(option)) {
            long lval = host.toLong(value);
            if (option == MOPT_PIPELINING && (lval & 1) != 0) {
                host.warning("curl_multi_setopt(): CURLPIPE_HTTP1 is no longer supported");
            }
            error = CurlNative.multiSetoptLong(mh.multi(), (int) option, lval);
        } else if (option == CurlNative.MOPT_PUSHFUNCTION) {
            // see php_curl_set_callable_handler; null is no callable here
            Object checked = host.curlCallable(value);
            if (!(checked instanceof CurlCore.Callback)) {
                checked = host.error("TypeError", "curl_multi_setopt(): Argument #2 ($option) must be a valid "
                        + "callback for option CURLMOPT_PUSHFUNCTION, " + checked);
            }
            CurlCore.Callback old = mh.serverPush;
            mh.serverPush = checked instanceof CurlCore.Callback callback ? callback : null;
            Throwable pending = null;
            if (old != null) {
                for (Object held : old.held()) {
                    pending = host.released(held, pending);
                }
            }
            if (pending == null && checked instanceof RuntimeException typeError) {
                pending = typeError;
            }
            PhpHost.propagate(pending);
            error = CurlNative.multiSetoptPointer(mh.multi(), CurlNative.MOPT_PUSHFUNCTION,
                    mh.state.stubs(host).stub(CurlUpcalls.PUSH));
            if (error != CurlNative.CURLM_OK) {
                return false;
            }
            error = CurlNative.multiSetoptPointer(mh.multi(), CurlNative.MOPT_PUSHDATA, mh.state.userdata(mh.id));
        } else {
            mh.errNo = CurlNative.CURLM_UNKNOWN_OPTION;
            throw host.error("ValueError", "curl_multi_setopt(): Argument #2 ($option) is not a valid cURL multi "
                    + "option");
        }
        mh.errNo = error;
        return error == CurlNative.CURLM_OK;
    }

    /** _php_server_push_callback: a pushed stream becomes a CurlHandle the callable accepts or denies. */
    static int serverPush(Multi mh, MemorySegment parentCp, MemorySegment easy, long numHeaders,
                          MemorySegment pushHeaders) {
        Object parentObject = findEasy(mh, parentCp);
        if (parentObject == null || mh.serverPush == null) {
            return PUSH_DENY;
        }
        PhpHost host = mh.host;
        CurlState state = mh.state;
        Easy parent = (Easy) host.internal(parentObject);
        Easy ch = CurlCore.newEasy(host, state, easy);
        // from here the pushed handle is ours to free whatever throws: libcurl frees the denied one itself
        Object headers = null;
        Object result = CoreValues.MISSING;
        try {
            CurlCore.setupEasyCopyHandlers(ch, parent);
            headers = host.newArray((int) numHeaders);
            for (long i = 0; i < numHeaders; i++) {
                byte[] header = CurlNative.pushHeader(pushHeaders, i);
                host.appendOwned(headers, header == null ? host.nil() : host.string(header));
            }
            result = callPush(mh, parentObject, ch.object, headers);
        } catch (RuntimeException | Error thrown) {
            state.fail(host, thrown);
        }
        if (headers != null) {
            state.release(host, headers);
        }
        if (result != CoreValues.MISSING) {
            long answer = CurlCore.longValue(host, state, result);
            state.release(host, result);
            if (answer != PUSH_DENY) {
                mh.easyh.add(ch.object);
                return PUSH_OK;
            }
        }
        // libcurl frees a denied handle (php-src leaves its object alone then, also when the callable threw): the
        // object goes without it, no double free
        ch.nat.cp = null;
        state.release(host, ch.object);
        return PUSH_DENY;
    }

    /**
     * zend_call_known_fcc of the push callable: the result (owned), or MISSING when it threw. Its object or closure
     * and the parent handle are held while it runs, whatever it does to CURLMOPT_PUSHFUNCTION or the multi handle
     * (as php-src's call frame holds its arguments).
     */
    private static Object callPush(Multi mh, Object parent, Object pushed, Object headers) {
        CurlState state = mh.state;
        CurlCore.Callback push = mh.serverPush;
        if (push == null || state.pending != null || state.closing) {
            return CoreValues.MISSING;
        }
        PhpHost host = mh.host;
        for (Object held : push.held()) {
            host.retained(held);
        }
        host.retained(parent);
        try {
            return host.curlCall(push.target(), parent, pushed, headers);
        } catch (RuntimeException | Error thrown) {
            state.fail(host, thrown);
            return CoreValues.MISSING;
        } finally {
            state.release(host, parent);
            for (Object held : push.held()) {
                state.release(host, held);
            }
        }
    }
}
