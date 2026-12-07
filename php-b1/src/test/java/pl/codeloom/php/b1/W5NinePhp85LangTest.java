package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
 * Milestone B1 W5-9b: the PHP 8.4/8.5 property model and language pack. Property hooks (parent::$p::get(), final
 * and private hooks, hooks before magic), interface and abstract properties, asymmetric visibility and hooks on
 * promoted parameters, #[\DelayedTargetValidation], closures and first-class callables in constant expressions,
 * dynamic class constant fetches and the reserved class names. Every fixture (src/test/resources/b1/w5_9_*.php)
 * has its .stdout captured from the pinned php:8.5.13-cli (mounted at /fixtures) and must match byte for byte;
 * the compile fatals are that binary's texts.
 */
class W5NinePhp85LangTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static String run(String file, byte[] source) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        Path real = FIXTURES.resolve(file);
        if (Files.exists(real)) ctx.markIncluded(real.toRealPath().toString());
        var unit = PhpIrLowerer.lowerB1File("/fixtures/" + file, source, f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount(), file);
        assertEquals(0, ctx.gcRootCount(), file);
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    private static String run(String code) throws IOException {
        return run("w5_9_inline.php", code.getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "w5_9_hooks",
            "w5_9_interface_abstract",
            "w5_9_dynamic_const",
            "w5_9_attributes",
            "w5_9_const_closures"
    })
    void fixtureMatchesPhp(String name) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        String expected = Files.readString(FIXTURES.resolve(name + ".stdout"), StandardCharsets.ISO_8859_1);
        assertEquals(expected, run(name + ".php", source), name);
    }

    // ------------------------------------------------------------------ compile-time fatals (php:8.5.13-cli's texts)

    @ParameterizedTest
    @CsvSource(delimiterString = "~~", value = {
            "<?php class A extends static {}~~Cannot use \"static\" as class name, as it is reserved",
            "<?php class A implements self {}~~Cannot use \"self\" as interface name, as it is reserved",
            "<?php class A { use parent; }~~Cannot use \"parent\" as trait name, as it is reserved",
            "<?php class bool {}~~Cannot use \"bool\" as a class name as it is reserved",
            "<?php enum mixed {}~~Cannot use \"mixed\" as an enum name as it is reserved",
            "<?php class A { const C = function () {}; }~~Closures in constant expressions must be static",
            "<?php class A { const C = static function () use ($x) {}; }~~Cannot use(...) variables in constant expression",
            "<?php class A { const C = $f(...); }~~Cannot use dynamic function name in constant expression",
            "<?php class A { const C = static::f(...); }~~\"static\" is not allowed in compile-time constants",
            "<?php class A { const C = A::$f(...); }~~Cannot use dynamic method name in constant expression",
            "<?php const C = function () {};~~Closures in constant expressions must be static",
            "<?php class A { public $p { get => parent::$q::get(); } }~~Must not use parent::$q::get() in a different property ($p)",
            "<?php class A { public $p { get => parent::$p::set(1); } }~~Must not use parent::$p::set() in a different property hook (get)",
            "<?php class A { public function f() { return parent::$p::get(); } }~~Must not use parent::$p::get() outside a property hook",
            "<?php class A { public function f() { return parent::$p::foo(); } }~~Cannot use \"parent\" when current class scope has no parent",
            "<?php class A { public $p { #[NoDiscard] get => 1; } }~~#[\\NoDiscard] is not supported for property hooks",
            "<?php #[Attribute] function f() {}~~Attribute \"Attribute\" cannot target function (allowed targets: class)",
            "<?php #[Deprecated] class A {}~~Cannot apply #[\\Deprecated] to class A",
            "<?php function f() { ++f(); }~~Can't use function return value in write context",
            "<?php class A { public function f() { $this->g()++; } }~~Can't use method return value in write context"
    })
    void compileFatals(String code, String message) {
        PhpCompileFatal fatal = assertThrows(PhpCompileFatal.class,
                () -> PhpIrLowerer.lowerB1File("/fixtures/fatal.php", code.getBytes(StandardCharsets.UTF_8), f -> false, c -> false));
        assertEquals(message, fatal.getMessage());
    }

    // ------------------------------------------------------------------ runtime behaviour the fixtures do not pin

    @Test
    void delayedTargetValidationDefersTheTargetError() throws IOException {
        assertEquals("ok|Attribute \"NoDiscard\" cannot target class (allowed targets: function, method)\n",
                run("<?php #[DelayedTargetValidation] #[NoDiscard] class C {} echo 'ok|';"
                        + " try { (new ReflectionClass('C'))->getAttributes()[1]->newInstance(); }"
                        + " catch (Error $e) { echo $e->getMessage(), \"\\n\"; }"));
    }

    @Test
    void parentHookOfAPlainPropertyReadsAndWritesTheBackingValue() throws IOException {
        assertEquals("1|5|5\n", run("<?php class P { public int $n = 1; }"
                + " class C extends P { public int $n = 1 { get => parent::$n::get(); set { parent::$n::set($value + 1); } } }"
                + " $c = new C; echo $c->n, '|'; $c->n = 4; echo $c->n, '|', (new ReflectionProperty(P::class, 'n'))->getValue($c), \"\\n\";"));
    }

    @Test
    void hookedPropertyNeverReachesMagicSet() throws IOException {
        assertEquals("hook\n", run("<?php class C { public $p { set { echo \"hook\\n\"; } }"
                + " public function __set($n, $v) { echo \"magic\\n\"; } } $c = new C; $c->p = 1;"));
    }

    @Test
    void literalClassConstantNamesWithDynamicFetch() throws IOException {
        assertEquals("C|C|v\n", run("<?php class C { const V = 'v'; } $n = 'class'; $o = new C;"
                + " echo C::{$n}, '|', $o::{strtoupper($n)}, '|', C::{'V'}, \"\\n\";"));
    }

    @Test
    void reflectionClassOfAnEnumPrintsItsCases() throws IOException {
        String dump = run("<?php enum E: int { case A = 1; const C = self::A; } echo new ReflectionClass(E::class);"
                + " var_dump((new ReflectionClass(E::class))->isEnum(), (new ReflectionClassConstant(E::class, 'A'))->isEnumCase());");
        assertTrue(dump.startsWith("Enum [ <user> enum E: int implements UnitEnum, BackedEnum ] {\n"), dump);
        assertTrue(dump.contains("  - Enum cases [1] {\n    Case A = 1\n  }\n\n  - Constants [1] {\n    Constant [ public E C ] { Object }\n"), dump);
        assertTrue(dump.endsWith("bool(true)\nbool(true)\n"), dump);
    }
}
