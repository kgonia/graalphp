package pl.codeloom.php.core;

/**
 * php_strftime's call of the C library: glibc's strftime in the C locale, as the reference php-cli (Debian, TZ
 * unset, so the process zone is UTC) runs it over the struct tm php_strftime fills. Flags _ - 0 ^ #, a field width,
 * the E and O modifiers where glibc accepts them, glibc's padding of signs and subformats, an unknown conversion
 * copied as written; a result over 4095 bytes (php_strftime's last buffer) or an empty one is null.
 */
final class DateStrftime {
    private DateStrftime() {
    }

    /** The longest result php_strftime's buffer takes. */
    private static final int MAX = 4095;

    /** struct tm as php_strftime fills it. */
    private record Tm(int sec, int min, int hour, int mday, int mon, int year, int wday, int yday, int isdst,
                      int gmtoff, String zone) {
    }

    /** Thrown when the result cannot fit (glibc returns 0). */
    private static final class TooLong extends RuntimeException {
        TooLong() {
            super(null, null, false, false);
        }
    }

    /** The conversions glibc takes with E, and with O (the rest go to bad_format with that modifier). */
    private static final String WITH_E = "cCnpPrRstTuxXyYzZ%";
    private static final String WITH_O = "bBhCdegGHIjklmMnpPrRsStTuUVwWyzZ%";

    static String format(String format, Timelib.Time t, DateZones.Offset offset) {
        Tm tm = new Tm((int) t.s, (int) t.i, (int) t.h, (int) t.d, (int) t.m - 1, (int) (t.y - 1900),
                (int) Timelib.dayOfWeek(t.y, t.m, t.d), (int) Timelib.dayOfYear(t.y, t.m, t.d),
                offset.dst() ? 1 : 0, offset.offset(), offset.abbr());
        StringBuilder out = new StringBuilder();
        try {
            format(out, format, tm);
        } catch (TooLong e) {
            return "";
        }
        return out.toString();
    }

    private static void check(StringBuilder out, long more) {
        if (out.length() + more > MAX) {
            throw new TooLong();
        }
    }

    /** glibc's add/cpy: the text right-aligned in width (zeros for the 0 flag, else spaces), case converted. */
    private static void add(StringBuilder out, String text, int width, int pad, boolean lower, boolean upper) {
        int delta = width - text.length();
        check(out, (long) text.length() + Math.max(delta, 0));
        for (int i = 0; i < delta; i++) {
            out.append(pad == '0' ? '0' : ' ');
        }
        if (lower) {
            out.append(Ascii.lower(text));
        } else if (upper) {
            out.append(Timelib.upper(text));
        } else {
            out.append(text);
        }
    }

    /** DO_NUMBER's do_number and do_number_sign_and_padding: d (or width) places, zero or space padded. */
    private static void number(StringBuilder out, int d, long value, int pad, int width) {
        int digits = Math.max(d, width);
        String buf = Long.toString(value);
        if (pad != '-') {
            int padding = digits - buf.length();
            if (padding > 0) {
                check(out, padding);
                if (pad == '_') {
                    out.append(" ".repeat(padding));
                    width = width > padding ? width - padding : 0;
                } else {
                    if (value < 0) {
                        out.append('-');
                        buf = buf.substring(1);
                    }
                    out.append("0".repeat(padding));
                    width = 0;
                }
            }
        }
        add(out, buf, width, pad, false, false);
    }

    /** iso_week_days: the days since the Monday of the ISO week holding yday (negative: last year's week). */
    private static int isoWeekDays(int yday, int wday) {
        int bigEnoughMultipleOf7 = (366 / 7 + 2) * 7;
        return yday - (yday - wday + 4 + bigEnoughMultipleOf7) % 7 + 4 - 1;
    }

    private static void format(StringBuilder out, String format, Tm tm) {
        int n = format.length();
        for (int i = 0; i < n; i++) {
            char c = format.charAt(i);
            if (c == '\0') {
                return;
            }
            if (c != '%') {
                check(out, 1);
                out.append(c);
                continue;
            }
            int start = i;
            int pad = 0;
            boolean upper = false;
            boolean changeCase = false;
            while (true) {
                char flag = ++i < n ? format.charAt(i) : '\0';
                if (flag == '_' || flag == '-' || flag == '0') {
                    pad = flag;
                } else if (flag == '^') {
                    upper = true;
                } else if (flag == '#') {
                    changeCase = true;
                } else {
                    break;
                }
            }
            int width = -1;
            if (i < n && Character.isDigit(format.charAt(i))) {
                width = 0;
                while (i < n && format.charAt(i) >= '0' && format.charAt(i) <= '9') {
                    width = width > (Integer.MAX_VALUE - (format.charAt(i) - '0')) / 10 ? Integer.MAX_VALUE
                            : width * 10 + format.charAt(i) - '0';
                    i++;
                }
                if (width > MAX) {
                    throw new TooLong();
                }
            }
            int modifier = 0;
            if (i < n && (format.charAt(i) == 'E' || format.charAt(i) == 'O')) {
                modifier = format.charAt(i++);
            }
            char conversion = i < n ? format.charAt(i) : '\0';
            if (conversion == '\0') {
                // % at the end of the format: what was read is copied
                i--;
                badFormat(out, format, start, i, width, pad, upper);
                continue;
            }
            if (modifier == 'E' && WITH_E.indexOf(conversion) < 0 || modifier == 'O' && WITH_O.indexOf(conversion) < 0
                    || !conversion(out, conversion, tm, pad, width, upper, changeCase)) {
                badFormat(out, format, start, i, width, pad, upper);
            }
        }
    }

    /** bad_format: the conversion as written, from its % to here. */
    private static void badFormat(StringBuilder out, String format, int start, int end, int width, int pad,
                                  boolean upper) {
        add(out, format.substring(start, end + 1), width, pad, false, upper);
    }

    /** One conversion; false for a character glibc doesn't know. */
    private static boolean conversion(StringBuilder out, char c, Tm tm, int pad, int width, boolean upper,
                                      boolean changeCase) {
        boolean up = upper || changeCase;
        int year = tm.year() + 1900;
        switch (c) {
            case '%', 'n', 't' -> add(out, c == '%' ? "%" : c == 'n' ? "\n" : "\t", width, pad, false, false);
            case 'a' -> add(out, DateFormat.DAY_SHORT[tm.wday()], width, pad, false, up);
            case 'A' -> add(out, DateFormat.DAY_FULL[tm.wday()], width, pad, false, up);
            case 'b', 'h' -> add(out, DateFormat.MON_SHORT[tm.mon()], width, pad, false, up);
            case 'B' -> add(out, DateFormat.MON_FULL[tm.mon()], width, pad, false, up);
            case 'c' -> subformat(out, "%a %b %e %H:%M:%S %Y", tm, width, pad, upper);
            case 'C' -> number(out, 1, Math.floorDiv(year, 100), pad, width);
            case 'D', 'x' -> subformat(out, "%m/%d/%y", tm, width, pad, upper);
            case 'd' -> number(out, 2, tm.mday(), pad, width);
            case 'e' -> number(out, 2, tm.mday(), spacePad(pad), width);
            case 'F' -> subformat(out, "%Y-%m-%d", tm, width, pad, upper);
            case 'H' -> number(out, 2, tm.hour(), pad, width);
            case 'I' -> number(out, 2, hour12(tm), pad, width);
            case 'k' -> number(out, 2, tm.hour(), spacePad(pad), width);
            case 'l' -> number(out, 2, hour12(tm), spacePad(pad), width);
            case 'j' -> number(out, 3, tm.yday() + 1L, pad, width);
            case 'M' -> number(out, 2, tm.min(), pad, width);
            case 'm' -> number(out, 2, tm.mon() + 1L, pad, width);
            case 'p', 'P' -> add(out, tm.hour() > 11 ? "PM" : "AM", width, pad, c == 'P' || changeCase,
                    upper);
            case 'R' -> subformat(out, "%H:%M", tm, width, pad, upper);
            case 'r' -> subformat(out, "%I:%M:%S %p", tm, width, pad, upper);
            case 'S' -> number(out, 2, tm.sec(), pad, width);
            case 's' -> add(out, Long.toString(seconds(tm)), width, pad, false, false);
            case 'T', 'X' -> subformat(out, "%H:%M:%S", tm, width, pad, upper);
            case 'u' -> number(out, 1, (tm.wday() - 1 + 7) % 7 + 1, pad, width);
            case 'U' -> number(out, 2, (tm.yday() - tm.wday() + 7) / 7, pad, width);
            case 'W' -> number(out, 2, (tm.yday() - (tm.wday() - 1 + 7) % 7 + 7) / 7, pad, width);
            case 'V', 'g', 'G' -> isoWeek(out, c, tm, pad, width);
            case 'w' -> number(out, 1, tm.wday(), pad, width);
            case 'y' -> number(out, 2, (year % 100 + 100) % 100, pad, width);
            case 'Y' -> number(out, 1, year, pad, width);
            case 'z' -> {
                int diff = tm.gmtoff();
                add(out, diff < 0 ? "-" : "+", width, pad, false, false);
                diff = Math.abs(diff) / 60;
                number(out, 4, diff / 60 * 100 + diff % 60, pad, width);
            }
            case 'Z' -> add(out, tm.zone(), width, pad, changeCase, upper);
            default -> {
                return false;
            }
        }
        return true;
    }

    /** DO_NUMBER_SPACEPAD: the _ flag unless 0 or - was given. */
    private static int spacePad(int pad) {
        return pad != '0' && pad != '-' ? '_' : pad;
    }

    private static int hour12(Tm tm) {
        int h = tm.hour() % 12;
        return h == 0 ? 12 : h;
    }

    /** %s: mktime of the broken-down time in the process zone (UTC), a DST flag taking an hour off. */
    private static long seconds(Tm tm) {
        long days = Timelib.epochDays(tm.year() + 1900L, tm.mon() + 1, tm.mday());
        return days * 86400 + tm.hour() * 3600L + tm.min() * 60L + tm.sec() - (tm.isdst() > 0 ? 3600 : 0);
    }

    private static void isoWeek(StringBuilder out, char c, Tm tm, int pad, int width) {
        int year = tm.year() + 1900;
        int days = isoWeekDays(tm.yday(), tm.wday());
        if (days < 0) {
            year--;
            days = isoWeekDays(tm.yday() + 365 + (Timelib.isLeap(year) ? 1 : 0), tm.wday());
        } else {
            int d = isoWeekDays(tm.yday() - (365 + (Timelib.isLeap(year) ? 1 : 0)), tm.wday());
            if (d >= 0) {
                year++;
                days = d;
            }
        }
        switch (c) {
            case 'g' -> number(out, 2, (year % 100 + 100) % 100, pad, width);
            case 'G' -> number(out, 1, year, pad, width);
            default -> number(out, 2, days / 7 + 1, pad, width);
        }
    }

    /** A subformat (%c, %D, %F, %r, %R, %T, %x, %X): formatted alone, then padded and upper-cased as one. */
    private static void subformat(StringBuilder out, String format, Tm tm, int width, int pad, boolean upper) {
        StringBuilder inner = new StringBuilder();
        format(inner, format, tm);
        add(out, inner.toString(), width, pad, false, upper);
    }
}
