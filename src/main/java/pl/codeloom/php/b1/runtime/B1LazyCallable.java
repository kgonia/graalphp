package pl.codeloom.php.b1.runtime;

/**
 * A function of a lazily linked unit (B1Compiler): its metadata without its code. The first call links it (its class is
 * emitted, linted and defined then) and every call runs the linked callable; a call site that caches its resolution
 * keeps the linked callable itself ({@link #linked}), so a warm call does not pass through the stub.
 * <p>
 * PHP sees the stub: the function table, class method tables, closures and Reflection hold it, and the linked
 * callable's {@link B1Callable#canonical} is it. Frames run the linked callable, so identity tests between a frame's
 * callable and a held one go through {@link B1Callable#same}. A call through the stub hands the caller's move and
 * discard requests (made for the stub) to the linked callable, as {@link B1RequestContext#handOff} describes.
 */
public final class B1LazyCallable extends B1Callable {
    private volatile B1Callable target;

    public B1LazyCallable(B1Code code, boolean[] byRef, String[] locals) {
        super(byRef, locals);
        this.functionCode = code;
    }

    @Override public B1Callable linked(B1RequestContext ctx) {
        B1Callable linked = target;
        return linked != null ? linked : link(ctx);
    }
    @Override B1Callable linkedOrNull() { return target; }

    private B1Callable link(B1RequestContext ctx) {
        synchronized (functionCode) {
            B1Callable linked = target;
            if (linked == null) {
                linked = functionCode.link(ctx, this);
                linked.origin = this;
                target = linked;
            }
            return linked;
        }
    }

    private B1Callable handOff(B1RequestContext ctx) {
        B1Callable linked = linked(ctx);
        ctx.handOff(this, linked);
        return linked;
    }

    @Override public Object invoke0(B1RequestContext ctx, B1Object self) { return handOff(ctx).invoke0(ctx, self); }
    @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { return handOff(ctx).invoke1(ctx, self, a); }
    @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        return handOff(ctx).invoke2(ctx, self, a, b);
    }
    @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        return handOff(ctx).invoke3(ctx, self, a, b, c);
    }
    @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { return handOff(ctx).invoke(ctx, self, args); }
    @Override public int resumeFrame(B1RequestContext ctx, B1Object self, B1Frame frame) {
        return linked(ctx).resumeFrame(ctx, self, frame);
    }

    /** A copy is a function of its own (its metadata differs): it links its own callable, of the same class. */
    @Override public B1Callable copyFor(String scope, String display, int visibility, boolean isStatic) {
        B1LazyCallable copy = (B1LazyCallable) super.copyFor(scope, display, visibility, isStatic);
        copy.target = null;
        return copy;
    }
    @Override public B1Callable withInheritance(int access, String root) {
        B1LazyCallable copy = (B1LazyCallable) super.withInheritance(access, root);
        copy.target = null;
        return copy;
    }
}
