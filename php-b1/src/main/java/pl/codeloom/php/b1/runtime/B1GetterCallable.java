package pl.codeloom.php.b1.runtime;

/**
 * Lightweight polymorphic fast-path callable cached by {@link B1MethodSite} for trivial 0-argument 1-property getters
 * ({@code return $this->prop;} on a plain non-hooked declared slot). Reads {@code self.slots[slot]} directly without
 * pushing a {@link B1Frame}, falling back to the real compiled {@code delegate} on uninitialized typed properties,
 * boxed {@link B1Ref} slots, return-type coercion/mismatch, or extra arguments.
 */
final class B1GetterCallable extends B1Callable {
    private static final boolean[] NO_REFS = {};
    private static final String[] NO_LOCALS = {};

    private final B1Callable delegate;
    private final int slot;
    private final int typeKind;
    private final boolean scalar;

    B1GetterCallable(B1Callable delegate, int slot, int typeKind) {
        super(NO_REFS, NO_LOCALS);
        adopt(delegate);
        this.consumes = delegate.consumes;
        this.delegate = delegate;
        this.slot = slot;
        this.typeKind = typeKind;
        int base = typeKind & 7;
        this.scalar = base >= B1RequestContext.MethodSites.TYPE_INT && base <= B1RequestContext.MethodSites.TYPE_BOOL;
    }

    @Override
    public Object invoke0(B1RequestContext ctx, B1Object self) {
        Object v = self.slots[slot];
        if (v != B1Object.UNINIT && !(v instanceof B1Ref)
                && B1RequestContext.MethodSites.fastAccepts(typeKind, v)) {
            if (ctx.clearDiscard(this)) return null;
            return scalar ? v : B1Object.retain(v);
        }
        return fallback0(ctx, self);
    }

    private Object fallback0(B1RequestContext ctx, B1Object self) {
        ctx.forwardCallState(this, delegate);
        return delegate.invoke0(ctx, self);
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
