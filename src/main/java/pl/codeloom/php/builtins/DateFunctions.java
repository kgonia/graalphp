package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.DateCore;
import pl.codeloom.php.core.DateTimeCore;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpClass;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.PhpObject;
import pl.codeloom.php.runtime.PhpThrowable;
import pl.codeloom.php.runtime.Str;

/**
 * ext/date on Truffle PHP: Args parses, the shared core's {@link DateCore} (date(), strtotime(), mktime(),
 * date_parse(), the timezone lists, the clocks, as for B1) and {@link DateTimeCore} (the logic of the prelude's date
 * classes, src/main/php/prelude/date.php, which keeps a date as its timestamp, microseconds and zone name) do the
 * rest.
 */
final class DateFunctions {
    private DateFunctions() {
    }

    static void register(Registry r) {
        r.fn("date", (context, a) -> date(context, a, "date", true));
        r.fn("gmdate", (context, a) -> date(context, a, "gmdate", false));
        r.fn("idate", DateFunctions::idate);
        r.fn("mktime", (context, a) -> mktime(context, a, "mktime", false));
        r.fn("gmmktime", (context, a) -> mktime(context, a, "gmmktime", true));
        r.fn("checkdate", DateFunctions::checkdate);
        r.fn("strtotime", DateFunctions::strtotime);
        r.fn("time", a -> DateCore.time());
        r.fn("microtime", (context, a) -> DateCore.microtime(TruffleCoreHost.of(context),
                Args.has(a, 0) && Args.bool(context, a, 0, "microtime", "as_float")));
        r.fn("gettimeofday", (context, a) -> gettimeofday(context, a));
        r.fn("hrtime", (context, a) -> DateCore.hrtime(TruffleCoreHost.of(context),
                Args.has(a, 0) && Args.bool(context, a, 0, "hrtime", "as_number")));
        r.fn("getdate", DateFunctions::getdate);
        r.fn("localtime", DateFunctions::localtime);
        r.fn("strftime", (context, a) -> strftime(context, a, "strftime", false));
        r.fn("gmstrftime", (context, a) -> strftime(context, a, "gmstrftime", true));
        r.fn("date_parse", DateFunctions::dateParse);
        r.fn("date_parse_from_format", DateFunctions::dateParseFromFormat);
        r.fn("date_default_timezone_set", DateFunctions::defaultTimezoneSet);
        r.fn("date_default_timezone_get", (context, a) -> DateCore.defaultTimezoneGet(TruffleCoreHost.of(context)));
        r.fn("timezone_identifiers_list", DateFunctions::identifiers);
        r.fn("timezone_abbreviations_list", (context, a) -> DateCore.abbreviations(TruffleCoreHost.of(context)));
        r.fn("timezone_name_from_abbr", DateFunctions::nameFromAbbr);
        r.fn("timezone_version_get", (context, a) -> DateCore.version(TruffleCoreHost.of(context)));

        // ---- the procedural API over the prelude's date classes ----
        r.fn("date_create", (context, a) -> construct(context, "DateTime", a));
        r.fn("date_create_immutable", (context, a) -> construct(context, "DateTimeImmutable", a));
        r.fn("date_create_from_format", (context, a) -> staticCall(context, "DateTime", "createfromformat", a));
        r.fn("date_create_immutable_from_format", (context, a) -> staticCall(context, "DateTimeImmutable",
                "createfromformat", a));
        r.fn("timezone_open", (context, a) -> {
            if (Args.count(a) == 0) {
                return construct(context, "DateTimeZone", a);
            }
            // Z_PARAM_PATH_STR, before the constructor (whose throws construct() turns into false): a Stringable is
            // converted once, then its string checked for a NUL
            TruffleString zone = Args.string(context, a, 0, "timezone_open", "timezone", false);
            if (Str.java(zone).indexOf('\0') >= 0) {
                throw new PhpError("ValueError", "timezone_open(): Argument #1 ($timezone) must not contain any "
                        + "null bytes");
            }
            Object[] converted = a.clone();
            converted[pl.codeloom.php.runtime.PhpFunction.ARG_FIRST] = zone;
            return construct(context, "DateTimeZone", converted);
        });
        r.fn("date_format", a -> method(a, "format"));
        r.fn("date_timestamp_get", a -> method(a, "gettimestamp"));
        r.fn("date_timezone_get", a -> method(a, "gettimezone"));
        r.fn("date_offset_get", a -> method(a, "getoffset"));
        r.fn("date_timezone_set", a -> method(a, "settimezone"));
        r.fn("date_modify", (context, a) -> {
            try {
                return method(a, "modify");
            } catch (PhpThrowable e) {
                // PHP 8.3: the method throws, the function warns with the same reason and returns false
                PhpObject thrown = e.toThrowable(context);
                if (!thrown.getPhpClass().getLowerName().equals("datemalformedstringexception")) {
                    throw e;
                }
                String message = Str.java((TruffleString) thrown.getProperty("message"));
                ErrorFunctions.raise(context, ErrorFunctions.E_WARNING,
                        Str.of("date_modify(): " + message.substring(message.indexOf("::modify(): ") + 12)),
                        pl.codeloom.php.runtime.SourceLocation.current());
                return Boolean.FALSE;
            }
        });
        r.fn("date_add", a -> method(a, "add"));
        r.fn("date_sub", a -> method(a, "sub"));
        r.fn("date_diff", a -> method(a, "diff"));
        r.fn("timezone_name_get", a -> method(a, "getname"));
        r.fn("timezone_offset_get", a -> method(a, "getoffset"));

        // ---- the prelude's internals: a date is [timestamp, microseconds, zone name] ----
        r.fn("truffle\\timezone_name", (context, a) -> DateTimeCore.zoneName(TruffleCoreHost.of(context),
                Str.readBytes(Args.str(a, 0))));
        r.fn("truffle\\timezone_type", (context, a) -> DateTimeCore.zoneType(TruffleCoreHost.of(context),
                Str.java(Args.str(a, 0))));
        // timezone_display(zone): the kept zone name as getName() and serialize() spell it
        r.fn("truffle\\timezone_display",
                (context, a) -> Str.of(DateTimeCore.displayName(Str.java(Args.str(a, 0)))));
        // timezone_identifiers(group, country or null): DateTimeZone::listIdentifiers()
        r.fn("truffle\\timezone_identifiers", (context, a) -> DateCore.identifiers(TruffleCoreHost.of(context),
                "DateTimeZone::listIdentifiers", Args.lng(a, 0, 2047),
                Args.get(a, 1) instanceof TruffleString country ? Str.readBytes(country) : null));
        r.fn("truffle\\timezone_offset", (context, a) -> DateTimeCore.offset(TruffleCoreHost.of(context),
                Str.java(Args.str(a, 0)), Args.lng(a, 1, 0)));
        // date_format(format, timestamp, zone, microseconds)
        r.fn("truffle\\date_format", (context, a) -> format(context, a));
        // date_initialize(datetime, format or null, zone or null): the date, a parse failure's message, or false
        r.fn("truffle\\date_initialize", DateFunctions::initialize);
        // date_modify(modifier, timestamp, microseconds, zone): the date, or the parse failure's message
        r.fn("truffle\\date_modify", (context, a) -> {
            Object result = DateTimeCore.modify(TruffleCoreHost.of(context), value(a, 1),
                    Str.readBytes(Args.str(a, 0)));
            return result instanceof DateTimeCore.Value v ? date(v) : Str.of((String) result);
        });
        // date_set(timestamp, microseconds, zone, year, month, day)
        r.fn("truffle\\date_set", (context, a) -> date(DateTimeCore.setDate(TruffleCoreHost.of(context),
                value(a, 0), Args.lng(a, 3, 0), Args.lng(a, 4, 0), Args.lng(a, 5, 0))));
        // time_set(timestamp, microseconds, zone, hour, minute, second, microsecond)
        r.fn("truffle\\time_set", (context, a) -> date(DateTimeCore.setTime(TruffleCoreHost.of(context),
                value(a, 0), Args.lng(a, 3, 0), Args.lng(a, 4, 0), Args.lng(a, 5, 0), Args.lng(a, 6, 0))));
        // date_add(timestamp, microseconds, zone, y, m, d, h, i, s, us, invert, civil, sign)
        r.fn("truffle\\date_add", (context, a) -> {
            long[] parts = new long[7];
            for (int i = 0; i < 7; i++) {
                parts[i] = Args.lng(a, 3 + i, 0);
            }
            return date(DateTimeCore.add(TruffleCoreHost.of(context), value(a, 0), parts, Args.bool(a, 10, false),
                    Args.bool(a, 11, false), (int) Args.lng(a, 12, 1)));
        });
        // date_diff(timestamp, microseconds, zone, timestamp, microseconds, zone): y m d h i s us invert days
        r.fn("truffle\\date_diff", (context, a) -> {
            long[] parts = DateTimeCore.diff(TruffleCoreHost.of(context), value(a, 0), value(a, 3));
            Object[] values = new Object[parts.length];
            for (int i = 0; i < parts.length; i++) {
                values[i] = parts[i];
            }
            return PhpArray.list(values);
        });
        // date_parse(datetime, base, zone): strtotime() against a base in a zone, or false
        r.fn("truffle\\date_parse", (context, a) -> {
            Long result = DateTimeCore.strtotime(TruffleCoreHost.of(context), Str.readBytes(Args.str(a, 0)),
                    Args.lng(a, 1, 0), Str.java(Args.str(a, 2)));
            return result == null ? (Object) Boolean.FALSE : result;
        });
    }

    // ---- the procedural functions ----

    private static byte[] string(PhpContext context, Object[] a, int index, String function, String name) {
        return Str.readBytes(Args.string(context, a, index, function, name, false));
    }

    /** Z_PARAM_LONG_OR_NULL: null when not passed or null. */
    private static Long nullableLong(PhpContext context, Object[] a, int index, String function, String name) {
        if (!Args.has(a, index) || Args.get(a, index) == PhpNull.NULL) {
            return null;
        }
        return Args.integer(context, a, index, function, name, "?int");
    }

    private static long integer(PhpContext context, Object[] a, int index, String function, String name) {
        return Args.integer(context, a, index, function, name, "int");
    }

    @TruffleBoundary
    private static Object date(PhpContext context, Object[] a, String function, boolean localtime) {
        byte[] format = string(context, a, 0, function, "format");
        return DateCore.date(TruffleCoreHost.of(context), format, nullableLong(context, a, 1, function, "timestamp"),
                localtime);
    }

    @TruffleBoundary
    private static Object idate(PhpContext context, Object[] a) {
        byte[] format = string(context, a, 0, "idate", "format");
        return DateCore.idate(TruffleCoreHost.of(context), format, nullableLong(context, a, 1, "idate", "timestamp"));
    }

    @TruffleBoundary
    private static Object mktime(PhpContext context, Object[] a, String function, boolean gmt) {
        long hour = integer(context, a, 0, function, "hour");
        return DateCore.mktime(TruffleCoreHost.of(context), hour, nullableLong(context, a, 1, function, "minute"),
                nullableLong(context, a, 2, function, "second"), nullableLong(context, a, 3, function, "month"),
                nullableLong(context, a, 4, function, "day"), nullableLong(context, a, 5, function, "year"), gmt);
    }

    @TruffleBoundary
    private static Object checkdate(PhpContext context, Object[] a) {
        return DateCore.checkdate(integer(context, a, 0, "checkdate", "month"),
                integer(context, a, 1, "checkdate", "day"), integer(context, a, 2, "checkdate", "year"));
    }

    @TruffleBoundary
    private static Object strtotime(PhpContext context, Object[] a) {
        byte[] time = string(context, a, 0, "strtotime", "datetime");
        return DateCore.strtotime(TruffleCoreHost.of(context), time,
                nullableLong(context, a, 1, "strtotime", "baseTimestamp"));
    }

    @TruffleBoundary
    private static Object gettimeofday(PhpContext context, Object[] a) {
        return DateCore.gettimeofday(TruffleCoreHost.of(context),
                Args.has(a, 0) && Args.bool(context, a, 0, "gettimeofday", "as_float"));
    }

    @TruffleBoundary
    private static Object getdate(PhpContext context, Object[] a) {
        return DateCore.getdate(TruffleCoreHost.of(context), nullableLong(context, a, 0, "getdate", "timestamp"));
    }

    @TruffleBoundary
    private static Object localtime(PhpContext context, Object[] a) {
        Long timestamp = nullableLong(context, a, 0, "localtime", "timestamp");
        boolean associative = Args.has(a, 1) && Args.bool(context, a, 1, "localtime", "associative");
        return DateCore.localtime(TruffleCoreHost.of(context), timestamp, associative);
    }

    @TruffleBoundary
    private static Object strftime(PhpContext context, Object[] a, String function, boolean gmt) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        // #[\Deprecated]: the engine's deprecation comes before the parameters are read
        host.deprecated("Function " + function + "() is deprecated since 8.1, use IntlDateFormatter::format() "
                + "instead");
        byte[] format = string(context, a, 0, function, "format");
        return DateCore.strftime(host, format, nullableLong(context, a, 1, function, "timestamp"), gmt);
    }

    @TruffleBoundary
    private static Object dateParse(PhpContext context, Object[] a) {
        return DateCore.dateParse(TruffleCoreHost.of(context), string(context, a, 0, "date_parse", "datetime"));
    }

    @TruffleBoundary
    private static Object dateParseFromFormat(PhpContext context, Object[] a) {
        byte[] format = string(context, a, 0, "date_parse_from_format", "format");
        byte[] date = string(context, a, 1, "date_parse_from_format", "datetime");
        for (byte b : date) {
            if (b == 0) {
                throw new PhpError("ValueError", "date_parse_from_format(): Argument #2 ($datetime) must not contain"
                        + " any null bytes");
            }
        }
        return DateCore.dateParseFromFormat(TruffleCoreHost.of(context), format, date);
    }

    @TruffleBoundary
    private static Object defaultTimezoneSet(PhpContext context, Object[] a) {
        return DateCore.defaultTimezoneSet(TruffleCoreHost.of(context),
                string(context, a, 0, "date_default_timezone_set", "timezoneId"));
    }

    @TruffleBoundary
    private static Object identifiers(PhpContext context, Object[] a) {
        long group = Args.has(a, 0) ? integer(context, a, 0, "timezone_identifiers_list", "timezoneGroup") : 2047;
        TruffleString country = Args.has(a, 1)
                ? Args.string(context, a, 1, "timezone_identifiers_list", "countryCode", true) : null;
        return DateCore.identifiers(TruffleCoreHost.of(context), group,
                country == null ? null : Str.readBytes(country));
    }

    @TruffleBoundary
    private static Object nameFromAbbr(PhpContext context, Object[] a) {
        byte[] abbr = string(context, a, 0, "timezone_name_from_abbr", "abbr");
        long offset = Args.has(a, 1) ? integer(context, a, 1, "timezone_name_from_abbr", "utcOffset") : -1;
        long isdst = Args.has(a, 2) ? integer(context, a, 2, "timezone_name_from_abbr", "isDST") : -1;
        return DateCore.nameFromAbbr(TruffleCoreHost.of(context), abbr, offset, isdst);
    }

    /** php_format_date(format, timestamp, localtime = 1): the moment in the context's default timezone. */
    @TruffleBoundary
    static TruffleString formatLocal(PhpContext context, String format, long timestamp) {
        return Str.of(DateCore.formatLocal(TruffleCoreHost.of(context), format, timestamp));
    }

    // ---- the prelude's internals ----

    /** A prelude date from the arguments at index: timestamp, microseconds, zone name. */
    private static DateTimeCore.Value value(Object[] a, int index) {
        return new DateTimeCore.Value(Args.lng(a, index, 0), Args.lng(a, index + 1, 0),
                Str.java(Args.str(a, index + 2)));
    }

    private static PhpArray date(DateTimeCore.Value value) {
        return PhpArray.list(new Object[] {value.sse(), value.us(), Str.of(value.zone())});
    }

    @TruffleBoundary
    private static Object format(PhpContext context, Object[] a) {
        DateTimeCore.Value value = new DateTimeCore.Value(Args.lng(a, 1, 0), Args.lng(a, 3, 0),
                Str.java(Args.str(a, 2)));
        return Str.of(DateTimeCore.format(TruffleCoreHost.of(context), Str.readBytes(Args.str(a, 0)), value));
    }

    @TruffleBoundary
    private static Object initialize(PhpContext context, Object[] a) {
        long micros = DateCore.micros();
        Object format = Args.get(a, 1, PhpNull.NULL);
        Object zone = Args.get(a, 2, PhpNull.NULL);
        Object result = DateTimeCore.initialize(TruffleCoreHost.of(context), Str.readBytes(Args.str(a, 0)),
                format == PhpNull.NULL ? null : Str.readBytes((TruffleString) format),
                zone == PhpNull.NULL ? null : Str.java((TruffleString) zone), Math.floorDiv(micros, 1_000_000L),
                Math.floorMod(micros, 1_000_000L));
        if (result instanceof DateTimeCore.Value v) {
            return date(v);
        }
        return result == null ? (Object) Boolean.FALSE : Str.of((String) result);
    }

    /** new Class(...args), or false if the constructor throws (date_create() and timezone_open() don't throw). */
    @TruffleBoundary
    private static Object construct(PhpContext context, String className, Object[] a) {
        PhpObject object = context.getClass(className).instantiate();
        // held while the constructor runs, as `new`'s temporary holds it
        object.addRef();
        try {
            pl.codeloom.php.runtime.Refcount.done(object.callMethod("__construct", arguments(a, 0)));
        } catch (PhpThrowable e) {
            object.release();
            return Boolean.FALSE;
        }
        object.disown();
        return object;
    }

    @TruffleBoundary
    private static Object staticCall(PhpContext context, String className, String method, Object[] a) {
        PhpClass phpClass = context.getClass(className);
        return phpClass.findMethod(method).invoke(null, phpClass, arguments(a, 0));
    }

    /** $object->method(...rest) for the procedural forms: date_format($date, $format) is $date->format($format). */
    @TruffleBoundary
    private static Object method(Object[] a, String method) {
        if (!(Args.get(a, 0) instanceof PhpObject object)) {
            throw new PhpError("TypeError", "Argument #1 must be a date object");
        }
        return object.callMethod(method, arguments(a, 1));
    }

    private static Object[] arguments(Object[] a, int from) {
        Object[] values = new Object[Math.max(0, Args.count(a) - from)];
        for (int i = 0; i < values.length; i++) {
            values[i] = Args.get(a, from + i);
        }
        return values;
    }
}
