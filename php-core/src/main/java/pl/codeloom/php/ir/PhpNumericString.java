package pl.codeloom.php.ir;

/** PHP numeric-string grammar used by both backends. */
public final class PhpNumericString {
    private PhpNumericString() {}

    private static boolean isWhitespace(int b) {
        return b == ' ' || b == '\t' || b == '\n' || b == '\r' || b == 0x0B || b == '\f';
    }

    /** zend_strtol for intval with an explicit non-decimal base. Accumulate negative
     * values so the most negative integer is representable; overflow saturates. */
    public static long parseBase(byte[] bytes, int base) {
        if (base != 0 && (base < 2 || base > 36)) return 0;
        int i = 0;
        while (i < bytes.length && isWhitespace(bytes[i])) i++;
        boolean negative = i < bytes.length && bytes[i] == '-';
        if (negative || i < bytes.length && bytes[i] == '+') i++;
        if (i + 1 < bytes.length && bytes[i] == '0') {
            int prefix = bytes[i+1] | 32;
            int radix = prefix == 'x' ? 16 : prefix == 'b' ? 2 : 0;
            if (radix != 0 && (base == 0 || base == radix)) { base = radix; i += 2; }
        }
        if (base == 0) base = i < bytes.length && bytes[i] == '0' ? 8 : 10;
        long result = 0, limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
        while (i < bytes.length) {
            int digit = Character.digit(bytes[i++],base);
            if (digit < 0) break;
            if (result < limit / base || result * base < limit + digit)
                return negative ? Long.MIN_VALUE : Long.MAX_VALUE;
            result = result * base - digit;
        }
        return negative ? result : -result;
    }

    /**
     * Parses a PHP numeric string as php-src's _is_numeric_string_ex does: optional leading whitespace, sign,
     * digits, fraction and exponent, optional trailing whitespace. Returns Long or Double, or null when the
     * string isn't numeric. With allowTrailing, a numeric prefix followed by other bytes ("12abc") also counts,
     * as in arithmetic and (int) casts.
     */
    public static Number parse(byte[] s, boolean allowTrailing) {
        return parse(s, s.length, allowTrailing);
    }

    /**
     * Parses a PHP numeric string prefix {@code s[0..len)} as php-src's _is_numeric_string_ex does.
     * Avoids allocating a {@link String} on the common integer fast path.
     */
    public static Number parse(byte[] s, int len, boolean allowTrailing) {
        int i = 0;
        while (i < len && isWhitespace(s[i])) {
            i++;
        }
        int start = i;
        boolean negative = false;
        if (i < len && (s[i] == '+' || s[i] == '-')) {
            negative = s[i] == '-';
            i++;
        }
        int digitsStart = i;
        while (i < len && s[i] >= '0' && s[i] <= '9') {
            i++;
        }
        int intDigits = i - digitsStart;
        boolean isDouble = false;
        int fracDigits = 0;
        if (i < len && s[i] == '.') {
            int j = i + 1;
            while (j < len && s[j] >= '0' && s[j] <= '9') {
                j++;
            }
            fracDigits = j - i - 1;
            if (intDigits > 0 || fracDigits > 0) {
                isDouble = true;
                i = j;
            }
        }
        if (intDigits == 0 && fracDigits == 0) {
            return null;
        }
        if (i < len && (s[i] == 'e' || s[i] == 'E')) {
            int j = i + 1;
            if (j < len && (s[j] == '+' || s[j] == '-')) {
                j++;
            }
            int expStart = j;
            while (j < len && s[j] >= '0' && s[j] <= '9') {
                j++;
            }
            if (j > expStart) {
                isDouble = true;
                i = j;
            }
        }
        int end = i;
        while (i < len && isWhitespace(s[i])) {
            i++;
        }
        if (i < len && !allowTrailing) {
            return null;
        }
        if (!isDouble) {
            long acc = 0;
            long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
            boolean overflow = false;
            for (int k = digitsStart; k < end; k++) {
                int digit = s[k] - '0';
                if (acc < limit / 10) { overflow = true; break; }
                acc *= 10;
                if (acc < limit + digit) { overflow = true; break; }
                acc -= digit;
            }
            if (!overflow) {
                return Long.valueOf(negative ? acc : -acc);
            }
            String text = new String(s, start, end - start, java.nio.charset.StandardCharsets.ISO_8859_1);
            return Double.parseDouble(text);
        }
        String text = new String(s, start, end - start, java.nio.charset.StandardCharsets.ISO_8859_1);
        return Double.parseDouble(text);
    }

    /**
     * Zero-allocation fast path for PHP {@code (int)} cast of a byte string {@code s[0..len)}.
     * Matches {@code parse(s, len, true)} followed by finite-double-to-long truncation without boxing {@link Long}
     * or allocating {@link String} on integer strings.
     */
    public static long parseLongCast(byte[] s, int len) {
        int i = 0;
        while (i < len && isWhitespace(s[i])) {
            i++;
        }
        int start = i;
        boolean negative = false;
        if (i < len && (s[i] == '+' || s[i] == '-')) {
            negative = s[i] == '-';
            i++;
        }
        int digitsStart = i;
        while (i < len && s[i] >= '0' && s[i] <= '9') {
            i++;
        }
        int intDigits = i - digitsStart;
        boolean isDouble = false;
        int fracDigits = 0;
        if (i < len && s[i] == '.') {
            int j = i + 1;
            while (j < len && s[j] >= '0' && s[j] <= '9') {
                j++;
            }
            fracDigits = j - i - 1;
            if (intDigits > 0 || fracDigits > 0) {
                isDouble = true;
                i = j;
            }
        }
        if (intDigits == 0 && fracDigits == 0) {
            return 0L;
        }
        if (i < len && (s[i] == 'e' || s[i] == 'E')) {
            int j = i + 1;
            if (j < len && (s[j] == '+' || s[j] == '-')) {
                j++;
            }
            int expStart = j;
            while (j < len && s[j] >= '0' && s[j] <= '9') {
                j++;
            }
            if (j > expStart) {
                isDouble = true;
                i = j;
            }
        }
        int end = i;
        if (!isDouble) {
            long acc = 0;
            long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
            boolean overflow = false;
            for (int k = digitsStart; k < end; k++) {
                int digit = s[k] - '0';
                if (acc < limit / 10) { overflow = true; break; }
                acc *= 10;
                if (acc < limit + digit) { overflow = true; break; }
                acc -= digit;
            }
            if (!overflow) {
                return negative ? acc : -acc;
            }
        }
        double d = Double.parseDouble(new String(s, start, end - start, java.nio.charset.StandardCharsets.ISO_8859_1));
        return Double.isFinite(d) ? (long) d : 0L;
    }

}
