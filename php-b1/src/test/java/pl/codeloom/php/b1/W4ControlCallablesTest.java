package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W4-4: PHP 8 Control & Callables Pack
 * (AST_MATCH, AST_NAMED_ARG, AST_CALLABLE_CONVERT, AST_NULLSAFE_PROP / AST_NULLSAFE_METHOD_CALL,
 * AST_THROW expression, AST_PARAM typed variadics, and generator interactions).
 * Every fixture (src/test/resources/b1/w4_4_*.php) has its .stdout captured verbatim from the pinned PHP
 * 8.5.13 reference container and is verified byte-for-byte at both method budgets 7500 and 220, plus across 3
 * snapshot-restored requests per JVM with 0 live destructibles and 0 GC roots.
 */
class W4ControlCallablesTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static final String[] RUNTIME_FIXTURES = {
            "w4_4_match",
            "w4_4_named_args",
            "w4_4_callable_convert",
            "w4_4_nullsafe",
            "w4_4_throw_expr",
            "w4_4_typed_variadic",
            "w4_4_typed_variadic_strict",
            "w4_4_generators",
            "w4_4_r1_fixes",
            "w4_4_r2_fixes"
    };

    private static final String[] COMPILE_FATAL_FIXTURES = {
            "w4_4_fatal_match_dup_default",
            "w4_4_fatal_pos_after_named",
            "w4_4_fatal_unpack_after_named",
            "w4_4_fatal_nullsafe_assign",
            "w4_4_fatal_nullsafe_chain_assign",
            "w4_4_fatal_nullsafe_assign_op",
            "w4_4_fatal_nullsafe_coalesce_assign",
            "w4_4_fatal_nullsafe_inc",
            "w4_4_fatal_nullsafe_unset",
            "w4_4_fatal_nullsafe_assign_ref",
            "w4_4_fatal_nullsafe_list",
            "w4_4_fatal_nullsafe_list_ref",
            "w4_4_fatal_nullsafe_array_ref",
            "w4_4_fatal_nullsafe_foreach",
            "w4_4_fatal_nullsafe_callable",
            "w4_4_fatal_nullsafe_chain_callable",
            "w4_4_fatal_new_callable",
            "w4_4_fatal_nullsafe_method_assign"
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
        }
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void fixture(String name) throws IOException {
        for (int budget : new int[]{7500, 220}) {
            boolean[] fatal = new boolean[1];
            assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run(name, fatal, budget), name + " budget " + budget);
            assertEquals(name.startsWith("w4_4_fatal_"), fatal[0], name + ": ends in a fatal error, budget " + budget);
        }
    }

    @Test void matchExpressionMatchesPhp() throws IOException {
        fixture("w4_4_match");
    }

    @Test void namedArgumentsMatchPhp() throws IOException {
        fixture("w4_4_named_args");
    }

    @Test void firstClassCallablesMatchPhp() throws IOException {
        fixture("w4_4_callable_convert");
    }

    @Test void nullsafeChainsMatchPhp() throws IOException {
        fixture("w4_4_nullsafe");
    }

    @Test void throwExpressionMatchesPhp() throws IOException {
        fixture("w4_4_throw_expr");
    }

    @Test void typedVariadicsMatchPhp() throws IOException {
        fixture("w4_4_typed_variadic");
        fixture("w4_4_typed_variadic_strict");
    }

    @Test void generatorInteractionsMatchPhp() throws IOException {
        fixture("w4_4_generators");
    }

    @Test void opusRound1FixesMatchPhp() throws IOException {
        fixture("w4_4_r1_fixes");
    }

    @Test void opusRound2FixesMatchPhp() throws IOException {
        fixture("w4_4_r2_fixes");
    }

    @Test void compileFatalsMatchPhp() throws IOException {
        for (String name : COMPILE_FATAL_FIXTURES) {
            fixture(name);
        }
    }

    @Test void threeSnapshotRestoredRequestsPerJvm() throws Exception {
        Path seed = Files.createTempFile("w4-4-seed-", ".php");
        try {
            Files.writeString(seed, "<?php define('W44_SEED', 1);", StandardCharsets.UTF_8);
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
                        assertEquals(name.startsWith("w4_4_fatal_"), ctx.endedUncaught(),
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

    @Test void truffleLevelStillDeclinesAllSixW44Features() {
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = match (1) { 1 => 2 };\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\nfunction f($a) {} f(a: 1);\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$f = strlen(...);\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = $a?->b;\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = $a?->m();\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = $a ?? throw new Exception();\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\nfunction f(int ...$xs) {}\n".getBytes(StandardCharsets.UTF_8)));
    }
}
