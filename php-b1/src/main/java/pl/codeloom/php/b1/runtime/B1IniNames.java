package pl.codeloom.php.b1.runtime;

import java.util.Set;

/**
 * The settings the reference php-cli (PHP 8.5.13, {@code ini_get_all()}) has for the engine and the extensions B1
 * registers (W5-7: zlib, openssl and session too). ini_get() of any other name is false, as in PHP (a setting of an
 * extension B1 does not register, such as soap.*, does not exist in the engine B1 is); B1 stops on one of these it
 * does not model.
 */
final class B1IniNames {
    private B1IniNames() {
    }

    private static final String NAMES = """
            allow_url_fopen allow_url_include arg_separator.input arg_separator.output assert.active assert.bail
            assert.callback assert.exception assert.warning auto_append_file auto_detect_line_endings auto_globals_jit
            auto_prepend_file browscap curl.cainfo date.default_latitude date.default_longitude date.sunrise_zenith
            date.sunset_zenith date.timezone default_charset default_mimetype default_socket_timeout disable_functions
            display_errors display_startup_errors doc_root docref_ext docref_root enable_dl enable_post_data_reading
            error_append_string error_log error_log_mode error_prepend_string error_reporting expose_php extension_dir
            fatal_error_backtraces fiber.stack_size file_uploads filter.default filter.default_flags from hard_timeout
            highlight.comment highlight.default highlight.html highlight.keyword highlight.string html_errors
            ignore_repeated_errors ignore_repeated_source ignore_user_abort implicit_flush include_path input_encoding
            internal_encoding log_errors mail.add_x_header mail.cr_lf_mode mail.force_extra_parameters mail.log
            mail.mixed_lf_and_crlf max_execution_time max_file_uploads max_input_nesting_level max_input_time
            max_input_vars max_memory_limit max_multipart_body_parts mbstring.detect_order
            mbstring.encoding_translation mbstring.http_input mbstring.http_output mbstring.http_output_conv_mimetypes
            mbstring.internal_encoding mbstring.language mbstring.regex_retry_limit mbstring.regex_stack_limit
            mbstring.strict_detection mbstring.substitute_character memory_hard_limit_percent memory_limit
            mysqli.allow_local_infile mysqli.allow_persistent mysqli.default_host mysqli.default_port
            mysqli.default_pw mysqli.default_socket mysqli.default_user mysqli.local_infile_directory mysqli.max_links
            mysqli.max_persistent mysqli.rollback_on_cached_plink mysqlnd.collect_memory_statistics
            mysqlnd.collect_statistics mysqlnd.debug mysqlnd.log_mask mysqlnd.mempool_default_size
            mysqlnd.net_cmd_buffer_size mysqlnd.net_read_buffer_size mysqlnd.net_read_timeout
            mysqlnd.sha256_server_public_key mysqlnd.trace_alloc open_basedir output_buffering output_encoding
            output_handler pcre.backtrack_limit pcre.jit pcre.recursion_limit post_max_size precision
            realpath_cache_size realpath_cache_ttl register_argc_argv report_memleaks report_zend_debug request_order
            sendmail_from sendmail_path serialize_precision short_open_tag SMTP smtp_port sys_temp_dir syslog.facility
            syslog.filter syslog.ident unserialize_callback_func unserialize_max_depth upload_max_filesize
            upload_tmp_dir url_rewriter.hosts url_rewriter.tags user_agent user_dir user_ini.cache_ttl
            user_ini.filename variables_order xmlrpc_error_number xmlrpc_errors zend.assertions zend.detect_unicode
            zend.enable_gc zend.exception_ignore_args zend.exception_string_param_max_len zend.max_allowed_stack_size
            zend.multibyte zend.reserved_stack_size zend.script_encoding zend.signal_check
            openssl.cafile openssl.capath openssl.libctx
            zlib.output_compression zlib.output_compression_level zlib.output_handler
            session.auto_start session.cache_expire session.cache_limiter session.cookie_domain
            session.cookie_httponly session.cookie_lifetime session.cookie_partitioned session.cookie_path
            session.cookie_samesite session.cookie_secure session.gc_divisor session.gc_maxlifetime
            session.gc_probability session.lazy_write session.name session.referer_check session.save_handler
            session.save_path session.serialize_handler session.sid_bits_per_character session.sid_length
            session.upload_progress.cleanup session.upload_progress.enabled session.upload_progress.freq
            session.upload_progress.min_freq session.upload_progress.name session.upload_progress.prefix
            session.use_cookies session.use_only_cookies session.use_strict_mode session.use_trans_sid
            """;

    private static final Set<String> SET = Set.of(NAMES.trim().split("\\s+"));

    /** Whether PHP has the setting (names are case-sensitive). */
    static boolean known(String name) {
        return SET.contains(name);
    }
}
