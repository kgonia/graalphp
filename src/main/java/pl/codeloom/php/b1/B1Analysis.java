package pl.codeloom.php.b1;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static pl.codeloom.php.ir.AsciiCase.lower;
import static pl.codeloom.php.ir.IrUnit.*;

/** Read-only analyses of a function's IR and CFG for the emitter: which slot strategy it can use (frames, JVM
 * locals, a frameless leaf), which CVs and temporaries need counting or a binding, definite assignment, and the
 * CVs that live in JVM primitives. Every dispatch over the IR is an exhaustive switch: a new IR node does not
 * compile here until each analysis says what it means for it. */
final class B1Analysis {
    private B1Analysis() {}

    // ---------------------------------------------------------------- the IR walk

    /** Callbacks of the walk: each sees a node before the nodes below it; false ends the walk. The other parts
     * (Test, Item, Target, ReleaseTemps, IrSourceSpan) have no meaning of their own and get no callback. */
    interface Visitor {
        default boolean statement(Statement s) { return true; }
        default boolean action(Action a) { return true; }
        default boolean expr(Expr e) { return true; }
        default boolean argument(Argument a) { return true; }
        default boolean capture(Capture c) { return true; }
    }

    /** Walks every node of the statements, parents first, in record-component order; false if a callback ended it. */
    static boolean walk(List<Statement> body, Visitor v) {
        for (Statement s : body) if (!walk(s, v)) return false;
        return true;
    }

    static boolean walk(Statement s, Visitor v) {
        if (!v.statement(s)) return false;
        return switch (s) {
            case Branch b -> walk(b.test().value(), v) && walk(b.yes(), v) && walk(b.no(), v);
            case Loop l -> walk(l.init(), v) && walk(l.test().value(), v) && walk(l.step(), v) && walk(l.body(), v);
            case Each e -> walk(e.source().value(), v) && walk(e.body(), v);
            case Finally t -> walk(t.body(), v) && walk(t.cleanup(), v);
            case TryCatch t -> walk(t.body(), v) && walk(t.handler(), v);
            case Region r -> walk(r.action(), v);
            case Jump _, Mark _, LoopExit _, ClassDeclaration _ -> true;
        };
    }

    static boolean walk(Action a, Visitor v) {
        if (!v.action(a)) return false;
        return switch (a) {
            case Write w -> walk(w.value(), v);
            case CoalesceDim d -> walk(d.key(), v) && walk(d.value(), v);
            case WriteDim d -> walk(d.root(), v) && walk(d.keys(), v) && walk(d.value(), v);
            case Unset u -> walk(u.root(), v) && walk(u.key(), v);
            case Bind b -> walk(b.place(), v);
            case WriteStatic w -> walk(w.place(), v) && walk(w.value(), v);
            case StaticVar s -> walk(s.init(), v);
            case WriteNamedProperty w -> walk(w.receiver(), v) && walk(w.name(), v) && walk(w.value(), v);
            case WriteProperty w -> walk(w.receiver(), v) && walk(w.value(), v);
            case Echo e -> walk(e.value(), v);
            case Return r -> walk(r.value(), v);
            case Raise r -> walk(r.value(), v);
            case Evaluate e -> walk(e.value(), v);
            case Global _ -> true;
        };
    }

    /** Optional operands (a yield's key, an unset's key, a static's initializer, an append's key) are null. */
    static boolean walk(Expr e, Visitor v) {
        if (e == null) return true;
        if (!v.expr(e)) return false;
        return switch (e) {
            case Yield y -> walk(y.key(), v) && walk(y.value(), v);
            case Property p -> walk(p.receiver(), v);
            case QuietProperty p -> walk(p.receiver(), v);
            case ArrayValue a -> {
                for (Item item : a.items()) if (!walk(item.key(), v) || !walk(item.value(), v)) yield false;
                yield true;
            }
            case Prepared p -> walk(p.operands(), v) && walk(p.result(), v);
            case Dim d -> walk(d.base(), v) && walk(d.key(), v);
            case IsSet i -> walk(i.value(), v);
            case Not n -> walk(n.value(), v);
            case Choose c -> walk(c.test(), v) && walk(c.yes(), v) && walk(c.no(), v);
            case Update u -> walk(u.value(), v);
            case Cast c -> walk(c.value(), v);
            case CheckedReturn r -> walk(r.value(), v);
            case IncrementPlace i -> walk(i.place(), v);
            case Closure c -> {
                for (Capture capture : c.captures()) if (!v.capture(capture)) yield false;
                yield true;
            }
            case Forward f -> walk(f.callable(), v) && walk(f.args(), v) && walk(f.offset(), v) && walk(f.length(), v);
            case Eval x -> walk(x.code(), v);
            case DynamicAllocate a -> walk(a.name(), v);
            case Binary b -> walk(b.left(), v) && walk(b.right(), v);
            case StoreTemp t -> walk(t.value(), v);
            case Call call -> {
                if (!walk(call.target().receiver(), v)) yield false;
                for (Argument arg : call.args()) if (!v.argument(arg) || !walk(arg.value(), v)) yield false;
                yield true;
            }
            case Assign a -> walk(a.value(), v);
            case InstanceOf i -> walk(i.value(), v);
            case UpdatePlace u -> walk(u.root(), v) && walk(u.keys(), v) && walk(u.value(), v);
            case ByReference r -> walk(r.place(), v);
            case Convert c -> walk(c.value(), v);
            case Include i -> walk(i.path(), v);
            case Literal _, Read _, This _, LoadTemp _, QuietRead _, PassedArguments _, Increment _, Allocate _,
                 Constant _, StaticProperty _ -> true;
        };
    }

    private static boolean walk(Iterable<? extends Expr> exprs, Visitor v) {
        for (Expr e : exprs) if (!walk(e, v)) return false;
        return true;
    }

    // ---------------------------------------------------------------- slot strategy eligibility

    /** A function whose CVs and temporaries can live in JVM locals: nothing addresses them by name or across
     * suspensions (no eval, include, generator, static variables or by-reference places of this extended set). */
    static boolean fastEligible(B1Cfg cfg) {
        IrFunction f = cfg.function();
        if (f.generator() || f.fileBody() || Boolean.getBoolean("b1.slow")) return false;
        for (B1Cfg.Block block : cfg.blocks()) if (generatorStep(block.op())) return false;
        return walk(f.body(), JVM_LOCAL_NODES);
    }

    /** The operations of an expression split at its suspension points (B1GeneratorLowerer). */
    private static boolean generatorStep(B1Cfg.Op op) {
        return switch (op) {
            case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _ -> true;
            case B1Cfg.Enter _, B1Cfg.Execute _, B1Cfg.Declare _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.TestBranch _,
                 B1Cfg.StartEach _, B1Cfg.NextEach _, B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _,
                 B1Cfg.Leave _ -> false;
        };
    }

    private static final Visitor JVM_LOCAL_NODES = new Visitor() {
        @Override public boolean action(Action a) {
            return switch (a) {
                case StaticVar _ -> false; // binds the CV to a slot that outlives the call
                case Write _, CoalesceDim _, WriteDim _, Unset _, Bind _, WriteStatic _, Global _, WriteNamedProperty _,
                     WriteProperty _, Echo _, Return _, Raise _, Evaluate _ -> true;
            };
        }
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case Eval _, Include _ -> false;  // read and write CVs by name
                case ByReference _ -> false;      // a foreach or array element bound to a CV's slot
                case Yield _ -> false;            // suspends the frame
                case Literal _, Read _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _,
                     IsSet _, Not _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _,
                     Increment _, Closure _, Forward _, DynamicAllocate _, Binary _, StoreTemp _, Allocate _, Call _,
                     Assign _, InstanceOf _, UpdatePlace _, Convert _, Constant _, StaticProperty _, QuietProperty _ -> true;
            };
        }
    };

    /** A leaf function runs without a frame until something needs one (B1RequestContext.enterLeaf): up to three
     * plain untyped parameters, no captures or return type, and a body that calls no PHP code (only intrinsics),
     * never addresses its CVs by name and has no try/finally. Bounded in size: the leaf body is a second copy. */
    static boolean leafEligible(B1Cfg cfg) {
        IrFunction f = cfg.function();
        if (Boolean.getBoolean("b1.noLeaf") || f.params().size() > 3 || !f.captures().isEmpty() || f.returnType() != null
                || cfg.blocks().size() > 160) return false;
        for (Param p : f.params()) if (p.byRef() || p.variadic() || p.type() != null) return false;
        return walk(f.body(), LEAF_NODES);
    }

    private static final Visitor LEAF_NODES = new Visitor() {
        @Override public boolean statement(Statement s) {
            return switch (s) {
                case Region _, Branch _, Loop _, Each _, Jump _, Mark _, LoopExit _ -> true;
                case Finally _, TryCatch _, ClassDeclaration _ -> false;
            };
        }
        @Override public boolean action(Action a) {
            return switch (a) {
                case Write _, Return _, Evaluate _, Echo _, WriteProperty _, WriteNamedProperty _, WriteDim _, Unset _,
                     CoalesceDim _ -> true;
                case Bind _, WriteStatic _, Global _, StaticVar _, Raise _ -> false;
            };
        }
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case Call call -> intrinsicCall(call);
                case Literal _, Read _, QuietRead _, LoadTemp _, StoreTemp _, Prepared _, ArrayValue _, Dim _, IsSet _,
                     Not _, Choose _, Update _, Cast _, Increment _, IncrementPlace _, Binary _, Property _,
                     QuietProperty _, This _, Assign _, InstanceOf _, Constant _ -> true;
                case Yield _, CheckedReturn _, PassedArguments _, Closure _, Forward _, Eval _, DynamicAllocate _,
                     Allocate _, UpdatePlace _, ByReference _, Convert _, Include _, StaticProperty _ -> false;
            };
        }
        @Override public boolean capture(Capture c) { return false; }
    };

    // ---------------------------------------------------------------- values

    /** An expression whose value is never counted (null, bool, int, float or string): retaining or releasing it
     * does nothing, so a temporary holding only such values needs neither. */
    static boolean scalar(Expr e) {
        return switch (e) {
            case Literal _, IsSet _, Not _, InstanceOf _, Cast _, Increment _, IncrementPlace _ -> true;
            // + also unions arrays; ?? and ?: pass an operand through.
            case Binary b -> b.op() != Operator.ADD && !b.preservesValue();
            case Update u -> scalar(u.value());
            case Assign a -> scalar(a.value());
            case Choose c -> scalar(c.yes()) && scalar(c.no());
            case Call call -> intrinsicCall(call) && switch (lower(call.target().name())) {
                case "count", "sizeof", "strlen", "is_array", "is_string", "is_int", "is_null", "is_object",
                     "array_key_exists", "trim", "ucfirst", "key" -> true;
                default -> false;
            };
            case Yield _, Read _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _,
                 CheckedReturn _, PassedArguments _, Closure _, Forward _, Eval _, DynamicAllocate _, StoreTemp _,
                 Allocate _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, StaticProperty _,
                 QuietProperty _ -> false;
        };
    }

    /** A value the temporary storing it owns (a new reference: calls, allocations, conversions, built arrays). */
    static boolean owned(Expr e) {
        return switch (e) {
            case Call _, Allocate _, DynamicAllocate _, Eval _, Include _, Convert _, Assign _, Forward _,
                 PassedArguments _, Closure _, ArrayValue _ -> true;
            case Yield _, Literal _, Read _, This _, Property _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _,
                 Not _, Choose _, Update _, Cast _, CheckedReturn _, IncrementPlace _, Increment _, Binary _,
                 StoreTemp _, InstanceOf _, UpdatePlace _, ByReference _, Constant _, StaticProperty _,
                 QuietProperty _ -> false;
        };
    }

    /** Operands whose evaluation cannot change a CV an earlier operand borrowed. */
    static boolean pure(Expr e) {
        return switch (e) {
            case null -> false;
            case Read _, QuietRead _, Literal _, This _, LoadTemp _ -> true;
            case StoreTemp t -> pure(t.value());
            case Yield _, Property _, ArrayValue _, Prepared _, Dim _, IsSet _, Not _, Choose _, Update _, Cast _,
                 CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _, Forward _, Eval _,
                 DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _,
                 Convert _, Constant _, Include _, StaticProperty _, QuietProperty _ -> false;
        };
    }

    /** Operands PHP fetches lazily (delayed oplines): CVs, $this, literals and property/dimension chains of them. */
    static boolean delayable(Expr e) { return pl.codeloom.php.ir.PhpIrLowerer.delayable(e); }

    /** Global builtins called by name bind statically (PHP forbids redeclaring them): name -> arity, by-ref first. */
    static final Map<String,int[]> INTRINSICS = Map.ofEntries(
            Map.entry("is_array",new int[]{1,0}), Map.entry("is_string",new int[]{1,0}), Map.entry("is_int",new int[]{1,0}),
            Map.entry("is_null",new int[]{1,0}), Map.entry("is_object",new int[]{1,0}), Map.entry("count",new int[]{1,0}),
            Map.entry("sizeof",new int[]{1,0}), Map.entry("strlen",new int[]{1,0}), Map.entry("trim",new int[]{1,0}),
            Map.entry("ucfirst",new int[]{1,0}), Map.entry("current",new int[]{1,0}), Map.entry("key",new int[]{1,0}),
            Map.entry("get_object_vars",new int[]{1,0}), Map.entry("array_key_exists",new int[]{2,0}),
            Map.entry("str_replace",new int[]{3,0}), Map.entry("next",new int[]{1,1}), Map.entry("reset",new int[]{1,1}),
            Map.entry("array_pop",new int[]{1,1}), Map.entry("array_unshift",new int[]{2,1}));

    /**
     * php-src 8.5.13's frameless functions (ZEND_FRAMELESS_FUNCTION_NAME in its *_arginfo.h headers, bar dl_test's)
     * and their largest frameless arity. A direct call with no more arguments compiles to ZEND_FRAMELESS_ICALL_n
     * (zend_compile_frameless_icall): its operands stay the caller's temporaries, so a converted object argument
     * outlives the call instead of going at its conversion.
     */
    static final Map<String,Integer> FRAMELESS = Map.ofEntries(
            Map.entry("class_exists",2), Map.entry("dechex",1), Map.entry("dirname",2), Map.entry("implode",2),
            Map.entry("in_array",3), Map.entry("is_numeric",1), Map.entry("max",2), Map.entry("min",2),
            Map.entry("preg_match",2), Map.entry("preg_replace",3), Map.entry("property_exists",2),
            Map.entry("str_contains",2), Map.entry("str_replace",3), Map.entry("str_starts_with",2),
            Map.entry("strpos",3), Map.entry("strstr",3), Map.entry("strtr",3), Map.entry("substr",3),
            Map.entry("trim",2));

    /**
     * A call php-src compiles frameless: a function called by name with at most its frameless arity. (php-src also
     * needs the required arguments, and for a variadic one the exact arity; a call short of them fails before any
     * conversion, so it releases nothing either way.)
     */
    static boolean framelessCall(Call call) {
        Target t = call.target();
        if (t.kind() != Dispatch.FUNCTION) return false;
        String name = lower(t.name());
        Integer arity = FRAMELESS.get(name.startsWith("\\") ? name.substring(1) : name);
        return arity != null && call.args().size() <= arity;
    }

    /** A global builtin call bound statically (INTRINSICS). */
    static boolean intrinsicCall(Call call) {
        Target t = call.target();
        if (t.kind() != Dispatch.FUNCTION) return false;
        int[] spec = INTRINSICS.get(lower(t.name()));
        List<Argument> args = call.args();
        if (spec == null || args.size() != spec[0] || spec[1] == 1 && !args.getFirst().bindVariable()) return false;
        for (int i = 1; i < args.size(); i++) if (!pure(args.get(i).value())) return false;
        return true;
    }

    /** is_array/is_string/is_int/is_null/is_object of one by-value operand: a type test without a result temporary. */
    static String typeTest(Call call) {
        if (call.target().kind() != Dispatch.FUNCTION || call.args().size() != 1) return null;
        String name = lower(call.target().name());
        return switch (name) { case "is_array", "is_string", "is_int", "is_null", "is_object" -> name; default -> null; };
    }

    // ---------------------------------------------------------------- CV and temporary facts

    /** What the JVM-local slot strategies know about a function: the temporaries that can hold counted values,
     * the CVs that can hold a binding (B1Ref), per block the CVs definitely assigned on entry, and the float CVs. */
    record Facts(Set<Integer> counted, Set<Integer> boxable, BitSet[] defined, Doubles doubles) {
        /** Frame-backed bodies keep every CV and temporary in the frame and use none of these. */
        static final Facts NONE = new Facts(Set.of(), Set.of(), null, Doubles.NONE);
    }

    static Facts facts(B1Cfg cfg) {
        Uses uses = uses(cfg.function());
        BitSet[] defined = definedCvs(cfg);
        return new Facts(uses.counted, uses.boxable, defined, doubleCvs(cfg, uses, defined));
    }

    /** One walk of a body, for every slot fact at once. counted: temporaries written by a non-scalar StoreTemp, a
     * send or an iterator (the others hold scalars only: their stores and releases emit nothing). boxable: by-ref
     * parameters and captures, =&, global, static, and every CV a place is fetched from (dimension writes,
     * by-reference sends and array items, ++ and op= on dimensions); every other CV holds UNDEF or a plain value.
     * addressed: CVs used other than by a plain read or write (quiet reads, ++, unset, foreach and catch bindings,
     * ??= roots). writes: the values written to each CV. loaded: the temporaries read back by LoadTemp. */
    static final class Uses implements Visitor {
        final Set<Integer> counted = new HashSet<>(), boxable = new HashSet<>(), addressed = new HashSet<>();
        final Set<Integer> loaded = new HashSet<>();
        final Map<Integer, List<Expr>> writes = new HashMap<>();

        private void write(int id, Expr value) { writes.computeIfAbsent(id, k -> new ArrayList<>()).add(value); }

        @Override public boolean statement(Statement s) {
            switch (s) {
                case Each e -> { counted.add(e.iterator()); addressed.add(e.value()); addressed.add(e.key()); }
                case TryCatch t -> addressed.add(t.variable());
                case Branch _, Loop _, Jump _, Mark _, LoopExit _, Finally _, ClassDeclaration _, Region _ -> {}
            }
            return true;
        }
        @Override public boolean action(Action a) {
            switch (a) {
                case Write w -> write(w.local(), w.value());
                case Bind b -> { boxable.add(b.local()); placeRoot(b.place(), boxable); }
                case Global g -> boxable.add(g.local());
                case StaticVar s -> boxable.add(s.local());
                case CoalesceDim d -> { boxable.add(d.local()); addressed.add(d.local()); }
                case Unset u -> {
                    if (u.key() != null) placeRoot(u.root(), boxable);
                    if (u.root() instanceof Read(int id)) addressed.add(id);
                }
                case WriteDim d -> placeRoot(d.root(), boxable);
                case WriteStatic _, WriteNamedProperty _, WriteProperty _, Echo _, Return _, Raise _, Evaluate _ -> {}
            }
            return true;
        }
        @Override public boolean expr(Expr e) {
            switch (e) {
                case StoreTemp t -> { if (!scalar(t.value())) counted.add(t.id()); }
                case Assign a -> write(a.local(), a.value());
                case Update u -> write(u.local(), u.value());
                case LoadTemp t -> loaded.add(t.id());
                case QuietRead r -> addressed.add(r.local());
                case Increment i -> addressed.add(i.local());
                case IncrementPlace p -> placeRoot(p.place(), boxable);
                case UpdatePlace u -> placeRoot(u.root(), boxable);
                case ByReference r -> placeRoot(r.place(), boxable);
                case Closure c -> { for (Capture capture : c.captures()) if (capture.byRef()) boxable.add(capture.outer()); }
                case Yield _, Literal _, Read _, This _, Property _, ArrayValue _, Prepared _, Dim _, IsSet _, Not _,
                     Choose _, Cast _, CheckedReturn _, PassedArguments _, Forward _, Eval _, DynamicAllocate _,
                     Binary _, Allocate _, Call _, InstanceOf _, Convert _, Constant _, Include _, StaticProperty _,
                     QuietProperty _ -> {}
            }
            return true;
        }
        @Override public boolean argument(Argument a) {
            if (a.bindVariable() || !scalar(a.value())) counted.add(a.slot());
            if (a.bindVariable()) placeRoot(a.value(), boxable);
            return true;
        }
    }

    static Uses uses(IrFunction f) {
        Uses uses = new Uses();
        for (int i = 0; i < f.temps().size(); i++) if (f.temps().get(i) != TempKind.VALUE) uses.counted.add(i);
        for (int i = 0; i < f.params().size(); i++) if (f.params().get(i).byRef()) uses.boxable.add(i);
        for (Capture capture : f.captures()) if (capture.byRef()) uses.boxable.add(capture.inner());
        walk(f.body(), uses);
        return uses;
    }

    /** The CV a place is fetched from, if any. */
    private static void placeRoot(Expr e, Set<Integer> boxable) {
        switch (e) {
            case Prepared p -> placeRoot(p.result(), boxable);
            case StoreTemp t -> placeRoot(t.value(), boxable);
            case Dim d -> placeRoot(d.base(), boxable);
            case Read r -> boxable.add(r.local());
            case QuietRead r -> boxable.add(r.local());
            case Yield _, Literal _, This _, Property _, ArrayValue _, LoadTemp _, IsSet _, Not _, Choose _, Update _,
                 Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _, Forward _, Eval _,
                 DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _,
                 Convert _, Constant _, Include _, StaticProperty _, QuietProperty _ -> {}
        }
    }

    /** Per block: the CVs definitely assigned (not UNDEF) on entry. A must-analysis over every CFG edge; only
     * whole statements assign (Write, a top-level assignment), plus foreach and catch bindings; unset removes. */
    static BitSet[] definedCvs(B1Cfg cfg) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        int n = blocks.size(), cvs = cfg.function().locals().size();
        BitSet[] in = new BitSet[n];
        for (B1Cfg.Block block : blocks) {
            // A finally region resumes suspended exits later: no facts there.
            if (block.op() instanceof B1Cfg.Suspend || block.op() instanceof B1Cfg.Resume || block.op() instanceof B1Cfg.Cancel) {
                for (int i = 0; i < n; i++) in[i] = new BitSet();
                return in;
            }
        }
        for (int i = 0; i < n; i++) { in[i] = new BitSet(); in[i].set(0, cvs); }
        in[cfg.entry()].clear();
        ArrayDeque<Integer> work = new ArrayDeque<>();
        for (int i = 0; i < n; i++) work.add(i);
        boolean[] queued = new boolean[n];
        Arrays.fill(queued, true);
        while (!work.isEmpty()) {
            int id = work.poll();
            queued[id] = false;
            B1Cfg.Block block = blocks.get(id);
            BitSet entry = in[id];
            BitSet out = (BitSet) entry.clone();
            BitSet kept = (BitSet) entry.clone();
            switch (block.op()) {
                case B1Cfg.Enter _ -> {
                    IrFunction f = cfg.function();
                    for (int i = 0; i < f.params().size(); i++) out.set(i);
                    for (Capture capture : f.captures()) out.set(capture.inner());
                }
                case B1Cfg.Execute(_, Action action) -> assigned(action, out, kept);
                case B1Cfg.Catch(_, int local) -> out.set(local);
                case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                     B1Cfg.Declare _, B1Cfg.Cleanup _, B1Cfg.TestBranch _, B1Cfg.StartEach _, B1Cfg.NextEach _,
                     B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _ -> {}
            }
            if (block.normal() >= 0) {
                BitSet normal = out;
                if (block.op() instanceof B1Cfg.NextEach(Each each, _)) {
                    normal = (BitSet) entry.clone();
                    normal.set(each.value());
                    if (each.key() >= 0) normal.set(each.key());
                }
                flow(in, block.normal(), normal, work, queued);
            }
            if (block.exceptional() >= 0) flow(in, block.exceptional(), kept, work, queued);
            switch (block.op()) {
                case B1Cfg.TestBranch(_, int no) -> flow(in, no, out, work, queued);
                case B1Cfg.NextEach(_, int end) -> flow(in, end, entry, work, queued);
                case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                     B1Cfg.Enter _, B1Cfg.Execute _, B1Cfg.Declare _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.StartEach _,
                     B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _ -> {}
            }
        }
        return in;
    }

    /** The CVs a completed statement assigned (out) and the ones its exceptional exit still holds (kept). */
    private static void assigned(Action action, BitSet out, BitSet kept) {
        switch (action) {
            case Write w -> { out.set(w.local()); assignedChain(w.value(), out); }
            case Evaluate(Assign a) -> { out.set(a.local()); assignedChain(a.value(), out); }
            case Evaluate(Update u) -> out.set(u.local());
            case Evaluate(Increment i) -> out.set(i.local());
            case Unset(Read r, Expr key) when key == null -> { out.clear(r.local()); kept.clear(r.local()); }
            case Evaluate _, Unset _, CoalesceDim _, WriteDim _, Bind _, WriteStatic _, Global _, StaticVar _,
                 WriteNamedProperty _, WriteProperty _, Echo _, Return _, Raise _ -> {}
        }
    }

    /** $a = $b = $c = v: the nested assignments of a completed statement's value happened too. */
    private static void assignedChain(Expr value, BitSet out) {
        while (true) {
            if (value instanceof StoreTemp(int temp, Expr inner)) value = inner;
            else if (value instanceof Assign(int id, Expr inner)) { out.set(id); value = inner; }
            else return;
        }
    }

    private static void flow(BitSet[] in, int target, BitSet state, ArrayDeque<Integer> work, boolean[] queued) {
        BitSet next = (BitSet) in[target].clone();
        next.and(state);
        if (next.equals(in[target])) return;
        in[target] = next;
        if (!queued[target]) { queued[target] = true; work.add(target); }
    }

    /** The CVs a CFG operation reads (an op= reads its target, a closure its by-value captures). */
    static Set<Integer> cvReads(B1Cfg.Op op) {
        Set<Integer> reads = new HashSet<>();
        Visitor visitor = new Visitor() {
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case Read r -> reads.add(r.local());
                    case Update u -> reads.add(u.local());
                    case Yield _, Literal _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _,
                         IsSet _, Not _, Choose _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _,
                         Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, StoreTemp _, Allocate _,
                         Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _,
                         StaticProperty _, QuietProperty _ -> {}
                }
                return true;
            }
            // use ($v) reads $v when the closure is created (an undefined one warns and captures null).
            @Override public boolean capture(Capture c) { if (!c.byRef()) reads.add(c.outer()); return true; }
        };
        switch (op) {
            case B1Cfg.Execute x -> walk(x.action(), visitor);
            case B1Cfg.TestBranch t -> walk(t.test().value(), visitor);
            case B1Cfg.YieldPoint y -> { walk(y.key(), visitor); walk(y.value(), visitor); }
            case B1Cfg.ResolveCall r -> walk(r.target().receiver(), visitor);
            case B1Cfg.SendCall s -> walk(s.arg().value(), visitor);
            case B1Cfg.InvokeCall i -> walk(i.call(), visitor);
            // A foreach body is lowered into its own blocks; its operation carries only the source.
            case B1Cfg.StartEach s -> walk(s.each().source().value(), visitor);
            case B1Cfg.Receive _, B1Cfg.Enter _, B1Cfg.Declare _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.NextEach _,
                 B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _ -> {}
        }
        return reads;
    }

    // ---------------------------------------------------------------- unboxed scalar CVs
    // A CV lives in a JVM primitive local when it is never addressed (no reference, isset/++/unset/foreach/catch
    // binding), it is no parameter or capture, every read sees it definitely assigned, and every write is an
    // expression of that type. Each scalar type is a fixpoint over the same candidates and writes (unboxable).

    /** The CVs that can live in a JVM primitive local of some type, given every value written to them. */
    private static Set<Integer> unboxable(B1Cfg cfg, Uses uses, BitSet[] defined) {
        IrFunction f = cfg.function();
        Set<Integer> candidates = new HashSet<>();
        for (int i = f.params().size(); i < f.locals().size(); i++) candidates.add(i);
        candidates.removeAll(uses.boxable);
        candidates.removeAll(cfg.longLocals());
        for (Capture capture : f.captures()) candidates.remove(capture.inner());
        candidates.removeAll(uses.addressed);
        // Each read must see an assigned CV (an undefined one reads as null, with a warning).
        for (B1Cfg.Block block : cfg.blocks()) {
            for (int id : cvReads(block.op())) if (!defined[block.label()].get(id)) candidates.remove(id);
        }
        candidates.removeIf(id -> !uses.writes.containsKey(id));
        return candidates;
    }

    // PHP's + - * / with a float operand yield a float or throw (an array or object operand, division by zero),
    // whatever the other operand is. A CV whose every write is such an expression always holds a float: it lives
    // in a JVM double local. Float-only arithmetic on such operands is emitted as JVM double arithmetic; the rest
    // still runs through the runtime helper, whose (float) result is unboxed.
    /** The float CVs, and the temporaries some LoadTemp reads back (a StoreTemp into one is no float operand). */
    record Doubles(Set<Integer> cvs, Set<Integer> loadedTemps) {
        static final Doubles NONE = new Doubles(Set.of(), Set.of());
        /** Statically a float: a float literal, a float CV, or float arithmetic. */
        boolean of(Expr e) {
            return switch (e) {
                case Literal(Object value) -> value instanceof Double;
                case Read(int id) -> cvs.contains(id);
                case StoreTemp(int id, Expr value) -> !loadedTemps.contains(id) && of(value);
                case Binary b -> arithmetic(b.op()) && (of(b.left()) || of(b.right()));
                case Choose ch -> of(ch.yes()) && of(ch.no());
                case Assign(int id, Expr value) -> cvs.contains(id);
                case Update(int id, Binary value) -> cvs.contains(id);
                case Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _,
                     Not _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _,
                     Forward _, Eval _, DynamicAllocate _, Allocate _, Call _, InstanceOf _, UpdatePlace _,
                     ByReference _, Convert _, Constant _, Include _, StaticProperty _, QuietProperty _ -> false;
            };
        }
        /** A double operand: statically a float, or an int literal (converted at compile time). */
        boolean operand(Expr e) { return of(e) || e instanceof Literal(Long n); }
        /** Float arithmetic computed with a JVM double operation: both operands are double operands (each one
         * computes itself, through the runtime only where it has to). */
        boolean direct(Binary b) {
            return arithmetic(b.op()) && operand(b.left()) && operand(b.right()) && (of(b.left()) || of(b.right()));
        }
        static boolean arithmetic(Operator op) {
            return switch (op) {
                case ADD, SUB, MUL, DIV -> true;
                case MOD, CONCAT, IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE, AND, OR, COALESCE, ELVIS, SL, SR,
                     BW_AND, BW_OR, BW_XOR -> false;
            };
        }
    }

    static Doubles doubleCvs(B1Cfg cfg, Uses uses, BitSet[] defined) {
        if (Boolean.getBoolean("b1.noDoubles") || defined == null) return Doubles.NONE;
        Set<Integer> candidates = unboxable(cfg, uses, defined);
        while (true) {
            Doubles typed = new Doubles(Set.copyOf(candidates), Set.copyOf(uses.loaded));
            if (!candidates.removeIf(id -> !uses.writes.get(id).stream().allMatch(typed::of))) return typed;
        }
    }

    /** A straight-line CV written only integer literals and never sent by address can occupy a JVM long pair. */
    static Set<Integer> longLocals(IrFunction f) {
        if (f.fileBody() || !f.temps().isEmpty() || f.body().stream().anyMatch(s -> !(s instanceof Region))) return Set.of();
        Set<Integer> candidates = new HashSet<>();
        Set<Integer> boxed = new HashSet<>();
        for (int i = 0; i < f.params().size(); i++) boxed.add(i);
        for (Capture capture : f.captures()) if (capture.byRef()) boxed.add(capture.inner());
        // Only direct CV reads are compatible with the JVM-long representation. Operations
        // such as ++, quiet reads and closure binding require an addressable frame slot.
        for (Statement statement : f.body()) {
            Expr value = switch (((Region) statement).action()) {
                case Write w -> w.value();
                case Echo e -> e.value();
                case Return r -> r.value();
                case CoalesceDim _, WriteDim _, Unset _, Bind _, WriteStatic _, Global _, StaticVar _,
                     WriteNamedProperty _, WriteProperty _, Raise _, Evaluate _ -> null;
            };
            if (!registerExpression(value)) return Set.of();
        }
        boolean initializing = true;
        for (Statement s : f.body()) {
            Action a = ((Region) s).action();
            if (a instanceof Write(int id, Expr value)) {
                if (value instanceof Literal(Object v) && v instanceof Long) {
                    if (initializing) candidates.add(id);
                    continue;
                }
                boxed.add(id);
            }
            initializing = false;
        }
        candidates.removeAll(boxed);
        return Set.copyOf(candidates);
    }

    private static boolean registerExpression(Expr e) {
        return switch (e) {
            case null -> false;
            case Literal _, Read _ -> true;
            case Binary b -> registerExpression(b.left()) && registerExpression(b.right());
            case Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _, Not _,
                 Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _,
                 Closure _, Forward _, Eval _, DynamicAllocate _, StoreTemp _, Allocate _, Call _, Assign _,
                 InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, StaticProperty _,
                 QuietProperty _ -> false;
        };
    }
}
