package pl.codeloom.php.b1.runtime;

/** Logical PHP frame. Generated code names CVs and live ranges by stable index. */
public final class B1Frame {
    private static final class HostCallee extends B1Callable {
        private static final boolean[] NO_REFS = {};
        private static final String[] NO_LOCALS = {};
        HostCallee(String file, String display, boolean strictTypes) {
            super(NO_REFS, NO_LOCALS);
            this.declaredFile = file;
            this.display = display;
            this.strictTypes = strictTypes;
        }
        @Override public Object invoke0(B1RequestContext ctx, B1Object self) { throw new UnsupportedOperationException(); }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { throw new UnsupportedOperationException(); }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { throw new UnsupportedOperationException(); }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { throw new UnsupportedOperationException(); }
    }
    private static final B1Callable HOST_CALLEE = new HostCallee("[host]", "{host}", false);

    B1Frame caller;
    /** The callable running in this frame (always non-null on live frames; holds immutable file/display/scope/locals). */
    B1Callable callee;
    public int line;
    /** The called class (late static binding) of a call whose code reads it; null: the scope's class or $this's. */
    B1RequestContext.ClassDef called;
    /** The active $this of a frame whose code reads its called class (for relative callables like 'self::inst'). */
    public B1Object calledThis;
    /** Unified value storage for frame-mode frames: locals [localBase, localBase+localCount) followed by
     * temps [tempBase, tempBase+tempCount). Points to ctx.valueStack when pooled, or a private array for
     * generators/fibers. Null for fast frames. */
    private Object[] stack;
    int localBase, localCount, tempBase, tempCount;
    static final Object[] NO_TEMPS = {};
    /** Sentinel stored in a frame-mode local slot for a defined PHP null (null slot = undefined). */
    private static final Object DEFINED_NULL = new Object();
    private static final int[] NO_SENDS = {};
    private int[] outgoing = NO_SENDS;
    private int outgoingCount;
    boolean top, eval;
    private boolean frameSpecial;
    final boolean pooled;
    boolean internalCall, returnRef;
    private boolean slowState, callerBusy;
    private long globalVersion = -1;
    private java.util.LinkedHashMap<String, B1Ref> dynamic;
    private static final Object[] NO_EXTRAS = {};
    private Object[] extras;
    private B1Array namedExtras;
    private Object extra0;
    private boolean hasExtra0;
    private B1Callable discardedCall;
    private boolean discardReturn;
    /** The caller discards this call's result (a fast body's return of a dead CV then keeps the CV). */
    public boolean discardsResult() { return discardReturn; }
    /** A dead CV that a fast body's return moved into the result: released as nothing, unless the caller discards
     * the result, which the leave then releases in this CV's place (leaveDiscarded, unwindMoving). */
    public static final Object MOVED = new Object();

    public String file() { return callee == null ? null : callee.declaredFile; }
    public String function() { return callee == null ? null : callee.evalBody ? "eval" : callee.display; }
    String[] names() { return callee.locals; }
    boolean staticCall() { return callee.isStatic; }
    boolean strictTypes() { return callee.strictTypes; }
    String scope() {
        if (closure != null) return closure.scope;
        return eval && caller != null ? caller.scope() : callee.scope;
    }
    void setClosure(B1Closure c) { closure = c; slowState = true; }
    void setCalled(B1RequestContext.ClassDef c, B1Object self) { called = c; calledThis = self; slowState = true; }

    public void discardCallResult(B1Callable target) { discardedCall = target; slowState = true; callerBusy = true; }
    /** A callee's entry takes the caller's discard request: true when it was made for that callee. */
    boolean takeDiscard(B1Callable fn) {
        B1Callable target = discardedCall;
        if (target == null) return false;
        discardedCall = null;
        callerBusy = outgoingCount != 0;
        return target == fn;
    }
    /** A frame-based caller registered sends that its callee's entry releases (bound()). */
    boolean hasOutgoing() { return outgoingCount != 0; }
    boolean hasDiscard() { return discardedCall != null; }
    /** Whether this frame's pending call of fn discards its result (the callee has not taken the flag yet). */
    boolean discards(B1Callable fn) { return discardedCall == fn; }
    /** The frame of a leaf call, built when something first needed it: what its entry recorded so far. */
    void materialized(int line, int arity, Object a0, Object a1, Object a2) {
        this.line = line;
        passed = sent = arity;
        m0 = a0; m1 = a1; m2 = a2;
    }
    /** A leaf call's positional argument becomes its CV (flags of B1RequestContext.enterLeaf: 1 moved). <= 27 B. */
    public static Object takeArgument(B1RequestContext ctx, Object value, int flags) {
        if ((flags & 1) != 0) {
            if (value instanceof B1Ref) return takeMovedRef(ctx, value);
            return value;
        }
        return takeBorrowed(ctx, value);
    }
    /** The unused result of a call whose caller discards it; a failing release becomes the pending throw. */
    public static Throwable discarded(B1RequestContext ctx, Object value) {
        try { B1Object.release(ctx, value); return null; }
        catch (Throwable ex) { return ex; }
    }
    /** The end of a leaf call that never needed its frame, after its CVs: endLeave without a frame. */
    public static Object leafResult(B1RequestContext ctx, Throwable pending, Object result) {
        if (pending == null) return result;
        try { B1Object.release(ctx, result); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        B1Thrown.propagate(pending);
        return result;
    }

    /** Heap-backed frame (generators, fibers, synthetic host frames). */
    B1Frame(B1Frame caller, B1Callable fn, Object[] stack, int localCount, int tempCount, boolean top, boolean eval) {
        this.caller = caller;
        this.callee = fn;
        this.top = top;
        this.eval = eval;
        this.frameSpecial = top || eval;
        this.fast = stack == null;
        this.pooled = false;
        this.stack = stack;
        this.localBase = 0;
        this.localCount = localCount;
        this.tempBase = localCount;
        this.tempCount = tempCount;
    }

    /** Pooled frame constructor (either fast frame or pooled frame-mode frame). */
    private B1Frame(boolean fast, boolean pooled) {
        this.fast = fast;
        this.pooled = pooled;
    }

    /** Synthetic frame for host/reflection calls. */
    static B1Frame host(B1Frame caller, String file, String function, boolean strictTypes) {
        B1Callable fn = !strictTypes && "[host]".equals(file) && "{host}".equals(function)
                ? HOST_CALLEE : new HostCallee(file, function, strictTypes);
        return new B1Frame(caller, fn, NO_TEMPS, 0, 0, false, false);
    }

    /** A pooled fast frame: the request reuses it at the same depth of its fast-call stack. */
    static B1Frame pooled() { return new B1Frame(true, false); }
    /** A pooled frame-mode frame: the request reuses it at the same depth of its frame-call stack. */
    static B1Frame pooledFrame() { return new B1Frame(false, true); }
    /** Re-enters a pooled fast frame. Immutable per-callee metadata is read through callee on demand. */
    B1Frame reenter(B1Frame caller, B1Callable fn) {
        this.caller = caller;
        this.callee = fn;
        return this;
    }
    /** Re-enters a pooled frame-mode frame backed by ctx's flat value stack. */
    void reenterFrame(B1Frame caller, B1Callable fn, Object[] stack, int base, int localCount, int tempCount,
                      boolean top, boolean eval) {
        this.caller = caller;
        this.callee = fn;
        this.stack = stack;
        this.localBase = base;
        this.localCount = localCount;
        this.tempBase = base + localCount;
        this.tempCount = tempCount;
        this.top = top;
        this.eval = eval;
        this.frameSpecial = top || eval;
        this.globalVersion = -1;
    }
    void updateStack(Object[] next) { this.stack = next; }
    /** A fast frame left its call: drop what it borrowed or owned so the pool retains no PHP value. <= 33 B. */
    void retire() {
        caller = null;
        callee = null;
        clearSlots();
        if (slowState || nextClosure != null) retireSlow();
    }
    private void clearSlots() {
        calledThis = null;
        m0 = m1 = m2 = m3 = null;
    }
    /** A pooled frame-mode frame left its call: clear every mutable field so the pool retains no PHP value or flag. */
    void retireFrame() {
        caller = null;
        callee = null;
        called = null;
        calledThis = null;
        stack = null;
        localBase = localCount = tempBase = tempCount = 0;
        top = eval = frameSpecial = false;
        line = 0;
        passed = 0;
        pc = 0;
        result = null;
        pending = null;
        globalVersion = -1;
        internalCall = returnRef = false;
        discardReturn = false;
        discardedCall = null;
        callerBusy = false;
        staticCreated = false;
        dynamic = null;
        extras = null;
        namedExtras = null;
        closure = nextClosure = null;
        suspended = null;
        if (outgoing.length > 32) { outgoing = NO_SENDS; outgoingCount = 0; }
        else if (outgoingCount != 0) { java.util.Arrays.fill(outgoing, 0); outgoingCount = 0; }
        if (slowState || generator != null) retireSlow();
    }
    private void retireSlow() {
        slowState = false;
        callerBusy = false;
        line = 0;
        result = null;
        mirrors = null;
        extras = null;
        namedExtras = null;
        extra0 = null;
        hasExtra0 = false;
        closure = nextClosure = null;
        discardedCall = null;
        discardReturn = false;
        slowOutgoing = false;
        internalCall = false;
        if (outgoingCount != 0 || outgoing.length > 32) clearOutgoing();
        pending = null;
        suspended = null;
        called = null;
        movedResult = null;
        unchecked = null;
        generator = null;
    }
    private void clearOutgoing() {
        if (outgoing.length > 32) { outgoing = NO_SENDS; outgoingCount = 0; }
        else if (outgoingCount != 0) { java.util.Arrays.fill(outgoing, 0); outgoingCount = 0; }
    }

    // ------------------------------------------------------------------ fast frames
    // A fast frame's CVs and temporaries live in the generated method's JVM locals. A CV local holds UNDEF, a
    // plain value it owns, or (once the CV is a reference or a written place) a B1Ref binding it owns. The frame
    // keeps the call metadata: caller, line, scope, the passed arguments' current values (mirrors, for traces and
    // func_get_args) and extra arguments.
    /** An undefined CV in a fast frame's JVM local. Never a PHP value. */
    public static final Object UNDEF = new Object();
    private static final int SMALL_LONG_LIMIT = 16384;
    private static final Long[] SMALL_LONGS = new Long[SMALL_LONG_LIMIT];
    static {
        for (int i = 0; i < SMALL_LONGS.length; i++) SMALL_LONGS[i] = Long.valueOf(i);
    }
    public static final Object LM1 = Long.valueOf(-1L), L0 = SMALL_LONGS[0], L1 = SMALL_LONGS[1],
            L2 = SMALL_LONGS[2], L3 = SMALL_LONGS[3];
    /** Fast boxing for small non-negative ints (0..16383) without heap allocation; <= 22 B (C2 MaxInlineSize). */
    public static Long boxLong(long v) {
        if ((v & ~(SMALL_LONG_LIMIT - 1L)) == 0L) return SMALL_LONGS[(int) v];
        return Long.valueOf(v);
    }
    final boolean fast;
    private boolean moved, slowOutgoing;
    // m0..m3: the first parameters' trace mirrors (public: generated code stores them directly).
    private Object[] mirrors;
    private int sent;

    /** Binds the call: consumes a mover's ownership, records extras. Parameters follow with {@link #param}. */
    /** Returns true when the call is positional within the fixed arguments: the generated code then binds each
     * parameter from its argument with {@link #take}. Otherwise it calls {@link #param}. */
    /** Arity-0 lean bindFast for non-variadic 0-param fast functions (no arity/ShortNamed/count checks). */
    public boolean bindFast0(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        B1Frame from = caller;
        Object o = B1Callable.OMITTED;
        if (args == null && first == o && second == o && third == o && ctx.moved != fn && (from == null || !from.callerBusy)) {
            moved = false;
            sent = passed = 0;
            return true;
        }
        return bindFastFixedSlow(ctx, fn, args, first, second, third);
    }
    /** Arity-1 lean bindFast for non-variadic 1-param fast functions (no fn.arity()/arity<=4 checks). */
    public boolean bindFast1(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        B1Frame from = caller;
        Object o = B1Callable.OMITTED;
        if (args == null && second == o && third == o && !(first instanceof B1Callable.ShortNamed)
                && (from == null || !from.callerBusy)) {
            if (ctx.moved == fn) { ctx.moved = null; moved = true; } else moved = false;
            sent = passed = first == o ? 0 : 1;
            return true;
        }
        return bindFastFixedSlow(ctx, fn, args, first, second, third);
    }
    /** Arity-2 lean bindFast for non-variadic 2-param fast functions (no fn.arity()/arity<=4 checks). */
    public boolean bindFast2(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        B1Frame from = caller;
        Object o = B1Callable.OMITTED;
        if (args == null && third == o && !(first instanceof B1Callable.ShortNamed)
                && (from == null || !from.callerBusy)) {
            if (ctx.moved == fn) { ctx.moved = null; moved = true; } else moved = false;
            sent = passed = second != o ? 2 : first != o ? 1 : 0;
            return true;
        }
        return bindFastFixedSlow(ctx, fn, args, first, second, third);
    }
    /** Arity-3/4 lean bindFast for non-variadic 3-4 param fast functions (no fn.arity()/count<=arity checks). */
    public boolean bindFast3(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        B1Frame from = caller;
        Object o = B1Callable.OMITTED;
        if (args == null && !(first instanceof B1Callable.ShortNamed)
                && (from == null || !from.callerBusy)) {
            if (ctx.moved == fn) { ctx.moved = null; moved = true; } else moved = false;
            sent = passed = third != o ? 3 : second != o ? 2 : first != o ? 1 : 0;
            return true;
        }
        return bindFastFixedSlow(ctx, fn, args, first, second, third);
    }
    /** Lean bindFast for non-variadic fast functions (no variadic/extra0 branches -> saves C2 IR). */
    public boolean bindFastFixed(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        B1Frame from = caller;
        if (args == null && !(first instanceof B1Callable.ShortNamed) && (from == null || !from.callerBusy)) {
            Object o = B1Callable.OMITTED;
            int count = third != o ? 3 : second != o ? 2 : first != o ? 1 : 0;
            int arity = fn.arity();
            if (count <= arity && arity <= 4) {
                if (ctx.moved == fn) { ctx.moved = null; moved = true; } else moved = false;
                sent = passed = count;
                return true;
            }
        }
        return bindFastFixedSlow(ctx, fn, args, first, second, third);
    }
    private boolean bindFastFixedSlow(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        if (ctx.moved == fn) { ctx.moved = null; moved = true; } else moved = false;
        B1Frame from = caller;
        if (from != null && from.callerBusy) bindFastCallerFlags(fn, from);
        if (!slowOutgoing && args == null && !(first instanceof B1Callable.ShortNamed)) {
            Object o = B1Callable.OMITTED;
            int count = third != o ? 3 : second != o ? 2 : first != o ? 1 : 0;
            int arity = fn.arity();
            sent = count;
            if (count <= arity && arity <= 4) { passed = count; return true; }
        }
        bindSlow(ctx, fn, args, first, second, third);
        return false;
    }
    public boolean bindFast(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        if (ctx.moved == fn) { ctx.moved = null; moved = true; } else moved = false;
        B1Frame from = caller;
        if (from != null && from.callerBusy) bindFastCallerFlags(fn, from);
        if (!slowOutgoing && args == null && !(first instanceof B1Callable.ShortNamed) && ctx.nextNamedExtras == null) {
            Object o = B1Callable.OMITTED;
            int count = third != o ? 3 : second != o ? 2 : first != o ? 1 : 0;
            int arity = fn.arity() - (fn.variadic ? 1 : 0);
            sent = count;
            if (count <= arity && fn.arity() <= 4) { passed = count; return true; }
            if (fn.variadic && count == arity + 1 && fn.arity() <= 4) return bindVariadic1(arity, first, second, third);
        }
        bindSlow(ctx, fn, args, first, second, third);
        return false;
    }
    private void bindFastCallerFlags(B1Callable fn, B1Frame from) {
        if (!moved && !from.fast && from.outgoingCount != 0) {
            slowOutgoing = true;
            slowState = true;
        }
        if (from.discardedCall != null) {
            discardReturn = from.discardedCall == fn;
            from.discardedCall = null;
            from.callerBusy = from.outgoingCount != 0;
            if (discardReturn) slowState = true;
        }
    }
    private boolean bindVariadic1(int arity, Object first, Object second, Object third) {
        passed = arity;
        Object extra = arity == 0 ? first : arity == 1 ? second : third;
        if (!moved) B1Object.retain(extra);
        extra0 = extra;
        hasExtra0 = true;
        slowState = true;
        return true;
    }
    /** Cold path of bindFast: binds all non-variadic parameters at once into an array and drains any old-mode sends. */
    public Object[] bindGeneral(B1RequestContext ctx, B1Callable fn, int count, Object[] args, Object first, Object second, Object third) {
        Object[] values = new Object[count];
        for (int i = 0; i < count; i++) values[i] = param(ctx, fn, i, args, first, second, third);
        if (slowOutgoing) boundSlow(ctx);
        return values;
    }
    /** A passed positional argument becomes the CV's own value (moved, or counted again). <= 28 B (C2 MaxInlineSize). */
    public Object take(B1RequestContext ctx, Object value) {
        if (moved) {
            if (value instanceof B1Ref) return takeMovedRef(ctx, value);
            return value;
        }
        return takeBorrowed(ctx, value);
    }
    private static Object takeMovedRef(B1RequestContext ctx, Object value) {
        B1Ref ref = (B1Ref) value;
        Object plain = B1Object.retain(ref.get());
        ref.unbind(ctx);
        return plain;
    }
    private static Object takeBorrowed(B1RequestContext ctx, Object value) {
        if (value instanceof B1Counted || value instanceof pl.codeloom.php.core.PhpResource)
            return takeBorrowedCounted(value);
        return value;
    }
    private static Object takeBorrowedCounted(Object value) {
        if (value instanceof B1Ref ref) return B1Object.retain(ref.get());
        return B1Object.retain(value);
    }
    /** A by-reference parameter shares the passed binding. */
    public Object takeRef(Object value) {
        if (!moved) B1Object.retain(value);
        return value;
    }
    public Object m0, m1, m2, m3;
    private void bindSlow(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        slowState = true;
        B1Callable.ShortNamed named = first instanceof B1Callable.ShortNamed values ? values : null;
        if (named != null) moved = false;
        int count = named != null ? named.count() : args != null ? args.length : third != B1Callable.OMITTED ? 3
                : second != B1Callable.OMITTED ? 2 : first != B1Callable.OMITTED ? 1 : 0;
        passed = Math.min(count,fn.arity() - (fn.variadic ? 1 : 0));
        sent = count;
        if (count > passed) {
            extras = args == null ? new Object[count - passed] : java.util.Arrays.copyOfRange(args, passed, count);
            for (int i = 0; i < extras.length; i++) {
                if (args == null) extras[i] = switch (passed + i) { case 0 -> first; case 1 -> second; default -> third; };
                if (!moved) B1Object.retain(extras[i]);
            }
        }
        if (ctx.nextNamedExtras != null) {
            namedExtras = ctx.nextNamedExtras;
            ctx.nextNamedExtras = null;
            if (extras == null) extras = NO_EXTRAS;
        }
        if (fn.arity() > 4) mirrors = new Object[fn.arity() - 4];
    }
    /** The owned CV value of parameter i, or UNDEF when it was not passed. */
    public Object param(B1RequestContext ctx, B1Callable fn, int i, Object[] args, Object first, Object second, Object third) {
        if (i >= passed) return UNDEF;
        Object value = first instanceof B1Callable.ShortNamed named ? named.at(i) : args != null ? args[i]
                : i == 0 ? first : i == 1 ? second : third;
        if (value == B1Callable.OMITTED) return UNDEF;
        if (value instanceof B1Ref ref) {
            if (!moved) ref.bind();
            if (!fn.byRef(i)) {
                // A value forwarded as a binding: the parameter holds the referenced value.
                Object plain = B1Object.retain(ref.get());
                ref.unbind(ctx);
                mirror(i, plain);
                return plain;
            }
        } else if (!moved) B1Object.retain(value);
        mirror(i, value);
        return value;
    }
    /** After the parameters own their values: an old-mode caller's outgoing temporaries are released.
     * Kept under C2 MaxInlineSize (11 B): fast-frame callers never set slowOutgoing. */
    public void bound(B1RequestContext ctx) {
        if (slowOutgoing) boundSlow(ctx);
    }
    private void boundSlow(B1RequestContext ctx) {
        slowOutgoing = false;
        if (caller != null && caller.outgoingCount != 0) for (int i = 0; i < sent; i++) takeSend(ctx, i);
    }
    /** Records the current CV of parameter i for traces and func_get_args. */
    public void mirror(int i, Object local) {
        switch (i) {
            case 0 -> m0 = local;
            case 1 -> m1 = local;
            case 2 -> m2 = local;
            case 3 -> m3 = local;
            default -> mirrors[i - 4] = local;
        }
    }
    private Object mirrored(int i) {
        Object v = switch (i) { case 0 -> m0; case 1 -> m1; case 2 -> m2; case 3 -> m3; default -> mirrors[i - 4]; };
        if (v instanceof B1Ref ref) return ref.get();
        return v == UNDEF ? null : v;
    }
    /** The variadic parameter's array of the extra arguments, as an owned CV. */
    public Object variadicFast(B1RequestContext ctx, int id) {
        if (namedExtras == null) {
            if (hasExtra0) {
                return B1Array.variadic1(ctx, extra0);
            }
            if (extras == null) return B1Array.EMPTY_FROZEN;
            B1Array args = new B1Array(extras.length + 1);
            for (Object extra : extras) args.append(ctx,extra);
            return args;
        }
        B1Array args = new B1Array((extras == null ? 0 : extras.length) + namedExtras.size() + 1);
        if (extras != null) for (Object extra : extras) args.append(ctx, extra);
        for (int i = 0; i < namedExtras.size(); i++) {
            Object raw = namedExtras.rawAt(i);
            Object elem = raw instanceof B1Ref ref && ref.reference() ? ref : namedExtras.valueAt(i);
            args.putInit(ctx, namedExtras.keyAt(i), elem);
        }
        return args;
    }
    /** The variadic parameter's array of extra arguments, checking each element against the declared type. */
    public Object variadicFastTyped(B1RequestContext ctx, int id, String type) {
        if (type == null || type.equals("mixed")) return variadicFast(ctx, id);
        if (namedExtras == null && !hasExtra0 && (extras == null || extras.length == 0)) return B1Array.EMPTY_FROZEN;
        boolean strict = caller != null && !caller.internalCall && caller.strictTypes();
        int posCount = hasExtra0 ? 1 : (extras == null ? 0 : extras.length);
        B1Array args = new B1Array(posCount + (namedExtras == null ? 0 : namedExtras.size()) + 1);
        try {
            if (hasExtra0) {
                Object raw = extra0;
                Object checked = checkVariadicElem(ctx, raw, id + 1, type, strict);
                if (checked != raw) {
                    extra0 = B1Object.retain(checked);
                    B1Object.release(ctx, raw);
                }
                args.append(ctx, checked);
            } else if (extras != null) {
                for (int k = 0; k < extras.length; k++) {
                    Object raw = extras[k];
                    Object checked = checkVariadicElem(ctx, raw, id + 1 + k, type, strict);
                    if (checked != raw) {
                        extras[k] = B1Object.retain(checked);
                        B1Object.release(ctx, raw);
                    }
                    args.append(ctx, checked);
                }
            }
            if (namedExtras != null) {
                int namedNum = id + 1 + posCount;
                for (int k = 0; k < namedExtras.size(); k++) {
                    Object raw = namedExtras.rawAt(k);
                    Object elem = raw instanceof B1Ref ref && ref.reference() ? ref : namedExtras.valueAt(k);
                    Object checked = checkVariadicElem(ctx, elem, namedNum, type, strict);
                    if (checked != elem) {
                        namedExtras.put(ctx, namedExtras.keyAt(k), checked);
                    }
                    args.putInit(ctx, namedExtras.keyAt(k), checked);
                }
            }
            return args;
        } catch (Throwable ex) {
            Throwable pending = B1Thrown.released(ctx, args, ex);
            holdUnchecked(id, UNDEF);
            B1Thrown.propagate(pending);
            return null;
        }
    }

    private Object checkVariadicElem(B1RequestContext ctx, Object elem, int argNum, String type, boolean strict) {
        Object val = elem instanceof B1Ref ref ? ref.get() : elem;
        String sc = scope();
        Object coerced = B1Types.accept(ctx, val, type, strict, sc);
        if (coerced == B1Types.REJECT) {
            throw ctx.error("TypeError", function() + "(): Argument #" + argNum
                    + " must be of type " + B1Types.display(ctx, type, sc) + ", " + ctx.typeName(val) + " given"
                    + (caller == null || caller.internalCall ? "" : ", called" + callerLocation()));
        }
        if (elem instanceof B1Ref ref) {
            if (coerced != val) ref.set(ctx, coerced);
            return ref;
        }
        return coerced;
    }

    /** ZEND_RECV's checks on a fast CV. Returns the CV, replaced when a scalar parameter was coerced. */
    public Object checkFast(B1RequestContext ctx, Object local, int id, int required, int total, String type) {
        Object value, coerced;
        try {
            if (local == UNDEF) {
                if (passed > id) throw ctx.error("ArgumentCountError", function() + "(): Argument #" + (id + 1)
                        + " ($" + names()[id] + ") not passed");
                throw ctx.error("ArgumentCountError", "Too few arguments to function " + function()
                        + "(), " + passed + " passed" + callerLocation() + (total == required ? " and exactly " : " and at least ") + required + " expected");
            }
            if (type == null || type.equals("mixed")) return local;
            value = local instanceof B1Ref ref ? ref.get() : local;
            String sc = scope();
            coerced = B1Types.accept(ctx,value,type,caller != null && !caller.internalCall && caller.strictTypes(),sc);
            if (coerced == B1Types.REJECT) throw ctx.error("TypeError",function() + "(): Argument #" + (id+1)
                    + " ($" + names()[id] + ") must be of type " + B1Types.display(ctx,type,sc) + ", " + ctx.typeName(value) + " given"
                    + (caller == null || caller.internalCall ? "" : ", called" + callerLocation()));
        } catch (RuntimeException | Error ex) {
            holdUnchecked(id, local);
            throw ex;
        }
        if (coerced == value) return local;
        Object next = store(ctx, local, coerced);
        mirror(id, next);
        drop(ctx, local, next);
        return next;
    }
    /** This call's callable when it has #[\SensitiveParameter] parameters, else null. */
    B1Callable sensitiveCallee() {
        return callee == null || callee.sensitiveParams == null ? null : callee;
    }
    /** The passed parameters' values, in CV order, after a parameter check failed: endLeaveSlow releases them. */
    private Object[] unchecked;
    /**
     * Parameter id's check failed (local: its CV), or its default value threw (local: UNDEF; the generated bind
     * calls this from that default's handler). php-src frees the frame's CVs in order once the call is unlinked,
     * but the leave that follows does not release the CVs of parameters that hold only scalars once checked
     * (B1Callable.unreleasedParams), and the later parameters still hold their raw arguments. So the frame
     * keeps every parameter's value in CV order for endLeaveSlow, which runs after the leave's releases with this
     * exception pending: a value whose CV the leave releases is counted once more here, so that release destroys
     * nothing. A by-reference parameter's binding is held the same way: it may be the referent's last holder.
     */
    public void holdUnchecked(int id, Object local) {
        java.util.BitSet unreleased = callee == null ? null : callee.unreleasedParams;
        if (unreleased == null) return;
        int count = Math.min(callee.arity() - (callee.variadic ? 1 : 0), mirrors == null ? 4 : 4 + mirrors.length);
        Object[] held = new Object[count];
        for (int i = 0; i < count; i++) {
            Object value = i == id ? local : switch (i) {
                case 0 -> m0;
                case 1 -> m1;
                case 2 -> m2;
                case 3 -> m3;
                default -> mirrors[i - 4];
            };
            if (value == null || value == UNDEF) continue;
            held[i] = unreleased.get(i) ? value : B1Object.retain(value);
            mirror(i, UNDEF);
        }
        unchecked = held;
        slowState = true;
    }

    /** A closure's captured zval for its CV: a binding is shared, a value counted again. */
    public Object captured(int i) {
        Object value = closure.capture(i);
        if (value instanceof B1Ref ref) { ref.bind(); return ref; }
        return B1Object.retain(value);
    }
    /** A temporary takes its value: a binding counts as a binding, a borrowed value is counted. */
    public static Object temp(Object value, boolean owned) {
        if (value instanceof B1Ref ref) ref.bind();
        else if (!owned) B1Object.retain(value);
        return value;
    }
    /** =& : the place becomes a reference held by the CV too. */
    public static B1Ref bindRef(B1RequestContext ctx, B1Ref place) {
        place.markReference(ctx);
        place.bind();
        return place;
    }
    /** global $x: the CV binds the request's global slot (superglobal known at compile time). */
    public static Object globalFast(B1RequestContext ctx, Object local, String name, int symbol, boolean isSuper) {
        B1Ref global = ctx.globalRefAt(name, symbol, isSuper);
        if (local != global) global.bind();
        return global;
    }
    /** catch (T $e): the CV takes the thrown zval. */
    public static Object caught(B1RequestContext ctx, Object local, B1Thrown thrown) {
        B1Object exception = thrown.exception;
        if (!(local instanceof B1Ref ref)) return exception;
        try { ref.set(ctx, exception); } finally { B1Object.release(ctx, exception); }
        return ref;
    }
    /** ZEND_ASSIGN used as a value, after the CV changed: drops the old CV; on failure the result is released. */
    public static Object assigned(B1RequestContext ctx, Object old, Object next, Object result) {
        try { drop(ctx, old, next); }
        catch (Throwable ex) {
            Throwable pending = ex;
            try { B1Object.release(ctx, result); } catch (Throwable more) { pending = B1Thrown.chain(ctx, more, pending); }
            B1Thrown.propagate(pending);
        }
        if (next instanceof B1Ref ref && ref.typed() && ref.get() != result) {
            Object coerced = ref.get();
            B1Object.retain(coerced);
            B1Object.release(ctx, result);
            return coerced;
        }
        return result;
    }
    /** The NEW result leaves its construction region. */
    public static Object constructedFast(B1RequestContext ctx, B1Object self, Object ctorResult) {
        self.constructing = false;
        B1Object.release(ctx, ctorResult);
        return self;
    }

    /** Read of a fast CV: its value, or null with the undefined-variable warning. */
    // Hot helpers called from generated code stay under C2's MaxInlineSize (35 bytecode bytes) with their rare
    // cases outlined: a large generated method exhausts its inlining budget, and a helper that is not inlined
    // then costs a call and forces its operands into boxes.
    public static Object read(B1RequestContext ctx, Object local, B1Frame frame, int id) {
        if (local == UNDEF || local instanceof B1Ref) return readSlow(ctx, local, frame, id);
        return local;
    }
    /** ASSIGN consumes an undefined CV as null before propagating its diagnostic handler's exception. */
    public static Object readDeferred(B1RequestContext ctx, Object local, B1Frame frame, int id) {
        try { return read(ctx, local, frame, id); }
        catch (B1Thrown thrown) { ctx.deferDiagnosticException(thrown); return null; }
    }
    private static Object readSlow(B1RequestContext ctx, Object local, B1Frame frame, int id) {
        if (local instanceof B1Ref ref && ref.defined()) return ref.get();
        return undefined(ctx, frame, id);
    }
    private static Object undefined(B1RequestContext ctx, B1Frame frame, int id) {
        // A leaf call passes no frame: the diagnostic builds it, and it is then the current one.
        ctx.diagnostic("Warning", "Undefined variable $" + (frame != null ? frame : ctx.frame()).names()[id]);
        return null;
    }
    /** isset/?? read of a fast CV. */
    public static Object quiet(Object local) {
        if (local instanceof B1Ref ref) return ref.get();
        return local == UNDEF ? null : local;
    }
    /** The new CV after writing a borrowed value. The old CV is dropped afterwards with {@link #drop}. */
    public static Object store(B1RequestContext ctx, Object local, Object value) {
        if (local instanceof B1Ref ref) return storeRef(ctx, ref, value);
        return B1Object.retain(value);
    }
    private static Object storeRef(B1RequestContext ctx, B1Ref ref, Object value) { ref.set(ctx, value); return ref; }
    /** Three fixed arguments as an argument array (a fast function entered inside a fiber runs on frames). */
    public static Object[] arguments(Object a, Object b, Object c) { return new Object[]{a, b, c}; }
    /** store() for ZEND_ASSIGN used as a value: the caller counted the result first; a failed write releases it. */
    public static Object assignStore(B1RequestContext ctx, Object local, Object value) {
        try { return store(ctx, local, value); }
        catch (Throwable ex) {
            Throwable pending = ex;
            try { B1Object.release(ctx, value); } catch (Throwable more) { pending = B1Thrown.chain(ctx, more, pending); }
            B1Thrown.propagate(pending);
            throw ex;
        }
    }
    /** Non-boxable CV write: replaces old plain value with borrowed value (skips B1Ref check). */
    public static Object replace(B1RequestContext ctx, Object old, Object value) {
        B1Object.retain(value);
        if (old != value && old != UNDEF) B1Object.release(ctx, old);
        return value;
    }
    /** Direct single-key array write on a non-boxable CV ($cv[$key] = $val or $cv[] = $val). Returns new CV value. */
    public static Object writeDim(B1RequestContext ctx, Object container, Object key, boolean append, Object value) {
        if (container instanceof B1Array a) {
            if (a.unique()) {
                if (append) a.append(ctx, value); else a.put(ctx, key, value);
                return a;
            }
            if (!append && a.sameAt(key, value)) return a;
            B1Array copy = a.writable();
            try {
                if (append) copy.append(ctx, value); else copy.put(ctx, key, value);
            } catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(ctx, copy, ex));
                throw ex;
            }
            a.release(ctx);
            return copy;
        }
        return writeDimSlow(ctx, container, key, append, value);
    }
    /** Direct single-key array write with primitive long key ($cv[$i] = $val). Kept <= 35 B for C2 MaxInlineSize. */
    public static Object writeDimLong(B1RequestContext ctx, Object container, long key, Object value) {
        if (container instanceof B1Array a && a.unique()) { a.put(ctx, key, value); return a; }
        return writeDim(ctx, container, Long.valueOf(key), false, value);
    }
    /** Direct single-key array write with primitive long key and long value ($cv[$i] = $v). Kept <= 35 B. */
    public static Object writeDimLongVal(B1RequestContext ctx, Object container, long key, long value) {
        if (container instanceof B1Array a && a.unique()) { a.putLong(ctx, key, value); return a; }
        return writeDimLongValSlow(ctx, container, key, value);
    }
    private static Object writeDimLongValSlow(B1RequestContext ctx, Object container, long key, long value) {
        if (container instanceof B1Array a) {
            if (a.sameAtLong(key, value)) return a;
            B1Array copy = a.writable();
            try { copy.putLong(ctx, key, value); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, copy, ex)); throw ex; }
            a.release(ctx);
            return copy;
        }
        return writeDimSlow(ctx, container, Long.valueOf(key), false, Long.valueOf(value));
    }
    /** Direct single-key array write with primitive long key and double value ($cv[$i] = $d). Kept <= 35 B. */
    public static Object writeDimDoubleVal(B1RequestContext ctx, Object container, long key, double value) {
        if (container instanceof B1Array a && a.unique()) { a.putDouble(ctx, key, value); return a; }
        return writeDimDoubleValSlow(ctx, container, key, value);
    }
    private static Object writeDimDoubleValSlow(B1RequestContext ctx, Object container, long key, double value) {
        if (container instanceof B1Array a) {
            if (a.sameAtDouble(key, value)) return a;
            B1Array copy = a.writable();
            try { copy.putDouble(ctx, key, value); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, copy, ex)); throw ex; }
            a.release(ctx);
            return copy;
        }
        return writeDimSlow(ctx, container, Long.valueOf(key), false, Double.valueOf(value));
    }
    /** Direct array append with primitive long value ($cv[] = $v). Kept <= 35 B. */
    public static Object appendLongVal(B1RequestContext ctx, Object container, long value) {
        if (container instanceof B1Array a && a.unique()) { a.appendLong(ctx, value); return a; }
        return writeDim(ctx, container, null, true, Long.valueOf(value));
    }
    /** Direct array append with primitive double value ($cv[] = $d). Kept <= 35 B. */
    public static Object appendDoubleVal(B1RequestContext ctx, Object container, double value) {
        if (container instanceof B1Array a && a.unique()) { a.appendDouble(ctx, value); return a; }
        return writeDim(ctx, container, null, true, Double.valueOf(value));
    }
    private static Object writeDimSlow(B1RequestContext ctx, Object container, Object key, boolean append, Object value) {
        if (container instanceof B1Ref ref) {
            ref.writeElement(ctx, key, append, value);
            return ref;
        }
        Object base = container == UNDEF ? null : container;
        if (!append && (base instanceof B1Bytes || base instanceof String)) {
            byte[] bytes = B1Bytes.bytes(base);
            Long offset = ctx.stringOffset(key, false);
            if (offset == null) throw ctx.error("TypeError", "Cannot access offset of type " + ctx.typeName(key) + " on string");
            long index = offset < 0 ? offset + bytes.length : offset;
            if (index < 0) { ctx.diagnostic("Warning", "Illegal string offset " + offset); return container; }
            byte[] source = ctx.stringBytes(value);
            if (source.length == 0) throw ctx.error("Error", "Cannot assign an empty string to a string offset");
            if (source.length > 1) ctx.diagnostic("Warning", "Only the first byte will be assigned to the string offset");
            byte[] result = java.util.Arrays.copyOf(bytes, Math.max(bytes.length, Math.toIntExact(index + 1)));
            if (index > bytes.length) java.util.Arrays.fill(result, bytes.length, (int) index, (byte) ' ');
            result[(int) index] = source[0];
            return B1Bytes.of(result);
        }
        if (base instanceof B1Object || base instanceof B1Closure) {
            ctx.offsetSet(base, append ? null : key, value);
            return container;
        }
        B1Array array = ctx.writableArray(base);
        if (append) array.append(ctx, value); else array.put(ctx, key, value);
        return array;
    }
    /** Releases the previous CV once the new one is in place (a destructor can run). */
    public static void drop(B1RequestContext ctx, Object old, Object next) {
        if (old != next && old != UNDEF) B1Object.release(ctx, old);
    }
    /** The CV as a place: wraps a plain or undefined CV in its own binding, which the CV then holds. <= 16 B. */
    public static B1Ref box(Object local) {
        if (local instanceof B1Ref ref) return ref;
        return boxNew(local);
    }
    private static B1Ref boxNew(Object local) {
        B1Ref ref = new B1Ref();
        if (local != UNDEF) ref.adopt(local);
        return ref;
    }
    /** FETCH_DIM_RW / ASSIGN_OP container: an undefined CV warns, then exists. */
    public static B1Ref boxRW(B1RequestContext ctx, B1Ref ref, B1Frame frame, int id) {
        if (!ref.defined()) ctx.diagnostic("Warning", "Undefined variable $" + frame.names()[id]);
        return ref;
    }
    /** A by-reference send or capture of a boxed CV: the CV becomes a reference. */
    public static B1Ref reference(B1RequestContext ctx, B1Ref place) {
        place.markReference(ctx);
        return place;
    }
    /** True when a dead CV holds a uniquely-owned scalar-only B1Array that can be moved into a call without retain. */
    public static boolean movable(Object cv) {
        return cv instanceof B1Array a && a.uniqueScalar();
    }
    /** Owned values (CVs and temporaries): release, or chain into the pending exception while unwinding.
     * Kept <= 23 B (C2 MaxInlineSize): single primary-super check skips scalars, UNDEF, MOVED, null; B1Array
     * releases directly via 26 B releaseCounted -> 35 B B1Array.release (bypassing 46 B B1Object.releaseOther). */
    public static void releaseOwned(B1RequestContext ctx, Object value) {
        if (value instanceof B1Counted || value instanceof pl.codeloom.php.core.PhpResource)
            releaseCounted(ctx, value);
    }
    private static void releaseCounted(B1RequestContext ctx, Object value) {
        if (value instanceof B1Array a) a.release(ctx);
        else B1Object.releaseOther(ctx, value);
    }
    public static Throwable unwindOwned(B1RequestContext ctx, Object value, Throwable pending) {
        if (value instanceof B1Counted || value instanceof pl.codeloom.php.core.PhpResource)
            return unwindSlow(ctx, value, pending);
        return pending;
    }
    public static Throwable unwind2(B1RequestContext ctx, Object a, Object b, Throwable pending) {
        return unwindOwned(ctx, b, unwindOwned(ctx, a, pending));
    }
    public static Throwable unwind3(B1RequestContext ctx, Object a, Object b, Object c, Throwable pending) {
        return unwindOwned(ctx, c, unwindOwned(ctx, b, unwindOwned(ctx, a, pending)));
    }
    public static Throwable unwind4(B1RequestContext ctx, Object a, Object b, Object c, Object d, Throwable pending) {
        return unwindOwned(ctx, d, unwindOwned(ctx, c, unwindOwned(ctx, b, unwindOwned(ctx, a, pending))));
    }
    private static Throwable unwindSlow(B1RequestContext ctx, Object value, Throwable pending) {
        try { releaseCounted(ctx, value); return pending; }
        catch (Throwable ex) { return B1Thrown.chain(ctx, ex, pending); }
    }
    /** FE_RESET_RW into a fast iterator temporary (for JVM_LOCAL bodies with foreach by reference). */
    public static Object startEachRefFast(B1RequestContext ctx, B1Ref source) {
        source.requireReferenceable(ctx);
        Object subject = source.get();
        if (subject instanceof B1Array) {
            source.markReference(ctx);
            return new B1Array.RefCursor(source);
        }
        if (subject instanceof B1Generator) throw ctx.unsupported("foreach by reference over a generator");
        if (subject instanceof B1Object obj) {
            if (obj instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState) {
                return B1SplArrays.startEachRef(ctx, in);
            }
            // zend_weakmap_get_iterator by reference: the entries' values become references
            if (B1WeakClasses.isMap(obj)) return B1WeakClasses.refCursor(ctx, (B1InternalObject) obj);
            if (ctx.instanceOf(obj, "traversable")) throw ctx.error("Error", "An iterator cannot be used with foreach by reference");
            return new B1PropertyRefCursor(ctx, obj);
        }
        ctx.diagnostic("Warning", "foreach() argument must be of type array|object, " + ctx.typeName(subject) + " given");
        return null;
    }
    /** FE_FETCH_RW for a fast body: returns the next element's B1Ref, or null at the end. */
    public static B1Ref nextEachRefFast(B1RequestContext ctx, Object iterator) {
        if (iterator instanceof B1Array.RefCursor it) {
            if (!(it.source.get() instanceof B1Array)) return null;
            B1Array array = it.source.writable(ctx);
            if (it.pos > 0 && (it.pos > array.size() || !it.lastKey.equals(array.keyAt(it.pos - 1))
                    || array.rawAt(it.pos - 1) != it.lastSlot))
                throw ctx.unsupported("structural changes behind a by-reference foreach");
            if (it.pos == array.size()) return null;
            Object k = array.keyAt(it.pos++);
            it.lastKey = k;
            B1Ref slot = array.reference(ctx, k);
            it.lastSlot = slot;
            return slot;
        }
        if (iterator instanceof B1SplArrayRefCursor it) return it.next(ctx);
        if (iterator instanceof B1PropertyRefCursor it) return it.next(ctx);
        if (iterator instanceof B1WeakClasses.WeakMapRefCursor it) return it.next(ctx);
        return null;
    }
    /** Current key of a by-reference foreach iterator (after nextEachRefFast returned non-null). */
    public static Object currentRefKey(Object iterator) {
        if (iterator instanceof B1Array.RefCursor it) return it.lastKey;
        if (iterator instanceof B1SplArrayRefCursor it) return it.key();
        if (iterator instanceof B1WeakClasses.WeakMapRefCursor it) return it.key();
        return ((B1PropertyRefCursor) iterator).name();
    }
    /** FE_RESET_R in a read-only pure leaf: borrows a B1Array without retaining; wraps objects in an owned Cursor. */
    public static Object pureStartEach(B1RequestContext ctx, Object subject) {
        if (subject instanceof B1Array a) return a;
        if (subject instanceof B1Generator gen) return new B1Generator.Cursor(ctx,gen);
        if (subject instanceof B1Object obj) {
            if (ctx.instanceOf(obj,"traversable")) return B1IteratorCursor.of(ctx,obj);
            Object hooked = B1IteratorCursor.ofHooked(ctx, obj);
            if (hooked != null) return hooked;
            B1Array properties = obj.foreachProperties(ctx);
            B1Array.Cursor cursor = new B1Array.Cursor(properties, obj.hasNumericDynamicProperty());
            properties.release(ctx);
            return cursor;
        }
        ctx.diagnostic("Warning", "foreach() argument must be of type array|object, " + ctx.typeName(subject) + " given");
        return null;
    }
    /** Release/unwind of a pureStartEach iterator: borrowed B1Arrays are skipped, owned Cursors are released. */
    public static void pureRelease(B1RequestContext ctx, Object value) {
        if (value instanceof B1Counted && !(value instanceof B1Array)) B1Object.releaseCounted(ctx, value);
    }
    public static Throwable pureUnwind(B1RequestContext ctx, Object value, Throwable pending) {
        if (value instanceof B1Counted && !(value instanceof B1Array)) return unwindSlow(ctx, value, pending);
        return pending;
    }
    /** FE_RESET_R into a fast iterator temporary. Array fast path kept <= 17 B (C2 MaxInlineSize). */
    public static Object startEachFast(B1RequestContext ctx, Object subject) {
        if (subject instanceof B1Array a) { a.retain(); return a; }
        return startEachFastSlow(ctx, subject);
    }
    private static Object startEachFastSlow(B1RequestContext ctx, Object subject) {
        if (subject instanceof B1Generator gen) return new B1Generator.Cursor(ctx,gen);
        if (subject instanceof B1Object obj) {
            if (ctx.instanceOf(obj,"traversable")) return B1IteratorCursor.of(ctx,obj);
            Object hooked = B1IteratorCursor.ofHooked(ctx, obj);
            if (hooked != null) return hooked;
            B1Array properties = obj.foreachProperties(ctx);
            if (!obj.hasNumericDynamicProperty()) return properties;
            B1Array.Cursor cursor = new B1Array.Cursor(properties, true);
            properties.release(ctx);
            return cursor;
        }
        ctx.diagnostic("Warning", "foreach() argument must be of type array|object, " + ctx.typeName(subject) + " given");
        return null;
    }
    /** FE_FETCH_R: the next (borrowed) value, or UNDEF at the end. */
    public static Object nextValue(B1RequestContext ctx, Object iterator) {
        if (iterator instanceof B1Array.Cursor cursor) {
            if (cursor.pos == cursor.array.size()) return UNDEF;
            return cursor.array.valueAt(cursor.pos++);
        }
        if (iterator instanceof B1Generator.Cursor it) return it.advance(ctx) ? it.generator.value() : UNDEF;
        if (iterator instanceof B1IteratorCursor it) return it.advance(ctx) ? it.value() : UNDEF;
        return UNDEF;
    }
    public static Object currentKey(B1RequestContext ctx, Object iterator) {
        if (iterator instanceof B1Array.Cursor cursor) {
            Object k = cursor.array.keyAt(cursor.pos - 1);
            return cursor.stringKeys && k instanceof Long n ? B1Bytes.ofLong(n) : k;
        }
        if (iterator instanceof B1IteratorCursor it) return it.key(ctx);
        return ((B1Generator.Cursor)iterator).generator.key();
    }
    /** The leave of a fast frame, first half: the unused result is released, then the frame is unlinked.
     * The generated code then releases its CVs and temporaries, and calls {@link #endLeave}. <= 33 B. */
    public Throwable beginLeave(B1RequestContext ctx, Throwable pending, Object returned) {
        pending = ctx.leavingDiagnostic(pending);
        result = returned;
        if (discardReturn) pending = discardReturned(ctx, pending, returned);
        ctx.pop(this);
        return pending;
    }
    private Throwable discardReturned(B1RequestContext ctx, Throwable pending, Object returned) {
        if (pending != null) return pending;
        result = null;
        if (returned instanceof B1Counted || returned instanceof pl.codeloom.php.core.PhpResource) {
            try { B1Object.releaseOther(ctx, returned); } catch (Throwable ex) { return ex; }
        }
        return null;
    }
    /** Fast leave prologue for leave1..6: skips this.result write when pending==null && !slowState && !ctx.hasDiagnostic. */
    private Throwable popFast(B1RequestContext ctx, Throwable pending, Object returned) {
        if (pending == null && !slowState && !ctx.hasDiagnostic) {
            ctx.pop(this);
            return null;
        }
        return beginLeaveMarked(ctx, pending, returned);
    }
    private Throwable beginLeaveMarked(B1RequestContext ctx, Throwable pending, Object returned) {
        slowState = true;
        return beginLeave(ctx, pending, returned);
    }
    /** Fast leave epilogue for leave1..6: returns register value directly without reading this.result. <= 26 B. */
    private Object finishFast(B1RequestContext ctx, Throwable pending, Object returned) {
        if (pending == null && !slowState) {
            ctx.release(this);
            return returned;
        }
        return finishSlow(ctx, pending, returned);
    }
    private Object finishSlow(B1RequestContext ctx, Throwable pending, Object returned) {
        if (!slowState) result = returned;
        return endLeaveSlow(ctx, pending);
    }
    /** beginLeave of a body that moves CV x into its result (moved: x's local). */
    public Throwable beginLeaveMoving(B1RequestContext ctx, Throwable pending, Object returned, Object moved) {
        return discardReturn && moved == MOVED ? beginLeaveInPlace(ctx, pending, returned) : beginLeave(ctx, pending, returned);
    }
    /** The result moved from a CV, until unwindMoving releases it in that CV's place. */
    private Object movedResult;
    /** beginLeave for a discarded result that a return moved from a CV (now MOVED): it waits for the CV's place. */
    private Throwable beginLeaveInPlace(B1RequestContext ctx, Throwable pending, Object returned) {
        pending = ctx.leavingDiagnostic(pending);
        // as beginLeave: with an exception pending the result stays for endLeave
        result = pending == null ? null : returned;
        movedResult = pending == null ? returned : null;
        if (movedResult != null) slowState = true;
        ctx.pop(this);
        return pending;
    }
    /** unwindOwned of a CV that a return may have moved: MOVED is released as the result it became, if waiting. */
    public Throwable unwindMoving(B1RequestContext ctx, Object value, Throwable pending) {
        if (value == MOVED) {
            value = movedResult;
            movedResult = null;
        }
        return unwindOwned(ctx, value, pending);
    }
    /**
     * leaveN for a call whose caller discards the result. php-src frees a returned temporary at once (ZEND_RETURN)
     * but copies nothing for a returned CV, which the frame then frees in its CVs' order: a fast body that moved a dead
     * CV into the result left {@link #MOVED} in that CV, so the result is released there instead of first.
     */
    private Object leaveDiscarded(B1RequestContext ctx, Throwable pending, Object returned,
                                  Object a, Object b, Object c, Object d, Object e, Object f) {
        boolean moved = a == MOVED || b == MOVED || c == MOVED || d == MOVED || e == MOVED || f == MOVED;
        pending = moved ? beginLeaveInPlace(ctx, pending, returned) : beginLeave(ctx, pending, returned);
        pending = unwindMoving(ctx, a, pending);
        pending = unwindMoving(ctx, b, pending);
        pending = unwindMoving(ctx, c, pending);
        pending = unwindMoving(ctx, d, pending);
        pending = unwindMoving(ctx, e, pending);
        return endLeave(ctx, unwindMoving(ctx, f, pending));
    }
    private Object leaveDiscarded1(B1RequestContext ctx, Throwable pending, Object returned, Object a) {
        return leaveDiscarded(ctx, pending, returned, a, UNDEF, UNDEF, UNDEF, UNDEF, UNDEF);
    }
    private Object leaveDiscarded2(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b) {
        return leaveDiscarded(ctx, pending, returned, a, b, UNDEF, UNDEF, UNDEF, UNDEF);
    }
    private Object leaveDiscarded3(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c) {
        return leaveDiscarded(ctx, pending, returned, a, b, c, UNDEF, UNDEF, UNDEF);
    }
    private Object leaveDiscarded4(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d) {
        return leaveDiscarded(ctx, pending, returned, a, b, c, d, UNDEF, UNDEF);
    }
    private Object leaveDiscarded5(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d, Object e) {
        return leaveDiscarded(ctx, pending, returned, a, b, c, d, e, UNDEF);
    }
    private Object leaveSlow0(B1RequestContext ctx, Throwable pending, Object returned) {
        return endLeave(ctx, beginLeave(ctx, pending, returned));
    }
    /** Leave with the function's (up to six) releasable CVs, in order. Hot arities 0..4 stay <= 35 B. */
    public Object leave0(B1RequestContext ctx, Throwable pending, Object returned) {
        if (pending == null && !slowState && !ctx.hasDiagnostic) {
            ctx.popAndRelease(this);
            return returned;
        }
        return leaveSlow0(ctx, pending, returned);
    }
    public Object leave1(B1RequestContext ctx, Throwable pending, Object returned, Object a) {
        pending = popFast(ctx, pending, returned);
        return finishFast(ctx, unwindOwned(ctx, a, pending), returned);
    }
    public Object leave2(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b) {
        pending = popFast(ctx, pending, returned);
        pending = unwindOwned(ctx, a, pending);
        return finishFast(ctx, unwindOwned(ctx, b, pending), returned);
    }
    public Object leave3(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c) {
        pending = popFast(ctx, pending, returned);
        return finishFast(ctx, unwind3(ctx, a, b, c, pending), returned);
    }
    public Object leave4(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d) {
        pending = popFast(ctx, pending, returned);
        return finishFast(ctx, unwind4(ctx, a, b, c, d, pending), returned);
    }
    public Object leave5(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d, Object e) {
        pending = popFast(ctx, pending, returned);
        pending = unwind4(ctx, a, b, c, d, pending);
        return finishFast(ctx, unwindOwned(ctx, e, pending), returned);
    }
    public Object leave6(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d, Object e, Object f) {
        pending = popFast(ctx, pending, returned);
        pending = unwind4(ctx, a, b, c, d, pending);
        return finishFast(ctx, unwind2(ctx, e, f, pending), returned);
    }
    /** leaveN of a body whose return moves a CV into the result (B1Frame.MOVED): a discarded result is released
     * in that CV's place (leaveDiscarded). Other bodies call leaveN. */
    public Object leaveMoving1(B1RequestContext ctx, Throwable pending, Object returned, Object a) {
        if (discardReturn) return leaveDiscarded1(ctx, pending, returned, a);
        return leave1(ctx, pending, returned, a);
    }
    public Object leaveMoving2(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b) {
        if (discardReturn) return leaveDiscarded2(ctx, pending, returned, a, b);
        return leave2(ctx, pending, returned, a, b);
    }
    public Object leaveMoving3(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c) {
        if (discardReturn) return leaveDiscarded3(ctx, pending, returned, a, b, c);
        return leave3(ctx, pending, returned, a, b, c);
    }
    public Object leaveMoving4(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d) {
        if (discardReturn) return leaveDiscarded4(ctx, pending, returned, a, b, c, d);
        return leave4(ctx, pending, returned, a, b, c, d);
    }
    public Object leaveMoving5(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d, Object e) {
        if (discardReturn) return leaveDiscarded5(ctx, pending, returned, a, b, c, d, e);
        return leave5(ctx, pending, returned, a, b, c, d, e);
    }
    public Object leaveMoving6(B1RequestContext ctx, Throwable pending, Object returned, Object a, Object b, Object c, Object d, Object e, Object f) {
        if (discardReturn) return leaveDiscarded(ctx, pending, returned, a, b, c, d, e, f);
        return leave6(ctx, pending, returned, a, b, c, d, e, f);
    }
    public Object endLeave(B1RequestContext ctx, Throwable pending) {
        if (pending == null && !slowState) {
            Object returned = result;
            result = null;
            ctx.release(this);
            return returned;
        }
        return endLeaveSlow(ctx, pending);
    }
    private Object endLeaveSlow(B1RequestContext ctx, Throwable pending) {
        Object[] held = unchecked;
        if (held != null) {
            unchecked = null;
            for (Object value : held) pending = unwindOwned(ctx, value, pending);
        }
        if (hasExtra0) {
            try { B1Object.release(ctx, extra0); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        if (extras != null) for (Object extra : extras) {
            try { B1Object.release(ctx, extra); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        if (namedExtras != null) {
            B1Array drop = namedExtras;
            namedExtras = null;
            try { drop.release(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        Object returned = result;
        result = null;
        ctx.release(this);
        if (pending != null) {
            try { B1Object.release(ctx, returned); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        B1Thrown.propagate(pending);
        return returned;
    }

    public B1Generator generator;

    void gcEdges(java.util.function.Consumer<Object> visit) {
        if (fast) {
            if (hasExtra0) visit.accept(extra0);
            if (extras != null) for (Object extra : extras) visit.accept(extra);
            if (namedExtras != null) visit.accept(namedExtras);
            return;
        }
        Object[] s = stack;
        if (!top && s != null) {
            for (int i = 0; i < localCount; i++) {
                Object local = s[localBase + i];
                if (local != null && local != DEFINED_NULL) visit.accept(local);
            }
        }
        if (s != null) {
            for (int i = 0; i < tempCount; i++) {
                Object temp = s[tempBase + i];
                if (temp instanceof B1Array.Cursor cursor) visit.accept(cursor.array);
                else if (temp instanceof B1Array.RefCursor cursor) visit.accept(cursor.source);
                else if (temp instanceof B1Generator.Cursor cursor) visit.accept(cursor.generator);
                else if (temp instanceof B1IteratorCursor cursor) {
                    visit.accept(cursor.iterator); visit.accept(cursor.current); visit.accept(cursor.key);
                } else if (temp instanceof B1SplArrayRefCursor cursor) cursor.visit(visit);
                else if (temp instanceof B1PropertyRefCursor cursor) visit.accept(cursor.object);
                else if (temp instanceof B1WeakClasses.WeakMapRefCursor cursor) cursor.visit(visit);
                else visit.accept(temp);
            }
        }
        if (extras != null) for (Object extra : extras) visit.accept(extra);
        if (namedExtras != null) visit.accept(namedExtras);
        if (dynamic != null) dynamic.values().forEach(visit);
        visit.accept(result);
        if (pending instanceof B1Thrown thrown) visit.accept(thrown.exception);
        if (suspended != null) for (Exit exit : suspended) {
            visit.accept(exit.result);
            if (exit.pending instanceof B1Thrown thrown) visit.accept(thrown.exception);
        }
    }

    public Throwable pending;
    public Object result;
    public int pc;
    public B1Closure nextClosure;
    public B1Closure closure;
    private java.util.ArrayDeque<Exit> suspended;
    private record Exit(int continuation, Throwable pending, Object result) {}
    public void suspend(int continuation) {
        if (suspended == null) suspended = new java.util.ArrayDeque<>();
        suspended.push(new Exit(continuation, pending, result));
        pending = null;
        result = null;
        slowState = true;
    }
    public int resume() {
        Exit exit = suspended.pop();
        pending = exit.pending;
        result = exit.result;
        return exit.continuation;
    }
    public void cancel(B1RequestContext ctx) {
        Exit old = suspended.pop();
        if (pending != null) pending = B1Thrown.chain(ctx, pending, old.pending);
        else if (old.pending instanceof B1Thrown thrown) B1Object.release(ctx, thrown.exception);
        try { B1Object.release(ctx, old.result); }
        catch (Throwable next) { B1Thrown.propagate(B1Thrown.chain(ctx, next, pending)); }
    }
    private static void releaseSlot(B1RequestContext ctx, Object old) {
        if (old == null || old == DEFINED_NULL) return;
        if (old instanceof B1Ref ref) ref.unbind(ctx);
        else B1Object.release(ctx, old);
    }
    private Object localValue(int id) {
        Object v = stack[localBase + id];
        if (v == null || v == DEFINED_NULL) return null;
        return v instanceof B1Ref ref ? ref.get() : v;
    }
    void attachEval(B1RequestContext ctx, B1Frame source) {
        String[] names = names();
        for (int i = 0; i < names.length; i++) stack[localBase + i] = source.symbol(ctx, names[i]);
    }
    /** Current value of a named symbol (null when defined null), or {@link #UNDEF} when undefined. */
    Object symbolValue(B1RequestContext ctx, String name) {
        if (superglobal(name) || top && !eval) {
            B1Ref g = ctx.findGlobal(name);
            return g != null && g.defined() ? g.get() : UNDEF;
        }
        if (eval) return caller.symbolValue(ctx, name);
        String[] names = names();
        for (int i = 0; i < names.length; i++) {
            if (name.equals(names[i])) {
                Object v = stack[localBase + i];
                if (v == null) return UNDEF;
                if (v == DEFINED_NULL) return null;
                if (v instanceof B1Ref ref) return ref.defined() ? ref.get() : UNDEF;
                return v;
            }
        }
        B1Ref dyn = dynamic == null ? null : dynamic.get(name);
        return dyn != null && dyn.defined() ? dyn.get() : UNDEF;
    }
    /** Whether the symbol table has an entry for the name: a compiled variable (defined or not) or a dynamic one. */
    boolean declaresSymbol(B1RequestContext ctx, String name) {
        if (superglobal(name) || top && !eval) return ctx.declaresGlobal(name);
        if (eval) return caller.declaresSymbol(ctx, name);
        for (String declared : names()) if (name.equals(declared)) return true;
        return dynamic != null && dynamic.containsKey(name);
    }
    B1Ref symbol(B1RequestContext ctx, String name) {
        if (superglobal(name)) return ctx.global(name);
        String[] names = names();
        for (int i = 0; i < names.length; i++) if (name.equals(names[i])) return slot(ctx,i);
        if (eval) return caller.symbol(ctx,name);
        if (top) return ctx.global(name);
        if (dynamic == null) dynamic = new java.util.LinkedHashMap<>();
        return dynamic.computeIfAbsent(name, ignored -> new B1Ref());
    }
    public Object quiet(B1RequestContext ctx, int id) {
        if (!frameSpecial) {
            Object v = stack[localBase + id];
            if (v != null && v != DEFINED_NULL && !(v instanceof B1Ref)) return v;
        }
        return quietSlowFrame(ctx, id);
    }
    private Object quietSlowFrame(B1RequestContext ctx, int id) {
        String name = names()[id];
        if (eval && !name.startsWith("#")) {
            Object v = caller.symbolValue(ctx, name);
            return v == UNDEF ? null : v;
        }
        int idx = localBase + id;
        if (top && !name.startsWith("#")) {
            refreshGlobalCache(ctx);
            Object cur = stack[idx];
            if (cur == null) {
                B1Ref g = ctx.findGlobal(name);
                if (g == null) return null;
                stack[idx] = g;
                return g.get();
            }
            return ((B1Ref) cur).get();
        }
        Object v = stack[idx];
        if (v == null || v == DEFINED_NULL) return null;
        return v instanceof B1Ref ref ? ref.get() : v;
    }
    public B1Ref reference(B1RequestContext ctx, int id) {
        B1Ref ref = slot(ctx, id);
        ref.markReference(ctx);
        return ref;
    }
    public void bindCapture(B1RequestContext ctx, int id, int capture) {
        Object value = closure.capture(capture);
        if (value == UNDEF) return;
        if (value instanceof B1Ref ref) { ref.bind(); stack[localBase + id] = ref; }
        else write(ctx, id, value);
    }
    public void startEach(B1RequestContext ctx, int iterator, Object subject) {
        if (subject instanceof B1Generator gen) {
            Object cur = new B1Generator.Cursor(ctx, gen);
            stack[tempBase + iterator] = cur;
        } else if (subject instanceof B1Array a) {
            stack[tempBase + iterator] = new B1Array.Cursor(a);
        } else if (subject instanceof B1Object obj) {
            if (ctx.instanceOf(obj, "traversable")) {
                Object cur = B1IteratorCursor.of(ctx, obj);
                stack[tempBase + iterator] = cur;
                return;
            }
            Object hooked = B1IteratorCursor.ofHooked(ctx, obj);
            if (hooked != null) { stack[tempBase + iterator] = hooked; return; }
            B1Array properties = obj.foreachProperties(ctx);
            Object cur = new B1Array.Cursor(properties, obj.hasNumericDynamicProperty());
            stack[tempBase + iterator] = cur;
            properties.release(ctx);
        } else ctx.diagnostic("Warning", "foreach() argument must be of type array|object, " + ctx.typeName(subject) + " given");
    }
    /** FE_RESET_RW: the place becomes a reference held by the iterator; its array is separated per step. */
    public void startEachRef(B1RequestContext ctx, int iterator, B1Ref source) {
        source.requireReferenceable(ctx);
        Object subject = source.get();
        if (subject instanceof B1Array) {
            source.markReference(ctx);
            stack[tempBase + iterator] = new B1Array.RefCursor(source);
        } else if (subject instanceof B1Generator) throw ctx.unsupported("foreach by reference over a generator");
        else if (subject instanceof B1Object obj) {
            if (obj instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState) {
                Object cur = B1SplArrays.startEachRef(ctx, in);
                stack[tempBase + iterator] = cur;
                return;
            }
            if (B1WeakClasses.isMap(obj)) {
                Object cur = B1WeakClasses.refCursor(ctx, (B1InternalObject) obj);
                stack[tempBase + iterator] = cur;
                return;
            }
            if (ctx.instanceOf(obj, "traversable")) throw ctx.error("Error", "An iterator cannot be used with foreach by reference");
            Object cur = new B1PropertyRefCursor(ctx, obj);
            stack[tempBase + iterator] = cur;
        }
        else ctx.diagnostic("Warning", "foreach() argument must be of type array|object, " + ctx.typeName(subject) + " given");
    }
    private boolean nextEachRef(B1RequestContext ctx, B1Array.RefCursor it, int key, int value) {
        if (!(it.source.get() instanceof B1Array)) return false;
        B1Array array = it.source.writable(ctx);
        if (it.pos > 0 && (it.pos > array.size() || !it.lastKey.equals(array.keyAt(it.pos - 1))
                || array.rawAt(it.pos - 1) != it.lastSlot))
            throw ctx.unsupported("structural changes behind a by-reference foreach");
        if (it.pos == array.size()) return false;
        Object k = array.keyAt(it.pos++);
        it.lastKey = k;
        B1Ref slot = array.reference(ctx, k);
        it.lastSlot = slot;
        bind(ctx, value, slot);
        if (key >= 0) write(ctx, key, k);
        return true;
    }
    public boolean nextEach(B1RequestContext ctx, int iterator, int key, int value) {
        Object cur = stack[tempBase + iterator];
        if (cur instanceof B1Array.RefCursor it) return nextEachRef(ctx, it, key, value);
        if (cur instanceof B1IteratorCursor it) {
            if (!it.advance(ctx)) return false;
            Object k = key >= 0 ? it.key(ctx) : null;
            write(ctx,value,it.value());
            if (key >= 0) write(ctx,key,k);
            return true;
        }
        if (cur instanceof B1SplArrayRefCursor it) {
            B1Ref slot = it.next(ctx);
            if (slot == null) return false;
            bind(ctx, value, slot);
            if (key >= 0) write(ctx, key, it.key());
            return true;
        }
        if (cur instanceof B1PropertyRefCursor it) {
            B1Ref slot = it.next(ctx);
            if (slot == null) return false;
            bind(ctx, value, slot);
            if (key >= 0) write(ctx, key, it.name());
            return true;
        }
        if (cur instanceof B1WeakClasses.WeakMapRefCursor it) {
            B1Ref slot = it.next(ctx);
            if (slot == null) return false;
            bind(ctx, value, slot);
            if (key >= 0) write(ctx, key, it.key());
            return true;
        }
        if (cur instanceof B1Generator.Cursor it) {
            if (!it.advance(ctx)) return false;
            write(ctx,value,it.generator.value());
            if (key >= 0) write(ctx,key,it.generator.key());
            return true;
        }
        B1Array.Cursor cursor = (B1Array.Cursor) cur;
        if (cursor == null || cursor.pos == cursor.array.size()) return false;
        int pos = cursor.pos++;
        write(ctx, value, cursor.array.valueAt(pos));
        if (key >= 0) {
            Object k = cursor.array.keyAt(pos);
            write(ctx, key, cursor.stringKeys && k instanceof Long n ? B1Bytes.ofLong(n) : k);
        }
        return true;
    }
    public B1Ref place(B1RequestContext ctx,int id) { return slot(ctx,id); }
    /** FETCH_DIM_RW / ASSIGN_OP container: an undefined CV warns, then exists. */
    public B1Ref placeRW(B1RequestContext ctx,int id) {
        B1Ref ref = slot(ctx,id);
        if (!ref.defined()) ctx.diagnostic("Warning", "Undefined variable $" + names()[id]);
        return ref;
    }
    public void bind(B1RequestContext ctx,int id,B1Ref next) {
        bindSymbol(ctx, names()[id], next);
    }

    void bindSymbol(B1RequestContext ctx, String name, B1Ref next) {
        next.markReference(ctx);
        next.bind();
        Object old = replaceBinding(ctx, name, next);
        releaseSlot(ctx, old);
    }
    /** Binds CV to a returned B1Ref, or writes a non-ref value (with optional notice) when assigning by ref from a call/value. */
    public void bindOrWrite(B1RequestContext ctx, int id, Object src, boolean emitNotice) {
        if (src instanceof B1Ref ref) {
            bind(ctx, id, ref);
        } else {
            if (emitNotice) ctx.assignRefNotice();
            write(ctx, id, src);
        }
    }

    private Object replaceBinding(B1RequestContext ctx,String name,B1Ref next) {
        if (eval) return caller.replaceBinding(ctx,name,next);
        if (top) return ctx.bindGlobal(name,next);
        String[] names = names();
        for (int i = 0; i < names.length; i++) if (name.equals(names[i])) {
            int idx = localBase + i;
            Object old = stack[idx]; stack[idx] = next; return old;
        }
        if (dynamic == null) dynamic = new java.util.LinkedHashMap<>();
        return dynamic.put(name,next);
    }

    public void bindGlobal(B1RequestContext ctx,int id) {
        String name = names()[id];
        B1Ref global = ctx.global(name);
        if (!superglobal(name)) global.markReference(ctx);
        if (top && !eval) return;
        if (eval) { bind(ctx,id,global); return; }
        int idx = localBase + id;
        Object old = stack[idx];
        if (old == global) return;
        global.bind(); stack[idx] = global;
        releaseSlot(ctx, old);
    }
    /** ZEND_BIND_STATIC: the CV becomes a reference to the request's static slot. True when it was just created. */
    public boolean bindStatic(B1RequestContext ctx, int id, B1Callable fn) {
        // a closure's static variables are its own (zend_create_closure duplicates them for each closure object); a
        // first-class callable (a fake closure) shares those of the function it wraps
        java.util.Map<String, B1Ref> map = closure != null && !closure.fake && B1Callable.same(closure.body, fn) ? closure.statics() : ctx.staticVariables(fn);
        String name = names()[id];
        B1Ref slot = map.get(name);
        boolean created = slot == null;
        if (created) map.put(name, slot = new B1Ref());
        slot.markReference(ctx);
        int idx = localBase + id;
        Object old = stack[idx];
        if (old == slot) return created;
        slot.bind(); stack[idx] = slot;
        releaseSlot(ctx, old);
        return created;
    }
    /** Whether the last {@link #staticFast} created the static slot (its initializer runs). */
    public boolean staticCreated;
    /** ZEND_BIND_STATIC in a fast body: the static slot's binding for the CV that held local (bound once more
     * unless local is it already); {@link #staticCreated} tells whether it was just created. */
    public B1Ref staticFast(B1RequestContext ctx, Object local, String name, B1Callable fn) {
        java.util.Map<String, B1Ref> map = closure != null && !closure.fake && B1Callable.same(closure.body, fn) ? closure.statics() : ctx.staticVariables(fn);
        B1Ref slot = map.get(name);
        boolean created = slot == null;
        if (created) map.put(name, slot = new B1Ref());
        slot.markReference(ctx);
        staticCreated = created;
        if (local != slot) slot.bind();
        return slot;
    }
    public void unset(B1RequestContext ctx, int id) {
        String name = names()[id];
        if (eval && !name.startsWith("#")) { caller.unsetSymbol(ctx, name); stack[localBase + id] = caller.symbol(ctx, name); return; }
        int idx = localBase + id;
        Object old = top && !name.startsWith("#") ? ctx.removeGlobal(name) : stack[idx];
        stack[idx] = null;
        releaseSlot(ctx, old);
    }
    void unsetSymbol(B1RequestContext ctx,String name) {
        String[] names = names();
        for (int i = 0; i < names.length; i++) if (names[i].equals(name)) { unset(ctx,i); return; }
        B1Ref old = top ? ctx.removeGlobal(name) : dynamic == null ? null : dynamic.remove(name);
        if (old != null) old.unbind(ctx);
    }

    public Object increment(B1RequestContext ctx, int id, boolean up, boolean prefix) {
        Object old = readDeferred(ctx, id);
        Object value = ctx.add(old, up ? 1L : -1L);
        write(ctx, id, value);
        ctx.finishDiagnostic();
        return prefix ? value : old;
    }

    private B1Ref slot(B1RequestContext ctx, int id) {
        String name = names()[id];
        if (eval && !name.startsWith("#")) return caller.symbol(ctx, name);
        int idx = localBase + id;
        if (top && !name.startsWith("#")) {
            refreshGlobalCache(ctx);
            Object cur = stack[idx];
            if (cur == null) {
                B1Ref g = ctx.global(name);
                stack[idx] = g;
                return g;
            }
            return (B1Ref) cur;
        }
        Object cur = stack[idx];
        if (cur instanceof B1Ref ref) return ref;
        B1Ref ref = new B1Ref();
        if (cur != null) ref.adopt(cur == DEFINED_NULL ? null : cur);
        stack[idx] = ref;
        return ref;
    }
    private void refreshGlobalCache(B1RequestContext ctx) {
        if (globalVersion != ctx.globalVersion) {
            String[] names = names();
            for (int i = 0; i < localCount; i++) if (!names[i].startsWith("#")) stack[localBase + i] = null;
            globalVersion = ctx.globalVersion;
        }
    }
    /** An arrow function's implicit capture of CV id: its borrowed value, or UNDEF when undefined (no warning). */
    public Object implicit(B1RequestContext ctx, int id) {
        if (!top && !eval) {
            Object v = stack[localBase + id];
            if (v == null) return UNDEF;
            if (v == DEFINED_NULL) return null;
            return v instanceof B1Ref ref ? (ref.defined() ? ref.get() : UNDEF) : v;
        }
        return implicitSlowFrame(ctx, id);
    }
    private Object implicitSlowFrame(B1RequestContext ctx, int id) {
        String name = names()[id];
        if (top && !eval && !name.startsWith("#")) {
            refreshGlobalCache(ctx);
            int idx = localBase + id;
            Object cur = stack[idx];
            if (cur == null) cur = stack[idx] = ctx.findGlobal(name);
            B1Ref ref = (B1Ref) cur;
            return ref == null || !ref.defined() ? UNDEF : ref.get();
        }
        if (eval && !name.startsWith("#")) return caller.symbolValue(ctx, name);
        Object v = stack[localBase + id];
        if (v == null) return UNDEF;
        if (v == DEFINED_NULL) return null;
        return v instanceof B1Ref ref ? (ref.defined() ? ref.get() : UNDEF) : v;
    }
    /** {@link #implicit(B1RequestContext,int)} of a fast frame's CV local. */
    public static Object implicit(Object local) {
        if (local instanceof B1Ref ref) return ref.defined() ? ref.get() : UNDEF;
        return local;
    }
    /** The auto-globals every scope sees ($GLOBALS itself is lowered apart). */
    public static boolean superglobal(String name) {
        return switch (name) {
            case "_GET", "_POST", "_COOKIE", "_FILES", "_SERVER", "_ENV", "_REQUEST", "_SESSION" -> true;
            default -> false;
        };
    }
    public Object read(B1RequestContext ctx, int id) {
        if (!frameSpecial) {
            Object v = stack[localBase + id];
            if (v != null && v != DEFINED_NULL && !(v instanceof B1Ref)) return v;
        }
        return readSlowFrame(ctx, id);
    }
    private Object readSlowFrame(B1RequestContext ctx, int id) {
        String name = names()[id];
        if (top && !eval && !name.startsWith("#")) {
            refreshGlobalCache(ctx);
            int idx = localBase + id;
            Object cur = stack[idx];
            if (cur == null) cur = stack[idx] = ctx.findGlobal(name);
            B1Ref ref = (B1Ref) cur;
            if (ref == null || !ref.defined()) { ctx.diagnostic("Warning", "Undefined variable $" + name); return null; }
            return ref.get();
        }
        if (eval && !name.startsWith("#")) {
            Object v = caller.symbolValue(ctx, name);
            if (v == UNDEF) { ctx.diagnostic("Warning", "Undefined variable $" + name); return null; }
            return v;
        }
        Object v = stack[localBase + id];
        if (v == null) { ctx.diagnostic("Warning", "Undefined variable $" + name); return null; }
        if (v == DEFINED_NULL) return null;
        if (v instanceof B1Ref ref) {
            if (!ref.defined()) { ctx.diagnostic("Warning", "Undefined variable $" + name); return null; }
            return ref.get();
        }
        return v;
    }
    /** Read of a definitely-assigned (or quiet) non-boxable CV in a non-top/non-eval frame (<= 16 B, C2 MaxInlineSize). */
    public Object readDefined(int id) {
        Object v = stack[localBase + id];
        return v == DEFINED_NULL ? null : v;
    }
    /** Write to a non-boxable scalar (or first-write uncounted) CV in a non-top/non-eval frame (<= 18 B). */
    public void writeScalar(int id, Object value) {
        stack[localBase + id] = value == null ? DEFINED_NULL : value;
    }
    /** Assign to a non-boxable scalar (or first-write uncounted) CV, returning value (<= 20 B). */
    public Object assignScalar(int id, Object value) {
        stack[localBase + id] = value == null ? DEFINED_NULL : value;
        return value;
    }
    /** First write to an unassigned non-boxable CV in a non-top/non-eval frame (skips old-value release). */
    public void writePlainFirst(int id, Object value) {
        B1Object.retain(value);
        stack[localBase + id] = value == null ? DEFINED_NULL : value;
    }
    /** Write an uncounted (or transferred owned) value to a non-boxable CV in a non-top/non-eval frame. */
    public void writeUncounted(B1RequestContext ctx, int id, Object value) {
        int idx = localBase + id;
        Object cur = stack[idx];
        stack[idx] = value == null ? DEFINED_NULL : value;
        if (cur instanceof B1Counted || cur instanceof pl.codeloom.php.core.PhpResource)
            B1Object.releaseOther(ctx, cur);
    }
    /** Assign an uncounted value to a non-boxable CV in a non-top/non-eval frame, returning value. */
    public Object assignUncounted(B1RequestContext ctx, int id, Object value) {
        int idx = localBase + id;
        Object cur = stack[idx];
        stack[idx] = value == null ? DEFINED_NULL : value;
        if (cur instanceof B1Counted || cur instanceof pl.codeloom.php.core.PhpResource)
            B1Object.releaseOther(ctx, cur);
        return value;
    }
    /** Write to a non-boxable CV in a non-top/non-eval frame (skips top/eval/B1Ref checks). */
    public void writePlain(B1RequestContext ctx, int id, Object value) {
        int idx = localBase + id;
        Object cur = stack[idx];
        B1Object.retain(value);
        stack[idx] = value == null ? DEFINED_NULL : value;
        if (cur instanceof B1Counted || cur instanceof pl.codeloom.php.core.PhpResource)
            B1Object.releaseOther(ctx, cur);
    }
    public Object readDeferred(B1RequestContext ctx, int id) {
        try { return read(ctx, id); }
        catch (B1Thrown thrown) { ctx.deferDiagnosticException(thrown); return null; }
    }
    public void write(B1RequestContext ctx, int id, Object value) {
        if (!top && !eval) {
            int idx = localBase + id;
            Object cur = stack[idx];
            if (cur instanceof B1Ref ref) { ref.set(ctx, value); return; }
            B1Object.retain(value);
            stack[idx] = value == null ? DEFINED_NULL : value;
            if (cur != null && cur != DEFINED_NULL) B1Object.release(ctx, cur);
            return;
        }
        slot(ctx, id).set(ctx, value);
    }
    /** ZEND_ASSIGN used as a value. The result is retained before the write, whose release of the old value can
     * run a destructor that overwrites the CV again. Owned by the caller. */
    public Object assign(B1RequestContext ctx, int id, Object value) {
        if (!top && !eval) {
            int idx = localBase + id;
            Object cur = stack[idx];
            if (cur instanceof B1Ref ref) return ref.setOwned(ctx, value);
            B1Object.retain(value);
            B1Object.retain(value);
            stack[idx] = value == null ? DEFINED_NULL : value;
            if (cur != null && cur != DEFINED_NULL) {
                try { B1Object.release(ctx, cur); }
                catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, value, ex)); }
            }
            return value;
        }
        return slot(ctx, id).setOwned(ctx, value);
    }
    public Object send(B1RequestContext ctx, int id, B1Callable target, int index) {
        if (target != null && target.hasByRef && target.byRef(index)) {
            B1Ref slot = slot(ctx, id);
            slot.markReference(ctx);
            return slot;
        }
        return read(ctx, id);
    }

    String callerLocation() { return caller == null ? "" : " in " + caller.file() + " on line " + caller.line; }

    /** Fast guard for sendValue: skips the 76-byte helper when the callee has no by-ref parameters. */
    public Object checkSendValue(B1RequestContext ctx, B1Callable target, int index, Object value, boolean callResult) {
        if (target != null && target.hasByRef) return sendValue(ctx, target, index, value, callResult);
        return value;
    }
    public Object sendValue(B1RequestContext ctx, B1Callable target, int index, Object value, boolean callResult) {
        if (value instanceof B1Ref) return value;
        if (target != null && target.byRef(index) && !(target instanceof B1Builtin builtin && builtin.preferRef)) {
            if (!callResult) throw ctx.error("Error", target.display + "(): Argument #" + (index + 1)
                    + target.paramLabel(index) + " could not be passed by reference");
            ctx.diagnostic("Notice", "Only variables should be passed by reference");
        }
        return value;
    }

    /**
     * Published only after the last send: a generated callee takes the slots at its entry, a builtin at the call
     * ({@link #handOver}) unless the site is frameless, where it borrows them as php-src's frameless call does.
     */
    public void outgoing(B1Callable target, int index, int slot) {
        if (target == null || target.display == null) return;
        if (index >= outgoing.length) outgoing = java.util.Arrays.copyOf(outgoing, Math.max(index + 1,outgoing.length * 2));
        if (outgoing[index] == 0) outgoingCount++;
        outgoing[index] = slot + 1;
        slowState = true;
        callerBusy = true;
    }

    /**
     * After the arguments of a call that is not frameless are pushed: a builtin callee takes the count sent
     * temporaries over (php-src's frame owns its arguments; B1Builtin releases them), the frame forgetting them
     * unreleased. A generated callee takes them at its entry instead (bound).
     */
    public void handOver(B1RequestContext ctx, B1Callable callee, int count) {
        if (!(callee instanceof B1Builtin)) return;
        int[] out = outgoing;
        int n = Math.min(count, out.length);
        if (n > 0) {
            Object[] s = stack;
            int tb = tempBase;
            int cleared = 0;
            for (int i = 0; i < n; i++) {
                int slot = out[i] - 1;
                if (slot >= 0) {
                    out[i] = 0;
                    cleared++;
                    s[tb + slot] = null;
                }
            }
            outgoingCount -= cleared;
            callerBusy = outgoingCount != 0 || discardedCall != null;
        }
        ctx.moved = callee;
    }

    private void takeSend(B1RequestContext ctx, int index) {
        if (caller != null && !caller.internalCall && index < caller.outgoing.length && caller.outgoing[index] != 0) {
            int slot = caller.outgoing[index] - 1;
            caller.outgoing[index] = 0;
            caller.outgoingCount--;
            caller.callerBusy = caller.outgoingCount != 0 || caller.discardedCall != null;
            caller.releaseTemp(ctx, slot);
        }
    }

    void transferDiscarded(B1Callable from, B1Callable to) {
        if (discardedCall == from) {
            discardedCall = to;
            callerBusy = outgoingCount != 0 || to != null;
        }
    }

    /** Transfer every passed zval before RECV can raise. Traces include later parameters and extras. */
    public void bindArguments(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second) {
        bindArguments(ctx, fn, args, first, second, B1Callable.OMITTED);
    }
    /** Three-fixed-argument binding for non-generator Mode.FRAME bodies (RUN3 / invoke3). */
    public void bindArguments(B1RequestContext ctx, B1Callable fn, Object[] args, Object first, Object second, Object third) {
        boolean moved = ctx.moved == fn && !(first instanceof B1Callable.ShortNamed);
        if (ctx.moved == fn) ctx.moved = null;
        if (caller != null) {
            discardReturn = caller.discardedCall == fn;
            caller.discardedCall = null;
            caller.callerBusy = caller.outgoingCount != 0;
        }
        B1Callable.ShortNamed named = first instanceof B1Callable.ShortNamed values ? values : null;
        int count = named != null ? named.count() : args != null ? args.length
                : third != B1Callable.OMITTED ? 3 : second != B1Callable.OMITTED ? 2 : first != B1Callable.OMITTED ? 1 : 0;
        passed = Math.min(count,fn.arity() - (fn.variadic ? 1 : 0));
        for (int i = 0; i < passed; i++) {
            Object value = named != null ? named.at(i) : args != null ? args[i] : i == 0 ? first : i == 1 ? second : third;
            if (value == B1Callable.OMITTED) continue;
            if (fn.byRef(i) && value instanceof B1Ref ref) {
                if (!moved) ref.bind();
                stack[localBase + i] = ref;
            } else if (value instanceof B1Ref ref) {
                write(ctx, i, ref.get());
                if (moved) ref.unbind(ctx);
            } else if (!top && !eval) {
                if (!moved) B1Object.retain(value);
                stack[localBase + i] = value == null ? DEFINED_NULL : value;
            } else {
                write(ctx, i, value);
                if (moved) B1Object.release(ctx, value);
            }
            if (!moved) takeSend(ctx, i);
        }
        if (count > passed) {
            extras = args == null ? new Object[count - passed] : java.util.Arrays.copyOfRange(args, passed, count);
            for (int i = 0; i < extras.length; i++) {
                if (args == null) {
                    int idx = passed + i;
                    extras[i] = idx == 0 ? first : idx == 1 ? second : third;
                }
                if (!moved) {
                    B1Object.retain(extras[i]);
                    takeSend(ctx, passed + i);
                }
            }
        }
        if (ctx.nextNamedExtras != null) {
            namedExtras = ctx.nextNamedExtras;
            ctx.nextNamedExtras = null;
        }
    }

    public void bindVariadic(B1RequestContext ctx,int id) {
        B1Array args = new B1Array((extras == null ? 0 : extras.length) + (namedExtras == null ? 0 : namedExtras.size()));
        if (extras != null) for (Object extra : extras) args.append(ctx,extra);
        if (namedExtras != null) {
            for (int i = 0; i < namedExtras.size(); i++) {
                Object raw = namedExtras.rawAt(i);
                Object elem = raw instanceof B1Ref ref && ref.reference() ? ref : namedExtras.valueAt(i);
                args.putInit(ctx, namedExtras.keyAt(i), elem);
            }
        }
        write(ctx,id,args); args.release(ctx);
    }

    public void bindVariadicTyped(B1RequestContext ctx, int id, String type) {
        if (type == null || type.equals("mixed")) { bindVariadic(ctx, id); return; }
        boolean strict = caller != null && !caller.internalCall && caller.strictTypes();
        int posCount = extras == null ? 0 : extras.length;
        B1Array args = new B1Array(posCount + (namedExtras == null ? 0 : namedExtras.size()));
        try {
            if (extras != null) {
                for (int k = 0; k < extras.length; k++) {
                    Object raw = extras[k];
                    Object checked = checkVariadicElem(ctx, raw, id + 1 + k, type, strict);
                    if (checked != raw) {
                        extras[k] = B1Object.retain(checked);
                        B1Object.release(ctx, raw);
                    }
                    args.append(ctx, checked);
                }
            }
            if (namedExtras != null) {
                int namedNum = id + 1 + posCount;
                for (int k = 0; k < namedExtras.size(); k++) {
                    Object raw = namedExtras.rawAt(k);
                    Object elem = raw instanceof B1Ref ref && ref.reference() ? ref : namedExtras.valueAt(k);
                    Object checked = checkVariadicElem(ctx, elem, namedNum, type, strict);
                    if (checked != elem) {
                        namedExtras.put(ctx, namedExtras.keyAt(k), checked);
                    }
                    args.putInit(ctx, namedExtras.keyAt(k), checked);
                }
            }
            write(ctx, id, args);
            args.release(ctx);
        } catch (Throwable ex) {
            Throwable pending = B1Thrown.released(ctx, args, ex);
            B1Thrown.propagate(pending);
        }
    }

    public void checkParameter(B1RequestContext ctx, int id, int required, int total,String type) {
        if (!supplied(id)) {
            if (passed > id) throw ctx.error("ArgumentCountError", function() + "(): Argument #" + (id + 1)
                    + " ($" + names()[id] + ") not passed");
            throw ctx.error("ArgumentCountError", "Too few arguments to function " + function()
                    + "(), " + passed + " passed" + callerLocation() + (total == required ? " and exactly " : " and at least ") + required + " expected");
        }
        Object value = localValue(id);
        if (type == null || type.equals("mixed")) return;
        String sc = scope();
        Object coerced = B1Types.accept(ctx,value,type,caller != null && !caller.internalCall && caller.strictTypes(),sc);
        if (coerced == B1Types.REJECT) throw ctx.error("TypeError",function() + "(): Argument #" + (id+1)
                + " ($" + names()[id] + ") must be of type " + B1Types.display(ctx,type,sc) + ", " + ctx.typeName(value) + " given"
                + (caller == null || caller.internalCall ? "" : ", called" + callerLocation()));
        if (coerced != value) write(ctx,id,coerced);
    }
    static Object scalar(B1RequestContext ctx,Object value,String type,boolean strict) {
        if (type.equals("array")) return value instanceof B1Array ? value : null;
        if (type.equals("callable")) return ctx.isCallable(value) ? value : null;
        if (type.equals("int")) return value instanceof Long ? value : strict ? null : ctx.integer(value);
        if (value instanceof B1Bytes || value instanceof String) return value;
        if (strict) return null;
        if (value instanceof Number || value instanceof Boolean || value instanceof B1Object obj && obj.method(ctx,"__tostring") != null)
            return B1Bytes.of(ctx.stringBytes(value));
        return null;
    }
    public Object checkReturn(B1RequestContext ctx,String type,Object value,boolean missing) {
        if (type.equals("never")) throw ctx.error("TypeError",function() + "(): never-returning function must not implicitly return");
        String sc = scope();
        if (!missing) {
            if (type.equals("mixed")) return value;
            if (value == null && type.equals("?string")) return null;
            Object accepted = B1Types.accept(ctx,value,type,strictTypes(),sc);
            if (accepted != B1Types.REJECT) return accepted;
        }
        throw ctx.error("TypeError",function() + "(): Return value must be of type " + B1Types.display(ctx,type,sc) + ", "
                + (missing ? "none" : ctx.typeName(value)) + " returned");
    }

    public boolean supplied(int id) { return id < passed && stack[localBase + id] != null; }
    private int passed;
    int argumentCount() {
        return passed + (hasExtra0 ? 1 : 0) + (extras == null ? 0 : extras.length);
    }

    Object argument(int i) {
        if (i < passed) return fast ? mirrored(i) : localValue(i);
        Object extra = hasExtra0 ? extra0 : extras[i - passed];
        return extra instanceof B1Ref ref ? ref.get() : extra;
    }

    B1Array definedVariables(B1RequestContext ctx) {
        if (eval) return caller.definedVariables(ctx);
        if (top) return ctx.globalsArray();
        String[] names = names();
        B1Array result = new B1Array(names.length);
        for (int i = 0; i < names.length; i++) {
            if (names[i].startsWith("#")) continue;
            Object v = stack[localBase + i];
            if (v == null) continue;
            if (v instanceof B1Ref ref) {
                if (ref.defined()) result.put(ctx, names[i], ref.reference() ? ref : ref.get());
            } else {
                result.put(ctx, names[i], v == DEFINED_NULL ? null : v);
            }
        }
        if (dynamic != null) dynamic.forEach((name, slot) -> {
            if (slot.defined()) result.put(ctx, name, slot.reference() ? slot : slot.get());
        });
        return result;
    }

    boolean isTop() { return top && !eval; }
    public B1Array traceArguments(B1RequestContext ctx) {
        return traceArguments(ctx, false);
    }
    B1Array traceArguments(B1RequestContext ctx, boolean includeNamed) {
        B1Array args = new B1Array(passed + (hasExtra0 ? 1 : 0) + (extras == null ? 0 : extras.length)
                + (includeNamed && namedExtras != null ? namedExtras.size() : 0));
        if (fast) for (int i = 0; i < passed; i++) args.append(ctx, mirrored(i));
        else for (int i = 0; i < passed; i++) args.append(ctx, localValue(i));
        if (hasExtra0) args.append(ctx, extra0 instanceof B1Ref ref ? ref.get() : extra0);
        if (extras != null) for (Object extra : extras) args.append(ctx, extra instanceof B1Ref ref ? ref.get() : extra);
        if (includeNamed && namedExtras != null) {
            for (int i = 0; i < namedExtras.size(); i++) {
                args.putInit(ctx, namedExtras.keyAt(i), namedExtras.valueAt(i));
            }
        }
        return args;
    }

    public Object storeTemp(B1RequestContext ctx, int id, Object value, boolean owned) {
        if (!owned) B1Object.retain(value);
        stack[tempBase + id] = value;
        return value;
    }
    /** Stores an already-owned or uncounted value into temporary slot id (<= 11 B, C2 MaxInlineSize). */
    public Object putTemp(int id, Object value) {
        stack[tempBase + id] = value;
        return value;
    }

    public Object temp(int id) { return stack[tempBase + id]; }
    /** Temporary id's value was handed over: the slot forgets it unreleased. */
    public void forgetTemp(int id) { stack[tempBase + id] = null; }
    public Object[] arguments(int[] slots) {
        Object[] args = new Object[slots.length];
        Object[] s = stack;
        int tb = tempBase;
        for (int i = 0; i < args.length; i++) args[i] = s[tb + slots[i]];
        return args;
    }
    public void outgoingAll(B1Callable callee, int[] slots) {
        for (int i = 0; i < slots.length; i++) outgoing(callee,i,slots[i]);
    }
    public void releaseAll(B1RequestContext ctx, int[] slots) {
        for (int id : slots) releaseTemp(ctx,id);
    }
    public Throwable unwindAll(B1RequestContext ctx, int[] slots, Throwable pending) {
        for (int id : slots) pending = unwindTemp(ctx,id,pending);
        return pending;
    }

    public void releaseTemp(B1RequestContext ctx, int id) {
        int idx = tempBase + id;
        Object old = stack[idx];
        if (old == null) return;
        stack[idx] = null;
        if (old instanceof B1Counted || old instanceof pl.codeloom.php.core.PhpResource)
            B1Object.releaseOther(ctx, old);
    }
    public Throwable unwindTemp(B1RequestContext ctx, int id, Throwable pending) {
        if (outgoingCount != 0) {
            java.util.Arrays.fill(outgoing, 0);
            outgoingCount = 0;
            callerBusy = discardedCall != null;
        }
        try { releaseTemp(ctx, id); return pending; }
        catch (Throwable ex) { return B1Thrown.chain(ctx, ex, pending); }
    }

    /** Transfer the protected NEW result out of the construction region. */
    public Object constructed(B1RequestContext ctx, int id, B1Object self, Object ctorResult) {
        self.constructing = false;
        B1Object.release(ctx, ctorResult);
        stack[tempBase + id] = null;
        return self;
    }

    public void takeException(B1RequestContext ctx, int id, B1Thrown thrown) {
        try { write(ctx, id, thrown.exception); }
        finally { B1Object.release(ctx, thrown.exception); }
    }

    /** ZEND_RETURN_BY_REF: returns an owned B1Ref from a function declared with &. */
    public Object returnByRefPlace(B1RequestContext ctx, B1Ref ref, String returnType) {
        ref.markReference(ctx);
        if (returnType != null) {
            Object current = ref.get();
            Object checked = checkReturn(ctx, returnType, current, false);
            if (checked != current) ref.set(ctx, checked);
        }
        ref.bind();
        return ref;
    }
    /** ZEND_RETURN_BY_REF from a call result: forwards an owned B1Ref, or warns and wraps a non-ref value. */
    public Object returnByRefCall(B1RequestContext ctx, Object value, String returnType) {
        if (value instanceof B1Ref ref) {
            if (returnType != null) {
                try {
                    Object current = ref.get();
                    Object checked = checkReturn(ctx, returnType, current, false);
                    if (checked != current) ref.set(ctx, checked);
                } catch (Throwable ex) {
                    B1Thrown.propagate(B1Thrown.released(ctx, ref, ex));
                    throw ex;
                }
            }
            return ref;
        }
        return returnByRefValue(ctx, value, returnType, true);
    }
    /** ZEND_RETURN_BY_REF from a non-variable expression (or bare return): emits Notice and returns a fresh B1Ref. */
    public Object returnByRefValue(B1RequestContext ctx, Object value, String returnType, boolean owned) {
        Object result = value;
        if (returnType != null) {
            Object checked;
            try {
                checked = checkReturn(ctx, returnType, value, false);
            } catch (Throwable ex) {
                if (owned) B1Thrown.propagate(B1Thrown.released(ctx, value, ex));
                throw ex;
            }
            if (checked != value) {
                if (owned) B1Object.release(ctx, value);
                result = B1Object.retain(checked);
                owned = true;
            }
        }
        ctx.diagnostic("Notice", "Only variable references should be returned by reference");
        B1Ref ref = new B1Ref();
        if (owned) ref.adopt(result);
        else ref.set(ctx, result);
        ref.markReference(ctx);
        return ref;
    }

    public Object leave(B1RequestContext ctx, Throwable pending, Object returned) {
        pending = ctx.leavingDiagnostic(pending);
        if (discardReturn && pending == null) {
            Object unused = returned;
            returned = null;
            try { B1Object.release(ctx, unused); } catch (Throwable ex) { pending = ex; }
        }
        if (!returnRef && pending == null && returned instanceof B1Ref ref) {
            Object unwrapped = B1Object.retain(ref.get());
            returned = unwrapped;
            try { ref.unbind(ctx); } catch (Throwable ex) { pending = ex; }
        }
        ctx.pop(this); // PHP unlinks the callee before destructing its CVs and extras.
        try {
            Object[] s = stack;
            String[] names = top ? names() : null;
            int lb = localBase;
            for (int i = 0; i < localCount; i++) {
                Object slot = s[lb + i];
                if (slot == null) continue;
                s[lb + i] = null;
                if (slot == DEFINED_NULL || (names != null && !names[i].startsWith("#"))) continue;
                if (slot instanceof B1Counted || slot instanceof pl.codeloom.php.core.PhpResource) {
                    pending = unwindSlow(ctx, slot, pending);
                }
            }
            if (dynamic != null) {
                java.util.LinkedHashMap<String, B1Ref> dropDyn = dynamic;
                dynamic = null;
                for (B1Ref slot : dropDyn.values()) {
                    try { slot.unbind(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
                }
            }
            if (extras != null) {
                Object[] dropExtras = extras;
                extras = null;
                for (Object extra : dropExtras) {
                    pending = unwindOwned(ctx, extra, pending);
                }
            }
            if (namedExtras != null) {
                B1Array drop = namedExtras;
                namedExtras = null;
                try { drop.release(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
            }
            int tb = tempBase;
            for (int i = 0; i < tempCount; i++) {
                Object old = s[tb + i];
                if (old != null) {
                    s[tb + i] = null;
                    if (old instanceof B1Counted || old instanceof pl.codeloom.php.core.PhpResource) {
                        pending = unwindSlow(ctx, old, pending);
                    }
                }
            }
            if (pending != null) {
                pending = unwindOwned(ctx, returned, pending);
            }
        } finally {
            if (pooled) {
                try { ctx.releaseFrame(this); }
                catch (Throwable ex) {
                    if (pending != null && pending != ex) ex.addSuppressed(pending);
                    throw ex;
                }
            } else {
                stack = NO_TEMPS;
                localCount = tempCount = 0;
            }
        }
        B1Thrown.propagate(pending);
        return returned;
    }
}
