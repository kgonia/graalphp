package pl.codeloom.php.b1.runtime;

/**
 * Lightweight polymorphic fast-path callable cached by {@link B1MethodSite} for trivial 0-argument constant/literal
 * getters ({@code return 'id';}, {@code return true;}, {@code return null;}, {@code return self::CONST;},
 * {@code return static::CONST;}, {@code return [];}, or empty void methods). Returns the pre-resolved immutable
 * value directly without pushing a {@link B1Frame} or performing RC operations, forwarding any extra-argument call
 * to the real compiled {@code delegate}.
 */
final class B1ConstGetterCallable extends B1Callable {
    private static final boolean[] NO_REFS = {};
    private static final String[] NO_LOCALS = {};

    private final B1Callable delegate;
    private final Object value;

    B1ConstGetterCallable(B1Callable delegate, Object value) {
        super(NO_REFS, NO_LOCALS);
        adopt(delegate);
        this.consumes = delegate.consumes;
        this.delegate = delegate;
        this.value = value;
    }

    @Override
    public Object invoke0(B1RequestContext ctx, B1Object self) {
        if (ctx.clearDiscard(this)) return null;
        return value;
    }

    @Override
    public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
        ctx.forwardCallState(this, delegate);
        return delegate.invoke1(ctx, self, a);
    }

    @Override
    public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        ctx.forwardCallState(this, delegate);
        return delegate.invoke2(ctx, self, a, b);
    }

    @Override
    public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        ctx.forwardCallState(this, delegate);
        return delegate.invoke3(ctx, self, a, b, c);
    }

    @Override
    public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
        ctx.forwardCallState(this, delegate);
        return delegate.invoke(ctx, self, args);
    }
}
