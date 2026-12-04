package pl.codeloom.php.b1.runtime;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** {@code SplDoublyLinkedList}, {@code SplStack}, {@code SplQueue} and {@code SplObjectStorage}. */
final class B1SplLists {
    static final int DL_CONSTRUCT = 50, DL_PUSH = 51, DL_POP = 52, DL_SHIFT = 53, DL_UNSHIFT = 54, DL_TOP = 55,
            DL_BOTTOM = 56, DL_COUNT = 57, DL_EMPTY = 58, DL_SET_MODE = 59, DL_GET_MODE = 60, DL_REWIND = 61,
            DL_CURRENT = 62, DL_KEY = 63, DL_NEXT = 64, DL_PREV = 65, DL_VALID = 66, DL_EXISTS = 67, DL_GET = 68,
            DL_SET = 69, DL_UNSET = 70, DL_ADD = 71, DL_ENQUEUE = 72, DL_DEQUEUE = 73;
    static final int ST_CONSTRUCT = 74, QU_CONSTRUCT = 75;
    static final int DL_DEBUG = 76, DL_SERIALIZE = 77, DL_UNSERIALIZE = 78;

    static final int OS_CONSTRUCT = 100, OS_ATTACH = 101, OS_DETACH = 102, OS_CONTAINS = 103, OS_INFO = 104,
            OS_SET_INFO = 105, OS_HASH = 106, OS_ADD_ALL = 107, OS_REMOVE_ALL = 108, OS_EXCEPT = 109, OS_COUNT = 110,
            OS_CURRENT = 111, OS_KEY = 112, OS_NEXT = 113, OS_REWIND = 114, OS_VALID = 115, OS_EXISTS = 116,
            OS_GET = 117, OS_SET = 118, OS_UNSET = 119, OS_SEEK = 120;
    static final int OS_DEBUG = 121, OS_SERIALIZE = 122, OS_UNSERIALIZE = 123;

    private B1SplLists() {
    }

    static Object exec(B1RequestContext ctx, Object self, int id, int n, Object a, Object b, Object c) {
        switch (id) {
            case DL_CONSTRUCT: return initList(self, new B1SplListState(ctx, 0));
            case ST_CONSTRUCT: return initList(self, new B1SplListState(ctx, B1SplListState.IT_MODE_STACK));
            case QU_CONSTRUCT: return initList(self, new B1SplListState(ctx, B1SplListState.IT_MODE_QUEUE));
            case DL_PUSH, DL_ENQUEUE: push(list(ctx, self), a); return null;
            case DL_POP: return pop(ctx, self);
            case DL_SHIFT, DL_DEQUEUE: return shift(ctx, self);
            case DL_UNSHIFT: unshift(list(ctx, self), a); return null;
            case DL_TOP: return end(ctx, self, true);
            case DL_BOTTOM: return end(ctx, self, false);
            case DL_COUNT, OS_COUNT: return Long.valueOf(id == OS_COUNT ? storage(ctx, self).items.size() : list(ctx, self).values.size());
            case DL_EMPTY: return Boolean.valueOf(list(ctx, self).values.isEmpty());
            case DL_SET_MODE: return setMode(ctx, self, a);
            case DL_GET_MODE: return Long.valueOf(list(ctx, self).mode);
            case DL_REWIND: rewind(list(ctx, self)); return null;
            case DL_CURRENT: return at(ctx, self, list(ctx, self).index);
            case DL_KEY: return Long.valueOf(list(ctx, self).index);
            case DL_NEXT: step(ctx, list(ctx, self), true); return null;
            case DL_PREV: step(ctx, list(ctx, self), false); return null;
            case DL_VALID: return Boolean.valueOf(inRange(list(ctx, self)));
            case DL_EXISTS: return Boolean.valueOf(mapped(list(ctx, self), B1Spl.lng(ctx, a, 0)) >= 0);
            case DL_GET: return offsetGet(ctx, self, a);
            case DL_SET: offsetSet(ctx, self, a, b); return null;
            case DL_UNSET: offsetUnset(ctx, self, a); return null;
            case DL_ADD: add(ctx, self, a, b); return null;
            case DL_DEBUG: return dlDebugInfo(ctx, self);
            case DL_SERIALIZE: return dlSerialize(ctx, self);
            case DL_UNSERIALIZE: return dlUnserialize(ctx, self, a);
            case OS_CONSTRUCT: B1Spl.setState(self, new B1SplObjectState(ctx)); return null;
            case OS_ATTACH:
                ctx.diagnostic("Deprecated", "Method SplObjectStorage::attach() is deprecated since 8.5, use method SplObjectStorage::offsetSet() instead");
                attach(ctx, self, a, b, "attach");
                return null;
            case OS_SET:
                attach(ctx, self, a, b, "offsetSet");
                return null;
            case OS_DETACH:
                ctx.diagnostic("Deprecated", "Method SplObjectStorage::detach() is deprecated since 8.5, use method SplObjectStorage::offsetUnset() instead");
                detach(ctx, self, a, true);
                return null;
            case OS_UNSET:
                detach(ctx, self, a, false);
                return null;
            case OS_CONTAINS:
                ctx.diagnostic("Deprecated", "Method SplObjectStorage::contains() is deprecated since 8.5, use method SplObjectStorage::offsetExists() instead");
                return Boolean.valueOf(find(ctx, self, storage(ctx, self), a) >= 0);
            case OS_EXISTS:
                return Boolean.valueOf(find(ctx, self, storage(ctx, self), a) >= 0);
            case OS_INFO: return info(ctx, self);
            case OS_SET_INFO: return setInfo(ctx, self, a);
            case OS_HASH: return hash(ctx, a);
            case OS_ADD_ALL: return addAll(ctx, self, a);
            case OS_REMOVE_ALL: return removeAll(ctx, self, a, false);
            case OS_EXCEPT: return removeAll(ctx, self, a, true);
            case OS_CURRENT: return osCurrent(ctx, self);
            case OS_KEY: return Long.valueOf(storage(ctx, self).index);
            case OS_NEXT: storage(ctx, self).index++; return null;
            case OS_REWIND: storage(ctx, self).index = 0; return null;
            case OS_VALID: {
                B1SplObjectState st = storage(ctx, self);
                return Boolean.valueOf(st.index >= 0 && st.index < st.items.size());
            }
            case OS_GET: return osGet(ctx, self, a);
            case OS_SEEK: return osSeek(ctx, self, a);
            case OS_DEBUG: return osDebugInfo(ctx, self);
            case OS_SERIALIZE: return osSerialize(ctx, self);
            case OS_UNSERIALIZE: return osUnserialize(ctx, self, a);
            default: throw new IllegalStateException("spl list " + id);
        }
    }

    private static Object initList(Object self, B1SplListState state) {
        B1Spl.setState(self, state);
        rewind(state);
        return null;
    }

    static B1SplListState list(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplListState st) return st;
        throw ctx.error("Error", "The " + B1Spl.who(self) + " object has not been initialized");
    }

    /** True when {@code in} is a SplDoublyLinkedList whose Iterator methods are not overridden by userland. */
    static boolean hasNativeListIter(B1RequestContext ctx, B1InternalObject in) {
        return in.internal() instanceof B1SplListState
                && in.method(ctx, "rewind") instanceof B1SplClasses.SplMethod
                && in.method(ctx, "valid") instanceof B1SplClasses.SplMethod
                && in.method(ctx, "current") instanceof B1SplClasses.SplMethod
                && in.method(ctx, "key") instanceof B1SplClasses.SplMethod
                && in.method(ctx, "next") instanceof B1SplClasses.SplMethod;
    }

    private static Object setMode(B1RequestContext ctx, Object self, Object modeArg) {
        B1SplListState st = list(ctx, self);
        int value = (int) B1Spl.lng(ctx, modeArg, 0);
        if ((st.mode & B1SplListState.IT_MODE_FIX) != 0
                && (st.mode & B1SplListState.IT_MODE_LIFO) != (value & B1SplListState.IT_MODE_LIFO)) {
            throw ctx.error("RuntimeException", "Iterators' LIFO/FIFO modes for SplStack/SplQueue objects are frozen");
        }
        st.mode = (value & (B1SplListState.IT_MODE_DELETE | B1SplListState.IT_MODE_LIFO))
                | (st.mode & B1SplListState.IT_MODE_FIX);
        return Long.valueOf(st.mode);
    }

    private static void rewind(B1SplListState st) {
        st.index = st.lifo() ? st.values.size() - 1 : 0;
    }

    private static boolean inRange(B1SplListState st) {
        return st.index >= 0 && st.index < st.values.size();
    }

    /** LIFO mode addresses offset 0 as the tail (the top). */
    private static int mapped(B1SplListState st, long user) {
        int size = st.values.size();
        if (user < 0 || user >= size) return -1;
        if (st.lifo()) return size - 1 - (int) user;
        return (int) user;
    }

    private static void push(B1SplListState st, Object value) {
        st.values.add(B1Object.retain(value));
    }

    private static void unshift(B1SplListState st, Object value) {
        st.values.add(0, B1Object.retain(value));
        if (!st.lifo() && st.index >= 0) st.index++;
    }

    private static Object pop(B1RequestContext ctx, Object self) {
        B1SplListState st = list(ctx, self);
        if (st.values.isEmpty()) throw ctx.error("RuntimeException", "Can't pop from an empty datastructure");
        return take(st, st.values.size() - 1);
    }

    private static Object shift(B1RequestContext ctx, Object self) {
        B1SplListState st = list(ctx, self);
        if (st.values.isEmpty()) throw ctx.error("RuntimeException", "Can't shift from an empty datastructure");
        return take(st, 0);
    }

    /** Removes a slot and hands its value to the caller (the list's retain moves to the result). */
    private static Object take(B1SplListState st, int index) {
        Object value = st.values.remove(index);
        if (st.index > index) st.index--;
        else if (st.index >= st.values.size()) st.index = st.lifo() ? st.values.size() - 1 : st.values.size();
        return value;
    }

    private static Object end(B1RequestContext ctx, Object self, boolean top) {
        B1SplListState st = list(ctx, self);
        if (st.values.isEmpty()) throw ctx.error("RuntimeException", "Can't peek at an empty datastructure");
        return B1Object.retain(st.values.get(top ? st.values.size() - 1 : 0));
    }

    private static Object at(B1RequestContext ctx, Object self, int index) {
        B1SplListState st = list(ctx, self);
        if (index < 0 || index >= st.values.size()) return null;
        return B1Object.retain(st.values.get(index));
    }

    /**
     * IT_MODE_DELETE removes and releases the current element instead of stepping: FIFO leaves the index on the
     * element that slid forward, LIFO lands on the new tail.
     */
    private static void step(B1RequestContext ctx, B1SplListState st, boolean forward) {
        if (forward && st.delete() && inRange(st)) {
            Object removed = st.values.remove(st.index);
            if (st.lifo()) st.index = st.values.size() - 1;
            B1Object.release(ctx, removed);
            return;
        }
        boolean down = st.lifo() == forward;
        st.index += down ? -1 : 1;
    }

    private static Object offsetGet(B1RequestContext ctx, Object self, Object index) {
        B1SplListState st = list(ctx, self);
        int at = mapped(st, B1Spl.lng(ctx, index, 0));
        if (at < 0) throw ctx.error("OutOfRangeException",
                "SplDoublyLinkedList::offsetGet(): Argument #1 ($index) is out of range");
        return B1Object.retain(st.values.get(at));
    }

    private static void offsetSet(B1RequestContext ctx, Object self, Object index, Object value) {
        B1SplListState st = list(ctx, self);
        if (index == null) {
            push(st, value);
            return;
        }
        int at = mapped(st, B1Spl.lng(ctx, index, 0));
        if (at < 0) throw ctx.error("OutOfRangeException",
                "SplDoublyLinkedList::offsetSet(): Argument #1 ($index) is out of range");
        Object old = st.values.set(at, B1Object.retain(value));
        B1Object.release(ctx, old);
    }

    private static void offsetUnset(B1RequestContext ctx, Object self, Object index) {
        B1SplListState st = list(ctx, self);
        int at = mapped(st, B1Spl.lng(ctx, index, 0));
        if (at < 0) throw ctx.error("OutOfRangeException",
                "SplDoublyLinkedList::offsetUnset(): Argument #1 ($index) is out of range");
        Object removed = st.values.remove(at);
        if (st.index > at) st.index--;
        B1Object.release(ctx, removed);
    }

    private static void add(B1RequestContext ctx, Object self, Object index, Object value) {
        B1SplListState st = list(ctx, self);
        long user = B1Spl.lng(ctx, index, 0);
        int size = st.values.size();
        if (user < 0 || user > size) throw ctx.error("OutOfRangeException",
                "SplDoublyLinkedList::add(): Argument #1 ($index) is out of range");
        int at = user == size ? size : (st.lifo() ? size - 1 - (int) user : (int) user);
        st.values.add(at, B1Object.retain(value));
        if (st.index >= at) st.index++;
    }

    private static Object dlDebugInfo(B1RequestContext ctx, Object self) {
        B1SplListState st = list(ctx, self);
        B1Array out = B1Spl.memberProperties(ctx, (B1Object) self);
        B1Bytes flagsKey = B1Bytes.wrap("\0SplDoublyLinkedList\0flags".getBytes(StandardCharsets.ISO_8859_1));
        B1Bytes listKey = B1Bytes.wrap("\0SplDoublyLinkedList\0dllist".getBytes(StandardCharsets.ISO_8859_1));
        out.put(ctx, flagsKey, Long.valueOf(st.mode));
        B1Array dl = new B1Array(st.values.size());
        try {
            for (int i = 0; i < st.values.size(); i++) dl.append(ctx, st.values.get(i));
            out.put(ctx, listKey, dl);
        } finally {
            dl.release(ctx);
        }
        return out;
    }

    private static Object dlSerialize(B1RequestContext ctx, Object self) {
        B1SplListState st = list(ctx, self);
        B1Array out = new B1Array(3);
        out.append(ctx, Long.valueOf(st.mode));
        B1Array dl = new B1Array(st.values.size());
        try {
            for (int i = 0; i < st.values.size(); i++) dl.append(ctx, st.values.get(i));
            out.append(ctx, dl);
        } finally {
            dl.release(ctx);
        }
        B1Array members = B1Spl.memberProperties(ctx, (B1Object) self);
        try {
            out.append(ctx, members);
        } finally {
            members.release(ctx);
        }
        return out;
    }

    private static Object dlUnserialize(B1RequestContext ctx, Object self, Object arg) {
        if (!(arg instanceof B1Array data) || data.size() < 3 || !(data.valueAt(1) instanceof B1Array items)) {
            throw ctx.error("UnexpectedValueException", "Incomplete or ill-typed serialization data");
        }
        int mode = (int) B1Spl.lng(ctx, data.valueAt(0), 0);
        B1SplListState st = new B1SplListState(ctx, mode);
        for (int i = 0; i < items.size(); i++) {
            st.values.add(B1Object.retain(items.valueAt(i)));
        }
        rewind(st);
        B1Spl.setState(self, st);
        if (data.valueAt(2) instanceof B1Array members) {
            B1Spl.restoreMemberProperties(ctx, (B1Object) self, members);
        }
        return null;
    }

    private static B1SplObjectState storage(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplObjectState st) return st;
        throw ctx.error("Error", "The SplObjectStorage object has not been initialized");
    }

    private static void attach(B1RequestContext ctx, Object self, Object obj, Object info, String method) {
        if (info == B1Callable.OMITTED) info = null;
        if (!(obj instanceof B1Object) && !(obj instanceof B1Closure)) {
            throw ctx.error("TypeError", "SplObjectStorage::" + method + "(): Argument #1 ($object) must be of type object, "
                    + ctx.typeName(obj) + " given");
        }
        B1SplObjectState st = storage(ctx, self);
        B1Object.retain(obj);
        String hash;
        try {
            hash = hashText(ctx, (B1Object) self, obj);
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, obj, ex));
            return;
        }
        int at = indexOf(st, hash);
        if (at >= 0) {
            // php-src spl_object_storage_attach: on a getHash collision, keep the first object and replace only info.
            B1SplObjectState.Item item = st.items.get(at);
            Object oldInfo = item.info;
            item.info = B1Object.retain(info);
            Throwable pending = null;
            try {
                B1Object.release(ctx, oldInfo);
            } catch (Throwable ex) {
                pending = ex;
            }
            try {
                B1Object.release(ctx, obj);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
            B1Thrown.propagate(pending);
            return;
        }
        B1SplObjectState.Item item = new B1SplObjectState.Item();
        item.obj = obj; // adopts the retain taken before hashText
        item.info = B1Object.retain(info);
        item.hash = hash;
        st.items.add(item);
    }

    private static void detach(B1RequestContext ctx, Object self, Object obj, boolean resetPos) {
        if (!(obj instanceof B1Object) && !(obj instanceof B1Closure)) {
            throw ctx.error("TypeError", "SplObjectStorage::" + (resetPos ? "detach" : "offsetUnset")
                    + "(): Argument #1 ($object) must be of type object, " + ctx.typeName(obj) + " given");
        }
        B1SplObjectState st = storage(ctx, self);
        int at = find(ctx, self, st, obj);
        if (at < 0) return;
        B1SplObjectState.Item item = st.items.remove(at);
        if (resetPos) st.index = 0;
        else if (st.index > at) st.index--;
        Throwable pending = null;
        try {
            B1Object.release(ctx, item.obj);
        } catch (Throwable ex) {
            pending = ex;
        }
        try {
            B1Object.release(ctx, item.info);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        B1Thrown.propagate(pending);
    }

    private static int find(B1RequestContext ctx, Object self, B1SplObjectState st, Object obj) {
        if (!(obj instanceof B1Object) && !(obj instanceof B1Closure)) {
            throw ctx.error("TypeError", "SplObjectStorage::contains(): Argument #1 ($object) must be of type object, "
                    + ctx.typeName(obj) + " given");
        }
        B1Object.retain(obj);
        String hash;
        try {
            hash = hashText(ctx, (B1Object) self, obj);
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, obj, ex));
            return -1;
        }
        B1Object.release(ctx, obj);
        return indexOf(st, hash);
    }

    private static int indexOf(B1SplObjectState st, String hash) {
        for (int i = 0; i < st.items.size(); i++) {
            if (hash.equals(st.items.get(i).hash)) return i;
        }
        return -1;
    }

    /** Calls {@code getHash} as an internal call so a subclass override does not consume the caller's temporary. */
    private static String hashText(B1RequestContext ctx, B1Object self, Object obj) {
        Object result = B1Spl.call1(ctx, self, "gethash", obj);
        try {
            return B1Spl.str(ctx, result);
        } finally {
            B1Object.release(ctx, result);
        }
    }

    private static Object hash(B1RequestContext ctx, Object obj) {
        long id;
        if (obj instanceof B1Object o) id = o.id;
        else if (obj instanceof B1Closure closure) id = closure.id;
        else throw ctx.error("TypeError", "SplObjectStorage::getHash(): Argument #1 ($object) must be of type object, "
                + ctx.typeName(obj) + " given");
        return B1Bytes.ofUtf8(String.format("%016x", Long.valueOf(id)) + "0000000000000000");
    }

    private static Object info(B1RequestContext ctx, Object self) {
        B1SplObjectState st = storage(ctx, self);
        if (st.index < 0 || st.index >= st.items.size()) return null;
        return B1Object.retain(st.items.get(st.index).info);
    }

    private static Object setInfo(B1RequestContext ctx, Object self, Object info) {
        B1SplObjectState st = storage(ctx, self);
        if (st.index < 0 || st.index >= st.items.size()) return null;
        B1SplObjectState.Item item = st.items.get(st.index);
        Object old = item.info;
        item.info = B1Object.retain(info);
        B1Object.release(ctx, old);
        return null;
    }

    private static Object osCurrent(B1RequestContext ctx, Object self) {
        B1SplObjectState st = storage(ctx, self);
        if (st.index < 0 || st.index >= st.items.size()) return null;
        return B1Object.retain(st.items.get(st.index).obj);
    }

    private static Object osGet(B1RequestContext ctx, Object self, Object obj) {
        if (!(obj instanceof B1Object) && !(obj instanceof B1Closure)) {
            throw ctx.error("TypeError", "SplObjectStorage::offsetGet(): Argument #1 ($object) must be of type object, "
                    + ctx.typeName(obj) + " given");
        }
        B1SplObjectState st = storage(ctx, self);
        int at = find(ctx, self, st, obj);
        if (at < 0) throw ctx.error("UnexpectedValueException", "Object not found");
        return B1Object.retain(st.items.get(at).info);
    }

    private static Object osSeek(B1RequestContext ctx, Object self, Object offset) {
        B1SplObjectState st = storage(ctx, self);
        long at = B1Spl.lng(ctx, offset, 0);
        if (at < 0 || at >= st.items.size()) throw ctx.error("OutOfBoundsException", "Seek position " + at + " is out of range");
        st.index = (int) at;
        return null;
    }

    private static B1SplObjectState otherStorage(B1RequestContext ctx, String method, Object arg) {
        if (arg instanceof B1InternalObject in && in.internal() instanceof B1SplObjectState st) return st;
        throw ctx.error("TypeError", "SplObjectStorage::" + method + "(): Argument #1 ($storage) must be of type SplObjectStorage, "
                + ctx.typeName(arg) + " given");
    }

    private static Object addAll(B1RequestContext ctx, Object self, Object arg) {
        B1SplObjectState other = otherStorage(ctx, "addAll", arg);
        ArrayList<B1SplObjectState.Item> snap = new ArrayList<B1SplObjectState.Item>(other.items);
        for (int i = 0; i < snap.size(); i++) {
            B1SplObjectState.Item item = snap.get(i);
            attach(ctx, self, item.obj, item.info, "addAll");
        }
        return Long.valueOf(storage(ctx, self).items.size());
    }

    private static Object removeAll(B1RequestContext ctx, Object self, Object arg, boolean keep) {
        B1Object otherObj = arg instanceof B1Object obj ? obj : null;
        B1SplObjectState other = otherStorage(ctx, keep ? "removeAllExcept" : "removeAll", arg);
        B1SplObjectState st = storage(ctx, self);
        for (int i = st.items.size() - 1; i >= 0; i--) {
            boolean inOther = otherObj != null && find(ctx, otherObj, other, st.items.get(i).obj) >= 0;
            if (inOther == keep) continue;
            B1SplObjectState.Item item = st.items.remove(i);
            if (st.index > i) st.index--;
            B1Object.release(ctx, item.obj);
            B1Object.release(ctx, item.info);
        }
        return Long.valueOf(st.items.size());
    }

    private static Object osDebugInfo(B1RequestContext ctx, Object self) {
        B1SplObjectState st = storage(ctx, self);
        B1Array out = B1Spl.memberProperties(ctx, (B1Object) self);
        B1Bytes storageKey = B1Bytes.wrap("\0SplObjectStorage\0storage".getBytes(StandardCharsets.ISO_8859_1));
        B1Bytes objKey = B1Bytes.ofUtf8("obj");
        B1Bytes infKey = B1Bytes.ofUtf8("inf");
        B1Array entries = new B1Array(st.items.size());
        try {
            for (int i = 0; i < st.items.size(); i++) {
                B1SplObjectState.Item item = st.items.get(i);
                B1Array pair = new B1Array(2);
                try {
                    pair.put(ctx, objKey, item.obj);
                    pair.put(ctx, infKey, item.info);
                    entries.append(ctx, pair);
                } finally {
                    pair.release(ctx);
                }
            }
            out.put(ctx, storageKey, entries);
        } finally {
            entries.release(ctx);
        }
        return out;
    }

    private static Object osSerialize(B1RequestContext ctx, Object self) {
        B1SplObjectState st = storage(ctx, self);
        B1Array out = new B1Array(2);
        B1Array flat = new B1Array(st.items.size() * 2);
        try {
            for (int i = 0; i < st.items.size(); i++) {
                B1SplObjectState.Item item = st.items.get(i);
                flat.append(ctx, item.obj);
                flat.append(ctx, item.info);
            }
            out.append(ctx, flat);
        } finally {
            flat.release(ctx);
        }
        B1Array members = B1Spl.memberProperties(ctx, (B1Object) self);
        try {
            out.append(ctx, members);
        } finally {
            members.release(ctx);
        }
        return out;
    }

    private static Object osUnserialize(B1RequestContext ctx, Object self, Object arg) {
        if (!(arg instanceof B1Array data) || data.size() != 2 || !(data.valueAt(0) instanceof B1Array flat)
                || (flat.size() & 1) != 0) {
            throw ctx.error("UnexpectedValueException", "Incomplete or ill-typed serialization data");
        }
        B1SplObjectState st = new B1SplObjectState(ctx);
        B1Spl.setState(self, st);
        for (int i = 0; i < flat.size(); i += 2) {
            Object obj = flat.valueAt(i);
            Object inf = flat.valueAt(i + 1);
            if (!(obj instanceof B1Object) && !(obj instanceof B1Closure)) {
                throw ctx.error("UnexpectedValueException", "Serialized SplObjectStorage key must be an object");
            }
            attach(ctx, self, obj, inf, "__unserialize");
        }
        if (data.valueAt(1) instanceof B1Array members) {
            B1Spl.restoreMemberProperties(ctx, (B1Object) self, members);
        }
        return null;
    }
}
