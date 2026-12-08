package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1ConstSite;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.b1.runtime.B1StaticSite;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.invoke.MethodHandles;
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
 * Targeted unit tests for exp004 (M2): data-only ConstantDynamic write-once PICs for statically named static method
 * calls ({@link B1StaticSite}) and class constant reads ({@link B1ConstSite}), pooled in {@link B1LiteralBlob} under
 * B1-09 (CP &lt;= 2,000), plus cached {@code ClassDef.nameBytes()} and cached {@code B1MagicCall} reuse for
 * {@code __callStatic}.
 */
class Exp004StaticConstSiteTest {

    private static String runToEnd(Path script, B1CodeCache cache) {
        return runToEnd(script, cache, 7500);
    }

    private static String runToEnd(Path script, B1CodeCache cache, int budget) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        if (cache != null) ctx.shareCode(cache);
        Object result = B1Compiler.runScript(ctx, script, budget);
        B1Object.release(ctx, result);
        ctx.shutdown();
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount(), "D17: live destructibles after shutdown");
        assertEquals(0, ctx.gcRootCount(), "D17: gc roots after shutdown");
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void emittedBytecodeUsesCondySitesZeroIndyAndPoolsUnderB109(@TempDir Path dir) throws Exception {
        // 1. Small function: individual B1StaticSite and B1ConstSite ConstantDynamic entries, zero invokedynamic
        IrUnit small = PhpIrLowerer.lowerB1File("exp004_small.php", """
                <?php
                class Svc {
                    public const VER = '1.0';
                    public static function ping(int $n): int { return $n + 1; }
                }
                function use_sites(int $x): string {
                    return Svc::VER . ':' . Svc::ping($x) . ':' . Svc::ping($x + 1);
                }
                """.getBytes(StandardCharsets.UTF_8), name -> false, name -> false);
        IrUnit.IrFunction useSites = small.functions().stream()
                .filter(f -> f.name().equals("use_sites")).findFirst().orElseThrow();
        byte[] smallBytes = B1ClassFileEmitter.measured(B1CfgLowerer.lower(useSites), 7500).bytes();
        B1Lint.requireClean(smallBytes, B1Lint.Kind.EMITTED);

        ClassModel model = ClassFile.of().parse(smallBytes);
        boolean sawStaticSite = false, sawConstSite = false;
        int staticSiteCondyCount = 0;
        for (var entry : model.constantPool()) {
            if (entry instanceof ConstantDynamicEntry cd) {
                String desc = cd.type().stringValue();
                if (desc.equals(B1StaticSite.class.descriptorString())) {
                    sawStaticSite = true;
                    staticSiteCondyCount++;
                }
                if (desc.equals(B1ConstSite.class.descriptorString())) sawConstSite = true;
            }
        }
        assertTrue(sawStaticSite, "expected B1StaticSite ConstantDynamic");
        assertTrue(sawConstSite, "expected B1ConstSite ConstantDynamic");
        assertEquals(1, staticSiteCondyCount, "repeated Svc::ping() calls in same function should share one B1StaticSite");
        for (MethodModel m : model.methods()) {
            m.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    assertFalse(el instanceof InvokeDynamicInstruction, "B1-02 forbids invokedynamic");
                }
            });
        }

        // Verify no mutable miss counter fields (false-sharing guard)
        for (Field f : B1StaticSite.class.getDeclaredFields()) {
            assertNotEquals("misses", f.getName());
        }
        for (Field f : B1ConstSite.class.getDeclaredFields()) {
            assertNotEquals("misses", f.getName());
        }

        // 2. Large function with 260 distinct static calls + 260 distinct constants: must pool under B1-09 (CP <= 2000)
        StringBuilder big = new StringBuilder("<?php\nclass BigBag {\n");
        for (int i = 0; i < 260; i++) {
            big.append("    public const C").append(i).append(" = ").append(i).append(";\n");
            big.append("    public static function m").append(i).append("(): int { return ").append(i).append("; }\n");
        }
        big.append("}\nfunction big_consumer(): int {\n    $s = 0;\n");
        for (int i = 0; i < 260; i++) {
            big.append("    $s += BigBag::C").append(i).append(" + BigBag::m").append(i).append("();\n");
        }
        big.append("    return $s;\n}\necho big_consumer(), \"\\n\";\n");

        IrUnit bigUnit = PhpIrLowerer.lowerB1File("exp004_big.php", big.toString().getBytes(StandardCharsets.UTF_8),
                name -> false, name -> false);
        IrUnit.IrFunction bigConsumer = bigUnit.functions().stream()
                .filter(f -> f.name().equals("big_consumer")).findFirst().orElseThrow();
        B1ClassFileEmitter.Emission em = B1ClassFileEmitter.measured(B1CfgLowerer.lower(bigConsumer), 7500);
        B1Lint.requireClean(em.bytes(), B1Lint.Kind.EMITTED);
        ClassModel bigModel = ClassFile.of().parse(em.bytes());
        assertTrue(bigModel.constantPool().size() <= 2000,
                "B1-09: pooled CP must be <= 2000, got " + bigModel.constantPool().size());
        boolean sawPooledStatic = false, sawPooledConst = false;
        for (var entry : bigModel.constantPool()) {
            if (entry instanceof ConstantDynamicEntry cd) {
                String desc = cd.type().stringValue();
                if (desc.equals(B1StaticSite.class.arrayType().descriptorString())) sawPooledStatic = true;
                if (desc.equals(B1ConstSite.class.arrayType().descriptorString())) sawPooledConst = true;
            }
        }
        assertTrue(sawPooledStatic, "expected pooled B1StaticSite[] ConstantDynamic");
        assertTrue(sawPooledConst, "expected pooled B1ConstSite[] ConstantDynamic");

        // Also run the pooled script end-to-end and verify exact arithmetic sum: 2 * sum(0..259) = 2 * 33670 = 67340
        Path script = dir.resolve("exp004_big.php");
        Files.writeString(script, big.toString());
        B1CodeCache cache = new B1CodeCache();
        assertEquals("67340\n", runToEnd(script, cache));
        assertEquals("67340\n", runToEnd(script, cache));
    }

    @Test
    void facadeCallStaticReusesCachedMagicCallAndHandlesDualCallAndCallStatic(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("facades.php");
        Files.writeString(script, """
                <?php
                abstract class BaseFacade {
                    public static array $instances = [];
                    protected static function getFacadeAccessor(): string {
                        throw new RuntimeException('override');
                    }
                    public static function getFacadeRoot(): object {
                        return self::$instances[static::getFacadeAccessor()];
                    }
                    public static function __callStatic(string $method, array $args): mixed {
                        $instance = static::getFacadeRoot();
                        return $instance->$method(...$args);
                    }
                }
                class RouterTarget {
                    public function get(string $uri, string $action): string { return "GET:$uri->$action"; }
                    public function post(string $uri, string $action): string { return "POST:$uri->$action"; }
                    public function named(string $a, string $b): string { return "$a|$b"; }
                }
                class ConfigTarget {
                    public function get(string $key, string $default = 'def'): string { return "CFG:$key=$default"; }
                }
                class Route extends BaseFacade {
                    protected static function getFacadeAccessor(): string { return 'router'; }
                }
                class Config extends BaseFacade {
                    protected static function getFacadeAccessor(): string { return 'config'; }
                }

                // Class with BOTH __call and __callStatic plus a private static method
                class DualMagic {
                    private static function secret(): string { return 'real-secret'; }
                    public function __call(string $m, array $a): string {
                        return "inst:$m:" . implode(',', $a);
                    }
                    public static function __callStatic(string $m, array $a): string {
                        return "stat:$m:" . implode(',', $a);
                    }
                    public function callFromInstance(): string {
                        return self::missing('x') . '|' . DualMagic::missing('y') . '|' . self::secret();
                    }
                    public static function callFromStatic(): string {
                        return self::missing('z') . '|' . self::secret();
                    }
                }
                class Unrelated {
                    public function callDual(): string {
                        // $this is Unrelated (NOT isA DualMagic): must dispatch to __callStatic, NOT __call!
                        return DualMagic::missing('u') . '|' . DualMagic::secret('p');
                    }
                }

                BaseFacade::$instances['router'] = new RouterTarget();
                BaseFacade::$instances['config'] = new ConfigTarget();

                $out = [];
                for ($i = 0; $i < 3; $i++) {
                    $out[] = Route::get('/chirps', 'index');
                    $out[] = Route::POST('/chirps', 'store'); // exact case passed to __callStatic
                    $out[] = Config::get('app.name', 'Laravel');
                    $out[] = Route::named(b: 'B', a: 'A');
                }
                $dm = new DualMagic();
                $unrel = new Unrelated();
                echo $out[0], '|', $out[1], '|', $out[2], '|', $out[3], "\\n";
                echo $out[8], '|', $out[9], '|', $out[10], '|', $out[11], "\\n";
                echo DualMagic::missing('g'), '|', DualMagic::secret('priv'), "\\n";
                echo $dm->callFromInstance(), "\\n";
                echo DualMagic::callFromStatic(), "\\n";
                echo $unrel->callDual(), "\\n";
                """);
        String expected = """
                GET:/chirps->index|POST:/chirps->store|CFG:app.name=Laravel|A|B
                GET:/chirps->index|POST:/chirps->store|CFG:app.name=Laravel|A|B
                stat:missing:g|stat:secret:priv
                inst:missing:x|inst:missing:y|real-secret
                stat:missing:z|real-secret
                stat:missing:u|stat:secret:p
                """;
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runToEnd(script, cache));
        assertEquals(expected, runToEnd(script, cache));

        // Direct API check: B1StaticSite returns the EXACT SAME cached B1MagicCall instance on warm hits
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        B1Object.release(ctx, B1Compiler.runScript(ctx, script, 7500));
        B1StaticSite site = B1StaticSite.bootstrap(MethodHandles.lookup(), "s0", B1StaticSite.class,
                "Route", "get", ctx.symbols().of("route"), ctx.symbols().of("get"));
        B1Callable first = site.resolve(ctx, null);
        B1Callable second = site.resolve(ctx, null);
        assertSame(first, second, "warm B1StaticSite hit must reuse the exact cached B1MagicCall instance");
        ctx.shutdown();
    }

    @Test
    void lateStaticBindingSelfParentStaticTraitsClosuresAndDynamicClass(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("lsb.php");
        Files.writeString(script, """
                <?php
                trait RelTrait {
                    public static function traitSelf(): string { return self::class . ':' . self::tag(); }
                    public static function traitParent(): string { return parent::class . ':' . parent::tag(); }
                    public static function traitStatic(): string { return static::class . ':' . static::tag(); }
                }
                class A {
                    public const KIND = 'A';
                    public static function tag(): string { return 'tagA'; }
                    public static function who(): string { return static::class . '/' . static::KIND; }
                    public static function fwdSelf(): string { return self::who(); }
                    public static function fwdStatic(): string { return static::who(); }
                    public static function resetExplicit(): string { return A::who(); }
                    public function inst(): string { return 'inst:' . get_class($this) . ':' . static::class; }
                }
                class B extends A {
                    use RelTrait;
                    public const KIND = 'B';
                    public static function tag(): string { return 'tagB'; }
                    public static function who(): string { return 'B:' . static::class . '/' . static::KIND; }
                    public static function fwdParent(): string { return parent::who(); }
                    public function callParentInst(): string { return parent::inst(); }
                }
                class C extends B {
                    public const KIND = 'C';
                    public static function tag(): string { return 'tagC'; }
                }
                class D extends A {
                    use RelTrait;
                    public const KIND = 'D';
                    public static function tag(): string { return 'tagD'; }
                }

                // Dynamic $cls::method() and $cls::CONST with string, leading backslash, object, and 'self'
                function dyn_call($cls): string { return $cls::who() . '|' . $cls::KIND; }

                $c = new C();
                $closure = function (): string { return self::class . ':' . self::KIND . ':' . self::tag(); };
                $boundB = Closure::bind($closure, null, B::class);
                $boundC = Closure::bind($closure, null, C::class);

                // Warm repeated calls across all LSB variants
                for ($i = 0; $i < 3; $i++) {
                    $line1 = C::fwdSelf() . '|' . C::fwdStatic() . '|' . C::fwdParent() . '|' . C::resetExplicit();
                    $line2 = B::traitSelf() . '|' . B::traitParent() . '|' . C::traitStatic() . '|' . D::traitSelf();
                    $line3 = $c->callParentInst() . '|' . $c::class;
                    $line4 = dyn_call('C') . '|' . dyn_call('\\B') . '|' . dyn_call($c);
                    $line5 = $boundB() . '|' . $boundC();
                }

                // Error cases: non-static called statically without $this, static::class in global scope
                $errs = [];
                try { A::inst(); } catch (Error $e) { $errs[] = 'nonstatic'; }
                $unbound = fn() => static::class;
                try { $unbound(); } catch (Error $e) { $errs[] = 'global_static'; }
                try { (fn() => self::class)(); } catch (Error $e) { $errs[] = 'global_self'; }

                echo "$line1\\n$line2\\n$line3\\n$line4\\n$line5\\n", implode(',', $errs), "\\n";
                """);
        String expected = """
                C/C|B:C/C|C/C|A/A
                B:tagB|A:tagA|C:tagC|D:tagD
                inst:C:C|C
                B:C/C|C|B:B/B|B|B:C/C|C
                B:B:tagB|C:C:tagC
                nonstatic,global_static,global_self
                """;
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runToEnd(script, cache));
        assertEquals(expected, runToEnd(script, cache));
    }

    @Test
    void classConstantsVisibilityTypedDynamicDeprecatedAndEnums(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("constants_and_enums.php");
        Files.writeString(script, """
                <?php
                enum Suit {
                    case Hearts;
                    #[\\Deprecated('use Clubs')]
                    case Spades;
                }
                enum Status: string {
                    case Draft = 'draft';
                    case Published = 'published';
                    public const DEFAULT_STATUS = self::Draft;
                }

                class ConstBase {
                    public const NULL_VAL = null;
                    public const INT_VAL = 42;
                    public const FLOAT_WIDENED = 7;
                    public const float TYPED_FLOAT = 3;
                    public const int|string TYPED_UNION = 'ok';
                    public const ARR = [1, 'k' => 'v'];
                    public const EXPR = self::INT_VAL + 8;
                    public const DYN_GLOBAL = REQ_SEED * 2;
                    #[\\Deprecated('use INT_VAL')]
                    public const OLD_VAL = 99;
                    protected const PROT = 'base-prot';
                    private const PRIV = 'base-priv';

                    public static function readBase(): string {
                        return self::PRIV . '|' . self::PROT . '|' . static::PROT;
                    }
                }
                class ConstSub extends ConstBase {
                    protected const PROT = 'sub-prot';
                    private const PRIV = 'sub-priv';

                    public static function readSub(): string {
                        return self::PRIV . '|' . parent::PROT . '|' . self::PROT . '|' . ConstBase::PROT;
                    }
                }
                class BadTypedConst {
                    public const int BROKEN = 'not-an-int';
                }

                define('REQ_SEED', $GLOBALS['seed'] ?? 10);

                $deprs = [];
                set_error_handler(function ($no, $msg) use (&$deprs) {
                    $deprs[] = $msg;
                    return true;
                });

                // Warm literal constants (including null, typed float widening, frozen array COW safety)
                $cowOk = true;
                for ($i = 0; $i < 3; $i++) {
                    $a = ConstBase::ARR;
                    $a[] = 'mutated';
                    if (count(ConstBase::ARR) !== 2) $cowOk = false;
                }
                $nullOk = ConstBase::NULL_VAL === null ? 'NULL' : 'NOTNULL';
                $tf = ConstBase::TYPED_FLOAT;
                $tfStr = (is_float($tf) ? 'float:' : 'other:') . $tf;

                // Deprecated constants & DateTimeInterface::RFC7231 & deprecated enum case MUST fire EVERY fetch
                $o1 = ConstBase::OLD_VAL;
                $o2 = ConstBase::OLD_VAL;
                $r1 = DateTimeInterface::RFC7231;
                $r2 = DateTimeInterface::RFC7231;
                $sp1 = Suit::Spades;
                $sp2 = Suit::Spades;

                restore_error_handler();

                // Enum singletons: identical within request
                $h1 = Suit::Hearts;
                $h2 = Suit::Hearts;
                $d1 = Status::Draft;
                $d2 = Status::DEFAULT_STATUS;
                $enumOk = ($h1 === $h2 && $sp1 === $sp2 && $d1 === $d2 && $d1->value === 'draft') ? 'ENUM_OK' : 'ENUM_BAD';

                // Visibility + TypeError checks
                $errs = [];
                try { $x = ConstBase::PROT; } catch (Error $e) { $errs[] = 'prot'; }
                try { $x = ConstBase::PRIV; } catch (Error $e) { $errs[] = 'priv'; }
                try { $x = ConstBase::NOPE; } catch (Error $e) { $errs[] = 'undef'; }
                try { $x = BadTypedConst::BROKEN; } catch (TypeError $e) { $errs[] = 'type'; }

                echo "$nullOk|$tfStr|", ConstBase::TYPED_UNION, '|', ConstBase::EXPR, '|', ConstBase::DYN_GLOBAL,
                     '|', ($cowOk ? 'COW_OK' : 'COW_BAD'), "\\n";
                echo ConstBase::readBase(), '|', ConstSub::readBase(), '|', ConstSub::readSub(), "\\n";
                echo "$o1:$o2|", count($deprs), "|$enumOk|", implode(',', $errs), "\\n";
                """);

        B1CodeCache cache = new B1CodeCache();
        // Run with two different REQ_SEED values across separate requests on the same shared B1CodeCache
        // to prove unevaluated dynamic constants (DYN_GLOBAL) and enum singletons are strictly per-request!
        for (long seed : new long[]{10L, 25L, 42L}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            ctx.shareCode(cache);
            ctx.setGlobal("seed", seed);
            B1Object.release(ctx, B1Compiler.runScript(ctx, script, 7500));
            ctx.shutdown();
            assertEquals(0, ctx.liveDestructibleCount());
            assertEquals(0, ctx.gcRootCount());
            String expected = "NULL|float:3|ok|50|" + (seed * 2) + "|COW_OK\n"
                    + "base-priv|base-prot|base-prot|base-priv|base-prot|sub-prot|sub-priv|base-prot|sub-prot|base-prot\n"
                    + "99:99|6|ENUM_OK|prot,priv,undef,type\n";
            assertEquals(expected, out.toString(StandardCharsets.UTF_8), "seed=" + seed);
        }
    }

    @Test
    void autoloadingRetryAndSnapshotRestoreClearClassSites(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("autoload.php");
        Files.writeString(script, """
                <?php
                $loaded = [];
                spl_autoload_register(function (string $name) use (&$loaded) {
                    $loaded[] = 'L1:' . $name;
                    if ($name === 'AutoA') {
                        eval('class AutoA { public const VAL = "autoA"; public static function ping(): string { return "pongA"; } }');
                    }
                });

                $firstMissing = '';
                try {
                    AutoB::ping();
                } catch (Error $e) {
                    $firstMissing = 'missB';
                }

                spl_autoload_register(function (string $name) use (&$loaded) {
                    $loaded[] = 'L2:' . $name;
                    if ($name === 'AutoB') {
                        eval('class AutoB { public const VAL = "autoB"; public static function ping(): string { return "pongB"; } }');
                    }
                });

                $res = [];
                for ($i = 0; $i < 2; $i++) {
                    $res[] = AutoA::VAL . ':' . AutoA::ping() . ':' . AutoB::VAL . ':' . AutoB::ping();
                }
                echo $firstMissing, '|', $res[0], '|', $res[1], '|', implode(',', $loaded), "\\n";
                """);
        String expected = "missB|autoA:pongA:autoB:pongB|autoA:pongA:autoB:pongB|L1:AutoB,L1:AutoA,L1:AutoB,L2:AutoB\n";

        B1CodeCache cache = new B1CodeCache();
        // Verify repeated runs via B1Snapshot.restoreFrom clear classSites properly so autoloaders run per request
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        B1Snapshot cleanSnap = ctx.freezePureData();
        for (int req = 0; req < 4; req++) {
            out.reset();
            ctx.restoreFrom(cleanSnap);
            assertEquals(0, ctx.liveDestructibleCount(), "before req=" + req);
            assertEquals(0, ctx.gcRootCount(), "before req=" + req);
            B1Object.release(ctx, B1Compiler.runScript(ctx, script, 7500));
            assertEquals(expected, out.toString(StandardCharsets.UTF_8), "req=" + req);
        }
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
    }

    @Test
    void conditionalHierarchyVisibilityCannotLeakAcrossSharedCodeCache(@TempDir Path dir) throws Exception {
        // Shared helper function (compiled once in B1CodeCache) using Closure::bind into a class named 'Peer'
        // In run 1, Peer extends SecretOwner (protected method & constant allowed).
        // In run 2, Peer does NOT extend SecretOwner (protected method & constant MUST throw Error!).
        Path sharedLib = dir.resolve("shared_vis.php");
        Files.writeString(sharedLib, """
                <?php
                class SecretOwner {
                    protected const TOKEN = 'secret-const';
                    protected static function secretCall(): string { return 'secret-method'; }
                }
                function run_bound_const(): string {
                    $fn = Closure::bind(function (): string {
                        return SecretOwner::TOKEN;
                    }, null, 'Peer');
                    return $fn();
                }
                function run_bound_method(): string {
                    $fn = Closure::bind(function (): string {
                        return SecretOwner::secretCall();
                    }, null, 'Peer');
                    return $fn();
                }
                """);
        Path allowScript = dir.resolve("allow.php");
        Files.writeString(allowScript, """
                <?php
                require_once __DIR__ . '/shared_vis.php';
                class Peer extends SecretOwner {}
                echo run_bound_const(), ':', run_bound_method(), '|', run_bound_const(), ':', run_bound_method(), "\\n";
                """);
        Path denyScript = dir.resolve("deny.php");
        Files.writeString(denyScript, """
                <?php
                require_once __DIR__ . '/shared_vis.php';
                class Peer {}
                $res = [];
                try { $v = run_bound_const(); $res[] = 'LEAK_CONST:' . $v; } catch (Error $e) { $res[] = 'DENIED_CONST'; }
                try { $v = run_bound_method(); $res[] = 'LEAK_METHOD:' . $v; } catch (Error $e) { $res[] = 'DENIED_METHOD'; }
                echo implode('|', $res), "\\n";
                """);

        B1CodeCache cache = new B1CodeCache();
        assertEquals("secret-const:secret-method|secret-const:secret-method\n", runToEnd(allowScript, cache));
        assertEquals("DENIED_CONST|DENIED_METHOD\n", runToEnd(denyScript, cache));
        assertEquals("secret-const:secret-method|secret-const:secret-method\n", runToEnd(allowScript, cache));
        assertEquals("DENIED_CONST|DENIED_METHOD\n", runToEnd(denyScript, cache));
    }

    @Test
    void multiWorkerSharedCodeCacheWithDistinctClassDefsAndPolymorphicOverflow(@TempDir Path dir) throws Exception {
        // 1. Force requestVariance=true via covariant return type referencing an external class (TypeSub extends TypeBase)
        //    so each worker's B1RequestContext links its OWN distinct ClassDef instance, PLUS 14 polymorphic Facade
        //    subclasses exercising the >4 overflow table on static::getFacadeAccessor() and static::KIND.
        StringBuilder php = new StringBuilder("""
                <?php
                class TypeBase {}
                class TypeSub extends TypeBase {}
                class VarParent {
                    public const TAG = 'var-parent';
                    public function make(): TypeBase { return new TypeBase(); }
                    public static function id(): string { return static::TAG; }
                    public static function __callStatic(string $m, array $a): string {
                        return static::class . ':' . $m . ':' . ($a[0] ?? '');
                    }
                }
                class VarChild extends VarParent {
                    public const TAG = 'var-child';
                    public function make(): TypeSub { return new TypeSub(); }
                }
                abstract class PolyFacade {
                    public const BASE_TAG = 'poly';
                    abstract protected static function accessor(): string;
                    public static function resolve(): string {
                        return static::BASE_TAG . ':' . static::accessor() . ':' . static::class;
                    }
                    public static function __callStatic(string $m, array $a): string {
                        return static::resolve() . ':' . $m . '(' . count($a) . ')';
                    }
                }
                """);
        for (int i = 0; i < 14; i++) {
            php.append("class Facade").append(i).append(" extends PolyFacade { ")
                    .append("public const ID = ").append(i).append("; ")
                    .append("protected static function accessor(): string { return 'acc").append(i).append("'; } ")
                    .append("}\n");
        }
        php.append("""
                function exercise_all(): string {
                    $v1 = VarChild::TAG . ':' . VarChild::id() . ':' . VarChild::magicCall('ok');
                    $v2 = VarChild::TAG . ':' . VarChild::id() . ':' . VarChild::magicCall('ok');
                    $sum = 0;
                    $classes = [
                        'Facade0','Facade1','Facade2','Facade3','Facade4','Facade5','Facade6',
                        'Facade7','Facade8','Facade9','Facade10','Facade11','Facade12','Facade13'
                    ];
                    $last = '';
                    for ($r = 0; $r < 3; $r++) {
                        foreach ($classes as $c) {
                            $sum += $c::ID;
                            $last = $c::dispatch('a', 'b');
                        }
                    }
                    return "$v1|$v2|$sum|$last";
                }
                echo exercise_all(), "\\n";
                """);

        Path script = dir.resolve("multi_worker.php");
        Files.writeString(script, php.toString());

        // Expected sum: 3 * sum(0..13) = 3 * 91 = 273
        String expected = "var-child:var-child:VarChild:magicCall:ok|var-child:var-child:VarChild:magicCall:ok"
                + "|273|poly:acc13:Facade13:dispatch(2)\n";

        B1CodeCache shared = new B1CodeCache();
        int workers = 8;
        CyclicBarrier barrier = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    List<String> outList = new ArrayList<>();
                    for (int round = 0; round < 6; round++) {
                        outList.add(runToEnd(script, shared));
                    }
                    return outList;
                }));
            }
            for (int w = 0; w < workers; w++) {
                List<String> results = futures.get(w).get();
                for (int r = 0; r < results.size(); r++) {
                    assertEquals(expected, results.get(r), "worker=" + w + " round=" + r);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
