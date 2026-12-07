package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/**
 * ext/standard's functions of the process and the request's C-library state, shared by both backends: strtok()
 * (BG(strtok_string), BG(strtok_last)), setlocale() on glibc with the locales the reference image has, settype()'s
 * type names, php_uname() and getenv(). A request's state is its own ({@link State} in {@link CoreState}).
 */
public final class SystemCore {
    private SystemCore() {
    }

    /** glibc's categories, LC_CTYPE 0 to LC_IDENTIFICATION 12 (LC_ALL is 6). */
    private static final String[] CATEGORIES = {"LC_CTYPE", "LC_NUMERIC", "LC_TIME", "LC_COLLATE", "LC_MONETARY",
        "LC_MESSAGES", null, "LC_PAPER", "LC_NAME", "LC_ADDRESS", "LC_TELEPHONE", "LC_MEASUREMENT", "LC_IDENTIFICATION"};
    private static final int LC_ALL = 6;
    /** The locales at startup: LC_CTYPE is C.UTF-8 (zend_reset_lc_ctype_locale), the others C. */
    private static final String[] STARTUP = {"C.UTF-8", "C", "C", "C", "C", "C", "", "C", "C", "C", "C", "C", "C"};

    /** A request's strtok() position and setlocale() locales; php-src resets both when a request ends. */
    public static final class State {
        private byte[] strtok;
        private int strtokLast;
        private final String[] locales = STARTUP.clone();

        /** A new request's: no string to tokenize, the startup locales. */
        public void reset() {
            strtok = null;
            System.arraycopy(STARTUP, 0, locales, 0, STARTUP.length);
        }

        /** The locale a category (LC_CTYPE 0, LC_NUMERIC 1, ...) is set to. */
        public String locale(int category) {
            return locales[category];
        }
        public String[] localeSnapshot() { return locales.clone(); }
        public void restoreLocales(String[] saved) { System.arraycopy(saved, 0, locales, 0, Math.min(saved.length, locales.length)); }
    }

    // ------------------------------------------------------------------ strtok

    /**
     * strtok($string, $token) starts over on string; strtok($token) (string null) goes on with the request's last
     * one. False at the end of the string, and with php-src's warning when nothing was started.
     */
    public static Object strtok(PhpHost host, byte[] string, byte[] token) {
        State s = host.state().system;
        if (string != null) {
            s.strtok = string;
            s.strtokLast = 0;
        }
        if (s.strtok == null) {
            host.warning("strtok(): Both arguments must be provided when starting tokenization");
            return Boolean.FALSE;
        }
        byte[] str = s.strtok;
        int p = s.strtokLast;
        int pe = str.length;
        if (p >= pe) {
            return Boolean.FALSE;
        }
        boolean[] table = new boolean[256];
        for (byte b : token) {
            table[b & 0xFF] = true;
        }
        int skipped = 0;
        while (table[str[p] & 0xFF]) {
            if (++p >= pe) {
                s.strtok = null;
                return Boolean.FALSE;
            }
            skipped++;
        }
        while (++p < pe) {
            if (table[str[p] & 0xFF]) {
                break;
            }
        }
        int start = s.strtokLast + skipped;
        s.strtokLast = p + 1;
        return host.string(str, start, p - start);
    }

    // ------------------------------------------------------------------ setlocale

    /**
     * setlocale(int $category, $locales, ...$rest): every locale argument converted first (an array, a string or
     * null; a TypeError for anything else), then tried in turn, an array's elements in order; the first locale the
     * category takes is the result (try_setlocale_str), false when none.
     */
    public static Object setlocale(PhpHost host, long category, Object[] locales) {
        byte[][] names = new byte[locales.length][];
        for (int i = 0; i < locales.length; i++) {
            Object locale = locales[i];
            if (host.isArray(locale) || host.isNull(locale)) {
                continue;
            }
            // zend_parse_arg_str with null allowed: a string, or (weakly) a scalar or a Stringable
            boolean string = host.isString(locale);
            if (!string && (host.strictTypes() || !(locale instanceof Long || locale instanceof Double
                    || locale instanceof Boolean || host.isObject(locale) && host.hasToString(locale)))) {
                throw typeError(host, i, locale);
            }
            names[i] = string ? host.bytes(locale) : host.toBytes(locale);
        }
        for (int i = 0; i < locales.length; i++) {
            Object locale = locales[i];
            if (host.isArray(locale)) {
                for (int p = host.first(locale); p >= 0; p = host.next(locale, p)) {
                    String result = trySetlocale(host, category, host.toBytes(host.valueAt(locale, p)));
                    if (result != null) {
                        return host.string(result.getBytes(StandardCharsets.ISO_8859_1));
                    }
                }
                continue;
            }
            String result = trySetlocale(host, category, host.isNull(locale) ? new byte[0] : names[i]);
            if (result != null) {
                return host.string(result.getBytes(StandardCharsets.ISO_8859_1));
            }
        }
        return Boolean.FALSE;
    }

    private static RuntimeException typeError(PhpHost host, int i, Object value) {
        return host.error("TypeError", "setlocale(): Argument #" + (i + 2) + (i == 0 ? " ($locales)" : "")
                + " must be of type array|string|null, " + CoreArgs.valueName(host, value) + " given");
    }

    /**
     * try_setlocale_str on glibc with the locales the reference image has (C, POSIX, C.UTF-8): "0" queries the
     * category; the locale's name, or null if the category or the locale doesn't exist.
     */
    private static String trySetlocale(PhpHost host, long category, byte[] bytes) {
        String name = new String(bytes, StandardCharsets.ISO_8859_1);
        if (!name.equals("0") && name.length() >= 255) {
            host.warning("setlocale(): Specified locale name is too long");
            return null;
        }
        String[] locales = host.state().system.locales;
        if (category < 0 || category >= locales.length) {
            return null;
        }
        int cat = (int) category;
        if (!name.equals("0")) {
            String[] chosen = new String[locales.length];
            for (int c = 0; c < locales.length; c++) {
                if (c == LC_ALL || cat != LC_ALL && c != cat) {
                    continue;
                }
                String wanted = name;
                if (wanted.isEmpty()) {
                    // the environment: LC_ALL, then the category's variable, then LANG
                    Map<String, String> environment = host.environment();
                    for (String variable : new String[] {"LC_ALL", CATEGORIES[c], "LANG"}) {
                        String value = environment.get(variable);
                        if (value != null && !value.isEmpty()) {
                            wanted = value;
                            break;
                        }
                    }
                    wanted = wanted.isEmpty() ? "C" : wanted;
                }
                if (wanted.equals("POSIX") || wanted.equals("C")) {
                    chosen[c] = "C";
                } else if (wanted.matches("C\\.(?i:utf-?8)")) {
                    chosen[c] = wanted;
                } else {
                    return null;
                }
            }
            for (int c = 0; c < locales.length; c++) {
                if (chosen[c] != null) {
                    locales[c] = chosen[c];
                }
            }
        }
        if (cat != LC_ALL) {
            return locales[cat];
        }
        boolean same = true;
        StringBuilder composite = new StringBuilder();
        for (int c = 0; c < locales.length; c++) {
            if (c != LC_ALL) {
                same &= locales[c].equals(locales[0]);
                composite.append(c == 0 ? "" : ";").append(CATEGORIES[c]).append('=').append(locales[c]);
            }
        }
        return same ? locales[0] : composite.toString();
    }

    // ------------------------------------------------------------------ settype, php_uname, getenv

    /** settype()'s target types. */
    public static final int INT = 0, FLOAT = 1, STRING = 2, ARRAY = 3, OBJECT = 4, BOOL = 5, NULL = 6;

    /**
     * settype()'s $type (case-insensitive): int/integer, float/double, string, array, object, bool/boolean, null;
     * "resource" and anything else are php-src's ValueErrors.
     */
    public static int settypeTarget(PhpHost host, byte[] type) {
        switch (Ascii.lower(new String(type, StandardCharsets.ISO_8859_1))) {
            case "int", "integer":
                return INT;
            case "float", "double":
                return FLOAT;
            case "string":
                return STRING;
            case "array":
                return ARRAY;
            case "object":
                return OBJECT;
            case "bool", "boolean":
                return BOOL;
            case "null":
                return NULL;
            case "resource":
                throw host.error("ValueError", "Cannot convert to resource type");
            default:
                throw CoreArgs.valueError(host, "settype", 2, "type", "must be a valid type");
        }
    }

    /** php_uname($mode): one of "amnrsv" (php-src's ValueErrors otherwise), from uname(2) as Linux reports it. */
    public static byte[] uname(PhpHost host, byte[] mode) {
        if (mode.length != 1) {
            throw CoreArgs.valueError(host, "php_uname", 1, "mode", "must be a single character");
        }
        char m = (char) (mode[0] & 0xFF);
        if ("amnrsv".indexOf(m) < 0) {
            throw CoreArgs.valueError(host, "php_uname", 1, "mode",
                    "must be one of \"a\", \"m\", \"n\", \"r\", \"s\", or \"v\"");
        }
        String[] fields = new String[5];
        String[] files = {"ostype", "hostname", "osrelease", "version"};
        for (int i = 0; i < 4; i++) {
            try {
                fields[i] = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/sys/kernel/" + files[i])).strip();
            } catch (java.io.IOException | RuntimeException e) {
                fields[i] = i == 0 ? "Linux" : "";
            }
        }
        String arch = System.getProperty("os.arch");
        fields[4] = arch.equals("amd64") ? "x86_64" : arch;
        String result = switch (m) {
            case 's' -> fields[0];
            case 'n' -> fields[1];
            case 'r' -> fields[2];
            case 'v' -> fields[3];
            case 'm' -> fields[4];
            default -> String.join(" ", fields);
        };
        return result.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * getenv(?string $name = null, bool $local_only = false): a variable's value, false when unset; without a name
     * every variable, sorted by name.
     */
    public static Object getenv(PhpHost host, byte[] name) {
        Map<String, String> environment = host.environment();
        if (name == null) {
            Object all = host.newHash(environment.size());
            for (Map.Entry<String, String> variable : new TreeMap<>(environment).entrySet()) {
                host.putOwned(all, host.string(variable.getKey().getBytes(StandardCharsets.UTF_8)),
                        host.string(variable.getValue().getBytes(StandardCharsets.UTF_8)));
            }
            return all;
        }
        String value = environment.get(new String(name, StandardCharsets.UTF_8));
        return value == null ? Boolean.FALSE : host.string(value.getBytes(StandardCharsets.UTF_8));
    }
}
