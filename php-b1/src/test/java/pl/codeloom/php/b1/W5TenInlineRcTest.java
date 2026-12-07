package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.IrUnit.Call;
import pl.codeloom.php.ir.IrUnit.Expr;
import pl.codeloom.php.ir.IrUnit.IrFunction;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * W5-10a: IR-level intra-unit method inlining, polymorphic trivial-getter fast path, and deeper RC elimination /
 * non-counted container fast paths.
 */
class W5TenInlineRcTest {

    private static B1RequestContext run(Path script, B1CodeCache cache, ByteArrayOutputStream out) {
        B1RequestContext ctx = new B1RequestContext(out);
        if (cache != null) ctx.shareCode(cache);
        B1Compiler.runScript(ctx, script, 7500);
        return ctx;
    }

    private static String runToEnd(Path script, B1CodeCache cache) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = run(script, cache, out);
        ctx.shutdown();
        assertEquals(0, ctx.exitStatus(), "non-zero exit status; output:\n" + out);
        assertEquals(0, ctx.liveDestructibleCount(), "leaked destructible objects");
        assertEquals(0, ctx.gcRootCount(), "leaked GC roots");
        return out.toString(StandardCharsets.UTF_8);
    }

    private static IrUnit lower(String name, String source) {
        return PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), n -> false, n -> false);
    }

    private static IrFunction findFunction(List<IrFunction> functions, String owner, String name) {
        for (IrFunction f : functions) {
            if (owner.equalsIgnoreCase(f.owner()) && name.equalsIgnoreCase(f.name())) return f;
        }
        throw new AssertionError("Missing method " + owner + "::" + name);
    }

    private static List<String> unconditionalCallNames(IrFunction f) {
        List<String> names = new ArrayList<>();
        collectHotCallsStmts(f.body(), names);
        return names;
    }

    private static void collectHotCallsStmts(List<IrUnit.Statement> stmts, List<String> out) {
        for (IrUnit.Statement s : stmts) {
            switch (s) {
                case IrUnit.Branch b -> {
                    if (isIntNegatedGuard(b.test().value())) {
                        // Cold !is_int(...) overflow fallback branch — only walk the normal else path
                        collectHotCallsStmts(b.no(), out);
                    } else {
                        collectHotCallsExpr(b.test().value(), out);
                        collectHotCallsStmts(b.yes(), out);
                        collectHotCallsStmts(b.no(), out);
                    }
                }
                case IrUnit.Loop l -> {
                    collectHotCallsStmts(l.init(), out);
                    collectHotCallsExpr(l.test().value(), out);
                    collectHotCallsStmts(l.step(), out);
                    collectHotCallsStmts(l.body(), out);
                }
                case IrUnit.Each e -> {
                    collectHotCallsExpr(e.source().value(), out);
                    collectHotCallsStmts(e.body(), out);
                }
                case IrUnit.TryCatch tc -> {
                    collectHotCallsStmts(tc.body(), out);
                    collectHotCallsStmts(tc.handler(), out);
                }
                case IrUnit.Finally fin -> {
                    collectHotCallsStmts(fin.body(), out);
                    collectHotCallsStmts(fin.cleanup(), out);
                }
                case IrUnit.Region r -> B1Analysis.walk(r.action(), new B1Analysis.Visitor() {
                    @Override public boolean expr(Expr e) {
                        collectHotCallsExpr(e, out);
                        return false;
                    }
                });
                default -> {}
            }
        }
    }

    private static void collectHotCallsExpr(Expr e, List<String> out) {
        if (e == null) return;
        switch (e) {
            case IrUnit.Choose ch -> {
                if (isIntGuard(ch.test())) {
                    // Cold is_int(...) overflow fallback — only walk the hot yes branch
                    collectHotCallsExpr(ch.yes(), out);
                } else {
                    collectHotCallsExpr(ch.test(), out);
                    collectHotCallsExpr(ch.yes(), out);
                    collectHotCallsExpr(ch.no(), out);
                }
            }
            case Call call -> {
                if (call.target().name() != null) out.add(call.target().name());
                collectHotCallsExpr(call.target().receiver(), out);
                collectHotCallsExpr(call.target().dynamicName(), out);
                for (IrUnit.Argument a : call.args()) collectHotCallsExpr(a.value(), out);
            }
            case IrUnit.Prepared p -> {
                for (IrUnit.StoreTemp op : p.operands()) collectHotCallsExpr(op, out);
                collectHotCallsExpr(p.result(), out);
            }
            case IrUnit.StoreTemp st -> collectHotCallsExpr(st.value(), out);
            case IrUnit.Binary b -> { collectHotCallsExpr(b.left(), out); collectHotCallsExpr(b.right(), out); }
            case IrUnit.CheckedReturn r -> collectHotCallsExpr(r.value(), out);
            case IrUnit.Not n -> collectHotCallsExpr(n.value(), out);
            case IrUnit.Update u -> collectHotCallsExpr(u.value(), out);
            case IrUnit.Assign a -> collectHotCallsExpr(a.value(), out);
            default -> B1Analysis.walk(e, new B1Analysis.Visitor() {
                @Override public boolean expr(Expr inner) {
                    if (inner != e) { collectHotCallsExpr(inner, out); return false; }
                    return true;
                }
            });
        }
    }

    private static boolean isIntGuard(Expr e) {
        return e instanceof Call c && c.target().kind() == IrUnit.Dispatch.FUNCTION
                && "is_int".equalsIgnoreCase(c.target().name());
    }

    private static boolean isIntNegatedGuard(Expr e) {
        return e instanceof IrUnit.Not(Expr inner) && isIntGuard(inner);
    }

    /** Private, final-method, final-class $this->m(), and self::m() calls are inlined at the IR level,
     * unlocking unboxed primitives and cross-boundary RC elision, while virtual non-final methods stay dispatched. */
    @Test
    void privateFinalAndSelfInliningAndOverrideParity(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                declare(strict_types=1);

                class Base {
                    private int $base = 10;

                    private function addPriv(int $x): int {
                        return $this->base + $x;
                    }

                    final public function twiceFinal(int $x): int {
                        return $x * 2;
                    }

                    public function virtualVal(): int {
                        return 100;
                    }

                    public static function staticAdd(int $a, int $b): int {
                        return $a + $b;
                    }

                    public function nonFinalForSelf(): int {
                        return 7;
                    }

                    public function compute(int $v): int {
                        $a = $this->addPriv($v);
                        $b = $this->twiceFinal($a);
                        $c = self::staticAdd($b, self::nonFinalForSelf());
                        return $c + $this->virtualVal();
                    }
                }

                class Child extends Base {
                    public function virtualVal(): int {
                        return 200;
                    }

                    public function nonFinalForSelf(): int {
                        return 999;
                    }
                }

                final class Counter {
                    private int $step = 3;

                    public function inc(int $x): int {
                        return $x + $this->step;
                    }

                    public function sumLoop(int $n): int {
                        $total = 0;
                        for ($i = 0; $i < $n; $i++) {
                            $total += $this->inc($i);
                        }
                        return $total;
                    }
                }

                $base = new Base();
                $child = new Child();
                $counter = new Counter();
                $ovTrace = "";
                try {
                    $base->compute(PHP_INT_MAX);
                } catch (TypeError $e) {
                    $t = $e->getTrace();
                    $ovTrace = $t[0]['class'] . "::" . $t[0]['function'];
                }
                echo $base->compute(5), "|", $child->compute(5), "|", $counter->sumLoop(10), "|", $ovTrace, "\\n";
                """;

        // Verify IR-level inlining eliminated hot-path calls where sound and stopped at virtualVal()
        IrUnit unit = lower("inline_basic.php", source);
        B1IrInliner.Result inlined = B1IrInliner.inline(unit);
        IrFunction compute = findFunction(inlined.functions(), "Base", "compute");
        List<String> computeHotCalls = unconditionalCallNames(compute);
        assertFalse(computeHotCalls.contains("addPriv"), "private method should inline on hot path: " + computeHotCalls);
        assertFalse(computeHotCalls.contains("twiceFinal"), "final method should inline on hot path: " + computeHotCalls);
        assertFalse(computeHotCalls.contains("staticAdd"), "self:: static method should inline on hot path: " + computeHotCalls);
        assertFalse(computeHotCalls.contains("nonFinalForSelf"), "self:: non-final method should inline: " + computeHotCalls);
        assertTrue(computeHotCalls.contains("virtualVal"), "overridable $this->virtualVal() must NOT be inlined");

        IrFunction sumLoop = findFunction(inlined.functions(), "Counter", "sumLoop");
        assertTrue(unconditionalCallNames(sumLoop).isEmpty(),
                "final class $this->inc() should inline on hot path: " + unconditionalCallNames(sumLoop));
        B1Analysis.Facts sumFacts = B1Analysis.facts(B1CfgLowerer.lower(sumLoop),
                inlined.scalarMethodsByFunc().getOrDefault(sumLoop.id(), Set.of()));
        assertTrue(sumFacts.scalarCvs().contains(sumLoop.locals().indexOf("total")),
                "inlining should preserve scalar/unboxed total CV");

        Path script = dir.resolve("inline_basic.php");
        Files.writeString(script, source);
        // Base: addPriv(5)=15, twiceFinal(15)=30, staticAdd(30,7)=37, +100 = 137
        // Child: self::nonFinalForSelf() MUST stay Base's 7 (not Child's 999), virtualVal() MUST be Child's 200 -> 237
        // Counter: sum_{i=0..9} (i+3) = 45 + 30 = 75
        // Overflow: compute(PHP_INT_MAX) MUST throw TypeError whose top frame is Base::addPriv!
        assertEquals("137|237|75|Base::addPriv\n", runToEnd(script, new B1CodeCache()));
    }

    /** Nested inlining (depth 2) fuses a -> b -> c; direct and mutual recursion are never inlined. */
    @Test
    void nestedInliningAndRecursionGuards(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                declare(strict_types=1);

                final class MathOps {
                    private function leaf(int $x): int {
                        return $x + 1;
                    }

                    private function mid(int $x): int {
                        return $this->leaf($x) * 2;
                    }

                    public function top(int $x): int {
                        return $this->mid($x) + 3;
                    }

                    public function fact(int $n): int {
                        if ($n <= 1) return 1;
                        return $n * $this->fact($n - 1);
                    }

                    public function isEven(int $n): bool {
                        if ($n === 0) return true;
                        return $this->isOdd($n - 1);
                    }

                    public function isOdd(int $n): bool {
                        if ($n === 0) return false;
                        return $this->isEven($n - 1);
                    }
                }

                $m = new MathOps();
                $ov1 = "";
                try { $m->top(PHP_INT_MAX); } catch (TypeError $e) { $ov1 = $e->getTrace()[0]['function']; }
                $ov2 = "";
                try { $m->top(PHP_INT_MAX - 10); } catch (TypeError $e) { $ov2 = $e->getTrace()[0]['function']; }
                echo $m->top(4), "|", $m->fact(6), "|", ($m->isEven(8) ? "T" : "F"), "|", ($m->isOdd(7) ? "T" : "F"),
                     "|", $ov1, "|", $ov2, "\\n";
                """;

        IrUnit unit = lower("nested_rec.php", source);
        B1IrInliner.Result inlined = B1IrInliner.inline(unit);
        IrFunction top = findFunction(inlined.functions(), "MathOps", "top");
        assertTrue(unconditionalCallNames(top).isEmpty(),
                "depth-2 chain top->mid->leaf should inline on hot path: " + unconditionalCallNames(top));
        IrFunction fact = findFunction(inlined.functions(), "MathOps", "fact");
        assertTrue(unconditionalCallNames(fact).contains("fact"), "direct recursion must not be inlined");

        Path script = dir.resolve("nested_rec.php");
        Files.writeString(script, source);
        assertEquals("13|720|T|T|leaf|mid\n", runToEnd(script, new B1CodeCache()));
    }

    /** Alpha-renaming keeps caller and callee CVs/temps isolated even with identical names, param mutations, and
     * side-effecting arguments. */
    @Test
    void alphaRenamingAndArgumentIsolation(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                final class Alpha {
                    private function mutateParam($x, $y) {
                        $tmp = $x + $y;
                        $x = 999;
                        $y = 888;
                        return $tmp * 2;
                    }

                    private function inc($x) {
                        $x = $x + 1;
                        return $x;
                    }

                    public function run() {
                        $x = 3;
                        $y = 4;
                        $tmp = 100;
                        $r1 = $this->mutateParam($x, $y);
                        $r2 = $this->inc($x);
                        $x = $this->inc($x);
                        $r3 = $this->mutateParam($x++, $x);
                        return "$r1|$r2|$x|$y|$tmp|$r3";
                    }
                }

                echo (new Alpha())->run(), "\\n";
                """;

        IrUnit unit = lower("alpha.php", source);
        B1IrInliner.Result inlined = B1IrInliner.inline(unit);
        IrFunction run = findFunction(inlined.functions(), "Alpha", "run");
        assertTrue(unconditionalCallNames(run).isEmpty(), "Alpha::run callees should inline: " + unconditionalCallNames(run));

        Path script = dir.resolve("alpha.php");
        Files.writeString(script, source);
        // r1 = (3+4)*2 = 14; x stays 3, y stays 4, tmp stays 100
        // r2 = 4; x = inc(3) = 4
        // mutateParam($x++, $x): arg0=4 (x becomes 5), arg1=5 -> (4+5)*2 = 18; x ends at 5
        assertEquals("14|4|5|4|100|18\n", runToEnd(script, new B1CodeCache()));
    }

    /** strict_types=1 vs strict_types=0, TypeError callee frames, int64 overflow, exceptions, and debug_backtrace(). */
    @Test
    void strictTypesExceptionsStackTracesAndBacktracePreserved(@TempDir Path dir) throws Exception {
        Path strictScript = dir.resolve("strict_traces.php");
        Files.writeString(strictScript, """
                <?php
                declare(strict_types=1);

                final class StrictSvc {
                    private function needInt(int $x): int {
                        return $x + 1;
                    }

                    private function boom(): int {
                        throw new RuntimeException("kapow");
                    }

                    private function traceMe(): string {
                        $bt = debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS);
                        return $bt[0]['class'] . '::' . $bt[0]['function'];
                    }

                    private function overflowAdd(int $a, int $b) {
                        return $a + $b;
                    }

                    public function testAll(): string {
                        $out = [];
                        $out[] = (string) $this->needInt(41);
                        try {
                            $bad = "42";
                            $this->needInt($bad);
                            $out[] = "no-err";
                        } catch (TypeError $e) {
                            $t = $e->getTrace();
                            $out[] = "te:" . $t[0]['class'] . "::" . $t[0]['function'];
                        }
                        try {
                            $this->boom();
                        } catch (RuntimeException $e) {
                            $t = $e->getTrace();
                            $out[] = "ex:" . $t[0]['class'] . "::" . $t[0]['function'];
                        }
                        $out[] = "bt:" . $this->traceMe();
                        $ov = $this->overflowAdd(PHP_INT_MAX, 1);
                        $out[] = gettype($ov);
                        return implode("|", $out);
                    }
                }

                echo (new StrictSvc())->testAll(), "\\n";
                """);
        assertEquals("42|te:StrictSvc::needInt|ex:StrictSvc::boom|bt:StrictSvc::traceMe|double\n",
                runToEnd(strictScript, new B1CodeCache()));

        Path weakScript = dir.resolve("weak_types.php");
        Files.writeString(weakScript, """
                <?php
                final class WeakSvc {
                    private function needInt(int $x): int {
                        return $x + 1;
                    }

                    public function run(): string {
                        $s = "41";
                        $ok = $this->needInt($s);
                        $err = "";
                        try {
                            $bad = "nope";
                            $this->needInt($bad);
                        } catch (TypeError $e) {
                            $t = $e->getTrace();
                            $err = $t[0]['class'] . "::" . $t[0]['function'];
                        }
                        return "$ok|$err";
                    }
                }

                echo (new WeakSvc())->run(), "\\n";
                """);
        assertEquals("42|WeakSvc::needInt\n", runToEnd(weakScript, new B1CodeCache()));
    }

    /** Late static binding (static::, get_called_class(), new static) and magic constants (__METHOD__, __FUNCTION__,
     * __LINE__, __CLASS__) keep exact PHP 8.5 semantics even with self:: / final / private inlining. */
    @Test
    void lsbAndMagicConstantsPreserved(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                class ParentLsb {
                    public const TAG = 'parent';

                    private static function whoStatic(): string {
                        return static::TAG . ':' . get_called_class();
                    }

                    private static function makeStatic(): static {
                        return new static();
                    }

                    public static function callLsb(): string {
                        $inst = self::makeStatic();
                        return self::whoStatic() . ':' . get_class($inst);
                    }
                }

                class ChildLsb extends ParentLsb {
                    public const TAG = 'child';
                }

                final class MagicHolder {
                    private function reportMagic(): string {
                        return __CLASS__ . '|' . __METHOD__ . '|' . __FUNCTION__ . '|' . __LINE__;
                    }

                    public function caller(): string {
                        return $this->reportMagic() . '::' . __METHOD__ . ':' . __LINE__;
                    }
                }

                echo ParentLsb::callLsb(), "\\n";
                echo ChildLsb::callLsb(), "\\n";
                echo (new MagicHolder())->caller(), "\\n";
                """;

        IrUnit unit = lower("lsb_magic.php", source);
        B1IrInliner.Result inlined = B1IrInliner.inline(unit);
        IrFunction callLsb = findFunction(inlined.functions(), "ParentLsb", "callLsb");
        assertTrue(unconditionalCallNames(callLsb).contains("whoStatic"), "LSB-using callee must NOT be inlined");
        assertTrue(unconditionalCallNames(callLsb).contains("makeStatic"), "new static callee must NOT be inlined");
        IrFunction caller = findFunction(inlined.functions(), "MagicHolder", "caller");
        assertFalse(unconditionalCallNames(caller).contains("reportMagic"), "magic-constant callee should inline preserving constants");

        Path script = dir.resolve("lsb_magic.php");
        Files.writeString(script, source);
        // Line 25 is inside reportMagic(), line 29 is inside caller()
        assertEquals(
                "parent:ParentLsb:ParentLsb\n"
                        + "child:ChildLsb:ChildLsb\n"
                        + "MagicHolder|MagicHolder::reportMagic|reportMagic|25::MagicHolder::caller:29\n",
                runToEnd(script, new B1CodeCache()));
    }

    /** Guarded PHP features (static locals, by-ref params, return-by-ref, variadics, named args, unpack, generators,
     * func_get_args) are skipped by the inliner and execute identically to PHP 8.5. */
    @Test
    void guardedCalleeFeaturesNeverInlinedAndRemainExact(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                final class Guarded {
                    private int $val = 10;

                    private function counter(): int {
                        static $n = 0;
                        return ++$n;
                    }

                    private function bump(int &$x): void {
                        $x += 5;
                    }

                    private function &valRef(): int {
                        return $this->val;
                    }

                    private function sumAll(int ...$xs): int {
                        $s = 0;
                        foreach ($xs as $v) $s += $v;
                        return $s;
                    }

                    private function sub(int $a, int $b): int {
                        return $a - $b;
                    }

                    private function dynArgs(): int {
                        return func_num_args();
                    }

                    private function gen(): Generator {
                        yield 1;
                        yield 2;
                    }

                    public function run(): string {
                        $c = $this->counter() . ',' . $this->counter();
                        $v = 3;
                        $this->bump($v);
                        $ref = &$this->valRef();
                        $ref = 77;
                        $s = $this->sumAll(1, 2, 3);
                        $named = $this->sub(b: 2, a: 10);
                        $pair = [20, 6];
                        $unpacked = $this->sub(...$pair);
                        $da = $this->dynArgs(1, 2, 3, 4);
                        $g = [];
                        foreach ($this->gen() as $item) $g[] = $item;
                        return "$c|$v|{$this->val}|$s|$named|$unpacked|$da|" . implode(',', $g);
                    }
                }

                echo (new Guarded())->run(), "\\n";
                """;
        Path script = dir.resolve("guarded.php");
        Files.writeString(script, source);
        assertEquals("1,2|8|77|6|8|14|4|1,2\n", runToEnd(script, new B1CodeCache()));
    }

    /** Destructor ordering for temporary objects passed to inlined callees matches PHP 8.5, both on normal returns
     * and when evaluating a later argument throws. */
    @Test
    void inlinedCalleeDestructorTimingExact(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                class Box {
                    public string $name;
                    public function __construct(string $name) { $this->name = $name; }
                    public function __destruct() { echo "~{$this->name};"; }
                }

                final class Holder {
                    private function acceptTwo($a, $b): string {
                        echo "in;";
                        return $a->name . "+" . $b->name;
                    }

                    private function unusedParam($a): string {
                        echo "body;";
                        return "ok";
                    }

                    private function fail(): Box {
                        throw new RuntimeException("arg-fail");
                    }

                    public function run(): void {
                        $r = $this->acceptTwo(new Box("a"), new Box("b"));
                        echo "ret:$r;";
                        $u = $this->unusedParam(new Box("u"));
                        echo "u:$u;";
                        try {
                            $this->acceptTwo(new Box("first"), $this->fail());
                        } catch (RuntimeException $e) {
                            echo "caught;";
                        }
                    }
                }

                (new Holder())->run();
                echo "end\\n";
                """;
        Path script = dir.resolve("dtor_inline.php");
        Files.writeString(script, source);
        // Temporary args die right after the inlined callee returns, before caller prints ret:/u:
        assertEquals("in;~a;~b;ret:a+b;body;~u;u:ok;~first;caught;end\n", runToEnd(script, new B1CodeCache()));
    }

    /** Polymorphic external trivial 1-property getters use B1GetterCallable while preserving hooks, uninitialized
     * typed properties, unset/__get, weak coercion/TypeError traces, shadowed privates, extra args, and RC. */
    @Test
    void polymorphicTrivialGetterFastPathAndSafetyContracts(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                class DBox {
                    public string $k;
                    public function __construct(string $k) { $this->k = $k; }
                    public function __destruct() { echo "~{$this->k};"; }
                }

                class BaseGet {
                    private string $secret = 'base-priv';
                    protected int $prot = 11;
                    public $mixedProp;
                    public ?int $maybeInt = null;
                    public int $uninitInt;

                    public function __construct($m) { $this->mixedProp = $m; }
                    public function getSecret(): string { return $this->secret; }
                    public function getProt(): int { return $this->prot; }
                    public function getMixed() { return $this->mixedProp; }
                    public function getMaybeInt(): ?int { return $this->maybeInt; }
                    public function getUninit(): int { return $this->uninitInt; }
                    public function getAsInt(): int { return $this->mixedProp; }
                }

                class ChildShadow extends BaseGet {
                    public string $secret = 'child-pub';
                    protected int $prot = 22;
                }

                class HookedChild extends BaseGet {
                    public int $hookHits = 0;
                    protected int $prot {
                        get { $this->hookHits++; return 77; }
                    }
                }

                class MagicGetter {
                    public $p = 'initial';
                    public function __get(string $n) { return "magic:$n"; }
                    public function getP() { return $this->p; }
                }

                $b = new BaseGet('42');
                $c = new ChildShadow('99');
                $h = new HookedChild('not-int');
                $items = [$b, $c, $h];
                $res = [];
                foreach ($items as $it) {
                    $res[] = $it->getSecret() . '/' . $it->getProt() . '/' . ($it->getMaybeInt() ?? 'N');
                }
                echo implode(',', $res), '|hooks=', $h->hookHits, "\\n";

                // Weak coercion fallback and TypeError with getter frame preserved
                echo "coerced=", $b->getAsInt(), "|";
                try {
                    $h->getAsInt();
                } catch (TypeError $e) {
                    $t = $e->getTrace();
                    echo "te=", $t[0]['class'], "::", $t[0]['function'], "|";
                }

                // Uninitialized typed property must throw Error with getter frame
                try {
                    $b->getUninit();
                } catch (Error $e) {
                    $t = $e->getTrace();
                    echo "uninit=", $t[0]['class'], "::", $t[0]['function'], "\\n";
                }

                // Unset declared property falls back to __get
                $mg = new MagicGetter();
                echo $mg->getP(), "|";
                unset($mg->p);
                echo $mg->getP(), "\\n";

                // Discarded result & extra argument RC safety
                $holder = new BaseGet(new DBox('held'));
                $holder->getMixed();
                $holder->getMixed(new DBox('extra'));
                echo "after-calls;";
                $holder = null;
                echo "done\\n";
                """;
        Path script = dir.resolve("getters.php");
        Files.writeString(script, source);
        assertEquals(
                "base-priv/11/N,base-priv/22/N,base-priv/77/N|hooks=1\n"
                        + "coerced=42|te=BaseGet::getAsInt|uninit=BaseGet::getUninit\n"
                        + "initial|magic:p\n"
                        + "~extra;after-calls;~held;done\n",
                runToEnd(script, new B1CodeCache()));
    }

    /** Scalar-only B1Arrays never pollute B1CycleCollector; transitioning a scalar array to hold a destructible
     * object or self-reference cycle stays 100% sound; COW mutableCopy recomputes exact hasCounted. */
    @Test
    void scalarArrayRcCycleCollectorAndLateCountedTransition(@TempDir Path dir) throws Exception {
        Path scalarOnly = dir.resolve("scalar_arrays.php");
        Files.writeString(scalarOnly, """
                <?php
                $total = 0;
                for ($i = 0; $i < 500; $i++) {
                    $a = [$i, "str_$i", true, 3.14, null];
                    $b = $a;
                    $c = $b;
                    $total += count($c);
                    unset($b, $c);
                    $d = ['k1' => $i, 'k2' => "v$i"];
                    $e = $d;
                    unset($e);
                    $total += $d['k1'];
                }
                unset($a, $d);
                echo $total, "\\n";
                """);
        ByteArrayOutputStream out1 = new ByteArrayOutputStream();
        B1RequestContext ctx1 = run(scalarOnly, new B1CodeCache(), out1);
        assertEquals(0, ctx1.gcRootCount(), "shared/dropped scalar-only arrays must not enter B1CycleCollector");
        ctx1.shutdown();
        assertEquals("127250\n", out1.toString(StandardCharsets.UTF_8));

        Path transition = dir.resolve("scalar_to_cycle.php");
        Files.writeString(transition, """
                <?php
                class D {
                    public string $id;
                    public function __construct(string $id) { $this->id = $id; }
                    public function __destruct() { echo "~{$this->id};"; }
                }

                // 1) Scalar-only array -> shared -> dropped -> mutated to hold D -> unset destroys D immediately
                $x = 1;
                $a = [$x, 'hi'];
                $b = $a;
                unset($b);
                $a[] = new D('plain');
                unset($a);
                echo "after-plain;";

                // 2) Scalar-only array -> shared -> dropped -> mutated to hold D + self-cycle -> gc_collect_cycles collects it
                $c = [$x, 'k'];
                $d = $c;
                unset($d);
                $c[] = new D('cyc');
                $c[] = &$c;
                unset($c);
                $collected = gc_collect_cycles();
                echo "cyc:$collected;";

                // 3) Array once held an object, overwritten with scalar, then COW-copied -> copy is scalar-only
                $m = [new D('old'), 2];
                $m[0] = 42;
                $cow = $m;
                $cow[1] = 99;
                $alias = $cow;
                unset($alias, $m);

                // 4) Buffered counted array survives a GC pass (gcState resets to 0) -> later forms a cycle -> collected
                $surv = [new D('surv')];
                $alias2 = $surv;
                unset($alias2);
                gc_collect_cycles();
                $surv[] = &$surv;
                unset($surv);
                $collected2 = gc_collect_cycles();
                echo "surv:$collected2;cow:", $cow[0], ",", $cow[1], "\\n";
                """);
        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        B1RequestContext ctx2 = run(transition, new B1CodeCache(), out2);
        assertEquals(0, ctx2.gcRootCount(), "COW scalar copy should not produce GC roots");
        ctx2.shutdown();
        assertEquals(0, ctx2.liveDestructibleCount());
        assertEquals("~plain;after-plain;~cyc;cyc:2;~old;~surv;surv:2;cow:42,99\n", out2.toString(StandardCharsets.UTF_8));
    }

    /** Plain non-destructor !hasCounted objects still notify WeakMap and WeakReference immediately on death,
     * and reuse object IDs cleanly on the fast path when no weak references are active. */
    @Test
    void weakMapAndWeakReferenceWithPlainNonDestructorObjects(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("weak_plain_objs.php");
        Files.writeString(script, """
                <?php
                class PlainToken {
                    public int $id;
                    public function __construct(int $id) { $this->id = $id; }
                }

                class WatchVal {
                    public string $tag;
                    public function __construct(string $tag) { $this->tag = $tag; }
                    public function __destruct() { echo "~val:{$this->tag};"; }
                }

                // Mass churn on fast releaseObjectId path (weakObjects == null)
                $firstId = 0;
                $reused = false;
                for ($i = 0; $i < 100; $i++) {
                    $t = new PlainToken($i);
                    $oid = spl_object_id($t);
                    if ($i === 0) $firstId = $oid;
                    elseif ($oid === $firstId) $reused = true;
                    $t = null;
                }
                echo "reused:", ($reused ? "Y" : "N"), ";";

                // WeakMap + WeakReference on plain non-destructor !hasCounted object
                $wm = new WeakMap();
                $tok = new PlainToken(7);
                $wr = WeakReference::create($tok);
                $wm[$tok] = new WatchVal("w7");
                echo "before:", count($wm), ",", ($wr->get() === $tok ? "live" : "dead"), ";";
                $tok = null;
                echo "after:", count($wm), ",", ($wr->get() === null ? "null" : "live"), "\\n";
                """);
        assertEquals("reused:Y;before:1,live;~val:w7;after:0,null\n", runToEnd(script, new B1CodeCache()));
    }

    /** Frozen literal arrays skip RC ops and COW-separate safely; first-write mayBeAssigned elision stays sound
     * for self-assigning RHS, loops, and exception paths. */
    @Test
    void frozenLiteralArraysAndFirstWriteRcElisionSoundness(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                class Loud {
                    public string $k;
                    public function __construct(string $k) { $this->k = $k; }
                    public function __destruct() { echo "~{$this->k};"; }
                }

                function frozen_consumer(array $a): int {
                    return count($a);
                }

                function frozen_and_cow(): string {
                    $a = ['x', 'y'];
                    $n = frozen_consumer(['a', 'b', 'c']);
                    $a[] = 'z';
                    $fresh = ['x', 'y'];
                    return count($a) . ':' . count($fresh) . ':' . $n;
                }

                function self_assign_rhs(): void {
                    $x = ($x = new Loud('inner'));
                    echo "after-inner;";
                    $x = null;
                    echo "after-null;";
                }

                function loop_overwrite(): void {
                    for ($i = 0; $i < 3; $i++) {
                        $o = new Loud("L$i");
                    }
                    echo "after-loop;";
                }

                function catch_overwrite(): void {
                    try {
                        $o = new Loud('tryObj');
                        throw new RuntimeException('e');
                    } catch (RuntimeException $e) {
                        echo "in-catch;";
                        $o = null;
                        echo "cleared;";
                    }
                }

                echo frozen_and_cow(), "|";
                self_assign_rhs();
                loop_overwrite();
                catch_overwrite();
                echo "end\\n";
                """;

        // Verify frozen literal array temps are recognized in Facts.frozenTemps()
        IrUnit unit = lower("frozen_rc.php", source);
        IrFunction fn = unit.functions().stream().filter(f -> "frozen_and_cow".equals(f.name())).findFirst().orElseThrow();
        B1Analysis.Facts facts = B1Analysis.facts(B1CfgLowerer.lower(fn));
        assertFalse(facts.frozenTemps().isEmpty(), "frozen literal array temps should be classified in frozenTemps");

        Path script = dir.resolve("frozen_rc.php");
        Files.writeString(script, source);
        // Note: $x = ($x = new Loud('inner')) holds one ref from inner assign and overwrites with same object -> lives until $x = null
        // Loop: L0 dies when overwritten by L1; L1 dies when overwritten by L2; L2 dies at loop_overwrite() exit
        assertEquals(
                "3:2:3|after-inner;~inner;after-null;~L0;~L1;after-loop;~L2;in-catch;~tryObj;cleared;end\n",
                runToEnd(script, new B1CodeCache()));
    }

    /** Direct structural verification that trivial 0-arg getters populate B1Callable.trivialGetterProp/Type
     * (both typed and untyped) and that B1MethodSite wraps plain slots in B1GetterCallable while refusing hooked slots. */
    @Test
    void trivialGetterMetadataAndMethodSiteCaching(@TempDir Path dir) throws Exception {
        String source = """
                <?php
                class PlainBean {
                    private int $id = 42;
                    public $raw = 'hi';
                    public function getId(): int { return $this->id; }
                    public function getRaw() { return $this->raw; }
                    public function notGetter(int $x): int { return $this->id + $x; }
                }
                class HookedBean {
                    public int $id {
                        get { return 99; }
                    }
                    public function getId(): int { return $this->id; }
                }
                $p = new PlainBean();
                $h = new HookedBean();
                echo $p->getId(), '|', $p->getRaw(), '|', $p->notGetter(8), '|', $h->getId(), "\\n";
                """;
        Path script = dir.resolve("getter_meta.php");
        Files.writeString(script, source);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1CodeCache cache = new B1CodeCache();
        B1RequestContext ctx = run(script, cache, out);
        assertEquals("42|hi|50|99\n", out.toString(StandardCharsets.UTF_8));

        // Verify trivial getter metadata on compiled ClassDef methods
        java.lang.reflect.Method findDef = B1RequestContext.class.getDeclaredMethod("classDefinition", String.class);
        findDef.setAccessible(true);
        B1RequestContext.ClassDef plainDef = (B1RequestContext.ClassDef) findDef.invoke(ctx, "plainbean");
        pl.codeloom.php.b1.runtime.B1Callable getId = plainDef.methods().get("getid");
        pl.codeloom.php.b1.runtime.B1Callable getRaw = plainDef.methods().get("getraw");
        pl.codeloom.php.b1.runtime.B1Callable notGetter = plainDef.methods().get("notgetter");
        assertEquals("id", getId.trivialGetterProp);
        assertNotEquals(0, getId.trivialGetterType);
        assertEquals("raw", getRaw.trivialGetterProp);
        assertNotEquals(0, getRaw.trivialGetterType);
        assertNull(notGetter.trivialGetterProp);

        // Verify B1MethodSite wraps PlainBean::getId in B1GetterCallable and does NOT wrap HookedBean::getId
        pl.codeloom.php.b1.runtime.B1MethodSite site = pl.codeloom.php.b1.runtime.B1MethodSite.bootstrap(
                java.lang.invoke.MethodHandles.lookup(), "m0", pl.codeloom.php.b1.runtime.B1MethodSite.class,
                "getId", cache.symbols().of("getid"));
        Object plainObj = ctx.globalValue("p");
        Object hookedObj = ctx.globalValue("h");
        assertNotNull(plainObj, "global $p should exist");
        assertNotNull(hookedObj, "global $h should exist");
        pl.codeloom.php.b1.runtime.B1Callable resolvedPlain = site.resolve(ctx, plainObj);
        pl.codeloom.php.b1.runtime.B1Callable resolvedHooked = site.resolve(ctx, hookedObj);
        assertEquals("B1GetterCallable", resolvedPlain.getClass().getSimpleName());
        assertNotEquals("B1GetterCallable", resolvedHooked.getClass().getSimpleName());

        ctx.shutdown();
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
    }
}
