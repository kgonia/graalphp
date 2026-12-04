package pl.codeloom.php.core;

import pl.codeloom.php.ir.PhpNumericString;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * ext/filter for both runtimes: a Truffle-free port of php-src's filter.c (filter_var(), filter_input() and their
 * array forms), logical_filters.c (the FILTER_VALIDATE_* filters), sanitizing_filters.c (FILTER_SANITIZE_*,
 * FILTER_UNSAFE_RAW) and callback_filter.c, over {@link PhpHost}.
 */
public final class FilterCore {
    private FilterCore() {
    }

    // filter_private.h's flags
    public static final long REQUIRE_ARRAY = 0x1000000L;
    public static final long REQUIRE_SCALAR = 0x2000000L;
    public static final long FORCE_ARRAY = 0x4000000L;
    public static final long NULL_ON_FAILURE = 0x8000000L;
    public static final long THROW_ON_FAILURE = 0x10000000L;
    public static final long FLAG_ALLOW_OCTAL = 0x0001L;
    public static final long FLAG_ALLOW_HEX = 0x0002L;
    public static final long FLAG_STRIP_LOW = 0x0004L;
    public static final long FLAG_STRIP_HIGH = 0x0008L;
    public static final long FLAG_ENCODE_LOW = 0x0010L;
    public static final long FLAG_ENCODE_HIGH = 0x0020L;
    public static final long FLAG_ENCODE_AMP = 0x0040L;
    public static final long FLAG_NO_ENCODE_QUOTES = 0x0080L;
    public static final long FLAG_EMPTY_STRING_NULL = 0x0100L;
    public static final long FLAG_STRIP_BACKTICK = 0x0200L;
    public static final long FLAG_ALLOW_FRACTION = 0x1000L;
    public static final long FLAG_ALLOW_THOUSAND = 0x2000L;
    public static final long FLAG_ALLOW_SCIENTIFIC = 0x4000L;
    public static final long FLAG_PATH_REQUIRED = 0x040000L;
    public static final long FLAG_QUERY_REQUIRED = 0x080000L;
    public static final long FLAG_IPV4 = 0x00100000L;
    public static final long FLAG_IPV6 = 0x00200000L;
    public static final long FLAG_NO_RES_RANGE = 0x00400000L;
    public static final long FLAG_NO_PRIV_RANGE = 0x00800000L;
    public static final long FLAG_GLOBAL_RANGE = 0x20000000L;
    public static final long FLAG_HOSTNAME = 0x100000L;
    public static final long FLAG_EMAIL_UNICODE = 0x100000L;

    // the filter ids
    public static final long VALIDATE_INT = 0x0101L;
    public static final long VALIDATE_BOOL = 0x0102L;
    public static final long VALIDATE_FLOAT = 0x0103L;
    public static final long VALIDATE_REGEXP = 0x0110L;
    public static final long VALIDATE_URL = 0x0111L;
    public static final long VALIDATE_EMAIL = 0x0112L;
    public static final long VALIDATE_IP = 0x0113L;
    public static final long VALIDATE_MAC = 0x0114L;
    public static final long VALIDATE_DOMAIN = 0x0115L;
    private static final long VALIDATE_ALL = 0x0100L;
    private static final long VALIDATE_LAST = 0x0115L;
    public static final long DEFAULT = 0x0204L;
    public static final long SANITIZE_STRING = 0x0201L;
    public static final long SANITIZE_ENCODED = 0x0202L;
    public static final long SANITIZE_SPECIAL_CHARS = 0x0203L;
    public static final long SANITIZE_EMAIL = 0x0205L;
    public static final long SANITIZE_URL = 0x0206L;
    public static final long SANITIZE_NUMBER_INT = 0x0207L;
    public static final long SANITIZE_NUMBER_FLOAT = 0x0208L;
    public static final long SANITIZE_FULL_SPECIAL_CHARS = 0x020aL;
    public static final long SANITIZE_ADD_SLASHES = 0x020bL;
    private static final long SANITIZE_ALL = 0x0200L;
    private static final long SANITIZE_LAST = 0x020bL;
    public static final long CALLBACK = 0x0400L;

    // the INPUT_* sources: main/php_variables.h's PARSE_*
    public static final long INPUT_POST = 0L;
    public static final long INPUT_GET = 1L;
    public static final long INPUT_COOKIE = 2L;
    public static final long INPUT_ENV = 4L;
    public static final long INPUT_SERVER = 5L;

    public static final String FAILED_EXCEPTION = "Filter\\FilterFailedException";
    public static final String BASE_EXCEPTION = "Filter\\FilterException";

    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final byte[] OPTIONS_BYTES = "options".getBytes(StandardCharsets.US_ASCII);

    /** Per-request host strings for option keys and e-mail regexes (made on first use, no static host values). */
    public static final class State {
        private Object empty;
        private Object keyDefault;
        private Object keyFilter;
        private Object keyOptions;
        private Object keyFlags;
        private Object keyDecimal;
        private Object keyMaxRange;
        private Object keyMinRange;
        private Object keyRegexp;
        private Object keySeparator;
        private Object keyThousand;
        private Object keyUriParserClass;
        private Object emailPattern;
        private Object emailUnicodePattern;

        Object empty(PhpHost host) {
            if (empty == null) {
                empty = host.string(EMPTY_BYTES);
            }
            return empty;
        }

        Object keyDefault(PhpHost host) {
            if (keyDefault == null) {
                keyDefault = ascii(host, "default");
            }
            return keyDefault;
        }

        Object keyFilter(PhpHost host) {
            if (keyFilter == null) {
                keyFilter = ascii(host, "filter");
            }
            return keyFilter;
        }

        Object keyOptions(PhpHost host) {
            if (keyOptions == null) {
                keyOptions = ascii(host, "options");
            }
            return keyOptions;
        }

        Object keyFlags(PhpHost host) {
            if (keyFlags == null) {
                keyFlags = ascii(host, "flags");
            }
            return keyFlags;
        }

        Object keyDecimal(PhpHost host) {
            if (keyDecimal == null) {
                keyDecimal = ascii(host, "decimal");
            }
            return keyDecimal;
        }

        Object keyMaxRange(PhpHost host) {
            if (keyMaxRange == null) {
                keyMaxRange = ascii(host, "max_range");
            }
            return keyMaxRange;
        }

        Object keyMinRange(PhpHost host) {
            if (keyMinRange == null) {
                keyMinRange = ascii(host, "min_range");
            }
            return keyMinRange;
        }

        Object keyRegexp(PhpHost host) {
            if (keyRegexp == null) {
                keyRegexp = ascii(host, "regexp");
            }
            return keyRegexp;
        }

        Object keySeparator(PhpHost host) {
            if (keySeparator == null) {
                keySeparator = ascii(host, "separator");
            }
            return keySeparator;
        }

        Object keyThousand(PhpHost host) {
            if (keyThousand == null) {
                keyThousand = ascii(host, "thousand");
            }
            return keyThousand;
        }

        Object keyUriParserClass(PhpHost host) {
            if (keyUriParserClass == null) {
                keyUriParserClass = ascii(host, "uri_parser_class");
            }
            return keyUriParserClass;
        }

        Object email(PhpHost host, boolean unicode) {
            if (unicode) {
                if (emailUnicodePattern == null) {
                    emailUnicodePattern = ascii(host, EMAIL_UNICODE_PATTERN);
                }
                return emailUnicodePattern;
            }
            if (emailPattern == null) {
                emailPattern = ascii(host, EMAIL_PATTERN);
            }
            return emailPattern;
        }

        private static Object ascii(PhpHost host, String text) {
            return host.string(text.getBytes(StandardCharsets.US_ASCII));
        }
    }

    /** filter_list_entry (without lambdas: keeps <clinit> tiny and B1Lint-clean). */
    private record Entry(String name, long id, int kind) {
    }

    private static final int KIND_INT = 0;
    private static final int KIND_BOOL = 1;
    private static final int KIND_FLOAT = 2;
    private static final int KIND_REGEXP = 3;
    private static final int KIND_DOMAIN = 4;
    private static final int KIND_URL = 5;
    private static final int KIND_EMAIL = 6;
    private static final int KIND_IP = 7;
    private static final int KIND_MAC = 8;
    private static final int KIND_STRING = 9;
    private static final int KIND_ENCODED = 10;
    private static final int KIND_SPECIAL_CHARS = 11;
    private static final int KIND_FULL_SPECIAL_CHARS = 12;
    private static final int KIND_UNSAFE_RAW = 13;
    private static final int KIND_SANITIZE_EMAIL = 14;
    private static final int KIND_SANITIZE_URL = 15;
    private static final int KIND_NUMBER_INT = 16;
    private static final int KIND_NUMBER_FLOAT = 17;
    private static final int KIND_ADD_SLASHES = 18;
    private static final int KIND_CALLBACK = 19;

    /** filter.c's filter_list, in its registration order (filter_list() returns the names in this order). */
    private static final Entry[] FILTERS = filters();

    private static Entry[] filters() {
        return new Entry[] {
                new Entry("int", VALIDATE_INT, KIND_INT),
                new Entry("boolean", VALIDATE_BOOL, KIND_BOOL),
                new Entry("float", VALIDATE_FLOAT, KIND_FLOAT),
                new Entry("validate_regexp", VALIDATE_REGEXP, KIND_REGEXP),
                new Entry("validate_domain", VALIDATE_DOMAIN, KIND_DOMAIN),
                new Entry("validate_url", VALIDATE_URL, KIND_URL),
                new Entry("validate_email", VALIDATE_EMAIL, KIND_EMAIL),
                new Entry("validate_ip", VALIDATE_IP, KIND_IP),
                new Entry("validate_mac", VALIDATE_MAC, KIND_MAC),
                new Entry("string", SANITIZE_STRING, KIND_STRING),
                new Entry("stripped", SANITIZE_STRING, KIND_STRING),
                new Entry("encoded", SANITIZE_ENCODED, KIND_ENCODED),
                new Entry("special_chars", SANITIZE_SPECIAL_CHARS, KIND_SPECIAL_CHARS),
                new Entry("full_special_chars", SANITIZE_FULL_SPECIAL_CHARS, KIND_FULL_SPECIAL_CHARS),
                new Entry("unsafe_raw", DEFAULT, KIND_UNSAFE_RAW),
                new Entry("email", SANITIZE_EMAIL, KIND_SANITIZE_EMAIL),
                new Entry("url", SANITIZE_URL, KIND_SANITIZE_URL),
                new Entry("number_int", SANITIZE_NUMBER_INT, KIND_NUMBER_INT),
                new Entry("number_float", SANITIZE_NUMBER_FLOAT, KIND_NUMBER_FLOAT),
                new Entry("add_slashes", SANITIZE_ADD_SLASHES, KIND_ADD_SLASHES),
                new Entry("callback", CALLBACK, KIND_CALLBACK),
        };
    }

    private static final Entry DEFAULT_ENTRY = findById(DEFAULT);

    /** The marker a filter returns for RETURN_VALIDATION_FAILED's FAILURE (FILTER_THROW_ON_FAILURE). */
    private static final Object FAILURE = new Object();

    /** PHP_FILTER_ID_EXISTS. */
    public static boolean idExists(long id) {
        return id >= SANITIZE_ALL && id <= SANITIZE_LAST || id >= VALIDATE_ALL && id <= VALIDATE_LAST
                || id == CALLBACK;
    }

    private static Entry findById(long id) {
        for (Entry entry : FILTERS) {
            if (entry.id() == id) {
                return entry;
            }
        }
        return DEFAULT_ENTRY;
    }

    /** UpdateDefaultFilter's lookup: the id of the filter of that name, its case ignored, else FILTER_DEFAULT. */
    public static long idOfName(String name) {
        String lower = name == null ? "" : Ascii.lower(name);
        for (Entry entry : FILTERS) {
            if (entry.name().equals(lower)) {
                return entry.id();
            }
        }
        return DEFAULT;
    }

    /** filter_list(). */
    public static Object filterList(PhpHost host) {
        Object names = host.newArray(FILTERS.length);
        for (Entry entry : FILTERS) {
            host.appendOwned(names, host.string(entry.name().getBytes(StandardCharsets.US_ASCII)));
        }
        return names;
    }

    /** filter_id(string $name): strcmp up to the first NUL byte. */
    public static Object filterId(byte[] nameBytes) {
        int nul = indexOf(nameBytes, 0, nameBytes.length, 0);
        int len = nul < 0 ? nameBytes.length : nul;
        String name = new String(nameBytes, 0, len, StandardCharsets.ISO_8859_1);
        for (Entry entry : FILTERS) {
            if (entry.name().equals(name)) {
                return entry.id();
            }
        }
        return Boolean.FALSE;
    }

    /**
     * One invocation of a filter function: its name (for warnings and errors) and the exception raised so far
     * (EG(exception)). php-src's filters continue across array elements while an exception is pending: a later
     * error chains the earlier as its previous, callbacks and __toString are skipped, and failed validations leave
     * their values alone.
     */
    private static final class Run {
        final PhpHost host;
        final State state;
        final String function;
        Throwable pending;
        boolean markedPending;

        Run(PhpHost host, String function) {
            this.host = host;
            this.state = host.state().filter;
            this.function = function;
        }

        void raise(RuntimeException error) {
            pend(error);
        }

        void pend(Throwable thrown) {
            if (thrown == null) {
                return;
            }
            if (pending == null) {
                pending = thrown;
                markedPending = true;
                host.exceptionPending(true);
            } else {
                pending = host.chained(thrown, pending);
            }
        }

        void clearMark() {
            if (markedPending) {
                markedPending = false;
                host.exceptionPending(false);
            }
        }

        void warn(String message) {
            warning(function + "(): " + message);
        }

        void warning(String text) {
            try {
                if (pending == null) {
                    host.warning(text);
                } else {
                    host.warningWhilePending(text);
                }
            } catch (RuntimeException | Error ex) {
                pend(ex);
            }
        }

        void release(Object owned) {
            if (owned == null) {
                return;
            }
            Throwable chained = host.released(owned, null);
            if (chained != null) {
                pend(chained);
            }
        }

        void assign(Object reference, Object owned) {
            Throwable chained = host.assigned(reference, owned, null);
            if (chained != null) {
                pend(chained);
            }
        }

        void putOwned(Object array, Object key, Object owned) {
            try {
                host.putOwned(array, key, owned);
            } catch (RuntimeException | Error ex) {
                pend(ex);
            }
        }

        Throwable takePending(Object abandoned) {
            Throwable t = pending;
            pending = null;
            clearMark();
            return abandoned == null ? t : host.released(abandoned, t);
        }

        Object result(Object value) {
            if (pending != null) {
                PhpHost.propagate(takePending(value));
                return host.nil();
            }
            clearMark();
            return value;
        }
    }

    /** RETURN_VALIDATION_FAILED: false, null with FILTER_NULL_ON_FAILURE, or the string as is once an exception is out. */
    private static Object failed(Run run, Object string, long flags) {
        if (run.pending != null) {
            return string;
        }
        if ((flags & THROW_ON_FAILURE) != 0) {
            return FAILURE;
        }
        return (flags & NULL_ON_FAILURE) != 0 ? run.host.nil() : Boolean.FALSE;
    }

    private static Object applyEntry(Entry entry, Run run, Object string, long flags, Object options) {
        return switch (entry.kind()) {
            case KIND_INT -> validateInt(run, string, flags, options);
            case KIND_BOOL -> validateBool(run, string, flags);
            case KIND_FLOAT -> validateFloat(run, string, flags, options);
            case KIND_REGEXP -> validateRegexp(run, string, flags, options);
            case KIND_DOMAIN -> validateDomain(run, string, flags);
            case KIND_URL -> validateUrl(run, string, flags, options);
            case KIND_EMAIL -> validateEmail(run, string, flags);
            case KIND_IP -> validateIp(run, string, flags);
            case KIND_MAC -> validateMac(run, string, flags, options);
            case KIND_STRING -> sanitizeString(run, string, flags);
            case KIND_ENCODED -> sanitizeEncoded(run, string, flags);
            case KIND_SPECIAL_CHARS -> sanitizeSpecialChars(run, string, flags);
            case KIND_FULL_SPECIAL_CHARS -> sanitizeFullSpecialChars(run, string, flags);
            case KIND_UNSAFE_RAW -> unsafeRaw(run, string, flags);
            case KIND_SANITIZE_EMAIL -> keepOnly(run.host, string, EMAIL_CHARS);
            case KIND_SANITIZE_URL -> keepOnly(run.host, string, URL_CHARS);
            case KIND_NUMBER_INT -> keepOnly(run.host, string, INT_CHARS);
            case KIND_NUMBER_FLOAT -> sanitizeNumberFloat(run.host, string, flags);
            case KIND_ADD_SLASHES -> sanitizeAddSlashes(run.host, string);
            case KIND_CALLBACK -> applyCallback(run, string, options);
            default -> throw new IllegalStateException("filter kind " + entry.kind());
        };
    }

    // ---- php_zval_filter and php_filter_call ----

    /**
     * php_zval_filter: filters one borrowed scalar/object value and returns an owned result; options is the filter's
     * option array, or a callback (possibly a reference).
     */
    private static Object zvalFilter(Run run, Object value, long filter, long flags, Object options) {
        PhpHost host = run.host;
        Entry entry = findById(filter);
        String objectClass = host.isObject(value) && !host.hasToString(value) ? host.className(value) : null;
        Object result;
        if (objectClass != null) {
            // #49274, #67167: an object that can't be a string fails, as null with FILTER_NULL_ON_FAILURE
            if ((flags & THROW_ON_FAILURE) != 0) {
                run.raise(host.error(FAILED_EXCEPTION, "filter validation failed: object of type " + objectClass
                        + " has no __toString() method"));
                return host.nil();
            }
            result = (flags & NULL_ON_FAILURE) != 0 ? host.nil() : Boolean.FALSE;
        } else {
            Object string;
            if (host.isString(value)) {
                string = value;
            } else if (host.isObject(value) && run.pending != null) {
                // __toString() isn't called while an exception is out, and the object converts to ""
                string = run.state.empty(host);
            } else {
                try {
                    string = host.string(host.toBytes(value));
                } catch (RuntimeException | Error e) {
                    // convert_to_string: __toString() threw, and the value is ""
                    run.pend(e);
                    string = run.state.empty(host);
                }
            }
            result = applyEntry(entry, run, string, flags, options);
            if (result == FAILURE) {
                run.raise(host.error(FAILED_EXCEPTION, cMessage("filter validation failed: filter " + entry.name()
                        + " not satisfied by '", host.bytes(string), "'")));
                return host.nil();
            }
        }
        if (options != null && options != PhpHost.MISSING && host.isArray(options)
                && ((flags & NULL_ON_FAILURE) != 0 ? host.isNull(result) : Boolean.FALSE.equals(result))) {
            Object fallback = host.get(options, run.state.keyDefault(host));
            if (fallback != PhpHost.MISSING) {
                result = host.retained(fallback);
            }
        }
        return result;
    }

    /** Truffle's filter.default hook (registeredArray, parsedString): filters one scalar, keeping pending[0]. */
    public static Object filterDefaultScalar(PhpHost host, String function, Throwable[] pending, Object value,
                                             long filter, long flags) {
        Run run = new Run(host, function);
        if (pending[0] != null) {
            run.pend(pending[0]);
        }
        try {
            return zvalFilter(run, value, filter, flags, null);
        } finally {
            pending[0] = run.pending;
            run.clearMark();
        }
    }

    /**
     * php_filter_call: filtered is owned when it is an array (from {@link #dup}), borrowed otherwise; returns an
     * owned value.
     */
    private static Object filterValue(Run run, Object filtered, long filter, Object filterArgs,
                                      long filterArgsLong, long filterFlags, int optionsArg) {
        PhpHost host = run.host;
        State state = run.state;
        Object options = null;
        if (filterArgs == null) {
            if (filter != -1) {
                filterFlags = filterArgsLong;
                if ((filterFlags & (REQUIRE_ARRAY | FORCE_ARRAY)) == 0) {
                    filterFlags |= REQUIRE_SCALAR;
                }
            } else {
                filter = filterArgsLong;
            }
        } else {
            Object option = host.get(filterArgs, state.keyFilter(host));
            if (option != PhpHost.MISSING) {
                filter = zvalGetLong(run, option);
            }
            if (filter != CALLBACK) {
                Object opt = host.get(filterArgs, state.keyOptions(host));
                if (opt != PhpHost.MISSING && host.isArray(opt)) {
                    options = opt;
                }
            } else {
                Object rawOpt = rawOption(host, filterArgs, OPTIONS_BYTES);
                if (rawOpt != PhpHost.MISSING) {
                    options = rawOpt;
                    filterFlags = 0;
                }
            }
            option = host.get(filterArgs, state.keyFlags(host));
            if (option != PhpHost.MISSING) {
                filterFlags = zvalGetLong(run, option);
                if ((filterFlags & (REQUIRE_ARRAY | FORCE_ARRAY)) == 0) {
                    filterFlags |= REQUIRE_SCALAR;
                }
            }
        }
        boolean isArray = host.isArray(filtered);
        if ((filterFlags & NULL_ON_FAILURE) != 0 && (filterFlags & THROW_ON_FAILURE) != 0) {
            if (isArray) {
                run.release(filtered);
            }
            run.raise(bothOnFailure(host, run.function, optionsArg));
            return host.nil();
        }
        if (isArray) {
            if ((filterFlags & REQUIRE_SCALAR) != 0) {
                run.release(filtered);
                if ((filterFlags & THROW_ON_FAILURE) != 0) {
                    run.raise(host.error(FAILED_EXCEPTION,
                            "filter validation failed: not a scalar value (got an array)"));
                    return host.nil();
                }
                return (filterFlags & NULL_ON_FAILURE) != 0 ? host.nil() : Boolean.FALSE;
            }
            filterRecursive(run, filtered, filter, filterFlags, options,
                    Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()));
            return filtered;
        }
        if ((filterFlags & REQUIRE_ARRAY) != 0) {
            if ((filterFlags & THROW_ON_FAILURE) != 0) {
                run.raise(host.error(FAILED_EXCEPTION, "filter validation failed: not an array (got "
                        + CoreArgs.valueName(host, filtered) + ")"));
                return host.nil();
            }
            return (filterFlags & NULL_ON_FAILURE) != 0 ? host.nil() : Boolean.FALSE;
        }
        Object result = zvalFilter(run, filtered, filter, filterFlags, options);
        // an exception isn't wrapped in an array
        if (run.pending != null) {
            return result;
        }
        if ((filterFlags & FORCE_ARRAY) != 0) {
            Object wrapped = host.newArray(1);
            host.appendOwned(wrapped, result);
            return wrapped;
        }
        return result;
    }

    /** Raw lookup of an ASCII string key in an options array (preserves a reference element for FILTER_CALLBACK). */
    private static Object rawOption(PhpHost host, Object array, byte[] keyBytes) {
        for (int p = host.first(array); p >= 0; p = host.next(array, p)) {
            Object k = host.keyAt(array, p);
            if (host.isString(k) && Arrays.equals(host.bytes(k), keyBytes)) {
                return host.rawAt(array, p);
            }
        }
        return PhpHost.MISSING;
    }

    private static RuntimeException bothOnFailure(PhpHost host, String function, int optionsArg) {
        return host.error("ValueError", function + "(): Argument #" + optionsArg
                + " ($options) cannot use both FILTER_NULL_ON_FAILURE and FILTER_THROW_ON_FAILURE");
    }

    /**
     * php_zval_filter_recursive on an array the caller owns: each element filtered in place, so a shared reference
     * element changes what it refers to; a nested array is separated first (SEPARATE_ARRAY), and one already being
     * walked (a reference cycle) is left alone.
     */
    private static void filterRecursive(Run run, Object array, long filter, long flags, Object options,
                                        Set<Object> walking) {
        if (!walking.add(array)) {
            return;
        }
        PhpHost host = run.host;
        for (int p = host.first(array); p >= 0; p = host.next(array, p)) {
            Object key = host.keyAt(array, p);
            Object element = host.rawAt(array, p);
            Object deref = host.deref(element);
            if (host.isArray(deref)) {
                Object nested = host.separateElementArray(array, key, element);
                filterRecursive(run, nested, filter, flags, options, walking);
            } else if (host.isReference(element)) {
                Object filtered = zvalFilter(run, deref, filter, flags, options);
                run.assign(element, filtered);
            } else {
                Object filtered = zvalFilter(run, element, filter, flags, options);
                run.putOwned(array, key, filtered);
            }
        }
        walking.remove(array);
    }

    /** ZVAL_DUP: an array is copied (owned), anything else stays borrowed. */
    private static Object dup(PhpHost host, Object value) {
        return host.isArray(value) ? host.copyArray(value) : value;
    }

    /** zval_get_long: as (int), with an uncastable object warning and returning 1. */
    private static long zvalGetLong(Run run, Object value) {
        Object v = run.host.deref(value);
        try {
            return run.host.toLong(v);
        } catch (RuntimeException | Error ex) {
            run.pend(ex);
            return 1L;
        }
    }

    /** zval_get_double, likewise. */
    private static double zvalGetDouble(Run run, Object value) {
        Object v = run.host.deref(value);
        try {
            return run.host.toDouble(v);
        } catch (RuntimeException | Error ex) {
            run.pend(ex);
            return 1.0;
        }
    }

    // ---- the entry points ----

    /** filter_var(mixed $value, int $filter = FILTER_DEFAULT, array|int $options = 0). */
    public static Object filterVar(PhpHost host, Object data, long filter, Object args, long argsLong) {
        Run run = new Run(host, "filter_var");
        if (!idExists(filter)) {
            run.warn("Unknown filter with ID " + filter);
            return run.result(Boolean.FALSE);
        }
        return run.result(filterValue(run, dup(host, data), filter, args, argsLong, REQUIRE_SCALAR, 3));
    }

    /** filter_var_array(array $array, array|int $options = FILTER_DEFAULT, bool $add_empty = true). */
    public static Object filterVarArray(PhpHost host, Object input, Object definition, long op, boolean addEmpty) {
        Run run = new Run(host, "filter_var_array");
        if (definition == null && !idExists(op)) {
            run.warn("Unknown filter with ID " + op);
            return run.result(Boolean.FALSE);
        }
        return run.result(arrayHandler(run, input, definition, op, addEmpty));
    }

    /** php_filter_array_handler: the input through one filter, or through the definition's filter per key. */
    private static Object arrayHandler(Run run, Object input, Object definition, long op, boolean addEmpty) {
        PhpHost host = run.host;
        if (definition == null) {
            return filterValue(run, host.copyArray(input), -1, null, op, REQUIRE_ARRAY, 2);
        }
        Object result = host.newArray(host.size(definition));
        try {
            for (int p = host.first(definition); p >= 0; p = host.next(definition, p)) {
                Object key = host.keyAt(definition, p);
                if (!host.isString(key)) {
                    throw host.error("TypeError", run.function
                            + "(): Argument #2 ($options) must contain only string keys");
                }
                if (host.bytes(key).length == 0) {
                    throw host.error("ValueError", run.function
                            + "(): Argument #2 ($options) cannot contain empty keys");
                }
                Object value = host.get(input, key);
                if (value == PhpHost.MISSING) {
                    if (addEmpty) {
                        host.put(result, key, host.nil());
                    }
                    continue;
                }
                Object copy = dup(host, value);
                // not dereferenced when shared: a reference to an array is an int (1) here, as in php-src
                Object element = host.rawAt(definition, p);
                if (!host.isPhpReference(element)) {
                    element = host.deref(element);
                }
                Object args = host.isArray(element) ? element : null;
                long filter = 0;
                if (args == null) {
                    filter = zvalGetLong(run, element);
                    if (run.pending == null && !idExists(filter)) {
                        run.warn("Unknown filter with ID " + filter);
                    }
                    if (run.pending == null) {
                        filter = zvalGetLong(run, element);
                    }
                }
                Object filtered;
                try {
                    filtered = filterValue(run, copy, -1, args, filter, REQUIRE_SCALAR, 2);
                } catch (RuntimeException | Error ex) {
                    if (host.isArray(copy)) {
                        host.release(copy);
                    }
                    throw ex;
                }
                if (run.pending != null) {
                    PhpHost.propagate(run.takePending(filtered));
                }
                host.putOwned(result, key, filtered);
            }
            return result;
        } catch (RuntimeException | Error ex) {
            run.clearMark();
            Throwable chained = run.pending != null ? host.chained(ex, run.pending) : ex;
            run.pending = null;
            PhpHost.propagate(host.released(result, chained));
            return host.nil();
        }
    }

    /** php_filter_get_storage. */
    private static Object storage(PhpHost host, long type, String function, String name) {
        if (type == INPUT_GET || type == INPUT_POST || type == INPUT_COOKIE
                || type == INPUT_SERVER || type == INPUT_ENV) {
            return host.filterInput((int) type);
        }
        throw host.error("ValueError", function + "(): Argument #1 ($" + name + ") must be an INPUT_* constant");
    }

    /** filter_input(int $type, string $var_name, int $filter = FILTER_DEFAULT, array|int $options = 0). */
    public static Object filterInput(PhpHost host, long type, Object varName, byte[] varBytes, long filter,
                                     Object args, long argsLong) {
        Run run = new Run(host, "filter_input");
        if (!idExists(filter)) {
            run.warn("Unknown filter with ID " + filter);
            return run.result(Boolean.FALSE);
        }
        Object input = storage(host, type, "filter_input", "type");
        Object value = lookup(host, input, varName, varBytes);
        if (value == PhpHost.MISSING) {
            long flags = argsLong;
            if (args != null) {
                Object option = host.get(args, run.state.keyFlags(host));
                flags = option != PhpHost.MISSING ? zvalGetLong(run, option) : 0;
                if (run.pending != null) {
                    return run.result(host.nil());
                }
            }
            if ((flags & NULL_ON_FAILURE) != 0 && (flags & THROW_ON_FAILURE) != 0) {
                throw bothOnFailure(host, "filter_input", 4);
            }
            if ((flags & THROW_ON_FAILURE) != 0) {
                throw host.error(FAILED_EXCEPTION, cMessage("input value '", varBytes, "' not found"));
            }
            // FILTER_THROW_ON_FAILURE goes before the default
            if (args != null) {
                Object inner = host.get(args, run.state.keyOptions(host));
                if (inner != PhpHost.MISSING && host.isArray(inner)) {
                    Object fallback = host.get(inner, run.state.keyDefault(host));
                    if (fallback != PhpHost.MISSING) {
                        return host.retained(fallback);
                    }
                }
            }
            // FILTER_NULL_ON_FAILURE swaps the answers: a missing input is false then, a failed one null
            return (flags & NULL_ON_FAILURE) != 0 ? Boolean.FALSE : host.nil();
        }
        return run.result(filterValue(run, dup(host, value), filter, args, argsLong, REQUIRE_SCALAR, 4));
    }

    /** filter_has_var(int $input_type, string $var_name). */
    public static boolean filterHasVar(PhpHost host, long type, Object varName, byte[] varBytes) {
        Object input = storage(host, type, "filter_has_var", "input_type");
        return lookup(host, input, varName, varBytes) != PhpHost.MISSING;
    }

    /** filter_input_array(int $type, array|int $options = FILTER_DEFAULT, bool $add_empty = true). */
    public static Object filterInputArray(PhpHost host, long type, Object definition, long op, boolean addEmpty) {
        Run run = new Run(host, "filter_input_array");
        if (definition == null && !idExists(op)) {
            run.warn("Unknown filter with ID " + op);
            return run.result(Boolean.FALSE);
        }
        Object input = storage(host, type, "filter_input_array", "type");
        if (input == null) {
            return host.nil();
        }
        return run.result(arrayHandler(run, input, definition, op, addEmpty));
    }

    /**
     * zend_hash_find by string key: a canonical decimal integer string ("1") is an int key in PHP arrays, so
     * zend_hash_find never finds it.
     */
    private static Object lookup(PhpHost host, Object array, Object varName, byte[] varBytes) {
        if (array == null || isNumericArrayKey(varBytes)) {
            return PhpHost.MISSING;
        }
        Object key = varName != null && host.isString(varName) ? varName : host.string(varBytes.clone());
        return host.get(array, key);
    }

    private static boolean isNumericArrayKey(byte[] bytes) {
        int length = bytes.length;
        if (length == 0 || length > 20) {
            return false;
        }
        int first = bytes[0];
        if (!(first >= '0' && first <= '9' || first == '-')) {
            return false;
        }
        int i = first == '-' ? 1 : 0;
        if (i == length || bytes[i] == '0' && (length - i > 1 || i == 1)) {
            return false;
        }
        for (int j = i; j < length; j++) {
            if (bytes[j] < '0' || bytes[j] > '9') {
                return false;
            }
        }
        try {
            Long.parseLong(new String(bytes, StandardCharsets.ISO_8859_1));
            return true;
        } catch (NumberFormatException overflow) {
            return false;
        }
    }

    // ---- logical_filters.c ----

    private static int at(byte[] s, int i) {
        return i >= 0 && i < s.length ? s[i] & 0xFF : 0;
    }

    private static boolean isTrimmed(int c) {
        return c == ' ' || c == '\t' || c == '\r' || c == 0x0B || c == '\n';
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isAlnum(int c) {
        return isDigit(c) || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static int hexValue(int c) {
        if (isDigit(c)) {
            return c - '0';
        } else if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        } else if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private static Object option(PhpHost host, Object options, Object key) {
        return options != null && options != PhpHost.MISSING && host.isArray(options)
                ? host.get(options, key) : PhpHost.MISSING;
    }

    private static Object stringOptionValue(PhpHost host, Object options, Object key) {
        Object val = option(host, options, key);
        return val != PhpHost.MISSING && host.isString(val) ? val : null;
    }

    private static byte[] stringOptionBytes(PhpHost host, Object options, Object key) {
        Object val = stringOptionValue(host, options, key);
        return val == null ? null : host.bytes(val);
    }

    private static int[] trim(byte[] s) {
        int p = 0;
        int length = s.length;
        while (length > 0 && isTrimmed(at(s, p))) {
            p++;
            length--;
        }
        if (length > 0) {
            while (isTrimmed(at(s, p + length - 1))) {
                length--;
            }
        }
        return new int[] {p, length};
    }

    private static boolean parseInt(byte[] s, int from, int length, long[] out) {
        int p = from;
        int end = from + length;
        boolean negative = false;
        if (at(s, p) == '-') {
            negative = true;
            p++;
        } else if (at(s, p) == '+') {
            p++;
        }
        if (at(s, p) == '0' && p + 1 == end) {
            return true;
        }
        long value;
        if (p < end && at(s, p) >= '1' && at(s, p) <= '9') {
            value = (negative ? -1L : 1L) * (at(s, p++) - '0');
        } else {
            return false;
        }
        if (end - p > 19) {
            return false;
        }
        while (p < end) {
            if (!isDigit(at(s, p))) {
                return false;
            }
            int digit = at(s, p++) - '0';
            if (!negative && value <= (Long.MAX_VALUE - digit) / 10) {
                value = value * 10 + digit;
            } else if (negative && value >= (Long.MIN_VALUE + digit) / 10) {
                value = value * 10 - digit;
            } else {
                return false;
            }
        }
        out[0] = value;
        return true;
    }

    private static boolean parseUnsigned(byte[] s, int from, int length, int radix, long[] out) {
        long value = 0;
        for (int p = from; p < from + length; p++) {
            int c = at(s, p);
            int digit = radix == 8 ? (c >= '0' && c <= '7' ? c - '0' : -1) : hexValue(c);
            if (digit < 0) {
                return false;
            }
            if (Long.compareUnsigned(value, Long.divideUnsigned(-1L, radix)) > 0) {
                return false;
            }
            value *= radix;
            if (Long.compareUnsigned(value, -1L - digit) > 0) {
                return false;
            }
            value += digit;
        }
        out[0] = value;
        return true;
    }

    private static Object validateInt(Run run, Object string, long flags, Object options) {
        PhpHost host = run.host;
        Object min = option(host, options, run.state.keyMinRange(host));
        long minRange = min != PhpHost.MISSING ? zvalGetLong(run, min) : 0;
        Object max = option(host, options, run.state.keyMaxRange(host));
        long maxRange = max != PhpHost.MISSING ? zvalGetLong(run, max) : 0;
        byte[] s = host.bytes(string);
        if (s.length == 0) {
            return failed(run, string, flags);
        }
        int[] trimmed = trim(s);
        int p = trimmed[0];
        int length = trimmed[1];
        if (length < 1) {
            return failed(run, string, flags);
        }
        long[] number = {0};
        boolean error = false;
        if (at(s, p) == '0') {
            p++;
            length--;
            if ((flags & FLAG_ALLOW_HEX) != 0 && (at(s, p) == 'x' || at(s, p) == 'X')) {
                p++;
                length--;
                if (length == 0) {
                    return failed(run, string, flags);
                }
                error = !parseUnsigned(s, p, length, 16, number);
            } else if ((flags & FLAG_ALLOW_OCTAL) != 0) {
                if (at(s, p) == 'o' || at(s, p) == 'O') {
                    p++;
                    length--;
                    if (length == 0) {
                        return failed(run, string, flags);
                    }
                }
                error = !parseUnsigned(s, p, length, 8, number);
            } else if (length != 0) {
                error = true;
            }
        } else {
            error = !parseInt(s, p, length, number);
        }
        if (error || min != PhpHost.MISSING && number[0] < minRange
                || max != PhpHost.MISSING && number[0] > maxRange) {
            return failed(run, string, flags);
        }
        return number[0];
    }

    private static Object validateBool(Run run, Object string, long flags) {
        byte[] s = run.host.bytes(string);
        int[] trimmed = trim(s);
        String word = new String(s, trimmed[0], trimmed[1], StandardCharsets.ISO_8859_1);
        Boolean result = switch (trimmed[1]) {
            case 0 -> Boolean.FALSE;
            case 1 -> word.equals("1") ? Boolean.TRUE : word.equals("0") ? Boolean.FALSE : null;
            case 2 -> word.equalsIgnoreCase("on") ? Boolean.TRUE : word.equalsIgnoreCase("no") ? Boolean.FALSE : null;
            case 3 -> word.equalsIgnoreCase("yes") ? Boolean.TRUE
                    : word.equalsIgnoreCase("off") ? Boolean.FALSE : null;
            case 4 -> word.equalsIgnoreCase("true") ? Boolean.TRUE : null;
            case 5 -> word.equalsIgnoreCase("false") ? Boolean.FALSE : null;
            default -> null;
        };
        return result != null ? result : failed(run, string, flags);
    }

    private static Object validateFloat(Run run, Object string, long flags, Object options) {
        PhpHost host = run.host;
        byte[] s = host.bytes(string);
        int[] trimmed = trim(s);
        int p = trimmed[0];
        int length = trimmed[1];
        if (length < 1) {
            return failed(run, string, flags);
        }
        int end = p + length;
        int decimalSeparator = '.';
        byte[] decimal = stringOptionBytes(host, options, run.state.keyDecimal(host));
        if (decimal != null) {
            if (decimal.length != 1) {
                run.raise(host.error("ValueError", run.function
                        + "(): \"decimal\" option must be one character long"));
                return failed(run, string, flags);
            }
            decimalSeparator = decimal[0] & 0xFF;
        }
        byte[] thousands;
        byte[] thousand = stringOptionBytes(host, options, run.state.keyThousand(host));
        if (thousand != null) {
            if (thousand.length < 1) {
                run.raise(host.error("ValueError", run.function + "(): \"thousand\" option must not be empty"));
                return failed(run, string, flags);
            }
            thousands = thousand;
        } else {
            thousands = new byte[] {'\'', ',', '.'};
        }
        Object min = option(host, options, run.state.keyMinRange(host));
        double minRange = min != PhpHost.MISSING ? zvalGetDouble(run, min) : 0;
        Object max = option(host, options, run.state.keyMaxRange(host));
        double maxRange = max != PhpHost.MISSING ? zvalGetDouble(run, max) : 0;

        ByteSink number = new ByteSink(length + 1);
        if (p < end && (at(s, p) == '+' || at(s, p) == '-')) {
            number.write(at(s, p++));
        }
        boolean first = true;
        while (true) {
            int digits = 0;
            while (p < end && isDigit(at(s, p))) {
                digits++;
                number.write(at(s, p++));
            }
            if (p == end || at(s, p) == decimalSeparator || at(s, p) == 'e' || at(s, p) == 'E') {
                if (!first && digits != 3) {
                    return failed(run, string, flags);
                }
                if (at(s, p) == decimalSeparator) {
                    number.write('.');
                    p++;
                    while (p < end && isDigit(at(s, p))) {
                        number.write(at(s, p++));
                    }
                }
                if (at(s, p) == 'e' || at(s, p) == 'E') {
                    number.write(at(s, p++));
                    if (p < end && (at(s, p) == '+' || at(s, p) == '-')) {
                        number.write(at(s, p++));
                    }
                    while (p < end && isDigit(at(s, p))) {
                        number.write(at(s, p++));
                    }
                }
                break;
            }
            if ((flags & FLAG_ALLOW_THOUSAND) != 0 && cContains(thousands, at(s, p))) {
                if (first ? digits < 1 || digits > 3 : digits != 3) {
                    return failed(run, string, flags);
                }
                first = false;
                p++;
            } else {
                return failed(run, string, flags);
            }
        }
        if (p != end) {
            return failed(run, string, flags);
        }
        byte[] text = number.toByteArray();
        Number parsed = PhpNumericString.parse(text, false);
        if (parsed instanceof Long l) {
            if (min != PhpHost.MISSING && l < minRange || max != PhpHost.MISSING && l > maxRange) {
                return failed(run, string, flags);
            }
            return (double) l;
        } else if (parsed instanceof Double d) {
            if (d == 0 && text.length > 1 && hasNonZeroDigit(text) || !Double.isFinite(d)) {
                return failed(run, string, flags);
            }
            if (min != PhpHost.MISSING && d < minRange || max != PhpHost.MISSING && d > maxRange) {
                return failed(run, string, flags);
            }
            return d;
        }
        return failed(run, string, flags);
    }

    private static boolean cContains(byte[] set, int c) {
        for (byte b : set) {
            if (b == 0) {
                break;
            }
            if ((b & 0xFF) == c) {
                return true;
            }
        }
        return c == 0;
    }

    private static boolean hasNonZeroDigit(byte[] text) {
        for (byte b : text) {
            if (b >= '1' && b <= '9') {
                return true;
            }
        }
        return false;
    }

    private static Object validateRegexp(Run run, Object string, long flags, Object options) {
        PhpHost host = run.host;
        Object regexp = stringOptionValue(host, options, run.state.keyRegexp(host));
        if (regexp == null) {
            run.raise(host.error("ValueError", run.function + "(): \"regexp\" option is missing"));
            return failed(run, string, flags);
        }
        return matchRegexp(run, regexp, host.bytes(string)) ? string : failed(run, string, flags);
    }

    private static boolean matchRegexp(Run run, Object regexp, byte[] subject) {
        String[] warning = new String[1];
        int matched = run.host.pcre().filterMatch(regexp, subject, warning);
        if (matched < 0) {
            run.warn(warning[0]);
        }
        return matched > 0;
    }

    private static boolean validDomain(byte[] s, long flags) {
        boolean hostname = (flags & FLAG_HOSTNAME) != 0;
        int length = s.length;
        int end = length;
        if (length > 0 && s[length - 1] == '.') {
            end = length - 1;
            length--;
        }
        if (length > 253) {
            return false;
        }
        if (at(s, 0) == '.' || hostname && !isAlnum(at(s, 0))) {
            return false;
        }
        int label = 1;
        for (int p = 0; p < end; p++) {
            if (s[p] == '.') {
                if (at(s, p + 1) == '.' || hostname && (!isAlnum(at(s, p - 1)) || !isAlnum(at(s, p + 1)))) {
                    return false;
                }
                label = 1;
            } else {
                if (label > 63 || hostname && (s[p] != '-' || at(s, p + 1) == 0) && !isAlnum(at(s, p))) {
                    return false;
                }
                label++;
            }
        }
        return true;
    }

    private static Object validateDomain(Run run, Object string, long flags) {
        return validDomain(run.host.bytes(string), flags) ? string : failed(run, string, flags);
    }

    private static boolean validUserinfo(byte[] s) {
        int p = 0;
        while (p < s.length) {
            int c = s[p] & 0xFF;
            if (isAlnum(c) || c == 0 || "-._~!$&'()*+,;=:".indexOf(c) >= 0) {
                p++;
            } else if (c == '%' && (s.length < 3 || p <= s.length - 3) && isDigit(at(s, p + 1))
                    && hexValue(at(s, p + 2)) >= 0) {
                p += 3;
            } else {
                return false;
            }
        }
        return true;
    }

    private static Object validateUrl(Run run, Object string, long flags, Object options) {
        PhpHost host = run.host;
        byte[] oldBytes = host.bytes(string);
        Object url = keepOnly(host, string, URL_CHARS);
        byte[] urlBytes = host.bytes(url);
        if (urlBytes.length != oldBytes.length) {
            return failed(run, url, flags);
        }
        byte[] parserBytes = stringOptionBytes(host, options, run.state.keyUriParserClass(host));
        if (parserBytes != null) {
            String name = new String(parserBytes, StandardCharsets.UTF_8);
            if (!name.equals("parse_url")) {
                if (name.equals("Uri\\Rfc3986\\Uri") || name.equals("Uri\\WhatWg\\Url")) {
                    host.unmodeled("ext/uri (" + name + ")");
                    throw host.error("Error", run.function + "(): \"uri_parser_class\" " + name
                            + " needs ext/uri, which Truffle PHP doesn't implement");
                }
                run.raise(host.error("ValueError", run.function
                        + "(): \"uri_parser_class\" option has invalid value"));
                return failed(run, url, flags);
            }
        }
        Object[] parts = UrlCore.parse(urlBytes);
        if (parts == null) {
            return failed(run, url, flags);
        }
        String scheme = parts[UrlCore.SCHEME] instanceof byte[] sb ? new String(sb, StandardCharsets.ISO_8859_1) : null;
        byte[] h = (byte[]) parts[UrlCore.HOST];
        if (scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            if (h == null) {
                return failed(run, url, flags);
            }
            boolean ipv6 = h.length >= 2 && h[0] == '[' && h[h.length - 1] == ']'
                    && validIpv6(h, 1, h.length - 2, null);
            if (!ipv6 && !validDomain(h, FLAG_HOSTNAME)) {
                return failed(run, url, flags);
            }
        }
        if (scheme == null || h == null && !scheme.equals("mailto") && !scheme.equals("news")
                && !scheme.equals("file") || (flags & FLAG_PATH_REQUIRED) != 0 && parts[UrlCore.PATH] == null
                || (flags & FLAG_QUERY_REQUIRED) != 0 && parts[UrlCore.QUERY] == null) {
            return failed(run, url, flags);
        }
        if (parts[UrlCore.USER] instanceof byte[] user && !validUserinfo(user)
                || parts[UrlCore.PASS] instanceof byte[] pass && !validUserinfo(pass)) {
            return failed(run, url, flags);
        }
        return url;
    }

    /*
     * The e-mail patterns: Michael Rushton's (Copyright © Michael Rushton 2009-10, http://squiloople.com/, "Feel
     * free to use and redistribute this code. But please keep this copyright notice."), which php-src narrowed to
     * routable addresses. The first (FILTER_FLAG_EMAIL_UNICODE) also takes non-ASCII letters and digits.
     */
    private static final String EMAIL_UNICODE_PATTERN = "/^(?!(?:(?:\\x22?\\x5C[\\x00-\\x7E]\\x22?)|(?:\\x22?[^\\x5C\\x22]\\x22?)){255,})(?!(?:(?:\\x22?\\x5C[\\x00-\\x7E]\\x22?)|(?:\\x22?[^\\x5C\\x22]\\x22?)){65,}@)(?:(?:[\\x21\\x23-\\x27\\x2A\\x2B\\x2D\\x2F-\\x39\\x3D\\x3F\\x5E-\\x7E\\pL\\pN]+)|(?:\\x22(?:[\\x01-\\x08\\x0B\\x0C\\x0E-\\x1F\\x21\\x23-\\x5B\\x5D-\\x7F\\pL\\pN]|(?:\\x5C[\\x00-\\x7F]))*\\x22))(?:\\.(?:(?:[\\x21\\x23-\\x27\\x2A\\x2B\\x2D\\x2F-\\x39\\x3D\\x3F\\x5E-\\x7E\\pL\\pN]+)|(?:\\x22(?:[\\x01-\\x08\\x0B\\x0C\\x0E-\\x1F\\x21\\x23-\\x5B\\x5D-\\x7F\\pL\\pN]|(?:\\x5C[\\x00-\\x7F]))*\\x22)))*@(?:(?:(?!.*[^.]{64,})(?:(?:(?:xn--)?[a-z0-9]+(?:-+[a-z0-9]+)*\\.){1,126}){1,}(?:(?:[a-z][a-z0-9]*)|(?:(?:xn--)[a-z0-9]+))(?:-+[a-z0-9]+)*)|(?:\\[(?:(?:IPv6:(?:(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){7})|(?:(?!(?:.*[a-f0-9][:\\]]){7,})(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,5})?::(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,5})?)))|(?:(?:IPv6:(?:(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){5}:)|(?:(?!(?:.*[a-f0-9]:){5,})(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,3})?::(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,3}:)?)))?(?:(?:25[0-5])|(?:2[0-4][0-9])|(?:1[0-9]{2})|(?:[1-9]?[0-9]))(?:\\.(?:(?:25[0-5])|(?:2[0-4][0-9])|(?:1[0-9]{2})|(?:[1-9]?[0-9]))){3}))\\]))$/iDu";
    private static final String EMAIL_PATTERN = "/^(?!(?:(?:\\x22?\\x5C[\\x00-\\x7E]\\x22?)|(?:\\x22?[^\\x5C\\x22]\\x22?)){255,})(?!(?:(?:\\x22?\\x5C[\\x00-\\x7E]\\x22?)|(?:\\x22?[^\\x5C\\x22]\\x22?)){65,}@)(?:(?:[\\x21\\x23-\\x27\\x2A\\x2B\\x2D\\x2F-\\x39\\x3D\\x3F\\x5E-\\x7E]+)|(?:\\x22(?:[\\x01-\\x08\\x0B\\x0C\\x0E-\\x1F\\x21\\x23-\\x5B\\x5D-\\x7F]|(?:\\x5C[\\x00-\\x7F]))*\\x22))(?:\\.(?:(?:[\\x21\\x23-\\x27\\x2A\\x2B\\x2D\\x2F-\\x39\\x3D\\x3F\\x5E-\\x7E]+)|(?:\\x22(?:[\\x01-\\x08\\x0B\\x0C\\x0E-\\x1F\\x21\\x23-\\x5B\\x5D-\\x7F]|(?:\\x5C[\\x00-\\x7F]))*\\x22)))*@(?:(?:(?!.*[^.]{64,})(?:(?:(?:xn--)?[a-z0-9]+(?:-+[a-z0-9]+)*\\.){1,126}){1,}(?:(?:[a-z][a-z0-9]*)|(?:(?:xn--)[a-z0-9]+))(?:-+[a-z0-9]+)*)|(?:\\[(?:(?:IPv6:(?:(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){7})|(?:(?!(?:.*[a-f0-9][:\\]]){7,})(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,5})?::(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,5})?)))|(?:(?:IPv6:(?:(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){5}:)|(?:(?!(?:.*[a-f0-9]:){5,})(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,3})?::(?:[a-f0-9]{1,4}(?::[a-f0-9]{1,4}){0,3}:)?)))?(?:(?:25[0-5])|(?:2[0-4][0-9])|(?:1[0-9]{2})|(?:[1-9]?[0-9]))(?:\\.(?:(?:25[0-5])|(?:2[0-4][0-9])|(?:1[0-9]{2})|(?:[1-9]?[0-9]))){3}))\\]))$/iD";

    private static Object validateEmail(Run run, Object string, long flags) {
        byte[] bytes = run.host.bytes(string);
        if (bytes.length > 320) {
            return failed(run, string, flags);
        }
        Object pattern = run.state.email(run.host, (flags & FLAG_EMAIL_UNICODE) != 0);
        return matchRegexp(run, pattern, bytes) ? string : failed(run, string, flags);
    }

    private static boolean validIpv4(byte[] s, int from, int length, int[] ip) {
        int end = from + length;
        int p = from;
        int n = 0;
        while (p < end) {
            if (s[p] < '0' || s[p] > '9') {
                return false;
            }
            boolean leadingZero = s[p] == '0';
            int m = 1;
            int num = s[p++] - '0';
            while (p < end && s[p] >= '0' && s[p] <= '9') {
                num = num * 10 + (s[p++] - '0');
                if (num > 255 || ++m > 3) {
                    return false;
                }
            }
            if (leadingZero && (num != 0 || m > 1)) {
                return false;
            }
            ip[n++] = num;
            if (n == 4) {
                return p == end;
            } else if (p >= end || s[p++] != '.') {
                return false;
            }
        }
        return false;
    }

    private static boolean validIpv6(byte[] s, int from, int length, int[] ip) {
        if (indexOf(s, from, from + length, ':') < 0) {
            return false;
        }
        int compressedPos = -1;
        int blocks = 0;
        int[] ip4 = new int[4];
        int ipv4 = indexOf(s, from, from + length, '.');
        if (ipv4 >= 0) {
            while (ipv4 > from && s[ipv4 - 1] != ':') {
                ipv4--;
            }
            if (!validIpv4(s, ipv4, length - (ipv4 - from), ip4)) {
                return false;
            }
            length = ipv4 - from;
            if (length < 2) {
                return false;
            }
            if (s[ipv4 - 2] != ':') {
                length--;
            }
            blocks = 2;
        }
        int end = from + length;
        int p = from;
        parse:
        while (p < end) {
            if (s[p] == ':') {
                if (++p >= end) {
                    return false;
                }
                if (s[p] == ':') {
                    if (compressedPos >= 0) {
                        return false;
                    }
                    if (ip != null && blocks < 8) {
                        ip[blocks] = -1;
                    }
                    compressedPos = blocks++;
                    if (++p == end) {
                        if (blocks > 8) {
                            return false;
                        }
                        break parse;
                    }
                } else if (p - 1 == from) {
                    return false;
                }
            }
            int num = 0;
            int n = 0;
            while (p < end && hexValue(s[p] & 0xFF) >= 0) {
                num = 16 * num + hexValue(s[p] & 0xFF);
                n++;
                p++;
            }
            if (ip != null && blocks < 8) {
                ip[blocks] = num;
            }
            if (n < 1 || n > 4) {
                return false;
            }
            if (++blocks > 8) {
                return false;
            }
        }
        if (ip != null && ipv4 >= 0) {
            for (int i = 0; i < 5; i++) {
                ip[i] = 0;
            }
            ip[5] = 0xffff;
            ip[6] = 256 * ip4[0] + ip4[1];
            ip[7] = 256 * ip4[2] + ip4[3];
        } else if (ip != null && compressedPos >= 0 && blocks <= 8) {
            int offset = 8 - blocks;
            for (int i = 7; i > compressedPos + offset; i--) {
                ip[i] = ip[i - offset];
            }
            for (int i = compressedPos + offset; i >= compressedPos; i--) {
                ip[i] = 0;
            }
        }
        return compressedPos >= 0 && blocks <= 8 || blocks == 8;
    }

    private static int indexOf(byte[] s, int from, int to, int b) {
        for (int i = from; i < to; i++) {
            if (s[i] == b) {
                return i;
            }
        }
        return -1;
    }

    private static boolean[] ipv4Status(int[] ip) {
        boolean global = false;
        boolean reserved = false;
        boolean isPrivate = false;
        if (ip[0] == 0) {
            reserved = true;
        } else if (ip[0] == 10) {
            isPrivate = true;
        } else if (ip[0] == 100 && ip[1] >= 64 && ip[1] <= 127) {
            // RFC 6598 - Shared Address Space
        } else if (ip[0] == 127) {
            reserved = true;
        } else if (ip[0] == 169 && ip[1] == 254) {
            reserved = true;
        } else if (ip[0] == 172 && ip[1] >= 16 && ip[1] <= 31) {
            isPrivate = true;
        } else if (ip[0] == 192 && ip[1] == 0 && ip[2] == 0) {
            // RFC 6890 - IETF Protocol Assignments
        } else if (ip[0] == 192 && ip[1] == 0 && ip[2] == 2) {
            // RFC 5737 - Documentation
        } else if (ip[0] == 192 && ip[1] == 88 && ip[2] == 99) {
            global = true;
        } else if (ip[0] == 192 && ip[1] == 168) {
            isPrivate = true;
        } else if (ip[0] == 198 && ip[1] >= 18 && ip[1] <= 19) {
            // RFC 2544 - Benchmarking
        } else if (ip[0] == 198 && ip[1] == 51 && ip[2] == 100 || ip[0] == 203 && ip[1] == 0 && ip[2] == 113) {
            // RFC 5737 - Documentation
        } else if (ip[0] >= 240 && ip[1] <= 255) {
            reserved = true;
        } else {
            return null;
        }
        return new boolean[] {global, reserved, isPrivate};
    }

    private static boolean[] ipv6Status(int[] ip) {
        boolean global = false;
        boolean reserved = false;
        boolean isPrivate = false;
        boolean zeroes = ip[0] == 0 && ip[1] == 0 && ip[2] == 0 && ip[3] == 0 && ip[4] == 0;
        if (zeroes && ip[5] == 0 && ip[6] == 0 && (ip[7] == 0 || ip[7] == 1)) {
            reserved = true;
        } else if (ip[0] == 0x0064 && ip[1] == 0xff9b) {
            global = true;
        } else if (zeroes && ip[5] == 0xffff) {
            reserved = true;
        } else if (ip[0] == 0x0100 && ip[1] == 0 && ip[2] == 0 && ip[3] == 0) {
            // RFC 6666 - Discard-Only Address Block
        } else if (ip[0] == 0x2001 && ip[1] <= 0x01ff) {
            // RFC 4380 / RFC 2928
        } else if (ip[0] == 0x2001 && ip[1] == 0x0db8 || ip[0] == 0x2002) {
            // RFC 3849 / RFC 3056
        } else if (ip[0] >= 0xfc00 && ip[0] <= 0xfdff) {
            isPrivate = true;
        } else if (ip[0] >= 0xfe80 && ip[0] <= 0xfebf) {
            reserved = true;
        } else {
            return null;
        }
        return new boolean[] {global, reserved, isPrivate};
    }

    private static Object validateIp(Run run, Object string, long flags) {
        byte[] s = run.host.bytes(string);
        boolean ipv6;
        if (indexOf(s, 0, s.length, ':') >= 0) {
            ipv6 = true;
        } else if (indexOf(s, 0, s.length, '.') >= 0) {
            ipv6 = false;
        } else {
            return failed(run, string, flags);
        }
        boolean allowIpv4 = (flags & FLAG_IPV4) != 0;
        boolean allowIpv6 = (flags & FLAG_IPV6) != 0;
        if (allowIpv4 != allowIpv6 && ipv6 == allowIpv4) {
            return failed(run, string, flags);
        }
        int[] ip = new int[8];
        boolean[] status;
        if (ipv6) {
            if (!validIpv6(s, 0, s.length, ip)) {
                return failed(run, string, flags);
            }
            status = ipv6Status(ip);
        } else {
            if (!validIpv4(s, 0, s.length, ip)) {
                return failed(run, string, flags);
            }
            status = ipv4Status(ip);
        }
        if (status == null) {
            return string;
        }
        if ((flags & FLAG_GLOBAL_RANGE) != 0 && !status[0] || (flags & FLAG_NO_PRIV_RANGE) != 0 && status[2]
                || (flags & FLAG_NO_RES_RANGE) != 0 && status[1]) {
            return failed(run, string, flags);
        }
        return string;
    }

    private static Object validateMac(Run run, Object string, long flags, Object options) {
        PhpHost host = run.host;
        byte[] s = host.bytes(string);
        byte[] expected = stringOptionBytes(host, options, run.state.keySeparator(host));
        if (expected != null && expected.length != 1) {
            run.raise(host.error("ValueError", run.function
                    + "(): \"separator\" option must be one character long"));
            return failed(run, string, flags);
        }
        int tokens;
        int length;
        int separator;
        if (s.length == 14) {
            tokens = 3;
            length = 4;
            separator = '.';
        } else if (s.length == 17 && (s[2] == '-' || s[2] == ':')) {
            tokens = 6;
            length = 2;
            separator = s[2];
        } else {
            return failed(run, string, flags);
        }
        if (expected != null && separator != (expected[0] & 0xFF)) {
            return failed(run, string, flags);
        }
        long[] ignored = new long[1];
        for (int i = 0; i < tokens; i++) {
            int offset = i * (length + 1);
            if (i < tokens - 1 && s[offset + length] != separator
                    || !parseUnsigned(s, offset, length, 16, ignored)) {
                return failed(run, string, flags);
            }
        }
        return string;
    }

    // ---- sanitizing_filters.c ----

    private static final String ALPHA_DIGITS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final boolean[] URL_CHARS = charSet(ALPHA_DIGITS + "$-_.+" + "!*'()," + "{}|\\^~[]`"
            + "<>#%\"" + ";/?:@&=");
    private static final boolean[] EMAIL_CHARS = charSet(ALPHA_DIGITS + "!#$%&'*+-=?^_`{|}~@.[]");
    private static final boolean[] INT_CHARS = charSet("+-0123456789");
    private static final boolean[] URL_UNENCODED = charSet(ALPHA_DIGITS + "-._");
    private static final byte[] HEX_DIGITS = "0123456789ABCDEF".getBytes(StandardCharsets.ISO_8859_1);

    private static boolean[] charSet(String chars) {
        boolean[] set = new boolean[256];
        for (int i = 0; i < chars.length(); i++) {
            set[chars.charAt(i)] = true;
        }
        return set;
    }

    private static Object keepOnly(PhpHost host, Object string, boolean[] set) {
        byte[] s = host.bytes(string);
        ByteSink out = new ByteSink(s.length);
        for (byte b : s) {
            if (set[b & 0xFF]) {
                out.write(b);
            }
        }
        return out.length() == s.length ? string : host.string(out.toByteArray());
    }

    private static byte[] strip(byte[] s, long flags) {
        if ((flags & (FLAG_STRIP_LOW | FLAG_STRIP_HIGH | FLAG_STRIP_BACKTICK)) == 0) {
            return s;
        }
        ByteSink out = new ByteSink(s.length);
        for (byte b : s) {
            int c = b & 0xFF;
            if (!(c >= 127 && (flags & FLAG_STRIP_HIGH) != 0 || c < 32 && (flags & FLAG_STRIP_LOW) != 0
                    || c == '`' && (flags & FLAG_STRIP_BACKTICK) != 0)) {
                out.write(b);
            }
        }
        return out.toByteArray();
    }

    private static byte[] encodeHtmlBytes(byte[] s, boolean[] encode) {
        ByteSink out = new ByteSink(s.length + 16);
        for (byte b : s) {
            int c = b & 0xFF;
            if (encode[c]) {
                out.write('&');
                out.write('#');
                out.writeLong(c);
                out.write(';');
            } else {
                out.write(b);
            }
        }
        return out.toByteArray();
    }

    private static void encodeFlags(boolean[] encode, long flags) {
        if ((flags & FLAG_ENCODE_AMP) != 0) {
            encode['&'] = true;
        }
        if ((flags & FLAG_ENCODE_LOW) != 0) {
            Arrays.fill(encode, 0, 32, true);
        }
        if ((flags & FLAG_ENCODE_HIGH) != 0) {
            Arrays.fill(encode, 127, 256, true);
        }
    }

    private static Object unsafeRaw(Run run, Object string, long flags) {
        PhpHost host = run.host;
        byte[] bytes = host.bytes(string);
        if (flags != 0 && bytes.length > 0) {
            byte[] s = strip(bytes, flags);
            boolean[] encode = new boolean[256];
            encodeFlags(encode, flags);
            return host.string(encodeHtmlBytes(s, encode));
        } else if ((flags & FLAG_EMPTY_STRING_NULL) != 0 && bytes.length == 0) {
            return host.nil();
        }
        return string;
    }

    private static Object sanitizeString(Run run, Object string, long flags) {
        PhpHost host = run.host;
        byte[] s = strip(host.bytes(string), flags);
        boolean[] encode = new boolean[256];
        if ((flags & FLAG_NO_ENCODE_QUOTES) == 0) {
            encode['\''] = true;
            encode['"'] = true;
        }
        encodeFlags(encode, flags);
        byte[] stripped = StripTagsCore.strip(encodeHtmlBytes(s, encode), null, true);
        if (stripped.length == 0) {
            return (flags & FLAG_EMPTY_STRING_NULL) != 0 ? host.nil() : run.state.empty(host);
        }
        return host.string(stripped);
    }

    private static Object sanitizeEncoded(Run run, Object string, long flags) {
        PhpHost host = run.host;
        byte[] s = strip(host.bytes(string), flags);
        ByteSink out = new ByteSink(s.length * 3);
        for (byte b : s) {
            int c = b & 0xFF;
            if (URL_UNENCODED[c]) {
                out.write(b);
            } else {
                out.write('%');
                out.write(HEX_DIGITS[c >> 4]);
                out.write(HEX_DIGITS[c & 15]);
            }
        }
        return host.string(out.toByteArray());
    }

    private static Object sanitizeSpecialChars(Run run, Object string, long flags) {
        PhpHost host = run.host;
        byte[] s = strip(host.bytes(string), flags);
        boolean[] encode = new boolean[256];
        encode['\''] = true;
        encode['"'] = true;
        encode['<'] = true;
        encode['>'] = true;
        encode['&'] = true;
        Arrays.fill(encode, 0, 32, true);
        if ((flags & FLAG_ENCODE_HIGH) != 0) {
            Arrays.fill(encode, 127, 256, true);
        }
        return host.string(encodeHtmlBytes(s, encode));
    }

    private static Object sanitizeFullSpecialChars(Run run, Object string, long flags) {
        PhpHost host = run.host;
        long quotes = (flags & FLAG_NO_ENCODE_QUOTES) == 0 ? 3L : 0L;
        byte[] old = host.bytes(string);
        byte[] escaped = HtmlCore.escape(old, true, quotes, null, false);
        return escaped == old ? string : escaped.length == 0 ? run.state.empty(host) : host.string(escaped);
    }

    private static Object sanitizeNumberFloat(PhpHost host, Object string, long flags) {
        boolean[] set = INT_CHARS.clone();
        if ((flags & FLAG_ALLOW_FRACTION) != 0) {
            set['.'] = true;
        }
        if ((flags & FLAG_ALLOW_THOUSAND) != 0) {
            set[','] = true;
        }
        if ((flags & FLAG_ALLOW_SCIENTIFIC) != 0) {
            set['e'] = true;
            set['E'] = true;
        }
        return keepOnly(host, string, set);
    }

    private static Object sanitizeAddSlashes(PhpHost host, Object string) {
        return host.string(StringCore.addslashes(host.bytes(string)));
    }

    // ---- callback_filter.c ----

    private static Object applyCallback(Run run, Object string, Object options) {
        PhpHost host = run.host;
        Object callable = options == null || options == PhpHost.MISSING ? null : host.deref(options);
        if (callable == null || host.isNull(callable) || !host.isCallable(callable)) {
            run.raise(host.error("TypeError", run.function + "(): Option must be a valid callback"));
            return host.nil();
        }
        if (run.pending != null) {
            // zend_call_function calls nothing while an exception is out
            return host.nil();
        }
        host.hold(callable);
        Object result = null;
        Throwable thrown = null;
        try {
            result = host.callUser(callable, string);
        } catch (RuntimeException | Error ex) {
            thrown = ex;
        }
        thrown = host.unheld(callable, thrown);
        if (thrown != null) {
            run.pend(thrown);
            run.release(result);
            return host.nil();
        }
        return result;
    }

    // ---- C strings ----

    private static byte[] cMessage(String before, byte[] middle, String after) {
        int nul = indexOf(middle, 0, middle.length, 0);
        int len = nul < 0 ? middle.length : nul;
        ByteSink out = new ByteSink(before.length() + len + after.length());
        out.ascii(before);
        out.write(middle, 0, len);
        out.ascii(after);
        return out.toByteArray();
    }
}
