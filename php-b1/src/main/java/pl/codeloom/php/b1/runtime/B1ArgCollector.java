package pl.codeloom.php.b1.runtime;

/**
 * Collects arguments for a call containing argument unpacking ({@code ...$args}): positional arguments,
 * unpacked arrays (positional and string-keyed named arguments) and unpacked Traversables, with exact
 * D17 reference counting on both normal completion and exceptional unwind.
 *
 * <p>Stores the first 4 positional arguments in inline slots ({@code v0..v3}) with lazy overflow
 * storage past 4, and is recycled through {@link B1RequestContext}'s LIFO pool to eliminate
 * per-call {@code B1ArgCollector}/{@code ArrayList}/{@code Object[]} allocations.
 */
public final class B1ArgCollector extends B1Counted {
    private static final int MAX_POOLED_OVERFLOW = 32;

    private B1Callable callee;
    private boolean construct;
    private Object v0, v1, v2, v3;
    private Object[] overflow;
    private int count;
    private boolean hasHoles;
    private B1Array namedExtras;
    private int preparedSlot = Integer.MIN_VALUE;
    private B1Bytes preparedName;
    private boolean released;
    /** 0 = unpooled/in-pool, 1 = recycle on invoke/unwind, 2 = recycle on release(ctx). */
    private byte poolMode;

    B1ArgCollector() {}

    public B1ArgCollector(B1Callable callee, boolean construct) {
        this.callee = callee;
        this.construct = construct;
    }

    /** Borrows a collector for a fast-mode try/unwind call site (recycled on normal invoke or unwind). */
    public static B1ArgCollector acquire(B1RequestContext ctx, B1Callable callee, boolean construct) {
        B1ArgCollector c = ctx.borrowArgCollector();
        c.reset(callee, construct, (byte) 1);
        return c;
    }

    /** Borrows a collector owned by a frame temp slot (recycled when {@link #release} runs). */
    public static B1ArgCollector acquireForFrame(B1RequestContext ctx, B1Callable callee, boolean construct) {
        B1ArgCollector c = ctx.borrowArgCollector();
        c.reset(callee, construct, (byte) 2);
        return c;
    }

    private void reset(B1Callable callee, boolean construct, byte mode) {
        this.callee = callee;
        this.construct = construct;
        this.count = 0;
        this.hasHoles = false;
        this.namedExtras = null;
        this.preparedSlot = Integer.MIN_VALUE;
        this.preparedName = null;
        this.released = false;
        this.poolMode = mode;
    }

    private Object slotAt(int i) {
        return switch (i) {
            case 0 -> v0;
            case 1 -> v1;
            case 2 -> v2;
            case 3 -> v3;
            default -> overflow[i - 4];
        };
    }

    private void setAt(int i, Object val) {
        switch (i) {
            case 0 -> v0 = val;
            case 1 -> v1 = val;
            case 2 -> v2 = val;
            case 3 -> v3 = val;
            default -> overflow[i - 4] = val;
        }
    }

    private void append(Object val) {
        int n = count;
        count = n + 1;
        switch (n) {
            case 0 -> v0 = val;
            case 1 -> v1 = val;
            case 2 -> v2 = val;
            case 3 -> v3 = val;
            default -> appendOverflow(n - 4, val);
        }
    }

    private void appendOverflow(int idx, Object val) {
        Object[] ov = overflow;
        if (ov == null) {
            ov = new Object[8];
            overflow = ov;
        } else if (idx >= ov.length) {
            ov = java.util.Arrays.copyOf(ov, ov.length * 2);
            overflow = ov;
        }
        ov[idx] = val;
    }

    private Object[] toArgArray() {
        int n = count;
        Object[] arr = new Object[n];
        if (n > 0) arr[0] = v0;
        if (n > 1) arr[1] = v1;
        if (n > 2) arr[2] = v2;
        if (n > 3) arr[3] = v3;
        if (n > 4) System.arraycopy(overflow, 0, arr, 4, n - 4);
        return arr;
    }

    public boolean hasByRef() {
        return callee != null && callee.hasByRef;
    }

    public boolean nextByRef() {
        return callee != null && callee.byRef(count);
    }

    private boolean takesRef(int slot) {
        if (callee == null) return false;
        if (slot < 0) return callee.variadic && callee.byRef(Math.max(0, callee.arity() - 1));
        return callee.byRef(slot);
    }

    private int paramIndex(int slot) {
        return slot < 0 ? Math.max(0, callee.arity() - 1) : slot;
    }

    public void addRef(B1RequestContext ctx, B1Ref ref) {
        ref.markReference(ctx);
        ref.bind();
        append(ref);
    }

    public void addValue(B1RequestContext ctx, Object val) {
        B1Object.retain(val);
        append(val);
    }

    public void addValueChecked(B1RequestContext ctx, Object val) {
        addValueChecked(ctx, val, true);
    }

    public void addValueChecked(B1RequestContext ctx, Object val, boolean callResult) {
        int slot = count;
        if (callee != null && callee.byRef(slot) && !(callee instanceof B1Builtin b && b.preferRef)) {
            if (!callResult) {
                throw ctx.error("Error", callee.display + "(): Argument #" + (slot + 1)
                        + callee.paramLabel(slot) + " could not be passed by reference");
            }
            ctx.diagnostic("Notice", "Only variables should be passed by reference");
        }
        B1Object.retain(val);
        append(val);
    }

    /** Resolves a named variable/place argument before reading it; returns whether the target parameter takes a reference. */
    public boolean prepareNamed(B1RequestContext ctx, String name) {
        int slot = bindNamed(ctx, name);
        preparedSlot = slot;
        preparedName = slot < 0 ? B1Bytes.ofUtf8(name) : null;
        return takesRef(slot);
    }

    public void addPreparedRef(B1RequestContext ctx, B1Ref ref) {
        ref.markReference(ctx);
        store(ctx, preparedSlot, preparedName, ref, false);
    }

    public void addPreparedValue(B1RequestContext ctx, Object val) {
        store(ctx, preparedSlot, preparedName, val, false);
    }

    /** Binds a named $this value argument silently (PHP 8.5 passes $this by value to by-ref params without Error/Notice). */
    public void addNamedSilent(B1RequestContext ctx, String name, Object val) {
        int slot = bindNamed(ctx, name);
        store(ctx, slot, slot < 0 ? B1Bytes.ofUtf8(name) : null, val, false);
    }

    /** Binds a named non-place value argument after evaluating it. */
    public void addNamedValue(B1RequestContext ctx, String name, Object val, boolean callResult) {
        int slot = bindNamed(ctx, name);
        if (takesRef(slot) && !(callee instanceof B1Builtin b && b.preferRef)) {
            if (!callResult) {
                int pIdx = paramIndex(slot);
                throw ctx.error("Error", callee.display + "(): Argument #" + (pIdx + 1)
                        + callee.paramLabel(pIdx) + " could not be passed by reference");
            }
            ctx.diagnostic("Notice", "Only variables should be passed by reference");
        }
        store(ctx, slot, slot < 0 ? B1Bytes.ofUtf8(name) : null, val, false);
    }

    /** Unpacks a slice of an array for call_user_func_array() on variadic or __call targets with string keys. */
    void unpackSlice(B1RequestContext ctx, B1Array array, int start, int len) {
        boolean seenNamed = false;
        for (int i = 0; i < len; i++) {
            int p = start + i;
            Object key = array.keyAt(p);
            int slot;
            B1Bytes nameBytes = null;
            if (key instanceof B1Bytes nb) {
                seenNamed = true;
                nameBytes = nb;
                slot = bindNamed(ctx, nb.toString());
            } else if (seenNamed) {
                throw ctx.error("Error", "Cannot use positional argument after named argument");
            } else {
                slot = count;
            }
            Object elem;
            boolean freshRef = false;
            if (takesRef(slot)) {
                Object raw = array.rawAt(p);
                if (raw instanceof B1Ref ref && ref.reference()) {
                    elem = ref;
                } else {
                    int pIdx = paramIndex(slot);
                    if (!(callee instanceof B1Builtin b && b.preferRef)) {
                        ctx.diagnostic("Warning", callee.display + "(): Argument #" + (pIdx + 1)
                                + (slot < 0 ? "" : callee.paramLabel(pIdx))
                                + " must be passed by reference, value given");
                    }
                    B1Ref fresh = new B1Ref();
                    fresh.set(ctx, array.valueAt(p));
                    fresh.markReference(ctx);
                    elem = fresh;
                    freshRef = true;
                }
            } else {
                elem = array.valueAt(p);
            }
            store(ctx, slot, nameBytes, elem, freshRef);
        }
    }

    /** Unpacks a variable place ({@code ...$var}): separates shared arrays when an element lands on a by-ref param. */
    public void unpackPlace(B1RequestContext ctx, B1Ref sourceRef) {
        Object src = sourceRef.get();
        if (src instanceof B1Array array) {
            if (callee != null && callee.hasByRef && landsOnRef(array)) {
                B1Array writable = sourceRef.writable(ctx);
                unpackArray(ctx, writable, true);
            } else if (array.packed() && (callee == null || !callee.hasByRef)) {
                unpackPackedByValue(array);
            } else {
                unpackArray(ctx, array, false);
            }
            return;
        }
        unpackValue(ctx, src);
    }

    /** Unpacks any expression value ({@code ...$expr}): array or Traversable, else TypeError. */
    public void unpackValue(B1RequestContext ctx, Object source) {
        if (source instanceof B1Array array) {
            if (array.packed() && (callee == null || !callee.hasByRef)) {
                unpackPackedByValue(array);
            } else {
                unpackArray(ctx, array, false);
            }
            return;
        }
        if (!(source instanceof B1Object obj) || !ctx.instanceOf(obj, "traversable")) {
            throw ctx.error("TypeError", "Only arrays and Traversables can be unpacked, " + ctx.typeName(source) + " given");
        }
        unpackTraversable(ctx, obj);
    }

    /** Fast path for unpacking a packed array when the callee has no by-reference parameters: zero key boxing. */
    private void unpackPackedByValue(B1Array array) {
        int sz = array.size();
        if (sz == 0) return;
        if (count == 0 && sz <= 3) {
            Object a0 = array.valueAt(0);
            B1Object.retain(a0);
            v0 = a0;
            if (sz > 1) {
                Object a1 = array.valueAt(1);
                B1Object.retain(a1);
                v1 = a1;
                if (sz > 2) {
                    Object a2 = array.valueAt(2);
                    B1Object.retain(a2);
                    v2 = a2;
                }
            }
            count = sz;
            return;
        }
        for (int p = 0; p < sz; p++) {
            Object elem = array.valueAt(p);
            B1Object.retain(elem);
            append(elem);
        }
    }

    private boolean landsOnRef(B1Array array) {
        int pos = count;
        int fixed = callee.arity() - (callee.variadic ? 1 : 0);
        for (int p = 0; p < array.size(); p++) {
            Object key = array.keyAt(p);
            int target;
            if (key instanceof B1Bytes bytes) {
                String name = bytes.toString();
                target = -1;
                for (int i = 0; i < fixed; i++) {
                    if (callee.locals[i].equals(name)) { target = i; break; }
                }
            } else {
                target = pos++;
            }
            if (takesRef(target)) return true;
        }
        return false;
    }

    private int bindNamed(B1RequestContext ctx, String name) {
        if (callee == null) {
            throw ctx.error("Error", "Unknown named parameter $" + name);
        }
        if (!callee.isMagicCall()) {
            int fixed = callee.arity() - (callee.variadic ? 1 : 0);
            for (int i = 0; i < fixed; i++) {
                if (callee.locals[i].equals(name)) {
                    if (i < count) {
                        if (slotAt(i) != B1Callable.OMITTED) {
                            throw ctx.error("Error", "Named parameter $" + name + " overwrites previous argument");
                        }
                        return i;
                    }
                    if (i > count) hasHoles = true;
                    while (count <= i) append(B1Callable.OMITTED);
                    return i;
                }
            }
        }
        if (!callee.variadic) {
            throw ctx.error("Error", "Unknown named parameter $" + name);
        }
        if (namedExtras == null) namedExtras = B1Array.hashed(4);
        B1Bytes keyBytes = B1Bytes.ofUtf8(name);
        if (namedExtras.contains(keyBytes)) {
            throw ctx.error("Error", "Named parameter $" + name + " overwrites previous argument");
        }
        return -1;
    }

    private void unpackArray(B1RequestContext ctx, B1Array array, boolean variable) {
        boolean seenNamed = false;
        for (int p = 0; p < array.size(); p++) {
            Object key = array.keyAt(p);
            int slot;
            B1Bytes nameBytes = null;
            if (key instanceof B1Bytes nb) {
                seenNamed = true;
                nameBytes = nb;
                slot = bindNamed(ctx, nb.toString());
            } else if (seenNamed) {
                throw ctx.error("Error", "Cannot use positional argument after named argument during unpacking");
            } else {
                slot = count;
            }
            Object elem;
            if (takesRef(slot)) {
                if (variable) {
                    B1Ref ref = array.reference(ctx, key);
                    ref.markReference(ctx);
                    elem = ref;
                } else {
                    Object raw = array.rawAt(p);
                    if (raw instanceof B1Ref ref && ref.reference()) {
                        elem = ref;
                    } else {
                        B1Ref fresh = new B1Ref();
                        fresh.set(ctx, array.valueAt(p));
                        fresh.markReference(ctx);
                        elem = fresh;
                    }
                }
            } else {
                elem = array.valueAt(p);
            }
            store(ctx, slot, nameBytes, elem, !variable && elem instanceof B1Ref && array.rawAt(p) != elem);
        }
    }

    private void unpackTraversable(B1RequestContext ctx, B1Object obj) {
        Object cursor = B1IteratorCursor.of(ctx, obj);
        Throwable pending = null;
        boolean seenNamed = false;
        try {
            while (true) {
                Object val = B1Frame.nextValue(ctx, cursor);
                if (val == B1Frame.UNDEF) break;
                Object key = B1Frame.currentKey(ctx, cursor);
                if (!(key instanceof Long || key instanceof B1Bytes || key instanceof String)) {
                    throw ctx.error("Error", "Keys must be of type int|string during argument unpacking");
                }
                Object canonical = ctx.arrayKey(key);
                int slot;
                B1Bytes nameBytes = null;
                if (canonical instanceof B1Bytes nb) {
                    seenNamed = true;
                    nameBytes = nb;
                    slot = bindNamed(ctx, nb.toString());
                } else if (seenNamed) {
                    throw ctx.error("Error", "Cannot use positional argument after named argument during unpacking");
                } else {
                    slot = count;
                }
                Object elem = val;
                boolean freshRef = false;
                if (takesRef(slot)) {
                    if (!(callee instanceof B1Builtin b && b.preferRef)) {
                        ctx.diagnostic("Warning", "Cannot pass by-reference argument " + (paramIndex(slot) + 1)
                                + " of " + callee.display + "() by unpacking a Traversable, passing by-value instead");
                    }
                    B1Ref fresh = new B1Ref();
                    fresh.set(ctx, val);
                    fresh.markReference(ctx);
                    elem = fresh;
                    freshRef = true;
                }
                store(ctx, slot, nameBytes, elem, freshRef);
            }
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = B1Thrown.released(ctx, cursor, pending);
        B1Thrown.propagate(pending);
    }

    private void store(B1RequestContext ctx, int slot, B1Bytes nameBytes, Object elem, boolean alreadyOwned) {
        if (slot < 0) {
            namedExtras.putInit(ctx, nameBytes, elem);
            if (alreadyOwned) B1Object.release(ctx, elem);
            return;
        }
        if (!alreadyOwned) B1Object.retain(elem);
        if (slot == count) append(elem);
        else setAt(slot, elem);
    }

    public Object invoke(B1RequestContext ctx, B1Object receiver, Object dynamic, B1Frame callerFrame,
                         boolean discardReturn, boolean isStatic, String staticClass, B1Object self) {
        B1Callable target = callee;
        if (target == null) return invokeNull(ctx);
        if (discardReturn && callerFrame != null) callerFrame.discardCallResult(target);
        if (isStatic) prepareStaticCall(ctx, target, receiver, dynamic, staticClass, self);
        if (dynamic instanceof B1Closure closure && callerFrame != null) callerFrame.nextClosure = closure;
        if (namedExtras != null) prepareNamedExtras(ctx, target);
        int n = count;
        boolean canMove = target.consumes(ctx) && !target.isMagicCall();
        if (canMove) ctx.moved = target;
        Object result = null;
        Throwable pending = null;
        try {
            if (hasHoles || n > 3) {
                result = callArgArray(ctx, target, receiver);
            } else {
                result = switch (n) {
                    case 0 -> target.invoke0(ctx, receiver);
                    case 1 -> target.invoke1(ctx, receiver, v0);
                    case 2 -> target.invoke2(ctx, receiver, v0, v1);
                    default -> target.invoke3(ctx, receiver, v0, v1, v2);
                };
            }
        } catch (Throwable ex) {
            ctx.returnRef = false;
            pending = ex;
        }
        if (ctx.nextNamedExtras != null || pending != null || !canMove || B1Callable.same(ctx.moved, target)) {
            return finishInvokeSlow(ctx, target, result, pending, canMove);
        }
        clearValues();
        released = true;
        if (poolMode == 1) clearAndRecycle(ctx);
        return result;
    }

    private Object callArgArray(B1RequestContext ctx, B1Callable target, B1Object receiver) {
        return target.invoke(ctx, receiver, toArgArray());
    }

    private static void prepareStaticCall(B1RequestContext ctx, B1Callable target, B1Object receiver,
                                          Object dynamic, String staticClass, B1Object self) {
        if (staticClass != null) ctx.prepareStatic(target, staticClass, receiver, self);
        else ctx.prepareDynamicStatic(target, dynamic, receiver);
    }

    private Object finishInvokeSlow(B1RequestContext ctx, B1Callable target, Object result,
                                    Throwable pending, boolean canMove) {
        if (ctx.nextNamedExtras != null) pending = releaseLeftoverExtras(ctx, pending);
        if (canMove && !B1Callable.same(ctx.moved, target)) {
            clearValues();
        } else {
            if (canMove) ctx.moved = null;
            pending = releaseValues(ctx, pending);
        }
        released = true;
        if (pending != null) {
            pending = B1Thrown.released(ctx, result, pending);
            B1Thrown.propagate(pending);
        }
        if (poolMode == 1) clearAndRecycle(ctx);
        return result;
    }

    private Object invokeNull(B1RequestContext ctx) {
        Throwable err = releaseInternal(ctx, null);
        if (err != null) B1Thrown.propagate(err);
        if (poolMode == 1) clearAndRecycle(ctx);
        return null;
    }

    private void prepareNamedExtras(B1RequestContext ctx, B1Callable target) {
        if (target instanceof B1Builtin b && !b.acceptsNamedExtras) {
            ctx.returnRef = false;
            Throwable err = count < b.required || count > b.max
                    ? b.arityError(ctx, count)
                    : ctx.error("ArgumentCountError", b.name + "() does not accept unknown named parameters");
            err = releaseInternal(ctx, err);
            B1Thrown.propagate(err);
        }
        ctx.nextNamedExtras = namedExtras;
        namedExtras = null;
    }

    private static Throwable releaseLeftoverExtras(B1RequestContext ctx, Throwable pending) {
        B1Array leftover = ctx.nextNamedExtras;
        ctx.nextNamedExtras = null;
        return B1Thrown.released(ctx, leftover, pending);
    }

    public void unwind(B1RequestContext ctx, Throwable pending) {
        Throwable err = releaseInternal(ctx, pending);
        if (poolMode == 1) clearAndRecycle(ctx);
        if (err != pending) B1Thrown.propagate(err);
    }

    void release(B1RequestContext ctx) {
        Throwable err = releaseInternal(ctx, null);
        if (poolMode == 2) clearAndRecycle(ctx);
        B1Thrown.propagate(err);
    }

    private Throwable releaseInternal(B1RequestContext ctx, Throwable pending) {
        if (released) return pending;
        released = true;
        pending = releaseValues(ctx, pending);
        if (namedExtras != null) {
            B1Array extras = namedExtras;
            namedExtras = null;
            pending = B1Thrown.released(ctx, extras, pending);
        }
        return pending;
    }

    private void clearValues() {
        int n = count;
        count = 0;
        v0 = null;
        v1 = null;
        v2 = null;
        v3 = null;
        if (n > 4) java.util.Arrays.fill(overflow, 0, n - 4, null);
    }

    private Throwable releaseValues(B1RequestContext ctx, Throwable pending) {
        int n = count;
        if (n == 0) return pending;
        count = 0;
        Object a0 = v0; v0 = null;
        Object a1 = v1; v1 = null;
        Object a2 = v2; v2 = null;
        Object a3 = v3; v3 = null;
        if (a0 != B1Callable.OMITTED) pending = B1Thrown.released(ctx, a0, pending);
        if (n > 1 && a1 != B1Callable.OMITTED) pending = B1Thrown.released(ctx, a1, pending);
        if (n > 2 && a2 != B1Callable.OMITTED) pending = B1Thrown.released(ctx, a2, pending);
        if (n > 3 && a3 != B1Callable.OMITTED) pending = B1Thrown.released(ctx, a3, pending);
        if (n > 4) pending = releaseOverflow(ctx, n - 4, pending);
        return pending;
    }

    private Throwable releaseOverflow(B1RequestContext ctx, int ovCount, Throwable pending) {
        Object[] ov = overflow;
        for (int i = 0; i < ovCount; i++) {
            Object v = ov[i];
            ov[i] = null;
            if (v != B1Callable.OMITTED) pending = B1Thrown.released(ctx, v, pending);
        }
        return pending;
    }

    private void clearAndRecycle(B1RequestContext ctx) {
        if (poolMode == 0) return;
        poolMode = 0;
        callee = null;
        preparedName = null;
        preparedSlot = Integer.MIN_VALUE;
        namedExtras = null;
        hasHoles = false;
        if (overflow != null && overflow.length > MAX_POOLED_OVERFLOW) overflow = null;
        ctx.recycleArgCollector(this);
    }
}
