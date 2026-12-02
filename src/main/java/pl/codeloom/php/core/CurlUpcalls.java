package pl.codeloom.php.core;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.util.List;
import pl.codeloom.php.core.CurlCore.Easy;
import pl.codeloom.php.ffi.Upcall;

import static pl.codeloom.php.core.CurlConstants.value;
import static pl.codeloom.php.core.CurlNative.INT;
import static pl.codeloom.php.core.CurlNative.OFF_T;
import static pl.codeloom.php.core.CurlNative.PTR;
import static pl.codeloom.php.core.CurlNative.SIZE_T;

/**
 * libcurl's callbacks into ext/curl (interface.c's curl_write ... curl_ssh_hostkeyfunction, the CURLFile parts'
 * read_cb, seek_cb and free_cb, multi.c's _php_server_push_callback). Each takes the request's state first, finds
 * its handle by the userdata, and catches everything: an exception may not unwind through libcurl, so one is kept
 * for the curl function to throw. libcurl calls them synchronously on the thread inside the transfer.
 *
 * <p>A host's stubs ({@link CurlState.Stubs}) enter here: B1's are bound to the request's state ({@link #bound});
 * Truffle PHP's are direct upcalls a native image compiles, which find the state by the userdata's high bits.
 */
public final class CurlUpcalls {
    private CurlUpcalls() {
    }

    /** The callbacks' kinds: indexes of a state's stubs. */
    public static final int WRITE = 0;
    public static final int HEADER = 1;
    public static final int READ = 2;
    public static final int PROGRESS = 3;
    public static final int XFERINFO = 4;
    public static final int FNMATCH = 5;
    public static final int DEBUG = 6;
    public static final int PREREQ = 7;
    public static final int SSH_HOSTKEY = 8;
    public static final int MIME_READ = 9;
    public static final int MIME_SEEK = 10;
    public static final int MIME_FREE = 11;
    public static final int PUSH = 12;
    public static final int KINDS = 13;

    /** The return values libcurl gives these callbacks a meaning, read once (no lookup inside an upcall). */
    private static final int PREREQFUNC_OK = (int) value("CURL_PREREQFUNC_OK");
    private static final int PREREQFUNC_ABORT = (int) value("CURL_PREREQFUNC_ABORT");
    private static final int KHMATCH_OK = (int) value("CURLKHMATCH_OK");
    private static final int KHMATCH_MISMATCH = (int) value("CURLKHMATCH_MISMATCH");
    private static final int PUSH_DENY = (int) value("CURL_PUSH_DENY");

    /** size_t (char *, size_t, size_t, void *): curl_write, curl_write_header, curl_read and read_cb. */
    private static final FunctionDescriptor DATA = FunctionDescriptor.of(SIZE_T, PTR, SIZE_T, SIZE_T, PTR);

    /** The C signature of a kind's callback. */
    public static FunctionDescriptor descriptor(int kind) {
        return switch (kind) {
            case WRITE, HEADER, READ, MIME_READ -> DATA;
            case PROGRESS -> FunctionDescriptor.of(INT, PTR, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                    ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE);
            case XFERINFO -> FunctionDescriptor.of(INT, PTR, OFF_T, OFF_T, OFF_T, OFF_T);
            case FNMATCH -> FunctionDescriptor.of(INT, PTR, PTR, PTR);
            case DEBUG -> FunctionDescriptor.of(INT, PTR, INT, PTR, SIZE_T, PTR);
            case PREREQ -> FunctionDescriptor.of(INT, PTR, PTR, PTR, INT, INT);
            case SSH_HOSTKEY -> FunctionDescriptor.of(INT, PTR, INT, PTR, SIZE_T);
            case MIME_SEEK -> FunctionDescriptor.of(INT, PTR, OFF_T, INT);
            case MIME_FREE -> FunctionDescriptor.ofVoid(PTR);
            case PUSH -> FunctionDescriptor.of(INT, PTR, PTR, SIZE_T, PTR, PTR);
            default -> throw new IllegalArgumentException("curl callback kind " + kind);
        };
    }

    /** The static method of this class a kind's callback enters (its parameters: the state, then the C ones). */
    public static String method(int kind) {
        return List.of("write", "writeHeader", "read", "progress", "xferinfo", "fnmatch", "debug", "prereq",
                "sshHostkey", "mimeRead", "mimeSeek", "mimeFree", "serverPush").get(kind);
    }

    /** The state's own stubs: each bound to it, made at its first use, freed with it. */
    public static CurlState.Stubs bound(CurlState state) {
        return new Bound(state);
    }

    /** Stubs bound to one request's state (B1, never in a native image: a bound upcall there is a slow generic one). */
    private static final class Bound implements CurlState.Stubs {
        /** The bound upcalls' declarations, by kind: immutable, made once. */
        private static final List<Upcall> UPCALLS = upcalls();

        private final CurlState state;
        private final MemorySegment[] stubs = new MemorySegment[KINDS];
        private Arena arena;

        Bound(CurlState state) {
            this.state = state;
        }

        private static List<Upcall> upcalls() {
            Upcall[] upcalls = new Upcall[KINDS];
            for (int kind = 0; kind < KINDS; kind++) {
                upcalls[kind] = Upcall.bound(MethodHandles.lookup(), CurlUpcalls.class, method(kind), CurlState.class,
                        descriptor(kind));
            }
            return List.of(upcalls);
        }

        @Override
        public long base() {
            return 0;
        }

        @Override
        public MemorySegment stub(int kind) {
            MemorySegment stub = stubs[kind];
            if (stub == null) {
                if (arena == null) {
                    arena = Arena.ofShared();
                }
                stub = UPCALLS.get(kind).stub(state, arena);
                stubs[kind] = stub;
            }
            return stub;
        }

        @Override
        public void close() {
            if (arena != null) {
                java.util.Arrays.fill(stubs, null);
                Arena made = arena;
                arena = null;
                made.close();
            }
        }
    }

    // ------------------------------------------------------------------ the callbacks (state may be null: gone)

    /** curl_write. */
    public static long write(CurlState state, MemorySegment data, long size, long nmemb, MemorySegment userdata) {
        Easy ch = state == null ? null : state.easy(userdata);
        if (ch == null) {
            return size * nmemb;
        }
        try {
            return CurlCore.write(ch, data, size * nmemb);
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return 0;
        }
    }

    /** curl_write_header. */
    public static long writeHeader(CurlState state, MemorySegment data, long size, long nmemb,
                                   MemorySegment userdata) {
        Easy ch = state == null ? null : state.easy(userdata);
        if (ch == null) {
            return size * nmemb;
        }
        try {
            return CurlCore.writeHeader(ch, data, size * nmemb);
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return 0;
        }
    }

    /** curl_read. */
    public static long read(CurlState state, MemorySegment data, long size, long nmemb, MemorySegment userdata) {
        Easy ch = state == null ? null : state.easy(userdata);
        if (ch == null) {
            return 0;
        }
        try {
            return CurlCore.read(ch, data, size * nmemb);
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return CurlNative.READFUNC_ABORT;
        }
    }

    /** curl_progress: a non-zero return aborts the transfer. */
    public static int progress(CurlState state, MemorySegment clientp, double dltotal, double dlnow, double ultotal,
                               double ulnow) {
        Easy ch = state == null ? null : state.easy(clientp);
        if (ch == null || ch.progress == null) {
            return 0;
        }
        try {
            return transferInfo(ch, ch.progress, (long) dltotal, (long) dlnow, (long) ultotal, (long) ulnow);
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return 1;
        }
    }

    /** curl_xferinfo: a non-zero return aborts the transfer. */
    public static int xferinfo(CurlState state, MemorySegment clientp, long dltotal, long dlnow, long ultotal,
                               long ulnow) {
        Easy ch = state == null ? null : state.easy(clientp);
        if (ch == null || ch.xferinfo == null) {
            return 0;
        }
        try {
            return transferInfo(ch, ch.xferinfo, dltotal, dlnow, ultotal, ulnow);
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return 1;
        }
    }

    private static int transferInfo(Easy ch, CurlCore.Callback fcc, long dltotal, long dlnow, long ultotal,
                                    long ulnow) {
        PhpHost host = ch.host;
        Object handle = host.retained(ch.object);
        try {
            Object result = CurlCore.callCallback(ch, fcc, handle, dltotal, dlnow, ultotal, ulnow);
            if (result != CoreValues.MISSING) {
                CurlCore.verifyFromCallback(ch);
                if (CurlCore.longResult(ch, result) != 0) {
                    return 1;
                }
            }
            return 0;
        } finally {
            ch.state.release(host, handle);
        }
    }

    /** curl_fnmatch. */
    public static int fnmatch(CurlState state, MemorySegment ctx, MemorySegment pattern, MemorySegment string) {
        Easy ch = state == null ? null : state.easy(ctx);
        if (ch == null || ch.fnmatch == null) {
            return CurlNative.FNMATCHFUNC_FAIL;
        }
        try {
            PhpHost host = ch.host;
            Object handle = host.retained(ch.object);
            try {
                Object result = CurlCore.callCallback(ch, ch.fnmatch, handle, host.string(CurlCore.cString(pattern)),
                        host.string(CurlCore.cString(string)));
                if (result != CoreValues.MISSING) {
                    CurlCore.verifyFromCallback(ch);
                    return (int) CurlCore.longResult(ch, result);
                }
                return CurlNative.FNMATCHFUNC_FAIL;
            } finally {
                ch.state.release(host, handle);
            }
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return CurlNative.FNMATCHFUNC_FAIL;
        }
    }

    /** curl_debug: keeps the request headers for CURLINFO_HEADER_OUT, and calls CURLOPT_DEBUGFUNCTION's callable. */
    public static int debug(CurlState state, MemorySegment handle, int type, MemorySegment data, long size,
                            MemorySegment clientp) {
        Easy ch = state == null ? null : state.easy(clientp);
        if (ch == null) {
            return 0;
        }
        try {
            if (type == CurlCore.INFO_HEADER_OUT) {
                ch.headerOut = CurlCore.bytes(data, size);
            }
            if (ch.debug != null) {
                PhpHost host = ch.host;
                Object object = host.retained(ch.object);
                try {
                    Object result = CurlCore.callCallback(ch, ch.debug, object, (long) type,
                            host.string(CurlCore.bytes(data, size)));
                    if (result != CoreValues.MISSING) {
                        ch.state.release(host, result);
                    }
                } finally {
                    ch.state.release(host, object);
                }
            }
            return 0;
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return 0;
        }
    }

    /** curl_prereqfunction: CURL_PREREQFUNC_OK unless the callable answers otherwise. */
    public static int prereq(CurlState state, MemorySegment clientp, MemorySegment primaryIp, MemorySegment localIp,
                             int primaryPort, int localPort) {
        Easy ch = state == null ? null : state.easy(clientp);
        int ok = PREREQFUNC_OK;
        if (ch == null || ch.prereq == null) {
            return ok;
        }
        try {
            PhpHost host = ch.host;
            Object handle = host.retained(ch.object);
            try {
                // a callable that threw leaves CURL_PREREQFUNC_OK, as php-src's rval stays
                Object result = CurlCore.callCallback(ch, ch.prereq, handle, host.string(CurlCore.cString(primaryIp)),
                        host.string(CurlCore.cString(localIp)), (long) primaryPort, (long) localPort);
                if (result == CoreValues.MISSING) {
                    return ok;
                }
                CurlCore.verifyFromCallback(ch);
                String message = "The CURLOPT_PREREQFUNCTION callback must return either CURL_PREREQFUNC_OK or "
                        + "CURL_PREREQFUNC_ABORT";
                if (result instanceof Long l) {
                    if (l == ok || l == PREREQFUNC_ABORT) {
                        return (int) (long) l;
                    }
                    ch.state.fail(host, host.error("ValueError", message));
                    return ok;
                }
                // zval_ptr_dtor of the result, then zend_type_error (a destructor's exception becomes its previous)
                ch.state.release(host, result);
                ch.state.fail(host, host.error("TypeError", message));
                return ok;
            } finally {
                ch.state.release(host, handle);
            }
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return ok;
        }
    }

    /** curl_ssh_hostkeyfunction: a mismatch (cancelling the connection) unless the callable says otherwise. */
    public static int sshHostkey(CurlState state, MemorySegment clientp, int keytype, MemorySegment key,
                                 long keylen) {
        Easy ch = state == null ? null : state.easy(clientp);
        int mismatch = KHMATCH_MISMATCH;
        if (ch == null || ch.sshHostkey == null) {
            return mismatch;
        }
        try {
            PhpHost host = ch.host;
            Object handle = host.retained(ch.object);
            try {
                Object result = CurlCore.callCallback(ch, ch.sshHostkey, handle, (long) keytype,
                        host.string(CurlCore.bytes(key, keylen)), keylen);
                if (result == CoreValues.MISSING) {
                    return mismatch;
                }
                CurlCore.verifyFromCallback(ch);
                if (result instanceof Long l && (l == KHMATCH_OK || l == mismatch)) {
                    return (int) (long) l;
                }
                // zend_throw_error, then the result's zval_ptr_dtor (a destructor's exception chains onto it)
                ch.state.fail(host, host.error("Error", "The CURLOPT_SSH_HOSTKEYFUNCTION callback must return "
                        + "either CURLKHMATCH_OK or CURLKHMATCH_MISMATCH"));
                ch.state.release(host, result);
                return mismatch;
            } finally {
                ch.state.release(host, handle);
            }
        } catch (Throwable t) {
            ch.state.fail(ch.host, t);
            return mismatch;
        }
    }

    /** read_cb: a CURLFile part's bytes, its file opened again if a previous transfer closed it. */
    public static long mimeRead(CurlState state, MemorySegment buffer, long size, long nitems, MemorySegment arg) {
        CurlCore.MimeSource source = state == null ? null : state.mimeSource(arg);
        if (source == null) {
            return CurlNative.READFUNC_ABORT;
        }
        try {
            if (source.stream == null) {
                source.stream = source.host.curlOpen(source.filename);
                if (source.stream == null) {
                    return CurlNative.READFUNC_ABORT;
                }
            }
            long want = size * nitems;
            byte[] read = source.stream.read((int) Math.min(want, Integer.MAX_VALUE));
            if (read == null) {
                source.close();
                return CurlNative.READFUNC_ABORT;
            }
            MemorySegment.copy(read, 0, buffer.reinterpret(want), ValueLayout.JAVA_BYTE, 0, read.length);
            return read.length;
        } catch (Throwable t) {
            return CurlNative.READFUNC_ABORT;
        }
    }

    /** seek_cb. */
    public static int mimeSeek(CurlState state, MemorySegment arg, long offset, int origin) {
        CurlCore.MimeSource source = state == null ? null : state.mimeSource(arg);
        if (source == null || source.stream == null) {
            return CurlNative.SEEKFUNC_CANTSEEK;
        }
        try {
            return source.stream.seek(offset, origin) == 0 ? CurlNative.SEEKFUNC_OK : CurlNative.SEEKFUNC_CANTSEEK;
        } catch (Throwable t) {
            return CurlNative.SEEKFUNC_CANTSEEK;
        }
    }

    /** free_cb: the part's file closed. */
    public static void mimeFree(CurlState state, MemorySegment arg) {
        CurlCore.MimeSource source = state == null ? null : state.mimeSource(arg);
        if (source != null) {
            try {
                source.close();
            } catch (Throwable t) {
                // closing anyway
            }
        }
    }

    /** _php_server_push_callback. */
    public static int serverPush(CurlState state, MemorySegment parent, MemorySegment easy, long numHeaders,
                                 MemorySegment headers, MemorySegment userp) {
        CurlMulti.Multi mh = state == null ? null : state.multi(userp);
        int deny = PUSH_DENY;
        if (mh == null) {
            return deny;
        }
        try {
            return CurlMulti.serverPush(mh, parent, easy, numHeaders, headers);
        } catch (Throwable t) {
            mh.state.fail(mh.host, t);
            return deny;
        }
    }
}
