package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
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
 * W5-5.3: per-object CPU and allocation. Typed properties hold their values in the object's slots (a B1Ref only
 * once referenced, unset or readonly), a function with static variables keeps its other CVs in JVM locals, method
 * and slot lookups go through compact per-class tables with cached misses, __call targets and scoped
 * (protected/private) resolutions, and mixed / ?scalar parameter and return checks are inline. Expected outputs
 * are PHP 8.5.13's (src/test/resources/b1/w5_cpu_*.stdout).
 */
class W5CpuCachesTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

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
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount());
        return out.toString(StandardCharsets.UTF_8);
    }
    private static void fixture(String name) throws Exception {
        String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
        assertEquals(expected, runToEnd(FIXTURES.resolve(name + ".php"), null), name);
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runToEnd(FIXTURES.resolve(name + ".php"), cache), name + " (cached, first)");
        assertEquals(expected, runToEnd(FIXTURES.resolve(name + ".php"), cache), name + " (cached, warm)");
    }

    // ---------------------------------------------------------------- 1. inline typed properties

    /** Read before initialization, weak coercion and TypeError, readonly, isset/unset, &$obj->prop keeping the
     * type check on the reference, clone, get_object_vars, var_dump's uninitialized(int), serialize. */
    @Test void inlineTypedPropertiesMatchPhp() throws Exception { fixture("w5_cpu_typed"); }

    /** strict_types: no string to int coercion on a property write, int to float still widens. */
    @Test void inlineTypedPropertiesStrictMatchPhp() throws Exception { fixture("w5_cpu_typed_strict"); }

    /** An object whose typed properties hold scalars (or are uninitialized) holds nothing counted: dropping a
     * second holder of it buffers no possible cycle root, as for an untyped scalar object. */
    @Test void scalarTypedObjectsHoldNothingCounted(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("typed_scalars.php");
        Files.writeString(script, """
                <?php
                class P { public int $n = 0; public ?string $s = null; public float $f = 1; public bool $b = false; public int $later; }
                $keep = [];
                for ($i = 0; $i < 100; $i++) { $o = new P(); $o->n = $i; $o->s = "x$i"; $o->f = $i; $keep[] = $o; }
                unset($o);
                $cyclic = new stdClass(); $cyclic->self = $cyclic; unset($cyclic);
                """);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = run(script, null, out);
        assertEquals(1, ctx.gcRootCount(), "only the cycle's object is a possible root");
        ctx.shutdown();
        assertEquals(0, ctx.gcRootCount());
    }

    // ---------------------------------------------------------------- 2. static variables in JVM locals

    /** unset($s) detaches the local only, a by-reference return and a reference to the static, recursion, closure
     * copies, trait copies, inherited methods, and a fast function called both inside a Fiber and outside. */
    @Test void staticVariablesMatchPhp() throws Exception { fixture("w5_cpu_statics"); }

    /** A function with a static variable compiles to the fast (JVM-local) body. */
    @Test void staticVariableFunctionStaysFast() {
        IrUnit unit = PhpIrLowerer.lowerB1File("w5.php", """
                <?php
                function counter($step) { static $n = 0; $local = $step * 2; $n += $local; return $n; }
                """.getBytes(StandardCharsets.UTF_8), name -> false, name -> false);
        B1Cfg cfg = B1CfgLowerer.lower(unit.functions().stream().filter(f -> f.name().equals("counter")).findFirst().orElseThrow());
        assertTrue(B1Analysis.fastEligible(cfg));
        MethodModel run = null;
        for (MethodModel m : ClassFile.of().parse(B1ClassFileEmitter.measured(cfg, 7500).bytes()).methods())
            if (m.methodName().stringValue().equals("run")) run = m;
        assertNotNull(run);
        assertEquals(B1ClassFileEmitter.RUN3, run.methodTypeSymbol(), "run takes JVM-local arguments");
    }

    // ---------------------------------------------------------------- 3. dispatch caches and inline type checks

    /** Inline mixed and ?int/?string/?bool/?array/?float parameter and return checks, weak mode. */
    @Test void inlineNullableAndMixedChecksMatchPhp() throws Exception { fixture("w5_cpu_types"); }

    /** The same checks under strict_types. */
    @Test void inlineNullableAndMixedChecksStrictMatchPhp() throws Exception { fixture("w5_cpu_types_strict"); }

    /** __call, protected and private calls, and polymorphic sites over two conditional declarations of the same
     * class name, from concurrent workers sharing one code cache: each request sees its own declaration. */
    @Test void cachedDispatchAcrossConcurrentWorkersAndConditionalClasses() throws Exception {
        Path one = FIXTURES.resolve("w5_cpu_dispatch_one.php"), two = FIXTURES.resolve("w5_cpu_dispatch_two.php");
        String expectOne = Files.readString(FIXTURES.resolve("w5_cpu_dispatch_one.stdout"));
        String expectTwo = Files.readString(FIXTURES.resolve("w5_cpu_dispatch_two.stdout"));
        assertEquals(expectOne, runToEnd(one, null));
        assertEquals(expectTwo, runToEnd(two, null));

        int workers = 8, rounds = 6;
        CyclicBarrier together = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        B1CodeCache shared = new B1CodeCache();
        try {
            List<Future<List<String>>> runs = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                boolean first = w % 2 == 0;
                runs.add(pool.submit(() -> {
                    together.await();
                    List<String> outputs = new ArrayList<>();
                    for (int r = 0; r < rounds; r++) outputs.add(runToEnd((first ^ r % 2 == 1) ? one : two, shared));
                    return outputs;
                }));
            }
            for (int w = 0; w < workers; w++) {
                boolean first = w % 2 == 0;
                List<String> outputs = runs.get(w).get();
                for (int r = 0; r < rounds; r++)
                    assertEquals((first ^ r % 2 == 1) ? expectOne : expectTwo, outputs.get(r), "worker " + w + " round " + r);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** P1 regression: reentrant __toString() mutating or taking &ref to an inline typed slot during assignment. */
    @Test void reentrantToStringDuringInlineTypedAssignPreservesRefcountsAndAliases(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("reentrant_typed.php");
        Files.writeString(script, """
                <?php
                class D {
                    public function __construct(public string $n) {}
                    public function __destruct() { echo "dtor {$this->n}\\n"; }
                }
                class Box {
                    public string|array $p;
                    public string $s = 'init';
                }
                $b = new Box();
                $b->p = [new D('a')];
                $b->p = new class($b) {
                    public function __construct(private Box $b) {}
                    public function __toString(): string {
                        $this->b->p = [new D('b')];
                        return 'ok';
                    }
                };
                echo $b->p, "\\n";
                $alias = null;
                $b->s = new class($b) {
                    public function __construct(private Box $b) {}
                    public function __toString(): string {
                        $GLOBALS['alias'] = &$this->b->s;
                        return 'updated';
                    }
                };
                echo $b->s, '|', $alias, "\\n";
                """);
        assertEquals("dtor a\ndtor b\nok\nupdated|updated\n", runToEnd(script, new B1CodeCache()));
    }
}
