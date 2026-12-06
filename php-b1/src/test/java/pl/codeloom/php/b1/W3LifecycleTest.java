package pl.codeloom.php.b1;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W3-4b: the language lifecycle on B1. The fixtures (src/test/resources/b1/w3_4b_*.php) print PHP 8.5.13's
 * output byte for byte (their .stdout comes from the reference container): namespaces, superglobals and $GLOBALS,
 * nested and conditional declarations, list() destructuring, arrow functions' implicit captures, @ and the user
 * error handler, function- and method-scoped include/require, exit and die with shutdown functions, constants in
 * default values, and print. Gate 1's WordPress kernels give PHP's checksums on B1.
 */
class W3LifecycleTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    /** Runs a fixture at B1's language level under the reference container's path, as verify-b1-standalone does:
     * its output (a compile fatal's diagnostic included), whether it ended in a fatal error, and its exit status. */
    private static String run(String name, boolean[] fatal, int[] status) throws IOException {
        return run(name, fatal, status, 7500);
    }

    private static String run(String name, boolean[] fatal, int[] status, int budget) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        String logical = "/fixtures/" + name + ".php";
        // included files sit next to the fixture: /fixtures names the fixture directory
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        ctx.setArgv(logical, List.of());
        try {
            var unit = PhpIrLowerer.lowerB1File(logical, source, f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
            fatal[0] = ctx.endedUncaught();
            status[0] = ctx.exitStatus();
        } catch (PhpCompileFatal compileFatal) {
            out.write(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
            fatal[0] = true;
            status[0] = 255;
            return out.toString(StandardCharsets.UTF_8);
        }
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static boolean fatalFixture(String name) {
        return name.startsWith("w3_4b_fatal_") || name.startsWith("w3_4b_r1_fatal_") || name.startsWith("w3_4b_r2_fatal_");
    }

    private static void fixture(String name) throws IOException { fixture(name, fatalFixture(name) ? 255 : 0); }

    private static void fixture(String name, int exitStatus) throws IOException {
        boolean[] fatal = new boolean[1];
        int[] status = new int[1];
        assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run(name, fatal, status), name);
        assertEquals(fatalFixture(name), fatal[0], name + ": ends in a fatal error");
        assertEquals(exitStatus, status[0], name + ": exit status");
    }

    // ---------------------------------------------------------------- fixtures (byte-identical to PHP 8.5.13)

    /** namespace; with use, use function, use const and group use; fallback of unqualified functions and constants. */
    @Test void namespacesMatchPhp() throws IOException { fixture("w3_4b_namespaces"); }
    /** Braced namespace blocks, including the global block, and constants declared in them. */
    @Test void bracedNamespacesMatchPhp() throws IOException { fixture("w3_4b_namespaces_braced"); }
    /** $GLOBALS reads, writes, compound writes, isset/unset and references; the superglobals in every scope; $argv. */
    @Test void superglobalsMatchPhp() throws IOException { fixture("w3_4b_superglobals"); }
    /** Functions and classes declared inside functions and conditions bind when their statement runs. */
    @Test void nestedDeclarationsMatchPhp() throws IOException { fixture("w3_4b_nested"); }
    /** list() and [] destructuring: keys, skips, nesting, references to elements, ArrayAccess, foreach targets. */
    @Test void destructuringMatchesPhp() throws IOException { fixture("w3_4b_destructure"); }
    /** fn() => captures the variables it uses by value when it is created. */
    @Test void arrowFunctionsMatchPhp() throws IOException { fixture("w3_4b_arrow"); }
    /** @ silences diagnostics (not fatal errors), restores error_reporting, and unwinds with exceptions. */
    @Test void silenceMatchesPhp() throws IOException { fixture("w3_4b_silence"); }
    /** Each fiber has its own @ operators and error_reporting; a new fiber starts from the INI level. */
    @Test void silenceIsPerFiber() throws IOException { fixture("w3_4b_silence_fiber"); }
    /** set_error_handler/restore_error_handler, trigger_error/user_error, ErrorException, handler return values. */
    @Test void errorHandlersMatchPhp() throws IOException { fixture("w3_4b_error_handler"); }
    /** include/require share a function's variables, a method's $this and class; *_once; missing files. */
    @Test void scopedIncludeMatchesPhp() throws IOException { fixture("w3_4b_include"); }
    /** exit skips catch and finally blocks; shutdown functions, then destructors, still run. */
    @Test void exitMatchesPhp() throws IOException { fixture("w3_4b_exit"); }
    /** exit(int) ends the script with that status. */
    @Test void exitStatusMatchesPhp() throws IOException { fixture("w3_4b_exit_code", 3); }
    /** const declarations, constants in default values, print, xor, computed case labels, closure statics. */
    @Test void constantsPrintAndMiscMatchPhp() throws IOException { fixture("w3_4b_misc"); }

    @Test void lifecycleFatalsMatchPhp() throws IOException {
        for (String name : new String[]{"redeclare", "user_error", "list_mix"}) fixture("w3_4b_fatal_" + name);
    }

    @Test void auditRoundOneFixturesMatchPhp() throws IOException {
        for (String name : List.of("silence", "typed_use", "destructure", "diagnostic", "superglobals", "include", "error_exception", "handler_destructure", "diagnostic_opcodes"))
            fixture("w3_4b_r1_" + name);
        fixture("w3_4b_r1_exit_destructor", 16);
        fixture("w3_4b_r1_exit_buffer", 32);
        fixture("w3_4b_r1_exit_nested_buffer", 28);
        fixture("w3_4b_r1_exit_shutdown_buffer", 29);
        fixture("w3_4b_r1_exit_generator", 23);
        fixture("w3_4b_r1_exit_static", 24);
        fixture("w3_4b_r1_exit_cycle", 25);
        fixture("w3_4b_r1_exit_handler", 26);
        fixture("w3_4b_r1_exit_stops_phase", 27);
        fixture("w3_4b_r1_exit_null", 0);
        for (String name : List.of("redeclare", "shutdown", "silence", "namespace", "class")) fixture("w3_4b_r1_fatal_" + name);
    }

    @Test void restoreDropsRuntimeDeclarationsAndLifecycleState() {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var image = ctx.freezePureData();
        B1Callable declarations = script(ctx, "declarations.php", """
                <?php
                function outer() { function inner() { return 'inner '; } }
                function mk() { class Made {} return new Made; }
                outer(); echo inner(), get_class(mk()), ' ';
                if (true) { class Cond {} } echo get_class(new Cond), ' ';
                if (!function_exists('cf')) { function cf() { return 'cf '; } echo 'declared '; }
                echo cf();
                """);
        for (int round = 0; round < 3; round++) {
            ctx.restoreFrom(image);
            runEntry(ctx, declarations);
        }
        assertEquals("inner Made Cond declared cf ".repeat(3), out.toString(StandardCharsets.UTF_8));
        B1Callable lifecycle = script(ctx, "lifecycle.php", """
                <?php
                set_error_handler(function () { throw new Exception('handler'); });
                register_shutdown_function(function () { echo 'shutdown '; });
                @exit(3);
                """);
        ctx.runCliScript(lifecycle);
        assertEquals(3, ctx.exitStatus());
        ctx.restoreFrom(image);
        assertEquals(0, ctx.exitStatus());
        assertFalse(ctx.endedUncaught());
        B1Callable clean = script(ctx, "clean.php", "<?php echo error_reporting(), ' '; var_dump(set_error_handler(null));");
        runEntry(ctx, clean);
        assertTrue(out.toString(StandardCharsets.UTF_8).endsWith("shutdown 30719 NULL\n"));
        B1Callable fatal = script(ctx, "fatal.php", "<?php throw new Exception('fatal');");
        ctx.runCliScript(fatal);
        assertTrue(ctx.endedUncaught());
        ctx.restoreFrom(image);
        assertEquals(0, ctx.exitStatus());
        assertFalse(ctx.endedUncaught());
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
    }

    @Test void restoreConsumesShutdownDestructorExit() {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var image = ctx.freezePureData();
        B1Callable entry = script(ctx, "shutdown-exit.php", """
                <?php class ExitAtEnd { function __destruct() { echo 'exit '; exit(19); } }
                $x = new ExitAtEnd;
                """);
        for (int round = 0; round < 3; round++) {
            runEntry(ctx, entry);
            assertDoesNotThrow(() -> ctx.restoreFrom(image));
            assertEquals(0, ctx.exitStatus());
            assertFalse(ctx.endedUncaught());
            assertEquals(0, ctx.liveDestructibleCount());
        }
        ctx.shutdown();
        assertEquals("exit exit exit ", out.toString(StandardCharsets.UTF_8));
    }

    @Test void auditRoundTwoFixturesMatchPhpWithFastSlotsAndOutlining() throws IOException {
        for (String probe : List.of("diagnostic", "silence", "compound", "compound_edges", "constants", "empty_once")) {
            String name = "w3_4b_r2_" + probe;
            for (int budget : new int[]{7500, 220}) {
                boolean[] fatal = new boolean[1];
                int[] status = new int[1];
                assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run(name, fatal, status, budget), name + " budget " + budget);
                assertFalse(fatal[0], name);
                assertEquals(0, status[0], name);
            }
        }
        fixture("w3_4b_r2_fatal_exit", 90);
        fixture("w3_4b_r2_fatal_use_function");
        fixture("w3_4b_r2_fatal_use_const");
    }

    @Test void readWritePropertyDiagnosticsMatchPhp() throws IOException {
        roundThreeFixture("property_rw", false, 0);
    }

    @Test void assignmentDiagnosticBoundariesMatchPhp() throws IOException {
        roundThreeFixture("assignments", false, 0);
    }

    @Test void errorExceptionPreviousMatchesPhp() throws IOException {
        roundThreeFixture("previous", false, 0);
    }

    @Test void exitWithoutStatusResetsEarlierStatusLikePhp() throws IOException {
        for (String probe : List.of("exit_bare", "exit_call", "exit_die")) roundThreeFixture(probe, false, 0);
        roundThreeFixture("exit_string", false, 3);
        roundThreeFixture("exit_uncaught", true, 0);
    }

    private static void roundThreeFixture(String probe, boolean expectedFatal, int expectedStatus) throws IOException {
        String name = "w3_4b_r3_" + probe;
        for (int budget : new int[]{7500, 220}) {
            boolean[] fatal = new boolean[1];
            int[] status = new int[1];
            assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run(name, fatal, status, budget), name + " budget " + budget);
            assertEquals(expectedFatal, fatal[0], name);
            assertEquals(expectedStatus, status[0], name);
        }
    }

    @Test void restoreClearsFunctionDiagnosticExceptions() {
        for (int budget : new int[]{7500, 220}) {
            var out = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(out);
            var image = ctx.freezePureData();
            String source = """
                    <?php
                    set_error_handler(function ($n, $s) { throw new ErrorException($s); });
                    function assignment($key) { $out = []; $out[$key] = $missing; echo 'swallowed '; }
                    try { assignment('k'); } catch (ErrorException $e) { echo $e->getMessage(), ' '; }
                    """;
            var unit = PhpIrLowerer.lowerB1File("diagnostic-request.php", source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
            B1Callable first = B1Compiler.compileB1(unit, ctx, budget).entry();
            B1Callable clean = script(ctx, "clean-diagnostic.php", "<?php echo 'clean '; var_dump(set_error_handler(null));");
            for (int round = 0; round < 3; round++) {
                ctx.restoreFrom(image);
                runEntry(ctx, first);
                ctx.restoreFrom(image);
                runEntry(ctx, clean);
            }
            ctx.shutdown();
            assertEquals("Undefined variable $missing clean NULL\n".repeat(3), out.toString(StandardCharsets.UTF_8));
            assertEquals(0, ctx.liveDestructibleCount());
            assertEquals(0, ctx.gcRootCount());
        }
    }

    @Test void restoreDropsIncludeDeclaredFunctionsAndClasses() throws IOException {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        B1Callable entry = script(ctx, "/fixtures/include-request.php", """
                <?php
                var_dump(function_exists('included_r2'), class_exists('IncludedR2', false));
                include __DIR__ . '/w3_4b_include/r2_declarations.php';
                echo included_r2(), ' ', (new IncludedR2)->value(), "\n";
                """);
        var image = ctx.freezePureData();
        for (int round = 0; round < 3; round++) {
            ctx.restoreFrom(image);
            runEntry(ctx, entry);
        }
        ctx.shutdown();
        assertEquals("bool(false)\nbool(false)\nfunction class\n".repeat(3), out.toString(StandardCharsets.UTF_8));
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
    }

    /** W5-3 Neon review F-1: unqualified namespace fallback must not poison qualified calls or FCCs on the same symbol. */
    @Test void qualifiedCallDoesNotReuseUnqualifiedFallbackCache() {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable entry = script(ctx, "ns-fallback-cache.php", """
                <?php
                namespace Ns {
                    function callUnqualified() { return strlen("abc"); }
                    function callQualified() { return \\Ns\\strlen("abc"); }
                    function callableUnqualified() { $f = strlen(...); return $f("abcd"); }
                    function callableQualified() { $f = \\Ns\\strlen(...); return $f("abcd"); }
                    function callUserUnq() { return myGlobalFn("a"); }
                    function callUserQual() { return \\Ns\\myGlobalFn("a"); }
                }
                namespace {
                    function myGlobalFn($x) { return "global:$x"; }
                    echo "1: " . Ns\\callUnqualified() . "\\n";
                    try { echo "2: " . Ns\\callQualified() . "\\n"; }
                    catch (\\Error $e) { echo "2-ERR: " . $e->getMessage() . "\\n"; }
                    echo "3: " . Ns\\callableUnqualified() . "\\n";
                    try { echo "4: " . Ns\\callableQualified() . "\\n"; }
                    catch (\\Error $e) { echo "4-ERR: " . $e->getMessage() . "\\n"; }
                    echo "5: " . Ns\\callUserUnq() . "\\n";
                    try { echo "6: " . Ns\\callUserQual() . "\\n"; }
                    catch (\\Error $e) { echo "6-ERR: " . $e->getMessage() . "\\n"; }
                }
                """);
        runEntry(ctx, entry);
        ctx.shutdown();
        assertEquals("1: 3\n2-ERR: Call to undefined function Ns\\strlen()\n"
                + "3: 4\n4-ERR: Call to undefined function Ns\\strlen()\n"
                + "5: global:a\n6-ERR: Call to undefined function Ns\\myGlobalFn()\n",
                out.toString(StandardCharsets.UTF_8));
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
    }

    // ---------------------------------------------------------------- Gate 1

    /** PHP 8.5.13's checksum of each kernel's result (bench/gate1/run.php all N, the reference container). */
    private static final Map<String, String> GATE1 = Map.of(
            "hooks", "393035:a61726cd", "escape", "687025:64cc11d8", "slugs", "342292:41bc276a",
            "wpautop", "190314:7db2906e", "wptexturize", "451307:a8052397", "blocks", "1132165:22ba6ece",
            "kses", "451326:1285e0d1");

    /** Gate 1's seven WordPress kernels run on B1 (run.php with its error handler, requires and closures) and give
     * PHP's results in every iteration; no destructible or GC root survives the request. */
    @Test void gate1KernelsGivePhpResults() throws IOException {
        Path driver = Path.of("../bench/gate1/run.php");
        Assumptions.assumeTrue(Files.exists(Path.of("../bench/gate1/corpus.php"))
                        && Files.exists(Path.of("../bench/gate1/wordpress/wp-includes/plugin.php")),
                "Gate 1's WordPress files and corpus are not fetched (bench/gate1/fetch.sh)");
        String real = driver.toRealPath().toString();
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        ctx.markIncluded(real);
        ctx.setArgv(real, List.of("all", "2"));
        var unit = PhpIrLowerer.lowerB1File(real, Files.readAllBytes(driver), f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertFalse(ctx.endedUncaught());
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        var expected = new StringBuilder();
        for (String kernel : List.of("hooks", "escape", "slugs", "wpautop", "wptexturize", "blocks", "kses"))
            for (int i = 1; i <= 2; i++) expected.append(kernel).append(' ').append(i).append(' ').append(GATE1.get(kernel)).append('\n');
        // "kernel iteration nanoseconds checksum": the timing column differs from run to run
        var actual = new StringBuilder();
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n", -1)) {
            if (line.isEmpty()) continue;
            String[] fields = line.split(" ");
            assertEquals(4, fields.length, "unexpected output: " + line);
            actual.append(fields[0]).append(' ').append(fields[1]).append(' ').append(fields[3]).append('\n');
        }
        assertEquals(expected.toString(), actual.toString());
    }

    // ---------------------------------------------------------------- request data

    private static B1Callable script(B1RequestContext ctx, String name, String source) {
        return B1Compiler.compileB1(PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8),
                f -> false, c -> false), ctx, 7500).entry();
    }

    private static void runEntry(B1RequestContext ctx, B1Callable entry) {
        B1Object.release(ctx, entry.invoke0(ctx, null));
    }

    /**
     * The superglobals and $GLOBALS are a request's data: a frozen image keeps what the seed request put in them,
     * every restored request starts from it whatever the previous one wrote (in any scope), and two contexts
     * restored from one image never see each other's writes.
     */
    @Test void superglobalsAreRequestData() {
        String seedSource = """
                <?php
                $_GET['seed'] = 'from seed';
                function seedServer() { $_SERVER['custom'] = 'x'; $GLOBALS['config'] = ['debug' => true]; }
                seedServer();
                """;
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        seed.setArgv("seed.php", List.of());
        runEntry(seed, script(seed, "seed.php", seedSource));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        String reportSource = """
                <?php
                function report() {
                    echo json_encode($_GET), json_encode($_POST), json_encode($GLOBALS['config']),
                        var_export(isset($GLOBALS['added']), true), $_SERVER['custom'] ?? '-', ';';
                }
                report();
                """;
        String mutateSource = """
                <?php
                $_GET['seed'] .= '+mutated';
                $_POST['new'] = 1;
                function mutate() { $_GET['fn'] = 2; $GLOBALS['config']['debug'] = false; unset($_SERVER['custom']); }
                mutate();
                $added = true;
                """;
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var otherOut = new ByteArrayOutputStream();
        var other = new B1RequestContext(otherOut);
        B1Callable report = script(ctx, "report.php", reportSource);
        B1Callable mutate = script(ctx, "mutate.php", mutateSource);
        B1Callable otherReport = script(other, "report.php", reportSource);
        for (int round = 0; round < 2; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, report);
            runEntry(ctx, mutate);
            runEntry(ctx, report);
        }
        other.restoreFrom(snapshot);
        runEntry(other, otherReport);
        ctx.restoreFrom(snapshot);
        runEntry(ctx, report);
        ctx.shutdown();
        other.shutdown();

        String fresh = "{\"seed\":\"from seed\"}[]{\"debug\":true}falsex;";
        String mutated = "{\"seed\":\"from seed+mutated\",\"fn\":2}{\"new\":1}{\"debug\":false}true-;";
        assertEquals((fresh + mutated).repeat(2) + fresh, out.toString(StandardCharsets.UTF_8));
        assertEquals(fresh, otherOut.toString(StandardCharsets.UTF_8), "the other context saw none of the writes");
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, other.liveDestructibleCount());
    }
}
