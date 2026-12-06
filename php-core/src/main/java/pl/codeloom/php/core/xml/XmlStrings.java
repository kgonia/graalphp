package pl.codeloom.php.core.xml;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The byte[] (PHP string) / String (graph) boundary: libxml2 keeps raw bytes internally (nominally UTF-8). Valid UTF-8
 * decodes to normal Java characters; malformed bytes {@code 0x80..0xFF} passed from PHP scripts are preserved losslessly
 * as lone low surrogates {@code 0xDC80..0xDCFF} (PEP 383 surrogateescape) so {@code nodeValue} round-trips byte-exact
 * and {@link XmlSerializer} can either emit raw bytes (UTF-8 output) or report libxml2's code 1401 ("invalid character
 * value") when encoding to ASCII / non-UTF-8.
 */
public final class XmlStrings {
    private XmlStrings() {
    }

    /** Whether {@code c} at {@code index} in {@code s} is an escaped raw byte {@code 0x80..0xFF}. */
    static boolean isRawByte(String s, int index) {
        char c = s.charAt(index);
        if (c < 0xDC80 || c > 0xDCFF) {
            return false;
        }
        return index == 0 || !Character.isHighSurrogate(s.charAt(index - 1));
    }

    /** Whether {@code s} contains any invalid UTF-8 byte escaped by {@link #str(byte[])}. */
    public static boolean hasInvalidUtf8(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (isRawByte(s, i)) {
                return true;
            }
        }
        return false;
    }

    /** A PHP string as graph text, preserving malformed UTF-8 bytes losslessly. */
    public static String str(byte[] b) {
        if (b == null) {
            return null;
        }
        int n = b.length;
        boolean ascii = true;
        for (int i = 0; i < n; i++) {
            if (b[i] < 0) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            return new String(b, StandardCharsets.ISO_8859_1);
        }
        StringBuilder sb = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            int c = b[i] & 0xFF;
            if (c < 0x80) {
                sb.append((char) c);
                i++;
                continue;
            }
            int len = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC2 ? 2 : 0;
            int cp = len == 4 ? c & 0x07 : len == 3 ? c & 0x0F : c & 0x1F;
            boolean ok = len > 0 && c <= 0xF4 && i + len <= n;
            for (int k = 1; ok && k < len; k++) {
                int d = b[i + k] & 0xFF;
                ok = (d & 0xC0) == 0x80;
                cp = (cp << 6) | (d & 0x3F);
            }
            ok = ok && !(len == 3 && (cp < 0x800 || cp >= 0xD800 && cp <= 0xDFFF))
                    && !(len == 4 && (cp < 0x10000 || cp > 0x10FFFF));
            if (ok) {
                sb.appendCodePoint(cp);
                i += len;
            } else {
                sb.append((char) (0xDC00 | c));
                i++;
            }
        }
        return sb.toString();
    }

    /** Graph text as a PHP string (null stays null), restoring any escaped raw bytes. */
    public static byte[] bytes(String s) {
        if (s == null) {
            return null;
        }
        if (!hasInvalidUtf8(s)) {
            return s.getBytes(StandardCharsets.UTF_8);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length() + 8);
        int i = 0;
        while (i < s.length()) {
            if (isRawByte(s, i)) {
                out.write(s.charAt(i) & 0xFF);
                i++;
                continue;
            }
            int cp = s.codePointAt(i);
            byte[] enc = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
            out.write(enc, 0, enc.length);
            i += Character.charCount(cp);
        }
        return out.toByteArray();
    }

    /** UTF-8 code-point length of {@code s}, or -1 if {@code s} contains invalid UTF-8 (libxml2's xmlUTF8Strlen). */
    public static int utf8Length(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        if (hasInvalidUtf8(s)) {
            return -1;
        }
        return s.codePointCount(0, s.length());
    }

    /** Converts a 0-based Unicode code-point index in {@code s} (0..utf8Length) to a UTF-16 char offset. */
    public static int charOffset(String s, int cpOffset) {
        return s.offsetByCodePoints(0, cpOffset);
    }

    /** Whether s is an XML Name (DOM's INVALID_CHARACTER_ERR check for createElement / setAttribute names). */
    public static boolean isName(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        int i = 0;
        if (isRawByte(s, 0)) {
            i = 1;
        } else {
            int first = s.codePointAt(0);
            if (!JavaXmlParser.isNameStartCp(first)) {
                return false;
            }
            i = Character.charCount(first);
        }
        while (i < s.length()) {
            if (isRawByte(s, i)) {
                i++;
                continue;
            }
            int cp = s.codePointAt(i);
            if (!JavaXmlParser.isNameCharCp(cp)) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /** Whether s is an XML NCName (an XML Name without ':'). */
    public static boolean isNCName(String s) {
        return s != null && s.indexOf(':') < 0 && isName(s);
    }
}
