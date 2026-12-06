package pl.codeloom.php.core;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * ext/curl's state of one request ({@link CoreState#curl}): its live handles by the id libcurl passes back to their
 * callbacks as userdata, the native parts not freed yet, an exception a callback threw (php-src's EG(exception),
 * raised when libcurl returns to the curl function), the curl function running (get_active_function_name() of a
 * callback's warning), and the upcall stubs its handles' callbacks come in through. Nothing of it is static: the
 * request's host makes the stubs for this state ({@link PhpHost#curlStubs}), a callback finds its handle here and
 * calls PHP through the host that made the handle.
 */
public final class CurlState {
    /** What a handle owns natively (the native half of php-src's free_obj), freed once on the request's thread. */
    abstract static class Native {
        /** The order the request's end frees handles in: easy 0, multi 1, share 2. */
        abstract int order();

        abstract void free(CurlState state);
    }

    /**
     * The C function pointers a host gives this state's handles for libcurl's callbacks (by {@link CurlUpcalls}'
     * kinds). Each decodes its userdata's high 32 bits with {@link #base} and enters CurlUpcalls with this state.
     */
    public interface Stubs extends AutoCloseable {
        /** What a userdata's high 32 bits carry for this state (0 when the stubs are bound to it). */
        long base();

        /** The stub of a callback kind (CurlUpcalls.WRITE, ...). */
        MemorySegment stub(int kind);

        /** Frees the stubs: no handle of the request uses them any more. */
        @Override
        void close();
    }

    /** An exception a callback threw, raised when libcurl returns to the curl function. */
    Throwable pending;
    /** The curl function running, as get_active_function_name() names it to warnings from callbacks. */
    String activeFunction = "curl_exec";
    /** Set while the request ends: callbacks no longer call PHP code. */
    boolean closing;
    /** The libcurl calls running (a transfer, an unpause): a handle freed meanwhile frees natively after them. */
    private int transfers;
    private Stubs stubs;
    /** The request's own native memory: the "" CURLOPT_POSTFIELDS points to for an empty array. */
    private Arena arena;
    private MemorySegment empty;
    private long nextId;
    /** The live handles by id: weakly, as only their objects keep them (Truffle PHP's cleaner frees the rest). */
    private final Map<Long, WeakReference<CurlCore.Easy>> easies = new HashMap<>();
    private final Map<Long, WeakReference<CurlMulti.Multi>> multis = new HashMap<>();
    /** CURLFile parts' read state by id (curl_mime_data_cb's argument). */
    private final Map<Long, CurlCore.MimeSource> mimeSources = new HashMap<>();
    /** The native parts not freed yet, in creation order. */
    private final Set<Native> live = new LinkedHashSet<>();
    /** Native parts to free on the request's thread: queued by a cleaner, or freed while libcurl ran. */
    private final ConcurrentLinkedQueue<Native> released = new ConcurrentLinkedQueue<>();
    /** Share handles libcurl refused to clean up while easy handles used them, retried as those go. */
    private final List<CurlShare.ShareNative> deferredShares = new ArrayList<>();

    /** A new id for a handle or a mime part of this request. */
    long nextId() {
        return ++nextId & 0xFFFFFFFFL;
    }

    /** This request's stubs, made at its first handle. */
    Stubs stubs(PhpHost host) {
        Stubs made = stubs;
        if (made == null) {
            made = host.curlStubs(this);
            stubs = made;
        }
        return made;
    }

    /** A C "" that lives as long as the request's handles (libcurl keeps CURLOPT_POSTFIELDS' pointer). */
    MemorySegment empty() {
        MemorySegment made = empty;
        if (made == null) {
            arena = Arena.ofShared();
            made = arena.allocate(1);
            empty = made;
        }
        return made;
    }

    /** The userdata libcurl passes back to a callback of id (its handle, multi handle or mime part). */
    MemorySegment userdata(long id) {
        return MemorySegment.ofAddress(stubs.base() << 32 | id);
    }

    private static long id(MemorySegment userdata) {
        return userdata.address() & 0xFFFFFFFFL;
    }

    void register(CurlCore.Easy ch) {
        easies.put(ch.id, new WeakReference<>(ch));
    }

    void register(CurlMulti.Multi mh) {
        multis.put(mh.id, new WeakReference<>(mh));
    }

    void register(CurlCore.MimeSource source) {
        mimeSources.put(source.id, source);
    }

    void forgetEasy(long id) {
        easies.remove(id);
    }

    void forgetMulti(long id) {
        multis.remove(id);
    }

    void forgetMimeSource(long id) {
        mimeSources.remove(id);
    }

    /** The handle a callback's userdata names; null once the request ends. */
    CurlCore.Easy easy(MemorySegment userdata) {
        WeakReference<CurlCore.Easy> reference = easies.get(id(userdata));
        CurlCore.Easy ch = reference == null ? null : reference.get();
        return ch == null || closing ? null : ch;
    }

    CurlMulti.Multi multi(MemorySegment userdata) {
        WeakReference<CurlMulti.Multi> reference = multis.get(id(userdata));
        CurlMulti.Multi mh = reference == null ? null : reference.get();
        return mh == null || closing ? null : mh;
    }

    CurlCore.MimeSource mimeSource(MemorySegment userdata) {
        return mimeSources.get(id(userdata));
    }

    /** Registers a handle's native part, freed with its object or at the request's end. */
    void track(Native handle) {
        live.add(handle);
    }

    /** Queues a native part to free on the request's thread (a cleaner's thread may call this). */
    void queue(Native handle) {
        released.add(handle);
    }

    /** Frees a native part (php-src's free_obj): after the libcurl call running, if one is. */
    void free(Native handle) {
        if (transfers > 0) {
            released.add(handle);
            return;
        }
        if (live.remove(handle)) {
            handle.free(this);
            if (handle instanceof CurlCore.EasyNative && !deferredShares.isEmpty()) {
                deferredShares.removeIf(CurlShare.ShareNative::tryCleanup);
            }
        }
    }

    void deferShare(CurlShare.ShareNative share) {
        deferredShares.add(share);
    }

    /** Frees what was queued meanwhile; nothing while libcurl runs. */
    void drain() {
        if (transfers > 0) {
            return;
        }
        Native handle;
        while ((handle = released.poll()) != null) {
            free(handle);
        }
    }

    /** A libcurl call that may run callbacks starts. */
    void enter() {
        transfers++;
    }

    /** It ended: the handles its callbacks dropped are freed now. */
    void leave() {
        transfers--;
        drain();
    }

    /**
     * Keeps an exception a callback threw for the curl function to raise. No callback runs while one is kept (as
     * zend_call_function runs none with EG(exception) set); one thrown meanwhile by the code around a callback (a
     * check of its result) takes the kept one as its previous, as zend_throw_exception does.
     */
    void fail(PhpHost host, Throwable thrown) {
        pending = pending == null ? thrown : host.chained(thrown, pending);
    }

    /** Whether a libcurl call that may run callbacks is under way (its handles' native structs are in use). */
    boolean running() {
        return transfers > 0;
    }

    /**
     * The exception a callback raised while libcurl ran, taken: the curl function chains what its own cleanup throws
     * onto it ({@link PhpHost#released}) and raises the result once done.
     */
    Throwable takePending() {
        Throwable thrown = pending;
        pending = null;
        return thrown;
    }

    /**
     * Gives up a value a callback's call held, while libcurl runs: a destructor's exception is chained onto the one
     * kept (zend_objects_destroy_object makes the pending exception the newer one's previous).
     */
    void release(PhpHost host, Object owned) {
        pending = host.released(owned, pending);
    }

    /** Throws the exception a callback raised while libcurl ran (EG(exception) seen as the function returns). */
    void rethrowPending() {
        Throwable thrown = pending;
        if (thrown != null) {
            pending = null;
            PhpHost.propagate(thrown);
        }
    }

    /** Whether a handle's native part is still to free: a snapshot must not outlive it. */
    public boolean holdsHandles() {
        return !live.isEmpty();
    }

    /** The request's end: every handle freed (easy handles first, then multi and share handles), then the stubs. */
    public void close() {
        closing = true;
        freeAll();
        Stubs made = stubs;
        if (made != null) {
            stubs = null;
            made.close();
        }
        Arena own = arena;
        if (own != null) {
            arena = null;
            empty = null;
            own.close();
        }
    }

    /** Starts the next request (B1's restoreFrom): what the one before left is freed; the stubs stay. */
    public void restore() {
        closing = true;
        freeAll();
        closing = false;
        activeFunction = "curl_exec";
    }

    private void freeAll() {
        released.clear();
        transfers = 0;
        for (int order = 0; order < 3; order++) {
            for (Native handle : new ArrayList<>(live)) {
                if (handle.order() == order && live.remove(handle)) {
                    handle.free(this);
                }
            }
        }
        deferredShares.removeIf(CurlShare.ShareNative::tryCleanup);
        deferredShares.clear();
        easies.clear();
        multis.clear();
        mimeSources.clear();
        pending = null;
    }
}
