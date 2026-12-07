package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ext/openssl's digests: php_openssl_get_evp_md_by_name (OBJ_NAME_get's legacy names, then EVP_MD_fetch's provider
 * names, both case-insensitive, the name cut at its first NUL as C sees it), openssl_digest(), the OPENSSL_ALGO_*
 * numbers openssl_sign() and openssl_verify() take, and the list openssl_get_md_methods() gives.
 */
public final class OpenSslDigests {
    /** What PHP can do with a digest on the reference image, and how this runtime computes it. */
    enum Kind {
        /** A JCA MessageDigest computes it. */
        JAVA,
        /** MD5 then SHA-1, concatenated (36 bytes). */
        MD5_SHA1,
        /** EVP_md_null: an empty digest. */
        NULL,
        /** SHAKE: EVP_DigestFinal fails without an output length (no error queued). */
        XOF,
        /** Found by its legacy name, but only the legacy provider (not loaded) implements it. */
        LEGACY,
        /** OpenSSL computes it and the JCA cannot (RIPEMD-160, SM3, BLAKE2, Keccak, SHA-256/192). */
        FOREIGN,
        /** KMAC's Keccak: what OpenSSL does with it is not modelled. */
        KMAC
    }

    /** A digest algorithm OpenSSL knows. */
    enum Md {
        MD5(Kind.JAVA, "MD5", "1.2.840.113549.2.5"),
        SHA1(Kind.JAVA, "SHA-1", "1.3.14.3.2.26"),
        SHA224(Kind.JAVA, "SHA-224", "2.16.840.1.101.3.4.2.4"),
        SHA256(Kind.JAVA, "SHA-256", "2.16.840.1.101.3.4.2.1"),
        SHA384(Kind.JAVA, "SHA-384", "2.16.840.1.101.3.4.2.2"),
        SHA512(Kind.JAVA, "SHA-512", "2.16.840.1.101.3.4.2.3"),
        SHA512_224(Kind.JAVA, "SHA-512/224", "2.16.840.1.101.3.4.2.5"),
        SHA512_256(Kind.JAVA, "SHA-512/256", "2.16.840.1.101.3.4.2.6"),
        SHA3_224(Kind.JAVA, "SHA3-224", "2.16.840.1.101.3.4.2.7"),
        SHA3_256(Kind.JAVA, "SHA3-256", "2.16.840.1.101.3.4.2.8"),
        SHA3_384(Kind.JAVA, "SHA3-384", "2.16.840.1.101.3.4.2.9"),
        SHA3_512(Kind.JAVA, "SHA3-512", "2.16.840.1.101.3.4.2.10"),
        MD5_SHA1(Kind.MD5_SHA1, null, null),
        NULL(Kind.NULL, null, null),
        SHAKE128(Kind.XOF, null, null),
        SHAKE256(Kind.XOF, null, null),
        MD4(Kind.LEGACY, null, null),
        WHIRLPOOL(Kind.LEGACY, null, null),
        RIPEMD160(Kind.FOREIGN, null, null),
        SM3(Kind.FOREIGN, null, null),
        BLAKE2B512(Kind.FOREIGN, null, null),
        BLAKE2S256(Kind.FOREIGN, null, null),
        KECCAK_224(Kind.FOREIGN, null, null),
        KECCAK_256(Kind.FOREIGN, null, null),
        KECCAK_384(Kind.FOREIGN, null, null),
        KECCAK_512(Kind.FOREIGN, null, null),
        SHA256_192(Kind.FOREIGN, null, null),
        KECCAK_KMAC128(Kind.KMAC, null, null),
        KECCAK_KMAC256(Kind.KMAC, null, null);

        final Kind kind;
        final String jca;
        final String oid;

        Md(Kind kind, String jca, String oid) {
            this.kind = kind;
            this.jca = jca;
            this.oid = oid;
        }

        /** The algorithm's name as OpenSSL spells it (for messages). */
        String display() {
            return Ascii.lower(name().replace('_', '-'));
        }

        /** The digest of data; only for JAVA, MD5_SHA1 and NULL. */
        byte[] digest(byte[] data) {
            return switch (kind) {
                case JAVA -> jca(jca, data);
                case MD5_SHA1 -> OpenSslDer.concat(jca("MD5", data), jca("SHA-1", data));
                case NULL -> new byte[0];
                default -> throw new IllegalStateException(name());
            };
        }

        /** RSA PKCS#1 v1.5's DigestInfo of a digest (MD5-SHA1's is the bare 36 bytes, as TLS signs it). */
        byte[] digestInfo(byte[] digest) {
            if (kind == Kind.MD5_SHA1) {
                return digest;
            }
            return OpenSslDer.seq(OpenSslDer.seq(OpenSslDer.oid(oid), OpenSslDer.nul()), OpenSslDer.octets(digest));
        }
    }

    private static final Map<String, Md> BY_NAME = names();
    private static final List<String> METHODS = List.of(OpenSslTables.MD_METHODS.split(","));
    private static final List<String> METHODS_ALL = List.of(OpenSslTables.MD_METHODS_ALL.split(","));
    /** php_openssl_digest_names: OPENSSL_ALGO_* to the name looked up (MD2 is compiled out, 5 is unused). */
    private static final Map<Long, Md> BY_ALGO = Map.of(1L, Md.SHA1, 2L, Md.MD5, 3L, Md.MD4, 6L, Md.SHA224,
            7L, Md.SHA256, 8L, Md.SHA384, 9L, Md.SHA512, 10L, Md.RIPEMD160);

    private OpenSslDigests() {
    }

    private static Map<String, Md> names() {
        Map<String, Md> map = new HashMap<>();
        for (String row : OpenSslTables.MD_NAMES.split(";")) {
            int space = row.indexOf(' ');
            String algorithm = row.substring(space + 1).replace('-', '_');
            map.put(row.substring(0, space), Md.valueOf(algorithm));
        }
        return Map.copyOf(map);
    }

    /** php_openssl_get_evp_md_by_name: null when neither lookup knows the name (EVP_MD_fetch queued its error). */
    static Md byName(byte[] name, OpenSslErrors errors) {
        Md md = BY_NAME.get(Ascii.lower(cString(name)));
        if (md == null) {
            errors.push(OpenSslErrors.EVP_UNSUPPORTED);
        }
        return md;
    }

    /** php_openssl_get_evp_md_from_algo: null for a number with no digest (nothing is queued). */
    static Md byAlgo(long algo) {
        return BY_ALGO.get(algo);
    }

    /** The bytes C sees of a PHP string: up to the first NUL. */
    static String cString(byte[] bytes) {
        int length = 0;
        while (length < bytes.length && bytes[length] != 0) {
            length++;
        }
        return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
    }

    /** openssl_get_md_methods(). */
    public static Object methods(PhpHost host, boolean aliases) {
        List<String> names = aliases ? METHODS_ALL : METHODS;
        Object list = host.newArray(names.size());
        for (String name : names) {
            host.appendOwned(list, host.string(name.getBytes(StandardCharsets.US_ASCII)));
        }
        return list;
    }

    /** openssl_digest(): the digest (raw or lower-case hex), or null for false. */
    public static byte[] digest(PhpHost host, OpenSslErrors errors, byte[] data, byte[] method, boolean binary) {
        Md md = byName(method, errors);
        if (md == null) {
            host.warning("openssl_digest(): Unknown digest algorithm");
            return null;
        }
        switch (md.kind) {
            case XOF:
                // EVP_DigestFinal fails without an error: php_openssl_store_errors still runs
                errors.store();
                return null;
            case LEGACY:
                errors.push(OpenSslErrors.EVP_UNSUPPORTED);
                errors.pushStored(OpenSslErrors.EVP_INITIALIZATION_ERROR);
                return null;
            case FOREIGN, KMAC:
                throw OpenSslCiphers.unsupported(host, "openssl_digest() with digest " + md.display());
            default:
                break;
        }
        byte[] raw = md.digest(data);
        return binary ? raw : EncodingCore.bin2hex(raw);
    }

    private static byte[] jca(String algorithm, byte[] data) {
        try {
            return MessageDigest.getInstance(algorithm).digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm, e);
        }
    }
}
