package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Code;
import pl.codeloom.php.b1.runtime.B1LazyCallable;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * W5-5.1: lazily linked units. A function's hidden class is defined by its first call; call sites that cache a
 * resolution keep the linked callable, while PHP keeps seeing the stub (statics, callables, Reflection). A fast
 * function's calls inside a fiber run its fiber body, a class linked by the first such call. Cached units' classes
 * are strong, eval()'s stay unloadable.
 */
class W5LazyEmitTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static IrUnit unit(String name, String source) {
        return PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
    }

    /** Runs a fixture at B1's language level, lazily or eagerly linked, under the reference container's path. */
    private static String fixture(String name, boolean eager) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        String logical = "/fixtures/" + name + ".php";
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        ctx.setArgv(logical, List.of());
        IrUnit unit = PhpIrLowerer.lowerB1File(logical, source, f -> false, c -> false);
        B1Compiler.CompiledFile file = eager ? B1Compiler.compileB1Eager(unit, ctx, 7500) : B1Compiler.compileB1(unit, ctx, 7500);
        ctx.runCliScript(file.entry());
        assertEquals(0, ctx.exitStatus(), name);
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    /** One function before and after its first call (statics, first-class callables, Reflection, arguments moved
     * through string calls and callbacks, #[\NoDiscard], trait copies, closures' statics), byte-identical to PHP
     * 8.5.13 linked lazily and eagerly. */
    @Test void identityFixtureMatchesPhp() throws IOException {
        String expected = Files.readString(FIXTURES.resolve("w5_lazy_identity.stdout"));
        assertEquals(expected, fixture("w5_lazy_identity", false));
        assertEquals(expected, fixture("w5_lazy_identity", true));
    }

    /** Fiber::suspend across nested calls, a function called normally first and inside a fiber later (and the
     * reverse), three fixed arguments, defaults, by-reference parameters and a cycle parked with a fiber. */
    @Test void fiberFixtureMatchesPhp() throws IOException {
        String expected = Files.readString(FIXTURES.resolve("w5_lazy_fibers.stdout"));
        assertEquals(expected, fixture("w5_lazy_fibers", false));
        assertEquals(expected, fixture("w5_lazy_fibers", true));
    }

    private static final String FIVE = """
            <?php
            function f1() { return 1; }
            function f2($a) { return $a + 2; }
            function f3() { return 3; }
            function f4() { return 4; }
            function f5() { return 5; }
            echo f2(1), f2(2), "\\n";
            """;

    /** Only the file body is linked with the unit; a function's class is defined by its first call, once. */
    @Test void uncalledFunctionsAreNotDefined() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        B1Compiler.CompiledFile file = B1Compiler.compileB1(unit("/t/five.php", FIVE), ctx, 7500);
        assertEquals(1, file.lintedClasses(), "the file body only");
        for (String name : List.of("f1", "f2", "f3", "f4", "f5"))
            assertInstanceOf(B1LazyCallable.class, file.functions().get(name), name);
        ctx.runCliScript(file.entry());
        assertEquals("34\n", out.toString(StandardCharsets.UTF_8));
        assertEquals(2, file.lintedClasses(), "the file body and f2, defined once for its two calls");
        assertEquals(2, ctx.lintedClasses());
        assertTrue(file.methods().stream().anyMatch(m -> m.function().equals("f2")));
        assertTrue(file.methods().stream().noneMatch(m -> m.function().equals("f1")));

        B1Compiler.CompiledFile eager = B1Compiler.compileB1Eager(unit("/t/five.php", FIVE), new B1RequestContext(out), 7500);
        assertEquals(6, eager.lintedClasses());
        assertFalse(eager.functions().get("f1") instanceof B1LazyCallable);
    }

    /** A call site caches the linked callable (no pass through the stub), whose canonical callable is the stub
     * the function table holds; the stub links it once. */
    @Test void callSitesKeepTheLinkedCallable() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        B1Compiler.CompiledFile file = B1Compiler.compileB1(unit("/t/five.php", FIVE), ctx, 7500);
        ctx.runCliScript(file.entry());
        B1Callable stub = file.functions().get("f2");
        B1Callable site = B1RequestContext.function(ctx, "f2", ctx.symbols().of("f2"));
        assertFalse(site instanceof B1LazyCallable, "the site holds the linked callable");
        assertSame(stub, site.canonical());
        assertSame(site, stub.linked(ctx));
        assertSame(stub, stub.canonical());
        assertSame(stub, B1RequestContext.function(ctx, "f2"), "the table keeps the stub");
        assertSame(site, ctx.callable("f2"), "a callback resolves to the linked callable");
        assertSame(site, ctx.callable("\\f2"));
        assertEquals(stub.display, site.display);
        assertEquals(stub.declaredLine, site.declaredLine);
    }

    /** Workers sharing a code cache race on first calls: each function's class is defined once, every stub links
     * one callable, and every request prints PHP's output. */
    @Test void concurrentFirstCallsLinkOnce(@TempDir Path dir) throws Exception {
        StringBuilder php = new StringBuilder("<?php\n");
        StringBuilder expected = new StringBuilder();
        int functions = 40;
        for (int i = 0; i < functions; i++) {
            php.append("function g").append(i).append("($x) { static $n = 0; $n++; return $x * ").append(i).append(" + $n; }\n");
        }
        php.append("$s = 0;\nfor ($i = 0; $i < 3; $i++) {\n");
        for (int i = 0; i < functions; i++) php.append("  $s += g").append(i).append("($i);\n");
        php.append("}\necho $s, \"\\n\";\n");
        long sum = 0;
        for (int round = 0; round < 3; round++) for (int i = 0; i < functions; i++) sum += (long) round * i + (round + 1);
        expected.append(sum).append('\n');
        Path script = dir.resolve("race.php");
        Files.writeString(script, php.toString());

        int workers = 8;
        B1CodeCache cache = new B1CodeCache();
        CyclicBarrier start = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<String>> runs = new ArrayList<>();
            for (int w = 0; w < workers; w++) runs.add(pool.submit(() -> {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                B1RequestContext ctx = new B1RequestContext(out);
                ctx.shareCode(cache);
                start.await();
                B1Compiler.runScript(ctx, script, 7500);
                ctx.shutdown();
                return out.toString(StandardCharsets.UTF_8);
            }));
            for (Future<String> run : runs) assertEquals(expected.toString(), run.get());
        } finally { pool.shutdownNow(); }
        assertEquals(1, cache.size());
        assertEquals(1 + functions, cache.hiddenClasses(), "the file body and each function, once");

        // one stub linked by many threads at once: one class, one linked callable
        B1CodeCache shared = new B1CodeCache();
        B1RequestContext owner = new B1RequestContext(new ByteArrayOutputStream());
        owner.shareCode(shared);
        B1Compiler.CompiledFile file = B1Compiler.compileB1(unit("/t/five.php", FIVE), owner, 7500);
        B1Callable stub = file.functions().get("f3");
        CyclicBarrier together = new CyclicBarrier(workers);
        ExecutorService linkers = Executors.newFixedThreadPool(workers);
        try {
            List<Future<B1Callable>> linked = new ArrayList<>();
            for (int w = 0; w < workers; w++) linked.add(linkers.submit(() -> {
                B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
                ctx.shareCode(shared);
                together.await();
                return stub.linked(ctx);
            }));
            Set<B1Callable> distinct = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Future<B1Callable> f : linked) distinct.add(f.get());
            assertEquals(1, distinct.size());
        } finally { linkers.shutdownNow(); }
        assertEquals(2, file.lintedClasses(), "the file body and f3");
    }

    /** A trait method's copies are functions of their own: each links its own callable of the one class. */
    @Test void copiesLinkTheirOwnCallable() {
        B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Compiler.CompiledFile file = B1Compiler.compileB1(unit("/t/five.php", FIVE), ctx, 7500);
        B1Callable stub = file.functions().get("f4");
        B1Callable copy = stub.copyFor("x", "X::f4", 1, false);
        assertInstanceOf(B1LazyCallable.class, copy);
        B1Callable linked = stub.linked(ctx);
        B1Callable copyLinked = copy.linked(ctx);
        assertNotSame(linked, copyLinked);
        assertSame(linked.getClass(), copyLinked.getClass(), "one class per function");
        assertEquals("X::f4", copyLinked.display);
        assertSame(copy, copyLinked.canonical());
        B1Callable late = stub.copyFor("y", "Y::f4", 1, false);
        assertInstanceOf(B1LazyCallable.class, late, "a copy made after the stub linked is a stub of its own");
        assertEquals("Y::f4", late.linked(ctx).display);
        assertEquals(2, file.lintedClasses());
    }

    /** A cached unit's classes are strong, defined in their cache's own class loader: they share its data, stay
     * while the cache does and are unloaded with it. An eval()'s and an uncached unit's stay weak, so the JVM
     * unloads them once their unit is unreachable. */
    @Test void cachedClassesAreStrongEvalStaysWeak(@TempDir Path dir) throws IOException {
        Path script = dir.resolve("strong.php");
        Files.writeString(script, """
                <?php
                function kept() { return 1; }
                echo kept(), eval('return 2;'), "\\n";
                """);
        B1CodeCache cache = new B1CodeCache();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        B1Compiler.runScript(ctx, script, 7500);
        assertEquals("12\n", out.toString(StandardCharsets.UTF_8));
        B1Compiler.CompiledFile cached = null, evaluated = null;
        for (B1Compiler.CompiledFile file : cache.files()) {
            if (file.functions().containsKey("kept")) cached = file;
            else evaluated = file;
        }
        assertNotNull(cached);
        assertNotNull(evaluated);
        assertTrue(cached.strong());
        assertFalse(evaluated.strong(), "an eval()'s unit stays weak in a cache too");
        assertFalse(B1Compiler.compileB1(unit("/t/five.php", FIVE), new B1RequestContext(out), 7500).strong());

        WeakReference<Class<?>> strongClass = new WeakReference<>(cached.functions().get("kept").linked(ctx).getClass());
        assertTrue(strongClass.get().isHidden());
        WeakReference<Class<?>> evalClass = evalFunctionClass();
        for (int i = 0; i < 20 && evalClass.get() != null; i++) {
            System.gc();
            try { Thread.sleep(20); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        }
        assertNull(evalClass.get(), "an unreachable eval()'s class is unloaded");
        assertNotNull(strongClass.get(), "a strong hidden class stays while its cache does");
        assertNotSame(ClassLoader.getSystemClassLoader(), strongClass.get().getClassLoader(), "the cache's own loader");
        assertSame(strongClass.get().getClassLoader(), cache.definer().lookupClass().getClassLoader());
        ctx.shutdown();
        ctx = null;
        cached = null;
        evaluated = null;
        cache = null;
        for (int i = 0; i < 50 && strongClass.get() != null; i++) {
            System.gc();
            try { Thread.sleep(20); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        }
        assertNull(strongClass.get(), "a cache's classes are unloaded with it");
    }
    private static WeakReference<Class<?>> evalFunctionClass() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.runCliScript(B1Compiler.compileB1(unit("/t/eval.php", """
                <?php
                eval('function evaluated() { return 41; }');
                echo evaluated() + 1, "\\n";
                """), ctx, 7500).entry());
        assertEquals("42\n", out.toString(StandardCharsets.UTF_8));
        Class<?> cls = B1RequestContext.function(ctx, "evaluated").linked(ctx).getClass();
        assertTrue(cls.isHidden());
        ctx.shutdown();
        return new WeakReference<>(cls);
    }
    /** The linked callable takes every metadata field of its stub (B1Callable.adopt): a field added later must be
     * adopted too, or listed here as one linking computes. */
    @Test void adoptTakesEveryMetadataField() throws Exception {
        Set<String> notAdopted = Set.of("byRef", "locals", "consumes", "unreleasedParams", "origin", "traceMeta");
        B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Compiler.CompiledFile file = B1Compiler.compileB1(unit("/t/five.php", FIVE), ctx, 7500);
        B1Callable from = file.functions().get("f1").copyFor("s", "S::f1", 2, true);
        B1Callable into = file.functions().get("f5").linked(ctx);
        Set<String> seen = new HashSet<>();
        int n = 0;
        for (Field field : B1Callable.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || notAdopted.contains(field.getName())) continue;
            field.setAccessible(true);
            Object value = field.getType() == boolean.class ? !(Boolean) field.get(into)
                    : field.getType() == B1Code.class ? file.functions().get("f2").functionCode
                    : distinct(field.getType(), ++n);
            assertNotEquals(field.get(into), value, field.getName());
            field.set(from, value);
            seen.add(field.getName());
        }
        into.adopt(from);
        for (Field field : B1Callable.class.getDeclaredFields()) {
            if (!seen.contains(field.getName())) continue;
            assertEquals(field.get(from), field.get(into), field.getName());
        }
        assertTrue(seen.contains("display") && seen.contains("functionCode") && seen.contains("siblings"));
    }
    private static Object distinct(Class<?> type, int n) {
        if (type == int.class) return 1000 + n;
        if (type == String.class) return "v" + n;
        if (type == BitSet.class) { BitSet b = new BitSet(); b.set(n); return b; }
        if (type == List.class) return List.of("v" + n);
        if (type == Map.class) return Map.of(n, "v");
        if (type == B1Callable[].class) return new B1Callable[n];
        throw new AssertionError("no distinct value for " + type);
    }

    private static String run(String name, String source) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.runCliScript(B1Compiler.compileB1(unit("/t/" + name, source), ctx, 7500).entry());
        assertEquals(0, ctx.exitStatus(), name);
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    /** P0 regression: B1ArgCollector must clear ctx.moved and release owned args when attributedEntry throws after handOff. */
    @Test void argCollectorClearsMovedAfterLazyHandOffThrow() {
        String out = run("p0_arg_collector.php", """
                <?php
                class D {
                    public function __construct(public string $name) {}
                    public function __destruct() { echo "destruct {$this->name}\\n"; }
                }
                class Foo {
                    #[\\Deprecated]
                    public static function bar($x) { echo "bar {$x->name}\\n"; }
                }
                set_error_handler(fn($e, $m) => throw new RuntimeException($m));
                try { Foo::bar(x: new D('arg1')); } catch (RuntimeException $e) { echo "caught\\n"; }
                restore_error_handler();
                $d2 = new D('keep-me');
                @call_user_func_array('Foo::bar', [$d2]);
                echo "alive {$d2->name}\\n";
                unset($d2);
                """);
        assertEquals("destruct arg1\ncaught\nbar keep-me\nalive keep-me\ndestruct keep-me\n", out);
    }

    /** P1 regression: spl_autoload_register/unregister must treat stub and linked callables as equal. */
    @Test void splAutoloadTreatsStubAndLinkedAsEqual() {
        String out = run("p1_autoload_eq.php", """
                <?php
                class MyLoader { public static function load($c) {} }
                class Inv { public function __invoke($c) {} }
                $inv = new Inv();
                spl_autoload_register('MyLoader::load');
                spl_autoload_register([MyLoader::class, 'load']);
                echo count(spl_autoload_functions()), "\\n";
                var_dump(spl_autoload_unregister([MyLoader::class, 'load']));
                echo count(spl_autoload_functions()), "\\n";
                spl_autoload_register($inv);
                spl_autoload_register([$inv, '__invoke']);
                echo count(spl_autoload_functions()), "\\n";
                var_dump(spl_autoload_unregister([$inv, '__invoke']));
                echo count(spl_autoload_functions()), "\\n";
                """);
        assertEquals("1\nbool(true)\n0\n1\nbool(true)\n0\n", out);
    }
}
