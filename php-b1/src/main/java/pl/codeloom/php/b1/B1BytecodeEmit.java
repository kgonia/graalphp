package pl.codeloom.php.b1;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.constant.ClassDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import pl.codeloom.php.b1.B1Analysis.ColdBranch;
import pl.codeloom.php.b1.B1Analysis.Doubles;
import pl.codeloom.php.b1.B1Analysis.Facts;
import pl.codeloom.php.b1.B1Analysis.Longs;
import pl.codeloom.php.b1.B1CfgLayout.LineStores;
import pl.codeloom.php.b1.B1ClassFileEmitter.Chunk;
import pl.codeloom.php.ir.IrSourceSpan;

import static java.lang.constant.ConstantDescs.*;
import static pl.codeloom.php.b1.B1ClassFileEmitter.*;
import static pl.codeloom.php.ir.AsciiCase.lower;
import static pl.codeloom.php.ir.IrUnit.*;

/** Emits one method body of a function's class: its prologue, its CFG blocks and every PHP operation. Each
 * operation is emitted here once, for every kind of body; where its CVs and temporaries live (frame slots, JVM
 * locals, or JVM locals of a call entered without a frame) is the body's {@link SlotStrategy}. */
final class B1BytecodeEmit {
    /** The slot strategy of a method: FRAME for a frame function's run (a fast function's fiber body's too), a
     * generator's resume body and every outlined region and fragment; JVM_LOCAL for a fast function's run; LEAF for runLeaf;
     * COLD for an outlined cold branch of a JVM_LOCAL method. */
    enum Mode { FRAME, JVM_LOCAL, LEAF, COLD }

    private static final ClassDesc GENERATOR = runtime("B1Generator"), BUILTINS = runtime("B1Builtins"), BUILTIN = runtime("B1Builtin"),
            BYTES = runtime("B1Bytes"), COLLECTOR = runtime("B1ArgCollector"),
            OBJECTS = ClassDesc.of("java.util.Objects"), MATH = ClassDesc.of("java.lang.Math");

    // run(ctx, self, callable, argv, arg0, arg1); fixed-arity entry points leave argv null. A region or fragment
    // receives the frame as its seventh argument (local 6).
    final B1Cfg cfg;
    final CodeBuilder c;
    final IrFunction f;
    final int frame, result, pending, keptBase;
    final Label[] labels;
    final List<byte[]> blobs;
    final Chunk chunk;
    final Fragments fragments;
    final LineStores lines;
    final B1CfgLayout.Ranges ranges;
    final SlotStrategy slots;
    /** JVM long locals of B1Cfg.longLocals, guarded long CVs (B1Analysis.Longs) and JVM double locals (B1Analysis.Doubles). */
    final Map<Integer, Integer> longs = new HashMap<>(), longCvSlots = new HashMap<>(), doubleSlots = new HashMap<>();
    final Doubles doubles;
    final Longs longCvs;
    final Set<Integer> scalarCvs, arrayCvs;
    final Set<String> scalarMethods;
    final BitSet[] mayBeAssigned;
    /** The blocks outside this chunk that it jumps to: each returns its pc to the region dispatcher. */
    final Set<Integer> edges = new TreeSet<>();
    /** The current block (or helper) is fragmented: its expression trees are emitted as helper methods. */
    boolean fragment;
    boolean diagnosticBoundary, deferredCv;
    Expr assignedOperand;
    /** Top-level Call of the current Execute block (if any), and current block label, for dead-CV move. */
    Call blockCall;
    int currentBlock = -1;
    final BitSet[] liveOut;
    final ColdBranch coldSelf;
    final Map<Integer, ColdBranch> coldEntries = new HashMap<>();
    final Set<Integer> coldSkipped = new java.util.HashSet<>();
    final Facts facts;
    /** The prologue's jump to the entry block (-1: none); it falls through when the entry is emitted first. */
    int fallInto = -1;
    /** When emitting a Call whose result is consumed by reference (BindRef, Return in &fn, or by-ref arg). */
    Call refWantCall;
    /** Temp id to the local holding the place made of it, while a Prepared place's dimensions are emitted. */
    final Map<Integer, Integer> heldPlaces = new HashMap<>();
    int refWantCallee = -1;
    int refWantArgIndex = -1;
    /** True while emitting a constant expression (e.g. parameter default) where property fetch is enum-only. */
    boolean inConstExpr;

    private static final B1Cfg.Op COLD_STUB_OP = new B1Cfg.Enter();

    B1BytecodeEmit(B1Cfg cfg, CodeBuilder c, LineStores lines, List<byte[]> blobs, Chunk chunk, Fragments fragments,
                   Mode mode, Facts facts) {
        this(cfg, c, lines, blobs, chunk, fragments, mode, facts, null);
    }

    B1BytecodeEmit(B1Cfg cfg, CodeBuilder c, LineStores lines, List<byte[]> blobs, Chunk chunk, Fragments fragments,
                   Mode mode, Facts facts, ColdBranch coldSelf) {
        this.cfg = cfg;
        this.c = c;
        this.lines = lines;
        this.blobs = blobs;
        this.chunk = chunk;
        this.fragments = fragments;
        this.facts = facts;
        this.coldSelf = coldSelf;
        f = cfg.function();
        frame = coldSelf != null ? 3 : chunk == null ? ref() : fragments.runParams();
        result = ref();
        pending = ref();
        scalarCvs = facts.scalarCvs();
        arrayCvs = facts.arrayCvs();
        scalarMethods = facts.scalarMethods();
        mayBeAssigned = facts.mayBeAssigned();
        liveOut = facts.liveOut();
        keptBase = B1Analysis.mayKeep(cfg, fragments.plainThis, arrayCvs) ? c.allocateLocal(TypeKind.INT) : -1;
        labels = new Label[chunk != null && chunk.end() == 0 ? 0 : cfg.blocks().size()];
        for (int i = 0; i < labels.length; i++) labels[i] = c.newLabel();
        ranges = new B1CfgLayout.Ranges(c, lines, labels.length);
        doubles = mode == Mode.FRAME || coldSelf != null ? Doubles.NONE : facts.doubles();
        longCvs = mode == Mode.FRAME || coldSelf != null ? Longs.NONE : facts.longs();
        if (mode == Mode.JVM_LOCAL && chunk == null && fragments.blocks.isEmpty() && !fragments.noCold) {
            for (ColdBranch cb : B1Analysis.coldBranches(cfg, facts, fragments.coldBudget, fragments.coldRunBytes)) {
                coldEntries.put(cb.entry(), cb);
                coldSkipped.addAll(cb.blocks());
                collectColdShared(cb, fragments.coldShared);
            }
        } else if (coldSelf != null) {
            for (ColdBranch child : coldSelf.children()) {
                coldEntries.put(child.entry(), child);
                coldSkipped.addAll(child.blocks());
            }
        }
        slots = switch (mode) {
            case FRAME -> new Frame(facts);
            case JVM_LOCAL -> new JvmLocal(facts);
            case LEAF -> new Leaf(facts);
            case COLD -> new Cold(facts, coldSelf);
        };
        lines.sink = slots::storeLine;
        // A region, fragment or cold branch receives the frame as a parameter; run's prologue activates once it stored it.
        lines.active = chunk != null || coldSelf != null;
    }

    private static void collectColdShared(ColdBranch cb, Set<Integer> out) {
        for (int id : cb.sharedCvs()) out.add(id);
        for (ColdBranch child : cb.children()) collectColdShared(child, out);
    }

    private static boolean[] reachableBlocks(B1Cfg cfg) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        boolean[] reach = new boolean[blocks.size()];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        reach[cfg.entry()] = true;
        q.add(cfg.entry());
        while (!q.isEmpty()) {
            B1Cfg.Block blk = blocks.get(q.poll());
            int n = blk.normal();
            if (n >= 0 && !reach[n]) { reach[n] = true; q.add(n); }
            if (!(blk.op() instanceof B1Cfg.Pass) && blk.exceptional() >= 0 && !reach[blk.exceptional()]) {
                reach[blk.exceptional()] = true; q.add(blk.exceptional());
            }
            if (blk.op() instanceof B1Cfg.TestBranch(_, int no) && no >= 0 && !reach[no]) {
                reach[no] = true; q.add(no);
            }
            if (blk.op() instanceof B1Cfg.NextEach(_, int end) && end >= 0 && !reach[end]) {
                reach[end] = true; q.add(end);
            }
        }
        return reach;
    }

    int ref() { return c.allocateLocal(TypeKind.REFERENCE); }
    /** The id of a folded symbol in the registry this unit is linked with. */
    int sym(String folded) { return fragments.symbols.of(folded); }
    SiteRef methodSiteDesc(String name) { return fragments.methodSite(name, sym(lower(name))); }
    SiteRef propSiteDesc(String name) { return fragments.propSite(name, sym("->" + name)); }
    void methodSite(String name) { methodSiteDesc(name).load(c); }
    void propSite(String name) { propSiteDesc(name).load(c); }

    /** A call site's cache: a constant of its own, or an element of the table of a class past its pool budget. */
    record SiteRef(DynamicConstantDesc<?> own, DynamicConstantDesc<?> table, int index) {
        CodeBuilder load(CodeBuilder c) { return own != null ? c.ldc(own) : c.ldc(table).loadConstant(index).aaload(); }
    }
    /** The frame and the context: the receiver and first argument of B1Frame's instance helpers. */
    void frameCtx() { c.aload(frame).aload(0); }
    Frame frameSlots() { return (Frame) slots; }

    Label target(int id) {
        if (chunk != null && (id < chunk.first() || id >= chunk.end())) edges.add(id);
        return labels[id];
    }
    void go(int id) { c.goto_(target(id)); }
    void line(int line) {
        lines.want = line;
        if (B1Compiler.PROFILE_CLASSES) c.lineNumber(line); // profilers attribute generated code to PHP lines
    }

    // ================================================================ blocks

    void emit(ClassDesc cls, String dispatcher) {
        if (!slots.prologue(cls, dispatcher)) return;
        List<B1Cfg.Block> order;
        if (coldSelf != null) {
            order = new ArrayList<>();
            for (B1Cfg.Block blk : B1CfgLayout.emissionOrder(cfg, null)) {
                if (coldSelf.blocks().contains(blk.label())
                        && (!coldSkipped.contains(blk.label()) || coldEntries.containsKey(blk.label()))) {
                    order.add(blk);
                }
            }
        } else if (!coldSkipped.isEmpty()) {
            boolean[] reach = reachableBlocks(cfg);
            order = new ArrayList<>();
            for (B1Cfg.Block blk : B1CfgLayout.emissionOrder(cfg, chunk)) {
                if (reach[blk.label()] && (!coldSkipped.contains(blk.label()) || coldEntries.containsKey(blk.label()))) {
                    order.add(blk);
                }
            }
        } else {
            order = B1CfgLayout.emissionOrder(cfg, chunk);
        }
        int[] incoming = B1CfgLayout.incoming(cfg);
        // A chunk's tableswitch reaches each of its blocks.
        boolean dispatched = chunk != null && chunk.end() - chunk.first() > 1;
        if (fallInto >= 0) {
            if (order.isEmpty() || order.getFirst().label() != fallInto) go(fallInto);
            else if (incoming[fallInto] == 1) lines.transparent.add(labels[fallInto]);
        }
        boolean[] diagnosticHandlers = new boolean[ranges.handlers.length];
        List<Label> diagnosticRethrows = new ArrayList<>();
        boolean[] keptHandlers = keptBase >= 0 ? new boolean[ranges.handlers.length] : null;
        for (int k = 0; k < order.size(); k++) {
            B1Cfg.Block block = order.get(k);
            ColdBranch cb = coldEntries.get(block.label());
            if (cb != null) {
                int next = k + 1 < order.size() ? order.get(k + 1).label() : -1;
                Label start = labels[block.label()];
                B1Cfg.Block stub = new B1Cfg.Block(block.label(), COLD_STUB_OP,
                        cb.normalExits().length == 1 && !cb.hasReturn() ? cb.normalExits()[0] : -1,
                        cb.hasExcExit() ? cb.excExit() : -1);
                ranges.enter(stub, start);
                c.labelBinding(start);
                int before = lines.emitted;
                emitColdCall(cb);
                ranges.extend(stub, before);
                emitColdDispatch(cb, next);
                continue;
            }
            if (keptHandlers != null && block.exceptional() >= 0 && B1Analysis.mayKeepAny(block.op(), fragments.plainThis, arrayCvs))
                keptHandlers[block.exceptional()] = true;
            int next = k + 1 < order.size() ? order.get(k + 1).label() : -1;
            fragment = fragments.blocks.contains(block.label());
            currentBlock = block.label();
            blockCall = topLevelCall(block.op());
            slots.enterBlock(block.label());
            Label start = labels[block.label()];
            ranges.enter(block, start);
            c.labelBinding(start);
            int before = lines.emitted;
            if (!block(block)) continue;
            if (diagnosticBoundary || fragment) {
                if (block.exceptional() >= 0) diagnosticHandlers[block.exceptional()] = true;
                else {
                    Label handler = c.newLabel(), end = c.newBoundLabel();
                    c.exceptionCatchAll(start, end, handler);
                    diagnosticRethrows.add(handler);
                }
            }
            ranges.extend(block, before);
            if (block.normal() != next) go(block.normal());
            else if (!dispatched && incoming[next] == 1) lines.transparent.add(labels[next]);
        }
        ranges.close();
        for (Label handler : diagnosticRethrows) {
            c.labelBinding(handler).astore(pending).aload(0).aload(pending)
                    .invokevirtual(CTX,"failedDiagnostic",sig(CD_Throwable,CD_Throwable)).athrow();
        }
        for (int i = 0; i < ranges.handlers.length; i++) {
            if (ranges.handlers[i] != null) {
                c.labelBinding(ranges.handlers[i]).astore(pending);
                if (diagnosticHandlers[i]) c.aload(0).aload(pending)
                        .invokevirtual(CTX,"failedDiagnostic",sig(CD_Throwable,CD_Throwable)).astore(pending);
                if (keptHandlers != null && keptHandlers[i]) c.aload(0).iload(keptBase).aload(pending)
                        .invokevirtual(CTX, "unwindKept", sig(CD_Throwable, CD_int, CD_Throwable)).astore(pending);
                go(i);
            }
        }
        slots.epilogue();
        if (chunk != null && !edges.isEmpty()) {
            Label save = c.newLabel();
            for (int id : edges) c.labelBinding(labels[id]).loadConstant(id).goto_(save);
            c.labelBinding(save).aload(frame).aload(result).putfield(FRAME,"result",CD_Object);
            c.aload(frame).aload(pending).putfield(FRAME,"pending",CD_Throwable).ireturn();
        }
    }

    void emitColdCall(ColdBranch cb) {
        ClassDesc[] params = new ClassDesc[4 + cb.readCvs().length + cb.movedCvs().length];
        params[0] = CTX; params[1] = OBJ; params[2] = CALLABLE; params[3] = FRAME;
        Arrays.fill(params, 4, params.length, CD_Object);
        MethodTypeDesc sig = MethodTypeDesc.of(cb.returnsInt() ? CD_int : CD_void, params);
        String name = fragments.coldHelper(sig, (code, ls) ->
                new B1BytecodeEmit(cfg, code, ls, blobs, null, fragments, Mode.COLD, facts, cb).emit(fragments.cls, null));
        JvmLocal jl = (JvmLocal) slots;
        // The caller owns counted cold CVs until its own leave, including exceptional exits.
        for (int id : cb.sharedCvs()) { jl.placeCv(id); c.pop(); }
        c.aload(0).aload(1).aload(2).aload(frame);
        for (int id : cb.readCvs()) {
            if (doubleSlots.containsKey(id)) {
                c.dload(doubleSlots.get(id));
                boxDouble();
            } else if (longCvSlots.containsKey(id)) {
                jl.readLongCvBoxed(id);
            } else if (longs.containsKey(id)) {
                c.lload(longs.get(id));
                boxLong();
            } else {
                c.aload(jl.cvs[id]);
            }
        }
        for (int id : cb.movedCvs()) {
            c.aload(jl.cvs[id]);
            c.getstatic(FRAME, "UNDEF", CD_Object).astore(jl.cvs[id]);
        }
        c.invokestatic(fragments.cls, name, sig);
    }

    private void emitColdTakeResult() {
        c.aload(frame).getfield(FRAME, "result", CD_Object).astore(result);
        c.aload(frame).aconst_null().putfield(FRAME, "result", CD_Object);
    }

    private void emitColdDispatch(ColdBranch cb, int next) {
        int[] exits = cb.normalExits();
        boolean[] retAt = cb.exitCarriesResult();
        if (exits.length == 0 && !cb.hasReturn()) {
            // Pure throw branch: invokestatic always throws via the stub's exception handler.
            c.aconst_null().athrow();
            return;
        }
        if (exits.length == 0) {
            emitColdTakeResult();
            if (cb.leaveBlock() != next) go(cb.leaveBlock());
            return;
        }
        if (exits.length == 1 && !cb.hasReturn()) {
            if (retAt[0]) emitColdTakeResult();
            if (exits[0] != next) go(exits[0]);
            return;
        }
        if (exits.length == 1) {
            // returnsInt(): -1 = return to leaveBlock, 0 = normal exit exits[0]
            Label merged = c.newLabel();
            c.ifge(merged);
            emitColdTakeResult();
            go(cb.leaveBlock());
            c.labelBinding(merged);
            if (retAt[0]) emitColdTakeResult();
            if (exits[0] != next) go(exits[0]);
            return;
        }
        // Multiple normal exits (0..exits.length-1), and -1 (default) if hasReturn.
        List<SwitchCase> cases = new ArrayList<>(exits.length);
        Label[] trampolines = new Label[exits.length];
        for (int i = 0; i < exits.length; i++) {
            if (retAt[i]) {
                trampolines[i] = c.newLabel();
                cases.add(SwitchCase.of(i, trampolines[i]));
            } else {
                cases.add(SwitchCase.of(i, target(exits[i])));
            }
        }
        Label defaultLbl = cb.hasReturn() ? c.newLabel() : cases.getFirst().target();
        c.tableswitch(0, exits.length - 1, defaultLbl, cases);
        for (int i = 0; i < exits.length; i++) {
            if (trampolines[i] != null) {
                c.labelBinding(trampolines[i]);
                emitColdTakeResult();
                go(exits[i]);
            }
        }
        if (cb.hasReturn()) {
            c.labelBinding(defaultLbl);
            emitColdTakeResult();
            if (cb.leaveBlock() != next) go(cb.leaveBlock());
        }
    }

    /** Emits a block's operation; false when the operation ended the block itself (it left or dispatched). */
    private boolean block(B1Cfg.Block block) {
        diagnosticBoundary = false;
        switch (block.op()) {
            case B1Cfg.Leave _ -> { slots.leave(); return false; }
            case B1Cfg.Enter _ -> {
                slots.bind();
                if (f.generator()) c.loadConstant(block.normal()).ireturn();
            }
            case B1Cfg.YieldPoint(Expr key, Expr value, boolean delegate, ReleaseTemps clean) -> {
                saveFlight();
                c.aload(frame).getfield(FRAME,"generator",GENERATOR).aload(0);
                if (key == null) c.getstatic(CALLABLE,"OMITTED",CD_Object); else expr(key);
                expr(value); c.loadConstant(delegate ? 1 : 0).loadConstant(block.normal())
                        .invokevirtual(GENERATOR,"pause",sig(CD_int,CTX,CD_Object,CD_Object,CD_boolean,CD_int));
                boolean drain = B1Analysis.mayKeep(key, fragments.plainThis, arrayCvs) || B1Analysis.mayKeep(value, fragments.plainThis, arrayCvs);
                if (!clean.slots().isEmpty() || drain) {
                    int status = c.allocateLocal(TypeKind.INT);
                    c.istore(status);
                    cleanup(clean,false);
                    if (drain) drainKept();
                    c.iload(status);
                }
                c.ireturn();
            }
            case B1Cfg.InitArray(int slot, int capacity) -> {
                slots.storeTemp(slot, true, () -> c.new_(ARRAY).dup().loadConstant(capacity)
                        .invokespecial(ARRAY, "<init>", sig(CD_void, CD_int)));
                c.pop();
            }
            case B1Cfg.AddArrayItem(IrSourceSpan at, int arraySlot, Item item) -> {
                line(at.line());
                slots.loadTemp(arraySlot);
                c.checkcast(ARRAY);
                item(item);
                c.pop();
                if (B1Analysis.mayKeep(item.key(), fragments.plainThis, arrayCvs)
                        || B1Analysis.mayKeep(item.value(), fragments.plainThis, arrayCvs)) drainKept();
            }
            case B1Cfg.Receive(int slot) -> {
                slots.storeTemp(slot, true, () -> c.aload(frame).getfield(FRAME,"generator",GENERATOR)
                        .invokevirtual(GENERATOR,"receive",sig(CD_Object)));
                c.pop();
            }
            case B1Cfg.ResolveClass(IrSourceSpan at, Expr value) -> {
                line(at.line());
                c.aload(0);
                expr(value);
                c.invokevirtual(CTX, "fetchDynamicClass", sig(CD_Object, CD_Object)).pop();
                if (B1Analysis.mayKeep(value, fragments.plainThis, arrayCvs)) drainKept();
            }
            case B1Cfg.ResolveCall(Target target, int calleeSlot, int collectorSlot) -> {
                slots.storeTemp(calleeSlot, false, () -> resolve(target,ref(),ref()));
                c.pop();
                if (collectorSlot >= 0) {
                    slots.storeTemp(collectorSlot, true, () -> {
                        c.aload(0);
                        slots.loadTemp(calleeSlot);
                        c.checkcast(CALLABLE).loadConstant(target.kind() == Dispatch.CONSTRUCTOR ? 1 : 0)
                                .invokestatic(COLLECTOR, "acquireForFrame", sig(COLLECTOR, CTX, CALLABLE, CD_boolean));
                    });
                    c.pop();
                }
                if (B1Analysis.mayKeep(target.receiver(), fragments.plainThis, arrayCvs)
                        || B1Analysis.mayKeep(target.dynamicName(), fragments.plainThis, arrayCvs)) drainKept();
            }
            case B1Cfg.SendCall(Argument arg, int index, int slot, int collectorSlot) -> {
                if (collectorSlot < 0) send(arg,index,callee(slot));
                else {
                    int col = ref();
                    slots.loadTemp(collectorSlot);
                    c.checkcast(COLLECTOR).astore(col);
                    emitFeedCollector(arg, col);
                }
            }
            case B1Cfg.InvokeCall(Call call, int slot, int dest, int collectorSlot) -> {
                int calleeLocal = callee(slot);
                slots.storeTemp(dest, true, () -> {
                    Target t = call.target();
                    int receiver = ref(), dynamic = ref();
                    c.aconst_null().astore(dynamic);
                    switch (t.kind()) {
                        case null -> throw new IllegalStateException("call without a dispatch kind"); // javac then checks every kind
                        case DYNAMIC -> {
                            expr(t.receiver());
                            c.astore(dynamic).aload(0).aload(dynamic).invokevirtual(CTX,"receiver",sig(OBJ,CD_Object));
                        }
                        case CONSTRUCTOR -> {
                            slots.loadTemp(t.receiver() instanceof StoreTemp st ? st.id() : ((LoadTemp) t.receiver()).id());
                            c.checkcast(OBJ);
                        }
                        case METHOD -> {
                            slots.loadTemp(t.receiver() instanceof StoreTemp st ? st.id() : ((LoadTemp) t.receiver()).id());
                            c.astore(dynamic).aload(0).aload(dynamic).invokevirtual(CTX,"dynamicMethodReceiver",sig(OBJ,CD_Object));
                        }
                        case STATIC -> {
                            if (fiberStatic(t)) c.aconst_null();
                            else if (t.receiver() instanceof Literal(Object cls)) c.aload(0).aload(calleeLocal).aload(1).ldc((String) cls)
                                    .invokevirtual(CTX,"staticReceiver",sig(OBJ,CALLABLE,OBJ,CD_String));
                            else {
                                slots.loadTemp(t.receiver() instanceof StoreTemp st ? st.id() : ((LoadTemp) t.receiver()).id()); c.astore(dynamic);
                                c.aload(0).aload(calleeLocal).aload(1).aload(dynamic)
                                        .invokevirtual(CTX,"dynamicStaticReceiver",sig(OBJ,CALLABLE,OBJ,CD_Object));
                            }
                        }
                        case FUNCTION -> c.aconst_null();
                    }
                    c.astore(receiver);
                    if (collectorSlot < 0) {
                        invoke(call,calleeLocal,receiver,dynamic);
                    } else {
                        int col = ref();
                        slots.loadTemp(collectorSlot);
                        c.checkcast(COLLECTOR).astore(col);
                        emitInvokeCollector(call, calleeLocal, receiver, dynamic, col);
                    }
                });
                c.pop();
                cleanup(call.cleanup(),false);
                if (call.target().kind() == Dispatch.DYNAMIC && B1Analysis.mayKeep(call.target().receiver(), fragments.plainThis, arrayCvs)) drainKept();
            }
            case B1Cfg.Pass _ -> {}
            case B1Cfg.Suspend(int continuation) -> {
                // exit() unwinds past finally blocks (zend_is_unwind_exit)
                c.aload(pending).instanceOf(EXIT).ifne(target(continuation));
                saveFlight();
                c.aload(frame).loadConstant(continuation).invokevirtual(FRAME,"suspend",sig(CD_void,CD_int));
                loadFlight();
            }
            case B1Cfg.Cancel _ -> {
                saveFlight();
                frameCtx(); c.invokevirtual(FRAME,"cancel",sig(CD_void,CTX));
                loadFlight();
            }
            case B1Cfg.Resume(List<Integer> targets) -> {
                c.aload(frame).invokevirtual(FRAME,"resume",sig(CD_int));
                loadFlight();
                if (chunk != null) { saveFlight(); c.ireturn(); return false; }
                List<SwitchCase> cases = targets.stream().map(id -> SwitchCase.of(id,target(id))).toList();
                c.lookupswitch(target(targets.getFirst()),cases);
                return false;
            }
            case B1Cfg.TestBranch(Test test, int no) -> {
                if (test.value() instanceof Literal(Boolean flag) && test.cleanup().slots().isEmpty()) {
                    if (!flag) go(no);
                    break;
                }
                line(test.at().line()); truth(test.value());
                if (diagnosticBoundary || fragment) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
                cleanup(test.cleanup(),false);
                if (pureLeafBody() || B1Analysis.mayKeep(test.value(), fragments.plainThis, arrayCvs)) drainKept();
                c.ifeq(target(no));
            }
            case B1Cfg.StartEach(Each each) -> {
                line(each.source().at().line());
                slots.startEach(each);
                cleanup(each.source().cleanup(),false);
                if (pureLeafBody() || B1Analysis.mayKeep(each.source().value(), fragments.plainThis, arrayCvs)) drainKept();
            }
            case B1Cfg.NextEach(Each each, int end) -> slots.nextEach(each, end);
            case B1Cfg.DeclareFunction(int id, String name, IrSourceSpan at) -> {
                line(at.line());
                c.aload(0).aload(2).loadConstant(id).ldc(lower(name))
                        .invokevirtual(CTX,"declareFunction",sig(CD_void,CALLABLE,CD_int,CD_String));
            }
            case B1Cfg.Declare(int id, String name, IrSourceSpan at) -> {
                line(at.line());
                c.aload(0).aload(2).loadConstant(id).ldc(lower(name))
                        .invokevirtual(CTX,"declareClass",sig(CD_void,CALLABLE,CD_int,CD_String));
            }
            case B1Cfg.Execute(IrSourceSpan at, Action action) -> {
                line(at.line());
                assignedOperand = switch (action) {
                    case Write w -> directOperand(w.value());
                    case WriteDim w -> directOperand(w.value());
                    case WriteProperty w -> directOperand(w.value());
                    case WriteNamedProperty w -> directOperand(w.value());
                    case WriteGlobal w -> directOperand(w.value());
                    case WriteStatic w -> directOperand(w.value());
                    case Bind _, BindRef _, CoalesceDim _, Unset _, Global _, StaticVar _, Echo _, Return _, Raise _, Evaluate _ -> null;
                };
                action(action);
                assignedOperand = null;
                if (diagnosticBoundary || fragment) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
                if (pureLeafBody() || B1Analysis.mayKeep(action, fragments.plainThis, arrayCvs)) drainKept();
            }
            case B1Cfg.Cleanup(ReleaseTemps temps, boolean unwind) -> cleanup(temps, unwind);
            case B1Cfg.Catch(String type, int id) -> {
                c.aload(pending).ldc(lower(type)).invokestatic(THROWN,"matches",sig(CD_boolean,CD_Throwable,CD_String))
                        .ifeq(target(block.exceptional()));
                c.aload(0).invokevirtual(CTX,"caught",sig(CD_void));
                slots.catchCv(id);
                // A return cancelled by a throwing cleanup no longer owns its protected value.
                c.aload(0).aload(result);
                fallthrough();
                c.astore(result).invokestatic(OBJ,"release",sig(CD_void,CTX,CD_Object));
            }
        }
        return true;
    }

    /** The result of falling off the end: null, or a script's 1 (an eval'd body's null). */
    void fallthrough() {
        if (f.fileBody()) {
            Label script = c.newLabel(), done = c.newLabel();
            c.aload(2).getfield(CALLABLE,"evalBody",CD_boolean).ifeq(script).aconst_null().goto_(done).labelBinding(script);
            literal(1L); c.labelBinding(done);
        } else c.aconst_null();
    }

    void saveFlight() {
        c.aload(frame).aload(result).putfield(FRAME,"result",CD_Object);
        c.aload(frame).aload(pending).putfield(FRAME,"pending",CD_Throwable);
    }
    void loadFlight() {
        c.aload(frame).getfield(FRAME,"result",CD_Object).astore(result);
        c.aload(frame).getfield(FRAME,"pending",CD_Throwable).astore(pending);
    }

    void allocateLongs() {
        // Ascending, so the local numbering does not depend on the set's iteration order.
        for (int id : new TreeSet<>(cfg.longLocals())) {
            int slot = c.allocateLocal(TypeKind.LONG);
            longs.put(id, slot);
            c.lconst_0().lstore(slot);
        }
    }

    void cleanup(ReleaseTemps temps, boolean unwind) { slots.release(temps, unwind); }
    void initKept() {
        if (keptBase >= 0) c.aload(0).invokevirtual(CTX, "keptMark", sig(CD_int)).istore(keptBase);
    }
    /** A pure leaf skips the per-operand drain around StoreTemp (the temporary does not retain), so a statement or
     * branch drains every value its operation kept, not only residual ones; drainKept() decides per block. */
    boolean pureLeafBody() { return slots instanceof Leaf leaf && leaf.pure; }
    void drainKept() {
        if (keptBase >= 0 && (!(slots instanceof Leaf leaf && leaf.pure)
                || currentBlock >= 0 && B1Analysis.mayKeepAny(cfg.blocks().get(currentBlock).op(), fragments.plainThis,
                        B1Analysis.leafKnownArrays(cfg.blocks().get(currentBlock), facts, leaf.arrays))))
            c.aload(0).iload(keptBase).invokevirtual(CTX, "drainKept", sig(CD_void, CD_int));
    }

    boolean cvMayBeAssigned(int id, Expr rhs) {
        return slots instanceof Cold || mayBeAssigned == null || currentBlock < 0
                || mayBeAssigned[currentBlock].get(id) || B1Analysis.writesCv(rhs, id);
    }

    // ================================================================ statements

    void action(Action action) {
        switch (action) {
            case Echo(Expr value) -> { c.aload(0); expr(value); c.invokevirtual(CTX,"echo",sig(CD_void,CD_Object)); }
            case Write(int id, Expr value) -> {
                if (doubleSlots.containsKey(id)) { emitDouble(value); c.dstore(doubleSlots.get(id)); }
                else if (longCvSlots.containsKey(id)) writeLongCv(id, value);
                else if (longs.containsKey(id)) c.loadConstant((Long) ((Literal) value).value()).lstore(longs.get(id));
                else if (slots instanceof JvmLocal jl && !(slots instanceof Leaf leaf && leaf.pure)
                        && !jl.boxable.contains(id) && !scalarCvs.contains(id)
                        && value instanceof StoreTemp(int t, Expr inner) && B1Analysis.owned(inner)
                        && jl.rcTemp(t) && !facts.loadedTemps().contains(t)) {
                    // Transfer owned temp directly into non-boxable CV: skips retain + releaseOwned + cycles.dropped.
                    expr(value);
                    slots.forgetTemp(t);
                    if (cvMayBeAssigned(id, value)) {
                        c.aload(jl.cvs[id]).astore(jl.scratchOld);
                        jl.setCv(id);
                        c.aload(0).aload(jl.scratchOld).invokestatic(FRAME, "releaseOwned", sig(CD_void, CTX, CD_Object));
                    } else {
                        jl.setCv(id);
                    }
                }
                else if (slots instanceof Frame fr && fr.hasFacts
                        && !fr.boxable.contains(id) && !scalarCvs.contains(id)
                        && value instanceof StoreTemp(int t, Expr inner) && B1Analysis.owned(inner)
                        && fr.rcTemp(t) && !facts.loadedTemps().contains(t)) {
                    // Transfer owned temp directly into non-boxable frame CV: skips retain + releaseTemp + cycles.dropped.
                    boolean mayAssigned = cvMayBeAssigned(id, value);
                    if (mayAssigned) frameCtx(); else c.aload(frame);
                    c.loadConstant(id);
                    expr(value);
                    slots.forgetTemp(t);
                    if (mayAssigned) c.invokevirtual(FRAME, "writeUncounted", sig(CD_void, CTX, CD_int, CD_Object));
                    else c.invokevirtual(FRAME, "writeScalar", sig(CD_void, CD_int, CD_Object));
                }
                else slots.writeCv(id, value, () -> expr(value));
            }
            case Bind(int id, Expr source) -> slots.bindCv(id, () -> place(source));
            case BindRef(Expr target, Expr source) -> emitBindRef(target, source, false);
            case WriteGlobal(Expr name, Expr value, boolean local) -> {
                int n = ref(), v = ref();
                expr(name); c.astore(n);
                expr(value); c.astore(v);
                c.aload(0).aload(n).invokevirtual(CTX,local ? "localPlace" : "globalPlace",sig(REF,CD_Object)).aload(0).aload(v)
                        .invokevirtual(REF,"set",sig(CD_void,CTX,CD_Object));
            }
            case WriteStatic(StaticProperty p, Expr value) -> {
                if (p.isDynamic()) {
                    int cls = ref(), prop = ref(), v = ref();
                    if (p.owner() != null) c.ldc(p.owner()); else expr(p.dynamicOwner());
                    c.astore(cls);
                    if (p.name() != null) c.ldc(p.name()); else expr(p.dynamicName());
                    c.astore(prop);
                    expr(value); c.astore(v);
                    c.aload(0).aload(cls).aload(prop).invokevirtual(CTX, "staticPropertyDynAssign", sig(REF, CD_Object, CD_Object))
                            .aload(0).aload(v).invokevirtual(REF, "setProperty", sig(CD_void, CTX, CD_Object));
                } else {
                    int v = ref();
                    expr(value); c.astore(v);
                    c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX, "staticPropertyAssign", sig(REF, CD_String, CD_String));
                    c.aload(0).aload(v)
                            .invokevirtual(REF,"setProperty",sig(CD_void,CTX,CD_Object));
                }
            }
            case Global(int id) -> slots.globalCv(id);
            case StaticVar(int id, Expr init) -> slots.staticCv(id, init);
            case Unset(Expr root, Expr key) -> {
                if (key == null) switch (root) {
                    case Property(Expr recv, String name) -> {
                        c.aload(0); expr(recv); c.ldc(name).invokevirtual(CTX,"unsetProperty",sig(CD_void,CD_Object,CD_String));
                    }
                    case NamedProperty(Expr recv, Expr name, boolean quiet) -> {
                        c.aload(0); expr(recv); expr(name); c.invokevirtual(CTX,"unsetNamedProperty",sig(CD_void,CD_Object,CD_Object));
                    }
                    case StaticProperty p -> {
                        if (p.isDynamic()) {
                            c.aload(0);
                            if (p.owner() != null) c.ldc(p.owner()); else expr(p.dynamicOwner());
                            if (p.name() != null) c.ldc(p.name()); else expr(p.dynamicName());
                            c.invokevirtual(CTX, "unsetStaticPropertyDyn", sig(CD_void, CD_Object, CD_Object));
                        } else {
                            c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX,"unsetStaticProperty",sig(CD_void,CD_String,CD_String));
                        }
                    }
                    case GlobalVar(Expr name, boolean quiet, boolean local) -> { c.aload(0); expr(name); c.invokevirtual(CTX,local ? "unsetLocal" : "unsetGlobal",sig(CD_void,CD_Object)); }
                    default -> slots.unsetCv(((Read) root).local());
                }
                else if (nestedUnset(root)) {
                    unsetPlace(root); c.aload(0); expr(key);
                    c.invokestatic(REF,"unsetElementOf",sig(CD_void,REF,CTX,CD_Object));
                }
                else if (root instanceof Property(This _, String name) && f.owner() != null) {
                    SiteRef site = propSiteDesc(name);
                    if (!fragment && longCvs.pure(key)) {
                        Label slow = c.newLabel(), done = c.newLabel();
                        int lk = c.allocateLocal(TypeKind.LONG);
                        emitPureLong(key, slow); c.lstore(lk);
                        site.load(c).aload(0).aload(1).lload(lk)
                                .invokevirtual(PROP_SITE, "unsetDimLong", sig(CD_void, CTX, OBJ, CD_long))
                                .goto_(done).labelBinding(slow);
                        site.load(c).aload(0).aload(1);
                        expr(key);
                        c.invokevirtual(PROP_SITE, "unsetDim", sig(CD_void, CTX, OBJ, CD_Object));
                        c.labelBinding(done);
                    } else {
                        site.load(c).aload(0).aload(1);
                        expr(key);
                        c.invokevirtual(PROP_SITE, "unsetDim", sig(CD_void, CTX, OBJ, CD_Object));
                    }
                }
                else if (root instanceof This) {
                    c.aload(0); expr(root); expr(key); c.invokevirtual(CTX,"offsetUnset",sig(CD_void,CD_Object,CD_Object));
                }
                else { place(root); c.aload(0); expr(key); c.invokevirtual(REF,"unsetElement",sig(CD_void,CTX,CD_Object)); }
            }
            case WriteNamedProperty(Expr recv, Expr name, Expr value) -> {
                // ZEND_ASSIGN_OBJ: computed operands are evaluated first and owned by their temporaries; CV and
                // property-chain operands are fetched when the assignment executes, after the value (PHP's
                // delayed fetches), so the value's side effects cannot free an operand still in use.
                boolean deferRecv = B1Analysis.delayable(recv), deferName = B1Analysis.delayable(name);
                int r = -1, n = -1, v = ref();
                if (deferRecv) recv = held(recv); else { r = ref(); writeReceiver(recv); c.astore(r); }
                if (deferName) name = held(name); else { n = ref(); expr(name); c.astore(n); }
                expr(value); c.astore(v);
                if (deferRecv) writeReceiver(recv); else c.aload(r);
                c.checkcast(OBJ).aload(0);
                if (deferName) expr(name); else c.aload(n);
                c.aload(v).invokevirtual(OBJ,"writeNamed",sig(CD_void,CTX,CD_Object,CD_Object));
            }
            case CoalesceDim(int local, Expr key, Expr value) -> {
                int k = ref(), v = ref();
                Label present = c.newLabel();
                expr(key); c.astore(k).aload(0);
                slots.quietCv(local);
                c.aload(k).iconst_1()
                        .invokevirtual(CTX,"dim",sig(CD_Object,CD_Object,CD_Object,CD_boolean)).ifnonnull(present);
                expr(value); c.astore(v);
                place(new Read(local)); c.aload(0).aload(k).iconst_0().aload(v)
                        .invokevirtual(REF,"writeElement",sig(CD_void,CTX,CD_Object,CD_boolean,CD_Object));
                c.labelBinding(present);
            }
            case WriteDim dim -> {
                List<Expr> keys = dim.keys();
                if (slots instanceof JvmLocal jl && keys.size() == 1 && dim.root() instanceof Read(int id)) {
                    Expr key = keys.getFirst();
                    boolean append = key == null;
                    if (!fragment && append && longCvs.pure(dim.value())) {
                        Label slow = c.newLabel(), done = c.newLabel();
                        int lv = c.allocateLocal(TypeKind.LONG);
                        emitPureLong(dim.value(), slow); c.lstore(lv);
                        c.aload(0).aload(jl.cvs[id]).lload(lv)
                                .invokestatic(FRAME, "appendLongVal", sig(CD_Object, CTX, CD_Object, CD_long));
                        jl.setCv(id);
                        c.goto_(done).labelBinding(slow);
                        expr(dim.value()); int v = ref(); c.astore(v);
                        c.aload(0).aload(jl.cvs[id]).aconst_null().iconst_1().aload(v)
                                .invokestatic(FRAME, "writeDim", sig(CD_Object, CTX, CD_Object, CD_Object, CD_boolean, CD_Object));
                        jl.setCv(id);
                        c.labelBinding(done);
                        break;
                    }
                    if (!fragment && append && !doubleSlots.isEmpty() && floatNode(dim.value())) {
                        int dv = c.allocateLocal(TypeKind.DOUBLE);
                        emitDouble(dim.value()); c.dstore(dv);
                        c.aload(0).aload(jl.cvs[id]).dload(dv)
                                .invokestatic(FRAME, "appendDoubleVal", sig(CD_Object, CTX, CD_Object, CD_double));
                        jl.setCv(id);
                        break;
                    }
                    if (!fragment && !append && !dim.early(0) && longCvs.pure(key)) {
                        if (longCvs.pure(dim.value())) {
                            Label slow = c.newLabel(), done = c.newLabel();
                            int lv = c.allocateLocal(TypeKind.LONG), kl = c.allocateLocal(TypeKind.LONG);
                            emitPureLong(dim.value(), slow); c.lstore(lv);
                            emitPureLong(key, slow); c.lstore(kl);
                            c.aload(0).aload(jl.cvs[id]).lload(kl).lload(lv)
                                    .invokestatic(FRAME, "writeDimLongVal", sig(CD_Object, CTX, CD_Object, CD_long, CD_long));
                            jl.setCv(id);
                            c.goto_(done).labelBinding(slow);
                            expr(dim.value()); int v = ref(); c.astore(v);
                            c.aload(0).aload(jl.cvs[id]); expr(key); c.iconst_0().aload(v)
                                    .invokestatic(FRAME, "writeDim", sig(CD_Object, CTX, CD_Object, CD_Object, CD_boolean, CD_Object));
                            jl.setCv(id);
                            c.labelBinding(done);
                            break;
                        }
                        if (!doubleSlots.isEmpty() && floatNode(dim.value())) {
                            Label slow = c.newLabel(), done = c.newLabel();
                            int dv = c.allocateLocal(TypeKind.DOUBLE), kl = c.allocateLocal(TypeKind.LONG);
                            emitDouble(dim.value()); c.dstore(dv);
                            emitPureLong(key, slow); c.lstore(kl);
                            c.aload(0).aload(jl.cvs[id]).lload(kl).dload(dv)
                                    .invokestatic(FRAME, "writeDimDoubleVal", sig(CD_Object, CTX, CD_Object, CD_long, CD_double));
                            jl.setCv(id);
                            c.goto_(done).labelBinding(slow);
                            c.aload(0).aload(jl.cvs[id]); expr(key); c.iconst_0().dload(dv); boxDouble();
                            c.invokestatic(FRAME, "writeDim", sig(CD_Object, CTX, CD_Object, CD_Object, CD_boolean, CD_Object));
                            jl.setCv(id);
                            c.labelBinding(done);
                            break;
                        }
                        Label slow = c.newLabel(), done = c.newLabel();
                        expr(dim.value()); int v = ref(); c.astore(v);
                        int kl = c.allocateLocal(TypeKind.LONG);
                        emitPureLong(key, slow); c.lstore(kl);
                        c.aload(0).aload(jl.cvs[id]).lload(kl).aload(v)
                                .invokestatic(FRAME, "writeDimLong", sig(CD_Object, CTX, CD_Object, CD_long, CD_Object));
                        jl.setCv(id);
                        c.goto_(done).labelBinding(slow);
                        c.aload(0).aload(jl.cvs[id]); expr(key); c.iconst_0().aload(v)
                                .invokestatic(FRAME, "writeDim", sig(CD_Object, CTX, CD_Object, CD_Object, CD_boolean, CD_Object));
                        jl.setCv(id);
                        c.labelBinding(done);
                        break;
                    }
                    int k = -1;
                    if (!append && dim.early(0)) { expr(key); k = ref(); c.astore(k); }
                    expr(dim.value()); int v = ref(); c.astore(v);
                    boolean evalKeyBeforeCv = !append && !dim.early(0) && !B1Analysis.pure(key);
                    if (evalKeyBeforeCv) { expr(key); k = ref(); c.astore(k); }
                    c.aload(0).aload(jl.cvs[id]);
                    if (append) c.aconst_null();
                    else if (dim.early(0) || evalKeyBeforeCv) c.aload(k);
                    else expr(key);
                    c.loadConstant(append ? 1 : 0).aload(v)
                            .invokestatic(FRAME, "writeDim", sig(CD_Object, CTX, CD_Object, CD_Object, CD_boolean, CD_Object));
                    jl.setCv(id);
                    break;
                }
                if (keys.size() == 1 && dim.root() instanceof Property(This _, String name) && f.owner() != null) {
                    Expr key = keys.getFirst();
                    boolean append = key == null;
                    int k = -1;
                    if (!append && dim.early(0)) { expr(key); k = ref(); c.astore(k); }
                    expr(dim.value()); int v = ref(); c.astore(v);
                    boolean evalKeyBefore = !append && !dim.early(0) && !B1Analysis.pure(key);
                    if (evalKeyBefore) { expr(key); k = ref(); c.astore(k); }
                    SiteRef site = propSiteDesc(name);
                    if (!append && !dim.early(0) && !evalKeyBefore && !fragment && longCvs.pure(key)) {
                        Label slow = c.newLabel(), done = c.newLabel();
                        int lk = c.allocateLocal(TypeKind.LONG);
                        emitPureLong(key, slow); c.lstore(lk);
                        site.load(c).aload(0).aload(1).lload(lk).aload(v)
                                .invokevirtual(PROP_SITE, "writeDimLong", sig(CD_void, CTX, OBJ, CD_long, CD_Object))
                                .goto_(done).labelBinding(slow);
                        site.load(c).aload(0).aload(1);
                        expr(key);
                        c.iconst_0().aload(v)
                                .invokevirtual(PROP_SITE, "writeDim", sig(CD_void, CTX, OBJ, CD_Object, CD_boolean, CD_Object));
                        c.labelBinding(done);
                    } else {
                        site.load(c).aload(0).aload(1);
                        if (append) c.aconst_null();
                        else if (dim.early(0) || evalKeyBefore) c.aload(k);
                        else expr(key);
                        c.loadConstant(append ? 1 : 0).aload(v)
                                .invokevirtual(PROP_SITE, "writeDim", sig(CD_void, CTX, OBJ, CD_Object, CD_boolean, CD_Object));
                    }
                    break;
                }
                emitWriteDim(dim, false);
            }
            case WriteProperty(Expr recv, String name, Expr value) -> {
                expr(value); int val = ref(); c.astore(val);
                propSite(name); c.aload(0); writeReceiver(recv); c.aload(val)
                        .invokevirtual(PROP_SITE, "write", sig(CD_void, CTX, CD_Object, CD_Object));
            }
            case Return(Expr value) -> {
                if (f.returnsByRef()) {
                    emitReturnByRef(value);
                    break;
                }
                if (value instanceof StoreTemp(int t, Expr inner) && B1Analysis.owned(inner)
                        && !facts.loadedTemps().contains(t)
                        && ((slots instanceof JvmLocal jl && !(slots instanceof Leaf leaf && leaf.pure) && jl.rcTemp(t))
                            || (slots instanceof Frame fr && fr.hasFacts && fr.rcTemp(t)))) {
                    expr(value);
                    slots.forgetTemp(t);
                    c.astore(result);
                    break;
                }
                if (slots instanceof JvmLocal jl && value instanceof Read(int id) && jl.returnMoves(id, jl.here, currentBlock)) {
                    // Moved into the result. A caller that discards it makes php-src copy nothing, and the CV is
                    // released in its order among the CVs, while the discard releases a result before them: the
                    // leave releases it in the CV's place (B1Frame.MOVED); other bodies keep the CV when discarding.
                    if (jl.movesInPlace(id)) {
                        c.aload(jl.cvs[id]).astore(result).getstatic(FRAME, "MOVED", CD_Object).astore(jl.cvs[id]);
                        break;
                    }
                    Label discarded = c.newLabel(), returned = c.newLabel();
                    if (slots instanceof Leaf leaf) c.iload(leaf.flags).iconst_2().iand().ifne(discarded);
                    else c.aload(frame).invokevirtual(FRAME, "discardsResult", sig(CD_boolean)).ifne(discarded);
                    c.aload(jl.cvs[id]).astore(result).getstatic(FRAME, "UNDEF", CD_Object).astore(jl.cvs[id]).goto_(returned);
                    c.labelBinding(discarded).aconst_null().astore(result);
                    c.labelBinding(returned);
                    break;
                }
                expr(value);
                boolean scalarRet = B1Analysis.uncounted(value, scalarCvs, scalarMethods)
                        || (value instanceof CheckedReturn && B1Analysis.scalarType(f.returnType()));
                if (!scalarRet) c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
                c.astore(result);
            }
            case Raise(Expr value) -> {
                c.aload(0); expr(value);
                c.invokestatic(THROWN,"from",sig(THROWN,CTX,CD_Object)).athrow();
            }
            case Evaluate(Expr value) -> {
                if (value instanceof Update update) {
                    assignedOperand = directOperand(update.value().left());
                    action(new Write(update.local(), update.value()));
                    break;
                }
                if (!fragment && value instanceof Increment(int id, boolean up, _) && longCvSlots.containsKey(id)) {
                    int slot = longCvSlots.get(id), cvObj = ((JvmLocal) slots).cvs[id];
                    Label slow = c.newLabel(), done = c.newLabel();
                    c.aload(cvObj).ifnonnull(slow);
                    c.lload(slot).loadConstant(up ? Long.MAX_VALUE : Long.MIN_VALUE).lcmp().ifeq(slow);
                    c.lload(slot).loadConstant(up ? 1L : -1L).ladd().lstore(slot).goto_(done);
                    c.labelBinding(slow);
                    ((JvmLocal) slots).incrementLongSlow(id, up, false); c.pop();
                    c.labelBinding(done);
                    break;
                }
                if (value instanceof Silence silence) silence(silence.value(), true);
                else expr(value);
                c.pop();
            }
        }
    }

    private static Expr directOperand(Expr value) {
        return value instanceof StoreTemp temp ? directOperand(temp.value()) : value instanceof Read ? value : null;
    }

    /** The operand and its discarded result belong to the @ live range, including every exceptional exit. */
    private void silence(Expr value, boolean discard) {
        int token = c.allocateLocal(TypeKind.INT);
        int failure = ref();
        // A constructor's result is a VAR and is freed by the enclosing statement after END_SILENCE.
        // Calls produce TMP_VARs: their discarded result and their consumed operands die inside @.
        int preserved = value instanceof StoreTemp temp && (!discard || temp.value() instanceof Call call
                && call.target().kind() == Dispatch.CONSTRUCTOR) ? temp.id() : -1;
        List<ReleaseTemp> consumed = new ArrayList<>();
        B1Analysis.walk(value, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) {
                if (e instanceof StoreTemp temp && temp.id() != preserved) consumed.add(new ReleaseTemp(temp.id()));
                return true;
            }
        });
        Label start = c.newLabel(), end = c.newLabel(), handler = c.newLabel(), done = c.newLabel();
        c.aload(0).invokevirtual(CTX,"beginSilence",sig(CD_int)).istore(token).labelBinding(start);
        expr(value);
        if (discard && preserved < 0) {
            c.pop();
            c.aconst_null();
        } else if (preserved < 0 && !consumed.isEmpty()) {
            c.aload(0).swap().invokevirtual(CTX,"keepSilenceResult",sig(CD_Object,CD_Object));
        }
        cleanup(new ReleaseTemps(List.copyOf(consumed)), false);
        c.labelBinding(end).aload(0).iload(token).invokevirtual(CTX,"endSilence",sig(CD_void,CD_int)).goto_(done);
        c.labelBinding(handler).astore(failure).aload(0).iload(token)
                .invokevirtual(CTX,"endSilence",sig(CD_void,CD_int)).aload(failure).athrow();
        c.labelBinding(done).exceptionCatchAll(start, end, handler);
    }

    // ================================================================ literals

    void boxLong() { c.invokestatic(FRAME,"boxLong",sig(CD_Long,CD_long)); }
    void boxDouble() { c.invokestatic(CD_Double,"valueOf",sig(CD_Double,CD_double)); }
    void bool() { c.invokestatic(CD_Boolean,"valueOf",sig(CD_Boolean,CD_boolean)); }

    void literal(Object value) {
        if (value == null) c.aconst_null();
        else if (value instanceof Long n) {
            if (n == 0L) c.getstatic(FRAME, "L0", CD_Object);
            else if (n == 1L) c.getstatic(FRAME, "L1", CD_Object);
            else { c.loadConstant(n); boxLong(); }
        }
        else if (value instanceof Boolean b) c.getstatic(CD_Boolean,b ? "TRUE" : "FALSE",CD_Boolean);
        else if (value instanceof Double d) c.loadConstant(d).invokestatic(CD_Double,"valueOf",sig(CD_Double,CD_double));
        else if (value instanceof byte[] || value instanceof String text && text.getBytes(StandardCharsets.UTF_8).length > B1LiteralBlob.BYTE_THRESHOLD) blob(new Literal(value),CD_Object);
        else if (fragments.texts != null) {
            c.ldc(DynamicConstantDesc.ofNamed(TEXTS_BOOTSTRAP,"texts",BYTES.arrayType(),fragments.texts.blob))
                    .loadConstant(fragments.texts.of((String) value)).aaload();
        }
        else c.ldc(DynamicConstantDesc.ofNamed(TEXT_BOOTSTRAP,"text",BYTES,(String)value));
    }
    /** The index of a blob in this class; an identical blob (the same literal in the fiber body) is shared. */
    int blobIndex(byte[] data) {
        for (int i = 0; i < blobs.size(); i++) if (Arrays.equals(blobs.get(i), data)) return i;
        blobs.add(data);
        return blobs.size() - 1;
    }
    void blob(Expr e, ClassDesc type) {
        int index = blobIndex(B1LiteralBlob.encode(e));
        c.ldc(DynamicConstantDesc.ofNamed(LITERAL_BOOTSTRAP,"literal",type,index));
    }
    void indices(int[] slots) {
        if (fragments.texts != null) { // a class past the pool budget keeps its slot sets in one table
            c.ldc(DynamicConstantDesc.ofNamed(SLOT_SETS_BOOTSTRAP,"slotSets",INTS.arrayType(),fragments.texts.slotBlob))
                    .loadConstant(fragments.texts.slotSet(slots)).aaload();
            return;
        }
        ByteBuffer bytes = ByteBuffer.allocate(slots.length * Integer.BYTES);
        bytes.asIntBuffer().put(slots);
        int index = blobIndex(bytes.array());
        c.ldc(DynamicConstantDesc.ofNamed(INDICES_BOOTSTRAP,"indices",INTS,index));
    }

    /** Partition list-shaped operations too. This keeps a single variadic call, parameter
     * list, or nonconstant array literal from becoming an indivisible oversized CFG block. */
    interface RangeItem { void emit(B1BytecodeEmit body, int index, int carrier); }
    void range(ClassDesc type, int carrier, int start, int end, int batch, RangeItem item) {
        if (end - start <= batch) {
            for (int i = start; i < end; i++) item.emit(this,i,carrier);
            return;
        }
        int runParams = fragments.runParams();
        int carrierSlot = runParams + 1;
        MethodTypeDesc signature = fragments.stepSig().changeReturnType(CD_void).insertParameterTypes(carrierSlot, type);
        String name = fragments.helper(signature, body -> {
            int mid = (start + end) >>> 1;
            body.range(type, carrierSlot, start, mid, batch, item);
            body.range(type, carrierSlot, mid, end, batch, item);
            body.c.return_();
        });
        for (int i = 0; i < runParams; i++) c.aload(i);
        c.aload(frame).aload(carrier).invokestatic(fragments.cls,name,signature);
    }

    // ================================================================ conditions and floats

    /** isset() of a place as a JVM boolean: magic properties ask __isset, ArrayAccess objects offsetExists. */
    void isset(Expr place) {
        if (place instanceof This) { c.aload(1).invokestatic(OBJECTS,"nonNull",sig(CD_boolean,CD_Object)); return; }
        if (place instanceof QuietProperty(Expr recv, String name)) {
            propSite(name); c.aload(0); expr(recv);
            c.invokevirtual(PROP_SITE, "isset", sig(CD_boolean, CTX, CD_Object));
        } else if (place instanceof NamedProperty(Expr recv, Expr name, boolean quiet)) {
            c.aload(0); expr(recv); expr(name); c.invokevirtual(CTX,"issetNamedProperty",sig(CD_boolean,CD_Object,CD_Object));
        } else if (place instanceof StaticProperty p) {
            if (p.isDynamic()) {
                c.aload(0);
                if (p.owner() != null) c.ldc(p.owner()); else expr(p.dynamicOwner());
                if (p.name() != null) c.ldc(p.name()); else expr(p.dynamicName());
                c.invokevirtual(CTX, "issetStaticPropertyDyn", sig(CD_boolean, CD_Object, CD_Object));
            } else {
                c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX,"issetStaticProperty",sig(CD_boolean,CD_String,CD_String));
            }
        } else if (place instanceof Dim(Expr base, Expr key, boolean quiet) && quiet) {
            if (!fragment && (longCvs.pure(key) || longCvs.exact(key))) {
                int bLocal = ref();
                expr(base); c.astore(bLocal);
                if (longCvs.exact(key)) {
                    c.aload(0).aload(bLocal); emitExactLong(key);
                    c.invokevirtual(CTX, "issetDimLong", sig(CD_boolean, CD_Object, CD_long));
                } else {
                    Label slow = c.newLabel(), done = c.newLabel();
                    int kl = c.allocateLocal(TypeKind.LONG);
                    emitPureLong(key, slow); c.lstore(kl);
                    c.aload(0).aload(bLocal).lload(kl).invokevirtual(CTX, "issetDimLong", sig(CD_boolean, CD_Object, CD_long))
                            .goto_(done).labelBinding(slow);
                    c.aload(0).aload(bLocal); expr(key); c.invokevirtual(CTX, "issetDim", sig(CD_boolean, CD_Object, CD_Object))
                            .labelBinding(done);
                }
            } else if (key instanceof Literal(String s) && s.getBytes(StandardCharsets.UTF_8).length <= B1LiteralBlob.BYTE_THRESHOLD) {
                c.aload(0); expr(base); literal(s); c.invokevirtual(CTX, "issetDimBytes", sig(CD_boolean, CD_Object, BYTES));
            } else {
                c.aload(0); expr(base); expr(key); c.invokevirtual(CTX,"issetDim",sig(CD_boolean,CD_Object,CD_Object));
            }
        } else { expr(place); c.invokestatic(OBJECTS,"nonNull",sig(CD_boolean,CD_Object)); }
    }

    /** Pushes the PHP truth of e as a JVM boolean. Boolean-shaped expressions skip the Boolean box. */
    void truth(Expr e) {
        if (!fragment) {
            switch (e) {
                case Not(Expr inner) -> { truth(inner); c.iconst_1().ixor(); return; }
                case IsSet(Expr inner) -> { isset(inner); return; }
                case Binary b when b.op() == Operator.AND || b.op() == Operator.OR -> {
                    Label done = c.newLabel();
                    truth(b.left()); c.dup();
                    if (b.op() == Operator.AND) c.ifeq(done); else c.ifne(done);
                    c.pop(); truth(b.right()); c.labelBinding(done);
                    return;
                }
                case Binary b when doubleComparison(b) -> {
                    // NaN compares false (unequal): dcmpg for < and <=, dcmpl otherwise.
                    Label yes = c.newLabel(), done = c.newLabel();
                    doubleOperands(b);
                    boolean lower = b.op() == Operator.LT || b.op() == Operator.LE;
                    if (lower) c.dcmpg(); else c.dcmpl();
                    c.branch(switch (b.op()) {
                        case LT -> Opcode.IFLT;
                        case LE -> Opcode.IFLE;
                        case GT -> Opcode.IFGT;
                        case GE -> Opcode.IFGE;
                        case EQ, IDENTICAL -> Opcode.IFEQ;
                        case NE, NOT_IDENTICAL -> Opcode.IFNE;
                        case ADD, MOD, CONCAT, AND, OR, COALESCE, ELVIS, MUL, SUB, DIV, SL, SR, BW_AND, BW_OR, BW_XOR, SPACESHIP, POW ->
                                throw new IllegalStateException("not a comparison: " + b.op());
                    }, yes);
                    c.iconst_0().goto_(done).labelBinding(yes).iconst_1().labelBinding(done);
                    return;
                }
                case Binary b when comparison(b.op()) -> {
                    if (emitLongCompare(b)) return;
                    emitBoxedCompare(b);
                    return;
                }
                case StoreTemp(int id, Call call) when B1Analysis.intrinsicCall(call)
                        && lower(call.target().name()).equals("array_key_exists") -> {
                    emitArrayKeyExistsBool(call);
                    cleanup(call.cleanup(), false);
                    return;
                }
                case Call call when B1Analysis.intrinsicCall(call)
                        && lower(call.target().name()).equals("array_key_exists") -> {
                    emitArrayKeyExistsBool(call);
                    cleanup(call.cleanup(), false);
                    return;
                }
                case StoreTemp(int id, Call call) when B1Analysis.typeTest(call) != null -> {
                    line(call.at().line());
                    Expr arg = call.args().getFirst().value();
                    String kind = B1Analysis.typeTest(call);
                    if (kind.equals("is_int") && !fragment && arg instanceof Read(int cv) && longCvSlots.containsKey(cv)) {
                        if (isExactLong(cv)) c.iconst_1();
                        else c.aload(((JvmLocal) slots).cvs[cv]).invokestatic(OBJECTS, "isNull", sig(CD_boolean, CD_Object));
                        cleanup(call.cleanup(), false);
                        return;
                    }
                    expr(arg);
                    switch (kind) {
                        case "is_array" -> c.instanceOf(ARRAY);
                        case "is_int" -> c.instanceOf(CD_Long);
                        case "is_null" -> c.invokestatic(OBJECTS,"isNull",sig(CD_boolean,CD_Object));
                        case "is_string" -> c.invokestatic(BUILTINS,"isString",sig(CD_boolean,CD_Object));
                        default -> c.invokestatic(BUILTINS,"isObject",sig(CD_boolean,CD_Object));
                    }
                    // The call frees its sent operands before the condition goes on (new D() destructs here).
                    cleanup(call.cleanup(), false);
                    return;
                }
                case Nullsafe ns when ns.isset() -> {
                    expr(ns.object()); c.pop();
                    Label notNull = c.newLabel(), done = c.newLabel();
                    slots.loadTemp(ns.object().id()); c.ifnonnull(notNull);
                    c.iconst_0().goto_(done).labelBinding(notNull);
                    truth(ns.chain());
                    c.labelBinding(done);
                    cleanup(new ReleaseTemps(List.of(new ReleaseTemp(ns.object().id()))), false);
                    return;
                }
                // Every other value is tested through the runtime's truth.
                case Binary _, StoreTemp _, Yield _, Literal _, Read _, This _, Property _, ArrayValue _, Prepared _,
                     LoadTemp _, Dim _, QuietRead _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _,
                     IncrementPlace _, Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Allocate _, Call _,
                     Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _,
                     Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _,
                     StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> {}
            }
        }
        expr(e); c.invokestatic(CTX,"truth",sig(CD_boolean,CD_Object));
    }

    private void emitArrayKeyExistsBool(Call call) {
        line(call.at().line());
        Expr key = call.args().get(0).value();
        Expr arr = call.args().get(1).value();
        if (!fragment && longCvs.exact(key)) {
            c.aload(0);
            emitExactLong(key);
            expr(arr);
            c.invokestatic(BUILTINS, "arrayKeyExistsLong", sig(CD_boolean, CTX, CD_long, CD_Object));
        } else if (!fragment && longCvs.pure(key)) {
            Label slow = c.newLabel(), done = c.newLabel();
            int lk = c.allocateLocal(TypeKind.LONG);
            emitPureLong(key, slow);
            c.lstore(lk);
            c.aload(0).lload(lk);
            expr(arr);
            c.invokestatic(BUILTINS, "arrayKeyExistsLong", sig(CD_boolean, CTX, CD_long, CD_Object))
                    .goto_(done).labelBinding(slow);
            c.aload(0);
            expr(key);
            expr(arr);
            c.invokestatic(BUILTINS, "arrayKeyExistsBool", sig(CD_boolean, CTX, CD_Object, CD_Object))
                    .labelBinding(done);
        } else {
            c.aload(0);
            expr(key);
            expr(arr);
            c.invokestatic(BUILTINS, "arrayKeyExistsBool", sig(CD_boolean, CTX, CD_Object, CD_Object));
        }
    }

    /** The operators B1RequestContext.test and identicalTest compare with. */
    static boolean comparison(Operator op) {
        return switch (op) {
            case IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE -> true;
            case ADD, MOD, CONCAT, AND, OR, COALESCE, ELVIS, MUL, SUB, DIV, SL, SR, BW_AND, BW_OR, BW_XOR, SPACESHIP, POW -> false;
        };
    }

    private static Opcode cmpOpcode(Operator op) {
        return switch (op) {
            case LT -> Opcode.IFLT;
            case LE -> Opcode.IFLE;
            case GT -> Opcode.IFGT;
            case GE -> Opcode.IFGE;
            case EQ, IDENTICAL -> Opcode.IFEQ;
            case NE, NOT_IDENTICAL -> Opcode.IFNE;
            default -> throw new IllegalStateException("not a comparison: " + op);
        };
    }

    private static boolean singletonLiteral(Expr e) {
        return e instanceof Literal(Object v) && (v == null || v instanceof Boolean);
    }
    private void emitSingletonCompare(Expr other, Object singleton, boolean notIdentical, ReleaseTemps consumed) {
        expr(other);
        Label yes = c.newLabel(), done = c.newLabel();
        if (singleton == null) {
            if (notIdentical) c.ifnonnull(yes); else c.ifnull(yes);
        } else {
            c.getstatic(CD_Boolean, Boolean.TRUE.equals(singleton) ? "TRUE" : "FALSE", CD_Boolean);
            if (notIdentical) c.if_acmpne(yes); else c.if_acmpeq(yes);
        }
        c.iconst_0().goto_(done).labelBinding(yes).iconst_1().labelBinding(done);
        cleanup(consumed, false);
    }
    private void emitBoxedCompare(Binary b) {
        boolean identity = b.op() == Operator.IDENTICAL || b.op() == Operator.NOT_IDENTICAL;
        if (identity && !b.deferredLeft()) {
            boolean neg = b.op() == Operator.NOT_IDENTICAL;
            if (singletonLiteral(b.left())) { emitSingletonCompare(b.right(), ((Literal) b.left()).value(), neg, b.consumed()); return; }
            if (singletonLiteral(b.right())) { emitSingletonCompare(b.left(), ((Literal) b.right()).value(), neg, b.consumed()); return; }
        }
        if (!identity) c.aload(0);
        if (b.deferredLeft()) { expr(b.right()); expr(b.left()); c.swap(); }
        else { expr(b.left()); expr(b.right()); }
        if (identity) {
            c.invokestatic(CTX, "identicalTest", sig(CD_boolean, CD_Object, CD_Object));
            if (b.op() == Operator.NOT_IDENTICAL) c.iconst_1().ixor();
        } else c.loadConstant(b.op().ordinal()).invokevirtual(CTX, "test", sig(CD_boolean, CD_Object, CD_Object, CD_int));
        cleanup(b.consumed(), false);
    }

    private boolean emitLongCompare(Binary b) {
        if (fragment) return false;
        Expr left = b.left(), right = b.right();
        boolean lp = longCvs.pure(left), rp = longCvs.pure(right);
        boolean le = longCvs.exact(left), re = longCvs.exact(right);
        if (!((lp || le) && (rp || re))) {
            boolean identity = b.op() == Operator.IDENTICAL || b.op() == Operator.NOT_IDENTICAL;
            if (!b.deferredLeft() && re && !lp && !le) {
                if (identity) {
                    expr(left); emitExactLong(right);
                    c.invokestatic(CTX, "identicalObjLong", sig(CD_boolean, CD_Object, CD_long));
                    if (b.op() == Operator.NOT_IDENTICAL) c.iconst_1().ixor();
                } else {
                    c.aload(0); expr(left); emitExactLong(right);
                    c.loadConstant(b.op().ordinal()).invokevirtual(CTX, "testObjLong", sig(CD_boolean, CD_Object, CD_long, CD_int));
                }
                cleanup(b.consumed(), false);
                return true;
            }
            if (!b.deferredLeft() && le && !rp && !re && identity && B1Analysis.pure(left)) {
                expr(right); emitExactLong(left);
                c.invokestatic(CTX, "identicalObjLong", sig(CD_boolean, CD_Object, CD_long));
                if (b.op() == Operator.NOT_IDENTICAL) c.iconst_1().ixor();
                cleanup(b.consumed(), false);
                return true;
            }
            return false;
        }
        if (le && re) {
            int la = c.allocateLocal(TypeKind.LONG), lb = c.allocateLocal(TypeKind.LONG);
            Label yes = c.newLabel(), done = c.newLabel();
            if (b.deferredLeft()) { emitExactLong(right); c.lstore(lb); emitExactLong(left); c.lstore(la); }
            else { emitExactLong(left); c.lstore(la); emitExactLong(right); c.lstore(lb); }
            c.lload(la).lload(lb).lcmp().branch(cmpOpcode(b.op()), yes);
            c.iconst_0().goto_(done).labelBinding(yes).iconst_1().labelBinding(done);
            cleanup(b.consumed(), false);
            return true;
        }
        if (lp && rp) {
            int la = c.allocateLocal(TypeKind.LONG), lb = c.allocateLocal(TypeKind.LONG);
            Label slow = c.newLabel(), yes = c.newLabel(), done = c.newLabel();
            emitPureLong(left, slow); c.lstore(la);
            emitPureLong(right, slow); c.lstore(lb);
            c.lload(la).lload(lb).lcmp().branch(cmpOpcode(b.op()), yes);
            c.iconst_0().goto_(done).labelBinding(yes).iconst_1().goto_(done);
            c.labelBinding(slow);
            emitBoxedCompare(b);
            c.labelBinding(done);
            return true;
        }
        if (lp && re && !b.deferredLeft()) {
            int la = c.allocateLocal(TypeKind.LONG), lb = c.allocateLocal(TypeKind.LONG);
            Label slow = c.newLabel(), yes = c.newLabel(), done = c.newLabel();
            emitPureLong(left, slow); c.lstore(la);
            emitExactLong(right); c.lstore(lb);
            c.lload(la).lload(lb).lcmp().branch(cmpOpcode(b.op()), yes);
            c.iconst_0().goto_(done).labelBinding(yes).iconst_1().goto_(done);
            c.labelBinding(slow);
            emitBoxedCompare(b);
            c.labelBinding(done);
            return true;
        }
        if (le && rp && !b.deferredLeft()) {
            int la = c.allocateLocal(TypeKind.LONG), lb = c.allocateLocal(TypeKind.LONG);
            Label slow = c.newLabel(), yes = c.newLabel(), done = c.newLabel();
            emitExactLong(left); c.lstore(la);
            emitPureLong(right, slow); c.lstore(lb);
            c.lload(la).lload(lb).lcmp().branch(cmpOpcode(b.op()), yes);
            c.iconst_0().goto_(done).labelBinding(yes).iconst_1().goto_(done);
            c.labelBinding(slow);
            boolean identity = b.op() == Operator.IDENTICAL || b.op() == Operator.NOT_IDENTICAL;
            if (!identity) c.aload(0);
            c.lload(la); boxLong(); expr(right);
            if (identity) {
                c.invokestatic(CTX, "identicalTest", sig(CD_boolean, CD_Object, CD_Object));
                if (b.op() == Operator.NOT_IDENTICAL) c.iconst_1().ixor();
            } else c.loadConstant(b.op().ordinal()).invokevirtual(CTX, "test", sig(CD_boolean, CD_Object, CD_Object, CD_int));
            cleanup(b.consumed(), false);
            c.labelBinding(done);
            return true;
        }
        return false;
    }

    boolean isExactParam(int id) { return id < f.params().size() && longCvSlots.containsKey(id); }
    boolean isExactLong(int id) { return longCvs.exactCvs().contains(id); }

    void writeLongCv(int id, Expr value) {
        int slot = longCvSlots.get(id), cvObj = ((JvmLocal) slots).cvs[id];
        if (!fragment && longCvs.exact(value)) {
            emitExactLong(value);
            c.lstore(slot);
            if (!isExactLong(id)) c.aconst_null().astore(cvObj);
            return;
        }
        if (!fragment && longCvs.pure(value)) {
            Label slow = c.newLabel(), done = c.newLabel();
            emitPureLong(value, slow);
            c.lstore(slot).aconst_null().astore(cvObj).goto_(done);
            c.labelBinding(slow);
            expr(value);
            Label notLong = c.newLabel();
            c.dup().instanceOf(CD_Long).ifeq(notLong);
            c.checkcast(CD_Long).invokevirtual(CD_Long, "longValue", sig(CD_long)).lstore(slot)
                    .aconst_null().astore(cvObj).goto_(done);
            c.labelBinding(notLong).astore(cvObj).labelBinding(done);
            return;
        }
        Label notLong = c.newLabel(), done = c.newLabel();
        expr(value);
        c.dup().instanceOf(CD_Long).ifeq(notLong);
        c.checkcast(CD_Long).invokevirtual(CD_Long, "longValue", sig(CD_long)).lstore(slot).aconst_null().astore(cvObj).goto_(done);
        c.labelBinding(notLong).astore(cvObj).labelBinding(done);
    }

    void emitExactLong(Expr e) {
        switch (e) {
            case Literal(Long n) -> c.loadConstant(n.longValue());
            case Read(int id) -> c.lload(longCvSlots.get(id));
            case QuietRead(int id) -> c.lload(longCvSlots.get(id));
            case StoreTemp(_, Expr value) -> emitExactLong(value);
            case Cast(Expr value, boolean string) when !string -> {
                c.aload(0); expr(value);
                c.invokevirtual(CTX, "castLongPrimitive", sig(CD_long, CD_Object));
            }
            case Call call -> {
                line(call.at().line());
                c.aload(0); expr(call.args().getFirst().value());
                c.invokestatic(BUILTINS, lower(call.target().name()) + "Long", sig(CD_long, CTX, CD_Object));
                cleanup(call.cleanup(), false);
            }
            case BitNot(Expr v) -> {
                emitExactLong(v);
                c.loadConstant(-1L).lxor();
            }
            case Binary b -> {
                switch (b.op()) {
                    case BW_AND -> {
                        if (b.deferredLeft()) { emitExactLong(b.right()); emitExactLong(b.left()); }
                        else { emitExactLong(b.left()); emitExactLong(b.right()); }
                        c.land();
                    }
                    case BW_OR -> {
                        if (b.deferredLeft()) { emitExactLong(b.right()); emitExactLong(b.left()); }
                        else { emitExactLong(b.left()); emitExactLong(b.right()); }
                        c.lor();
                    }
                    case BW_XOR -> {
                        if (b.deferredLeft()) { emitExactLong(b.right()); emitExactLong(b.left()); }
                        else { emitExactLong(b.left()); emitExactLong(b.right()); }
                        c.lxor();
                    }
                    case SL -> { emitExactLong(b.left()); c.loadConstant((int) ((Long) ((Literal) b.right()).value()).longValue()).lshl(); }
                    case SR -> { emitExactLong(b.left()); c.loadConstant((int) ((Long) ((Literal) b.right()).value()).longValue()).lshr(); }
                    case MOD -> { emitExactLong(b.left()); c.loadConstant(((Long) ((Literal) b.right()).value()).longValue()).lrem(); }
                    default -> throw new IllegalStateException("not an exact long binary op: " + b.op());
                }
            }
            default -> throw new IllegalStateException("not an exact long expression: " + e);
        }
    }

    /** Emits a side-effect-free long expression onto the JVM stack, or jumps to {@code slow} at entry stack depth. */
    void emitPureLong(Expr e, Label slow) {
        switch (e) {
            case Literal(Long n) -> c.loadConstant(n.longValue());
            case StoreTemp(_, Expr value) -> emitPureLong(value, slow);
            case Read(int id) -> emitReadLongCv(id, slow);
            case QuietRead(int id) -> emitReadLongCv(id, slow);
            case BitNot(Expr v) -> { emitPureLong(v, slow); c.loadConstant(-1L).lxor(); }
            case Binary b -> {
                int la = c.allocateLocal(TypeKind.LONG), lb = c.allocateLocal(TypeKind.LONG);
                emitPureLong(b.left(), slow); c.lstore(la);
                emitPureLong(b.right(), slow); c.lstore(lb);
                switch (b.op()) {
                    case ADD -> {
                        int lr = c.allocateLocal(TypeKind.LONG);
                        c.lload(la).lload(lb).ladd().lstore(lr);
                        c.lload(la).lload(lr).lxor().lload(lb).lload(lr).lxor().land().lconst_0().lcmp().iflt(slow);
                        c.lload(lr);
                    }
                    case SUB -> {
                        int lr = c.allocateLocal(TypeKind.LONG);
                        c.lload(la).lload(lb).lsub().lstore(lr);
                        c.lload(la).lload(lb).lxor().lload(la).lload(lr).lxor().land().lconst_0().lcmp().iflt(slow);
                        c.lload(lr);
                    }
                    case MUL -> {
                        int lr = c.allocateLocal(TypeKind.LONG);
                        c.lload(la).lload(lb).lmul().lstore(lr);
                        c.lload(la).lload(lb).invokestatic(MATH, "multiplyHigh", sig(CD_long, CD_long, CD_long));
                        c.lload(lr).bipush(63).lshr().lcmp().ifne(slow);
                        c.lload(lr);
                    }
                    case MOD -> {
                        if (b.right() instanceof Literal(Long d) && d != 0L && d != -1L) {
                            c.lload(la).loadConstant(d.longValue()).lrem();
                        } else {
                            c.lload(lb).lconst_0().lcmp().ifeq(slow);
                            c.lload(lb).loadConstant(-1L).lcmp().ifeq(slow);
                            c.lload(la).lload(lb).lrem();
                        }
                    }
                    case SL -> {
                        if (b.right() instanceof Literal(Long sh) && sh >= 0L && sh < 64L) {
                            c.lload(la).loadConstant((int) sh.longValue()).lshl();
                        } else {
                            c.lload(lb).loadConstant(~63L).land().lconst_0().lcmp().ifne(slow);
                            c.lload(la).lload(lb).l2i().lshl();
                        }
                    }
                    case SR -> {
                        if (b.right() instanceof Literal(Long sh) && sh >= 0L && sh < 64L) {
                            c.lload(la).loadConstant((int) sh.longValue()).lshr();
                        } else {
                            c.lload(lb).loadConstant(~63L).land().lconst_0().lcmp().ifne(slow);
                            c.lload(la).lload(lb).l2i().lshr();
                        }
                    }
                    case BW_AND -> c.lload(la).lload(lb).land();
                    case BW_OR -> c.lload(la).lload(lb).lor();
                    case BW_XOR -> c.lload(la).lload(lb).lxor();
                    default -> throw new IllegalStateException("not a long op: " + b.op());
                }
            }
            default -> throw new IllegalStateException("not a pure long expression: " + e);
        }
    }

    private void emitReadLongCv(int id, Label slow) {
        if (!isExactLong(id)) c.aload(((JvmLocal) slots).cvs[id]).ifnonnull(slow);
        c.lload(longCvSlots.get(id));
    }

    boolean doubleOperand(Expr e) {
        return doubles.operand(e) || (!fragment && longCvs.pure(e));
    }
    boolean doublesDirect(Binary b) {
        return Doubles.arithmetic(b.op()) && doubleOperand(b.left()) && doubleOperand(b.right())
                && (doubles.of(b.left()) || doubles.of(b.right()));
    }

    /** A comparison of float operands (=== needs both to be floats; the others compare an int as a float). */
    boolean doubleComparison(Binary b) {
        if (doubleSlots.isEmpty() || !doubleOperand(b.left()) || !doubleOperand(b.right())) return false;
        return switch (b.op()) {
            case LT, LE, GT, GE, EQ, NE -> doubles.of(b.left()) || doubles.of(b.right());
            case IDENTICAL, NOT_IDENTICAL -> doubles.of(b.left()) && doubles.of(b.right());
            case ADD, MOD, CONCAT, AND, OR, COALESCE, ELVIS, MUL, SUB, DIV, SL, SR, BW_AND, BW_OR, BW_XOR, SPACESHIP, POW -> false;
        };
    }

    /** A float CV, an assignment to one (these have no object form) or pure float arithmetic. */
    boolean floatNode(Expr e) {
        return switch (e) {
            case Read(int id) -> doubleSlots.containsKey(id);
            case Assign(int id, Expr value) -> doubleSlots.containsKey(id);
            case Update(int id, Binary value) -> doubleSlots.containsKey(id);
            case Binary b -> doublesDirect(b);
            case Call call -> B1Analysis.intrinsicCall(call) && lower(call.target().name()).equals("sqrt")
                    && doubleOperand(call.args().getFirst().value());
            case Yield _, Literal _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _,
                 Not _, Choose _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _,
                 Forward _, Eval _, DynamicAllocate _, StoreTemp _, Allocate _, InstanceOf _, UpdatePlace _,
                 ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _, BitNot _, ConstNew _ -> false;
        };
    }

    /** Pushes a float-typed expression (or an int literal / pure long expression) as a JVM double. */
    void emitDouble(Expr e) {
        switch (e) {
            case Literal(Long n) -> c.loadConstant((double) n);
            case Literal(Double d) -> c.loadConstant(d);
            case Read(int id) -> {
                if (doubleSlots.containsKey(id)) c.dload(doubleSlots.get(id));
                else if (isExactLong(id)) c.lload(longCvSlots.get(id)).l2d();
                else {
                    Label boxed = c.newLabel(), done = c.newLabel();
                    int cvObj = ((JvmLocal) slots).cvs[id];
                    c.aload(cvObj).ifnonnull(boxed);
                    c.lload(longCvSlots.get(id)).l2d().goto_(done);
                    c.labelBinding(boxed).aload(cvObj).checkcast(CD_Double)
                            .invokevirtual(CD_Double, "doubleValue", sig(CD_double)).labelBinding(done);
                }
            }
            case QuietRead(int id) -> emitDouble(new Read(id));
            case StoreTemp(int id, Expr value) -> emitDouble(value);
            case Assign(int id, Expr value) -> { emitDouble(value); c.dup2().dstore(doubleSlots.get(id)); }
            case Update(int id, Binary value) -> { emitDouble(value); c.dup2().dstore(doubleSlots.get(id)); }
            case Choose(Expr test, Expr yes, Expr no) -> {
                Label otherwise = c.newLabel(), done = c.newLabel();
                truth(test); c.ifeq(otherwise); emitDouble(yes); c.goto_(done).labelBinding(otherwise); emitDouble(no); c.labelBinding(done);
            }
            case Call call when B1Analysis.intrinsicCall(call) && lower(call.target().name()).equals("sqrt") -> {
                Expr arg = call.args().getFirst().value();
                if (doubleOperand(arg)) { emitDouble(arg); c.invokestatic(MATH, "sqrt", sig(CD_double, CD_double)); }
                else { call(call); c.checkcast(CD_Double).invokevirtual(CD_Double, "doubleValue", sig(CD_double)); }
            }
            case Binary b when doublesDirect(b) -> {
                doubleOperands(b);
                switch (b.op()) {
                    case null -> throw new IllegalStateException("Binary without an operator"); // javac then checks every operator
                    case ADD -> c.dadd();
                    case SUB -> c.dsub();
                    case MUL -> c.dmul();
                    case DIV -> {
                        // Division by (signed) zero raises DivisionByZeroError: the runtime helper reports it.
                        int divisor = c.allocateLocal(TypeKind.DOUBLE), dividend = c.allocateLocal(TypeKind.DOUBLE);
                        Label nonzero = c.newLabel(), done = c.newLabel();
                        c.dstore(divisor).dstore(dividend);
                        c.dload(divisor).dconst_0().dcmpl().ifne(nonzero);
                        c.aload(0).dload(dividend); boxDouble(); c.dload(divisor); boxDouble();
                        c.invokevirtual(CTX,"divide",sig(CD_Object,CD_Object,CD_Object)).checkcast(CD_Double)
                                .invokevirtual(CD_Double,"doubleValue",sig(CD_double)).goto_(done);
                        c.labelBinding(nonzero).dload(dividend).dload(divisor).ddiv().labelBinding(done);
                    }
                    case MOD, CONCAT, IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE, AND, OR, COALESCE, ELVIS, SL, SR,
                         BW_AND, BW_OR, BW_XOR, SPACESHIP, POW -> throw new IllegalStateException("not float arithmetic: " + b.op());
                }
            }
            case Binary b when !fragment && longCvs.pure(b) -> {
                Label slow = c.newLabel(), done = c.newLabel();
                emitPureLong(b, slow); c.l2d().goto_(done);
                c.labelBinding(slow);
                binary(b);
                c.checkcast(ClassDesc.of("java.lang.Number")).invokevirtual(ClassDesc.of("java.lang.Number"), "doubleValue", sig(CD_double));
                c.labelBinding(done);
            }
            case Binary b -> { binary(b); c.checkcast(CD_Double).invokevirtual(CD_Double,"doubleValue",sig(CD_double)); }
            case Literal _, Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, IsSet _,
                 Not _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _, Forward _,
                 Eval _, DynamicAllocate _, Allocate _, Call _, InstanceOf _, UpdatePlace _, ByReference _, Convert _,
                 Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ ->
                    throw new IllegalStateException("not a float expression: " + e);
        }
    }

    /** Pushes both operands as JVM doubles. A deferred left CV is read after the right operand (which may
     * assign it), as PHP does; a double cannot be swapped on the stack, so the right one waits in a local. */
    void doubleOperands(Binary b) {
        if (!b.deferredLeft()) { emitDouble(b.left()); emitDouble(b.right()); return; }
        int right = c.allocateLocal(TypeKind.DOUBLE);
        emitDouble(b.right()); c.dstore(right);
        emitDouble(b.left()); c.dload(right);
    }

    // ================================================================ expressions

    void array(ArrayValue a, int slot) {
        if (B1LiteralBlob.useBlob(a)) {
            if (!B1LiteralBlob.validAppendKeys(a)) c.aload(0).invokevirtual(CTX,"occupiedAppend",sig(ARRAY));
            else blob(a,ARRAY);
            return;
        }
        c.new_(ARRAY).dup().loadConstant(a.items().size()).invokespecial(ARRAY,"<init>",sig(CD_void,CD_int));
        if (slot >= 0) slots.holdArray(slot);
        if (fragment && a.items().size() > 4 && !light(a)) {
            int array = ref(); c.astore(array);
            range(ARRAY,array,0,a.items().size(),Math.max(2, fragments.grain),(body,i,carrier) -> {
                body.c.aload(carrier);
                body.item(a.items().get(i));
                body.c.pop();
            });
            c.aload(array);
        } else for (Item item : a.items()) item(item);
    }

    void item(Item item) {
        if (item.unpack()) {
            c.aload(0);
            expr(item.value());
            c.invokevirtual(ARRAY, "unpack", sig(ARRAY, CTX, CD_Object));
            if (item.value() instanceof StoreTemp temp) cleanup(new ReleaseTemps(List.of(new ReleaseTemp(temp.id()))), false);
            return;
        }
        c.aload(0);
        if (item.key() != null) expr(item.key());
        int ownedVal = -1;
        if (item.value() instanceof ByReference(Expr source)) {
            if (isPlaceAddressable(source)) {
                refPlace(source, false); c.aload(0).invokevirtual(REF, "asReference", sig(REF, CTX));
            } else {
                expr(source);
            }
        } else {
            expr(item.value());
            if (!(item.value() instanceof StoreTemp) && B1Analysis.owned(item.value())) {
                ownedVal = ref();
                c.dup().astore(ownedVal);
            }
        }
        if (item.key() == null) c.invokevirtual(ARRAY,"append",sig(ARRAY,CTX,CD_Object));
        else c.invokevirtual(ARRAY,"putInit",sig(ARRAY,CTX,CD_Object,CD_Object));
        if (ownedVal >= 0) c.aload(0).aload(ownedVal).invokestatic(OBJ, "release", sig(CD_void, CTX, CD_Object));
        if (item.value() instanceof StoreTemp temp) cleanup(new ReleaseTemps(List.of(new ReleaseTemp(temp.id()))),false);
    }

    private void emitConstExpr(Expr value) {
        boolean prev = inConstExpr;
        inConstExpr = true;
        try { expr(value); } finally { inConstExpr = prev; }
    }

    void expr(Expr value) {
        boolean assigned = assignedOperand != null && !B1Analysis.walk(value, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) { return e != assignedOperand; }
        });
        if (fragment && !assigned && !(value instanceof Read || value instanceof Literal || value instanceof This || value instanceof LoadTemp)
                && delegated(value)) {
            int runParams = fragments.runParams();
            for (int i = 0; i < runParams; i++) c.aload(i);
            c.aload(frame).invokestatic(fragments.cls,fragments.value(value, inConstExpr),fragments.valueSig());
        } else inline(value);
    }

    /** Whether a fragmented block (or a helper) emits the value as a helper of its own. A value met first, a block's
     * own, is one unless it is light. Its operands are measured then, and the heavy ones are cut from the tree
     * bottom-up (Fragments#measure): a fluent chain of a thousand calls packs into helpers of about
     * Fragments.grain nodes, where a helper for every level would cost the class a MethodRef each (B1-09). */
    boolean delegated(Expr value) {
        if (fragments.grain <= 0 || fragments.measured.contains(value)) {
            return fragments.grain <= 0 ? !light(value) : fragments.cuts.contains(value);
        }
        if (light(value)) return false;
        fragments.measure(value);
        return true;
    }

    /** Whether a value, as this helper emits it (its cut operands are calls), is over the grain: a measured value's
     * remaining cost, else its node count. */
    boolean heavy(Expr value) {
        Integer cost = fragments.costs.get(value);
        return cost != null && fragments.grain > 0 ? cost > fragments.grain : !light(value);
    }

    /** A value small enough (at most Fragments.grain IR nodes; an all-literal array is one) for a fragmented block
     * to emit inline rather than as helpers. */
    boolean light(Expr value) {
        if (value instanceof ArrayValue a && B1LiteralBlob.useBlob(a)) return true;
        int[] nodes = {0};
        B1Analysis.walk(value, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) { return ++nodes[0] <= fragments.grain; }
            @Override public boolean argument(Argument a) { return ++nodes[0] <= fragments.grain; }
        });
        return nodes[0] <= fragments.grain;
    }

    void inline(Expr expr) {
        if (!doubleSlots.isEmpty() && floatNode(expr)) {
            emitDouble(expr); boxDouble();
            return;
        }
        switch (expr) {
            case Yield _ -> throw new IllegalStateException("yield outside resume block");
            case Literal(Object value) -> literal(value);
            case Read(int id) -> {
                if (longs.containsKey(id)) { c.lload(longs.get(id)); boxLong(); }
                else {
                    deferredCv = expr == assignedOperand;
                    slots.readCv(id);
                    deferredCv = false;
                }
            }
            case Prepared(List<StoreTemp> operands, Expr result) -> { for (StoreTemp temp : operands) { expr(temp); c.pop(); } expr(result); }
            case LoadTemp(int id) -> slots.loadTemp(id);
            case ArrayValue a -> array(a,-1);
            case QuietRead(int id) -> slots.quietCv(id);
            case Dim(Expr base, Expr key, boolean quiet) -> {
                // $a[] read: only a by-value argument sends one (FETCH_DIM_FUNC_ARG's "Cannot use [] for reading")
                if (key == null) c.aload(0).invokevirtual(CTX, "appendRead", sig(CD_Object));
                else if (!fragment && (longCvs.pure(key) || longCvs.exact(key))) {
                    int bLocal = ref();
                    expr(base); c.astore(bLocal);
                    if (longCvs.exact(key)) {
                        c.aload(0).aload(bLocal); emitExactLong(key);
                        c.loadConstant(quiet ? 1 : 0).invokevirtual(CTX, "dimLong", sig(CD_Object, CD_Object, CD_long, CD_boolean));
                    } else {
                        Label slow = c.newLabel(), done = c.newLabel();
                        int kl = c.allocateLocal(TypeKind.LONG);
                        emitPureLong(key, slow); c.lstore(kl);
                        c.aload(0).aload(bLocal).lload(kl).loadConstant(quiet ? 1 : 0)
                                .invokevirtual(CTX, "dimLong", sig(CD_Object, CD_Object, CD_long, CD_boolean))
                                .goto_(done).labelBinding(slow);
                        c.aload(0).aload(bLocal); expr(key);
                        c.loadConstant(quiet ? 1 : 0).invokevirtual(CTX, "dim", sig(CD_Object, CD_Object, CD_Object, CD_boolean))
                                .labelBinding(done);
                    }
                } else if (key instanceof Literal(String s) && s.getBytes(StandardCharsets.UTF_8).length <= B1LiteralBlob.BYTE_THRESHOLD) {
                    c.aload(0); expr(base); literal(s);
                    c.loadConstant(quiet ? 1 : 0).invokevirtual(CTX, "dimBytes", sig(CD_Object, CD_Object, BYTES, CD_boolean));
                } else {
                    c.aload(0); expr(base); expr(key);
                    c.loadConstant(quiet ? 1 : 0).invokevirtual(CTX,"dim",sig(CD_Object,CD_Object,CD_Object,CD_boolean));
                }
            }
            case Update(int id, Binary value) -> {
                if (longCvSlots.containsKey(id)) {
                    writeLongCv(id, value);
                    slots.readCv(id);
                } else {
                    Expr previous = assignedOperand;
                    assignedOperand = directOperand(value.left());
                    slots.updateCv(id, () -> expr(value));
                    assignedOperand = previous;
                    if (diagnosticBoundary) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
                }
            }
            case Increment(int id, boolean up, boolean prefix) -> slots.incrementCv(id, up, prefix);
            case Cast(Expr value, boolean string) -> {
                c.aload(0); expr(value);
                if (string) c.invokevirtual(CTX, "castString", sig(BYTES, CD_Object));
                else c.invokevirtual(CTX, "castLong", sig(CD_Object, CD_Object));
            }
            case IncrementPlace(Property(Expr recv, String name), boolean up, boolean prefix) -> {
                propSite(name); c.aload(0); expr(recv);
                c.loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                        .invokevirtual(PROP_SITE, "increment", sig(CD_Object, CTX, CD_Object, CD_boolean, CD_boolean));
            }
            case IncrementPlace(Dim(Expr base, Expr key, _), boolean up, boolean prefix) -> {
                place(base); c.aload(0); expr(key);
                c.loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                        .invokevirtual(REF,"incrementElement",sig(CD_Object,CTX,CD_Object,CD_boolean,CD_boolean));
            }
            case IncrementPlace(GlobalVar(Expr name, boolean quiet, boolean local), boolean up, boolean prefix) -> {
                c.aload(0); expr(name); c.invokevirtual(CTX,local ? "localPlaceRW" : "globalPlaceRW",sig(REF,CD_Object));
                c.aload(0).loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                        .invokevirtual(REF,"increment",sig(CD_Object,CTX,CD_boolean,CD_boolean));
            }
            case IncrementPlace(Expr p, boolean up, boolean prefix) -> {
                place(p); c.aload(0).loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                        .invokevirtual(REF,"increment",sig(CD_Object,CTX,CD_boolean,CD_boolean));
            }
            case CheckedReturn(Expr value, boolean missing) -> {
                String rt = f.returnType();
                if (!missing && !f.returnsByRef() && ("mixed".equals(rt) || B1Analysis.nullableSimpleType(rt))) {
                    // mixed takes any returned value; ?T a null or a T inline, anything else through checkReturn
                    expr(value);
                    if ("mixed".equals(rt)) break;
                    Label ok = c.newLabel();
                    c.dup().ifnull(ok);
                    c.dup().instanceOf(simpleTypeDesc(rt.substring(1))).ifne(ok);
                    int val = ref();
                    c.astore(val);
                    if (slots instanceof Leaf) c.aload(0).invokevirtual(CTX, "ensureFrame", sig(FRAME));
                    else c.aload(frame);
                    c.aload(0).ldc(rt).aload(val).iconst_0()
                            .invokevirtual(FRAME, "checkReturn", sig(CD_Object, CTX, CD_String, CD_Object, CD_boolean));
                    c.labelBinding(ok);
                    break;
                }
                if (!f.returnsByRef() && B1Analysis.simpleReturnType(rt)) {
                    if ("void".equals(rt) && missing) { c.aconst_null(); break; }
                    if (!missing && (B1Analysis.simpleType(rt) || "null".equals(rt))) {
                        expr(value);
                        Label ok = c.newLabel();
                        if ("null".equals(rt)) c.dup().ifnull(ok);
                        else c.dup().instanceOf(simpleTypeDesc(rt)).ifne(ok);
                        int val = ref();
                        c.astore(val);
                        if (slots instanceof Leaf) c.aload(0).invokevirtual(CTX, "ensureFrame", sig(FRAME));
                        else c.aload(frame);
                        c.aload(0).ldc(rt).aload(val).iconst_0()
                                .invokevirtual(FRAME, "checkReturn", sig(CD_Object, CTX, CD_String, CD_Object, CD_boolean));
                        c.labelBinding(ok);
                        break;
                    }
                    if (slots instanceof Leaf) {
                        c.aload(0).invokevirtual(CTX, "ensureFrame", sig(FRAME)).aload(0).ldc(rt);
                        if (missing) c.aconst_null(); else expr(value);
                        c.loadConstant(missing ? 1 : 0).invokevirtual(FRAME,"checkReturn",sig(CD_Object,CTX,CD_String,CD_Object,CD_boolean));
                        break;
                    }
                }
                frameCtx(); c.ldc(rt);
                if (missing) c.aconst_null(); else expr(value);
                c.loadConstant(missing ? 1 : 0).invokevirtual(FRAME,"checkReturn",sig(CD_Object,CTX,CD_String,CD_Object,CD_boolean));
            }
            case PassedArguments _ -> { frameCtx(); c.invokevirtual(FRAME,"traceArguments",sig(ARRAY,CTX)); }
            case IsSet(Expr e) -> { isset(e); bool(); }
            case Not(Expr e) -> { truth(e); c.iconst_1().ixor(); bool(); }
            case BitNot(Expr e) -> {
                if (!fragment && longCvs.exact(e)) {
                    emitExactLong(e); c.loadConstant(-1L).lxor(); boxLong();
                } else {
                    c.aload(0); expr(e); c.invokevirtual(CTX, "bitNot", sig(CD_Object, CD_Object));
                }
            }
            case ConstNew cn -> emitConstNew(cn);
            case Choose(Expr test, Expr yes, Expr no) -> {
                Label otherwise = c.newLabel(), done = c.newLabel();
                truth(test); c.ifeq(otherwise); expr(yes); c.goto_(done).labelBinding(otherwise); expr(no); c.labelBinding(done);
            }
            case Closure(int id, List<Capture> captures) -> {
                c.new_(CLOSURE).dup().aload(0).aload(2).getfield(CALLABLE,"siblings",CALLABLE.arrayType()).loadConstant(id).aaload()
                        .loadConstant(captures.size()).aload(1).invokespecial(CLOSURE,"<init>",sig(CD_void,CTX,CALLABLE,CD_int,OBJ));
                int closure = ref(); c.astore(closure);
                RangeItem capture = (body,i,carrier) -> {
                    Capture cap = captures.get(i);
                    body.c.aload(carrier).loadConstant(i);
                    if (cap.byRef()) body.slots.referenceCv(cap.outer());
                    else if (cap.implicit()) body.slots.implicitCv(cap.outer());
                    else body.slots.readCv(cap.outer());
                    body.c.invokevirtual(CLOSURE,"capture",sig(CLOSURE,CD_int,CD_Object)).pop();
                };
                if (fragment) range(CLOSURE,closure,0,captures.size(),4,capture);
                else for (int i = 0; i < captures.size(); i++) capture.emit(this,i,closure);
                c.aload(closure);
            }
            case Forward(Expr fn, Expr args, Expr offset, Expr length) -> {
                c.aload(0); expr(fn); expr(args);
                if (offset == null && args instanceof StoreTemp temp && B1Analysis.owned(temp.value())) {
                    // call_user_func_array over a temporary array: ZEND_SEND_ARRAY frees it once its elements are
                    // the call's arguments, so the forward takes the temporary over (B1RequestContext.forwardOwned)
                    slots.forgetTemp(temp.id());
                    c.invokevirtual(CTX,"forwardOwned",sig(CD_Object,CD_Object,CD_Object));
                } else {
                    if (offset == null) c.aconst_null(); else expr(offset);
                    if (length == null) c.aconst_null(); else expr(length);
                    c.loadConstant(offset == null ? 0 : 1).invokevirtual(CTX,"forward",sig(CD_Object,CD_Object,CD_Object,CD_Object,CD_Object,CD_boolean));
                }
            }
            case Eval(Expr code, IrSourceSpan at) -> {
                line(at.line()); c.aload(0); expr(code); c.aload(1).aload(2).getfield(CALLABLE,"methodBudget",CD_int)
                        .aload(2).getfield(CALLABLE,"extendedLanguage",CD_boolean)
                        .invokevirtual(CTX,"eval",sig(CD_Object,CD_Object,OBJ,CD_int,CD_boolean));
            }
            case GlobalVar(Expr name, boolean quiet, boolean local) -> {
                c.aload(0);
                if (name == null) c.invokevirtual(CTX,"globalsArray",sig(ARRAY));
                else { expr(name); c.invokevirtual(CTX,local ? (quiet ? "localQuiet" : "localRead") : (quiet ? "globalQuiet" : "globalRead"),sig(CD_Object,CD_Object)); }
            }
            case Silence(Expr value) -> silence(value, false);
            case ListDim(Expr base, Expr key) -> {
                c.aload(0); expr(base); expr(key); c.invokevirtual(CTX,"listDim",sig(CD_Object,CD_Object,CD_Object));
            }
            case AssignAction(Action write) -> emitAssignAction(write);
            case CoalesceAssign(List<StoreTemp> ops, Expr quietRead, Action write) -> {
                for (StoreTemp op : ops) { expr(op); c.pop(); }
                Label done = c.newLabel();
                expr(quietRead);
                c.dup().ifnonnull(done);
                c.pop();
                emitAssignAction(write);
                c.labelBinding(done);
            }
            case Match m -> emitMatch(m, -1);
            case MatchError(Expr subject, IrSourceSpan at) -> {
                line(at.line());
                c.aload(0); expr(subject);
                c.invokestatic(CTX, "unhandledMatch", sig(CD_Object, CTX, CD_Object));
            }
            case CallableConvert cc -> emitCallableConvert(cc);
            case Nullsafe ns -> emitNullsafe(ns, -1);
            case ThrowExpr(Expr value, IrSourceSpan at) -> {
                line(at.line());
                c.aload(0); expr(value);
                c.invokestatic(THROWN, "raise", sig(CD_Object, CTX, CD_Object));
            }
            case Include(Expr path, int kind, IrSourceSpan at) -> {
                line(at.line()); c.aload(0); expr(path);
                c.loadConstant(kind).aload(2).getfield(CALLABLE,"methodBudget",CD_int).aload(1)
                        .invokevirtual(CTX,"include",sig(CD_Object,CD_Object,CD_int,CD_int,OBJ));
            }
            case Assign(int id, Expr value) -> {
                if (longCvSlots.containsKey(id)) {
                    writeLongCv(id, value);
                    slots.readCv(id);
                } else {
                    Expr previous = assignedOperand;
                    assignedOperand = directOperand(value);
                    slots.assignCv(id, value, () -> expr(value));
                    assignedOperand = previous;
                    if (diagnosticBoundary) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
                }
            }
            case InstanceOf(Expr value, String type, Expr dynamicClass) -> {
                c.aload(0); expr(value);
                if (dynamicClass == null) c.ldc(lower(type)).invokevirtual(CTX,"instanceOf",sig(CD_boolean,CD_Object,CD_String));
                else { expr(dynamicClass); c.invokevirtual(CTX,"instanceOfDynamic",sig(CD_boolean,CD_Object,CD_Object)); }
                bool();
            }
            case ClassConstant(Expr cls, String name, Expr dynamicName) when dynamicName != null -> {
                // Class::{expr}: resolve/validate class first (PHP's ZEND_FETCH_CLASS order), then name
                int clsDef = ref();
                c.aload(0);
                if (cls instanceof Literal(String owner)) c.ldc(owner); else expr(cls);
                c.invokevirtual(CTX,"fetchDynamicClass",sig(CD_Object,CD_Object)).astore(clsDef);
                c.aload(0).aload(clsDef);
                expr(dynamicName);
                c.invokevirtual(CTX,"dynamicClassConstantResolved",sig(CD_Object,CD_Object,CD_Object));
            }
            case ClassConstant(Expr cls, String name, _) -> {
                if (cls instanceof Literal(String owner)) c.aload(0).ldc(owner).ldc(name).invokevirtual(CTX,"classConstant",sig(CD_Object,CD_String,CD_String));
                else { c.aload(0); expr(cls); c.ldc(name).invokevirtual(CTX,"objectClassConstant",sig(CD_Object,CD_Object,CD_String)); }
            }
            case Clone(Expr value) -> { c.aload(0); expr(value); c.invokevirtual(CTX,"cloneValue",sig(CD_Object,CD_Object)); }
            case NamedProperty(Expr recv, Expr name, boolean quiet) -> {
                c.aload(0); expr(recv); expr(name); c.loadConstant(quiet ? 1 : 0)
                        .invokevirtual(CTX,"readNamedProperty",sig(CD_Object,CD_Object,CD_Object,CD_boolean));
            }
            case UpdatePlace update -> updatePlace(update);
            case Constant(String name, String fallback) -> {
                if (fallback == null && name.indexOf('\\') < 0) c.aload(0).ldc(name).invokevirtual(CTX,"constant",sig(CD_Object,CD_String));
                else {
                    // a namespaced name, else (unqualified in a namespace) the global fallback
                    c.aload(0).ldc(name);
                    if (fallback == null) c.aconst_null(); else c.ldc(fallback);
                    c.invokevirtual(CTX,"constant",sig(CD_Object,CD_String,CD_String));
                }
            }
            case Convert(Expr value, String type) -> { c.aload(0); expr(value); c.ldc(type).invokevirtual(CTX,"convert",sig(CD_Object,CD_Object,CD_String)); }
            case ByReference _ -> throw new IllegalStateException("by-reference operand outside foreach or an array literal");
            case DynamicAllocate(Expr name, IrSourceSpan at) -> { line(at.line()); c.aload(0); expr(name); c.invokevirtual(CTX,"allocateDynamic",sig(OBJ,CD_Object)); }
            case This _ -> {
                if (f.owner() == null) c.aload(0).aload(1).invokevirtual(CTX,"thisObject",sig(OBJ,OBJ));
                else c.aload(1);
            }
            case StaticProperty p -> {
                if (p.quiet()) {
                    if (p.isDynamic()) {
                        c.aload(0);
                        if (p.owner() != null) c.ldc(p.owner()); else expr(p.dynamicOwner());
                        if (p.name() != null) c.ldc(p.name()); else expr(p.dynamicName());
                        c.invokevirtual(CTX, "quietStaticPropertyDyn", sig(CD_Object, CD_Object, CD_Object));
                    } else {
                        c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX,"quietStaticProperty",sig(CD_Object,CD_String,CD_String));
                    }
                } else {
                    // FETCH_STATIC_PROP_R: no set visibility check
                    c.aload(0);
                    if (p.isDynamic()) {
                        if (p.owner() != null) c.ldc(p.owner()); else expr(p.dynamicOwner());
                        if (p.name() != null) c.ldc(p.name()); else expr(p.dynamicName());
                        c.invokevirtual(CTX, "staticPropertyDyn", sig(REF, CD_Object, CD_Object));
                    } else {
                        c.ldc(p.owner()).ldc(p.name()).invokevirtual(CTX, "staticProperty", sig(REF, CD_String, CD_String));
                    }
                    c.aload(0).invokevirtual(REF,"readProperty",sig(CD_Object,CTX));
                }
            }
            case QuietProperty(Expr recv, String name) -> {
                if (inConstExpr) {
                    expr(recv);
                    c.aload(0).ldc(name).iconst_1().loadConstant(B1Analysis.owned(recv) ? 1 : 0)
                            .invokestatic(CTX, "readConstProperty", sig(CD_Object, CD_Object, CTX, CD_String, CD_boolean, CD_boolean));
                    break;
                }
                propSite(name); c.aload(0); expr(recv);
                c.invokevirtual(PROP_SITE, "quiet", sig(CD_Object, CTX, CD_Object));
            }
            case Property(Expr recv, String name) -> {
                if (inConstExpr) {
                    expr(recv);
                    c.aload(0).ldc(name).iconst_0().loadConstant(B1Analysis.owned(recv) ? 1 : 0)
                            .invokestatic(CTX, "readConstProperty", sig(CD_Object, CD_Object, CTX, CD_String, CD_boolean, CD_boolean));
                    break;
                }
                propSite(name); c.aload(0); expr(recv);
                c.invokevirtual(PROP_SITE, "read", sig(CD_Object, CTX, CD_Object));
            }
            case Binary binary -> binary(binary);
            case StoreTemp(int id, Expr value) -> {
                int mark = !(slots instanceof Leaf leaf && leaf.pure) && B1Analysis.mayKeep(value, fragments.plainThis, arrayCvs)
                        ? c.allocateLocal(TypeKind.INT) : -1;
                if (mark >= 0) c.aload(0).invokevirtual(CTX, "keptMark", sig(CD_int)).istore(mark);
                if (value instanceof ArrayValue array && !B1LiteralBlob.useBlob(array)) {
                    array(array,id);
                } else if (value instanceof Match m) {
                    emitMatch(m, id);
                } else if (value instanceof Nullsafe ns) {
                    emitNullsafe(ns, id);
                } else {
                    slots.storeTemp(id, B1Analysis.owned(value) || B1Analysis.uncounted(value, scalarCvs, scalarMethods), () -> expr(value));
                    if (value instanceof Call call) cleanup(call.cleanup(), false);
                    if (value instanceof Binary b && b.preservesValue()) cleanup(b.consumed(),false);
                }
                if (mark >= 0) c.aload(0).iload(mark).invokevirtual(CTX, "drainKept", sig(CD_void, CD_int));
            }
            case Allocate(String name, IrSourceSpan at) -> {
                line(at.line());
                String folded = lower(name);
                if (!folded.equals("self") && !folded.equals("parent") && !folded.equals("static") && !folded.contains("@anonymous")) {
                    c.aload(0).ldc(folded).ldc(name).loadConstant(sym(folded))
                            .invokevirtual(CTX,"allocateAt",sig(OBJ,CD_String,CD_String,CD_int));
                } else {
                    c.aload(0).ldc(folded).ldc(name).invokevirtual(CTX,"allocate",sig(OBJ,CD_String,CD_String));
                }
            }
            case Call call -> call(call);
        }
    }

    void binary(Binary binary) {
        Operator op = binary.op();
        if (op == Operator.AND || op == Operator.OR) {
            Label done = c.newLabel();
            truth(binary.left()); c.dup();
            if (op == Operator.AND) c.ifeq(done); else c.ifne(done);
            c.pop(); truth(binary.right()); c.labelBinding(done); bool();
            return;
        }
        if (binary.preservesValue()) {
            Label done = c.newLabel();
            expr(binary.left()); c.dup();
            if (op == Operator.COALESCE) c.ifnonnull(done);
            else c.invokestatic(CTX,"truth",sig(CD_boolean,CD_Object)).ifne(done);
            c.pop(); expr(binary.right()); c.labelBinding(done);
            return;
        }
        if (!fragment && op == Operator.CONCAT && !binary.deferredLeft()
                && (binary.right() instanceof Literal || binary.right() instanceof Read(int id)
                    && !facts.boxable().contains(id) && facts.defined() != null && currentBlock >= 0
                    && facts.defined()[currentBlock].get(id))) {
            Expr leftInner = binary.left();
            int skippedTemp = -1;
            if (leftInner instanceof StoreTemp t && !facts.loadedTemps().contains(t.id()) && !facts.counted().contains(t.id())) {
                skippedTemp = t.id();
                leftInner = t.value();
            }
            if (leftInner instanceof Binary inner && inner.op() == Operator.CONCAT
                    && !inner.deferredLeft() && inner.consumed().slots().isEmpty()
                    && (skippedTemp < 0 || !facts.counted().contains(skippedTemp))) {
                c.aload(0);
                expr(inner.left());
                expr(inner.right());
                expr(binary.right());
                c.invokevirtual(CTX, "concat3", sig(CD_Object, CD_Object, CD_Object, CD_Object));
                cleanup(binary.consumed(), false);
                return;
            }
        }
        if (!fragment && op == Operator.CONCAT && !binary.deferredLeft() && longCvs.pure(binary.right())) {
            int l = ref(), r = c.allocateLocal(TypeKind.LONG);
            Label slow = c.newLabel(), done = c.newLabel();
            expr(binary.left()); c.astore(l);
            emitPureLong(binary.right(), slow); c.lstore(r);
            c.aload(0).aload(l).lload(r).invokevirtual(CTX, "concatObjLong", sig(CD_Object, CD_Object, CD_long))
                    .goto_(done).labelBinding(slow);
            c.aload(0).aload(l); expr(binary.right()); runtimeOperator("concat");
            c.labelBinding(done);
            cleanup(binary.consumed(), false);
            return;
        }
        if (!fragment && longCvs.exact(binary)) {
            emitExactLong(binary); boxLong();
            cleanup(binary.consumed(), false);
            return;
        }
        if (!fragment && longCvs.pure(binary)) {
            Label slow = c.newLabel(), done = c.newLabel();
            emitPureLong(binary, slow); boxLong(); c.goto_(done);
            c.labelBinding(slow);
            c.aload(0);
            if (binary.deferredLeft()) { expr(binary.right()); expr(binary.left()); c.swap(); }
            else { expr(binary.left()); expr(binary.right()); }
            switch (op) {
                case ADD -> runtimeOperator("addBorrowed");
                case MOD -> runtimeOperator("mod");
                case MUL -> runtimeOperator("multiply");
                case SUB -> runtimeOperator("subtract");
                case SL -> runtimeOperator("shiftLeft");
                case SR -> runtimeOperator("shiftRight");
                case BW_AND -> runtimeOperator("bitAnd");
                case BW_OR -> runtimeOperator("bitOr");
                case BW_XOR -> runtimeOperator("bitXor");
            case POW -> runtimeOperator("pow");
                default -> throw new IllegalStateException("not a long op: " + op);
            }
            c.labelBinding(done);
            cleanup(binary.consumed(), false);
            return;
        }
        c.aload(0);
        if (binary.deferredLeft()) {
            expr(binary.right());
            expr(binary.left());
            c.swap();
        } else {
            expr(binary.left());
            expr(binary.right());
        }
        switch (op) {
            case null -> throw new IllegalStateException("Binary without an operator"); // javac then checks every operator
            case ADD -> runtimeOperator("addBorrowed");
            case CONCAT -> runtimeOperator("concat");
            case MOD -> runtimeOperator("mod");
            case MUL -> runtimeOperator("multiply");
            case SUB -> runtimeOperator("subtract");
            case DIV -> runtimeOperator("divide");
            case SL -> runtimeOperator("shiftLeft");
            case SR -> runtimeOperator("shiftRight");
            case BW_AND -> runtimeOperator("bitAnd");
            case BW_OR -> runtimeOperator("bitOr");
            case BW_XOR -> runtimeOperator("bitXor");
            case POW -> runtimeOperator("pow");
            case IDENTICAL, NOT_IDENTICAL -> {
                c.loadConstant(op == Operator.IDENTICAL ? 1 : 0).invokestatic(CTX,"identical",sig(CD_Object,CD_Object,CD_Object,CD_boolean));
                // the context loaded first is not needed by the static form
                c.swap().pop();
            }
            case LT, LE, GT, GE, EQ, NE -> c.loadConstant(op.ordinal()).invokevirtual(CTX,"compare",sig(CD_Object,CD_Object,CD_Object,CD_int));
            case SPACESHIP -> runtimeOperator("spaceship");
            case AND, OR, COALESCE, ELVIS -> throw new IllegalStateException("short-circuit operator " + op);
        }
        cleanup(binary.consumed(), false);
    }

    private void runtimeOperator(String name) { c.invokevirtual(CTX,name,sig(CD_Object,CD_Object,CD_Object)); }

    // ================================================================ places

    /** Pushes the binding (B1Ref) of a place: a CV, a dimension, a property or a static property. */
    void place(Expr root) {
        switch (root) {
            case Prepared p -> {
                prepare(p);
                place(p.result());
            }
            case LoadTemp t when heldPlaces.containsKey(t.id()) -> c.aload(heldPlaces.get(t.id()));
            case StoreTemp t -> place(t.value());
            case StaticProperty p -> {
                // a place is fetched for writing (FETCH_STATIC_PROP_W/RW/UNSET): its set visibility is checked
                if (p.isDynamic()) {
                    c.aload(0);
                    if (p.owner() != null) c.ldc(p.owner()); else expr(p.dynamicOwner());
                    if (p.name() != null) c.ldc(p.name()); else expr(p.dynamicName());
                    c.invokevirtual(CTX, "staticPropertyDynW", sig(REF, CD_Object, CD_Object));
                } else {
                    c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX,"staticPropertyW",sig(REF,CD_String,CD_String));
                }
            }
            case Read local -> slots.placeCv(local.local());
            case Dim dim -> {
                place(dim.base()); c.aload(0);
                if (dim.key() == null) c.aconst_null().iconst_1(); else { expr(dim.key()); c.iconst_0(); }
                c
                        .invokevirtual(REF,"child",sig(REF,CTX,CD_Object,CD_boolean));
            }
            case Property prop -> {
                propSite(prop.name()); c.aload(0); writeReceiver(prop.receiver());
                c.invokevirtual(PROP_SITE, "place", sig(REF, CTX, CD_Object));
            }
            case Yield _, Literal _, This _, ArrayValue _, LoadTemp _, QuietRead _, IsSet _, Not _, BitNot _, ConstNew _, Choose _, Update _,
                 Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _, Forward _, Eval _,
                 DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _,
                 Convert _, Constant _, Include _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, QuietProperty _, ClassConstant _, Clone _ -> throw new IllegalStateException("not a place: " + root);
            case GlobalVar(Expr name, boolean quiet, boolean local) -> {
                if (name == null) throw new IllegalStateException("$GLOBALS is no place");
                c.aload(0); expr(name); c.invokevirtual(CTX,local ? "localPlace" : "globalPlace",sig(REF,CD_Object));
            }
            case NamedProperty(Expr recv, Expr name, boolean quiet) -> {
                c.aload(0); writeReceiver(recv); expr(name); c.invokevirtual(CTX,"namedPropertyPlace",sig(REF,CD_Object,CD_Object));
            }
        }
    }

    /** Evaluates a Prepared place's operands. f()[0] = ..: the call's result, held in a temp, is the container the
     * dimensions write into; it is kept as a place for them. */
    private void prepare(Prepared p) {
        int held = heldRoot(p.result());
        for (StoreTemp t : p.operands()) {
            if (t.id() != held) { expr(t); c.pop(); continue; }
            int r = ref();
            temporaryPlace(t); c.astore(r);
            heldPlaces.put(held, r);
        }
    }

    /** The temp a dimension chain starts from (f()[0][1]), or -1. */
    private static int heldRoot(Expr e) {
        while (e instanceof Dim d) e = d.base();
        return e instanceof LoadTemp t ? t.id() : -1;
    }

    /** The temp's value as a place, the call's own reference if it returns by reference (FETCH_*_W on a VAR). */
    private void temporaryPlace(Expr t) {
        Call innerCall = unwrapDirectCall(t);
        if (innerCall != null) {
            Call prevCall = refWantCall;
            int prevCallee = refWantCallee;
            int prevIdx = refWantArgIndex;
            refWantCall = innerCall;
            refWantCallee = -1;
            refWantArgIndex = -1;
            c.aload(0); expr(t);
            refWantCall = prevCall;
            refWantCallee = prevCallee;
            refWantArgIndex = prevIdx;
        } else {
            c.aload(0); expr(t);
        }
        c.invokevirtual(CTX, "temporaryPlace", sig(REF, CD_Object));
    }

    /** Evaluates the receiver of a nested property/dimension write so SimpleXML can auto-create missing intermediates. */
    private void writeReceiver(Expr recv) {
        switch (recv) {
            case Prepared p -> {
                for (StoreTemp t : p.operands()) { expr(t); c.pop(); }
                writeReceiver(p.result());
            }
            case Property(Expr base, String name) -> {
                propSite(name); c.aload(0); writeReceiver(base);
                c.invokevirtual(PROP_SITE, "readForWrite", sig(CD_Object, CTX, CD_Object));
            }
            case NamedProperty(Expr base, Expr name, boolean quiet) -> {
                c.aload(0);
                writeReceiver(base);
                expr(name);
                c.invokevirtual(CTX, "readNamedPropertyForWrite", sig(CD_Object, CD_Object, CD_Object));
            }
            case Dim(Expr base, Expr key, boolean quiet) -> {
                c.aload(0);
                if (base instanceof Property(Expr parent, String name)) {
                    propSite(name); c.aload(0); writeReceiver(parent);
                    c.invokevirtual(PROP_SITE, "read", sig(CD_Object, CTX, CD_Object));
                } else if (base instanceof NamedProperty(Expr parent, Expr name, boolean pq)) {
                    c.aload(0);
                    writeReceiver(parent);
                    expr(name);
                    c.iconst_0().invokevirtual(CTX, "readNamedProperty", sig(CD_Object, CD_Object, CD_Object, CD_boolean));
                } else {
                    writeReceiver(base);
                }
                expr(key);
                c.invokevirtual(CTX, "readDimForWrite", sig(CD_Object, CD_Object, CD_Object));
            }
            default -> expr(recv);
        }
    }

    /** A place fetched for a reference (FETCH_*_W, ZEND_FETCH_REF). FE_RESET_RW reads a CV source, so an
     * undefined one warns (and stays undefined); a string offset cannot become a reference. */
    void refPlace(Expr root, boolean foreachSource) {
        switch (root) {
            case Prepared p -> {
                prepare(p);
                refPlace(p.result(),foreachSource);
            }
            case StoreTemp t when foreachSource -> temporaryPlace(t);
            case StoreTemp t -> refPlace(t.value(),false);
            case Read local when foreachSource -> slots.placeRW(local.local());
            // a new element ($x = &$a[]) is the append place, as in a by-reference argument
            case Dim dim when dim.key() == null -> place(dim);
            case Dim dim -> {
                place(dim.base()); c.aload(0); expr(dim.key());
                c.invokevirtual(REF,"childRef",sig(REF,CTX,CD_Object));
            }
            case Read _, Property _, StaticProperty _, Yield _, Literal _, This _, ArrayValue _, LoadTemp _, QuietRead _,
                 IsSet _, Not _, BitNot _, ConstNew _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _,
                 Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _, Call _, Assign _,
                 InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> place(root);
        }
    }

    /** ZEND_ASSIGN_DIM_OP / OBJ_OP / STATIC_PROP_OP: early keys, the value, RW fetches, then the operator. */
    void updatePlace(UpdatePlace u) {
        List<Expr> keys = u.keys();
        int[] early = new int[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            if (u.early(i)) { expr(keys.get(i)); early[i] = ref(); c.astore(early[i]); }
        }
        // zend_delayed_compile_prop: a held receiver and property name (temporaries the statement releases) run
        // before the value; CVs and chains of them are fetched after it
        int earlyRecv = -1, earlyName = -1;
        if (keys.isEmpty() && u.root() instanceof NamedProperty np) {
            if (np.receiver() instanceof StoreTemp) { earlyRecv = ref(); expr(np.receiver()); c.astore(earlyRecv); }
            if (np.name() instanceof StoreTemp) { earlyName = ref(); expr(np.name()); c.astore(earlyName); }
        }
        expr(u.value()); int v = ref(); c.astore(v);
        if (keys.isEmpty() && u.root() instanceof Property prop) {
            // ZEND_ASSIGN_OBJ_OP: __get/__set handle a property the class overloads
            expr(prop.receiver()); c.checkcast(OBJ).aload(0).ldc(prop.name()).loadConstant(u.op().ordinal()).aload(v)
                    .invokevirtual(OBJ,"assignOpProperty",sig(CD_Object,CTX,CD_String,CD_int,CD_Object));
            return;
        }
        if (keys.isEmpty() && u.root() instanceof NamedProperty(Expr recv, Expr name, boolean quiet)) {
            c.aload(0);
            if (earlyRecv >= 0) c.aload(earlyRecv); else expr(recv);
            if (earlyName >= 0) c.aload(earlyName); else expr(name);
            c.loadConstant(u.op().ordinal()).aload(v)
                    .invokevirtual(CTX,"assignOpNamedProperty",sig(CD_Object,CD_Object,CD_Object,CD_int,CD_Object));
            return;
        }
        switch (u.root()) {
            case Read local -> slots.placeRW(local.local());
            case GlobalVar(Expr name, boolean quiet, boolean local) -> { c.aload(0); expr(name); c.invokevirtual(CTX,local ? "localPlaceRW" : "globalPlaceRW",sig(REF,CD_Object)); }
            case Property prop -> {
                expr(prop.receiver()); c.checkcast(OBJ).aload(0).ldc(prop.name()).invokevirtual(OBJ,"propertyRW",sig(REF,CTX,CD_String));
            }
            case Prepared _, StoreTemp _, StaticProperty _, Dim _, Yield _, Literal _, This _, ArrayValue _, LoadTemp _,
                 QuietRead _, IsSet _, Not _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _,
                 IncrementPlace _, Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _,
                 Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _,
                 QuietProperty _, ClassConstant _, Clone _, NamedProperty _, BitNot _, ConstNew _ -> place(u.root());
        }
        for (int i = 0; i < keys.size(); i++) {
            c.aload(0);
            if (u.early(i)) c.aload(early[i]); else expr(keys.get(i));
            // the last key: an ArrayAccess container runs offsetGet, the operator, offsetSet
            if (i + 1 == keys.size()) {
                c.loadConstant(u.op().ordinal()).aload(v).invokevirtual(REF,"compoundElement",sig(CD_Object,CTX,CD_Object,CD_int,CD_Object));
                return;
            }
            c.invokevirtual(REF,"childRW",sig(REF,CTX,CD_Object));
        }
        c.aload(0).loadConstant(u.op().ordinal()).aload(v).invokevirtual(REF,"compound",sig(CD_Object,CTX,CD_int,CD_Object));
    }

    /** An unset whose container is itself a dimension (unset($a[1][2])). */
    static boolean nestedUnset(Expr root) {
        return switch (root) {
            case Prepared p -> nestedUnset(p.result());
            case StoreTemp t -> nestedUnset(t.value());
            case Dim _ -> true;
            case Yield _, Literal _, Read _, This _, Property _, ArrayValue _, LoadTemp _, QuietRead _, IsSet _, Not _,
                 Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _,
                 Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _,
                 UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _, BitNot _, ConstNew _ -> false;
        };
    }

    /** FETCH_DIM_UNSET / FETCH_OBJ_UNSET: the containers on the path exist or end it (null). */
    void unsetPlace(Expr root) {
        switch (root) {
            case Prepared p -> {
                prepare(p);
                unsetPlace(p.result());
            }
            case StoreTemp t -> unsetPlace(t.value());
            case Dim d -> {
                unsetPlace(d.base()); c.aload(0); expr(d.key());
                c.invokestatic(REF,"unsetChild",sig(REF,REF,CTX,CD_Object));
            }
            case Property prop -> {
                expr(prop.receiver()); c.checkcast(OBJ).aload(0).ldc(prop.name()).invokevirtual(OBJ,"existingProperty",sig(REF,CTX,CD_String));
            }
            case Read _, StaticProperty _, Yield _, Literal _, This _, ArrayValue _, LoadTemp _, QuietRead _, IsSet _,
                 Not _, BitNot _, ConstNew _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _,
                 Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _,
                 UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> place(root);
        }
    }

    /** Evaluates the held keys of a delayed chain now and returns the fetch to emit later. */
    Expr held(Expr delayed) {
        if (!(delayed instanceof Prepared p)) return delayed;
        for (StoreTemp temp : p.operands()) { expr(temp); c.pop(); }
        return p.result();
    }

    /** Executes a write Action as an expression, pushing the assigned (or coerced) value. */
    void emitAssignAction(Action write) {
        switch (write) {
            case Write(int id, Expr value) -> {
                action(write);
                slots.quietCv(id);
            }
            case WriteProperty(Expr recv, String name, Expr value) -> {
                if (!B1Analysis.delayable(recv)) {
                    int r = ref(), val = ref();
                    expr(recv); c.astore(r);
                    expr(value); c.astore(val);
                    propSite(name); c.aload(0).aload(r).aload(val)
                            .invokevirtual(PROP_SITE, "writeValue", sig(CD_Object, CTX, CD_Object, CD_Object));
                } else {
                    expr(value); int val = ref(); c.astore(val);
                    propSite(name); c.aload(0); expr(recv); c.aload(val)
                            .invokevirtual(PROP_SITE, "writeValue", sig(CD_Object, CTX, CD_Object, CD_Object));
                }
            }
            case WriteNamedProperty(Expr recv, Expr name, Expr value) -> {
                boolean deferRecv = B1Analysis.delayable(recv), deferName = B1Analysis.delayable(name);
                int r = -1, n = -1, v = ref();
                if (deferRecv) recv = held(recv); else { r = ref(); expr(recv); c.astore(r); }
                if (deferName) name = held(name); else { n = ref(); expr(name); c.astore(n); }
                expr(value); c.astore(v);
                c.aload(0);
                if (deferRecv) expr(recv); else c.aload(r);
                if (deferName) expr(name); else c.aload(n);
                c.aload(v).invokevirtual(CTX, "writeNamedPropertyValue", sig(CD_Object, CD_Object, CD_Object, CD_Object));
            }
            case WriteStatic(StaticProperty p, Expr value) -> {
                if (p.isDynamic()) {
                    int cls = ref(), prop = ref(), v = ref();
                    if (p.owner() != null) c.ldc(p.owner()); else expr(p.dynamicOwner());
                    c.astore(cls);
                    if (p.name() != null) c.ldc(p.name()); else expr(p.dynamicName());
                    c.astore(prop);
                    expr(value); c.astore(v);
                    c.aload(0).aload(cls).aload(prop).invokevirtual(CTX, "staticPropertyDynAssign", sig(REF, CD_Object, CD_Object))
                            .aload(0).aload(v).invokevirtual(REF, "setPropertyValue", sig(CD_Object, CTX, CD_Object));
                } else {
                    int v = ref();
                    expr(value); c.astore(v);
                    c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX, "staticPropertyAssign", sig(REF, CD_String, CD_String));
                    c.aload(0).aload(v)
                            .invokevirtual(REF, "setPropertyValue", sig(CD_Object, CTX, CD_Object));
                }
            }
            case Bind(int id, Expr source) -> {
                slots.bindCv(id, () -> place(source));
                slots.quietCv(id);
            }
            case BindRef(Expr target, Expr source) -> emitBindRef(target, source, true);
            case WriteGlobal(Expr name, Expr value, boolean local) -> {
                int n = ref(), v = ref();
                expr(name); c.astore(n);
                expr(value); c.astore(v);
                c.aload(0).aload(n).invokevirtual(CTX, local ? "localPlace" : "globalPlace", sig(REF, CD_Object)).aload(0).aload(v)
                        .invokevirtual(REF, "setValue", sig(CD_Object, CTX, CD_Object));
            }
            case WriteDim dim -> emitWriteDim(dim, true);
            default -> throw new IllegalStateException("not an assignable action: " + write);
        }
    }

    void emitWriteDim(WriteDim dim, boolean asValue) {
        Expr root = dim.root();
        while (root instanceof StoreTemp st) root = st.value();
        if (root instanceof Prepared p) root = held(p);
        int resultPlace = -1;
        if (root instanceof Call || root instanceof This) {
            resultPlace = ref();
            temporaryPlace(dim.root());
            c.astore(resultPlace);
        }
        int earlyRecv = -1, earlyName = -1;
        switch (root) {
            case Property prop when !B1Analysis.delayable(prop.receiver()) -> {
                earlyRecv = ref();
                expr(prop.receiver());
                c.astore(earlyRecv);
            }
            case NamedProperty np -> {
                if (!B1Analysis.delayable(np.receiver())) { earlyRecv = ref(); expr(np.receiver()); c.astore(earlyRecv); }
                if (!B1Analysis.delayable(np.name())) { earlyName = ref(); expr(np.name()); c.astore(earlyName); }
            }
            case GlobalVar gv when gv.name() != null && !B1Analysis.delayable(gv.name()) -> {
                earlyName = ref();
                expr(gv.name());
                c.astore(earlyName);
            }
            default -> {}
        }
        List<Expr> keys = dim.keys();
        int[] indices = new int[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            if (dim.early(i)) { expr(keys.get(i)); indices[i] = ref(); c.astore(indices[i]); }
        }
        expr(dim.value()); int v = ref(); c.astore(v);
        if (resultPlace >= 0) {
            c.aload(resultPlace);
        } else if (root instanceof Property prop && earlyRecv >= 0) {
            propSite(prop.name()); c.aload(0).aload(earlyRecv)
                    .invokevirtual(PROP_SITE, "place", sig(REF, CTX, CD_Object));
        } else if (root instanceof NamedProperty np && (earlyRecv >= 0 || earlyName >= 0)) {
            c.aload(0);
            if (earlyRecv >= 0) c.aload(earlyRecv); else expr(np.receiver());
            if (earlyName >= 0) c.aload(earlyName); else expr(np.name());
            c.invokevirtual(CTX, "namedPropertyPlace", sig(REF, CD_Object, CD_Object));
        } else if (root instanceof GlobalVar gv && earlyName >= 0) {
            c.aload(0).aload(earlyName).invokevirtual(CTX, gv.local() ? "localPlace" : "globalPlace", sig(REF, CD_Object));
        } else {
            place(root);
        }
        for (int i = 0; i < keys.size(); i++) {
            c.aload(0);
            boolean append = keys.get(i) == null;
            if (append) c.aconst_null();
            else if (dim.early(i)) c.aload(indices[i]);
            else expr(keys.get(i));
            c.loadConstant(append ? 1 : 0);
            if (i + 1 < keys.size()) c.invokevirtual(REF, "child", sig(REF, CTX, CD_Object, CD_boolean));
            else if (asValue) c.aload(v).invokevirtual(REF, "writeElementValue", sig(CD_Object, CTX, CD_Object, CD_boolean, CD_Object));
            else c.aload(v).invokevirtual(REF, "writeElement", sig(CD_void, CTX, CD_Object, CD_boolean, CD_Object));
        }
    }

    // ================================================================ calls

    static boolean fiberStatic(Target t) {
        return t.dynamicName() == null && t.receiver() instanceof Literal(Object cls) && "fiber".equalsIgnoreCase((String)cls);
    }

    /** Top-level Call of an Execute block (whose result goes directly to Write/Return/Evaluate with no trailing ops). */
    private static Call topLevelCall(B1Cfg.Op op) {
        if (!(op instanceof B1Cfg.Execute(_, Action a))) return null;
        Expr e = switch (a) {
            case Write(_, Expr v) -> v;
            case Evaluate(Expr v) -> v;
            case Return(Expr v) -> v;
            default -> null;
        };
        while (e instanceof StoreTemp(_, Expr inner)) e = inner;
        return e instanceof Call call ? call : null;
    }

    /** True when CV id is not read in call's arguments after index i. */
    private static boolean unusedInLaterArgs(Call call, int afterIndex, int id) {
        List<Argument> args = call.args();
        for (int j = afterIndex + 1; j < args.size(); j++) {
            boolean[] found = {false};
            B1Analysis.walk(args.get(j).value(), new B1Analysis.Visitor() {
                @Override public boolean expr(Expr e) {
                    if (e instanceof Read(int r1) && r1 == id || e instanceof QuietRead(int r2) && r2 == id
                            || e instanceof Increment(int r3, _, _) && r3 == id || e instanceof Update(int r4, _) && r4 == id) {
                        found[0] = true;
                        return false;
                    }
                    return true;
                }
                @Override public boolean capture(Capture cap) {
                    if (cap.outer() == id) { found[0] = true; return false; }
                    return true;
                }
            });
            if (found[0]) return false;
        }
        return true;
    }

    private static boolean isCallResult(Expr value, int argSlot) {
        if (value instanceof LoadTemp t && t.id() == argSlot) return true;
        if (!(value instanceof StoreTemp st)) return false;
        Expr inner = st.value();
        while (inner instanceof Nullsafe ns) {
            inner = ns.chain();
            if (inner instanceof StoreTemp cst) inner = cst.value();
        }
        return inner instanceof Call || inner instanceof Forward || inner instanceof Eval || inner instanceof Include
                || inner instanceof Assign || inner instanceof AssignAction || inner instanceof CoalesceAssign
                || inner instanceof Yield;
    }

    /** Sends argument i: a by-reference-capable variable (the callee decides), or a value, into its slot. */
    void send(Argument arg, int i, int callee) {
        send(arg, i, callee, false);
    }
    void send(Argument arg, int i, int callee, boolean deadMove) {
        int mark = B1Analysis.mayKeepSend(arg, fragments.plainThis, arrayCvs) ? c.allocateLocal(TypeKind.INT) : -1;
        if (mark >= 0) c.aload(0).invokevirtual(CTX, "keptMark", sig(CD_int)).istore(mark);
        boolean stored = arg.value() instanceof StoreTemp || arg.value() instanceof LoadTemp t && t.id() == arg.slot();
        boolean callResult = isCallResult(arg.value(), arg.slot());
        if (arg.bindVariable() && !stored && slots instanceof JvmLocal jl) {
            jl.sendAndStoreVariable(arg.slot(), arg.value(), i, callee, deadMove);
        } else {
            Runnable value = arg.bindVariable() ? () -> slots.sendVariable(arg.value(), i, callee) : () -> {
                Call innerCall = unwrapDirectCall(arg.value());
                frameCtx(); c.aload(callee).loadConstant(i);
                if (innerCall != null) {
                    Call prevCall = refWantCall;
                    int prevCallee = refWantCallee;
                    int prevIdx = refWantArgIndex;
                    refWantCall = innerCall;
                    refWantCallee = callee;
                    refWantArgIndex = i;
                    expr(arg.value());
                    refWantCall = prevCall;
                    refWantCallee = prevCallee;
                    refWantArgIndex = prevIdx;
                } else {
                    expr(arg.value());
                }
                c.loadConstant(callResult ? 1 : 0)
                        .invokevirtual(FRAME, "checkSendValue",
                                sig(CD_Object,CTX,CALLABLE,CD_int,CD_Object,CD_boolean));
            };
            if (stored) value.run();
            else slots.storeTemp(arg.slot(), !arg.bindVariable() && B1Analysis.uncounted(arg.value(), scalarCvs, scalarMethods), value);
            c.pop();
        }
        if (mark >= 0) c.aload(0).iload(mark).invokevirtual(CTX, "drainKept", sig(CD_void, CD_int));
    }

    void resolve(Target t, int receiver, int dynamic) {
        switch (t.kind()) {
            case null -> throw new IllegalStateException("call without a dispatch kind"); // javac then checks every kind
            case DYNAMIC -> {
                expr(t.receiver()); c.astore(dynamic);
                c.aload(0).aload(dynamic).invokevirtual(CTX,"receiver",sig(OBJ,CD_Object)).astore(receiver);
                c.aload(0).aload(dynamic).invokevirtual(CTX,"callable",sig(CALLABLE,CD_Object));
            }
            case STATIC -> {
                if (fiberStatic(t)) {
                    c.aconst_null().astore(receiver).aload(0).ldc(lower((String)((Literal)t.receiver()).value())).ldc(lower(t.name()))
                            .invokevirtual(CTX,"method",sig(CALLABLE,CD_String,CD_String));
                } else if (t.dynamicName() != null) {
                    int target = ref(), mname = ref();
                    if (t.receiver() instanceof Literal(Object named)) {
                        String cls = (String) named;
                        expr(t.dynamicName()); c.astore(mname);
                        c.aload(0).ldc(cls).aload(mname).aload(1)
                                .invokevirtual(CTX,"staticMethodDynamic",sig(CALLABLE,CD_String,CD_Object,OBJ));
                        c.dup().astore(target).aload(0).aload(target).aload(1).ldc(cls)
                                .invokevirtual(CTX,"staticReceiver",sig(OBJ,CALLABLE,OBJ,CD_String)).astore(receiver);
                    } else {
                        int clsDef = ref();
                        expr(t.receiver()); c.astore(dynamic);
                        c.aload(0).aload(dynamic).invokevirtual(CTX,"fetchDynamicClass",sig(CD_Object,CD_Object)).astore(clsDef);
                        expr(t.dynamicName()); c.astore(mname);
                        c.aload(0).aload(clsDef).aload(mname).aload(1)
                                .invokevirtual(CTX,"staticMethodOfClass",sig(CALLABLE,CD_Object,CD_Object,OBJ));
                        c.dup().astore(target).aload(0).aload(target).aload(1).aload(dynamic)
                                .invokevirtual(CTX,"dynamicStaticReceiver",sig(OBJ,CALLABLE,OBJ,CD_Object)).astore(receiver);
                    }
                } else if (t.receiver() instanceof Literal(Object named)) {
                    String cls = (String) named;
                    int target = ref();
                    c.aload(0).ldc(lower(cls)).ldc(lower(t.name())).ldc(cls).ldc(t.name()).aload(1)
                            .invokevirtual(CTX,"staticMethod",sig(CALLABLE,CD_String,CD_String,CD_String,CD_String,OBJ));
                    c.dup().astore(target).aload(0).aload(target).aload(1).ldc(cls)
                            .invokevirtual(CTX,"staticReceiver",sig(OBJ,CALLABLE,OBJ,CD_String)).astore(receiver);
                } else {
                    // $class::method(): the class operand is held in the receiver temporary
                    int target = ref();
                    expr(t.receiver()); c.astore(dynamic);
                    c.aload(0).aload(dynamic).ldc(lower(t.name())).ldc(t.name()).aload(1)
                            .invokevirtual(CTX,"dynamicStaticMethod",sig(CALLABLE,CD_Object,CD_String,CD_String,OBJ));
                    c.dup().astore(target).aload(0).aload(target).aload(1).aload(dynamic)
                            .invokevirtual(CTX,"dynamicStaticReceiver",sig(OBJ,CALLABLE,OBJ,CD_Object)).astore(receiver);
                }
            }
            case FUNCTION -> {
                c.aconst_null().astore(receiver).aload(0).ldc(lower(t.name()));
                // an unqualified call in a namespace: the namespaced function, else the global fallback
                if (t.receiver() instanceof Literal(Object fallback)) c.ldc(lower((String) fallback)).ldc(t.name())
                        .loadConstant(sym(lower(t.name())))
                        .invokestatic(CTX,"namespacedFunction",sig(CALLABLE,CTX,CD_String,CD_String,CD_String,CD_int));
                // a namespaced name: the Error names it as written; no global fallback (separate from namespacedSites)
                else if (t.name().indexOf('\\') >= 0) c.ldc(t.name())
                        .loadConstant(sym(lower(t.name())))
                        .invokestatic(CTX,"qualifiedFunction",sig(CALLABLE,CTX,CD_String,CD_String,CD_int));
                else c.loadConstant(sym(lower(t.name()))).invokestatic(CTX,"function",sig(CALLABLE,CTX,CD_String,CD_int));
            }
            case METHOD, CONSTRUCTOR -> {
                if (t.kind() == Dispatch.METHOD && t.dynamicName() != null) {
                    int mname = ref();
                    boolean deferredRecv = t.receiver() instanceof StoreTemp st && st.value() instanceof Read;
                    if (deferredRecv) {
                        expr(t.dynamicName()); c.astore(mname);
                        expr(t.receiver()); c.astore(dynamic);
                    } else {
                        expr(t.receiver()); c.astore(dynamic);
                        expr(t.dynamicName()); c.astore(mname);
                    }
                    c.aload(0).aload(dynamic).aload(mname)
                            .invokevirtual(CTX,"resolveDynamicMethod",sig(CALLABLE,CD_Object,CD_Object));
                    c.aload(0).aload(dynamic).invokevirtual(CTX,"dynamicMethodReceiver",sig(OBJ,CD_Object)).astore(receiver);
                } else if (t.kind() == Dispatch.CONSTRUCTOR) {
                    expr(t.receiver());
                    c.checkcast(OBJ).astore(receiver).aload(0).aload(receiver)
                            .invokevirtual(CTX,"constructor",sig(CALLABLE,OBJ));
                } else {
                    expr(t.receiver());
                    c.astore(dynamic);
                    methodSite(t.name());
                    c.aload(0).aload(dynamic)
                            .invokevirtual(METHOD_SITE, "resolve", sig(CALLABLE, CTX, CD_Object));
                    if (t.name().equalsIgnoreCase("__invoke") || t.name().equalsIgnoreCase("bindTo") || t.name().equalsIgnoreCase("call")) {
                        c.aload(0).aload(dynamic).invokevirtual(CTX,"dynamicMethodReceiver",sig(OBJ,CD_Object)).astore(receiver);
                    } else {
                        c.aload(dynamic).checkcast(OBJ).astore(receiver);
                    }
                }
            }
        }
    }

    /** A generator's resolved callee, from its temporary into a JVM local. */
    int callee(int slot) {
        int local = ref();
        slots.loadTemp(slot);
        c.checkcast(CALLABLE).astore(local);
        return local;
    }

    /** A statically bound builtin (B1Analysis.INTRINSICS) called straight through B1Builtins. */
    boolean intrinsic(Call call) {
        if (!B1Analysis.intrinsicCall(call)) return false;
        Target t = call.target();
        String name = lower(t.name());
        int[] spec = B1Analysis.INTRINSICS.get(name);
        List<Argument> args = call.args();
        line(call.at().line());
        if (name.equals("next") && args.getFirst().value() instanceof Dim(Expr base, Expr key, _)) {
            if (base instanceof Property(This _, String prop) && f.owner() != null) {
                SiteRef site = propSiteDesc(prop);
                if (!fragment && longCvs.pure(key)) {
                    Label slow = c.newLabel(), done = c.newLabel();
                    int lk = c.allocateLocal(TypeKind.LONG);
                    emitPureLong(key, slow); c.lstore(lk);
                    site.load(c).aload(0).aload(1).lload(lk)
                            .invokevirtual(PROP_SITE, "nextDimLong", sig(CD_Object, CTX, OBJ, CD_long))
                            .goto_(done).labelBinding(slow);
                    site.load(c).aload(0).aload(1);
                    expr(key);
                    c.invokevirtual(PROP_SITE, "nextDim", sig(CD_Object, CTX, OBJ, CD_Object));
                    c.labelBinding(done);
                    return true;
                }
                site.load(c).aload(0).aload(1);
                expr(key);
                c.invokevirtual(PROP_SITE, "nextDim", sig(CD_Object, CTX, OBJ, CD_Object));
                return true;
            }
            c.aload(0);
            place(base);
            expr(key);
            c.invokestatic(BUILTINS, "nextDim", sig(CD_Object, CTX, REF, CD_Object));
            return true;
        }
        if (slots instanceof JvmLocal jl && name.equals("array_unshift") && args.getFirst().value() instanceof Read(int id)) {
            int val = ref(), selfFlag = c.allocateLocal(TypeKind.INT);
            Label notSelf = c.newLabel(), doneSelf = c.newLabel();
            expr(args.get(1).value());
            c.astore(val);
            c.aload(jl.cvs[id]).aload(val).if_acmpne(notSelf).iconst_1().istore(selfFlag).goto_(doneSelf)
                    .labelBinding(notSelf).iconst_0().istore(selfFlag).labelBinding(doneSelf);
            c.aload(0).aload(jl.cvs[id]).aload(val)
                    .invokestatic(BUILTINS, "unshiftPrepare", sig(CD_Object, CTX, CD_Object, CD_Object));
            jl.setCv(id);
            c.aload(0).aload(jl.cvs[id]).aload(val).iload(selfFlag)
                    .invokestatic(BUILTINS, "unshiftFinish", sig(CD_Object, CTX, CD_Object, CD_Object, CD_boolean));
            return true;
        }
        if (slots instanceof JvmLocal jl && name.equals("array_pop") && args.getFirst().value() instanceof Read(int id)) {
            c.aload(0).aload(jl.cvs[id])
                    .invokestatic(BUILTINS, "popPrepare", sig(CD_Object, CTX, CD_Object));
            jl.setCv(id);
            c.aload(0).aload(jl.cvs[id])
                    .invokestatic(BUILTINS, "popFinish", sig(CD_Object, CTX, CD_Object));
            return true;
        }
        if (name.equals("array_key_exists") && !fragment
                && (longCvs.exact(args.get(0).value()) || longCvs.pure(args.get(0).value()))) {
            emitArrayKeyExistsBool(call);
            bool();
            return true;
        }
        c.aload(0);
        for (int i = 0; i < args.size(); i++) {
            Expr value = args.get(i).value();
            if (i == 0 && spec[1] == 1) {
                c.aload(0);
                place(value);
                c.invokestatic(FRAME,"reference",sig(REF,CTX,REF));
            } else expr(value);
        }
        ClassDesc[] params = new ClassDesc[args.size() + 1];
        Arrays.fill(params, CD_Object);
        params[0] = CTX;
        c.invokestatic(BUILTINS,name,sig(CD_Object,params));
        return true;
    }

    void emitMatch(Match m, int resultSlot) {
        int subjId = -1;
        int liveCv = -1;
        if (m.subject() instanceof StoreTemp st) {
            expr(st); c.pop();
            subjId = st.id();
        } else {
            liveCv = ((Read) m.subject()).local();
        }
        if (fragment && m.arms().size() > 1) {
            emitMatchFragment(subjId, liveCv, m.arms(), 0, m.defaultBody(), m.errorAt(), resultSlot);
        } else {
            Label done = c.newLabel();
            List<MatchArm> arms = m.arms();
            Label[] armLabels = new Label[arms.size()];
            for (int i = 0; i < arms.size(); i++) armLabels[i] = c.newLabel();
            for (int i = 0; i < arms.size(); i++) {
                MatchArm arm = arms.get(i);
                for (int j = 0; j < arm.conditions().size(); j++) {
                    Expr cond = arm.conditions().get(j);
                    line(arm.conditionLines().get(j));
                    Expr cmp = liveCv >= 0
                            ? new Binary(Operator.IDENTICAL, cond, new Read(liveCv))
                            : new Binary(Operator.IDENTICAL, new LoadTemp(subjId), cond);
                    truth(cmp);
                    c.ifne(armLabels[i]);
                }
            }
            if (m.defaultBody() != null) {
                if (resultSlot >= 0) { slots.storeTemp(resultSlot, false, () -> expr(m.defaultBody())); c.pop(); }
                else expr(m.defaultBody());
            } else {
                line(m.errorAt().line());
                c.aload(0);
                if (liveCv >= 0) expr(new QuietRead(liveCv)); else slots.loadTemp(subjId);
                c.invokestatic(CTX, "unhandledMatch", sig(CD_Object, CTX, CD_Object));
                if (resultSlot >= 0) c.pop();
            }
            c.goto_(done);
            for (int i = 0; i < arms.size(); i++) {
                c.labelBinding(armLabels[i]);
                Expr body = arms.get(i).body();
                if (resultSlot >= 0) { slots.storeTemp(resultSlot, false, () -> expr(body)); c.pop(); }
                else expr(body);
                c.goto_(done);
            }
            c.labelBinding(done);
        }
        if (subjId >= 0) {
            if (resultSlot >= 0) {
                cleanup(new ReleaseTemps(List.of(new ReleaseTemp(subjId))), false);
                slots.loadTemp(resultSlot);
            } else {
                int saved = ref();
                c.astore(saved);
                cleanup(new ReleaseTemps(List.of(new ReleaseTemp(subjId))), false);
                c.aload(saved);
            }
        } else if (resultSlot >= 0) {
            slots.loadTemp(resultSlot);
        }
    }

    private void emitMatchFragment(int subjId, int liveCv, List<MatchArm> arms, int from, Expr defaultBody, IrSourceSpan errorAt, int resultSlot) {
        if (from >= arms.size()) {
            if (defaultBody != null) {
                if (resultSlot >= 0) { slots.storeTemp(resultSlot, false, () -> expr(defaultBody)); c.pop(); }
                else expr(defaultBody);
            } else {
                line(errorAt.line());
                c.aload(0);
                if (liveCv >= 0) expr(new QuietRead(liveCv)); else slots.loadTemp(subjId);
                c.invokestatic(CTX, "unhandledMatch", sig(CD_Object, CTX, CD_Object));
                if (resultSlot >= 0) c.pop();
            }
            return;
        }
        MethodTypeDesc sigType = resultSlot >= 0 ? fragments.stepSig().changeReturnType(CD_void) : fragments.valueSig();
        String helper = fragments.helper(sigType, body -> {
            MatchArm arm = arms.get(from);
            Label matched = body.c.newLabel(), done = body.c.newLabel();
            for (int j = 0; j < arm.conditions().size(); j++) {
                Expr cond = arm.conditions().get(j);
                body.line(arm.conditionLines().get(j));
                Expr cmp = liveCv >= 0
                        ? new Binary(Operator.IDENTICAL, cond, new Read(liveCv))
                        : new Binary(Operator.IDENTICAL, new LoadTemp(subjId), cond);
                body.truth(cmp);
                body.c.ifne(matched);
            }
            body.emitMatchFragment(subjId, liveCv, arms, from + 1, defaultBody, errorAt, resultSlot);
            body.c.goto_(done).labelBinding(matched);
            if (resultSlot >= 0) { body.slots.storeTemp(resultSlot, false, () -> body.expr(arm.body())); body.c.pop(); }
            else body.expr(arm.body());
            body.c.labelBinding(done);
            if (resultSlot >= 0) body.c.return_(); else body.c.areturn();
        });
        int runParams = fragments.runParams();
        for (int i = 0; i < runParams; i++) c.aload(i);
        c.aload(frame).invokestatic(fragments.cls, helper, sigType);
    }

    void emitNullsafe(Nullsafe ns, int resultSlot) {
        expr(ns.object()); c.pop();
        int objId = ns.object().id();
        Label notNull = c.newLabel(), done = c.newLabel();
        slots.loadTemp(objId); c.ifnonnull(notNull);
        if (resultSlot >= 0) {
            slots.storeTemp(resultSlot, false, () -> {
                if (ns.isset()) c.getstatic(CD_Boolean, "FALSE", CD_Boolean);
                else c.aconst_null();
            });
            c.pop();
        } else {
            if (ns.isset()) c.getstatic(CD_Boolean, "FALSE", CD_Boolean);
            else c.aconst_null();
        }
        c.goto_(done).labelBinding(notNull);
        if (resultSlot >= 0) {
            slots.storeTemp(resultSlot, false, () -> expr(ns.chain()));
            c.pop();
        } else {
            expr(ns.chain());
        }
        c.labelBinding(done);
        if (resultSlot >= 0) {
            cleanup(new ReleaseTemps(List.of(new ReleaseTemp(objId))), false);
            slots.loadTemp(resultSlot);
        } else {
            int saved = ref();
            c.astore(saved);
            cleanup(new ReleaseTemps(List.of(new ReleaseTemp(objId))), false);
            c.aload(saved);
        }
    }

    void emitCallableConvert(CallableConvert cc) {
        Target t = cc.target();
        line(cc.at().line());
        switch (t.kind()) {
            case FUNCTION -> {
                c.aload(0).aload(0).ldc(lower(t.name()));
                if (t.receiver() instanceof Literal(Object fallback)) c.ldc(lower((String) fallback)).ldc(t.name())
                        .loadConstant(sym(lower(t.name())))
                        .invokestatic(CTX, "namespacedFunction", sig(CALLABLE, CTX, CD_String, CD_String, CD_String, CD_int));
                else if (t.name().indexOf('\\') >= 0) c.ldc(t.name())
                        .loadConstant(sym(lower(t.name())))
                        .invokestatic(CTX, "qualifiedFunction", sig(CALLABLE, CTX, CD_String, CD_String, CD_int));
                else c.loadConstant(sym(lower(t.name()))).invokestatic(CTX, "function", sig(CALLABLE, CTX, CD_String, CD_int));
                c.invokevirtual(CTX, "callableConvertFunction", sig(CLOSURE, CALLABLE));
            }
            case DYNAMIC -> {
                c.aload(0);
                expr(t.receiver());
                c.invokevirtual(CTX, "callableConvertDynamic", sig(CLOSURE, CD_Object));
            }
            case METHOD -> {
                if (t.dynamicName() != null) {
                    int recv = ref(), mname = ref();
                    boolean deferredRecv = t.receiver() instanceof StoreTemp st && st.value() instanceof Read;
                    if (deferredRecv) {
                        expr(t.dynamicName()); c.astore(mname);
                        expr(t.receiver()); c.astore(recv);
                    } else {
                        expr(t.receiver()); c.astore(recv);
                        expr(t.dynamicName()); c.astore(mname);
                    }
                    c.aload(0).aload(recv).aload(mname)
                            .invokevirtual(CTX, "callableConvertDynamicMethod", sig(CLOSURE, CD_Object, CD_Object));
                } else {
                    c.aload(0);
                    expr(t.receiver());
                    c.ldc(lower(t.name())).ldc(t.name()).loadConstant(sym(lower(t.name())))
                            .invokevirtual(CTX, "callableConvertMethod", sig(CLOSURE, CD_Object, CD_String, CD_String, CD_int));
                }
            }
            case STATIC -> {
                if (t.dynamicName() != null) {
                    if (t.receiver() instanceof Literal(Object named)) {
                        int mname = ref();
                        expr(t.dynamicName()); c.astore(mname);
                        c.aload(0).ldc((String) named).aload(mname).aload(1)
                                .invokevirtual(CTX, "callableConvertStaticDynamic", sig(CLOSURE, CD_String, CD_Object, OBJ));
                    } else {
                        int clsVal = ref(), mname = ref();
                        expr(t.receiver()); c.astore(clsVal);
                        c.aload(0).aload(clsVal).invokevirtual(CTX, "fetchDynamicClass", sig(CD_Object, CD_Object)).pop();
                        expr(t.dynamicName()); c.astore(mname);
                        c.aload(0).aload(clsVal).aload(mname).aload(1)
                                .invokevirtual(CTX, "callableConvertDynamicStaticDynamic", sig(CLOSURE, CD_Object, CD_Object, OBJ));
                    }
                } else if (t.receiver() instanceof Literal(Object named)) {
                    c.aload(0).ldc((String) named).ldc(lower(t.name())).ldc(t.name()).aload(1)
                            .invokevirtual(CTX, "callableConvertStatic", sig(CLOSURE, CD_String, CD_String, CD_String, OBJ));
                } else {
                    int clsVal = ref();
                    expr(t.receiver()); c.astore(clsVal);
                    c.aload(0).aload(clsVal).ldc(lower(t.name())).ldc(t.name()).aload(1)
                            .invokevirtual(CTX, "callableConvertDynamicStatic", sig(CLOSURE, CD_Object, CD_String, CD_String, OBJ));
                }
            }
            case CONSTRUCTOR -> throw new IllegalStateException("Cannot convert constructor to closure");
        }
    }

    void call(Call call) {
        if (intrinsic(call)) return;
        if (callUserFuncIntrinsic(call)) return;
        if (call.usesCollector()) { callUnpack(call); return; }
        line(call.at().line());
        int receiver = ref(), callee = ref(), dynamic = ref();
        resolve(call.target(),receiver,dynamic);
        c.astore(callee);
        int[] sent = call.args().stream().mapToInt(Argument::slot).toArray();
        if (fragment && sent.length > 2 && heavy(call)) {
            range(CALLABLE,callee,0,sent.length,1,(body,i,target) -> body.send(call.args().get(i),i,target));
        } else {
            boolean topCall = call == blockCall && liveOut != null && currentBlock >= 0 && slots instanceof JvmLocal;
            for (int i = 0; i < sent.length; i++) {
                Argument arg = call.args().get(i);
                boolean deadMove = topCall && arg.bindVariable() && arg.value() instanceof Read(int id)
                        && (id >= f.params().size() || f.params().get(id).variadic())
                        && !liveOut[currentBlock].get(id) && unusedInLaterArgs(call, i, id);
                send(arg, i, callee, deadMove);
            }
        }
        invoke(call,callee,receiver,dynamic);
    }

    private static MethodTypeDesc directCallUserFuncSig(int argCount) {
        return switch (argCount) {
            case 1 -> sig(CD_Object, CD_Object, CD_boolean);
            case 2 -> sig(CD_Object, CD_Object, CD_Object, CD_boolean);
            case 3 -> sig(CD_Object, CD_Object, CD_Object, CD_Object, CD_boolean);
            default -> sig(CD_Object, CD_Object, CD_Object, CD_Object, CD_Object, CD_boolean);
        };
    }

    /** Direct compiler intrinsic for positional call_user_func($cb[, $a1[, $a2[, $a3]]]), bypassing B1Builtin.framed / B1ArgFrame. */
    boolean callUserFuncIntrinsic(Call call) {
        if (call.usesCollector()) return false;
        Target t = call.target();
        if (t.kind() != Dispatch.FUNCTION || t.name() == null) return false;
        List<Argument> args = call.args();
        int n = args.size();
        if (n < 1 || n > 4) return false;
        boolean root = t.receiver() == null && lower(t.name()).equals("call_user_func");
        boolean namespaced = !root && t.receiver() instanceof Literal(Object fallback)
                && fallback instanceof String global && lower(global).equals("call_user_func");
        if (!root && !namespaced) return false;
        if (fragment && n > 2 && heavy(call)) return false;

        line(call.at().line());
        if (root) {
            if (n == 1 && !B1Analysis.mayKeepSend(args.getFirst(), fragments.plainThis, arrayCvs)) {
                emitDirectCallUserFuncArg0(args.getFirst());
                line(call.at().line());
                c.loadConstant(call.discardReturn() ? 1 : 0);
                c.invokevirtual(CTX, "callUserFuncDirect0", directCallUserFuncSig(1));
                return true;
            }
            for (int i = 0; i < n; i++) {
                emitDirectCallUserFuncArg(args.get(i));
            }
            line(call.at().line());
            c.aload(0);
            for (int i = 0; i < n; i++) {
                int slot = args.get(i).slot();
                slots.loadTemp(slot);
                slots.forgetTemp(slot);
            }
            c.loadConstant(call.discardReturn() ? 1 : 0);
            c.invokevirtual(CTX, "callUserFuncDirect" + (n - 1), directCallUserFuncSig(n));
            return true;
        }

        // Unqualified call_user_func(...) inside a namespace: resolve once via namespacedFunction, send args once,
        // take direct fast path when unshadowed (callee == B1RequestContext.CALL_USER_FUNC), else normal invoke().
        int receiver = ref(), callee = ref(), dynamic = ref();
        c.aconst_null().astore(receiver);
        c.aload(0).ldc(lower(t.name())).ldc("call_user_func").ldc(t.name()).loadConstant(sym(lower(t.name())))
                .invokestatic(CTX, "namespacedFunction", sig(CALLABLE, CTX, CD_String, CD_String, CD_String, CD_int))
                .astore(callee);
        int[] sent = new int[n];
        boolean topCall = call == blockCall && liveOut != null && currentBlock >= 0 && slots instanceof JvmLocal;
        for (int i = 0; i < n; i++) {
            Argument arg = args.get(i);
            sent[i] = arg.slot();
            boolean deadMove = topCall && arg.bindVariable() && arg.value() instanceof Read(int id)
                    && (id >= f.params().size() || f.params().get(id).variadic())
                    && !liveOut[currentBlock].get(id) && unusedInLaterArgs(call, i, id);
            send(arg, i, callee, deadMove);
        }
        Label shadowed = c.newLabel(), done = c.newLabel();
        c.aload(callee).getstatic(CTX, "CALL_USER_FUNC", BUILTIN).if_acmpne(shadowed);
        line(call.at().line());
        c.aload(0);
        for (int i = 0; i < n; i++) {
            slots.loadTemp(sent[i]);
            slots.forgetTemp(sent[i]);
        }
        c.iconst_0(); // namespaced fallback does not propagate #[\NoDiscard] (rootOnly in directFrameCall)
        c.invokevirtual(CTX, "callUserFuncDirect" + (n - 1), directCallUserFuncSig(n));
        c.goto_(done);
        c.labelBinding(shadowed);
        invoke(call, callee, receiver, dynamic);
        c.labelBinding(done);
        return true;
    }

    private void emitDirectCallUserFuncArg0(Argument arg) {
        int slot = arg.slot();
        Expr value = arg.value();
        if (value instanceof LoadTemp lt && lt.id() == slot) {
            c.aload(0);
            slots.loadTemp(slot);
            slots.forgetTemp(slot);
            return;
        }
        if (value instanceof StoreTemp st && st.id() == slot) {
            c.aload(0);
            expr(value);
            slots.forgetTemp(slot);
            return;
        }
        c.aload(0);
        expr(value);
        boolean rc = slots instanceof JvmLocal jl ? jl.rcTemp(slot) : ((Frame) slots).rcTemp(slot);
        if (rc && !B1Analysis.uncounted(value, scalarCvs, scalarMethods)) {
            c.invokestatic(OBJ, "retain", sig(CD_Object, CD_Object));
        }
    }

    private void emitDirectCallUserFuncArg(Argument arg) {
        int mark = B1Analysis.mayKeepSend(arg, fragments.plainThis, arrayCvs) ? c.allocateLocal(TypeKind.INT) : -1;
        if (mark >= 0) c.aload(0).invokevirtual(CTX, "keptMark", sig(CD_int)).istore(mark);
        Expr value = arg.value();
        int slot = arg.slot();
        if (value instanceof LoadTemp lt && lt.id() == slot) {
            // already stored in its send temporary
        } else if (value instanceof StoreTemp st && st.id() == slot) {
            expr(value);
            c.pop();
        } else {
            boolean uncounted = B1Analysis.uncounted(value, scalarCvs, scalarMethods);
            slots.storeTemp(slot, uncounted, () -> expr(value));
            c.pop();
        }
        if (mark >= 0) c.aload(0).iload(mark).invokevirtual(CTX, "drainKept", sig(CD_void, CD_int));
    }

    void callUnpack(Call call) {
        line(call.at().line());
        int receiver = ref(), callee = ref(), dynamic = ref(), collector = ref();
        c.aconst_null().astore(dynamic);
        resolve(call.target(), receiver, dynamic);
        c.astore(callee);
        c.aload(0).aload(callee)
                .loadConstant(call.target().kind() == Dispatch.CONSTRUCTOR ? 1 : 0)
                .invokestatic(COLLECTOR, "acquire", sig(COLLECTOR, CTX, CALLABLE, CD_boolean))
                .astore(collector);
        Label tryStart = c.newBoundLabel(), tryEnd = c.newLabel(), catchAll = c.newLabel(), done = c.newLabel();
        if (fragment && !call.args().isEmpty()) {
            feedCollectorRange(call.args(), collector, 0, call.args().size());
        } else {
            for (Argument arg : call.args()) {
                emitFeedCollector(arg, collector);
            }
        }
        emitInvokeCollector(call, callee, receiver, dynamic, collector);
        c.labelBinding(tryEnd).goto_(done);
        c.labelBinding(catchAll);
        int ex = ref();
        c.astore(ex).aload(collector).aload(0).aload(ex)
                .invokevirtual(COLLECTOR, "unwind", sig(CD_void, CTX, CD_Throwable));
        c.aload(ex).athrow();
        c.labelBinding(done).exceptionCatchAll(tryStart, tryEnd, catchAll);
    }

    /** Outlines B1ArgCollector argument feeding into per-argument / binary-split helpers under small budgets. */
    void feedCollectorRange(List<Argument> args, int collector, int start, int end) {
        int runParams = fragments.runParams();
        int carrierSlot = runParams + 1;
        MethodTypeDesc signature = fragments.stepSig().changeReturnType(CD_void).insertParameterTypes(carrierSlot, COLLECTOR);
        String name = fragments.helper(signature, body -> {
            if (end - start == 1) {
                body.emitFeedCollector(args.get(start), carrierSlot);
            } else {
                int mid = (start + end) >>> 1;
                body.feedCollectorRange(args, carrierSlot, start, mid);
                body.feedCollectorRange(args, carrierSlot, mid, end);
            }
            body.c.return_();
        });
        for (int i = 0; i < runParams; i++) c.aload(i);
        c.aload(frame).aload(collector).invokestatic(fragments.cls, name, signature);
    }

    void emitFeedCollector(Argument arg, int collector) {
        int mark = B1Analysis.mayKeepSend(arg, fragments.plainThis, arrayCvs) ? c.allocateLocal(TypeKind.INT) : -1;
        if (mark >= 0) c.aload(0).invokevirtual(CTX, "keptMark", sig(CD_int)).istore(mark);
        int tempId = arg.value() instanceof StoreTemp st ? st.id() : -1;
        boolean guard = tempId >= 0 || mark >= 0;
        Label argTryStart = guard ? c.newBoundLabel() : null;
        Label argTryEnd = guard ? c.newLabel() : null;
        Label argCatch = guard ? c.newLabel() : null;
        Label argDone = guard ? c.newLabel() : null;
        if (arg.unpack()) {
            if (arg.bindVariable() && arg.value() instanceof Read(int id)) {
                Label byVal = c.newLabel(), fed = c.newLabel();
                c.aload(collector).invokevirtual(COLLECTOR, "hasByRef", sig(CD_boolean)).ifeq(byVal);
                c.aload(collector).aload(0);
                slots.placeRW(id);
                c.invokevirtual(COLLECTOR, "unpackPlace", sig(CD_void, CTX, REF)).goto_(fed);
                c.labelBinding(byVal).aload(collector).aload(0);
                expr(arg.value());
                c.invokevirtual(COLLECTOR, "unpackValue", sig(CD_void, CTX, CD_Object)).labelBinding(fed);
            } else {
                c.aload(collector).aload(0);
                expr(arg.value());
                c.invokevirtual(COLLECTOR, "unpackValue", sig(CD_void, CTX, CD_Object));
            }
        } else if (arg.name() != null) {
            if (arg.bindVariable()) {
                Label byVal = c.newLabel(), fed = c.newLabel();
                c.aload(collector).aload(0).ldc(arg.name())
                        .invokevirtual(COLLECTOR, "prepareNamed", sig(CD_boolean, CTX, CD_String)).ifeq(byVal);
                c.aload(collector).aload(0);
                place(arg.value());
                c.invokevirtual(COLLECTOR, "addPreparedRef", sig(CD_void, CTX, REF)).goto_(fed);
                c.labelBinding(byVal).aload(collector).aload(0);
                expr(arg.value());
                c.invokevirtual(COLLECTOR, "addPreparedValue", sig(CD_void, CTX, CD_Object)).labelBinding(fed);
            } else {
                boolean callResult = isCallResult(arg.value(), arg.slot());
                c.aload(collector).aload(0).ldc(arg.name());
                expr(arg.value());
                c.loadConstant(callResult ? 1 : 0)
                        .invokevirtual(COLLECTOR, "addNamedValue", sig(CD_void, CTX, CD_String, CD_Object, CD_boolean));
            }
        } else if (arg.bindVariable()) {
            Label byVal = c.newLabel(), fed = c.newLabel();
            c.aload(collector).invokevirtual(COLLECTOR, "nextByRef", sig(CD_boolean)).ifeq(byVal);
            c.aload(collector).aload(0);
            place(arg.value());
            c.invokevirtual(COLLECTOR, "addRef", sig(CD_void, CTX, REF)).goto_(fed);
            c.labelBinding(byVal).aload(collector).aload(0);
            expr(arg.value());
            c.invokevirtual(COLLECTOR, "addValue", sig(CD_void, CTX, CD_Object)).labelBinding(fed);
        } else {
            boolean callResult = isCallResult(arg.value(), arg.slot());
            c.aload(collector).aload(0);
            expr(arg.value());
            c.loadConstant(callResult ? 1 : 0)
                    .invokevirtual(COLLECTOR, "addValueChecked", sig(CD_void, CTX, CD_Object, CD_boolean));
        }
        if (tempId >= 0) cleanup(new ReleaseTemps(List.of(new ReleaseTemp(tempId))), false);
        if (mark >= 0) c.aload(0).iload(mark).invokevirtual(CTX, "drainKept", sig(CD_void, CD_int));
        if (guard) {
            c.labelBinding(argTryEnd).goto_(argDone);
            c.labelBinding(argCatch);
            int savedPending = fragment ? -1 : ref();
            if (savedPending >= 0) c.aload(pending).astore(savedPending);
            c.astore(pending);
            if (tempId >= 0) cleanup(new ReleaseTemps(List.of(new ReleaseTemp(tempId))), true);
            if (mark >= 0) c.aload(0).iload(mark).aload(pending)
                    .invokevirtual(CTX, "unwindKept", sig(CD_Throwable, CD_int, CD_Throwable)).astore(pending);
            c.aload(pending);
            if (savedPending >= 0) c.aload(savedPending).astore(pending);
            c.athrow();
            c.labelBinding(argDone).exceptionCatchAll(argTryStart, argTryEnd, argCatch);
        }
    }

    void emitInvokeCollector(Call call, int callee, int receiver, int dynamic, int collector) {
        Target t = call.target();
        line(call.at().line());
        boolean isCtor = t.kind() == Dispatch.CONSTRUCTOR;
        int ctorRecvSlot = isCtor ? (t.receiver() instanceof StoreTemp st ? st.id() : ((LoadTemp) t.receiver()).id()) : -1;
        if (isCtor) {
            slots.constructing(ctorRecvSlot);
            c.aload(receiver);
        }
        boolean isStatic = t.kind() == Dispatch.STATIC && !fiberStatic(t);
        String staticCls = isStatic && t.receiver() instanceof Literal(Object cls) ? (String) cls : null;
        boolean wantRef = call == refWantCall;
        if (wantRef) emitSetWantReturnRef(callee);
        directFrameCall(t, callee);
        c.aload(collector).aload(0).aload(receiver).aload(dynamic).aload(frame)
                .loadConstant(call.discardReturn() ? 1 : 0)
                .loadConstant(isStatic ? 1 : 0);
        if (staticCls != null) c.ldc(staticCls); else c.aconst_null();
        c.aload(1).invokevirtual(COLLECTOR, "invoke",
                sig(CD_Object, CTX, OBJ, CD_Object, FRAME, CD_boolean, CD_boolean, CD_String, OBJ));
        if (wantRef) c.aload(0).iconst_0().invokevirtual(CTX, "wantReturnRef", sig(CD_void, CD_boolean));
        if (isCtor) {
            slots.constructed(ctorRecvSlot);
        }
    }

    /** A directly called function's #[\Deprecated] / #[\NoDiscard] diagnostics, raised in the caller's frame before
     * the callee's exists (ZEND_DO_FCALL's zend_deprecated_function / zend_nodiscard_function). */
    private void attributedEntry() {
        if (!B1Analysis.callAttributed(f)) return;
        String deprecated = Attribute.suffix(f.attributes(), "deprecated");
        String noDiscard = Attribute.suffix(f.attributes(), "nodiscard");
        c.aload(0).aload(2);
        if (deprecated == null) c.aconst_null(); else c.ldc(deprecated);
        if (noDiscard == null) c.aconst_null(); else c.ldc(noDiscard);
        c.invokevirtual(CTX, "attributedCall", sig(CD_void, CALLABLE, CD_String, CD_String));
    }

    /** A direct call of a builtin that refuses dynamic calls (compact, extract, ...) or global call_user_func. */
    private void directFrameCall(Target t, int callee) {
        if (t.kind() != Dispatch.FUNCTION || t.name() == null) return;
        String name = lower(t.name());
        boolean rootOnly = t.receiver() == null && name.equals("call_user_func");
        if (t.receiver() instanceof Literal(Object fallback) && fallback instanceof String global) name = lower(global);
        if (!rootOnly && !pl.codeloom.php.ir.PhpIrLowerer.forbidsDynamicCall(name)) return;
        c.aload(0).aload(callee).invokevirtual(CTX, "directCall", sig(CD_void, CALLABLE));
    }

    void invoke(Call call, int callee, int receiver, int dynamic) {
        Target t = call.target();
        int[] sent = call.args().stream().mapToInt(Argument::slot).toArray();
        line(call.at().line());
        slots.registerOutgoing(callee, sent);
        if (call.discardReturn()) c.aload(frame).aload(callee)
                .invokevirtual(FRAME,"discardCallResult",sig(CD_void,CALLABLE));
        Label noCtor = c.newLabel(), done = c.newLabel();
        if (t.kind() == Dispatch.CONSTRUCTOR) {
            slots.constructing(((StoreTemp) t.receiver()).id());
            c.aload(receiver);
            c.aload(callee).ifnull(noCtor);
        }
        if (t.kind() == Dispatch.STATIC && !fiberStatic(t)) {
            // late static binding: the callee's called class
            if (t.receiver() instanceof Literal(Object cls)) c.aload(0).aload(callee).ldc((String) cls).aload(receiver).aload(1)
                    .invokevirtual(CTX,"prepareStatic",sig(CD_void,CALLABLE,CD_String,OBJ,OBJ));
            else c.aload(0).aload(callee).aload(dynamic).aload(receiver)
                    .invokevirtual(CTX,"prepareDynamicStatic",sig(CD_void,CALLABLE,CD_Object,OBJ));
        }
        if (t.kind() == Dispatch.DYNAMIC
                || (t.kind() == Dispatch.METHOD && (t.name() == null || t.name().equalsIgnoreCase("__invoke") || t.name().equalsIgnoreCase("bindTo")))) {
            Label other = c.newLabel();
            c.aload(dynamic).instanceOf(CLOSURE).ifeq(other).aload(frame).aload(dynamic).checkcast(CLOSURE)
                    .putfield(FRAME,"nextClosure",CLOSURE).labelBinding(other);
        }
        boolean wantRef = call == refWantCall;
        if (wantRef) emitSetWantReturnRef(callee);
        directFrameCall(t, callee);
        c.aload(callee).aload(0).aload(receiver);
        if (sent.length <= 3) for (int slot : sent) slots.loadTemp(slot);
        else slots.arguments(sent);
        slots.moveArguments(callee, sent, B1Analysis.framelessCall(call),
                B1Analysis.ownedCall(call.args(), fragments.plainThis, arrayCvs,
                        facts.defined() != null && currentBlock >= 0 ? facts.defined()[currentBlock] : null));
        if (sent.length <= 3) {
            boolean frameless = t.kind() == Dispatch.FUNCTION && sent.length > 0 && sent.length < 3 && t.name().equalsIgnoreCase("implode");
            c.invokevirtual(CALLABLE,(frameless ? "invokeFrameless" : "invoke") + sent.length,fixed(sent.length));
        } else c.invokevirtual(CALLABLE,"invoke",sig(CD_Object,CTX,OBJ,ARGS));
        if (wantRef) c.aload(0).iconst_0().invokevirtual(CTX, "wantReturnRef", sig(CD_void, CD_boolean));
        if (t.kind() == Dispatch.CONSTRUCTOR) {
            c.goto_(done).labelBinding(noCtor).aconst_null().labelBinding(done);
            slots.constructed(((StoreTemp) t.receiver()).id());
        }
    }

    /** f()[0]: dimensions of a call's result, which a reference to is the call's own if it returns by reference. */
    private static boolean heldCallDim(Prepared p) {
        int held = heldRoot(p.result());
        return held >= 0 && p.result() instanceof Dim
                && p.operands().stream().anyMatch(t -> t.id() == held && t.value() instanceof Call);
    }

    private static boolean isPlaceAddressable(Expr e) {
        return switch (e) {
            case Read _, Property _, NamedProperty _, StaticProperty _ -> true;
            case GlobalVar g -> g.name() != null;
            case Dim d -> isPlaceAddressable(d.base());
            case Prepared p -> isPlaceAddressable(p.result()) || heldCallDim(p);
            case StoreTemp t -> t.value() instanceof Dim d && isPlaceAddressable(d);
            default -> false;
        };
    }

    private static Call unwrapDirectCall(Expr e) {
        if (e instanceof Call call) return call;
        if (e instanceof StoreTemp st && st.value() instanceof Call call) return call;
        return null;
    }

    private void emitSetWantReturnRef(int callee) {
        if (refWantCallee >= 0) {
            Label skip = c.newLabel();
            c.aload(refWantCallee).ifnull(skip)
                    .aload(refWantCallee).loadConstant(refWantArgIndex).invokevirtual(CALLABLE, "byRef", sig(CD_boolean, CD_int)).ifeq(skip)
                    .aload(0).aload(callee).invokevirtual(CTX, "wantReturnRef", sig(CD_void, CALLABLE))
                    .labelBinding(skip);
        } else {
            c.aload(0).aload(callee).invokevirtual(CTX, "wantReturnRef", sig(CD_void, CALLABLE));
        }
    }

    private void emitConstNew(ConstNew cn) {
        line(cn.at().line());
        String owner = f.owner() == null ? null : lower(f.owner());
        List<ConstArg> args = cn.args();
        if (args.isEmpty()) {
            c.aload(0).ldc(cn.className());
            if (owner == null) c.aconst_null(); else c.ldc(owner);
            c.invokevirtual(CTX, "constNew0", sig(OBJ, CD_String, CD_String));
            return;
        }
        int n = args.size();
        boolean hasNamed = false, hasUnpack = false, allLiteral = true;
        for (int i = 0; i < n; i++) {
            ConstArg a = args.get(i);
            if (a.name() != null) hasNamed = true;
            if (a.unpack()) hasUnpack = true;
            if (!(a.value() instanceof Literal)) allLiteral = false;
        }
        if (allLiteral) {
            c.aload(0).aload(0).ldc(cn.className());
            if (owner == null) c.aconst_null(); else c.ldc(owner);
            c.invokevirtual(CTX, "constNewAlloc", sig(OBJ, CD_String, CD_String));
            c.loadConstant(n).anewarray(CD_Object);
            for (int i = 0; i < n; i++) {
                c.dup().loadConstant(i);
                expr(args.get(i).value());
                c.aastore();
            }
        } else {
            int objLocal = ref();
            int vals = ref();
            c.aload(0).ldc(cn.className());
            if (owner == null) c.aconst_null(); else c.ldc(owner);
            c.invokevirtual(CTX, "constNewAlloc", sig(OBJ, CD_String, CD_String)).astore(objLocal);
            c.loadConstant(n).anewarray(CD_Object).astore(vals);
            Label tryStart = c.newBoundLabel(), tryEnd = c.newLabel(), catchAll = c.newLabel(), done = c.newLabel();
            for (int i = 0; i < n; i++) {
                ConstArg a = args.get(i);
                c.aload(vals).loadConstant(i);
                expr(a.value());
                if (!B1Analysis.owned(a.value()) && !B1Analysis.uncounted(a.value(), Set.of(), Set.of())) {
                    c.invokestatic(OBJ, "retain", sig(CD_Object, CD_Object));
                }
                c.aastore();
            }
            c.labelBinding(tryEnd).goto_(done);
            c.labelBinding(catchAll);
            int ex = ref();
            c.astore(ex).aload(0).aload(objLocal).aload(vals).aload(ex)
                    .invokevirtual(CTX, "releaseConstNewArgs", sig(CD_Throwable, OBJ, ARGS, CD_Throwable)).athrow();
            c.labelBinding(done).exceptionCatchAll(tryStart, tryEnd, catchAll);
            c.aload(0).aload(objLocal).aload(vals);
        }
        if (hasNamed) {
            c.loadConstant(n).anewarray(CD_String);
            for (int i = 0; i < n; i++) {
                if (args.get(i).name() != null) c.dup().loadConstant(i).ldc(args.get(i).name()).aastore();
            }
        } else {
            c.aconst_null();
        }
        if (hasUnpack) {
            c.loadConstant(n).newarray(TypeKind.BOOLEAN);
            for (int i = 0; i < n; i++) {
                if (args.get(i).unpack()) c.dup().loadConstant(i).iconst_1().bastore();
            }
        } else {
            c.aconst_null();
        }
        c.invokevirtual(CTX, "constNewConstruct", sig(OBJ, OBJ, ARGS, CD_String.arrayType(), CD_boolean.arrayType()));
    }

    private void emitBindRefSource(Expr source, int srcLocal) {
        if (isPlaceAddressable(source)) {
            refPlace(source, false);
            c.astore(srcLocal);
            return;
        }
        Call innerCall = unwrapDirectCall(source);
        if (innerCall != null) {
            Call prevCall = refWantCall;
            int prevCallee = refWantCallee;
            int prevIdx = refWantArgIndex;
            refWantCall = innerCall;
            refWantCallee = -1;
            refWantArgIndex = -1;
            expr(source);
            refWantCall = prevCall;
            refWantCallee = prevCallee;
            refWantArgIndex = prevIdx;
            c.astore(srcLocal);
            return;
        }
        expr(source);
        c.astore(srcLocal);
    }

    private void emitBindRef(Expr target, Expr source, boolean asValue) {
        boolean emitNotice = !isPlaceAddressable(source) && unwrapDirectCall(source) != null;
        if (target instanceof Read(int id)) {
            if (isPlaceAddressable(source)) {
                slots.bindCv(id, () -> refPlace(source, false));
                if (asValue) slots.quietCv(id);
                return;
            }
            if (slots instanceof Frame) {
                int src = ref();
                emitBindRefSource(source, src);
                frameCtx();
                c.loadConstant(id).aload(src).loadConstant(emitNotice ? 1 : 0)
                        .invokevirtual(FRAME, "bindOrWrite", sig(CD_void, CTX, CD_int, CD_Object, CD_boolean));
                if (asValue) slots.quietCv(id);
                return;
            }
            int src = ref();
            emitBindRefSource(source, src);
            Label notRef = c.newLabel(), done = c.newLabel();
            c.aload(src).instanceOf(REF).ifeq(notRef);
            slots.bindCv(id, () -> c.aload(src).checkcast(REF));
            c.goto_(done).labelBinding(notRef);
            if (emitNotice) c.aload(0).invokevirtual(CTX, "assignRefNotice", sig(CD_void));
            slots.writeCv(id, () -> c.aload(src));
            c.labelBinding(done);
            if (asValue) slots.quietCv(id);
            return;
        }
        Expr unwrapped = target;
        if (unwrapped instanceof Prepared p) {
            for (StoreTemp op : p.operands()) { expr(op); c.pop(); }
            unwrapped = p.result();
        }
        switch (unwrapped) {
            case Property(Expr recv, String propName) -> {
                int r = ref(), src = ref();
                writeReceiver(recv); c.astore(r);
                emitBindRefSource(source, src);
                c.aload(0).aload(r).ldc(propName).aload(src).loadConstant(emitNotice ? 1 : 0)
                        .invokevirtual(CTX, "bindPropertyRef", sig(CD_Object, CD_Object, CD_String, CD_Object, CD_boolean));
            }
            case NamedProperty(Expr recv, Expr propName, _) -> {
                int r = ref(), n = ref(), src = ref();
                writeReceiver(recv); c.astore(r);
                expr(propName); c.astore(n);
                emitBindRefSource(source, src);
                c.aload(0).aload(r).aload(n).aload(src).loadConstant(emitNotice ? 1 : 0)
                        .invokevirtual(CTX, "bindNamedPropertyRef", sig(CD_Object, CD_Object, CD_Object, CD_Object, CD_boolean));
            }
            case StaticProperty sp -> {
                int cls = ref(), prop = ref(), src = ref();
                if (sp.owner() != null) c.ldc(sp.owner()); else expr(sp.dynamicOwner());
                c.astore(cls);
                if (sp.name() != null) c.ldc(sp.name()); else expr(sp.dynamicName());
                c.astore(prop);
                emitBindRefSource(source, src);
                c.aload(0).aload(cls).aload(prop).aload(src).loadConstant(emitNotice ? 1 : 0)
                        .invokevirtual(CTX, "bindStaticPropertyRef", sig(CD_Object, CD_Object, CD_Object, CD_Object, CD_boolean));
            }
            case GlobalVar(Expr name, _, boolean local) -> {
                int n = ref(), src = ref();
                expr(name); c.astore(n);
                emitBindRefSource(source, src);
                c.aload(0).aload(n).aload(src).loadConstant(emitNotice ? 1 : 0)
                        .invokevirtual(CTX, local ? "bindLocalRef" : "bindGlobalRef", sig(CD_Object, CD_Object, CD_Object, CD_boolean));
            }
            case Dim(Expr base, Expr key, _) -> {
                int b = ref(), k = ref(), src = ref();
                boolean append = key == null;
                place(base); c.astore(b);
                if (append) c.aconst_null(); else expr(key);
                c.astore(k);
                emitBindRefSource(source, src);
                c.aload(0).aload(b).aload(k).loadConstant(append ? 1 : 0).aload(src).loadConstant(emitNotice ? 1 : 0)
                        .invokevirtual(CTX, "bindDimRef", sig(CD_Object, REF, CD_Object, CD_boolean, CD_Object, CD_boolean));
            }
            default -> throw new IllegalStateException("unsupported BindRef target: " + target);
        }
        if (!asValue) c.pop();
    }

    private void emitReturnByRef(Expr value) {
        String rt = null;
        if (value instanceof CheckedReturn(Expr inner, boolean missing)) {
            if (missing) {
                frameCtx(); c.ldc(f.returnType()).aconst_null().iconst_1()
                        .invokevirtual(FRAME, "checkReturn", sig(CD_Object, CTX, CD_String, CD_Object, CD_boolean))
                        .astore(result);
                return;
            }
            rt = f.returnType();
            value = inner;
        }
        if (value == null) {
            frameCtx(); c.aconst_null();
            if (rt == null) c.aconst_null(); else c.ldc(rt);
            c.iconst_0().invokevirtual(FRAME, "returnByRefValue", sig(CD_Object, CTX, CD_Object, CD_String, CD_boolean))
                    .astore(result);
            return;
        }
        if (value instanceof Prepared(List<StoreTemp> operands, Expr result) && unwrapDirectCall(result) != null) {
            // return $x |> f(...): the call, its operand evaluated first, hands its reference on
            for (StoreTemp operand : operands) { expr(operand); c.pop(); }
            value = result;
        }
        if (isPlaceAddressable(value)) {
            frameCtx(); refPlace(value, false);
            if (rt == null) c.aconst_null(); else c.ldc(rt);
            c.invokevirtual(FRAME, "returnByRefPlace", sig(CD_Object, CTX, REF, CD_String)).astore(result);
            return;
        }
        Call innerCall = unwrapDirectCall(value);
        if (innerCall != null) {
            Call prevCall = refWantCall;
            int prevCallee = refWantCallee;
            int prevIdx = refWantArgIndex;
            refWantCall = innerCall;
            refWantCallee = -1;
            refWantArgIndex = -1;
            frameCtx();
            expr(value);
            if (value instanceof StoreTemp(int tempId, _)) slots.forgetTemp(tempId);
            refWantCall = prevCall;
            refWantCallee = prevCallee;
            refWantArgIndex = prevIdx;
            if (rt == null) c.aconst_null(); else c.ldc(rt);
            c.invokevirtual(FRAME, "returnByRefCall", sig(CD_Object, CTX, CD_Object, CD_String)).astore(result);
            return;
        }
        frameCtx();
        expr(value);
        if (rt == null) c.aconst_null(); else c.ldc(rt);
        c.iconst_0().invokevirtual(FRAME, "returnByRefValue", sig(CD_Object, CTX, CD_Object, CD_String, CD_boolean))
                .astore(result);
    }

    // ================================================================ slot strategies

    /** Where a body keeps its CVs and temporaries, how it enters and leaves the function and where its current
     * line lives. The shared emitter decides what each PHP operation does and in which order it evaluates its
     * operands; a strategy emits only the slot accesses, running the operand code it is given in its place. */
    abstract sealed class SlotStrategy permits Frame, JvmLocal {
        // ---- function entry and exit
        /** The prologue up to the entry block; false when it completed the method itself (an unstarted
         * generator's creation, a region dispatch loop). */
        abstract boolean prologue(ClassDesc cls, String dispatcher);
        /** The Enter block: arguments into parameters (defaults, type checks) and captures. */
        abstract void bind();
        /** The Leave block: releases the CVs, unlinks the call and returns its result or throws. */
        abstract void leave();
        /** A LineStores flush: stores the current line where PHP observes it (into b, below the transform). */
        abstract void storeLine(CodeBuilder b, int line);
        /** Before each block's code. */
        void enterBlock(int label) {}
        /** After the blocks and their handlers. */
        void epilogue() {}

        // ---- CVs (each push leaves one value on the stack)
        /** Pushes CV id (an undefined one warns and reads as null). */
        abstract void readCv(int id);
        /** Pushes CV id for an arrow function's implicit capture: its value, or B1Frame.UNDEF when undefined (no
         * warning; the capture is skipped). */
        abstract void implicitCv(int id);
        /** Pushes CV id without the undefined-variable warning. */
        abstract void quietCv(int id);
        /** Writes the value pushed by value into CV id (a statement). */
        abstract void writeCv(int id, Runnable value);
        void writeCv(int id, Expr expr, Runnable value) { writeCv(id, value); }
        /** $id = value as an expression: pushes the assigned value. */
        abstract void assignCv(int id, Runnable value);
        void assignCv(int id, Expr expr, Runnable value) { assignCv(id, value); }
        /** $id op= value as an expression (value is the computed Binary): pushes the new value. */
        abstract void updateCv(int id, Runnable value);
        /** ++$id, $id++, --$id or $id--: pushes the expression's value. */
        abstract void incrementCv(int id, boolean up, boolean prefix);
        /** Pushes CV id's binding (B1Ref), boxing the CV into it first. */
        abstract void placeCv(int id);
        /** Pushes CV id's binding for a read-write fetch (an undefined CV warns). */
        abstract void placeRW(int id);
        /** Pushes a PHP reference to CV id (a by-reference capture). */
        abstract void referenceCv(int id);
        /** $id =& place, with place pushing the source binding. */
        abstract void bindCv(int id, Runnable place);
        /** global $id. */
        abstract void globalCv(int id);
        /** static $id = init: the CV binds to the function's static slot; init runs when the slot was just created. */
        abstract void staticCv(int id, Expr init);
        /** unset($id). */
        abstract void unsetCv(int id);
        /** A matched catch: the pending exception moves into CV id. */
        abstract void catchCv(int id);

        // ---- temporaries
        /** Stores the value pushed by value into temporary id (owned: it already holds a reference) and leaves
         * the stored value on the stack. */
        abstract void storeTemp(int id, boolean owned, Runnable value);
        /** The new array on the stack is temporary id's own value while its items are added; stays on the stack. */
        abstract void holdArray(int id);
        abstract void loadTemp(int id);
        /** Temporary id's value was handed over (it stays on the stack): the slot forgets it unreleased. */
        abstract void forgetTemp(int id);
        /** Releases the temporaries (unwind: on an exceptional exit, chaining what they throw to pending). */
        abstract void release(ReleaseTemps temps, boolean unwind);

        // ---- foreach
        /** The iterator of each over its source (the block's line is set, its cleanup follows). */
        abstract void startEach(Each each);
        /** The next element into the value (and key) CVs, or a jump to end. */
        abstract void nextEach(Each each, int end);

        // ---- calls
        /** Pushes a by-reference-capable argument: a reference when the callee takes parameter index by
         * reference, else the variable's value. */
        abstract void sendVariable(Expr value, int index, int callee);
        /** Before the call: the frame learns which temporaries carry the arguments. */
        abstract void registerOutgoing(int callee, int[] sent);
        /** Pushes the arguments of a call with more than three as an array. */
        abstract void arguments(int[] sent);
        /** After the arguments are pushed: the callee may take them over (a generated one, or a builtin unless php-src
         * compiles the call frameless, B1Analysis.framelessCall). owned: a sent value may be held by its send
         * temporary alone (B1Analysis.ownedCall), so a pure leaf takes them over too. */
        abstract void moveArguments(int callee, int[] sent, boolean frameless, boolean owned);
        /** Before a constructor call: the leading operands of constructed's protocol (the receiver follows). */
        abstract void constructing(int receiverTemp);
        /** After a constructor call (the receiver and the call's result or null are on the stack). */
        abstract void constructed(int receiverTemp);
    }

    /** CVs and temporaries in the B1Frame's slots, addressed by index. A frame function's run (a fast function's
     * fiber body's too), a generator's resume body, and the outlined regions and fragments (which get the frame passed).
     * When {@link #hasFacts} is true (non-generator, non-fiber-body functions without dynamic CV access), static facts
     * elide RC/frame overhead on scalar/uncounted temporaries, definitely-assigned CVs, and scalar/non-boxable CVs. */
    final class Frame extends SlotStrategy {
        final boolean hasFacts;
        final Set<Integer> counted, frozenTemps, usedTemps, boxable;
        final BitSet[] defined;
        /** The CVs definitely assigned at the start of the current block. */
        BitSet here = new BitSet();

        Frame(Facts facts) {
            this.hasFacts = facts != Facts.NONE;
            this.counted = facts.counted();
            this.frozenTemps = facts.frozenTemps();
            this.usedTemps = facts.usedTemps();
            if (hasFacts && !facts.dimWritten().isEmpty()) {
                Set<Integer> all = new java.util.HashSet<>(facts.boxable());
                all.addAll(facts.dimWritten());
                this.boxable = Set.copyOf(all);
            } else {
                this.boxable = facts.boxable();
            }
            this.defined = facts.defined();
        }

        boolean rcTemp(int id) { return !hasFacts || (counted.contains(id) && !frozenTemps.contains(id)); }
        boolean usedTemp(int id) { return !hasFacts || usedTemps.contains(id); }
        boolean plain(int id) { return hasFacts && !boxable.contains(id) && here.get(id); }

        @Override void enterBlock(int label) { here = defined == null ? new BitSet() : defined[label]; }

        @Override boolean prologue(ClassDesc cls, String dispatcher) {
            if (chunk != null) {
                c.aload(frame).getfield(FRAME,"result",CD_Object).astore(result);
                c.aload(frame).getfield(FRAME,"pending",CD_Throwable).astore(pending);
                initKept();
                if (chunk.end() - chunk.first() > 1) {
                    List<SwitchCase> cases = new ArrayList<>();
                    for (int i = chunk.first(); i < chunk.end(); i++) cases.add(SwitchCase.of(i,labels[i]));
                    c.aload(frame).getfield(FRAME,"pc",CD_int).tableswitch(chunk.first(),chunk.end()-1,labels[chunk.first()],cases);
                }
                return true;
            }
            attributedEntry();
            c.aload(0).aload(2).loadConstant(cfg.tempCount())
                    .loadConstant(f.fileBody() ? 1 : 0)
                    .invokevirtual(CTX,"enter",sig(FRAME,CALLABLE,CD_int,CD_boolean)).astore(frame);
            if (B1Analysis.usesCalledClass(f)) c.aload(0).aload(frame).aload(1).invokevirtual(CTX,"takeCalled",sig(CD_void,FRAME,OBJ));
            else if (f.owner() != null && !f.isStatic()) c.aload(frame).aload(1).putfield(FRAME,"calledThis",OBJ);
            lines.active = true;
            if (f.generator()) {
                // The entry block binds arguments and captures synchronously, even for an
                // unstarted generator. PHP starts the body only on its first iteration.
                c.aload(frame).loadConstant(cfg.entry()).putfield(FRAME,"pc",CD_int);
                B1CfgLayout.step(c, cls, dispatcher, frame, fragments.threeArgs);
                c.aload(0).aload(1).aload(2).aload(frame)
                        .invokestatic(GENERATOR,"create",sig(GENERATOR,CD_int,CTX,OBJ,CALLABLE,FRAME)).areturn();
                return false;
            }
            fallthrough();
            c.astore(result).aconst_null().astore(pending);
            if (dispatcher != null) {
                c.aload(frame).aload(result).putfield(FRAME,"result",CD_Object);
                c.aload(frame).loadConstant(cfg.entry()).putfield(FRAME,"pc",CD_int);
                Label loop = c.newBoundLabel();
                c.aload(frame); B1CfgLayout.step(c, cls, dispatcher, frame, fragments.threeArgs);
                c.dup_x1().putfield(FRAME,"pc",CD_int).ifne(loop);
                frameCtx(); c.aload(frame).getfield(FRAME,"pending",CD_Throwable)
                        .aload(frame).getfield(FRAME,"result",CD_Object)
                        .invokevirtual(FRAME,"leave",sig(CD_Object,CTX,CD_Throwable,CD_Object)).areturn();
                return false;
            }
            allocateLongs();
            initKept();
            fallInto = cfg.entry();
            return true;
        }

        @Override void bind() {
            line(f.at().line());
            frameCtx();
            c.aload(2).aload(3).aload(4).aload(5);
            if (fragments.threeArgs) c.aload(6).invokevirtual(FRAME,"bindArguments",
                    sig(CD_void,CTX,CALLABLE,ARGS,CD_Object,CD_Object,CD_Object));
            else c.invokevirtual(FRAME,"bindArguments",
                    sig(CD_void,CTX,CALLABLE,ARGS,CD_Object,CD_Object));
            int required = f.requiredParams();
            // A fragment's helpers are frame bodies too.
            if (fragment) range(CALLABLE,2,0,f.params().size(),1,(body,i,ignored) -> body.frameSlots().parameter(i,required));
            else for (int i = 0; i < f.params().size(); i++) parameter(i,required);
            if (fragment) range(CALLABLE,2,0,f.captures().size(),4,(body,i,ignored) -> body.frameSlots().bindCapture(i));
            else for (int i = 0; i < f.captures().size(); i++) bindCapture(i);
        }

        void bindCapture(int i) {
            frameCtx(); c.loadConstant(f.captures().get(i).inner()).loadConstant(i)
                    .invokevirtual(FRAME,"bindCapture",sig(CD_void,CTX,CD_int,CD_int));
        }

        private void emitDefaultWrite(int i, Expr defaultValue) {
            frameCtx(); c.loadConstant(i); emitConstExpr(defaultValue);
            int defaultSlot = -1;
            if (B1Analysis.owned(defaultValue)) {
                defaultSlot = ref();
                c.dup().astore(defaultSlot);
            }
            c.invokevirtual(FRAME,"write",sig(CD_void,CTX,CD_int,CD_Object));
            if (defaultSlot >= 0) c.aload(0).aload(defaultSlot).invokestatic(OBJ,"release",sig(CD_void,CTX,CD_Object));
        }

        void parameter(int i, int required) {
            Param p = f.params().get(i);
            line(p.at().line());
            if (p.variadic()) {
                frameCtx(); c.loadConstant(i);
                if (p.type() == null) c.invokevirtual(FRAME,"bindVariadic",sig(CD_void,CTX,CD_int));
                else { c.ldc(p.type()); c.invokevirtual(FRAME,"bindVariadicTyped",sig(CD_void,CTX,CD_int,CD_String)); }
                return;
            }
            Label checked = c.newLabel();
            boolean hasDefault = p.defaultValue() != null;
            if (hasDefault) {
                if (p.type() == null || p.type().equals("mixed")) {
                    c.aload(frame).loadConstant(i).invokevirtual(FRAME,"supplied",sig(CD_boolean,CD_int)).ifne(checked);
                    emitDefaultWrite(i, p.defaultValue());
                    c.labelBinding(checked);
                    return;
                }
                Label given = c.newLabel();
                c.aload(frame).loadConstant(i).invokevirtual(FRAME,"supplied",sig(CD_boolean,CD_int)).ifne(given);
                emitDefaultWrite(i, p.defaultValue());
                c.goto_(checked).labelBinding(given);
            }
            if (p.type() == null || p.type().equals("mixed")) {
                c.aload(frame).loadConstant(i).invokevirtual(FRAME,"supplied",sig(CD_boolean,CD_int)).ifne(checked);
            } else if (hasFacts && !p.byRef() && B1Analysis.simpleType(p.type())) {
                c.aload(frame).loadConstant(i).invokevirtual(FRAME,"readDefined",sig(CD_Object,CD_int))
                        .instanceOf(simpleTypeDesc(p.type())).ifne(checked);
            } else if (hasFacts && !p.byRef() && B1Analysis.nullableSimpleType(p.type())) {
                Label needCheck = hasDefault ? null : c.newLabel();
                if (needCheck != null) c.aload(frame).loadConstant(i).invokevirtual(FRAME,"supplied",sig(CD_boolean,CD_int)).ifeq(needCheck);
                int val = ref();
                c.aload(frame).loadConstant(i).invokevirtual(FRAME,"readDefined",sig(CD_Object,CD_int)).astore(val);
                c.aload(val).ifnull(checked);
                c.aload(val).instanceOf(simpleTypeDesc(p.type().substring(1))).ifne(checked);
                if (needCheck != null) c.labelBinding(needCheck);
            }
            int fixedCount = f.params().size() - (!f.params().isEmpty() && f.params().getLast().variadic() ? 1 : 0);
            frameCtx(); c.loadConstant(i).loadConstant(required).loadConstant(fixedCount);
            if (p.type() == null) c.aconst_null(); else c.ldc(p.type());
            c.invokevirtual(FRAME,"checkParameter",sig(CD_void,CTX,CD_int,CD_int,CD_int,CD_String));
            c.labelBinding(checked);
        }

        @Override void leave() {
            frameCtx();
            c.aload(pending).aload(result).invokevirtual(FRAME,"leave",sig(CD_Object,CTX,CD_Throwable,CD_Object)).areturn();
        }
        @Override void storeLine(CodeBuilder b, int line) { b.aload(frame).loadConstant(line).putfield(FRAME,"line",CD_int); }

        @Override void readCv(int id) {
            if (plain(id)) {
                c.aload(frame).loadConstant(id).invokevirtual(FRAME,"readDefined",sig(CD_Object,CD_int));
                return;
            }
            if (deferredCv) diagnosticBoundary = true;
            frameCtx(); c.loadConstant(id).invokevirtual(FRAME,deferredCv ? "readDeferred" : "read",sig(CD_Object,CTX,CD_int));
        }
        @Override void quietCv(int id) {
            if (hasFacts && !boxable.contains(id)) {
                c.aload(frame).loadConstant(id).invokevirtual(FRAME,"readDefined",sig(CD_Object,CD_int));
                return;
            }
            frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"quiet",sig(CD_Object,CTX,CD_int));
        }
        @Override void implicitCv(int id) {
            if (plain(id)) {
                c.aload(frame).loadConstant(id).invokevirtual(FRAME,"readDefined",sig(CD_Object,CD_int));
                return;
            }
            frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"implicit",sig(CD_Object,CTX,CD_int));
        }
        @Override void writeCv(int id, Expr expr, Runnable value) {
            if (hasFacts && scalarCvs.contains(id)) {
                c.aload(frame).loadConstant(id); value.run();
                c.invokevirtual(FRAME,"writeScalar",sig(CD_void,CD_int,CD_Object));
                return;
            }
            if (hasFacts && !boxable.contains(id)) {
                boolean mayAssigned = cvMayBeAssigned(id, expr);
                if (B1Analysis.uncounted(expr, scalarCvs, scalarMethods)) {
                    if (mayAssigned) {
                        frameCtx(); c.loadConstant(id); value.run();
                        c.invokevirtual(FRAME,"writeUncounted",sig(CD_void,CTX,CD_int,CD_Object));
                    } else {
                        c.aload(frame).loadConstant(id); value.run();
                        c.invokevirtual(FRAME,"writeScalar",sig(CD_void,CD_int,CD_Object));
                    }
                    return;
                }
                if (mayAssigned) {
                    frameCtx(); c.loadConstant(id); value.run();
                    c.invokevirtual(FRAME,"writePlain",sig(CD_void,CTX,CD_int,CD_Object));
                } else {
                    c.aload(frame).loadConstant(id); value.run();
                    c.invokevirtual(FRAME,"writePlainFirst",sig(CD_void,CD_int,CD_Object));
                }
                return;
            }
            writeCv(id, value);
        }
        @Override void writeCv(int id, Runnable value) {
            if (hasFacts && scalarCvs.contains(id)) {
                c.aload(frame).loadConstant(id); value.run();
                c.invokevirtual(FRAME,"writeScalar",sig(CD_void,CD_int,CD_Object));
                return;
            }
            frameCtx(); c.loadConstant(id); value.run();
            c.invokevirtual(FRAME,"write",sig(CD_void,CTX,CD_int,CD_Object));
        }
        @Override void assignCv(int id, Expr expr, Runnable value) {
            if (hasFacts && scalarCvs.contains(id)) {
                c.aload(frame).loadConstant(id); value.run();
                c.invokevirtual(FRAME,"assignScalar",sig(CD_Object,CD_int,CD_Object));
                return;
            }
            if (hasFacts && !boxable.contains(id) && B1Analysis.uncounted(expr, scalarCvs, scalarMethods)) {
                if (cvMayBeAssigned(id, expr)) {
                    frameCtx(); c.loadConstant(id); value.run();
                    c.invokevirtual(FRAME,"assignUncounted",sig(CD_Object,CTX,CD_int,CD_Object));
                } else {
                    c.aload(frame).loadConstant(id); value.run();
                    c.invokevirtual(FRAME,"assignScalar",sig(CD_Object,CD_int,CD_Object));
                }
                return;
            }
            assignCv(id, value);
        }
        @Override void assignCv(int id, Runnable value) {
            if (hasFacts && scalarCvs.contains(id)) {
                c.aload(frame).loadConstant(id); value.run();
                c.invokevirtual(FRAME,"assignScalar",sig(CD_Object,CD_int,CD_Object));
                return;
            }
            frameCtx(); c.loadConstant(id); value.run();
            c.invokevirtual(FRAME,"assign",sig(CD_Object,CTX,CD_int,CD_Object));
        }
        @Override void updateCv(int id, Runnable value) {
            if (hasFacts && scalarCvs.contains(id)) {
                c.aload(frame).loadConstant(id); value.run();
                c.invokevirtual(FRAME,"assignScalar",sig(CD_Object,CD_int,CD_Object));
                return;
            }
            frameCtx(); c.loadConstant(id); value.run();
            int saved = ref(); c.dup().astore(saved).invokevirtual(FRAME,"write",sig(CD_void,CTX,CD_int,CD_Object)).aload(saved);
        }
        @Override void incrementCv(int id, boolean up, boolean prefix) {
            frameCtx(); c.loadConstant(id).loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                    .invokevirtual(FRAME,"increment",sig(CD_Object,CTX,CD_int,CD_boolean,CD_boolean));
        }
        @Override void placeCv(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"place",sig(REF,CTX,CD_int)); }
        @Override void placeRW(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"placeRW",sig(REF,CTX,CD_int)); }
        @Override void referenceCv(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"reference",sig(REF,CTX,CD_int)); }
        @Override void bindCv(int id, Runnable place) {
            frameCtx(); c.loadConstant(id); place.run();
            c.invokevirtual(FRAME,"bind",sig(CD_void,CTX,CD_int,REF));
        }
        @Override void globalCv(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"bindGlobal",sig(CD_void,CTX,CD_int)); }
        @Override void staticCv(int id, Expr init) {
            Label bound = c.newLabel();
            frameCtx(); c.loadConstant(id).aload(2).invokevirtual(FRAME,"bindStatic",sig(CD_boolean,CTX,CD_int,CALLABLE)).ifeq(bound);
            if (init != null) writeCv(id, () -> expr(init));
            c.labelBinding(bound);
        }
        @Override void unsetCv(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"unset",sig(CD_void,CTX,CD_int)); }
        @Override void catchCv(int id) {
            frameCtx();
            c.loadConstant(id).aload(pending).checkcast(THROWN)
                    .invokevirtual(FRAME,"takeException",sig(CD_void,CTX,CD_int,THROWN))
                    .aconst_null().astore(pending);
        }

        @Override void storeTemp(int id, boolean owned, Runnable value) {
            if (!usedTemp(id)) {
                value.run();
                return;
            }
            if (owned || !rcTemp(id)) {
                c.aload(frame).loadConstant(id); value.run();
                c.invokevirtual(FRAME,"putTemp",sig(CD_Object,CD_int,CD_Object));
                return;
            }
            frameCtx(); c.loadConstant(id); value.run();
            c.iconst_0().invokevirtual(FRAME,"storeTemp",sig(CD_Object,CTX,CD_int,CD_Object,CD_boolean));
        }
        @Override void holdArray(int id) {
            int partial = ref();
            c.astore(partial);
            storeTemp(id, true, () -> c.aload(partial));
            c.checkcast(ARRAY);
        }
        @Override void loadTemp(int id) { c.aload(frame).loadConstant(id).invokevirtual(FRAME,"temp",sig(CD_Object,CD_int)); }
        @Override void forgetTemp(int id) {
            if (rcTemp(id)) c.aload(frame).loadConstant(id).invokevirtual(FRAME,"forgetTemp",sig(CD_void,CD_int));
        }
        @Override void release(ReleaseTemps temps, boolean unwind) {
            int[] ids = hasFacts
                    ? temps.slots().stream().mapToInt(ReleaseTemp::id).filter(this::rcTemp).toArray()
                    : temps.slots().stream().mapToInt(ReleaseTemp::id).toArray();
            if (ids.length == 0) return;
            if (ids.length > 6) {
                frameCtx();
                indices(ids);
                if (unwind) c.aload(pending).invokevirtual(FRAME,"unwindAll",sig(CD_Throwable,CTX,INTS,CD_Throwable)).astore(pending);
                else c.invokevirtual(FRAME,"releaseAll",sig(CD_void,CTX,INTS));
                return;
            }
            for (int id : ids) {
                frameCtx(); c.loadConstant(id);
                if (unwind) c.aload(pending).invokevirtual(FRAME,"unwindTemp",sig(CD_Throwable,CTX,CD_int,CD_Throwable)).astore(pending);
                else c.invokevirtual(FRAME,"releaseTemp",sig(CD_void,CTX,CD_int));
            }
        }

        @Override void startEach(Each each) {
            frameCtx(); c.loadConstant(each.iterator());
            if (each.source().value() instanceof ByReference(Expr source)) {
                refPlace(source,true);
                c.invokevirtual(FRAME,"startEachRef",sig(CD_void,CTX,CD_int,REF));
            } else {
                expr(each.source().value());
                c.invokevirtual(FRAME,"startEach",sig(CD_void,CTX,CD_int,CD_Object));
            }
        }
        @Override void nextEach(Each each, int end) {
            frameCtx(); c.loadConstant(each.iterator()).loadConstant(each.key()).loadConstant(each.value())
                    .invokevirtual(FRAME,"nextEach",sig(CD_boolean,CTX,CD_int,CD_int,CD_int)).ifeq(target(end));
        }

        @Override void sendVariable(Expr value, int index, int callee) {
            if (value instanceof Read local) {
                frameCtx(); c.loadConstant(local.local()).aload(callee).loadConstant(index)
                        .invokevirtual(FRAME,"send",sig(CD_Object,CTX,CD_int,CALLABLE,CD_int));
                return;
            }
            Label byValue = c.newLabel(), done = c.newLabel();
            c.aload(callee).ifnull(byValue);
            if (!fragment) c.aload(callee).getfield(CALLABLE,"hasByRef",CD_boolean).ifeq(byValue);
            c.aload(callee).loadConstant(index).invokevirtual(CALLABLE,"byRef",sig(CD_boolean,CD_int)).ifeq(byValue);
            place(value); c.aload(0).invokevirtual(REF,"asReference",sig(REF,CTX)).goto_(done).labelBinding(byValue);
            expr(value); c.labelBinding(done);
        }
        private boolean hasRcSend(int[] sent) {
            if (!hasFacts) return sent.length > 0;
            for (int slot : sent) if (rcTemp(slot)) return true;
            return false;
        }
        @Override void registerOutgoing(int callee, int[] sent) {
            if (!hasFacts) {
                if (sent.length > 2) {
                    c.aload(frame).aload(callee); indices(sent);
                    c.invokevirtual(FRAME,"outgoingAll",sig(CD_void,CALLABLE,INTS));
                } else for (int i = 0; i < sent.length; i++) {
                    c.aload(frame).aload(callee).loadConstant(i).loadConstant(sent[i])
                            .invokevirtual(FRAME,"outgoing",sig(CD_void,CALLABLE,CD_int,CD_int));
                }
                return;
            }
            int rcCount = 0;
            for (int slot : sent) if (rcTemp(slot)) rcCount++;
            if (rcCount == 0) return;
            if (rcCount > 2) {
                c.aload(frame).aload(callee); indices(sent);
                c.invokevirtual(FRAME,"outgoingAll",sig(CD_void,CALLABLE,INTS));
            } else for (int i = 0; i < sent.length; i++) {
                if (!rcTemp(sent[i])) continue;
                c.aload(frame).aload(callee).loadConstant(i).loadConstant(sent[i])
                        .invokevirtual(FRAME,"outgoing",sig(CD_void,CALLABLE,CD_int,CD_int));
            }
        }
        @Override void arguments(int[] sent) {
            c.aload(frame); indices(sent);
            c.invokevirtual(FRAME,"arguments",sig(ARGS,INTS));
        }
        @Override void moveArguments(int callee, int[] sent, boolean frameless, boolean owned) {
            // A generated callee takes the registered sends at its entry (B1Frame.bound); a builtin takes them now.
            if (frameless || !hasRcSend(sent)) return;
            frameCtx(); c.aload(callee).loadConstant(sent.length).invokevirtual(FRAME,"handOver",sig(CD_void,CTX,CALLABLE,CD_int));
        }
        @Override void constructing(int receiverTemp) { frameCtx(); c.loadConstant(receiverTemp); }
        @Override void constructed(int receiverTemp) {
            c.invokevirtual(FRAME,"constructed",sig(CD_Object,CTX,CD_int,OBJ,CD_Object));
        }
    }

    /** CVs and temporaries in JVM locals (B1Analysis.fastEligible): CV i in cvs[i], temporary i in temps[i]. The
     * frame still exists (B1RequestContext.enterFast) for the line, traces and argument mirrors; the CVs are
     * released in order when it leaves. A plain CV assigned on every path to a read is read straight from its
     * local, and the float CVs live in JVM doubles. */
    sealed class JvmLocal extends SlotStrategy permits Leaf, Cold {
        final int[] cvs, temps;
        final int scratchValue, scratchOld;
        /** Foreach over an array: each iterator temporary's position. */
        final Map<Integer,Integer> positions = new HashMap<>();
        final Set<Integer> counted, frozenTemps, usedTemps, boxable;
        boolean rcTemp(int id) { return counted.contains(id) && !frozenTemps.contains(id); }
        final BitSet[] defined;
        /** The CVs definitely assigned at the start of the current block. */
        BitSet here = new BitSet();

        JvmLocal(Facts facts) {
            counted = facts.counted();
            frozenTemps = facts.frozenTemps();
            usedTemps = facts.usedTemps();
            Set<Integer> shared = new java.util.HashSet<>(facts.boxable());
            if (!(this instanceof Leaf)) shared.addAll(fragments.coldShared);
            for (ColdBranch cb : coldEntries.values()) for (int id : cb.sharedCvs()) shared.add(id);
            if (coldSelf != null) for (int id : coldSelf.sharedCvs()) shared.add(id);
            boxable = Set.copyOf(shared);
            defined = facts.defined();
            cvs = new int[f.locals().size()];
            temps = new int[cfg.tempCount()];
            for (int i = 0; i < cvs.length; i++) cvs[i] = ref();
            for (int i = 0; i < temps.length; i++) temps[i] = usedTemps.contains(i) ? ref() : -1;
            scratchValue = ref();
            scratchOld = ref();
            for (B1Cfg.Block block : cfg.blocks()) if (block.op() instanceof B1Cfg.StartEach(Each each))
                positions.putIfAbsent(each.iterator(), c.allocateLocal(TypeKind.INT));
        }

        @Override boolean prologue(ClassDesc cls, String dispatcher) {
            // Inside a fiber a frame can be parked with the fiber: the cycle collector must see its CVs and
            // temporaries, so the function's frame-based body (its fiber body, linked on demand) runs there.
            Label notFiber = c.newLabel();
            c.aload(0).invokevirtual(CTX,"inFiber",sig(CD_boolean)).ifeq(notFiber);
            c.aload(2).aload(0).aload(1).aload(3).aload(4).aload(5).aload(6)
                    .invokevirtual(CALLABLE,"runInFiber",sig(CD_Object,CTX,OBJ,ARGS,CD_Object,CD_Object,CD_Object)).areturn();
            c.labelBinding(notFiber);
            attributedEntry();
            c.aload(0).aload(2)
                    .invokevirtual(CTX,"enterFast",sig(FRAME,CALLABLE)).astore(frame);
            if (B1Analysis.usesCalledClass(f)) c.aload(0).aload(frame).aload(1).invokevirtual(CTX,"takeCalled",sig(CD_void,FRAME,OBJ));
            else if (f.owner() != null && !f.isStatic()) c.aload(frame).aload(1).putfield(FRAME,"calledThis",OBJ);
            lines.active = true;
            initialize();
            return true;
        }

        /** Every CV starts UNDEF and every used temporary empty; then the long and double locals, the result and the
         * pending exception. */
        void initialize() {
            for (int cv : cvs) c.getstatic(FRAME,"UNDEF",CD_Object).astore(cv);
            for (int t : temps) if (t >= 0) c.aconst_null().astore(t);
            for (int p : positions.values()) c.iconst_0().istore(p);
            c.aconst_null().astore(scratchValue).aconst_null().astore(scratchOld);
            allocateLongs();
            // Ascending, so the local numbering does not depend on the set's iteration order.
            for (int id : new TreeSet<>(longCvs.cvs())) {
                int slot = c.allocateLocal(TypeKind.LONG);
                longCvSlots.put(id, slot);
                c.lconst_0().lstore(slot);
                if (id >= f.params().size()) c.aconst_null().astore(cvs[id]);
            }
            for (int id : new TreeSet<>(doubles.cvs())) {
                int slot = c.allocateLocal(TypeKind.DOUBLE);
                doubleSlots.put(id, slot);
                c.dconst_0().dstore(slot);
            }
            fallthrough();
            c.astore(result).aconst_null().astore(pending);
            initKept();
            fallInto = cfg.entry();
        }

        @Override void bind() {
            line(f.at().line());
            Label general = c.newLabel(), bound = c.newLabel();
            boolean hasVariadic = !f.params().isEmpty() && f.params().getLast().variadic();
            c.aload(frame).aload(0).aload(2).aload(3).aload(4).aload(5).aload(6)
                    .invokevirtual(FRAME, hasVariadic ? "bindFast" : "bindFastFixed",
                    sig(CD_boolean,CTX,CALLABLE,ARGS,CD_Object,CD_Object,CD_Object)).ifeq(general);
            // Positional fixed-arity call: argument i is local 4 + i.
            int nonVariadic = 0;
            for (int i = 0; i < f.params().size(); i++) {
                if (f.params().get(i).variadic()) continue;
                nonVariadic++;
                if (i >= 3) { c.getstatic(FRAME,"UNDEF",CD_Object).astore(cvs[i]); continue; }
                Label omitted = c.newLabel(), store = c.newLabel();
                c.aload(4 + i).getstatic(CALLABLE,"OMITTED",CD_Object).if_acmpeq(omitted);
                if (f.params().get(i).byRef()) c.aload(frame).aload(4 + i).invokevirtual(FRAME,"takeRef",sig(CD_Object,CD_Object));
                else c.aload(frame).aload(0).aload(4 + i).invokevirtual(FRAME,"take",sig(CD_Object,CTX,CD_Object));
                c.goto_(store).labelBinding(omitted).getstatic(FRAME,"UNDEF",CD_Object).labelBinding(store).astore(cvs[i]);
                if (i < 4) mirror(i);
            }
            c.goto_(bound).labelBinding(general);
            if (nonVariadic > 1) {
                c.aload(frame).aload(0).aload(2).loadConstant(nonVariadic).aload(3).aload(4).aload(5).aload(6)
                        .invokevirtual(FRAME,"bindGeneral",sig(ARGS,CTX,CALLABLE,CD_int,ARGS,CD_Object,CD_Object,CD_Object))
                        .astore(scratchValue);
                for (int i = 0; i < nonVariadic; i++) c.aload(scratchValue).loadConstant(i).aaload().astore(cvs[i]);
            } else if (nonVariadic == 1) {
                c.aload(frame).aload(0).aload(2).iconst_0().aload(3).aload(4).aload(5).aload(6)
                        .invokevirtual(FRAME,"param",sig(CD_Object,CTX,CALLABLE,CD_int,ARGS,CD_Object,CD_Object,CD_Object)).astore(cvs[0]);
                c.aload(frame).aload(0).invokevirtual(FRAME,"bound",sig(CD_void,CTX));
            } else {
                c.aload(frame).aload(0).invokevirtual(FRAME,"bound",sig(CD_void,CTX));
            }
            c.labelBinding(bound);
            int required = f.requiredParams();
            int fixedCount = f.params().size() - (hasVariadic ? 1 : 0);
            for (int i = 0; i < f.params().size(); i++) {
                Param p = f.params().get(i);
                line(p.at().line());
                if (p.variadic()) {
                    c.aload(frame).aload(0).loadConstant(i);
                    if (p.type() == null) c.invokevirtual(FRAME,"variadicFast",sig(CD_Object,CTX,CD_int));
                    else { c.ldc(p.type()); c.invokevirtual(FRAME,"variadicFastTyped",sig(CD_Object,CTX,CD_int,CD_String)); }
                    c.astore(cvs[i]);
                    continue;
                }
                Label checked = c.newLabel();
                if (p.defaultValue() != null) {
                    Label given = c.newLabel();
                    c.aload(cvs[i]).getstatic(FRAME,"UNDEF",CD_Object).if_acmpne(given);
                    // A default that throws (a missing constant, a throwing autoloader) leaves a later parameter
                    // passed by name holding its raw argument: when the leave does not release that CV, its
                    // handler holds the parameters for endLeaveSlow, as a failed check does (B1Frame.holdUnchecked).
                    // Any array default can throw too: a non-blob one evaluates its elements here, and even a blob
                    // one fails an append past PHP_INT_MAX (occupiedAppend), so only a scalar literal is exempt.
                    boolean hold = !(p.defaultValue() instanceof Literal) && laterUnreleased(i);
                    Label start = hold ? c.newBoundLabel() : null, end = null, handler = c.newLabel();
                    if (hold) lines.transparent.add(start);
                    emitConstExpr(p.defaultValue());
                    if (!B1Analysis.owned(p.defaultValue()) && !B1Analysis.uncounted(p.defaultValue(), Set.of(), Set.of()))
                        c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
                    if (hold) { end = c.newBoundLabel(); lines.transparent.add(end); }
                    c.astore(cvs[i]);
                    mirror(i); // a parameter skipped by named arguments reports its default in traces
                    c.goto_(checked);
                    if (hold) {
                        c.labelBinding(handler).aload(frame).loadConstant(i).aload(cvs[i])
                                .invokevirtual(FRAME,"holdUnchecked",sig(CD_void,CD_int,CD_Object)).athrow();
                        c.exceptionCatchAll(start, end, handler);
                    }
                    c.labelBinding(given);
                }
                // mixed accepts every passed value; ?T a passed null or a T (checkFast decides the rest)
                if (p.type() == null || p.type().equals("mixed"))
                    c.aload(cvs[i]).getstatic(FRAME,"UNDEF",CD_Object).if_acmpne(checked);
                else if (B1Analysis.simpleType(p.type())) c.aload(cvs[i]).instanceOf(simpleTypeDesc(p.type())).ifne(checked);
                else if (B1Analysis.nullableSimpleType(p.type())) {
                    c.aload(cvs[i]).ifnull(checked);
                    c.aload(cvs[i]).instanceOf(simpleTypeDesc(p.type().substring(1))).ifne(checked);
                }
                c.aload(frame).aload(0).aload(cvs[i]).loadConstant(i).loadConstant(required).loadConstant(fixedCount);
                if (p.type() == null) c.aconst_null(); else c.ldc(p.type());
                c.invokevirtual(FRAME,"checkFast",sig(CD_Object,CTX,CD_Object,CD_int,CD_int,CD_int,CD_String)).astore(cvs[i]);
                c.labelBinding(checked);
            }
            for (int i = 0; i < f.captures().size(); i++) {
                c.aload(frame).loadConstant(i).invokevirtual(FRAME,"captured",sig(CD_Object,CD_int)).astore(cvs[f.captures().get(i).inner()]);
            }
            unboxIntParams();
        }
        void unboxIntParams() {
            for (int i = 0; i < f.params().size(); i++) {
                Integer slot = longCvSlots.get(i);
                if (slot != null) {
                    c.aload(cvs[i]).checkcast(CD_Long).invokevirtual(CD_Long, "longValue", sig(CD_long)).lstore(slot);
                }
            }
        }

        /** The locals of the CVs that leave releases, in order: the non-scalar ones. */
        List<Integer> releasable() {
            List<Integer> locals = new ArrayList<>();
            for (int i = 0; i < cvs.length; i++) {
                if (released(i)) locals.add(cvs[i]);
            }
            return locals;
        }
        private boolean released(int cv) {
            return boxable.contains(cv)
                    || (!scalarCvs.contains(cv) && !doubleSlots.containsKey(cv) && !longCvSlots.containsKey(cv) && !longs.containsKey(cv));
        }
        /** Whether a non-variadic parameter after parameter i has a CV the leave does not release. */
        private boolean laterUnreleased(int i) {
            for (int j = i + 1; j < f.params().size(); j++) if (!f.params().get(j).variadic() && !released(j)) return true;
            return false;
        }
        /** A Return of CV id at the start of block moves the CV into the result: a counted local, dead after it. */
        boolean returnMoves(int id, BitSet defined, int block) {
            return !(this instanceof Cold) && !(this instanceof Leaf leaf && leaf.pure) && !boxable.contains(id) && !scalarCvs.contains(id)
                    && !doubleSlots.containsKey(id) && !longCvSlots.containsKey(id) && !longs.containsKey(id)
                    && id >= f.params().size() && defined.get(id)
                    && liveOut != null && block >= 0 && !liveOut[block].get(id);
        }
        private Set<Integer> movedReturns;
        /** The CVs this body's Returns move (returnMoves), from the block facts: leave may be emitted first. */
        Set<Integer> movedReturns() {
            if (movedReturns == null) {
                Set<Integer> moved = new TreeSet<>();
                for (B1Cfg.Block b : cfg.blocks()) {
                    if (coldSkipped.contains(b.label())) continue;
                    if (b.op() instanceof B1Cfg.Execute(_, Return(Read(int id)))
                            && returnMoves(id, defined == null ? new BitSet() : defined[b.label()], b.label())) moved.add(id);
                }
                movedReturns = moved;
            }
            return movedReturns;
        }
        /** Whether a moved return of CV id leaves B1Frame.MOVED, which this body's leave releases in the CV's place when
         * the caller discards the result: a leaveN, or a longer leave when the body moves only that CV. Otherwise (a
         * leaf or cold body) the return keeps the CV when the caller discards the result. */
        boolean movesInPlace(int id) {
            if (this instanceof Leaf || this instanceof Cold) return false;
            return releasable().size() <= 6 || movedReturns().equals(Set.of(id));
        }

        /** A fast frame's leave. Every statement releases its temporaries on both exits (IR Region/Test cleanups),
         * so only the non-scalar CVs remain: released in order after the frame is unlinked. */
        @Override void leave() {
            List<Integer> releaseable = releasable();
            if (releaseable.size() <= 6) {
                c.aload(frame).aload(0).aload(pending).aload(result);
                List<ClassDesc> params = new ArrayList<>(List.of(CTX, CD_Throwable, CD_Object));
                for (int cv : releaseable) { c.aload(cv); params.add(CD_Object); }
                // A body whose returns may leave B1Frame.MOVED: leaveMovingN releases a discarded result in its place.
                boolean moving = !(this instanceof Leaf) && !(this instanceof Cold) && !movedReturns().isEmpty();
                c.invokevirtual(FRAME,(moving ? "leaveMoving" : "leave") + releaseable.size(),MethodTypeDesc.of(CD_Object,params)).areturn();
                return;
            }
            // A body that moves CV x into its result: B1Frame.beginLeaveMoving keeps a discarded result for x's place.
            int moved = !(this instanceof Leaf) && !(this instanceof Cold) && movedReturns().size() == 1
                    ? cvs[movedReturns().iterator().next()] : -1;
            c.aload(frame).aload(0).aload(pending).aload(result);
            if (moved >= 0) c.aload(moved).invokevirtual(FRAME,"beginLeaveMoving",sig(CD_Throwable,CTX,CD_Throwable,CD_Object,CD_Object));
            else c.invokevirtual(FRAME,"beginLeave",sig(CD_Throwable,CTX,CD_Throwable,CD_Object));
            c.astore(pending);
            for (int cv : releaseable) {
                if (cv == moved) c.aload(frame).aload(0).aload(cv).aload(pending)
                        .invokevirtual(FRAME,"unwindMoving",sig(CD_Throwable,CTX,CD_Object,CD_Throwable)).astore(pending);
                else c.aload(0).aload(cv).aload(pending)
                        .invokestatic(FRAME,"unwindOwned",sig(CD_Throwable,CTX,CD_Object,CD_Throwable)).astore(pending);
            }
            c.aload(frame).aload(0).aload(pending).invokevirtual(FRAME,"endLeave",sig(CD_Object,CTX,CD_Throwable)).areturn();
        }

        @Override void storeLine(CodeBuilder b, int line) { b.aload(frame).loadConstant(line).putfield(FRAME,"line",CD_int); }
        @Override void enterBlock(int label) { here = defined == null ? new BitSet() : defined[label]; }

        boolean isParam(int id) { return id < f.params().size(); }
        /** The new CV object on the stack becomes CV id (and the parameter's trace mirror). */
        void setCv(int id) {
            c.astore(cvs[id]);
            if (isParam(id)) mirror(id);
        }
        /** Parameter id's value as traces report it. */
        void mirror(int id) {
            if (id < 4) c.aload(frame).aload(cvs[id]).putfield(FRAME,"m" + id,CD_Object);
            else c.aload(frame).loadConstant(id).aload(cvs[id]).invokevirtual(FRAME,"mirror",sig(CD_void,CD_int,CD_Object));
        }
        /** Neither a binding nor possibly undefined here: the local holds the value itself. */
        boolean plain(int id) { return !boxable.contains(id) && here.get(id); }
        /** Writes the borrowed value on the stack into CV id. */
        void storeCv(int id) {
            if (!boxable.contains(id) && scalarCvs.contains(id)) { setCv(id); return; }
            if (!boxable.contains(id)) {
                c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
                c.aload(cvs[id]).astore(scratchOld);
                setCv(id);
                c.aload(0).aload(scratchOld).invokestatic(FRAME,"releaseOwned",sig(CD_void,CTX,CD_Object));
                return;
            }
            c.astore(scratchValue);
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(0).aload(scratchOld).aload(scratchValue).invokestatic(FRAME,"store",sig(CD_Object,CTX,CD_Object,CD_Object));
            setCv(id);
            c.aload(0).aload(scratchOld).aload(cvs[id]).invokestatic(FRAME,"drop",sig(CD_void,CTX,CD_Object,CD_Object));
        }

        private void readLongCvBoxed(int id) {
            if (isExactParam(id)) { c.aload(cvs[id]); return; }
            if (isExactLong(id)) { c.lload(longCvSlots.get(id)); boxLong(); return; }
            Label boxed = c.newLabel(), done = c.newLabel();
            c.aload(cvs[id]).ifnonnull(boxed);
            c.lload(longCvSlots.get(id)); boxLong();
            c.goto_(done).labelBinding(boxed).aload(cvs[id]).labelBinding(done);
        }
        @Override void readCv(int id) {
            if (doubleSlots.containsKey(id)) { c.dload(doubleSlots.get(id)); boxDouble(); return; }
            if (longCvSlots.containsKey(id)) { readLongCvBoxed(id); return; }
            if (plain(id)) { c.aload(cvs[id]); return; }
            if (deferredCv) diagnosticBoundary = true;
            c.aload(0).aload(cvs[id]).aload(frame).loadConstant(id).invokestatic(FRAME,deferredCv ? "readDeferred" : "read",sig(CD_Object,CTX,CD_Object,FRAME,CD_int));
        }
        @Override void quietCv(int id) {
            if (longCvSlots.containsKey(id)) { readLongCvBoxed(id); return; }
            if (plain(id)) { c.aload(cvs[id]); return; }
            c.aload(cvs[id]).invokestatic(FRAME,"quiet",sig(CD_Object,CD_Object));
        }
        @Override void implicitCv(int id) {
            if (doubleSlots.containsKey(id)) { c.dload(doubleSlots.get(id)); boxDouble(); return; }
            if (longCvSlots.containsKey(id)) { readLongCvBoxed(id); return; }
            if (plain(id)) { c.aload(cvs[id]); return; }
            c.aload(cvs[id]).invokestatic(FRAME,"implicit",sig(CD_Object,CD_Object));
        }
        @Override void writeCv(int id, Expr expr, Runnable value) {
            if (!boxable.contains(id) && scalarCvs.contains(id)) { value.run(); setCv(id); return; }
            if (!boxable.contains(id)) {
                value.run();
                if (!B1Analysis.uncounted(expr, scalarCvs, scalarMethods)) c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
                if (cvMayBeAssigned(id, expr)) {
                    c.aload(cvs[id]).astore(scratchOld);
                    setCv(id);
                    c.aload(0).aload(scratchOld).invokestatic(FRAME,"releaseOwned",sig(CD_void,CTX,CD_Object));
                } else {
                    setCv(id);
                }
                return;
            }
            value.run(); storeCv(id);
        }
        @Override void writeCv(int id, Runnable value) { value.run(); storeCv(id); }
        @Override void assignCv(int id, Expr expr, Runnable value) {
            if (!boxable.contains(id) && scalarCvs.contains(id)) { value.run(); c.dup(); setCv(id); return; }
            if (!boxable.contains(id) && B1Analysis.uncounted(expr, scalarCvs, scalarMethods)) {
                int value0 = ref();
                value.run(); c.dup().astore(value0);
                if (cvMayBeAssigned(id, expr)) {
                    c.aload(cvs[id]).astore(scratchOld);
                    setCv(id);
                    c.aload(0).aload(scratchOld).invokestatic(FRAME, "releaseOwned", sig(CD_void, CTX, CD_Object));
                } else {
                    setCv(id);
                }
                c.aload(value0);
                return;
            }
            assignCv(id, value);
        }
        @Override void assignCv(int id, Runnable value) {
            int value0 = ref();
            value.run(); c.dup().astore(value0).invokestatic(OBJ,"retain",sig(CD_Object,CD_Object)).pop();
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(0).aload(scratchOld).aload(value0).invokestatic(FRAME,"assignStore",sig(CD_Object,CTX,CD_Object,CD_Object));
            setCv(id);
            c.aload(0).aload(scratchOld).aload(cvs[id]).aload(value0)
                    .invokestatic(FRAME,"assigned",sig(CD_Object,CTX,CD_Object,CD_Object,CD_Object));
        }
        @Override void updateCv(int id, Runnable value) {
            int saved = ref();
            value.run(); c.dup().astore(saved);
            storeCv(id); c.aload(saved);
        }
        void incrementLongSlow(int id, boolean up, boolean prefix) {
            int old = ref(), next = ref();
            readLongCvBoxed(id); c.astore(old);
            c.aload(0).aload(old).loadConstant(up ? 1L : -1L); boxLong();
            c.invokevirtual(CTX, "add", sig(CD_Object, CD_Object, CD_Object)).astore(next);
            c.aload(next).astore(cvs[id]);
            c.aload(prefix ? next : old);
        }
        @Override void incrementCv(int id, boolean up, boolean prefix) {
            if (longCvSlots.containsKey(id)) {
                int slot = longCvSlots.get(id);
                Label slow = c.newLabel(), done = c.newLabel();
                c.aload(cvs[id]).ifnonnull(slow);
                c.lload(slot).loadConstant(up ? Long.MAX_VALUE : Long.MIN_VALUE).lcmp().ifeq(slow);
                int oldL = c.allocateLocal(TypeKind.LONG), nextL = c.allocateLocal(TypeKind.LONG);
                c.lload(slot).dup2().lstore(oldL).loadConstant(up ? 1L : -1L).ladd().dup2().lstore(nextL).lstore(slot);
                c.lload(prefix ? nextL : oldL); boxLong(); c.goto_(done);
                c.labelBinding(slow);
                incrementLongSlow(id, up, prefix);
                c.labelBinding(done);
                return;
            }
            int old = ref(), next = ref();
            deferredCv = true;
            readCv(id); c.astore(old);
            deferredCv = false;
            c.aload(0).aload(old).loadConstant(up ? 1L : -1L); boxLong();
            c.invokevirtual(CTX,"add",sig(CD_Object,CD_Object,CD_Object)).astore(next);
            c.aload(next); storeCv(id);
            c.aload(prefix ? next : old);
            if (diagnosticBoundary) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
        }
        @Override void placeCv(int id) {
            c.aload(cvs[id]).invokestatic(FRAME,"box",sig(REF,CD_Object)).dup();
            setCv(id);
        }
        @Override void placeRW(int id) {
            c.aload(0); placeCv(id); c.aload(frame).loadConstant(id)
                    .invokestatic(FRAME,"boxRW",sig(REF,CTX,REF,FRAME,CD_int));
        }
        @Override void referenceCv(int id) { c.aload(0); placeCv(id); c.invokestatic(FRAME,"reference",sig(REF,CTX,REF)); }
        @Override void bindCv(int id, Runnable place) {
            place.run(); c.astore(scratchValue);
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(0).aload(scratchValue).invokestatic(FRAME,"bindRef",sig(REF,CTX,REF));
            setCv(id);
            c.aload(0).aload(scratchOld).invokestatic(FRAME,"releaseOwned",sig(CD_void,CTX,CD_Object));
        }
        @Override void globalCv(int id) {
            String name = f.locals().get(id);
            boolean isSuper = pl.codeloom.php.b1.runtime.B1Frame.superglobal(name);
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(0).aload(scratchOld).ldc(name).loadConstant(sym("$" + name)).loadConstant(isSuper ? 1 : 0)
                    .invokestatic(FRAME,"globalFast",sig(CD_Object,CTX,CD_Object,CD_String,CD_int,CD_boolean));
            setCv(id);
            c.aload(0).aload(scratchOld).aload(cvs[id]).invokestatic(FRAME,"drop",sig(CD_void,CTX,CD_Object,CD_Object));
        }
        /** The CV takes the static slot's binding (B1Frame.staticFast), as globalCv takes the global's; the rest of
         * the function's CVs stay in their unboxed locals. Never in a cold branch (B1Analysis.tryColdBranch). */
        @Override void staticCv(int id, Expr init) {
            Label bound = c.newLabel();
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(frame).aload(0).aload(scratchOld).ldc(f.locals().get(id)).aload(2)
                    .invokevirtual(FRAME,"staticFast",sig(REF,CTX,CD_Object,CD_String,CALLABLE));
            setCv(id);
            c.aload(0).aload(scratchOld).aload(cvs[id]).invokestatic(FRAME,"drop",sig(CD_void,CTX,CD_Object,CD_Object));
            c.aload(frame).getfield(FRAME,"staticCreated",CD_boolean).ifeq(bound);
            if (init != null) writeCv(id, () -> expr(init));
            c.labelBinding(bound);
        }
        @Override void unsetCv(int id) {
            c.aload(cvs[id]).astore(scratchOld);
            c.getstatic(FRAME,"UNDEF",CD_Object); setCv(id);
            c.aload(0).aload(scratchOld).invokestatic(FRAME,"releaseOwned",sig(CD_void,CTX,CD_Object));
        }
        @Override void catchCv(int id) {
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(0).aload(scratchOld).aload(pending).checkcast(THROWN)
                    .invokestatic(FRAME,"caught",sig(CD_Object,CTX,CD_Object,THROWN));
            setCv(id);
            c.aconst_null().astore(pending);
            c.aload(0).aload(scratchOld).aload(cvs[id]).invokestatic(FRAME,"drop",sig(CD_void,CTX,CD_Object,CD_Object));
        }

        @Override void storeTemp(int id, boolean owned, Runnable value) {
            value.run();
            if (!rcTemp(id)) {
                if (temps[id] >= 0) c.dup().astore(temps[id]);
                return;
            }
            if (!owned) c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
            c.dup().astore(temps[id]);
        }
        /** Fast variable-argument send + temp store: avoids B1Frame.temp on by-value calls and moves dead scalar B1Arrays. */
        void sendAndStoreVariable(int slot, Expr value, int index, int callee, boolean deadMove) {
            Label byValue = c.newLabel(), done = c.newLabel();
            c.aload(callee).ifnull(byValue).aload(callee).getfield(CALLABLE,"hasByRef",CD_boolean).ifeq(byValue)
                    .aload(callee).loadConstant(index).invokevirtual(CALLABLE,"byRef",sig(CD_boolean,CD_int)).ifeq(byValue);
            c.aload(0);
            place(value);
            c.invokestatic(FRAME,"reference",sig(REF,CTX,REF));
            if (rcTemp(slot)) c.iconst_0().invokestatic(FRAME,"temp",sig(CD_Object,CD_Object,CD_boolean));
            c.astore(temps[slot]).goto_(done);
            c.labelBinding(byValue);
            if (deadMove && !(this instanceof Cold) && value instanceof Read(int id) && rcTemp(slot)) {
                Label keep = c.newLabel();
                c.aload(cvs[id]).invokestatic(FRAME,"movable",sig(CD_boolean,CD_Object)).ifeq(keep);
                c.aload(cvs[id]).astore(temps[slot]).getstatic(FRAME,"UNDEF",CD_Object).astore(cvs[id]).goto_(done);
                c.labelBinding(keep);
            }
            expr(value);
            if (rcTemp(slot) && !B1Analysis.uncounted(value, scalarCvs, scalarMethods))
                c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
            c.astore(temps[slot]);
            c.labelBinding(done);
        }
        @Override void holdArray(int id) { c.dup().astore(temps[id]); }
        @Override void loadTemp(int id) { c.aload(temps[id]); }
        @Override void forgetTemp(int id) { if (rcTemp(id)) c.aconst_null().astore(temps[id]); }
        @Override void release(ReleaseTemps released, boolean unwind) {
            if (unwind) {
                int[] ids = released.slots().stream().mapToInt(ReleaseTemp::id).filter(this::rcTemp).toArray();
                int i = 0;
                while (i < ids.length) {
                    int n = Math.min(4, ids.length - i);
                    c.aload(0);
                    for (int k = 0; k < n; k++) {
                        int t = temps[ids[i + k]];
                        c.aload(t).aconst_null().astore(t);
                    }
                    c.aload(pending);
                    if (n == 1) c.invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable));
                    else if (n == 2) c.invokestatic(FRAME, "unwind2", sig(CD_Throwable, CTX, CD_Object, CD_Object, CD_Throwable));
                    else if (n == 3) c.invokestatic(FRAME, "unwind3", sig(CD_Throwable, CTX, CD_Object, CD_Object, CD_Object, CD_Throwable));
                    else c.invokestatic(FRAME, "unwind4", sig(CD_Throwable, CTX, CD_Object, CD_Object, CD_Object, CD_Object, CD_Throwable));
                    c.astore(pending);
                    i += n;
                }
                return;
            }
            for (ReleaseTemp t : released.slots()) {
                int id = t.id();
                if (!rcTemp(id)) continue;
                c.aload(0).aload(temps[id]).aconst_null().astore(temps[id]);
                c.invokestatic(FRAME,"releaseOwned",sig(CD_void,CTX,CD_Object));
            }
        }

        @Override void startEach(Each each) {
            if (each.source().value() instanceof ByReference(Expr source)) {
                c.aload(0);
                refPlace(source, true);
                c.invokestatic(FRAME,"startEachRefFast",sig(CD_Object,CTX,REF)).astore(temps[each.iterator()]);
                return;
            }
            c.aload(0); expr(each.source().value());
            c.invokestatic(FRAME,"startEachFast",sig(CD_Object,CTX,CD_Object)).astore(temps[each.iterator()]);
            c.iconst_0().istore(positions.get(each.iterator()));
        }
        @Override void nextEach(Each each, int end) {
            int it = temps[each.iterator()];
            if (each.source().value() instanceof ByReference) {
                int slot = ref();
                c.aload(0).aload(it).invokestatic(FRAME,"nextEachRefFast",sig(REF,CTX,CD_Object)).dup().astore(slot).ifnull(target(end));
                bindCv(each.value(), () -> c.aload(slot));
                if (each.key() >= 0) {
                    c.aload(it).invokestatic(FRAME,"currentRefKey",sig(CD_Object,CD_Object));
                    storeCv(each.key());
                }
                return;
            }
            int pos = positions.get(each.iterator());
            Label generic = c.newLabel(), more = c.newLabel(), store = c.newLabel();
            c.aload(it).instanceOf(ARRAY).ifeq(generic);
            c.iload(pos).aload(it).checkcast(ARRAY).invokevirtual(ARRAY,"size",sig(CD_int)).if_icmpge(target(end));
            c.aload(it).checkcast(ARRAY).iload(pos).invokevirtual(ARRAY,"valueAt",sig(CD_Object,CD_int));
            c.iinc(pos,1);
            if (each.key() < 0) {
                c.goto_(store);
                c.labelBinding(generic);
                c.aload(0).aload(it).invokestatic(FRAME,"nextValue",sig(CD_Object,CTX,CD_Object)).dup()
                        .getstatic(FRAME,"UNDEF",CD_Object);
                c.if_acmpne(store).pop().goto_(target(end));
                c.labelBinding(store);
                storeCv(each.value());
            } else {
                int val = ref(), keyVal = ref();
                c.astore(val);
                c.aload(it).checkcast(ARRAY).iload(pos).iconst_1().isub().invokevirtual(ARRAY,"keyAt",sig(CD_Object,CD_int)).astore(keyVal);
                c.goto_(store);
                c.labelBinding(generic);
                c.aload(0).aload(it).invokestatic(FRAME,"nextValue",sig(CD_Object,CTX,CD_Object)).dup()
                        .getstatic(FRAME,"UNDEF",CD_Object);
                c.if_acmpne(more).pop().goto_(target(end)).labelBinding(more);
                c.astore(val);
                c.aload(0).aload(it).invokestatic(FRAME,"currentKey",sig(CD_Object,CTX,CD_Object)).astore(keyVal);
                c.labelBinding(store);
                c.aload(val);
                storeCv(each.value());
                c.aload(keyVal);
                storeCv(each.key());
            }
        }

        @Override void sendVariable(Expr value, int index, int callee) {
            Label byValue = c.newLabel(), done = c.newLabel();
            c.aload(callee).ifnull(byValue).aload(callee).getfield(CALLABLE,"hasByRef",CD_boolean).ifeq(byValue)
                    .aload(callee).loadConstant(index).invokevirtual(CALLABLE,"byRef",sig(CD_boolean,CD_int)).ifeq(byValue);
            c.aload(0);
            place(value);
            c.invokestatic(FRAME,"reference",sig(REF,CTX,REF));
            c.goto_(done).labelBinding(byValue);
            expr(value);
            c.labelBinding(done);
        }
        @Override void registerOutgoing(int callee, int[] sent) {} // the move protocol replaces outgoing registrations
        @Override void arguments(int[] sent) {
            c.loadConstant(sent.length).anewarray(CD_Object);
            for (int i = 0; i < sent.length; i++) { c.dup().loadConstant(i); loadTemp(sent[i]); c.aastore(); }
        }
        @Override void moveArguments(int callee, int[] sent, boolean frameless, boolean owned) {
            if (sent.length == 0) return;
            // Move: the callee (generated, or a builtin as php-src's frame) owns the sent values from its entry on;
            // a builtin called frameless borrows them, as ZEND_FRAMELESS_ICALL's operands stay the caller's. A pure
            // leaf borrows arguments the caller's variables hold, and takes over (on its frame path) the call's
            // owned ones: a write to the parameter then releases such a value where php-src does. While a diagnostic
            // can run PHP code (an error handler), a pure leaf takes its frame path and gets every argument moved:
            // that code can release the caller's holder of an argument (B1Callable.consumes(ctx)).
            Label borrowed = c.newLabel();
            if (owned) c.aload(callee).getfield(CALLABLE,"takesOwned",CD_boolean).ifeq(borrowed);
            else c.aload(callee).aload(0).invokevirtual(CALLABLE,"consumes",sig(CD_boolean,CTX)).ifeq(borrowed);
            if (frameless) c.aload(callee).instanceOf(BUILTIN).ifne(borrowed);
            for (int slot : sent) if (temps[slot] >= 0) c.aconst_null().astore(temps[slot]);
            c.aload(0).aload(callee).putfield(CTX,"moved",CALLABLE);
            c.labelBinding(borrowed);
        }
        @Override void constructing(int receiverTemp) { c.aload(0); }
        @Override void constructed(int receiverTemp) {
            c.invokestatic(FRAME,"constructedFast",sig(CD_Object,CTX,OBJ,CD_Object));
            c.aconst_null().astore(temps[receiverTemp]);
        }
    }

    /** A fast body entered without a frame (runLeaf, B1Analysis.leafEligible). B1RequestContext.enterLeaf records
     * the call, and the frame materializes only when something needs the frame chain; until then the current
     * line and the parameters' trace values live in the context. When {@link #pure} is true, the function is
     * read-only and its callers keep the arguments their variables hold (consumes=false), so CVs and B1Array
     * iterators are borrowed with zero reference-count operations; a call handing over an owned temporary takes run.
     */
    final class Leaf extends JvmLocal {
        /** enterLeaf's result: negative when the call takes the ordinary path (run); else the flags 1 (the caller
         * moved its arguments to the callee) and 2 (the caller discards the result). */
        int flags = -1;
        final boolean pure;
        final BitSet[] arrays;

        Leaf(Facts facts) {
            super(facts);
            this.pure = B1Analysis.pureLeaf(cfg, facts, fragments.plainThis);
            this.arrays = pure ? B1Analysis.leafArrayGuards(cfg, facts) : null;
        }

        @Override boolean prologue(ClassDesc cls, String dispatcher) {
            Label entered = c.newLabel();
            if (pure) {
                c.aload(0).aload(2).aload(4).aload(5).aload(6)
                        .invokevirtual(CTX, "enterLeaf", sig(CD_boolean, CALLABLE, CD_Object, CD_Object, CD_Object))
                        .ifne(entered);
            } else {
                flags = c.allocateLocal(TypeKind.INT);
                if (f.requiredParams() < f.params().size()) {
                    c.aload(0).aload(2).aload(4).aload(5).aload(6)
                            .invokevirtual(CTX,"enterLeafVar",sig(CD_int,CALLABLE,CD_Object,CD_Object,CD_Object));
                } else {
                    c.aload(0).aload(2).invokevirtual(CTX,"enterLeaf",sig(CD_int,CALLABLE));
                }
                c.dup().istore(flags).ifge(entered);
            }
            for (int i = 0; i < 7; i++) c.aload(i);
            c.invokestatic(cls,"run",RUN3).areturn();
            c.labelBinding(entered);
            c.aconst_null().astore(frame);
            lines.active = true;
            lines.known = f.at().line(); // enterLeaf starts the call at its declaration line
            initialize();
            return true;
        }

        /** A leaf call's passed positional arguments (already type-checked at invokeN) take their CVs; omitted
         * optional parameters take their Literal defaults. */
        @Override void bind() {
            line(f.at().line());
            int required = f.requiredParams();
            for (int i = 0; i < f.params().size(); i++) {
                if (i < required) {
                    if (pure) {
                        c.aload(4 + i).astore(cvs[i]);
                    } else {
                        c.aload(0).aload(4 + i).iload(flags).invokestatic(FRAME,"takeArgument",sig(CD_Object,CTX,CD_Object,CD_int)).astore(cvs[i]);
                        c.aload(0).loadConstant(i).aload(cvs[i]).invokevirtual(CTX,"leafArgument",sig(CD_void,CD_int,CD_Object));
                    }
                } else {
                    Label given = c.newLabel(), bound = c.newLabel();
                    c.aload(4 + i).getstatic(CALLABLE,"OMITTED",CD_Object).if_acmpne(given);
                    emitConstExpr(f.params().get(i).defaultValue());
                    c.astore(cvs[i]).goto_(bound).labelBinding(given);
                    if (pure) {
                        c.aload(4 + i).astore(cvs[i]);
                    } else {
                        c.aload(0).aload(4 + i).iload(flags).invokestatic(FRAME,"takeArgument",sig(CD_Object,CTX,CD_Object,CD_int)).astore(cvs[i]);
                        c.aload(0).loadConstant(i).aload(cvs[i]).invokevirtual(CTX,"leafArgument",sig(CD_void,CD_int,CD_Object));
                    }
                    c.labelBinding(bound);
                }
            }
            unboxIntParams();
        }

        @Override void storeCv(int id) {
            if (pure) { setCv(id); return; }
            super.storeCv(id);
        }
        @Override void writeCv(int id, Expr expr, Runnable value) {
            if (pure) { value.run(); setCv(id); return; }
            super.writeCv(id, expr, value);
        }
        @Override void assignCv(int id, Expr expr, Runnable value) {
            if (pure) { value.run(); c.dup(); setCv(id); return; }
            super.assignCv(id, expr, value);
        }
        @Override void assignCv(int id, Runnable value) {
            if (pure) { value.run(); c.dup(); setCv(id); return; }
            super.assignCv(id, value);
        }
        @Override void storeTemp(int id, boolean owned, Runnable value) {
            if (pure) {
                value.run();
                if (temps[id] >= 0) c.dup().astore(temps[id]);
                return;
            }
            super.storeTemp(id, owned, value);
        }
        @Override void startEach(Each each) {
            if (pure) {
                c.aload(0); expr(each.source().value());
                c.invokestatic(FRAME,"pureStartEach",sig(CD_Object,CTX,CD_Object)).astore(temps[each.iterator()]);
                c.iconst_0().istore(positions.get(each.iterator()));
                return;
            }
            super.startEach(each);
        }
        @Override void release(ReleaseTemps released, boolean unwind) {
            if (pure) {
                for (ReleaseTemp t : released.slots()) {
                    int id = t.id();
                    if (!positions.containsKey(id)) continue;
                    c.aload(0).aload(temps[id]).aconst_null().astore(temps[id]);
                    if (unwind) c.aload(pending).invokestatic(FRAME,"pureUnwind",sig(CD_Throwable,CTX,CD_Object,CD_Throwable)).astore(pending);
                    else c.invokestatic(FRAME,"pureRelease",sig(CD_void,CTX,CD_Object));
                }
                return;
            }
            super.release(released, unwind);
        }

        /** The caller's discard first (beginLeave's order), then: never materialized, the call is unlinked and
         * its non-scalar CVs released here; otherwise its frame leaves as a fast frame does. */
        @Override void leave() {
            if (pure) {
                if (keptBase >= 0) {
                    c.aload(0).iload(keptBase).aload(pending)
                            .invokevirtual(CTX,"unwindKept",sig(CD_Throwable,CD_int,CD_Throwable)).astore(pending);
                }
                Label slow = c.newLabel();
                c.aload(pending).ifnonnull(slow);
                c.aload(0).aload(2).invokevirtual(CTX,"exitLeafPure",sig(CD_boolean,CALLABLE)).ifeq(slow);
                c.aload(result).areturn();
                c.labelBinding(slow);
                Label deferred = c.newLabel();
                c.aload(0).aload(2).invokevirtual(CTX,"leafFrame",sig(FRAME,CALLABLE)).astore(frame);
                c.aload(frame).ifnull(deferred);
                c.aload(frame).aload(0).aload(pending).aload(result)
                        .invokevirtual(FRAME,"leave0",sig(CD_Object,CTX,CD_Throwable,CD_Object)).areturn();
                c.labelBinding(deferred);
                c.aload(0).aload(pending).aload(result).invokestatic(FRAME,"leafResult",sig(CD_Object,CTX,CD_Throwable,CD_Object)).areturn();
                return;
            }
            Label kept = c.newLabel(), deferred = c.newLabel();
            c.iload(flags).iconst_2().iand().ifeq(kept).aload(pending).ifnonnull(kept);
            c.aload(0).aload(result).invokestatic(FRAME,"discarded",sig(CD_Throwable,CTX,CD_Object)).astore(pending)
                    .aconst_null().astore(result);
            c.labelBinding(kept);
            c.aload(0).aload(2).invokevirtual(CTX,"leafFrame",sig(FRAME,CALLABLE)).astore(frame);
            c.aload(frame).ifnull(deferred);
            if (pure) {
                c.aload(frame).aload(0).aload(pending).aload(result)
                        .invokevirtual(FRAME,"leave0",sig(CD_Object,CTX,CD_Throwable,CD_Object)).areturn();
            } else {
                super.leave();
            }
            c.labelBinding(deferred);
            if (!pure) {
                for (int i = 0; i < cvs.length; i++) {
                    if (scalarCvs.contains(i) || doubleSlots.containsKey(i) || longCvSlots.containsKey(i) || longs.containsKey(i)) continue;
                    c.aload(0).aload(cvs[i]).aload(pending)
                            .invokestatic(FRAME,"unwindOwned",sig(CD_Throwable,CTX,CD_Object,CD_Throwable)).astore(pending);
                }
            }
            c.aload(0).aload(pending).aload(result).invokestatic(FRAME,"leafResult",sig(CD_Object,CTX,CD_Throwable,CD_Object)).areturn();
        }

        @Override void storeLine(CodeBuilder b, int line) {
            b.aload(0).loadConstant(line).aload(2).invokevirtual(CTX,"leafLine",sig(CD_void,CD_int,CALLABLE));
        }
        @Override void mirror(int id) {
            c.aload(0).aload(cvs[id]).loadConstant(id).aload(2).invokevirtual(CTX,"leafMirror",sig(CD_void,CD_Object,CD_int,CALLABLE));
        }
        /** Unreachable padding to LEAF_INLINE_LIMIT (B1CfgLayout.outline). */
        @Override void epilogue() { for (int i = 0; i < fragments.leafPad; i++) c.nop(); }
    }

    /** Outlined cold branch of a JVM-local method: borrows readCvs from its parameters, owns movedCvs and localCvs
     * locally, cleans up owned CVs on every exit, and optionally pads past FreqInlineSize for 2-context isolation. */
    final class Cold extends JvmLocal {
        final ColdBranch cb;
        Cold(Facts facts, ColdBranch cb) {
            super(facts);
            this.cb = cb;
            for (int i = 0; i < cb.readCvs().length; i++) cvs[cb.readCvs()[i]] = 4 + i;
            int moveBase = 4 + cb.readCvs().length;
            for (int i = 0; i < cb.movedCvs().length; i++) cvs[cb.movedCvs()[i]] = moveBase + i;
        }
        @Override boolean prologue(ClassDesc cls, String dispatcher) {
            for (int id : cb.localCvs()) c.getstatic(FRAME, "UNDEF", CD_Object).astore(cvs[id]);
            for (int t : temps) if (t >= 0) c.aconst_null().astore(t);
            for (int p : positions.values()) c.iconst_0().istore(p);
            c.aconst_null().astore(scratchValue).aconst_null().astore(scratchOld);
            c.aconst_null().astore(result).aconst_null().astore(pending);
            initKept();
            fallInto = cb.entry();
            return true;
        }
        @Override void bind() {}
        @Override void leave() {}
        private boolean hasNonScalarOwned() {
            if (cb.movedCvs().length > 0) return true;
            for (int id : cb.localCvs()) if (!scalarCvs.contains(id)) return true;
            return false;
        }
        private void unwindColdOwned() {
            for (int id : cb.movedCvs()) {
                c.aload(0).aload(cvs[id]).aload(pending)
                        .invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable)).astore(pending);
            }
            for (int id : cb.localCvs()) {
                if (scalarCvs.contains(id)) continue;
                c.aload(0).aload(cvs[id]).aload(pending)
                        .invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable)).astore(pending);
            }
        }
        @Override void epilogue() {
            boolean owned = hasNonScalarOwned();
            boolean retInt = cb.returnsInt();
            int[] exits = cb.normalExits();
            boolean[] retAt = cb.exitCarriesResult();
            for (int i = 0; i < exits.length; i++) {
                c.labelBinding(labels[exits[i]]);
                if (owned) {
                    unwindColdOwned();
                    Label ok = c.newLabel();
                    c.aload(pending).ifnull(ok);
                    if (retAt[i]) {
                        c.aload(0).aload(result).aload(pending)
                                .invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable)).astore(pending);
                    }
                    c.aload(pending).athrow().labelBinding(ok);
                }
                if (retAt[i]) c.aload(frame).aload(result).putfield(FRAME, "result", CD_Object);
                if (retInt) c.loadConstant(i).ireturn();
                else c.return_();
            }
            boolean excIsLeave = cb.hasExcExit() && cb.excExit() == cb.leaveBlock();
            if (cb.hasReturn() || excIsLeave) {
                c.labelBinding(labels[cb.leaveBlock()]);
                if (owned) unwindColdOwned();
                if (cb.hasReturn() && excIsLeave) {
                    Label exc = c.newLabel();
                    c.aload(pending).ifnonnull(exc);
                    c.aload(frame).aload(result).putfield(FRAME, "result", CD_Object);
                    if (retInt) c.iconst_m1().ireturn();
                    else c.return_();
                    c.labelBinding(exc);
                    c.aload(0).aload(result).aload(pending)
                            .invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable)).astore(pending);
                    c.aload(pending).athrow();
                } else if (cb.hasReturn()) {
                    if (owned) {
                        Label ok = c.newLabel();
                        c.aload(pending).ifnull(ok);
                        c.aload(0).aload(result).aload(pending)
                                .invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable)).astore(pending);
                        c.aload(pending).athrow().labelBinding(ok);
                    }
                    c.aload(frame).aload(result).putfield(FRAME, "result", CD_Object);
                    if (retInt) c.iconst_m1().ireturn();
                    else c.return_();
                } else {
                    if (cb.carriesResult()) {
                        c.aload(0).aload(result).aload(pending)
                                .invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable)).astore(pending);
                    }
                    c.aload(pending).athrow();
                }
            }
            if (cb.hasExcExit() && !excIsLeave) {
                c.labelBinding(labels[cb.excExit()]);
                if (owned) unwindColdOwned();
                if (cb.carriesResult()) {
                    c.aload(0).aload(result).aload(pending)
                            .invokestatic(FRAME, "unwindOwned", sig(CD_Throwable, CTX, CD_Object, CD_Throwable)).astore(pending);
                }
                c.aload(pending).athrow();
            }
            if (cb.pad()) {
                for (int i = 0; i < B1ClassFileEmitter.LEAF_INLINE_LIMIT; i++) c.nop();
            }
        }
    }

    // ================================================================ fragments

    /** The helper methods of one class. A block too large even for its own region factors its expression trees
     * at value boundaries (value) and splits list-shaped operations (range); every PHP owner stays in the
     * original frame, including sends in progress and protected receivers. */
    static final class Fragments {
        final ClassDesc cls;
        final Set<Integer> blocks;
        record Helper(String name, MethodTypeDesc signature, Consumer<B1BytecodeEmit> emit,
                      java.util.function.BiConsumer<CodeBuilder, LineStores> cold) {}
        final List<Helper> methods = new ArrayList<>();
        final Map<Expr,String> ids = new IdentityHashMap<>();
        final B1Symbols symbols;
        /** Unreachable bytes appended to runLeaf (see B1CfgLayout.LEAF_INLINE_LIMIT). */
        final int leafPad;
        /** Methods of a final class with no parent, traits or __get: $this->prop never pushes to ctx.kept. */
        final boolean plainThis;
        /** Disabled when the bytecode budget is too small for coldBranch outlining. */
        final boolean noCold;
        /** Target bytecode budget per method for generalized cold outlining (0: PassedArguments only). */
        final int coldBudget;
        /** Measured full run bytecode length from the first pass, used to calibrate per-block estimates. */
        final int coldRunBytes;
        /** Union of sharedCvs across all cold branches of run, so every cold helper sees boxed sibling CVs. */
        final Set<Integer> coldShared = new java.util.HashSet<>();
        /** B1CfgLayout.FRAGMENT_GRAIN as the outline left it: the IR nodes of a value a fragmented block keeps
         * inline, and the items of an array literal one range helper adds. */
        final int grain;
        /** The class's pooled string literals, or null when each literal is its own condy. */
        final B1ClassFileEmitter.Texts texts;
        /** Whether run/step/value helpers carry three fixed arguments (RUN3/STEP3/VALUE3). */
        final boolean threeArgs;
        int methodSiteCount, propSiteCount;

        Fragments(ClassDesc cls, Set<Integer> blocks, B1Symbols symbols, int leafPad, boolean plainThis,
                  boolean noCold, int coldBudget, int coldRunBytes, int grain, B1ClassFileEmitter.Texts texts, boolean threeArgs) {
            this.grain = grain;
            this.texts = texts;
            this.threeArgs = threeArgs;
            this.cls = cls;
            this.blocks = blocks;
            this.symbols = symbols;
            this.leafPad = leafPad;
            this.plainThis = plainThis;
            this.noCold = noCold;
            this.coldBudget = coldBudget;
            this.coldRunBytes = coldRunBytes;
        }
        int runParams() { return threeArgs ? 7 : 6; }
        MethodTypeDesc stepSig() { return threeArgs ? STEP3 : STEP; }
        MethodTypeDesc valueSig() { return threeArgs ? VALUE3 : VALUE; }
        SiteRef methodSite(String name, int symbol) {
            if (texts == null) {
                return new SiteRef(DynamicConstantDesc.ofNamed(METHOD_SITE_BOOTSTRAP, "m" + methodSiteCount++, METHOD_SITE, name, symbol), null, 0);
            }
            return new SiteRef(null, DynamicConstantDesc.ofNamed(METHOD_SITES_BOOTSTRAP, "methodSites", METHOD_SITE.arrayType(), texts.methodBlob),
                    texts.methodSite(name, symbol));
        }
        SiteRef propSite(String name, int symbol) {
            if (texts == null) {
                return new SiteRef(DynamicConstantDesc.ofNamed(PROP_SITE_BOOTSTRAP, "p" + propSiteCount++, PROP_SITE, name, symbol), null, 0);
            }
            return new SiteRef(null, DynamicConstantDesc.ofNamed(PROP_SITES_BOOTSTRAP, "propSites", PROP_SITE.arrayType(), texts.propBlob),
                    texts.propSite(name, symbol));
        }
        String helper(MethodTypeDesc type, Consumer<B1BytecodeEmit> emit) {
            String name = "fragment" + methods.size();
            methods.add(new Helper(name,type,emit,null));
            return name;
        }
        String coldHelper(MethodTypeDesc type, java.util.function.BiConsumer<CodeBuilder, LineStores> cold) {
            String name = "coldBranch" + methods.size();
            methods.add(new Helper(name,type,null,cold));
            return name;
        }
        /** The values (by identity) a fragmented block has measured, and those of them cut out as helpers. */
        final Set<Expr> measured = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Expr> cuts = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Each measured value's cost once its cut operands count one node each. */
        final Map<Expr, Integer> costs = new IdentityHashMap<>();

        /** One node of the walk of a value being measured: its own cost (the node and its arguments) and its
         * operands' remaining costs. */
        private static final class Piece {
            final Expr expr;
            int own;
            final List<Piece> operands = new ArrayList<>();
            int cost;
            Piece(Expr expr, int own) { this.expr = expr; this.own = own; }
        }

        /** Partitions the tree of a value into pieces of at most {@link #grain} IR nodes: bottom-up, a node whose
         * remaining cost exceeds the grain cuts its costliest operands out (each then costs it one call). The cuts
         * are the values the emitter delegates; everything else stays inline in its helper. */
        void measure(Expr root) {
            ArrayDeque<Piece> open = new ArrayDeque<>();
            int[] literal = {0};
            B1Analysis.walk(root, new B1Analysis.Visitor() {
                @Override public boolean expr(Expr e) {
                    measured.add(e);
                    open.push(new Piece(e, literal[0] > 0 ? 0 : 1));
                    if (e instanceof ArrayValue a && B1LiteralBlob.useBlob(a)) literal[0]++; // one immutable constant
                    return true;
                }
                @Override public boolean argument(Argument a) {
                    if (literal[0] == 0 && !open.isEmpty()) open.peek().own++;
                    return true;
                }
                @Override public void leave(Expr e) {
                    Piece piece = open.pop();
                    if (e instanceof ArrayValue a && B1LiteralBlob.useBlob(a)) literal[0]--;
                    int cost = piece.own;
                    for (Piece operand : piece.operands) cost += operand.cost;
                    if (e instanceof ArrayValue a && a.items().size() > 4 && !B1LiteralBlob.useBlob(a)) {
                        // a long array emits its items in helpers of Fragments.grain items itself (array()): one unit
                        cost = Math.min(cost, grain + 1);
                    } else if (cost > grain) {
                        List<Piece> bySize = new ArrayList<>(piece.operands);
                        bySize.sort((x, y) -> Integer.compare(y.cost, x.cost));
                        for (Piece operand : bySize) {
                            if (cost <= grain || operand.cost <= 1) break;
                            cuts.add(operand.expr);
                            cost -= operand.cost - 1;
                        }
                    }
                    piece.cost = cost;
                    costs.put(e, cost);
                    if (!open.isEmpty()) open.peek().operands.add(piece);
                }
            });
        }

        String value(Expr e, boolean constExpr) {
            return ids.computeIfAbsent(e, ignored -> helper(valueSig(), body -> { body.inConstExpr = constExpr; body.inline(e); body.c.areturn(); }));
        }
    }
}
