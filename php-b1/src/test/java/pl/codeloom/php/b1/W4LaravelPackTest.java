package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class W4LaravelPackTest {
    @Test void matchesPhpAcrossRequests() throws Exception {
        Path fixtures = Path.of("src/test/resources/b1");
        B1RequestContext base = new B1RequestContext(new ByteArrayOutputStream());
        B1Snapshot snapshot = base.freezePureData();
        base.shutdown();
        for (String feature : List.of("frame", "arrays", "objects", "builtins", "r1_fixes", "laravel_boot_fixes",
                "boot_r1_1", "boot_r1_2", "boot_r1_3", "boot_r1_4", "boot_r1_5", "boot_r1_6")) {
            String name = "w4_5_" + feature;
            byte[] source = Files.readAllBytes(fixtures.resolve(name + ".php"));
            byte[] expected = Files.readAllBytes(fixtures.resolve(name + ".stdout"));
            for (int budget : new int[]{7500, 220}) {
                B1Compiler.CompiledFile compiled = null;
                for (int request = 1; request <= 3; request++) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    B1RequestContext ctx = new B1RequestContext(out);
                    ctx.restoreFrom(snapshot);
                    if (compiled == null) {
                        var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
                        compiled = B1Compiler.compileB1(unit, ctx, budget);
                    } else compiled.install(ctx);
                    ctx.runCliScript(compiled.entry());
                    String run = name + " budget " + budget + " request " + request;
                    assertEquals(new String(expected, StandardCharsets.UTF_8), out.toString(StandardCharsets.UTF_8), run);
                    assertFalse(ctx.endedUncaught(), run);
                    assertEquals(0, ctx.liveDestructibleCount(), run);
                    assertEquals(0, ctx.gcRootCount(), run);
                }
            }
        }
    }
}
