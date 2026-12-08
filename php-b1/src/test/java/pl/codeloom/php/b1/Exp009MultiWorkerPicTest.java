package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1BootstrapSnapshot;
import pl.codeloom.php.b1.runtime.B1Bytes;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1MethodSite;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1PropSite;
import pl.codeloom.php.b1.runtime.B1RequestContext;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
 * Targeted multi-worker tests for exp009: eliminating cross-worker e0 PIC thrashing in B1MethodSite and B1PropSite,
 * plus variance-aware canonical ClassDef caching in B1ClassDecl.
 */
class Exp009MultiWorkerPicTest {

    private static B1RequestContext.ClassDef objectDef(B1Object obj) throws Exception {
        Field f = B1Object.class.getDeclaredField("definition");
        f.setAccessible(true);
        return (B1RequestContext.ClassDef) f.get(obj);
    }

    private static B1RequestContext.ClassDef classDef(B1RequestContext ctx, String lower) throws Exception {
        Method m = B1RequestContext.class.getDeclaredMethod("classDefinition", String.class);
        m.setAccessible(true);
        return (B1RequestContext.ClassDef) m.invoke(ctx, lower);
    }

    private static Object fieldValue(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static Object staticFieldValue(Class<?> cls, String name) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private record SiteSnapshot(Object e0, Object e1, Object e2, Object[] extraRef, Object[] extraCopy) {
        static SiteSnapshot of(Object site) throws Exception {
            Object e0 = fieldValue(site, "e0");
            Object e1 = fieldValue(site, "e1");
            Object e2 = fieldValue(site, "e2");
            Object[] extra = (Object[]) fieldValue(site, "extra");
            return new SiteSnapshot(e0, e1, e2, extra, extra == null ? null : extra.clone());
        }

        void assertUnchanged(Object site, String label) throws Exception {
            assertSame(e0, fieldValue(site, "e0"), label + " e0 must not be overwritten in steady state");
            assertSame(e1, fieldValue(site, "e1"), label + " e1 must not be overwritten in steady state");
            assertSame(e2, fieldValue(site, "e2"), label + " e2 must not be overwritten in steady state");
            Object[] curExtra = (Object[]) fieldValue(site, "extra");
            assertSame(extraRef, curExtra, label + " extra array must not be reallocated in steady state");
            if (extraCopy != null) {
                assertEquals(extraCopy.length, curExtra.length, label + " extra length");
                for (int i = 0; i < extraCopy.length; i++) {
                    assertSame(extraCopy[i], curExtra[i], label + " extra[" + i + "] must stay identical");
                }
            }
        }
    }

    @Test
    void fastPathBytecodeSizeAndNoMutableMissesInvariant() throws Exception {
        for (Field f : B1MethodSite.class.getDeclaredFields()) {
            assertNotEquals("misses", f.getName());
        }
        for (Field f : B1PropSite.class.getDeclaredFields()) {
            assertNotEquals("misses", f.getName());
        }
        assertMethodCodeAtMost(B1MethodSite.class, "resolve", 35);
        assertMethodCodeAtMost(B1MethodSite.class, "resolveObj", 35);
        assertMethodCodeAtMost(B1PropSite.class, "slotOf", 35);
    }

    private static void assertMethodCodeAtMost(Class<?> cls, String methodName, int maxBytes) throws Exception {
        String resource = "/" + cls.getName().replace('.', '/') + ".class";
        byte[] bytes;
        try (var in = cls.getResourceAsStream(resource)) {
            assertNotNull(in, "classfile " + resource);
            bytes = in.readAllBytes();
        }
        ClassModel model = ClassFile.of().parse(bytes);
        MethodModel found = null;
        for (MethodModel m : model.methods()) {
            if (m.methodName().equalsString(methodName)) {
                found = m;
                break;
            }
        }
        assertNotNull(found, cls.getSimpleName() + "." + methodName);
        int codeLen = found.findAttribute(Attributes.code()).orElseThrow().codeLength();
        assertTrue(codeLen <= maxBytes,
                cls.getSimpleName() + "." + methodName + " is " + codeLen + " B (limit " + maxBytes + " B)");
    }

    @Test
    void fourAndEightWorkersShareCanonicalClassDefAndZeroSteadyStatePicThrashing(@TempDir Path dir) throws Exception {
        Path classes = dir.resolve("variance_classes.php");
        Files.writeString(classes, """
                <?php
                class BaseThing {
                    public string $kind = 'base';
                }
                class SubThing extends BaseThing {
                    public string $kind = 'sub';
                }
                interface ThingProvider {
                    public function provide(): BaseThing;
                }
                class VarianceParent implements IteratorAggregate, ThingProvider {
                    public string $pub = 'p-pub';
                    protected string $prot = 'p-prot';
                    private string $priv = 'p-priv';
                    private string $tag;

                    public function __construct(string $tag) {
                        $this->tag = $tag;
                    }
                    public function getIterator(): ArrayIterator {
                        return new ArrayIterator([$this->tag]);
                    }
                    public function provide(): SubThing {
                        return new SubThing();
                    }
                    public function getTag(): string {
                        return $this->tag;
                    }
                    public function bumpStatic(): int {
                        static $count = 0;
                        return ++$count;
                    }
                    protected function protCall(): string {
                        return 'parent-prot:' . $this->prot;
                    }
                    private function privCall(): string {
                        return 'parent-priv:' . $this->priv;
                    }
                    public function inspectParent(VarianceParent $other): string {
                        return $other->pub . '|' . $other->prot . '|' . $other->priv . '|' . $other->protCall() . '|' . $other->privCall();
                    }
                    public function __call(string $name, array $args): string {
                        return 'magic:' . $name . ':' . implode(',', $args);
                    }
                }
                class VarianceChild extends VarianceParent {
                    public string $pub = 'c-pub';
                    protected string $prot = 'c-prot';
                    private string $priv = 'c-priv';

                    protected function protCall(): string {
                        return 'child-prot:' . $this->prot;
                    }
                    private function privCall(): string {
                        return 'child-priv:' . $this->priv;
                    }
                    public function inspectChild(VarianceChild $other): string {
                        return $other->pub . '|' . $other->prot . '|' . $other->priv . '|' . $other->protCall() . '|' . $other->privCall();
                    }
                }
                function exercise_worker(VarianceChild $obj, int $rounds): string {
                    $last = '';
                    for ($i = 0; $i < $rounds; $i++) {
                        $obj->pub = 'w:' . $obj->getTag() . ':' . $i;
                        $n = $obj->bumpStatic();
                        $thing = $obj->provide();
                        $magic = $obj->dynamicPing($i);
                        $p = $obj->inspectParent($obj);
                        $c = $obj->inspectChild($obj);
                        $last = $obj->pub . '#' . $n . '#' . $thing->kind . '#' . $magic . '#' . $p . '#' . $c;
                    }
                    return $last;
                }
                """);

        for (int workerCount : new int[]{4, 8}) {
            B1CodeCache cache = new B1CodeCache();
            List<B1RequestContext> workers = new ArrayList<>(workerCount);
            List<B1Object> objects = new ArrayList<>(workerCount);
            try {
                // Boot all workers concurrently to stress canonical ClassDef deduplication under cold-start races.
                CyclicBarrier bootBarrier = new CyclicBarrier(workerCount);
                ExecutorService pool = Executors.newFixedThreadPool(workerCount);
                try {
                    List<Future<B1RequestContext>> booted = new ArrayList<>(workerCount);
                    for (int w = 0; w < workerCount; w++) {
                        int wid = w;
                        booted.add(pool.submit(() -> {
                            ByteArrayOutputStream out = new ByteArrayOutputStream();
                            B1RequestContext ctx = new B1RequestContext(out);
                            ctx.shareCode(cache);
                            bootBarrier.await();
                            B1Object.release(ctx, B1Compiler.runScript(ctx, classes, 7500));
                            Path make = dir.resolve("make_" + workerCount + "_" + wid + ".php");
                            Files.writeString(make, "<?php $obj = new VarianceChild('W" + wid + "');");
                            B1Object.release(ctx, B1Compiler.runScript(ctx, make, 7500));
                            return ctx;
                        }));
                    }
                    for (Future<B1RequestContext> f : booted) {
                        B1RequestContext ctx = f.get();
                        workers.add(ctx);
                        objects.add((B1Object) ctx.globalValue("obj"));
                    }

                    // 1. Verify ALL workers share ONE pointer-identical ClassDef for BOTH VarianceParent & VarianceChild!
                    B1RequestContext.ClassDef parent0 = classDef(workers.getFirst(), "varianceparent");
                    B1RequestContext.ClassDef child0 = classDef(workers.getFirst(), "variancechild");
                    assertNotNull(parent0);
                    assertNotNull(child0);
                    for (int w = 1; w < workerCount; w++) {
                        assertSame(parent0, classDef(workers.get(w), "varianceparent"),
                                "worker " + w + " must share canonical VarianceParent ClassDef");
                        assertSame(child0, classDef(workers.get(w), "variancechild"),
                                "worker " + w + " must share canonical VarianceChild ClassDef");
                    }

                    // 2. Verify B1MethodSite & B1PropSite fill ONLY e0 (1 single Entry serves all 4/8 workers forever!)
                    B1MethodSite pubSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mPub",
                            B1MethodSite.class, "provide", cache.symbols().of("provide"));
                    B1MethodSite getterSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mGet",
                            B1MethodSite.class, "getTag", cache.symbols().of("gettag"));
                    B1MethodSite magicSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mMagic",
                            B1MethodSite.class, "dynamicPing", cache.symbols().of("dynamicping"));
                    B1PropSite propSite = B1PropSite.bootstrap(MethodHandles.lookup(), "pPub",
                            B1PropSite.class, "pub", cache.symbols().of("pub"));

                    // Warm once on worker 0
                    B1Callable pubFn0 = pubSite.resolve(workers.getFirst(), objects.getFirst());
                    B1Callable getterFn0 = getterSite.resolve(workers.getFirst(), objects.getFirst());
                    B1Callable magicFn0 = magicSite.resolve(workers.getFirst(), objects.getFirst());
                    assertEquals("B1GetterCallable", getterFn0.getClass().getSimpleName());
                    assertEquals("B1MagicCall", magicFn0.getClass().getSimpleName());
                    assertEquals("c-pub", propSite.read(workers.getFirst(), objects.getFirst()).toString());

                    Object methodEmpty = staticFieldValue(B1MethodSite.class, "EMPTY");
                    Object propEmpty = staticFieldValue(B1PropSite.class, "EMPTY");

                    SiteSnapshot pubSnap = SiteSnapshot.of(pubSite);
                    SiteSnapshot getterSnap = SiteSnapshot.of(getterSite);
                    SiteSnapshot magicSnap = SiteSnapshot.of(magicSite);
                    SiteSnapshot propSnap = SiteSnapshot.of(propSite);

                    assertNotSame(methodEmpty, pubSnap.e0());
                    assertSame(methodEmpty, pubSnap.e1());
                    assertNull(pubSnap.extraRef());
                    assertNotSame(propEmpty, propSnap.e0());
                    assertSame(propEmpty, propSnap.e1());
                    assertNull(propSnap.extraRef());

                    // Exercise all workers concurrently across 200 iterations each
                    CyclicBarrier runBarrier = new CyclicBarrier(workerCount);
                    List<Future<String>> results = new ArrayList<>(workerCount);
                    for (int w = 0; w < workerCount; w++) {
                        int wid = w;
                        B1RequestContext ctx = workers.get(w);
                        B1Object obj = objects.get(w);
                        results.add(pool.submit(() -> {
                            runBarrier.await();
                            for (int i = 0; i < 200; i++) {
                                assertSame(pubFn0, pubSite.resolve(ctx, obj));
                                assertSame(getterFn0, getterSite.resolve(ctx, obj));
                                assertSame(magicFn0, magicSite.resolve(ctx, obj));
                                propSite.write(ctx, obj, B1Bytes.ofUtf8("val-" + wid + "-" + i));
                                assertEquals("val-" + wid + "-" + i, propSite.read(ctx, obj).toString());
                            }
                            Object res = ctx.callHost(B1Bytes.ofUtf8("exercise_worker"), obj, 3L);
                            try {
                                return res.toString();
                            } finally {
                                B1Object.release(ctx, res);
                            }
                        }));
                    }
                    for (int w = 0; w < workerCount; w++) {
                        String expected = "w:W" + w + ":2#3#sub#magic:dynamicPing:2"
                                + "#w:W" + w + ":2|c-prot|p-priv|child-prot:c-prot|parent-priv:p-priv"
                                + "#w:W" + w + ":2|c-prot|c-priv|child-prot:c-prot|child-priv:c-priv";
                        assertEquals(expected, results.get(w).get(),
                                "worker " + w + " output (static var isolation + visibility + getter + __call)");
                    }

                    // ZERO steady-state overwrites or extra allocations across all 4/8 workers!
                    pubSnap.assertUnchanged(pubSite, "pubSite[" + workerCount + "w]");
                    getterSnap.assertUnchanged(getterSite, "getterSite[" + workerCount + "w]");
                    magicSnap.assertUnchanged(magicSite, "magicSite[" + workerCount + "w]");
                    propSnap.assertUnchanged(propSite, "propSite[" + workerCount + "w]");
                } finally {
                    pool.shutdownNow();
                }
            } finally {
                for (B1RequestContext ctx : workers) {
                    ctx.shutdown();
                    assertEquals(0, ctx.exitStatus());
                    assertEquals(0, ctx.liveDestructibleCount());
                    assertEquals(0, ctx.gcRootCount());
                }
            }
        }
    }

    @Test
    void distinctClassDefsWithSameLowerNameAcrossEightWorkersNoOverwriteNoSteadyStateMiss(@TempDir Path dir) throws Exception {
        // Part A: Conditional class definitions with DIFFERENT property layouts and methods across 8 workers
        Path condScript = dir.resolve("cond_layout.php");
        Files.writeString(condScript, """
                <?php
                function make_cond(int $variant): object {
                    if ($variant === 0) {
                        if (!class_exists('CondBox', false)) {
                            class CondBox {
                                public string $label = 'v0';
                                public int $val = 100;
                                public function getVal(): int { return $this->val; }
                                public function compute(int $x): int { return $this->val + $x; }
                                public function __call(string $m, array $a): string { return "v0:$m:" . ($a[0] ?? 0); }
                            }
                        }
                    } else {
                        if (!class_exists('CondBox', false)) {
                            class CondBox {
                                public string $padA = 'a';
                                public string $padB = 'b';
                                public string $padC = 'c';
                                public int $val = 200;
                                public string $label = 'v1';
                                public function getVal(): int { return $this->val; }
                                public function compute(int $x): int { return $this->val * 2 + $x; }
                                public function __call(string $m, array $a): string { return "v1:$m:" . ($a[0] ?? 0); }
                            }
                        }
                    }
                    return new CondBox();
                }
                function run_cond(object $o, int $x): string {
                    $o->val = $o->val + 1;
                    return $o->label . '|' . $o->val . '|' . $o->getVal() . '|' . $o->compute($x) . '|' . $o->ping($x);
                }
                """);

        B1CodeCache condCache = new B1CodeCache();
        int nWorkers = 8;
        List<B1RequestContext> condWorkers = new ArrayList<>(nWorkers);
        List<B1Object> condObjs = new ArrayList<>(nWorkers);
        try {
            for (int w = 0; w < nWorkers; w++) {
                B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
                ctx.shareCode(condCache);
                B1Object.release(ctx, B1Compiler.runScript(ctx, condScript, 7500));
                B1Object obj = (B1Object) ctx.callHost(B1Bytes.ofUtf8("make_cond"), (long) (w & 1));
                condWorkers.add(ctx);
                condObjs.add(obj);
            }
            // Variant 0 workers share one ClassDef; variant 1 workers share a distinct ClassDef with same lower "condbox"
            B1RequestContext.ClassDef defV0 = objectDef(condObjs.get(0));
            B1RequestContext.ClassDef defV1 = objectDef(condObjs.get(1));
            assertNotSame(defV0, defV1);
            assertEquals("condbox", defV0.lower());
            assertEquals("condbox", defV1.lower());
            for (int w = 0; w < nWorkers; w++) {
                assertSame((w & 1) == 0 ? defV0 : defV1, objectDef(condObjs.get(w)));
            }

            B1MethodSite computeSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mComp",
                    B1MethodSite.class, "compute", condCache.symbols().of("compute"));
            B1MethodSite getValSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mGetVal",
                    B1MethodSite.class, "getVal", condCache.symbols().of("getval"));
            B1MethodSite magicSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mPing",
                    B1MethodSite.class, "ping", condCache.symbols().of("ping"));
            B1PropSite valPropSite = B1PropSite.bootstrap(MethodHandles.lookup(), "pVal",
                    B1PropSite.class, "val", condCache.symbols().of("val"));

            // Warm both variants once (populates e0 and e1; e2 and extra stay empty!)
            computeSite.resolve(condWorkers.get(0), condObjs.get(0));
            computeSite.resolve(condWorkers.get(1), condObjs.get(1));
            getValSite.resolve(condWorkers.get(0), condObjs.get(0));
            getValSite.resolve(condWorkers.get(1), condObjs.get(1));
            magicSite.resolve(condWorkers.get(0), condObjs.get(0));
            magicSite.resolve(condWorkers.get(1), condObjs.get(1));
            assertEquals(100L, valPropSite.read(condWorkers.get(0), condObjs.get(0)));
            assertEquals(200L, valPropSite.read(condWorkers.get(1), condObjs.get(1)));

            SiteSnapshot compSnap = SiteSnapshot.of(computeSite);
            SiteSnapshot getValSnap = SiteSnapshot.of(getValSite);
            SiteSnapshot magicSnap = SiteSnapshot.of(magicSite);
            SiteSnapshot valPropSnap = SiteSnapshot.of(valPropSite);
            assertNull(compSnap.extraRef());
            assertNull(valPropSnap.extraRef());

            // Run all 8 workers concurrently against both the direct PIC sites and PHP functions
            ExecutorService pool = Executors.newFixedThreadPool(nWorkers);
            try {
                CyclicBarrier barrier = new CyclicBarrier(nWorkers);
                List<Future<String>> futures = new ArrayList<>(nWorkers);
                for (int w = 0; w < nWorkers; w++) {
                    int wid = w;
                    B1RequestContext ctx = condWorkers.get(w);
                    B1Object obj = condObjs.get(w);
                    futures.add(pool.submit(() -> {
                        barrier.await();
                        for (int i = 0; i < 100; i++) {
                            computeSite.resolve(ctx, obj);
                            getValSite.resolve(ctx, obj);
                            magicSite.resolve(ctx, obj);
                            valPropSite.read(ctx, obj);
                        }
                        Object out = ctx.callHost(B1Bytes.ofUtf8("run_cond"), obj, 5L);
                        try {
                            return out.toString();
                        } finally {
                            B1Object.release(ctx, out);
                        }
                    }));
                }
                for (int w = 0; w < nWorkers; w++) {
                    String expected = (w & 1) == 0 ? "v0|101|101|106|v0:ping:5" : "v1|201|201|407|v1:ping:5";
                    assertEquals(expected, futures.get(w).get(), "worker " + w);
                }
            } finally {
                pool.shutdownNow();
            }
            compSnap.assertUnchanged(computeSite, "cond computeSite");
            getValSnap.assertUnchanged(getValSite, "cond getValSite");
            magicSnap.assertUnchanged(magicSite, "cond magicSite");
            valPropSnap.assertUnchanged(valPropSite, "cond valPropSite");
        } finally {
            for (int w = 0; w < condWorkers.size(); w++) {
                B1Object.release(condWorkers.get(w), condObjs.get(w));
                condWorkers.get(w).shutdown();
                assertEquals(0, condWorkers.get(w).liveDestructibleCount());
                assertEquals(0, condWorkers.get(w).gcRootCount());
            }
        }

        // Part B: 8 DISTINCT ClassDefs with the EXACT SAME lower() name ("evaldup") across 8 concurrent workers!
        // Exercises e0, e1, e2 + overflow extra[0..4] with ZERO overwrites and ZERO steady-state allocations!
        B1CodeCache evalCache = new B1CodeCache();
        List<B1RequestContext> evalWorkers = new ArrayList<>(nWorkers);
        List<B1Object> evalObjs = new ArrayList<>(nWorkers);
        try {
            for (int w = 0; w < nWorkers; w++) {
                B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
                ctx.shareCode(evalCache);
                StringBuilder padProps = new StringBuilder();
                for (int p = 0; p < w; p++) padProps.append("public int $pad").append(p).append(" = ").append(p).append(";");
                String src = "<?php class EvalDup { " + padProps
                        + " public int $val = " + (10 + w) + ";"
                        + " public function getVal(): int { return $this->val; }"
                        + " public function tag(): string { return 'E" + w + "'; }"
                        + " public function __call(string $m, array $a): string { return 'E" + w + ":' . $m; }"
                        + " } $e = new EvalDup();";
                Path f = dir.resolve("evaldup_" + w + ".php");
                Files.writeString(f, src);
                B1Object.release(ctx, B1Compiler.runScript(ctx, f, 7500));
                evalWorkers.add(ctx);
                evalObjs.add((B1Object) ctx.globalValue("e"));
            }
            // Confirm all 8 ClassDefs are distinct instances with the exact same lower() == "evaldup"
            for (int i = 0; i < nWorkers; i++) {
                assertEquals("evaldup", objectDef(evalObjs.get(i)).lower());
                for (int j = i + 1; j < nWorkers; j++) {
                    assertNotSame(objectDef(evalObjs.get(i)), objectDef(evalObjs.get(j)));
                }
            }

            B1MethodSite tagSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mTag",
                    B1MethodSite.class, "tag", evalCache.symbols().of("tag"));
            B1MethodSite getterSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mEvalGet",
                    B1MethodSite.class, "getVal", evalCache.symbols().of("getval"));
            B1MethodSite magicSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mEvalMagic",
                    B1MethodSite.class, "boom", evalCache.symbols().of("boom"));
            B1PropSite propSite = B1PropSite.bootstrap(MethodHandles.lookup(), "pEvalVal",
                    B1PropSite.class, "val", evalCache.symbols().of("val"));

            // Warm once per worker (fills e0, e1, e2 + extra[0..4])
            for (int w = 0; w < nWorkers; w++) {
                B1RequestContext ctx = evalWorkers.get(w);
                B1Object obj = evalObjs.get(w);
                assertEquals("E" + w, tagSite.resolve(ctx, obj).invoke0(ctx, obj).toString());
                assertEquals((long) (10 + w), getterSite.resolve(ctx, obj).invoke0(ctx, obj));
                assertEquals("E" + w + ":boom", magicSite.resolve(ctx, obj).invoke0(ctx, obj).toString());
                assertEquals((long) (10 + w), propSite.read(ctx, obj));
            }
            SiteSnapshot tagSnap = SiteSnapshot.of(tagSite);
            SiteSnapshot getSnap = SiteSnapshot.of(getterSite);
            SiteSnapshot magSnap = SiteSnapshot.of(magicSite);
            SiteSnapshot propSnap = SiteSnapshot.of(propSite);
            assertNotNull(tagSnap.extraRef());
            assertEquals(5, tagSnap.extraRef().length);
            assertNotNull(propSnap.extraRef());
            assertEquals(5, propSnap.extraRef().length);

            // 500 concurrent rounds across all 8 workers: ZERO overwrites, ZERO extra reallocations!
            ExecutorService pool = Executors.newFixedThreadPool(nWorkers);
            try {
                CyclicBarrier barrier = new CyclicBarrier(nWorkers);
                List<Future<Void>> futures = new ArrayList<>(nWorkers);
                for (int w = 0; w < nWorkers; w++) {
                    int wid = w;
                    B1RequestContext ctx = evalWorkers.get(w);
                    B1Object obj = evalObjs.get(w);
                    futures.add(pool.submit(() -> {
                        barrier.await();
                        for (int i = 0; i < 500; i++) {
                            Object t = tagSite.resolve(ctx, obj).invoke0(ctx, obj);
                            assertEquals("E" + wid, t.toString());
                            B1Object.release(ctx, t);
                            assertEquals((long) (10 + wid), getterSite.resolve(ctx, obj).invoke0(ctx, obj));
                            Object m = magicSite.resolve(ctx, obj).invoke0(ctx, obj);
                            assertEquals("E" + wid + ":boom", m.toString());
                            B1Object.release(ctx, m);
                            assertEquals((long) (10 + wid), propSite.read(ctx, obj));
                            propSite.write(ctx, obj, (long) (10 + wid));
                        }
                        return null;
                    }));
                }
                for (Future<Void> f : futures) f.get();
            } finally {
                pool.shutdownNow();
            }
            tagSnap.assertUnchanged(tagSite, "eval8 tagSite");
            getSnap.assertUnchanged(getterSite, "eval8 getterSite");
            magSnap.assertUnchanged(magicSite, "eval8 magicSite");
            propSnap.assertUnchanged(propSite, "eval8 propSite");
        } finally {
            for (B1RequestContext ctx : evalWorkers) {
                ctx.shutdown();
                assertEquals(0, ctx.exitStatus());
                assertEquals(0, ctx.liveDestructibleCount());
                assertEquals(0, ctx.gcRootCount());
            }
        }
        // Part C: statementBound divergence across 4 workers sharing ONE B1CodeCache (autoload order differs!)
        // Worker 0/2 autoload StmtChild before StmtParent (statementBound={id});
        // Worker 1/3 load StmtParent before StmtChild (statementBound={}) -> 2 distinct ClassDefs with same lower!
        Path stmtParent = dir.resolve("stmt_parent.php");
        Files.writeString(stmtParent, """
                <?php
                class StmtParent {
                    public string $origin = 'parent';
                    public function baseTag(): string { return 'P:' . $this->origin; }
                }
                """);
        Path stmtChild = dir.resolve("stmt_child.php");
        Files.writeString(stmtChild, """
                <?php
                class StmtChild extends StmtParent {
                    public int $num = 7;
                    public function getNum(): int { return $this->num; }
                    public function label(): string { return 'SC:' . $this->origin . ':' . $this->num; }
                }
                """);
        Path stmtEarly = dir.resolve("stmt_early.php");
        Files.writeString(stmtEarly, """
                <?php
                require_once __DIR__ . '/stmt_parent.php';
                require_once __DIR__ . '/stmt_child.php';
                $sc = new StmtChild();
                """);
        Path stmtLate = dir.resolve("stmt_late.php");
        Files.writeString(stmtLate, """
                <?php
                spl_autoload_register(function (string $cls): void {
                    if ($cls === 'StmtParent') require_once __DIR__ . '/stmt_parent.php';
                });
                require_once __DIR__ . '/stmt_child.php';
                $sc = new StmtChild();
                """);
        B1CodeCache stmtCache = new B1CodeCache();
        List<B1RequestContext> stmtWorkers = new ArrayList<>(4);
        List<B1Object> stmtObjs = new ArrayList<>(4);
        try {
            for (int w = 0; w < 4; w++) {
                B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
                ctx.shareCode(stmtCache);
                B1Object.release(ctx, B1Compiler.runScript(ctx, (w & 1) == 0 ? stmtLate : stmtEarly, 7500));
                stmtWorkers.add(ctx);
                stmtObjs.add((B1Object) ctx.globalValue("sc"));
            }
            B1RequestContext.ClassDef lateDef = objectDef(stmtObjs.get(0));
            B1RequestContext.ClassDef earlyDef = objectDef(stmtObjs.get(1));
            assertEquals("stmtchild", lateDef.lower());
            assertEquals("stmtchild", earlyDef.lower());
            assertNotSame(lateDef, earlyDef, "statementBound divergence produces 2 distinct ClassDefs");
            assertSame(lateDef, objectDef(stmtObjs.get(2)));
            assertSame(earlyDef, objectDef(stmtObjs.get(3)));

            B1MethodSite stmtLabelSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mStmtLbl",
                    B1MethodSite.class, "label", stmtCache.symbols().of("label"));
            B1MethodSite stmtGetSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mStmtGet",
                    B1MethodSite.class, "getNum", stmtCache.symbols().of("getnum"));
            B1PropSite stmtNumSite = B1PropSite.bootstrap(MethodHandles.lookup(), "pStmtNum",
                    B1PropSite.class, "num", stmtCache.symbols().of("num"));

            // Warm both ClassDefs once (e0 + e1)
            for (int w = 0; w < 2; w++) {
                B1RequestContext ctx = stmtWorkers.get(w);
                B1Object obj = stmtObjs.get(w);
                Object lbl = stmtLabelSite.resolve(ctx, obj).invoke0(ctx, obj);
                assertEquals("SC:parent:7", lbl.toString());
                B1Object.release(ctx, lbl);
                assertEquals(7L, stmtGetSite.resolve(ctx, obj).invoke0(ctx, obj));
                assertEquals(7L, stmtNumSite.read(ctx, obj));
            }
            SiteSnapshot stmtLblSnap = SiteSnapshot.of(stmtLabelSite);
            SiteSnapshot stmtGetSnap = SiteSnapshot.of(stmtGetSite);
            SiteSnapshot stmtNumSnap = SiteSnapshot.of(stmtNumSite);
            assertNull(stmtLblSnap.extraRef());
            assertNull(stmtNumSnap.extraRef());

            for (int r = 0; r < 200; r++) {
                for (int w = 0; w < 4; w++) {
                    B1RequestContext ctx = stmtWorkers.get(w);
                    B1Object obj = stmtObjs.get(w);
                    Object lbl = stmtLabelSite.resolve(ctx, obj).invoke0(ctx, obj);
                    assertEquals("SC:parent:7", lbl.toString());
                    B1Object.release(ctx, lbl);
                    assertEquals(7L, stmtGetSite.resolve(ctx, obj).invoke0(ctx, obj));
                    assertEquals(7L, stmtNumSite.read(ctx, obj));
                }
            }
            stmtLblSnap.assertUnchanged(stmtLabelSite, "stmtBound labelSite");
            stmtGetSnap.assertUnchanged(stmtGetSite, "stmtBound getNumSite");
            stmtNumSnap.assertUnchanged(stmtNumSite, "stmtBound numPropSite");
        } finally {
            for (B1RequestContext ctx : stmtWorkers) {
                ctx.shutdown();
                assertEquals(0, ctx.exitStatus());
                assertEquals(0, ctx.liveDestructibleCount());
                assertEquals(0, ctx.gcRootCount());
            }
        }
    }

    @Test
    void varianceCheckRejectsIncompatibleConditionalSubtypeAndPreservesAutoload(@TempDir Path dir) throws Exception {
        Path baseFile = dir.resolve("v_base.php");
        Files.writeString(baseFile, """
                <?php
                class VSup {}
                class VParent {
                    public function make(): VSup { return new VSup(); }
                }
                """);
        Path goodSub = dir.resolve("v_sub_good.php");
        Files.writeString(goodSub, "<?php class VSub extends VSup {}");
        Path badSub = dir.resolve("v_sub_bad.php");
        Files.writeString(badSub, "<?php class VSub {}");
        Path childFile = dir.resolve("v_child.php");
        Files.writeString(childFile, """
                <?php
                class VChild extends VParent {
                    public function make(): VSub { return new VSub(); }
                }
                """);

        B1CodeCache cache = new B1CodeCache();

        // Worker 0: compatible VSub extends VSup -> links cleanly and caches CachedLink with VarianceCheck
        B1RequestContext w0 = new B1RequestContext(new ByteArrayOutputStream());
        w0.shareCode(cache);
        try {
            B1Object.release(w0, B1Compiler.runScript(w0, baseFile, 7500));
            B1Object.release(w0, B1Compiler.runScript(w0, goodSub, 7500));
            B1Object.release(w0, B1Compiler.runScript(w0, childFile, 7500));
            B1RequestContext.ClassDef childDef0 = classDef(w0, "vchild");
            assertNotNull(childDef0);

            // Worker 1: incompatible VSub (does NOT extend VSup) -> MUST reject despite cached link!
            Path badEntry = dir.resolve("v_bad_entry.php");
            Files.writeString(badEntry, """
                    <?php
                    require_once __DIR__ . '/v_base.php';
                    require_once __DIR__ . '/v_sub_bad.php';
                    require_once __DIR__ . '/v_child.php';
                    """);
            ByteArrayOutputStream badOut = new ByteArrayOutputStream();
            B1RequestContext w1 = new B1RequestContext(badOut);
            w1.shareCode(cache);
            try {
                B1Object.release(w1, w1.runRequest(() -> B1Compiler.runScript(w1, badEntry, 7500)));
                assertTrue(w1.endedUncaught() || w1.exitStatus() != 0,
                        "Incompatible covariant return type must fail linking");
                assertTrue(badOut.toString(StandardCharsets.UTF_8).contains("must be compatible with"),
                        "Expected compatibility fatal, got: " + badOut.toString(StandardCharsets.UTF_8));
            } finally {
                w1.shutdown();
            }

            // Worker 2: VSub loaded via autoloader during VChild declaration -> autoloader MUST fire AND share childDef0!
            Path autoEntry = dir.resolve("v_auto_entry.php");
            Files.writeString(autoEntry, """
                    <?php
                    require_once __DIR__ . '/v_base.php';
                    $loaded = [];
                    spl_autoload_register(function (string $cls) use (&$loaded): void {
                        $loaded[] = $cls;
                        if ($cls === 'VSub') require_once __DIR__ . '/v_sub_good.php';
                    });
                    require_once __DIR__ . '/v_child.php';
                    echo implode(',', $loaded);
                    """);
            ByteArrayOutputStream autoOut = new ByteArrayOutputStream();
            B1RequestContext w2 = new B1RequestContext(autoOut);
            w2.shareCode(cache);
            try {
                B1Object.release(w2, B1Compiler.runScript(w2, autoEntry, 7500));
                assertEquals("VSub", autoOut.toString(StandardCharsets.UTF_8),
                        "Autoloader must still be triggered for variance dependency on cached ClassDef hit");
                assertSame(childDef0, classDef(w2, "vchild"),
                        "Worker 2 must reuse canonical VChild ClassDef after autoloading VSub");
            } finally {
                w2.shutdown();
            }
        } finally {
            w0.shutdown();
        }
    }

    @Test
    void anonymousClassesAndBootstrapSnapshotFreezeModeAcrossFourAndEightWorkers(@TempDir Path dir) throws Exception {
        Path bootFile = dir.resolve("freeze_boot.php");
        Files.writeString(bootFile, """
                <?php
                class FBase {}
                class FSub extends FBase {
                    public string $code = 'OK';
                }
                interface FContract {
                    public function make(): FBase;
                }
                class FService implements FContract, IteratorAggregate {
                    private string $prefix;
                    public int $hits = 0;
                    public function __construct(string $prefix) {
                        $this->prefix = $prefix;
                    }
                    public function getPrefix(): string { return $this->prefix; }
                    public function make(): FSub { return new FSub(); }
                    public function getIterator(): ArrayIterator { return new ArrayIterator([$this->prefix]); }
                    public function bump(): int {
                        static $n = 0;
                        return ++$n;
                    }
                    public function __call(string $m, array $args): string {
                        return $this->prefix . ':' . $m . ':' . ($args[0] ?? '');
                    }
                }
                $service = new FService('boot');
                """);
        Path reqFile = dir.resolve("freeze_req.php");
        Files.writeString(reqFile, """
                <?php
                $wid = (int) ($_GET['w'] ?? 0);
                $service->hits += ($wid + 1);
                $extraAnon = new class('fresh-' . $wid) {
                    private string $v;
                    public int $count = 1;
                    public function __construct(string $v) { $this->v = $v; }
                    public function getV(): string { return $this->v; }
                    public function step(): int {
                        static $s = 0;
                        return ++$s;
                    }
                    public function __call(string $m, array $a): string { return "A:$m:" . count($a); }
                };
                $extraAnon->count += ($wid + 1);
                echo $service->getPrefix(), '|', $service->hits, '|', $service->make()->code, '|', $service->bump(), '|',
                     $service->dyn($wid), '|', $extraAnon->getV(), '|', $extraAnon->count, '|', $extraAnon->step(), '|',
                     $extraAnon->hey(1, 2);
                """);

        B1CodeCache cache = new B1CodeCache();
        B1RequestContext seed = new B1RequestContext(new ByteArrayOutputStream());
        seed.shareCode(cache);
        B1BootstrapSnapshot snapshot;
        try {
            seed.beginCliRequest();
            B1Object.release(seed, seed.runRequest(() -> B1Compiler.runScript(seed, bootFile, 7500)));
            snapshot = seed.freezeBootstrap();
        } finally {
            seed.shutdown();
        }

        B1MethodSite svcGetSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "fGet",
                B1MethodSite.class, "getPrefix", cache.symbols().of("getprefix"));
        B1MethodSite svcMagicSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "fMag",
                B1MethodSite.class, "dyn", cache.symbols().of("dyn"));
        B1PropSite svcHitsSite = B1PropSite.bootstrap(MethodHandles.lookup(), "fHits",
                B1PropSite.class, "hits", cache.symbols().of("hits"));
        B1MethodSite anonGetSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "aGet",
                B1MethodSite.class, "getV", cache.symbols().of("getv"));
        B1PropSite anonCountSite = B1PropSite.bootstrap(MethodHandles.lookup(), "aCnt",
                B1PropSite.class, "count", cache.symbols().of("count"));

        for (int workerCount : new int[]{4, 8}) {
            ExecutorService pool = Executors.newFixedThreadPool(workerCount);
            try {
                // Warm PIC sites once via a restored worker (including request-created anonymous class!)
                B1RequestContext warm = new B1RequestContext(new ByteArrayOutputStream());
                warm.shareCode(cache);
                warm.useHttpSapi();
                warm.restoreBootstrap(snapshot);
                B1Object warmSvc = (B1Object) warm.globalValue("service");
                assertEquals("B1GetterCallable", svcGetSite.resolve(warm, warmSvc).getClass().getSimpleName());
                assertEquals("B1MagicCall", svcMagicSite.resolve(warm, warmSvc).getClass().getSimpleName());
                assertEquals(0L, svcHitsSite.read(warm, warmSvc));
                java.util.Map<String, String> warmServer = new java.util.LinkedHashMap<>();
                warmServer.put("REQUEST_METHOD", "GET");
                warmServer.put("QUERY_STRING", "w=0");
                warm.beginHttpRequest(warmServer, System.getenv(), new byte[0], dir.toString());
                B1Object.release(warm, warm.runRequest(() -> B1Compiler.runScript(warm, reqFile, 7500)));
                B1Object warmAnon = (B1Object) warm.globalValue("extraAnon");
                assertEquals("B1GetterCallable", anonGetSite.resolve(warm, warmAnon).getClass().getSimpleName());
                assertEquals(2L, anonCountSite.read(warm, warmAnon));
                warm.finishRequest();
                warm.shutdown();

                SiteSnapshot svcGetSnap = SiteSnapshot.of(svcGetSite);
                SiteSnapshot svcMagSnap = SiteSnapshot.of(svcMagicSite);
                SiteSnapshot svcHitsSnap = SiteSnapshot.of(svcHitsSite);
                SiteSnapshot anonGetSnap = SiteSnapshot.of(anonGetSite);
                SiteSnapshot anonCntSnap = SiteSnapshot.of(anonCountSite);

                CyclicBarrier barrier = new CyclicBarrier(workerCount);
                List<Future<String>> futures = new ArrayList<>(workerCount);
                for (int w = 0; w < workerCount; w++) {
                    int wid = w;
                    futures.add(pool.submit(() -> {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        B1RequestContext ctx = new B1RequestContext(out);
                        ctx.shareCode(cache);
                        ctx.useHttpSapi();
                        barrier.await();
                        try {
                            String last = null;
                            for (int r = 0; r < 20; r++) {
                                out.reset();
                                ctx.restoreBootstrap(snapshot);
                                B1Object svc = (B1Object) ctx.globalValue("service");
                                svcGetSite.resolve(ctx, svc);
                                svcMagicSite.resolve(ctx, svc);
                                svcHitsSite.read(ctx, svc);
                                java.util.Map<String, String> server = new java.util.LinkedHashMap<>();
                                server.put("REQUEST_METHOD", "GET");
                                server.put("QUERY_STRING", "w=" + wid);
                                ctx.beginHttpRequest(server, System.getenv(), new byte[0], dir.toString());
                                Object res = ctx.runRequest(() -> B1Compiler.runScript(ctx, reqFile, 7500));
                                try {
                                    B1Object anon = (B1Object) ctx.globalValue("extraAnon");
                                    anonGetSite.resolve(ctx, anon);
                                    anonCountSite.read(ctx, anon);
                                    B1Object.release(ctx, res);
                                } finally {
                                    ctx.finishRequest();
                                }
                                last = out.toString(StandardCharsets.UTF_8);
                            }
                            return last;
                        } finally {
                            ctx.shutdown();
                            assertEquals(0, ctx.exitStatus());
                            assertEquals(0, ctx.liveDestructibleCount());
                            assertEquals(0, ctx.gcRootCount());
                        }
                    }));
                }
                for (int w = 0; w < workerCount; w++) {
                    String expected = "boot|" + (w + 1) + "|OK|1|boot:dyn:" + w + "|fresh-" + w + "|" + (w + 2) + "|1|A:hey:2";
                    assertEquals(expected, futures.get(w).get(), "freeze worker " + w);
                }

                // ZERO steady-state overwrites or extra allocations across all freeze workers!
                svcGetSnap.assertUnchanged(svcGetSite, "freeze svcGetSite[" + workerCount + "w]");
                svcMagSnap.assertUnchanged(svcMagicSite, "freeze svcMagicSite[" + workerCount + "w]");
                svcHitsSnap.assertUnchanged(svcHitsSite, "freeze svcHitsSite[" + workerCount + "w]");
                anonGetSnap.assertUnchanged(anonGetSite, "freeze anonGetSite[" + workerCount + "w]");
                anonCntSnap.assertUnchanged(anonCountSite, "freeze anonCountSite[" + workerCount + "w]");
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void megamorphicCapAndScopedGlobalVisibilityZeroSteadyStateWrites(@TempDir Path dir) throws Exception {
        StringBuilder php = new StringBuilder("<?php\n");
        for (int i = 0; i < 24; i++) {
            php.append("class Mega").append(i)
                    .append(" { public int $v = ").append(i)
                    .append("; private int $sec = ").append(i * 10)
                    .append("; public function id(): int { return ").append(i)
                    .append("; } public function __get(string $k): mixed { return $k === 'sec' ? $this->sec : null; }")
                    .append(" public function __call(string $m, array $a): string { return 'M").append(i).append(":' . $m; } }\n");
        }
        php.append("$all = [");
        for (int i = 0; i < 24; i++) {
            if (i > 0) php.append(", ");
            php.append("new Mega").append(i).append("()");
        }
        php.append("];\n");
        Path script = dir.resolve("mega24.php");
        Files.writeString(script, php.toString());

        B1CodeCache cache = new B1CodeCache();
        B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
        ctx.shareCode(cache);
        try {
            B1Object.release(ctx, B1Compiler.runScript(ctx, script, 7500));
            pl.codeloom.php.b1.runtime.B1Array all = (pl.codeloom.php.b1.runtime.B1Array) ctx.globalValue("all");

            B1MethodSite idSite = B1MethodSite.bootstrap(MethodHandles.lookup(), "mId",
                    B1MethodSite.class, "id", cache.symbols().of("id"));
            B1PropSite valSite = B1PropSite.bootstrap(MethodHandles.lookup(), "pV",
                    B1PropSite.class, "v", cache.symbols().of("v"));
            B1PropSite secSite = B1PropSite.bootstrap(MethodHandles.lookup(), "pSec",
                    B1PropSite.class, "sec", cache.symbols().of("sec"));

            // Saturate 16 slots (e0, e1, e2 + 13 in extra)
            for (int i = 0; i < 16; i++) {
                B1Object obj = (B1Object) all.valueAt(i);
                assertEquals((long) i, idSite.resolve(ctx, obj).invoke0(ctx, obj));
                assertEquals((long) i, valSite.read(ctx, obj));
                assertEquals((long) (i * 10), secSite.read(ctx, obj));
            }
            SiteSnapshot idSnap = SiteSnapshot.of(idSite);
            SiteSnapshot valSnap = SiteSnapshot.of(valSite);
            SiteSnapshot secSnap = SiteSnapshot.of(secSite);
            assertNotNull(idSnap.extraRef());
            assertEquals(13, idSnap.extraRef().length);
            assertEquals(13, valSnap.extraRef().length);
            assertEquals(13, secSnap.extraRef().length);

            // Access classes 0..23 repeatedly (past cap): results 100% exact, ZERO writes or reallocations!
            for (int r = 0; r < 10; r++) {
                for (int i = 0; i < 24; i++) {
                    B1Object obj = (B1Object) all.valueAt(i);
                    assertEquals((long) i, idSite.resolve(ctx, obj).invoke0(ctx, obj));
                    assertEquals((long) i, valSite.read(ctx, obj));
                    assertEquals((long) (i * 10), secSite.read(ctx, obj));
                }
            }
            idSnap.assertUnchanged(idSite, "megamorphic idSite");
            valSnap.assertUnchanged(valSite, "megamorphic valSite");
            secSnap.assertUnchanged(secSite, "megamorphic secSite");
        } finally {
            ctx.shutdown();
            assertEquals(0, ctx.exitStatus());
            assertEquals(0, ctx.liveDestructibleCount());
            assertEquals(0, ctx.gcRootCount());
        }
    }
}
