package pl.codeloom.php.core;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import pl.codeloom.php.core.CurlCore.Easy;

import static pl.codeloom.php.core.CurlConstants.value;
import static pl.codeloom.php.core.CurlNative.CURLE_OK;

/**
 * ext/curl's options (interface.c's _php_curl_setopt and build_mime_structure_from_hash): curl_setopt and
 * curl_setopt_array set an option by its type, as php-src's switch does; a callable option is checked when set and
 * counted while the handle keeps it ({@link PhpHost#curlCallable}).
 */
public final class CurlOptions {
    private CurlOptions() {
    }

    /** CURLOPT_RETURNTRANSFER, CURLOPT_BINARYTRANSFER and CURLOPT_SAFE_UPLOAD: PHP's own options. */
    private static final long OPT_RETURNTRANSFER = 19913;
    private static final long OPT_BINARYTRANSFER = 19914;
    private static final long OPT_SAFE_UPLOAD = -1;

    /** The kinds of option php-src's switch groups the plain ones by. */
    private static final int LONG = 1;
    private static final int STRING = 2;
    private static final int NULLABLE_STRING = 3;
    private static final int FILE_HANDLE = 4;
    private static final int SLIST = 5;
    private static final int OFF_T = 6;
    private static final int PATH = 7;
    private static final int BLOB = 8;

    /** The linked list options, by the name php-src's type error gives them. */
    private static final List<String> SLIST_NAMES = List.of("CURLOPT_HTTP200ALIASES", "CURLOPT_HTTPHEADER",
            "CURLOPT_POSTQUOTE", "CURLOPT_PREQUOTE", "CURLOPT_QUOTE", "CURLOPT_TELNETOPTIONS", "CURLOPT_MAIL_RCPT",
            "CURLOPT_RESOLVE", "CURLOPT_PROXYHEADER", "CURLOPT_CONNECT_TO");

    /** Each plain option's kind. */
    private static final Map<Long, Integer> KINDS = kinds();

    private static Map<Long, Integer> kinds() {
        Map<Long, Integer> kinds = new HashMap<>();
        add(kinds, LONG, longOptions());
        add(kinds, STRING, stringOptions());
        add(kinds, NULLABLE_STRING, "CURLOPT_CUSTOMREQUEST", "CURLOPT_FTPPORT", "CURLOPT_RANGE", "CURLOPT_FTP_ACCOUNT",
                "CURLOPT_RTSP_SESSION_ID", "CURLOPT_ACCEPT_ENCODING", "CURLOPT_DNS_INTERFACE", "CURLOPT_DNS_LOCAL_IP4",
                "CURLOPT_DNS_LOCAL_IP6", "CURLOPT_XOAUTH2_BEARER", "CURLOPT_UNIX_SOCKET_PATH", "CURLOPT_DOH_URL",
                "CURLOPT_HSTS", "CURLOPT_KRBLEVEL", "CURLOPT_USERPWD", "CURLOPT_USERNAME", "CURLOPT_PASSWORD",
                "CURLOPT_SSL_SIGNATURE_ALGORITHMS");
        add(kinds, FILE_HANDLE, "CURLOPT_FILE", "CURLOPT_INFILE", "CURLOPT_STDERR", "CURLOPT_WRITEHEADER");
        add(kinds, SLIST, SLIST_NAMES.toArray(new String[0]));
        add(kinds, OFF_T, "CURLOPT_INFILESIZE_LARGE", "CURLOPT_MAX_RECV_SPEED_LARGE", "CURLOPT_MAX_SEND_SPEED_LARGE",
                "CURLOPT_MAXFILESIZE_LARGE", "CURLOPT_TIMEVALUE_LARGE");
        // the options naming files, which open_basedir restricts
        add(kinds, PATH, "CURLOPT_COOKIEFILE", "CURLOPT_COOKIEJAR", "CURLOPT_RANDOM_FILE", "CURLOPT_SSLCERT",
                "CURLOPT_NETRC_FILE", "CURLOPT_SSH_PRIVATE_KEYFILE", "CURLOPT_SSH_PUBLIC_KEYFILE", "CURLOPT_CRLFILE",
                "CURLOPT_ISSUERCERT", "CURLOPT_SSH_KNOWNHOSTS");
        add(kinds, BLOB, "CURLOPT_ISSUERCERT_BLOB", "CURLOPT_PROXY_ISSUERCERT_BLOB", "CURLOPT_PROXY_SSLCERT_BLOB",
                "CURLOPT_PROXY_SSLKEY_BLOB", "CURLOPT_SSLCERT_BLOB", "CURLOPT_SSLKEY_BLOB", "CURLOPT_CAINFO_BLOB",
                "CURLOPT_PROXY_CAINFO_BLOB");
        return Map.copyOf(kinds);
    }

    private static void add(Map<Long, Integer> kinds, int kind, String... names) {
        for (String name : names) {
            if (kinds.put(value(name), kind) != null) {
                throw new IllegalStateException("cURL option of two kinds: " + name);
            }
        }
    }

    /** The long options of _php_curl_setopt (CURLOPT_SSL_VERIFYHOST is checked first). */
    private static String[] longOptions() {
        return new String[] {"CURLOPT_AUTOREFERER", "CURLOPT_BUFFERSIZE", "CURLOPT_CONNECTTIMEOUT",
                "CURLOPT_COOKIESESSION", "CURLOPT_CRLF", "CURLOPT_DNS_CACHE_TIMEOUT", "CURLOPT_FAILONERROR",
                "CURLOPT_FILETIME", "CURLOPT_FORBID_REUSE", "CURLOPT_FRESH_CONNECT", "CURLOPT_FTP_USE_EPRT",
                "CURLOPT_FTP_USE_EPSV", "CURLOPT_HEADER", "CURLOPT_HTTPGET", "CURLOPT_HTTPPROXYTUNNEL",
                "CURLOPT_HTTP_VERSION", "CURLOPT_INFILESIZE", "CURLOPT_LOW_SPEED_LIMIT", "CURLOPT_LOW_SPEED_TIME",
                "CURLOPT_MAXCONNECTS", "CURLOPT_MAXREDIRS", "CURLOPT_NETRC", "CURLOPT_NOBODY", "CURLOPT_NOPROGRESS",
                "CURLOPT_NOSIGNAL", "CURLOPT_PORT", "CURLOPT_POST", "CURLOPT_PROXYPORT", "CURLOPT_PROXYTYPE",
                "CURLOPT_PUT", "CURLOPT_RESUME_FROM", "CURLOPT_SSLVERSION", "CURLOPT_SSL_VERIFYPEER",
                "CURLOPT_TIMECONDITION", "CURLOPT_TIMEOUT", "CURLOPT_TIMEVALUE", "CURLOPT_TRANSFERTEXT",
                "CURLOPT_UNRESTRICTED_AUTH", "CURLOPT_UPLOAD", "CURLOPT_VERBOSE", "CURLOPT_HTTPAUTH",
                "CURLOPT_FTP_CREATE_MISSING_DIRS", "CURLOPT_PROXYAUTH", "CURLOPT_SERVER_RESPONSE_TIMEOUT",
                "CURLOPT_IPRESOLVE", "CURLOPT_MAXFILESIZE", "CURLOPT_TCP_NODELAY", "CURLOPT_FTPSSLAUTH",
                "CURLOPT_IGNORE_CONTENT_LENGTH", "CURLOPT_FTP_SKIP_PASV_IP", "CURLOPT_FTP_FILEMETHOD",
                "CURLOPT_CONNECT_ONLY", "CURLOPT_LOCALPORT", "CURLOPT_LOCALPORTRANGE", "CURLOPT_SSL_SESSIONID_CACHE",
                "CURLOPT_FTP_SSL_CCC", "CURLOPT_SSH_AUTH_TYPES", "CURLOPT_CONNECTTIMEOUT_MS",
                "CURLOPT_HTTP_CONTENT_DECODING", "CURLOPT_HTTP_TRANSFER_DECODING", "CURLOPT_TIMEOUT_MS",
                "CURLOPT_NEW_DIRECTORY_PERMS", "CURLOPT_NEW_FILE_PERMS", "CURLOPT_USE_SSL", "CURLOPT_APPEND",
                "CURLOPT_DIRLISTONLY", "CURLOPT_PROXY_TRANSFER_MODE", "CURLOPT_ADDRESS_SCOPE", "CURLOPT_CERTINFO",
                "CURLOPT_PROTOCOLS", "CURLOPT_REDIR_PROTOCOLS", "CURLOPT_SOCKS5_GSSAPI_NEC", "CURLOPT_TFTP_BLKSIZE",
                "CURLOPT_FTP_USE_PRET", "CURLOPT_RTSP_CLIENT_CSEQ", "CURLOPT_RTSP_REQUEST", "CURLOPT_RTSP_SERVER_CSEQ",
                "CURLOPT_WILDCARDMATCH", "CURLOPT_GSSAPI_DELEGATION", "CURLOPT_ACCEPTTIMEOUT_MS",
                "CURLOPT_SSL_OPTIONS", "CURLOPT_TCP_KEEPALIVE", "CURLOPT_TCP_KEEPIDLE", "CURLOPT_TCP_KEEPINTVL",
                "CURLOPT_SASL_IR", "CURLOPT_EXPECT_100_TIMEOUT_MS", "CURLOPT_SSL_ENABLE_ALPN",
                "CURLOPT_SSL_ENABLE_NPN", "CURLOPT_HEADEROPT", "CURLOPT_SSL_VERIFYSTATUS", "CURLOPT_PATH_AS_IS",
                "CURLOPT_SSL_FALSESTART", "CURLOPT_PIPEWAIT", "CURLOPT_STREAM_WEIGHT", "CURLOPT_TFTP_NO_OPTIONS",
                "CURLOPT_TCP_FASTOPEN", "CURLOPT_KEEP_SENDING_ON_ERROR", "CURLOPT_PROXY_SSL_OPTIONS",
                "CURLOPT_PROXY_SSL_VERIFYHOST", "CURLOPT_PROXY_SSL_VERIFYPEER", "CURLOPT_PROXY_SSLVERSION",
                "CURLOPT_SUPPRESS_CONNECT_HEADERS", "CURLOPT_SOCKS5_AUTH", "CURLOPT_SSH_COMPRESSION",
                "CURLOPT_HAPPY_EYEBALLS_TIMEOUT_MS", "CURLOPT_DNS_SHUFFLE_ADDRESSES", "CURLOPT_HAPROXYPROTOCOL",
                "CURLOPT_DISALLOW_USERNAME_IN_URL", "CURLOPT_UPKEEP_INTERVAL_MS", "CURLOPT_UPLOAD_BUFFERSIZE",
                "CURLOPT_HTTP09_ALLOWED", "CURLOPT_ALTSVC_CTRL", "CURLOPT_MAXAGE_CONN",
                "CURLOPT_MAIL_RCPT_ALLLOWFAILS", "CURLOPT_HSTS_CTRL", "CURLOPT_DOH_SSL_VERIFYHOST",
                "CURLOPT_DOH_SSL_VERIFYPEER", "CURLOPT_DOH_SSL_VERIFYSTATUS", "CURLOPT_MAXLIFETIME_CONN",
                "CURLOPT_MIME_OPTIONS", "CURLOPT_WS_OPTIONS", "CURLOPT_CA_CACHE_TIMEOUT", "CURLOPT_QUICK_EXIT",
                "CURLOPT_TCP_KEEPCNT", "CURLOPT_FOLLOWLOCATION"};
    }

    private static String[] stringOptions() {
        return new String[] {"CURLOPT_CAINFO", "CURLOPT_CAPATH", "CURLOPT_COOKIE", "CURLOPT_EGDSOCKET",
                "CURLOPT_INTERFACE", "CURLOPT_PROXY", "CURLOPT_PROXYUSERPWD", "CURLOPT_REFERER", "CURLOPT_SSLCERTTYPE",
                "CURLOPT_SSLENGINE", "CURLOPT_SSLENGINE_DEFAULT", "CURLOPT_SSLKEY", "CURLOPT_SSLKEYPASSWD",
                "CURLOPT_SSLKEYTYPE", "CURLOPT_SSL_CIPHER_LIST", "CURLOPT_USERAGENT", "CURLOPT_COOKIELIST",
                "CURLOPT_FTP_ALTERNATIVE_TO_USER", "CURLOPT_SSH_HOST_PUBLIC_KEY_MD5", "CURLOPT_PROXYPASSWORD",
                "CURLOPT_PROXYUSERNAME", "CURLOPT_NOPROXY", "CURLOPT_SOCKS5_GSSAPI_SERVICE", "CURLOPT_MAIL_FROM",
                "CURLOPT_RTSP_STREAM_URI", "CURLOPT_RTSP_TRANSPORT", "CURLOPT_TLSAUTH_TYPE", "CURLOPT_TLSAUTH_PASSWORD",
                "CURLOPT_TLSAUTH_USERNAME", "CURLOPT_TRANSFER_ENCODING", "CURLOPT_DNS_SERVERS", "CURLOPT_MAIL_AUTH",
                "CURLOPT_LOGIN_OPTIONS", "CURLOPT_PINNEDPUBLICKEY", "CURLOPT_PROXY_SERVICE_NAME",
                "CURLOPT_SERVICE_NAME", "CURLOPT_DEFAULT_PROTOCOL", "CURLOPT_PRE_PROXY", "CURLOPT_PROXY_CAINFO",
                "CURLOPT_PROXY_CAPATH", "CURLOPT_PROXY_CRLFILE", "CURLOPT_PROXY_KEYPASSWD",
                "CURLOPT_PROXY_PINNEDPUBLICKEY", "CURLOPT_PROXY_SSL_CIPHER_LIST", "CURLOPT_PROXY_SSLCERT",
                "CURLOPT_PROXY_SSLCERTTYPE", "CURLOPT_PROXY_SSLKEY", "CURLOPT_PROXY_SSLKEYTYPE",
                "CURLOPT_PROXY_TLSAUTH_PASSWORD", "CURLOPT_PROXY_TLSAUTH_TYPE", "CURLOPT_PROXY_TLSAUTH_USERNAME",
                "CURLOPT_ABSTRACT_UNIX_SOCKET", "CURLOPT_REQUEST_TARGET", "CURLOPT_PROXY_TLS13_CIPHERS",
                "CURLOPT_TLS13_CIPHERS", "CURLOPT_ALTSVC", "CURLOPT_SASL_AUTHZID", "CURLOPT_PROXY_ISSUERCERT",
                "CURLOPT_SSL_EC_CURVES", "CURLOPT_AWS_SIGV4", "CURLOPT_SSH_HOST_PUBLIC_KEY_SHA256",
                "CURLOPT_PROTOCOLS_STR", "CURLOPT_REDIR_PROTOCOLS_STR"};
    }

    private static final long OPT_SSL_VERIFYHOST = value("CURLOPT_SSL_VERIFYHOST");
    private static final long OPT_PROTOCOLS = value("CURLOPT_PROTOCOLS");
    private static final long OPT_REDIR_PROTOCOLS = value("CURLOPT_REDIR_PROTOCOLS");
    private static final long OPT_PROTOCOLS_STR = value("CURLOPT_PROTOCOLS_STR");
    private static final long OPT_REDIR_PROTOCOLS_STR = value("CURLOPT_REDIR_PROTOCOLS_STR");
    private static final long OPT_PRIVATE = value("CURLOPT_PRIVATE");
    private static final long OPT_URL = value("CURLOPT_URL");
    private static final long OPT_FILE = value("CURLOPT_FILE");
    private static final long OPT_INFILE = value("CURLOPT_INFILE");
    private static final long OPT_WRITEHEADER = value("CURLOPT_WRITEHEADER");
    private static final long OPT_DNS_USE_GLOBAL_CACHE = value("CURLOPT_DNS_USE_GLOBAL_CACHE");
    private static final long OPT_POSTFIELDS = value("CURLOPT_POSTFIELDS");
    private static final long OPT_POSTREDIR = value("CURLOPT_POSTREDIR");
    private static final long OPT_SHARE = value("CURLOPT_SHARE");
    private static final long REDIR_POST_ALL = value("CURL_REDIR_POST_ALL");

    /** curl_setopt. */
    public static boolean setopt(Easy ch, long option, Object value) {
        CurlCore.state(ch.host);
        return setopt(ch, option, value, false, "curl_setopt");
    }

    /** curl_setopt_array: each option in turn, false at the first that fails. */
    public static boolean setoptArray(Easy ch, Object options) {
        PhpHost host = ch.host;
        CurlCore.state(host);
        for (int p = host.first(options); p >= 0; p = host.next(options, p)) {
            if (!(host.keyAt(options, p) instanceof Long option)) {
                throw host.error("ValueError", "curl_setopt_array(): Argument #2 ($options) contains an invalid cURL "
                        + "option");
            }
            if (!setopt(ch, option, host.valueAt(options, p), true, "curl_setopt_array")) {
                return false;
            }
        }
        return true;
    }

    private static boolean truth(PhpHost host, Object value) {
        return CoreArgs.truth(host, value);
    }

    /**
     * _php_curl_setopt: an option set by its type, as interface.c's switch; arrayConfig is curl_setopt_array's,
     * whose errors name its options argument.
     */
    private static boolean setopt(Easy ch, long option, Object value, boolean arrayConfig, String function) {
        PhpHost host = ch.host;
        MemorySegment cp = ch.cp();
        int id = (int) option;
        int error = CURLE_OK;
        if (option == CurlNative.OPT_WRITEFUNCTION || option == CurlNative.OPT_HEADERFUNCTION
                || option == CurlNative.OPT_READFUNCTION) {
            return userHandler(ch, option, value, arrayConfig, function);
        }
        if (isCallable(option)) {
            callable(ch, option, value, arrayConfig, function);
        } else if (option == OPT_SSL_VERIFYHOST && host.toLong(value) == 1) {
            host.notice(function + "(): CURLOPT_SSL_VERIFYHOST no longer accepts the value 1, value 2 will be used "
                    + "instead");
            error = CurlNative.setoptLong(cp, id, 2);
        } else if (option == OPT_SSL_VERIFYHOST || kind(option) == LONG) {
            long lval = host.toLong(value);
            if ((option == OPT_PROTOCOLS || option == OPT_REDIR_PROTOCOLS) && openBasedir(host)
                    && (lval & CurlNative.PROTO_FILE) != 0) {
                host.warning(function + "(): CURLPROTO_FILE cannot be activated when an open_basedir is set");
                return false;
            }
            error = CurlNative.setoptLong(cp, id, lval);
        } else if (option == OPT_SAFE_UPLOAD) {
            if (!truth(host, value)) {
                throw host.error("ValueError", function + "(): Disabling safe uploads is no longer supported");
            }
        } else if (kind(option) == STRING) {
            byte[] string = host.toBytes(value);
            if ((option == OPT_PROTOCOLS_STR || option == OPT_REDIR_PROTOCOLS_STR) && openBasedir(host)
                    && (containsIgnoreCase(string, "file") || containsIgnoreCase(string, "all"))) {
                host.warning(function + "(): The FILE protocol cannot be activated when an open_basedir is set");
                return false;
            }
            return optionString(ch, id, string, function);
        } else if (kind(option) == NULLABLE_STRING) {
            if (!host.isNull(value)) {
                return optionString(ch, id, host.toBytes(value), function);
            }
            error = CurlNative.setoptPointer(cp, id, MemorySegment.NULL);
        } else if (option == OPT_PRIVATE) {
            Object old = ch.privateData;
            ch.privateData = host.retained(value);
            if (old != CoreValues.MISSING) {
                host.release(old);
            }
            return true;
        } else if (option == OPT_URL) {
            return url(ch, host.toBytes(value), function);
        } else if (kind(option) == FILE_HANDLE) {
            return fileHandleOption(ch, option, value, function);
        } else if (kind(option) == SLIST) {
            Boolean result = slistOption(ch, option, value, function);
            if (result != null) {
                return result;
            }
            error = ch.errNo;
        } else if (option == OPT_BINARYTRANSFER || option == OPT_DNS_USE_GLOBAL_CACHE) {
            // do nothing, just backward compatibility
        } else if (option == OPT_POSTFIELDS) {
            if (host.isArray(value)) {
                if (host.size(value) != 0) {
                    return buildMimeStructure(ch, value, function);
                }
                // no need to build the mime structure for empty hashtables (curl/curl#6455)
                CurlNative.setoptPointer(cp, CurlNative.OPT_POSTFIELDS, ch.state.empty());
                error = CurlNative.setoptLong(cp, CurlNative.OPT_POSTFIELDSIZE, 0);
            } else {
                byte[] string = host.toBytes(value);
                // with curl 7.17.0 and later, we can use COPYPOSTFIELDS, but we have to provide size before
                CurlNative.setoptLong(cp, CurlNative.OPT_POSTFIELDSIZE, string.length);
                try (Arena arena = Arena.ofConfined()) {
                    error = CurlNative.setoptPointer(cp, CurlNative.OPT_COPYPOSTFIELDS,
                            CurlNative.cString(arena, string));
                }
            }
        } else if (option == OPT_RETURNTRANSFER) {
            ch.write.method = truth(host, value) ? CurlCore.RETURN : CurlCore.STDOUT;
        } else if (kind(option) == OFF_T) {
            error = CurlNative.setoptOffT(cp, id, host.toLong(value));
        } else if (option == OPT_POSTREDIR) {
            error = CurlNative.setoptLong(cp, id, host.toLong(value) & REDIR_POST_ALL);
        } else if (kind(option) == PATH) {
            byte[] path = host.toBytes(value);
            if (path.length > 0 && !host.curlAllowedPath(path, function)) {
                return false;
            }
            return optionString(ch, id, path, function);
        } else if (option == CurlCore.INFO_HEADER_OUT) {
            headerOut(ch, value);
        } else if (option == OPT_SHARE) {
            if (host.internal(value) instanceof CurlShare.Share sh) {
                CurlNative.setoptPointer(cp, CurlNative.OPT_SHARE, sh.share);
                Object old = ch.shareObject;
                ch.shareObject = host.retained(value);
                host.release(old);
            }
        } else if (kind(option) == BLOB) {
            byte[] blob = host.toBytes(value);
            try (Arena arena = Arena.ofConfined()) {
                // struct curl_blob {data, len, flags}, copied by libcurl (CURL_BLOB_COPY)
                MemorySegment stblob = arena.allocate(24, 8);
                stblob.set(CurlNative.PTR, 0, CurlNative.bytes(arena, blob));
                stblob.set(ValueLayout.JAVA_LONG, 8, blob.length);
                stblob.set(ValueLayout.JAVA_INT, 16, CurlNative.BLOB_COPY);
                error = CurlNative.setoptPointer(cp, id, stblob);
            }
        } else {
            ch.errNo = CurlNative.CURLE_UNKNOWN_OPTION;
            throw host.error("ValueError", function + "(): Argument #2 ($" + (arrayConfig ? "options" : "option")
                    + ") " + (arrayConfig ? "must contain only valid cURL options" : "is not a valid cURL option"));
        }
        ch.errNo = error;
        return error == CURLE_OK;
    }

    private static int kind(long option) {
        Integer kind = KINDS.get(option);
        return kind == null ? 0 : kind;
    }

    private static boolean isCallable(long option) {
        return option == CurlNative.OPT_PROGRESSFUNCTION || option == CurlNative.OPT_XFERINFOFUNCTION
                || option == CurlNative.OPT_FNMATCH_FUNCTION || option == CurlNative.OPT_DEBUGFUNCTION
                || option == CurlNative.OPT_PREREQFUNCTION || option == CurlNative.OPT_SSH_HOSTKEYFUNCTION;
    }

    /** CURLINFO_HEADER_OUT as an option: curl_debug keeps the request headers. */
    private static void headerOut(Easy ch, Object value) {
        if (ch.debug != null) {
            throw ch.host.error("ValueError", "CURLINFO_HEADER_OUT option must not be set when the "
                    + "CURLOPT_DEBUGFUNCTION option is set");
        }
        MemorySegment cp = ch.cp();
        if (truth(ch.host, value)) {
            CurlNative.setoptPointer(cp, CurlNative.OPT_DEBUGFUNCTION, ch.stub(CurlUpcalls.DEBUG));
            CurlNative.setoptPointer(cp, CurlNative.OPT_DEBUGDATA, ch.userdata());
            CurlNative.setoptLong(cp, CurlNative.OPT_VERBOSE, 1);
        } else {
            CurlNative.setoptPointer(cp, CurlNative.OPT_DEBUGFUNCTION, MemorySegment.NULL);
            CurlNative.setoptPointer(cp, CurlNative.OPT_DEBUGDATA, MemorySegment.NULL);
            CurlNative.setoptLong(cp, CurlNative.OPT_VERBOSE, 0);
        }
    }

    // ------------------------------------------------------------------ callables

    /**
     * php_curl_set_callable_handler's check of a callable option's value: the callable, counted
     * (zend_is_callable_ex + zend_fcc_addref, no PHP code runs), null for null, or the TypeError with php-src's
     * reason, which {@link #replaced} raises.
     */
    static Object check(PhpHost host, Object value, String message) {
        if (host.isNull(value)) {
            return null;
        }
        Object checked = host.curlCallable(value);
        if (checked instanceof CurlCore.Callback) {
            return checked;
        }
        return host.error("TypeError", message + checked);
    }

    /** The start of a callable option's TypeError: "f(): Argument #3 ($value) must be a valid callback for option X, ". */
    private static String invalid(boolean arrayConfig, String function, String name) {
        return function + "(): Argument #" + (arrayConfig ? 2 : 3) + " ($" + (arrayConfig ? "options" : "value")
                + ") must be a valid callback for option " + name + ", ";
    }

    /**
     * The old callable given up once the new one is in its place (zend_fcc_dtor: its object's destructor may run).
     * A destructor's exception goes on; else the TypeError of a value that isn't callable (php-src raises it only
     * without one pending).
     */
    static void replaced(Easy ch, CurlCore.Callback old, Object checked) {
        Throwable pending = ch.release(old, null);
        if (pending == null && checked instanceof RuntimeException typeError) {
            pending = typeError;
        }
        PhpHost.propagate(pending);
    }

    private static CurlCore.Callback callback(Object checked) {
        return checked instanceof CurlCore.Callback callback ? callback : null;
    }

    /** HANDLE_CURL_OPTION_CALLABLE_PHP_CURL_USER: CURLOPT_WRITEFUNCTION, CURLOPT_HEADERFUNCTION, CURLOPT_READFUNCTION. */
    private static boolean userHandler(Easy ch, long option, Object value, boolean arrayConfig, String function) {
        Object checked;
        CurlCore.Callback old;
        if (option == CurlNative.OPT_READFUNCTION) {
            checked = check(ch.host, value, invalid(arrayConfig, function, "CURLOPT_READFUNCTION"));
            old = ch.read.fcc;
            ch.read.fcc = callback(checked);
            ch.read.method = ch.read.fcc != null ? CurlCore.USER : CurlCore.DIRECT;
        } else {
            boolean header = option == CurlNative.OPT_HEADERFUNCTION;
            checked = check(ch.host, value, invalid(arrayConfig, function,
                    header ? "CURLOPT_HEADERFUNCTION" : "CURLOPT_WRITEFUNCTION"));
            CurlCore.Write handler = header ? ch.writeHeader : ch.write;
            old = handler.fcc;
            handler.fcc = callback(checked);
            handler.method = handler.fcc != null ? CurlCore.USER : header ? CurlCore.IGNORE : CurlCore.STDOUT;
        }
        if (checked instanceof CurlCore.Callback) {
            ch.errNo = CURLE_OK;
        }
        replaced(ch, old, checked);
        return true;
    }

    /** HANDLE_CURL_OPTION_CALLABLE: the callable, with libcurl's function and data set to this handle's. */
    private static void callable(Easy ch, long option, Object value, boolean arrayConfig, String function) {
        int kind;
        int functionOption;
        int dataOption;
        String name;
        if (option == CurlNative.OPT_PROGRESSFUNCTION) {
            kind = CurlUpcalls.PROGRESS;
            functionOption = CurlNative.OPT_PROGRESSFUNCTION;
            dataOption = CurlNative.OPT_PROGRESSDATA;
            name = "CURLOPT_PROGRESSFUNCTION";
        } else if (option == CurlNative.OPT_XFERINFOFUNCTION) {
            kind = CurlUpcalls.XFERINFO;
            functionOption = CurlNative.OPT_XFERINFOFUNCTION;
            dataOption = CurlNative.OPT_XFERINFODATA;
            name = "CURLOPT_XFERINFOFUNCTION";
        } else if (option == CurlNative.OPT_FNMATCH_FUNCTION) {
            kind = CurlUpcalls.FNMATCH;
            functionOption = CurlNative.OPT_FNMATCH_FUNCTION;
            dataOption = CurlNative.OPT_FNMATCH_DATA;
            name = "CURLOPT_FNMATCH_FUNCTION";
        } else if (option == CurlNative.OPT_DEBUGFUNCTION) {
            kind = CurlUpcalls.DEBUG;
            functionOption = CurlNative.OPT_DEBUGFUNCTION;
            dataOption = CurlNative.OPT_DEBUGDATA;
            name = "CURLOPT_DEBUGFUNCTION";
        } else if (option == CurlNative.OPT_PREREQFUNCTION) {
            kind = CurlUpcalls.PREREQ;
            functionOption = CurlNative.OPT_PREREQFUNCTION;
            dataOption = CurlNative.OPT_PREREQDATA;
            name = "CURLOPT_PREREQFUNCTION";
        } else {
            kind = CurlUpcalls.SSH_HOSTKEY;
            functionOption = CurlNative.OPT_SSH_HOSTKEYFUNCTION;
            dataOption = CurlNative.OPT_SSH_HOSTKEYDATA;
            name = "CURLOPT_SSH_HOSTKEYFUNCTION";
        }
        Object checked = check(ch.host, value, invalid(arrayConfig, function, name));
        CurlCore.Callback old = ch.callback(kind);
        ch.callback(kind, callback(checked));
        if (!(checked instanceof RuntimeException)) {
            CurlNative.setoptPointer(ch.cp(), functionOption, ch.stub(kind));
            CurlNative.setoptPointer(ch.cp(), dataOption, ch.userdata());
        }
        replaced(ch, old, checked);
    }

    // ------------------------------------------------------------------ strings, URLs, lists, streams

    /** php_curl_option_str: a string option without NUL bytes. */
    private static boolean optionString(Easy ch, int option, byte[] value, String function) {
        if (hasNul(value)) {
            throw ch.host.error("ValueError", function + "(): cURL option must not contain any null bytes");
        }
        int error = CurlNative.setoptString(ch.cp(), option, value);
        ch.errNo = error;
        return error == CURLE_OK;
    }

    /** php_curl_option_url: CURLOPT_URL, with file:// disabled under open_basedir. */
    static boolean url(Easy ch, byte[] url, String function) {
        if (openBasedir(ch.host)) {
            CurlNative.setoptLong(ch.cp(), CurlNative.OPT_PROTOCOLS, CurlNative.PROTO_ALL & ~CurlNative.PROTO_FILE);
        }
        return optionString(ch, CurlNative.OPT_URL, url, function);
    }

    private static boolean hasNul(byte[] bytes) {
        for (byte b : bytes) {
            if (b == 0) {
                return true;
            }
        }
        return false;
    }

    /** PG(open_basedir) set and not empty. */
    private static boolean openBasedir(PhpHost host) {
        String value = host.ini("open_basedir");
        return value != null && !value.isEmpty();
    }

    private static boolean containsIgnoreCase(byte[] haystack, String needle) {
        return Ascii.lower(new String(haystack, StandardCharsets.ISO_8859_1)).contains(needle);
    }

    /** The linked list options: the list built from the array's strings; null when set (errNo tells). */
    private static Boolean slistOption(Easy ch, long option, Object value, String function) {
        PhpHost host = ch.host;
        if (!host.isArray(value)) {
            String name = null;
            for (String candidate : SLIST_NAMES) {
                if (value(candidate) == option) {
                    name = candidate;
                }
            }
            throw host.error("TypeError", function + "(): The " + name + " option must have an array value");
        }
        MemorySegment slist = MemorySegment.NULL;
        for (int p = host.first(value); p >= 0; p = host.next(value, p)) {
            byte[] entry;
            try {
                entry = host.toBytes(host.valueAt(value, p));
            } catch (RuntimeException | Error e) {
                CurlNative.slistFreeAll(slist);
                throw e;
            }
            MemorySegment appended = CurlNative.slistAppend(slist, entry);
            if (appended.equals(MemorySegment.NULL)) {
                CurlNative.slistFreeAll(slist);
                host.warning(function + "(): Could not build curl_slist");
                return false;
            }
            slist = appended;
        }
        MemorySegment old = null;
        CurlCore.ToFree toFree = ch.nat.toFree;
        if (!slist.equals(MemorySegment.NULL)) {
            if (toFree.clones == 1) {
                old = toFree.slist.put(option, slist);
            } else {
                toFree.slist.put(new Object(), slist);
            }
        }
        ch.errNo = CurlNative.setoptPointer(ch.cp(), (int) option, slist);
        // the list replaced goes once libcurl points at the new one; one a running transfer may still read (set
        // from its callback) stays until the handle is freed, as a clone's do
        if (old != null) {
            if (ch.state.running()) {
                toFree.slist.put(new Object(), old);
            } else {
                CurlNative.slistFreeAll(old);
            }
        }
        return null;
    }

    /** The file handle options: a PHP stream curl writes to or reads from, or null for the default. */
    private static boolean fileHandleOption(Easy ch, long option, Object value, String function) {
        PhpHost host = ch.host;
        PhpResource what = null;
        CurlStream stream = null;
        if (!host.isNull(value)) {
            if (!(value instanceof PhpResource resource)) {
                throw host.error("TypeError", function + "(): supplied argument is not a valid File-Handle resource");
            }
            stream = resource.isClosed() ? null : host.curlStream(resource);
            if (stream == null) {
                throw host.error("TypeError", function + "(): supplied resource is not a valid File-Handle resource");
            }
            // php_stream_cast(PHP_STREAM_AS_STDIO) makes a FILE* of any stream but a directory
            if (stream.directory()) {
                host.warning(function + "(): Cannot represent a stream of type dir as a STDIO FILE*");
                return false;
            }
            what = resource;
        }
        boolean writable = stream != null && stream.writable();
        int error = CURLE_OK;
        if (option == OPT_FILE || option == OPT_WRITEHEADER) {
            CurlCore.Write handler = option == OPT_FILE ? ch.write : ch.writeHeader;
            if (what != null && !writable) {
                throw host.error("ValueError", function + "(): The provided file handle must be writable");
            }
            Object old = handler.stream;
            handler.stream = (PhpResource) host.retained(what);
            handler.target = stream;
            handler.method = what != null ? CurlCore.FILE : option == OPT_FILE ? CurlCore.STDOUT : CurlCore.IGNORE;
            host.release(old);
        } else if (option == OPT_INFILE) {
            Object old = ch.read.stream;
            ch.read.stream = (PhpResource) host.retained(what);
            ch.read.source = stream;
            host.release(old);
        } else {
            if (what != null && !writable) {
                throw host.error("ValueError", function + "(): The provided file handle must be writable");
            }
            MemorySegment fp = MemorySegment.NULL;
            CurlStream.Stdio file = null;
            if (what != null) {
                file = stream.stdio();
                if (file == null) {
                    throw host.error("Error", function + "(): CURLOPT_STDERR is not supported on this platform: it "
                            + "needs glibc's fopencookie to give libcurl a FILE* over a PHP stream");
                }
                fp = file.fp();
            }
            Object old = ch.stdErr;
            ch.stdErr = (PhpResource) host.retained(what);
            error = CurlNative.setoptPointer(ch.cp(), CurlNative.OPT_STDERR, fp);
            ch.nat.closeStderr();
            ch.nat.stderr = file == null ? null : new CurlCore.Stderr(file);
            host.release(old);
        }
        ch.errNo = error;
        return error == CURLE_OK;
    }

    // ------------------------------------------------------------------ CURLOPT_POSTFIELDS with an array

    /**
     * build_mime_structure_from_hash: one part per field; CURLFile parts read their file through the mime callbacks,
     * CURLStringFile parts are their data.
     */
    static boolean buildMimeStructure(Easy ch, Object postfields, String function) {
        PhpHost host = ch.host;
        MemorySegment mime = CurlNative.mimeInit(ch.cp());
        if (mime.equals(MemorySegment.NULL)) {
            return false;
        }
        int error;
        try {
            error = addParts(ch, mime, postfields, function);
        } catch (RuntimeException | Error e) {
            CurlNative.mimeFree(mime);
            throw e;
        }
        if (error < 0) {
            CurlNative.mimeFree(mime);
            return false;
        }
        ch.errNo = error;
        if (error != CURLE_OK) {
            CurlNative.mimeFree(mime);
            return false;
        }
        CurlCore.ToFree toFree = ch.nat.toFree;
        List<MemorySegment> replaced = List.of();
        if (toFree.clones == 1 && !ch.state.running()) {
            replaced = new ArrayList<>(toFree.post);
            toFree.post.clear();
        }
        toFree.post.add(mime);
        error = CurlNative.setoptPointer(ch.cp(), CurlNative.OPT_MIMEPOST, mime);
        // the structures replaced go once libcurl points at the new one (curl_mime_free detaches each from the
        // handle); while a transfer runs (set from its callback) they stay until the handle is freed, as a clone's do
        for (MemorySegment old : replaced) {
            CurlNative.mimeFree(old);
        }
        ch.errNo = error;
        return error == CURLE_OK;
    }

    /** The parts of the fields: libcurl's error, or -1 for php-src's FAILURE without one (out_string). */
    private static int addParts(Easy ch, MemorySegment mime, Object postfields, String function) {
        PhpHost host = ch.host;
        int error = CURLE_OK;
        for (int p = host.first(postfields); p >= 0; p = host.next(postfields, p)) {
            Object keyValue = host.keyAt(postfields, p);
            byte[] key = keyValue instanceof Long n ? Long.toString(n).getBytes(StandardCharsets.US_ASCII)
                    : host.bytes(keyValue);
            Object current = host.valueAt(postfields, p);
            if (host.isObject(current) && host.instanceOf(current, "curlfile")) {
                int fileError = fileField(ch, mime, postfields, key, current, function);
                if (fileError < 0) {
                    return -1;
                }
                if (fileError != CURLE_OK) {
                    error = fileError;
                }
            } else if (host.isObject(current) && host.instanceOf(current, "curlstringfile")) {
                // new-style file upload from string
                byte[] filename = host.toBytes(host.curlProperty(current, "postname"));
                byte[] type = host.toBytes(host.curlProperty(current, "mime"));
                byte[] data = host.toBytes(host.curlProperty(current, "data"));
                keepPostfields(ch, postfields);
                MemorySegment part = CurlNative.mimeAddpart(mime);
                if (part.equals(MemorySegment.NULL)) {
                    return -1;
                }
                int formError;
                if ((formError = CurlNative.mimeString(CurlNative.Library.MIME_NAME, part, key)) != CURLE_OK
                        || (formError = CurlNative.mimeData(part, data)) != CURLE_OK
                        || (formError = CurlNative.mimeString(CurlNative.Library.MIME_FILENAME, part, filename))
                        != CURLE_OK
                        || (formError = CurlNative.mimeString(CurlNative.Library.MIME_TYPE, part, type)) != CURLE_OK) {
                    error = formError;
                }
            } else if (host.isArray(current)) {
                for (int q = host.first(current); q >= 0; q = host.next(current, q)) {
                    addSimpleField(host, mime, key, host.valueAt(current, q));
                }
            } else {
                addSimpleField(host, mime, key, current);
            }
        }
        return error;
    }

    /** A CURLFile part (new-style file upload): libcurl's error, or -1 for FAILURE. */
    private static int fileField(Easy ch, MemorySegment mime, Object postfields, byte[] key, Object file,
                                 String function) {
        PhpHost host = ch.host;
        Object name = host.curlProperty(file, "name");
        if (!host.isString(name)) {
            host.warning(function + "(): Invalid filename for key " + new String(key, StandardCharsets.UTF_8));
            return CURLE_OK;
        }
        byte[] filename = host.bytes(name).clone();
        if (!host.curlAllowedPath(filename, function)) {
            return -1;
        }
        byte[] type = nonEmptyString(host, host.curlProperty(file, "mime"));
        byte[] postname = nonEmptyString(host, host.curlProperty(file, "postname"));
        keepPostfields(ch, postfields);
        CurlStream stream = host.curlOpen(filename);
        long filesize = stream == null ? -1 : stream.size();
        MemorySegment part = CurlNative.mimeAddpart(mime);
        if (part.equals(MemorySegment.NULL)) {
            if (stream != null) {
                stream.close();
            }
            return -1;
        }
        CurlState state = ch.state;
        CurlCore.MimeSource source = new CurlCore.MimeSource(state.nextId(), host, filename, stream);
        state.register(source);
        ch.nat.toFree.stream.add(source);
        int formError;
        if ((formError = CurlNative.mimeString(CurlNative.Library.MIME_NAME, part, key)) != CURLE_OK
                || (formError = CurlNative.mimeDataCallback(part, filesize, ch.stub(CurlUpcalls.MIME_READ),
                stream != null ? ch.stub(CurlUpcalls.MIME_SEEK) : MemorySegment.NULL, ch.stub(CurlUpcalls.MIME_FREE),
                state.userdata(source.id).address())) != CURLE_OK
                || (formError = CurlNative.mimeString(CurlNative.Library.MIME_FILENAME, part,
                postname != null ? postname : filename)) != CURLE_OK
                || (formError = CurlNative.mimeString(CurlNative.Library.MIME_TYPE, part,
                type != null ? type : "application/octet-stream".getBytes(StandardCharsets.US_ASCII))) != CURLE_OK) {
            return formError;
        }
        return CURLE_OK;
    }

    /** add_simple_field: a part named key whose data is the value as a string (its error unchecked, as php-src). */
    private static void addSimpleField(PhpHost host, MemorySegment mime, byte[] key, Object value) {
        byte[] postval = host.toBytes(value);
        MemorySegment part = CurlNative.mimeAddpart(mime);
        if (part.equals(MemorySegment.NULL)) {
            return;
        }
        if (CurlNative.mimeString(CurlNative.Library.MIME_NAME, part, key) == CURLE_OK) {
            CurlNative.mimeData(part, postval);
        }
    }

    /** ZVAL_COPY(&ch->postfields): the array with files, kept to rebuild the structure in a copy. */
    private static void keepPostfields(Easy ch, Object postfields) {
        Object old = ch.postfields;
        if (old != postfields) {
            ch.postfields = ch.host.retained(postfields);
            if (old != CoreValues.MISSING) {
                ch.host.release(old);
            }
        }
    }

    private static byte[] nonEmptyString(PhpHost host, Object value) {
        return host.isString(value) && host.bytes(value).length > 0 ? host.bytes(value) : null;
    }
}
