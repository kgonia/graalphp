package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.SortCore;

import java.util.Comparator;

/**
 * ext/standard/array.c's functions on B1. Sorting is the shared SortCore's (zend_sort, the SORT_* comparisons and
 * the user comparison's rules, as Truffle's ArrayFunctions runs them); comparisons are B1's zend_compare. Arrays
 * passed by reference are separated before they change (B1Ref.writable); element references move with their
 * entries. Callbacks run as from an internal function (B1RequestContext.callInternal).
 */
final class B1ArrayBuiltins extends B1Module {
    private static final int COUNT = 0, SIZEOF = 1, ARRAY_KEY_EXISTS = 2, KEY_EXISTS = 3, IN_ARRAY = 4,
            ARRAY_SEARCH = 5, ARRAY_KEYS = 6, ARRAY_VALUES = 7, ARRAY_MERGE = 8, ARRAY_REPLACE = 9, ARRAY_MAP = 10,
            ARRAY_FILTER = 11, ARRAY_REDUCE = 12, ARRAY_WALK = 13, ARRAY_SLICE = 14, ARRAY_POP = 15,
            ARRAY_PUSH = 16, ARRAY_SHIFT = 17, ARRAY_UNSHIFT = 18, ARRAY_REVERSE = 19, ARRAY_FLIP = 20,
            ARRAY_COMBINE = 21, ARRAY_COLUMN = 22, ARRAY_CHUNK = 23, ARRAY_PAD = 24, ARRAY_FILL = 25,
            ARRAY_FILL_KEYS = 26, ARRAY_DIFF = 27, ARRAY_DIFF_KEY = 28, ARRAY_DIFF_ASSOC = 29, ARRAY_INTERSECT = 30,
            ARRAY_INTERSECT_KEY = 31, ARRAY_INTERSECT_ASSOC = 32, ARRAY_SUM = 33, ARRAY_PRODUCT = 34,
            ARRAY_KEY_FIRST = 35, ARRAY_KEY_LAST = 36, ARRAY_IS_LIST = 37, ARRAY_UNIQUE = 38,
            ARRAY_COUNT_VALUES = 39, ARRAY_CHANGE_KEY_CASE = 40, RANGE = 41, ARRAY_SPLICE = 42, SORT = 43,
            RSORT = 44, ASORT = 45, ARSORT = 46, KSORT = 47, KRSORT = 48, USORT = 49, UASORT = 50, UKSORT = 51,
            NATSORT = 52, NATCASESORT = 53, CURRENT = 54, POS = 55, KEY = 56, NEXT = 57, PREV = 58, RESET = 59,
            END = 60, ARRAY_FIND = 63, ARRAY_ANY = 64,
            ARRAY_ALL = 65, ARRAY_FIND_KEY = 66, ARRAY_FIRST = 67, ARRAY_LAST = 68;

    static void register(B1BuiltinRegistry.Builder b) {
        B1ArrayBuiltins m = new B1ArrayBuiltins();
        b.add("count", m, COUNT, B1BuiltinRegistry.INTRINSIC);
        b.add("sizeof", m, SIZEOF, B1BuiltinRegistry.INTRINSIC);
        b.add("array_key_exists", m, ARRAY_KEY_EXISTS, B1BuiltinRegistry.INTRINSIC);
        b.add("key_exists", m, KEY_EXISTS);
        b.add("in_array", m, IN_ARRAY);
        b.add("array_search", m, ARRAY_SEARCH);
        b.add("array_keys", m, ARRAY_KEYS);
        b.add("array_values", m, ARRAY_VALUES);
        b.add("array_merge", m, ARRAY_MERGE);
        b.add("array_replace", m, ARRAY_REPLACE);
        b.add("array_map", m, ARRAY_MAP);
        b.add("array_filter", m, ARRAY_FILTER);
        b.add("array_reduce", m, ARRAY_REDUCE);
        b.add("array_walk", m, ARRAY_WALK);
        b.add("array_find", m, ARRAY_FIND);
        b.add("array_find_key", m, ARRAY_FIND_KEY);
        b.add("array_any", m, ARRAY_ANY);
        b.add("array_all", m, ARRAY_ALL);
        b.add("array_slice", m, ARRAY_SLICE);
        b.add("array_splice", m, ARRAY_SPLICE);
        b.add("array_pop", m, ARRAY_POP, B1BuiltinRegistry.INTRINSIC);
        b.add("array_push", m, ARRAY_PUSH);
        b.add("array_shift", m, ARRAY_SHIFT);
        b.add("array_unshift", m, ARRAY_UNSHIFT, B1BuiltinRegistry.INTRINSIC);
        b.add("array_reverse", m, ARRAY_REVERSE);
        b.add("array_flip", m, ARRAY_FLIP);
        b.add("array_combine", m, ARRAY_COMBINE);
        b.add("array_column", m, ARRAY_COLUMN);
        b.add("array_chunk", m, ARRAY_CHUNK);
        b.add("array_pad", m, ARRAY_PAD);
        b.add("array_fill", m, ARRAY_FILL);
        b.add("array_fill_keys", m, ARRAY_FILL_KEYS);
        b.add("array_diff", m, ARRAY_DIFF);
        b.add("array_diff_key", m, ARRAY_DIFF_KEY);
        b.add("array_diff_assoc", m, ARRAY_DIFF_ASSOC);
        b.add("array_intersect", m, ARRAY_INTERSECT);
        b.add("array_intersect_key", m, ARRAY_INTERSECT_KEY);
        b.add("array_intersect_assoc", m, ARRAY_INTERSECT_ASSOC);
        b.add("array_sum", m, ARRAY_SUM);
        b.add("array_product", m, ARRAY_PRODUCT);
        b.add("array_first", m, ARRAY_FIRST);
        b.add("array_last", m, ARRAY_LAST);
        b.add("array_key_first", m, ARRAY_KEY_FIRST);
        b.add("array_key_last", m, ARRAY_KEY_LAST);
        b.add("array_is_list", m, ARRAY_IS_LIST);
        b.add("array_unique", m, ARRAY_UNIQUE);
        b.add("array_count_values", m, ARRAY_COUNT_VALUES);
        b.add("array_change_key_case", m, ARRAY_CHANGE_KEY_CASE);
        b.add("range", m, RANGE);
        b.add("sort", m, SORT);
        b.add("rsort", m, RSORT);
        b.add("asort", m, ASORT);
        b.add("arsort", m, ARSORT);
        b.add("ksort", m, KSORT);
        b.add("krsort", m, KRSORT);
        b.add("usort", m, USORT);
        b.add("uasort", m, UASORT);
        b.add("uksort", m, UKSORT);
        b.add("natsort", m, NATSORT);
        b.add("natcasesort", m, NATCASESORT);
        b.add("current", m, CURRENT, B1BuiltinRegistry.INTRINSIC);
        b.add("pos", m, POS);
        b.add("key", m, KEY, B1BuiltinRegistry.INTRINSIC);
        b.add("next", m, NEXT, B1BuiltinRegistry.INTRINSIC);
        b.add("prev", m, PREV);
        b.add("reset", m, RESET, B1BuiltinRegistry.INTRINSIC);
        b.add("end", m, END);
    }

    /** count() of a Countable object: its count() method's result as an int (the mode is ignored). */
    private static Object countObject(B1RequestContext ctx, B1Builtin fn, Object a) {
        if (!(a instanceof B1Object obj && ctx.instanceOf(obj, "countable"))) throw typeError(ctx, fn, 0, "Countable|array", a);
        Object result = obj.method(ctx, "count").invoke0(ctx, obj);
        try { return ctx.castLong(result instanceof B1Ref ref ? ref.get() : result); } finally { B1Object.release(ctx, result); }
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        switch (fn.id) {
            case COUNT, SIZEOF:
                if (a instanceof B1Array array) return (long) array.size();
                return countObject(ctx, fn, a);
            case ARRAY_VALUES: {
                B1Array array = arr(ctx, fn, a, 0);
                if (array.packed()) return out(array);
                B1Array values = new B1Array(array.size());
                for (int i = 0; i < array.size(); i++) values.append(ctx, elementValue(array, i));
                return values;
            }
            case ARRAY_KEYS: {
                B1Array array = arr(ctx, fn, a, 0);
                int n = array.size();
                if (array.packed()) {
                    long[] out = new long[n];
                    for (int i = 0; i < n; i++) out[i] = i;
                    return B1Array.ofLongs(out);
                }
                B1Array keys = new B1Array(n);
                for (int i = 0; i < n; i++) keys.append(ctx, array.keyAt(i));
                return keys;
            }
            case CURRENT, POS: return out(arr(ctx, fn, a, 0).current());
            case KEY: return arr(ctx, fn, a, 0).currentKey();
            default: return run(ctx, fn, new Object[] {a});
        }
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        switch (fn.id) {
            case IN_ARRAY: return search(ctx, arr(ctx, fn, b, 1), a, false) >= 0;
            case ARRAY_KEY_EXISTS, KEY_EXISTS: {
                B1Array array = arr(ctx, fn, b, 1);
                if (a instanceof B1Array || a instanceof B1Object || a instanceof B1Closure)
                    throw ctx.error("TypeError", "Cannot access offset of type " + ctx.typeName(a) + " on array");
                if (a == null) ctx.diagnostic("Deprecated", "Using null as the key parameter for array_key_exists() is deprecated, use an empty string instead");
                return array.contains(a);
            }
            case ARRAY_MAP: return map(ctx, fn, a, b, null);
            default: return run(ctx, fn, new Object[] {a, b});
        }
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object a = arg(args, 0);
        switch (fn.id) {
            case COUNT, SIZEOF: {
                if (args.length == 1) return run1(ctx, fn, a);
                if (!(a instanceof B1Array array)) return countObject(ctx, fn, a);
                long mode = lng(ctx, fn, args[1], 1);
                if (mode == 0) return (long) array.size();
                if (mode == 1) return recursiveSize(array);
                throw ctx.error("ValueError", fn.name + "(): Argument #2 ($mode) must be either COUNT_NORMAL or COUNT_RECURSIVE");
            }
            case ARRAY_KEY_EXISTS, KEY_EXISTS, IN_ARRAY: {
                if (fn.id != IN_ARRAY || args.length == 2) return run2(ctx, fn, a, args[1]);
                return search(ctx, arr(ctx, fn, args[1], 1), a, bool(ctx, fn, args[2], 2)) >= 0;
            }
            case ARRAY_SEARCH: {
                B1Array array = arr(ctx, fn, args[1], 1);
                int i = search(ctx, array, a, bool(ctx, fn, args, 2, false));
                return i < 0 ? Boolean.FALSE : array.keyAt(i);
            }
            case ARRAY_VALUES: return run1(ctx, fn, a);
            case ARRAY_KEYS: {
                B1Array array = arr(ctx, fn, a, 0);
                if (!has(args, 1)) return run1(ctx, fn, a);
                boolean strict = bool(ctx, fn, args, 2, false);
                B1Array keys = new B1Array(0);
                for (int i = 0; i < array.size(); i++)
                    if (strict ? B1RequestContext.identicalTest(array.valueAt(i), args[1]) : ctx.looseEquals(array.valueAt(i), args[1]))
                        keys.append(ctx, array.keyAt(i));
                return keys;
            }
            case ARRAY_MERGE: case ARRAY_REPLACE: {
                if (args.length == 0) return new B1Array(0);
                for (int i = 0; i < args.length; i++) if (!(args[i] instanceof B1Array)) throw variadicArray(ctx, fn, i, args[i]);
                if (args.length == 1 && fn.id == ARRAY_MERGE && ((B1Array) a).packed()) return out(a);
                B1Array result = new B1Array(((B1Array) a).size());
                for (Object each : args) {
                    B1Array array = (B1Array) each;
                    for (int i = 0; i < array.size(); i++) {
                        Object key = array.keyAt(i), value = elementValue(array, i);
                        if (fn.id == ARRAY_MERGE && key instanceof Long) result.append(ctx, value);
                        else result.put(ctx, key, value);
                    }
                    // php-src's array_replace duplicates the first array, and array_merge of two returns the other
                    // when one is empty: their layout (array_rand) is that array's
                    if (fn.id == ARRAY_REPLACE ? each == a : args.length == 2) result.inheritHoles(array.mayHaveHoles());
                }
                return result;
            }
            case ARRAY_MAP: {
                if (args.length == 2) return map(ctx, fn, a, args[1], null);
                return map(ctx, fn, a, args[1], args);
            }
            case ARRAY_FILTER: return filter(ctx, fn, args);
            case ARRAY_REDUCE: return reduce(ctx, fn, args);
            case ARRAY_WALK: return walk(ctx, fn, args);
            case ARRAY_FIND, ARRAY_FIND_KEY, ARRAY_ANY, ARRAY_ALL: return find(ctx, fn, args);
            case ARRAY_SLICE: return slice(ctx, fn, args);
            case ARRAY_SPLICE: return splice(ctx, fn, args);
            case ARRAY_POP, ARRAY_SHIFT: {
                B1Ref place = ref(a);
                B1Array array = arr(ctx, fn, deref(a), 0);
                if (place == null) throw ctx.unsupported(fn.name + "() of a value");
                if (array.size() == 0) return null;
                if (fn.id == ARRAY_POP) return place.writable(ctx).pop(ctx);
                return shift(ctx, place);
            }
            case ARRAY_PUSH: {
                B1Ref place = ref(a);
                arr(ctx, fn, deref(a), 0);
                if (place == null) throw ctx.unsupported("array_push() of a value");
                for (int i = 1; i < args.length; i++) B1Object.retain(args[i]);
                try {
                    B1Array array = place.writable(ctx);
                    for (int i = 1; i < args.length; i++) array.append(ctx, args[i]);
                    return (long) array.size();
                } finally {
                    for (int i = 1; i < args.length; i++) B1Object.release(ctx, args[i]);
                }
            }
            case ARRAY_UNSHIFT: {
                B1Ref place = ref(a);
                arr(ctx, fn, deref(a), 0);
                if (place == null) throw ctx.unsupported("array_unshift() of a value");
                if (args.length == 2) {
                    B1Object.retain(args[1]);
                    try { return place.writable(ctx).unshift(ctx, args[1]); }
                    finally { B1Object.release(ctx, args[1]); }
                }
                return unshiftMany(ctx, place, args);
            }
            case ARRAY_REVERSE: {
                B1Array array = arr(ctx, fn, a, 0);
                boolean preserve = bool(ctx, fn, args, 1, false);
                B1Array result = new B1Array(array.size());
                for (int i = array.size() - 1; i >= 0; i--) {
                    Object key = array.keyAt(i);
                    if (key instanceof Long && !preserve) result.append(ctx, elementValue(array, i));
                    else result.put(ctx, key, elementValue(array, i));
                }
                return result;
            }
            case ARRAY_FLIP: {
                B1Array array = arr(ctx, fn, a, 0), result = new B1Array(array.size());
                for (int i = 0; i < array.size(); i++) {
                    Object value = array.valueAt(i);
                    if (value instanceof Long || value instanceof B1Bytes || value instanceof String) result.put(ctx, value, array.keyAt(i));
                    else ctx.diagnostic("Warning", "array_flip(): Can only flip string and integer values, entry skipped");
                }
                return result;
            }
            case ARRAY_COMBINE: {
                B1Array keys = arr(ctx, fn, a, 0), values = arr(ctx, fn, args[1], 1);
                if (keys.size() != values.size())
                    throw ctx.error("ValueError", "array_combine(): Argument #1 ($keys) and argument #2 ($values) must have the same number of elements");
                B1Array result = new B1Array(keys.size());
                // a key's __toString runs PHP code: both arrays stay alive whatever it does to their variables, and
                // its throw takes the values put so far with the result
                Object[] held = hold(keys, values);
                Throwable pending = null;
                try { for (int i = 0; i < keys.size(); i++) result.put(ctx, keyOf(ctx, keys.valueAt(i)), elementValue(values, i)); }
                catch (Throwable ex) { pending = ex; }
                pending = release(ctx, held, pending);
                if (pending != null) throw abandon(ctx, result, pending);
                return result;
            }
            case ARRAY_COLUMN: return column(ctx, fn, args);
            case ARRAY_CHUNK: {
                B1Array array = arr(ctx, fn, a, 0);
                long size = lng(ctx, fn, args[1], 1);
                if (size < 1) throw ctx.error("ValueError", "array_chunk(): Argument #2 ($length) must be greater than 0");
                boolean preserve = bool(ctx, fn, args, 2, false);
                B1Array result = new B1Array(0);
                B1Array chunk = null;
                for (int i = 0; i < array.size(); i++) {
                    if (chunk == null) chunk = new B1Array((int) Math.min(size, array.size() - i));
                    if (preserve) chunk.put(ctx, array.keyAt(i), elementValue(array, i));
                    else chunk.append(ctx, elementValue(array, i));
                    if (chunk.size() == size) { result.append(ctx, chunk); chunk.release(ctx); chunk = null; }
                }
                if (chunk != null) { result.append(ctx, chunk); chunk.release(ctx); }
                return result;
            }
            case ARRAY_PAD: {
                B1Array array = arr(ctx, fn, a, 0);
                long size = lng(ctx, fn, args[1], 1);
                Object value = args[2];
                if (size < -HT_MAX_SIZE || size > HT_MAX_SIZE) throw ctx.error("ValueError", "array_pad(): Argument #2 ($length) must not exceed the maximum allowed array size");
                long pad = Math.abs(size) - array.size();
                if (pad <= 0) return out(array);
                B1Array result = new B1Array((int) Math.abs(size));
                if (size < 0) for (long i = 0; i < pad; i++) result.append(ctx, value);
                for (int i = 0; i < array.size(); i++) {
                    if (array.keyAt(i) instanceof Long) result.append(ctx, elementValue(array, i));
                    else result.put(ctx, array.keyAt(i), elementValue(array, i));
                }
                if (size > 0) for (long i = 0; i < pad; i++) result.append(ctx, value);
                return result;
            }
            case ARRAY_FILL: return fill(ctx, fn, a, args[1], args[2]);
            case ARRAY_FILL_KEYS: {
                B1Array keys = arr(ctx, fn, a, 0), result = new B1Array(keys.size());
                // as array_combine: the keys and the value stay alive across a key's __toString
                Object[] held = hold(keys, args[1]);
                Throwable pending = null;
                try { for (int i = 0; i < keys.size(); i++) result.put(ctx, keyOf(ctx, keys.valueAt(i)), args[1]); }
                catch (Throwable ex) { pending = ex; }
                pending = release(ctx, held, pending);
                if (pending != null) throw abandon(ctx, result, pending);
                return result;
            }
            case ARRAY_DIFF, ARRAY_DIFF_KEY, ARRAY_DIFF_ASSOC, ARRAY_INTERSECT, ARRAY_INTERSECT_KEY, ARRAY_INTERSECT_ASSOC:
                return diff(ctx, fn, args);
            case ARRAY_SUM, ARRAY_PRODUCT: {
                B1Array array = arr(ctx, fn, a, 0);
                Object total = fn.id == ARRAY_SUM ? (Object) 0L : (Object) 1L;
                for (int i = 0; i < array.size(); i++) {
                    Object value = array.valueAt(i), number;
                    if (value instanceof Long || value instanceof Double) number = value;
                    else if (value == null) number = 0L;
                    else if (value instanceof Boolean flag) number = flag ? 1L : 0L;
                    else if ((value instanceof B1Bytes || value instanceof String)
                            && pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(value), false) instanceof Number n) number = n;
                    else throw ctx.unsupported(fn.name + "() of " + ctx.typeName(value) + " elements");
                    total = fn.id == ARRAY_SUM ? ctx.add(total, number) : ctx.multiply(total, number);
                }
                return total;
            }
            case ARRAY_FIRST, ARRAY_LAST: {
                B1Array array = arr(ctx, fn, a, 0);
                return array.size() == 0 ? null : out(array.valueAt(fn.id == ARRAY_FIRST ? 0 : array.size() - 1));
            }
            case ARRAY_KEY_FIRST: { B1Array array = arr(ctx, fn, a, 0); return array.size() == 0 ? null : array.keyAt(0); }
            case ARRAY_KEY_LAST: { B1Array array = arr(ctx, fn, a, 0); return array.size() == 0 ? null : array.keyAt(array.size() - 1); }
            case ARRAY_IS_LIST: {
                B1Array array = arr(ctx, fn, a, 0);
                if (array.packed()) return true;
                for (int i = 0; i < array.size(); i++) if (!(array.keyAt(i) instanceof Long n && n == i)) return false;
                return true;
            }
            case ARRAY_UNIQUE: return unique(ctx, fn, args);
            case ARRAY_COUNT_VALUES: {
                B1Array array = arr(ctx, fn, a, 0), result = new B1Array(0);
                for (int i = 0; i < array.size(); i++) {
                    Object value = array.valueAt(i);
                    if (!(value instanceof Long || value instanceof B1Bytes || value instanceof String)) {
                        ctx.diagnostic("Warning", "array_count_values(): Can only count string and integer values, entry skipped");
                        continue;
                    }
                    Object old = result.getOrMissing(ctx.arrayKey(value));
                    result.put(ctx, value, old == B1Array.MISSING ? 1L : (Long) old + 1);
                }
                return result;
            }
            case ARRAY_CHANGE_KEY_CASE: {
                B1Array array = arr(ctx, fn, a, 0);
                long mode = lng(ctx, fn, args, 1, 0);
                B1Array result = new B1Array(array.size());
                for (int i = 0; i < array.size(); i++) {
                    Object key = array.keyAt(i);
                    if (key instanceof B1Bytes text) {
                        byte[] raw = text.raw();
                        key = text(text, raw, mode == 0 ? pl.codeloom.php.core.StringCore.lower(raw) : pl.codeloom.php.core.StringCore.upper(raw));
                    }
                    result.put(ctx, key, elementValue(array, i));
                }
                return result;
            }
            case RANGE: return range(ctx, fn, args);
            case SORT, RSORT, ASORT, ARSORT, KSORT, KRSORT, NATSORT, NATCASESORT, USORT, UASORT, UKSORT:
                return sort(ctx, fn, args);
            case CURRENT, POS, KEY: return run1(ctx, fn, a);
            case NEXT, PREV, RESET, END: {
                B1Ref place = ref(a);
                arr(ctx, fn, deref(a), 0);
                if (place == null) throw ctx.unsupported(fn.name + "() of a value");
                B1Array array = place.writable(ctx);
                switch (fn.id) {
                    case NEXT -> { return out(array.advance()); }
                    case RESET -> { return out(array.rewind()); }
                    case END -> { array.cursor(Math.max(0, array.size() - 1)); return out(array.current()); }
                    default -> {
                        int cursor = array.cursor();
                        array.cursor(cursor == 0 || cursor >= array.size() ? array.size() : cursor - 1);
                        return out(array.current());
                    }
                }
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** An element as array functions copy it: a reference held by this array alone is its value. */
    static Object elementValue(B1Array array, int i) {
        return array.rawAt(i) instanceof B1Ref ref && ref.shared() ? ref : array.valueAt(i);
    }

    private static long recursiveSize(B1Array array) {
        long size = array.size();
        for (int i = 0; i < array.size(); i++)
            if (array.valueAt(i) instanceof B1Array nested) size += recursiveSize(nested);
        return size;
    }

    /** An array argument of a variadic parameter ("array_merge(): Argument #2 must be of type array"). */
    private static B1Thrown variadicArray(B1RequestContext ctx, B1Builtin fn, int index, Object value) {
        return ctx.error("TypeError", fn.name + "(): Argument #" + (index + 1) + (index == 0 ? " ($" + fn.paramName(0) + ")" : "")
                + " must be of type array, " + ctx.argumentType(value) + " given");
    }

    /** A value used as a key (array_combine, array_fill_keys, array_column): a non-key value is converted as a string. */
    private static Object keyOf(B1RequestContext ctx, Object value) {
        if (value instanceof Long || value instanceof B1Bytes || value instanceof String) return value;
        if (value == null || value instanceof Boolean || value instanceof Double) return ctx.arrayKey(value);
        return B1Bytes.of(ctx.stringBytes(value));
    }

    /** in_array/array_search: the position of the first element equal to needle, or -1. */
    private static int search(B1RequestContext ctx, B1Array array, Object needle, boolean strict) {
        for (int i = 0; i < array.size(); i++) {
            Object value = array.valueAt(i);
            if (strict ? B1RequestContext.identicalTest(value, needle) : ctx.looseEquals(value, needle)) return i;
        }
        return -1;
    }

    /** array_shift: the first value; the integer keys are renumbered, the string keys kept, the pointer reset. */
    private static Object shift(B1RequestContext ctx, B1Ref place) {
        B1Array array = (B1Array) place.get();
        Object first = B1Object.retain(array.valueAt(0));
        B1Array result = new B1Array(array.size() - 1);
        for (int i = 1; i < array.size(); i++) {
            Object key = array.keyAt(i);
            if (key instanceof Long) result.append(ctx, array.rawAt(i));
            else result.put(ctx, key, array.rawAt(i));
        }
        // php-src deletes a hash's first bucket in place (a hole unless renumbering rehashes it)
        result.inheritHoles(!array.packed() || array.mayHaveHoles());
        if (array.walked()) result.inheritWalks(array, true, 0);
        Throwable pending = null;
        try { place.set(ctx, result); } catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(ctx, result, pending);
        if (pending != null) throw abandon(ctx, first, pending);
        return first;
    }

    private static Object unshiftMany(B1RequestContext ctx, B1Ref place, Object[] args) {
        B1Array array = (B1Array) place.get();
        B1Array result = new B1Array(array.size() + args.length - 1);
        for (int i = 1; i < args.length; i++) result.append(ctx, args[i]);
        for (int i = 0; i < array.size(); i++) {
            Object key = array.keyAt(i);
            if (key instanceof Long) result.append(ctx, array.rawAt(i));
            else result.put(ctx, key, array.rawAt(i));
        }
        if (array.walked()) result.inheritWalks(array, false, args.length - 1);
        try { place.set(ctx, result); } finally { result.release(ctx); }
        return (long) result.size();
    }

    /** Zend's HT_MAX_SIZE on 64-bit platforms: the most elements an array may have. */
    private static final long HT_MAX_SIZE = 0x40000000L;

    // ------------------------------------------------------------------ callbacks

    /** A callable argument checked as zend_parse_arg_func does, with php-src's reasons. */
    static B1Callable callback(B1RequestContext ctx, B1Builtin fn, Object callback, int index, boolean nullable) {
        if (callback == null && nullable) return null;
        // 'self::m', 'parent::m', 'static::m' (or as an array): the caller's scope and called class, deprecated
        B1RequestContext.ResolvedCallable relative = ctx.resolveRelativeCallable(fn, callback, index, nullable);
        if (relative != null) return relative.target();
        Object checked = check(ctx, callback);
        if (checked instanceof B1Callable target) return target;
        throw ctx.error("TypeError", fn.name + "(): Argument #" + (index + 1) + " ($" + fn.paramName(index)
                + ") must be a valid callback" + (nullable ? " or null" : "") + ", " + checked);
    }
    /**
     * zend_is_callable_ex of a callable value: the method it calls, or php-src's reason it is not callable (a
     * String: "function \"f\" not found or invalid function name", ...). Runs no PHP code.
     */
    static Object check(B1RequestContext ctx, Object callback) {
        if (ctx.isCallable(callback)) return ctx.callable(callback);
        Object target, method;
        if (callback instanceof String || callback instanceof B1Bytes) {
            String name = callback.toString();
            int separator = name.indexOf("::");
            if (separator < 0) return "function \"" + name + "\" not found or invalid function name";
            target = name.substring(0, separator);
            method = name.substring(separator + 2);
        } else if (callback instanceof B1Array pair) {
            if (pair.size() != 2) return "array callback must have exactly two members";
            if (!pair.contains(0L) || !pair.contains(1L)) return "array callback has to contain indices 0 and 1";
            target = pair.get(0L);
            method = pair.get(1L);
        } else return "no array or string given";
        if (!(target instanceof B1Object || target instanceof B1Closure || target instanceof B1Bytes || target instanceof String))
            return "first array member is not a valid class name or object";
        if (!(method instanceof B1Bytes || method instanceof String)) return "second array member is not a valid method";
        String owner = target instanceof B1Object obj ? ctx.typeName(obj) : target instanceof B1Closure ? "Closure" : target.toString();
        // a leading backslash names the same class ('\M::m'); php-src's "not found" message keeps the name as given
        B1RequestContext.ClassDef cls = ctx.classDefinition(ctx.folded(owner.startsWith("\\") ? owner.substring(1) : owner));
        if (cls == null) return "class \"" + owner + "\" not found";
        B1Callable found = cls.methods().get(ctx.folded(method.toString()));
        if (found == null) return "class " + cls.name() + " does not have a method \"" + method + "\"";
        if (!ctx.callableFromScopeOf(found))
            return "cannot access " + (found.visibility == 2 ? "protected" : "private") + " method " + found.display + "()";
        if (!found.isStatic && !(target instanceof B1Object)) return "non-static method " + found.display + "() cannot be called statically";
        return found;
    }

    private B1Array map(B1RequestContext ctx, B1Builtin fn, Object callback, Object first, Object[] args) {
        Checked target = checked(ctx, fn, callback, 0, true);
        Throwable pending = null;
        B1Array out = null;
        try { out = map(ctx, fn, target, callback, first, args); }
        catch (Throwable ex) { pending = ex; }
        // the result is dropped when freeing the pinned object throws (a property its later calls set)
        pending = unpinned(ctx, target, pending);
        if (pending != null) throw abandon(ctx, out, pending);
        return out;
    }
    private B1Array map(B1RequestContext ctx, B1Builtin fn, Checked target, Object callback, Object first, Object[] args) {
        B1Array[] input = new B1Array[args == null ? 1 : args.length - 1];
        input[0] = arr(ctx, fn, first, 1);
        int length = input[0].size();
        for (int i = 1; i < input.length; i++) {
            if (!(args[i + 1] instanceof B1Array extra)) throw ctx.error("TypeError", "array_map(): Argument #"
                    + (i + 2) + " must be of type array, " + ctx.argumentType(args[i + 1]) + " given");
            input[i] = extra;
            length = Math.max(length, extra.size());
        }
        if (target == null && input.length == 1) return (B1Array) B1Object.retain(input[0]);
        for (B1Array array : input) array.retain();
        B1Object.retain(callback);
        B1Array out = new B1Array(length);
        Throwable pending = null;
        try {
            for (int i = 0; i < length; i++) {
                Object value;
                if (target == null) {
                    B1Array tuple = new B1Array(input.length);
                    for (B1Array array : input) tuple.append(ctx, i < array.size() ? array.rawAt(i) : null);
                    value = tuple;
                } else if (input.length == 1) {
                    value = target.call(ctx, target.fn().forwarded(ctx, input[0], i, 0));
                } else {
                    Object[] values = new Object[input.length];
                    for (int k = 0; k < input.length; k++) if (i < input[k].size()) values[k] = target.fn().forwarded(ctx, input[k], i, k);
                    value = target.call(ctx, values);
                }
                try {
                    if (input.length == 1) out.put(ctx, input[0].keyAt(i), value);
                    else out.append(ctx, value);
                } finally { B1Object.release(ctx, value); }
            }
        } catch (Throwable ex) { pending = ex; }
        for (B1Array array : input) {
            try { array.release(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        try { B1Object.release(ctx, callback); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        if (pending != null) {
            try { out.release(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
            B1Thrown.propagate(pending);
        }
        return out;
    }

    /** array_filter(array $array, ?callable $callback = null, int $mode = 0). */
    private Object filter(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Array array = arr(ctx, fn, args[0], 0);
        Object callback = has(args, 1) ? args[1] : null;
        Checked target = checked(ctx, fn, callback, 1, true);
        // held from here, as php-src's frame holds them: $mode's deprecation can run an output handler
        array.retain();
        B1Object.retain(callback);
        B1Array result = new B1Array(0);
        Throwable pending = null;
        try {
            long mode = lng(ctx, fn, args, 2, 0);
            for (int i = 0; i < array.size(); i++) {
                Object key = array.keyAt(i), value = array.valueAt(i);
                boolean keep;
                if (target == null) keep = B1RequestContext.truth(value);
                else {
                    Object r = mode == 2 ? target.call(ctx, key) : mode == 1 ? target.call(ctx, value, key) : target.call(ctx, value);
                    try { keep = B1RequestContext.truth(r); } finally { B1Object.release(ctx, r); }
                }
                if (keep) result.put(ctx, key, array.rawAt(i) instanceof B1Ref ref && ref.shared() ? ref : value);
            }
        } catch (Throwable ex) { pending = ex; }
        try { array.release(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        try { B1Object.release(ctx, callback); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        pending = unpinned(ctx, target, pending);
        if (pending != null) {
            try { result.release(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
            B1Thrown.propagate(pending);
        }
        return result;
    }

    /** array_reduce(array $array, callable $callback, mixed $initial = null). */
    private Object reduce(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Array array = arr(ctx, fn, args[0], 0);
        Object callback = args[1];
        Checked target = checked(ctx, fn, callback, 1, false);
        Object carry = B1Object.retain(has(args, 2) ? args[2] : null);
        array.retain();
        B1Object.retain(callback);
        Throwable pending = null;
        try {
            for (int i = 0; i < array.size(); i++) {
                Object previous = carry;
                carry = target.call(ctx, carry, array.valueAt(i));
                // the old carry's destructor may throw: the new carry is then released with the throw
                B1Object.release(ctx, previous);
            }
        } catch (Throwable ex) { pending = ex; }
        try { array.release(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        try { B1Object.release(ctx, callback); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        pending = unpinned(ctx, target, pending);
        if (pending != null) {
            try { B1Object.release(ctx, carry); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
            B1Thrown.propagate(pending);
        }
        return carry;
    }

    /**
     * array_walk(array|object &$array, callable $callback, mixed $arg): the callback gets each element by reference.
     * As php_array_walk, the position moves to the next element before each call and follows the variable: a
     * deletion keeps it on its element, a copy-on-write separation of the walked array carries it (both
     * {@link B1Array.Iteration}), any other array assigned to the variable restarts the walk at that array's internal
     * pointer, and a value that is no array ends it with a TypeError.
     */
    private Object walk(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Ref place = ref(args[0]);
        Object value = deref(args[0]);
        if (value instanceof B1Object) throw ctx.unsupported("array_walk() of an object");
        if (!(value instanceof B1Array)) throw typeError(ctx, fn, 0, "object|array", value);
        Object callback = args[1];
        Checked target = checked(ctx, fn, callback, 1, false);
        boolean passArg = has(args, 2);
        Object extra = passArg ? args[2] : null;
        // held across the calls, as php-src's frame holds $arg, the callback and the target zval reference
        // (not an extra refcount on the HashTable itself, so in-place appends by the callback don't trigger COW)
        Object[] held = hold(callback, extra, place);
        B1Array.Iteration walk = new B1Array.Iteration();
        Throwable pending = null;
        try {
            if (place == null) throw ctx.unsupported("array_walk() of a value");
            // separating it can start a collection (PHP code): the callback's object is pinned already
            B1Array array = place.writable(ctx);
            boolean byRef = target.fn().byRef(0);
            // zend_hash_internal_pointer_reset_ex: the first element (an empty array calls nothing)
            if (array.size() != 0) walk.position(array, 0);
            while (array.size() != 0) {
                int pos = walk.position(array);
                if (pos < 0 || pos >= array.size()) break;
                Object key = array.keyAt(pos);
                // php-src makes the element a reference in the table as it is (no separation inside the loop)
                Object first = byRef ? array.reference(ctx, key) : array.valueAt(pos);
                walk.position(array, pos + 1);
                Object r = passArg ? target.call(ctx, first, key, extra) : target.call(ctx, first, key);
                B1Object.release(ctx, r);
                // zend_hash_iterator_pos_ex: reload the array and its position, both may have changed
                Object current = place.get();
                if (current == array) continue;
                if (current instanceof B1Object) throw ctx.unsupported("array_walk() continuing over an object");
                if (!(current instanceof B1Array next)) {
                    throw ctx.error("TypeError", "Iterated value is no longer an array or object");
                }
                if (walk.position(next) < 0) {
                    // another array: separated, its internal pointer is the position
                    next = place.writable(ctx);
                    if (walk.position(next) < 0) walk.position(next, next.cursor());
                }
                walk.keepOnly(next);
                array = next;
            }
        } catch (Throwable ex) { pending = ex; }
        walk.close();
        pending = B1Thrown.released(ctx, held[0], pending);
        pending = B1Thrown.released(ctx, held[2], pending);
        pending = B1Thrown.released(ctx, held[1], pending);
        B1Thrown.propagate(unpinned(ctx, target, pending));
        return Boolean.TRUE;
    }

    /** array_find, array_find_key, array_any, array_all (PHP 8.4): the callback gets value and key. */
    private Object find(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Array array = arr(ctx, fn, args[0], 0);
        Object callback = args[1];
        Checked target = checked(ctx, fn, callback, 1, false);
        Object[] held = hold(array, callback);
        Object result = null;
        Throwable pending = null;
        try { result = find(ctx, fn, array, target); }
        catch (Throwable ex) { pending = ex; }
        pending = unpinned(ctx, target, release(ctx, held, pending));
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }
    private Object find(B1RequestContext ctx, B1Builtin fn, B1Array array, Checked target) {
        for (int i = 0; i < array.size(); i++) {
            Object r = target.call(ctx, array.valueAt(i), array.keyAt(i));
            boolean hit;
            try { hit = B1RequestContext.truth(r); } finally { B1Object.release(ctx, r); }
            if (fn.id == ARRAY_ALL ? !hit : hit) {
                return switch (fn.id) {
                    case ARRAY_FIND -> out(array.valueAt(i));
                    case ARRAY_FIND_KEY -> array.keyAt(i);
                    case ARRAY_ANY -> Boolean.TRUE;
                    default -> Boolean.FALSE;
                };
            }
        }
        return switch (fn.id) {
            case ARRAY_ALL -> Boolean.TRUE;
            case ARRAY_ANY -> Boolean.FALSE;
            default -> null;
        };
    }

    // ------------------------------------------------------------------ slicing

    private Object slice(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Array array = arr(ctx, fn, args[0], 0);
        long start = lng(ctx, fn, args[1], 1);
        Long length = nullableLng(ctx, fn, args, 2);
        boolean preserve = bool(ctx, fn, args, 3, false);
        return array.slice(ctx, start, length == null ? Long.MAX_VALUE : length, preserve);
    }

    private Object splice(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Ref place = ref(args[0]);
        B1Array array = arr(ctx, fn, deref(args[0]), 0);
        long offset = lng(ctx, fn, args[1], 1);
        Long length = nullableLng(ctx, fn, args, 2);
        Object replacement = has(args, 3) ? args[3] : null;
        if (place == null) throw ctx.unsupported("array_splice() of a value");
        int start = array.sliceStart(offset);
        int count = array.sliceLength(start, length == null ? Long.MAX_VALUE : length);
        B1Array removed = new B1Array(count), result = new B1Array(array.size());
        for (int i = 0; i < array.size(); i++) {
            if (i == start) appendReplacement(ctx, result, replacement);
            Object key = array.keyAt(i), raw = array.rawAt(i);
            if (i >= start && i < start + count) {
                if (key instanceof Long) removed.append(ctx, array.valueAt(i)); else removed.put(ctx, key, array.valueAt(i));
            } else if (key instanceof Long) result.append(ctx, raw);
            else result.put(ctx, key, raw);
        }
        if (start >= array.size()) appendReplacement(ctx, result, replacement);
        Throwable pending = null;
        try { place.set(ctx, result); } catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(ctx, result, pending);
        if (pending != null) throw abandon(ctx, removed, pending);
        return removed;
    }
    private static void appendReplacement(B1RequestContext ctx, B1Array result, Object replacement) {
        if (replacement == null) return;
        if (replacement instanceof B1Array list) for (int i = 0; i < list.size(); i++) result.append(ctx, list.valueAt(i));
        else result.append(ctx, replacement);
    }

    private Object column(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Array rows = arr(ctx, fn, args[0], 0);
        Object column = args[1], index = has(args, 2) ? args[2] : null;
        B1Array result = new B1Array(rows.size());
        try { return column(ctx, rows, column, index, result); }
        catch (Throwable ex) { throw abandon(ctx, result, ex); }
    }
    private static B1Array column(B1RequestContext ctx, B1Array rows, Object column, Object index, B1Array result) {
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.valueAt(i);
            if (row instanceof B1Object) throw ctx.unsupported("array_column() of objects");
            if (!(row instanceof B1Array r)) continue;
            Object value;
            if (column == null) value = r;
            else {
                Object v = r.getOrMissing(ctx.arrayKey(column));
                if (v == B1Array.MISSING) continue;
                value = v instanceof B1Ref ref ? ref.get() : v;
            }
            Object key = index == null ? B1Array.MISSING : r.getOrMissing(ctx.arrayKey(index));
            if (key instanceof B1Ref ref) key = ref.get();
            if (key == B1Array.MISSING || !(key instanceof Long || key instanceof B1Bytes || key instanceof String)) result.append(ctx, value);
            else result.put(ctx, key, value);
        }
        return result;
    }

    private B1Array fill(B1RequestContext ctx, B1Builtin fn, Object start, Object count, Object value) {
        long first = lng(ctx, fn, start, 0);
        long n = lng(ctx, fn, count, 1);
        if (n < 0) throw ctx.error("ValueError", "array_fill(): Argument #2 ($count) must be greater than or equal to 0");
        if (n >= Integer.MAX_VALUE) throw ctx.error("ValueError", "array_fill(): Argument #2 ($count) is too large");
        if (n > 0 && first > Long.MAX_VALUE - (n - 1)) throw ctx.error("Error", B1Array.OCCUPIED);
        if (first == 0 && n > 0) {
            if (value instanceof Long l) return B1Array.filledLong((int) n, l.longValue());
            if (value instanceof Double d) return B1Array.filledDouble((int) n, d.doubleValue());
        }
        B1Array result = new B1Array((int) n);
        for (long i = 0; i < n; i++) {
            if (first == 0) result.append(ctx, value);
            else result.put(ctx, i == 0 ? first : first + i, value);
        }
        return result;
    }

    // ------------------------------------------------------------------ diff, intersect, unique

    private Object diff(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        for (int i = 0; i < args.length; i++) if (!(args[i] instanceof B1Array)) throw variadicArray(ctx, fn, i, args[i]);
        boolean intersect = fn.id >= ARRAY_INTERSECT;
        int kind = intersect ? fn.id - ARRAY_INTERSECT : fn.id - ARRAY_DIFF; // 0 values, 1 keys, 2 assoc
        B1Array first = (B1Array) args[0], result = new B1Array(0);
        // an element's __toString runs PHP code: the arrays stay alive whatever it does to their variables, and a
        // throw (its own, or an output handler's through an array element's warning) takes the result with it
        Object[] held = hold(args.clone());
        Throwable pending = null;
        try { diff(ctx, args, intersect, kind, first, result); }
        catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }
    private static B1Bytes asBytes(B1RequestContext ctx, Object value) {
        return value instanceof B1Bytes b ? b : B1Bytes.of(ctx.stringBytes(value));
    }
    private static B1Array diff(B1RequestContext ctx, Object[] args, boolean intersect, int kind, B1Array first,
                                B1Array result) {
        java.util.List<java.util.Set<B1Bytes>> valueSets = new java.util.ArrayList<>();
        if (kind == 0) for (int k = 1; k < args.length; k++) {
            java.util.HashSet<B1Bytes> set = new java.util.HashSet<B1Bytes>();
            B1Array other = (B1Array) args[k];
            for (int i = 0; i < other.size(); i++) set.add(asBytes(ctx, other.valueAt(i)));
            valueSets.add(set);
        }
        boolean packed = first.packed();
        for (int i = 0; i < first.size(); i++) {
            Object value = first.valueAt(i);
            Object key = packed ? null : first.keyAt(i);
            B1Bytes text = kind != 1 ? asBytes(ctx, value) : null;
            boolean inAll = true, inAny = false;
            for (int k = 1; k < args.length; k++) {
                B1Array other = (B1Array) args[k];
                boolean found;
                if (kind == 0) found = valueSets.get(k - 1).contains(text);
                else {
                    Object v = packed ? other.getLongOrMissing(i) : other.getOrMissing(key);
                    if (v instanceof B1Ref ref) v = ref.get();
                    found = v != B1Array.MISSING && (kind == 1 || java.util.Arrays.equals(ctx.stringBytes(v), text.raw()));
                }
                inAll &= found;
                inAny |= found;
            }
            if (intersect ? inAll : !inAny) {
                Object stored = first.rawAt(i) instanceof B1Ref ref && ref.shared() ? ref : value;
                if (packed) result.put(ctx, (long) i, stored);
                else result.put(ctx, key, stored);
            }
        }
        // php-src's array_intersect deletes from a duplicate of the first array, and array_diff of one element
        // returns it as is: the result's layout (array_rand) may keep the first's holes or have new ones
        result.inheritHoles(first.mayHaveHoles() || intersect && kind == 0 && result.size() < first.size());
        return result;
    }

    private Object unique(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Array array = arr(ctx, fn, args[0], 0);
        long flags = lng(ctx, fn, args, 1, 2);
        B1Array result = new B1Array(array.size());
        // as diff: the array stays alive across an element's __toString
        array.retain();
        Throwable pending = null;
        try { unique(ctx, array, flags, result); }
        catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(ctx, array, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }
    private static B1Array unique(B1RequestContext ctx, B1Array array, long flags, B1Array result) {
        if (flags == 2) {
            java.util.HashSet<B1Bytes> seen = new java.util.HashSet<B1Bytes>();
            boolean packed = array.packed();
            for (int i = 0; i < array.size(); i++) {
                Object value = array.valueAt(i);
                if (seen.add(asBytes(ctx, value))) {
                    if (packed) result.put(ctx, (long) i, value);
                    else result.put(ctx, array.keyAt(i), value);
                }
            }
            return result;
        }
        // php_array_unique with another flag: zend_sort the buckets by the comparison, keep the first of each run
        SortCore.Entry[] entries = new SortCore.Entry[array.size()];
        for (int i = 0; i < entries.length; i++) entries[i] = new SortCore.Entry(array.keyAt(i), array.rawAt(i), i);
        Comparator<SortCore.Entry> compare = SortCore.dataCompare(host(ctx), flags);
        SortCore.zendSort(entries, 0, entries.length, SortCore.stable(compare));
        boolean[] drop = new boolean[entries.length];
        int last = 0;
        for (int i = 1; i < entries.length; i++) {
            if (compare.compare(entries[last], entries[i]) == 0) drop[entries[i].order()] = true;
            else last = i;
        }
        for (int i = 0; i < array.size(); i++) if (!drop[i]) result.put(ctx, array.keyAt(i), array.valueAt(i));
        // php-src deletes the duplicates from a duplicate of the array (holes, for array_rand)
        result.inheritHoles(array.mayHaveHoles() || result.size() < array.size());
        return result;
    }

    // ------------------------------------------------------------------ range

    private Object range(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object start = args[0], end = args[1];
        Object step = has(args, 2) ? args[2] : 1L;
        if (!(step instanceof Long || step instanceof Double))
            throw typeError(ctx, fn, 2, "int|float", step);
        boolean startStr = start instanceof B1Bytes || start instanceof String;
        boolean endStr = end instanceof B1Bytes || end instanceof String;
        if (startStr && endStr) {
            byte[] sb = B1Bytes.bytes(start), eb = B1Bytes.bytes(end);
            Number sn = pl.codeloom.php.ir.PhpNumericString.parse(sb, false);
            Number en = pl.codeloom.php.ir.PhpNumericString.parse(eb, false);
            if (sn != null && en != null) {
                start = sn;
                end = en;
            } else {
                if (sb.length == 0) throw valueError(ctx, fn, 0, "must not be empty");
                if (eb.length == 0) throw valueError(ctx, fn, 1, "must not be empty");
                if (sb.length > 1) ctx.diagnostic("Warning", "range(): Argument #1 ($start) must be a single byte string if it is not a numeric string");
                if (eb.length > 1) ctx.diagnostic("Warning", "range(): Argument #2 ($end) must be a single byte string if it is not a numeric string");
                if (!(step instanceof Long st)) throw valueError(ctx, fn, 2, "must be an integer for string ranges");
                if (st == Long.MIN_VALUE) throw valueError(ctx, fn, 2, "must be greater than " + Long.MIN_VALUE);
                long by = st < 0 ? -st : st;
                if (by == 0) throw valueError(ctx, fn, 2, "cannot be 0");
                int s = sb[0] & 0xFF, e = eb[0] & 0xFF;
                if (e > s && st < 0) throw valueError(ctx, fn, 2, "must be greater than 0 for increasing ranges");
                if (s == e) {
                    B1Array single = new B1Array(1);
                    single.append(ctx, B1Bytes.single((byte) s));
                    return single;
                }
                if (Math.abs(e - s) < by)
                    throw valueError(ctx, fn, 2, "must be less than the range spanned by argument #1 ($start) and argument #2 ($end)");
                int count = (int) (Math.abs(e - s) / by) + 1;
                B1Array result = new B1Array(count);
                if (s <= e) for (int c = s; c <= e; c += (int) by) result.append(ctx, B1Bytes.single((byte) c));
                else for (int c = s; c >= e; c -= (int) by) result.append(ctx, B1Bytes.single((byte) c));
                return result;
            }
        }
        if (!(start instanceof Long || start instanceof Double) || !(end instanceof Long || end instanceof Double))
            throw ctx.unsupported("range() of non-numbers");
        if (start instanceof Long s && end instanceof Long e && step instanceof Long st) {
            // PHP_FUNCTION(range): ZEND_LONG_MIN has no positive twin, a negative step only counts down, a step
            // past the span is refused, and start == end is that one element whatever the step
            if (st == Long.MIN_VALUE) throw valueError(ctx, fn, 2, "must be greater than " + Long.MIN_VALUE);
            long by = st < 0 ? -st : st;
            if (by == 0) throw valueError(ctx, fn, 2, "cannot be 0");
            if (e > s && st < 0) throw valueError(ctx, fn, 2, "must be greater than 0 for increasing ranges");
            if (s == e) {
                B1Array single = new B1Array(1);
                single.append(ctx, s);
                return single;
            }
            if (Long.compareUnsigned(s < e ? e - s : s - e, by) < 0)
                throw valueError(ctx, fn, 2, "must be less than the range spanned by argument #1 ($start) and argument #2 ($end)");
            // RANGE_CHECK_LONG_INIT_ARRAY: the distance in unsigned arithmetic, against HT_MAX_SIZE
            long calc = Long.divideUnsigned(s <= e ? e - s : s - e, by);
            if (Long.compareUnsigned(calc, HT_MAX_SIZE - 1) >= 0)
                throw ctx.error("ValueError", "The supplied range exceeds the maximum array size by "
                        + Long.toUnsignedString(calc - HT_MAX_SIZE + 1) + " elements: start=" + s + ", end=" + e
                        + ", step=" + by + ". Calculated size: " + Long.toUnsignedString(calc) + ". Maximum size: "
                        + HT_MAX_SIZE + ".");
            B1Array result = new B1Array(0);
            if (s <= e) for (long v = s; v <= e; v += by) { result.appendLong(ctx, v); if (v > Long.MAX_VALUE - by) break; }
            else for (long v = s; v >= e; v -= by) { result.appendLong(ctx, v); if (v < Long.MIN_VALUE + by) break; }
            return result;
        }
        double s = ((Number) start).doubleValue(), e = ((Number) end).doubleValue(), st = ((Number) step).doubleValue();
        if (!Double.isFinite(s)) throw valueError(ctx, fn, 0, "must be a finite number");
        if (!Double.isFinite(e)) throw valueError(ctx, fn, 1, "must be a finite number");
        if (!Double.isFinite(st) || st == 0.0) throw valueError(ctx, fn, 2, "cannot be 0");
        double by = Math.abs(st);
        if (e > s && st < 0.0) throw valueError(ctx, fn, 2, "must be greater than 0 for increasing ranges");
        if (s == e) {
            B1Array single = new B1Array(1);
            single.append(ctx, s);
            return single;
        }
        double span = Math.abs(e - s);
        if (span < by) throw valueError(ctx, fn, 2, "must be less than the range spanned by argument #1 ($start) and argument #2 ($end)");
        long steps = (long) Math.floor(span / by + 1e-12);
        if (steps >= HT_MAX_SIZE) throw ctx.error("ValueError", "The supplied range exceeds the maximum array size");
        B1Array result = new B1Array((int) steps + 1);
        double dir = s <= e ? by : -by;
        for (long i = 0; i <= steps; i++) result.append(ctx, s + i * dir);
        return result;
    }

    // ------------------------------------------------------------------ sorting

    private Object sort(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        int id = fn.id;
        boolean user = id == USORT || id == UASORT || id == UKSORT;
        boolean byKey = id == KSORT || id == KRSORT || id == UKSORT;
        boolean reverse = id == RSORT || id == ARSORT || id == KRSORT;
        boolean keepKeys = !(id == SORT || id == RSORT || id == USORT);
        B1Ref place = ref(args[0]);
        Object value = deref(args[0]);
        if (!(value instanceof B1Array)) throw typeError(ctx, fn, 0, "array", value);
        if (place == null) throw ctx.unsupported(fn.name + "() of a value");
        Comparator<SortCore.Entry> compare;
        Object callback = null;
        Checked target = null;
        if (user) {
            callback = args[1];
            target = checked(ctx, fn, callback, 1, false);
            if (((B1Array) value).size() == 0) {
                B1Thrown.propagate(unpinned(ctx, target, null));
                return Boolean.TRUE;
            }
            boolean[] deprecated = {false};
            Checked comparison = target;
            compare = (x, y) -> {
                Object result = comparison.call(ctx, byKey ? x.key() : deref(x.value()), byKey ? y.key() : deref(y.value()));
                int order = 0;
                Throwable pending = null;
                try {
                    // the retry reads the buckets again: the first call may have assigned what a reference binds
                    order = SortCore.userResult(host(ctx), fn.name, result, deprecated, () -> comparison.call(ctx,
                            byKey ? y.key() : deref(y.value()), byKey ? x.key() : deref(x.value())));
                } catch (Throwable ex) { pending = ex; }
                B1Thrown.propagate(B1Thrown.released(ctx, result, pending));
                return order;
            };
        } else if (id == NATSORT || id == NATCASESORT) {
            compare = SortCore.dataCompare(host(ctx), 6 | (id == NATCASESORT ? 8 : 0));
        } else {
            long flags = lng(ctx, fn, args, 1, 0);
            Comparator<SortCore.Entry> base = byKey ? SortCore.keyCompare(host(ctx), flags) : SortCore.dataCompare(host(ctx), flags);
            compare = reverse ? (x, y) -> -base.compare(x, y) : base;
        }
        // the comparison's object is pinned already: separating the array can start a collection (PHP code)
        Object[] held = hold(null, callback);
        Throwable pending = null;
        try {
            B1Array array = place.writable(ctx);
            held[0] = B1Object.retain(array);
            SortCore.Entry[] entries = new SortCore.Entry[array.size()];
            for (int i = 0; i < entries.length; i++) entries[i] = new SortCore.Entry(array.keyAt(i), array.rawAt(i), i);
            SortCore.zendSort(entries, 0, entries.length, SortCore.stable(compare));
            if (place.get() != array || array.size() != entries.length)
                throw ctx.unsupported(fn.name + "() of an array its callback changed");
            int[] order = new int[entries.length];
            for (int i = 0; i < order.length; i++) order[i] = entries[i].order();
            array.reorder(order, !keepKeys);
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        B1Thrown.propagate(unpinned(ctx, target, pending));
        return Boolean.TRUE;
    }
}
