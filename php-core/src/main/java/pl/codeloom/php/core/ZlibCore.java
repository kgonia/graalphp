package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * ext/zlib's compression functions (php-src 8.5 ext/zlib/zlib.c) over zlib 1.3.1's deflate ({@link ZlibDeflate}) and
 * inflate ({@link ZlibInflate}): the one-shot encoders and decoders and the incremental DeflateContext and
 * InflateContext. A DeflateContext's state is a {@link ZlibDeflate}, an InflateContext's an {@link InflateState}
 * (closed with its object).
 */
public final class ZlibCore {
    /** PHP_ZLIB_ENCODING_* (windowBits): raw deflate, gzip, zlib, and zlib_decode's detection. */
    public static final int ENCODING_RAW = -15, ENCODING_GZIP = 31, ENCODING_DEFLATE = 15, ENCODING_ANY = 47;
    /** zlib's flush values (Z_NO_FLUSH .. Z_BLOCK). */
    public static final int NO_FLUSH = 0, SYNC_FLUSH = 2, FINISH = 4, BLOCK = 5;
    private static final int OK = 0, STREAM_END = 1, NEED_DICT = 2, DATA_ERROR = -3, MEM_ERROR = -4,
            BUF_ERROR = -5;
    /** Inflate output grows by inflate_add's CHUNK_SIZE. */
    private static final int CHUNK_SIZE = 8192;
    /** The largest byte array the JVM allocates. */
    private static final long MAX_ARRAY = Integer.MAX_VALUE - 16;
    private static final byte[] EMPTY = {};

    private ZlibCore() {
    }

    /** zError(): zlib's message for a status. */
    private static String zError(int status) {
        return switch (status) {
            case NEED_DICT -> "need dictionary";
            case STREAM_END -> "stream end";
            case OK -> "";
            case -1 -> "file error";
            case -2 -> "stream error";
            case DATA_ERROR -> "data error";
            case MEM_ERROR -> "insufficient memory";
            case BUF_ERROR -> "buffer error";
            case -6 -> "incompatible version";
            default -> "";
        };
    }

    /** PHP_ZLIB_BUFFER_SIZE_GUESS. */
    private static long sizeGuess(long length) {
        return (long) ((double) length * 1.015) + 10 + 8 + 4 + 1;
    }

    private static int arraySize(PhpHost host, long size, String what) {
        if (size > MAX_ARRAY) {
            host.unmodeled(what + " over 2 GiB");
            throw new UnsupportedOperationException(what + " over 2 GiB");
        }
        return (int) size;
    }

    // ------------------------------------------------------------------ one-shot

    /**
     * php_zlib_encode (gzdeflate, gzencode, gzcompress, zlib_encode): level and encoding already checked. Null, with
     * its warning, when deflate doesn't finish in the guessed buffer.
     */
    public static byte[] encode(PhpHost host, String function, byte[] data, int encoding, int level) {
        ZlibDeflate z = ZlibDeflate.init(level, encoding, 9, 0, data.length);
        byte[] out = new byte[arraySize(host, sizeGuess(data.length), function + "() output")];
        z.input(data, 0, data.length);
        z.output(out, 0, out.length);
        int status = z.deflate(ZlibDeflate.FINISH);
        if (status == ZlibDeflate.STREAM_END) {
            return Arrays.copyOf(out, (int) z.totalOut());
        }
        host.warning(function + "(): " + zError(status));
        return null;
    }

    /**
     * php_zlib_decode (gzinflate, gzdecode, gzuncompress, zlib_decode): maxLength already checked (0: no limit).
     * Null, with zlib's message as a warning, when the data doesn't decode.
     */
    public static byte[] decode(PhpHost host, String function, byte[] data, int encoding, long maxLength) {
        int status = DATA_ERROR;
        if (data.length != 0) {
            // the data must be zero terminated: inflate sees the NUL after it
            byte[] terminated = Arrays.copyOf(data, data.length + 1);
            for (;;) {
                ZlibInflate z = switch (encoding) {
                    case ENCODING_RAW -> ZlibInflate.raw();
                    case ENCODING_GZIP -> ZlibInflate.gzip();
                    case ENCODING_DEFLATE -> ZlibInflate.zlib();
                    default -> ZlibInflate.detect(terminated, 0, terminated.length);
                };
                try {
                    z.input(terminated, 0, terminated.length);
                    Rounds result = inflateRounds(host, function, z, maxLength);
                    if (result.status == STREAM_END) {
                        return result.data;
                    }
                    status = result.status;
                } finally {
                    z.close();
                }
                // raw deflated data?
                if (status == DATA_ERROR && encoding == ENCODING_ANY) {
                    encoding = ENCODING_RAW;
                    continue;
                }
                break;
            }
        }
        host.warning(function + "(): " + zError(status));
        return null;
    }

    private record Rounds(int status, byte[] data) {
    }

    /** php_zlib_inflate_rounds: at most 100 inflate() calls into a buffer that grows by an eighth each time. */
    private static Rounds inflateRounds(PhpHost host, String function, ZlibInflate z, long max) {
        long size = max != 0 && max < z.availIn() ? max : z.availIn();
        long used = 0;
        byte[] buffer = null;
        int status;
        int round = 0;
        do {
            if (max != 0 && max <= used) {
                status = MEM_ERROR;
            } else {
                int length = arraySize(host, size, function + "() output");
                buffer = buffer == null ? new byte[length] : Arrays.copyOf(buffer, length);
                int free = (int) (size - used);
                z.output(buffer, (int) used, free);
                status = z.inflate(NO_FLUSH);
                used += free - z.availOut();
                size += (size >> 3) + 1;
            }
        } while ((status == BUF_ERROR || status == OK && z.availIn() != 0) && ++round < 100);
        if (status == STREAM_END) {
            return new Rounds(status, buffer.length == used ? buffer : Arrays.copyOf(buffer, (int) used));
        }
        // zpipe.c's inf(): Z_OK here is short (invalid) data
        return new Rounds(status == OK ? DATA_ERROR : status, null);
    }

    // ------------------------------------------------------------------ options (array|object $options)

    /** zend_hash_str_find on an options array, or on an object's property table (Z_OBJPROP); MISSING if absent. */
    private static Object option(PhpHost host, Object options, String name) {
        if (options == null) {
            return PhpHost.MISSING;
        }
        if (host.isArray(options)) {
            Object value = host.get(options, host.string(name.getBytes(StandardCharsets.US_ASCII)));
            return value == PhpHost.MISSING ? value : host.deref(value);
        }
        Object[] table = host.propertyTable(options);
        for (int i = 0; i + 1 < table.length; i += 2) {
            if (name.equals(table[i])) {
                return host.deref(table[i + 1]);
            }
        }
        return PhpHost.MISSING;
    }

    /** An integer option as zval_get_long reads it, or its default. */
    private static long longOption(PhpHost host, Object options, String name, long missing) {
        Object value = option(host, options, name);
        return value == PhpHost.MISSING ? missing : host.toLong(value);
    }

    /**
     * zlib_create_dictionary_string: the "dictionary" option (a string, or an array of non-empty NUL-free strings
     * each followed by a NUL); null without one (an empty array is none, an empty string is an empty dictionary).
     */
    private static byte[] dictionary(PhpHost host, String function, Object options) {
        Object value = option(host, options, "dictionary");
        if (value == PhpHost.MISSING) {
            return null;
        }
        if (host.isString(value)) {
            return host.bytes(value).clone();
        }
        if (!host.isArray(value)) {
            throw CoreArgs.typeError(host, function, 2, "options", "zero-terminated string or array", value);
        }
        if (host.size(value) == 0) {
            return null;
        }
        java.io.ByteArrayOutputStream joined = new java.io.ByteArrayOutputStream();
        for (int p = host.first(value); p != -1; p = host.next(value, p)) {
            byte[] string = host.toBytes(host.valueAt(value, p));
            if (string.length == 0) {
                throw CoreArgs.valueError(host, function, 2, "options", "must not contain empty strings");
            }
            for (byte b : string) {
                if (b == 0) {
                    throw CoreArgs.valueError(host, function, 2, "options", "must not contain strings with null bytes");
                }
            }
            joined.writeBytes(string);
            joined.write(0);
        }
        return joined.toByteArray();
    }

    private static boolean knownEncoding(long encoding) {
        return encoding == ENCODING_RAW || encoding == ENCODING_GZIP || encoding == ENCODING_DEFLATE;
    }

    private static void checkFlush(PhpHost host, String function, long flush) {
        if (flush < NO_FLUSH || flush > BLOCK) {
            throw CoreArgs.valueError(host, function, 3, "flush_mode", "must be one of ZLIB_NO_FLUSH, ZLIB_PARTIAL_FLUSH,"
                    + " ZLIB_SYNC_FLUSH, ZLIB_FULL_FLUSH, ZLIB_BLOCK, or ZLIB_FINISH");
        }
    }

    // ------------------------------------------------------------------ DeflateContext

    /** deflate_init(): the context's state, or null (with its warning) when zlib refuses the parameters. */
    public static ZlibDeflate deflateInit(PhpHost host, String function, long encoding, Object options) {
        long level = longOption(host, options, "level", -1);
        if (level < -1 || level > 9) {
            throw host.error("ValueError", "deflate_init(): \"level\" option must be between -1 and 9");
        }
        long memory = longOption(host, options, "memory", 8);
        if (memory < 1 || memory > 9) {
            throw host.error("ValueError", "deflate_init(): \"memory\" option must be between 1 and 9");
        }
        long window = longOption(host, options, "window", 15);
        if (window < 8 || window > 15) {
            throw host.error("ValueError", "deflate_init(): \"window\" option must be between 8 and 15");
        }
        long strategy = longOption(host, options, "strategy", 0);
        if (strategy < 0 || strategy > ZlibDeflate.FIXED) {
            throw host.error("ValueError", "deflate_init(): \"strategy\" option must be one of ZLIB_FILTERED,"
                    + " ZLIB_HUFFMAN_ONLY, ZLIB_RLE, ZLIB_FIXED, or ZLIB_DEFAULT_STRATEGY");
        }
        if (!knownEncoding(encoding)) {
            throw CoreArgs.valueError(host, function, 1, "encoding",
                    "must be one of ZLIB_ENCODING_RAW, ZLIB_ENCODING_GZIP, or ZLIB_ENCODING_DEFLATE");
        }
        byte[] dict = dictionary(host, function, options);
        long windowBits = encoding < 0 ? encoding + (15 - window) : encoding - (15 - window);
        ZlibDeflate z = ZlibDeflate.init((int) level, (int) windowBits, (int) memory, (int) strategy);
        if (z == null) {
            host.warning(function + "(): Failed allocating zlib.deflate context");
            return null;
        }
        if (dict != null) {
            // a gzip stream refuses a dictionary: php-src only asserts the result
            z.setDictionary(dict);
        }
        return z;
    }

    /** deflate_add(): the output, or null with its warning. */
    public static byte[] deflateAdd(PhpHost host, String function, ZlibDeflate z, byte[] data, long flush) {
        checkFlush(host, function, flush);
        if (data.length == 0 && flush != FINISH) {
            return EMPTY;
        }
        long guess = sizeGuess(data.length);
        byte[] out = new byte[arraySize(host, Math.max(guess, 64), function + "() output")];
        z.input(data, 0, data.length);
        z.output(out, 0, out.length);
        int status;
        try {
            do {
                if (z.availOut() == 0) {
                    // adding 64 more bytes solved every issue I have seen (php-src)
                    int used = out.length;
                    out = Arrays.copyOf(out, arraySize(host, (long) used + 64, function + "() output"));
                    z.output(out, used, 64);
                }
                status = z.deflate((int) flush);
            } while (status == ZlibDeflate.OK && z.availOut() == 0);
        } finally {
            z.input(EMPTY, 0, 0);
        }
        if (status == ZlibDeflate.OK || status == ZlibDeflate.STREAM_END) {
            byte[] result = Arrays.copyOf(out, z.nextOut());
            z.output(null, 0, 0);
            if (status == ZlibDeflate.STREAM_END) {
                z.reset();
            }
            return result;
        }
        z.output(null, 0, 0);
        host.warning(function + "(): zlib error (" + zError(status) + ")");
        return null;
    }

    // ------------------------------------------------------------------ InflateContext

    /** An InflateContext's state: the stream, the dictionary not used yet, and the last inflate() status. */
    public static final class InflateState implements AutoCloseable {
        private final ZlibInflate z;
        private byte[] dictionary;
        private int status = OK;

        private InflateState(ZlibInflate z, byte[] dictionary) {
            this.z = z;
            this.dictionary = dictionary;
        }

        /** inflate_get_status(). */
        public long status() {
            return status;
        }

        /** inflate_get_read_len(): total_in. */
        public long readLength() {
            return z.totalIn();
        }

        @Override
        public void close() {
            z.close();
        }
    }

    /** inflate_init(). */
    public static InflateState inflateInit(PhpHost host, String function, long encoding, Object options) {
        long window = longOption(host, options, "window", 15);
        if (window < 8 || window > 15) {
            throw host.error("ValueError", "zlib window size (logarithm) (" + window + ") must be within 8..15");
        }
        if (!knownEncoding(encoding)) {
            throw host.error("ValueError",
                    "Encoding mode must be ZLIB_ENCODING_RAW, ZLIB_ENCODING_GZIP or ZLIB_ENCODING_DEFLATE");
        }
        byte[] dict = dictionary(host, function, options);
        if (window != 15) {
            // the JDK's inflate keeps a 32 KiB window: it would accept distances php-src's smaller window refuses
            host.unmodeled(function + "() with a \"window\" option below 15");
            throw new UnsupportedOperationException(function + "() window " + window);
        }
        ZlibInflate z = encoding == ENCODING_RAW ? ZlibInflate.raw()
                : encoding == ENCODING_GZIP ? ZlibInflate.gzip() : ZlibInflate.zlib();
        InflateState state = new InflateState(z, dict);
        if (encoding == ENCODING_RAW && dict != null && dict.length > 0) {
            // a raw stream takes its dictionary now (inflateSetDictionary can't fail there)
            z.setDictionary(dict);
            state.dictionary = null;
        }
        return state;
    }

    /** inflate_add(): the output, or null with its warning. */
    public static byte[] inflateAdd(PhpHost host, String function, InflateState state, byte[] data, long flush) {
        checkFlush(host, function, flush);
        if (flush == BLOCK) {
            // Z_BLOCK stops inflate() at each block boundary; the JDK's Inflater always goes on
            host.unmodeled(function + "() with ZLIB_BLOCK");
            throw new UnsupportedOperationException(function + "() with ZLIB_BLOCK");
        }
        ZlibInflate z = state.z;
        // lazy reset, so that total_in stays readable until the next inflate_add()
        if (state.status == STREAM_END) {
            state.status = OK;
            z.reset();
        }
        if (data.length == 0 && flush != FINISH) {
            return EMPTY;
        }
        byte[] out = new byte[Math.max(data.length, CHUNK_SIZE)];
        z.input(data, 0, data.length);
        z.output(out, 0, out.length);
        try {
            for (;;) {
                int status = z.inflate((int) flush);
                int used = out.length - z.availOut();
                state.status = status;
                switch (status) {
                    case OK:
                    case BUF_ERROR:
                        if (z.availOut() == 0 && (status == OK || flush == FINISH)) {
                            out = Arrays.copyOf(out, arraySize(host, (long) out.length + CHUNK_SIZE,
                                    function + "() output"));
                            z.output(out, used, CHUNK_SIZE);
                            break;
                        }
                        return Arrays.copyOf(out, used);
                    case STREAM_END:
                        return Arrays.copyOf(out, used);
                    case NEED_DICT:
                        if (state.dictionary == null) {
                            host.warning(function + "(): Inflating this data requires a preset dictionary, please"
                                    + " specify it in the options array of inflate_init()");
                            return null;
                        }
                        byte[] dict = state.dictionary;
                        state.dictionary = null;
                        if (z.setDictionary(dict) != OK) {
                            host.warning(function
                                    + "(): Dictionary does not match expected dictionary (incorrect adler32 hash)");
                            return null;
                        }
                        break;
                    default:
                        host.warning(function + "(): " + zError(status));
                        return null;
                }
            }
        } finally {
            z.input(EMPTY, 0, 0);
            z.output(EMPTY, 0, 0);
        }
    }
}
