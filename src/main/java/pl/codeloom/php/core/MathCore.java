package pl.codeloom.php.core;

import java.math.BigDecimal;
import java.util.Locale;

/** ext/standard/math.c's arithmetic that both backends share: round(), number_format()'s rounding. */
public final class MathCore {
    private MathCore() {
    }

    /** php_intpow10. */
    private static double intpow10(int power) {
        return power < 0 || power > 22 ? Math.pow(10.0, power) : POWERS_OF_TEN[power];
    }

    private static final double[] POWERS_OF_TEN = {1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11,
        1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18, 1e19, 1e20, 1e21, 1e22};

    /** _php_math_round: to places decimal places in one of the PHP_ROUND_* modes (1 to 8). */
    public static double round(double value, int places, int mode) {
        if (!Double.isFinite(value) || value == 0.0 || places == 0 && value == Math.rint(value)) {
            return value;
        }
        places = Math.max(places, Integer.MIN_VALUE + 1);
        double exponent = intpow10(Math.abs(places));
        double tmp;
        double tmp2;
        if (value >= 0.0) {
            tmp = Math.floor(places > 0 ? value * exponent : value / exponent);
            tmp2 = tmp + 1.0;
        } else {
            tmp = Math.ceil(places > 0 ? value * exponent : value / exponent);
            tmp2 = tmp - 1.0;
        }
        if ((places > 0 ? tmp2 / exponent : tmp2 * exponent) == value) {
            tmp = tmp2;
        }
        if (Math.abs(tmp) >= 1e16) {
            return value;
        }
        tmp = roundHelper(tmp, value, exponent, places, mode);
        if (Math.abs(places) < 23) {
            return places > 0 ? tmp / exponent : tmp * exponent;
        }
        // snprintf("%15fe%d") and zend_strtod: the nearest double to the decimal
        double parsed = new BigDecimal(String.format(Locale.ROOT, "%.6f", tmp)).scaleByPowerOfTen(-places)
                .doubleValue();
        return Double.isFinite(parsed) ? parsed : value;
    }

    /** php_round_helper: integral rounded in the mode, value its unscaled original. */
    private static double roundHelper(double integral, double value, double exponent, int places, int mode) {
        double abs = Math.abs(value);
        double halfUp = integral + Math.copySign(0.5, integral);
        double half = Math.abs(places > 0 ? halfUp / exponent : halfUp * exponent);
        double zero = Math.abs(places > 0 ? integral / exponent : integral * exponent);
        double away = integral + Math.copySign(1.0, integral);
        return switch (mode) {
            case 1 -> abs >= half ? away : integral;
            case 2 -> abs > half ? away : integral;
            case 3 -> abs > half || abs == half && integral % 2.0 != 0 ? away : integral;
            case 4 -> abs > half || abs == half && integral % 2.0 == 0 ? away : integral;
            case 5 -> value > 0.0 && abs > zero ? integral + 1.0 : integral;
            case 6 -> value < 0.0 && abs > zero ? integral - 1.0 : integral;
            case 7 -> integral;
            default -> abs > zero ? away : integral;
        };
    }

    /**
     * _php_math_basetozval (bindec, hexdec, octdec, base_convert): the base's digits after whitespace and a
     * 0x/0o/0b prefix, others ignored (deprecated), an int until it overflows into a float.
     */
    public static Object baseToNumber(PhpHost host, byte[] s, int base) {
        int i = 0;
        int end = s.length;
        while (i < end && isCSpace(s[i])) {
            i++;
        }
        while (i < end && isCSpace(s[end - 1])) {
            end--;
        }
        if (end - i >= 2 && s[i] == '0') {
            int prefix = s[i + 1] | 0x20;
            if (base == 16 && prefix == 'x' || base == 8 && prefix == 'o' || base == 2 && prefix == 'b') {
                i += 2;
            }
        }
        long cutoff = Long.MAX_VALUE / base;
        long cutlim = Long.MAX_VALUE % base;
        long num = 0;
        double fnum = 0;
        boolean isFloat = false;
        boolean invalid = false;
        for (; i < end; i++) {
            int c = s[i];
            c = c >= '0' && c <= '9' ? c - '0' : c >= 'A' && c <= 'Z' ? c - 'A' + 10 : c >= 'a' && c <= 'z'
                    ? c - 'a' + 10 : 36;
            if (c >= base) {
                invalid = true;
                continue;
            }
            if (!isFloat) {
                if (num < cutoff || num == cutoff && c <= cutlim) {
                    num = num * base + c;
                    continue;
                }
                fnum = num;
                isFloat = true;
            }
            fnum = fnum * base + c;
        }
        if (invalid) {
            host.deprecated("Invalid characters passed for attempted conversion, these have been ignored");
        }
        return isFloat ? (Object) fnum : (Object) num;
    }

    /** C's isspace in the C locale. */
    private static boolean isCSpace(byte b) {
        return b == ' ' || b >= 9 && b <= 13;
    }

    /**
     * pow_function_base on numbers (Long or Double): an int to a non-negative int power by squaring, finishing in
     * doubles from what it had on an overflow; otherwise C's pow.
     */
    public static Object pow(Number x, Number y) {
        if (x instanceof Long base && y instanceof Long exponent && exponent >= 0) {
            long l1 = 1;
            long l2 = base;
            long i = exponent;
            if (i == 0) {
                return 1L;
            }
            if (l2 == 0) {
                return 0L;
            }
            while (i >= 1) {
                if (i % 2 != 0) {
                    --i;
                    if (!(mulLongs(l1, l2) instanceof Long l)) {
                        return (double) l1 * (double) l2 * Math.pow(l2, i);
                    }
                    l1 = l;
                } else {
                    i /= 2;
                    if (!(mulLongs(l2, l2) instanceof Long l)) {
                        return (double) l1 * Math.pow((double) l2 * (double) l2, i);
                    }
                    l2 = l;
                }
            }
            return l1;
        }
        return Math.pow(x.doubleValue(), y.doubleValue());
    }

    /** ZEND_SIGNED_MULTIPLY_LONG: the product, or its double on an overflow. */
    private static Object mulLongs(long a, long b) {
        long high = Math.multiplyHigh(a, b);
        long low = a * b;
        if (high == 0 && low >= 0 || high == -1 && low < 0) {
            return low;
        }
        return (double) a * (double) b;
    }

    private static final double LN2 = 6.93147180559945286227e-01;

    /** log2: the exponent, plus the logarithm of the mantissa (scaled into [sqrt(2)/2, sqrt(2)]). */
    public static double log2(double x) {
        if (!(x > 0) || Double.isInfinite(x)) {
            return Math.log(x) / LN2;
        }
        int e = Math.getExponent(x);
        if (e < Double.MIN_EXPONENT) {
            return log2(x * 0x1p54) - 54;
        }
        double m = Math.scalb(x, -e);
        if (m > 1.4142135623730951) {
            m /= 2;
            e++;
        }
        return e + Math.log(m) / LN2;
    }

    /** log($num, $base): the natural logarithm without a base; base 2 and 10 exactly, a base <= 0 a ValueError. */
    public static double log(PhpHost host, double num, Double base) {
        if (base == null) {
            return Math.log(num);
        }
        if (base == 2.0) {
            return log2(num);
        }
        if (base == 10.0) {
            return Math.log10(num);
        }
        if (base == 1.0) {
            return Double.NaN;
        }
        if (base <= 0.0) {
            throw host.error("ValueError", "log(): Argument #2 ($base) must be greater than 0");
        }
        return Math.log(num) / Math.log(base);
    }
}
