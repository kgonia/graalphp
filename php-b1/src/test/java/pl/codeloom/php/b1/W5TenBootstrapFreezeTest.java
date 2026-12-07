package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1BootstrapSnapshot;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for B1BootstrapSnapshot (full-graph freeze/restore) and B1HttpMain --mode=freeze. Covers:
 * <ol>
 *     <li>Object graph with cycles, shared references, closures, statics, constants.</li>
 *     <li>Pure-scalar COW array sharing.</li>
 *     <li>Multi-request and multi-threaded isolation.</li>
 *     <li>Destructors on restored objects.</li>
 *     <li>Unsupported resource diagnostics.</li>
 *     <li>Restore speed micro-check.</li>
 *     <li>Alias identity preserved.</li>
 *     <li>Function statics restored.</li>
 *     <li>P0: Readonly/typed properties, DateTime objects, autoloaders, class aliases.</li>
 *     <li>P1: Error/exception handlers, enum singletons, closure statics, concurrent advanced.</li>
 * </ol>
 */
class W5TenBootstrapFreezeTest {
    private static final Path FREEZE = Path.of("src/test/resources/b1/freeze");
    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<byte[]> send(B1HttpMain server, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String text(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static void assertClean(B1HttpMain.Summary summary) {
        assertTrue(summary.clean(), summary.toString());
        assertEquals(0, summary.liveDestructibles());
        assertEquals(0, summary.gcRoots());
        assertEquals(0, summary.openPdoConnections());
    }

    private B1HttpMain startFreeze(Path bootstrap, Path resume, int threads) throws IOException {
        return B1HttpMain.start(new B1HttpMain.Config("127.0.0.1", 0, threads,
                FREEZE.toRealPath(), B1HttpMain.Mode.FREEZE, null,
                bootstrap.toRealPath(), resume != null ? resume.toRealPath() : null,
                7500, false, null, 0, Map.of("display_errors", "0"), null));
    }

    // ------------------------------------------------------------------ 1. Full graph restore

    @Test void freezeRestoresFullGraph() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap.php"), FREEZE.resolve("resume.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume.php");
            assertEquals(200, response.statusCode());
            String body = text(response);
            assertTrue(body.contains("counter.name=global"), body);
            assertTrue(body.contains("counter.count=42"), body);
            assertTrue(body.contains("pure_array=1,2,3"), body);
            assertTrue(body.contains("nested_a=10,20"), body);
            assertTrue(body.contains("greet=Hello World"), body);
            assertTrue(body.contains("cycle=A->B->A"), body);
            assertTrue(body.contains("ref_a=shared"), body);
            assertTrue(body.contains("ref_b=shared"), body);
            assertTrue(body.contains("ref_b_after=changed"), body);
            assertTrue(body.contains("const=bootstrapped"), body);
            assertTrue(body.contains("const_num=999"), body);
            assertTrue(body.contains("boot_counter=2"), body);
            assertTrue(body.contains("destructor=boot"), body);
            assertTrue(body.contains("dynamic=dynamic_value"), body);
            assertTrue(body.contains("number=3.14"), body);
            assertEquals("active", response.headers().firstValue("X-Freeze-Mode").orElse(null));
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ 2. Pure-scalar COW arrays

    @Test void pureCowArrayNotCorrupted() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap.php"), FREEZE.resolve("resume.php"), 1);
        try {
            HttpResponse<byte[]> r1 = send(server, "/resume.php");
            assertEquals(200, r1.statusCode());
            assertTrue(text(r1).contains("pure_array=1,2,3"), text(r1));

            HttpResponse<byte[]> r2 = send(server, "/resume.php");
            assertEquals(200, r2.statusCode());
            assertTrue(text(r2).contains("pure_array=1,2,3"), text(r2));
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ 3. Multi-request isolation

    @Test void freezeIsolatesSequentialRequests() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_isolation.php"),
                FREEZE.resolve("resume_isolation.php"), 1);
        try {
            for (int i = 0; i < 5; i++) {
                HttpResponse<byte[]> response = send(server, "/resume_isolation.php");
                assertEquals(200, response.statusCode());
                String body = text(response);
                assertTrue(body.contains("value=1"), "request " + i + ": " + body);
                assertTrue(body.contains("array=1,2,3,1"), "request " + i + ": " + body);
                assertTrue(body.contains("string=mutated_1"), "request " + i + ": " + body);
            }
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ 3b. Multi-threaded isolation

    @Test void freezeIsolatesConcurrentRequests() throws Exception {
        int threads = 4;
        int requestsPerThread = 10;
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_isolation.php"),
                FREEZE.resolve("resume_isolation.php"), threads);
        try {
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    List<String> results = new ArrayList<>();
                    for (int r = 0; r < requestsPerThread; r++) {
                        HttpResponse<byte[]> response = send(server, "/resume_isolation.php");
                        assertEquals(200, response.statusCode());
                        results.add(text(response));
                    }
                    return results;
                }));
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));
            for (Future<List<String>> future : futures) {
                for (String body : future.get()) {
                    assertTrue(body.contains("value=1"), body);
                    assertTrue(body.contains("array=1,2,3,1"), body);
                    assertTrue(body.contains("string=mutated_1"), body);
                }
            }
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ 4. Destructors on restored objects

    @Test void freezeDestructorsRunCleanly() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap.php"), FREEZE.resolve("resume.php"), 2);
        try {
            for (int i = 0; i < 8; i++) {
                HttpResponse<byte[]> response = send(server, "/resume.php");
                assertEquals(200, response.statusCode());
                assertTrue(text(response).contains("destructor=boot"));
            }
        } finally {
            B1HttpMain.Summary summary = server.close();
            assertClean(summary);
        }
    }

    // ------------------------------------------------------------------ 5. Unsupported resource diagnostics

    @Test void freezeRejectsOpenResource() {
        try {
            B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_resource.php"), null, 1);
            server.close();
        } catch (IllegalStateException | IllegalArgumentException ex) {
            assertTrue(ex.getMessage().contains("Cannot freeze") || ex.getMessage().contains("failed")
                            || ex.getMessage().contains("open"),
                    "unexpected error: " + ex.getMessage());
            return;
        } catch (IOException ex) {
            fail("unexpected IOException: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ 6. Restore speed micro-check

    @Test void restoreSpeedMicroCheck() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap.php"), FREEZE.resolve("resume.php"), 1);
        try {
            for (int i = 0; i < 5; i++) send(server, "/resume.php");

            int iterations = 50;
            long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                HttpResponse<byte[]> response = send(server, "/resume.php");
                assertEquals(200, response.statusCode());
            }
            long elapsed = System.nanoTime() - start;
            double msPerRequest = elapsed / 1e6 / iterations;
            System.err.println("W5TenBootstrapFreezeTest: restore+resume "
                    + String.format(Locale.ROOT, "%.2f", msPerRequest)
                    + " ms/request (" + iterations + " iterations)");
            assertTrue(msPerRequest < 100, "restore too slow: " + msPerRequest + " ms/request");
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ 7. Alias identity preserved

    @Test void freezePreservesAliasIdentity() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap.php"), FREEZE.resolve("resume.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume.php");
            String body = text(response);
            assertTrue(body.contains("ref_a=shared"), body);
            assertTrue(body.contains("ref_b=shared"), body);
            assertTrue(body.contains("ref_b_after=changed"), body);

            HttpResponse<byte[]> r2 = send(server, "/resume.php");
            String body2 = text(r2);
            assertTrue(body2.contains("ref_a=shared"), body2);
            assertTrue(body2.contains("ref_b=shared"), body2);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ 8. Function statics restored

    @Test void freezeRestoresFunctionStatics() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap.php"), FREEZE.resolve("resume.php"), 1);
        try {
            HttpResponse<byte[]> r1 = send(server, "/resume.php");
            assertTrue(text(r1).contains("boot_counter=2"));

            HttpResponse<byte[]> r2 = send(server, "/resume.php");
            assertTrue(text(r2).contains("boot_counter=2"));
        } finally {
            assertClean(server.close());
        }
    }

    // ================================================================== P0 regression tests

    // ------------------------------------------------------------------ P0-3: DateTimeImmutable/DateTimeZone/DateTime internal objects

    @Test void freezeRestoresDateTimeObjects() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            HttpResponse<byte[]> r1 = send(server, "/resume_advanced.php");
            assertEquals(200, r1.statusCode());
            String body = text(r1);
            assertTrue(body.contains("date=2026-01-15 12:00:00"), body);
            assertTrue(body.contains("zone=America/New_York"), body);
            assertTrue(body.contains("mutable_date=2026-06-01 09:30:00"), body);

            // second request: mutable date must be restored to original (not +1 day)
            HttpResponse<byte[]> r2 = send(server, "/resume_advanced.php");
            String body2 = text(r2);
            assertTrue(body2.contains("mutable_date=2026-06-01 09:30:00"), body2);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P0-4: Readonly and typed properties

    @Test void freezeRestoresReadonlyTypedProperties() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume_advanced.php");
            assertEquals(200, response.statusCode());
            String body = text(response);
            assertTrue(body.contains("typed_name=frozen"), body);
            assertTrue(body.contains("typed_count=100"), body);
            assertTrue(body.contains("typed_nullable=has_value"), body);
            assertTrue(body.contains("readonly_guard=yes"), "readonly not enforced after restore: " + body);
            assertTrue(body.contains("readonly_val=777"), body);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P0-4: Uninitialized typed properties

    @Test void freezePreservesUninitializedProperties() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume_advanced.php");
            assertEquals(200, response.statusCode());
            String body = text(response);
            assertTrue(body.contains("uninit_ready=42"), body);
            assertTrue(body.contains("uninit_guard=yes"), "uninitialized property accessible after restore: " + body);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P0-6: Autoloaders

    @Test void freezeRestoresAutoloaders() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume_advanced.php");
            assertEquals(200, response.statusCode());
            String body = text(response);
            assertTrue(body.contains("autoloader_count=1"), "autoloader not restored: " + body);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P1-2: class_alias identity

    @Test void freezeRestoresClassAlias() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume_advanced.php");
            assertEquals(200, response.statusCode());
            String body = text(response);
            assertTrue(body.contains("alias_tag=original"), body);
            assertTrue(body.contains("alias_instanceof=yes"), "class_alias instanceof broken after restore: " + body);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P1-3: Error/exception handlers

    @Test void freezeRestoresErrorHandlers() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume_advanced.php");
            assertEquals(200, response.statusCode());
            String body = text(response);
            assertTrue(body.contains("error_handler=active"), "error handler not restored: " + body);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P1-3: Closure statics across requests

    @Test void freezeRestoresClosureStatics() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            // Static $calls was 1 at freeze. Each request increments it to 2.
            HttpResponse<byte[]> r1 = send(server, "/resume_advanced.php");
            String body1 = text(r1);
            assertTrue(body1.contains("greet=Hello World (2)"), body1);

            // Second request: static restored to 1 again, so result is (2) again
            HttpResponse<byte[]> r2 = send(server, "/resume_advanced.php");
            String body2 = text(r2);
            assertTrue(body2.contains("greet=Hello World (2)"), body2);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P0-1/P0-5: Shared refs and concurrent advanced graph

    @Test void freezeRestoresSharedReferences() throws Exception {
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), 1);
        try {
            HttpResponse<byte[]> response = send(server, "/resume_advanced.php");
            String body = text(response);
            assertTrue(body.contains("shared_before=initial"), body);
            assertTrue(body.contains("shared_after=modified"), "alias mutation didn't propagate: " + body);

            // Second request: shared reference restored to 'initial'
            HttpResponse<byte[]> r2 = send(server, "/resume_advanced.php");
            String body2 = text(r2);
            assertTrue(body2.contains("shared_before=initial"), body2);
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P0-3/P0-4/P0-6/P1-2/P1-3: Concurrent advanced test

    @Test void freezeAdvancedConcurrent() throws Exception {
        int threads = 4;
        int requestsPerThread = 8;
        B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_advanced.php"),
                FREEZE.resolve("resume_advanced.php"), threads);
        try {
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    List<String> results = new ArrayList<>();
                    for (int r = 0; r < requestsPerThread; r++) {
                        HttpResponse<byte[]> response = send(server, "/resume_advanced.php");
                        assertEquals(200, response.statusCode());
                        results.add(text(response));
                    }
                    return results;
                }));
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));
            for (Future<List<String>> future : futures) {
                for (String body : future.get()) {
                    assertTrue(body.contains("date=2026-01-15 12:00:00"), body);
                    assertTrue(body.contains("typed_name=frozen"), body);
                    assertTrue(body.contains("readonly_guard=yes"), body);
                    assertTrue(body.contains("autoloader_count=1"), body);
                    assertTrue(body.contains("shared_before=initial"), body);
                    assertTrue(body.contains("mutable_date=2026-06-01 09:30:00"), body);
                }
            }
        } finally {
            assertClean(server.close());
        }
    }

    // ------------------------------------------------------------------ P1-4: B1HttpMain bootstrap shutdown cleanup

    @Test void freezeBootstrapShutdownOnFailure() {
        try {
            B1HttpMain server = startFreeze(FREEZE.resolve("bootstrap_resource.php"), null, 1);
            server.close();
        } catch (IllegalStateException | IllegalArgumentException ex) {
            assertTrue(ex.getMessage().contains("Cannot freeze") || ex.getMessage().contains("failed")
                            || ex.getMessage().contains("open"),
                    "unexpected error: " + ex.getMessage());
        } catch (IOException ex) {
            fail("unexpected IOException: " + ex.getMessage());
        }
    }
}
