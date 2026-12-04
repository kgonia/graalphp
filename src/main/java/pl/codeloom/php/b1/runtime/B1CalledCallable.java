package pl.codeloom.php.b1.runtime;

/**
 * A static method called through a callable that names a class below the method's own ('B::create' for A's
 * create, [B::class, 'create']): the callee's called class (static::) is the named class, as zend_is_callable's
 * fcc.called_scope makes it. Only methods that read their called class are wrapped.
 */
final class B1CalledCallable extends B1Callable {
    private final B1Callable target;
    private final B1RequestContext.ClassDef called;

    private B1CalledCallable(B1Callable target, B1RequestContext.ClassDef called, boolean[] byRef) {
        super(byRef, target.locals);
        this.target = target;
        this.called = called;
        this.isStatic = target.isStatic;
        this.scope = target.scope;
        this.display = target.display;
        this.visibility = target.visibility;
        this.variadic = target.variadic;
        this.usesCalled = true;
        this.strictTypes = target.strictTypes;
        this.returnsByRef = target.returnsByRef;
        this.refTail = target.refTail;
        this.hasByRef = target.hasByRef;
        this.requiredParams = target.requiredParams;
        this.declaredFile = target.declaredFile;
    }
    @Override boolean isMagicCall() { return target.isMagicCall(); }
    /** The target as called with called as its called class. */
    static B1Callable of(B1Callable target, B1RequestContext.ClassDef called) {
        if (!target.usesCalled || called == null || called.lower().equals(target.scope)) return target;
        boolean[] byRef = new boolean[target.arity()];
        for (int i = 0; i < byRef.length; i++) byRef[i] = target.byRef(i);
        return new B1CalledCallable(target, called, byRef);
    }

    B1Callable target() { return target; }
    B1RequestContext.ClassDef called() { return called; }
    private void prepare(B1RequestContext ctx) { ctx.classRuntime.prepareCallable(target, called); }
    @Override public Object invoke0(B1RequestContext ctx, B1Object self) { prepare(ctx); return target.invoke0(ctx, self); }
    @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { prepare(ctx); return target.invoke1(ctx, self, a); }
    @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        prepare(ctx);
        return target.invoke2(ctx, self, a, b);
    }
    @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        prepare(ctx);
        return target.invoke3(ctx, self, a, b, c);
    }
    @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { prepare(ctx); return target.invoke(ctx, self, args); }
}
