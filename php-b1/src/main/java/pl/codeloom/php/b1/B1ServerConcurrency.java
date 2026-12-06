package pl.codeloom.php.b1;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * Request supervision at the server boundary ({@link B1HttpMain}, {@code pl.codeloom.php.b1.api.PhpEngine}): a request,
 * or one request's fan-out of tasks, runs on platform threads of its own under an optional deadline, and the first
 * failure or the deadline cancels what still runs. Nothing here reaches a request context: PHP code and the runtime
 * ({@code b1/runtime}, {@code @HotPath}) never see it, and PHP fibers keep their own platform threads (B1-13).
 *
 * <p>Every call is structured: it returns or throws only after every task it started has ended. Cancelling a task
 * interrupts its thread. That stops a task blocked in interruptible Java code; PHP code on B1 checks no interrupt, so
 * a request running PHP ends when its code does, and only then does the call throw {@link TimeoutException}.
 *
 * <p>This is the JDK 25 class: a cached pool of platform threads with {@link java.util.concurrent.FutureTask}s
 * ({@code "jdk25-executor"}). php-b1's jar is a Multi-Release JAR: built on JDK 28 it also holds
 * {@code META-INF/versions/28/pl/codeloom/php/b1/B1ServerConcurrency.class} (src/main/java28), with this public API,
 * which binds the request id as a {@code ScopedValue} and uses JEP 543's {@code StructuredTaskScope}
 * ({@code "jdk28-structured"}, src/main/java28-preview) when the JDK 28 runs with {@code --enable-preview}.
 */
public final class B1ServerConcurrency implements AutoCloseable {
    private final B1RequestSupervisor supervisor;

    /** A supervisor whose fan-outs ({@link #invokeAll}) run at most maxWorkers tasks at once. */
    public B1ServerConcurrency(int maxWorkers) {
        supervisor = new B1RequestSupervisor.Executor(maxWorkers);
    }

    /** The backend this JVM runs: {@code "jdk25-executor"} here. */
    public static String backendName() { return B1RequestSupervisor.Executor.NAME; }

    /**
     * The id of the request whose task the calling thread runs, or null outside one. Always null on this backend: the
     * JDK 28 one binds it as a ScopedValue, and a JDK 25 build keeps no ThreadLocal (B1-04).
     */
    public static String currentRequestId() { return null; }

    /**
     * Runs task on a thread of its own and returns its result. At the deadline (none when timeout is null) the task is
     * interrupted, and once it has ended this throws {@link TimeoutException}; a task's failure is the
     * {@link ExecutionException}'s cause. Not bounded by maxWorkers: its caller waits for it.
     */
    public <T> T call(String requestId, Duration timeout, Callable<? extends T> task)
            throws InterruptedException, ExecutionException, TimeoutException {
        return supervisor.call(requestId, timeout, task);
    }

    /**
     * Runs the tasks, at most maxWorkers at once, and returns their results in order. The first failure (an
     * {@link ExecutionException} with its cause) or the deadline ({@link TimeoutException}) interrupts the tasks still
     * running, and the call throws once every one has ended.
     */
    public <T> List<T> invokeAll(String requestId, Duration timeout, List<? extends Callable<? extends T>> tasks)
            throws InterruptedException, ExecutionException, TimeoutException {
        return supervisor.invokeAll(requestId, timeout, tasks);
    }

    /** Stops taking tasks and interrupts the ones still running. */
    @Override public void close() { supervisor.close(); }
}
