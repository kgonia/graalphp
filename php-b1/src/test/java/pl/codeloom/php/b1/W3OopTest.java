package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W3-4a: PHP's object model on B1. The fixtures (src/test/resources/b1/w3_4a_*.php) print PHP 8.5.13's
 * output byte for byte (their .stdout comes from the reference container): inheritance, abstract and final, interfaces
 * and their class_implements() order, traits with insteadof/as, class constants, static properties and late static
 * binding, private property mangling, dynamic property names, (object) and (array) casts, instanceof, typed
 * parameters and catch hierarchies, the magic hooks with their recursion guards, __invoke, clone and __clone,
 * ArrayAccess, Iterator and IteratorAggregate in foreach, Countable, Stringable, and spl_autoload_register.
 */
class W3OopTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    /** Runs a fixture at B1's language level under the reference container's path, as verify-b1-standalone does:
     * its output (a compile fatal's diagnostic included) and whether it ended in a fatal error. */
    private static String run(String name, boolean[] fatal) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        // the autoloaders include files next to the fixture: /fixtures names the fixture directory
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        try {
            var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
            fatal[0] = ctx.endedUncaught();
        } catch (PhpCompileFatal compileFatal) {
            out.write(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
            fatal[0] = true;
            return out.toString(StandardCharsets.UTF_8);
        }
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void fixture(String name) throws IOException {
        boolean[] fatal = new boolean[1];
        assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run(name, fatal), name);
        assertEquals(name.startsWith("w3_4a_fatal_"), fatal[0], name + ": ends in a fatal error");
    }

    // ---------------------------------------------------------------- fixtures (byte-identical to PHP 8.5.13)

    /** extends, abstract classes and methods, interface constants, parent::, private slots per declaring class. */
    @Test void inheritanceMatchesPhp() throws IOException { fixture("w3_4a_inherit"); }
    /** Instantiating abstract classes, interfaces and traits; a concrete class through all three. */
    @Test void abstractInterfaceAndTraitInstantiationMatchPhp() throws IOException { fixture("w3_4a_abstract"); }
    /** class_implements() lists interfaces in zend_do_implement_interfaces' order; __toString adds Stringable. */
    @Test void interfaceOrderMatchesPhp() throws IOException { fixture("w3_4a_interfaces"); }
    /** Static properties, class constants, LSB (static::, forwarding parent::), traits with insteadof/as, class builtins. */
    @Test void staticsConstantsLsbAndTraitsMatchPhp() throws IOException { fixture("w3_4a_statics"); }
    /** Private property mangling in var_dump/(array)/serialize/get_object_vars, dynamic names, (object) casts, ==. */
    @Test void propertiesCastsAndComparisonMatchPhp() throws IOException { fixture("w3_4a_props"); }
    /** Constructor property promotion. */
    @Test void promotedPropertiesMatchPhp() throws IOException { fixture("w3_4a_promoted"); }
    /** __get/__set/__isset/__unset with their guards, __call/__callStatic, typed and unset properties. */
    @Test void magicHooksMatchPhp() throws IOException { fixture("w3_4a_magic"); }
    /** clone and __clone, multi-catch and catch hierarchies, class types, static return types, dynamic instanceof. */
    @Test void cloneCatchAndClassTypesMatchPhp() throws IOException { fixture("w3_4a_clone_catch"); }
    /** ArrayAccess, Countable, Iterator/IteratorAggregate in foreach, foreach over properties, __invoke, iterator_*(). */
    @Test void splInterfacesMatchPhp() throws IOException { fixture("w3_4a_spl"); }
    /** A foreach iterator takes an object handle (zend_iterator_init), freed after the object it iterates. */
    @Test void iteratorObjectIdsMatchPhp() throws IOException { fixture("w3_4a_iterator_ids"); }
    /** spl_autoload_register on new, extends, implements, use, ::, class_exists, unserialize; prepend and throws. */
    @Test void autoloadingMatchesPhp() throws IOException { fixture("w3_4a_autoload"); }
    /** A static property's constant-expression default is evaluated on the class's first use, parents first. */
    @Test void staticDefaultsAreEvaluatedOnFirstUse() throws IOException { fixture("w3_4a_static_defaults"); }

    @Test void closuresKeepTheCalledClassAndUnknownScopesFailAtRunTime() throws IOException { fixture("w3_4a_closure_scope"); }

    @Test void linkFatalsMatchPhp() throws IOException {
        for (String name : new String[]{"final_class", "final_method", "abstract", "interface", "visibility",
                "trait_conflict", "property_visibility", "missing_parent", "uncaught", "illegal_class_name",
                "self_param", "iface_return", "uncaught_dtor", "implicit_override", "promoted_implicit_null",
                "shutdown_dtor_throw", "uncaught_trace_dtor"}) fixture("w3_4a_fatal_" + name);
    }

    /** P0-1: parent private method shadowed by child/grandchild/trait public method resolves to parent in parent scope. */
    @Test void privateMethodShadowingMatchesPhp() throws IOException { fixture("w3_4a_private_shadow"); }
    /** P0-2: covariant returns and contravariant parameters across hierarchy, interfaces, unions, iterable, object, callable. */
    @Test void varianceMatchesPhp() throws IOException { fixture("w3_4a_variance"); }
    /** P0-3: instance, static and inherited properties typed self or parent accept valid values and format resolved errors. */
    @Test void selfAndParentPropertiesMatchPhp() throws IOException { fixture("w3_4a_self_prop"); }
    /** P0-4: fresh objects from __get and ArrayAccess::offsetGet destruct at expression/statement end (D17). */
    @Test void magicTemporaryDestructorsMatchPhp() throws IOException { fixture("w3_4a_magic_dtor"); }
    /** P1-2: protected methods are callable from sibling subclasses sharing the declaring root. */
    @Test void siblingProtectedMethodMatchesPhp() throws IOException { fixture("w3_4a_sibling_protected"); }
    /** P1-3: abstract and interface methods appear in reflection builtins and raise Cannot call abstract method. */
    @Test void abstractAndInterfaceMethodsMatchPhp() throws IOException { fixture("w3_4a_abstract_reflection"); }
    /** P1-4: yield from delegates over Iterator and IteratorAggregate with D17 teardown on throw and close. */
    @Test void yieldFromIteratorsMatchPhp() throws IOException { fixture("w3_4a_yield_from_iter"); }
    /** Targeted P2s: is_callable __callStatic, defined Class::CONST, trait order, numeric prop foreach, key() throw D17, iterable display, isset missing class. */
    @Test void targetedP2FixesMatchPhp() throws IOException { fixture("w3_4a_p2_fixes"); }
    /** N-P0 + N-P1a: implicitly nullable parameters (T $a = null) across functions, methods, closures, overrides + PHP 8.5 deprecation. */
    @Test void implicitNullableParametersMatchPhp() throws IOException { fixture("w3_4a_implicit_nullable"); }
    /** R2 P2-a, P2-d, P2-e: protected __construct sibling scope, is_callable private shadow, call_user_func __callStatic fallback. */
    @Test void roundTwoP2FixesMatchPhp() throws IOException { fixture("w3_4a_r2_p2_fixes"); }

    /** Multi-request string callables ($f(5), call_user_func, call_user_func_array, array_map) across 4 requests on one compiled unit. */
    @Test void multiRequestStringCallablesInvokeRightFunction() throws Exception {
        String source = """
                <?php
                function hold($x) { echo "hold $x\\n"; return $x * 2; }
                function run() {
                    $f = "hold";
                    $a = $f(5);
                    $b = call_user_func("hold", 6);
                    $c = call_user_func_array("hold", [7]);
                    $d = array_map("hold", [8]);
                    echo "s35 $a $b $c {$d[0]}\\n";
                    return 1;
                }
                run();
                echo "end\\n";
                """;
        String expected = "hold 5\nhold 6\nhold 7\nhold 8\ns35 10 12 14 16\nend\n";
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);

        // 1. Direct file.install(ctx) across 4 requests (without B1CodeCache)
        var firstOut = new ByteArrayOutputStream();
        var firstCtx = new B1RequestContext(firstOut);
        B1Compiler.CompiledFile compiled = B1Compiler.compileB1(
                PhpIrLowerer.lowerB1File("/fixtures/multi_str_call.php", bytes, f -> false, c -> false), firstCtx, 7500);
        firstCtx.runCliScript(compiled.entry());
        assertEquals(expected, firstOut.toString(StandardCharsets.UTF_8), "request 1 (no cache)");
        assertEquals(0, firstCtx.liveDestructibleCount());
        for (int req = 2; req <= 4; req++) {
            var out = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(out);
            compiled.install(ctx);
            ctx.runCliScript(compiled.entry());
            assertEquals(expected, out.toString(StandardCharsets.UTF_8), "request " + req + " (no cache)");
            assertEquals(0, ctx.liveDestructibleCount());
        }

        // 2. Shared B1CodeCache across 4 requests
        var cache = new B1CodeCache();
        B1Compiler.CompiledFile cached = null;
        for (int req = 1; req <= 4; req++) {
            var out = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(out);
            ctx.shareCode(cache);
            if (cached == null) {
                cached = B1Compiler.compileB1(
                        PhpIrLowerer.lowerB1File("/fixtures/multi_str_call_cached.php", bytes, f -> false, c -> false), ctx, 7500);
            } else {
                cached.install(ctx);
            }
            ctx.runCliScript(cached.entry());
            assertEquals(expected, out.toString(StandardCharsets.UTF_8), "request " + req + " (cached)");
            assertEquals(0, ctx.liveDestructibleCount());
        }

        // 3. B1Main CLI with repetitions = 4
        Path tmp = Files.createTempFile("b1-w34a-multi-str-", ".php");
        try {
            Files.write(tmp, bytes);
            String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String cp = System.getProperty("java.class.path");
            Process proc = new ProcessBuilder(javaBin, "-Db1.extended=true", "-cp", cp,
                    "pl.codeloom.php.b1.B1Main", tmp.toString(), "/fixtures/multi_str.php", "7500", "4")
                    .start();
            String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = proc.waitFor();
            assertEquals(0, exit, "B1Main exit " + exit + ":\n" + stderr);
            assertEquals(expected.repeat(4), stdout);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** P0-2: when a signature's subtype relation depends on an unloaded class, B1 declines cleanly rather than guessing. */
    @Test void unloadedClassVarianceDeclinesCleanly() {
        var ctx = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        try {
            assertThrows(B1RequestContext.Unsupported.class, () -> runEntry(ctx, script(ctx, "unloaded.php", """
                    <?php
                    class Base {}
                    class P { function f(): Base { return new Base; } }
                    class Q extends P { function f(): UnloadedChild { return new Base; } }
                    """)));
        } finally {
            ctx.shutdown();
        }
    }

    /** P0-4: 20,000-iteration loop returning fresh 100 KB objects from __get and offsetGet must not OOM under -Xmx256m. */
    @Test void magicTemporariesDoNotOomUnder256m() throws Exception {
        Path tmp = Files.createTempFile("b1-w34a-oom-", ".php");
        try {
            Files.writeString(tmp, """
                    <?php
                    class Big {
                        public string $pad;
                        public function __construct(int $i) { $this->pad = str_repeat('x', 100000); }
                    }
                    class Magic {
                        public function __get(string $name): Big { return new Big(1); }
                    }
                    class Bag implements ArrayAccess {
                        public function offsetExists($k): bool { return true; }
                        public function offsetGet($k): mixed { return new Big((int)$k); }
                        public function offsetSet($k, $v): void {}
                        public function offsetUnset($k): void {}
                    }
                    function loopWork(): int {
                        $m = new Magic;
                        $a = new Bag;
                        $total = 0;
                        for ($i = 0; $i < 20000; $i++) {
                            $total += strlen($m->x->pad) + strlen($a[$i]->pad);
                        }
                        return $total;
                    }
                    echo loopWork(), "\\n";
                    """, StandardCharsets.UTF_8);
            String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String cp = System.getProperty("java.class.path");
            Process proc = new ProcessBuilder(javaBin, "-Xmx256m", "-Db1.extended=true", "-cp", cp,
                    "pl.codeloom.php.b1.B1Main", tmp.toString())
                    .start();
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = proc.waitFor();
            assertEquals(0, exit, "Expected 0 exit under -Xmx256m, got " + exit + ":\nstdout:\n" + output + "\nstderr:\n" + err);
            assertEquals("4000000000\n", output.replace("\r\n", "\n"));
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    // ---------------------------------------------------------------- request isolation

    private static B1Callable script(B1RequestContext ctx, String name, String source) {
        return B1Compiler.compileB1(PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8),
                f -> false, c -> false), ctx, 7500).entry();
    }

    private static void runEntry(B1RequestContext ctx, B1Callable entry) {
        B1Object.release(ctx, entry.invoke0(ctx, null));
    }

    /**
     * Static properties, autoloaders and evaluated class constants are a request's data: restoreFrom starts the next
     * request from the snapshot's static properties with no autoloaders, and two contexts never see each other's.
     */
    @Test void staticPropertiesAndAutoloadersAreRequestData() {
        String declare = """
                <?php
                class Counter { public static $n = 0; public static $log = []; const START = 10; }
                class Loader { public $tag = 'loader'; function __destruct() { echo "loader freed;"; } }
                """;
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "declare.php", declare));
        runEntry(seed, script(seed, "seed.php", "<?php\nCounter::$n = 5;\nCounter::$log[] = 'seed';\n"));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var otherOut = new ByteArrayOutputStream();
        var other = new B1RequestContext(otherOut);
        runEntry(ctx, script(ctx, "declare.php", declare));
        runEntry(other, script(other, "declare.php", declare));
        B1Callable mutate = script(ctx, "mutate.php", """
                <?php
                Counter::$n += 100;
                Counter::$log[] = 'mutated';
                $loader = new Loader;
                spl_autoload_register(function ($c) use ($loader) { echo "load $c;"; });
                class_exists('Nope');
                """);
        B1Callable report = script(ctx, "report.php", """
                <?php
                echo Counter::$n, ' ', implode(',', Counter::$log), ' ', Counter::START, ' ',
                    count(spl_autoload_functions()), ' ', var_export(class_exists('Counter'), true), ";";
                """);
        B1Callable otherReport = script(other, "report.php", """
                <?php
                echo Counter::$n, count(spl_autoload_functions());
                """);
        for (int round = 0; round < 2; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, report);
            runEntry(ctx, mutate);
            runEntry(ctx, report);
        }
        ctx.restoreFrom(snapshot);
        runEntry(ctx, report);
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());

        other.restoreFrom(snapshot);
        runEntry(other, otherReport);
        other.shutdown();

        String fresh = "5 seed 10 0 true;";
        String round = fresh + "load Nope;105 seed,mutated 10 1 true;loader freed;";
        assertEquals(round.repeat(2) + fresh, out.toString(StandardCharsets.UTF_8));
        assertEquals(0, other.liveDestructibleCount());
        assertEquals("50", otherOut.toString(StandardCharsets.UTF_8), "the other context saw neither the mutation nor the autoloader");
    }

    @Test
    void plainThisIsKeyedByMethodIdNotClassName() {
        String source = """
                <?php
                interface I {}
                class D { function __destruct() { echo "dtor\\n"; } }
                class C { function __get($n) { return new D; }
                          function r() { $x = $this->zz; $x = null; echo "after null\\n"; } }
                (new C)->r(); echo "end\\n";
                return;
                final class C implements I { public $p; }
                """;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        runEntry(ctx, script(ctx, "dupname.php", source));
        ctx.shutdown();
        assertEquals("dtor\nafter null\nend\n", out.toString(StandardCharsets.UTF_8));
        assertEquals(0, ctx.liveDestructibleCount());
    }
}
