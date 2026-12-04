package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * ext/hash streaming and the one-shot helpers both backends share. A {@link Context} keeps the bytes fed so far
 * and hashes them when finished: {@code hash_copy} and {@code clone} duplicate that buffer, so the two streams
 * diverge, and freeing the object drops it (nothing native is held). HMAC contexts refuse serialization the way
 * PHP 8.5 does; the others round-trip through {@code __serialize} as the bytes still to be hashed.
 */
public final class HashCore {
    /** PHP's {@code HASH_HMAC}. */
    public static final int HASH_HMAC = 1;

    private static final byte[] EMPTY = {};

    private HashCore() {
    }

    /** One row of PHP's {@code hash_algos()} / {@code hash_hmac_algos()} that this runtime implements. */
    enum Algo {
        MD5("md5", "MD5", "HmacMD5", 16, true),
        SHA1("sha1", "SHA-1", "HmacSHA1", 20, true),
        SHA224("sha224", "SHA-224", "HmacSHA224", 28, true),
        SHA256("sha256", "SHA-256", "HmacSHA256", 32, true),
        SHA384("sha384", "SHA-384", "HmacSHA384", 48, true),
        SHA512_224("sha512/224", "SHA-512/224", "HmacSHA512/224", 28, true),
        SHA512_256("sha512/256", "SHA-512/256", "HmacSHA512/256", 32, true),
        SHA512("sha512", "SHA-512", "HmacSHA512", 64, true),
        SHA3_224("sha3-224", "SHA3-224", "HmacSHA3-224", 28, true),
        SHA3_256("sha3-256", "SHA3-256", "HmacSHA3-256", 32, true),
        SHA3_384("sha3-384", "SHA3-384", "HmacSHA3-384", 48, true),
        SHA3_512("sha3-512", "SHA3-512", "HmacSHA3-512", 64, true),
        ADLER32("adler32", 4, false),
        CRC32("crc32", 4, false),
        CRC32B("crc32b", 4, false),
        CRC32C("crc32c", 4, false),
        FNV132("fnv132", 4, false),
        FNV1A32("fnv1a32", 4, false),
        FNV164("fnv164", 8, false),
        FNV1A64("fnv1a64", 8, false),
        XXH32("xxh32", 4, false),
        XXH64("xxh64", 8, false),
        XXH3("xxh3", 8, false),
        XXH128("xxh128", 16, false);

        final String name;
        final String jca;
        final String mac;
        final int length;
        final boolean crypto;

        Algo(String name, String jca, String mac, int length, boolean crypto) {
            this.name = name;
            this.jca = jca;
            this.mac = mac;
            this.length = length;
            this.crypto = crypto;
        }

        Algo(String name, int length, boolean crypto) {
            this(name, null, null, length, crypto);
        }
    }

    static Algo find(String algo) {
        String lower = Ascii.lower(algo);
        for (Algo candidate : Algo.values()) {
            if (candidate.name.equals(lower)) {
                return candidate;
            }
        }
        return null;
    }

    /** {@code hash_algos()} or {@code hash_hmac_algos()}, in PHP 8.5's order for the algorithms implemented here. */
    public static String[] names(boolean hmac) {
        int count = 0;
        for (Algo algo : Algo.values()) {
            if (!hmac || algo.crypto) {
                count++;
            }
        }
        String[] names = new String[count];
        int at = 0;
        for (Algo algo : Algo.values()) {
            if (!hmac || algo.crypto) {
                names[at++] = algo.name;
            }
        }
        return names;
    }

    /** {@code hash()} / {@code hash_file()}: a known algorithm, options only read for an xxHash seed. */
    public static byte[] hash(PhpHost host, String function, String algo, byte[] data, boolean binary, Object options) {
        Algo found = require(host, function, algo, false);
        long seed = seed(host, function, found, options);
        return present(raw(found, data, data.length, false, null, seed), binary);
    }

    /** {@code hash_hmac()} / {@code hash_hmac_file()}. An empty key is legal here (zero-padded by HMAC). */
    public static byte[] hmac(PhpHost host, String function, String algo, byte[] data, byte[] key, boolean binary) {
        Algo found = require(host, function, algo, true);
        return present(raw(found, data, data.length, true, key, 0), binary);
    }

    /**
     * {@code hash_init}. Unknown flag bits are ignored; bit 0 is {@code HASH_HMAC}. An HMAC key must be non-empty,
     * and a non-cryptographic algorithm cannot take one (PHP 8.5's two distinct messages).
     */
    public static Context init(PhpHost host, String algo, long flags, byte[] key, Object options) {
        boolean hmac = (flags & HASH_HMAC) != 0;
        Algo found = find(algo);
        if (found == null) {
            throw invalid(host, "hash_init", false);
        }
        if (hmac && !found.crypto) {
            throw host.error("ValueError", "hash_init(): Argument #1 ($algo) must be a cryptographic hashing "
                    + "algorithm if HMAC is requested");
        }
        if (hmac && (key == null || key.length == 0)) {
            throw host.error("ValueError", "hash_init(): Argument #3 ($key) must not be empty when HMAC is requested");
        }
        long seed = seed(host, "hash_init", found, options);
        return new Context(found, hmac, hmac ? key : null, seed);
    }

    /** The context object, finalized or not. Not a {@code HashContext}: PHP's type error. */
    public static Context context(PhpHost host, Object value, String function) {
        if (host.internal(value) instanceof Context context) {
            return context;
        }
        throw CoreArgs.typeError(host, function, 1, "context", "HashContext", value);
    }

    /** A context {@code hash_final} already consumed. */
    public static void requireOpen(PhpHost host, String function, Context context) {
        if (context.finalized || context.closed) {
            throw host.error("TypeError", function + "(): Argument #1 ($context) must be a valid, non-finalized "
                    + "HashContext");
        }
    }

    /** {@code hash_pbkdf2}. {@code length} counts hex characters unless {@code binary}. */
    public static byte[] pbkdf2(PhpHost host, String algo, byte[] password, byte[] salt, long iterations, long length,
                                 boolean binary) {
        Algo found = require(host, "hash_pbkdf2", algo, true);
        if (iterations <= 0) {
            throw CoreArgs.valueError(host, "hash_pbkdf2", 4, "iterations", "must be greater than 0");
        }
        if (length < 0) {
            throw CoreArgs.valueError(host, "hash_pbkdf2", 5, "length", "must be greater than or equal to 0");
        }
        int outLen = length == 0 ? (binary ? found.length : found.length * 2) : (int) Math.min(length, Integer.MAX_VALUE);
        int rawLen = binary ? outLen : (outLen + 1) / 2;
        byte[] raw = pbkdf2Raw(found, password, salt, iterations, rawLen);
        if (binary) {
            return raw;
        }
        byte[] hex = HexFormat.of().formatHex(raw).getBytes(StandardCharsets.US_ASCII);
        return hex.length == outLen ? hex : Arrays.copyOf(hex, outLen);
    }

    /** {@code hash_hkdf} (RFC 5869). The result is raw. An empty salt is HashLen zero bytes. */
    public static byte[] hkdf(PhpHost host, String algo, byte[] key, long length, byte[] info, byte[] salt) {
        Algo found = require(host, "hash_hkdf", algo, true);
        if (key.length == 0) {
            throw CoreArgs.valueError(host, "hash_hkdf", 2, "key", "must not be empty");
        }
        if (length < 0) {
            throw CoreArgs.valueError(host, "hash_hkdf", 3, "length", "must be greater than or equal to 0");
        }
        long limit = 255L * found.length;
        if (length > limit) {
            throw CoreArgs.valueError(host, "hash_hkdf", 3, "length", "must be less than or equal to " + limit);
        }
        int out = length == 0 ? found.length : (int) length;
        byte[] saltBytes = salt.length == 0 ? new byte[found.length] : salt;
        byte[] prk = mac(found, saltBytes, key);
        byte[] okm = new byte[out];
        byte[] previous = EMPTY;
        int filled = 0;
        for (int block = 1; filled < out; block++) {
            previous = mac(found, prk, concat(concat(previous, info), new byte[] {(byte) block}));
            int n = Math.min(previous.length, out - filled);
            System.arraycopy(previous, 0, okm, filled, n);
            filled += n;
        }
        return okm;
    }

    /**
     * {@code hash_file}: the algorithm is checked before the file is opened, so an unknown name is a ValueError
     * rather than a missing-file warning. Null when the file cannot be opened.
     */
    public static byte[] hashFile(PhpHost host, String algo, byte[] filename, boolean binary, Object options) {
        Algo found = require(host, "hash_file", algo, false);
        long hashedSeed = seed(host, "hash_file", found, options);
        byte[] bytes = readFile(host, "hash_file", filename);
        return bytes == null ? null : present(raw(found, bytes, bytes.length, false, null, hashedSeed), binary);
    }

    /** {@code hash_hmac_file}, with the same check-then-open order as {@link #hashFile}. */
    public static byte[] hmacFile(PhpHost host, String algo, byte[] filename, byte[] key, boolean binary) {
        Algo found = require(host, "hash_hmac_file", algo, true);
        byte[] bytes = readFile(host, "hash_hmac_file", filename);
        return bytes == null ? null : present(raw(found, bytes, bytes.length, true, key, 0), binary);
    }

    /** The file's bytes, or null when it cannot be opened (the open already warned). */
    public static byte[] readFile(PhpHost host, String function, byte[] filename) {
        String name = FileCore.path(host, filename, function, 1, "filename");
        PhpStream stream = StreamCore.open(host, function, name, "rb");
        if (stream == null) {
            return null;
        }
        try {
            byte[] bytes = stream.readAll(-1);
            StreamCore.reported(host, function, stream);
            return bytes;
        } finally {
            StreamCore.close(host, stream);
        }
    }

    /** {@code hash_update_stream}: bytes actually read (a negative length reads the rest of the stream). */
    public static int updateStream(PhpHost host, Context context, Object streamValue, long length) {
        PhpResource resource = StreamCore.resource(host, streamValue, "hash_update_stream", 2, "stream", true);
        if (!(resource.getHandle() instanceof PhpStream stream)) {
            throw host.error("TypeError", "hash_update_stream(): Argument #2 ($stream) must be an open stream resource");
        }
        requireOpen(host, "hash_update_stream", context);
        if (length == 0) {
            return 0;
        }
        byte[] got = stream.readAll(length < 0 ? -1 : length);
        context.update(got);
        return got.length;
    }

    /** A passed {@code hash_update_file} stream context: typed like PHP, unused for a plain path. */
    public static void acceptContext(PhpHost host, Object streamContext) {
        StreamContextCore.fromArgument(host, streamContext, "hash_update_file", 3, "stream_context", false);
    }

    /** {@code hash_update_file} once the context is known to be open. */
    public static boolean updateFile(PhpHost host, Context context, byte[] filename) {
        byte[] bytes = readFile(host, "hash_update_file", filename);
        if (bytes == null) {
            return false;
        }
        context.update(bytes);
        return true;
    }

    private static Algo require(PhpHost host, String function, String algo, boolean crypto) {
        Algo found = find(algo);
        if (found == null || crypto && !found.crypto) {
            throw invalid(host, function, crypto);
        }
        return found;
    }

    private static RuntimeException invalid(PhpHost host, String function, boolean crypto) {
        String what = crypto ? "a valid cryptographic hashing algorithm" : "a valid hashing algorithm";
        return CoreArgs.valueError(host, function, 1, "algo", "must be " + what);
    }

    /**
     * An xxHash {@code seed} option. Anything other than an int is PHP 8.5's deprecation and seed 0; every other
     * option is ignored, as ext/hash ignores keys the algorithm does not read.
     */
    private static long seed(PhpHost host, String function, Algo algo, Object options) {
        if (options != null && !host.isArray(options)) {
            throw CoreArgs.typeError(host, function, 4, "options", "array", options);
        }
        if (options == null || !algo.name.startsWith("xxh")) {
            return 0;
        }
        Object value = host.get(options, host.string("seed".getBytes(StandardCharsets.US_ASCII)));
        if (value == PhpHost.MISSING) {
            return 0;
        }
        if (!(value instanceof Long)) {
            host.deprecated(function + "(): Passing a seed of a type other than int is deprecated because it is the "
                    + "same as setting the seed to 0");
            return 0;
        }
        return (Long) value;
    }

    static byte[] raw(Algo algo, byte[] data, int length, boolean hmac, byte[] key, long seed) {
        if (hmac) {
            return mac(algo, key, data, length);
        }
        if (algo.jca != null) {
            return digest(algo.jca, data, length);
        }
        return switch (algo) {
            case CRC32 -> HashChecksums.crc32(data, length);
            case CRC32B -> HashChecksums.crc32b(data, length);
            case CRC32C -> HashChecksums.crc32c(data, length);
            case ADLER32 -> HashChecksums.adler32(data, length);
            case FNV132 -> HashChecksums.fnv32(data, length, false);
            case FNV1A32 -> HashChecksums.fnv32(data, length, true);
            case FNV164 -> HashChecksums.fnv64(data, length, false);
            case FNV1A64 -> HashChecksums.fnv64(data, length, true);
            case XXH32 -> HashXxh.xxh32(data, length, seed);
            case XXH64 -> HashXxh.xxh64(data, length, seed);
            case XXH3 -> HashXxh.xxh3(data, length, seed);
            case XXH128 -> HashXxh.xxh128(data, length, seed);
            default -> throw new IllegalStateException(algo.name);
        };
    }

    private static byte[] digest(String algorithm, byte[] data, int length) {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            digest.update(data, 0, length);
            return digest.digest();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm, e);
        }
    }

    private static byte[] mac(Algo algo, byte[] key, byte[] data) {
        return mac(algo, key, data, data.length);
    }

    private static byte[] mac(Algo algo, byte[] key, byte[] data, int length) {
        try {
            Mac mac = Mac.getInstance(algo.mac);
            // HMAC zero-pads a short key; a single zero byte is the same pad as an empty key
            mac.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, algo.mac));
            mac.update(data, 0, length);
            return mac.doFinal();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(algo.name, e);
        }
    }

    private static byte[] pbkdf2Raw(Algo algo, byte[] password, byte[] salt, long iterations, int rawLen) {
        byte[] out = new byte[rawLen];
        byte[] block = Arrays.copyOf(salt, salt.length + 4);
        int filled = 0;
        int index = 1;
        while (filled < rawLen) {
            block[salt.length] = (byte) (index >>> 24);
            block[salt.length + 1] = (byte) (index >>> 16);
            block[salt.length + 2] = (byte) (index >>> 8);
            block[salt.length + 3] = (byte) index;
            byte[] u = mac(algo, password, block);
            byte[] t = u.clone();
            for (long round = 1; round < iterations; round++) {
                u = mac(algo, password, u);
                for (int i = 0; i < t.length; i++) {
                    t[i] ^= u[i];
                }
            }
            int n = Math.min(t.length, rawLen - filled);
            System.arraycopy(t, 0, out, filled, n);
            filled += n;
            index++;
        }
        return out;
    }

    private static byte[] present(byte[] raw, boolean binary) {
        return binary ? raw : HexFormat.of().formatHex(raw).getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] concat(byte[] left, byte[] right) {
        byte[] out = Arrays.copyOf(left, left.length + right.length);
        System.arraycopy(right, 0, out, left.length, right.length);
        return out;
    }

    /**
     * One {@code HashContext}. The buffered input is the cloneable state; {@code hash_final} drops it and later
     * updates, copies and (for a plain context) serialization fail.
     */
    public static final class Context implements AutoCloseable {
        private Algo algo;
        private boolean hmac;
        private byte[] key;
        private long seed;
        private byte[] data = EMPTY;
        private int length;
        private boolean finalized;
        private boolean closed;

        Context(Algo algo, boolean hmac, byte[] key, long seed) {
            this.algo = algo;
            this.hmac = hmac;
            this.key = key;
            this.seed = seed;
        }

        /** A blank context {@code unserialize} fills before {@code __unserialize} runs. */
        public static Context blank() {
            Context context = new Context(Algo.MD5, false, null, 0);
            context.finalized = true;
            return context;
        }

        public String algoName() {
            return algo.name;
        }

        public boolean hmac() {
            return hmac;
        }

        public boolean finalized() {
            return finalized || closed;
        }

        public void update(byte[] more) {
            if (more.length == 0) {
                return;
            }
            int need = length + more.length;
            if (need < 0) {
                throw new IllegalStateException("hash input too large");
            }
            if (need > data.length) {
                int cap = data.length == 0 ? Math.max(more.length, 64) : data.length;
                while (cap < need) {
                    cap = cap > Integer.MAX_VALUE / 2 ? need : cap * 2;
                }
                data = Arrays.copyOf(data, cap);
            }
            System.arraycopy(more, 0, data, length, more.length);
            length += more.length;
        }

        public byte[] finish(boolean binary) {
            byte[] raw = HashCore.raw(algo, data, length, hmac, key, seed);
            finalized = true;
            data = EMPTY;
            length = 0;
            key = null;
            return present(raw, binary);
        }

        /** An independent stream at this same point. The caller has already rejected a finalized context. */
        public Context copy() {
            Context copy = new Context(algo, hmac, key == null ? null : key.clone(), seed);
            copy.data = Arrays.copyOf(data, length);
            copy.length = length;
            return copy;
        }

        /** Bytes still waiting to be hashed (a non-HMAC context's serializable state). */
        public byte[] pending() {
            return Arrays.copyOf(data, length);
        }

        public long seed() {
            return seed;
        }

        /** Restores a context {@code __unserialize} rebuilt. Unknown names return false. */
        public boolean restore(String name, byte[] pending, long seed) {
            Algo found = find(name);
            if (found == null) {
                return false;
            }
            this.algo = found;
            this.hmac = false;
            this.key = null;
            this.seed = seed;
            this.data = pending.clone();
            this.length = pending.length;
            this.finalized = false;
            this.closed = false;
            return true;
        }

        @Override
        public void close() {
            closed = true;
            data = EMPTY;
            length = 0;
            key = null;
        }
    }
}
