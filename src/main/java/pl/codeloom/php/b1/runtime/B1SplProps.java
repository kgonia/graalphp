package pl.codeloom.php.b1.runtime;

/** {@code ARRAY_AS_PROPS} on ArrayObject and ArrayIterator: undeclared properties are array keys. */
final class B1SplProps {
    /** readSlow's "not this handler" signal. Distinct from a stored null. */
    static final Object SKIP = new Object();

    private B1SplProps() {
    }

    private static B1SplArrayState props(B1InternalObject obj) {
        if (!(obj.internal() instanceof B1SplArrayState st) || st.storage == null) return null;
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
        return st.storage.dim(ctx, B1Bytes.ofUtf8(name), quiet);
    }

    static boolean write(B1RequestContext ctx, B1InternalObject obj, String name, Object value) {
        if (!arrayKey(obj, name)) return false;
        props(obj).storage.put(ctx, B1Bytes.ofUtf8(name), value);
        return true;
    }

    /** -1 when the name is not an array property; otherwise 1 or 0. */
    static int has(B1RequestContext ctx, B1InternalObject obj, String name, boolean empty) {
        if (!arrayKey(obj, name)) return -1;
        Object value = props(obj).storage.getOrMissing(ctx.arrayKey(B1Bytes.ofUtf8(name)));
        if (value == B1Array.MISSING || value == null) return 0;
        if (value instanceof B1Ref ref) value = ref.get();
        if (!empty) return 1;
        return B1RequestContext.truth(value) ? 1 : 0;
    }

    static boolean unset(B1RequestContext ctx, B1InternalObject obj, String name) {
        if (!arrayKey(obj, name)) return false;
        B1SplArrayState st = props(obj);
        B1Bytes key = B1Bytes.ofUtf8(name);
        Object canon = ctx.arrayKey(key);
        int pos = -1;
        for (int i = 0; i < st.storage.size(); i++) {
            if (canon.equals(st.storage.keyAt(i))) {
                pos = i;
                break;
            }
        }
        st.storage.remove(ctx, key);
        if (pos >= 0 && pos < st.index) st.index--;
        return true;
    }

    /** (array) cast is the storage unless STD_PROP_LIST asks for the property table. */
    static B1Array cast(B1RequestContext ctx, B1SplArrayState st) {
        if ((st.flags & B1SplArrayState.STD_PROP_LIST) != 0) return null;
        return B1SplArrays.copyArray(ctx, st.storage);
    }
}
