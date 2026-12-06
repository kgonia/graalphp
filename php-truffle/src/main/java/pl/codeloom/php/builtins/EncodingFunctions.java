package pl.codeloom.php.builtins;

import pl.codeloom.php.core.EncodingCore;
import pl.codeloom.php.core.RandomCore;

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
        // ext/random's CSPRNG functions and uniqid(): the shared core's RandomCore
        r.fn("random_bytes", (context, a) -> {
            Args.arity(a, "random_bytes", 1, 1);
            return Str.of(RandomCore.randomBytes(TruffleCoreHost.of(context),
                    Args.integer(context, a, 0, "random_bytes", "length", "int")));
        });
        r.fn("random_int", (context, a) -> {
            Args.arity(a, "random_int", 2, 2);
            long min = Args.integer(context, a, 0, "random_int", "min", "int");
            long max = Args.integer(context, a, 1, "random_int", "max", "int");
            return RandomCore.randomInt(TruffleCoreHost.of(context), min, max);
        });
        r.fn("uniqid", (context, a) -> {
            Args.arity(a, "uniqid", 0, 2);
            byte[] prefix = Args.has(a, 0) ? Str.bytes(Args.string(context, a, 0, "uniqid", "prefix", false))
                    : new byte[0];
            boolean entropy = Args.has(a, 1) && Args.bool(context, a, 1, "uniqid", "more_entropy");
            return Str.of(RandomCore.uniqid(TruffleCoreHost.of(context), prefix, entropy));
        });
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
