package pl.codeloom.php.b1.runtime;

import java.util.Arrays;

/** An insertion-ordered PHP array. Packed arrays (keys 0..size-1 in order) store neither keys nor hash slots;
 * small associative arrays (size <= SMALL_HASH_LIMIT) and distinct-key arrays (get_object_vars) stay unindexed
 * (keys only, scanned linearly without hashes or table); larger hashed arrays index their dense entry list with
 * an open-addressing table of entry positions. */
public final class B1Array extends B1Counted implements B1GcNode {
    static final String OCCUPIED = "Cannot add element to the array as the next element is already occupied";
    /** Small associative arrays up to this size stay unindexed (linear key scan, zero hashes[]/table[] allocation). */
    private static final int SMALL_HASH_LIMIT = 6;
    /** What {@link #getOrMissing} returns for an absent key; a present key can hold null. */
    public static final Object MISSING = new Object();
    private static final Object[] EMPTY = {};
    static final B1Array EMPTY_FROZEN = new B1Array(0).freeze();
    Object[] values;
    /** Packed primitive int storage when keys == null, values == EMPTY, doubleValues == null. */
    long[] longValues;
    /** Packed primitive float storage when keys == null, values == EMPTY, longValues == null. */
    double[] doubleValues;
    /** Canonical keys (Long or B1Bytes) of hashed arrays, null while packed. */
    Object[] keys;
    /** The entries' key hashes, parallel to keys; null while packed or unindexed. */
    private int[] hashes;
    /** Linear-probing slots holding entry position + 1; 0 is empty. Power-of-two length. Null while packed or
     * unindexed (keys != null). */
    private int[] table;
    int size;
    long next;
    private int cursor;
    /** Bumped on structural mutations that invalidate cached entry positions (remove, clear, sort, unshift). */
    int version;
    private boolean hasIntegerKey;
    private boolean hasCounted;
    /** Invariant: {@code hasCounted && gcState >= 0} (false while scalar-only or already buffered in GC roots). */
    private boolean trackDrop;
    private void markCounted() { hasCounted = true; if (gcState >= 0) trackDrop = true; }
    void syncTrackDrop(long state) { trackDrop = hasCounted && state >= 0; }
    /** True when values[] is shared read-only with a cursor-clone (advanceCopy): any mutation clones values first. */
    private boolean sharedValues;
    boolean sharedValues() { return sharedValues; }
    /** Cached request-local frozen view with cursor+1 for packed primitive arrays (invalidated on any mutation). */
    private B1Array nextCursor;
    private int owners = 1;
    boolean frozen;
    int comparing;
    /** The positions of the array_walk calls running over this array (php-src's HashTableIterators), or null. */
    private Walk walks;
    boolean isFrozen() { return frozen; }

    private static boolean counted(Object v) {
        return v instanceof B1Counted || v instanceof pl.codeloom.php.core.PhpResource;
    }
    /** php-src's layout of this array may hold a hole: an element other than its last was removed (here or in the
     * array it was copied from), or it is a builtin's result that php-src deletes from a duplicate. array_rand()
     * samples those slots. */
    private boolean holes;

    /** Condy roots and their children have process lifetime and can be read by concurrent requests. */
    public B1Array freeze() {
        if (frozen && !sharedValues) return this;
        if (size == 0) { settle(); nextCursor = null; sharedValues = false; frozen = true; return this; }
        // Validate the literal graph before changing any of its arrays. Snapshots of live data
        // use snapshot() instead, so the source request keeps ordinary writable arrays.
        var graph = new java.util.LinkedHashSet<B1Array>();
        var pending = new java.util.ArrayDeque<B1Array>();
        pending.add(this);
        while (!pending.isEmpty()) {
            var array = pending.remove();
            if ((array.frozen && !array.sharedValues) || !graph.add(array)) continue;
            array.ownValues();
            if (array.keys != null) for (int i = 0; i < array.size; i++)
                if (array.keys[i] instanceof B1Bytes b) array.keys[i] = b.sealedKey();
            if (array.longValues != null || array.doubleValues != null) continue;
            for (int i = 0; i < array.size; i++) {
                if (array.values[i] instanceof B1Array nested) pending.add(nested);
                else if (array.values[i] instanceof B1Bytes b) array.values[i] = b.sealed();
                else B1Snapshot.requireScalar(array.values[i]);
            }
        }
        for (B1Array array : graph) { array.settle(); array.nextCursor = null; array.sharedValues = false; array.frozen = true; }
        return this;
    }
    /** Before an array is frozen: a frozen array is read by concurrent requests and never changes again, so arrays
     * past the linear-scan limit must build their index now (small-hash arrays <= SMALL_HASH_LIMIT scan read-only). */
    private void settle() {
        if (keys == null || table != null) return;
        if (size == 0) keys = null;
        else if (size > SMALL_HASH_LIMIT) index();
    }

    public B1Array(int capacity) { values = capacity == 0 ? EMPTY : new Object[capacity]; }
    /** Builds a packed primitive long[] array filled with {@code count} copies of {@code value} (array_fill fast path). */
    public static B1Array filledLong(int count, long value) {
        B1Array array = new B1Array(0);
        if (count > 0) {
            long[] data = new long[count];
            if (value != 0L) Arrays.fill(data, value);
            array.longValues = data;
            array.size = count;
            array.next = count;
            array.hasIntegerKey = true;
        }
        return array;
    }
    /** Builds a packed primitive long[] array taking ownership of {@code data} (array_keys fast path). */
    static B1Array ofLongs(long[] data) {
        B1Array array = new B1Array(0);
        if (data.length > 0) {
            array.longValues = data;
            array.size = data.length;
            array.next = data.length;
            array.hasIntegerKey = true;
        }
        return array;
    }
    /** Builds a packed primitive double[] array filled with {@code count} copies of {@code value} (array_fill fast path). */
    public static B1Array filledDouble(int count, double value) {
        B1Array array = new B1Array(0);
        if (count > 0) {
            double[] data = new double[count];
            if (Double.doubleToRawLongBits(value) != 0L) Arrays.fill(data, value);
            array.doubleValues = data;
            array.size = count;
            array.next = count;
            array.hasIntegerKey = true;
        }
        return array;
    }
    /** Lightweight cursor-advanced view sharing a packed scalar backing array until either side mutates. */
    private B1Array(Object[] shared, long[] sharedLongs, double[] sharedDoubles, int size, long next, boolean hasInt, int cursor, boolean freeze) {
        this.values = shared;
        this.longValues = sharedLongs;
        this.doubleValues = sharedDoubles;
        this.size = size;
        this.next = next;
        this.hasIntegerKey = hasInt;
        this.cursor = cursor;
        this.sharedValues = true;
        this.frozen = freeze;
    }
    /** Restores a packed long[] array from a snapshot: takes ownership of the data. */
    void restorePackedLongs(long[] data, int count, long nextKey) {
        this.longValues = data;
        this.size = count;
        this.next = nextKey;
        this.hasIntegerKey = true;
        this.values = EMPTY;
        this.doubleValues = null;
    }
    /** Restores a packed double[] array from a snapshot: takes ownership of the data. */
    void restorePackedDoubles(double[] data, int count, long nextKey) {
        this.doubleValues = data;
        this.size = count;
        this.next = nextKey;
        this.hasIntegerKey = true;
        this.values = EMPTY;
        this.longValues = null;
    }
    private void ownValues() { if (sharedValues) cloneShared(); }
    private void cloneShared() {
        if (longValues != null) longValues = size == 0 ? null : longValues.clone();
        else if (doubleValues != null) doubleValues = size == 0 ? null : doubleValues.clone();
        else values = size == 0 ? EMPTY : values.clone();
        sharedValues = false;
        nextCursor = null;
    }
    private void promoteToObjects() {
        if (longValues != null) {
            Object[] objs = new Object[longValues.length];
            for (int i = 0; i < size; i++) objs[i] = B1Frame.boxLong(longValues[i]);
            values = objs;
            longValues = null;
            sharedValues = false;
            nextCursor = null;
        } else if (doubleValues != null) {
            Object[] objs = new Object[doubleValues.length];
            for (int i = 0; i < size; i++) objs[i] = doubleValues[i];
            values = objs;
            doubleValues = null;
            sharedValues = false;
            nextCursor = null;
        }
    }
    /** Builds a 1-element packed array (capacity >= 2 for immediate array_unshift) using ctx's small-array pool. */
    static B1Array variadic1(B1RequestContext ctx, Object extra0) {
        B1Array array = ctx.borrowSmallArray();
        array.values[0] = extra0;
        if (B1Object.retainCheck(extra0)) array.markCounted();
        array.size = 1;
        array.next = 1;
        array.hasIntegerKey = true;
        return array;
    }
    /** Advances cursor on a shared array: fast path returns cached frozen view in <= 28 B (C2 MaxInlineSize). */
    B1Array advanceCopy() {
        B1Array cached = nextCursor;
        if (cached != null && cached.cursor == (cursor < size ? cursor + 1 : cursor)) return cached;
        return advanceCopySlow();
    }
    private B1Array advanceCopySlow() {
        if (keys == null && !hasCounted) {
            int nextPos = cursor < size ? cursor + 1 : cursor;
            if (!frozen || sharedValues) {
                if (!frozen) sharedValues = true;
                B1Array view = new B1Array(values, longValues, doubleValues, size, next, hasIntegerKey, nextPos, true);
                nextCursor = view;
                return view;
            }
            return new B1Array(values, longValues, doubleValues, size, next, hasIntegerKey, nextPos, false);
        }
        B1Array copy = writable();
        if (copy.cursor < copy.size) copy.cursor++;
        return copy;
    }
    /** An empty array sized for string keys: stays unindexed (linear scan) when capacity <= SMALL_HASH_LIMIT. */
    static B1Array hashed(int capacity) {
        int cap = capacity <= 0 ? 4 : capacity;
        B1Array array = new B1Array(cap);
        array.keys = new Object[cap];
        if (cap > SMALL_HASH_LIMIT) {
            array.hashes = new int[cap];
            array.table = new int[tableSize(cap)];
        }
        return array;
    }
    /** An empty unindexed array for {@code capacity} distinct canonical keys added with {@link #appendDistinct}. */
    static B1Array unindexed(int capacity) {
        B1Array array = new B1Array(Math.max(capacity, 1));
        array.keys = new Object[array.values.length];
        return array;
    }
    /** Builds an unindexed scalar-only array directly from pre-sized key/value arrays (get_object_vars fast path). */
    static B1Array unindexedScalars(Object[] keys, Object[] values, int count, long next, boolean hasInt) {
        B1Array array = new B1Array(0);
        array.keys = keys;
        array.values = values;
        array.size = count;
        array.next = next;
        array.hasIntegerKey = hasInt;
        return array;
    }
    /** Adds an entry whose canonical key no entry has (the caller guarantees it); the array stays unindexed. */
    void appendDistinct(Object canonical, Object value) {
        if (table != null || keys == null) throw new IllegalStateException("appendDistinct on an indexed array");
        version++;
        if (size == values.length) grow();
        keys[size] = canonical;
        values[size] = value;
        if (B1Object.retainCheck(value)) markCounted();
        if (canonical instanceof Long n && (!hasIntegerKey || n >= next)) {
            next = n == Long.MAX_VALUE ? n : n + 1;
            hasIntegerKey = true;
        }
        size++;
    }
    /** Builds the hashes and the table of an unindexed array. */
    private void index() {
        if (frozen) throw new IllegalStateException("index of frozen array");
        hashes = new int[keys.length];
        for (int i = 0; i < size; i++) hashes[i] = hash(keys[i]);
        rehash(values.length);
    }
    private void indexIfNeeded() { if (keys != null && table == null) index(); }
    public int size() { return size; }
    public boolean hasLongs() { return longValues != null; }
    public boolean hasDoubles() { return doubleValues != null; }
    public long longAt(int i) { return longValues[i]; }
    public double doubleAt(int i) { return doubleValues[i]; }
    public Object keyAt(int i) { return keys == null ? B1Frame.boxLong(i) : keys[i]; }
    /** Compares keys at index i without boxing packed integer keys. */
    boolean sameKeyAt(B1Array other, int i) {
        if (keys == null) {
            return other.keys == null || (other.keys[i] instanceof Long n && n.longValue() == i);
        }
        Object k = keys[i];
        if (other.keys == null) return k instanceof Long n && n.longValue() == i;
        return k == other.keys[i] || k.equals(other.keys[i]);
    }
    /** Lean <= 35 B fast path (C2 MaxInlineSize). */
    public Object valueAt(int i) {
        if (values == EMPTY) return primitiveAt(i);
        Object v = values[i];
        return v instanceof B1Ref ? unboxRef(v) : v;
    }
    private static Object unboxRef(Object v) { return ((B1Ref) v).get(); }
    Object rawAt(int i) {
        return values == EMPTY ? primitiveAt(i) : values[i];
    }
    private Object primitiveAt(int i) {
        return longValues != null ? (Object) B1Frame.boxLong(longValues[i]) : (Object) doubleValues[i];
    }
    boolean frozen() { return frozen; }

    public static Object key(Object k) {
        if (k instanceof Long) return k;
        if (k instanceof B1Bytes s) return s.arrayKey();
        if (k == null) return B1Bytes.EMPTY;
        if (k instanceof String s) return B1Bytes.ofUtf8(s).arrayKey();
        if (k instanceof Boolean b) return b ? 1L : 0L;
        if (k instanceof Number n) return n.longValue();
        throw new IllegalArgumentException("Illegal offset type");
    }

    private static int hash(long n) {
        int h = (int)(n ^ (n >>> 32)) * 0x9E3779B9;
        return h ^ (h >>> 16);
    }
    private static int hash(Object canonical) {
        if (canonical instanceof B1Bytes b) return b.hashCode();
        if (canonical instanceof Long n) return hash(n.longValue());
        int h = canonical.hashCode() * 0x9E3779B9;
        return h ^ (h >>> 16);
    }

    /** The entry position of a canonical key, or -1. */
    int positionOf(Object canonical) { return position(canonical); }
    int positionLong(long k) { return position(k); }
    void replaceSlot(B1RequestContext ctx, int pos, Object owned) {
        if (values == EMPTY) promoteToObjects();
        ownValues();
        Object old = values[pos];
        values[pos] = owned;
        if (counted(owned)) markCounted();
        B1Object.release(ctx, old);
    }
    /** Fast sameAt for unboxed long key + long value (avoids CoW when unchanged). */
    boolean sameAtLong(long k, long value) {
        if (longValues != null) return k >= 0 && k < size && longValues[(int) k] == value;
        int pos = position(k);
        return pos >= 0 && values != EMPTY && values[pos] instanceof Long l && l.longValue() == value;
    }
    /** Fast sameAt for unboxed long key + double value (avoids CoW when unchanged). */
    boolean sameAtDouble(long k, double value) {
        if (doubleValues != null) return k >= 0 && k < size
                && Double.doubleToRawLongBits(doubleValues[(int) k]) == Double.doubleToRawLongBits(value);
        int pos = position(k);
        return pos >= 0 && values != EMPTY && values[pos] instanceof Double d
                && Double.doubleToRawLongBits(d.doubleValue()) == Double.doubleToRawLongBits(value);
    }
    /** True when key already exists at a non-reference slot holding the exact same object identity. */
    boolean sameAt(Object key, Object value) {
        if (value instanceof B1Ref) return false;
        int pos;
        if (key instanceof Long n) pos = position(n.longValue());
        else if (key instanceof B1Bytes b) pos = position(b.arrayKey());
        else return false;
        if (pos < 0) return false;
        if (values != EMPTY) return values[pos] == value;
        if (longValues != null) return value instanceof Long l && longValues[pos] == l.longValue();
        return doubleValues != null && value instanceof Double d
                && Double.doubleToRawLongBits(doubleValues[pos]) == Double.doubleToRawLongBits(d.doubleValue());
    }
    private int position(Object key) {
        if (key instanceof Long n) return position(n.longValue());
        if (table == null) {
            if (keys == null) return -1;
            if (size <= SMALL_HASH_LIMIT) return key instanceof B1Bytes b ? scanBytes(b) : scanOther(key);
            index();
        }
        if (key instanceof B1Bytes b) return positionBytes(b);
        return positionOther(key);
    }
    private int scanBytes(B1Bytes b) {
        Object[] ks = keys;
        int n = size;
        for (int i = 0; i < n; i++) {
            Object ki = ks[i];
            if (ki == b || (ki instanceof B1Bytes kb && b.sameKey(kb))) return i;
        }
        return -1;
    }
    private int scanLong(long k) {
        Object[] ks = keys;
        int n = size;
        for (int i = 0; i < n; i++) {
            if (ks[i] instanceof Long ln && ln.longValue() == k) return i;
        }
        return -1;
    }
    private int scanOther(Object key) {
        Object[] ks = keys;
        int n = size;
        for (int i = 0; i < n; i++) {
            if (key.equals(ks[i])) return i;
        }
        return -1;
    }
    private int positionBytes(B1Bytes b) {
        int[] tab = table;
        int h = b.hashCode();
        int mask = tab.length - 1;
        int s = h & mask;
        int e = tab[s];
        if (e == 0) return -1;
        int i = e - 1;
        if (keys[i] == b) return i;
        return positionBytesEqual(b, h, s, mask, i);
    }
    private int positionBytesProbe(B1Bytes b, int h, int s, int mask) {
        int[] tab = table;
        Object[] ks = keys;
        int[] hs = hashes;
        for (;; s = (s + 1) & mask) {
            int e = tab[s];
            if (e == 0) return -1;
            int i = e - 1;
            Object ki = ks[i];
            if (ki == b || (hs[i] == h && ki instanceof B1Bytes kb && b.equalsSameHash(kb))) return i;
        }
    }
    /** Fast array dim read for a primitive long key without boxing the key. */
    Object dimLong(B1RequestContext ctx, long k, boolean quiet) {
        int pos = position(k);
        return pos >= 0 ? valueAt(pos) : ctx.dimMissing(k, quiet);
    }
    /** Fast dim read for a long key without canonical Object dispatch. */
    Object getLongOrMissing(long k) {
        int pos = position(k);
        return pos < 0 ? MISSING : valueAt(pos);
    }
    /** Fast dim read for a boxed Long key: lean fast path (~48 B), hashed lookup outlined. */
    Object getLongObjOrMissing(Long key) {
        long k = key.longValue();
        int pos = keys == null ? (k >= 0 && k < size ? (int) k : -1) : positionHashedLongObj(key, k);
        return pos < 0 ? MISSING : valueAt(pos);
    }
    private int positionHashedLongObj(Long key, long k) {
        int[] tab = table;
        if (tab == null) return positionHashedLong(k);
        int h = hash(k), mask = tab.length - 1;
        int s = h & mask;
        int e = tab[s];
        if (e == 0) return -1;
        int i = e - 1;
        if (keys[i] == key) return i;
        if (keys[i] instanceof Long n && n.longValue() == k) return i;
        return positionHashedLongObjProbe(key, k, h, (s + 1) & mask, mask);
    }
    private int positionHashedLongObjProbe(Long key, long k, int h, int s, int mask) {
        int[] tab = table;
        Object[] ks = keys;
        int[] hs = hashes;
        for (;; s = (s + 1) & mask) {
            int e = tab[s];
            if (e == 0) return -1;
            int i = e - 1;
            Object ki = ks[i];
            if (ki == key || (hs[i] == h && ki instanceof Long ln && ln.longValue() == k)) return i;
        }
    }
    private Object getBytesSlow(B1RequestContext ctx, B1Bytes text, boolean quiet) {
        Object v = getBytesOrMissing(text);
        return v != MISSING ? v : ctx.dimMissing(text, quiet);
    }
    /** Fast dim read for a compile-time B1Bytes literal key: the position a preceding isset() or array_key_exists()
     * found for it (ctx's 1-entry lookup cache, a miss included), else an identity-first lookup. */
    Object dimBytes(B1RequestContext ctx, B1Bytes text, boolean quiet) {
        int pos = ctx.lastArray == this && ctx.lastKey == text && ctx.lastVersion == version ? ctx.lastPos
                : text.arrayKey == text ? positionBytesIdent(text) : positionBytesNonIdent(text);
        return pos >= 0 ? valueAt(pos) : ctx.dimMissing(text, quiet);
    }
    /** Lean identity-first lookup for compile-time literal B1Bytes keys (~58 B, avoids equalsSameHash IR on hit). */
    private int positionBytesIdent(B1Bytes b) {
        int[] tab = table;
        if (tab == null) return positionBytesUnindexed(b);
        int h = b.hashCode();
        int mask = tab.length - 1;
        int s = h & mask;
        int e = tab[s];
        if (e == 0) return -1;
        int i = e - 1;
        if (keys[i] == b) return i;
        return positionBytesEqual(b, h, s, mask, i);
    }
    /** Slot s holds entry i, whose key is not b itself: i when that key equals b, else the probe from slot s + 1. */
    private int positionBytesEqual(B1Bytes b, int h, int s, int mask, int i) {
        if (hashes[i] == h && keys[i] instanceof B1Bytes kb && b.equalsSameHash(kb)) return i;
        return positionBytesProbe(b, h, (s + 1) & mask, mask);
    }
    /** Fast array dim read for B1RequestContext.dim: 1-entry cache hit returns values[p] directly (zero extra inline depth). */
    Object dim(B1RequestContext ctx, Object key, boolean quiet) {
        if (key instanceof B1Bytes text) {
            if (ctx.lastArray == this && ctx.lastKey == text && ctx.lastVersion == version) {
                int p = ctx.lastPos;
                if (p >= 0 && values != EMPTY) {
                    Object v = values[p];
                    if (!(v instanceof B1Ref)) return v;
                }
                return p >= 0 ? valueAt(p) : ctx.dimMissing(key, quiet);
            }
            return getBytesSlow(ctx, text, quiet);
        }
        if (key instanceof Long n) {
            Object v = getLongObjOrMissing(n);
            return v != MISSING ? v : ctx.dimMissing(key, quiet);
        }
        return ctx.dimSlow(this, key, quiet);
    }
    /** Fast array_key_exists for a B1Bytes key: hits 1-entry lookup cache from preceding isset(), populates on miss. */
    boolean hasBytes(B1RequestContext ctx, B1Bytes b) {
        if (ctx.lastArray == this && ctx.lastKey == b && ctx.lastVersion == version) return ctx.lastPos >= 0;
        int pos = b.arrayKey == b ? positionBytesFast(b) : positionBytesNonIdent(b);
        if (pos >= 0 || b.arrayKey == b) {
            ctx.lastArray = this; ctx.lastKey = b; ctx.lastVersion = version; ctx.lastPos = pos;
        }
        return pos >= 0;
    }
    /** Fast isset($a[$b]) for a B1Bytes key: populates ctx's 1-entry lookup cache for hits and non-numeric misses. */
    boolean issetBytes(B1RequestContext ctx, B1Bytes b) {
        int pos = b.arrayKey == b ? positionBytesFast(b) : positionBytesNonIdent(b);
        if (pos >= 0 || b.arrayKey == b) {
            ctx.lastArray = this; ctx.lastKey = b; ctx.lastVersion = version; ctx.lastPos = pos;
        }
        if (pos < 0) return false;
        if (values != EMPTY) {
            Object v = values[pos];
            return !(v instanceof B1Ref) ? v != null : unboxRef(v) != null;
        }
        return true;
    }
    private int positionBytesFast(B1Bytes b) {
        int[] tab = table;
        if (tab == null) return positionBytesUnindexed(b);
        int h = b.hashCode();
        int mask = tab.length - 1;
        int s = h & mask;
        int e = tab[s];
        if (e == 0) return -1;
        int i = e - 1;
        Object ki = keys[i];
        if (ki == b || (hashes[i] == h && ki instanceof B1Bytes kb && b.equalsSameHash(kb))) return i;
        return positionBytesProbe(b, h, (s + 1) & mask, mask);
    }
    private int positionBytesUnindexed(B1Bytes b) {
        if (keys == null) return -1;
        if (size <= SMALL_HASH_LIMIT) return scanBytes(b);
        index();
        return positionBytes(b);
    }
    private int positionBytesNonIdent(B1Bytes b) {
        Object canonical = b.arrayKey();
        return canonical == b ? positionBytesFast(b) : position(((Long) canonical).longValue());
    }
    /** Fast dim read for a B1Bytes key: skips canonical instanceof dispatch when key is non-numeric. */
    Object getBytesOrMissing(B1Bytes b) {
        Object canonical = b.arrayKey();
        int pos = canonical == b
                ? (table != null ? positionBytes(b) : positionBytesUnindexed(b))
                : position(((Long) canonical).longValue());
        return pos < 0 ? MISSING : valueAt(pos);
    }
    private int positionOther(Object key) {
        int h = hash(key), mask = table.length - 1;
        for (int s = h & mask;; s = (s + 1) & mask) {
            int e = table[s];
            if (e == 0) return -1;
            int i = e - 1;
            if (hashes[i] == h && key.equals(keys[i])) return i;
        }
    }
    /** Packed fast path kept <= 21 B (C2 MaxInlineSize); hashed integer lookup outlined. */
    private int position(long k) {
        if (keys == null) return k >= 0 && k < size ? (int) k : -1;
        return positionHashedLong(k);
    }
    private int positionHashedLong(long k) {
        int[] tab = table;
        if (tab == null) {
            if (size <= SMALL_HASH_LIMIT) return scanLong(k);
            index();
            tab = table;
        }
        int h = hash(k), mask = tab.length - 1;
        int s = h & mask;
        int e = tab[s];
        if (e == 0) return -1;
        int i = e - 1;
        if (hashes[i] == h && keys[i] instanceof Long ln && ln.longValue() == k) return i;
        return positionHashedLongProbe(k, h, s, mask);
    }
    private int positionHashedLongProbe(long k, int h, int s, int mask) {
        int[] tab = table;
        Object[] ks = keys;
        int[] hs = hashes;
        for (;; s = (s + 1) & mask) {
            int e = tab[s];
            if (e == 0) return -1;
            int i = e - 1;
            if (hs[i] == h && ks[i] instanceof Long ln && ln.longValue() == k) return i;
        }
    }

    /** Fast ++$a[$k] / --$a[$k] in place on a unique array holding a non-overflowing Long (no B1Ref boxing). */
    Object incrementInPlace(B1RequestContext ctx, Object key, boolean up, boolean prefix) {
        int pos;
        if (key instanceof B1Bytes b) {
            if (ctx.lastArray == this && ctx.lastKey == b && ctx.lastVersion == version) {
                pos = ctx.lastPos;
            } else {
                Object canonical = b.arrayKey();
                if (canonical == b) {
                    pos = table != null ? positionBytes(b) : positionBytesUnindexed(b);
                } else pos = position(((Long) canonical).longValue());
            }
        } else if (key instanceof Long n) {
            pos = position(n.longValue());
        } else return MISSING;
        if (pos < 0) return MISSING;
        if (values == EMPTY) return incrementInPlacePrimitive(pos, up, prefix);
        Object raw = values[pos];
        if (raw instanceof Long old) {
            long x = old;
            if (up ? x == Long.MAX_VALUE : x == Long.MIN_VALUE) return MISSING;
            ownValues();
            Long next = B1Frame.boxLong(up ? x + 1L : x - 1L);
            values[pos] = next;
            return prefix ? next : old;
        }
        return MISSING;
    }
    private Object incrementInPlacePrimitive(int pos, boolean up, boolean prefix) {
        if (longValues == null) return MISSING;
        long x = longValues[pos];
        if (up ? x == Long.MAX_VALUE : x == Long.MIN_VALUE) return MISSING;
        ownValues();
        long next = up ? x + 1L : x - 1L;
        longValues[pos] = next;
        return B1Frame.boxLong(prefix ? next : x);
    }
    public boolean contains(Object k) { return position(key(k)) >= 0; }
    public boolean contains(long k) { return position(k) >= 0; }
    public Object get(long k) {
        int pos = position(k);
        return pos < 0 ? null : valueAt(pos);
    }
    /** The element of an integer key as stored (a reference element is its B1Ref), or null when absent. */
    Object rawGet(long k) {
        int pos = position(k);
        return pos < 0 ? null : rawAt(pos);
    }
    public Object get(Object k) {
        int pos = position(key(k));
        return pos < 0 ? null : valueAt(pos);
    }
    /** The element of a key as stored (a reference element is its B1Ref), or {@link #MISSING}. */
    Object rawOrMissing(Object canonical) {
        int pos = position(canonical);
        return pos < 0 ? MISSING : rawAt(pos);
    }
    /** One probe for isset/dim/array_key_exists: the value of a canonical key, or {@link #MISSING}. */
    public Object getOrMissing(Object canonical) {
        int pos = position(canonical);
        return pos < 0 ? MISSING : valueAt(pos);
    }

    private void appendLongFast(long value) {
        if (size == longValues.length) {
            longValues = Arrays.copyOf(longValues, Math.max(4, size + (size >> 1)));
            sharedValues = false;
            nextCursor = null;
        } else ownValues();
        longValues[size++] = value;
        hasIntegerKey = true;
        next++;
    }
    private void appendDoubleFast(double value) {
        if (size == doubleValues.length) {
            doubleValues = Arrays.copyOf(doubleValues, Math.max(4, size + (size >> 1)));
            sharedValues = false;
            nextCursor = null;
        } else ownValues();
        doubleValues[size++] = value;
        hasIntegerKey = true;
        next++;
    }
    public B1Array appendLong(B1RequestContext ctx, long value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        if (longValues != null && next == size) { appendLongFast(value); return this; }
        if (size == 0 && keys == null && values == EMPTY && doubleValues == null && next == 0) {
            longValues = new long[4];
            longValues[0] = value;
            size = 1; next = 1; hasIntegerKey = true;
            return this;
        }
        return append(ctx, Long.valueOf(value));
    }
    public B1Array appendDouble(B1RequestContext ctx, double value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        if (doubleValues != null && next == size) { appendDoubleFast(value); return this; }
        if (size == 0 && keys == null && values == EMPTY && longValues == null && next == 0) {
            doubleValues = new double[4];
            doubleValues[0] = value;
            size = 1; next = 1; hasIntegerKey = true;
            return this;
        }
        return append(ctx, Double.valueOf(value));
    }
    public B1Array putLong(B1RequestContext ctx, long k, long value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        if (longValues != null) {
            if (k >= 0 && k < size) { ownValues(); longValues[(int) k] = value; return this; }
            if (k == size && next <= k) { appendLongFast(value); return this; }
        } else if (k == 0 && size == 0 && keys == null && values == EMPTY && doubleValues == null && next <= 0) {
            longValues = new long[4];
            longValues[0] = value;
            size = 1; next = 1; hasIntegerKey = true;
            return this;
        }
        return put(ctx, k, Long.valueOf(value));
    }
    public B1Array putDouble(B1RequestContext ctx, long k, double value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        if (doubleValues != null) {
            if (k >= 0 && k < size) { ownValues(); doubleValues[(int) k] = value; return this; }
            if (k == size && next <= k) { appendDoubleFast(value); return this; }
        } else if (k == 0 && size == 0 && keys == null && values == EMPTY && longValues == null && next <= 0) {
            doubleValues = new double[4];
            doubleValues[0] = value;
            size = 1; next = 1; hasIntegerKey = true;
            return this;
        }
        return put(ctx, k, Double.valueOf(value));
    }
    public B1Array append(B1RequestContext ctx, Object value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        if (longValues != null) {
            if (value instanceof Long n && next == size) { appendLongFast(n.longValue()); return this; }
            promoteToObjects();
        } else if (doubleValues != null) {
            if (value instanceof Double d && next == size) { appendDoubleFast(d.doubleValue()); return this; }
            promoteToObjects();
        }
        if (keys == null && next == size) {
            if (size == values.length) grow();
            else ownValues();
            values[size++] = value;
            if (B1Object.retainCheck(value)) markCounted();
            hasIntegerKey = true;
            next++;
            return this;
        }
        return put(ctx, appendKey(ctx), value);
    }
    long appendKey(B1RequestContext ctx) {
        if (next == Long.MAX_VALUE && contains(next))
            throw ctx.error("Error", OCCUPIED);
        return next;
    }
    private void grow() {
        if (size != values.length) return;
        int capacity = Math.max(4, size + (size >> 1));
        values = Arrays.copyOf(values, capacity);
        sharedValues = false;
        nextCursor = null;
        if (keys != null) {
            keys = Arrays.copyOf(keys, capacity);
            if (table != null) {
                hashes = Arrays.copyOf(hashes, capacity);
                if (table.length < capacity * 2) rehash(capacity);
            }
        }
    }
    private static int tableSize(int capacity) {
        int n = Integer.highestOneBit(Math.max(4, capacity) * 2 - 1) << 1;
        return Math.max(8, n);
    }
    private void rehash(int capacity) {
        int[] slots = new int[tableSize(capacity)];
        int mask = slots.length - 1;
        for (int i = 0; i < size; i++) {
            int s = hashes[i] & mask;
            while (slots[s] != 0) s = (s + 1) & mask;
            slots[s] = i + 1;
        }
        table = slots;
    }
    private void link(int i) {
        int mask = table.length - 1, s = hashes[i] & mask;
        while (table[s] != 0) s = (s + 1) & mask;
        table[s] = i + 1;
    }
    /** Converts a packed array to the keyed layout (stays unindexed while size < SMALL_HASH_LIMIT). */
    private void hashed() {
        promoteToObjects();
        int capacity = values.length > 0 ? values.length : 4;
        if (values.length < capacity || sharedValues) { values = Arrays.copyOf(values, capacity); sharedValues = false; }
        nextCursor = null;
        keys = new Object[capacity];
        for (int i = 0; i < size; i++) keys[i] = B1Frame.boxLong(i);
        if (size >= SMALL_HASH_LIMIT) index();
    }

    public B1Array put(B1RequestContext ctx, Object k, Object value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        Object canonical = ctx == null ? key(k) : ctx.arrayKey(k);
        if (longValues != null || doubleValues != null) {
            if (canonical instanceof Long n) return put(ctx, n.longValue(), value);
            promoteToObjects();
        }
        int pos = position(canonical);
        if (pos < 0) pos = insert(canonical);
        ownValues();
        Object old = values[pos];
        if (old instanceof B1Ref ref) { ref.set(ctx,value); return this; }
        values[pos] = value;
        if (B1Object.retainCheck(value)) markCounted();
        B1Object.release(ctx, old);
        return this;
    }
    /** Writes key => value and returns the stored (possibly coerced through a typed B1Ref) value. */
    public Object putValue(B1RequestContext ctx, Object k, Object value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        Object canonical = ctx == null ? key(k) : ctx.arrayKey(k);
        if (longValues != null || doubleValues != null) {
            if (canonical instanceof Long n) { put(ctx, n.longValue(), value); return value; }
            promoteToObjects();
        }
        int pos = position(canonical);
        if (pos < 0) pos = insert(canonical);
        ownValues();
        Object old = values[pos];
        if (old instanceof B1Ref ref) return ref.setValue(ctx, value);
        values[pos] = value;
        if (B1Object.retainCheck(value)) markCounted();
        B1Object.release(ctx, old);
        return value;
    }
    /** Fast replace of an owned element on an already-packed Object[] unique array (nextPropertyDimSlot fast path). */
    void replacePackedSlot(B1RequestContext ctx, int pos, Object owned) {
        ownValues();
        nextCursor = null;
        Object old = values[pos];
        values[pos] = owned;
        if (counted(owned)) markCounted();
        B1Object.release(ctx, old);
    }
    /** put() with an integer key, without boxing it on packed arrays (compact fast path for C2 inlining). */
    public B1Array put(B1RequestContext ctx, long k, Object value) {
        if (!frozen && keys == null && !sharedValues && values != EMPTY && k >= 0 && k < size) {
            int idx = (int) k;
            Object old = values[idx];
            if (!(old instanceof B1Ref)) {
                nextCursor = null;
                values[idx] = value;
                if (B1Object.retainCheck(value)) markCounted();
                B1Object.release(ctx, old);
                return this;
            }
        }
        return putLongSlow(ctx, k, value);
    }
    B1Array putLongSlow(B1RequestContext ctx, long k, Object value) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        if (keys == null && !sharedValues && values != EMPTY && k >= 0) {
            if (k == size && size < values.length) {
                nextCursor = null;
                values[size++] = value;
                if (B1Object.retainCheck(value)) markCounted();
                if (!hasIntegerKey || k >= next) { next = k == Long.MAX_VALUE ? k : k + 1; hasIntegerKey = true; }
                return this;
            }
            if (k < size) {
                int idx = (int) k;
                Object old = values[idx];
                if (!(old instanceof B1Ref)) {
                    nextCursor = null;
                    values[idx] = value;
                    if (B1Object.retainCheck(value)) markCounted();
                    B1Object.release(ctx, old);
                    return this;
                }
            }
        }
        if (longValues != null) {
            if (value instanceof Long n) {
                if (k >= 0 && k < size) { ownValues(); longValues[(int) k] = n.longValue(); return this; }
                if (k == size && next <= k) { appendLongFast(n.longValue()); return this; }
            }
            promoteToObjects();
        } else if (doubleValues != null) {
            if (value instanceof Double d) {
                if (k >= 0 && k < size) { ownValues(); doubleValues[(int) k] = d.doubleValue(); return this; }
                if (k == size && next <= k) { appendDoubleFast(d.doubleValue()); return this; }
            }
            promoteToObjects();
        }
        int pos = position(k);
        if (pos < 0) {
            if (keys == null && k == size && next <= k) return append(ctx, value);
            pos = insert(k);
        }
        ownValues();
        Object old = values[pos];
        if (old instanceof B1Ref ref) { ref.set(ctx,value); return this; }
        values[pos] = value;
        if (B1Object.retainCheck(value)) markCounted();
        B1Object.release(ctx, old);
        return this;
    }
    /** Adds an absent canonical key with a null value; returns its position. */
    private int insert(Object canonical) {
        version++;
        grow();
        boolean integer = canonical instanceof Long;
        long n = integer ? (Long) canonical : 0;
        if (keys == null && !(integer && n == size)) hashed();
        if (keys != null) {
            if (table == null) {
                if (size < SMALL_HASH_LIMIT) {
                    keys[size] = canonical;
                } else {
                    index();
                    keys[size] = canonical;
                    hashes[size] = hash(canonical);
                    link(size);
                }
            } else {
                keys[size] = canonical;
                hashes[size] = hash(canonical);
                link(size);
            }
        }
        if (integer && (!hasIntegerKey || n >= next)) {
            next = n == Long.MAX_VALUE ? n : n + 1;
            hasIntegerKey = true;
        }
        return size++;
    }

    /** ZEND_ADD_ARRAY_UNPACK ({@code [...$source]}): int keys renumbered, string keys kept/overwritten,
     * references preserved from arrays; Traversables iterated with int|string key validation. */
    public B1Array unpack(B1RequestContext ctx, Object source) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        if (source instanceof B1Array items) {
            boolean packed = items.packed();
            for (int p = 0; p < items.size(); p++) {
                Object raw = items.rawAt(p);
                Object elem = raw instanceof B1Ref ref && ref.reference() && ref.shared() ? ref : items.valueAt(p);
                if (packed) append(ctx, elem);
                else {
                    Object key = items.keys[p];
                    if (key instanceof Long) append(ctx, elem);
                    else putInit(ctx, key, elem);
                }
            }
            return this;
        }
        return unpackTraversable(ctx, source);
    }
    private B1Array unpackTraversable(B1RequestContext ctx, Object source) {
        if (!(source instanceof B1Object obj) || !ctx.instanceOf(obj, "traversable")) {
            throw ctx.error(source instanceof B1Object || source instanceof B1Closure ? "TypeError" : "Error",
                    "Only arrays and Traversables can be unpacked, " + ctx.typeName(source) + " given");
        }
        Object cursor = B1IteratorCursor.of(ctx, obj);
        Throwable pending = null;
        try {
            while (true) {
                Object val = B1Frame.nextValue(ctx, cursor);
                if (val == B1Frame.UNDEF) break;
                Object key = B1Frame.currentKey(ctx, cursor);
                if (!(key instanceof Long || key instanceof B1Bytes || key instanceof String)) {
                    throw ctx.error("Error", "Keys must be of type int|string during array unpacking");
                }
                Object canonical = ctx.arrayKey(key);
                if (canonical instanceof Long) append(ctx, val);
                else putInit(ctx, canonical, val);
            }
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = B1Thrown.released(ctx, cursor, pending);
        B1Thrown.propagate(pending);
        return this;
    }

    /** ZEND_ADD_ARRAY_ELEMENT with a key: a duplicate key replaces the earlier element, reference or not,
     * so neither a reference in a reference nor a write through the earlier alias is made. */
    public B1Array putInit(B1RequestContext ctx, Object k, Object value) {
        if (longValues != null || doubleValues != null) promoteToObjects();
        Object canonical = ctx.arrayKey(k);
        int pos = position(canonical);
        if (pos < 0) return put(ctx, canonical, value);
        ownValues();
        Object old = values[pos];
        values[pos] = B1Object.retain(value);
        if (counted(value)) markCounted();
        B1Object.release(ctx, old);
        return this;
    }

    public int gcCount() { return frozen ? -1 : owners; }
    public void gcEdges(java.util.function.Consumer<Object> visit) {
        if (!hasCounted) return;
        for (int i = 0; i < size; i++) visit.accept(values[i]);
    }
    void retain() { if (!frozen) owners++; }
    /** Kept <= 35 B (C2 MaxInlineSize): frozen, scalar-only, or already-buffered live arrays return inline. */
    void release(B1RequestContext ctx) {
        if (frozen || (--owners > 0 && !trackDrop)) return;
        released(ctx);
    }
    private void released(B1RequestContext ctx) {
        int remaining = owners;
        if (remaining != 0) {
            if (gcState >= 0 && ctx != null) ctx.cycles.dropped(ctx, this, remaining);
            return;
        }
        if (gcState != 0 && ctx != null) ctx.cycles.dropped(ctx, this, 0);
        if (hasCounted) {
            clear(ctx);
            if (ctx != null && keys == null && values.length >= 2 && values.length <= 4 && !sharedValues && !frozen
                    && gcState == 0 && walks == null && comparing == 0) {
                size = 0; next = 0; cursor = 0; version++;
                hasIntegerKey = false; hasCounted = false; trackDrop = false; holes = false; nextCursor = null; owners = 1;
                ctx.recycleSmallArray(this);
            }
            return;
        }
        if (ctx != null && keys == null && values.length >= 2 && values.length <= 4 && !sharedValues && !frozen
                && walks == null && comparing == 0) {
            for (int i = 0; i < size; i++) values[i] = null;
            size = 0; next = 0; cursor = 0; version++;
            hasIntegerKey = false; hasCounted = false; trackDrop = false; holes = false; nextCursor = null; owners = 1;
            ctx.recycleSmallArray(this);
        }
    }
    /** The array has one owner and is not a shared literal: a write needs no separation. */
    boolean unique() { return !frozen && owners == 1; }
    /** Uniquely owned and holds only uncounted scalars (cannot trigger destructors or reference aliasing). */
    boolean uniqueScalar() { return !frozen && owners == 1 && !hasCounted; }
    void clear(B1RequestContext ctx) {
        version++;
        if (!hasCounted) {
            if (sharedValues) { values = EMPTY; sharedValues = false; }
            nextCursor = null;
            longValues = null; doubleValues = null;
            size = 0;
            keys = null; hashes = null; table = null;
            return;
        }
        nextCursor = null;
        Throwable pending = null;
        for (int i = 0; i < size; i++) {
            Object item = values[i];
            values[i] = null;
            if (!counted(item)) continue;
            try { B1Object.release(ctx, item); }
            catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        size = 0;
        // Unreachable from PHP now (its last owner left, or the collector found it garbage): drop the hash layout.
        keys = null; hashes = null; table = null;
        B1Thrown.propagate(pending);
    }
    B1Array snapshot(java.util.IdentityHashMap<B1Array,B1Array> copies) {
        if (frozen && !sharedValues) return this;
        B1Array existing = copies.get(this);
        if (existing != null) return existing;
        B1Array copy = copyShape();
        copies.put(this,copy);
        if (copy.keys != null) for (int i = 0; i < size; i++)
            if (copy.keys[i] instanceof B1Bytes b) copy.keys[i] = b.sealedKey();
        if (longValues == null && doubleValues == null) {
            for (int i = 0; i < size; i++) copy.values[i] = B1Snapshot.pure(values[i],copies);
        }
        copy.settle();
        copy.frozen = true;
        return copy;
    }
    /** define()'s copy_constant_array: references become their values, so a constant holds no live alias. The
     * copy is immutable like the constant (frozen); a write to a variable holding it separates. */
    B1Array constantCopy(B1RequestContext ctx, java.util.Set<B1Array> path) {
        if (frozen && !sharedValues) return this;
        if (!path.add(this)) throw ctx.error("ValueError","define(): Argument #2 ($value) cannot be a recursive array");
        B1Array copy = copyShape();
        if (copy.keys != null) for (int i = 0; i < size; i++)
            if (copy.keys[i] instanceof B1Bytes b) copy.keys[i] = b.sealedKey();
        if (longValues == null && doubleValues == null) {
            for (int i = 0; i < size; i++) {
                Object value = values[i] instanceof B1Ref ref ? ref.get() : values[i];
                if (value instanceof B1Bytes b) value = b.sealed();
                else if (value instanceof B1Array nested) value = nested.constantCopy(ctx,path);
                else if (value instanceof B1Object || value instanceof B1Closure) throw ctx.unsupported("objects in constants");
                // a frozen copy holds its elements uncounted: a counted resource can't be one
                else if (value instanceof pl.codeloom.php.core.PhpResource) throw ctx.unsupported("resources in array constants");
                copy.values[i] = value;
            }
        }
        path.remove(this);
        copy.settle();
        copy.frozen = true;
        return copy;
    }
    B1Array writable() {
        if (!frozen && owners == 1) return this;
        return mutableCopy();
    }

    boolean hasCounted() { return hasCounted; }
    boolean hasWalks() { return walks != null; }
    boolean hasIntegerKey() { return hasIntegerKey; }

    B1Array mutableCopy() {
        return mutableCopy(0);
    }

    B1Array mutableCopy(int extra) {
        B1Array copy = copyShape(extra);
        if (walks != null) copyWalks(copy);
        if (!hasCounted) {
            if (longValues == null && doubleValues == null && size > 0) System.arraycopy(values, 0, copy.values, 0, size);
            return copy;
        }
        boolean anyCounted = false;
        for (int i = 0; i < size; i++) {
            Object v = values[i] instanceof B1Ref ref && !ref.shared() ? ref.get() : values[i];
            if (B1Object.retainCheck(v)) anyCounted = true;
            copy.values[i] = v;
        }
        copy.hasCounted = anyCounted;
        copy.trackDrop = anyCounted;
        return copy;
    }

    private B1Array copyShape() {
        return copyShape(0);
    }

    private B1Array copyShape(int extra) {
        int cap = size + Math.max(0, extra);
        B1Array copy = new B1Array(0);
        if (size == 0) {
            copy.values = cap == 0 ? EMPTY : new Object[cap];
        } else if (longValues != null) {
            copy.longValues = Arrays.copyOf(longValues, cap);
        } else if (doubleValues != null) {
            copy.doubleValues = Arrays.copyOf(doubleValues, cap);
        } else {
            copy.values = new Object[cap];
        }
        copy.size = size;
        copy.holes = holes;
        copy.next = next;
        copy.cursor = cursor;
        copy.hasIntegerKey = hasIntegerKey;
        copy.hasCounted = hasCounted;
        copy.trackDrop = hasCounted;
        if (size > 0 && keys != null) {
            copy.keys = Arrays.copyOf(keys, cap);
            if (table != null && size > SMALL_HASH_LIMIT) {
                copy.hashes = Arrays.copyOf(hashes, cap);
                int ideal = tableSize(Math.max(size, 4));
                int target = Math.max(cap, size);
                if (table.length >= tableSize(target) && table.length <= ideal * 2) {
                    copy.table = table.clone();
                } else {
                    copy.rehash(target);
                }
            }
        }
        return copy;
    }

    B1Ref reference(B1RequestContext ctx, Object key) {
        promoteToObjects();
        Object canonical = key(key);
        int pos = position(canonical);
        if (pos < 0) { put(ctx,canonical,null); pos = size - 1; }
        ownValues();
        if (values[pos] instanceof B1Ref ref) return ref;
        B1Ref ref = new B1Ref();
        ref.set(ctx,values[pos]);
        B1Object.release(ctx,values[pos]);
        values[pos] = ref;
        markCounted();
        return ref;
    }

    Object current() { return cursor < size ? valueAt(cursor) : false; }
    Object currentKey() { return cursor < size ? keyAt(cursor) : null; }
    Object rewind() { cursor = 0; return current(); }
    Object advance() { if (cursor < size) cursor++; return current(); }
    Object pop(B1RequestContext ctx) {
        if (size == 0) return null;
        int last = size - 1;
        Object result = B1Object.retain(valueAt(last));
        if (keys == null) {
            // zend_hash_packed_del_val on the tail: array_pop then resets the next free key.
            if (last == next - 1) next = last;
        } else if (keys[last] instanceof Long n && (n == next-1 || n == Long.MAX_VALUE)) next = n;
        removeAt(ctx,last); cursor = 0;
        return result;
    }
    void sortKeys(B1RequestContext ctx,Object flags) {
        if (keys == null) { cursor = 0; return; }
        version++;
        indexIfNeeded();
        Integer[] order = new Integer[size];
        for (int i = 0; i < size; i++) order[i] = i;
        Object[] current = keys;
        Arrays.sort(order,(a,b) -> Long.compare((long)ctx.castLong(current[a]),(long)ctx.castLong(current[b])));
        Object[] orderedValues = new Object[values.length], orderedKeys = new Object[keys.length];
        int[] orderedHashes = new int[hashes.length];
        for (int i = 0; i < size; i++) {
            orderedValues[i] = values[order[i]];
            orderedKeys[i] = keys[order[i]];
            orderedHashes[i] = hashes[order[i]];
        }
        values = orderedValues; keys = orderedKeys; hashes = orderedHashes;
        rehash(values.length);
        cursor = 0;
    }

    /** Reorders the entries in place (sort(), asort(), ksort(), usort()...): the new i-th entry is the old
     * order[i]-th. renumber drops the keys for 0..n-1 (sort, rsort, usort, shuffle make a list). Element
     * references move with their entries; the internal pointer is reset. */
    void reorder(int[] order, boolean renumber) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        version++;
        // zend_hash_sort and php_array_data_shuffle close the holes
        holes = false;
        if (!renumber && keys == null) {
            // a packed array whose keys move with their values (asort, natsort): its keys become explicit
            boolean identity = true;
            for (int i = 0; i < size && identity; i++) identity = order[i] == i;
            if (identity) { cursor = 0; return; }
            hashed();
        }
        if (longValues != null) {
            long[] reordered = new long[longValues.length];
            for (int i = 0; i < size; i++) reordered[i] = longValues[order[i]];
            longValues = reordered;
            sharedValues = false;
            nextCursor = null;
            next = size; hasIntegerKey = size > 0; cursor = 0;
            return;
        }
        if (doubleValues != null) {
            double[] reordered = new double[doubleValues.length];
            for (int i = 0; i < size; i++) reordered[i] = doubleValues[order[i]];
            doubleValues = reordered;
            sharedValues = false;
            nextCursor = null;
            next = size; hasIntegerKey = size > 0; cursor = 0;
            return;
        }
        Object[] reordered = new Object[values.length];
        for (int i = 0; i < size; i++) reordered[i] = values[order[i]];
        values = reordered;
        sharedValues = false;
        nextCursor = null;
        if (renumber) {
            keys = null; hashes = null; table = null;
            next = size;
            hasIntegerKey = size > 0;
        } else if (keys != null) {
            Object[] reorderedKeys = new Object[keys.length];
            for (int i = 0; i < size; i++) reorderedKeys[i] = keys[order[i]];
            keys = reorderedKeys;
            if (hashes != null) {
                int[] reorderedHashes = new int[hashes.length];
                for (int i = 0; i < size; i++) reorderedHashes[i] = hashes[order[i]];
                hashes = reorderedHashes;
                rehash(values.length);
            }
        }
        cursor = 0;
    }
    /** array_multisort's restructuring in place: the new i-th entry is the old order[i]-th, integer keys renumbered
     * from 0 and string keys kept (packed when none is left), the next free key the size, the pointer reset. */
    void multisorted(int[] order) {
        if (frozen) throw new IllegalStateException("Write to frozen literal");
        version++;
        promoteToObjects();
        holes = false;
        Object[] reordered = new Object[values.length];
        for (int i = 0; i < size; i++) reordered[i] = values[order[i]];
        values = reordered;
        sharedValues = false;
        nextCursor = null;
        if (keys != null) {
            Object[] reorderedKeys = new Object[keys.length];
            boolean strings = false;
            long n = 0;
            for (int i = 0; i < size; i++) {
                Object key = keys[order[i]];
                strings |= !(key instanceof Long);
                reorderedKeys[i] = key instanceof Long ? (Object) n++ : key;
            }
            if (!strings) { keys = null; hashes = null; table = null; }
            else {
                keys = reorderedKeys;
                if (size > SMALL_HASH_LIMIT) {
                    hashes = new int[keys.length];
                    for (int i = 0; i < size; i++) hashes[i] = hash(keys[i]);
                    rehash(values.length);
                } else {
                    hashes = null;
                    table = null;
                }
            }
        }
        next = size;
        hasIntegerKey = size > 0;
        cursor = 0;
    }
    /** The internal pointer (current(), next(), end()...): a position, size past the end. */
    int cursor() { return cursor; }
    void cursor(int position) { cursor = position; }
    boolean hasHoles() { return holes; }
    void restoreMeta(long nextKey, int cursor, boolean holes) {
        this.next = nextKey;
        this.cursor = cursor;
        this.holes = holes;
    }
    void releaseBootstrapAlloc() { --owners; }

    /**
     * php-src's HashTableIterator of a builtin that walks an array by position (php_array_walk). Every array it runs
     * over keeps its own position: the walked one, and each duplicate separated from it meanwhile (a copy-on-write
     * of the walked array inside the callback, zend_array_dup_ht_iterators). Deleting an element before a position
     * moves it back, so it keeps naming the same next element (zend_hash_iterators_update: positions here are dense,
     * php-src's step to the next live bucket is the shift down).
     */
    static final class Iteration {
        private final java.util.ArrayList<B1Array> holders = new java.util.ArrayList<>(2);
        /** This iteration's position in array, or -1 when array holds none. */
        int position(B1Array array) {
            for (Walk w = array.walks; w != null; w = w.next) if (w.owner == this) return w.pos;
            return -1;
        }
        void position(B1Array array, int pos) {
            for (Walk w = array.walks; w != null; w = w.next) {
                if (w.owner == this) { w.pos = pos; return; }
            }
            array.walks = new Walk(this, pos, array.walks);
            holders.add(array);
        }
        /** zend_hash_remove_iterator_copies: only array keeps its position. */
        void keepOnly(B1Array array) {
            for (int i = 0; i < holders.size(); i++) if (holders.get(i) != array) holders.get(i).unwalk(this);
            holders.clear();
            if (position(array) >= 0) holders.add(array);
        }
        /** zend_hash_iterator_del. */
        void close() {
            for (int i = 0; i < holders.size(); i++) holders.get(i).unwalk(this);
            holders.clear();
        }
    }
    private static final class Walk {
        final Iteration owner;
        int pos;
        Walk next;
        Walk(Iteration owner, int pos, Walk next) { this.owner = owner; this.pos = pos; this.next = next; }
    }
    private void unwalk(Iteration owner) {
        Walk previous = null;
        for (Walk w = walks; w != null; previous = w, w = w.next) {
            if (w.owner != owner) continue;
            if (previous == null) walks = w.next; else previous.next = w.next;
            return;
        }
    }
    private void copyWalks(B1Array copy) {
        for (Walk w = walks; w != null; w = w.next) {
            copy.walks = new Walk(w.owner, w.pos, copy.walks);
            w.owner.holders.add(copy);
        }
    }
    /** The element at removed is gone: the positions past it move back. */
    private void walkRemoved(int removed) {
        for (Walk w = walks; w != null; w = w.next) if (w.pos > removed) w.pos--;
    }
    /** An element is prepended (zend_hash_iterators_advance): the positions keep naming their elements. */
    private void walkUnshifted() {
        for (Walk w = walks; w != null; w = w.next) w.pos++;
    }
    /** Takes back {@link #walkUnshifted} before unshift retries (a primitive array promoted to objects). */
    private void walkShifted() {
        for (Walk w = walks; w != null; w = w.next) w.pos--;
    }
    /**
     * array_shift / array_unshift give the variable a new array where php-src rebuilds the same table in place: the
     * walks over source go on over this array, their positions following the elements (shift removes the first,
     * unshift prepends count).
     */
    void inheritWalks(B1Array source, boolean shifted, int count) {
        for (Walk w = source.walks; w != null; w = w.next) {
            int pos = shifted ? (w.pos > 0 ? w.pos - 1 : 0) : w.pos + count;
            w.owner.position(this, pos);
        }
    }
    boolean walked() { return walks != null; }

    public void remove(B1RequestContext ctx, Object key) {
        if (frozen) throw new IllegalStateException("Write to frozen array");
        int pos = position(key(key));
        if (pos >= 0) removeAt(ctx, pos);
    }
    void removeCanonical(B1RequestContext ctx, Object canonical) {
        if (frozen) throw new IllegalStateException("Write to frozen array");
        int pos = position(canonical);
        if (pos >= 0) removeAt(ctx, pos);
    }
    /** Fast unset($a[$k]) for an unboxed long key: O(1) tail pop on packed arrays without boxing or arrayKey(). */
    void removeLong(B1RequestContext ctx, long k) {
        if (frozen) throw new IllegalStateException("Write to frozen array");
        int last = size - 1;
        if (keys == null && k == last && last >= 0 && values != EMPTY && !sharedValues && walks == null) {
            version++;
            Object old = values[last];
            values[last] = null;
            size = last;
            B1Object.release(ctx, old);
            return;
        }
        int pos = position(k);
        if (pos >= 0) removeAt(ctx, pos);
    }
    private void removeAt(B1RequestContext ctx, int pos) {
        version++;
        if (walks != null) walkRemoved(pos);
        if (pos != size - 1) holes = true;
        if (keys != null && table == null) { removeUnindexed(ctx, pos); return; }
        int last = size - 1;
        if (longValues != null || doubleValues != null) {
            if (pos == last) { ownValues(); size = last; return; }
            promoteToObjects();
        }
        ownValues();
        Object old = values[pos];
        if (keys == null) {
            if (pos != last) {
                hashed();
                if (table == null) { removeUnindexed(ctx, pos); return; }
            } else {
                // A packed array stays packed when its tail goes; unset keeps the next free key.
                values[last] = null;
                size = last;
                B1Object.release(ctx,old);
                return;
            }
        }
        if (pos == last) unlinkTail();
        else {
            int moved = last - pos;
            System.arraycopy(keys,pos+1,keys,pos,moved);
            System.arraycopy(hashes,pos+1,hashes,pos,moved);
            System.arraycopy(values,pos+1,values,pos,moved);
            keys[last] = values[last] = null;
            size = last;
            rehash(values.length);
            B1Object.release(ctx,old);
            return;
        }
        keys[last] = values[last] = null;
        size = last;
        B1Object.release(ctx,old);
    }
    /** An unindexed array has no slots to unlink: the remaining keys stay distinct, so it stays unindexed. */
    private void removeUnindexed(B1RequestContext ctx, int pos) {
        Object old = values[pos];
        int last = size - 1;
        System.arraycopy(keys,pos+1,keys,pos,last - pos);
        System.arraycopy(values,pos+1,values,pos,last - pos);
        keys[last] = values[last] = null;
        size = last;
        B1Object.release(ctx,old);
    }
    /** Backward-shift deletion of the last entry's slot. */
    private void unlinkTail() {
        int mask = table.length - 1, target = size;
        int s = hashes[size - 1] & mask;
        while (table[s] != target) s = (s + 1) & mask;
        int hole = s;
        for (int j = (hole + 1) & mask; table[j] != 0; j = (j + 1) & mask) {
            int home = hashes[table[j] - 1] & mask;
            // Move the entry back if its home slot is not cyclically within (hole, j].
            if (((j - home) & mask) >= ((j - hole) & mask)) { table[hole] = table[j]; hole = j; }
        }
        table[hole] = 0;
    }

    /** array_unshift on a uniquely owned array: prepends in place and renumbers the integer keys from 0.
     * Packed Object[] fast path stays well under C2 FreqInlineSize (325 B); primitive/hashed arrays delegate to unshiftSlow. */
    long unshift(B1RequestContext ctx, Object value) {
        if (!unique()) throw new IllegalStateException("unshift of a shared array");
        version++;
        if (walks != null) walkUnshifted();
        if (keys == null && longValues == null && doubleValues == null) {
            if (size == values.length) grow();
            else ownValues();
            if (size > 0) System.arraycopy(values, 0, values, 1, size);
            values[0] = value;
            if (B1Object.retainCheck(value)) markCounted();
            size++;
            next = size;
            hasIntegerKey = true;
            cursor = 0;
            return size;
        }
        return unshiftSlow(ctx, value);
    }
    private long unshiftSlow(B1RequestContext ctx, Object value) {
        if (longValues != null) {
            if (value instanceof Long n) {
                if (size == longValues.length) { longValues = Arrays.copyOf(longValues, Math.max(4, size + (size >> 1))); sharedValues = false; nextCursor = null; }
                else ownValues();
                if (size > 0) System.arraycopy(longValues, 0, longValues, 1, size);
                longValues[0] = n.longValue();
                size++; next = size; hasIntegerKey = true; cursor = 0;
                return size;
            }
            promoteToObjects();
            walkShifted();
            return unshift(ctx, value);
        }
        if (doubleValues != null) {
            if (value instanceof Double d) {
                if (size == doubleValues.length) { doubleValues = Arrays.copyOf(doubleValues, Math.max(4, size + (size >> 1))); sharedValues = false; nextCursor = null; }
                else ownValues();
                if (size > 0) System.arraycopy(doubleValues, 0, doubleValues, 1, size);
                doubleValues[0] = d.doubleValue();
                size++; next = size; hasIntegerKey = true; cursor = 0;
                return size;
            }
            promoteToObjects();
            walkShifted();
            return unshift(ctx, value);
        }
        return unshiftHashed(ctx, value);
    }
    private long unshiftHashed(B1RequestContext ctx, Object value) {
        indexIfNeeded();
        grow();
        System.arraycopy(values,0,values,1,size);
        System.arraycopy(keys,0,keys,1,size);
        System.arraycopy(hashes,0,hashes,1,size);
        values[0] = B1Object.retain(value);
        if (counted(value)) markCounted();
        size++;
        long n = 0;
        boolean packed = true;
        for (int i = 0; i < size; i++) {
            if (i == 0 || keys[i] instanceof Long) { keys[i] = n; hashes[i] = hash(n); n++; }
            if (!(keys[i] instanceof Long l && l == i)) packed = false;
        }
        next = n;
        hasIntegerKey = true;
        cursor = 0;
        if (packed) { keys = null; hashes = null; table = null; }
        else rehash(values.length);
        return size;
    }

    static final class Cursor extends B1Counted {
        final B1Array array;
        final boolean stringKeys;
        int pos;
        Cursor(B1Array array) { this(array, false); }
        Cursor(B1Array array, boolean stringKeys) { this.array = array; this.stringKeys = stringKeys; array.retain(); }
    }

    /** FE_RESET_RW's iterator: a counted binding of the iterated place. Each step re-reads the array the
     * place holds; a structural change behind the cursor is refused rather than iterated inexactly. */
    static final class RefCursor extends B1Counted {
        final B1Ref source;
        int pos;
        Object lastKey;
        /** The element reference the last step bound: a prepend that renumbers the keys moves it. */
        B1Ref lastSlot;
        RefCursor(B1Ref source) { this.source = source; source.bind(); }
    }

    boolean packed() { return keys == null; }
    /** Whether php-src's layout of this array may hold a hole (see {@link #holes}). */
    boolean mayHaveHoles() { return holes; }
    /** A builtin's result php-src makes by deleting from a duplicate of its input, or that is its input as is. */
    void inheritHoles(boolean from) { holes |= from; }

    int sliceStart(long offset) {
        return (int)(offset < 0 ? Math.max(0L,size + offset) : Math.min(size,offset));
    }
    int sliceLength(int start, long length) {
        return (int)(length < 0 ? Math.max(0L,size + length - start) : Math.min(length,size - start));
    }
    public B1Array slice(B1RequestContext ctx, long offset, long length, boolean preserve) {
        int start = sliceStart(offset);
        int count = sliceLength(start,length);
        if (longValues != null && (!preserve || start == 0)) {
            B1Array slice = new B1Array(0);
            if (count > 0) {
                slice.longValues = Arrays.copyOfRange(longValues, start, start + count);
                slice.size = count; slice.next = count; slice.hasIntegerKey = true;
            }
            return slice;
        }
        if (doubleValues != null && (!preserve || start == 0)) {
            B1Array slice = new B1Array(0);
            if (count > 0) {
                slice.doubleValues = Arrays.copyOfRange(doubleValues, start, start + count);
                slice.size = count; slice.next = count; slice.hasIntegerKey = true;
            }
            return slice;
        }
        B1Array slice = new B1Array(count);
        for (int i = start; i < start + count; i++) {
            Object raw = rawAt(i);
            if (!preserve && (keys == null || keys[i] instanceof Long)) slice.append(ctx, raw);
            else if (keys == null) slice.put(ctx, (long) i, raw);
            else slice.put(ctx, keys[i], raw);
        }
        return slice;
    }
}
