package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.SortCore;

import java.util.Comparator;

/** {@code ArrayObject}, {@code ArrayIterator} and {@code RecursiveArrayIterator}. */
final class B1SplArrays {
    static final int AO_CONSTRUCT = 1, AO_APPEND = 2, AO_COUNT = 3, AO_EXCHANGE = 4, AO_COPY = 5, AO_FLAGS = 6,
            AO_SET_FLAGS = 7, AO_ITER = 8, AO_ITER_CLASS = 9, AO_SET_ITER_CLASS = 10, AO_ASORT = 11, AO_KSORT = 12,
            AO_UASORT = 13, AO_UKSORT = 14, AO_NATSORT = 15, AO_NATCASE = 16, AO_EXISTS = 17, AO_GET = 18, AO_SET = 19,
            AO_UNSET = 20;
    static final int AI_CURRENT = 21, AI_KEY = 22, AI_NEXT = 23, AI_REWIND = 24, AI_VALID = 25, AI_SEEK = 26;
    static final int RAI_HAS = 27, RAI_CHILDREN = 28;

    private B1SplArrays() {
    }

    static Object exec(B1RequestContext ctx, Object self, int id, int n, Object a, Object b, Object c) {
        switch (id) {
            case AO_CONSTRUCT: return construct(ctx, self, n, a, b, c);
            case AO_APPEND: return append(ctx, self, a);
            case AO_COUNT: return count(ctx, self);
            case AO_EXCHANGE: return exchange(ctx, self, a);
            case AO_COPY: return copyOf(ctx, self);
            case AO_FLAGS: return Long.valueOf(need(ctx, self).flags);
            case AO_SET_FLAGS: need(ctx, self).flags = (int) B1Spl.lng(ctx, a, 0); return null;
            case AO_ITER: return iterator(ctx, self);
            case AO_ITER_CLASS: return B1Bytes.ofUtf8(need(ctx, self).iteratorClass);
            case AO_SET_ITER_CLASS: return setIteratorClass(ctx, self, a);
            case AO_ASORT: return sort(ctx, self, false, false, false, a, null);
            case AO_KSORT: return sort(ctx, self, true, false, false, a, null);
            case AO_UASORT: return sort(ctx, self, false, false, false, null, a);
            case AO_UKSORT: return sort(ctx, self, true, false, false, null, a);
            case AO_NATSORT: return sort(ctx, self, false, true, false, null, null);
            case AO_NATCASE: return sort(ctx, self, false, true, true, null, null);
            case AO_EXISTS: return exists(ctx, self, a);
            case AO_GET: return get(ctx, self, a);
            case AO_SET: return set(ctx, self, a, b);
            case AO_UNSET: unset(ctx, self, a); return null;
            case AI_CURRENT: return current(ctx, self);
            case AI_KEY: return key(ctx, self);
            case AI_NEXT: needIter(ctx, self).index++; return null;
            case AI_REWIND: needIter(ctx, self).index = 0; return null;
            case AI_VALID: return Boolean.valueOf(valid(ctx, self));
            case AI_SEEK: return seek(ctx, self, a);
            case RAI_HAS: return Boolean.valueOf(hasChildren(ctx, self));
            case RAI_CHILDREN: return children(ctx, self);
            default: throw new IllegalStateException("spl array " + id);
        }
    }

    /** A private copy of a PHP array (construct separates; later writes hit this storage directly). */
    static B1Array copyArray(B1RequestContext ctx, B1Array array) {
        array.retain();
        B1Array copy = array.writable();
        array.release(ctx);
        return copy;
    }

    private static Object construct(B1RequestContext ctx, Object self, int n, Object array, Object flags, Object iterClass) {
        B1SplArrayState st = new B1SplArrayState(ctx);
        boolean flagsGiven = flags != B1Callable.OMITTED && n >= 2;
        int flag = flagsGiven ? (int) B1Spl.lng(ctx, flags, 0) : 0;
        if (array == B1Callable.OMITTED || n == 0 || array == null) {
            st.storage = new B1Array(0);
        } else if (array instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState other && other.storage != null) {
            // ArrayIterator/ArrayObject constructed from each other share the handler array.
            other.storage.retain();
            st.storage = other.storage;
            if (!flagsGiven) flag = other.flags;
            if (iterClass == B1Callable.OMITTED || n < 3) st.iteratorClass = other.iteratorClass;
        } else if (array instanceof B1Array src) {
            st.storage = copyArray(ctx, src);
        } else if (array instanceof B1Object obj) {
            st.storage = obj.publicProperties(ctx);
        } else {
            throw ctx.error("TypeError", B1Spl.who(self) + "::__construct(): Argument #1 ($array) must be of type array|object, "
                    + ctx.typeName(array) + " given");
        }
        st.flags = flag;
        if (iterClass != B1Callable.OMITTED && n >= 3) {
            st.iteratorClass = checkIteratorClass(ctx, self, iterClass);
        }
        ((B1InternalObject) self).setInternal(st);
        return null;
    }

    private static B1SplArrayState need(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState st && st.storage != null) return st;
        throw ctx.error("Error", "The " + B1Spl.who(self) + " object has not been initialized");
    }

    /** ArrayIterator methods require the cursor; ArrayObject uses the same storage. */
    private static B1SplArrayState needIter(B1RequestContext ctx, Object self) {
        return need(ctx, self);
    }

    private static Object append(B1RequestContext ctx, Object self, Object value) {
        need(ctx, self).storage.append(ctx, value);
        return null;
    }

    private static Object count(B1RequestContext ctx, Object self) {
        return Long.valueOf(need(ctx, self).storage.size());
    }

    private static Object exchange(B1RequestContext ctx, Object self, Object array) {
        B1SplArrayState st = need(ctx, self);
        B1Array next = adopt(ctx, self, array);
        B1Array old = st.storage;
        st.storage = next;
        st.index = 0;
        return old;
    }

    private static B1Array adopt(B1RequestContext ctx, Object self, Object array) {
        if (array instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState other && other.storage != null) {
            return copyArray(ctx, other.storage);
        }
        if (array instanceof B1Array src) return copyArray(ctx, src);
        if (array instanceof B1Object obj) return obj.publicProperties(ctx);
        throw ctx.error("TypeError", B1Spl.who(self) + "::exchangeArray(): Argument #1 ($array) must be of type object|array, "
                + ctx.typeName(array) + " given");
    }

    private static Object copyOf(B1RequestContext ctx, Object self) {
        return copyArray(ctx, need(ctx, self).storage);
    }

    private static Object iterator(B1RequestContext ctx, Object self) {
        B1SplArrayState st = need(ctx, self);
        B1RequestContext.ClassDef def = ctx.classRuntime.lookup(st.iteratorClass, true);
        if (def == null || !def.isA("arrayiterator")) {
            throw ctx.error("TypeError", "ArrayObject::getIterator(): " + st.iteratorClass
                    + " is not an Iterator or extends ArrayIterator");
        }
        B1Object it = ctx.allocate(def.lower(), def.name());
        try {
            // Passing the ArrayObject makes the new iterator share this storage.
            B1Object.release(ctx, it.method(ctx, "__construct").invoke2(ctx, it, self, Long.valueOf(st.flags)));
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, it, ex));
        }
        return it;
    }

    private static Object setIteratorClass(B1RequestContext ctx, Object self, Object name) {
        need(ctx, self).iteratorClass = checkIteratorClass(ctx, self, name);
        return null;
    }

    private static String checkIteratorClass(B1RequestContext ctx, Object self, Object name) {
        String text = B1Spl.str(ctx, name);
        B1RequestContext.ClassDef def = ctx.classRuntime.lookup(text, true);
        if (def == null || !def.isA("arrayiterator")) {
            throw ctx.error("TypeError", B1Spl.who(self) + "::setIteratorClass(): Argument #1 ($iteratorClass) must be a class name derived from ArrayIterator, "
                    + text + " given");
        }
        return def.name();
    }

    private static Object sort(B1RequestContext ctx, Object self, boolean byKey, boolean natural, boolean fold,
            Object flags, Object callback) {
        B1Array array = need(ctx, self).storage;
        if (array.size() > 1) {
            Comparator<SortCore.Entry> compare = compare(ctx, byKey, natural, fold, flags, callback);
            SortCore.Entry[] entries = new SortCore.Entry[array.size()];
            for (int i = 0; i < entries.length; i++) entries[i] = new SortCore.Entry(array.keyAt(i), array.rawAt(i), i);
            SortCore.zendSort(entries, 0, entries.length, SortCore.stable(compare));
            int[] order = new int[entries.length];
            for (int i = 0; i < order.length; i++) order[i] = entries[i].order();
            array.reorder(order, false);
        }
        return Boolean.TRUE;
    }

    private static Comparator<SortCore.Entry> compare(B1RequestContext ctx, boolean byKey, boolean natural, boolean fold,
            Object flags, Object callback) {
        if (callback != null) {
            return (x, y) -> userOrder(ctx, callback, byKey ? x.key() : x.value(), byKey ? y.key() : y.value());
        }
        if (natural) return SortCore.dataCompare(ctx.coreHost(), 6L | (fold ? 8L : 0L));
        long flag = B1Spl.lng(ctx, flags == null ? B1Callable.OMITTED : flags, 0);
        return byKey ? SortCore.keyCompare(ctx.coreHost(), flag) : SortCore.dataCompare(ctx.coreHost(), flag);
    }

    private static int userOrder(B1RequestContext ctx, Object callback, Object x, Object y) {
        Object result = ctx.callInternal(callback, new Object[] {x, y});
        int order;
        try {
            order = (int) ctx.castLongPrimitive(result);
        } finally {
            B1Object.release(ctx, result);
        }
        return order < 0 ? -1 : order > 0 ? 1 : 0;
    }

    private static Object exists(B1RequestContext ctx, Object self, Object key) {
        B1Array array = need(ctx, self).storage;
        Object canon = ctx.arrayKey(key);
        if (canon instanceof Long n) {
            Object v = array.getOrMissing(n);
            return Boolean.valueOf(v != B1Array.MISSING && v != null);
        }
        Object v = array.getOrMissing(canon);
        return Boolean.valueOf(v != B1Array.MISSING && v != null);
    }

    private static Object get(B1RequestContext ctx, Object self, Object key) {
        return B1Object.retain(need(ctx, self).storage.dim(ctx, key, false));
    }

    private static Object set(B1RequestContext ctx, Object self, Object key, Object value) {
        B1SplArrayState st = need(ctx, self);
        if (key == null) st.storage.append(ctx, value);
        else st.storage.put(ctx, key, value);
        return null;
    }

    private static void unset(B1RequestContext ctx, Object self, Object key) {
        B1SplArrayState st = need(ctx, self);
        B1Array array = st.storage;
        Object canon = ctx.arrayKey(key);
        int pos = -1;
        for (int i = 0; i < array.size(); i++) {
            if (canon.equals(array.keyAt(i))) {
                pos = i;
                break;
            }
        }
        if (pos < 0) return;
        array.remove(ctx, canon);
        // Compacting the removed slot: an earlier hole pulls the cursor back; the current slot stays so the
        // following next() skips the element that slid into it, as zend_hash_iterators_update does.
        if (pos < st.index) st.index--;
    }

    private static boolean valid(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        return st.index >= 0 && st.index < st.storage.size();
    }

    private static Object current(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        if (st.index < 0 || st.index >= st.storage.size()) return null;
        return B1Object.retain(st.storage.valueAt(st.index));
    }

    private static Object key(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        if (st.index < 0 || st.index >= st.storage.size()) return null;
        return st.storage.keyAt(st.index);
    }

    private static Object seek(B1RequestContext ctx, Object self, Object offset) {
        B1SplArrayState st = needIter(ctx, self);
        long at = B1Spl.lng(ctx, offset, 0);
        if (at < 0 || at >= st.storage.size()) {
            throw ctx.error("OutOfBoundsException", "Seek position " + at + " is out of range");
        }
        st.index = (int) at;
        return null;
    }

    private static boolean hasChildren(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        if (st.index < 0 || st.index >= st.storage.size()) return false;
        Object cur = st.storage.valueAt(st.index);
        if (cur instanceof B1Ref ref) cur = ref.get();
        if (cur instanceof B1Array) return true;
        if ((st.flags & B1SplArrayState.CHILD_ARRAYS_ONLY) != 0) return false;
        return cur instanceof B1Object || cur instanceof B1Closure;
    }

    private static Object children(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        Object cur = st.index >= 0 && st.index < st.storage.size() ? st.storage.valueAt(st.index) : null;
        if (cur instanceof B1Ref ref) cur = ref.get();
        B1Object obj = (B1Object) self;
        B1Object child = ctx.allocate(obj.type, obj.definition().name());
        try {
            B1Object.release(ctx, child.method(ctx, "__construct").invoke2(ctx, child, cur, Long.valueOf(st.flags)));
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, child, ex));
        }
        return child;
    }
}
