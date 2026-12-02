package pl.codeloom.php.core;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.List;
import pl.codeloom.php.core.CurlCore.Easy;

import static pl.codeloom.php.core.CurlConstants.value;
import static pl.codeloom.php.core.CurlNative.CURLE_OK;

/** ext/curl's curl_getinfo and curl_version (interface.c): libcurl's answers as PHP arrays and values. */
public final class CurlInfo {
    private CurlInfo() {
    }

    private static final int INFO_CONTENT_TYPE = (int) value("CURLINFO_CONTENT_TYPE");
    private static final int INFO_CERTINFO = (int) value("CURLINFO_CERTINFO");
    private static final int INFO_PRIVATE = (int) value("CURLINFO_PRIVATE");

    /**
     * curl_getinfo's array: each key and its CURLINFO, in php-src's order (request_header is the handle's own;
     * content_type and certinfo have their own forms).
     */
    private static final List<String> FIELDS = List.of(
            "url", "CURLINFO_EFFECTIVE_URL", "content_type", "CURLINFO_CONTENT_TYPE",
            "http_code", "CURLINFO_HTTP_CODE", "header_size", "CURLINFO_HEADER_SIZE",
            "request_size", "CURLINFO_REQUEST_SIZE", "filetime", "CURLINFO_FILETIME",
            "ssl_verify_result", "CURLINFO_SSL_VERIFYRESULT", "redirect_count", "CURLINFO_REDIRECT_COUNT",
            "total_time", "CURLINFO_TOTAL_TIME", "namelookup_time", "CURLINFO_NAMELOOKUP_TIME",
            "connect_time", "CURLINFO_CONNECT_TIME", "pretransfer_time", "CURLINFO_PRETRANSFER_TIME",
            "size_upload", "CURLINFO_SIZE_UPLOAD", "size_download", "CURLINFO_SIZE_DOWNLOAD",
            "speed_download", "CURLINFO_SPEED_DOWNLOAD", "speed_upload", "CURLINFO_SPEED_UPLOAD",
            "download_content_length", "CURLINFO_CONTENT_LENGTH_DOWNLOAD",
            "upload_content_length", "CURLINFO_CONTENT_LENGTH_UPLOAD",
            "starttransfer_time", "CURLINFO_STARTTRANSFER_TIME", "redirect_time", "CURLINFO_REDIRECT_TIME",
            "redirect_url", "CURLINFO_REDIRECT_URL", "primary_ip", "CURLINFO_PRIMARY_IP",
            "certinfo", "CURLINFO_CERTINFO", "primary_port", "CURLINFO_PRIMARY_PORT",
            "local_ip", "CURLINFO_LOCAL_IP", "local_port", "CURLINFO_LOCAL_PORT",
            "http_version", "CURLINFO_HTTP_VERSION", "protocol", "CURLINFO_PROTOCOL",
            "ssl_verifyresult", "CURLINFO_PROXY_SSL_VERIFYRESULT", "scheme", "CURLINFO_SCHEME",
            "appconnect_time_us", "CURLINFO_APPCONNECT_TIME_T", "queue_time_us", "CURLINFO_QUEUE_TIME_T",
            "connect_time_us", "CURLINFO_CONNECT_TIME_T", "namelookup_time_us", "CURLINFO_NAMELOOKUP_TIME_T",
            "pretransfer_time_us", "CURLINFO_PRETRANSFER_TIME_T", "redirect_time_us", "CURLINFO_REDIRECT_TIME_T",
            "starttransfer_time_us", "CURLINFO_STARTTRANSFER_TIME_T",
            "posttransfer_time_us", "CURLINFO_POSTTRANSFER_TIME_T", "total_time_us", "CURLINFO_TOTAL_TIME_T",
            "request_header", "", "effective_method", "CURLINFO_EFFECTIVE_METHOD",
            "capath", "CURLINFO_CAPATH", "cainfo", "CURLINFO_CAINFO", "used_proxy", "CURLINFO_USED_PROXY",
            "httpauth_used", "CURLINFO_HTTPAUTH_USED", "proxyauth_used", "CURLINFO_PROXYAUTH_USED",
            "conn_id", "CURLINFO_CONN_ID");

    private static Object key(PhpHost host, String name) {
        return host.string(name.getBytes(StandardCharsets.US_ASCII));
    }

    /** curl_getinfo: every value as an array (option null), or one option's value; false when libcurl has none. */
    public static Object getinfo(Easy ch, Long option) {
        PhpHost host = ch.host;
        CurlCore.state(host);
        MemorySegment cp = ch.cp();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment into = arena.allocate(8, 8);
            if (option == null) {
                return all(ch, cp, into);
            }
            long requested = option;
            if (requested == CurlCore.INFO_HEADER_OUT) {
                return ch.headerOut != null ? host.string(ch.headerOut) : Boolean.FALSE;
            }
            if (requested == INFO_CERTINFO) {
                if (CurlNative.getinfo(cp, INFO_CERTINFO, into) != CURLE_OK) {
                    return Boolean.FALSE;
                }
                return certinfo(host, into.get(CurlNative.PTR, 0));
            }
            if (requested == INFO_PRIVATE) {
                return ch.privateData != CoreValues.MISSING ? host.retained(ch.privateData) : Boolean.FALSE;
            }
            int id = (int) requested;
            switch (id & CurlNative.INFO_TYPEMASK) {
                case CurlNative.INFO_STRING, CurlNative.INFO_LONG, CurlNative.INFO_DOUBLE, CurlNative.INFO_OFF_T -> {
                    if (CurlNative.getinfo(cp, id, into) != CURLE_OK) {
                        return Boolean.FALSE;
                    }
                    Object result = infoValue(host, id, into);
                    return result == null ? Boolean.FALSE : result;
                }
                case CurlNative.INFO_SLIST -> {
                    if (CurlNative.getinfo(cp, id, into) != CURLE_OK) {
                        return Boolean.FALSE;
                    }
                    MemorySegment slist = into.get(CurlNative.PTR, 0);
                    List<byte[]> entries = CurlNative.slistStrings(slist);
                    CurlNative.slistFreeAll(slist);
                    Object result = host.newArray(entries.size());
                    for (byte[] entry : entries) {
                        host.appendOwned(result, host.string(entry));
                    }
                    return result;
                }
                default -> {
                    return Boolean.FALSE;
                }
            }
        }
    }

    /** curl_getinfo without an option: the keys libcurl answers, in php-src's order. */
    private static Object all(Easy ch, MemorySegment cp, MemorySegment into) {
        PhpHost host = ch.host;
        Object info = host.newHash(FIELDS.size() / 2);
        for (int i = 0; i < FIELDS.size(); i += 2) {
            String name = FIELDS.get(i);
            String constant = FIELDS.get(i + 1);
            if (constant.isEmpty()) {
                if (ch.headerOut != null) {
                    host.putOwned(info, key(host, name), host.string(ch.headerOut));
                }
                continue;
            }
            int id = (int) value(constant);
            into.fill((byte) 0);
            if (CurlNative.getinfo(cp, id, into) != CURLE_OK) {
                continue;
            }
            Object fieldValue;
            if (id == INFO_CERTINFO) {
                fieldValue = certinfo(host, into.get(CurlNative.PTR, 0));
            } else {
                fieldValue = infoValue(host, id, into);
                if (fieldValue == null) {
                    // CAAS gives "" for a NULL string; content_type is null then
                    fieldValue = id == INFO_CONTENT_TYPE ? host.nil() : host.string(new byte[0]);
                }
            }
            host.putOwned(info, key(host, name), fieldValue);
        }
        return info;
    }

    /** A CURLINFO's value from getinfo's out-parameter by its type; null for a NULL string. */
    private static Object infoValue(PhpHost host, int id, MemorySegment into) {
        return switch (id & CurlNative.INFO_TYPEMASK) {
            case CurlNative.INFO_STRING -> {
                byte[] string = CurlNative.cBytes(into.get(CurlNative.PTR, 0));
                yield string == null ? null : host.string(string);
            }
            case CurlNative.INFO_LONG -> CurlNative.readLong(into);
            case CurlNative.INFO_DOUBLE -> into.get(ValueLayout.JAVA_DOUBLE, 0);
            default -> into.get(ValueLayout.JAVA_LONG, 0);
        };
    }

    /** create_certinfo: per certificate, its "key:value" lines as an array (owned). */
    private static Object certinfo(PhpHost host, MemorySegment pointer) {
        Object list = host.newArray(0);
        if (pointer.equals(MemorySegment.NULL)) {
            return list;
        }
        MemorySegment ci = pointer.reinterpret(16);
        int count = ci.get(ValueLayout.JAVA_INT, 0);
        MemorySegment certs = ci.get(CurlNative.PTR, 8).reinterpret(8L * count);
        for (int i = 0; i < count; i++) {
            Object certhash = host.newHash(8);
            for (byte[] line : CurlNative.slistStrings(certs.get(CurlNative.PTR, 8L * i))) {
                // the key is what precedes ':' in the first 63 bytes
                int limit = Math.min(line.length, 63);
                int colon = -1;
                for (int j = 0; j < limit; j++) {
                    if (line[j] == ':') {
                        colon = j;
                        break;
                    }
                }
                if (colon < 0) {
                    host.warning("curl_getinfo(): Could not extract hash key from certificate info");
                    continue;
                }
                host.putOwned(certhash, host.string(line, 0, colon),
                        host.string(line, colon + 1, line.length - colon - 1));
            }
            host.appendOwned(list, certhash);
        }
        return list;
    }

    /** curl_version's feature_list: its name, then the CURL_VERSION_ bit. */
    private static final List<String> FEATURES = List.of("AsynchDNS", "CURL_VERSION_ASYNCHDNS", "CharConv",
            "CURL_VERSION_CONV", "Debug", "CURL_VERSION_DEBUG", "GSS-Negotiate", "CURL_VERSION_GSSNEGOTIATE", "IDN",
            "CURL_VERSION_IDN", "IPv6", "CURL_VERSION_IPV6", "krb4", "CURL_VERSION_KERBEROS4", "Largefile",
            "CURL_VERSION_LARGEFILE", "libz", "CURL_VERSION_LIBZ", "NTLM", "CURL_VERSION_NTLM", "NTLMWB",
            "CURL_VERSION_NTLM_WB", "SPNEGO", "CURL_VERSION_SPNEGO", "SSL", "CURL_VERSION_SSL", "SSPI",
            "CURL_VERSION_SSPI", "TLS-SRP", "CURL_VERSION_TLSAUTH_SRP", "HTTP2", "CURL_VERSION_HTTP2", "GSSAPI",
            "CURL_VERSION_GSSAPI", "KERBEROS5", "CURL_VERSION_KERBEROS5", "UNIX_SOCKETS", "CURL_VERSION_UNIX_SOCKETS",
            "PSL", "CURL_VERSION_PSL", "HTTPS_PROXY", "CURL_VERSION_HTTPS_PROXY", "MULTI_SSL",
            "CURL_VERSION_MULTI_SSL", "BROTLI", "CURL_VERSION_BROTLI", "ALTSVC", "CURL_VERSION_ALTSVC", "HTTP3",
            "CURL_VERSION_HTTP3", "UNICODE", "CURL_VERSION_UNICODE", "ZSTD", "CURL_VERSION_ZSTD", "HSTS",
            "CURL_VERSION_HSTS", "GSASL", "CURL_VERSION_GSASL");

    /** curl_version: libcurl's curl_version_info_data as an array (owned), or false. */
    public static Object version(PhpHost host) {
        MemorySegment d = CurlNative.versionInfo();
        if (d == null) {
            return Boolean.FALSE;
        }
        Object result = host.newHash(20);
        int age = d.get(ValueLayout.JAVA_INT, CurlNative.VERSION_AGE);
        int features = d.get(ValueLayout.JAVA_INT, CurlNative.VERSION_FEATURES);
        host.putOwned(result, key(host, "version_number"), (long) d.get(ValueLayout.JAVA_INT, CurlNative.VERSION_NUM));
        host.putOwned(result, key(host, "age"), (long) age);
        host.putOwned(result, key(host, "features"), (long) features);
        Object featureList = host.newHash(FEATURES.size() / 2);
        for (int i = 0; i < FEATURES.size(); i += 2) {
            host.putOwned(featureList, key(host, FEATURES.get(i)), (features & value(FEATURES.get(i + 1))) != 0);
        }
        host.putOwned(result, key(host, "feature_list"), featureList);
        host.putOwned(result, key(host, "ssl_version_number"),
                CurlNative.readLong(d.asSlice(CurlNative.VERSION_SSL_VERSION_NUM)));
        host.putOwned(result, key(host, "version"), versionString(host, d, CurlNative.VERSION_VERSION));
        host.putOwned(result, key(host, "host"), versionString(host, d, CurlNative.VERSION_HOST));
        host.putOwned(result, key(host, "ssl_version"), versionString(host, d, CurlNative.VERSION_SSL_VERSION));
        host.putOwned(result, key(host, "libz_version"), versionString(host, d, CurlNative.VERSION_LIBZ_VERSION));
        Object protocols = host.newArray(32);
        MemorySegment list = d.get(CurlNative.PTR, CurlNative.VERSION_PROTOCOLS).reinterpret(Long.MAX_VALUE);
        for (long i = 0; ; i += 8) {
            MemorySegment protocol = list.get(CurlNative.PTR, i);
            if (protocol.equals(MemorySegment.NULL)) {
                break;
            }
            host.appendOwned(protocols, host.string(CurlNative.cBytes(protocol)));
        }
        host.putOwned(result, key(host, "protocols"), protocols);
        if (age >= 1) {
            host.putOwned(result, key(host, "ares"), versionString(host, d, CurlNative.VERSION_ARES));
            host.putOwned(result, key(host, "ares_num"), (long) d.get(ValueLayout.JAVA_INT, CurlNative.VERSION_ARES_NUM));
        }
        if (age >= 2) {
            host.putOwned(result, key(host, "libidn"), versionString(host, d, CurlNative.VERSION_LIBIDN));
        }
        if (age >= 3) {
            host.putOwned(result, key(host, "iconv_ver_num"),
                    (long) d.get(ValueLayout.JAVA_INT, CurlNative.VERSION_ICONV_VER_NUM));
            host.putOwned(result, key(host, "libssh_version"), versionString(host, d, CurlNative.VERSION_LIBSSH_VERSION));
        }
        if (age >= 4) {
            host.putOwned(result, key(host, "brotli_ver_num"),
                    (long) d.get(ValueLayout.JAVA_INT, CurlNative.VERSION_BROTLI_VER_NUM));
            host.putOwned(result, key(host, "brotli_version"), versionString(host, d, CurlNative.VERSION_BROTLI_VERSION));
        }
        return result;
    }

    /** CAAS: the string field, "" for NULL. */
    private static Object versionString(PhpHost host, MemorySegment d, long offset) {
        byte[] string = CurlNative.cBytes(d.get(CurlNative.PTR, offset));
        return host.string(string == null ? new byte[0] : string);
    }
}
