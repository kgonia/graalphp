package pl.codeloom.php.b1.api;

import pl.codeloom.php.b1.B1CodeCache;
import pl.codeloom.php.b1.B1Compiler;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * One php-cli request of a {@link PhpEngine}, which runs PHP code piece by piece: each {@link #eval} or
 * {@link #runFile} runs on the state the earlier ones left (globals, functions, classes, objects, connections), as
 * one script continuing would. Each call returns what it wrote ({@link PhpResult}); its output buffers are flushed at
 * its end.
 *
 * <ul>
 * <li>A call that ends the request (exit() with a non-zero status, an uncaught exception or a fatal error: a non-zero
 * {@link PhpResult#exitStatus}) leaves the context ended: further code is refused until {@link #restoreFrom}.</li>
 * <li>{@link #snapshot} freezes the request's data (pure data only); {@link #restoreFrom} ends the request as PHP ends
 * one (shutdown functions, destructors, output buffers, then its data freed) and starts the next from the snapshot:
 * the post-bootstrap freeze of a server, or a clean slate.</li>
 * <li>{@link #close} ends the request the same way and frees the context; {@link #shutdown} does it and returns the
 * output. A context that ended cleanly leaves 0 live destructibles, 0 GC roots and 0 open PDO connections.</li>
 * <li>A call that failed inside the host (a Java exception escaping the runtime) or ran past the engine's request
 * timeout leaves the context unusable: only close is allowed.</li>
 * </ul>
 *
 * <p>Not thread-safe: one thread at a time uses a context (only {@link #shutdown} and {@link #close} are synchronized,
 * as the engine may close a context it is creating). Contexts of one engine run on different threads at once.
 */
public final class PhpContext implements AutoCloseable {
    /** __FILE__ of {@link #eval}'s code without a name: php-cli's name for a script read from standard input. */
    public static final String DEFAULT_EVAL_NAME = "Standard input code";

    private final PhpEngine engine;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 12);
    private final StringBuilder log = new StringBuilder();
    /** The request; null once closed, so the engine's code can go. */
    private volatile B1RequestContext ctx;
    /** exit() with a non-zero status, an uncaught exception or a fatal error ended the request. */
    private boolean ended;
    /** A host failure or the request timeout: the request's state is unknown. */
    private boolean broken;
    /** What the closed request left. */
    private int liveDestructibles, gcRoots, openPdoConnections;

    PhpContext(PhpEngine engine, B1CodeCache cache) {
        this.engine = engine;
        B1RequestContext request = new B1RequestContext(out);
        request.shareCode(cache);
        engine.ini().forEach(request::setIni);
        // log_errors to stderr (php-cli's default, with no error_log): the call's PhpResult.stderr
        request.setErrorLog(line -> log.append(line).append('\n'));
        request.beginCliRequest();
        ctx = request;
    }

    /** Runs PHP source text named {@value #DEFAULT_EVAL_NAME}; see {@link #eval(String, String)}. */
    public PhpResult eval(String phpCode) { return eval(DEFAULT_EVAL_NAME, phpCode); }

    /**
     * Runs PHP source text as a file would run (it starts outside {@code <?php}), named logicalName (its __FILE__ and
     * its diagnostics' file). The engine compiles one text once: the same text runs again from its code cache.
     */
    public PhpResult eval(String logicalName, String phpCode) {
        Objects.requireNonNull(logicalName, "logicalName");
        byte[] source = phpCode.getBytes(StandardCharsets.UTF_8);
        return run(request -> B1Compiler.runSource(request, logicalName, source, engine.budget()));
    }

    /**
     * Runs a PHP file (relative to the engine's docroot), as include would at the top level; __FILE__ is its real
     * path. A missing file is php-cli's "Could not open input file" (status 1), and nothing runs.
     */
    public PhpResult runFile(Path script) {
        Path file = engine.docroot().resolve(script);
        if (!Files.isRegularFile(file)) {
            requireUsable();
            byte[] message = ("Could not open input file: " + script + "\n").getBytes(StandardCharsets.UTF_8);
            return new PhpResult(1, message, "", Duration.ZERO, false);
        }
        return run(request -> B1Compiler.runScript(request, file, engine.budget()));
    }

    /** Freezes this request's data (see {@link PhpContextSnapshot}); objects or PHP references in it are refused
     * ({@link IllegalArgumentException}). */
    public PhpContextSnapshot snapshot() {
        requireUsable();
        return new PhpContextSnapshot(engine, ctx.freezePureData());
    }

    /**
     * Ends the request as PHP ends one (shutdown functions, destructors, output buffers, its data freed) and starts the
     * next from the snapshot's data, as a fresh php-cli request with no definitions. Returns what ending the request
     * wrote (exit status 0). Allowed on an ended context; not on an unusable one.
     */
    public PhpResult restoreFrom(PhpContextSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (snapshot.engine != engine) throw new IllegalArgumentException("a snapshot of another engine");
        requireOpen();
        out.reset();
        log.setLength(0);
        long start = System.nanoTime();
        try {
            ctx.restoreFrom(snapshot.image);
            ctx.beginCliRequest();
        } catch (pl.codeloom.php.b1.runtime.B1Thrown thrown) {
            ctx.reportUncaught(thrown);
            ctx.beginCliRequest();
        } catch (RuntimeException | Error ex) {
            broken = true;
            throw ex;
        }
        ended = false;
        return new PhpResult(0, out.toByteArray(), log.toString(), Duration.ofNanos(System.nanoTime() - start), false);
    }

    /**
     * Ends the request as PHP ends one (shutdown functions, destructors, output buffers, its data and cycles freed) and
     * closes the context. Returns what ending it wrote, with the request's exit status.
     */
    public synchronized PhpResult shutdown() {
        if (ctx == null) throw new IllegalStateException("the context is closed");
        B1RequestContext request = ctx;
        out.reset();
        log.setLength(0);
        long start = System.nanoTime();
        try {
            request.shutdown();
        } catch (pl.codeloom.php.b1.runtime.B1Thrown thrown) {
            request.reportUncaught(thrown);
        } finally {
            liveDestructibles = request.liveDestructibleCount();
            gcRoots = request.gcRootCount();
            openPdoConnections = request.openPdoConnectionCount();
            ctx = null;
            engine.closed(this);
        }
        return new PhpResult(request.exitStatus(), out.toByteArray(), log.toString(),
                Duration.ofNanos(System.nanoTime() - start), false);
    }

    /** {@link #shutdown}, its output dropped; nothing when closed already. A failed shutdown is thrown. */
    @Override public synchronized void close() {
        if (ctx != null) shutdown();
    }

    /** Whether the request ended (a non-zero exit status): code is refused until {@link #restoreFrom}. */
    public boolean isEnded() { return ended; }
    /** Whether a host failure or the request timeout made the context unusable but for close. */
    public boolean isBroken() { return broken; }
    public boolean isClosed() { return ctx == null; }

    /** Objects with a destructor still alive (after close: what the request left; 0 when it ended cleanly). */
    public synchronized int liveDestructibles() { return ctx != null ? ctx.liveDestructibleCount() : liveDestructibles; }
    /** Possible cycle roots not yet collected (after close: 0 when it ended cleanly). */
    public synchronized int gcRoots() { return ctx != null ? ctx.gcRootCount() : gcRoots; }
    /** PDO connections open (after close: 0 when it ended cleanly). */
    public synchronized int openPdoConnections() { return ctx != null ? ctx.openPdoConnectionCount() : openPdoConnections; }

    /** Code of a call, run on the request. */
    private interface Code {
        Object run(B1RequestContext request);
    }

    /**
     * Runs code as php_execute_script runs a script (an uncaught exception or exit() ends it, neither reaching the
     * host), then flushes its output buffers; under the engine's request timeout, on the supervisor's thread.
     */
    private PhpResult run(Code code) {
        requireUsable();
        B1RequestContext request = ctx;
        out.reset();
        log.setLength(0);
        long start = System.nanoTime();
        Supplier<Object> body = () -> {
            Object result = code.run(request);
            B1Object.release(request, result);
            return null;
        };
        Callable<Void> call = () -> {
            request.runRequest(body);
            try { request.finishWorkerRequest(); }
            catch (pl.codeloom.php.b1.runtime.B1Thrown thrown) { request.reportUncaught(thrown); }
            return null;
        };
        boolean timedOut = false;
        Duration timeout = engine.requestTimeout();
        try {
            if (timeout == null) call.call();
            else engine.concurrency().call(engine.nextRequestId(), timeout, call);
        } catch (TimeoutException ex) {
            timedOut = true;
            broken = true;
        } catch (ExecutionException ex) {
            broken = true;
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException failure) throw failure;
            if (cause instanceof Error failure) throw failure;
            throw new IllegalStateException("PHP code failed in the host", cause);
        } catch (InterruptedException ex) {
            broken = true;
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while PHP code ran", ex);
        } catch (RuntimeException | Error ex) {
            broken = true;
            throw ex;
        } catch (Exception ex) {
            broken = true;
            throw new IllegalStateException("PHP code failed in the host", ex);
        } finally {
            // an abandoned request's session file lock goes now, not when the host gets round to close()
            if (broken) request.releaseSession();
        }
        int status = timedOut ? 255 : request.exitStatus();
        if (!timedOut && (status != 0 || request.endedUncaught())) ended = true;
        return new PhpResult(status, out.toByteArray(), log.toString(), Duration.ofNanos(System.nanoTime() - start), timedOut);
    }

    private void requireOpen() {
        if (ctx == null) throw new IllegalStateException("the context is closed");
        if (broken) throw new IllegalStateException("the context is unusable after a host failure or a timeout; close it");
    }

    private void requireUsable() {
        requireOpen();
        if (ended) throw new IllegalStateException("the PHP request ended (exit status or fatal error); restoreFrom a snapshot");
    }
}
