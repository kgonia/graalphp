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

    /** ob_start()'s buffers, the innermost last. */
    final ArrayList<OutputBuffer> buffers = new ArrayList<>();
    /** The buffer whose handler runs (php-src's OG(running)), or null: no output operation may start meanwhile. */
    OutputBuffer running;
    /** error_reporting(). */
    long errorReporting = ErrorLevels.E_ALL;
    /** http_response_code() as a script set it, or 0 (none set: false under the CLI). */
    long responseCode;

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
    record Baseline(long errorReporting, long responseCode, CoreState.Settings core) {
    }

    /** This request's settings; an idle request's (no output buffer open). */
    Baseline baseline() {
        if (!buffers.isEmpty()) throw new IllegalArgumentException("Snapshot of a request with open output buffers");
        return new Baseline(errorReporting, responseCode, core.settings());
    }

    /** Starts over from a baseline: what a script set before is gone (the compiled patterns stay). Buffers are closed. */
    void restore(Baseline baseline) {
        if (!buffers.isEmpty() || running != null) throw new IllegalStateException("output buffers are open");
        errorReporting = baseline.errorReporting();
        responseCode = baseline.responseCode();
        core.restore(baseline.core());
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
        try { core.close(); }
        finally { patterns.close(); }
    }
}
