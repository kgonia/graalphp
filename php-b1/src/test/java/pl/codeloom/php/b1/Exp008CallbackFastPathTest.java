package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.PhpIrLowerer;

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

import static org.junit.jupiter.api.Assertions.*;

/**
 * Targeted unit tests for exp008 (M3c): direct zero-alloc callback fast paths in B1ArrayBuiltins
 * (array_map, array_filter, array_reduce, array_walk) and B1Builtin B1ArgFrame trimming.
 */
class Exp008CallbackFastPathTest {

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

    @Test void arrayMapAllCallableFormsBacktraceAndStrictTypes(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("array_map_forms.php");
        Files.writeString(script, """
                <?php
                declare(strict_types=1);

                function double_val(int $x): int {
                    return $x * 2;
                }

                function weak_str(string $s): string {
                    return '[' . $s . ']';
                }

                class BaseMapper {
                    protected string $prefix = 'B:';
                    private string $secret = 'base_priv';

                    private function privTag(int $x): string {
                        return $this->secret . ':' . $x;
                    }

                    public function mapFromBase(array $xs): array {
                        // ZEND_ACC_CHANGED: BaseMapper scope must invoke BaseMapper::privTag even on ChildMapper
                        return array_map([$this, 'privTag'], $xs);
                    }

                    public static function tagStatic(int $x): string {
                        return static::LABEL . ':' . $x;
                    }

                    public const LABEL = 'BASE';
                }

                class ChildMapper extends BaseMapper {
                    public const LABEL = 'CHILD';
                    private int $factor;

                    public function __construct(int $factor) {
                        $this->factor = $factor;
                    }

                    public function privTag(int $x): string {
                        return 'child_pub:' . $x;
                    }

                    public function scale(int $x): int {
                        return $x * $this->factor;
                    }

                    public function makeClosure(int $bias): Closure {
                        $tag = 'c';
                        return function (int $x) use ($bias, &$tag): string {
                            $tag .= '!';
                            return $this->prefix . ($x * $this->factor + $bias) . ':' . $tag;
                        };
                    }

                    public function mapPureLeafThis(array $xs): array {
                        return array_map(fn($x) => $x * $this->factor, $xs);
                    }

                    public function __call(string $name, array $args): string {
                        return 'magic:' . $name . ':' . $args[0];
                    }
                }

                class Invoker {
                    public function __construct(private string $sep) {}
                    public function __invoke(mixed $a, mixed $b = null): string {
                        return $b === null ? $this->sep . $a : $a . $this->sep . $b;
                    }
                }

                class SecretBox {
                    private string $v = 'rebound_secret';
                }

                // 1-array packed + associative + empty
                echo json_encode(array_map(fn($x) => $x + 10, [1, 2, 3])), "\\n";
                echo json_encode(array_map(fn($x) => $x * 3, ['a' => 2, 'b' => 4])), "\\n";
                echo json_encode(array_map(fn($x) => $x + 1, [])), "\\n";

                // 2-array equal length (Laravel Arr::map pattern) & unequal length & 3-array & 4-array
                $assoc = ['x' => 10, 'y' => 20, 'z' => 30];
                echo json_encode(array_map(fn($v, $k) => "$k=$v", $assoc, array_keys($assoc))), "\\n";
                echo json_encode(array_map(fn($a, $b) => ($a ?? -1) . ':' . ($b ?? 'nil'), [1, 2, 3], ['p'])), "\\n";
                echo json_encode(array_map(fn($a, $b, $c) => "$a-$b-$c", [1, 2], ['a', 'b'], [10, 20])), "\\n";
                echo json_encode(array_map(fn($a, $b, $c, $d) => $a + $b + $c + $d, [1, 2], [3, 4], [5, 6], [7, 8])), "\\n";

                // null callback (1-array identity copy, 2-array zip unequal lengths, 3-array zip)
                echo json_encode(array_map(null, ['k' => 7, 'm' => 8])), "\\n";
                echo json_encode(array_map(null, [1, 2, 3], ['a', 'b'])), "\\n";
                echo json_encode(array_map(null, [1], [2, 3], [4])), "\\n";

                // Closure with $this + use (by-value and by-ref), pure-leaf $this closure, Closure::bind scope
                $cm = new ChildMapper(5);
                echo json_encode(array_map($cm->makeClosure(1), [1, 2])), "\\n";
                echo json_encode($cm->mapPureLeafThis([2, 3, 4])), "\\n";
                $reader = function ($x) { return $this->v . ':' . $x; };
                $bound = Closure::bind($reader, new SecretBox(), SecretBox::class);
                echo json_encode(array_map($bound, [1, 2])), "\\n";

                // Closure with static var & Closure::getCurrent()
                $counter = function ($x) {
                    static $n = 0;
                    $n++;
                    return (Closure::getCurrent() !== null ? 'cur:' : 'no:') . $n . ':' . $x;
                };
                echo json_encode(array_map($counter, ['a', 'b'])), "\\n";

                // Invokable object, [$obj, 'm'], ZEND_ACC_CHANGED, __call, static [Cls::class, 'm'] LSB, string fn & builtin
                $inv = new Invoker('#');
                echo json_encode(array_map($inv, [10, 20])), "\\n";
                echo json_encode(array_map($inv, [1, 2], ['A', 'B'])), "\\n";
                echo json_encode(array_map([$cm, 'scale'], [3, 4])), "\\n";
                echo json_encode(array_map([$cm, 'privTag'], [1, 2])), "\\n";
                echo json_encode($cm->mapFromBase([1, 2])), "\\n";
                echo json_encode(array_map([$cm, 'dynHook'], ['u', 'v'])), "\\n";
                echo json_encode(array_map([ChildMapper::class, 'tagStatic'], [7, 8])), "\\n";
                echo json_encode(array_map('ChildMapper::tagStatic', [9])), "\\n";
                echo json_encode(array_map('double_val', [4, 5])), "\\n";
                echo json_encode(array_map('\\double_val', [6])), "\\n";
                echo json_encode(array_map('trim', [' hi ', ' ok '])), "\\n";
                echo json_encode(array_map(strlen(...), ['a', 'bb', 'ccc'])), "\\n";

                // strict_types=1 caller: internal callback invocation must use weak coercion
                echo json_encode(array_map('strlen', [10, 200])), "\\n";
                echo json_encode(array_map('weak_str', [1, 2])), "\\n";

                // debug_backtrace() inside callback
                function trace_wrapper(array $xs): array {
                    return array_map(function ($x) {
                        $bt = debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS);
                        $fns = [];
                        foreach ($bt as $f) {
                            $fns[] = ($f['class'] ?? '') . ($f['type'] ?? '') . $f['function'];
                        }
                        return $x . '@' . implode('>', $fns);
                    }, $xs);
                }
                echo json_encode(trace_wrapper(['t1', 't2'])), "\\n";
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(expected, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(expected, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(expected.contains("[11,12,13]"));
        assertTrue(expected.contains("{\"a\":6,\"b\":12}"));
        assertTrue(expected.contains("[\"x=10\",\"y=20\",\"z=30\"]"));
        assertTrue(expected.contains("[\"1:p\",\"2:nil\",\"3:nil\"]"));
        assertTrue(expected.contains("[[1,\"a\"],[2,\"b\"],[3,null]]"));
        assertTrue(expected.contains("[\"B:6:c!\",\"B:11:c!!\"]"));
        assertTrue(expected.contains("[10,15,20]"));
        assertTrue(expected.contains("[\"rebound_secret:1\",\"rebound_secret:2\"]"));
        assertTrue(expected.contains("[\"cur:1:a\",\"cur:2:b\"]"));
        assertTrue(expected.contains("[\"#10\",\"#20\"]"));
        assertTrue(expected.contains("[\"1#A\",\"2#B\"]"));
        assertTrue(expected.contains("[\"child_pub:1\",\"child_pub:2\"]"));
        assertTrue(expected.contains("[\"base_priv:1\",\"base_priv:2\"]"));
        assertTrue(expected.contains("[\"magic:dynHook:u\",\"magic:dynHook:v\"]"));
        assertTrue(expected.contains("[\"CHILD:7\",\"CHILD:8\"]"));
        assertTrue(expected.contains("[2,3]"));
        assertTrue(expected.contains("[\"[1]\",\"[2]\"]"));
        assertTrue(expected.contains("trace_wrapper"));
    }

    @Test void arrayMapFilterReduceWalkExceptionsAndDestructorOrder(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("array_callbacks_dtor.php");
        Files.writeString(script, """
                <?php
                class Loud {
                    public function __construct(public string $tag) {}
                    public function __destruct() { echo "D:{$this->tag};"; }
                }

                class ThrowingCarry {
                    public function __construct(public string $tag, public bool $boom = false) {}
                    public function __destruct() {
                        echo "C:{$this->tag};";
                        if ($this->boom) throw new RuntimeException("carry_dtor:{$this->tag}");
                    }
                }

                class PinnedTarget {
                    public function __construct(public string $name) {}
                    public function mapItem($v): Loud {
                        global $pinned;
                        if ($v === 1) $pinned = null;
                        if ($v === 3) throw new RuntimeException('mid_map');
                        return new Loud("m$v");
                    }
                    public function __destruct() { echo "P:{$this->name};"; }
                }

                // 1. array_map mid-loop exception must release partial result items in order, then unpin receiver
                $pinned = new PinnedTarget('rec');
                try {
                    array_map([&$pinned, 'mapItem'], [1, 2, 3, 4]);
                } catch (RuntimeException $e) {
                    echo "CAUGHT:" . $e->getMessage() . "\\n";
                }
                unset($e);

                // 2. array_map 2-array mid-loop exception releases partial result
                try {
                    array_map(function ($a, $b) {
                        if ($a === 2) throw new RuntimeException("map2_err");
                        return new Loud("p{$a}_{$b}");
                    }, [1, 2, 3], ['x', 'y', 'z']);
                } catch (RuntimeException $e) {
                    echo "CAUGHT2:" . $e->getMessage() . "\\n";
                }
                unset($e);

                // 3. array_map TypeError on 2nd arg still unpins pinned object cleanly
                $obj = new PinnedTarget('err_pin');
                try {
                    array_map([$obj, 'mapItem'], 'not_an_array');
                } catch (TypeError $e) {
                    echo "TYPEERR_MAP\\n";
                }
                unset($obj, $e);

                // 4. array_filter: default (0/1/2/3 args), ARRAY_FILTER_USE_KEY, ARRAY_FILTER_USE_BOTH, named args,
                //    non-boolean object return with destructor, and mid-loop exception
                $src = ['a' => 0, 'b' => 1, 'c' => '', 'd' => 2, 'e' => false, 'f' => 3];
                echo json_encode(array_filter($src)), "\\n";
                echo json_encode(array_filter([0, 10, 0, 20])), "\\n";
                echo json_encode(array_filter([10, 20, 30])), "\\n";
                echo json_encode(array_filter($src, null)), "\\n";
                echo json_encode(array_filter($src, fn($v) => is_int($v) && $v >= 2)), "\\n";
                echo json_encode(array_filter($src, fn($k) => $k === 'b' || $k === 'f', ARRAY_FILTER_USE_KEY)), "\\n";
                echo json_encode(array_filter($src, fn($v, $k) => $k !== 'd' && $v, ARRAY_FILTER_USE_BOTH)), "\\n";
                echo json_encode(array_filter($src, mode: ARRAY_FILTER_USE_KEY)), "\\n";
                echo json_encode(array_filter(['a' => 0, 'b' => false])), "\\n";
                echo json_encode(array_filter(['a' => 1, 'b' => 2], fn($v) => false)), "\\n";

                // Non-boolean object returned from array_filter callback must be destroyed per iteration
                $kept = array_filter([1, 2], function ($v) {
                    $o = new Loud("flt$v");
                    return $v === 2 ? $o : null;
                });
                echo "KEPT=" . json_encode($kept) . "\\n";

                // array_filter mid-loop exception releases partially kept objects
                try {
                    $objs = [new Loud('f1'), new Loud('f2')];
                    array_filter($objs, function ($o) {
                        if ($o->tag === 'f2') throw new RuntimeException('flt_boom');
                        return true;
                    });
                } catch (RuntimeException $e) {
                    echo "CAUGHT_FLT:" . $e->getMessage() . "\\n";
                }
                unset($objs, $e);

                // 5. array_reduce: 2-arg, 3-arg, carry object destructors, throwing carry destructor
                echo "SUM=" . array_reduce([1, 2, 3, 4], fn($c, $v) => ($c ?? 0) + $v), "\\n";
                echo "SUM10=" . array_reduce([1, 2, 3], fn($c, $v) => $c + $v, 10), "\\n";
                $emptyCarry = array_reduce([], fn($c, $v) => $c, new Loud('empty_init'));
                echo "EMPTY=" . $emptyCarry->tag . "\\n";
                unset($emptyCarry);

                $res = array_reduce(['a', 'b'], function ($carry, $item) {
                    return new ThrowingCarry($carry->tag . '+' . $item, false);
                }, new ThrowingCarry('init', false));
                echo "RED=" . $res->tag . "\\n";
                unset($res);

                try {
                    array_reduce(['x', 'y'], function ($carry, $item) {
                        return new ThrowingCarry('next_' . $item, $item === 'x');
                    }, new ThrowingCarry('first', false));
                } catch (RuntimeException $e) {
                    echo "CAUGHT_RED_MID:" . $e->getMessage() . "\\n";
                }
                unset($e);

                try {
                    array_reduce(['x', 'y'], function ($carry, $item) {
                        return new ThrowingCarry('next_' . $item, false);
                    }, new ThrowingCarry('first', true));
                } catch (RuntimeException $e) {
                    echo "CAUGHT_RED:" . $e->getMessage() . "\\n";
                }
                unset($e);

                // 6. array_walk: 2-arg & 3-arg with by-ref mutation and closure
                $w = ['a' => 1, 'b' => 2];
                array_walk($w, function (&$v, $k, $mul) { $v = $k . ':' . ($v * $mul); }, 10);
                echo "WALK3=" . json_encode($w) . "\\n";
                $w2 = [1, 2, 3];
                array_walk($w2, function (&$v, $k) { $v += $k; });
                echo "WALK2=" . json_encode($w2) . "\\n";
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(expected, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(expected, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(expected.contains("P:rec;D:m1;D:m2;CAUGHT:mid_map"), "exact map unwind order: " + expected);
        assertTrue(expected.contains("D:p1_x;CAUGHT2:map2_err"), "exact map2 unwind order: " + expected);
        assertTrue(expected.contains("P:err_pin;"), "unpin on TypeError: " + expected);
        assertTrue(expected.contains("{\"b\":1,\"d\":2,\"f\":3}"));
        assertTrue(expected.contains("{\"1\":10,\"3\":20}"));
        assertTrue(expected.contains("[10,20,30]"));
        assertTrue(expected.contains("{\"b\":1,\"f\":3}"));
        assertTrue(expected.contains("D:flt1;D:flt2;KEPT={\"1\":2}"));
        assertTrue(expected.contains("SUM=10"));
        assertTrue(expected.contains("SUM10=16"));
        assertTrue(expected.contains("C:next_x;C:next_y;C:first;CAUGHT_RED_MID:carry_dtor:next_x"),
                "mid-loop carry dtor throw releases new carry then initial: " + expected);
        assertTrue(expected.contains("C:next_x;C:first;C:next_y;CAUGHT_RED:carry_dtor:first"),
                "initial carry dtor throw releases result: " + expected);
        assertTrue(expected.contains("WALK3={\"a\":\"a:10\",\"b\":\"b:20\"}"));
        assertTrue(expected.contains("WALK2=[1,3,5]"));
    }

    @Test void builtinArgFrameTrimPreservesStringableReleaseAndNestedBuiltins(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("argframe_trim.php");
        Files.writeString(script, """
                <?php
                class StringableObj implements Countable {
                    public function __construct(
                        public string $val,
                        public bool $throwOnDtor = false,
                    ) {}
                    public function __toString(): string {
                        echo "STR:{$this->val};";
                        return $this->val;
                    }
                    public function __destruct() {
                        echo "DTOR:{$this->val};";
                        if ($this->throwOnDtor) throw new RuntimeException("dtor:{$this->val}");
                    }
                    public function count(): int {
                        // Nested scalar + non-converting builtins inside Countable::count()
                        return strlen(strtolower(trim($this->val))) + (is_object($this) ? 1 : 0);
                    }
                    public function __invoke($x): string {
                        return strtoupper(substr($this->val . ':' . $x, 0, 8));
                    }
                    public function probe(): string { return 'ok'; }
                }

                // 1. Non-converting builtins receiving Stringable B1Object (no B1ArgFrame needed, exact cleanup)
                echo get_class(new StringableObj('gc')), '|',
                     (is_object(new StringableObj('io')) ? '1' : '0'), '|',
                     count(new StringableObj(' ab ')), '|',
                     (method_exists(new StringableObj('me'), 'probe') ? '1' : '0'), '|',
                     (is_a(new StringableObj('ia'), StringableObj::class) ? '1' : '0'), "\\n";

                // 2. Callback builtins receiving Stringable invokable / object args + nested builtins inside callback
                echo json_encode(array_map(new StringableObj('inv'), ['x', 'y'])), "\\n";
                echo call_user_func(fn($o) => get_class($o) . ':' . strlen($o->val), new StringableObj('cuf')), "\\n";
                $reduced = array_reduce(['a', 'b'], fn($acc, $x) => $acc . $x, (string) new StringableObj('r'));
                echo "RED=$reduced\\n";

                // 3. Framed string-converting builtins (str_ends_with, call_user_func_array('strtr', ...)) with
                //    Stringable whose __destruct throws on OBJ_RELEASE: B1ArgFrame MUST run exact pending-exception
                //    semantics (2nd arg __toString is skipped!).
                try {
                    str_ends_with(new StringableObj('s1', true), new StringableObj('s2'));
                } catch (RuntimeException $e) {
                    echo "CAUGHT_SEW:" . $e->getMessage() . "\\n";
                }
                unset($e);

                try {
                    call_user_func_array('strtr', [new StringableObj('c1', true), new StringableObj('c2'), 'x']);
                } catch (RuntimeException $e) {
                    echo "CAUGHT_STRTR:" . $e->getMessage() . "\\n";
                }
                unset($e);

                // Direct str_replace (frameless intrinsic): temporaries destruct after both __toString() calls
                try {
                    str_replace(new StringableObj('sr1', true), new StringableObj('sr2'), 'sr1');
                } catch (RuntimeException $e) {
                    echo "CAUGHT_SR:" . $e->getMessage() . "\\n";
                }
                unset($e);

                // 4. method_exists with Stringable in arg #2 (SKIP_ARG0_CONVERT_BUILTINS allows arg #2 conversion)
                try {
                    $m = method_exists(new StringableObj('target'), new StringableObj('probe', true));
                    echo "ME_RES=" . ($m ? '1' : '0') . "\\n";
                } catch (RuntimeException $e) {
                    echo "CAUGHT_ME:" . $e->getMessage() . "\\n";
                }
                unset($e);

                // 5. 4-arg scalar builtin (sprintf) + non-Stringable object passed to string builtin (TypeError + dtor)
                echo sprintf('%s-%d-%s', 'a', 42, 'z'), "\\n";
                class PlainDtor {
                    public function __destruct() { echo "PLAIN_DTOR;"; }
                }
                try {
                    strlen(new PlainDtor());
                } catch (TypeError $e) {
                    echo "CAUGHT_PLAIN_TE\\n";
                }
                unset($e);
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(expected, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(expected, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(expected.contains("DTOR:gc;StringableObj|DTOR:io;1|DTOR: ab ;3|DTOR:me;1|DTOR:ia;1"),
                "non-converting builtins output: " + expected);
        assertTrue(expected.contains("[\"INV:X\",\"INV:Y\"]"));
        assertTrue(expected.contains("STR:s1;DTOR:s1;DTOR:s2;CAUGHT_SEW:dtor:s1"), "B1ArgFrame OBJ_RELEASE semantics (str_ends_with): " + expected);
        assertTrue(expected.contains("STR:c1;DTOR:c1;DTOR:c2;CAUGHT_STRTR:dtor:c1"), "B1ArgFrame OBJ_RELEASE semantics (cufa strtr): " + expected);
        assertTrue(expected.contains("STR:sr1;STR:sr2;DTOR:sr1;DTOR:sr2;CAUGHT_SR:dtor:sr1"), "frameless str_replace semantics: " + expected);
        assertTrue(expected.contains("STR:probe;DTOR:probe;DTOR:target;CAUGHT_ME:dtor:probe"), "method_exists arg2 conversion: " + expected);
        assertTrue(expected.contains("a-42-z"));
        assertTrue(expected.contains("PLAIN_DTOR;CAUGHT_PLAIN_TE"));
    }

    @Test void multiWorkerSharedCacheAndSnapshotRestoreSafety(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("concurrent_callbacks.php");
        Files.writeString(script, """
                <?php
                class Item {
                    public function __construct(public int $id, public string $name) {}
                    public function format(string $prefix): string { return $prefix . $this->id . ':' . $this->name; }
                }
                class Formatter {
                    public function __construct(private string $tag) {}
                    public function run(Item $it): string { return $this->tag . $it->name; }
                    public function __invoke(Item $it): string { return '[' . $this->tag . $it->id . ']'; }
                }

                $items = [
                    'a' => new Item(1, ' alpha '),
                    'b' => new Item(2, ' beta '),
                    'c' => new Item(3, ' gamma '),
                ];
                $fmt = new Formatter('F:');
                $trimmed = array_map(fn($it) => trim($it->name), $items);
                $paired = array_map(fn($v, $k) => $k . '=' . strtoupper($v), $trimmed, array_keys($trimmed));
                $viaMethod = array_map([$fmt, 'run'], $items);
                $viaInvoke = array_map($fmt, $items);
                $filtered = array_filter($trimmed, fn($v, $k) => $k !== 'b' && strlen($v) >= 5, ARRAY_FILTER_USE_BOTH);
                $sum = array_reduce($items, fn($c, $it) => $c + $it->id, 100);
                echo implode('|', $paired), ';', implode(',', $viaMethod), ';', implode(',', $viaInvoke),
                     ';', json_encode($filtered), ';', $sum, "\\n";
                """, StandardCharsets.UTF_8);

        B1CodeCache shared = new B1CodeCache();
        String expected = runPhp(script, null, true);

        // Snapshot restoreFrom check across 3 rounds
        ByteArrayOutputStream snapOut = new ByteArrayOutputStream();
        B1RequestContext snapCtx = new B1RequestContext(snapOut);
        snapCtx.shareCode(shared);
        B1Snapshot clean = snapCtx.freezePureData();
        snapCtx.restoreFrom(clean);
        byte[] srcBytes = Files.readAllBytes(script);
        B1Callable entry = B1Compiler.compileB1(
                PhpIrLowerer.lowerB1File(script.toString(), srcBytes, f -> false, c -> false), snapCtx, 7500).entry();
        for (int round = 1; round <= 3; round++) {
            if (round > 1) snapCtx.restoreFrom(clean);
            snapOut.reset();
            snapCtx.runCliScript(entry);
            assertEquals(expected, snapOut.toString(StandardCharsets.UTF_8), "restoreFrom round " + round);
            assertEquals(0, snapCtx.liveDestructibleCount(), "restoreFrom destructibles round " + round);
            assertEquals(0, snapCtx.gcRootCount(), "restoreFrom gc roots round " + round);
        }
        snapCtx.shutdown();

        // Multi-worker shared code cache concurrency check
        int workers = 8, rounds = 10;
        CyclicBarrier barrier = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    List<String> results = new ArrayList<>(rounds);
                    for (int r = 0; r < rounds; r++) {
                        results.add(runPhp(script, shared, false));
                    }
                    return results;
                }));
            }
            for (int w = 0; w < workers; w++) {
                List<String> results = futures.get(w).get();
                for (int r = 0; r < rounds; r++) {
                    assertEquals(expected, results.get(r), "worker=" + w + " round=" + r);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
