package pl.codeloom.php.ir;

import java.util.List;

/** Backend-independent PHP operations. IDs index their owning unit or function. */
public record IrUnit(String file, boolean strictTypes, List<IrFunction> functions, List<IrClass> classes,
                     List<Diagnostic> diagnostics) {
    /** Above this size, recycle statement operand slots and use the compact Truffle operations. */
    public static final int LARGE_BODY_STATEMENTS = 48;

    public IrUnit(String file, boolean strictTypes, List<IrFunction> functions, List<IrClass> classes) {
        this(file, strictTypes, functions, classes, List.of());
    }

    public IrUnit {
        functions = List.copyOf(functions);
        classes = List.copyOf(classes);
        diagnostics = List.copyOf(diagnostics);
    }

    /** A compile-time diagnostic replayed when a request installs the unit (e.g. PHP 8.5 implicit nullable deprecation). */
    public record Diagnostic(String level, String message, IrSourceSpan at) {}

    /**
     * A PHP 8 attribute (#[Name(args)]) as zend_compile_attributes records it: name is resolved as a class name is
     * (namespace and use imports applied, no leading backslash, the case as written); args are unevaluated, as PHP
     * evaluates them only in ReflectionAttribute::getArguments() and newInstance(). at: the declaration's line,
     * where PHP reports the attribute's compile errors.
     */
    /** validationError: the error an internal attribute's validator raised under #[\DelayedTargetValidation], which
     * ReflectionAttribute::newInstance() throws (zend_attribute.validation_error), else null. */
    public record Attribute(String name, List<AttributeArg> args, IrSourceSpan at, String validationError) {
        public Attribute {
            args = List.copyOf(args);
        }
        public Attribute(String name, List<AttributeArg> args, IrSourceSpan at) { this(name, args, at, null); }
        /** Whether this is the global attribute class of this folded name (override, sensitiveparameter, ...). */
        public boolean is(String folded) { return AsciiCase.lower(name).equals(folded); }
        public static boolean any(List<Attribute> attributes, String folded) {
            for (Attribute a : attributes) if (a.is(folded) && a.validationError() == null) return true;
            return false;
        }
        /**
         * The message suffix the engine attribute {@code folded} ("deprecated" or "nodiscard") among attributes adds
         * to its diagnostic, or null without that attribute: #[\Deprecated]'s " since $since" then ", $message"
         * (zend_attribute_get_deprecation_message), #[\NoDiscard]'s ", $message". Literal arguments only.
         */
        public static String suffix(List<Attribute> attributes, String folded) {
            for (Attribute attribute : attributes) {
                if (!attribute.is(folded) || attribute.validationError() != null) continue;
                String message = null, since = null;
                for (int i = 0; i < attribute.args().size(); i++) {
                    AttributeArg arg = attribute.args().get(i);
                    String key = arg.name() != null ? arg.name() : i == 0 ? "message" : i == 1 ? "since" : "";
                    String text = arg.value() instanceof Literal(Object v) ? v instanceof String s ? s
                            : v instanceof byte[] b ? new String(b, java.nio.charset.StandardCharsets.UTF_8) : null : null;
                    if (key.equals("message")) message = text;
                    else if (key.equals("since") && folded.equals("deprecated")) since = text;
                }
                return (since == null ? "" : " since " + since) + (message == null ? "" : ", " + message);
            }
            return null;
        }
    }
    /**
     * An attribute argument: name is a named argument's name (null: positional). value is its constant expression
     * lowered as a default value is, or null when B1 does not lower that form; declined then names the form (its
     * php-ast kind), which the evaluation that needs the argument declines.
     */
    public record AttributeArg(String name, Expr value, String declined) {}

    /**
     * A class-like declaration. interfaces: the declared names (an interface's are the interfaces it extends);
     * parent: the extended class or null; flags: CLASS_* bits; signatures: every method's declaration in order (a
     * bodiless one has the abstract flag 64). Only the B1 level lowers parents, flags, constants, traits, signatures
     * and attributes.
     */
    public record IrClass(int id, String name, IrSourceSpan at, int endLine, List<PropertyDef> properties,
                          List<Integer> methods, List<String> interfaces, boolean allowDynamicProperties,
                          String parent, int flags, List<ClassConst> constants, List<TraitUse> traits,
                          List<MethodSignature> signatures, List<Attribute> attributes,
                          String backingType, List<EnumCase> enumCases) {
        public static final int CLASS_ABSTRACT = 1, CLASS_FINAL = 2, CLASS_INTERFACE = 4, CLASS_TRAIT = 8,
                CLASS_READONLY = 16, CLASS_ENUM = 32;
        public IrClass(int id, String name, IrSourceSpan at, int endLine, List<PropertyDef> properties, List<Integer> methods) {
            this(id, name, at, endLine, properties, methods, List.of(), false);
        }
        public IrClass(int id, String name, IrSourceSpan at, int endLine, List<PropertyDef> properties,
                       List<Integer> methods, List<String> interfaces, boolean allowDynamicProperties) {
            this(id, name, at, endLine, properties, methods, interfaces, allowDynamicProperties, null, 0, List.of(),
                    List.of(), List.of(), List.of(), null, List.of());
        }
        public IrClass(int id, String name, IrSourceSpan at, int endLine, List<PropertyDef> properties,
                       List<Integer> methods, List<String> interfaces, boolean allowDynamicProperties,
                       String parent, int flags, List<ClassConst> constants, List<TraitUse> traits,
                       List<MethodSignature> signatures, List<Attribute> attributes) {
            this(id, name, at, endLine, properties, methods, interfaces, allowDynamicProperties, parent, flags,
                    constants, traits, signatures, attributes, null, List.of());
        }
        public IrClass {
            properties = List.copyOf(properties);
            methods = List.copyOf(methods);
            interfaces = List.copyOf(interfaces);
            constants = List.copyOf(constants);
            traits = List.copyOf(traits);
            signatures = List.copyOf(signatures);
            attributes = List.copyOf(attributes);
            enumCases = List.copyOf(enumCases);
        }
    }
    /** An enum case declaration (B1 level): value is null for a unit enum, constant expression for a backed enum. */
    public record EnumCase(String name, Expr value, IrSourceSpan at, List<Attribute> attributes) {
        public EnumCase {
            attributes = List.copyOf(attributes);
        }
    }
    /** A class constant; value is a constant expression (literals, constants, class constants and operators). */
    public record ClassConst(String name, int visibility, boolean isFinal, Expr value, IrSourceSpan at,
                             List<Attribute> attributes, String type) {
        public ClassConst(String name, int visibility, boolean isFinal, Expr value, IrSourceSpan at) {
            this(name, visibility, isFinal, value, at, List.of(), null);
        }
        public ClassConst {
            attributes = List.copyOf(attributes);
        }
    }
    /** use A, B { ... }: rules are the insteadof and as adaptations in order. */
    public record TraitUse(List<String> traits, List<TraitRule> rules) {}
    /** T::m insteadof A, B (insteadOf non-empty), or [T::]m as [visibility] [alias] (insteadOf empty; trait and
     * alias may be null; visibility 0 keeps the method's). */
    public record TraitRule(String trait, String method, List<String> insteadOf, String alias, int visibility) {}
    /** A method's declaration: flags are its ZEND_ACC_* bits (visibility, static 16, final 32, abstract 64), with
     * {@link #TENTATIVE_OK} for #[\ReturnTypeWillChange] and {@link #OVERRIDE} for #[\Override]. */
    public record MethodSignature(String name, int flags, List<Param> params, String returnType, IrSourceSpan at,
                                  List<Attribute> attributes) {
        public static final int TENTATIVE_OK = 1 << 20, OVERRIDE = 1 << 21, RETURNS_BY_REF = 1 << 22;
        public MethodSignature(String name, int flags, List<Param> params, String returnType, IrSourceSpan at) {
            this(name, flags, params, returnType, at, List.of());
        }
        public MethodSignature {
            attributes = List.copyOf(attributes);
        }
    }
    /**
     * A property's hooks and modifiers beyond its visibility (B1 level): its set visibility, whether it has a get and
     * a set hook with a body, whether it is virtual (no backing value), and {@link #flags}: its abstract hooks
     * ({@link #ABSTRACT_GET}, {@link #ABSTRACT_SET}), final hooks, and whether the property is final or abstract.
     */
    public record PropertyAccess(int setVisibility, boolean get, boolean set, boolean virtual, int flags) {
        public static final int ABSTRACT_GET = 1, ABSTRACT_SET = 2, FINAL_GET = 4, FINAL_SET = 8, FINAL = 16,
                ABSTRACT = 32;
        public PropertyAccess(int setVisibility, boolean get, boolean set, boolean virtual) {
            this(setVisibility, get, set, virtual, 0);
        }
        public boolean is(int flag) { return (flags & flag) != 0; }
        /** Whether accesses must take the hook- and visibility-aware slow path; a final or abstract plain property
         * is accessed like any other. */
        public boolean special() { return get || set || virtual || setVisibility > 1; }
    }
    /** at: the property's declaration (null below the B1 level, which reports no property's line). */
    public record PropertyDef(String name, int visibility, boolean isStatic, String type, Expr initial, boolean initialized,
                              List<Attribute> attributes, IrSourceSpan at, boolean isReadonly, PropertyAccess access) {
        public PropertyDef(String name, int visibility, boolean isStatic, String type, Expr initial, boolean initialized,
                           List<Attribute> attributes, IrSourceSpan at, boolean isReadonly) {
            this(name, visibility, isStatic, type, initial, initialized, attributes, at, isReadonly, null);
        }
        public PropertyDef(String name, int visibility, boolean isStatic, String type, Expr initial, boolean initialized) {
            this(name, visibility, isStatic, type, initial, initialized, List.of(), null, false);
        }
        public PropertyDef(String name, int visibility, boolean isStatic, String type, Expr initial, boolean initialized,
                           List<Attribute> attributes, IrSourceSpan at) {
            this(name, visibility, isStatic, type, initial, initialized, attributes, at, false);
        }
        public PropertyDef {
            attributes = List.copyOf(attributes);
        }
    }
    /** implicit: an arrow function's by-value capture (zend_compile_implicit_binds); an undefined outer CV is not
     * captured, so the inner one stays undefined. */
    public record Capture(int outer, int inner, boolean byRef, boolean implicit) {
        public Capture(int outer, int inner, boolean byRef) { this(outer, inner, byRef, false); }
    }
    public record Param(String name, boolean byRef, String type, boolean variadic, Expr defaultValue, IrSourceSpan at,
                        List<Attribute> attributes) {
        public Param(String name, boolean byRef, String type, boolean variadic, Expr defaultValue, IrSourceSpan at) {
            this(name, byRef, type, variadic, defaultValue, at, List.of());
        }
        public Param {
            attributes = List.copyOf(attributes);
        }
    }
    /** attributes: a function's, method's or closure's own (its parameters' are on each {@link Param}). */
    public record IrFunction(int id, String owner, String name, IrSourceSpan at, int endLine, String returnType, List<Param> params,
                             boolean generator, boolean closure, boolean isStatic, List<Capture> captures, List<String> locals, List<TempKind> temps, List<Statement> body,
                             int visibility, List<Attribute> attributes, boolean returnsByRef) {
        public IrFunction(int id, String owner, String name, IrSourceSpan at, int endLine, String returnType, List<Param> params,
                          boolean generator, boolean closure, boolean isStatic, List<Capture> captures, List<String> locals,
                          List<TempKind> temps, List<Statement> body) {
            this(id, owner, name, at, endLine, returnType, params, generator, closure, isStatic, captures, locals, temps, body, 1);
        }
        public IrFunction(int id, String owner, String name, IrSourceSpan at, int endLine, String returnType, List<Param> params,
                          boolean generator, boolean closure, boolean isStatic, List<Capture> captures, List<String> locals,
                          List<TempKind> temps, List<Statement> body, int visibility) {
            this(id, owner, name, at, endLine, returnType, params, generator, closure, isStatic, captures, locals, temps, body,
                    visibility, List.of(), false);
        }
        public IrFunction(int id, String owner, String name, IrSourceSpan at, int endLine, String returnType, List<Param> params,
                          boolean generator, boolean closure, boolean isStatic, List<Capture> captures, List<String> locals,
                          List<TempKind> temps, List<Statement> body, int visibility, List<Attribute> attributes) {
            this(id, owner, name, at, endLine, returnType, params, generator, closure, isStatic, captures, locals, temps, body,
                    visibility, attributes, false);
        }
        public IrFunction {
            attributes = List.copyOf(attributes);
        }
        public int requiredParams() {
            for (int i = params.size()-1; i >= 0; i--) {
                if (!params.get(i).variadic() && params.get(i).defaultValue() == null) return i + 1;
            }
            return 0;
        }
        public boolean fileBody() { return id == 0; }
    }

    public sealed interface Statement {}
    public record Test(IrSourceSpan at, Expr value, ReleaseTemps cleanup) {}
    public record Branch(Test test, List<Statement> yes, List<Statement> no) implements Statement {}
    public record Loop(List<Statement> init, Test test, List<Statement> step, List<Statement> body) implements Statement {}
    public record Each(Test source, int iterator, int key, int value, List<Statement> body) implements Statement {}
    public record Jump(String name) implements Statement {}
    public record Mark(String name) implements Statement {}
    public record LoopExit(boolean again, int depth) implements Statement {}
    public record Finally(List<Statement> body, List<Statement> cleanup, int savedReturn) implements Statement {}
    public record ClassDeclaration(int id, String name, IrSourceSpan at) implements Statement {}
    /** B1 level: a function declared where its statement runs (nested or conditional, ZEND_DECLARE_FUNCTION); id is
     * its function. A top-level one binds before the file runs and has no statement. */
    public record FunctionDeclaration(int id, String name, IrSourceSpan at) implements Statement {}
    /** Both exits of a statement release the initialized prefix of its owning temporaries. */
    public record Region(IrSourceSpan at, Action action, ReleaseTemps normal, ReleaseTemps exceptional)
            implements Statement {}
    public record TryCatch(int label, IrSourceSpan at, List<Statement> body, String type, int variable,
                           List<Statement> handler) implements Statement {}
    public record ReleaseTemp(int id) {}
    public record ReleaseTemps(List<ReleaseTemp> slots) {}

    public sealed interface Action {}
    public record Write(int local, Expr value) implements Action {}
    public record CoalesceDim(int local, Expr key, Expr value) implements Action {}
    public record WriteDim(Expr root, List<Expr> keys, Expr value) implements Action {
        public boolean early(int i) {
            Expr key = keys.get(i);
            return key != null && !(key instanceof Read || key instanceof Literal);
        }
    }
    public record Unset(Expr root, Expr key) implements Action {}
    public record Bind(int local, Expr place) implements Action {}
    public record WriteStatic(StaticProperty place, Expr value) implements Action {}
    public record StaticProperty(String owner, Expr dynamicOwner, String name, Expr dynamicName, boolean quiet) implements Expr {
        public StaticProperty(String owner, String name) { this(owner, null, name, null, false); }
        public StaticProperty(String owner, String name, boolean quiet) { this(owner, null, name, null, quiet); }
        public boolean isDynamic() { return dynamicOwner != null || dynamicName != null; }
    }
    public record Global(int local) implements Action {}
    /** B1 level: {@code $GLOBALS[name] = value} (a delayed FETCH_W with the global fetch type): the name, the value,
     * then the global variable (created when missing) is assigned. */
    public record WriteGlobal(Expr name, Expr value, boolean local) implements Action {
        public WriteGlobal(Expr name, Expr value) { this(name, value, false); }
    }
    /** B1 level: ZEND_BIND_STATIC. The initializer runs when the request first executes the statement. */
    public record StaticVar(int local, Expr init) implements Action {}
    public record WriteNamedProperty(Expr receiver, Expr name, Expr value) implements Action {}
    public record QuietProperty(Expr receiver, String name) implements Expr {}
    public record WriteProperty(Expr receiver, String name, Expr value) implements Action {}
    public record Echo(Expr value) implements Action {}
    /** Protect the borrowed result before releasing the region and function frame. */
    public record Return(Expr value) implements Action {}
    public record Raise(Expr value) implements Action {}
    public record Evaluate(Expr value) implements Action {}

    public sealed interface Expr {}
    public record Yield(Expr key, Expr value, boolean delegate) implements Expr {}
    public record Literal(Object value) implements Expr {}
    public record Read(int local) implements Expr {}
    public record This() implements Expr {}
    public record Property(Expr receiver, String name) implements Expr {}
    /** SUB and later are produced only by the B1 extended lowering. */
    public enum Operator { ADD, MOD, CONCAT, IDENTICAL, NOT_IDENTICAL, LT, LE, GT, GE, EQ, NE, AND, OR, COALESCE, ELVIS, MUL,
        SUB, DIV, SL, SR, BW_AND, BW_OR, BW_XOR, SPACESHIP, POW }
    public record Item(Expr key, Expr value, boolean unpack) {
        public Item(Expr key, Expr value) { this(key, value, false); }
    }
    public record ArrayValue(List<Item> items) implements Expr {}
    public record Prepared(List<StoreTemp> operands,Expr result) implements Expr {}
    public record LoadTemp(int id) implements Expr {}
    public record Dim(Expr base, Expr key, boolean quiet) implements Expr {}
    public record QuietRead(int local) implements Expr {}
    public record IsSet(Expr value) implements Expr {}
    public record Not(Expr value) implements Expr {}
    public record Choose(Expr test, Expr yes, Expr no) implements Expr {}
    public record Update(int local, Binary value) implements Expr {}
    public record Cast(Expr value,boolean string) implements Expr {}
    public record CheckedReturn(Expr value,boolean missing) implements Expr {}
    public record PassedArguments() implements Expr {}
    public record IncrementPlace(Expr place,boolean up,boolean prefix) implements Expr {}
    public record Increment(int local, boolean up, boolean prefix) implements Expr {}
    public record Closure(int id, List<Capture> captures) implements Expr {}
    public record Forward(Expr callable, Expr args, Expr offset, Expr length) implements Expr {}
    public record Eval(Expr code, IrSourceSpan at) implements Expr {}
    public record DynamicAllocate(Expr name, IrSourceSpan at) implements Expr {}
    public record Binary(Operator op, Expr left, Expr right) implements Expr {
        public boolean preservesValue() { return op == Operator.COALESCE || op == Operator.ELVIS; }
        public boolean deferredLeft() {
            return left instanceof Read && !(right instanceof Literal || right instanceof Read || right instanceof This);
        }

        /** The opcode frees its TMP/VAR operands before the surrounding expression uses the result. */
        public ReleaseTemps consumed() {
            var slots = new java.util.ArrayList<ReleaseTemp>(2);
            if (left instanceof StoreTemp t) slots.add(new ReleaseTemp(t.id()));
            if (right instanceof StoreTemp t) slots.add(new ReleaseTemp(t.id()));
            return new ReleaseTemps(List.copyOf(slots));
        }
    }
    public enum TempKind { VALUE, SEND, RECEIVER, CONSTRUCTION }
    public record StoreTemp(int id, Expr value) implements Expr {}
    public record Allocate(String className, IrSourceSpan at) implements Expr {}
    public enum Dispatch { FUNCTION, METHOD, CONSTRUCTOR, DYNAMIC, STATIC }
    /** Resolve before evaluating any arguments. A constructor receiver is the protected NEW temporary. */
    public record Target(Dispatch kind, String name, Expr receiver, Expr dynamicName) {
        public Target(Dispatch kind, String name, Expr receiver) { this(kind, name, receiver, null); }
    }
    /** A variable can bind to the resolved parameter by reference. Other operands send their value. */
    public record Argument(int slot, Expr value, boolean bindVariable, boolean unpack, String name) {
        public Argument(int slot, Expr value, boolean bindVariable) { this(slot, value, bindVariable, false, null); }
        public Argument(int slot, Expr value, boolean bindVariable, boolean unpack) { this(slot, value, bindVariable, unpack, null); }
    }
    public record Call(Target target, List<Argument> args, ReleaseTemps cleanup, boolean discardReturn, IrSourceSpan at) implements Expr {
        public boolean hasUnpack() {
            for (Argument a : args) if (a.unpack()) return true;
            return false;
        }
        public boolean hasNamed() {
            for (Argument a : args) if (a.name() != null) return true;
            return false;
        }
        public boolean usesCollector() { return hasUnpack() || hasNamed(); }
    }

    // Produced only by the B1 extended lowering (PhpIrLowerer.lowerB1*). The Truffle adapter never receives them.
    /** {@code $local = value} used as a value: the CV is written, the written value is the result. */
    public record Assign(int local, Expr value) implements Expr {}
    /** {@code value instanceof ClassName}: className a declared name or "self", "parent", "static" (resolved from the
     * running scope); or {@code value instanceof $expr} (className null, dynamicClass the operand). */
    public record InstanceOf(Expr value, String className, Expr dynamicClass) implements Expr {
        public InstanceOf(Expr value, String className) { this(value, className, null); }
    }
    /** {@code Class::NAME} and {@code Class::class}: cls is a Literal class name ("self", "parent" and "static" are
     * resolved from the running scope) or an object expression ($obj::CONST, $obj::class). */
    /** Class::NAME; dynamicName: the operand of Class::{expr} (PHP 8.3, name then null), else null. */
    public record ClassConstant(Expr cls, String name, Expr dynamicName) implements Expr {
        public ClassConstant(Expr cls, String name) { this(cls, name, null); }
    }
    /** {@code clone value} (ZEND_CLONE); the result is owned. */
    public record Clone(Expr value) implements Expr {}
    /** {@code $recv->$name} (FETCH_OBJ_R, or FETCH_OBJ_IS when quiet) with a computed property name. */
    public record NamedProperty(Expr receiver, Expr name, boolean quiet) implements Expr {}
    /** {@code place op= value} on a dimension chain or property: early keys, value, RW fetches, then the operator. */
    public record UpdatePlace(Expr root, List<Expr> keys, Operator op, Expr value) implements Expr {
        public boolean early(int i) {
            Expr key = keys.get(i);
            return !(key instanceof Read || key instanceof Literal);
        }
    }
    /** A by-reference foreach source or array literal element; the place is fetched for writing. */
    public record ByReference(Expr place) implements Expr {}
    /** (array) and (float) casts; the result is owned. */
    public record Convert(Expr value, String type) implements Expr {}
    /** A constant the request defines at run time (define(), const); PHP's own constants are not resolved this way.
     * fallback: for an unqualified name in a namespace, the global name PHP tries when the namespaced one is not
     * defined (else null). */
    public record Constant(String name, String fallback) implements Expr {
        public Constant(String name) { this(name, null); }
    }
    /** include/require[_once] (ZEND_INCLUDE..ZEND_REQUIRE_ONCE flags) of a file into the including scope. */
    public record Include(Expr path, int kind, IrSourceSpan at) implements Expr {}
    /** {@code $GLOBALS[name]} (a FETCH with the global fetch type): the global variable the operand names, as a value
     * (quiet: isset/??/empty, no warning) or a place. name null: {@code $GLOBALS} itself, a copy of the global symbol
     * table (owned, read-only). */
    public record GlobalVar(Expr name, boolean quiet, boolean local) implements Expr {
        public GlobalVar(Expr name, boolean quiet) { this(name, quiet, false); }
    }
    /** {@code @value} (ZEND_BEGIN_SILENCE / ZEND_END_SILENCE): error_reporting is reduced while value runs. */
    public record Silence(Expr value) implements Expr {}
    /** A list() / [...] = destructuring element (ZEND_FETCH_LIST_R): an array's element (a missing key warns), an
     * ArrayAccess object's offsetGet, else null without a warning. */
    public record ListDim(Expr base, Expr key) implements Expr {}
    /** {@code place = value} used as a value (property, named property, static property, global or dim chain):
     * runs write and yields the assigned (or coerced) value. */
    public record AssignAction(Action write) implements Expr {}
    /** {@code place ??= value}: operands run once; quietRead is tested for non-null; if null, write runs and yields
     * the assigned (or coerced) value. */
    public record CoalesceAssign(List<StoreTemp> operands, Expr quietRead, Action write) implements Expr {}
    /** One non-default arm of a PHP 8 match expression (conditions compared with === in order, then body). */
    public record MatchArm(List<Expr> conditions, List<Integer> conditionLines, Expr body) {
        public MatchArm { conditions = List.copyOf(conditions); conditionLines = List.copyOf(conditionLines); }
    }
    /** {@code match ($subject) { c1, c2 => e1, default => e2 }}: subject is either a StoreTemp (snapshot, released
     * after arm body) or a Read (live CV read after each condition on non-jump-table matches, quiet on error). */
    public record Match(Expr subject, List<MatchArm> arms, Expr defaultBody, IrSourceSpan errorAt) implements Expr {
        public Match { arms = List.copyOf(arms); }
    }
    /** Unhandled match error thrown when no match arm matches (produced by B1GeneratorLowerer). */
    public record MatchError(Expr subject, IrSourceSpan at) implements Expr {}
    /** First-class callable syntax: {@code f(...)}, {@code $o->m(...)}, {@code Cls::m(...)}, {@code $fn(...)}. */
    public record CallableConvert(Target target, IrSourceSpan at) implements Expr {}
    /** Short-circuiting nullsafe chain ({@code ?->}): object held in temp; null yields null (or false when isset),
     * else chain runs; object temp is released right after the chain finishes. */
    public record Nullsafe(StoreTemp object, Expr chain, boolean isset) implements Expr {}
    /** {@code throw $expr} used as an expression (PHP 8). */
    public record ThrowExpr(Expr value, IrSourceSpan at) implements Expr {}
    /** {@code ~value} bitwise NOT (B1 level). */
    public record BitNot(Expr value) implements Expr {}
    /** An argument to a PHP 8.1 constant-expression {@code new Class(...)} initializer (B1 level). */
    public record ConstArg(String name, Expr value, boolean unpack) {}
    /** PHP 8.1 {@code new Class(...)} inside a constant expression (parameter default, attribute arg; B1 level). */
    public record ConstNew(String className, List<ConstArg> args, IrSourceSpan at) implements Expr {
        public ConstNew { args = List.copyOf(args); }
    }
    /** Generalized assign-by-reference ({@code target = &source}): target may be var, prop, dim (key null = append),
     * static prop, or global; source may be an addressable place or a call/value expression (B1 level). */
    public record BindRef(Expr target, Expr source) implements Action {}
}
