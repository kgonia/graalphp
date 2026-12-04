package pl.codeloom.php.b1;

import pl.codeloom.php.ir.IrUnit.*;
import static pl.codeloom.php.b1.B1Cfg.*;

import java.util.*;

/** Build backwards from continuations. A cleanup which throws targets the enclosing exception region. */
final class B1CfgLowerer {
    private final List<Block> blocks = new ArrayList<>();
    private final int exit = block(new Leave(), -1, -1);

    private final Set<Integer> statementBound;
    private final int receiverLocal;
    private boolean needsReceiverLocal;
    private B1CfgLowerer(Set<Integer> statementBound, int receiverLocal) {
        this.statementBound = statementBound;
        this.receiverLocal = receiverLocal;
    }

    static B1Cfg lower(IrFunction f) { return lower(f, Set.of()); }

    static B1Cfg lower(IrFunction f, Set<Integer> statementBound) {
        B1CfgLowerer graph = new B1CfgLowerer(statementBound, f.locals().size());
        var jumps = new HashMap<String, Integer>();
        graph.marks(f.body(), jumps);
        int start = graph.sequence(f.body(), graph.exit, graph.exit, new Exits(graph.exit, List.of(), jumps));
        if (graph.needsReceiverLocal) {
            List<String> locals = new ArrayList<>(f.locals());
            locals.add("#receiver");
            f = new IrFunction(f.id(), f.owner(), f.name(), f.at(), f.endLine(), f.returnType(), f.params(),
                    f.generator(), f.closure(), f.isStatic(), f.captures(), List.copyOf(locals), f.temps(), f.body(),
                    f.visibility(), f.attributes());
        }
        int entry = graph.block(new Enter(), start, graph.exit);
        int temps = f.temps().size();
        if (f.generator()) temps = new B1GeneratorLowerer(graph.blocks,temps).lower();
        return new B1Cfg(f, entry, graph.exit, List.copyOf(graph.blocks), B1Analysis.longLocals(f), temps);
    }

    private int block(Op op, int normal, int exceptional) {
        int id = blocks.size();
        blocks.add(new Block(id, op, normal, exceptional));
        return id;
    }

    private record LoopTargets(int stop, int again) {}
    private record Exits(int returns, List<LoopTargets> loops, Map<String,Integer> jumps) {
        Exits loop(int stop, int again) {
            var nested = new ArrayList<>(loops);
            nested.add(new LoopTargets(stop, again));
            return new Exits(returns, nested, jumps);
        }
    }

    private void marks(List<Statement> body, Map<String,Integer> into) {
        visitMarks(body, name -> into.computeIfAbsent(name, ignored -> block(new Pass(), -1, exit)));
    }

    private void connect(int id, int next) { blocks.set(id, new Block(id, new Pass(), next, exit)); }

    /** Remap only edges leaving the protected body. Internal gotos keep their targets. */
    private Exits through(Exits exits, List<Statement> body, java.util.function.IntUnaryOperator wrap) {
        var inner = new HashSet<String>();
        visitMarks(body, inner::add);
        var jumps = new HashMap<>(exits.jumps);
        jumps.replaceAll((name, id) -> inner.contains(name) ? id : wrap.applyAsInt(id));
        return new Exits(wrap.applyAsInt(exits.returns), exits.loops.stream()
                .map(l -> new LoopTargets(wrap.applyAsInt(l.stop), wrap.applyAsInt(l.again))).toList(), jumps);
    }

    private static void visitMarks(List<Statement> body, java.util.function.Consumer<String> mark) {
        for (Statement stmt : body) switch (stmt) {
            case Mark m -> mark.accept(m.name());
            case Branch b -> { visitMarks(b.yes(),mark); visitMarks(b.no(),mark); }
            case Loop l -> visitMarks(l.body(),mark);
            case Each e -> visitMarks(e.body(),mark);
            case TryCatch t -> { visitMarks(t.body(),mark); visitMarks(t.handler(),mark); }
            case Finally t -> { visitMarks(t.body(),mark); visitMarks(t.cleanup(),mark); }
            case Jump _, LoopExit _, ClassDeclaration _, FunctionDeclaration _, Region _ -> {}
        }
    }

    private int sequence(List<Statement> body, int next, int handler, Exits exits) {
        for (var stmt : body.reversed()) {
            next = switch (stmt) {
                case Branch b -> {
                    int yes = sequence(b.yes(), next, handler, exits);
                    int no = sequence(b.no(), next, handler, exits);
                    yield test(b.test(), yes, no, handler);
                }
                case Loop l -> {
                    int head = block(new Pass(), -1, handler);
                    int step = sequence(l.step(), head, handler, exits);
                    int run = sequence(l.body(), step, handler, exits.loop(next,step));
                    connect(head, test(l.test(), run, next, handler));
                    yield sequence(l.init(), head, handler, exits);
                }
                case Each e -> {
                    ReleaseTemps cleanup = new ReleaseTemps(List.of(new ReleaseTemp(e.iterator())));
                    Map<Integer,Integer> cleaned = new HashMap<>();
                    java.util.function.IntUnaryOperator end = target -> cleaned.computeIfAbsent(target,
                            k -> block(new Cleanup(cleanup,false), k, handler));
                    int fail = block(new Cleanup(cleanup,true), handler, handler);
                    int head = block(new Pass(), -1, fail);
                    int done = end.applyAsInt(next);
                    int run = sequence(e.body(), head, fail, through(exits,e.body(),end).loop(done,head));
                    connect(head, block(new NextEach(e, done), run, fail));
                    yield block(new StartEach(e), head, failedTest(e.source(),fail));
                }
                case Mark m -> {
                    int id = exits.jumps.get(m.name());
                    connect(id,next);
                    yield id;
                }
                case Jump j -> exits.jumps.get(j.name());
                case LoopExit l -> {
                    LoopTargets loop = exits.loops.get(exits.loops.size() - l.depth());
                    yield l.again() ? loop.again : loop.stop;
                }
                case Finally t -> {
                    Map<Integer,Integer> cancelled = new HashMap<>();
                    java.util.function.IntUnaryOperator cancel = target -> cancelled.computeIfAbsent(target,
                            k -> block(new Cancel(), k, handler));
                    // Each exit records its continuation, then enters the same finally body. A throw
                    // or return in that body cancels the suspended transfer before leaving the region.
                    Map<Integer,Integer> entries = new LinkedHashMap<>();
                    int cleanup = block(new Pass(), -1, handler);
                    java.util.function.IntUnaryOperator suspend = target -> entries.computeIfAbsent(target,
                            k -> block(new Suspend(k), cleanup, handler));
                    int normal = suspend.applyAsInt(next);
                    int exceptional = suspend.applyAsInt(handler);
                    Exits fromTry = through(exits, t.body(), suspend);
                    int resume = block(new Resume(List.copyOf(entries.keySet())), -1, handler);
                    int run = sequence(t.cleanup(), resume, cancel.applyAsInt(handler), through(exits, t.cleanup(), cancel));
                    connect(cleanup, run);
                    yield sequence(t.body(), normal, exceptional, fromTry);
                }
                case ClassDeclaration decl ->
                        statementBound.contains(decl.id()) ? block(new Declare(decl.id(),decl.name(), decl.at()), next, handler) : next;
                case FunctionDeclaration decl -> block(new DeclareFunction(decl.id(), decl.name(), decl.at()), next, handler);
                case TryCatch tc -> {
                    int caught = sequence(tc.handler(), next, handler, exits);
                    int match = block(new Catch(tc.type(), tc.variable()), caught, handler);
                    yield sequence(tc.body(), next, match, exits);
                }
                case Region r -> {
                    int normal = r.action() instanceof Return ? exits.returns : next;
                    int exceptional = handler;
                    if (!r.exceptional().slots().isEmpty())
                        exceptional = block(new Cleanup(r.exceptional(), true), handler, handler);
                    if (!r.normal().slots().isEmpty())
                        normal = block(new Cleanup(r.normal(), false), normal, exceptional);
                    // ArrayAccess dimension writes need a zval place. $this is a receiver, so give the
                    // ordinary WriteDim operation a hidden CV containing the same object.
                    if (r.action() instanceof WriteDim d && d.root() instanceof This) {
                        needsReceiverLocal = true;
                        WriteDim write = new WriteDim(new Read(receiverLocal), d.keys(), d.value());
                        int assign = block(new Execute(r.at(), write), normal, exceptional);
                        yield block(new Execute(r.at(), new Write(receiverLocal, d.root())), assign, exceptional);
                    }
                    yield block(new Execute(r.at(), r.action()), normal, exceptional);
                }
            };
        }
        return next;
    }

    private int failedTest(Test t, int handler) {
        return t.cleanup().slots().isEmpty() ? handler : block(new Cleanup(t.cleanup(), true), handler, handler);
    }
    private int test(Test t, int yes, int no, int handler) {
        return block(new TestBranch(t, no), yes, failedTest(t, handler));
    }
}
