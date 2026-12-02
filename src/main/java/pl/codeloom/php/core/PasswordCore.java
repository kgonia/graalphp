package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;

/**
 * password_hash() and its family (php-src's ext/standard/password.c, built with libargon2 as the reference PHP is:
 * bcrypt "2y", "argon2i" and "argon2id") and crypt() (crypt.c, PHP_USE_PHP_CRYPT_R: standard and extended DES, MD5,
 * bcrypt, SHA-256 and SHA-512 by php-src's own implementations). The shared core's: Truffle PHP's
 * PasswordFunctions and B1's password builtins call it. Salts come from a SecureRandom.
 */
public final class PasswordCore {
    private PasswordCore() {
    }

    /** A password_hash() algorithm (php_password_algo): its identifier and name. */
    public enum Algo {
        BCRYPT("2y", "bcrypt"),
        ARGON2I("argon2i", "argon2i"),
        ARGON2ID("argon2id", "argon2id");

        final String ident;
        final String algoName;

        Algo(String ident, String algoName) {
            this.ident = ident;
            this.algoName = algoName;
        }
    }

    /** PHP_PASSWORD_ARGON2_MEMORY_COST, _TIME_COST and _THREADS. */
    public static final long ARGON2_MEMORY_COST = 65536;
    public static final long ARGON2_TIME_COST = 4;
    public static final long ARGON2_THREADS = 1;

    /** php_password_algo_find: an algorithm by its identifier, or null. */
    private static Algo find(byte[] ident) {
        if (ident == null) {
            return null;
        }
        String name = new String(ident, StandardCharsets.ISO_8859_1);
        for (Algo algo : Algo.values()) {
            if (algo.ident.equals(name)) {
                return algo;
            }
        }
        return null;
    }

    /**
     * Z_PARAM_STR_OR_LONG_OR_NULL $algo and php_password_algo_find_zval: null and 0 are the default (bcrypt), 1 to
     * 3 bcrypt, argon2i and argon2id, a string the identifier; null for an unknown algorithm. A float or bool goes
     * as an int (zend_parse_arg_long_weak), an object by its __toString.
     */
    public static Algo algorithm(PhpHost host, Object value, String function) {
        if (value == null || host.isNull(value)) {
            return Algo.BCRYPT;
        }
        if (host.isString(value)) {
            return find(host.bytes(value));
        }
        long id;
        if (value instanceof Long n) {
            id = n;
        } else if (value instanceof Boolean || value instanceof Double d && d >= -0x1p63 && d < 0x1p63) {
            id = CoreArgs.integer(host, value, function, 2, "algo", "string|int|null");
        } else {
            return find(CoreArgs.string(host, value, function, 2, "algo", "string|int|null"));
        }
        return id == 0 || id == 1 ? Algo.BCRYPT : id == 2 ? Algo.ARGON2I : id == 3 ? Algo.ARGON2ID : null;
    }

    /** An option's value (zend_hash_str_find), or MISSING when the options (null: none) don't have it. */
    private static Object option(PhpHost host, Object options, String name) {
        if (options == null) {
            return PhpHost.MISSING;
        }
        return host.get(options, host.string(name.getBytes(StandardCharsets.US_ASCII)));
    }

    /** password_hash(): the hash of the password by the algorithm with its options (an array, or null). */
    public static byte[] hash(PhpHost host, byte[] password, Algo algo, Object options) {
        if (algo == Algo.BCRYPT) {
            return bcryptHash(host, password, options);
        }
        long memory = cost(host, options, "memory_cost", ARGON2_MEMORY_COST);
        if (Long.compareUnsigned(memory, 0xFFFFFFFFL) > 0 || Long.compareUnsigned(memory, 8) < 0) {
            throw host.error("ValueError", "Memory cost is outside of allowed memory range");
        }
        long time = cost(host, options, "time_cost", ARGON2_TIME_COST);
        if (Long.compareUnsigned(time, 0xFFFFFFFFL) > 0 || time == 0) {
            throw host.error("ValueError", "Time cost is outside of allowed time range");
        }
        long threads = cost(host, options, "threads", ARGON2_THREADS);
        if (Long.compareUnsigned(threads, 0xFFFFFF) > 0 || threads == 0) {
            throw host.error("ValueError", "Invalid number of threads");
        }
        byte[] salt = salt(host, 16, options);
        try {
            return Argon2.hashEncoded(algo == Algo.ARGON2I ? Argon2.ARGON2_I : Argon2.ARGON2_ID, time, memory, threads,
                    password, salt);
        } catch (Argon2.Refused refused) {
            throw host.error("ValueError", refused.getMessage());
        }
    }

    /** An option as zval_get_long reads it, or its default. */
    private static long cost(PhpHost host, Object options, String name, long missing) {
        Object value = option(host, options, name);
        return value == PhpHost.MISSING ? missing : host.toLong(value);
    }

    /** php_password_bcrypt_hash. */
    private static byte[] bcryptHash(PhpHost host, byte[] password, Object options) {
        for (byte b : password) {
            if (b == 0) {
                throw host.error("ValueError", "Bcrypt password must not contain null character");
            }
        }
        long cost = cost(host, options, "cost", CoreConstants.BCRYPT_DEFAULT_COST);
        if (cost < 4 || cost > 31) {
            throw host.error("ValueError", "Invalid bcrypt cost parameter specified: " + cost);
        }
        byte[] salt = salt(host, 22, options);
        byte[] setting = (String.format(Locale.ROOT, "$2y$%02d$", cost) + new String(salt, StandardCharsets.US_ASCII))
                .getBytes(StandardCharsets.US_ASCII);
        byte[] hash = Bcrypt.crypt(password, setting);
        if (hash == null || hash.length < 13) {
            throw host.error("Error", "Password hashing failed for unknown reason");
        }
        return hash;
    }

    /**
     * php_password_get_salt: length characters of base64 ('+' as '.') of random bytes (php_password_make_salt),
     * after the warning that a "salt" option is ignored.
     */
    private static byte[] salt(PhpHost host, int length, Object options) {
        if (option(host, options, "salt") != PhpHost.MISSING) {
            host.warning("password_hash(): The \"salt\" option has been ignored, since providing a custom salt is no "
                    + "longer supported");
        }
        byte[] random = new byte[length * 3 / 4 + 1];
        new SecureRandom().nextBytes(random);
        byte[] encoded = Base64.getEncoder().encode(random);
        byte[] salt = Arrays.copyOf(encoded, length);
        for (int i = 0; i < length; i++) {
            if (salt[i] == '+') {
                salt[i] = '.';
            }
        }
        return salt;
    }

    /** php_password_algo_extract_ident: the text between the first byte and the next '$' (a C string), or null. */
    private static byte[] ident(byte[] hash) {
        if (hash.length < 3) {
            return null;
        }
        for (int i = 1; i < hash.length && hash[i] != 0; i++) {
            if (hash[i] == '$') {
                return Arrays.copyOfRange(hash, 1, i);
            }
        }
        return null;
    }

    /** php_password_bcrypt_valid: a "$2y$NN$" hash of 60 bytes with a cost in 4..31. */
    private static int bcryptCost(byte[] hash) {
        if (hash.length != 60 || hash[0] != '$' || hash[1] != '2' || hash[2] != 'y' || hash[3] != '$'
                || !isDigit(hash[4]) || !isDigit(hash[5]) || hash[6] != '$') {
            return -1;
        }
        int cost = (hash[4] - '0') * 10 + (hash[5] - '0');
        return cost >= 4 && cost <= 31 ? cost : -1;
    }

    private static boolean isDigit(int b) {
        return b >= '0' && b <= '9';
    }

    /** The algorithm the hash names, if it is valid for it (php_password_algo_identify_ex); else otherwise. */
    private static Algo identify(byte[] hash, Algo otherwise) {
        Algo algo = find(ident(hash));
        return algo == null || algo == Algo.BCRYPT && bcryptCost(hash) < 0 ? otherwise : algo;
    }

    /** password_verify(): bcrypt's verify (any crypt() scheme, in constant time) unless the hash is argon2's. */
    public static boolean verify(byte[] password, byte[] hash) {
        Algo algo = identify(hash, Algo.BCRYPT);
        if (algo != Algo.BCRYPT) {
            return Argon2.verify(algo == Algo.ARGON2I ? Argon2.ARGON2_I : Argon2.ARGON2_ID, hash, password);
        }
        byte[] result = phpCrypt(password, hash);
        return result != null && hash.length >= 13 && MessageDigest.isEqual(result, hash);
    }

    /** password_needs_rehash() of a known new algorithm (null: unknown, never asks) and its options. */
    public static boolean needsRehash(PhpHost host, byte[] hash, Algo algo, Object options) {
        if (algo == null) {
            return false;
        }
        if (identify(hash, null) != algo) {
            return true;
        }
        if (algo == Algo.BCRYPT) {
            return bcryptCost(hash) != cost(host, options, "cost", CoreConstants.BCRYPT_DEFAULT_COST);
        }
        long memory = cost(host, options, "memory_cost", ARGON2_MEMORY_COST);
        long time = cost(host, options, "time_cost", ARGON2_TIME_COST);
        long threads = cost(host, options, "threads", ARGON2_THREADS);
        // php_password_argon2_needs_rehash starts the hash's costs at 0 and keeps 0 for a field the hash doesn't
        // spell (or for all of them when extract_argon2_parameters fails); the version is read but not compared
        Long[] fields = argon2Parameters(hash);
        long[] old = new long[4];
        for (int f = 0; fields != null && f < 4; f++) {
            old[f] = fields[f] == null ? 0 : fields[f];
        }
        return old[2] != time || old[1] != memory || old[3] != threads;
    }

    /**
     * extract_argon2_parameters: after "$argon2i$" or "$argon2id$", sscanf's "v=%ld$m=%ld,t=%ld,p=%ld" (version,
     * memory, time, threads; null from the first field that doesn't match on); null for another prefix.
     */
    private static Long[] argon2Parameters(byte[] hash) {
        int at;
        if (hash.length < 11) {
            return null;
        } else if (startsWith(hash, "$argon2i$")) {
            at = 9;
        } else if (startsWith(hash, "$argon2id$")) {
            at = 10;
        } else {
            return null;
        }
        Long[] fields = new Long[4];
        String[] literals = {"v=", "$m=", ",t=", ",p="};
        for (int f = 0; f < 4; f++) {
            if (!startsWith(Arrays.copyOfRange(hash, at, hash.length), literals[f])) {
                break;
            }
            at += literals[f].length();
            long[] read = strtol(hash, at);
            if (read == null) {
                break;
            }
            fields[f] = read[0];
            at = (int) read[1];
        }
        return fields;
    }

    private static boolean startsWith(byte[] s, String prefix) {
        if (s.length < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (s[i] != prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** %ld: strtol at s[at] (white space, a sign, digits; saturated), {value, end}; null without digits. */
    private static long[] strtol(byte[] s, int at) {
        int i = at;
        while (i < s.length && (s[i] == ' ' || s[i] >= '\t' && s[i] <= '\r')) {
            i++;
        }
        boolean negative = i < s.length && s[i] == '-';
        if (i < s.length && (s[i] == '-' || s[i] == '+')) {
            i++;
        }
        int digits = i;
        long value = 0;
        boolean overflow = false;
        for (; i < s.length && isDigit(s[i]); i++) {
            int d = s[i] - '0';
            if (value > (Long.MAX_VALUE - d) / 10) {
                overflow = true;
            } else {
                value = value * 10 + d;
            }
        }
        if (i == digits) {
            return null;
        }
        if (overflow) {
            value = negative ? Long.MIN_VALUE : Long.MAX_VALUE;
        } else if (negative) {
            value = -value;
        }
        return new long[] {value, i};
    }

    /** password_get_info(): the algorithm's identifier, its name and its options (owned), or "unknown". */
    public static Object info(PhpHost host, byte[] hash) {
        Object info = host.newHash(3);
        Object options = host.newHash(3);
        byte[] ident = ident(hash);
        Algo algo = find(ident);
        if (algo == null || algo == Algo.BCRYPT && bcryptCost(hash) < 0) {
            host.putOwned(info, ascii(host, "algo"), host.nil());
            host.putOwned(info, ascii(host, "algoName"), ascii(host, "unknown"));
            host.putOwned(info, ascii(host, "options"), options);
            return info;
        }
        host.putOwned(info, ascii(host, "algo"), host.string(ident));
        host.putOwned(info, ascii(host, "algoName"), ascii(host, algo.algoName));
        if (algo == Algo.BCRYPT) {
            host.putOwned(options, ascii(host, "cost"), (long) bcryptCost(hash));
        } else {
            Long[] fields = argon2Parameters(hash);
            long[] values = {ARGON2_MEMORY_COST, ARGON2_TIME_COST, ARGON2_THREADS};
            for (int i = 0; fields != null && i < 3; i++) {
                if (fields[i + 1] != null) {
                    values[i] = fields[i + 1];
                }
            }
            host.putOwned(options, ascii(host, "memory_cost"), values[0]);
            host.putOwned(options, ascii(host, "time_cost"), values[1]);
            host.putOwned(options, ascii(host, "threads"), values[2]);
        }
        host.putOwned(info, ascii(host, "options"), options);
        return info;
    }

    private static Object ascii(PhpHost host, String text) {
        return host.string(text.getBytes(StandardCharsets.US_ASCII));
    }

    /** password_algos(): the identifiers, as a new list (owned). */
    public static Object algos(PhpHost host) {
        Object list = host.newArray(3);
        for (Algo algo : Algo.values()) {
            host.appendOwned(list, ascii(host, algo.ident));
        }
        return list;
    }

    /** crypt(): the salt is at most PHP_MAX_SALT_LEN (123) bytes; a failure is "*0", or "*1" for a "*0" salt. */
    public static byte[] crypt(byte[] string, byte[] salt) {
        byte[] result = phpCrypt(string, Arrays.copyOf(salt, (int) Math.min(salt.length,
                CoreConstants.CRYPT_SALT_LENGTH)));
        if (result == null) {
            return (salt.length >= 2 && salt[0] == '*' && salt[1] == '0' ? "*1" : "*0")
                    .getBytes(StandardCharsets.US_ASCII);
        }
        return result;
    }

    /**
     * php_crypt (built with PHP_USE_PHP_CRYPT_R, as php-src's own builds are): the password and the salt are C
     * strings (up to their first NUL); null where it fails.
     */
    private static byte[] phpCrypt(byte[] password, byte[] salt) {
        byte[] key = cString(password);
        byte[] setting = cString(salt);
        int c0 = at(setting, 0);
        int c1 = at(setting, 1);
        int c2 = at(setting, 2);
        if (c0 == '*' && (c1 == '0' || c1 == '1')) {
            return null;
        }
        if (c0 == '$' && c1 == '1' && c2 == '$') {
            return CryptMd5.crypt(key, setting);
        }
        if (c0 == '$' && c1 == '6' && c2 == '$') {
            return CryptSha.sha512(key, setting);
        }
        if (c0 == '$' && c1 == '5' && c2 == '$') {
            return CryptSha.sha256(key, setting);
        }
        if (c0 == '$' && c1 == '2' && c2 != 0 && at(setting, 3) == '$') {
            return Bcrypt.crypt(key, setting);
        }
        if (c0 == '_' || isSaltCharacter(c0) && isSaltCharacter(c1)) {
            // the DES fallback
            return CryptDes.crypt(key, setting);
        }
        return null; // an unknown hash type
    }

    /** A byte of a C string: 0 at and past its end. */
    private static int at(byte[] s, int i) {
        return i < s.length ? s[i] & 0xff : 0;
    }

    /** IS_VALID_SALT_CHARACTER: the DES salt alphabet. */
    private static boolean isSaltCharacter(int c) {
        return c >= '.' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }

    private static byte[] cString(byte[] bytes) {
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == 0) {
                return Arrays.copyOf(bytes, i);
            }
        }
        return bytes;
    }
}
