package pl.codeloom.php.b1.runtime;

/**
 * Lightweight polymorphic fast-path callable cached by {@link B1MethodSite} for trivial 1-argument 1-property
 * setters ({@code $this->prop = $v;} returning {@code null}/void or {@code $this} on a plain non-hooked,
 * non-readonly declared slot). Writes {@code self.slots[slot]} directly without pushing a {@link B1Frame}, falling
 * back to the real compiled {@code delegate} on parameter/property type coercion or mismatch, boxed {@link B1Ref}
 * slots, destructible/counted old values, frame-mode outgoing sends, or wrong argument counts.
 */
final class B1SetterCallable extends B1Callable {
    private static final boolean[] ONE_BY_VAL = {false};

    private final B1Callable delegate;
    private final int slot;
    private final int paramTypeKind;
    private final int propTypeKind;
    private final boolean returnsThis;
    private final boolean scalarParam;

    B1SetterCallable(B1Callable delegate, int slot, int paramTypeKind, int propTypeKind, boolean returnsThis) {
        super(ONE_BY_VAL, new String[]{delegate.locals[0]});
        adopt(delegate);
        this.consumes = delegate.consumes;
        this.delegate = delegate;
        this.slot = slot;
        this.paramTypeKind = paramTypeKind;
        this.propTypeKind = propTypeKind == paramTypeKind ? B1RequestContext.MethodSites.TYPE_MIXED : propTypeKind;
        this.returnsThis = returnsThis;
        int pBase = paramTypeKind & 7;
        int fBase = propTypeKind & 7;
        this.scalarParam = (pBase >= B1RequestContext.MethodSites.TYPE_INT && pBase <= B1RequestContext.MethodSites.TYPE_BOOL)
                || (fBase >= B1RequestContext.MethodSites.TYPE_INT && fBase <= B1RequestContext.MethodSites.TYPE_BOOL);
    }

    @Override
    public Object invoke0(B1RequestContext ctx, B1Object self) {
        ctx.forwardCallState(this, delegate);
        return delegate.invoke0(ctx, self);
    }

    @Override
    public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
        B1Frame caller = ctx.frame();
        if ((caller == null || !caller.hasOutgoing())
                && (paramTypeKind != B1RequestContext.MethodSites.TYPE_MIXED
                    ? B1RequestContext.MethodSites.fastAccepts(paramTypeKind, a)
                    : a != B1Callable.OMITTED && !(a instanceof B1Callable.ShortNamed) && !(a instanceof B1Ref))
                && (propTypeKind == B1RequestContext.MethodSites.TYPE_MIXED
                    || B1RequestContext.MethodSites.fastAccepts(propTypeKind, a))) {
            Object old = self.slots[slot];
            if (!B1Object.counted(old)) {
                writeSlot(ctx, self, a);
                return finish(ctx, self);
            }
            return overwriteCounted(ctx, self, a, old);
        }
        return fallback1(ctx, self, a);
    }

    private Object overwriteCounted(B1RequestContext ctx, B1Object self, Object a, Object old) {
        if (old instanceof B1Array arr) {
            if (arr.frozen) {
                writeSlot(ctx, self, a);
                return finish(ctx, self);
            }
            if (arr.uniqueScalar()) {
                writeSlot(ctx, self, a);
                arr.release(ctx);
                return finish(ctx, self);
            }
        }
        return fallback1(ctx, self, a);
    }

    private void writeSlot(B1RequestContext ctx, B1Object self, Object a) {
        if (ctx.moved == this) {
            ctx.moved = null;
            if (!scalarParam && B1Object.counted(a)) self.markCounted();
        } else if (!scalarParam && B1Object.retainCheck(a)) {
            self.markCounted();
        }
        self.slots[slot] = a;
    }

    private Object finish(B1RequestContext ctx, B1Object self) {
        if (ctx.clearDiscard(this) || !returnsThis) return null;
        return B1Object.retain(self);
    }

    private Object fallback1(B1RequestContext ctx, B1Object self, Object a) {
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
