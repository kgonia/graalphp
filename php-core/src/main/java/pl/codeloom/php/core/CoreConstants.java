package pl.codeloom.php.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PHP's predefined scalar constants that do not depend on the request: the one table both backends read. Truffle
 * declares them in every context (Builtins) and folds them when translating; B1 folds them when lowering at the B1
 * level (PhpIrLowerer) and answers defined()/constant() for them. Strings are Java strings (UTF-8 when made PHP
 * strings), numbers are Long and Double.
 */
public final class CoreConstants {
    private CoreConstants() {
    }

    /** The PHP release this one follows (PHP_VERSION). */
    public static final String PHP_VERSION = "8.5.12";
    /** CRYPT_SALT_LENGTH (php_crypt's PHP_MAX_SALT_LEN). */
    public static final long CRYPT_SALT_LENGTH = 123;
    /** PASSWORD_BCRYPT_DEFAULT_COST. */
    public static final long BCRYPT_DEFAULT_COST = 12;

    private static final Object[][] TABLE = table();

    /** The table, built in parts: each method stays under B1Lint's size limits (B1-01). */
    private static Object[][] table() {
        Object[][][] parts = {table0(), table1(), mysqliTable(), filterTable(), outputImageTable()};
        int length = 0;
        for (Object[][] part : parts) {
            length += part.length;
        }
        Object[][] all = new Object[length][];
        int at = 0;
        for (Object[][] part : parts) {
            System.arraycopy(part, 0, all, at, part.length);
            at += part.length;
        }
        return all;
    }

    private static Object[][] table0() {
        return new Object[][]{
                {"PHP_EOL", "\n"}, {"PHP_INT_MAX", Long.MAX_VALUE}, {"PHP_INT_MIN", Long.MIN_VALUE},
                {"PHP_INT_SIZE", 8L}, {"PHP_FLOAT_EPSILON", Math.ulp(1.0)}, {"PHP_FLOAT_MAX", Double.MAX_VALUE},
                {"PHP_FLOAT_MIN", Double.MIN_NORMAL}, {"INF", Double.POSITIVE_INFINITY}, {"NAN", Double.NaN},
                {"PHP_VERSION", PHP_VERSION}, {"PHP_MAJOR_VERSION", 8L}, {"PHP_MINOR_VERSION", 5L},
                {"PHP_RELEASE_VERSION", 12L}, {"PHP_VERSION_ID", 80512L}, {"PHP_OS", "Linux"},
                {"PHP_OS_FAMILY", "Linux"}, {"DIRECTORY_SEPARATOR", "/"}, {"PATH_SEPARATOR", ":"},
                {"M_PI", Math.PI}, {"E_ERROR", (long) ErrorLevels.E_ERROR}, {"E_WARNING", (long) ErrorLevels.E_WARNING},
                {"E_PARSE", (long) ErrorLevels.E_PARSE}, {"E_NOTICE", (long) ErrorLevels.E_NOTICE}, {"E_CORE_ERROR", (long) ErrorLevels.E_CORE_ERROR},
                {"E_CORE_WARNING", (long) ErrorLevels.E_CORE_WARNING}, {"E_COMPILE_ERROR", (long) ErrorLevels.E_COMPILE_ERROR}, {"E_COMPILE_WARNING", (long) ErrorLevels.E_COMPILE_WARNING},
                {"E_USER_ERROR", (long) ErrorLevels.E_USER_ERROR}, {"E_USER_WARNING", (long) ErrorLevels.E_USER_WARNING}, {"E_USER_NOTICE", (long) ErrorLevels.E_USER_NOTICE},
                {"E_STRICT", (long) ErrorLevels.E_STRICT}, {"E_RECOVERABLE_ERROR", (long) ErrorLevels.E_RECOVERABLE_ERROR}, {"E_DEPRECATED", (long) ErrorLevels.E_DEPRECATED},
                {"E_USER_DEPRECATED", (long) ErrorLevels.E_USER_DEPRECATED}, {"E_ALL", (long) ErrorLevels.E_ALL}, {"DEBUG_BACKTRACE_PROVIDE_OBJECT", 1L},
                {"DEBUG_BACKTRACE_IGNORE_ARGS", 2L}, {"ENT_HTML_QUOTE_NONE", 0L}, {"ENT_HTML_QUOTE_SINGLE", 1L},
                {"ENT_HTML_QUOTE_DOUBLE", 2L}, {"ENT_COMPAT", 2L}, {"ENT_QUOTES", 3L},
                {"ENT_NOQUOTES", 0L}, {"ENT_IGNORE", 4L}, {"ENT_SUBSTITUTE", 8L},
                {"ENT_DISALLOWED", 128L}, {"ENT_HTML401", 0L}, {"ENT_XML1", 16L},
                {"ENT_XHTML", 32L}, {"ENT_HTML5", 48L}, {"HTML_SPECIALCHARS", 0L},
                {"HTML_ENTITIES", 1L}, {"PREG_PATTERN_ORDER", 1L}, {"PREG_SET_ORDER", 2L},
                {"PREG_OFFSET_CAPTURE", 256L}, {"PREG_UNMATCHED_AS_NULL", 512L}, {"PREG_SPLIT_NO_EMPTY", 1L},
                {"PREG_SPLIT_DELIM_CAPTURE", 2L}, {"PREG_SPLIT_OFFSET_CAPTURE", 4L}, {"PREG_GREP_INVERT", 1L},
                {"PREG_NO_ERROR", 0L}, {"PHP_URL_SCHEME", 0L}, {"PHP_URL_HOST", 1L},
                {"PHP_URL_PORT", 2L}, {"PHP_URL_USER", 3L}, {"PHP_URL_PASS", 4L},
                {"PHP_URL_PATH", 5L}, {"PHP_URL_QUERY", 6L}, {"PHP_URL_FRAGMENT", 7L},
                {"PHP_QUERY_RFC1738", 1L}, {"PHP_QUERY_RFC3986", 2L}, {"JSON_HEX_TAG", 1L},
                {"JSON_HEX_AMP", 2L}, {"JSON_HEX_APOS", 4L}, {"JSON_HEX_QUOT", 8L},
                {"JSON_FORCE_OBJECT", 16L}, {"JSON_NUMERIC_CHECK", 32L}, {"JSON_UNESCAPED_SLASHES", 64L},
                {"JSON_PRETTY_PRINT", 128L}, {"JSON_UNESCAPED_UNICODE", 256L}, {"JSON_PARTIAL_OUTPUT_ON_ERROR", 512L},
                {"JSON_PRESERVE_ZERO_FRACTION", 1024L}, {"JSON_UNESCAPED_LINE_TERMINATORS", 2048L}, {"JSON_OBJECT_AS_ARRAY", 1L},
                {"JSON_BIGINT_AS_STRING", 2L}, {"JSON_INVALID_UTF8_IGNORE", 1048576L}, {"JSON_INVALID_UTF8_SUBSTITUTE", 2097152L},
                {"JSON_THROW_ON_ERROR", 4194304L}, {"JSON_ERROR_NONE", 0L}, {"JSON_ERROR_DEPTH", 1L},
                {"JSON_ERROR_SYNTAX", 4L}, {"JSON_ERROR_UTF8", 5L}, {"SORT_REGULAR", 0L},
                {"SORT_NUMERIC", 1L}, {"SORT_STRING", 2L}, {"SORT_LOCALE_STRING", 5L},
                {"INI_SCANNER_NORMAL", 0L}, {"INI_SCANNER_RAW", 1L}, {"INI_SCANNER_TYPED", 2L},
                {"SORT_NATURAL", 6L}, {"SORT_FLAG_CASE", 8L}, {"SORT_ASC", 4L},
                {"SORT_DESC", 3L}, {"COUNT_NORMAL", 0L}, {"COUNT_RECURSIVE", 1L},
                {"ARRAY_FILTER_USE_BOTH", 1L}, {"ARRAY_FILTER_USE_KEY", 2L}, {"STR_PAD_LEFT", 0L},
                {"STR_PAD_RIGHT", 1L}, {"STR_PAD_BOTH", 2L}, {"PATHINFO_DIRNAME", 1L},
                {"PATHINFO_BASENAME", 2L}, {"PATHINFO_EXTENSION", 4L}, {"PATHINFO_FILENAME", 8L},
                {"PHP_ROUND_HALF_UP", 1L}, {"PHP_ROUND_HALF_DOWN", 2L}, {"PHP_ROUND_HALF_EVEN", 3L},
                {"PHP_ROUND_HALF_ODD", 4L},
        };
    }

    private static Object[][] table1() {
        return new Object[][]{
                {"MB_CASE_UPPER", 0L}, {"MB_CASE_LOWER", 1L}, {"MB_CASE_TITLE", 2L},
                {"MT_RAND_MT19937", RandomCore.MT_RAND_MT19937},
                {"CONNECTION_ABORTED", 1L}, {"CONNECTION_NORMAL", 0L}, {"CONNECTION_TIMEOUT", 2L},
                {"LC_CTYPE", 0L}, {"LC_NUMERIC", 1L}, {"LC_TIME", 2L},
                {"LC_COLLATE", 3L}, {"LC_MONETARY", 4L}, {"LC_MESSAGES", 5L},
                {"LC_ALL", 6L}, {"PHP_SAPI", "cli"}, {"PHP_BINARY", "/usr/local/bin/php"},
                {"PHP_MAXPATHLEN", 4096L}, {"PHP_DEBUG", 0L}, {"PHP_ZTS", 0L},
                {"PHP_EXTRA_VERSION", ""}, {"PHP_FLOAT_DIG", 15L}, {"M_E", Math.E},
                {"M_SQRT2", Math.sqrt(2)}, {"FILE_USE_INCLUDE_PATH", 1L}, {"FILE_IGNORE_NEW_LINES", 2L},
                {"FILE_SKIP_EMPTY_LINES", 4L}, {"FILE_APPEND", 8L}, {"FILE_NO_DEFAULT_CONTEXT", 16L},
                {"LOCK_SH", 1L}, {"LOCK_EX", 2L}, {"LOCK_UN", 3L},
                {"LOG_EMERG", 0L}, {"LOG_ALERT", 1L}, {"LOG_CRIT", 2L}, {"LOG_ERR", 3L},
                {"LOG_WARNING", 4L}, {"LOG_NOTICE", 5L}, {"LOG_INFO", 6L}, {"LOG_DEBUG", 7L},
                {"UPLOAD_ERR_OK", 0L}, {"UPLOAD_ERR_INI_SIZE", 1L}, {"UPLOAD_ERR_FORM_SIZE", 2L},
                {"UPLOAD_ERR_PARTIAL", 3L}, {"UPLOAD_ERR_NO_FILE", 4L}, {"UPLOAD_ERR_NO_TMP_DIR", 6L},
                {"UPLOAD_ERR_CANT_WRITE", 7L}, {"UPLOAD_ERR_EXTENSION", 8L},
                {"LOG_KERN", 0L}, {"LOG_USER", 8L}, {"LOG_MAIL", 16L}, {"LOG_DAEMON", 24L},
                {"LOG_AUTH", 32L}, {"LOG_SYSLOG", 40L}, {"LOG_LPR", 48L}, {"LOG_NEWS", 56L},
                {"LOG_UUCP", 64L}, {"LOG_CRON", 72L}, {"LOG_AUTHPRIV", 80L}, {"LOG_LOCAL0", 128L},
                {"LOG_LOCAL1", 136L}, {"LOG_LOCAL2", 144L}, {"LOG_LOCAL3", 152L}, {"LOG_LOCAL4", 160L},
                {"LOG_LOCAL5", 168L}, {"LOG_LOCAL6", 176L}, {"LOG_LOCAL7", 184L}, {"LOG_PID", 1L},
                {"LOG_CONS", 2L}, {"LOG_ODELAY", 4L}, {"LOG_NDELAY", 8L}, {"LOG_NOWAIT", 16L},
                {"LOG_PERROR", 32L},
                {"LOCK_NB", 4L}, {"SEEK_SET", 0L}, {"SEEK_CUR", 1L},
                {"SEEK_END", 2L}, {"GLOB_MARK", 8L}, {"GLOB_NOSORT", 32L},
                {"GLOB_NOCHECK", 16L}, {"GLOB_NOESCAPE", 4096L}, {"GLOB_ERR", 4L},
                {"GLOB_BRACE", 128L}, {"GLOB_ONLYDIR", 1073741824L}, {"GLOB_AVAILABLE_FLAGS", 1073746108L},
                {"SCANDIR_SORT_ASCENDING", 0L}, {"SCANDIR_SORT_DESCENDING", 1L}, {"SCANDIR_SORT_NONE", 2L},
                {"CASE_LOWER", 0L}, {"CASE_UPPER", 1L}, {"EXTR_OVERWRITE", 0L},
                {"EXTR_SKIP", 1L}, {"EXTR_PREFIX_SAME", 2L}, {"EXTR_PREFIX_ALL", 3L},
                {"EXTR_PREFIX_INVALID", 4L}, {"EXTR_PREFIX_IF_EXISTS", 5L}, {"EXTR_IF_EXISTS", 6L},
                {"EXTR_REFS", 256L}, {"PHP_OUTPUT_HANDLER_STDFLAGS", 112L}, {"PHP_OUTPUT_HANDLER_CLEANABLE", 16L},
                {"PHP_OUTPUT_HANDLER_FLUSHABLE", 32L}, {"PHP_OUTPUT_HANDLER_REMOVABLE", 64L}, {"CRYPT_SALT_LENGTH", CRYPT_SALT_LENGTH},
                {"CRYPT_STD_DES", 1L}, {"CRYPT_EXT_DES", 1L}, {"CRYPT_MD5", 1L},
                {"CRYPT_BLOWFISH", 1L}, {"CRYPT_SHA256", 1L}, {"CRYPT_SHA512", 1L}, {"HASH_HMAC", 1L},
                {"PASSWORD_DEFAULT", "2y"}, {"PASSWORD_BCRYPT", "2y"}, {"PASSWORD_BCRYPT_DEFAULT_COST", BCRYPT_DEFAULT_COST},
                {"PASSWORD_ARGON2I", "argon2i"}, {"PASSWORD_ARGON2ID", "argon2id"}, {"PASSWORD_ARGON2_DEFAULT_MEMORY_COST", 65536L},
                {"PASSWORD_ARGON2_DEFAULT_TIME_COST", 4L}, {"PASSWORD_ARGON2_DEFAULT_THREADS", 1L}, {"PASSWORD_ARGON2_PROVIDER", "standard"},
                {"INI_USER", 1L}, {"INI_PERDIR", 2L}, {"INI_SYSTEM", 4L},
                {"INI_ALL", 7L}, {"DATE_ATOM", "Y-m-d\\TH:i:sP"}, {"DATE_COOKIE", "l, d-M-Y H:i:s T"},
                {"DATE_ISO8601", "Y-m-d\\TH:i:sO"}, {"DATE_ISO8601_EXPANDED", "X-m-d\\TH:i:sP"},
                {"DATE_RFC822", "D, d M y H:i:s O"}, {"DATE_RFC850", "l, d-M-y H:i:s T"},
                {"DATE_RFC1036", "D, d M y H:i:s O"}, {"DATE_RFC1123", "D, d M Y H:i:s O"},
                {"DATE_RFC7231", "D, d M Y H:i:s \\G\\M\\T"}, {"DATE_RFC2822", "D, d M Y H:i:s O"},
                {"DATE_RFC3339", "Y-m-d\\TH:i:sP"}, {"DATE_RFC3339_EXTENDED", "Y-m-d\\TH:i:s.vP"},
                {"DATE_RSS", "D, d M Y H:i:s O"}, {"DATE_W3C", "Y-m-d\\TH:i:sP"},
                {"SUNFUNCS_RET_TIMESTAMP", 0L}, {"SUNFUNCS_RET_STRING", 1L}, {"SUNFUNCS_RET_DOUBLE", 2L},
                {"PREG_INTERNAL_ERROR", 1L}, {"PREG_BACKTRACK_LIMIT_ERROR", 2L}, {"PREG_RECURSION_LIMIT_ERROR", 3L},
                {"PREG_BAD_UTF8_ERROR", 4L}, {"PREG_BAD_UTF8_OFFSET_ERROR", 5L}, {"PREG_JIT_STACKLIMIT_ERROR", 6L},
                {"JSON_ERROR_CTRL_CHAR", 3L}, {"JSON_ERROR_STATE_MISMATCH", 2L}, {"JSON_ERROR_RECURSION", 6L},
                {"JSON_ERROR_INF_OR_NAN", 7L}, {"JSON_ERROR_UNSUPPORTED_TYPE", 8L}, {"JSON_ERROR_INVALID_PROPERTY_NAME", 9L},
                {"JSON_ERROR_UTF16", 10L}, {"JSON_ERROR_NON_BACKED_ENUM", 11L}, {"MB_CASE_FOLD", 3L},
                {"MB_CASE_UPPER_SIMPLE", 4L}, {"MB_CASE_LOWER_SIMPLE", 5L}, {"MB_CASE_TITLE_SIMPLE", 6L},
                {"MB_CASE_FOLD_SIMPLE", 7L}, {"MYSQLI_REPORT_OFF", 0L}, {"MYSQLI_REPORT_ERROR", 1L}, {"MYSQLI_REPORT_STRICT", 2L},
                {"MYSQLI_REPORT_INDEX", 4L}, {"MYSQLI_REPORT_ALL", 255L}, {"MYSQLI_ASSOC", 1L},
                {"MYSQLI_NUM", 2L}, {"MYSQLI_BOTH", 3L}, {"MYSQLI_STORE_RESULT", 0L},
                {"MYSQLI_USE_RESULT", 1L}, {"MYSQLI_CLIENT_COMPRESS", 32L}, {"MYSQLI_CLIENT_SSL", 2048L},
                {"MYSQLI_CLIENT_FOUND_ROWS", 2L},
        };
    }

    /** ext/mysqli's other constants (its deprecated ones, whose reading warns, are not here). */
    private static Object[][] mysqliTable() {
        return new Object[][]{
                {"MYSQLI_READ_DEFAULT_GROUP", 5L}, {"MYSQLI_READ_DEFAULT_FILE", 4L}, {"MYSQLI_OPT_CONNECT_TIMEOUT", 0L},
                {"MYSQLI_OPT_LOCAL_INFILE", 8L}, {"MYSQLI_OPT_LOAD_DATA_LOCAL_DIR", 43L}, {"MYSQLI_INIT_COMMAND", 3L},
                {"MYSQLI_OPT_READ_TIMEOUT", 11L}, {"MYSQLI_OPT_NET_CMD_BUFFER_SIZE", 202L}, {"MYSQLI_OPT_NET_READ_BUFFER_SIZE", 203L},
                {"MYSQLI_OPT_INT_AND_FLOAT_NATIVE", 201L}, {"MYSQLI_OPT_SSL_VERIFY_SERVER_CERT", 21L}, {"MYSQLI_SERVER_PUBLIC_KEY", 35L},
                {"MYSQLI_CLIENT_INTERACTIVE", 1024L}, {"MYSQLI_CLIENT_IGNORE_SPACE", 256L}, {"MYSQLI_CLIENT_NO_SCHEMA", 16L},
                {"MYSQLI_CLIENT_SSL_VERIFY_SERVER_CERT", 1073741824L}, {"MYSQLI_CLIENT_SSL_DONT_VERIFY_SERVER_CERT", 64L}, {"MYSQLI_CLIENT_CAN_HANDLE_EXPIRED_PASSWORDS", 4194304L},
                {"MYSQLI_OPT_CAN_HANDLE_EXPIRED_PASSWORDS", 37L}, {"MYSQLI_ASYNC", 8L}, {"MYSQLI_STMT_ATTR_UPDATE_MAX_LENGTH", 0L},
                {"MYSQLI_STMT_ATTR_CURSOR_TYPE", 1L}, {"MYSQLI_CURSOR_TYPE_NO_CURSOR", 0L}, {"MYSQLI_CURSOR_TYPE_READ_ONLY", 1L},
                {"MYSQLI_NOT_NULL_FLAG", 1L}, {"MYSQLI_PRI_KEY_FLAG", 2L}, {"MYSQLI_UNIQUE_KEY_FLAG", 4L},
                {"MYSQLI_MULTIPLE_KEY_FLAG", 8L}, {"MYSQLI_BLOB_FLAG", 16L}, {"MYSQLI_UNSIGNED_FLAG", 32L},
                {"MYSQLI_ZEROFILL_FLAG", 64L}, {"MYSQLI_AUTO_INCREMENT_FLAG", 512L}, {"MYSQLI_TIMESTAMP_FLAG", 1024L},
                {"MYSQLI_SET_FLAG", 2048L}, {"MYSQLI_NUM_FLAG", 32768L}, {"MYSQLI_PART_KEY_FLAG", 16384L},
                {"MYSQLI_GROUP_FLAG", 32768L}, {"MYSQLI_ENUM_FLAG", 256L}, {"MYSQLI_BINARY_FLAG", 128L},
                {"MYSQLI_NO_DEFAULT_VALUE_FLAG", 4096L}, {"MYSQLI_ON_UPDATE_NOW_FLAG", 8192L}, {"MYSQLI_TYPE_DECIMAL", 0L},
                {"MYSQLI_TYPE_TINY", 1L}, {"MYSQLI_TYPE_SHORT", 2L}, {"MYSQLI_TYPE_LONG", 3L},
                {"MYSQLI_TYPE_FLOAT", 4L}, {"MYSQLI_TYPE_DOUBLE", 5L}, {"MYSQLI_TYPE_NULL", 6L},
                {"MYSQLI_TYPE_TIMESTAMP", 7L}, {"MYSQLI_TYPE_LONGLONG", 8L}, {"MYSQLI_TYPE_INT24", 9L},
                {"MYSQLI_TYPE_DATE", 10L}, {"MYSQLI_TYPE_TIME", 11L}, {"MYSQLI_TYPE_DATETIME", 12L},
                {"MYSQLI_TYPE_YEAR", 13L}, {"MYSQLI_TYPE_NEWDATE", 14L}, {"MYSQLI_TYPE_ENUM", 247L},
                {"MYSQLI_TYPE_SET", 248L}, {"MYSQLI_TYPE_TINY_BLOB", 249L}, {"MYSQLI_TYPE_MEDIUM_BLOB", 250L},
                {"MYSQLI_TYPE_LONG_BLOB", 251L}, {"MYSQLI_TYPE_BLOB", 252L}, {"MYSQLI_TYPE_VAR_STRING", 253L},
                {"MYSQLI_TYPE_STRING", 254L}, {"MYSQLI_TYPE_CHAR", 1L}, {"MYSQLI_TYPE_GEOMETRY", 255L},
                {"MYSQLI_TYPE_VECTOR", 242L}, {"MYSQLI_TYPE_JSON", 245L}, {"MYSQLI_TYPE_NEWDECIMAL", 246L},
                {"MYSQLI_TYPE_BIT", 16L}, {"MYSQLI_SET_CHARSET_NAME", 7L}, {"MYSQLI_DEBUG_TRACE_ENABLED", 0L},
                {"MYSQLI_TRANS_START_WITH_CONSISTENT_SNAPSHOT", 1L}, {"MYSQLI_TRANS_START_READ_WRITE", 2L}, {"MYSQLI_TRANS_START_READ_ONLY", 4L},
                {"MYSQLI_TRANS_COR_AND_CHAIN", 1L}, {"MYSQLI_TRANS_COR_AND_NO_CHAIN", 2L}, {"MYSQLI_TRANS_COR_RELEASE", 4L},
                {"MYSQLI_TRANS_COR_NO_RELEASE", 8L},
        };
    }

    /** main/output's handler status constants and ext/standard's IMAGETYPE_* (image.c), INFO_* and CREDITS_* (info.c),
     * in php-src's order. */
    private static Object[][] outputImageTable() {
        return new Object[][]{
                {"PHP_OUTPUT_HANDLER_START", 1L}, {"PHP_OUTPUT_HANDLER_WRITE", 0L}, {"PHP_OUTPUT_HANDLER_FLUSH", 4L},
                {"PHP_OUTPUT_HANDLER_CLEAN", 2L}, {"PHP_OUTPUT_HANDLER_FINAL", 8L}, {"PHP_OUTPUT_HANDLER_CONT", 0L},
                {"PHP_OUTPUT_HANDLER_END", 8L}, {"PHP_OUTPUT_HANDLER_STARTED", 4096L},
                {"PHP_OUTPUT_HANDLER_DISABLED", 8192L}, {"PHP_OUTPUT_HANDLER_PROCESSED", 16384L},
                {"IMAGETYPE_GIF", 1L}, {"IMAGETYPE_JPEG", 2L}, {"IMAGETYPE_PNG", 3L}, {"IMAGETYPE_SWF", 4L},
                {"IMAGETYPE_PSD", 5L}, {"IMAGETYPE_BMP", 6L}, {"IMAGETYPE_TIFF_II", 7L}, {"IMAGETYPE_TIFF_MM", 8L},
                {"IMAGETYPE_JPC", 9L}, {"IMAGETYPE_JP2", 10L}, {"IMAGETYPE_JPX", 11L}, {"IMAGETYPE_JB2", 12L},
                {"IMAGETYPE_SWC", 13L}, {"IMAGETYPE_IFF", 14L}, {"IMAGETYPE_WBMP", 15L}, {"IMAGETYPE_JPEG2000", 9L},
                {"IMAGETYPE_XBM", 16L}, {"IMAGETYPE_ICO", 17L}, {"IMAGETYPE_WEBP", 18L}, {"IMAGETYPE_AVIF", 19L},
                {"IMAGETYPE_HEIF", 20L}, {"IMAGETYPE_UNKNOWN", 0L}, {"IMAGETYPE_COUNT", 22L}, {"IMAGETYPE_SVG", 21L},
                {"INFO_GENERAL", 1L}, {"INFO_CREDITS", 2L}, {"INFO_CONFIGURATION", 4L}, {"INFO_MODULES", 8L},
                {"INFO_ENVIRONMENT", 16L}, {"INFO_VARIABLES", 32L}, {"INFO_LICENSE", 64L}, {"INFO_ALL", 4294967295L},
                {"CREDITS_GROUP", 1L}, {"CREDITS_GENERAL", 2L}, {"CREDITS_SAPI", 4L}, {"CREDITS_MODULES", 8L},
                {"CREDITS_DOCS", 16L}, {"CREDITS_FULLPAGE", 32L}, {"CREDITS_QA", 64L}, {"CREDITS_ALL", 4294967295L},
        };
    }

    /**
     * ext/standard's stream socket constants (streamsfuncs.c): STREAM_CLIENT_*, STREAM_CRYPTO_*, STREAM_SHUT_*,
     * STREAM_PF_*, STREAM_IPPROTO_*, STREAM_SOCK_*, STREAM_PEEK, STREAM_OOB and STREAM_SERVER_*. Not in
     * {@link #base()}: Truffle registers them after ext/curl's ({@link #socketConstants}).
     */
    private static Object[][] socketTable() {
        return new Object[][]{
                {"STREAM_CLIENT_PERSISTENT", 1L}, {"STREAM_CLIENT_ASYNC_CONNECT", 2L},
                {"STREAM_CLIENT_CONNECT", 4L},
                {"STREAM_CRYPTO_METHOD_ANY_CLIENT", 127L}, {"STREAM_CRYPTO_METHOD_SSLv2_CLIENT", 3L},
                {"STREAM_CRYPTO_METHOD_SSLv3_CLIENT", 5L}, {"STREAM_CRYPTO_METHOD_SSLv23_CLIENT", 57L},
                {"STREAM_CRYPTO_METHOD_TLS_CLIENT", 121L}, {"STREAM_CRYPTO_METHOD_TLSv1_0_CLIENT", 9L},
                {"STREAM_CRYPTO_METHOD_TLSv1_1_CLIENT", 17L}, {"STREAM_CRYPTO_METHOD_TLSv1_2_CLIENT", 33L},
                {"STREAM_CRYPTO_METHOD_TLSv1_3_CLIENT", 65L}, {"STREAM_CRYPTO_METHOD_ANY_SERVER", 126L},
                {"STREAM_CRYPTO_METHOD_SSLv2_SERVER", 2L}, {"STREAM_CRYPTO_METHOD_SSLv3_SERVER", 4L},
                {"STREAM_CRYPTO_METHOD_SSLv23_SERVER", 120L}, {"STREAM_CRYPTO_METHOD_TLS_SERVER", 120L},
                {"STREAM_CRYPTO_METHOD_TLSv1_0_SERVER", 8L}, {"STREAM_CRYPTO_METHOD_TLSv1_1_SERVER", 16L},
                {"STREAM_CRYPTO_METHOD_TLSv1_2_SERVER", 32L}, {"STREAM_CRYPTO_METHOD_TLSv1_3_SERVER", 64L},
                {"STREAM_CRYPTO_PROTO_SSLv3", 4L}, {"STREAM_CRYPTO_PROTO_TLSv1_0", 8L},
                {"STREAM_CRYPTO_PROTO_TLSv1_1", 16L}, {"STREAM_CRYPTO_PROTO_TLSv1_2", 32L},
                {"STREAM_CRYPTO_PROTO_TLSv1_3", 64L},
                {"STREAM_SHUT_RD", 0L}, {"STREAM_SHUT_WR", 1L}, {"STREAM_SHUT_RDWR", 2L},
                {"STREAM_PF_INET", 2L}, {"STREAM_PF_INET6", 10L}, {"STREAM_PF_UNIX", 1L},
                {"STREAM_IPPROTO_IP", 0L}, {"STREAM_IPPROTO_TCP", 6L}, {"STREAM_IPPROTO_UDP", 17L},
                {"STREAM_IPPROTO_ICMP", 1L}, {"STREAM_IPPROTO_RAW", 255L},
                {"STREAM_SOCK_STREAM", 1L}, {"STREAM_SOCK_DGRAM", 2L}, {"STREAM_SOCK_RAW", 3L},
                {"STREAM_SOCK_SEQPACKET", 5L}, {"STREAM_SOCK_RDM", 4L},
                {"STREAM_PEEK", 2L}, {"STREAM_OOB", 1L}, {"STREAM_SERVER_BIND", 4L}, {"STREAM_SERVER_LISTEN", 8L},
        };
    }

    /** ext/filter's INPUT_* and FILTER_* constants, in php-src's registration order. */
    private static Object[][] filterTable() {
        return new Object[][]{
                {"INPUT_POST", FilterCore.INPUT_POST}, {"INPUT_GET", FilterCore.INPUT_GET},
                {"INPUT_COOKIE", FilterCore.INPUT_COOKIE}, {"INPUT_ENV", FilterCore.INPUT_ENV},
                {"INPUT_SERVER", FilterCore.INPUT_SERVER}, {"FILTER_FLAG_NONE", 0L},
                {"FILTER_REQUIRE_SCALAR", FilterCore.REQUIRE_SCALAR},
                {"FILTER_REQUIRE_ARRAY", FilterCore.REQUIRE_ARRAY},
                {"FILTER_FORCE_ARRAY", FilterCore.FORCE_ARRAY},
                {"FILTER_NULL_ON_FAILURE", FilterCore.NULL_ON_FAILURE},
                {"FILTER_THROW_ON_FAILURE", FilterCore.THROW_ON_FAILURE},
                {"FILTER_VALIDATE_INT", FilterCore.VALIDATE_INT},
                {"FILTER_VALIDATE_BOOLEAN", FilterCore.VALIDATE_BOOL},
                {"FILTER_VALIDATE_BOOL", FilterCore.VALIDATE_BOOL},
                {"FILTER_VALIDATE_FLOAT", FilterCore.VALIDATE_FLOAT},
                {"FILTER_VALIDATE_REGEXP", FilterCore.VALIDATE_REGEXP},
                {"FILTER_VALIDATE_DOMAIN", FilterCore.VALIDATE_DOMAIN},
                {"FILTER_VALIDATE_URL", FilterCore.VALIDATE_URL},
                {"FILTER_VALIDATE_EMAIL", FilterCore.VALIDATE_EMAIL},
                {"FILTER_VALIDATE_IP", FilterCore.VALIDATE_IP},
                {"FILTER_VALIDATE_MAC", FilterCore.VALIDATE_MAC},
                {"FILTER_DEFAULT", FilterCore.DEFAULT}, {"FILTER_UNSAFE_RAW", FilterCore.DEFAULT},
                {"FILTER_SANITIZE_STRING", FilterCore.SANITIZE_STRING},
                {"FILTER_SANITIZE_STRIPPED", FilterCore.SANITIZE_STRING},
                {"FILTER_SANITIZE_ENCODED", FilterCore.SANITIZE_ENCODED},
                {"FILTER_SANITIZE_SPECIAL_CHARS", FilterCore.SANITIZE_SPECIAL_CHARS},
                {"FILTER_SANITIZE_FULL_SPECIAL_CHARS", FilterCore.SANITIZE_FULL_SPECIAL_CHARS},
                {"FILTER_SANITIZE_EMAIL", FilterCore.SANITIZE_EMAIL},
                {"FILTER_SANITIZE_URL", FilterCore.SANITIZE_URL},
                {"FILTER_SANITIZE_NUMBER_INT", FilterCore.SANITIZE_NUMBER_INT},
                {"FILTER_SANITIZE_NUMBER_FLOAT", FilterCore.SANITIZE_NUMBER_FLOAT},
                {"FILTER_SANITIZE_ADD_SLASHES", FilterCore.SANITIZE_ADD_SLASHES},
                {"FILTER_CALLBACK", FilterCore.CALLBACK},
                {"FILTER_FLAG_ALLOW_OCTAL", FilterCore.FLAG_ALLOW_OCTAL},
                {"FILTER_FLAG_ALLOW_HEX", FilterCore.FLAG_ALLOW_HEX},
                {"FILTER_FLAG_STRIP_LOW", FilterCore.FLAG_STRIP_LOW},
                {"FILTER_FLAG_STRIP_HIGH", FilterCore.FLAG_STRIP_HIGH},
                {"FILTER_FLAG_STRIP_BACKTICK", FilterCore.FLAG_STRIP_BACKTICK},
                {"FILTER_FLAG_ENCODE_LOW", FilterCore.FLAG_ENCODE_LOW},
                {"FILTER_FLAG_ENCODE_HIGH", FilterCore.FLAG_ENCODE_HIGH},
                {"FILTER_FLAG_ENCODE_AMP", FilterCore.FLAG_ENCODE_AMP},
                {"FILTER_FLAG_NO_ENCODE_QUOTES", FilterCore.FLAG_NO_ENCODE_QUOTES},
                {"FILTER_FLAG_EMPTY_STRING_NULL", FilterCore.FLAG_EMPTY_STRING_NULL},
                {"FILTER_FLAG_ALLOW_FRACTION", FilterCore.FLAG_ALLOW_FRACTION},
                {"FILTER_FLAG_ALLOW_THOUSAND", FilterCore.FLAG_ALLOW_THOUSAND},
                {"FILTER_FLAG_ALLOW_SCIENTIFIC", FilterCore.FLAG_ALLOW_SCIENTIFIC},
                {"FILTER_FLAG_PATH_REQUIRED", FilterCore.FLAG_PATH_REQUIRED},
                {"FILTER_FLAG_QUERY_REQUIRED", FilterCore.FLAG_QUERY_REQUIRED},
                {"FILTER_FLAG_IPV4", FilterCore.FLAG_IPV4}, {"FILTER_FLAG_IPV6", FilterCore.FLAG_IPV6},
                {"FILTER_FLAG_NO_RES_RANGE", FilterCore.FLAG_NO_RES_RANGE},
                {"FILTER_FLAG_NO_PRIV_RANGE", FilterCore.FLAG_NO_PRIV_RANGE},
                {"FILTER_FLAG_GLOBAL_RANGE", FilterCore.FLAG_GLOBAL_RANGE},
                {"FILTER_FLAG_HOSTNAME", FilterCore.FLAG_HOSTNAME},
                {"FILTER_FLAG_EMAIL_UNICODE", FilterCore.FLAG_EMAIL_UNICODE},
        };
    }

    private static final Map<String, Object> BASE = build(TABLE);
    private static final Map<String, Object> SOCKET = build(socketTable());

    private static Map<String, Object> build(Object[][] table) {
        Map<String, Object> constants = new LinkedHashMap<>();
        for (Object[] entry : table) {
            constants.put((String) entry[0], entry[1]);
        }
        return Collections.unmodifiableMap(constants);
    }

    /** The core constants in php-src's registration order (Long, Double or String values). */
    public static Map<String, Object> base() {
        return BASE;
    }

    /** The stream socket constants in php-src's order (Long values), into {@code constants}. */
    public static void socketConstants(Map<String, Object> constants) {
        constants.putAll(SOCKET);
    }

    /**
     * A predefined constant's value: the core table's, else ext/curl's ({@link CurlConstants}, which Truffle PHP
     * registers beside the table), else the stream socket ones, else ext/libxml and ext/dom's constants; null when
     * unknown (names are case-sensitive).
     */
    public static Object value(String name) {
        Object value = BASE.get(name);
        if (value != null) {
            return value;
        }
        value = CurlConstants.VALUES.get(name);
        if (value != null) {
            return value;
        }
        value = SOCKET.get(name);
        return value != null ? value : xmlConstant(name);
    }

    /** ext/libxml and ext/dom predefined scalar constants (Long or String), or null. */
    private static Object xmlConstant(String name) {
        if ("LIBXML_LOADED_VERSION".equals(name)) {
            return String.valueOf(pl.codeloom.php.core.xml.XmlOptions.LIBXML_LOADED_VERSION);
        }
        Object libxml = pl.codeloom.php.core.xml.XmlOptions.constant(name);
        if (libxml != null) {
            return libxml instanceof Integer n ? Long.valueOf(n.longValue()) : libxml;
        }
        return switch (name) {
            case "XML_ELEMENT_NODE" -> 1L;
            case "XML_ATTRIBUTE_NODE" -> 2L;
            case "XML_TEXT_NODE" -> 3L;
            case "XML_CDATA_SECTION_NODE" -> 4L;
            case "XML_ENTITY_REF_NODE" -> 5L;
            case "XML_ENTITY_NODE" -> 6L;
            case "XML_PI_NODE" -> 7L;
            case "XML_COMMENT_NODE" -> 8L;
            case "XML_DOCUMENT_NODE" -> 9L;
            case "XML_DOCUMENT_TYPE_NODE" -> 10L;
            case "XML_DOCUMENT_FRAG_NODE" -> 11L;
            case "XML_NOTATION_NODE" -> 12L;
            case "XML_HTML_DOCUMENT_NODE" -> 13L;
            case "XML_DTD_NODE" -> 14L;
            case "XML_ELEMENT_DECL_NODE" -> 15L;
            case "XML_ATTRIBUTE_DECL_NODE" -> 16L;
            case "XML_ENTITY_DECL_NODE" -> 17L;
            case "XML_NAMESPACE_DECL_NODE", "XML_LOCAL_NAMESPACE" -> 18L;
            case "XML_ATTRIBUTE_CDATA" -> 1L;
            case "XML_ATTRIBUTE_ID" -> 2L;
            case "XML_ATTRIBUTE_IDREF" -> 3L;
            case "XML_ATTRIBUTE_IDREFS" -> 4L;
            case "XML_ATTRIBUTE_ENTITY" -> 6L;
            case "XML_ATTRIBUTE_NMTOKEN" -> 7L;
            case "XML_ATTRIBUTE_NMTOKENS" -> 8L;
            case "XML_ATTRIBUTE_ENUMERATION" -> 9L;
            case "XML_ATTRIBUTE_NOTATION" -> 10L;
            case "DOM_PHP_ERR" -> 0L;
            case "DOM_INDEX_SIZE_ERR" -> 1L;
            case "DOMSTRING_SIZE_ERR" -> 2L;
            case "DOM_HIERARCHY_REQUEST_ERR" -> 3L;
            case "DOM_WRONG_DOCUMENT_ERR" -> 4L;
            case "DOM_INVALID_CHARACTER_ERR" -> 5L;
            case "DOM_NO_DATA_ALLOWED_ERR" -> 6L;
            case "DOM_NO_MODIFICATION_ALLOWED_ERR" -> 7L;
            case "DOM_NOT_FOUND_ERR" -> 8L;
            case "DOM_NOT_SUPPORTED_ERR" -> 9L;
            case "DOM_INUSE_ATTRIBUTE_ERR" -> 10L;
            case "DOM_INVALID_STATE_ERR" -> 11L;
            case "DOM_SYNTAX_ERR" -> 12L;
            case "DOM_INVALID_MODIFICATION_ERR" -> 13L;
            case "DOM_NAMESPACE_ERR" -> 14L;
            case "DOM_INVALID_ACCESS_ERR" -> 15L;
            case "DOM_VALIDATION_ERR" -> 16L;
            default -> null;
        };
    }

    /** The deprecation message of a #[\Deprecated] predefined constant (zend_deprecated_constant), or null. */
    public static String deprecation(String name) {
        if (name.equals("FILTER_SANITIZE_STRING") || name.equals("FILTER_SANITIZE_STRIPPED")) {
            return "Constant " + name + " is deprecated since 8.1, use htmlspecialchars() instead";
        }
        return null;
    }
}
