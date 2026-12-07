package pl.codeloom.php.core;

import pl.codeloom.php.ir.PhpFloatFormat;

import java.util.List;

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

    /** timezone_initialize: a zone's name parsed onto t (1-entry cached on DateCore.State), or warning for a bad one. */
    private static String parseZone(PhpHost host, String name, Timelib.Time t) {
        DateCore.State state = host.state().date;
        if (state.applyCachedZone(name, t)) {
            return null;
        }
        String err = DateParser.parseTimezone(DateCore.bytes(name), state, t);
        if (err == null) {
            state.cacheZone(name, t);
        }
        return err;
    }

    /** DateTimeZone::__construct(): the zone's name, or an array of the error message for a bad one. */
    public static Object zoneName(PhpHost host, byte[] given) {
        DateCore.State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try {
            String error = DateParser.parseTimezone(given, state, t);
            if (error != null) {
                Object out = host.newArray(1);
                host.appendOwned(out, host.string(DateCore.bytes(error)));
                return out;
            }
            return host.string(DateCore.bytes(zoneName(t)));
        } finally {
            state.giveBack(t);
        }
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
        DateCore.State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try {
            parseZone(host, zone, t);
            return t.zoneType;
        } finally {
            state.giveBack(t);
        }
    }

    /** A DateTime's time: its zone parsed, the wall clock of sse in it. */
    static Timelib.Time time(PhpHost host, Value value) {
        return time(host, value, new Timelib.Time());
    }
    /** time() into t, a Time as new. */
    private static Timelib.Time time(PhpHost host, Value value, Timelib.Time t) {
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
        DateCore.State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try { return Timelib.currentOffset(time(host, new Value(sse, 0, zone), t)); }
        finally { state.giveBack(t); }
    }

    /** DateTimeInterface::format() directly to Latin-1 bytes: borrows the request's scratch Time. */
    public static byte[] formatBytes(PhpHost host, byte[] format, Value value) {
        DateCore.State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try {
            return DateFormat.formatBytes(format, time(host, value, t), true);
        } finally {
            state.giveBack(t);
        }
    }

    /** DateTimeInterface::format(): its Time is the request's scratch (the formatting keeps none of it). */
    public static String format(PhpHost host, byte[] format, Value value) {
        return DateCore.latin1(formatBytes(host, format, value));
    }

    /** "Failed to parse time string (%s) at position %d (%c): %s" of the first error. */
    private static String parseFailure(byte[] text, DateParser.Message first) {
        char c = first.character() != 0 ? (char) first.character() : ' ';
        return "Failed to parse time string (" + DateCore.latin1(text) + ") at position " + first.position() + " ("
                + c + "): " + first.message();
    }

    /**
     * php_date_initialize with lazy wall-clock reads: avoids {@link DateCore#micros()} and {@code unixtime2local(now)}
     * whenever the parsed date/time sets all 6 wall-clock fields (e.g. {@code createFromFormat('Y-m-d H:i:s', ...)}).
     */
    public static Object initialize(PhpHost host, byte[] time, byte[] format, String zone) {
        DateCore.State state = host.state().date;
        if (format == null && (time.length == 0
                || (time.length == 3 && time[0] == 'n' && time[1] == 'o' && time[2] == 'w'))) {
            state.lastErrors = DateParser.NO_ERRORS;
            long micros = DateCore.micros();
            Timelib.Time now = state.borrowTime();
            try {
                if (zone != null) {
                    parseZone(host, zone, now);
                } else {
                    now.zoneType = Timelib.ZONETYPE_ID;
                    now.tzInfo = DateCore.defaultTz(host);
                }
                Timelib.unixtime2local(now, Math.floorDiv(micros, 1_000_000L));
                now.us = Math.floorMod(micros, 1_000_000L);
                return value(now);
            } finally {
                state.giveBack(now);
            }
        }
        Timelib.Time parsed = state.borrowTimeUnset();
        try {
            DateParser parser = format != null ? DateParser.fromFormat(format, time, state, parsed)
                    : DateParser.strtotime(time, state, parsed);
            state.lastErrors = parser.errors;
            if (!parser.errors.errors.isEmpty()) {
                return format != null ? null : parseFailure(time, parser.errors.errors.get(0));
            }
            boolean overrideTime = format != null;
            if (!overrideTime && parsed.haveDate != 0 && parsed.haveTime == 0) {
                parsed.h = 0;
                parsed.i = 0;
                parsed.s = 0;
                parsed.us = 0;
            }
            if (parsed.y != Timelib.UNSET && parsed.m != Timelib.UNSET && parsed.d != Timelib.UNSET
                    && parsed.h != Timelib.UNSET && parsed.i != Timelib.UNSET && parsed.s != Timelib.UNSET
                    && !(parsed.zoneType == Timelib.ZONETYPE_ID && parsed.tzInfo == null)) {
                if (parsed.us == Timelib.UNSET) {
                    parsed.us = 0;
                }
                DateZones.Tz tzi;
                if (parsed.zoneType == 0) {
                    if (zone != null) {
                        parseZone(host, zone, parsed);
                        tzi = parsed.tzInfo;
                    } else {
                        tzi = DateCore.defaultTz(host);
                        parsed.tzInfo = tzi;
                        parsed.z = 0;
                        parsed.dst = 0;
                        parsed.zoneType = Timelib.ZONETYPE_ID;
                        parsed.isLocaltime = true;
                    }
                } else {
                    tzi = parsed.tzInfo;
                }
                Timelib.updateTs(parsed, tzi);
                Timelib.updateFromSse(parsed);
                return value(parsed);
            }
            long micros = DateCore.micros();
            return finishWithNow(host, parsed, zone, overrideTime,
                    Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L));
        } finally {
            state.giveBack(parsed);
        }
    }

    private static Value finishWithNow(PhpHost host, Timelib.Time parsed, String zone, boolean overrideTime,
                                       long nowSec, long nowUsec) {
        Timelib.Time now = new Timelib.Time();
        DateZones.Tz tzi;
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
        DateParser.fillHoles(parsed, now, overrideTime);
        Timelib.updateTs(parsed, tzi);
        Timelib.updateFromSse(parsed);
        return value(parsed);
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
        host.state().date.lastErrors = parser.errors;
        if (!parser.errors.errors.isEmpty()) {
            return format != null ? null : parseFailure(text, parser.errors.errors.get(0));
        }
        if (format == null && text.length == 3 && text[0] == 'n' && text[1] == 'o' && text[2] == 'w') {
            Timelib.Time now = new Timelib.Time();
            if (zone != null) {
                parseZone(host, zone, now);
            } else {
                now.zoneType = Timelib.ZONETYPE_ID;
                now.tzInfo = DateCore.defaultTz(host);
            }
            Timelib.unixtime2local(now, nowSec);
            now.us = nowUsec;
            return value(now);
        }
        return finishWithNow(host, parser.time, zone, format != null, nowSec, nowUsec);
    }

    /** php_date_modify: the DateTime a modifier makes, or the parse failure's message. */
    public static Object modify(PhpHost host, Value value, byte[] modifier) {
        DateParser parser = DateParser.strtotime(modifier, host.state().date);
        host.state().date.lastErrors = parser.errors;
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
        DateCore.State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try {
            time(host, value, t);
            t.y = y;
            t.m = m;
            t.d = d;
            Timelib.updateTs(t, null);
            return value(t);
        } finally {
            state.giveBack(t);
        }
    }

    /** php_date_time_set: the wall clock's time replaced. */
    public static Value setTime(PhpHost host, Value value, long h, long i, long s, long us) {
        DateCore.State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try {
            time(host, value, t);
            t.h = h;
            t.i = i;
            t.s = s;
            t.us = us;
            Timelib.updateTs(t, null);
            Timelib.updateFromSse(t);
            return value(t);
        } finally {
            state.giveBack(t);
        }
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

    /** DateTime::getLastErrors() / date_get_last_errors(): false when empty, else the warning/error arrays. */
    public static Object lastErrors(PhpHost host) {
        DateParser.Errors err = host.state().date.lastErrors;
        if (err == null || err.warnings.isEmpty() && err.errors.isEmpty()) {
            return Boolean.FALSE;
        }
        Object out = host.newHash(4);
        DateCore.messages(host, out, "warning_count", "warnings", err.warnings);
        DateCore.messages(host, out, "error_count", "errors", err.errors);
        return out;
    }

    /** php_date_isodate_set: replaces the wall clock's date by ISO year, week and day of week. */
    public static Value setISODate(PhpHost host, Value value, long y, long w, long d) {
        Timelib.Time t = time(host, value);
        t.y = y;
        t.m = 1;
        t.d = 1 + Timelib.daynrFromWeeknr(y, w, d);
        Timelib.updateTs(t, null);
        return value(t);
    }

    /** DateTime::createFromTimestamp() / DateTimeImmutable::createFromTimestamp(). */
    public static Value fromTimestamp(PhpHost host, String method, Number timestamp) {
        if (timestamp instanceof Long sec) {
            return new Value(sec, 0, "+00:00");
        }
        double d = timestamp.doubleValue();
        if (!Double.isFinite(d) || !(d >= -0x1p63 && d < 0x1p63)) {
            throw rangeErrorTimestamp(host, method, d);
        }
        double floored = Math.floor(d);
        long sec = (long) floored;
        long us = Math.round((d - floored) * 1_000_000.0);
        if (us == 1_000_000L) {
            if (sec == Long.MAX_VALUE) {
                throw rangeErrorTimestamp(host, method, d);
            }
            sec++;
            us = 0;
        }
        return new Value(sec, us, "+00:00");
    }

    private static RuntimeException rangeErrorTimestamp(PhpHost host, String method, double d) {
        String given = PhpFloatFormat.doubleToRepr(d).replace("E+", "e+").replace("E-", "e-");
        return host.error("DateRangeError", method + "(): Argument #1 ($timestamp) must be a finite number between "
                + "-9223372036854775808 and 9223372036854775807.999999, " + given + " given");
    }

    /** Parses a DateTimeZone's name into [keptZoneName, null] or [null, errorMessage]. */
    public static String[] parseZoneResult(PhpHost host, byte[] given) {
        DateCore.State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try {
            String error = DateParser.parseTimezone(given, state, t);
            if (error != null) {
                return new String[] {null, error};
            }
            return new String[] {zoneName(t), null};
        } finally {
            state.giveBack(t);
        }
    }

    /** DateTimeZone::getLocation() / timezone_location_get(): the location array, or false for non-ID zones. */
    public static Object location(PhpHost host, String zone) {
        Timelib.Time t = new Timelib.Time();
        parseZone(host, zone, t);
        if (t.zoneType != Timelib.ZONETYPE_ID || t.tzInfo == null) {
            return Boolean.FALSE;
        }
        DateZones.Location loc = DateZones.location(t.tzInfo);
        Object out = host.newHash(4);
        host.putOwned(out, host.string(DateCore.bytes("country_code")), host.string(DateCore.bytes(loc.countryCode())));
        host.put(out, host.string(DateCore.bytes("latitude")), loc.latitude());
        host.put(out, host.string(DateCore.bytes("longitude")), loc.longitude());
        host.putOwned(out, host.string(DateCore.bytes("comments")),
                host.string(loc.comments().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return out;
    }

    /** DateTimeZone::getTransitions() / timezone_transitions_get(): transition list, or false for non-ID zones. */
    public static Object transitions(PhpHost host, String zone, long begin, long end) {
        Timelib.Time t = new Timelib.Time();
        parseZone(host, zone, t);
        if (t.zoneType != Timelib.ZONETYPE_ID || t.tzInfo == null) {
            return Boolean.FALSE;
        }
        List<DateZones.Transition> list = DateZones.transitions(t.tzInfo, begin, end);
        Object out = host.newArray(list.size());
        Object kTs = host.string(DateCore.bytes("ts"));
        Object kTime = host.string(DateCore.bytes("time"));
        Object kOffset = host.string(DateCore.bytes("offset"));
        Object kDst = host.string(DateCore.bytes("isdst"));
        Object kAbbr = host.string(DateCore.bytes("abbr"));
        Timelib.Time gmt = new Timelib.Time();
        for (DateZones.Transition tr : list) {
            Timelib.unixtime2gmt(gmt, tr.ts());
            String iso = DateFormat.format("Y-m-d\\TH:i:sP", gmt, false);
            Object row = host.newHash(5);
            host.put(row, kTs, tr.ts());
            host.putOwned(row, kTime, host.string(DateCore.bytes(iso)));
            host.put(row, kOffset, (long) tr.offset());
            host.put(row, kDst, tr.dst());
            host.putOwned(row, kAbbr, host.string(DateCore.bytes(tr.abbr())));
            host.appendOwned(out, row);
        }
        return out;
    }

    /** Parses an ISO 8601 duration (P1Y2M3W4DT5H6M7S or P0001-02-03T04:05:06) into {y, m, d, h, i, s}, or null. */
    public static long[] parseIsoDuration(byte[] raw) {
        if (raw.length < 2 || raw[0] != 'P') {
            return null;
        }
        for (byte b : raw) {
            if (b == 0) {
                return null;
            }
        }
        String s = DateCore.latin1(raw);
        if (s.length() == 20 && s.charAt(5) == '-' && s.charAt(8) == '-' && s.charAt(11) == 'T'
                && s.charAt(14) == ':' && s.charAt(17) == ':') {
            long y = digits(s, 1, 5);
            long m = digits(s, 6, 8);
            long d = digits(s, 9, 11);
            long h = digits(s, 12, 14);
            long mi = digits(s, 15, 17);
            long sec = digits(s, 18, 20);
            if (y >= 0 && m >= 0 && m <= 12 && d >= 0 && d <= 31 && h >= 0 && h <= 24 && mi >= 0 && mi <= 59
                    && sec >= 0 && sec <= 59) {
                return new long[] {y, m, d, h, mi, sec};
            }
            return null;
        }
        return parseStandardIsoDuration(s);
    }

    private static long digits(String s, int from, int to) {
        long val = 0;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            val = val * 10 + (c - '0');
        }
        return val;
    }

    private static long[] parseStandardIsoDuration(String s) {
        int n = s.length();
        int p = 1;
        boolean inTime = false;
        boolean any = false;
        boolean anyTime = false;
        int lastDateOrder = 0;
        int lastTimeOrder = 0;
        long y = 0;
        long m = 0;
        long w = 0;
        long d = 0;
        long h = 0;
        long mi = 0;
        long sec = 0;
        while (p < n) {
            if (s.charAt(p) == 'T') {
                if (inTime) {
                    return null;
                }
                inTime = true;
                p++;
                if (p == n) {
                    return null;
                }
                continue;
            }
            int start = p;
            long val = 0;
            while (p < n && s.charAt(p) >= '0' && s.charAt(p) <= '9') {
                int digit = s.charAt(p) - '0';
                if (val > (Long.MAX_VALUE - digit) / 10) {
                    return null;
                }
                val = val * 10 + digit;
                p++;
            }
            if (p == start || p == n) {
                return null;
            }
            char unit = s.charAt(p++);
            any = true;
            if (!inTime) {
                int order = switch (unit) {
                    case 'Y' -> 1;
                    case 'M' -> 2;
                    case 'W' -> 3;
                    case 'D' -> 4;
                    default -> 0;
                };
                if (order <= lastDateOrder) {
                    return null;
                }
                lastDateOrder = order;
                switch (unit) {
                    case 'Y' -> y = val;
                    case 'M' -> m = val;
                    case 'W' -> w = val;
                    case 'D' -> d = val;
                    default -> {
                        return null;
                    }
                }
            } else {
                anyTime = true;
                int order = switch (unit) {
                    case 'H' -> 1;
                    case 'M' -> 2;
                    case 'S' -> 3;
                    default -> 0;
                };
                if (order <= lastTimeOrder) {
                    return null;
                }
                lastTimeOrder = order;
                switch (unit) {
                    case 'H' -> h = val;
                    case 'M' -> mi = val;
                    case 'S' -> sec = val;
                    default -> {
                        return null;
                    }
                }
            }
        }
        if (!any || inTime && !anyTime) {
            return null;
        }
        return new long[] {y, m, d + 7 * w, h, mi, sec};
    }

    /** DateInterval::createFromDateString(): returns a Timelib.Rel copy, or the error message String. */
    public static Object parseRelativeInterval(PhpHost host, byte[] text) {
        return parseRelativeInterval(host, text, false);
    }

    /** DateInterval::createFromDateString() / __unserialize(): returns a Timelib.Rel copy, or the error String. */
    public static Object parseRelativeInterval(PhpHost host, byte[] text, boolean unserializing) {
        DateParser parser = DateParser.strtotime(text, host.state().date);
        host.state().date.lastErrors = parser.errors;
        if (!parser.errors.errors.isEmpty()) {
            DateParser.Message first = parser.errors.errors.get(0);
            char c = first.character() != 0 ? (char) first.character() : ' ';
            return "Unknown or bad format (" + DateCore.latin1(text) + ") at position " + first.position() + " ("
                    + c + ")" + (unserializing ? " while unserializing: " : ": ") + first.message();
        }
        Timelib.Time t = parser.time;
        if (t.haveDate != 0 || t.haveTime != 0 || t.haveZone != 0) {
            return unserializing ? "Invalid serialization data for DateInterval object"
                    : "String '" + DateCore.latin1(text) + "' contains non-relative elements";
        }
        Timelib.Rel rel = new Timelib.Rel();
        rel.copyFrom(t.relative);
        return rel;
    }

    /** DateTime::add() / sub() over a full Timelib.Rel; returns null if sub() receives a special relative interval. */
    public static Value addRel(PhpHost host, Value value, Timelib.Rel rel, boolean civil, int sign) {
        if (sign < 0 && (rel.haveWeekdayRelative || rel.haveSpecialRelative)) {
            return null;
        }
        Timelib.Time t = time(host, value);
        return value(civil ? Timelib.addCivil(t, rel, sign) : Timelib.addWall(t, rel, sign));
    }

    /** DatePeriod's step: timelib_add_wall when invert == 0, timelib_sub_wall when invert != 0. */
    public static Value stepPeriod(PhpHost host, Value current, Timelib.Rel rel) {
        Timelib.Time t = time(host, current);
        return value(Timelib.addWall(t, rel, rel.invert != 0 ? -1 : 1));
    }

    /** Reconstructs a DateTimeZone's kept zone name from serialized (timezone_type, timezone), or null if invalid. */
    public static String unserializeZone(PhpHost host, long tzType, byte[] tzBytes) {
        for (byte b : tzBytes) {
            if (b == 0) {
                return null;
            }
        }
        String tzStr = DateCore.latin1(tzBytes);
        if (tzType == Timelib.ZONETYPE_ID) {
            DateZones.Tz tz = DateZones.tz(tzStr);
            return tz == null ? null : tz.name();
        }
        if (tzType == Timelib.ZONETYPE_ABBR && "UTC".equalsIgnoreCase(tzStr)) {
            return UTC_ABBREVIATION;
        }
        if (tzType == Timelib.ZONETYPE_OFFSET || tzType == Timelib.ZONETYPE_ABBR) {
            Timelib.Time t = new Timelib.Time();
            String err = DateParser.parseTimezone(tzBytes, host.state().date, t);
            if (err != null || t.zoneType != tzType) {
                return null;
            }
            return zoneName(t);
        }
        return null;
    }

    /** Reconstructs a DateTime's Value from serialized (date, timezone_type, timezone), or null if invalid. */
    public static Value unserializeDate(PhpHost host, byte[] dateBytes, long tzType, byte[] tzBytes) {
        String zone = unserializeZone(host, tzType, tzBytes);
        if (zone == null) {
            return null;
        }
        for (byte b : dateBytes) {
            if (b == 0) {
                return null;
            }
        }
        DateParser parser = DateParser.strtotime(dateBytes, host.state().date);
        if (!parser.errors.errors.isEmpty() || parser.time.haveDate == 0) {
            return null;
        }
        Timelib.Time t = new Timelib.Time();
        parseZone(host, zone, t);
        Timelib.Time parsed = parser.time;
        t.y = parsed.y;
        t.m = parsed.m;
        t.d = parsed.d;
        t.h = parsed.h == Timelib.UNSET ? 0 : parsed.h;
        t.i = parsed.i == Timelib.UNSET ? 0 : parsed.i;
        t.s = parsed.s == Timelib.UNSET ? 0 : parsed.s;
        t.us = parsed.us == Timelib.UNSET ? 0 : parsed.us;
        Timelib.updateTs(t, t.tzInfo);
        Timelib.updateFromSse(t);
        return value(t);
    }

    /** Parsed ISO 8601 repeating interval for DatePeriod. */
    public record IsoPeriod(Value start, long[] duration, Value end, long recurrences) {
    }

    /**
     * Parses an ISO 8601 period string (timelib's parse_iso_intervals.re + php_date_period_initialize) into IsoPeriod,
     * or returns the DateMalformedPeriodStringException message.
     */
    public static Object parseIsoPeriod(PhpHost host, byte[] raw, String caller) {
        if (raw.length == 0) {
            return "Unknown or bad format ()";
        }
        String spec = DateCore.latin1(raw);
        int nul = spec.indexOf('\0');
        if (nul >= 0) {
            return "Unknown or bad format (" + spec.substring(0, nul) + ")";
        }
        Value begin = null;
        Value end = null;
        boolean haveBeginDate = false;
        boolean havePeriod = false;
        long[] totalDur = new long[6];
        long recurrences = 0;
        int pos = 0;
        int n = spec.length();
        while (pos < n) {
            char ch = spec.charAt(pos);
            if (ch == '/' || ch == '\n') {
                pos++;
                continue;
            }
            if (ch == 'R') {
                int startDigits = pos + 1;
                int endDigits = startDigits;
                while (endDigits < n && spec.charAt(endDigits) >= '0' && spec.charAt(endDigits) <= '9') {
                    endDigits++;
                }
                if (endDigits == startDigits) {
                    return "Unknown or bad format (" + spec + ")";
                }
                recurrences = digits(spec, startDigits, Math.min(endDigits, startDigits + 9));
                pos = endDigits;
                continue;
            }
            int endTok = pos;
            while (endTok < n && spec.charAt(endTok) != '/' && spec.charAt(endTok) != '\n') {
                endTok++;
            }
            String token = spec.substring(pos, endTok);
            if (ch == 'P') {
                long[] dur = parseIsoDuration(DateCore.bytes(token));
                if (dur == null) {
                    return "Unknown or bad format (" + spec + ")";
                }
                for (int i = 0; i < 6; i++) {
                    totalDur[i] += dur[i];
                }
                havePeriod = true;
                pos = endTok;
                continue;
            }
            if (ch >= '0' && ch <= '9') {
                Value dt = parseIsoEndpoint(token);
                if (dt == null) {
                    return "Unknown or bad format (" + spec + ")";
                }
                if (!haveBeginDate && !havePeriod) {
                    begin = dt;
                    haveBeginDate = true;
                } else {
                    end = dt;
                }
                pos = endTok;
                continue;
            }
            return "Unknown or bad format (" + spec + ")";
        }
        if (begin == null) {
            return caller + "(): ISO interval must contain a start date, \"" + spec + "\" given";
        }
        if (!havePeriod) {
            return caller + "(): ISO interval must contain an interval, \"" + spec + "\" given";
        }
        if (end == null && recurrences < 1) {
            return caller + "(): ISO interval must contain an end date or a recurrence count, \"" + spec + "\" given";
        }
        return new IsoPeriod(begin, totalDur, end, recurrences);
    }

    private static Value parseIsoEndpoint(String text) {
        long y;
        long m;
        long d;
        long h;
        long mi;
        long s;
        if (text.length() == 20 && text.charAt(4) == '-' && text.charAt(7) == '-' && text.charAt(10) == 'T'
                && text.charAt(13) == ':' && text.charAt(16) == ':' && text.charAt(19) == 'Z') {
            y = digits(text, 0, 4);
            m = digits(text, 5, 7);
            d = digits(text, 8, 10);
            h = digits(text, 11, 13);
            mi = digits(text, 14, 16);
            s = digits(text, 17, 19);
        } else if (text.length() == 16 && text.charAt(8) == 'T' && text.charAt(15) == 'Z') {
            y = digits(text, 0, 4);
            m = digits(text, 4, 6);
            d = digits(text, 6, 8);
            h = digits(text, 9, 11);
            mi = digits(text, 11, 13);
            s = digits(text, 13, 15);
        } else {
            return null;
        }
        if (y < 0 || m < 1 || m > 12 || d < 1 || d > 31 || h < 0 || h > 24 || mi < 0 || mi > 59 || s < 0 || s > 59) {
            return null;
        }
        Timelib.Time t = new Timelib.Time();
        t.y = y;
        t.m = m;
        t.d = d;
        t.h = h;
        t.i = mi;
        t.s = s;
        t.us = 0;
        Timelib.setTimezoneFromOffset(t, 0);
        Timelib.updateTs(t, null);
        Timelib.updateFromSse(t);
        return value(t);
    }
}
