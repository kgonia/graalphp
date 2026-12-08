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
 * Targeted unit tests for exp007 (M3b): zero-alloc B1MagicCall (0-arg EMPTY_FROZEN COW safety,
 * 1/2/3-arg small-array pooling, per-class B1MagicCall caching) and B1Object.callMagic
 * (bounded sealed B1Bytes property-name cache, cached linked magic handlers, inline 1-slot guard).
 */
class Exp007MagicCallTest {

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

    @Test void magicCallZeroOneTwoThreeArgsCowSafetyNamedExtrasAndNestedChains(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("magic_call_cow.php");
        Files.writeString(script, """
                <?php
                class Loud {
                    public function __construct(public string $tag) {}
                    public function __destruct() { echo "D:{$this->tag};"; }
                }

                class MagicTarget {
                    public array $saved = [];

                    public function __call(string $name, array $args): mixed {
                        $origCount = count($args);
                        $origSnap = [];
                        foreach ($args as $k => $v) {
                            $origSnap[] = $k . '=' . ($v instanceof Loud ? $v->tag : (is_array($v) ? 'arr(' . count($v) . ')' : (string) $v));
                        }
                        // Mutate $args aggressively in place to test COW separation on EMPTY_FROZEN and pooled arrays.
                        if ($name === 'retainAndMutate') {
                            $this->saved[] = $args;
                            $args[] = 'mutated_tail';
                            $args[0] = 'overwritten_0';
                            return $args;
                        }
                        if ($name === 'returnArgs') {
                            return $args;
                        }
                        if ($name === 'boom') {
                            $args[] = 'before_throw';
                            throw new RuntimeException('boom:' . $origCount);
                        }
                        if ($name === 'nested') {
                            $inner = $this->innerStep($args[0] ?? 'none', $origCount);
                            array_unshift($args, 'prepended');
                            return $inner . '|outer:' . count($args);
                        }
                        $args[] = 'pushed';
                        array_unshift($args, 'head');
                        $args['extra'] = 'k';
                        return $name . '[' . $origCount . ':' . implode(',', $origSnap) . '->' . count($args) . ']';
                    }

                    public static function __callStatic(string $name, array $args): mixed {
                        $origCount = count($args);
                        $vals = [];
                        foreach ($args as $k => $v) {
                            $vals[] = $k . '=' . ($v instanceof Loud ? $v->tag : (string) $v);
                        }
                        // Mutate $args on every static magic call to verify EMPTY_FROZEN COW isolation.
                        $args[] = 'static_pushed';
                        $args['s'] = 1;
                        if ($name === 'forwardToInstance') {
                            $inst = new self();
                            $m = $args[0];
                            return $inst->$m($args[1]);
                        }
                        return 'S:' . $name . '[' . $origCount . ':' . implode(',', $vals) . '->' . count($args) . ']';
                    }
                }

                $t = new MagicTarget();

                // Repeated 0-arg calls with in-place mutation of $args must always observe count($args) === 0.
                for ($i = 0; $i < 4; $i++) {
                    echo $t->zero(), '|', MagicTarget::zeroStatic(), "\\n";
                }

                // 1, 2, 3, 4, 5 positional args (instance + static).
                echo $t->one('a'), '|', $t->two('a', 'b'), '|', $t->three('a', 'b', 'c'), '|', $t->four(1, 2, 3, 4), '|', $t->five(1, 2, 3, 4, 5), "\\n";
                echo MagicTarget::sOne(10), '|', MagicTarget::sTwo(10, 20), '|', MagicTarget::sThree(10, 20, 30), '|', MagicTarget::sFour(1, 2, 3, 4), "\\n";

                // Named arguments on 0-arg and multi-arg __call / __callStatic.
                echo $t->namedOnly(x: 'vx', y: 'vy'), '|', $t->mixedArgs('p0', z: 'vz'), '|', MagicTarget::sNamed(k: 'vk'), "\\n";

                // Case preservation across calls with identical folded name.
                echo $t->CamelCase(), '|', $t->camelcase(), '|', $t->CAMELCASE(), '|', MagicTarget::StaticCase(), '|', MagicTarget::staticcase(), "\\n";

                // Dynamic $obj->$m(...), call_user_func_array, and static forwarding.
                $dyn = 'dynMethod';
                echo $t->$dyn(), '|', $t->$dyn('u'), '|', $t->$dyn('u', 'v'), '|', call_user_func_array([$t, $dyn], ['x', 'y', 'z']), "\\n";
                echo MagicTarget::forwardToInstance('viaStatic', 'payload'), "\\n";

                // Nested __call -> __call and pooled array ownership retention across return/save.
                echo $t->nested('arg0'), "\\n";
                $ret0 = $t->returnArgs();
                $ret0[] = 'caller_mut';
                echo 'ret0=' . count($ret0) . ',fresh0=' . count($t->returnArgs()), "\\n";
                $ret1 = $t->retainAndMutate('keepMe');
                echo 'saved0=' . $t->saved[0][0] . ',savedCount=' . count($t->saved[0]) . ',ret1=' . implode(',', $ret1), "\\n";

                // Counted object argument destruction and exception unwinding.
                echo $t->withLoud(new Loud('ok')), "\\n";
                try {
                    $t->boom(new Loud('err'));
                } catch (RuntimeException $e) {
                    echo 'CAUGHT:' . $e->getMessage(), "\\n";
                }
                unset($e);

                // Overflow >256 distinct magic method names to exercise bounded per-class MagicCallTable fallback.
                $ok = 0;
                for ($i = 0; $i < 270; $i++) {
                    $m = 'dynCap' . $i;
                    if ($t->$m($i) === $m . '[1:0=' . $i . '->4]') $ok++;
                }
                echo 'capOk=' . $ok, "\\n";
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(expected, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(expected, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(expected.contains("zero[0:->3]|S:zeroStatic[0:->2]"));
        assertTrue(expected.contains("CamelCase[0:->3]|camelcase[0:->3]|CAMELCASE[0:->3]|S:StaticCase[0:->2]|S:staticcase[0:->2]"));
        assertTrue(expected.contains("ret0=1,fresh0=0"));
        assertTrue(expected.contains("saved0=keepMe,savedCount=1,ret1=overwritten_0,mutated_tail"));
        assertTrue(expected.contains("D:ok;withLoud[1:0=ok->4]"), "withLoud result: " + expected);
        assertTrue(expected.contains("CAUGHT:boom:1\nD:err;"), "Loud err destructor on unset($e): " + expected);
        assertTrue(expected.contains("capOk=270"), "capOk: " + expected);
    }

    @Test void magicPropertyGuardsNameCacheAndSnapshotRestore(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("magic_props.php");
        Files.writeString(script, """
                <?php
                set_error_handler(function ($errno, $errstr) {
                    echo "WARN:$errstr\\n";
                    return true;
                });

                class Model {
                    public array $attributes = [];
                    public array $log = [];

                    public function __get(string $name): mixed {
                        $this->log[] = "get:$name";
                        if ($name === 'selfLoop') {
                            // Re-entrant read of same property must hit guard and NOT recurse.
                            $inner = $this->selfLoop;
                            return 'guarded:' . ($inner === null ? 'null' : $inner);
                        }
                        if ($name === 'crossKind') {
                            // __get triggering __set on the SAME property name must succeed (different guard bit).
                            $this->crossKind = 'set_inside_get';
                            return 'after_set:' . ($this->attributes['crossKind'] ?? 'missing');
                        }
                        if ($name === 'outer') {
                            // Nested different property names promote inline guard to HashMap and unwind cleanly.
                            return 'outer(' . $this->inner . ')';
                        }
                        if ($name === 'inner') {
                            $reOuter = $this->outer; // guarded!
                            $reInner = $this->inner; // guarded!
                            return 'inner(' . $this->leaf . ',' . ($reOuter === null ? 'null' : $reOuter)
                                . ',' . ($reInner === null ? 'null' : $reInner) . ')';
                        }
                        if ($name === 'leaf') {
                            return 'LEAF';
                        }
                        if ($name === 'throwOuter') {
                            return $this->throwInner;
                        }
                        if ($name === 'throwInner') {
                            throw new RuntimeException('inner_boom');
                        }
                        return $this->attributes[$name] ?? null;
                    }

                    public function __set(string $name, mixed $value): void {
                        $this->log[] = "set:$name=$value";
                        if ($name === 'selfSet') {
                            // Re-entrant write of same property must bypass __set and create dynamic property.
                            $this->selfSet = 'dyn:' . $value;
                            return;
                        }
                        $this->attributes[$name] = $value;
                    }

                    public function __isset(string $name): bool {
                        $this->log[] = "isset:$name";
                        if ($name === 'issetSelf') {
                            return isset($this->issetSelf); // guarded -> false
                        }
                        if ($name === 'issetReadsSelf') {
                            // __isset triggering __get on the SAME property name (different guard bit).
                            return $this->issetReadsSelf === 'present';
                        }
                        return array_key_exists($name, $this->attributes) && $this->attributes[$name] !== null;
                    }

                    public function __unset(string $name): void {
                        $this->log[] = "unset:$name";
                        if ($name === 'unsetSelf') {
                            unset($this->unsetSelf); // guarded -> no recursion
                            return;
                        }
                        unset($this->attributes[$name]);
                    }
                }

                $m = new Model();
                $m->id = 42;
                $m->message = 'hello';
                $m->issetReadsSelf = 'present';
                echo $m->id, '|', $m->message, '|', isset($m->id) ? '1' : '0', '|', empty($m->message) ? '1' : '0', "\\n";

                // Single-property re-entrancy guards.
                echo $m->selfLoop, "\\n";
                $m->selfSet = 'v1';
                echo 'dynSelfSet=' . $m->selfSet, "\\n";
                echo 'issetSelf=' . (isset($m->issetSelf) ? '1' : '0'), "\\n";
                unset($m->unsetSelf);

                // Same-property cross-kind guards (inline String + bitmask).
                echo 'crossKind=' . $m->crossKind, "\\n";
                echo 'issetReadsSelf=' . (isset($m->issetReadsSelf) ? '1' : '0'), "\\n";

                // Multi-property nested guards (String -> HashMap -> null teardown) + repeated invocation after teardown.
                echo $m->outer, "\\n";
                echo $m->outer, "\\n";

                // Exception inside nested magic guard must still clean up all guard entries.
                try {
                    $_ = $m->throwOuter;
                } catch (RuntimeException $e) {
                    echo 'THREW:' . $e->getMessage(), "\\n";
                }
                // After exception, guards are cleared so throwInner triggers again cleanly.
                try {
                    $_ = $m->throwInner;
                } catch (RuntimeException $e) {
                    echo 'THREW2:' . $e->getMessage(), "\\n";
                }

                // Unset existing attribute via __unset.
                unset($m->message);
                echo 'afterUnset=' . (isset($m->message) ? '1' : '0'), "\\n";

                // Hot Eloquent-like loop hitting cached B1Bytes property names repeatedly.
                $sum = 0;
                for ($i = 0; $i < 200; $i++) {
                    $m->attributes['counter'] = $i;
                    $sum += $m->counter;
                }
                echo 'sum=' . $sum, "\\n";

                // Overflow >4096 distinct property names to verify bounded per-context name cache fallback.
                $m->attributes['p4100'] = 'found4100';
                $hit = 0;
                for ($i = 0; $i < 4105; $i++) {
                    $k = 'p' . $i;
                    if ($m->$k === 'found4100') $hit++;
                }
                echo 'overflowHit=' . $hit, "\\n";
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fast = runPhp(script, cache, false);
        assertEquals(expected, fast, "magic property guards + cache must match slow Mode.FRAME");
        assertTrue(expected.contains("guarded:null"));
        assertTrue(expected.contains("dynSelfSet=dyn:v1"));
        assertTrue(expected.contains("issetSelf=0"));
        assertTrue(expected.contains("crossKind=after_set:set_inside_get"));
        assertTrue(expected.contains("issetReadsSelf=1"));
        assertTrue(expected.contains("outer(inner(LEAF,null,null))"));
        assertTrue(expected.contains("THREW:inner_boom"));
        assertTrue(expected.contains("THREW2:inner_boom"));
        assertTrue(expected.contains("afterUnset=0"));
        assertTrue(expected.contains("sum=19900"));
        assertTrue(expected.contains("overflowHit=1"));

        // Verify restoreFrom clears saturated name cache cleanly and next request still matches.
        ByteArrayOutputStream out1 = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out1);
        ctx.shareCode(cache);
        B1Snapshot clean = ctx.freezePureData();
        ctx.restoreFrom(clean);
        byte[] srcBytes = Files.readAllBytes(script);
        B1Callable entry = B1Compiler.compileB1(
                PhpIrLowerer.lowerB1File(script.toString(), srcBytes, f -> false, c -> false), ctx, 7500).entry();
        for (int round = 1; round <= 3; round++) {
            if (round > 1) ctx.restoreFrom(clean);
            out1.reset();
            ctx.runCliScript(entry);
            assertEquals(expected, out1.toString(StandardCharsets.UTF_8), "restoreFrom round " + round);
            assertEquals(0, ctx.liveDestructibleCount(), "restoreFrom round " + round);
            assertEquals(0, ctx.gcRootCount(), "restoreFrom round " + round);
        }
        ctx.shutdown();
    }

    @Test void multiWorkerSharedCodeCacheMagicCallAndPropertySafety(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("magic_concurrent.php");
        Files.writeString(script, """
                <?php
                class EloquentLike {
                    public array $attributes = [];
                    public function __construct(int $id, string $msg) {
                        $this->attributes = ['id' => $id, 'message' => $msg, 'created_at' => '2026-12-08'];
                    }
                    public function __get(string $k): mixed {
                        if ($k === 'summary') return $this->id . ':' . $this->message . '@' . $this->created_at;
                        return $this->attributes[$k] ?? null;
                    }
                    public function __isset(string $k): bool {
                        return isset($this->attributes[$k]);
                    }
                    public function __call(string $method, array $args): mixed {
                        $n = count($args);
                        $args[] = 'mut';
                        return $method . '(' . $n . ':' . ($n > 0 ? $args[0] : '') . ':' . ($n > 1 ? $args[1] : '') . ')';
                    }
                    public static function __callStatic(string $method, array $args): mixed {
                        $n = count($args);
                        $args[] = 'smut';
                        return 'S:' . $method . '(' . $n . ':' . ($n > 0 ? $args[0] : '') . ')';
                    }
                }

                $out = [];
                for ($i = 0; $i < 25; $i++) {
                    $m = new EloquentLike($i, 'msg' . $i);
                    $dyn = ($i % 2 === 0) ? 'whereUser' : 'WhereUser';
                    $out[] = $m->summary
                        . '|' . (isset($m->message) ? 'Y' : 'N')
                        . '|' . $m->ping()
                        . '|' . $m->echoOne($i)
                        . '|' . $m->echoTwo($i, 'z')
                        . '|' . $m->$dyn($i)
                        . '|' . EloquentLike::latest()
                        . '|' . EloquentLike::with('user');
                }
                echo implode("\\n", $out), "\\n";
                """, StandardCharsets.UTF_8);

        String expected = runPhp(script, null, false);
        int workers = 8, rounds = 10;
        CyclicBarrier barrier = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        B1CodeCache shared = new B1CodeCache();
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
