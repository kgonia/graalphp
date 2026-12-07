package pl.codeloom.php.ir;

import java.util.Set;

/**
 * The B1 level's engine constants it has no value for: the names the reference php-cli (PHP 8.5.13,
 * {@code get_defined_constants(true)}) registers for the extensions B1 registers (extension_loaded() is true),
 * less the ones {@link pl.codeloom.php.core.CoreConstants} gives a value. A unit reading one is declined, and
 * define()/defined()/constant() of one stop the request: B1 cannot answer for them. Every other name is not
 * predefined in the engine B1 is (an extension B1 does not register defines none of its constants, as in a
 * php-cli built without it), so a script may define it: WordPress's MB_IN_BYTES, gd's IMG_AVIF.
 * Namespaced names are stored with the namespace folded, as zend_register_constant stores them.
 */
public final class UnmodeledConstants {
    private UnmodeledConstants() {
    }

    /** By extension (the labels ending in ':' are not names). */
    private static final String NAMES = """
            Core:
            ZEND_VM_KIND PHP_BUILD_DATE PHP_BUILD_PROVIDER DEFAULT_INCLUDE_PATH
            PEAR_INSTALL_DIR PEAR_EXTENSION_DIR PHP_EXTENSION_DIR PHP_PREFIX PHP_BINDIR PHP_SBINDIR PHP_MANDIR
            PHP_LIBDIR PHP_DATADIR PHP_SYSCONFDIR PHP_LOCALSTATEDIR PHP_CONFIG_FILE_PATH PHP_CONFIG_FILE_SCAN_DIR
            PHP_CLI_PROCESS_TITLE STDIN STDOUT STDERR
            pcre:
            PCRE_VERSION PCRE_VERSION_MAJOR PCRE_VERSION_MINOR PCRE_JIT_SUPPORT
            hash:
            MHASH_CRC32 MHASH_MD5 MHASH_SHA1 MHASH_HAVAL256 MHASH_RIPEMD160 MHASH_TIGER MHASH_GOST MHASH_CRC32B
            MHASH_HAVAL224 MHASH_HAVAL192 MHASH_HAVAL160 MHASH_HAVAL128 MHASH_TIGER128 MHASH_TIGER160 MHASH_MD4
            MHASH_SHA256 MHASH_ADLER32 MHASH_SHA224 MHASH_SHA512 MHASH_SHA384 MHASH_WHIRLPOOL MHASH_RIPEMD128
            MHASH_RIPEMD256 MHASH_RIPEMD320 MHASH_SNEFRU256 MHASH_MD2 MHASH_FNV132 MHASH_FNV1A32 MHASH_FNV164
            MHASH_FNV1A64 MHASH_JOAAT MHASH_CRC32C MHASH_MURMUR3A MHASH_MURMUR3C MHASH_MURMUR3F MHASH_XXH32
            MHASH_XXH64 MHASH_XXH3 MHASH_XXH128
            mbstring:
            MB_ONIGURUMA_VERSION
            standard:
            ASSERT_ACTIVE ASSERT_CALLBACK ASSERT_BAIL ASSERT_WARNING ASSERT_EXCEPTION
            FILE_TEXT FILE_BINARY
            random:
            MT_RAND_PHP
            dom:
            dom\\INDEX_SIZE_ERR dom\\STRING_SIZE_ERR dom\\HIERARCHY_REQUEST_ERR dom\\WRONG_DOCUMENT_ERR
            dom\\INVALID_CHARACTER_ERR dom\\NO_DATA_ALLOWED_ERR dom\\NO_MODIFICATION_ALLOWED_ERR dom\\NOT_FOUND_ERR
            dom\\NOT_SUPPORTED_ERR dom\\INUSE_ATTRIBUTE_ERR dom\\INVALID_STATE_ERR dom\\SYNTAX_ERR
            dom\\INVALID_MODIFICATION_ERR dom\\NAMESPACE_ERR dom\\VALIDATION_ERR dom\\HTML_NO_DEFAULT_NS
            mysqli:
            MYSQLI_STORE_RESULT_COPY_DATA MYSQLI_NO_DATA MYSQLI_DATA_TRUNCATED MYSQLI_SERVER_QUERY_NO_GOOD_INDEX_USED
            MYSQLI_SERVER_QUERY_NO_INDEX_USED MYSQLI_SERVER_QUERY_WAS_SLOW MYSQLI_SERVER_PS_OUT_PARAMS
            MYSQLI_REFRESH_GRANT MYSQLI_REFRESH_LOG MYSQLI_REFRESH_TABLES MYSQLI_REFRESH_HOSTS MYSQLI_REFRESH_STATUS
            MYSQLI_REFRESH_THREADS MYSQLI_REFRESH_REPLICA MYSQLI_REFRESH_SLAVE MYSQLI_REFRESH_MASTER
            MYSQLI_REFRESH_BACKUP_LOG MYSQLI_IS_MARIADB
            """;

    private static final Set<String> SET = parse();

    private static Set<String> parse() {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (String token : NAMES.trim().split("\\s+")) {
            if (!token.endsWith(":")) {
                names.add(token);
            }
        }
        return Set.copyOf(names);
    }

    /** Whether PHP predefines {@code name} (case-sensitive, namespace folded) in a way B1 does not model. */
    public static boolean contains(String name) {
        return SET.contains(name);
    }

    /** The names, for tests. */
    public static Set<String> names() {
        return SET;
    }
}
