package pl.codeloom.php.core;

import java.util.Arrays;

/**
 * pack() and unpack() as ext/standard/pack.c on a little-endian machine with a 4-byte int and an 8-byte long. The
 * shared core's: Truffle PHP's Pack and B1's binary builtins call it.
 */
public final class PackCore {
    private PackCore() {
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    /** atoi on the digits at i: strtol's value (saturated at a long's bounds) cast to a C int. */
    private static int atoi(byte[] format, int i, int length) {
        long value = 0;
        for (; i < length && isDigit(format[i]); i++) {
            int digit = format[i] - '0';
            value = value > (Long.MAX_VALUE - digit) / 10 ? Long.MAX_VALUE : value * 10 + digit;
        }
        return (int) value;
    }

    private static int unitSize(char code) {
        return switch (code) {
            case 'a', 'A', 'Z', 'c', 'C', 'x', 'h', 'H' -> 1;
            case 's', 'S', 'n', 'v' -> 2;
            case 'i', 'I', 'l', 'L', 'N', 'V', 'f', 'g', 'G' -> 4;
            case 'q', 'Q', 'J', 'P', 'd', 'e', 'E' -> 8;
            default -> 0;
        };
    }

    /**
     * Outputs of more than this many bytes (64 MiB) are declined ({@link PhpHost#unmodeled}), as B1 declines
     * random_bytes() from the same size: B1 enforces no memory limit. php-src allocates the string against
     * memory_limit (128M by default, which the allocation and the script's own use share): PHP serves outputs up to
     * roughly that limit and stops the script with its memory-limit fatal beyond it, so between 64 MiB and the
     * limit B1 declines what PHP serves. Truffle PHP goes on and allocates the string.
     */
    private static final int OUTPUT_LIMIT = 1 << 26;

    /** The longest string a Java array holds. */
    private static final int ARRAY_LIMIT = Integer.MAX_VALUE - 8;

    /**
     * PHP_FUNCTION(pack) after its format: values is the caller's own array of the arguments, which it holds (B1
     * counts them, see B1Module.hold): a string code's '*' converts its argument in place (try_convert_to_string,
     * an object's __toString once), and the original is then released, both its frame slot
     * ({@link PhpHost#argumentConverted}) and the hold, as php-src's frame lets it go. A destructor's throw from that
     * release is pending, as EG(exception) is in php-src: pack() goes on, a later
     * throw takes it as its previous, and a later object is not converted (zend_call_function calls nothing while
     * an exception is pending, and the failed cast adds no Error).
     */
    public static byte[] pack(PhpHost host, byte[] format, Object[] values) {
        Throwable pending = null;
        try {
            int formatLength = format.length;
            int numArgs = values.length;
            char[] codes = new char[formatLength];
            int[] counts = new int[formatLength];
            int formatCount = 0;
            int currentArg = 0;
            for (int i = 0; i < formatLength; formatCount++) {
                char code = (char) (format[i++] & 0xFF);
                int arg = 1;
                if (i < formatLength) {
                    if (format[i] == '*') {
                        arg = -1;
                        i++;
                    } else if (isDigit(format[i])) {
                        arg = atoi(format, i, formatLength);
                        while (i < formatLength && isDigit(format[i])) {
                            i++;
                        }
                    }
                }
                switch (code) {
                    case 'x', 'X', '@' -> {
                        if (arg < 0) {
                            host.warning("pack(): Type " + code + ": '*' ignored");
                            arg = 1;
                        }
                    }
                    case 'a', 'A', 'Z', 'h', 'H' -> {
                        if (currentArg >= numArgs) {
                            throw host.error("ValueError", "Type " + code + ": not enough arguments");
                        }
                        if (arg < 0) {
                            Object value = values[currentArg];
                            if (!host.isString(value)) {
                                if (pending != null && (host.isObject(value) || host.isArray(value))) {
                                    // try_convert_to_string fails while an exception is pending: an object's cast
                                    // calls nothing, an array's warns first ("Array to string conversion")
                                    if (host.isArray(value)) {
                                        host.toBytes(value);
                                    }
                                    PhpHost.propagate(pending);
                                }
                                values[currentArg] = host.string(host.toBytes(value));
                                host.argumentConverted(value, "pack", currentArg + 2);
                                pending = host.released(value, pending);
                            }
                            arg = host.bytes(values[currentArg]).length + (code == 'Z' ? 1 : 0);
                        }
                        currentArg++;
                    }
                    case 'q', 'Q', 'J', 'P', 'c', 'C', 's', 'S', 'i', 'I', 'l', 'L', 'n', 'N', 'v', 'V', 'f', 'g',
                         'G', 'd', 'e', 'E' -> {
                        if (arg < 0) {
                            arg = numArgs - currentArg;
                        }
                        if (currentArg > Integer.MAX_VALUE - arg || (currentArg += arg) > numArgs) {
                            throw host.error("ValueError", "Type " + code + ": too few arguments");
                        }
                    }
                    default -> throw host.error("ValueError", typeMessage(code, ": unknown format code"));
                }
                codes[formatCount] = code;
                counts[formatCount] = arg;
            }
            if (currentArg < numArgs) {
                host.warning("pack(): " + (numArgs - currentArg) + " arguments unused");
            }
            int outputSize = outputSize(host, codes, counts, formatCount);
            if (outputSize > OUTPUT_LIMIT) {
                host.unmodeled("pack() of a " + outputSize + "-byte string (B1 models no memory_limit: PHP's "
                        + "memory_limit decides whether it is served or stops the script)");
                if (outputSize > ARRAY_LIMIT) {
                    throw new OutOfMemoryError("pack() of a " + outputSize + "-byte string");
                }
            }
            byte[] output = write(host, codes, counts, formatCount, values, new byte[outputSize], pending != null);
            PhpHost.propagate(pending);
            return output;
        } catch (RuntimeException | Error thrown) {
            // php-src throws with the destructor's exception pending: the newer one goes on, that one its previous
            PhpHost.propagate(host.chained(thrown, pending));
            throw thrown;
        }
    }

    /**
     * "Type %c..." as zend_value_error makes it: a C string, so a NUL code ends the message, and the code is its own
     * byte (one past ASCII too).
     */
    private static byte[] typeMessage(char code, String rest) {
        if (code == 0) {
            return "Type ".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        return ("Type " + code + rest).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /** The output's size, the "outside of string" warnings on the way (php-src's second pass). */
    private static int outputSize(PhpHost host, char[] codes, int[] counts, int formatCount) {
        int outputPos = 0;
        int outputSize = 0;
        for (int i = 0; i < formatCount; i++) {
            char code = codes[i];
            int arg = counts[i];
            if (code == 'h' || code == 'H') {
                arg = arg / 2 + arg % 2;
            }
            int unit = unitSize(code);
            if (unit > 0) {
                if (arg < 0 || (Integer.MAX_VALUE - outputPos) / unit < arg) {
                    throw host.error("ValueError", "Type " + code + ": integer overflow in format string");
                }
                outputPos += arg * unit;
            } else if (code == 'X') {
                outputPos -= arg;
                if (outputPos < 0) {
                    host.warning("pack(): Type X: outside of string");
                    outputPos = 0;
                }
            } else if (code == '@') {
                outputPos = arg;
            }
            outputSize = Math.max(outputSize, outputPos);
        }
        return outputSize;
    }

    /** The packing proper (php-src's third pass); the packed bytes. */
    private static byte[] write(PhpHost host, char[] codes, int[] counts, int formatCount, Object[] values,
                                byte[] output, boolean exceptionPending) {
        int outputPos = 0;
        int currentArg = 0;
        for (int i = 0; i < formatCount; i++) {
            char code = codes[i];
            int arg = counts[i];
            switch (code) {
                case 'a', 'A', 'Z' -> {
                    int copy = code != 'Z' ? arg : Math.max(0, arg - 1);
                    byte[] str = string(host, values[currentArg++], exceptionPending);
                    Arrays.fill(output, outputPos, outputPos + arg, (byte) (code == 'A' ? ' ' : 0));
                    System.arraycopy(str, 0, output, outputPos, Math.min(str.length, copy));
                    outputPos += arg;
                }
                case 'h', 'H' -> outputPos = hex(host, code, arg, string(host, values[currentArg++], exceptionPending),
                        output, outputPos);
                case 'c', 'C', 's', 'S', 'n', 'v', 'i', 'I', 'l', 'L', 'N', 'V', 'q', 'Q', 'J', 'P' -> {
                    int size = unitSize(code);
                    boolean big = code == 'n' || code == 'N' || code == 'J';
                    for (int k = 0; k < arg; k++) {
                        long value = host.toLong(values[currentArg++]);
                        for (int b = 0; b < size; b++) {
                            output[outputPos + (big ? size - 1 - b : b)] = (byte) (value >>> (8 * b));
                        }
                        outputPos += size;
                    }
                }
                case 'f', 'g', 'G', 'd', 'e', 'E' -> {
                    boolean single = code == 'f' || code == 'g' || code == 'G';
                    boolean big = code == 'G' || code == 'E';
                    int size = single ? 4 : 8;
                    for (int k = 0; k < arg; k++) {
                        double d = host.toDouble(values[currentArg++]);
                        long bits = single ? Float.floatToRawIntBits((float) d) & 0xFFFFFFFFL
                                : Double.doubleToRawLongBits(d);
                        for (int b = 0; b < size; b++) {
                            output[outputPos + (big ? size - 1 - b : b)] = (byte) (bits >>> (8 * b));
                        }
                        outputPos += size;
                    }
                }
                case 'x' -> {
                    Arrays.fill(output, outputPos, outputPos + arg, (byte) 0);
                    outputPos += arg;
                }
                case 'X' -> outputPos = Math.max(0, outputPos - arg);
                case '@' -> {
                    if (arg > outputPos) {
                        Arrays.fill(output, outputPos, arg, (byte) 0);
                    }
                    outputPos = arg;
                }
                default -> {
                }
            }
        }
        return Arrays.copyOf(output, outputPos);
    }

    /**
     * zval_get_tmp_string: a value's bytes; with an exception pending an object gives "" (zend_call_function calls
     * no __toString then, and the failed cast adds no Error).
     */
    private static byte[] string(PhpHost host, Object value, boolean exceptionPending) {
        return exceptionPending && host.isObject(value) ? new byte[0] : host.toBytes(value);
    }

    /** h and H: arg hex digits of the string, two to a byte (h low nibble first); where the output continues. */
    private static int hex(PhpHost host, char code, int arg, byte[] v, byte[] output, int outputPos) {
        int nibbleShift = code == 'h' ? 0 : 4;
        boolean first = true;
        outputPos--;
        if (arg > v.length) {
            host.warning("pack(): Type " + code + ": not enough characters in string");
            arg = v.length;
        }
        for (int k = 0; k < arg; k++) {
            int n = v[k];
            if (n >= '0' && n <= '9') {
                n -= '0';
            } else if (n >= 'A' && n <= 'F') {
                n -= 'A' - 10;
            } else if (n >= 'a' && n <= 'f') {
                n -= 'a' - 10;
            } else {
                host.warning("pack(): Type " + code + ": illegal hex digit " + (char) (n & 0xFF));
                n = 0;
            }
            if (first) {
                output[++outputPos] = 0;
            }
            first = !first;
            output[outputPos] |= (byte) (n << nibbleShift);
            nibbleShift = (nibbleShift + 4) & 7;
        }
        return outputPos + 1;
    }

    /**
     * PHP_FUNCTION(unpack) after its parameters: the values the format names, as a new array (owned), or false
     * after a warning; the offset must be within the data.
     */
    public static Object unpack(PhpHost host, byte[] format, byte[] bytes, long offset) {
        if (offset < 0 || offset > bytes.length) {
            throw CoreArgs.valueError(host, "unpack", 3, "offset", "must be contained in argument #2 ($data)");
        }
        Object result = host.newHash(4);
        try {
            if (!unpackInto(host, result, format, bytes, (int) offset)) {
                host.release(result);
                return Boolean.FALSE;
            }
        } catch (RuntimeException | Error ex) {
            PhpHost.propagate(host.released(result, ex));
        }
        return result;
    }

    /** The unpacking proper into result; false after a warning that makes unpack() fail. */
    private static boolean unpackInto(PhpHost host, Object result, byte[] format, byte[] bytes, int base) {
        int formatLength = format.length;
        long inputLength = bytes.length - base;
        long inputPos = 0;
        int f = 0;
        while (f < formatLength) {
            char type = (char) (format[f++] & 0xFF);
            int repetitions = 1;
            if (f < formatLength) {
                if (isDigit(format[f])) {
                    long tmp = 0;
                    int d = f;
                    while (d < formatLength && isDigit(format[d]) && tmp <= Integer.MAX_VALUE) {
                        tmp = tmp * 10 + format[d++] - '0';
                    }
                    if (tmp > Integer.MAX_VALUE) {
                        host.warning("unpack(): Type " + type + ": integer overflow");
                        return false;
                    }
                    repetitions = (int) tmp;
                    while (f < formatLength && isDigit(format[f])) {
                        f++;
                    }
                } else if (format[f] == '*') {
                    repetitions = -1;
                    f++;
                }
            }
            int name = f;
            int argb = repetitions;
            while (f < formatLength && format[f] != '/') {
                f++;
            }
            int nameLength = Math.min(f - name, 200);
            int size;
            switch (type) {
                case 'X' -> {
                    size = -1;
                    if (repetitions < 0) {
                        host.warning("unpack(): Type X: '*' ignored");
                        repetitions = 1;
                    }
                }
                case '@' -> size = 0;
                case 'a', 'A', 'Z' -> {
                    size = repetitions;
                    repetitions = 1;
                }
                case 'h', 'H' -> {
                    size = repetitions > 0 ? (int) (((long) repetitions + 1) / 2) : repetitions;
                    repetitions = 1;
                }
                default -> {
                    size = unitSize(type);
                    if (size == 0) {
                        // zend_value_error's C string: the code its own byte, a NUL ending the message
                        throw host.error("ValueError", (type == 0 ? "Invalid format type "
                                : "Invalid format type " + type).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                    }
                }
            }
            for (int i = 0; i != repetitions; i++) {
                if (size != 0 && size != -1 && Integer.MAX_VALUE - size + 1 < inputPos) {
                    host.warning("unpack(): Type " + type + ": integer overflow");
                    return false;
                }
                if (inputPos + size > inputLength) {
                    if (repetitions < 0) {
                        break;
                    }
                    long left = inputLength - inputPos;
                    host.warning("unpack(): Type " + type + ": not enough input values, need " + size
                            + " values but only " + left + " " + (left == 1 ? "was" : "were") + " provided");
                    return false;
                }
                int p = base + (int) inputPos;
                Object value = null;
                switch (type) {
                    case 'a', 'A', 'Z' -> {
                        int len = (int) (size >= 0 ? Math.min(inputLength - inputPos, size) : inputLength - inputPos);
                        size = len;
                        value = host.string(bytes, p, text(type, bytes, p, len));
                    }
                    case 'h', 'H' -> value = host.string(hex(host, type, bytes, p, inputLength - inputPos, size, argb));
                    case 'c', 'C', 's', 'S', 'n', 'v', 'i', 'I', 'l', 'L', 'N', 'V', 'q', 'Q', 'J', 'P' -> {
                        boolean big = type == 'n' || type == 'N' || type == 'J';
                        long v = 0;
                        for (int b = 0; b < size; b++) {
                            v |= (bytes[p + (big ? size - 1 - b : b)] & 0xFFL) << (8 * b);
                        }
                        if (type == 'c' || type == 's' || type == 'i' || type == 'l') {
                            v = v << (64 - 8 * size) >> (64 - 8 * size);
                        }
                        value = v;
                    }
                    case 'f', 'g', 'G', 'd', 'e', 'E' -> {
                        boolean big = type == 'G' || type == 'E';
                        long bits = 0;
                        for (int b = 0; b < size; b++) {
                            bits |= (bytes[p + (big ? size - 1 - b : b)] & 0xFFL) << (8 * b);
                        }
                        value = size == 4 ? (double) Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
                    }
                    case 'X' -> {
                        if (inputPos < size) {
                            inputPos = -size;
                            i = repetitions - 1;
                            if (repetitions >= 0) {
                                host.warning("unpack(): Type X: outside of string");
                            }
                        }
                    }
                    case '@' -> {
                        if (repetitions <= inputLength) {
                            inputPos = repetitions;
                        } else {
                            host.warning("unpack(): Type @: outside of string");
                        }
                        i = repetitions - 1;
                    }
                    default -> {
                    }
                }
                if (value != null) {
                    host.putOwned(result, key(host, format, name, nameLength, repetitions, i), value);
                }
                inputPos += size;
                if (inputPos < 0) {
                    if (size != -1) {
                        host.warning("unpack(): Type " + type + ": outside of string");
                    }
                    inputPos = 0;
                }
            }
            if (f < formatLength) {
                f++;
            }
        }
        return true;
    }

    /** The element's key: the format's name, numbered from 1 when it repeats (or has no name). */
    private static Object key(PhpHost host, byte[] format, int name, int nameLength, int repetitions, int i) {
        if (nameLength == 0) {
            return (long) (i + 1);
        }
        byte[] real = Arrays.copyOfRange(format, name, name + nameLength);
        if (repetitions != 1) {
            byte[] number = Integer.toUnsignedString(i + 1).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            real = Arrays.copyOf(real, nameLength + number.length);
            System.arraycopy(number, 0, real, nameLength, number.length);
        }
        return host.string(real);
    }

    /** a, A and Z of len bytes at p: how many of them the string keeps (A strips trailing white space and NULs). */
    private static int text(char type, byte[] bytes, int p, int len) {
        int end = len;
        if (type == 'A') {
            while (--end >= 0) {
                byte b = bytes[p + end];
                if (b != 0 && b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                    break;
                }
            }
            end++;
        } else if (type == 'Z') {
            int s = 0;
            while (s < len && bytes[p + s] != 0) {
                s++;
            }
            end = s;
        }
        return end;
    }

    /** h and H: the nibbles of the bytes at p as hex digits, size bytes (h low nibble first). */
    private static byte[] hex(PhpHost host, char type, byte[] bytes, int p, long remaining, int size, int argb) {
        long len = remaining * 2;
        int nibbleShift = type == 'h' ? 0 : 4;
        if (size > Integer.MAX_VALUE / 2) {
            throw CoreArgs.valueError(host, "unpack", 1, "format", "repeater must be less than or equal to "
                    + Integer.MAX_VALUE / 2);
        }
        if (size >= 0 && len > size * 2L) {
            len = size * 2L;
        }
        if (len > 0 && argb > 0) {
            len -= argb % 2;
        }
        byte[] hex = new byte[(int) len];
        int ipos = 0;
        boolean first = true;
        for (int opos = 0; opos < len; opos++) {
            int cc = (bytes[p + ipos] >> nibbleShift) & 0xF;
            hex[opos] = (byte) (cc < 10 ? cc + '0' : cc + 'a' - 10);
            nibbleShift = (nibbleShift + 4) & 7;
            if (!first) {
                ipos++;
            }
            first = !first;
        }
        return hex;
    }
}
