package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1MethodSite;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1PropSite;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.core.PcreCore;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * W5-9a: JVM bottleneck pass tests covering:
 * 1. Refcount elision (scalar global builtins, assignCv, Mode.FRAME temps, B1Builtin scalar bypass) with destructor order
 * 2. Unboxed primitive long/boolean paths (bitwise, constant shift/mod, array_key_exists, is_int, int64 overflow to float)
 * 3. Lean 3-slot write-once PICs (B1MethodSite, B1PropSite) without false sharing, plus Property Hooks slot < 0 contract
 * 4. PcreCore explicit libc malloc/free native subject buffers (growth, trim, close, cross-thread, nested callbacks, fibers, shared Patterns)
 * 5. FPM boot/restore/isolation (ClassPlan, FastCompiled, lock-free B1ClassDecl, static reset, timestamp validation, B1HttpMain FPM & worker)
 */
class W5NineJvmPassTest {

    private static String runToEnd(Path script, B1CodeCache cache) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        if (cache != null) ctx.shareCode(cache);
        Object result = B1Compiler.runScript(ctx, script, 7500);
        B1Object.release(ctx, result);
        ctx.shutdown();
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        return out.toString(StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- 1. Refcount Elision & B1Builtin Scalar Bypass

    @Test
    void refcountElisionPreservesDestructorOrderAndNamespacedCalls(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("rc_elision.php");
        Files.writeString(script, """
                <?php
                namespace Custom {
                    class Box {
                        public string $label;
                        public bool $throwOnDtor;
                        public function __construct(string $label, bool $throwOnDtor = false) {
                            $this->label = $label;
                            $this->throwOnDtor = $throwOnDtor;
                        }
                        public function __toString(): string {
                            $GLOBALS['log'][] = "str:" . $this->label;
                            return $this->label;
                        }
                        public function __destruct() {
                            $GLOBALS['log'][] = "dtor:" . $this->label;
                            if ($this->throwOnDtor) {
                                throw new \\RuntimeException("dtor-boom:" . $this->label);
                            }
                        }
                    }

                    // Namespaced function shadowing a global scalar builtin: returns a counted object!
                    function strtolower(string $s): Box {
                        return new Box("ns:" . $s);
                    }

                    function run_ns(): string {
                        $x = strtolower("HELLO");
                        $out = $x->label;
                        return $out;
                    }
                }

                namespace {
                    $GLOBALS['log'] = [];

                    function fast_scalar_elision(string $input): string {
                        // assignCv on scalar CV + scalar global builtins (strpos, substr, strtolower, implode, sprintf)
                        $parts = [];
                        $offset = 0;
                        while (($pos = strpos($input, ',', $offset)) !== false) {
                            $chunk = substr($input, $offset, $pos - $offset);
                            $parts[] = strtolower(trim($chunk));
                            $offset = $pos + 1;
                        }
                        $parts[] = strtolower(trim(substr($input, $offset)));
                        return sprintf("%d:%s", count($parts), implode('|', $parts));
                    }

                    function overwrite_object_via_scalar_assign(): string {
                        $x = new Custom\\Box("overwritten");
                        $r = ($x = substr("abcdef", 1, 3));
                        $GLOBALS['log'][] = "after:" . $x;
                        return $r;
                    }

                    function overwrite_object_throwing_dtor(): string {
                        $x = new Custom\\Box("boom", true);
                        try {
                            $r = ($x = strtolower("OK"));
                            return "unexpected:" . $r;
                        } catch (RuntimeException $e) {
                            // $x must already hold "ok" when destructor ran and threw
                            return $e->getMessage() . "|x=" . $x;
                        }
                    }

                    function frame_mode_scalar_temps(string $s): string {
                        // func_num_args forces Mode.FRAME so storeTemp/releaseTemp/handOver/leave run on scalars + objects
                        $n = func_num_args();
                        $b = new Custom\\Box("frame");
                        $res = substr(strtolower($s), 0, 3) . ":" . strlen($s) . ":" . $n . ":" . $b->label;
                        return $res;
                    }

                    function builtin_scalar_vs_object_conversion(): string {
                        // Scalar-arg builtin bypass vs object-arg B1ArgFrame __toString conversion + nested callback
                        $s1 = substr("hello world", 0, 5);
                        $s2 = str_repeat("ab", 3);
                        $s3 = strlen((string) new Custom\\Box("conv"));
                        $s4 = preg_replace_callback('/[a-z]+/', function (array $m): string {
                            // Inside another builtin's argFrame: scalar builtins must keep working cleanly
                            return strtoupper(substr($m[0], 0, 2));
                        }, "foo bar");
                        return "$s1|$s2|$s3|$s4";
                    }

                    $a = fast_scalar_elision(" Alpha , Beta , Gamma ");
                    $b = overwrite_object_via_scalar_assign();
                    $c = overwrite_object_throwing_dtor();
                    $d = frame_mode_scalar_temps("WXYZ");
                    $e = Custom\\run_ns();
                    $f = builtin_scalar_vs_object_conversion();
                    echo "$a\\n$b\\n$c\\n$d\\n$e\\n$f\\n", implode(',', $GLOBALS['log']), "\\n";
                }
                """);
        String out = runToEnd(script, new B1CodeCache());
        assertEquals(
                "3:alpha|beta|gamma\n"
                        + "bcd\n"
                        + "dtor-boom:boom|x=ok\n"
                        + "wxy:4:1:frame\n"
                        + "ns:HELLO\n"
                        + "hello|ababab|4|FO BA\n"
                        + "dtor:overwritten,after:bcd,dtor:boom,dtor:frame,dtor:ns:HELLO,str:conv,dtor:conv\n",
                out);
    }

    // ---------------------------------------------------------------- 2. Unboxed Primitives & Overflow Semantics

    @Test
    void unboxedLongBitwiseShiftModArrayKeyExistsAndOverflowToDouble(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("unboxed_longs.php");
        Files.writeString(script, """
                <?php
                function bit_and_array_ops(int $n, array $map): string {
                    $mask = 0xFF;
                    $inv = ~$n;
                    $andv = $n & $mask;
                    $orv = $n | 0x100;
                    $xorv = $n ^ 0x55;
                    $shl = $n << 3;
                    $shr = $n >> 2;
                    $mod = $n % 7;
                    $k = 0;
                    $hits = 0;
                    $vals = [];
                    for ($i = 0; $i < 5; $i++) {
                        if (array_key_exists($i, $map)) {
                            $hits++;
                            $vals[] = $map[$i];
                        }
                        if (array_key_exists($i + 1, $map)) {
                            $k++;
                        }
                    }
                    $exprHit = array_key_exists($n & 3, $map) ? 'Y' : 'N';
                    $intCheck = is_int($n) && is_int($andv) && is_int($inv) ? 'I' : 'X';
                    return "$inv|$andv|$orv|$xorv|$shl|$shr|$mod|$hits|$k|$exprHit|$intCheck|" . implode(',', $vals);
                }

                function overflow_checks(): string {
                    $a = PHP_INT_MAX;
                    $before = is_int($a) ? 'int' : 'other';
                    $a = $a + 1;
                    $afterAdd = is_int($a) ? 'int' : (is_float($a) ? 'float' : 'other');

                    $b = PHP_INT_MAX;
                    $b++;
                    $afterInc = is_int($b) ? 'int' : (is_float($b) ? 'float' : 'other');

                    $c = PHP_INT_MIN;
                    $c = $c - 1;
                    $afterSub = is_int($c) ? 'int' : (is_float($c) ? 'float' : 'other');

                    $d = PHP_INT_MAX;
                    $d = $d * 2;
                    $afterMul = is_int($d) ? 'int' : (is_float($d) ? 'float' : 'other');

                    $e = PHP_INT_MIN;
                    $negOne = -1;
                    $modMin = $e % $negOne;

                    $negShift = 'none';
                    try {
                        $s = -1;
                        $tmp = 1 << $s;
                    } catch (ArithmeticError $ex) {
                        $negShift = 'arith';
                    }

                    $bigShift = 1 << 64;
                    $negMod = (-7) % 3;
                    return "$before,$afterAdd,$afterInc,$afterSub,$afterMul,$modMin,$negShift,$bigShift,$negMod";
                }

                echo bit_and_array_ops(10, [0 => 'a', 2 => 'b', 4 => 'c']), "\\n";
                echo overflow_checks(), "\\n";
                """);
        String out = runToEnd(script, new B1CodeCache());
        assertEquals(
                "-11|10|266|95|80|2|3|3|2|Y|I|a,b,c\n"
                        + "int,float,float,float,float,0,arith,0,-1\n",
                out);
    }

    // ---------------------------------------------------------------- 3. Lean 3-Slot PICs & Property Hooks Contract

    @Test
    void methodAndPropSitesHaveNoMutableMissCounter() {
        for (Field f : B1MethodSite.class.getDeclaredFields()) {
            assertNotEquals("misses", f.getName(), "B1MethodSite must not have mutable misses counter (false sharing)");
        }
        for (Field f : B1PropSite.class.getDeclaredFields()) {
            assertNotEquals("misses", f.getName(), "B1PropSite must not have mutable misses counter (false sharing)");
        }
    }

    @Test
    void methodAndPropSiteThreeSlotPicMegamorphicScopesAndHooksContract(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("pics_and_hooks.php");
        Files.writeString(script, """
                <?php
                class Base {
                    public string $pub = 'base-pub';
                    protected string $prot = 'base-prot';
                    private string $priv = 'base-priv';

                    public function id(): string { return 'Base'; }
                    protected function protMethod(): string { return 'Base::prot'; }
                    private function privMethod(): string { return 'Base::priv'; }

                    public function readFromBase(Base $o): string {
                        return $o->pub . '|' . $o->prot . '|' . $o->priv . '|' . $o->protMethod() . '|' . $o->privMethod();
                    }
                }
                class Child extends Base {
                    public string $pub = 'child-pub';
                    protected string $prot = 'child-prot';
                    private string $priv = 'child-priv';

                    public function id(): string { return 'Child'; }
                    protected function protMethod(): string { return 'Child::prot'; }
                    private function privMethod(): string { return 'Child::priv'; }

                    public function readFromChild(Child $o): string {
                        return $o->pub . '|' . $o->prot . '|' . $o->priv . '|' . $o->protMethod() . '|' . $o->privMethod();
                    }
                }
                class C3 { public string $pub = 'c3'; public function id(): string { return 'C3'; } }
                class C4 { public string $pub = 'c4'; public function id(): string { return 'C4'; } }
                class C5 { public string $pub = 'c5'; public function id(): string { return 'C5'; } }

                class MagicObj {
                    private array $bag = ['pub' => 'magic-init'];
                    public function __get(string $k): mixed { return $this->bag[$k] ?? null; }
                    public function __set(string $k, mixed $v): void { $this->bag[$k] = "m:$v"; }
                    public function __isset(string $k): bool { return isset($this->bag[$k]); }
                    public function __call(string $m, array $a): string { return "call:$m:" . count($a); }
                }

                // Hooked + asymmetric visibility properties: MUST always bypass direct slot fast path (slot < 0)
                class HookedObj {
                    public int $reads = 0;
                    public int $writes = 0;
                    public string $pub {
                        get {
                            $this->reads++;
                            return strtoupper($this->pub);
                        }
                        set(string $v) {
                            $this->writes++;
                            $this->pub = trim($v);
                        }
                    }
                    public string $virtual {
                        get => "virt:" . $this->reads . ":" . $this->writes;
                    }
                    public private(set) string $asym = 'locked';

                    public function __construct() {
                        $this->pub = '  init  ';
                    }
                    public function setAsym(string $v): void {
                        $this->asym = $v;
                    }
                    public function id(): string { return 'Hooked'; }
                }

                function poly_read(object $o): string { return (string) $o->pub; }
                function poly_write(object $o, string $v): void { $o->pub = $v; }
                function poly_isset(object $o): string { return isset($o->pub) ? '1' : '0'; }
                function poly_call(object $o): string { return $o->id(); }

                $base = new Base();
                $child = new Child();
                $c3 = new C3();
                $c4 = new C4();
                $c5 = new C5();
                $magic = new MagicObj();
                $hooked = new HookedObj();
                $std = new stdClass();
                $std->pub = 'std-pub';
                $interval = new DateInterval('P2D');

                // Warm monomorphic -> 2-way -> 3-way -> megamorphic (>3 classes) + hooked + magic + stdClass
                $objs = [$base, $child, $c3, $c4, $c5, $magic, $hooked, $std];
                $ids = [];
                $reads = [];
                foreach ($objs as $o) {
                    $reads[] = poly_read($o);
                    if (!($o instanceof stdClass)) $ids[] = poly_call($o);
                }
                // Write through the exact same polymorphic prop site: HookedObj set hook + MagicObj __set must run!
                poly_write($base, 'b2');
                poly_write($hooked, '  next  ');
                poly_write($magic, 'v2');
                poly_write($std, 's2');

                // Asymmetric visibility: external read succeeds, external write MUST throw Error
                $asymRead = $hooked->asym;
                $hooked->setAsym('updated');
                $asymAfter = $hooked->asym;
                $asymErr = 'none';
                try {
                    $hooked->asym = 'illegal';
                } catch (Error $e) {
                    $asymErr = 'denied';
                }

                echo implode(',', $reads), "\\n";
                echo implode(',', $ids), "\\n";
                echo poly_read($base), '|', poly_read($hooked), '|', $hooked->virtual, '|', poly_read($magic), '|', poly_read($std), '|', poly_isset($magic), '|', $interval->d, "\\n";
                echo $base->readFromBase($child), "\\n";
                echo $child->readFromChild($child), "\\n";
                echo "$asymRead|$asymAfter|$asymErr\\n";
                """);
        B1CodeCache cache = new B1CodeCache();
        String expected = "base-pub,child-pub,c3,c4,c5,magic-init,INIT,std-pub\n"
                + "Base,Child,C3,C4,C5,call:id:0,Hooked\n"
                + "b2|NEXT|virt:2:2|m:v2|s2|1|2\n"
                + "child-pub|child-prot|base-priv|Child::prot|Base::priv\n"
                + "child-pub|child-prot|child-priv|Child::prot|Child::priv\n"
                + "locked|updated|denied\n";
        assertEquals(expected, runToEnd(script, cache));

        // Concurrent 8-thread stress test on the exact same shared B1MethodSite / B1PropSite instances
        int threads = 8;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    String last = null;
                    for (int i = 0; i < 10; i++) last = runToEnd(script, cache);
                    return last;
                }));
            }
            for (Future<String> f : futures) {
                assertEquals(expected, f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- 4. PcreCore Explicit Native Lifecycle

    @Test
    void pcreSubjectCacheExplicitAllocGrowthTrimCloseAndCrossThread(@TempDir Path dir) throws Exception {
        Path smallScript = dir.resolve("pcre_small.php");
        Files.writeString(smallScript, """
                <?php
                $m = [];
                $r0 = preg_match('/^$/', '', $m);
                $r1 = preg_match('/foo([0-9]+)/', 'prefix foo42 suffix', $m);
                echo "$r0|$r1|" . ($m[1] ?? '');
                """);
        Path largeScript = dir.resolve("pcre_large.php");
        Files.writeString(largeScript, """
                <?php
                // 10 KiB (warm <= 64 KiB) + 200 KiB (oversized > 64 KiB, must be freed by trimIdle)
                $med = str_repeat('a', 10000) . 'NEEDLE1' . str_repeat('b', 100);
                $big = str_repeat('x', 200000) . 'NEEDLE2' . str_repeat('y', 100);
                $m1 = [];
                $m2 = [];
                $c1 = preg_match('/NEEDLE1/', $med, $m1);
                $c2 = preg_match('/NEEDLE2/', $big, $m2);
                // Nested preg_replace_callback + Fiber suspension inside callback
                $fiber = new Fiber(function (string $s): string {
                    return preg_replace_callback('/[a-z]+/', function (array $hit): string {
                        $inner = preg_replace('/o/', '0', $hit[0]);
                        Fiber::suspend($inner);
                        return strtoupper($inner);
                    }, $s);
                });
                $s1 = $fiber->start('foo bar');
                $s2 = $fiber->resume();
                $fiber->resume();
                $done = $fiber->getReturn();
                echo "$c1|$c2|$s1|$s2|$done";
                """);

        B1CodeCache cache = new B1CodeCache();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        ctx.useHttpSapi();
        assertEquals(0L, ctx.pcreNativeSubjectBytes());

        // Run small + empty subject on current thread
        Object r1 = B1Compiler.runScript(ctx, smallScript, 7500);
        B1Object.release(ctx, r1);
        assertEquals("1|1|42", out.toString(StandardCharsets.UTF_8));
        long afterSmall = ctx.pcreNativeSubjectBytes();
        assertTrue(afterSmall > 0 && afterSmall <= 8192, "Expected small scratch + empty buffer, got " + afterSmall);

        // Run large (200 KiB) + nested callback + fiber on a DIFFERENT thread (verifies thread-agnostic libc buffers)
        ExecutorService single = Executors.newSingleThreadExecutor();
        try {
            Future<String> remote = single.submit(() -> {
                out.reset();
                Object res = B1Compiler.runScript(ctx, largeScript, 7500);
                B1Object.release(ctx, res);
                return out.toString(StandardCharsets.UTF_8);
            });
            assertEquals("1|1|f00|bar|F00 BAR", remote.get());
        } finally {
            single.shutdownNow();
        }
        long afterLarge = ctx.pcreNativeSubjectBytes();
        assertTrue(afterLarge >= 256 * 1024, "Expected oversized buffer allocated, got " + afterLarge);

        // finishWorkerRequest() must trim oversized (> 64 KiB) native subject buffers while keeping warm buffers
        ctx.finishWorkerRequest();
        long afterTrim = ctx.pcreNativeSubjectBytes();
        assertTrue(afterTrim < 128 * 1024, "Oversized PCRE native buffer should be freed on trim, got " + afterTrim);
        assertTrue(afterTrim > 0, "Warm PCRE buffers should stay allocated after trim");

        // Verify matching still works seamlessly after trimming
        out.reset();
        Object r3 = B1Compiler.runScript(ctx, smallScript, 7500);
        B1Object.release(ctx, r3);
        assertEquals("1|1|42", out.toString(StandardCharsets.UTF_8));

        // shutdown() must deterministically free ALL native subject buffers (and be idempotent)
        ctx.shutdown();
        assertEquals(0L, ctx.pcreNativeSubjectBytes());
        ctx.shutdown();
        assertEquals(0L, ctx.pcreNativeSubjectBytes());
    }

    @Test
    void sharedPcrePatternsAcrossConcurrentWorkersWithConcatenatedRegexes(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("pcre_shared_patterns.php");
        Files.writeString(script, """
                <?php
                $out = [];
                for ($i = 0; $i < 20; $i++) {
                    // Build regex via .= concatenation (exercises B1Bytes Tail buffer sealing before shared CHM insert)
                    $p = '/';
                    $p .= str_repeat('a', 32);
                    $p .= '([0-9]+)';
                    $p .= '/';
                    $subj = str_repeat('a', 32) . ($i * 7);
                    $m = [];
                    preg_match($p, $subj, $m);
                    $out[] = $m[1];
                }
                echo implode(',', $out);
                """);
        B1CodeCache cache = new B1CodeCache();
        PcreCore.Patterns shared = new PcreCore.Patterns();
        int threads = 4;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    B1RequestContext ctx = new B1RequestContext(out);
                    ctx.shareCode(cache);
                    ctx.sharePcrePatterns(shared);
                    barrier.await();
                    try {
                        Object res = B1Compiler.runScript(ctx, script, 7500);
                        B1Object.release(ctx, res);
                        return out.toString(StandardCharsets.UTF_8);
                    } finally {
                        ctx.shutdown();
                        assertEquals(0L, ctx.pcreNativeSubjectBytes());
                    }
                }));
            }
            String expected = "0,7,14,21,28,35,42,49,56,63,70,77,84,91,98,105,112,119,126,133";
            for (Future<String> f : futures) {
                assertEquals(expected, f.get());
            }
        } finally {
            pool.shutdownNow();
            shared.close();
        }
    }

    // ---------------------------------------------------------------- 5. FPM Boot / Restore / Isolation & ClassPlan

    @Test
    void fpmRestoreIsolationClassPlanDynamicStatementBoundAndTimestamps(@TempDir Path dir) throws Exception {
        Path parentFile = dir.resolve("parent.php");
        Files.writeString(parentFile, """
                <?php
                class SharedParent {
                    public static int $hits = 0;
                    public static function bump(): int { return ++self::$hits; }
                }
                """);
        Path childFile = dir.resolve("child.php");
        Files.writeString(childFile, """
                <?php
                // Single-class inheriting SharedParent: early-bound when parent is already declared, statement-bound otherwise
                class DynamicChild extends SharedParent {
                    public static int $own = 10;
                    public function tag(): string { return 'child:' . self::bump() . ':' . (++self::$own); }
                }
                """);
        Path multiFile = dir.resolve("multi.php");
        Files.writeString(multiFile, """
                <?php
                interface IfaceA { public function ok(): string; }
                trait TraitA { public function ok(): string { return 'trait-ok'; } }
                class StandalonePlain { public int $v = 1; }
                class MultiImpl extends StandalonePlain implements IfaceA {
                    use TraitA;
                }
                """);
        Path entry = dir.resolve("entry.php");
        Files.writeString(entry, """
                <?php
                $mode = $_GET['mode'] ?? 'parent_first';
                if ($mode === 'parent_first') {
                    require_once __DIR__ . '/parent.php';
                    require_once __DIR__ . '/child.php';
                } else {
                    // Load child BEFORE parent (via autoloader) -> exercises dynamic ClassPlan statementBound switch
                    spl_autoload_register(function (string $cls): void {
                        if ($cls === 'SharedParent') require_once __DIR__ . '/parent.php';
                    });
                    require_once __DIR__ . '/child.php';
                }
                require_once __DIR__ . '/multi.php';
                // Repeated require_once must be a fast no-op
                require_once __DIR__ . '/multi.php';
                $c = new DynamicChild();
                $m = new MultiImpl();
                echo $c->tag(), '|', $m->ok(), '|', $mode;
                """);

        // Test BOTH validateTimestamps=false (realpath cache + FastCompiled) and validateTimestamps=true
        for (boolean validateTimestamps : new boolean[]{false, true}) {
            B1CodeCache cache = B1CodeCache.configured(true, validateTimestamps);
            B1RequestContext seed = new B1RequestContext(new ByteArrayOutputStream());
            B1Snapshot snap = seed.freezePureData();
            seed.shutdown();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            ctx.shareCode(cache);
            ctx.useHttpSapi();
            try {
                String[] modes = {"parent_first", "autoload_parent", "parent_first", "autoload_parent"};
                for (String mode : modes) {
                    out.reset();
                    ctx.restoreFrom(snap);
                    Map<String, String> server = new LinkedHashMap<>();
                    server.put("REQUEST_METHOD", "GET");
                    server.put("QUERY_STRING", "mode=" + mode);
                    ctx.beginHttpRequest(server, System.getenv(), new byte[0], dir.toString());
                    Object res = ctx.runRequest(() -> B1Compiler.runScript(ctx, entry, 7500));
                    try { B1Object.release(ctx, res); }
                    finally { ctx.finishRequest(); }
                    // Static counters MUST reset cleanly to 1 and 11 on every FPM request (zero cross-request leak)
                    assertEquals("child:1:11|trait-ok|" + mode, out.toString(StandardCharsets.UTF_8));
                    assertEquals(0, ctx.liveDestructibleCount());
                    assertEquals(0, ctx.gcRootCount());
                }
            } finally {
                ctx.shutdown();
            }
            assertTrue(cache.hits() > 0, "Expected code cache hits across FPM requests");
        }

        // Verify validateTimestamps=true picks up file edits on disk
        Path editable = dir.resolve("editable.php");
        Files.writeString(editable, "<?php echo 'v1';");
        B1CodeCache tsCache = B1CodeCache.configured(true, true);
        assertEquals("v1", runToEnd(editable, tsCache));
        Files.writeString(editable, "<?php echo 'v2-longer';");
        assertEquals("v2-longer", runToEnd(editable, tsCache));
    }

    @Test
    void httpServerFpmAndWorkerModesServeConcurrentlyWithCleanShutdown(@TempDir Path dir) throws Exception {
        Path docroot = dir.resolve("public");
        Files.createDirectories(docroot);
        Files.writeString(docroot.resolve("helper.php"), """
                <?php
                class HelperBox {
                    public static int $n = 0;
                    public function format(string $s): string {
                        self::$n++;
                        return preg_replace('/[^a-z0-9]/i', '_', strtolower($s)) . ':' . self::$n;
                    }
                }
                """);
        Files.writeString(docroot.resolve("index.php"), """
                <?php
                require_once __DIR__ . '/helper.php';
                $box = new HelperBox();
                echo $box->format($_GET['q'] ?? 'empty');
                """);
        Files.writeString(docroot.resolve("worker.php"), """
                <?php
                require_once __DIR__ . '/helper.php';
                $box = new HelperBox();
                return function () use ($box): void {
                    echo $box->format($_GET['q'] ?? 'empty');
                };
                """);

        HttpClient client = HttpClient.newHttpClient();

        // FPM mode: 4 workers, concurrent requests, static counter resets per request
        B1HttpMain.Config fpmCfg = B1HttpMain.Config.parse(new String[]{
                "--docroot=" + docroot, "--host=127.0.0.1", "--port=0", "--threads=4", "--mode=fpm"
        });
        B1HttpMain.Summary fpmSummary;
        B1HttpMain fpmServer = B1HttpMain.start(fpmCfg);
        try {
            int port = fpmServer.port();
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Future<String>> futures = new ArrayList<>();
                for (int i = 0; i < 16; i++) {
                    int idx = i;
                    futures.add(pool.submit(() -> {
                        HttpRequest req = HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + port + "/index.php?q=Req-" + idx)).GET().build();
                        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                        assertEquals(200, resp.statusCode());
                        return resp.body();
                    }));
                }
                for (int i = 0; i < 16; i++) {
                    assertEquals("req_" + i + ":1", futures.get(i).get());
                }
            } finally {
                pool.shutdownNow();
            }
        } finally {
            fpmSummary = fpmServer.close();
        }
        assertTrue(fpmSummary.clean(), "FPM summary not clean: " + fpmSummary);
        assertEquals(16, fpmSummary.requests());

        // Worker mode: 4 workers sharing server PcreCore.Patterns
        B1HttpMain.Config workerCfg = B1HttpMain.Config.parse(new String[]{
                "--docroot=" + docroot, "--host=127.0.0.1", "--port=0", "--threads=4",
                "--mode=worker", "--worker-script=" + docroot.resolve("worker.php")
        });
        B1HttpMain.Summary workerSummary;
        B1HttpMain workerServer = B1HttpMain.start(workerCfg);
        try {
            int port = workerServer.port();
            for (int i = 0; i < 12; i++) {
                HttpRequest req = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/?q=Work-" + i)).GET().build();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, resp.statusCode());
                assertTrue(resp.body().startsWith("work_" + i + ":"), "Unexpected worker body: " + resp.body());
            }
        } finally {
            workerSummary = workerServer.close();
        }
        assertTrue(workerSummary.clean(), "Worker summary not clean: " + workerSummary);
        assertEquals(12, workerSummary.requests());
    }

    @Test
    void exactLongBitwiseHonorsDeferredLeftEvaluationOrder(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("deferred_bitwise.php");
        Files.writeString(script, """
                <?php
                function f1(): int { $x = 1; return $x & (int) ($x = 2); }
                function f2(): int { $x = 1; return $x | (int) ($x = 4); }
                function f3(): int { $x = 1; return $x ^ (int) ($x = 3); }
                function f4(): int { $x = 1; return $x & count([$x = 2]); }
                echo f1(), ',', f2(), ',', f3(), ',', f4(), "\\n";
                """);
        assertEquals("2,4,0,0\n", runToEnd(script, new B1CodeCache()));
    }
}
