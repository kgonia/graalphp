package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.ErrorLevels;
import pl.codeloom.php.core.PcreCore;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;

/**
 * A request's builtin state: the shared core's ({@link CoreState}: json_last_error(), preg_last_error() and the
 * PCRE2 match context, the recursion marks, the timezone, mbstring's settings) and B1's own (the output buffers,
 * error_reporting(), http_response_code()). It belongs to one {@link B1RequestContext} and dies with it:
 * {@link #close} frees what the core holds natively, after the request has flushed its buffers.
 */
public final class B1BuiltinState implements AutoCloseable {
    final CoreState core = new CoreState(value -> value instanceof B1Array array && array.frozen());
    final B1CoreHost host;
    final java.util.Set<pl.codeloom.php.core.PdoConnection> pdoConnections = new java.util.HashSet<>();

    public int openPdoConnectionCount() { return pdoConnections.size(); }

    /** Closes every PDO connection still open (the request's end; a snapshot restore). */
    void closePdoConnections() {
        for (pl.codeloom.php.core.PdoConnection connection : pdoConnections) {
            try { connection.close(); } catch (java.sql.SQLException ignored) { }
        }
        pdoConnections.clear();
    }

    /** ob_start()'s buffers, the innermost last. */
    final ArrayList<OutputBuffer> buffers = new ArrayList<>();
    /** The buffer whose handler runs (php-src's OG(running)), or null: no output operation may start meanwhile. */
    OutputBuffer running;
    /** How many builtins hold a pending throw (PhpHost#exceptionPending): no output handler is called meanwhile. */
    int pendingExceptions;
    /** error_reporting(). */
    long errorReporting = ErrorLevels.E_ALL;
    /** The error_reporting INI value: what error_reporting() last set, without the @ operators' changes (a fiber
     * starts from it, zend_fiber_execute). */
    long iniErrorReporting = ErrorLevels.E_ALL;
    /** http_response_code() as a script set it, or 0 (none set: false under the CLI). */
    long responseCode;
    /** Whether a header('HTTP/...') status line is set (SG(sapi_headers).http_status_line). */
    boolean statusLine;
    /** That status line without its trailing spaces, or null: a web SAPI answers with its code. */
    byte[] statusLineText;
    /**
     * The id of the request's next resource (B1CoreHost#newResource). php-cli's STDIN, STDOUT and STDERR are 1-3; the
     * default stream context a script's first fopen() makes (FG(default_context)) is 4, so that stream is resource(5).
     */
    int nextResourceId = 4;

    // W3-3b: each extension's B1-only request state below its marker (keep the markers; insert directly after one)
    // W3-3b serialize

    // W3-3b date

    // W3-3b files
    /** The request's file system (java.nio.file under the request's own current directory). */
    final B1FileSystem files = new B1FileSystem(core.files);

    // W3-3b mysqli

    // W3-3b curl

    // W3-3b misc

    // W3-3b random
    /**
     * error_get_last(): the request's last diagnostic (PG(last_error_*)), recorded whether or not it was shown, or
     * null; a restored request starts without one.
     */
    String lastErrorLevel, lastErrorMessage, lastErrorFile;
    long lastErrorLine;

    // W3-3b xml
    /** Per-request XML wrapper D17 refcounts and held libxml PHP callbacks/contexts. */
    final B1XmlState xml = new B1XmlState();

    // W4 filter
    B1Array filterGet, filterPost, filterCookie, filterServer, filterEnv;
    boolean cgiInput;

    // W5 user stream wrappers (B1UserWrappers)
    /** A stream_wrapper_register() registration: the class (as declared) and the flags. */
    record UserWrapper(String className, long flags) {}
    /** url_stream_wrappers_hash's user entries, by protocol as registered, in registration order. */
    final java.util.LinkedHashMap<String, UserWrapper> userWrappers = new java.util.LinkedHashMap<>();
    /** stream_set_chunk_size()'s sizes (php_stream's chunk_size; 8192 when absent), by stream; weak, as closed
     * streams go with their resources. */
    final java.util.WeakHashMap<pl.codeloom.php.core.PhpStream, Long> chunkSizes = new java.util.WeakHashMap<>();

    // W5-7 openssl
    /** ext/openssl's error queue and other per-request state. */
    final B1OpenSslState openssl = new B1OpenSslState();
    // W5-7 session: ext/session's request globals
    final B1SessionState session = new B1SessionState();
    /** getallheaders() of a web SAPI request: its headers as name, value pairs (php-fpm's names from $_SERVER). */
    java.util.List<byte[][]> requestHeaders = java.util.List.of();

    // W5 http
    /**
     * The host is a web SAPI (B1HttpMain): header() keeps its lines for the response, as php-fpm's and php -S's
     * do; php-cli's header handler drops each one, so headers_list() is empty there. Set by the host, kept for the
     * context's life.
     */
    boolean httpSapi;
    /** SG(sapi_headers).headers: the response's header lines, in the order header() left them. */
    final ArrayList<byte[]> responseHeaders = new ArrayList<>();
    /** SG(sapi_headers).send_default_content_type: no Content-Type header was set, so the SAPI sends its default. */
    boolean sendDefaultContentType = true;
    /** SG(request_info).request_method: null under the CLI. */
    String requestMethod;
    /** SG(request_info).proto_num: 0 under the CLI; php -S gives HTTP/1.1 as 101 (major * 100 + minor). */
    int protocolNumber;
    /** php://input: the request body (empty under the CLI). */
    byte[] requestBody = new byte[0];

    B1Array filterInput(B1RequestContext ctx, int type) {
        return switch (type) {
            case 0 -> filterPost;
            case 1 -> filterGet;
            case 2 -> filterCookie;
            case 4 -> {
                if (filterEnv == null && !cgiInput) {
                    B1Array env = new B1Array(0);
                    for (java.util.Map.Entry<String, String> entry : System.getenv().entrySet()) {
                        env.put(ctx, B1Bytes.ofUtf8(entry.getKey()), B1Bytes.ofUtf8(entry.getValue()));
                    }
                    filterEnv = env;
                }
                yield filterEnv;
            }
            case 5 -> {
                if (filterServer == null && !cgiInput) {
                    filterServer = ctx.cliServerInput();
                }
                yield filterServer;
            }
            default -> null;
        };
    }

    void clearFilterServer(B1RequestContext ctx) {
        B1Array prev = filterServer;
        filterServer = null;
        if (prev != null) B1Object.release(ctx, prev);
    }

    void clearFilterInput(B1RequestContext ctx) {
        B1Array g = filterGet;
        B1Array p = filterPost;
        B1Array c = filterCookie;
        B1Array s = filterServer;
        B1Array e = filterEnv;
        filterGet = filterPost = filterCookie = filterServer = filterEnv = null;
        cgiInput = false;
        if (g != null) B1Object.release(ctx, g);
        if (p != null) B1Object.release(ctx, p);
        if (c != null) B1Object.release(ctx, c);
        if (s != null) B1Object.release(ctx, s);
        if (e != null) B1Object.release(ctx, e);
    }


    B1BuiltinState(B1RequestContext ctx) {
        host = new B1CoreHost(ctx, core);
    }

    /**
     * One ob_start() level: its bytes, its handler (the callback, owned, and its checked target; or none), the chunk
     * size and the status flags.
     */
    static final class OutputBuffer {
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        final Object callback;
        final B1Callable target;
        /** The object the handler binds, resolved once and pinned while the level lasts (B1Object#pin). */
        final B1Object self;
        final String name;
        final long chunkSize;
        final int flags;
        /** PHP_OUTPUT_HANDLER_STARTED: the callback has been called once. */
        boolean started;
        /**
         * PHP_OUTPUT_HANDLER_DISABLED: the handler failed (returned false or threw); it is not called again, and what
         * is written passes on to the level below.
         */
        boolean disabled;
        /** PHP_OUTPUT_HANDLER_PROCESSED: the handler ran and didn't fail. */
        boolean processed;
        /**
         * handler->buffer.size, for ob_get_status()'s buffer_size: the allocation php-src's buffer would have, from
         * PHP_OUTPUT_HANDLER_INITBUF_SIZE(chunk size), grown as php_output_handler_append grows it, 0 once the
         * handler failed (its buffer went down with the output). The bytes are in {@link #data}.
         */
        long size;

        OutputBuffer(Object callback, B1Callable target, B1Object self, String name, long chunkSize, int flags) {
            this.callback = callback;
            this.target = target;
            this.self = self;
            this.name = name;
            this.chunkSize = chunkSize;
            this.flags = flags;
            this.size = initialSize(chunkSize);
        }

        /** PHP_OUTPUT_HANDLER_INITBUF_SIZE: rounded up to a 4 KB multiple (ZEND_MM_ALIGNED_SIZE_EX), 16 KB for none. */
        static long initialSize(long size) {
            return size > 0 ? (size + 0xFFFL) & ~0xFFFL : 0x4000;
        }

        /** php_output_handler_append's growth before n bytes go in: by the larger of the chunk's initial size and
         * the shortfall's. */
        void grow(long n) {
            long free = size - data.size();
            if (free <= n) size += Math.max(initialSize(chunkSize), initialSize(n - free));
        }
    }

    /**
     * What a script set here, as a snapshot keeps it (B1Snapshot): error_reporting(), http_response_code() and the
     * core's settings. A request restored from the snapshot starts from them.
     */
    record Baseline(long errorReporting, long responseCode, boolean statusLine, byte[] statusLineText, java.util.List<byte[]> headers,
                    boolean sendDefaultContentType, java.util.Map<String, UserWrapper> userWrappers, CoreState.Settings core) {
    }

    /** This request's settings; an idle request's (no output buffer open). */
    Baseline baseline() {
        if (!buffers.isEmpty()) throw new IllegalArgumentException("Snapshot of a request with open output buffers");
        if (core.holdsHandles() || !pdoConnections.isEmpty() || session.mod != null) throw new IllegalArgumentException("Snapshot of a request with open OS or native handles");
        ArrayList<byte[]> headers = new ArrayList<>(responseHeaders.size());
        for (byte[] line : responseHeaders) headers.add(line.clone());
        return new Baseline(errorReporting, responseCode, statusLine, statusLineText == null ? null : statusLineText.clone(),
                java.util.List.copyOf(headers), sendDefaultContentType, new java.util.LinkedHashMap<>(userWrappers),
                core.settings());
    }

    /** Starts over from a baseline: what a script set before is gone (the compiled patterns stay). Buffers are closed. */
    void restore(Baseline baseline) {
        if (!buffers.isEmpty() || running != null) throw new IllegalStateException("output buffers are open");
        errorReporting = iniErrorReporting = baseline.errorReporting();
        responseCode = baseline.responseCode();
        statusLine = baseline.statusLine();
        statusLineText = baseline.statusLineText() == null ? null : baseline.statusLineText().clone();
        responseHeaders.clear();
        for (byte[] line : baseline.headers()) responseHeaders.add(line.clone());
        sendDefaultContentType = baseline.sendDefaultContentType();
        userWrappers.clear();
        userWrappers.putAll(baseline.userWrappers());
        chunkSizes.clear();
        requestMethod = null;
        protocolNumber = 0;
        requestBody = new byte[0];
        clearLastError();
        openssl.reset();
        session.reset();
        requestHeaders = java.util.List.of();
        core.restore(baseline.core());
        closePdoConnections();
        xml.closeAll();
        nextResourceId = 4; // as a new php-cli request's: the previous request's resources are gone
    }

    /** error_clear_last(): no last error, and nothing of the previous one kept (its strings included). */
    void clearLastError() {
        lastErrorLevel = lastErrorMessage = lastErrorFile = null;
        lastErrorLine = 0;
    }

    /** The request's shared-core host. */
    public B1CoreHost host() { return host; }

    /** The shared core's state of this request. */
    public CoreState core() { return core; }

    /** The request's compiled patterns (fallback when no host-owned shared cache is installed). */
    private final PcreCore.Patterns patterns = new PcreCore.Patterns();
    /** Optional host-owned shared patterns (e.g., B1HttpMain), closed by the host after all workers retire. */
    private PcreCore.Patterns sharedPatterns;

    void sharePcrePatterns(PcreCore.Patterns shared) {
        this.sharedPatterns = shared;
    }

    /** The request's PCRE2 engine. */
    PcreCore pcre() { return core.pcre(host, sharedPatterns != null ? sharedPatterns : patterns, null); }

    /** Frees the core's native memory (PCRE2 match context, JIT stack, the request's patterns); idempotent. */
    @Override public void close() {
        // W3-3b: B1-only native/OS handles close here, before the core's (keep the marker)
        // W3-3b close
        closePdoConnections();
        xml.closeAll();
        // W5-7: an open session's file and its lock (ps_files_close), whatever ended the request
        session.reset();
        try { core.close(); }
        finally { patterns.close(); }
    }

    /** Number of live XmlDocs currently held by wrappers in this request (0 after shutdown/restore). */
    public int liveXmlDocCount() { return xml.liveDocCount(); }
}
