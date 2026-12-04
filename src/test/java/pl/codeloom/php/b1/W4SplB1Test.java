package pl.codeloom.php.b1;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * End-to-end B1 runtime tests for W4-SPL: PHP 8.5.13 oracle fixtures at budgets 7500 and 220, plus three
 * snapshot-restored requests per JVM asserting byte-for-byte parity, 0 live destructibles and 0 GC roots.
 */
class W4SplB1Test {
    private static final Path SPL_FIXTURES = Path.of("src/test/resources/b1/spl");
    private static final int[] BUDGETS = {7500, 220};

    private static String run(String name, String source, int budget) {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runScript(B1Compiler.compileB1(unit, ctx, budget).entry());
        assertClean(ctx, name + " (budget=" + budget + ")");
        return out.toString(StandardCharsets.UTF_8);
    }

    private static B1Callable compile(B1RequestContext ctx, String name, String source, int budget) {
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        return B1Compiler.compileB1(unit, ctx, budget).entry();
    }

    private static void runEntry(B1RequestContext ctx, B1Callable entry) {
        B1Object.release(ctx, entry.invoke0(ctx, null));
    }

    private static void assertClean(B1RequestContext ctx, String label) {
        assertEquals(0, ctx.liveDestructibleCount(), label + ": live destructibles");
        assertEquals(0, ctx.gcRootCount(), label + ": GC roots");
        assertFalse(ctx.builtinState().core().holdsNative(), label + ": holdsNative");
        assertFalse(ctx.builtinState().core().holdsHandles(), label + ": holdsHandles");
    }

    private static List<Path> fixtureScripts() throws IOException {
        List<Path> scripts;
        try (Stream<Path> files = Files.list(SPL_FIXTURES)) {
            scripts = files.filter(p -> p.getFileName().toString().matches("w4_spl_.*\\.php")).sorted().toList();
        }
        assertFalse(scripts.isEmpty(), "expected w4_spl_*.php fixtures");
        return scripts;
    }

    /** Every w4_spl_*.php oracle fixture matches PHP 8.5.13 byte-for-byte at BOTH budgets 7500 and 220. */
    @TestFactory
    Stream<DynamicTest> oracleFixturesMatchPhpAt7500And220() throws IOException {
        return fixtureScripts().stream().flatMap(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            return Stream.of(7500, 220).map(budget -> DynamicTest.dynamicTest(name + " [budget=" + budget + "]", () -> {
                String source = Files.readString(script, StandardCharsets.UTF_8);
                String expected = Files.readString(SPL_FIXTURES.resolve(name + ".stdout"), StandardCharsets.UTF_8);
                assertEquals(expected, run("/fixtures/" + name + ".php", source, budget), name);
            }));
        });
    }

    /**
     * Every w4_spl_*.php oracle fixture matches PHP 8.5.13 byte-for-byte across 3 snapshot-restored requests on ONE
     * context at BOTH budgets 7500 and 220, tearing down to 0 live destructibles and 0 GC roots after every restore.
     */
    @TestFactory
    Stream<DynamicTest> oracleFixturesMatchPhpAcrossThreeSnapshotRestoresAt7500And220() throws IOException {
        return fixtureScripts().stream().flatMap(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            return Stream.of(7500, 220).map(budget -> DynamicTest.dynamicTest(name + " [3x-snap budget=" + budget + "]", () -> {
                String source = Files.readString(script, StandardCharsets.UTF_8);
                String expected = Files.readString(SPL_FIXTURES.resolve(name + ".stdout"), StandardCharsets.UTF_8);

                var seedOut = new ByteArrayOutputStream();
                var seed = new B1RequestContext(seedOut);
                var cache = new B1CodeCache();
                seed.shareCode(cache);
                runEntry(seed, compile(seed, "seed.php", "<?php $seedReady = true;", budget));
                var snapshot = seed.freezePureData();
                seed.shutdown();
                assertClean(seed, name + " seed (budget=" + budget + ")");

                var reqOut = new ByteArrayOutputStream();
                var ctx = new B1RequestContext(reqOut);
                ctx.shareCode(cache);
                var entry = compile(ctx, "/fixtures/" + name + ".php", source, budget);

                for (int i = 0; i < 3; i++) {
                    ctx.restoreFrom(snapshot);
                    assertClean(ctx, name + " pre-req#" + i + " (budget=" + budget + ")");
                    reqOut.reset();
                    runEntry(ctx, entry);
                    // Next restoreFrom triggers endRequest() teardown & request-end destructors for request i.
                    ctx.restoreFrom(snapshot);
                    assertClean(ctx, name + " post-req#" + i + " (budget=" + budget + ")");
                    assertEquals(expected, reqOut.toString(StandardCharsets.UTF_8),
                            name + " req#" + i + " (budget=" + budget + ")");
                }
                ctx.shutdown();
                assertClean(ctx, name + " shutdown (budget=" + budget + ")");
            }));
        });
    }

    /**
     * 3 snapshot-restored requests at budgets 7500 and 220: ArrayObject cycles, object storage and stacks are
     * isolated, and restore frees the destructible held by the graph.
     */
    @Test
    void threeSnapshotRestoredRequestsIsolateSplAndLeakZeroDestructibles() {
        for (int budget : BUDGETS) {
            var out = new ByteArrayOutputStream();
            var seed = new B1RequestContext(out);
            var cache = new B1CodeCache();
            seed.shareCode(cache);
            runEntry(seed, compile(seed, "seed.php", "<?php $seedReady = true;", budget));
            var snapshot = seed.freezePureData();
            seed.shutdown();
            assertClean(seed, "seed budget=" + budget);

            var reqOut = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(reqOut);
            ctx.shareCode(cache);

            var req1 = compile(ctx, "req1.php", """
                    <?php
                    class Boom {
                        public function __destruct() { echo "[freed]"; }
                    }
                    $o = new ArrayObject();
                    $o[] = new Boom();
                    $o['self'] = $o;
                    $s = new SplObjectStorage();
                    $s[$o] = $o;
                    echo "r1|";
                    """, budget);
            var req2 = compile(ctx, "req2.php", """
                    <?php
                    $left = isset($o) ? 1 : 0;
                    $stack = new SplStack();
                    $stack->push(7);
                    echo "r2:left=" . $left . ",top=" . $stack->top() . "|";
                    """, budget);
            var req3 = compile(ctx, "req3.php", """
                    <?php
                    $info = new SplFileInfo('no-such-spl-file-xyz');
                    echo "r3:" . (int)$info->isFile() . "," . $info->getFilename() . "|";
                    """, budget);

            ctx.restoreFrom(snapshot);
            runEntry(ctx, req1);
            assertEquals(1, ctx.liveDestructibleCount(), "boom alive during req1");

            ctx.restoreFrom(snapshot);
            assertEquals(0, ctx.liveDestructibleCount(), "req1 freed on restoreFrom (budget=" + budget + ")");
            assertEquals(0, ctx.gcRootCount(), "req1 GC roots");
            runEntry(ctx, req2);

            ctx.restoreFrom(snapshot);
            assertEquals(0, ctx.liveDestructibleCount(), "req2 0 live destructibles");
            assertEquals(0, ctx.gcRootCount(), "req2 GC roots");
            runEntry(ctx, req3);

            ctx.shutdown();
            assertClean(ctx, "after 3 requests budget=" + budget);
            assertEquals("r1|[freed]r2:left=0,top=7|r3:0,no-such-spl-file-xyz|",
                    reqOut.toString(StandardCharsets.UTF_8), "budget=" + budget);
        }
    }
}
