package pl.codeloom.php.core;

/**
 * The logic of ext/date's classes over the shared timelib port, for a runtime that keeps a DateTime as its instant,
 * microseconds and zone name ({@link Value}; Truffle PHP's prelude, src/main/php/prelude/date.php): php_date.c's
 * timezone_initialize, php_date_initialize, php_date_modify, the setters, timelib_add_wall/sub_wall and
 * timelib_diff. A zone name is what DateTimeZone::getName() gives (an identifier as given, "+02:00", "CEST"), and
 * parsing it again gives the same zone; the abbreviation UTC alone is kept under another name ({@link #zoneName},
 * {@link #displayName}).
 */
public final class DateTimeCore {
    private DateTimeCore() {
    }

    /** A DateTime: seconds since the epoch, microseconds, the zone's name. */
    public record Value(long sse, long us, String zone) {
    }

    /** timezone_initialize: a zone's name parsed onto t, or the warning php-src gives for a bad one. */
    private static String parseZone(PhpHost host, String name, Timelib.Time t) {
        return DateParser.parseTimezone(DateCore.bytes(name), host.state().date, t);
    }

    /** DateTimeZone::__construct(): the zone's name, or an array of the error message for a bad one. */
    public static Object zoneName(PhpHost host, byte[] given) {
        Timelib.Time t = new Timelib.Time();
        String error = DateParser.parseTimezone(given, host.state().date, t);
        if (error != null) {
            Object out = host.newArray(1);
            host.appendOwned(out, host.string(DateCore.bytes(error)));
            return out;
        }
        return host.string(DateCore.bytes(zoneName(t)));
    }

    /**
     * The name the runtime keeps for the abbreviation UTC (timezone_type 2): its own spelling, "UTC", parses as the
     * identifier (timelib_parse_zone looks an abbreviation spelt exactly "UTC" up as an identifier too), and another
     * casing parses as the abbreviation again.
     */
    private static final String UTC_ABBREVIATION = "utc";

    /** php_timezone_to_string of a time's zone, as the runtime keeps it (see {@link #displayName}). */
    static String zoneName(Timelib.Time t) {
        return switch (t.zoneType) {
            case Timelib.ZONETYPE_ID -> t.tzInfo.name();
            case Timelib.ZONETYPE_OFFSET -> offsetName(t.z);
            default -> t.tzAbbr.equals("UTC") ? UTC_ABBREVIATION : t.tzAbbr;
        };
    }

    /** A kept zone name as php_timezone_to_string spells it (DateTimeZone::getName(), serialize()). */
    public static String displayName(String zone) {
        return zone.equals(UTC_ABBREVIATION) ? "UTC" : zone;
    }

    /** date_create_tz_offset_str: "+05:00", or "+05:00:01" with seconds. */
    private static String offsetName(long offset) {
        long seconds = offset % 60;
        String name = (offset < 0 ? "-" : "+") + DateFormat.two(Math.abs(offset / 3600)) + ":"
                + DateFormat.two(Math.abs(offset % 3600 / 60));
        return seconds == 0 ? name : name + ":" + DateFormat.two(Math.abs(seconds));
    }

    /** DateTimeZone's zone type (1 offset, 2 abbreviation, 3 identifier) of a name. */
    public static long zoneType(PhpHost host, String zone) {
        Timelib.Time t = new Timelib.Time();
        parseZone(host, zone, t);
        return t.zoneType;
    }

    /** A DateTime's time: its zone parsed, the wall clock of sse in it. */
    static Timelib.Time time(PhpHost host, Value value) {
        Timelib.Time t = new Timelib.Time();
        parseZone(host, value.zone(), t);
        Timelib.unixtime2local(t, value.sse());
        t.us = value.us();
        return t;
    }

    private static Value value(Timelib.Time t) {
        return new Value(t.sse, t.us, zoneName(t));
    }

    /** timelib_get_current_offset: the zone's UTC offset at a moment. */
    public static long offset(PhpHost host, String zone, long sse) {
        return Timelib.currentOffset(time(host, new Value(sse, 0, zone)));
    }

    /** DateTimeInterface::format(). */
    public static String format(PhpHost host, byte[] format, Value value) {
        return DateFormat.format(DateCore.latin1(format), time(host, value), true);
    }

    /** "Failed to parse time string (%s) at position %d (%c): %s" of the first error. */
    private static String parseFailure(byte[] text, DateParser.Message first) {
        char c = first.character() != 0 ? (char) first.character() : ' ';
        return "Failed to parse time string (" + DateCore.latin1(text) + ") at position " + first.position() + " ("
                + c + "): " + first.message();
    }

    /**
     * php_date_initialize: the DateTime a string (and a format, or null) gives in a zone (null: the string's own,
     * else the default) at now; a parse failure's message (a format's failure: null).
     */
    public static Object initialize(PhpHost host, byte[] time, byte[] format, String zone, long nowSec,
                                    long nowUsec) {
        byte[] text = format == null && time.length == 0 ? DateCore.bytes("now") : time;
        DateParser parser = format != null ? DateParser.fromFormat(format, text, host.state().date)
                : DateParser.strtotime(text, host.state().date);
        if (!parser.errors.errors.isEmpty()) {
            return format != null ? null : parseFailure(text, parser.errors.errors.get(0));
        }
        Timelib.Time parsed = parser.time;
        Timelib.Time now = new Timelib.Time();
        DateZones.Tz tzi = null;
        if (zone != null) {
            parseZone(host, zone, now);
            tzi = now.tzInfo;
        } else {
            tzi = parsed.tzInfo != null ? parsed.tzInfo : DateCore.defaultTz(host);
            now.zoneType = Timelib.ZONETYPE_ID;
            now.tzInfo = tzi;
        }
        Timelib.unixtime2local(now, nowSec);
        now.us = nowUsec;
        if (format == null && text.length == 3 && text[0] == 'n' && text[1] == 'o' && text[2] == 'w') {
            return value(now);
        }
        DateParser.fillHoles(parsed, now, format != null);
        Timelib.updateTs(parsed, tzi);
        Timelib.updateFromSse(parsed);
        return value(parsed);
    }

    /** php_date_modify: the DateTime a modifier makes, or the parse failure's message. */
    public static Object modify(PhpHost host, Value value, byte[] modifier) {
        DateParser parser = DateParser.strtotime(modifier, host.state().date);
        if (!parser.errors.errors.isEmpty()) {
            return parseFailure(modifier, parser.errors.errors.get(0));
        }
        Timelib.Time t = time(host, value);
        Timelib.Time tmp = parser.time;
        t.relative.copyFrom(tmp.relative);
        t.haveRelative = tmp.haveRelative;
        t.sseUptodate = false;
        if (tmp.y != Timelib.UNSET) {
            t.y = tmp.y;
        }
        if (tmp.m != Timelib.UNSET) {
            t.m = tmp.m;
        }
        if (tmp.d != Timelib.UNSET) {
            t.d = tmp.d;
        }
        if (tmp.h != Timelib.UNSET) {
            t.h = tmp.h;
            if (tmp.i != Timelib.UNSET) {
                t.i = tmp.i;
                t.s = tmp.s != Timelib.UNSET ? tmp.s : 0;
            } else {
                t.i = 0;
                t.s = 0;
            }
        }
        if (tmp.us != Timelib.UNSET) {
            t.us = tmp.us;
        }
        // "@<ts>" resets the zone to UTC
        if (tmp.y == 1970 && tmp.m == 1 && tmp.d == 1 && tmp.h == 0 && tmp.i == 0 && tmp.s == 0 && tmp.us == 0
                && tmp.haveZone != 0 && tmp.zoneType == Timelib.ZONETYPE_OFFSET && tmp.z == 0 && tmp.dst == 0) {
            Timelib.setTimezoneFromOffset(t, 0);
        }
        Timelib.updateTs(t, null);
        Timelib.updateFromSse(t);
        return value(t);
    }

    /** php_date_date_set: the wall clock's date replaced. */
    public static Value setDate(PhpHost host, Value value, long y, long m, long d) {
        Timelib.Time t = time(host, value);
        t.y = y;
        t.m = m;
        t.d = d;
        Timelib.updateTs(t, null);
        return value(t);
    }

    /** php_date_time_set: the wall clock's time replaced. */
    public static Value setTime(PhpHost host, Value value, long h, long i, long s, long us) {
        Timelib.Time t = time(host, value);
        t.h = h;
        t.i = i;
        t.s = s;
        t.us = us;
        Timelib.updateTs(t, null);
        Timelib.updateFromSse(t);
        return value(t);
    }

    /**
     * DateTime::add() (sign 1) and sub() (-1) of an interval's parts: a constructed interval's on the wall clock
     * (timelib_add_wall/timelib_sub_wall), a civil one's (diff()'s) as relative parts (timelib_add/timelib_sub).
     */
    public static Value add(PhpHost host, Value value, long[] parts, boolean invert, boolean civil, int sign) {
        Timelib.Rel interval = new Timelib.Rel();
        interval.y = parts[0];
        interval.m = parts[1];
        interval.d = parts[2];
        interval.h = parts[3];
        interval.i = parts[4];
        interval.s = parts[5];
        interval.us = parts[6];
        interval.invert = invert ? 1 : 0;
        Timelib.Time t = time(host, value);
        return value(civil ? Timelib.addCivil(t, interval, sign) : Timelib.addWall(t, interval, sign));
    }

    /** strtotime() against a base in a zone (the prelude's DateInterval::createFromDateString): sse, or null. */
    public static Long strtotime(PhpHost host, byte[] text, long base, String zone) {
        DateParser parser = DateParser.strtotime(text, host.state().date);
        if (!parser.errors.errors.isEmpty()) {
            return null;
        }
        Timelib.Time now = time(host, new Value(base, 0, zone));
        DateParser.fillHoles(parser.time, now, false);
        Timelib.updateTs(parser.time, now.tzInfo);
        return parser.time.sse;
    }

    /** timelib_diff: y, m, d, h, i, s, us, invert and days from one DateTime to another. */
    public static long[] diff(PhpHost host, Value from, Value to) {
        Timelib.Rel rt = Timelib.diff(time(host, from), time(host, to));
        return new long[] {rt.y, rt.m, rt.d, rt.h, rt.i, rt.s, rt.us, rt.invert, rt.days};
    }
}
