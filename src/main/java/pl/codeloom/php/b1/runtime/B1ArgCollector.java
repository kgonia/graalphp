package pl.codeloom.php.b1.runtime;

import java.util.ArrayList;

/**
 * Collects arguments for a call containing argument unpacking ({@code ...$args}): positional arguments,
 * unpacked arrays (positional and string-keyed named arguments) and unpacked Traversables, with exact
 * D17 reference counting on both normal completion and exceptional unwind.
 */
public final class B1ArgCollector extends B1Counted {
    private final B1Callable callee;
    private final boolean construct;
    private final ArrayList<Object> values = new ArrayList<>();
    private B1Array namedExtras;
    private int preparedSlot = Integer.MIN_VALUE;
    private B1Bytes preparedName;
    private boolean released;

    public B1ArgCollector(B1Callable callee, boolean construct) {
        this.callee = callee;
        this.construct = construct;
    }

    public boolean hasByRef() {
        return callee != null && callee.hasByRef;
    }

    public boolean nextByRef() {
        return callee != null && callee.byRef(values.size());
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
        values.add(ref);
    }

    public void addValue(B1RequestContext ctx, Object val) {
        B1Object.retain(val);
        values.add(val);
    }

    public void addValueChecked(B1RequestContext ctx, Object val) {
        addValueChecked(ctx, val, true);
    }

    public void addValueChecked(B1RequestContext ctx, Object val, boolean callResult) {
        int slot = values.size();
        if (callee != null && callee.byRef(slot) && !(callee instanceof B1Builtin b && b.preferRef)) {
            if (!callResult) {
                throw ctx.error("Error", callee.display + "(): Argument #" + (slot + 1)
                        + callee.paramLabel(slot) + " could not be passed by reference");
            }
            ctx.diagnostic("Notice", "Only variables should be passed by reference");
        }
        B1Object.retain(val);
        values.add(val);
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
    void unpackSlice(B1RequestContext ctx, B1Array array, int start, int count) {
        boolean seenNamed = false;
        for (int i = 0; i < count; i++) {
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
                slot = values.size();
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
            unpackArray(ctx, array, false);
            return;
        }
        if (!(source instanceof B1Object obj) || !ctx.instanceOf(obj, "traversable")) {
            throw ctx.error("TypeError", "Only arrays and Traversables can be unpacked, " + ctx.typeName(source) + " given");
        }
        unpackTraversable(ctx, obj);
    }

    private boolean landsOnRef(B1Array array) {
        int pos = values.size();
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
                    if (i < values.size()) {
                        if (values.get(i) != B1Callable.OMITTED) {
                            throw ctx.error("Error", "Named parameter $" + name + " overwrites previous argument");
                        }
                        return i;
                    }
                    while (values.size() <= i) values.add(B1Callable.OMITTED);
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
                slot = values.size();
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
                    slot = values.size();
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
        if (slot == values.size()) values.add(elem);
        else values.set(slot, elem);
    }

    public Object invoke(B1RequestContext ctx, B1Object receiver, Object dynamic, B1Frame callerFrame,
                         boolean discardReturn, boolean isStatic, String staticClass, B1Object self) {
        if (callee == null) {
            release(ctx);
            return null;
        }
        if (discardReturn && callerFrame != null) callerFrame.discardCallResult(callee);
        if (isStatic) {
            if (staticClass != null) ctx.prepareStatic(callee, staticClass, receiver, self);
            else ctx.prepareDynamicStatic(callee, dynamic, receiver);
        }
        if (dynamic instanceof B1Closure closure && callerFrame != null) {
            callerFrame.nextClosure = closure;
        }
        if (namedExtras != null) {
            if (callee instanceof B1Builtin b && !b.acceptsNamedExtras) {
                ctx.returnRef = false;
                Throwable err = values.size() < b.required || values.size() > b.max
                        ? b.arityError(ctx, values.size())
                        : ctx.error("ArgumentCountError", b.name + "() does not accept unknown named parameters");
                err = releaseInternal(ctx, err);
                B1Thrown.propagate(err);
            }
            ctx.nextNamedExtras = namedExtras;
            namedExtras = null;
        }
        int n = values.size();
        boolean hasHoles = false;
        for (int i = 0; i < n; i++) {
            if (values.get(i) == B1Callable.OMITTED) { hasHoles = true; break; }
        }
        boolean canMove = callee.consumes(ctx) && !callee.isMagicCall();
        if (canMove) ctx.moved = callee;
        Object result = null;
        Throwable pending = null;
        try {
            if (hasHoles || n > 3) {
                result = callee.invoke(ctx, receiver, values.toArray());
            } else {
                result = switch (n) {
                    case 0 -> callee.invoke0(ctx, receiver);
                    case 1 -> callee.invoke1(ctx, receiver, values.get(0));
                    case 2 -> callee.invoke2(ctx, receiver, values.get(0), values.get(1));
                    default -> callee.invoke3(ctx, receiver, values.get(0), values.get(1), values.get(2));
                };
            }
        } catch (Throwable ex) {
            ctx.returnRef = false;
            pending = ex;
        }
        if (ctx.nextNamedExtras != null) {
            B1Array leftover = ctx.nextNamedExtras;
            ctx.nextNamedExtras = null;
            pending = B1Thrown.released(ctx, leftover, pending);
        }
        if (canMove) {
            if (B1Callable.same(ctx.moved, callee)) {
                ctx.moved = null;
                pending = releaseValues(ctx, pending);
            } else {
                values.clear();
            }
        } else {
            pending = releaseValues(ctx, pending);
        }
        released = true;
        if (pending != null) {
            pending = B1Thrown.released(ctx, result, pending);
            B1Thrown.propagate(pending);
        }
        return result;
    }

    public void unwind(B1RequestContext ctx, Throwable pending) {
        Throwable err = releaseInternal(ctx, pending);
        if (err != pending) B1Thrown.propagate(err);
    }

    void release(B1RequestContext ctx) {
        B1Thrown.propagate(releaseInternal(ctx, null));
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

    private Throwable releaseValues(B1RequestContext ctx, Throwable pending) {
        for (int i = 0; i < values.size(); i++) {
            Object v = values.get(i);
            if (v != B1Callable.OMITTED) pending = B1Thrown.released(ctx, v, pending);
        }
        values.clear();
        return pending;
    }
}
