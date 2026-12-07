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

    private static final byte[] EMPTY_BYTES = new byte[0];

    /** "+02:00" / "+0200": the offset's hours and minutes (seconds dropped), as the O, P and c formats. */
    private static void appendOffset(ByteSink out, boolean localtime, int offset, boolean colon) {
        out.write(localtime && offset < 0 ? '-' : '+');
        appendTwo(out, localtime ? Math.abs(offset / 3600) : 0);
        if (colon) {
            out.write(':');
        }
        appendTwo(out, localtime ? Math.abs(offset % 3600 / 60) : 0);
    }

    private static void appendAscii(ByteSink out, String s) {
        int len = s.length();
        for (int i = 0; i < len; i++) {
            out.write(s.charAt(i) & 0xff);
        }
    }

    private static void appendTwo(ByteSink out, long value) {
        if (value >= 0 && value < 100) {
            int v = (int) value;
            out.write('0' + (v / 10));
            out.write('0' + (v % 10));
            return;
        }
        appendLong(out, value);
    }

    private static void appendLong(ByteSink out, long value) {
        if (value >= 0 && value < 10) {
            out.write('0' + (int) value);
            return;
        }
        if (value >= 10 && value < 100) {
            int v = (int) value;
            out.write('0' + (v / 10));
            out.write('0' + (v % 10));
            return;
        }
        if (value == Long.MIN_VALUE) {
            appendAscii(out, "-9223372036854775808");
            return;
        }
        long v = value;
        if (v < 0) {
            out.write('-');
            v = -v;
        }
        long div = 1;
        while (v / div >= 10) {
            div *= 10;
        }
        while (div > 0) {
            out.write('0' + (int) (v / div));
            v %= div;
            div /= 10;
        }
    }

    private static void appendPad(ByteSink out, long value, int width) {
        if (value >= 0) {
            if (width == 2 && value < 100) {
                int v = (int) value;
                out.write('0' + (v / 10));
                out.write('0' + (v % 10));
                return;
            }
            if (width == 3 && value < 1000) {
                int v = (int) value;
                out.write('0' + (v / 100));
                out.write('0' + ((v / 10) % 10));
                out.write('0' + (v % 10));
                return;
            }
            if (width == 4 && value < 10000) {
                int v = (int) value;
                out.write('0' + (v / 1000));
                out.write('0' + ((v / 100) % 10));
                out.write('0' + ((v / 10) % 10));
                out.write('0' + (v % 10));
                return;
            }
            if (width == 6 && value < 1_000_000) {
                int v = (int) value;
                out.write('0' + (v / 100_000));
                out.write('0' + ((v / 10_000) % 10));
                out.write('0' + ((v / 1_000) % 10));
                out.write('0' + ((v / 100) % 10));
                out.write('0' + ((v / 10) % 10));
                out.write('0' + (v % 10));
                return;
            }
        }
        appendAscii(out, pad(value, width));
    }

    private static void appendUnsignedYear(ByteSink out, long y) {
        if (y >= 0 && y < 10000) {
            int v = (int) y;
            out.write('0' + (v / 1000));
            out.write('0' + ((v / 100) % 10));
            out.write('0' + ((v / 10) % 10));
            out.write('0' + (v % 10));
            return;
        }
        appendAscii(out, unsignedYear(y));
    }

    /**
     * php_date.c's date_format directly into Latin-1 bytes: computes timezone offset lazily only when the format
     * contains a timezone specifier, avoiding String/StringBuilder/getBytes allocations.
     */
    public static byte[] formatBytes(byte[] format, Timelib.Time t, boolean localtime) {
        int length = format.length;
        if (length == 0) {
            return EMPTY_BYTES;
        }
        DateZones.Offset offset = null;
        long[] isoweek = null;
        ByteSink out = new ByteSink(length + 16);
        for (int i = 0; i < length; i++) {
            int c = format[i] & 0xff;
            switch (c) {
                case 'd' -> appendTwo(out, t.d);
                case 'D' -> appendAscii(out, DAY_SHORT[(int) Timelib.dayOfWeek(t.y, t.m, t.d)]);
                case 'j' -> appendLong(out, t.d);
                case 'l' -> appendAscii(out, DAY_FULL[(int) Timelib.dayOfWeek(t.y, t.m, t.d)]);
                case 'S' -> appendAscii(out, englishSuffix(t.d));
                case 'w' -> appendLong(out, Timelib.dayOfWeek(t.y, t.m, t.d));
                case 'N' -> appendLong(out, Timelib.isoDayOfWeek(t.y, t.m, t.d));
                case 'z' -> appendLong(out, Timelib.dayOfYear(t.y, t.m, t.d));
                case 'W', 'o' -> {
                    if (isoweek == null) {
                        isoweek = Timelib.isoWeek(t.y, t.m, t.d);
                    }
                    if (c == 'W') {
                        appendTwo(out, isoweek[0]);
                    } else {
                        appendLong(out, isoweek[1]);
                    }
                }
                case 'F' -> appendAscii(out, MON_FULL[(int) t.m - 1]);
                case 'm' -> appendTwo(out, t.m);
                case 'M' -> appendAscii(out, MON_SHORT[(int) t.m - 1]);
                case 'n' -> appendLong(out, t.m);
                case 't' -> appendLong(out, Timelib.daysInMonth(t.y, t.m));
                case 'L' -> out.write(Timelib.isLeap((int) t.y) ? '1' : '0');
                case 'y' -> appendPad(out, (int) (t.y % 100), 2);
                case 'Y' -> {
                    if (t.y < 0) {
                        out.write('-');
                    }
                    appendUnsignedYear(out, t.y);
                }
                case 'x' -> {
                    if (t.y < 0) {
                        out.write('-');
                    } else if (t.y >= 10000) {
                        out.write('+');
                    }
                    appendUnsignedYear(out, t.y);
                }
                case 'X' -> {
                    out.write(t.y < 0 ? '-' : '+');
                    appendUnsignedYear(out, t.y);
                }
                case 'a' -> {
                    out.write(t.h >= 12 ? 'p' : 'a');
                    out.write('m');
                }
                case 'A' -> {
                    out.write(t.h >= 12 ? 'P' : 'A');
                    out.write('M');
                }
                case 'B' -> appendPad(out, beat(t.sse), 3);
                case 'g' -> appendLong(out, t.h % 12 != 0 ? (int) t.h % 12 : 12);
                case 'G' -> appendLong(out, (int) t.h);
                case 'h' -> appendTwo(out, t.h % 12 != 0 ? (int) t.h % 12 : 12);
                case 'H' -> appendTwo(out, (int) t.h);
                case 'i' -> appendTwo(out, (int) t.i);
                case 's' -> appendTwo(out, (int) t.s);
                case 'u' -> appendPad(out, (int) t.us, 6);
                case 'v' -> appendPad(out, (int) (t.us / 1000), 3);
                case 'I' -> {
                    if (localtime && offset == null) {
                        offset = offset(t);
                    }
                    out.write(localtime && offset.dst() ? '1' : '0');
                }
                case 'p' -> {
                    if (!localtime) {
                        out.write('Z');
                    } else {
                        if (offset == null) {
                            offset = offset(t);
                        }
                        if ("UTC".equals(offset.abbr()) || "Z".equals(offset.abbr())
                                || "GMT+0000".equals(offset.abbr())) {
                            out.write('Z');
                        } else {
                            appendOffset(out, true, offset.offset(), true);
                        }
                    }
                }
                case 'P' -> {
                    if (localtime && offset == null) {
                        offset = offset(t);
                    }
                    appendOffset(out, localtime, localtime ? offset.offset() : 0, true);
                }
                case 'O' -> {
                    if (localtime && offset == null) {
                        offset = offset(t);
                    }
                    appendOffset(out, localtime, localtime ? offset.offset() : 0, false);
                }
                case 'T' -> {
                    if (!localtime) {
                        appendAscii(out, "GMT");
                    } else {
                        if (offset == null) {
                            offset = offset(t);
                        }
                        appendAscii(out, String.valueOf(offset.abbr()));
                    }
                }
                case 'e' -> {
                    if (localtime && t.zoneType != Timelib.ZONETYPE_ID && offset == null) {
                        offset = offset(t);
                    }
                    appendZoneName(out, t, localtime, offset);
                }
                case 'Z' -> {
                    if (localtime && offset == null) {
                        offset = offset(t);
                    }
                    appendLong(out, localtime ? offset.offset() : 0);
                }
                case 'c' -> {
                    if (localtime && offset == null) {
                        offset = offset(t);
                    }
                    appendPad(out, t.y, 4);
                    out.write('-');
                    appendTwo(out, (int) t.m);
                    out.write('-');
                    appendTwo(out, (int) t.d);
                    out.write('T');
                    appendTwo(out, (int) t.h);
                    out.write(':');
                    appendTwo(out, (int) t.i);
                    out.write(':');
                    appendTwo(out, (int) t.s);
                    appendOffset(out, localtime, localtime ? offset.offset() : 0, true);
                }
                case 'r' -> {
                    if (localtime && offset == null) {
                        offset = offset(t);
                    }
                    appendAscii(out, DAY_SHORT[(int) Timelib.dayOfWeek(t.y, t.m, t.d)]);
                    out.write(',');
                    out.write(' ');
                    appendTwo(out, (int) t.d);
                    out.write(' ');
                    appendAscii(out, MON_SHORT[(int) t.m - 1]);
                    out.write(' ');
                    appendPad(out, t.y, 4);
                    out.write(' ');
                    appendTwo(out, (int) t.h);
                    out.write(':');
                    appendTwo(out, (int) t.i);
                    out.write(':');
                    appendTwo(out, (int) t.s);
                    out.write(' ');
                    appendOffset(out, localtime, localtime ? offset.offset() : 0, false);
                }
                case 'U' -> appendLong(out, t.sse);
                case '\\' -> {
                    i++;
                    out.write(i < length ? (format[i] & 0xff) : 0);
                }
                default -> out.write(c);
            }
        }
        return out.toByteArray();
    }

    /**
     * php_date.c's date_format: the format's characters for a time; localtime false is gmdate's UTC. A backslash
     * prints the next byte (a trailing one prints the string's terminating NUL, as php-src does).
     */
    public static String format(String format, Timelib.Time t, boolean localtime) {
        if (format.isEmpty()) {
            return "";
        }
        return DateCore.latin1(formatBytes(DateCore.bytes(format), t, localtime));
    }

    /** The e format: the identifier, the abbreviation, or the offset with its seconds when it has any. */
    private static void appendZoneName(ByteSink out, Timelib.Time t, boolean localtime, DateZones.Offset offset) {
        if (!localtime) {
            appendAscii(out, "UTC");
            return;
        }
        switch (t.zoneType) {
            case Timelib.ZONETYPE_ID -> appendAscii(out, t.tzInfo.name());
            case Timelib.ZONETYPE_ABBR -> appendAscii(out, offset.abbr());
            case Timelib.ZONETYPE_OFFSET -> {
                int o = offset.offset();
                out.write(o < 0 ? '-' : '+');
                appendTwo(out, Math.abs(o / 3600));
                out.write(':');
                appendTwo(out, Math.abs(o % 3600 / 60));
                if (o % 60 != 0) {
                    out.write(':');
                    appendTwo(out, Math.abs(o % 60));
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
        return switch (format) {
            case 'd', 'j' -> (int) t.d;
            case 'N' -> (int) Timelib.isoDayOfWeek(t.y, t.m, t.d);
            case 'w' -> (int) Timelib.dayOfWeek(t.y, t.m, t.d);
            case 'z' -> (int) Timelib.dayOfYear(t.y, t.m, t.d);
            case 'W' -> (int) Timelib.isoWeek(t.y, t.m, t.d)[0];
            case 'm', 'n' -> (int) t.m;
            case 't' -> (int) Timelib.daysInMonth(t.y, t.m);
            case 'L' -> Timelib.isLeap((int) t.y) ? 1 : 0;
            case 'y' -> (int) (t.y % 100);
            case 'Y' -> (int) t.y;
            case 'o' -> (int) Timelib.isoWeek(t.y, t.m, t.d)[1];
            case 'B' -> beat(t.sse);
            case 'g', 'h' -> (int) (t.h % 12 != 0 ? (int) t.h % 12 : 12);
            case 'H', 'G' -> (int) t.h;
            case 'i' -> (int) t.i;
            case 's' -> (int) t.s;
            case 'I' -> DateZones.info(t.tzInfo, t.sse).dst() ? 1 : 0;
            case 'Z' -> DateZones.info(t.tzInfo, t.sse).offset();
            case 'U' -> (int) t.sse;
            default -> -1;
        };
    }
}
