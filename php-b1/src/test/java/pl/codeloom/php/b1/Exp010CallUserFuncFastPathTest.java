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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Targeted unit tests for exp010: zero-alloc call_user_func / call_user_func_array / forward /
 * forwardOwned / B1Callable.callSlice fast paths and pooled inline-slot B1ArgCollector.
 */
class Exp010CallUserFuncFastPathTest {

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

    @Test void callUserFuncAndArrayAritiesClosuresInvokableMagicAndNamedArgs(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cuf_arities.php");
        Files.writeString(script, """
                <?php
                function fn0(): string { return 'fn0'; }
                function fn1(mixed $a): string { return "fn1:$a"; }
                function fn2(mixed $a, mixed $b): string { return "fn2:$a,$b"; }
                function fn3(mixed $a, mixed $b, mixed $c): string { return "fn3:$a,$b,$c"; }
                function fn4(mixed $a, mixed $b, mixed $c, mixed $d): string { return "fn4:$a,$b,$c,$d"; }
                function fnNamed(string $a = 'A', string $b = 'B', string $c = 'C'): string { return "$a-$b-$c"; }
                function fnVar(string $head, mixed ...$rest): string {
                    $parts = [];
                    foreach ($rest as $k => $v) $parts[] = "$k=$v";
                    return $head . ':' . implode(',', $parts);
                }

                class BaseSvc {
                    private string $secret = 'base_secret';
                    public function __construct(public string $tag) {}
                    public function m0(): string { return $this->tag . ':m0'; }
                    public function m1(mixed $a): string { return $this->tag . ":m1:$a"; }
                    public function m2(mixed $a, mixed $b): string { return $this->tag . ":m2:$a,$b"; }
                    public function m3(mixed $a, mixed $b, mixed $c): string { return $this->tag . ":m3:$a,$b,$c"; }
                    public function m4(mixed $a, mixed $b, mixed $c, mixed $d): string { return $this->tag . ":m4:$a,$b,$c,$d"; }
                    public static function s0(): string { return static::class . ':s0'; }
                    public static function s2(mixed $a, mixed $b): string { return static::class . ":s2:$a,$b"; }
                    public static function plainStatic(mixed $x): string { return "plain:$x"; }
                    public function makeClosure(string $prefix): Closure {
                        return function (mixed $x = 'def', mixed $y = '') use ($prefix): string {
                            return $this->tag . ':' . $this->secret . ':' . $prefix . ':' . $x . ':' . $y;
                        };
                    }
                    public function __call(string $name, array $args): string {
                        return $this->tag . ':magic:' . $name . '(' . implode(',', $args) . ')';
                    }
                    public static function __callStatic(string $name, array $args): string {
                        return static::class . ':smagic:' . $name . '(' . implode(',', $args) . ')';
                    }
                }

                class SubSvc extends BaseSvc {
                    public function invokeRelative(): string {
                        return call_user_func('parent::s0') . '|' . call_user_func(['static', 's2'], 'p', 'q');
                    }
                }

                class Invokable {
                    public function __construct(private string $id) {}
                    public function __invoke(mixed $a = '0', mixed $b = '0', mixed $c = '0', mixed $d = '0'): string {
                        return "inv:{$this->id}:$a,$b,$c,$d";
                    }
                }

                class ScopeBox {
                    private string $hidden = 'vault';
                }

                // 1. call_user_func 0/1/2/3/4 args on plain functions + builtins.
                echo call_user_func('fn0'), '|',
                     call_user_func('fn1', 1), '|',
                     call_user_func('fn2', 1, 2), '|',
                     call_user_func('fn3', 1, 2, 3), '|',
                     call_user_func('fn4', 1, 2, 3, 4), '|',
                     call_user_func('strlen', 'hello'), '|',
                     call_user_func('substr', 'abcdef', 1, 3), "\\n";

                // 2. call_user_func on closures (plain, with $this + use captures, static vars, rebound scope, [$cl, '__invoke']).
                $leafCl = fn($x = 'z') => "leaf:$x";
                $svc = new BaseSvc('S');
                $boundCl = $svc->makeClosure('P');
                $statCl = function () {
                    static $n = 0;
                    $n++;
                    return $n;
                };
                $unscoped = function (): string { return $this->hidden; };
                $rebound = $unscoped->bindTo(new ScopeBox(), ScopeBox::class);
                $fcc = strlen(...);
                echo call_user_func($leafCl), '|',
                     call_user_func($leafCl, 'hi'), '|',
                     call_user_func($boundCl, 'v1', 'v2'), '|',
                     call_user_func([$boundCl, '__invoke'], 'v3'), '|',
                     call_user_func($statCl), ',', call_user_func($statCl), '|',
                     call_user_func($rebound), '|',
                     call_user_func($fcc, 'abcd'), "\\n";

                // 3. call_user_func on [$obj, 'method'], [Cls, 'static'], 'Cls::static', invokable, __call, __callStatic.
                $inv = new Invokable('I');
                echo call_user_func([$svc, 'm0']), '|',
                     call_user_func([$svc, 'm1'], 'a'), '|',
                     call_user_func([$svc, 'm2'], 'a', 'b'), '|',
                     call_user_func([$svc, 'm3'], 'a', 'b', 'c'), '|',
                     call_user_func([$svc, 'm4'], 'a', 'b', 'c', 'd'), "\\n";
                echo call_user_func([SubSvc::class, 's0']), '|',
                     call_user_func([SubSvc::class, 's2'], 'x', 'y'), '|',
                     call_user_func([BaseSvc::class, 'plainStatic'], 7), '|',
                     call_user_func('SubSvc::s2', 'u', 'v'), '|',
                     call_user_func([$svc, 'dynM'], 1, 2), '|',
                     call_user_func([SubSvc::class, 'dynS'], 9), "\\n";
                echo call_user_func($inv), '|',
                     call_user_func($inv, 'a'), '|',
                     call_user_func($inv, 'a', 'b'), '|',
                     call_user_func($inv, 'a', 'b', 'c'), '|',
                     call_user_func($inv, 'a', 'b', 'c', 'd'), "\\n";

                // 4. call_user_func with named arguments (including variadic named extras).
                echo call_user_func('fnNamed', c: '3', a: '1'), '|',
                     call_user_func('fnVar', 'H', x: 10, y: 20), "\\n";

                // 5. call_user_func_array: packed variable arrays (forward) and temporary arrays (forwardOwned) for 0..4 args.
                $a0 = []; $a1 = ['p']; $a2 = ['p', 'q']; $a3 = ['p', 'q', 'r']; $a4 = ['p', 'q', 'r', 's'];
                echo call_user_func_array('fn0', $a0), '|',
                     call_user_func_array('fn1', $a1), '|',
                     call_user_func_array('fn2', $a2), '|',
                     call_user_func_array('fn3', $a3), '|',
                     call_user_func_array('fn4', $a4), "\\n";
                echo call_user_func_array([$svc, 'm0'], []), '|',
                     call_user_func_array([$svc, 'm1'], ['1']), '|',
                     call_user_func_array([$svc, 'm2'], ['1', '2']), '|',
                     call_user_func_array([$svc, 'm3'], ['1', '2', '3']), '|',
                     call_user_func_array([$svc, 'm4'], ['1', '2', '3', '4']), "\\n";
                echo call_user_func_array($boundCl, ['k1', 'k2']), '|',
                     call_user_func_array([$boundCl, '__invoke'], $a1), '|',
                     call_user_func_array($inv, $a2), '|',
                     call_user_func_array($inv, ['w', 'x', 'y']), '|',
                     call_user_func_array([SubSvc::class, 's2'], $a2), '|',
                     call_user_func_array([SubSvc::class, 's2'], ['m', 'n']), '|',
                     call_user_func_array([$svc, 'dynArr'], ['e1', 'e2']), "\\n";

                // 6. call_user_func_array on builtins with owned temporary arrays (0..4 args) and array_slice.
                echo call_user_func_array('strlen', ['hello']), '|',
                     call_user_func_array('substr', ['abcdef', 2]), '|',
                     call_user_func_array('substr', ['abcdef', 1, 4]), '|',
                     call_user_func_array('fn2', array_slice($a4, 1, 2)), "\\n";

                // 7. call_user_func_array with string-keyed named arguments (fixed, variadic, __call).
                echo call_user_func_array('fnNamed', ['c' => 'Z', 'a' => 'X']), '|',
                     call_user_func_array('fnVar', ['head', 'k1' => 'v1', 'k2' => 'v2']), '|',
                     call_user_func_array([$svc, 'magicNamed'], ['x' => 'vx', 'y' => 'vy']), "\\n";

                // 8. Relative callables via call_user_func (captures deprecation notice).
                set_error_handler(function ($no, $str) {
                    echo "DIAG:$str;";
                    return true;
                });
                $sub = new SubSvc('SUB');
                echo $sub->invokeRelative(), "\\n";
                restore_error_handler();
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(expected, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(expected, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(expected.contains("fn0|fn1:1|fn2:1,2|fn3:1,2,3|fn4:1,2,3,4|5|bcd"));
        assertTrue(expected.contains("leaf:z|leaf:hi|S:base_secret:P:v1:v2|S:base_secret:P:v3:|1,2|vault|4"));
        assertTrue(expected.contains("SubSvc:s0|SubSvc:s2:x,y|plain:7|SubSvc:s2:u,v|S:magic:dynM(1,2)|SubSvc:smagic:dynS(9)"));
        assertTrue(expected.contains("inv:I:0,0,0,0|inv:I:a,0,0,0|inv:I:a,b,0,0|inv:I:a,b,c,0|inv:I:a,b,c,d"));
        assertTrue(expected.contains("1-B-3|H:x=10,y=20"));
        assertTrue(expected.contains("X-B-Z|head:k1=v1,k2=v2|S:magic:magicNamed(vx,vy)"));
        assertTrue(expected.contains("SubSvc:s0|SubSvc:s2:p,q"));
    }

    @Test void spreadCallsNestedRecursiveNamedHolesGeneratorAndOverflow(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("spread_pool.php");
        Files.writeString(script, """
                <?php
                class Loud {
                    public function __construct(public string $tag) {}
                    public function __destruct() { echo "D:{$this->tag};"; }
                }
                class NoCtor {}
                class WithCtor {
                    public string $joined;
                    public function __construct(string ...$parts) { $this->joined = implode('-', $parts); }
                }

                function sumAll(int ...$xs): int {
                    $s = 0;
                    foreach ($xs as $x) $s += $x;
                    return $s;
                }
                function fmt3(string $a = 'A', string $b = 'B', string $c = 'C'): string {
                    return "$a/$b/$c";
                }
                function recSpread(int $depth, array $tail): int {
                    if ($depth <= 0) return sumAll(...$tail);
                    $next = [$depth, ...$tail];
                    if (count($next) > 3) $next = array_slice($next, 0, 3);
                    return $depth + recSpread($depth - 1, $next);
                }
                function outerEval(mixed $a, mixed $b, mixed $c): string {
                    return "$a|$b|$c";
                }
                function innerTag(string $x, string $y): string {
                    return "($x+$y)";
                }
                function byRefFn(int &$a, int &$b): int {
                    $a += 10;
                    $b += 20;
                    return $a + $b;
                }
                function genSpread(): Generator {
                    $p1 = yield 'need1';
                    $p2 = yield 'need2';
                    $res = fmt3(...$p1, ...$p2);
                    return $res;
                }

                // 1. 0, 1, 2, 3, 4, 5, 40 arg spread calls (tests inline v0..v3 + overflow > 32 reset).
                $arr40 = range(1, 40);
                echo sumAll(...[]), '|',
                     sumAll(...[5]), '|',
                     sumAll(...[5, 6]), '|',
                     sumAll(...[5, 6, 7]), '|',
                     sumAll(...[5, 6, 7, 8]), '|',
                     sumAll(...$arr40), "\\n";

                // 2. Deeply recursive spread (> pool size 16) + nested spread inside argument evaluation.
                echo 'rec24=' . recSpread(24, [1, 2]), "\\n";
                echo outerEval(...[innerTag(...['a', 'b']), innerTag(...['c', 'd'])], c: innerTag(...['e', 'f'])), "\\n";

                // 3. Named arguments with holes + unpacked string-keyed arrays + Traversable.
                $trav = new ArrayIterator(['c' => 'T3', 'a' => 'T1']);
                echo fmt3(c: 'C1'), '|',
                     fmt3(b: 'B1', a: 'A1'), '|',
                     fmt3(...['c' => 'C2', 'a' => 'A2']), '|',
                     fmt3(...$trav), "\\n";

                // 4. Spread into constructors (including class with no __construct).
                $nc = new NoCtor(...[]);
                $wc = new WithCtor(...['x', 'y', 'z']);
                echo get_class($nc) . '|' . $wc->joined, "\\n";

                // 5. Spread with by-reference parameters.
                $x = 1; $y = 2;
                $refs = [&$x, &$y];
                echo 'ref=' . byRefFn(...$refs) . ",x=$x,y=$y\\n";

                // 6. Spread inside a Generator (frame-mode acquireForFrame + release lifecycle).
                $g = genSpread();
                echo $g->current(), '|';
                echo $g->send(['G1']), '|';
                $g->send(['c' => 'G3']);
                echo $g->getReturn(), "\\n";

                // 7. Spread with exceptions mid-argument and mid-call + exact D17 destructor ordering.
                function boomSpread(mixed $x, mixed $y): void {
                    echo "IN_BOOM;";
                    throw new RuntimeException('spread_boom');
                }
                function throwMid(): array {
                    throw new RuntimeException('mid_arg');
                }
                try {
                    boomSpread(...[new Loud('s1'), new Loud('s2')]);
                } catch (RuntimeException $e) {
                    echo 'CAUGHT:' . $e->getMessage() . ';';
                }
                unset($e);
                echo "\\n";
                try {
                    outerEval(new Loud('pre'), ...throwMid());
                } catch (RuntimeException $e) {
                    echo 'CAUGHT2:' . $e->getMessage() . ';';
                }
                unset($e);
                echo "\\n";
                // Ensure pool remains healthy after exceptions.
                echo 'afterErr=' . fmt3(...['ok1', 'ok2', 'ok3']), "\\n";
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(expected, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(expected, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(expected.contains("0|5|11|18|26|820"));
        assertTrue(expected.contains("(a+b)|(c+d)|(e+f)"));
        assertTrue(expected.contains("A/B/C1|A1/B1/C|A2/B/C2|T1/B/T3"));
        assertTrue(expected.contains("NoCtor|x-y-z"));
        assertTrue(expected.contains("ref=33,x=11,y=22"));
        assertTrue(expected.contains("need1|need2|G1/B/G3"));
        assertTrue(expected.contains("afterErr=ok1/ok2/ok3"));
    }

    @Test void byRefWarningsExceptionsDestructorsAndBacktrace(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cuf_semantics.php");
        Files.writeString(script, """
                <?php
                class Loud {
                    public function __construct(public string $tag) {}
                    public function __destruct() { echo "D:{$this->tag};"; }
                }
                class StrLoud {
                    public function __construct(public string $tag) {}
                    public function __toString(): string { echo "STR:{$this->tag};"; return $this->tag; }
                    public function __destruct() { echo "D:{$this->tag};"; }
                }
                class Holder {
                    public function __construct(public string $tag) {}
                    public function run(mixed $arg): string {
                        global $gRef;
                        $gRef = null;
                        return $this->tag . ':' . $arg;
                    }
                    public function __destruct() { echo "D:{$this->tag};"; }
                }

                // 1. By-ref params: call_user_func warns (value given); call_user_func_array with &$x mutates.
                $warnings = [];
                set_error_handler(function ($no, $str) use (&$warnings) {
                    $warnings[] = $str;
                    return true;
                });
                function incRef(int &$n): int {
                    $n += 5;
                    return $n;
                }
                $v = 10;
                $r1 = call_user_func('incRef', $v);
                echo "cuf_ref=$r1,v=$v,warns=" . count($warnings) . "\\n";
                $r2 = call_user_func_array('incRef', [&$v]);
                echo "cufa_ref=$r2,v=$v,warns=" . count($warnings) . "\\n";
                $cap = 'CAP';
                $refClosure = function (int &$n) use ($cap): string {
                    $n += 1;
                    return $cap . ':' . $n;
                };
                echo 'refCl=' . call_user_func($refClosure, 4) . ',warns=' . count($warnings) . "\\n";
                restore_error_handler();

                // 2. [&$obj, 'method'] referenced receiver stays alive if $obj is cleared mid-call.
                $gRef = new Holder('H');
                $pair = [&$gRef, 'run'];
                echo 'refRecv=' . call_user_func($pair, 'ok') . ';';
                $pair = null;
                echo "\\n";

                // 3. Owned temporary array into builtin converts object at conversion time.
                echo 'len=' . call_user_func_array('strlen', [new StrLoud('abc')]) . ';';
                echo "\\n";

                // 4. Exceptions mid-call + invalid callbacks must release owned arguments cleanly (D17).
                function throwsUser(mixed $a, mixed $b): void {
                    echo "BEFORE_THROW;";
                    throw new RuntimeException('boom_cuf');
                }
                try {
                    call_user_func('throwsUser', new Loud('u1'), new Loud('u2'));
                } catch (RuntimeException $e) {
                    echo 'C1:' . $e->getMessage() . ';';
                }
                unset($e);
                echo "\\n";
                try {
                    call_user_func_array('throwsUser', [new Loud('a1'), new Loud('a2')]);
                } catch (RuntimeException $e) {
                    echo 'C2:' . $e->getMessage() . ';';
                }
                unset($e);
                echo "\\n";
                foreach (['no_such_fn_xyz', [new stdClass(), 'missing'], [Holder::class, 'run'], 12345] as $bad) {
                    try {
                        call_user_func($bad, new Loud('bad'));
                    } catch (TypeError $e) {
                        echo 'TE:' . (str_contains($e->getMessage(), 'must be a valid callback') ? 'ok' : $e->getMessage()) . ';';
                    }
                }
                echo "\\n";
                try {
                    call_user_func_array([new stdClass(), 'missing'], [new Loud('badArr')]);
                } catch (Error $e) {
                    echo 'ERR_MISS:ok;';
                }
                echo "\\n";

                // 5. debug_backtrace() through call_user_func, call_user_func_array, and spread.
                class Tracer {
                    public function traceTarget(string $x, string $y): string {
                        $bt = debug_backtrace(DEBUG_BACKTRACE_PROVIDE_OBJECT, 3);
                        $top = $bt[0];
                        $caller = $bt[1] ?? [];
                        return ($top['class'] ?? '') . ($top['type'] ?? '') . $top['function']
                            . '(' . implode(',', $top['args']) . ')<-' . ($caller['function'] ?? 'top');
                    }
                }
                function viaCuf(Tracer $t): string { return call_user_func([$t, 'traceTarget'], 'a', 'b'); }
                function viaCufa(Tracer $t): string { return call_user_func_array([$t, 'traceTarget'], ['c', 'd']); }
                function viaSpread(Tracer $t): string { $args = ['e', 'f']; return $t->traceTarget(...$args); }
                $tr = new Tracer();
                echo viaCuf($tr), '|', viaCufa($tr), '|', viaSpread($tr), "\\n";
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(expected, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(expected, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(expected.contains("cuf_ref=15,v=10,warns=1"), expected);
        assertTrue(expected.contains("cufa_ref=15,v=15,warns=1"), expected);
        assertTrue(expected.contains("refCl=CAP:5,warns=2"), expected);
        assertTrue(expected.contains("STR:abc;D:abc;len=3;"), "destructor at conversion: " + expected);
        assertTrue(expected.contains("Tracer->traceTarget(a,b)<-viaCuf|Tracer->traceTarget(c,d)<-viaCufa|Tracer->traceTarget(e,f)<-viaSpread"), expected);

        // Verify restoreFrom keeps pools isolated and clean across requests.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        B1Snapshot clean = ctx.freezePureData();
        ctx.restoreFrom(clean);
        byte[] srcBytes = Files.readAllBytes(script);
        B1Callable entry = B1Compiler.compileB1(
                PhpIrLowerer.lowerB1File(script.toString(), srcBytes, f -> false, c -> false), ctx, 7500).entry();
        for (int round = 1; round <= 3; round++) {
            if (round > 1) ctx.restoreFrom(clean);
            out.reset();
            ctx.runCliScript(entry);
            assertEquals(expected, out.toString(StandardCharsets.UTF_8), "restoreFrom round " + round);
            assertEquals(0, ctx.liveDestructibleCount(), "restoreFrom round " + round);
            assertEquals(0, ctx.gcRootCount(), "restoreFrom round " + round);
        }
        ctx.shutdown();
    }

    @Test void multiWorkerSharedCodeCacheCallUserFuncAndSpreadSafety(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cuf_concurrent.php");
        Files.writeString(script, """
                <?php
                class Pipeline {
                    public function __construct(private array $pipes) {}
                    public function send(mixed $passable): mixed {
                        $dest = fn($x) => "FINAL:$x";
                        $stack = array_reduce(
                            array_reverse($this->pipes),
                            fn($next, $pipe) => fn($p) => is_callable($pipe)
                                ? call_user_func($pipe, $p, $next)
                                : call_user_func_array([$pipe, 'handle'], [$p, $next]),
                            $dest
                        );
                        return $stack(...[$passable]);
                    }
                }
                class PipeStep {
                    public function __construct(private string $name) {}
                    public function handle(string $p, Closure $next): string {
                        return $next($this->name . '(' . $p . ')');
                    }
                }
                $p = new Pipeline([
                    new PipeStep('A'),
                    fn($v, $next) => $next("CL($v)"),
                    new PipeStep('B'),
                ]);
                $out = [];
                for ($i = 0; $i < 20; $i++) {
                    $out[] = $p->send("req$i");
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
