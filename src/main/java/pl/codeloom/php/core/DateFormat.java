package pl.codeloom.php.core;

/**
 * ext/date's formatters over a {@link Timelib.Time}: php_date.c's date_format (date(), gmdate(),
 * DateTimeInterface::format()) and php_idate (idate()). Strings are Latin-1 (one char per byte).
 */
public final class DateFormat {
    private DateFormat() {
    }

    static final String[] MON_FULL = {"January", "February", "March", "April", "May", "June", "July", "August",
            "September", "October", "November", "December"};
    static final String[] MON_SHORT = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov",
            "Dec"};
    static final String[] DAY_FULL = {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};
    static final String[] DAY_SHORT = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};

    /** "%02d". */
    static String two(long value) {
        return value >= 0 && value < 10 ? "0" + value : Long.toString(value);
    }

    /** "%0<width>d" of a C int or long: the sign counts toward the width. */
    static String pad(long value, int width) {
        String digits = Long.toString(Math.abs(value));
        StringBuilder out = new StringBuilder(width + 1);
        if (value < 0) {
            out.append('-');
        }
        for (int i = digits.length() + (value < 0 ? 1 : 0); i < width; i++) {
            out.append('0');
        }
        return out.append(value == Long.MIN_VALUE ? "9223372036854775808" : digits).toString();
    }

    /** "%04llu" of the year's magnitude (PRIu64 of php_date_llabs). */
    private static String unsignedYear(long y) {
        String digits = Long.toUnsignedString(y < 0 ? -y : y);
        return digits.length() >= 4 ? digits : "0000".substring(digits.length()) + digits;
    }

    static String englishSuffix(long number) {
        if (number >= 10 && number <= 19) {
            return "th";
        }
        return switch ((int) (number % 10)) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
    }

    /** The zone's offset, DST flag and abbreviation date_format prints for a time (localtime only). */
    static DateZones.Offset offset(Timelib.Time t) {
        return switch (t.zoneType) {
            case Timelib.ZONETYPE_ABBR -> new DateZones.Offset(t.z + t.dst * 3600, t.dst != 0, t.tzAbbr, 0);
            case Timelib.ZONETYPE_OFFSET -> new DateZones.Offset(t.z, false, "GMT" + (t.z < 0 ? '-' : '+')
                    + two(Math.abs(t.z / 3600)) + two(Math.abs(t.z % 3600 / 60)), 0);
            case Timelib.ZONETYPE_ID -> DateZones.info(t.tzInfo, t.sse);
            default -> new DateZones.Offset(0, false, null, 0);
        };
    }

    /** "+02:00" / "+0200": the offset's hours and minutes (seconds dropped), as the O, P and c formats. */
    private static void offset(StringBuilder out, boolean localtime, int offset, boolean colon) {
        out.append(localtime ? offset < 0 ? '-' : '+' : '+');
        out.append(two(localtime ? Math.abs(offset / 3600) : 0));
        if (colon) {
            out.append(':');
        }
        out.append(two(localtime ? Math.abs(offset % 3600 / 60) : 0));
    }

    /**
     * php_date.c's date_format: the format's characters for a time; localtime false is gmdate's UTC. A backslash
     * prints the next byte (a trailing one prints the string's terminating NUL, as php-src does).
     */
    public static String format(String format, Timelib.Time t, boolean localtime) {
        int length = format.length();
        if (length == 0) {
            return "";
        }
        DateZones.Offset offset = localtime ? offset(t) : null;
        long[] isoweek = null;
        StringBuilder out = new StringBuilder(length + 16);
        for (int i = 0; i < length; i++) {
            char c = format.charAt(i);
            switch (c) {
                case 'd' -> out.append(two(t.d));
                case 'D' -> out.append(DAY_SHORT[(int) Timelib.dayOfWeek(t.y, t.m, t.d)]);
                case 'j' -> out.append(t.d);
                case 'l' -> out.append(DAY_FULL[(int) Timelib.dayOfWeek(t.y, t.m, t.d)]);
                case 'S' -> out.append(englishSuffix(t.d));
                case 'w' -> out.append(Timelib.dayOfWeek(t.y, t.m, t.d));
                case 'N' -> out.append(Timelib.isoDayOfWeek(t.y, t.m, t.d));
                case 'z' -> out.append(Timelib.dayOfYear(t.y, t.m, t.d));
                case 'W', 'o' -> {
                    if (isoweek == null) {
                        isoweek = Timelib.isoWeek(t.y, t.m, t.d);
                    }
                    out.append(c == 'W' ? two(isoweek[0]) : Long.toString(isoweek[1]));
                }
                case 'F' -> out.append(MON_FULL[(int) t.m - 1]);
                case 'm' -> out.append(two(t.m));
                case 'M' -> out.append(MON_SHORT[(int) t.m - 1]);
                case 'n' -> out.append(t.m);
                case 't' -> out.append(Timelib.daysInMonth(t.y, t.m));
                case 'L' -> out.append(Timelib.isLeap((int) t.y) ? 1 : 0);
                case 'y' -> out.append(pad((int) (t.y % 100), 2));
                case 'Y' -> out.append(t.y < 0 ? "-" : "").append(unsignedYear(t.y));
                case 'x' -> out.append(t.y < 0 ? "-" : t.y >= 10000 ? "+" : "").append(unsignedYear(t.y));
                case 'X' -> out.append(t.y < 0 ? "-" : "+").append(unsignedYear(t.y));
                case 'a' -> out.append(t.h >= 12 ? "pm" : "am");
                case 'A' -> out.append(t.h >= 12 ? "PM" : "AM");
                case 'B' -> out.append(pad(beat(t.sse), 3));
                case 'g' -> out.append(t.h % 12 != 0 ? (int) t.h % 12 : 12);
                case 'G' -> out.append((int) t.h);
                case 'h' -> out.append(two(t.h % 12 != 0 ? (int) t.h % 12 : 12));
                case 'H' -> out.append(two((int) t.h));
                case 'i' -> out.append(two((int) t.i));
                case 's' -> out.append(two((int) t.s));
                case 'u' -> out.append(pad((int) t.us, 6));
                case 'v' -> out.append(pad((int) (t.us / 1000), 3));
                case 'I' -> out.append(localtime && offset.dst() ? 1 : 0);
                case 'p' -> {
                    if (!localtime || "UTC".equals(offset.abbr()) || "Z".equals(offset.abbr())
                            || "GMT+0000".equals(offset.abbr())) {
                        out.append('Z');
                    } else {
                        offset(out, true, offset.offset(), true);
                    }
                }
                case 'P' -> offset(out, localtime, localtime ? offset.offset() : 0, true);
                case 'O' -> offset(out, localtime, localtime ? offset.offset() : 0, false);
                case 'T' -> out.append(localtime ? String.valueOf(offset.abbr()) : "GMT");
                case 'e' -> zoneName(out, t, localtime, offset);
                case 'Z' -> out.append(localtime ? offset.offset() : 0);
                case 'c' -> {
                    out.append(pad(t.y, 4)).append('-').append(two((int) t.m)).append('-').append(two((int) t.d))
                            .append('T').append(two((int) t.h)).append(':').append(two((int) t.i)).append(':')
                            .append(two((int) t.s));
                    offset(out, localtime, localtime ? offset.offset() : 0, true);
                }
                case 'r' -> {
                    out.append(DAY_SHORT[(int) Timelib.dayOfWeek(t.y, t.m, t.d)]).append(", ")
                            .append(two((int) t.d)).append(' ').append(MON_SHORT[(int) t.m - 1]).append(' ')
                            .append(pad(t.y, 4)).append(' ').append(two((int) t.h)).append(':')
                            .append(two((int) t.i)).append(':').append(two((int) t.s)).append(' ');
                    offset(out, localtime, localtime ? offset.offset() : 0, false);
                }
                case 'U' -> out.append(t.sse);
                case '\\' -> {
                    i++;
                    out.append(i < length ? format.charAt(i) : '\0');
                }
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /** The e format: the identifier, the abbreviation, or the offset with its seconds when it has any. */
    private static void zoneName(StringBuilder out, Timelib.Time t, boolean localtime, DateZones.Offset offset) {
        if (!localtime) {
            out.append("UTC");
            return;
        }
        switch (t.zoneType) {
            case Timelib.ZONETYPE_ID -> out.append(t.tzInfo.name());
            case Timelib.ZONETYPE_ABBR -> out.append(offset.abbr());
            case Timelib.ZONETYPE_OFFSET -> {
                int o = offset.offset();
                out.append(o < 0 ? '-' : '+').append(two(Math.abs(o / 3600))).append(':')
                        .append(two(Math.abs(o % 3600 / 60)));
                if (o % 60 != 0) {
                    out.append(':').append(two(Math.abs(o % 60)));
                }
            }
            default -> {
            }
        }
    }

    /** Swatch Internet time of a moment: ((sse % 86400) + 3600) * 10, as an int, over 864 per beat. */
    private static int beat(long sse) {
        int retval = (int) ((sse % 86400 + 3600) * 10);
        if (retval < 0) {
            retval += 864000;
        }
        return retval / 864 % 1000;
    }

    /** php_idate over a time in the default zone: the format character's value, or -1 for an unknown one. */
    static long idate(char format, Timelib.Time t) {
        DateZones.Offset offset = DateZones.info(t.tzInfo, t.sse);
        long[] isoweek = Timelib.isoWeek(t.y, t.m, t.d);
        return switch (format) {
            case 'd', 'j' -> (int) t.d;
            case 'N' -> (int) Timelib.isoDayOfWeek(t.y, t.m, t.d);
            case 'w' -> (int) Timelib.dayOfWeek(t.y, t.m, t.d);
            case 'z' -> (int) Timelib.dayOfYear(t.y, t.m, t.d);
            case 'W' -> (int) isoweek[0];
            case 'm', 'n' -> (int) t.m;
            case 't' -> (int) Timelib.daysInMonth(t.y, t.m);
            case 'L' -> Timelib.isLeap((int) t.y) ? 1 : 0;
            case 'y' -> (int) (t.y % 100);
            case 'Y' -> (int) t.y;
            case 'o' -> (int) isoweek[1];
            case 'B' -> beat(t.sse);
            case 'g', 'h' -> (int) (t.h % 12 != 0 ? (int) t.h % 12 : 12);
            case 'H', 'G' -> (int) t.h;
            case 'i' -> (int) t.i;
            case 's' -> (int) t.s;
            case 'I' -> offset.dst() ? 1 : 0;
            case 'Z' -> offset.offset();
            case 'U' -> (int) t.sse;
            default -> -1;
        };
    }
}
