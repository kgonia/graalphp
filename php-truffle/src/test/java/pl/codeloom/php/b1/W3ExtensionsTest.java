package pl.codeloom.php.b1;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W3-3b: the extensions B1 shares with Truffle PHP through pl.codeloom.php.core (serialize, date,
 * files and streams, mysqli, cURL, and the remaining string, URL, binary, password, random and array builtins). The
 * fixtures {@code src/test/resources/b1/w3_3b_*.php} print PHP 8.5.13's output ({@code .stdout}, from the reference
 * container under {@code /fixtures/}, as verify-b1-standalone checks them); the request-state tests show that two
 * requests never see each other's streams, handles, timezone or RNG, and that open handles refuse a snapshot.
 */
class W3ExtensionsTest {
    // php-b1's fixtures, normalized: Truffle names a source by its canonical path, which the expected output holds
    static final Path FIXTURES = Path.of("../php-b1/src/test/resources/b1").toAbsolutePath().normalize();

    /** Runs a script at B1's language level (B1BatchMain --extended), shutting the request down. */
    static String run(String name, String source) {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        assertFalse(ctx.builtinState().core().holdsNative(), name + ": shutdown frees native memory");
        assertFalse(ctx.builtinState().core().holdsHandles(), name + ": shutdown closes every OS and native handle");
        return out.toString(StandardCharsets.UTF_8);
    }

    /** Compiles a script into a request at B1's language level; its entry runs without shutting the request down. */
    static B1Callable script(B1RequestContext ctx, String name, String source) {
        return B1Compiler.compileB1(PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8),
                f -> false, c -> false), ctx, 7500).entry();
    }

    static void runEntry(B1RequestContext ctx, B1Callable entry) {
        B1Object.release(ctx, entry.invoke0(ctx, null));
    }

    /** Every w3_3b_*.php fixture, byte-identical to PHP 8.5.13's stored output. */
    @TestFactory
    Stream<DynamicTest> fixturesMatchPhp() throws IOException {
        List<Path> scripts;
        try (Stream<Path> files = Files.list(FIXTURES)) {
            scripts = files.filter(p -> p.getFileName().toString().matches("w3_3b_.*\\.php")).sorted().toList();
        }
        return scripts.stream().map(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            return DynamicTest.dynamicTest(name, () -> {
                String source = Files.readString(script);
                String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
                assertEquals(expected, run("/fixtures/" + name + ".php", source), name);
            });
        });
    }

    // W3-3b: each extension's focused tests below its marker (keep the markers; insert directly after one)
    // W3-3b serialize

    /**
     * serialize()/unserialize() cases B1 gives PHP 8.5.13's output for but Truffle PHP doesn't model, so they
     * aren't w3_3b fixtures (src/test/resources/b1/serialize_b1, each .stdout from the reference container): when
     * the objects read before a failure, the ones a delayed __wakeup()/__unserialize() missed, a duplicate key's
     * value and __serialize()'s temporaries are destroyed; the dynamic-property deprecation; an incomplete
     * object's handlers (a write and a method call throw php-src's Error).
     */
    @TestFactory
    Stream<DynamicTest> serializeDestructorOrderAndIncompleteHandlers() throws IOException {
        Path dir = FIXTURES.resolve("serialize_b1");
        List<Path> scripts;
        try (Stream<Path> files = Files.list(dir)) {
            scripts = files.filter(p -> p.getFileName().toString().endsWith(".php")).sorted().toList();
        }
        return scripts.stream().map(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            return DynamicTest.dynamicTest(name, () -> assertEquals(Files.readString(dir.resolve(name + ".stdout")),
                    run("/fixtures/" + name + ".php", Files.readString(script)), name));
        });
    }

    /**
     * What B1 can't declare (a Serializable class) runs the shared core on Truffle PHP, byte-identical to PHP 8.5.13
     * (src/test/resources/b1/serialize_truffle): a locked unserialize() at level 2 (an unserialize_callback_func
     * under Serializable::unserialize()) unwraps its root reference only after its own data's delayed
     * __unserialize() assigned it; a shared Serializable object's serialize($this) refers back to it.
     */
    @org.junit.jupiter.api.Test void serializableNestingMatchesPhpOnTruffle() throws IOException {
        Path script = FIXTURES.resolve("serialize_truffle/serializable_nesting.php").toAbsolutePath();
        var out = new ByteArrayOutputStream();
        try (var context = org.graalvm.polyglot.Context.newBuilder("php").allowAllAccess(true)
                .allowExperimentalOptions(true).option("php.Parser", "java")
                .option("compiler.FirstTierUseEconomy", "false").out(out).err(out).build()) {
            context.eval(org.graalvm.polyglot.Source.newBuilder("php", script.toFile()).build());
        }
        String expected = Files.readString(FIXTURES.resolve("serialize_truffle/serializable_nesting.stdout"))
                .replace("/fixtures/serializable_nesting.php", script.toString());
        assertEquals(expected, out.toString(StandardCharsets.UTF_8));
    }

    /**
     * unserialize() holds its allowed_classes array while a class name's __toString runs: one that clears the
     * option's variable frees nothing under the walk, and the names after it are still read. (php-src 8.5.13 walks
     * the array unheld: its output there comes from freed memory, so this pins B1's safe answer, not PHP's.)
     */
    @org.junit.jupiter.api.Test void unserializeHoldsAllowedClassesAClassNameClears() {
        assertEquals("[cleared][Other][Clearer gone][Other gone]object(Other)#2 (0) {\n}\n[Other gone]NULL\n",
                run("allowed.php", """
                <?php
                class Clearer {
                    public function __toString() {
                        global $allowed;
                        $allowed = null;
                        echo "[cleared]";
                        return 'Clearer';
                    }
                    public function __destruct() { echo "[Clearer gone]"; }
                }
                class Other {
                    public function __toString() { echo "[Other]"; return 'Other'; }
                    public function __destruct() { echo "[Other gone]"; }
                }
                $allowed = [new Clearer(), new Other()];
                $options = ['allowed_classes' => &$allowed];
                var_dump(unserialize('O:5:"Other":0:{}', $options));
                var_dump($allowed);
                """));
    }

    /** A script B1 declines: the request still shuts down cleanly. Returns the decline's message. */
    private static String serializeDeclined(String name, String source) {
        var ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Callable entry = script(ctx, name, source);
        var declined = assertThrows(B1RequestContext.Unsupported.class, () -> ctx.runScript(entry), name);
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        assertFalse(ctx.builtinState().core().holdsHandles(), name);
        return declined.getMessage();
    }

    /**
     * What B1 can't answer as PHP does it declines: a built-in class (or enum) of the reference PHP that B1 doesn't
     * define, B1's exception objects (their properties aren't php-src's), a setting php-src would parse as a
     * quantity with a warning, reading an incomplete object's property (php-src's warning), new
     * __PHP_Incomplete_Class and foreach over a property named with a mangled key (foreach unmangles it). (A
     * "Class::method" unserialize_callback_func runs since W5-7.)
     */
    @org.junit.jupiter.api.Test void serializeDeclinesWhatB1DoesNotModel() {
        String[][] cases = {
            {"builtin.php", "<?php\nunserialize('O:13:\"SplFixedArray\":0:{}');\n", "the built-in class SplFixedArray"},
            {"enum.php", "<?php\nunserialize('E:29:\"RoundingMode:HalfAwayFromZero\";');\n", "the built-in class RoundingMode"},
            {"exception.php", "<?php\nserialize([new Exception('x')]);\n", "Exception objects"},
            {"quantity.php", "<?php\nini_set('unserialize_max_depth', '1K');\n", "unserialize_max_depth"},
            {"read.php", "<?php\n$o = unserialize('O:1:\"M\":1:{s:1:\"a\";i:1;}');\necho $o->a;\n", "property of an incomplete object"},
            {"isset.php", "<?php\n$o = unserialize('O:1:\"M\":0:{}');\nvar_dump(isset($o->a));\n", "property of an incomplete object"},
            {"new.php", "<?php\n$o = new __PHP_Incomplete_Class();\n", "new __PHP_Incomplete_Class"},
            {"foreach.php", "<?php\nforeach (unserialize('O:8:\"stdClass\":1:{s:4:\"' . \"\\0*\\0b\" . '\";i:1;}') as $k => $v) echo $k;\n",
                    "foreach over a property unserialize() named with a mangled key"},
        };
        for (String[] c : cases) {
            String message = serializeDeclined(c[0], c[1]);
            assertTrue(message.contains(c[2]), c[0] + ": " + message);
        }
        // W5-7: a "Class::method" unserialize_callback_func runs; an undefined class is php-src's Error
        assertEquals("Error: Invalid callback A::load, class \"A\" not found\n", run("callback.php",
                "<?php\nini_set('unserialize_callback_func', 'A::load');\ntry { unserialize('O:1:\"M\":0:{}'); }\n"
                + "catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), \"\\n\"; }\n"));
    }

    /**
     * The serialize settings and BG(serialize)/BG(unserialize) are the request's: what Request 1 set (ini_set(),
     * an unserialize() an exception ended) isn't seen by Request 2 after restoreFrom, which starts from the seed's
     * settings; serialize() holds no handle, so a snapshot can still be taken.
     */
    @org.junit.jupiter.api.Test void serializeStateStartsOverEachRequest() {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", "<?php\nini_set('serialize_precision', '5');\n"));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable mutate = script(ctx, "mutate.php", """
                <?php
                function mutate() {
                    try {
                        unserialize('a:2:{i:0;O:8:"stdClass":0:{}i:1;O:7:"Closure":0:{}}');
                    } catch (Exception $e) {
                        echo 'caught;';
                    }
                    ini_set('serialize_precision', '-1');
                    ini_set('unserialize_max_depth', '1');
                    ini_set('unserialize_callback_func', 'loader');
                }
                mutate();
                """);
        B1Callable report = script(ctx, "report.php", """
                <?php
                echo ini_get('serialize_precision'), ' ', ini_get('unserialize_max_depth'), ' ',
                    var_export(ini_get('unserialize_callback_func'), true), ' ', serialize(1 / 3), ' ',
                    serialize(unserialize('a:1:{i:0;a:1:{i:0;i:1;}}')), ' ';
                var_export(unserialize('r:1;'));
                echo "\\n";
                """);
        for (int round = 0; round < 2; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, report);
            runEntry(ctx, mutate);
            assertFalse(ctx.builtinState().core().holdsHandles());
            ctx.freezePureData();
            runEntry(ctx, report);
        }
        ctx.restoreFrom(snapshot);
        runEntry(ctx, report);
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        String warning = "\nWarning: unserialize(): Error at offset 4 of 4 bytes in report.php on line 5\nfalse\n";
        String fresh = "5 4096 '' d:0.33333; a:1:{i:0;a:1:{i:0;i:1;}} " + warning;
        String changed = "-1 1 'loader' d:0.3333333333333333; "
                + "\nWarning: unserialize(): Maximum depth of 1 exceeded. The depth limit can be changed using the "
                + "max_depth unserialize() option or the unserialize_max_depth ini setting in report.php on line 4\n"
                + "\nWarning: unserialize(): Error at offset 14 of 24 bytes in report.php on line 4\nb:0; " + warning;
        assertEquals((fresh + "caught;" + changed).repeat(2) + fresh, out.toString(StandardCharsets.UTF_8));
    }

    // W3-3b date
    /**
     * The default timezone is the request's: what Request 1 sets with date_default_timezone_set() is gone after
     * restoreFrom (Request 2 starts from the snapshot's zone, as given: "europe/paris"); date state holds no handles,
     * so a request that formatted and parsed dates still freezes.
     */
    @org.junit.jupiter.api.Test void dateTimezoneIsEachRequestsOwn() {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", """
                <?php
                date_default_timezone_set('europe/paris');
                $seeded = date('Y-m-d H:i T', strtotime('2024-07-01 12:00'));
                """));
        assertFalse(seed.builtinState().core().holdsHandles());
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable request1 = script(ctx, "request1.php", """
                <?php
                echo date_default_timezone_get(), ' ', date('e T', 1720000000), ';';
                var_dump(date_default_timezone_set('Asia/Tokyo'));
                echo date_default_timezone_get(), ' ', date('e T H:i', 1720000000), ' ', mktime(0, 0, 0, 7, 1, 2024),
                    ' ', strtotime('2024-07-01'), ' ', idate('Z', 1720000000), "\\n";
                """);
        B1Callable request2 = script(ctx, "request2.php", """
                <?php
                echo $seeded, ' ', date_default_timezone_get(), ' ', date('e T H:i', 1720000000), ' ',
                    mktime(0, 0, 0, 7, 1, 2024), ' ', strtotime('2024-07-01'), ' ', json_encode(localtime(1720000000)),
                    "\\n";
                """);
        for (int round = 0; round < 2; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, request1);
            ctx.restoreFrom(snapshot);
            runEntry(ctx, request2);
        }
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        String one = "europe/paris europe/paris CEST;bool(true)\nAsia/Tokyo Asia/Tokyo JST 18:46 1719759600 1719759600 32400\n";
        String two = "2024-07-01 12:00 CEST europe/paris europe/paris CEST 11:46 1719784800 1719784800 "
                + "[40,46,11,3,6,124,3,184,1]\n";
        assertEquals((one + two).repeat(2), out.toString(StandardCharsets.UTF_8));
    }

    /** A fresh request's default timezone is php-cli's: UTC (date.timezone unset), whatever another request set. */
    @org.junit.jupiter.api.Test void dateDefaultTimezoneIsUtcUntilSet() {
        assertEquals("UTC UTC +00:00\nEurope/Warsaw CEST\n", run("tz.php", """
                <?php
                echo date_default_timezone_get(), ' ', date('T P', 0), "\\n";
                date_default_timezone_set('Europe/Warsaw');
                echo date_default_timezone_get(), ' ', date('T', 1720000000), "\\n";
                """));
        assertEquals("UTC\n", run("tz2.php", "<?php echo date_default_timezone_get(), \"\\n\";"));
    }

    // W3-3b files
    /** A PHP single-quoted literal of a host path (forward slashes, which java.nio takes on every platform). */
    static String phpPath(Path path) {
        return "'" + path.toString().replace('\\', '/') + "'";
    }

    /**
     * glob() with GLOB_BRACE as php_glob: a backslash protects the character after it from brace expansion (and
     * from matching), PHP 8.5.13's output. Not on Windows, where PHP's glob reads a backslash as a separator.
     */
    @org.junit.jupiter.api.Test void globBracesTakeBackslashedCharactersLiterally() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.io.File.separatorChar == '\\', "a backslash separates");
        Path dir = Files.createTempDirectory("w3b-glob");
        try {
            for (String name : List.of("{x}", "b,c", "a", "}")) {
                Files.createFile(dir.resolve(name));
            }
            String out = run("/fixtures/glob_escapes.php", "<?php\nchdir(" + phpPath(dir) + ");\n"
                    + "foreach (['\\\\{x\\\\}', '{b\\\\,c,a}', '\\\\{x}', '{\\\\}}'] as $pattern) {\n"
                    + "    echo $pattern, ': ', json_encode(glob($pattern, GLOB_BRACE)), \"\\n\";\n}\n");
            assertEquals("\\{x\\}: [\"{x}\"]\n{b\\,c,a}: [\"b,c\",\"a\"]\n\\{x}: [\"{x}\"]\n{\\}}: [\"}\"]\n", out);
        } finally {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.toList()) {
                    Files.delete(file);
                }
            }
            Files.delete(dir);
        }
    }

    /**
     * glob() of a segment that starts with an escaped dot: php_glob takes the quote off before its leading-dot test
     * (CHAR() drops M_PROTECT), so it matches the dot entries as an unescaped dot does (PHP 8.5.13's output). Not on
     * Windows, where PHP's glob reads a backslash as a separator.
     */
    @org.junit.jupiter.api.Test void globEscapedLeadingDotMatchesDotEntries() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.io.File.separatorChar == '\\', "a backslash separates");
        Path dir = Files.createTempDirectory("w3b-dot");
        try {
            Files.createDirectory(dir.resolve("sub"));
            for (String name : List.of(".hidden", "vis", "sub/.inner")) {
                Files.createFile(dir.resolve(name));
            }
            String out = run("/fixtures/glob_dot.php", "<?php\nchdir(" + phpPath(dir) + ");\n"
                    + "foreach ([chr(92) . '.*', '*/' . chr(92) . '.*', '.*', chr(92) . '.h*', chr(92) . 'v*'] as $p) {\n"
                    + "    echo $p, ': ', json_encode(glob($p)), \"\\n\";\n}\n");
            assertEquals("\\.*: [\".\",\"..\",\".hidden\"]\n*/\\.*: [\"sub\\/.\",\"sub\\/..\",\"sub\\/.inner\"]\n"
                    + ".*: [\".\",\"..\",\".hidden\"]\n\\.h*: [\".hidden\"]\n\\v*: [\"vis\"]\n", out);
        } finally {
            Files.delete(dir.resolve("sub/.inner"));
            Files.delete(dir.resolve("sub"));
            Files.delete(dir.resolve(".hidden"));
            Files.delete(dir.resolve("vis"));
            Files.delete(dir);
        }
    }

    /**
     * A file's name with a trailing separator names no file (expand_filepath's realpath fails, ENOENT, before any
     * open(2)): on Windows PHP's IS_SLASH takes a backslash as one too, so "file\" fails as "file/" does.
     */
    @org.junit.jupiter.api.Test void trailingBackslashOnWindowsIsATrailingSeparator() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar == '\\', "a backslash separates");
        Path file = Files.createTempFile("w3b-slash", ".txt");
        try {
            String path = file.toString().replace('\\', '/');
            String out = run("/fixtures/slash.php", "<?php\n$f = '" + path + "';\n"
                    + "var_dump(fopen($f . '/', 'r'), fopen($f . chr(92), 'r'), file_exists($f . chr(92)) === "
                    + "file_exists($f . '/'));\n");
            String failed = "\nWarning: fopen(" + path + "%s): Failed to open stream: No such file or directory in "
                    + "/fixtures/slash.php on line 3\n";
            assertEquals(failed.formatted("/") + failed.formatted("\\") + "bool(false)\nbool(false)\nbool(true)\n",
                    out);
        } finally {
            Files.delete(file);
        }
    }

    /**
     * fputcsv() with an exception pending (a field's __toString threw): the first throw is raised once the line is
     * written. As in PHP 8.5.13, no output handler runs while the exception is pending: the handler the array
     * field's warning goes through fails without being called (disabled, the warning passed by), so it throws
     * nothing and the field is "Array" (byte-identical to PHP 8.5.13's output).
     */
    @org.junit.jupiter.api.Test void csvFieldsKeepTheFirstThrowAndGiveUpALaterOne() {
        String out = run("/fixtures/csv2.php", """
                <?php
                class T { public function __toString(): string { throw new Exception('first'); } }
                class D {
                    public $name;
                    public function __construct($name) { $this->name = $name; }
                    public function __destruct() { echo "[{$this->name} destructed]\\n"; }
                }
                function boom($d) { throw new Exception('second'); }
                $seen = [];
                ob_start(function ($buffer) {
                    global $seen;
                    $seen[] = $buffer;
                    if (str_contains($buffer, 'Array to string')) {
                        boom(new D('handler'));
                    }
                    return $buffer;
                }, 1);
                $f = fopen('php://memory', 'w+');
                try {
                    fputcsv($f, [new T(), [1], 'c'], ',', '"', '');
                } catch (Exception $e) {
                    $caught = $e->getMessage();
                }
                ob_end_clean();
                echo "caught: $caught\\n";
                rewind($f);
                var_dump(stream_get_contents($f));
                var_dump(count($seen));
                """);
        assertEquals("\nWarning: Array to string conversion in /fixtures/csv2.php on line 20\n"
                + "caught: first\nstring(9) \",Array,c\n\"\nint(0)\n", out);
    }

    /**
     * fprintf(), vfprintf() and fputcsv() to the stream an argument's __toString closed: php-src writes to the
     * freed stream (PHP 8.5.13 crashes); the core writes nothing, fprintf returning the formatted length.
     */
    @org.junit.jupiter.api.Test void formattedWritesToAStreamClosedMeanwhileWriteNothing() {
        String out = run("/fixtures/closed.php", """
                <?php
                class C {
                    public $f;
                    public function __construct($f) { $this->f = $f; }
                    public function __toString(): string { fclose($this->f); return "obj"; }
                }
                $f = fopen('php://memory', 'w+');
                var_dump(fprintf($f, "%s-%s", 'a', new C($f)), is_resource($f));
                $t = tempnam(sys_get_temp_dir(), 'p');
                $g = fopen($t, 'w');
                var_dump(vfprintf($g, "%s|%s", ['x', new C($g)]), is_resource($g), file_get_contents($t));
                $h = fopen('php://memory', 'w+');
                var_dump(fputcsv($h, ['a', new C($h)], ',', '"', ''), is_resource($h));
                unlink($t);
                """);
        assertEquals("int(5)\nbool(false)\nint(5)\nbool(false)\nstring(0) \"\"\nbool(false)\nbool(false)\n", out);
    }

    /**
     * A memory stream written past what a Java array holds: php-src grows its string there and PHP's memory_limit
     * stops the script ("Allowed memory size ... exhausted"); B1 declines the request rather than fail the write.
     */
    @org.junit.jupiter.api.Test void memoryStreamWrittenPastAnArraysLimitDeclines() {
        var ctx = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        for (String call : List.of("fseek($m, 2147483646); fwrite($m, 'ab');", "fseek($m, 5, SEEK_END); "
                + "fseek($m, PHP_INT_MAX - 2, SEEK_END); fwrite($m, 'q');", "ftruncate($m, 3000000000);")) {
            B1Callable entry = script(ctx, "limit.php", "<?php\n$m = fopen('php://temp', 'w+');\n" + call + "\n");
            UnsupportedOperationException declined = assertThrows(UnsupportedOperationException.class,
                    () -> runEntry(ctx, entry), call);
            assertTrue(declined.getMessage().contains("PHP's memory_limit"), declined.getMessage());
        }
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
    }

    /**
     * Shutdown closes what a script left open: a locked file in a global (its flock() released, so another opener
     * can lock it and delete it), a memory stream and a directory handle.
     */
    @org.junit.jupiter.api.Test void shutdownClosesAndUnlocksTheStreamsAScriptLeftOpen() throws IOException {
        Path dir = Files.createTempDirectory("w3b-files");
        Path locked = dir.resolve("locked.txt");
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        runEntry(ctx, script(ctx, "open.php", """
                <?php
                $f = fopen(%s, 'c+');
                var_dump(flock($f, LOCK_EX), fwrite($f, 'held'));
                $m = fopen('php://memory', 'w+');
                $d = opendir(%s);
                """.formatted(phpPath(locked), phpPath(dir))));
        assertTrue(ctx.builtinState().core().holdsHandles(), "the script's streams are open");
        ctx.shutdown();
        assertFalse(ctx.builtinState().core().holdsHandles(), "shutdown closed them");
        assertEquals(0, ctx.liveDestructibleCount());
        try (var channel = java.nio.channels.FileChannel.open(locked, java.nio.file.StandardOpenOption.READ,
                java.nio.file.StandardOpenOption.WRITE); var lock = channel.tryLock()) {
            assertNotNull(lock, "shutdown released the flock()");
        }
        assertEquals("held", Files.readString(locked));
        Files.delete(locked);
        Files.delete(dir);
        assertEquals("bool(true)\nint(4)\n", out.toString(StandardCharsets.UTF_8));
    }

    /**
     * freezePureData() refuses a request holding a stream open, here a directory only DIRG(default_dir) keeps (as
     * in php-src, unset() doesn't close it), and a resource among the globals; once closedir() closed the default
     * directory and the global is gone, the snapshot is taken.
     */
    @org.junit.jupiter.api.Test void freezePureDataRefusesARequestWithAnOpenStream() {
        var ctx = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(ctx, script(ctx, "dir.php", """
                <?php
                $d = opendir('.');
                unset($d);
                """));
        assertTrue(ctx.builtinState().core().holdsHandles(), "the default directory stays open");
        var open = assertThrows(IllegalArgumentException.class, ctx::freezePureData);
        assertTrue(open.getMessage().contains("open OS or native handles"), open.getMessage());
        runEntry(ctx, script(ctx, "close.php", """
                <?php
                closedir();
                $context = stream_context_create();
                """));
        assertFalse(ctx.builtinState().core().holdsHandles(), "closedir() closed the default directory");
        var resource = assertThrows(IllegalArgumentException.class, ctx::freezePureData);
        assertTrue(resource.getMessage().contains("PhpResource"), resource.getMessage());
        runEntry(ctx, script(ctx, "unset.php", "<?php\nunset($context);\n"));
        assertNotNull(ctx.freezePureData());
        ctx.shutdown();
    }

    /**
     * Each request restored from a snapshot starts with no stream, the process's current directory and the first
     * resource ids (the default context 4, the first stream 5), whatever the request before it left open, created
     * or changed: its streams are closed by the restore.
     */
    @org.junit.jupiter.api.Test void restoreFromStartsEachRequestWithoutTheLastRequestsStreams() throws IOException {
        Path dir = Files.createTempDirectory("w3b-files").toRealPath();
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", "<?php\n$site = 'seeded';\n"));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable mutate = script(ctx, "mutate.php", """
                <?php
                $h = fopen(%s, 'w');
                flock($h, LOCK_EX);
                fwrite($h, $site);
                $c = stream_context_create();
                chdir(%s);
                """.formatted(phpPath(dir.resolve("held.txt")), phpPath(dir)));
        B1Callable report = script(ctx, "report.php", """
                <?php
                echo get_resource_id(fopen('php://memory', 'r')), ' ', getcwd(), ' ', isset($h) ? 'h' : '-', "\\n";
                """);
        String home = Path.of("").toAbsolutePath().toString().replace('\\', '/');
        for (int round = 0; round < 3; round++) {
            ctx.restoreFrom(snapshot);
            assertFalse(ctx.builtinState().core().holdsHandles(), "round " + round + " starts with no stream");
            runEntry(ctx, report);
            runEntry(ctx, mutate);
            assertTrue(ctx.builtinState().core().holdsHandles(), "round " + round + " holds its file");
            runEntry(ctx, report);
        }
        ctx.restoreFrom(snapshot);
        assertFalse(ctx.builtinState().core().holdsHandles());
        runEntry(ctx, report);
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        try (var channel = java.nio.channels.FileChannel.open(dir.resolve("held.txt"),
                java.nio.file.StandardOpenOption.WRITE); var lock = channel.tryLock()) {
            assertNotNull(lock, "the restores released the last request's flock()");
        }
        assertEquals("seeded", Files.readString(dir.resolve("held.txt")));
        Files.delete(dir.resolve("held.txt"));
        Files.delete(dir);
        String fresh = "5 " + home + " -\n";
        String changed = "8 " + dir.toString().replace('\\', '/') + " h\n";
        assertEquals((fresh + changed).repeat(3) + fresh, out.toString(StandardCharsets.UTF_8));
    }

    /**
     * A destructor that runs inside a builtin while that builtin's argument-conversion throw is pending runs as
     * without one (zend_objects_destroy_object saves and clears EG(exception) around __destruct): an output handler
     * takes its output and stays enabled, and a callback it calls runs. The expected text is PHP 8.5.13's with
     * {@code -d zend.exception_ignore_args=1} (php.ini-production's value): with the default 0 the exception's trace
     * keeps the by-reference argument's old value until the exception goes, which B1's traces don't model, so this
     * can't be a {@code w3_3b_*} fixture (those compare with the oracle's default settings).
     */
    @org.junit.jupiter.api.Test void aDestructorUnderAPendingBuiltinThrowKeepsTheOutputHandler() {
        String out = run("/fixtures/p2a.php", """
                <?php
                class A { public $s; function __construct($s) { $this->s = $s; }
                          function __destruct() { echo "A({$this->s})::destruct\\n"; } }
                class D { public $s; function __construct($s) { $this->s = $s; }
                          function __toString(): string { return $this->s; }
                          function __destruct() { throw new Exception("d"); } }
                function show($e) { $out = []; for (; $e; $e = $e->getPrevious()) $out[] = $e->getMessage(); echo "caught: ", implode(" <- ", $out), "\\n"; }
                $seen = 0;
                function h($b, $mode) { global $seen; $seen++; return strtoupper($b); }
                function u($label, $f) { global $seen; $seen = 0; ob_start('h', 1); echo "-- $label\\n";
                    try { $f(); echo "returned\\n"; } catch (Throwable $e) { show($e); }
                    echo "after\\n"; ob_end_flush(); echo "seen $seen\\n"; }
                u("str_replace", function () { $c = new A("old-count"); try { str_replace(new D("a"), "b", "aa", $c); } finally { echo "left\\n"; var_dump($c); } });
                u("preg_match", function () { $m = new A("old-m"); try { preg_match(new D("/a/"), "a", $m); } finally { echo "left\\n"; } });
                class CB { function __destruct() { echo implode(",", array_map(fn($x) => $x * 2, [1, 2])), "\\n"; } }
                u("a callback in the destructor", function () { $c = new CB; try { str_replace(new D("a"), "b", "aa", $c); } finally { echo "left\\n"; } });
                echo "end\\n";
                """);
        assertEquals("""
                -- STR_REPLACE
                A(OLD-COUNT)::DESTRUCT
                LEFT
                INT(2)
                CAUGHT: D
                AFTER
                seen 9
                -- PREG_MATCH
                A(OLD-M)::DESTRUCT
                LEFT
                CAUGHT: D
                AFTER
                seen 8
                -- A CALLBACK IN THE DESTRUCTOR
                2,4
                LEFT
                CAUGHT: D
                AFTER
                seen 9
                end
                """, out);
    }

    // W3-3b mysqli
    /**
     * The mysqli fixtures, in their own directory: offline.php needs no server; the others run against the live
     * MariaDB of tests/gate2 (gate2-mariadb, 127.0.0.1:3307, TEMPORARY tables only) and are skipped when it is not
     * reachable. Their {@code @DB_HOST@} and {@code @DB_PASSWORD@} are filled in here, from tests/gate2/db.sh.
     */
    static final Path MYSQLI = FIXTURES.resolve("mysqli");

    /** tests/gate2/db.sh's password for the wp user, or null without it. */
    static String mysqliPassword() throws IOException {
        Path script = Path.of("../tests/gate2/db.sh");
        if (!Files.exists(script)) return null;
        var matcher = java.util.regex.Pattern.compile("MARIADB_PASSWORD=(\\S+)").matcher(Files.readString(script));
        return matcher.find() ? matcher.group(1) : null;
    }

    /** A live fixture's source, its placeholders filled in; the test is skipped when gate2-mariadb is down. */
    static String mysqliLive(String source) throws IOException {
        if (!source.contains("@DB_PASSWORD@")) return source;
        String password = mysqliPassword();
        boolean reachable = false;
        if (password != null) {
            try (var socket = new java.net.Socket()) {
                socket.connect(new java.net.InetSocketAddress("127.0.0.1", 3307), 2000);
                reachable = true;
            } catch (IOException down) {
                reachable = false;
            }
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(reachable, "gate2-mariadb (127.0.0.1:3307) is not reachable");
        return source.replace("@DB_HOST@", "127.0.0.1").replace("@DB_PASSWORD@", password);
    }

    /** As {@link #run}, the output's bytes as they are (a fixture prints binary column values). */
    static String runBytes(String name, String source) {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        assertFalse(ctx.builtinState().core().holdsHandles(), name + ": shutdown closes every connection");
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    /** Every mysqli/*.php fixture, byte-identical to PHP 8.5.13 with ext/mysqli, on B1 and on Truffle PHP. */
    @TestFactory
    Stream<DynamicTest> mysqliFixturesMatchPhp() throws IOException {
        List<Path> scripts;
        try (Stream<Path> files = Files.list(MYSQLI)) {
            scripts = files.filter(p -> p.getFileName().toString().endsWith(".php")).sorted().toList();
        }
        return scripts.stream().flatMap(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            String path = "/fixtures/" + name + ".php";
            return Stream.of(DynamicTest.dynamicTest("mysqli/" + name, () -> {
                String source = mysqliLive(Files.readString(script));
                assertEquals(mysqliExpected(name), runBytes(path, source), name);
            }), DynamicTest.dynamicTest("mysqli/" + name + " (Truffle)", () -> {
                // Truffle PHP runs a file: the source with its placeholders filled in, at its own path
                String source = mysqliLive(Files.readString(script));
                Path dir = Files.createTempDirectory("mysqli-truffle");
                Path file = dir.resolve(name + ".php");
                try {
                    Files.writeString(file, source);
                    String actual = truffle(org.graalvm.polyglot.Source.newBuilder("php", file.toFile()).build(),
                            StandardCharsets.ISO_8859_1);
                    assertEquals(mysqliExpected(name).replace(path, file.toString()), actual, name);
                } finally {
                    Files.deleteIfExists(file);
                    Files.deleteIfExists(dir);
                }
            }));
        });
    }

    /** A mysqli fixture's .stdout, its bytes as they are. */
    static String mysqliExpected(String name) throws IOException {
        return new String(Files.readAllBytes(MYSQLI.resolve(name + ".stdout")), StandardCharsets.ISO_8859_1);
    }

    /**
     * mysqli_init()'s link before and after a refused connection: CR_CONNECTION_ERROR (2002) with PHP's message, a
     * warning even under MYSQLI_REPORT_OFF, a mysqli_sql_exception under MYSQLI_REPORT_STRICT; then closed.
     */
    @org.junit.jupiter.api.Test void mysqliInitLinkAndARefusedConnection() {
        String out = run("/fixtures/mysqli_lifecycle.php", """
                <?php
                $link = mysqli_init();
                mysqli_report(MYSQLI_REPORT_OFF);
                var_dump(mysqli_real_connect($link, '127.0.0.1', 'nobody', 'secret', 'none', 1), mysqli_connect_errno(), mysqli_connect_error(), $link->connect_errno);
                mysqli_report(MYSQLI_REPORT_STRICT);
                try {
                    mysqli_real_connect($link, '127.0.0.1', 'nobody', 'secret', 'none', 1);
                } catch (mysqli_sql_exception $e) {
                    echo $e->getCode(), ' ', $e->getSqlState(), ' ', $e->getMessage(), "\\n";
                }
                try {
                    mysqli_query($link, 'SELECT 1');
                } catch (Error $e) {
                    echo $e->getMessage(), "\\n";
                }
                var_dump(mysqli_close($link));
                try {
                    mysqli_close($link);
                } catch (Error $e) {
                    echo $e->getMessage(), "\\n";
                }
                """);
        assertEquals("\nWarning: mysqli_real_connect(): (HY000/2002): Connection refused in /fixtures/mysqli_lifecycle.php"
                + " on line 4\nbool(false)\nint(2002)\nstring(18) \"Connection refused\"\nint(2002)\n"
                + "2002 HY000 Connection refused\nmysqli object is not fully initialized\nbool(true)\n"
                + "mysqli object is already closed\n", out);
    }

    /**
     * mysqlnd's escaping (MysqlCharsets): backslashes before NUL, \n, \r, \, ', " and Ctrl-Z; under
     * NO_BACKSLASH_ESCAPES only quotes, doubled; a multibyte character valid in the charset is copied whole (gbk's
     * 0xBF 0x5C keeps its 0x5C), a gbk lead byte that starts none is escaped, and utf8 never treats a byte as a lead.
     */
    @org.junit.jupiter.api.Test void mysqlCharsetsEscapeAsMysqlnd() {
        var utf8 = pl.codeloom.php.core.MysqlCharsets.find("UTF8MB4");
        var gbk = pl.codeloom.php.core.MysqlCharsets.find("gbk");
        assertEquals(pl.codeloom.php.core.MysqlCharsets.Encoding.UTF8MB3, pl.codeloom.php.core.MysqlCharsets.find("utf8"));
        assertEquals(pl.codeloom.php.core.MysqlCharsets.Encoding.SINGLE_BYTE, pl.codeloom.php.core.MysqlCharsets.find("latin1"));
        assertNull(pl.codeloom.php.core.MysqlCharsets.find("nonsense"));
        java.util.function.BiFunction<pl.codeloom.php.core.MysqlCharsets.Encoding, String, String> slashes =
                (charset, s) -> new String(pl.codeloom.php.core.MysqlCharsets.escapeSlashes(charset,
                        s.getBytes(StandardCharsets.ISO_8859_1)), StandardCharsets.ISO_8859_1);
        java.util.function.BiFunction<pl.codeloom.php.core.MysqlCharsets.Encoding, String, String> quotes =
                (charset, s) -> new String(pl.codeloom.php.core.MysqlCharsets.escapeQuotes(charset,
                        s.getBytes(StandardCharsets.ISO_8859_1)), StandardCharsets.ISO_8859_1);
        String special = "a'b\"c\\d\0e\nf\rg\u001Ah";
        assertEquals("a\\'b\\\"c\\\\d\\0e\\nf\\rg\\Zh", slashes.apply(utf8, special));
        assertEquals("a''b\"c\\d\0e\nf\rg\u001Ah", quotes.apply(utf8, special));
        assertEquals("¿\\\\\\'", slashes.apply(utf8, "¿\\'"));
        assertEquals("¿\\\\'", slashes.apply(gbk, "¿\\'"));
        assertEquals("\\¿\\'", slashes.apply(gbk, "¿'"));
        assertEquals("¿\\''", quotes.apply(gbk, "¿\\'"));
        String utf8Text = new String("zażółć 😀'".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
        assertEquals(utf8Text.replace("'", "\\'"), slashes.apply(utf8, utf8Text));
    }

    /**
     * Two requests on one B1 context: what Request 1 set in mysqli's globals (the report mode, the last connection
     * error) is gone after restoreFrom, as PHP_RINIT resets them; Request 2 starts at MYSQLI_REPORT_ERROR |
     * MYSQLI_REPORT_STRICT with no connection error.
     */
    @org.junit.jupiter.api.Test void mysqliSettingsStartOverInTheNextRequest() {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", "<?php $site = 'seeded';"));
        var snapshot = seed.freezePureData();
        seed.shutdown();
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out, false);
        B1Callable one = script(ctx, "one.php", """
                <?php
                mysqli_report(MYSQLI_REPORT_OFF);
                var_dump(mysqli_connect('127.0.0.1', 'nobody', 'secret', 'none', 1), mysqli_connect_errno());
                """);
        B1Callable two = script(ctx, "two.php", """
                <?php
                var_dump(mysqli_connect_errno(), mysqli_connect_error());
                try {
                    mysqli_connect('127.0.0.1', 'nobody', 'secret', 'none', 1);
                } catch (mysqli_sql_exception $e) {
                    echo 'strict: ', $e->getCode(), "\\n";
                }
                """);
        ctx.restoreFrom(snapshot);
        runEntry(ctx, one);
        ctx.restoreFrom(snapshot);
        runEntry(ctx, two);
        ctx.shutdown();
        assertEquals("bool(false)\nint(2002)\nint(0)\nNULL\nstrict: 2002\n", out.toString(StandardCharsets.UTF_8));
    }

    /**
     * D17: an output handler (run by each write, chunk_size 1) drops the only variable holding the link while
     * mysqli_query()'s warning is written; the call holds its argument, so the query finishes on a live link, which
     * is freed (and its connection closed) once the call returns. PHP 8.5.13's output. (Not a shared fixture: Truffle
     * PHP doesn't run a chunk_size handler for a diagnostic's write.)
     */
    @org.junit.jupiter.api.Test void mysqliCallsHoldTheirLinkWhileAnOutputHandlerDropsIt() throws IOException {
        String out = runBytes("/fixtures/mysqli_d17.php", mysqliLive("""
                <?php
                function dropper($buffer) {
                    global $other;
                    if (str_contains($buffer, 'SELEC 5')) {
                        $other = null;
                    }
                    return $buffer;
                }
                $other = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);
                mysqli_report(MYSQLI_REPORT_ERROR);
                ob_start('dropper', 1);
                var_dump(mysqli_query($other, "SELEC 5"), $other);
                ob_end_flush();
                """));
        assertEquals("\nWarning: mysqli_query(): (42000/1064): You have an error in your SQL syntax; check the manual"
                + " that corresponds to your MariaDB server version for the right syntax to use near 'SELEC 5' at line 1"
                + " in /fixtures/mysqli_d17.php on line 12\nbool(false)\nNULL\n", out);
    }

    /**
     * An open connection is an OS handle a snapshot must not outlive: freezePureData() refuses while Request 1's
     * link is open, and restoreFrom() closes it (the server drops its thread) before Request 2 runs.
     */
    @org.junit.jupiter.api.Test void mysqliLinksNeverOutliveTheirRequest() throws Exception {
        String connect = mysqliLive("""
                <?php
                $db = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);
                mysqli_query($db, 'CREATE TEMPORARY TABLE leftover (id INT)');
                echo mysqli_thread_id($db);
                """);
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", "<?php $site = 'seeded';"));
        var snapshot = seed.freezePureData();
        seed.shutdown();
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        ctx.restoreFrom(snapshot);
        runEntry(ctx, script(ctx, "one.php", connect));
        long thread = Long.parseLong(out.toString(StandardCharsets.UTF_8));
        assertTrue(ctx.builtinState().core().holdsHandles(), "Request 1's link is open");
        assertThrows(IllegalArgumentException.class, ctx::freezePureData);
        ctx.restoreFrom(snapshot);
        assertFalse(ctx.builtinState().core().holdsHandles(), "restoreFrom closed Request 1's link");
        B1Callable check = script(ctx, "two.php", mysqliLive("""
                <?php
                $db = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);
                echo mysqli_fetch_row(mysqli_query($db, 'SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE ID = THREAD'))[0];
                mysqli_close($db);
                """.replace("THREAD", Long.toString(thread))));
        String alive = "1";
        for (int attempt = 0; attempt < 40 && !alive.equals("0"); attempt++) {
            if (attempt > 0) Thread.sleep(50); // the server drops a closed connection's thread asynchronously
            out.reset();
            ctx.restoreFrom(snapshot);
            runEntry(ctx, check);
            alive = out.toString(StandardCharsets.UTF_8);
        }
        assertEquals("0", alive, "the server still runs Request 1's connection");
        ctx.shutdown();
        assertFalse(ctx.builtinState().core().holdsHandles());
    }

    // W3-3b curl

    /**
     * cURL cases whose oracle needs PHP's zend.exception_ignore_args=1 (src/test/resources/b1/curl_b1, each .stdout
     * from the reference container with that flag; B1's exceptions record no arguments of an internal function's
     * frame): curl_multi_exec() chains $still_running's destructor exception onto a callback's and later
     * transfers run their callbacks again, curl_multi_close() walks its handles while a warning's output handler
     * removes one; when a "gone away" warning's output handler throws, curl_exec(), curl_multi_add_handle() and
     * curl_multi_exec() carry on (perform, add, assign) and raise it at the end, a later warning shown past the
     * failed handler; curl_multi_exec() holds the handles it verifies while a handler drops one.
     */
    @TestFactory
    Stream<DynamicTest> curlCasesMatchPhpWithoutTraceArguments() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(pl.codeloom.php.core.CurlNative.available(), "libcurl");
        Path dir = FIXTURES.resolve("curl_b1");
        List<Path> scripts;
        try (Stream<Path> files = Files.list(dir)) {
            scripts = files.filter(p -> p.getFileName().toString().endsWith(".php")).sorted().toList();
        }
        return scripts.stream().map(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            return DynamicTest.dynamicTest(name, () -> assertEquals(Files.readString(dir.resolve(name + ".stdout")),
                    run("/fixtures/" + name + ".php", Files.readString(script)), name));
        });
    }

    /**
     * The HTTP server the cURL loopback test talks to (JDK HttpServer). The oracle ran curl_loopback.php in the PHP
     * 8.5.13 container against a copy of these handlers (evidence: target/w3-3b/curl/loopback in the W3-3b worktree).
     */
    static com.sun.net.httpserver.HttpServer curlLoopbackServer(java.net.InetSocketAddress address) throws IOException {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(address, 0);
        server.createContext("/hello", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.getResponseHeaders().set("X-Test", "yes");
            curlRespond(exchange, 200, "hello world");
        });
        server.createContext("/missing", exchange -> curlRespond(exchange, 404, "missing"));
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/hello");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/echo", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String head = exchange.getRequestMethod() + "\nX-Custom: " + exchange.getRequestHeaders().getFirst("X-Custom")
                    + "\nUA: " + exchange.getRequestHeaders().getFirst("User-Agent")
                    + "\nCT: " + exchange.getRequestHeaders().getFirst("Content-Type") + "\n\n";
            byte[] start = head.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[start.length + body.length];
            System.arraycopy(start, 0, out, 0, start.length);
            System.arraycopy(body, 0, out, start.length, body.length);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static void curlRespond(com.sun.net.httpserver.HttpExchange exchange, int status, String text)
            throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /**
     * ext/curl on B1 against a loopback server: GET and POST bodies (a string, multipart with a CURLStringFile, an
     * upload through CURLOPT_READFUNCTION), RETURNTRANSFER and printed output (through an output buffer), headers in
     * and out, WRITEFUNCTION / HEADERFUNCTION / XFERINFOFUNCTION as closures and as [$obj, 'method'] whose
     * __destruct shows how long the handle keeps them, status and redirects through curl_getinfo, a callback that
     * throws (curl_exec raises it after the transfer), curl_reset from a callback, a callback that clears its own
     * option, and curl_multi over two handles: PHP 8.5.13's output. A handle left open is freed at shutdown.
     */
    @org.junit.jupiter.api.Test
    void curlTransfersOverLoopbackMatchPhp() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(pl.codeloom.php.core.CurlNative.available(), "libcurl");
        com.sun.net.httpserver.HttpServer server = curlLoopbackServer(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0));
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String source = Files.readString(FIXTURES.resolve("curl_loopback.php")).replace("__BASE__", base);
            assertEquals(Files.readString(FIXTURES.resolve("curl_loopback.stdout")),
                    run("/fixtures/curl_loopback.php", source));
        } finally {
            server.stop(0);
        }
    }

    /** An easy, multi or share handle still open makes freezePureData refuse; once all are freed it snapshots. */
    @org.junit.jupiter.api.Test
    void curlOpenHandlesRefuseSnapshot() {
        org.junit.jupiter.api.Assumptions.assumeTrue(pl.codeloom.php.core.CurlNative.available(), "libcurl");
        var ctx = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(ctx, script(ctx, "open.php", """
                <?php
                $ch = curl_init('http://127.0.0.1:1/');
                $mh = curl_multi_init();
                curl_multi_add_handle($mh, $ch);
                $sh = curl_share_init();
                """));
        assertTrue(ctx.builtinState().core().holdsHandles());
        assertThrows(IllegalArgumentException.class, ctx::freezePureData);
        runEntry(ctx, script(ctx, "easy.php", "<?php\nunset($ch, $mh);\n"));
        assertTrue(ctx.builtinState().core().holdsHandles(), "the share handle is still open");
        assertThrows(IllegalArgumentException.class, ctx::freezePureData);
        runEntry(ctx, script(ctx, "share.php", "<?php\nunset($sh);\n"));
        assertFalse(ctx.builtinState().core().holdsHandles());
        assertNotNull(ctx.freezePureData());
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
    }

    /**
     * What one request leaves of ext/curl (a handle in a global with a callback object, one in a garbage cycle, a
     * multi handle with an easy one, a handle an output handler makes during the request's end) is gone after
     * restoreFrom: the next request sees none of it and holds no handle, and curl works there.
     */
    @org.junit.jupiter.api.Test
    void curlHandlesOfOneRequestAreGoneAfterRestore() {
        org.junit.jupiter.api.Assumptions.assumeTrue(pl.codeloom.php.core.CurlNative.available(), "libcurl");
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", "<?php\n$config = 'seeded';\n"));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable leave = script(ctx, "leave.php", """
                <?php
                class Sink {
                    public function write($ch, $data) { return strlen($data); }
                    public function __destruct() { echo '[sink destructed]'; }
                }
                $ch = curl_init('http://127.0.0.1:1/');
                curl_setopt($ch, CURLOPT_WRITEFUNCTION, [new Sink(), 'write']);
                curl_setopt($ch, CURLOPT_PRIVATE, 'request one');
                $cycle = curl_init();
                curl_setopt($cycle, CURLOPT_PRIVATE, $cycle);
                unset($cycle);
                $mh = curl_multi_init();
                curl_multi_add_handle($mh, curl_init());
                ob_start(function ($buffer) { global $late; $late = curl_init(); return $buffer; });
                echo 'request one;';
                """);
        B1Callable report = script(ctx, "report.php", """
                <?php
                echo isset($ch) ? 'ch ' : 'no ch ', isset($mh) ? 'mh ' : 'no mh ', isset($late) ? 'late ' : 'no late ',
                    $config, ';';
                $probe = curl_init('nosuchscheme://x/');
                curl_setopt($probe, CURLOPT_RETURNTRANSFER, true);
                echo var_export(curl_exec($probe), true), ' ', curl_errno($probe), ';';
                """);
        for (int round = 0; round < 3; round++) {
            ctx.restoreFrom(snapshot);
            assertFalse(ctx.builtinState().core().holdsHandles(), "restoreFrom frees what the request before left");
            runEntry(ctx, report);
            runEntry(ctx, leave);
            assertTrue(ctx.builtinState().core().holdsHandles());
        }
        ctx.restoreFrom(snapshot);
        assertFalse(ctx.builtinState().core().holdsHandles());
        runEntry(ctx, report);
        ctx.shutdown();
        assertFalse(ctx.builtinState().core().holdsHandles());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        String round = "no ch no mh no late seeded;false 1;request one;[sink destructed]";
        assertEquals(round.repeat(3) + "no ch no mh no late seeded;false 1;", out.toString(StandardCharsets.UTF_8));
    }

    // W3-3b misc

    /**
     * Slice 2 fixes on Truffle PHP (src/test/resources/b1/w3_3b_truffle, each .stdout from the reference container,
     * byte-identical): http_build_query() of enum cases (chained ValueErrors placed at the call, caught and
     * uncaught), pack()'s float-to-int warning, and ext/date through the
     * prelude (a NUL in the default timezone's id or a DateTimeZone's name, the abbreviation UTC's timezone_type,
     * DateInterval's exception and format(), listIdentifiers()'s arguments).
     */
    @TestFactory
    Stream<DynamicTest> sliceTwoFixturesMatchPhpOnTruffle() throws IOException {
        Path dir = FIXTURES.resolve("w3_3b_truffle");
        List<Path> scripts;
        try (Stream<Path> files = Files.list(dir)) {
            scripts = files.filter(p -> p.getFileName().toString().endsWith(".php")).sorted().toList();
        }
        return scripts.stream().map(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            return DynamicTest.dynamicTest(name, () -> {
                Path absolute = script.toAbsolutePath();
                String expected = Files.readString(dir.resolve(name + ".stdout"))
                        .replace("/fixtures/" + name + ".php", absolute.toString());
                // an uncaught exception ends PHP with status 255 after its fatal error (which the .stdout holds)
                String actual = truffle(org.graalvm.polyglot.Source.newBuilder("php", absolute.toFile()).build());
                assertEquals(expected, actual.replaceFirst("\\[uncaught] Exit was called with exit code 255\\.$", ""),
                        name);
            });
        });
    }

    /** Runs a source on Truffle PHP (the Java parser); its output, and an uncaught error's message after it. */
    static String truffle(org.graalvm.polyglot.Source source) {
        return truffle(source, StandardCharsets.UTF_8);
    }

    /** {@link #truffle(org.graalvm.polyglot.Source)}, the output decoded with charset. */
    static String truffle(org.graalvm.polyglot.Source source, java.nio.charset.Charset charset) {
        var out = new ByteArrayOutputStream();
        try (var context = org.graalvm.polyglot.Context.newBuilder("php").allowAllAccess(true)
                .allowExperimentalOptions(true).option("php.Parser", "java")
                .option("compiler.FirstTierUseEconomy", "false").out(out).err(out).build()) {
            context.eval(source);
        } catch (org.graalvm.polyglot.PolyglotException e) {
            return out.toString(charset) + "[uncaught] " + e.getMessage();
        }
        return out.toString(charset);
    }

    /**
     * pack() of a string past what B1 allocates: php-src allocates it against memory_limit, where PHP stops the
     * script; B1 declines the request (Truffle PHP ends with a fatal error), never a raw NegativeArraySizeException
     * from the size reaching INT_MAX.
     */
    @org.junit.jupiter.api.Test void packPastWhatB1AllocatesDeclines() throws IOException {
        for (String format : List.of("a2147483647", "x2147483647", "@2147483647", "Z2147483646",
                "a67108865", "h134217730")) {
            var ctx = new B1RequestContext(java.io.OutputStream.nullOutputStream());
            B1Callable entry = script(ctx, "pack.php", "<?php\npack('" + format + "', 'x', 1);\n");
            UnsupportedOperationException declined = assertThrows(UnsupportedOperationException.class,
                    () -> runEntry(ctx, entry), format);
            assertTrue(declined.getMessage().contains("PHP's memory_limit"), declined.getMessage());
            ctx.shutdown();
            assertEquals(0, ctx.liveDestructibleCount());
        }
        assertEquals("int(67108864)\n", run("pack.php", "<?php\nvar_dump(strlen(pack('a67108864', 'x')));\n"));
        Path script = Files.createTempFile("pack-int-max", ".php");
        String truffle;
        try {
            Files.writeString(script, "<?php\necho \"before\\n\";\npack('a2147483647', 'x');\necho \"after\\n\";\n");
            truffle = truffle(org.graalvm.polyglot.Source.newBuilder("php", script.toFile()).build());
        } finally {
            Files.delete(script);
        }
        assertTrue(truffle.startsWith("before\n[uncaught] "), truffle);
        assertTrue(truffle.contains("pack() of a 2147483647-byte string"), truffle);
        assertFalse(truffle.contains("NegativeArraySize"), truffle);
    }

    /**
     * pack() with a destructor's throw pending, as php-src's EG(exception) (a '*' argument's object released at its
     * conversion when pack() holds its only reference, which B1's argument passing doesn't yet give it): pack() goes
     * on, a later throw takes the pending one as its previous, a later object isn't converted (no __toString call,
     * no Error), and the pending throw alone ends a pack() that otherwise succeeds.
     */
    @org.junit.jupiter.api.Test void packChainsAPendingDestructorThrow() {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        runEntry(ctx, script(ctx, "classes.php", """
                <?php
                class A { function __toString() { return "A2"; } function __destruct() { throw new Exception("d"); } }
                class B { function __toString() { echo "[B::__toString]"; return "B2"; } }
                $b = new B;
                $o = new stdClass;
                $arr = [1];
                """));
        pl.codeloom.php.core.PhpHost host = ctx.coreHost();
        record Case(String format, Object extra, String expected) { }
        for (Case c : List.of(new Case("A*N", null, "Type N: too few arguments <- d"),
                new Case("A*Q", null, "Type Q: too few arguments <- d"),
                new Case("A*a", null, "Type a: not enough arguments <- d"),
                new Case("A*k", null, "Type k: unknown format code <- d"),
                new Case("A*A*", "o", "d"), new Case("A*a", "b", "d"), new Case("A*h*", "b", "d"),
                new Case("A*N", 5L, "d"), new Case("A*A*N", "arr", "d"))) {
            runEntry(ctx, script(ctx, "make.php", "<?php\n$a = new A;\n"));
            Object a = B1Object.retain(ctx.globalValue("a"));
            ctx.setGlobal("a", null);
            Object extra = c.extra() instanceof String global ? B1Object.retain(ctx.globalValue(global)) : c.extra();
            Object[] values = extra == null ? new Object[] {a} : new Object[] {a, extra};
            var thrown = assertThrows(pl.codeloom.php.b1.runtime.B1Thrown.class,
                    () -> pl.codeloom.php.core.PackCore.pack(host, c.format().getBytes(StandardCharsets.ISO_8859_1),
                            values), c.format());
            StringBuilder chain = new StringBuilder();
            for (Object e = thrown.exception; e instanceof B1Object exception; e = exception.read("previous")) {
                chain.append(chain.isEmpty() ? "" : " <- ").append(exception.read("message"));
            }
            assertEquals(c.expected(), chain.toString(), c.format());
            B1Object.release(ctx, thrown.exception);
            for (Object value : values) B1Object.release(ctx, value);
        }
        // the array's conversion warns before it fails (PHP 8.5.13: the warning, then the pending "d" alone)
        assertEquals("\nWarning: Array to string conversion in Unknown on line 0\n", out.toString(StandardCharsets.UTF_8));
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
    }

    /**
     * password_hash()'s bcrypt setting is spelt with ASCII digits whatever the JVM's default locale (one whose digits
     * aren't ASCII spelt the cost in those digits before, an invalid setting).
     */
    @org.junit.jupiter.api.Test void bcryptCostIgnoresTheDefaultLocale() {
        java.util.Locale saved = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"));
            assertEquals("string(7) \"$2y$04$\"\nbool(true)\n", run("bcrypt.php", """
                    <?php
                    $h = password_hash('pw', PASSWORD_BCRYPT, ['cost' => 4]);
                    var_dump(substr($h, 0, 7), password_verify('pw', $h));
                    """));
        } finally {
            java.util.Locale.setDefault(saved);
        }
    }

    /**
     * The strings, URL, binary and scan builtins hold their arguments as php-src's frame holds them (PHP 8.5.13's
     * output): a subject whose __toString drops its variable goes once converted, an allowed-tags array or a query's
     * data that a later conversion drops lives until the call returns, a pack() '*' argument is converted in place,
     * sscanf()'s stores run the old values' destructors and go on past one that throws, and parse_str() assigns its
     * result (the old value's destructor) before its warnings.
     */
    @org.junit.jupiter.api.Test void miscBuiltinsHoldTheirArgumentsAsPhpSrcsFrameDoes() {
        assertEquals("""
                [str subject][destruct subject]"s<i>t<\\/i>"
                [tag][destruct tag]"<b>x<\\/b><i>y<\\/i><u>z<\\/u>w"
                NULL
                [prefix][destruct item 1][destruct item 2]p_0%5Bv%5D=1&k%5Bv%5D=2
                NULL
                [str star][destruct star]616200000007
                [str sized][destruct sized]61620000000007
                [old 1][old 2]int(2)
                int(5)
                int(6)
                [thrower]caught: from destructor
                int(7)
                int(8)
                int(9)
                [old result]
                Warning: parse_str(): Input variables exceeded 1000. To increase the limit change max_input_vars in php.ini. in /t/misc.php on line 52
                1000
                end
                """, run("/t/misc.php", """
                <?php
                class Subject {
                    public $name; public $text;
                    function __construct($name, $text) { $this->name = $name; $this->text = $text; }
                    function __toString(): string { global $subject; $subject = null; echo "[str {$this->name}]"; return $this->text; }
                    function __destruct() { echo "[destruct {$this->name}]"; }
                }
                class Tag {
                    function __toString(): string { global $tags; $tags = null; echo "[tag]"; return 'b'; }
                    function __destruct() { echo "[destruct tag]"; }
                }
                $subject = new Subject('subject', '<b>s</b><i>t</i>');
                echo json_encode(strip_tags($subject, '<i>')), "\\n";
                $tags = ['i', new Tag(), 'u'];
                echo json_encode(strip_tags('<b>x</b><i>y</i><u>z</u><s>w</s>', $tags)), "\\n";
                var_dump($tags);

                // http_build_query: the prefix's __toString drops the data's variable; the data lives until the call returns
                class Item { public $v; function __construct($v) { $this->v = $v; } function __destruct() { echo "[destruct item {$this->v}]"; } }
                class Prefix { function __toString(): string { global $data; $data = null; echo "[prefix]"; return 'p_'; } }
                $data = [new Item(1), 'k' => new Item(2)];
                echo http_build_query($data, new Prefix()), "\\n";
                var_dump($data);

                // pack: a '*' argument is converted in place and goes then; a sized one is converted as it is packed
                class Packed {
                    public $name;
                    function __construct($name) { $this->name = $name; }
                    function __toString(): string { global $x; $x = null; echo "[str {$this->name}]"; return "ab"; }
                    function __destruct() { echo "[destruct {$this->name}]"; }
                }
                $x = new Packed('star');
                echo bin2hex(pack("a*N", $x, 7)), "\\n";
                $x = new Packed('sized');
                echo bin2hex(pack("a3N", $x, 7)), "\\n";

                // sscanf: an old value's destructor runs as its variable is assigned; one that throws doesn't stop the scan
                class Old { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "[old {$this->n}]"; } }
                class Thrower { function __destruct() { echo "[thrower]"; throw new Exception("from destructor"); } }
                $a = new Old(1); $b = new Old(2);
                var_dump(sscanf("5 6", "%d %d", $a, $b), $a, $b);
                $a = new Thrower(); $b = 'b'; $c = 'c';
                try {
                    sscanf("7 8 9", "%d %d %d", $a, $b, $c);
                } catch (Exception $e) {
                    echo "caught: ", $e->getMessage(), "\\n";
                }
                var_dump($a, $b, $c);

                // parse_str: the old value goes when the result is assigned, before the parse's warnings
                $r = new Old('result');
                parse_str(implode('&', array_map(fn($i) => "v$i=$i", range(1, 1001))), $r);
                echo count($r), "\\n";
                echo "end\\n";
                """));
    }

    /**
     * The misc builtins keep no request state and no handle (CoreState has none of theirs): after them a snapshot
     * is still taken, and a request restored from one sees neither the previous request's variables nor any
     * changed setting (php-cli's arg_separator and max_input_vars).
     */
    @org.junit.jupiter.api.Test void miscBuiltinsLeaveNothingToTheNextRequest() {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", "<?php $config = ['site' => 'seeded'];"));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable use = script(ctx, "use.php", """
                <?php
                parse_str('a[]=1&b=2', $parsed);
                $packed = pack('N', 7);
                $hash = password_hash('pw', PASSWORD_BCRYPT, ['cost' => 4]);
                sscanf('5', '%d', $scanned);
                $config['site'] = strip_tags('<b>changed</b>');
                echo http_build_query($parsed), ' ', bin2hex($packed), ' ', password_verify('pw', $hash) ? 'ok' : 'no', ' ',
                    $scanned, ' ', json_encode(unpack('N', $packed)), ' ', parse_url('http://h/p', PHP_URL_HOST), ";";
                // by-reference arguments left references, which a snapshot doesn't take
                unset($parsed, $scanned);
                """);
        B1Callable report = script(ctx, "report.php", """
                <?php
                echo isset($parsed) ? 'parsed' : 'none', ' ', $config['site'], ' ', ini_get('arg_separator.output'), ' ',
                    ini_get('arg_separator.input'), ' ', ini_get('max_input_vars'), ' ', ini_get('max_input_nesting_level'), "\\n";
                """);
        for (int round = 0; round < 2; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, report);
            runEntry(ctx, use);
            assertFalse(ctx.builtinState().core().holdsHandles());
            assertNotNull(ctx.freezePureData(), "the misc builtins leave nothing that refuses a snapshot");
        }
        ctx.restoreFrom(snapshot);
        runEntry(ctx, report);
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        String fresh = "none seeded & & 1000 64\n";
        String used = "a%5B0%5D=1&b=2 00000007 ok 5 {\"1\":7} h;";
        assertEquals((fresh + used).repeat(2) + fresh, out.toString(StandardCharsets.UTF_8));
    }

    // W3-3b random
    /**
     * B1Snapshot: a request restored from a snapshot starts with an unseeded engine, no strtok() string, the
     * startup locales, no last error and php-cli's ini values, whatever the request before it left; seeding it again
     * reproduces the sequence. The engine and strtok() hold no OS handles, so the snapshot is not refused.
     */
    @org.junit.jupiter.api.Test void restoreFromStartsTheEngineStrtokLocalesAndLastErrorOver() {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", """
                <?php
                mt_srand(5);
                $config = ['site' => 'seeded'];
                """));
        assertFalse(seed.builtinState().core().holdsHandles(), "the engine holds no handle");
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable first = script(ctx, "first.php", """
                <?php
                mt_srand(42);
                echo mt_rand(), ' ', mt_rand(), ' ', strtok('a b c', ' '), ' ', setlocale(LC_ALL, 'C'), ' ',
                    ini_set('memory_limit', '512M'), "\\n";
                $missing = [];
                error_reporting(0);
                echo $missing['k'];
                error_reporting(E_ALL);
                """);
        B1Callable continued = script(ctx, "continued.php", """
                <?php
                echo mt_rand(), ' ', mt_rand(), ' ', mt_rand(), ' ', strtok(' '), ' ', setlocale(LC_CTYPE, 0), ' ',
                    error_get_last()['message'], "\\n";
                """);
        B1Callable second = script(ctx, "second.php", """
                <?php
                echo mt_rand(), ' ', mt_rand(), ' ', mt_rand(), "\\n";
                var_dump(error_get_last(), strtok(' '), setlocale(LC_CTYPE, 0), ini_get('memory_limit'));
                mt_srand(42);
                echo mt_rand(), ' ', mt_rand(), "\\n";
                """);
        ctx.restoreFrom(snapshot);
        runEntry(ctx, first);
        runEntry(ctx, continued);
        String[] lines = out.toString(StandardCharsets.UTF_8).split("\n");
        assertEquals("804318771 1710563033 a C 128M", lines[0]);
        assertEquals("2041643438 393923207 1571945013 b C Undefined array key \"k\"", lines[1], "one request goes on");
        String continuation = "2041643438 393923207 1571945013";

        for (int round = 0; round < 3; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, first);
            ctx.restoreFrom(snapshot);
            out.reset();
            runEntry(ctx, second);
            String text = out.toString(StandardCharsets.UTF_8);
            String drawn = text.substring(0, text.indexOf('\n'));
            assertNotEquals(continuation, drawn, "the restored request's engine is seeded anew, not continued");
            // PHP 8.5.13: mt_srand(5) then three mt_rand()s
            assertNotEquals("476726705 118498407 1869883383", drawn, "nor the snapshot's mt_srand(5)");
            assertTrue(text.contains("Warning: strtok(): Both arguments must be provided when starting tokenization"
                    + " in second.php on line 3\n"), text);
            assertTrue(text.endsWith("NULL\nbool(false)\nstring(7) \"C.UTF-8\"\nstring(4) \"128M\"\n"
                    + "804318771 1710563033\n"), text);
        }
        ctx.shutdown();
        assertFalse(ctx.builtinState().core().holdsHandles());
    }

    /**
     * Two requests on two threads, seeded alike and stepped in lockstep: each draws the same sequence as one request
     * alone (mt_rand, rand, shuffle, str_shuffle, array_rand) and tokenizes its own string; nothing crosses over.
     */
    @org.junit.jupiter.api.Test void concurrentRequestsDrawTheirOwnSequences() throws Exception {
        int rounds = 30;
        String[] seeds = new String[2];
        for (int t = 0; t < 2; t++) {
            seeds[t] = "<?php mt_srand(7); echo strtok('" + "t" + t + "a t" + t + "b ".repeat(rounds) + "', ' '), ' ';\n";
        }
        String step = """
                <?php
                $a = [1, 2, 3, 4, 5];
                shuffle($a);
                echo mt_rand(), ' ', rand(1, 6), ' ', implode('', $a), ' ', str_shuffle('abcdef'), ' ',
                    array_rand(['x' => 1, 'y' => 2, 'z' => 3]), ' ', strtok(' '), "\\n";
                """;
        String[] expected = new String[2];
        for (int t = 0; t < 2; t++) {
            var out = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(out);
            runEntry(ctx, script(ctx, "seed.php", seeds[t]));
            B1Callable each = script(ctx, "step.php", step);
            for (int round = 0; round < rounds; round++) runEntry(ctx, each);
            ctx.shutdown();
            expected[t] = out.toString(StandardCharsets.UTF_8);
        }
        assertEquals(expected[0].replace("t0", "t1"), expected[1], "seeded alike: the same draws");
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var runs = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (int t = 0; t < 2; t++) {
                String own = seeds[t];
                runs.add(workers.submit(() -> {
                    var out = new ByteArrayOutputStream();
                    var ctx = new B1RequestContext(out);
                    runEntry(ctx, script(ctx, "seed.php", own));
                    B1Callable each = script(ctx, "step.php", step);
                    for (int round = 0; round < rounds; round++) {
                        barrier.await();
                        runEntry(ctx, each);
                    }
                    ctx.shutdown();
                    return out.toString(StandardCharsets.UTF_8);
                }));
            }
            for (int t = 0; t < 2; t++) assertEquals(expected[t], runs.get(t).get(), "request " + t);
        }
    }

    /**
     * array_rand() of one key samples php-src's hash slots, holes included: B1 declines an array that lost an
     * element other than its last (or comes from a builtin that deletes from a duplicate), answers one that didn't.
     */
    @org.junit.jupiter.api.Test void arrayRandOfOneKeyDeclinesAnArrayWithHoles() {
        // PHP 8.5.13: mt_srand(42); array_rand(['a' => 1, 'b' => 2, 'c' => 3, 'd' => 4]) is "c"; popping the tail
        // leaves no hole, and sort() closes them
        assertEquals("c", run("rand.php", """
                <?php
                mt_srand(42);
                $a = ['a' => 1, 'b' => 2, 'c' => 3, 'd' => 4, 'e' => 5];
                array_pop($a);
                echo array_rand($a);
                """));
        String sorted = run("sorted.php", """
                <?php
                $a = [5, 1, 3];
                unset($a[0]);
                sort($a);
                echo array_rand($a);
                """);
        assertTrue(sorted.equals("0") || sorted.equals("1"), sorted);
        for (String holes : new String[] {"$a = [1, 2, 3]; unset($a[0]);", "$a = ['x' => 1, 'y' => 2]; array_shift($a);",
                "$a = array_intersect([1, 2, 3], [1, 3]);", "$a = array_unique([1, 1, 2], SORT_REGULAR);",
                "$a = array_udiff([1, 2, 3], [2], fn($x, $y) => $x - $y);", "$x = [1, 2, 3]; unset($x[1]); $a = $x;"}) {
            var ex = assertThrows(RuntimeException.class, () -> run("holes.php", "<?php " + holes + " array_rand($a);"),
                    holes);
            assertTrue(ex.getMessage().contains("array_rand() of an array that lost elements"), holes + ": " + ex);
        }
    }

    /**
     * RandomCore's "Failed to generate an acceptable random number" is a Random\BrokenRandomEngineError, a
     * Random\RandomError (and an Error), as php-src's class hierarchy has it.
     */
    @org.junit.jupiter.api.Test void brokenRandomEngineErrorIsARandomError() {
        var ctx = new B1RequestContext(new ByteArrayOutputStream());
        RuntimeException error = ctx.coreHost().error("Random\\BrokenRandomEngineError", "broken");
        assertTrue(pl.codeloom.php.b1.runtime.B1Thrown.matches(error, "random\\brokenrandomengineerror"));
        assertTrue(pl.codeloom.php.b1.runtime.B1Thrown.matches(error, "random\\randomerror"));
        assertTrue(pl.codeloom.php.b1.runtime.B1Thrown.matches(error, "error"));
        assertTrue(pl.codeloom.php.b1.runtime.B1Thrown.matches(error, "throwable"));
        assertFalse(pl.codeloom.php.b1.runtime.B1Thrown.matches(error, "exception"));
        assertFalse(pl.codeloom.php.b1.runtime.B1Thrown.matches(
                ctx.coreHost().error("Random\\RandomError", "x"), "random\\brokenrandomengineerror"));
        ctx.shutdown();
    }

    /** error_clear_last() and restoreFrom keep nothing of the last error, its type, file and line included. */
    @org.junit.jupiter.api.Test void errorClearLastForgetsTheWholeError() throws ReflectiveOperationException {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", "<?php\n"));
        var snapshot = seed.freezePureData();
        seed.shutdown();
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable warn = script(ctx, "clear.php", """
                <?php
                $missing = [];
                error_reporting(0);
                echo $missing['k'];
                error_reporting(E_ALL);
                var_dump(error_get_last()['line']);
                """);
        runEntry(ctx, warn);
        runEntry(ctx, script(ctx, "clear2.php", "<?php\nerror_clear_last();\nvar_dump(error_get_last());\n"));
        assertEquals("int(4)\nNULL\n", out.toString(StandardCharsets.UTF_8));
        assertLastErrorForgotten(ctx);
        runEntry(ctx, warn);
        assertEquals("int(4)\nNULL\nint(4)\n", out.toString(StandardCharsets.UTF_8));
        ctx.restoreFrom(snapshot);
        assertLastErrorForgotten(ctx);
        runEntry(ctx, script(ctx, "after.php", "<?php\nvar_dump(error_get_last());\n"));
        assertEquals("int(4)\nNULL\nint(4)\nNULL\n", out.toString(StandardCharsets.UTF_8));
        ctx.shutdown();
    }

    /** All four last-error fields are empty: the type, message, file and line. */
    private static void assertLastErrorForgotten(B1RequestContext ctx) throws ReflectiveOperationException {
        var state = ctx.builtinState();
        for (String field : List.of("lastErrorLevel", "lastErrorMessage", "lastErrorFile")) {
            var f = state.getClass().getDeclaredField(field);
            f.setAccessible(true);
            assertNull(f.get(state), field);
        }
        var line = state.getClass().getDeclaredField("lastErrorLine");
        line.setAccessible(true);
        assertEquals(0L, line.getLong(state));
    }

    /** ext/random is modeled now: PHP 8.5.13 answers extension_loaded('random') and phpversion('random') so. */
    @org.junit.jupiter.api.Test void randomIsALoadedExtension() {
        assertEquals("bool(true)\nbool(true)\n", run("ext.php",
                "<?php var_dump(extension_loaded('random'), phpversion('random') === PHP_VERSION);"));
    }


}
