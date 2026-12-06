package pl.codeloom.php.core;

import pl.codeloom.php.ir.PhpNumericString;

import java.util.Comparator;

/**
 * ext/standard/array.c's sorting, shared by both backends: Zend/zend_sort.c's hybrid insertion sort (so user
 * comparison callbacks run in php-src's order), php_get_data_compare_func's and php_get_key_compare_func's
 * comparisons for the SORT_* flags, and the user comparison's result rules.
 */
public final class SortCore {
    private SortCore() {
    }

    /** A bucket being sorted: its key, raw value (a host reference stays one) and original position. */
    public record Entry(Object key, Object value, int order) {
    }

    /** php_get_data_compare_func's comparisons (unstable, ascending) of the entries' values. */
    public static Comparator<Entry> dataCompare(PhpHost host, long flags) {
        boolean fold = (flags & 8) != 0;
        return switch ((int) (flags & ~8L)) {
            case 1 -> (x, y) -> threeWay(host.toDouble(host.deref(x.value())), host.toDouble(host.deref(y.value())));
            case 2, 5 -> (x, y) -> stringCompare(host.toBytes(host.deref(x.value())), host.toBytes(host.deref(y.value())),
                    fold && (flags & 7) == 2);
            case 6 -> (x, y) -> StringCore.naturalCompare(host.toBytes(host.deref(x.value())),
                    host.toBytes(host.deref(y.value())), fold);
            default -> (x, y) -> host.compare(host.deref(x.value()), host.deref(y.value()));
        };
    }

    /** php_get_key_compare_func's comparisons (unstable, ascending) of the entries' keys. */
    public static Comparator<Entry> keyCompare(PhpHost host, long flags) {
        boolean fold = (flags & 8) != 0;
        return switch ((int) (flags & ~8L)) {
            case 1 -> (x, y) -> x.key() instanceof Long l && y.key() instanceof Long m ? (l > m ? 1 : -1)
                    : threeWay(keyDouble(host, x.key()), keyDouble(host, y.key()));
            case 2, 5 -> (x, y) -> stringCompare(host.toBytes(x.key()), host.toBytes(y.key()), fold && (flags & 7) == 2);
            case 6 -> (x, y) -> StringCore.naturalCompare(host.toBytes(x.key()), host.toBytes(y.key()), fold);
            default -> (x, y) -> x.key() instanceof Long l && y.key() instanceof Long m ? (l > m ? 1 : -1)
                    : host.compare(x.key(), y.key());
        };
    }

    /** zend_strtod of a string key, an int key as a double. */
    private static double keyDouble(PhpHost host, Object key) {
        if (key instanceof Long l) {
            return l;
        }
        Number number = PhpNumericString.parse(host.bytes(key), true);
        return number == null ? 0 : number.doubleValue();
    }

    /** ZEND_THREEWAY_COMPARE. */
    public static int threeWay(double a, double b) {
        return a == b ? 0 : a < b ? -1 : 1;
    }

    /** zend_binary_strcmp, or zend_binary_strcasecmp_l (ASCII case folded, the C locale's). */
    public static int stringCompare(byte[] x, byte[] y, boolean fold) {
        int lx = x.length;
        int ly = y.length;
        for (int i = 0; i < Math.min(lx, ly); i++) {
            int c = x[i] & 0xFF;
            int d = y[i] & 0xFF;
            if (fold) {
                c = c >= 'A' && c <= 'Z' ? c + 32 : c;
                d = d >= 'A' && d <= 'Z' ? d + 32 : d;
            }
            if (c != d) {
                return c - d;
            }
        }
        return Integer.compare(lx, ly);
    }

    /** The comparison with ties in their original order (RETURN_STABLE_SORT). */
    public static Comparator<Entry> stable(Comparator<Entry> unstable) {
        return (x, y) -> {
            int result = unstable.compare(x, y);
            return result != 0 ? result : Integer.compare(x.order(), y.order());
        };
    }

    /**
     * php_array_user_compare_unstable's result: zval_get_long's sign; a bool deprecated once per call of the
     * builtin (deprecated[0]), a false retried with the operands swapped through retry. The result stays the
     * caller's to release; the retry's (owned) is released here, whatever its conversion does.
     */
    public static int userResult(PhpHost host, String function, Object result, boolean[] deprecated,
                                 java.util.function.Supplier<Object> retry) {
        if (result instanceof Boolean b) {
            if (!deprecated[0]) {
                deprecated[0] = true;
                host.deprecated(function + "(): Returning bool from comparison function is deprecated, return an "
                        + "integer less than, equal to, or greater than zero");
            }
            if (!b) {
                Object swapped = retry.get();
                long order = 0;
                Throwable pending = null;
                try {
                    order = host.toLong(swapped);
                } catch (RuntimeException | Error e) {
                    pending = e;
                }
                // a destructor's throw on the release is chained onto the conversion's, not put in its place
                PhpHost.propagate(host.released(swapped, pending));
                return -Long.signum(order);
            }
        }
        return Long.signum(host.toLong(result));
    }

    // ---- zend_sort (Zend/zend_sort.c): insertion sort up to 16 elements, else a pivoted partition ----

    private static <T> void swap(T[] a, int i, int j) {
        T t = a[i];
        a[i] = a[j];
        a[j] = t;
    }

    private static <T> void sort3(T[] a, int i, int j, int k, Comparator<T> cmp) {
        if (!(cmp.compare(a[i], a[j]) > 0)) {
            if (!(cmp.compare(a[j], a[k]) > 0)) {
                return;
            }
            swap(a, j, k);
            if (cmp.compare(a[i], a[j]) > 0) {
                swap(a, i, j);
            }
            return;
        }
        if (!(cmp.compare(a[k], a[j]) > 0)) {
            swap(a, i, k);
            return;
        }
        swap(a, i, j);
        if (cmp.compare(a[j], a[k]) > 0) {
            swap(a, j, k);
        }
    }

    private static <T> void sort4(T[] a, int i, int j, int k, int l, Comparator<T> cmp) {
        sort3(a, i, j, k, cmp);
        if (cmp.compare(a[k], a[l]) > 0) {
            swap(a, k, l);
            if (cmp.compare(a[j], a[k]) > 0) {
                swap(a, j, k);
                if (cmp.compare(a[i], a[j]) > 0) {
                    swap(a, i, j);
                }
            }
        }
    }

    private static <T> void sort5(T[] a, int i, int j, int k, int l, int m, Comparator<T> cmp) {
        sort4(a, i, j, k, l, cmp);
        if (cmp.compare(a[l], a[m]) > 0) {
            swap(a, l, m);
            if (cmp.compare(a[k], a[l]) > 0) {
                swap(a, k, l);
                if (cmp.compare(a[j], a[k]) > 0) {
                    swap(a, j, k);
                    if (cmp.compare(a[i], a[j]) > 0) {
                        swap(a, i, j);
                    }
                }
            }
        }
    }

    /** zend_insert_sort; elements move by successive swaps, as php-src's swp calls. */
    private static <T> void insertSort(T[] a, int start, int n, Comparator<T> cmp) {
        switch (n) {
            case 0, 1 -> {
            }
            case 2 -> {
                if (cmp.compare(a[start], a[start + 1]) > 0) {
                    swap(a, start, start + 1);
                }
            }
            case 3 -> sort3(a, start, start + 1, start + 2, cmp);
            case 4 -> sort4(a, start, start + 1, start + 2, start + 3, cmp);
            case 5 -> sort5(a, start, start + 1, start + 2, start + 3, start + 4, cmp);
            default -> {
                int end = start + n;
                int sentry = start + 6;
                for (int i = start + 1; i < sentry; i++) {
                    int j = i - 1;
                    if (!(cmp.compare(a[j], a[i]) > 0)) {
                        continue;
                    }
                    while (j != start) {
                        j--;
                        if (!(cmp.compare(a[j], a[i]) > 0)) {
                            j++;
                            break;
                        }
                    }
                    for (int k = i; k > j; k--) {
                        swap(a, k, k - 1);
                    }
                }
                for (int i = sentry; i < end; i++) {
                    int j = i - 1;
                    if (!(cmp.compare(a[j], a[i]) > 0)) {
                        continue;
                    }
                    while (true) {
                        j -= 2;
                        if (!(cmp.compare(a[j], a[i]) > 0)) {
                            j++;
                            if (!(cmp.compare(a[j], a[i]) > 0)) {
                                j++;
                            }
                            break;
                        }
                        if (j == start) {
                            break;
                        }
                        if (j == start + 1) {
                            j--;
                            if (cmp.compare(a[i], a[j]) > 0) {
                                j++;
                            }
                            break;
                        }
                    }
                    for (int k = i; k > j; k--) {
                        swap(a, k, k - 1);
                    }
                }
            }
        }
    }

    /** zend_sort. */
    public static <T> void zendSort(T[] a, int start, int n, Comparator<T> cmp) {
        while (true) {
            if (n <= 16) {
                insertSort(a, start, n, cmp);
                return;
            }
            int end = start + n;
            int offset = n >> 1;
            int pivot = start + offset;
            if ((n >> 10) != 0) {
                int delta = offset >> 1;
                sort5(a, start, start + delta, pivot, pivot + delta, end - 1, cmp);
            } else {
                sort3(a, start, pivot, end - 1, cmp);
            }
            swap(a, start + 1, pivot);
            pivot = start + 1;
            int i = pivot + 1;
            int j = end - 1;
            partition:
            while (true) {
                while (cmp.compare(a[pivot], a[i]) > 0) {
                    i++;
                    if (i == j) {
                        break partition;
                    }
                }
                j--;
                if (j == i) {
                    break;
                }
                while (cmp.compare(a[j], a[pivot]) > 0) {
                    j--;
                    if (j == i) {
                        break partition;
                    }
                }
                swap(a, i, j);
                i++;
                if (i == j) {
                    break;
                }
            }
            swap(a, pivot, i - 1);
            if ((i - 1) - start < end - i) {
                zendSort(a, start, i - start - 1, cmp);
                n = end - i;
                start = i;
            } else {
                zendSort(a, i, end - i, cmp);
                n = i - start - 1;
            }
        }
    }
}
