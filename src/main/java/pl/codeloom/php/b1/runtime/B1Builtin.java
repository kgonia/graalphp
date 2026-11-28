package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.BuiltinMetadata;

/**
 * A builtin function as B1 links it: its php-src signature (BuiltinMetadata: names, arity, by-reference mask) and
 * the {@link B1BuiltinRegistry.Module} that runs it. Instances are immutable and shared by every request; the
 * request is the context argument.
 *
 * <p>Arguments are borrowed from the caller; the result is owned by it. An argument a named call skipped is
 * {@link B1Callable#OMITTED}: a required one fails here ("not passed"), an optional one reaches the module, which
 * takes the parameter's default.
 */
public final class B1Builtin extends B1Callable {
    /** The name as PHP spells it in messages (lower case). */
    public final String name;
    /** php-src's required and maximum argument counts (maximum Integer.MAX_VALUE: variadic). */
    public final int required, max;
    /** The module that runs this builtin and its id there. */
    final B1BuiltinRegistry.Module module;
    final int id;
    /** {@link B1BuiltinRegistry#INTRINSIC} when B1BytecodeEmit binds direct calls to a B1Builtins entry. */
    public final int intrinsic;

    B1Builtin(String name, BuiltinMetadata.Signature signature, B1BuiltinRegistry.Module module, int id, int intrinsic) {
        super(references(signature), signature.params());
        this.name = name;
        this.required = signature.required();
        this.max = signature.max();
        this.module = module;
        this.id = id;
        this.intrinsic = intrinsic;
        display = name;
        variadic = signature.variadic();
        refTail = signature.variadic() && signature.refMask().endsWith("*");
    }

    private static boolean[] references(BuiltinMetadata.Signature signature) {
        boolean[] refs = new boolean[signature.params().length];
        for (int i = 0; i < refs.length; i++) refs[i] = signature.byRef(i);
        return refs;
    }

    /** zend_wrong_parameters_count_error. */
    B1Thrown arityError(B1RequestContext ctx, int count) {
        int expected = count < required ? required : max;
        String limit = required == max ? "exactly" : count < required ? "at least" : "at most";
        return ctx.error("ArgumentCountError", name + "() expects " + limit + " " + expected + " argument"
                + (expected == 1 ? "" : "s") + ", " + count + " given");
    }

    /**
     * zend_handle_undef_args for a parameter a named call skipped: a required one is "not passed", an optional one
     * whose default php-src doesn't know must be passed explicitly; any other optional one reaches the module.
     */
    private void omitted(B1RequestContext ctx, int index) {
        if (index < required) throw ctx.error("ArgumentCountError", name + "(): Argument #" + (index + 1) + " ($"
                + paramName(index) + ") not passed");
        if (!BuiltinMetadata.defaultKnown(name, index)) throw ctx.error("ArgumentCountError", name + "(): Argument #"
                + (index + 1) + " ($" + paramName(index) + ") must be passed explicitly, because the default value is not known");
    }

    private void check(B1RequestContext ctx, int count) {
        if (count < required || count > max) throw arityError(ctx, count);
    }

    @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
        if (required > 0) throw arityError(ctx, 0);
        return module.run0(ctx, this);
    }
    @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
        check(ctx, 1);
        if (a == OMITTED) omitted(ctx, 0);
        return module.run1(ctx, this, a);
    }
    @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        check(ctx, 2);
        if (a == OMITTED) omitted(ctx, 0);
        if (b == OMITTED) omitted(ctx, 1);
        return module.run2(ctx, this, a, b);
    }
    @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        check(ctx, 3);
        if (a == OMITTED) omitted(ctx, 0);
        if (b == OMITTED) omitted(ctx, 1);
        if (c == OMITTED) omitted(ctx, 2);
        return module.run3(ctx, this, a, b, c);
    }
    @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
        check(ctx, args.length);
        for (int i = 0; i < args.length; i++) if (args[i] == OMITTED) omitted(ctx, i);
        return module.run(ctx, this, args);
    }
    @Override public Object invokeFrameless1(B1RequestContext ctx, B1Object self, Object a) {
        return module.frameless1(ctx, this, a);
    }
    @Override public Object invokeFrameless2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        return module.frameless2(ctx, this, a, b);
    }
    @Override Object sparse(B1RequestContext ctx, B1Object self, ShortNamed args) {
        Object[] values = new Object[args.count()];
        for (int i = 0; i < values.length; i++) values[i] = args.at(i);
        return invoke(ctx, self, values);
    }
}
