package pl.codeloom.php.b1.runtime;

/**
 * FE_RESET_RW / FE_FETCH_RW over a plain object: each property visible from the loop's scope becomes a
 * reference bound to the value variable. The names are the ones visible at the reset; a property unset
 * since then is skipped. The cursor holds the object.
 */
final class B1PropertyRefCursor extends B1Counted {
    final B1Object object;
    private final B1Array names;
    private int pos;
    private Object name;

    B1PropertyRefCursor(B1RequestContext ctx, B1Object object) {
        B1Array properties = object.foreachProperties(ctx);
        try {
            names = new B1Array(properties.size());
            for (int i = 0; i < properties.size(); i++) {
                Object key = properties.keyAt(i);
                names.append(ctx, key instanceof Long n ? B1Bytes.ofLong(n) : key);
            }
        } finally { properties.release(ctx); }
        this.object = (B1Object) B1Object.retain(object);
    }

    /** The next property's place (now a reference), or null at the end. */
    B1Ref next(B1RequestContext ctx) {
        while (pos < names.size()) {
            Object key = names.valueAt(pos++);
            B1Ref place = object.placeOrNull(ctx, ctx.string(key), false);
            if (place == null) continue;
            name = key;
            return place;
        }
        return null;
    }
    /** The current property's name, as foreach's key. */
    Object name() { return name; }
}
