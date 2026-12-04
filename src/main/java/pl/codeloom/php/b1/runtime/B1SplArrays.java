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
    static final int AO_DEBUG = 29, AO_SERIALIZE = 30, AO_UNSERIALIZE = 31;

    private B1SplArrays() {
    }

    static Object exec(B1RequestContext ctx, Object self, int id, int n, Object a, Object b, Object c) {
        switch (id) {
            case AO_CONSTRUCT: return construct(ctx, self, n, a, b, c);
            case AO_APPEND: return append(ctx, self, a);
            case AO_COUNT: return count(ctx, self);
            case AO_EXCHANGE: return exchange(ctx, self, a);
            case AO_COPY: return snapshotArray(ctx, need(ctx, self));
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
            case AO_DEBUG: return debugInfo(ctx, self);
            case AO_SERIALIZE: return serialize(ctx, self);
            case AO_UNSERIALIZE: return unserialize(ctx, self, a);
            default: throw new IllegalStateException("spl array " + id);
        }
    }

    /** A private writable copy of a PHP array. */
    static B1Array copyArray(B1RequestContext ctx, B1Array array) {
        array.retain();
        B1Array copy = array.writable();
        array.release(ctx);
        return copy;
    }

    /** Returns an owned writable copy of the current storage or object properties. */
    static B1Array snapshotArray(B1RequestContext ctx, B1SplArrayState st) {
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                return copyArray(ctx, props);
            } finally {
                props.release(ctx);
            }
        }
        return r.storage != null ? copyArray(ctx, r.storage) : new B1Array(0);
    }

    private static String declaringArrayClass(Object self) {
        return self instanceof B1Object obj && obj.definition().isA("arrayiterator") ? "ArrayIterator" : "ArrayObject";
    }

    private static Object construct(B1RequestContext ctx, Object self, int n, Object array, Object flags, Object iterClass) {
        String decl = declaringArrayClass(self);
        B1SplArrayState st = new B1SplArrayState(ctx);
        boolean flagsGiven = flags != B1Callable.OMITTED && n >= 2;
        int flag = flagsGiven ? (int) B1Spl.lng(ctx, flags, 0) : 0;
        if (array == B1Callable.OMITTED || n == 0) {
            st.storage = new B1Array(0);
        } else if (array instanceof B1Array src) {
            st.storage = copyArray(ctx, src);
        } else if (array instanceof B1Object obj) {
            ctx.diagnostic("Deprecated", decl + "::__construct(): Using an object as a backing array for " + decl
                    + " is deprecated, as it allows violating class constraints and invariants");
            if (obj instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState other && other.initialized()) {
                st.other = (B1InternalObject) B1Object.retain(in);
                if (!flagsGiven) flag = other.flags;
                if (iterClass == B1Callable.OMITTED || n < 3) st.iteratorClass = other.iteratorClass;
            } else {
                st.backingObject = (B1Object) B1Object.retain(obj);
            }
        } else {
            throw ctx.error("TypeError", decl + "::__construct(): Argument #1 ($array) must be of type array, "
                    + ctx.typeName(array) + " given");
        }
        st.flags = flag;
        if (iterClass != B1Callable.OMITTED && n >= 3) {
            st.iteratorClass = checkIteratorClass(ctx, decl + "::__construct", 3, iterClass);
        }
        B1Spl.setState(self, st);
        return null;
    }

    static B1SplArrayState need(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState st && st.initialized()) {
            return st;
        }
        throw ctx.error("Error", "The " + B1Spl.who(self) + " object has not been initialized");
    }

    private static B1SplArrayState needIter(B1RequestContext ctx, Object self) {
        return need(ctx, self);
    }

    /** True when {@code in} is an ArrayObject or ArrayIterator whose {@code offsetGet} is not overridden in userland. */
    static boolean hasNativeOffsetGet(B1RequestContext ctx, B1InternalObject in) {
        return in.internal() instanceof B1SplArrayState
                && in.method(ctx, "offsetget") instanceof B1SplClasses.SplMethod;
    }

    /** Direct {@code get_dimension_ptr_ptr} place for RMW and by-reference dimension access on ArrayObject/ArrayIterator. */
    static B1Ref dimPlace(B1RequestContext ctx, B1InternalObject in, Object key, boolean rw) {
        B1SplArrayState st = need(ctx, in);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            if (key == null) {
                throw ctx.error("Error", "Cannot append properties to objects, use "
                        + declaringArrayClass(in) + "::offsetSet() instead");
            }
            String prop = ctx.string(key);
            return rw ? r.backingObject.propertyRW(ctx, prop) : r.backingObject.property(ctx, prop);
        }
        B1Array w = st.writableStorage(ctx);
        if (key == null) {
            return w.reference(ctx, w.appendKey(ctx));
        }
        Object canon = ctx.arrayKey(key);
        if (rw && !w.contains(canon)) {
            ctx.diagnostic("Warning", "Undefined array key " + B1RequestContext.describeKey(canon));
        }
        return w.reference(ctx, canon);
    }

    /** {@code FETCH_DIM_UNSET} on an intermediate ArrayObject/ArrayIterator dimension. */
    static B1Ref unsetChildPlace(B1RequestContext ctx, B1InternalObject in, Object key) {
        if (!hasNativeOffsetGet(ctx, in)) {
            return ctx.offsetPlace(in, key);
        }
        B1SplArrayState st = need(ctx, in);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            B1Ref prop = r.backingObject.existingProperty(ctx, ctx.string(key));
            if (prop == null) {
                ctx.diagnostic("Notice", "Indirect modification of overloaded element of " + in.definition().name() + " has no effect");
            }
            return prop;
        }
        Object canon = ctx.arrayKey(key);
        if (r.storage == null || !r.storage.contains(canon)) {
            ctx.diagnostic("Notice", "Indirect modification of overloaded element of " + in.definition().name() + " has no effect");
            return null;
        }
        return st.writableStorage(ctx).reference(ctx, canon);
    }

    /** {@code isset($ao[$key])}: uses non-null semantics unless userland overrode {@code offsetExists}. */
    static boolean issetDim(B1RequestContext ctx, B1InternalObject in, Object key) {
        if (!(in.method(ctx, "offsetexists") instanceof B1SplClasses.SplMethod)) {
            return ctx.offsetExists(in, key);
        }
        B1SplArrayState r = need(ctx, in).root();
        Object canon = ctx.arrayKey(key);
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                Object v = props.getOrMissing(canon);
                if (v == B1Array.MISSING) return false;
                return (v instanceof B1Ref ref ? ref.get() : v) != null;
            } finally {
                props.release(ctx);
            }
        }
        Object v = r.storage.getOrMissing(canon);
        if (v == B1Array.MISSING) return false;
        return (v instanceof B1Ref ref ? ref.get() : v) != null;
    }

    /** Starts {@code foreach ($ao as &$v)} when ArrayObject/ArrayIterator uses native iteration. */
    static B1SplArrayRefCursor startEachRef(B1RequestContext ctx, B1InternalObject in) {
        B1SplArrayState st = need(ctx, in);
        if (in.definition().isA("arrayiterator")) {
            if (!(in.method(ctx, "current") instanceof B1SplClasses.SplMethod)) {
                throw ctx.error("Error", "An iterator cannot be used with foreach by reference");
            }
            return new B1SplArrayRefCursor(ctx, in, st, true);
        }
        if (!(in.method(ctx, "getiterator") instanceof B1SplClasses.SplMethod)) {
            throw ctx.error("Error", "An iterator cannot be used with foreach by reference");
        }
        B1RequestContext.ClassDef iterDef = ctx.classRuntime.lookup(st.iteratorClass, true);
        if (iterDef != null && !(iterDef.method(ctx, "current") instanceof B1SplClasses.SplMethod)) {
            throw ctx.error("Error", "An iterator cannot be used with foreach by reference");
        }
        return new B1SplArrayRefCursor(ctx, in, st, false);
    }

    private static Object append(B1RequestContext ctx, Object self, Object value) {
        B1SplArrayState st = need(ctx, self);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            throw ctx.error("Error", "Cannot append properties to objects, use "
                    + declaringArrayClass(self) + "::offsetSet() instead");
        }
        st.writableStorage(ctx).append(ctx, value);
        return null;
    }

    private static Object count(B1RequestContext ctx, Object self) {
        B1SplArrayState r = need(ctx, self).root();
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                return Long.valueOf(props.size());
            } finally {
                props.release(ctx);
            }
        }
        return Long.valueOf(r.storage.size());
    }

    private static Object exchange(B1RequestContext ctx, Object self, Object array) {
        B1SplArrayState st = need(ctx, self);
        B1Array old = snapshotArray(ctx, st);
        if (array instanceof B1Array src) {
            B1Array next = copyArray(ctx, src);
            replaceTarget(ctx, st, next, null, null);
        } else if (array instanceof B1Object obj) {
            ctx.diagnostic("Deprecated", "ArrayObject::exchangeArray(): Using an object as a backing array for ArrayObject"
                    + " is deprecated, as it allows violating class constraints and invariants");
            if (obj == self) {
                B1Array empty = new B1Array(0);
                replaceTarget(ctx, st, empty, null, null);
            } else if (obj instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState other && other.initialized()) {
                replaceTarget(ctx, st, null, (B1InternalObject) B1Object.retain(in), null);
            } else {
                replaceTarget(ctx, st, null, null, (B1Object) B1Object.retain(obj));
            }
        } else {
            old.release(ctx);
            throw ctx.error("TypeError", "ArrayObject::exchangeArray(): Argument #1 ($array) must be of type array, "
                    + ctx.typeName(array) + " given");
        }
        st.index = 0;
        return old;
    }

    private static void replaceTarget(B1RequestContext ctx, B1SplArrayState st, B1Array nextStorage,
            B1InternalObject nextOther, B1Object nextObj) {
        B1Array oldStorage = st.storage;
        B1InternalObject oldOther = st.other;
        B1Object oldObj = st.backingObject;
        st.storage = nextStorage;
        st.other = nextOther;
        st.backingObject = nextObj;
        Throwable pending = null;
        try {
            B1Object.release(ctx, oldStorage);
        } catch (Throwable ex) {
            pending = ex;
        }
        try {
            B1Object.release(ctx, oldOther);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        try {
            B1Object.release(ctx, oldObj);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        B1Thrown.propagate(pending);
    }

    private static Object iterator(B1RequestContext ctx, Object self) {
        B1SplArrayState st = need(ctx, self);
        B1RequestContext.ClassDef def = ctx.classRuntime.lookup(st.iteratorClass, true);
        if (def == null || !def.isA("arrayiterator")) {
            throw ctx.error("TypeError", "ArrayObject::getIterator(): " + st.iteratorClass
                    + " is not an Iterator or extends ArrayIterator");
        }
        // php-src spl_array_get_iterator instantiates the ArrayIterator class directly with USE_OTHER (no __construct call).
        B1InternalObject it = (B1InternalObject) ctx.allocate(def.lower(), def.name());
        it.constructing = false;
        B1SplArrayState itState = new B1SplArrayState(ctx);
        itState.other = (B1InternalObject) B1Object.retain(self);
        itState.flags = st.flags;
        itState.iteratorClass = st.iteratorClass;
        B1Spl.setState(it, itState);
        return it;
    }

    private static Object setIteratorClass(B1RequestContext ctx, Object self, Object name) {
        need(ctx, self).iteratorClass = checkIteratorClass(ctx, "ArrayObject::setIteratorClass", 1, name);
        return null;
    }

    private static String checkIteratorClass(B1RequestContext ctx, String method, int argNum, Object name) {
        String text = B1Spl.str(ctx, name);
        B1RequestContext.ClassDef def = ctx.classRuntime.lookup(text, true);
        if (def == null || !def.isA("arrayiterator")) {
            throw ctx.error("TypeError", method + "(): Argument #" + argNum
                    + " ($iteratorClass) must be a class name derived from ArrayIterator, " + text + " given");
        }
        return def.name();
    }

    private static Object sort(B1RequestContext ctx, Object self, boolean byKey, boolean natural, boolean fold,
            Object flags, Object callback) {
        B1SplArrayState st = need(ctx, self);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            return Boolean.TRUE;
        }
        B1Array array = st.writableStorage(ctx);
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
            String fnName = byKey ? "uksort" : "uasort";
            boolean[] deprecated = new boolean[1];
            return (x, y) -> userOrder(ctx, fnName, callback, deprecated,
                    byKey ? x.key() : x.value(), byKey ? y.key() : y.value());
        }
        if (natural) return SortCore.dataCompare(ctx.coreHost(), 6L | (fold ? 8L : 0L));
        long flag = B1Spl.lng(ctx, flags == null ? B1Callable.OMITTED : flags, 0);
        return byKey ? SortCore.keyCompare(ctx.coreHost(), flag) : SortCore.dataCompare(ctx.coreHost(), flag);
    }

    private static int userOrder(B1RequestContext ctx, String fnName, Object callback, boolean[] deprecated, Object x, Object y) {
        Object result = ctx.callInternal(callback, new Object[] {x, y});
        try {
            return SortCore.userResult(ctx.coreHost(), fnName,
                    result instanceof B1Ref ref ? ref.get() : result,
                    deprecated,
                    () -> ctx.callInternal(callback, new Object[] {y, x}));
        } finally {
            B1Object.release(ctx, result);
        }
    }

    private static Object exists(B1RequestContext ctx, Object self, Object key) {
        B1SplArrayState r = need(ctx, self).root();
        Object canon = ctx.arrayKey(key);
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                return Boolean.valueOf(props.getOrMissing(canon) != B1Array.MISSING);
            } finally {
                props.release(ctx);
            }
        }
        return Boolean.valueOf(r.storage.getOrMissing(canon) != B1Array.MISSING);
    }

    private static Object get(B1RequestContext ctx, Object self, Object key) {
        B1SplArrayState r = need(ctx, self).root();
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                return B1Object.retain(props.dim(ctx, key, false));
            } finally {
                props.release(ctx);
            }
        }
        return B1Object.retain(r.storage.dim(ctx, key, false));
    }

    private static Object set(B1RequestContext ctx, Object self, Object key, Object value) {
        B1SplArrayState st = need(ctx, self);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            if (key == null) {
                throw ctx.error("Error", "Cannot append properties to objects, use "
                        + declaringArrayClass(self) + "::offsetSet() instead");
            }
            r.backingObject.writeNamed(ctx, key, value);
            return null;
        }
        B1Array w = st.writableStorage(ctx);
        if (key == null) w.append(ctx, value);
        else w.put(ctx, key, value);
        return null;
    }

    private static void unset(B1RequestContext ctx, Object self, Object key) {
        B1SplArrayState st = need(ctx, self);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            r.backingObject.unsetProperty(ctx, ctx.string(key));
            return;
        }
        B1Array array = st.writableStorage(ctx);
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
        if (pos < st.index) st.index--;
        if (r != st && pos < r.index) r.index--;
    }

    private static boolean valid(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                return st.index >= 0 && st.index < props.size();
            } finally {
                props.release(ctx);
            }
        }
        return st.index >= 0 && st.index < r.storage.size();
    }

    private static Object current(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                if (st.index < 0 || st.index >= props.size()) return null;
                return B1Object.retain(props.valueAt(st.index));
            } finally {
                props.release(ctx);
            }
        }
        if (st.index < 0 || st.index >= r.storage.size()) return null;
        return B1Object.retain(r.storage.valueAt(st.index));
    }

    private static Object key(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            try {
                if (st.index < 0 || st.index >= props.size()) return null;
                return B1Object.retain(props.keyAt(st.index));
            } finally {
                props.release(ctx);
            }
        }
        if (st.index < 0 || st.index >= r.storage.size()) return null;
        return r.storage.keyAt(st.index);
    }

    private static Object seek(B1RequestContext ctx, Object self, Object offset) {
        B1SplArrayState st = needIter(ctx, self);
        B1SplArrayState r = st.root();
        long at = B1Spl.lng(ctx, offset, 0);
        int size;
        if (r.backingObject != null) {
            B1Array props = r.backingObject.publicProperties(ctx);
            size = props.size();
            props.release(ctx);
        } else {
            size = r.storage.size();
        }
        if (at < 0 || at >= size) {
            throw ctx.error("OutOfBoundsException", "Seek position " + at + " is out of range");
        }
        st.index = (int) at;
        return null;
    }

    private static boolean hasChildren(B1RequestContext ctx, Object self) {
        Object cur = current(ctx, self);
        try {
            Object val = cur instanceof B1Ref ref ? ref.get() : cur;
            if (val instanceof B1Array) return true;
            if ((needIter(ctx, self).flags & B1SplArrayState.CHILD_ARRAYS_ONLY) != 0) return false;
            return val instanceof B1Object || val instanceof B1Closure;
        } finally {
            B1Object.release(ctx, cur);
        }
    }

    private static Object children(B1RequestContext ctx, Object self) {
        B1SplArrayState st = needIter(ctx, self);
        Object cur = current(ctx, self);
        try {
            Object val = cur instanceof B1Ref ref ? ref.get() : cur;
            if (val == null) return null;
            B1Object obj = (B1Object) self;
            B1Object child = ctx.allocate(obj.type, obj.definition().name());
            try {
                B1Object.release(ctx, B1Spl.call2(ctx, child, "__construct", val, Long.valueOf(st.flags)));
            } catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(ctx, child, ex));
            }
            return child;
        } finally {
            B1Object.release(ctx, cur);
        }
    }

    private static Object debugInfo(B1RequestContext ctx, Object self) {
        B1SplArrayState st = need(ctx, self);
        B1SplArrayState r = st.root();
        B1Array out = B1Spl.memberProperties(ctx, (B1Object) self);
        String owner = declaringArrayClass(self);
        B1Bytes key = B1Bytes.wrap(("\0" + owner + "\0storage").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        if (r.backingObject != null) {
            out.put(ctx, key, r.backingObject);
        } else {
            B1Array copy = copyArray(ctx, r.storage);
            try {
                out.put(ctx, key, copy);
            } finally {
                copy.release(ctx);
            }
        }
        return out;
    }

    private static Object serialize(B1RequestContext ctx, Object self) {
        B1SplArrayState st = need(ctx, self);
        B1SplArrayState r = st.root();
        B1Array out = new B1Array(4);
        out.append(ctx, Long.valueOf(st.flags));
        if (r.backingObject != null) {
            out.append(ctx, r.backingObject);
        } else {
            B1Array copy = copyArray(ctx, r.storage);
            try {
                out.append(ctx, copy);
            } finally {
                copy.release(ctx);
            }
        }
        B1Array members = B1Spl.memberProperties(ctx, (B1Object) self);
        try {
            out.append(ctx, members);
        } finally {
            members.release(ctx);
        }
        boolean isIter = self instanceof B1Object o && o.definition().isA("arrayiterator");
        out.append(ctx, isIter || "ArrayIterator".equals(st.iteratorClass) ? null : B1Bytes.ofUtf8(st.iteratorClass));
        return out;
    }

    private static Object unserialize(B1RequestContext ctx, Object self, Object arg) {
        if (!(arg instanceof B1Array data) || data.size() < 3) {
            throw ctx.error("UnexpectedValueException", "Incomplete or ill-typed serialization data");
        }
        B1SplArrayState st = new B1SplArrayState(ctx);
        st.flags = (int) B1Spl.lng(ctx, data.valueAt(0), 0);
        Object backing = data.valueAt(1);
        if (backing instanceof B1Array src) {
            st.storage = copyArray(ctx, src);
        } else if (backing instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState other && other.initialized()) {
            st.other = (B1InternalObject) B1Object.retain(in);
        } else if (backing instanceof B1Object obj) {
            st.backingObject = (B1Object) B1Object.retain(obj);
        } else {
            throw ctx.error("UnexpectedValueException", "Incomplete or ill-typed serialization data");
        }
        if (data.size() >= 4 && data.valueAt(3) != null) {
            st.iteratorClass = checkIteratorClass(ctx, declaringArrayClass(self) + "::__unserialize", 1, data.valueAt(3));
        }
        B1Spl.setState(self, st);
        if (data.valueAt(2) instanceof B1Array members) {
            B1Spl.restoreMemberProperties(ctx, (B1Object) self, members);
        }
        return null;
    }
}
