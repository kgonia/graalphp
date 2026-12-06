package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.DateCore;
import pl.codeloom.php.core.DateTimeCore;
import pl.codeloom.php.core.Timelib;

/**
 * ext/date's procedural functions, OOP classes ({@link B1DateClasses}, {@link B1DatePeriod}) and ext/standard's clocks
 * on B1: zend_parse_parameters here, the shared core's {@link DateCore} and {@link DateTimeCore} for the rest.
 */
final class B1DateBuiltins extends B1Module {
    private static final int TIMEZONE_GET = 0, TIMEZONE_SET = 1, DATE = 2, GMDATE = 3, IDATE = 4, MKTIME = 5,
            GMMKTIME = 6, CHECKDATE = 7, STRTOTIME = 8, TIME = 9, MICROTIME = 10, HRTIME = 11, GETTIMEOFDAY = 12,
            GETDATE = 13, LOCALTIME = 14, STRFTIME = 15, GMSTRFTIME = 16, DATE_PARSE = 17,
            DATE_PARSE_FROM_FORMAT = 18, IDENTIFIERS = 19, ABBREVIATIONS = 20, NAME_FROM_ABBR = 21, VERSION = 22,
            DATE_CREATE = 23, DATE_CREATE_IMMUTABLE = 24, DATE_CREATE_FROM_FORMAT = 25,
            DATE_CREATE_IMMUTABLE_FROM_FORMAT = 26, DATE_FORMAT = 27, DATE_MODIFY = 28, DATE_ADD = 29, DATE_SUB = 30,
            DATE_DIFF = 31, DATE_TIMEZONE_GET = 32, DATE_TIMEZONE_SET = 33, DATE_TIMESTAMP_GET = 34,
            DATE_TIMESTAMP_SET = 35, DATE_OFFSET_GET = 36, DATE_DATE_SET = 37, DATE_ISODATE_SET = 38,
            DATE_TIME_SET = 39, DATE_GET_LAST_ERRORS = 40, TIMEZONE_OPEN = 41, TIMEZONE_NAME_GET = 42,
            TIMEZONE_OFFSET_GET = 43, TIMEZONE_TRANSITIONS_GET = 44, TIMEZONE_LOCATION_GET = 45,
            DATE_INTERVAL_CREATE_FROM_DATE_STRING = 46, DATE_INTERVAL_FORMAT = 47;

    static void register(B1BuiltinRegistry.Builder b) {
        B1DateBuiltins m = new B1DateBuiltins();
        b.add("date_default_timezone_get", m, TIMEZONE_GET);
        b.add("date_default_timezone_set", m, TIMEZONE_SET);
        b.add("date", m, DATE);
        b.add("gmdate", m, GMDATE);
        b.add("idate", m, IDATE);
        b.add("mktime", m, MKTIME);
        b.add("gmmktime", m, GMMKTIME);
        b.add("checkdate", m, CHECKDATE);
        b.add("strtotime", m, STRTOTIME);
        b.add("time", m, TIME);
        b.add("microtime", m, MICROTIME);
        b.add("hrtime", m, HRTIME);
        b.add("gettimeofday", m, GETTIMEOFDAY);
        b.add("getdate", m, GETDATE);
        b.add("localtime", m, LOCALTIME);
        b.add("strftime", m, STRFTIME);
        b.add("gmstrftime", m, GMSTRFTIME);
        b.add("date_parse", m, DATE_PARSE);
        b.add("date_parse_from_format", m, DATE_PARSE_FROM_FORMAT);
        b.add("timezone_identifiers_list", m, IDENTIFIERS);
        b.add("timezone_abbreviations_list", m, ABBREVIATIONS);
        b.add("timezone_name_from_abbr", m, NAME_FROM_ABBR);
        b.add("timezone_version_get", m, VERSION);

        b.add("date_create", m, DATE_CREATE);
        b.add("date_create_immutable", m, DATE_CREATE_IMMUTABLE);
        b.add("date_create_from_format", m, DATE_CREATE_FROM_FORMAT);
        b.add("date_create_immutable_from_format", m, DATE_CREATE_IMMUTABLE_FROM_FORMAT);
        b.add("date_format", m, DATE_FORMAT);
        b.add("date_modify", m, DATE_MODIFY);
        b.add("date_add", m, DATE_ADD);
        b.add("date_sub", m, DATE_SUB);
        b.add("date_diff", m, DATE_DIFF);
        b.add("date_timezone_get", m, DATE_TIMEZONE_GET);
        b.add("date_timezone_set", m, DATE_TIMEZONE_SET);
        b.add("date_timestamp_get", m, DATE_TIMESTAMP_GET);
        b.add("date_timestamp_set", m, DATE_TIMESTAMP_SET);
        b.add("date_offset_get", m, DATE_OFFSET_GET);
        b.add("date_date_set", m, DATE_DATE_SET);
        b.add("date_isodate_set", m, DATE_ISODATE_SET);
        b.add("date_time_set", m, DATE_TIME_SET);
        b.add("date_get_last_errors", m, DATE_GET_LAST_ERRORS);
        b.add("timezone_open", m, TIMEZONE_OPEN);
        b.add("timezone_name_get", m, TIMEZONE_NAME_GET);
        b.add("timezone_offset_get", m, TIMEZONE_OFFSET_GET);
        b.add("timezone_transitions_get", m, TIMEZONE_TRANSITIONS_GET);
        b.add("timezone_location_get", m, TIMEZONE_LOCATION_GET);
        b.add("date_interval_create_from_date_string", m, DATE_INTERVAL_CREATE_FROM_DATE_STRING);
        b.add("date_interval_format", m, DATE_INTERVAL_FORMAT);

        B1DateClasses.registerClasses(b);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (fn.id == STRFTIME || fn.id == GMSTRFTIME) {
            host(ctx).deprecated("Function " + fn.name + "() is deprecated since 8.1, use "
                    + "IntlDateFormatter::format() instead");
        }
        boolean objects = false;
        for (Object arg : args) objects |= arg instanceof B1Object;
        if (!objects) return call(ctx, fn, args, null);
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try { result = call(ctx, fn, args, held); }
        catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    /** A string parameter, its object given up once converted (when the arguments are held). */
    private static byte[] string(B1RequestContext ctx, B1Builtin fn, Object[] args, int index, Object[] held) {
        byte[] s = str(ctx, fn, args[index], index);
        if (held != null) converted(ctx, held, index);
        return s;
    }

    private static Object call(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        if (fn.id >= DATE_CREATE) return callDateObject(ctx, fn, args, held);
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case TIMEZONE_GET: return DateCore.defaultTimezoneGet(host);
            case TIMEZONE_SET: return DateCore.defaultTimezoneSet(host, string(ctx, fn, args, 0, held));
            case DATE, GMDATE: {
                byte[] format = string(ctx, fn, args, 0, held);
                return DateCore.date(host, format, nullableLng(ctx, fn, args, 1), fn.id == DATE);
            }
            case IDATE: {
                byte[] format = string(ctx, fn, args, 0, held);
                return DateCore.idate(host, format, nullableLng(ctx, fn, args, 1));
            }
            case MKTIME, GMMKTIME: {
                long hour = lng(ctx, fn, args[0], 0);
                return DateCore.mktime(host, hour, nullableLng(ctx, fn, args, 1), nullableLng(ctx, fn, args, 2),
                        nullableLng(ctx, fn, args, 3), nullableLng(ctx, fn, args, 4), nullableLng(ctx, fn, args, 5),
                        fn.id == GMMKTIME);
            }
            case CHECKDATE:
                return DateCore.checkdate(lng(ctx, fn, args[0], 0), lng(ctx, fn, args[1], 1), lng(ctx, fn, args[2], 2));
            case STRTOTIME: {
                byte[] time = string(ctx, fn, args, 0, held);
                return DateCore.strtotime(host, time, nullableLng(ctx, fn, args, 1));
            }
            case TIME: return DateCore.time();
            case MICROTIME: return DateCore.microtime(host, bool(ctx, fn, args, 0, false));
            case HRTIME: return DateCore.hrtime(host, bool(ctx, fn, args, 0, false));
            case GETTIMEOFDAY: return DateCore.gettimeofday(host, bool(ctx, fn, args, 0, false));
            case GETDATE: return DateCore.getdate(host, nullableLng(ctx, fn, args, 0));
            case LOCALTIME: {
                Long timestamp = nullableLng(ctx, fn, args, 0);
                return DateCore.localtime(host, timestamp, bool(ctx, fn, args, 1, false));
            }
            case STRFTIME, GMSTRFTIME: {
                byte[] format = string(ctx, fn, args, 0, held);
                return DateCore.strftime(host, format, nullableLng(ctx, fn, args, 1), fn.id == GMSTRFTIME);
            }
            case DATE_PARSE: return DateCore.dateParse(host, string(ctx, fn, args, 0, held));
            case DATE_PARSE_FROM_FORMAT: {
                byte[] format = string(ctx, fn, args, 0, held);
                byte[] date = string(ctx, fn, args, 1, held);
                for (byte b : date) {
                    if (b == 0) throw valueError(ctx, fn, 1, "must not contain any null bytes");
                }
                return DateCore.dateParseFromFormat(host, format, date);
            }
            case IDENTIFIERS: {
                long group = lng(ctx, fn, args, 0, 2047);
                byte[] country = has(args, 1) && args[1] != null
                        ? CoreArgs.string(host, args[1], fn.name, 2, fn.paramName(1), "?string") : null;
                if (held != null && has(args, 1)) converted(ctx, held, 1);
                return DateCore.identifiers(host, group, country);
            }
            case ABBREVIATIONS: return DateCore.abbreviations(host);
            case NAME_FROM_ABBR: {
                byte[] abbr = string(ctx, fn, args, 0, held);
                return DateCore.nameFromAbbr(host, abbr, lng(ctx, fn, args, 1, -1), lng(ctx, fn, args, 2, -1));
            }
            case VERSION: return DateCore.version(host);
            default: throw new IllegalStateException(fn.name);
        }
    }

    private static Object callDateObject(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case DATE_CREATE, DATE_CREATE_IMMUTABLE: {
                boolean imm = fn.id == DATE_CREATE_IMMUTABLE;
                byte[] dtBytes = has(args, 0)
                        ? B1DateClasses.stripTrailingAfterNul(string(ctx, fn, args, 0, held))
                        : new byte[] {'n', 'o', 'w'};
                String zone = B1DateClasses.optionalTimezoneArg(ctx, fn.name, arg(args, 1), 2, fn.paramName(1));
                long micros = DateCore.micros();
                Object res = DateTimeCore.initialize(host, dtBytes, null, zone,
                        Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L));
                if (!(res instanceof DateTimeCore.Value val)) return Boolean.FALSE;
                return B1DateClasses.instantiateDate(ctx, ctx.classDefinition(imm ? "datetimeimmutable" : "datetime"),
                        imm, val);
            }
            case DATE_CREATE_FROM_FORMAT, DATE_CREATE_IMMUTABLE_FROM_FORMAT: {
                boolean imm = fn.id == DATE_CREATE_IMMUTABLE_FROM_FORMAT;
                byte[] fmt = B1DateClasses.stripTrailingAfterNul(string(ctx, fn, args, 0, held));
                byte[] dtBytes = string(ctx, fn, args, 1, held);
                B1DateClasses.checkNoNullBytes(ctx, fn.name, dtBytes, 2, fn.paramName(1));
                String zone = B1DateClasses.optionalTimezoneArg(ctx, fn.name, arg(args, 2), 3, fn.paramName(2));
                long micros = DateCore.micros();
                Object res = DateTimeCore.initialize(host, dtBytes, fmt, zone,
                        Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L));
                if (!(res instanceof DateTimeCore.Value val)) return Boolean.FALSE;
                return B1DateClasses.instantiateDate(ctx, ctx.classDefinition(imm ? "datetimeimmutable" : "datetime"),
                        imm, val);
            }
            case DATE_FORMAT: {
                B1DateState.DateObj dt = B1DateClasses.requiredDateInterfaceArg(ctx, fn.name, args[0], 1, fn.paramName(0));
                byte[] fmt = string(ctx, fn, args, 1, held);
                return text(DateTimeCore.format(host, fmt, dt.value).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            }
            case DATE_MODIFY: {
                B1DateState.DateObj dt = B1DateClasses.requiredSpecificDateArg(ctx, fn.name, args[0], 1,
                        fn.paramName(0), false);
                byte[] mod = B1DateClasses.stripTrailingAfterNul(string(ctx, fn, args, 1, held));
                Object res = DateTimeCore.modify(host, dt.value, mod);
                if (res instanceof String err) {
                    host.warning("date_modify(): " + err);
                    return Boolean.FALSE;
                }
                dt.value = (DateTimeCore.Value) res;
                return out(args[0]);
            }
            case DATE_ADD, DATE_SUB: {
                B1DateState.DateObj dt = B1DateClasses.requiredSpecificDateArg(ctx, fn.name, args[0], 1,
                        fn.paramName(0), false);
                B1DateState.IntervalObj iv = B1DateClasses.requiredIntervalArg(ctx, fn.name, args[1], 2, fn.paramName(1));
                DateTimeCore.Value next = DateTimeCore.addRel(host, dt.value, iv.rel, iv.hasDays,
                        fn.id == DATE_ADD ? 1 : -1);
                if (next == null) {
                    host.warning("date_sub(): Only non-special relative time specifications are supported for subtraction");
                    return out(args[0]);
                }
                dt.value = next;
                return out(args[0]);
            }
            case DATE_DIFF: {
                B1DateState.DateObj base = B1DateClasses.requiredDateInterfaceArg(ctx, fn.name, args[0], 1, fn.paramName(0));
                B1DateState.DateObj target = B1DateClasses.requiredDateInterfaceArg(ctx, fn.name, args[1], 2, fn.paramName(1));
                boolean abs = bool(ctx, fn, args, 2, false);
                return B1DateClasses.makeDiffInterval(ctx, host, base.value, target.value, abs);
            }
            case DATE_TIMEZONE_GET: {
                B1DateState.DateObj dt = B1DateClasses.requiredDateInterfaceArg(ctx, fn.name, args[0], 1, fn.paramName(0));
                return B1DateClasses.instantiateWithState(ctx, ctx.classDefinition("datetimezone"),
                        new B1DateState.ZoneObj(dt.value.zone()));
            }
            case DATE_TIMEZONE_SET: {
                B1DateState.DateObj dt = B1DateClasses.requiredSpecificDateArg(ctx, fn.name, args[0], 1,
                        fn.paramName(0), false);
                String zone = B1DateClasses.requiredTimezoneArg(ctx, fn.name, args[1], 2, fn.paramName(1));
                dt.value = new DateTimeCore.Value(dt.value.sse(), dt.value.us(), zone);
                return out(args[0]);
            }
            case DATE_TIMESTAMP_GET:
                return B1DateClasses.requiredDateInterfaceArg(ctx, fn.name, args[0], 1, fn.paramName(0)).value.sse();
            case DATE_TIMESTAMP_SET: {
                B1DateState.DateObj dt = B1DateClasses.requiredSpecificDateArg(ctx, fn.name, args[0], 1,
                        fn.paramName(0), false);
                long ts = lng(ctx, fn, args[1], 1);
                dt.value = new DateTimeCore.Value(ts, 0, dt.value.zone());
                return out(args[0]);
            }
            case DATE_OFFSET_GET: {
                B1DateState.DateObj dt = B1DateClasses.requiredDateInterfaceArg(ctx, fn.name, args[0], 1, fn.paramName(0));
                return DateTimeCore.offset(host, dt.value.zone(), dt.value.sse());
            }
            case DATE_DATE_SET: {
                B1DateState.DateObj dt = B1DateClasses.requiredSpecificDateArg(ctx, fn.name, args[0], 1,
                        fn.paramName(0), false);
                dt.value = DateTimeCore.setDate(host, dt.value, lng(ctx, fn, args[1], 1),
                        lng(ctx, fn, args[2], 2), lng(ctx, fn, args[3], 3));
                return out(args[0]);
            }
            case DATE_ISODATE_SET: {
                B1DateState.DateObj dt = B1DateClasses.requiredSpecificDateArg(ctx, fn.name, args[0], 1,
                        fn.paramName(0), false);
                dt.value = DateTimeCore.setISODate(host, dt.value, lng(ctx, fn, args[1], 1),
                        lng(ctx, fn, args[2], 2), lng(ctx, fn, args, 3, 1));
                return out(args[0]);
            }
            case DATE_TIME_SET: {
                B1DateState.DateObj dt = B1DateClasses.requiredSpecificDateArg(ctx, fn.name, args[0], 1,
                        fn.paramName(0), false);
                dt.value = DateTimeCore.setTime(host, dt.value, lng(ctx, fn, args[1], 1),
                        lng(ctx, fn, args[2], 2), lng(ctx, fn, args, 3, 0), lng(ctx, fn, args, 4, 0));
                return out(args[0]);
            }
            case DATE_GET_LAST_ERRORS: return DateTimeCore.lastErrors(host);
            case TIMEZONE_OPEN: {
                byte[] nameBytes = string(ctx, fn, args, 0, held);
                B1DateClasses.checkNoNullBytes(ctx, fn.name, nameBytes, 1, fn.paramName(0));
                String[] parsed = DateTimeCore.parseZoneResult(host, nameBytes);
                if (parsed[1] != null) {
                    host.warning("timezone_open(): " + parsed[1]);
                    return Boolean.FALSE;
                }
                return B1DateClasses.instantiateWithState(ctx, ctx.classDefinition("datetimezone"),
                        new B1DateState.ZoneObj(parsed[0]));
            }
            case TIMEZONE_NAME_GET: {
                B1DateState.ZoneObj tz = B1DateClasses.requiredTimezoneObj(ctx, fn.name, args[0], 1, fn.paramName(0));
                return ascii(DateTimeCore.displayName(tz.zone));
            }
            case TIMEZONE_OFFSET_GET: {
                B1DateState.ZoneObj tz = B1DateClasses.requiredTimezoneObj(ctx, fn.name, args[0], 1, fn.paramName(0));
                B1DateState.DateObj dt = B1DateClasses.requiredDateInterfaceArg(ctx, fn.name, args[1], 2, fn.paramName(1));
                return DateTimeCore.offset(host, tz.zone, dt.value.sse());
            }
            case TIMEZONE_TRANSITIONS_GET: {
                B1DateState.ZoneObj tz = B1DateClasses.requiredTimezoneObj(ctx, fn.name, args[0], 1, fn.paramName(0));
                long begin = lng(ctx, fn, args, 1, Long.MIN_VALUE);
                long end = lng(ctx, fn, args, 2, 2147483647L);
                return DateTimeCore.transitions(host, tz.zone, begin, end);
            }
            case TIMEZONE_LOCATION_GET: {
                B1DateState.ZoneObj tz = B1DateClasses.requiredTimezoneObj(ctx, fn.name, args[0], 1, fn.paramName(0));
                return DateTimeCore.location(host, tz.zone);
            }
            case DATE_INTERVAL_CREATE_FROM_DATE_STRING: {
                byte[] dtBytes = string(ctx, fn, args, 0, held);
                Object parsed = DateTimeCore.parseRelativeInterval(host, dtBytes);
                if (parsed instanceof String err) {
                    host.warning("date_interval_create_from_date_string(): " + err);
                    return Boolean.FALSE;
                }
                B1DateState.IntervalObj iv = new B1DateState.IntervalObj();
                iv.rel.copyFrom((Timelib.Rel) parsed);
                iv.fromString = true;
                iv.dateString = B1Bytes.wrap(dtBytes.clone());
                iv.initialized = true;
                return B1DateClasses.instantiateWithState(ctx, ctx.classDefinition("dateinterval"), iv);
            }
            case DATE_INTERVAL_FORMAT: {
                B1DateState.IntervalObj iv = B1DateClasses.requiredIntervalArg(ctx, fn.name, args[0], 1, fn.paramName(0));
                byte[] fmt = string(ctx, fn, args, 1, held);
                return B1DateClasses.formatInterval(iv, fmt);
            }
            default: throw new IllegalStateException(fn.name);
        }
    }
}
