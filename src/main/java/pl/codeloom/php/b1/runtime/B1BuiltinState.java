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

    private void closePdoConnections() {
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

        OutputBuffer(Object callback, B1Callable target, B1Object self, String name, long chunkSize, int flags) {
            this.callback = callback;
            this.target = target;
            this.self = self;
            this.name = name;
            this.chunkSize = chunkSize;
            this.flags = flags;
        }
    }

    /**
     * What a script set here, as a snapshot keeps it (B1Snapshot): error_reporting(), http_response_code() and the
     * core's settings. A request restored from the snapshot starts from them.
     */
    record Baseline(long errorReporting, long responseCode, boolean statusLine, CoreState.Settings core) {
    }

    /** This request's settings; an idle request's (no output buffer open). */
    Baseline baseline() {
        if (!buffers.isEmpty()) throw new IllegalArgumentException("Snapshot of a request with open output buffers");
        if (core.holdsHandles() || !pdoConnections.isEmpty()) throw new IllegalArgumentException("Snapshot of a request with open OS or native handles");
        return new Baseline(errorReporting, responseCode, statusLine, core.settings());
    }

    /** Starts over from a baseline: what a script set before is gone (the compiled patterns stay). Buffers are closed. */
    void restore(Baseline baseline) {
        if (!buffers.isEmpty() || running != null) throw new IllegalStateException("output buffers are open");
        errorReporting = iniErrorReporting = baseline.errorReporting();
        responseCode = baseline.responseCode();
        statusLine = baseline.statusLine();
        clearLastError();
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

    /** The request's compiled patterns (B1 shares none across requests: no static state). */
    private final PcreCore.Patterns patterns = new PcreCore.Patterns();

    /** The request's PCRE2 engine. */
    PcreCore pcre() { return core.pcre(host, patterns, null); }

    /** Frees the core's native memory (PCRE2 match context, JIT stack, the request's patterns); idempotent. */
    @Override public void close() {
        // W3-3b: B1-only native/OS handles close here, before the core's (keep the marker)
        // W3-3b close
        closePdoConnections();
        xml.closeAll();
        try { core.close(); }
        finally { patterns.close(); }
    }

    /** Number of live XmlDocs currently held by wrappers in this request (0 after shutdown/restore). */
    public int liveXmlDocCount() { return xml.liveDocCount(); }
}
