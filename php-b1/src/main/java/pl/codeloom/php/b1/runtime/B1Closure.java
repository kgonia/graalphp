package pl.codeloom.php.b1.runtime;

/** Captures hold their zvals independently of the frame that created the closure. */
public final class B1Closure extends B1Counted implements B1GcNode {
    B1Callable body;
    final long id;
    private final Object[] captures;
    /** The closure object's own static variables, created by its first static statement. */
    private java.util.LinkedHashMap<String, B1Ref> statics;
    /** Closure::call's closure runs with the called closure's own static variables (php-src copies the function
     * but shares its static_variables_ptr): it holds that closure while it lives. */
    private B1Closure staticsOf;
    java.util.Map<String, B1Ref> statics() {
        if (staticsOf != null) return staticsOf.statics();
        if (statics == null) statics = new java.util.LinkedHashMap<>();
        return statics;
    }
    java.util.Map<String, B1Ref> liveStatics() { return staticsOf != null ? staticsOf.liveStatics() : statics; }
    java.util.List<String> boundNames() {
        java.util.List<String> out = new java.util.ArrayList<>(captures.length + body.staticDecls.size());
        for (int i = 0; i < captures.length; i++)
            if (captures[i] != B1Frame.UNDEF) out.add(body.locals[body.arity() + i]);
        for (B1Callable.StaticDecl decl : body.staticDecls) out.add(decl.name());
        return out;
    }
    B1Object self;
    /** The called class (static::) of a closure without $this whose body reads it: its creator's (called_scope). */
    B1RequestContext.ClassDef called;
    String scope;
    boolean fake;
    private int owners = 1;
    public B1Closure(B1RequestContext ctx, B1Callable body, int count) { this(ctx,body,count,null); }
    public B1Closure(B1RequestContext ctx, B1Callable function, int count, B1Object self) {
        B1Callable body = function.canonical();
        this.fake = false;
        this.self = body.isStatic ? null : (B1Object)B1Object.retain(self);
        this.body = body;
        called = (body.usesCalled || body.scope != null) && this.self == null ? ctx.classRuntime.calledOrNull() : null;
        String curScope = ctx.scope();
        scope = body.scope != null && curScope != null ? curScope : body.scope;
        id = ctx.acquireObjectId();
        captures = new Object[count];
    }
    /** Closure in a constant expression: scope and called bind to the declaring class, not the caller's. */
    B1Closure(B1RequestContext ctx, B1Callable function, String scopeOwner, B1RequestContext.ClassDef calledDef) {
        B1Callable body = function.canonical();
        this.fake = false;
        this.self = null;
        this.body = body;
        this.scope = body.scope != null && scopeOwner != null ? scopeOwner : body.scope;
        this.called = calledDef;
        this.id = ctx.acquireObjectId();
        this.captures = new Object[0];
    }
    /** First-class callable fake closure wrapping a resolved function, method, static method or magic handler. */
    public B1Closure(B1RequestContext ctx, B1Callable function, B1Object self, B1RequestContext.ClassDef called, boolean fake) {
        B1Callable body = function.canonical();
        this.fake = fake;
        this.self = body.isStatic ? null : (B1Object) B1Object.retain(self);
        this.body = called != null && this.self == null ? B1CalledCallable.of(body, called) : body;
        this.called = called;
        this.scope = body.scope;
        this.id = ctx.acquireObjectId();
        this.captures = new Object[0];
    }
    private B1Closure(B1RequestContext ctx, B1Closure source, B1Object receiver, String newScope, B1RequestContext.ClassDef called) {
        this(ctx, source, receiver, newScope, called, false);
    }
    private B1Closure(B1RequestContext ctx, B1Closure source, B1Object receiver, String newScope, B1RequestContext.ClassDef called,
            boolean shareStatics) {
        body = source.body;
        fake = source.fake;
        id = ctx.acquireObjectId();
        self = (B1Object) B1Object.retain(receiver);
        scope = newScope;
        this.called = called;
        captures = new Object[source.captures.length];
        for (int i = 0; i < captures.length; i++) capture(i, source.captures[i]);
        if (shareStatics) {
            B1Closure owner = source.staticsOf != null ? source.staticsOf : source;
            owner.retain();
            staticsOf = owner;
        } else if (source.liveStatics() != null) source.liveStatics().forEach((name, slot) -> {
            B1Ref copy = new B1Ref();
            copy.set(ctx, slot.get());
            statics().put(name, copy);
        });
    }

    B1Closure copy(B1RequestContext ctx) { return new B1Closure(ctx, this, self, scope, called); }

    /** An empty shell for snapshot restore: only the id and captures array are set; fillFrom() completes it. */
    static B1Closure shell(B1RequestContext ctx, int captureCount) {
        B1Closure closure = new B1Closure(ctx, captureCount);
        return closure;
    }
    private B1Closure(B1RequestContext ctx, int captureCount) {
        this.id = ctx.acquireObjectId();
        this.captures = new Object[captureCount];
        this.body = null;
        this.self = null;
        this.called = null;
        this.scope = null;
        this.fake = false;
    }
    /** Completes a shell closure from a snapshot restore. */
    void fillFrom(B1Callable body, B1Object self, String scope, B1RequestContext.ClassDef called, boolean fake) {
        this.body = body;
        this.self = (B1Object) B1Object.retain(self);
        this.scope = scope;
        this.called = called;
        this.fake = fake;
    }
    int captureCount() { return captures.length; }

    /** Closure::bind/bindTo (do_closure_bind): the scope argument resolved first, then zend_valid_closure_binding. */
    B1Closure rebind(B1RequestContext ctx, B1Object receiver, Object newScope) {
        String target = null;
        if (newScope instanceof B1Object object) target = object.definition().lower();
        else if (newScope != null) {
            String name = newScope.toString();
            if (name.equals("static")) target = scope;
            else {
                B1RequestContext.ClassDef cls = ctx.classRuntime.lookup(name, true);
                if (cls == null) {
                    ctx.diagnostic("Warning", "Class \"" + name + "\" not found");
                    return null;
                }
                target = cls.lower();
            }
        }
        if (!validBinding(ctx, receiver, target)) return null;
        return new B1Closure(ctx, this, receiver, target,
                receiver != null ? receiver.definition() : target == null ? null : ctx.classDefinition(target));
    }
    /** Closure::call's closure: bound to receiver with its class as scope and called class, else null (warned). */
    B1Closure rebound(B1RequestContext ctx, B1Object receiver) {
        String target = receiver.definition().lower();
        if (!validBinding(ctx, receiver, target)) return null;
        B1Closure bound = new B1Closure(ctx, this, receiver, target, receiver.definition(), true);
        return bound;
    }
    /** zend_valid_closure_binding: false (after its warning) when the closure cannot take this $this and scope. */
    boolean validBinding(B1RequestContext ctx, B1Object receiver, String target) {
        String php9 = ", this will be an error in PHP 9";
        if (receiver != null) {
            if (body.isStatic) {
                ctx.diagnostic("Warning", "Cannot bind an instance to a static closure" + php9);
                return false;
            }
            if (fake && scope != null && !receiver.definition().isA(ctx.classDefinition(scope))) {
                String method = body.display == null ? "" : body.display.substring(body.display.indexOf("::") + 2);
                ctx.diagnostic("Warning", "Cannot bind method " + ctx.classDefinition(scope).name() + "::" + method
                        + "() to object of class " + receiver.definition().name() + php9);
                return false;
            }
        } else if (fake && scope != null && !body.isStatic) {
            ctx.diagnostic("Warning", "Cannot unbind $this of method" + php9);
            return false;
        } else if (!fake && self != null && body.usesThis) {
            ctx.diagnostic("Warning", "Cannot unbind $this of closure using $this" + php9);
            return false;
        }
        if (target != null && !target.equals(scope) && ctx.classDefinition(target).declaration() == null) {
            ctx.diagnostic("Warning", "Cannot bind closure to scope of internal class " + ctx.classDefinition(target).name() + php9);
            return false;
        }
        if (fake && !java.util.Objects.equals(target, scope)) {
            ctx.diagnostic("Warning", "Cannot rebind scope of closure created from " + (scope == null ? "function" : "method") + php9);
            return false;
        }
        return true;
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
    /** Whether a frame entered for fn runs this closure's body (directly, or under its called-class or magic wrapper). */
    boolean enters(B1Callable fn) {
        return B1Callable.same(body, fn) || body instanceof B1CalledCallable cc && B1Callable.same(cc.target(), fn)
                || body instanceof B1MagicCall magic && B1Callable.same(magic.handler(), fn);
    }
    /** zend_closure_compare: two fake closures are equal when wrapping the same callable, $this, and called scope. */
    boolean fakeEquals(B1Closure other) {
        if (!fake || !other.fake || self != other.self || called != other.called) return false;
        B1Callable a = body instanceof B1CalledCallable cc ? cc.target() : body;
        B1Callable b = other.body instanceof B1CalledCallable cc ? cc.target() : other.body;
        if (B1Callable.same(a, b)) return true;
        return a instanceof B1MagicCall ma && b instanceof B1MagicCall mb && ma.sameAs(mb);
    }
    public int gcCount() { return owners; }
    public void gcEdges(java.util.function.Consumer<Object> visit) {
        visit.accept(self);
        visit.accept(staticsOf);
        for (var capture : captures) visit.accept(capture);
        if (statics != null) for (B1Ref slot : statics.values()) visit.accept(slot);
    }
    void releaseBootstrapAlloc() { --owners; }
    void retain() { owners++; }
    void release(B1RequestContext ctx) {
        int remaining = --owners;
        if ((gcState < 0) != (remaining > 0)) ctx.cycles.dropped(ctx,this,remaining);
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
        B1Closure shared = staticsOf;
        staticsOf = null;
        try { B1Object.release(ctx,shared); } catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
        B1Thrown.propagate(pending);
    }
}
