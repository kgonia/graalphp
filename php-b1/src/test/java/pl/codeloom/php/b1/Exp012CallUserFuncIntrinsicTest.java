package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Targeted unit tests for exp012: compiler intrinsic for positional call_user_func (root/global and
 * namespace-fallback with shadow guard) bypassing B1Builtin.framed / B1ArgFrame / dispatch.
 */
class Exp012CallUserFuncIntrinsicTest {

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
        } catch (pl.codeloom.php.b1.runtime.B1Thrown t) {
            throw new AssertionError("Uncaught PHP " + t.exception.read("message")
                    + " at " + t.exception.read("file") + ":" + t.exception.read("line"), t);
        } finally {
            if (slow) System.clearProperty("b1.slow");
        }
    }

    @Test void emitsDirectCallUserFuncBytecodeAndPassesB1Lint() {
        String php = """
                <?php
                namespace App\\Sub {
                    function nsZero($fn) { return call_user_func($fn); }
                    function nsTwo($fn, $a, $b) { return call_user_func($fn, $a, $b); }
                    function fqZero($fn) { return \\call_user_func($fn); }
                    function fqThree($fn, $a, $b, $c) { return \\call_user_func($fn, $a, $b, $c); }
                }
                namespace {
                    function rootOne($fn, $a) { return call_user_func($fn, $a); }
                }
                """;
        IrUnit unit = PhpIrLowerer.lowerB1File("exp012_emit.php", php.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        for (IrUnit.IrFunction fn : unit.functions()) {
            if (fn.fileBody()) continue;
            byte[] bytes = B1ClassFileEmitter.emit(B1CfgLowerer.lower(fn));
            B1Lint.requireClean(bytes, B1Lint.Kind.EMITTED);
            ClassModel model = ClassFile.of().parse(bytes);
            MethodModel run = model.methods().stream()
                    .filter(m -> m.methodName().equalsString("run"))
                    .findFirst().orElseThrow();
            List<String> calls = new ArrayList<>();
            for (CodeElement el : run.code().orElseThrow()) {
                if (el instanceof InvokeInstruction inv) {
                    calls.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                }
            }
            String name = fn.name();
            if (name.endsWith("fqZero")) {
                assertTrue(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.callUserFuncDirect0"), calls.toString());
                assertFalse(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.function"), calls.toString());
                assertFalse(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.directCall"), calls.toString());
                assertFalse(calls.contains("pl/codeloom/php/b1/runtime/B1Callable.invoke1"), calls.toString());
            } else if (name.endsWith("fqThree")) {
                assertTrue(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.callUserFuncDirect3"), calls.toString());
                assertFalse(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.function"), calls.toString());
            } else if (name.endsWith("rootOne")) {
                assertTrue(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.callUserFuncDirect1"), calls.toString());
                assertFalse(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.function"), calls.toString());
            } else if (name.endsWith("nsZero")) {
                assertTrue(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.namespacedFunction"), calls.toString());
                assertTrue(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.callUserFuncDirect0"), calls.toString());
            } else if (name.endsWith("nsTwo")) {
                assertTrue(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.namespacedFunction"), calls.toString());
                assertTrue(calls.contains("pl/codeloom/php/b1/runtime/B1RequestContext.callUserFuncDirect2"), calls.toString());
            }
        }
    }

    @Test void globalNamespacedShadowedAliasedAndArities(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cuf_ns_shadow.php");
        Files.writeString(script, """
                <?php
                namespace Unshadowed {
                    function runAll(callable $c0, callable $c1, callable $c2, callable $c3, callable $c4): string {
                        return call_user_func($c0) . '|'
                             . call_user_func($c1, 'a') . '|'
                             . call_user_func($c2, 'a', 'b') . '|'
                             . call_user_func($c3, 'a', 'b', 'c') . '|'
                             . call_user_func($c4, 'a', 'b', 'c', 'd') . '|'
                             . \\call_user_func($c0) . '|'
                             . CALL_USER_FUNC($c1, 'CI') . '|'
                             . call_user_func_array($c2, ['x', 'y']);
                    }
                    function runNoDiscard(): void {
                        // Unqualified call_user_func in a namespace does not propagate #[\\NoDiscard].
                        call_user_func('globalNd');
                    }
                }

                namespace Shadowed {
                    #[\\NoDiscard]
                    function call_user_func($first, &$ref = null, $third = 'd3', $fourth = 'd4'): string {
                        if ($ref !== null) { $ref = $ref . '!'; }
                        return "SHADOW:$first,$ref,$third,$fourth";
                    }
                    function testShadow(): string {
                        $x = 'v';
                        $r1 = call_user_func('k', $x);
                        $r2 = call_user_func('k', $x, 't3', 't4');
                        $r3 = \\call_user_func('strtoupper', 'ok');
                        $r4 = \\Shadowed\\call_user_func('q');
                        // Discarding shadowed #[\\NoDiscard] function MUST warn.
                        call_user_func('discarded');
                        return "$r1|$x|$r2|$r3|$r4";
                    }
                }

                namespace LateShadow {
                    function invoke($cb): string {
                        return call_user_func($cb);
                    }
                    function runLate(bool $define): string {
                        $before = invoke(fn() => 'BEFORE');
                        if ($define && !function_exists(__NAMESPACE__ . '\\\\call_user_func')) {
                            function call_user_func($x): string { return 'LATE_SHADOW'; }
                        }
                        $after = invoke(fn() => 'AFTER');
                        return "$before|$after";
                    }
                }

                namespace Aliased {
                    use function \\call_user_func as cuf;
                    function other($x): string { return "OTHER:$x"; }
                }
                namespace AliasedUse {
                    use function \\Aliased\\other as call_user_func;
                    use function \\call_user_func as realCuf;
                    function runAlias(): string {
                        return call_user_func('hi') . '|' . realCuf(fn($v) => "REAL:$v", 'ok');
                    }
                }

                namespace {
                    #[\\NoDiscard]
                    function globalNd(): string { return 'nd_val'; }

                    function f0(): string { return '0'; }
                    function f1($a): string { return "1:$a"; }
                    function f2($a, $b): string { return "2:$a,$b"; }
                    function f3($a, $b, $c): string { return "3:$a,$b,$c"; }
                    function f4($a, $b, $c, $d): string { return "4:$a,$b,$c,$d"; }
                    function fNamed(string $a = 'A', string $b = 'B'): string { return "$a/$b"; }

                    class ClosureHost {
                        private string $secret = 'S';
                        public function __construct(private string $id) {}
                        public function make(): Closure {
                            $tag = 'T';
                            return function ($x = '0', $y = '0', $z = '0') use ($tag): string {
                                return "{$this->id}:{$this->secret}:$tag:$x,$y,$z";
                            };
                        }
                    }

                    $warns = [];
                    set_error_handler(function ($no, $msg) use (&$warns) {
                        $warns[] = $msg;
                        return true;
                    });

                    // 1. Namespaced unshadowed 0/1/2/3/4 args + \\call_user_func + case-insensitive + call_user_func_array.
                    echo Unshadowed\\runAll('f0', 'f1', 'f2', 'f3', 'f4'), "\\n";

                    // 2. Root global 0/1/2/3/4 args + closures with $this + spread + named args + 0-arg error.
                    $host = new ClosureHost('H');
                    $cl = $host->make();
                    $sp = ['p', 'q'];
                    echo call_user_func($cl), '|',
                         call_user_func($cl, '1'), '|',
                         call_user_func($cl, '1', '2'), '|',
                         call_user_func($cl, '1', '2', '3'), '|',
                         \\call_user_func($cl, 'a', 'b'), '|',
                         call_user_func('fNamed', b: 'B2', a: 'A2'), '|',
                         call_user_func('f2', ...$sp), '|',
                         call_user_func_array($cl, ['u', 'v', 'w']), "\\n";
                    try {
                        call_user_func();
                    } catch (ArgumentCountError $e) {
                        echo 'ACE:' . (str_contains($e->getMessage(), 'at least 1 argument') ? 'ok' : $e->getMessage()), "\\n";
                    }

                    // 3. #[\\NoDiscard] semantics: root discarded warns; used/(void)/namespaced/nested-dynamic do not.
                    $w0 = count($warns);
                    call_user_func('globalNd');
                    $w1 = count($warns);
                    $used = call_user_func('globalNd');
                    (void) call_user_func('globalNd');
                    Unshadowed\\runNoDiscard();
                    call_user_func('call_user_func', 'globalNd');
                    $w2 = count($warns);
                    echo "ND:$used,rootWarn=" . ($w1 - $w0) . ",extraWarns=" . ($w2 - $w1), "\\n";

                    // 4. Shadowed namespace (by-ref + #[\\NoDiscard] on shadow + \\call_user_func bypass).
                    $ws0 = count($warns);
                    echo Shadowed\\testShadow(), '|shadowWarns=' . (count($warns) - $ws0), "\\n";

                    // 5. Late conditional shadowing invalidates namespaced cache mid-request.
                    echo LateShadow\\runLate(true), "\\n";

                    // 6. use function aliases.
                    echo AliasedUse\\runAlias(), "\\n";

                    restore_error_handler();
                }
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String slow = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(slow, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(slow, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(slow.contains("0|1:a|2:a,b|3:a,b,c|4:a,b,c,d|0|1:CI|2:x,y"), slow);
        assertTrue(slow.contains("H:S:T:0,0,0|H:S:T:1,0,0|H:S:T:1,2,0|H:S:T:1,2,3|H:S:T:a,b,0|A2/B2|2:p,q|H:S:T:u,v,w"), slow);
        assertTrue(slow.contains("ACE:ok"), slow);
        assertTrue(slow.contains("ND:nd_val,rootWarn=1,extraWarns=0"), slow);
        assertTrue(slow.contains("SHADOW:k,v!,d3,d4|v!!|SHADOW:k,v!!,t3,t4|OK|SHADOW:q,,d3,d4|shadowWarns=1"), slow);
        assertTrue(slow.contains("BEFORE|LATE_SHADOW"), slow);
        assertTrue(slow.contains("OTHER:hi|REAL:ok"), slow);

        // Verify restoreFrom keeps late-shadow function tables isolated across requests.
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
            assertEquals(slow, out.toString(StandardCharsets.UTF_8), "restoreFrom round " + round);
            assertEquals(0, ctx.liveDestructibleCount(), "restoreFrom round " + round);
            assertEquals(0, ctx.gcRootCount(), "restoreFrom round " + round);
        }
        ctx.shutdown();
    }

    @Test void exceptionsDestructorsKeptRefWantGeneratorAndBacktrace(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cuf_semantics.php");
        Files.writeString(script, """
                <?php
                namespace TraceNs {
                    function viaNs(object $t): string {
                        return call_user_func(
                            [$t, 'trace'],
                            'ns1',
                            'ns2'
                        );
                    }
                    function viaFq(object $t): string {
                        return \\call_user_func(
                            [$t, 'trace'],
                            'fq1',
                            'fq2'
                        );
                    }
                }

                namespace {
                    class Loud {
                        public function __construct(public string $tag, private bool $throwOnDestruct = false) {}
                        public function __invoke(mixed $x = ''): string {
                            $xv = $x instanceof Loud ? $x->tag : (string) $x;
                            return "INV:{$this->tag}:$xv";
                        }
                        public function __destruct() {
                            echo "D:{$this->tag};";
                            if ($this->throwOnDestruct) {
                                throw new RuntimeException("dtor:{$this->tag}");
                            }
                        }
                    }

                    class MagicBag {
                        public function __get(string $name): mixed {
                            if ($name === 'cb') return new Loud('magicCb');
                            return new Loud('magicArg');
                        }
                    }

                    class StrLoud {
                        public function __construct(public string $tag) {}
                        public function __toString(): string { echo "STR:{$this->tag};"; return $this->tag; }
                        public function __destruct() { echo "D:{$this->tag};"; }
                    }

                    function one(mixed $x): string { echo "IN;"; return 'ok'; }
                    function makeRet(mixed $x): Loud { echo "MAKE;"; return new Loud('ret'); }
                    function boomUser(mixed $a, mixed $b): void { echo "BOOM;"; throw new RuntimeException('boom_callee'); }
                    function throwArg(): mixed { throw new RuntimeException('boom_arg'); }
                    function passThrough(mixed $x): mixed { return $x; }
                    function takeByRef(mixed &$x): string { return "BYREF:$x"; }

                    // Helper running the same scenarios via direct intrinsic vs dynamic $dyn = 'call_user_func'.
                    function runDestructorCases(bool $dynamic): void {
                        $dyn = 'call_user_func';
                        // 1. Sub-expression destructor timing: first call releases its temporary BEFORE second call runs!
                        $pair = $dynamic
                            ? [$dyn('one', new Loud('s1')), $dyn('one', new Loud('s2'))]
                            : [call_user_func('one', new Loud('s1')), call_user_func('one', new Loud('s2'))];
                        echo 'PAIR=' . implode(',', $pair) . "\\n";

                        // 2. Arg 1 mutates variable holding arg 0: arg 0 stays alive across call, destroyed right after.
                        $cb = new Loud('mutCb');
                        $r = $dynamic
                            ? $dyn($cb, ($cb = null))
                            : call_user_func($cb, ($cb = null));
                        echo "MUT=$r;after\\n";

                        // 3. Callee clears global holding its argument (extra arg) and its own callback.
                        global $gArg, $gCb;
                        $gArg = new Loud('gArg');
                        $gCb = function () { global $gArg, $gCb; $gArg = null; $gCb = null; echo 'CLEARED;'; return 'ok'; };
                        $r = $dynamic ? $dyn($gCb, $gArg) : call_user_func($gCb, $gArg);
                        echo "CLR=$r;after\\n";

                        // 4. Exception in arg 2 releases already-evaluated arg 1 cleanly.
                        try {
                            if ($dynamic) $dyn(new Loud('preCb'), new Loud('preA1'), throwArg());
                            else call_user_func(new Loud('preCb'), new Loud('preA1'), throwArg());
                        } catch (RuntimeException $e) {
                            echo 'ARG_EX=' . $e->getMessage() . ';';
                        }
                        unset($e);
                        echo "\\n";

                        // 5. Exception in callee releases callback + args in left-to-right order before catch.
                        try {
                            if ($dynamic) $dyn('boomUser', new Loud('u1'), new Loud('u2'));
                            else call_user_func('boomUser', new Loud('u1'), new Loud('u2'));
                        } catch (RuntimeException $e) {
                            echo 'CALLEE_EX=' . $e->getMessage() . ';';
                        }
                        unset($e);
                        echo "\\n";

                        // 6. Invalid callback releases owned args in order before TypeError catch.
                        try {
                            if ($dynamic) $dyn('missing_fn_xyz', new Loud('bad1'), new Loud('bad2'));
                            else call_user_func('missing_fn_xyz', new Loud('bad1'), new Loud('bad2'));
                        } catch (TypeError $e) {
                            echo 'BAD_CB=' . (str_contains($e->getMessage(), 'must be a valid callback') ? 'ok' : $e->getMessage()) . ';';
                        }
                        unset($e);
                        echo "\\n";

                        // 7. Destructor throws on normal return: returned owned object MUST also be released!
                        try {
                            $v = $dynamic
                                ? $dyn('makeRet', new Loud('throwArg', true))
                                : call_user_func('makeRet', new Loud('throwArg', true));
                        } catch (RuntimeException $e) {
                            echo 'DTOR_RET=' . $e->getMessage() . ';';
                        }
                        unset($e);
                        echo "\\n";

                        // 8. Destructor throws while unwinding TypeError from invalid callback (chained previous!).
                        try {
                            if ($dynamic) $dyn('missing_fn_chain', new Loud('chain1', true), new Loud('chain2'));
                            else call_user_func('missing_fn_chain', new Loud('chain1', true), new Loud('chain2'));
                        } catch (Throwable $e) {
                            $prev = $e->getPrevious() ? get_class($e->getPrevious()) : 'none';
                            echo 'CHAIN=' . $e->getMessage() . '<-' . $prev . ';';
                        }
                        unset($e);
                        echo "\\n";

                        // 9. Magic __get returning destructible callback and argument (kept stack).
                        $bag = new MagicBag();
                        $mr = $dynamic ? $dyn($bag->cb, $bag->arg) : call_user_func($bag->cb, $bag->arg);
                        echo "MAGIC=$mr;after\\n";

                        // 10. Builtin target converting Stringable argument.
                        $len = $dynamic ? $dyn('strlen', new StrLoud('abcd')) : call_user_func('strlen', new StrLoud('abcd'));
                        echo "LEN=$len;after\\n";

                        // 11. Nested call_user_func passed as argument to another function (exercises refWantCall).
                        echo 'NESTED=' . passThrough($dynamic ? $dyn('strtoupper', 'abc') : call_user_func('strtoupper', 'abc')) . "\\n";
                    }

                    ob_start();
                    runDestructorCases(false);
                    $directOut = ob_get_clean();

                    ob_start();
                    runDestructorCases(true);
                    $dynamicOut = ob_get_clean();

                    echo "PARITY=" . ($directOut === $dynamicOut ? "MATCH" : "MISMATCH") . "\\n";
                    echo $directOut;

                    // 12. Passing call_user_func result to by-ref parameter and assign-by-ref emit Notice.
                    $notices = [];
                    set_error_handler(function ($no, $str) use (&$notices) {
                        $notices[] = $str;
                        return true;
                    });
                    $x =& call_user_func('strtoupper', 'ref');
                    $y = takeByRef(call_user_func('strtoupper', 'arg'));
                    restore_error_handler();
                    echo "REF=$x|$y|notices=" . count($notices) . "\\n";

                    // 13. Mode.FRAME (function using compact + generator) with call_user_func.
                    function frameModeFn(callable $cb, string $v): string {
                        $arr = compact('v');
                        return call_user_func($cb, $arr['v']);
                    }
                    function genModeFn(callable $cb): Generator {
                        $a = yield call_user_func($cb, 'g1');
                        return call_user_func($cb, $a);
                    }
                    echo 'FRAME=' . frameModeFn(fn($s) => "F:$s", 'ok') . '|';
                    $g = genModeFn(fn($s) => "G:$s");
                    echo $g->current() . '|';
                    $g->send('g2');
                    echo $g->getReturn() . "\\n";

                    // 14. debug_backtrace() through root, \\call_user_func, namespaced call_user_func, and call_user_func_array.
                    class Tracer {
                        public function trace(string $a, string $b): string {
                            $bt = debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS, 3);
                            $top = $bt[0];
                            $caller = $bt[1] ?? [];
                            return ($top['class'] ?? '') . ($top['type'] ?? '') . $top['function']
                                . '@' . ($top['line'] ?? 0)
                                . '<-' . ($caller['function'] ?? 'top');
                        }
                    }
                    function viaRoot(Tracer $t): string {
                        return call_user_func(
                            [$t, 'trace'],
                            'r1',
                            'r2'
                        );
                    }
                    function viaCufa(Tracer $t): string {
                        return call_user_func_array([$t, 'trace'], ['c1', 'c2']);
                    }
                    $tr = new Tracer();
                    echo 'BT:' . viaRoot($tr) . '|' . TraceNs\\viaNs($tr) . '|' . TraceNs\\viaFq($tr) . '|' . viaCufa($tr) . "\\n";
                }
                """, StandardCharsets.UTF_8);

        B1CodeCache cache = new B1CodeCache();
        String slow = runPhp(script, null, true);
        String fastCold = runPhp(script, cache, false);
        String fastWarm = runPhp(script, cache, false);
        assertEquals(slow, fastCold, "fast cold must match slow Mode.FRAME");
        assertEquals(slow, fastWarm, "fast warm must match slow Mode.FRAME");
        assertTrue(slow.contains("PARITY=MATCH"), "direct intrinsic must match dynamic call_user_func:\n" + slow);
        assertTrue(slow.contains("IN;D:s1;IN;D:s2;PAIR=ok,ok"), slow);
        assertTrue(slow.contains("D:mutCb;MUT=INV:mutCb:;after"), slow);
        assertTrue(slow.contains("CLEARED;D:gArg;CLR=ok;after"), slow);
        assertTrue(slow.contains("D:preCb;D:preA1;ARG_EX=boom_arg;"), slow);
        assertTrue(slow.contains("BOOM;CALLEE_EX=boom_callee;D:u1;D:u2;"), slow);
        assertTrue(slow.contains("D:bad1;D:bad2;BAD_CB=ok;"), slow);
        assertTrue(slow.contains("MAKE;D:throwArg;D:ret;DTOR_RET=dtor:throwArg;"), slow);
        assertTrue(slow.contains("D:chain1;D:chain2;CHAIN=dtor:chain1<-TypeError;"), slow);
        assertTrue(slow.contains("D:magicCb;D:magicArg;MAGIC=INV:magicCb:magicArg;after"), slow);
        assertTrue(slow.contains("STR:abcd;D:abcd;LEN=4;after"), slow);
        assertTrue(slow.contains("NESTED=ABC"), slow);
        assertTrue(slow.contains("REF=REF|BYREF:ARG|notices=2"), slow);
        assertTrue(slow.contains("FRAME=F:ok|G:g1|G:g2"), slow);
        // Backtrace: no call_user_func frame; exact call line numbers for root, namespaced, \\call_user_func, cufa.
        assertTrue(slow.contains("Tracer->trace@") && slow.contains("<-viaRoot")
                && slow.contains("<-TraceNs\\viaNs") && slow.contains("<-TraceNs\\viaFq")
                && slow.contains("<-viaCufa"), slow);
        assertFalse(slow.contains("call_user_func"), "call_user_func must not appear as a backtrace frame: " + slow);
    }

    @Test void multiWorkerSharedCodeCacheNamespacedAndRootSafety(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cuf_concurrent_ns.php");
        Files.writeString(script, """
                <?php
                namespace Illuminate\\Support {
                    class OnceRunner {
                        public function __construct(private \\Closure $cb) {}
                        public function run(): mixed {
                            return call_user_func($this->cb);
                        }
                        public function runWith(mixed $a, mixed $b): mixed {
                            return call_user_func($this->cb, $a, $b);
                        }
                    }
                }
                namespace {
                    $out = [];
                    for ($i = 0; $i < 25; $i++) {
                        $r0 = new Illuminate\\Support\\OnceRunner(fn() => "v$i");
                        $r2 = new Illuminate\\Support\\OnceRunner(fn($x, $y) => "$x+$y=$i");
                        $out[] = $r0->run() . ':' . $r2->runWith('a', 'b') . ':' . \\call_user_func(fn($k) => $k * 2, $i);
                    }
                    echo implode('|', $out), "\\n";
                }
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
