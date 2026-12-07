package pl.codeloom.php.core;

import java.util.Locale;

/**
 * The mbstring functions WordPress calls, for UTF-8 (plus ASCII), shared by Truffle PHP's MbFunctions and B1's
 * B1MbBuiltins. Invalid input decodes as php-src 8.x does: one substitute character per maximal ill-formed subpart;
 * mb_substitute_character() is the request's ({@link CoreState#mbSubstitute}).
 */
public final class MbCore {
    private MbCore() {
    }

    public static final String UTF_8 = "UTF-8";
    public static final String ASCII = "ASCII";

    /** An encoding argument's name (upper-cased) normalized: UTF-8, ASCII, or null for one not modeled. */
    public static String encoding(String upper) {
        return switch (upper) {
            case "UTF-8", "UTF8" -> UTF_8;
            case "ASCII", "US-ASCII" -> ASCII;
            default -> null;
        };
    }

    /** mb_check_encoding(): a string, or an array's string keys and values, recursively. */
    public static boolean checkEncoding(PhpHost host, Object value, String encoding) {
        value = host.deref(value);
        if (host.isArray(value)) {
            for (int p = host.first(value); p >= 0; p = host.next(value, p)) {
                Object key = host.keyAt(value, p);
                if (host.isString(key) && !checkEncoding(host, key, encoding)) {
                    return false;
                }
                if (!checkEncoding(host, host.valueAt(value, p), encoding)) {
                    return false;
                }
            }
            return true;
        }
        return checkBytes(host.toBytes(value), encoding);
    }

    /** mb_check_encoding() of one string's bytes. */
    public static boolean checkBytes(byte[] s, String encoding) {
        int first = Ascii.firstNonAscii(s);
        if (first < 0) {
            return true;
        }
        if (encoding.equals(ASCII)) {
            return false;
        }
        int i = first;
        while (i < s.length) {
            int length = Utf8.sequenceLength(s, i);
            if (length == 0) {
                return false;
            }
            i += length;
        }
        return true;
    }

    /** mb_get_strlen for UTF-8: the bytes that aren't continuation bytes. */
    public static long strlen(byte[] s, String encoding) {
        if (encoding.equals(ASCII)) {
            return s.length;
        }
        int first = Ascii.firstNonAscii(s);
        if (first < 0) {
            return s.length;
        }
        long count = first;
        for (int i = first; i < s.length; i++) {
            if ((s[i] & 0xC0) != 0x80) {
                count++;
            }
        }
        return count;
    }

    /** The UTF-8 mblen table php-src steps through for mb_substr. */
    private static int charLength(byte b) {
        int c = b & 0xFF;
        if (c < 0xC0) {
            return 1;
        }
        if (c < 0xE0) {
            return 2;
        }
        if (c < 0xF0) {
            return 3;
        }
        if (c < 0xF8) {
            return 4;
        }
        if (c < 0xFC) {
            return 5;
        }
        return c < 0xFE ? 6 : 1;
    }

    /** mb_substr(): packed {@code (from << 32) | (to & 0xFFFFFFFFL)} byte range in s, with zero allocation. */
    public static long substrRangePacked(byte[] s, long start, Long length, String encoding) {
        if (encoding.equals(ASCII) || Ascii.isAscii(s)) {
            int n = s.length;
            long from = start < 0 ? Math.max(0L, n + start) : start;
            if (from >= n) {
                return 0L;
            }
            long to;
            if (length == null) {
                to = n;
            } else if (length < 0) {
                to = n + length;
                if (to <= from) {
                    return 0L;
                }
            } else {
                to = length >= n - from ? n : from + length;
            }
            return (from << 32) | (to & 0xFFFFFFFFL);
        }
        if (start < 0 || (length != null && length < 0)) {
            long total = strlen(s, encoding);
            if (start < 0) {
                start = Math.max(0, total + start);
            }
            if (length != null && length < 0) {
                length = Math.max(0, total - start + length);
            }
        }
        int from = skip(s, 0, start);
        int to = length == null ? s.length : skip(s, from, length);
        return ((long) from << 32) | (to & 0xFFFFFFFFL);
    }

    /** mb_substr(): the byte range [0] to [1] of the result in s (UTF-8), or of substr() for ASCII. */
    public static int[] substrRange(byte[] s, long start, Long length, String encoding) {
        long range = substrRangePacked(s, start, length, encoding);
        return new int[]{(int) (range >>> 32), (int) range};
    }

    private static int skip(byte[] s, int position, long chars) {
        for (long n = 0; n < chars && position < s.length; n++) {
            position = Math.min(s.length, position + charLength(s[position]));
        }
        return position;
    }

    /**
     * The length of the maximal ill-formed subpart at i (php-src 8.x / WHATWG: the lead byte plus the continuation
     * bytes that could still have formed a valid sequence), for input where sequenceLength returned 0.
     */
    private static int badLength(byte[] s, int i) {
        int c = s[i] & 0xFF;
        int needed;
        int lowest = 0x80;
        int highest = 0xBF;
        if (c >= 0xC2 && c <= 0xDF) {
            needed = 1;
        } else if (c >= 0xE0 && c <= 0xEF) {
            needed = 2;
            if (c == 0xE0) {
                lowest = 0xA0;
            } else if (c == 0xED) {
                highest = 0x9F;
            }
        } else if (c >= 0xF0 && c <= 0xF4) {
            needed = 3;
            if (c == 0xF0) {
                lowest = 0x90;
            } else if (c == 0xF4) {
                highest = 0x8F;
            }
        } else {
            return 1;
        }
        int length = 1;
        for (int k = 0; k < needed && i + length < s.length; k++) {
            int b = s[i + length] & 0xFF;
            if (b < lowest || b > highest) {
                break;
            }
            length++;
            lowest = 0x80;
            highest = 0xBF;
        }
        return length;
    }

    /** Decodes UTF-8 to code points; -1 marks each ill-formed subpart. */
    private static int[] decode(byte[] s) {
        int[] out = new int[s.length];
        int n = 0;
        int i = 0;
        while (i < s.length) {
            int length = Utf8.sequenceLength(s, i);
            if (length == 0) {
                out[n++] = -1;
                i += badLength(s, i);
            } else {
                out[n++] = Utf8.decode(s, i, length);
                i += length;
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    private static void encode(int substitute, ByteSink out, int cp) {
        if (cp == -1) {
            if (substitute != -1) {
                Utf8.encode(out, substitute);
            }
        } else {
            Utf8.encode(out, cp);
        }
    }

    /** mb_scrub(). */
    public static byte[] scrub(CoreState state, byte[] s, String encoding) {
        if (Ascii.isAscii(s)) {
            return s;
        }
        ByteSink out = new ByteSink(s.length);
        if (encoding.equals(ASCII)) {
            for (byte b : s) {
                encode(state.mbSubstitute, out, b < 0 ? -1 : b);
            }
        } else {
            for (int cp : decode(s)) {
                encode(state.mbSubstitute, out, cp);
            }
        }
        return out.toByteArray();
    }

    /**
     * mb_strtolower() and mb_strtoupper(): the full Unicode case mapping; in ASCII, A-Z and a-z only, a byte past
     * 0x7F being invalid (the substitute character, as mb_scrub()).
     */
    public static byte[] changeCase(CoreState state, byte[] s, String encoding, boolean upper) {
        if (Ascii.isAscii(s)) {
            return upper ? StringCore.upper(s) : StringCore.lower(s);
        }
        if (encoding.equals(ASCII)) {
            ByteSink out = new ByteSink(s.length);
            for (byte b : s) {
                int c = b;
                if (upper && c >= 'a' && c <= 'z') {
                    c -= 32;
                } else if (!upper && c >= 'A' && c <= 'Z') {
                    c += 32;
                }
                encode(state.mbSubstitute, out, c < 0 ? -1 : c);
            }
            return out.toByteArray();
        }
        StringBuilder chars = new StringBuilder(s.length);
        for (int cp : decode(s)) {
            if (cp == -1) {
                // a placeholder that case mapping leaves alone, swapped for the substitute below
                chars.append('￿');
            } else {
                chars.appendCodePoint(cp);
            }
        }
        String mapped = upper ? chars.toString().toUpperCase(Locale.ROOT) : chars.toString().toLowerCase(Locale.ROOT);
        ByteSink out = new ByteSink(s.length);
        for (int i = 0; i < mapped.length(); ) {
            int cp = mapped.codePointAt(i);
            encode(state.mbSubstitute, out, cp == 0xFFFF ? -1 : cp);
            i += Character.charCount(cp);
        }
        return out.toByteArray();
    }

    /** mb_ord(): the code point, or false. */
    public static Object ord(PhpHost host, byte[] s, String encoding) {
        if (s.length == 0) {
            throw host.error("ValueError", "mb_ord(): Argument #1 ($string) must not be empty");
        }
        if (s[0] >= 0) {
            return (long) s[0];
        }
        if (encoding.equals(ASCII)) {
            return Boolean.FALSE;
        }
        int length = Utf8.sequenceLength(s, 0);
        return length == 0 ? (Object) Boolean.FALSE : (long) Utf8.decode(s, 0, length);
    }

    /** mb_chr(): the character's bytes, or null (false); ASCII has the code points below 0x80. */
    public static byte[] chr(long cp, String encoding) {
        if (cp < 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF) || encoding.equals(ASCII) && cp > 0x7F) {
            return null;
        }
        ByteSink out = new ByteSink(4);
        Utf8.encode(out, (int) cp);
        return out.toByteArray();
    }

    /** mb_substitute_character()'s getter: "none" (null here) or the code point. */
    public static Object substitute(CoreState state) {
        return state.mbSubstitute == -1 ? null : (Object) (long) state.mbSubstitute;
    }

    /** mb_substitute_character(int): sets the code point, or throws php-src's ValueError. */
    public static void substitute(PhpHost host, CoreState state, long cp) {
        if (cp < 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
            throw host.error("ValueError", "mb_substitute_character(): Argument #1 ($substitute_character) "
                    + "is not a valid codepoint");
        }
        state.mbSubstitute = (int) cp;
    }
}
