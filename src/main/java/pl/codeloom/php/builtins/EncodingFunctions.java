package pl.codeloom.php.builtins;

import pl.codeloom.php.core.EncodingCore;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.Str;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.zip.CRC32;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * serialize / unserialize (see {@link Serialization}), base64, hex, base conversion, hashes and HMACs, and
 * cryptographic randomness.
 */
final class EncodingFunctions {
    private EncodingFunctions() {
    }

    static final SecureRandom RANDOM = new SecureRandom();

    static void register(Registry r) {
        r.fn("serialize", (context, a) -> Serialization.serialize(context, Args.get(a, 0)));
        r.fn("unserialize", (context, a) -> {
            TruffleString data = Args.string(context, a, 0, "unserialize", "data", false);
            Object options = Args.get(a, 1);
            if (options != null && !(options instanceof PhpArray)) {
                throw Args.typeError("unserialize", 2, "options", "array", options);
            }
            return Serialization.unserialize(context, data, (PhpArray) options);
        });
        r.fn("base64_encode", a -> Str.of(EncodingCore.base64Encode(Str.readBytes(Args.str(a, 0)))));
        r.fn("base64_decode", a -> base64Decode(Str.bytes(Args.str(a, 0)), Args.bool(a, 1, false)));
        r.fn("hex2bin", a -> hex2bin(Str.readBytes(Args.str(a, 0))));
        r.fn("base_convert", (context, a) -> {
            Args.arity(a, "base_convert", 3, 3);
            TruffleString number = Args.string(context, a, 0, "base_convert", "num", false);
            long from = Args.integer(context, a, 1, "base_convert", "from_base", "int");
            long to = Args.integer(context, a, 2, "base_convert", "to_base", "int");
            if (from < 2 || from > 36) {
                throw new PhpError("ValueError", "base_convert(): Argument #2 ($from_base) must be between 2 and 36 "
                        + "(inclusive)");
            }
            if (to < 2 || to > 36) {
                throw new PhpError("ValueError", "base_convert(): Argument #3 ($to_base) must be between 2 and 36 "
                        + "(inclusive)");
            }
            return toBase(CoreFunctions.baseToNumber(context, number, (int) from), (int) to);
        });
        r.fn("random_bytes", a -> {
            byte[] bytes = new byte[(int) Args.lng(a, 0, 0)];
            RANDOM.nextBytes(bytes);
            return Str.of(bytes);
        });
        r.fn("random_int", a -> randomInt(Args.lng(a, 0, 0), Args.lng(a, 1, 0)));
        r.fn("uniqid", a -> uniqid(Str.java(Args.str(a, 0, Str.EMPTY)), Args.bool(a, 1, false)));
        r.fn("hash", a -> hash(Str.java(Args.str(a, 0)), Str.bytes(Args.str(a, 1)), Args.bool(a, 2, false)));
        r.fn("hash_hmac", a -> hmac(Str.java(Args.str(a, 0)), Str.bytes(Args.str(a, 1)), Str.bytes(Args.str(a, 2)),
                Args.bool(a, 3, false)));
        r.fn("hash_equals", a -> EncodingCore.equal(Str.readBytes(Args.str(a, 0)), Str.readBytes(Args.str(a, 1))));
        r.fn("hash_algos", a -> PhpArray.ofStrings("md5", "sha1", "sha224", "sha256", "sha384", "sha512", "crc32b"));
        r.fn("hash_hmac_algos", a -> PhpArray.ofStrings("md5", "sha1", "sha224", "sha256", "sha384", "sha512"));
    }

    // ---- the rest ----

    /** php_base64_decode_impl (EncodingCore.base64Decode): false for a failure. */
    @TruffleBoundary
    private static Object base64Decode(byte[] in, boolean strict) {
        byte[] decoded = EncodingCore.base64Decode(in, strict);
        return decoded == null ? Boolean.FALSE : Str.of(decoded);
    }

    /** hex2bin (EncodingCore.hex2bin): false for an odd length or a non-hex byte. */
    @TruffleBoundary
    private static Object hex2bin(byte[] hex) {
        byte[] decoded = EncodingCore.hex2bin(hex);
        return decoded == null ? Boolean.FALSE : Str.of(decoded);
    }

    @TruffleBoundary
    private static TruffleString toBase(Object number, int base) {
        return Str.of(EncodingCore.toBase(TruffleCoreHost.AMBIENT, number, base));
    }

    @TruffleBoundary
    private static long randomInt(long min, long max) {
        if (min > max) {
            throw new PhpError("ValueError", "random_int(): Argument #1 ($min) must be less than or equal to "
                    + "argument #2 ($max)");
        }
        // bounded draws are uniform (RandomGenerator.nextLong(origin, bound)); max + 1 may overflow
        if (max < Long.MAX_VALUE) {
            return RANDOM.nextLong(min, max + 1);
        }
        return min == Long.MIN_VALUE ? RANDOM.nextLong() : RANDOM.nextLong(min - 1, max) + 1;
    }

    @TruffleBoundary
    private static TruffleString uniqid(String prefix, boolean moreEntropy) {
        long micros = pl.codeloom.php.runtime.WallClock.uniqidMicros();
        String id = prefix + String.format("%08x%05x", micros / 1_000_000, micros % 1_000_000);
        if (moreEntropy) {
            id += String.format(Locale.ROOT, ".%08d", RANDOM.nextInt(100_000_000));
        }
        return Str.of(id);
    }

    @TruffleBoundary
    private static TruffleString hash(String algo, byte[] data, boolean binary) {
        return Str.of(EncodingCore.hash(TruffleCoreHost.AMBIENT, algo, data, binary));
    }

    /** md5(), sha1() and hash(): the digest under its Java name, raw or as lowercase hex. */
    @TruffleBoundary
    static TruffleString digest(String javaAlgorithm, byte[] data, boolean binary) {
        return Str.of(EncodingCore.digest(javaAlgorithm, data, binary));
    }

    @TruffleBoundary
    private static Object hmac(String algo, byte[] data, byte[] key, boolean binary) {
        return Str.of(EncodingCore.hmac(TruffleCoreHost.AMBIENT, algo, data, key, binary));
    }

}
