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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import pl.codeloom.php.b1.B1Analysis.Doubles;
import pl.codeloom.php.b1.B1Analysis.Facts;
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
    /** The slot strategy of a method: FRAME for a frame function's run, a fast function's runFiber, a generator's
     * resume body and every outlined region and fragment; JVM_LOCAL for a fast function's run; LEAF for runLeaf. */
    enum Mode { FRAME, JVM_LOCAL, LEAF }

    private static final ClassDesc GENERATOR = runtime("B1Generator"), BUILTINS = runtime("B1Builtins"), BUILTIN = runtime("B1Builtin"),
            BYTES = runtime("B1Bytes"), OBJECTS = ClassDesc.of("java.util.Objects");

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
    /** JVM long locals of B1Cfg.longLocals and JVM double locals of the float CVs (B1Analysis.Doubles). */
    final Map<Integer, Integer> longs = new HashMap<>(), doubleSlots = new HashMap<>();
    final Doubles doubles;
    /** The blocks outside this chunk that it jumps to: each returns its pc to the region dispatcher. */
    final Set<Integer> edges = new TreeSet<>();
    /** The current block (or helper) is fragmented: its expression trees are emitted as helper methods. */
    boolean fragment;
    boolean diagnosticBoundary, deferredCv;
    Expr assignedOperand;
    /** The prologue's jump to the entry block (-1: none); it falls through when the entry is emitted first. */
    int fallInto = -1;

    B1BytecodeEmit(B1Cfg cfg, CodeBuilder c, LineStores lines, List<byte[]> blobs, Chunk chunk, Fragments fragments,
                   Mode mode, Facts facts) {
        this.cfg = cfg;
        this.c = c;
        this.lines = lines;
        this.blobs = blobs;
        this.chunk = chunk;
        this.fragments = fragments;
        f = cfg.function();
        frame = chunk == null ? ref() : 6;
        result = ref();
        pending = ref();
        keptBase = B1Analysis.mayKeep(cfg, fragments.plainThis) ? c.allocateLocal(TypeKind.INT) : -1;
        labels = new Label[chunk != null && chunk.end() == 0 ? 0 : cfg.blocks().size()];
        for (int i = 0; i < labels.length; i++) labels[i] = c.newLabel();
        ranges = new B1CfgLayout.Ranges(c, lines, labels.length);
        doubles = facts.doubles();
        slots = switch (mode) {
            case FRAME -> new Frame();
            case JVM_LOCAL -> new JvmLocal(facts);
            case LEAF -> new Leaf(facts);
        };
        lines.sink = slots::storeLine;
        // A region or fragment receives the frame as a parameter; run's prologue activates once it stored it.
        lines.active = chunk != null;
    }

    int ref() { return c.allocateLocal(TypeKind.REFERENCE); }
    /** The id of a folded symbol in the registry this unit is linked with. */
    int sym(String folded) { return fragments.symbols.of(folded); }
    /** The frame and the context: the receiver and first argument of B1Frame's instance helpers. */
    void frameCtx() { c.aload(frame).aload(0); }
    Frame frameSlots() { return (Frame) slots; }
    String display() { return f.owner() == null ? f.name() : f.owner() + "::" + f.name(); }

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
        List<B1Cfg.Block> order = B1CfgLayout.emissionOrder(cfg, chunk);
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
            if (keptHandlers != null && block.exceptional() >= 0 && B1Analysis.mayKeepAny(block.op(), fragments.plainThis))
                keptHandlers[block.exceptional()] = true;
            int next = k + 1 < order.size() ? order.get(k + 1).label() : -1;
            fragment = fragments.blocks.contains(block.label());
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
                boolean drain = B1Analysis.mayKeep(key, fragments.plainThis) || B1Analysis.mayKeep(value, fragments.plainThis);
                if (!clean.slots().isEmpty() || drain) {
                    int status = c.allocateLocal(TypeKind.INT);
                    c.istore(status);
                    cleanup(clean,false);
                    if (drain) drainKept();
                    c.iload(status);
                }
                c.ireturn();
            }
            case B1Cfg.Receive(int slot) -> {
                slots.storeTemp(slot, true, () -> c.aload(frame).getfield(FRAME,"generator",GENERATOR)
                        .invokevirtual(GENERATOR,"receive",sig(CD_Object)));
                c.pop();
            }
            case B1Cfg.ResolveCall(Target target, int calleeSlot) -> {
                slots.storeTemp(calleeSlot, false, () -> resolve(target,ref(),ref()));
                c.pop();
                if (B1Analysis.mayKeep(target.receiver(), fragments.plainThis)) drainKept();
            }
            case B1Cfg.SendCall(Argument arg, int index, int slot) -> send(arg,index,callee(slot));
            case B1Cfg.InvokeCall(Call call, int slot, int dest) -> {
                int calleeLocal = callee(slot);
                slots.storeTemp(dest, true, () -> {
                    Target t = call.target();
                    int receiver = ref(), dynamic = ref();
                    switch (t.kind()) {
                        case null -> throw new IllegalStateException("call without a dispatch kind"); // javac then checks every kind
                        case DYNAMIC -> {
                            expr(t.receiver());
                            c.astore(dynamic).aload(0).aload(dynamic).invokevirtual(CTX,"receiver",sig(OBJ,CD_Object));
                        }
                        case CONSTRUCTOR, METHOD -> { slots.loadTemp(((StoreTemp) t.receiver()).id()); c.checkcast(OBJ); }
                        case STATIC -> {
                            if (fiberStatic(t)) c.aconst_null();
                            else if (t.receiver() instanceof Literal(Object cls)) c.aload(0).aload(calleeLocal).aload(1).ldc((String) cls)
                                    .invokevirtual(CTX,"staticReceiver",sig(OBJ,CALLABLE,OBJ,CD_String));
                            else {
                                slots.loadTemp(((StoreTemp) t.receiver()).id()); c.astore(dynamic);
                                c.aload(0).aload(calleeLocal).aload(1).aload(dynamic)
                                        .invokevirtual(CTX,"dynamicStaticReceiver",sig(OBJ,CALLABLE,OBJ,CD_Object));
                            }
                        }
                        case FUNCTION -> c.aconst_null();
                    }
                    c.astore(receiver);
                    invoke(call,calleeLocal,receiver,dynamic);
                });
                c.pop();
                cleanup(call.cleanup(),false);
                if (call.target().kind() == Dispatch.DYNAMIC && B1Analysis.mayKeep(call.target().receiver(), fragments.plainThis)) drainKept();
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
                line(test.at().line()); truth(test.value());
                if (diagnosticBoundary || fragment) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
                cleanup(test.cleanup(),false);
                if (B1Analysis.mayKeep(test.value(), fragments.plainThis)) drainKept();
                c.ifeq(target(no));
            }
            case B1Cfg.StartEach(Each each) -> {
                line(each.source().at().line());
                slots.startEach(each);
                cleanup(each.source().cleanup(),false);
                if (B1Analysis.mayKeep(each.source().value(), fragments.plainThis)) drainKept();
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
                    case Bind _, CoalesceDim _, Unset _, Global _, StaticVar _, Echo _, Return _, Raise _, Evaluate _ -> null;
                };
                action(action);
                assignedOperand = null;
                if (diagnosticBoundary || fragment) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
                if (B1Analysis.mayKeep(action, fragments.plainThis)) drainKept();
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
    void drainKept() {
        if (keptBase >= 0) c.aload(0).iload(keptBase).invokevirtual(CTX, "drainKept", sig(CD_void, CD_int));
    }

    // ================================================================ statements

    void action(Action action) {
        switch (action) {
            case Echo(Expr value) -> { c.aload(0); expr(value); c.invokevirtual(CTX,"echo",sig(CD_void,CD_Object)); }
            case Write(int id, Expr value) -> {
                if (doubleSlots.containsKey(id)) { emitDouble(value); c.dstore(doubleSlots.get(id)); }
                else if (longs.containsKey(id)) c.loadConstant((Long) ((Literal) value).value()).lstore(longs.get(id));
                else slots.writeCv(id, () -> expr(value));
            }
            case Bind(int id, Expr source) -> slots.bindCv(id, () -> place(source));
            case WriteGlobal(Expr name, Expr value) -> {
                int n = ref(), v = ref();
                expr(name); c.astore(n);
                expr(value); c.astore(v);
                c.aload(0).aload(n).invokevirtual(CTX,"globalPlace",sig(REF,CD_Object)).aload(0).aload(v)
                        .invokevirtual(REF,"set",sig(CD_void,CTX,CD_Object));
            }
            case WriteStatic(StaticProperty p, Expr value) -> {
                place(p); c.aload(0); expr(value);
                c.invokevirtual(REF,"setProperty",sig(CD_void,CTX,CD_Object));
            }
            case Global(int id) -> slots.globalCv(id);
            case StaticVar(int id, Expr init) -> {
                // Frame bodies only (B1Analysis.fastEligible): the CV binds to the function's static slot.
                Label bound = c.newLabel();
                frameCtx(); c.loadConstant(id).aload(2).invokevirtual(FRAME,"bindStatic",sig(CD_boolean,CTX,CD_int,CALLABLE)).ifeq(bound);
                if (init != null) slots.writeCv(id, () -> expr(init));
                c.labelBinding(bound);
            }
            case Unset(Expr root, Expr key) -> {
                if (key == null) switch (root) {
                    case Property(Expr recv, String name) -> {
                        c.aload(0); expr(recv); c.ldc(name).invokevirtual(CTX,"unsetProperty",sig(CD_void,CD_Object,CD_String));
                    }
                    case NamedProperty(Expr recv, Expr name, boolean quiet) -> {
                        c.aload(0); expr(recv); expr(name); c.invokevirtual(CTX,"unsetNamedProperty",sig(CD_void,CD_Object,CD_Object));
                    }
                    case StaticProperty p -> c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX,"unsetStaticProperty",sig(CD_void,CD_String,CD_String));
                    case GlobalVar(Expr name, boolean quiet) -> { c.aload(0); expr(name); c.invokevirtual(CTX,"unsetGlobal",sig(CD_void,CD_Object)); }
                    default -> slots.unsetCv(((Read) root).local());
                }
                else if (nestedUnset(root)) {
                    unsetPlace(root); c.aload(0); expr(key);
                    c.invokestatic(REF,"unsetElementOf",sig(CD_void,REF,CTX,CD_Object));
                }
                else { place(root); c.aload(0); expr(key); c.invokevirtual(REF,"unsetElement",sig(CD_void,CTX,CD_Object)); }
            }
            case WriteNamedProperty(Expr recv, Expr name, Expr value) -> {
                // ZEND_ASSIGN_OBJ: computed operands are evaluated first and owned by their temporaries; CV and
                // property-chain operands are fetched when the assignment executes, after the value (PHP's
                // delayed fetches), so the value's side effects cannot free an operand still in use.
                boolean deferRecv = B1Analysis.delayable(recv), deferName = B1Analysis.delayable(name);
                int r = -1, n = -1, v = ref();
                if (deferRecv) recv = held(recv); else { r = ref(); expr(recv); c.astore(r); }
                if (deferName) name = held(name); else { n = ref(); expr(name); c.astore(n); }
                expr(value); c.astore(v);
                if (deferRecv) expr(recv); else c.aload(r);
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
                int[] indices = new int[keys.size()];
                for (int i = 0; i < keys.size(); i++) {
                    if (dim.early(i)) { expr(keys.get(i)); indices[i] = ref(); c.astore(indices[i]); }
                }
                expr(dim.value()); int v = ref(); c.astore(v);
                place(dim.root());
                for (int i = 0; i < keys.size(); i++) {
                    c.aload(0);
                    boolean append = keys.get(i) == null;
                    if (append) c.aconst_null();
                    else if (dim.early(i)) c.aload(indices[i]);
                    else expr(keys.get(i));
                    c.loadConstant(append ? 1 : 0);
                    if (i + 1 < keys.size()) c.invokevirtual(REF,"child",sig(REF,CTX,CD_Object,CD_boolean));
                    else c.aload(v).invokevirtual(REF,"writeElement",sig(CD_void,CTX,CD_Object,CD_boolean,CD_Object));
                }
            }
            case WriteProperty(Expr recv, String name, Expr value) -> {
                expr(value); int val = ref(); c.astore(val);
                expr(recv); c.checkcast(OBJ).aload(0).ldc(name).aload(val)
                        .loadConstant(sym("->" + name)).swap()
                        .invokevirtual(OBJ,"writeAt",sig(CD_void,CTX,CD_String,CD_int,CD_Object));
            }
            case Return(Expr value) -> {
                expr(value);
                if (!B1Analysis.scalar(value)) c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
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

    void boxLong() { c.invokestatic(CD_Long,"valueOf",sig(CD_Long,CD_long)); }
    void boxDouble() { c.invokestatic(CD_Double,"valueOf",sig(CD_Double,CD_double)); }
    void bool() { c.invokestatic(CD_Boolean,"valueOf",sig(CD_Boolean,CD_boolean)); }

    void literal(Object value) {
        if (value == null) c.aconst_null();
        else if (value instanceof Long n) { c.loadConstant(n); boxLong(); }
        else if (value instanceof Boolean b) c.getstatic(CD_Boolean,b ? "TRUE" : "FALSE",CD_Boolean);
        else if (value instanceof Double d) c.loadConstant(d).invokestatic(CD_Double,"valueOf",sig(CD_Double,CD_double));
        else if (value instanceof byte[] || value instanceof String text && text.getBytes(StandardCharsets.UTF_8).length > B1LiteralBlob.BYTE_THRESHOLD) blob(new Literal(value),CD_Object);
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
        MethodTypeDesc signature = STEP.changeReturnType(CD_void).insertParameterTypes(7,type);
        String name = fragments.helper(signature, body -> {
            int mid = (start + end) >>> 1;
            body.range(type,7,start,mid,batch,item);
            body.range(type,7,mid,end,batch,item);
            body.c.return_();
        });
        for (int i = 0; i < 6; i++) c.aload(i);
        c.aload(frame).aload(carrier).invokestatic(fragments.cls,name,signature);
    }

    // ================================================================ conditions and floats

    /** isset() of a place as a JVM boolean: magic properties ask __isset, ArrayAccess objects offsetExists. */
    void isset(Expr place) {
        if (place instanceof This) { c.aload(1).invokestatic(OBJECTS,"nonNull",sig(CD_boolean,CD_Object)); return; }
        if (place instanceof QuietProperty(Expr recv, String name)) {
            expr(recv); c.aload(0).ldc(name).loadConstant(sym("->" + name))
                    .invokestatic(CTX,"issetProperty",sig(CD_boolean,CD_Object,CTX,CD_String,CD_int));
        } else if (place instanceof NamedProperty(Expr recv, Expr name, boolean quiet)) {
            c.aload(0); expr(recv); expr(name); c.invokevirtual(CTX,"issetNamedProperty",sig(CD_boolean,CD_Object,CD_Object));
        } else if (place instanceof StaticProperty p) {
            c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX,"issetStaticProperty",sig(CD_boolean,CD_String,CD_String));
        } else if (place instanceof Dim(Expr base, Expr key, boolean quiet) && quiet) {
            c.aload(0); expr(base); expr(key); c.invokevirtual(CTX,"issetDim",sig(CD_boolean,CD_Object,CD_Object));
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
                        case ADD, MOD, CONCAT, AND, OR, COALESCE, ELVIS, MUL, SUB, DIV, SL, SR, BW_AND, BW_OR, BW_XOR ->
                                throw new IllegalStateException("not a comparison: " + b.op());
                    }, yes);
                    c.iconst_0().goto_(done).labelBinding(yes).iconst_1().labelBinding(done);
                    return;
                }
                case Binary b when comparison(b.op()) -> {
                    boolean identity = b.op() == Operator.IDENTICAL || b.op() == Operator.NOT_IDENTICAL;
                    if (!identity) c.aload(0);
                    if (b.deferredLeft()) { expr(b.right()); expr(b.left()); c.swap(); }
                    else { expr(b.left()); expr(b.right()); }
                    if (identity) {
                        c.invokestatic(CTX,"identicalTest",sig(CD_boolean,CD_Object,CD_Object));
                        if (b.op() == Operator.NOT_IDENTICAL) c.iconst_1().ixor();
                    } else c.loadConstant(b.op().ordinal()).invokevirtual(CTX,"test",sig(CD_boolean,CD_Object,CD_Object,CD_int));
                    cleanup(b.consumed(), false);
                    return;
                }
                case StoreTemp(int id, Call call) when B1Analysis.typeTest(call) != null -> {
                    line(call.at().line());
                    expr(call.args().getFirst().value());
                    switch (B1Analysis.typeTest(call)) {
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
                // Every other value is tested through the runtime's truth.
                case Binary _, StoreTemp _, Yield _, Literal _, Read _, This _, Property _, ArrayValue _, Prepared _,
                     LoadTemp _, Dim _, QuietRead _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _,
                     IncrementPlace _, Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Allocate _, Call _,
                     Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _,
                     StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> {}
            }
        }
        expr(e); c.invokestatic(CTX,"truth",sig(CD_boolean,CD_Object));
    }

    /** The operators B1RequestContext.test and identicalTest compare with. */
    static boolean comparison(Operator op) {
        return switch (op) {
            case IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE -> true;
            case ADD, MOD, CONCAT, AND, OR, COALESCE, ELVIS, MUL, SUB, DIV, SL, SR, BW_AND, BW_OR, BW_XOR -> false;
        };
    }

    /** A comparison of float operands (=== needs both to be floats; the others compare an int as a float). */
    boolean doubleComparison(Binary b) {
        if (doubleSlots.isEmpty() || !doubles.operand(b.left()) || !doubles.operand(b.right())) return false;
        return switch (b.op()) {
            case LT, LE, GT, GE, EQ, NE -> doubles.of(b.left()) || doubles.of(b.right());
            case IDENTICAL, NOT_IDENTICAL -> doubles.of(b.left()) && doubles.of(b.right());
            case ADD, MOD, CONCAT, AND, OR, COALESCE, ELVIS, MUL, SUB, DIV, SL, SR, BW_AND, BW_OR, BW_XOR -> false;
        };
    }

    /** A float CV, an assignment to one (these have no object form) or pure float arithmetic. */
    boolean floatNode(Expr e) {
        return switch (e) {
            case Read(int id) -> doubleSlots.containsKey(id);
            case Assign(int id, Expr value) -> doubleSlots.containsKey(id);
            case Update(int id, Binary value) -> doubleSlots.containsKey(id);
            case Binary b -> doubles.direct(b);
            case Yield _, Literal _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _,
                 Not _, Choose _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _,
                 Forward _, Eval _, DynamicAllocate _, StoreTemp _, Allocate _, Call _, InstanceOf _, UpdatePlace _,
                 ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> false;
        };
    }

    /** Pushes a float-typed expression (or an int literal) as a JVM double. */
    void emitDouble(Expr e) {
        switch (e) {
            case Literal(Long n) -> c.loadConstant((double) n);
            case Literal(Double d) -> c.loadConstant(d);
            case Read(int id) -> c.dload(doubleSlots.get(id));
            case StoreTemp(int id, Expr value) -> emitDouble(value);
            case Assign(int id, Expr value) -> { emitDouble(value); c.dup2().dstore(doubleSlots.get(id)); }
            case Update(int id, Binary value) -> { emitDouble(value); c.dup2().dstore(doubleSlots.get(id)); }
            case Choose(Expr test, Expr yes, Expr no) -> {
                Label otherwise = c.newLabel(), done = c.newLabel();
                truth(test); c.ifeq(otherwise); emitDouble(yes); c.goto_(done).labelBinding(otherwise); emitDouble(no); c.labelBinding(done);
            }
            case Binary b when doubles.direct(b) -> {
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
                         BW_AND, BW_OR, BW_XOR -> throw new IllegalStateException("not float arithmetic: " + b.op());
                }
            }
            case Binary b -> { binary(b); c.checkcast(CD_Double).invokevirtual(CD_Double,"doubleValue",sig(CD_double)); }
            case Literal _, Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _,
                 Not _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _, Forward _,
                 Eval _, DynamicAllocate _, Allocate _, Call _, InstanceOf _, UpdatePlace _, ByReference _, Convert _,
                 Constant _, Include _, GlobalVar _, Silence _, ListDim _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ ->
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
        if (fragment && a.items().size() > 4) {
            int array = ref(); c.astore(array);
            range(ARRAY,array,0,a.items().size(),2,(body,i,carrier) -> {
                body.c.aload(carrier);
                body.item(a.items().get(i));
                body.c.pop();
            });
            c.aload(array);
        } else for (Item item : a.items()) item(item);
    }

    void item(Item item) {
        c.aload(0);
        if (item.key() != null) expr(item.key());
        if (item.value() instanceof ByReference(Expr source)) {
            refPlace(source,false); c.aload(0).invokevirtual(REF,"asReference",sig(REF,CTX));
        } else expr(item.value());
        if (item.key() == null) c.invokevirtual(ARRAY,"append",sig(ARRAY,CTX,CD_Object));
        else c.invokevirtual(ARRAY,"putInit",sig(ARRAY,CTX,CD_Object,CD_Object));
        if (item.value() instanceof StoreTemp temp) cleanup(new ReleaseTemps(List.of(new ReleaseTemp(temp.id()))),false);
    }

    void expr(Expr value) {
        boolean assigned = assignedOperand != null && !B1Analysis.walk(value, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) { return e != assignedOperand; }
        });
        if (fragment && !assigned && !(value instanceof Read || value instanceof Literal || value instanceof This)) {
            for (int i = 0; i < 6; i++) c.aload(i);
            c.aload(frame).invokestatic(fragments.cls,fragments.value(value),VALUE);
        } else inline(value);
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
                c.aload(0); expr(base); expr(key);
                c.loadConstant(quiet ? 1 : 0).invokevirtual(CTX,"dim",sig(CD_Object,CD_Object,CD_Object,CD_boolean));
            }
            case Update(int id, Binary value) -> {
                Expr previous = assignedOperand;
                assignedOperand = directOperand(value.left());
                slots.updateCv(id, () -> expr(value));
                assignedOperand = previous;
                if (diagnosticBoundary) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
            }
            case Increment(int id, boolean up, boolean prefix) -> slots.incrementCv(id, up, prefix);
            case Cast(Expr value, boolean string) -> {
                c.aload(0); expr(value); c.invokevirtual(CTX,string ? "string" : "castLong",sig(string ? CD_String : CD_Object,CD_Object));
            }
            case IncrementPlace(Property(Expr recv, String name), boolean up, boolean prefix) -> {
                expr(recv); c.checkcast(OBJ).aload(0).ldc(name).loadConstant(sym("->" + name))
                        .loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                        .invokevirtual(OBJ,"incrementAt",sig(CD_Object,CTX,CD_String,CD_int,CD_boolean,CD_boolean));
            }
            case IncrementPlace(GlobalVar(Expr name, boolean quiet), boolean up, boolean prefix) -> {
                c.aload(0); expr(name); c.invokevirtual(CTX,"globalPlaceRW",sig(REF,CD_Object));
                c.aload(0).loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                        .invokevirtual(REF,"increment",sig(CD_Object,CTX,CD_boolean,CD_boolean));
            }
            case IncrementPlace(Expr p, boolean up, boolean prefix) -> {
                place(p); c.aload(0).loadConstant(up ? 1 : 0).loadConstant(prefix ? 1 : 0)
                        .invokevirtual(REF,"increment",sig(CD_Object,CTX,CD_boolean,CD_boolean));
            }
            case CheckedReturn(Expr value, boolean missing) -> {
                frameCtx(); c.ldc(f.returnType());
                if (missing) c.aconst_null(); else expr(value);
                c.loadConstant(missing ? 1 : 0).invokevirtual(FRAME,"checkReturn",sig(CD_Object,CTX,CD_String,CD_Object,CD_boolean));
            }
            case PassedArguments _ -> { frameCtx(); c.invokevirtual(FRAME,"traceArguments",sig(ARRAY,CTX)); }
            case IsSet(Expr e) -> { isset(e); bool(); }
            case Not(Expr e) -> { truth(e); c.iconst_1().ixor(); bool(); }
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
            case GlobalVar(Expr name, boolean quiet) -> {
                c.aload(0);
                if (name == null) c.invokevirtual(CTX,"globalsArray",sig(ARRAY));
                else { expr(name); c.invokevirtual(CTX,quiet ? "globalQuiet" : "globalRead",sig(CD_Object,CD_Object)); }
            }
            case Silence(Expr value) -> silence(value, false);
            case ListDim(Expr base, Expr key) -> {
                c.aload(0); expr(base); expr(key); c.invokevirtual(CTX,"listDim",sig(CD_Object,CD_Object,CD_Object));
            }
            case Include(Expr path, int kind, IrSourceSpan at) -> {
                line(at.line()); c.aload(0); expr(path);
                c.loadConstant(kind).aload(2).getfield(CALLABLE,"methodBudget",CD_int).aload(1)
                        .invokevirtual(CTX,"include",sig(CD_Object,CD_Object,CD_int,CD_int,OBJ));
            }
            case Assign(int id, Expr value) -> {
                Expr previous = assignedOperand;
                assignedOperand = directOperand(value);
                slots.assignCv(id, () -> expr(value));
                assignedOperand = previous;
                if (diagnosticBoundary) c.aload(0).invokevirtual(CTX,"finishDiagnostic",sig(CD_void));
            }
            case InstanceOf(Expr value, String type, Expr dynamicClass) -> {
                c.aload(0); expr(value);
                if (dynamicClass == null) c.ldc(lower(type)).invokevirtual(CTX,"instanceOf",sig(CD_boolean,CD_Object,CD_String));
                else { expr(dynamicClass); c.invokevirtual(CTX,"instanceOfDynamic",sig(CD_boolean,CD_Object,CD_Object)); }
                bool();
            }
            case ClassConstant(Expr cls, String name) -> {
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
            case StaticProperty p -> { place(p); c.aload(0).invokevirtual(REF,"readProperty",sig(CD_Object,CTX)); }
            case QuietProperty(Expr recv, String name) -> {
                expr(recv); c.aload(0).ldc(name).loadConstant(sym("->" + name))
                        .invokestatic(CTX,"quietProperty",sig(CD_Object,CD_Object,CTX,CD_String,CD_int));
            }
            case Property(Expr recv, String name) -> {
                expr(recv); c.aload(0).ldc(name).loadConstant(sym("->" + name))
                        .invokestatic(CTX,"readProperty",sig(CD_Object,CD_Object,CTX,CD_String,CD_int));
            }
            case Binary binary -> binary(binary);
            case StoreTemp(int id, Expr value) -> {
                int mark = B1Analysis.mayKeep(value, fragments.plainThis) ? c.allocateLocal(TypeKind.INT) : -1;
                if (mark >= 0) c.aload(0).invokevirtual(CTX, "keptMark", sig(CD_int)).istore(mark);
                if (value instanceof ArrayValue array && !B1LiteralBlob.useBlob(array)) {
                    array(array,id);
                } else {
                    slots.storeTemp(id, B1Analysis.owned(value), () -> expr(value));
                    if (value instanceof Call call) cleanup(call.cleanup(), false);
                    if (value instanceof Binary b && b.preservesValue()) cleanup(b.consumed(),false);
                }
                if (mark >= 0) c.aload(0).iload(mark).invokevirtual(CTX, "drainKept", sig(CD_void, CD_int));
            }
            case Allocate(String name, IrSourceSpan at) -> {
                line(at.line());
                c.aload(0).ldc(lower(name)).ldc(name).invokevirtual(CTX,"allocate",sig(OBJ,CD_String,CD_String));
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
            case ADD -> runtimeOperator("add");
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
            case IDENTICAL, NOT_IDENTICAL -> {
                c.loadConstant(op == Operator.IDENTICAL ? 1 : 0).invokestatic(CTX,"identical",sig(CD_Object,CD_Object,CD_Object,CD_boolean));
                // the context loaded first is not needed by the static form
                c.swap().pop();
            }
            case LT, LE, GT, GE, EQ, NE -> c.loadConstant(op.ordinal()).invokevirtual(CTX,"compare",sig(CD_Object,CD_Object,CD_Object,CD_int));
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
                for (StoreTemp t : p.operands()) { expr(t); c.pop(); }
                place(p.result());
            }
            case StoreTemp t -> place(t.value());
            case StaticProperty p -> c.aload(0).ldc(p.owner()).ldc(p.name()).invokevirtual(CTX,"staticProperty",sig(REF,CD_String,CD_String));
            case Read local -> slots.placeCv(local.local());
            case Dim dim -> {
                place(dim.base()); c.aload(0); expr(dim.key()); c.iconst_0()
                        .invokevirtual(REF,"child",sig(REF,CTX,CD_Object,CD_boolean));
            }
            case Property prop -> {
                expr(prop.receiver()); c.checkcast(OBJ).aload(0).ldc(prop.name()).loadConstant(sym("->" + prop.name()))
                        .invokevirtual(OBJ,"propertyAt",sig(REF,CTX,CD_String,CD_int));
            }
            case Yield _, Literal _, This _, ArrayValue _, LoadTemp _, QuietRead _, IsSet _, Not _, Choose _, Update _,
                 Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _, Forward _, Eval _,
                 DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _,
                 Convert _, Constant _, Include _, Silence _, ListDim _, QuietProperty _, ClassConstant _, Clone _ -> throw new IllegalStateException("not a place: " + root);
            case GlobalVar(Expr name, boolean quiet) -> {
                if (name == null) throw new IllegalStateException("$GLOBALS is no place");
                c.aload(0); expr(name); c.invokevirtual(CTX,"globalPlace",sig(REF,CD_Object));
            }
            case NamedProperty(Expr recv, Expr name, boolean quiet) -> {
                c.aload(0); expr(recv); expr(name); c.invokevirtual(CTX,"namedPropertyPlace",sig(REF,CD_Object,CD_Object));
            }
        }
    }

    /** A place fetched for a reference (FETCH_*_W, ZEND_FETCH_REF). FE_RESET_RW reads a CV source, so an
     * undefined one warns (and stays undefined); a string offset cannot become a reference. */
    void refPlace(Expr root, boolean foreachSource) {
        switch (root) {
            case Prepared p -> {
                for (StoreTemp t : p.operands()) { expr(t); c.pop(); }
                refPlace(p.result(),foreachSource);
            }
            case StoreTemp t -> refPlace(t.value(),foreachSource);
            case Read local when foreachSource -> slots.placeRW(local.local());
            case Dim dim -> {
                place(dim.base()); c.aload(0); expr(dim.key());
                c.invokevirtual(REF,"childRef",sig(REF,CTX,CD_Object));
            }
            case Read _, Property _, StaticProperty _, Yield _, Literal _, This _, ArrayValue _, LoadTemp _, QuietRead _,
                 IsSet _, Not _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _,
                 Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _, Call _, Assign _,
                 InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> place(root);
        }
    }

    /** ZEND_ASSIGN_DIM_OP / OBJ_OP / STATIC_PROP_OP: early keys, the value, RW fetches, then the operator. */
    void updatePlace(UpdatePlace u) {
        List<Expr> keys = u.keys();
        int[] early = new int[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            if (u.early(i)) { expr(keys.get(i)); early[i] = ref(); c.astore(early[i]); }
        }
        expr(u.value()); int v = ref(); c.astore(v);
        if (keys.isEmpty() && u.root() instanceof Property prop) {
            // ZEND_ASSIGN_OBJ_OP: __get/__set handle a property the class overloads
            expr(prop.receiver()); c.checkcast(OBJ).aload(0).ldc(prop.name()).loadConstant(u.op().ordinal()).aload(v)
                    .invokevirtual(OBJ,"assignOpProperty",sig(CD_Object,CTX,CD_String,CD_int,CD_Object));
            return;
        }
        if (keys.isEmpty() && u.root() instanceof NamedProperty(Expr recv, Expr name, boolean quiet)) {
            c.aload(0); expr(recv); expr(name); c.loadConstant(u.op().ordinal()).aload(v)
                    .invokevirtual(CTX,"assignOpNamedProperty",sig(CD_Object,CD_Object,CD_Object,CD_int,CD_Object));
            return;
        }
        switch (u.root()) {
            case Read local -> slots.placeRW(local.local());
            case GlobalVar(Expr name, boolean quiet) -> { c.aload(0); expr(name); c.invokevirtual(CTX,"globalPlaceRW",sig(REF,CD_Object)); }
            case Property prop -> {
                expr(prop.receiver()); c.checkcast(OBJ).aload(0).ldc(prop.name()).invokevirtual(OBJ,"propertyRW",sig(REF,CTX,CD_String));
            }
            case Prepared _, StoreTemp _, StaticProperty _, Dim _, Yield _, Literal _, This _, ArrayValue _, LoadTemp _,
                 QuietRead _, IsSet _, Not _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _,
                 IncrementPlace _, Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _,
                 Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, Silence _, ListDim _,
                 QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> place(u.root());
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
                 UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> false;
        };
    }

    /** FETCH_DIM_UNSET / FETCH_OBJ_UNSET: the containers on the path exist or end it (null). */
    void unsetPlace(Expr root) {
        switch (root) {
            case Prepared p -> {
                for (StoreTemp t : p.operands()) { expr(t); c.pop(); }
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
                 Not _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _,
                 Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _,
                 UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> place(root);
        }
    }

    /** Evaluates the held keys of a delayed chain now and returns the fetch to emit later. */
    Expr held(Expr delayed) {
        if (!(delayed instanceof Prepared p)) return delayed;
        for (StoreTemp temp : p.operands()) { expr(temp); c.pop(); }
        return p.result();
    }

    // ================================================================ calls

    static boolean fiberStatic(Target t) {
        return t.receiver() instanceof Literal(Object cls) && "fiber".equalsIgnoreCase((String)cls);
    }

    /** Sends argument i: a by-reference-capable variable (the callee decides), or a value, into its slot. */
    void send(Argument arg, int i, int callee) {
        int mark = B1Analysis.mayKeepSend(arg, fragments.plainThis) ? c.allocateLocal(TypeKind.INT) : -1;
        if (mark >= 0) c.aload(0).invokevirtual(CTX, "keptMark", sig(CD_int)).istore(mark);
        boolean stored = arg.value() instanceof StoreTemp || arg.value() instanceof LoadTemp t && t.id() == arg.slot();
        Runnable value = arg.bindVariable() ? () -> slots.sendVariable(arg.value(), i, callee) : () -> {
            frameCtx(); c.aload(callee).loadConstant(i);
            expr(arg.value());
            c.loadConstant(stored ? 1 : 0)
                    .invokevirtual(FRAME,"sendValue",sig(CD_Object,CTX,CALLABLE,CD_int,CD_Object,CD_boolean));
        };
        if (stored) value.run(); else slots.storeTemp(arg.slot(), false, value);
        c.pop();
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
                        .invokestatic(CTX,"namespacedFunction",sig(CALLABLE,CTX,CD_String,CD_String,CD_String));
                // a namespaced name: the Error names it as written
                else if (t.name().indexOf('\\') >= 0) c.ldc(lower(t.name())).ldc(t.name())
                        .invokestatic(CTX,"namespacedFunction",sig(CALLABLE,CTX,CD_String,CD_String,CD_String));
                else c.loadConstant(sym(lower(t.name()))).invokestatic(CTX,"function",sig(CALLABLE,CTX,CD_String,CD_int));
            }
            case METHOD, CONSTRUCTOR -> {
                expr(t.receiver());
                c.checkcast(OBJ).astore(receiver).aload(0).aload(receiver);
                if (t.kind() == Dispatch.CONSTRUCTOR) c.invokevirtual(CTX,"constructor",sig(CALLABLE,OBJ));
                else c.ldc(lower(t.name())).ldc(t.name()).loadConstant(sym(lower(t.name())))
                        .invokevirtual(CTX,"resolve",sig(CALLABLE,OBJ,CD_String,CD_String,CD_int));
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

    void call(Call call) {
        if (intrinsic(call)) return;
        line(call.at().line());
        int receiver = ref(), callee = ref(), dynamic = ref();
        resolve(call.target(),receiver,dynamic);
        c.astore(callee);
        int[] sent = call.args().stream().mapToInt(Argument::slot).toArray();
        if (fragment && sent.length > 2) {
            range(CALLABLE,callee,0,sent.length,1,(body,i,target) -> body.send(call.args().get(i),i,target));
        } else {
            for (int i = 0; i < sent.length; i++) send(call.args().get(i),i,callee);
        }
        invoke(call,callee,receiver,dynamic);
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
        if (t.kind() == Dispatch.DYNAMIC) {
            Label other = c.newLabel();
            c.aload(dynamic).instanceOf(CLOSURE).ifeq(other).aload(frame).aload(dynamic).checkcast(CLOSURE)
                    .putfield(FRAME,"nextClosure",CLOSURE).labelBinding(other);
        }
        c.aload(callee).aload(0).aload(receiver);
        if (sent.length <= 3) for (int slot : sent) slots.loadTemp(slot);
        else slots.arguments(sent);
        slots.moveArguments(callee, sent, B1Analysis.framelessCall(call));
        if (sent.length <= 3) {
            boolean frameless = t.kind() == Dispatch.FUNCTION && sent.length > 0 && sent.length < 3 && t.name().equalsIgnoreCase("implode");
            c.invokevirtual(CALLABLE,(frameless ? "invokeFrameless" : "invoke") + sent.length,fixed(sent.length));
        } else c.invokevirtual(CALLABLE,"invoke",sig(CD_Object,CTX,OBJ,ARGS));
        if (t.kind() == Dispatch.CONSTRUCTOR) {
            c.goto_(done).labelBinding(noCtor).aconst_null().labelBinding(done);
            slots.constructed(((StoreTemp) t.receiver()).id());
        }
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
        /** $id = value as an expression: pushes the assigned value. */
        abstract void assignCv(int id, Runnable value);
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
         * compiles the call frameless, B1Analysis.framelessCall). */
        abstract void moveArguments(int callee, int[] sent, boolean frameless);
        /** Before a constructor call: the leading operands of constructed's protocol (the receiver follows). */
        abstract void constructing(int receiverTemp);
        /** After a constructor call (the receiver and the call's result or null are on the stack). */
        abstract void constructed(int receiverTemp);
    }

    /** CVs and temporaries in the B1Frame's slots, addressed by index. A frame function's run, a fast function's
     * runFiber, a generator's resume body, and the outlined regions and fragments (which get the frame passed). */
    final class Frame extends SlotStrategy {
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
            c.aload(0).aload(2).ldc(f.at().file()).ldc(display()).loadConstant(cfg.tempCount())
                    .loadConstant(f.fileBody() ? 1 : 0)
                    .invokevirtual(CTX,"enter",sig(FRAME,CALLABLE,CD_String,CD_String,CD_int,CD_boolean)).astore(frame);
            if (B1Analysis.usesCalledClass(f)) c.aload(0).aload(frame).aload(1).invokevirtual(CTX,"takeCalled",sig(CD_void,FRAME,OBJ));
            lines.active = true;
            if (f.generator()) {
                // The entry block binds arguments and captures synchronously, even for an
                // unstarted generator. PHP starts the body only on its first iteration.
                c.aload(frame).loadConstant(cfg.entry()).putfield(FRAME,"pc",CD_int);
                B1CfgLayout.step(c,cls,dispatcher,frame);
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
                c.aload(frame); B1CfgLayout.step(c,cls,dispatcher,frame);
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
            c.aload(2).aload(3).aload(4).aload(5).invokevirtual(FRAME,"bindArguments",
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

        void parameter(int i, int required) {
            Param p = f.params().get(i);
            line(p.at().line());
            if (p.variadic()) { frameCtx(); c.loadConstant(i).invokevirtual(FRAME,"bindVariadic",sig(CD_void,CTX,CD_int)); return; }
            Label checked = c.newLabel();
            if (p.defaultValue() != null) {
                Label given = c.newLabel();
                c.aload(frame).loadConstant(i).invokevirtual(FRAME,"supplied",sig(CD_boolean,CD_int)).ifne(given);
                frameCtx(); c.loadConstant(i); expr(p.defaultValue());
                int defaultSlot = -1;
                if (p.defaultValue() instanceof ArrayValue) {
                    defaultSlot = ref();
                    c.dup().astore(defaultSlot);
                }
                c.invokevirtual(FRAME,"write",sig(CD_void,CTX,CD_int,CD_Object));
                if (defaultSlot >= 0) c.aload(0).aload(defaultSlot).invokestatic(OBJ,"release",sig(CD_void,CTX,CD_Object));
                c.goto_(checked).labelBinding(given);
            }
            frameCtx(); c.loadConstant(i).loadConstant(required).loadConstant(f.params().size());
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
            if (deferredCv) diagnosticBoundary = true;
            frameCtx(); c.loadConstant(id).invokevirtual(FRAME,deferredCv ? "readDeferred" : "read",sig(CD_Object,CTX,CD_int));
        }
        @Override void quietCv(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"quiet",sig(CD_Object,CTX,CD_int)); }
        @Override void implicitCv(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"implicit",sig(CD_Object,CTX,CD_int)); }
        @Override void writeCv(int id, Runnable value) {
            frameCtx(); c.loadConstant(id); value.run();
            c.invokevirtual(FRAME,"write",sig(CD_void,CTX,CD_int,CD_Object));
        }
        @Override void assignCv(int id, Runnable value) {
            frameCtx(); c.loadConstant(id); value.run();
            c.invokevirtual(FRAME,"assign",sig(CD_Object,CTX,CD_int,CD_Object));
        }
        @Override void updateCv(int id, Runnable value) {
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
        @Override void unsetCv(int id) { frameCtx(); c.loadConstant(id).invokevirtual(FRAME,"unset",sig(CD_void,CTX,CD_int)); }
        @Override void catchCv(int id) {
            frameCtx();
            c.loadConstant(id).aload(pending).checkcast(THROWN)
                    .invokevirtual(FRAME,"takeException",sig(CD_void,CTX,CD_int,THROWN))
                    .aconst_null().astore(pending);
        }

        @Override void storeTemp(int id, boolean owned, Runnable value) {
            frameCtx(); c.loadConstant(id); value.run();
            c.loadConstant(owned ? 1 : 0).invokevirtual(FRAME,"storeTemp",sig(CD_Object,CTX,CD_int,CD_Object,CD_boolean));
        }
        @Override void holdArray(int id) {
            int partial = ref();
            c.astore(partial);
            storeTemp(id, true, () -> c.aload(partial));
            c.checkcast(ARRAY);
        }
        @Override void loadTemp(int id) { c.aload(frame).loadConstant(id).invokevirtual(FRAME,"temp",sig(CD_Object,CD_int)); }
        @Override void forgetTemp(int id) { c.aload(frame).loadConstant(id).invokevirtual(FRAME,"forgetTemp",sig(CD_void,CD_int)); }
        @Override void release(ReleaseTemps temps, boolean unwind) {
            if (temps.slots().size() > 6) {
                frameCtx();
                indices(temps.slots().stream().mapToInt(ReleaseTemp::id).toArray());
                if (unwind) c.aload(pending).invokevirtual(FRAME,"unwindAll",sig(CD_Throwable,CTX,INTS,CD_Throwable)).astore(pending);
                else c.invokevirtual(FRAME,"releaseAll",sig(CD_void,CTX,INTS));
                return;
            }
            for (ReleaseTemp t : temps.slots()) {
                frameCtx(); c.loadConstant(t.id());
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
            c.aload(callee).ifnull(byValue).aload(callee).loadConstant(index).invokevirtual(CALLABLE,"byRef",sig(CD_boolean,CD_int)).ifeq(byValue);
            place(value); c.aload(0).invokevirtual(REF,"asReference",sig(REF,CTX)).goto_(done).labelBinding(byValue);
            expr(value); c.labelBinding(done);
        }
        @Override void registerOutgoing(int callee, int[] sent) {
            if (sent.length > 2) {
                c.aload(frame).aload(callee); indices(sent);
                c.invokevirtual(FRAME,"outgoingAll",sig(CD_void,CALLABLE,INTS));
            } else for (int i = 0; i < sent.length; i++) {
                c.aload(frame).aload(callee).loadConstant(i).loadConstant(sent[i])
                        .invokevirtual(FRAME,"outgoing",sig(CD_void,CALLABLE,CD_int,CD_int));
            }
        }
        @Override void arguments(int[] sent) {
            c.aload(frame); indices(sent);
            c.invokevirtual(FRAME,"arguments",sig(ARGS,INTS));
        }
        @Override void moveArguments(int callee, int[] sent, boolean frameless) {
            // A generated callee takes the registered sends at its entry (B1Frame.bound); a builtin takes them now.
            if (frameless || sent.length == 0) return;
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
    sealed class JvmLocal extends SlotStrategy permits Leaf {
        final int[] cvs, temps;
        final int scratchValue, scratchOld;
        /** Foreach over an array: each iterator temporary's position. */
        final Map<Integer,Integer> positions = new HashMap<>();
        final Set<Integer> counted, boxable;
        final BitSet[] defined;
        /** The CVs definitely assigned at the start of the current block. */
        BitSet here = new BitSet();

        JvmLocal(Facts facts) {
            counted = facts.counted();
            boxable = facts.boxable();
            defined = facts.defined();
            cvs = new int[f.locals().size()];
            temps = new int[cfg.tempCount()];
            for (int i = 0; i < cvs.length; i++) cvs[i] = ref();
            for (int i = 0; i < temps.length; i++) temps[i] = ref();
            scratchValue = ref();
            scratchOld = ref();
            for (B1Cfg.Block block : cfg.blocks()) if (block.op() instanceof B1Cfg.StartEach(Each each))
                positions.putIfAbsent(each.iterator(), c.allocateLocal(TypeKind.INT));
        }

        @Override boolean prologue(ClassDesc cls, String dispatcher) {
            // Inside a fiber a frame can be parked with the fiber: the cycle collector must see its CVs and
            // temporaries, so the frame-based body (runFiber) runs there.
            Label notFiber = c.newLabel(), packed = c.newLabel();
            c.aload(0).invokevirtual(CTX,"inFiber",sig(CD_boolean)).ifeq(notFiber);
            c.aload(3).ifnonnull(packed).aload(6).getstatic(CALLABLE,"OMITTED",CD_Object).if_acmpeq(packed);
            c.aload(0).aload(1).aload(2).aload(4).aload(5).aload(6)
                    .invokestatic(FRAME,"arguments",sig(ARGS,CD_Object,CD_Object,CD_Object));
            c.aconst_null().aconst_null().invokestatic(cls,"runFiber",RUN).areturn();
            c.labelBinding(packed);
            for (int i = 0; i < 6; i++) c.aload(i);
            c.invokestatic(cls,"runFiber",RUN).areturn();
            c.labelBinding(notFiber);
            c.aload(0).aload(2).ldc(f.at().file()).ldc(display())
                    .invokevirtual(CTX,"enterFast",sig(FRAME,CALLABLE,CD_String,CD_String)).astore(frame);
            if (B1Analysis.usesCalledClass(f)) c.aload(0).aload(frame).aload(1).invokevirtual(CTX,"takeCalled",sig(CD_void,FRAME,OBJ));
            lines.active = true;
            initialize();
            return true;
        }

        /** Every CV starts UNDEF and every temporary empty; then the long and double locals, the result and the
         * pending exception. */
        void initialize() {
            for (int cv : cvs) c.getstatic(FRAME,"UNDEF",CD_Object).astore(cv);
            for (int t : temps) c.aconst_null().astore(t);
            for (int p : positions.values()) c.iconst_0().istore(p);
            c.aconst_null().astore(scratchValue).aconst_null().astore(scratchOld);
            allocateLongs();
            // Ascending, so the local numbering does not depend on the set's iteration order.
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
            c.aload(frame).aload(0).aload(2).aload(3).aload(4).aload(5).aload(6).invokevirtual(FRAME,"bindFast",
                    sig(CD_boolean,CTX,CALLABLE,ARGS,CD_Object,CD_Object,CD_Object)).ifeq(general);
            // Positional fixed-arity call: argument i is local 4 + i.
            for (int i = 0; i < f.params().size(); i++) {
                if (f.params().get(i).variadic()) continue;
                if (i >= 3) { c.getstatic(FRAME,"UNDEF",CD_Object).astore(cvs[i]); continue; }
                Label omitted = c.newLabel(), store = c.newLabel();
                c.aload(4 + i).getstatic(CALLABLE,"OMITTED",CD_Object).if_acmpeq(omitted);
                if (f.params().get(i).byRef()) c.aload(frame).aload(4 + i).invokevirtual(FRAME,"takeRef",sig(CD_Object,CD_Object));
                else c.aload(frame).aload(0).aload(4 + i).invokevirtual(FRAME,"take",sig(CD_Object,CTX,CD_Object));
                c.goto_(store).labelBinding(omitted).getstatic(FRAME,"UNDEF",CD_Object).labelBinding(store).astore(cvs[i]);
                if (i < 4) mirror(i);
            }
            c.goto_(bound).labelBinding(general);
            for (int i = 0; i < f.params().size(); i++) {
                if (f.params().get(i).variadic()) continue;
                c.aload(frame).aload(0).aload(2).loadConstant(i).aload(3).aload(4).aload(5).aload(6)
                        .invokevirtual(FRAME,"param",sig(CD_Object,CTX,CALLABLE,CD_int,ARGS,CD_Object,CD_Object,CD_Object)).astore(cvs[i]);
            }
            c.labelBinding(bound);
            c.aload(frame).aload(0).invokevirtual(FRAME,"bound",sig(CD_void,CTX));
            int required = f.requiredParams();
            for (int i = 0; i < f.params().size(); i++) {
                Param p = f.params().get(i);
                line(p.at().line());
                if (p.variadic()) {
                    c.aload(frame).aload(0).loadConstant(i).invokevirtual(FRAME,"variadicFast",sig(CD_Object,CTX,CD_int)).astore(cvs[i]);
                    continue;
                }
                Label checked = c.newLabel();
                if (p.defaultValue() != null) {
                    Label given = c.newLabel();
                    c.aload(cvs[i]).getstatic(FRAME,"UNDEF",CD_Object).if_acmpne(given);
                    expr(p.defaultValue());
                    if (!(p.defaultValue() instanceof ArrayValue)) c.invokestatic(OBJ,"retain",sig(CD_Object,CD_Object));
                    c.astore(cvs[i]);
                    mirror(i); // a parameter skipped by named arguments reports its default in traces
                    c.goto_(checked).labelBinding(given);
                }
                if (p.type() == null) c.aload(cvs[i]).getstatic(FRAME,"UNDEF",CD_Object).if_acmpne(checked);
                c.aload(frame).aload(0).aload(cvs[i]).loadConstant(i).loadConstant(required).loadConstant(f.params().size());
                if (p.type() == null) c.aconst_null(); else c.ldc(p.type());
                c.invokevirtual(FRAME,"checkFast",sig(CD_Object,CTX,CD_Object,CD_int,CD_int,CD_int,CD_String)).astore(cvs[i]);
                c.labelBinding(checked);
            }
            for (int i = 0; i < f.captures().size(); i++) {
                c.aload(frame).loadConstant(i).invokevirtual(FRAME,"captured",sig(CD_Object,CD_int)).astore(cvs[f.captures().get(i).inner()]);
            }
        }

        /** A fast frame's leave. Every statement releases its temporaries on both exits (IR Region/Test cleanups),
         * so only the CVs remain: released in order after the frame is unlinked. */
        @Override void leave() {
            if (cvs.length <= 3) {
                c.aload(frame).aload(0).aload(pending).aload(result);
                List<ClassDesc> params = new ArrayList<>(List.of(CTX, CD_Throwable, CD_Object));
                for (int cv : cvs) { c.aload(cv); params.add(CD_Object); }
                c.invokevirtual(FRAME,"leave" + cvs.length,MethodTypeDesc.of(CD_Object,params)).areturn();
                return;
            }
            c.aload(frame).aload(0).aload(pending).aload(result)
                    .invokevirtual(FRAME,"beginLeave",sig(CD_Throwable,CTX,CD_Throwable,CD_Object)).astore(pending);
            for (int cv : cvs) c.aload(0).aload(cv).aload(pending)
                    .invokestatic(FRAME,"unwindOwned",sig(CD_Throwable,CTX,CD_Object,CD_Throwable)).astore(pending);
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
            c.astore(scratchValue);
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(0).aload(scratchOld).aload(scratchValue).invokestatic(FRAME,"store",sig(CD_Object,CTX,CD_Object,CD_Object));
            setCv(id);
            c.aload(0).aload(scratchOld).aload(cvs[id]).invokestatic(FRAME,"drop",sig(CD_void,CTX,CD_Object,CD_Object));
        }

        @Override void readCv(int id) {
            if (doubleSlots.containsKey(id)) { c.dload(doubleSlots.get(id)); boxDouble(); return; }
            if (plain(id)) { c.aload(cvs[id]); return; }
            if (deferredCv) diagnosticBoundary = true;
            c.aload(0).aload(cvs[id]).aload(frame).loadConstant(id).invokestatic(FRAME,deferredCv ? "readDeferred" : "read",sig(CD_Object,CTX,CD_Object,FRAME,CD_int));
        }
        @Override void quietCv(int id) {
            if (plain(id)) { c.aload(cvs[id]); return; }
            c.aload(cvs[id]).invokestatic(FRAME,"quiet",sig(CD_Object,CD_Object));
        }
        @Override void implicitCv(int id) {
            if (doubleSlots.containsKey(id)) { c.dload(doubleSlots.get(id)); boxDouble(); return; }
            if (plain(id)) { c.aload(cvs[id]); return; }
            c.aload(cvs[id]).invokestatic(FRAME,"implicit",sig(CD_Object,CD_Object));
        }
        @Override void writeCv(int id, Runnable value) { value.run(); storeCv(id); }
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
        @Override void incrementCv(int id, boolean up, boolean prefix) {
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
            c.aload(cvs[id]).astore(scratchOld);
            c.aload(0).aload(scratchOld).aload(frame).loadConstant(id).loadConstant(sym("$" + f.locals().get(id)))
                    .invokestatic(FRAME,"globalFast",sig(CD_Object,CTX,CD_Object,FRAME,CD_int,CD_int));
            setCv(id);
            c.aload(0).aload(scratchOld).aload(cvs[id]).invokestatic(FRAME,"drop",sig(CD_void,CTX,CD_Object,CD_Object));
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
            if (!counted.contains(id)) { c.dup().astore(temps[id]); return; }
            c.loadConstant(owned ? 1 : 0).invokestatic(FRAME,"temp",sig(CD_Object,CD_Object,CD_boolean)).dup().astore(temps[id]);
        }
        @Override void holdArray(int id) { c.dup().astore(temps[id]); }
        @Override void loadTemp(int id) { c.aload(temps[id]); }
        @Override void forgetTemp(int id) { if (counted.contains(id)) c.aconst_null().astore(temps[id]); }
        @Override void release(ReleaseTemps released, boolean unwind) {
            for (ReleaseTemp t : released.slots()) {
                int id = t.id();
                if (!counted.contains(id)) continue;
                c.aload(0).aload(temps[id]).aconst_null().astore(temps[id]);
                if (unwind) c.aload(pending).invokestatic(FRAME,"unwindOwned",sig(CD_Throwable,CTX,CD_Object,CD_Throwable)).astore(pending);
                else c.invokestatic(FRAME,"releaseOwned",sig(CD_void,CTX,CD_Object));
            }
        }

        @Override void startEach(Each each) {
            c.aload(0); expr(each.source().value());
            c.invokestatic(FRAME,"startEachFast",sig(CD_Object,CTX,CD_Object)).astore(temps[each.iterator()]);
            c.iconst_0().istore(positions.get(each.iterator()));
        }
        @Override void nextEach(Each each, int end) {
            int it = temps[each.iterator()], pos = positions.get(each.iterator());
            Label generic = c.newLabel(), more = c.newLabel(), done = c.newLabel();
            c.aload(it).instanceOf(ARRAY).ifeq(generic);
            c.iload(pos).aload(it).checkcast(ARRAY).invokevirtual(ARRAY,"size",sig(CD_int)).if_icmpge(target(end));
            c.aload(it).checkcast(ARRAY).iload(pos).invokevirtual(ARRAY,"valueAt",sig(CD_Object,CD_int));
            c.iinc(pos,1);
            storeCv(each.value());
            if (each.key() >= 0) {
                c.aload(it).checkcast(ARRAY).iload(pos).iconst_1().isub().invokevirtual(ARRAY,"keyAt",sig(CD_Object,CD_int));
                storeCv(each.key());
            }
            c.goto_(done);
            c.labelBinding(generic);
            c.aload(0).aload(it).invokestatic(FRAME,"nextValue",sig(CD_Object,CTX,CD_Object)).dup()
                    .getstatic(FRAME,"UNDEF",CD_Object);
            c.if_acmpne(more).pop().goto_(target(end)).labelBinding(more);
            if (each.key() >= 0) {
                int val = ref(), keyVal = ref();
                c.astore(val);
                c.aload(0).aload(it).invokestatic(FRAME,"currentKey",sig(CD_Object,CTX,CD_Object)).astore(keyVal);
                c.aload(val);
                storeCv(each.value());
                c.aload(keyVal);
                storeCv(each.key());
            } else {
                storeCv(each.value());
            }
            c.labelBinding(done);
        }

        @Override void sendVariable(Expr value, int index, int callee) {
            Label byValue = c.newLabel(), done = c.newLabel();
            c.aload(callee).ifnull(byValue).aload(callee).loadConstant(index).invokevirtual(CALLABLE,"byRef",sig(CD_boolean,CD_int)).ifeq(byValue);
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
        @Override void moveArguments(int callee, int[] sent, boolean frameless) {
            if (sent.length == 0) return;
            // Move: the callee (generated, or a builtin as php-src's frame) owns the sent values from its entry on;
            // a builtin called frameless borrows them, as ZEND_FRAMELESS_ICALL's operands stay the caller's.
            Label borrowed = c.newLabel();
            c.aload(callee).getfield(CALLABLE,"consumes",CD_boolean).ifeq(borrowed);
            if (frameless) c.aload(callee).instanceOf(BUILTIN).ifne(borrowed);
            for (int slot : sent) c.aconst_null().astore(temps[slot]);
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
     * line and the parameters' trace values live in the context. */
    final class Leaf extends JvmLocal {
        /** enterLeaf's result: negative when the call takes the ordinary path (run); else the flags 1 (the caller
         * moved its arguments to the callee) and 2 (the caller discards the result). */
        int flags = -1;

        Leaf(Facts facts) { super(facts); }

        @Override boolean prologue(ClassDesc cls, String dispatcher) {
            Label entered = c.newLabel();
            flags = c.allocateLocal(TypeKind.INT);
            c.aload(0).aload(2).invokevirtual(CTX,"enterLeaf",sig(CD_int,CALLABLE)).dup().istore(flags).ifge(entered);
            for (int i = 0; i < 7; i++) c.aload(i);
            c.invokestatic(cls,"run",RUN3).areturn();
            c.labelBinding(entered);
            c.aconst_null().astore(frame);
            lines.active = true;
            lines.known = f.at().line(); // enterLeaf starts the call at its declaration line
            initialize();
            return true;
        }

        /** A leaf call's exactly passed, untyped parameters take their arguments. */
        @Override void bind() {
            line(f.at().line());
            for (int i = 0; i < f.params().size(); i++) {
                c.aload(0).aload(4 + i).iload(flags).invokestatic(FRAME,"takeArgument",sig(CD_Object,CTX,CD_Object,CD_int)).astore(cvs[i]);
                c.aload(0).loadConstant(i).aload(cvs[i]).invokevirtual(CTX,"leafArgument",sig(CD_void,CD_int,CD_Object));
            }
        }

        /** The caller's discard first (beginLeave's order), then: never materialized, the call is unlinked and
         * its CVs released here; otherwise its frame leaves as a fast frame does. */
        @Override void leave() {
            Label kept = c.newLabel(), deferred = c.newLabel();
            c.iload(flags).iconst_2().iand().ifeq(kept).aload(pending).ifnonnull(kept);
            c.aload(0).aload(result).invokestatic(FRAME,"discarded",sig(CD_Throwable,CTX,CD_Object)).astore(pending)
                    .aconst_null().astore(result);
            c.labelBinding(kept);
            c.aload(0).aload(2).invokevirtual(CTX,"leafFrame",sig(FRAME,CALLABLE)).astore(frame);
            c.aload(frame).ifnull(deferred);
            super.leave();
            c.labelBinding(deferred);
            for (int cv : cvs) c.aload(0).aload(cv).aload(pending)
                    .invokestatic(FRAME,"unwindOwned",sig(CD_Throwable,CTX,CD_Object,CD_Throwable)).astore(pending);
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

    // ================================================================ fragments

    /** The helper methods of one class. A block too large even for its own region factors its expression trees
     * at value boundaries (value) and splits list-shaped operations (range); every PHP owner stays in the
     * original frame, including sends in progress and protected receivers. */
    static final class Fragments {
        final ClassDesc cls;
        final Set<Integer> blocks;
        record Helper(String name, MethodTypeDesc signature, Consumer<B1BytecodeEmit> emit) {}
        final List<Helper> methods = new ArrayList<>();
        final Map<Expr,String> ids = new IdentityHashMap<>();
        final B1Symbols symbols;
        /** Unreachable bytes appended to runLeaf (see B1CfgLayout.LEAF_INLINE_LIMIT). */
        final int leafPad;
        /** Methods of a final class with no parent, traits or __get: $this->prop never pushes to ctx.kept. */
        final boolean plainThis;

        Fragments(ClassDesc cls, Set<Integer> blocks, B1Symbols symbols, int leafPad, boolean plainThis) {
            this.cls = cls;
            this.blocks = blocks;
            this.symbols = symbols;
            this.leafPad = leafPad;
            this.plainThis = plainThis;
        }
        String helper(MethodTypeDesc type, Consumer<B1BytecodeEmit> emit) {
            String name = "fragment" + methods.size();
            methods.add(new Helper(name,type,emit));
            return name;
        }
        String value(Expr e) {
            return ids.computeIfAbsent(e, ignored -> helper(VALUE, body -> { body.inline(e); body.c.areturn(); }));
        }
    }
}
