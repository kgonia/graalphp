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
 * Milestone B1 W4-3: Cross-Ecosystem Expressions & Calls Pack A
 * (AST_UNPACK in calls & arrays, dynamic method/static calls, assign-as-value to prop/dim/static,
 * null-coalescing assignment ??, spaceship <=>, and generator interaction).
 * Every fixture (src/test/resources/b1/w4_3_*.php) has its .stdout captured verbatim from the pinned PHP
 * 8.5.13 reference container and is verified byte-for-byte at both method budgets 7500 and 220, plus across 3
 * snapshot-restored requests per JVM with 0 live destructibles and 0 GC roots.
 */
class W4ExprPackTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static final String[] RUNTIME_FIXTURES = {
            "w4_3_unpack_call",
            "w4_3_unpack_array",
            "w4_3_dynamic_calls",
            "w4_3_assign_value",
            "w4_3_coalesce_assign",
            "w4_3_spaceship",
            "w4_3_generators",
            "w4_3_r1_missing_var",
            "w4_3_r1_call_builtin",
            "w4_3_r1_dup_ref",
            "w4_3_r1_array_ref",
            "w4_3_r1_array_gen",
            "w4_3_r1_instance_name",
            "w4_3_r1_gen_dyncall",
            "w4_3_r1_stat_dyn_eval",
            "w4_3_r1_assign_nested",
            "w4_3_r1_assign_dim_lhs",
            "w4_3_r1_coal_order",
            "w4_3_r1_stat_order",
            "w4_3_r1_coal_typedref",
            "w4_3_r1_cmp_cycle_arr2",
            "w4_3_r1_closure_meth",
            "w4_3_fatal_r1_place_byref",
            "w4_3_r2_edge_cmp_shared",
            "w4_3_r2_edge_stat_name_yield",
            "w4_3_r2_edge_gen_key_yield",
            "w4_3_r2_edge_dim_global_yield",
            "w4_3_r2_edge_dim_replace_small",
            "w4_3_r2_edge_dim_read_error",
            "w4_3_r3_cmp_left_cycle"
    };

    private static final String[] R1_REGRESSION_FIXTURES = {
            "w4_3_fatal_r1_place_byref",
            "w4_3_r1_missing_var",
            "w4_3_r1_call_builtin",
            "w4_3_r1_dup_ref",
            "w4_3_r1_array_ref",
            "w4_3_r1_array_gen",
            "w4_3_r1_instance_name",
            "w4_3_r1_gen_dyncall",
            "w4_3_r1_stat_dyn_eval",
            "w4_3_r1_assign_nested",
            "w4_3_r1_assign_dim_lhs",
            "w4_3_r1_coal_order",
            "w4_3_r1_stat_order",
            "w4_3_r1_coal_typedref",
            "w4_3_r1_cmp_cycle_arr2",
            "w4_3_r1_closure_meth"
    };

    private static final String[] R2_REGRESSION_FIXTURES = {
            "w4_3_r2_edge_cmp_shared",
            "w4_3_r2_edge_stat_name_yield",
            "w4_3_r2_edge_gen_key_yield",
            "w4_3_r2_edge_dim_global_yield",
            "w4_3_r2_edge_dim_replace_small",
            "w4_3_r2_edge_dim_read_error",
            "w4_3_r3_cmp_left_cycle"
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
            assertEquals(name.startsWith("w4_3_fatal_"), fatal[0], name + ": ends in a fatal error, budget " + budget);
        }
    }

    @Test void callUnpackingMatchesPhp() throws IOException {
        fixture("w4_3_unpack_call");
    }

    @Test void arrayUnpackingMatchesPhp() throws IOException {
        fixture("w4_3_unpack_array");
    }

    @Test void dynamicMethodAndStaticCallsMatchPhp() throws IOException {
        fixture("w4_3_dynamic_calls");
    }

    @Test void assignAsValueToPropAndDimMatchesPhp() throws IOException {
        fixture("w4_3_assign_value");
    }

    @Test void coalesceAssignMatchesPhp() throws IOException {
        fixture("w4_3_coalesce_assign");
    }

    @Test void spaceshipOperatorMatchesPhp() throws IOException {
        fixture("w4_3_spaceship");
    }

    @Test void generatorInteractionsMatchPhp() throws IOException {
        fixture("w4_3_generators");
    }

    @Test void compileFatalsMatchPhp() throws IOException {
        fixture("w4_3_fatal_pos_after_unpack");
        fixture("w4_3_fatal_coalesce_append");
    }

    @Test void round1RegressionFixturesMatchPhp() throws IOException {
        for (String name : R1_REGRESSION_FIXTURES) {
            fixture(name);
        }
    }

    @Test void round2RegressionFixturesMatchPhp() throws IOException {
        for (String name : R2_REGRESSION_FIXTURES) {
            fixture(name);
        }
    }

    @Test void threeSnapshotRestoredRequestsPerJvm() throws Exception {
        Path seed = Files.createTempFile("w4-3-seed-", ".php");
        try {
            Files.writeString(seed, "<?php define('W43_SEED', 1);", StandardCharsets.UTF_8);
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
                        assertEquals(name.startsWith("w4_3_fatal_"), ctx.endedUncaught(),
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

    @Test void truffleLevelStillDeclinesAllFiveW43Features() {
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$a = [1, ...$b];\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\nfunction f($x){} f(...$a);\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$o->$m();\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = ($o->p = 1);\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x ??= 1;\n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerFile("/t.php", "<?php\n$x = 1 <=> 2;\n".getBytes(StandardCharsets.UTF_8)));
    }
}
