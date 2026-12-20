package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verification and mutation tests for exp021: static by-value resolution of global builtins
 * via B1BuiltinRegistry in B1Analysis.Uses and B1BytecodeEmit.
 */
class Exp021BuiltinByValTest {

    private static String runPhp(Path file, boolean slow) {
        if (slow) System.setProperty("b1.slow", "true");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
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

    private static B1Analysis.Facts factsFor(String php, String fnName) {
        IrUnit u = PhpIrLowerer.lowerB1File("test.php", php.getBytes(StandardCharsets.UTF_8), k -> false, k -> false);
        var inlined = B1IrInliner.inline(u);
        for (var f : inlined.functions()) {
            if (fnName.equals(f.name())) {
                B1Cfg cfg = B1CfgLowerer.lower(f);
                return B1Analysis.facts(cfg, inlined.scalarMethodsByFunc().getOrDefault(f.id(), Set.of()));
            }
        }
        throw new AssertionError("Function not found: " + fnName);
    }

    @Test void staticFactsExcludeGlobalByValBuiltinsButKeepByRefAndNamespaced() {
        String php = """
                <?php
                function globalByVal(string $s, int $n): string {
                    $i = $n + 1;
                    $arr = ['a', 'b'];
                    $ok = in_array($s, $arr, true);
                    return sprintf('%s:%d:%s', $s, $i, substr($s, $i));
                }
                function mixedByRef(string $s): array {
                    $m = [];
                    preg_match('/(a+)/', $s, $m);
                    return $m;
                }
                function cufLocal(array $a, callable $fn): mixed {
                    return call_user_func($fn, $a['k']);
                }
                """;
        var f1 = factsFor(php, "globalByVal");
        // $s(0), $n(1), $i(2), $arr(3), $ok(4) — none should be boxable
        assertTrue(f1.boxable().isEmpty(), "globalByVal should have no boxable CVs: " + f1.boxable());

        var f2 = factsFor(php, "mixedByRef");
        // $s(0) is by-val -> not boxable; $m(1) is preg_match arg 2 (by-ref) -> MUST be boxable
        assertFalse(f2.boxable().contains(0), "$s should not be boxable");
        assertTrue(f2.boxable().contains(1), "$m MUST stay boxable for preg_match");

        var f3 = factsFor(php, "cufLocal");
        assertTrue(f3.boxable().isEmpty(), "call_user_func args are by-value; none should be boxable: " + f3.boxable());

        String nsPhp = """
                <?php
                namespace Demo;
                function nsCall($x, $arr) {
                    return in_array($x, $arr);
                }
                """;
        var fNs = factsFor(nsPhp, "Demo\\nsCall");
        assertTrue(fNs.boxable().contains(0), "namespaced in_array MUST keep $x boxable");
    }

    @Test void namespacedBuiltinShadowingByRefPreserved(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("ns_shadow.php");
        Files.writeString(script, """
                <?php
                namespace ShadowTest;
                function in_array(&$needle, $haystack): bool {
                    $needle = 'mutated';
                    return true;
                }
                function run(): string {
                    $x = 'orig';
                    $arr = ['a'];
                    in_array($x, $arr);
                    return $x;
                }
                echo run();
                """);
        assertEquals("mutated", runPhp(script, false));
        assertEquals("mutated", runPhp(script, true));
    }

    @Test void mixedByRefBuiltinsLongsAndDeadMove(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("mixed_builtins.php");
        Files.writeString(script, """
                <?php
                function work(string $s, int $start): string {
                    $i = $start + 1;
                    $sub = substr($s, $i, 3);
                    $m = [];
                    preg_match('/([a-z]+)/', $sub, $m);
                    $arr = ['c', 'a', 'b'];
                    sort($arr);
                    $joined = implode('-', $arr);
                    $parts = [$sub, $m[1] ?? '', $joined, sprintf('%d', $i)];
                    return implode('|', $parts);
                }
                echo work('0abcdef', 1);
                """);
        assertEquals("bcd|bcd|a-b-c|2", runPhp(script, false));
        assertEquals("bcd|bcd|a-b-c|2", runPhp(script, true));
    }

    @Test void callUserFuncByRefCallbackAndDestructors(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cuf_dtor.php");
        Files.writeString(script, """
                <?php
                class D {
                    public function __construct(public string $tag) {}
                    public function __destruct() { echo "D:{$this->tag};"; }
                }
                function tryMutate(&$x): string {
                    $x = 'changed';
                    return $x;
                }
                function testCuf(): void {
                    $a = ['k' => 'orig'];
                    $r = @call_user_func('tryMutate', $a['k']);
                    echo "r=$r,a={$a['k']};";
                }
                function testDtor(): void {
                    $d = new D('one');
                    $list = [$d];
                    $found = in_array($d, $list, true) ? 'yes' : 'no';
                    $d = new D('two');
                    echo "found=$found;";
                }
                testCuf();
                testDtor();
                echo "end";
                """);
        String fast = runPhp(script, false);
        String slow = runPhp(script, true);
        assertEquals(slow, fast, "JVM_LOCAL and Mode.FRAME must match");
        assertEquals("r=changed,a=orig;found=yes;D:two;D:one;end", fast);
    }

    @Test void problematicPhpSemanticsCasesAF(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cases_af.php");
        Files.writeString(script, """
                <?php
                // A: mutation inside index expression
                function mutA(&$x) { $x = 'xyz'; return 1; }
                function caseA() { $a = [10, 20, 30]; return $a[mutA($a)]; }

                // B: exception during argument preparation
                function byB(&$x) {}
                function caseB($f) {
                    $a = ['k' => 1];
                    try { $f($a['k']['x']); } catch (Error $e) { return $a['k']; }
                    return -1;
                }

                // D: destructor mutates aliased variable on replace
                class HD { public static $r; }
                class DD { function __destruct() { HD::$r = 'xyz'; } }
                function keepD(&$x) { HD::$r = &$x; }
                function caseD() { $a = new DD; keepD($a); $a = ['k' => 1]; return $a; }

                // E: borrowed element lifetime across mutating sibling arg
                class DE { function __destruct() { echo 'D'; } }
                function wipeE(&$x) { $x = null; echo 'w'; return 1; }
                function showE($d, $i) { echo 's'; }
                function caseE() { $a = [new DE]; showE($a[0], wipeE($a)); echo 'e'; }

                // F: loop with by-ref call after read
                function sF(&$x) { $x = 'abc'; }
                function caseF($f) {
                    $a = [1, 2];
                    $out = '';
                    for ($i = 0; $i < 2; $i++) { $out .= $a[0]; $f($a); }
                    return $out;
                }

                echo caseA(), '|', caseB('byB'), '|', caseD(), '|';
                caseE();
                echo '|', caseF('sF');
                """);
        String fast = runPhp(script, false);
        String slow = runPhp(script, true);
        assertEquals(slow, fast, "JVM_LOCAL and Mode.FRAME must match");
        assertEquals("y|1|xyz|wsDe|1a", fast);
    }

    @Test void p0cColdBranchSharedCvWithGlobalBuiltin(@TempDir Path dir) throws Exception {
        // Large switch/if body forces coldBranch0 outlining under default 7500 B budget,
        // while $shared is mutated inside the cold branch and passed to global builtins (in_array, sprintf, substr).
        StringBuilder cases = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            cases.append("        case ").append(i).append(":\n")
                 .append("            $shared = sprintf('cold-%d-%s', ").append(i).append(", substr($shared, 0, 4));\n")
                 .append("            $ok = in_array($shared, ['cold-7-init', 'cold-12-init'], true);\n")
                 .append("            $shared = $ok ? $shared . ':hit' : $shared . ':miss';\n")
                 .append("            break;\n");
        }
        String php = "<?php\n"
                + "function coldSharedBuiltin(int $k, string $seed): string {\n"
                + "    $shared = $seed;\n"
                + "    switch ($k) {\n"
                + cases
                + "        default:\n"
                + "            $shared = sprintf('def-%s', $shared);\n"
                + "    }\n"
                + "    $finalHit = in_array($shared, ['cold-7-init:hit', 'def-init'], true) ? 'Y' : 'N';\n"
                + "    return sprintf('%s|%s', $shared, $finalHit);\n"
                + "}\n"
                + "echo coldSharedBuiltin(7, 'init'), ';', coldSharedBuiltin(3, 'init'), ';', coldSharedBuiltin(99, 'init');\n";

        // 1. Verify bytecode actually emits coldBranch* in Mode.JVM_LOCAL (proving Cold + sharedCv path)
        //    and passes B1Lint with 0 violations.
        IrUnit u = PhpIrLowerer.lowerB1File("p0c.php", php.getBytes(StandardCharsets.UTF_8), k -> false, k -> false);
        var inlined = B1IrInliner.inline(u);
        var fn = inlined.functions().stream().filter(f -> "coldSharedBuiltin".equals(f.name())).findFirst().orElseThrow();
        var cfg = B1CfgLowerer.lower(fn);
        B1ClassFileEmitter.Emission em = B1ClassFileEmitter.measured(cfg, 2500);
        assertTrue(em.fast(), "coldSharedBuiltin must stay in Mode.JVM_LOCAL with coldBranch*");
        assertTrue(B1Lint.inspect(em.bytes(), B1Lint.Kind.EMITTED).isEmpty(), "B1Lint must report 0 violations");
        var cm = ClassFile.of().parse(em.bytes());
        boolean hasColdBranch = cm.methods().stream().anyMatch(m -> m.methodName().stringValue().startsWith("coldBranch"));
        assertTrue(hasColdBranch, "Expected coldBranch* outlining in coldSharedBuiltin");

        // 2. Verify runtime parity at budget=2500 (JVM_LOCAL with coldBranch*), budget=7500, and Mode.FRAME
        Path script = dir.resolve("p0c_cold.php");
        Files.writeString(script, php);
        ByteArrayOutputStream coldOut = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(coldOut);
        B1Object.release(ctx, B1Compiler.runScript(ctx, script, 2500));
        ctx.shutdown();
        assertEquals(0, ctx.exitStatus(), "exit status");
        assertEquals(0, ctx.liveDestructibleCount(), "live destructibles");
        assertEquals(0, ctx.gcRootCount(), "gc roots");
        String withCold = coldOut.toString(StandardCharsets.UTF_8);
        String fast = runPhp(script, false);
        String slow = runPhp(script, true);
        assertEquals("cold-7-init:hit|Y;cold-3-init:miss|N;def-init|Y", withCold);
        assertEquals(withCold, fast, "JVM_LOCAL (7500) must match coldBranch* (2500)");
        assertEquals(withCold, slow, "Mode.FRAME must match coldBranch* (2500)");
    }
}
