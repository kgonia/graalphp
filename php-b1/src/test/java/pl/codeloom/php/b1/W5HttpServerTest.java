package pl.codeloom.php.b1;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * B1HttpMain over real loopback HTTP, in both modes. The fixtures are in src/test/resources/b1/http. The expected
 * responses are php:8.5.13-cli's {@code php -d display_errors=0 -S} answers to the same requests (fpm mode has its
 * SAPI semantics), apart from what a mode changes: in worker mode $GLOBALS and the request's objects outlive the
 * request. A path that leaves the document root is refused (403) where php -S hands it to the front controller.
 */
class W5HttpServerTest {
    private static final Path HTTP = Path.of("src/test/resources/b1/http");
    private final HttpClient client = HttpClient.newHttpClient();

    private static B1HttpMain start(B1HttpMain.Mode mode, int threads, boolean gzip, String docroot) throws IOException {
        if (mode == B1HttpMain.Mode.FREEZE) mode = B1HttpMain.Mode.FPM;
        Path worker = mode == B1HttpMain.Mode.WORKER ? HTTP.resolve("worker.php").toRealPath() : null;
        return B1HttpMain.start(new B1HttpMain.Config("127.0.0.1", 0, threads, HTTP.resolve(docroot).toRealPath(), mode,
                worker, 7500, gzip, null, 0, Map.of("display_errors", "0")));
    }

    private HttpResponse<byte[]> send(B1HttpMain server, String method, String path, String body, String... headers)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) request.headers(headers);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String text(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    /** The status line of a request sent as raw bytes (no client normalizes its path). */
    private static String raw(B1HttpMain server, String requestLine) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            OutputStream out = socket.getOutputStream();
            out.write((requestLine + "\r\nHost: x\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = socket.getInputStream();
            String response = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            return response.substring(0, response.indexOf("\r\n"));
        }
    }

    private static void assertClean(B1HttpMain.Summary summary) {
        assertTrue(summary.clean(), summary.toString());
        assertEquals(0, summary.liveDestructibles());
        assertEquals(0, summary.gcRoots());
        assertEquals(0, summary.openPdoConnections());
    }

    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void requestsAnswerAsPhpS(B1HttpMain.Mode mode) throws Exception {
        boolean worker = mode == B1HttpMain.Mode.WORKER;
        B1HttpMain server = start(mode, 4, false, "public");
        try {
            HttpResponse<byte[]> get = send(server, "GET", "/echo.php?a=1&b[]=x&b[]=y", null);
            assertEquals(200, get.statusCode());
            assertEquals("text/html; charset=UTF-8", get.headers().firstValue("content-type").orElseThrow());
            assertEquals("{\"method\":\"GET\",\"get\":{\"a\":\"1\",\"b\":[\"x\",\"y\"]},\"post\":[],\"cookie\":[],"
                    + "\"request\":{\"a\":\"1\",\"b\":[\"x\",\"y\"]},\"input\":\"\",\"query\":\"a=1&b[]=x&b[]=y\","
                    + "\"sapi\":\"cli-server\",\"script\":\"\\/echo.php\"}\n", text(get));

            HttpResponse<byte[]> post = send(server, "POST", "/echo.php?q=g", "a=1&b=2&q=p",
                    "Content-Type", "application/x-www-form-urlencoded");
            assertEquals("{\"method\":\"POST\",\"get\":{\"q\":\"g\"},\"post\":{\"a\":\"1\",\"b\":\"2\",\"q\":\"p\"},"
                    + "\"cookie\":[],\"request\":{\"q\":\"p\",\"a\":\"1\",\"b\":\"2\"},\"input\":\"a=1&b=2&q=p\","
                    + "\"query\":\"q=g\",\"sapi\":\"cli-server\",\"script\":\"\\/echo.php\"}\n", text(post));

            HttpResponse<byte[]> cookies = send(server, "GET", "/echo.php", null, "Cookie", "c1=v1; c2=a%20b; q=c");
            assertEquals("{\"method\":\"GET\",\"get\":[],\"post\":[],\"cookie\":{\"c1\":\"v1\",\"c2\":\"a b\",\"q\":\"c\"},"
                    + "\"request\":{\"c1\":\"v1\",\"c2\":\"a b\",\"q\":\"c\"},\"input\":\"\",\"query\":null,"
                    + "\"sapi\":\"cli-server\",\"script\":\"\\/echo.php\"}\n", text(cookies));

            HttpResponse<byte[]> put = send(server, "PUT", "/echo.php", "{\"j\":1}", "Content-Type", "application/json");
            assertEquals("{\"method\":\"PUT\",\"get\":[],\"post\":[],\"cookie\":[],\"request\":[],\"input\":\"{\\\"j\\\":1}\","
                    + "\"query\":null,\"sapi\":\"cli-server\",\"script\":\"\\/echo.php\"}\n", text(put));

            // header() replace and append, header_remove(), headers_list(), the text/ charset rewrite
            HttpResponse<byte[]> headers = send(server, "GET", "/headers.php", null);
            assertEquals(List.of("1", "2"), headers.headers().allValues("x-a"));
            assertEquals(List.of("new"), headers.headers().allValues("x-c"));
            assertTrue(headers.headers().allValues("x-b").isEmpty());
            assertTrue(headers.headers().allValues("x-powered-by").isEmpty());
            assertEquals("text/plain;charset=UTF-8", headers.headers().firstValue("content-type").orElseThrow());
            assertEquals("[\"X-A: 1\",\"X-A: 2\",\"x-c: new\",\"Content-type: text\\/plain;charset=UTF-8\"]\n",
                    text(headers));

            HttpResponse<byte[]> status = send(server, "GET", "/status.php", null);
            assertEquals(201, status.statusCode());
            assertEquals("[200,201]\n", text(status));
            HttpResponse<byte[]> statusLine = send(server, "GET", "/status_line.php", null);
            assertEquals(404, statusLine.statusCode());
            assertEquals("missing\n", text(statusLine));

            // an uncaught throw with display_errors off and nothing sent: php_error_cb's 500
            HttpResponse<byte[]> thrown = send(server, "GET", "/throw.php", null);
            assertEquals(500, thrown.statusCode());
            assertEquals("", text(thrown));

            HttpResponse<byte[]> file = send(server, "GET", "/static.txt", null);
            assertEquals(200, file.statusCode());
            assertEquals("text/plain; charset=UTF-8", file.headers().firstValue("content-type").orElseThrow());
            assertEquals("static file\n", text(file));
            assertEquals("front /missing.txt /index.php\n", text(send(server, "GET", "/missing.txt", null)));
            assertEquals("front /no/such/route /index.php\n", text(send(server, "GET", "/no/such/route", null)));

            // request shutdown: fpm destructs and frees what the script left in its globals; a worker keeps it
            assertEquals(worker ? "body\n" : "body\ndestructed\n", text(send(server, "GET", "/shutdown.php", null)));
            // with one request at a time, the same worker serves both
            assertEquals("1\n", text(send(server, "GET", "/state.php", null)));
            String second = text(send(server, "GET", "/state.php", null));
            if (!worker) assertEquals("1\n", second);

            // a path out of the document root is refused, encoded or not
            assertEquals("HTTP/1.1 403 Forbidden", raw(server, "GET /../secret.txt HTTP/1.1"));
            assertEquals("HTTP/1.1 403 Forbidden", raw(server, "GET /%2e%2e/secret.txt HTTP/1.1"));
            assertEquals("HTTP/1.1 403 Forbidden", raw(server, "GET /sub/../../secret.txt HTTP/1.1"));
        } finally {
            B1HttpMain.Summary summary = server.close();
            assertClean(summary);
            assertEquals(4, summary.workers());
            // the throw ends the worker it ran on in worker mode (a fresh one replaces it), not in fpm mode
            assertEquals(worker ? 1 : 0, summary.workerRestarts());
        }
    }

    @Test
    void workerModeKeepsStateBetweenRequests() throws Exception {
        B1HttpMain server = start(B1HttpMain.Mode.WORKER, 1, false, "public");
        try {
            assertEquals("1\n", text(send(server, "GET", "/state.php", null)));
            assertEquals("2\n", text(send(server, "GET", "/state.php", null)));
            assertEquals("3\n", text(send(server, "GET", "/state.php", null)));
            // the superglobals are the request's own every time
            assertTrue(text(send(server, "GET", "/echo.php?n=1", null)).contains("\"get\":{\"n\":\"1\"}"));
            assertTrue(text(send(server, "GET", "/echo.php", null)).contains("\"get\":[]"));
        } finally {
            assertClean(server.close());
        }
    }

    @Test
    void missingFileWithoutFrontControllerIs404() throws Exception {
        B1HttpMain server = start(B1HttpMain.Mode.FPM, 1, false, "public/sub");
        try {
            assertEquals("a page without a front controller\n", text(send(server, "GET", "/page.txt", null)));
            assertEquals(404, send(server, "GET", "/missing.txt", null).statusCode());
            assertEquals("HTTP/1.1 403 Forbidden", raw(server, "GET /../static.txt HTTP/1.1"));
        } finally {
            assertClean(server.close());
        }
    }

    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void gzipWhenAccepted(B1HttpMain.Mode mode) throws Exception {
        B1HttpMain server = start(mode, 2, true, "public");
        try {
            HttpResponse<byte[]> plain = send(server, "GET", "/echo.php?z=1", null);
            assertTrue(plain.headers().firstValue("content-encoding").isEmpty());
            HttpResponse<byte[]> zipped = send(server, "GET", "/echo.php?z=1", null, "Accept-Encoding", "gzip");
            assertEquals("gzip", zipped.headers().firstValue("content-encoding").orElseThrow());
            assertEquals("Accept-Encoding", zipped.headers().firstValue("vary").orElseThrow());
            byte[] body;
            try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(zipped.body()))) { body = in.readAllBytes(); }
            assertArrayEquals(plain.body(), body);
            HttpResponse<byte[]> refused = send(server, "GET", "/echo.php?z=1", null, "Accept-Encoding", "gzip;q=0");
            assertTrue(refused.headers().firstValue("content-encoding").isEmpty());
            assertArrayEquals(plain.body(), refused.body());
        } finally {
            assertClean(server.close());
        }
    }

    /** php:8.5.13-cli's php -S answer to /runtime.php (target/w5-1-fix-r1/oracle-http). */
    private static final String RUNTIME = """
            listed
            token destructed
            closed
            wrapper destructed
            include 123
            token destructed
            wrapper destructed
            caught read boom
            static file
            toString calls 1
            0 => 16384
            1 => 4096
            2 => 4096
            4095 => 4096
            4096 => 4096
            4097 => 8192
            8192 => 8192
            Error: Trying to clone an uncloneable object of class Random\\Engine\\Secure
            Exception: Serialization of 'Random\\Engine\\Secure' is not allowed
            Error: Trying to clone an uncloneable object of class Random\\Randomizer
            Exception: Serialization of 'Random\\Engine\\Secure' is not allowed
            """;

    /** W5-1 R1 P0-1, P1-4..P1-7: the runtime fixes, the same on every request a worker serves. */
    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void runtimeAnswersAsPhpS(B1HttpMain.Mode mode) throws Exception {
        B1HttpMain server = start(mode, 1, false, "public");
        try {
            for (int i = 0; i < 3; i++) {
                HttpResponse<byte[]> response = send(server, "GET", "/runtime.php", null);
                assertEquals(200, response.statusCode());
                assertEquals(RUNTIME, text(response));
            }
        } finally {
            B1HttpMain.Summary summary = server.close();
            assertClean(summary);
            assertEquals(0, summary.workerRestarts());
        }
    }

    /**
     * W5-1 R1 P1-3, P2-3: a syntax error and an output handler throwing at the request's end are PHP's fatal errors
     * (500, text/html, no body under display_errors=0), not the server's; a 304 gets no default Content-Type; HEAD of
     * a static file has its Content-Length.
     */
    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void phpFatalErrorsAndBodilessResponsesAnswerAsPhpS(B1HttpMain.Mode mode) throws Exception {
        B1HttpMain server = start(mode, 1, false, "public");
        try {
            for (String path : List.of("/syntax_err.php", "/ob_throw.php")) {
                HttpResponse<byte[]> fatal = send(server, "GET", path, null);
                assertEquals(500, fatal.statusCode(), path);
                assertEquals("text/html; charset=UTF-8", fatal.headers().firstValue("content-type").orElseThrow(), path);
                assertEquals("", text(fatal), path);
                // the next request runs as usual
                assertEquals(201, send(server, "GET", "/status.php", null).statusCode(), path);
            }
            HttpResponse<byte[]> notModified = send(server, "GET", "/status304.php", null);
            assertEquals(304, notModified.statusCode());
            assertTrue(notModified.headers().firstValue("content-type").isEmpty(), notModified.headers().toString());
            HttpResponse<byte[]> head = send(server, "HEAD", "/static.txt", null);
            assertEquals(200, head.statusCode());
            assertEquals("12", head.headers().firstValue("content-length").orElseThrow());
            assertEquals("text/plain; charset=UTF-8", head.headers().firstValue("content-type").orElseThrow());
            assertEquals(0, head.body().length);
            assertEquals("static file\n", text(send(server, "GET", "/static.txt", null)));
        } finally {
            B1HttpMain.Summary summary = server.close();
            assertClean(summary);
            assertEquals(0, summary.serverErrors());
            // a fatal error ends a worker script (it boots again), not a php-fpm style context
            assertEquals(mode == B1HttpMain.Mode.WORKER ? 2 : 0, summary.workerRestarts());
        }
    }

    /** W5-1 R1 P1-1: a path Windows can't hold names no file, so php -S's front controller takes it. */
    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void pathsWithReservedCharactersReachTheFrontController(B1HttpMain.Mode mode) throws Exception {
        B1HttpMain server = start(mode, 2, false, "public");
        try {
            assertEquals("front /wiki/Category:PHP /index.php\n", text(send(server, "GET", "/wiki/Category:PHP", null)));
            assertEquals("front /search/a*b /index.php\n", text(send(server, "GET", "/search/a*b", null)));
            assertEquals("HTTP/1.1 200 OK", raw(server, "GET /a:b/c*d HTTP/1.1"));
            // a drive name is no file under the document root either: never the drive's file, the front controller
            assertEquals("front /c:/Windows/win.ini /index.php\n", text(send(server, "GET", "/c:/Windows/win.ini", null)));
            assertEquals("HTTP/1.1 403 Forbidden", raw(server, "GET /a:b/../../secret.txt HTTP/1.1"));
        } finally {
            assertClean(server.close());
        }
    }

    /** W5-1 R1 P0-3: a StackOverflowError inside the server is a 500, counted, and its worker is replaced. */
    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void javaErrorsInsideTheServerAre500AndReplaceTheWorker(B1HttpMain.Mode mode) throws Exception {
        B1HttpMain server = start(mode, 1, false, "public");
        B1HttpMain.Summary summary;
        try {
            HttpResponse<byte[]> overflow = send(server, "GET", "/recurse.php", null);
            assertEquals(500, overflow.statusCode());
            assertEquals("Internal Server Error", text(overflow));
            HttpResponse<byte[]> next = send(server, "GET", "/status.php", null);
            assertEquals(201, next.statusCode());
            assertEquals("[200,201]\n", text(next));
        } finally {
            summary = server.close();
        }
        assertTrue(summary.serverErrors() >= 1, summary.toString());
        assertTrue(summary.workerRestarts() >= 1, summary.toString());
        assertFalse(summary.clean(), summary.toString());
    }

    /** W5-1 R1 P0-2: a directory's index file that links out of the document root is refused like any other link. */
    @Test
    void indexLinkOutOfTheDocumentRootIs403(@TempDir Path dir) throws Exception {
        Path docroot = Files.createDirectories(dir.resolve("public"));
        Files.writeString(dir.resolve("secret.txt"), "secret\n");
        Files.createDirectories(docroot.resolve("in"));
        Files.writeString(docroot.resolve("in/index.html"), "inside\n");
        Path linked = Files.createDirectories(docroot.resolve("linked"));
        try {
            Files.createSymbolicLink(linked.resolve("index.html"), dir.resolve("secret.txt"));
        } catch (IOException | UnsupportedOperationException ex) {
            Assumptions.abort("no symbolic links here: " + ex);
        }
        B1HttpMain server = B1HttpMain.start(new B1HttpMain.Config("127.0.0.1", 0, 1, docroot.toRealPath(),
                B1HttpMain.Mode.FPM, null, 7500, false, null, 0, Map.of("display_errors", "0")));
        try {
            assertEquals("inside\n", text(send(server, "GET", "/in/", null)));
            HttpResponse<byte[]> escaped = send(server, "GET", "/linked/", null);
            assertEquals(403, escaped.statusCode());
            assertFalse(text(escaped).contains("secret"));
            assertEquals(403, send(server, "GET", "/linked", null).statusCode());
        } finally {
            assertClean(server.close());
        }
    }

    /** W5-1 R1 P1-2: RFC 9110 §12.5.3 — gzip's own qvalue rules over *'s, q is case-insensitive. */
    @Test
    void acceptEncodingFollowsRfc9110() {
        assertFalse(B1HttpMain.acceptsGzip(List.of("gzip;q=0, *;q=1")));
        assertFalse(B1HttpMain.acceptsGzip(List.of("*;q=1", "gzip;q=0")));
        assertFalse(B1HttpMain.acceptsGzip(List.of("gzip;Q=0")));
        assertFalse(B1HttpMain.acceptsGzip(List.of("gzip; q = 0")));
        assertFalse(B1HttpMain.acceptsGzip(List.of("gzip;q=0.000")));
        assertFalse(B1HttpMain.acceptsGzip(List.of("gzip;q=abc")));
        assertFalse(B1HttpMain.acceptsGzip(List.of("deflate, br")));
        assertFalse(B1HttpMain.acceptsGzip(List.of("*;q=0")));
        assertFalse(B1HttpMain.acceptsGzip(null));
        assertTrue(B1HttpMain.acceptsGzip(List.of("gzip")));
        assertTrue(B1HttpMain.acceptsGzip(List.of("GZIP;q=0.5")));
        assertTrue(B1HttpMain.acceptsGzip(List.of("*;q=1")));
        assertTrue(B1HttpMain.acceptsGzip(List.of("deflate, gzip;q=1.0")));
        assertTrue(B1HttpMain.acceptsGzip(List.of("gzip;q=0.001, *;q=0")));
    }

    /** W5-1 R1 P2-1: a server that can't listen shuts down the workers it already booted. */
    @Test
    void failedStartupRetiresStartedWorkers(@TempDir Path dir) throws Exception {
        Path docroot = Files.createDirectories(dir.resolve("public"));
        Path script = dir.resolve("worker.php");
        Files.writeString(script, """
                <?php
                class Marker {
                    public function __destruct() { file_put_contents($_SERVER['DOCUMENT_ROOT'] . '/retired.txt', 'x', FILE_APPEND); }
                }
                $marker = new Marker();
                return function () { echo 'ok'; };
                """);
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            B1HttpMain.Config config = new B1HttpMain.Config("127.0.0.1", taken.getLocalPort(), 2, docroot.toRealPath(),
                    B1HttpMain.Mode.WORKER, script.toRealPath(), 7500, false, null, 0, Map.of("display_errors", "0"));
            assertThrows(IOException.class, () -> B1HttpMain.start(config));
        }
        assertEquals("xx", Files.readString(docroot.resolve("retired.txt")));
    }

    /**
     * W5-1 R1 P2-2: close() while a request waits for the only worker. The waiting request gets no worker (503 or a
     * closed connection) and close() returns: no request thread is left waiting.
     */
    @Test
    void closeReleasesRequestsWaitingForAWorker() throws Exception {
        B1HttpMain server = start(B1HttpMain.Mode.FPM, 1, false, "public");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<HttpResponse<byte[]>> slow = pool.submit(() -> send(server, "GET", "/slow.php", null));
            Thread.sleep(300);
            Future<Integer> waiting = pool.submit(() -> {
                try { return send(server, "GET", "/status.php", null).statusCode(); }
                catch (IOException closed) { return -1; }
            });
            Thread.sleep(300);
            long began = System.nanoTime();
            B1HttpMain.Summary summary = server.close();
            assertTrue(System.nanoTime() - began < TimeUnit.SECONDS.toNanos(30), "close() took too long");
            // the slow request ran to its end; stopping closed its connection, so its answer may be lost
            try { assertEquals("slow\n", text(slow.get(10, TimeUnit.SECONDS))); }
            catch (java.util.concurrent.ExecutionException lost) { assertInstanceOf(IOException.class, lost.getCause()); }
            int status = waiting.get(10, TimeUnit.SECONDS);
            assertTrue(status == 503 || status == 201 || status == -1, "status " + status);
            assertClean(summary);
        } finally {
            pool.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void concurrentRequestsAcrossFourWorkers(B1HttpMain.Mode mode) throws Exception {
        B1HttpMain server = start(mode, 4, false, "public");
        int clients = 8, rounds = 25;
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                results.add(pool.submit(() -> {
                    int ok = 0;
                    for (int r = 0; r < rounds; r++) {
                        String id = client + "-" + r;
                        HttpResponse<byte[]> response = r % 5 == 4
                                ? send(server, "GET", "/shutdown.php", null)
                                : send(server, "POST", "/echo.php?id=" + id, "v=" + id,
                                        "Content-Type", "application/x-www-form-urlencoded", "Cookie", "c=" + id);
                        String body = text(response);
                        // a worker that ran shutdown.php before destructs the old $GLOBALS['keep'] on reassigning it
                        boolean right = r % 5 == 4
                                ? mode == B1HttpMain.Mode.WORKER ? body.equals("body\n") || body.equals("destructed\nbody\n")
                                        : body.equals("body\ndestructed\n")
                                : body.contains("\"get\":{\"id\":\"" + id + "\"}") && body.contains("\"post\":{\"v\":\"" + id + "\"}")
                                && body.contains("\"cookie\":{\"c\":\"" + id + "\"}");
                        if (response.statusCode() == 200 && right) ok++;
                    }
                    return ok;
                }));
            }
            int ok = 0;
            for (Future<Integer> result : results) ok += result.get();
            assertEquals(clients * rounds, ok);
        } finally {
            pool.shutdown();
            B1HttpMain.Summary summary = server.close();
            assertClean(summary);
            assertEquals(clients * rounds, summary.requests());
            assertEquals(0, summary.serverErrors());
            assertEquals(0, summary.workerRestarts());
            assertEquals(4, summary.workers());
        }
    }
}
