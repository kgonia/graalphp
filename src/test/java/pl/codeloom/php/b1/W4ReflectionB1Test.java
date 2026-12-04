package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The stdout files come from php:8.5.13-cli executing each script at /fixtures/<name>.php. */
class W4ReflectionB1Test {
    @ParameterizedTest
    @ValueSource(strings = {"classes", "functions", "members", "lifetime", "r1_fixes"})
    void matchesPhpAcrossRestoredRequests(String group) throws IOException {
        String name = "w4_reflection_" + group;
        Path dir = Path.of("src/test/resources/b1");
        byte[] source = Files.readAllBytes(dir.resolve(name + ".php"));
        byte[] expected = Files.readAllBytes(dir.resolve(name + ".stdout"));
        B1RequestContext seed = new B1RequestContext(new ByteArrayOutputStream());
        B1Snapshot snapshot = seed.freezePureData();
        seed.shutdown();
        IrUnit unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
        for (int budget : new int[]{7500, 220}) {
            B1Compiler.CompiledFile compiled = null;
            for (int request = 1; request <= 3; request++) {
                String label = name + " budget " + budget + " request " + request;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                B1RequestContext ctx = new B1RequestContext(out);
                try {
                    ctx.restoreFrom(snapshot);
                    if (compiled == null) compiled = B1Compiler.compileB1(unit, ctx, budget);
                    else compiled.install(ctx);
                    ctx.runCliScript(compiled.entry());
                    assertFalse(ctx.endedUncaught(), () -> label + "\n" + out);
                    assertArrayEquals(expected, out.toByteArray(), () -> label + "\n" + out);
                    assertEquals(0, ctx.liveDestructibleCount(), label);
                    assertEquals(0, ctx.gcRootCount(), label);
                } finally { ctx.shutdown(); }
            }
        }
    }

    /** The shared lowerer does not yet accept intersection syntax. Feed the B1 compiler the signature at
     * its normal IR boundary, then exercise the public PHP reflection methods on the resulting callable. */
    @Test void intersectionAndDnfDescriptors() {
        String source = """
                <?php
                interface A {} interface B {}
                function show($both, $maybe) {}
                foreach ((new ReflectionFunction('show'))->getParameters() as $p) {
                    $type = $p->getType();
                    echo $type, ' ', get_class($type), ' ', (int)$type->allowsNull(), "\\n";
                    foreach ($type->getTypes() as $t) echo get_class($t), ' ', $t, "\\n";
                }
                """;
        IrUnit unit = PhpIrLowerer.lowerB1File("types.php", source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        List<IrUnit.IrFunction> functions = new ArrayList<>(unit.functions());
        IrUnit.IrFunction f = functions.stream().filter(fn -> fn.name().equals("show")).findFirst().orElseThrow();
        List<IrUnit.Param> params = List.of(new IrUnit.Param("both", false, "A&B", false, null, f.at()),
                new IrUnit.Param("maybe", false, "(A&B)|null", false, null, f.at()));
        functions.set(f.id(), new IrUnit.IrFunction(f.id(), f.owner(), f.name(), f.at(), f.endLine(), f.returnType(),
                params, f.generator(), f.closure(), f.isStatic(), f.captures(), f.locals(), f.temps(), f.body(),
                f.visibility(), f.attributes()));
        IrUnit typed = new IrUnit(unit.file(), unit.strictTypes(), functions, unit.classes(), unit.diagnostics());
        String expected = """
                A&B ReflectionIntersectionType 0
                ReflectionNamedType A
                ReflectionNamedType B
                (A&B)|null ReflectionUnionType 1
                ReflectionIntersectionType A&B
                ReflectionNamedType null
                """;
        for (int budget : new int[]{7500, 220}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            try {
                ctx.runCliScript(B1Compiler.compileB1(typed, ctx, budget).entry());
                assertEquals(expected, out.toString(StandardCharsets.UTF_8));
                assertEquals(0, ctx.gcRootCount());
            } finally { ctx.shutdown(); }
        }
    }

    @Test void unimplementedSurfaceMethodsDeclineCleanly() {
        String[] scripts = {
                "<?php try { (new ReflectionClass(stdClass::class))->newLazyGhost(fn($o) => null); } catch (Throwable $e) { echo 'caught'; }",
                "<?php try { (new ReflectionClass(stdClass::class))->getExtension(); } catch (Throwable $e) { echo 'caught'; }",
                "<?php try { (new ReflectionFunction('strlen'))->hasTentativeReturnType(); } catch (Throwable $e) { echo 'caught'; }",
        };
        for (String source : scripts) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            IrUnit unit = PhpIrLowerer.lowerB1File("decline.php", source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
            assertThrows(B1RequestContext.Unsupported.class,
                    () -> ctx.runScript(B1Compiler.compileB1(unit, ctx, 7500).entry()), source);
            assertEquals("", out.toString(StandardCharsets.UTF_8));
            assertEquals(0, ctx.liveDestructibleCount());
            assertEquals(0, ctx.gcRootCount());
        }
    }
}
