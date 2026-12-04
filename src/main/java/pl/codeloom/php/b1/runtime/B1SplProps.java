package pl.codeloom.php.b1.runtime;

import java.nio.charset.StandardCharsets;

/** {@code ARRAY_AS_PROPS} and export helpers on {@code ArrayObject} and {@code ArrayIterator}. */
final class B1SplProps {
    /** readSlow's "not this handler" signal. Distinct from a stored null. */
    static final Object SKIP = new Object();

    private B1SplProps() {
    }

    private static B1SplArrayState props(B1InternalObject obj) {
        if (!(obj.internal() instanceof B1SplArrayState st) || !st.initialized()) return null;
        if ((st.flags & B1SplArrayState.ARRAY_AS_PROPS) == 0) return null;
        return st;
    }

    /** A declared or already-created dynamic property stays a property. */
    private static boolean arrayKey(B1InternalObject obj, String name) {
        if (props(obj) == null) return false;
        if (obj.slot(name) >= 0) return false;
        return !obj.has(name);
    }

    static Object read(B1RequestContext ctx, B1InternalObject obj, String name, boolean quiet) {
        B1SplArrayState st = props(obj);
        if (st == null || obj.slot(name) >= 0 || obj.has(name)) return SKIP;
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            return quiet ? r.backingObject.quietAt(ctx, name, -1) : r.backingObject.readSlow(ctx, name, false);
        }
        return r.storage.dim(ctx, B1Bytes.ofUtf8(name), quiet);
    }

    static boolean write(B1RequestContext ctx, B1InternalObject obj, String name, Object value) {
        if (!arrayKey(obj, name)) return false;
        B1SplArrayState st = props(obj);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            r.backingObject.write(ctx, name, value);
            return true;
        }
        st.writableStorage(ctx).put(ctx, B1Bytes.ofUtf8(name), value);
        return true;
    }

    /** -1 when the name is not an array property; otherwise 1 or 0. */
    static int has(B1RequestContext ctx, B1InternalObject obj, String name, boolean empty) {
        if (!arrayKey(obj, name)) return -1;
        B1SplArrayState r = props(obj).root();
        if (r.backingObject != null) {
            return r.backingObject.hasProperty(ctx, name, empty) ? 1 : 0;
        }
        Object value = r.storage.getOrMissing(ctx.arrayKey(B1Bytes.ofUtf8(name)));
        if (value == B1Array.MISSING || value == null) return 0;
        if (value instanceof B1Ref ref) value = ref.get();
        if (!empty) return 1;
        return B1RequestContext.truth(value) ? 1 : 0;
    }

    static boolean unset(B1RequestContext ctx, B1InternalObject obj, String name) {
        if (!arrayKey(obj, name)) return false;
        B1SplArrayState st = props(obj);
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            r.backingObject.unsetProperty(ctx, name);
            return true;
        }
        B1Array array = st.writableStorage(ctx);
        B1Bytes key = B1Bytes.ofUtf8(name);
        Object canon = ctx.arrayKey(key);
        int pos = -1;
        for (int i = 0; i < array.size(); i++) {
            if (canon.equals(array.keyAt(i))) {
                pos = i;
                break;
            }
        }
        array.remove(ctx, key);
        if (pos >= 0 && pos < st.index) st.index--;
        if (r != st && pos >= 0 && pos < r.index) r.index--;
        return true;
    }

    /** (array) cast and var_export properties: the storage unless STD_PROP_LIST asks for the property table. */
    static B1Array cast(B1RequestContext ctx, B1SplArrayState st) {
        if (!st.initialized() || (st.flags & B1SplArrayState.STD_PROP_LIST) != 0) return null;
        return B1SplArrays.snapshotArray(ctx, st);
    }

    /** json_encode's property table for ArrayObject/ArrayIterator: storage entries unless STD_PROP_LIST is set. */
    static Object[] jsonTable(B1RequestContext ctx, B1InternalObject obj, B1SplArrayState st) {
        if (!st.initialized() || (st.flags & B1SplArrayState.STD_PROP_LIST) != 0) {
            return obj.propertyTable(ctx);
        }
        B1SplArrayState r = st.root();
        if (r.backingObject != null) {
            return r.backingObject.propertyTable(ctx);
        }
        B1Array array = r.storage;
        Object[] table = new Object[array.size() * 2];
        for (int i = 0; i < array.size(); i++) {
            Object k = array.keyAt(i);
            table[2 * i] = k instanceof Long n ? Long.toString(n.longValue())
                    : new String(B1Bytes.bytes(k), StandardCharsets.ISO_8859_1);
            table[2 * i + 1] = array.rawAt(i);
        }
        return table;
    }
}
