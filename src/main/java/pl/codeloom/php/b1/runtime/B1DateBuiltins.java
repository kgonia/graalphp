package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.DateCore;

/**
 * ext/date's procedural functions and ext/standard's clocks on B1: zend_parse_parameters here, the shared core's
 * {@link DateCore} (Truffle PHP's too, over the same timelib port) for the rest. The arguments are held while an
 * object's __toString can run (a string parameter given an object), each given up once converted, as php-src's frame
 * does. B1 has no DateTime classes: their objects need date-aware comparison, cloning and debug properties that B1's
 * object model doesn't offer an internal class.
 */
final class B1DateBuiltins extends B1Module {
    private static final int TIMEZONE_GET = 0, TIMEZONE_SET = 1, DATE = 2, GMDATE = 3, IDATE = 4, MKTIME = 5,
            GMMKTIME = 6, CHECKDATE = 7, STRTOTIME = 8, TIME = 9, MICROTIME = 10, HRTIME = 11, GETTIMEOFDAY = 12,
            GETDATE = 13, LOCALTIME = 14, STRFTIME = 15, GMSTRFTIME = 16, DATE_PARSE = 17,
            DATE_PARSE_FROM_FORMAT = 18, IDENTIFIERS = 19, ABBREVIATIONS = 20, NAME_FROM_ABBR = 21, VERSION = 22;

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
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (fn.id == STRFTIME || fn.id == GMSTRFTIME) {
            // #[\Deprecated]: the engine's deprecation comes before the parameters are read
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
}
