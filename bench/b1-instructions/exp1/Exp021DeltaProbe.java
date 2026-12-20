package pl.codeloom.php.b1;

import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Measures static facts and emitted bytecode size / call counts on a PHP corpus. */
public class Exp021DeltaProbe {
    private static void inspectFunction(Path file, String owner, String name) throws Exception {
        IrUnit u = PhpIrLowerer.lowerB1File(file.getFileName().toString(), Files.readAllBytes(file), k -> false, k -> false);
        var inlined = B1IrInliner.inline(u);
        for (var f : inlined.functions()) {
            if (name.equals(f.name()) && (owner == null || owner.equals(f.owner()))) {
                var cfg = B1CfgLowerer.lower(f);
                var facts = B1Analysis.facts(cfg, inlined.scalarMethodsByFunc().getOrDefault(f.id(), Set.of()));
                byte[] bytes = B1ClassFileEmitter.emit(cfg);
                var cm = ClassFile.of().parse(bytes);
                for (var m : cm.methods()) {
                    String mname = m.methodName().stringValue();
                    if (!mname.equals("run") && !mname.equals("runLeaf")) continue;
                    var code = m.code().orElse(null);
                    if (code == null) continue;
                    int len = ((CodeAttribute) code).codeLength();
                    int reads = 0, releaseOwned = 0, unwindOwned = 0, retain = 0, hasByRef = 0, byRef = 0, store = 0, drop = 0, calls = 0;
                    for (CodeElement el : code) {
                        if (el instanceof InvokeInstruction inv) {
                            calls++;
                            String cn = inv.owner().name().stringValue();
                            String mn = inv.name().stringValue();
                            if (cn.endsWith("B1Frame")) {
                                if (mn.equals("read") || mn.equals("quiet")) reads++;
                                else if (mn.equals("releaseOwned")) releaseOwned++;
                                else if (mn.equals("unwindOwned")) unwindOwned++;
                                else if (mn.equals("store")) store++;
                                else if (mn.equals("drop")) drop++;
                            } else if (cn.endsWith("B1Object") && mn.equals("retain")) retain++;
                            else if (cn.endsWith("B1Callable") && mn.equals("byRef")) byRef++;
                        } else if (el instanceof FieldInstruction fi) {
                            if (fi.name().stringValue().equals("hasByRef")) hasByRef++;
                        }
                    }
                    System.out.printf("  %-26s %-7s bytes=%4d calls=%3d read=%2d hasByRef=%2d byRef=%2d store=%2d drop=%2d relOwn=%2d unwOwn=%2d retain=%2d boxable=%d scalar=%d array=%d long=%d%n",
                            (owner == null ? "" : owner + "::") + name, mname, len, calls, reads, hasByRef, byRef, store, drop,
                            releaseOwned, unwindOwned, retain, facts.boxable().size(), facts.scalarCvs().size(),
                            facts.arrayCvs().size(), facts.longs().cvs().size());
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path wp = Path.of(args[0]);
        System.out.println("=== Hot method bytecode comparison ===");
        inspectFunction(wp.resolve("class-wp-hook.php"), "WP_Hook", "apply_filters");
        inspectFunction(wp.resolve("formatting.php"), null, "utf8_uri_encode");
        inspectFunction(wp.resolve("class-wp-theme-json.php"), "WP_Theme_JSON", "sanitize");
        inspectFunction(wp.resolve("class-wp-theme-json.php"), "WP_Theme_JSON", "remove_keys_not_in_schema");

        List<Path> files;
        try (Stream<Path> s = Files.walk(wp)) {
            files = s.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".php")).sorted().toList();
        }
        long eligible = 0, boxable = 0, scalars = 0, arrays = 0, longs = 0, doubles = 0;
        long totalBytes = 0, totalHasByRef = 0, totalReads = 0, totalRelOwn = 0, totalStore = 0, frameFallback = 0;
        for (Path file : files) {
            IrUnit u = PhpIrLowerer.lowerB1File(wp.relativize(file).toString(), Files.readAllBytes(file), k -> false, k -> false);
            var inlined = B1IrInliner.inline(u);
            for (var f : inlined.functions()) {
                if (f.fileBody()) continue;
                var cfg = B1CfgLowerer.lower(f);
                if (!B1Analysis.fastEligible(cfg) || !B1Analysis.factsEligible(cfg)) continue;
                eligible++;
                var facts = B1Analysis.facts(cfg, inlined.scalarMethodsByFunc().getOrDefault(f.id(), Set.of()));
                boxable += facts.boxable().size();
                scalars += facts.scalarCvs().size();
                arrays += facts.arrayCvs().size();
                longs += facts.longs().cvs().size();
                doubles += facts.doubles().cvs().size();
                byte[] bytes;
                try {
                    bytes = B1ClassFileEmitter.emit(cfg);
                } catch (IllegalArgumentException e) {
                    frameFallback++;
                    continue;
                }
                var cm = ClassFile.of().parse(bytes);
                for (var m : cm.methods()) {
                    String mn = m.methodName().stringValue();
                    if (mn.startsWith("fragment") || mn.startsWith("dispatchRegion")) frameFallback++;
                    var code = m.code().orElse(null);
                    if (code == null) continue;
                    totalBytes += ((CodeAttribute) code).codeLength();
                    for (CodeElement el : code) {
                        if (el instanceof InvokeInstruction inv) {
                            String cn = inv.owner().name().stringValue();
                            String imn = inv.name().stringValue();
                            if (cn.endsWith("B1Frame")) {
                                if (imn.equals("read") || imn.equals("quiet")) totalReads++;
                                else if (imn.equals("releaseOwned")) totalRelOwn++;
                                else if (imn.equals("store")) totalStore++;
                            }
                        } else if (el instanceof FieldInstruction fi && fi.name().stringValue().equals("hasByRef")) {
                            totalHasByRef++;
                        }
                    }
                }
            }
        }
        System.out.println("=== Full wp-includes corpus (1179 files) ===");
        System.out.printf("eligible=%d boxable=%d scalars=%d arrays=%d longs=%d doubles=%d%n",
                eligible, boxable, scalars, arrays, longs, doubles);
        System.out.printf("totalCodeBytes=%d hasByRef=%d frameReadQuiet=%d releaseOwned=%d frameStore=%d fragmentMethods=%d%n",
                totalBytes, totalHasByRef, totalReads, totalRelOwn, totalStore, frameFallback);
    }
}
