package pl.codeloom.php.b1;

import pl.codeloom.php.ir.IrUnit;
import static pl.codeloom.php.ir.IrUnit.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import pl.codeloom.php.b1.runtime.B1BuiltinRegistry;
import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.PhpIrLowerer;

/** Recursive static probe of all non-intrinsic bindVariable arguments across a PHP corpus. */
public class FullBuiltinProbe {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(Files::isRegularFile)
                     .filter(p -> p.toString().endsWith(".php"))
                     .sorted()
                     .toList();
        }
        int totalFiles = files.size();
        int totalFuncs = 0, eligible = 0, parseErrors = 0;
        long totalBindVarArgs = 0, intrinsicSkipped = 0;
        long globalBuiltinByVal = 0, globalBuiltinByRef = 0;
        long namespacedBuiltinByVal = 0, otherCallArgs = 0;
        long methodCallArgs = 0, dynamicCallArgs = 0;
        int funcsWithGlobalBuiltinByVal = 0;
        var topGlobalBuiltins = new HashMap<String, Integer>();
        var topNsBuiltins = new HashMap<String, Integer>();

        for (Path file : files) {
            IrUnit u;
            try {
                u = PhpIrLowerer.lowerB1File(root.relativize(file).toString(), Files.readAllBytes(file), k -> false, k -> false);
            } catch (Exception e) {
                parseErrors++;
                continue;
            }
            var list = B1IrInliner.inline(u);
            for (var f : list.functions()) {
                if (f.fileBody()) continue;
                totalFuncs++;
                var cfg = B1CfgLowerer.lower(f);
                if (!B1Analysis.fastEligible(cfg) || !B1Analysis.factsEligible(cfg)) continue;
                eligible++;
                var uses = B1Analysis.uses(f);
                var intrinsics = uses.intrinsicArgs;
                int[] fnHits = {0};
                long[] counts = new long[8];
                B1Analysis.walk(f.body(), new B1Analysis.Visitor() {
                    @Override public boolean expr(Expr e) {
                        if (e instanceof Call call) {
                            var t = call.target();
                            boolean hasUnpackOrNamed = call.args().stream().anyMatch(a -> a.unpack() || a.name() != null);
                            for (int i = 0; i < call.args().size(); i++) {
                                var arg = call.args().get(i);
                                if (!arg.bindVariable()) continue;
                                if (intrinsics.contains(arg)) {
                                    counts[0]++;
                                    continue;
                                }
                                counts[1]++;
                                if (t.kind() == Dispatch.FUNCTION && t.receiver() == null && t.dynamicName() == null && t.name() != null && !hasUnpackOrNamed) {
                                    String name = t.name();
                                    if (!name.contains("\\")) {
                                        var b = B1BuiltinRegistry.builtin(AsciiCase.lower(name));
                                        if (b != null) {
                                            if (!b.byRef(i)) {
                                                counts[2]++;
                                                fnHits[0]++;
                                                topGlobalBuiltins.merge(AsciiCase.lower(name), 1, Integer::sum);
                                            } else {
                                                counts[3]++;
                                            }
                                        } else {
                                            counts[5]++;
                                        }
                                    } else {
                                        String tail = name.substring(name.lastIndexOf('\\') + 1);
                                        var b = B1BuiltinRegistry.builtin(AsciiCase.lower(tail));
                                        if (b != null && !b.byRef(i)) {
                                            counts[4]++;
                                            topNsBuiltins.merge(AsciiCase.lower(tail), 1, Integer::sum);
                                        } else {
                                            counts[5]++;
                                        }
                                    }
                                } else if (t.dynamicName() != null || t.kind() == Dispatch.DYNAMIC) {
                                    counts[7]++;
                                } else {
                                    counts[6]++;
                                }
                            }
                        }
                        return true;
                    }
                });
                intrinsicSkipped += counts[0];
                totalBindVarArgs += counts[1];
                globalBuiltinByVal += counts[2];
                globalBuiltinByRef += counts[3];
                namespacedBuiltinByVal += counts[4];
                otherCallArgs += counts[5];
                methodCallArgs += counts[6];
                dynamicCallArgs += counts[7];
                if (fnHits[0] > 0) funcsWithGlobalBuiltinByVal++;
            }
        }
        System.out.printf("corpus=%s files=%d parseErrors=%d totalFuncs=%d eligible=%d%n",
                root, totalFiles, parseErrors, totalFuncs, eligible);
        System.out.printf("bindVariable_args(non-intrinsic)=%d (intrinsics_already_skipped=%d)%n",
                totalBindVarArgs, intrinsicSkipped);
        System.out.printf("  global_builtin_byVal   = %d (%.1f%%) across %d/%d eligible funcs (%.1f%%)%n",
                globalBuiltinByVal, 100.0 * globalBuiltinByVal / Math.max(1, totalBindVarArgs),
                funcsWithGlobalBuiltinByVal, eligible, 100.0 * funcsWithGlobalBuiltinByVal / Math.max(1, eligible));
        System.out.printf("  global_builtin_byRef   = %d (%.1f%%)%n", globalBuiltinByRef, 100.0 * globalBuiltinByRef / Math.max(1, totalBindVarArgs));
        System.out.printf("  namespaced_builtin_cand= %d (%.1f%%)%n", namespacedBuiltinByVal, 100.0 * namespacedBuiltinByVal / Math.max(1, totalBindVarArgs));
        System.out.printf("  other_function_calls   = %d (%.1f%%)%n", otherCallArgs, 100.0 * otherCallArgs / Math.max(1, totalBindVarArgs));
        System.out.printf("  method_static_calls    = %d (%.1f%%)%n", methodCallArgs, 100.0 * methodCallArgs / Math.max(1, totalBindVarArgs));
        System.out.printf("  dynamic_calls          = %d (%.1f%%)%n", dynamicCallArgs, 100.0 * dynamicCallArgs / Math.max(1, totalBindVarArgs));
        System.out.println("Top 15 global builtin byVal args:");
        topGlobalBuiltins.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(15)
                .forEach(e -> System.out.printf("  %-22s %d%n", e.getKey(), e.getValue()));
        if (!topNsBuiltins.isEmpty()) {
            System.out.println("Top 10 namespaced builtin candidates:");
            topNsBuiltins.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(10)
                    .forEach(e -> System.out.printf("  %-22s %d%n", e.getKey(), e.getValue()));
        }
        var cuf = B1BuiltinRegistry.builtin("call_user_func");
        System.out.println("B1BuiltinRegistry.builtin(\"call_user_func\") = " + (cuf == null ? "null" : ("present, byRef(0)=" + cuf.byRef(0) + ", byRef(1)=" + cuf.byRef(1))));
    }
}
