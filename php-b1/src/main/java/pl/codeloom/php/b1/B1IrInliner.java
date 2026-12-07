package pl.codeloom.php.b1;

import pl.codeloom.php.ir.IrSourceSpan;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.IrUnit.*;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static pl.codeloom.php.ir.AsciiCase.lower;

/**
 * Sound, semantics-preserving intra-unit IR method inliner running before {@link B1CfgLowerer}, {@link B1Analysis}
 * and {@link B1BytecodeEmit} so that fused caller+callee bodies unlock unboxed primitive CVs and cross-boundary RC
 * elision.
 *
 * <p>Only statically decidable same-unit class method calls are inlined:
 * <ul>
 *   <li>{@code $this->m(...)} inside a non-static method of class {@code C} when {@code m} is declared directly on
 *       {@code C} and is {@code private}, {@code final}, or {@code C} itself is {@code final}.</li>
 *   <li>{@code self::m(...)} inside a method of class {@code C} when {@code m} is declared directly on {@code C}
 *       (static, or non-static from a non-static caller) and does not observe late static binding.</li>
 * </ul>
 */
final class B1IrInliner {
    private static final int MAX_CALLEE_NODES = 24;
    private static final int MAX_INLINE_DEPTH = 2;
    private static final int MAX_CALLER_NODES = 160;
    private static final int MAX_CALLER_INLINE_BUDGET = 64;
    private static final int METHOD_FINAL = 32;
    private static final ReleaseTemps EMPTY_RELEASE = new ReleaseTemps(List.of());

    private static final Set<String> SAFE_TYPE_TESTS = Set.of(
            "is_array", "is_string", "is_int", "is_integer", "is_long",
            "is_float", "is_double", "is_bool", "is_null", "is_object",
            "is_scalar", "is_numeric");

    private static final Set<String> SAFE_INT_BUILTINS = Set.of(
            "strlen", "count", "sizeof", "strcmp", "strcasecmp", "ord");

    private static final Set<String> SAFE_STRING_BUILTINS = Set.of(
            "strtolower", "strtoupper", "trim", "ltrim", "rtrim", "ucfirst", "lcfirst",
            "sprintf", "implode", "join", "str_repeat", "md5", "sha1", "chr");

    private static final Set<String> SAFE_BOOL_BUILTINS = Set.of(
            "in_array", "array_key_exists", "key_exists", "str_contains", "str_starts_with", "str_ends_with");

    private static final Set<String> FORBIDDEN_CALLER_BUILTINS = Set.of(
            "extract", "compact", "get_defined_vars", "func_get_arg", "func_num_args");

    private enum TypeTag { UNKNOWN, INT, INT_OVERFLOW, FLOAT, STRING, BOOL, ARRAY, NULL }

    private B1IrInliner() {}

    /** Per-class metadata computed once for the unit. */
    static final class ClassInfo {
        final IrClass cls;
        final boolean isFinal;
        final boolean strictTypes;
        final Map<String, IrFunction> methods = new HashMap<>();
        final Set<String> finalMethods = new HashSet<>();
        final Map<String, PropertyDef> properties = new HashMap<>();
        final Set<String> unsetProps = new HashSet<>();
        final Set<String> scalarMethods = new HashSet<>();

        ClassInfo(IrClass cls, List<IrFunction> functions, boolean strictTypes) {
            this.cls = cls;
            this.isFinal = (cls.flags() & (IrClass.CLASS_FINAL | IrClass.CLASS_ENUM)) != 0;
            this.strictTypes = strictTypes;
            for (int id : cls.methods()) {
                IrFunction fn = functions.get(id);
                String name = lower(fn.name());
                methods.put(name, fn);
                if (!fn.returnsByRef() && !fn.generator() && B1Analysis.scalarType(fn.returnType())) scalarMethods.add(name);
            }
            for (MethodSignature sig : cls.signatures()) {
                String name = lower(sig.name());
                if ((sig.flags() & METHOD_FINAL) != 0) finalMethods.add(name);
                if ((sig.flags() & MethodSignature.RETURNS_BY_REF) == 0 && B1Analysis.scalarType(sig.returnType())) {
                    scalarMethods.add(name);
                }
            }
            for (PropertyDef prop : cls.properties()) {
                if (!prop.isStatic()) properties.put(prop.name(), prop);
            }
            for (int id : cls.methods()) {
                collectUnsetProps(functions.get(id).body(), unsetProps);
            }
        }

        boolean isPlainReadableProp(String name) {
            PropertyDef prop = properties.get(name);
            if (prop == null || prop.access() != null || unsetProps.contains(name)) return false;
            if (!isFinal && prop.visibility() != 4) return false;
            return prop.initialized() || prop.type() == null;
        }

        boolean isPlainWritableProp(String name, TypeTag valueType) {
            PropertyDef prop = properties.get(name);
            if (prop == null || prop.access() != null || prop.isReadonly()) return false;
            if (!isFinal && prop.visibility() != 4) return false;
            return typeMatches(prop.type(), valueType);
        }

        TypeTag propType(String name) {
            PropertyDef prop = properties.get(name);
            if (prop == null || prop.access() != null || prop.type() == null) return TypeTag.UNKNOWN;
            if (!isFinal && prop.visibility() != 4) return TypeTag.UNKNOWN;
            if (prop.visibility() == 4 && (!prop.initialized() || unsetProps.contains(name))) return TypeTag.UNKNOWN;
            return exactTag(prop.type());
        }
    }

    /** Result of inlining a unit: the rewritten function list and per-function scalar method sets for B1Analysis. */
    record Result(List<IrFunction> functions, Map<Integer, Set<String>> scalarMethodsByFunc) {}

    static Result inline(IrUnit unit) {
        List<IrFunction> original = unit.functions();
        Map<Integer, ClassInfo> classOfFunc = new HashMap<>();
        Map<Integer, Set<String>> scalarMethodsByFunc = new HashMap<>();
        for (IrClass cls : unit.classes()) {
            if ((cls.flags() & (IrClass.CLASS_TRAIT | IrClass.CLASS_INTERFACE)) != 0) continue;
            ClassInfo info = new ClassInfo(cls, original, unit.strictTypes());
            Set<String> scalarMethods = info.scalarMethods.isEmpty() ? Set.of() : Set.copyOf(info.scalarMethods);
            for (int id : cls.methods()) {
                classOfFunc.put(id, info);
                if (!scalarMethods.isEmpty()) scalarMethodsByFunc.put(id, scalarMethods);
            }
        }
        if (Boolean.getBoolean("b1.noInline") || classOfFunc.isEmpty()) {
            return new Result(original, scalarMethodsByFunc);
        }
        List<IrFunction> out = new ArrayList<>(original.size());
        for (int i = 0; i < original.size(); i++) {
            IrFunction fn = original.get(i);
            ClassInfo cls = classOfFunc.get(fn.id());
            if (cls == null || !callerEligible(fn)) {
                out.add(fn);
                continue;
            }
            IrFunction rewritten = inlineIntoCaller(fn, cls);
            out.add(rewritten);
        }
        return new Result(List.copyOf(out), scalarMethodsByFunc);
    }

    // ---------------------------------------------------------------- caller eligibility

    private static boolean callerEligible(IrFunction f) {
        if (f.fileBody() || f.closure() || f.generator() || f.returnsByRef() || f.owner() == null
                || B1Analysis.propertyHook(f)) {
            return false;
        }
        int nodes = countNodes(f.body());
        if (nodes > MAX_CALLER_NODES) return false;
        boolean[] ok = {true};
        boolean[] hasCandidateCall = {false};
        B1Analysis.walk(f.body(), new B1Analysis.Visitor() {
            @Override public boolean action(Action a) {
                if (a instanceof WriteGlobal w && w.local()) { ok[0] = false; return false; }
                return true;
            }
            @Override public boolean expr(Expr e) {
                if (e instanceof GlobalVar g && g.local()) { ok[0] = false; return false; }
                if (e instanceof Eval || e instanceof Include || e instanceof Yield) { ok[0] = false; return false; }
                if (e instanceof Call call) {
                    Target t = call.target();
                    if (t.kind() == Dispatch.FUNCTION && t.name() != null
                            && FORBIDDEN_CALLER_BUILTINS.contains(lower(t.name()))) {
                        ok[0] = false;
                        return false;
                    }
                    if (!call.usesCollector() && t.dynamicName() == null
                            && ((t.kind() == Dispatch.METHOD && isThisReceiver(t.receiver()))
                            || (t.kind() == Dispatch.STATIC && isSelfLiteral(t.receiver())))) {
                        hasCandidateCall[0] = true;
                    }
                }
                return true;
            }
        });
        return ok[0] && hasCandidateCall[0];
    }

    // ---------------------------------------------------------------- callee eligibility

    private static IrFunction resolveStaticTarget(Call call, ClassInfo cls, boolean callerIsStatic) {
        if (call.usesCollector()) return null;
        Target t = call.target();
        if (t.dynamicName() != null || t.name() == null) return null;
        String lowerName = lower(t.name());
        IrFunction callee = cls.methods.get(lowerName);
        if (callee == null) return null;
        if (t.kind() == Dispatch.METHOD) {
            if (callerIsStatic || !isThisReceiver(t.receiver())) return null;
            boolean devirtualizable = callee.visibility() == 4 || cls.isFinal || cls.finalMethods.contains(lowerName);
            return devirtualizable ? callee : null;
        }
        if (t.kind() == Dispatch.STATIC) {
            if (!isSelfLiteral(t.receiver())) return null;
            if (callerIsStatic && !callee.isStatic()) return null;
            return callee;
        }
        return null;
    }

    private static boolean calleeBasicEligible(IrFunction callee, ClassInfo cls, int depth, Set<Integer> active) {
        if (depth > MAX_INLINE_DEPTH || active.contains(callee.id())) return false;
        if (callee.fileBody() || callee.closure() || callee.generator() || callee.returnsByRef()
                || B1Analysis.propertyHook(callee) || B1Analysis.callAttributed(callee)) {
            return false;
        }
        if (callee.name() == null || callee.name().startsWith("__")) return false;
        if (B1Analysis.usesCalledClass(callee)) return false;
        if (callee.isStatic() && B1Analysis.usesThis(callee)) return false;
        for (Param p : callee.params()) {
            if (p.byRef() || p.variadic()) return false;
            if (!isSupportedParamType(p.type())) return false;
        }
        if (!isSupportedReturnType(callee.returnType())) return false;
        List<Statement> body = effectiveBody(callee);
        if (countNodes(body) > MAX_CALLEE_NODES) return false;
        if (!localsDefinitelyAssigned(callee, body)) return false;

        TypeTag[] calleeCvTypes = inferCvTypes(callee, cls);
        boolean allowOverflowReturn = canGuardIntOverflowReturn(callee, calleeCvTypes, cls);
        boolean[] ok = {true};
        boolean[] hasReturn = {false};
        B1Analysis.walk(body, new B1Analysis.Visitor() {
            @Override public boolean statement(Statement s) {
                return switch (s) {
                    case Region _, Branch _, Loop _, LoopExit _ -> true;
                    case Each e -> !(e.source().value() instanceof ByReference);
                    case TryCatch _, Finally _, ClassDeclaration _, FunctionDeclaration _, Jump _, Mark _ -> {
                        ok[0] = false;
                        yield false;
                    }
                };
            }
            @Override public boolean action(Action a) {
                return switch (a) {
                    case Write _, Evaluate _, Echo _ -> true;
                    case Return r -> {
                        hasReturn[0] = true;
                        if (!returnValueValid(r.value(), callee.returnType(), calleeCvTypes, cls, allowOverflowReturn)) {
                            ok[0] = false;
                            yield false;
                        }
                        yield true;
                    }
                    case WriteProperty wp -> {
                        if (!(wp.receiver() instanceof This)
                                || !cls.isPlainWritableProp(wp.name(), inferExprType(wp.value(), calleeCvTypes, cls))) {
                            ok[0] = false;
                            yield false;
                        }
                        yield true;
                    }
                    case Raise _, Bind _, BindRef _, StaticVar _, Global _, WriteGlobal _, WriteStatic _,
                         CoalesceDim _, Unset _, WriteNamedProperty _, WriteDim _ -> {
                        ok[0] = false;
                        yield false;
                    }
                };
            }
            @Override public boolean expr(Expr e) {
                return switch (e) {
                    case Literal _, Read _, This _, LoadTemp _, StoreTemp _, Prepared _, IsSet _, Not _,
                         Choose _, Cast _, CheckedReturn _, Increment _, Assign _, Update _, ArrayValue _,
                         InstanceOf _, BitNot _, Constant _ -> true;
                    case QuietRead r -> {
                        if (r.local() >= callee.params().size()) {
                            ok[0] = false;
                            yield false;
                        }
                        yield true;
                    }
                    case Property p -> {
                        if (!(p.receiver() instanceof This) || !cls.isPlainReadableProp(p.name())) {
                            ok[0] = false;
                            yield false;
                        }
                        yield true;
                    }
                    case QuietProperty p -> {
                        if (!(p.receiver() instanceof This) || !cls.isPlainReadableProp(p.name())) {
                            ok[0] = false;
                            yield false;
                        }
                        yield true;
                    }
                    case Dim d -> {
                        if (!d.quiet()) { ok[0] = false; yield false; }
                        yield true;
                    }
                    case Convert c -> "float".equals(c.type()) || "array".equals(c.type());
                    case ClassConstant cc -> cc.cls() instanceof Literal(Object s) && "self".equals(s)
                            && !"#scope".equals(cc.name());
                    case Binary b -> switch (b.op()) {
                        case DIV -> b.right() instanceof Literal(Object v)
                                && ((v instanceof Long l && l.longValue() != 0L)
                                || (v instanceof Double d && d.doubleValue() != 0.0));
                        case MOD -> b.right() instanceof Literal(Long l) && l.longValue() != 0L;
                        case SL, SR -> b.right() instanceof Literal(Long l) && l.longValue() >= 0L && l.longValue() < 64L;
                        case POW -> false;
                        default -> true;
                    };
                    case Call call -> {
                        if (isSafePureBuiltinCall(call, calleeCvTypes, cls)) yield true;
                        IrFunction nested = resolveStaticTarget(call, cls, callee.isStatic());
                        if (nested != null && depth < MAX_INLINE_DEPTH) {
                            Set<Integer> nextActive = new HashSet<>(active);
                            nextActive.add(callee.id());
                            if (callSiteMatchesCallee(call, nested, calleeCvTypes, cls, Map.of())
                                    && calleeBasicEligible(nested, cls, depth + 1, nextActive)) {
                                yield true;
                            }
                        }
                        ok[0] = false;
                        yield false;
                    }
                    case Yield _, Eval _, Include _, ThrowExpr _, Closure _, Forward _, PassedArguments _,
                         GlobalVar _, Silence _, Match _, MatchError _, DynamicAllocate _, CallableConvert _,
                         ByReference _, ConstNew _, Clone _, Allocate _, NamedProperty _, UpdatePlace _,
                         IncrementPlace _, ListDim _, AssignAction _, CoalesceAssign _, Nullsafe _,
                         StaticProperty _ -> {
                        ok[0] = false;
                        yield false;
                    }
                };
            }
        });
        if (!ok[0]) return false;
        String rt = callee.returnType();
        if (rt != null && !rt.equals("void") && !rt.equals("mixed") && !alwaysReturns(body)) {
            return false;
        }
        return true;
    }

    /** Strips PhpIrLowerer's unreachable trailing {@code Return(CheckedReturn(null, true))} sentinel when every
     * path through the preceding statements already returns. */
    private static List<Statement> effectiveBody(IrFunction callee) {
        List<Statement> body = callee.body();
        if (body.size() >= 2 && body.getLast() instanceof Region(_, Return(CheckedReturn(Expr v, boolean missing)), _, _)
                && missing && v == null) {
            List<Statement> prefix = body.subList(0, body.size() - 1);
            if (alwaysReturns(prefix)) return prefix;
        }
        return body;
    }

    private static boolean callSiteMatchesCallee(Call call, IrFunction callee, TypeTag[] callerCvTypes, ClassInfo cls,
                                                 Map<Integer, TypeTag> tempTypes) {
        int argCount = call.args().size();
        if (argCount < callee.requiredParams() || argCount > callee.params().size()) return false;
        for (int i = 0; i < callee.params().size(); i++) {
            Param p = callee.params().get(i);
            Expr argExpr;
            if (i < argCount) {
                argExpr = call.args().get(i).value();
            } else {
                if (!(p.defaultValue() instanceof Literal)) return false;
                argExpr = p.defaultValue();
            }
            if (p.type() != null && !p.type().equals("mixed")) {
                TypeTag actual = inferExprType(argExpr, callerCvTypes, cls, tempTypes);
                if (!typeMatches(p.type(), actual)) return false;
            }
        }
        return true;
    }

    private static boolean returnValueValid(Expr value, String returnType, TypeTag[] cvTypes, ClassInfo cls,
                                            boolean allowIntOverflow) {
        if (returnType == null || returnType.equals("mixed")) return true;
        if (returnType.equals("void")) return value == null;
        if (!(value instanceof CheckedReturn(Expr inner, boolean missing)) || missing || inner == null) return false;
        TypeTag actual = inferExprType(inner, cvTypes, cls);
        if (typeMatches(returnType, actual)) return true;
        return allowIntOverflow && actual == TypeTag.INT_OVERFLOW
                && ("int".equals(returnType) || "?int".equals(returnType));
    }

    /** True when callee is a pure single-expression :int/?int method whose return value is int unless 64-bit overflow,
     * so we can inline the fast path and guard overflow with a cold call to callee for exact TypeError stack frames. */
    private static boolean canGuardIntOverflowReturn(IrFunction callee, TypeTag[] cvTypes, ClassInfo cls) {
        String rt = callee.returnType();
        if (!"int".equals(rt) && !"?int".equals(rt)) return false;
        Expr single = extractSingleExpr(callee);
        if (single == null || !isPureNoSideEffects(single, callee.params().size())) return false;
        return inferExprType(single, cvTypes, cls) == TypeTag.INT_OVERFLOW;
    }

    private static boolean needsIntOverflowGuard(IrFunction callee, ClassInfo cls) {
        return canGuardIntOverflowReturn(callee, inferCvTypes(callee, cls), cls);
    }

    private static boolean isPureNoSideEffects(Expr expr, int paramCount) {
        if (mutatesAnyParam(expr, paramCount)) return false;
        boolean[] pure = {true};
        B1Analysis.walk(expr, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case Assign _, Update _, Increment _, IncrementPlace _, UpdatePlace _,
                         AssignAction _, CoalesceAssign _, ThrowExpr _, Yield _, Eval _, Include _ -> {
                        pure[0] = false;
                        return false;
                    }
                    default -> {}
                }
                return true;
            }
        });
        return pure[0];
    }

    private static boolean alwaysReturns(List<Statement> stmts) {
        for (Statement s : stmts) {
            if (s instanceof Region r && r.action() instanceof Return) return true;
            if (s instanceof Branch b && alwaysReturns(b.yes()) && alwaysReturns(b.no())) return true;
        }
        return false;
    }

    private static boolean isSafePureBuiltinCall(Call call, TypeTag[] cvTypes, ClassInfo cls) {
        if (call.usesCollector()) return false;
        Target t = call.target();
        if (t.kind() != Dispatch.FUNCTION || t.receiver() != null || t.dynamicName() != null || t.name() == null) {
            return false;
        }
        String name = lower(t.name());
        if (name.indexOf('\\') >= 0) return false;
        if (SAFE_TYPE_TESTS.contains(name) && call.args().size() == 1) return true;
        if ((name.equals("count") || name.equals("sizeof")) && call.args().size() == 1) {
            return inferExprType(call.args().getFirst().value(), cvTypes, cls) == TypeTag.ARRAY;
        }
        if (name.equals("strlen") && call.args().size() == 1) {
            return inferExprType(call.args().getFirst().value(), cvTypes, cls) == TypeTag.STRING;
        }
        if (name.equals("array_key_exists") && call.args().size() == 2) {
            TypeTag kt = inferExprType(call.args().get(0).value(), cvTypes, cls);
            TypeTag at = inferExprType(call.args().get(1).value(), cvTypes, cls);
            return (kt == TypeTag.INT || kt == TypeTag.STRING) && at == TypeTag.ARRAY;
        }
        return false;
    }

    /** Checks that every non-parameter CV read inside callee is definitely assigned on every path. */
    private static boolean localsDefinitelyAssigned(IrFunction f, List<Statement> body) {
        BitSet def = new BitSet(f.locals().size());
        def.set(0, f.params().size());
        return checkDefAssign(body, def, f.params().size());
    }

    private static boolean checkDefAssign(List<Statement> body, BitSet def, int paramCount) {
        for (Statement s : body) {
            switch (s) {
                case Region r -> {
                    if (!checkActionDef(r.action(), def, paramCount)) return false;
                }
                case Branch b -> {
                    if (!checkExprDef(b.test().value(), def, paramCount)) return false;
                    BitSet yesDef = (BitSet) def.clone();
                    BitSet noDef = (BitSet) def.clone();
                    if (!checkDefAssign(b.yes(), yesDef, paramCount)) return false;
                    if (!checkDefAssign(b.no(), noDef, paramCount)) return false;
                    yesDef.and(noDef);
                    def.clear();
                    def.or(yesDef);
                }
                case Loop l -> {
                    if (!checkDefAssign(l.init(), def, paramCount)) return false;
                    if (!checkExprDef(l.test().value(), def, paramCount)) return false;
                    BitSet bodyDef = (BitSet) def.clone();
                    if (!checkDefAssign(l.body(), bodyDef, paramCount)) return false;
                    if (!checkDefAssign(l.step(), bodyDef, paramCount)) return false;
                }
                case Each e -> {
                    if (!checkExprDef(e.source().value(), def, paramCount)) return false;
                    BitSet bodyDef = (BitSet) def.clone();
                    bodyDef.set(e.value());
                    if (e.key() >= 0) bodyDef.set(e.key());
                    if (!checkDefAssign(e.body(), bodyDef, paramCount)) return false;
                }
                case LoopExit _ -> {}
                default -> { return false; }
            }
        }
        return true;
    }

    private static boolean checkActionDef(Action a, BitSet def, int paramCount) {
        return switch (a) {
            case Write(int local, Expr val) -> {
                if (!checkExprDef(val, def, paramCount)) yield false;
                def.set(local);
                yield true;
            }
            case Return(Expr val) -> val == null || checkExprDef(val, def, paramCount);
            case Evaluate(Expr val) -> checkExprDef(val, def, paramCount);
            case Echo(Expr val) -> checkExprDef(val, def, paramCount);
            case WriteProperty wp -> checkExprDef(wp.receiver(), def, paramCount) && checkExprDef(wp.value(), def, paramCount);
            default -> false;
        };
    }

    private static boolean checkExprDef(Expr e, BitSet def, int paramCount) {
        if (e == null) return true;
        return switch (e) {
            case Read(int id) -> id < paramCount || def.get(id);
            case QuietRead(int id) -> id < paramCount || def.get(id);
            case Increment(int id, _, _) -> id < paramCount || def.get(id);
            case Assign(int id, Expr val) -> {
                if (!checkExprDef(val, def, paramCount)) yield false;
                def.set(id);
                yield true;
            }
            case Update(int id, Binary val) -> (id < paramCount || def.get(id)) && checkExprDef(val, def, paramCount);
            case Binary b -> {
                if (b.op() == Operator.AND || b.op() == Operator.OR || b.preservesValue()) {
                    if (!checkExprDef(b.left(), def, paramCount)) yield false;
                    yield checkExprDef(b.right(), (BitSet) def.clone(), paramCount);
                }
                yield checkExprDef(b.left(), def, paramCount) && checkExprDef(b.right(), def, paramCount);
            }
            case Choose c -> {
                if (!checkExprDef(c.test(), def, paramCount)) yield false;
                BitSet y = (BitSet) def.clone();
                BitSet n = (BitSet) def.clone();
                if (!checkExprDef(c.yes(), y, paramCount) || !checkExprDef(c.no(), n, paramCount)) yield false;
                y.and(n);
                def.clear();
                def.or(y);
                yield true;
            }
            case StoreTemp(_, Expr v) -> checkExprDef(v, def, paramCount);
            case Prepared(List<StoreTemp> ops, Expr res) -> {
                for (StoreTemp op : ops) if (!checkExprDef(op, def, paramCount)) yield false;
                yield checkExprDef(res, def, paramCount);
            }
            case Property p -> checkExprDef(p.receiver(), def, paramCount);
            case QuietProperty p -> checkExprDef(p.receiver(), def, paramCount);
            case Dim d -> checkExprDef(d.base(), def, paramCount) && checkExprDef(d.key(), def, paramCount);
            case IsSet i -> checkExprDef(i.value(), def, paramCount);
            case Not n -> checkExprDef(n.value(), def, paramCount);
            case BitNot n -> checkExprDef(n.value(), def, paramCount);
            case Cast c -> checkExprDef(c.value(), def, paramCount);
            case Convert c -> checkExprDef(c.value(), def, paramCount);
            case CheckedReturn r -> checkExprDef(r.value(), def, paramCount);
            case InstanceOf i -> checkExprDef(i.value(), def, paramCount) && checkExprDef(i.dynamicClass(), def, paramCount);
            case ClassConstant k -> checkExprDef(k.cls(), def, paramCount);
            case ArrayValue a -> {
                for (Item item : a.items()) {
                    if (!checkExprDef(item.key(), def, paramCount) || !checkExprDef(item.value(), def, paramCount)) yield false;
                }
                yield true;
            }
            case Call call -> {
                if (!checkExprDef(call.target().receiver(), def, paramCount)
                        || !checkExprDef(call.target().dynamicName(), def, paramCount)) yield false;
                for (Argument arg : call.args()) if (!checkExprDef(arg.value(), def, paramCount)) yield false;
                yield true;
            }
            case Literal _, This _, LoadTemp _, Constant _ -> true;
            default -> false;
        };
    }

    // ---------------------------------------------------------------- caller rewriting state

    private static final class InlineContext {
        final ClassInfo cls;
        final List<String> locals;
        final List<TempKind> temps;
        final Set<Integer> loadedTemps;
        final Set<Integer> callerScalarCvs;
        final BitSet callerBoxable;
        final Set<Call> overflowFallbacks = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        final Map<Integer, TypeTag> tempTypes = new HashMap<>();
        TypeTag[] cvTypes;
        int remainingBudget = MAX_CALLER_INLINE_BUDGET;
        int seq;
        boolean changed;

        InlineContext(IrFunction caller, ClassInfo cls) {
            this.cls = cls;
            this.locals = new ArrayList<>(caller.locals());
            this.temps = new ArrayList<>(caller.temps());
            B1Analysis.Uses uses = B1Analysis.uses(caller);
            this.loadedTemps = new HashSet<>(uses.loaded);
            this.callerBoxable = realBoxable(caller, cls);
            this.callerScalarCvs = inferScalarCvs(caller, uses, cls.scalarMethods, this.callerBoxable);
            this.cvTypes = inferCvTypes(caller, cls);
        }

        int addLocal(String baseName, TypeTag tag, boolean isScalar) {
            int id = locals.size();
            locals.add("#inl" + (++seq) + "_" + baseName);
            if (id >= cvTypes.length) {
                cvTypes = java.util.Arrays.copyOf(cvTypes, Math.max(id + 8, cvTypes.length * 2));
            }
            cvTypes[id] = tag;
            if (isScalar) callerScalarCvs.add(id);
            return id;
        }

        int addTemp(TempKind kind) {
            int id = temps.size();
            temps.add(kind);
            return id;
        }

        String nextMark() {
            return "#inl_exit_" + (++seq);
        }

        /** Snapshot state so a partial nested inlining that fails can roll back cleanly. */
        int markLocals() { return locals.size(); }
        int markTemps() { return temps.size(); }
        int markBudget() { return remainingBudget; }

        void rollback(int localMark, int tempMark, int budgetMark) {
            while (locals.size() > localMark) {
                int removed = locals.size() - 1;
                locals.remove(removed);
                callerScalarCvs.remove(removed);
                if (removed < cvTypes.length) cvTypes[removed] = TypeTag.UNKNOWN;
            }
            while (temps.size() > tempMark) {
                int removed = temps.size() - 1;
                temps.remove(removed);
                tempTypes.remove(removed);
            }
            remainingBudget = budgetMark;
        }
    }

    private static IrFunction inlineIntoCaller(IrFunction caller, ClassInfo cls) {
        InlineContext ctx = new InlineContext(caller, cls);
        Set<Integer> active = new HashSet<>();
        active.add(caller.id());
        BitSet defined = new BitSet(caller.locals().size());
        defined.set(0, caller.params().size());
        for (Capture cap : caller.captures()) defined.set(cap.inner());
        List<Statement> newBody = rewriteStatements(caller.body(), caller.isStatic(), caller.returnType(), ctx, 0, active, defined);
        if (!ctx.changed) return caller;
        cleanupDeadTemps(newBody, ctx.temps);
        return new IrFunction(caller.id(), caller.owner(), caller.name(), caller.at(), caller.endLine(),
                caller.returnType(), caller.params(), caller.generator(), caller.closure(), caller.isStatic(),
                caller.captures(), List.copyOf(ctx.locals), List.copyOf(ctx.temps), List.copyOf(newBody),
                caller.visibility(), caller.attributes(), caller.returnsByRef());
    }

    // ---------------------------------------------------------------- statement rewriting

    private static List<Statement> rewriteStatements(List<Statement> stmts, boolean callerIsStatic, String callerReturnType,
                                                     InlineContext ctx, int depth, Set<Integer> active, BitSet defined) {
        List<Statement> out = new ArrayList<>(stmts.size());
        for (Statement s : stmts) {
            rewriteStatement(s, callerIsStatic, callerReturnType, ctx, depth, active, defined, out);
        }
        return out;
    }

    private static void rewriteStatement(Statement s, boolean callerIsStatic, String callerReturnType,
                                         InlineContext ctx, int depth, Set<Integer> active, BitSet defined,
                                         List<Statement> out) {
        switch (s) {
            case Region r -> {
                if (tryInlineRegionStatement(r, callerIsStatic, callerReturnType, ctx, depth, active, defined, out)) {
                    updateDefinedAfterAction(r.action(), defined);
                    return;
                }
                List<ReleaseTemp> addedTemps = new ArrayList<>();
                Action rewritten = rewriteAction(r.action(), callerIsStatic, ctx, depth, active, defined, addedTemps);
                ReleaseTemps norm = appendTemps(r.normal(), addedTemps);
                ReleaseTemps exc = appendTemps(r.exceptional(), addedTemps);
                out.add(new Region(r.at(), rewritten, norm, exc));
                updateDefinedAfterAction(rewritten, defined);
            }
            case Branch b -> {
                BitSet testDef = (BitSet) defined.clone();
                BitSet yesDef = (BitSet) defined.clone();
                BitSet noDef = (BitSet) defined.clone();
                List<Statement> yes = rewriteStatements(b.yes(), callerIsStatic, callerReturnType, ctx, depth, active, yesDef);
                List<Statement> no = rewriteStatements(b.no(), callerIsStatic, callerReturnType, ctx, depth, active, noDef);
                if (tryInlineBranchTest(b.test(), yes, no, callerIsStatic, ctx, depth, active, testDef, out)) {
                    yesDef.and(noDef);
                    defined.clear();
                    defined.or(yesDef);
                    return;
                }
                List<ReleaseTemp> addedTemps = new ArrayList<>();
                Expr cond = rewriteExpr(b.test().value(), true, callerIsStatic, ctx, depth, active, testDef, addedTemps);
                ReleaseTemps clean = appendTemps(b.test().cleanup(), addedTemps);
                out.add(new Branch(new Test(b.test().at(), cond, clean), yes, no));
                yesDef.and(noDef);
                defined.clear();
                defined.or(yesDef);
            }
            case Loop l -> {
                List<Statement> init = rewriteStatements(l.init(), callerIsStatic, callerReturnType, ctx, depth, active, defined);
                // Any CV unset inside loop body or step cannot be assumed defined across iterations.
                clearUnsetIn(l.body(), defined);
                clearUnsetIn(l.step(), defined);
                List<ReleaseTemp> addedTemps = new ArrayList<>();
                Expr cond = rewriteExpr(l.test().value(), true, callerIsStatic, ctx, depth, active, defined, addedTemps);
                Test test = new Test(l.test().at(), cond, appendTemps(l.test().cleanup(), addedTemps));
                BitSet bodyDef = (BitSet) defined.clone();
                List<Statement> body = rewriteStatements(l.body(), callerIsStatic, callerReturnType, ctx, depth, active, bodyDef);
                List<Statement> step = rewriteStatements(l.step(), callerIsStatic, callerReturnType, ctx, depth, active, bodyDef);
                out.add(new Loop(init, test, step, body));
            }
            case Each e -> {
                List<ReleaseTemp> addedTemps = new ArrayList<>();
                Expr src = rewriteExpr(e.source().value(), false, callerIsStatic, ctx, depth, active, defined, addedTemps);
                Test source = new Test(e.source().at(), src, appendTemps(e.source().cleanup(), addedTemps));
                clearUnsetIn(e.body(), defined);
                BitSet bodyDef = (BitSet) defined.clone();
                bodyDef.set(e.value());
                if (e.key() >= 0) bodyDef.set(e.key());
                List<Statement> body = rewriteStatements(e.body(), callerIsStatic, callerReturnType, ctx, depth, active, bodyDef);
                out.add(new Each(source, e.iterator(), e.key(), e.value(), body));
            }
            case TryCatch tc -> {
                BitSet tryDef = (BitSet) defined.clone();
                List<Statement> body = rewriteStatements(tc.body(), callerIsStatic, callerReturnType, ctx, depth, active, tryDef);
                BitSet catchDef = (BitSet) defined.clone();
                clearUnsetIn(tc.body(), catchDef);
                catchDef.set(tc.variable());
                List<Statement> handler = rewriteStatements(tc.handler(), callerIsStatic, callerReturnType, ctx, depth, active, catchDef);
                out.add(new TryCatch(tc.label(), tc.at(), body, tc.type(), tc.variable(), handler));
                tryDef.and(catchDef);
                defined.clear();
                defined.or(tryDef);
            }
            case Finally f -> {
                BitSet bodyDef = (BitSet) defined.clone();
                List<Statement> body = rewriteStatements(f.body(), callerIsStatic, callerReturnType, ctx, depth, active, bodyDef);
                BitSet cleanDef = (BitSet) defined.clone();
                clearUnsetIn(f.body(), cleanDef);
                List<Statement> cleanup = rewriteStatements(f.cleanup(), callerIsStatic, callerReturnType, ctx, depth, active, cleanDef);
                out.add(new Finally(body, cleanup, f.savedReturn()));
                defined.clear();
                defined.or(cleanDef);
            }
            case Mark _ -> { defined.clear(); out.add(s); }
            case Jump _, LoopExit _, ClassDeclaration _, FunctionDeclaration _ -> out.add(s);
        }
    }

    private static void updateDefinedAfterAction(Action a, BitSet defined) {
        switch (a) {
            case Write(int local, _) -> defined.set(local);
            case Bind(int local, _) -> defined.set(local);
            case Global(int local) -> defined.set(local);
            case StaticVar(int local, _) -> defined.set(local);
            case Unset(Read(int local), Expr key) when key == null -> defined.clear(local);
            default -> {}
        }
    }

    private static void clearUnsetIn(List<Statement> body, BitSet defined) {
        B1Analysis.walk(body, new B1Analysis.Visitor() {
            @Override public boolean action(Action a) {
                if (a instanceof Unset(Read(int id), Expr key) && key == null) defined.clear(id);
                return true;
            }
        });
    }

    /** Attempts statement-level inlining of a top-level call inside Return / Write / Evaluate. */
    private static boolean tryInlineRegionStatement(Region r, boolean callerIsStatic, String callerReturnType,
                                                    InlineContext ctx, int depth, Set<Integer> active, BitSet defined,
                                                    List<Statement> out) {
        Expr rootExpr;
        int writeTarget = -1;
        boolean isReturn = false;
        boolean callerCheckedReturn = false;
        boolean isEvaluate = false;
        switch (r.action()) {
            case Write(int local, Expr val) -> { rootExpr = val; writeTarget = local; }
            case Return(Expr val) -> {
                isReturn = true;
                if (val instanceof CheckedReturn(Expr inner, boolean missing)) {
                    if (missing) return false;
                    callerCheckedReturn = true;
                    rootExpr = inner;
                } else {
                    rootExpr = val;
                }
            }
            case Evaluate(Expr val) -> { rootExpr = val; isEvaluate = true; }
            default -> { return false; }
        }
        Call call = unwrapTopCall(rootExpr, ctx.loadedTemps);
        if (call == null) return false;
        IrFunction callee = resolveStaticTarget(call, ctx.cls, callerIsStatic);
        if (callee == null) return false;
        if (!calleeBasicEligible(callee, ctx.cls, depth + 1, active)) return false;

        // First rewrite any nested calls in arguments (bottom-up) into a temporary copy.
        int localMark = ctx.markLocals(), tempMark = ctx.markTemps(), budgetMark = ctx.markBudget();
        boolean prevChanged = ctx.changed;
        List<ReleaseTemp> argAddedTemps = new ArrayList<>();
        List<Argument> rewrittenArgs = new ArrayList<>(call.args().size());
        for (Argument arg : call.args()) {
            Expr v = rewriteExpr(arg.value(), false, callerIsStatic, ctx, depth, active, defined, argAddedTemps);
            rewrittenArgs.add(new Argument(arg.slot(), v, arg.bindVariable(), arg.unpack(), arg.name()));
        }
        Call callWithArgs = new Call(call.target(), rewrittenArgs, call.cleanup(), call.discardReturn(), call.at());
        if (!callSiteMatchesCallee(callWithArgs, callee, ctx.cvTypes, ctx.cls, ctx.tempTypes)) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false;
        }
        int cost = countNodes(effectiveBody(callee));
        if (cost > ctx.remainingBudget) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false;
        }
        // If this is a simple expression-inlineable callee, prefer expression-level inlining unless it has
        // multi-use computed arguments (where statement-level CV binding enables unboxed long/double).
        Expr singleExpr = extractSingleExpr(callee);
        if (singleExpr != null && !needsIntOverflowGuard(callee, ctx.cls)
                && canDirectSubstituteAll(callee, callWithArgs, singleExpr, ctx, defined)) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false; // let rewriteAction -> rewriteExpr perform clean direct-substitution expression inlining
        }
        if (!multiArgOrderSafe(callWithArgs, ctx, defined)) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false;
        }

        List<Statement> spliced = spliceCalleeStatements(
                callee, callWithArgs, r.at(), isReturn, callerCheckedReturn, writeTarget, isEvaluate, -1,
                callerReturnType, ctx, depth + 1, active, argAddedTemps);
        if (spliced == null) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false;
        }
        ctx.remainingBudget -= cost;
        ctx.changed = true;
        out.addAll(spliced);
        return true;
    }

    /** Attempts statement-level inlining of a top-level call inside Branch's condition (e.g. if ($this->has_filters())). */
    private static boolean tryInlineBranchTest(Test test, List<Statement> yes, List<Statement> no,
                                               boolean callerIsStatic, InlineContext ctx, int depth,
                                               Set<Integer> active, BitSet defined, List<Statement> out) {
        Expr cond = test.value();
        boolean negated = false;
        if (cond instanceof Not(Expr inner)) {
            negated = true;
            cond = inner;
        }
        Call call = unwrapTopCall(cond, ctx.loadedTemps);
        if (call == null) return false;
        IrFunction callee = resolveStaticTarget(call, ctx.cls, callerIsStatic);
        if (callee == null) return false;
        if (!calleeBasicEligible(callee, ctx.cls, depth + 1, active)) return false;

        // Only use statement-level inlining for Branch when callee is NOT directly expression-inlineable
        // and its return value is provably scalar (so retCv never needs cleanup after the test).
        Expr singleExpr = extractSingleExpr(callee);
        if (singleExpr != null) return false;
        if (!calleeReturnsScalar(callee, ctx.cls)) return false;

        int localMark = ctx.markLocals(), tempMark = ctx.markTemps(), budgetMark = ctx.markBudget();
        boolean prevChanged = ctx.changed;
        List<ReleaseTemp> argAddedTemps = new ArrayList<>();
        List<Argument> rewrittenArgs = new ArrayList<>(call.args().size());
        for (Argument arg : call.args()) {
            Expr v = rewriteExpr(arg.value(), false, callerIsStatic, ctx, depth, active, defined, argAddedTemps);
            rewrittenArgs.add(new Argument(arg.slot(), v, arg.bindVariable(), arg.unpack(), arg.name()));
        }
        Call callWithArgs = new Call(call.target(), rewrittenArgs, call.cleanup(), call.discardReturn(), call.at());
        if (!callSiteMatchesCallee(callWithArgs, callee, ctx.cvTypes, ctx.cls, ctx.tempTypes)
                || !multiArgOrderSafe(callWithArgs, ctx, defined)) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false;
        }
        int cost = countNodes(effectiveBody(callee));
        if (cost > ctx.remainingBudget) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false;
        }
        int retCv = ctx.addLocal("ret", TypeTag.UNKNOWN, true);
        List<Statement> spliced = spliceCalleeStatements(
                callee, callWithArgs, test.at(), false, false, -1, false, retCv,
                null, ctx, depth + 1, active, argAddedTemps);
        if (spliced == null) {
            ctx.rollback(localMark, tempMark, budgetMark);
            ctx.changed = prevChanged;
            return false;
        }
        ctx.remainingBudget -= cost;
        ctx.changed = true;
        out.addAll(spliced);
        Expr testExpr = negated ? new Not(new Read(retCv)) : new Read(retCv);
        out.add(new Branch(new Test(test.at(), testExpr, EMPTY_RELEASE), yes, no));
        return true;
    }

    private static boolean multiArgOrderSafe(Call call, InlineContext ctx, BitSet defined) {
        List<Argument> args = call.args();
        if (args.size() <= 1) return true;
        for (int i = 0; i < args.size() - 1; i++) {
            Expr a = args.get(i).value();
            if (!B1Analysis.uncounted(a, ctx.callerScalarCvs, ctx.cls.scalarMethods)) {
                for (int j = i + 1; j < args.size(); j++) {
                    if (!isPureNoThrow(args.get(j).value(), ctx, defined)) return false;
                }
            }
        }
        return true;
    }

    private static boolean isPureNoThrow(Expr e, InlineContext ctx, BitSet defined) {
        return switch (e) {
            case Literal _, This _ -> true;
            case Read(int id) -> defined.get(id) && !ctx.callerBoxable.get(id);
            case StoreTemp(_, Expr v) -> isPureNoThrow(v, ctx, defined);
            default -> false;
        };
    }

    private static List<Statement> spliceCalleeStatements(
            IrFunction callee, Call call, IrSourceSpan siteAt,
            boolean isReturn, boolean callerCheckedReturn, int writeTarget, boolean isEvaluate, int explicitRetCv,
            String callerReturnType, InlineContext ctx, int nextDepth, Set<Integer> active,
            List<ReleaseTemp> argAddedTemps) {
        int localCount = callee.locals().size();
        int paramCount = callee.params().size();
        int[] cvMap = new int[localCount];
        boolean[] cvIsScalar = new boolean[localCount];
        TypeTag[] calleeTypes = inferCvTypes(callee, ctx.cls);

        // Compute actual argument expressions and refine param scalarity/types from actual call args.
        Expr[] argExprs = new Expr[paramCount];
        for (int i = 0; i < paramCount; i++) {
            Expr argVal = i < call.args().size() ? call.args().get(i).value() : callee.params().get(i).defaultValue();
            argExprs[i] = argVal;
            TypeTag argTag = inferExprType(argVal, ctx.cvTypes, ctx.cls);
            if (argTag != TypeTag.UNKNOWN) calleeTypes[i] = argTag;
            boolean argScalar = B1Analysis.scalar(argVal, ctx.callerScalarCvs, ctx.cls.scalarMethods);
            cvIsScalar[i] = argScalar && !paramWrittenNonScalar(callee, i, ctx.cls);
            cvMap[i] = ctx.addLocal(callee.locals().get(i), calleeTypes[i], cvIsScalar[i]);
        }
        Set<Integer> calleeScalarCvs = inferScalarCvs(callee, B1Analysis.uses(callee), ctx.cls.scalarMethods, realBoxable(callee, ctx.cls));
        for (int i = paramCount; i < localCount; i++) {
            cvIsScalar[i] = calleeScalarCvs.contains(i);
            cvMap[i] = ctx.addLocal(callee.locals().get(i), calleeTypes[i], cvIsScalar[i]);
        }

        int tempCount = callee.temps().size();
        int[] tempMap = new int[tempCount];
        for (int i = 0; i < tempCount; i++) {
            tempMap[i] = ctx.addTemp(callee.temps().get(i));
        }

        boolean needsRetCv = !isEvaluate;
        boolean retIsScalar = calleeReturnsScalar(callee, ctx.cls);
        int retCv = explicitRetCv >= 0 ? explicitRetCv
                : needsRetCv ? ctx.addLocal("ret", exactTag(callee.returnType()), retIsScalar) : -1;

        List<Statement> result = new ArrayList<>();

        // 1. Bind arguments left-to-right into alpha-renamed param CVs.
        for (int i = 0; i < paramCount; i++) {
            List<ReleaseTemp> argClean = collectTempSlots(argExprs[i]);
            ReleaseTemps rt = argClean.isEmpty() ? EMPTY_RELEASE : new ReleaseTemps(List.copyOf(argClean));
            result.add(new Region(call.at(), new Write(cvMap[i], argExprs[i]), rt, rt));
        }
        List<Statement> calleeBody = effectiveBody(callee);
        // If callee can fall off the end without an explicit Return and caller needs a return value, initialize retCv = null.
        if (retCv >= 0 && !alwaysReturns(calleeBody)) {
            result.add(new Region(call.at(), new Write(retCv, new Literal(null)), EMPTY_RELEASE, EMPTY_RELEASE));
        }

        // 2. Alpha-rename callee body, replacing Return statements with Write(retCv, ...) + Jump(exitMark).
        String exitMark = ctx.nextMark();
        boolean[] usedExitMark = {false};
        List<Statement> renamedBody = alphaRenameStatements(
                calleeBody, cvMap, tempMap, retCv, isEvaluate, exitMark, usedExitMark);

        // 3. Recursively inline any nested calls inside the renamed callee body!
        Set<Integer> nextActive = new HashSet<>(active);
        nextActive.add(callee.id());
        BitSet calleeDef = new BitSet(ctx.locals.size());
        for (int i = 0; i < paramCount; i++) calleeDef.set(cvMap[i]);
        List<Statement> inlinedBody = rewriteStatements(
                renamedBody, callee.isStatic(), callerReturnType, ctx, nextDepth, nextActive, calleeDef);

        // 4. Verify NO uninlined non-intrinsic calls remain inside the inlined callee body (strict stack-trace guard!).
        if (containsUninlinedRiskyCall(inlinedBody, ctx)) {
            return null;
        }
        result.addAll(inlinedBody);

        if (usedExitMark[0]) {
            result.add(new Mark(exitMark));
        }

        // 4b. For pure :int/?int arithmetic callees that can 64-bit overflow to float, guard on !is_int(retCv)
        //     and invoke the original callee on the cold path so TypeError reports the exact callee frame.
        if (retCv >= 0 && needsIntOverflowGuard(callee, ctx.cls)) {
            Expr[] fbArgs = new Expr[call.args().size()];
            for (int i = 0; i < fbArgs.length; i++) fbArgs[i] = new Read(cvMap[i]);
            Call fallbackCall = buildOverflowFallbackCall(call, fbArgs, ctx);
            Call isInt = new Call(new Target(Dispatch.FUNCTION, "is_int", null, null),
                    List.of(new Argument(ctx.addTemp(TempKind.SEND), new Read(retCv), false)),
                    EMPTY_RELEASE, false, call.at());
            Action fbAction = ctx.cls.strictTypes
                    ? new Evaluate(fallbackCall)
                    : new Write(retCv, fallbackCall);
            result.add(new Branch(new Test(call.at(), new Not(isInt), EMPTY_RELEASE),
                    List.of(new Region(call.at(), fbAction, fallbackCall.cleanup(), fallbackCall.cleanup())),
                    List.of()));
        }

        // 5. Release non-scalar callee CVs in ascending CV order (exact PHP destruction timing!).
        for (int i = 0; i < localCount; i++) {
            if (!cvIsScalar[i]) {
                result.add(new Region(call.at(), new Unset(new Read(cvMap[i]), null), EMPTY_RELEASE, EMPTY_RELEASE));
            }
        }

        // 6. Deliver result to caller action.
        if (explicitRetCv >= 0 || isEvaluate) {
            // Branch caller reads explicitRetCv; Evaluate discards result.
        } else if (writeTarget >= 0) {
            result.add(new Region(siteAt, new Write(writeTarget, new Read(retCv)), EMPTY_RELEASE, EMPTY_RELEASE));
            if (!retIsScalar) {
                result.add(new Region(siteAt, new Unset(new Read(retCv), null), EMPTY_RELEASE, EMPTY_RELEASE));
            }
        } else if (isReturn) {
            Expr retVal = callerCheckedReturn ? new CheckedReturn(new Read(retCv), false) : new Read(retCv);
            result.add(new Region(siteAt, new Return(retVal), EMPTY_RELEASE, EMPTY_RELEASE));
        }
        return result;
    }

    private static boolean containsUninlinedRiskyCall(List<Statement> body, InlineContext ctx) {
        boolean[] risky = {false};
        B1Analysis.walk(body, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) {
                if (e instanceof Call call && !ctx.overflowFallbacks.contains(call)
                        && !isSafePureBuiltinCall(call, ctx.cvTypes, ctx.cls)) {
                    risky[0] = true;
                    return false;
                }
                return true;
            }
        });
        return risky[0];
    }

    private static Call buildOverflowFallbackCall(Call original, Expr[] argValues, InlineContext ctx) {
        Target origTarget = original.target();
        Expr cleanRecv = origTarget.kind() == Dispatch.METHOD ? new This() : new Literal("self");
        Target cleanTarget = new Target(origTarget.kind(), origTarget.name(), cleanRecv, null);
        List<Argument> args = new ArrayList<>(argValues.length);
        List<ReleaseTemp> cleanSlots = new ArrayList<>(argValues.length);
        for (Expr v : argValues) {
            int slot = ctx.addTemp(TempKind.SEND);
            args.add(new Argument(slot, v, false));
            cleanSlots.add(new ReleaseTemp(slot));
        }
        ReleaseTemps cleanup = cleanSlots.isEmpty() ? EMPTY_RELEASE : new ReleaseTemps(List.copyOf(cleanSlots));
        Call fb = new Call(cleanTarget, List.copyOf(args), cleanup, false, original.at());
        ctx.overflowFallbacks.add(fb);
        return fb;
    }

    // ---------------------------------------------------------------- expression rewriting & expression-level inlining

    private static Action rewriteAction(Action a, boolean callerIsStatic, InlineContext ctx, int depth,
                                        Set<Integer> active, BitSet defined, List<ReleaseTemp> addedTemps) {
        return switch (a) {
            case Write(int local, Expr val) -> new Write(local, rewriteExpr(val, true, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Return(Expr val) -> {
                if (val == null) yield a;
                if (val instanceof CheckedReturn(Expr inner, boolean missing)) {
                    if (missing) yield a;
                    yield new Return(new CheckedReturn(rewriteExpr(inner, true, callerIsStatic, ctx, depth, active, defined, addedTemps), false));
                }
                yield new Return(rewriteExpr(val, true, callerIsStatic, ctx, depth, active, defined, addedTemps));
            }
            case Evaluate(Expr val) -> new Evaluate(rewriteExpr(val, true, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Echo(Expr val) -> new Echo(rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Raise(Expr val) -> new Raise(rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case WriteProperty(Expr recv, String name, Expr val) -> new WriteProperty(
                    rewriteExpr(recv, false, callerIsStatic, ctx, depth, active, defined, addedTemps), name,
                    rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case WriteNamedProperty(Expr recv, Expr name, Expr val) -> new WriteNamedProperty(
                    rewriteExpr(recv, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(name, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case WriteDim(Expr root, List<Expr> keys, Expr val) -> {
                Expr newRoot = rewriteExpr(root, false, callerIsStatic, ctx, depth, active, defined, addedTemps);
                List<Expr> newKeys = new ArrayList<>(keys.size());
                for (Expr k : keys) newKeys.add(k == null ? null : rewriteExpr(k, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
                Expr newVal = rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps);
                yield new WriteDim(newRoot, java.util.Collections.unmodifiableList(newKeys), newVal);
            }
            case CoalesceDim(int local, Expr key, Expr val) -> new CoalesceDim(local,
                    rewriteExpr(key, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Unset(Expr root, Expr key) -> new Unset(
                    rewriteExpr(root, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    key == null ? null : rewriteExpr(key, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case WriteStatic(StaticProperty place, Expr val) -> new WriteStatic(
                    (StaticProperty) rewriteExpr(place, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case WriteGlobal(Expr name, Expr val, boolean local) -> new WriteGlobal(
                    rewriteExpr(name, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps), local);
            case Bind _, BindRef _, Global _, StaticVar _ -> a;
        };
    }

    private static Expr rewriteExpr(Expr e, boolean atStatementRoot, boolean callerIsStatic, InlineContext ctx,
                                    int depth, Set<Integer> active, BitSet defined, List<ReleaseTemp> addedTemps) {
        if (e == null) return null;
        // Handle StoreTemp(resSlot, Call(...)) so we can unwrap dead StoreTemp at statement root when safe.
        if (e instanceof StoreTemp(int resId, Call call)) {
            Expr inlined = tryInlineCallExpr(call, callerIsStatic, ctx, depth, active, defined, addedTemps);
            if (inlined != null) {
                if (atStatementRoot && !ctx.loadedTemps.contains(resId) && !B1Analysis.owned(inlined)
                        && !(inlined instanceof Prepared)) {
                    return inlined;
                }
                return new StoreTemp(resId, inlined);
            }
            return new StoreTemp(resId, rewriteCallArgs(call, callerIsStatic, ctx, depth, active, defined, addedTemps));
        }
        if (e instanceof Call call) {
            Expr inlined = tryInlineCallExpr(call, callerIsStatic, ctx, depth, active, defined, addedTemps);
            if (inlined != null) return inlined;
            return rewriteCallArgs(call, callerIsStatic, ctx, depth, active, defined, addedTemps);
        }
        return switch (e) {
            case Binary(Operator op, Expr l, Expr r) -> new Binary(op,
                    rewriteExpr(l, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(r, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Not(Expr v) -> new Not(rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case BitNot(Expr v) -> new BitNot(rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case IsSet(Expr v) -> new IsSet(rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Cast(Expr v, boolean str) -> new Cast(rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps), str);
            case Convert(Expr v, String t) -> new Convert(rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps), t);
            case Choose(Expr t, Expr y, Expr n) -> new Choose(
                    rewriteExpr(t, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(y, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(n, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case StoreTemp(int id, Expr v) -> new StoreTemp(id, rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Prepared(List<StoreTemp> ops, Expr res) -> {
                List<StoreTemp> newOps = new ArrayList<>(ops.size());
                for (StoreTemp op : ops) {
                    newOps.add((StoreTemp) rewriteExpr(op, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
                }
                yield new Prepared(List.copyOf(newOps), rewriteExpr(res, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            }
            case Property(Expr recv, String name) -> new Property(
                    rewriteExpr(recv, false, callerIsStatic, ctx, depth, active, defined, addedTemps), name);
            case QuietProperty(Expr recv, String name) -> new QuietProperty(
                    rewriteExpr(recv, false, callerIsStatic, ctx, depth, active, defined, addedTemps), name);
            case NamedProperty(Expr recv, Expr name, boolean q) -> new NamedProperty(
                    rewriteExpr(recv, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(name, false, callerIsStatic, ctx, depth, active, defined, addedTemps), q);
            case Dim(Expr base, Expr key, boolean q) -> new Dim(
                    rewriteExpr(base, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(key, false, callerIsStatic, ctx, depth, active, defined, addedTemps), q);
            case ListDim(Expr base, Expr key) -> new ListDim(
                    rewriteExpr(base, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(key, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Assign(int local, Expr val) -> new Assign(local, rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Update(int local, Binary val) -> new Update(local, (Binary) rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case ArrayValue(List<Item> items) -> {
                List<Item> newItems = new ArrayList<>(items.size());
                for (Item item : items) {
                    newItems.add(new Item(
                            rewriteExpr(item.key(), false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                            rewriteExpr(item.value(), false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                            item.unpack()));
                }
                yield new ArrayValue(List.copyOf(newItems));
            }
            case InstanceOf(Expr v, String cn, Expr dc) -> new InstanceOf(
                    rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps), cn,
                    rewriteExpr(dc, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case ClassConstant(Expr cls, String name, Expr dyn) -> new ClassConstant(
                    rewriteExpr(cls, false, callerIsStatic, ctx, depth, active, defined, addedTemps), name,
                    rewriteExpr(dyn, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case Clone(Expr v) -> new Clone(rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case CheckedReturn(Expr v, boolean m) -> new CheckedReturn(
                    rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps), m);
            case Silence(Expr v) -> e; // keep @-silenced calls untouched to preserve error_reporting frame boundaries
            case Match(Expr subj, List<MatchArm> arms, Expr def, IrSourceSpan errAt) -> {
                Expr newSubj = rewriteExpr(subj, false, callerIsStatic, ctx, depth, active, defined, addedTemps);
                List<MatchArm> newArms = new ArrayList<>(arms.size());
                for (MatchArm arm : arms) {
                    List<Expr> conds = new ArrayList<>(arm.conditions().size());
                    for (Expr cond : arm.conditions()) conds.add(rewriteExpr(cond, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
                    newArms.add(new MatchArm(conds, arm.conditionLines(),
                            rewriteExpr(arm.body(), false, callerIsStatic, ctx, depth, active, defined, addedTemps)));
                }
                yield new Match(newSubj, newArms, rewriteExpr(def, false, callerIsStatic, ctx, depth, active, defined, addedTemps), errAt);
            }
            case Nullsafe(StoreTemp obj, Expr chain, boolean isset) -> new Nullsafe(
                    (StoreTemp) rewriteExpr(obj, false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    rewriteExpr(chain, false, callerIsStatic, ctx, depth, active, defined, addedTemps), isset);
            case ThrowExpr(Expr v, IrSourceSpan at) -> new ThrowExpr(
                    rewriteExpr(v, false, callerIsStatic, ctx, depth, active, defined, addedTemps), at);
            case AssignAction(Action w) -> new AssignAction(rewriteAction(w, callerIsStatic, ctx, depth, active, defined, addedTemps));
            case UpdatePlace(Expr root, List<Expr> keys, Operator op, Expr val) -> {
                List<Expr> newKeys = new ArrayList<>(keys.size());
                for (Expr k : keys) newKeys.add(k == null ? null : rewriteExpr(k, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
                yield new UpdatePlace(root, java.util.Collections.unmodifiableList(newKeys), op,
                        rewriteExpr(val, false, callerIsStatic, ctx, depth, active, defined, addedTemps));
            }
            case StaticProperty p -> p.isDynamic() ? new StaticProperty(p.owner(),
                    rewriteExpr(p.dynamicOwner(), false, callerIsStatic, ctx, depth, active, defined, addedTemps), p.name(),
                    rewriteExpr(p.dynamicName(), false, callerIsStatic, ctx, depth, active, defined, addedTemps), p.quiet()) : p;
            case Literal _, Read _, QuietRead _, This _, LoadTemp _, Increment _, IncrementPlace _, Allocate _,
                 DynamicAllocate _, Closure _, Forward _, Eval _, Include _, GlobalVar _, Constant _,
                 PassedArguments _, ByReference _, CoalesceAssign _, MatchError _, CallableConvert _,
                 ConstNew _, Yield _ -> e;
            case Call _ -> throw new IllegalStateException("handled above");
        };
    }

    private static Call rewriteCallArgs(Call call, boolean callerIsStatic, InlineContext ctx, int depth,
                                        Set<Integer> active, BitSet defined, List<ReleaseTemp> addedTemps) {
        Target t = call.target();
        Target newTarget = new Target(t.kind(), t.name(),
                rewriteExpr(t.receiver(), false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                rewriteExpr(t.dynamicName(), false, callerIsStatic, ctx, depth, active, defined, addedTemps));
        List<Argument> newArgs = new ArrayList<>(call.args().size());
        for (Argument arg : call.args()) {
            newArgs.add(new Argument(arg.slot(),
                    rewriteExpr(arg.value(), false, callerIsStatic, ctx, depth, active, defined, addedTemps),
                    arg.bindVariable(), arg.unpack(), arg.name()));
        }
        return new Call(newTarget, List.copyOf(newArgs), call.cleanup(), call.discardReturn(), call.at());
    }

    /** Attempts expression-level inlining of a single-expression callee. */
    private static Expr tryInlineCallExpr(Call call, boolean callerIsStatic, InlineContext ctx, int depth,
                                          Set<Integer> active, BitSet defined, List<ReleaseTemp> addedTemps) {
        IrFunction callee = resolveStaticTarget(call, ctx.cls, callerIsStatic);
        if (callee == null) return null;
        Expr bodyExpr = extractSingleExpr(callee);
        if (bodyExpr == null) return null;
        if (mutatesAnyParam(bodyExpr, callee.params().size())) return null;
        if (!calleeBasicEligible(callee, ctx.cls, depth + 1, active)) return null;

        int localMark = ctx.markLocals(), tempMark = ctx.markTemps(), budgetMark = ctx.markBudget();
        int addedMark = addedTemps.size();
        boolean prevChanged = ctx.changed;

        List<Argument> rewrittenArgs = new ArrayList<>(call.args().size());
        for (Argument arg : call.args()) {
            Expr v = rewriteExpr(arg.value(), false, callerIsStatic, ctx, depth, active, defined, addedTemps);
            rewrittenArgs.add(new Argument(arg.slot(), v, arg.bindVariable(), arg.unpack(), arg.name()));
        }
        Call callWithArgs = new Call(call.target(), rewrittenArgs, call.cleanup(), call.discardReturn(), call.at());
        if (!callSiteMatchesCallee(callWithArgs, callee, ctx.cvTypes, ctx.cls, ctx.tempTypes)) {
            rollbackExpr(ctx, localMark, tempMark, budgetMark, addedTemps, addedMark, prevChanged);
            return null;
        }
        int cost = countExprNodes(bodyExpr);
        if (cost > ctx.remainingBudget) {
            rollbackExpr(ctx, localMark, tempMark, budgetMark, addedTemps, addedMark, prevChanged);
            return null;
        }

        // Alpha-rename callee temps in bodyExpr.
        int[] tempMap = new int[callee.temps().size()];
        for (int i = 0; i < tempMap.length; i++) {
            tempMap[i] = ctx.addTemp(callee.temps().get(i));
        }
        Expr renamedBody = alphaRenameExprTemps(bodyExpr, tempMap);
        List<ReleaseTemp> calleeBodyTemps = collectTempSlots(renamedBody);

        // Bind or directly substitute parameters.
        boolean overflowGuard = needsIntOverflowGuard(callee, ctx.cls);
        int paramCount = callee.params().size();
        Expr[] argExprs = new Expr[paramCount];
        for (int i = 0; i < paramCount; i++) {
            argExprs[i] = i < callWithArgs.args().size()
                    ? callWithArgs.args().get(i).value()
                    : callee.params().get(i).defaultValue();
        }
        List<StoreTemp> argBinds = new ArrayList<>();
        Expr[] boundArgRefs = new Expr[paramCount];
        Expr substituted;
        if (paramCount == 0) {
            substituted = renamedBody;
        } else if (!overflowGuard && canDirectSubstituteAll(callee, callWithArgs, renamedBody, ctx, defined)) {
            substituted = substituteParams(renamedBody, argExprs);
        } else {
            // Evaluate all non-literal arguments left-to-right into fresh VALUE temps via Prepared.
            for (int i = 0; i < paramCount; i++) {
                if (argExprs[i] instanceof Literal || argExprs[i] instanceof This) {
                    boundArgRefs[i] = argExprs[i];
                } else {
                    int tId = ctx.addTemp(TempKind.VALUE);
                    ctx.loadedTemps.add(tId);
                    TypeTag argTag = inferExprType(argExprs[i], ctx.cvTypes, ctx.cls, ctx.tempTypes);
                    if (argTag != TypeTag.UNKNOWN) ctx.tempTypes.put(tId, argTag);
                    argBinds.add(new StoreTemp(tId, argExprs[i]));
                    addedTemps.add(new ReleaseTemp(tId));
                    boundArgRefs[i] = new LoadTemp(tId);
                }
            }
            Expr bodyWithLoads = substituteParams(renamedBody, boundArgRefs);
            substituted = overflowGuard ? bodyWithLoads
                    : (argBinds.isEmpty() ? bodyWithLoads : new Prepared(List.copyOf(argBinds), bodyWithLoads));
        }

        // Recursively inline any nested calls inside the substituted expression.
        Set<Integer> nextActive = new HashSet<>(active);
        nextActive.add(callee.id());
        Expr inlined = rewriteExpr(substituted, false, callee.isStatic(), ctx, depth + 1, nextActive, defined, addedTemps);

        // Strict stack-trace guard: abort if any non-intrinsic call inside callee failed to inline.
        boolean[] risky = {false};
        B1Analysis.walk(inlined, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) {
                if (e instanceof Call c && !ctx.overflowFallbacks.contains(c)
                        && !isSafePureBuiltinCall(c, ctx.cvTypes, ctx.cls)) {
                    risky[0] = true;
                    return false;
                }
                return true;
            }
        });
        if (risky[0]) {
            rollbackExpr(ctx, localMark, tempMark, budgetMark, addedTemps, addedMark, prevChanged);
            return null;
        }
        if (overflowGuard) {
            int resTemp = ctx.addTemp(TempKind.VALUE);
            ctx.loadedTemps.add(resTemp);
            addedTemps.add(new ReleaseTemp(resTemp));
            List<StoreTemp> allBinds = new ArrayList<>(argBinds.size() + 1);
            allBinds.addAll(argBinds);
            allBinds.add(new StoreTemp(resTemp, inlined));
            Expr[] fbArgs = new Expr[callWithArgs.args().size()];
            for (int i = 0; i < fbArgs.length; i++) fbArgs[i] = boundArgRefs[i];
            Call fallbackCall = buildOverflowFallbackCall(callWithArgs, fbArgs, ctx);
            int fbTemp = ctx.addTemp(TempKind.VALUE);
            addedTemps.add(new ReleaseTemp(fbTemp));
            Call isInt = new Call(new Target(Dispatch.FUNCTION, "is_int", null, null),
                    List.of(new Argument(ctx.addTemp(TempKind.SEND), new LoadTemp(resTemp), false)),
                    EMPTY_RELEASE, false, call.at());
            inlined = new Prepared(List.copyOf(allBinds),
                    new Choose(isInt, new LoadTemp(resTemp), new StoreTemp(fbTemp, fallbackCall)));
        }
        addedTemps.addAll(calleeBodyTemps);
        ctx.remainingBudget -= cost;
        ctx.changed = true;
        return inlined;
    }

    private static void rollbackExpr(InlineContext ctx, int localMark, int tempMark, int budgetMark,
                                     List<ReleaseTemp> addedTemps, int addedMark, boolean prevChanged) {
        ctx.rollback(localMark, tempMark, budgetMark);
        while (addedTemps.size() > addedMark) addedTemps.remove(addedTemps.size() - 1);
        ctx.changed = prevChanged;
    }

    /** Extracts a single expression from a trivial return / if-return-else-return / empty callee, or null. */
    private static Expr extractSingleExpr(IrFunction callee) {
        if (callee.locals().size() != callee.params().size()) return null;
        List<Statement> body = effectiveBody(callee);
        if (body.isEmpty()) return new Literal(null);
        if (body.size() == 1) {
            Statement s = body.getFirst();
            if (s instanceof Region r && r.action() instanceof Return(Expr val)) {
                return unwrapCalleeReturn(val);
            }
            if (s instanceof Branch b && b.yes().size() == 1 && b.no().size() == 1
                    && b.yes().getFirst() instanceof Region rYes && rYes.action() instanceof Return(Expr yVal)
                    && b.no().getFirst() instanceof Region rNo && rNo.action() instanceof Return(Expr nVal)) {
                return new Choose(b.test().value(), unwrapCalleeReturn(yVal), unwrapCalleeReturn(nVal));
            }
        }
        if (body.size() == 2 && body.get(0) instanceof Branch b && b.no().isEmpty() && b.yes().size() == 1
                && b.yes().getFirst() instanceof Region rYes && rYes.action() instanceof Return(Expr yVal)
                && body.get(1) instanceof Region rNo && rNo.action() instanceof Return(Expr nVal)) {
            return new Choose(b.test().value(), unwrapCalleeReturn(yVal), unwrapCalleeReturn(nVal));
        }
        return null;
    }

    private static Expr unwrapCalleeReturn(Expr val) {
        if (val == null) return new Literal(null);
        if (val instanceof CheckedReturn(Expr inner, _)) return inner == null ? new Literal(null) : inner;
        return val;
    }

    /** Whether every parameter of callee can be directly substituted into bodyExpr preserving PHP evaluation order. */
    private static boolean canDirectSubstituteAll(IrFunction callee, Call call, Expr bodyExpr, InlineContext ctx,
                                                  BitSet defined) {
        int paramCount = callee.params().size();
        if (paramCount == 0) return true;
        int[] uses = new int[paramCount];
        boolean[] conditionalUse = new boolean[paramCount];
        List<Integer> evalOrder = new ArrayList<>();
        boolean[] sideEffectBeforeUse = {false};
        analyzeParamUses(bodyExpr, paramCount, false, uses, conditionalUse, evalOrder, sideEffectBeforeUse);

        Expr[] argExprs = new Expr[paramCount];
        for (int i = 0; i < paramCount; i++) {
            argExprs[i] = i < call.args().size() ? call.args().get(i).value() : callee.params().get(i).defaultValue();
        }
        // Track whether any non-trivial arg has side effects that could conflict with another arg.
        int lastNonPureOrder = -1;
        for (int i = 0; i < paramCount; i++) {
            Expr a = argExprs[i];
            if (a instanceof Literal || a instanceof This) continue;
            if (a instanceof Read(int callerCv) && !ctx.callerBoxable.get(callerCv)
                    && defined.get(callerCv)
                    && !writesAnyCv(call, callerCv) && !writesAnyCvExpr(bodyExpr, callerCv)) {
                continue;
            }
            // Non-scalar borrowed argument followed by another argument/effect must be retained in a temp first.
            if (!(a instanceof StoreTemp) && !B1Analysis.uncounted(a, ctx.callerScalarCvs, ctx.cls.scalarMethods)
                    && (i + 1 < paramCount || sideEffectBeforeUse[0])) {
                return false;
            }
            // General expression: must be used EXACTLY once, unconditionally, in strict left-to-right order,
            // and before any side effect in bodyExpr.
            if (uses[i] != 1 || conditionalUse[i] || sideEffectBeforeUse[0]) return false;
            int pos = evalOrder.indexOf(i);
            if (pos <= lastNonPureOrder) return false;
            lastNonPureOrder = pos;
        }
        return true;
    }

    private static void analyzeParamUses(Expr e, int paramCount, boolean conditional, int[] uses,
                                         boolean[] conditionalUse, List<Integer> order, boolean[] sideEffect) {
        if (e == null) return;
        switch (e) {
            case Read(int id) -> {
                if (id < paramCount) {
                    uses[id]++;
                    if (conditional) conditionalUse[id] = true;
                    order.add(id);
                }
            }
            case QuietRead(int id) -> {
                if (id < paramCount) {
                    uses[id]++;
                    if (conditional) conditionalUse[id] = true;
                    order.add(id);
                }
            }
            case Binary b -> {
                if (b.op() == Operator.AND || b.op() == Operator.OR || b.preservesValue()) {
                    analyzeParamUses(b.left(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                    analyzeParamUses(b.right(), paramCount, true, uses, conditionalUse, order, sideEffect);
                } else {
                    analyzeParamUses(b.left(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                    analyzeParamUses(b.right(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                }
            }
            case Choose c -> {
                analyzeParamUses(c.test(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                analyzeParamUses(c.yes(), paramCount, true, uses, conditionalUse, order, sideEffect);
                analyzeParamUses(c.no(), paramCount, true, uses, conditionalUse, order, sideEffect);
            }
            case StoreTemp(_, Expr v) -> analyzeParamUses(v, paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case Prepared(List<StoreTemp> ops, Expr res) -> {
                for (StoreTemp op : ops) analyzeParamUses(op, paramCount, conditional, uses, conditionalUse, order, sideEffect);
                analyzeParamUses(res, paramCount, conditional, uses, conditionalUse, order, sideEffect);
            }
            case Property p -> analyzeParamUses(p.receiver(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case QuietProperty p -> analyzeParamUses(p.receiver(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case Dim d -> {
                analyzeParamUses(d.base(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                analyzeParamUses(d.key(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            }
            case IsSet i -> analyzeParamUses(i.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case Not n -> analyzeParamUses(n.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case BitNot n -> analyzeParamUses(n.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case Cast c -> analyzeParamUses(c.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case Convert c -> analyzeParamUses(c.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            case InstanceOf i -> {
                analyzeParamUses(i.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                analyzeParamUses(i.dynamicClass(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
            }
            case ArrayValue a -> {
                for (Item item : a.items()) {
                    analyzeParamUses(item.key(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                    analyzeParamUses(item.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                }
            }
            case Call call -> {
                analyzeParamUses(call.target().receiver(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                for (Argument arg : call.args()) {
                    analyzeParamUses(arg.value(), paramCount, conditional, uses, conditionalUse, order, sideEffect);
                }
                sideEffect[0] = true;
            }
            case Assign _, Update _, Increment _ -> sideEffect[0] = true;
            case Literal _, This _, LoadTemp _, Constant _, ClassConstant _ -> {}
            default -> sideEffect[0] = true;
        }
    }

    private static boolean mutatesAnyParam(Expr e, int paramCount) {
        if (paramCount == 0) return false;
        boolean[] mutated = {false};
        B1Analysis.walk(e, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr x) {
                if ((x instanceof Assign(int id, _) && id < paramCount)
                        || (x instanceof Update(int id2, _) && id2 < paramCount)
                        || (x instanceof Increment(int id3, _, _) && id3 < paramCount)) {
                    mutated[0] = true;
                    return false;
                }
                return true;
            }
        });
        return mutated[0];
    }

    private static boolean writesAnyCv(Call call, int cv) {
        for (Argument arg : call.args()) {
            if (writesAnyCvExpr(arg.value(), cv)) return true;
        }
        return false;
    }

    private static boolean writesAnyCvExpr(Expr e, int cv) {
        boolean[] writes = {false};
        B1Analysis.walk(e, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr x) {
                if ((x instanceof Assign(int id, _) && id == cv)
                        || (x instanceof Update(int id2, _) && id2 == cv)
                        || (x instanceof Increment(int id3, _, _) && id3 == cv)) {
                    writes[0] = true;
                    return false;
                }
                return true;
            }
        });
        return writes[0];
    }

    private static Expr substituteParams(Expr e, Expr[] replacements) {
        if (e == null) return null;
        return switch (e) {
            case Read(int id) -> id < replacements.length ? replacements[id] : e;
            case QuietRead(int id) -> id < replacements.length ? replacements[id] : e;
            case Binary(Operator op, Expr l, Expr r) -> new Binary(op,
                    substituteParams(l, replacements), substituteParams(r, replacements));
            case Not(Expr v) -> new Not(substituteParams(v, replacements));
            case BitNot(Expr v) -> new BitNot(substituteParams(v, replacements));
            case IsSet(Expr v) -> new IsSet(substituteParams(v, replacements));
            case Cast(Expr v, boolean s) -> new Cast(substituteParams(v, replacements), s);
            case Convert(Expr v, String t) -> new Convert(substituteParams(v, replacements), t);
            case Choose(Expr t, Expr y, Expr n) -> new Choose(
                    substituteParams(t, replacements), substituteParams(y, replacements), substituteParams(n, replacements));
            case StoreTemp(int id, Expr v) -> new StoreTemp(id, substituteParams(v, replacements));
            case Prepared(List<StoreTemp> ops, Expr res) -> {
                List<StoreTemp> newOps = new ArrayList<>(ops.size());
                for (StoreTemp op : ops) newOps.add((StoreTemp) substituteParams(op, replacements));
                yield new Prepared(List.copyOf(newOps), substituteParams(res, replacements));
            }
            case Property(Expr recv, String name) -> new Property(substituteParams(recv, replacements), name);
            case QuietProperty(Expr recv, String name) -> new QuietProperty(substituteParams(recv, replacements), name);
            case Dim(Expr base, Expr key, boolean q) -> new Dim(
                    substituteParams(base, replacements), substituteParams(key, replacements), q);
            case ArrayValue(List<Item> items) -> {
                List<Item> out = new ArrayList<>(items.size());
                for (Item item : items) {
                    out.add(new Item(substituteParams(item.key(), replacements),
                            substituteParams(item.value(), replacements), item.unpack()));
                }
                yield new ArrayValue(List.copyOf(out));
            }
            case InstanceOf(Expr v, String cn, Expr dc) -> new InstanceOf(
                    substituteParams(v, replacements), cn, substituteParams(dc, replacements));
            case ClassConstant(Expr cls, String name, Expr dyn) -> new ClassConstant(
                    substituteParams(cls, replacements), name, substituteParams(dyn, replacements));
            case Call call -> {
                Target t = call.target();
                Target nt = new Target(t.kind(), t.name(),
                        substituteParams(t.receiver(), replacements), substituteParams(t.dynamicName(), replacements));
                List<Argument> na = new ArrayList<>(call.args().size());
                for (Argument arg : call.args()) {
                    Expr newVal = substituteParams(arg.value(), replacements);
                    na.add(new Argument(arg.slot(), newVal, arg.bindVariable() && isAddressableSimple(newVal),
                            arg.unpack(), arg.name()));
                }
                yield new Call(nt, List.copyOf(na), call.cleanup(), call.discardReturn(), call.at());
            }
            case Literal _, This _, LoadTemp _, Constant _ -> e;
            default -> e;
        };
    }

    private static boolean isAddressableSimple(Expr e) {
        return e instanceof Read || e instanceof Property || e instanceof Dim;
    }

    // ---------------------------------------------------------------- alpha-renaming

    private static List<Statement> alphaRenameStatements(List<Statement> body, int[] cvMap, int[] tempMap,
                                                         int retCv, boolean isEvaluate, String exitMark,
                                                         boolean[] usedExitMark) {
        List<Statement> out = new ArrayList<>(body.size());
        for (Statement s : body) {
            switch (s) {
                case Region r -> {
                    ReleaseTemps norm = remapRelease(r.normal(), tempMap);
                    ReleaseTemps exc = remapRelease(r.exceptional(), tempMap);
                    if (r.action() instanceof Return(Expr val)) {
                        Expr unwrapped = unwrapCalleeReturn(val);
                        Expr mapped = alphaRenameExpr(unwrapped, cvMap, tempMap);
                        if (isEvaluate) {
                            if (!(mapped instanceof Literal || mapped instanceof Read || mapped instanceof This)) {
                                out.add(new Region(r.at(), new Evaluate(mapped), norm, exc));
                            } else if (!norm.slots().isEmpty() || !exc.slots().isEmpty()) {
                                out.add(new Region(r.at(), new Evaluate(new Literal(null)), norm, exc));
                            }
                        } else {
                            out.add(new Region(r.at(), new Write(retCv, mapped), norm, exc));
                        }
                        usedExitMark[0] = true;
                        out.add(new Jump(exitMark));
                    } else {
                        Action mappedAction = alphaRenameAction(r.action(), cvMap, tempMap);
                        out.add(new Region(r.at(), mappedAction, norm, exc));
                    }
                }
                case Branch b -> {
                    Test t = new Test(b.test().at(), alphaRenameExpr(b.test().value(), cvMap, tempMap),
                            remapRelease(b.test().cleanup(), tempMap));
                    out.add(new Branch(t,
                            alphaRenameStatements(b.yes(), cvMap, tempMap, retCv, isEvaluate, exitMark, usedExitMark),
                            alphaRenameStatements(b.no(), cvMap, tempMap, retCv, isEvaluate, exitMark, usedExitMark)));
                }
                case Loop l -> {
                    Test t = new Test(l.test().at(), alphaRenameExpr(l.test().value(), cvMap, tempMap),
                            remapRelease(l.test().cleanup(), tempMap));
                    out.add(new Loop(
                            alphaRenameStatements(l.init(), cvMap, tempMap, retCv, isEvaluate, exitMark, usedExitMark),
                            t,
                            alphaRenameStatements(l.step(), cvMap, tempMap, retCv, isEvaluate, exitMark, usedExitMark),
                            alphaRenameStatements(l.body(), cvMap, tempMap, retCv, isEvaluate, exitMark, usedExitMark)));
                }
                case Each e -> {
                    Test src = new Test(e.source().at(), alphaRenameExpr(e.source().value(), cvMap, tempMap),
                            remapRelease(e.source().cleanup(), tempMap));
                    out.add(new Each(src, tempMap[e.iterator()], e.key() < 0 ? -1 : cvMap[e.key()], cvMap[e.value()],
                            alphaRenameStatements(e.body(), cvMap, tempMap, retCv, isEvaluate, exitMark, usedExitMark)));
                }
                case LoopExit _ -> out.add(s);
                default -> throw new IllegalStateException("unexpected statement in inlined callee: " + s);
            }
        }
        return out;
    }

    private static Action alphaRenameAction(Action a, int[] cvMap, int[] tempMap) {
        return switch (a) {
            case Write(int local, Expr val) -> new Write(cvMap[local], alphaRenameExpr(val, cvMap, tempMap));
            case Evaluate(Expr val) -> new Evaluate(alphaRenameExpr(val, cvMap, tempMap));
            case Echo(Expr val) -> new Echo(alphaRenameExpr(val, cvMap, tempMap));
            case WriteProperty(Expr recv, String name, Expr val) -> new WriteProperty(
                    alphaRenameExpr(recv, cvMap, tempMap), name, alphaRenameExpr(val, cvMap, tempMap));
            default -> throw new IllegalStateException("unexpected action in inlined callee: " + a);
        };
    }

    private static Expr alphaRenameExpr(Expr e, int[] cvMap, int[] tempMap) {
        if (e == null) return null;
        return switch (e) {
            case Read(int id) -> new Read(cvMap[id]);
            case QuietRead(int id) -> new QuietRead(cvMap[id]);
            case Increment(int id, boolean up, boolean prefix) -> new Increment(cvMap[id], up, prefix);
            case Assign(int id, Expr val) -> new Assign(cvMap[id], alphaRenameExpr(val, cvMap, tempMap));
            case Update(int id, Binary val) -> new Update(cvMap[id], (Binary) alphaRenameExpr(val, cvMap, tempMap));
            case StoreTemp(int id, Expr val) -> new StoreTemp(tempMap[id], alphaRenameExpr(val, cvMap, tempMap));
            case LoadTemp(int id) -> new LoadTemp(tempMap[id]);
            case Prepared(List<StoreTemp> ops, Expr res) -> {
                List<StoreTemp> outOps = new ArrayList<>(ops.size());
                for (StoreTemp op : ops) outOps.add((StoreTemp) alphaRenameExpr(op, cvMap, tempMap));
                yield new Prepared(List.copyOf(outOps), alphaRenameExpr(res, cvMap, tempMap));
            }
            case Binary(Operator op, Expr l, Expr r) -> new Binary(op,
                    alphaRenameExpr(l, cvMap, tempMap), alphaRenameExpr(r, cvMap, tempMap));
            case Not(Expr v) -> new Not(alphaRenameExpr(v, cvMap, tempMap));
            case BitNot(Expr v) -> new BitNot(alphaRenameExpr(v, cvMap, tempMap));
            case IsSet(Expr v) -> new IsSet(alphaRenameExpr(v, cvMap, tempMap));
            case Cast(Expr v, boolean s) -> new Cast(alphaRenameExpr(v, cvMap, tempMap), s);
            case Convert(Expr v, String t) -> new Convert(alphaRenameExpr(v, cvMap, tempMap), t);
            case CheckedReturn(Expr v, boolean m) -> new CheckedReturn(alphaRenameExpr(v, cvMap, tempMap), m);
            case Choose(Expr t, Expr y, Expr n) -> new Choose(
                    alphaRenameExpr(t, cvMap, tempMap), alphaRenameExpr(y, cvMap, tempMap), alphaRenameExpr(n, cvMap, tempMap));
            case Property(Expr recv, String name) -> new Property(alphaRenameExpr(recv, cvMap, tempMap), name);
            case QuietProperty(Expr recv, String name) -> new QuietProperty(alphaRenameExpr(recv, cvMap, tempMap), name);
            case Dim(Expr base, Expr key, boolean q) -> new Dim(
                    alphaRenameExpr(base, cvMap, tempMap), alphaRenameExpr(key, cvMap, tempMap), q);
            case ArrayValue(List<Item> items) -> {
                List<Item> out = new ArrayList<>(items.size());
                for (Item item : items) {
                    out.add(new Item(alphaRenameExpr(item.key(), cvMap, tempMap),
                            alphaRenameExpr(item.value(), cvMap, tempMap), item.unpack()));
                }
                yield new ArrayValue(List.copyOf(out));
            }
            case InstanceOf(Expr v, String cn, Expr dc) -> new InstanceOf(
                    alphaRenameExpr(v, cvMap, tempMap), cn, alphaRenameExpr(dc, cvMap, tempMap));
            case ClassConstant(Expr cls, String name, Expr dyn) -> new ClassConstant(
                    alphaRenameExpr(cls, cvMap, tempMap), name, alphaRenameExpr(dyn, cvMap, tempMap));
            case Call call -> {
                Target t = call.target();
                Target nt = new Target(t.kind(), t.name(),
                        alphaRenameExpr(t.receiver(), cvMap, tempMap), alphaRenameExpr(t.dynamicName(), cvMap, tempMap));
                List<Argument> na = new ArrayList<>(call.args().size());
                for (Argument arg : call.args()) {
                    na.add(new Argument(tempMap[arg.slot()], alphaRenameExpr(arg.value(), cvMap, tempMap),
                            arg.bindVariable(), arg.unpack(), arg.name()));
                }
                yield new Call(nt, List.copyOf(na), remapRelease(call.cleanup(), tempMap), call.discardReturn(), call.at());
            }
            case Literal _, This _, Constant _ -> e;
            default -> throw new IllegalStateException("unexpected expr in inlined callee: " + e);
        };
    }

    private static Expr alphaRenameExprTemps(Expr e, int[] tempMap) {
        if (tempMap.length == 0 || e == null) return e;
        return alphaRenameTempsOnly(e, tempMap);
    }

    private static Expr alphaRenameTempsOnly(Expr e, int[] tempMap) {
        if (e == null) return null;
        return switch (e) {
            case StoreTemp(int id, Expr val) -> new StoreTemp(tempMap[id], alphaRenameTempsOnly(val, tempMap));
            case LoadTemp(int id) -> new LoadTemp(tempMap[id]);
            case Prepared(List<StoreTemp> ops, Expr res) -> {
                List<StoreTemp> outOps = new ArrayList<>(ops.size());
                for (StoreTemp op : ops) outOps.add((StoreTemp) alphaRenameTempsOnly(op, tempMap));
                yield new Prepared(List.copyOf(outOps), alphaRenameTempsOnly(res, tempMap));
            }
            case Binary(Operator op, Expr l, Expr r) -> new Binary(op,
                    alphaRenameTempsOnly(l, tempMap), alphaRenameTempsOnly(r, tempMap));
            case Not(Expr v) -> new Not(alphaRenameTempsOnly(v, tempMap));
            case BitNot(Expr v) -> new BitNot(alphaRenameTempsOnly(v, tempMap));
            case IsSet(Expr v) -> new IsSet(alphaRenameTempsOnly(v, tempMap));
            case Cast(Expr v, boolean s) -> new Cast(alphaRenameTempsOnly(v, tempMap), s);
            case Convert(Expr v, String t) -> new Convert(alphaRenameTempsOnly(v, tempMap), t);
            case Choose(Expr t, Expr y, Expr n) -> new Choose(
                    alphaRenameTempsOnly(t, tempMap), alphaRenameTempsOnly(y, tempMap), alphaRenameTempsOnly(n, tempMap));
            case Property(Expr recv, String name) -> new Property(alphaRenameTempsOnly(recv, tempMap), name);
            case QuietProperty(Expr recv, String name) -> new QuietProperty(alphaRenameTempsOnly(recv, tempMap), name);
            case Dim(Expr base, Expr key, boolean q) -> new Dim(
                    alphaRenameTempsOnly(base, tempMap), alphaRenameTempsOnly(key, tempMap), q);
            case ArrayValue(List<Item> items) -> {
                List<Item> out = new ArrayList<>(items.size());
                for (Item item : items) {
                    out.add(new Item(alphaRenameTempsOnly(item.key(), tempMap),
                            alphaRenameTempsOnly(item.value(), tempMap), item.unpack()));
                }
                yield new ArrayValue(List.copyOf(out));
            }
            case InstanceOf(Expr v, String cn, Expr dc) -> new InstanceOf(
                    alphaRenameTempsOnly(v, tempMap), cn, alphaRenameTempsOnly(dc, tempMap));
            case ClassConstant(Expr cls, String name, Expr dyn) -> new ClassConstant(
                    alphaRenameTempsOnly(cls, tempMap), name, alphaRenameTempsOnly(dyn, tempMap));
            case Call call -> {
                Target t = call.target();
                Target nt = new Target(t.kind(), t.name(),
                        alphaRenameTempsOnly(t.receiver(), tempMap), alphaRenameTempsOnly(t.dynamicName(), tempMap));
                List<Argument> na = new ArrayList<>(call.args().size());
                for (Argument arg : call.args()) {
                    na.add(new Argument(tempMap[arg.slot()], alphaRenameTempsOnly(arg.value(), tempMap),
                            arg.bindVariable(), arg.unpack(), arg.name()));
                }
                yield new Call(nt, List.copyOf(na), remapRelease(call.cleanup(), tempMap), call.discardReturn(), call.at());
            }
            default -> e;
        };
    }

    private static ReleaseTemps remapRelease(ReleaseTemps rt, int[] tempMap) {
        if (rt.slots().isEmpty()) return EMPTY_RELEASE;
        List<ReleaseTemp> out = new ArrayList<>(rt.slots().size());
        for (ReleaseTemp t : rt.slots()) out.add(new ReleaseTemp(tempMap[t.id()]));
        return new ReleaseTemps(List.copyOf(out));
    }

    private static ReleaseTemps appendTemps(ReleaseTemps base, List<ReleaseTemp> added) {
        if (added.isEmpty()) return base;
        List<ReleaseTemp> out = new ArrayList<>(base.slots().size() + added.size());
        out.addAll(base.slots());
        out.addAll(added);
        return new ReleaseTemps(List.copyOf(out));
    }

    private static List<ReleaseTemp> collectTempSlots(Expr e) {
        List<ReleaseTemp> out = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        B1Analysis.walk(e, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr x) {
                if (x instanceof StoreTemp t && seen.add(t.id())) {
                    out.add(new ReleaseTemp(t.id()));
                } else if (x instanceof Call call) {
                    for (ReleaseTemp rt : call.cleanup().slots()) {
                        if (seen.add(rt.id())) out.add(rt);
                    }
                }
                return true;
            }
        });
        return out;
    }

    /** After inlining, downgrade any eliminated SEND/RECEIVER temp slots to VALUE and drop dead ReleaseTemps. */
    private static void cleanupDeadTemps(List<Statement> body, List<TempKind> temps) {
        BitSet defined = new BitSet(temps.size());
        B1Analysis.walk(body, new B1Analysis.Visitor() {
            @Override public boolean statement(Statement s) {
                if (s instanceof Each e) defined.set(e.iterator());
                return true;
            }
            @Override public boolean expr(Expr e) {
                if (e instanceof StoreTemp t) defined.set(t.id());
                else if (e instanceof LoadTemp t) defined.set(t.id());
                return true;
            }
            @Override public boolean argument(Argument a) {
                defined.set(a.slot());
                return true;
            }
        });
        for (int i = 0; i < temps.size(); i++) {
            if (!defined.get(i) && temps.get(i) != TempKind.VALUE) {
                temps.set(i, TempKind.VALUE);
            }
        }
        filterDeadReleases(body, defined);
    }

    private static void filterDeadReleases(List<Statement> body, BitSet defined) {
        for (int i = 0; i < body.size(); i++) {
            Statement s = body.get(i);
            switch (s) {
                case Region r -> {
                    ReleaseTemps n = filterRelease(r.normal(), defined);
                    ReleaseTemps ex = filterRelease(r.exceptional(), defined);
                    if (n != r.normal() || ex != r.exceptional()) {
                        body.set(i, new Region(r.at(), r.action(), n, ex));
                    }
                }
                case Branch b -> {
                    ReleaseTemps tc = filterRelease(b.test().cleanup(), defined);
                    List<Statement> yes = new ArrayList<>(b.yes());
                    List<Statement> no = new ArrayList<>(b.no());
                    filterDeadReleases(yes, defined);
                    filterDeadReleases(no, defined);
                    body.set(i, new Branch(new Test(b.test().at(), b.test().value(), tc), List.copyOf(yes), List.copyOf(no)));
                }
                case Loop l -> {
                    ReleaseTemps tc = filterRelease(l.test().cleanup(), defined);
                    List<Statement> init = new ArrayList<>(l.init());
                    List<Statement> step = new ArrayList<>(l.step());
                    List<Statement> lb = new ArrayList<>(l.body());
                    filterDeadReleases(init, defined);
                    filterDeadReleases(step, defined);
                    filterDeadReleases(lb, defined);
                    body.set(i, new Loop(List.copyOf(init), new Test(l.test().at(), l.test().value(), tc),
                            List.copyOf(step), List.copyOf(lb)));
                }
                case Each e -> {
                    ReleaseTemps sc = filterRelease(e.source().cleanup(), defined);
                    List<Statement> eb = new ArrayList<>(e.body());
                    filterDeadReleases(eb, defined);
                    body.set(i, new Each(new Test(e.source().at(), e.source().value(), sc),
                            e.iterator(), e.key(), e.value(), List.copyOf(eb)));
                }
                case TryCatch tc -> {
                    List<Statement> tb = new ArrayList<>(tc.body());
                    List<Statement> th = new ArrayList<>(tc.handler());
                    filterDeadReleases(tb, defined);
                    filterDeadReleases(th, defined);
                    body.set(i, new TryCatch(tc.label(), tc.at(), List.copyOf(tb), tc.type(), tc.variable(), List.copyOf(th)));
                }
                case Finally f -> {
                    List<Statement> fb = new ArrayList<>(f.body());
                    List<Statement> fc = new ArrayList<>(f.cleanup());
                    filterDeadReleases(fb, defined);
                    filterDeadReleases(fc, defined);
                    body.set(i, new Finally(List.copyOf(fb), List.copyOf(fc), f.savedReturn()));
                }
                default -> {}
            }
        }
    }

    private static ReleaseTemps filterRelease(ReleaseTemps rt, BitSet defined) {
        if (rt.slots().isEmpty()) return rt;
        boolean changed = false;
        Set<Integer> seen = new HashSet<>();
        List<ReleaseTemp> kept = new ArrayList<>(rt.slots().size());
        for (ReleaseTemp t : rt.slots()) {
            if (defined.get(t.id()) && seen.add(t.id())) kept.add(t);
            else changed = true;
        }
        return changed ? (kept.isEmpty() ? EMPTY_RELEASE : new ReleaseTemps(List.copyOf(kept))) : rt;
    }

    // ---------------------------------------------------------------- lightweight static type & scalar inference

    /** Computes CVs that can genuinely become a B1Ref, ignoring {@code bindVariable} on arguments of statically
     * resolved same-class calls whose matching parameter is provably pass-by-value. */
    private static BitSet realBoxable(IrFunction f, ClassInfo cls) {
        Set<Integer> boxable = new HashSet<>();
        for (int i = 0; i < f.params().size(); i++) if (f.params().get(i).byRef()) boxable.add(i);
        for (Capture cap : f.captures()) if (cap.byRef()) boxable.add(cap.inner());
        Set<Argument> provablyByValue = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        B1Analysis.walk(f.body(), new B1Analysis.Visitor() {
            @Override public boolean statement(Statement s) {
                if (s instanceof Each e && e.source().value() instanceof ByReference) boxable.add(e.value());
                return true;
            }
            @Override public boolean action(Action a) {
                switch (a) {
                    case Bind b -> { boxable.add(b.local()); addPlaceRoot(b.place(), boxable); }
                    case BindRef b -> { addPlaceRoot(b.target(), boxable); addPlaceRoot(b.source(), boxable); }
                    case Global g -> boxable.add(g.local());
                    case StaticVar s -> boxable.add(s.local());
                    case CoalesceDim d -> boxable.add(d.local());
                    case Unset u -> { if (u.key() != null) addPlaceRoot(u.root(), boxable); }
                    case WriteDim d -> { if (d.keys().size() != 1 || !(d.root() instanceof Read)) addPlaceRoot(d.root(), boxable); }
                    default -> {}
                }
                return true;
            }
            @Override public boolean expr(Expr e) {
                switch (e) {
                    case IncrementPlace p -> addPlaceRoot(p.place(), boxable);
                    case UpdatePlace u -> addPlaceRoot(u.root(), boxable);
                    case ByReference r -> addPlaceRoot(r.place(), boxable);
                    case Closure c -> { for (Capture cap : c.captures()) if (cap.byRef()) boxable.add(cap.outer()); }
                    case AssignAction(Action w) -> {
                        if (w instanceof WriteDim d) addPlaceRoot(d.root(), boxable);
                        else if (w instanceof BindRef b) { addPlaceRoot(b.target(), boxable); addPlaceRoot(b.source(), boxable); }
                    }
                    case CoalesceAssign(_, _, Action w) -> { if (w instanceof WriteDim d) addPlaceRoot(d.root(), boxable); }
                    case Call call -> {
                        if (B1Analysis.intrinsicCall(call)) {
                            String iname = lower(call.target().name());
                            int[] spec = B1Analysis.INTRINSICS.get(iname);
                            for (int i = 0; i < call.args().size(); i++) {
                                Argument a = call.args().get(i);
                                if (!(i == 0 && spec[1] == 1) || ((iname.equals("array_unshift") || iname.equals("array_pop"))
                                        && a.value() instanceof Read)) {
                                    provablyByValue.add(a);
                                }
                            }
                        } else if (!call.usesCollector()) {
                            IrFunction target = resolveStaticTarget(call, cls, f.isStatic());
                            if (target != null) {
                                boolean anyByRef = false;
                                for (Param p : target.params()) if (p.byRef()) { anyByRef = true; break; }
                                if (!anyByRef) provablyByValue.addAll(call.args());
                            }
                        }
                    }
                    default -> {}
                }
                return true;
            }
            @Override public boolean argument(Argument a) {
                if (a.bindVariable() && !provablyByValue.contains(a)) addPlaceRoot(a.value(), boxable);
                return true;
            }
        });
        BitSet bits = new BitSet();
        for (int id : boxable) bits.set(id);
        return bits;
    }

    private static void addPlaceRoot(Expr e, Set<Integer> out) {
        switch (e) {
            case Prepared p -> addPlaceRoot(p.result(), out);
            case StoreTemp t -> addPlaceRoot(t.value(), out);
            case Dim d -> addPlaceRoot(d.base(), out);
            case Read r -> out.add(r.local());
            case QuietRead r -> out.add(r.local());
            default -> {}
        }
    }

    private static TypeTag[] inferCvTypes(IrFunction f, ClassInfo cls) {
        int n = f.locals().size();
        TypeTag[] types = new TypeTag[n];
        java.util.Arrays.fill(types, TypeTag.UNKNOWN);
        B1Analysis.Uses uses = B1Analysis.uses(f);
        BitSet boxable = realBoxable(f, cls);
        Set<Integer> unsafe = new HashSet<>();
        for (int id = boxable.nextSetBit(0); id >= 0; id = boxable.nextSetBit(id + 1)) unsafe.add(id);
        unsafe.addAll(uses.dimWritten);
        unsafe.addAll(uses.eachOrCatch);
        unsafe.addAll(uses.unsetCvs);
        Set<Integer> boundedCounters = boundedIntLoopCounters(f, uses, unsafe);
        for (int id : uses.incremented) if (!boundedCounters.contains(id)) unsafe.add(id);
        for (Capture cap : f.captures()) unsafe.add(cap.inner());

        for (int i = 0; i < f.params().size(); i++) {
            if (unsafe.contains(i)) continue;
            Param p = f.params().get(i);
            if (p.variadic()) continue;
            TypeTag pt = exactTag(p.type());
            if (pt == TypeTag.UNKNOWN) continue;
            if (p.defaultValue() != null && inferExprType(p.defaultValue(), types, cls) != pt) continue;
            if (!uses.writes.containsKey(i)) types[i] = pt;
        }
        boolean progress = true;
        while (progress) {
            progress = false;
            for (int i = 0; i < n; i++) {
                if (unsafe.contains(i)) continue;
                List<Expr> ws = uses.writes.get(i);
                if (ws == null || ws.isEmpty()) continue;
                TypeTag inferred = i < f.params().size() ? exactTag(f.params().get(i).type()) : null;
                if (i < f.params().size() && inferred == TypeTag.UNKNOWN) continue;
                for (Expr w : ws) {
                    TypeTag t = inferExprType(w, types, cls);
                    if (t == TypeTag.UNKNOWN) { inferred = TypeTag.UNKNOWN; break; }
                    if (inferred == null) inferred = t;
                    else if (inferred != t) { inferred = TypeTag.UNKNOWN; break; }
                }
                if (inferred != null && inferred != TypeTag.UNKNOWN && types[i] != inferred) {
                    types[i] = inferred;
                    progress = true;
                }
            }
        }
        return types;
    }

    /** Identifies CVs used solely as classic {@code for ($i = <int>; $i < <int>; $i++)} counters: since {@code $i++}
     * runs only after {@code $i < $bound} where {@code $bound <= PHP_INT_MAX}, {@code $i} can never overflow to float. */
    private static Set<Integer> boundedIntLoopCounters(IrFunction f, B1Analysis.Uses uses, Set<Integer> unsafe) {
        if (uses.incremented.isEmpty()) return Set.of();
        Set<Integer> exactIntParams = new HashSet<>();
        for (int i = 0; i < f.params().size(); i++) {
            Param p = f.params().get(i);
            if ("int".equals(p.type()) && !p.variadic() && !unsafe.contains(i)
                    && !uses.writes.containsKey(i) && !uses.incremented.contains(i)) {
                exactIntParams.add(i);
            }
        }
        Set<Integer> result = new HashSet<>();
        B1Analysis.walk(f.body(), new B1Analysis.Visitor() {
            @Override public boolean statement(Statement s) {
                if (!(s instanceof Loop l)) return true;
                if (l.init().size() != 1 || l.step().size() != 1) return true;
                if (!(l.init().getFirst() instanceof Region(_, Write(int cv, Expr initVal), _, _))) return true;
                if (cv < f.params().size() || unsafe.contains(cv)) return true;
                if (!(initVal instanceof Literal(Long _))) return true;
                if (!(l.step().getFirst() instanceof Region(_, Evaluate(Increment(int stepCv, boolean up, _)), _, _))) return true;
                if (stepCv != cv || !up) return true;
                Expr test = l.test().value();
                while (test instanceof StoreTemp(_, Expr inner)) test = inner;
                if (!(test instanceof Binary(Operator op, Read(int testCv), Expr bound)) || op != Operator.LT || testCv != cv) {
                    return true;
                }
                boolean intBound = bound instanceof Literal(Long _)
                        || (bound instanceof Read(int bId) && exactIntParams.contains(bId));
                if (!intBound) return true;
                // Ensure cv is written ONLY in l.init() and incremented ONLY in l.step().
                List<Expr> ws = uses.writes.get(cv);
                if (ws == null || ws.size() != 1) return true;
                int[] incCount = {0};
                B1Analysis.walk(f.body(), new B1Analysis.Visitor() {
                    @Override public boolean expr(Expr e) {
                        if (e instanceof Increment(int id, _, _) && id == cv) incCount[0]++;
                        return true;
                    }
                });
                if (incCount[0] == 1) result.add(cv);
                return true;
            }
        });
        return result;
    }

    private static TypeTag inferExprType(Expr e, TypeTag[] cvTypes, ClassInfo cls) {
        return inferExprType(e, cvTypes, cls, Map.of());
    }

    private static TypeTag inferExprType(Expr e, TypeTag[] cvTypes, ClassInfo cls, Map<Integer, TypeTag> tempTypes) {
        if (e == null) return TypeTag.NULL;
        return switch (e) {
            case Literal(Object v) -> switch (v) {
                case null -> TypeTag.NULL;
                case Long _ -> TypeTag.INT;
                case Double _ -> TypeTag.FLOAT;
                case Boolean _ -> TypeTag.BOOL;
                case String _, byte[] _ -> TypeTag.STRING;
                default -> TypeTag.UNKNOWN;
            };
            case Read(int id) -> id < cvTypes.length ? cvTypes[id] : TypeTag.UNKNOWN;
            case QuietRead(int id) -> id < cvTypes.length ? cvTypes[id] : TypeTag.UNKNOWN;
            case LoadTemp(int id) -> tempTypes.getOrDefault(id, TypeTag.UNKNOWN);
            case StoreTemp(_, Expr v) -> inferExprType(v, cvTypes, cls, tempTypes);
            case Prepared(_, Expr res) -> inferExprType(res, cvTypes, cls, tempTypes);
            case Silence(Expr v) -> inferExprType(v, cvTypes, cls, tempTypes);
            case Assign(_, Expr v) -> inferExprType(v, cvTypes, cls, tempTypes);
            case CheckedReturn(Expr v, boolean m) -> m ? TypeTag.UNKNOWN : inferExprType(v, cvTypes, cls, tempTypes);
            case IsSet _, Not _, InstanceOf _ -> TypeTag.BOOL;
            case Cast(_, boolean str) -> str ? TypeTag.STRING : TypeTag.INT;
            case Convert(_, String t) -> "float".equals(t) ? TypeTag.FLOAT : "array".equals(t) ? TypeTag.ARRAY : TypeTag.UNKNOWN;
            case ArrayValue _ -> TypeTag.ARRAY;
            case BitNot(Expr v) -> inferExprType(v, cvTypes, cls, tempTypes) == TypeTag.INT ? TypeTag.INT : TypeTag.UNKNOWN;
            case Property(This _, String name) -> cls.propType(name);
            case ClassConstant(_, String name, Expr dyn) -> dyn == null
                    && ("class".equals(name) || "#called".equals(name) || "#scope".equals(name))
                    ? TypeTag.STRING : TypeTag.UNKNOWN;
            case Choose c -> {
                TypeTag yt = inferExprType(c.yes(), cvTypes, cls, tempTypes);
                yield yt != TypeTag.UNKNOWN && yt == inferExprType(c.no(), cvTypes, cls, tempTypes) ? yt : TypeTag.UNKNOWN;
            }
            case Binary b -> switch (b.op()) {
                case IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE, AND, OR -> TypeTag.BOOL;
                case SPACESHIP, MOD, SL, SR -> TypeTag.INT;
                case CONCAT -> TypeTag.STRING;
                case BW_AND, BW_OR, BW_XOR -> (inferExprType(b.left(), cvTypes, cls, tempTypes) == TypeTag.INT
                        || inferExprType(b.right(), cvTypes, cls, tempTypes) == TypeTag.INT) ? TypeTag.INT : TypeTag.UNKNOWN;
                case ADD, SUB, MUL -> {
                    TypeTag lt = inferExprType(b.left(), cvTypes, cls, tempTypes);
                    TypeTag rt = inferExprType(b.right(), cvTypes, cls, tempTypes);
                    boolean lInt = lt == TypeTag.INT || lt == TypeTag.INT_OVERFLOW;
                    boolean rInt = rt == TypeTag.INT || rt == TypeTag.INT_OVERFLOW;
                    if (lInt && rInt) yield TypeTag.INT_OVERFLOW;
                    if ((lt == TypeTag.FLOAT && (rt == TypeTag.FLOAT || rInt))
                            || (rt == TypeTag.FLOAT && lInt)) yield TypeTag.FLOAT;
                    yield TypeTag.UNKNOWN;
                }
                case COALESCE, ELVIS -> {
                    TypeTag lt = inferExprType(b.left(), cvTypes, cls, tempTypes);
                    yield lt != TypeTag.UNKNOWN && lt == inferExprType(b.right(), cvTypes, cls, tempTypes) ? lt : TypeTag.UNKNOWN;
                }
                case DIV, POW -> TypeTag.UNKNOWN;
            };
            case Call call -> {
                Target t = call.target();
                if (t.kind() == Dispatch.FUNCTION && t.receiver() == null && t.dynamicName() == null && t.name() != null) {
                    String name = lower(t.name());
                    if (name.indexOf('\\') < 0 && pl.codeloom.php.b1.runtime.B1BuiltinRegistry.table().containsKey(name)) {
                        if (SAFE_TYPE_TESTS.contains(name) || SAFE_BOOL_BUILTINS.contains(name)) yield TypeTag.BOOL;
                        if (SAFE_INT_BUILTINS.contains(name)) yield TypeTag.INT;
                        if (SAFE_STRING_BUILTINS.contains(name)) yield TypeTag.STRING;
                        if (name.equals("sqrt")) yield TypeTag.FLOAT;
                    }
                } else if (t.dynamicName() == null && t.name() != null
                        && ((t.kind() == Dispatch.METHOD && isThisReceiver(t.receiver()))
                        || (t.kind() == Dispatch.STATIC && isSelfLiteral(t.receiver())))) {
                    IrFunction targetFn = cls.methods.get(lower(t.name()));
                    if (targetFn != null) yield exactTag(targetFn.returnType());
                }
                yield TypeTag.UNKNOWN;
            }
            default -> TypeTag.UNKNOWN;
        };
    }

    private static Set<Integer> inferScalarCvs(IrFunction f, B1Analysis.Uses uses, Set<String> scalarMethods, BitSet boxable) {
        Set<Integer> candidates = new HashSet<>();
        for (int i = 0; i < f.locals().size(); i++) candidates.add(i);
        for (int id = boxable.nextSetBit(0); id >= 0; id = boxable.nextSetBit(id + 1)) candidates.remove(id);
        candidates.removeAll(uses.dimWritten);
        candidates.removeAll(uses.eachOrCatch);
        for (Capture capture : f.captures()) candidates.remove(capture.inner());
        for (int i = 0; i < f.params().size(); i++) {
            Param p = f.params().get(i);
            if (p.variadic() || !B1Analysis.scalarType(p.type())
                    || (p.defaultValue() != null && !B1Analysis.scalar(p.defaultValue()))) {
                candidates.remove(i);
            }
        }
        while (true) {
            Set<Integer> current = Set.copyOf(candidates);
            boolean changed = candidates.removeIf(id -> {
                List<Expr> ws = uses.writes.get(id);
                return ws != null && !ws.stream().allMatch(e -> B1Analysis.scalar(e, current, scalarMethods));
            });
            if (!changed) return new HashSet<>(current);
        }
    }

    private static boolean paramWrittenNonScalar(IrFunction callee, int paramIndex, ClassInfo cls) {
        B1Analysis.Uses uses = B1Analysis.uses(callee);
        List<Expr> ws = uses.writes.get(paramIndex);
        if (ws == null) return false;
        Set<Integer> scalarCvs = inferScalarCvs(callee, uses, cls.scalarMethods, realBoxable(callee, cls));
        scalarCvs.add(paramIndex);
        for (Expr w : ws) {
            if (!B1Analysis.scalar(w, scalarCvs, cls.scalarMethods)) return true;
        }
        return false;
    }

    private static boolean calleeReturnsScalar(IrFunction callee, ClassInfo cls) {
        if (B1Analysis.scalarType(callee.returnType())) return true;
        Set<Integer> scalarCvs = inferScalarCvs(callee, B1Analysis.uses(callee), cls.scalarMethods, realBoxable(callee, cls));
        boolean[] allScalar = {true};
        B1Analysis.walk(effectiveBody(callee), new B1Analysis.Visitor() {
            @Override public boolean action(Action a) {
                if (a instanceof Return(Expr val) && val != null
                        && !B1Analysis.scalar(unwrapCalleeReturn(val), scalarCvs, cls.scalarMethods)) {
                    allScalar[0] = false;
                    return false;
                }
                return true;
            }
        });
        return allScalar[0];
    }

    // ---------------------------------------------------------------- small helpers

    private static boolean isThisReceiver(Expr recv) {
        if (recv instanceof This) return true;
        return recv instanceof StoreTemp(_, Expr inner) && inner instanceof This;
    }

    private static boolean isSelfLiteral(Expr recv) {
        while (recv instanceof StoreTemp(_, Expr inner)) recv = inner;
        return recv instanceof Literal(Object v) && v instanceof String s && s.equalsIgnoreCase("self");
    }

    private static Call unwrapTopCall(Expr e, Set<Integer> loadedTemps) {
        if (e instanceof Call c) return c;
        if (e instanceof StoreTemp(int id, Call c) && !loadedTemps.contains(id)) return c;
        return null;
    }

    private static boolean isSupportedParamType(String type) {
        return type == null || type.equals("mixed") || B1Analysis.simpleType(type) || B1Analysis.nullableSimpleType(type);
    }

    private static boolean isSupportedReturnType(String type) {
        return type == null || type.equals("mixed") || type.equals("void") || type.equals("null")
                || B1Analysis.simpleType(type) || B1Analysis.nullableSimpleType(type);
    }

    private static TypeTag exactTag(String type) {
        if (type == null) return TypeTag.UNKNOWN;
        return switch (type) {
            case "int" -> TypeTag.INT;
            case "float" -> TypeTag.FLOAT;
            case "string" -> TypeTag.STRING;
            case "bool" -> TypeTag.BOOL;
            case "array" -> TypeTag.ARRAY;
            case "null" -> TypeTag.NULL;
            default -> TypeTag.UNKNOWN;
        };
    }

    private static boolean typeMatches(String declaredType, TypeTag actual) {
        if (declaredType == null || declaredType.equals("mixed")) return true;
        if (actual == TypeTag.UNKNOWN) return false;
        boolean nullable = declaredType.startsWith("?");
        if (nullable && actual == TypeTag.NULL) return true;
        String base = nullable ? declaredType.substring(1) : declaredType;
        return switch (base) {
            case "int" -> actual == TypeTag.INT;
            case "float" -> actual == TypeTag.FLOAT;
            case "string" -> actual == TypeTag.STRING;
            case "bool" -> actual == TypeTag.BOOL;
            case "array" -> actual == TypeTag.ARRAY;
            case "null" -> actual == TypeTag.NULL;
            default -> false;
        };
    }

    private static int countNodes(List<Statement> body) {
        int[] count = {0};
        int[] litDepth = {0};
        B1Analysis.walk(body, new B1Analysis.Visitor() {
            @Override public boolean statement(Statement s) {
                if (!(s instanceof Region)) count[0]++;
                return true;
            }
            @Override public boolean action(Action a) { count[0]++; return true; }
            @Override public boolean expr(Expr e) {
                if (litDepth[0] == 0 && !(e instanceof StoreTemp) && !(e instanceof CheckedReturn)) count[0]++;
                if (e instanceof ArrayValue a && B1LiteralBlob.useBlob(a)) litDepth[0]++;
                return true;
            }
            @Override public void leave(Expr e) {
                if (e instanceof ArrayValue a && B1LiteralBlob.useBlob(a)) litDepth[0]--;
            }
        });
        return count[0];
    }

    private static int countExprNodes(Expr expr) {
        int[] count = {0};
        int[] litDepth = {0};
        B1Analysis.walk(expr, new B1Analysis.Visitor() {
            @Override public boolean expr(Expr e) {
                if (litDepth[0] == 0 && !(e instanceof StoreTemp) && !(e instanceof CheckedReturn)) count[0]++;
                if (e instanceof ArrayValue a && B1LiteralBlob.useBlob(a)) litDepth[0]++;
                return true;
            }
            @Override public void leave(Expr e) {
                if (e instanceof ArrayValue a && B1LiteralBlob.useBlob(a)) litDepth[0]--;
            }
        });
        return count[0];
    }

    private static void collectUnsetProps(List<Statement> body, Set<String> unsetProps) {
        B1Analysis.walk(body, new B1Analysis.Visitor() {
            @Override public boolean action(Action a) {
                if (a instanceof Unset(Property(This _, String name), Expr key) && key == null) {
                    unsetProps.add(name);
                }
                return true;
            }
        });
    }
}
