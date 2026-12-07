package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;

/**
 * ext/date (and ext/standard's clocks) for both runtimes, over the shared timelib port ({@link Timelib},
 * {@link DateParser}, {@link DateFormat}, {@link DateZones}): php_date.c's procedural functions and the default
 * timezone of a request, {@link CoreState#timezone} (date_default_timezone_set()'s, else php.ini's date.timezone,
 * else UTC). Strings cross the core as PHP bytes; inside, a date string is Latin-1 (one char per byte).
 */
public final class DateCore {
    private DateCore() {
    }

    /** DateTimeZone::PER_COUNTRY and ALL_WITH_BC. */
    private static final long PER_COUNTRY = 4096;
    private static final long ALL_WITH_BC = 4095;
    private static final String[] GROUPS = {"Africa/", "America/", "Antarctica/", "Arctic/", "Asia/", "Atlantic/",
        "Australia/", "Europe/", "Indian/", "Pacific/", "UTC"};

    /** ext/date's per-request state besides the default timezone: the default zone last looked up and last_errors. */
    public static final class State {
        private String defaultName;
        private DateZones.Tz defaultTz;
        /** 1-entry MRU cache of the last successfully parsed timezone string (eliminates DateParser alloc on format()). */
        private String lastZoneName;
        private int lastZoneType;
        private DateZones.Tz lastZoneTz;
        private int lastZoneOffset;
        private int lastZoneDst;
        private String lastZoneAbbr;
        DateParser.Errors lastErrors;
        /** A Time a short computation borrows ({@link #borrowTime}): none while one is out. */
        private Timelib.Time scratch;

        /** A Time as new, reused across calls (DateTime::format's per call): give it back with {@link #giveBack}.
         * A nested borrow while one is out gets a fresh one. */
        Timelib.Time borrowTime() {
            Timelib.Time t = scratch;
            if (t == null) {
                return new Timelib.Time();
            }
            scratch = null;
            t.reset();
            return t;
        }

        /** A borrowed Time reset to Timelib.UNSET (for DateParser). */
        Timelib.Time borrowTimeUnset() {
            Timelib.Time t = scratch;
            if (t == null) {
                return Timelib.Time.unset();
            }
            scratch = null;
            t.resetUnset();
            return t;
        }

        void giveBack(Timelib.Time t) {
            scratch = t;
        }

        boolean applyCachedZone(String name, Timelib.Time t) {
            String cached = lastZoneName;
            if (cached == null || (cached != name && !cached.equals(name))) {
                return false;
            }
            t.isLocaltime = true;
            t.zoneType = lastZoneType;
            t.tzInfo = lastZoneTz;
            t.z = lastZoneOffset;
            t.dst = lastZoneDst;
            t.tzAbbr = lastZoneAbbr;
            return true;
        }

        void cacheZone(String name, Timelib.Time t) {
            lastZoneName = name;
            lastZoneType = t.zoneType;
            lastZoneTz = t.tzInfo;
            lastZoneOffset = t.z;
            lastZoneDst = t.zoneType == Timelib.ZONETYPE_ID ? 0 : t.dst;
            lastZoneAbbr = t.tzAbbr;
        }

        /** Resets request-local parse diagnostics on snapshot restore. */
        public void reset() {
            lastErrors = null;
            lastZoneName = null;
            lastZoneTz = null;
            lastZoneAbbr = null;
        }

        /** php_date_parse_tzfile: the zone of a name, or null. */
        DateZones.Tz tz(String name) {
            if (name.equals(defaultName)) {
                return defaultTz;
            }
            return DateZones.tz(name);
        }

        private DateZones.Tz defaultTz(String name) {
            if (!name.equals(defaultName)) {
                defaultTz = DateZones.tz(name);
                defaultName = name;
            }
            return defaultTz;
        }
    }

    static String latin1(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    static byte[] bytes(String latin1) {
        return latin1.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static Object str(PhpHost host, String latin1) {
        return host.string(bytes(latin1));
    }

    // ------------------------------------------------------------------ the default timezone

    /** guess_timezone: date_default_timezone_set()'s, else a valid php.ini date.timezone, else UTC. */
    static String defaultZoneName(PhpHost host) {
        String name = host.state().timezone;
        if (name != null && !name.isEmpty()) {
            return name;
        }
        String ini = host.ini("date.timezone");
        return ini != null && !ini.isEmpty() && DateZones.find(ini) >= 0 ? ini : "UTC";
    }

    /** get_timezone_info: the default zone. */
    static DateZones.Tz defaultTz(PhpHost host) {
        return host.state().date.defaultTz(defaultZoneName(host));
    }

    /** The default zone's java.time zone (Truffle PHP's error_log timestamps). */
    public static ZoneId defaultZoneId(PhpHost host) {
        return defaultTz(host).zoneId();
    }

    /** date_default_timezone_get(): the zone's name as it was set. */
    public static Object defaultTimezoneGet(PhpHost host) {
        return str(host, defaultTz(host).name());
    }

    /**
     * date_default_timezone_set(): false, after php-src's notice, for an id the database doesn't know. php-src
     * keeps the id as a C string, so it ends at a NUL byte: what follows one is neither checked nor kept.
     */
    public static boolean defaultTimezoneSet(PhpHost host, byte[] id) {
        String name = latin1(id);
        int nul = name.indexOf('\0');
        if (nul >= 0) {
            name = name.substring(0, nul);
        }
        if (DateZones.find(name) < 0) {
            host.notice("date_default_timezone_set(): Timezone ID '" + name + "' is invalid");
            return false;
        }
        host.state().timezone = name;
        return true;
    }

    // ------------------------------------------------------------------ clocks

    /** gettimeofday(): microseconds since the epoch. */
    public static long micros() {
        Instant now = Instant.now();
        return now.getEpochSecond() * 1_000_000L + now.getNano() / 1000;
    }

    /** time() (php_time). */
    public static long time() {
        return Math.floorDiv(System.currentTimeMillis(), 1000L);
    }

    /** microtime(): "0.12345600 1700000000", or the seconds as a float. */
    public static Object microtime(PhpHost host, boolean asFloat) {
        long micros = micros();
        long sec = Math.floorDiv(micros, 1_000_000L);
        long usec = Math.floorMod(micros, 1_000_000L);
        if (asFloat) {
            return sec + usec / 1_000_000.0;
        }
        return str(host, String.format(java.util.Locale.ROOT, "%.8f %d", usec / 1_000_000.0, sec));
    }

    /** gettimeofday(): sec, usec, minuteswest and dsttime of the default zone, or the seconds as a float. */
    public static Object gettimeofday(PhpHost host, boolean asFloat) {
        long micros = micros();
        long sec = Math.floorDiv(micros, 1_000_000L);
        long usec = Math.floorMod(micros, 1_000_000L);
        if (asFloat) {
            return sec + usec / 1_000_000.0;
        }
        DateZones.Offset offset = DateZones.info(defaultTz(host), sec);
        Object out = host.newHash(4);
        put(host, out, "sec", sec);
        put(host, out, "usec", usec);
        put(host, out, "minuteswest", (long) (-offset.offset() / 60));
        put(host, out, "dsttime", offset.dst() ? 1L : 0L);
        return out;
    }

    /** hrtime(): the monotonic clock in nanoseconds, or as [seconds, nanoseconds]. */
    public static Object hrtime(PhpHost host, boolean asNumber) {
        long nanos = System.nanoTime();
        if (asNumber) {
            return nanos;
        }
        Object out = host.newArray(2);
        host.append(out, Math.floorDiv(nanos, 1_000_000_000L));
        host.append(out, Math.floorMod(nanos, 1_000_000_000L));
        return out;
    }

    // ------------------------------------------------------------------ date(), idate(), mktime(), checkdate()

    /** A timestamp in the default zone (localtime) or UTC as timelib breaks it down. */
    static Timelib.Time broken(PhpHost host, long ts, boolean localtime) {
        Timelib.Time t = new Timelib.Time();
        if (localtime) {
            t.tzInfo = defaultTz(host);
            t.zoneType = Timelib.ZONETYPE_ID;
            Timelib.unixtime2local(t, ts);
        } else {
            Timelib.unixtime2gmt(t, ts);
        }
        return t;
    }

    /** date() (localtime) and gmdate(): php_format_date; a null timestamp is now. */
    public static Object date(PhpHost host, byte[] format, Long timestamp, boolean localtime) {
        State state = host.state().date;
        Timelib.Time t = state.borrowTime();
        try {
            long ts = timestamp != null ? timestamp : time();
            if (localtime) {
                t.tzInfo = defaultTz(host);
                t.zoneType = Timelib.ZONETYPE_ID;
                Timelib.unixtime2local(t, ts);
            } else {
                Timelib.unixtime2gmt(t, ts);
            }
            return host.string(DateFormat.formatBytes(format, t, localtime));
        } finally {
            state.giveBack(t);
        }
    }

    /** php_format_date(format, ts, localtime = 1) for the runtime's own callers (error_log, mail.log). */
    public static String formatLocal(PhpHost host, String format, long timestamp) {
        return DateFormat.format(format, broken(host, timestamp, true), true);
    }

    /** idate(): one format character's value in the default zone, or false after php-src's warning. */
    public static Object idate(PhpHost host, byte[] format, Long timestamp) {
        if (format.length != 1) {
            host.warning("idate(): idate format is one char");
            return false;
        }
        Timelib.Time t = broken(host, timestamp != null ? timestamp : time(), true);
        long value = DateFormat.idate((char) (format[0] & 0xff), t);
        if (value == -1) {
            host.warning("idate(): Unrecognized date format token");
            return false;
        }
        return value;
    }

    /**
     * mktime() and gmmktime() (php_mktime): now's parts in the default zone (or UTC), the hour and the given ones
     * replaced (a year 0-69 is 20xx, 70-100 19xx), out-of-range parts carried as timelib_update_ts carries them.
     */
    public static long mktime(PhpHost host, long hour, Long minute, Long second, Long month, Long day, Long year,
                              boolean gmt) {
        Timelib.Time now = new Timelib.Time();
        DateZones.Tz tzi = null;
        if (gmt) {
            Timelib.unixtime2gmt(now, time());
        } else {
            tzi = defaultTz(host);
            now.tzInfo = tzi;
            now.zoneType = Timelib.ZONETYPE_ID;
            Timelib.unixtime2local(now, time());
        }
        now.h = hour;
        if (minute != null) {
            now.i = minute;
        }
        if (second != null) {
            now.s = second;
        }
        if (month != null) {
            now.m = month;
        }
        if (day != null) {
            now.d = day;
        }
        if (year != null) {
            long y = year;
            if (y >= 0 && y < 70) {
                y += 2000;
            } else if (y >= 70 && y <= 100) {
                y += 1900;
            }
            now.y = y;
        }
        Timelib.updateTs(now, tzi);
        return now.sse;
    }

    /** checkdate(): a Gregorian date with a year 1 to 32767. */
    public static boolean checkdate(long month, long day, long year) {
        return year >= 1 && year <= 32767 && Timelib.validDate(year, month, day);
    }

    // ------------------------------------------------------------------ strtotime(), date_parse()

    /** strtotime(): the timestamp a string gives against base (null: now) in the default zone, or false. */
    public static Object strtotime(PhpHost host, byte[] time, Long base) {
        if (time.length == 0) {
            return false;
        }
        DateZones.Tz tzi = defaultTz(host);
        Timelib.Time now = new Timelib.Time();
        now.tzInfo = tzi;
        now.zoneType = Timelib.ZONETYPE_ID;
        Timelib.unixtime2local(now, base != null ? base : time());
        DateParser parser = DateParser.strtotime(time, host.state().date);
        if (!parser.errors.errors.isEmpty()) {
            return false;
        }
        Timelib.Time t = parser.time;
        DateParser.fillHoles(t, now, false);
        Timelib.updateTs(t, tzi);
        return t.sse;
    }

    /** date_parse(): the parts a string sets, timelib's warnings and errors, its zone and relative parts. */
    public static Object dateParse(PhpHost host, byte[] date) {
        DateParser parser = DateParser.strtotime(date, host.state().date);
        return parsed(host, parser);
    }

    /** date_parse_from_format(): as date_parse(), the string read by a format. */
    public static Object dateParseFromFormat(PhpHost host, byte[] format, byte[] date) {
        DateParser parser = DateParser.fromFormat(format, date, host.state().date);
        return parsed(host, parser);
    }

    private static void put(PhpHost host, Object array, String key, Object scalar) {
        host.put(array, str(host, key), scalar);
    }

    private static void putOwned(PhpHost host, Object array, String key, Object owned) {
        host.putOwned(array, str(host, key), owned);
    }

    private static void part(PhpHost host, Object array, String key, long value) {
        put(host, array, key, value == Timelib.UNSET ? (Object) false : (Object) value);
    }

    /** php_date_do_return_parsed_time. */
    private static Object parsed(PhpHost host, DateParser parser) {
        Timelib.Time t = parser.time;
        Object out = host.newHash(16);
        part(host, out, "year", t.y);
        part(host, out, "month", t.m);
        part(host, out, "day", t.d);
        part(host, out, "hour", t.h);
        part(host, out, "minute", t.i);
        part(host, out, "second", t.s);
        put(host, out, "fraction", t.us == Timelib.UNSET ? (Object) false : (Object) (t.us / 1000000.0));
        messages(host, out, "warning_count", "warnings", parser.errors.warnings);
        messages(host, out, "error_count", "errors", parser.errors.errors);
        put(host, out, "is_localtime", t.isLocaltime);
        if (t.isLocaltime) {
            part(host, out, "zone_type", t.zoneType);
            switch (t.zoneType) {
                case Timelib.ZONETYPE_OFFSET -> {
                    part(host, out, "zone", t.z);
                    put(host, out, "is_dst", t.dst != 0);
                }
                case Timelib.ZONETYPE_ID -> {
                    if (t.tzAbbr != null) {
                        putOwned(host, out, "tz_abbr", str(host, t.tzAbbr));
                    }
                    if (t.tzInfo != null) {
                        putOwned(host, out, "tz_id", str(host, t.tzInfo.name()));
                    }
                }
                case Timelib.ZONETYPE_ABBR -> {
                    part(host, out, "zone", t.z);
                    put(host, out, "is_dst", t.dst != 0);
                    putOwned(host, out, "tz_abbr", str(host, t.tzAbbr));
                }
                default -> {
                }
            }
        }
        if (t.haveRelative != 0) {
            Timelib.Rel r = t.relative;
            Object rel = host.newHash(8);
            put(host, rel, "year", r.y);
            put(host, rel, "month", r.m);
            put(host, rel, "day", r.d);
            put(host, rel, "hour", r.h);
            put(host, rel, "minute", r.i);
            put(host, rel, "second", r.s);
            if (r.haveWeekdayRelative) {
                put(host, rel, "weekday", (long) r.weekday);
            }
            if (r.haveSpecialRelative && r.specialType == Timelib.SPECIAL_WEEKDAY) {
                put(host, rel, "weekdays", r.specialAmount);
            }
            if (r.firstLastDayOf != 0) {
                put(host, rel, r.firstLastDayOf == Timelib.SPECIAL_FIRST_DAY_OF_MONTH ? "first_day_of_month"
                        : "last_day_of_month", true);
            }
            putOwned(host, out, "relative", rel);
        }
        return out;
    }

    /** zval_from_error_container's half: the count, and the messages by position (a later one replaces). */
    static void messages(PhpHost host, Object out, String countKey, String key,
                         java.util.List<DateParser.Message> messages) {
        put(host, out, countKey, (long) messages.size());
        Object list = host.newArray(messages.size());
        for (DateParser.Message message : messages) {
            host.putOwned(list, (long) message.position(), str(host, message.message()));
        }
        putOwned(host, out, key, list);
    }

    // ------------------------------------------------------------------ getdate(), localtime()

    /** getdate(): the default zone's parts of a timestamp (null: now), and the timestamp at 0. */
    public static Object getdate(PhpHost host, Long timestamp) {
        long ts = timestamp != null ? timestamp : time();
        Timelib.Time t = broken(host, ts, true);
        Object out = host.newHash(11);
        put(host, out, "seconds", t.s);
        put(host, out, "minutes", t.i);
        put(host, out, "hours", t.h);
        put(host, out, "mday", t.d);
        put(host, out, "wday", Timelib.dayOfWeek(t.y, t.m, t.d));
        put(host, out, "mon", t.m);
        put(host, out, "year", t.y);
        put(host, out, "yday", Timelib.dayOfYear(t.y, t.m, t.d));
        putOwned(host, out, "weekday", str(host, DateFormat.DAY_FULL[(int) Timelib.dayOfWeek(t.y, t.m, t.d)]));
        putOwned(host, out, "month", str(host, DateFormat.MON_FULL[(int) t.m - 1]));
        host.put(out, 0L, ts);
        return out;
    }

    /** localtime(): struct tm's fields in the default zone, as a list or by their names. */
    public static Object localtime(PhpHost host, Long timestamp, boolean associative) {
        Timelib.Time t = broken(host, timestamp != null ? timestamp : time(), true);
        long[] values = {t.s, t.i, t.h, t.d, t.m - 1, t.y - 1900, Timelib.dayOfWeek(t.y, t.m, t.d),
            Timelib.dayOfYear(t.y, t.m, t.d), t.dst};
        String[] names = {"tm_sec", "tm_min", "tm_hour", "tm_mday", "tm_mon", "tm_year", "tm_wday", "tm_yday",
            "tm_isdst"};
        Object out = associative ? host.newHash(9) : host.newArray(9);
        for (int i = 0; i < values.length; i++) {
            if (associative) {
                put(host, out, names[i], values[i]);
            } else {
                host.append(out, values[i]);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ strftime()

    /**
     * strftime() and gmstrftime() (php_strftime over the C library's strftime in the C locale, as the reference
     * php-cli runs): false for an empty format or result. The caller has raised the function's deprecation.
     */
    public static Object strftime(PhpHost host, byte[] format, Long timestamp, boolean gmt) {
        if (format.length == 0) {
            return false;
        }
        long ts = timestamp != null ? timestamp : time();
        Timelib.Time t = broken(host, ts, !gmt);
        DateZones.Offset offset = gmt ? new DateZones.Offset(0, false, "GMT", 0)
                : DateZones.info(t.tzInfo, ts);
        String result = DateStrftime.format(latin1(format), t, offset);
        return result.isEmpty() ? (Object) false : str(host, result);
    }

    // ------------------------------------------------------------------ timezones

    /** timezone_identifiers_list(): the database's identifiers of the groups, of a country, or all. */
    public static Object identifiers(PhpHost host, long what, byte[] country) {
        return identifiers(host, "timezone_identifiers_list", what, country);
    }

    /** timezone_identifiers_list() under the name it was called by (DateTimeZone::listIdentifiers() is an alias). */
    public static Object identifiers(PhpHost host, String function, long what, byte[] country) {
        if (what == PER_COUNTRY && (country == null || country.length != 2)) {
            throw CoreArgs.valueError(host, function, 2, "countryCode",
                    "must be a two-letter ISO 3166-1 compatible country code when argument #1 ($timezoneGroup) is "
                            + "DateTimeZone::PER_COUNTRY");
        }
        Object out = host.newArray(DateZones.count());
        for (int i = 0; i < DateZones.count(); i++) {
            String id = DateZones.id(i);
            boolean add;
            if (what == PER_COUNTRY) {
                String cc = DateZones.country(i);
                add = cc.charAt(0) == (country[0] & 0xff) && cc.charAt(1) == (country[1] & 0xff);
            } else {
                add = what == ALL_WITH_BC || DateZones.listed(i) && allowed(id, what);
            }
            if (add) {
                host.appendOwned(out, str(host, id));
            }
        }
        return out;
    }

    /** check_id_allowed: the groups' prefixes, case-insensitively. */
    private static boolean allowed(String id, long what) {
        for (int g = 0; g < GROUPS.length; g++) {
            String prefix = GROUPS[g];
            if ((what & 1L << g) != 0 && id.length() >= prefix.length()
                    && id.regionMatches(true, 0, prefix, 0, prefix.length())) {
                return true;
            }
        }
        return false;
    }

    /** timezone_abbreviations_list(): timelib's table by abbreviation, each entry's dst, offset and identifier. */
    public static Object abbreviations(PhpHost host) {
        Object out = host.newHash(256);
        Object group = null;
        String name = null;
        for (DateZones.Abbr entry : DateZones.abbreviations()) {
            if (!entry.name().equals(name)) {
                name = entry.name();
                group = host.newArray(4);
                host.putOwned(out, str(host, name), group);
            }
            Object element = host.newHash(3);
            put(host, element, "dst", entry.dst() != 0);
            put(host, element, "offset", (long) entry.offset());
            if (entry.id() != null) {
                putOwned(host, element, "timezone_id", str(host, entry.id()));
            } else {
                put(host, element, "timezone_id", host.nil());
            }
            host.appendOwned(group, element);
        }
        return out;
    }

    /** timezone_name_from_abbr(): the identifier timelib's abbr_search finds, or false. */
    public static Object nameFromAbbr(PhpHost host, byte[] abbr, long offset, long isdst) {
        String word = latin1(abbr);
        int nul = word.indexOf('\0');
        DateZones.Abbr entry = DateZones.abbrSearch(nul < 0 ? word : word.substring(0, nul), offset, isdst);
        return entry == null || entry.id() == null ? (Object) false : str(host, entry.id());
    }

    /** timezone_version_get(). */
    public static Object version(PhpHost host) {
        return str(host, DateZones.version());
    }
}
