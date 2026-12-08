package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Frame;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Targeted edge-case tests for exp011 (lean B1Frame hot paths: releaseOwned/unwindOwned,
 * bindFast0..3/callerBusy/take, leave0..6/popFast/finishFast/retire, enterFast pool growth,
 * hasDiagnostic fast flag, and expanded boxLong cache + LM1/L2/L3 literal constants).
 */
class Exp011FrameHotPathTest {

    private static String runPhp(Path file, B1CodeCache cache, boolean slow) {
        if (slow) System.setProperty("b1.slow", "true");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            if (cache != null) ctx.shareCode(cache);
            B1Object.release(ctx, B1Compiler.runScript(ctx, file, 7500));
            ctx.shutdown();
            assertEquals(0, ctx.exitStatus(), "exit status");
            assertEquals(0, ctx.liveDestructibleCount(), "live destructibles");
            assertEquals(0, ctx.gcRootCount(), "gc roots");
            return out.toString(StandardCharsets.UTF_8);
        } finally {
            if (slow) System.clearProperty("b1.slow");
        }
    }

    @Test
    void boxLongCacheBoundariesAndLiteralConstants(@TempDir Path dir) throws Exception {
        assertSame(B1Frame.L0, B1Frame.boxLong(0L));
        assertSame(B1Frame.L1, B1Frame.boxLong(1L));
        assertSame(B1Frame.L2, B1Frame.boxLong(2L));
        assertSame(B1Frame.L3, B1Frame.boxLong(3L));
        assertEquals(Long.valueOf(-1L), B1Frame.LM1);
        assertSame(B1Frame.boxLong(2047L), B1Frame.boxLong(2047L));
        assertSame(B1Frame.boxLong(2048L), B1Frame.boxLong(2048L));
        assertSame(B1Frame.boxLong(3600L), B1Frame.boxLong(3600L));
        assertSame(B1Frame.boxLong(8192L), B1Frame.boxLong(8192L));
        assertSame(B1Frame.boxLong(16383L), B1Frame.boxLong(16383L));
        assertEquals(Long.valueOf(16384L), B1Frame.boxLong(16384L));
        assertEquals(Long.valueOf(-1L), B1Frame.boxLong(-1L));
        assertEquals(Long.valueOf(-129L), B1Frame.boxLong(-129L));
        assertEquals(Long.valueOf(Long.MIN_VALUE), B1Frame.boxLong(Long.MIN_VALUE));
        assertEquals(Long.valueOf(Long.MAX_VALUE), B1Frame.boxLong(Long.MAX_VALUE));

        Path script = dir.resolve("box_long_literals.php");
        Files.writeString(script, """
                <?php
                function litCheck(): string {
                    $vals = [-1, 0, 1, 2, 3, 2047, 2048, 3600, 8192, 16383, 16384, 86400];
                    $x = 0;
                    $x--;
                    $y = "5";
                    $y--;
                    $y++;
                    return implode(',', $vals) . "|$x|$y";
                }
                echo litCheck(), "\\n";
                """);
        String expected = "-1,0,1,2,3,2047,2048,3600,8192,16383,16384,86400|-1|5\n";
        assertEquals(expected, runPhp(script, new B1CodeCache(), false));
        assertEquals(expected, runPhp(script, new B1CodeCache(), true));
    }

    @Test
    void bindFastAritiesNamedExtraMovedBorrowedByRefAndFrameCallers(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("bind_fast_arities.php");
        Files.writeString(script, """
                <?php
                class D {
                    public string $name;
                    public function __construct(string $name) { $this->name = $name; }
                    public function __destruct() { echo "~{$this->name};"; }
                }

                function f0(): string {
                    $n = func_num_args();
                    return "f0($n)";
                }
                function f1($a = 'defA'): string {
                    $v = $a instanceof D ? $a->name : (is_array($a) ? implode('+', $a) : (string)$a);
                    return "f1($v," . func_num_args() . ")";
                }
                function f2($a = 'A', $b = 'B'): string {
                    $va = $a instanceof D ? $a->name : (string)$a;
                    $vb = $b instanceof D ? $b->name : (string)$b;
                    return "f2($va,$vb," . func_num_args() . ")";
                }
                function f3($a = 'A', $b = 'B', $c = 'C'): string {
                    return "f3($a,$b,$c," . func_num_args() . ")";
                }
                function f4($a = 'A', $b = 'B', $c = 'C', $d = 'D'): string {
                    return "f4($a,$b,$c,$d," . func_num_args() . ")";
                }
                function f5($a, $b, $c, $d, $e): string {
                    return "f5($a,$b,$c,$d,$e)";
                }
                function fByValFromRef($x): string {
                    $x = 'changed';
                    return $x;
                }
                function fByRef(&$x): void {
                    $x .= '_mut';
                }

                // Frame-mode caller (eval forces Mode.FRAME) calling fast functions with/without outgoing temps
                function frameCaller(): string {
                    $code = '$z = 1;';
                    eval($code);
                    $r1 = f0();
                    $r2 = f1(new D('fc1'));
                    $r3 = f2(new D('fc2a'), new D('fc2b'));
                    return "$r1|$r2|$r3";
                }

                // Closure caller (sets slowState on caller frame) calling fast functions
                $prefix = 'cl';
                $clos = function() use ($prefix): string {
                    return $prefix . ':' . f0() . ':' . f1('x') . ':' . f2('p', 'q');
                };

                echo f0(), "|", f0(new D('extra0')), "\\n";
                echo f1(), "|", f1(new D('m1')), "|", f1([1, 2, 3]), "|", f1('ok', new D('extra1')), "\\n";
                echo f2(), "|", f2(b: 'onlyB'), "|", f2(b: 'B2', a: 'A2'), "|", f2('a', 'b', new D('extra2')), "\\n";
                echo f3(), "|", f3(c: 'onlyC'), "|", f3('1', '2', '3'), "|", f3('1', '2', '3', new D('extra3')), "\\n";
                echo f4(d: 'onlyD'), "|", f4('1', '2', '3', '4'), "|", f5(1, 2, 3, 4, 5), "\\n";

                $ref = 'orig';
                $alias = &$ref;
                echo fByValFromRef($ref), "|", $alias, "|";
                fByRef($ref);
                echo $alias, "\\n";

                echo frameCaller(), "\\n";
                echo $clos(), "\\n";
                echo call_user_func_array('f2', ['u', 'v']), "|", call_user_func_array('f2', ['b' => 'nb', 'a' => 'na']), "\\n";
                """);
        String expectedFast = runPhp(script, new B1CodeCache(), false);
        String expectedSlow = runPhp(script, new B1CodeCache(), true);
        assertEquals(expectedSlow, expectedFast, "fast path must match slow frame mode byte-for-byte");
    }

    @Test
    void leaveDiscardDestructorThrowAndNestedDiagnostics(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("leave_edge_cases.php");
        Files.writeString(script, """
                <?php
                class Bomb {
                    public string $id;
                    public bool $explode;
                    public function __construct(string $id, bool $explode = false) {
                        $this->id = $id;
                        $this->explode = $explode;
                    }
                    public function __destruct() {
                        echo "~{$this->id};";
                        if ($this->explode) {
                            throw new RuntimeException("boom:{$this->id}");
                        }
                    }
                }

                // 1) Clean leave1 where CV destructor throws: returned object MUST be released once!
                function cleanThrowLeave1(): Bomb {
                    $cv = new Bomb('cv1', true);
                    return new Bomb('ret1', false);
                }

                // 2) Discarded return succeeds, THEN CV destructor throws: discarded return MUST NOT double-release!
                function discardThenCvThrows(): Bomb {
                    $cv = new Bomb('cv2', true);
                    return new Bomb('ret2', false);
                }

                // 3) leaveMoving1..3 with discarded result and kept result
                function movingLeave2(bool $flag): Bomb {
                    $a = new Bomb('ma', false);
                    $b = new Bomb('mb', false);
                    return $flag ? $a : $b;
                }

                // 4) leave0..leave6 clean paths with arrays, objects, scalars, and resources
                function leave4Mix(): array {
                    $a = [1, 2, 3];
                    $b = new Bomb('l4', false);
                    $c = fopen('php://memory', 'r+');
                    fwrite($c, 'hi');
                    $d = ['k' => 'v'];
                    return [$a[1], $d['k']];
                }

                function leave0Clean(): int {
                    return 42;
                }

                try {
                    cleanThrowLeave1();
                } catch (RuntimeException $e) {
                    echo "caught1:" . $e->getMessage() . ";";
                }

                try {
                    discardThenCvThrows();
                } catch (RuntimeException $e) {
                    echo "caught2:" . $e->getMessage() . ";";
                }

                movingLeave2(true);
                $kept = movingLeave2(false);
                echo "kept:" . $kept->id . ";";
                $kept = null;

                $r4 = leave4Mix();
                echo "l4:" . $r4[0] . ":" . $r4[1] . ":" . leave0Clean() . ";";

                // 5) Nested deferred diagnostic (suspendedDiagnostics) while inner fast frame leaves cleanly
                $handlerCalls = 0;
                set_error_handler(function($errno, $errstr) use (&$handlerCalls) {
                    $handlerCalls++;
                    // Call clean leave0/leave1 inside error handler so inner fast frame runs while diagnostic active
                    leave0Clean();
                    throw new RuntimeException("warn:$errstr");
                });
                function outerDeferred(): string {
                    try {
                        $x = $undefVar + 1;
                        return "no:$x";
                    } catch (RuntimeException $e) {
                        return "diag:" . $e->getMessage();
                    }
                }
                echo outerDeferred(), "|hc=$handlerCalls\\n";
                restore_error_handler();
                """);
        String expectedFast = runPhp(script, new B1CodeCache(), false);
        String expectedSlow = runPhp(script, new B1CodeCache(), true);
        assertEquals(expectedSlow, expectedFast, "leave/discard/destructor/diagnostic edge cases must match slow mode");
    }

    @Test
    void deepRecursionFastPoolGrowthAndMultiWorkerCache(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("deep_fast_pool.php");
        Files.writeString(script, """
                <?php
                function recurse(int $depth, array $acc): int {
                    if ($depth <= 0) {
                        return count($acc);
                    }
                    $local = [$depth, $depth + 1];
                    return 1 + recurse($depth - 1, $local);
                }
                // Depth 90 forces fastFrames pool growth: 0 -> 32 -> 64 -> 128
                echo recurse(90, [0]), "\\n";
                """);
        B1CodeCache shared = new B1CodeCache();
        String baseline = runPhp(script, shared, false);
        assertEquals("92\n", baseline);

        // Multi-worker concurrency over shared B1CodeCache + snapshot restore
        int workers = 4;
        CyclicBarrier barrier = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    String last = null;
                    for (int i = 0; i < 10; i++) {
                        last = runPhp(script, shared, false);
                    }
                    return last;
                }));
            }
            for (Future<String> f : futures) {
                assertEquals("92\n", f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void frameModeReadQuietAndSnapshotRestore(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("frame_read_quiet.php");
        Files.writeString(script, """
                <?php
                function frameFn($x): string {
                    $n = null;
                    $refVal = 'rv';
                    $ref = &$refVal;
                    $q1 = $x ?? 'missing';
                    $q2 = $n ?? 'nullDefault';
                    $q3 = $undefQuiet ?? 'undefDefault';
                    $q4 = $ref ?? 'refDefault';
                    $code = '$evalVar = "fromEval";';
                    eval($code);
                    return "$x|$q1|$q2|$q3|$q4|$ref|$evalVar";
                }
                $topVar = 'topOk';
                $topNull = null;
                echo frameFn('hello'), "|", ($topVar ?? 'x'), "|", ($topNull ?? 'tn'), "\\n";
                """);
        String expectedFast = runPhp(script, new B1CodeCache(), false);
        String expectedSlow = runPhp(script, new B1CodeCache(), true);
        assertEquals(expectedSlow, expectedFast);

        // Also exercise snapshot capture/restore with idle fastFrames pool
        Path reqScript = dir.resolve("frame_req.php");
        Files.writeString(reqScript, """
                <?php
                echo frameFn('hello'), "\\n";
                """);
        B1CodeCache cache = new B1CodeCache();
        ByteArrayOutputStream bootOut = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(bootOut);
        ctx.shareCode(cache);
        B1Object.release(ctx, B1Compiler.runScript(ctx, script, 7500));
        B1Snapshot snap = ctx.freezePureData();
        for (int i = 0; i < 3; i++) {
            ctx.restoreFrom(snap);
            B1Object.release(ctx, B1Compiler.runScript(ctx, reqScript, 7500));
        }
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
    }
}
