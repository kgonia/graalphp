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
 * Milestone B1 W4-2: readonly classes, readonly properties, and constructor property promotion at B1's language
 * level. Every fixture (src/test/resources/b1/w4_2_*.php) has its .stdout captured verbatim from the pinned PHP
 * 8.5.13 reference container and is verified byte-for-byte at both method budgets 7500 and 220, plus across 3
 * snapshot-restored requests per JVM with 0 live destructibles and 0 GC roots.
 */
class W4ReadonlyPromotedTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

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
            assertEquals(name.startsWith("w4_2_fatal_"), fatal[0], name + ": ends in a fatal error, budget " + budget);
        }
    }

    // ---------------------------------------------------------------- runtime semantics (byte-identical to PHP 8.5.13)

    @Test void promotedConstructorParametersMatchPhp() throws IOException {
        fixture("w4_2_promoted");
    }

    @Test void readonlyPropertiesMatchPhp() throws IOException {
        fixture("w4_2_readonly_props");
    }

    @Test void readonlyCloneMagicAndD17MatchPhp() throws IOException {
        fixture("w4_2_readonly_clone_d17");
    }

    @Test void readonlyClassesAndAnonymousMatchPhp() throws IOException {
        fixture("w4_2_readonly_class");
    }

    @Test void round1RegressionFixturesMatchPhp() throws IOException {
        for (String name : new String[]{
                "w4_2_r1_float", "w4_2_r1_d17_temp", "w4_2_r1_callable_name",
                "w4_2_r1_magic_scope", "w4_2_r1_incr", "w4_2_r1_shadow_uninit"
        }) {
            fixture(name);
        }
    }

    @Test void round1CompileFatalPrecedenceMatchesPhp() throws IOException {
        fixture("w4_2_fatal_r1_precedence");
        fixture("w4_2_fatal_r1_dup_callable");
    }

    // ---------------------------------------------------------------- compile-time & link-time fatals

    @Test void promotedCompileFatalsMatchPhp() throws IOException {
        for (String name : new String[]{
                "method", "func", "closure", "abstract", "iface", "variadic",
                "callable", "dup_prop", "dup_param", "ro_untyped", "null_default"
        }) {
            fixture("w4_2_fatal_promo_" + name);
        }
    }

    @Test void readonlyPropertyFatalsMatchPhp() throws IOException {
        for (String name : new String[]{
                "untyped", "static", "default", "inherit_to_nonro", "inherit_from_nonro", "trait_mismatch"
        }) {
            fixture("w4_2_fatal_ro_" + name);
        }
    }

    @Test void readonlyClassFatalsMatchPhp() throws IOException {
        for (String name : new String[]{
                "ro_class_untyped", "ro_class_default", "ro_class_static", "ro_class_allow_dyn",
                "ro_class_extends_nonro", "nonro_class_extends_ro", "ro_class_trait_nonro", "ro_anon_untyped"
        }) {
            fixture("w4_2_fatal_" + name);
        }
    }

    // ---------------------------------------------------------------- multi-request snapshot reuse (3 requests x 2 budgets)

    @Test void threeSnapshotRestoredRequestsPerJvm() throws Exception {
        Path seed = Files.createTempFile("w4-2-seed-", ".php");
        try {
            Files.writeString(seed, "<?php define('W42_SEED', 1);", StandardCharsets.UTF_8);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seed, 7500));
            B1Snapshot snapshot = base.freezePureData();
            base.shutdown();

            for (String name : new String[]{
                    "w4_2_promoted", "w4_2_readonly_props", "w4_2_readonly_clone_d17", "w4_2_readonly_class",
                    "w4_2_r1_float", "w4_2_r1_d17_temp", "w4_2_r1_callable_name",
                    "w4_2_r1_magic_scope", "w4_2_r1_incr", "w4_2_r1_shadow_uninit"
            }) {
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

    // ---------------------------------------------------------------- Truffle non-extended preservation

    @Test void truffleLevelStillDeclinesReadonlyAndPromoted() {
        byte[] roClass = "<?php\nreadonly class C { public int $x; }\n".getBytes(StandardCharsets.UTF_8);
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () -> PhpIrLowerer.lowerFile("/t.php", roClass));

        byte[] roProp = "<?php\nclass C { public readonly int $x; }\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("AST_PROP_GROUP(readonly)", assertThrows(PhpIrLowerer.UnsupportedIr.class,
                () -> PhpIrLowerer.lowerFile("/t.php", roProp)).category());

        byte[] promoted = "<?php\nclass C { public function __construct(public int $x) {} }\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("AST_PARAM(promoted)", assertThrows(PhpIrLowerer.UnsupportedIr.class,
                () -> PhpIrLowerer.lowerFile("/t.php", promoted)).category());
    }
}
