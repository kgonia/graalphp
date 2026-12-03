package pl.codeloom.php.b1.runtime;

/** Direct entry points for global builtins called by name. PHP forbids redeclaring a builtin, so a direct call
 * site can bind to its implementation statically. Each method keeps the builtin's observable behaviour: the common
 * case runs inline, every other case (diagnostics, coercions, errors) goes through the registered builtin. */
public final class B1Builtins {
    private B1Builtins() {}

    // The direct operands are borrowed from the caller's variables. Off the fast path a builtin can run PHP code
    // (__toString, a destructor through a coercion) which may drop those variables: the call counts its operands,
    // as the arguments of a call frame would be.
    private static Object slow(B1RequestContext ctx, String name, Object a) {
        B1Object.retain(a);
        Object result = null;
        Throwable pending = null;
        try { result = B1RequestContext.function(ctx, name).invoke1(ctx, null, a); }
        catch (Throwable ex) { pending = ex; }
        return settled(ctx, result, B1Thrown.released(ctx, a, pending));
    }
    private static Object slow(B1RequestContext ctx, String name, Object a, Object b) {
        B1Object.retain(a);
        B1Object.retain(b);
        Object result = null;
        Throwable pending = null;
        try { result = B1RequestContext.function(ctx, name).invoke2(ctx, null, a, b); }
        catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(ctx, a, pending);
        return settled(ctx, result, B1Thrown.released(ctx, b, pending));
    }
    /** The call's result, or, when the call or an operand's destructor threw, the chained throw (the counted
     * result is released first). */
    private static Object settled(B1RequestContext ctx, Object result, Throwable pending) {
        if (pending == null) return result;
        B1Thrown.propagate(B1Thrown.released(ctx, result, pending));
        throw new AssertionError(pending);
    }

    public static boolean isString(Object a) { return a instanceof B1Bytes || a instanceof String; }
    public static boolean isObject(Object a) { return a instanceof B1Object || a instanceof B1Closure; }
    public static Object is_array(B1RequestContext ctx, Object a) { return a instanceof B1Array ? Boolean.TRUE : Boolean.FALSE; }
    public static Object is_string(B1RequestContext ctx, Object a) { return a instanceof B1Bytes || a instanceof String ? Boolean.TRUE : Boolean.FALSE; }
    public static Object is_int(B1RequestContext ctx, Object a) { return a instanceof Long ? Boolean.TRUE : Boolean.FALSE; }
    public static Object is_null(B1RequestContext ctx, Object a) { return a == null ? Boolean.TRUE : Boolean.FALSE; }
    public static Object is_object(B1RequestContext ctx, Object a) {
        return a instanceof B1Object || a instanceof B1Closure ? Boolean.TRUE : Boolean.FALSE;
    }
    public static Object count(B1RequestContext ctx, Object a) {
        if (a instanceof B1Array array) return (long)array.size();
        return slow(ctx, "count", a);
    }
    public static long countLong(B1RequestContext ctx, Object a) {
        if (a instanceof B1Array array) return array.size();
        return ((Long) slow(ctx, "count", a)).longValue();
    }
    public static Object sizeof(B1RequestContext ctx, Object a) {
        if (a instanceof B1Array array) return (long)array.size();
        return slow(ctx, "sizeof", a);
    }
    public static long sizeofLong(B1RequestContext ctx, Object a) {
        if (a instanceof B1Array array) return array.size();
        return ((Long) slow(ctx, "sizeof", a)).longValue();
    }
    public static Object strlen(B1RequestContext ctx, Object a) {
        if (a instanceof B1Bytes text) return (long)text.length();
        return slow(ctx, "strlen", a);
    }
    public static long strlenLong(B1RequestContext ctx, Object a) {
        if (a instanceof B1Bytes text) return text.length();
        return ((Long) slow(ctx, "strlen", a)).longValue();
    }
    public static Object array_key_exists(B1RequestContext ctx, Object key, Object array) {
        if (array instanceof B1Array a) {
            if (key instanceof B1Bytes b) return a.hasBytes(ctx, b) ? Boolean.TRUE : Boolean.FALSE;
            if (key instanceof Long n) return a.contains(n.longValue()) ? Boolean.TRUE : Boolean.FALSE;
        }
        return slow(ctx, "array_key_exists", key, array);
    }
    public static boolean arrayKeyExistsBool(B1RequestContext ctx, Object key, Object array) {
        if (array instanceof B1Array a) {
            if (key instanceof B1Bytes b) return a.hasBytes(ctx, b);
            if (key instanceof Long n) return a.contains(n.longValue());
        }
        return Boolean.TRUE.equals(slow(ctx, "array_key_exists", key, array));
    }
    public static boolean arrayKeyExistsLong(B1RequestContext ctx, long key, Object array) {
        if (array instanceof B1Array a) return a.contains(key);
        return Boolean.TRUE.equals(slow(ctx, "array_key_exists", Long.valueOf(key), array));
    }
    public static Object trim(B1RequestContext ctx, Object a) {
        if (a instanceof B1Bytes text) return text.trim();
        return slow(ctx, "trim", a);
    }
    public static Object ucfirst(B1RequestContext ctx, Object a) {
        if (a instanceof B1Bytes text) return text.ucfirst();
        return slow(ctx, "ucfirst", a);
    }
    public static Object str_replace(B1RequestContext ctx, Object search, Object replace, Object subject) {
        if (search instanceof B1Bytes s && replace instanceof B1Bytes r && subject instanceof B1Bytes text && s.length() > 0)
            return text.replace(s.raw(), r.raw());
        // the builtin holds its arguments and lets a converted object go (php-src's frameless call keeps only the
        // caller's variable): a later __toString that clears that variable destructs the object there
        return B1RequestContext.function(ctx, "str_replace").invoke(ctx, null, new Object[]{search, replace, subject});
    }
    /** current() and key() read the array by value; the result is a counted copy. */
    public static Object current(B1RequestContext ctx, Object a) {
        if (a instanceof B1Array array) return B1Object.retain(array.current());
        return slow(ctx, "current", a);
    }
    public static Object key(B1RequestContext ctx, Object a) {
        if (a instanceof B1Array array) return array.currentKey();
        return slow(ctx, "key", a);
    }
    /** next(), reset(), array_pop() and array_unshift() take the array by reference. */
    public static Object next(B1RequestContext ctx, Object place) {
        if (place instanceof B1Ref ref && ref.get() instanceof B1Array) return B1Object.retain(ref.writable(ctx).advance());
        return slow(ctx, "next", place);
    }
    public static Object reset(B1RequestContext ctx, Object place) {
        if (place instanceof B1Ref ref && ref.get() instanceof B1Array) return B1Object.retain(ref.writable(ctx).rewind());
        return slow(ctx, "reset", place);
    }
    public static Object array_pop(B1RequestContext ctx, Object place) {
        if (place instanceof B1Ref ref && ref.get() instanceof B1Array) return ref.writable(ctx).pop(ctx);
        return slow(ctx, "array_pop", place);
    }
    public static Object array_unshift(B1RequestContext ctx, Object place, Object value) {
        // The value is passed by value: counted before the array is separated, so array_unshift($a, $a) (or a
        // reference to $a) separates instead of prepending the array to itself.
        if (place instanceof B1Ref ref && ref.get() instanceof B1Array) {
            B1Object.retain(value);
            try { return ref.writable(ctx).unshift(ctx, value); }
            finally { B1Object.release(ctx, value); }
        }
        return slow(ctx, "array_unshift", place, value);
    }
    /** Prepares a fast CV for array_unshift($cv, $val) without boxing a plain B1Array into a B1Ref. */
    public static Object unshiftPrepare(B1RequestContext ctx, Object cv, Object value) {
        if (cv instanceof B1Array a) {
            if (a.unique() && a != value) return a;
            if (a == B1Array.EMPTY_FROZEN) return ctx.borrowSmallArray();
            if (a == value) a.retain();
            B1Array copy = a.writable();
            a.release(ctx);
            return copy;
        }
        if (cv instanceof B1Ref ref) return ref;
        slow(ctx, "array_unshift", cv == B1Frame.UNDEF ? null : cv, value);
        throw new AssertionError();
    }
    public static Object unshiftFinish(B1RequestContext ctx, Object target, Object value, boolean self) {
        if (target instanceof B1Array a) {
            long size = a.unshift(ctx, value);
            if (self) B1Object.release(ctx, value);
            return size;
        }
        return array_unshift(ctx, target, value);
    }
    /** Prepares a fast CV for array_pop($cv) without boxing a plain B1Array into a B1Ref. */
    public static Object popPrepare(B1RequestContext ctx, Object cv) {
        if (cv instanceof B1Array a) {
            if (a.unique()) return a;
            B1Array copy = a.writable();
            a.release(ctx);
            return copy;
        }
        if (cv instanceof B1Ref ref) return ref;
        slow(ctx, "array_pop", cv == B1Frame.UNDEF ? null : cv);
        throw new AssertionError();
    }
    public static Object popFinish(B1RequestContext ctx, Object target) {
        if (target instanceof B1Array a) return a.pop(ctx);
        return array_pop(ctx, target);
    }
    public static Object get_object_vars(B1RequestContext ctx, Object a) {
        if (a instanceof B1Object obj) return obj.publicProperties(ctx);
        return slow(ctx, "get_object_vars", a);
    }
    public static Object sqrt(B1RequestContext ctx, Object a) {
        if (a instanceof Double d) return Math.sqrt(d);
        if (a instanceof Long l) return Math.sqrt((double) l);
        return slow(ctx, "sqrt", a);
    }
    /** next($place[$key]) without turning the element slot into a persistent B1Ref. */
    public static Object nextDim(B1RequestContext ctx, B1Ref container, Object key) {
        Object base = container.get();
        if (base instanceof B1Array a && a.unique()) {
            Object canonical = key instanceof Long ? key : key instanceof B1Bytes b ? b.arrayKey() : ctx.arrayKey(key);
            int pos = a.positionOf(canonical);
            if (pos >= 0) {
                Object raw = a.rawAt(pos);
                if (raw instanceof B1Array inner) {
                    if (inner.unique()) return B1Object.retain(inner.advance());
                    B1Array w = inner.advanceCopy();
                    a.replaceSlot(ctx, pos, w);
                    return B1Object.retain(w.current());
                }
            }
        }
        return next(ctx, container.child(ctx, key, false));
    }
    /** next($this->prop[$key]) without boxing $this->prop or its element into a persistent B1Ref. */
    public static Object nextPropertyDim(B1RequestContext ctx, B1Object recv, String name, int symbol, Object key) {
        Object base = recv.readAt(ctx, name, symbol);
        if (base instanceof B1Array a && a.unique()) {
            Object canonical = key instanceof Long ? key : key instanceof B1Bytes b ? b.arrayKey() : ctx.arrayKey(key);
            int pos = a.positionOf(canonical);
            if (pos >= 0) {
                Object raw = a.rawAt(pos);
                if (raw instanceof B1Array inner) {
                    if (inner.unique()) return B1Object.retain(inner.advance());
                    B1Array w = inner.advanceCopy();
                    a.replaceSlot(ctx, pos, w);
                    return B1Object.retain(w.current());
                }
            }
        }
        return nextDim(ctx, recv.propertyAt(ctx, name, symbol), key);
    }
    /** Non-volatile direct-slot version of next($this->prop[$key]) inside the declaring class (lean fast path). */
    public static Object nextPropertyDimSlot(B1RequestContext ctx, B1Object recv, String name, String owner, int slot, Object key) {
        if (recv.peekThisSlot(name, owner, slot) instanceof B1Array a && a.unique() && key instanceof Long n) {
            long k = n.longValue();
            if (a.packed() && k >= 0 && k < a.size() && a.rawAt((int) k) instanceof B1Array inner) {
                Object next;
                if (inner.unique()) next = inner.advance();
                else {
                    B1Array w = inner.advanceCopy();
                    a.replacePackedSlot(ctx, (int) k, w);
                    next = w.current();
                }
                return next == Boolean.FALSE ? Boolean.FALSE : B1Object.retain(next);
            }
        }
        return nextPropertyDimSlotSlow(ctx, recv, name, owner, slot, key);
    }
    private static Object nextPropertyDimSlotSlow(B1RequestContext ctx, B1Object recv, String name, String owner, int slot, Object key) {
        Object base = recv.peekThisSlot(name, owner, slot);
        if (base instanceof B1Array a && a.unique()) {
            int pos = key instanceof Long n ? a.positionLong(n.longValue())
                    : a.positionOf(key instanceof B1Bytes b ? b.arrayKey() : ctx.arrayKey(key));
            if (pos >= 0 && a.rawAt(pos) instanceof B1Array inner) {
                if (inner.unique()) return B1Object.retain(inner.advance());
                B1Array w = inner.advanceCopy();
                a.replaceSlot(ctx, pos, w);
                return B1Object.retain(w.current());
            }
        }
        return nextDim(ctx, recv.property(ctx, name), key);
    }
    /** Unboxed-long-key version of nextPropertyDimSlot: avoids Long boxing and canonical arrayKey() dispatch. */
    public static Object nextPropertyDimSlotLong(B1RequestContext ctx, B1Object recv, String name, String owner, int slot, long key) {
        Object base = recv.peekThisSlot(name, owner, slot);
        if (base instanceof B1Array a && a.unique()) {
            int pos = a.packed() ? (key >= 0 && key < a.size() ? (int) key : -1) : a.positionOf(B1Frame.boxLong(key));
            if (pos >= 0) {
                Object raw = a.rawAt(pos);
                if (raw instanceof B1Array inner) {
                    if (inner.unique()) return B1Object.retain(inner.advance());
                    B1Array w = inner.advanceCopy();
                    a.replaceSlot(ctx, pos, w);
                    return B1Object.retain(w.current());
                }
            }
        }
        return nextDim(ctx, recv.property(ctx, name), B1Frame.boxLong(key));
    }
}
