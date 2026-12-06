package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * iconv(): php-src's ext/iconv php_iconv_string over the glibc iconv of the php:8.5.13-cli image. The charsets
 * modelled are UTF-8, ASCII, ISO-8859-1, CP1252, UTF-16/32 (BE, LE, and the BOM-writing native forms), UCS-2 and
 * UCS-4, under every glibc alias; any other name glibc knows is {@link PhpHost#unmodeled}. Names and suffixes are
 * parsed as glibc's gconv_charset.c does, //TRANSLIT replaces from glibc's C-locale tables (iconv-tables.txt) and
 * //IGNORE skips what cannot be converted, PHP's own //IGNORE test (_php_check_ignore) deciding whether a skip
 * still fails the call.
 */
public final class IconvCore {
    private IconvCore() {
    }

    private static final int UTF8 = 0;
    private static final int ASCII = 1;
    private static final int LATIN1 = 2;
    private static final int CP1252 = 3;
    private static final int UTF16 = 4;
    private static final int UTF16BE = 5;
    private static final int UTF16LE = 6;
    private static final int UTF32 = 7;
    private static final int UTF32BE = 8;
    private static final int UTF32LE = 9;
    private static final int UCS2LE = 10;
    private static final int UCS2BE = 11;
    private static final int UCS4BE = 12;
    private static final int UCS4LE = 13;
    private static final int UNKNOWN = -1;
    private static final int UNMODELED = -2;

    /** ICONV_CSNMAXLEN. */
    private static final int NAME_LIMIT = 64;
    /** The decoder's results besides a code point. */
    private static final int ILSEQ = -1;
    private static final int INVAL = -2;

    /** The Windows-1252 code points of bytes 0x80-0x9F (-1: undefined in glibc's CP1252). */
    private static final int[] CP1252_HIGH = {
        0x20AC, -1, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, -1,
        0x017D, -1, -1, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A,
        0x0153, -1, 0x017E, 0x0178,
    };

    /** A parsed iconv_open code: the charset and the glibc suffix flags. */
    private record Spec(int charset, boolean translit, boolean ignore) {
    }

    /**
     * iconv($from_encoding, $to_encoding, $string): the converted bytes, or null for PHP's false after the
     * diagnostic _php_iconv_show_error gives.
     */
    public static byte[] iconv(PhpHost host, String fromRaw, String toRaw, byte[] s) {
        if (fromRaw.length() >= NAME_LIMIT || toRaw.length() >= NAME_LIMIT) {
            host.warning("iconv(): Encoding parameter exceeds the maximum allowed length of " + NAME_LIMIT
                    + " characters");
            return null;
        }
        Spec from = spec(fromRaw);
        Spec to = spec(toRaw);
        if (from.charset == UNKNOWN || to.charset == UNKNOWN) {
            host.warning("iconv(): Wrong encoding, conversion from \"" + fromRaw + "\" to \"" + toRaw
                    + "\" is not allowed");
            return null;
        }
        if (from.charset == UNMODELED || to.charset == UNMODELED) {
            host.unmodeled("iconv() from \"" + fromRaw + "\" to \"" + toRaw + "\"");
        }
        return new Conversion(s, from.charset, to, phpIgnore(toRaw)).run(host);
    }

    /** _php_check_ignore: the out charset ends in //IGNORE or //IGNORE//TRANSLIT (case-sensitively). */
    private static boolean phpIgnore(String charset) {
        int length = charset.length();
        return length >= 9 && charset.endsWith("//IGNORE") || length >= 19 && charset.endsWith("//IGNORE//TRANSLIT");
    }

    /** One php_iconv_string call: glibc's conversion into PHP's growing buffer. */
    private static final class Conversion {
        private final byte[] in;
        private final int from;
        private final int to;
        private final boolean translit;
        private final boolean ignore;
        private final boolean phpIgnore;
        private final ByteSink out;
        private int pos;
        /** UTF-16 / UTF-32 input: the byte order (the BOM read, else the host's little endian). */
        private boolean bigEndian;
        private boolean bomWritten;
        /** PHP's buffer size: glibc's call ends in E2BIG when the output would pass it (php grows it by in_len). */
        private long limit;
        /** Whether glibc is still in its first call (its step's invocation counter 0: translit repeats the BOM). */
        private boolean firstCall = true;
        /** An //IGNORE skip since glibc's last E2BIG: its call then ends in EILSEQ. */
        private boolean skipped;

        Conversion(byte[] in, int from, Spec to, boolean phpIgnore) {
            this.in = in;
            this.from = from;
            this.to = to.charset;
            this.translit = to.translit;
            this.ignore = to.ignore;
            this.phpIgnore = phpIgnore;
            this.out = new ByteSink(in.length + 32);
            this.limit = in.length + 32L;
        }

        byte[] run(PhpHost host) {
            int status = readBom();
            while (status == 0 && pos < in.length) {
                int start = pos;
                int cp = decode();
                if (cp == INVAL) {
                    status = INVAL;
                } else if (cp == ILSEQ) {
                    if (!ignore) {
                        status = ILSEQ;
                    } else {
                        skipped = true;
                    }
                } else {
                    if (!encode(cp)) {
                        pos = start;
                        status = ILSEQ;
                    }
                }
            }
            if (status == 0 && skipped && !phpIgnore) {
                status = ILSEQ;
            }
            if (status == ILSEQ) {
                host.notice("iconv(): Detected an illegal character in input string");
                return null;
            }
            if (status == INVAL) {
                host.notice("iconv(): Detected an incomplete multibyte character in input string");
                return null;
            }
            return out.toByteArray();
        }

        /** The byte-order mark UTF-16 and UTF-32 input starts with, consumed; INVAL for a too short UTF-16 start. */
        private int readBom() {
            if (from == UTF16) {
                if (in.length == 1) {
                    return INVAL;
                }
                if (in.length >= 2) {
                    int b0 = in[0] & 0xFF;
                    int b1 = in[1] & 0xFF;
                    if (b0 == 0xFF && b1 == 0xFE) {
                        pos = 2;
                    } else if (b0 == 0xFE && b1 == 0xFF) {
                        pos = 2;
                        bigEndian = true;
                    }
                }
            } else if (from == UTF32 && in.length >= 4) {
                long unit = (in[0] & 0xFFL) << 24 | (in[1] & 0xFF) << 16 | (in[2] & 0xFF) << 8 | in[3] & 0xFF;
                if (unit == 0x0000FEFFL) {
                    pos = 4;
                    bigEndian = true;
                } else if (unit == 0xFFFE0000L) {
                    pos = 4;
                }
            } else if (from == UTF16BE || from == UTF32BE || from == UCS2BE || from == UCS4BE) {
                bigEndian = true;
            }
            return 0;
        }

        /** The next code point, moving past it; ILSEQ (moved past the bytes glibc skips) or INVAL. */
        private int decode() {
            int c = in[pos] & 0xFF;
            switch (from) {
                case UTF8:
                    return utf8(c);
                case ASCII:
                    pos++;
                    return c < 0x80 ? c : ILSEQ;
                case LATIN1:
                    pos++;
                    return c;
                case CP1252:
                    pos++;
                    return c < 0x80 || c >= 0xA0 ? c : CP1252_HIGH[c - 0x80] >= 0 ? CP1252_HIGH[c - 0x80] : ILSEQ;
                case UTF16:
                case UTF16BE:
                case UTF16LE:
                    return utf16();
                case UCS2LE:
                case UCS2BE: {
                    if (in.length - pos < 2) {
                        return INVAL;
                    }
                    int unit = unit16(pos);
                    pos += 2;
                    return unit >= 0xD800 && unit <= 0xDFFF ? ILSEQ : unit;
                }
                default: {
                    if (in.length - pos < 4) {
                        return INVAL;
                    }
                    long unit = unit32(pos);
                    pos += 4;
                    boolean ucs4 = from == UCS4BE || from == UCS4LE;
                    if (unit >= 0xD800 && unit <= 0xDFFF || unit > (ucs4 ? 0x7FFFFFFFL : 0x10FFFFL)) {
                        return ILSEQ;
                    }
                    return (int) unit;
                }
            }
        }

        /** glibc's from-UTF-8 loop (gconv_simple.c): up to six-byte forms, no overlong forms or surrogates. */
        private int utf8(int c) {
            if (c < 0x80) {
                pos++;
                return c;
            }
            int count;
            int ch;
            if (c >= 0xC2 && c < 0xE0) {
                count = 2;
                ch = c & 0x1F;
            } else if ((c & 0xF0) == 0xE0) {
                count = 3;
                ch = c & 0x0F;
            } else if ((c & 0xF8) == 0xF0) {
                count = 4;
                ch = c & 0x07;
            } else if ((c & 0xFC) == 0xF8) {
                count = 5;
                ch = c & 0x03;
            } else if ((c & 0xFE) == 0xFC) {
                count = 6;
                ch = c & 0x01;
            } else {
                // an ill-formed lead byte and the continuation bytes after it
                int i = 1;
                while (pos + i < in.length && (in[pos + i] & 0xC0) == 0x80 && i < 5) {
                    i++;
                }
                pos += i;
                return ILSEQ;
            }
            if (pos + count > in.length) {
                int i = 1;
                while (pos + i < in.length && (in[pos + i] & 0xC0) == 0x80) {
                    i++;
                }
                if (pos + i == in.length) {
                    return INVAL;
                }
                pos += i;
                return ILSEQ;
            }
            int i = 1;
            for (; i < count; i++) {
                int b = in[pos + i] & 0xFF;
                if ((b & 0xC0) != 0x80) {
                    break;
                }
                ch = ch << 6 | b & 0x3F;
            }
            if (i < count || count > 2 && ch >>> (5 * count - 4) == 0 || ch >= 0xD800 && ch <= 0xDFFF) {
                pos += i;
                return ILSEQ;
            }
            pos += count;
            return ch;
        }

        private int utf16() {
            if (in.length - pos < 2) {
                return INVAL;
            }
            int unit = unit16(pos);
            if (unit < 0xD800 || unit > 0xDFFF) {
                pos += 2;
                return unit;
            }
            if (unit >= 0xDC00) {
                pos += 2;
                return ILSEQ;
            }
            if (in.length - pos < 4) {
                return INVAL;
            }
            int low = unit16(pos + 2);
            if (low < 0xDC00 || low > 0xDFFF) {
                pos += 2;
                return ILSEQ;
            }
            pos += 4;
            return 0x10000 + ((unit - 0xD800) << 10) + (low - 0xDC00);
        }

        private int unit16(int at) {
            int b0 = in[at] & 0xFF;
            int b1 = in[at + 1] & 0xFF;
            return bigEndian ? b0 << 8 | b1 : b1 << 8 | b0;
        }

        private long unit32(int at) {
            long b0 = in[at] & 0xFFL;
            long b1 = in[at + 1] & 0xFFL;
            long b2 = in[at + 2] & 0xFFL;
            long b3 = in[at + 3] & 0xFFL;
            return bigEndian ? b0 << 24 | b1 << 16 | b2 << 8 | b3 : b3 << 24 | b2 << 16 | b1 << 8 | b0;
        }

        /** Writes cp in the target (transliterated or skipped as the suffixes say); false: EILSEQ. */
        private boolean encode(int cp) {
            if (!bomWritten) {
                // the BOM-writing step's first invocation
                bomWritten = true;
                writeBom();
            }
            if (encodable(cp)) {
                write(cp);
                return true;
            }
            if (cp >> 7 == 0xE0000 >> 7) {
                // STANDARD_TO_LOOP_ERR_HANDLER drops a Unicode TAG character a charset cannot hold
                return true;
            }
            if (translit) {
                transliterate(cp);
                return true;
            }
            if (ignore) {
                skipped = true;
                return true;
            }
            return false;
        }

        private boolean encodable(int cp) {
            switch (to) {
                case UTF8:
                case UCS4BE:
                case UCS4LE:
                    return true;
                case ASCII:
                    return cp < 0x80;
                case LATIN1:
                    return cp < 0x100;
                case CP1252:
                    return cp < 0x80 || cp >= 0xA0 && cp < 0x100 || cp1252Byte(cp) >= 0;
                case UCS2LE:
                case UCS2BE:
                    return cp <= 0xFFFF;
                default:
                    return cp <= 0x10FFFF;
            }
        }

        private void writeBom() {
            if (to == UTF16) {
                reserve(2);
                out.write(0xFF).write(0xFE);
            } else if (to == UTF32) {
                reserve(4);
                out.write(0xFF).write(0xFE).write(0).write(0);
            }
        }

        /** Room for n more bytes in PHP's buffer: past its end glibc's call returns E2BIG and php grows it. */
        private void reserve(int n) {
            while (out.length() + n > limit) {
                limit += in.length;
                firstCall = false;
                skipped = false;
            }
        }

        private void write(int cp) {
            switch (to) {
                case UTF8:
                    writeUtf8(cp);
                    return;
                case ASCII:
                case LATIN1:
                    reserve(1);
                    out.write(cp);
                    return;
                case CP1252:
                    reserve(1);
                    out.write(cp < 0x80 || cp >= 0xA0 && cp < 0x100 ? cp : cp1252Byte(cp));
                    return;
                case UCS2LE:
                    reserve(2);
                    out.write(cp).write(cp >> 8);
                    return;
                case UCS2BE:
                    reserve(2);
                    out.write(cp >> 8).write(cp);
                    return;
                case UTF16:
                case UTF16LE:
                case UTF16BE: {
                    boolean big = to == UTF16BE;
                    if (cp < 0x10000) {
                        reserve(2);
                        unit16(cp, big);
                    } else {
                        reserve(4);
                        unit16(0xD800 + ((cp - 0x10000) >> 10), big);
                        unit16(0xDC00 + ((cp - 0x10000) & 0x3FF), big);
                    }
                    return;
                }
                default: {
                    reserve(4);
                    if (to == UTF32BE || to == UCS4BE) {
                        out.write(cp >>> 24).write(cp >> 16).write(cp >> 8).write(cp);
                    } else {
                        out.write(cp).write(cp >> 8).write(cp >> 16).write(cp >>> 24);
                    }
                }
            }
        }

        private void unit16(int unit, boolean big) {
            if (big) {
                out.write(unit >> 8).write(unit);
            } else {
                out.write(unit).write(unit >> 8);
            }
        }

        /** glibc's internal-to-UTF-8 step: one to six bytes (code points up to 0x7FFFFFFF). */
        private void writeUtf8(int cp) {
            if (cp < 0x80) {
                reserve(1);
                out.write(cp);
                return;
            }
            int count = cp < 0x800 ? 2 : cp < 0x10000 ? 3 : cp < 0x200000 ? 4 : cp < 0x4000000 ? 5 : 6;
            reserve(count);
            int lead = (0xFF00 >> count) & 0xFF;
            out.write(lead | cp >>> (6 * (count - 1)));
            for (int i = count - 2; i >= 0; i--) {
                out.write(0x80 | (cp >>> (6 * i)) & 0x3F);
            }
        }

        /**
         * __gconv_transliterate with the C locale's table, else its default '?'. Writing into a BOM-writing
         * UTF-16 / UTF-32 step while its invocation counter is 0 (glibc's first call) repeats the BOM.
         */
        private void transliterate(int cp) {
            byte[] replacement = Translit.replacement(to, cp);
            if (replacement == null) {
                // the BOM and the '?' are a unit wide each; past PHP's buffer the call ends first (E2BIG)
                int unit = to == UTF16 ? 2 : 4;
                if ((to == UTF16 || to == UTF32) && firstCall && out.length() + 2L * unit <= limit) {
                    writeBom();
                }
                write('?');
                return;
            }
            if (to == ASCII || to == LATIN1 || to == CP1252) {
                reserve(replacement.length);
                out.write(replacement);
                return;
            }
            // UCS-2: the replacement's UTF-8 code points, one unit each
            for (int i = 0; i < replacement.length; ) {
                int length = Utf8.sequenceLength(replacement, i);
                write(Utf8.decode(replacement, i, length));
                i += length;
            }
        }
    }

    private static int cp1252Byte(int cp) {
        for (int i = 0; i < CP1252_HIGH.length; i++) {
            if (CP1252_HIGH[i] == cp) {
                return 0x80 + i;
            }
        }
        return -1;
    }

    /**
     * __gconv_create_spec: gconv_parse_code takes the //TRANSLIT and //IGNORE suffixes off (separated by '/' or ',',
     * any case, once the code has two slashes), strip() keeps the name's letters, digits and "_-.,:" upper-cased,
     * and the name ("" is the locale's charset, UTF-8 here) is looked up among glibc's.
     */
    private static Spec spec(String raw) {
        boolean translit = false;
        boolean ignore = false;
        String code = raw;
        while (true) {
            int length = code.length();
            while (length > 0 && (isSpace(code.charAt(length - 1)) || code.charAt(length - 1) == ','
                    || code.charAt(length - 1) == '/')) {
                length--;
            }
            code = code.substring(0, length);
            if (length == 0) {
                break;
            }
            int slashes = 0;
            int term = -1;
            for (int i = 0; i < length; i++) {
                char c = code.charAt(i);
                if (c == '/') {
                    slashes++;
                    term = i;
                } else if (c == ',') {
                    term = i;
                }
            }
            if (slashes <= 1) {
                break;
            }
            String suffix = code.substring(term + 1);
            if (suffix.equalsIgnoreCase("TRANSLIT")) {
                translit = true;
            } else if (suffix.equalsIgnoreCase("IGNORE")) {
                ignore = true;
            }
            code = code.substring(0, term);
        }
        StringBuilder name = new StringBuilder(code.length());
        int slashes = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c < 0x80 && (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.' || c == ',' || c == ':')) {
                name.append(Character.toUpperCase(c));
            } else if (c == '/') {
                if (++slashes == 3) {
                    break;
                }
                name.append('/');
            }
        }
        int end = name.length();
        while (end > 0 && name.charAt(end - 1) == '/') {
            end--;
        }
        return new Spec(Names.charset(name.substring(0, end)), translit, ignore);
    }

    /** C-locale isspace. */
    private static boolean isSpace(char c) {
        return c == ' ' || c >= '\t' && c <= '\r';
    }

    /** glibc's charset names and the aliases of the modelled ones (read once, then immutable). */
    private static final class Names {
        private static final Map<String, Integer> MODELLED = modelled();
        private static final Set<String> KNOWN = known();

        static int charset(String name) {
            if (name.isEmpty()) {
                return UTF8;
            }
            Integer charset = MODELLED.get(name);
            if (charset != null) {
                return charset;
            }
            return KNOWN.contains(name) ? UNMODELED : UNKNOWN;
        }

        private static Map<String, Integer> modelled() {
            Map<String, Integer> map = new HashMap<String, Integer>();
            put(map, UTF8, "ISO-10646/UTF-8", "ISO-10646/UTF8", "ISO-IR-193", "OSF05010001", "UTF-8", "UTF8");
            put(map, ASCII, "ANSI_X3.4", "ANSI_X3.4-1968", "ANSI_X3.4-1986", "ASCII", "CP367", "CP891", "CP903",
                    "CSASCII", "CSIBM891", "CSIBM903", "IBM367", "IBM891", "IBM903", "ISO-IR-6", "ISO646-US",
                    "ISO_646.IRV:1991", "OSF00010020", "OSF1002037B", "OSF10020387", "US", "US-ASCII");
            put(map, LATIN1, "8859_1", "CP819", "CSISOLATIN1", "IBM819", "ISO-8859-1", "ISO-IR-100", "ISO8859-1",
                    "ISO88591", "ISO_8859-1", "ISO_8859-1:1987", "L1", "LATIN1", "OSF00010001");
            put(map, CP1252, "CP1252", "MS-ANSI", "WINDOWS-1252");
            put(map, UTF16, "UTF-16", "UTF16");
            put(map, UTF16BE, "UTF-16BE", "UTF16BE");
            put(map, UTF16LE, "UTF-16LE", "UTF16LE");
            put(map, UTF32, "UTF-32", "UTF32");
            put(map, UTF32BE, "UTF-32BE", "UTF32BE");
            put(map, UTF32LE, "UTF-32LE", "UTF32LE");
            put(map, UCS2LE, "ISO-10646/UCS2", "OSF00010100", "OSF00010101", "OSF00010102", "UCS-2", "UCS-2LE",
                    "UCS2", "UNICODELITTLE");
            put(map, UCS2BE, "UCS-2BE", "UNICODEBIG");
            put(map, UCS4BE, "10646-1:1993", "10646-1:1993/UCS4", "CSUCS4", "ISO-10646", "ISO-10646/UCS4",
                    "OSF00010104", "OSF00010105", "OSF00010106", "UCS-4", "UCS-4BE", "UCS4");
            put(map, UCS4LE, "UCS-4LE", "WCHAR_T");
            return Map.copyOf(map);
        }

        private static void put(Map<String, Integer> map, int charset, String... names) {
            for (String name : names) {
                map.put(name, charset);
            }
        }

        private static Set<String> known() {
            Set<String> names = new HashSet<String>();
            for (String line : Translit.lines()) {
                if (line.startsWith("n ")) {
                    names.add(line.substring(2));
                }
            }
            return Set.copyOf(names);
        }
    }

    /** glibc's //TRANSLIT replacements by target (iconv-tables.txt), read once and immutable. */
    private static final class Translit {
        /** An override that has no replacement (glibc's '?' where the ASCII table has one). */
        private static final byte[] NONE = new byte[0];
        /** By the table's tag: a (ASCII), i (ISO-8859-1), w (CP1252), u (UCS-2). */
        private static final Map<Character, Map<Integer, byte[]>> TABLES = load();

        private static Map<Character, Map<Integer, byte[]>> load() {
            Map<Character, Map<Integer, byte[]>> tables = new HashMap<Character, Map<Integer, byte[]>>();
            for (String line : lines()) {
                if (line.isEmpty() || line.charAt(0) == '#' || line.charAt(0) == 'n') {
                    continue;
                }
                String[] parts = line.split(" ", -1);
                byte[] bytes = parts[2].equals("?") ? NONE : parts[2].equals("=") ? new byte[0]
                        : EncodingCore.hex2bin(parts[2].getBytes(StandardCharsets.ISO_8859_1));
                tables.computeIfAbsent(Character.valueOf(line.charAt(0)), tag -> new HashMap<Integer, byte[]>())
                        .put(Integer.valueOf(Integer.parseInt(parts[1], 16)), bytes);
            }
            Map<Character, Map<Integer, byte[]>> frozen = new HashMap<Character, Map<Integer, byte[]>>();
            for (Map.Entry<Character, Map<Integer, byte[]>> table : tables.entrySet()) {
                frozen.put(table.getKey(), Map.copyOf(table.getValue()));
            }
            return Map.copyOf(frozen);
        }

        static String[] lines() {
            return new String(Resources.read("iconv-tables.txt"), StandardCharsets.ISO_8859_1).split("\n");
        }

        /** The replacement for cp in the target (target bytes; UTF-8 for UCS-2), or null for glibc's '?'. */
        static byte[] replacement(int target, int cp) {
            char tag = switch (target) {
                case LATIN1 -> 'i';
                case CP1252 -> 'w';
                case UCS2LE, UCS2BE -> 'u';
                case ASCII -> 'a';
                default -> '-';
            };
            if (tag == '-') {
                return null;
            }
            Integer key = Integer.valueOf(cp);
            byte[] own = TABLES.get(Character.valueOf(tag)).get(key);
            byte[] bytes = own != null ? own : TABLES.get(Character.valueOf('a')).get(key);
            return bytes == null || bytes == NONE ? null : bytes;
        }
    }
}
