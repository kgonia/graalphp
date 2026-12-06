package pl.codeloom.php.b1;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * How {@link B1ServerConcurrency} runs a request's tasks: on platform threads of their own (never virtual ones, B1-13),
 * all of them succeeding or the first failure cancelling the rest, under an optional deadline.
 *
 * <p>Every backend is structured: a call returns only after every task it started has ended. Cancelling a task
 * interrupts its thread, which stops a task blocked in interruptible Java code; PHP code on B1 checks no interrupt,
 * so a request running PHP ends when its code does, and only then does the call throw. The caller's context is
 * therefore never touched by an abandoned task after the call.
 *
 * <p>An abstract class, not an interface: B1Lint (B1-03) allows no interface calls on B1's own types.
 */
abstract class B1RequestSupervisor {
    /** Bounds the tasks of one fan-out ({@link #invokeAll}) running at once. */
    private final Semaphore permits;
    /** Platform threads named b1-request-N, daemons, so a supervisor nobody closed keeps no JVM alive. */
    final ThreadFactory threads = Thread.ofPlatform().name("b1-request-", 1).daemon(true).factory();

    B1RequestSupervisor(int maxWorkers) {
        if (maxWorkers < 1) throw new IllegalArgumentException("maxWorkers must be at least 1: " + maxWorkers);
        permits = new Semaphore(maxWorkers, true);
    }

    /** The backend's name, as {@link B1ServerConcurrency#backendName} reports it. */
    abstract String name();

    /** Runs the tasks, each on a thread of its own: every result in order, or the first failure, or the deadline. */
    abstract <T> List<T> run(String requestId, Duration timeout, List<Callable<T>> tasks)
            throws InterruptedException, ExecutionException, TimeoutException;

    /** Stops taking tasks; a task still running is interrupted. */
    abstract void close();

    /** One task under the deadline, on a thread of its own; not bounded by maxWorkers (its caller waits for it). */
    final <T> T call(String requestId, Duration timeout, Callable<? extends T> task)
            throws InterruptedException, ExecutionException, TimeoutException {
        check(requestId, timeout);
        Objects.requireNonNull(task, "task");
        List<Callable<T>> one = new ArrayList<>(1);
        one.add(task::call);
        return run(requestId, timeout, one).getFirst();
    }

    /** The tasks of one fan-out, at most maxWorkers of them running at once. */
    final <T> List<T> invokeAll(String requestId, Duration timeout, List<? extends Callable<? extends T>> tasks)
            throws InterruptedException, ExecutionException, TimeoutException {
        check(requestId, timeout);
        if (tasks.isEmpty()) return List.of();
        List<Callable<T>> bounded = new ArrayList<>(tasks.size());
        for (Callable<? extends T> task : tasks) {
            Objects.requireNonNull(task, "task");
            bounded.add(() -> {
                permits.acquire();
                try { return task.call(); }
                finally { permits.release(); }
            });
        }
        return run(requestId, timeout, bounded);
    }

    private static void check(String requestId, Duration timeout) {
        Objects.requireNonNull(requestId, "requestId");
        if (timeout != null && (timeout.isNegative() || timeout.isZero()))
            throw new IllegalArgumentException("timeout must be positive: " + timeout);
    }

    /**
     * The JDK 25 backend: a cached pool of platform threads, {@link FutureTask}s, and the caller waiting for every
     * started task to end before it returns or throws.
     */
    static final class Executor extends B1RequestSupervisor {
        static final String NAME = "jdk25-executor";
        private final ExecutorService pool;

        Executor(int maxWorkers) {
            super(maxWorkers);
            // a cached pool hands each task to a thread at once (a SynchronousQueue): every submitted task runs
            pool = Executors.newCachedThreadPool(threads);
        }

        @Override String name() { return NAME; }

        /** A task that reports its completion (done(): its result, failure or cancellation) and its end (run()'s). */
        private static final class Task<T> extends FutureTask<T> {
            private final BlockingQueue<Task<T>> completed;
            private final CountDownLatch ended;

            Task(Callable<T> task, BlockingQueue<Task<T>> completed, CountDownLatch ended) {
                super(task);
                this.completed = completed;
                this.ended = ended;
            }

            @Override protected void done() { completed.add(this); }

            /** Counts down once its thread leaves it, cancelled before it started or not. */
            @Override public void run() {
                try { super.run(); }
                finally { ended.countDown(); }
            }
        }

        @Override <T> List<T> run(String requestId, Duration timeout, List<Callable<T>> tasks)
                throws InterruptedException, ExecutionException, TimeoutException {
            int count = tasks.size();
            long deadline = timeout == null ? 0 : System.nanoTime() + timeout.toNanos();
            BlockingQueue<Task<T>> completed = new LinkedBlockingQueue<>();
            CountDownLatch ended = new CountDownLatch(count);
            List<Task<T>> started = new ArrayList<>(count);
            ExecutionException failed = null;
            InterruptedException interrupted = null;
            RejectedExecutionException rejected = null;
            boolean timedOut = false;
            try {
                for (Callable<T> callable : tasks) {
                    Task<T> task = new Task<>(callable, completed, ended);
                    try { pool.execute(task); }
                    catch (RejectedExecutionException ex) {
                        rejected = ex;
                        break;
                    }
                    started.add(task);
                }
                for (int done = 0; rejected == null && done < count; done++) {
                    Task<T> next;
                    if (timeout == null) next = completed.take();
                    else {
                        next = completed.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                        if (next == null) {
                            timedOut = true;
                            break;
                        }
                    }
                    try { next.get(); }
                    catch (ExecutionException ex) {
                        failed = ex;
                        break;
                    }
                }
            } catch (InterruptedException ex) {
                interrupted = ex;
            } finally {
                for (Task<T> task : started) task.cancel(true);
                // the tasks never handed to the pool never run: their ends are counted here
                for (int i = started.size(); i < count; i++) ended.countDown();
                awaitUninterruptibly(ended);
            }
            if (interrupted != null) throw interrupted;
            if (rejected != null) throw new IllegalStateException("the request supervisor is closed", rejected);
            if (failed != null) throw failed;
            if (timedOut) throw new TimeoutException("request " + requestId + " exceeded " + timeout);
            List<T> results = new ArrayList<>(count);
            for (Task<T> task : started) results.add(task.resultNow());
            return results;
        }

        /** Waits for every started task to end, as a structured scope's close() does; an interrupt is kept. */
        private static void awaitUninterruptibly(CountDownLatch ended) {
            boolean interrupted = false;
            while (true) {
                try {
                    ended.await();
                    break;
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }

        @Override void close() {
            pool.shutdownNow();
            try {
                if (!pool.awaitTermination(10, TimeUnit.SECONDS))
                    System.err.println("B1ServerConcurrency: a request thread did not stop within 10 s");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
