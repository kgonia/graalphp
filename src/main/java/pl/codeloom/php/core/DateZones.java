package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * timelib's timezone database as PHP 8.5.13 has it (its bundled timezonedb), from tz-tables.txt (tools/tz-tables.php,
 * run in the reference container): timelib's abbreviation table (timezonemap.h), its fallback map, the index of
 * identifiers with their flags and countries, and per identifier its local time types, its transitions and the POSIX
 * rule its transitions follow after them. Text here is Latin-1: one char per byte of the PHP string.
 */
public final class DateZones {
    private DateZones() {
    }

    /**
     * A timelib_tzinfo: an identifier of the database, by the name it was asked for (php-src keeps the spelling
     * given: "europe/warsaw" stays so), with the index entry it matched.
     */
    public record Tz(String name, int index) {
        /**
         * The java.time zone of the identifier (Truffle's error_log() timestamps): a backward link java.time lacks
         * maps to its target, a zone it lacks altogether to the zone's offset now.
         */
        public ZoneId zoneId() {
            String target = switch (Tables.IDS[index]) {
                case "EST" -> "America/Panama";
                case "MST" -> "America/Phoenix";
                case "HST" -> "Pacific/Honolulu";
                case "ROC" -> "Asia/Taipei";
                case "GMT+0", "GMT-0" -> "Etc/GMT";
                case "Factory" -> "Etc/UTC";
                default -> Tables.IDS[index];
            };
            try {
                return ZoneId.of(target);
            } catch (DateTimeException e) {
                return ZoneOffset.ofTotalSeconds(info(this, Instant.now().getEpochSecond()).offset());
            }
        }
    }

    /** timelib_time_offset: a zone's UTC offset at a moment, its DST flag, abbreviation and the period's start. */
    public record Offset(int offset, boolean dst, String abbr, long transition) {
    }

    /** An entry of DateTimeZone::getTransitions(): timestamp, UTC offset, DST flag and abbreviation. */
    public record Transition(long ts, int offset, boolean dst, String abbr) {
    }

    /** DateTimeZone::getLocation(): ISO 3166-1 country code, coordinates and comments. */
    public record Location(String countryCode, double latitude, double longitude, String comments) {
    }

    /** An entry of timelib_timezone_lookup or of the fallback map: abbreviation, DST flag, UTC offset, identifier. */
    public record Abbr(String name, int dst, int offset, String id) {
    }

    /**
     * A zone's data: its ttinfo types (the first in effect before the first transition), its transitions (moment and
     * type) and, when it keeps changing after them, the POSIX rule it follows from rule.from() on.
     */
    private record Zone(int[] offsets, boolean[] dsts, String[] abbrs, long[] times, int[] types, Rule rule) {
        /** timelib_fetch_timezone_offset: the type in effect at a moment and the start of its period. */
        Offset info(long ts) {
            if (rule != null && ts >= rule.from()) {
                return rule.info(this, ts);
            }
            int at = -1;
            int low = 0;
            int high = times.length - 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                if (times[mid] <= ts) {
                    at = mid;
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            return at < 0 ? type(0, Long.MIN_VALUE) : type(types[at], times[at]);
        }

        Offset type(int type, long transition) {
            return new Offset(offsets[type], dsts[type], abbrs[type], transition);
        }
    }

    /**
     * A POSIX TZ string's DST rule (timelib_posix_str): every year, to dstType on the dst date at local standard time,
     * back to stdType on the std date at local DST time. A date is {month, week (5: last), weekday, seconds};
     * firstAbbr is the zone's first abbreviation (tz->timezone_abbr).
     */
    private record Rule(long from, int dstType, int stdType, int[] dst, int[] std, String firstAbbr) {
        /**
         * timelib_fetch_posix_timezone_offset: the period holding a moment among the year's and its neighbours'. Near
         * the ends of the timestamp range the transitions overflow as php-src's do; when none follows the moment,
         * timelib_get_time_zone_info reads offset 0 with the zone's first abbreviation.
         */
        Offset info(Zone zone, long ts) {
            long year = Timelib.dateFromEpochDays(Math.floorDiv(ts, 86_400L))[0];
            long[] times = new long[6];
            int[] types = new int[6];
            for (int k = 0; k < 3; k++) {
                year(zone, year - 1 + k, times, types, 2 * k);
            }
            for (int i = 1; i < 6; i++) {
                if (ts < times[i]) {
                    return zone.type(types[i - 1], times[i - 1]);
                }
            }
            return new Offset(0, false, firstAbbr, 0);
        }

        /** timelib_get_transitions_for_year: the year's two transitions in order. */
        void year(Zone zone, long year, long[] times, int[] types, int at) {
            long begin = date(dst, year) - zone.offsets()[stdType];
            long end = date(std, year) - zone.offsets()[dstType];
            boolean beginFirst = begin < end;
            times[at] = beginFirst ? begin : end;
            types[at] = beginFirst ? dstType : stdType;
            times[at + 1] = beginFirst ? end : begin;
            types[at + 1] = beginFirst ? stdType : dstType;
        }

        /** calc_transition of an M<month>.<week>.<weekday>/<time> date: its local time, in seconds since the epoch. */
        private static long date(int[] date, long year) {
            long first = Timelib.dayOfWeek(year, date[0], 1);
            long day = 1 + Math.floorMod(date[2] - first, 7) + (date[1] - 1) * 7L;
            long length = Timelib.daysInMonth(year, date[0]);
            while (day > length) {
                day -= 7;
            }
            return Timelib.epochDays(year, date[0], day) * 86_400L + date[3];
        }
    }

    /** timelib_timezone_utc: what "utc" and "gmt" find. */
    private static final Abbr UTC = new Abbr("utc", 0, 0, "UTC");

    /** The tables, parsed on first use (class initialization does that once, thread-safely). */
    private static final class Tables {
        static final String VERSION;
        static final Abbr[] ABBREVIATIONS;
        static final Abbr[] FALLBACK;
        static final String[] IDS;
        static final boolean[] LISTED;
        static final String[] COUNTRIES;
        static final Zone[] ZONES;

        static {
            List<Abbr> abbreviations = new ArrayList<>();
            List<Abbr> fallback = new ArrayList<>();
            List<String[]> ids = new ArrayList<>();
            List<String[]> zones = new ArrayList<>();
            String version = "";
            for (String line : new String(Resources.read("tz-tables.txt"), StandardCharsets.ISO_8859_1).split("\n")) {
                String[] f = line.split(" ");
                switch (f[0]) {
                    case "version" -> version = f[1];
                    case "abbr" -> abbreviations.add(new Abbr(f[1], Integer.parseInt(f[2]), Integer.parseInt(f[3]),
                            f[4].equals("-") ? null : f[4]));
                    case "fallback" -> fallback.add(new Abbr("", Integer.parseInt(f[2]), Integer.parseInt(f[1]),
                            f[3]));
                    case "id" -> ids.add(f);
                    case "zone" -> zones.add(f);
                    default -> {
                    }
                }
            }
            VERSION = version;
            ABBREVIATIONS = abbreviations.toArray(new Abbr[0]);
            FALLBACK = fallback.toArray(new Abbr[0]);
            int count = ids.size();
            IDS = new String[count];
            LISTED = new boolean[count];
            COUNTRIES = new String[count];
            ZONES = new Zone[count];
            Map<String, Zone> byId = new HashMap<>();
            for (int i = 0; i < count; i++) {
                IDS[i] = ids.get(i)[1];
                LISTED[i] = ids.get(i)[2].equals("1");
                COUNTRIES[i] = ids.get(i)[3];
                String[] f = zones.get(i);
                ZONES[i] = f[2].startsWith("=") ? byId.get(f[2].substring(1)) : zone(f);
                byId.put(f[1], ZONES[i]);
            }
        }

        /** A zone line: zone <id> <types> <transitions> [<rule>] (tools/tz-tables.php). */
        private static Zone zone(String[] f) {
            String[] entries = f[2].split(",");
            int[] offsets = new int[entries.length];
            boolean[] dsts = new boolean[entries.length];
            String[] abbrs = new String[entries.length];
            for (int i = 0; i < entries.length; i++) {
                String[] parts = entries[i].split(":", 3);
                offsets[i] = Integer.parseInt(parts[0]);
                dsts[i] = parts[1].equals("1");
                abbrs[i] = parts[2];
            }
            String[] list = f[3].equals("-") ? new String[0] : f[3].split(",");
            long[] times = new long[list.length];
            int[] types = new int[list.length];
            long ts = 0;
            for (int i = 0; i < list.length; i++) {
                int colon = list[i].indexOf(':');
                ts += Long.parseLong(list[i].substring(0, colon));
                times[i] = ts;
                types[i] = Integer.parseInt(list[i].substring(colon + 1));
            }
            Rule rule = null;
            if (f.length > 4) {
                String[] r = f[4].split(":");
                rule = new Rule(Long.parseLong(r[0]), Integer.parseInt(r[1]), Integer.parseInt(r[2]), date(r[3]),
                        date(r[4]), r[5]);
            }
            return new Zone(offsets, dsts, abbrs, times, types, rule);
        }

        /** A rule's date: <month>.<week>.<weekday>/<seconds>. */
        private static int[] date(String text) {
            String[] parts = text.split("[./]");
            return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]),
                    Integer.parseInt(parts[3])};
        }
    }

    /** timelib_strcasecmp: ASCII case folded, then the shorter string first. */
    static int compareFolded(String a, String b) {
        int n = Math.min(a.length(), b.length());
        for (int i = 0; i < n; i++) {
            int c1 = fold(a.charAt(i));
            int c2 = fold(b.charAt(i));
            if (c1 != c2) {
                return c1 - c2;
            }
        }
        return a.length() - b.length();
    }

    static int fold(char c) {
        return c >= 'A' && c <= 'Z' ? c + 32 : c;
    }

    /**
     * seek_to_tz_position: the index entry of a name, by timelib's binary search under timelib_strcasecmp, or -1
     * (timelib_timezone_id_is_valid is >= 0).
     */
    public static int find(String name) {
        String[] ids = Tables.IDS;
        int left = 0;
        int right = ids.length - 1;
        while (left <= right) {
            int mid = (left + right) >>> 1;
            int cmp = compareFolded(name, ids[mid]);
            if (cmp < 0) {
                right = mid - 1;
            } else if (cmp > 0) {
                left = mid + 1;
            } else {
                return mid;
            }
        }
        return -1;
    }

    /** timelib_parse_tzfile: the zone of a name (case-insensitive, the name kept as given), or null. */
    public static Tz tz(String name) {
        int index = find(name);
        return index < 0 ? null : new Tz(name, index);
    }

    /** The database's index entries in order (timezone_identifiers_list over timelib_timezone_identifiers_list). */
    static int count() {
        return Tables.IDS.length;
    }

    static String id(int index) {
        return Tables.IDS[index];
    }

    /** The bc flag: listed by DateTimeZone::listIdentifiers() (not only kept for backwards compatibility). */
    static boolean listed(int index) {
        return Tables.LISTED[index];
    }

    static String country(int index) {
        return Tables.COUNTRIES[index];
    }

    /** The database's version (timezone_version_get()). */
    static String version() {
        return Tables.VERSION;
    }

    /** timelib_timezone_abbreviations_list. */
    static Abbr[] abbreviations() {
        return Tables.ABBREVIATIONS;
    }

    /**
     * abbr_search: "utc" and "gmt" are UTC; else the table's first entry of the name with the offset (gmtoffset -1:
     * the first of the name), or its first of the name; else the fallback map's entry of the offset and DST flag.
     */
    static Abbr abbrSearch(String word, long gmtoffset, long isdst) {
        if (compareFolded("utc", word) == 0 || compareFolded("gmt", word) == 0) {
            return UTC;
        }
        Abbr first = null;
        for (Abbr entry : Tables.ABBREVIATIONS) {
            if (compareFolded(word, entry.name()) == 0) {
                if (first == null) {
                    first = entry;
                    if (gmtoffset == -1) {
                        return entry;
                    }
                }
                if (entry.offset() == gmtoffset) {
                    return entry;
                }
            }
        }
        if (first != null) {
            return first;
        }
        for (Abbr entry : Tables.FALLBACK) {
            if (entry.offset() == gmtoffset && entry.dst() == isdst) {
                return entry;
            }
        }
        return null;
    }

    /** timelib_get_time_zone_info: the offset, DST flag, abbreviation and period start at a moment. */
    public static Offset info(Tz tz, long ts) {
        return Tables.ZONES[tz.index()].info(ts);
    }

    /** DateTimeZone::getLocation() of an identifier zone. */
    public static Location location(Tz tz) {
        int i = tz.index();
        return new Location(Tables.COUNTRIES[i], Locations.LATITUDES[i], Locations.LONGITUDES[i],
                Locations.COMMENTS[i]);
    }

    /** DateTimeZone::getTransitions() of an identifier zone in [begin, end]. */
    public static List<Transition> transitions(Tz tz, long begin, long end) {
        Zone zone = Tables.ZONES[tz.index()];
        List<Transition> out = new ArrayList<>();
        Offset initial = zone.info(begin);
        out.add(new Transition(begin, initial.offset(), initial.dst(), initial.abbr()));
        if (begin > end) {
            return out;
        }
        long[] times = zone.times();
        int[] types = zone.types();
        int low = 0;
        int high = times.length - 1;
        int start = times.length;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (times[mid] >= begin) {
                start = mid;
                high = mid - 1;
            } else {
                low = mid + 1;
            }
        }
        long listedEnd = zone.rule() != null ? Math.min(end, zone.rule().from() - 1) : end;
        for (int i = start; i < times.length && times[i] <= listedEnd; i++) {
            int t = types[i];
            out.add(new Transition(times[i], zone.offsets()[t], zone.dsts()[t], zone.abbrs()[t]));
        }
        Rule rule = zone.rule();
        if (rule != null && end >= rule.from()) {
            long ruleStart = Math.max(begin, rule.from());
            long startYear = Timelib.dateFromEpochDays(Math.floorDiv(ruleStart, 86_400L))[0] - 1;
            long endYear = Timelib.dateFromEpochDays(Math.floorDiv(end, 86_400L))[0] + 1;
            long[] yrTimes = new long[2];
            int[] yrTypes = new int[2];
            for (long y = startYear; y <= endYear; y++) {
                rule.year(zone, y, yrTimes, yrTypes, 0);
                for (int k = 0; k < 2; k++) {
                    if (yrTimes[k] >= ruleStart && yrTimes[k] <= end) {
                        int t = yrTypes[k];
                        out.add(new Transition(yrTimes[k], zone.offsets()[t], zone.dsts()[t], zone.abbrs()[t]));
                    }
                }
                if (y == Long.MAX_VALUE) {
                    break;
                }
            }
        }
        return out;
    }

    /** Lazy location coordinates and comments from tz-locations.txt (one line per Tables.IDS entry). */
    private static final class Locations {
        static final double[] LATITUDES;
        static final double[] LONGITUDES;
        static final String[] COMMENTS;

        static {
            String[] lines = new String(Resources.read("tz-locations.txt"), StandardCharsets.UTF_8).split("\n", -1);
            int count = Tables.IDS.length;
            LATITUDES = new double[count];
            LONGITUDES = new double[count];
            COMMENTS = new String[count];
            for (int i = 0; i < count; i++) {
                String[] parts = lines[i].split("\t", 3);
                LATITUDES[i] = Double.parseDouble(parts[0]);
                LONGITUDES[i] = Double.parseDouble(parts[1]);
                COMMENTS[i] = parts.length > 2 ? unescape(parts[2]) : "";
            }
        }

        private static String unescape(String s) {
            if (s.indexOf('\\') < 0) {
                return s;
            }
            StringBuilder out = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    char next = s.charAt(++i);
                    out.append(switch (next) {
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        case 't' -> '\t';
                        default -> next;
                    });
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }
    }
}
