package pl.codeloom.php.builtins;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import pl.codeloom.php.ffi.Upcall;

import static pl.codeloom.php.core.CurlNative.INT;
import static pl.codeloom.php.core.CurlNative.OFF_T;
import static pl.codeloom.php.core.CurlNative.PTR;
import static pl.codeloom.php.core.CurlNative.SIZE_T;

/**
 * Truffle PHP's libcurl callbacks: upcall stubs into {@link CurlFunctions.Upcalls}, which call back into Truffle
 * PHP's handles. The bindings themselves (downcalls, constants) are the shared core's (pl.codeloom.php.core
 * CurlNative, CurlConstants).
 */
final class CurlCallbacks {
    private CurlCallbacks() {
    }

    // ---- the callbacks: upcall stubs, made once, whose userdata is a handle's id (see CurlFunctions) ----

    /** The callbacks as direct upcalls into CurlFunctions.Upcalls: declared with the downcalls (build time). */
    static final class Upcalls {
        private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

        /** size_t (char *, size_t, size_t, void *): curl_write, curl_write_header, curl_read and read_cb. */
        private static final FunctionDescriptor DATA = FunctionDescriptor.of(SIZE_T, PTR, SIZE_T, SIZE_T, PTR);

        static final Upcall WRITE = upcall("write", DATA);
        static final Upcall WRITE_HEADER = upcall("writeHeader", DATA);
        static final Upcall READ = upcall("read", DATA);
        static final Upcall PROGRESS = upcall("progress", FunctionDescriptor.of(INT, PTR,
                ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
        static final Upcall XFERINFO = upcall("xferinfo", FunctionDescriptor.of(INT, PTR, OFF_T, OFF_T, OFF_T,
                OFF_T));
        static final Upcall FNMATCH = upcall("fnmatch", FunctionDescriptor.of(INT, PTR, PTR, PTR));
        static final Upcall DEBUG = upcall("debug", FunctionDescriptor.of(INT, PTR, INT, PTR, SIZE_T, PTR));
        static final Upcall PREREQ = upcall("prereq", FunctionDescriptor.of(INT, PTR, PTR, PTR, INT, INT));
        static final Upcall SSH_HOSTKEY = upcall("sshHostkey", FunctionDescriptor.of(INT, PTR, INT, PTR, SIZE_T));
        static final Upcall MIME_READ = upcall("mimeRead", DATA);
        static final Upcall MIME_SEEK = upcall("mimeSeek", FunctionDescriptor.of(INT, PTR, OFF_T, INT));
        static final Upcall MIME_FREE = upcall("mimeFree", FunctionDescriptor.ofVoid(PTR));
        static final Upcall PUSH = upcall("serverPush", FunctionDescriptor.of(INT, PTR, PTR, SIZE_T, PTR, PTR));

        private Upcalls() {
        }

        private static Upcall upcall(String method, FunctionDescriptor descriptor) {
            return Upcall.of(LOOKUP, CurlFunctions.Upcalls.class, method, descriptor);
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
    }

}
