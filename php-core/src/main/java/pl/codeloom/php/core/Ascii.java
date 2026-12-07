package pl.codeloom.php.core;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/** PHP folds the case of names (functions, classes, charsets) for ASCII letters only, plus SWAR ASCII checks. */
public final class Ascii {
    private static final VarHandle LONG_LE =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    private static final long HIGH_BITS = 0x8080808080808080L;

    private Ascii() {
    }

    /** Returns true when every byte in {@code s} is 7-bit ASCII (0x00..0x7F), scanning 8 bytes at a time. */
    public static boolean isAscii(byte[] s) {
        return firstNonAscii(s) < 0;
    }

    /** Returns the index of the first non-ASCII byte (>= 0x80), or -1 when all bytes are ASCII. */
    public static int firstNonAscii(byte[] s) {
        int len = s.length;
        int i = 0;
        int limit = len - 7;
        for (; i < limit; i += 8) {
            long word = (long) LONG_LE.get(s, i);
            if ((word & HIGH_BITS) != 0L) {
                return i + (Long.numberOfTrailingZeros(word & HIGH_BITS) >>> 3);
            }
        }
        for (; i < len; i++) {
            if (s[i] < 0) {
                return i;
            }
        }
        return -1;
    }

    public static String lower(String s) {
        int i = 0;
        while (i < s.length() && !(s.charAt(i) >= 'A' && s.charAt(i) <= 'Z')) {
            i++;
        }
        if (i == s.length()) {
            return s;
        }
        char[] chars = s.toCharArray();
        for (; i < chars.length; i++) {
            if (chars[i] >= 'A' && chars[i] <= 'Z') {
                chars[i] += 'a' - 'A';
            }
        }
        return new String(chars);
    }

    public static String upper(String s) {
        int i = 0;
        while (i < s.length() && !(s.charAt(i) >= 'a' && s.charAt(i) <= 'z')) {
            i++;
        }
        if (i == s.length()) {
            return s;
        }
        char[] chars = s.toCharArray();
        for (; i < chars.length; i++) {
            if (chars[i] >= 'a' && chars[i] <= 'z') {
                chars[i] -= 'a' - 'A';
            }
        }
        return new String(chars);
    }
}
