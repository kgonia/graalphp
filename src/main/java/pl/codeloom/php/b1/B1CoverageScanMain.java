package pl.codeloom.php.b1;

import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;
import pl.codeloom.php.parser.Ast;
import pl.codeloom.php.parser.Names;
import pl.codeloom.php.parser.zend.ZendCompileError;
import pl.codeloom.php.parser.zend.ZendParser;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * B1CoverageScanMain [--wordpress=dir] [--phpt=dir [--selector=prefix]...] [--top-ir=20] [--top-builtins=30]
 * [--out=report.md]
 *
 * <p>The Pareto view of what keeps PHP code off the B1 level. A WordPress corpus is every *.php file under the
 * directory, by relative path; a .phpt corpus is a tests/phpt/extract.py tree, its cases/cases.txt in manifest order
 * minus the cases expected/results.txt marks skip. Each unit is lowered with {@link PhpIrLowerer#lowerB1File}; a
 * declined unit counts once, under the category of its first {@link PhpIrLowerer.UnsupportedIr}. A lowered unit is
 * also compiled ({@link B1Compiler#compileB1Eager} into a context of its own: its hidden classes are defined, so the JVM
 * verifies them, and nothing runs). A PHP compile-time fatal error is the unit's outcome whether the lowering raises
 * it or the compilation does while declaring (Cannot redeclare function strlen()). {@link PhpIrLowerer#lowerFile},
 * the Truffle-level subset, is counted alongside.
 *
 * <p>Missing builtins come from the parse tree of every parsed unit, declined ones included: calls by name, resolved
 * as PHP resolves them where they are written ({@link Names}: the namespace and use imports in effect; an unqualified
 * call in a namespace reaches the namespace's function if the corpus declares one, else the global function), minus
 * {@link B1RequestContext#registeredBuiltins}, the calls the lowerer lowers itself ({@link PhpIrLowerer#loweredCall})
 * and functions the corpus declares (WordPress: in any file; a case: in the case or in a file it includes by a
 * literal path, transitively). A call resolved to a namespaced function the corpus does not declare names no builtin.
 * Dynamic calls and string callbacks are not counted.
 *
 * <p>The report holds no times or absolute paths and breaks every tie by name, so a rerun on the same tree is
 * byte-identical (UTF-8, LF).
 */
public final class B1CoverageScanMain {
    private B1CoverageScanMain() {}

    enum Outcome { lowered, unsupported, compile_fatal, parse_error, other_error }

    private record Unit(String name, Path file) {}

    /** A call by name as PHP resolves it, folded: the function it calls, and for an unqualified call in a namespace
     * (not imported) the global function PHP falls back to when the namespace's does not exist, else null. */
    private record Callee(String name, String fallback) {
        /** The global function the call reaches unless the corpus declares {@link #name}; namespaced if it has a
         * backslash (then never a builtin). */
        String global() { return fallback != null ? fallback : name; }
    }

    /** A parsed unit's direct calls (callee to call sites), the fully qualified folded names of the functions it
     * declares, and its literal include targets relative to its directory. */
    private record Calls(Map<Callee, Integer> sites, Set<String> declared, List<String> includes) {}

    private record Scanned(Unit unit, Calls calls, Outcome outcome, boolean compiled) {}

    private static final class Tally {
        int units;
        int sites;
    }

    private static final class Blocker {
        int units;
        String detail;
        String example;
    }

    private static final class Corpus {
        final String title;
        final String noun;
        final String root;
        final Map<String, Integer> manifest = new java.util.LinkedHashMap<>();
        final EnumMap<Outcome, Integer> outcomes = new EnumMap<>(Outcome.class);
        final Map<String, EnumMap<Outcome, Integer>> bySuite = new TreeMap<>();
        int units, truffleLowered, compiled, ready;
        final Map<String, Blocker> blockers = new HashMap<>();
        final Map<String, Tally> missing = new HashMap<>();
        final Map<String, Tally> missingLowered = new HashMap<>();
        final List<String> compileFailures = new ArrayList<>();
        final List<String> otherErrors = new ArrayList<>();

        Corpus(String title, String noun, String root) {
            this.title = title;
            this.noun = noun;
            this.root = root;
        }
    }

    public static void main(String[] args) throws IOException {
        String wordpress = null, phpt = null, out = null;
        List<String> selectors = new ArrayList<>();
        int topIr = 20, topBuiltins = 30;
        for (String arg : args) {
            if (arg.startsWith("--wordpress=")) wordpress = arg.substring(12);
            else if (arg.startsWith("--phpt=")) phpt = arg.substring(7);
            else if (arg.startsWith("--selector=")) selectors.add(arg.substring(11).replace('\\', '/').replaceAll("/+$", ""));
            else if (arg.startsWith("--top-ir=")) topIr = positive(arg, 9);
            else if (arg.startsWith("--top-builtins=")) topBuiltins = positive(arg, 15);
            else if (arg.startsWith("--out=")) out = arg.substring(6);
            else throw new IllegalArgumentException("Unknown argument " + arg);
        }
        if (wordpress == null && phpt == null) throw new IllegalArgumentException("Expected --wordpress=dir and/or --phpt=dir");
        if (phpt == null && !selectors.isEmpty()) throw new IllegalArgumentException("--selector needs --phpt");
        Set<String> builtins = new B1RequestContext(OutputStream.nullOutputStream(), false).registeredBuiltins();
        List<Corpus> corpora = new ArrayList<>();
        if (wordpress != null) corpora.add(scanWordPress(Path.of(wordpress), display(wordpress), builtins));
        if (phpt != null) corpora.add(scanPhpt(Path.of(phpt), display(phpt), selectors, builtins));

        String report = report(corpora, builtins, topIr, topBuiltins);
        if (out != null) {
            Path target = Path.of(out);
            if (target.toAbsolutePath().getParent() != null) Files.createDirectories(target.toAbsolutePath().getParent());
            Files.writeString(target, report, StandardCharsets.UTF_8);
        }
        PrintStream stdout = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        stdout.print(summary(corpora, Math.min(topIr, 10), Math.min(topBuiltins, 10)));
        stdout.flush();
    }

    private static int positive(String arg, int prefix) {
        int value = Integer.parseInt(arg.substring(prefix));
        if (value < 1) throw new IllegalArgumentException(arg + ": must be at least 1");
        return value;
    }

    private static String display(String path) {
        return path.replace('\\', '/').replaceAll("/+$", "");
    }

    // ------------------------------------------------------------------ corpora

    private static Corpus scanWordPress(Path dir, String label, Set<String> builtins) throws IOException {
        List<Unit> units = new ArrayList<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".php") && Files.isRegularFile(p)).toList())
                units.add(new Unit(dir.relativize(file).toString().replace('\\', '/'), file));
        }
        units.sort(Comparator.comparing(Unit::name));
        if (units.isEmpty()) throw new IllegalArgumentException("No *.php files under " + dir);
        Corpus corpus = new Corpus("WordPress", "file", label);
        corpus.manifest.put("files", units.size());
        List<Scanned> scanned = new ArrayList<>();
        Set<String> declared = new HashSet<>();
        for (Unit unit : units) {
            Scanned s = scan(corpus, unit, unit.name(), suite(unit.name(), false));
            scanned.add(s);
            if (s.calls() != null) declared.addAll(s.calls().declared());
        }
        for (Scanned s : scanned) tallyCalls(corpus, s, declared, builtins);
        return corpus;
    }

    private static Corpus scanPhpt(Path root, String label, List<String> selectors, Set<String> builtins) throws IOException {
        Map<String, String> ledger = new HashMap<>();
        for (String row : Files.readAllLines(root.resolve("expected/results.txt"))) {
            String[] fields = row.split("\t");
            if (fields.length >= 2) ledger.put(fields[0], fields[1]);
        }
        List<String> manifest = new ArrayList<>();
        for (String name : Files.readAllLines(root.resolve("cases/cases.txt"))) if (!name.isEmpty()) manifest.add(name);
        Corpus corpus = new Corpus(".phpt", "case", label);
        List<String> chosen = new ArrayList<>();
        for (String name : manifest) {
            if (selectors.isEmpty() || selectors.stream().anyMatch(s -> name.equals(s) || name.startsWith(s + "/"))) chosen.add(name);
        }
        for (String selector : selectors) {
            if (chosen.stream().noneMatch(n -> n.equals(selector) || n.startsWith(selector + "/")))
                throw new IllegalArgumentException("No extracted cases matching " + selector);
        }
        int skipped = 0, ran = 0, timedOut = 0, unlisted = 0;
        Path cases = root.resolve("cases");
        Map<Path, Calls> support = new HashMap<>();
        for (String name : chosen) {
            String verdict = ledger.get(name);
            if ("skip".equals(verdict)) { skipped++; continue; }
            if ("ran".equals(verdict)) ran++;
            else if ("timeout".equals(verdict)) timedOut++;
            else unlisted++;
            Unit unit = new Unit(name, cases.resolve(name));
            Scanned s = scan(corpus, unit, name, suite(name, true));
            Set<String> declared = s.calls() == null ? Set.of() : included(cases, unit.file(), s.calls(), support);
            tallyCalls(corpus, s, declared, builtins);
        }
        corpus.manifest.put("manifest cases" + (selectors.isEmpty() ? "" : " (selected)"), chosen.size());
        corpus.manifest.put("skipped (SKIPIF)", skipped);
        corpus.manifest.put("ran on PHP", ran);
        corpus.manifest.put("timed out on PHP", timedOut);
        if (unlisted > 0) corpus.manifest.put("missing from results.txt", unlisted);
        corpus.manifest.put("scanned (runnable)", ran + timedOut + unlisted);
        return corpus;
    }

    /** The functions a case declares itself or in the files it includes by literal paths (transitively). */
    private static Set<String> included(Path cases, Path file, Calls calls, Map<Path, Calls> support) {
        Set<String> declared = new HashSet<>(calls.declared());
        ArrayDeque<Map.Entry<Path, Calls>> pending = new ArrayDeque<>();
        Set<Path> seen = new HashSet<>();
        Path start = file.toAbsolutePath().normalize();
        seen.add(start);
        pending.add(Map.entry(start, calls));
        Path top = cases.toAbsolutePath().normalize();
        while (!pending.isEmpty()) {
            Map.Entry<Path, Calls> next = pending.poll();
            for (String target : next.getValue().includes()) {
                Path resolved;
                try { resolved = next.getKey().getParent().resolve(target).normalize(); }
                catch (java.nio.file.InvalidPathException notAFile) { continue; }
                if (!resolved.startsWith(top) || !Files.isRegularFile(resolved) || !seen.add(resolved)) continue;
                Calls found = support.computeIfAbsent(resolved, B1CoverageScanMain::parseSupport);
                if (found == null) continue;
                declared.addAll(found.declared());
                pending.add(Map.entry(resolved, found));
            }
        }
        return declared;
    }

    private static Calls parseSupport(Path file) {
        try { return calls(ZendParser.parse(Files.readAllBytes(file)).ast()); }
        catch (IOException | RuntimeException | StackOverflowError unreadable) { return null; }
    }

    /** The row a unit's outcome is broken down under: a .phpt suite (Zend/tests, ext/standard/tests: the path through
     * its first "tests" directory; tests/lang: one more below a top-level one), or a WordPress top-level directory. */
    private static String suite(String name, boolean phpt) {
        String[] parts = name.split("/");
        if (phpt) {
            for (int i = 0; i < parts.length - 1; i++) {
                if (!parts[i].equals("tests")) continue;
                int end = i == 0 && parts.length > 2 ? 2 : i + 1;
                return String.join("/", List.of(parts).subList(0, end));
            }
            return parts.length > 1 ? parts[0] : "(root)";
        }
        return parts.length > 1 ? parts[0] + "/" : "(root)";
    }

    // ------------------------------------------------------------------ one unit

    private static Scanned scan(Corpus corpus, Unit unit, String logical, String suite) throws IOException {
        byte[] source = Files.readAllBytes(unit.file());
        corpus.units++;
        Calls calls = null;
        try {
            calls = calls(ZendParser.parse(source).ast());
        } catch (ZendCompileError parseError) {
            // Counted as parse_error by the lowering below.
        } catch (RuntimeException | StackOverflowError failure) {
            corpus.otherErrors.add(unit.name() + ": call scan: " + describe(failure));
        }
        Outcome outcome;
        IrUnit lowered = null;
        try {
            lowered = PhpIrLowerer.lowerB1File(logical, source, ignored -> false, ignored -> false);
            outcome = Outcome.lowered;
        } catch (PhpIrLowerer.UnsupportedIr declined) {
            outcome = Outcome.unsupported;
            Blocker blocker = corpus.blockers.computeIfAbsent(declined.category(), ignored -> new Blocker());
            if (blocker.units++ == 0) {
                blocker.detail = declined.getMessage();
                blocker.example = unit.name();
            }
        } catch (PhpCompileFatal fatal) {
            outcome = Outcome.compile_fatal;
        } catch (ZendCompileError parseError) {
            outcome = Outcome.parse_error;
        } catch (RuntimeException | StackOverflowError failure) {
            outcome = Outcome.other_error;
            corpus.otherErrors.add(unit.name() + ": lowerB1File: " + describe(failure));
        }
        boolean compiled = false;
        if (lowered != null) {
            try {
                B1Compiler.compileB1Eager(lowered, new B1RequestContext(OutputStream.nullOutputStream(), false), 7500);
                compiled = true;
                corpus.compiled++;
            } catch (PhpCompileFatal fatal) {
                // PHP's own fatal while the unit's declarations are linked (Cannot redeclare function strlen()), as
                // PHP raises it before running the file: the unit's outcome, not an internal error.
                outcome = Outcome.compile_fatal;
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                corpus.compileFailures.add(unit.name() + ": " + describe(failure));
            }
        }
        corpus.outcomes.merge(outcome, 1, Integer::sum);
        corpus.bySuite.computeIfAbsent(suite, ignored -> new EnumMap<>(Outcome.class)).merge(outcome, 1, Integer::sum);
        try {
            PhpIrLowerer.lowerFile(logical, source);
            corpus.truffleLowered++;
        } catch (RuntimeException | StackOverflowError declined) {
            // Only the count is compared; the B1 level is the one broken down.
        }
        return new Scanned(unit, calls, outcome, compiled);
    }

    private static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder(failure.toString());
        StackTraceElement[] trace = failure.getStackTrace();
        for (int i = 0; i < Math.min(3, trace.length); i++) text.append(" at ").append(trace[i]);
        return text.toString();
    }

    private static void tallyCalls(Corpus corpus, Scanned s, Set<String> declared, Set<String> builtins) {
        // Several callees can need one builtin (\bin2hex() and, in a namespace, bin2hex()): the unit counts once.
        Map<String, Integer> missing = new TreeMap<>();
        if (s.calls() != null) for (Map.Entry<Callee, Integer> call : s.calls().sites().entrySet()) {
            String name = missingBuiltin(call.getKey(), declared, builtins);
            if (name != null) missing.merge(name, call.getValue(), Integer::sum);
        }
        for (Map.Entry<String, Integer> call : missing.entrySet()) {
            add(corpus.missing, call.getKey(), call.getValue());
            if (s.outcome() == Outcome.lowered) add(corpus.missingLowered, call.getKey(), call.getValue());
        }
        if (s.outcome() == Outcome.lowered && missing.isEmpty() && s.compiled()) corpus.ready++;
    }

    /** The global function a call needs that B1 does not register, or null: the corpus declares the function it
     * calls (a namespaced one first, as PHP tries it first) or its global fallback, B1 registers that builtin, the
     * lowerer lowers the call itself, or the call is to a namespaced function the corpus does not declare (no
     * builtin is namespaced). */
    private static String missingBuiltin(Callee callee, Set<String> declared, Set<String> builtins) {
        if (declared.contains(callee.name())) return null;
        String global = callee.global();
        if (global.indexOf('\\') >= 0 || builtins.contains(global) || PhpIrLowerer.loweredCall(global) || declared.contains(global))
            return null;
        return global;
    }

    private static void add(Map<String, Tally> tallies, String name, int sites) {
        Tally tally = tallies.computeIfAbsent(name, ignored -> new Tally());
        tally.units++;
        tally.sites += sites;
    }

    // ------------------------------------------------------------------ syntax

    private static Calls calls(Ast root) {
        Walk walk = new Walk();
        if (root.is("AST_STMT_LIST")) walk.top(root, Names.GLOBAL);
        else walk.tree(root, Names.GLOBAL);
        return new Calls(walk.sites, walk.declared, walk.includes);
    }

    /** Walks the whole tree, function bodies left unread by the parser included. */
    private static final class Walk {
        final Map<Callee, Integer> sites = new HashMap<>();
        final Set<String> declared = new HashSet<>();
        final List<String> includes = new ArrayList<>();

        /** Top-level statements in order, as zend_compile_top_stmt sees them: a namespace or use statement sets the
         * names the statements after it resolve against (a braced namespace only its own). Returns the names in
         * effect after the list. */
        Names top(Ast list, Names names) {
            for (Object child : list.children()) {
                if (!(child instanceof Ast statement)) continue;
                switch (statement.kind) {
                    case "AST_NAMESPACE" -> {
                        names = Names.namespace(statement.get("name") instanceof String name ? name : null);
                        Ast body = statement.body();
                        if (body != null) {
                            top(body, names);
                            names = Names.GLOBAL;
                        }
                    }
                    case "AST_USE", "AST_GROUP_USE" -> names = imports(statement, names);
                    case "AST_STMT_LIST" -> names = top(statement, names);
                    default -> tree(statement, names);
                }
            }
            return names;
        }

        /** One statement's whole subtree, without recursion (php-ast chains such as long concatenations nest
         * deeper than a thread stack allows). Namespace and use statements are top-level only, so names hold. */
        void tree(Ast statement, Names names) {
            ArrayDeque<Ast> stack = new ArrayDeque<>();
            stack.push(statement);
            while (!stack.isEmpty()) {
                Ast n = stack.pop();
                switch (n.kind) {
                    case "AST_CALL" -> {
                        Callee callee = callee(n.get("expr"), names);
                        if (callee != null) sites.merge(callee, 1, Integer::sum);
                    }
                    // A function declared in a namespace, conditionally too, is that namespace's.
                    case "AST_FUNC_DECL" -> {
                        if (n.get("name") instanceof String name) declared.add(AsciiCase.lower(names.declared(name)));
                    }
                    case "AST_INCLUDE_OR_EVAL" -> {
                        String target = n.flags == 1 ? null : includeTarget(n.get("expr"), names);
                        if (target != null) includes.add(target);
                    }
                    default -> {}
                }
                // Leaves (names, literals) and absent children are not Ast. An unread body (pl.codeloom.php.parser.AstBody)
                // is a named value that is not an Ast either: read it here.
                for (Object child : n.children()) if (child instanceof Ast a) stack.push(a);
                Object stmts = n.get("stmts");
                if (stmts != null && !(stmts instanceof Ast) && n.body() instanceof Ast body) stack.push(body);
                for (Object child : n.namedValues()) if (child instanceof Ast a) stack.push(a);
            }
        }
    }

    /** The names with a use statement's imports (class, function and const; grouped or not). A group's kind is the
     * statement's (use function A\{b, c}), else each element's (use A\{function b, const C}), as in
     * zend_compile_group_use. */
    private static Names imports(Ast statement, Names names) {
        boolean group = statement.is("AST_GROUP_USE");
        Ast uses = group ? statement.node("uses") : statement;
        if (uses == null) return names;
        for (Object element : uses.children()) {
            if (!(element instanceof Ast use) || !(use.get("name") instanceof String target)) continue;
            int kind = !group || statement.flags != 0 ? statement.flags : use.flags;
            String name = group ? statement.get("prefix") + "\\" + target : target;
            names = names.use(kind, name, use.get("alias") instanceof String alias ? alias : null);
        }
        return names;
    }

    /** A call by name as PHP resolves it where it is written ({@link Names#functionName}); null for a dynamic callee. */
    private static Callee callee(Object expr, Names names) {
        if (!(expr instanceof Ast name) || !name.is("AST_NAME") || !(name.get("name") instanceof String text) || text.isEmpty())
            return null;
        String[] resolved = names.functionName(text, name.flags);
        return new Callee(AsciiCase.lower(resolved[0]), resolved[1] == null ? null : AsciiCase.lower(resolved[1]));
    }

    /** 'file.inc', __DIR__ . '/file.inc' and dirname(__FILE__) . '/file.inc', as a path relative to the including
     * file's directory (tests/phpt/oracle.sh runs a case from its directory, so a relative include starts there). */
    private static String includeTarget(Object expr, Names names) {
        // Absolute paths and stream wrappers (php://, user wrappers) name no support file in the tree.
        if (expr instanceof String literal) return literal.startsWith("/") || literal.contains("://") ? null : literal;
        if (!(expr instanceof Ast concat) || !concat.is("AST_BINARY_OP") || concat.flags != 8
                || !(concat.get("right") instanceof String tail) || !(concat.get("left") instanceof Ast left)) return null;
        Callee call = left.is("AST_CALL") ? callee(left.get("expr"), names) : null;
        boolean dir = left.is("AST_MAGIC_CONST") && left.flags == 348
                || call != null && "dirname".equals(call.global()) && left.node("args") != null
                && left.node("args").size() == 1 && left.node("args").child(0) instanceof Ast file
                && file.is("AST_MAGIC_CONST") && file.flags == 347;
        if (!dir) return null;
        String relative = tail.replaceAll("^/+", "");
        return relative.isEmpty() ? null : relative;
    }

    // ------------------------------------------------------------------ report

    private static <T> List<Map.Entry<String, T>> ranked(Map<String, T> map, Comparator<T> order) {
        List<Map.Entry<String, T>> entries = new ArrayList<>(map.entrySet());
        entries.sort(Map.Entry.<String, T>comparingByValue(order).thenComparing(Map.Entry.comparingByKey()));
        return entries;
    }
    private static final Comparator<Blocker> BY_UNITS = Comparator.comparingInt((Blocker b) -> b.units).reversed();
    private static final Comparator<Tally> BY_UNITS_THEN_SITES =
            Comparator.comparingInt((Tally t) -> t.units).reversed().thenComparing(Comparator.comparingInt((Tally t) -> t.sites).reversed());

    private static String percent(int part, int whole) {
        return whole == 0 ? "-" : String.format(Locale.ROOT, "%.1f%%", 100.0 * part / whole);
    }

    /** A Markdown table cell: pipes escaped, one line. */
    private static String cell(String text) {
        return text.replace("\\", "\\\\").replace("|", "\\|").replace("`", "\\`").replace("\n", " ").replace("\r", "");
    }
    private static String code(String text) {
        return "`" + text.replace("|", "\\|") + "`";
    }
    private static String builtinCell(String name) {
        return code(name + "()") + (PhpIrLowerer.frameSensitive(name) ? " (frame-sensitive: declined as " + code("AST_CALL(" + name + ")") + ")" : "");
    }

    private static String report(List<Corpus> corpora, Set<String> builtins, int topIr, int topBuiltins) {
        StringBuilder md = new StringBuilder();
        md.append("# B1 coverage scan\n\n");
        md.append("Generated by `pl.codeloom.php.b1.B1CoverageScanMain`. Each unit is lowered with ")
          .append("`PhpIrLowerer.lowerB1File` (the B1 language level); a lowered unit is compiled with `B1Compiler.compileB1` ")
          .append("into a throwaway context (hidden classes defined and verified, nothing executed). ")
          .append("A PHP compile-time fatal error is `compile_fatal` whether `lowerB1File` raises it or `compileB1` does while ")
          .append("declaring the unit's functions and classes (`Cannot redeclare function strlen()`). ")
          .append("`lowerFile` (the Truffle-level subset) is counted for comparison.\n\n");
        md.append("Missing builtins: direct calls by name in the parse tree of every parsed unit (declined units included), ")
          .append("resolved as PHP resolves them (the namespace and `use function` imports in effect; an unqualified call in a ")
          .append("namespace reaches that namespace's function if the corpus declares one, else the global one), ")
          .append("excluding the ").append(builtins.size()).append(" builtins `B1RequestContext` registers, the calls the lowerer lowers ")
          .append("itself (`func_get_args`, `call_user_func`, `call_user_func_array`) and functions declared by the corpus ")
          .append("(WordPress: any file; a `.phpt` case: the case or a file it includes by a literal path). ")
          .append("Calls to namespaced functions the corpus does not declare, dynamic calls and string callbacks are not counted.\n\n");
        for (Corpus corpus : corpora) section(md, corpus, topIr, topBuiltins);
        return md.toString();
    }

    private static void section(StringBuilder md, Corpus c, int topIr, int topBuiltins) {
        String units = c.noun + "s";
        md.append("## ").append(c.title).append(" (`").append(c.root).append("`)\n\n");
        md.append("| ").append(units).append(" | count | share |\n|---|---:|---:|\n");
        for (Map.Entry<String, Integer> row : c.manifest.entrySet())
            md.append("| ").append(row.getKey()).append(" | ").append(row.getValue()).append(" | |\n");
        for (Outcome outcome : Outcome.values()) {
            int n = c.outcomes.getOrDefault(outcome, 0);
            md.append("| `lowerB1File` ").append(outcome).append(" | ").append(n).append(" | ").append(percent(n, c.units)).append(" |\n");
        }
        int lowered = c.outcomes.getOrDefault(Outcome.lowered, 0);
        md.append("| `lowerFile` lowered (Truffle-level subset) | ").append(c.truffleLowered).append(" | ").append(percent(c.truffleLowered, c.units)).append(" |\n");
        md.append("| lowered and `compileB1` clean | ").append(c.compiled).append(" | ").append(percent(c.compiled, c.units)).append(" |\n");
        md.append("| lowered, compiled, no missing builtin call | ").append(c.ready).append(" | ").append(percent(c.ready, c.units)).append(" |\n\n");

        md.append("### By ").append(c.title.equals(".phpt") ? "suite" : "directory").append("\n\n| ").append(c.title.equals(".phpt") ? "suite" : "directory")
          .append(" | ").append(units);
        for (Outcome outcome : Outcome.values()) md.append(" | ").append(outcome);
        md.append(" |\n|---|---:");
        for (int i = 0; i < Outcome.values().length; i++) md.append("|---:");
        md.append("|\n");
        for (Map.Entry<String, EnumMap<Outcome, Integer>> row : c.bySuite.entrySet()) {
            int total = row.getValue().values().stream().mapToInt(Integer::intValue).sum();
            md.append("| ").append(code(row.getKey())).append(" | ").append(total);
            for (Outcome outcome : Outcome.values()) md.append(" | ").append(row.getValue().getOrDefault(outcome, 0));
            md.append(" |\n");
        }
        md.append('\n');

        int unsupported = c.outcomes.getOrDefault(Outcome.unsupported, 0);
        List<Map.Entry<String, Blocker>> blockers = ranked(c.blockers, BY_UNITS);
        md.append("### Top ").append(Math.min(topIr, blockers.size())).append(" first-blocker `UnsupportedIr` categories\n\n")
          .append(blockers.size()).append(" categories over ").append(unsupported).append(" unsupported ").append(units)
          .append("; sorted by ").append(units).append(" descending, then category. A unit counts once, under the first construct the lowerer declines.\n\n");
        md.append("| # | category | ").append(units).append(" | % of unsupported | sample | example |\n|---:|---|---:|---:|---|---|\n");
        for (int i = 0; i < Math.min(topIr, blockers.size()); i++) {
            Map.Entry<String, Blocker> row = blockers.get(i);
            md.append("| ").append(i + 1).append(" | ").append(code(row.getKey())).append(" | ").append(row.getValue().units)
              .append(" | ").append(percent(row.getValue().units, unsupported)).append(" | ").append(cell(row.getValue().detail))
              .append(" | ").append(code(row.getValue().example)).append(" |\n");
        }
        md.append('\n');

        List<Map.Entry<String, Tally>> missing = ranked(c.missing, BY_UNITS_THEN_SITES);
        md.append("### Top ").append(Math.min(topBuiltins, missing.size())).append(" missing builtins, all parsed ").append(units).append("\n\n")
          .append(missing.size()).append(" distinct missing functions; sorted by ").append(units)
          .append(" calling it descending, then call sites descending, then name. ").append("\"lowered ").append(units)
          .append("\": of those, how many already pass `lowerB1File`.\n\n");
        md.append("| # | function | ").append(units).append(" | call sites | lowered ").append(units).append(" |\n|---:|---|---:|---:|---:|\n");
        for (int i = 0; i < Math.min(topBuiltins, missing.size()); i++) {
            Map.Entry<String, Tally> row = missing.get(i);
            Tally inLowered = c.missingLowered.get(row.getKey());
            md.append("| ").append(i + 1).append(" | ").append(builtinCell(row.getKey())).append(" | ").append(row.getValue().units)
              .append(" | ").append(row.getValue().sites).append(" | ").append(inLowered == null ? 0 : inLowered.units).append(" |\n");
        }
        md.append('\n');

        List<Map.Entry<String, Tally>> missingLowered = ranked(c.missingLowered, BY_UNITS_THEN_SITES);
        md.append("### Top ").append(Math.min(topBuiltins, missingLowered.size())).append(" missing builtins in lowered ").append(units).append("\n\n")
          .append("The calls that stop the ").append(lowered).append(" ").append(units).append(" that already pass `lowerB1File` at run time ")
          .append("(`Call to undefined function`); ").append(missingLowered.size()).append(" distinct functions, same sort.\n\n");
        md.append("| # | function | lowered ").append(units).append(" | call sites |\n|---:|---|---:|---:|\n");
        for (int i = 0; i < Math.min(topBuiltins, missingLowered.size()); i++) {
            Map.Entry<String, Tally> row = missingLowered.get(i);
            md.append("| ").append(i + 1).append(" | ").append(builtinCell(row.getKey())).append(" | ").append(row.getValue().units)
              .append(" | ").append(row.getValue().sites).append(" |\n");
        }
        md.append('\n');

        if (!c.compileFailures.isEmpty() || !c.otherErrors.isEmpty()) {
            md.append("### Internal errors\n\n");
            for (String failure : c.compileFailures) md.append("- `compileB1`: ").append(cell(failure)).append('\n');
            for (String failure : c.otherErrors) md.append("- ").append(cell(failure)).append('\n');
            md.append('\n');
        }
    }

    private static String summary(List<Corpus> corpora, int topIr, int topBuiltins) {
        StringBuilder text = new StringBuilder();
        for (Corpus c : corpora) {
            text.append(c.title).append(" ").append(c.root).append(": ").append(c.units).append(' ').append(c.noun).append("s");
            for (Outcome outcome : Outcome.values()) text.append(' ').append(outcome).append('=').append(c.outcomes.getOrDefault(outcome, 0));
            text.append(" truffle_lowered=").append(c.truffleLowered).append(" compiled=").append(c.compiled)
                .append(" compile_failed=").append(c.compileFailures.size()).append(" ready=").append(c.ready).append('\n');
            List<Map.Entry<String, Blocker>> blockers = ranked(c.blockers, BY_UNITS);
            for (int i = 0; i < Math.min(topIr, blockers.size()); i++)
                text.append(String.format(Locale.ROOT, "  ir %2d %6d  %s%n", i + 1, blockers.get(i).getValue().units, blockers.get(i).getKey()));
            List<Map.Entry<String, Tally>> missing = ranked(c.missing, BY_UNITS_THEN_SITES);
            for (int i = 0; i < Math.min(topBuiltins, missing.size()); i++)
                text.append(String.format(Locale.ROOT, "  fn %2d %6d %7d  %s%n", i + 1, missing.get(i).getValue().units,
                        missing.get(i).getValue().sites, missing.get(i).getKey()));
            for (String failure : c.compileFailures) text.append("  COMPILE FAILURE ").append(failure).append('\n');
            for (String failure : c.otherErrors) text.append("  OTHER ERROR ").append(failure).append('\n');
        }
        return text.toString();
    }
}
