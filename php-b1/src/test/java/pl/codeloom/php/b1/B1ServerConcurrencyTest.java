package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * B1ServerConcurrency on the JDK the tests run on: the JDK 25 class, or (php-b1's Multi-Release JAR on JDK 28, run with
 * --enable-preview by the jdk28 profile) the JEP 543 StructuredTaskScope one. Both are structured: a call returns once
 * every task it started has ended. And B1HttpMain's --request-timeout-ms on top of it.
 */
class B1ServerConcurrencyTest {
    /** Whether the JVM runs the JDK 28 class (META-INF/versions/28 of the jar), which binds request ids. */
    private static boolean versioned() {
        return String.valueOf(B1ServerConcurrency.class.getResource("B1ServerConcurrency.class")).contains("/META-INF/versions/28/");
    }

    private static boolean previewEnabled() {
        return ManagementFactory.getRuntimeMXBean().getInputArguments().contains("--enable-preview");
    }

    /** The jdk28 profile names the backend it expects (b1.expectedBackend); otherwise what this JVM should load. */
    @Test void backendNameMatchesTheRuntimeJdk() {
        String expected = System.getProperty("b1.expectedBackend");
        if (expected == null) {
            expected = versioned() && previewEnabled() && Runtime.version().feature() == 28 ? "jdk28-structured" : "jdk25-executor";
        }
        if (Runtime.version().feature() < 28) assertEquals("jdk25-executor", expected, "a JDK 25 runtime never loads the JDK 28 class");
        assertEquals(expected, B1ServerConcurrency.backendName());
    }

    /**
     * The JDK 28 B1ServerConcurrency must load on a JDK 28 without --enable-preview (it then falls back to the
     * executor): its class file has minor version 0. Only B1StructuredSupervisor depends on preview features (65535).
     */
    @Test void theJdk28FacadeDoesNotDependOnPreviewFeatures() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(versioned(), "runs on the Multi-Release JAR on JDK 28");
        assertEquals(0, minorVersion(B1ServerConcurrency.class, "B1ServerConcurrency.class"));
        assertEquals(0xFFFF, minorVersion(B1ServerConcurrency.class, "B1StructuredSupervisor.class"));
    }

    private static int minorVersion(Class<?> anchor, String resource) throws IOException {
        try (var in = anchor.getResourceAsStream(resource)) {
            assertNotNull(in, resource);
            byte[] header = in.readNBytes(6);
            return (header[4] & 0xFF) << 8 | header[5] & 0xFF;
        }
    }

    @Test void runsTasksAndReturnsResultsInOrder() throws Exception {
        try (B1ServerConcurrency supervisor = new B1ServerConcurrency(4)) {
            assertEquals("one", supervisor.call("r-1", null, () -> "one"));
            assertEquals("timed", supervisor.call("r-2", Duration.ofSeconds(30), () -> "timed"));
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                int value = i;
                tasks.add(() -> {
                    Thread.sleep(8 - value);
                    assertFalse(Thread.currentThread().isVirtual(), "B1-13: platform threads only");
                    return value * value;
                });
            }
            assertEquals(List.of(0, 1, 4, 9, 16, 25, 36, 49), supervisor.invokeAll("r-3", Duration.ofSeconds(30), tasks));
            assertEquals(List.of(), supervisor.invokeAll("r-4", null, List.<Callable<Integer>>of()));
        }
    }

    @Test void timeoutInterruptsTheTaskPromptly() throws Exception {
        try (B1ServerConcurrency supervisor = new B1ServerConcurrency(2)) {
            AtomicBoolean interrupted = new AtomicBoolean();
            long start = System.nanoTime();
            assertThrows(TimeoutException.class, () -> supervisor.call("slow", Duration.ofMillis(150), () -> {
                try { Thread.sleep(60_000); }
                catch (InterruptedException ex) { interrupted.set(true); throw ex; }
                return "never";
            }));
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(interrupted.get(), "the task was interrupted before the call returned");
            assertTrue(millis >= 100 && millis < 10_000, "returned after " + millis + " ms");
        }
    }

    /** A task that ignores interrupts (as PHP code on B1 does): the call throws only once it has ended. */
    @Test void timeoutWaitsForATaskThatIgnoresInterrupts() throws Exception {
        try (B1ServerConcurrency supervisor = new B1ServerConcurrency(2)) {
            AtomicBoolean ended = new AtomicBoolean();
            long start = System.nanoTime();
            assertThrows(TimeoutException.class, () -> supervisor.call("busy", Duration.ofMillis(100), () -> {
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(700);
                while (System.nanoTime() < until) Thread.onSpinWait();
                ended.set(true);
                return "late";
            }));
            assertTrue(ended.get(), "structured: no task outlives its call");
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 650);
        }
    }

    @Test void theFirstFailureCancelsTheOtherTasks() throws Exception {
        try (B1ServerConcurrency supervisor = new B1ServerConcurrency(4)) {
            CountDownLatch sleeping = new CountDownLatch(2);
            AtomicInteger interrupted = new AtomicInteger();
            Callable<String> sleeper = () -> {
                sleeping.countDown();
                try { Thread.sleep(60_000); }
                catch (InterruptedException ex) { interrupted.incrementAndGet(); throw ex; }
                return "never";
            };
            Callable<String> failing = () -> {
                assertTrue(sleeping.await(10, TimeUnit.SECONDS));
                throw new IllegalStateException("boom");
            };
            long start = System.nanoTime();
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> supervisor.invokeAll("fan-out", Duration.ofSeconds(60), List.of(sleeper, failing, sleeper)));
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertEquals("boom", failure.getCause().getMessage());
            assertEquals(2, interrupted.get(), "both siblings were interrupted before the call returned");
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 10_000);
        }
    }

    @Test void maxWorkersBoundsOneFanOut() throws Exception {
        try (B1ServerConcurrency supervisor = new B1ServerConcurrency(2)) {
            AtomicInteger running = new AtomicInteger(), peak = new AtomicInteger();
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                tasks.add(() -> {
                    int now = running.incrementAndGet();
                    peak.accumulateAndGet(now, Math::max);
                    Thread.sleep(40);
                    running.decrementAndGet();
                    return now;
                });
            }
            assertEquals(6, supervisor.invokeAll("bounded", null, tasks).size());
            assertTrue(peak.get() <= 2, "peak " + peak.get());
        }
    }

    /** The JDK 28 class binds the request id (a ScopedValue) on each task's thread; the JDK 25 one binds none. */
    @Test void currentRequestIdIsScopedToTheRequestsTasks() throws Exception {
        String expected = versioned() ? "request-7" : null;
        assertNull(B1ServerConcurrency.currentRequestId(), "no request outside a task");
        try (B1ServerConcurrency supervisor = new B1ServerConcurrency(2)) {
            assertEquals(java.util.Optional.ofNullable(expected),
                    supervisor.call("request-7", null, () -> java.util.Optional.ofNullable(B1ServerConcurrency.currentRequestId())));
            List<Callable<String>> tasks = List.of(() -> String.valueOf(B1ServerConcurrency.currentRequestId()),
                    () -> String.valueOf(B1ServerConcurrency.currentRequestId()));
            String each = String.valueOf(expected == null ? null : "fan-9");
            assertEquals(List.of(each, each), supervisor.invokeAll("fan-9", Duration.ofSeconds(30), tasks));
        }
        assertNull(B1ServerConcurrency.currentRequestId(), "the binding ends with the task");
    }

    @Test void rejectsBadArgumentsAndCallsAfterClose() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new B1ServerConcurrency(0));
        B1ServerConcurrency supervisor = new B1ServerConcurrency(1);
        assertThrows(NullPointerException.class, () -> supervisor.call(null, null, () -> 1));
        assertThrows(IllegalArgumentException.class, () -> supervisor.call("r", Duration.ZERO, () -> 1));
        assertThrows(IllegalArgumentException.class, () -> supervisor.call("r", Duration.ofMillis(-1), () -> 1));
        supervisor.close();
        assertThrows(IllegalStateException.class, () -> supervisor.call("r", null, () -> 1));
    }

    // ------------------------------------------------------------------ B1HttpMain --request-timeout-ms

    @Test void httpMainParsesTheRequestTimeout(@TempDir Path docroot) {
        String root = "--docroot=" + docroot;
        assertNull(B1HttpMain.Config.parse(new String[] {root}).requestTimeout());
        assertEquals(Duration.ofMillis(250), B1HttpMain.Config.parse(new String[] {root, "--request-timeout-ms=250"}).requestTimeout());
        assertThrows(IllegalArgumentException.class, () -> B1HttpMain.Config.parse(new String[] {root, "--request-timeout-ms=0"}));
        assertThrows(IllegalArgumentException.class, () -> B1HttpMain.Config.parse(new String[] {root, "--request-timeout-ms=-5"}));
    }

    /**
     * A request past --request-timeout-ms answers 500 once its code has ended, and its worker's context is replaced:
     * the next request is served by a fresh one, and stopping the server finds every context clean.
     */
    @Test void httpMainAnswersATimedOutRequestWith500AndReplacesItsWorker(@TempDir Path dir) throws Exception {
        Path docroot = dir.toRealPath();
        Files.writeString(docroot.resolve("slow.php"), """
                <?php
                $until = microtime(true) + 0.8;
                while (microtime(true) < $until) { }
                echo "slow done";
                """, StandardCharsets.UTF_8);
        Files.writeString(docroot.resolve("fast.php"), "<?php $GLOBALS['n'] = ($GLOBALS['n'] ?? 0) + 1; echo 'fast ', $GLOBALS['n'];",
                StandardCharsets.UTF_8);
        for (B1HttpMain.Mode mode : B1HttpMain.Mode.values()) {
            if (mode == B1HttpMain.Mode.FREEZE) continue;
            Path worker = null;
            if (mode == B1HttpMain.Mode.WORKER) {
                worker = docroot.resolve("worker.php");
                Files.writeString(worker, """
                        <?php
                        return function () { require $_SERVER['SCRIPT_FILENAME']; };
                        """, StandardCharsets.UTF_8);
            }
            B1HttpMain server = B1HttpMain.start(new B1HttpMain.Config("127.0.0.1", 0, 1, docroot, mode, worker,
                    null, null, 7500, false, null, 0, Map.of("display_errors", "0"), Duration.ofMillis(150)));
            B1HttpMain.Summary summary;
            try {
                HttpClient client = HttpClient.newHttpClient();
                assertEquals("200 fast 1", get(client, server, "/fast.php"), mode.name());
                long start = System.nanoTime();
                HttpResponse<String> slow = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/slow.php")).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(500, slow.statusCode(), mode.name());
                assertEquals("Internal Server Error", slow.body());
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 700, "answered once the code ended");
                // the worker's context was replaced: in worker mode its globals start again
                assertEquals("200 fast 1", get(client, server, "/fast.php"), mode.name());
            } finally {
                summary = server.close();
            }
            assertEquals(1, summary.requestTimeouts(), summary.toString());
            assertEquals(1, summary.workerRestarts(), summary.toString());
            assertTrue(summary.clean(), summary.toString());
        }
    }

    private static String get(HttpClient client, B1HttpMain server, String path) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        return response.statusCode() + " " + response.body();
    }
}
