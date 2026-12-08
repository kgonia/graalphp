package pl.codeloom.php.b1.runtime;

/**
 * zend_get_call_trampoline_func: a call of a method the class lacks (or the scope cannot call) that runs __call or
 * __callStatic with the method's name and its arguments as an array. Arguments are borrowed (it consumes none).
 */
final class B1MagicCall extends B1Callable {
    private static final boolean[] EMPTY_BY_REF = new boolean[0];
    private static final String[] MAGIC_LOCALS = new String[]{"arguments"};
    private final B1Callable handler;
    private final String name;
    /** The name __call receives (an immutable string, one per stand-in). */
    private final B1Bytes nameBytes;

    B1MagicCall(B1Callable handler, String name, boolean isStatic) {
        this(handler, name, B1Bytes.ofUtf8(name), isStatic);
    }

    B1MagicCall(B1Callable handler, String name, B1Bytes nameBytes, boolean isStatic) {
        super(EMPTY_BY_REF, MAGIC_LOCALS);
        this.handler = handler;
        this.name = name;
        this.nameBytes = nameBytes;
        this.isStatic = isStatic;
        this.scope = handler.scope;
        this.display = handler.display == null ? name : handler.display.substring(0, Math.max(0, handler.display.indexOf("::") + 2)) + name;
        this.variadic = true;
        this.usesCalled = handler.usesCalled;
        this.strictTypes = handler.strictTypes;
        this.returnsByRef = handler.returnsByRef;
    }

    @Override boolean isMagicCall() { return true; }
    B1Callable handler() { return handler; }
    String name() { return name; }
    boolean sameAs(B1MagicCall other) {
        return B1Callable.same(handler, other.handler) && isStatic == other.isStatic && name.equals(other.name);
    }

    /** Runs the handler with the arguments' array, which it owns and releases. */
    private Object dispatch(B1RequestContext ctx, B1Object self, B1Array list) {
        if (ctx.nextNamedExtras != null) {
            B1Array extras = ctx.nextNamedExtras;
            ctx.nextNamedExtras = null;
            try {
                for (int i = 0; i < extras.size(); i++) {
                    list.putInit(ctx, extras.keyAt(i), extras.valueAt(i));
                }
            } finally {
                extras.release(ctx);
            }
        }
        Throwable pending = null;
        Object result = null;
        try { result = handler.invoke2(ctx, self, nameBytes, list); }
        catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(ctx, list, pending);
        B1Thrown.propagate(pending);
        return result;
    }
    @Override public Object invoke0(B1RequestContext ctx, B1Object self) { return dispatch(ctx, self, new B1Array(0)); }
    @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
        B1Array list = new B1Array(1);
        list.append(ctx, a);
        return dispatch(ctx, self, list);
    }
    @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        B1Array list = new B1Array(2);
        list.append(ctx, a);
        list.append(ctx, b);
        return dispatch(ctx, self, list);
    }
    @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        B1Array list = new B1Array(3);
        list.append(ctx, a);
        list.append(ctx, b);
        list.append(ctx, c);
        return dispatch(ctx, self, list);
    }
    @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
        B1Array list = new B1Array(args.length);
        for (Object arg : args) list.append(ctx, arg);
        return dispatch(ctx, self, list);
    }
}
