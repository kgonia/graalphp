package pl.codeloom.php.b1.runtime;

/** Captures hold their zvals independently of the frame that created the closure. */
public final class B1Closure extends B1Counted implements B1GcNode {
    final B1Callable body;
    final long id;
    private final Object[] captures;
    /** The closure object's own static variables, created by its first static statement. */
    private java.util.LinkedHashMap<String, B1Ref> statics;
    java.util.Map<String, B1Ref> statics() {
        if (statics == null) statics = new java.util.LinkedHashMap<>();
        return statics;
    }
    java.util.Map<String, B1Ref> liveStatics() { return statics; }
    java.util.List<String> boundNames() {
        java.util.List<String> out = new java.util.ArrayList<>(captures.length + body.staticDecls.size());
        for (int i = 0; i < captures.length; i++)
            if (captures[i] != B1Frame.UNDEF) out.add(body.locals[body.arity() + i]);
        for (B1Callable.StaticDecl decl : body.staticDecls) out.add(decl.name());
        return out;
    }
    B1Object self;
    /** The called class (static::) of a closure without $this whose body reads it: its creator's (called_scope). */
    final B1RequestContext.ClassDef called;
    /** The bound class scope of the closure (resolves trait closures to the using class's scope). */
    final String scope;
    /** True for first-class callables (f(...), $o->m(...), Cls::m(...)): fake closure wrapping an existing callable. */
    final boolean fake;
    private int owners = 1;
    public B1Closure(B1RequestContext ctx, B1Callable body, int count) { this(ctx,body,count,null); }
    public B1Closure(B1RequestContext ctx, B1Callable body, int count, B1Object self) {
        this.fake = false;
        this.self = body.isStatic ? null : (B1Object)B1Object.retain(self);
        this.body = body;
        called = (body.usesCalled || body.scope != null) && this.self == null ? ctx.classRuntime.calledOrNull() : null;
        String curScope = ctx.scope();
        scope = body.scope != null && curScope != null ? curScope : body.scope;
        id = ctx.acquireObjectId();
        captures = new Object[count];
    }
    /** First-class callable fake closure wrapping a resolved function, method, static method or magic handler. */
    public B1Closure(B1RequestContext ctx, B1Callable body, B1Object self, B1RequestContext.ClassDef called, boolean fake) {
        this.fake = fake;
        this.self = body.isStatic ? null : (B1Object) B1Object.retain(self);
        this.body = called != null && this.self == null ? B1CalledCallable.of(body, called) : body;
        this.called = called;
        this.scope = body.scope;
        this.id = ctx.acquireObjectId();
        this.captures = new Object[0];
    }
    public B1Closure capture(int i, Object value) {
        if (value instanceof B1Ref ref) ref.bind();
        else B1Object.retain(value);
        captures[i] = value;
        return this;
    }
    B1Array debugInfo(B1RequestContext ctx) {
        B1Array info = new B1Array(6);
        int closureIdx = body.display == null ? -1 : body.display.indexOf("{closure:");
        if (fake || closureIdx < 0) {
            info.put(ctx, "function", body.display == null ? "" : body.display);
        } else {
            info.put(ctx, "name", body.display.substring(closureIdx));
            info.put(ctx, "file", body.declaredFile);
            info.put(ctx, "line", (long) body.declaredLine);
        }
        if (captures.length > 0) {
            B1Array values = new B1Array(captures.length);
            for (int i = 0; i < captures.length; i++)
                if (captures[i] != B1Frame.UNDEF) values.put(ctx, body.locals[body.arity() + i], captures[i]);
            info.put(ctx, "static", values);
            values.release(ctx);
        }
        if (self != null) info.put(ctx, "this", self);
        if (body.isMagicCall()) {
            B1Array params = new B1Array(1);
            params.put(ctx, "$arguments", "<optional>");
            info.put(ctx, "parameter", params);
            params.release(ctx);
        } else if (body.arity() > 0) {
            B1Array params = new B1Array(body.arity());
            for (int i = 0; i < body.arity(); i++) params.put(ctx, (body.byRef(i) ? "&$" : "$") + body.locals[i],
                    i < body.requiredParams ? "<required>" : "<optional>");
            info.put(ctx, "parameter", params);
            params.release(ctx);
        }
        return info;
    }
    Object capture(int index) { return captures[index]; }
    B1Array usedVariables(B1RequestContext ctx) {
        B1Array result = new B1Array(captures.length);
        for (int i = 0; i < captures.length; i++)
            if (captures[i] != B1Frame.UNDEF) result.put(ctx, body.locals[body.arity() + i], captures[i]);
        return result;
    }
    boolean hasCaptures() { return captures.length != 0; }
    /** zend_closure_compare: two fake closures are equal when wrapping the same callable, $this, and called scope. */
    boolean fakeEquals(B1Closure other) {
        if (!fake || !other.fake || self != other.self || called != other.called) return false;
        B1Callable a = body instanceof B1CalledCallable cc ? cc.target() : body;
        B1Callable b = other.body instanceof B1CalledCallable cc ? cc.target() : other.body;
        if (a == b) return true;
        return a instanceof B1MagicCall ma && b instanceof B1MagicCall mb && ma.sameAs(mb);
    }
    public int gcCount() { return owners; }
    public void gcEdges(java.util.function.Consumer<Object> visit) {
        visit.accept(self);
        for (var capture : captures) visit.accept(capture);
        if (statics != null) for (B1Ref slot : statics.values()) visit.accept(slot);
    }
    void retain() { owners++; }
    void release(B1RequestContext ctx) {
        int remaining = --owners;
        if (inGcRoots != (remaining > 0)) ctx.cycles.dropped(ctx,this,remaining);
        if (remaining != 0) return;
        try { clear(ctx); } finally { ctx.releaseObjectId(id); }
    }
    void clear(B1RequestContext ctx) {
        Throwable pending = null;
        for (int i = 0; i < captures.length; i++) {
            Object old = captures[i];
            captures[i] = null;
            try { B1Object.release(ctx,old); }
            catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
        }
        if (statics != null) {
            java.util.List<B1Ref> slots = java.util.List.copyOf(statics.values());
            statics = null;
            for (B1Ref slot : slots) {
                try { slot.unbind(ctx); }
                catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
            }
        }
        var receiver = self;
        self = null;
        try { B1Object.release(ctx,receiver); } catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
        B1Thrown.propagate(pending);
    }
}
