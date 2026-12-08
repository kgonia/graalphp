package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1MethodSite;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;

import java.io.ByteArrayOutputStream;
import java.lang.invoke.MethodHandles;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Targeted unit tests for exp013: frameless trivial 0-arg literal/constant getters ({@code B1ConstGetterCallable})
 * and frameless trivial 1-arg void/fluent setters ({@code B1SetterCallable}) specialized on {@link B1MethodSite}.
 */
class Exp013TrivialMethodFastPathTest {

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

    private static B1Callable resolveAt(B1RequestContext ctx, B1CodeCache cache, String name, Object recv) {
        B1MethodSite site = B1MethodSite.bootstrap(
                MethodHandles.lookup(), "m0", B1MethodSite.class, name, cache.symbols().of(name.toLowerCase(java.util.Locale.ROOT)));
        return site.resolve(ctx, recv);
    }

    @Test
    void structuralSpecializationAndRefusalGuards(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("structural.php");
        Files.writeString(script, """
                <?php
                interface NamedIface {}

                trait ConstTrait {
                    public function traitSelf(): string { return self::TAG; }
                    public function traitStatic(): string { return static::TAG; }
                }

                class BaseModel implements NamedIface {
                    use ConstTrait;

                    public const TAG = 'base';
                    public const CREATED_AT = 'created_at';
                    public const NULL_COL = null;
                    public const TYPED_INT = 15;
                    #[\\Deprecated("old const")]
                    public const OLD_CONST = 'legacy';
                    private const SECRET = 'base-secret';

                    public $untyped = null;
                    public string $table = 'models';
                    public int $perPage = 15;
                    public ?string $conn = null;
                    public array $hidden = [];
                    public readonly string $ro;
                    public string $asym { get => $this->asym; set => $this->asym = $value; }
                    public private(set) string $privSet = 'init';
                    public object $objProp;

                    public function __construct() {
                        $this->ro = 'locked';
                        $this->asym = 'a';
                        $this->objProp = new stdClass();
                    }

                    // Trivial literal/const 0-arg getters -> B1ConstGetterCallable
                    public function getStr(): string { return 'id'; }
                    public function getInt(): int { return 42; }
                    public function getNeg(): int { return -7; }
                    public function getFloat(): float { return 2.5; }
                    public function getTrue(): true { return true; }
                    public function getFalse(): false { return false; }
                    public function getBool(): bool { return true; }
                    public function getNull(): ?string { return null; }
                    public function getNullOnly(): null { return null; }
                    public function getUnion(): int|string { return 'uuid'; }
                    public function getEmptyArr(): array { return []; }
                    public function getLitArr(): array { return ['a', 'b']; }
                    public function getVoid(): void {}
                    public function getSelfConst(): string { return self::TAG; }
                    public function getStaticConst(): string { return static::CREATED_AT; }
                    public function getNullConst(): ?string { return static::NULL_COL; }
                    public function getSelfClass(): string { return self::class; }
                    public function getStaticClass(): string { return static::class; }
                    public function getSecretConst(): string { return self::SECRET; }

                    // Must NOT become B1ConstGetterCallable
                    public function coercedInt(): int { return '42'; }
                    public function coercedFloat(): float { return 0; }
                    public function getDeprecatedConst(): string { return self::OLD_CONST; }
                    #[\\Deprecated("old method")]
                    public function deprecatedMethod(): string { return 'x'; }
                    #[\\NoDiscard("use it")]
                    public function noDiscardMethod(): string { return 'x'; }
                    public function getUndefinedConst(): string { return static::NO_SUCH_CONST; }

                    // Trivial 1-arg setters -> B1SetterCallable
                    public function setUntyped($v) { $this->untyped = $v; }
                    public function setTable(string $t): static { $this->table = $t; return $this; }
                    public function setTableSelf(string $t): self { $this->table = $t; return $this; }
                    public function setTableClass(string $t): BaseModel { $this->table = $t; return $this; }
                    public function setTableIface(string $t): NamedIface { $this->table = $t; return $this; }
                    public function setPerPage(int $n): void { $this->perPage = $n; }
                    public function setConn(?string $c = null): static { $this->conn = $c; return $this; }
                    public function setHidden(array $h): static { $this->hidden = $h; return $this; }

                    // Must NOT become B1SetterCallable
                    public function setReadonly(string $v): void { $this->ro = $v; }
                    public function setHooked(string $v): void { $this->asym = $v; }
                    public function setAsym(string $v): void { $this->privSet = $v; }
                    public function setObjProp(object $o): void { $this->objProp = $o; }
                    public function setDynamic(string $v): void { $this->doesNotExist = $v; }
                    public function setByRef(string &$v): void { $this->table = $v; }
                    public function setVariadic(string ...$v): void { $this->hidden = $v; }
                    public function setWrongRet(string $v): int { $this->table = $v; return $this; }
                    public function &setRetRef(string $v) { $this->table = $v; return $this->table; }
                }

                class ChildModel extends BaseModel {
                    public const TAG = 'child';
                    public const CREATED_AT = 'inserted_at';
                    public function getStr(): string { return $this->table . ':override'; }
                    public function setTable(string $t): static { $this->table = $t . '!'; return $this; }
                }

                readonly class RoHolder {
                    public string $x;
                    public function __construct() { $this->x = 'ro'; }
                    public function setX(string $v): void { $this->x = $v; }
                }

                $base = new BaseModel();
                $child = new ChildModel();
                $ro = new RoHolder();
                echo $base->getStr(), '|', $child->getStr(), '|', $child->getSelfConst(), '|', $child->getStaticConst(), "\\n";
                """);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1CodeCache cache = new B1CodeCache();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        B1Object.release(ctx, B1Compiler.runScript(ctx, script, 7500));
        assertEquals("id|models:override|base|inserted_at\n", out.toString(StandardCharsets.UTF_8));

        Object base = ctx.globalValue("base");
        Object child = ctx.globalValue("child");
        Object ro = ctx.globalValue("ro");
        assertNotNull(base);
        assertNotNull(child);
        assertNotNull(ro);

        // Positive B1ConstGetterCallable checks
        for (String m : List.of("getStr", "getInt", "getNeg", "getFloat", "getTrue", "getFalse", "getBool",
                "getNull", "getNullOnly", "getUnion", "getEmptyArr", "getLitArr", "getVoid",
                "getSelfConst", "getStaticConst", "getNullConst", "getSelfClass", "getStaticClass",
                "getSecretConst", "traitSelf", "traitStatic")) {
            assertEquals("B1ConstGetterCallable", resolveAt(ctx, cache, m, base).getClass().getSimpleName(),
                    "BaseModel::" + m + " should specialize to B1ConstGetterCallable");
        }
        assertEquals("B1ConstGetterCallable", resolveAt(ctx, cache, "getSelfConst", child).getClass().getSimpleName());
        assertEquals("B1ConstGetterCallable", resolveAt(ctx, cache, "getStaticConst", child).getClass().getSimpleName());
        assertEquals("B1ConstGetterCallable", resolveAt(ctx, cache, "traitSelf", child).getClass().getSimpleName());
        assertEquals("B1ConstGetterCallable", resolveAt(ctx, cache, "traitStatic", child).getClass().getSimpleName());
        assertNotEquals("B1ConstGetterCallable", resolveAt(ctx, cache, "getStr", child).getClass().getSimpleName());

        // Negative B1ConstGetterCallable checks
        for (String m : List.of("coercedInt", "coercedFloat", "getDeprecatedConst", "deprecatedMethod",
                "noDiscardMethod", "getUndefinedConst")) {
            assertNotEquals("B1ConstGetterCallable", resolveAt(ctx, cache, m, base).getClass().getSimpleName(),
                    "BaseModel::" + m + " must NOT specialize to B1ConstGetterCallable");
        }

        // Positive B1SetterCallable checks
        for (String m : List.of("setUntyped", "setTable", "setTableSelf", "setTableClass", "setTableIface",
                "setPerPage", "setConn", "setHidden")) {
            assertEquals("B1SetterCallable", resolveAt(ctx, cache, m, base).getClass().getSimpleName(),
                    "BaseModel::" + m + " should specialize to B1SetterCallable");
        }
        assertNotEquals("B1SetterCallable", resolveAt(ctx, cache, "setTable", child).getClass().getSimpleName());

        // Negative B1SetterCallable checks
        for (String m : List.of("setReadonly", "setHooked", "setAsym", "setObjProp", "setDynamic",
                "setByRef", "setVariadic", "setWrongRet", "setRetRef")) {
            assertNotEquals("B1SetterCallable", resolveAt(ctx, cache, m, base).getClass().getSimpleName(),
                    "BaseModel::" + m + " must NOT specialize to B1SetterCallable");
        }
        assertNotEquals("B1SetterCallable", resolveAt(ctx, cache, "setX", ro).getClass().getSimpleName());

        ctx.shutdown();
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
    }

    @Test
    void trivialConstGettersSemanticsInheritanceTraitsAndCow(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("const_getters.php");
        Files.writeString(script, """
                <?php
                class DBox {
                    public string $k;
                    public function __construct(string $k) { $this->k = $k; }
                    public function __destruct() { echo "~{$this->k};"; }
                }

                trait HasTs {
                    public function getCreatedAtColumn(): ?string { return static::CREATED_AT; }
                    public function getTraitSelf(): string { return self::TAG; }
                    public function getTraitStatic(): string { return static::TAG; }
                }

                class Base {
                    use HasTs;
                    public const TAG = 'B';
                    public const CREATED_AT = 'created_at';
                    private const PRIV = 'base_priv';

                    public function keyName(): string { return 'id'; }
                    public function perPage(): int { return 15; }
                    public function scale(): float { return 1.25; }
                    public function flagT(): bool { return true; }
                    public function flagF(): false { return false; }
                    public function nothing(): ?string { return null; }
                    public function emptyVoid(): void {}
                    public function defaults(): array { return ['k' => 'v']; }
                    public function selfTag(): string { return self::TAG; }
                    public function staticTag(): string { return static::TAG; }
                    public function selfCls(): string { return self::class; }
                    public function staticCls(): string { return static::class; }
                    public function staticPriv(): string { return static::PRIV; }
                    public function selfPriv(): string { return self::PRIV; }
                }

                class Sub extends Base {
                    public const TAG = 'S';
                    public const CREATED_AT = null;
                    private const PRIV = 'sub_priv';
                    public function keyName(): string { return 'uuid'; }
                }

                class SubDynamic extends Base {
                    public const TAG = 'D';
                    public const CREATED_AT = 'ts';
                    public string $dynKey = 'dyn_id';
                    public function keyName(): string { return $this->dynKey; }
                }

                $objs = [new Base(), new Sub(), new SubDynamic()];
                $rows = [];
                foreach ($objs as $o) {
                    $rows[] = implode('/', [
                        $o->keyName(),
                        $o->perPage(),
                        $o->scale(),
                        $o->flagT() ? 'T' : 'F',
                        $o->flagF() ? 'T' : 'F',
                        $o->nothing() ?? 'N',
                        $o->emptyVoid() === null ? 'V' : 'X',
                        $o->getCreatedAtColumn() ?? 'N',
                        $o->selfTag(),
                        $o->staticTag(),
                        $o->getTraitSelf(),
                        $o->getTraitStatic(),
                        $o->selfCls(),
                        $o->staticCls(),
                        $o->selfPriv(),
                    ]);
                }
                echo implode('|', $rows), "\\n";

                // COW safety on returned frozen array literal
                $b = new Base();
                $a1 = $b->defaults();
                $a1['k'] = 'mutated';
                $a1[] = 'extra';
                $a2 = $b->defaults();
                echo "cow=", $a1['k'], ",", count($a1), ",", $a2['k'], ",", count($a2), "\\n";

                // Discarded results & extra argument RC safety
                $b->keyName();
                $b->defaults();
                $b->keyName(new DBox('extra0'));
                echo "after;";

                // Inaccessible private constant on subclass via static:: must throw Error with frame
                echo "basePriv=", $b->staticPriv(), "|";
                try {
                    (new Sub())->staticPriv();
                } catch (Error $e) {
                    $t = $e->getTrace();
                    echo "privErr=", $t[0]['class'], "::", $t[0]['function'], "\\n";
                }
                """);
        String expected =
                "id/15/1.25/T/F/N/V/created_at/B/B/B/B/Base/Base/base_priv"
                        + "|uuid/15/1.25/T/F/N/V/N/B/S/B/S/Base/Sub/base_priv"
                        + "|dyn_id/15/1.25/T/F/N/V/ts/B/D/B/D/Base/SubDynamic/base_priv\n"
                        + "cow=mutated,2,v,1\n"
                        + "~extra0;after;basePriv=base_priv|privErr=Base::staticPriv\n";
        assertEquals(expected, runPhp(script, new B1CodeCache(), false));
        assertEquals(expected, runPhp(script, new B1CodeCache(), true));
    }

    @Test
    void trivialSettersVoidFluentDestructorOrderAndBacktrace(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("setters.php");
        Files.writeString(script, """
                <?php
                class TraceBox {
                    public string $name;
                    public ?object $holder;
                    public bool $throwOnDestruct;
                    public function __construct(string $name, ?object $holder = null, bool $throwOnDestruct = false) {
                        $this->name = $name;
                        $this->holder = $holder;
                        $this->throwOnDestruct = $throwOnDestruct;
                    }
                    public function __destruct() {
                        $bt = debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS);
                        $caller = isset($bt[1]) ? (($bt[1]['class'] ?? '') . '::' . $bt[1]['function']) : 'root';
                        echo "~{$this->name}@{$caller};";
                        if ($this->holder !== null) {
                            $h = $this->holder;
                            $this->holder = null;
                            $h->payload = null;
                        }
                        if ($this->throwOnDestruct) {
                            throw new RuntimeException("boom:{$this->name}");
                        }
                    }
                }

                class Model {
                    private string $secret = 'init-priv';
                    protected int $count = 0;
                    public string $table = 't';
                    public ?string $conn = null;
                    public array $attrs = [];
                    public $payload = null;
                    public int $uninitInt;

                    public function setTable(string $t): static { $this->table = $t; return $this; }
                    public function setCount(int $c): void { $this->count = $c; }
                    public function setConn(?string $c = 'default'): static { $this->conn = $c; return $this; }
                    public function setAttrs(array $a): static { $this->attrs = $a; return $this; }
                    public function setPayload($v): static { $this->payload = $v; return $this; }
                    public function setSecret(string $s): static { $this->secret = $s; return $this; }
                    public function setUninit(int $v): void { $this->uninitInt = $v; }
                    public function getCount(): int { return $this->count; }
                    public function getSecret(): string { return $this->secret; }
                }

                class ChildShadow extends Model {
                    public string $secret = 'child-pub';
                }

                // 1. Fluent chaining, discarded return, optional default, named args, spread args, uninit typed prop
                $m = new Model();
                $m->setTable('chirps')->setConn('sqlite')->setAttrs(['a' => 1, 'b' => 2]);
                $m->setAttrs(['c' => 3]); // overwrites uniqueScalar B1Array
                $m->setCount(9);
                $m->setUninit(77);
                $r = $m->setConn(); // 0 args -> default 'default'
                echo $m->table, '|', $r === $m ? 'same' : 'diff', '|', $m->conn, '|', $m->getCount(), '|',
                     $m->uninitInt, '|', implode(',', array_keys($m->attrs)), "\\n";
                $m->setTable(t: 'named_tbl');
                $m->setCount(...[12]);
                echo $m->table, '|', $m->getCount(), "\\n";

                // 2. Shadowed private property write from Base::setSecret must NOT clobber ChildShadow::$secret
                $cs = new ChildShadow();
                $cs->setSecret('updated-priv');
                echo "shadow=", $cs->getSecret(), "/", $cs->secret, "\\n";

                // 3. Overwriting a destructible object: exact destructor timing, backtrace includes Model::setPayload,
                //    and clearing $m->payload inside old's __destruct must NOT destroy new before old finishes!
                $m->setPayload(new TraceBox('old1', $m));
                echo "before-overwrite;";
                $m->setPayload(new TraceBox('new1'));
                echo "after-overwrite;";

                // 4. Overwriting an array containing a destructible object
                $m->setAttrs([new TraceBox('inArr')]);
                $m->setAttrs(['scalar']);
                echo "after-arr;";

                // 5. Destructor throwing during setter overwrite preserves Model::setPayload in trace
                $m->setPayload(new TraceBox('thrower', null, true));
                try {
                    $m->setPayload('safe');
                } catch (RuntimeException $e) {
                    $t = $e->getTrace();
                    echo "caught=", $e->getMessage(), "@", $t[1]['class'], "::", $t[1]['function'], "|val=", $m->payload, ";";
                }

                // 6. Self-reference cycle via setter must be collected cleanly on shutdown
                $cyc = new Model();
                $cyc->setPayload($cyc);
                $cyc = null;

                // 7. Extra arguments to setter must release cleanly in order
                $m->setTable('final', new TraceBox('extraArg'));
                echo "end\\n";
                """);
        String expected =
                "chirps|same|default|9|77|c\n"
                        + "named_tbl|12\n"
                        + "shadow=updated-priv/child-pub\n"
                        + "before-overwrite;~old1@Model::setPayload;~new1@root;after-overwrite;"
                        + "~inArr@Model::setAttrs;after-arr;"
                        + "~thrower@Model::setPayload;caught=boom:thrower@Model::setPayload|val=safe;"
                        + "~extraArg@root;end\n";
        assertEquals(expected, runPhp(script, new B1CodeCache(), false));
        assertEquals(expected, runPhp(script, new B1CodeCache(), true));
    }

    @Test
    void strictTypesCoercionErrorsHooksReadonlyAsymUnsetAndRefFallback(@TempDir Path dir) throws Exception {
        Path strictLib = dir.resolve("strict_lib.php");
        Files.writeString(strictLib, """
                <?php
                declare(strict_types=1);
                class StrictHolder {
                    public int $n = 0;
                    public $raw = null;
                    public function setTypedParam(int $v): void { $this->n = $v; }
                    public function setUntypedToInt($v): void { $this->n = $v; }
                    public function badConstRet(): int { return '42'; }
                }
                """);

        Path main = dir.resolve("strict_main.php");
        Files.writeString(main, """
                <?php
                require __DIR__ . '/strict_lib.php';

                class WeakHolder {
                    public int $n = 0;
                    public string $p = 'init';
                    public array $log = [];
                    public int $hooked {
                        get => $this->hooked;
                        set { $this->log[] = "hook:$value"; $this->hooked = $value * 10; }
                    }
                    public readonly int $ro;
                    public private(set) string $asym = 'a';

                    public function __construct() {
                        $this->hooked = 1;
                    }
                    public function __set(string $name, $val): void {
                        $this->log[] = "magic:$name=$val";
                    }
                    public function setN(int $v): void { $this->n = $v; }
                    public function setUntypedToInt($v): void { $this->n = $v; }
                    public function setP($v): void { $this->p = $v; }
                    public function setHooked(int $v): void { $this->hooked = $v; }
                    public function setRo(int $v): void { $this->ro = $v; }
                    public function setAsym(string $v): void { $this->asym = $v; }
                    public function weakConstRet(): int { return '42'; }
                }

                // Weak caller -> StrictHolder: param coercion allowed by caller (weak), prop write strict in callee!
                $sh = new StrictHolder();
                $sh->setTypedParam('17');
                echo "weakParam=", $sh->n, "|";
                try {
                    $sh->setUntypedToInt('19');
                } catch (TypeError $e) {
                    $t = $e->getTrace();
                    echo "strictProp=", $t[0]['class'], "::", $t[0]['function'], "|";
                }
                try {
                    $sh->badConstRet();
                } catch (TypeError $e) {
                    $t = $e->getTrace();
                    echo "strictRet=", $t[0]['class'], "::", $t[0]['function'], "\\n";
                }

                // WeakHolder coercions + ArgumentCountError
                $wh = new WeakHolder();
                $wh->setN('23');
                $wh->setUntypedToInt('29');
                echo "weak=", $wh->n, "|const=", $wh->weakConstRet(), "|";
                try {
                    $wh->setN();
                } catch (ArgumentCountError $e) {
                    $t = $e->getTrace();
                    echo "argc=", $t[0]['class'], "::", $t[0]['function'], "\\n";
                }

                // Property hook, readonly, asymmetric visibility
                $wh->setHooked(5);
                $wh->setRo(10);
                try {
                    $wh->setRo(20);
                } catch (Error $e) {
                    echo "roErr=1|";
                }
                $wh->setAsym('b');
                echo "hooked=", $wh->hooked, "|ro=", $wh->ro, "|asym=", $wh->asym, "|";

                // Reference aliasing on slot (B1Ref) must update reference
                $ref = &$wh->p;
                $wh->setP('via-setter');
                echo "ref=", $ref, "|";

                // Unset declared property must trigger __set via fallback
                unset($wh->p);
                $wh->setP('after-unset');
                echo "log=", implode(',', $wh->log), "\\n";
                """);

        String expected =
                "weakParam=17|strictProp=StrictHolder::setUntypedToInt|strictRet=StrictHolder::badConstRet\n"
                        + "weak=29|const=42|argc=WeakHolder::setN\n"
                        + "roErr=1|hooked=50|ro=10|asym=b|ref=via-setter|log=hook:1,hook:5,magic:p=after-unset\n";
        assertEquals(expected, runPhp(main, new B1CodeCache(), false));
        assertEquals(expected, runPhp(main, new B1CodeCache(), true));
    }

    @Test
    void strictCallerRejectsWrongParamTypeWithExactFrame(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("strict_caller.php");
        Files.writeString(script, """
                <?php
                declare(strict_types=1);
                class Box {
                    public int $n = 0;
                    public function setN(int $v): static { $this->n = $v; return $this; }
                }
                $b = new Box();
                $b->setN(5);
                echo "ok=", $b->n, "|";
                try {
                    $b->setN('99');
                } catch (TypeError $e) {
                    $t = $e->getTrace();
                    echo "err=", $t[0]['class'], "::", $t[0]['function'], "\\n";
                }
                """);
        String expected = "ok=5|err=Box::setN\n";
        assertEquals(expected, runPhp(script, new B1CodeCache(), false));
        assertEquals(expected, runPhp(script, new B1CodeCache(), true));
    }

    @Test
    void concurrentSharedCodeCacheSafety(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("concurrent_trivial.php");
        Files.writeString(script, """
                <?php
                class Item {
                    public const KIND = 'item';
                    public int $id = 0;
                    public string $name = '';
                    public array $tags = [];
                    public function getKind(): string { return static::KIND; }
                    public function getVersion(): int { return 3; }
                    public function setId(int $id): static { $this->id = $id; return $this; }
                    public function setName(string $n): static { $this->name = $n; return $this; }
                    public function setTags(array $t): void { $this->tags = $t; }
                }
                class SpecialItem extends Item {
                    public const KIND = 'special';
                }
                $sum = 0;
                for ($i = 0; $i < 200; $i++) {
                    $o = ($i & 1) === 0 ? new Item() : new SpecialItem();
                    $o->setId($i)->setName($o->getKind() . ':' . $i);
                    $o->setTags([$o->getKind(), $o->getVersion()]);
                    $sum += $o->id + $o->getVersion() + strlen($o->name) + count($o->tags);
                }
                echo $sum, "\\n";
                """);
        B1CodeCache cache = new B1CodeCache();
        String expected = runPhp(script, cache, false);
        int threads = 4;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    String last = null;
                    for (int r = 0; r < 15; r++) {
                        last = runPhp(script, cache, false);
                    }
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
}
