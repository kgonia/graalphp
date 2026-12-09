package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.ir.AsciiCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Core PHP weak-reference classes ({@code WeakMap} and {@code WeakReference}, php-src {@code Zend/zend_weakrefs.c}).
 *
 * <p>Entries are tracked per-request in {@link B1RequestContext#weakObjects} keyed by the target object's PHP handle
 * id. When an object's PHP refcount drops to zero (or the cycle collector frees it), {@link #notifyDead} removes the
 * object from every {@code WeakMap} containing it (releasing each associated value) and clears any {@code WeakReference}
 * pointing to it before the handle id is returned to the free list.
 *
 * <p>A {@code WeakMap}'s values are ephemerons for the cycle collector (zend_gc's WeakMap support): an entry's value
 * stays alive through the map only while its key does too ({@link #ephemerons}).
 */
final class B1WeakClasses {
    private static final int WM_OFFSET_GET = 1;
    private static final int WM_OFFSET_SET = 2;
    private static final int WM_OFFSET_EXISTS = 3;
    private static final int WM_OFFSET_UNSET = 4;
    private static final int WM_COUNT = 5;
    private static final int WM_GET_ITERATOR = 6;
    private static final int WR_CONSTRUCT = 7;
    private static final int WR_CREATE = 8;
    private static final int WR_GET = 9;

    private B1WeakClasses() {
    }

    static void installClasses(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef arrayAccess = into.get("arrayaccess");
        B1RequestContext.ClassDef countable = into.get("countable");
        B1RequestContext.ClassDef iteratorAggregate = into.get("iteratoraggregate");

        Map<String, B1Callable> wm = new LinkedHashMap<String, B1Callable>();
        Map<String, String> wmn = new LinkedHashMap<String, String>();
        add(wm, wmn, "WeakMap", "offsetGet", WM_OFFSET_GET, 1, false, "object");
        add(wm, wmn, "WeakMap", "offsetSet", WM_OFFSET_SET, 2, false, "object", "value");
        add(wm, wmn, "WeakMap", "offsetExists", WM_OFFSET_EXISTS, 1, false, "object");
        add(wm, wmn, "WeakMap", "offsetUnset", WM_OFFSET_UNSET, 1, false, "object");
        add(wm, wmn, "WeakMap", "count", WM_COUNT, 0, false);
        add(wm, wmn, "WeakMap", "getIterator", WM_GET_ITERATOR, 0, false);
        into.put("weakmap", B1Linkage.builtinSubClass("WeakMap", null,
                List.of(arrayAccess, countable, iteratorAggregate),
                wm, wmn, Map.of(), List.of(), B1Linkage.FINAL));

        Map<String, B1Callable> wr = new LinkedHashMap<String, B1Callable>();
        Map<String, String> wrn = new LinkedHashMap<String, String>();
        add(wr, wrn, "WeakReference", "__construct", WR_CONSTRUCT, 0, false);
        add(wr, wrn, "WeakReference", "create", WR_CREATE, 1, true, "object");
        add(wr, wrn, "WeakReference", "get", WR_GET, 0, false);
        into.put("weakreference", B1Linkage.builtinSubClass("WeakReference", null,
                List.of(), wr, wrn, Map.of(), List.of(), B1Linkage.FINAL));
    }

    private static void add(Map<String, B1Callable> map, Map<String, String> names, String cls, String method,
            int id, int min, boolean isStatic, String... params) {
        String lower = AsciiCase.lower(method);
        WeakMethod fn = new WeakMethod(cls + "::" + method, id, min, isStatic, params);
        map.put(lower, fn);
        names.put(lower, method);
    }

    /** Per-target-object registry entry in {@link B1RequestContext#weakObjects}. */
    static final class WeakEntry {
        WeakRefState ref;
        ArrayList<WeakMapState> maps;

        boolean empty() {
            return ref == null && (maps == null || maps.isEmpty());
        }
    }

    static final class MapEntry {
        final long id;
        final Object key;
        /** The value the map counts once: a B1Ref when the element is a reference (shared once bound elsewhere). */
        Object value;
        /** The entry's bucket in {@link WeakMapState}'s insertion order. */
        int slot;

        MapEntry(long id, Object key, Object value) {
            this.id = id;
            this.key = key;
            this.value = value;
        }
    }

    /** A position over a {@link WeakMapState} (php-src's HashTableIterator registered with the map's table). */
    static final class Position {
        int pos;
    }

    /**
     * Internal state of {@code WeakMap}: php-src's HashTable of the zend_weakmap. Keys are NOT PHP-retained; values
     * ARE PHP-retained. The entries keep their insertion order in buckets; a removed entry leaves a hole, and the
     * positions of the iterators over the map follow removals as zend_hash_iterators_update moves them (an iterator
     * on the removed bucket moves to the next live one).
     */
    static final class WeakMapState implements HeldValues, AutoCloseable {
        final B1RequestContext ctx;
        /** The WeakMap object holding this state (the collector reaches maps from their keys). */
        B1InternalObject owner;
        private final HashMap<Long, MapEntry> index = new HashMap<Long, MapEntry>();
        private MapEntry[] slots = new MapEntry[8];
        private int used;
        private ArrayList<Position> positions;

        WeakMapState(B1RequestContext ctx) {
            this.ctx = ctx;
        }

        int count() {
            return index.size();
        }

        MapEntry get(long id) {
            return index.get(Long.valueOf(id));
        }

        void add(MapEntry entry) {
            if (used == slots.length) resize();
            entry.slot = used;
            slots[used++] = entry;
            index.put(Long.valueOf(entry.id), entry);
        }

        /** zend_hash_index_del: the iterators on the entry's bucket move to the next live one. */
        MapEntry remove(long id) {
            MapEntry entry = index.remove(Long.valueOf(id));
            if (entry == null) return null;
            int slot = entry.slot;
            slots[slot] = null;
            if (positions != null) {
                int next = live(slot + 1);
                for (int i = 0; i < positions.size(); i++) {
                    if (positions.get(i).pos == slot) positions.get(i).pos = next;
                }
            }
            if (slot == used - 1 && positions == null) {
                while (used > 0 && slots[used - 1] == null) used--;
            }
            return entry;
        }

        /** _zend_hash_get_valid_pos: the first live bucket at or after pos (the end when none). */
        int live(int pos) {
            while (pos < used && slots[pos] == null) pos++;
            return pos;
        }

        int end() {
            return used;
        }

        MapEntry at(int pos) {
            return pos < used ? slots[pos] : null;
        }

        /** The live entries in order (a snapshot: callers may run PHP code while visiting). */
        MapEntry[] entries() {
            MapEntry[] out = new MapEntry[index.size()];
            int n = 0;
            for (int i = 0; i < used; i++) if (slots[i] != null) out[n++] = slots[i];
            return n == out.length ? out : Arrays.copyOf(out, n);
        }

        void track(Position position) {
            if (positions == null) positions = new ArrayList<Position>(2);
            positions.add(position);
        }

        void untrack(Position position) {
            if (positions == null) return;
            positions.remove(position);
            if (positions.isEmpty()) positions = null;
        }

        /** zend_hash_do_resize: a table with enough holes is compacted (iterator positions follow), else doubled. */
        private void resize() {
            int count = index.size();
            if (used > count + (count >> 5)) {
                int to = 0;
                for (int i = 0; i < used; i++) {
                    MapEntry entry = slots[i];
                    if (entry == null) continue;
                    if (positions != null) {
                        for (int p = 0; p < positions.size(); p++) {
                            Position position = positions.get(p);
                            if (position.pos == i) position.pos = to;
                        }
                    }
                    entry.slot = to;
                    slots[to++] = entry;
                }
                if (positions != null) {
                    for (int p = 0; p < positions.size(); p++) {
                        if (positions.get(p).pos >= used) positions.get(p).pos = to;
                    }
                }
                Arrays.fill(slots, to, used, null);
                used = to;
                if (used < slots.length) return;
            }
            slots = Arrays.copyOf(slots, slots.length * 2);
        }

        Object removeDead(long id) {
            MapEntry entry = remove(id);
            if (entry == null) return null;
            Object val = entry.value;
            entry.value = null;
            return val;
        }

        /** zend_weakmap_clone_obj: zval_add_ref keeps a shared reference shared, an unshared one becomes its value. */
        WeakMapState copy() {
            WeakMapState copy = new WeakMapState(ctx);
            for (int i = 0; i < used; i++) {
                MapEntry entry = slots[i];
                if (entry == null) continue;
                Object val = entry.value instanceof B1Ref ref && !ref.shared() ? ref.get() : entry.value;
                MapEntry added = new MapEntry(entry.id, entry.key, B1Object.retain(val));
                copy.add(added);
                registerMap(ctx, added, copy);
            }
            return copy;
        }

        /** No strong edges: the values are ephemerons ({@link B1WeakClasses#ephemerons}). */
        @Override
        public void heldValues(Consumer<Object> visit) {
        }

        @Override
        public void close() {
            if (index.isEmpty()) return;
            ArrayList<Object> values = new ArrayList<Object>(index.size());
            for (int i = 0; i < used; i++) {
                MapEntry entry = slots[i];
                if (entry == null) continue;
                unregisterMap(ctx, entry.id, this);
                if (entry.value != null) {
                    values.add(entry.value);
                    entry.value = null;
                }
            }
            index.clear();
            Arrays.fill(slots, 0, used, null);
            used = 0;
            Throwable pending = null;
            for (int i = 0; i < values.size(); i++) {
                try {
                    B1Object.release(ctx, values.get(i));
                } catch (Throwable ex) {
                    pending = B1Thrown.chain(ctx, ex, pending);
                }
            }
            B1Thrown.propagate(pending);
        }
    }

    /** Internal state of {@code WeakReference}. Target is NOT PHP-retained. */
    static final class WeakRefState implements AutoCloseable {
        final B1RequestContext ctx;
        long targetId;
        Object target;
        B1InternalObject wrapper;

        WeakRefState(B1RequestContext ctx, long targetId, Object target) {
            this.ctx = ctx;
            this.targetId = targetId;
            this.target = target;
        }

        @Override
        public void close() {
            long id = targetId;
            targetId = 0;
            target = null;
            wrapper = null;
            if (id != 0 && ctx.weakObjects != null) {
                WeakEntry entry = ctx.weakObjects.get(Long.valueOf(id));
                if (entry != null && entry.ref == this) {
                    entry.ref = null;
                    if (entry.empty()) ctx.weakObjects.remove(Long.valueOf(id));
                }
            }
        }
    }

    /**
     * {@code InternalIterator} backing state for {@code WeakMap::getIterator()} and foreach (zend_weakmap_iterator):
     * a live position over the map, so entries added during the loop are visited and removed ones skipped.
     */
    static final class WeakMapIter implements HeldValues, AutoCloseable {
        final B1RequestContext ctx;
        B1InternalObject mapObj;
        private final Position position = new Position();

        WeakMapIter(B1RequestContext ctx, B1InternalObject mapObj) {
            this.ctx = ctx;
            this.mapObj = (B1InternalObject) B1Object.retain(mapObj);
            WeakMapState st = mapState();
            if (st != null) {
                st.track(position);
                position.pos = st.live(0);
            }
        }

        private WeakMapState mapState() {
            return mapObj != null && mapObj.internal() instanceof WeakMapState st ? st : null;
        }

        Object step(int op) {
            WeakMapState st = mapState();
            if (st == null) return op == 1 ? Boolean.FALSE : null;
            switch (op) {
                case 0: // rewind: zend_hash_internal_pointer_reset_ex
                    position.pos = st.live(0);
                    return null;
                case 1: // valid
                    return Boolean.valueOf(st.live(position.pos) < st.end());
                case 2: { // current
                    MapEntry entry = st.at(st.live(position.pos));
                    if (entry == null) return null;
                    Object val = entry.value instanceof B1Ref ref ? ref.get() : entry.value;
                    return B1Object.retain(val);
                }
                case 3: { // key
                    MapEntry entry = st.at(st.live(position.pos));
                    return entry == null ? null : B1Object.retain(entry.key);
                }
                case 4: // next: zend_hash_move_forward_ex
                    position.pos = forward(st, position.pos);
                    return null;
                default:
                    throw new IllegalStateException("unknown WeakMapIter op " + op);
            }
        }

        @Override
        public void heldValues(Consumer<Object> visit) {
            visit.accept(mapObj);
        }

        @Override
        public void close() {
            B1InternalObject held = mapObj;
            WeakMapState st = mapState();
            if (st != null) st.untrack(position);
            mapObj = null;
            B1Object.release(ctx, held);
        }
    }

    private static int forward(WeakMapState st, int pos) {
        int idx = st.live(pos);
        return idx < st.end() ? st.live(idx + 1) : idx;
    }

    /**
     * FE_RESET_RW / FE_FETCH_RW over a WeakMap (zend_weakmap_get_iterator with by_ref): each value becomes a
     * reference in its entry, bound to the loop's variable. The cursor holds the map and an iterator handle.
     */
    static final class WeakMapRefCursor extends B1Counted {
        final B1InternalObject holder;
        private final Position position = new Position();
        private final long handle;
        private boolean started;
        private Object key;

        WeakMapRefCursor(B1RequestContext ctx, B1InternalObject holder, WeakMapState st) {
            this.holder = (B1InternalObject) B1Object.retain(holder);
            this.handle = ctx.acquireObjectId();
            st.track(position);
            position.pos = st.live(0);
        }

        private WeakMapState state() {
            return holder.internal() instanceof WeakMapState st ? st : null;
        }

        /** The next value's reference, or null at the end. */
        B1Ref next(B1RequestContext ctx) {
            WeakMapState st = state();
            if (st == null) return null;
            if (started) position.pos = forward(st, position.pos);
            started = true;
            MapEntry entry = st.at(st.live(position.pos));
            if (entry == null) return null;
            key = entry.key;
            return referenced(entry);
        }

        Object key() {
            return key;
        }

        void visit(Consumer<Object> visit) {
            visit.accept(holder);
        }

        void release(B1RequestContext ctx) {
            WeakMapState st = state();
            if (st != null) st.untrack(position);
            key = null;
            try {
                B1Object.release(ctx, holder);
            } finally {
                ctx.releaseObjectId(handle);
            }
        }
    }

    /** FE_RESET_RW of a WeakMap. */
    static WeakMapRefCursor refCursor(B1RequestContext ctx, B1InternalObject in) {
        return new WeakMapRefCursor(ctx, in, mapOf(ctx, in));
    }

    /** The entry's value as a reference (ZVAL_MAKE_REF): the entry keeps its count on the reference. */
    private static B1Ref referenced(MapEntry entry) {
        if (entry.value instanceof B1Ref ref) return ref;
        B1Ref ref = new B1Ref();
        ref.adopt(entry.value);
        entry.value = ref;
        return ref;
    }

    /** Called by {@link B1RequestContext#releaseObjectId} before returning {@code id} to the free list. */
    static void notifyDead(B1RequestContext ctx, long id) {
        HashMap<Long, WeakEntry> registry = ctx.weakObjects;
        if (registry == null) return;
        WeakEntry entry = registry.remove(Long.valueOf(id));
        if (entry == null) return;
        if (entry.ref != null) {
            entry.ref.target = null;
            entry.ref.targetId = 0;
            entry.ref = null;
        }
        ArrayList<WeakMapState> maps = entry.maps;
        if (maps == null || maps.isEmpty()) return;
        entry.maps = null;
        leave(ctx, maps, id);
    }

    /**
     * The ephemerons of a node for the cycle collector (zend_gc's WeakMap support): for a WeakMap, each entry with
     * its key; for an object some WeakMap has as a key, each such entry with the map. The entry's value is live
     * through the entry only when both the map and the key are (zend_weakmap_get_entry_gc /
     * zend_weakmap_get_object_key_entry_gc).
     */
    static void ephemerons(B1RequestContext ctx, B1GcNode node, BiConsumer<Object, MapEntry> visit) {
        if (node instanceof B1InternalObject in && in.internal() instanceof WeakMapState st) {
            for (int i = 0; i < st.used; i++) {
                MapEntry entry = st.slots[i];
                if (entry != null) visit.accept(entry.key, entry);
            }
        }
        long id = node instanceof B1Object obj ? obj.id : node instanceof B1Closure closure ? closure.id : 0;
        if (id == 0 || ctx.weakObjects == null) return;
        WeakEntry weak = ctx.weakObjects.get(Long.valueOf(id));
        if (weak == null || weak.maps == null) return;
        for (int i = 0; i < weak.maps.size(); i++) {
            WeakMapState map = weak.maps.get(i);
            MapEntry entry = map.get(id);
            if (entry != null && map.owner != null) visit.accept(map.owner, entry);
        }
    }

    /**
     * The collector frees a garbage key (zend_weakrefs_notify from its free_obj): it leaves every WeakMap, each
     * value released. Its WeakReference clears when its id is given back ({@link #notifyDead}).
     */
    static void leaveMaps(B1RequestContext ctx, B1GcNode node) {
        long id = node instanceof B1Object obj ? obj.id : node instanceof B1Closure closure ? closure.id : 0;
        if (id == 0 || ctx.weakObjects == null) return;
        WeakEntry entry = ctx.weakObjects.get(Long.valueOf(id));
        if (entry == null || entry.maps == null || entry.maps.isEmpty()) return;
        ArrayList<WeakMapState> maps = entry.maps;
        entry.maps = null;
        if (entry.empty()) ctx.weakObjects.remove(Long.valueOf(id));
        leave(ctx, maps, id);
    }

    /** Removes the dead key id from maps, then releases its values (a destructor's throw chains onto earlier ones). */
    private static void leave(B1RequestContext ctx, ArrayList<WeakMapState> maps, long id) {
        ArrayList<Object> values = new ArrayList<Object>(maps.size());
        for (int i = 0; i < maps.size(); i++) {
            Object val = maps.get(i).removeDead(id);
            if (val != null) values.add(val);
        }
        Throwable pending = null;
        for (int i = 0; i < values.size(); i++) {
            try {
                B1Object.release(ctx, values.get(i));
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
        }
        B1Thrown.propagate(pending);
    }

    /** Whether any object is a WeakMap key or a WeakReference target in this request. */
    static boolean active(B1RequestContext ctx) {
        return ctx.weakObjects != null && !ctx.weakObjects.isEmpty();
    }

    private static WeakEntry entryFor(B1RequestContext ctx, long id) {
        if (ctx.weakObjects == null) ctx.weakObjects = new HashMap<Long, WeakEntry>();
        Long box = Long.valueOf(id);
        WeakEntry entry = ctx.weakObjects.get(box);
        if (entry == null) {
            entry = new WeakEntry();
            ctx.weakObjects.put(box, entry);
        }
        return entry;
    }

    /**
     * Records map among the WeakMaps of entry's key. The entry is an edge of the cycle collector's graph (an
     * ephemeron), so an object key holds something counted from now on, for good: its drops reach the collector
     * (B1Object#drop), a scalar stamp it already has included.
     */
    private static void registerMap(B1RequestContext ctx, MapEntry entry, WeakMapState map) {
        if (entry.key instanceof B1Object obj) obj.markCounted();
        WeakEntry weak = entryFor(ctx, entry.id);
        if (weak.maps == null) weak.maps = new ArrayList<WeakMapState>(2);
        weak.maps.add(map);
    }

    private static void unregisterMap(B1RequestContext ctx, long id, WeakMapState map) {
        if (ctx.weakObjects == null) return;
        Long box = Long.valueOf(id);
        WeakEntry entry = ctx.weakObjects.get(box);
        if (entry == null || entry.maps == null) return;
        entry.maps.remove(map);
        if (entry.empty()) ctx.weakObjects.remove(box);
    }

    private static long requireObjectId(B1RequestContext ctx, Object key) {
        if (key instanceof B1Object obj) return obj.id;
        if (key instanceof B1Closure cl) return cl.id;
        throw ctx.error("TypeError", "WeakMap key must be an object");
    }

    private static String objectLabel(Object key) {
        if (key instanceof B1Object obj) return obj.definition().name() + "#" + obj.id;
        if (key instanceof B1Closure cl) return "Closure#" + cl.id;
        return "object";
    }

    private static WeakMapState mapOf(B1RequestContext ctx, B1Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof WeakMapState st) {
            if (st.owner == null) st.owner = in;
            return st;
        }
        throw ctx.error("Error", "The WeakMap object has not been initialized");
    }

    static boolean isMap(Object value) {
        return value instanceof B1InternalObject in && in.internal() instanceof WeakMapState;
    }

    /** zend_weakmap_read_dimension: the entry of key (an append, a non-object or an absent key throws). */
    private static MapEntry existing(B1RequestContext ctx, B1InternalObject self, Object key, boolean append) {
        WeakMapState st = mapOf(ctx, self);
        if (append) throw ctx.error("Error", "Cannot append to WeakMap");
        long id = requireObjectId(ctx, key);
        MapEntry entry = st.get(id);
        if (entry == null) throw ctx.error("Error", "Object " + objectLabel(key) + " not contained in WeakMap");
        return entry;
    }

    /** FETCH_DIM_W / FETCH_DIM_RW: the entry's value made a reference (php-src's ZVAL_MAKE_REF), written through. */
    static B1Ref dimPlace(B1RequestContext ctx, B1InternalObject self, Object key, boolean append) {
        B1Ref ref = referenced(existing(ctx, self, key, append));
        return ctx.keep((B1Ref) B1Object.retain(ref));
    }

    /**
     * FETCH_DIM_UNSET: read_dimension makes no reference here, so a nested unset changes a copy of the value
     * (zend_fetch_dimension_address's notice, unless it is an object); an element that is a reference is changed.
     */
    static B1Ref unsetPlace(B1RequestContext ctx, B1InternalObject self, Object key) {
        MapEntry entry = existing(ctx, self, key, false);
        if (entry.value instanceof B1Ref ref) return ctx.keep((B1Ref) B1Object.retain(ref));
        if (!(entry.value instanceof B1Object || entry.value instanceof B1Closure)) {
            ctx.diagnostic("Notice", "Indirect modification of overloaded element of WeakMap has no effect");
        }
        B1Ref temp = new B1Ref();
        temp.adopt(B1Object.retain(entry.value));
        return ctx.keep(temp);
    }

    /** ZEND_ASSIGN_DIM with a reference ($wm[$k] = &$v): FETCH_DIM_W, then the entry holds the reference. */
    static void bindElement(B1RequestContext ctx, B1InternalObject self, Object key, boolean append, B1Ref ref) {
        MapEntry entry = existing(ctx, self, key, append);
        Object old = entry.value;
        entry.value = B1Object.retain(ref);
        B1Object.release(ctx, old);
    }

    /**
     * zend_binary_assign_op_obj_dim: read_dimension (BP_VAR_R), the operator, write_dimension. A key it cannot read
     * ends in zend_use_object_as_array's Error, chained after the read's.
     */
    static Object compound(B1RequestContext ctx, B1InternalObject self, Object key, boolean append, int opcode,
            Object value) {
        MapEntry entry;
        try {
            entry = existing(ctx, self, key, append);
        } catch (B1Thrown read) {
            throw (B1Thrown) B1Thrown.chain(ctx, ctx.error("Error", "Cannot use object of type WeakMap as array"), read);
        }
        Object current = entry.value instanceof B1Ref ref ? ref.get() : entry.value;
        Object result = ctx.keep(ctx.arithmetic(opcode, current, value));
        exec(ctx, self, WM_OFFSET_SET, key, result);
        return result;
    }

    /**
     * zend_weakmap_read_dimension (BP_VAR_R): the value, owned. The dimension handlers run with no method call's
     * reference counting on the map or the key, so neither becomes a possible GC root.
     */
    static Object readDimension(B1RequestContext ctx, B1InternalObject self, Object key) {
        return exec(ctx, self, WM_OFFSET_GET, key, null);
    }
    /** zend_weakmap_write_dimension. */
    static void writeDimension(B1RequestContext ctx, B1InternalObject self, Object key, Object value) {
        exec(ctx, self, WM_OFFSET_SET, key, value);
    }
    /** zend_weakmap_has_dimension without check_empty (isset). */
    static boolean hasDimension(B1RequestContext ctx, B1InternalObject self, Object key) {
        return exec(ctx, self, WM_OFFSET_EXISTS, key, null) == Boolean.TRUE;
    }
    /** zend_weakmap_unset_dimension. */
    static void unsetDimension(B1RequestContext ctx, B1InternalObject self, Object key) {
        exec(ctx, self, WM_OFFSET_UNSET, key, null);
    }

    /** write_dimension of an append ($wm[] = $v). */
    static void append(B1RequestContext ctx, B1InternalObject self) {
        mapOf(ctx, self);
        throw ctx.error("Error", "Cannot append to WeakMap");
    }

    private static Object exec(B1RequestContext ctx, B1Object self, int id, Object a, Object b) {
        switch (id) {
            case WM_OFFSET_GET: {
                WeakMapState st = mapOf(ctx, self);
                long objId = requireObjectId(ctx, a);
                MapEntry entry = st.get(objId);
                if (entry == null) {
                    throw ctx.error("Error", "Object " + objectLabel(a) + " not contained in WeakMap");
                }
                Object val = entry.value instanceof B1Ref ref ? ref.get() : entry.value;
                return B1Object.retain(val);
            }
            case WM_OFFSET_SET: {
                // zend_weakmap_write_dimension: the new value replaces the element, a reference too
                WeakMapState st = mapOf(ctx, self);
                long objId = requireObjectId(ctx, a);
                MapEntry entry = st.get(objId);
                Object val = b instanceof B1Ref ref ? ref.get() : b;
                if (entry == null) {
                    MapEntry added = new MapEntry(objId, a, B1Object.retain(val));
                    st.add(added);
                    registerMap(ctx, added, st);
                } else {
                    Object old = entry.value;
                    entry.value = B1Object.retain(val);
                    B1Object.release(ctx, old);
                }
                return null;
            }
            case WM_OFFSET_EXISTS: {
                WeakMapState st = mapOf(ctx, self);
                long objId = requireObjectId(ctx, a);
                MapEntry entry = st.get(objId);
                if (entry == null) return Boolean.FALSE;
                Object val = entry.value instanceof B1Ref ref ? ref.get() : entry.value;
                return Boolean.valueOf(val != null);
            }
            case WM_OFFSET_UNSET: {
                WeakMapState st = mapOf(ctx, self);
                long objId = requireObjectId(ctx, a);
                MapEntry entry = st.remove(objId);
                if (entry != null) {
                    unregisterMap(ctx, objId, st);
                    Object old = entry.value;
                    entry.value = null;
                    B1Object.release(ctx, old);
                }
                return null;
            }
            case WM_COUNT: {
                WeakMapState st = mapOf(ctx, self);
                return Long.valueOf(st.count());
            }
            case WM_GET_ITERATOR: {
                mapOf(ctx, self);
                return ctx.allocateInternal("InternalIterator", new WeakMapIter(ctx, (B1InternalObject) self));
            }
            case WR_CONSTRUCT:
                throw ctx.error("Error",
                        "Direct instantiation of WeakReference is not allowed, use WeakReference::create instead");
            case WR_CREATE: {
                long objId;
                if (a instanceof B1Object obj) objId = obj.id;
                else if (a instanceof B1Closure cl) objId = cl.id;
                else throw ctx.error("TypeError",
                        "WeakReference::create(): Argument #1 ($object) must be of type object, "
                                + ctx.typeName(a) + " given");
                WeakEntry entry = entryFor(ctx, objId);
                if (entry.ref != null && entry.ref.wrapper != null) {
                    return B1Object.retain(entry.ref.wrapper);
                }
                WeakRefState st = new WeakRefState(ctx, objId, a);
                B1InternalObject wrapper = ctx.allocateInternal("WeakReference", st);
                st.wrapper = wrapper;
                entry.ref = st;
                return wrapper;
            }
            case WR_GET: {
                if (!(self instanceof B1InternalObject in) || !(in.internal() instanceof WeakRefState st)) {
                    return null;
                }
                return st.target == null ? null : B1Object.retain(st.target);
            }
            default:
                throw new IllegalStateException("unknown weak method " + id);
        }
    }

    private static final class WeakMethod extends B1Callable {
        private final int id;
        private final int min;

        WeakMethod(String display, int id, int min, boolean isStatic, String... params) {
            super(new boolean[params.length], params);
            this.display = display;
            this.id = id;
            this.min = min;
            this.requiredParams = min;
            this.isStatic = isStatic;
        }

        @Override
        public Object invoke0(B1RequestContext ctx, B1Object self) {
            if (min > 0) throw arityError(ctx, 0);
            return exec(ctx, self, id, null, null);
        }

        @Override
        public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            if (min > 1 || arity() < 1) throw arityError(ctx, 1);
            return exec(ctx, self, id, a, null);
        }

        @Override
        public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            if (arity() < 2) throw arityError(ctx, 2);
            return exec(ctx, self, id, a, b);
        }

        @Override
        public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            if (args.length < min || args.length > arity()) throw arityError(ctx, args.length);
            return exec(ctx, self, id, args.length > 0 ? args[0] : null, args.length > 1 ? args[1] : null);
        }

        private B1Thrown arityError(B1RequestContext ctx, int count) {
            int max = arity();
            int expected = count < min ? min : max;
            String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
            return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                    + (expected == 1 ? "" : "s") + ", " + count + " given");
        }
    }
}
