package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Array;
import pl.codeloom.php.b1.runtime.B1Bytes;
import pl.codeloom.php.b1.runtime.B1MethodSite;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1PropSite;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.core.StringCore;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.reflect.Field;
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
 * W5-6: Systemic CPU & anti-bloat pass tests covering:
 * 1. Small-hash linear B1Array mode (size <= 6, promotion past 6, freeze, COW, unset, sort)
 * 2. Zero-alloc StringCore.span (strspn/strcspn) + binary-safe B1Bytes (string) cast + implode fast path
 * 3. Data-only 24-byte ConstantDynamic PICs (B1MethodSite, B1PropSite) across parents/traits/shadowing/__call/
 *    Closure::bindTo/hooks/readonly/concurrent workers sharing B1CodeCache
 * 4. Slim B1Frame metadata + boxLong-free int key operations + frame-caller->fast-callee bound() path
 * 5. B1FileSystem stat() numeric attributes without POSIX NSS lookups
 */
class W5SixCpuPassTest {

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

    // ---------------------------------------------------------------- 1. Small-hash B1Array

    @Test
    void smallHashArrayStaysUnindexedUpToSixAndPromotesAtSeven() throws Exception {
        Field tableField = B1Array.class.getDeclaredField("table");
        Field hashesField = B1Array.class.getDeclaredField("hashes");
        tableField.setAccessible(true);
        hashesField.setAccessible(true);

        B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Array a = new B1Array(2);
        for (int i = 1; i <= 6; i++) {
            a.put(ctx, B1Bytes.ofUtf8("k" + i), (long) (i * 10));
            assertEquals((long) (i * 10), a.get(B1Bytes.ofUtf8("k" + i)));
            assertNull(tableField.get(a), "table should stay null at size " + i);
            assertNull(hashesField.get(a), "hashes should stay null at size " + i);
        }
        // Overwrite existing key at size 6 stays unindexed
        a.put(ctx, B1Bytes.ofUtf8("k3"), 333L);
        assertEquals(333L, a.get(B1Bytes.ofUtf8("k3")));
        assertNull(tableField.get(a));

        // Frozen small-hash array stays unindexed and read-only safe
        B1Array frozenCopy = new B1Array(2);
        frozenCopy.put(ctx, B1Bytes.ofUtf8("a"), 1L);
        frozenCopy.put(ctx, B1Bytes.ofUtf8("b"), 2L);
        frozenCopy.freeze();
        assertNull(tableField.get(frozenCopy));
        assertEquals(1L, frozenCopy.get(B1Bytes.ofUtf8("a")));
        assertEquals(2L, frozenCopy.get(B1Bytes.ofUtf8("b")));
        assertNull(frozenCopy.get(B1Bytes.ofUtf8("missing")));

        // Inserting 7th key promotes cleanly to hash table
        a.put(ctx, B1Bytes.ofUtf8("k7"), 70L);
        assertNotNull(tableField.get(a), "table should be built at size 7");
        assertNotNull(hashesField.get(a), "hashes should be built at size 7");
        for (int i = 1; i <= 7; i++) {
            long expected = i == 3 ? 333L : i * 10L;
            assertEquals(expected, a.get(B1Bytes.ofUtf8("k" + i)));
        }
        B1Object.release(ctx, a);
        ctx.shutdown();
    }

    @Test
    void smallHashArrayPhpSemanticsCowUnsetSortAndPromotion(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("small_hash.php");
        Files.writeString(script, """
                <?php
                // Small associative array <= 6 keys: order, overwrite, unset, COW, foreach
                $a = ['function' => 'cb', 'accepted_args' => 2];
                $b = $a;
                $b['accepted_args'] = 3;
                $b['extra'] = 'x';
                echo $a['accepted_args'], '|', $b['accepted_args'], '|', count($a), '|', count($b), "\\n";

                // Numeric-string canonical keys + negative int keys in small-hash mode
                $m = ['0' => 'z', '-2' => 'neg', 'foo' => 'bar', '42' => 'ans'];
                echo $m[0], '|', $m[-2], '|', $m['foo'], '|', $m[42], '|', (isset($m['missing']) ? 'y' : 'n'), "\\n";

                // Packed -> small-hash via unset middle element, then promote past 6
                $list = [10, 20, 30];
                unset($list[0]);
                echo implode(',', array_keys($list)), '|', implode(',', $list), "\\n";
                for ($i = 0; $i < 8; $i++) {
                    $list["k$i"] = $i * 100;
                }
                echo count($list), '|', $list[1], '|', $list['k0'], '|', $list['k7'], "\\n";

                // Unset from small-hash, ksort, asort, array_unshift
                $s = ['c' => 3, 'a' => 1, 'b' => 2, 'd' => 4];
                unset($s['b']);
                ksort($s);
                echo implode(',', array_keys($s)), ':', implode(',', $s), "\\n";
                array_unshift($s, 99);
                echo implode(',', array_keys($s)), ':', implode(',', $s), "\\n";

                // Frozen define() constant small-hash array
                define('SMALL_CFG', ['host' => 'localhost', 'port' => 3306, 'db' => 'wp']);
                echo SMALL_CFG['host'], ':', SMALL_CFG['port'], ':', SMALL_CFG['db'], "\\n";
                """);
        String expected = """
                2|3|2|3
                z|neg|bar|ans|n
                1,2|20,30
                10|20|0|700
                a,c,d:1,3,4
                0,a,c,d:99,1,3,4
                localhost:3306:wp
                """;
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runToEnd(script, cache));
        assertEquals(expected, runToEnd(script, cache));
    }

    // ---------------------------------------------------------------- 2. Zero-alloc StringCore.span + B1Bytes (string) cast + implode

    @Test
    void zeroAllocStringSpanAllMaskSizesAndHighBytes(@TempDir Path dir) throws Exception {
        // Direct Java boundary tests for StringCore.span
        byte[] subject = new byte[]{'a', 'b', 'c', (byte) 0x80, (byte) 0xBF, (byte) 0xC0, (byte) 0xFF, 'z'};
        assertEquals(0L, StringCore.span(subject, new byte[0], 0, null, true));
        assertEquals(8L, StringCore.span(subject, new byte[0], 0, null, false));
        assertEquals(1L, StringCore.span(subject, new byte[]{'a'}, 0, null, true));
        assertEquals(7L, StringCore.span(subject, new byte[]{'z'}, 0, null, false));
        assertEquals(2L, StringCore.span(subject, new byte[]{'a', 'b'}, 0, null, true));
        assertEquals(3L, StringCore.span(subject, new byte[]{(byte) 0x80, (byte) 0xFF}, 0, null, false));
        assertEquals(4L, StringCore.span(subject, new byte[]{(byte) 0x80, (byte) 0xBF, (byte) 0xC0, (byte) 0xFF}, 3, null, true));
        assertEquals(2L, StringCore.span(subject, new byte[]{(byte) 0x80, (byte) 0xBF, (byte) 0xC0, (byte) 0xFF}, 3, 2L, true));
        assertEquals(4L, StringCore.span(subject, new byte[]{(byte) 0x80, (byte) 0xBF, (byte) 0xC0, (byte) 0xFF}, -5, -1L, true));
        assertEquals(5L, StringCore.span(subject, new byte[]{(byte) 0x80, (byte) 0xBF, (byte) 0xC0, (byte) 0xFF, 'z'}, 3, Long.MAX_VALUE, true));
        assertEquals(0L, StringCore.span(subject, new byte[]{'a', 'b', 'c'}, 100, null, true));
        assertEquals(0L, StringCore.span(subject, new byte[]{'a', 'b', 'c'}, 0, 0L, true));

        // Full PHP strspn/strcspn + binary-safe (string) cast + implode
        Path script = dir.resolve("span_and_cast.php");
        Files.writeString(script, """
                <?php
                $html = "   <div data-x=\\"hello — world\\">\\x80\\xFF\\x00\\xFE</div>";
                $casted = (string) $html;
                echo ($casted === $html ? 'same' : 'diff'), '|', strlen($casted), '|', bin2hex(substr($casted, -10, 4)), "\\n";
                echo strspn($casted, " \\t\\r\\n"), '|', strcspn($casted, "<", 3), '|', strcspn($casted, "\\r\\n\\f\\t />=\\"'", 4), "\\n";
                echo strspn("\\x00\\x7F\\x80\\xC0\\xFF!", "\\x00\\x7F\\x80\\xC0\\xFF"), '|', strcspn("abc\\xFFdef", "\\xFE\\xFF"), "\\n";
                echo (string) null, '|', (string) true, '|', (string) false, '|', (string) 42, '|', (string) -7, "\\n";
                echo implode(',', []), '|', implode(',', ['only']), '|', implode(':', ['a', 'b', 'c']), '|', implode('-', ['x', 2, true]), "\\n";
                """);
        String expected = """
                same|43|80ff00fe
                3|0|3
                5|3
                |1||42|-7
                |only|a:b:c|x-2-1
                """;
        assertEquals(expected, runToEnd(script, new B1CodeCache()));
    }

    @Test
    void stringCastReturnsB1BytesNotJavaString(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("cast_type.php");
        Files.writeString(script, """
                <?php
                function cast_it($v) { return (string) $v; }
                return cast_it("hello — utf8");
                """);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        Object res = B1Compiler.runScript(ctx, script, 7500);
        assertInstanceOf(B1Bytes.class, res, "(string) cast must return B1Bytes, not java.lang.String");
        assertEquals("hello — utf8", res.toString());
        B1Object.release(ctx, res);
        ctx.shutdown();
    }

    // ---------------------------------------------------------------- 3. ConstantDynamic PICs (Method + Property)

    @Test
    void emittedBytecodeUsesCondySitesAndZeroInvokedynamic() {
        IrUnit unit = PhpIrLowerer.lowerB1File("pic_check.php", """
                <?php
                class Base { protected int $n = 0; }
                class Sub extends Base {
                    public function step($other) {
                        ++$this->n;
                        $this->n = $this->n + $other->val;
                        return $other->compute($this->n);
                    }
                }
                """.getBytes(StandardCharsets.UTF_8), name -> false, name -> false);
        IrUnit.IrFunction step = unit.functions().stream().filter(f -> f.name().equals("step")).findFirst().orElseThrow();
        byte[] bytes = B1ClassFileEmitter.measured(B1CfgLowerer.lower(step), 7500).bytes();
        B1Lint.requireClean(bytes, B1Lint.Kind.EMITTED);

        ClassModel model = ClassFile.of().parse(bytes);
        boolean sawPropSite = false, sawMethodSite = false;
        for (var entry : model.constantPool()) {
            if (entry instanceof ConstantDynamicEntry cd) {
                String desc = cd.type().stringValue();
                if (desc.equals(B1PropSite.class.descriptorString())) sawPropSite = true;
                if (desc.equals(B1MethodSite.class.descriptorString())) sawMethodSite = true;
            }
        }
        assertTrue(sawPropSite, "expected B1PropSite ConstantDynamic");
        assertTrue(sawMethodSite, "expected B1MethodSite ConstantDynamic");
        for (MethodModel m : model.methods()) {
            m.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    assertFalse(el instanceof InvokeDynamicInstruction, "B1-02 forbids invokedynamic");
                }
            });
        }
    }

    @Test
    void propertyAndMethodPicsInheritanceTraitsShadowingMagicBindToHooks(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("pics_semantics.php");
        Files.writeString(script, """
                <?php
                trait CounterTrait {
                    protected int $nesting = 0;
                    public array $items = [];
                    public function pushItem($k, $v) {
                        ++$this->nesting;
                        $this->items[$k] = $v;
                        $cur = $this->nesting;
                        --$this->nesting;
                        return $cur;
                    }
                    public function dropItem($k) { unset($this->items[$k]); }
                    public function stepInner($k) { return next($this->items[$k]); }
                }

                class Base {
                    private string $secret = 'base-priv';
                    protected string $shared = 'base-prot';
                    private function hidden(): string { return 'base-hidden'; }
                    public function readBaseSecret(): string { return $this->secret; }
                    public function callBaseHidden(): string { return $this->hidden(); }
                }

                class Child extends Base {
                    use CounterTrait;
                    public string $secret = 'child-pub';
                    public function hidden(): string { return 'child-pub-hidden'; }
                    public function readChildSecret(): string { return $this->secret . '/' . $this->shared; }
                }

                // Polymorphic/megamorphic method & property sites (4 distinct classes)
                class A { public int $v = 1; public function tag(): string { return 'A'; } }
                class B { public int $v = 2; public function tag(): string { return 'B'; } }
                class C { public int $v = 3; public function tag(): string { return 'C'; } }
                class D { public int $v = 4; public function tag(): string { return 'D'; } }
                function readAndTag($o) { return $o->tag() . ':' . $o->v . ':' . (isset($o->v) ? 1 : 0); }

                $ch = new Child();
                echo $ch->readBaseSecret(), '|', $ch->readChildSecret(), '|', $ch->callBaseHidden(), '|', $ch->hidden(), "\\n";
                echo $ch->pushItem(0, [10, 20, 30]), '|', $ch->stepInner(0), '|';
                ksort($ch->items);
                echo $ch->stepInner(0), '|';
                $ch->dropItem(0);
                echo count($ch->items), "\\n";

                $out = [];
                foreach ([new A(), new B(), new C(), new D(), new A(), new B()] as $x) $out[] = readAndTag($x);
                echo implode(',', $out), "\\n";

                // __call with and without ancestor private method of same name
                class MagicNoAnc {
                    public function __call($m, $a) { return "magic:$m:" . implode(',', $a); }
                }
                class AncPriv {
                    private function tricky($x) { return "anc-priv:$x"; }
                    public function callFromAnc($obj, $x) { return $obj->tricky($x); }
                }
                class ChildMagic extends AncPriv {
                    public function __call($m, $a) { return "child-magic:$m:" . $a[0]; }
                }
                $mn = new MagicNoAnc();
                $cm = new ChildMagic();
                echo $mn->where('a', 'b'), '|', $cm->tricky('out'), '|', $cm->callFromAnc($cm, 'in'), "\\n";

                // Closure::bindTo scope transition on same property/method site
                class Vault {
                    private string $pin = '9999';
                    private function open(): string { return 'opened'; }
                }
                $v = new Vault();
                $reader = function ($o) { return $o->pin . '/' . $o->open(); };
                $ok = $reader->bindTo(null, Vault::class);
                echo $ok($v), '|';
                $bad = $reader->bindTo(null, A::class);
                try {
                    echo $bad($v);
                } catch (Error $e) {
                    echo 'blocked';
                }
                echo "\\n";

                // Hooked + readonly + unset properties must never be bypassed by PIC
                class Hooked {
                    public int $backing = 5;
                    public int $doubled {
                        get => $this->backing * 2;
                        set { $this->backing = $value; }
                    }
                    public readonly int $ro;
                    public int $typed;
                    public function __construct() { $this->ro = 7; }
                }
                $h = new Hooked();
                echo $h->doubled, '|';
                $h->doubled = 11;
                echo $h->doubled, '|', $h->ro, '|';
                try { $h->ro = 8; echo 'fail'; } catch (Error $e) { echo 'ro-err'; }
                echo '|';
                try { echo $h->typed; echo 'fail'; } catch (Error $e) { echo 'uninit-err'; }
                echo '|';
                $h->typed = 42;
                echo $h->typed, "\\n";
                """);
        String expected = """
                base-priv|child-pub/base-prot|base-hidden|child-pub-hidden
                1|20|30|0
                A:1:1,B:2:1,C:3:1,D:4:1,A:1:1,B:2:1
                magic:where:a,b|child-magic:tricky:out|anc-priv:in
                9999/opened|blocked
                10|22|7|ro-err|uninit-err|42
                """;
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runToEnd(script, cache));
        assertEquals(expected, runToEnd(script, cache));
    }

    @Test
    void condyPicsThreadSafeAcrossConcurrentWorkersWithConditionalClasses(@TempDir Path dir) throws Exception {
        Path sharedLib = dir.resolve("shared_caller.php");
        Files.writeString(sharedLib, """
                <?php
                function drive($obj) {
                    $a = $obj->x;
                    $obj->x = $a + 1;
                    return $obj->describe() . ':' . $obj->x . ':' . $obj->dynCall('ok');
                }
                """);
        Path variantOne = dir.resolve("worker_one.php");
        Files.writeString(variantOne, """
                <?php
                require_once __DIR__ . '/shared_caller.php';
                class Item {
                    public int $x = 10;
                    public string $y = 'one';
                    public function describe(): string { return 'V1-' . $this->y; }
                    public function __call($m, $a) { return 'M1:' . $m . ':' . $a[0]; }
                }
                $o = new Item();
                echo drive($o), '|', drive($o), "\\n";
                """);
        Path variantTwo = dir.resolve("worker_two.php");
        Files.writeString(variantTwo, """
                <?php
                require_once __DIR__ . '/shared_caller.php';
                class Item {
                    public string $pad = 'shifted-slot';
                    public int $x = 100;
                    public function describe(): string { return 'V2-' . $this->pad; }
                    public function __call($m, $a) { return 'M2:' . $m . ':' . $a[0]; }
                }
                $o = new Item();
                echo drive($o), '|', drive($o), "\\n";
                """);
        String expectOne = "V1-one:11:M1:dynCall:ok|V1-one:12:M1:dynCall:ok\n";
        String expectTwo = "V2-shifted-slot:101:M2:dynCall:ok|V2-shifted-slot:102:M2:dynCall:ok\n";

        B1CodeCache shared = new B1CodeCache();
        int workers = 8, rounds = 8;
        CyclicBarrier start = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                int id = w;
                futures.add(pool.submit(() -> {
                    start.await();
                    List<String> res = new ArrayList<>(rounds);
                    for (int r = 0; r < rounds; r++) {
                        Path p = ((id + r) % 2 == 0) ? variantOne : variantTwo;
                        res.add(runToEnd(p, shared));
                    }
                    return res;
                }));
            }
            for (int w = 0; w < workers; w++) {
                List<String> res = futures.get(w).get();
                for (int r = 0; r < rounds; r++) {
                    String expected = ((w + r) % 2 == 0) ? expectOne : expectTwo;
                    assertEquals(expected, res.get(r), "worker " + w + " round " + r);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- 4. Slim B1Frame + boxLong-free int key ops

    @Test
    void slimFrameTracesStrictTypesFrameToFastBoundAndBoxLongFreeArrayOps(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("slim_frame_and_arrays.php");
        Files.writeString(script, """
                <?php
                declare(strict_types=1);
                trait TraceTrait {
                    public function fromTrait($x): array {
                        return debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS, 2);
                    }
                }
                class Tracer {
                    use TraceTrait;
                }
                $tr = new Tracer();
                $bt = $tr->fromTrait('arg');
                echo $bt[0]['class'], $bt[0]['type'], $bt[0]['function'], '|', basename($bt[0]['file']), "\\n";

                // Frame-mode caller (extract) calling fast callee (exercises cold bound() path + outgoing temp cleanup)
                class Dtor {
                    public function __construct(public string $n) {}
                    public function __destruct() { echo "dtor:{$this->n},"; }
                }
                function fast0() { return 'f0'; }
                function fast1($a) { return $a->n; }
                function fast2($a, $b) { return $a->n . '+' . $b->n; }
                function frameCaller() {
                    extract(['k' => 'v']);
                    echo fast0(), '|', fast1(new Dtor('x')), '|', fast2(new Dtor('y'), new Dtor('z')), "\\n";
                }
                frameCaller();

                // strict_types enforced via callee metadata
                function needInt(int $n): int { return $n + 1; }
                try { needInt("5"); echo "fail"; } catch (TypeError $e) { echo "strict-ok\\n"; }

                // boxLong-free packed array comparisons, array_diff*, array_unique, array_is_list, array_keys
                $p1 = [10, 20, 30, 40];
                $p2 = [10, 20, 30, 40];
                $p3 = [10, 20, 99, 40];
                $h1 = ['0' => 10, 1 => 20, 2 => 30, 3 => 40];
                echo ($p1 === $p2 ? 'T' : 'F'), ($p1 === $p3 ? 'T' : 'F'), ($p1 === $h1 ? 'T' : 'F'),
                     ($p1 == $p2 ? 'T' : 'F'), ($p1 <=> $p3), "\\n";
                echo implode(',', array_diff(['a', 'b', 'c', 'd'], ['b', 'd'])), '|',
                     implode(',', array_diff_key([10, 20, 30], [1 => 99])), '|',
                     implode(',', array_diff_assoc(['x', 'y', 'z'], ['x', 'Y', 'z'])), "\\n";
                echo implode(',', array_unique(['a', 'b', 'a', 'c', 'b'])), '|',
                     (array_is_list($p1) ? '1' : '0'), '|',
                     implode(',', array_keys($p1)), "\\n";
                """);
        String expected = """
                Tracer->fromTrait|slim_frame_and_arrays.php
                f0|dtor:x,x|dtor:y,dtor:z,y+z
                strict-ok
                TFT T-1
                a,c|10,30|y
                a,b,c|1|0,1,2,3
                """.replace("TFT T-1", "TFTT-1");
        assertEquals(expected, runToEnd(script, new B1CodeCache()));
    }

    // ---------------------------------------------------------------- 5. B1FileSystem stat() without NSS regression

    @Test
    void fileSystemStatReturnsAllNumericAndNamedKeys(@TempDir Path dir) throws Exception {
        Path sample = dir.resolve("probe.txt");
        Files.writeString(sample, "hello world");
        Path script = dir.resolve("stat_test.php");
        Files.writeString(script, "<?php\n"
                + "$st = stat(" + phpString(sample.toAbsolutePath().toString()) + ");\n"
                + "echo is_array($st) ? 'arr' : 'no', '|', $st['size'], '|', $st[7], '|', "
                + "(is_int($st['uid']) && is_int($st['gid']) && is_int($st['mtime']) && $st['mtime'] > 0 ? 'ok' : 'bad'), \"\\n\";\n");
        assertEquals("arr|11|11|ok\n", runToEnd(script, null));
    }

    private static String phpString(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }
}
