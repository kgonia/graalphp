package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.zip.CRC32;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * ext/standard's base64.c, the hex conversions and ext/hash's digests, shared by both backends (Truffle's
 * EncodingFunctions and CoreFunctions, B1's B1StringBuiltins).
 */
public final class EncodingCore {
    private EncodingCore() {
    }

    /** base64_encode. */
    public static byte[] base64Encode(byte[] data) {
        return Base64.getEncoder().encode(data);
    }

    /** base64.c's base64_reverse_table: a byte's 6-bit value, -1 for whitespace, -2 for anything else. */
    private static final byte[] BASE64_REVERSE = new byte[256];

    static {
        Arrays.fill(BASE64_REVERSE, (byte) -2);
        BASE64_REVERSE['\t'] = -1;
        BASE64_REVERSE['\n'] = -1;
        BASE64_REVERSE['\r'] = -1;
        BASE64_REVERSE[' '] = -1;
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i = 0; i < alphabet.length(); i++) {
            BASE64_REVERSE[alphabet.charAt(i)] = (byte) i;
        }
    }

    /**
     * php_base64_decode_impl: '=' is counted wherever it is; other bytes outside the alphabet are skipped, or in
     * strict mode whitespace is skipped and anything else, or data after padding, fails, as do a lone last
     * character and wrong padding. Null for a failure (base64_decode's false).
     */
    public static byte[] base64Decode(byte[] in, boolean strict) {
        byte[] out = new byte[in.length / 4 * 3 + 3];
        int i = 0;
        int padding = 0;
        int j = 0;
        for (byte b : in) {
            if (b == '=') {
                padding++;
                continue;
            }
            int ch = BASE64_REVERSE[b & 0xFF];
            if (!strict) {
                if (ch < 0) {
                    continue;
                }
            } else {
                if (ch == -1) {
                    continue;
                }
                if (ch == -2 || padding != 0) {
                    return null;
                }
            }
            switch (i % 4) {
                case 0 -> out[j] = (byte) (ch << 2);
                case 1 -> {
                    out[j++] |= (byte) (ch >> 4);
                    out[j] = (byte) ((ch & 0x0F) << 4);
                }
                case 2 -> {
                    out[j++] |= (byte) (ch >> 2);
                    out[j] = (byte) ((ch & 0x03) << 6);
                }
                default -> out[j++] |= (byte) ch;
            }
            i++;
        }
        if (strict && i % 4 == 1) {
            // truncated: one character in the last group
            return null;
        }
        if (strict && padding != 0 && (padding > 2 || (i + padding) % 4 != 0)) {
            return null;
        }
        return Arrays.copyOf(out, j);
    }

    /** bin2hex. */
    public static byte[] bin2hex(byte[] data) {
        return HexFormat.of().formatHex(data).getBytes(StandardCharsets.US_ASCII);
    }

    /** hex2bin: null for an odd length or a byte outside [0-9A-Fa-f] (HexFormat rejects exactly those). */
    public static byte[] hex2bin(byte[] hex) {
        try {
            return HexFormat.of().parseHex(new String(hex, StandardCharsets.ISO_8859_1));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** _php_math_zvaltobase: an int's unsigned digits, a float's (floored) by repeated division. */
    public static byte[] toBase(PhpHost host, Object number, int base) {
        if (number instanceof Long l) {
            return Long.toUnsignedString(l, base).getBytes(StandardCharsets.US_ASCII);
        }
        double value = Math.floor((Double) number);
        if (Double.isInfinite(value)) {
            throw host.error("ValueError", "An infinite value cannot be converted to base " + base);
        }
        StringBuilder digits = new StringBuilder();
        do {
            digits.append(Character.forDigit((int) (value % base), base));
            value /= base;
        } while (digits.length() < 1079 && Math.abs(value) >= 1);
        return digits.reverse().toString().getBytes(StandardCharsets.US_ASCII);
    }

    /** crc32's unsigned checksum. */
    public static long crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    /** The Java name of a hash algorithm hash() and hash_hmac() take, or null. */
    public static String javaAlgorithm(String algo) {
        return switch (Ascii.lower(algo)) {
            case "md5" -> "MD5";
            case "sha1" -> "SHA-1";
            case "sha224" -> "SHA-224";
            case "sha256" -> "SHA-256";
            case "sha384" -> "SHA-384";
            case "sha512" -> "SHA-512";
            default -> null;
        };
    }

    /** hash(). */
    public static byte[] hash(PhpHost host, String algo, byte[] data, boolean binary) {
        if (algo.equalsIgnoreCase("crc32b")) {
            CRC32 crc = new CRC32();
            crc.update(data);
            // the checksum's four bytes, most significant first: the hex form is "%08x" of the value
            int value = (int) crc.getValue();
            return digestResult(new byte[] {(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8),
                (byte) value}, binary);
        }
        String name = javaAlgorithm(algo);
        if (name == null) {
            throw host.error("ValueError", "hash(): Argument #1 ($algo) must be a valid hashing algorithm");
        }
        return digest(name, data, binary);
    }

    /** md5(), sha1() and hash(): the digest under its Java name, raw or as lowercase hex. */
    public static byte[] digest(String javaAlgorithm, byte[] data, boolean binary) {
        try {
            return digestResult(MessageDigest.getInstance(javaAlgorithm).digest(data), binary);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("hash(): " + e.getMessage(), e);
        }
    }

    /** hash_hmac(). */
    public static byte[] hmac(PhpHost host, String algo, byte[] data, byte[] key, boolean binary) {
        String name = javaAlgorithm(algo);
        if (name == null) {
            throw host.error("ValueError", "hash_hmac(): Argument #1 ($algo) must be a valid cryptographic hashing "
                    + "algorithm");
        }
        try {
            String macName = "Hmac" + name.replace("-", "");
            Mac mac = Mac.getInstance(macName);
            // HMAC pads the key with zero bytes, so an empty key (which SecretKeySpec can't hold) is one zero byte
            mac.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, macName));
            return digestResult(mac.doFinal(data), binary);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("hash_hmac(): " + e.getMessage(), e);
        }
    }

    /** hash_equals's timing-safe comparison. */
    public static boolean equal(byte[] known, byte[] user) {
        return MessageDigest.isEqual(known, user);
    }

    private static byte[] digestResult(byte[] digest, boolean binary) {
        return binary ? digest : HexFormat.of().formatHex(digest).getBytes(StandardCharsets.US_ASCII);
    }
}
