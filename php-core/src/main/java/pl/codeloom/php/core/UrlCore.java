package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * parse_url (ext/standard/url.c's php_url_parse_ex2), parse_str (main/php_variables.c's php_default_treat_data and
 * php_register_variable_ex) and http_build_query (ext/standard/http.c's php_url_encode_hash_ex), over bytes and the
 * host's values. The shared core's: Truffle PHP's UrlFunctions and B1's URL builtins call it.
 */
public final class UrlCore {
    private UrlCore() {
    }

    public static final int SCHEME = 0;
    public static final int HOST = 1;
    public static final int PORT = 2;
    public static final int USER = 3;
    public static final int PASS = 4;
    public static final int PATH = 5;
    public static final int QUERY = 6;
    public static final int FRAGMENT = 7;
    private static final String[] COMPONENTS = {"scheme", "host", "port", "user", "pass", "path", "query",
            "fragment"};
    /** PHP_QUERY_RFC3986: rawurlencode's encoding (PHP_QUERY_RFC1738, urlencode's, is the default). */
    public static final long QUERY_RFC3986 = 2;

    // ------------------------------------------------------------------ parse_url

    /**
     * PHP_FUNCTION(parse_url) after its parameters: false for a seriously malformed URL; with a component (0..7),
     * its value or null; otherwise the components present, in php_url's order.
     */
    public static Object parseUrl(PhpHost host, byte[] url, long component) {
        Object[] parts = parse(url);
        if (parts == null) {
            return Boolean.FALSE;
        }
        if (component > -1) {
            if (component > FRAGMENT) {
                throw CoreArgs.valueError(host, "parse_url", 2, "component",
                        "must be a valid URL component identifier, " + component + " given");
            }
            Object value = parts[(int) component];
            return value == null ? host.nil() : value instanceof byte[] b ? host.string(b) : value;
        }
        Object array = host.newHash(8);
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] != null) {
                host.putOwned(array, host.string(COMPONENTS[i].getBytes(StandardCharsets.US_ASCII)),
                        parts[i] instanceof byte[] b ? host.string(b) : parts[i]);
            }
        }
        return array;
    }

    private static boolean isAlpha(int c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    /** A component: the bytes [from, to) with control characters replaced by '_' (php_replace_controlchars). */
    private static byte[] part(byte[] str, int from, int to) {
        byte[] bytes = Arrays.copyOfRange(str, from, to);
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] >= 0 && bytes[i] < 0x20 || bytes[i] == 0x7F) {
                bytes[i] = '_';
            }
        }
        return bytes;
    }

    private static int indexOf(byte[] str, int from, int to, int b) {
        for (int i = from; i < to; i++) {
            if (str[i] == b) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOf(byte[] str, int from, int to, int b) {
        for (int i = to - 1; i >= from; i--) {
            if (str[i] == b) {
                return i;
            }
        }
        return -1;
    }

    /** binary_strcspn: the first of chars in [s, e), or e. */
    private static int strcspn(byte[] str, int s, int e, String chars) {
        for (int i = 0; i < chars.length(); i++) {
            int p = indexOf(str, s, e, chars.charAt(i));
            if (p >= 0) {
                e = p;
            }
        }
        return e;
    }

    /** ZEND_STRTOL(text, 10) of a port: the value, or -1 when it has no digits or is out of 0..65535. */
    private static long portNumber(byte[] str, int from, int to) {
        int i = from;
        while (i < to && (str[i] == ' ' || str[i] >= '\t' && str[i] <= '\r')) {
            i++;
        }
        boolean negative = false;
        if (i < to && (str[i] == '+' || str[i] == '-')) {
            negative = str[i] == '-';
            i++;
        }
        int digits = i;
        long value = 0;
        while (i < to && isDigit(str[i])) {
            value = value * 10 + (str[i++] - '0');
        }
        if (i == digits) {
            return -1;
        }
        value = negative ? -value : value;
        return value >= 0 && value <= 65535 ? value : -1;
    }

    /**
     * php_url_parse_ex2: the components in COMPONENTS order (byte[], the port a Long; null where absent), or null
     * when the URL is seriously malformed.
     */
    public static Object[] parse(byte[] str) {
        Object[] ret = new Object[8];
        int ue = str.length;
        int s = 0;
        int p;
        int e = indexOf(str, 0, ue, ':');
        if (e > 0) {
            boolean schemeChars = true;
            for (p = s; p < e; p++) {
                int c = str[p];
                if (!isAlpha(c) && !isDigit(c) && c != '+' && c != '.' && c != '-') {
                    schemeChars = false;
                    break;
                }
            }
            if (!schemeChars) {
                if (e + 1 < ue && e < strcspn(str, s, ue, "?#")) {
                    return parsePort(str, ret, s, e, ue);
                } else if (s + 1 < ue && str[s] == '/' && str[s + 1] == '/') {
                    // relative-scheme URL
                    return parseHost(str, ret, s + 2, ue, false);
                }
                return justPath(str, ret, s, ue);
            }
            if (e + 1 == ue) {
                // only the scheme
                ret[SCHEME] = part(str, s, e);
                return ret;
            }
            if (str[e + 1] != '/') {
                // mailto: and the like have no '/'; a.com:80 is a host and a port
                p = e + 1;
                while (p < ue && isDigit(str[p])) {
                    p++;
                }
                if ((p == ue || str[p] == '/') && p - e < 7) {
                    return parsePort(str, ret, s, e, ue);
                }
                ret[SCHEME] = part(str, s, e);
                return justPath(str, ret, e + 1, ue);
            }
            ret[SCHEME] = part(str, s, e);
            if (e + 2 < ue && str[e + 2] == '/') {
                s = e + 3;
                if (isFile((byte[]) ret[SCHEME]) && e + 3 < ue && str[e + 3] == '/') {
                    // windows drive letters, as file:///c:/somedir/file.txt
                    if (e + 5 < ue && str[e + 5] == ':') {
                        s = e + 4;
                    }
                    return justPath(str, ret, s, ue);
                }
                return parseHost(str, ret, s, ue, false);
            }
            return justPath(str, ret, e + 1, ue);
        } else if (e == 0) {
            // no scheme; starts with a colon: look for a port
            return parsePort(str, ret, s, e, ue);
        } else if (s + 1 < ue && str[s] == '/' && str[s + 1] == '/') {
            return parseHost(str, ret, s + 2, ue, false);
        }
        return justPath(str, ret, s, ue);
    }

    /** zend_string_equals_literal_ci(scheme, "file"). */
    private static boolean isFile(byte[] scheme) {
        return scheme.length == 4 && (scheme[0] | 0x20) == 'f' && (scheme[1] | 0x20) == 'i' && (scheme[2] | 0x20) == 'l'
                && (scheme[3] | 0x20) == 'e';
    }

    /** The parse_port label: after a colon at e that may start a port. */
    private static Object[] parsePort(byte[] str, Object[] ret, int s, int e, int ue) {
        int p = e + 1;
        int pp = p;
        boolean hasPort = false;
        while (pp < ue && pp - p < 6 && isDigit(str[pp])) {
            pp++;
        }
        if (pp - p > 0 && pp - p < 6 && (pp == ue || str[pp] == '/')) {
            long value = portNumber(str, p, pp);
            if (value < 0) {
                return null;
            }
            ret[PORT] = value;
            hasPort = value != 0;
            if (s + 1 < ue && str[s] == '/' && str[s + 1] == '/') {
                s += 2;
            }
        } else if (p == pp && pp == ue) {
            return null;
        } else if (s + 1 < ue && str[s] == '/' && str[s + 1] == '/') {
            s += 2;
        } else {
            return justPath(str, ret, s, ue);
        }
        return parseHost(str, ret, s, ue, hasPort);
    }

    /** The parse_host label: user info, host and port up to the first '/', '?' or '#'. */
    private static Object[] parseHost(byte[] str, Object[] ret, int s, int ue, boolean hasPort) {
        int e = strcspn(str, s, ue, "/?#");
        int p = lastIndexOf(str, s, e, '@');
        if (p >= 0) {
            int pp = indexOf(str, s, p, ':');
            if (pp >= 0) {
                ret[USER] = part(str, s, pp);
                ret[PASS] = part(str, pp + 1, p);
            } else {
                ret[USER] = part(str, s, p);
            }
            s = p + 1;
        }
        if (s < ue && str[s] == '[' && str[e - 1] == ']') {
            // an IPv6 address: no port scan
            p = -1;
        } else {
            p = lastIndexOf(str, s, e, ':');
        }
        if (p >= 0) {
            if (!hasPort) {
                p++;
                if (e - p > 5) {
                    return null;
                } else if (e - p > 0) {
                    long value = portNumber(str, p, e);
                    if (value < 0) {
                        return null;
                    }
                    ret[PORT] = value;
                }
                p--;
            }
        } else {
            p = e;
        }
        if (p - s < 1) {
            // no host: not a URL
            return null;
        }
        ret[HOST] = part(str, s, p);
        if (e == ue) {
            return ret;
        }
        return justPath(str, ret, e, ue);
    }

    /** The just_path label: path, query and fragment. */
    private static Object[] justPath(byte[] str, Object[] ret, int s, int ue) {
        int e = ue;
        int p = indexOf(str, s, e, '#');
        if (p >= 0) {
            p++;
            ret[FRAGMENT] = part(str, p, e);
            e = p - 1;
        }
        p = indexOf(str, s, e, '?');
        if (p >= 0) {
            p++;
            ret[QUERY] = part(str, p, e);
            e = p - 1;
        }
        if (s < e || s == ue) {
            ret[PATH] = part(str, s, e);
        }
        return ret;
    }

    // ------------------------------------------------------------------ parse_str

    /**
     * parse_str($string, $result): {@link #parseQuery}'s array (owned) goes to {@code into} first, then the
     * warnings the parse raised, as php-src fills the variable before it warns (after its last variable, or with
     * display_errors off). A throw from {@code into} (the old value's destructor) is raised after them.
     */
    public static void parseStr(PhpHost host, byte[] query, Consumer<Object> into) {
        List<String> warnings = new ArrayList<>();
        Object array = parseQuery(host, query, warnings);
        RuntimeException pending = null;
        try {
            into.accept(array);
        } catch (RuntimeException ex) {
            pending = ex;
        }
        for (String warning : warnings) {
            host.warning("parse_str(): " + warning);
        }
        if (pending != null) {
            throw pending;
        }
    }

    /**
     * php_default_treat_data(PARSE_STRING, PARSE_GET) over a query, a C string (up to its first NUL), split at any
     * of arg_separator.input's characters, each "name=value" url-decoded and registered as php_register_variable_ex
     * does ("a[b][]" nests, ' ' and '.' in a base name become '_', at most max_input_nesting_level levels and
     * max_input_vars variables): a new array (owned); the warnings php-src raises meanwhile go to warnings.
     */
    public static Object parseQuery(PhpHost host, byte[] query, List<String> warnings) {
        byte[] separators = host.ini("arg_separator.input").getBytes(StandardCharsets.ISO_8859_1);
        long maxVars = atol(host.ini("max_input_vars"));
        long maxNesting = atol(host.ini("max_input_nesting_level"));
        boolean quiet = displayErrors(host.ini("display_errors"));
        Level result = new Level();
        int end = cLength(query, query.length);
        long count = 0;
        int i = 0;
        while (i < end) {
            // php_strtok_r: skip separators, then a token up to the next one
            while (i < end && contains(separators, query[i])) {
                i++;
            }
            if (i == end) {
                break;
            }
            int start = i;
            while (i < end && !contains(separators, query[i])) {
                i++;
            }
            if (++count > maxVars) {
                warnings.add("Input variables exceeded " + maxVars
                        + ". To increase the limit change max_input_vars in php.ini.");
                break;
            }
            int eq = indexOf(query, start, i, '=');
            byte[] name = StringCore.urldecode(Arrays.copyOfRange(query, start, eq >= 0 ? eq : i), true);
            byte[] value = eq >= 0 ? StringCore.urldecode(Arrays.copyOfRange(query, eq + 1, i), true) : new byte[0];
            if (!register(result, name, value, maxNesting) && !quiet) {
                warnings.add("Input variable nesting level exceeded " + maxNesting
                        + ". To increase the limit change max_input_nesting_level in php.ini.");
            }
        }
        return result.toHost(host);
    }

    private static boolean contains(byte[] set, byte b) {
        for (byte s : set) {
            if (s == b) {
                return true;
            }
        }
        return false;
    }

    /** strlen of a C string in the first length bytes. */
    private static int cLength(byte[] s, int length) {
        for (int i = 0; i < length; i++) {
            if (s[i] == 0) {
                return i;
            }
        }
        return length;
    }

    /** ZEND_STRTOL(value, 10) of a setting. */
    private static long atol(String value) {
        int i = 0;
        while (i < value.length() && Character.isWhitespace(value.charAt(i))) {
            i++;
        }
        boolean negative = i < value.length() && value.charAt(i) == '-';
        if (i < value.length() && (value.charAt(i) == '-' || value.charAt(i) == '+')) {
            i++;
        }
        long n = 0;
        for (; i < value.length() && isDigit(value.charAt(i)); i++) {
            n = n * 10 + (value.charAt(i) - '0');
        }
        return negative ? -n : n;
    }

    /** php_get_display_errors_mode(value) == 0 (display_errors off). */
    private static boolean displayErrors(String value) {
        for (String on : new String[] {"on", "yes", "true", "stderr", "stdout"}) {
            if (on.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return atol(value) != 0;
    }

    /**
     * One array of parse_str's result while it is built (a zend_array: insertion order, symtable keys, the next
     * free index); values are byte[] or Level.
     */
    private static final class Level {
        final Map<Object, Object> entries = new LinkedHashMap<>();
        long nextFree = Long.MIN_VALUE;

        /** The key a name has (ZEND_HANDLE_NUMERIC_STR_EX: a canonical decimal integer is that int). */
        static Object key(byte[] name, int from, int length) {
            Long n = integerKey(name, from, length);
            return n != null ? n : new Name(Arrays.copyOfRange(name, from, from + length));
        }

        /** _zend_handle_numeric_str_ex: no sign but '-', no leading zero, no overflow. */
        private static Long integerKey(byte[] s, int from, int length) {
            int end = from + length;
            int t = from;
            boolean negative = length > 0 && s[t] == '-';
            if (negative) {
                t++;
            }
            if (t >= end || !isDigit(s[t]) || s[t] == '0' && length > 1 || end - t > 19) {
                return null;
            }
            long value = 0;
            for (; t < end; t++) {
                if (!isDigit(s[t])) {
                    return null;
                }
                value = value * 10 + (s[t] - '0');
            }
            // 19 digits fit an unsigned long; past the signed range only -2^63 is a key
            if (value < 0 && !(negative && value == Long.MIN_VALUE)) {
                return null;
            }
            return negative ? -value : value;
        }

        void put(Object key, Object value) {
            entries.put(key, value);
            if (key instanceof Long n && n >= nextFree) {
                nextFree = n < Long.MAX_VALUE ? n + 1 : Long.MAX_VALUE;
            }
        }

        /** zend_hash_next_index_insert: false when the next index is taken (PHP_INT_MAX used). */
        boolean append(Object value) {
            long index = nextFree == Long.MIN_VALUE ? 0 : nextFree;
            if (entries.containsKey(index)) {
                return false;
            }
            put(index, value);
            return true;
        }

        Object toHost(PhpHost host) {
            Object array = host.newArray(entries.size());
            for (Map.Entry<Object, Object> entry : entries.entrySet()) {
                Object key = entry.getKey() instanceof Name name ? host.string(name.bytes()) : entry.getKey();
                Object value = entry.getValue() instanceof Level nested ? nested.toHost(host)
                        : host.string((byte[]) entry.getValue());
                host.putOwned(array, key, value);
            }
            return array;
        }
    }

    /** A string key's bytes, compared by content. */
    private record Name(byte[] bytes) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Name name && Arrays.equals(bytes, name.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }
    }

    /**
     * php_register_variable_ex into the result: the variable name is a C string (its decoded bytes up to their
     * first NUL). False when it nests deeper than the limit (its base variable is then removed).
     */
    private static boolean register(Level result, byte[] decoded, byte[] value, long maxNesting) {
        int length = cLength(decoded, decoded.length);
        // the C string, NUL-terminated: the parse writes NULs into it as php-src does
        byte[] v = Arrays.copyOf(decoded, length + 1);
        int var = 0;
        while (v[var] == ' ') {
            var++;
        }
        int p = var;
        int ip = -1;
        for (; v[p] != 0; p++) {
            if (v[p] == ' ' || v[p] == '.') {
                v[p] = '_';
            } else if (v[p] == '[') {
                ip = p;
                v[p] = 0;
                break;
            }
        }
        int varLength = p - var;
        if (varLength == 0) {
            // an empty variable name
            return true;
        }
        Level symtable = result;
        int index = var;
        int indexLength = varLength;
        if (ip >= 0) {
            int nestLevel = 0;
            while (true) {
                if (++nestLevel > maxNesting) {
                    result.entries.remove(Level.key(v, var, varLength));
                    return false;
                }
                ip++;
                int indexStart = ip;
                int newIndexLength = 0;
                if (v[ip] == ' ') {
                    ip++;
                }
                if (v[ip] == ']') {
                    indexStart = -1;
                } else {
                    int close = strchr(v, ip, ']');
                    if (close < 0) {
                        // not an index: the '[' and what follows stay in the name, ' ', '.' and '[' as '_'
                        v[indexStart - 1] = '_';
                        for (p = indexStart; v[p] != 0; p++) {
                            if (v[p] == ' ' || v[p] == '.' || v[p] == '[') {
                                v[p] = '_';
                            }
                        }
                        indexLength = index < 0 ? 0 : strlen(v, index);
                        break;
                    }
                    ip = close;
                    v[ip] = 0;
                    newIndexLength = strlen(v, indexStart);
                }
                Level element;
                if (index < 0) {
                    element = new Level();
                    if (!symtable.append(element)) {
                        return true;
                    }
                } else {
                    Object key = Level.key(v, index, indexLength);
                    Object found = symtable.entries.get(key);
                    if (found instanceof Level nested) {
                        element = nested;
                    } else {
                        element = new Level();
                        symtable.put(key, element);
                    }
                }
                symtable = element;
                index = indexStart;
                indexLength = newIndexLength;
                ip++;
                if (v[ip] == '[') {
                    v[ip] = 0;
                } else {
                    break;
                }
            }
        }
        // plain_var
        if (index < 0) {
            symtable.append(value);
        } else {
            symtable.put(Level.key(v, index, indexLength), value);
        }
        return true;
    }

    private static int strlen(byte[] s, int from) {
        int i = from;
        while (s[i] != 0) {
            i++;
        }
        return i - from;
    }

    /** strchr in a NUL-terminated buffer: the position of c from from on, or -1 at the NUL. */
    private static int strchr(byte[] s, int from, int c) {
        for (int i = from; s[i] != 0; i++) {
            if (s[i] == c) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ http_build_query

    /**
     * PHP_FUNCTION(http_build_query) after its parameters: php_url_encode_hash_ex over an array or an object (the
     * properties the calling scope may access, see {@link PhpHost#accessibleProperties}). Arrays and objects nest
     * as key[inner]; null and resources are skipped; a container already being encoded on the path is skipped
     * (GC_IS_RECURSIVE); an enum case is a scalar, its backing value. A null separator is arg_separator.output's
     * ("&amp;" when that is empty). A pure enum's case is a ValueError, and php-src encodes on regardless: each
     * further one's ValueError takes the earlier as its previous, and the newest is thrown at the end.
     */
    public static byte[] buildQuery(PhpHost host, Object data, byte[] numericPrefix, byte[] separator, long encoding) {
        if (host.isObject(data) && host.isEnum(data)) {
            throw host.error("TypeError", "http_build_query(): Argument #1 ($data) must not be an enum, "
                    + host.className(data) + " given");
        }
        if (separator == null) {
            separator = host.ini("arg_separator.output").getBytes(StandardCharsets.ISO_8859_1);
            if (separator.length == 0) {
                separator = new byte[] {'&'};
            }
        }
        ByteSink query = new ByteSink();
        Throwable[] failed = {null};
        encode(host, query, data, numericPrefix, null, separator, encoding == QUERY_RFC3986,
                Collections.newSetFromMap(new IdentityHashMap<>()), failed);
        PhpHost.propagate(failed[0]);
        return query.toByteArray();
    }

    private static final byte[] OPEN = {'%', '5', 'B'};
    private static final byte[] CLOSE = {'%', '5', 'D'};
    private static final byte[] CLOSE_OPEN = {'%', '5', 'D', '%', '5', 'B'};

    private static void encode(PhpHost host, ByteSink query, Object data, byte[] numericPrefix, byte[] keyPrefix,
                               byte[] separator, boolean raw, Set<Object> encoding, Throwable[] failed) {
        if (!encoding.add(data)) {
            return;
        }
        if (host.isArray(data)) {
            for (int p = host.first(data); p >= 0; p = host.next(data, p)) {
                Object key = host.keyAt(data, p);
                entry(host, query, key instanceof Long ? key : host.bytes(key), host.valueAt(data, p), numericPrefix,
                        keyPrefix, separator, raw, encoding, failed);
            }
        } else {
            Object[] properties = host.accessibleProperties(data);
            for (int i = 0; i < properties.length; i += 2) {
                entry(host, query, ((String) properties[i]).getBytes(StandardCharsets.ISO_8859_1),
                        host.deref(properties[i + 1]), numericPrefix, keyPrefix, separator, raw, encoding, failed);
            }
        }
        encoding.remove(data);
    }

    /** One entry: a Long key or a string key's bytes. */
    private static void entry(PhpHost host, ByteSink query, Object key, Object value, byte[] numericPrefix,
                              byte[] keyPrefix, byte[] separator, boolean raw, Set<Object> encoding,
                              Throwable[] failed) {
        if (host.isArray(value) || host.isObject(value) && !host.isEnum(value)) {
            ByteSink prefix = new ByteSink();
            if (keyPrefix != null) {
                prefix.write(keyPrefix);
            }
            if (key instanceof byte[] name) {
                prefix.write(StringCore.urlencode(name, raw));
            } else {
                if (numericPrefix != null) {
                    prefix.write(numericPrefix);
                }
                prefix.writeLong((Long) key);
            }
            prefix.write(keyPrefix != null ? CLOSE_OPEN : OPEN);
            encode(host, query, value, null, prefix.toByteArray(), separator, raw, encoding, failed);
            return;
        }
        if (host.isNull(value) || value instanceof PhpResource) {
            return;
        }
        if (query.length() > 0) {
            query.write(separator);
        }
        if (keyPrefix != null) {
            query.write(keyPrefix);
        }
        if (key instanceof byte[] name) {
            query.write(StringCore.urlencode(name, raw));
        } else {
            if (numericPrefix != null) {
                query.write(numericPrefix);
            }
            query.writeLong((Long) key);
        }
        if (keyPrefix != null) {
            query.write(CLOSE);
        }
        query.write('=');
        if (host.isObject(value)) {
            // php_url_encode_scalar of an enum case: its backing value, or the pure enum's ValueError
            Object backing = host.enumValue(value);
            if (backing == PhpHost.MISSING) {
                failed[0] = host.chained(host.error("ValueError", "Unbacked enum " + host.className(value)
                        + " cannot be converted to a string"), failed[0]);
                return;
            }
            value = backing;
        }
        if (value instanceof Boolean b) {
            query.write(b ? '1' : '0');
        } else if (value instanceof Long n) {
            query.writeLong(n);
        } else {
            // a string, or a float as zend_double_to_str spells it
            query.write(StringCore.urlencode(host.isString(value) ? host.bytes(value) : host.toBytes(value), raw));
        }
    }
}
