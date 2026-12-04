package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;
import pl.codeloom.php.parser.zend.ZendCompileError;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 Stage W4-4b: PHP 8.1 Enums & Syntax Tail Pack
 * (AST_CLASS(enum), AST_BINARY_OP(**) / **=, AST_UNARY_OP(~), AST_NEW(constant expression),
 * AST_STATIC_PROP(dynamic), AST_MAGIC_CONST(__CLASS__/__METHOD__ in closure),
 * AST_ASSIGN_REF & AST_ARRAY_ELEM by reference, and return-by-reference on functions/methods/closures/arrows).
 * Every fixture (src/test/resources/b1/w4_4b_*.php) has its .stdout captured verbatim from the pinned PHP
 * 8.5.13 reference container and is verified byte-for-byte at both method budgets 7500 and 220, plus across 3
 * snapshot-restored requests per JVM with 0 live destructibles and 0 GC roots.
 */
class W4EnumTailTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static final String[] RUNTIME_FIXTURES = {
            "w4_4b_enums_basic",
            "w4_4b_enums_runtime",
            "w4_4b_enums_strict",
            "w4_4b_pow_bitnot",
            "w4_4b_const_new",
            "w4_4b_dynamic_static_prop",
            "w4_4b_magic_const_closure",
            "w4_4b_assign_ref_and_array_ref",
            "w4_4b_return_by_ref",
            "w4_4b_r1_fixes"
    };

    private static final String[] COMPILE_FATAL_FIXTURES = {
            "w4_4b_fatal_enum_extends",
            "w4_4b_fatal_class_extends_enum",
            "w4_4b_fatal_enum_prop",
            "w4_4b_fatal_enum_trait_prop",
            "w4_4b_fatal_enum_magic",
            "w4_4b_fatal_enum_impl_unit",
            "w4_4b_fatal_enum_impl_backed",
            "w4_4b_fatal_enum_bad_backing",
            "w4_4b_fatal_enum_dup_case",
            "w4_4b_fatal_enum_allow_dyn",
            "w4_4b_fatal_class_impl_unit",
            "w4_4b_fatal_new_prop_default",
            "w4_4b_fatal_new_const",
            "w4_4b_fatal_new_enum_case",
            "w4_4b_fatal_array_ref_call",
            "w4_4b_fatal_ref_override"
    };

    private static String run(String name, boolean[] fatal, int budget) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        try {
            var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
            fatal[0] = ctx.endedUncaught();
        } catch (PhpCompileFatal compileFatal) {
            out.write(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
            fatal[0] = true;
            return out.toString(StandardCharsets.UTF_8);
        } catch (ZendCompileError parseError) {
            String msg = "\nParse error: " + parseError.getMessage() + " in /fixtures/" + name + ".php on line "
                    + parseError.line() + "\n";
            out.write(msg.getBytes(StandardCharsets.UTF_8));
            fatal[0] = true;
            return out.toString(StandardCharsets.UTF_8);
        }
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void fixture(String name) throws IOException {
        for (int budget : new int[]{7500, 220}) {
            boolean[] fatal = new boolean[1];
            assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run(name, fatal, budget), name + " budget " + budget);
            assertEquals(name.startsWith("w4_4b_fatal_"), fatal[0], name + ": ends in a fatal error, budget " + budget);
        }
    }

    @Test void enumsBasicMatchPhp() throws IOException {
        fixture("w4_4b_enums_basic");
    }

    @Test void enumsRuntimeMatchPhp() throws IOException {
        fixture("w4_4b_enums_runtime");
    }

    @Test void enumsStrictMatchPhp() throws IOException {
        fixture("w4_4b_enums_strict");
    }

    @Test void powAndBitNotMatchPhp() throws IOException {
        fixture("w4_4b_pow_bitnot");
    }

    @Test void constNewInitializersMatchPhp() throws IOException {
        fixture("w4_4b_const_new");
    }

    @Test void dynamicStaticPropsMatchPhp() throws IOException {
        fixture("w4_4b_dynamic_static_prop");
    }

    @Test void magicConstInClosureMatchPhp() throws IOException {
        fixture("w4_4b_magic_const_closure");
    }

    @Test void assignRefAndArrayRefMatchPhp() throws IOException {
        fixture("w4_4b_assign_ref_and_array_ref");
    }

    @Test void returnByRefMatchPhp() throws IOException {
        fixture("w4_4b_return_by_ref");
    }

    @Test void r1FixesMatchPhp() throws IOException {
        fixture("w4_4b_r1_fixes");
    }

    @Test void enumFatalWordingMatchesPhp() {
        assertEnumFatal("<?php\ninterface I { public function m(); }\nenum E implements I { case A; }\n",
                "Enum E must implement 1 abstract method (I::m)");
        assertEnumFatal("<?php\ninterface I extends UnitEnum {}\nclass C implements I {}\n",
                "Non-enum class C cannot implement interface UnitEnum");
        assertEnumFatal("<?php\nenum E { case A; }\nenum E { case B; }\n",
                "Cannot redeclare enum E");
    }

    private static void assertEnumFatal(String code, String expectedSubstring) {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        boolean fatal;
        try {
            var unit = PhpIrLowerer.lowerB1File("/t.php", code.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
            fatal = ctx.endedUncaught();
        } catch (PhpCompileFatal compileFatal) {
            out.writeBytes(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
            fatal = true;
        }
        assertTrue(fatal, "expected fatal error");
        assertTrue(out.toString(StandardCharsets.UTF_8).contains(expectedSubstring),
                "expected <" + expectedSubstring + "> in: " + out.toString(StandardCharsets.UTF_8));
    }

    @Test void compileFatalsMatchPhp() throws IOException {
        for (String name : COMPILE_FATAL_FIXTURES) {
            fixture(name);
        }
    }

    @Test void threeSnapshotRestoredRequestsPerJvm() throws Exception {
        Path seed = Files.createTempFile("w4-4b-seed-", ".php");
        try {
            Files.writeString(seed, "<?php define('W44B_SEED', 1);", StandardCharsets.UTF_8);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seed, 7500));
            B1Snapshot snapshot = base.freezePureData();
            base.shutdown();

            for (String name : RUNTIME_FIXTURES) {
                String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
                byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
                for (int budget : new int[]{7500, 220}) {
                    B1Compiler.CompiledFile compiled = null;
                    for (int request = 1; request <= 3; request++) {
                        var out = new ByteArrayOutputStream();
                        var ctx = new B1RequestContext(out);
                        ctx.restoreFrom(snapshot);
                        if (compiled == null) {
                            var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
                            compiled = B1Compiler.compileB1(unit, ctx, budget);
                        } else {
                            compiled.install(ctx);
                        }
                        ctx.runCliScript(compiled.entry());
                        assertEquals(name.startsWith("w4_4b_fatal_"), ctx.endedUncaught(),
                                name + " budget " + budget + " request " + request + " fatal");
                        assertEquals(expected, out.toString(StandardCharsets.UTF_8),
                                name + " budget " + budget + " request " + request);
                        assertEquals(0, ctx.liveDestructibleCount(),
                                name + " budget " + budget + " request " + request + " live destructibles");
                        assertEquals(0, ctx.gcRootCount(),
                                name + " budget " + budget + " request " + request + " gc roots");
                        ctx.shutdown();
                    }
                }
            }
        } finally {
            Files.deleteIfExists(seed);
        }
    }

    @Test void truffleLevelStillDeclinesAllEightW44bFeatures() {
        // 1. AST_CLASS(enum)
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\nenum Suit { case Hearts; }\n".getBytes(StandardCharsets.UTF_8)));
        // 2. AST_BINARY_OP(**) & **=
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = 2 ** 3;\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = 2; $x **= 3;\n".getBytes(StandardCharsets.UTF_8)));
        // 3. AST_UNARY_OP(~)
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = ~1;\n".getBytes(StandardCharsets.UTF_8)));
        // 4. AST_NEW(constant expression)
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\nfunction f($x = new stdClass()) {}\n".getBytes(StandardCharsets.UTF_8)));
        // 5. AST_STATIC_PROP(dynamic)
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$c = 'A'; $x = $c::$p;\n".getBytes(StandardCharsets.UTF_8)));
        // 6. AST_MAGIC_CONST(__CLASS__ / __METHOD__ in closure)
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$f = function() { return __CLASS__; };\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$f = function() { return __METHOD__; };\n".getBytes(StandardCharsets.UTF_8)));
        // 7. AST_ASSIGN_REF to prop/dim/value & AST_ARRAY_ELEM by ref to value
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$o->p = &$x;\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$a[0] = &$x;\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$a = [&$o->$k];\n".getBytes(StandardCharsets.UTF_8)));
        // 8. Return by reference on function/method/closure/arrow
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\nfunction &f() { $x = 1; return $x; }\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\nclass C { public function &m() { $x = 1; return $x; } }\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$f = function &() { $x = 1; return $x; };\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$f = fn &() => $x;\n".getBytes(StandardCharsets.UTF_8)));
    }
}
