package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.ExceptionCatch;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static pl.codeloom.php.ir.IrUnit.*;

/** W3-2: the emitter in its parts. B1Analysis (which slot strategy a function gets, its CV facts and float CVs),
 * B1CfgLayout (block order, merged exception ranges, B1-01 outlining), the one B1BytecodeEmit behind the Frame,
 * JvmLocal and Leaf slot strategies, B1GeneratorLowerer's split of every expression kind that can hold a yield,
 * and javac's check that every IR dispatch is exhaustive. The fixtures' .stdout files are PHP 8.5.13's output. */
class W3ModularEmitterTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");
    /** Every optimization (leaf and JVM-local bodies), JVM locals without the leaf entry, frames only, no doubles. */
    private static final String[] MODES = {"", "b1.noLeaf", "b1.slow", "b1.noDoubles"};

    // ---------------------------------------------------------------- helpers

    private static IrUnit unit(String php) {
        return PhpIrLowerer.lowerB1File("w3_2.php", php.getBytes(StandardCharsets.UTF_8), name -> false, name -> false);
    }
    private static IrFunction function(IrUnit unit, String name) {
        return unit.functions().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(name));
    }
    private static Set<String> names(IrFunction f, Set<Integer> cvs) {
        return cvs.stream().map(f.locals()::get).collect(Collectors.toCollection(TreeSet::new));
    }
    private static Map<String, MethodModel> methods(byte[] bytes) {
        var methods = new TreeMap<String, MethodModel>();
        for (var method : ClassFile.of().parse(bytes).methods()) methods.put(method.methodName().stringValue(), method);
        return methods;
    }
    private static Set<String> bodies(B1Cfg cfg) {
        var names = new TreeSet<>(methods(B1ClassFileEmitter.measured(cfg, 7500).bytes()).keySet());
        names.retainAll(Set.of("run", "runAs", "runLeaf", "resumeBody"));
        return names;
    }
    private static <T> T with(String property, java.util.function.Supplier<T> body) {
        if (property.isEmpty()) return body.get();
        System.setProperty(property, "true");
        try { return body.get(); } finally { System.clearProperty(property); }
    }

    private static String run(Path file, int budget) {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Object.release(ctx, B1Compiler.runScript(ctx, file, budget));
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        return out.toString(StandardCharsets.UTF_8);
    }

    /** The fixture prints PHP's output in every mode and at every budget (220 outlines nearly every block). */
    private static void fixture(String name, int... budgets) throws Exception {
        Path file = FIXTURES.resolve(name + ".php").toAbsolutePath();
        String expected = Files.readString(FIXTURES.resolve(name + ".stdout")).replace("/fixtures/" + name + ".php",
                file.toString().replace(java.io.File.separatorChar, '/'));
        for (String mode : MODES) {
            for (int budget : budgets) {
                String actual = with(mode, () -> run(file, budget));
                assertEquals(expected, actual, name + " with " + (mode.isEmpty() ? "every optimization" : mode) + " at " + budget + " B");
            }
        }
    }

    // ---------------------------------------------------------------- B1Analysis

    private static final String STRATEGIES = """
            <?php
            function leaf_sum($a, $b) { return $a + $b * 2; }
            function leaf_text($s) { return strlen(trim($s)); }
            function calls($n) { return leaf_sum($n, 1); }
            function typed(int $a) { return $a; }
            function typed_obj(stdClass $a) { return $a; }
            function by_ref(&$a) { $a = 1; }
            function closure_maker($x) { return function () use ($x) { return $x; }; }
            function has_finally($a) { try { return $a; } finally { echo 'f'; } }
            function statics() { static $n = 0; $n++; return $n; }
            function by_ref_each(array $a) { foreach ($a as &$v) { $v = 1; } return $a; }
            function evals($c) { return eval($c); }
            function gen() { yield 1; }
            """;

    /** Which bodies a function's class gets: a leaf (runLeaf beside the JVM-local run), JVM locals (run), or frames
     * only (run, or a generator's resumeBody). A fast function's fiber body is a class of its own: its frame-based
     * run and runAs. */
    @Test void eligibilityPicksTheSlotStrategy() {
        IrUnit unit = unit(STRATEGIES);
        Map<String, List<Boolean>> expected = new HashMap<>();
        // name -> [fastEligible, leafEligible]
        expected.put("leaf_sum", List.of(true, true));
        expected.put("leaf_text", List.of(true, true));      // intrinsics only
        expected.put("calls", List.of(true, false));         // a PHP call
        expected.put("typed", List.of(true, true));          // simple-typed leaf (inline instanceof)
        expected.put("typed_obj", List.of(true, false));     // non-simple typed parameter
        expected.put("by_ref", List.of(true, false));        // a by-reference parameter
        expected.put("closure_maker", List.of(true, false)); // creates a closure
        expected.put("has_finally", List.of(true, false));   // try/finally
        expected.put("statics", List.of(true, false));       // JVM locals, the static CV boxed (W5-5.3)
        expected.put("by_ref_each", List.of(true, false));   // foreach by reference (JVM-local, not leaf)
        expected.put("evals", List.of(false, false));        // eval reads CVs by name
        expected.put("gen", List.of(false, false));          // suspends
        for (var entry : expected.entrySet()) {
            B1Cfg cfg = B1CfgLowerer.lower(function(unit, entry.getKey()));
            assertEquals(entry.getValue().get(0), B1Analysis.fastEligible(cfg), entry.getKey() + " fast");
            assertEquals(entry.getValue().get(1), B1Analysis.leafEligible(cfg), entry.getKey() + " leaf");
        }
        IrFunction closure = unit.functions().stream().filter(IrFunction::closure).findFirst().orElseThrow();
        B1Cfg closureCfg = B1CfgLowerer.lower(closure);
        assertTrue(B1Analysis.fastEligible(closureCfg));
        assertFalse(B1Analysis.leafEligible(closureCfg), "a closure with captures is no leaf");
        assertFalse(B1Analysis.fastEligible(B1CfgLowerer.lower(unit.functions().getFirst())), "a file body uses frames");

        B1Cfg leaf = B1CfgLowerer.lower(function(unit, "leaf_sum"));
        assertEquals(Set.of("run", "runLeaf"), bodies(leaf));
        assertEquals(Set.of("run"), with("b1.noLeaf", () -> bodies(leaf)));
        assertEquals(Set.of("run"), with("b1.slow", () -> bodies(leaf)));
        assertEquals(Set.of("run"), bodies(B1CfgLowerer.lower(function(unit, "calls"))));
        var fiber = methods(B1ClassFileEmitter.fiberBody(leaf, 7500, new B1Symbols(), false, Map.of()).bytes());
        assertTrue(fiber.keySet().containsAll(Set.of("run", "runAs")) && !fiber.containsKey("runLeaf"), fiber.keySet()::toString);
        assertEquals(B1ClassFileEmitter.RUN, fiber.get("run").methodTypeSymbol(), "the fiber body's run is a frame function's");
        assertEquals(Set.of("run"), bodies(B1CfgLowerer.lower(function(unit, "statics"))));
        assertEquals(Set.of("resumeBody", "run"), bodies(B1CfgLowerer.lower(function(unit, "gen"))));
        // A leaf body shorter than C2's inlining limit is padded to it, so it compiles as its own unit.
        int leafLength = methods(B1ClassFileEmitter.measured(leaf, 7500).bytes()).get("runLeaf")
                .findAttribute(Attributes.code()).orElseThrow().codeLength();
        assertTrue(leafLength >= B1ClassFileEmitter.LEAF_INLINE_LIMIT, "runLeaf " + leafLength + " B");
    }

    /** One walk gives every slot fact: bindings, counted temporaries, and the CVs assigned on every path. */
    @Test void slotFactsComeFromOneWalk() {
        IrUnit unit = unit("""
                <?php
                function facts(&$r, $p) {
                    global $g;
                    $a = [1];
                    $a[0] = 2;
                    $b = &$a;
                    $c = 1;
                    if ($p) { $d = 2; }
                    $e = strlen('x');
                    echo $c, $e, $d ?? 0;
                    return count($a);
                }
                """);
        IrFunction f = function(unit, "facts");
        B1Cfg cfg = B1CfgLowerer.lower(f);
        B1Analysis.Facts facts = B1Analysis.facts(cfg);
        // By-reference parameter, global, a dimension write's root and =& on both sides.
        assertEquals(Set.of("r", "g", "a", "b"), names(f, facts.boxable()));
        // A non-scalar StoreTemp is counted; an intrinsic's scalar result (strlen) is not.
        var stored = new HashMap<Integer, Expr>();
        B1Analysis.walk(f.body(), new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) {
                if (e instanceof StoreTemp t) stored.put(t.id(), t.value());
                return true;
            }
        });
        stored.forEach((id, value) -> {
            boolean counted = facts.counted().contains(id);
            if (value instanceof ArrayValue) assertTrue(counted, "array temporary " + id);
            if (value instanceof Call call && call.target().name().equals("strlen")) assertFalse(counted, "strlen temporary " + id);
        });
        // At the return: the parameters and every CV a whole statement assigned on all paths ($d only on one).
        var ret = cfg.blocks().stream().filter(b -> b.op() instanceof B1Cfg.Execute x && x.action() instanceof Return)
                .findFirst().orElseThrow();
        var defined = new TreeSet<Integer>();
        facts.defined()[ret.label()].stream().forEach(defined::add);
        assertEquals(Set.of("r", "p", "a", "c", "e"), names(f, defined));
    }

    /** Float CVs at their edges: op= that is no float arithmetic, a left CV its right operand assigns, captures. */
    @Test void floatCvsAtTheirEdges() throws Exception {
        IrUnit unit = unit(Files.readString(FIXTURES.resolve("w3_2_doubles.php")));
        Map<String, Set<String>> expected = new TreeMap<>();
        expected.put("concat_update", Set.of());           // .= makes a string
        expected.put("mod_update", Set.of());              // %= makes an int
        expected.put("shift_update", Set.of());            // <<= makes an int
        expected.put("float_update", Set.of("x"));         // *= and -= stay floats
        expected.put("deferred_left", Set.of("a", "b"));   // $a + ($a = 4.0): both stay floats
        expected.put("deferred_compare", Set.of("a"));     // the comparison's result is a bool
        expected.put("closure_by_value", Set.of("x"));     // use ($x) reads an assigned float
        expected.put("closure_by_ref", Set.of());          // use (&$x) binds it
        expected.put("maybe_undefined", Set.of());         // use ($x) may read it undefined
        expected.put("float_loop", Set.of("s"));           // $i is an int (and ++ addresses it)
        expected.put("increment_float", Set.of());         // ++ addresses it
        expected.put("foreach_float", Set.of("s"));        // the foreach value is bound
        expected.put("division", Set.of("x", "y", "z"));   // x / 0.0 throws instead of yielding a float
        expected.put("nan_compare", Set.of("n", "one"));
        expected.put("mixed_operand", Set.of("x", "y", "z")); // float arithmetic through the runtime helper
        expected.forEach((name, cvs) -> {
            IrFunction f = function(unit, name);
            assertEquals(cvs, names(f, B1Analysis.facts(B1CfgLowerer.lower(f)).doubles().cvs()), name);
        });
        assertEquals(Set.of(), with("b1.noDoubles", () -> B1Analysis.facts(B1CfgLowerer.lower(function(unit, "float_loop"))).doubles().cvs()));
        fixture("w3_2_doubles", 7500);
    }

    // ---------------------------------------------------------------- B1CfgLayout

    private static List<B1Cfg> cfgs(Path file, boolean b1Level) throws Exception {
        byte[] source = Files.readAllBytes(file);
        IrUnit unit = b1Level ? PhpIrLowerer.lowerB1File(file.toString(), source, name -> false, name -> false)
                : PhpIrLowerer.lowerFile(file.toString(), source);
        return unit.functions().stream().map(B1CfgLowerer::lower).toList();
    }

    /** Every block once; a block whose normal successor is not placed yet has it right after it (fall-through). */
    @Test void layoutPlacesNormalSuccessorsNext() throws Exception {
        var all = new ArrayList<B1Cfg>(cfgs(FIXTURES.resolve("w3_2_modes.php"), true));
        all.addAll(cfgs(Path.of("src/test/resources/compile/large-function.php"), false));
        int fallthroughs = 0;
        for (B1Cfg cfg : all) {
            int size = cfg.blocks().size();
            for (var chunk : List.of(new B1ClassFileEmitter.Chunk(1, size), new B1ClassFileEmitter.Chunk(1, Math.max(1, size / 2)))) {
                for (var region : new B1ClassFileEmitter.Chunk[]{null, chunk}) {
                    var order = B1CfgLayout.emissionOrder(cfg, region);
                    var position = new HashMap<Integer, Integer>();
                    for (int k = 0; k < order.size(); k++) assertNull(position.put(order.get(k).label(), k), "placed twice");
                    for (var block : cfg.blocks())
                        assertEquals(B1CfgLayout.inChunk(region, block.label()), position.containsKey(block.label()));
                    for (int k = 0; k < order.size(); k++) {
                        int normal = order.get(k).normal();
                        Integer at = normal >= 0 ? position.get(normal) : null;
                        if (at != null && at > k) {
                            assertEquals(k + 1, (int) at, "normal successor of " + order.get(k).label());
                            fallthroughs++;
                        }
                    }
                }
            }
            // B1CfgLowerer creates the entry last, so run falls into it (a generator's split adds blocks after it).
            if (!cfg.function().generator())
                assertEquals(cfg.entry(), B1CfgLayout.emissionOrder(cfg, null).getFirst().label(), "run starts at its entry");
            int[] incoming = B1CfgLayout.incoming(cfg);
            for (var block : cfg.blocks()) if (block.normal() >= 0) assertTrue(incoming[block.normal()] >= 1);
        }
        assertTrue(fallthroughs > 1000, fallthroughs + " fall-through edges");
    }

    /** Adjacent blocks unwinding to one handler share one exception-table range: no two adjacent entries have the
     * same handler, and a run of top-level statements (all unwinding to the leave) is a single range. */
    @Test void adjacentProtectedBlocksShareOneExceptionRange() throws Exception {
        IrUnit unit = unit("""
                <?php
                function three($a) { echo $a; echo $a; echo $a; }
                function guarded($a, $f) { try { echo $a; $f(1); echo $a; } catch (Exception $e) { echo 'caught'; } echo $a; }
                """);
        var ranges = new HashMap<String, Integer>();
        for (String name : List.of("three", "guarded")) {
            B1Cfg cfg = B1CfgLowerer.lower(function(unit, name));
            long protectedBlocks = cfg.blocks().stream()
                    .filter(b -> B1CfgLayout.protection(b.op()) == B1CfgLayout.Protection.PROTECTED).count();
            byte[] bytes = with("b1.noLeaf", () -> B1ClassFileEmitter.measured(cfg, 7500).bytes());
            var run = methods(bytes).get("run");
            var code = (CodeAttribute) run.findAttribute(Attributes.code()).orElseThrow();
            var entries = code.exceptionHandlers();
            for (int i = 0; i + 1 < entries.size(); i++) {
                ExceptionCatch a = entries.get(i), b = entries.get(i + 1);
                if (code.labelToBci(a.handler()) == code.labelToBci(b.handler()))
                    assertNotEquals(code.labelToBci(a.tryEnd()), code.labelToBci(b.tryStart()), name + ": unmerged adjacent ranges");
            }
            assertTrue(entries.size() < protectedBlocks, name + ": " + entries.size() + " ranges for " + protectedBlocks + " blocks");
            ranges.put(name, entries.size());
        }
        assertEquals(1, ranges.get("three"), "the entry and three statements share one range");
        assertEquals(B1CfgLayout.Protection.NEUTRAL, B1CfgLayout.protection(new B1Cfg.Pass()));
        assertEquals(B1CfgLayout.Protection.UNPROTECTED, B1CfgLayout.protection(new B1Cfg.Leave()));
        assertEquals(B1CfgLayout.Protection.UNPROTECTED, B1CfgLayout.protection(new B1Cfg.Resume(List.of(1))));
        assertEquals(B1CfgLayout.Protection.PROTECTED, B1CfgLayout.protection(new B1Cfg.Enter()));
    }

    /** B1-01: a region is halved, a one-block region is fragmented once (then only a finer grain makes it
     * smaller), and every emitted method fits. */
    @Test void outliningSplitsRegionsAndFragmentsBlocks() throws Exception {
        var chunks = new ArrayList<>(List.of(new B1ClassFileEmitter.Chunk(1, 9)));
        var fragmented = new HashSet<Integer>();
        assertTrue(B1CfgLayout.split(chunks, fragmented, 1));
        assertEquals(List.of(new B1ClassFileEmitter.Chunk(1, 5), new B1ClassFileEmitter.Chunk(5, 9)), chunks);
        assertTrue(B1CfgLayout.split(chunks, fragmented, 5));
        assertEquals(List.of(new B1ClassFileEmitter.Chunk(1, 5), new B1ClassFileEmitter.Chunk(5, 7), new B1ClassFileEmitter.Chunk(7, 9)), chunks);
        chunks.set(2, new B1ClassFileEmitter.Chunk(7, 8));
        assertTrue(B1CfgLayout.split(chunks, fragmented, 7));
        assertEquals(Set.of(7), fragmented, "a single block is fragmented at value boundaries");
        assertFalse(B1CfgLayout.split(chunks, fragmented, 7));
        assertThrows(IllegalStateException.class, () -> B1CfgLayout.split(chunks, fragmented, 3));
        assertThrows(IllegalArgumentException.class, () -> B1ClassFileEmitter.measured(cfgs(FIXTURES.resolve("w3_2_modes.php"), true).get(1), 7501));

        B1Cfg large = cfgs(Path.of("src/test/resources/compile/large-function.php"), false).stream()
                .filter(cfg -> cfg.function().name().equals("sql")).findFirst().orElseThrow();
        var emission = B1ClassFileEmitter.measured(large, 7500);
        var methods = methods(emission.bytes());
        assertTrue(emission.helpers() > 0 && methods.keySet().stream().anyMatch(n -> n.startsWith("dispatchRegion")), methods.keySet().toString());
        assertTrue(emission.maxCode() <= 7500);
        for (var cfg : cfgs(FIXTURES.resolve("w3_2_modes.php"), true)) {
            var small = B1ClassFileEmitter.measured(cfg, 220);
            assertTrue(small.maxCode() <= 220, cfg.function().name() + " " + small.maxCode());
            for (var method : methods(small.bytes()).values())
                assertTrue(method.findAttribute(Attributes.code()).orElseThrow().codeLength() <= 220, method.methodName().stringValue());
        }
    }

    /** Long and double locals are allocated in CV order, whatever order the set iterates in: before W3-2 the
     * order came from Set.copyOf's per-JVM hash salt, so the same function could get different local slots. */
    @Test void scalarLocalsAllocateInCvOrder() {
        IrFunction f = function(unit("<?php function longs() { $a = 1; $b = 2; $c = 3; $d = 4; return $a + $b + $c + $d; }"), "longs");
        B1Cfg cfg = B1CfgLowerer.lower(f);
        assertEquals(Set.of(0, 1, 2, 3), cfg.longLocals());
        var descending = new TreeSet<Integer>(Comparator.reverseOrder());
        descending.addAll(cfg.longLocals());
        var reordered = new B1Cfg(cfg.function(), cfg.entry(), cfg.exit(), cfg.blocks(), descending, cfg.tempCount());
        assertArrayEquals(B1ClassFileEmitter.emit(cfg), B1ClassFileEmitter.emit(reordered));
    }

    // ---------------------------------------------------------------- one emitter, three slot strategies

    /** Leaf, JVM-local and frame bodies (and fast functions inside a fiber, which run their frame body) print the
     * same output, diagnostics, traces and destructor order as PHP, unsplit and outlined. */
    @Test void slotStrategiesAgreeOnOutputExceptionsAndDestructors() throws Exception {
        fixture("w3_2_modes", 7500, 220);
    }

    // ---------------------------------------------------------------- B1GeneratorLowerer

    /** A yield in an operand of every expression and statement kind B1 lowers: after the split no operation but a
     * YieldPoint holds a yield, and each generator prints PHP's values in PHP's evaluation order. */
    @Test void generatorSplitsEveryOperandKind() throws Exception {
        var noYield = new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) { return !(e instanceof Yield); }
        };
        int generators = 0;
        for (B1Cfg cfg : cfgs(FIXTURES.resolve("w3_2_gen_operands.php"), true)) {
            if (!cfg.function().generator()) continue;
            generators++;
            int points = 0;
            for (var block : cfg.blocks()) {
                String where = cfg.function().name() + " block " + block.label();
                switch (block.op()) {
                    case B1Cfg.YieldPoint y -> {
                        points++;
                        assertTrue(B1Analysis.walk(y.key(), noYield) && B1Analysis.walk(y.value(), noYield), where);
                    }
                    case B1Cfg.Execute x -> assertTrue(B1Analysis.walk(x.action(), noYield), where);
                    case B1Cfg.TestBranch t -> assertTrue(B1Analysis.walk(t.test().value(), noYield), where);
                    case B1Cfg.StartEach s -> assertTrue(B1Analysis.walk(s.each().source().value(), noYield), where);
                    case B1Cfg.SendCall s -> assertTrue(B1Analysis.walk(s.arg().value(), noYield), where);
                    case B1Cfg.ResolveClass r -> assertTrue(B1Analysis.walk(r.value(), noYield), where);
                    case B1Cfg.ResolveCall r -> assertTrue(B1Analysis.walk(r.target().receiver(), noYield), where);
                    // An InvokeCall keeps the source arguments only for their slots: the SendCalls sent the values.
                    case B1Cfg.InvokeCall i -> assertTrue(B1Analysis.walk(i.call().target().receiver(), noYield), where);
                    case B1Cfg.AddArrayItem a -> assertTrue(B1Analysis.walk(a.item().key(), noYield) && B1Analysis.walk(a.item().value(), noYield), where);
                    case B1Cfg.InitArray _, B1Cfg.Receive _, B1Cfg.Enter _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.NextEach _,
                         B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _ -> {}
                }
            }
            assertTrue(points > 0, cfg.function().name() + " suspends");
        }
        assertTrue(generators >= 50, generators + " generators");
        fixture("w3_2_gen_operands", 7500, 220);
    }

    // ---------------------------------------------------------------- exhaustive dispatch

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
        Path main = Path.of("src/main/java/pl/codeloom/php");
        List<Path> sources = List.of(main.resolve("b1/B1Analysis.java"), main.resolve("b1/B1BytecodeEmit.java"),
                main.resolve("b1/B1CfgLowerer.java"), main.resolve("b1/B1GeneratorLowerer.java"),
                main.resolve("b1/B1CfgLayout.java"), main.resolve("b1/B1ClassFileEmitter.java"),
                main.resolve("bytecode/TruffleIrAdapter.java"));
        String ir = Files.readString(main.resolve("ir/IrUnit.java"));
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
