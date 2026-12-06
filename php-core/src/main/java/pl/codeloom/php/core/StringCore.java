package pl.codeloom.php.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * ext/standard/string.c's byte-level bodies, shared by both backends: Truffle's StringFunctions and B1's
 * B1StringBuiltins call these with the arguments already parsed. Strings are bytes (no locale: ASCII-only case
 * mapping, as PHP 8.2+). A function that leaves its input unchanged returns the same array, so a host can hand back
 * the string it was given; arrays the core reads are never written.
 */
public final class StringCore {
    private StringCore() {
    }

    // ------------------------------------------------------------------ case

    public static byte lowerByte(byte b) {
        return b >= 'A' && b <= 'Z' ? (byte) (b + 32) : b;
    }

    public static byte upperByte(byte b) {
        return b >= 'a' && b <= 'z' ? (byte) (b - 32) : b;
    }

    /** strtolower: the same array when there is nothing to lower. */
    public static byte[] lower(byte[] view) {
        int first = 0;
        while (first < view.length && !(view[first] >= 'A' && view[first] <= 'Z')) {
            first++;
        }
        if (first == view.length) {
            return view;
        }
        byte[] b = view.clone();
        for (int i = first; i < b.length; i++) {
            if (b[i] >= 'A' && b[i] <= 'Z') {
                b[i] += 32;
            }
        }
        return b;
    }

    /** strtoupper: the same array when there is nothing to raise. */
    public static byte[] upper(byte[] view) {
        int first = 0;
        while (first < view.length && !(view[first] >= 'a' && view[first] <= 'z')) {
            first++;
        }
        if (first == view.length) {
            return view;
        }
        byte[] b = view.clone();
        for (int i = first; i < b.length; i++) {
            if (b[i] >= 'a' && b[i] <= 'z') {
                b[i] -= 32;
            }
        }
        return b;
    }

    /** ucfirst/lcfirst: the same array when the first byte does not change. */
    public static byte[] caseFirst(byte[] s, boolean upper) {
        if (s.length == 0) {
            return s;
        }
        byte first = upper ? upperByte(s[0]) : lowerByte(s[0]);
        if (first == s[0]) {
            return s;
        }
        byte[] b = s.clone();
        b[0] = first;
        return b;
    }

    /** ucwords with the delimiters' mask. */
    public static byte[] ucwords(PhpHost host, byte[] s, byte[] delimiters) {
        if (s.length == 0) {
            return s;
        }
        boolean[] mask = charMask(host, delimiters, "ucwords");
        byte[] b = s.clone();
        boolean start = true;
        for (int i = 0; i < b.length; i++) {
            if (start) {
                b[i] = upperByte(b[i]);
            }
            start = mask[b[i] & 0xFF];
        }
        return b;
    }

    // ------------------------------------------------------------------ search

    /** The index of needle in haystack at or after from, or -1 (an empty needle is found at from). */
    public static int indexOf(byte[] haystack, byte[] needle, int from, boolean ignoreCase) {
        if (needle.length == 0) {
            return from <= haystack.length ? from : -1;
        }
        if (!ignoreCase) {
            return indexOfExact(haystack, needle, from);
        }
        int last = haystack.length - needle.length;
        byte first = lowerByte(needle[0]);
        outer:
        for (int i = from; i <= last; i++) {
            if (lowerByte(haystack[i]) != first) {
                continue;
            }
            for (int j = 1; j < needle.length; j++) {
                byte x = haystack[i + j];
                byte y = needle[j];
                if (x != y && lowerByte(x) != lowerByte(y)) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** Case-sensitive search: a tight scan for the first byte, then a (vectorized) range compare. */
    private static int indexOfExact(byte[] haystack, byte[] needle, int from) {
        byte first = needle[0];
        int rest = needle.length - 1;
        int last = haystack.length - needle.length;
        for (int i = Math.max(from, 0); i <= last; i++) {
            if (haystack[i] == first && (rest == 0
                    || Arrays.equals(haystack, i + 1, i + 1 + rest, needle, 1, needle.length))) {
                return i;
            }
        }
        return -1;
    }

    /** zend_argument_value_error's "must be contained in argument #1 ($haystack)". */
    public static RuntimeException offsetError(PhpHost host, String function, int position, String name) {
        return host.error("ValueError", function + "(): Argument #" + position + " ($" + name + ") must be "
                + "contained in argument #1 ($haystack)");
    }

    /** strpos/stripos: the index, or -1. */
    public static int strpos(PhpHost host, byte[] h, byte[] needle, long offset, boolean ignoreCase) {
        if (offset < 0) {
            offset += h.length;
        }
        if (offset < 0 || offset > h.length) {
            throw offsetError(host, ignoreCase ? "stripos" : "strpos", 3, "offset");
        }
        return indexOf(h, needle, (int) offset, ignoreCase);
    }

    /** strrpos/strripos: the index of the last match, or -1. */
    public static int strrpos(PhpHost host, byte[] h, byte[] n, long offset, boolean ignoreCase) {
        if (offset > h.length || offset < -h.length) {
            throw offsetError(host, ignoreCase ? "strripos" : "strrpos", 3, "offset");
        }
        int start;
        int limit;
        if (offset >= 0) {
            start = (int) offset;
            limit = h.length - n.length;
        } else {
            start = 0;
            limit = (int) Math.min(h.length - n.length, h.length + offset);
        }
        for (int i = limit; i >= start; i--) {
            if (regionMatches(h, i, n, ignoreCase)) {
                return i;
            }
        }
        return -1;
    }

    public static boolean regionMatches(byte[] h, int at, byte[] n, boolean ignoreCase) {
        if (at < 0 || at + n.length > h.length) {
            return false;
        }
        for (int j = 0; j < n.length; j++) {
            byte x = h[at + j];
            byte y = n[j];
            if (x != y && !(ignoreCase && lowerByte(x) == lowerByte(y))) {
                return false;
            }
        }
        return true;
    }

    public static boolean startsWith(byte[] s, byte[] prefix) {
        return regionMatches(s, 0, prefix, false);
    }

    public static boolean endsWith(byte[] s, byte[] suffix) {
        return regionMatches(s, s.length - suffix.length, suffix, false);
    }

    /** strrchr: the index of the needle's first byte's last occurrence, or -1 (an empty needle: -1). */
    public static int strrchr(byte[] h, byte[] n) {
        if (n.length == 0) {
            return -1;
        }
        for (int i = h.length - 1; i >= 0; i--) {
            if (h[i] == n[0]) {
                return i;
            }
        }
        return -1;
    }

    /** strpbrk: the index of the first byte of s that is in chars, or -1. */
    public static int strpbrk(byte[] haystack, byte[] chars) {
        for (int i = 0; i < haystack.length; i++) {
            for (byte c : chars) {
                if (haystack[i] == c) {
                    return i;
                }
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ substrings

    /**
     * substr's range of a string of n bytes: (start << 32) | end, or -1 for the empty string (php-src's rules for
     * a negative offset and length, clamped to the string).
     */
    public static long substrRange(int n, long offset, Long length) {
        long start = offset < 0 ? Math.max(0, n + offset) : offset;
        if (start > n) {
            return -1;
        }
        long end;
        if (length == null) {
            end = n;
        } else if (length < 0) {
            end = n + length;
            if (end < start) {
                return -1;
            }
        } else {
            end = Math.min(n, start + length);
        }
        return start << 32 | end;
    }

    /** substr: the same array when the range is the whole string. */
    public static byte[] substr(byte[] s, long offset, Long length) {
        long range = substrRange(s.length, offset, length);
        if (range < 0) {
            return new byte[0];
        }
        int start = (int) (range >>> 32);
        int end = (int) range;
        return start == 0 && end == s.length ? s : Arrays.copyOfRange(s, start, end);
    }

    /** substr_replace on one string: length bytes at offset replaced (a null length: to the end). */
    public static byte[] spliced(byte[] b, byte[] r, long offset, Long length) {
        long n = b.length;
        long f = offset < 0 ? Math.max(0, n + offset) : Math.min(offset, n);
        long l = length == null ? n : length;
        if (l < 0) {
            l = Math.max(0, n - f + l);
        }
        if (l > n - f) {
            l = n - f;
        }
        byte[] out = new byte[(int) (n - l + r.length)];
        System.arraycopy(b, 0, out, 0, (int) f);
        System.arraycopy(r, 0, out, (int) f, r.length);
        System.arraycopy(b, (int) (f + l), out, (int) f + r.length, (int) (n - f - l));
        return out;
    }

    /** substr_count. */
    public static long substrCount(PhpHost host, byte[] h, byte[] n, long offset, Long length) {
        if (n.length == 0) {
            throw host.error("ValueError", "substr_count(): Argument #2 ($needle) must not be empty");
        }
        if (offset < 0) {
            offset += h.length;
        }
        if (offset < 0 || offset > h.length) {
            throw offsetError(host, "substr_count", 3, "offset");
        }
        int start = (int) offset;
        int end = h.length;
        if (length != null) {
            long l = length < 0 ? length + (h.length - offset) : length;
            if (l < 0 || l > h.length - offset) {
                throw offsetError(host, "substr_count", 4, "length");
            }
            end = (int) (start + l);
        }
        long count = 0;
        int i = indexOf(h, n, start, false);
        while (i >= 0 && i + n.length <= end) {
            count++;
            i = indexOf(h, n, i + n.length, false);
        }
        return count;
    }

    /** strspn (accept) and strcspn (reject). Zero-alloc: direct scan for tiny masks, 4-long 256-bit mask otherwise. */
    public static long span(byte[] b, byte[] mask, long offset, Long length, boolean accept) {
        int n = b.length;
        int start = offset < 0 ? (int) Math.max(0L, n + offset) : (int) Math.min(offset, (long) n);
        int end = length == null ? n : length < 0 ? (int) Math.max((long) start, n + length)
                : length >= n - start ? n : start + (int) length.longValue();
        if (start >= end) {
            return 0L;
        }
        int mlen = mask.length;
        if (mlen == 0) {
            return accept ? 0L : end - start;
        }
        int i = start;
        if (mlen == 1) {
            byte t0 = mask[0];
            if (accept) {
                while (i < end && b[i] == t0) i++;
            } else {
                while (i < end && b[i] != t0) i++;
            }
            return i - start;
        }
        if (mlen == 2) {
            byte t0 = mask[0];
            byte t1 = mask[1];
            if (accept) {
                while (i < end && (b[i] == t0 || b[i] == t1)) i++;
            } else {
                while (i < end && b[i] != t0 && b[i] != t1) i++;
            }
            return i - start;
        }
        long m0 = 0L, m1 = 0L, m2 = 0L, m3 = 0L;
        for (int k = 0; k < mlen; k++) {
            int c = mask[k] & 0xFF;
            if (c < 128) {
                if (c < 64) m0 |= 1L << c; else m1 |= 1L << c;
            } else {
                if (c < 192) m2 |= 1L << c; else m3 |= 1L << c;
            }
        }
        if (!accept) {
            m0 = ~m0; m1 = ~m1; m2 = ~m2; m3 = ~m3;
        }
        while (i < end) {
            int c = b[i] & 0xFF;
            long word = c < 128 ? (c < 64 ? m0 : m1) : (c < 192 ? m2 : m3);
            if ((word & (1L << c)) == 0L) break;
            i++;
        }
        return i - start;
    }

    // ------------------------------------------------------------------ comparison

    /**
     * zend_binary_strncmp and zend_binary_strncasecmp on a from offset and b, length bytes at most: the first
     * differing bytes' difference (glibc's memcmp), else -1, 0 or 1 by the compared lengths.
     */
    public static int compare(byte[] a, int offset, byte[] b, long length, boolean ignoreCase) {
        long aLength = Math.min(length, a.length - offset);
        long bLength = Math.min(length, b.length);
        int n = (int) Math.min(aLength, bLength);
        for (int i = 0; i < n; i++) {
            int x = a[offset + i] & 0xFF;
            int y = b[i] & 0xFF;
            if (ignoreCase) {
                x = lowerByte((byte) x) & 0xFF;
                y = lowerByte((byte) y) & 0xFF;
            }
            if (x != y) {
                return x - y;
            }
        }
        return Long.compare(aLength, bLength);
    }

    /** strncmp's and strncasecmp's length check. */
    public static long nonNegative(PhpHost host, String function, long length) {
        if (length < 0) {
            throw host.error("ValueError", function + "(): Argument #3 ($length) must be greater than or equal to 0");
        }
        return length;
    }

    /** substr_compare. */
    public static long substrCompare(PhpHost host, byte[] main, byte[] other, long offset, Long length,
                                     boolean ignoreCase) {
        if (length != null && length <= 0) {
            if (length == 0) {
                return 0;
            }
            throw host.error("ValueError", "substr_compare(): Argument #4 ($length) must be greater than or equal to 0");
        }
        if (offset < 0) {
            offset = Math.max(0, main.length + offset);
        }
        if (offset > main.length) {
            throw host.error("ValueError", "substr_compare(): Argument #3 ($offset) must be contained in argument "
                    + "#1 ($haystack)");
        }
        long limit = length == null ? Math.max(main.length - offset, other.length) : length;
        return compare(main, (int) offset, other, limit, ignoreCase);
    }

    /**
     * php-src's strnatcmp_ex: leading zeros are skipped at the start only, whitespace is skipped, digit runs
     * compare as numbers (right-aligned) or, after a zero, as fractions (left-aligned).
     */
    public static int naturalCompare(byte[] a, byte[] b, boolean foldCase) {
        if (a.length == 0 || b.length == 0) {
            return a.length == b.length ? 0 : a.length > b.length ? 1 : -1;
        }
        int[] ap = {0};
        int[] bp = {0};
        boolean leading = true;
        while (true) {
            int ca = at(a, ap[0]);
            int cb = at(b, bp[0]);
            while (leading && ca == '0' && ap[0] + 1 < a.length && isDigit(a[ap[0] + 1])) {
                ca = at(a, ++ap[0]);
            }
            while (leading && cb == '0' && bp[0] + 1 < b.length && isDigit(b[bp[0] + 1])) {
                cb = at(b, ++bp[0]);
            }
            leading = false;
            while (isSpace(ca)) {
                ca = at(a, ++ap[0]);
            }
            while (isSpace(cb)) {
                cb = at(b, ++bp[0]);
            }
            if (isDigit((byte) ca) && isDigit((byte) cb)) {
                int result = ca == '0' || cb == '0' ? compareLeft(a, ap, b, bp) : compareRight(a, ap, b, bp);
                if (result != 0) {
                    return result;
                } else if (ap[0] >= a.length && bp[0] >= b.length) {
                    return 0;
                } else if (ap[0] >= a.length) {
                    return -1;
                } else if (bp[0] >= b.length) {
                    return 1;
                }
                ca = at(a, ap[0]);
                cb = at(b, bp[0]);
            }
            if (foldCase) {
                // zend_toupper_ascii: ASCII letters only
                ca = ca >= 'a' && ca <= 'z' ? ca - ('a' - 'A') : ca;
                cb = cb >= 'a' && cb <= 'z' ? cb - ('a' - 'A') : cb;
            }
            if (ca != cb) {
                return ca < cb ? -1 : 1;
            }
            ap[0]++;
            bp[0]++;
            if (ap[0] >= a.length && bp[0] >= b.length) {
                return 0;
            } else if (ap[0] >= a.length) {
                return -1;
            } else if (bp[0] >= b.length) {
                return 1;
            }
        }
    }

    /** Right-aligned digit runs: the longer run wins, else the first differing digit (kept as the bias). */
    private static int compareRight(byte[] a, int[] ap, byte[] b, int[] bp) {
        int bias = 0;
        for (;; ap[0]++, bp[0]++) {
            boolean aEnd = ap[0] >= a.length || !isDigit(a[ap[0]]);
            boolean bEnd = bp[0] >= b.length || !isDigit(b[bp[0]]);
            if (aEnd && bEnd) {
                return bias;
            } else if (aEnd) {
                return -1;
            } else if (bEnd) {
                return 1;
            } else if (bias == 0 && a[ap[0]] != b[bp[0]]) {
                bias = a[ap[0]] < b[bp[0]] ? -1 : 1;
            }
        }
    }

    /** Left-aligned (fractional) digit runs: the first differing digit wins. */
    private static int compareLeft(byte[] a, int[] ap, byte[] b, int[] bp) {
        for (;; ap[0]++, bp[0]++) {
            boolean aEnd = ap[0] >= a.length || !isDigit(a[ap[0]]);
            boolean bEnd = bp[0] >= b.length || !isDigit(b[bp[0]]);
            if (aEnd && bEnd) {
                return 0;
            } else if (aEnd) {
                return -1;
            } else if (bEnd) {
                return 1;
            } else if (a[ap[0]] != b[bp[0]]) {
                return a[ap[0]] < b[bp[0]] ? -1 : 1;
            }
        }
    }

    private static int at(byte[] bytes, int index) {
        return index < bytes.length ? bytes[index] & 0xff : 0;
    }

    private static boolean isSpace(int c) {
        return c == ' ' || c >= 9 && c <= 13;
    }

    private static boolean isDigit(byte b) {
        return b >= '0' && b <= '9';
    }

    // ------------------------------------------------------------------ trimming

    /**
     * A character set as php_charmask: "a..z" ranges allowed; a malformed range warns as from the function and
     * adds none of its dots.
     */
    public static boolean[] charMask(PhpHost host, byte[] chars, String function) {
        boolean[] mask = new boolean[256];
        int length = chars.length;
        for (int i = 0; i < length; i++) {
            int c = chars[i] & 0xFF;
            if (i + 3 < length && chars[i + 1] == '.' && chars[i + 2] == '.' && (chars[i + 3] & 0xFF) >= c) {
                for (int x = c; x <= (chars[i + 3] & 0xFF); x++) {
                    mask[x] = true;
                }
                i += 3;
            } else if (i + 1 < length && chars[i] == '.' && chars[i + 1] == '.') {
                String problem;
                if (i == 0) {
                    problem = ", no character to the left of '..'";
                } else if (i + 2 >= length) {
                    problem = ", no character to the right of '..'";
                } else if ((chars[i - 1] & 0xFF) > (chars[i + 2] & 0xFF)) {
                    problem = ", '..'-range needs to be incrementing";
                } else {
                    problem = "";
                }
                host.warning(function + "(): Invalid '..'-range" + problem);
            } else {
                mask[c] = true;
            }
        }
        return mask;
    }

    private static final boolean[] DEFAULT_TRIM = defaultTrim();

    private static boolean[] defaultTrim() {
        boolean[] mask = new boolean[256];
        for (byte b : new byte[] {' ', '\t', '\n', '\r', 0, 0x0B}) {
            mask[b & 0xFF] = true;
        }
        return mask;
    }

    /** Character lists up to this long without a '.' (so without a range) are searched instead of masked. */
    private static final int SHORT_TRIM_LIST = 8;

    /**
     * trim's range of s: (start << 32) | end. mode bit 1 trims the left, bit 2 the right; list null is the default
     * " \t\n\r\0\x0B". A short list without ranges is searched per byte, as php_charmask's mask would answer it.
     */
    public static long trimRange(PhpHost host, byte[] s, byte[] list, int mode) {
        boolean[] mask = list == null ? DEFAULT_TRIM : isShortList(list) ? null
                : charMask(host, list, mode == 3 ? "trim" : mode == 1 ? "ltrim" : "rtrim");
        int start = 0;
        int end = s.length;
        if ((mode & 1) != 0) {
            while (start < end && trims(mask, list, s[start] & 0xFF)) {
                start++;
            }
        }
        if ((mode & 2) != 0) {
            while (end > start && trims(mask, list, s[end - 1] & 0xFF)) {
                end--;
            }
        }
        return (long) start << 32 | end;
    }

    /** trim, ltrim, rtrim: the same array when nothing is trimmed. */
    public static byte[] trim(PhpHost host, byte[] s, byte[] list, int mode) {
        long range = trimRange(host, s, list, mode);
        int start = (int) (range >>> 32);
        int end = (int) range;
        return start == 0 && end == s.length ? s : Arrays.copyOfRange(s, start, end);
    }

    private static boolean isShortList(byte[] list) {
        if (list.length > SHORT_TRIM_LIST) {
            return false;
        }
        for (byte b : list) {
            if (b == '.') {
                return false;
            }
        }
        return true;
    }

    private static boolean trims(boolean[] mask, byte[] list, int c) {
        if (mask != null) {
            return mask[c];
        }
        for (byte b : list) {
            if ((b & 0xFF) == c) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ replacing

    /**
     * str_replace/str_ireplace of one search string in one subject: the same array when nothing matches (an
     * empty search matches nothing); count[0] counts the replacements.
     */
    public static byte[] replace(byte[] s, byte[] f, byte[] w, boolean ignoreCase, long[] count) {
        if (f.length == 0 || s.length < f.length) {
            return s;
        }
        int index = indexOf(s, f, 0, ignoreCase);
        if (index < 0) {
            return s;
        }
        ByteSink out = new ByteSink(s.length + Math.max(0, w.length - f.length) * 4);
        int from = 0;
        while (index >= 0) {
            out.write(s, from, index - from);
            out.write(w, 0, w.length);
            count[0]++;
            from = index + f.length;
            index = indexOf(s, f, from, ignoreCase);
        }
        out.write(s, from, s.length - from);
        return out.toByteArray();
    }

    /** strtr($s, $from, $to): byte for byte over the shorter of the two lists. */
    public static byte[] strtrChars(byte[] s, byte[] f, byte[] t) {
        int n = Math.min(f.length, t.length);
        if (n == 0) {
            return s;
        }
        byte[] map = new byte[256];
        boolean[] mapped = new boolean[256];
        for (int i = 0; i < n; i++) {
            map[f[i] & 0xFF] = t[i];
            mapped[f[i] & 0xFF] = true;
        }
        byte[] out = null;
        for (int i = 0; i < s.length; i++) {
            if (mapped[s[i] & 0xFF]) {
                if (out == null) {
                    out = s.clone();
                }
                out[i] = map[s[i] & 0xFF];
            }
        }
        return out == null ? s : out;
    }

    /**
     * strtr($s, $pairs) with the pairs' keys and values as bytes: the longest key wins at each position and
     * replaced text is not rescanned; an empty key leaves the string as it is (php-src returns it unchanged).
     */
    public static byte[] strtrPairs(byte[] s, byte[][] keys, byte[][] values) {
        if (keys.length == 0) {
            return s;
        }
        boolean singleBytes = true;
        for (byte[] key : keys) {
            if (key.length == 0) {
                return s;
            }
            singleBytes &= key.length == 1;
        }
        return singleBytes ? strtrBytes(s, keys, values) : strtrKeys(s, keys, values);
    }

    /** strtr with one-byte keys only (escaping tables like kses's): a byte-indexed table, one pass. */
    private static byte[] strtrBytes(byte[] s, byte[][] keys, byte[][] values) {
        byte[][] table = new byte[256][];
        for (int k = 0; k < keys.length; k++) {
            table[keys[k][0] & 0xff] = values[k];
        }
        int i = 0;
        while (i < s.length && table[s[i] & 0xff] == null) {
            i++;
        }
        if (i == s.length) {
            return s;
        }
        ByteSink out = new ByteSink(s.length + 16);
        out.write(s, 0, i);
        for (; i < s.length; i++) {
            byte[] value = table[s[i] & 0xff];
            if (value == null) {
                out.write(s[i]);
            } else {
                out.write(value, 0, value.length);
            }
        }
        return out.toByteArray();
    }

    /** strtr with keys of any length: keys chained per first byte, longest first. */
    private static byte[] strtrKeys(byte[] s, byte[][] keys, byte[][] values) {
        Integer[] byLength = new Integer[keys.length];
        for (int k = 0; k < keys.length; k++) {
            byLength[k] = k;
        }
        Arrays.sort(byLength, (a, b) -> Integer.compare(keys[a].length, keys[b].length));
        int[] head = new int[256];
        Arrays.fill(head, -1);
        int[] next = new int[keys.length];
        for (int k : byLength) {
            int first = keys[k][0] & 0xff;
            next[k] = head[first];
            head[first] = k;
        }
        ByteSink out = null;
        int copied = 0;
        int i = 0;
        while (i < s.length) {
            int found = -1;
            for (int k = head[s[i] & 0xff]; k >= 0; k = next[k]) {
                byte[] key = keys[k];
                if (i + key.length <= s.length && Arrays.equals(s, i, i + key.length, key, 0, key.length)) {
                    found = k;
                    break;
                }
            }
            if (found < 0) {
                i++;
                continue;
            }
            if (out == null) {
                out = new ByteSink(s.length + 16);
            }
            out.write(s, copied, i - copied);
            out.write(values[found], 0, values[found].length);
            i += keys[found].length;
            copied = i;
        }
        if (out == null) {
            return s;
        }
        out.write(s, copied, s.length - copied);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ padding, repeating, splitting

    /**
     * explode's parts of b around the separator, as {start, end} pairs: at most limit parts, the last holding the
     * rest (limit 0 is 1); a negative limit drops that many from the end. The separator must not be empty.
     */
    public static int[] explodeRanges(PhpHost host, byte[] b, byte[] sep, long limit) {
        if (sep.length == 0) {
            throw host.error("ValueError", "explode(): Argument #1 ($separator) cannot be empty");
        }
        int[] ranges = new int[8];
        int parts = 0;
        int from = 0;
        // php-src: a limit of 0 is 1 (the whole string)
        long max = limit == 0 ? 1 : limit;
        int index = indexOf(b, sep, 0, false);
        while (index >= 0 && (max < 0 || parts < max - 1)) {
            if (2 * parts + 2 > ranges.length) {
                ranges = Arrays.copyOf(ranges, ranges.length * 2);
            }
            ranges[2 * parts] = from;
            ranges[2 * parts + 1] = index;
            parts++;
            from = index + sep.length;
            index = indexOf(b, sep, from, false);
        }
        if (2 * parts + 2 > ranges.length) {
            ranges = Arrays.copyOf(ranges, ranges.length + 2);
        }
        ranges[2 * parts] = from;
        ranges[2 * parts + 1] = b.length;
        parts++;
        if (limit < 0) {
            parts = (int) Math.max(0, parts + limit);
        }
        return Arrays.copyOf(ranges, 2 * parts);
    }

    /** str_split's checked chunk length. */
    public static int splitLength(PhpHost host, long length) {
        if (length < 1) {
            throw host.error("ValueError", "str_split(): Argument #2 ($length) must be greater than 0");
        }
        return (int) Math.min(length, Integer.MAX_VALUE);
    }

    /** str_pad (type 0 left, 1 right, 2 both): the same array when there is nothing to pad. */
    public static byte[] strPad(byte[] b, long length, byte[] p, long type) {
        if (length <= b.length || p.length == 0) {
            return b;
        }
        int total = (int) length - b.length;
        int left = type == 0 ? total : type == 2 ? total / 2 : 0;
        int right = total - left;
        byte[] out = new byte[(int) length];
        for (int i = 0; i < left; i++) {
            out[i] = p[i % p.length];
        }
        System.arraycopy(b, 0, out, left, b.length);
        for (int i = 0; i < right; i++) {
            out[left + b.length + i] = p[i % p.length];
        }
        return out;
    }

    /** str_pad's checks (php-src's order: the pad string, then the type). */
    public static void checkPad(PhpHost host, byte[] pad, long type) {
        if (pad.length == 0) {
            throw host.error("ValueError", "str_pad(): Argument #3 ($pad_string) must be a non-empty string");
        }
        if (type < 0 || type > 2) {
            throw host.error("ValueError", "str_pad(): Argument #4 ($pad_type) must be STR_PAD_LEFT, STR_PAD_RIGHT, "
                    + "or STR_PAD_BOTH");
        }
    }

    /** str_repeat. */
    public static byte[] repeat(PhpHost host, byte[] b, long times) {
        if (times < 0) {
            throw host.error("ValueError", "str_repeat(): Argument #2 ($times) must be greater than or equal to 0");
        }
        byte[] out = new byte[Math.toIntExact(b.length * times)];
        for (int i = 0; i < times; i++) {
            System.arraycopy(b, 0, out, i * b.length, b.length);
        }
        return out;
    }

    /** chunk_split. */
    public static byte[] chunkSplit(PhpHost host, byte[] body, long length, byte[] end) {
        if (length <= 0) {
            throw host.error("ValueError", "chunk_split(): Argument #2 ($length) must be greater than 0");
        }
        ByteSink out = new ByteSink(body.length + end.length * (body.length / (int) Math.min(length, Integer.MAX_VALUE) + 1));
        if (length > body.length) {
            // the string and the ending, an empty string's too (php-src's BC)
            out.write(body);
            out.write(end);
            return out.toByteArray();
        }
        for (int i = 0; i < body.length; i += (int) length) {
            out.write(body, i, Math.min((int) length, body.length - i));
            out.write(end);
        }
        return out.toByteArray();
    }

    /** strrev. */
    public static byte[] strrev(byte[] s) {
        byte[] bytes = s.clone();
        for (int i = 0, j = bytes.length - 1; i < j; i++, j--) {
            byte t = bytes[i];
            bytes[i] = bytes[j];
            bytes[j] = t;
        }
        return bytes;
    }

    // ------------------------------------------------------------------ escaping

    /** addslashes. */
    public static byte[] addslashes(byte[] b) {
        ByteSink out = new ByteSink(b.length + 8);
        for (byte c : b) {
            if (c == '\'' || c == '"' || c == '\\') {
                out.write('\\');
                out.write(c);
            } else if (c == 0) {
                out.write('\\');
                out.write('0');
            } else {
                out.write(c);
            }
        }
        return out.toByteArray();
    }

    /** stripslashes. */
    public static byte[] stripslashes(byte[] b) {
        ByteSink out = new ByteSink(b.length);
        for (int i = 0; i < b.length; i++) {
            if (b[i] == '\\') {
                if (++i < b.length) {
                    out.write(b[i] == '0' ? 0 : b[i]);
                }
            } else {
                out.write(b[i]);
            }
        }
        return out.toByteArray();
    }

    /** addcslashes. */
    public static byte[] addcslashes(PhpHost host, byte[] b, byte[] chars) {
        if (b.length == 0 || chars.length == 0) {
            return b;
        }
        boolean[] mask = charMask(host, chars, "addcslashes");
        ByteSink out = new ByteSink(b.length + 8);
        for (byte c : b) {
            int u = c & 0xFF;
            if (!mask[u]) {
                out.write(c);
                continue;
            }
            out.write('\\');
            if (u < 32 || u > 126) {
                String escape = switch (u) {
                    case '\n' -> "n";
                    case '\t' -> "t";
                    case '\r' -> "r";
                    case 7 -> "a";
                    case 0x0B -> "v";
                    case '\b' -> "b";
                    case '\f' -> "f";
                    default -> String.format("%03o", u);
                };
                out.ascii(escape);
            } else {
                out.write(c);
            }
        }
        return out.toByteArray();
    }

    /** stripcslashes. */
    public static byte[] stripcslashes(byte[] b) {
        ByteSink out = new ByteSink(b.length);
        for (int i = 0; i < b.length; i++) {
            if (b[i] != '\\' || i + 1 >= b.length) {
                out.write(b[i]);
                continue;
            }
            byte c = b[++i];
            switch (c) {
                case 'n' -> out.write('\n');
                case 't' -> out.write('\t');
                case 'r' -> out.write('\r');
                case 'a' -> out.write(7);
                case 'v' -> out.write(0x0B);
                case 'b' -> out.write('\b');
                case 'f' -> out.write('\f');
                case 'x' -> {
                    int value = 0;
                    int digits = 0;
                    while (digits < 2 && i + 1 < b.length && Character.digit(b[i + 1], 16) >= 0) {
                        value = value * 16 + Character.digit(b[++i], 16);
                        digits++;
                    }
                    if (digits == 0) {
                        out.write('x');
                    } else {
                        out.write(value);
                    }
                }
                default -> {
                    if (c >= '0' && c <= '7') {
                        int value = c - '0';
                        int digits = 1;
                        while (digits < 3 && i + 1 < b.length && b[i + 1] >= '0' && b[i + 1] <= '7') {
                            value = value * 8 + (b[++i] - '0');
                            digits++;
                        }
                        out.write(value & 0xFF);
                    } else {
                        out.write(c);
                    }
                }
            }
        }
        return out.toByteArray();
    }

    /** quotemeta. */
    public static byte[] quotemeta(byte[] input) {
        ByteSink out = new ByteSink(input.length + 8);
        for (byte b : input) {
            if (".\\+*?[^]$()".indexOf(b) >= 0) {
                out.write('\\');
            }
            out.write(b);
        }
        return out.toByteArray();
    }

    /** nl2br (XHTML breaks; the is_xhtml=false form is "<br>"). */
    public static byte[] nl2br(byte[] b, boolean xhtml) {
        byte[] tag = (xhtml ? "<br />" : "<br>").getBytes(StandardCharsets.ISO_8859_1);
        ByteSink out = new ByteSink(b.length + 16);
        for (int i = 0; i < b.length; i++) {
            if (b[i] == '\r' || b[i] == '\n') {
                out.write(tag);
                out.write(b[i]);
                if (i + 1 < b.length && (b[i + 1] == '\r' || b[i + 1] == '\n') && b[i + 1] != b[i]) {
                    out.write(b[++i]);
                }
            } else {
                out.write(b[i]);
            }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ URLs and hex

    private static final byte[] HEX_UPPER = "0123456789ABCDEF".getBytes(StandardCharsets.US_ASCII);

    /** urlencode (raw: rawurlencode, RFC 3986's unreserved set, "~" kept). */
    public static byte[] urlencode(byte[] b, boolean raw) {
        ByteSink out = new ByteSink(b.length * 3 / 2 + 1);
        for (byte c : b) {
            int u = c & 0xFF;
            boolean safe = u >= 'a' && u <= 'z' || u >= 'A' && u <= 'Z' || u >= '0' && u <= '9' || u == '-' || u == '_'
                    || u == '.' || raw && u == '~';
            if (safe) {
                out.write(u);
            } else if (!raw && u == ' ') {
                out.write('+');
            } else {
                out.write('%');
                out.write(HEX_UPPER[u >> 4]);
                out.write(HEX_UPPER[u & 15]);
            }
        }
        return out.toByteArray();
    }

    /** urldecode (plusAsSpace) and rawurldecode. */
    public static byte[] urldecode(byte[] b, boolean plusAsSpace) {
        ByteSink out = new ByteSink(b.length);
        for (int i = 0; i < b.length; i++) {
            if (b[i] == '+' && plusAsSpace) {
                out.write(' ');
            } else if (b[i] == '%' && i + 2 < b.length && Character.digit(b[i + 1], 16) >= 0
                    && Character.digit(b[i + 2], 16) >= 0) {
                out.write(Character.digit(b[i + 1], 16) * 16 + Character.digit(b[i + 2], 16));
                i += 2;
            } else {
                out.write(b[i]);
            }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ numbers

    /**
     * number_format of a Long or Double: rounded half up (_php_math_number_format_ex), grouped in threes with the
     * separator, the decimals after the point.
     */
    public static byte[] numberFormat(Object number, long decimals, byte[] point, byte[] separator) {
        // a float of 2^52 or more has no fraction: formatted as the int it is (zend's own check)
        if (number instanceof Double d && Math.abs(d) >= 4503599627370496.0 && d >= -9.223372036854775808E18
                && d < 9.223372036854775807E18) {
            number = (long) (double) d;
        }
        boolean negative;
        String digits;
        String fraction = "";
        if (number instanceof Long l) {
            // _php_math_number_format_long: an unsigned magnitude, rounded half up to a negative place
            negative = l < 0;
            BigInteger magnitude = BigInteger.valueOf(l).abs();
            if (decimals < 0) {
                BigInteger power = BigInteger.TEN.pow((int) Math.min(-decimals, 20));
                BigInteger[] parts = magnitude.divideAndRemainder(power);
                magnitude = decimals < -19 ? BigInteger.ZERO : parts[0].multiply(power).add(
                        parts[1].compareTo(power.shiftRight(1)) >= 0 ? power : BigInteger.ZERO);
                negative &= magnitude.signum() != 0;
            }
            digits = magnitude.toString();
            if (decimals > 0) {
                fraction = "0".repeat((int) decimals);
            }
        } else {
            double d = (Double) number;
            negative = d < 0;
            int places = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, decimals));
            d = MathCore.round(Math.abs(d), places, 1);
            places = Math.max(0, places);
            if (!Double.isFinite(d)) {
                return (Double.isNaN(d) ? "NAN" : "INF").getBytes(StandardCharsets.US_ASCII);
            }
            negative &= d != 0;
            String printed = new BigDecimal(d).setScale(places, RoundingMode.HALF_EVEN).toPlainString();
            int dot = printed.indexOf('.');
            digits = dot < 0 ? printed : printed.substring(0, dot);
            fraction = dot < 0 ? "" : printed.substring(dot + 1);
        }
        ByteSink out = new ByteSink(digits.length() + fraction.length() + 8);
        if (negative) {
            out.write('-');
        }
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) {
                out.write(separator);
            }
            out.write(digits.charAt(i));
        }
        if (decimals > 0) {
            out.write(point).ascii(fraction);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ wrapping

    /** wordwrap, on the string decoded as UTF-8 (as Truffle PHP has it). */
    public static byte[] wordwrap(PhpHost host, byte[] s, long width, byte[] brk, boolean cut) {
        String text = new String(s, StandardCharsets.UTF_8);
        String breakText = new String(brk, StandardCharsets.UTF_8);
        if (breakText.isEmpty()) {
            throw host.error("ValueError", "wordwrap(): Argument #3 ($break) must not be empty");
        }
        if (width == 0 && cut) {
            throw host.error("ValueError", "wordwrap(): Argument #4 ($cut_long_words) cannot be true when "
                    + "argument #2 ($width) is 0");
        }
        StringBuilder out = new StringBuilder();
        int lineStart = 0;
        int lastSpace = -1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (text.startsWith(breakText, i)) {
                out.append(text, lineStart, i + breakText.length());
                i += breakText.length() - 1;
                lineStart = i + 1;
                lastSpace = -1;
                continue;
            }
            if (c == ' ') {
                if (i - lineStart >= width) {
                    out.append(text, lineStart, i).append(breakText);
                    lineStart = i + 1;
                    lastSpace = -1;
                    continue;
                }
                lastSpace = i;
            }
            if (i - lineStart >= width && lastSpace >= lineStart) {
                out.append(text, lineStart, lastSpace).append(breakText);
                lineStart = lastSpace + 1;
                lastSpace = -1;
            } else if (cut && i - lineStart >= width) {
                out.append(text, lineStart, i).append(breakText);
                lineStart = i;
            }
        }
        out.append(text.substring(lineStart));
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ paths

    /** dirname with levels (>= 1, checked by the caller). */
    public static byte[] dirname(byte[] path, long levels) {
        byte[] p = path.clone();
        int length = p.length;
        int previous;
        do {
            previous = length;
            length = zendDirname(p, length);
        } while (length < previous && --levels > 0);
        // zend_dirname writes "/" or "." over the start for the paths it reduces to one
        return Arrays.copyOf(p, length);
    }

    /** zend_dirname (unix): the length of the parent, "/" or "." written at the start when it is one of those. */
    private static int zendDirname(byte[] p, int length) {
        if (length == 0) {
            return 0;
        }
        int end = length - 1;
        while (end >= 0 && p[end] == '/') {
            end--;
        }
        if (end >= 0) {
            while (end >= 0 && p[end] != '/') {
                end--;
            }
            if (end < 0) {
                p[0] = '.';
                return 1;
            }
            while (end >= 0 && p[end] == '/') {
                end--;
            }
        }
        if (end < 0) {
            p[0] = '/';
            return 1;
        }
        return end + 1;
    }

    /** basename (php_basename in an ASCII-compatible locale: bytes). */
    public static byte[] basename(byte[] p, byte[] suffix) {
        int end = p.length - 1;
        while (end >= 0 && p[end] == '/') {
            end--;
        }
        int start = end++;
        while (start > 0 && p[start - 1] != '/') {
            start--;
        }
        if (end <= 0) {
            return new byte[0];
        }
        if (suffix.length < end - start && Arrays.equals(p, end - suffix.length, end, suffix, 0, suffix.length)) {
            end -= suffix.length;
        }
        return Arrays.copyOfRange(p, start, end);
    }

    /**
     * pathinfo's parts in php-src's order: dirname (when asked and not empty), basename, extension (when there is
     * a dot), filename, as {name, value} byte pairs. options is the PATHINFO_* mask.
     */
    public static byte[][] pathinfo(byte[] path, long options) {
        byte[][] parts = new byte[8][];
        int count = 0;
        byte[] dirname = (options & 1) != 0 ? dirname(path, 1) : new byte[0];
        if (dirname.length > 0) {
            parts[count++] = ascii("dirname");
            parts[count++] = dirname;
        }
        byte[] base = basename(path, new byte[0]);
        if ((options & 2) != 0) {
            parts[count++] = ascii("basename");
            parts[count++] = base;
        }
        int dot = base.length - 1;
        while (dot >= 0 && base[dot] != '.') {
            dot--;
        }
        if ((options & 4) != 0 && dot >= 0) {
            parts[count++] = ascii("extension");
            parts[count++] = Arrays.copyOfRange(base, dot + 1, base.length);
        }
        if ((options & 8) != 0) {
            parts[count++] = ascii("filename");
            parts[count++] = dot >= 0 ? Arrays.copyOf(base, dot) : base;
        }
        return Arrays.copyOf(parts, count);
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    // ------------------------------------------------------------------ ctype

    /** ctype_*'s test of a non-empty string's bytes (the kind's ASCII class, the C locale's). */
    public static boolean ctype(byte[] s, String kind) {
        if (s.length == 0) {
            return false;
        }
        for (byte b : s) {
            int c = b & 0xFF;
            boolean ok = switch (kind) {
                case "digit" -> c >= '0' && c <= '9';
                case "alpha" -> c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
                case "alnum" -> c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
                case "space" -> c == ' ' || c >= 9 && c <= 13;
                case "xdigit" -> Character.digit(c, 16) >= 0;
                case "upper" -> c >= 'A' && c <= 'Z';
                case "lower" -> c >= 'a' && c <= 'z';
                case "punct" -> c > 32 && c < 127 && !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9');
                case "print" -> c >= 32 && c < 127;
                case "graph" -> c > 32 && c < 127;
                case "cntrl" -> c < 32 || c == 127;
                default -> false;
            };
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ similarity

    /** levenshtein.c's reference_levdist. */
    public static long levenshtein(byte[] s1, byte[] s2, long ins, long rep, long del) {
        if (s1.length == 0) {
            return s2.length * ins;
        }
        if (s2.length == 0) {
            return s1.length * del;
        }
        if (s1.length < s2.length && ins == rep && rep == del) {
            byte[] t = s1;
            s1 = s2;
            s2 = t;
        }
        long[] p1 = new long[s2.length + 1];
        long[] p2 = new long[s2.length + 1];
        for (int i2 = 0; i2 <= s2.length; i2++) {
            p1[i2] = i2 * ins;
        }
        for (byte c : s1) {
            p2[0] = p1[0] + del;
            for (int i2 = 0; i2 < s2.length; i2++) {
                long c0 = p1[i2] + (c == s2[i2] ? 0 : rep);
                c0 = Math.min(c0, p1[i2 + 1] + del);
                p2[i2 + 1] = Math.min(c0, p2[i2] + ins);
            }
            long[] t = p1;
            p1 = p2;
            p2 = t;
        }
        return p1[s2.length];
    }

    /** php_similar_char: the longest common substring, then the same left and right of it. */
    public static long similar(byte[] t1, int from1, int len1, byte[] t2, int from2, int len2) {
        int max = 0;
        int count = 0;
        int pos1 = 0;
        int pos2 = 0;
        for (int p = 0; p < len1; p++) {
            for (int q = 0; q < len2; q++) {
                int l = 0;
                while (p + l < len1 && q + l < len2 && t1[from1 + p + l] == t2[from2 + q + l]) {
                    l++;
                }
                if (l > max) {
                    max = l;
                    count++;
                    pos1 = p;
                    pos2 = q;
                }
            }
        }
        long sum = max;
        if (sum > 0) {
            if (pos1 > 0 && pos2 > 0 && count > 1) {
                sum += similar(t1, from1, pos1, t2, from2, pos2);
            }
            if (pos1 + max < len1 && pos2 + max < len2) {
                sum += similar(t1, from1 + pos1 + max, len1 - pos1 - max, t2, from2 + pos2 + max, len2 - pos2 - max);
            }
        }
        return sum;
    }
}
