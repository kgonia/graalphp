package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.IdentityHashMap;

/**
 * mb_convert_encoding() as php-src 8.5's ext/mbstring does it: the encoding names libmbfl knows
 * (mbfl_encoding.c), the argument checks of mbstring.c, the detection among several from-encodings
 * (mb_guess_encoding_for_strings) and mb_fast_convert over the to_wchar / from_wchar filters of the encodings
 * modeled here: UTF-8, ASCII, ISO-8859-1, Windows-1252, UTF-16/32, UCS-2/4 (each with BE/LE), 7bit, 8bit, BASE64,
 * Quoted-Printable, UUENCODE and HTML-ENTITIES. A name PHP knows for any other encoding stops the request
 * ({@link PhpHost#unmodeled}) when a string would have to go through it.
 */
public final class MbConvert {
    private MbConvert() {
    }

    private static final int[] NO_WCHARS = new int[0];

    /** MBFL_BAD_INPUT: a wchar marking an invalid byte sequence. */
    private static final int BAD = -1;

    /** mbfl_encoding_ptr_list, in order: name, MIME name (null if none), aliases. */
    private static final String[][] ENCODINGS = {
        {"BASE64", "BASE64"},
        {"UUENCODE", "x-uuencode"},
        {"HTML-ENTITIES", "HTML-ENTITIES", "HTML", "html"},
        {"Quoted-Printable", "Quoted-Printable", "qprint"},
        {"7bit", "7bit"},
        {"8bit", "8bit", "binary"},
        {"UCS-4", "UCS-4", "ISO-10646-UCS-4", "UCS4"},
        {"UCS-4BE", "UCS-4BE", "byte4be"},
        {"UCS-4LE", "UCS-4LE", "byte4le"},
        {"UCS-2", "UCS-2", "ISO-10646-UCS-2", "UCS2", "UNICODE"},
        {"UCS-2BE", "UCS-2BE", "byte2be"},
        {"UCS-2LE", "UCS-2LE", "byte2le"},
        {"UTF-32", "UTF-32", "utf32"},
        {"UTF-32BE", "UTF-32BE"},
        {"UTF-32LE", "UTF-32LE"},
        {"UTF-16", "UTF-16", "utf16"},
        {"UTF-16BE", "UTF-16BE"},
        {"UTF-16LE", "UTF-16LE"},
        {"UTF-8", "UTF-8", "utf8"},
        {"UTF-7", "UTF-7", "utf7"},
        {"UTF7-IMAP", null, "mUTF-7"},
        {"ASCII", "US-ASCII", "ANSI_X3.4-1968", "iso-ir-6", "ANSI_X3.4-1986", "ISO_646.irv:1991", "US-ASCII",
            "ISO646-US", "us", "IBM367", "IBM-367", "cp367", "csASCII"},
        {"EUC-JP", "EUC-JP", "EUC", "EUC_JP", "eucJP", "x-euc-jp"},
        {"SJIS", "Shift_JIS", "x-sjis", "SHIFT-JIS"},
        {"eucJP-win", "EUC-JP", "eucJP-open", "eucJP-ms"},
        {"EUC-JP-2004", "EUC-JP", "EUC_JP-2004"},
        {"SJIS-Mobile#DOCOMO", "Shift_JIS", "SJIS-DOCOMO", "shift_jis-imode", "x-sjis-emoji-docomo"},
        {"SJIS-Mobile#KDDI", "Shift_JIS", "SJIS-KDDI", "shift_jis-kddi", "x-sjis-emoji-kddi"},
        {"SJIS-Mobile#SOFTBANK", "Shift_JIS", "SJIS-SOFTBANK", "shift_jis-softbank", "x-sjis-emoji-softbank"},
        {"SJIS-mac", "Shift_JIS", "MacJapanese", "x-Mac-Japanese"},
        {"SJIS-2004", "Shift_JIS", "SJIS2004", "Shift_JIS-2004"},
        {"UTF-8-Mobile#DOCOMO", "UTF-8", "UTF-8-DOCOMO", "UTF8-DOCOMO"},
        {"UTF-8-Mobile#KDDI-A", "UTF-8"},
        {"UTF-8-Mobile#KDDI-B", "UTF-8", "UTF-8-Mobile#KDDI", "UTF-8-KDDI", "UTF8-KDDI"},
        {"UTF-8-Mobile#SOFTBANK", "UTF-8", "UTF-8-SOFTBANK", "UTF8-SOFTBANK"},
        {"CP932", "Shift_JIS", "MS932", "Windows-31J", "MS_Kanji"},
        {"SJIS-win", "Shift_JIS", "SJIS-ms", "SJIS-open"},
        {"CP51932", "CP51932", "cp51932"},
        {"JIS", "ISO-2022-JP"},
        {"ISO-2022-JP", "ISO-2022-JP"},
        {"ISO-2022-JP-MS", "ISO-2022-JP", "ISO2022JPMS"},
        {"GB18030", "GB18030", "gb-18030", "gb-18030-2000"},
        {"GB18030-2022", "GB18030-2022"},
        {"Windows-1252", "Windows-1252", "cp1252"},
        {"Windows-1254", "Windows-1254", "CP1254", "CP-1254", "WINDOWS-1254"},
        {"ISO-8859-1", "ISO-8859-1", "ISO8859-1", "latin1"},
        {"ISO-8859-2", "ISO-8859-2", "ISO8859-2", "latin2"},
        {"ISO-8859-3", "ISO-8859-3", "ISO8859-3", "latin3"},
        {"ISO-8859-4", "ISO-8859-4", "ISO8859-4", "latin4"},
        {"ISO-8859-5", "ISO-8859-5", "ISO8859-5", "cyrillic"},
        {"ISO-8859-6", "ISO-8859-6", "ISO8859-6", "arabic"},
        {"ISO-8859-7", "ISO-8859-7", "ISO8859-7", "greek"},
        {"ISO-8859-8", "ISO-8859-8", "ISO8859-8", "hebrew"},
        {"ISO-8859-9", "ISO-8859-9", "ISO8859-9", "latin5"},
        {"ISO-8859-10", "ISO-8859-10", "ISO8859-10", "latin6"},
        {"ISO-8859-13", "ISO-8859-13", "ISO8859-13"},
        {"ISO-8859-14", "ISO-8859-14", "ISO8859-14", "latin8"},
        {"ISO-8859-15", "ISO-8859-15", "ISO8859-15"},
        {"ISO-8859-16", "ISO-8859-16", "ISO8859-16"},
        {"EUC-CN", "CN-GB", "CN-GB", "EUC_CN", "eucCN", "x-euc-cn", "gb2312"},
        {"CP936", "CP936", "CP-936", "GBK"},
        {"HZ", "HZ-GB-2312"},
        {"EUC-TW", "EUC-TW", "EUC_TW", "eucTW", "x-euc-tw"},
        {"BIG-5", "BIG5", "CN-BIG5", "BIG-FIVE", "BIGFIVE"},
        {"CP950", "BIG5"},
        {"EUC-KR", "EUC-KR", "EUC_KR", "eucKR", "x-euc-kr"},
        {"UHC", "UHC", "CP949"},
        {"ISO-2022-KR", "ISO-2022-KR"},
        {"Windows-1251", "Windows-1251", "CP1251", "CP-1251", "WINDOWS-1251"},
        {"CP866", "CP866", "CP-866", "IBM866", "IBM-866"},
        {"KOI8-R", "KOI8-R", "KOI8R"},
        {"KOI8-U", "KOI8-U", "KOI8U"},
        {"ArmSCII-8", "ArmSCII-8", "ArmSCII8", "ARMSCII-8", "ARMSCII8"},
        {"CP850", "CP850", "CP-850", "IBM850", "IBM-850"},
        {"ISO-2022-JP-2004", "ISO-2022-JP-2004"},
        {"ISO-2022-JP-MOBILE#KDDI", "ISO-2022-JP", "ISO-2022-JP-KDDI"},
        {"CP50220", "ISO-2022-JP", "cp50220raw", "cp50220-raw", "JIS-ms"},
        {"CP50221", "ISO-2022-JP"},
        {"CP50222", "ISO-2022-JP"},
    };

    // positions in ENCODINGS; BASE64..8bit are the ones mbfl_no_encoding puts at or below charset_min
    private static final int BASE64 = 0, UUENCODE = 1, HTML_ENT = 2, QPRINT = 3, SEVEN_BIT = 4, EIGHT_BIT = 5,
            UCS4 = 6, UCS4BE = 7, UCS4LE = 8, UCS2 = 9, UCS2BE = 10, UCS2LE = 11, UTF32 = 12, UTF32BE = 13,
            UTF32LE = 14, UTF16 = 15, UTF16BE = 16, UTF16LE = 17, UTF8 = 18, ASCII = 21, CP1252 = 43, ISO8859_1 = 45;

    static {
        if (!ENCODINGS[ASCII][0].equals("ASCII") || !ENCODINGS[CP1252][0].equals("Windows-1252")
                || !ENCODINGS[ISO8859_1][0].equals("ISO-8859-1")) {
            throw new IllegalStateException("MbConvert encoding table out of order");
        }
    }

    private static boolean modeled(int encoding) {
        return encoding <= UTF8 || encoding == ASCII || encoding == CP1252 || encoding == ISO8859_1;
    }

    // ------------------------------------------------------------------ names

    /** mbfl_name2encoding_ex: a name, then a MIME name, then an alias, compared ASCII case-insensitively; or -1. */
    static int lookup(byte[] s, int length) {
        if (length >= 2 && length <= 23) {
            for (int i = 0; i < ENCODINGS.length; i++) {
                if (equalsIgnoreCase(ENCODINGS[i][0], s, length)) {
                    return i;
                }
            }
        }
        for (int i = 0; i < ENCODINGS.length; i++) {
            if (ENCODINGS[i][1] != null && equalsIgnoreCase(ENCODINGS[i][1], s, length)) {
                return i;
            }
        }
        for (int i = 0; i < ENCODINGS.length; i++) {
            for (int a = 2; a < ENCODINGS[i].length; a++) {
                if (equalsIgnoreCase(ENCODINGS[i][a], s, length)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean equalsIgnoreCase(String name, byte[] s, int length) {
        if (name.length() != length) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            if (lower(name.charAt(i)) != lower(s[i] & 0xFF)) {
                return false;
            }
        }
        return true;
    }

    private static int lower(int c) {
        return c >= 'A' && c <= 'Z' ? c + 32 : c;
    }

    /** strlen() of a C string: the bytes before the first NUL. */
    private static int cLength(byte[] s) {
        for (int i = 0; i < s.length; i++) {
            if (s[i] == 0) {
                return i;
            }
        }
        return s.length;
    }

    /** zend_string_equals_ci. */
    private static boolean equalsCi(byte[] a, byte[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (lower(a[i] & 0xFF) != lower(b[i] & 0xFF)) {
                return false;
            }
        }
        return true;
    }

    /**
     * What php_mb_get_encoding remembers of an encoding argument another mbstring function resolved
     * (MBSTRG(last_used_encoding_name)): mb_convert_encoding() skips its deprecation for the same name next.
     */
    public static void remember(CoreState state, byte[] name) {
        if (state.mbLastEncodingName != null && equalsCi(name, state.mbLastEncodingName)) {
            return;
        }
        int encoding = lookup(name, cLength(name));
        if (encoding >= 0) {
            state.mbLastEncodingName = name.clone();
            state.mbLastEncoding = encoding;
        }
    }

    /** php_mb_get_encoding for mb_convert_encoding()'s $to_encoding. */
    private static int toEncoding(PhpHost host, CoreState state, byte[] name) {
        if (state.mbLastEncodingName != null && equalsCi(name, state.mbLastEncodingName)) {
            return state.mbLastEncoding;
        }
        int length = cLength(name);
        int encoding = lookup(name, length);
        if (encoding < 0) {
            throw host.error("ValueError", message("mb_convert_encoding(): Argument #2 ($to_encoding) must be a valid "
                    + "encoding, \"", name, length, "\" given"));
        }
        try {
            String deprecation = switch (encoding) {
                case BASE64 -> "Handling Base64 via mbstring is deprecated; use base64_encode/base64_decode instead";
                case QPRINT -> "Handling QPrint via mbstring is deprecated; use quoted_printable_encode/"
                        + "quoted_printable_decode instead";
                case HTML_ENT -> "Handling HTML entities via mbstring is deprecated; use htmlspecialchars, "
                        + "htmlentities, or mb_encode_numericentity/mb_decode_numericentity instead";
                case UUENCODE -> "Handling Uuencode via mbstring is deprecated; use convert_uuencode/"
                        + "convert_uudecode instead";
                default -> null;
            };
            if (deprecation != null) {
                host.deprecated("mb_convert_encoding(): " + deprecation);
            }
        } finally {
            state.mbLastEncodingName = name.clone();
            state.mbLastEncoding = encoding;
        }
        return encoding;
    }

    private static byte[] message(String before, byte[] s, int length, String after) {
        ByteSink out = new ByteSink(before.length() + length + after.length());
        out.ascii(before).write(s, 0, length).ascii(after);
        return out.toByteArray();
    }

    private static RuntimeException invalidFrom(PhpHost host, byte[] s, int offset, int length) {
        int shown = 0;
        while (shown < length && s[offset + shown] != 0) {
            shown++;
        }
        return host.error("ValueError", message("mb_convert_encoding(): Argument #3 ($from_encoding) contains invalid "
                + "encoding \"", Arrays.copyOfRange(s, offset, offset + shown), shown, "\""));
    }

    /** A list of encodings being built (php_mb_parse_encoding_list / _array). */
    private static final class Candidates {
        int[] list = new int[4];
        int size;
        boolean auto;

        void add(int encoding) {
            if (size == list.length) {
                list = Arrays.copyOf(list, size * 2);
            }
            list[size++] = encoding;
        }

        /** "auto": the default detect order (ASCII, UTF-8), once. */
        void addAuto() {
            if (!auto) {
                auto = true;
                add(ASCII);
                add(UTF8);
            }
        }
    }

    /** php_mb_parse_encoding_list for a $from_encoding string. */
    private static Candidates parseList(PhpHost host, byte[] value) {
        Candidates result = new Candidates();
        int length = value.length;
        if (length == 0) {
            return result;
        }
        int start = 0;
        if (value[0] == '"' && value[length - 1] == '"' && length > 2) {
            start = 1;
            length -= 2;
        }
        int end = start + length;
        int p1 = start;
        while (true) {
            int comma = -1;
            for (int i = p1; i < end; i++) {
                if (value[i] == ',') {
                    comma = i;
                    break;
                }
            }
            int p = comma >= 0 ? comma : end;
            while (p1 < p && (value[p1] == ' ' || value[p1] == '\t')) {
                p1++;
            }
            p--;
            while (p > p1 && (value[p] == ' ' || value[p] == '\t')) {
                p--;
            }
            int itemLength = p - p1 + 1;
            if (itemLength == 4 && (lower(value[p1]) == 'a' && lower(value[p1 + 1]) == 'u'
                    && lower(value[p1 + 2]) == 't' && lower(value[p1 + 3]) == 'o')) {
                result.addAuto();
            } else {
                int encoding = lookup(Arrays.copyOfRange(value, p1, p1 + itemLength), itemLength);
                if (encoding < 0) {
                    throw invalidFrom(host, value, p1, itemLength);
                }
                result.add(encoding);
            }
            if (comma < 0) {
                return result;
            }
            p1 = comma + 1;
        }
    }

    /** php_mb_parse_encoding_array for a $from_encoding array: each element as a string. */
    private static Candidates parseArray(PhpHost host, Object array) {
        Candidates result = new Candidates();
        for (int p = host.first(array); p >= 0; p = host.next(array, p)) {
            Object element = host.valueAt(array, p);
            byte[] name = host.isString(element) ? host.bytes(element) : host.toBytes(element);
            if (name.length == 4 && lower(name[0]) == 'a' && lower(name[1]) == 'u' && lower(name[2]) == 't'
                    && lower(name[3]) == 'o') {
                result.addAuto();
                continue;
            }
            int length = cLength(name);
            int encoding = lookup(name, length);
            if (encoding < 0) {
                throw invalidFrom(host, name, 0, length);
            }
            result.add(encoding);
        }
        return result;
    }

    // ------------------------------------------------------------------ mb_convert_encoding()

    /**
     * PHP_FUNCTION(mb_convert_encoding) after its parameters are parsed: input is a string's bytes or an array,
     * fromEncodings null (mb_internal_encoding()), a string's bytes or an array. Returns the converted bytes for a
     * string, an owned array for an array, or null for false.
     */
    public static Object convert(PhpHost host, CoreState state, Object input, byte[] toName, Object fromEncodings) {
        int to = toEncoding(host, state, toName);
        int[] from;
        int count;
        if (fromEncodings == null) {
            byte[] internal = state.mbInternalEncoding.getBytes(StandardCharsets.ISO_8859_1);
            from = new int[]{lookup(internal, internal.length)};
            count = 1;
        } else {
            Candidates parsed = fromEncodings instanceof byte[] list ? parseList(host, list)
                    : parseArray(host, fromEncodings);
            from = parsed.list;
            count = parsed.size;
        }
        if (count > 1) {
            // remove_non_encodings_from_elist
            int kept = 0;
            for (int i = 0; i < count; i++) {
                if (from[i] > EIGHT_BIT) {
                    from[kept++] = from[i];
                }
            }
            count = kept;
        }
        if (count == 0) {
            throw host.error("ValueError",
                    "mb_convert_encoding(): Argument #3 ($from_encoding) must specify at least one encoding");
        }
        Job job = new Job(host, state, to, Arrays.copyOf(from, count));
        if (input instanceof byte[] s) {
            return job.string(s);
        }
        Object result = job.array(input);
        return result == null ? host.newArray(0) : result;
    }

    /** One call's conversion settings. */
    private static final class Job {
        final PhpHost host;
        final int to;
        final int[] from;
        final int substitute;
        /** The arrays php_mb_convert_encoding_recursive is inside (GC_PROTECT_RECURSION). */
        IdentityHashMap<Object, Boolean> walking;

        Job(PhpHost host, CoreState state, int to, int[] from) {
            this.host = host;
            this.to = to;
            this.from = from;
            this.substitute = state.mbSubstitute;
        }

        /** php_mb_convert_encoding: the from-encoding (detected among several), then mb_fast_convert. */
        byte[] string(byte[] s) {
            int encoding = from.length == 1 ? from[0] : guess(host, s, from);
            return fastConvert(host, s, encoding, to, substitute);
        }

        /** php_mb_convert_encoding_recursive: keys and string values converted, scalars copied, objects dropped. */
        Object array(Object input) {
            if (walking == null) {
                walking = new IdentityHashMap<>();
            }
            if (walking.containsKey(input)) {
                walking.remove(input);
                host.warning("mb_convert_encoding(): Cannot convert recursively referenced values");
                return null;
            }
            walking.put(input, Boolean.TRUE);
            Object output = host.newArray(host.size(input));
            try {
                fill(input, output);
            } catch (RuntimeException | Error e) {
                host.release(output);
                throw e;
            }
            walking.remove(input);
            return output;
        }

        private void fill(Object input, Object output) {
            for (int p = host.first(input); p >= 0; p = host.next(input, p)) {
                Object key = host.keyAt(input, p);
                byte[] newKey = null;
                if (host.isString(key)) {
                    newKey = string(host.bytes(key));
                    if (newKey == null) {
                        continue;
                    }
                }
                Object value = host.valueAt(input, p);
                Object converted;
                boolean owned = true;
                if (host.isString(value)) {
                    byte[] bytes = string(host.bytes(value));
                    if (bytes == null) {
                        continue;
                    }
                    converted = host.string(bytes);
                } else if (host.isNull(value) || value instanceof Boolean || value instanceof Long
                        || value instanceof Double) {
                    converted = value;
                    owned = false;
                } else if (host.isArray(value)) {
                    Object nested = array(value);
                    converted = nested == null ? host.newArray(0) : nested;
                } else {
                    host.warning("mb_convert_encoding(): Object is not supported");
                    continue;
                }
                if (newKey == null) {
                    store(output, key, converted, owned);
                } else {
                    if (integerKey(newKey)) {
                        // zend_hash_add keeps such a key a string, which a host array normalizes
                        host.unmodeled("mb_convert_encoding() of an array key that converts to an integer string");
                    }
                    Object hostKey = host.string(newKey);
                    if (host.get(output, hostKey) != PhpHost.MISSING) {
                        // zend_hash_add: the first entry under a key stays
                        if (owned) {
                            host.release(converted);
                        }
                    } else {
                        store(output, hostKey, converted, owned);
                    }
                    host.release(hostKey);
                }
            }
        }

        private void store(Object array, Object key, Object value, boolean owned) {
            if (owned) {
                host.putOwned(array, key, value);
            } else {
                host.put(array, key, value);
            }
        }
    }

    /** ZEND_HANDLE_NUMERIC_STR: a canonical decimal integer in the long range. */
    private static boolean integerKey(byte[] s) {
        int t = 0;
        boolean negative = s.length > 0 && s[0] == '-';
        if (negative) {
            t++;
        }
        if (t >= s.length || s[t] < '0' || s[t] > '9' || s[t] == '0' && s.length > 1 || s.length - t > 19) {
            return false;
        }
        long value = 0;
        for (; t < s.length; t++) {
            if (s[t] < '0' || s[t] > '9') {
                return false;
            }
            value = value * 10 + (s[t] - '0');
        }
        return value >= 0 || negative && value == Long.MIN_VALUE;
    }

    // ------------------------------------------------------------------ detection

    /** rare_cp_bitvec.h: one bit per BMP code point, set for the 'rare' ones. */
    private static final class Rare {
        static final int[] BITS = load();

        private static int[] load() {
            String text = new String(Resources.read("mb-rare-cp.txt"), StandardCharsets.ISO_8859_1).trim();
            String[] words = text.split("\\s+");
            int[] bits = new int[words.length];
            for (int i = 0; i < words.length; i++) {
                bits[i] = Integer.parseUnsignedInt(words[i], 16);
            }
            return bits;
        }
    }

    /** estimate_demerits. */
    private static int demerits(int w) {
        if (Integer.compareUnsigned(w, 0xFFFF) > 0) {
            return 40;
        } else if (w >= 0x21 && w <= 0x2F) {
            return 6;
        } else if (((Rare.BITS[w >> 5] >>> (w & 0x1F)) & 1) != 0) {
            return 30;
        }
        return 1;
    }

    /**
     * mb_guess_encoding_for_strings for one string, not strict (mbstring.strict_detection is off), order
     * significant: the candidate with the fewest demerits, the first on a tie.
     */
    private static int guess(PhpHost host, byte[] s, int[] list) {
        if (s.length == 0) {
            return list[0];
        }
        int length = list.length;
        for (int encoding : list) {
            if (!modeled(encoding)) {
                host.unmodeled("mb_convert_encoding() detecting among " + names(list));
            }
        }
        Conv[] inputs = new Conv[length];
        long[] demerits = new long[length];
        float[] multipliers = new float[length];
        int finished = 0;
        for (int i = 0; i < length; i++) {
            multipliers[i] = (float) (1.0 + ((0.3 * i) / length));
            int encoding = list[i];
            int start = 0;
            // start_string: the byte order mark of UTF-8, UTF-16BE or UTF-16LE is skipped
            if (encoding == UTF8 && s.length >= 3 && (s[0] & 0xFF) == 0xEF && (s[1] & 0xFF) == 0xBB
                    && (s[2] & 0xFF) == 0xBF) {
                start = 3;
            } else if (encoding == UTF16BE && s.length >= 2 && (s[0] & 0xFF) == 0xFE && (s[1] & 0xFF) == 0xFF) {
                start = 2;
            } else if (encoding == UTF16LE && s.length >= 2 && (s[0] & 0xFF) == 0xFF && (s[1] & 0xFF) == 0xFE) {
                start = 2;
            }
            inputs[i] = new Conv(s, start, '?', false);
            if (start == s.length) {
                finished++;
            }
        }
        int[] buf = new int[128];
        // count_demerits
        while (length > 1 && finished < length) {
            for (int i = length - 1; i >= 0; i--) {
                Conv input = inputs[i];
                if (input.pos < input.end) {
                    int n = input.toWchar(list[i], buf, 128);
                    while (n > 0) {
                        int w = buf[--n];
                        demerits[i] += w == BAD ? 1000 : demerits(w);
                    }
                    if (input.pos == input.end) {
                        finished++;
                    }
                }
            }
        }
        int best = 0;
        long bestDemerits = 0;
        for (int i = 0; i < length; i++) {
            double weighted = demerits[i] * (double) multipliers[i];
            long value = weighted < 0x1p64 ? toUnsigned(weighted) : -1L;
            if (i == 0 || Long.compareUnsigned(value, bestDemerits) < 0) {
                best = i;
                bestDemerits = value;
            }
        }
        return list[best];
    }

    /** (uint64_t) of a non-negative double below 2^64. */
    private static long toUnsigned(double d) {
        return d < 0x1p63 ? (long) d : (long) (d - 0x1p63) + Long.MIN_VALUE;
    }

    private static String names(int[] list) {
        StringBuilder text = new StringBuilder();
        for (int encoding : list) {
            text.append(text.isEmpty() ? "" : ", ").append(ENCODINGS[encoding][0]);
        }
        return text.toString();
    }

    // ------------------------------------------------------------------ mb_fast_convert

    /** mb_fast_convert: BASE64 / QPrint targets read the raw bytes, BASE64 / QPrint / UUENCODE sources yield them. */
    private static byte[] fastConvert(PhpHost host, byte[] s, int from, int to, int substitute) {
        if (to == BASE64 || to == QPRINT) {
            from = EIGHT_BIT;
        } else if (from == BASE64 || from == QPRINT || from == UUENCODE) {
            to = EIGHT_BIT;
        }
        if (s.length == 0) {
            // no to_wchar / from_wchar call runs: empty in every encoding
            return new byte[0];
        }
        if (!modeled(from) || !modeled(to)) {
            host.unmodeled("mb_convert_encoding() from " + ENCODINGS[from][0] + " to " + ENCODINGS[to][0]);
        }
        Conv conv = new Conv(s, 0, substitute == -1 ? '?' : substitute, substitute == -1);
        int[] buf = new int[128];
        while (conv.pos < conv.end) {
            int n = conv.toWchar(from, buf, 128);
            conv.fromWchar(to, buf, 0, n, conv.pos == conv.end);
        }
        return conv.out.length == conv.outLength ? conv.out : Arrays.copyOf(conv.out, conv.outLength);
    }

    /** cp1252_ucs_table: bytes 0x80-0x9F. */
    private static final int[] CP1252_TABLE = {
        0x20AC, 0x0081, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021,
        0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0x008D, 0x017D, 0x008F,
        0x0090, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014,
        0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0x009D, 0x017E, 0x0178,
    };

    private static final byte[] BASE64_TABLE =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".getBytes(StandardCharsets.ISO_8859_1);

    /** qprint's hex2code_map. */
    private static int hex(int c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        } else if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        } else if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        return -1;
    }

    /** html_entities.c's mbfl_html_entity_list, in order. */
    private static final class Entities {
        static final byte[][] NAMES;
        static final int[] CODES;
        /** The first entity of each code point up to the largest. */
        static final byte[][] BY_CODE;

        static {
            String[] words = ("quot 34 amp 38 lt 60 gt 62 nbsp 160 iexcl 161 cent 162 pound 163 curren 164 yen 165 "
                + "brvbar 166 sect 167 uml 168 copy 169 ordf 170 laquo 171 not 172 shy 173 reg 174 macr 175 deg 176 "
                + "plusmn 177 sup2 178 sup3 179 acute 180 micro 181 para 182 middot 183 cedil 184 sup1 185 ordm 186 "
                + "raquo 187 frac14 188 frac12 189 frac34 190 iquest 191 Agrave 192 Aacute 193 Acirc 194 Atilde 195 "
                + "Auml 196 Aring 197 AElig 198 Ccedil 199 Egrave 200 Eacute 201 Ecirc 202 Euml 203 Igrave 204 "
                + "Iacute 205 Icirc 206 Iuml 207 ETH 208 Ntilde 209 Ograve 210 Oacute 211 Ocirc 212 Otilde 213 "
                + "Ouml 214 times 215 Oslash 216 Ugrave 217 Uacute 218 Ucirc 219 Uuml 220 Yacute 221 THORN 222 "
                + "szlig 223 agrave 224 aacute 225 acirc 226 atilde 227 auml 228 aring 229 aelig 230 ccedil 231 "
                + "egrave 232 eacute 233 ecirc 234 euml 235 igrave 236 iacute 237 icirc 238 iuml 239 eth 240 "
                + "ntilde 241 ograve 242 oacute 243 ocirc 244 otilde 245 ouml 246 divide 247 oslash 248 ugrave 249 "
                + "uacute 250 ucirc 251 uuml 252 yacute 253 thorn 254 yuml 255 OElig 338 oelig 339 Scaron 352 "
                + "scaron 353 Yuml 376 fnof 402 circ 710 tilde 732 Alpha 913 Beta 914 Gamma 915 Delta 916 "
                + "Epsilon 917 Zeta 918 Eta 919 Theta 920 Iota 921 Kappa 922 Lambda 923 Mu 924 Nu 925 Xi 926 "
                + "Omicron 927 Pi 928 Rho 929 Sigma 931 Tau 932 Upsilon 933 Phi 934 Chi 935 Psi 936 Omega 937 "
                + "alpha 945 beta 946 gamma 947 delta 948 epsilon 949 zeta 950 eta 951 theta 952 iota 953 kappa 954 "
                + "lambda 955 mu 956 nu 957 xi 958 omicron 959 pi 960 rho 961 sigmaf 962 sigma 963 tau 964 "
                + "upsilon 965 phi 966 chi 967 psi 968 omega 969 thetasym 977 upsih 978 piv 982 ensp 8194 "
                + "emsp 8195 thinsp 8201 zwnj 8204 zwj 8205 lrm 8206 rlm 8207 ndash 8211 mdash 8212 lsquo 8216 "
                + "rsquo 8217 sbquo 8218 ldquo 8220 rdquo 8221 bdquo 8222 dagger 8224 Dagger 8225 bull 8226 "
                + "hellip 8230 permil 8240 prime 8242 Prime 8243 lsaquo 8249 rsaquo 8250 oline 8254 frasl 8260 "
                + "euro 8364 weierp 8472 image 8465 real 8476 trade 8482 alefsym 8501 larr 8592 uarr 8593 "
                + "rarr 8594 darr 8595 harr 8596 crarr 8629 lArr 8656 uArr 8657 rArr 8658 dArr 8659 hArr 8660 "
                + "forall 8704 part 8706 exist 8707 empty 8709 nabla 8711 isin 8712 notin 8713 ni 8715 prod 8719 "
                + "sum 8721 minus 8722 lowast 8727 radic 8730 prop 8733 infin 8734 ang 8736 and 8743 or 8744 "
                + "cap 8745 cup 8746 int 8747 there4 8756 sim 8764 cong 8773 asymp 8776 ne 8800 equiv 8801 "
                + "le 8804 ge 8805 sub 8834 sup 8835 nsub 8836 sube 8838 supe 8839 oplus 8853 otimes 8855 "
                + "perp 8869 sdot 8901 lceil 8968 rceil 8969 lfloor 8970 rfloor 8971 lang 9001 rang 9002 loz 9674 "
                + "spades 9824 clubs 9827 hearts 9829 diams 9830").split(" ");
            int n = words.length / 2;
            NAMES = new byte[n][];
            CODES = new int[n];
            int max = 0;
            for (int i = 0; i < n; i++) {
                NAMES[i] = words[2 * i].getBytes(StandardCharsets.ISO_8859_1);
                CODES[i] = Integer.parseInt(words[2 * i + 1]);
                max = Math.max(max, CODES[i]);
            }
            BY_CODE = new byte[max + 1][];
            for (int i = 0; i < n; i++) {
                if (BY_CODE[CODES[i]] == null) {
                    BY_CODE[CODES[i]] = NAMES[i];
                }
            }
        }

        /** The code of the first entity named s[from, to), or -1. */
        static int code(byte[] s, int from, int to) {
            for (int i = 0; i < NAMES.length; i++) {
                byte[] name = NAMES[i];
                if (name.length == to - from && Arrays.equals(name, 0, name.length, s, from, to)) {
                    return CODES[i];
                }
            }
            return -1;
        }
    }

    private static boolean isEntityChar(int c) {
        return c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c == '#';
    }

    /**
     * One conversion: the input with its to_wchar state, and the output (mb_convert_buf) with its from_wchar
     * state, replacement character and error mode.
     */
    private static final class Conv {
        final byte[] in;
        int pos;
        final int end;
        int inState;
        byte[] out;
        int outLength;
        int outState;
        int replacement;
        /** MBFL_OUTPUTFILTER_ILLEGAL_MODE_NONE (else _CHAR). */
        boolean none;

        Conv(byte[] in, int pos, int replacement, boolean none) {
            this.in = in;
            this.pos = pos;
            this.end = in.length;
            this.replacement = replacement;
            this.none = none;
            this.out = new byte[Math.max(16, in.length + 8)];
        }

        private int at(int i) {
            return in[i] & 0xFF;
        }

        private void put(int b) {
            if (outLength == out.length) {
                out = Arrays.copyOf(out, outLength * 2);
            }
            out[outLength++] = (byte) b;
        }

        private void ascii(String s) {
            for (int i = 0; i < s.length(); i++) {
                put(s.charAt(i));
            }
        }

        // -------------------------------------------------------------- to_wchar

        int toWchar(int encoding, int[] buf, int size) {
            switch (encoding) {
                case UTF8:
                    return utf8ToWchar(buf, size);
                case ASCII, SEVEN_BIT: {
                    int o = 0;
                    while (pos < end && o < size) {
                        int c = at(pos++);
                        buf[o++] = c < 0x80 ? c : BAD;
                    }
                    return o;
                }
                case ISO8859_1, EIGHT_BIT: {
                    int o = 0;
                    while (pos < end && o < size) {
                        buf[o++] = at(pos++);
                    }
                    return o;
                }
                case CP1252: {
                    int o = 0;
                    while (pos < end && o < size) {
                        int c = at(pos++);
                        buf[o++] = c >= 0x80 && c < 0xA0 ? CP1252_TABLE[c - 0x80] : c;
                    }
                    return o;
                }
                case UTF16, UCS2, UTF32, UCS4: {
                    // mb_utf16_to_wchar and its kin: a byte order mark at the start picks the byte order
                    int unit = encoding == UTF16 || encoding == UCS2 ? 2 : 4;
                    if (inState == 0 && end - pos >= unit) {
                        long w = unit == 2 ? (at(pos) << 8) | at(pos + 1)
                                : ((long) at(pos) << 24) | (at(pos + 1) << 16) | (at(pos + 2) << 8) | at(pos + 3);
                        if (w == (unit == 2 ? 0xFFFE : 0xFFFE0000L)) {
                            pos += unit;
                            inState = 2;
                        } else if (w == 0xFEFF) {
                            pos += unit;
                        }
                    }
                    if (inState == 0) {
                        inState = 1;
                    }
                    boolean little = inState == 2;
                    return switch (encoding) {
                        case UTF16 -> utf16ToWchar(buf, size, little);
                        case UCS2 -> ucs2ToWchar(buf, size, little);
                        case UTF32 -> utf32ToWchar(buf, size, little, true);
                        default -> utf32ToWchar(buf, size, little, false);
                    };
                }
                case UTF16BE, UTF16LE:
                    return utf16ToWchar(buf, size, encoding == UTF16LE);
                case UCS2BE, UCS2LE:
                    return ucs2ToWchar(buf, size, encoding == UCS2LE);
                case UTF32BE, UTF32LE:
                    return utf32ToWchar(buf, size, encoding == UTF32LE, true);
                case UCS4BE, UCS4LE:
                    return utf32ToWchar(buf, size, encoding == UCS4LE, false);
                case BASE64:
                    return base64ToWchar(buf, size);
                case QPRINT:
                    return qprintToWchar(buf, size);
                case UUENCODE:
                    return uuencodeToWchar(buf, size);
                case HTML_ENT:
                    return htmlToWchar(buf, size);
                default:
                    throw new IllegalStateException(ENCODINGS[encoding][0]);
            }
        }

        /** mb_utf8_to_wchar. */
        private int utf8ToWchar(int[] buf, int size) {
            int p = pos;
            int e = end;
            int o = 0;
            while (p < e && o < size) {
                int c = at(p++);
                if (c < 0x80) {
                    buf[o++] = c;
                } else if (c < 0xC2) {
                    buf[o++] = BAD;
                } else if (c <= 0xDF) {
                    if (p < e) {
                        int c2 = at(p++);
                        if ((c2 & 0xC0) != 0x80) {
                            buf[o++] = BAD;
                            p--;
                        } else {
                            buf[o++] = ((c & 0x1F) << 6) | (c2 & 0x3F);
                        }
                    } else {
                        buf[o++] = BAD;
                    }
                } else if (c <= 0xEF) {
                    if (e - p >= 2) {
                        int c2 = at(p++);
                        int c3 = at(p++);
                        if ((c2 & 0xC0) != 0x80 || (c == 0xE0 && c2 < 0xA0) || (c == 0xED && c2 >= 0xA0)) {
                            buf[o++] = BAD;
                            p -= 2;
                        } else if ((c3 & 0xC0) != 0x80) {
                            buf[o++] = BAD;
                            p--;
                        } else {
                            buf[o++] = ((c & 0xF) << 12) | ((c2 & 0x3F) << 6) | (c3 & 0x3F);
                        }
                    } else {
                        buf[o++] = BAD;
                        if (p < e && (c != 0xE0 || at(p) >= 0xA0) && (c != 0xED || at(p) < 0xA0)
                                && (at(p) & 0xC0) == 0x80) {
                            p++;
                            if (p < e && (at(p) & 0xC0) == 0x80) {
                                p++;
                            }
                        }
                    }
                } else if (c <= 0xF4) {
                    if (e - p >= 3) {
                        int c2 = at(p++);
                        int c3 = at(p++);
                        int c4 = at(p++);
                        if ((c2 & 0xC0) != 0x80 || (c == 0xF0 && c2 < 0x90) || (c == 0xF4 && c2 >= 0x90)) {
                            buf[o++] = BAD;
                            p -= 3;
                        } else if ((c3 & 0xC0) != 0x80) {
                            buf[o++] = BAD;
                            p -= 2;
                        } else if ((c4 & 0xC0) != 0x80) {
                            buf[o++] = BAD;
                            p--;
                        } else {
                            buf[o++] = ((c & 0x7) << 18) | ((c2 & 0x3F) << 12) | ((c3 & 0x3F) << 6) | (c4 & 0x3F);
                        }
                    } else {
                        buf[o++] = BAD;
                        if (p < e) {
                            int c2 = at(p);
                            if ((c == 0xF0 && c2 >= 0x90) || (c == 0xF4 && c2 < 0x90) || (c >= 0xF1 && c <= 0xF3)) {
                                while (p < e && (at(p) & 0xC0) == 0x80) {
                                    p++;
                                }
                            }
                        }
                    }
                } else {
                    buf[o++] = BAD;
                }
            }
            pos = p;
            return o;
        }

        private int unit16(int p, boolean little) {
            return little ? (at(p + 1) << 8) | at(p) : (at(p) << 8) | at(p + 1);
        }

        /** mb_utf16be_to_wchar_default / mb_utf16le_to_wchar_default. */
        private int utf16ToWchar(int[] buf, int size, boolean little) {
            int length = end - pos;
            int p = pos;
            int e = pos + (length & ~1);
            int limit = size - 1;
            int o = 0;
            while (p < e && o < limit) {
                int n = unit16(p, little);
                p += 2;
                if (n >= 0xD800 && n <= 0xDBFF) {
                    if (p < e) {
                        int n2 = unit16(p, little);
                        p += 2;
                        if (n2 >= 0xD800 && n2 <= 0xDBFF) {
                            buf[o++] = BAD;
                            p -= 2;
                        } else if (n2 >= 0xDC00 && n2 <= 0xDFFF) {
                            buf[o++] = (((n & 0x3FF) << 10) | (n2 & 0x3FF)) + 0x10000;
                        } else {
                            buf[o++] = BAD;
                            buf[o++] = n2;
                        }
                    } else {
                        buf[o++] = BAD;
                    }
                } else if (n >= 0xDC00 && n <= 0xDFFF) {
                    buf[o++] = BAD;
                } else {
                    buf[o++] = n;
                }
            }
            if (p == e && (length & 1) != 0 && o < limit) {
                buf[o++] = BAD;
                p++;
            }
            pos = p;
            return o;
        }

        /** mb_ucs2be_to_wchar / mb_ucs2le_to_wchar. */
        private int ucs2ToWchar(int[] buf, int size, boolean little) {
            int length = end - pos;
            int p = pos;
            int e = pos + (length & ~1);
            int o = 0;
            while (p < e && o < size) {
                buf[o++] = unit16(p, little);
                p += 2;
            }
            if (p == e && (length & 1) != 0 && o < size) {
                buf[o++] = BAD;
                p++;
            }
            pos = p;
            return o;
        }

        /** mb_utf32be_to_wchar and kin (utf: reject surrogates and code points past U+10FFFF), mb_ucs4be_to_wchar. */
        private int utf32ToWchar(int[] buf, int size, boolean little, boolean utf) {
            int length = end - pos;
            int p = pos;
            int e = pos + (length & ~3);
            int o = 0;
            while (p < e && o < size) {
                int w = little ? (at(p + 3) << 24) | (at(p + 2) << 16) | (at(p + 1) << 8) | at(p)
                        : (at(p) << 24) | (at(p + 1) << 16) | (at(p + 2) << 8) | at(p + 3);
                p += 4;
                if (utf) {
                    buf[o++] = w >= 0 && w < 0x110000 && (w < 0xD800 || w > 0xDFFF) ? w : BAD;
                } else {
                    buf[o++] = w;
                }
            }
            if (p == e && (length & 3) != 0 && o < size) {
                buf[o++] = BAD;
                p = pos + length;
            }
            pos = p;
            return o;
        }

        /** mb_base64_to_wchar: whitespace and '=' skipped anywhere. */
        private int base64ToWchar(int[] buf, int size) {
            int bits = inState & 0xFF;
            int cache = inState >>> 8;
            int o = 0;
            int p = pos;
            while (p < end && size - o >= 3) {
                int c = at(p++);
                if (c == '\r' || c == '\n' || c == ' ' || c == '\t' || c == '=') {
                    continue;
                }
                int value;
                if (c >= 'A' && c <= 'Z') {
                    value = c - 'A';
                } else if (c >= 'a' && c <= 'z') {
                    value = c - 'a' + 26;
                } else if (c >= '0' && c <= '9') {
                    value = c - '0' + 52;
                } else if (c == '+') {
                    value = 62;
                } else if (c == '/') {
                    value = 63;
                } else {
                    value = -1;
                }
                if (value == -1) {
                    buf[o++] = BAD;
                } else {
                    bits += 6;
                    cache = (cache << 6) | (value & 0x3F);
                    if (bits == 24) {
                        buf[o++] = (cache >> 16) & 0xFF;
                        buf[o++] = (cache >> 8) & 0xFF;
                        buf[o++] = cache & 0xFF;
                        bits = 0;
                        cache = 0;
                    }
                }
            }
            if (p == end) {
                if (bits == 18) {
                    buf[o++] = (cache >> 10) & 0xFF;
                    buf[o++] = (cache >> 2) & 0xFF;
                } else if (bits == 12) {
                    buf[o++] = (cache >> 4) & 0xFF;
                }
            } else {
                inState = (cache << 8) | (bits & 0xFF);
            }
            pos = p;
            return o;
        }

        /** mb_qprint_to_wchar. */
        private int qprintToWchar(int[] buf, int size) {
            int p = pos;
            int e = end;
            int limit = size - 2;
            int o = 0;
            while (p < e && o < limit) {
                int c = at(p++);
                if (c == '=' && p < e) {
                    int c2 = at(p++);
                    if (hex(c2) >= 0 && p < e) {
                        int c3 = at(p++);
                        if (hex(c3) >= 0) {
                            buf[o++] = hex(c2) << 4 | hex(c3);
                        } else {
                            buf[o++] = '=';
                            buf[o++] = c2;
                            buf[o++] = c3;
                        }
                    } else if (c2 == '\r' && p < e) {
                        int c3 = at(p++);
                        if (c3 != '\n') {
                            buf[o++] = c3;
                        }
                    } else if (c2 != '\n') {
                        buf[o++] = '=';
                        buf[o++] = c2;
                    }
                } else {
                    buf[o++] = c;
                }
            }
            pos = p;
            return o;
        }

        private static int uudec(int c) {
            return (c - ' ') & 077;
        }

        /** mb_uuencode_to_wchar: states ground (0), size (3), a (4), skip_newline (8). */
        private int uuencodeToWchar(int[] buf, int size) {
            int p = pos;
            int e = end;
            int o = 0;
            int state = inState & 0xFF;
            int count = inState >>> 8;
            while (p < e && size - o >= 3) {
                int c = at(p++);
                switch (state) {
                    case 0:
                        if (c == 'b' && e - p >= 5 && at(p) == 'e' && at(p + 1) == 'g' && at(p + 2) == 'i'
                                && at(p + 3) == 'n' && at(p + 4) == ' ') {
                            p += 5;
                            while (p < e && at(p++) != '\n') {
                                // up to the newline
                            }
                            state = 3;
                        }
                        break;
                    case 3:
                        count = uudec(c);
                        state = 4;
                        break;
                    case 4: {
                        if (e - p < 4) {
                            p = e;
                            break;
                        }
                        int a = uudec(c);
                        int b = uudec(at(p++));
                        int cc = uudec(at(p++));
                        int d = uudec(at(p++));
                        if (count > 0) {
                            buf[o++] = ((a << 2) | (b >> 4)) & 0xFF;
                            count--;
                        }
                        if (count > 0) {
                            buf[o++] = ((b << 4) | (cc >> 2)) & 0xFF;
                            count--;
                        }
                        if (count > 0) {
                            buf[o++] = ((cc << 6) | d) & 0xFF;
                            count--;
                        }
                        state = count != 0 ? 4 : 8;
                        break;
                    }
                    case 8:
                        state = 3;
                        break;
                    default:
                        break;
                }
            }
            inState = (count << 8) | state;
            pos = p;
            return o;
        }

        /** mb_htmlent_to_wchar. */
        private int htmlToWchar(int[] buf, int size) {
            int p = pos;
            int e = end;
            int o = 0;
            while (p < e && o < size) {
                int c = at(p++);
                if (c != '&') {
                    buf[o++] = c;
                    continue;
                }
                int terminator = p;
                while (terminator < e && isEntityChar(at(terminator))) {
                    terminator++;
                }
                if (terminator < e && at(terminator) == ';') {
                    if (at(p) == '#' && e - p >= 2) {
                        int value = numericEntity(p + 1, terminator);
                        if (value != BAD) {
                            buf[o++] = value;
                            p = terminator + 1;
                            continue;
                        }
                    } else if (terminator > p) {
                        int code = Entities.code(in, p, terminator);
                        if (code >= 0) {
                            buf[o++] = code;
                            p = terminator + 1;
                            continue;
                        }
                    }
                }
                // bad_entity: the text as it is
                buf[o++] = '&';
                while (p < terminator && o < size) {
                    buf[o++] = at(p++);
                }
                if (terminator < e && at(terminator) == ';' && o < size) {
                    buf[o++] = at(p++);
                }
            }
            pos = p;
            return o;
        }

        /** A numeric entity's digits (unsigned int arithmetic, wrapping), or BAD when not one up to U+10FFFF. */
        private int numericEntity(int digits, int terminator) {
            int value = 0;
            if (at(digits) == 'x' || at(digits) == 'X') {
                digits++;
                if (digits == terminator) {
                    return BAD;
                }
                while (digits < terminator) {
                    int d = hex(at(digits++));
                    if (d < 0) {
                        return BAD;
                    }
                    value = value * 16 + d;
                }
            } else {
                if (digits == terminator) {
                    return BAD;
                }
                while (digits < terminator) {
                    int digit = at(digits++);
                    if (digit < '0' || digit > '9') {
                        return BAD;
                    }
                    value = value * 10 + (digit - '0');
                }
            }
            return Integer.compareUnsigned(value, 0x10FFFF) > 0 ? BAD : value;
        }

        // -------------------------------------------------------------- from_wchar

        /** mb_illegal_output: the marker (the replacement character unless mode none), retried once with '?'. */
        private void illegal(int encoding) {
            int[] marker = none ? NO_WCHARS : new int[]{replacement};
            int savedReplacement = replacement;
            boolean savedNone = none;
            if (!none && replacement != '?') {
                replacement = '?';
            } else {
                none = true;
            }
            fromWchar(encoding, marker, 0, marker.length, false);
            replacement = savedReplacement;
            none = savedNone;
        }

        void fromWchar(int encoding, int[] in, int off, int len, boolean endOfInput) {
            switch (encoding) {
                case UTF8 -> wcharToUtf8(in, off, len);
                case ASCII, SEVEN_BIT, ISO8859_1, EIGHT_BIT -> {
                    long max = encoding == ASCII || encoding == SEVEN_BIT ? 0x80 : 0x100;
                    for (int i = off; i < off + len; i++) {
                        long w = in[i] & 0xFFFFFFFFL;
                        if (w < max) {
                            put((int) w);
                        } else {
                            illegal(encoding);
                        }
                    }
                }
                case CP1252 -> wcharToCp1252(in, off, len);
                case UTF16, UTF16BE, UTF16LE -> wcharToUtf16(in, off, len, encoding == UTF16LE);
                case UCS2, UCS2BE, UCS2LE -> {
                    boolean little = encoding == UCS2LE;
                    for (int i = off; i < off + len; i++) {
                        long w = in[i] & 0xFFFFFFFFL;
                        if (w < 0x10000) {
                            put16((int) w, little);
                        } else {
                            illegal(encoding);
                        }
                    }
                }
                case UTF32, UTF32BE, UTF32LE, UCS4, UCS4BE, UCS4LE -> {
                    boolean little = encoding == UTF32LE || encoding == UCS4LE;
                    boolean utf = encoding == UTF32 || encoding == UTF32BE || encoding == UTF32LE;
                    for (int i = off; i < off + len; i++) {
                        int w = in[i];
                        if (utf ? w >= 0 && w < 0x110000 : w != BAD) {
                            if (little) {
                                put(w);
                                put(w >>> 8);
                                put(w >>> 16);
                                put(w >>> 24);
                            } else {
                                put(w >>> 24);
                                put(w >>> 16);
                                put(w >>> 8);
                                put(w);
                            }
                        } else {
                            illegal(encoding);
                        }
                    }
                }
                case BASE64 -> wcharToBase64(in, off, len, endOfInput);
                case QPRINT -> wcharToQprint(in, off, len);
                case UUENCODE -> wcharToUuencode(in, off, len, endOfInput);
                case HTML_ENT -> wcharToHtml(in, off, len);
                default -> throw new IllegalStateException(ENCODINGS[encoding][0]);
            }
        }

        private void put16(int w, boolean little) {
            if (little) {
                put(w);
                put(w >>> 8);
            } else {
                put(w >>> 8);
                put(w);
            }
        }

        /** mb_wchar_to_utf8: surrogates and code points past U+10FFFF are errors. */
        private void wcharToUtf8(int[] in, int off, int len) {
            for (int i = off; i < off + len; i++) {
                int w = in[i];
                if (w >= 0 && w < 0x80) {
                    put(w);
                } else if (w >= 0 && w < 0x800) {
                    put(((w >> 6) & 0x1F) | 0xC0);
                    put((w & 0x3F) | 0x80);
                } else if (w >= 0xD800 && w <= 0xDFFF) {
                    illegal(UTF8);
                } else if (w >= 0 && w < 0x10000) {
                    put(((w >> 12) & 0xF) | 0xE0);
                    put(((w >> 6) & 0x3F) | 0x80);
                    put((w & 0x3F) | 0x80);
                } else if (w >= 0 && w < 0x110000) {
                    put(((w >> 18) & 0x7) | 0xF0);
                    put(((w >> 12) & 0x3F) | 0x80);
                    put(((w >> 6) & 0x3F) | 0x80);
                    put((w & 0x3F) | 0x80);
                } else {
                    illegal(UTF8);
                }
            }
        }

        /** mb_wchar_to_cp1252. */
        private void wcharToCp1252(int[] in, int off, int len) {
            outer:
            for (int i = off; i < off + len; i++) {
                long w = in[i] & 0xFFFFFFFFL;
                if (w >= 0x100) {
                    for (int n = 0; n < 32; n++) {
                        if (w == CP1252_TABLE[n]) {
                            put(0x80 + n);
                            continue outer;
                        }
                    }
                    illegal(CP1252);
                } else if (w <= 0x7F || w >= 0xA0 || w == 0x81 || w == 0x8D || w == 0x8F || w == 0x90 || w == 0x9D) {
                    put((int) w);
                } else {
                    illegal(CP1252);
                }
            }
        }

        /** mb_wchar_to_utf16be_default / _le: surrogate code points pass, past U+10FFFF is an error. */
        private void wcharToUtf16(int[] in, int off, int len, boolean little) {
            for (int i = off; i < off + len; i++) {
                int w = in[i];
                if (w >= 0 && w < 0x10000) {
                    put16(w, little);
                } else if (w >= 0 && w < 0x110000) {
                    put16((((w >> 10) - 0x40) | 0xD800) & 0xFFFF, little);
                    put16((w & 0x3FF) | 0xDC00, little);
                } else {
                    illegal(little ? UTF16LE : UTF16BE);
                }
            }
        }

        /** mb_wchar_to_base64: CR LF before a group once more than 72 characters are on the line. */
        private void wcharToBase64(int[] in, int off, int len, boolean endOfInput) {
            int bits = (outState & 0x3) * 8;
            int chars = ((outState >>> 2) & 0x3F) * 4;
            int cache = outState >>> 8;
            for (int i = off; i < off + len; i++) {
                cache = (cache << 8) | (in[i] & 0xFF);
                bits += 8;
                if (bits == 24) {
                    if (chars > 72) {
                        put('\r');
                        put('\n');
                        chars = 0;
                    }
                    put(BASE64_TABLE[(cache >> 18) & 0x3F]);
                    put(BASE64_TABLE[(cache >> 12) & 0x3F]);
                    put(BASE64_TABLE[(cache >> 6) & 0x3F]);
                    put(BASE64_TABLE[cache & 0x3F]);
                    chars += 4;
                    bits = 0;
                    cache = 0;
                }
            }
            if (endOfInput && bits != 0) {
                if (chars > 72) {
                    put('\r');
                    put('\n');
                }
                if (bits == 8) {
                    put(BASE64_TABLE[(cache >> 2) & 0x3F]);
                    put(BASE64_TABLE[(cache & 0x3) << 4]);
                    put('=');
                } else {
                    put(BASE64_TABLE[(cache >> 10) & 0x3F]);
                    put(BASE64_TABLE[(cache >> 4) & 0x3F]);
                    put(BASE64_TABLE[(cache & 0xF) << 2]);
                }
                put('=');
            } else {
                outState = (cache << 8) | (((chars / 4) & 0x3F) << 2) | ((bits / 8) & 0x3);
            }
        }

        private static int nibble(int n) {
            return n < 10 ? n + '0' : n - 10 + 'A';
        }

        /** mb_wchar_to_qprint: the wchars are raw bytes; a soft break once 72 characters are on the line. */
        private void wcharToQprint(int[] in, int off, int len) {
            int chars = outState;
            for (int i = off; i < off + len; i++) {
                int w = in[i];
                if (w == 0) {
                    put(0);
                    chars = 0;
                    continue;
                } else if (w == '\n') {
                    put('\r');
                    put('\n');
                    chars = 0;
                    continue;
                } else if (w == '\r') {
                    continue;
                }
                if (chars >= 72) {
                    put('=');
                    put('\r');
                    put('\n');
                    chars = 0;
                }
                if (w < 0 || w >= 0x80 || w == '=') {
                    put('=');
                    put(nibble((w >> 4) & 0xF));
                    put(nibble(w & 0xF));
                    chars += 3;
                } else {
                    put(w);
                    chars++;
                }
            }
            outState = chars;
        }

        private static int sixBits(int bits) {
            return bits == 0 ? '`' : bits + 32;
        }

        /** mb_wchar_to_uuencode, its line length byte fixed up across calls. */
        private void wcharToUuencode(int[] in, int off, int len, boolean endOfInput) {
            int bytesEncoded = (outState >>> 1) & 0x7F;
            int cachedCount = (outState >>> 8) & 0xFF;
            int cachedBits = outState >>> 16;
            int i = off;
            boolean flushed = false;
            if (outState == 0) {
                ascii("begin 0644 filename\n");
                put(Math.min(len, 45) + 32);
                outState |= 1;
            } else if (len == 0 && endOfInput && bytesEncoded == 0 && cachedCount == 0) {
                outLength--;
                return;
            } else {
                int lenByte = outLength - (bytesEncoded * 4 / 3) - 1;
                if (cachedCount != 0) {
                    lenByte -= cachedCount == 2 ? 1 : 2;
                }
                out[lenByte] = (byte) (Math.min(bytesEncoded + len + (cachedCount != 0 ? (cachedCount == 2 ? 1 : 2)
                        : 0), 45) + 32);
                if (cachedCount != 0) {
                    if (cachedCount == 2) {
                        int w = cachedBits;
                        int w2 = 0;
                        int w3 = 0;
                        if (len != 0) {
                            w2 = in[i++];
                            len--;
                        }
                        if (len != 0) {
                            w3 = in[i++];
                            len--;
                        }
                        put(sixBits((w << 4) + ((w2 >> 4) & 0xF)));
                        put(sixBits(((w2 & 0xF) << 2) + ((w3 >> 6) & 0x3)));
                        put(sixBits(w3 & 0x3F));
                    } else {
                        int w2 = cachedBits;
                        int w3 = 0;
                        if (len != 0) {
                            w3 = in[i++];
                            len--;
                        }
                        put(sixBits((w2 << 2) + ((w3 >> 6) & 0x3)));
                        put(sixBits(w3 & 0x3F));
                    }
                    cachedCount = 0;
                    cachedBits = 0;
                    flushed = true;
                }
            }
            while (flushed || len-- != 0) {
                if (!flushed) {
                    int w = in[i++];
                    int w2 = 0;
                    int w3 = 0;
                    if (len == 0) {
                        if (!endOfInput) {
                            put(sixBits((w >> 2) & 0x3F));
                            cachedBits = w & 0x3;
                            cachedCount = 2;
                            break;
                        }
                    } else {
                        w2 = in[i++];
                        len--;
                    }
                    if (len == 0) {
                        if (!endOfInput) {
                            put(sixBits((w >> 2) & 0x3F));
                            put(sixBits(((w & 0x3) << 4) + ((w2 >> 4) & 0xF)));
                            cachedBits = w2 & 0xF;
                            cachedCount = 4;
                            break;
                        }
                    } else {
                        w3 = in[i++];
                        len--;
                    }
                    put(sixBits((w >> 2) & 0x3F));
                    put(sixBits(((w & 0x3) << 4) + ((w2 >> 4) & 0xF)));
                    put(sixBits(((w2 & 0xF) << 2) + ((w3 >> 6) & 0x3)));
                    put(sixBits(w3 & 0x3F));
                }
                flushed = false;
                // possible_line_break
                bytesEncoded += 3;
                if (bytesEncoded >= 45) {
                    put('\n');
                    if (len != 0 || !endOfInput) {
                        put(Math.min(len, 45) + 32);
                    }
                    bytesEncoded = 0;
                }
            }
            if (bytesEncoded != 0 && endOfInput) {
                put('\n');
            }
            outState = ((cachedBits & 0xFF) << 16) | ((cachedCount & 0xFF) << 8) | ((bytesEncoded & 0x7F) << 1)
                    | (outState & 1);
        }

        /** mb_wchar_to_htmlent: bytes 0x80-0xFF and code points past them become entities, named when one is. */
        private void wcharToHtml(int[] in, int off, int len) {
            for (int i = off; i < off + len; i++) {
                int w = in[i];
                if (w >= 0 && w < 0x80) {
                    put(w);
                    continue;
                }
                put('&');
                byte[] name = w >= 0 && w < Entities.BY_CODE.length ? Entities.BY_CODE[w] : null;
                if (name != null) {
                    for (byte b : name) {
                        put(b);
                    }
                } else {
                    put('#');
                    ascii(Long.toString(w & 0xFFFFFFFFL));
                }
                put(';');
            }
        }
    }
}
