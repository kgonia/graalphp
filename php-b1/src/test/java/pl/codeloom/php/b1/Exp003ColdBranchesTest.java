package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;
import static pl.codeloom.php.ir.IrUnit.IrFunction;

/** Targeted unit tests for exp003 (M1b): generalized cold-branch outlining keeping large switch/if-heavy
 * methods (Carbon::get / Carbon::isoFormat / CarbonInterval::set patterns) in Mode.JVM_LOCAL with exact
 * PHP parity for returns, throws, by-ref CVs, unboxed longs/doubles, destructors, loops, and backtraces. */
class Exp003ColdBranchesTest {

    private static IrUnit lower(String php) {
        return PhpIrLowerer.lowerB1File("exp003.php", php.getBytes(StandardCharsets.UTF_8), name -> false, name -> false);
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

    private static String runPhp(String php, int budget, String propName) throws Exception {
        Path file = Files.createTempFile("exp003_", ".php");
        try {
            Files.writeString(file, php, StandardCharsets.UTF_8);
            if (propName != null) System.setProperty(propName, "true");
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                B1RequestContext ctx = new B1RequestContext(out);
                B1Object.release(ctx, B1Compiler.runScript(ctx, file, budget));
                ctx.shutdown();
                assertEquals(0, ctx.liveDestructibleCount(), "live destructibles at budget=" + budget + " prop=" + propName);
                assertEquals(0, ctx.gcRootCount(), "gc roots at budget=" + budget + " prop=" + propName);
                return out.toString(StandardCharsets.UTF_8);
            } finally {
                if (propName != null) System.clearProperty(propName);
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void assertAllModesMatch(String php, String expected, int budget) throws Exception {
        assertEquals(expected, runPhp(php, budget, null), "JVM_LOCAL + generalized coldBranch at budget=" + budget);
        assertEquals(expected, runPhp(php, budget, "b1.noColdOutline"), "noColdOutline fallback at budget=" + budget);
        assertEquals(expected, runPhp(php, 7500, "b1.slow"), "b1.slow Mode.FRAME");
        assertEquals(expected, runPhp(php, 220, null), "fragmented Mode.FRAME (220 B)");
    }

    @Test void largeSwitchCarbonGetPatternCompilesInJvmLocalWithColdHelpers() throws Exception {
        StringBuilder php = new StringBuilder("""
                <?php
                class UnitErr extends RuntimeException {}
                class UnknownProp extends RuntimeException {}
                class MiniCarbon {
                    public int $year;
                    public int $month;
                    public int $day;
                    public function __construct(int $y, int $m, int $d) {
                        $this->year = $y;
                        $this->month = $m;
                        $this->day = $d;
                    }
                    public function fmt(string $spec): string {
                        return match ($spec) {
                            'Y' => (string) $this->year,
                            'n' => (string) $this->month,
                            'j' => (string) $this->day,
                            default => $spec,
                        };
                    }
                    public function computeUnit(string $k, int $mul): int {
                        return ($this->year + $this->month + $this->day) * $mul + strlen($k);
                    }
                    public function getProp(string $name): mixed {
                        static $formats = ['year' => 'Y', 'month' => 'n', 'day' => 'j'];
                        switch (true) {
                            case isset($formats[$name]):
                                $val = $this->fmt($formats[$name]);
                                return is_numeric($val) ? (int) $val : $val;
                """);
        for (int i = 0; i < 36; i++) {
            php.append("            case $name === 'prop").append(i).append("':\n");
            php.append("                return $this->computeUnit('prop").append(i).append("', ").append(i + 1)
                    .append(") + strlen($name);\n");
        }
        php.append("""
                            case $name === 'century':
                                $factor = 1;
                                $y = $this->year;
                                if ($y < 0) {
                                    $y = -$y;
                                    $factor = -1;
                                }
                                return (int) ($factor * ceil($y / 100));
                            case $name === 'millennium':
                                $factor = 1;
                                $y = $this->year;
                                if ($y < 0) {
                                    $y = -$y;
                                    $factor = -1;
                                }
                                return (int) ($factor * ceil($y / 1000));
                            case preg_match('/^([a-z]+)Of([A-Z][a-z]+)$/', $name, $match):
                                [, $first, $second] = $match;
                                try {
                                    if ($first === 'bad') { throw new UnitErr('bad:' . $second); }
                                    return $first . ':' . $second . ':' . $this->year;
                                } catch (UnitErr) {
                                    // fall through to default
                                }
                            default:
                                if ($name === 'macroFallback') {
                                    return 'macro:' . $this->month;
                                }
                                throw new UnknownProp('unknown:' . $name);
                        }
                    }
                }
                $c = new MiniCarbon(2026, 12, 8);
                $neg = new MiniCarbon(-450, 3, 1);
                echo $c->getProp('year'), '|', $c->getProp('month'), '|', $c->getProp('day'), '|';
                echo $c->getProp('prop0'), '|', $c->getProp('prop18'), '|', $c->getProp('prop35'), '|';
                echo $c->getProp('century'), '|', $neg->getProp('century'), '|', $c->getProp('millennium'), '|';
                echo $c->getProp('dayOfYear'), '|';
                try { echo $c->getProp('badOfYear'); } catch (UnknownProp $e) { echo $e->getMessage(), '|'; }
                echo $c->getProp('macroFallback'), '|';
                try { echo $c->getProp('nope'); } catch (UnknownProp $e) { echo $e->getMessage(); }
                echo "\\n";
                """);

        String src = php.toString();
        IrUnit unit = lower(src);
        B1Cfg cfg = B1CfgLowerer.lower(function(unit, "getProp"));
        assertTrue(B1Analysis.fastEligible(cfg));

        // Without cold outlining, this switch exceeds 7500 B and falls back to chunked Mode.FRAME.
        System.setProperty("b1.noColdOutline", "true");
        B1ClassFileEmitter.Emission withoutCold;
        try {
            withoutCold = B1ClassFileEmitter.measured(cfg, 7500);
        } finally {
            System.clearProperty("b1.noColdOutline");
        }
        assertFalse(withoutCold.fast(), "without cold outlining, large switch must fall back to Mode.FRAME");

        // With generalized cold outlining, it compiles in Mode.JVM_LOCAL with coldBranch helpers and 0 B1Lint violations.
        B1ClassFileEmitter.Emission withCold = B1ClassFileEmitter.measured(cfg, 7500);
        assertTrue(withCold.fast(), "large Carbon::get-style switch must compile in Mode.JVM_LOCAL");
        assertTrue(withCold.maxCode() <= 7500, "maxCode=" + withCold.maxCode());
        assertTrue(B1Lint.inspect(withCold.bytes(), B1Lint.Kind.EMITTED).isEmpty(), "B1Lint must report 0 violations");
        Map<String, MethodModel> m = methods(withCold.bytes());
        assertEquals(B1ClassFileEmitter.RUN3, m.get("run").methodTypeSymbol());
        long coldCount = m.keySet().stream().filter(k -> k.startsWith("coldBranch")).count();
        long fragCount = m.keySet().stream().filter(k -> k.startsWith("fragmentBlock")).count();
        assertTrue(coldCount >= 1, "expected coldBranch helpers, found " + m.keySet());
        assertEquals(0, fragCount, "JVM_LOCAL emission must have 0 Mode.FRAME fragmentBlock chunks");

        String expected = "2026|12|8|2056|38886|73668|21|-5|3|day:Year:2026|unknown:badOfYear|macro:12|unknown:nope\n";
        assertAllModesMatch(src, expected, 7500);
    }

    @Test void loopWithSwitchBreakContinueReturnAndThrowCompilesInJvmLocal() throws Exception {
        StringBuilder php = new StringBuilder("""
                <?php
                class IterProbe {
                    public string $label;
                    public function __construct(string $l) { $this->label = $l; }
                    public function __destruct() { echo "dtor:{$this->label};"; }
                }
                function process_tokens(array $items, int $scale, float $bias): string {
                    $out = '';
                    $frames = [];
                    foreach ($items as $k => $v) {
                        $tag = is_string($k) ? $k : (string) $v;
                        switch ($tag) {
                """);
        for (int i = 0; i < 24; i++) {
            php.append("            case 'tok").append(i).append("':\n");
            php.append("                $frames[] = 'T").append(i).append(":' . ($scale + ").append(i)
                    .append(") . ':' . ((int) $bias);\n");
            php.append("                $out .= '[' . count($frames) . ':' . $v . ']';\n");
            php.append("                break;\n");
        }
        php.append("""
                            case 'skip':
                                $out .= '(skip)';
                                continue 2;
                            case 'early':
                                $probe = new IterProbe('early');
                                return $out . 'EARLY:' . $v . ':' . count($frames);
                            case 'pop':
                                $popped = array_pop($frames);
                                $out .= 'POP(' . ($popped ?? 'none') . ')';
                                break;
                            case 'boom':
                                throw new RuntimeException('boom:' . $v . ':' . $scale);
                            default:
                                $out .= 'DEF(' . $tag . '=' . $v . ')';
                        }
                        $out .= ';';
                    }
                    return $out . 'END:' . count($frames);
                }
                echo process_tokens(['tok0' => 'a', 'skip' => 'x', 'tok23' => 'z', 'pop' => 'p', 'other' => 'q'], 10, 3.5), "\\n";
                echo process_tokens(['tok5' => 'm', 'early' => 'stop', 'tok1' => 'never'], 2, 1.0), "\\n";
                try {
                    echo process_tokens(['tok12' => 'w', 'boom' => 'err'], 7, 2.0), "\\n";
                } catch (RuntimeException $e) {
                    echo 'CAUGHT:' . $e->getMessage(), "\\n";
                }
                """);

        String src = php.toString();
        IrUnit unit = lower(src);
        B1Cfg cfg = B1CfgLowerer.lower(function(unit, "process_tokens"));
        assertTrue(B1Analysis.fastEligible(cfg));

        // Verify at budget 2400 (smaller than full run) that it outlines coldBranch helpers and stays in Mode.JVM_LOCAL.
        System.setProperty("b1.noColdOutline", "true");
        B1ClassFileEmitter.Emission withoutCold;
        try {
            withoutCold = B1ClassFileEmitter.measured(cfg, 2400);
        } finally {
            System.clearProperty("b1.noColdOutline");
        }
        assertFalse(withoutCold.fast(), "without cold outlining at budget=2400, process_tokens must chunk");

        B1ClassFileEmitter.Emission withCold = B1ClassFileEmitter.measured(cfg, 2400);
        assertTrue(withCold.fast(), "switch-in-foreach with break/continue/return/throw must stay Mode.JVM_LOCAL");
        assertTrue(withCold.maxCode() <= 2400);
        assertTrue(B1Lint.inspect(withCold.bytes(), B1Lint.Kind.EMITTED).isEmpty());
        assertTrue(methods(withCold.bytes()).keySet().stream().anyMatch(k -> k.startsWith("coldBranch")));

        String expected = """
                [1:a];(skip)[2:z];POP(T23:33:3);DEF(other=q);END:1
                dtor:early;[1:m];EARLY:stop:1
                CAUGHT:boom:err:7
                """;
        assertAllModesMatch(src, expected, 2400);
        assertAllModesMatch(src, expected, 7500);
    }

    @Test void coldBranchParityForDestructorsByRefEnclosingCatchSiblingBoxAndBacktrace() throws Exception {
        StringBuilder php = new StringBuilder("""
                <?php
                class Loud {
                    public string $name;
                    public function __construct(string $name) { $this->name = $name; }
                    public function __destruct() { echo "D({$this->name});"; }
                }
                function capture_trace_arg0(): mixed {
                    $bt = debug_backtrace(DEBUG_BACKTRACE_PROVIDE_OBJECT, 2);
                    return $bt[1]['args'][0] ?? 'missing';
                }
                function mutate_ref(mixed &$target, string $suffix): void {
                    $target = $target . $suffix;
                }
                function complex_cold(string $mode, int $n, mixed &$refOut): string {
                    $a = new Loud('a:' . $mode);
                    $acc = 'init';
                    $flt = 1.5 + $n;
                    for ($step = 0; $step < 2; $step++) {
                        $tag = $step === 0 ? $mode : ($mode . '_2');
                        if ($tag === 'merge_dtor') {
                            $localObj = new Loud('cold_local');
                            $acc .= ':m1';
                            mutate_ref($refOut, '+m1');
                        } elseif ($tag === 'merge_dtor_2') {
                            // Sibling cold branch reading $acc after first cold branch boxed it.
                            $acc .= ':m2:' . ((int) $flt);
                        } elseif ($tag === 'catch_throw') {
                            try {
                                if ($n > 0) {
                                    $acc .= ':before_throw';
                                    mutate_ref($refOut, '+pre');
                                    throw new RuntimeException('inner:' . $n);
                                }
                            } catch (RuntimeException $e) {
                                $acc .= ':caught(' . $e->getMessage() . ')';
                            }
                        } elseif ($tag === 'trace_param') {
                            $mode = 'mutated_mode';
                            $seen = capture_trace_arg0();
                            return 'BT:' . $seen . ':' . $acc . ':' . $n;
                        } elseif ($tag === 'ret_obj') {
                            $b = new Loud('b_ret');
                            $acc .= ':ret';
                            return $acc . ':' . $b->name;
                """);
        for (int i = 0; i < 36; i++) {
            php.append("        } elseif ($tag === 'pad").append(i).append("') {\n");
            php.append("            $acc .= ':P").append(i).append(":' . strlen($mode) . ':' . ($n + ").append(i).append(");\n");
            php.append("            mutate_ref($refOut, '+p").append(i).append("');\n");
        }
        php.append("""
                        } else {
                            $acc .= ':else(' . $tag . ')';
                        }
                        echo "after_step{$step};";
                    }
                    return $acc . ':done:' . ((int) $flt);
                }

                $r1 = 'R1';
                echo 'RES1=' . complex_cold('merge_dtor', 4, $r1) . '|REF=' . $r1 . "\\n";
                $r2 = 'R2';
                echo 'RES2=' . complex_cold('catch_throw', 5, $r2) . '|REF=' . $r2 . "\\n";
                $r3 = 'R3';
                echo 'RES3=' . complex_cold('trace_param', 9, $r3) . '|REF=' . $r3 . "\\n";
                $r4 = 'R4';
                echo 'RES4=' . complex_cold('ret_obj', 2, $r4) . '|REF=' . $r4 . "\\n";
                $r5 = 'R5';
                echo 'RES5=' . complex_cold('pad30', 3, $r5) . '|REF=' . $r5 . "\\n";
                """);

        String src = php.toString();
        IrUnit unit = lower(src);
        B1Cfg cfg = B1CfgLowerer.lower(function(unit, "complex_cold"));
        assertTrue(B1Analysis.fastEligible(cfg));

        System.setProperty("b1.noColdOutline", "true");
        B1ClassFileEmitter.Emission withoutCold;
        try {
            withoutCold = B1ClassFileEmitter.measured(cfg, 7500);
        } finally {
            System.clearProperty("b1.noColdOutline");
        }
        assertFalse(withoutCold.fast(), "without cold outlining, complex_cold must exceed 7500 B and fall back to Mode.FRAME");

        B1ClassFileEmitter.Emission em = B1ClassFileEmitter.measured(cfg, 7500);
        assertTrue(em.fast(), "complex_cold must stay in Mode.JVM_LOCAL via coldBranch outlining at budget=7500");
        assertTrue(em.maxCode() <= 7500);
        assertTrue(B1Lint.inspect(em.bytes(), B1Lint.Kind.EMITTED).isEmpty());
        assertTrue(methods(em.bytes()).keySet().stream().anyMatch(k -> k.startsWith("coldBranch")));

        String baseline = runPhp(src, 7500, "b1.slow");
        assertEquals(baseline, runPhp(src, 7500, null), "budget=7500 JVM_LOCAL + coldBranch must match slow Mode.FRAME");
        assertEquals(baseline, runPhp(src, 7500, "b1.noColdOutline"), "budget=7500 noColdOutline must match slow Mode.FRAME");
        assertEquals(baseline, runPhp(src, 220, null), "budget=220 fragmented must match slow Mode.FRAME");
        // Verify counted local in merging cold branch lives past after_step0 and destroys after $a in CV order.
        assertTrue(baseline.contains("after_step0;after_step1;D(a:merge_dtor);D(cold_local);"),
                "counted local in merging cold branch must live until caller exit in CV order: " + baseline);
        assertTrue(baseline.contains("RES3=BT:mutated_mode:init:9|REF=R3"),
                "backtrace must observe mutated parameter mirror from cold branch: " + baseline);
        assertTrue(baseline.contains("D(a:ret_obj);D(b_ret);RES4=init:ret:b_ret|REF=R4"),
                "returning cold branch must destroy $a then $b in CV declaration order: " + baseline);
    }

    @Test void smallHotMethodsAreNotOutlinedByGeneralizedPass() {
        String php = """
                <?php
                function small_hot(int $x, string $s): int {
                    if ($x < 0) {
                        throw new InvalidArgumentException('neg:' . $s);
                    }
                    switch ($s) {
                        case 'a': return $x + 1;
                        case 'b': return $x + 2;
                        default: return $x;
                    }
                }
                """;
        B1Cfg cfg = B1CfgLowerer.lower(function(lower(php), "small_hot"));
        assertTrue(B1Analysis.fastEligible(cfg));
        B1ClassFileEmitter.Emission em = B1ClassFileEmitter.measured(cfg, 7500);
        assertTrue(em.fast());
        assertTrue(B1Lint.inspect(em.bytes(), B1Lint.Kind.EMITTED).isEmpty());
        long coldCount = methods(em.bytes()).keySet().stream().filter(k -> k.startsWith("coldBranch")).count();
        assertEquals(0, coldCount, "small hot method fitting within budget must not emit coldBranch helpers");
    }
}
