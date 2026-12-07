package pl.codeloom.php.b1;

import pl.codeloom.php.ir.IrSourceSpan;

import java.util.ArrayList;
import java.util.List;

import static pl.codeloom.php.b1.B1Cfg.*;
import static pl.codeloom.php.ir.IrUnit.*;

/** Split expressions at suspension points. Each generated edge has an empty JVM stack.
 * Scratch owners belong to the enclosing statement and drain on both exits. */
final class B1GeneratorLowerer {
    private final List<Block> blocks;
    private int slots, cursor, handler;
    private IrSourceSpan at;
    private final List<ReleaseTemp> scratch = new ArrayList<>();
    private static final ReleaseTemps EMPTY = new ReleaseTemps(List.of());

    B1GeneratorLowerer(List<Block> blocks,int slots) { this.blocks = blocks; this.slots = slots; }

    int lower() {
        for (Block block : List.copyOf(blocks)) {
            switch (block.op()) {
                case Execute exec when hasYield(exec.action()) -> {
                    begin(block,exec.at());
                    finish(block,new Execute(at,action(exec.action())));
                }
                case TestBranch branch when hasYield(branch.test().value()) -> {
                    begin(block,branch.test().at());
                    Expr value = expression(branch.test().value());
                    int no = cleanup(branch.otherwise(),false);
                    finish(block,new TestBranch(new Test(at,value,branch.test().cleanup()),no));
                }
                case StartEach start when hasYield(start.each().source().value()) -> {
                    Each each = start.each();
                    begin(block,each.source().at());
                    finish(block,new StartEach(new Each(new Test(at,expression(each.source().value()),each.source().cleanup()),
                            each.iterator(),each.key(),each.value(),each.body())));
                }
                // Without a yield nothing is split. The other operations evaluate no expression (a foreach body
                // has blocks of its own) or are the steps of a split expression, which this lowering adds.
                case Execute _, TestBranch _, StartEach _, YieldPoint _, Receive _, ResolveClass _, ResolveCall _, SendCall _,
                     InvokeCall _, InitArray _, AddArrayItem _, Enter _, Declare _, DeclareFunction _, Cleanup _, Catch _, NextEach _, Pass _, Suspend _, Resume _,
                     Cancel _, Leave _ -> {}
            }
        }
        return slots;
    }

    // Only generator bodies are inspected. Calls, branches and addressable operands are lowered below.
    private static final B1Analysis.Visitor NO_YIELD = new B1Analysis.Visitor() {
        @Override public boolean expr(Expr e) { return !(e instanceof Yield); }
    };
    private static boolean hasYield(Action action) { return !B1Analysis.walk(action, NO_YIELD); }
    private static boolean hasYield(Expr e) { return !B1Analysis.walk(e, NO_YIELD); }

    private int label() { int id = blocks.size(); blocks.add(new Block(id,new Pass(),-1,-1)); return id; }
    private void set(int id,Op op,int next,int fail) { blocks.set(id,new Block(id,op,next,fail)); }
    private void emit(Op op) { int next = label(); set(cursor,op,next,handler); cursor = next; }
    private void begin(Block block,IrSourceSpan span) {
        cursor = block.label(); handler = label(); at = span; scratch.clear();
    }
    private int cleanup(int next,boolean unwinding) {
        if (scratch.isEmpty()) return next;
        int id = label();
        set(id,new Cleanup(new ReleaseTemps(List.copyOf(scratch)),unwinding),next,handler);
        return id;
    }
    private void finish(Block block,Op op) {
        set(handler,new Cleanup(new ReleaseTemps(List.copyOf(scratch)),true),block.exceptional(),block.exceptional());
        set(cursor,op,cleanup(block.normal(),false),handler);
    }
    private void trackScratch(int id) {
        for (var r : scratch) if (r.id() == id) return;
        scratch.add(new ReleaseTemp(id));
    }
    private int slot() { int id = slots++; scratch.add(new ReleaseTemp(id)); return id; }
    private Expr spill(Expr e) {
        if (e == null || e instanceof Literal || e instanceof LoadTemp) return e;
        int id;
        if (e instanceof StoreTemp t) {
            id = t.id();
            trackScratch(id);
            emit(new Execute(at,new Evaluate(e)));
        } else {
            id = slot();
            emit(new Execute(at,new Evaluate(new StoreTemp(id,e))));
        }
        return new LoadTemp(id);
    }

    private Action action(Action action) {
        return switch (action) {
            case Write w -> new Write(w.local(),expression(w.value()));
            case Echo e -> new Echo(expression(e.value()));
            case Evaluate e -> new Evaluate(expression(e.value()));
            case Raise e -> new Raise(expression(e.value()));
            case Return r -> new Return(expression(r.value()));
            case WriteProperty w -> {
                Expr v = spill(expression(w.value()));
                yield new WriteProperty(expression(w.receiver()),w.name(),v);
            }
            case WriteNamedProperty w -> new WriteNamedProperty(spill(expression(w.receiver())),
                    spill(expression(w.name())),expression(w.value()));
            case WriteStatic w -> {
                StaticProperty sp = w.place();
                StaticProperty next = sp.isDynamic()
                        ? new StaticProperty(sp.owner(), spill(expression(sp.dynamicOwner())), sp.name(), spill(expression(sp.dynamicName())), sp.quiet())
                        : sp;
                yield new WriteStatic(next, expression(w.value()));
            }
            case WriteGlobal w -> {
                Expr name = spill(expression(w.name()));
                yield new WriteGlobal(name,expression(w.value()),w.local());
            }
            case WriteDim w -> {
                Expr r = w.root();
                while (r instanceof StoreTemp st) r = st.value();
                boolean earlyRoot = hasYield(w.root())
                        || (r instanceof Property p && !B1Analysis.delayable(p.receiver()))
                        || (r instanceof NamedProperty np && (!B1Analysis.delayable(np.receiver()) || !B1Analysis.delayable(np.name())))
                        || (r instanceof GlobalVar gv && gv.name() != null && !B1Analysis.delayable(gv.name()));
                Expr root = earlyRoot ? address(w.root()) : null;
                ArrayList<Expr> keys = new ArrayList<>();
                for (int i=0;i<w.keys().size();i++) keys.add(w.early(i) ? spill(expression(w.keys().get(i))) : w.keys().get(i));
                Expr v = spill(expression(w.value()));
                yield new WriteDim(earlyRoot ? root : address(w.root()),keys,v);
            }
            case Bind b -> new Bind(b.local(),address(b.place()));
            case BindRef b -> new BindRef(address(b.target()), address(b.source()));
            case Unset u -> new Unset(address(u.root()),expression(u.key()));
            case CoalesceDim d -> {
                Expr key = spill(expression(d.key()));
                int done = label(), yes = label();
                set(cursor,new TestBranch(new Test(at,new IsSet(new Dim(new QuietRead(d.local()),key,true)),EMPTY),yes),done,handler);
                cursor = yes;
                emit(new Execute(at,new WriteDim(new Read(d.local()),List.of(key),expression(d.value()))));
                set(cursor,new Pass(),done,handler); cursor = done;
                yield new Evaluate(new Literal(null));
            }
            case Global g -> g;
            case StaticVar v -> new StaticVar(v.local(),v.init() == null ? null : expression(v.init()));
        };
    }

    /** A place whose operands are spilled; the fetch itself runs when the statement uses the place. */
    private Expr address(Expr e) {
        return switch (e) {
            case Prepared p -> {
                for (StoreTemp operand : p.operands()) spill(expression(operand));
                yield address(p.result());
            }
            case StoreTemp t -> address(t.value());
            case Dim d -> new Dim(address(d.base()),spill(expression(d.key())),d.quiet());
            case Property p -> new Property(
                    B1Analysis.delayable(p.receiver()) ? p.receiver() : spill(expression(p.receiver())),
                    p.name());
            case StaticProperty sp -> sp.isDynamic()
                    ? new StaticProperty(sp.owner(),
                        sp.dynamicOwner() == null || B1Analysis.delayable(sp.dynamicOwner()) ? sp.dynamicOwner() : spill(expression(sp.dynamicOwner())),
                        sp.name(),
                        sp.dynamicName() == null || B1Analysis.delayable(sp.dynamicName()) ? sp.dynamicName() : spill(expression(sp.dynamicName())),
                        sp.quiet())
                    : sp;
            // Places without operands (a CV), and the values that are no place: a by-reference
            // argument sends those by value.
            case Read _, QuietRead _, This _, Literal _, LoadTemp _, Yield _, ArrayValue _, IsSet _,
                 Not _, BitNot _, ConstNew _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _,
                 Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _,
                 UpdatePlace _, ByReference _, Convert _, Constant _, Include _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, QuietProperty _, ClassConstant _,
                 Clone _ -> e;
            case GlobalVar g -> g.name() == null || B1Analysis.delayable(g.name())
                    ? g : new GlobalVar(spill(expression(g.name())), g.quiet(), g.local());
            case NamedProperty p -> new NamedProperty(
                    B1Analysis.delayable(p.receiver()) ? p.receiver() : spill(expression(p.receiver())),
                    B1Analysis.delayable(p.name()) ? p.name() : spill(expression(p.name())),
                    p.quiet());
        };
    }

    private Expr expression(Expr e) {
        if (!hasYield(e)) return e;
        return switch (e) {
            case Yield y -> yieldExpr(y,slot());
            case StoreTemp t when t.value() instanceof Yield y -> yieldExpr(y,t.id());
            case StoreTemp t when t.value() instanceof Call call -> call(call,t.id());
            case StoreTemp t when t.value() instanceof ArrayValue a -> arrayValue(a,t.id());
            case StoreTemp t when t.value() instanceof Binary b -> binary(b,t.id());
            case StoreTemp t when t.value() instanceof Choose c -> chooseExpr(c,t.id());
            case StoreTemp t when t.value() instanceof CoalesceAssign ca -> coalesceAssign(ca,t.id());
            case StoreTemp t when t.value() instanceof Match m -> matchExpr(m,t.id());
            case StoreTemp t when t.value() instanceof Nullsafe ns -> nullsafeExpr(ns,t.id());
            case StoreTemp t when t.value() instanceof CallableConvert cc -> callableConvert(cc,t.id());
            case StoreTemp t -> new StoreTemp(t.id(),expression(t.value()));
            case Binary b -> binary(b,-1);
            case Choose c -> chooseExpr(c,slot());
            case Call call -> call(call,slot());
            case Property p -> new Property(expression(p.receiver()),p.name());
            case QuietProperty p -> new QuietProperty(expression(p.receiver()),p.name());
            case Dim d -> new Dim(spill(expression(d.base())),expression(d.key()),d.quiet());
            case ArrayValue a -> arrayValue(a,-1);
            case Prepared p -> {
                for (var t : p.operands()) spill(expression(t));
                yield expression(p.result());
            }
            case Cast c -> new Cast(expression(c.value()),c.string());
            case Not n -> new Not(expression(n.value()));
            case IsSet i -> new IsSet(expression(i.value()));
            case IncrementPlace i -> new IncrementPlace(address(i.place()),i.up(),i.prefix());
            case Update u -> {
                Expr v = spill(expression(u.value()));
                emit(new Execute(at,new Write(u.local(),v)));
                yield v;
            }
            case DynamicAllocate a -> new DynamicAllocate(expression(a.name()),a.at());
            case Eval v -> new Eval(expression(v.code()),v.at());
            case Forward f -> new Forward(spill(expression(f.callable())),spill(expression(f.args())),
                    spill(expression(f.offset())),expression(f.length()));
            // B1 language level (PhpIrLowerer.lowerB1*).
            case Assign a -> new Assign(a.local(),expression(a.value()));
            case InstanceOf i -> new InstanceOf(expression(i.value()),i.className(),
                    i.dynamicClass() == null ? null : expression(i.dynamicClass()));
            case ClassConstant k -> new ClassConstant(expression(k.cls()),k.name(),
                    k.dynamicName() == null ? null : expression(k.dynamicName()));
            case Clone k -> new Clone(expression(k.value()));
            case NamedProperty p -> new NamedProperty(expression(p.receiver()),expression(p.name()),p.quiet());
            case Convert c -> new Convert(expression(c.value()),c.type());
            case Include i -> new Include(expression(i.path()),i.kind(),i.at());
            case GlobalVar g -> new GlobalVar(expression(g.name()),g.quiet(),g.local());
            case Silence s -> new Silence(expression(s.value()));
            case ListDim d -> new ListDim(spill(expression(d.base())),expression(d.key()));
            case AssignAction(Action w) -> new AssignAction(assignAction(w));
            case CoalesceAssign ca -> coalesceAssign(ca,-1);
            case Match m -> matchExpr(m,-1);
            case MatchError me -> new MatchError(expression(me.subject()),me.at());
            case CallableConvert cc -> callableConvert(cc,-1);
            case Nullsafe ns -> nullsafeExpr(ns,-1);
            case ThrowExpr te -> new ThrowExpr(expression(te.value()),te.at());
            case BitNot bn -> new BitNot(expression(bn.value()));
            case ConstNew cn -> cn;
            case StaticProperty sp -> sp.isDynamic()
                    ? new StaticProperty(sp.owner(), spill(expression(sp.dynamicOwner())), sp.name(), expression(sp.dynamicName()), sp.quiet())
                    : sp;
            case ByReference r -> new ByReference(address(r.place()));
            case UpdatePlace u -> {
                // The emitter's order: early keys, the value, then the RW fetches of the root and the path.
                var keys = new ArrayList<Expr>(u.keys().size());
                for (int i = 0; i < u.keys().size(); i++) keys.add(u.early(i) ? spill(expression(u.keys().get(i))) : u.keys().get(i));
                Expr v = spill(expression(u.value()));
                yield new UpdatePlace(hasYield(u.root()) ? address(u.root()) : u.root(),List.copyOf(keys),u.op(),v);
            }
            // PhpIrLowerer gives a generator no checked return type (only Generator, Iterator, Traversable, iterable).
            case CheckedReturn _ -> throw new IllegalStateException("Checked return in a generator: " + e);
            // No operand expressions: nothing below them can suspend (hasYield already returned).
            case Literal _, Read _, This _, LoadTemp _, QuietRead _, PassedArguments _, Increment _, Closure _,
                 Allocate _, Constant _ -> e;
        };
    }

    private Expr yieldExpr(Yield y,int dest) {
        boolean keyOwned = y.key() instanceof StoreTemp;
        boolean valOwned = y.value() instanceof StoreTemp;
        Expr key = spill(expression(y.key()));
        Expr val = expression(y.value());
        var toRelease = new ArrayList<ReleaseTemp>(2);
        if (keyOwned && key instanceof LoadTemp kt) toRelease.add(new ReleaseTemp(kt.id()));
        else if (key instanceof StoreTemp kt) { trackScratch(kt.id()); toRelease.add(new ReleaseTemp(kt.id())); }
        if (valOwned && val instanceof LoadTemp vt) toRelease.add(new ReleaseTemp(vt.id()));
        else if (val instanceof StoreTemp vt) { trackScratch(vt.id()); toRelease.add(new ReleaseTemp(vt.id())); }
        ReleaseTemps clean = toRelease.isEmpty() ? EMPTY : new ReleaseTemps(List.copyOf(toRelease));
        emit(new YieldPoint(key,val,y.delegate(),clean));
        trackScratch(dest);
        emit(new Receive(dest));
        return new LoadTemp(dest);
    }

    private Expr binary(Binary b,int target) {
        if (b.preservesValue() || b.op() == Operator.AND || b.op() == Operator.OR) {
            Expr rawLeft = b.left();
            Expr left = spill(expression(rawLeft));
            Expr cond = b.op() == Operator.COALESCE ? new IsSet(left) : left;
            int dest = target >= 0 ? target : slot();
            if (target >= 0) trackScratch(dest);
            boolean releaseLeft = !(rawLeft instanceof LoadTemp) && left instanceof LoadTemp;
            ReleaseTemps condClean = !b.preservesValue() && releaseLeft
                    ? new ReleaseTemps(List.of(new ReleaseTemp(((LoadTemp)left).id()))) : EMPTY;
            return switch (b.op()) {
                case AND -> choose(cond,new Not(new Not(b.right())),new Literal(false),condClean,dest);
                case OR -> choose(cond,new Literal(true),new Not(new Not(b.right())),condClean,dest);
                case COALESCE, ELVIS -> choose(cond,left,b.right(),EMPTY,dest);
                case ADD, MOD, CONCAT, IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE, MUL, SUB, DIV, SL, SR, BW_AND,
                     BW_OR, BW_XOR, SPACESHIP, POW -> throw new IllegalStateException("not a short-circuit operator: " + b.op());
            };
        }
        boolean leftOwned = b.left() instanceof StoreTemp;
        boolean rightOwned = b.right() instanceof StoreTemp;
        Expr left = b.deferredLeft() ? b.left() : spill(expression(b.left()));
        Expr right = expression(b.right());
        var toRelease = new ArrayList<ReleaseTemp>(2);
        if (leftOwned && left instanceof LoadTemp lt) toRelease.add(new ReleaseTemp(lt.id()));
        if (rightOwned && right instanceof LoadTemp rt) toRelease.add(new ReleaseTemp(rt.id()));
        Expr result = new Binary(b.op(),left,right);
        if (!toRelease.isEmpty()) {
            int res = target >= 0 ? target : slot();
            if (target >= 0) trackScratch(res);
            emit(new Execute(at,new Evaluate(new StoreTemp(res,result))));
            emit(new Cleanup(new ReleaseTemps(List.copyOf(toRelease)),false));
            return new LoadTemp(res);
        }
        return target >= 0 ? new StoreTemp(target,result) : result;
    }

    private Expr arrayValue(ArrayValue a,int target) {
        int res = target >= 0 ? target : slot();
        if (target >= 0) trackScratch(res);
        emit(new InitArray(res, a.items().size()));
        for (Item i : a.items()) {
            Expr rawKey = i.key();
            Expr k = rawKey == null ? null
                    : (rawKey instanceof Read || rawKey instanceof QuietRead ? rawKey : spill(expression(rawKey)));
            // A by-reference element stays a place: its operands are spilled, the fetch happens when the item is added.
            Expr v = i.value() instanceof ByReference r ? new ByReference(address(r.place())) : expression(i.value());
            if (k instanceof StoreTemp kt) trackScratch(kt.id());
            if (v instanceof StoreTemp vt) trackScratch(vt.id());
            emit(new AddArrayItem(at, res, new Item(k, v, i.unpack())));
            ArrayList<ReleaseTemp> rel = new ArrayList<>(2);
            if (i.key() != null && !(i.key() instanceof LoadTemp) && k instanceof LoadTemp kt) rel.add(new ReleaseTemp(kt.id()));
            if (!(i.value() instanceof LoadTemp) && v instanceof LoadTemp vt) rel.add(new ReleaseTemp(vt.id()));
            if (!rel.isEmpty()) emit(new Cleanup(new ReleaseTemps(List.copyOf(rel)), false));
        }
        return new LoadTemp(res);
    }

    private void collectCondTemps(Expr raw,Expr lowered,List<ReleaseTemp> out) {
        if (raw instanceof StoreTemp st) {
            trackScratch(st.id());
            out.add(new ReleaseTemp(st.id()));
        } else if (raw instanceof Not n && lowered instanceof Not ln) {
            collectCondTemps(n.value(),ln.value(),out);
        } else if (raw instanceof IsSet i && lowered instanceof IsSet li) {
            collectCondTemps(i.value(),li.value(),out);
        } else if (!(raw instanceof LoadTemp) && lowered instanceof LoadTemp lt) {
            out.add(new ReleaseTemp(lt.id()));
        }
    }

    private Expr chooseExpr(Choose c,int dest) {
        trackScratch(dest);
        Expr cond = expression(c.test());
        var condTemps = new ArrayList<ReleaseTemp>(1);
        collectCondTemps(c.test(),cond,condTemps);
        ReleaseTemps condClean = condTemps.isEmpty() ? EMPTY : new ReleaseTemps(List.copyOf(condTemps));
        return choose(cond,c.yes(),c.no(),condClean,dest);
    }

    private Expr choose(Expr cond,Expr yes,Expr no,ReleaseTemps condClean,int dest) {
        int left = label(), right = label(), done = label();
        set(cursor,new TestBranch(new Test(at,cond,condClean),right),left,handler);
        cursor = left;
        Expr yesExpr = expression(yes);
        if (yesExpr instanceof StoreTemp yt) trackScratch(yt.id());
        emit(new Execute(at,new Evaluate(new StoreTemp(dest,yesExpr))));
        set(cursor,new Pass(),done,handler);
        cursor = right;
        Expr noExpr = expression(no);
        if (noExpr instanceof StoreTemp nt) trackScratch(nt.id());
        emit(new Execute(at,new Evaluate(new StoreTemp(dest,noExpr))));
        set(cursor,new Pass(),done,handler);
        cursor = done;
        return new LoadTemp(dest);
    }

    private Expr call(Call call,int dest) {
        Target t = call.target();
        boolean deferredMethodRecv = t.kind() == Dispatch.METHOD && t.dynamicName() != null
                && t.receiver() instanceof StoreTemp st && st.value() instanceof Read;
        Expr receiver;
        Expr dynName;
        if (deferredMethodRecv) {
            dynName = hasYield(t.dynamicName()) ? spill(expression(t.dynamicName())) : t.dynamicName();
            receiver = expression(t.receiver());
            if (receiver instanceof StoreTemp rst) trackScratch(rst.id());
        } else {
            receiver = expression(t.receiver());
            if (t.kind() == Dispatch.DYNAMIC || (t.dynamicName() != null && hasYield(t.dynamicName()))) receiver = spill(receiver);
            else if (receiver instanceof StoreTemp rst) trackScratch(rst.id());
            if (t.kind() == Dispatch.STATIC && !B1BytecodeEmit.fiberStatic(t)
                    && !(t.receiver() instanceof Literal) && t.dynamicName() != null && hasYield(t.dynamicName())) {
                emit(new ResolveClass(at, receiver));
            }
            dynName = t.dynamicName() == null ? null : (hasYield(t.dynamicName()) ? spill(expression(t.dynamicName())) : t.dynamicName());
        }
        if (dynName instanceof StoreTemp dst) trackScratch(dst.id());
        t = new Target(t.kind(),t.name(),receiver,dynName);
        int callee = slot();
        int collector = call.usesCollector() ? slot() : -1;
        emit(new ResolveCall(t,callee,collector));
        int index = 0;
        for (Argument arg : call.args()) {
            Expr value = arg.bindVariable() ? address(arg.value()) : expression(arg.value());
            emit(new SendCall(new Argument(arg.slot(),value,arg.bindVariable(),arg.unpack(),arg.name()),index++,callee,collector));
        }
        emit(new InvokeCall(new Call(t,call.args(),call.cleanup(),call.discardReturn(),call.at()),callee,dest,collector));
        return new LoadTemp(dest);
    }

    private Expr callableConvert(CallableConvert cc, int dest) {
        Target t = cc.target();
        boolean deferredMethodRecv = t.kind() == Dispatch.METHOD && t.dynamicName() != null
                && t.receiver() instanceof StoreTemp st && st.value() instanceof Read;
        Expr receiver;
        Expr dynName;
        if (deferredMethodRecv) {
            dynName = hasYield(t.dynamicName()) ? spill(expression(t.dynamicName())) : t.dynamicName();
            receiver = expression(t.receiver());
            if (receiver instanceof StoreTemp rst) trackScratch(rst.id());
        } else {
            receiver = expression(t.receiver());
            if (t.kind() == Dispatch.DYNAMIC || (t.dynamicName() != null && hasYield(t.dynamicName()))) receiver = spill(receiver);
            else if (receiver instanceof StoreTemp rst) trackScratch(rst.id());
            if (t.kind() == Dispatch.STATIC && !(t.receiver() instanceof Literal) && t.dynamicName() != null && hasYield(t.dynamicName())) {
                emit(new ResolveClass(cc.at(), receiver));
            }
            dynName = t.dynamicName() == null ? null : (hasYield(t.dynamicName()) ? spill(expression(t.dynamicName())) : t.dynamicName());
        }
        if (dynName instanceof StoreTemp dst) trackScratch(dst.id());
        Target nt = new Target(t.kind(), t.name(), receiver, dynName);
        CallableConvert result = new CallableConvert(nt, cc.at());
        if (dest < 0) return result;
        trackScratch(dest);
        emit(new Execute(cc.at(), new Evaluate(new StoreTemp(dest, result))));
        return new LoadTemp(dest);
    }

    private Expr matchExpr(Match m, int dest) {
        int target = dest >= 0 ? dest : slot();
        if (dest >= 0) trackScratch(target);
        int subjId = -1;
        int liveCv = -1;
        if (m.subject() instanceof StoreTemp st) {
            subjId = st.id();
            trackScratch(subjId);
            Expr subjVal = expression(st.value());
            emit(new Execute(at, new Evaluate(new StoreTemp(subjId, subjVal))));
        } else {
            liveCv = ((Read) m.subject()).local();
        }
        int done = label();
        for (MatchArm arm : m.arms()) {
            int armBlock = label();
            int nextArm = label();
            List<Expr> conds = arm.conditions();
            List<Integer> condLines = arm.conditionLines();
            for (int i = 0; i < conds.size(); i++) {
                Expr rawCond = conds.get(i);
                Expr condVal = expression(rawCond);
                List<ReleaseTemp> condRels = new ArrayList<>(1);
                if (rawCond instanceof StoreTemp st) {
                    trackScratch(st.id());
                    condRels.add(new ReleaseTemp(st.id()));
                } else if (!(rawCond instanceof LoadTemp) && condVal instanceof LoadTemp lt) {
                    condRels.add(new ReleaseTemp(lt.id()));
                }
                ReleaseTemps condClean = condRels.isEmpty() ? EMPTY : new ReleaseTemps(List.copyOf(condRels));
                int noTarget = i + 1 < conds.size() ? label() : nextArm;
                Expr cmp = liveCv >= 0
                        ? new Binary(Operator.IDENTICAL, condVal, new Read(liveCv))
                        : new Binary(Operator.IDENTICAL, new LoadTemp(subjId), condVal);
                IrSourceSpan condAt = new IrSourceSpan(at.file(), condLines.get(i));
                set(cursor, new TestBranch(new Test(condAt, cmp, condClean), noTarget), armBlock, handler);
                cursor = noTarget;
            }
            cursor = armBlock;
            Expr bodyVal = expression(arm.body());
            if (bodyVal instanceof StoreTemp bt) trackScratch(bt.id());
            emit(new Execute(at, new Evaluate(new StoreTemp(target, bodyVal))));
            set(cursor, new Pass(), done, handler);
            cursor = nextArm;
        }
        if (m.defaultBody() != null) {
            Expr defVal = expression(m.defaultBody());
            if (defVal instanceof StoreTemp dt) trackScratch(dt.id());
            emit(new Execute(at, new Evaluate(new StoreTemp(target, defVal))));
            set(cursor, new Pass(), done, handler);
        } else {
            Expr errSubj = liveCv >= 0 ? new QuietRead(liveCv) : new LoadTemp(subjId);
            emit(new Execute(m.errorAt(), new Evaluate(new MatchError(errSubj, m.errorAt()))));
            set(cursor, new Pass(), done, handler);
        }
        cursor = done;
        if (subjId >= 0) emit(new Cleanup(new ReleaseTemps(List.of(new ReleaseTemp(subjId))), false));
        return new LoadTemp(target);
    }

    private Expr nullsafeExpr(Nullsafe ns, int dest) {
        int target = dest >= 0 ? dest : slot();
        if (dest >= 0) trackScratch(target);
        int objId = ns.object().id();
        trackScratch(objId);
        Expr objVal = expression(ns.object().value());
        emit(new Execute(at, new Evaluate(new StoreTemp(objId, objVal))));
        int isNull = label(), notNull = label(), done = label();
        Expr nullTest = new Binary(Operator.IDENTICAL, new LoadTemp(objId), new Literal(null));
        set(cursor, new TestBranch(new Test(at, nullTest, EMPTY), notNull), isNull, handler);
        cursor = isNull;
        emit(new Execute(at, new Evaluate(new StoreTemp(target, new Literal(ns.isset() ? Boolean.FALSE : null)))));
        set(cursor, new Pass(), done, handler);
        cursor = notNull;
        Expr chainVal = expression(ns.chain());
        if (chainVal instanceof StoreTemp ct) trackScratch(ct.id());
        emit(new Execute(at, new Evaluate(new StoreTemp(target, chainVal))));
        set(cursor, new Pass(), done, handler);
        cursor = done;
        emit(new Cleanup(new ReleaseTemps(List.of(new ReleaseTemp(objId))), false));
        return new LoadTemp(target);
    }

    private Action assignAction(Action w) {
        if (w instanceof WriteProperty wp && !B1Analysis.delayable(wp.receiver())) {
            Expr r = spill(expression(wp.receiver()));
            return new WriteProperty(r, wp.name(), expression(wp.value()));
        }
        return action(w);
    }

    private Expr coalesceAssign(CoalesceAssign ca, int dest) {
        for (StoreTemp op : ca.operands()) spill(expression(op));
        Expr got = expression(ca.quietRead());
        int target = dest >= 0 ? dest : slot();
        if (dest >= 0) trackScratch(target);
        emit(new Execute(at, new Evaluate(new StoreTemp(target, got))));
        int done = label(), assign = label();
        set(cursor, new TestBranch(new Test(at, new IsSet(new LoadTemp(target)), EMPTY), assign), done, handler);
        cursor = assign;
        Expr assigned = expression(new AssignAction(ca.write()));
        emit(new Execute(at, new Evaluate(new StoreTemp(target, assigned))));
        set(cursor, new Pass(), done, handler);
        cursor = done;
        return new LoadTemp(target);
    }
}
