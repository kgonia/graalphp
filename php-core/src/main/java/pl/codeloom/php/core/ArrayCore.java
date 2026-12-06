package pl.codeloom.php.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * ext/standard/array.c's set operations with user callbacks and array_multisort(), shared by both backends:
 * php_array_diff and php_array_intersect (the sorted forms: array_udiff, array_diff_ukey, array_diff_uassoc,
 * array_udiff_uassoc and their intersect twins), php_array_diff_key and php_array_intersect_key with a data
 * callback (array_udiff_assoc, array_uintersect_assoc), and array_multisort's argument rules and row order. The
 * backends own the arrays: the core answers which entries stay, or the order rows take.
 */
public final class ArrayCore {
    private ArrayCore() {
    }

    /** A user callback of two arguments, as the builtin checked it; its result is owned by the caller. */
    public interface Callback {
        Object compare(Object first, Object second);
    }

    /** "f(): Argument #i [($array)] must be of type array, T given": the arrays of a variadic list (only #1 is named). */
    public static RuntimeException notArray(PhpHost host, String function, int index, Object value) {
        return host.error("TypeError", function + "(): Argument #" + (index + 1) + (index == 0 ? " ($array)" : "")
                + " must be of type array, " + CoreArgs.valueName(host, value) + " given");
    }

    /**
     * An array's buckets in order, with their positions: each value raw and borrowed (a reference stays one, read
     * at each comparison, as php-src's copied Buckets are: a callback that assigns the referenced variable frees
     * nothing a later comparison still reads).
     */
    private static SortCore.Entry[] buckets(PhpHost host, Object array) {
        SortCore.Entry[] buckets = new SortCore.Entry[host.size(array)];
        int n = 0;
        for (int p = host.first(array); p >= 0; p = host.next(array, p)) {
            buckets[n] = new SortCore.Entry(host.keyAt(array, p), host.rawAt(array, p), n);
            n++;
        }
        return buckets;
    }

    /**
     * php_array_user_compare_unstable (and its key twin): the callback's result as SortCore.userResult reads it.
     * Each call reads the operands from the buckets again (the key, or the value through a reference), as php-src
     * copies the Buckets again for the swapped retry: the first call may have assigned what a reference binds.
     */
    private static int user(PhpHost host, String function, Callback callback, SortCore.Entry x, SortCore.Entry y,
                            boolean byKey, boolean[] deprecated) {
        Object result = callback.compare(operand(host, x, byKey), operand(host, y, byKey));
        int order = 0;
        Throwable pending = null;
        try {
            order = SortCore.userResult(host, function, result, deprecated,
                    () -> callback.compare(operand(host, y, byKey), operand(host, x, byKey)));
        } catch (RuntimeException | Error e) {
            pending = e;
        }
        PhpHost.propagate(host.released(result, pending));
        return order;
    }

    /** A bucket's key, or its value read through a reference at this moment. */
    private static Object operand(PhpHost host, SortCore.Entry entry, boolean byKey) {
        return byKey ? entry.key() : host.deref(entry.value());
    }

    // ------------------------------------------------------------------ php_array_diff, php_array_intersect

    /**
     * php_array_diff (diff) or php_array_intersect over the arguments (the arrays, checked here in turn as php-src
     * does, each sorted before the next is checked): each array's buckets sorted by zend_sort without the stable
     * fallback, then the lists walked together. byValue compares values (array_udiff), else keys first, and with
     * assoc the values of equal keys too. A null callback is php-src's string comparison. The user comparisons
     * call the "current" callback, BG(user_compare_fci), switched between the two as php-src switches it (its
     * key comparisons of a third array after equal values call the data callback, as php-src's do). Returns which
     * of the first array's entries (by position) the result leaves out.
     */
    public static boolean[] sortedDiff(PhpHost host, String function, Object[] arrays, boolean diff, boolean byValue,
                                       boolean assoc, Callback dataCallback, Callback keyCallback) {
        Callback[] active = {byValue ? dataCallback : keyCallback};
        boolean[] deprecated = {false};
        Comparator<SortCore.Entry> data = dataCallback != null
                ? (x, y) -> user(host, function, active[0], x, y, false, deprecated)
                : SortCore.dataCompare(host, 2);
        Comparator<SortCore.Entry> key = keyCallback != null
                ? (x, y) -> user(host, function, active[0], x, y, true, deprecated)
                : SortCore.keyCompare(host, 2);
        int count = arrays.length;
        SortCore.Entry[][] lists = new SortCore.Entry[count][];
        for (int i = 0; i < count; i++) {
            if (!host.isArray(arrays[i])) {
                throw notArray(host, function, i, arrays[i]);
            }
            lists[i] = buckets(host, arrays[i]);
            if (lists[i].length > 1) {
                SortCore.zendSort(lists[i], 0, lists[i].length, byValue ? data : key);
            }
        }
        boolean[] removed = new boolean[lists[0].length];
        if (diff) {
            walkDiff(lists, removed, byValue, assoc, data, key, active, dataCallback, keyCallback);
        } else {
            walkIntersect(lists, removed, byValue, assoc, data, key, active, dataCallback, keyCallback);
        }
        return removed;
    }

    /** php_array_diff's walk: ptrs[0]'s entries found in another array are removed with their equal neighbours. */
    private static void walkDiff(SortCore.Entry[][] lists, boolean[] removed, boolean byValue, boolean assoc,
                                 Comparator<SortCore.Entry> data, Comparator<SortCore.Entry> key, Callback[] active,
                                 Callback dataCallback, Callback keyCallback) {
        SortCore.Entry[] list = lists[0];
        int[] ptrs = new int[lists.length];
        while (ptrs[0] < list.length) {
            if (!byValue && keyCallback != null) {
                active[0] = keyCallback;
            }
            int c = 1;
            for (int i = 1; i < lists.length; i++) {
                SortCore.Entry[] other = lists[i];
                int ptr = ptrs[i];
                if (byValue) {
                    while (ptrs[i] < other.length && 0 < (c = data.compare(list[ptrs[0]], other[ptrs[i]]))) {
                        ptrs[i]++;
                    }
                } else {
                    while (ptr < other.length && 0 != (c = key.compare(list[ptrs[0]], other[ptr]))) {
                        ptr++;
                    }
                }
                if (c == 0) {
                    if (byValue) {
                        if (ptrs[i] < other.length) {
                            ptrs[i]++;
                        }
                        break;
                    } else if (assoc) {
                        if (ptr < other.length) {
                            if (dataCallback != null) {
                                active[0] = dataCallback;
                            }
                            if (data.compare(list[ptrs[0]], other[ptr]) != 0) {
                                c = -1;
                                if (keyCallback != null) {
                                    active[0] = keyCallback;
                                }
                            } else {
                                break;
                            }
                        }
                    } else {
                        break;
                    }
                }
            }
            if (c == 0) {
                // in another array: it goes, and with values the entries equal to it
                while (true) {
                    removed[list[ptrs[0]].order()] = true;
                    if (++ptrs[0] >= list.length) {
                        return;
                    }
                    if (!byValue || data.compare(list[ptrs[0] - 1], list[ptrs[0]]) != 0) {
                        break;
                    }
                }
            } else {
                // in none: it stays, and with values the entries equal to it
                while (true) {
                    if (++ptrs[0] >= list.length) {
                        return;
                    }
                    if (!byValue || data.compare(list[ptrs[0] - 1], list[ptrs[0]]) != 0) {
                        break;
                    }
                }
            }
        }
    }

    /** php_array_intersect's walk: ptrs[0]'s entries missing from another array are removed. */
    private static void walkIntersect(SortCore.Entry[][] lists, boolean[] removed, boolean byValue, boolean assoc,
                                      Comparator<SortCore.Entry> data, Comparator<SortCore.Entry> key,
                                      Callback[] active, Callback dataCallback, Callback keyCallback) {
        SortCore.Entry[] list = lists[0];
        int[] ptrs = new int[lists.length];
        int c = 0;
        while (ptrs[0] < list.length) {
            if (!byValue && keyCallback != null) {
                active[0] = keyCallback;
            }
            int i;
            for (i = 1; i < lists.length; i++) {
                SortCore.Entry[] other = lists[i];
                if (byValue) {
                    while (ptrs[i] < other.length && 0 < (c = data.compare(list[ptrs[0]], other[ptrs[i]]))) {
                        ptrs[i]++;
                    }
                } else {
                    while (ptrs[i] < other.length && 0 < (c = key.compare(list[ptrs[0]], other[ptrs[i]]))) {
                        ptrs[i]++;
                    }
                    if (c == 0 && ptrs[i] < other.length && assoc) {
                        if (dataCallback != null) {
                            active[0] = dataCallback;
                        }
                        if (data.compare(list[ptrs[0]], other[ptrs[i]]) != 0) {
                            c = 1;
                            if (keyCallback != null) {
                                active[0] = keyCallback;
                            }
                        }
                    }
                }
                if (ptrs[i] >= other.length) {
                    // the rest of the first list is missing from this array
                    while (ptrs[0] < list.length) {
                        removed[list[ptrs[0]++].order()] = true;
                    }
                    return;
                }
                if (c != 0) {
                    break;
                }
                ptrs[i]++;
            }
            if (c != 0) {
                // not in every array: it goes, and with values the entries ordered before the other's
                while (true) {
                    removed[list[ptrs[0]].order()] = true;
                    if (++ptrs[0] >= list.length) {
                        return;
                    }
                    if (!byValue || 0 <= data.compare(list[ptrs[0]], lists[i][ptrs[i]])) {
                        break;
                    }
                }
            } else {
                // in all of them: it stays, and with values the entries equal to it
                while (true) {
                    if (++ptrs[0] >= list.length) {
                        return;
                    }
                    if (!byValue || data.compare(list[ptrs[0] - 1], list[ptrs[0]]) != 0) {
                        break;
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ php_array_diff_key, php_array_intersect_key

    /**
     * php_array_diff_key (diff) or php_array_intersect_key with a data callback (array_udiff_assoc,
     * array_uintersect_assoc) over arrays already checked: the first array's entries whose key is in none (all) of
     * the others with a value the callback finds equal (zval_user_compare: zval_get_long's sign, no bool rules).
     * Returns which of the first array's entries (by position) the result keeps.
     */
    public static boolean[] keyedDiff(PhpHost host, Object[] arrays, boolean diff, Callback callback) {
        Object first = arrays[0];
        boolean[] kept = new boolean[host.size(first)];
        int n = 0;
        for (int p = host.first(first); p >= 0; p = host.next(first, p), n++) {
            Object key = host.keyAt(first, p);
            // the slot, read again for each comparison: a callback may assign the variable a reference binds
            Object raw = host.rawAt(first, p);
            boolean ok = true;
            for (int i = 1; i < arrays.length && ok; i++) {
                Object data = host.get(arrays[i], key);
                boolean equal = data != PhpHost.MISSING && equal(host, callback, host.deref(raw), data);
                ok = diff ? !equal : equal;
            }
            kept[n] = ok;
        }
        return kept;
    }

    private static boolean equal(PhpHost host, Callback callback, Object value, Object data) {
        Object result = callback.compare(value, data);
        long order = 0;
        Throwable pending = null;
        try {
            order = host.toLong(result);
        } catch (RuntimeException | Error e) {
            pending = e;
        }
        PhpHost.propagate(host.released(result, pending));
        return order == 0;
    }

    // ------------------------------------------------------------------ array_multisort

    private static final long SORT_ASC = 4, SORT_DESC = 3, SORT_FLAG_CASE = 8;

    /** array_multisort()'s arguments parsed: which of them are the arrays, and each array's comparison. */
    public record Multisort(int[] arrays, List<Comparator<SortCore.Entry>> orders) {
    }

    /**
     * array_multisort()'s arguments (dereferenced): arrays, each followed by at most one order flag (SORT_ASC,
     * SORT_DESC) and one type flag (php_get_data_compare_func_unstable's, reversed for SORT_DESC), with php-src's
     * TypeErrors and ValueErrors; then "Array sizes are inconsistent" unless all arrays have one size.
     */
    public static Multisort multisortArguments(PhpHost host, Object[] values) {
        List<Integer> arrays = new ArrayList<>();
        List<Comparator<SortCore.Entry>> orders = new ArrayList<>();
        boolean orderAllowed = false;
        boolean typeAllowed = false;
        long order = SORT_ASC;
        long type = 0;
        for (int i = 0; i < values.length; i++) {
            Object arg = values[i];
            String argument = "array_multisort(): Argument #" + (i + 1) + (i == 0 ? " ($array)" : "");
            if (host.isArray(arg)) {
                if (i > 0) {
                    orders.add(multisortOrder(host, type, order));
                    order = SORT_ASC;
                    type = 0;
                }
                arrays.add(i);
                orderAllowed = true;
                typeAllowed = true;
            } else if (arg instanceof Long flag) {
                long kind = flag & ~SORT_FLAG_CASE;
                boolean isOrder = kind == SORT_ASC || kind == SORT_DESC;
                if (!isOrder && kind != 0 && kind != 1 && kind != 2 && kind != 6 && kind != 5) {
                    throw host.error("ValueError", argument + " must be a valid sort flag");
                }
                if (isOrder ? !orderAllowed : !typeAllowed) {
                    throw host.error("TypeError", argument
                            + " must be an array or a sort flag that has not already been specified");
                }
                if (isOrder) {
                    order = flag == SORT_DESC ? SORT_DESC : SORT_ASC;
                    orderAllowed = false;
                } else {
                    type = flag;
                    typeAllowed = false;
                }
            } else {
                throw host.error("TypeError", argument + " must be an array or a sort flag");
            }
        }
        orders.add(multisortOrder(host, type, order));
        int[] positions = new int[arrays.size()];
        for (int i = 0; i < positions.length; i++) {
            positions[i] = arrays.get(i);
        }
        int size = host.size(values[positions[0]]);
        for (int position : positions) {
            if (host.size(values[position]) != size) {
                throw host.error("ValueError", "Array sizes are inconsistent");
            }
        }
        return new Multisort(positions, orders);
    }

    /** php_get_data_compare_func_unstable for an array_multisort column, negated for SORT_DESC. */
    private static Comparator<SortCore.Entry> multisortOrder(PhpHost host, long type, long order) {
        Comparator<SortCore.Entry> compare = SortCore.dataCompare(host, type);
        return order == SORT_DESC ? (x, y) -> -compare.compare(x, y) : compare;
    }

    /**
     * The rows' order (php_multisort_compare under zend_sort: the columns in turn, then the original row): entry k
     * is the original position of the row that comes k-th. The arrays are the parsed ones, in order.
     */
    public static int[] multisortOrder(PhpHost host, Multisort plan, Object[] arrays) {
        int size = host.size(arrays[0]);
        int columns = arrays.length;
        SortCore.Entry[][] rows = new SortCore.Entry[size][columns];
        for (int i = 0; i < columns; i++) {
            SortCore.Entry[] column = buckets(host, arrays[i]);
            for (int k = 0; k < size; k++) {
                rows[k][i] = column[k];
            }
        }
        List<Comparator<SortCore.Entry>> orders = plan.orders();
        SortCore.zendSort(rows, 0, size, (x, y) -> {
            for (int i = 0; i < columns; i++) {
                int result = orders.get(i).compare(x[i], y[i]);
                if (result != 0) {
                    return result > 0 ? 1 : -1;
                }
            }
            return Integer.compare(x[0].order(), y[0].order());
        });
        int[] order = new int[size];
        for (int k = 0; k < size; k++) {
            order[k] = rows[k][0].order();
        }
        return order;
    }
}
