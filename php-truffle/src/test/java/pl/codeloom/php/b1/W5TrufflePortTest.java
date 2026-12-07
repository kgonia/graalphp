package pl.codeloom.php.b1;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pl.codeloom.php.builtins.TruffleCoreHost;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.Str;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * W5-8a: the W5-6/W5-7 improvements on Truffle PHP. ext/zlib and ext/openssl run php-b1's W5-7 fixtures, whose
 * {@code .stdout} is PHP 8.5.13's output (the reference container under {@code /fixtures/}); setcookie() its error
 * cases and, under the CGI SAPI, its header lines; mb_substr's packed range; the array union's fast paths and
 * references (php:8.5-cli: {@code $x=1; $b=[&$x]; $r=[]+$b; $r[0]=2; echo $x;} prints 2); the core's frozen empty
 * array; stat() from one attribute read; get_defined_constants(true).
 */
class W5TrufflePortTest {
    @TempDir
    Path dir;

    /** Runs a PHP file on Truffle PHP (the runtime's own parser) under a SAPI, its output as UTF-8. */
    static String truffle(Path file, String sapi) throws IOException {
        return new String(truffleBytes(file, sapi), StandardCharsets.UTF_8);
    }

    /** Runs a PHP file on Truffle PHP under a SAPI: its output bytes, an exit() included. */
    static byte[] truffleBytes(Path file, String sapi) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var context = Context.newBuilder("php").allowAllAccess(true).allowExperimentalOptions(true)
                .option("php.Parser", "java").option("php.Sapi", sapi).out(out).err(out)
                // the CGI SAPI reads the request body from standard input: an empty one
                .in(new java.io.ByteArrayInputStream(new byte[0])).build()) {
            context.eval(Source.newBuilder("php", file.toFile()).build());
        } catch (org.graalvm.polyglot.PolyglotException e) {
            if (!e.isExit()) {
                throw e;
            }
        }
        return out.toByteArray();
    }

    private String run(String php) throws IOException {
        return run(php, "cli");
    }

    private String run(String php, String sapi) throws IOException {
        Path file = dir.resolve("t.php");
        Files.writeString(file, php);
        return truffle(file, sapi);
    }

    // ---- ext/zlib and ext/openssl: PHP 8.5.13's outputs ----

    private static final java.util.regex.Pattern HANDLE = java.util.regex.Pattern.compile("\\)#\\d+ \\(");

    @ParameterizedTest
    @ValueSource(strings = {"w5_7_zlib", "w5_7_webpack_zlib", "w5_7_r1_zlib_max", "w5_7_openssl",
            "w5_7_webpack_openssl"})
    void webPackFixturesMatchPhp(String name) throws IOException {
        Path script = W3ExtensionsTest.FIXTURES.resolve(name + ".php");
        // the outputs hold binary strings: compared as bytes, read as ISO-8859-1 for the path's replacement
        String expected = new String(Files.readAllBytes(W3ExtensionsTest.FIXTURES.resolve(name + ".stdout")),
                StandardCharsets.ISO_8859_1).replace("/fixtures/" + name + ".php", script.toRealPath().toString());
        String actual = new String(truffleBytes(script, "cli"), StandardCharsets.ISO_8859_1);
        // Truffle PHP never reuses a freed object's handle (PhpContext.nextObjectId), php-src does: var_dump's #n
        // differs there, outside this port, so the handles are left out of the comparison
        expected = HANDLE.matcher(expected).replaceAll(")#n (");
        actual = HANDLE.matcher(actual).replaceAll(")#n (");
        if (!expected.equals(actual)) {
            // kept for a diff against the fixture
            Path kept = Path.of("target/w5-8a").resolve(name + ".actual");
            Files.createDirectories(kept.getParent());
            Files.write(kept, actual.getBytes(StandardCharsets.ISO_8859_1));
        }
        assertEquals(expected, actual, name);
    }

    @Test
    void zlibRoundTripsAndDeclines() throws IOException {
        String out = run("""
                <?php
                $s = str_repeat("WordPress ", 50);
                var_dump(gzuncompress(gzcompress($s)) === $s, gzinflate(gzdeflate($s, 9)) === $s,
                    gzdecode(gzencode($s)) === $s, zlib_decode(zlib_encode($s, ZLIB_ENCODING_GZIP)) === $s);
                $d = deflate_init(ZLIB_ENCODING_DEFLATE);
                $z = deflate_add($d, "abc", ZLIB_NO_FLUSH) . deflate_add($d, "def", ZLIB_FINISH);
                $i = inflate_init(ZLIB_ENCODING_DEFLATE);
                var_dump(inflate_add($i, $z), inflate_get_status($i), inflate_get_read_len($i) === strlen($z));
                var_dump(get_class($d), get_class($i), extension_loaded('zlib'), zlib_get_coding_type());
                var_dump(ini_get('zlib.output_compression'), ini_get('zlib.output_compression_level'));
                try { new DeflateContext(); } catch (Error $e) { echo $e->getMessage(), "\\n"; }
                try { clone $i; } catch (Error $e) { echo $e->getMessage(), "\\n"; }
                try { gzcompress("x", 10); } catch (ValueError $e) { echo $e->getMessage(), "\\n"; }
                try { inflate_add($d, "x"); } catch (TypeError $e) { echo $e->getMessage(), "\\n"; }
                unset($i, $d);
                try { gzopen("x", "r"); } catch (Error $e) { echo $e->getMessage(), "\\n"; }
                """);
        assertEquals("""
                bool(true)
                bool(true)
                bool(true)
                bool(true)
                string(6) "abcdef"
                int(1)
                bool(true)
                string(14) "DeflateContext"
                string(14) "InflateContext"
                bool(true)
                bool(false)
                string(1) "0"
                string(2) "-1"
                Cannot directly construct DeflateContext, use deflate_init() instead
                Trying to clone an uncloneable object of class InflateContext
                gzcompress(): Argument #2 ($level) must be between -1 and 9
                inflate_add(): Argument #1 ($context) must be of type InflateContext, DeflateContext given
                gzopen() is not supported
                """, out);
    }

    @Test
    void opensslErrorQueueIsPerContext() throws IOException {
        String script = """
                <?php
                var_dump(openssl_error_string());
                var_dump(openssl_encrypt("x", "no-such-cipher", "k"));
                var_dump(openssl_cipher_iv_length("aes-128-cbc"), extension_loaded('openssl'));
                var_dump(strlen(openssl_random_pseudo_bytes(16, $strong)), $strong);
                $key = str_repeat("k", 16); $iv = str_repeat("i", 16);
                var_dump(openssl_decrypt(openssl_encrypt("secret", "aes-128-cbc", $key, 0, $iv), "aes-128-cbc",
                    $key, 0, $iv));
                """;
        String first = run(script);
        // a new context (a new request) starts with an empty queue, whatever the previous one left
        assertEquals(first, run(script));
        assertTrue(first.startsWith("bool(false)\n"), first);
        assertTrue(first.contains("int(16)\nbool(true)\nint(16)\nbool(true)\nstring(6) \"secret\""), first);
    }

    // ---- setcookie() / setrawcookie() over CookieCore ----

    @Test
    void cookieErrorsMatchPhp() throws IOException {
        String out = run("""
                <?php
                $cases = [
                    fn() => setcookie(''),
                    fn() => setcookie('a=b'),
                    fn() => setcookie("a\\n"),
                    fn() => setrawcookie('a', 'b c'),
                    fn() => setcookie('a', 'b', ['path' => "/;x"]),
                    fn() => setcookie('a', 'b', ['domain' => "x;y"]),
                    fn() => setcookie('a', 'b', ['expires' => 253402300800]),
                    fn() => setcookie('a', 'b', ['partitioned' => true]),
                    fn() => setcookie('a', 'b', [5 => 1]),
                    fn() => setcookie('a', 'b', ['bogus' => 1]),
                    fn() => setcookie('a', 'b', [], '/'),
                    fn() => setcookie('a', 'b', 'soon'),
                ];
                foreach ($cases as $f) {
                    try { var_dump($f()); } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\\n"; }
                }
                """);
        // the lines of php-b1's w5_7_cookies.stdout (PHP 8.5.13) for these cases
        String illegal = "\",\", \";\", \" \", \"\\t\", \"\\r\", \"\\n\", \"\\013\", or \"\\014\"";
        assertEquals("ValueError: setcookie(): Argument #1 ($name) must not be empty\n"
                + "ValueError: setcookie(): Argument #1 ($name) cannot contain \"=\", " + illegal + "\n"
                + "ValueError: setcookie(): Argument #1 ($name) cannot contain \"=\", " + illegal + "\n"
                + "ValueError: setrawcookie(): Argument #2 ($value) cannot contain " + illegal + "\n"
                + "ValueError: setcookie(): \"path\" option cannot contain " + illegal + "\n"
                + "ValueError: setcookie(): \"domain\" option cannot contain " + illegal + "\n"
                + "ValueError: setcookie(): \"expires\" option cannot have a year greater than 9999\n"
                + "ValueError: setcookie(): \"partitioned\" option cannot be used without \"secure\" option\n"
                + "ValueError: setcookie(): option array cannot have numeric keys\n"
                + "ValueError: setcookie(): option \"bogus\" is invalid\n"
                + "ArgumentCountError: setcookie(): Expects exactly 3 arguments when argument #3 "
                + "($expires_or_options) is an array\n"
                + "TypeError: setcookie(): Argument #3 ($expires_or_options) must be of type array|int, string "
                + "given\n", out);
    }

    @Test
    void cookieHeadersUnderCgi() throws IOException {
        String out = run("""
                <?php
                // the first output sends the headers: every cookie is set before it
                $a = setcookie('a', 'b c');
                $r = setrawcookie('r', 'x%20y', ['expires' => 1, 'path' => '/', 'samesite' => 'Lax',
                    'secure' => true, 'partitioned' => true]);
                $e = setcookie('e', '', 0, '/p', 'example.com', true, true);
                var_dump($a, $r, $e);
                """, "cgi");
        assertTrue(out.contains("Set-Cookie: a=b%20c\r\n"), out);
        assertTrue(out.contains("Set-Cookie: r=x%20y; expires=Thu, 01 Jan 1970 00:00:01 GMT; Max-Age=0; path=/; "
                + "secure; SameSite=Lax; Partitioned\r\n"), out);
        assertTrue(out.contains("Set-Cookie: e=deleted; expires=Thu, 01 Jan 1970 00:00:01 GMT; Max-Age=0; path=/p; "
                + "domain=example.com; secure; HttpOnly\r\n"), out);
        assertTrue(out.contains("bool(true)\nbool(true)\nbool(true)\n"), out);
    }

    // ---- mb_substr over MbCore.substrRangePacked ----

    @Test
    void mbSubstrPackedRange() throws IOException {
        String out = run("""
                <?php
                $s = "żółw na łące";
                var_dump(mb_substr($s, 0) === $s, mb_substr($s, 0, 100) === $s, mb_substr($s, -12) === $s);
                var_dump(mb_substr($s, 1, 2), mb_substr($s, -4), mb_substr($s, 2, -3), mb_substr($s, 20),
                    mb_substr($s, 3, 0), mb_substr("abc", 1), mb_substr("", 0));
                """);
        assertEquals("""
                bool(true)
                bool(true)
                bool(true)
                string(4) "ół"
                string(6) "łące"
                string(9) "łw na ł"
                string(0) ""
                string(0) ""
                string(2) "bc"
                string(0) ""
                """, out);
    }

    // ---- the array union: fast paths, the next index, the internal pointer, references ----

    @Test
    void unionKeepsNextIndexAndPointer() throws IOException {
        String out = run("""
                <?php
                $a = [1, 2, 3]; unset($a[2]);
                $r = $a + []; $r[] = 9; echo implode(",", array_keys($r)), "\\n";
                $b = ['x', 'y', 'z']; unset($b[2]);
                $r = [] + $b; $r[] = 'w'; echo implode(",", array_keys($r)), "\\n";
                $e = [5 => 'a']; unset($e[5]);
                $r = $e + ['b']; $r[] = 'c'; echo implode(",", array_keys($r)), "\\n";
                $h = ['k' => 1, 7 => 2]; unset($h[7]);
                $r = [] + $h; $r[] = 3; echo implode(",", array_keys($r)), "\\n";
                $p = [1, 2]; next($p);
                $r = [] + $p; var_dump(current($r));
                $s = ['a' => 1]; $r = $s + $s; var_dump($r === $s);
                $r = ['a' => 0, 1 => 'one'] + ['a' => 9, 1 => 'uno', 2 => 'dos']; echo json_encode($r), "\\n";
                """);
        assertEquals("""
                0,1,3
                0,1,2
                0,6
                k,0
                int(1)
                bool(true)
                {"a":0,"1":"one","2":"dos"}
                """, out);
    }

    @Test
    void unionKeepsSharedReferences() throws IOException {
        String out = run("""
                <?php
                $x = 1; $b = [&$x];
                $r = [] + $b; $r[0] = 2; echo $x, "\\n";
                $r = ['k' => 0] + $b; $r[0] = 3; echo $x, "\\n";
                $h = ['k' => &$x]; $r = [] + $h; $r['k'] = 4; echo $x, "\\n";
                $c = [1]; $ref = &$c[0]; unset($ref);
                $r = [] + $c; $r[0] = 5; echo $c[0], "\\n";
                """);
        assertEquals("2\n3\n4\n1\n", out);
    }

    @Test
    void smallHashesAcrossTheLinearLimit() {
        for (int n = 1; n <= 12; n++) {
            PhpArray array = new PhpArray();
            for (int i = 0; i < n; i++) {
                array.put(Str.of("k" + i), (long) i);
            }
            PhpArray copy = array.copy();
            array.remove(Str.of("k0"));
            array.put(Str.of("k0"), 100L);
            assertEquals(n, array.size());
            for (int i = 1; i < n; i++) {
                assertEquals((long) i, array.get(Str.of("k" + i)));
            }
            assertEquals(100L, array.get(Str.of("k0")));
            // the last position holds the key put back last; the copy kept the first order and value
            assertEquals(Str.of("k0"), array.keyAt(array.lastPosition()));
            assertEquals(0L, copy.get(Str.of("k0")));
            assertEquals(Str.of("k0"), copy.keyAt(copy.firstPosition()));
            assertNull(array.get(Str.of("missing")));
        }
    }

    // ---- the core's empty array ----

    @Test
    void coreEmptyArrayIsFrozenAndShared() throws IOException {
        Object empty = TruffleCoreHost.AMBIENT.emptyArray();
        assertSame(empty, TruffleCoreHost.AMBIENT.emptyArray());
        assertTrue(((PhpArray) empty).isFrozen());
        assertEquals("""
                array(1) {
                  [0]=>
                  int(1)
                }
                array(0) {
                }
                """, run("""
                <?php
                preg_match('/x/', 'y', $m); $m[] = 1; var_dump($m);
                preg_match('/x/', 'y', $n); var_dump($n);
                """));
    }

    // ---- stat() from one attribute read ----

    @Test
    void statFromOneRead() throws IOException {
        Path file = dir.resolve("data.txt");
        Files.writeString(file, "hello world");
        long mtime = Files.getLastModifiedTime(file).toMillis() / 1000;
        String path = file.toString().replace("\\", "/");
        String out = run("<?php $s = stat('" + path + "'); var_dump($s['size'], $s[7], ($s['mode'] & 0170000) "
                + "=== 0100000, $s['mtime'] === " + mtime + ", is_file('" + path + "'), is_dir('"
                + dir.toString().replace("\\", "/") + "'), filesize('" + path + "'), @stat('" + path
                + ".missing'));");
        assertEquals("int(11)\nint(11)\nbool(true)\nbool(true)\nbool(true)\nbool(true)\nint(11)\nbool(false)\n", out);
    }

    // ---- get_defined_constants(true) ----

    @Test
    void definedConstantsByExtension() throws IOException {
        String out = run("""
                <?php
                define('MY_CONSTANT', 1);
                $c = get_defined_constants(true);
                $keys = array_keys($c);
                var_dump($keys[0], end($keys), $c['zlib']['ZLIB_ENCODING_RAW'], $c['openssl']['OPENSSL_RAW_DATA'],
                    $c['user'], isset($c['Core']['E_ALL']), isset($c['pcre']['PREG_SPLIT_NO_EMPTY']),
                    count(get_defined_constants()) === array_sum(array_map('count', $c)));
                """);
        assertEquals("""
                string(4) "Core"
                string(4) "user"
                int(-15)
                int(1)
                array(1) {
                  ["MY_CONSTANT"]=>
                  int(1)
                }
                bool(true)
                bool(true)
                bool(true)
                """, out);
    }
}
