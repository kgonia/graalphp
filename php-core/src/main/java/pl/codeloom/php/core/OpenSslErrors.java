package pl.codeloom.php.core;

import java.util.ArrayDeque;

/**
 * ext/openssl's two error queues: OpenSSL's per-thread queue, where a failure's error codes land (ERR_put_error),
 * and OPENSSL_G(errors), which php_openssl_store_errors fills from it and openssl_error_string() drains (it stores
 * first). Both are rings of 16 slots with one always free, so past 15 the oldest goes. Errors a function leaves
 * unstored wait in OpenSSL's queue, where loading a public key from a string discards them (its
 * php_openssl_errors_set_mark / restore_mark around the certificate attempt). Texts are ERR_error_string_n's.
 * One pair belongs to one request.
 */
public final class OpenSslErrors {
    /** EVP_CIPHER_fetch / EVP_MD_fetch of an unknown name, or the implicit fetch of a legacy-only algorithm. */
    public static final String EVP_UNSUPPORTED = "error:0308010C:digital envelope routines::unsupported";
    public static final String EVP_INITIALIZATION_ERROR = "error:03000086:digital envelope routines::initialization error";
    public static final String EVP_INVALID_KEY_LENGTH = "error:03000082:digital envelope routines::invalid key length";
    public static final String EVP_PROVIDER_SIGNATURE_FAILURE =
            "error:030000EA:digital envelope routines::provider signature failure";
    public static final String PROV_WRONG_FINAL_BLOCK_LENGTH = "error:1C80006B:Provider routines::wrong final block length";
    public static final String PROV_BAD_DECRYPT = "error:1C800064:Provider routines::bad decrypt";
    public static final String PROV_INVALID_TAG = "error:1C80006E:Provider routines::invalid tag";
    public static final String PROV_INVALID_TAG_LENGTH = "error:1C800076:Provider routines::invalid tag length";
    public static final String PROV_INVALID_IV_LENGTH = "error:1C80006D:Provider routines::invalid iv length";
    public static final String PROV_FAILED_TO_GET_PARAMETER = "error:1C800067:Provider routines::failed to get parameter";
    public static final String PROV_KEY_SIZE_TOO_SMALL = "error:1C8000AB:Provider routines::key size too small";
    public static final String PROV_INVALID_DIGEST = "error:1C80007A:Provider routines::invalid digest";
    public static final String PROV_DIGEST_NOT_ALLOWED = "error:1C8000AE:Provider routines::digest not allowed";
    public static final String PROV_RSA_LIB = "error:1C880004:Provider routines::RSA lib";
    public static final String CRYPTO_TOO_SMALL_BUFFER = "error:07800074:common libcrypto routines::too small buffer";
    public static final String RAND_CANNOT_OPEN_FILE = "error:12000079:random number generator::Cannot open file";
    public static final String DECODER_UNSUPPORTED = "error:1E08010C:DECODER routines::unsupported";
    public static final String EC_BAD_SIGNATURE = "error:0800009C:elliptic curve routines::bad signature";
    public static final String RSA_BAD_SIGNATURE = "error:02000068:rsa routines::bad signature";
    public static final String RSA_WRONG_SIGNATURE_LENGTH = "error:02000077:rsa routines::wrong signature length";
    public static final String RSA_DATA_TOO_LARGE_FOR_MODULUS = "error:02000084:rsa routines::data too large for modulus";
    public static final String RSA_INVALID_PADDING = "error:0200008A:rsa routines::invalid padding";
    public static final String RSA_BLOCK_TYPE_IS_NOT_01 = "error:0200006A:rsa routines::block type is not 01";
    public static final String RSA_BAD_FIXED_HEADER_DECRYPT = "error:02000066:rsa routines::bad fixed header decrypt";
    public static final String RSA_NULL_BEFORE_BLOCK_MISSING = "error:02000071:rsa routines::null before block missing";
    public static final String RSA_BAD_PAD_BYTE_COUNT = "error:02000067:rsa routines::bad pad byte count";
    public static final String RSA_PADDING_CHECK_FAILED = "error:02000072:rsa routines::padding check failed";

    private static final int CAPACITY = 15;

    private final ArrayDeque<String> pending = new ArrayDeque<>();
    private final ArrayDeque<String> stored = new ArrayDeque<>();

    /** ERR_put_error: an error in OpenSSL's queue. */
    public void push(String error) {
        add(pending, error);
    }

    /** ERR_put_error then php_openssl_store_errors. */
    public void pushStored(String error) {
        add(pending, error);
        store();
    }

    /** php_openssl_store_errors: OpenSSL's queue moves to OPENSSL_G(errors). */
    public void store() {
        for (String error : pending) {
            add(stored, error);
        }
        pending.clear();
    }

    /** php_openssl_pkey_from_zval's mark around a public key string's certificate attempt: OpenSSL's queue goes. */
    public void discardPending() {
        pending.clear();
    }

    /** openssl_error_string(): the oldest error once OpenSSL's are stored, or null when none is left. */
    public String pop() {
        store();
        return stored.pollFirst();
    }

    /** A new request starts with both queues empty. */
    public void clear() {
        pending.clear();
        stored.clear();
    }

    private static void add(ArrayDeque<String> queue, String error) {
        if (queue.size() == CAPACITY) {
            queue.pollFirst();
        }
        queue.addLast(error);
    }
}
