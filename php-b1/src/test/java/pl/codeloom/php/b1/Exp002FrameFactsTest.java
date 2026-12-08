package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;
import static pl.codeloom.php.ir.IrUnit.IrFunction;

/** Targeted unit tests for exp002 (M1a): enabling B1Analysis.Facts and RUN3/STEP3/invoke3
 * on non-generator Mode.FRAME methods (chunked bodies, func_num_args/func_get_arg, b1.slow). */
class Exp002FrameFactsTest {

    private static IrUnit lower(String php) {
        return PhpIrLowerer.lowerB1File("exp002.php", php.getBytes(StandardCharsets.UTF_8), name -> false, name -> false);
    }

    private static IrFunction function(IrUnit unit, String name) {
        return unit.functions().stream()
                .filter(f -> name.equals(f.name()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing function " + name));
    }

    private static Map<String, MethodModel> methods(byte[] bytes) {
        ClassModel model = ClassFile.of().parse(bytes);
        Map<String, MethodModel> out = new TreeMap<>();
        for (MethodModel m : model.methods()) out.put(m.methodName().stringValue(), m);
        return out;
    }

    private static List<String> invoked(MethodModel m) {
        List<String> calls = new ArrayList<>();
        m.findAttribute(Attributes.code()).ifPresent(code -> {
            for (CodeElement e : code) {
                if (e instanceof InvokeInstruction inv) {
                    calls.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                }
            }
        });
        return calls;
    }

    private static boolean hasInstanceOf(MethodModel m) {
        var codeOpt = m.findAttribute(Attributes.code());
        if (codeOpt.isEmpty()) return false;
        for (CodeElement e : codeOpt.get()) {
            if (e instanceof TypeCheckInstruction tc && tc.opcode() == java.lang.classfile.Opcode.INSTANCEOF) return true;
        }
        return false;
    }

    private static String runPhp(String php, int budget, boolean slow) throws Exception {
        Path file = Files.createTempFile("exp002_", ".php");
        try {
            Files.writeString(file, php, StandardCharsets.UTF_8);
            if (slow) System.setProperty("b1.slow", "true");
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                B1RequestContext ctx = new B1RequestContext(out);
                B1Object.release(ctx, B1Compiler.runScript(ctx, file, budget));
                ctx.shutdown();
                assertEquals(0, ctx.liveDestructibleCount(), "live destructibles at budget=" + budget + " slow=" + slow);
                assertEquals(0, ctx.gcRootCount(), "gc roots at budget=" + budget + " slow=" + slow);
                return out.toString(StandardCharsets.UTF_8);
            } finally {
                if (slow) System.clearProperty("b1.slow");
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test void chunkedAndFrameMethodsUseRun3Step3AndFacts() {
        StringBuilder big = new StringBuilder("""
                <?php
                function chunked_scalar(string $a, int $b, ?string $c = null): string {
                    $acc = $a;
                    $n = $b;
                    $frozen = ['x', 'y', 'z'];
                """);
        for (int i = 0; i < 18; i++) {
            big.append("    if ($n === ").append(i).append(") { $acc .= '").append(i)
                    .append("' . strlen($a) . count($frozen); }\n");
        }
        big.append("""
                    return $c === null ? $acc : $acc . ':' . $c;
                }
                function varargs_frame(int $x, int $y, int $z = 10): int {
                    $diff = $x - $y;
                    $sum = $diff + $z + func_num_args();
                    if (func_num_args() > 3) { $sum += func_get_arg(3); }
                    return $sum;
                }
                function eval_frame($x) {
                    $y = 1;
                    eval('$y = $x + 2;');
                    return $y;
                }
                function gen_frame($a, $b, $c) {
                    yield $a;
                    yield $b + $c;
                }
                """);

        IrUnit unit = lower(big.toString());

        // 1. Chunked non-generator Mode.FRAME method (forced into chunks at budget 600 B).
        B1Cfg chunkCfg = B1CfgLowerer.lower(function(unit, "chunked_scalar"));
        assertTrue(B1Analysis.factsEligible(chunkCfg));
        B1ClassFileEmitter.Emission chunked = B1ClassFileEmitter.measured(chunkCfg, 600);
        assertFalse(chunked.fast(), "chunked Mode.FRAME emission must report fast() == false");
        assertTrue(B1Lint.inspect(chunked.bytes(), B1Lint.Kind.EMITTED).isEmpty(), "B1Lint must report 0 violations");

        Map<String, MethodModel> chunkMethods = methods(chunked.bytes());
        assertEquals(B1ClassFileEmitter.RUN3, chunkMethods.get("run").methodTypeSymbol(), "chunked run must use RUN3");
        assertTrue(chunkMethods.containsKey("invoke3"), "chunked Mode.FRAME must emit invoke3");
        long chunkCount = chunkMethods.keySet().stream().filter(k -> k.startsWith("fragmentBlock")).count();
        assertTrue(chunkCount >= 2, "chunked method must emit fragmentBlock* helpers, found " + chunkMethods.keySet());

        List<String> allChunkCalls = new ArrayList<>();
        boolean anyInstanceOf = false;
        for (Map.Entry<String, MethodModel> e : chunkMethods.entrySet()) {
            if (e.getKey().startsWith("fragmentBlock") || e.getKey().startsWith("dispatchRegion")) {
                assertEquals(B1ClassFileEmitter.STEP3, e.getValue().methodTypeSymbol(),
                        e.getKey() + " must use STEP3");
                if (e.getKey().startsWith("fragmentBlock")) {
                    allChunkCalls.addAll(invoked(e.getValue()));
                    if (hasInstanceOf(e.getValue())) anyInstanceOf = true;
                }
            }
        }
        assertTrue(allChunkCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.readDefined"),
                "chunked fragmentBlock* should use B1Frame.readDefined for definitely-assigned plain CVs");
        assertTrue(allChunkCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.writeScalar"),
                "chunked fragmentBlock* should use B1Frame.writeScalar for scalar/frozen CVs");
        assertFalse(allChunkCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.releaseTemp"),
                "chunked scalar/frozen-only method must elide B1Frame.releaseTemp");
        assertFalse(allChunkCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.unwindTemp"),
                "chunked scalar/frozen-only method must elide B1Frame.unwindTemp");
        assertTrue(anyInstanceOf, "chunked simple-typed params/returns should use inline instanceof fast path");

        // 2. func_num_args/func_get_arg method: not fastEligible, but factsEligible -> Mode.FRAME + RUN3 + Facts.
        B1Cfg varargsCfg = B1CfgLowerer.lower(function(unit, "varargs_frame"));
        assertFalse(B1Analysis.fastEligible(varargsCfg));
        assertTrue(B1Analysis.factsEligible(varargsCfg));
        B1ClassFileEmitter.Emission varargs = B1ClassFileEmitter.measured(varargsCfg, 7500);
        assertFalse(varargs.fast());
        assertTrue(B1Lint.inspect(varargs.bytes(), B1Lint.Kind.EMITTED).isEmpty());
        Map<String, MethodModel> varargsMethods = methods(varargs.bytes());
        assertEquals(B1ClassFileEmitter.RUN3, varargsMethods.get("run").methodTypeSymbol());
        assertTrue(varargsMethods.containsKey("invoke3"));
        List<String> varargsCalls = invoked(varargsMethods.get("run"));
        assertTrue(varargsCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.readDefined"));
        assertTrue(varargsCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.writeScalar"));

        // 3. eval method: factsEligible == false -> Facts.NONE (must NOT use readDefined/writeScalar).
        B1Cfg evalCfg = B1CfgLowerer.lower(function(unit, "eval_frame"));
        assertFalse(B1Analysis.factsEligible(evalCfg));
        B1ClassFileEmitter.Emission evalEm = B1ClassFileEmitter.measured(evalCfg, 7500);
        assertFalse(evalEm.fast());
        List<String> evalCalls = invoked(methods(evalEm.bytes()).get("run"));
        assertFalse(evalCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.readDefined"));
        assertFalse(evalCalls.contains("pl/codeloom/php/b1/runtime/B1Frame.writeScalar"));

        // 4. Generator stays on RUN / STEP (no invoke3); fiberBody stays on RUN (runAs compatible).
        B1Cfg genCfg = B1CfgLowerer.lower(function(unit, "gen_frame"));
        assertFalse(B1Analysis.factsEligible(genCfg));
        Map<String, MethodModel> genMethods = methods(B1ClassFileEmitter.measured(genCfg, 7500).bytes());
        assertEquals(B1ClassFileEmitter.RUN, genMethods.get("run").methodTypeSymbol());
        assertFalse(genMethods.containsKey("invoke3"));
        assertEquals(B1ClassFileEmitter.STEP, genMethods.get("resumeBody").methodTypeSymbol());

        Map<String, MethodModel> fiberMethods = methods(
                B1ClassFileEmitter.fiberBody(chunkCfg, 7500, new B1Symbols(), false).bytes());
        assertEquals(B1ClassFileEmitter.RUN, fiberMethods.get("run").methodTypeSymbol());
        assertTrue(fiberMethods.containsKey("runAs"));
    }

    @Test void threeArgInvoke3BindingAndVarargsMatchAcrossModes() throws Exception {
        StringBuilder php = new StringBuilder("""
                <?php
                function three_typed(int $a, ?string $b = null, array $c = [1, 2]): string {
                    $out = $a . '|' . ($b ?? 'NULL') . '|' . count($c);
                """);
        for (int i = 0; i < 14; i++) {
            php.append("    if ($a === ").append(100 + i).append(") { $out .= ':").append(i).append("'; }\n");
        }
        php.append("""
                    return $out;
                }
                function three_varargs($a, $b, $c = 30, ...$rest): string {
                    return func_num_args() . ':' . $a . ',' . $b . ',' . $c . ',' . implode('-', $rest);
                }
                function three_byref(int $a, &$b, ?int $c = 5): int {
                    $b = $b * 2 + $a;
                    return ($c ?? 0) + $b;
                }
                echo three_typed(1), "\\n";
                echo three_typed(2, null), "\\n";
                echo three_typed(3, 'ok'), "\\n";
                echo three_typed(4, 'hi', [10, 20, 30]), "\\n";
                echo three_typed(105, 'five', [], 'ignored_extra'), "\\n";
                echo three_typed(c: [9], a: 7), "\\n";
                try { three_typed(); } catch (ArgumentCountError $e) { echo "arg_err\\n"; }
                try { three_typed(1, new stdClass); } catch (TypeError $e) { echo "type_err\\n"; }
                echo three_varargs(1, 2), "\\n";
                echo three_varargs(1, 2, 3), "\\n";
                echo three_varargs(1, 2, 3, 4, 5), "\\n";
                $x = 10;
                echo three_byref(3, $x, 7), ':', $x, "\\n";
                echo three_byref(1, $x, null), ':', $x, "\\n";
                """);

        String baseline = runPhp(php.toString(), 7500, false);
        String expected = """
                1|NULL|2
                2|NULL|2
                3|ok|2
                4|hi|3
                105|five|0:5
                7|NULL|1
                arg_err
                type_err
                2:1,2,30,
                3:1,2,3,
                5:1,2,3,4-5
                30:23
                47:47
                """;
        assertEquals(expected, baseline);
        assertEquals(expected, runPhp(php.toString(), 600, false), "chunked Mode.FRAME (600 B)");
        assertEquals(expected, runPhp(php.toString(), 220, false), "fragmented Mode.FRAME (220 B)");
        assertEquals(expected, runPhp(php.toString(), 7500, true), "b1.slow Mode.FRAME");
    }

    @Test void uncountedOwnedTempsExceptionUnwindAndDestructors() throws Exception {
        StringBuilder php = new StringBuilder("""
                <?php
                class Tracked {
                    public string $name;
                    public bool $throwOnDestruct;
                    public function __construct(string $name, bool $throwOnDestruct = false) {
                        $this->name = $name;
                        $this->throwOnDestruct = $throwOnDestruct;
                    }
                    public function __destruct() {
                        echo "dtor:{$this->name}\\n";
                        if ($this->throwOnDestruct) { throw new RuntimeException("boom:{$this->name}"); }
                    }
                }
                function fail_on_call($a, $b) {
                    throw new RuntimeException("call_fail:" . $a->name);
                }
                function take_scalars(string $s, array $frozen): string {
                    return $s . ':' . count($frozen);
                }
                function make_tracked(string $name): Tracked {
                    $dummy = 0;
                """);
        for (int i = 0; i < 12; i++) {
            php.append("    if ($dummy === ").append(i + 1).append(") { echo 'never").append(i).append("'; }\n");
        }
        php.append("""
                    return new Tracked($name);
                }
                function exercise_unwind(int $mode): ?Tracked {
                    $frozen = ['a', 'b', 'c'];
                    $a = new Tracked('first');
                """);
        for (int i = 0; i < 12; i++) {
            php.append("    if ($mode === ").append(100 + i).append(") { echo 'pad").append(i).append("'; }\n");
        }
        php.append("""
                    // Overwrite non-boxable CV via owned temp transfer (destroys 'first').
                    $a = new Tracked('second');
                    // Aborted call followed by scalar+frozen call to verify outgoing slots stay clean.
                    try {
                        fail_on_call(new Tracked('arg1'), new Tracked('arg2'));
                    } catch (RuntimeException $e) {
                        echo $e->getMessage(), "\\n";
                    }
                    echo take_scalars('ok', $frozen), "\\n";
                    if ($mode === 1) {
                        try {
                            $b = new Tracked('throws', true);
                            $b = 'scalar_replace';
                        } catch (RuntimeException $e) {
                            echo "caught:", $e->getMessage(), "\\n";
                        }
                        return make_tracked('returned');
                    }
                    try {
                        return make_tracked('via_finally');
                    } finally {
                        echo "finally_ran\\n";
                    }
                }
                $r1 = exercise_unwind(1);
                echo "got1:", $r1->name, "\\n";
                unset($r1);
                // Discarded return value must destroy immediately.
                exercise_unwind(2);
                echo "after_discard\\n";
                """);

        String baseline = runPhp(php.toString(), 7500, false);
        assertEquals(baseline, runPhp(php.toString(), 500, false), "chunked Mode.FRAME (500 B)");
        assertEquals(baseline, runPhp(php.toString(), 7500, true), "b1.slow Mode.FRAME");
        assertTrue(baseline.contains("dtor:first\n"));
        assertTrue(baseline.contains("call_fail:arg1\n"));
        assertTrue(baseline.contains("ok:3\n"));
        assertTrue(baseline.contains("caught:boom:throws\n"));
        assertTrue(baseline.contains("finally_ran\n"));
        assertTrue(baseline.contains("dtor:via_finally\n"));
    }

    @Test void boxableDimWrittenAndArrayAccessThisRefcounting() throws Exception {
        StringBuilder php = new StringBuilder("""
                <?php
                class Bag implements ArrayAccess {
                    public array $items = [];
                    public function put($key, $val): void {
                        $x = 0;
                """);
        for (int i = 0; i < 12; i++) {
            php.append("        if ($x === ").append(i + 1).append(") { echo 'p").append(i).append("'; }\n");
        }
        php.append("""
                        $this[$key] = $val;
                    }
                    public function putNested($k1, $k2, $val): void {
                        $this[$k1][$k2] = $val;
                    }
                    public function offsetExists(mixed $offset): bool { return array_key_exists($offset, $this->items); }
                    public function offsetGet(mixed $offset): mixed { return $this->items[$offset] ?? null; }
                    public function offsetSet(mixed $offset, mixed $value): void {
                        if ($offset === null) { $this->items[] = $value; }
                        else { $this->items[$offset] = $value; }
                    }
                    public function offsetUnset(mixed $offset): void { unset($this->items[$offset]); }
                }
                function dim_and_refs(array $seed, &$out): array {
                    $arr = $seed;
                """);
        for (int i = 0; i < 12; i++) {
            php.append("    if (count($arr) === ").append(90 + i).append(") { $arr[] = ").append(i).append("; }\n");
        }
        php.append("""
                    $arr['k'] = new stdClass;
                    $arr['k']->v = 42;
                    array_unshift($arr, 'head');
                    $popped = array_pop($arr);
                    $out = $popped->v;
                    foreach ($arr as &$elem) {
                        if (is_int($elem)) { $elem += 10; }
                    }
                    unset($elem);
                    return $arr;
                }
                $job = new stdClass;
                $job->tag = 'svc';
                $bag = new Bag;
                $bag->put('service', $job);
                $bag->put('nested', ['a' => 1]);
                echo ($bag['service'] === $job ? 'same' : 'diff'), ':', $bag['service']->tag, "\\n";
                $captured = 0;
                $res = dim_and_refs([1, 2], $captured);
                echo $captured, ':', implode(',', $res), "\\n";
                """);

        String expected = "same:svc\n42:head,11,12\n";
        assertEquals(expected, runPhp(php.toString(), 7500, false));
        assertEquals(expected, runPhp(php.toString(), 500, false), "chunked Mode.FRAME (500 B)");
        assertEquals(expected, runPhp(php.toString(), 220, false), "fragmented Mode.FRAME (220 B)");
        assertEquals(expected, runPhp(php.toString(), 7500, true), "b1.slow Mode.FRAME");
    }

    @Test void scalarMethodsAndFibersInFrameMode() throws Exception {
        StringBuilder php = new StringBuilder("""
                <?php
                final class Formatter {
                    private function tag(string $s): string { return '[' . $s . ']'; }
                    public function format(string $a, string $b, string $c): string {
                        $res = $this->tag($a);
                """);
        for (int i = 0; i < 14; i++) {
            php.append("        if ($a === 'x").append(i).append("') { $res .= $this->tag('").append(i).append("'); }\n");
        }
        php.append("""
                        return $res . '-' . $this->tag($b) . '-' . $this->tag($c);
                    }
                }
                function fiber_step(string $a, string $b, string $c): string {
                    $acc = $a . ':' . $b;
                """);
        for (int i = 0; i < 14; i++) {
            php.append("    if ($a === 'z").append(i).append("') { $acc .= '").append(i).append("'; }\n");
        }
        php.append("""
                    $mid = Fiber::suspend($acc);
                    return $acc . ':' . $mid . ':' . $c;
                }
                $fmt = new Formatter;
                echo $fmt->format('one', 'two', 'three'), "\\n";
                $fiber = new Fiber(fn() => fiber_step('A', 'B', 'C'));
                $s = $fiber->start();
                echo "susp:", $s, "\\n";
                $fiber->resume('M');
                echo "ret:", $fiber->getReturn(), "\\n";
                """);

        String expected = "[one]-[two]-[three]\nsusp:A:B\nret:A:B:M:C\n";
        assertEquals(expected, runPhp(php.toString(), 7500, false));
        assertEquals(expected, runPhp(php.toString(), 500, false), "chunked Mode.FRAME (500 B)");
        assertEquals(expected, runPhp(php.toString(), 7500, true), "b1.slow Mode.FRAME");
    }
}
