package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The IR's dispatches on both backends, B1's and Truffle's (TruffleIrAdapter): from W3ModularEmitterTest, which
 * runs without Truffle, in php-b1.
 */
class IrDispatchExhaustiveTest {
    /** A new IR node does not compile until every dispatch over its kind handles it: no default branch hides it. */
    @Test void everyIrDispatchIsExhaustive(@TempDir Path tmp) throws Exception {
        Map<String, String> probes = Map.of(
                "Expr", "    public record ProbeExpr(Expr value) implements Expr {}\n",
                "Action", "    public record ProbeAction(Expr value) implements Action {}\n",
                "Statement", "    public record ProbeStatement(List<Statement> body) implements Statement {}\n");
        Map<String, Set<String>> rejecting = Map.of(
                "Expr", Set.of("B1Analysis", "B1BytecodeEmit", "B1GeneratorLowerer", "TruffleIrAdapter"),
                "Action", Set.of("B1Analysis", "B1BytecodeEmit", "B1GeneratorLowerer", "TruffleIrAdapter"),
                "Statement", Set.of("B1Analysis", "B1CfgLowerer", "TruffleIrAdapter"),
                "Operator", Set.of("B1Analysis", "B1BytecodeEmit", "B1GeneratorLowerer", "TruffleIrAdapter"));
        // the IR is php-core's, its B1 dispatches php-b1's, TruffleIrAdapter this module's
        Path core = Path.of("../php-core/src/main/java/pl/codeloom/php");
        Path b1 = Path.of("../php-b1/src/main/java/pl/codeloom/php");
        Path main = Path.of("src/main/java/pl/codeloom/php");
        List<Path> sources = List.of(b1.resolve("b1/B1Analysis.java"), b1.resolve("b1/B1BytecodeEmit.java"),
                b1.resolve("b1/B1CfgLowerer.java"), b1.resolve("b1/B1GeneratorLowerer.java"),
                b1.resolve("b1/B1CfgLayout.java"), b1.resolve("b1/B1ClassFileEmitter.java"),
                main.resolve("bytecode/TruffleIrAdapter.java"));
        String ir = Files.readString(core.resolve("ir/IrUnit.java"));
        for (String kind : List.of("Expr", "Action", "Statement", "Operator")) {
            String probed = kind.equals("Operator") ? ir.replace("BW_AND, BW_OR, BW_XOR, SPACESHIP, POW }", "BW_AND, BW_OR, BW_XOR, SPACESHIP, POW, PROBE }")
                    : ir.replaceFirst("\n    public record ReleaseTemps", "\n" + probes.get(kind).replace("$", "\\$") + "    public record ReleaseTemps");
            assertNotEquals(ir, probed, kind);
            Path dir = Files.createDirectories(tmp.resolve(kind));
            Path probe = Files.writeString(dir.resolve("IrUnit.java"), probed);
            var files = new ArrayList<Path>(sources);
            files.add(probe);
            var compiler = ToolProvider.getSystemJavaCompiler();
            var diagnostics = new DiagnosticCollector<JavaFileObject>();
            try (var fm = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
                var task = compiler.getTask(null, fm, diagnostics, List.of("-proc:none", "-d", dir.resolve("out").toString(),
                        "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                        "-XDshould-stop.ifError=FLOW", "-Xmaxerrs", "1000"),
                        null, fm.getJavaFileObjectsFromPaths(files));
                assertFalse(task.call(), kind + " probe compiled");
            }
            var failing = new TreeSet<String>();
            for (var d : diagnostics.getDiagnostics()) {
                if (d.getKind() != Diagnostic.Kind.ERROR) continue;
                // compiler.err.not.exhaustive(.statement): "the switch ... does not cover all possible input values"
                assertTrue(d.getCode().startsWith("compiler.err.not.exhaustive"), kind + ": " + d);
                failing.add(Path.of(d.getSource().getName()).getFileName().toString().replace(".java", ""));
            }
            assertEquals(rejecting.get(kind), failing, kind);
        }
    }
}
