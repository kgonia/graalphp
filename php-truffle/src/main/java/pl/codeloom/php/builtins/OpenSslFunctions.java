package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.BuiltinMetadata;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.OpenSslCiphers;
import pl.codeloom.php.core.OpenSslDigests;
import pl.codeloom.php.core.OpenSslErrors;
import pl.codeloom.php.core.OpenSslKeys;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.Str;

import java.security.SecureRandom;
import java.util.List;

/**
 * ext/openssl on Truffle PHP (W5-8a; PHP 8.5.13 with OpenSSL 3.5's default provider): zend_parse_parameters here,
 * the cryptography in the shared core ({@link OpenSslCiphers}, {@link OpenSslDigests}, {@link OpenSslKeys}), the
 * code B1 runs: symmetric encryption, digests, random bytes, the error queue, and RSA / NIST-curve EC keys with
 * openssl_sign / openssl_verify. Every other ext/openssl function (certificates, CSRs, PKCS#7/#12, CMS, seal/open,
 * public-key encryption, key derivation, SPKI) is Truffle PHP's not-supported Error. Key objects are
 * OpenSSLAsymmetricKey internal objects holding an {@link OpenSslKeys.Key}. The error queue is the context's
 * ({@link State}): a context is one request, so a request starts with it empty.
 */
final class OpenSslFunctions {
    private OpenSslFunctions() {
    }

    private static final byte[] EMPTY = {};
    /** OPENSSL_ALGO_SHA1, the default of openssl_sign() / openssl_verify(). */
    private static final long ALGO_SHA1 = 1;
    /** Above this openssl_random_pseudo_bytes() is not supported: PHP's outcome then hangs on memory_limit. */
    private static final long RANDOM_LIMIT = 64L << 20;

    /**
     * ext/openssl's per-context state: OPENSSL_G(errors), the queues openssl_error_string() pops, and the random
     * source of openssl_random_pseudo_bytes() (RAND_bytes), made on first use.
     */
    static final class State {
        final OpenSslErrors errors = new OpenSslErrors();
        private SecureRandom random;

        SecureRandom random() {
            SecureRandom made = random;
            if (made == null) {
                made = new SecureRandom();
                random = made;
            }
            return made;
        }
    }

    private static final List<String> UNSUPPORTED = List.of("openssl_x509_export_to_file", "openssl_x509_export",
            "openssl_x509_fingerprint", "openssl_x509_check_private_key", "openssl_x509_verify", "openssl_x509_parse",
            "openssl_x509_checkpurpose", "openssl_x509_read", "openssl_x509_free", "openssl_pkcs12_export_to_file",
            "openssl_pkcs12_export", "openssl_pkcs12_read", "openssl_csr_export_to_file", "openssl_csr_export",
            "openssl_csr_sign", "openssl_csr_new", "openssl_csr_get_subject", "openssl_csr_get_public_key",
            "openssl_pkey_export_to_file", "openssl_pbkdf2", "openssl_pkcs7_verify", "openssl_pkcs7_encrypt",
            "openssl_pkcs7_sign", "openssl_pkcs7_decrypt", "openssl_pkcs7_read", "openssl_cms_verify",
            "openssl_cms_encrypt", "openssl_cms_sign", "openssl_cms_decrypt", "openssl_cms_read",
            "openssl_private_encrypt", "openssl_private_decrypt", "openssl_public_encrypt", "openssl_public_decrypt",
            "openssl_seal", "openssl_open", "openssl_dh_compute_key", "openssl_pkey_derive", "openssl_spki_new",
            "openssl_spki_verify", "openssl_spki_export", "openssl_spki_export_challenge");

    static void register(Registry r) {
        r.fnArginfo("openssl_encrypt", OpenSslFunctions::encrypt);
        r.fnArginfo("openssl_decrypt", OpenSslFunctions::decrypt);
        r.fnArginfo("openssl_cipher_iv_length",
                (context, a) -> cipherLength(context, a, "openssl_cipher_iv_length", true));
        r.fnArginfo("openssl_cipher_key_length",
                (context, a) -> cipherLength(context, a, "openssl_cipher_key_length", false));
        r.fnArginfo("openssl_get_cipher_methods", (context, a) -> {
            TruffleCoreHost host = TruffleCoreHost.of(context);
            return OpenSslCiphers.methods(host, bool(host, a, 0, "openssl_get_cipher_methods", false));
        });
        r.fnArginfo("openssl_get_md_methods", (context, a) -> {
            TruffleCoreHost host = TruffleCoreHost.of(context);
            return OpenSslDigests.methods(host, bool(host, a, 0, "openssl_get_md_methods", false));
        });
        r.fnArginfo("openssl_get_curve_names", (context, a) -> OpenSslKeys.curveNames(TruffleCoreHost.of(context)));
        r.fnArginfo("openssl_get_cert_locations",
                (context, a) -> OpenSslKeys.certLocations(TruffleCoreHost.of(context)));
        r.fnArginfo("openssl_digest", OpenSslFunctions::digest);
        r.fnArginfo("openssl_random_pseudo_bytes", OpenSslFunctions::random);
        r.fnArginfo("openssl_error_string", (context, a) -> {
            String error = state(context).errors.pop();
            return error == null ? Boolean.FALSE : Str.of(error);
        });
        r.fnArginfo("openssl_pkey_new", OpenSslFunctions::pkeyNew);
        r.fnArginfo("openssl_pkey_export", OpenSslFunctions::pkeyExport);
        r.fnArginfo("openssl_pkey_get_public", (context, a) -> getKey(context, a, "openssl_pkey_get_public", true));
        r.fnArginfo("openssl_get_publickey", (context, a) -> getKey(context, a, "openssl_get_publickey", true));
        r.fnArginfo("openssl_pkey_get_private", (context, a) -> getKey(context, a, "openssl_pkey_get_private", false));
        r.fnArginfo("openssl_get_privatekey", (context, a) -> getKey(context, a, "openssl_get_privatekey", false));
        r.fnArginfo("openssl_pkey_get_details", (context, a) -> {
            TruffleCoreHost host = TruffleCoreHost.of(context);
            return OpenSslKeys.details(host, key(host, a, "openssl_pkey_get_details"));
        });
        r.fnArginfo("openssl_pkey_free", (context, a) -> pkeyFree(context, a, "openssl_pkey_free"));
        r.fnArginfo("openssl_free_key", (context, a) -> pkeyFree(context, a, "openssl_free_key"));
        r.fnArginfo("openssl_sign", OpenSslFunctions::sign);
        r.fnArginfo("openssl_verify", OpenSslFunctions::verify);
        for (String name : UNSUPPORTED) {
            r.fn(name, a -> {
                throw new PhpError(name + "() is not supported");
            });
        }
    }

    /** MINIT's classes: final, not constructible with new, not cloneable, comparable or serializable. */
    static void declareClasses(PhpContext context) {
        ZlibFunctions.internalClass(context, "OpenSSLCertificate",
                "Cannot directly construct OpenSSLCertificate, use openssl_x509_read() instead");
        ZlibFunctions.internalClass(context, "OpenSSLCertificateSigningRequest",
                "Cannot directly construct OpenSSLCertificateSigningRequest, use openssl_csr_new() instead");
        ZlibFunctions.internalClass(context, OpenSslKeys.KEY_CLASS,
                "Cannot directly construct OpenSSLAsymmetricKey, use openssl_pkey_new() instead");
    }

    /** The name php-src's arginfo gives parameter index (0-based) of function. */
    private static String param(String function, int index) {
        return BuiltinMetadata.signature(function).params()[index];
    }

    private static State state(PhpContext context) {
        return context.builtinState().openssl();
    }

    // ---- parameters (zend_parse_parameters' rules, the shared core's messages) ----

    private static byte[] string(TruffleCoreHost host, Object[] a, int index, String function) {
        return CoreArgs.string(host, Args.get(a, index), function, index + 1, param(function, index));
    }

    private static byte[] string(TruffleCoreHost host, Object[] a, int index, String function, byte[] missing) {
        return Args.has(a, index) ? string(host, a, index, function) : missing;
    }

    private static byte[] nullableString(TruffleCoreHost host, Object[] a, int index, String function) {
        return Args.has(a, index) ? CoreArgs.nullableString(host, Args.get(a, index), function, index + 1,
                param(function, index)) : null;
    }

    private static long integer(TruffleCoreHost host, Object[] a, int index, String function, long missing) {
        return Args.has(a, index) ? CoreArgs.integer(host, Args.get(a, index), function, index + 1,
                param(function, index)) : missing;
    }

    private static boolean bool(TruffleCoreHost host, Object[] a, int index, String function, boolean missing) {
        return Args.has(a, index) ? CoreArgs.bool(host, Args.get(a, index), function, index + 1,
                param(function, index)) : missing;
    }

    private static Object nullableArray(TruffleCoreHost host, Object[] a, int index, String function) {
        return Args.has(a, index) ? CoreArgs.nullableArray(host, Args.get(a, index), function, index + 1,
                param(function, index)) : null;
    }

    /** An OpenSSLAsymmetricKey parameter (the first). */
    private static OpenSslKeys.Key key(TruffleCoreHost host, Object[] a, String function) {
        Object value = Args.get(a, 0);
        OpenSslKeys.Key key = OpenSslKeys.keyOf(host, value);
        if (key == null) {
            throw CoreArgs.typeError(host, function, 1, param(function, 0), OpenSslKeys.KEY_CLASS, value);
        }
        return key;
    }

    /** A by-reference parameter receives a value. */
    private static void assign(Object[] a, int index, Object value) {
        Args.ref(a, index).set(value);
    }

    private static Object string(byte[] bytes) {
        return bytes == null ? Boolean.FALSE : Str.of(bytes);
    }

    /** What the core declines (OpenSslCiphers.unsupported): Truffle PHP's not-supported Error. */
    private static PhpError unsupported(UnsupportedOperationException e) {
        return new PhpError(e.getMessage() + " is not supported");
    }

    // ---- the functions ----

    @TruffleBoundary
    private static Object encrypt(PhpContext context, Object[] a) {
        String function = "openssl_encrypt";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] data = string(host, a, 0, function);
        byte[] method = string(host, a, 1, function);
        byte[] password = string(host, a, 2, function);
        long options = integer(host, a, 3, function, 0);
        byte[] iv = string(host, a, 4, function, EMPTY);
        boolean tagPassed = Args.has(a, 5);
        byte[] aad = string(host, a, 6, function, EMPTY);
        long tagLength = integer(host, a, 7, function, 16);
        OpenSslCiphers.Encrypted out;
        try {
            out = OpenSslCiphers.encrypt(host, state(context).errors, data, method, password, options, iv, tagPassed,
                    tagLength, aad);
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
        if (out == null) {
            return Boolean.FALSE;
        }
        if (out.assignTag()) {
            assign(a, 5, out.tag() == null ? PhpNull.NULL : Str.of(out.tag()));
        }
        return Str.of(out.output());
    }

    @TruffleBoundary
    private static Object decrypt(PhpContext context, Object[] a) {
        String function = "openssl_decrypt";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] data = string(host, a, 0, function);
        byte[] method = string(host, a, 1, function);
        byte[] password = string(host, a, 2, function);
        long options = integer(host, a, 3, function, 0);
        byte[] iv = string(host, a, 4, function, EMPTY);
        byte[] tag = nullableString(host, a, 5, function);
        byte[] aad = string(host, a, 6, function, EMPTY);
        if (method.length == 0) {
            throw CoreArgs.valueError(host, function, 2, param(function, 1), "must not be empty");
        }
        try {
            return string(OpenSslCiphers.decrypt(host, state(context).errors, data, method, password, options, iv,
                    tag, aad));
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    @TruffleBoundary
    private static Object cipherLength(PhpContext context, Object[] a, String function, boolean iv) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] method = string(host, a, 0, function);
        if (method.length == 0) {
            throw CoreArgs.valueError(host, function, 1, param(function, 0), "must not be empty");
        }
        long length = OpenSslCiphers.length(host, state(context).errors, function, method, iv);
        return length < 0 ? (Object) Boolean.FALSE : (Object) length;
    }

    @TruffleBoundary
    private static Object digest(PhpContext context, Object[] a) {
        String function = "openssl_digest";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] data = string(host, a, 0, function);
        byte[] method = string(host, a, 1, function);
        boolean binary = bool(host, a, 2, function, false);
        return string(OpenSslDigests.digest(host, state(context).errors, data, method, binary));
    }

    @TruffleBoundary
    private static Object random(PhpContext context, Object[] a) {
        String function = "openssl_random_pseudo_bytes";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        long length = CoreArgs.integer(host, Args.get(a, 0), function, 1, param(function, 0));
        boolean strong = Args.has(a, 1);
        if (strong) {
            assign(a, 1, Boolean.FALSE);
        }
        if (length <= 0) {
            throw CoreArgs.valueError(host, function, 1, param(function, 0), "must be greater than 0");
        }
        if (length > Integer.MAX_VALUE) {
            throw CoreArgs.valueError(host, function, 1, param(function, 0),
                    "must be less than or equal to " + Integer.MAX_VALUE);
        }
        if (length > RANDOM_LIMIT) {
            throw new PhpError(function + "() of more than " + RANDOM_LIMIT + " bytes is not supported");
        }
        byte[] bytes = new byte[(int) length];
        state(context).random().nextBytes(bytes);
        if (strong) {
            assign(a, 1, Boolean.TRUE);
        }
        return Str.of(bytes);
    }

    @TruffleBoundary
    private static Object pkeyNew(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        Object options = nullableArray(host, a, 0, "openssl_pkey_new");
        try {
            Object key = OpenSslKeys.generate(host, state(context).errors, options);
            return key == null ? Boolean.FALSE : key;
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    @TruffleBoundary
    private static Object pkeyExport(PhpContext context, Object[] a) {
        String function = "openssl_pkey_export";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] passphrase = nullableString(host, a, 2, function);
        Object options = nullableArray(host, a, 3, function);
        byte[] pem;
        try {
            pem = OpenSslKeys.export(host, state(context).errors, Args.get(a, 0), passphrase, options);
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
        if (pem == null) {
            return Boolean.FALSE;
        }
        assign(a, 1, Str.of(pem));
        return Boolean.TRUE;
    }

    @TruffleBoundary
    private static Object getKey(PhpContext context, Object[] a, String function, boolean wantPublic) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        if (!wantPublic) {
            nullableString(host, a, 1, function);
        }
        OpenSslKeys.Key key;
        try {
            key = OpenSslKeys.fromValue(host, state(context).errors, function, Args.get(a, 0), wantPublic);
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
        return key == null ? Boolean.FALSE : host.newInternalObject(OpenSslKeys.KEY_CLASS, key);
    }

    @TruffleBoundary
    private static Object pkeyFree(PhpContext context, Object[] a, String function) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        // a deprecated function's notice comes before its parameters are parsed
        host.deprecated("Function " + function + "() is deprecated since 8.0, as OpenSSLAsymmetricKey objects are "
                + "freed automatically");
        key(host, a, function);
        return PhpNull.NULL;
    }

    /** Z_PARAM_STR_OR_LONG: a string is a digest name (returned), anything else an OPENSSL_ALGO_* (in algo[0]). */
    private static byte[] algorithm(TruffleCoreHost host, Object[] a, int index, String function, long[] algo) {
        algo[0] = ALGO_SHA1;
        if (!Args.has(a, index)) {
            return null;
        }
        Object value = Args.get(a, index);
        String name = param(function, index);
        if (value instanceof Long n) {
            algo[0] = n;
            return null;
        }
        if (host.isString(value)) {
            return host.bytes(value);
        }
        if (host.isObject(value)) {
            // zend_parse_arg_str_or_long_slow: no int from an object, then its string
            return CoreArgs.string(host, value, function, index + 1, name, "string|int");
        }
        if (value instanceof Double d && !(d >= -0x1p63 && d < 0x1p63)) {
            // not an int: the float's string form would be looked up as a digest name
            throw new PhpError(function + "() with a non-integral float algorithm is not supported");
        }
        algo[0] = CoreArgs.integer(host, value, function, index + 1, name, "string|int");
        return null;
    }

    @TruffleBoundary
    private static Object sign(PhpContext context, Object[] a) {
        String function = "openssl_sign";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        OpenSslErrors errors = state(context).errors;
        byte[] data = string(host, a, 0, function);
        long[] algo = new long[1];
        byte[] name = algorithm(host, a, 3, function, algo);
        long padding = integer(host, a, 4, function, 0);
        try {
            OpenSslKeys.Key key = OpenSslKeys.fromValue(host, errors, function, Args.get(a, 2), false);
            if (key == null) {
                host.warning("openssl_sign(): Supplied key param cannot be coerced into a private key");
                return Boolean.FALSE;
            }
            Object digest = OpenSslKeys.digestFor(host, errors, function, name, algo[0]);
            if (digest == null) {
                return Boolean.FALSE;
            }
            byte[] signature = OpenSslKeys.sign(host, errors, key, data, digest, padding);
            if (signature == null) {
                return Boolean.FALSE;
            }
            assign(a, 1, Str.of(signature));
            return Boolean.TRUE;
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    @TruffleBoundary
    private static Object verify(PhpContext context, Object[] a) {
        String function = "openssl_verify";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        OpenSslErrors errors = state(context).errors;
        byte[] data = string(host, a, 0, function);
        byte[] signature = string(host, a, 1, function);
        long[] algo = new long[1];
        byte[] name = algorithm(host, a, 3, function, algo);
        long padding = integer(host, a, 4, function, 0);
        try {
            Object digest = OpenSslKeys.digestFor(host, errors, function, name, algo[0]);
            if (digest == null) {
                return Boolean.FALSE;
            }
            OpenSslKeys.Key key = OpenSslKeys.fromValue(host, errors, function, Args.get(a, 2), true);
            if (key == null) {
                host.warning("openssl_verify(): Supplied key param cannot be coerced into a public key");
                return Boolean.FALSE;
            }
            return OpenSslKeys.verify(host, errors, key, data, signature, digest, padding);
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }
}
