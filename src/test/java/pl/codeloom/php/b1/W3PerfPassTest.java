package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Regression suite for W3-5 (Performance Pass 4): unboxed longs, packed primitive B1Array, cached advanceCopy
 * cursor and smallArrayPool recycling, pure leaf entry, cold-branch outlining, owned-temp / return-move D17
 * lifetime, B1Object own-slot and cachedVars invalidation, array lookup cache, B1Bytes incremental hash /
 * concat3 / Tail CoW, and singleton identity / literal dim fast paths. */
class W3PerfPassTest {

    private static String run(String source) throws Exception {
        Path file = Files.createTempFile("w35-perf-", ".php");
        try {
            Files.writeString(file, source, StandardCharsets.UTF_8);
            var out = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(out);
            try {
                B1Object.release(ctx, B1Compiler.runScript(ctx, file, Integer.getInteger("b1.outlineBudget", 7500)));
            } catch (pl.codeloom.php.b1.runtime.B1Thrown thrown) {
                throw new AssertionError("Uncaught PHP throwable: " + thrown.exception + " (output so far: " + out + ")", thrown);
            }
            ctx.shutdown();
            assertEquals(0, ctx.liveDestructibleCount(), "leaked destructibles");
            assertEquals(0, ctx.gcRootCount(), "leaked GC roots");
            return out.toString(StandardCharsets.UTF_8);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void assertAllModes(String source, String expected, String... modes) throws Exception {
        assertEquals(expected, run(source), "default optimized mode");
        for (String mode : modes) {
            String[] kv = mode.split("=", 2);
            String key = kv[0];
            String val = kv.length == 2 ? kv[1] : "true";
            System.setProperty(key, val);
            try {
                assertEquals(expected, run(source), "mode " + mode);
            } finally {
                System.clearProperty(key);
            }
        }
    }

    @Test
    void unboxedLongArithmeticOverflowBitwiseShiftsAndMixedCompare() throws Exception {
        String php = """
                <?php
                function test_overflow() {
                    $max = PHP_INT_MAX;
                    $min = PHP_INT_MIN;
                    $a = $max + 1;
                    $b = $min - 1;
                    $c = $min * -1;
                    $d = $min * 2;
                    $inc = $max;
                    $inc++;
                    $dec = $min;
                    $dec--;
                    echo gettype($a), ':', (is_float($a) ? 'f' : 'i'), '|';
                    echo gettype($b), ':', (is_float($b) ? 'f' : 'i'), '|';
                    echo gettype($c), ':', (is_float($c) ? 'f' : 'i'), '|';
                    echo gettype($d), ':', (is_float($d) ? 'f' : 'i'), '|';
                    echo gettype($inc), ':', gettype($dec), "\\n";
                }
                function test_div_mod_bits($n) {
                    $acc = 0;
                    for ($i = 1; $i <= $n; $i++) {
                        $acc = ($acc + (($i * 3) ^ ($i & 7) | ($i << 1))) - ($i >> 1);
                    }
                    echo $acc, '|', (PHP_INT_MIN % -1), '|', (-7 % 3), '|', intdiv(7, 2), '|', (1 << 63), '|', (1 << 64), '|', (1024 >> 64), "\\n";
                    foreach ([fn() => intdiv(PHP_INT_MIN, -1), fn() => 5 % 0, fn() => 1 << -1, fn() => 1 >> -2] as $fn) {
                        try {
                            $fn();
                            echo 'ok|';
                        } catch (Throwable $e) {
                            echo get_class($e), '|';
                        }
                    }
                    echo "\\n";
                }
                function test_casts_and_l2d($n) {
                    $sum = 0.0;
                    for ($i = 1; $i <= $n; $i++) {
                        $sum += $i * 0.5;
                    }
                    echo $sum, '|', (int)true, '|', (int)false, '|', (int)null, '|', (int)'42', '|', (int)-3.9, "\\n";
                }
                function test_mixed_compare($v) {
                    $z = 0;
                    $five = 5;
                    echo ($z === $v ? '1' : '0'), ($z == $v ? '1' : '0'), ($five >= $v ? '1' : '0'), ($five < $v ? '1' : '0'), '|';
                }
                function test_unmodified_param($x, $y = 10) {
                    $s = 0;
                    for ($i = 0; $i < $x; $i++) { $s += $y; }
                    return $s;
                }
                test_overflow();
                test_div_mod_bits(10);
                test_casts_and_l2d(4);
                foreach ([0, '0', false, null, 1, 1.0, '3', 5, 5.0, INF, NAN] as $v) {
                    test_mixed_compare($v);
                }
                echo "\\n";
                echo test_unmodified_param(4), '|', test_unmodified_param(3, 5), '|', test_unmodified_param('2', '7'), "\\n";
                """;
        String expected = String.join("\n",
                "double:f|double:f|double:f|double:f|double:double",
                "149|0|-1|3|-9223372036854775808|0|0",
                "ArithmeticError|DivisionByZeroError|ArithmeticError|ArithmeticError|",
                "5|1|0|0|42|-3",
                "1110|0110|0110|0110|0010|0010|0010|0010|0010|0001|0000|",
                "40|15|14",
                "");
        assertAllModes(php, expected, "b1.noLongs", "b1.noDoubles", "b1.slow");

        // Verify unboxed long loop actually emits JVM long arithmetic instructions.
        IrUnit unit = PhpIrLowerer.lowerB1File("longs.php",
                "<?php function sum_n($n) { $s = 0; for ($i = 0; $i < $n; $i++) { $s += $i; } return $s; }".getBytes(StandardCharsets.UTF_8),
                name -> false, name -> false);
        B1Cfg cfg = B1CfgLowerer.lower(unit.functions().stream().filter(f -> f.name().equals("sum_n")).findFirst().orElseThrow());
        byte[] bytes = B1ClassFileEmitter.measured(cfg, 7500).bytes();
        var runMethod = ClassFile.of().parse(bytes).methods().stream()
                .filter(m -> m.methodName().stringValue().equals("run") || m.methodName().stringValue().equals("runLeaf"))
                .findFirst().flatMap(m -> m.findAttribute(Attributes.code())).orElseThrow();
        List<Opcode> ops = runMethod.elementStream()
                .filter(e -> e instanceof Instruction)
                .map(e -> ((Instruction) e).opcode()).toList();
        assertTrue(ops.contains(Opcode.LSTORE) || ops.contains(Opcode.LSTORE_0) || ops.contains(Opcode.LSTORE_1)
                || ops.contains(Opcode.LSTORE_2) || ops.contains(Opcode.LSTORE_3), "expected unboxed long locals");
    }

    @Test
    void packedPrimitiveArraysCowPromotionUnsetForeachAndD17() throws Exception {
        String php = """
                <?php
                class Tracker {
                    public string $name;
                    public function __construct(string $n) { $this->name = $n; }
                    public function __destruct() { echo 'D:', $this->name, ';'; }
                }
                // CoW long[] and double[]
                $a = [1, 2, 3];
                $b = $a;
                $b[1] = 99;
                echo implode(',', $a), '|', implode(',', $b), "\\n";

                $da = [1.5, 2.5];
                $db = $da;
                $db[] = 3.5;
                echo implode(',', $da), '|', implode(',', $db), "\\n";

                // Equality & identity between packed primitive and boxed arrays
                echo ([1, 2] === [1, 2] ? '1' : '0'),
                     ([1, 2] == [1.0, 2.0] ? '1' : '0'),
                     ([1, 2] === [1.0, 2.0] ? '1' : '0'), "\\n";

                // Tail unset vs middle unset: nextKey MUST stay 3 in PHP!
                $t = [10, 20, 30];
                unset($t[2]);
                $t[] = 40;
                echo implode(',', array_keys($t)), ':', implode(',', $t), '|';

                $m = [10, 20, 30];
                unset($m[1]);
                $m[] = 40;
                echo implode(',', array_keys($m)), ':', implode(',', $m), "\\n";

                // Promotions: string key, null, bool, sparse int, float into long[], int into double[], ref, object (D17)
                $p1 = [1, 2]; $p1['k'] = 'v';
                $p2 = [1, 2]; $p2[] = null;
                $p3 = [1, 2]; $p3[] = true;
                $p4 = [1, 2]; $p4[10] = 5;
                $p5 = [1, 2]; $p5[] = 2.5;
                $p6 = [1.5, 2.5]; $p6[] = 3;
                echo count($p1), ',', $p1['k'], '|',
                     (array_key_exists(2, $p2) && !isset($p2[2]) ? 'null' : 'bad'), '|',
                     ($p3[2] === true ? 'true' : 'bad'), '|',
                     implode(',', array_keys($p4)), '|',
                     gettype($p5[2]), '|', gettype($p6[2]), "\\n";

                // foreach by-value and by-reference on long[] and double[]
                $fi = [2, 4, 6];
                foreach ($fi as &$v) { $v *= 3; }
                unset($v);
                $fd = [1.0, 2.0, 3.0];
                foreach ($fd as &$dv) { $dv += 0.5; }
                unset($dv);
                echo implode(',', $fi), '|', implode(',', $fd), "\\n";

                // Builtins: array_fill, range, sort, usort, array_slice, array_unshift
                $fill = array_fill(0, 4, 7);
                $rng = range(5, 1, -1);
                sort($rng);
                $sl = array_slice($rng, 1, 3);
                array_unshift($sl, 99);
                $us = [3.5, 1.5, 2.5];
                usort($us, fn($x, $y) => $x < $y ? -1 : ($x > $y ? 1 : 0));
                echo implode(',', $fill), '|', implode(',', $rng), '|', implode(',', $sl), '|', implode(',', $us), "\\n";

                // D17 destructor after promoting packed primitive array to hold object
                function promote_d17() {
                    $arr = [1, 2, 3];
                    $arr[1] = new Tracker('in_long');
                    $arr2 = [1.5, 2.5];
                    $arr2[] = new Tracker('in_double');
                    echo 'before;';
                    unset($arr[1]);
                    echo 'after1;';
                }
                promote_d17();
                echo "done\\n";
                """;
        String expected = String.join("\n",
                "1,2,3|1,99,3",
                "1.5,2.5|1.5,2.5,3.5",
                "110",
                "0,1,3:10,20,40|0,2,3:10,30,40",
                "3,v|null|true|0,1,10|double|integer",
                "6,12,18|1.5,2.5,3.5",
                "7,7,7,7|1,2,3,4,5|99,2,3,4|1.5,2.5,3.5",
                "before;D:in_long;after1;D:in_double;done",
                "");
        assertAllModes(php, expected, "b1.noLongs", "b1.slow");
    }

    @Test
    void packedArraySnapshotIsolationAcrossTwoContexts() throws Exception {
        String seedPhp = """
                <?php
                const PACKED_INTS = [10, 20, 30];
                const PACKED_FLOATS = [1.25, 2.5];
                $GLOBALS['g_ints'] = [1, 2, 3];
                function make_cursor() { $t = [7, 8, 9]; next($t); return $t; }
                $GLOBALS['g_cursor'] = make_cursor();
                """;
        String callPhp = """
                <?php
                $a = PACKED_INTS;
                $b = PACKED_FLOATS;
                $a[1] += $GLOBALS['delta'];
                $a[] = 99 + $GLOBALS['delta'];
                $b[0] += $GLOBALS['delta'] * 0.5;
                $GLOBALS['g_ints'][] = $GLOBALS['delta'];
                $cur = current($GLOBALS['g_cursor']);
                $GLOBALS['g_cursor'][1] = 88;
                echo implode(',', $a), '|', implode(',', $b), '|', implode(',', PACKED_INTS), '|',
                     implode(',', $GLOBALS['g_ints']), '|', $cur, '|', implode(',', $GLOBALS['g_cursor']);
                """;
        Path seedFile = Files.createTempFile("w35-snap-seed-", ".php");
        Path callFile = Files.createTempFile("w35-snap-call-", ".php");
        try {
            Files.writeString(seedFile, seedPhp, StandardCharsets.UTF_8);
            Files.writeString(callFile, callPhp, StandardCharsets.UTF_8);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seedFile, 7500));
            B1Snapshot snap = base.freezePureData();
            base.shutdown();

            var outA = new ByteArrayOutputStream();
            var ctxA = new B1RequestContext(outA);
            ctxA.restoreFrom(snap);
            ctxA.setGlobal("delta", 5L);
            B1Object.release(ctxA, B1Compiler.runScript(ctxA, callFile, 7500));
            ctxA.shutdown();
            assertEquals("10,25,30,104|3.75,2.5|10,20,30|1,2,3,5|8|7,88,9", outA.toString(StandardCharsets.UTF_8));

            var outB = new ByteArrayOutputStream();
            var ctxB = new B1RequestContext(outB);
            ctxB.restoreFrom(snap);
            ctxB.setGlobal("delta", 1L);
            B1Object.release(ctxB, B1Compiler.runScript(ctxB, callFile, 7500));
            ctxB.shutdown();
            assertEquals("10,21,30,100|1.75,2.5|10,20,30|1,2,3,1|8|7,88,9", outB.toString(StandardCharsets.UTF_8));
            assertEquals(0, ctxA.liveDestructibleCount());
            assertEquals(0, ctxB.liveDestructibleCount());
        } finally {
            Files.deleteIfExists(seedFile);
            Files.deleteIfExists(callFile);
        }
    }

    @Test
    void advanceCopyCursorCacheCowAndSmallArrayPoolRecycling() throws Exception {
        String php = """
                <?php
                class Item {
                    public int $id;
                    public function __construct(int $id) { $this->id = $id; }
                    public function __destruct() { echo 'd', $this->id, ';'; }
                }
                // Frozen cached nextCursor CoW safety across multiple steps, copies, mutations, and define()
                $a = [10, 20, 30, 40];
                $s1 = next($a);
                $b = $a; // shares cursor-advanced array
                $s2 = next($a);
                $a[] = 50; // mutates $a, must not affect $b or leave stale nextCursor
                $b[0] = 999; // mutates $b
                echo $s1, ',', $s2, '|', current($a), ',', count($a), ',', implode('-', $a), '|',
                     current($b), ',', count($b), ',', implode('-', $b), "\\n";

                // Repeated next() on the same array after reset and mutation
                $c = [1, 2, 3];
                echo current($c), ',', next($c), ',', next($c), ',', (next($c) === false ? 'end' : 'bad'), '|';
                reset($c);
                $c[1] = 22;
                echo current($c), ',', next($c), ',', next($c), "\\n";

                // define() on cursor-advanced array must seal a clean copy
                $d = [7, 8, 9];
                next($d);
                define('ADV_CONST', $d);
                $d[1] = 88;
                echo implode(',', ADV_CONST), '|', implode(',', $d), "\\n";

                // smallArrayPool recycling via variadic forwarding + array_unshift (0..5 args, scalars + D17)
                function fwd($first, ...$rest) {
                    array_unshift($rest, $first);
                    return count($rest) . ':' . ($rest[0] instanceof Item ? 'obj' . $rest[0]->id : $rest[0]);
                }
                $acc = [];
                for ($i = 0; $i < 6; $i++) {
                    $acc[] = fwd($i);
                    $acc[] = fwd($i, $i + 1);
                    $acc[] = fwd($i, $i + 1, $i + 2);
                    $acc[] = fwd($i, $i + 1, $i + 2, $i + 3);
                    $acc[] = fwd($i, $i + 1, $i + 2, $i + 3, $i + 4);
                }
                echo count($acc), '|', $acc[0], '|', $acc[29], "\\n";
                echo fwd(new Item(1), new Item(2), new Item(3)), "|after\\n";
                """;
        String expected = String.join("\n",
                "20,30|30,5,10-20-30-40-50|20,4,999-20-30-40",
                "1,2,3,end|1,22,3",
                "7,8,9|7,88,9",
                "30|1:0|5:5",
                "d1;d2;d3;3:obj1|after",
                "");
        assertAllModes(php, expected, "b1.slow");
    }

    @Test
    void pureLeafEdgeCasesErrorHandlerArrayAccessMagicGetAndTraversable() throws Exception {
        String php = """
                <?php
                class Box implements ArrayAccess {
                    private array $data = ['a' => 10];
                    public function offsetExists($k): bool { return isset($this->data[$k]); }
                    public function offsetGet($k): mixed { return $this->data[$k] ?? -1; }
                    public function offsetSet($k, $v): void { $this->data[$k] = $v; }
                    public function offsetUnset($k): void { unset($this->data[$k]); }
                }
                class Magic {
                    public function __get($name) { return "magic:$name"; }
                }
                function leaf0() { return 42; }
                function leaf1($a, $b = 5) { return $a + $b; }
                function leaf_idx($x, $k) { return $x[$k]; }
                function leaf_prop($o) { return $o->foo; }
                function leaf_foreach($o) {
                    $out = '';
                    foreach ($o as $k => $v) { $out .= "$k=$v;"; }
                    return $out;
                }
                function leaf_warn($arr) { return $arr['missing']; }

                leaf0(); // discarded return
                echo leaf0(), '|', leaf1(3), '|', leaf1(3, 7), '|';
                echo leaf_idx(new Box(), 'a'), '|', leaf_idx(new Box(), 'z'), '|';
                echo leaf_prop(new Magic()), '|';
                $std = new stdClass();
                $std->x = 1;
                $std->y = 2;
                echo leaf_foreach($std), "\\n";

                $seen = [];
                set_error_handler(function($no, $msg) use (&$seen) {
                    $seen[] = $msg;
                    return true;
                });
                $r = leaf_warn([]);
                restore_error_handler();
                echo ($r === null ? 'null' : 'bad'), '|', count($seen), '|', (str_contains($seen[0], 'missing') ? 'ok' : 'bad'), "\\n";
                """;
        String expected = String.join("\n",
                "42|8|10|10|-1|magic:foo|x=1;y=2;",
                "null|1|ok",
                "");
        assertAllModes(php, expected, "b1.noLeaf", "b1.slow");
    }

    @Test
    void coldBranchOutliningExceptionsSilenceGeneratorsFibersAndLowBudget() throws Exception {
        String php = """
                <?php
                function cold_work($flag, $a, $b = 10) {
                    $hot = $a + $b;
                    if ($flag === 'args') {
                        $all = func_get_args();
                        return 'args:' . count($all) . ':' . $all[1];
                    }
                    if ($flag === 'throw') {
                        throw new RuntimeException('boom:' . $hot);
                    }
                    if ($flag === 'silence') {
                        $x = [];
                        $v = @$x['nope'];
                        return 'sil:' . ($v === null ? 'null' : 'val');
                    }
                    return $hot;
                }
                function cold_gen($takeCold) {
                    yield 1;
                    if ($takeCold) {
                        $t = [10, 20];
                        yield $t[0] + $t[1];
                    }
                    yield 2;
                }
                echo cold_work('hot', 3, 4), '|', cold_work('args', 5), '|', cold_work('silence', 1), '|';
                try {
                    cold_work('throw', 2, 8);
                } catch (RuntimeException $e) {
                    echo $e->getMessage(), '|';
                }
                echo implode(',', iterator_to_array(cold_gen(false))), '|',
                     implode(',', iterator_to_array(cold_gen(true))), '|';

                $f = new Fiber(function($takeCold) {
                    $v = Fiber::suspend('s1');
                    if ($takeCold) {
                        $v .= ':' . Fiber::suspend('s2');
                    }
                    return $v;
                });
                $r1 = $f->start(true);
                $r2 = $f->resume('a');
                $f->resume('b');
                echo $r1, ',', $r2, ',', $f->getReturn(), "\\n";
                """;
        String expected = "7|args:2:5|sil:null|boom:10|1,2|1,30,2|s1,s2,a:b\n";
        assertAllModes(php, expected, "b1.noColdOutline", "b1.outlineBudget=220", "b1.slow");
    }

    @Test
    void ownedTempReturnMoveDestructorsFinallyAndBacktrace() throws Exception {
        String php = """
                <?php
                class Loud {
                    public string $id;
                    public bool $throwOnDestruct;
                    public function __construct(string $id, bool $t = false) {
                        $this->id = $id;
                        $this->throwOnDestruct = $t;
                    }
                    public function __destruct() {
                        echo 'D:', $this->id, ';';
                        if ($this->throwOnDestruct) {
                            throw new RuntimeException('dtor:' . $this->id);
                        }
                    }
                }
                function make_and_return($id) {
                    $o = new Loud($id);
                    return $o;
                }
                function temp_to_slot() {
                    $arr = [];
                    $arr['x'] = new Loud('arr');
                    $local = new Loud('loc1');
                    $local = new Loud('loc2');
                    echo 'mid;';
                    return $local;
                }
                function with_finally() {
                    try {
                        $o = new Loud('fin_ret');
                        return $o;
                    } finally {
                        echo 'finally;';
                    }
                }
                function throwing_dtor() {
                    $x = new Loud('bad', true);
                    $x = null;
                    echo 'unreachable;';
                }
                function trace_inner($p) {
                    $bt = (new Exception())->getTrace();
                    return $bt[0]['function'] . '<-' . $bt[1]['function'] . ':' . $p->id;
                }
                function trace_outer() {
                    $o = new Loud('tr');
                    return trace_inner($o);
                }

                $r1 = make_and_return('ret');
                echo 'got:', $r1->id, ';';
                $r1 = null;

                $r2 = temp_to_slot();
                echo 'got2:', $r2->id, ';';
                $r2 = null;

                $r3 = with_finally();
                echo 'got3:', $r3->id, ';';
                $r3 = null;

                try {
                    throwing_dtor();
                } catch (RuntimeException $e) {
                    echo 'caught:', $e->getMessage(), ';';
                }

                echo trace_outer(), "\\n";
                """;
        String expected = "got:ret;D:ret;D:loc1;mid;D:arr;got2:loc2;D:loc2;finally;got3:fin_ret;D:fin_ret;D:bad;caught:dtor:bad;D:tr;trace_inner<-trace_outer:tr\n";
        assertAllModes(php, expected, "b1.slow");
    }

    @Test
    void objectCachedVarsAndOwnSlotPropertiesSubclassesMagicAndRefs() throws Exception {
        String php = """
                <?php
                // cachedVars on dynamic-only scalar object: invalidation on write, unset, ref-boxing, and CoW
                $o = new stdClass();
                $o->a = 1;
                $o->b = 'hi';
                $v1 = get_object_vars($o);
                $v1['a'] = 999; // CoW must not corrupt cachedVars or $o
                $v2 = get_object_vars($o);
                $o->c = 3;
                $v3 = get_object_vars($o);
                unset($o->b);
                $v4 = get_object_vars($o);
                $ref = &$o->a;
                $ref = 77;
                $v5 = get_object_vars($o);
                echo implode(',', $v2), '|', implode(',', $v3), '|', implode(',', $v4), '|', implode(',', $v5), "\\n";

                // Direct own-slot $this->prop with exactOwner, ref-boxed ksort, unset, increment, dim, next
                class Base {
                    private $secret = 'base_priv';
                    public $callbacks = [20 => 'b', 10 => 'a'];
                    public $counter = 0;
                    public $iterations = [];
                    public $opt = 'init';
                    public function readSecret() { return $this->secret; }
                    public function work() {
                        ksort($this->callbacks, SORT_NUMERIC); // boxes $this->callbacks into B1Ref!
                        $this->counter++;
                        $this->iterations[0] = array_keys($this->callbacks);
                        $first = current($this->iterations[0]);
                        $second = next($this->iterations[0]);
                        $this->callbacks[30] = 'c';
                        unset($this->callbacks[20]);
                        $hasOpt = isset($this->opt) ? '1' : '0';
                        unset($this->opt);
                        $afterUnset = ($this->opt ?? 'gone');
                        return implode(',', array_keys($this->callbacks)) . '|' . $this->counter . '|' . $first . ',' . $second . '|' . $hasOpt . ',' . $afterUnset;
                    }
                }
                class Sub extends Base {
                    private $secret = 'sub_priv';
                    public function readSubSecret() { return $this->secret; }
                }
                class MagicOwn {
                    public $x = 10;
                    public function __get($n) { return "get:$n"; }
                    public function __set($n, $v) { echo "set:$n=$v;"; }
                    public function run() {
                        $a = $this->x;
                        unset($this->x);
                        $b = $this->x;
                        $this->x = 99;
                        return "$a|$b";
                    }
                }
                $base = new Base();
                $sub = new Sub();
                echo $base->work(), '|', $sub->work(), '|', $base->readSecret(), ',', $sub->readSecret(), ',', $sub->readSubSecret(), "\\n";
                $mo = new MagicOwn();
                echo $mo->run(), "\\n";
                """;
        String expected = String.join("\n",
                "1,hi|1,hi,3|1,3|77,3",
                "10,30|1|10,20|1,gone|10,30|1|10,20|1,gone|base_priv,base_priv,sub_priv",
                "set:x=99;10|get:x",
                "");
        assertAllModes(php, expected, "b1.slow");
    }

    @Test
    void arrayLookupCacheInvalidationBytesIncrementalHashConcat3ReplaceTailCowAndSingletons() throws Exception {
        String php = """
                <?php
                // 1-entry lookup cache: miss -> insert, hit -> unset, hit -> unshift/sort, null value, numeric string '0'
                $a = ['x' => 1, 'n' => null, '0' => 'zero'];
                $m1 = isset($a['k']) ? '1' : '0';
                $a['k'] = 'added';
                $m2 = isset($a['k']) ? '1' : '0';
                $v1 = $a['k'];
                unset($a['k']);
                $m3 = isset($a['k']) ? '1' : '0';
                $v2 = $a['k'] ?? 'gone';
                $nullChecks = (isset($a['n']) ? '1' : '0') . (array_key_exists('n', $a) ? '1' : '0') . ($a['n'] === null ? '1' : '0');
                $numChecks = (isset($a['0']) ? '1' : '0') . (isset($a[0]) ? '1' : '0') . $a['0'];
                $a['z'] = 'tail';
                $pre = isset($a['z']) ? $a['z'] : 'no';
                array_unshift($a, 'head');
                $post = $a['z'];
                echo "$m1$m2:$v1:$m3:$v2|$nullChecks|$numChecks|$pre:$post\\n";

                // O(1) incremental B1Bytes.concatLong hash parity for 0..105 and negatives
                $map = [];
                for ($i = -2; $i <= 105; $i++) {
                    $map['p' . $i] = $i;
                }
                $ok = ($map['p-2'] === -2 && $map['p0'] === 0 && $map['p9'] === 9 && $map['p10'] === 10
                    && $map['p99'] === 99 && $map['p100'] === 100 && $map['p105'] === 105);
                for ($i = -2; $i <= 105; $i++) {
                    if ($map['p' . $i] !== $i) { $ok = false; }
                }
                echo ($ok ? 'hash_ok' : 'hash_bad'), '|';

                // 3-way concat3 & concatBytesLongBytes with __toString evaluation order
                $order = '';
                class Str {
                    private string $v;
                    private $cb;
                    public function __construct(string $v, $cb) { $this->v = $v; $this->cb = $cb; }
                    public function __toString(): string { ($this->cb)($this->v); return $this->v; }
                }
                $log = function($s) use (&$order) { $order .= $s; };
                $s3 = (new Str('A', $log)) . (new Str('B', $log)) . (new Str('C', $log));
                $n = 42;
                $sn = 'pre_' . $n . '_suf';
                echo $s3, ',', $order, ',', $sn, '|';

                // B1Bytes.replace (0, 1, multiple, overlapping, empty search)
                echo str_replace('z', 'X', 'abc'), ',',
                     str_replace('b', 'BB', 'abc'), ',',
                     str_replace('aa', 'X', 'aaaaa'), ',',
                     str_replace('', 'X', 'abc'), "\\n";

                // $s .= ... Tail CoW aliasing safety
                $s = 'start:';
                for ($i = 0; $i < 256; $i++) { $s .= 'a'; }
                $alias1 = $s;
                $s .= 'X';
                $alias2 = $alias1;
                $alias1 .= 'Y';
                $alias2 .= 'Z';
                echo strlen($s), ',', substr($s, -3), '|',
                     strlen($alias1), ',', substr($alias1, -3), '|',
                     strlen($alias2), ',', substr($alias2, -3), "\\n";

                // Singleton === / !== (null, true, false) and dimBytes/issetDimBytes on non-arrays
                $vals = [null, true, false, 0, 1, '', '0', []];
                $sig = '';
                foreach ($vals as $v) {
                    $sig .= ($v === null ? 'N' : '.') . ($v === true ? 'T' : '.') . ($v === false ? 'F' : '.')
                          . ($v !== null ? 'n' : '.') . ($v !== true ? 't' : '.') . ($v !== false ? 'f' : '.') . '|';
                }
                $str = 'abc';
                $nul = null;
                $num = 7;
                echo $sig, (isset($nul['k']) ? '1' : '0'), (isset($num['k']) ? '1' : '0'), (isset($str['0']) ? '1' : '0'), "\\n";
                """;
        String expected = String.join("\n",
                "01:added:0:gone|011|11zero|tail:tail",
                "hash_ok|ABC,ABC,pre_42_suf|abc,aBBc,XXa,abc",
                "263,aaX|263,aaY|263,aaZ",
                "N...tf|.T.n.f|..Fnt.|...ntf|...ntf|...ntf|...ntf|...ntf|001",
                "");
        assertAllModes(php, expected, "b1.slow");

        // 300k .= loop must be O(N), not O(N^2) (previously 5.1s -> now milliseconds).
        long startNs = System.nanoTime();
        String bigOut = run("""
                <?php
                $s = '';
                for ($i = 0; $i < 300000; $i++) { $s .= 'x'; }
                echo strlen($s), ':', $s[0], $s[299999];
                """);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertEquals("300000:xx", bigOut);
        assertTrue(elapsedMs < 3000, "300k .= loop took " + elapsedMs + " ms (expected amortized O(N))");
    }


    /** Each regression is checked against the pinned PHP oracle and both emitter budgets. */
    private static void assertOracleRegression(String source, String expected) throws Exception {
        assertEquals(expected, oracle(source), "PHP 8.5.13 oracle");
        assertAllModes(source, expected, "b1.outlineBudget=220");
    }
    /** The pinned PHP 8.5.13 oracle's output for source (read from standard input). */
    private static String oracle(String source) throws Exception {
        Process oracle = new ProcessBuilder("docker", "run", "--rm", "-i",
                "php@sha256:dbf32b33595283b79fd1a37ebc1614bdf1b83d3750daad9a57d67dbb9b96ec16", "php")
                .redirectErrorStream(true).start();
        try (var input = oracle.getOutputStream()) { input.write(source.getBytes(StandardCharsets.UTF_8)); }
        String output = new String(oracle.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, oracle.waitFor(), output);
        return output;
    }

    @Test void coldSharedSlotsCannotBeReboundOnlyInTheHelper() throws Exception {
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                function f($b) { if ($b) { $a=func_get_args(); global $g; $g=new D; } echo 'E'; }
                f(true); unset($g); echo 'Z';
                """, "EDZ");
        assertOracleRegression("""
                <?php
                class D { public $n='x'; function __destruct() { echo '~'; } }
                class H { public $f; }
                function t($b,$o) { if ($b) { $x=func_get_args(); $d=new D;
                    $o->f=function() use (&$d) { return $d->n; }; unset($d); } echo 'E'; }
                $o=new H; t(true,$o); echo '|',($o->f)(),'|'; $o=null; echo 'end';
                """, "E|x|~end");
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                function f($b) { if ($b) { $x=func_get_args(); unset($d); $d=new D; } echo 'E'; }
                f(true); echo '|end|';
                function g($b) { if ($b) { $x=func_get_args(); $d=new D; $e=&$d; } echo 'E'; }
                g(true); echo '|end|';
                function h($b) { if ($b) { $x=func_get_args(); unset($x); $x=[new D]; } echo 'E'; }
                h(true); echo '|end|';
                function i($b) { if ($b) { $x=func_get_args(); $d=[new D]; unset($d); $d=[new D]; } echo 'E'; }
                i(true); echo '|end';
                """, "ED|end|ED|end|ED|end|DED|end");
    }

    @Test void coldScalarLocalsKeepValuesFromAnyIncomingPath() throws Exception {
        assertOracleRegression("""
                <?php
                function f($b,$c) { if ($c) $s='pre'; if ($b) { $x=func_get_args(); $s.='more'; echo $s; } echo '|'; }
                f(true,true);
                function g($b,$c) { if ($c) $n=5; if ($b) { $x=func_get_args(); echo isset($n)?"n=$n":'undef'; $n=6; } echo '|'; }
                g(true,true);
                function h($b,$c) { if ($c) $n=5; if ($b) { $x=func_get_args(); $n++; echo $n; } echo '|'; }
                h(true,true);
                function i($a,$b) { if ($a) $x='old'; if ($b) { $args=func_get_args(); echo isset($x)?$x:'N'; $x='new'; } echo 'E'; }
                i(true,true); echo '|'; i(false,true);
                """, "premore|n=5|6|oldE|NE");
    }

    @Test void magicLeafConditionsAndScalarWritesDrainAtEveryStatementBoundary() throws Exception {
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class O { function __get($n) { echo 'G'; return new D; } }
                function f($o) { if ($o->a) { $o->b; } $x=1; return $o->c; }
                function outer() { $r=f(new O); echo 'R'; } outer(); echo '|';
                function g($o) { $t=(bool)$o->a; $u=(bool)$o->b; return $t; }
                function outer2() { $r=g(new O); echo 'R'; } outer2(); echo '|';
                function h($o) { if ($o->a) return $o->b; return null; }
                function outer3() { $r=h(new O); echo 'R'; } outer3();
                """, "GDGDGRD|GDGDR|GDGRD");
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class A implements ArrayAccess {
                    function offsetExists($k):bool { return true; }
                    function offsetGet($k):mixed { echo 'G'; return new D; }
                    function offsetSet($k,$v):void {} function offsetUnset($k):void {}
                }
                function f($o) { if ($o[0]) { $o[1]; } $x=1; return $o[2]; }
                function outer() { $r=f(new A); echo 'R'; } outer(); echo '|';
                function g($o) { $t=(bool)$o[0]; $u=(bool)$o[1]; return $t; }
                function outer2() { $r=g(new A); echo 'R'; } outer2();
                """, "GDGDGRD|GDGDR");
    }

    @Test void foreachLeafBindingsOwnTheirValuesAcrossMagicCallbacks() throws Exception {
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class O { public $p; function __get($k) { $this->p=null; echo 'M'; } }
                function f($s) { foreach ($s as $x) {} $s->missing; return $x; }
                function outer() { $o=new O; $o->p=new D; $r=f($o); echo 'X'; } outer(); echo '|';
                function g($s) { foreach ($s as $k=>$x) {} $s->missing; return $x; }
                function outer2() { $o=new O; $o->p=new D; $r=g($o); echo 'X'; } outer2();
                """, "MXD|MXD");
    }

    @Test void borrowedArrayElementsSurviveQuietMagicCountAndStringCallbacks() throws Exception {
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class S { function __isset($k) { $GLOBALS['v']=null; echo 'M'; return true; } }
                class A implements ArrayAccess {
                    function offsetExists($k):bool { $GLOBALS['v']=null; echo 'M'; return true; }
                    function offsetGet($k):mixed { return null; }
                    function offsetSet($k,$v):void {} function offsetUnset($k):void {}
                }
                class C implements Countable { function count():int { $GLOBALS['v']=null; echo 'M'; return 1; } }
                class T { function __toString():string { $GLOBALS['v']=null; echo 'M'; return 't'; } }
                function fp($a,$s) { if (!is_array($a)) return null; $x=$a[0]; $y=isset($s->p); return $x; }
                function fa(array $a,$s) { $x=$a[0]; $y=isset($s[0]); return $x; }
                function fc(array $a,$s) { $x=$a[0]; $y=count($s); return $x; }
                function ft(array $a,$s) { $x=$a[0]; $y=trim($s); return $x; }
                function fs(array $a,$s) { $x=$a[0]; $y=(string)$s; return $x; }
                function outer($fn,$s) { global $v; $v=new D; $a=[&$v]; $r=$fn($a,$s); echo 'X'; }
                outer('fp',new S); echo '|'; outer('fa',new A); echo '|'; outer('fc',new C); echo '|';
                outer('ft',new T); echo '|'; outer('fs',new T);
                """, "MXD|MXD|MXD|MXD|MXD");
    }

    @Test void borrowedLeafOperandsSurviveReentryWithinTheSameExpression() throws Exception {
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class S { public $a; function __get($k) { $this->a=null; echo 'M'; return null; } }
                function f($s) { return $s->a === $s->b; }
                function outer() { $s=new S; $s->a=new D; $x=f($s); echo 'X'; } outer(); echo '|';
                function g($s) { $n=$s->a == $s->b; return $n; }
                function outer2() { $s=new S; $s->a=new D; $x=g($s); echo 'X'; } outer2(); echo '|';
                class A implements ArrayAccess {
                    public $a;
                    function offsetExists($k):bool { return true; }
                    function offsetGet($k):mixed { if ($k===0) return $this->a; $this->a=null; echo 'M'; return 5; }
                    function offsetSet($k,$v):void {} function offsetUnset($k):void {}
                }
                function fa($s) { return $s[0] === $s[1]; }
                function oa() { $s=new A; $s->a=new D; $x=fa($s); echo 'X'; } oa();
                """, "MDX|MDX|MDX");
    }

    @Test void magicValuesStoredAsOperandsDrainWhereTheyAreConsumed() throws Exception {
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class O { function __get($n) { echo 'G'; return new D; } }
                function f1($o) { $t = $o->a === null; $u = (bool)$o->b; return $t; }
                function f2($o) { $t = $o->a == null; $u = $o->b == null; return $t; }
                function f3($o) { if ($o->a === null) { return 1; } $u = (bool)$o->b; return 2; }
                function f4($o) { $i = 0; while ($o->a && $i < 2) { $i++; } return $i; }
                function f5($o) { $i = 0; while ($i < 2 && $o->a) { $i++; } return $i; }
                function f6($o) { $t = ($o->a == null) ? 1 : 2; $u = $o->b instanceof D; return $t; }
                function f7($o) { $t = null == $o->a; $u = $o->b === $o; return $t; }
                function f8($o) { $i = 0; for (; $o->a == null && $i < 2; ) { $i++; } do { $i++; } while ($o->b && $i < 4); return $i; }
                function f9($o) { if ($o->a == null) return 1; return 2; }
                function f10($o) { $t = ($o->a === null || $o->b === null); $s = (bool)$o->c; return $t; }
                function o1() { $r = f1(new O); echo 'R|'; } o1();
                function o2() { $r = f2(new O); echo 'R|'; } o2();
                function o3() { $r = f3(new O); echo 'R|'; } o3();
                function o4() { $r = f4(new O); echo 'R|'; } o4();
                function o5() { $r = f5(new O); echo 'R|'; } o5();
                function o6() { $r = f6(new O); echo 'R|'; } o6();
                function o7() { $r = f7(new O); echo 'R|'; } o7();
                function o8() { $r = f8(new O); echo 'R|'; } o8();
                function o9() { $r = f9(new O); echo 'R|'; } o9();
                function o10() { $r = f10(new O); echo 'R'; } o10();
                """, "GDGDR|GDGDR|GDGDR|GDGDGDR|GDGDR|GDGDR|GDGDR|GDGDGDGDGDR|GDR|GDGDGDR");
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class A implements ArrayAccess {
                    function offsetExists($k): bool { return true; }
                    function offsetGet($k): mixed { echo 'G'; return new D; }
                    function offsetSet($k, $v): void {} function offsetUnset($k): void {}
                }
                function f1($o) { $t = $o[0] === null; $u = (bool)$o[1]; return $t; }
                function f2($o) { $i = 0; while ($o[0] && $i < 2) { $i++; } return $i; }
                function f3($o) { if ($o[0] == null) return 1; return 2; }
                function o1() { $r = f1(new A); echo 'R|'; } o1();
                function o2() { $r = f2(new A); echo 'R|'; } o2();
                function o3() { $r = f3(new A); echo 'R'; } o3();
                """, "GDGDR|GDGDGDR|GDR");
    }

    @Test void looseComparisonsCanCallToStringWhileALocalIsBorrowed() throws Exception {
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class S { function __toString(): string { $GLOBALS['v'] = null; echo 'M'; return 't'; } }
                class P { public $p; function __construct($p) { $this->p = $p; } }
                function fa(array $a, $s) { $x = $a[0]; $y = is_array($s) && $s[0] == 't'; return $x; }
                function fb(array $a, $s) { $x = $a[0]; $y = is_array($s) && $s[0] < 't'; return $x; }
                function fc(array $a, $s) { $x = $a[0]; $y = is_array($s) ? $s[0] == 't' : false; return $x; }
                function fd(array $a, array $s) { $x = $a[0]; $y = $s[0] == 't'; return $x; }
                function fd2(array $a, array $s) { $x = $a[0]; $y = $s[0] < 't'; return $x; }
                function fe(array $a, $s) { $x = $a[0]; $y = ($s == "abc"); return $x; }
                function ff(array $a, $s) { $x = $a[0]; $y = ($s < 'abc'); return $x; }
                function fg(array $a, $s) { $x = $a[0]; if ($s != 't') return null; return $x; }
                function fh(array $a, $s) { $x = $a[0]; $y = ($s >= 'abc') ? 1 : 2; return $x; }
                function fi(array $a, $s) { foreach ($a as $x) { if ($s == 'q') return null; } return $x; }
                function fj(array $a, array $s) { $x = $a[0]; $y = ($s == ['abc']); return $x; }
                function fk(array $a, $s, $t) { $x = $a[0]; $y = ($s == $t); return $x; }
                function fl(array $a, $s) { $x = $a[0]; $y = ($s <= 'abc'); $z = ($s > 'abc'); return $x; }
                function oa() { global $v; $v = new D; $a = [&$v]; $r = fa($a, [new S]); echo 'X|'; } oa();
                function ob() { global $v; $v = new D; $a = [&$v]; $r = fb($a, [new S]); echo 'X|'; } ob();
                function oc() { global $v; $v = new D; $a = [&$v]; $r = fc($a, [new S]); echo 'X|'; } oc();
                function od() { global $v; $v = new D; $a = [&$v]; $r = fd($a, [new S]); echo 'X|'; } od();
                function od2() { global $v; $v = new D; $a = [&$v]; $r = fd2($a, [new S]); echo 'X|'; } od2();
                function oe() { global $v; $v = new D; $a = [&$v]; $r = fe($a, new S); echo 'X|'; } oe();
                function of() { global $v; $v = new D; $a = [&$v]; $r = ff($a, new S); echo 'X|'; } of();
                function og() { global $v; $v = new D; $a = [&$v]; $r = fg($a, new S); echo 'X|'; } og();
                function oh() { global $v; $v = new D; $a = [&$v]; $r = fh($a, new S); echo 'X|'; } oh();
                function oi() { global $v; $v = new D; $a = [&$v]; $r = fi($a, new S); echo 'X|'; } oi();
                function oj() { global $v; $v = new D; $a = [&$v]; $r = fj($a, [new S]); echo 'X|'; } oj();
                function ok() { global $v; $v = new D; $a = [&$v]; $r = fk($a, [new S], ['abc']); echo 'X|'; } ok();
                function ok2() { global $v; $v = new D; $a = [&$v]; $r = fk($a, new P(new S), new P('abc')); echo 'X|'; } ok2();
                function ol() { global $v; $v = new D; $a = [&$v]; $r = fl($a, new S); echo 'X'; } ol();
                """, "MX|DMX|DMX|DMX|DMX|DMX|DMX|DMX|DMX|DMX|DMX|DMX|DMX|DMMXD");
        assertOracleRegression("""
                <?php
                class D { function __destruct() { echo 'D'; } }
                class S { function __toString(): string { echo 'M'; return 't'; } }
                function fn1(array $a, $s) { $x = $a[0]; $y = ($s == null); $z = ($s != false); $w = (true == $s); return $x; }
                function on1() { $v = new D; $a = [$v]; $v = null; $r = fn1($a, new S); echo 'X'; $r = null; echo '|'; } on1();
                function fn2(array $a, $s) { $x = $a[0]; $y = ($s == 'abc'); return $x; }
                function on2() { $v = new D; $a = [$v]; $v = null; $r = fn2($a, new S); echo 'X'; $r = null; echo '|'; } on2();
                function fn3(int $i, string $s) { return $i < 3 && $s == 'q'; }
                var_dump(fn3(1, 'q'), fn3(5, 'q'));
                """, "X|DMX|Dbool(true)\nbool(false)\n");
    }

    @Test void keptMagicValuesDieBeforeLaterReadsOfStateTheirDestructorChanges() throws Exception {
        // a reference element of a known array, then plain $this in a final class
        assertOracleRegression("""
                <?php
                class D { function __destruct() { $GLOBALS['g'] = 7; } }
                class O { function __get($n) { return new D; } }
                function f1($o, array $a) { return ($o->a === null) || $a[0]; }
                function f2($o, array $a) { $t = ($o->a === null) || $a[0] === 7; return $t; }
                function f3($o, array $a) { if ($o->a === null || $a[0]) return 'yes'; return 'no'; }
                function f4($o, array $a) { return ($o->a == null) ? 1 : $a[0]; }
                function o1() { global $g; $g = 0; $a = [&$g]; var_dump(f1(new O, $a)); } o1();
                function o2() { global $g; $g = 0; $a = [&$g]; var_dump(f2(new O, $a)); } o2();
                function o3() { global $g; $g = 0; $a = [&$g]; var_dump(f3(new O, $a)); } o3();
                function o4() { global $g; $g = 0; $a = [&$g]; var_dump(f4(new O, $a)); } o4();
                class E { function __destruct() { $GLOBALS['h']->x = 7; } }
                class P { function __get($n) { return new E; } }
                final class F { public $x = 0;
                    function m1($o) { if ($o->a === null || $this->x) { return 'yes'; } return 'no'; }
                    function m2($o) { return ($o->a === null) || $this->x; }
                    function m3($o) { $t = ($o->a === null) || $this->x === 7; return $t; }
                    function m4($o) { return ($o->a == null) ? 1 : $this->x; }
                }
                function p1() { global $h; $h = new F; var_dump($h->m1(new P)); } p1();
                function p2() { global $h; $h = new F; var_dump($h->m2(new P)); } p2();
                function p3() { global $h; $h = new F; var_dump($h->m3(new P)); } p3();
                function p4() { global $h; $h = new F; var_dump($h->m4(new P)); } p4();
                """, "bool(true)\nbool(true)\nstring(3) \"yes\"\nint(7)\nstring(3) \"yes\"\nbool(true)\nbool(true)\nint(7)\n");
    }

    @Test void keptMagicValuesDieBeforeLaterDiagnosticsAndReturnCoercion() throws Exception {
        // the buffer (no chunk size: its handler runs once, at the end) drops the file names, which differ
        assertOracleRegression("""
                <?php
                ob_start(function ($b) { return preg_replace('/\\s*(Warning|Deprecated): (.*?) in .*? on line \\d+\\s*/', '[$2]', $b); });
                class D { function __destruct() { echo 'D'; } }
                class O { function __get($n) { echo 'G'; return new D; } }
                function f1($o, array $a) { $t = ($o->a === null || $a['missing']); return $t; }
                function f2($o) { $t = ($o->a === null) || $missing; return $t; }
                function f3($o, $n) { $t = ($o->a == null) | ($n % 7); return $t; }
                function f4($o, array $a) { if ($o->a === null || $a['m']) return 1; return 2; }
                function f5($o, $n): int { return ($o->a === null) ? 0 : $n; }
                function o1() { $r = f1(new O, [1]); echo 'R|'; } o1();
                function o2() { $r = f2(new O); echo 'R|'; } o2();
                function o3() { $r = f3(new O, 1.5); echo 'R|'; } o3();
                function o4() { $r = f4(new O, [1]); echo 'R|'; } o4();
                function o5() { $r = f5(new O, 1.5); echo 'R'; } o5();
                """, "GD[Undefined array key \"missing\"]R|GD[Undefined variable $missing]R|"
                + "GD[Implicit conversion from float 1.5 to int loses precision]R|GD[Undefined array key \"m\"]R|"
                + "GD[Implicit conversion from float 1.5 to int loses precision]R");
    }

    @Test void chunkedOutputHandlersRunningOnDiagnosticsKeepBorrowedLocalsAlive() throws Exception {
        // after ob_end_clean() the same leaves run with no handler on their warnings
        assertOracleRegression("""
                <?php
                class D { function __destruct() { $GLOBALS['log'] .= 'D'; } }
                $log = '';
                function f1(array $a) { $x = $a[0]; $y = $a['missing']; return $x; }
                function f2(array $a, $n) { $x = $a[0]; $y = $n % 7; return $x; }
                function f3(array $a) { $x = $a[0]; $y = $undef; return $x; }
                function f4(array $a) { foreach ($a as $x) { $y = $a['nope']; } return $x; }
                function f5(array $a, $n) { $x = $a[0]; $y = $n + 1; return $x; }
                function o1() { global $v, $log; $v = new D; $a = [&$v]; $r = f1($a); $log .= 'X'; $r = null; $log .= 'Z|'; }
                function o2() { global $v, $log; $v = new D; $a = [&$v]; $r = f2($a, 1.5); $log .= 'X'; $r = null; $log .= 'Z|'; }
                function o3() { global $v, $log; $v = new D; $a = [&$v]; $r = f3($a); $log .= 'X'; $r = null; $log .= 'Z|'; }
                function o4() { global $v, $log; $v = new D; $a = [&$v]; $r = f4($a); $log .= 'X'; $r = null; $log .= 'Z|'; }
                function o5() { global $v, $log; $v = new D; $a = [&$v]; $r = f5($a, '5 apples'); $log .= 'X'; $r = null; $log .= 'Z|'; }
                function all() { o1(); o2(); o3(); o4(); o5(); }
                ob_start(function ($buf) { if ($buf !== '') { $GLOBALS['v'] = null; $GLOBALS['log'] .= 'C'; } return ''; }, 1);
                all();
                ob_end_clean();
                $log .= '/';
                ob_start(function ($buf) { return ''; });
                all();
                ob_end_clean();
                $v = null;
                echo $log, "\\n";
                """, "CXDZ|CXDZ|CXDZ|CXDZ|CXDZ|/XZ|DXZ|DXZ|DXZ|DXZ|D\n");
    }

    /** The leaf entry's one flag follows the error handler and the output buffer stack, and a request's end clears it. */
    @Test void leafEntryFlagFollowsErrorHandlersAndChunkedOutputHandlers() throws Exception {
        var flag = B1RequestContext.class.getDeclaredField("diagnosticsRunCode");
        flag.setAccessible(true);
        String[][] cases = {
                {"<?php ob_start(function ($b) { return $b; }, 1); ob_end_clean();", "false"},
                {"<?php ob_start(function ($b) { return $b; }, 1); $s = ob_get_clean();", "false"},
                {"<?php ob_start(function ($b) { return ''; }, 1); ob_end_flush();", "false"},
                {"<?php ob_start(function ($b) { return ''; }, 1); $s = ob_get_flush();", "false"},
                {"<?php set_error_handler(function () { return true; }); restore_error_handler();", "false"},
                {"<?php ob_start(function ($b) { return $b; }); ob_start(null, 1);", "false"},
                {"<?php ob_start(function ($b) { return ''; }, 1); ob_start(); ob_end_clean();", "true"},
                {"<?php ob_start(function ($b) { return ''; }, 1);", "true"},
                {"<?php set_error_handler(function () { return true; });", "true"},
                {"<?php set_error_handler(function () { return true; }); ob_start(function ($b) { return ''; }, 1); ob_end_clean();", "true"},
                {"<?php set_error_handler(function () { return true; }); set_error_handler(null); restore_error_handler(); restore_error_handler();", "false"},
        };
        for (String[] c : cases) {
            Path file = Files.createTempFile("w35-leafflag-", ".php");
            try {
                Files.writeString(file, c[0], StandardCharsets.UTF_8);
                var ctx = new B1RequestContext(new ByteArrayOutputStream());
                B1Object.release(ctx, B1Compiler.runScript(ctx, file, 7500));
                assertEquals(Boolean.parseBoolean(c[1]), flag.getBoolean(ctx), c[0]);
                ctx.shutdown();
                assertFalse(flag.getBoolean(ctx), "after shutdown: " + c[0]);
            } finally { Files.deleteIfExists(file); }
        }
    }

    /** A magic getter inside the leaf installs the error handler or a chunked output handler after the entry check; a
     * later diagnostic (also in a later loop iteration) runs it while the leaf compares an operand it would borrow. */
    @Test void leafCodeInstallingDiagnosticHandlersKeepsLaterOperandsAlive() throws Exception {
        String[][] installers = {
                {"set_error_handler(function () { $GLOBALS['owner']->p = null; $GLOBALS['log'] .= 'H'; return true; });",
                        "restore_error_handler();"},
                {"ob_start(function ($s) { if ($s !== '') { $GLOBALS['owner']->p = null; $GLOBALS['log'] .= 'H'; } return ''; }, 1);",
                        "ob_end_clean();"},
        };
        String[] bodies = {
                "function f($arm, $n) { $arm->start; return $this->p === $missing; }",
                "function f($arm, $n) { $r = false; for ($i = 0; $i < $n; $i++) {"
                        + " if ($i > 0) { $r = $this->p === $missing; } else { $arm->start; } } return $r; }",
        };
        for (String[] installer : installers) {
            for (String body : bodies) {
                assertOracleRegression("""
                        <?php
                        class D { function __destruct() { $GLOBALS['log'] .= 'D'; } }
                        class Arm { function __get($name) { INSTALL return null; } }
                        final class F { public $p; BODY }
                        function test() {
                            global $owner, $log;
                            $owner = new F; $owner->p = new D; $log = '';
                            $result = $owner->f(new Arm, 2);
                            UNINSTALL
                            echo $log;
                        }
                        test();
                        """.replace("UNINSTALL", installer[1]).replace("INSTALL", installer[0]).replace("BODY", body),
                        "HD");
            }
        }
    }

    @Test void integerSlowResultsKeepTheMixedFloatSlotInvariant() throws Exception {
        assertOracleRegression("""
                <?php
                function modf(int $a, int $b) { $r=$a%$b; $f=0.5; return $f*$r; }
                function leftf(int $a, int $b) { $r=$a<<$b; $f=0.5; return $f*$r; }
                function loopf() { $f=1.0; $s=0; for($i=0;$i<70;$i++) { $s=1<<$i; $f=$f+$s; } return [$f,$s]; }
                function rightf() { $f=1.5; $n=7; $s=64; $n=$n>>$s; $f=$f+$n; return $f; }
                function updatef() { $n=7; $n=$n%-1; $f=1.5; $f+=$n; return $f; }
                var_dump(modf(7,2),modf(7,-1),leftf(7,64),loopf()[1],rightf(),updatef());
                """, "float(0.5)\nfloat(0)\nfloat(0)\nint(0)\nfloat(1.5)\nfloat(1.5)\n");
    }

    @Test void outlinedConditionAssignmentsAreVerifiedAndReachTheCaller() throws Exception {
        assertOracleRegression("""
                <?php
                function f($flag,$x){if($flag){$a=func_get_args();if($x='changed')echo 'Y';}echo $x;}
                f(true,'orig');
                """, "Ychanged");
    }

    @Test void hashedIntegerHomeBucketComparesNumericValue() throws Exception {
        assertOracleRegression("""
                <?php
                function f($a,$k){return $a[$k]??'missing';}
                $a=[123456=>'found'];echo f($a,(int)'123456');
                """, "found");
    }

    @Test void propertyDimCopiesAndUniqueWritesExposeCountedEdges() throws Exception {
        assertOracleRegression("""
                <?php
                class D{function __destruct(){echo 'dtor|';}}
                class BoxI{public $p=[1,2,3];function drop(){unset($this->p[0]);}function put($o){$this->p[1]=$o;}}
                class BoxS{public $p=['a'=>1,'b'=>2];function drop(){unset($this->p['a']);}function put($o){$this->p['b']=$o;}}
                $b=new BoxI;$b->drop();$b->put(new D);unset($b);echo 'after|';
                $b=new BoxS;$b->drop();$b->put(new D);unset($b);echo 'after|';
                class NodeI{public $p=[0];function link(){unset($this->p[0]);$this->p[5]=$this;}}
                class NodeS{public $p=['a'=>0];function link(){unset($this->p['a']);$this->p['b']=$this;}}
                function mkI(){$n=new NodeI;$n->link();}function mkS(){$n=new NodeS;$n->link();}
                mkI();echo gc_collect_cycles(),'|';mkS();echo gc_collect_cycles();
                """, "dtor|after|dtor|after|2|2");
    }

    @Test void minusPrefixIntegerKeysStayCanonicalAcrossRequests() throws Exception {
        String php = """
                <?php
                $a=['-'=>1];$i=5;$k='-'.$i;echo isset([$k=>'v'][-5])?'yes|':'no|';
                $p='-';$a=[$p=>0];$a[$p . 1]=9;echo $a[-1]??'missing';
                """;
        assertOracleRegression(php, "yes|9");
        // B1Bytes.SINGLE is shared across these independent request contexts in the same JVM.
        assertEquals("yes|9", run(php));
        assertEquals("yes|9", run(php));
    }

    @Test void concatFusionPreservesStringConversionAndDiagnosticOrder() throws Exception {
        assertOracleRegression("""
                <?php
                class T{function __toString(){global $g;$g='new';return 'T';}}
                function f(){global $g;$g='old';$o=new T;return 'a'.$o.$g;}echo f(),'|';
                class S{function __toString(){$GLOBALS['v']='after';return 's';}}
                function refcat($o,&$v){return $o.'!'.$v;}$v='before';echo refcat(new S,$v),'|';
                set_error_handler(function($n,$s){echo str_contains($s,'Array to string')?'array|':'undef|';return true;});
                function warncat(){$a=[1];return 'x'.$a.$undef;}echo warncat();
                """, "aTnew|s!after|array|undef|xArray");
    }

    @Test void coldBranchWritesRemainLiveAtTheContinuation() throws Exception {
        assertOracleRegression("""
                <?php
                function f($b){if($b){$x=func_get_args();}echo isset($x)?'set':'lost';}
                function g($b){if($b){$x=func_get_args();}echo count($x);}
                f(true);g(true);
                """, "set1");
    }

    @Test void countedColdLocalsLiveUntilCallerExitIncludingExceptionUnwind() throws Exception {
        assertOracleRegression("""
                <?php
                class D{function __destruct(){echo 'D';}}
                function f($b){if($b){$x=func_get_args();$d=new D;}echo 'E';}f(true);
                function g($b){if($b){$x=func_get_args();$d=new D;throw new Exception;}echo 'bad';}
                try{g(true);}catch(Exception $e){echo 'C';}
                """, "EDDC");
    }

    @Test void borrowedLeafLocalsSurviveLaterMagicReads() throws Exception {
        String guarded = """
                <?php
                function guarded($a,$path,$default=null) {
                    if (!is_array($path) || 0 === count($path)) return $default;
                    foreach ($path as $key) {
                        if (!is_array($a)) return $default;
                        if (is_string($key) || is_int($key) || null === $key) {
                            if (isset($a[$key])) { $a=$a[$key]; continue; }
                            if (isset($key) && array_key_exists($key,$a)) { $a=$a[$key]; continue; }
                        }
                        return $default;
                    }
                    return $a;
                }
                """;
        IrUnit unit = PhpIrLowerer.lowerB1File("guarded.php", guarded.getBytes(StandardCharsets.UTF_8), x -> false, x -> false);
        var function = unit.functions().stream().filter(f -> f.name().equals("guarded")).findFirst().orElseThrow();
        B1Cfg cfg = B1CfgLowerer.lower(function);
        assertTrue(B1Analysis.pureLeaf(cfg, B1Analysis.facts(cfg), false), "guarded array traversal must keep borrowed leaf CVs");
        assertOracleRegression("""
                <?php
                class D{function __destruct(){echo 'D';}}
                class S{public $a;function __get($k){$this->a=null;echo 'M';}}
                function f($s){$x=$s->a;$y=$s->b;return $x;}
                function outer(){$s=new S;$s->a=new D;$x=f($s);echo 'X';}outer();
                class A implements ArrayAccess{
                    public $a;function offsetExists($k):bool{return true;}
                    function offsetGet($k):mixed{if($k===0)return $this->a;$this->a=null;echo 'M';return null;}
                    function offsetSet($k,$v):void{}function offsetUnset($k):void{}
                }
                function fa($s){$x=$s[0];$y=$s[1];return $x;}
                function oa(){$s=new A;$s->a=new D;$x=fa($s);echo 'X';}oa();
                """, "MXDMXD");
    }

    @Test void discardedMagicLeafValuesDrainBeforeTheNextStatement() throws Exception {
        assertOracleRegression("""
                <?php
                class D{function __destruct(){echo 'D';}}
                class O{function __get($n){echo 'G';return new D;}}
                function f($o){$o->a;return $o->b;}
                function outer(){$o=new O;$r=f($o);echo 'R';}outer();
                class A implements ArrayAccess{
                    function offsetExists($k):bool{return true;}
                    function offsetGet($k):mixed{echo 'G';return new D;}
                    function offsetSet($k,$v):void{}function offsetUnset($k):void{}
                }
                function fa($o){$o[0];return $o[1];}
                function oa(){$o=new A;$r=fa($o);echo 'R';}oa();
                """, "GDGRDGDGRD");
    }

    @Test void nextOnUnsetPropertyResolvesTheMagicPlaceOnce() throws Exception {
        assertOracleRegression("""
                <?php
                class S{public $p;function __get($k){echo 'G';return [[1,2]];}
                    function step($k){unset($this->p);return @next($this->p[$k]);}}
                echo (new S)->step(0);
                """, "G2");
    }

    @Test void frozenConstantStringsHaveNoLiveTailInEitherRestoredContext() throws Exception {
        String seed = "<?php $s=str_repeat('q',40).'!'; define('C',[$s=>$s,0=>$s]); $g=[$s=>$s]; $h=[$s=>$s]; unset($s);";
        String call = "<?php $s=C[0];$s.='A';echo substr($s,-2),'/',substr(C[0],-1),'|';";
        assertOracleRegression(seed + call.substring(5), "!A/!|");
        Path file = Files.createTempFile("w35-tail-seed-", ".php");
        Path callFile = Files.createTempFile("w35-tail-call-", ".php");
        try {
            Files.writeString(file, seed); Files.writeString(callFile, call);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, file, 7500));
            var tail = pl.codeloom.php.b1.runtime.B1Bytes.class.getDeclaredField("tail");
            tail.setAccessible(true);
            var frozen = ((pl.codeloom.php.b1.runtime.B1Array) base.globalValue("g")).freeze();
            assertNull(tail.get(frozen.keyAt(0)), "freeze retained a live key buffer");
            assertNull(tail.get(frozen.valueAt(0)), "freeze retained a live value buffer");
            B1Snapshot snapshot = base.freezePureData(); base.shutdown();
            var outA = new ByteArrayOutputStream(); var outB = new ByteArrayOutputStream();
            var a = new B1RequestContext(outA); var b = new B1RequestContext(outB);
            a.restoreFrom(snapshot); b.restoreFrom(snapshot);
            var ca = (pl.codeloom.php.b1.runtime.B1Array) a.constant("C");
            var cb = (pl.codeloom.php.b1.runtime.B1Array) b.constant("C");
            assertNull(tail.get(ca.keyAt(0)), "constant retained a live key buffer");
            var ha = (pl.codeloom.php.b1.runtime.B1Array) a.globalValue("h");
            var hb = (pl.codeloom.php.b1.runtime.B1Array) b.globalValue("h");
            assertNull(tail.get(ha.keyAt(0)), "snapshot A retained a live key buffer");
            assertNull(tail.get(hb.keyAt(0)), "snapshot B retained a live key buffer");
            assertNull(tail.get(ca.get(0L)), "context A constant retained a live append buffer");
            assertNull(tail.get(cb.get(0L)), "context B constant retained a live append buffer");
            B1Object.release(a, B1Compiler.runScript(a, callFile, 7500));
            B1Object.release(b, B1Compiler.runScript(b, callFile, 7500));
            a.shutdown(); b.shutdown();
            assertEquals("!A/!|", outA.toString(StandardCharsets.UTF_8));
            assertEquals("!A/!|", outB.toString(StandardCharsets.UTF_8));
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(callFile); }
    }

    /** assertOracleRegression for output with diagnostics: the file name (the oracle reads standard input) reads FILE. */
    private static void assertOracleRegressionDiagnostics(String source, String expected) throws Exception {
        assertEquals(expected, fileless(oracle(source)), "PHP 8.5.13 oracle");
        assertEquals(expected, fileless(run(source)), "default optimized mode");
        System.setProperty("b1.outlineBudget", "220");
        try {
            assertEquals(expected, fileless(run(source)), "mode b1.outlineBudget=220");
        } finally {
            System.clearProperty("b1.outlineBudget");
        }
    }
    private static String fileless(String output) { return output.replaceAll(" in .+? on line (\\d+)", " in FILE on line $1"); }

    /** A pure leaf borrows its arguments, so a call passing a temporary only it holds (a new object, an array
     * literal, a call's result) hands it over: the callee's frame path owns it, and a write to the parameter
     * releases it there, before the rest of the body reads what its destructor changed or prints a warning. */
    @Test void pureLeafParameterWritesReleaseOwnedTemporaryArguments() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class D {
                    public $n; public $o;
                    function __construct($n, $o = null) { $this->n = $n; $this->o = $o; }
                    function __destruct() { global $G; echo "D{$this->n} "; if ($this->o) { $this->o->p = 'changed'; } $G = 'changed'; }
                }
                final class F {
                    public $p = 'orig';
                    function m1($a) { $a = null; return $this->p; }
                    function m2($a, $b) { $a = $b; return $this->p; }
                    function m3($a, int $i) { $a = $i; return $i < 5 ? $this->p : 'big'; }
                    function m4($a, string $s) { $a = $s; return $this->p . $s; }
                }
                function g1($a, array $b) { $a = 0; return $b[0]; }
                function g2($a, array $b, int $i) { $a = $i; return $i == 1 ? $b[0] : null; }
                function e1($a, array $b) { $r = 0; foreach ($b as $a) { $r = $r + 1; } return $r + $undef; }
                function s1($a, array $b) { return (($a = null) === null) ? $b[0] : 1; }
                function s2($a, int $i) { $r = ''; while ($i > 0) { $a = $i; $i = $i - 1; $r = $r . $i . $nope; } return $r; }
                function t($name, $r) { echo "$name=", var_export($r, true), "\\n"; }
                function test() {
                    global $G;
                    $o = new F; t('m1', $o->m1(new D(1, $o)));
                    $o = new F; t('m2', $o->m2(new D(2, $o), 5));
                    $o = new F; t('m3', $o->m3(new D(3, $o), 1));
                    $o = new F; t('m4', $o->m4(new D(4, $o), 'x'));
                    $G = 'orig'; $arr = [&$G]; t('g1', g1(new D(5), $arr));
                    $G = 'orig'; $arr = [&$G]; t('g2', g2(new D(6), $arr, 1));
                    t('e1', e1(new D(7), [1, 2]));
                    t('s1', s1(new D(8), []));
                    t('s2', s2(new D(9), 2));
                    echo "end\\n";
                }
                test();
                """,
                "D1 m1='changed'\n"
                + "D2 m2='changed'\n"
                + "D3 m3='changed'\n"
                + "D4 m4='changedx'\n"
                + "D5 g1='changed'\n"
                + "D6 g2='changed'\n"
                + "D7 \n"
                + "Warning: Undefined variable $undef in FILE on line 16\n"
                + "e1=2\n"
                + "D8 \n"
                + "Warning: Undefined array key 0 in FILE on line 17\n"
                + "s1=NULL\n"
                + "D9 \n"
                + "Warning: Undefined variable $nope in FILE on line 18\n"
                + "\n"
                + "Warning: Undefined variable $nope in FILE on line 18\n"
                + "s2='10'\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $n; public $o; function __construct($n, $o = null) { $this->n = $n; $this->o = $o; }
                    function __destruct() { echo "D{$this->n} "; if ($this->o) $this->o->p = 'changed'; } }
                final class F { public $p = 'orig';
                    function m($a) { $a = null; return $this->p; }
                    static function s($a, $o) { $a = 1; return $o->p; } }
                class G { public $p = 'orig'; function m($a) { $a = null; return $this->p; } }
                function g($a, $o) { $a = 0; return $o->p; }
                function k($a) { $a = 0; return 1 + $nope; }
                function mk($o) { return new D(99, $o); }
                function t($name, $r) { echo "$name=", var_export($r, true), "\\n"; }
                function test() {
                    $o = new F; t('method', $o->m(new D(1, $o)));
                    $o = new F; t('static', F::s(new D(2, $o), $o));
                    $o = new F; $f = function ($a) use ($o) { $a = null; return $o->p; }; t('closure', $f(new D(3, $o)));
                    $o = new F; $fn = 'g'; t('strcall', $fn(new D(4, $o), $o));
                    $o = new F; t('callres', g(mk($o), $o));
                    $o = new G; t('nonfinal', $o->m(new D(10, $o)));
                    $o = new F; $arr = [new D(11, $o)]; t('dimcv', g($arr[0], $o)); $arr = null; echo "\\n";
                    t('k', k(new D(12)));
                    echo "end\\n";
                }
                test();
                """,
                "D1 method='changed'\n"
                + "D2 static='changed'\n"
                + "D3 closure='changed'\n"
                + "D4 strcall='changed'\n"
                + "D99 callres='changed'\n"
                + "D10 nonfinal='changed'\n"
                + "dimcv='orig'\n"
                + "D11 \n"
                + "D12 \n"
                + "Warning: Undefined variable $nope in FILE on line 9\n"
                + "k=1\n"
                + "end\n");
    }

    /** The frame path of a pure leaf (an error handler, a chunked output handler, a coerced argument) owns the
     * handed-over temporaries too. */
    @Test void ownedArgumentsOfAPureLeafAreReleasedOnItsFramePath() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "D{$this->n} "; } }
                function f1($a, array $b) { $a = null; return $b[0]; }
                function f3($a, int $i) { $a = $i; return $i . $undef; }
                function f4($a, string $s) { $a = false; return strlen($s) + $nope; }
                function t($name, $r) { echo "$name=", var_export($r, true), "\\n"; }
                function test() {
                    // the leaf entry is refused: an error handler is installed
                    set_error_handler(function ($no, $msg) { echo "[H:$msg] "; return true; });
                    t('h-f1', f1(new D(1), []));
                    t('h-f3', f3(new D(3), 7));
                    t('h-f4', f4(new D(4), "abc"));
                    restore_error_handler();
                    // the leaf entry is refused: an argument needs coercion
                    t('c-f3', f3(new D(13), "7"));
                    t('c-f4', f4(new D(14), 12));
                    // a chunked output handler
                    ob_start(function ($s) { return $s; }, 1);
                    t('o-f1', f1(new D(21), []));
                    ob_end_flush();
                    echo "end\\n";
                }
                test();
                """,
                "D1 [H:Undefined array key 0] h-f1=NULL\n"
                + "D3 [H:Undefined variable $undef] h-f3='7'\n"
                + "D4 [H:Undefined variable $nope] h-f4=3\n"
                + "D13 \n"
                + "Warning: Undefined variable $undef in FILE on line 4\n"
                + "c-f3='7'\n"
                + "D14 \n"
                + "Warning: Undefined variable $nope in FILE on line 5\n"
                + "c-f4=2\n"
                + "D21 \n"
                + "Warning: Undefined array key 0 in FILE on line 3\n"
                + "o-f1=NULL\n"
                + "end\n");
    }

    /** A return of a dead local moves it into the result. When the caller discards the result, php-src copies
     * nothing and frees the local in its CVs' order: leaveN, the longer leave and a leaf's leave release it there. */
    @Test void discardedResultsOfMovedLocalsAreReleasedInCvOrder() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "D{$this->n} "; } }
                function h1(array $a) { $x = $a[0]; $a = null; return $x; }
                function h2(array $a, $o) { $x = $a[0]; return $x; }
                function h3($a, $b, $c) { return $b; }
                function h4(array $a, int $i) { $x = $a[0]; $a = null; return $i == 1 ? $x : $nope; }
                function test() {
                    $r = h1([new D(11)]); echo "|h1 "; $r = null; echo "|r\\n";
                    h1([new D(12)]); echo "|h1d\\n";
                    h2([new D(13)], new D(14)); echo "|h2d\\n";
                    $r = h2([new D(15)], new D(16)); echo "|h2 "; $r = null; echo "|r\\n";
                    h3(new D(17), new D(18), new D(19)); echo "|h3d\\n";
                    $r = h3(new D(20), new D(21), new D(22)); echo "|h3 "; $r = null; echo "|r\\n";
                    $r = h4([new D(23), new D(24)], 1); echo "|h4 "; $r = null; echo "|r\\n";
                    $r = h4([new D(25), new D(26)], 2); echo "|h4 "; $r = null; echo "|r\\n";
                    echo "end\\n";
                }
                test();
                """,
                "|h1 D11 |r\n"
                + "D12 |h1d\n"
                + "D14 D13 |h2d\n"
                + "D16 |h2 D15 |r\n"
                + "D17 D18 D19 |h3d\n"
                + "D20 D22 |h3 D21 |r\n"
                + "D24 |h4 D23 |r\n"
                + "D26 \n"
                + "Warning: Undefined variable $nope in FILE on line 6\n"
                + "D25 |h4 |r\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "D{$this->n} "; } }
                function r1($a, $b) { $x = $b; return $x; }
                function r2($a) { $x = new D(0); $y = $a; return $y; }
                function r3() { $x = new D(30); $y = new D(31); return $x; }
                function r4($a) { $x = $a; echo "."; return $x; }
                final class C { public $q; function m($a) { $x = $a; $this->q = 1; return $x; } }
                function test() {
                    r1(new D(1), new D(2)); echo "|r1d\\n";
                    $r = r1(new D(3), new D(4)); echo "|r1 "; $r = null; echo "|\\n";
                    r2(new D(5)); echo "|r2d\\n";
                    r3(); echo "|r3d\\n";
                    $r = r3(); echo "|r3 "; $r = null; echo "|\\n";
                    r4(new D(6)); echo "|r4d\\n";
                    $c = new C; $c->m(new D(7)); echo "|md\\n";
                    $v = new D(8); r1($v, new D(9)); echo "|cv "; $v = null; echo "|\\n";
                    echo "end\\n";
                }
                test();
                """,
                "D1 D2 |r1d\n"
                + "D3 |r1 D4 |\n"
                + "D0 D5 |r2d\n"
                + "D30 D31 |r3d\n"
                + "D31 |r3 D30 |\n"
                + ".D6 |r4d\n"
                + "D7 |md\n"
                + "D9 |cv D8 |\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "D{$this->n} "; } }
                function w1($a, $b, $c, $d, $e, $f, $g) { $x = $g; $y = $a; return $y; }
                function w2($a, $b, $c, $d, $e, $f, $g, $k) { if ($k) { $x = $a; return $x; } $y = $b; return $y; }
                function w3($a, $b, $c, $d, $e, $f, $g) { $x = new D(70); return $x; }
                function w4($a, $b, $c, $d, $e, $f, $g) { $x = $d; echo "."; $z = new D(71); return $x; }
                function n2($a, $b) { $x = $a; $q = 1; return $x; }
                function test() {
                    w1(new D(1), new D(2), new D(3), new D(4), new D(5), new D(6), new D(7)); echo "|w1d\\n";
                    $r = w1(new D(1), new D(2), new D(3), new D(4), new D(5), new D(6), new D(7)); echo "|w1 "; $r = null; echo "|\\n";
                    w2(new D(11), new D(12), new D(13), new D(14), new D(15), new D(16), new D(17), true); echo "|w2t\\n";
                    w2(new D(21), new D(22), new D(23), new D(24), new D(25), new D(26), new D(27), false); echo "|w2f\\n";
                    w3(new D(31), new D(32), new D(33), new D(34), new D(35), new D(36), new D(37)); echo "|w3d\\n";
                    w4(new D(41), new D(42), new D(43), new D(44), new D(45), new D(46), new D(47)); echo "|w4d\\n";
                    $r = w4(new D(41), new D(42), new D(43), new D(44), new D(45), new D(46), new D(47)); echo "|w4 "; $r = null; echo "|\\n";
                    n2(new D(51), new D(52)); echo "|n2d\\n";
                    for ($i = 0; $i < 3; $i++) { w1(new D(1), 2, 3, 4, 5, 6, new D(7)); echo "|loop\\n"; }
                    echo "end\\n";
                }
                test();
                """,
                "D2 D3 D4 D5 D6 D7 D1 |w1d\n"
                + "D2 D3 D4 D5 D6 D7 |w1 D1 |\n"
                + "D12 D13 D14 D15 D16 D17 D11 |w2t\n"
                + "D21 D23 D24 D25 D26 D27 D22 |w2f\n"
                + "D31 D32 D33 D34 D35 D36 D37 D70 |w3d\n"
                + ".D41 D42 D43 D45 D46 D47 D44 D71 |w4d\n"
                + ".D41 D42 D43 D45 D46 D47 D71 |w4 D44 |\n"
                + "D52 D51 |n2d\n"
                + "D7 D1 |loop\n"
                + "D7 D1 |loop\n"
                + "D7 D1 |loop\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "D{$this->n} "; } }
                function lf2($a, $b) { $x = $b; $b = null; echo "."; return $x; }
                function lf3($a, $b, $c) { $x = $c; $c = null; echo "."; return $x; }
                function test() {
                    lf2(new D(1), new D(2)); echo "|lf2d\\n";
                    $r = lf2(new D(3), new D(4)); echo "|lf2 "; $r = null; echo "|\\n";
                    $v = new D(5); lf2($v, new D(6)); echo "|lf2cv "; $v = null; echo "|\\n";
                    lf3(new D(7), new D(8), new D(9)); echo "|lf3d\\n";
                    echo "end\\n";
                }
                test();
                """,
                ".D1 D2 |lf2d\n"
                + ".D3 |lf2 D4 |\n"
                + ".D6 |lf2cv D5 |\n"
                + ".D7 D8 D9 |lf3d\n"
                + "end\n");
    }

    /** WordPress's _wp_array_get (verbatim, tabs as spaces) stays a pure leaf: a temporary input array is handed
     * over and released where the function overwrites $input_array; variables passed as arguments stay borrowed. */
    @Test void wpArrayGetTakesOverATemporaryInputAndStaysAPureLeaf() throws Exception {
        String source = """
                <?php
                class D { function __destruct() { global $g; echo "D "; $g["k"] = "changed"; } }
                function _wp_array_get( $input_array, $path, $default_value = null ) {
                    // Confirm $path is valid.
                    if ( ! is_array( $path ) || 0 === count( $path ) ) {
                        return $default_value;
                    }

                    foreach ( $path as $path_element ) {
                        if ( ! is_array( $input_array ) ) {
                            return $default_value;
                        }

                        if ( is_string( $path_element )
                            || is_int( $path_element )
                            || null === $path_element
                        ) {
                            /*
                             * Check if the path element exists in the input array.
                             * We check with `isset()` first, as it is a lot faster
                             * than `array_key_exists()`.
                             */
                            if ( isset( $path_element, $input_array[ $path_element ] ) ) {
                                $input_array = $input_array[ $path_element ];
                                continue;
                            }

                            /*
                             * If `isset()` returns false, we check with `array_key_exists()`,
                             * which also checks for `null` values.
                             */
                            if ( isset( $path_element ) && array_key_exists( $path_element, $input_array ) ) {
                                $input_array = $input_array[ $path_element ];
                                continue;
                            }

                            return $default_value;
                        }
                        return $default_value;
                    }
                    return $input_array;
                }
                function test() {
                    global $g;
                    $g = ['k' => 'orig'];
                    $r = _wp_array_get(['a' => ['b' => &$g], 'x' => new D], ['a', 'b', 'k']);
                    echo "result=$r\\n";
                    $g = ['k' => 'orig'];
                    $keep = ['a' => ['b' => &$g], 'x' => new D];
                    $r = _wp_array_get($keep, ['a', 'b', 'k']);
                    echo "kept result=$r "; $keep = null; echo "\\n";
                }
                test();
                """;
        IrUnit unit = PhpIrLowerer.lowerB1File("a5.php", source.getBytes(StandardCharsets.UTF_8), x -> false, x -> false);
        var function = unit.functions().stream().filter(f -> f.name().equals("_wp_array_get")).findFirst().orElseThrow();
        B1Cfg cfg = B1CfgLowerer.lower(function);
        assertTrue(B1Analysis.pureLeaf(cfg, B1Analysis.facts(cfg), false), "_wp_array_get must stay a pure leaf");
        assertOracleRegressionDiagnostics(source,
                "D result=changed\n"
                + "kept result=orig D \n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D {
                    public $n; public $o;
                    function __construct($n, $o = null) { $this->n = $n; $this->o = $o; }
                    function __destruct() { global $G; echo "D{$this->n} "; if ($this->o) { $this->o->p = 'changed'; } $G = 'changed'; }
                }
                final class F {
                    public $p = 'orig';
                    function m1($a) { $a = null; return $this->p; }
                    function m3($a, int $i) { $a = $i; return $i < 5 ? $this->p : 'big'; }
                }
                function f1($a, array $b) { $a = null; return $b[0]; }
                function f3($a, int $i) { $a = $i; return $i . $undef; }
                function g2($a, array $b, int $i) { $a = $i; return $i == 1 ? $b[0] : null; }
                function e1($a, array $b) { $r = 0; foreach ($b as $a) { $r = $r + 1; } return $r + $undef; }
                function h2(array $a, $o) { $x = $a[0]; return $x; }
                function t($name, $r) { echo "$name=", var_export($r, true), "\\n"; }
                function test() {
                    global $G;
                    $o = new F; $d = new D(1, $o); t('m1', $o->m1($d)); $d = null; echo "|\\n";
                    $o = new F; $d = new D(3, $o); t('m3', $o->m3($d, 1)); $d = null; echo "|\\n";
                    $d = new D(4); t('f1', f1($d, [])); $d = null; echo "|\\n";
                    $d = new D(5); t('f3', f3($d, 7)); $d = null; echo "|\\n";
                    $G = 'orig'; $arr = [&$G]; $d = new D(6); t('g2', g2($d, $arr, 1)); $d = null; echo "|\\n";
                    $d = new D(7); t('e1', e1($d, [1, 2])); $d = null; echo "|\\n";
                    $arr = [new D(8)]; $d = new D(9); h2($arr, $d); echo "|h2d "; $d = null; $arr = null; echo "|\\n";
                    echo "end\\n";
                }
                test();
                """,
                "m1='orig'\n"
                + "D1 |\n"
                + "m3='orig'\n"
                + "D3 |\n"
                + "\n"
                + "Warning: Undefined array key 0 in FILE on line 12\n"
                + "f1=NULL\n"
                + "D4 |\n"
                + "\n"
                + "Warning: Undefined variable $undef in FILE on line 13\n"
                + "f3='7'\n"
                + "D5 |\n"
                + "g2='orig'\n"
                + "D6 |\n"
                + "\n"
                + "Warning: Undefined variable $undef in FILE on line 15\n"
                + "e1=2\n"
                + "D7 |\n"
                + "|h2d D9 D8 |\n"
                + "end\n");
    }

    /** A scalar-typed parameter's CV is not released by the fast leave: a failing check (TypeError,
     * ArgumentCountError, a throwing __toString or deprecation handler) releases the rejected argument and the
     * later unchecked ones, so they die with the exception's trace as in php-src. */
    @Test void scalarTypedParametersReleaseUncheckedArgumentsWhenACheckFails() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class P { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~P{$this->n} "; } }
                function helper() { return 1; }
                function leaf1(int $i) { return $i; }
                function leaf2(int $i, $o) { return $i; }
                function leaf3($o, int $i) { return $i; }
                function leaf4(string $s) { return $s; }
                function leaf5(array $a) { return 1; }
                function leaf6(int $i) { $i = 2; echo "x"; return $i; }
                function nonleaf1(int $i) { helper(); return $i; }
                function nonleaf2(int $i, $o) { helper(); return $i; }
                function untyped($i) { return $i + 1; }
                function t1() {
                    try { leaf1(new P(1)); } catch (TypeError $e) { echo "leaf1 caught "; $e = null; } echo "|\\n";
                    try { leaf2(new P(2), new P(3)); } catch (TypeError $e) { echo "leaf2 caught "; $e = null; } echo "|\\n";
                    try { leaf3(new P(4), new P(5)); } catch (TypeError $e) { echo "leaf3 caught "; $e = null; } echo "|\\n";
                    try { leaf4(new P(6)); } catch (TypeError $e) { echo "leaf4 caught "; $e = null; } echo "|\\n";
                    try { leaf5(new P(7)); } catch (TypeError $e) { echo "leaf5 caught "; $e = null; } echo "|\\n";
                    try { leaf6(new P(8)); } catch (TypeError $e) { echo "leaf6 caught "; $e = null; } echo "|\\n";
                }
                function t2() {
                    try { nonleaf1(new P(11)); } catch (TypeError $e) { echo "nonleaf1 caught "; $e = null; } echo "|\\n";
                    try { nonleaf2(new P(12), new P(13)); } catch (TypeError $e) { echo "nonleaf2 caught "; $e = null; } echo "|\\n";
                    try { untyped(new P(14)); } catch (TypeError $e) { echo "untyped caught "; $e = null; } echo "|\\n";
                    $p = new P(15);
                    try { leaf1($p); } catch (TypeError $e) { echo "leaf1 cv caught "; $e = null; } echo "|"; $p = null; echo "|\\n";
                    try { leaf1([new P(16)]); } catch (TypeError $e) { echo "leaf1 arr caught "; $e = null; } echo "|\\n";
                    try { leaf5("s"); } catch (TypeError $e) { echo "leaf5 str caught "; $e = null; } echo "|\\n";
                }
                t1(); t2(); echo "end\\n";
                """,
                "leaf1 caught ~P1 |\n"
                + "leaf2 caught ~P2 ~P3 |\n"
                + "leaf3 caught ~P4 ~P5 |\n"
                + "leaf4 caught ~P6 |\n"
                + "leaf5 caught ~P7 |\n"
                + "leaf6 caught ~P8 |\n"
                + "nonleaf1 caught ~P11 |\n"
                + "nonleaf2 caught ~P12 ~P13 |\n"
                + "untyped caught ~P14 |\n"
                + "leaf1 cv caught |~P15 |\n"
                + "leaf1 arr caught ~P16 |\n"
                + "leaf5 str caught |\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class P { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~P{$this->n} "; } }
                function two(int $i, string $s) { return $i . $s; }
                function nul(?int $i) { return $i; }
                function flt(float $f, bool $b) { return $f; }
                function opt(int $i = 3, $o = null) { return $i; }
                final class C { function m(int $i) { return $i; } static function s(string $s) { return $s; } }
                function t1() {
                    try { two(new P(1), new P(2)); } catch (TypeError $e) { echo "two caught "; $e = null; } echo "|\\n";
                    try { two(1, new P(3)); } catch (TypeError $e) { echo "two-2nd caught "; $e = null; } echo "|\\n";
                    try { nul(new P(4)); } catch (TypeError $e) { echo "nul caught "; $e = null; } echo "|\\n";
                    try { flt(new P(5), new P(6)); } catch (TypeError $e) { echo "flt caught "; $e = null; } echo "|\\n";
                    try { opt(new P(7)); } catch (TypeError $e) { echo "opt caught "; $e = null; } echo "|\\n";
                    try { opt([new P(8)], new P(9)); } catch (TypeError $e) { echo "opt-arr caught "; $e = null; } echo "|\\n";
                }
                function t2() {
                    $c = new C;
                    try { $c->m(new P(11)); } catch (TypeError $e) { echo "method caught "; $e = null; } echo "|\\n";
                    try { C::s(new P(12)); } catch (TypeError $e) { echo "static caught "; $e = null; } echo "|\\n";
                    $f = function (int $i) { return $i; };
                    try { $f(new P(13)); } catch (TypeError $e) { echo "closure caught "; $e = null; } echo "|\\n";
                    try { two(new P(14), 's'); } catch (TypeError $e) { echo "kept "; } echo "|"; $e = null; echo "|\\n";
                }
                t1(); t2(); echo "end\\n";
                """,
                "two caught ~P1 ~P2 |\n"
                + "two-2nd caught ~P3 |\n"
                + "nul caught ~P4 |\n"
                + "flt caught ~P5 ~P6 |\n"
                + "opt caught ~P7 |\n"
                + "opt-arr caught ~P8 ~P9 |\n"
                + "method caught ~P11 |\n"
                + "static caught ~P12 |\n"
                + "closure caught ~P13 |\n"
                + "kept |~P14 |\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class P { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~P{$this->n} "; } }
                class S { function __toString(): string { throw new Exception("ts"); } function __destruct() { echo "~S "; } }
                function two(int $i, string $s) { return $i . $s; }
                function str(string $s, $o) { return $s; }
                function five($a, $b, $c, int $d, string $e) { return $d; }
                function opt(int $i, ?string $s = null, $t = null) { return $i; }
                function fl(float $f) { return $f; }
                function t1() {
                    try { str(new S, new P(2)); } catch (Exception $e) { echo "tostring caught ", $e->getMessage(), " "; $e = null; } echo "|\\n";
                    try { five(new P(3), new P(4), new P(5), new P(6), new P(7)); } catch (TypeError $e) { echo "five caught "; $e = null; } echo "|\\n";
                    try { five(1, 2, 3, 4, new P(8)); } catch (TypeError $e) { echo "five-last caught "; $e = null; } echo "|\\n";
                    try { opt(new P(9), new P(10), new P(11)); } catch (TypeError $e) { echo "opt caught "; $e = null; } echo "|\\n";
                    try { opt(1, new P(12)); } catch (TypeError $e) { echo "opt-2 caught "; $e = null; } echo "|\\n";
                    try { fl([new P(13)]); } catch (TypeError $e) { echo "fl caught "; $e = null; } echo "|\\n";
                    set_error_handler(function ($no, $msg) { throw new Exception($msg); });
                    try { echo two(1.5, new P(14)); } catch (Exception $e) { echo "deprec caught "; $e = null; } echo "|\\n";
                    restore_error_handler();
                    try { echo two(1, "x"), " "; } catch (TypeError $e) { echo "no "; } echo "|\\n";
                }
                t1(); echo "end\\n";
                """,
                "tostring caught ts ~S ~P2 |\n"
                + "five caught ~P3 ~P4 ~P5 ~P6 ~P7 |\n"
                + "five-last caught ~P8 |\n"
                + "opt caught ~P9 ~P10 ~P11 |\n"
                + "opt-2 caught ~P12 |\n"
                + "fl caught ~P13 |\n"
                + "deprec caught ~P14 |\n"
                + "1x |\n"
                + "end\n");
    }

    /** A pure leaf borrows the arguments its caller's variables hold, but php-src sends each argument before it
     * evaluates the next one: a later argument or array item that assigns, calls PHP code (__toString, count, an
     * error handler) or warns can release the earlier value's last holder outside the send temporary. Such a call
     * hands its sends over, and the callee's write to the parameter then destroys the value inside the call. */
    @Test void laterArgumentsThatCanReleaseAnEarlierSendHandTheCallOver() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $o; function __construct($o) { $this->o = $o; } function __destruct() { $this->o->p = 'changed'; } }
                final class F { public $p = 'orig'; public $q;
                    function m2($a, $b) { $a = $b; return $this->p; }
                    function clear() { $this->q = null; return 1; }
                    function viaProperty() { $this->q = new D($this); return $this->m2($this->q, $this->clear() ? 1 : 2); }
                }
                function viaVariable() { $o = new F; $x = new D($o); return $o->m2($x, $x = null); }
                function test() {
                    $o = new F; echo $o->viaProperty(), "\\n";
                    echo viaVariable(), "\\n";
                }
                test();
                """,
                "changed\n"
                + "changed\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $o; function __construct($o){$this->o=$o;} function __destruct(){$this->o->state=1; echo 'D';} }
                final class B { public $state=0; function eat($a,$ignore){$a=null;return $this->state;} }
                function cv($o){ $d=new D($o); return $o->eat($d,$d=null); }
                echo cv(new B),"\\n";
                """,
                "D1\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // Pure-leaf callees only (final class methods reading $this->p, functions ending in a warning). A later argument
                // clears the holder of an earlier one. The third argument shows whether the value died at the assignment.
                class D { public $n; public $o; function __construct($n, $o = null) { $this->n = $n; $this->o = $o; }
                    function __destruct() { echo "D{$this->n} "; if ($this->o) $this->o->p = 'changed'; } }
                final class F { public $p = 'orig'; public $q; public $arr;
                    function m2($a, $b) { $a = $b; return $this->p; }
                    function m5($a, $b, $c) { $a = $b; return $c . '/' . $this->p; }
                    function clear() { $this->q = null; return 1; }
                    function clearArr() { $this->arr = null; return 1; }
                    function p1() { $this->q = new D(20, $this); return $this->m2($this->q, $this->clear() ? 1 : 2); }
                    function p2() { $this->q = new D(21, $this); return $this->m5($this->q, !$this->clear(), $this->p); }
                    function p3() { $this->q = new D(22, $this); return k2($this->q, $this->clear() == 1); }
                    function p4() { $this->q = new D(23, $this); return k1([$this->q, $this->clear() ? 1 : 2]); }
                    function p5() { $this->q = new D(24, $this); return k1([1, [$this->q, (int) $this->clear()]]); }
                    function p6() { $this->q = new D(25, $this); return k2($this->q, count([$this->clear()])); }
                    function p7() { $this->arr = [new D(26, $this)]; return k2($this->arr, $this->clearArr() ? 1 : 2); }
                    function p8() { $this->q = new D(27, $this); return k2($this->q ?? 5, $this->clear() ? 1 : 2); }
                    function p9() { $this->q = new D(28, $this); $f = 'k2'; return $f($this->q, $this->clear() ? 1 : 2); }
                    function p10() { $this->q = new D(29, $this); return F::s2($this->q, $this->clear() ? 1 : 2); }
                    static function s2($a, $b) { $a = 0; return 1 + $nope; }
                }
                function k1($a) { $a = 0; return 1 + $nope; }
                function k2($a, $b) { $a = 0; return 1 + $nope; }
                function clr() { global $H; $H = null; return 1; }
                function t($name, $r) { echo "$name=", var_export($r, true), "\\n"; }
                function cvs() {
                    $o = new F; $x = new D(1, $o); t('assign-null', $o->m2($x, $x = null));
                    $o = new F; $x = new D(2, $o); t('assign-3', $o->m5($x, $x = null, $o->p));
                    $x = new D(3); t('assign-k2', k2($x, $x = null));
                    $x = new D(4); t('array-lit', k1([$x, $x = null]));
                    $arr = [new D(5)]; t('dim-assign', k2($arr[0], ($arr = []) ? 1 : 2));
                    $x = new D(6); t('choose', k2($x, ($x = null) ? 1 : 2));
                    $x = new D(7); t('not', k2($x, !($x = null)));
                }
                function globals() {
                    global $H;
                    $o = new F; $H = new D(10, $o); t('global-choose', $o->m2($H, clr() ? 1 : 2));
                    $H = new D(11); t('global-k2', k2($H, !clr()));
                    $H = new D(12); t('global-arr', k1([$H, clr() ? 1 : 2]));
                }
                function props() {
                    $o = new F; t('p1', $o->p1());
                    $o = new F; t('p2', $o->p2());
                    $o = new F; t('p3', $o->p3());
                    $o = new F; t('p4', $o->p4());
                    $o = new F; t('p5', $o->p5());
                    $o = new F; t('p6', $o->p6());
                    $o = new F; t('p7', $o->p7());
                    $o = new F; t('p8', $o->p8());
                    $o = new F; t('p9', $o->p9());
                    $o = new F; t('p10', $o->p10());
                }
                cvs(); globals(); props(); echo "end\\n";
                """,
                "D1 assign-null='changed'\n"
                + "D2 assign-3='orig/changed'\n"
                + "D3 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "assign-k2=1\n"
                + "D4 \n"
                + "Warning: Undefined variable $nope in FILE on line 23\n"
                + "array-lit=1\n"
                + "D5 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "dim-assign=1\n"
                + "D6 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "choose=1\n"
                + "D7 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "not=1\n"
                + "D10 global-choose='changed'\n"
                + "D11 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "global-k2=1\n"
                + "D12 \n"
                + "Warning: Undefined variable $nope in FILE on line 23\n"
                + "global-arr=1\n"
                + "D20 p1='changed'\n"
                + "D21 p2='orig/changed'\n"
                + "D22 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "p3=1\n"
                + "D23 \n"
                + "Warning: Undefined variable $nope in FILE on line 23\n"
                + "p4=1\n"
                + "D24 \n"
                + "Warning: Undefined variable $nope in FILE on line 23\n"
                + "p5=1\n"
                + "D25 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "p6=1\n"
                + "D26 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "p7=1\n"
                + "D27 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "p8=1\n"
                + "D28 \n"
                + "Warning: Undefined variable $nope in FILE on line 24\n"
                + "p9=1\n"
                + "D29 \n"
                + "Warning: Undefined variable $nope in FILE on line 21\n"
                + "p10=1\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // A later argument that runs PHP code without a call in the source: __toString through strlen, a cast and a
                // concatenation, Countable::count, and an error handler run by a warning (which also puts the callee on its
                // frame path). Each clears the property that held an earlier argument.
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "D{$this->n} "; } }
                final class F implements Countable { public $q;
                    function __toString(): string { $this->q = null; return 'f'; }
                    function count(): int { $this->q = null; return 1; }
                    function a1() { $this->q = new D(1); return k2($this->q, strlen($this)); }
                    function a2() { $this->q = new D(2); return k2($this->q, (string) $this); }
                    function a3() { $this->q = new D(3); return k2($this->q, $this . 'x'); }
                    function a4() { $this->q = new D(4); return k2($this->q, count($this)); }
                    function a5() { $this->q = new D(5); return k2($this->q, $this == 'f'); }
                    function a6() { $this->q = new D(6); return k2($this->q, $undefined); }
                    function a7() { $this->q = new D(7); return k1([$this->q, $undefined]); }
                }
                function k1($a) { $a = 0; return 1 + $nope; }
                function k2($a, $b) { $a = 0; return 1 + $nope; }
                function t($name, $r) { echo "$name=", var_export($r, true), "\\n"; }
                function test() {
                    $o = new F; t('strlen', $o->a1());
                    $o = new F; t('cast', $o->a2());
                    $o = new F; t('concat', $o->a3());
                    $o = new F; t('count', $o->a4());
                    $o = new F; t('loose-eq', $o->a5());
                }
                function handled() {
                    global $O;
                    $O = new F;
                    set_error_handler(function ($no, $msg) { global $O; if ($O->q) { $O->q = null; } echo "[$msg] "; return true; });
                    t('handler', $O->a6());
                    t('handler-arr', $O->a7());
                    restore_error_handler();
                }
                test(); handled(); echo "end\\n";
                """,
                "D1 \n"
                + "Warning: Undefined variable $nope in FILE on line 18\n"
                + "strlen=1\n"
                + "D2 \n"
                + "Warning: Undefined variable $nope in FILE on line 18\n"
                + "cast=1\n"
                + "D3 \n"
                + "Warning: Undefined variable $nope in FILE on line 18\n"
                + "concat=1\n"
                + "D4 \n"
                + "Warning: Undefined variable $nope in FILE on line 18\n"
                + "count=1\n"
                + "D5 \n"
                + "Warning: Undefined variable $nope in FILE on line 18\n"
                + "loose-eq=1\n"
                + "[Undefined variable $undefined] D6 [Undefined variable $nope] handler=1\n"
                + "[Undefined variable $undefined] D7 [Undefined variable $nope] handler-arr=1\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // Round 7 fix: a later operand of the same call clears the holder of a value sent before it.
                class D { public $o; public $n; function __construct($o, $n) { $this->o = $o; $this->n = $n; }
                    function __destruct() { $this->o->p = "changed{$this->n}"; } }
                final class F { public $p = 'orig'; public $q;
                    function m2($a, $b) { $a = $b; return $this->p; }
                    function m3($a, $b, $c) { $a = $b; return $this->p; }
                    static function s2($a, $b) { $a = $b; return 'x'; }
                    function clear() { $this->q = null; return 1; }
                    function reset() { $this->p = 'orig'; }
                }
                function g($a, $b, $o) { $a = $b; return $o->p; }

                function run($label, $f) { echo $label, ': ', $f(), "\\n"; }

                $o = new F;
                run('nested', function () use ($o) { $o->reset(); $x = new D($o, 1); return $o->m2([$x, [1, $x = null]], 1); });
                run('coalesce-first', function () use ($o) { $o->reset(); $x = new D($o, 2); return $o->m2($x ?? 1, $x = null); });
                run('choose-first', function () use ($o) { $o->reset(); $x = new D($o, 3); $c = true; return $o->m2($c ? $x : 1, $x = null); });
                run('wrapped', function () use ($o) { $o->reset(); $x = new D($o, 4); return $o->m2([$x], $x = null); });
                run('coalesce-later', function () use ($o) { $o->reset(); $x = new D($o, 5); return $o->m2($x, ($x = null) ?? 1); });
                run('key-later', function () use ($o) { $o->reset(); $x = new D($o, 6); return $o->m2([$x, 'k' . ($x = null) => 1], 1); });
                run('third', function () use ($o) { $o->reset(); $x = new D($o, 7); $y = 1; return $o->m3($x, $y, $x = null); });
                run('func', function () use ($o) { $o->reset(); $x = new D($o, 8); return g($x, $x = null, $o); });
                run('func-cv', function () use ($o) { $o->reset(); $x = new D($o, 9); $y = 2; $r = g($x, $y, $o); $x = null; return $r; });
                run('prop-later', function () use ($o) { $o->reset(); $o->q = new D($o, 10); return $o->m2($o->q, $o->clear()); });
                run('elvis-first', function () use ($o) { $o->reset(); $x = new D($o, 11); return $o->m2($x ?: 1, $x = null); });
                run('choose-test', function () use ($o) { $o->reset(); $x = new D($o, 12); return $o->m2($x, ($x = null) ? 1 : 2); });
                run('array-two', function () use ($o) { $o->reset(); $x = new D($o, 13); $y = new D($o, 14); return $o->m2([$x, $y], $x = $y = null); });
                run('static', function () use ($o) { $o->reset(); $x = new D($o, 15); F::s2($x, $x = null); return $o->p; });
                run('literal-later', function () use ($o) { $o->reset(); $x = new D($o, 16); $r = $o->m2($x, 'lit'); $x = null; return $r; });
                echo "end\\n";
                """,
                "nested: changed1\n"
                + "coalesce-first: changed2\n"
                + "choose-first: changed3\n"
                + "wrapped: changed4\n"
                + "coalesce-later: changed5\n"
                + "key-later: changed6\n"
                + "third: changed7\n"
                + "func: changed8\n"
                + "func-cv: orig\n"
                + "prop-later: changed10\n"
                + "elvis-first: changed11\n"
                + "choose-test: changed12\n"
                + "array-two: changed14\n"
                + "static: changed15\n"
                + "literal-later: orig\n"
                + "end\n");
    }

    /** A failing parameter check whose exception was built before the call (thrown by an error handler or by
     * __toString), so its trace holds no argument: the arguments die after the callee's frame is unlinked, in CV
     * order, then the extra arguments, and a destructor's exception chains onto the pending one. */
    @Test void failedParameterChecksReleaseArgumentsInCvOrderAfterTheFrameIsUnlinked() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class T { public $n; function __construct($n) { $this->n = $n; }
                    function __destruct() { echo "~T{$this->n} "; throw new Exception("t{$this->n}"); } }
                function three(int $i, $m, string $s) { return $i . $s; }
                function test($pre) {
                    set_error_handler(function ($no, $msg) use ($pre) { throw $pre; });
                    try { three(1.5, new Q(1), new Q(2)); } catch (Exception $e) { echo "caught ", $e->getMessage(); $e = null; } echo "\\n";
                    try { three(1.5, new T(3), new T(4)); } catch (Exception $e) { echo "caught ", $e->getMessage(); $e = null; } echo "\\n";
                    echo "end\\n";
                }
                test(new Exception("pre"));
                """,
                "~Q1 ~Q2 caught pre\n"
                + "~T3 ~T4 caught t4\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // A failing parameter check whose exception does not hold the arguments (an exception object built earlier, thrown
                // by a deprecation handler or by __toString): the unchecked arguments are destroyed while the call unwinds.
                // Destructors throw, and print the frames they are called from.
                class T { public $n; function __construct($n) { $this->n = $n; }
                    function __destruct() { echo "~T{$this->n}["; $e = new Exception("t{$this->n}"); echo implode(" ", array_map(fn($f) => ($f["class"] ?? "") . ($f["type"] ?? "") . $f["function"] . "@" . ($f["line"] ?? "?"), $e->getTrace())), "] "; throw $e; } }
                class Q { public $n; function __construct($n) { $this->n = $n; }
                    function __destruct() { echo "~Q{$this->n}["; $e = new Exception("q"); echo implode(" ", array_map(fn($f) => ($f["class"] ?? "") . ($f["type"] ?? "") . $f["function"] . "@" . ($f["line"] ?? "?"), $e->getTrace())), "] "; } }
                class S { public $e; function __construct($e) { $this->e = $e; } function __toString(): string { throw $this->e; } }
                function two(int $i, string $s) { return $i . $s; }
                function three(int $i, $m, string $s) { return $i . $s; }
                function str(string $s, $o) { return $s; }
                function strs(string $s, int $i, float $f) { return $s; }
                function chain($e) { for ($p = $e; $p; $p = $p->getPrevious()) echo $p->getMessage(), ","; }
                function test($pre) {
                    set_error_handler(function ($no, $msg) use ($pre) { throw $pre; });
                    try { echo two(1.5, new T(1)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    try { echo three(1.5, new Q(2), new Q(3)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    try { echo three(1.5, new T(4), new T(5)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    restore_error_handler();
                    try { str(new S($pre), new Q(6)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    try { strs(new S($pre), new Q(7), new Q(8)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    try { strs(new S($pre), new T(9), new T(10)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    echo "end\\n";
                }
                test(new Exception("pre"));
                """,
                "~T1[T->__destruct@17 test@26] c:t1,pre,|\n"
                + "~Q2[Q->__destruct@18 test@26] ~Q3[Q->__destruct@18 test@26] c:pre,|\n"
                + "~T4[T->__destruct@19 test@26] ~T5[T->__destruct@19 test@26] c:t5,t4,pre,|\n"
                + "~Q6[Q->__destruct@21 test@26] c:pre,|\n"
                + "~Q7[Q->__destruct@22 test@26] ~Q8[Q->__destruct@22 test@26] c:pre,|\n"
                + "~T9[T->__destruct@23 test@26] ~T10[T->__destruct@23 test@26] c:t10,t9,pre,|\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // A failing parameter check whose exception does not hold the arguments (an exception object built earlier, thrown
                // by a deprecation handler or by __toString): the unchecked arguments are destroyed while the call unwinds.
                // Destructors throw, and print the frames they are called from.
                class T { public $n; function __construct($n) { $this->n = $n; }
                    function __destruct() { echo "~T{$this->n}["; $e = new Exception("t{$this->n}"); echo implode(" ", array_map(fn($f) => ($f["class"] ?? "") . ($f["type"] ?? "") . $f["function"] . "@" . ($f["line"] ?? "?"), $e->getTrace())), "] "; throw $e; } }
                class Q { public $n; function __construct($n) { $this->n = $n; }
                    function __destruct() { echo "~Q{$this->n}["; $e = new Exception("q"); echo implode(" ", array_map(fn($f) => ($f["class"] ?? "") . ($f["type"] ?? "") . $f["function"] . "@" . ($f["line"] ?? "?"), $e->getTrace())), "] "; } }
                class S { public $e; function __construct($e) { $this->e = $e; } function __toString(): string { throw $this->e; } }
                function two(int $i, string $s) { return $i . $s; }
                function three(int $i, $m, string $s) { return $i . $s; }
                function str(string $s, $o) { return $s; }
                function strs(string $s, int $i, float $f) { return $s; }
                function chain($e) { for ($p = $e; $p; $p = $p->getPrevious()) echo $p->getMessage(), ","; }
                function test($pre) {
                    set_error_handler(function ($no, $msg) use ($pre) { throw $pre; });
                    restore_error_handler();
                    try { str(new S($pre), new Q(6)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    try { strs(new S($pre), new Q(7), new Q(8)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    try { strs(new S($pre), new T(9), new T(10)); } catch (Exception $e) { echo "c:"; chain($e); $e = null; } echo "|\\n";
                    echo "end\\n";
                }
                test(new Exception("pre"));
                """,
                "~Q6[Q->__destruct@18 test@23] c:pre,|\n"
                + "~Q7[Q->__destruct@19 test@23] ~Q8[Q->__destruct@19 test@23] c:pre,|\n"
                + "~T9[T->__destruct@20 test@23] ~T10[T->__destruct@20 test@23] c:t10,t9,pre,|\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class P { function __destruct(){echo "a";} }
                class S {
                    public $e;
                    function __construct($e){$this->e=$e;}
                    function __toString(): string{throw $this->e;}
                    function __destruct(){echo "s";}
                }
                function f($a,string $b) { return $b; }
                function go(){
                    $prior=new Exception('prior');
                    try{ f(new P,new S($prior)); } catch (Throwable $e){echo '|',$e->getMessage(),"\\n";}
                }
                go();
                """,
                "as|prior\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D {
                    public $n; public $boom;
                    function __construct($n, $boom=false) { $this->n=$n; $this->boom=$boom; }
                    function __destruct() { echo $this->n; if ($this->boom) throw new Exception($this->n); }
                }
                class S {
                    public $e;
                    function __construct($e) { $this->e=$e; }
                    function __toString(): string { throw $this->e; }
                    function __destruct() { echo 's'; }
                }
                function reject($a,string $b,?int $c,$d,string $e) { return $b; }
                function traceit($e) { while ($e) { echo ':',$e->getMessage(); $e=$e->getPrevious(); } }
                function go() {
                    $prior=new Exception('prior');
                    try { reject(new D('a'),new S($prior),new D('c',true),new D('d'),new D('e',true)); }
                    catch (Throwable $e) { echo '|'; traceit($e); $e=null; }
                    echo "|done\\n";
                }
                go();
                """,
                "ascde|:e:c:prior|done\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // Round 7 fix: a failing parameter check whose exception was built before the call (so its trace holds no
                // argument): the arguments die after the frame is unlinked, in CV order, then the extra arguments.
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class T { public $n; function __construct($n) { $this->n = $n; }
                    function __destruct() { echo "~T{$this->n} "; throw new Exception("t{$this->n}"); } }
                class S { public $n; public $pre; function __construct($n, $pre) { $this->n = $n; $this->pre = $pre; }
                    function __toString(): string { throw $this->pre; }
                    function __destruct() { echo "~S{$this->n} "; } }
                class B { public $n; function __construct($n) { $this->n = $n; }
                    function __destruct() { echo "~B{$this->n}@" . implode(",", array_map(fn($f) => $f["function"], (new Exception)->getTrace())) . " "; } }

                function zero(int $i, $m, string $s) { return $i . $s; }
                function mid($a, int $b, $c, string $d, $e) { return 1; }
                function six($a, int $b, $c, $d, string $e, string $f) { return 1; }
                function seven($a, $b, $c, $d, $e, $f, int $g) { return 1; }
                function dflt(int $i, $m = null, string $s = 'x') { return 1; }
                function plain($a) { return 1; }
                function many($a, $b, $c, $d, $e) { return 1; }
                final class M {
                    function m(int $i, $m, string $s) { return 1; }
                    static function st($m, int $i, $n) { return 1; }
                }

                function chain($e) { $o = []; for (; $e; $e = $e->getPrevious()) $o[] = $e->getMessage(); return implode(':', $o); }

                function test($pre) {
                    set_error_handler(function ($no, $msg) use ($pre) { throw $pre; });
                    try { zero(1.5, new Q(1), new Q(2)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|zero\\n";
                    try { mid(new Q(1), 2, new Q(3), new S(4, $pre), new Q(5)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|mid\\n";
                    try { six(new Q(1), 2, new Q(3), new Q(4), "s", new S(6, $pre)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|six\\n";
                    try { six(new Q(1), 2, new Q(3), new Q(4), new S(5, $pre), new Q(6)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|six5\\n";
                    try { seven(new Q(1), new Q(2), new Q(3), new Q(4), new Q(5), new Q(6), 1.5); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|seven\\n";
                    try { zero(1.5, new Q(1), new Q(2), new Q(98), new Q(99)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|extras\\n";
                    try { dflt(1.5, new Q(1)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|dflt\\n";
                    try { zero(1.5, new T(1), new T(2), new T(3)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|throwing\\n";
                    try { mid(new T(1), 2, new T(3), new S(4, $pre), new T(5)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|midthrow\\n";
                    restore_error_handler();
                }
                function test2($pre) {
                    set_error_handler(function ($no, $msg) use ($pre) { throw $pre; });
                    $m = new M;
                    try { $m->m(1.5, new Q(1), new Q(2)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|method\\n";
                    try { M::st(new Q(1), 1.5, new Q(2)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|static\\n";
                    $cl = function (int $i, $m, string $s) { return 1; };
                    try { $cl(1.5, new Q(1), new Q(2)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|closure\\n";
                    try { zero(1.5, new B(1), new B(2)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|trace\\n";
                    restore_error_handler();
                }
                function test3($pre) {
                    set_error_handler(function ($no, $msg) use ($pre) { throw $pre; });
                    // the pooled frame after a failed check: nothing stale is released by the next calls at that depth
                    for ($k = 0; $k < 3; $k++) {
                        try { mid(new Q(1), 2, new Q(3), new S(4, $pre), new Q(5)); } catch (Exception $e) { $e = null; }
                        echo "|";
                        plain(new Q(7)); echo "a ";
                        many(new Q(8), new Q(9), 1, 2, new Q(10)); echo "b ";
                        zero(1, new Q(11), "x"); echo "c ";
                        mid(new Q(12), 2, 3, "d", new Q(13)); echo "d\\n";
                    }
                    restore_error_handler();
                    // TypeError: the exception's trace holds the arguments
                    try { mid(new Q(1), 2, new Q(3), [], new Q(5)); } catch (TypeError $e) { echo "te "; $e = null; } echo "|te\\n";
                    echo "end\\n";
                }
                test(new Exception("pre"));
                test2(new Exception("pre"));
                test3(new Exception("pre"));
                """,
                "~Q1 ~Q2 c:pre|zero\n"
                + "~Q1 ~Q3 ~S4 ~Q5 c:pre|mid\n"
                + "~Q1 ~Q3 ~Q4 ~S6 c:pre|six\n"
                + "~Q1 ~Q3 ~Q4 ~S5 ~Q6 c:pre|six5\n"
                + "~Q1 ~Q2 ~Q3 ~Q4 ~Q5 ~Q6 c:pre|seven\n"
                + "~Q1 ~Q2 ~Q98 ~Q99 c:pre|extras\n"
                + "~Q1 c:pre|dflt\n"
                + "~T1 ~T2 ~T3 c:t3:t2:t1:pre|throwing\n"
                + "~T1 ~T3 ~S4 ~T5 c:t5:t3:t1:pre|midthrow\n"
                + "~Q1 ~Q2 c:pre|method\n"
                + "~Q1 ~Q2 c:pre|static\n"
                + "~Q1 ~Q2 c:pre|closure\n"
                + "~B1@__destruct,test2 ~B2@__destruct,test2 c:pre|trace\n"
                + "~Q1 ~Q3 ~S4 ~Q5 |~Q7 a ~Q8 ~Q9 ~Q10 b ~Q11 c ~Q12 ~Q13 d\n"
                + "~Q1 ~Q3 ~S4 ~Q5 |~Q7 a ~Q8 ~Q9 ~Q10 b ~Q11 c ~Q12 ~Q13 d\n"
                + "~Q1 ~Q3 ~S4 ~Q5 |~Q7 a ~Q8 ~Q9 ~Q10 b ~Q11 c ~Q12 ~Q13 d\n"
                + "te ~Q1 ~Q3 ~Q5 |te\n"
                + "end\n");
    }

    /** A pure leaf borrows the arguments its caller's variables hold. PHP code that runs inside the callee after
     * the sends (__toString for a string parameter, an error handler for a coercion or an operator's diagnostic)
     * can release the caller's holder: a string parameter makes the function an ordinary one, and while a
     * diagnostic can run code the caller moves its arguments, so the parameter write destroys the value inside. */
    @Test void calleeCodeAfterTheSendsReleasesAPureLeafsArgumentInsideTheCall() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class D { public $o; function __construct($o) { $this->o = $o; } function __destruct() { $this->o->p = 'changed'; } }
                class St { public $h; function __construct($h) { $this->h = $h; } function __toString(): string { $this->h->q = null; return "s"; } }
                final class F { public $p = 'orig'; public $q;
                    function ms($a, string $s) { $a = $s; return $this->p; }
                    function mod($a, $n) { $x = $n % 2; $a = $x; return $this->p; }
                    function viaToString($st) { $this->q = new D($this); return $this->ms($this->q, $st); }
                    function viaHandler($n) { $this->p = 'orig'; $this->q = new D($this); return $this->mod($this->q, $n); }
                }
                function test() {
                    $o = new F;
                    echo $o->viaToString(new St($o)), "\\n";
                    set_error_handler(function () use ($o) { $o->q = null; return true; });
                    echo $o->viaHandler(3.5), "\\n";
                    restore_error_handler();
                }
                test();
                """,
                "changed\n"
                + "changed\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R8: which operations in a pure leaf's body or parameter list run PHP code after the sends.
                class D { public $o; public $n; function __construct($o, $n) { $this->o = $o; $this->n = $n; }
                    function __destruct() { $this->o->p = "changed{$this->n}"; } }
                class St { public $h; function __construct($h) { $this->h = $h; }
                    function __toString(): string { $this->h->q = null; return "7"; } }
                final class F { public $p = 'orig'; public $q;
                    function add($a, $n) { $x = $n + 1; $a = $x; return $this->p; }
                    function mul($a, $n) { $x = $n * 2; $a = $x; return $this->p; }
                    function shl($a, $n) { $x = $n << 1; $a = $x; return $this->p; }
                    function bor($a, $n) { $x = $n | 1; $a = $x; return $this->p; }
                    function mod($a, $n) { $x = $n % 2; $a = $x; return $this->p; }
                    function neg($a, $n) { $x = -$n; $a = $x; return $this->p; }
                    function inc($a, $n) { $n++; $a = $n; return $this->p; }
                    function cmp($a, $n) { $x = $n < 5; $a = $x; return $this->p; }
                    function cat($a, $n) { $x = $n . 'x'; $a = $x; return $this->p; }
                    function tInt($a, int $n) { $a = $n; return $this->p; }
                    function tFloat($a, float $n) { $a = $n; return $this->p; }
                    function tBool($a, bool $n) { $a = $n; return $this->p; }
                    function tStr($a, string $n) { $a = $n; return $this->p; }
                    function tNStr($a, ?string $n) { $a = $n; return $this->p; }
                    function tUnion($a, int|string $n) { $a = $n; return $this->p; }
                    function tRet($a, $n): int { $a = null; return $n; }
                    function go_add($v) { return $this->add($this->q, $v); }
                    function go_mul($v) { return $this->mul($this->q, $v); }
                    function go_shl($v) { return $this->shl($this->q, $v); }
                    function go_bor($v) { return $this->bor($this->q, $v); }
                    function go_mod($v) { return $this->mod($this->q, $v); }
                    function go_neg($v) { return $this->neg($this->q, $v); }
                    function go_cmp($v) { return $this->cmp($this->q, $v); }
                    function go_cat($v) { return $this->cat($this->q, $v); }
                    function go_tInt($v) { return $this->tInt($this->q, $v); }
                    function go_tFloat($v) { return $this->tFloat($this->q, $v); }
                    function go_tBool($v) { return $this->tBool($this->q, $v); }
                    function go_tStr($v) { return $this->tStr($this->q, $v); }
                    function go_tNStr($v) { return $this->tNStr($this->q, $v); }
                    function go_tUnion($v) { return $this->tUnion($this->q, $v); }
                    function go_tRet($v) { return $this->tRet($this->q, $v); }
                    function go_inc($v) { return $this->inc($this->q, $v); }
                }
                function reset_q($o, $n) { $o->q = null; $o->p = 'orig'; $o->q = new D($o, $n); }
                function test2() {
                    $o = new F; $st = new St($o);
                    set_error_handler(function ($no, $msg) use ($o) { $o->q = null; return true; });
                    reset_q($o, 1); $v = "5 apples"; echo "add: ", $o->go_add($v), "\\n";
                    reset_q($o, 2); $v = "5 apples"; echo "mul: ", $o->go_mul($v), "\\n";
                    reset_q($o, 3); $v = 1.5; echo "shl: ", $o->go_shl($v), "\\n";
                    reset_q($o, 4); $v = 1.5; echo "bor: ", $o->go_bor($v), "\\n";
                    reset_q($o, 5); $v = 3.5; echo "mod: ", $o->go_mod($v), "\\n";
                    reset_q($o, 6); $v = "5 apples"; echo "neg: ", $o->go_neg($v), "\\n";
                    reset_q($o, 7); $v = "5 apples"; echo "cmp: ", $o->go_cmp($v), "\\n";
                    reset_q($o, 8); $v = [1]; echo "cat: ", $o->go_cat($v), "\\n";
                    reset_q($o, 9); $v = 1.5; echo "tInt: ", $o->go_tInt($v), "\\n";
                    reset_q($o, 10); $v = "5 apples"; try { echo "tInt-str: ", $o->go_tInt($v), "\\n"; } catch (TypeError $e) { echo "te ", $o->p, "\\n"; $e = null; }
                    reset_q($o, 11); $v = "1e1000"; echo "tFloat: ", $o->go_tFloat($v), "\\n";
                    reset_q($o, 12); $v = "x"; echo "tBool: ", $o->go_tBool($v), "\\n";
                    reset_q($o, 18); $v = "5 apples"; echo "inc: ", $o->go_inc($v), "
                ";
                    reset_q($o, 16); $v = 1.5; try { echo "tRet: ", $o->go_tRet($v), " ", $o->p, "\\n"; } catch (TypeError $e) { echo "te ", $o->p, "\\n"; $e = null; }
                    restore_error_handler();
                    reset_q($o, 13); echo "tStr: ", $o->go_tStr($st), "\\n";
                    reset_q($o, 14); echo "tNStr: ", $o->go_tNStr($st), "\\n";
                    reset_q($o, 15); echo "tUnion: ", $o->go_tUnion($st), "\\n";
                    reset_q($o, 17); $v = 5; echo "ok: ", $o->go_tInt($v), " "; $o->q = null; echo $o->p, "\\n";
                    echo "end\\n";
                }
                test2();
                """,
                "add: changed1\n"
                + "mul: changed2\n"
                + "shl: changed3\n"
                + "bor: changed4\n"
                + "mod: changed5\n"
                + "neg: changed6\n"
                + "cmp: orig\n"
                + "cat: changed8\n"
                + "tInt: changed9\n"
                + "tInt-str: te orig\n"
                + "tFloat: orig\n"
                + "tBool: orig\n"
                + "inc: changed18\n"
                + "tRet: 1 changed16\n"
                + "tStr: changed13\n"
                + "tNStr: changed14\n"
                + "tUnion: changed15\n"
                + "ok: orig changed17\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R8 fix: a pure leaf with a string parameter that overwrites another parameter. __toString (run by the string
                // parameter's coercion, after the sends) releases the caller's holder of the earlier argument; the overwrite then
                // destroys it inside the call, before the callee reads what the destructor changed. Each form of parameter write
                // a pure leaf admits, and the no-write control.
                class D { public $o; function __construct($o) { $this->o = $o; } function __destruct() { $this->o->p = 'changed'; } }
                class St { public $h; function __construct($h) { $this->h = $h; } function __toString(): string { $this->h->q = null; return "s"; } }
                final class F {
                    public $q;
                    public $p = 'orig';
                    function direct($a, string $s) { $a = 1; return $this->p; }
                    function chain($a, string $s) { $x = $a = 2; return $this->p; }
                    function each($a, string $s, $list) { foreach ($list as $a) { } return $this->p; }
                    function eachKey($a, string $s, $list) { foreach ($list as $a => $v) { } return $this->p; }
                    function branch($a, string $s, $c) { if ($c) { $a = null; } return $this->p; }
                    function later(string $s, $a) { $a = 3; return $this->p; }
                    function none($a, string $s) { return $this->p; }
                    function t($st) {
                        $this->p = 'orig'; $this->q = new D($this); echo $this->direct($this->q, $st), " ", $this->p, " |direct\\n";
                        $this->p = 'orig'; $this->q = new D($this); echo $this->chain($this->q, $st), " ", $this->p, " |chain\\n";
                        $this->p = 'orig'; $this->q = new D($this); echo $this->each($this->q, $st, [7]), " ", $this->p, " |each\\n";
                        $this->p = 'orig'; $this->q = new D($this); echo $this->eachKey($this->q, $st, [7]), " ", $this->p, " |eachKey\\n";
                        $this->p = 'orig'; $this->q = new D($this); echo $this->branch($this->q, $st, true), " ", $this->p, " |branch\\n";
                        $this->p = 'orig'; $this->q = new D($this); echo $this->branch($this->q, $st, false), " ", $this->p, " |branch-no\\n";
                        $this->p = 'orig'; $this->q = new D($this); echo $this->later($st, $this->q), " ", $this->p, " |later\\n";
                        $this->p = 'orig'; $this->q = new D($this); echo $this->none($this->q, $st), " ", $this->p, " |none\\n";
                    }
                }
                function test() {
                    $o = new F;
                    $st = new St($o);
                    $o->t($st);
                    echo "end\\n";
                }
                test();
                """,
                "changed changed |direct\n"
                + "changed changed |chain\n"
                + "changed changed |each\n"
                + "changed changed |eachKey\n"
                + "changed changed |branch\n"
                + "orig changed |branch-no\n"
                + "changed changed |later\n"
                + "orig changed |none\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R8 fix: __toString of a string parameter in a pure leaf that does not write its parameters releases the caller's
                // holder of an earlier borrowed argument: the callee's CV is then its last holder, freed at the callee's leave.
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~D{$this->n} "; } }
                class St { public $h; function __construct($h) { $this->h = $h; } function __toString(): string { $this->h->q = null; echo "ts "; return "s"; } }
                class St2 { public $h; function __construct($h) { $this->h = $h; } function __toString(): string { $this->h->q = null; throw new Exception("x"); } }
                final class F {
                    public $q;
                    function nw($a, string $s) { return "r"; }
                    function nw2(string $s, $a) { return $s; }
                    function nwl($a, string $s) { $x = $a; return "r"; }
                    function nwt($a, string $s): int { return 1; }
                    function other() { echo "other "; return "o"; }
                    function t1($st) { $this->q = new D(1); echo $this->nw($this->q, $st), " after\\n"; }
                    function t2($st) { $this->q = new D(2); echo $this->nw($this->q, $st) . $this->other(), " after\\n"; }
                    function t3($st) { $this->q = new D(3); $r = [$this->nw($this->q, $st), $this->other()]; echo implode(",", $r), " after\\n"; }
                    function t4($st) { $this->q = new D(4); echo $this->nw2($st, $this->q), " after\\n"; }
                    function t5($st) { $this->q = new D(5); echo $this->nwl($this->q, $st), " after\\n"; }
                    function t6($st) { $this->q = new D(6); try { echo $this->nwt($this->q, $st); } catch (Throwable $e) { echo "c "; } echo " after\\n"; }
                    function t7($st) { $this->q = new D(7); try { echo $this->nw($this->q, $st); } catch (Exception $e) { echo "c "; $e = null; } echo " after\\n"; }
                    function t8($st) { $this->q = new D(8); echo strlen($this->nw($this->q, $st)) + strlen($this->other()), " after\\n"; }
                }
                function test() {
                    $o = new F;
                    $st = new St($o);
                    $o->t1($st); $o->t2($st); $o->t3($st); $o->t4($st); $o->t5($st); $o->t6($st);
                    $s2 = new St2($o);
                    $o->t7($s2);
                    $o->t8($st);
                    echo "end\\n";
                }
                test();
                """,
                "ts ~D1 r after\n"
                + "ts ~D2 other ro after\n"
                + "ts ~D3 other r,o after\n"
                + "ts ~D4 s after\n"
                + "ts ~D5 r after\n"
                + "ts ~D6 1 after\n"
                + "c ~D7  after\n"
                + "ts ~D8 other 2 after\n"
                + "end\n");
    }

    /** A default value that throws (a missing class constant) while a later scalar-typed parameter passed by name
     * still holds its raw argument: php-src frees every CV in order when the call unwinds, not at request end. */
    @Test void aThrowingDefaultValueReleasesLaterParametersInCvOrder() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class Kc { const YES = 1; }
                function nc($a, $d = Kc::NOPE, string $s = 'x') { return 1; }
                function test() {
                    try { call_user_func_array('nc', ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; }
                    echo "|after\\n";
                }
                test();
                echo "end\\n";
                """,
                "E ~Q1 ~Q2 |after\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R8: a default value that throws while a later scalar-typed parameter (passed by name) still holds its raw
                // argument: php-src frees every CV when the call unwinds.
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class St { public $n; function __construct($n) { $this->n = $n; } function __toString(): string { return "st"; }
                    function __destruct() { echo "~St{$this->n} "; } }
                class Kc { const YES = 1; }
                final class M {
                    function m($a, $d = Kc::NOPE, string $s = 'x') { return 1; }
                    static function st($a, $d = Kc::NOPE, float $f = 1.0) { return 1; }
                }
                function nc($a, $d = Kc::NOPE, string $s = 'x') { return 1; }
                function ni($a, $d = Kc::NOPE, int $i = 0) { return 1; }
                function nb($d = Kc::NOPE, bool $b = false, ?int $n = null) { return 1; }
                function n6($a, $b, $c, $d = Kc::NOPE, $e = null, string $s = 'x', int $i = 0) { return 1; }
                function okd($a, $d = 5, string $s = 'x') { return $s; }

                function test() {
                    try { call_user_func_array('nc', ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|nc\\n";
                    try { call_user_func_array('nc', ['a' => new Q(1), 's' => new St(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|nc-stringable\\n";
                    try { call_user_func_array('ni', ['a' => new Q(1), 'i' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|ni\\n";
                    try { call_user_func_array('ni', ['a' => new Q(1), 'i' => [new Q(2)]]); } catch (Error $e) { echo "E "; $e = null; } echo "|ni-array\\n";
                    try { call_user_func_array('nb', ['b' => new Q(1), 'n' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|nb\\n";
                    try { call_user_func_array('n6', [new Q(1), new Q(2), new Q(3), 's' => new Q(6), 'i' => new Q(7)]); } catch (Error $e) { echo "E "; $e = null; } echo "|n6\\n";
                    try { call_user_func_array([new M, 'm'], ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|method\\n";
                    try { call_user_func_array(['M', 'st'], ['a' => new Q(1), 'f' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|static\\n";
                    echo call_user_func_array('okd', ['a' => new Q(1), 's' => 'v']), "|ok\\n";
                    try { call_user_func_array('okd', ['a' => new Q(1), 's' => new Q(2)]); } catch (TypeError $e) { echo "te "; $e = null; } echo "|te\\n";
                    echo "end\\n";
                }
                test();
                """,
                "E ~Q1 ~Q2 |nc\n"
                + "E ~Q1 ~St2 |nc-stringable\n"
                + "E ~Q1 ~Q2 |ni\n"
                + "E ~Q1 ~Q2 |ni-array\n"
                + "E ~Q1 ~Q2 |nb\n"
                + "E ~Q1 ~Q2 ~Q3 ~Q6 ~Q7 |n6\n"
                + "E ~Q1 ~Q2 |method\n"
                + "E ~Q1 ~Q2 |static\n"
                + "~Q1 v|ok\n"
                + "te ~Q1 ~Q2 |te\n"
                + "end\n");
    }

    /** Binding a Stringable object to a string parameter replaces the parameter with the coerced string. When
     * __toString released the caller's holder of that object (or of another argument), php-src destroys it right
     * then, before the body runs, even if the body never writes a parameter: so a string parameter makes the
     * function an ordinary one, and the frame path owns its arguments. */
    @Test void readOnlyStringParametersDestroyACoercedArgumentBeforeTheBodyRuns() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                // R9: the first argument's __toString releases the holder of the second, which the body never writes.
                class S {
                    public $h,$n;
                    function __construct($h,$n) { $this->h=$h; $this->n=$n; }
                    function __toString():string { if($this->n===1) $this->h->other=null; echo $this->n; return "x"; }
                    function __destruct() { if($this->n===2) { echo "D"; $this->h->p="after"; } }
                }
                final class H {
                    public $other,$p="before";
                    function read(string $one,string $two) { return $this->p; }
                    function go($first,&$second) { echo $this->read($first,$second),"\\n"; }
                }
                $h=new H; $h->other=new S($h,2); $h->go(new S($h,1),$h->other);
                """,
                "12Dafter\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R9: __toString releases the holder of the coerced object itself.
                class S {
                    public $h;
                    function __construct($h) { $this->h=$h; }
                    function __toString():string { $this->h->s=null; echo "S"; return "x"; }
                    function __destruct() { $this->h->p="after"; echo "T"; }
                }
                final class H {
                    public $s, $p="before";
                    function read(string $s) { return $this->p; }
                    function go() { $this->s=new S($this); echo $this->read($this->s),"\\n"; }
                }
                $h=new H; $h->go();
                """,
                "STafter\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R9: one and two string parameters, a mixed signature, plain string arguments and a local holder.
                class S {
                    public $h,$n;
                    function __construct($h,$n) { $this->h=$h; $this->n=$n; }
                    function __toString():string { if($this->n===1) $this->h->other=null; if($this->n===3) $this->h->s=null; echo $this->n; return "x$this->n"; }
                    function __destruct() { echo "D$this->n"; $this->h->p="after$this->n"; }
                }
                final class H {
                    public $other,$s,$p="before";
                    function one(string $a) { return $this->p; }
                    function two(string $a, string $b) { return $this->p . $a . $b; }
                    function mixed($x, string $a, int $n) { return $this->p . $a . $n; }
                    function go1() { $this->s=new S($this,3); echo $this->one($this->s),"|\\n"; }
                    function go2($first,&$second) { echo $this->two($first,$second),"|\\n"; }
                    function go3() { $this->s=new S($this,3); echo $this->mixed(1,$this->s,2),"|\\n"; }
                    function go4() { echo $this->two("a","b"),"|", $this->one("c"), "|\\n"; }
                    function go5() { $loc=new S($this,4); echo $this->one($loc),"|"; $loc=null; echo "|\\n"; }
                }
                $h=new H; $h->go1(); $h->p="before"; $h->other=new S($h,2); $h->go2(new S($h,1),$h->other); $h->p="before"; $h->go3(); $h->go4(); $h->go5();
                echo "end\\n";
                """,
                "3D3after3|\n"
                + "12D2after2x1x2|\n"
                + "D13D3after3x32|\n"
                + "after3ab|after3|\n"
                + "4after3|D4|\n"
                + "end\n");
    }

    /** A non-blob array default evaluates its elements when the parameter is bound, and an element can throw: like
     * any other throwing default it holds the later parameters passed by name, released in CV order. */
    @Test void aThrowingNonBlobArrayDefaultReleasesLaterParametersInCvOrder() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                // R9: an array default whose element throws, with a later scalar-typed parameter passed by name.
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class Kc { const YES = 1; }
                function nc($a, $d = [Kc::NOPE], string $s = 'x') { return 1; }
                function test() {
                    try { call_user_func_array('nc', ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; }
                    echo "|after\\n";
                }
                test();
                echo "end\\n";
                """,
                "E ~Q1 ~Q2 |after\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R9: the same with a nested array.
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class Kc { const YES = 1; }
                function nc($a, $d = [[Kc::NOPE]], string $s = 'x') { return 1; }
                function test() {
                    try { call_user_func_array('nc', ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; }
                    echo "|after\\n";
                }
                test();
                echo "end\\n";
                """,
                "E ~Q1 ~Q2 |after\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R10: an all-literal (blob) array default whose append past PHP_INT_MAX throws.
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                function nc($a, $d = [9223372036854775807 => 1, 2], string $s = 'x') { return 1; }
                function test() {
                    try { call_user_func_array('nc', ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; }
                    echo "|after\\n";
                }
                test();
                echo "end\\n";
                """,
                "E ~Q1 ~Q2 |after\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R10: the same append failure nested inside a keyed array.
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                function nc($a, $d = ['inner' => [9223372036854775807 => 1, 2]], string $s = 'x') { return 1; }
                function test() {
                    try { call_user_func_array('nc', ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; }
                    echo "|after\\n";
                }
                test();
                echo "end\\n";
                """,
                "E ~Q1 ~Q2 |after\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R9: a throw after earlier elements, keyed nested arrays, a method, a static method, a success control and a positional call.
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class Kc { const YES = 1; }
                function pa($a, $d = [Kc::YES, Kc::NOPE], string $s = 'x') { return 1; }
                function pk($a, $d = ['k' => [Kc::YES], 'z' => [1, [Kc::NOPE]]], int $i = 0) { return 1; }
                function ok($a, $d = [Kc::YES, [2, Kc::YES]], string $s = 'x') { return count($d) . $s; }
                final class M { function m($a, $d = [[Kc::NOPE]], float $f = 1.0) { return 1; } static function st($a, $d = [Kc::NOPE], bool $b = false) { return 1; } }
                function test() {
                    try { call_user_func_array('pa', ['a' => new Q(1), 's' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|pa\\n";
                    try { call_user_func_array('pk', ['a' => new Q(1), 'i' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|pk\\n";
                    try { call_user_func_array([new M, 'm'], ['a' => new Q(1), 'f' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|m\\n";
                    try { call_user_func_array(['M', 'st'], ['a' => new Q(1), 'b' => new Q(2)]); } catch (Error $e) { echo "E "; $e = null; } echo "|st\\n";
                    echo call_user_func_array('ok', ['a' => new Q(1), 's' => 'v']), "|ok\\n";
                    try { echo pa(new Q(1)); } catch (Error $e) { echo "E "; $e = null; } echo "|pos\\n";
                    echo "end\\n";
                }
                test();
                """,
                "E ~Q1 ~Q2 |pa\n"
                + "E ~Q1 ~Q2 |pk\n"
                + "E ~Q1 ~Q2 |m\n"
                + "E ~Q1 ~Q2 |st\n"
                + "~Q1 2v|ok\n"
                + "E ~Q1 |pos\n"
                + "end\n");
    }

    /** A failed parameter check where a by-reference parameter holds the referent's last binding: the binding is
     * released in its CV position with the held values, so destructors and their exception chain follow CV order. */
    @Test void byReferenceParametersAreReleasedInCvOrderAfterAFailedCheck() throws Exception {
        assertOracleRegressionDiagnostics("""
                <?php
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class H { public $p; }
                class S { public $pre; public $h; function __construct($pre, $h) { $this->pre = $pre; $this->h = $h; }
                    function __toString(): string { $h = $this->h; unset($h->p); throw $this->pre; }
                    function __destruct() { echo "~S "; } }
                function r1($a, &$r, string $s) { return 1; }
                function test($pre) {
                    $h = new H; $h->p = new Q(2);
                    try { r1(new Q(1), $h->p, new S($pre, $h)); } catch (Exception $e) { echo "caught"; $e = null; }
                    echo "\\n";
                }
                test(new Exception("pre"));
                """,
                "~Q1 ~Q2 ~S caught\n");
        assertOracleRegressionDiagnostics("""
                <?php
                // R8: a failing parameter check next to a by-reference parameter whose other holder is gone (or not).
                class Q { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "~Q{$this->n} "; } }
                class H { public $p; }
                class S { public $n; public $pre; public $h;
                    function __construct($n, $pre, $h = null) { $this->n = $n; $this->pre = $pre; $this->h = $h; }
                    function __toString(): string { if ($this->h) { $h = $this->h; unset($h->p); echo "unset "; } throw $this->pre; }
                    function __destruct() { echo "~S{$this->n} "; } }
                function chain($e) { $o = []; for (; $e; $e = $e->getPrevious()) $o[] = $e->getMessage(); return implode(':', $o); }

                function r1($a, &$r, string $s) { return 1; }
                function r2($a, string $s, &$r, $z) { return 1; }
                function r3(&$r, $a, string $s) { return 1; }
                function r5($a, $b, $c, $d, &$r, $f, string $s) { return 1; }
                function ri($a, int &$r, $z) { return 1; }
                function rs(string &$r, $a, int $i) { return 1; }

                function test($pre) {
                    $h = new H; $h->p = new Q(2);
                    try { r1(new Q(1), $h->p, new S(3, $pre, $h)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|r1-dropped\\n";
                    $v = new Q(2);
                    try { r1(new Q(1), $v, new S(3, $pre)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|r1-held "; $v = null; echo "\\n";
                    $h = new H; $h->p = new Q(3);
                    try { r2(new Q(1), new S(2, $pre, $h), $h->p, new Q(4)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|r2-dropped\\n";
                    $h = new H; $h->p = new Q(1);
                    try { r3($h->p, new Q(2), new S(3, $pre, $h)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|r3-dropped\\n";
                    $h = new H; $h->p = new Q(5);
                    try { r5(new Q(1), new Q(2), new Q(3), new Q(4), $h->p, new Q(6), new S(7, $pre, $h)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|r5-dropped\\n";
                    $v = new Q(5);
                    try { r5(new Q(1), new Q(2), new Q(3), new Q(4), $v, new Q(6), new S(7, $pre)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|r5-held "; $v = null; echo "\\n";
                }
                function test2($pre) {
                    set_error_handler(function ($no, $msg) use ($pre) { throw $pre; });
                    $v = 1.5;
                    try { ri(new Q(1), $v, new Q(3)); } catch (Exception $e) { echo "c:", chain($e); $e = null; } echo "|ri ", $v, "\\n";
                    $arr = [1.5, 2];
                    try { ri(new Q(1), $arr[0], new Q(3)); } catch (Exception $e) { echo "c:", chain($e); $e = null; }
                    $c = $arr; $c[0] = 9; echo "|ri-elem ", $arr[0], " ", $c[0], "\\n";
                    $arr = ["x", 2];
                    try { rs($arr[0], new Q(2), 1.5); } catch (Exception $e) { echo "c:", chain($e); $e = null; }
                    $c = $arr; $c[0] = "y"; echo "|rs-elem ", $arr[0], " ", $c[0], "\\n";
                    $w = "x";
                    try { rs($w, new Q(2), 1.5); } catch (Exception $e) { echo "c:", chain($e); $e = null; }
                    $c = [&$w]; unset($w); $d = $c; $d[0] = "z"; echo "|rs-var ", $c[0], "\\n";
                    restore_error_handler();
                    echo "end\\n";
                }
                test(new Exception("pre"));
                test2(new Exception("pre"));
                """,
                "unset ~Q1 ~Q2 ~S3 c:pre|r1-dropped\n"
                + "~Q1 ~S3 c:pre|r1-held ~Q2 \n"
                + "unset ~Q1 ~S2 ~Q3 ~Q4 c:pre|r2-dropped\n"
                + "unset ~Q1 ~Q2 ~S3 c:pre|r3-dropped\n"
                + "unset ~Q1 ~Q2 ~Q3 ~Q4 ~Q5 ~Q6 ~S7 c:pre|r5-dropped\n"
                + "~Q1 ~Q2 ~Q3 ~Q4 ~Q6 ~S7 c:pre|r5-held ~Q5 \n"
                + "~Q1 ~Q3 c:pre|ri 1.5\n"
                + "~Q1 ~Q3 c:pre|ri-elem 1.5 9\n"
                + "~Q2 c:pre|rs-elem x y\n"
                + "~Q2 c:pre|rs-var x\n"
                + "end\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D {
                    public $n;
                    function __construct($n) { $this->n=$n; }
                    function __destruct() { echo $this->n; }
                }
                class S {
                    public $e;
                    function __construct($e) { $this->e=$e; }
                    function __toString(): string { throw $this->e; }
                    function __destruct() { echo 's'; }
                }
                function reject($a,&$b,string $c,?int $d) { return $c; }
                function go($kill) {
                    $pre=new Exception('prior');
                    $arr=[new D('b')];
                    try {
                        if ($kill) reject(new D('a'),$arr[0],new S($pre),$arr=null);
                        else reject(new D('a'),$arr[0],new S($pre),null);
                    } catch (Throwable $e) { echo '|',$e->getMessage(),'|'; }
                    unset($arr);
                    echo "\\n";
                }
                go(true); go(false); go(true);
                """,
                "abs|prior|\n"
                + "as|prior|b\n"
                + "abs|prior|\n");
        assertOracleRegressionDiagnostics("""
                <?php
                class D {public $n;function __construct($n){$this->n=$n;}function __destruct(){echo $this->n;throw new Exception($this->n);}}
                class S {public $pre;function __construct($pre){$this->pre=$pre;}function __toString():string{throw $this->pre;}function __destruct(){echo 's';}}
                function check($a,&$b,string $c,?int $d){return $d;}
                function go(){ $pre=new Exception('prior'); $v=[new D('b')]; try{check(new D('a'),$v[0],new S($pre),$v=null);}
                catch(Throwable $e){for(;$e;$e=$e->getPrevious()) echo '|',$e->getMessage();}echo "\\n";}
                go();
                """,
                "abs|b|a|prior\n");
    }
}
