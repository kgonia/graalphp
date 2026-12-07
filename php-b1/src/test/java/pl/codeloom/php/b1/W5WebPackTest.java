package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.core.CookieCore;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W5-7: the four language fixes (asymmetric visibility, AST_DIM append places, literal statements,
 * "Class::method" string callbacks) and the web production pack (setcookie()/setrawcookie(), getallheaders(),
 * ext/zlib, ext/openssl, ext/session, error_log(), sleep()/usleep(), get_defined_constants(),
 * get_loaded_extensions()). Every fixture (src/test/resources/b1/w5_7_*.php) has its .stdout captured from the
 * pinned php:8.5.13-cli and must match byte for byte. The session's HTTP behaviour runs on B1HttpMain in both
 * modes: the cookie carries the session from one request to the next, and nothing crosses to another client.
 */
class W5WebPackTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");
    private static final Path HTTP = FIXTURES.resolve("http");

    private static String run(String file, byte[] source) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        Path real = FIXTURES.resolve(file);
        if (Files.exists(real)) ctx.markIncluded(real.toRealPath().toString());
        var unit = PhpIrLowerer.lowerB1File("/fixtures/" + file, source, f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount(), file);
        assertEquals(0, ctx.gcRootCount(), file);
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "w5_7_asym_visibility",
            "w5_7_append_dims",
            "w5_7_literal_statements",
            "w5_7_string_callbacks",
            "w5_7_string_callbacks_scope",
            "w5_7_cookies",
            "w5_7_misc",
            "w5_7_session",
            "w5_7_webpack_zlib",
            "w5_7_webpack_openssl",
            "w5_7_zlib",
            "w5_7_openssl",
            // R1 review fixes
            "w5_7_r1_static_asym",
            "w5_7_r1_zlib_max",
            "w5_7_r1_callables",
            "w5_7_r1_callbacks",
            "w5_7_r1_session_decode",
            "w5_7_r1_session_huge"
    })
    void fixtureMatchesPhp(String name) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        String expected = Files.readString(FIXTURES.resolve(name + ".stdout"), StandardCharsets.ISO_8859_1);
        assertEquals(expected, run(name + ".php", source), name);
    }

    @Test
    void loadedExtensionsAreTheReferencesThatB1Has() throws IOException {
        String out = run("w5_7_inline.php", "<?php echo json_encode(get_loaded_extensions()), json_encode(get_loaded_extensions(true));"
                .getBytes(StandardCharsets.UTF_8));
        assertEquals("[\"Core\",\"date\",\"openssl\",\"pcre\",\"zlib\",\"ctype\",\"curl\",\"json\",\"filter\",\"hash\","
                + "\"SPL\",\"mbstring\",\"session\",\"standard\",\"PDO\",\"pdo_sqlite\",\"random\",\"Reflection\",\"libxml\","
                + "\"SimpleXML\",\"dom\",\"xml\",\"mysqlnd\",\"mysqli\",\"pdo_mysql\"][]", out);
    }

    @Test
    void cliHasNoServerHeaderFunctions() throws IOException {
        assertEquals("bool(false)\nbool(false)\n", run("w5_7_inline.php",
                "<?php var_dump(function_exists('getallheaders'), function_exists('apache_response_headers'));"
                        .getBytes(StandardCharsets.UTF_8)));
    }

    // ------------------------------------------------------------------ R1 review fixes (CLI)

    /** P1-5: do_inherit_property's set visibility checks, in php-src's order (php:8.5.13-cli's messages). */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "public int $x | public protected(set) int $x | Set access level of C::$x must be omitted (as in class P)",
            "public private(set) int $x | public int $x | Cannot override final property P::$x",
            "public protected(set) int $x | public private(set) int $x | Set access level of C::$x must be protected(set) (as in class P) or weaker",
            "protected int $x | public protected(set) int $x | ok",
            "protected int $x | protected private(set) int $x | Set access level of C::$x must be omitted (as in class P)",
            "public protected(set) int $x | public int $x | ok",
            "public protected(set) int $x | public protected(set) int $x | ok",
            "public private(set) int $x | public private(set) int $x | Cannot override final property P::$x",
            "public private(set) static int $x | public static int $x | Cannot override final property P::$x",
            "public protected(set) static int $x | public private(set) static int $x | Set access level of C::$x must be protected(set) (as in class P) or weaker",
            "public protected(set) int $x | public public(set) int $x | ok",
            "protected private(set) int $x | protected int $x | Cannot override final property P::$x",
            "public int $x | protected private(set) int $x | Set access level of C::$x must be omitted (as in class P)",
            "public int $x | public private(set) int $x | Set access level of C::$x must be omitted (as in class P)",
            "public static int $x | public protected(set) static int $x | Set access level of C::$x must be omitted (as in class P)",
            "public protected(set) int $x | protected int $x | Access level to C::$x must be public (as in class P)",
            "public readonly int $x | public private(set) readonly int $x | Set access level of C::$x must be protected(set) (as in class P) or weaker",
            "public readonly int $x | public protected(set) readonly int $x | ok",
            "public private(set) readonly int $x | public readonly int $x | Cannot override final property P::$x",
            "protected readonly int $x | public readonly int $x | ok",
            "public readonly int $x | public readonly int $x | ok",
            "public protected(set) readonly int $x | public readonly int $x | ok",
    })
    void redeclaredPropertyKeepsSetVisibility(String parent, String child, String expected) throws IOException {
        String source = "<?php\nclass P { " + parent + (parent.contains("readonly") ? "" : " = 1") + "; }\n"
                + "class C extends P { " + child + (child.contains("readonly") ? "" : " = 1") + "; }\necho \"ok\\n\";\n";
        String out;
        // linking the class is compiling it: the fatal is the request's E_COMPILE_ERROR (as runRequest shows it)
        try { out = run("w5_7_r1_inherit.php", source.getBytes(StandardCharsets.UTF_8)); }
        catch (PhpCompileFatal fatal) { out = fatal.diagnostic(); }
        assertEquals(expected.equals("ok") ? "ok\n" : "\nFatal error: " + expected
                + " in /fixtures/w5_7_r1_inherit.php on line 3\nStack trace:\n#0 {main}\n", out);
    }

    /** P2-3: a literal statement is a statement; declare(strict_types=1) after one is PHP's compile error. */
    @Test
    void strictTypesAfterLiteralStatementIsFatal() {
        PhpCompileFatal fatal = assertThrows(PhpCompileFatal.class, () -> PhpIrLowerer.lowerB1File("/fixtures/s.php",
                "<?php\n\"use strict\";\ndeclare(strict_types=1);\necho 1;\n".getBytes(StandardCharsets.UTF_8), f -> false, c -> false));
        assertEquals("strict_types declaration must be the very first statement in the script", fatal.getMessage());
        assertEquals(3, fatal.location.line());
        // a literal statement after the declare stays fine
        assertTrue(PhpIrLowerer.lowerB1File("/fixtures/s.php",
                "<?php\ndeclare(strict_types=1);\n\"use strict\";\n".getBytes(StandardCharsets.UTF_8), f -> false, c -> false).strictTypes());
    }

    /** P1-8: a new element of a temporary taken by reference (&foo()[], valid PHP) is declined, not a crash. */
    @ParameterizedTest
    @ValueSource(strings = {"$r = &foo()[];", "$o = new stdClass; $o->p = &foo()[];"})
    void referenceToTemporaryAppendIsDeclined(String statement) {
        byte[] source = ("<?php\nfunction foo() { return [1]; }\n" + statement + "\n").getBytes(StandardCharsets.UTF_8);
        PhpIrLowerer.UnsupportedIr declined = assertThrows(PhpIrLowerer.UnsupportedIr.class,
                () -> PhpIrLowerer.lowerB1File("/fixtures/r.php", source, f -> false, c -> false));
        assertTrue(declined.getMessage().contains("(append)"), declined.getMessage());
    }

    /** P1-3: timelib's and glibc's dates of any 64-bit time (php:8.5.13-cli's gmdate and session headers). */
    @Test
    void cookieDatesCoverEvery64BitTime() {
        assertEquals("Mon, 29 Sep 31688740532 11:19:15 GMT", CookieCore.gmtDate(1765099956L + 999999999999999999L));
        assertEquals("Tue, 29 Mar 292276993796 01:32:36 GMT", CookieCore.gmtDate(1765099956L + 9223371000000000000L));
        assertEquals("Sun, 04 Dec 292277026596 15:30:07 GMT", CookieCore.gmtDate(Long.MAX_VALUE));
        assertEquals("Fri, 31 Dec -0001 23:59:59 GMT", CookieCore.gmtDate(-62167219201L));
        assertEquals("Sat, 01 Jan 10000 00:00:00 GMT", CookieCore.gmtDate(253402300800L));
        assertEquals("Mon, 01 Jan 1000000001 00:00:00 GMT", CookieCore.gmtDate(31556889864403200L));
        // now + lifetime past PHP_INT_MAX wraps negative: no expires, no Max-Age
        assertEquals("Set-Cookie: PHPSESSID=abc; path=/", new String(CookieCore.sessionCookieLine("PHPSESSID".getBytes(StandardCharsets.US_ASCII),
                "abc".getBytes(StandardCharsets.US_ASCII), Long.MAX_VALUE, 1765099956L, "/".getBytes(StandardCharsets.US_ASCII),
                new byte[0], false, false, false, new byte[0]), StandardCharsets.ISO_8859_1));
        assertEquals("Set-Cookie: PHPSESSID=abc; expires=Mon, 29 Sep 31688740532 11:19:15 GMT; Max-Age=999999999999999999; path=/",
                new String(CookieCore.sessionCookieLine("PHPSESSID".getBytes(StandardCharsets.US_ASCII), "abc".getBytes(StandardCharsets.US_ASCII),
                        999999999999999999L, 1765099956L, "/".getBytes(StandardCharsets.US_ASCII), new byte[0], false, false, false, new byte[0]),
                        StandardCharsets.ISO_8859_1));
        // strcpy_gmt: gmtime_r fails once the year leaves tm_year's int ("Expires:" of session.cache_expire=999999999999999999)
        assertEquals("", CookieCore.sessionGmtDate(1765099956L + 4659767778871345092L));
        assertEquals("Fri, 01 Jan 2100 00:00:00 GMT", CookieCore.sessionGmtDate(4102444800L));
    }

    // ------------------------------------------------------------------ HTTP

    private final HttpClient client = HttpClient.newHttpClient();

    private static B1HttpMain start(B1HttpMain.Mode mode, Path saves) throws IOException {
        return start(mode, saves, 1);
    }

    private static B1HttpMain start(B1HttpMain.Mode mode, Path saves, int threads) throws IOException {
        if (mode == B1HttpMain.Mode.FREEZE) mode = B1HttpMain.Mode.FPM;
        Path worker = mode == B1HttpMain.Mode.WORKER ? HTTP.resolve("worker.php").toRealPath() : null;
        return B1HttpMain.start(new B1HttpMain.Config("127.0.0.1", 0, threads, HTTP.resolve("webpack").toRealPath(), mode,
                worker, 7500, false, null, 0, Map.of("display_errors", "0", "session.save_path", saves.toString())));
    }

    private HttpResponse<String> get(B1HttpMain server, String path, String... headers) throws Exception {
        // a request that waits for a lock fails the test rather than hanging it
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .timeout(Duration.ofSeconds(60)).GET();
        if (headers.length > 0) request.headers(headers);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static final Pattern SESSION_COOKIE = Pattern.compile("PHPSESSID=([0-9a-f]{32}); path=/");

    private static String sessionId(HttpResponse<String> response) {
        for (String cookie : response.headers().allValues("set-cookie")) {
            Matcher m = SESSION_COOKIE.matcher(cookie);
            if (m.matches()) return m.group(1);
        }
        return null;
    }

    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void sessionPersistsAcrossRequestsWithoutLeaks(B1HttpMain.Mode mode, @TempDir Path saves) throws Exception {
        B1HttpMain server = start(mode, saves);
        try {
            HttpResponse<String> first = get(server, "/session.php?tag=alice", "X-Custom-Thing", "v1", "Content-Type", "text/plain");
            assertEquals(200, first.statusCode());
            assertEquals("{\"before\":\"unset\",\"n\":1,\"tag\":\"alice\",\"id\":32,\"custom\":\"v1\",\"type\":\"text\\/plain\"}\n",
                    first.body());
            String alice = sessionId(first);
            assertNotNull(alice, first.headers().allValues("set-cookie").toString());
            // the session cookie, then setcookie()'s (rawurlencoded, its attributes in php_setcookie's order)
            assertEquals(List.of("PHPSESSID=" + alice + "; path=/", "pref=a%20b; HttpOnly; SameSite=Lax"),
                    first.headers().allValues("set-cookie"));
            // session.cache_limiter nocache
            assertEquals("no-store, no-cache, must-revalidate", first.headers().firstValue("cache-control").orElseThrow());
            assertEquals("no-cache", first.headers().firstValue("pragma").orElseThrow());
            assertEquals("Thu, 19 Nov 1981 08:52:00 GMT", first.headers().firstValue("expires").orElseThrow());

            // the cookie brings the session back; no new session cookie is sent
            HttpResponse<String> second = get(server, "/session.php", "Cookie", "PHPSESSID=" + alice);
            assertEquals("{\"before\":\"unset\",\"n\":2,\"tag\":\"alice\",\"id\":32,\"custom\":null,\"type\":null}\n",
                    second.body());
            assertNull(sessionId(second));

            // another client (no cookie) on the same worker sees none of it
            HttpResponse<String> other = get(server, "/session.php");
            assertEquals("{\"before\":\"unset\",\"n\":1,\"tag\":null,\"id\":32,\"custom\":null,\"type\":null}\n", other.body());
            String bob = sessionId(other);
            assertNotNull(bob);
            assertNotEquals(alice, bob);

            assertEquals("{\"before\":\"unset\",\"n\":3,\"tag\":\"alice\",\"id\":32,\"custom\":null,\"type\":null}\n",
                    get(server, "/session.php", "Cookie", "PHPSESSID=" + alice).body());
        } finally {
            B1HttpMain.Summary summary = server.close();
            assertTrue(summary.clean(), summary.toString());
        }
        // both sessions were written to save_path in the php format
        try (Stream<Path> files = Files.list(saves)) {
            assertEquals(2, files.filter(p -> p.getFileName().toString().startsWith("sess_")).count());
        }
    }

    /**
     * R1 P0-1/P0-2: OpenSSL's error queue and the session.* settings a request changed (session_name(),
     * session_save_path(), session_set_cookie_params(), session_cache_limiter(), ini_set()) don't reach the next
     * request of the same worker; in worker mode they go back to the worker's (FrankenPHP's per-request reset).
     */
    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void requestStateDoesNotCrossToTheNextRequest(B1HttpMain.Mode mode, @TempDir Path saves) throws Exception {
        B1HttpMain server = start(mode, saves);
        try {
            String dirty = get(server, "/isolation.php?dirty=1").body();
            String seen = dirty.substring(0, dirty.indexOf(",\"left\""));
            assertTrue(seen.contains("\"name\":\"PHPSESSID\",") && seen.contains("\"lifetime\":0,\"domain\":\"\",\"limiter\":\"nocache\","
                    + "\"serializer\":\"php\",\"error\":false"), dirty);
            assertTrue(dirty.contains("\"left\":{\"name\":\"TENANT\",\"path\":\"\\/elsewhere\",\"lifetime\":99,"
                    + "\"domain\":\"evil.example\",\"limiter\":\"public\",\"serializer\":\"php_serialize\"}"), dirty);
            String next = get(server, "/isolation.php").body();
            assertEquals(seen, next.substring(0, next.indexOf(",\"left\"")), next);
        } finally {
            B1HttpMain.Summary summary = server.close();
            assertTrue(summary.clean(), summary.toString());
        }
    }

    /**
     * R1 P0-3: a host failure (a function B1 declines) ends a request that holds its session file's lock; the lock
     * goes with the broken worker at once, so another worker opens the same session instead of waiting forever. The
     * abandoned request's session is not written.
     */
    @ParameterizedTest
    @EnumSource(B1HttpMain.Mode.class)
    void brokenWorkerLetsGoOfItsSessionLock(B1HttpMain.Mode mode, @TempDir Path saves) throws Exception {
        B1HttpMain server = start(mode, saves, 2);
        B1HttpMain.Summary summary;
        try {
            HttpResponse<String> first = get(server, "/crash.php");
            assertEquals("1\n", first.body());
            String cookie = "PHPSESSID=" + sessionId(first);
            assertEquals(500, get(server, "/crash.php?crash=1", "Cookie", cookie).statusCode());
            // the other worker: the broken one's lock is gone
            HttpResponse<String> after = get(server, "/crash.php", "Cookie", cookie);
            assertEquals(200, after.statusCode());
            assertEquals("2\n", after.body());
        } finally {
            summary = server.close();
        }
        assertEquals(1, summary.serverErrors(), summary.toString());
        assertEquals(0, summary.liveDestructibles(), summary.toString());
        assertEquals(0, summary.gcRoots(), summary.toString());
    }
}
