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
        Object[][][] parts = {table0(), table1(), mysqliTable(), filterTable(), outputImageTable(), engineTable(), engineTable2(), extXmlTable()};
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

    /** Constants of the reference php-cli (PHP 8.5.13 NTS, Linux) that no build option or request changes, read
     * from its get_defined_constants(); the deprecated ones (assert_options, FILE_TEXT, MHASH_*) are not here: a
     * read of one emits its deprecation. The paths, PCRE and Oniguruma versions of that build are not either. */
    private static Object[][] engineTable() {
        return new Object[][]{
                {"ZEND_THREAD_SAFE", false}, {"ZEND_DEBUG_BUILD", false}, {"PHP_SHLIB_SUFFIX", "so"},
                {"PHP_FD_SETSIZE", 1024L}, {"M_LOG2E", 1.4426950408889634}, {"M_LOG10E", 0.4342944819032518},
                {"M_LN2", 0.6931471805599453}, {"M_LN10", 2.302585092994046}, {"M_PI_2", 1.5707963267948966},
                {"M_PI_4", 0.7853981633974483}, {"M_1_PI", 0.3183098861837907}, {"M_2_PI", 0.6366197723675814},
                {"M_SQRTPI", 1.772453850905516}, {"M_2_SQRTPI", 1.1283791670955126}, {"M_LNPI", 1.1447298858494002},
                {"M_EULER", 0.5772156649015329}, {"M_SQRT1_2", 0.7071067811865476}, {"M_SQRT3", 1.7320508075688772},
                {"DNS_A", 1L}, {"DNS_NS", 2L}, {"DNS_CNAME", 16L},
                {"DNS_SOA", 32L}, {"DNS_PTR", 2048L}, {"DNS_HINFO", 4096L},
                {"DNS_CAA", 8192L}, {"DNS_MX", 16384L}, {"DNS_TXT", 32768L},
                {"DNS_SRV", 33554432L}, {"DNS_NAPTR", 67108864L}, {"DNS_AAAA", 134217728L},
                {"DNS_A6", 16777216L}, {"DNS_ANY", 268435456L}, {"DNS_ALL", 251721779L},
                {"PATHINFO_ALL", 15L}, {"CHAR_MAX", 127L}, {"ABDAY_1", 131072L},
                {"ABDAY_2", 131073L}, {"ABDAY_3", 131074L}, {"ABDAY_4", 131075L},
                {"ABDAY_5", 131076L}, {"ABDAY_6", 131077L}, {"ABDAY_7", 131078L},
                {"DAY_1", 131079L}, {"DAY_2", 131080L}, {"DAY_3", 131081L},
                {"DAY_4", 131082L}, {"DAY_5", 131083L}, {"DAY_6", 131084L},
                {"DAY_7", 131085L}, {"ABMON_1", 131086L}, {"ABMON_2", 131087L},
                {"ABMON_3", 131088L}, {"ABMON_4", 131089L}, {"ABMON_5", 131090L},
                {"ABMON_6", 131091L}, {"ABMON_7", 131092L}, {"ABMON_8", 131093L},
                {"ABMON_9", 131094L}, {"ABMON_10", 131095L}, {"ABMON_11", 131096L},
                {"ABMON_12", 131097L}, {"MON_1", 131098L}, {"MON_2", 131099L},
                {"MON_3", 131100L}, {"MON_4", 131101L}, {"MON_5", 131102L},
                {"MON_6", 131103L}, {"MON_7", 131104L}, {"MON_8", 131105L},
                {"MON_9", 131106L}, {"MON_10", 131107L}, {"MON_11", 131108L},
                {"MON_12", 131109L}, {"AM_STR", 131110L}, {"PM_STR", 131111L},
                {"D_T_FMT", 131112L}, {"D_FMT", 131113L}, {"T_FMT", 131114L},
                {"T_FMT_AMPM", 131115L}, {"ERA", 131116L}, {"ERA_YEAR", 131117L}
        };
    }

    /** ext/xml's XML_ERROR_* (expat's numbering, kept by PHP 8.5's libxml2 build), XML_OPTION_* and XML_SAX_IMPL. */
    private static Object[][] extXmlTable() {
        return new Object[][]{
                {"XML_ERROR_NONE", 0L}, {"XML_ERROR_NO_MEMORY", 1L}, {"XML_ERROR_SYNTAX", 2L},
                {"XML_ERROR_NO_ELEMENTS", 3L}, {"XML_ERROR_INVALID_TOKEN", 4L}, {"XML_ERROR_UNCLOSED_TOKEN", 5L},
                {"XML_ERROR_PARTIAL_CHAR", 6L}, {"XML_ERROR_TAG_MISMATCH", 7L}, {"XML_ERROR_DUPLICATE_ATTRIBUTE", 8L},
                {"XML_ERROR_JUNK_AFTER_DOC_ELEMENT", 9L}, {"XML_ERROR_PARAM_ENTITY_REF", 10L},
                {"XML_ERROR_UNDEFINED_ENTITY", 11L}, {"XML_ERROR_RECURSIVE_ENTITY_REF", 12L},
                {"XML_ERROR_ASYNC_ENTITY", 13L}, {"XML_ERROR_BAD_CHAR_REF", 14L}, {"XML_ERROR_BINARY_ENTITY_REF", 15L},
                {"XML_ERROR_ATTRIBUTE_EXTERNAL_ENTITY_REF", 16L}, {"XML_ERROR_MISPLACED_XML_PI", 17L},
                {"XML_ERROR_UNKNOWN_ENCODING", 18L}, {"XML_ERROR_INCORRECT_ENCODING", 19L},
                {"XML_ERROR_UNCLOSED_CDATA_SECTION", 20L}, {"XML_ERROR_EXTERNAL_ENTITY_HANDLING", 21L},
                {"XML_OPTION_CASE_FOLDING", 1L}, {"XML_OPTION_TARGET_ENCODING", 2L}, {"XML_OPTION_SKIP_TAGSTART", 3L},
                {"XML_OPTION_SKIP_WHITE", 4L}, {"XML_OPTION_PARSE_HUGE", 5L}, {"XML_SAX_IMPL", "libxml"},
        };
    }

    private static Object[][] engineTable2() {
        return new Object[][]{
                {"ERA_D_T_FMT", 131120L}, {"ERA_D_FMT", 131118L}, {"ERA_T_FMT", 131121L},
                {"ALT_DIGITS", 131119L}, {"INT_CURR_SYMBOL", 262144L}, {"CURRENCY_SYMBOL", 262145L},
                {"CRNCYSTR", 262159L}, {"MON_DECIMAL_POINT", 262146L}, {"MON_THOUSANDS_SEP", 262147L},
                {"MON_GROUPING", 262148L}, {"POSITIVE_SIGN", 262149L}, {"NEGATIVE_SIGN", 262150L},
                {"INT_FRAC_DIGITS", 262151L}, {"FRAC_DIGITS", 262152L}, {"P_CS_PRECEDES", 262153L},
                {"P_SEP_BY_SPACE", 262154L}, {"N_CS_PRECEDES", 262155L}, {"N_SEP_BY_SPACE", 262156L},
                {"P_SIGN_POSN", 262157L}, {"N_SIGN_POSN", 262158L}, {"DECIMAL_POINT", 65536L},
                {"RADIXCHAR", 65536L}, {"THOUSANDS_SEP", 65537L}, {"THOUSEP", 65537L},
                {"GROUPING", 65538L}, {"YESEXPR", 327680L}, {"NOEXPR", 327681L},
                {"YESSTR", 327682L}, {"NOSTR", 327683L}, {"CODESET", 14L},
                {"STREAM_NOTIFY_CONNECT", 2L}, {"STREAM_NOTIFY_AUTH_REQUIRED", 3L}, {"STREAM_NOTIFY_AUTH_RESULT", 10L},
                {"STREAM_NOTIFY_MIME_TYPE_IS", 4L}, {"STREAM_NOTIFY_FILE_SIZE_IS", 5L}, {"STREAM_NOTIFY_REDIRECTED", 6L},
                {"STREAM_NOTIFY_PROGRESS", 7L}, {"STREAM_NOTIFY_FAILURE", 9L}, {"STREAM_NOTIFY_COMPLETED", 8L},
                {"STREAM_NOTIFY_RESOLVE", 1L}, {"STREAM_NOTIFY_SEVERITY_INFO", 0L}, {"STREAM_NOTIFY_SEVERITY_WARN", 1L},
                {"STREAM_NOTIFY_SEVERITY_ERR", 2L}, {"STREAM_FILTER_READ", 1L}, {"STREAM_FILTER_WRITE", 2L},
                {"STREAM_FILTER_ALL", 3L}, {"FNM_NOESCAPE", 2L}, {"FNM_PATHNAME", 1L},
                {"FNM_PERIOD", 4L}, {"FNM_CASEFOLD", 16L}, {"PSFS_PASS_ON", 2L},
                {"PSFS_FEED_ME", 1L}, {"PSFS_ERR_FATAL", 0L}, {"PSFS_FLAG_NORMAL", 0L},
                {"PSFS_FLAG_FLUSH_INC", 1L}, {"PSFS_FLAG_FLUSH_CLOSE", 2L}, {"STREAM_USE_PATH", 1L},
                {"STREAM_IGNORE_URL", 2L}, {"STREAM_REPORT_ERRORS", 8L}, {"STREAM_MUST_SEEK", 16L},
                {"STREAM_URL_STAT_LINK", 1L}, {"STREAM_URL_STAT_QUIET", 2L}, {"STREAM_MKDIR_RECURSIVE", 1L},
                {"STREAM_IS_URL", 1L}, {"STREAM_OPTION_BLOCKING", 1L}, {"STREAM_OPTION_READ_TIMEOUT", 4L},
                {"STREAM_OPTION_READ_BUFFER", 2L}, {"STREAM_OPTION_WRITE_BUFFER", 3L}, {"STREAM_BUFFER_NONE", 0L},
                {"STREAM_BUFFER_LINE", 1L}, {"STREAM_BUFFER_FULL", 2L}, {"STREAM_CAST_AS_STREAM", 0L},
                {"STREAM_CAST_FOR_SELECT", 3L}, {"STREAM_META_TOUCH", 1L}, {"STREAM_META_OWNER", 3L},
                {"STREAM_META_OWNER_NAME", 2L}, {"STREAM_META_GROUP", 5L}, {"STREAM_META_GROUP_NAME", 4L},
                {"STREAM_META_ACCESS", 6L}
        };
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

    /** ext/openssl's constants (the reference build's OpenSSL 3.5.9), in php-src's order. */
    private static Object[][] opensslTable() {
        return new Object[][]{
                {"OPENSSL_VERSION_TEXT", "OpenSSL 3.5.9 29 Sep 2026"}, {"OPENSSL_VERSION_NUMBER", 810549392L},
                {"X509_PURPOSE_SSL_CLIENT", 1L}, {"X509_PURPOSE_SSL_SERVER", 2L}, {"X509_PURPOSE_NS_SSL_SERVER", 3L},
                {"X509_PURPOSE_SMIME_SIGN", 4L}, {"X509_PURPOSE_SMIME_ENCRYPT", 5L}, {"X509_PURPOSE_CRL_SIGN", 6L},
                {"X509_PURPOSE_ANY", 7L}, {"X509_PURPOSE_OCSP_HELPER", 8L}, {"X509_PURPOSE_TIMESTAMP_SIGN", 9L},
                {"OPENSSL_ALGO_SHA1", 1L}, {"OPENSSL_ALGO_MD5", 2L}, {"OPENSSL_ALGO_MD4", 3L},
                {"OPENSSL_ALGO_SHA224", 6L}, {"OPENSSL_ALGO_SHA256", 7L}, {"OPENSSL_ALGO_SHA384", 8L},
                {"OPENSSL_ALGO_SHA512", 9L}, {"OPENSSL_ALGO_RMD160", 10L}, {"PKCS7_DETACHED", 64L},
                {"PKCS7_TEXT", 1L}, {"PKCS7_NOINTERN", 16L}, {"PKCS7_NOVERIFY", 32L}, {"PKCS7_NOCHAIN", 8L},
                {"PKCS7_NOCERTS", 2L}, {"PKCS7_NOATTR", 256L}, {"PKCS7_BINARY", 128L}, {"PKCS7_NOSIGS", 4L},
                {"PKCS7_NOOLDMIMETYPE", 1024L}, {"PKCS7_NOSMIMECAP", 512L}, {"PKCS7_CRLFEOL", 2048L},
                {"PKCS7_NOCRL", 8192L}, {"PKCS7_NO_DUAL_CONTENT", 65536L}, {"OPENSSL_CMS_DETACHED", 64L},
                {"OPENSSL_CMS_TEXT", 1L}, {"OPENSSL_CMS_NOINTERN", 16L}, {"OPENSSL_CMS_NOVERIFY", 32L},
                {"OPENSSL_CMS_NOCERTS", 2L}, {"OPENSSL_CMS_NOATTR", 256L}, {"OPENSSL_CMS_BINARY", 128L},
                {"OPENSSL_CMS_NOSIGS", 12L}, {"OPENSSL_CMS_OLDMIMETYPE", 1024L}, {"OPENSSL_PKCS1_PADDING", 1L},
                {"OPENSSL_NO_PADDING", 3L}, {"OPENSSL_PKCS1_OAEP_PADDING", 4L}, {"OPENSSL_PKCS1_PSS_PADDING", 6L},
                {"OPENSSL_DEFAULT_STREAM_CIPHERS", "ECDHE-RSA-AES128-GCM-SHA256:ECDHE-ECDSA-AES128-GCM-SHA256:ECDHE-RSA-AES256-GCM-SHA384:ECDHE-ECDSA-AES256-GCM-SHA384:DHE-RSA-AES128-GCM-SHA256:DHE-DSS-AES128-GCM-SHA256:kEDH+AESGCM:ECDHE-RSA-AES128-SHA256:ECDHE-ECDSA-AES128-SHA256:ECDHE-RSA-AES128-SHA:ECDHE-ECDSA-AES128-SHA:ECDHE-RSA-AES256-SHA384:ECDHE-ECDSA-AES256-SHA384:ECDHE-RSA-AES256-SHA:ECDHE-ECDSA-AES256-SHA:DHE-RSA-AES128-SHA256:DHE-RSA-AES128-SHA:DHE-DSS-AES128-SHA256:DHE-RSA-AES256-SHA256:DHE-DSS-AES256-SHA:DHE-RSA-AES256-SHA:AES128-GCM-SHA256:AES256-GCM-SHA384:AES128:AES256:HIGH:!SSLv2:!aNULL:!eNULL:!EXPORT:!DES:!MD5:!RC4:!ADH"},
                {"OPENSSL_CIPHER_RC2_40", 0L}, {"OPENSSL_CIPHER_RC2_128", 1L}, {"OPENSSL_CIPHER_RC2_64", 2L},
                {"OPENSSL_CIPHER_DES", 3L}, {"OPENSSL_CIPHER_3DES", 4L}, {"OPENSSL_CIPHER_AES_128_CBC", 5L},
                {"OPENSSL_CIPHER_AES_192_CBC", 6L}, {"OPENSSL_CIPHER_AES_256_CBC", 7L}, {"OPENSSL_KEYTYPE_RSA", 0L},
                {"OPENSSL_KEYTYPE_DSA", 1L}, {"OPENSSL_KEYTYPE_DH", 2L}, {"OPENSSL_KEYTYPE_EC", 3L},
                {"OPENSSL_KEYTYPE_X25519", 4L}, {"OPENSSL_KEYTYPE_ED25519", 5L}, {"OPENSSL_KEYTYPE_X448", 6L},
                {"OPENSSL_KEYTYPE_ED448", 7L}, {"OPENSSL_RAW_DATA", 1L}, {"OPENSSL_ZERO_PADDING", 2L},
                {"OPENSSL_DONT_ZERO_PAD_KEY", 4L}, {"OPENSSL_TLSEXT_SERVER_NAME", 1L}, {"OPENSSL_ENCODING_DER", 0L},
                {"OPENSSL_ENCODING_SMIME", 1L}, {"OPENSSL_ENCODING_PEM", 2L},
        };
    }

    /** ext/zlib's constants (the reference build's zlib 1.3.1), in php-src's order. */
    private static Object[][] zlibTable() {
        return new Object[][]{
                {"FORCE_GZIP", 31L}, {"FORCE_DEFLATE", 15L}, {"ZLIB_ENCODING_RAW", -15L},
                {"ZLIB_ENCODING_GZIP", 31L}, {"ZLIB_ENCODING_DEFLATE", 15L}, {"ZLIB_NO_FLUSH", 0L},
                {"ZLIB_PARTIAL_FLUSH", 1L}, {"ZLIB_SYNC_FLUSH", 2L}, {"ZLIB_FULL_FLUSH", 3L}, {"ZLIB_BLOCK", 5L},
                {"ZLIB_FINISH", 4L}, {"ZLIB_FILTERED", 1L}, {"ZLIB_HUFFMAN_ONLY", 2L}, {"ZLIB_RLE", 3L},
                {"ZLIB_FIXED", 4L}, {"ZLIB_DEFAULT_STRATEGY", 0L}, {"ZLIB_VERSION", "1.3.1"}, {"ZLIB_VERNUM", 4880L},
                {"ZLIB_OK", 0L}, {"ZLIB_STREAM_END", 1L}, {"ZLIB_NEED_DICT", 2L}, {"ZLIB_ERRNO", -1L},
                {"ZLIB_STREAM_ERROR", -2L}, {"ZLIB_DATA_ERROR", -3L}, {"ZLIB_MEM_ERROR", -4L},
                {"ZLIB_BUF_ERROR", -5L}, {"ZLIB_VERSION_ERROR", -6L},
        };
    }

    /** ext/session's constants. */
    private static Object[][] sessionTable() {
        return new Object[][]{
                {"PHP_SESSION_DISABLED", 0L}, {"PHP_SESSION_NONE", 1L}, {"PHP_SESSION_ACTIVE", 2L},
        };
    }

    private static final Map<String, Object> BASE = build(TABLE);
    private static final Map<String, Object> SOCKET = build(socketTable());
    /**
     * The constants of the extensions B1 loads and Truffle PHP does not (ext/openssl, ext/zlib, ext/session): not in
     * {@link #base()} or {@link #value}, which both backends read; B1 reads them through {@link #b1Value}.
     */
    private static final Map<String, Object> B1_EXTENSIONS = build(b1ExtensionTable());

    private static Object[][] b1ExtensionTable() {
        Object[][][] parts = {opensslTable(), zlibTable(), sessionTable()};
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

    private static final FlatTable CORE_TABLE = buildFlat(false);
    private static final FlatTable B1_TABLE = buildFlat(true);

    private static final class FlatTable {
        final String[] keys;
        final Object[] values;
        final int mask;

        FlatTable(String[] keys, Object[] values) {
            this.keys = keys;
            this.values = values;
            this.mask = keys.length - 1;
        }

        Object get(String name) {
            String[] ks = keys;
            int m = mask;
            int s = name.hashCode() & m;
            for (String k; (k = ks[s]) != null; s = (s + 1) & m) {
                if (k == name || k.equals(name)) {
                    return values[s];
                }
            }
            return null;
        }
    }

    private static FlatTable buildFlat(boolean includeB1) {
        Map<String, Object> merged = new LinkedHashMap<>(1024);
        merged.putAll(BASE);
        for (Map.Entry<String, Long> e : CurlConstants.VALUES.entrySet()) {
            merged.putIfAbsent(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, Object> e : SOCKET.entrySet()) {
            merged.putIfAbsent(e.getKey(), e.getValue());
        }
        merged.putIfAbsent("LIBXML_LOADED_VERSION", String.valueOf(pl.codeloom.php.core.xml.XmlOptions.LIBXML_LOADED_VERSION));
        for (String xmlName : pl.codeloom.php.core.xml.XmlOptions.CONSTANT_NAMES) {
            if (!merged.containsKey(xmlName)) {
                Object libxml = pl.codeloom.php.core.xml.XmlOptions.constant(xmlName);
                if (libxml != null) {
                    merged.put(xmlName, libxml instanceof Integer n ? Long.valueOf(n.longValue()) : libxml);
                }
            }
        }
        for (Object[] e : xmlTable()) {
            merged.putIfAbsent((String) e[0], e[1]);
        }
        if (includeB1) {
            for (Map.Entry<String, Object> e : B1_EXTENSIONS.entrySet()) {
                merged.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        int cap = Math.max(4, Integer.highestOneBit(merged.size() * 2) * 2);
        String[] ks = new String[cap];
        Object[] vs = new Object[cap];
        int mask = cap - 1;
        for (Map.Entry<String, Object> e : merged.entrySet()) {
            String k = e.getKey().intern();
            int s = k.hashCode() & mask;
            while (ks[s] != null) {
                s = (s + 1) & mask;
            }
            ks[s] = k;
            vs[s] = e.getValue();
        }
        return new FlatTable(ks, vs);
    }

    private static Object[][] xmlTable() {
        return new Object[][]{
                {"XML_ELEMENT_NODE", 1L}, {"XML_ATTRIBUTE_NODE", 2L}, {"XML_TEXT_NODE", 3L},
                {"XML_CDATA_SECTION_NODE", 4L}, {"XML_ENTITY_REF_NODE", 5L}, {"XML_ENTITY_NODE", 6L},
                {"XML_PI_NODE", 7L}, {"XML_COMMENT_NODE", 8L}, {"XML_DOCUMENT_NODE", 9L},
                {"XML_DOCUMENT_TYPE_NODE", 10L}, {"XML_DOCUMENT_FRAG_NODE", 11L}, {"XML_NOTATION_NODE", 12L},
                {"XML_HTML_DOCUMENT_NODE", 13L}, {"XML_DTD_NODE", 14L}, {"XML_ELEMENT_DECL_NODE", 15L},
                {"XML_ATTRIBUTE_DECL_NODE", 16L}, {"XML_ENTITY_DECL_NODE", 17L},
                {"XML_NAMESPACE_DECL_NODE", 18L}, {"XML_LOCAL_NAMESPACE", 18L},
                {"XML_ATTRIBUTE_CDATA", 1L}, {"XML_ATTRIBUTE_ID", 2L}, {"XML_ATTRIBUTE_IDREF", 3L},
                {"XML_ATTRIBUTE_IDREFS", 4L}, {"XML_ATTRIBUTE_ENTITY", 6L}, {"XML_ATTRIBUTE_NMTOKEN", 7L},
                {"XML_ATTRIBUTE_NMTOKENS", 8L}, {"XML_ATTRIBUTE_ENUMERATION", 9L}, {"XML_ATTRIBUTE_NOTATION", 10L},
                {"DOM_PHP_ERR", 0L}, {"DOM_INDEX_SIZE_ERR", 1L}, {"DOMSTRING_SIZE_ERR", 2L},
                {"DOM_HIERARCHY_REQUEST_ERR", 3L}, {"DOM_WRONG_DOCUMENT_ERR", 4L},
                {"DOM_INVALID_CHARACTER_ERR", 5L}, {"DOM_NO_DATA_ALLOWED_ERR", 6L},
                {"DOM_NO_MODIFICATION_ALLOWED_ERR", 7L}, {"DOM_NOT_FOUND_ERR", 8L},
                {"DOM_NOT_SUPPORTED_ERR", 9L}, {"DOM_INUSE_ATTRIBUTE_ERR", 10L},
                {"DOM_INVALID_STATE_ERR", 11L}, {"DOM_SYNTAX_ERR", 12L},
                {"DOM_INVALID_MODIFICATION_ERR", 13L}, {"DOM_NAMESPACE_ERR", 14L},
                {"DOM_INVALID_ACCESS_ERR", 15L}, {"DOM_VALIDATION_ERR", 16L},
        };
    }

    /**
     * A predefined constant's value: the core table's, else ext/curl's ({@link CurlConstants}, which Truffle PHP
     * registers beside the table), else the stream socket ones, else ext/libxml and ext/dom's constants; null when
     * unknown (names are case-sensitive).
     */
    public static Object value(String name) {
        return CORE_TABLE.get(name);
    }

    /**
     * A predefined constant's value in the engine B1 is: {@link #value}'s, else one of the extensions only B1 loads
     * (ext/openssl, ext/zlib, ext/session); null when unknown (names are case-sensitive).
     */
    public static Object b1Value(String name) {
        return B1_TABLE.get(name);
    }

    /** The deprecation message of a #[\Deprecated] predefined constant (zend_deprecated_constant), or null. */
    public static String deprecation(String name) {
        if (name.equals("FILTER_SANITIZE_STRING") || name.equals("FILTER_SANITIZE_STRIPPED")) {
            return "Constant " + name + " is deprecated since 8.1, use htmlspecialchars() instead";
        }
        if (name.equals("SID")) {
            return "Constant SID is deprecated since 8.4, as GET/POST sessions were deprecated";
        }
        return null;
    }
}
