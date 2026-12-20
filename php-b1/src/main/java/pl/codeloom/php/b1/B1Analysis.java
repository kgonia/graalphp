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
        /** After the node's operands were walked (not called once a callback ended the walk). */
        default void leave(Expr e) {}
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
            case Jump _, Mark _, LoopExit _, ClassDeclaration _, FunctionDeclaration _ -> true;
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
            case BindRef b -> walk(b.target(), v) && walk(b.source(), v);
            case WriteStatic w -> walk(w.place(), v) && walk(w.value(), v);
            case WriteGlobal w -> walk(w.name(), v) && walk(w.value(), v);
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
        // One frame per level: a 2,000-term chain (Zend/tests/generators/bug71441) walks 2,000 levels deep.
        boolean walked = switch (e) {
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
                if (!walk(call.target().receiver(), v) || !walk(call.target().dynamicName(), v)) yield false;
                for (Argument arg : call.args()) if (!v.argument(arg) || !walk(arg.value(), v)) yield false;
                yield true;
            }
            case Assign a -> walk(a.value(), v);
            case InstanceOf i -> walk(i.value(), v) && walk(i.dynamicClass(), v);
            case ClassConstant k -> walk(k.cls(), v) && walk(k.dynamicName(), v);
            case Clone c -> walk(c.value(), v);
            case NamedProperty p -> walk(p.receiver(), v) && walk(p.name(), v);
            case UpdatePlace u -> walk(u.root(), v) && walk(u.keys(), v) && walk(u.value(), v);
            case ByReference r -> walk(r.place(), v);
            case Convert c -> walk(c.value(), v);
            case Include i -> walk(i.path(), v);
            case GlobalVar g -> walk(g.name(), v);
            case Silence s -> walk(s.value(), v);
            case ListDim d -> walk(d.base(), v) && walk(d.key(), v);
            case AssignAction a -> walk(a.write(), v);
            case CoalesceAssign c -> walk(c.operands(), v) && walk(c.quietRead(), v) && walk(c.write(), v);
            case Match m -> {
                if (!walk(m.subject(), v)) yield false;
                for (MatchArm arm : m.arms()) {
                    if (!walk(arm.conditions(), v) || !walk(arm.body(), v)) yield false;
                }
                yield walk(m.defaultBody(), v);
            }
            case MatchError m -> walk(m.subject(), v);
            case CallableConvert c -> walk(c.target().receiver(), v) && walk(c.target().dynamicName(), v);
            case Nullsafe n -> walk(n.object(), v) && walk(n.chain(), v);
            case ThrowExpr t -> walk(t.value(), v);
            case BitNot n -> walk(n.value(), v);
            case ConstNew cn -> {
                for (ConstArg arg : cn.args()) if (!walk(arg.value(), v)) yield false;
                yield true;
            }
            case StaticProperty p -> walk(p.dynamicOwner(), v) && walk(p.dynamicName(), v);
            case Literal _, Read _, This _, LoadTemp _, QuietRead _, PassedArguments _, Increment _, Allocate _,
                 Constant _ -> true;
        };
        if (walked) v.leave(e);
        return walked;
    }

    private static boolean walk(Iterable<? extends Expr> exprs, Visitor v) {
        for (Expr e : exprs) if (!walk(e, v)) return false;
        return true;
    }

    // ---------------------------------------------------------------- slot strategy eligibility

    /** Whether a function's CVs and temporaries cannot be addressed by name or suspended across yields, so
     * {@link #facts(B1Cfg, Set)} are sound for both {@code Mode.JVM_LOCAL} and {@code Mode.FRAME} bodies. */
    static boolean factsEligible(B1Cfg cfg) {
        IrFunction f = cfg.function();
        if (f.generator() || f.fileBody() || f.returnsByRef()) return false;
        for (B1Cfg.Block block : cfg.blocks()) if (generatorStep(block.op())) return false;
        return walk(f.body(), FACTS_NODES);
    }

    /** A function whose CVs and temporaries can live in JVM locals: nothing addresses them by name or across
     * suspensions (no eval, include, generator or by-reference places of this extended set). A static variable's
     * CV holds its binding (a B1Ref, as a global's does); the function's other CVs stay unboxed. */
    static boolean fastEligible(B1Cfg cfg) {
        IrFunction f = cfg.function();
        if (f.generator() || f.fileBody() || f.returnsByRef() || Boolean.getBoolean("b1.slow")) return false;
        for (B1Cfg.Block block : cfg.blocks()) if (generatorStep(block.op())) return false;
        return walk(f.body(), JVM_LOCAL_NODES);
    }

    /** The operations of an expression split at its suspension points (B1GeneratorLowerer). */
    private static boolean generatorStep(B1Cfg.Op op) {
        return switch (op) {
            case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveClass _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                 B1Cfg.InitArray _, B1Cfg.AddArrayItem _ -> true;
            case B1Cfg.Enter _, B1Cfg.Execute _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.TestBranch _,
                 B1Cfg.StartEach _, B1Cfg.NextEach _, B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _,
                 B1Cfg.Leave _ -> false;
        };
    }

    private static final Visitor FACTS_NODES = new Visitor() {
        @Override public boolean action(Action a) {
            return switch (a) {
                case WriteGlobal w when w.local() -> false;
                case Write _, CoalesceDim _, WriteDim _, Unset _, Bind _, BindRef _, WriteStatic _, Global _, WriteGlobal _, WriteNamedProperty _,
                     WriteProperty _, Echo _, Return _, Raise _, Evaluate _, StaticVar _ -> true;
            };
        }
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case GlobalVar g when g.local() -> false;
                case Eval _, Include _ -> false;  // read and write CVs by name
                case Call call when call.target().kind() == Dispatch.FUNCTION
                        && java.util.Set.of("extract", "compact", "get_defined_vars")
                                .contains(pl.codeloom.php.ir.AsciiCase.lower(call.target().name())) -> false;
                case Yield _ -> false;            // suspends the frame
                case ByReference _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _,
                     Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _,
                     Literal _, Read _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _,
                     IsSet _, Not _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _,
                     Increment _, Closure _, Forward _, DynamicAllocate _, Binary _, StoreTemp _, Allocate _, Call _,
                     Assign _, InstanceOf _, UpdatePlace _, Convert _, Constant _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> true;
            };
        }
    };

    private static final Visitor JVM_LOCAL_NODES = new Visitor() {
        @Override public boolean action(Action a) {
            return switch (a) {
                case WriteGlobal w when w.local() -> false;
                case Write _, CoalesceDim _, WriteDim _, Unset _, Bind _, BindRef _, WriteStatic _, Global _, WriteGlobal _, WriteNamedProperty _,
                     WriteProperty _, Echo _, Return _, Raise _, Evaluate _, StaticVar _ -> true;
            };
        }
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case GlobalVar g when g.local() -> false;
                case Eval _, Include _ -> false;  // read and write CVs by name
                case Call call when call.target().kind() == Dispatch.FUNCTION
                        && java.util.Set.of("extract", "compact", "get_defined_vars", "func_get_arg", "func_num_args")
                                .contains(pl.codeloom.php.ir.AsciiCase.lower(call.target().name())) -> false;
                case Yield _ -> false;            // suspends the frame
                case ByReference _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _,
                     Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _,
                     Literal _, Read _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _,
                     IsSet _, Not _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _,
                     Increment _, Closure _, Forward _, DynamicAllocate _, Binary _, StoreTemp _, Allocate _, Call _,
                     Assign _, InstanceOf _, UpdatePlace _, Convert _, Constant _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> true;
            };
        }
    };

    /** Exact-checkable simple parameter/return types that can use an inline instanceof fast path. */
    static boolean simpleType(String type) {
        return type != null && (type.equals("int") || type.equals("float") || type.equals("string")
                || type.equals("bool") || type.equals("array"));
    }
    /** ?int, ?float, ?string, ?bool or ?array: null or a simpleType value passes inline. */
    static boolean nullableSimpleType(String type) {
        return type != null && type.length() > 1 && type.charAt(0) == '?' && simpleType(type.substring(1));
    }
    static boolean simpleReturnType(String type) {
        return type == null || simpleType(type) || type.equals("void") || type.equals("null");
    }
    static boolean scalarType(String type) {
        return type != null && switch (type) {
            case "int", "float", "string", "bool", "void", "null", "?int", "?float", "?string", "?bool" -> true;
            default -> false;
        };
    }

    /** A leaf function runs without a frame until something needs one (B1RequestContext.enterLeaf): up to three
     * plain (or simple-typed) parameters, no captures, simple return type, and a body that calls no PHP code (only
     * intrinsics), never addresses its CVs by name and has no try/finally. Bounded in size: the leaf body is a
     * second copy. */
    static boolean leafEligible(B1Cfg cfg) {
        IrFunction f = cfg.function();
        if (Boolean.getBoolean("b1.noLeaf") || f.returnsByRef() || f.params().size() > 3 || !f.captures().isEmpty()
                || !simpleReturnType(f.returnType()) || cfg.blocks().size() > 160 || propertyHook(f) || callAttributed(f)) return false;
        for (Param p : f.params()) {
            if (p.byRef() || p.variadic()) return false;
            if (p.type() != null && !simpleType(p.type())) return false;
            if (p.defaultValue() != null && !(p.defaultValue() instanceof Literal)) return false;
        }
        return !usesCalledClass(f) && walk(f.body(), LEAF_NODES);
    }

    /** A property hook method ($prop::get / $prop::set): it always runs in a frame, which is how the runtime
     * recognizes the hook's own backing-store accesses (B1Object.inPropertyHook). */
    static boolean propertyHook(IrFunction f) {
        return f.owner() != null && f.name() != null && f.name().startsWith("$");
    }

    /** A function whose calls report its #[\Deprecated] or #[\NoDiscard] attribute (B1RequestContext.attributedCall,
     * from the caller's frame before its own frame exists). */
    static boolean callAttributed(IrFunction f) {
        return Attribute.any(f.attributes(), "deprecated") || Attribute.any(f.attributes(), "nodiscard");
    }

    /** A read-only leaf function: writes only its own CVs, allocates no counted values, calls only pure read-only
     * intrinsics. Its callers keep arguments their variables hold (consumes=false), so runLeaf borrows CVs and B1Array
     * iterators with zero RC ops; a call passing a temporary only it holds hands it over (ownedCall), and
     * the frame path (run) then owns it, as php-src's callee does. */
    static boolean pureLeaf(B1Cfg cfg, Facts facts, boolean plainThis) {
        if (!leafEligible(cfg) || !walk(cfg.function().body(), PURE_LEAF_NODES)) return false;
        // A string parameter given a Stringable object runs __toString in the callee after the caller sent its
        // arguments: that code can release the caller's holder of a borrowed argument, and binding the coerced string
        // replaces the parameter, which php-src destroys right then, before the body runs, even if the body never
        // writes it.
        for (Param p : cfg.function().params()) if ("string".equals(p.type())) return false;
        // A weak string return check can invoke __toString after fetching its operand.
        if ("string".equals(cfg.function().returnType()) && !walk(cfg.function().body(), new Visitor() {
            @Override public boolean expr(Expr e) {
                return !(e instanceof CheckedReturn(Expr v, _) && v != null && !scalar(v, facts.scalarCvs(), facts.scalarMethods()));
            }
        })) return false;
        BitSet[] arrays = leafArrayGuards(cfg, facts);
        for (B1Cfg.Block block : cfg.blocks()) {
            Set<Integer> known = leafKnownArrays(block, facts, arrays);
            // No PHP code may run inside a pure leaf. Entry checks that no diagnostic runs any
            // (B1RequestContext.enterLeaf), but PHP code run here could install an error handler or a chunked output
            // handler, and a later diagnostic (also in a later loop iteration) would run it while operands are
            // borrowed. Re-entry could also release a borrowed operand's owner itself.
            if (mayInvokeUserCode(block.op(), plainThis, known, facts.scalarCvs())) return false;
            if (drainsLate(block.op(), plainThis, known, facts.defined()[block.label()], facts.scalarCvs(),
                    cfg.function().returnType())) return false;
        }
        return true;
    }

    /** A pure leaf's temporaries do not retain, so a kept magic value is drained only when its operation ends. PHP
     * destroys it where it is consumed. Its destructor is PHP code: whatever else the operation evaluates can see
     * the difference if it reads state the destructor can change or prints a diagnostic. So next to the one site
     * that keeps the value, an operation that may keep one holds only nodes that observe nothing ({@link #unobserving}). */
    private static boolean drainsLate(B1Cfg.Op op, boolean plainThis, Set<Integer> arrays, BitSet defined,
                                      Set<Integer> scalarCvs, String returnType) {
        if (!mayKeepAny(op, plainThis, arrays)) return false;
        int[] sites = {0};
        Visitor count = new Visitor() {
            @Override public boolean expr(Expr e) {
                if (!unobserving(e, defined, scalarCvs, returnType)) sites[0]++;
                return true;
            }
        };
        switch (op) {
            case B1Cfg.Execute x -> walk(x.action(), count);
            case B1Cfg.TestBranch t -> walk(t.test().value(), count);
            case B1Cfg.StartEach s -> walk(s.each().source().value(), count);
            default -> { return true; }
        }
        return sites[0] > 1;
    }

    /**
     * A node that reads no state a destructor can change, raises no diagnostic and calls no PHP code (its operands
     * are counted on their own): a literal, $this, a definitely assigned or quietly read CV, the temporaries' plumbing,
     * ===/!== with a side that cannot be an array (arrays compare their elements, which may be references), &&, ||,
     * ??, ?:, !, isset, instanceof of a named class, a type test, and a bool return of a bool. Everything else counts:
     * any dimension or property read (also on a known array or plain $this), a constant, a possibly undefined CV,
     * arithmetic, bitwise and loose comparison operators, increments, casts, other intrinsics, a coercing return.
     */
    private static boolean unobserving(Expr e, BitSet defined, Set<Integer> scalarCvs, String returnType) {
        return switch (e) {
            case Literal _, This _, QuietRead _, LoadTemp _, StoreTemp _, Prepared _, Not _, IsSet _, Choose _ -> true;
            case Read(int cv) -> defined.get(cv);
            case Binary b -> switch (b.op()) {
                case IDENTICAL, NOT_IDENTICAL -> scalar(b.left(), scalarCvs) || scalar(b.right(), scalarCvs);
                case AND, OR, COALESCE, ELVIS -> true;
                default -> false;
            };
            case InstanceOf i -> i.dynamicClass() == null;
            case Call call -> intrinsicCall(call) && typeTest(call) != null;
            case CheckedReturn(Expr v, boolean missing) -> !missing && v != null
                    && ("bool".equals(returnType) || "?bool".equals(returnType)) && boolValued(v);
            default -> false;
        };
    }

    /** An expression whose value is always a bool. */
    private static boolean boolValued(Expr e) {
        return switch (e) {
            case Literal(Object v) -> v instanceof Boolean;
            case StoreTemp(_, Expr v) -> boolValued(v);
            case Not _, IsSet _, InstanceOf _ -> true;
            case Binary b -> switch (b.op()) {
                case IDENTICAL, NOT_IDENTICAL, AND, OR -> true;
                default -> false;
            };
            case Call call -> intrinsicCall(call) && typeTest(call) != null;
            default -> false;
        };
    }

    /** Guard facts valid throughout an operation, including assignments nested in its expression. */
    static Set<Integer> leafKnownArrays(B1Cfg.Block block, Facts facts, BitSet[] arrays) {
        Set<Integer> known = new HashSet<>(facts.arrayCvs());
        arrays[block.label()].stream().forEach(known::add);
        Visitor kill = new Visitor() {
            @Override public boolean expr(Expr e) {
                if (e instanceof Assign(int cv, _)) known.remove(cv);
                return true;
            }
        };
        if (block.op() instanceof B1Cfg.Execute(_, Action a)) walk(a, kill);
        else if (block.op() instanceof B1Cfg.TestBranch t) walk(t.test().value(), kill);
        return known;
    }

    /** Re-entry, rather than kept temporaries: quiet magic and coercing intrinsics call PHP too.
     * Nodes outside the pure-leaf language are conservatively effectful. */
    static boolean mayInvokeUserCode(B1Cfg.Op op, boolean plainThis, Set<Integer> arrays,
                                     Set<Integer> scalarCvs) {
        return switch (op) {
            case B1Cfg.Execute x -> switch (x.action()) {
                case Write(_, Expr v) -> mayInvokeUserCode(v, plainThis, arrays, scalarCvs);
                case Return(Expr v) -> mayInvokeUserCode(v, plainThis, arrays, scalarCvs);
                case Evaluate(Expr v) -> mayInvokeUserCode(v, plainThis, arrays, scalarCvs);
                default -> true;
            };
            case B1Cfg.TestBranch t -> mayInvokeUserCode(t.test().value(), plainThis, arrays, scalarCvs);
            case B1Cfg.StartEach s -> !arrayRead(s.each().source().value(), arrays)
                    || mayInvokeUserCode(s.each().source().value(), plainThis, arrays, scalarCvs);
            case B1Cfg.NextEach n -> !arrayRead(n.each().source().value(), arrays);
            case B1Cfg.Enter _, B1Cfg.Cleanup _, B1Cfg.Pass _, B1Cfg.Leave _ -> false;
            default -> true;
        };
    }

    private static boolean arrayRead(Expr e, Set<Integer> arrays) {
        return e instanceof Read(int cv) && arrays.contains(cv)
                || e instanceof QuietRead(int quietCv) && arrays.contains(quietCv)
                || e instanceof StoreTemp(_, Expr v) && arrayRead(v, arrays);
    }

    private static boolean invokesHere(Expr e, boolean plainThis, Set<Integer> arrays, Set<Integer> scalarCvs) {
        return switch (e) {
            case Property(Expr recv, _) -> !(plainThis && recv instanceof This);
            case QuietProperty _ -> true; // plainThis excludes __get, but does not exclude __isset
            case Dim(Expr base, _, _) -> !arrayRead(base, arrays);
            case Cast(Expr v, boolean string) -> string && !scalar(v, scalarCvs);
            case Binary b -> switch (b.op()) {
                case CONCAT -> !scalar(b.left(), scalarCvs) || !scalar(b.right(), scalarCvs);
                // Loosely comparing an object (or an array holding one) with a string calls __toString, and with a
                // number raises a notice for the error handler. Against null or a bool both sides only become bools.
                case EQ, NE, LT, LE, GT, GE, SPACESHIP -> !nullOrBool(b.left()) && !nullOrBool(b.right())
                        && (!scalar(b.left(), scalarCvs) || !scalar(b.right(), scalarCvs));
                default -> false;
            };
            case CheckedReturn _ -> false; // coercing returns are excluded by pureLeaf
            case Call call -> !intrinsicCall(call) || switch (lower(call.target().name())) {
                case "is_array", "is_string", "is_int", "is_null", "is_object", "array_key_exists" -> false;
                case "count", "sizeof" -> !arrayRead(call.args().getFirst().value(), arrays);
                default -> call.args().stream().anyMatch(a -> !scalar(a.value(), scalarCvs));
            };
            case Literal _, Read _, This _, QuietRead _, LoadTemp _, StoreTemp _, Prepared _, IsSet _, Not _,
                 Choose _, Update _, Increment _, Assign _, InstanceOf _, Constant _ -> false;
            default -> true;
        };
    }

    private static boolean nullOrBool(Expr e) {
        return e instanceof Literal(Object v) && (v == null || v instanceof Boolean);
    }

    private static boolean mayInvokeUserCode(Expr e, boolean plainThis, Set<Integer> arrays, Set<Integer> scalarCvs) {
        if (e == null) return false;
        if (invokesHere(e, plainThis, arrays, scalarCvs)) return true;
        return switch (e) {
            case Binary b -> mayInvokeUserCode(b.left(), plainThis, arrays, scalarCvs)
                    || mayInvokeUserCode(b.right(), plainThis,
                            b.op() == Operator.AND || b.op() == Operator.OR
                                    ? leafRightArrays(b.left(), b.op() == Operator.AND, b.right(), arrays) : arrays, scalarCvs);
            case Choose c -> mayInvokeUserCode(c.test(), plainThis, arrays, scalarCvs)
                    || mayInvokeUserCode(c.yes(), plainThis, leafRightArrays(c.test(), true, c.yes(), arrays), scalarCvs)
                    || mayInvokeUserCode(c.no(), plainThis, leafRightArrays(c.test(), false, c.no(), arrays), scalarCvs);
            case Property p -> mayInvokeUserCode(p.receiver(), plainThis, arrays, scalarCvs);
            case QuietProperty p -> mayInvokeUserCode(p.receiver(), plainThis, arrays, scalarCvs);
            case Dim d -> mayInvokeUserCode(d.base(), plainThis, arrays, scalarCvs) || mayInvokeUserCode(d.key(), plainThis, arrays, scalarCvs);
            case Call call -> mayInvokeUserCode(call.target().receiver(), plainThis, arrays, scalarCvs)
                    || mayInvokeUserCode(call.target().dynamicName(), plainThis, arrays, scalarCvs)
                    || call.args().stream().anyMatch(a -> mayInvokeUserCode(a.value(), plainThis, arrays, scalarCvs));
            case Prepared p -> p.operands().stream().anyMatch(v -> mayInvokeUserCode(v, plainThis, arrays, scalarCvs))
                    || mayInvokeUserCode(p.result(), plainThis, arrays, scalarCvs);
            case StoreTemp t -> mayInvokeUserCode(t.value(), plainThis, arrays, scalarCvs);
            case IsSet i -> mayInvokeUserCode(i.value(), plainThis, arrays, scalarCvs);
            case Not n -> mayInvokeUserCode(n.value(), plainThis, arrays, scalarCvs);
            case Cast c -> mayInvokeUserCode(c.value(), plainThis, arrays, scalarCvs);
            case CheckedReturn r -> mayInvokeUserCode(r.value(), plainThis, arrays, scalarCvs);
            case Assign a -> mayInvokeUserCode(a.value(), plainThis, arrays, scalarCvs);
            case Update u -> mayInvokeUserCode(u.value(), plainThis, arrays, scalarCvs);
            case InstanceOf i -> mayInvokeUserCode(i.value(), plainThis, arrays, scalarCvs)
                    || mayInvokeUserCode(i.dynamicClass(), plainThis, arrays, scalarCvs);
            case Literal _, Read _, This _, QuietRead _, LoadTemp _, Increment _, Constant _ -> false;
            default -> true;
        };
    }

    /** A guard also protects the later operand of &&/||; assignments in either operand invalidate it. */
    private static Set<Integer> leafRightArrays(Expr left, boolean outcome, Expr right, Set<Integer> arrays) {
        BitSet known = new BitSet();
        arrays.forEach(known::set);
        refineLeafArrays(left, outcome, known, Set.of());
        Visitor kill = new Visitor() {
            @Override public boolean expr(Expr inner) {
                if (inner instanceof Assign(int cv, _)) known.clear(cv);
                return true;
            }
        };
        walk(left, kill); walk(right, kill);
        Set<Integer> result = new HashSet<>();
        known.stream().forEach(result::add);
        return result;
    }

    /** Array-only branches cannot call ArrayAccess. Propagate is_array guards over CFG edges,
     * killing a guard whenever its CV is written (including writes nested in a condition). */
    static BitSet[] leafArrayGuards(B1Cfg cfg, Facts facts) {
        int n = cfg.blocks().size(), cvs = cfg.function().locals().size();
        BitSet[] in = new BitSet[n];
        for (int i = 0; i < n; i++) { in[i] = new BitSet(cvs); in[i].set(0, cvs); }
        in[cfg.entry()].clear();
        ArrayDeque<Integer> work = new ArrayDeque<>();
        boolean[] queued = new boolean[n];
        for (int i = 0; i < n; i++) { work.add(i); queued[i] = true; }
        while (!work.isEmpty()) {
            int id = work.remove(); queued[id] = false;
            B1Cfg.Block block = cfg.blocks().get(id);
            BitSet out = (BitSet) in[id].clone();
            Visitor kill = new Visitor() {
                @Override public boolean action(Action a) {
                    if (a instanceof Write(int cv, _)) out.clear(cv);
                    return true;
                }
                @Override public boolean expr(Expr e) {
                    if (e instanceof Assign(int cv, _)) out.clear(cv);
                    return true;
                }
            };
            if (block.op() instanceof B1Cfg.Execute(_, Action a)) walk(a, kill);
            if (block.op() instanceof B1Cfg.NextEach(Each each, _)) {
                out.clear(each.value());
                if (each.key() >= 0) out.clear(each.key());
            }
            BitSet yes = (BitSet) out.clone(), no = (BitSet) out.clone();
            if (block.op() instanceof B1Cfg.TestBranch t) {
                walk(t.test().value(), kill);
                yes = (BitSet) out.clone(); no = (BitSet) out.clone();
                refineLeafArrays(t.test().value(), true, yes, facts.boxable());
                refineLeafArrays(t.test().value(), false, no, facts.boxable());
                // A later assignment in the same boolean expression can invalidate an earlier type test.
                BitSet yesFacts = yes, noFacts = no;
                walk(t.test().value(), new Visitor() {
                    @Override public boolean expr(Expr e) {
                        if (e instanceof Assign(int cv, _)) { yesFacts.clear(cv); noFacts.clear(cv); }
                        return true;
                    }
                });
                flow(in, t.otherwise(), no, work, queued);
            }
            if (block.normal() >= 0) flow(in, block.normal(), yes, work, queued);
            if (block.exceptional() >= 0) flow(in, block.exceptional(), in[id], work, queued);
            if (block.op() instanceof B1Cfg.NextEach(_, int end)) flow(in, end, in[id], work, queued);
        }
        return in;
    }

    private static void refineLeafArrays(Expr test, boolean outcome, BitSet arrays, Set<Integer> boxable) {
        switch (test) {
            case StoreTemp(_, Expr value) -> refineLeafArrays(value, outcome, arrays, boxable);
            case Not(Expr value) -> refineLeafArrays(value, !outcome, arrays, boxable);
            case Binary b when b.op() == Operator.AND && outcome || b.op() == Operator.OR && !outcome -> {
                refineLeafArrays(b.left(), outcome, arrays, boxable);
                refineLeafArrays(b.right(), outcome, arrays, boxable);
            }
            case Call call when outcome && intrinsicCall(call) && "is_array".equals(lower(call.target().name()))
                    && call.args().size() == 1 && call.args().getFirst().value() instanceof Read(int cv)
                    && !boxable.contains(cv) -> arrays.set(cv);
            default -> {}
        }
    }

    private static final Visitor PURE_LEAF_NODES = new Visitor() {
        @Override public boolean statement(Statement s) {
            return switch (s) {
                case Each e -> !(e.source().value() instanceof ByReference);
                case Region _, Branch _, Loop _, Jump _, Mark _, LoopExit _ -> true;
                case Finally _, TryCatch _, ClassDeclaration _, FunctionDeclaration _ -> false;
            };
        }
        @Override public boolean action(Action a) {
            return switch (a) {
                case Write _, Return _, Evaluate _ -> true;
                case Echo _, WriteProperty _, WriteNamedProperty _, WriteDim _, Unset _, CoalesceDim _,
                     Bind _, BindRef _, WriteStatic _, WriteGlobal _, Global _, StaticVar _, Raise _ -> false;
            };
        }
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case Call call -> intrinsicCall(call) && switch (lower(call.target().name())) {
                    case "is_array", "is_string", "is_int", "is_null", "is_object", "array_key_exists",
                         "count", "sizeof", "strlen", "trim", "ucfirst", "str_replace", "sqrt" -> true;
                    default -> false;
                };
                case Literal _, Read _, QuietRead _, LoadTemp _, StoreTemp _, Prepared _, Dim _, IsSet _,
                     Not _, Choose _, Update _, Cast _, CheckedReturn _, Increment _, Binary _, Property _,
                     QuietProperty _, This _, Assign _, InstanceOf _, Constant _ -> true;
                case ArrayValue _, Yield _, PassedArguments _, Closure _, Forward _, Eval _, DynamicAllocate _,
                     Allocate _, IncrementPlace _, UpdatePlace _, ByReference _, Convert _, Include _, GlobalVar _,
                     Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _, StaticProperty _, ClassConstant _, Clone _, NamedProperty _ -> false;
            };
        }
    };

    /** Whether the function reads its called class (late static binding): static::, new static, instanceof static,
     * a static return type, get_called_class() and the self::, parent::, static:: calls that forward it. */
    static boolean usesCalledClass(IrFunction f) {
        if (f.returnType() != null && f.returnType().contains("static")) return true;
        return !walk(f.body(), f.owner() == null ? CALLED_FREE : CALLED_FREE_IN_CLASS);
    }
    /** Whether the body reads $this (ZEND_ACC_USES_THIS). */
    static boolean usesThis(IrFunction f) {
        return !walk(f.body(), new Visitor() {
            @Override public boolean expr(Expr e) { return !(e instanceof This); }
        });
    }
    /** Builtins that may resolve a relative class callable (self/static/parent) in the caller's class scope. */
    private static final Set<String> CALLABLE_BUILTINS = Set.of(
            "call_user_func", "call_user_func_array", "is_callable",
            "forward_static_call", "forward_static_call_array",
            "array_map", "array_filter", "array_reduce", "array_walk",
            "array_find", "array_find_key", "array_any", "array_all",
            "usort", "uasort", "uksort", "set_error_handler",
            "register_shutdown_function", "spl_autoload_register");
    /** In a class, a closure created there captures the called class (zend_create_closure's called_scope), and
     * dynamic/callable-resolving calls may resolve 'self::', 'static::', or 'parent::' in this frame's scope. */
    private static final Visitor CALLED_FREE_IN_CLASS = new Visitor() {
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case Closure _, Forward _, Eval _ -> false;
                case CallableConvert cc when cc.target().kind() == Dispatch.DYNAMIC -> false;
                case Call call when call.target().kind() == Dispatch.DYNAMIC
                        || (call.target().kind() == Dispatch.FUNCTION
                        && CALLABLE_BUILTINS.contains(lower(call.target().name()))) -> false;
                default -> CALLED_FREE.expr(e);
            };
        }
    };
    private static final Visitor CALLED_FREE = new Visitor() {
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case ClassConstant(Literal(Object cls), String name, _) -> !"static".equals(cls);
                case Allocate a -> !"static".equals(a.className());
                case StaticProperty p -> !"static".equals(p.owner());
                case InstanceOf i -> !"static".equals(i.className());
                case Call call when call.target().kind() == Dispatch.STATIC && call.target().receiver() instanceof Literal(Object cls) ->
                        !("self".equals(cls) || "parent".equals(cls) || "static".equals(cls));
                case CallableConvert cc when cc.target().kind() == Dispatch.STATIC && cc.target().receiver() instanceof Literal(Object cls) ->
                        !("self".equals(cls) || "parent".equals(cls) || "static".equals(cls));
                default -> true;
            };
        }
    };

    private static final Visitor LEAF_NODES = new Visitor() {
        @Override public boolean statement(Statement s) {
            return switch (s) {
                case Region _, Branch _, Loop _, Each _, Jump _, Mark _, LoopExit _ -> true;
                case Finally _, TryCatch _, ClassDeclaration _, FunctionDeclaration _ -> false;
            };
        }
        @Override public boolean action(Action a) {
            return switch (a) {
                case Write _, Return _, Evaluate _, Echo _, WriteProperty _, WriteNamedProperty _, WriteDim _, Unset _,
                     CoalesceDim _ -> true;
                case Bind _, BindRef _, WriteStatic _, WriteGlobal _, Global _, StaticVar _, Raise _ -> false;
            };
        }
        @Override public boolean expr(Expr e) {
            return switch (e) {
                case Call call -> intrinsicCall(call);
                case ArrayValue a -> a.items().stream().noneMatch(Item::unpack);
                case Literal _, Read _, QuietRead _, LoadTemp _, StoreTemp _, Prepared _, Dim _, IsSet _,
                     Not _, Choose _, Update _, Cast _, CheckedReturn _, Increment _, IncrementPlace _, Binary _, Property _,
                     QuietProperty _, This _, Assign _, InstanceOf _, Constant _ -> true;
                case Yield _, PassedArguments _, Closure _, Forward _, Eval _, DynamicAllocate _,
                     Allocate _, UpdatePlace _, ByReference _, Convert _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _, StaticProperty _, ClassConstant _, Clone _,
                     NamedProperty _ -> false;
            };
        }
        @Override public boolean capture(Capture c) { return false; }
    };

    // ---------------------------------------------------------------- values

    /** Global PHP builtins provably returning only scalars (null, bool, int, float, string) — never counted values.
     * Guarded against B1BuiltinRegistry.table() so unimplemented/polyfilled names are never assumed builtin. */
    private static final Set<String> SCALAR_BUILTINS = Set.of(
            "strtolower", "strtoupper", "substr", "ltrim", "rtrim", "trim", "ucfirst", "lcfirst", "ucwords",
            "str_repeat", "str_pad", "str_rot13", "strrev", "strtr", "sprintf", "vsprintf", "implode", "join",
            "md5", "sha1", "crc32", "base64_encode", "base64_decode", "rawurlencode", "rawurldecode",
            "urlencode", "urldecode", "bin2hex", "hex2bin", "nl2br", "htmlspecialchars", "htmlentities",
            "html_entity_decode", "strip_tags", "addslashes", "stripslashes", "quotemeta", "preg_quote",
            "chr", "strval", "json_encode", "serialize",
            "mb_strlen", "mb_substr", "mb_strtolower", "mb_strtoupper", "mb_strpos", "mb_strrpos",
            "mb_stripos", "mb_strripos", "mb_strcut", "mb_detect_encoding", "mb_internal_encoding",
            "dirname", "basename", "realpath", "getcwd", "get_class", "get_debug_type", "gettype",
            "get_parent_class", "date", "gmdate",
            "strlen", "count", "sizeof", "strpos", "stripos", "strrpos", "strripos", "substr_count",
            "strcmp", "strcasecmp", "strncmp", "strncasecmp", "strnatcmp", "strnatcasecmp",
            "version_compare", "strspn", "strcspn", "str_contains", "str_starts_with", "str_ends_with",
            "ord", "intval", "floatval", "doubleval", "boolval",
            "abs", "floor", "ceil", "round", "sqrt", "pow", "log", "log10", "exp",
            "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "fmod", "intdiv", "hypot",
            "deg2rad", "rad2deg", "is_nan", "is_finite", "is_infinite", "pi",
            "time", "microtime", "strtotime", "mktime", "gmmktime", "checkdate",
            "preg_match", "preg_match_all", "preg_last_error", "preg_last_error_msg",
            "json_last_error", "json_last_error_msg",
            "is_array", "is_string", "is_int", "is_integer", "is_long", "is_float", "is_double",
            "is_bool", "is_null", "is_object", "is_numeric", "is_scalar", "is_callable", "is_iterable",
            "is_countable", "is_resource",
            "ctype_alpha", "ctype_alnum", "ctype_digit", "ctype_xdigit", "ctype_lower", "ctype_upper",
            "ctype_space", "ctype_print", "ctype_graph", "ctype_punct", "ctype_cntrl",
            "in_array", "array_key_exists", "key_exists", "array_search", "array_is_list", "key",
            "class_exists", "interface_exists", "trait_exists", "enum_exists", "function_exists",
            "method_exists", "property_exists", "defined", "is_a", "is_subclass_of",
            "file_exists", "is_file", "is_dir", "is_link", "is_readable", "is_writable", "is_writeable",
            "filesize", "filemtime", "filectime", "fileatime", "file_put_contents", "file_get_contents",
            "unlink", "mkdir", "rmdir", "rename", "copy", "chmod",
            "http_response_code", "headers_sent", "ob_get_level", "ob_get_length",
            "ob_get_contents", "ob_get_clean", "ob_end_clean", "ob_end_flush", "ob_start",
            "spl_object_id", "spl_object_hash",
            "hash", "hash_hmac", "hash_equals", "hash_pbkdf2", "hash_file", "hash_hmac_file",
            "array_key_first", "array_key_last", "array_sum", "array_product", "array_push", "array_unshift",
            "strstr", "stristr", "strchr", "strrchr", "strpbrk", "substr_compare",
            "number_format", "wordwrap", "chunk_split", "htmlspecialchars_decode", "http_build_query",
            "dechex", "decbin", "decoct", "hexdec", "bindec", "octdec", "base_convert",
            "mt_rand", "rand", "random_int", "random_bytes", "uniqid",
            "gzencode", "gzdecode", "gzcompress", "gzuncompress", "gzdeflate", "gzinflate",
            "password_hash", "password_verify", "password_needs_rehash",
            "sort", "rsort", "asort", "arsort", "ksort", "krsort", "usort", "uasort", "uksort",
            "natsort", "natcasesort", "shuffle",
            "gc_collect_cycles", "gc_enabled", "memory_get_usage", "memory_get_peak_usage",
            "ini_get", "error_reporting", "define", "extension_loaded", "php_sapi_name", "phpversion",
            "fclose", "fflush", "feof", "ftell", "fseek", "rewind", "fwrite", "fputs", "fread",
            "fgets", "fgetc", "ftruncate", "touch",
            "session_id", "session_name", "session_status", "session_start", "session_write_close",
            "session_destroy", "session_unset", "setcookie", "setrawcookie", "header", "header_remove");

    private static boolean scalarBuiltin(Call call) {
        Target t = call.target();
        if (t.kind() != Dispatch.FUNCTION || t.receiver() != null || t.dynamicName() != null) return false;
        String name = lower(t.name());
        return name.indexOf('\\') < 0 && SCALAR_BUILTINS.contains(name)
                && pl.codeloom.php.b1.runtime.B1BuiltinRegistry.table().containsKey(name);
    }

    private static boolean isIntGuardedValue(Expr test, Expr yes) {
        if (!(yes instanceof LoadTemp) && !(yes instanceof Read)) return false;
        if (!(test instanceof Call call) || call.usesCollector() || call.args().size() != 1) return false;
        Target t = call.target();
        return t.kind() == Dispatch.FUNCTION && t.receiver() == null && t.dynamicName() == null
                && t.name() != null && "is_int".equals(lower(t.name()))
                && call.args().getFirst().value().equals(yes);
    }

    private static boolean isThisReceiver(Expr e) {
        while (e instanceof StoreTemp(_, Expr v)) e = v;
        return e instanceof This;
    }

    private static boolean isSelfReceiver(Expr e) {
        while (e instanceof StoreTemp(_, Expr v)) e = v;
        return e instanceof Literal(Object v) && v instanceof String s && s.equalsIgnoreCase("self");
    }

    private static boolean scalarMethodCall(Call call, Set<String> scalarMethods) {
        if (scalarMethods.isEmpty()) return false;
        Target t = call.target();
        if (t.dynamicName() != null || t.name() == null) return false;
        if (!scalarMethods.contains(lower(t.name()))) return false;
        return (t.kind() == Dispatch.METHOD && isThisReceiver(t.receiver()))
                || (t.kind() == Dispatch.STATIC && isSelfReceiver(t.receiver()));
    }

    /** An expression whose value is never counted (null, bool, int, float or string): retaining or releasing it
     * does nothing, so a temporary holding only such values needs neither. */
    static boolean scalar(Expr e) { return scalar(e, Set.of(), Set.of()); }
    static boolean scalar(Expr e, Set<Integer> scalarCvs) { return scalar(e, scalarCvs, Set.of()); }
    static boolean scalar(Expr e, Set<Integer> scalarCvs, Set<String> scalarMethods) {
        return switch (e) {
            case Literal _, IsSet _, Not _, BitNot _, InstanceOf _, Cast _, Increment _, IncrementPlace _ -> true;
            case Read(int id) -> scalarCvs.contains(id);
            case QuietRead(int id) -> scalarCvs.contains(id);
            case StoreTemp(_, Expr value) -> scalar(value, scalarCvs, scalarMethods);
            case Prepared(_, Expr result) -> scalar(result, scalarCvs, scalarMethods);
            case Silence(Expr value) -> scalar(value, scalarCvs, scalarMethods);
            case Convert c -> "float".equals(c.type());
            case CheckedReturn(Expr value, boolean ref) -> !ref && value != null && scalar(value, scalarCvs, scalarMethods);
            // + also unions arrays; ?? and ?: pass an operand through.
            case Binary b -> (b.op() != Operator.ADD && !b.preservesValue())
                    || (scalar(b.left(), scalarCvs, scalarMethods) && scalar(b.right(), scalarCvs, scalarMethods));
            case Update u -> scalar(u.value(), scalarCvs, scalarMethods);
            case Assign a -> scalar(a.value(), scalarCvs, scalarMethods);
            case Choose c -> (scalar(c.yes(), scalarCvs, scalarMethods) || isIntGuardedValue(c.test(), c.yes()))
                    && scalar(c.no(), scalarCvs, scalarMethods);
            case Match m -> {
                if (m.defaultBody() != null && !scalar(m.defaultBody(), scalarCvs, scalarMethods)) yield false;
                for (MatchArm arm : m.arms()) {
                    if (!scalar(arm.body(), scalarCvs, scalarMethods)) yield false;
                }
                yield true;
            }
            case Nullsafe ns -> ns.isset() || scalar(ns.chain(), scalarCvs, scalarMethods);
            case ClassConstant(_, String name, Expr dyn) -> dyn == null && ("class".equals(name) || "#called".equals(name)
                    || "#scope".equals(name) || "#getclass".equals(name) || "#getparent".equals(name)
                    || "#parent".equals(name));
            case Call call -> scalarBuiltin(call) || scalarMethodCall(call, scalarMethods);
            case Yield _, This _, Property _, ArrayValue _, LoadTemp _, Dim _,
                 PassedArguments _, Closure _, Forward _, Eval _, DynamicAllocate _,
                 Allocate _, UpdatePlace _, ByReference _, Constant _, Include _, GlobalVar _, ListDim _,
                 AssignAction _, CoalesceAssign _, MatchError _, CallableConvert _, ThrowExpr _, ConstNew _,
                 StaticProperty _, QuietProperty _, Clone _, NamedProperty _ -> false;
        };
    }

    /** An expression whose runtime value needs neither retain nor release: every {@link #scalar} expression plus
     * frozen literal arrays from {@link B1LiteralBlob}. */
    static boolean uncounted(Expr e, Set<Integer> scalarCvs, Set<String> scalarMethods) {
        return switch (e) {
            case ArrayValue a -> B1LiteralBlob.useBlob(a);
            case StoreTemp(_, Expr value) -> uncounted(value, scalarCvs, scalarMethods);
            case Prepared(_, Expr result) -> uncounted(result, scalarCvs, scalarMethods);
            case Silence(Expr value) -> uncounted(value, scalarCvs, scalarMethods);
            case Assign a -> uncounted(a.value(), scalarCvs, scalarMethods);
            case CheckedReturn(Expr value, boolean ref) -> !ref && value != null && uncounted(value, scalarCvs, scalarMethods);
            case Choose c -> (uncounted(c.yes(), scalarCvs, scalarMethods) || isIntGuardedValue(c.test(), c.yes()))
                    && uncounted(c.no(), scalarCvs, scalarMethods);
            case Binary b when b.preservesValue() -> uncounted(b.left(), scalarCvs, scalarMethods)
                    && uncounted(b.right(), scalarCvs, scalarMethods);
            case Match m -> {
                if (m.defaultBody() != null && !uncounted(m.defaultBody(), scalarCvs, scalarMethods)) yield false;
                for (MatchArm arm : m.arms()) {
                    if (!uncounted(arm.body(), scalarCvs, scalarMethods)) yield false;
                }
                yield true;
            }
            case Nullsafe ns -> ns.isset() || uncounted(ns.chain(), scalarCvs, scalarMethods);
            default -> scalar(e, scalarCvs, scalarMethods);
        };
    }

    /**
     * Whether a call's sent values may be held by their send temporaries alone, so the call hands them all over
     * (B1Callable.takesOwned) and a pure leaf callee, which borrows its arguments (consumes=false), takes its frame
     * path: php-src's callee owns such an argument, and a write to the parameter releases it inside the call.
     * <ul>
     * <li>An owned send: a new object or array, a call's result, a value __get or offsetGet made.</li>
     * <li>A send that may be counted followed by something that is not inert (a later argument, a later item of an
     * array literal): an assignment, a call, a conversion or a diagnostic's handler could release the value's last
     * holder outside the send temporary, as in {@code f($x, $x = null)} or
     * {@code f($this->q, $this->clear() ? 1 : 2)}. php-src sends the value before it evaluates the rest.</li>
     * </ul>
     * Any other value stays held by a variable, $this, a constant or a literal while the pure leaf runs, which calls
     * no PHP code. defined holds the CVs definitely assigned here (reading another one may warn); null when unknown.
     */
    static boolean ownedCall(List<Argument> args, boolean plainThis, Set<Integer> arrayCvs, BitSet defined) {
        Sends sends = new Sends(plainThis, arrayCvs, defined);
        for (Argument arg : args) if (!sends.rooted(arg.value())) return true;
        return false;
    }

    /** One call's sends in evaluation order: counted is set once a value that may be counted has been sent. */
    private static final class Sends {
        final boolean plainThis;
        final Set<Integer> arrayCvs;
        final BitSet defined;
        boolean counted;

        Sends(boolean plainThis, Set<Integer> arrayCvs, BitSet defined) {
            this.plainThis = plainThis;
            this.arrayCvs = arrayCvs;
            this.defined = defined;
        }

        /** Whether e's value stays held by something other than its send temporary until the callee returns. */
        boolean rooted(Expr e) {
            if (counted) return inert(e);
            boolean rooted = switch (e) {
                case StoreTemp(_, Expr value) -> rooted(value);
                case Read _, QuietRead _, Literal _, This _, Constant _, ClassConstant _ -> true;
                // Its items stay held by what holds them, so releasing the new array earlier or later is not
                // observable. An item's key may be evaluated after its value: once a counted value is in, a key
                // must be a literal that converts without a diagnostic.
                case ArrayValue a -> B1LiteralBlob.useBlob(a) || items(a);
                // No __get (plainThis) or ArrayAccess (an array CV) can make the value.
                case Property(This _, _) -> plainThis;
                case Dim(Read(int id), _, _) -> arrayCvs.contains(id);
                // ?? and ?: evaluate their right operand only when the left one is not the result.
                case Binary b when b.preservesValue() -> {
                    if (!rooted(b.left())) yield false;
                    counted = false;
                    yield rooted(b.right());
                }
                // The test runs before either branch.
                case Choose c -> {
                    if (!rooted(c.yes())) yield false;
                    counted = false;
                    yield rooted(c.no());
                }
                default -> scalar(e);
            };
            counted = !uncounted(e, Set.of(), Set.of());
            return rooted;
        }

        private boolean items(ArrayValue a) {
            for (Item item : a.items()) {
                if (item.unpack()) return false;
                if (!rooted(item.value())) return false;
                Expr key = item.key();
                if (key == null) continue;
                if (counted ? !(key instanceof Literal(Object k) && (k instanceof String || k instanceof Long))
                        : !scalar(key)) return false;
            }
            return true;
        }

        /** Evaluating e writes nothing, runs no PHP code and raises no diagnostic. */
        private boolean inert(Expr e) {
            return switch (e) {
                case StoreTemp(_, Expr value) -> inert(value);
                case Literal _, This _, QuietRead _ -> true;
                case Read(int id) -> defined != null && defined.get(id);
                case ArrayValue a -> B1LiteralBlob.useBlob(a);
                default -> false;
            };
        }
    }

    /** The parameters whose CVs JvmLocal.leave does not release: the scalar, float and integer CVs. Each holds the
     * raw argument until its check passes, so a failing check has the frame release them (B1Frame.checkFast). */
    static BitSet unreleasedParams(B1Cfg cfg, Facts facts) {
        BitSet params = new BitSet();
        int count = cfg.function().params().size();
        for (int i = 0; i < count; i++) {
            if (facts.scalarCvs().contains(i) || facts.doubles().cvs().contains(i) || facts.longs().cvs().contains(i)
                    || cfg.longLocals().contains(i)) params.set(i);
        }
        return params;
    }

    /** A value the temporary storing it owns (a new reference: calls, allocations, conversions, built arrays). */
    static boolean owned(Expr e) {
        return switch (e) {
            case GlobalVar g -> g.name() == null;
            case Silence s -> owned(s.value());
            case ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, Nullsafe _, ThrowExpr _ -> false;
            case Call _, Allocate _, DynamicAllocate _, Eval _, Include _, Convert _, Assign _, Forward _,
                 PassedArguments _, Closure _, CallableConvert _, ArrayValue _, Clone _, ConstNew _ -> true;
            case Yield _, Literal _, Read _, This _, Property _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _,
                 Not _, BitNot _, Choose _, Update _, Cast _, CheckedReturn _, IncrementPlace _, Increment _, Binary _,
                 StoreTemp _, InstanceOf _, UpdatePlace _, ByReference _, Constant _, StaticProperty _,
                 QuietProperty _, ClassConstant _, NamedProperty _ -> false;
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
                 Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> false;
        };
    }

    /** Operands PHP fetches lazily (delayed oplines): CVs, $this, literals and property/dimension chains of them. */
    static boolean delayable(Expr e) { return pl.codeloom.php.ir.PhpIrLowerer.delayable(e); }

    /** Whether evaluating a node may leave an owned magic-handler temporary on {@code ctx.kept} (__get / offsetGet)
     * that the enclosing statement or operand must drain. {@code plainThis} is true for methods of a final class
     * with no parent, traits or __get, where direct $this->prop accesses cannot invoke __get. */
    static boolean mayKeep(Expr e, boolean plainThis) { return mayKeepExpr(e, true, plainThis, Set.of()); }
    static boolean mayKeep(Expr e, boolean plainThis, Set<Integer> arrayCvs) { return mayKeepExpr(e, true, plainThis, arrayCvs); }
    static boolean mayKeep(Action a, boolean plainThis) { return mayKeepAction(a, true, plainThis, Set.of()); }
    static boolean mayKeep(Action a, boolean plainThis, Set<Integer> arrayCvs) { return mayKeepAction(a, true, plainThis, arrayCvs); }
    static boolean mayKeepSend(Argument arg, boolean plainThis) { return mayKeepSend(arg, true, plainThis, Set.of()); }
    static boolean mayKeepSend(Argument arg, boolean plainThis, Set<Integer> arrayCvs) { return mayKeepSend(arg, true, plainThis, arrayCvs); }
    /** Whether evaluating an op may push onto {@code ctx.kept} anywhere inside it (requiring keptBase / unwindKept). */
    static boolean mayKeepAny(B1Cfg.Op op, boolean plainThis) { return mayKeepOp(op, false, plainThis, Set.of()); }
    static boolean mayKeepAny(B1Cfg.Op op, boolean plainThis, Set<Integer> arrayCvs) { return mayKeepOp(op, false, plainThis, arrayCvs); }
    static boolean mayKeep(B1Cfg cfg, boolean plainThis) { return mayKeep(cfg, plainThis, Set.of()); }
    static boolean mayKeep(B1Cfg cfg, boolean plainThis, Set<Integer> arrayCvs) {
        for (B1Cfg.Block block : cfg.blocks()) if (mayKeepAny(block.op(), plainThis, arrayCvs)) return true;
        return false;
    }
    private static boolean mayKeepOp(B1Cfg.Op op, boolean residual, boolean plainThis, Set<Integer> arrayCvs) {
        return switch (op) {
            case B1Cfg.Execute x -> mayKeepAction(x.action(), residual, plainThis, arrayCvs);
            case B1Cfg.TestBranch t -> mayKeepExpr(t.test().value(), residual, plainThis, arrayCvs);
            case B1Cfg.StartEach s -> mayKeepExpr(s.each().source().value(), residual, plainThis, arrayCvs);
            case B1Cfg.YieldPoint y -> mayKeepExpr(y.key(), residual, plainThis, arrayCvs) || mayKeepExpr(y.value(), residual, plainThis, arrayCvs);
            case B1Cfg.ResolveClass r -> mayKeepExpr(r.value(), residual, plainThis, arrayCvs);
            case B1Cfg.ResolveCall r -> mayKeepExpr(r.target().receiver(), residual, plainThis, arrayCvs)
                    || mayKeepExpr(r.target().dynamicName(), residual, plainThis, arrayCvs);
            case B1Cfg.SendCall s -> mayKeepSend(s.arg(), residual, plainThis, arrayCvs);
            case B1Cfg.InvokeCall i -> i.call().target().kind() == Dispatch.DYNAMIC
                    && mayKeepExpr(i.call().target().receiver(), residual, plainThis, arrayCvs);
            case B1Cfg.AddArrayItem a -> mayKeepExpr(a.item().key(), residual, plainThis, arrayCvs)
                    || mayKeepExpr(a.item().value(), residual, plainThis, arrayCvs);
            case B1Cfg.InitArray _, B1Cfg.Enter _, B1Cfg.Receive _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.NextEach _,
                 B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _ -> false;
        };
    }
    private static boolean mayKeepSend(Argument arg, boolean residual, boolean plainThis, Set<Integer> arrayCvs) {
        if (arg.bindVariable()) {
            if (arg.value() instanceof Read) return false;
            return mayKeepPlace(arg.value(), residual, plainThis, arrayCvs) || mayKeepExpr(arg.value(), residual, plainThis, arrayCvs);
        }
        return mayKeepExpr(arg.value(), residual, plainThis, arrayCvs);
    }
    private static boolean mayKeepAction(Action a, boolean residual, boolean plainThis, Set<Integer> arrayCvs) {
        return switch (a) {
            case Write(_, Expr value) -> mayKeepExpr(value, residual, plainThis, arrayCvs);
            case CoalesceDim _ -> true;
            case WriteDim(Expr root, List<Expr> keys, Expr value) ->
                    keys.size() > 1 || mayKeepPlace(root, residual, plainThis, arrayCvs)
                            || mayKeepExpr(value, residual, plainThis, arrayCvs) || anyMayKeep(keys, residual, plainThis, arrayCvs);
            case Unset(Expr root, Expr key) -> {
                if (key == null) yield switch (root) {
                    case Property(Expr recv, _) -> mayKeepExpr(recv, residual, plainThis, arrayCvs);
                    case NamedProperty(Expr recv, Expr name, _) ->
                            mayKeepExpr(recv, residual, plainThis, arrayCvs) || mayKeepExpr(name, residual, plainThis, arrayCvs);
                    case StaticProperty p -> mayKeepExpr(p.dynamicOwner(), residual, plainThis, arrayCvs)
                            || mayKeepExpr(p.dynamicName(), residual, plainThis, arrayCvs);
                    case Yield _, Literal _, Read _, This _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _,
                         IsSet _, Not _, BitNot _, ConstNew _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _,
                         Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Binary _, StoreTemp _, Allocate _,
                         Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _,
                         QuietProperty _, ClassConstant _, Clone _ -> mayKeepExpr(root, residual, plainThis, arrayCvs);
                };
                yield nestedUnset(root) || mayKeepPlace(root, residual, plainThis, arrayCvs) || mayKeepExpr(key, residual, plainThis, arrayCvs);
            }
            case Bind(_, Expr source) -> mayKeepPlace(source, residual, plainThis, arrayCvs);
            case BindRef(Expr target, Expr source) -> mayKeepPlace(target, residual, plainThis, arrayCvs)
                    || mayKeepPlace(source, residual, plainThis, arrayCvs) || mayKeepExpr(source, residual, plainThis, arrayCvs);
            case WriteStatic(StaticProperty sp, Expr value) -> mayKeepExpr(sp.dynamicOwner(), residual, plainThis, arrayCvs)
                    || mayKeepExpr(sp.dynamicName(), residual, plainThis, arrayCvs)
                    || mayKeepExpr(value, residual, plainThis, arrayCvs);
            case WriteGlobal(Expr name, Expr value, _) -> mayKeepExpr(name, residual, plainThis, arrayCvs) || mayKeepExpr(value, residual, plainThis, arrayCvs);
            case Global _ -> false;
            case StaticVar(_, Expr init) -> mayKeepExpr(init, residual, plainThis, arrayCvs);
            case WriteNamedProperty(Expr recv, Expr name, Expr value) ->
                    mayKeepExpr(recv, residual, plainThis, arrayCvs) || mayKeepExpr(name, residual, plainThis, arrayCvs)
                            || mayKeepExpr(value, residual, plainThis, arrayCvs);
            case WriteProperty(Expr recv, _, Expr value) ->
                    mayKeepExpr(recv, residual, plainThis, arrayCvs) || mayKeepExpr(value, residual, plainThis, arrayCvs);
            case Echo(Expr value) -> mayKeepExpr(value, residual, plainThis, arrayCvs);
            case Return(Expr value) -> mayKeepExpr(value, residual, plainThis, arrayCvs);
            case Raise(Expr value) -> mayKeepExpr(value, residual, plainThis, arrayCvs);
            case Evaluate(Expr value) -> mayKeepExpr(value, residual, plainThis, arrayCvs);
        };
    }
    private static boolean mayKeepExpr(Expr e, boolean residual, boolean plainThis, Set<Integer> arrayCvs) {
        return switch (e) {
            case null -> false;
            case Property(This _, _) when plainThis -> false;
            case QuietProperty(This _, _) when plainThis -> false;
            case IncrementPlace(Property(This _, _), _, _) when plainThis -> false;
            case UpdatePlace(Property(This _, _), List<Expr> keys, _, Expr value) when plainThis && keys.isEmpty() ->
                    mayKeepExpr(value, residual, plainThis, arrayCvs);
            case Dim(Read(int id), Expr key, _) when arrayCvs.contains(id) ->
                    mayKeepExpr(key, residual, plainThis, arrayCvs);
            case Property _, QuietProperty _, NamedProperty _, Dim _, UpdatePlace _, IncrementPlace _ -> true;
            case IsSet(Expr inner) -> switch (inner) {
                case QuietProperty(Expr recv, _) -> mayKeepExpr(recv, residual, plainThis, arrayCvs);
                case NamedProperty(Expr recv, Expr name, _) ->
                        mayKeepExpr(recv, residual, plainThis, arrayCvs) || mayKeepExpr(name, residual, plainThis, arrayCvs);
                case StaticProperty p -> mayKeepExpr(p.dynamicOwner(), residual, plainThis, arrayCvs)
                        || mayKeepExpr(p.dynamicName(), residual, plainThis, arrayCvs);
                case Dim(Expr base, Expr key, boolean quiet) when quiet ->
                        mayKeepExpr(base, residual, plainThis, arrayCvs) || mayKeepExpr(key, residual, plainThis, arrayCvs);
                case Dim _, Property _, Yield _, Literal _, Read _, This _, ArrayValue _, Prepared _, LoadTemp _,
                     QuietRead _, IsSet _, Not _, BitNot _, ConstNew _, Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _,
                     IncrementPlace _, Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Binary _,
                     StoreTemp _, Allocate _, Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _,
                     Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, ClassConstant _, Clone _ -> mayKeepExpr(inner, residual, plainThis, arrayCvs);
            };
            case ByReference(Expr source) -> source instanceof StoreTemp || mayKeepPlace(source, residual, plainThis, arrayCvs);
            case StoreTemp(_, Expr value) -> {
                if (!residual) yield mayKeepExpr(value, false, plainThis, arrayCvs);
                // truth() bypasses StoreTemp for type-test intrinsics (is_array($a[$k]), ...), evaluating the arg directly.
                yield value instanceof Call call && typeTest(call) != null
                        && mayKeepExpr(call.args().getFirst().value(), true, plainThis, arrayCvs);
            }
            case Call call -> {
                if (intrinsicCall(call)) {
                    int[] spec = INTRINSICS.get(lower(call.target().name()));
                    List<Argument> args = call.args();
                    for (int i = 0; i < args.size(); i++) {
                        Expr val = args.get(i).value();
                        if (i == 0 && spec[1] == 1 ? mayKeepPlace(val, residual, plainThis, arrayCvs)
                                : mayKeepExpr(val, residual, plainThis, arrayCvs)) yield true;
                    }
                    yield false;
                }
                if (mayKeepExpr(call.target().receiver(), residual, plainThis, arrayCvs)
                        || mayKeepExpr(call.target().dynamicName(), residual, plainThis, arrayCvs)) yield true;
                if (!residual) {
                    for (Argument arg : call.args()) if (mayKeepSend(arg, false, plainThis, arrayCvs)) yield true;
                }
                yield false;
            }
            case Prepared(List<StoreTemp> ops, Expr result) ->
                    mayKeepExpr(result, residual, plainThis, arrayCvs) || (!residual && anyMayKeepTemps(ops, plainThis, arrayCvs));
            case ArrayValue(List<Item> items) -> {
                for (Item item : items) {
                    if (mayKeepExpr(item.key(), residual, plainThis, arrayCvs) || mayKeepExpr(item.value(), residual, plainThis, arrayCvs)) yield true;
                }
                yield false;
            }
            case Not(Expr v) -> mayKeepExpr(v, residual, plainThis, arrayCvs);
            case Cast(Expr v, _) -> mayKeepExpr(v, residual, plainThis, arrayCvs);
            case CheckedReturn(Expr v, _) -> mayKeepExpr(v, residual, plainThis, arrayCvs);
            case Convert(Expr v, _) -> mayKeepExpr(v, residual, plainThis, arrayCvs);
            case Clone(Expr v) -> mayKeepExpr(v, residual, plainThis, arrayCvs);
            case DynamicAllocate(Expr name, _) -> mayKeepExpr(name, residual, plainThis, arrayCvs);
            case Eval(Expr code, _) -> mayKeepExpr(code, residual, plainThis, arrayCvs);
            case Include(Expr path, _, _) -> mayKeepExpr(path, residual, plainThis, arrayCvs);
            case GlobalVar(Expr name, _, _) -> mayKeepExpr(name, residual, plainThis, arrayCvs);
            case Silence _ -> true;
            case ListDim _ -> true;
            case AssignAction(Action w) -> mayKeepAction(w, residual, plainThis, arrayCvs);
            case CoalesceAssign(List<StoreTemp> ops, Expr q, Action w) ->
                    (!residual && anyMayKeepTemps(ops, plainThis, arrayCvs))
                            || mayKeepExpr(q, residual, plainThis, arrayCvs)
                            || mayKeepAction(w, residual, plainThis, arrayCvs);
            case Match m -> {
                if (!residual && mayKeepExpr(m.subject(), false, plainThis, arrayCvs)) yield true;
                for (MatchArm arm : m.arms()) {
                    if (anyMayKeep(arm.conditions(), residual, plainThis, arrayCvs)
                            || mayKeepExpr(arm.body(), residual, plainThis, arrayCvs)) yield true;
                }
                yield mayKeepExpr(m.defaultBody(), residual, plainThis, arrayCvs);
            }
            case MatchError m -> mayKeepExpr(m.subject(), residual, plainThis, arrayCvs);
            case CallableConvert cc -> mayKeepExpr(cc.target().receiver(), residual, plainThis, arrayCvs)
                    || mayKeepExpr(cc.target().dynamicName(), residual, plainThis, arrayCvs);
            case Nullsafe ns -> (!residual && mayKeepExpr(ns.object(), false, plainThis, arrayCvs))
                    || mayKeepExpr(ns.chain(), residual, plainThis, arrayCvs);
            case ThrowExpr t -> mayKeepExpr(t.value(), residual, plainThis, arrayCvs);
            case BitNot n -> mayKeepExpr(n.value(), residual, plainThis, arrayCvs);
            case ConstNew cn -> {
                for (ConstArg arg : cn.args()) if (mayKeepExpr(arg.value(), residual, plainThis, arrayCvs)) yield true;
                yield false;
            }
            case StaticProperty p -> mayKeepExpr(p.dynamicOwner(), residual, plainThis, arrayCvs)
                    || mayKeepExpr(p.dynamicName(), residual, plainThis, arrayCvs);
            case Assign(_, Expr v) -> mayKeepExpr(v, residual, plainThis, arrayCvs);
            case Update(_, Binary v) -> mayKeepExpr(v, residual, plainThis, arrayCvs);
            case Choose(Expr t, Expr y, Expr n) ->
                    mayKeepExpr(t, residual, plainThis, arrayCvs) || mayKeepExpr(y, residual, plainThis, arrayCvs)
                            || mayKeepExpr(n, residual, plainThis, arrayCvs);
            case Binary(Operator op, Expr l, Expr r) -> op == Operator.ADD || mayKeepExpr(l, residual, plainThis, arrayCvs) || mayKeepExpr(r, residual, plainThis, arrayCvs);
            case InstanceOf(Expr v, _, Expr d) ->
                    mayKeepExpr(v, residual, plainThis, arrayCvs) || mayKeepExpr(d, residual, plainThis, arrayCvs);
            case ClassConstant(Expr cls, _, Expr d) ->
                    mayKeepExpr(cls, residual, plainThis, arrayCvs) || mayKeepExpr(d, residual, plainThis, arrayCvs);
            case Forward(Expr fn, Expr args, Expr off, Expr len) ->
                    mayKeepExpr(fn, residual, plainThis, arrayCvs) || mayKeepExpr(args, residual, plainThis, arrayCvs)
                            || mayKeepExpr(off, residual, plainThis, arrayCvs) || mayKeepExpr(len, residual, plainThis, arrayCvs);
            case Yield(Expr k, Expr v, _) -> mayKeepExpr(k, residual, plainThis, arrayCvs) || mayKeepExpr(v, residual, plainThis, arrayCvs);
            case Literal _, Read _, QuietRead _, This _, LoadTemp _, PassedArguments _, Constant _,
                 Allocate _, Closure _, Increment _ -> false;
        };
    }
    private static boolean mayKeepPlace(Expr root, boolean residual, boolean plainThis, Set<Integer> arrayCvs) {
        return switch (root) {
            case null -> false;
            case Read _ -> false;
            case StaticProperty p -> mayKeepExpr(p.dynamicOwner(), residual, plainThis, arrayCvs)
                    || mayKeepExpr(p.dynamicName(), residual, plainThis, arrayCvs);
            case Prepared(List<StoreTemp> ops, Expr result) ->
                    mayKeepPlace(result, residual, plainThis, arrayCvs) || (!residual && anyMayKeepTemps(ops, plainThis, arrayCvs));
            case StoreTemp(_, Expr value) -> mayKeepPlace(value, residual, plainThis, arrayCvs);
            case Property _, NamedProperty _, Dim _ -> true;
            case Yield _, Literal _, This _, ArrayValue _, LoadTemp _, QuietRead _, IsSet _, Not _, BitNot _, ConstNew _, Choose _, Update _,
                 Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _, Forward _, Eval _,
                 DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _,
                 Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, QuietProperty _, ClassConstant _, Clone _ ->
                    mayKeepExpr(root, residual, plainThis, arrayCvs);
        };
    }
    private static boolean nestedUnset(Expr root) {
        return switch (root) {
            case Prepared p -> nestedUnset(p.result());
            case StoreTemp t -> nestedUnset(t.value());
            case Dim _ -> true;
            case Yield _, Literal _, Read _, This _, Property _, ArrayValue _, LoadTemp _, QuietRead _, IsSet _, Not _, BitNot _, ConstNew _,
                 Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _,
                 Forward _, Eval _, DynamicAllocate _, Binary _, Allocate _, Call _, Assign _, InstanceOf _,
                 UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, StaticProperty _, QuietProperty _,
                 ClassConstant _, Clone _, NamedProperty _ -> false;
        };
    }
    private static boolean anyMayKeep(List<Expr> list, boolean residual, boolean plainThis, Set<Integer> arrayCvs) {
        for (Expr e : list) if (mayKeepExpr(e, residual, plainThis, arrayCvs)) return true;
        return false;
    }
    private static boolean anyMayKeepTemps(List<StoreTemp> ops, boolean plainThis, Set<Integer> arrayCvs) {
        for (StoreTemp op : ops) if (mayKeepExpr(op, false, plainThis, arrayCvs)) return true;
        return false;
    }

    /** Global builtins called by name bind statically (PHP forbids redeclaring them): name -> arity, by-ref first. */
    static final Map<String,int[]> INTRINSICS = Map.ofEntries(
            Map.entry("is_array",new int[]{1,0}), Map.entry("is_string",new int[]{1,0}), Map.entry("is_int",new int[]{1,0}),
            Map.entry("is_null",new int[]{1,0}), Map.entry("is_object",new int[]{1,0}), Map.entry("count",new int[]{1,0}),
            Map.entry("sizeof",new int[]{1,0}), Map.entry("strlen",new int[]{1,0}), Map.entry("trim",new int[]{1,0}),
            Map.entry("ucfirst",new int[]{1,0}), Map.entry("current",new int[]{1,0}), Map.entry("key",new int[]{1,0}),
            Map.entry("get_object_vars",new int[]{1,0}), Map.entry("array_key_exists",new int[]{2,0}),
            Map.entry("str_replace",new int[]{3,0}), Map.entry("sqrt",new int[]{1,0}), Map.entry("next",new int[]{1,1}), Map.entry("reset",new int[]{1,1}),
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
        if (call.usesCollector()) return false;
        Target t = call.target();
        if (t.kind() != Dispatch.FUNCTION) return false;
        String name = lower(t.name());
        Integer arity = FRAMELESS.get(name.startsWith("\\") ? name.substring(1) : name);
        return arity != null && call.args().size() <= arity;
    }

    /** A global builtin called by name without collector (PHP forbids redeclaring global builtins). */
    static pl.codeloom.php.b1.runtime.B1Callable staticGlobalBuiltin(Call call) {
        if (call.usesCollector()) return null;
        Target t = call.target();
        if (t.kind() != Dispatch.FUNCTION || t.receiver() != null || t.dynamicName() != null || t.name() == null) return null;
        String name = t.name();
        if (name.indexOf('\\') >= 0) return null;
        return pl.codeloom.php.b1.runtime.B1BuiltinRegistry.builtin(lower(name));
    }

    /** A global builtin call bound statically (INTRINSICS). */
    static boolean intrinsicCall(Call call) {
        if (call.usesCollector()) return false;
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
        if (call.usesCollector() || call.target().kind() != Dispatch.FUNCTION || call.args().size() != 1) return null;
        String name = lower(call.target().name());
        return switch (name) { case "is_array", "is_string", "is_int", "is_null", "is_object" -> name; default -> null; };
    }

    // ---------------------------------------------------------------- CV and temporary facts

    /** What the slot strategies know about a function: the temporaries that can hold counted values,
     * the temporaries actually used by any read/release, the CVs that can hold a binding (B1Ref), the CVs written
     * by single-key WriteDim or direct-CV array intrinsics (unboxed in JVM_LOCAL, boxed in FRAME), the CVs that
     * only ever hold uncounted scalars, the CVs that only ever hold B1Arrays (or UNDEF), per block the CVs
     * definitely assigned on entry, and the float/int CVs. */
    record Facts(Set<Integer> counted, Set<Integer> frozenTemps, Set<Integer> usedTemps, Set<Integer> loadedTemps, Set<Integer> boxable,
                 Set<Integer> dimWritten, Set<Integer> scalarCvs, Set<Integer> arrayCvs, BitSet[] defined, BitSet[] mayBeAssigned,
                 BitSet[] liveOut, Set<String> scalarMethods, Doubles doubles, Longs longs) {
        /** Bodies without static facts (generators, file bodies, eval/extract, fiber bodies). */
        static final Facts NONE = new Facts(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(),
                null, null, null, Set.of(), Doubles.NONE, Longs.NONE);
    }

    static Facts facts(B1Cfg cfg) { return facts(cfg, Set.of()); }

    static Facts facts(B1Cfg cfg, Set<String> scalarMethods) {
        Set<String> methods = scalarMethods == null || scalarMethods.isEmpty() ? Set.of() : scalarMethods;
        Uses uses = uses(cfg.function());
        BitSet[] defined = definedCvs(cfg);
        BitSet[] mayBeAssigned = mayBeAssignedCvs(cfg);
        BitSet[] liveOut = liveOutCvs(cfg);
        Set<Integer> scalarCvs = scalarCvs(cfg, uses, methods);
        Set<Integer> arrayCvs = arrayCvs(cfg, uses);
        RefinedTemps refined = refineTemps(cfg.function(), uses, scalarCvs, methods);
        Doubles doubles = doubleCvs(cfg, uses, defined);
        Longs longs = longCvs(cfg, uses, defined, doubles.cvs());
        return new Facts(refined.counted, refined.frozenTemps, refined.usedTemps, Set.copyOf(uses.loaded), uses.boxable,
                Set.copyOf(uses.dimWritten), scalarCvs, arrayCvs, defined, mayBeAssigned, liveOut, methods, doubles, longs);
    }

    private record RefinedTemps(Set<Integer> counted, Set<Integer> frozenTemps, Set<Integer> usedTemps) {}

    /** Recomputes counted and used temporaries after scalarCvs and scalarMethods are known so scalar/frozen-literal
     * VALUE, SEND and static RECEIVER temporaries skip retain, releaseOwned and unwindOwned. */
    private static RefinedTemps refineTemps(IrFunction f, Uses uses, Set<Integer> scalarCvs, Set<String> scalarMethods) {
        Set<Integer> counted = new HashSet<>();
        Set<Integer> needsRc = new HashSet<>();
        Set<Integer> usedTemps = new HashSet<>(uses.loaded);
        for (int i = 0; i < f.temps().size(); i++) {
            if (f.temps().get(i) == TempKind.CONSTRUCTION) {
                counted.add(i);
                needsRc.add(i);
                usedTemps.add(i);
            }
        }
        walk(f.body(), new Visitor() {
            @Override public boolean statement(Statement s) {
                if (s instanceof Each e) {
                    counted.add(e.iterator());
                    needsRc.add(e.iterator());
                    usedTemps.add(e.iterator());
                }
                return true;
            }
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case StoreTemp t -> {
                        if (t.value() instanceof Match || t.value() instanceof Nullsafe) usedTemps.add(t.id());
                        if (!scalar(t.value(), scalarCvs, scalarMethods)) counted.add(t.id());
                        if (!uncounted(t.value(), scalarCvs, scalarMethods)) {
                            needsRc.add(t.id());
                            usedTemps.add(t.id());
                        }
                    }
                    case Match m -> {
                        if (m.subject() instanceof StoreTemp st) {
                            usedTemps.add(st.id());
                            if (!scalar(st.value(), scalarCvs, scalarMethods)) counted.add(st.id());
                            if (!uncounted(st.value(), scalarCvs, scalarMethods)) needsRc.add(st.id());
                        }
                    }
                    case Nullsafe ns -> {
                        usedTemps.add(ns.object().id());
                        if (!scalar(ns.object().value(), scalarCvs, scalarMethods)) counted.add(ns.object().id());
                        if (!uncounted(ns.object().value(), scalarCvs, scalarMethods)) needsRc.add(ns.object().id());
                    }
                    case Call call -> {
                        if (!intrinsicCall(call) && call.target().kind() == Dispatch.CONSTRUCTOR
                                && call.target().receiver() instanceof StoreTemp st) {
                            usedTemps.add(st.id());
                            counted.add(st.id());
                            needsRc.add(st.id());
                        }
                    }
                    default -> {}
                }
                return true;
            }
            @Override public boolean argument(Argument a) {
                if (uses.intrinsicArgs.contains(a)) return true;
                usedTemps.add(a.slot());
                boolean byRefCapable = a.bindVariable() && !uses.staticByValueArgs.contains(a);
                if (byRefCapable || !scalar(a.value(), scalarCvs, scalarMethods)) counted.add(a.slot());
                if (byRefCapable || !uncounted(a.value(), scalarCvs, scalarMethods)) needsRc.add(a.slot());
                return true;
            }
        });
        Set<Integer> frozenTemps = new HashSet<>(counted);
        frozenTemps.removeAll(needsRc);
        return new RefinedTemps(counted, frozenTemps.isEmpty() ? Set.of() : Set.copyOf(frozenTemps), usedTemps);
    }

    static final class Uses implements Visitor {
        final Set<Integer> counted = new HashSet<>(), usedTemps = new HashSet<>(), boxable = new HashSet<>(),
                addressed = new HashSet<>(), dimWritten = new HashSet<>(), eachOrCatch = new HashSet<>(),
                unsetCvs = new HashSet<>(), incremented = new HashSet<>();
        final Set<Integer> loaded = new HashSet<>();
        final Map<Integer, List<Expr>> writes = new HashMap<>();
        final Set<Argument> intrinsicArgs = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        final Set<Argument> intrinsicRefArgs = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        final Set<Argument> intrinsicDirectCvArgs = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        final Set<Argument> staticByValueArgs = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        private void write(int id, Expr value) { writes.computeIfAbsent(id, k -> new ArrayList<>()).add(value); }

        @Override public boolean statement(Statement s) {
            switch (s) {
                case Each e -> {
                    counted.add(e.iterator());
                    usedTemps.add(e.iterator());
                    addressed.add(e.value());
                    eachOrCatch.add(e.value());
                    if (e.key() >= 0) { addressed.add(e.key()); eachOrCatch.add(e.key()); }
                    if (e.source().value() instanceof ByReference) boxable.add(e.value());
                }
                case TryCatch t -> { addressed.add(t.variable()); eachOrCatch.add(t.variable()); }
                case Branch _, Loop _, Jump _, Mark _, LoopExit _, Finally _, ClassDeclaration _, FunctionDeclaration _, Region _ -> {}
            }
            return true;
        }
        @Override public boolean action(Action a) {
            switch (a) {
                case Write w -> write(w.local(), w.value());
                case Bind b -> { boxable.add(b.local()); placeRoot(b.place(), boxable); }
                case BindRef b -> { placeRoot(b.target(), boxable); placeRoot(b.source(), boxable); }
                case Global g -> boxable.add(g.local());
                case StaticVar s -> boxable.add(s.local());
                case CoalesceDim d -> { boxable.add(d.local()); addressed.add(d.local()); }
                case Unset u -> {
                    if (u.key() != null) placeRoot(u.root(), boxable);
                    if (u.root() instanceof Read(int id)) {
                        addressed.add(id);
                        if (u.key() == null) unsetCvs.add(id);
                    }
                }
                case WriteDim d -> {
                    if (d.keys().size() == 1 && d.root() instanceof Read(int id)) dimWritten.add(id);
                    else placeRoot(d.root(), boxable);
                }
                case WriteStatic _, WriteGlobal _, WriteNamedProperty _, WriteProperty _, Echo _, Return _, Raise _, Evaluate _ -> {}
            }
            return true;
        }
        @Override public boolean expr(Expr e) {
            switch (e) {
                case StoreTemp t -> {
                    if (t.value() instanceof Match || t.value() instanceof Nullsafe) {
                        loaded.add(t.id());
                        usedTemps.add(t.id());
                    }
                    if (!scalar(t.value())) { counted.add(t.id()); usedTemps.add(t.id()); }
                }
                case Assign a -> write(a.local(), a.value());
                case Update u -> write(u.local(), u.value());
                case LoadTemp t -> { loaded.add(t.id()); usedTemps.add(t.id()); }
                case QuietRead r -> addressed.add(r.local());
                case Increment i -> { addressed.add(i.local()); incremented.add(i.local()); }
                case IncrementPlace p -> placeRoot(p.place(), boxable);
                case UpdatePlace u -> placeRoot(u.root(), boxable);
                case ByReference r -> placeRoot(r.place(), boxable);
                case Closure c -> { for (Capture capture : c.captures()) if (capture.byRef()) boxable.add(capture.outer()); }
                case Call call -> {
                    if (intrinsicCall(call)) {
                        String iname = lower(call.target().name());
                        int[] spec = INTRINSICS.get(iname);
                        List<Argument> args = call.args();
                        for (int i = 0; i < args.size(); i++) {
                            intrinsicArgs.add(args.get(i));
                            if (i == 0 && spec[1] == 1) {
                                if ((iname.equals("array_unshift") || iname.equals("array_pop"))
                                        && args.get(i).value() instanceof Read) intrinsicDirectCvArgs.add(args.get(i));
                                else intrinsicRefArgs.add(args.get(i));
                            }
                        }
                    } else {
                        var builtin = staticGlobalBuiltin(call);
                        if (builtin != null) {
                            List<Argument> args = call.args();
                            for (int i = 0; i < args.size(); i++) {
                                Argument a = args.get(i);
                                if (a.bindVariable() && !a.unpack() && a.name() == null && !builtin.byRef(i)) {
                                    staticByValueArgs.add(a);
                                }
                            }
                        } else if (call.target().kind() == Dispatch.CONSTRUCTOR && call.target().receiver() instanceof StoreTemp st) {
                            usedTemps.add(st.id());
                        }
                    }
                }
                case AssignAction(Action w) -> {
                    if (w instanceof WriteDim d) placeRoot(d.root(), boxable);
                    else if (w instanceof BindRef b) { placeRoot(b.target(), boxable); placeRoot(b.source(), boxable); }
                }
                case CoalesceAssign(_, _, Action w) -> {
                    if (w instanceof WriteDim d) placeRoot(d.root(), boxable);
                }
                case Match m -> {
                    if (m.subject() instanceof StoreTemp st) {
                        usedTemps.add(st.id());
                        loaded.add(st.id());
                        if (!scalar(st.value())) counted.add(st.id());
                    }
                }
                case Nullsafe ns -> {
                    usedTemps.add(ns.object().id());
                    loaded.add(ns.object().id());
                    if (!scalar(ns.object().value())) counted.add(ns.object().id());
                }
                case Yield _, Literal _, Read _, This _, Property _, ArrayValue _, Prepared _, Dim _, IsSet _, Not _,
                     Choose _, Cast _, CheckedReturn _, PassedArguments _, Forward _, Eval _, DynamicAllocate _,
                     Binary _, Allocate _, InstanceOf _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, MatchError _, CallableConvert _, ThrowExpr _, BitNot _, ConstNew _, StaticProperty _,
                     QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> {}
            }
            return true;
        }
        @Override public boolean argument(Argument a) {
            if (intrinsicArgs.contains(a)) {
                if (intrinsicDirectCvArgs.contains(a)) dimWritten.add(((Read) a.value()).local());
                else if (intrinsicRefArgs.contains(a)) placeRoot(a.value(), boxable);
                return true;
            }
            usedTemps.add(a.slot());
            if (staticByValueArgs.contains(a)) {
                if (!scalar(a.value())) counted.add(a.slot());
                return true;
            }
            if (a.bindVariable() || !scalar(a.value())) counted.add(a.slot());
            if (a.bindVariable()) placeRoot(a.value(), boxable);
            return true;
        }
    }

    static Uses uses(IrFunction f) {
        Uses uses = new Uses();
        for (int i = 0; i < f.temps().size(); i++) if (f.temps().get(i) != TempKind.VALUE) { uses.counted.add(i); uses.usedTemps.add(i); }
        for (int i = 0; i < f.params().size(); i++) if (f.params().get(i).byRef()) uses.boxable.add(i);
        for (Capture capture : f.captures()) if (capture.byRef()) uses.boxable.add(capture.inner());
        // B1CfgLowerer introduces a hidden #receiver local for WriteDim(This, ...) in the CFG blocks without rewriting f.body().
        for (int i = 0; i < f.locals().size(); i++) if ("#receiver".equals(f.locals().get(i))) uses.boxable.add(i);
        walk(f.body(), uses);
        return uses;
    }

    /** Non-boxable CVs that only ever hold uncounted scalars (or UNDEF). */
    private static Set<Integer> scalarCvs(B1Cfg cfg, Uses uses, Set<String> scalarMethods) {
        IrFunction f = cfg.function();
        Set<Integer> candidates = new HashSet<>();
        for (int i = 0; i < f.locals().size(); i++) candidates.add(i);
        candidates.removeAll(uses.boxable);
        candidates.removeAll(uses.dimWritten);
        candidates.removeAll(uses.eachOrCatch);
        for (Capture capture : f.captures()) candidates.remove(capture.inner());
        for (int i = 0; i < f.params().size(); i++) {
            Param p = f.params().get(i);
            if (p.variadic() || !scalarType(p.type()) || (p.defaultValue() != null && !scalar(p.defaultValue())))
                candidates.remove(i);
        }
        while (true) {
            Set<Integer> current = Set.copyOf(candidates);
            boolean changed = candidates.removeIf(id -> {
                List<Expr> ws = uses.writes.get(id);
                return ws != null && !ws.stream().allMatch(e -> scalar(e, current, scalarMethods));
            });
            if (!changed) return current;
        }
    }

    /** Non-boxable CVs that only ever hold B1Arrays (or UNDEF): Dim/WriteDim on them cannot invoke ArrayAccess. */
    private static Set<Integer> arrayCvs(B1Cfg cfg, Uses uses) {
        IrFunction f = cfg.function();
        Set<Integer> candidates = new HashSet<>();
        for (int i = 0; i < f.locals().size(); i++) candidates.add(i);
        candidates.removeAll(uses.boxable);
        candidates.removeAll(uses.eachOrCatch);
        candidates.removeAll(uses.addressed);
        for (Capture capture : f.captures()) candidates.remove(capture.inner());
        for (int i = 0; i < f.params().size(); i++) {
            Param p = f.params().get(i);
            if (!p.variadic() && !"array".equals(p.type())) candidates.remove(i);
            else if (p.defaultValue() != null && !(p.defaultValue() instanceof ArrayValue)) candidates.remove(i);
        }
        while (true) {
            Set<Integer> current = Set.copyOf(candidates);
            boolean changed = candidates.removeIf(id -> {
                List<Expr> ws = uses.writes.get(id);
                if (ws == null) return id >= f.params().size() && !uses.dimWritten.contains(id);
                return !ws.stream().allMatch(e -> arrayExpr(e, current));
            });
            if (!changed) return current;
        }
    }
    private static boolean arrayExpr(Expr e, Set<Integer> arrayCvs) {
        return switch (e) {
            case ArrayValue _ -> true;
            case Read(int id) -> arrayCvs.contains(id);
            case StoreTemp(_, Expr v) -> arrayExpr(v, arrayCvs);
            case Assign(int id, _) -> arrayCvs.contains(id);
            case Call call -> call.target().kind() == Dispatch.FUNCTION && call.target().receiver() == null && switch (lower(call.target().name())) {
                case "array_fill", "array_values", "array_keys", "array_merge", "array_slice", "get_object_vars" -> true;
                default -> false;
            };
            default -> false;
        };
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
                 Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> {}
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
                    for (Capture capture : f.captures()) if (!capture.implicit()) out.set(capture.inner());
                }
                case B1Cfg.Execute(_, Action action) -> assigned(action, out, kept);
                case B1Cfg.Catch(_, int local) -> out.set(local);
                case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveClass _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                     B1Cfg.InitArray _, B1Cfg.AddArrayItem _,
                     B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.TestBranch _, B1Cfg.StartEach _, B1Cfg.NextEach _,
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
                case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveClass _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                     B1Cfg.InitArray _, B1Cfg.AddArrayItem _,
                     B1Cfg.Enter _, B1Cfg.Execute _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.StartEach _,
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
            case Evaluate _, Unset _, CoalesceDim _, WriteDim _, Bind _, BindRef _, WriteStatic _, WriteGlobal _, Global _, StaticVar _,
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

    /** Forward may-analysis: per block, the CVs that may already hold a non-UNDEF value on entry. Any CV absent from
     * {@code mayBeAssigned[b]} is guaranteed UNDEF on entry to block {@code b}, so its first write skips releasing UNDEF. */
    static BitSet[] mayBeAssignedCvs(B1Cfg cfg) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        int n = blocks.size(), cvs = cfg.function().locals().size();
        for (B1Cfg.Block block : blocks) {
            if (block.op() instanceof B1Cfg.Suspend || block.op() instanceof B1Cfg.Resume || block.op() instanceof B1Cfg.Cancel) {
                return null;
            }
        }
        BitSet[] in = new BitSet[n];
        for (int i = 0; i < n; i++) in[i] = new BitSet(cvs);
        BitSet[] gen = new BitSet[n];
        for (int i = 0; i < n; i++) {
            gen[i] = new BitSet(cvs);
            B1Cfg.Op op = blocks.get(i).op();
            if (op instanceof B1Cfg.Enter) {
                IrFunction f = cfg.function();
                for (int p = 0; p < f.params().size(); p++) gen[i].set(p);
                for (Capture capture : f.captures()) gen[i].set(capture.inner());
            } else {
                for (int cv : cvAnyWrites(op)) gen[i].set(cv);
            }
        }
        ArrayDeque<Integer> work = new ArrayDeque<>();
        boolean[] queued = new boolean[n];
        for (int i = 0; i < n; i++) work.add(i);
        Arrays.fill(queued, true);
        while (!work.isEmpty()) {
            int id = work.poll();
            queued[id] = false;
            B1Cfg.Block block = blocks.get(id);
            BitSet out = (BitSet) in[id].clone();
            out.or(gen[id]);
            if (block.normal() >= 0) flowMay(in, block.normal(), out, work, queued);
            if (block.exceptional() >= 0) flowMay(in, block.exceptional(), out, work, queued);
            if (block.op() instanceof B1Cfg.TestBranch(_, int no)) flowMay(in, no, out, work, queued);
            else if (block.op() instanceof B1Cfg.NextEach(_, int end)) flowMay(in, end, in[id], work, queued);
        }
        return in;
    }

    private static void flowMay(BitSet[] in, int target, BitSet state, ArrayDeque<Integer> work, boolean[] queued) {
        BitSet prev = in[target];
        BitSet next = (BitSet) prev.clone();
        next.or(state);
        if (next.equals(prev)) return;
        in[target] = next;
        if (!queued[target]) { queued[target] = true; work.add(target); }
    }

    /** Whether evaluating {@code expr} may write CV {@code targetCv} as a side effect. */
    static boolean writesCv(Expr expr, int targetCv) {
        boolean[] found = {false};
        walk(expr, new Visitor() {
            @Override public boolean action(Action a) {
                switch (a) {
                    case Write(int cv, _) -> { if (cv == targetCv) found[0] = true; }
                    case Bind(int cv, Expr src) -> { if (cv == targetCv || writesPlace(src, targetCv)) found[0] = true; }
                    case BindRef(Expr target, Expr source) -> { if (writesPlace(target, targetCv) || writesPlace(source, targetCv)) found[0] = true; }
                    case Global(int cv) -> { if (cv == targetCv) found[0] = true; }
                    case StaticVar(int cv, _) -> { if (cv == targetCv) found[0] = true; }
                    case CoalesceDim(int cv, _, _) -> { if (cv == targetCv) found[0] = true; }
                    case Unset(Expr root, _) -> { if (writesPlace(root, targetCv)) found[0] = true; }
                    case WriteDim(Expr root, _, _) -> { if (writesPlace(root, targetCv)) found[0] = true; }
                    default -> {}
                }
                return !found[0];
            }
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case Assign(int cv, _) -> { if (cv == targetCv) found[0] = true; }
                    case Update(int cv, _) -> { if (cv == targetCv) found[0] = true; }
                    case Increment(int cv, _, _) -> { if (cv == targetCv) found[0] = true; }
                    case IncrementPlace(Expr root, _, _) -> { if (writesPlace(root, targetCv)) found[0] = true; }
                    case UpdatePlace(Expr root, _, _, _) -> { if (writesPlace(root, targetCv)) found[0] = true; }
                    case ByReference(Expr place) -> { if (writesPlace(place, targetCv)) found[0] = true; }
                    case Call call -> {
                        if (intrinsicCall(call)) {
                            int[] spec = INTRINSICS.get(lower(call.target().name()));
                            if (spec[1] == 1 && !call.args().isEmpty() && writesPlace(call.args().getFirst().value(), targetCv)) {
                                found[0] = true;
                            }
                        }
                    }
                    default -> {}
                }
                return !found[0];
            }
            @Override public boolean argument(Argument a) {
                if (a.bindVariable() && writesPlace(a.value(), targetCv)) found[0] = true;
                return !found[0];
            }
        });
        return found[0];
    }

    private static boolean writesPlace(Expr e, int targetCv) {
        Set<Integer> roots = new HashSet<>();
        placeRoot(e, roots);
        return roots.contains(targetCv);
    }

    /** Conservative set of all CVs an operation may write (including by-ref arguments and mutating intrinsics). */
    private static Set<Integer> cvAnyWrites(B1Cfg.Op op) {
        Set<Integer> written = cvWrites(op);
        Visitor extra = new Visitor() {
            @Override public boolean action(Action a) {
                if (a instanceof BindRef(Expr target, Expr source)) {
                    placeRoot(target, written);
                    placeRoot(source, written);
                }
                return true;
            }
            @Override public boolean expr(Expr e) {
                if (e instanceof ByReference(Expr place)) placeRoot(place, written);
                else if (e instanceof Call call && intrinsicCall(call)) {
                    int[] spec = INTRINSICS.get(lower(call.target().name()));
                    if (spec[1] == 1 && !call.args().isEmpty()) placeRoot(call.args().getFirst().value(), written);
                }
                return true;
            }
            @Override public boolean argument(Argument a) {
                if (a.bindVariable()) placeRoot(a.value(), written);
                return true;
            }
        };
        switch (op) {
            case B1Cfg.Execute x -> walk(x.action(), extra);
            case B1Cfg.TestBranch t -> walk(t.test().value(), extra);
            case B1Cfg.StartEach s -> walk(s.each().source().value(), extra);
            default -> {}
        }
        return written;
    }

    /** Backward liveness: per block, the CVs that may be read on any normal or exceptional path after the block. */
    static BitSet[] liveOutCvs(B1Cfg cfg) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        int n = blocks.size(), cvs = cfg.function().locals().size();
        for (B1Cfg.Block block : blocks) {
            if (block.op() instanceof B1Cfg.Suspend || block.op() instanceof B1Cfg.Resume || block.op() instanceof B1Cfg.Cancel)
                return null;
        }
        BitSet[] use = new BitSet[n], def = new BitSet[n], in = new BitSet[n], out = new BitSet[n];
        for (int i = 0; i < n; i++) {
            use[i] = new BitSet(cvs);
            def[i] = new BitSet(cvs);
            in[i] = new BitSet(cvs);
            out[i] = new BitSet(cvs);
            B1Cfg.Block b = blocks.get(i);
            for (int r : cvUses(b.op())) use[i].set(r);
            if (b.op() instanceof B1Cfg.Execute(_, Action a)) {
                if (a instanceof Write(int id, _)) def[i].set(id);
                else if (a instanceof Bind(int id, _)) def[i].set(id);
                else if (a instanceof Unset(Read(int id), Expr key) && key == null) def[i].set(id);
            } else if (b.op() instanceof B1Cfg.Catch(_, int local)) def[i].set(local);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = n - 1; i >= 0; i--) {
                B1Cfg.Block b = blocks.get(i);
                BitSet nextOut = new BitSet(cvs);
                if (b.normal() >= 0) nextOut.or(in[b.normal()]);
                if (b.exceptional() >= 0) nextOut.or(in[b.exceptional()]);
                if (b.op() instanceof B1Cfg.TestBranch(_, int no)) nextOut.or(in[no]);
                if (b.op() instanceof B1Cfg.NextEach(_, int end)) nextOut.or(in[end]);
                BitSet nextIn = (BitSet) nextOut.clone();
                // Exceptional exits can skip a block's definition, so only kill if there is no exceptional edge.
                if (b.exceptional() < 0) nextIn.andNot(def[i]);
                nextIn.or(use[i]);
                if (!nextOut.equals(out[i]) || !nextIn.equals(in[i])) {
                    out[i] = nextOut;
                    in[i] = nextIn;
                    changed = true;
                }
            }
        }
        return out;
    }

    /** Conservative set of all CVs read or referenced as places by a CFG operation (for liveness). */
    private static Set<Integer> cvUses(B1Cfg.Op op) {
        Set<Integer> reads = cvReads(op);
        Visitor extra = new Visitor() {
            @Override public boolean action(Action a) {
                if (a instanceof CoalesceDim d) reads.add(d.local());
                return true;
            }
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case QuietRead r -> reads.add(r.local());
                    case Increment i -> reads.add(i.local());
                    default -> {}
                }
                return true;
            }
            @Override public boolean capture(Capture c) { reads.add(c.outer()); return true; }
        };
        switch (op) {
            case B1Cfg.Execute x -> walk(x.action(), extra);
            case B1Cfg.TestBranch t -> walk(t.test().value(), extra);
            case B1Cfg.YieldPoint y -> { walk(y.key(), extra); walk(y.value(), extra); }
            case B1Cfg.ResolveClass r -> walk(r.value(), extra);
            case B1Cfg.ResolveCall r -> { walk(r.target().receiver(), extra); walk(r.target().dynamicName(), extra); }
            case B1Cfg.SendCall s -> walk(s.arg().value(), extra);
            case B1Cfg.InvokeCall i -> walk(i.call(), extra);
            case B1Cfg.AddArrayItem a -> { walk(a.item().key(), extra); walk(a.item().value(), extra); }
            case B1Cfg.StartEach s -> walk(s.each().source().value(), extra);
            case B1Cfg.InitArray _, B1Cfg.Receive _, B1Cfg.Enter _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.NextEach _,
                 B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _ -> {}
        }
        return reads;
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
                         Call _, Assign _, InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _,
                         StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> {}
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
            case B1Cfg.ResolveClass r -> walk(r.value(), visitor);
            case B1Cfg.ResolveCall r -> { walk(r.target().receiver(), visitor); walk(r.target().dynamicName(), visitor); }
            case B1Cfg.SendCall s -> walk(s.arg().value(), visitor);
            case B1Cfg.InvokeCall i -> walk(i.call(), visitor);
            case B1Cfg.AddArrayItem a -> { walk(a.item().key(), visitor); walk(a.item().value(), visitor); }
            // A foreach body is lowered into its own blocks; its operation carries only the source.
            case B1Cfg.StartEach s -> walk(s.each().source().value(), visitor);
            case B1Cfg.InitArray _, B1Cfg.Receive _, B1Cfg.Enter _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.NextEach _,
                 B1Cfg.Pass _, B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _ -> {}
        }
        return reads;
    }

    /** Every CV write, including implicit bindings and writes nested inside an expression. */
    private static Set<Integer> cvWrites(B1Cfg.Op op) {
        Set<Integer> written = new HashSet<>();
        Visitor writes = new Visitor() {
            @Override public boolean action(Action a) {
                switch (a) {
                    case Write(int cv, _) -> written.add(cv);
                    case Bind(int cv, _) -> written.add(cv);
                    case Global(int cv) -> written.add(cv);
                    case StaticVar(int cv, _) -> written.add(cv);
                    case CoalesceDim(int cv, _, _) -> written.add(cv);
                    case Unset(Expr root, _) -> placeRoot(root, written);
                    case WriteDim(Expr root, _, _) -> placeRoot(root, written);
                    default -> {}
                }
                return true;
            }
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case Assign(int cv, _) -> written.add(cv);
                    case Update(int cv, _) -> written.add(cv);
                    case Increment(int cv, _, _) -> written.add(cv);
                    case IncrementPlace(Expr root, _, _) -> placeRoot(root, written);
                    case UpdatePlace(Expr root, _, _, _) -> placeRoot(root, written);
                    default -> {}
                }
                return true;
            }
        };
        switch (op) {
            case B1Cfg.Execute x -> walk(x.action(), writes);
            case B1Cfg.TestBranch t -> walk(t.test().value(), writes);
            case B1Cfg.StartEach s -> walk(s.each().source().value(), writes);
            case B1Cfg.NextEach n -> { written.add(n.each().value()); if (n.each().key() >= 0) written.add(n.each().key()); }
            case B1Cfg.Catch c -> written.add(c.local());
            case B1Cfg.Enter _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Pass _,
                 B1Cfg.Suspend _, B1Cfg.Resume _, B1Cfg.Cancel _, B1Cfg.Leave _, B1Cfg.YieldPoint _,
                 B1Cfg.Receive _, B1Cfg.ResolveClass _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                 B1Cfg.InitArray _, B1Cfg.AddArrayItem _ -> {}
        }
        return written;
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
        candidates.removeAll(uses.dimWritten);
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
                case Call call -> intrinsicCall(call) && lower(call.target().name()).equals("sqrt");
                case Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, QuietRead _, IsSet _,
                     Not _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _, Closure _,
                     Forward _, Eval _, DynamicAllocate _, Allocate _, InstanceOf _, UpdatePlace _,
                     ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _,
                     CoalesceAssign _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _,
                     Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _ -> false;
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
                     BW_AND, BW_OR, BW_XOR, SPACESHIP, POW -> false;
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

    /** Guarded unboxed int CVs: non-boxable scalar CVs whose every write is an int expression (or an unmodified
     * int-typed parameter). They live in a JVM long local with a null sentinel in cvs[id]; on 64-bit arithmetic
     * overflow, the resulting Double is stored in cvs[id] and subsequent operations fall back cleanly to boxed mode. */
    record Longs(Set<Integer> cvs, Set<Integer> exactCvs, Set<Integer> loadedTemps) {
        static final Longs NONE = new Longs(Set.of(), Set.of(), Set.of());
        boolean of(Expr e) {
            return switch (e) {
                case Literal(Object v) -> v instanceof Long;
                case Read(int id) -> cvs.contains(id);
                case QuietRead(int id) -> cvs.contains(id);
                case StoreTemp(int id, Expr value) -> !loadedTemps.contains(id) && of(value);
                case Cast(_, boolean string) -> !string;
                case Increment(int id, _, _) -> cvs.contains(id);
                case Assign(int id, _) -> cvs.contains(id);
                case Update(int id, _) -> cvs.contains(id);
                case Choose ch -> of(ch.yes()) && of(ch.no());
                case Call call -> countOrStrlen(call) != null;
                case BitNot(Expr v) -> of(v);
                case Binary b -> switch (b.op()) {
                    case ADD, SUB, MUL -> of(b.left()) && of(b.right());
                    case MOD, SL, SR -> true;
                    case BW_AND, BW_OR, BW_XOR -> of(b.left()) || of(b.right());
                    default -> false;
                };
                case Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, IsSet _, Not _,
                     CheckedReturn _, PassedArguments _, IncrementPlace _, Closure _, Forward _, Eval _,
                     DynamicAllocate _, Allocate _, InstanceOf _, UpdatePlace _, ByReference _, Convert _,
                     Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, StaticProperty _, QuietProperty _,
                     ClassConstant _, Clone _, NamedProperty _,
                     Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, ConstNew _ -> false;
            };
        }
        /** Side-effect-free long expression: safe to bail to the boxed path on overflow without duplicating effects. */
        boolean pure(Expr e) {
            return switch (e) {
                case Literal(Object v) -> v instanceof Long;
                case Read(int id) -> cvs.contains(id);
                case QuietRead(int id) -> cvs.contains(id);
                case StoreTemp(int id, Expr value) -> !loadedTemps.contains(id) && pure(value);
                case BitNot(Expr v) -> pure(v);
                case Binary b -> direct(b) && pure(b.left()) && pure(b.right());
                case Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _, IsSet _, Not _,
                     Choose _, Update _, Cast _, CheckedReturn _, PassedArguments _, IncrementPlace _, Increment _,
                     Closure _, Forward _, Eval _, DynamicAllocate _, Allocate _, Call _, Assign _, InstanceOf _,
                     UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _,
                     ListDim _, AssignAction _, CoalesceAssign _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _, NamedProperty _,
                     Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, ConstNew _ -> false;
            };
        }
        /** Always yields a primitive long without overflow (may throw on invalid runtime input). */
        boolean exact(Expr e) {
            return switch (e) {
                case Literal(Object v) -> v instanceof Long;
                case Read(int id) -> exactCvs.contains(id);
                case QuietRead(int id) -> exactCvs.contains(id);
                case Cast(_, boolean string) -> !string;
                case Call call -> countOrStrlen(call) != null;
                case StoreTemp(int id, Expr value) -> !loadedTemps.contains(id) && exact(value);
                case BitNot(Expr v) -> exact(v);
                case Binary b -> switch (b.op()) {
                    case BW_AND, BW_OR, BW_XOR -> exact(b.left()) && exact(b.right());
                    case SL, SR -> exact(b.left()) && b.right() instanceof Literal(Long sh) && sh >= 0L && sh < 64L;
                    case MOD -> exact(b.left()) && b.right() instanceof Literal(Long d) && d != 0L && d != -1L;
                    default -> false;
                };
                case Yield _, This _, Property _, ArrayValue _, Prepared _, LoadTemp _, Dim _,
                     IsSet _, Not _, Choose _, Update _, CheckedReturn _, PassedArguments _,
                     Increment _, Closure _, Forward _, Eval _, DynamicAllocate _, Allocate _, Assign _,
                     InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _,
                     Silence _, ListDim _, AssignAction _, CoalesceAssign _, StaticProperty _, QuietProperty _, ClassConstant _, Clone _,
                     NamedProperty _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, ConstNew _,
                     IncrementPlace _ -> false;
            };
        }
        boolean direct(Binary b) {
            return intOp(b.op()) && of(b.left()) && of(b.right());
        }
        static boolean intOp(Operator op) {
            return switch (op) {
                case ADD, SUB, MUL, MOD, SL, SR, BW_AND, BW_OR, BW_XOR -> true;
                case DIV, CONCAT, IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE, AND, OR, COALESCE, ELVIS, SPACESHIP, POW -> false;
            };
        }
        static String countOrStrlen(Call call) {
            if (!intrinsicCall(call)) return null;
            String name = lower(call.target().name());
            return switch (name) { case "count", "sizeof", "strlen" -> name; default -> null; };
        }
    }

    static Longs longCvs(B1Cfg cfg, Uses uses, BitSet[] defined, Set<Integer> doubleCvs) {
        if (Boolean.getBoolean("b1.noLongs") || defined == null) return Longs.NONE;
        IrFunction f = cfg.function();
        Set<Integer> candidates = new HashSet<>();
        for (int i = 0; i < f.params().size(); i++) {
            Param p = f.params().get(i);
            if ("int".equals(p.type()) && !p.byRef() && !p.variadic()
                    && (p.defaultValue() == null || p.defaultValue() instanceof Literal(Long _))
                    && !uses.writes.containsKey(i) && !uses.incremented.contains(i)) {
                candidates.add(i);
            }
        }
        for (int i = f.params().size(); i < f.locals().size(); i++) candidates.add(i);
        candidates.removeAll(uses.boxable);
        candidates.removeAll(uses.dimWritten);
        candidates.removeAll(uses.eachOrCatch);
        candidates.removeAll(uses.unsetCvs);
        candidates.removeAll(cfg.longLocals());
        candidates.removeAll(doubleCvs);
        for (Capture capture : f.captures()) candidates.remove(capture.inner());
        for (B1Cfg.Block block : cfg.blocks()) {
            for (int id : cvUses(block.op())) if (!defined[block.label()].get(id)) candidates.remove(id);
        }
        candidates.removeIf(id -> id >= f.params().size() && !uses.writes.containsKey(id));
        while (true) {
            Longs typed = new Longs(Set.copyOf(candidates), Set.of(), Set.copyOf(uses.loaded));
            boolean changed = candidates.removeIf(id -> {
                List<Expr> ws = uses.writes.get(id);
                return ws != null && !ws.stream().allMatch(typed::of);
            });
            if (!changed) {
                Set<Integer> exact = new HashSet<>();
                for (int id : candidates) {
                    if (uses.incremented.contains(id)) continue;
                    List<Expr> ws = uses.writes.get(id);
                    if (ws == null || ws.stream().allMatch(typed::exact)) exact.add(id);
                }
                return new Longs(Set.copyOf(candidates), Set.copyOf(exact), Set.copyOf(uses.loaded));
            }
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
                case CoalesceDim _, WriteDim _, Unset _, Bind _, BindRef _, WriteStatic _, WriteGlobal _, Global _, StaticVar _,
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
                 InstanceOf _, UpdatePlace _, ByReference _, Convert _, Constant _, Include _, GlobalVar _, Silence _, ListDim _, AssignAction _, CoalesceAssign _, Match _, MatchError _, CallableConvert _, Nullsafe _, ThrowExpr _, BitNot _, ConstNew _, StaticProperty _,
                 QuietProperty _, ClassConstant _, Clone _, NamedProperty _ -> false;
        };
    }

    // ---------------------------------------------------------------- cold branch outlining

    /** A single-entry cold region in a JVM-local method that can be outlined into a private static
     * helper so C2 never compiles it inline into the hot path (critical for 2-context isolation and DesiredMethodLimit)
     * and so large fastEligible methods stay in Mode.JVM_LOCAL instead of falling back to chunked Mode.FRAME. */
    record ColdBranch(int entry, int leaveBlock, int excExit, boolean hasExcExit, boolean hasReturn,
                      int[] normalExits, boolean[] exitCarriesResult, Set<Integer> blocks,
                      int[] readCvs, int[] localCvs, int[] sharedCvs, int[] movedCvs,
                      boolean pad, List<ColdBranch> children) {
        boolean returnsInt() {
            return normalExits.length > 1 || (normalExits.length == 1 && hasReturn);
        }
        boolean carriesResult() {
            if (hasReturn) return true;
            for (boolean r : exitCarriesResult) if (r) return true;
            return false;
        }
    }

    private static final int MAX_COLD_NORMAL_EXITS = 4;
    private static final int MAX_COLD_PARAMS = 64;
    private static final int MAX_COLD_HELPERS = 48;
    private static final int COLD_STUB_BYTES = 32;

    static List<ColdBranch> coldBranches(B1Cfg cfg, Facts facts) {
        return coldBranches(cfg, facts, 0, 0);
    }

    static List<ColdBranch> coldBranches(B1Cfg cfg, Facts facts, int coldBudget, int measuredRunBytes) {
        if (Boolean.getBoolean("b1.noColdOutline") || facts.defined() == null || facts.liveOut() == null
                || facts.mayBeAssigned() == null) return List.of();
        List<B1Cfg.Block> blocks = cfg.blocks();
        int n = blocks.size();
        int leaveBlock = -1;
        for (B1Cfg.Block blk : blocks) {
            if (blk.op() instanceof B1Cfg.Leave) { if (leaveBlock >= 0) return List.of(); leaveBlock = blk.label(); }
            if (blk.op() instanceof B1Cfg.Suspend || blk.op() instanceof B1Cfg.Resume || blk.op() instanceof B1Cfg.Cancel) return List.of();
        }
        if (leaveBlock < 0) return List.of();
        // Global CVs bound in the straight-line prologue before any branch always hold a B1Ref (never replaced by dim ops).
        Set<Integer> guaranteedRefs = new HashSet<>();
        for (int cur = cfg.entry(); cur >= 0; ) {
            B1Cfg.Block blk = blocks.get(cur);
            if (blk.op() instanceof B1Cfg.Execute(_, Global(int id))) guaranteedRefs.add(id);
            if (blk.op() instanceof B1Cfg.TestBranch || blk.op() instanceof B1Cfg.NextEach || blk.op() instanceof B1Cfg.Leave) break;
            cur = blk.normal();
        }
        for (B1Cfg.Block blk : blocks) {
            if (blk.op() instanceof B1Cfg.Execute(_, Action a)) {
                if (a instanceof Unset(Read(int id), Expr k) && k == null) guaranteedRefs.remove(id);
                else if (a instanceof Bind(int id, _)) guaranteedRefs.remove(id);
            }
        }
        // Build incoming-edge map for SESE verification.
        List<Set<Integer>> preds = new ArrayList<>(n);
        for (int i = 0; i < n; i++) preds.add(new HashSet<>());
        for (B1Cfg.Block blk : blocks) {
            int from = blk.label();
            if (blk.normal() >= 0) preds.get(blk.normal()).add(from);
            if (blk.exceptional() >= 0) preds.get(blk.exceptional()).add(from);
            if (blk.op() instanceof B1Cfg.TestBranch(_, int no)) preds.get(no).add(from);
            if (blk.op() instanceof B1Cfg.NextEach(_, int end)) preds.get(end).add(from);
        }
        if (coldBudget <= 0) {
            return passedArgsColdBranches(cfg, facts, leaveBlock, guaranteedRefs, preds);
        }
        return shrinkColdBranches(cfg, facts, leaveBlock, guaranteedRefs, coldBudget, measuredRunBytes);
    }

    /** Normal-mode outlining: only PassedArguments branches (preserves exact 2-context isolation without touching small hot methods). */
    private static List<ColdBranch> passedArgsColdBranches(B1Cfg cfg, Facts facts, int leaveBlock,
                                                           Set<Integer> guaranteedRefs, List<Set<Integer>> preds) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        List<ColdBranch> out = new ArrayList<>();
        Set<Integer> claimed = new HashSet<>();
        for (B1Cfg.Block tb : blocks) {
            if (!(tb.op() instanceof B1Cfg.TestBranch(_, int no))) continue;
            if (claimed.contains(tb.label())) continue;
            ColdBranch cb = tryPassedArgsBranch(cfg, facts, tb.label(), tb.normal(), no, leaveBlock, guaranteedRefs, preds, claimed);
            if (cb == null) cb = tryPassedArgsBranch(cfg, facts, tb.label(), no, tb.normal(), leaveBlock, guaranteedRefs, preds, claimed);
            if (cb != null) { out.add(cb); claimed.addAll(cb.blocks()); }
        }
        return out;
    }

    private static ColdBranch tryPassedArgsBranch(B1Cfg cfg, Facts facts, int testBlock, int entry, int merge, int leaveBlock,
                                                  Set<Integer> guaranteedRefs, List<Set<Integer>> preds, Set<Integer> claimed) {
        if (entry < 0 || merge < 0 || entry == merge || entry == leaveBlock || claimed.contains(entry)) return null;
        if (preds.get(entry).size() != 1 || !preds.get(entry).contains(testBlock)) return null;
        List<B1Cfg.Block> blocks = cfg.blocks();
        Set<Integer> region = new HashSet<>();
        ArrayDeque<Integer> work = new ArrayDeque<>();
        work.add(entry);
        boolean hasPassedArgs = false;
        while (!work.isEmpty()) {
            int id = work.poll();
            if (id == merge || id == leaveBlock || !region.add(id)) continue;
            if (id == cfg.entry() || id == testBlock || claimed.contains(id)) return null;
            B1Cfg.Block blk = blocks.get(id);
            B1Cfg.Op op = blk.op();
            if (!(op instanceof B1Cfg.Execute || op instanceof B1Cfg.TestBranch || op instanceof B1Cfg.Cleanup || op instanceof B1Cfg.Pass))
                return null;
            if (op instanceof B1Cfg.Execute(_, Action a)) {
                if (a instanceof StaticVar) return null;
                boolean[] found = {false};
                walk(a, new Visitor() {
                    @Override public boolean expr(Expr e) {
                        if (e instanceof PassedArguments) { found[0] = true; return false; }
                        return true;
                    }
                });
                if (found[0]) hasPassedArgs = true;
            }
            if (blk.normal() < 0) return null;
            if (blk.normal() != merge && blk.normal() != leaveBlock) work.add(blk.normal());
            else if (blk.normal() == leaveBlock && !(op instanceof B1Cfg.Cleanup(_, boolean unwind) && unwind)) return null;
            if (op instanceof B1Cfg.TestBranch(_, int no)) {
                if (no < 0 || no == leaveBlock) return null;
                if (no != merge) work.add(no);
            }
            if (blk.exceptional() >= 0 && blk.exceptional() != leaveBlock) work.add(blk.exceptional());
        }
        if (!hasPassedArgs || region.isEmpty()) return null;
        for (int id : region) {
            for (int p : preds.get(id)) {
                if (id == entry && p == testBlock) continue;
                if (!region.contains(p)) return null;
            }
        }
        Set<Integer> used = new HashSet<>(), written = new HashSet<>(), refMutationsOnly = new HashSet<>(), nonRefWrites = new HashSet<>(), boxedInS = new HashSet<>();
        Set<Integer> rebound = new HashSet<>(), writtenOutside = new HashSet<>();
        for (B1Cfg.Block block : blocks) if (!region.contains(block.label())) writtenOutside.addAll(cvWrites(block.op()));
        collectRegionCvEffects(blocks, region, used, written, refMutationsOnly, nonRefWrites, boxedInS, rebound);
        Set<Integer> allCvs = new HashSet<>(used);
        allCvs.addAll(written);
        allCvs.addAll(boxedInS);
        for (int cv : allCvs) {
            if (facts.doubles().cvs().contains(cv) || facts.longs().cvs().contains(cv) || cfg.longLocals().contains(cv)) return null;
        }
        int paramCount = cfg.function().params().size();
        Set<Integer> readSet = new HashSet<>(), localSet = new HashSet<>(), sharedSet = new HashSet<>();
        Set<Integer> mergeUses = cvUses(blocks.get(merge).op());
        for (int cv : allCvs) {
            if (written.contains(cv)) {
                if (guaranteedRefs.contains(cv) && !nonRefWrites.contains(cv)) {
                    readSet.add(cv);
                } else if (cv >= paramCount && !facts.defined()[testBlock].get(cv) && !facts.liveOut()[merge].get(cv) && !mergeUses.contains(cv)) {
                    if (facts.scalarCvs().contains(cv)) {
                        if (writtenOutside.contains(cv)) return null;
                        localSet.add(cv);
                    } else { sharedSet.add(cv); readSet.add(cv); }
                } else {
                    return null;
                }
            } else {
                if (boxedInS.contains(cv) && !guaranteedRefs.contains(cv)) return null;
                readSet.add(cv);
            }
        }
        if (sharedSet.stream().anyMatch(rebound::contains)) return null;
        int[] readArr = readSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        int[] localArr = localSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        int[] sharedArr = sharedSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        return new ColdBranch(entry, leaveBlock, leaveBlock, true, false,
                new int[]{merge}, new boolean[]{false}, Set.copyOf(region),
                readArr, localArr, sharedArr, new int[0], true, List.of());
    }

    /** Budget-triggered cold outlining for oversized fastEligible methods: selects dominator-rooted single-entry
     * regions (switch tails, large if/elseif arms, throw/error paths, foreach/try bodies) bottom-up so run and every
     * coldBranch helper fit within coldBudget while keeping the hot prologue and leading switch cases in Mode.JVM_LOCAL. */
    private static List<ColdBranch> shrinkColdBranches(B1Cfg cfg, Facts facts, int leaveBlock,
                                                       Set<Integer> guaranteedRefs, int coldBudget, int measuredRunBytes) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        int n = blocks.size();
        // 1. Reachability from cfg.entry().
        boolean[] reachable = new boolean[n];
        ArrayDeque<Integer> bfs = new ArrayDeque<>();
        reachable[cfg.entry()] = true;
        bfs.add(cfg.entry());
        while (!bfs.isEmpty()) {
            B1Cfg.Block blk = blocks.get(bfs.poll());
            addReach(blk.normal(), reachable, bfs);
            if (!(blk.op() instanceof B1Cfg.Pass)) addReach(blk.exceptional(), reachable, bfs);
            if (blk.op() instanceof B1Cfg.TestBranch(_, int no)) addReach(no, reachable, bfs);
            if (blk.op() instanceof B1Cfg.NextEach(_, int end)) addReach(end, reachable, bfs);
        }
        List<Set<Integer>> rPreds = new ArrayList<>(n);
        for (int i = 0; i < n; i++) rPreds.add(new HashSet<>());
        for (B1Cfg.Block blk : blocks) {
            int from = blk.label();
            if (!reachable[from]) continue;
            if (blk.normal() >= 0 && reachable[blk.normal()]) rPreds.get(blk.normal()).add(from);
            if (!(blk.op() instanceof B1Cfg.Pass) && blk.exceptional() >= 0 && reachable[blk.exceptional()]) rPreds.get(blk.exceptional()).add(from);
            if (blk.op() instanceof B1Cfg.TestBranch(_, int no) && no >= 0 && reachable[no]) rPreds.get(no).add(from);
            if (blk.op() instanceof B1Cfg.NextEach(_, int end) && end >= 0 && reachable[end]) rPreds.get(end).add(from);
        }
        // 2. Iterative dominators on reachable blocks.
        BitSet allReach = new BitSet(n);
        for (int i = 0; i < n; i++) if (reachable[i]) allReach.set(i);
        BitSet[] dom = new BitSet[n];
        for (int i = 0; i < n; i++) {
            if (!reachable[i]) continue;
            if (i == cfg.entry()) {
                dom[i] = new BitSet(n);
                dom[i].set(i);
            } else {
                dom[i] = (BitSet) allReach.clone();
            }
        }
        boolean domChanged = true;
        while (domChanged) {
            domChanged = false;
            for (int i = 0; i < n; i++) {
                if (!reachable[i] || i == cfg.entry() || rPreds.get(i).isEmpty()) continue;
                BitSet next = null;
                for (int p : rPreds.get(i)) {
                    if (next == null) next = (BitSet) dom[p].clone();
                    else next.and(dom[p]);
                }
                next.set(i);
                if (!next.equals(dom[i])) { dom[i] = next; domChanged = true; }
            }
        }
        int[] idom = new int[n];
        Arrays.fill(idom, -1);
        List<List<Integer>> domChildren = new ArrayList<>(n);
        for (int i = 0; i < n; i++) domChildren.add(new ArrayList<>());
        for (int i = 0; i < n; i++) {
            if (!reachable[i] || i == cfg.entry()) continue;
            int targetCard = dom[i].cardinality() - 1;
            for (int d = dom[i].nextSetBit(0); d >= 0; d = dom[i].nextSetBit(d + 1)) {
                if (d != i && dom[d].cardinality() == targetCard) {
                    idom[i] = d;
                    domChildren.get(d).add(i);
                    break;
                }
            }
        }
        // 3. Map foreach loops (StartEach -> NextEach and each iterator Cleanup -> owning StartEach).
        int[] eachNext = new int[n];
        Arrays.fill(eachNext, -1);
        int[] eachOwner = new int[n];
        Arrays.fill(eachOwner, -1);
        for (B1Cfg.Block blk : blocks) {
            int s = blk.label();
            if (!reachable[s] || !(blk.op() instanceof B1Cfg.StartEach(Each each))) continue;
            int it = each.iterator();
            int head = blk.normal();
            if (head >= 0 && blocks.get(head).op() instanceof B1Cfg.Pass && blocks.get(head).normal() >= 0
                    && blocks.get(blocks.get(head).normal()).op() instanceof B1Cfg.NextEach) {
                eachNext[s] = blocks.get(head).normal();
            }
            for (int c = 0; c < n; c++) {
                if (!reachable[c] || !dom[c].get(s)) continue;
                if (blocks.get(c).op() instanceof B1Cfg.Cleanup(ReleaseTemps rt, _)) {
                    for (ReleaseTemp t : rt.slots()) {
                        if (t.id() == it) { eachOwner[c] = s; break; }
                    }
                }
            }
        }
        // 4. Calibrated per-block byte estimates and dominator tree post-order + depth.
        int[] estBytes = estimateBlockBytes(cfg, reachable, measuredRunBytes);
        List<Integer> postOrder = new ArrayList<>(n);
        int[] depth = new int[n];
        buildDomPostOrder(cfg.entry(), domChildren, depth, postOrder);
        // Precompute CV uses per block for hot-shared scoring and exact live-in sets for cold boundary liveness.
        List<Set<Integer>> blockCvUses = new ArrayList<>(n);
        for (int i = 0; i < n; i++) blockCvUses.add(cvUses(blocks.get(i).op()));
        BitSet[] liveIn = coldLiveIn(cfg, blockCvUses);
        // 5. Bottom-up greedy selection on the dominator tree.
        int[] remBytes = new int[n];
        Map<Integer, ColdBranch> outlinedAt = new HashMap<>();
        Set<Integer> nestedEntries = new HashSet<>();
        Set<Integer> globalShared = new HashSet<>();
        Set<Integer> globalReboundOrMoved = new HashSet<>();
        int helperCount = 0;
        int minRegionBytes = Math.max(80, Math.min(260, coldBudget / 16));
        for (int u : postOrder) {
            int sum = u == leaveBlock ? 0 : estBytes[u];
            for (int child : domChildren.get(u)) {
                if (child == leaveBlock) continue;
                sum += outlinedAt.containsKey(child) ? COLD_STUB_BYTES : remBytes[child];
            }
            remBytes[u] = sum;
            if (u == leaveBlock) continue;
            if (remBytes[u] <= coldBudget) continue;
            // u's subtree exceeds coldBudget: outline best valid descendants <= coldBudget until it fits.
            int minCut = minRegionBytes;
            while (remBytes[u] > coldBudget && helperCount < MAX_COLD_HELPERS) {
                List<Integer> candidates = new ArrayList<>();
                collectDomCandidates(u, domChildren, outlinedAt, leaveBlock, remBytes, coldBudget, minCut, candidates);
                ColdBranch best = null;
                int bestScore = Integer.MIN_VALUE;
                for (int candEntry : candidates) {
                    RegionCandidate rc = tryShrinkRegion(cfg, facts, candEntry, leaveBlock, guaranteedRefs,
                            reachable, dom, domChildren, rPreds, eachNext, eachOwner, outlinedAt,
                            globalShared, globalReboundOrMoved, blockCvUses, liveIn);
                    if (rc == null) continue;
                    int saved = remBytes[candEntry] - COLD_STUB_BYTES;
                    if (saved <= 0) continue;
                    int score = saved - rc.hotShared * 600 + depth[candEntry];
                    if (rc.throwOnly || rc.hasPassedArgs) score += 10_000;
                    if (score > bestScore || (score == bestScore && (best == null || candEntry > best.entry()))) {
                        bestScore = score;
                        best = rc.branch;
                    }
                }
                if (best == null) {
                    if (minCut > 48) { minCut = 48; continue; }
                    break;
                }
                outlinedAt.put(best.entry(), best);
                for (ColdBranch child : best.children()) nestedEntries.add(child.entry());
                for (int cv : best.sharedCvs()) globalShared.add(cv);
                for (int cv : best.movedCvs()) globalReboundOrMoved.add(cv);
                // Track CVs that this branch rebinds (as readCvs) so later siblings cannot share-box them.
                Set<Integer> uTmp = new HashSet<>(), wTmp = new HashSet<>(), rmTmp = new HashSet<>(),
                        nrTmp = new HashSet<>(), bxTmp = new HashSet<>(), rbTmp = new HashSet<>();
                collectRegionCvEffects(blocks, best.blocks(), uTmp, wTmp, rmTmp, nrTmp, bxTmp, rbTmp);
                for (int cv : rbTmp) {
                    if (!containsInt(best.localCvs(), cv)) globalReboundOrMoved.add(cv);
                }
                int delta = remBytes[best.entry()] - COLD_STUB_BYTES;
                for (int cur = idom[best.entry()]; cur >= 0; cur = idom[cur]) {
                    remBytes[cur] -= delta;
                    if (cur == u) break;
                }
                helperCount++;
            }
        }
        if (outlinedAt.isEmpty()) return List.of();
        List<ColdBranch> topLevel = new ArrayList<>();
        List<Integer> entries = new ArrayList<>(outlinedAt.keySet());
        entries.sort(Integer::compareTo);
        for (int e : entries) {
            if (!nestedEntries.contains(e)) topLevel.add(outlinedAt.get(e));
        }
        return topLevel;
    }

    private static void addReach(int target, boolean[] reachable, ArrayDeque<Integer> bfs) {
        if (target >= 0 && !reachable[target]) { reachable[target] = true; bfs.add(target); }
    }

    private static void buildDomPostOrder(int root, List<List<Integer>> domChildren, int[] depth, List<Integer> out) {
        // Iterative DFS to avoid stack overflow on very deep CFGs.
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        ArrayDeque<Boolean> visited = new ArrayDeque<>();
        stack.push(root);
        visited.push(false);
        while (!stack.isEmpty()) {
            int u = stack.pop();
            boolean done = visited.pop();
            if (done) {
                out.add(u);
                continue;
            }
            stack.push(u);
            visited.push(true);
            List<Integer> kids = domChildren.get(u);
            for (int i = kids.size() - 1; i >= 0; i--) {
                int c = kids.get(i);
                depth[c] = depth[u] + 1;
                stack.push(c);
                visited.push(false);
            }
        }
    }

    private static void collectDomCandidates(int root, List<List<Integer>> domChildren, Map<Integer, ColdBranch> outlinedAt,
                                             int leaveBlock, int[] remBytes, int coldBudget, int minBytes, List<Integer> out) {
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int c : domChildren.get(root)) q.add(c);
        while (!q.isEmpty()) {
            int v = q.poll();
            if (v == leaveBlock || outlinedAt.containsKey(v)) continue;
            if (remBytes[v] <= coldBudget && remBytes[v] >= minBytes) out.add(v);
            for (int c : domChildren.get(v)) q.add(c);
        }
    }

    private record RegionCandidate(ColdBranch branch, int hotShared, boolean throwOnly, boolean hasPassedArgs) {}

    private static RegionCandidate tryShrinkRegion(B1Cfg cfg, Facts facts, int entry, int leaveBlock,
                                                   Set<Integer> guaranteedRefs, boolean[] reachable, BitSet[] dom,
                                                   List<List<Integer>> domChildren, List<Set<Integer>> rPreds,
                                                   int[] eachNext, int[] eachOwner, Map<Integer, ColdBranch> outlinedAt,
                                                   Set<Integer> globalShared, Set<Integer> globalReboundOrMoved,
                                                   List<Set<Integer>> blockCvUses, BitSet[] liveIn) {
        if (entry == cfg.entry() || entry == leaveBlock) return null;
        List<B1Cfg.Block> blocks = cfg.blocks();
        B1Cfg.Op entryOp = blocks.get(entry).op();
        if (entryOp instanceof B1Cfg.Cleanup || entryOp instanceof B1Cfg.Catch || entryOp instanceof B1Cfg.NextEach) return null;
        // Collect all reachable blocks dominated by entry (excluding leaveBlock).
        Set<Integer> region = new HashSet<>();
        ArrayDeque<Integer> walk = new ArrayDeque<>();
        walk.add(entry);
        while (!walk.isEmpty()) {
            int b = walk.poll();
            if (b == leaveBlock || !reachable[b]) continue;
            region.add(b);
            for (int c : domChildren.get(b)) walk.add(c);
        }
        // Exclude Cleanup blocks belonging to an enclosing StartEach outside this region (and anything dominated by them).
        Set<Integer> excluded = new HashSet<>();
        for (int b : region) {
            if (eachOwner[b] >= 0 && !region.contains(eachOwner[b])) {
                ArrayDeque<Integer> exq = new ArrayDeque<>();
                exq.add(b);
                while (!exq.isEmpty()) {
                    int x = exq.poll();
                    if (!region.contains(x) || !excluded.add(x)) continue;
                    for (int c : domChildren.get(x)) exq.add(c);
                }
            }
        }
        region.removeAll(excluded);
        if (region.size() < 2 || !region.contains(entry)) return null;
        // Verify single-entry (no block in region other than entry has a reachable predecessor outside region),
        // conditional entry (every external predecessor of entry is a real conditional TestBranch, so we never
        // slice straight-line merge continuations into unconditional call chains), and StartEach/NextEach pairing.
        boolean hasExtPred = false;
        for (int p : rPreds.get(entry)) {
            if (region.contains(p)) continue;
            hasExtPred = true;
            B1Cfg.Block pb = blocks.get(p);
            if (!(pb.op() instanceof B1Cfg.TestBranch(Test t, int no))
                    || pb.normal() == no
                    || t.value() instanceof Literal) {
                return null;
            }
        }
        if (!hasExtPred) return null;
        for (int b : region) {
            if (b != entry) {
                for (int p : rPreds.get(b)) if (!region.contains(p)) return null;
            }
            B1Cfg.Op op = blocks.get(b).op();
            if (!(op instanceof B1Cfg.Execute || op instanceof B1Cfg.TestBranch || op instanceof B1Cfg.Cleanup
                    || op instanceof B1Cfg.Pass || op instanceof B1Cfg.Catch || op instanceof B1Cfg.StartEach
                    || op instanceof B1Cfg.NextEach || op instanceof B1Cfg.Declare || op instanceof B1Cfg.DeclareFunction)) {
                return null;
            }
            if (op instanceof B1Cfg.Execute(_, Action a) && a instanceof StaticVar) return null;
            if (op instanceof B1Cfg.StartEach && (eachNext[b] < 0 || !region.contains(eachNext[b]))) return null;
        }
        for (int s = 0; s < eachNext.length; s++) {
            if (eachNext[s] >= 0 && region.contains(eachNext[s]) && !region.contains(s)) return null;
        }
        // Find top-level already-outlined children contained inside region.
        List<ColdBranch> children = new ArrayList<>();
        Set<Integer> childBlocks = new HashSet<>();
        for (Map.Entry<Integer, ColdBranch> e : outlinedAt.entrySet()) {
            int ce = e.getKey();
            if (ce != entry && region.contains(ce)) {
                // Keep only children not already nested inside another child in region.
                boolean nested = false;
                for (Map.Entry<Integer, ColdBranch> other : outlinedAt.entrySet()) {
                    int oe = other.getKey();
                    if (oe != ce && oe != entry && region.contains(oe) && other.getValue().blocks().contains(ce)) {
                        nested = true;
                        break;
                    }
                }
                if (!nested) {
                    children.add(e.getValue());
                    childBlocks.addAll(e.getValue().blocks());
                }
            }
        }
        children.sort((a, b) -> Integer.compare(a.entry(), b.entry()));
        // Classify outgoing edges (normal exits, return exit, exceptional exits).
        Set<Integer> normalExitSet = new HashSet<>();
        Set<Integer> excExitSet = new HashSet<>();
        boolean hasReturn = false;
        boolean hasPassedArgs = false;
        for (int b : region) {
            B1Cfg.Block blk = blocks.get(b);
            B1Cfg.Op op = blk.op();
            if (op instanceof B1Cfg.Execute(_, Action a)) {
                boolean[] pa = {false};
                walk(a, new Visitor() {
                    @Override public boolean expr(Expr e) {
                        if (e instanceof PassedArguments) { pa[0] = true; return false; }
                        return true;
                    }
                });
                if (pa[0]) hasPassedArgs = true;
            }
            boolean unwinding = op instanceof B1Cfg.Cleanup(_, boolean u) && u;
            if (blk.normal() >= 0 && !region.contains(blk.normal())) {
                if (unwinding) excExitSet.add(blk.normal());
                else if (blk.normal() == leaveBlock) hasReturn = true;
                else normalExitSet.add(blk.normal());
            }
            if (op instanceof B1Cfg.TestBranch(_, int no) && no >= 0 && !region.contains(no)) {
                if (no == leaveBlock) hasReturn = true;
                else normalExitSet.add(no);
            }
            if (op instanceof B1Cfg.NextEach(_, int end) && end >= 0 && !region.contains(end)) {
                if (end == leaveBlock) hasReturn = true;
                else normalExitSet.add(end);
            }
            if (!(op instanceof B1Cfg.Pass) && blk.exceptional() >= 0 && !region.contains(blk.exceptional())) {
                excExitSet.add(blk.exceptional());
            }
        }
        if (normalExitSet.size() > MAX_COLD_NORMAL_EXITS || excExitSet.size() > 1) return null;
        int excExit = excExitSet.isEmpty() ? -1 : excExitSet.iterator().next();
        if (excExit >= 0 && normalExitSet.contains(excExit)) return null;
        int[] normalExits = normalExitSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        // Check if any Return inside region exits through a normalExit (e.g. enclosing foreach Cleanup -> leaveBlock).
        boolean[] exitCarriesResult = new boolean[normalExits.length];
        Set<Integer> returnChainBlocks = new HashSet<>();
        ArrayDeque<Integer> retWalk = new ArrayDeque<>();
        for (int b : region) {
            if (blocks.get(b).op() instanceof B1Cfg.Execute(_, Return _)) {
                returnChainBlocks.add(b);
                retWalk.add(b);
            }
        }
        while (!retWalk.isEmpty()) {
            int b = retWalk.poll();
            int nxt = blocks.get(b).normal();
            if (nxt < 0) continue;
            if (region.contains(nxt)) {
                B1Cfg.Op nop = blocks.get(nxt).op();
                if ((nop instanceof B1Cfg.Cleanup(_, boolean u) && !u) || nop instanceof B1Cfg.Pass) {
                    if (returnChainBlocks.add(nxt)) retWalk.add(nxt);
                }
            } else if (nxt != leaveBlock) {
                for (int i = 0; i < normalExits.length; i++) {
                    if (normalExits[i] == nxt) exitCarriesResult[i] = true;
                }
            }
        }
        // Reject if any non-Return block also exits to an exit marked exitCarriesResult.
        for (int i = 0; i < normalExits.length; i++) {
            if (!exitCarriesResult[i]) continue;
            int target = normalExits[i];
            for (int b : region) {
                if (returnChainBlocks.contains(b)) continue;
                B1Cfg.Block blk = blocks.get(b);
                boolean unwinding = blk.op() instanceof B1Cfg.Cleanup(_, boolean u) && u;
                if (!unwinding && blk.normal() == target) return null;
                if (blk.op() instanceof B1Cfg.TestBranch(_, int no) && no == target) return null;
                if (blk.op() instanceof B1Cfg.NextEach(_, int end) && end == target) return null;
            }
        }
        // Verify no statement temp crosses the region boundary into an external Cleanup.
        for (int b : region) {
            B1Cfg.Block blk = blocks.get(b);
            if (!(blk.op() instanceof B1Cfg.Execute || blk.op() instanceof B1Cfg.TestBranch)) continue;
            if (blk.normal() >= 0 && !region.contains(blk.normal())
                    && blocks.get(blk.normal()).op() instanceof B1Cfg.Cleanup(ReleaseTemps rt, _)
                    && releasesStatementTemp(blk.op(), rt)) return null;
            if (blk.exceptional() >= 0 && !region.contains(blk.exceptional())
                    && blocks.get(blk.exceptional()).op() instanceof B1Cfg.Cleanup(ReleaseTemps rt, _)
                    && releasesStatementTemp(blk.op(), rt)) return null;
        }
        // Collect CV effects across the entire region (including children).
        Set<Integer> used = new HashSet<>(), written = new HashSet<>(), refMutationsOnly = new HashSet<>(),
                nonRefWrites = new HashSet<>(), boxedInS = new HashSet<>(), rebound = new HashSet<>();
        collectRegionCvEffects(blocks, region, used, written, refMutationsOnly, nonRefWrites, boxedInS, rebound);
        // Anything boxed by address inside region (unless guaranteedRef) can be mutated via the reference.
        for (int cv : boxedInS) if (!guaranteedRefs.contains(cv)) written.add(cv);
        Set<Integer> allCvs = new HashSet<>(used);
        allCvs.addAll(written);
        allCvs.addAll(boxedInS);
        // Compute live-in CVs across all external exits (normalExits + non-leave excExit).
        BitSet liveAfter = new BitSet();
        for (int e : normalExits) liveAfter.or(liveIn[e]);
        if (excExit >= 0 && excExit != leaveBlock) liveAfter.or(liveIn[excExit]);
        int paramCount = cfg.function().params().size();
        List<String> localNames = cfg.function().locals();
        Set<Integer> readSet = new HashSet<>(), localSet = new HashSet<>(), sharedSet = new HashSet<>(), movedSet = new HashSet<>();
        for (int cv : allCvs) {
            boolean isUnboxed = facts.doubles().cvs().contains(cv) || facts.longs().cvs().contains(cv) || cfg.longLocals().contains(cv);
            boolean isScalar = facts.scalarCvs().contains(cv) || isUnboxed;
            boolean isParam = cv < paramCount;
            boolean mayAssignedIn = facts.mayBeAssigned()[entry].get(cv);
            boolean liveOut = liveAfter.get(cv);
            if (!written.contains(cv)) {
                // Pure read-only CV (unboxed longs/doubles are boxed at the cold call site if defined).
                if (isUnboxed && !facts.defined()[entry].get(cv)) return null;
                readSet.add(cv);
            } else if (guaranteedRefs.contains(cv) && !rebound.contains(cv)) {
                readSet.add(cv);
            } else if (isScalar && !liveOut && !globalShared.contains(cv)) {
                if (!mayAssignedIn) {
                    localSet.add(cv);
                } else {
                    if (isUnboxed && !facts.defined()[entry].get(cv)) return null;
                    readSet.add(cv);
                }
            } else if (!isUnboxed && !rebound.contains(cv) && !(isParam && facts.scalarCvs().contains(cv))
                    && !globalReboundOrMoved.contains(cv)) {
                sharedSet.add(cv);
                readSet.add(cv);
            } else if (!isUnboxed && !isParam && !liveOut && !facts.boxable().contains(cv)
                    && !globalShared.contains(cv) && localNames.get(cv).startsWith("#")) {
                if (mayAssignedIn) movedSet.add(cv);
                else localSet.add(cv);
            } else {
                return null;
            }
        }
        // Reconcile with nested children: parent must pass/share/move everything each child requires.
        for (ColdBranch child : children) {
            for (int cv : child.sharedCvs()) {
                if (!sharedSet.contains(cv)) {
                    boolean isUnboxed = facts.doubles().cvs().contains(cv) || facts.longs().cvs().contains(cv) || cfg.longLocals().contains(cv);
                    if (isUnboxed || rebound.contains(cv) || (cv < paramCount && facts.scalarCvs().contains(cv))
                            || globalReboundOrMoved.contains(cv)) return null;
                    localSet.remove(cv);
                    movedSet.remove(cv);
                    sharedSet.add(cv);
                    readSet.add(cv);
                }
            }
            for (int cv : child.movedCvs()) {
                if (!movedSet.contains(cv) && !localSet.contains(cv)) return null;
            }
            for (int cv : child.readCvs()) {
                if (!readSet.contains(cv) && !localSet.contains(cv) && !movedSet.contains(cv)) return null;
            }
        }
        if (readSet.size() + movedSet.size() > MAX_COLD_PARAMS) return null;
        // Count newly-boxed CVs that are also used outside this region (hot-path cost penalty).
        int hotShared = 0;
        for (int cv : sharedSet) {
            if (facts.boxable().contains(cv) || globalShared.contains(cv)) continue;
            for (int b = 0; b < blocks.size(); b++) {
                if (reachable[b] && !region.contains(b) && blockCvUses.get(b).contains(cv)) {
                    hotShared++;
                    break;
                }
            }
        }
        int[] readArr = readSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        int[] localArr = localSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        int[] sharedArr = sharedSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        int[] movedArr = movedSet.stream().mapToInt(Integer::intValue).sorted().toArray();
        // Verify whether any block directly emitted in this cold helper (or any child) actually targets excExit.
        boolean hasExcExit = excExit >= 0;
        ColdBranch cb = new ColdBranch(entry, leaveBlock, excExit, hasExcExit, hasReturn,
                normalExits, exitCarriesResult, Set.copyOf(region),
                readArr, localArr, sharedArr, movedArr, false, List.copyOf(children));
        boolean throwOnly = !hasReturn && normalExits.length == 0;
        return new RegionCandidate(cb, hotShared, throwOnly, hasPassedArgs);
    }

    /** Exact backward live-in analysis for cold-region boundary checks: a normal-path Write/Bind/Unset/Catch kills
     * the defined CV along the normal successor while preserving liveness along the exceptional edge. */
    private static BitSet[] coldLiveIn(B1Cfg cfg, List<Set<Integer>> blockCvUses) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        int n = blocks.size(), cvs = cfg.function().locals().size();
        BitSet[] use = new BitSet[n], def = new BitSet[n], in = new BitSet[n];
        for (int i = 0; i < n; i++) {
            use[i] = new BitSet(cvs);
            def[i] = new BitSet(cvs);
            in[i] = new BitSet(cvs);
            for (int r : blockCvUses.get(i)) use[i].set(r);
            B1Cfg.Op op = blocks.get(i).op();
            if (op instanceof B1Cfg.Execute(_, Action a)) {
                if (a instanceof Write(int id, _)) def[i].set(id);
                else if (a instanceof Bind(int id, _)) def[i].set(id);
                else if (a instanceof Unset(Read(int id), Expr key) && key == null) def[i].set(id);
            } else if (op instanceof B1Cfg.Catch(_, int local)) def[i].set(local);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = n - 1; i >= 0; i--) {
                B1Cfg.Block b = blocks.get(i);
                BitSet nextIn = new BitSet(cvs);
                if (b.normal() >= 0) nextIn.or(in[b.normal()]);
                if (b.op() instanceof B1Cfg.TestBranch(_, int no)) nextIn.or(in[no]);
                if (b.op() instanceof B1Cfg.NextEach(_, int end)) nextIn.or(in[end]);
                nextIn.andNot(def[i]);
                if (!(b.op() instanceof B1Cfg.Pass) && b.exceptional() >= 0) nextIn.or(in[b.exceptional()]);
                nextIn.or(use[i]);
                if (!nextIn.equals(in[i])) {
                    in[i] = nextIn;
                    changed = true;
                }
            }
        }
        return in;
    }

    private static boolean containsInt(int[] arr, int val) {
        for (int x : arr) if (x == val) return true;
        return false;
    }

    private static boolean releasesStatementTemp(B1Cfg.Op op, ReleaseTemps rt) {
        if (rt.slots().isEmpty()) return false;
        Set<Integer> released = new HashSet<>();
        for (ReleaseTemp t : rt.slots()) released.add(t.id());
        boolean[] found = {false};
        Visitor v = new Visitor() {
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case StoreTemp st -> { if (released.contains(st.id())) { found[0] = true; return false; } }
                    case Nullsafe ns -> { if (released.contains(ns.object().id())) { found[0] = true; return false; } }
                    default -> {}
                }
                return true;
            }
            @Override public boolean argument(Argument a) {
                if (released.contains(a.slot())) { found[0] = true; return false; }
                return true;
            }
        };
        if (op instanceof B1Cfg.Execute(_, Action a)) walk(a, v);
        else if (op instanceof B1Cfg.TestBranch(Test t, _)) walk(t.value(), v);
        return found[0];
    }

    private static void collectRegionCvEffects(List<B1Cfg.Block> blocks, Set<Integer> region,
                                               Set<Integer> used, Set<Integer> written, Set<Integer> refMutationsOnly,
                                               Set<Integer> nonRefWrites, Set<Integer> boxedInS, Set<Integer> rebound) {
        Set<Argument> intrinsicArgs = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        Visitor writes = new Visitor() {
            @Override public boolean action(Action act) {
                switch (act) {
                    case Write(int cv, _) -> { written.add(cv); nonRefWrites.add(cv); }
                    case Bind(int cv, Expr src) -> { written.add(cv); nonRefWrites.add(cv); rebound.add(cv); placeRoot(src, boxedInS); }
                    case BindRef(Expr target, Expr src) -> { placeRoot(target, boxedInS); placeRoot(src, boxedInS); }
                    case Global(int cv) -> { written.add(cv); nonRefWrites.add(cv); rebound.add(cv); }
                    case StaticVar(int cv, _) -> { written.add(cv); nonRefWrites.add(cv); rebound.add(cv); }
                    case CoalesceDim(int cv, _, _) -> { written.add(cv); nonRefWrites.add(cv); boxedInS.add(cv); }
                    case Unset(Expr root, Expr key) -> {
                        if (root instanceof Read(int cv)) {
                            written.add(cv);
                            if (key == null) { nonRefWrites.add(cv); rebound.add(cv); }
                            else { refMutationsOnly.add(cv); boxedInS.add(cv); }
                        } else if (key != null) placeRoot(root, boxedInS);
                    }
                    case WriteDim(Expr root, List<Expr> keys, _) -> {
                        if (root instanceof Read(int cv)) {
                            written.add(cv);
                            if (keys.size() == 1) refMutationsOnly.add(cv);
                            else { refMutationsOnly.add(cv); boxedInS.add(cv); }
                        } else placeRoot(root, boxedInS);
                    }
                    default -> {}
                }
                return true;
            }
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case Assign(int cv, _) -> { written.add(cv); nonRefWrites.add(cv); }
                    case Update(int cv, _) -> { written.add(cv); nonRefWrites.add(cv); }
                    case Increment(int cv, _, _) -> { written.add(cv); nonRefWrites.add(cv); }
                    case IncrementPlace(Expr p, _, _) -> placeRoot(p, boxedInS);
                    case UpdatePlace(Expr r, _, _, _) -> placeRoot(r, boxedInS);
                    case ByReference(Expr p) -> placeRoot(p, boxedInS);
                    case Closure c -> { for (Capture cap : c.captures()) if (cap.byRef()) boxedInS.add(cap.outer()); }
                    case AssignAction(Action w) -> { if (w instanceof WriteDim d) placeRoot(d.root(), boxedInS); }
                    case CoalesceAssign(_, _, Action w) -> { if (w instanceof WriteDim d) placeRoot(d.root(), boxedInS); }
                    case Call call -> {
                        if (intrinsicCall(call)) {
                            String iname = lower(call.target().name());
                            int[] spec = INTRINSICS.get(iname);
                            List<Argument> args = call.args();
                            for (int i = 0; i < args.size(); i++) {
                                intrinsicArgs.add(args.get(i));
                                if (i == 0 && spec[1] == 1) {
                                    Expr a0 = args.get(i).value();
                                    if ((iname.equals("array_unshift") || iname.equals("array_pop")) && a0 instanceof Read(int cv)) {
                                        written.add(cv);
                                        refMutationsOnly.add(cv);
                                    } else {
                                        placeRoot(a0, boxedInS);
                                    }
                                }
                            }
                        }
                    }
                    default -> {}
                }
                return true;
            }
            @Override public boolean argument(Argument arg) {
                if (intrinsicArgs.contains(arg)) return true;
                if (arg.bindVariable()) placeRoot(arg.value(), boxedInS);
                return true;
            }
        };
        for (int id : region) {
            B1Cfg.Op op = blocks.get(id).op();
            used.addAll(cvUses(op));
            switch (op) {
                case B1Cfg.Execute(_, Action a) -> walk(a, writes);
                case B1Cfg.TestBranch t -> walk(t.test().value(), writes);
                case B1Cfg.StartEach s -> walk(s.each().source().value(), writes);
                case B1Cfg.NextEach n -> {
                    int v = n.each().value();
                    written.add(v);
                    nonRefWrites.add(v);
                    if (n.each().source().value() instanceof ByReference) rebound.add(v);
                    if (n.each().key() >= 0) {
                        written.add(n.each().key());
                        nonRefWrites.add(n.each().key());
                    }
                }
                case B1Cfg.Catch(_, int local) -> {
                    written.add(local);
                    nonRefWrites.add(local);
                }
                default -> {}
            }
        }
    }

    /** Estimates bytecode size per reachable block, calibrated against the measured full run length when available. */
    private static int[] estimateBlockBytes(B1Cfg cfg, boolean[] reachable, int measuredRunBytes) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        int n = blocks.size();
        int[] weight = new int[n];
        long total = 0;
        for (int i = 0; i < n; i++) {
            if (!reachable[i]) continue;
            B1Cfg.Op op = blocks.get(i).op();
            int[] w = {12};
            switch (op) {
                case B1Cfg.Enter _ -> w[0] = 90 + 70 * cfg.function().params().size() + 12 * cfg.function().locals().size();
                case B1Cfg.Leave _ -> w[0] = 40 + 15 * cfg.function().locals().size();
                case B1Cfg.Pass _ -> w[0] = 4;
                case B1Cfg.Cleanup(ReleaseTemps rt, _) -> w[0] = 8 + 16 * rt.slots().size();
                case B1Cfg.Catch _ -> w[0] = 48;
                case B1Cfg.StartEach(Each e) -> { w[0] = 60; addExprWeight(e.source().value(), w); }
                case B1Cfg.NextEach _ -> w[0] = 110;
                case B1Cfg.Declare _, B1Cfg.DeclareFunction _ -> w[0] = 24;
                case B1Cfg.TestBranch(Test t, _) -> { w[0] = 20 + 12 * t.cleanup().slots().size(); addExprWeight(t.value(), w); }
                case B1Cfg.Execute(_, Action a) -> { w[0] = 28; addActionWeight(a, w); }
                default -> w[0] = 24;
            }
            weight[i] = w[0];
            total += w[0];
        }
        double scale = measuredRunBytes > 0 && total > 0 ? Math.max(0.5, (double) measuredRunBytes / total) : 1.0;
        int[] est = new int[n];
        for (int i = 0; i < n; i++) {
            if (reachable[i]) est[i] = Math.max(4, (int) Math.round(weight[i] * scale));
        }
        return est;
    }

    private static void addActionWeight(Action a, int[] w) {
        walk(a, new Visitor() {
            @Override public boolean expr(Expr e) {
                w[0] += exprNodeWeight(e);
                return true;
            }
            @Override public boolean argument(Argument arg) {
                w[0] += 24;
                return true;
            }
        });
    }

    private static void addExprWeight(Expr e, int[] w) {
        walk(e, new Visitor() {
            @Override public boolean expr(Expr x) {
                w[0] += exprNodeWeight(x);
                return true;
            }
            @Override public boolean argument(Argument arg) {
                w[0] += 24;
                return true;
            }
        });
    }

    private static int exprNodeWeight(Expr e) {
        return switch (e) {
            case Literal _, Read _, This _, LoadTemp _, QuietRead _ -> 8;
            case Call _ -> 85;
            case Allocate _, DynamicAllocate _, Closure _, Match _, Forward _ -> 65;
            case ArrayValue a -> B1LiteralBlob.useBlob(a) ? 14 : 24 + 24 * a.items().size();
            case Binary _, Property _, QuietProperty _, NamedProperty _, Dim _, Cast _, Convert _,
                 InstanceOf _, IsSet _, Assign _, Update _, Increment _, CheckedReturn _, Choose _,
                 Silence _, CoalesceAssign _, AssignAction _ -> 26;
            default -> 18;
        };
    }
}
