package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;

/**
 * zend_ini_parse_quantity's value (signed), as OnUpdateLong stores an integer setting: a decimal, octal (a leading
 * 0, or 0o), hexadecimal (0x) or binary (0b) integer with an optional K, M or G multiplier; what isn't a clean
 * quantity falls back as php-src's does (the warning it raises belongs to ini_set, not to the reader).
 */
public final class IniQuantity {
    private IniQuantity() {
    }

    /** The value php-src stores for the setting's text. */
    public static long parse(String text) {
        byte[] str = text.getBytes(StandardCharsets.UTF_8);
        int digits = 0;
        int end = str.length;
        while (digits < end && SerializeCore.isBlank(at(str, digits))) {
            digits++;
        }
        while (digits < end && SerializeCore.isBlank(at(str, end - 1))) {
            end--;
        }
        if (digits == end) {
            return 0;
        }
        boolean negative = false;
        if (at(str, digits) == '+') {
            digits++;
        } else if (at(str, digits) == '-') {
            negative = true;
            digits++;
        }
        if (!isDigit(at(str, digits))) {
            return 0;
        }
        int base = 0;
        if (at(str, digits) == '0' && !isDigit(at(str, digits + 1))) {
            if (digits + 1 == end) {
                return 0;
            }
            switch (at(str, digits + 1)) {
                case 'g', 'G', 'm', 'M', 'k', 'K' -> base = -1;
                case 'x', 'X' -> base = 16;
                case 'o', 'O' -> base = 8;
                case 'b', 'B' -> base = 2;
                default -> {
                    return 0;
                }
            }
            if (base > 0) {
                digits += 2;
                if (digits == end || digits != consumePrefix(str, digits, end, base)) {
                    return 0;
                }
            } else {
                base = 0;
            }
        }
        long[] parsed = strtoul(str, digits, base);
        long value = parsed[0];
        int digitsEnd = (int) parsed[1];
        if (parsed[2] == 0 && !(negative && value == Long.MIN_VALUE) && value >= 0 && negative) {
            value = -value;
        }
        if (digitsEnd == digits) {
            return 0;
        }
        while (digitsEnd < end && SerializeCore.isBlank(at(str, digitsEnd))) {
            digitsEnd++;
        }
        if (digitsEnd != end) {
            long factor;
            switch (at(str, end - 1)) {
                case 'g', 'G' -> factor = 1L << 30;
                case 'm', 'M' -> factor = 1L << 20;
                case 'k', 'K' -> factor = 1L << 10;
                default -> {
                    return value;
                }
            }
            value *= factor;
        }
        return value;
    }

    /** zend_ini_consume_quantity_prefix: past whitespace, a sign and a base prefix (0b only outside base 16). */
    private static int consumePrefix(byte[] str, int digits, int end, int base) {
        int consumed = digits;
        while (consumed < end && SerializeCore.isBlank(at(str, consumed))) {
            consumed++;
        }
        if (at(str, consumed) == '+' || at(str, consumed) == '-') {
            consumed++;
        }
        if (at(str, consumed) == '0' && !isDigit(at(str, consumed + 1))) {
            if (consumed + 1 == end) {
                return consumed;
            }
            switch (at(str, consumed + 1)) {
                case 'x', 'X', 'o', 'O' -> consumed += 2;
                case 'b', 'B' -> {
                    if (base != 16) {
                        consumed += 2;
                    }
                }
                default -> {
                }
            }
        }
        return consumed;
    }

    /**
     * C's strtoul from index i: {value, the index after the digits (i when there are none), 1 on overflow (the value
     * then ULONG_MAX)}. Base 0 reads a 0x prefix as hexadecimal and a leading 0 as octal.
     */
    private static long[] strtoul(byte[] str, int i, int base) {
        int p = i;
        while (SerializeCore.isBlank(at(str, p))) {
            p++;
        }
        boolean negative = false;
        if (at(str, p) == '+' || at(str, p) == '-') {
            negative = at(str, p) == '-';
            p++;
        }
        if ((base == 0 || base == 16) && at(str, p) == '0' && (at(str, p + 1) | 0x20) == 'x'
                && Character.digit(at(str, p + 2), 16) >= 0) {
            p += 2;
            base = 16;
        } else if (base == 0) {
            base = at(str, p) == '0' ? 8 : 10;
        }
        int start = p;
        long value = 0;
        boolean overflow = false;
        for (int d; (d = Character.digit(at(str, p), base)) >= 0 && at(str, p) < 0x80; p++) {
            long high = Math.unsignedMultiplyHigh(value, base);
            long product = value * base;
            long sum = product + d;
            if (high != 0 || Long.compareUnsigned(sum, product) < 0) {
                overflow = true;
            }
            value = sum;
        }
        if (p == start) {
            return new long[] {0, i, 0};
        }
        if (overflow) {
            return new long[] {-1, p, 1};
        }
        return new long[] {negative ? -value : value, p, 0};
    }

    private static int at(byte[] str, int i) {
        return i < str.length ? str[i] & 0xFF : 0;
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }
}
