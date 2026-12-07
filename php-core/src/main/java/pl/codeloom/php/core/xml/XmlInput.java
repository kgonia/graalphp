package pl.codeloom.php.core.xml;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * The Java backend's input stage: libxml2's encoding detection (BOM, then the XML declaration's {@code encoding},
 * UTF-8 by default), strict decoding, and end-of-line normalization (CR LF and lone CR become LF, XML 1.0 2.11).
 * On malformed UTF-8 it reports what libxml2 2.9.14 reports: XML_ERR_INVALID_CHAR "Input is not proper UTF-8,
 * indicate encoding !\nBytes: 0xFF 0xFE 0x3C 0x2F" at the offending character.
 */
final class XmlInput {
    private XmlInput() {
    }

    /** The decoded text, or (text == null) the error to report. */
    record Decoded(String text, LibxmlError error) {
    }

    static Decoded decode(byte[] b, String file) {
        int start = 0;
        Charset cs = null;
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            start = 3;
        } else if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            cs = StandardCharsets.UTF_16BE;
            start = 2;
        } else if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            cs = StandardCharsets.UTF_16LE;
            start = 2;
        } else {
            String declared = declaredEncoding(b);
            if (declared != null && !isUtf8(declared)) {
                cs = charset(declared);
                if (cs == null) {
                    int col = encodingCloseColumn(b);
                    return new Decoded(null, new LibxmlError(XmlOptions.LIBXML_ERR_FATAL, 32, col,
                            "Unsupported encoding " + declared + "\n", file, 1));
                }
            }
        }
        if (cs == null) {
            return utf8(b, start, file);
        }
        CharsetDecoder dec = cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer in = ByteBuffer.wrap(b, start, b.length - start);
        CharBuffer out = CharBuffer.allocate(Math.max(16, (int) ((b.length - start) * (double) dec.maxCharsPerByte()) + 4));
        CoderResult cr = dec.decode(in, out, true);
        if (!cr.isError()) {
            cr = dec.flush(out);
        }
        out.flip();
        String partial = normalizeNewlines(out.toString());
        if (cr.isError() && partial.isEmpty()) {
            return new Decoded(null, new LibxmlError(XmlOptions.LIBXML_ERR_FATAL, LibxmlError.INVALID_CHAR, 1,
                    "Input is not proper " + cs.name() + ", indicate encoding !\n", file, 1));
        }
        return new Decoded(partial, null);
    }

    /**
     * The text ext/xml's parser reads: the document in the encoding the parser was created with (null: detected as
     * {@link #decode} does), a byte that is not valid in it becoming U+FFFF, which the parser rejects where it
     * stands. Null for an encoding the document declares and the platform lacks.
     */
    static String decodeForEvents(byte[] b, String forced) {
        int start = b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF ? 3 : 0;
        if (forced == null) {
            Decoded in = decode(b, "");
            if (in.text() != null) {
                return in.text();
            }
            if (in.error().code() != LibxmlError.INVALID_CHAR) {
                return null;
            }
            return lenientUtf8(b, start);
        }
        if (forced.equalsIgnoreCase("ISO-8859-1")) {
            return normalizeNewlines(new String(b, start, b.length - start, StandardCharsets.ISO_8859_1));
        }
        if (forced.equalsIgnoreCase("US-ASCII")) {
            StringBuilder sb = new StringBuilder(b.length);
            for (int i = start; i < b.length; i++) {
                sb.append((b[i] & 0x80) != 0 ? '￿' : (char) b[i]);
            }
            return normalizeNewlines(sb.toString());
        }
        return lenientUtf8(b, start);
    }

    private static String lenientUtf8(byte[] b, int start) {
        StringBuilder sb = new StringBuilder(b.length);
        int i = start;
        while (i < b.length) {
            int c = b[i] & 0xFF;
            int len = c < 0x80 ? 1 : c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC2 ? 2 : 0;
            int cp = len == 4 ? c & 0x07 : len == 3 ? c & 0x0F : len == 2 ? c & 0x1F : c;
            boolean ok = len > 0 && c <= 0xF4 && i + len <= b.length;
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
                sb.append('￿');
                i++;
            }
        }
        return normalizeNewlines(sb.toString());
    }

    private static int encodingCloseColumn(byte[] b) {
        int end = Math.min(b.length, 512);
        String head = new String(b, 0, end, StandardCharsets.ISO_8859_1);
        int close = head.indexOf("?>");
        return close > 0 ? close + 1 : 1;
    }

    static boolean isUtf8(String enc) {
        return enc.equalsIgnoreCase("UTF-8") || enc.equalsIgnoreCase("UTF8");
    }

    static Charset charset(String name) {
        try {
            return Charset.forName(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The encoding pseudo-attribute of a leading {@code <?xml ...?>} (ASCII-compatible inputs), or null. */
    static String declaredEncoding(byte[] b) {
        if (b.length < 6 || b[0] != '<' || b[1] != '?' || b[2] != 'x' || b[3] != 'm' || b[4] != 'l') {
            return null;
        }
        int end = Math.min(b.length, 512);
        String head = new String(b, 0, end, StandardCharsets.ISO_8859_1);
        int close = head.indexOf("?>");
        if (close > 0) {
            head = head.substring(0, close);
        }
        int at = head.indexOf("encoding");
        if (at < 0) {
            return null;
        }
        int i = at + 8;
        while (i < head.length() && isBlank(head.charAt(i))) {
            i++;
        }
        if (i >= head.length() || head.charAt(i) != '=') {
            return null;
        }
        i++;
        while (i < head.length() && isBlank(head.charAt(i))) {
            i++;
        }
        if (i >= head.length() || head.charAt(i) != '"' && head.charAt(i) != '\'') {
            return null;
        }
        int q = head.indexOf(head.charAt(i), i + 1);
        return q < 0 ? null : head.substring(i + 1, q);
    }

    static boolean isBlank(int c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /** Strict UTF-8 (no overlongs, no surrogates, at most U+10FFFF) with CR normalization in the same pass. */
    private static Decoded utf8(byte[] b, int start, String file) {
        StringBuilder sb = new StringBuilder(b.length - start);
        int i = start;
        int n = b.length;
        while (i < n) {
            int c = b[i] & 0xFF;
            if (c < 0x80) {
                if (c == '\r') {
                    sb.append('\n');
                    if (i + 1 < n && b[i + 1] == '\n') {
                        i++;
                    }
                } else {
                    sb.append((char) c);
                }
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
            if (!ok) {
                return new Decoded(null, notUtf8(b, i, sb, file));
            }
            sb.appendCodePoint(cp);
            i += len;
        }
        return new Decoded(sb.toString(), null);
    }

    private static LibxmlError notUtf8(byte[] b, int at, StringBuilder before, String file) {
        int line = 1;
        int lineStart = 0;
        for (int k = 0; k < before.length(); k++) {
            if (before.charAt(k) == '\n') {
                line++;
                lineStart = k + 1;
            }
        }
        int column = before.codePointCount(lineStart, before.length()) + 1;
        StringBuilder m = new StringBuilder("Input is not proper UTF-8, indicate encoding !\nBytes:");
        for (int k = 0; k < 4; k++) {
            int v = at + k < b.length ? b[at + k] & 0xFF : 0;
            m.append(" 0x").append(Character.toUpperCase(Character.forDigit(v >> 4, 16)))
                    .append(Character.toUpperCase(Character.forDigit(v & 15, 16)));
        }
        return new LibxmlError(XmlOptions.LIBXML_ERR_FATAL, LibxmlError.INVALID_CHAR, column, m + "\n", file, line);
    }

    static String normalizeNewlines(String s) {
        if (s.indexOf('\r') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') {
                sb.append('\n');
                if (i + 1 < s.length() && s.charAt(i + 1) == '\n') {
                    i++;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
