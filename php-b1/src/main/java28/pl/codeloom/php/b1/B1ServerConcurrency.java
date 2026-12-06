package pl.codeloom.php.b1;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * Request supervision at the server boundary, JDK 28 (META-INF/versions/28 of php-b1's Multi-Release JAR). The public
 * API is the JDK 25 class's (src/main/java); see it for the contract.
 *
 * <ul>
 * <li>The backend is JEP 543's {@code StructuredTaskScope} ({@code B1StructuredSupervisor}, {@code "jdk28-structured"})
 * when this JVM can load it: StructuredTaskScope is a preview API in JDK 28, so that is a JDK 28 started with
 * {@code --enable-preview}. Without it (or on a later JDK, which runs this class but not a JDK 28 preview class file)
 * the backend is the JDK 25 one, {@code "jdk25-executor"}.</li>
 * <li>Each task runs with the request's id bound to a {@link ScopedValue} ({@link #currentRequestId}), on either
 * backend. The binding is the server's: PHP code, request contexts and the runtime never read it (B1-04).</li>
 * </ul>
 */
public final class B1ServerConcurrency implements AutoCloseable {
    /** The request id a supervised task runs under: bound here, at the server boundary, and nowhere else. */
    private static final ScopedValue<String> REQUEST_ID = ScopedValue.newInstance();
    /** The structured backend (src/main/java28-preview), named only: this class compiles without preview features and
     * must load on any JDK 28 (in JDK 28-ea+20 even java.time.Duration is a preview class to a preview build). */
    private static final String STRUCTURED = "pl.codeloom.php.b1.B1StructuredSupervisor";
    private static final String STRUCTURED_NAME = "jdk28-structured";
    /** Whether B1StructuredSupervisor loads here (decided once: a failed class load is not retried). */
    private static final boolean STRUCTURED_LOADS = structuredLoads();

    private final B1RequestSupervisor supervisor;

    /** A supervisor whose fan-outs ({@link #invokeAll}) run at most maxWorkers tasks at once. */
    public B1ServerConcurrency(int maxWorkers) {
        supervisor = STRUCTURED_LOADS ? structured(maxWorkers) : new B1RequestSupervisor.Executor(maxWorkers);
    }

    /** {@code "jdk28-structured"} under --enable-preview on JDK 28, else {@code "jdk25-executor"}. */
    public static String backendName() {
        return STRUCTURED_LOADS ? STRUCTURED_NAME : B1RequestSupervisor.Executor.NAME;
    }

    /** The id of the request whose task the calling thread runs (its ScopedValue binding), or null outside one. */
    public static String currentRequestId() {
        return REQUEST_ID.isBound() ? REQUEST_ID.get() : null;
    }

    /** See the JDK 25 class. The task runs with requestId bound ({@link #currentRequestId}). */
    public <T> T call(String requestId, Duration timeout, Callable<? extends T> task)
            throws InterruptedException, ExecutionException, TimeoutException {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(task, "task");
        return supervisor.call(requestId, timeout, bound(requestId, task));
    }

    /** See the JDK 25 class. Each task runs with requestId bound ({@link #currentRequestId}). */
    public <T> List<T> invokeAll(String requestId, Duration timeout, List<? extends Callable<? extends T>> tasks)
            throws InterruptedException, ExecutionException, TimeoutException {
        Objects.requireNonNull(requestId, "requestId");
        List<Callable<T>> bound = new ArrayList<>(tasks.size());
        for (Callable<? extends T> task : tasks) bound.add(bound(requestId, Objects.requireNonNull(task, "task")));
        return supervisor.invokeAll(requestId, timeout, bound);
    }

    /** Stops taking tasks and interrupts the ones still running. */
    @Override public void close() { supervisor.close(); }

    /** task with requestId bound on the thread that runs it (a scope's fork or a pool's thread alike). */
    private static <T> Callable<T> bound(String requestId, Callable<? extends T> task) {
        return () -> ScopedValue.where(REQUEST_ID, requestId).call(task::call);
    }

    /**
     * Loads the structured backend once. Its class file depends on JDK 28's preview features: without
     * --enable-preview (or on another feature release) defining it fails with UnsupportedClassVersionError.
     */
    private static boolean structuredLoads() {
        try {
            Class.forName(STRUCTURED, true, B1ServerConcurrency.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    /**
     * The structured backend, made reflectively: no instruction of this class names it, so verifying this class never
     * loads it (a JVM that can't load it uses the executor).
     */
    private static B1RequestSupervisor structured(int maxWorkers) {
        try {
            return (B1RequestSupervisor) Class.forName(STRUCTURED).getDeclaredConstructor(int.class).newInstance(maxWorkers);
        } catch (java.lang.reflect.InvocationTargetException ex) {
            if (ex.getCause() instanceof RuntimeException failure) throw failure;
            throw new IllegalStateException("creating the structured request supervisor", ex.getCause());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("creating the structured request supervisor", ex);
        }
    }
}
