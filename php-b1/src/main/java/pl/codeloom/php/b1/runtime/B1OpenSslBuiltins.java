package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.OpenSslCiphers;
import pl.codeloom.php.core.OpenSslDigests;
import pl.codeloom.php.core.OpenSslErrors;
import pl.codeloom.php.core.OpenSslKeys;

import java.util.List;

/**
 * ext/openssl on B1 (PHP 8.5.13 with OpenSSL 3.5's default provider): symmetric encryption, digests, random bytes,
 * the error queue, and RSA / NIST-curve EC keys with openssl_sign / openssl_verify, computed in
 * {@link OpenSslCiphers}, {@link OpenSslDigests} and {@link OpenSslKeys}. Every other ext/openssl function
 * (certificates, CSRs, PKCS#7/#12, CMS, seal/open, public-key encryption, key derivation, SPKI) stops the request.
 * Key objects are OpenSSLAsymmetricKey internal objects holding an {@link OpenSslKeys.Key}.
 */
final class B1OpenSslBuiltins extends B1Module {
    private static final int ENCRYPT = 1, DECRYPT = 2, IV_LENGTH = 3, KEY_LENGTH = 4, CIPHER_METHODS = 5,
            MD_METHODS = 6, CURVE_NAMES = 7, CERT_LOCATIONS = 8, DIGEST = 9, RANDOM = 10, ERROR_STRING = 11,
            PKEY_NEW = 12, PKEY_EXPORT = 13, GET_PRIVATE = 14, GET_PUBLIC = 15, DETAILS = 16, PKEY_FREE = 17,
            SIGN = 18, VERIFY = 19, UNSUPPORTED = 99;
    private static final byte[] EMPTY = {};
    /** OPENSSL_ALGO_SHA1, the default of openssl_sign() / openssl_verify(). */
    private static final long ALGO_SHA1 = 1;
    /** Above this openssl_random_pseudo_bytes() stops: PHP's outcome then hangs on memory_limit. */
    private static final long RANDOM_LIMIT = 64L << 20;

    static void register(B1BuiltinRegistry.Builder b) {
        B1OpenSslBuiltins m = new B1OpenSslBuiltins();
        for (String name : List.of("openssl_x509_export_to_file", "openssl_x509_export", "openssl_x509_fingerprint",
                "openssl_x509_check_private_key", "openssl_x509_verify", "openssl_x509_parse",
                "openssl_x509_checkpurpose", "openssl_x509_read", "openssl_x509_free", "openssl_pkcs12_export_to_file",
                "openssl_pkcs12_export", "openssl_pkcs12_read", "openssl_csr_export_to_file", "openssl_csr_export",
                "openssl_csr_sign", "openssl_csr_new", "openssl_csr_get_subject", "openssl_csr_get_public_key")) {
            b.add(name, m, UNSUPPORTED);
        }
        b.add("openssl_pkey_new", m, PKEY_NEW);
        b.add("openssl_pkey_export_to_file", m, UNSUPPORTED);
        b.add("openssl_pkey_export", m, PKEY_EXPORT);
        b.add("openssl_pkey_get_public", m, GET_PUBLIC);
        b.add("openssl_get_publickey", m, GET_PUBLIC);
        b.add("openssl_pkey_free", m, PKEY_FREE);
        b.add("openssl_free_key", m, PKEY_FREE);
        b.add("openssl_pkey_get_private", m, GET_PRIVATE);
        b.add("openssl_get_privatekey", m, GET_PRIVATE);
        b.add("openssl_pkey_get_details", m, DETAILS);
        for (String name : List.of("openssl_pbkdf2", "openssl_pkcs7_verify", "openssl_pkcs7_encrypt",
                "openssl_pkcs7_sign", "openssl_pkcs7_decrypt", "openssl_pkcs7_read", "openssl_cms_verify",
                "openssl_cms_encrypt", "openssl_cms_sign", "openssl_cms_decrypt", "openssl_cms_read",
                "openssl_private_encrypt", "openssl_private_decrypt", "openssl_public_encrypt",
                "openssl_public_decrypt")) {
            b.add(name, m, UNSUPPORTED);
        }
        b.add("openssl_error_string", m, ERROR_STRING);
        b.add("openssl_sign", m, SIGN);
        b.add("openssl_verify", m, VERIFY);
        b.add("openssl_seal", m, UNSUPPORTED);
        b.add("openssl_open", m, UNSUPPORTED);
        b.add("openssl_get_md_methods", m, MD_METHODS);
        b.add("openssl_get_cipher_methods", m, CIPHER_METHODS);
        b.add("openssl_get_curve_names", m, CURVE_NAMES);
        b.add("openssl_digest", m, DIGEST);
        b.add("openssl_encrypt", m, ENCRYPT);
        b.add("openssl_decrypt", m, DECRYPT);
        b.add("openssl_cipher_iv_length", m, IV_LENGTH);
        b.add("openssl_cipher_key_length", m, KEY_LENGTH);
        for (String name : List.of("openssl_dh_compute_key", "openssl_pkey_derive")) {
            b.add(name, m, UNSUPPORTED);
        }
        b.add("openssl_random_pseudo_bytes", m, RANDOM);
        for (String name : List.of("openssl_spki_new", "openssl_spki_verify", "openssl_spki_export",
                "openssl_spki_export_challenge")) {
            b.add(name, m, UNSUPPORTED);
        }
        b.add("openssl_get_cert_locations", m, CERT_LOCATIONS);
        b.addClass("OpenSSLCertificate", () -> B1BuiltinRegistry.internalClass("OpenSSLCertificate",
                "Cannot directly construct OpenSSLCertificate, use openssl_x509_read() instead", List.of()));
        b.addClass("OpenSSLCertificateSigningRequest", () -> B1BuiltinRegistry.internalClass(
                "OpenSSLCertificateSigningRequest",
                "Cannot directly construct OpenSSLCertificateSigningRequest, use openssl_csr_new() instead",
                List.of()));
        b.addClass(OpenSslKeys.KEY_CLASS, () -> B1BuiltinRegistry.internalClass(OpenSslKeys.KEY_CLASS,
                "Cannot directly construct OpenSSLAsymmetricKey, use openssl_pkey_new() instead", List.of()));
    }

    @Override
    protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case UNSUPPORTED:
                throw ctx.unsupported(fn.name + "()");
            case ERROR_STRING: {
                String error = state(ctx).openssl.errors.pop();
                return error == null ? Boolean.FALSE : ascii(error);
            }
            case CURVE_NAMES:
                return OpenSslKeys.curveNames(host(ctx));
            case CERT_LOCATIONS:
                return OpenSslKeys.certLocations(host(ctx));
            case PKEY_FREE:
                // a deprecated function's notice comes before its parameters are parsed
                host(ctx).deprecated("Function " + fn.name + "() is deprecated since 8.0, as OpenSSLAsymmetricKey"
                        + " objects are freed automatically");
                break;
            default:
                break;
        }
        // string parameters may run __toString: the arguments are held for the call, as php-src's frame holds them
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = call(ctx, fn, held);
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = release(ctx, held, pending);
        if (pending != null) {
            throw abandon(ctx, result, pending);
        }
        return result;
    }

    private static Object call(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1CoreHost host = host(ctx);
        OpenSslErrors errors = state(ctx).openssl.errors;
        switch (fn.id) {
            case ENCRYPT:
                return encrypt(ctx, fn, args, errors);
            case DECRYPT:
                return decrypt(ctx, fn, args, errors);
            case IV_LENGTH, KEY_LENGTH: {
                byte[] method = str(ctx, fn, args[0], 0);
                if (method.length == 0) {
                    throw valueError(ctx, fn, 0, "must not be empty");
                }
                long length = OpenSslCiphers.length(host, errors, fn.name, method, fn.id == IV_LENGTH);
                return length < 0 ? (Object) Boolean.FALSE : (Object) length;
            }
            case CIPHER_METHODS:
                return OpenSslCiphers.methods(host, bool(ctx, fn, args, 0, false));
            case MD_METHODS:
                return OpenSslDigests.methods(host, bool(ctx, fn, args, 0, false));
            case DIGEST: {
                byte[] data = str(ctx, fn, args[0], 0);
                byte[] method = str(ctx, fn, args[1], 1);
                boolean binary = bool(ctx, fn, args, 2, false);
                byte[] digest = OpenSslDigests.digest(host, errors, data, method, binary);
                return digest == null ? Boolean.FALSE : text(digest);
            }
            case RANDOM:
                return random(ctx, fn, args);
            case PKEY_NEW: {
                Object options = has(args, 0) ? CoreArgs.nullableArray(host, args[0], fn.name, 1, fn.paramName(0))
                        : null;
                Object key = OpenSslKeys.generate(host, errors, options);
                return key == null ? Boolean.FALSE : key;
            }
            case PKEY_EXPORT: {
                byte[] passphrase = nullableStr(ctx, fn, args, 2);
                Object options = has(args, 3) ? CoreArgs.nullableArray(host, args[3], fn.name, 4, fn.paramName(3))
                        : null;
                byte[] pem = OpenSslKeys.export(host, errors, args[0], passphrase, options);
                if (pem == null) {
                    return Boolean.FALSE;
                }
                assign(ctx, args[1], text(pem));
                return Boolean.TRUE;
            }
            case GET_PRIVATE, GET_PUBLIC: {
                if (fn.id == GET_PRIVATE) {
                    nullableStr(ctx, fn, args, 1);
                }
                OpenSslKeys.Key key = OpenSslKeys.fromValue(host, errors, fn.name, args[0], fn.id == GET_PUBLIC);
                return key == null ? Boolean.FALSE : host.newInternalObject(OpenSslKeys.KEY_CLASS, key);
            }
            case DETAILS:
                return OpenSslKeys.details(host, key(ctx, fn, args[0]));
            case PKEY_FREE:
                key(ctx, fn, args[0]);
                return null;
            case SIGN:
                return sign(ctx, fn, args, errors);
            case VERIFY:
                return verify(ctx, fn, args, errors);
            default:
                throw new IllegalStateException(fn.name);
        }
    }

    /** An OpenSSLAsymmetricKey parameter. */
    private static OpenSslKeys.Key key(B1RequestContext ctx, B1Builtin fn, Object value) {
        OpenSslKeys.Key key = OpenSslKeys.keyOf(host(ctx), value);
        if (key == null) {
            throw typeError(ctx, fn, 0, OpenSslKeys.KEY_CLASS, value);
        }
        return key;
    }

    private static Object encrypt(B1RequestContext ctx, B1Builtin fn, Object[] args, OpenSslErrors errors) {
        byte[] data = str(ctx, fn, args[0], 0);
        byte[] method = str(ctx, fn, args[1], 1);
        byte[] password = str(ctx, fn, args[2], 2);
        long options = lng(ctx, fn, args, 3, 0);
        byte[] iv = str(ctx, fn, args, 4, EMPTY);
        boolean tagPassed = has(args, 5);
        byte[] aad = str(ctx, fn, args, 6, EMPTY);
        long tagLength = lng(ctx, fn, args, 7, 16);
        OpenSslCiphers.Encrypted out = OpenSslCiphers.encrypt(host(ctx), errors, data, method, password, options, iv,
                tagPassed, tagLength, aad);
        if (out == null) {
            return Boolean.FALSE;
        }
        if (out.assignTag()) {
            assign(ctx, args[5], out.tag() == null ? null : text(out.tag()));
        }
        return text(out.output());
    }

    private static Object decrypt(B1RequestContext ctx, B1Builtin fn, Object[] args, OpenSslErrors errors) {
        byte[] data = str(ctx, fn, args[0], 0);
        byte[] method = str(ctx, fn, args[1], 1);
        byte[] password = str(ctx, fn, args[2], 2);
        long options = lng(ctx, fn, args, 3, 0);
        byte[] iv = str(ctx, fn, args, 4, EMPTY);
        byte[] tag = nullableStr(ctx, fn, args, 5);
        byte[] aad = str(ctx, fn, args, 6, EMPTY);
        if (method.length == 0) {
            throw valueError(ctx, fn, 1, "must not be empty");
        }
        byte[] out = OpenSslCiphers.decrypt(host(ctx), errors, data, method, password, options, iv, tag, aad);
        return out == null ? Boolean.FALSE : text(out);
    }

    private static Object random(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        long length = lng(ctx, fn, args[0], 0);
        boolean strong = has(args, 1);
        if (strong) {
            assign(ctx, args[1], Boolean.FALSE);
        }
        if (length <= 0) {
            throw valueError(ctx, fn, 0, "must be greater than 0");
        }
        if (length > Integer.MAX_VALUE) {
            throw valueError(ctx, fn, 0, "must be less than or equal to " + Integer.MAX_VALUE);
        }
        if (length > RANDOM_LIMIT) {
            throw ctx.unsupported("openssl_random_pseudo_bytes() of more than " + RANDOM_LIMIT + " bytes");
        }
        byte[] bytes = new byte[(int) length];
        state(ctx).openssl.random().nextBytes(bytes);
        if (strong) {
            assign(ctx, args[1], Boolean.TRUE);
        }
        return text(bytes);
    }

    /** Z_PARAM_STR_OR_LONG: a string is a digest name (returned), anything else an OPENSSL_ALGO_* (in algo[0]). */
    private static byte[] algorithm(B1RequestContext ctx, B1Builtin fn, Object[] args, int index, long[] algo) {
        algo[0] = ALGO_SHA1;
        if (!has(args, index)) {
            return null;
        }
        B1CoreHost host = host(ctx);
        Object value = args[index];
        if (value instanceof Long n) {
            algo[0] = n;
            return null;
        }
        if (host.isString(value)) {
            return host.bytes(value);
        }
        if (host.isObject(value)) {
            // zend_parse_arg_str_or_long_slow: no int from an object, then its string
            return CoreArgs.string(host, value, fn.name, index + 1, fn.paramName(index), "string|int");
        }
        if (value instanceof Double d && !(d >= -0x1p63 && d < 0x1p63)) {
            // not an int: the float's string form would be looked up as a digest name
            throw ctx.unsupported(fn.name + "() with a non-integral float algorithm");
        }
        algo[0] = CoreArgs.integer(host, value, fn.name, index + 1, fn.paramName(index), "string|int");
        return null;
    }

    private static Object sign(B1RequestContext ctx, B1Builtin fn, Object[] args, OpenSslErrors errors) {
        B1CoreHost host = host(ctx);
        byte[] data = str(ctx, fn, args[0], 0);
        long[] algo = new long[1];
        byte[] name = algorithm(ctx, fn, args, 3, algo);
        long padding = lng(ctx, fn, args, 4, 0);
        OpenSslKeys.Key key = OpenSslKeys.fromValue(host, errors, fn.name, args[2], false);
        if (key == null) {
            host.warning("openssl_sign(): Supplied key param cannot be coerced into a private key");
            return Boolean.FALSE;
        }
        Object digest = OpenSslKeys.digestFor(host, errors, fn.name, name, algo[0]);
        if (digest == null) {
            return Boolean.FALSE;
        }
        byte[] signature = OpenSslKeys.sign(host, errors, key, data, digest, padding);
        if (signature == null) {
            return Boolean.FALSE;
        }
        assign(ctx, args[1], text(signature));
        return Boolean.TRUE;
    }

    private static Object verify(B1RequestContext ctx, B1Builtin fn, Object[] args, OpenSslErrors errors) {
        B1CoreHost host = host(ctx);
        byte[] data = str(ctx, fn, args[0], 0);
        byte[] signature = str(ctx, fn, args[1], 1);
        long[] algo = new long[1];
        byte[] name = algorithm(ctx, fn, args, 3, algo);
        long padding = lng(ctx, fn, args, 4, 0);
        Object digest = OpenSslKeys.digestFor(host, errors, fn.name, name, algo[0]);
        if (digest == null) {
            return Boolean.FALSE;
        }
        OpenSslKeys.Key key = OpenSslKeys.fromValue(host, errors, fn.name, args[2], true);
        if (key == null) {
            host.warning("openssl_verify(): Supplied key param cannot be coerced into a public key");
            return Boolean.FALSE;
        }
        return OpenSslKeys.verify(host, errors, key, data, signature, digest, padding);
    }
}
