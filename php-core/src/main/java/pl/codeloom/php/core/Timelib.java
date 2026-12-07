package pl.codeloom.php.core;

/**
 * timelib's broken-down time (timelib_time, timelib_rel_time) and its calendar arithmetic, ported from PHP 8.5.13's
 * ext/date/lib: dow.c (day of week, ISO weeks), tm2unixtime.c (timelib_update_ts: relative parts, normalization, the
 * zone's offset), unixtime2tm.c (a timestamp to the wall clock of a zone). Fields keep timelib's names; TIMELIB_UNSET
 * marks a part a parse left unset.
 */
public final class Timelib {
    private Timelib() {
    }

    public static final long UNSET = -9999999;

    public static final int ZONETYPE_NONE = 0;
    public static final int ZONETYPE_OFFSET = 1;
    public static final int ZONETYPE_ABBR = 2;
    public static final int ZONETYPE_ID = 3;

    static final int SPECIAL_WEEKDAY = 1;
    static final int SPECIAL_DAY_OF_WEEK_IN_MONTH = 2;
    static final int SPECIAL_LAST_DAY_OF_WEEK_IN_MONTH = 3;
    static final int SPECIAL_FIRST_DAY_OF_MONTH = 1;
    static final int SPECIAL_LAST_DAY_OF_MONTH = 2;

    private static final long SECS_PER_DAY = 86400;
    private static final long DAYS_PER_ERA = 146097;
    private static final long YEARS_PER_ERA = 400;
    private static final long HINNANT_EPOCH_SHIFT = 719468;

    /** timelib_rel_time. */
    public static final class Rel {
        public long y, m, d, h, i, s, us;
        public int weekday;
        public int weekdayBehavior;
        public int firstLastDayOf;
        public int invert;
        public long days;
        public int specialType;
        public long specialAmount;
        public boolean haveWeekdayRelative;
        public boolean haveSpecialRelative;

        public void copyFrom(Rel o) {
            y = o.y;
            m = o.m;
            d = o.d;
            h = o.h;
            i = o.i;
            s = o.s;
            us = o.us;
            weekday = o.weekday;
            weekdayBehavior = o.weekdayBehavior;
            firstLastDayOf = o.firstLastDayOf;
            invert = o.invert;
            days = o.days;
            specialType = o.specialType;
            specialAmount = o.specialAmount;
            haveWeekdayRelative = o.haveWeekdayRelative;
            haveSpecialRelative = o.haveSpecialRelative;
        }

        public void clear() {
            y = m = d = h = i = s = us = 0;
            weekday = weekdayBehavior = firstLastDayOf = invert = 0;
            days = 0;
            specialType = 0;
            specialAmount = 0;
            haveWeekdayRelative = haveSpecialRelative = false;
        }
    }

    /** timelib_time. */
    public static final class Time {
        public long y, m, d, h, i, s, us;
        /** UTC offset in seconds. */
        public int z;
        public String tzAbbr;
        public DateZones.Tz tzInfo;
        public int dst;
        public final Rel relative = new Rel();
        public long sse;
        public int haveTime, haveDate, haveZone, haveRelative, haveWeeknrDay;
        public boolean sseUptodate, timUptodate, isLocaltime;
        public int zoneType;

        /** Every part back to a new Time's (zero, null, false). */
        void reset() {
            y = m = d = h = i = s = us = 0;
            z = 0;
            tzAbbr = null;
            tzInfo = null;
            dst = 0;
            relative.clear();
            sse = 0;
            haveTime = haveDate = haveZone = haveRelative = haveWeeknrDay = 0;
            sseUptodate = timUptodate = isLocaltime = false;
            zoneType = 0;
        }

        /** Resets every part to timelib_strtotime's unset initial state. */
        void resetUnset() {
            reset();
            y = m = d = h = i = s = us = UNSET;
            z = (int) UNSET;
            dst = (int) UNSET;
        }

        /** timelib_time_clone. */
        public Time copy() {
            Time t = new Time();
            t.y = y;
            t.m = m;
            t.d = d;
            t.h = h;
            t.i = i;
            t.s = s;
            t.us = us;
            t.z = z;
            t.tzAbbr = tzAbbr;
            t.tzInfo = tzInfo;
            t.dst = dst;
            t.relative.copyFrom(relative);
            t.sse = sse;
            t.haveTime = haveTime;
            t.haveDate = haveDate;
            t.haveZone = haveZone;
            t.haveRelative = haveRelative;
            t.haveWeeknrDay = haveWeeknrDay;
            t.sseUptodate = sseUptodate;
            t.timUptodate = timUptodate;
            t.isLocaltime = isLocaltime;
            t.zoneType = zoneType;
            return t;
        }

        /** The parts timelib_strtotime starts from: all unset. */
        static Time unset() {
            Time t = new Time();
            t.y = t.m = t.d = t.h = t.i = t.s = t.us = UNSET;
            t.z = (int) UNSET;
            t.dst = (int) UNSET;
            return t;
        }
    }

    // ------------------------------------------------------------------ dow.c

    public static boolean isLeap(long y) {
        return y % 4 == 0 && (y % 100 != 0 || y % 400 == 0);
    }

    private static final int[] M_TABLE_COMMON = {-1, 0, 3, 3, 6, 1, 4, 6, 2, 5, 0, 3, 5};
    private static final int[] M_TABLE_LEAP = {-1, 6, 2, 3, 6, 1, 4, 6, 2, 5, 0, 3, 5};
    private static final int[] D_TABLE_COMMON = {0, 0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334};
    private static final int[] D_TABLE_LEAP = {0, 0, 31, 60, 91, 121, 152, 182, 213, 244, 274, 305, 335};
    private static final int[] ML_TABLE_COMMON = {0, 31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
    private static final int[] ML_TABLE_LEAP = {0, 31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
    /** tm2unixtime.c's tables: index 0 is the December before. */
    private static final int[] DAYS_IN_MONTH_LEAP = {31, 31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
    private static final int[] DAYS_IN_MONTH = {31, 31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};

    private static long positiveMod(long x, long y) {
        long tmp = x % y;
        return tmp < 0 ? tmp + y : tmp;
    }

    private static long dayOfWeekEx(long y, long m, long d, boolean iso) {
        long c1 = 6 - positiveMod(positiveMod(y, 400) / 100, 4) * 2;
        long y1 = positiveMod(y, 100);
        long m1 = isLeap(y) ? M_TABLE_LEAP[(int) m] : M_TABLE_COMMON[(int) m];
        long dow = positiveMod(c1 + y1 + m1 + y1 / 4 + d, 7);
        return iso && dow == 0 ? 7 : dow;
    }

    /** timelib_day_of_week: 0 for Sunday. */
    public static long dayOfWeek(long y, long m, long d) {
        return dayOfWeekEx(y, m, d, false);
    }

    /** timelib_iso_day_of_week: 7 for Sunday. */
    public static long isoDayOfWeek(long y, long m, long d) {
        return dayOfWeekEx(y, m, d, true);
    }

    /** timelib_day_of_year: 0-based. */
    public static long dayOfYear(long y, long m, long d) {
        return (isLeap(y) ? D_TABLE_LEAP[(int) m] : D_TABLE_COMMON[(int) m]) + d - 1;
    }

    public static long daysInMonth(long y, long m) {
        return isLeap(y) ? ML_TABLE_LEAP[(int) m] : ML_TABLE_COMMON[(int) m];
    }

    /** timelib_isoweek_from_date: {ISO week, ISO year}. */
    public static long[] isoWeek(long y, long m, long d) {
        boolean yLeap = isLeap(y);
        boolean prevYLeap = isLeap(y - 1);
        long doy = dayOfYear(y, m, d) + 1;
        if (yLeap && m > 2) {
            doy++;
        }
        long jan1weekday = dayOfWeek(y, 1, 1);
        long weekday = dayOfWeek(y, m, d);
        if (weekday == 0) {
            weekday = 7;
        }
        if (jan1weekday == 0) {
            jan1weekday = 7;
        }
        long iw = 0;
        long iy;
        if (doy <= 8 - jan1weekday && jan1weekday > 4) {
            iy = y - 1;
            iw = jan1weekday == 5 || jan1weekday == 6 && prevYLeap ? 53 : 52;
        } else {
            iy = y;
        }
        if (iy == y) {
            long i = yLeap ? 366 : 365;
            if (i - (doy - (yLeap ? 1 : 0)) < 4 - weekday) {
                return new long[] {1, y + 1};
            }
        }
        if (iy == y) {
            long j = doy + (7 - weekday) + (jan1weekday - 1);
            iw = j / 7;
            if (jan1weekday > 4) {
                iw -= 1;
            }
        }
        return new long[] {iw, iy};
    }

    /** timelib_daynr_from_weeknr. */
    static long daynrFromWeeknr(long iy, long iw, long id) {
        long dow = dayOfWeek(iy, 1, 1);
        long day = 0 - (dow > 4 ? dow - 7 : dow);
        return day + (iw - 1) * 7 + id;
    }

    public static boolean validTime(long h, long i, long s) {
        return !(h < 0 || h > 23 || i < 0 || i > 59 || s < 0 || s > 59);
    }

    public static boolean validDate(long y, long m, long d) {
        return !(m < 1 || m > 12 || d < 1 || d > daysInMonth(y, m));
    }

    // ------------------------------------------------------------------ tm2unixtime.c

    /**
     * do_range_limit(start, end, adj, a, b): how many adj units move from a into b so that a ends in [start, end)
     * (a becomes a - adj * carry, b becomes b + carry). Two's complement wrapping gives php-src's results.
     */
    static long carry(long start, long end, long adj, long a) {
        long c = 0;
        if (a < start) {
            long k = (start - (a + 1)) / adj + 1;
            c -= k;
            a += adj * k;
        }
        if (a >= end) {
            c += a / adj;
        }
        return c;
    }

    private static void limitMonth(Time t) {
        long c = carry(1, 13, 12, t.m);
        t.m -= 12 * c;
        t.y += c;
    }

    private static boolean rangeLimitDays(Time t) {
        if (t.d >= DAYS_PER_ERA || t.d <= -DAYS_PER_ERA) {
            t.y += YEARS_PER_ERA * (t.d / DAYS_PER_ERA);
            t.d -= DAYS_PER_ERA * (t.d / DAYS_PER_ERA);
        }
        limitMonth(t);
        int[] current = isLeap(t.y) ? DAYS_IN_MONTH_LEAP : DAYS_IN_MONTH;
        boolean changed = false;
        while (t.d <= 0 && t.m > 0) {
            long previousMonth = t.m - 1;
            long previousYear = t.y;
            if (previousMonth < 1) {
                previousMonth += 12;
                previousYear = t.y - 1;
            }
            t.d += isLeap(previousYear) ? DAYS_IN_MONTH_LEAP[(int) previousMonth] : DAYS_IN_MONTH[(int) previousMonth];
            t.m--;
            changed = true;
        }
        while (t.d > 0 && t.m <= 12 && t.d > current[(int) t.m]) {
            t.d -= current[(int) t.m];
            t.m++;
            changed = true;
        }
        return changed;
    }

    /** timelib_do_normalize. */
    public static void normalize(Time t) {
        if (t.us != UNSET) {
            long c = carry(0, 1000000, 1000000, t.us);
            t.us -= 1000000 * c;
            t.s += c;
        }
        if (t.s != UNSET) {
            long c = carry(0, 60, 60, t.s);
            t.s -= 60 * c;
            t.i += c;
            c = carry(0, 60, 60, t.i);
            t.i -= 60 * c;
            t.h += c;
            c = carry(0, 24, 24, t.h);
            t.h -= 24 * c;
            t.d += c;
        }
        limitMonth(t);
        if (t.y == 1970 && t.m == 1) {
            long[] ymd = dateFromEpochDays(t.d - 1);
            t.y = ymd[0];
            t.m = ymd[1];
            t.d = ymd[2];
            return;
        }
        while (rangeLimitDays(t)) {
            // repeat until stable, as php-src does
        }
        limitMonth(t);
    }

    /** do_range_limit_days_relative. */
    private static void rangeLimitDaysRelative(long[] base, Rel rt) {
        long c = carry(1, 13, 12, base[1]);
        base[1] -= 12 * c;
        base[0] += c;
        long year = base[0];
        long month = base[1];
        if (rt.invert == 0) {
            while (rt.d < 0) {
                month--;
                if (month < 1) {
                    month += 12;
                    year--;
                }
                rt.d += isLeap(year) ? DAYS_IN_MONTH_LEAP[(int) month] : DAYS_IN_MONTH[(int) month];
                rt.m--;
            }
        } else {
            while (rt.d < 0) {
                rt.d += isLeap(year) ? DAYS_IN_MONTH_LEAP[(int) month] : DAYS_IN_MONTH[(int) month];
                rt.m--;
                month++;
                if (month > 12) {
                    month -= 12;
                    year++;
                }
            }
        }
    }

    /** timelib_do_rel_normalize: base is the {y, m} the days count from. */
    static void relNormalize(long[] base, Rel rt) {
        long c = carry(0, 1000000, 1000000, rt.us);
        rt.us -= 1000000 * c;
        rt.s += c;
        c = carry(0, 60, 60, rt.s);
        rt.s -= 60 * c;
        rt.i += c;
        c = carry(0, 60, 60, rt.i);
        rt.i -= 60 * c;
        rt.h += c;
        c = carry(0, 24, 24, rt.h);
        rt.h -= 24 * c;
        rt.d += c;
        c = carry(0, 12, 12, rt.m);
        rt.m -= 12 * c;
        rt.y += c;
        rangeLimitDaysRelative(base, rt);
        c = carry(0, 12, 12, rt.m);
        rt.m -= 12 * c;
        rt.y += c;
    }

    private static void adjustForWeekday(Time t) {
        long currentDow = dayOfWeek(t.y, t.m, t.d);
        Rel r = t.relative;
        if (r.weekdayBehavior == 2) {
            if (currentDow == 0 && r.weekday != 0) {
                r.weekday -= 7;
            }
            if (r.weekday == 0 && currentDow != 0) {
                r.weekday = 7;
            }
            t.d -= currentDow;
            t.d += r.weekday;
            return;
        }
        long difference = r.weekday - currentDow;
        if (r.d < 0 && difference < 0 || r.d >= 0 && difference <= -r.weekdayBehavior) {
            difference += 7;
        }
        if (r.weekday >= 0) {
            t.d += difference;
        } else {
            t.d -= 7 - (Math.abs(r.weekday) - currentDow);
        }
        r.haveWeekdayRelative = false;
    }

    private static void adjustRelative(Time t) {
        if (t.relative.haveWeekdayRelative) {
            adjustForWeekday(t);
        }
        normalize(t);
        if (t.haveRelative != 0) {
            t.us += t.relative.us;
            t.s += t.relative.s;
            t.i += t.relative.i;
            t.h += t.relative.h;
            t.d += t.relative.d;
            t.m += t.relative.m;
            t.y += t.relative.y;
        }
        switch (t.relative.firstLastDayOf) {
            case SPECIAL_FIRST_DAY_OF_MONTH -> t.d = 1;
            case SPECIAL_LAST_DAY_OF_MONTH -> {
                t.d = 0;
                t.m++;
            }
            default -> {
            }
        }
        normalize(t);
    }

    private static void adjustSpecialWeekday(Time t) {
        long count = t.relative.specialAmount;
        long dow = dayOfWeek(t.y, t.m, t.d);
        t.d += count / 5 * 7;
        long rem = count % 5;
        if (count > 0) {
            if (rem == 0) {
                if (dow == 0) {
                    t.d -= 2;
                } else if (dow == 6) {
                    t.d -= 1;
                }
            } else if (dow == 6) {
                t.d += 1;
            } else if (dow + rem > 5) {
                t.d += 2;
            }
        } else {
            if (rem == 0) {
                if (dow == 6) {
                    t.d += 2;
                } else if (dow == 0) {
                    t.d += 1;
                }
            } else if (dow == 0) {
                t.d -= 1;
            } else if (dow + rem < 1) {
                t.d -= 2;
            }
        }
        t.d += rem;
    }

    private static void adjustSpecial(Time t) {
        if (t.relative.haveSpecialRelative && t.relative.specialType == SPECIAL_WEEKDAY) {
            adjustSpecialWeekday(t);
        }
        normalize(t);
        t.relative.specialType = 0;
        t.relative.specialAmount = 0;
    }

    private static void adjustSpecialEarly(Time t) {
        Rel r = t.relative;
        if (r.haveSpecialRelative) {
            if (r.specialType == SPECIAL_DAY_OF_WEEK_IN_MONTH) {
                t.d = 1;
                t.m += r.m;
                r.m = 0;
            } else if (r.specialType == SPECIAL_LAST_DAY_OF_WEEK_IN_MONTH) {
                t.d = 1;
                t.m += r.m + 1;
                r.m = 0;
            }
        }
        switch (r.firstLastDayOf) {
            case SPECIAL_FIRST_DAY_OF_MONTH -> t.d = 1;
            case SPECIAL_LAST_DAY_OF_MONTH -> {
                t.d = 0;
                t.m++;
            }
            default -> {
            }
        }
        normalize(t);
    }

    private static void adjustTimezone(Time t, DateZones.Tz tzi) {
        switch (t.zoneType) {
            case ZONETYPE_OFFSET -> {
                t.isLocaltime = true;
                t.sse += -t.z;
                return;
            }
            case ZONETYPE_ABBR -> {
                t.isLocaltime = true;
                t.sse += -t.z - t.dst * 3600L;
                return;
            }
            case ZONETYPE_ID -> tzi = t.tzInfo;
            default -> {
            }
        }
        if (tzi == null) {
            return;
        }
        DateZones.Offset current = DateZones.info(tzi, t.sse);
        long currentOffset = current.offset();
        DateZones.Offset after = DateZones.info(tzi, t.sse - currentOffset);
        long afterOffset = after.offset();
        long afterTransition = after.transition();
        long actualOffset = afterOffset;
        long actualTransition = afterTransition;
        if (currentOffset == afterOffset && t.haveZone != 0) {
            if (currentOffset >= 0 && t.dst != 0 && !current.dst()) {
                DateZones.Offset earlier = DateZones.info(tzi, t.sse - currentOffset - 7200);
                if (earlier.offset() != afterOffset && t.sse - earlier.offset() < afterTransition) {
                    actualOffset = earlier.offset();
                    actualTransition = earlier.transition();
                }
            } else if (currentOffset <= 0 && current.dst() && t.dst == 0) {
                DateZones.Offset later = DateZones.info(tzi, t.sse - currentOffset + 7200);
                if (later.offset() != afterOffset && t.sse - later.offset() >= later.transition()) {
                    actualOffset = later.offset();
                    actualTransition = later.transition();
                }
            }
        }
        t.isLocaltime = true;
        boolean inTransition = actualTransition != Long.MIN_VALUE
                && t.sse - actualOffset >= actualTransition + (currentOffset - actualOffset)
                && t.sse - actualOffset < actualTransition;
        t.sse += currentOffset != actualOffset && !inTransition ? -actualOffset : -currentOffset;
        setTimezone(t, tzi);
    }

    /** timelib_epoch_days_from_time. */
    static long epochDays(long year, long m, long d) {
        long y = year - (m <= 2 ? 1 : 0);
        long era = (y >= 0 ? y : y - 399) / YEARS_PER_ERA;
        long yearOfEra = y - era * YEARS_PER_ERA;
        long dayOfYear = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        long dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear;
        return era * DAYS_PER_ERA + dayOfEra - HINNANT_EPOCH_SHIFT;
    }

    /** timelib_update_ts: the relative parts applied, the parts normalized, sse from the wall clock in the zone. */
    public static void updateTs(Time t, DateZones.Tz tzi) {
        adjustSpecialEarly(t);
        adjustRelative(t);
        adjustSpecial(t);
        long days = epochDays(t.y, t.m, t.d);
        t.sse = t.h * 3600 + t.i * 60 + t.s;
        t.sse += days * (SECS_PER_DAY / 2);
        t.sse += days * (SECS_PER_DAY / 2);
        adjustTimezone(t, tzi);
        t.sseUptodate = true;
        t.haveRelative = 0;
        t.relative.haveWeekdayRelative = false;
        t.relative.haveSpecialRelative = false;
        t.relative.firstLastDayOf = 0;
    }

    // ------------------------------------------------------------------ unixtime2tm.c

    /** timelib_date_from_epoch_days: {y, m, d}. */
    static long[] dateFromEpochDays(long epochDays) {
        long days = epochDays + HINNANT_EPOCH_SHIFT;
        long era = (days >= 0 ? days : days - DAYS_PER_ERA + 1) / DAYS_PER_ERA;
        long dayOfEra = days - era * DAYS_PER_ERA;
        long yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36524 - dayOfEra / 146096) / 365;
        long y = yearOfEra + era * YEARS_PER_ERA;
        long dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100);
        long monthPortion = (5 * dayOfYear + 2) / 153;
        long d = dayOfYear - (153 * monthPortion + 2) / 5 + 1;
        long m = monthPortion + (monthPortion < 10 ? 3 : -9);
        return new long[] {y + (m <= 2 ? 1 : 0), m, d};
    }

    /** timelib_unixtime2gmt. */
    public static void unixtime2gmt(Time tm, long ts) {
        long epochDays = ts / SECS_PER_DAY + (ts % SECS_PER_DAY < 0 ? -1 : 0);
        long days = epochDays + HINNANT_EPOCH_SHIFT;
        long era = (days >= 0 ? days : days - DAYS_PER_ERA + 1) / DAYS_PER_ERA;
        long dayOfEra = days - era * DAYS_PER_ERA;
        long yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36524 - dayOfEra / 146096) / 365;
        long y = yearOfEra + era * YEARS_PER_ERA;
        long dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100);
        long monthPortion = (5 * dayOfYear + 2) / 153;
        long d = dayOfYear - (153 * monthPortion + 2) / 5 + 1;
        long m = monthPortion + (monthPortion < 10 ? 3 : -9);
        tm.y = y + (m <= 2 ? 1 : 0);
        tm.m = m;
        tm.d = d;
        long remainder = ts % SECS_PER_DAY;
        if (remainder < 0) {
            remainder += SECS_PER_DAY;
        }
        long hours = remainder / 3600;
        tm.h = hours;
        tm.i = (remainder - hours * 3600) / 60;
        tm.s = remainder % 60;
        tm.z = 0;
        tm.dst = 0;
        tm.sse = ts;
        tm.sseUptodate = true;
        tm.timUptodate = true;
        tm.isLocaltime = false;
    }

    /** timelib_unixtime2local: the wall clock of the time's own zone. */
    public static void unixtime2local(Time tm, long ts) {
        switch (tm.zoneType) {
            case ZONETYPE_ABBR, ZONETYPE_OFFSET -> {
                int z = tm.z;
                int dst = tm.dst;
                unixtime2gmt(tm, ts + tm.z + tm.dst * 3600L);
                tm.sse = ts;
                tm.z = z;
                tm.dst = dst;
            }
            case ZONETYPE_ID -> {
                DateZones.Tz tz = tm.tzInfo;
                DateZones.Offset offset = DateZones.info(tz, ts);
                unixtime2gmt(tm, ts + offset.offset());
                tm.sse = ts;
                tm.dst = offset.dst() ? 1 : 0;
                tm.z = offset.offset();
                tm.tzInfo = tz;
                tm.tzAbbr = upper(offset.abbr());
            }
            default -> {
                tm.isLocaltime = false;
                tm.haveZone = 0;
                return;
            }
        }
        tm.isLocaltime = true;
        tm.haveZone = 1;
    }

    /** timelib_update_from_sse: the wall clock from sse in the time's zone, keeping z and dst. */
    public static void updateFromSse(Time tm) {
        long sse = tm.sse;
        int z = tm.z;
        int dst = tm.dst;
        switch (tm.zoneType) {
            case ZONETYPE_ABBR, ZONETYPE_OFFSET -> unixtime2gmt(tm, tm.sse + tm.z + tm.dst * 3600L);
            case ZONETYPE_ID -> unixtime2gmt(tm, tm.sse + DateZones.info(tm.tzInfo, tm.sse).offset());
            default -> unixtime2gmt(tm, tm.sse);
        }
        tm.sse = sse;
        tm.isLocaltime = true;
        tm.haveZone = 1;
        tm.z = z;
        tm.dst = dst;
    }

    /** timelib_set_timezone_from_offset. */
    public static void setTimezoneFromOffset(Time t, long utcOffset) {
        t.tzAbbr = null;
        t.z = (int) utcOffset;
        t.haveZone = 1;
        t.zoneType = ZONETYPE_OFFSET;
        t.dst = 0;
        t.tzInfo = null;
    }

    /** timelib_set_timezone: an identifier zone, its offset, DST flag and abbreviation at sse. */
    public static void setTimezone(Time t, DateZones.Tz tz) {
        DateZones.Offset offset = DateZones.info(tz, t.sse);
        t.z = offset.offset();
        t.dst = offset.dst() ? 1 : 0;
        t.tzInfo = tz;
        t.tzAbbr = offset.abbr();
        t.haveZone = 1;
        t.zoneType = ZONETYPE_ID;
    }

    /** timelib_get_current_offset. */
    public static long currentOffset(Time t) {
        return switch (t.zoneType) {
            case ZONETYPE_ABBR, ZONETYPE_OFFSET -> t.z + t.dst * 3600L;
            case ZONETYPE_ID -> DateZones.info(t.tzInfo, t.sse).offset();
            default -> 0;
        };
    }

    // ------------------------------------------------------------------ interval.c

    /** timelib_same_timezone. */
    private static boolean sameTimezone(Time one, Time two) {
        if (one.zoneType != two.zoneType) {
            return false;
        }
        if (one.zoneType == ZONETYPE_ABBR || one.zoneType == ZONETYPE_OFFSET) {
            return one.z + one.dst * 3600L == two.z + two.dst * 3600L;
        }
        return one.zoneType == ZONETYPE_ID && one.tzInfo.name().equals(two.tzInfo.name());
    }

    /** timelib_diff_days: whole days between two times (wall days in one zone, else 86400-second ones). */
    private static long diffDays(Time one, Time two) {
        if (sameTimezone(one, two)) {
            boolean oneFirst = one.sse < two.sse || one.sse == two.sse && one.us < two.us;
            Time earliest = oneFirst ? one : two;
            Time latest = oneFirst ? two : one;
            long days = Math.abs(epochDays(one.y, one.m, one.d) - epochDays(two.y, two.m, two.d));
            if (decimalHour(latest) < decimalHour(earliest) && days > 0) {
                days--;
            }
            return (int) days;
        }
        return (int) Math.abs(Math.floor((double) (one.sse - two.sse)) / 86400);
    }

    /** timelib_hmsf_to_decimal_hour. */
    private static double decimalHour(Time t) {
        if (t.h >= 0) {
            return t.h + (double) t.i / 60 + (double) t.s / 3600 + (double) t.us / 3600000000L;
        }
        return t.h - (double) t.i / 60 - (double) t.s / 3600 - (double) t.us / 3600000000L;
    }

    /** sort_old_to_new: the earlier first (by wall clock in one identifier zone, else by sse); a swap inverts. */
    private static Time[] sortOldToNew(Time one, Time two, Rel rt) {
        boolean swap;
        if (one.zoneType == ZONETYPE_ID && two.zoneType == ZONETYPE_ID
                && one.tzInfo.name().equals(two.tzInfo.name())) {
            long[] a = {one.y, one.m, one.d, one.h, one.i, one.s, one.us};
            long[] b = {two.y, two.m, two.d, two.h, two.i, two.s, two.us};
            swap = java.util.Arrays.compare(a, b) > 0;
        } else {
            swap = one.sse > two.sse || one.sse == two.sse && one.us > two.us;
        }
        if (swap) {
            rt.invert = 1;
            return new Time[] {two, one};
        }
        return new Time[] {one, two};
    }

    /** timelib_diff: the parts from one time to another (y m d h i s us, invert, days). */
    public static Rel diff(Time first, Time second) {
        Rel rt = new Rel();
        if (first.zoneType == ZONETYPE_ID && second.zoneType == ZONETYPE_ID
                && first.tzInfo.name().equals(second.tzInfo.name())) {
            return diffWithTzid(first, second, rt);
        }
        Time[] sorted = sortOldToNew(first, second, rt);
        Time one = sorted[0];
        Time two = sorted[1];
        rt.y = two.y - one.y;
        rt.m = two.m - one.m;
        rt.d = two.d - one.d;
        rt.h = two.h - one.h;
        if (one.zoneType != ZONETYPE_ID) {
            rt.h = rt.h + one.dst;
        }
        if (two.zoneType != ZONETYPE_ID) {
            rt.h = rt.h - two.dst;
        }
        rt.i = two.i - one.i;
        rt.s = two.s - one.s - two.z + one.z;
        rt.us = two.us - one.us;
        rt.days = diffDays(one, two);
        Time base = rt.invert != 0 ? one : two;
        relNormalize(new long[] {base.y, base.m}, rt);
        return rt;
    }

    private static Rel diffWithTzid(Time first, Time second, Rel rt) {
        Time[] sorted = sortOldToNew(first, second, rt);
        Time one = sorted[0];
        Time two = sorted[1];
        long dstCorr = two.z - one.z;
        long dstHCorr = dstCorr / 3600;
        long dstMCorr = dstCorr % 3600 / 60;
        rt.y = two.y - one.y;
        rt.m = two.m - one.m;
        rt.d = two.d - one.d;
        rt.h = two.h - one.h;
        rt.i = two.i - one.i;
        rt.s = two.s - one.s;
        rt.us = two.us - one.us;
        rt.days = diffDays(one, two);
        if (two.sse < one.sse) {
            long flipped = Math.abs(rt.i * 60 + rt.s - dstCorr);
            rt.h = flipped / 3600;
            rt.i = (flipped - rt.h * 3600) / 60;
            rt.s = flipped % 60;
            rt.invert = 1 - rt.invert;
        }
        Time base = rt.invert != 0 ? one : two;
        relNormalize(new long[] {base.y, base.m}, rt);
        if (one.dst == 1 && two.dst == 0) {
            if (two.tzInfo != null && two.sse - one.sse + dstCorr < SECS_PER_DAY) {
                rt.h -= dstHCorr;
                rt.i -= dstMCorr;
            }
        } else if (one.dst == 0 && two.dst == 1) {
            if (two.tzInfo != null) {
                long transition = DateZones.info(two.tzInfo, two.sse).transition();
                if (!(one.sse + SECS_PER_DAY > transition && one.sse + SECS_PER_DAY <= transition + dstCorr)
                        && two.sse >= transition
                        && (two.sse - one.sse + dstCorr) % SECS_PER_DAY > two.sse - transition) {
                    rt.h -= dstHCorr;
                    rt.i -= dstMCorr;
                }
            }
        } else if (two.sse - one.sse >= SECS_PER_DAY && two.tzInfo != null) {
            DateZones.Offset trans = DateZones.info(two.tzInfo, two.sse - two.z);
            long transition = trans.transition();
            long corr = one.z - trans.offset();
            if (two.sse >= transition - corr && two.sse < transition) {
                rt.d--;
                rt.h = 24;
            }
        }
        return rt;
    }

    /**
     * timelib_add (sign 1) and timelib_sub (sign -1): the interval as relative parts on the wall clock (an add of
     * weekday or special relatives takes them whole).
     */
    public static Time addCivil(Time old, Rel interval, int sign) {
        Time t = old.copy();
        if (sign > 0 && (interval.haveWeekdayRelative || interval.haveSpecialRelative)) {
            t.relative.copyFrom(interval);
        } else {
            int bias = interval.invert != 0 ? -1 : 1;
            t.relative.clear();
            t.relative.y = sign * interval.y * bias;
            t.relative.m = sign * interval.m * bias;
            t.relative.d = sign * interval.d * bias;
            t.relative.h = sign * interval.h * bias;
            t.relative.i = sign * interval.i * bias;
            t.relative.s = sign * interval.s * bias;
            t.relative.us = sign * interval.us * bias;
        }
        t.haveRelative = 1;
        t.sseUptodate = false;
        updateTs(t, null);
        updateFromSse(t);
        t.haveRelative = 0;
        return t;
    }

    /**
     * timelib_add_wall (sign 1) and timelib_sub_wall (sign -1): the interval's years, months and days on the wall
     * clock, its hours, minutes and seconds (and microseconds) on the elapsed time.
     */
    public static Time addWall(Time old, Rel interval, int sign) {
        Time t = old.copy();
        t.haveRelative = 1;
        t.sseUptodate = false;
        if (interval.haveWeekdayRelative || interval.haveSpecialRelative) {
            t.relative.copyFrom(interval);
            updateTs(t, null);
            updateFromSse(t);
        } else {
            int bias = interval.invert != 0 ? -1 : 1;
            t.relative.clear();
            t.relative.y = sign * interval.y * bias;
            t.relative.m = sign * interval.m * bias;
            t.relative.d = sign * interval.d * bias;
            if (t.relative.y != 0 || t.relative.m != 0 || t.relative.d != 0) {
                updateTs(t, null);
            }
            if (interval.us == 0) {
                t.sse += sign * bias * (interval.h * 3600 + interval.i * 60 + interval.s);
                updateFromSse(t);
            } else {
                // interval.c's do_range_limit on a copy: whole seconds out of the microseconds
                long carry = carry(0, 1000000, 1000000, interval.us);
                long us = interval.us - 1000000 * carry;
                t.sse += sign * bias * (interval.h * 3600 + interval.i * 60 + interval.s + carry);
                updateFromSse(t);
                t.us += sign * us * bias;
                normalize(t);
                updateTs(t, null);
            }
            normalize(t);
        }
        if (t.zoneType == ZONETYPE_ID) {
            setTimezone(t, t.tzInfo);
        }
        t.haveRelative = 0;
        return t;
    }

    /** timelib_time_tz_abbr_update's toupper. */
    static String upper(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z') {
                char[] chars = s.toCharArray();
                for (int j = i; j < chars.length; j++) {
                    if (chars[j] >= 'a' && chars[j] <= 'z') {
                        chars[j] -= 32;
                    }
                }
                return new String(chars);
            }
        }
        return s;
    }
}
