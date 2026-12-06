package pl.codeloom.php.core;

/** Strict UTF-8 (no overlongs, surrogates or code points above U+10FFFF), as ext/json's scanner and mbstring read it. */
public final class Utf8 {
    private Utf8() {
    }

    /** The length of the well-formed sequence at i, or 0 if it is ill-formed. */
    public static int sequenceLength(byte[] s, int i) {
        int c = s[i] & 0xFF;
        if (c < 0x80) {
            return 1;
        }
        int length;
        int min;
        if (c >= 0xC2 && c <= 0xDF) {
            length = 2;
            min = 0x80;
        } else if (c >= 0xE0 && c <= 0xEF) {
            length = 3;
            min = 0x800;
        } else if (c >= 0xF0 && c <= 0xF4) {
            length = 4;
            min = 0x10000;
        } else {
            return 0;
        }
        if (i + length > s.length) {
            return 0;
        }
        for (int k = 1; k < length; k++) {
            if ((s[i + k] & 0xC0) != 0x80) {
                return 0;
            }
        }
        int cp = decode(s, i, length);
        if (cp < min || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
            return 0;
        }
        return length;
    }

    /** The code point of the sequence of length at i. */
    public static int decode(byte[] s, int i, int length) {
        int c = s[i] & 0xFF;
        int cp = length == 1 ? c : length == 2 ? c & 0x1F : length == 3 ? c & 0x0F : c & 0x07;
        for (int k = 1; k < length; k++) {
            cp = (cp << 6) | (s[i + k] & 0x3F);
        }
        return cp;
    }

    /** Writes a code point as UTF-8. */
    public static void encode(ByteSink out, int cp) {
        if (cp < 0x80) {
            out.write(cp);
        } else if (cp < 0x800) {
            out.write(0xC0 | (cp >> 6));
            out.write(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out.write(0xE0 | (cp >> 12));
            out.write(0x80 | ((cp >> 6) & 0x3F));
            out.write(0x80 | (cp & 0x3F));
        } else {
            out.write(0xF0 | (cp >> 18));
            out.write(0x80 | ((cp >> 12) & 0x3F));
            out.write(0x80 | ((cp >> 6) & 0x3F));
            out.write(0x80 | (cp & 0x3F));
        }
    }
}
