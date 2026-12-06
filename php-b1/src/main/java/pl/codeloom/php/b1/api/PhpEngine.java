package pl.codeloom.php.b1.api;

import pl.codeloom.php.b1.B1CodeCache;
import pl.codeloom.php.b1.B1ServerConcurrency;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * PHP on the B1 runtime for a Java host: an engine compiles PHP once for all of its {@link PhpContext}s.
 *
 * <pre>{@code
 * try (PhpEngine engine = PhpEngine.builder().docroot(Path.of("app")).build();
 *      PhpContext php = engine.newContext()) {
 *     PhpResult result = php.eval("<?php echo strtoupper('hello');");
 *     System.out.println(result.stdout());
 * }
 * }</pre>
 *
 * <p>The engine owns the code cache its contexts share: the files and source texts lowered and linked once into
 * hidden classes, the symbol registry, the built-in classes and the static defaults those classes fold. A context is
 * a PHP request's state of its own on top of it: two contexts never share PHP data, and each may run on its own
 * thread. The engine also supervises requests at its boundary ({@link B1ServerConcurrency}): the request timeout of
 * its contexts, {@link #executeWithTimeout} and {@link #runConcurrent}. Nothing of Truffle or GraalVM is involved.
 *
 * <p>{@link #close} closes the contexts still open, stops the supervisor and drops the code cache, so the hidden
 * classes it defined can be unloaded once nothing else holds them. The engine is thread-safe.
 */
public final class PhpEngine implements AutoCloseable {
    private final Path docroot;
    private final int budget;
    private final Duration requestTimeout;
    private final Map<String, String> ini;
    private final B1ServerConcurrency concurrency;
    /** The shared code; null once the engine is closed, so it and its hidden classes can go. */
    private volatile B1CodeCache cache;
    private final Set<PhpContext> open = ConcurrentHashMap.newKeySet();
    private final AtomicLong requestIds = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    private PhpEngine(Builder builder) {
        this.docroot = builder.docroot;
        this.budget = builder.budget;
        this.requestTimeout = builder.requestTimeout;
        this.ini = Map.copyOf(builder.ini);
        this.cache = B1CodeCache.configured(builder.lint, builder.validateTimestamps);
        this.concurrency = new B1ServerConcurrency(builder.maxWorkers);
    }

    /** A builder with the defaults: the working directory, budget 7500, timestamps validated, no lint, no timeout. */
    public static Builder builder() { return new Builder(); }

    /** An engine's settings. */
    public static final class Builder {
        private Path docroot;
        private int budget = 7500;
        private boolean validateTimestamps = true;
        private boolean lint;
        private Duration requestTimeout;
        private int maxWorkers = Runtime.getRuntime().availableProcessors();
        private final Map<String, String> ini = new LinkedHashMap<>();

        private Builder() {
            try { docroot = Path.of("").toRealPath(); }
            catch (IOException ex) { throw new UncheckedIOException(ex); }
        }

        /** The directory a relative {@link PhpContext#runFile} path is resolved against (an existing directory). */
        public Builder docroot(Path docroot) {
            try { this.docroot = docroot.toRealPath(); }
            catch (IOException ex) { throw new IllegalArgumentException("no such directory: " + docroot, ex); }
            if (!this.docroot.toFile().isDirectory()) throw new IllegalArgumentException("not a directory: " + docroot);
            return this;
        }

        /** The bytecode budget of one emitted method (B1-01's limit is 7500); larger functions are outlined. */
        public Builder budget(int budget) {
            if (budget < 1) throw new IllegalArgumentException("budget must be positive: " + budget);
            this.budget = budget;
            return this;
        }

        /** Whether a cached file is checked against its size and modification time before it is reused (opcache's
         * validate_timestamps); false keeps the first version read. */
        public Builder validateTimestamps(boolean validate) {
            this.validateTimestamps = validate;
            return this;
        }

        /** Whether each emitted class is linted (B1Lint) before it is defined: slower, for tests and CI. */
        public Builder lint(boolean lint) {
            this.lint = lint;
            return this;
        }

        /**
         * The longest a context's eval or runFile may run, or null for no limit. At the deadline the code's thread is
         * interrupted, the call returns once the code has ended (B1 runs PHP to its end: only blocking Java code reacts to
         * the interrupt) with {@link PhpResult#timedOut}, and the context is unusable but for close.
         */
        public Builder requestTimeout(Duration timeout) {
            if (timeout != null && (timeout.isNegative() || timeout.isZero()))
                throw new IllegalArgumentException("requestTimeout must be positive: " + timeout);
            this.requestTimeout = timeout;
            return this;
        }

        /** How many tasks of one {@link #runConcurrent} run at once (default: the available processors). */
        public Builder maxWorkers(int maxWorkers) {
            if (maxWorkers < 1) throw new IllegalArgumentException("maxWorkers must be at least 1: " + maxWorkers);
            this.maxWorkers = maxWorkers;
            return this;
        }

        /** A php.ini setting every context starts with (php -d name=value); php-cli's defaults otherwise. */
        public Builder ini(String name, String value) {
            ini.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
            return this;
        }

        public PhpEngine build() { return new PhpEngine(this); }
    }

    /**
     * A new context: an empty php-cli request (no globals but the superglobals, php.ini as the builder set it) sharing
     * this engine's code. Close it when done; the engine closes the ones still open when it closes.
     */
    public PhpContext newContext() {
        B1CodeCache code = cache;
        if (code == null) throw new IllegalStateException("the engine is closed");
        PhpContext context = new PhpContext(this, code);
        open.add(context);
        if (closed.get()) {
            // close() ran meanwhile and may not have seen it
            context.close();
            throw new IllegalStateException("the engine is closed");
        }
        return context;
    }

    /**
     * Runs task on a thread of its own under the timeout (null: none). At the deadline the task is interrupted, and once
     * it has ended this throws {@link TimeoutException}; the task's failure is the {@link ExecutionException}'s cause.
     */
    public <T> T executeWithTimeout(Duration timeout, Callable<T> task)
            throws InterruptedException, ExecutionException, TimeoutException {
        requireOpen();
        return concurrency.call(nextRequestId(), timeout, task);
    }

    /**
     * Runs the tasks concurrently, at most maxWorkers at once, and returns their results in order. Each task usually
     * makes and closes a context of its own. The first failure or the timeout (null: none) interrupts the ones still
     * running, and this throws once every one has ended.
     */
    public List<PhpResult> runConcurrent(List<? extends Callable<PhpResult>> tasks, Duration timeout)
            throws InterruptedException, ExecutionException, TimeoutException {
        requireOpen();
        return concurrency.invokeAll(nextRequestId(), timeout, tasks);
    }

    /** The request-supervision backend of this JVM: {@code "jdk25-executor"} or {@code "jdk28-structured"}. */
    public String concurrencyBackend() { return B1ServerConcurrency.backendName(); }

    /** The id of the engine request whose task the calling thread runs, where the backend binds one, else null. */
    public static String currentRequestId() { return B1ServerConcurrency.currentRequestId(); }

    public Path docroot() { return docroot; }
    public int budget() { return budget; }
    /** The contexts' request timeout, or null. */
    public Duration requestTimeout() { return requestTimeout; }
    public boolean isClosed() { return closed.get(); }

    /** What the shared code cache holds and did so far. */
    public record CacheStats(long linkedUnits, long hits, long misses, long fileReads, long hiddenClasses) {
    }

    public CacheStats cacheStats() {
        B1CodeCache code = cache;
        if (code == null) return new CacheStats(0, 0, 0, 0, 0);
        return new CacheStats(code.size(), code.hits(), code.misses(), code.fileReads(), code.hiddenClasses());
    }

    /**
     * Closes the contexts still open (none may be running code then), stops the supervisor and drops the code cache.
     * Idempotent. A context's failed shutdown is thrown after the rest is done.
     */
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        Throwable failure = null;
        try {
            concurrency.close();
        } catch (Throwable ex) {
            failure = ex;
        }
        try {
            for (PhpContext context : List.copyOf(open)) {
                try { context.close(); }
                catch (Throwable ex) {
                    if (failure == null) failure = ex;
                    else failure.addSuppressed(ex);
                }
            }
        } finally {
            cache = null;
        }
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof Error error) throw error;
    }

    // ------------------------------------------------------------------ for PhpContext

    Map<String, String> ini() { return ini; }
    B1ServerConcurrency concurrency() { return concurrency; }
    String nextRequestId() { return "php-" + requestIds.incrementAndGet(); }
    void closed(PhpContext context) { open.remove(context); }
    /** The shared code cache while the engine is open (tests: unloading). */
    B1CodeCache codeCache() { return cache; }

    private void requireOpen() {
        if (closed.get()) throw new IllegalStateException("the engine is closed");
    }
}
