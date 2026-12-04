package pl.codeloom.php.b1.runtime;

/**
 * A method of ext/date's OOP classes (DateTime, DateTimeImmutable, DateTimeZone, DateInterval, DatePeriod and
 * InternalIterator): fixed-arity entries pass scalars without allocating an Object[] (B1-06), named calls with
 * skipped parameters route through {@link #sparse}, and DateTimeImmutable's mutators carry PHP 8.5's #[\NoDiscard].
 */
final class B1DateMethod extends B1Callable {
    final int kind;
    final int min;
    final boolean immutable;
    final boolean noDiscard;

    B1DateMethod(String scope, String display, int kind, boolean isStatic, boolean immutable, boolean noDiscard,
                 int min, String... params) {
        super(new boolean[params.length], params);
        this.scope = scope;
        this.root = scope;
        this.display = display;
        this.kind = kind;
        this.isStatic = isStatic;
        this.immutable = immutable;
        this.noDiscard = noDiscard;
        this.min = min;
        this.requiredParams = min;
    }

    static B1DateMethod instance(String scope, String cls, String name, int kind, boolean immutable, int min,
                                 String... params) {
        return new B1DateMethod(scope, cls + "::" + name, kind, false, immutable, false, min, params);
    }

    static B1DateMethod noDiscard(String scope, String cls, String name, int kind, int min, String... params) {
        return new B1DateMethod(scope, cls + "::" + name, kind, false, true, true, min, params);
    }

    static B1DateMethod staticMethod(String scope, String cls, String name, int kind, boolean immutable,
                                     boolean usesCalled, int min, String... params) {
        B1DateMethod m = new B1DateMethod(scope, cls + "::" + name, kind, true, immutable, false, min, params);
        m.usesCalled = usesCalled;
        return m;
    }

    B1Thrown arityError(B1RequestContext ctx, int count) {
        int max = arity();
        int expected = count < min ? min : max;
        String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
        return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                + (expected == 1 ? "" : "s") + ", " + count + " given");
    }

    @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
        return B1DateClasses.dispatch(ctx, this, self, 0, OMITTED, OMITTED, OMITTED, OMITTED);
    }

    @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
        return B1DateClasses.dispatch(ctx, this, self, 1, a, OMITTED, OMITTED, OMITTED);
    }

    @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        return B1DateClasses.dispatch(ctx, this, self, 2, a, b, OMITTED, OMITTED);
    }

    @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        return B1DateClasses.dispatch(ctx, this, self, 3, a, b, c, OMITTED);
    }

    @Override Object sparse(B1RequestContext ctx, B1Object self, ShortNamed args) {
        return B1DateClasses.dispatch(ctx, this, self, args.count(), args.at(0), args.at(1), args.at(2), args.at(3));
    }

    @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
        int n = args.length;
        if (n > arity()) {
            B1Frame caller = ctx.frame();
            if (caller != null && caller.takeDiscard(this) && noDiscard) {
                B1DateClasses.warnNoDiscard(ctx, this);
            }
            if (usesCalled) ctx.classRuntime.takeStaticCalled(self, scope);
            throw arityError(ctx, n);
        }
        return B1DateClasses.dispatch(ctx, this, self, n,
                n > 0 ? args[0] : OMITTED,
                n > 1 ? args[1] : OMITTED,
                n > 2 ? args[2] : OMITTED,
                n > 3 ? args[3] : OMITTED);
    }
}
