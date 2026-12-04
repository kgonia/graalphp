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

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Milestone B1 W4: ext/hash streaming and {@code HashContext}. Each fixture is PHP 8.5.13 stdout, checked at
 * method budgets 7500 and 220 and across 3 snapshot-restored requests.
 */
class W4HashB1Test {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");
    private static final String[] NAMES = {
            "w4_hash_stream", "w4_hash_file", "w4_hash_errors", "w4_hash_xxh_options"};

    private static String run(String name, int budget) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        try {
            var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
        } catch (PhpCompileFatal compileFatal) {
            out.write(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test void hashStreamingMatchesPhp() throws IOException {
        for (String name : NAMES) {
            String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
            for (int budget : new int[]{7500, 220}) {
                assertEquals(expected, run(name, budget), name + " budget " + budget);
            }
        }
    }

    @Test void threeSnapshotRestoredRequestsPerJvm() throws Exception {
        Path seed = Files.createTempFile("w4-hash-seed-", ".php");
        try {
            Files.writeString(seed, "<?php define('W4_HASH_SEED', 1);", StandardCharsets.UTF_8);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seed, 7500));
            B1Snapshot snapshot = base.freezePureData();
            base.shutdown();

            for (String name : NAMES) {
                String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
                byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
                for (int budget : new int[]{7500, 220}) {
                    B1Compiler.CompiledFile compiled = null;
                    for (int request = 1; request <= 3; request++) {
                        var out = new ByteArrayOutputStream();
                        var ctx = new B1RequestContext(out);
                        ctx.restoreFrom(snapshot);
                        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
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
}
