package pl.codeloom.php.b1.runtime;

import java.lang.invoke.MethodHandles;

/**
 * Data-only ConstantDynamic write-once polymorphic inline cache for statically named property accesses
 * ($obj->p, $this->p). Unifies all declared-property fast paths across classes with parents, traits, and
 * protected/private visibility while preserving the invariant that any slot &lt; 0 (hooked, asymmetric-visibility,
 * virtual, dynamic, magic, internal, or PDORow properties) always falls through to the slow path. Entries are never
 * overwritten, preventing cross-core cache-line bouncing across concurrent workers and on megamorphic sites.
 */
public final class B1PropSite {
    /** Maximum overflow entries beyond e0/e1/e2 (16 total cached (ClassDef, scope) pairs per site). */
    private static final int MAX_EXTRA = 13;

    /**
     * Immutable cache entry. For public/ANY_SCOPE resolutions, {@code publicCls == cls} and {@code scope == null},
     * allowing {@link #slotOf} to verify class identity and public visibility with a single pointer compare.
     * For scoped resolutions, {@code publicCls == null} and {@code scope} is {@code null} (global scope) or the
     * interned folded class name.
     */
    private record Entry(B1RequestContext.ClassDef publicCls, B1RequestContext.ClassDef cls, String scope, int slot) {}

    private static final Entry EMPTY = new Entry(null, null, null, -1);

    private Entry e0 = EMPTY;
    private Entry e1 = EMPTY;
    private Entry e2 = EMPTY;
    private volatile Entry[] extra;
    private final String name;
    private final int symbol;

    private B1PropSite(String name, int symbol) {
        this.name = name;
        this.symbol = symbol;
    }

    public static B1PropSite bootstrap(MethodHandles.Lookup lookup, String siteKey, Class<?> type,
                                       String name, int symbol) {
        return new B1PropSite(name, symbol);
    }

    private int slotOf(B1RequestContext ctx, B1Object obj) {
        Entry a = e0;
        if (a.publicCls == obj.definition) return a.slot;
        return slotOfSlow(ctx, obj);
    }

    private int slotOfSlow(B1RequestContext ctx, B1Object obj) {
        Entry a = e0;
        if (a.cls == obj.definition && a.scope == ctx.scope()) return a.slot;
        return slotOfPoly(ctx, obj);
    }

    private int slotOfPoly(B1RequestContext ctx, B1Object obj) {
        B1RequestContext.ClassDef cls = obj.definition;
        Entry a = e0;
        if (matches(a, ctx, cls)) return a.slot;
        Entry b = e1;
        if (matches(b, ctx, cls)) return b.slot;
        Entry c = e2;
        if (matches(c, ctx, cls)) return c.slot;
        Entry[] ex = extra;
        if (ex != null) {
            for (int i = 0; i < ex.length; i++) {
                Entry e = ex[i];
                if (matches(e, ctx, cls)) return e.slot;
            }
        }
        return slotMiss(ctx, obj, cls);
    }

    private static boolean matches(Entry e, B1RequestContext ctx, B1RequestContext.ClassDef cls) {
        if (e.publicCls == cls) return true;
        if (e.cls != cls) return false;
        String scope = ctx.scope();
        String expected = e.scope;
        return scope == expected || (scope != null && scope.equals(expected));
    }

    private int slotMiss(B1RequestContext ctx, B1Object obj, B1RequestContext.ClassDef cls) {
        if (obj.getClass() != B1Object.class) {
            cache(cls, true, null, -1);
            return -1;
        }
        B1RequestContext.MethodSites layout = obj.layout;
        int i = layout.slotAt(name, symbol);
        if (i < 0) {
            cache(cls, true, null, -1);
            return -1;
        }
        int access = layout.access[i];
        if ((access & B1RequestContext.MethodSites.SPECIAL) != 0) {
            cache(cls, true, null, -1);
            return -1;
        }
        if (access == 1) {
            cache(cls, true, null, i);
            return i;
        }
        int resolved = obj.offset(ctx, name, true);
        int slot = (resolved < 0 || (layout.access[resolved] & B1RequestContext.MethodSites.SPECIAL) != 0) ? -1 : resolved;
        String scope = ctx.scope();
        if (scope == null || isClassOrAncestor(cls, scope)) {
            cache(cls, false, scope, slot);
        }
        return slot;
    }

    private void cache(B1RequestContext.ClassDef cls, boolean anyScope, String scope, int slot) {
        Entry[] ex = extra;
        if (ex != null && ex.length >= MAX_EXTRA) return;
        cacheLocked(cls, anyScope, scope, slot);
    }

    private synchronized void cacheLocked(B1RequestContext.ClassDef cls, boolean anyScope, String scope, int slot) {
        String expectedScope = anyScope ? null : (scope == null ? null : scope.intern());
        if (sameKey(e0, cls, anyScope, expectedScope)) return;
        if (e0 == EMPTY) { e0 = new Entry(anyScope ? cls : null, cls, expectedScope, slot); return; }
        if (sameKey(e1, cls, anyScope, expectedScope)) return;
        if (e1 == EMPTY) { e1 = new Entry(anyScope ? cls : null, cls, expectedScope, slot); return; }
        if (sameKey(e2, cls, anyScope, expectedScope)) return;
        if (e2 == EMPTY) { e2 = new Entry(anyScope ? cls : null, cls, expectedScope, slot); return; }
        Entry[] cur = extra;
        int len = cur == null ? 0 : cur.length;
        for (int i = 0; i < len; i++) {
            if (sameKey(cur[i], cls, anyScope, expectedScope)) return;
        }
        if (len >= MAX_EXTRA) return;
        Entry[] next = cur == null ? new Entry[1] : java.util.Arrays.copyOf(cur, len + 1);
        next[len] = new Entry(anyScope ? cls : null, cls, expectedScope, slot);
        extra = next;
    }

    private static boolean sameKey(Entry e, B1RequestContext.ClassDef cls, boolean anyScope, String expectedScope) {
        return e.cls == cls && (e.publicCls != null) == anyScope && e.scope == expectedScope;
    }

    private static boolean isClassOrAncestor(B1RequestContext.ClassDef cls, String scope) {
        for (B1RequestContext.ClassDef c = cls; c != null; c = c.parent()) {
            if (c.lower().equals(scope)) return true;
        }
        return false;
    }

    /** $recv->name (BP_VAR_R). */
    public Object read(B1RequestContext ctx, Object rawRecv) {
        if (rawRecv instanceof B1Object obj) {
            int slot = slotOf(ctx, obj);
            if (slot >= 0) {
                Object v = obj.slots[slot];
                if (!(v instanceof B1Ref)) { if (v != B1Object.UNINIT) return v; }
                else if (((B1Ref) v).defined()) return ((B1Ref) v).get();
            }
            return obj.readSlow(ctx, name, false);
        }
        return readNonObject(ctx, rawRecv);
    }

    /** Intermediate receiver read in a nested write ($x->a->b = v): auto-creates SimpleXML placeholders. */
    public Object readForWrite(B1RequestContext ctx, Object rawRecv) {
        if (rawRecv instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.readPropertyForWrite(ctx, in, name);
        }
        return read(ctx, rawRecv);
    }

    /** $recv->name ?? ... (BP_VAR_IS). */
    public Object quiet(B1RequestContext ctx, Object rawRecv) {
        if (rawRecv instanceof B1Object obj) {
            int slot = slotOf(ctx, obj);
            if (slot >= 0) {
                Object v = obj.slots[slot];
                if (!(v instanceof B1Ref)) { if (v != B1Object.UNINIT) return v; }
                else if (((B1Ref) v).defined()) return ((B1Ref) v).get();
            }
            return obj.readSlow(ctx, name, true);
        }
        return null;
    }

    /** isset($recv->name). */
    public boolean isset(B1RequestContext ctx, Object rawRecv) {
        if (!(rawRecv instanceof B1Object obj)) return false;
        int slot = slotOf(ctx, obj);
        if (slot >= 0) {
            Object v = obj.slots[slot];
            if (!(v instanceof B1Ref)) { if (v != B1Object.UNINIT) return v != null; }
            else if (((B1Ref) v).defined()) return ((B1Ref) v).get() != null;
        }
        return obj.hasProperty(ctx, name, false);
    }

    /** $recv->name = value (statement). */
    public void write(B1RequestContext ctx, Object rawRecv, Object value) {
        if (rawRecv instanceof B1Object obj) {
            int slot = slotOf(ctx, obj);
            if (slot >= 0) {
                Object old = obj.slots[slot];
                if (!(old instanceof B1Ref)) {
                    if (old != B1Object.UNINIT) {
                        obj.assignPlainSlot(ctx, slot, old, value);
                        return;
                    }
                } else if (((B1Ref) old).defined()) {
                    ((B1Ref) old).setProperty(ctx, value);
                    return;
                }
            }
            obj.writeSlow(ctx, name, null, value);
            return;
        }
        throw assignNonObject(ctx, rawRecv);
    }

    /** $recv->name = value (expression returning assigned/coerced value). */
    public Object writeValue(B1RequestContext ctx, Object rawRecv, Object value) {
        if (rawRecv instanceof B1Object obj) {
            int slot = slotOf(ctx, obj);
            if (slot >= 0) {
                Object old = obj.slots[slot];
                if (!(old instanceof B1Ref)) {
                    if (old != B1Object.UNINIT) return obj.assignPlainSlotValue(ctx, slot, old, value);
                } else if (((B1Ref) old).defined()) {
                    return ((B1Ref) old).setPropertyValue(ctx, value);
                }
            }
            return obj.writeSlowValue(ctx, name, null, value);
        }
        throw assignNonObject(ctx, rawRecv);
    }

    /** ++$recv->name / $recv->name++ / --$recv->name / $recv->name--. */
    public Object increment(B1RequestContext ctx, Object rawRecv, boolean up, boolean prefix) {
        if (rawRecv instanceof B1Object obj) {
            int slot = slotOf(ctx, obj);
            if (slot >= 0) {
                Object raw = obj.slots[slot];
                if (raw instanceof Long old) {
                    long x = old.longValue();
                    if (up ? x != Long.MAX_VALUE : x != Long.MIN_VALUE) {
                        Object next = up ? (x == 0L ? B1Frame.L1 : B1Frame.boxLong(x + 1L))
                                : (x == 1L ? B1Frame.L0 : B1Frame.boxLong(x - 1L));
                        obj.slots[slot] = next;
                        return prefix ? next : old;
                    }
                }
                if (raw instanceof B1Ref ref ? ref.defined() : raw != B1Object.UNINIT) {
                    return obj.boxSlot(slot).increment(ctx, up, prefix);
                }
            }
            return obj.incrementSlow(ctx, name, up, prefix);
        }
        throw ctx.error("Error", "Attempt to " + (up ? "increment" : "decrement") + " property \"" + name + "\" on " + ctx.typeName(rawRecv));
    }

    /** $recv->name as a place (FETCH_OBJ_W). */
    public B1Ref place(B1RequestContext ctx, Object rawRecv) {
        if (rawRecv instanceof B1Object obj) {
            int slot = slotOf(ctx, obj);
            if (slot >= 0) {
                Object v = obj.slots[slot];
                if (!(v instanceof B1Ref)) {
                    if (v != B1Object.UNINIT) return obj.boxSlot(slot);
                } else {
                    B1Ref ref = (B1Ref) v;
                    if (ref.defined() && !ref.readonly()) return ref;
                }
            }
            return obj.property(ctx, name);
        }
        throw modifyNonObject(ctx, rawRecv);
    }

    /** $this->prop[$key] = value or $this->prop[] = value without boxing the property slot into B1Ref. */
    public void writeDim(B1RequestContext ctx, B1Object obj, Object key, boolean append, Object value) {
        int slot = slotOf(ctx, obj);
        if (slot >= 0) {
            Object s = obj.slots[slot];
            if (!append && s instanceof B1Array a && a.unique() && key instanceof Long n) {
                a.put(ctx, n.longValue(), value);
                if (B1Object.counted(value)) obj.markCounted();
                return;
            }
            if (obj.plainDim(slot, s)) {
                Object next = B1Frame.writeDim(ctx, s, key, append, value);
                obj.slots[slot] = next;
                if (B1Object.counted(next)) obj.markCounted();
                return;
            }
        }
        obj.property(ctx, name).writeElement(ctx, key, append, value);
    }

    /** Unboxed-long-key version of writeDim ($this->prop[$i] = value). */
    public void writeDimLong(B1RequestContext ctx, B1Object obj, long key, Object value) {
        int slot = slotOf(ctx, obj);
        if (slot >= 0) {
            Object s = obj.slots[slot];
            if (s instanceof B1Array a && a.unique()) {
                a.put(ctx, key, value);
                if (B1Object.counted(value)) obj.markCounted();
                return;
            }
            if (obj.plainDim(slot, s)) {
                Object next = B1Frame.writeDim(ctx, s, B1Frame.boxLong(key), false, value);
                obj.slots[slot] = next;
                if (B1Object.counted(next)) obj.markCounted();
                return;
            }
        }
        obj.property(ctx, name).writeElement(ctx, B1Frame.boxLong(key), false, value);
    }

    /** Direct unset($this->prop[$key]) without boxing the property slot into B1Ref. */
    public void unsetDim(B1RequestContext ctx, B1Object obj, Object key) {
        int slot = slotOf(ctx, obj);
        if (slot >= 0 && obj.slots[slot] instanceof B1Array a) {
            if (a.unique()) {
                if (key instanceof Long n) { a.removeLong(ctx, n.longValue()); return; }
                a.removeCanonical(ctx, ctx.arrayKey(key));
                return;
            }
            Object canonical = ctx.arrayKey(key);
            if (!a.contains(canonical)) return;
            B1Array copy = a.writable();
            try { copy.removeCanonical(ctx, canonical); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, copy, ex)); throw ex; }
            obj.slots[slot] = copy;
            obj.markCounted();
            a.release(ctx);
            return;
        }
        B1Ref.unsetElementOf(obj.existingProperty(ctx, name), ctx, key);
    }

    /** Unboxed-long-key version of unsetDim ($this->prop[$i]). */
    public void unsetDimLong(B1RequestContext ctx, B1Object obj, long key) {
        int slot = slotOf(ctx, obj);
        if (slot >= 0 && obj.slots[slot] instanceof B1Array a) {
            if (a.unique()) { a.removeLong(ctx, key); return; }
            if (!a.contains(key)) return;
            B1Array copy = a.writable();
            try { copy.removeLong(ctx, key); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, copy, ex)); throw ex; }
            obj.slots[slot] = copy;
            obj.markCounted();
            a.release(ctx);
            return;
        }
        B1Ref.unsetElementOf(obj.existingProperty(ctx, name), ctx, B1Frame.boxLong(key));
    }

    /** next($this->prop[$key]) without boxing the property or element into B1Ref. */
    public Object nextDim(B1RequestContext ctx, B1Object obj, Object key) {
        int slot = slotOf(ctx, obj);
        if (slot >= 0) {
            Object raw = obj.slots[slot];
            if (raw instanceof B1Ref ref) raw = ref.defined() && !ref.readonly() ? ref.get() : null;
            if (raw instanceof B1Array a && a.unique()) {
                if (key instanceof Long n) {
                    long k = n.longValue();
                    if (a.packed() && k >= 0 && k < a.size() && a.rawAt((int) k) instanceof B1Array inner) {
                        return advanceInnerPacked(ctx, a, (int) k, inner);
                    }
                }
                if (key instanceof Long || key instanceof B1Bytes) {
                    int pos = key instanceof Long n ? a.positionLong(n.longValue())
                            : a.positionOf(((B1Bytes) key).arrayKey());
                    if (pos >= 0 && a.rawAt(pos) instanceof B1Array inner) {
                        return advanceInner(ctx, a, pos, inner);
                    }
                }
            }
        }
        return B1Builtins.nextDim(ctx, place(ctx, obj), key);
    }

    /** Unboxed-long-key version of nextDim ($this->prop[$i]). */
    public Object nextDimLong(B1RequestContext ctx, B1Object obj, long key) {
        int slot = slotOf(ctx, obj);
        if (slot >= 0) {
            Object raw = obj.slots[slot];
            if (raw instanceof B1Ref ref) raw = ref.defined() && !ref.readonly() ? ref.get() : null;
            if (raw instanceof B1Array a && a.unique()) {
                int pos = a.packed() ? (key >= 0 && key < a.size() ? (int) key : -1) : a.positionLong(key);
                if (pos >= 0 && a.rawAt(pos) instanceof B1Array inner) {
                    return advanceInner(ctx, a, pos, inner);
                }
            }
        }
        return B1Builtins.nextDim(ctx, place(ctx, obj), B1Frame.boxLong(key));
    }

    private static Object advanceInnerPacked(B1RequestContext ctx, B1Array a, int pos, B1Array inner) {
        Object next;
        if (inner.unique()) next = inner.advance();
        else {
            B1Array w = inner.advanceCopy();
            a.replacePackedSlot(ctx, pos, w);
            next = w.current();
        }
        return next == Boolean.FALSE ? Boolean.FALSE : B1Object.retain(next);
    }

    private static Object advanceInner(B1RequestContext ctx, B1Array a, int pos, B1Array inner) {
        if (inner.unique()) return B1Object.retain(inner.advance());
        B1Array w = inner.advanceCopy();
        a.replaceSlot(ctx, pos, w);
        return B1Object.retain(w.current());
    }

    private Object readNonObject(B1RequestContext ctx, Object rawRecv) {
        ctx.diagnostic("Warning", "Attempt to read property \"" + name + "\" on " + ctx.typeName(rawRecv));
        return null;
    }

    private B1Thrown assignNonObject(B1RequestContext ctx, Object rawRecv) {
        return ctx.error("Error", "Attempt to assign property \"" + name + "\" on " + ctx.typeName(rawRecv));
    }

    private B1Thrown modifyNonObject(B1RequestContext ctx, Object rawRecv) {
        return ctx.error("Error", "Attempt to modify property \"" + name + "\" on " + ctx.typeName(rawRecv));
    }
}
