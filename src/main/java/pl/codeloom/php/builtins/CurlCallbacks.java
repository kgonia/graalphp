package pl.codeloom.php.builtins;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandles;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import pl.codeloom.php.core.CurlState;
import pl.codeloom.php.core.CurlUpcalls;
import pl.codeloom.php.ffi.Upcall;

/**
 * Truffle PHP's libcurl callbacks: direct upcalls (which a native image compiles into stubs of its own) into the
 * shared core's {@link CurlUpcalls}. A direct upcall has no state of its own, so each finds its request's
 * {@link CurlState} by the userdata's high 32 bits, which name the context's state here ({@link #stubs}).
 */
final class CurlCallbacks {
    private CurlCallbacks() {
    }

    /** The contexts' curl states by the base their userdata carries, while they have handles' stubs. */
    private static final Map<Long, CurlState> STATES = new ConcurrentHashMap<>();
    private static final AtomicLong BASES = new AtomicLong();

    /** A context's stubs: the direct ones, with a base that finds its state until it closes them. */
    static CurlState.Stubs stubs(CurlState state) {
        long base = BASES.incrementAndGet() & 0xFFFFFFFFL;
        STATES.put(base, state);
        return new CurlState.Stubs() {
            @Override
            public long base() {
                return base;
            }

            @Override
            public MemorySegment stub(int kind) {
                return Callbacks.stub(kind);
            }

            @Override
            public void close() {
                STATES.remove(base);
            }
        };
    }

    private static CurlState state(MemorySegment userdata) {
        return STATES.get(userdata.address() >>> 32);
    }

    // ---- the direct upcalls' targets: the state found, the core's callback entered ----

    static long write(MemorySegment data, long size, long nmemb, MemorySegment userdata) {
        return CurlUpcalls.write(state(userdata), data, size, nmemb, userdata);
    }

    static long writeHeader(MemorySegment data, long size, long nmemb, MemorySegment userdata) {
        return CurlUpcalls.writeHeader(state(userdata), data, size, nmemb, userdata);
    }

    static long read(MemorySegment data, long size, long nmemb, MemorySegment userdata) {
        return CurlUpcalls.read(state(userdata), data, size, nmemb, userdata);
    }

    static int progress(MemorySegment clientp, double dltotal, double dlnow, double ultotal, double ulnow) {
        return CurlUpcalls.progress(state(clientp), clientp, dltotal, dlnow, ultotal, ulnow);
    }

    static int xferinfo(MemorySegment clientp, long dltotal, long dlnow, long ultotal, long ulnow) {
        return CurlUpcalls.xferinfo(state(clientp), clientp, dltotal, dlnow, ultotal, ulnow);
    }

    static int fnmatch(MemorySegment ctx, MemorySegment pattern, MemorySegment string) {
        return CurlUpcalls.fnmatch(state(ctx), ctx, pattern, string);
    }

    static int debug(MemorySegment handle, int type, MemorySegment data, long size, MemorySegment clientp) {
        return CurlUpcalls.debug(state(clientp), handle, type, data, size, clientp);
    }

    static int prereq(MemorySegment clientp, MemorySegment primaryIp, MemorySegment localIp, int primaryPort,
                      int localPort) {
        return CurlUpcalls.prereq(state(clientp), clientp, primaryIp, localIp, primaryPort, localPort);
    }

    static int sshHostkey(MemorySegment clientp, int keytype, MemorySegment key, long keylen) {
        return CurlUpcalls.sshHostkey(state(clientp), clientp, keytype, key, keylen);
    }

    static long mimeRead(MemorySegment buffer, long size, long nitems, MemorySegment arg) {
        return CurlUpcalls.mimeRead(state(arg), buffer, size, nitems, arg);
    }

    static int mimeSeek(MemorySegment arg, long offset, int origin) {
        return CurlUpcalls.mimeSeek(state(arg), arg, offset, origin);
    }

    static void mimeFree(MemorySegment arg) {
        CurlUpcalls.mimeFree(state(arg), arg);
    }

    static int serverPush(MemorySegment parent, MemorySegment easy, long numHeaders, MemorySegment headers,
                          MemorySegment userp) {
        return CurlUpcalls.serverPush(state(userp), parent, easy, numHeaders, headers, userp);
    }

    /** The callbacks as direct upcalls into this class: declared with the downcalls (build time). */
    static final class Upcalls {
        private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

        static final Upcall WRITE = upcall(CurlUpcalls.WRITE);
        static final Upcall WRITE_HEADER = upcall(CurlUpcalls.HEADER);
        static final Upcall READ = upcall(CurlUpcalls.READ);
        static final Upcall PROGRESS = upcall(CurlUpcalls.PROGRESS);
        static final Upcall XFERINFO = upcall(CurlUpcalls.XFERINFO);
        static final Upcall FNMATCH = upcall(CurlUpcalls.FNMATCH);
        static final Upcall DEBUG = upcall(CurlUpcalls.DEBUG);
        static final Upcall PREREQ = upcall(CurlUpcalls.PREREQ);
        static final Upcall SSH_HOSTKEY = upcall(CurlUpcalls.SSH_HOSTKEY);
        static final Upcall MIME_READ = upcall(CurlUpcalls.MIME_READ);
        static final Upcall MIME_SEEK = upcall(CurlUpcalls.MIME_SEEK);
        static final Upcall MIME_FREE = upcall(CurlUpcalls.MIME_FREE);
        static final Upcall PUSH = upcall(CurlUpcalls.PUSH);

        private Upcalls() {
        }

        private static Upcall upcall(int kind) {
            return Upcall.of(LOOKUP, CurlCallbacks.class, CurlUpcalls.method(kind), CurlUpcalls.descriptor(kind));
        }
    }

    /** The callbacks' stubs, made once: native memory, so run time in a native image (NativeCallsFeature). */
    static final class Callbacks {
        static final MemorySegment WRITE = Upcalls.WRITE.stub();
        static final MemorySegment WRITE_HEADER = Upcalls.WRITE_HEADER.stub();
        static final MemorySegment READ = Upcalls.READ.stub();
        static final MemorySegment PROGRESS = Upcalls.PROGRESS.stub();
        static final MemorySegment XFERINFO = Upcalls.XFERINFO.stub();
        static final MemorySegment FNMATCH = Upcalls.FNMATCH.stub();
        static final MemorySegment DEBUG = Upcalls.DEBUG.stub();
        static final MemorySegment PREREQ = Upcalls.PREREQ.stub();
        static final MemorySegment SSH_HOSTKEY = Upcalls.SSH_HOSTKEY.stub();
        static final MemorySegment MIME_READ = Upcalls.MIME_READ.stub();
        static final MemorySegment MIME_SEEK = Upcalls.MIME_SEEK.stub();
        static final MemorySegment MIME_FREE = Upcalls.MIME_FREE.stub();
        static final MemorySegment PUSH = Upcalls.PUSH.stub();

        private Callbacks() {
        }

        /** The stub of a CurlUpcalls kind. */
        static MemorySegment stub(int kind) {
            return switch (kind) {
                case CurlUpcalls.WRITE -> WRITE;
                case CurlUpcalls.HEADER -> WRITE_HEADER;
                case CurlUpcalls.READ -> READ;
                case CurlUpcalls.PROGRESS -> PROGRESS;
                case CurlUpcalls.XFERINFO -> XFERINFO;
                case CurlUpcalls.FNMATCH -> FNMATCH;
                case CurlUpcalls.DEBUG -> DEBUG;
                case CurlUpcalls.PREREQ -> PREREQ;
                case CurlUpcalls.SSH_HOSTKEY -> SSH_HOSTKEY;
                case CurlUpcalls.MIME_READ -> MIME_READ;
                case CurlUpcalls.MIME_SEEK -> MIME_SEEK;
                case CurlUpcalls.MIME_FREE -> MIME_FREE;
                default -> PUSH;
            };
        }
    }
}
