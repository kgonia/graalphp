package pl.codeloom.php.b1;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Phaser;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The JDK 28 backend: one JEP 543 {@link StructuredTaskScope} per call, opened with
 * {@link Joiner#allSuccessfulOrThrow()}, the deadline as {@code Configuration.withTimeout} and the supervisor's
 * platform-thread factory (never virtual threads, B1-13). The scope's close() waits for every forked task, so the
 * call is structured as the JDK 25 backend's is.
 *
 * <p>StructuredTaskScope is a preview API in JDK 28: this class (alone in src/main/java28-preview) is compiled with
 * {@code --enable-preview}, and only a JDK 28 started with {@code --enable-preview} loads it. The JDK 28
 * {@link B1ServerConcurrency}, compiled without preview features, names it only by a string, probes for it once and
 * otherwise falls back to {@link B1RequestSupervisor.Executor}. Its name must stay {@code "jdk28-structured"}, which
 * B1ServerConcurrency.backendName() reports without loading it.
 */
final class B1StructuredSupervisor extends B1RequestSupervisor {
    static final String NAME = "jdk28-structured";
    /** Set by close(): later calls are refused, and active scope-owning threads are interrupted and awaited. */
    private volatile boolean closed;
    private final Set<Thread> activeOwners = ConcurrentHashMap.newKeySet();
    private final Phaser inFlight = new Phaser(1);

    B1StructuredSupervisor(int maxWorkers) { super(maxWorkers); }

    @Override String name() { return NAME; }

    @Override <T> List<T> run(String requestId, Duration timeout, List<Callable<T>> tasks)
            throws InterruptedException, ExecutionException, TimeoutException {
        Thread owner = Thread.currentThread();
        inFlight.register();
        activeOwners.add(owner);
        try {
            if (closed) throw new IllegalStateException("the request supervisor is closed");
            try (StructuredTaskScope<T, List<T>, ExecutionException> scope = StructuredTaskScope.open(
                    Joiner.<T>allSuccessfulOrThrow(), configuration -> {
                        StructuredTaskScope.Configuration named = configuration.withThreadFactory(threads)
                                .withName("b1-request " + requestId);
                        return timeout == null ? named : named.withTimeout(timeout);
                    })) {
                for (Callable<T> task : tasks) scope.fork(task);
                return scope.join();
            } catch (ExecutionException ex) {
                // the deadline cancels the scope: join() reports it as CancelledByTimeoutException (JDK 28-ea+20)
                if (ex.getCause() instanceof StructuredTaskScope.CancelledByTimeoutException byTimeout) {
                    TimeoutException timedOut = new TimeoutException("request " + requestId + " exceeded " + timeout);
                    timedOut.initCause(byTimeout);
                    throw timedOut;
                }
                throw ex;
            }
        } finally {
            activeOwners.remove(owner);
            inFlight.arriveAndDeregister();
        }
    }

    @Override void close() {
        if (closed) return;
        closed = true;
        for (Thread owner : activeOwners) owner.interrupt();
        int phase = inFlight.arrive();
        try {
            inFlight.awaitAdvanceInterruptibly(phase, 10, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException ignored) {
            for (Thread owner : activeOwners) owner.interrupt();
        }
    }
}
