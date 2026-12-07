package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ext/openssl's symmetric ciphers: php_openssl_encrypt / php_openssl_decrypt (openssl_backend_common.c) over the
 * cipher table of the reference image ({@link OpenSslTables#CIPHERS}). A name is looked up as
 * php_openssl_get_evp_cipher_by_name does (OBJ_NAME_get, then EVP_CIPHER_fetch; both case-insensitive). The
 * algorithms the JCA computes exactly run here: AES in ECB, CBC, CTR, CFB, CFB8, OFB and GCM, two- and three-key
 * triple DES in ECB, CBC, CFB, CFB8 and OFB, ChaCha20 (computed here, with OpenSSL's counter carry),
 * ChaCha20-Poly1305 and the null cipher. A legacy-only cipher fails as OpenSSL fails it (its fetch is unsupported);
 * any other listed cipher stops the request.
 */
public final class OpenSslCiphers {
    /** OPENSSL_RAW_DATA, OPENSSL_ZERO_PADDING, OPENSSL_DONT_ZERO_PAD_KEY. */
    public static final long RAW_DATA = 1, ZERO_PADDING = 2, DONT_ZERO_PAD_KEY = 4;

    /** How a cipher runs here. */
    enum Mode { ECB, CBC, CTR, CFB, CFB8, OFB, GCM, CHACHA20, CHACHA20_POLY1305, NULL, LEGACY, UNSUPPORTED }

    /** One cipher name: its EVP_CIPHER's lengths and how it runs. */
    record Spec(String name, String canonical, int ivLength, int keyLength, Mode mode, String jca, int blockSize) {
        boolean aead() {
            return mode == Mode.GCM || mode == Mode.CHACHA20_POLY1305;
        }
    }

    /** openssl_encrypt()'s result: the output, and the tag to assign (assignTag: null assigns PHP null). */
    public record Encrypted(byte[] output, boolean assignTag, byte[] tag) {
    }

    private static final Map<String, Spec> BY_NAME;
    private static final List<String> METHODS;
    private static final List<String> METHODS_ALL;

    static {
        Map<String, Spec> byName = new HashMap<>();
        List<String> methods = new ArrayList<>();
        List<String> all = new ArrayList<>();
        load(byName, methods, all);
        BY_NAME = Map.copyOf(byName);
        METHODS = List.copyOf(methods);
        METHODS_ALL = List.copyOf(all);
    }

    private OpenSslCiphers() {
    }

    private static void load(Map<String, Spec> byName, List<String> methods, List<String> all) {
        for (String row : OpenSslTables.CIPHERS.split(";")) {
            String[] f = row.split(" ");
            String canonical = f[3].equals("=") ? f[0] : f[3];
            boolean legacy = canonical.equals("!");
            byName.put(f[0], spec(f[0], legacy ? f[0] : canonical, Integer.parseInt(f[1]), Integer.parseInt(f[2]),
                    legacy));
            if (!legacy) {
                all.add(f[0]);
                if (canonical.equals(f[0])) {
                    methods.add(f[0]);
                }
            }
        }
    }

    private static Spec spec(String name, String canonical, int iv, int key, boolean legacy) {
        if (legacy) {
            return new Spec(name, canonical, iv, key, Mode.LEGACY, null, 1);
        }
        String jca = null;
        String rest = null;
        if (canonical.matches("aes-(128|192|256)-[a-z0-9]+")) {
            jca = "AES";
            rest = canonical.substring(8);
        } else if (canonical.startsWith("des-ede3-")) {
            jca = "DESede";
            rest = canonical.substring(9);
        } else if (canonical.startsWith("des-ede-")) {
            jca = "DESede";
            rest = canonical.substring(8);
        }
        Mode mode = Mode.UNSUPPORTED;
        if (jca != null) {
            mode = switch (rest) {
                case "ecb" -> Mode.ECB;
                case "cbc" -> Mode.CBC;
                case "ctr" -> jca.equals("AES") ? Mode.CTR : Mode.UNSUPPORTED;
                case "cfb" -> Mode.CFB;
                case "cfb8" -> Mode.CFB8;
                case "ofb" -> Mode.OFB;
                case "gcm" -> jca.equals("AES") ? Mode.GCM : Mode.UNSUPPORTED;
                default -> Mode.UNSUPPORTED;
            };
        } else if (canonical.equals("chacha20")) {
            mode = Mode.CHACHA20;
        } else if (canonical.equals("chacha20-poly1305")) {
            mode = Mode.CHACHA20_POLY1305;
        } else if (canonical.equals("null")) {
            mode = Mode.NULL;
        }
        int block = mode == Mode.ECB || mode == Mode.CBC ? (jca.equals("AES") ? 16 : 8) : 1;
        return new Spec(name, canonical, iv, key, mode, jca, block);
    }

    /** php_openssl_get_evp_cipher_by_name: null when no lookup knows the name (the fetch queued its error). */
    static Spec lookup(byte[] method, OpenSslErrors errors) {
        Spec spec = BY_NAME.get(Ascii.lower(OpenSslDigests.cString(method)));
        if (spec == null) {
            errors.push(OpenSslErrors.EVP_UNSUPPORTED);
        }
        return spec;
    }

    /** Stops the request: B1 declines what it does not model (PhpHost#unmodeled throws there). */
    static RuntimeException unsupported(PhpHost host, String what) {
        host.unmodeled(what);
        return new UnsupportedOperationException(what);
    }

    /** openssl_get_cipher_methods(). */
    public static Object methods(PhpHost host, boolean aliases) {
        List<String> names = aliases ? METHODS_ALL : METHODS;
        Object list = host.newArray(names.size());
        for (String name : names) {
            host.appendOwned(list, host.string(name.getBytes(StandardCharsets.US_ASCII)));
        }
        return list;
    }

    /** openssl_cipher_iv_length() / openssl_cipher_key_length() of a non-empty name: -1 for false. */
    public static long length(PhpHost host, OpenSslErrors errors, String function, byte[] method, boolean iv) {
        Spec spec = lookup(method, errors);
        if (spec == null) {
            host.warning(function + "(): Unknown cipher algorithm");
            return -1;
        }
        return iv ? spec.ivLength : spec.keyLength;
    }

    /** php_openssl_encrypt: null for false. tagPassed: the $tag argument was given. */
    public static Encrypted encrypt(PhpHost host, OpenSslErrors errors, byte[] data, byte[] method, byte[] password,
                                    long options, byte[] iv, boolean tagPassed, long tagLength, byte[] aad) {
        if (tagLength != (int) tagLength) {
            throw host.error("ValueError", "tag_len is too long");
        }
        Spec spec = start(host, errors, "openssl_encrypt", method);
        if (spec == null) {
            return null;
        }
        byte[] ivUsed = init(host, errors, "openssl_encrypt", spec, iv, true, null);
        if (ivUsed == null) {
            return null;
        }
        byte[] key = key(host, errors, "openssl_encrypt", spec, password, options);
        if (key == null) {
            return null;
        }
        byte[] out;
        byte[] fullTag = null;
        switch (spec.mode) {
            case GCM, CHACHA20_POLY1305: {
                byte[] sealed = aead(spec, key, ivUsed, aad, data);
                out = Arrays.copyOf(sealed, data.length);
                fullTag = Arrays.copyOfRange(sealed, data.length, sealed.length);
                break;
            }
            default:
                out = blockOrStream(errors, spec, key, ivUsed, data, options, true);
                if (out == null) {
                    return null;
                }
        }
        byte[] result = (options & RAW_DATA) != 0 ? out : EncodingCore.base64Encode(out);
        if (spec.aead() && tagPassed) {
            if (tagLength < 1 || tagLength > 16) {
                errors.push(spec.mode == Mode.GCM ? OpenSslErrors.PROV_INVALID_TAG : OpenSslErrors.PROV_INVALID_TAG_LENGTH);
                host.warning("openssl_encrypt(): Retrieving verification tag failed");
                return null;
            }
            return new Encrypted(result, true, Arrays.copyOf(fullTag, (int) tagLength));
        }
        if (tagPassed) {
            return new Encrypted(result, true, null);
        }
        if (spec.aead()) {
            host.warning("openssl_encrypt(): A tag should be provided when using AEAD mode");
            return null;
        }
        return new Encrypted(result, false, null);
    }

    /** php_openssl_decrypt (the caller has refused an empty name): null for false. */
    public static byte[] decrypt(PhpHost host, OpenSslErrors errors, byte[] data, byte[] method, byte[] password,
                                 long options, byte[] iv, byte[] tag, byte[] aad) {
        Spec spec = start(host, errors, "openssl_decrypt", method);
        if (spec == null) {
            return null;
        }
        if ((options & RAW_DATA) == 0) {
            // php_base64_decode is not strict, and never fails then
            data = EncodingCore.base64Decode(data, false);
        }
        byte[] ivUsed = init(host, errors, "openssl_decrypt", spec, iv, false, tag);
        if (ivUsed == null) {
            return null;
        }
        byte[] key = key(host, errors, "openssl_decrypt", spec, password, options);
        if (key == null) {
            return null;
        }
        if (spec.aead()) {
            byte[] plain = openAead(spec, key, ivUsed, aad, data, tag);
            if (plain == null) {
                // EVP_DecryptFinal failed without an error of its own: php_openssl_store_errors still runs
                errors.store();
            }
            return plain;
        }
        return blockOrStream(errors, spec, key, ivUsed, data, options, false);
    }

    /** The cipher of a call, or null after the unknown-cipher warning; stops for a cipher not modelled. */
    private static Spec start(PhpHost host, OpenSslErrors errors, String function, byte[] method) {
        Spec spec = lookup(method, errors);
        if (spec == null) {
            host.warning(function + "(): Unknown cipher algorithm");
            return null;
        }
        if (spec.mode == Mode.UNSUPPORTED) {
            throw unsupported(host, function + "() with cipher " + spec.canonical);
        }
        return spec;
    }

    /**
     * php_openssl_cipher_init up to the key: the empty-IV warning, the init (a legacy-only cipher fails here), the IV
     * as php_openssl_validate_iv fixes it, and on decryption the tag's checks. Returns the IV to use, or null.
     */
    private static byte[] init(PhpHost host, OpenSslErrors errors, String function, Spec spec, byte[] iv,
                               boolean encrypt, byte[] tag) {
        if (encrypt && iv.length == 0 && spec.ivLength > 0 && !spec.aead()) {
            host.warning(function
                    + "(): Using an empty Initialization Vector (iv) is potentially insecure and not recommended");
        }
        if (spec.mode == Mode.LEGACY) {
            errors.pushStored(OpenSslErrors.EVP_UNSUPPORTED);
            return null;
        }
        byte[] used = iv;
        if (spec.aead()) {
            // EVP_CTRL_AEAD_SET_IVLEN: GCM takes any non-empty IV, ChaCha20-Poly1305 only 12 bytes
            boolean ok = spec.mode == Mode.GCM ? iv.length > 0 : iv.length == 12;
            if (!ok) {
                errors.push(OpenSslErrors.PROV_INVALID_IV_LENGTH);
                host.warning(function + "(): Setting of IV length for AEAD mode failed");
                return null;
            }
        } else if (iv.length != spec.ivLength) {
            if (iv.length != 0 && iv.length < spec.ivLength) {
                host.warning(function + "(): IV passed is only " + iv.length
                        + " bytes long, cipher expects an IV of precisely " + spec.ivLength
                        + " bytes, padding with \\0");
            } else if (iv.length > spec.ivLength) {
                host.warning(function + "(): IV passed is " + iv.length
                        + " bytes long which is longer than the " + spec.ivLength
                        + " expected by selected cipher, truncating");
            }
            used = Arrays.copyOf(iv, spec.ivLength);
        }
        if (!encrypt && tag != null && tag.length > 0) {
            if (!spec.aead()) {
                host.warning(function + "(): The tag cannot be used because the cipher algorithm does not support AEAD");
            } else if (tag.length > 16) {
                if (spec.mode == Mode.GCM) {
                    errors.push(OpenSslErrors.CRYPTO_TOO_SMALL_BUFFER);
                    errors.push(OpenSslErrors.PROV_FAILED_TO_GET_PARAMETER);
                } else {
                    errors.push(OpenSslErrors.PROV_INVALID_TAG_LENGTH);
                }
                host.warning(function + "(): Setting tag for AEAD cipher decryption failed");
                return null;
            }
        }
        return used;
    }

    /** The key php_openssl_cipher_init sets: zero-padded or truncated to the cipher's length; null for false. */
    private static byte[] key(PhpHost host, OpenSslErrors errors, String function, Spec spec, byte[] password,
                              long options) {
        if (spec.keyLength > password.length) {
            if ((options & DONT_ZERO_PAD_KEY) != 0) {
                // EVP_CIPHER_CTX_set_key_length: none of these ciphers has a settable key length
                errors.pushStored(OpenSslErrors.EVP_INVALID_KEY_LENGTH);
                host.warning(function + "(): Key length cannot be set for the cipher algorithm");
                return null;
            }
        } else if (password.length > spec.keyLength) {
            // the failed EVP_CIPHER_CTX_set_key_length is only stored: the key's first bytes are used
            errors.pushStored(OpenSslErrors.EVP_INVALID_KEY_LENGTH);
        }
        return Arrays.copyOf(password, spec.keyLength);
    }

    // ------------------------------------------------------------------ the algorithms

    /** A block or stream cipher pass with EVP's padding rules; null for false (its error stored). */
    private static byte[] blockOrStream(OpenSslErrors errors, Spec spec, byte[] key, byte[] iv, byte[] data,
                                        long options, boolean encrypt) {
        switch (spec.mode) {
            case NULL:
                return data.clone();
            case CHACHA20:
                return chacha20(key, iv, data);
            case ECB, CBC:
                return block(errors, spec, key, iv, data, (options & ZERO_PADDING) == 0, encrypt);
            default:
                return jca(spec, key, iv, data, encrypt);
        }
    }

    /** ECB / CBC: PKCS#7 padding unless OPENSSL_ZERO_PADDING (then the data must fill whole blocks). */
    private static byte[] block(OpenSslErrors errors, Spec spec, byte[] key, byte[] iv, byte[] data, boolean padding,
                                boolean encrypt) {
        int size = spec.blockSize;
        if (encrypt) {
            byte[] input = data;
            if (padding) {
                int pad = size - data.length % size;
                input = Arrays.copyOf(data, data.length + pad);
                Arrays.fill(input, data.length, input.length, (byte) pad);
            } else if (data.length % size != 0) {
                errors.pushStored(OpenSslErrors.PROV_WRONG_FINAL_BLOCK_LENGTH);
                return null;
            }
            return jca(spec, key, iv, input, true);
        }
        if (data.length % size != 0 || padding && data.length == 0) {
            errors.pushStored(OpenSslErrors.PROV_WRONG_FINAL_BLOCK_LENGTH);
            return null;
        }
        byte[] plain = jca(spec, key, iv, data, false);
        if (!padding) {
            return plain;
        }
        // ossl_cipher_unpadblock
        int pad = plain[plain.length - 1] & 0xFF;
        if (pad == 0 || pad > size) {
            errors.pushStored(OpenSslErrors.PROV_BAD_DECRYPT);
            return null;
        }
        for (int i = plain.length - pad; i < plain.length; i++) {
            if ((plain[i] & 0xFF) != pad) {
                errors.pushStored(OpenSslErrors.PROV_BAD_DECRYPT);
                return null;
            }
        }
        return Arrays.copyOf(plain, plain.length - pad);
    }

    private static byte[] jca(Spec spec, byte[] key, byte[] iv, byte[] data, boolean encrypt) {
        String mode = switch (spec.mode) {
            case ECB -> "ECB";
            case CBC -> "CBC";
            case CTR -> "CTR";
            case CFB -> "CFB";
            case CFB8 -> "CFB8";
            case OFB -> "OFB";
            default -> throw new IllegalStateException(spec.mode.name());
        };
        try {
            Cipher cipher = Cipher.getInstance(spec.jca + "/" + mode + "/NoPadding");
            SecretKeySpec secret = new SecretKeySpec(jcaKey(spec, key), spec.jca);
            int op = encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE;
            if (spec.mode == Mode.ECB) {
                cipher.init(op, secret);
            } else {
                cipher.init(op, secret, new IvParameterSpec(iv));
            }
            return cipher.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(spec.canonical, e);
        }
    }

    /** Two-key triple DES (des-ede-*) is K1 K2 K1. */
    private static byte[] jcaKey(Spec spec, byte[] key) {
        if (spec.jca.equals("DESede") && key.length == 16) {
            byte[] full = Arrays.copyOf(key, 24);
            System.arraycopy(key, 0, full, 16, 8);
            return full;
        }
        return key;
    }

    /** GCM / ChaCha20-Poly1305 sealing: the ciphertext followed by the full 16-byte tag. */
    private static byte[] aead(Spec spec, byte[] key, byte[] iv, byte[] aad, byte[] data) {
        try {
            Cipher cipher;
            if (spec.mode == Mode.GCM) {
                cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            } else {
                cipher = Cipher.getInstance("ChaCha20-Poly1305");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "ChaCha20"), new IvParameterSpec(iv));
            }
            if (aad.length > 0) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(spec.canonical, e);
        }
    }

    /**
     * AEAD decryption as EVP runs it: the plaintext is the keystream applied to the data (sealing the data gives
     * it: both modes are counter modes); the tag set (1 to 16 bytes) must match the leading bytes of the plaintext's
     * tag. GCM without a tag fails; ChaCha20-Poly1305 without one decrypts unverified.
     */
    private static byte[] openAead(Spec spec, byte[] key, byte[] iv, byte[] aad, byte[] data, byte[] tag) {
        boolean tagged = tag != null && tag.length > 0;
        if (spec.mode == Mode.GCM && !tagged) {
            return null;
        }
        byte[] plain = Arrays.copyOf(aead(spec, key, iv, new byte[0], data), data.length);
        if (!tagged) {
            return plain;
        }
        byte[] sealed = aead(spec, key, iv, aad, plain);
        byte[] expected = Arrays.copyOfRange(sealed, plain.length, plain.length + tag.length);
        return MessageDigest.isEqual(expected, tag) ? plain : null;
    }

    /**
     * OpenSSL's ChaCha20 (RFC 7539 block function): the 16-byte IV is a little-endian 32-bit block counter and a
     * 96-bit nonce; when the counter wraps, the nonce's first word is incremented (chacha20_cipher's carry).
     */
    static byte[] chacha20(byte[] key, byte[] iv, byte[] data) {
        int[] state = new int[16];
        state[0] = 0x61707865;
        state[1] = 0x3320646e;
        state[2] = 0x79622d32;
        state[3] = 0x6b206574;
        for (int i = 0; i < 8; i++) {
            state[4 + i] = le32(key, 4 * i);
        }
        for (int i = 0; i < 4; i++) {
            state[12 + i] = le32(iv, 4 * i);
        }
        byte[] out = new byte[data.length];
        int[] x = new int[16];
        for (int at = 0; at < data.length; at += 64) {
            System.arraycopy(state, 0, x, 0, 16);
            for (int round = 0; round < 10; round++) {
                quarter(x, 0, 4, 8, 12);
                quarter(x, 1, 5, 9, 13);
                quarter(x, 2, 6, 10, 14);
                quarter(x, 3, 7, 11, 15);
                quarter(x, 0, 5, 10, 15);
                quarter(x, 1, 6, 11, 12);
                quarter(x, 2, 7, 8, 13);
                quarter(x, 3, 4, 9, 14);
            }
            for (int i = 0; i < 64 && at + i < data.length; i++) {
                int word = x[i >> 2] + state[i >> 2];
                out[at + i] = (byte) (data[at + i] ^ (word >>> (8 * (i & 3))));
            }
            if (++state[12] == 0) {
                state[13]++;
            }
        }
        return out;
    }

    private static void quarter(int[] x, int a, int b, int c, int d) {
        x[a] += x[b];
        x[d] = Integer.rotateLeft(x[d] ^ x[a], 16);
        x[c] += x[d];
        x[b] = Integer.rotateLeft(x[b] ^ x[c], 12);
        x[a] += x[b];
        x[d] = Integer.rotateLeft(x[d] ^ x[a], 8);
        x[c] += x[d];
        x[b] = Integer.rotateLeft(x[b] ^ x[c], 7);
    }

    private static int le32(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24;
    }
}
