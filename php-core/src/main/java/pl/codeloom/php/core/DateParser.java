package pl.codeloom.php.core;

import java.util.ArrayList;
import java.util.List;

/**
 * timelib's parse_date.re, ported from PHP 8.5.13: timelib_strtotime (strtotime(), date_parse(), DateTime's
 * constructor and modify()) over re2c's own rules and definitions ({@link DateRegex} matches them as re2c does),
 * each rule's action as timelib writes it, and timelib_parse_from_format (date_parse_from_format(),
 * DateTime::createFromFormat()). The result is a {@link Timelib.Time} with the parts the string set and the errors
 * and warnings timelib reports, at the positions it reports them.
 */
final class DateParser {
    /** timelib_error_message. */
    record Message(int code, int position, int character, String message) {
    }

    /** timelib_error_container. */
    static final class Errors {
        static final Errors EMPTY = new Errors(List.of(), List.of());
        final List<Message> warnings;
        final List<Message> errors;

        Errors() {
            this(new ArrayList<>(2), new ArrayList<>(2));
        }

        private Errors(List<Message> warnings, List<Message> errors) {
            this.warnings = warnings;
            this.errors = errors;
        }
    }

    /** Shared immutable empty errors singleton: valid parses allocate neither Errors nor ArrayLists. */
    static final Errors NO_ERRORS = Errors.EMPTY;

    static final int ERR_DOUBLE_TZ = 0x201, ERR_TZID_NOT_FOUND = 0x202, ERR_DOUBLE_TIME = 0x203,
            ERR_DOUBLE_DATE = 0x204, ERR_UNEXPECTED_CHARACTER = 0x205, ERR_EMPTY_STRING = 0x206,
            ERR_UNEXPECTED_DATA = 0x207, ERR_NUMBER_OUT_OF_RANGE = 0x226;
    static final int WARN_DOUBLE_TZ = 0x101, WARN_INVALID_TIME = 0x102, WARN_INVALID_DATE = 0x103,
            WARN_TRAILING_DATA = 0x11a;

    private static final int MAX_ABBR_LEN = 6;
    private static final int TIME_PART_DONT_KEEP = 0, TIME_PART_KEEP = 1;
    private static final int UNIT_MICROSEC = 9, UNIT_SECOND = 1, UNIT_MINUTE = 2, UNIT_HOUR = 3, UNIT_DAY = 4,
            UNIT_MONTH = 5, UNIT_YEAR = 6, UNIT_WEEKDAY = 7, UNIT_SPECIAL = 8;

    /** The scanner, built on first use. */
    static final class Grammar {
        static final DateRegex SCANNER = build();

        private static DateRegex build() {
            DateRegex.Builder b = new DateRegex.Builder().define(DateGrammar.DEFINITIONS);
            for (String rule : DateGrammar.RULES) {
                b.rule(rule);
            }
            return b.build();
        }
    }

    /** timelib_relunit_lookup: name, unit, multiplier. */
    private record Relunit(String name, int unit, int multiplier) {
    }

    private static final class Tables {
        static final Relunit[] RELUNITS = relunits();

        private static Relunit[] relunits() {
            String[] entries = DateGrammar.RELUNITS.split(",");
            Relunit[] units = new Relunit[entries.length];
            for (int i = 0; i < entries.length; i++) {
                String[] f = entries[i].trim().split(" ");
                units[i] = new Relunit(f[0].replace("u00b5", "Âµ"), Integer.parseInt(f[1]),
                        Integer.parseInt(f[2]));
            }
            return units;
        }
    }

    // ------------------------------------------------------------------ the scanner's state

    /** The trimmed string followed by NULs (re2c's YYMAXFILL padding, one is all a rule can read). */
    private final byte[] str;
    private final int len;
    private final DateCore.State state;
    final Timelib.Time time;
    Errors errors = NO_ERRORS;
    /** The current token's start and end (s->tok, s->cur); a token reads as a NUL-terminated string. */
    private int tok;
    private int cur;
    /** The action's read position in the token (ptr). */
    private int ptr;
    /** Digit count scanned by the most recent {@link #getNrEx} call (avoids int[1] allocation). */
    private int scannedLen;
    private boolean tzNotFound;
    private int behavior;

    private DateParser(byte[] str, int len, DateCore.State state, Timelib.Time time) {
        this.str = str;
        this.len = len;
        this.state = state;
        this.time = time;
    }

    private Errors mutableErrors() {
        if (errors == NO_ERRORS) {
            errors = new Errors();
        }
        return errors;
    }

    private int at(int p) {
        return p >= 0 && p < cur ? str[p] & 0xff : 0;
    }

    private int ch() {
        return at(ptr);
    }

    private void addWarning(int code, String message) {
        mutableErrors().warnings.add(new Message(code, tok, at(tok), message));
    }

    private void addError(int code, String message) {
        mutableErrors().errors.add(new Message(code, tok, tok < str.length ? str[tok] & 0xff : 0, message));
    }

    private static boolean isSpace(int c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0b || c == '\f' || c == '\r';
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isAlpha(int c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }

    /** The token's text from p to its end (or an embedded NUL), Latin-1. */
    private String word(int from, int to) {
        StringBuilder out = new StringBuilder(to - from);
        for (int p = from; p < to; p++) {
            out.append((char) at(p));
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ timelib_strtotime

    /** timelib_strtotime: the parts a string sets, its errors and warnings in the result's parser. */
    static DateParser strtotime(byte[] input, DateCore.State state) {
        return strtotime(input, state, Timelib.Time.unset());
    }

    static DateParser strtotime(byte[] input, DateCore.State state, Timelib.Time time) {
        int s = 0;
        int e = input.length - 1;
        if (input.length > 0) {
            while (s <= e && isSpace(input[s] & 0xff)) {
                s++;
            }
            while (e > s && isSpace(input[e] & 0xff)) {
                e--;
            }
        }
        if (e - s < 0) {
            time.isLocaltime = false;
            time.zoneType = 0;
            DateParser p = new DateParser(new byte[2], 0, state, time);
            p.mutableErrors().errors.add(new Message(ERR_EMPTY_STRING, 0, 0, "Empty string"));
            return p;
        }
        int length = e + 1 - s;
        byte[] str = new byte[length + 2];
        System.arraycopy(input, s, str, 0, length);
        time.relative.days = Timelib.UNSET;
        DateParser p = new DateParser(str, length, state, time);
        p.scan();
        p.tok = length + 1;
        p.cur = str.length;
        if (time.haveTime != 0 && !Timelib.validTime(time.h, time.i, time.s)) {
            p.addWarning(WARN_INVALID_TIME, "The parsed time was invalid");
        }
        if (time.haveDate != 0 && !Timelib.validDate(time.y, time.m, time.d)) {
            p.addWarning(WARN_INVALID_DATE, "The parsed date was invalid");
        }
        return p;
    }

    private void scan() {
        DateRegex scanner = Grammar.SCANNER;
        int position = 0;
        // past the string's terminating NUL re2c's YYFILL ends the scan; that NUL's own rule does nothing
        while (position < len) {
            long match = scanner.match(str, position, len + 1);
            int rule = (int) (match >> 32);
            int length = (int) match;
            tok = position;
            cur = position + length;
            ptr = tok;
            if (rule < 21) {
                actionEarly(rule);
            } else {
                actionLate(rule);
            }
            position = cur;
        }
    }

    // ------------------------------------------------------------------ the action macros

    private boolean haveTime() {
        if (time.haveTime != 0) {
            addError(ERR_DOUBLE_TIME, "Double time specification");
            return false;
        }
        time.haveTime = 1;
        time.h = time.i = time.s = time.us = 0;
        return true;
    }

    private void unhaveTime() {
        time.haveTime = 0;
        time.h = time.i = time.s = time.us = 0;
    }

    private boolean haveDate() {
        if (time.haveDate != 0) {
            addError(ERR_DOUBLE_DATE, "Double date specification");
            return false;
        }
        time.haveDate = 1;
        return true;
    }

    private void unhaveDate() {
        time.haveDate = 0;
        time.d = time.m = time.y = 0;
    }

    private void haveRelative() {
        time.haveRelative = 1;
    }

    private void haveWeekdayRelative() {
        time.haveRelative = 1;
        time.relative.haveWeekdayRelative = true;
    }

    private void haveSpecialRelative() {
        time.haveRelative = 1;
        time.relative.haveSpecialRelative = true;
    }

    private boolean haveTz() {
        if (time.haveZone != 0) {
            if (time.haveZone > 1) {
                addError(ERR_DOUBLE_TZ, "Double timezone specification");
            } else {
                addWarning(WARN_DOUBLE_TZ, "Double timezone specification");
            }
            time.haveZone++;
            return false;
        }
        time.haveZone++;
        return true;
    }

    /** TIMELIB_PROCESS_YEAR: a year of fewer than four digits under 100 is 19xx from 70, else 20xx. */
    private static long processYear(long x, int length) {
        if (x == Timelib.UNSET || length >= 4) {
            return x;
        }
        if (x < 100) {
            return x < 70 ? x + 2000 : x + 1900;
        }
        return x;
    }

    private void parseZoneChecked() {
        time.z = (int) parseZone(time);
        if (tzNotFound) {
            addError(ERR_TZID_NOT_FOUND, "The timezone could not be found in the database");
        }
    }

    // ------------------------------------------------------------------ the rules' actions

    private void actionEarly(int rule) {
        Timelib.Rel rel = time.relative;
        switch (rule) {
            case 0 -> { // yesterday
                haveRelative();
                unhaveTime();
                rel.d = -1;
            }
            case 1 -> { // now
            }
            case 2 -> { // noon
                unhaveTime();
                haveTime();
                time.h = 12;
            }
            case 3 -> unhaveTime(); // midnight | today
            case 4 -> { // tomorrow
                haveRelative();
                unhaveTime();
                rel.d = 1;
            }
            case 5, 6 -> timestamp(rule == 6);
            case 7 -> { // firstdayof | lastdayof
                haveRelative();
                rel.firstLastDayOf = ch() == 'l' || ch() == 'L' ? Timelib.SPECIAL_LAST_DAY_OF_MONTH
                        : Timelib.SPECIAL_FIRST_DAY_OF_MONTH;
            }
            case 8 -> backOf();
            case 9 -> weekdayOf();
            case 10 -> { // timetiny12 | timeshort12 | timelong12
                if (!haveTime()) {
                    return;
                }
                time.h = getNr(2);
                if (ch() == ':' || ch() == '.') {
                    time.i = getNr(2);
                    if (ch() == ':' || ch() == '.') {
                        time.s = getNr(2);
                    }
                }
                eatSpaces();
                time.h += meridian(time.h);
            }
            case 11 -> { // mssqltime
                if (!haveTime()) {
                    return;
                }
                time.h = getNr(2);
                time.i = getNr(2);
                if (ch() == ':' || ch() == '.') {
                    time.s = getNr(2);
                    if (ch() == ':' || ch() == '.') {
                        time.us = getFracNr();
                    }
                }
                eatSpaces();
                time.h += meridian(time.h);
            }
            case 12 -> time24();
            case 13 -> gnuNoColon();
            case 14 -> { // iso8601nocolon
                if (!haveTime()) {
                    return;
                }
                time.h = getNr(2);
                time.i = getNr(2);
                time.s = getNr(2);
                if (ch() != 0) {
                    parseZoneChecked();
                }
            }
            case 15 -> { // americanshort | american
                if (!haveDate()) {
                    return;
                }
                time.m = getNr(2);
                time.d = getNr(2);
                if (ch() == '/') {
                    long y = getNrEx(4);
                    time.y = processYear(y, scannedLen);
                }
            }
            case 16 -> { // iso8601date4 | iso8601dateslash | dateslash
                if (!haveDate()) {
                    return;
                }
                time.y = getSignedNr(4);
                time.m = getNr(2);
                time.d = getNr(2);
            }
            case 17, 20 -> { // iso8601date2, gnudateshort
                if (!haveDate()) {
                    return;
                }
                long y = getNrEx(4);
                int yLen = scannedLen;
                time.m = getNr(2);
                time.d = getNr(2);
                time.y = processYear(y, yLen);
            }
            case 18 -> { // iso8601datex
                if (!haveDate()) {
                    return;
                }
                time.y = getSignedNr(19);
                time.m = getNr(2);
                time.d = getNr(2);
            }
            case 19 -> { // gnudateshorter
                if (!haveDate()) {
                    return;
                }
                long y = getNrEx(4);
                int yLen = scannedLen;
                time.m = getNr(2);
                time.d = 1;
                time.y = processYear(y, yLen);
            }
            default -> throw new IllegalStateException("rule " + rule);
        }
    }

    private void actionLate(int rule) {
        switch (rule) {
            case 21 -> { // datefull
                if (!haveDate()) {
                    return;
                }
                time.d = getNr(2);
                skipDaySuffix();
                time.m = getMonth();
                long y = getNrEx(4);
                time.y = processYear(y, scannedLen);
            }
            case 22 -> { // pointeddate4
                if (!haveDate()) {
                    return;
                }
                time.d = getNr(2);
                time.m = getNr(2);
                time.y = getNr(4);
            }
            case 23 -> { // pointeddate2
                if (!haveDate()) {
                    return;
                }
                time.d = getNr(2);
                time.m = getNr(2);
                long y = getNrEx(2);
                time.y = processYear(y, scannedLen);
            }
            case 24 -> { // datenoday
                if (!haveDate()) {
                    return;
                }
                time.m = getMonth();
                long y = getNrEx(4);
                int yLen = scannedLen;
                time.d = 1;
                time.y = processYear(y, yLen);
            }
            case 25 -> { // datenodayrev
                if (!haveDate()) {
                    return;
                }
                long y = getNrEx(4);
                int yLen = scannedLen;
                time.m = getMonth();
                time.d = 1;
                time.y = processYear(y, yLen);
            }
            case 26, 33 -> { // datetextual | datenoyear, pgtextshort
                if (!haveDate()) {
                    return;
                }
                time.m = getMonth();
                time.d = getNr(2);
                long y = getNrEx(4);
                time.y = processYear(y, scannedLen);
            }
            case 27 -> { // datenoyearrev
                if (!haveDate()) {
                    return;
                }
                time.d = getNr(2);
                skipDaySuffix();
                time.m = getMonth();
            }
            case 28 -> { // datenocolon
                if (!haveDate()) {
                    return;
                }
                time.y = getNr(4);
                time.m = getNr(2);
                time.d = getNr(2);
            }
            case 29 -> xmlrpc();
            case 30 -> { // pgydotd
                if (!haveDate()) {
                    return;
                }
                long y = getNrEx(4);
                int yLen = scannedLen;
                time.d = getNr(3);
                time.m = 1;
                time.y = processYear(y, yLen);
            }
            case 31, 32 -> { // isoweekday, isoweek
                if (!haveDate()) {
                    return;
                }
                haveRelative();
                time.y = getNr(4);
                long w = getNr(2);
                long d = rule == 31 ? getNr(1) : 1;
                time.m = 1;
                time.d = 1;
                time.relative.d = Timelib.daynrFromWeeknr(time.y, w, d);
            }
            case 34 -> { // pgtextreverse
                if (!haveDate()) {
                    return;
                }
                long y = getNrEx(4);
                int yLen = scannedLen;
                time.m = getMonth();
                time.d = getNr(2);
                time.y = processYear(y, yLen);
            }
            case 35 -> clf();
            case 36 -> time.y = getNr(4); // year4
            case 37 -> ago();
            case 38 -> { // daytext
                haveRelative();
                haveWeekdayRelative();
                unhaveTime();
                Relunit relunit = lookupRelunit();
                time.relative.weekday = relunit.multiplier();
                if (time.relative.weekdayBehavior != 2) {
                    time.relative.weekdayBehavior = 1;
                }
            }
            case 39, 40 -> relativeText(rule == 39);
            case 41 -> { // monthfull | monthabbr
                if (!haveDate()) {
                    return;
                }
                time.m = lookupMonth();
            }
            case 42 -> { // tzcorrection | tz
                if (!haveTz()) {
                    return;
                }
                eatSpaces();
                parseZoneChecked();
            }
            case 43, 44 -> dateShortWithTime(rule == 43);
            case 45 -> { // relative
                haveRelative();
                while (ch() != 0) {
                    long amount = getSignedNr(24);
                    eatSpaces();
                    setRelative(amount, 1, TIME_PART_KEEP);
                }
            }
            case 46, 47, 48 -> { // [.,], space, "\000" | "\n"
            }
            default -> addError(ERR_UNEXPECTED_CHARACTER, "Unexpected character");
        }
    }

    private void timestamp(boolean withFraction) {
        haveRelative();
        unhaveDate();
        unhaveTime();
        if (!haveTz()) {
            return;
        }
        long us = 0;
        boolean negative = at(ptr + 1) == '-';
        long i = getSignedNr(24);
        if (withFraction) {
            int before = ptr;
            us = getSignedNr(6);
            us = (long) (us * Math.pow(10, 7 - (ptr - before)));
            if (negative) {
                us *= -1;
            }
        }
        time.y = 1970;
        time.m = 1;
        time.d = 1;
        time.h = time.i = time.s = 0;
        time.us = 0;
        time.relative.s += i;
        if (withFraction) {
            time.relative.us = us;
        }
        time.isLocaltime = true;
        time.zoneType = Timelib.ZONETYPE_OFFSET;
        time.z = 0;
        time.dst = 0;
    }

    private void backOf() {
        unhaveTime();
        haveTime();
        if (ch() == 'b') {
            time.h = getNr(2);
            time.i = 15;
        } else {
            time.h = getNr(2) - 1;
            time.i = 45;
        }
        if (ch() != 0) {
            eatSpaces();
            time.h += meridian(time.h);
        }
    }

    private void weekdayOf() {
        behavior = 0;
        haveRelative();
        haveSpecialRelative();
        long i = getRelativeText();
        eatSpaces();
        if (i > 0) {
            time.relative.specialType = Timelib.SPECIAL_DAY_OF_WEEK_IN_MONTH;
            setRelative(i, 1, TIME_PART_DONT_KEEP);
        } else {
            time.relative.specialType = Timelib.SPECIAL_LAST_DAY_OF_WEEK_IN_MONTH;
            setRelative(i, behavior, TIME_PART_DONT_KEEP);
        }
    }

    private void time24() {
        if (!haveTime()) {
            return;
        }
        time.h = getNr(2);
        if (ch() == ':' || ch() == '.') {
            time.i = getNr(2);
            if (ch() == ':' || ch() == '.') {
                time.s = getNr(2);
                if (ch() == '.') {
                    time.us = getFracNr();
                }
            }
        }
        if (ch() != 0) {
            parseZoneChecked();
        }
    }

    private void gnuNoColon() {
        switch (time.haveTime) {
            case 0 -> {
                time.h = getNr(2);
                time.i = getNr(2);
                time.s = 0;
            }
            case 1 -> time.y = getNr(4);
            default -> {
                addError(ERR_DOUBLE_TIME, "Double time specification");
                return;
            }
        }
        time.haveTime++;
    }

    private void xmlrpc() {
        if (!haveTime() || !haveDate()) {
            return;
        }
        time.y = getNr(4);
        time.m = getNr(2);
        time.d = getNr(2);
        time.h = getNr(2);
        time.i = getNr(2);
        time.s = getNr(2);
        if (ch() == '.') {
            time.us = getFracNr();
            if (ch() != 0) {
                parseZoneChecked();
            }
        }
    }

    private void clf() {
        if (!haveTime() || !haveDate()) {
            return;
        }
        time.d = getNr(2);
        time.m = getMonth();
        time.y = getNr(4);
        time.h = getNr(2);
        time.i = getNr(2);
        time.s = getNr(2);
        eatSpaces();
        parseZoneChecked();
    }

    private void ago() {
        Timelib.Rel rel = time.relative;
        rel.y = 0 - rel.y;
        rel.m = 0 - rel.m;
        rel.d = 0 - rel.d;
        rel.h = 0 - rel.h;
        rel.i = 0 - rel.i;
        rel.s = 0 - rel.s;
        rel.weekday = 0 - rel.weekday;
        if (rel.weekday == 0) {
            rel.weekday = -7;
        }
        if (rel.haveSpecialRelative && rel.specialType == Timelib.SPECIAL_WEEKDAY) {
            rel.specialAmount = 0 - rel.specialAmount;
        }
    }

    /** relativetextweek (week: true) and relativetext. */
    private void relativeText(boolean week) {
        behavior = 0;
        haveRelative();
        while (ch() != 0) {
            long i = getRelativeText();
            eatSpaces();
            setRelative(i, behavior, TIME_PART_DONT_KEEP);
            if (week) {
                time.relative.weekdayBehavior = 2;
                if (!time.relative.haveWeekdayRelative) {
                    haveWeekdayRelative();
                    time.relative.weekday = 1;
                }
            }
        }
    }

    /** dateshortwithtimeshort12 | dateshortwithtimelong12 (twelve) and the 24-hour forms with their zone. */
    private void dateShortWithTime(boolean twelve) {
        if (!haveDate()) {
            return;
        }
        time.m = getMonth();
        time.d = getNr(2);
        if (!haveTime()) {
            return;
        }
        time.h = getNr(2);
        time.i = getNr(2);
        if (ch() == ':' || twelve && ch() == '.') {
            time.s = getNr(2);
            if (ch() == '.') {
                time.us = getFracNr();
            }
        }
        if (twelve) {
            time.h += meridian(time.h);
        } else if (ch() != 0) {
            parseZoneChecked();
        }
    }

    // ------------------------------------------------------------------ timelib's readers over the token

    /** timelib_meridian: the hours a meridian adds (-12 for 12am, 12 for 1pm...), past it and its dots. */
    private long meridian(long h) {
        long retval = 0;
        while ("AaPp".indexOf(ch()) < 0 && ch() != 0) {
            ptr++;
        }
        if (ch() == 'a' || ch() == 'A') {
            if (h == 12) {
                retval = -12;
            }
        } else if (h != 12) {
            retval = 12;
        }
        ptr++;
        if (ch() == '.') {
            ptr++;
        }
        if (ch() == 'M' || ch() == 'm') {
            ptr++;
        }
        if (ch() == '.') {
            ptr++;
        }
        return retval;
    }

    /** timelib_get_nr_ex: the next number of up to maxLength digits (UNSET at the end), digit count in {@link #scannedLen}. */
    private long getNrEx(int maxLength) {
        while (!isDigit(ch())) {
            if (ch() == 0) {
                scannedLen = 0;
                return Timelib.UNSET;
            }
            ptr++;
        }
        int begin = ptr;
        long value = 0;
        while (isDigit(ch()) && ptr - begin < maxLength) {
            value = value * 10 + (ch() - '0');
            ptr++;
        }
        scannedLen = ptr - begin;
        return value;
    }

    private long getNr(int maxLength) {
        return getNrEx(maxLength);
    }

    private void skipDaySuffix() {
        if (isSpace(ch())) {
            return;
        }
        int a = DateZones.fold((char) ch());
        int b = DateZones.fold((char) at(ptr + 1));
        if (b != 0 && (a == 'n' && b == 'd' || a == 'r' && b == 'd' || a == 's' && b == 't' || a == 't' && b == 'h')) {
            ptr += 2;
        }
    }

    /** timelib_get_frac_nr: ".5" is 500000 microseconds (the digits scaled to seven places, truncated). */
    private long getFracNr() {
        while (ch() != '.' && ch() != ':' && !isDigit(ch())) {
            if (ch() == 0) {
                return Timelib.UNSET;
            }
            ptr++;
        }
        int begin = ptr;
        while (ch() == '.' || ch() == ':' || isDigit(ch())) {
            ptr++;
        }
        return (long) (strtod(begin + 1, ptr) * Math.pow(10, 7 - (ptr - begin)));
    }

    /** strtod of the digits from..to: the longest prefix that is a decimal number. */
    private double strtod(int from, int to) {
        int p = from;
        while (p < to && isDigit(at(p))) {
            p++;
        }
        if (p < to && at(p) == '.') {
            p++;
            while (p < to && isDigit(at(p))) {
                p++;
            }
        }
        String number = word(from, p);
        return number.isEmpty() || number.equals(".") ? 0 : Double.parseDouble(number);
    }

    /** timelib_get_signed_nr: signs (each minus flips), up to maxLength digits; errors for no digits or overflow. */
    private long getSignedNr(int maxLength) {
        while (!isDigit(ch()) && ch() != '+' && ch() != '-') {
            if (ch() == 0) {
                addError(ERR_UNEXPECTED_DATA, "Found unexpected data");
                return 0;
            }
            ptr++;
        }
        boolean negative = false;
        while (ch() == '+' || ch() == '-') {
            if (ch() == '-') {
                negative = !negative;
            }
            ptr++;
        }
        while (!isDigit(ch())) {
            if (ch() == 0) {
                addError(ERR_UNEXPECTED_DATA, "Found unexpected data");
                return 0;
            }
            ptr++;
        }
        // strtoll: accumulated negated, so that LLONG_MIN's magnitude fits
        long acc = 0;
        boolean overflow = false;
        int count = 0;
        while (isDigit(ch()) && count < maxLength) {
            int digit = ch() - '0';
            if (acc < (Long.MIN_VALUE + digit) / 10) {
                overflow = true;
            } else {
                acc = acc * 10 - digit;
            }
            ptr++;
            count++;
        }
        if (overflow || !negative && acc == Long.MIN_VALUE) {
            addError(ERR_NUMBER_OUT_OF_RANGE, "Number out of range");
            return 0;
        }
        return negative ? acc : -acc;
    }

    /** timelib_lookup_relative_text: first ... twelfth, next 1, last and previous -1, this 0 (behavior 1). */
    private long lookupRelativeText() {
        int begin = ptr;
        while (isAlpha(ch())) {
            ptr++;
        }
        String word = word(begin, ptr);
        long value = 0;
        for (String[] entry : DateGrammar.RELTEXT) {
            if (DateZones.compareFolded(word, entry[0]) == 0) {
                value = Long.parseLong(entry[2]);
                behavior = Integer.parseInt(entry[1]);
            }
        }
        return value;
    }

    private long getRelativeText() {
        while (ch() == ' ' || ch() == '\t' || ch() == '-' || ch() == '/') {
            ptr++;
        }
        return lookupRelativeText();
    }

    /** timelib_lookup_month: a month's name, abbreviation or Roman numeral, or 0. */
    private long lookupMonth() {
        int begin = ptr;
        while (isAlpha(ch())) {
            ptr++;
        }
        return monthNumber(word(begin, ptr));
    }

    static long monthNumber(String word) {
        long value = 0;
        for (int i = 0; i < DateGrammar.MONTHS.length; i++) {
            if (DateZones.compareFolded(word, DateGrammar.MONTHS[i]) == 0) {
                value = DateGrammar.MONTH_VALUES[i];
            }
        }
        return value;
    }

    private long getMonth() {
        while (ch() == ' ' || ch() == '\t' || ch() == '-' || ch() == '.' || ch() == '/') {
            ptr++;
        }
        return lookupMonth();
    }

    /** timelib_eat_spaces: spaces, tabs, NBSP and NNBSP. */
    private void eatSpaces() {
        while (true) {
            if (ch() == ' ' || ch() == '\t') {
                ptr++;
            } else if (ch() == 0xe2 && at(ptr + 1) == 0x80 && at(ptr + 2) == 0xaf) {
                ptr += 3;
            } else if (ch() == 0xc2 && at(ptr + 1) == 0xa0) {
                ptr += 2;
            } else {
                return;
            }
        }
    }

    /** timelib_lookup_relunit: the unit word up to a separator, or null. */
    private Relunit lookupRelunit() {
        int begin = ptr;
        while (ch() != 0 && " ,\t;:/.-()".indexOf(ch()) < 0) {
            ptr++;
        }
        String word = word(begin, ptr);
        for (Relunit unit : Tables.RELUNITS) {
            if (DateZones.compareFolded(word, unit.name()) == 0) {
                return unit;
            }
        }
        return null;
    }

    /** add_with_overflow: the amount times the multiplier added, "Number out of range" on overflow. */
    private long addWithOverflow(long e, long amount, int multiplier) {
        long add = amount * multiplier;
        long sum = e + add;
        if (((e ^ sum) & (add ^ sum)) < 0) {
            addError(ERR_NUMBER_OUT_OF_RANGE, "Number out of range");
        }
        return sum;
    }

    /** timelib_set_relative: a unit's amount, or a weekday's (and the weeks before it), or the weekdays special. */
    private void setRelative(long amount, int behaviour, int timePart) {
        Relunit relunit = lookupRelunit();
        if (relunit == null) {
            return;
        }
        Timelib.Rel rel = time.relative;
        switch (relunit.unit()) {
            case UNIT_MICROSEC -> rel.us = addWithOverflow(rel.us, amount, relunit.multiplier());
            case UNIT_SECOND -> rel.s = addWithOverflow(rel.s, amount, relunit.multiplier());
            case UNIT_MINUTE -> rel.i = addWithOverflow(rel.i, amount, relunit.multiplier());
            case UNIT_HOUR -> rel.h = addWithOverflow(rel.h, amount, relunit.multiplier());
            case UNIT_DAY -> rel.d = addWithOverflow(rel.d, amount, relunit.multiplier());
            case UNIT_MONTH -> rel.m = addWithOverflow(rel.m, amount, relunit.multiplier());
            case UNIT_YEAR -> rel.y = addWithOverflow(rel.y, amount, relunit.multiplier());
            case UNIT_WEEKDAY -> {
                haveWeekdayRelative();
                if (timePart != TIME_PART_KEEP) {
                    unhaveTime();
                }
                rel.d += (amount > 0 ? amount - 1 : amount) * 7;
                rel.weekday = relunit.multiplier();
                rel.weekdayBehavior = behaviour;
            }
            default -> {
                haveSpecialRelative();
                if (timePart != TIME_PART_KEEP) {
                    unhaveTime();
                }
                rel.specialType = relunit.multiplier();
                rel.specialAmount = amount;
            }
        }
    }

    // ------------------------------------------------------------------ zones

    /** timelib_parse_tz_cor: "H", "HH", "H:M", "HHMM", "HH:MM", "HHMMSS", "HH:MM:SS" as seconds. */
    private long parseTzCor() {
        int begin = ptr;
        while (isDigit(ch()) || ch() == ':') {
            ptr++;
        }
        int length = ptr - begin;
        tzNotFound = true;
        switch (length) {
            case 1, 2 -> {
                tzNotFound = false;
                return strtol(begin) * 3600;
            }
            case 3, 4 -> {
                tzNotFound = false;
                if (at(begin + 1) == ':') {
                    return strtol(begin) * 3600 + strtol(begin + 2) * 60;
                } else if (at(begin + 2) == ':') {
                    return strtol(begin) * 3600 + strtol(begin + 3) * 60;
                }
                long tmp = strtol(begin);
                return tmp / 100 * 3600 + tmp % 100 * 60;
            }
            case 5 -> {
                if (at(begin + 2) != ':') {
                    break;
                }
                tzNotFound = false;
                return strtol(begin) * 3600 + strtol(begin + 3) * 60;
            }
            case 6 -> {
                tzNotFound = false;
                long tmp = strtol(begin);
                return tmp / 10000 * 3600 + tmp / 100 % 100 * 60 + tmp % 100;
            }
            case 8 -> {
                if (at(begin + 2) != ':' || at(begin + 5) != ':') {
                    break;
                }
                tzNotFound = false;
                return strtol(begin) * 3600 + strtol(begin + 3) * 60 + strtol(begin + 6);
            }
            default -> {
            }
        }
        return 0;
    }

    private long strtol(int p) {
        long value = 0;
        while (isDigit(at(p))) {
            value = value * 10 + (at(p) - '0');
            p++;
        }
        return value;
    }

    /**
     * timelib_parse_zone: an offset (after "GMT"), an abbreviation (fewer than six letters) or an identifier, in
     * parentheses or not, onto t; tzNotFound when it is none of these. Returns the offset (an abbreviation's without
     * its DST hour).
     */
    long parseZone(Timelib.Time t) {
        tzNotFound = false;
        int parens = 0;
        while (ch() == ' ' || ch() == '\t' || ch() == '(') {
            if (ch() == '(') {
                parens++;
            }
            ptr++;
        }
        if (ch() == 'G' && at(ptr + 1) == 'M' && at(ptr + 2) == 'T' && (at(ptr + 3) == '+' || at(ptr + 3) == '-')) {
            ptr += 3;
        }
        long retval;
        if (ch() == '+' || ch() == '-') {
            boolean minus = ch() == '-';
            ptr++;
            t.isLocaltime = true;
            t.zoneType = Timelib.ZONETYPE_OFFSET;
            t.dst = 0;
            retval = parseTzCor();
            if (minus) {
                retval = -retval;
            }
        } else {
            t.isLocaltime = true;
            int begin = ptr;
            while (isAlpha(ch()) || isDigit(ch()) || ch() == '/' || ch() == '_' || ch() == '-' || ch() == '+') {
                ptr++;
            }
            String word = word(begin, ptr);
            int found = 0;
            long offset = 0;
            DateZones.Abbr abbr = word.length() < MAX_ABBR_LEN ? DateZones.abbrSearch(word, -1, 0) : null;
            if (abbr != null) {
                offset = abbr.offset() - abbr.dst() * 3600L;
                found = 1;
                t.zoneType = Timelib.ZONETYPE_ABBR;
                t.dst = abbr.dst();
                t.tzAbbr = Timelib.upper(word);
            }
            if (found == 0 || word.equals("UTC")) {
                DateZones.Tz tz = state.tz(word);
                if (tz != null) {
                    t.tzInfo = tz;
                    t.zoneType = Timelib.ZONETYPE_ID;
                    found++;
                }
            }
            tzNotFound = found == 0;
            retval = offset;
        }
        while (parens > 0 && ch() == ')') {
            ptr++;
            parens--;
        }
        return retval;
    }

    /**
     * timezone_initialize's parse of a DateTimeZone name: the zone onto t, or null with the warning php-src gives
     * ("Unknown or bad timezone (x)", "Timezone offset is out of range (x)").
     */
    static String parseTimezone(byte[] name, DateCore.State state, Timelib.Time t) {
        byte[] str = java.util.Arrays.copyOf(name, name.length + 2);
        DateParser p = new DateParser(str, name.length, state, t);
        p.cur = name.length;
        t.z = (int) p.parseZone(t);
        if (t.z >= 100 * 60 * 60 || t.z <= -100 * 60 * 60) {
            return "Timezone offset is out of range (" + new String(name, java.nio.charset.StandardCharsets.ISO_8859_1) + ")";
        }
        if (p.tzNotFound || p.ch() != 0) {
            return "Unknown or bad timezone (" + new String(name, java.nio.charset.StandardCharsets.ISO_8859_1) + ")";
        }
        return null;
    }

    // ------------------------------------------------------------------ timelib_parse_from_format

    private void addPbfError(int code, String message, int position) {
        mutableErrors().errors.add(new Message(code, position, at(position), message));
    }

    private void addPbfWarning(int code, String message, int position) {
        mutableErrors().warnings.add(new Message(code, position, at(position), message));
    }

    /** timelib_parse_from_format with the default format map (date_parse_from_format, createFromFormat). */
    static DateParser fromFormat(byte[] format, byte[] string, DateCore.State state) {
        return fromFormat(format, string, state, Timelib.Time.unset());
    }

    static DateParser fromFormat(byte[] format, byte[] string, DateCore.State state, Timelib.Time time) {
        byte[] str = java.util.Arrays.copyOf(string, string.length + 2);
        DateParser p = new DateParser(str, string.length, state, time);
        p.cur = string.length;
        new FromFormat(p, format).run();
        return p;
    }

    /** The format loop's state over a parser (the string's position is the parser's ptr). */
    private static final class FromFormat {
        private final DateParser s;
        private final Timelib.Time t;
        private final byte[] format;
        private int f;
        private boolean allowExtra;

        FromFormat(DateParser s, byte[] format) {
            this.s = s;
            this.t = s.time;
            this.format = format;
        }

        private int fc() {
            return f < format.length ? format[f] & 0xff : 0;
        }

        /** TIMELIB_CHECK_NUMBER. */
        private void checkNumber(int begin) {
            if (!isDigit(s.ch())) {
                s.addPbfError(0x207, "Unexpected data found.", begin);
            }
        }

        /** TIMELIB_CHECK_SIGNED_NUMBER. */
        private void checkSignedNumber(int begin) {
            if ("+-0123456789".indexOf(s.ch()) < 0) {
                s.addPbfError(0x207, "Unexpected data found.", begin);
            }
        }

        void run() {
            while (fc() != 0 && s.ch() != 0) {
                int begin = s.ptr;
                if (!specifier(fc(), begin)) {
                    literal(fc(), begin);
                }
                f++;
            }
            if (s.ch() != 0) {
                if (allowExtra) {
                    s.addPbfWarning(WARN_TRAILING_DATA, "Trailing data", s.ptr);
                } else {
                    s.addPbfError(0x21a, "Trailing data", s.ptr);
                }
            }
            trailingFormat();
            finish();
        }

        /** The specifiers that read the date and time; false for the rest. */
        private boolean specifier(int c, int begin) {
            switch (c) {
                case 'D', 'l' -> {
                    Relunit unit = s.lookupRelunit();
                    if (unit == null) {
                        s.addPbfError(0x208, "A textual day could not be found", begin);
                    } else {
                        t.haveRelative = 1;
                        t.relative.haveWeekdayRelative = true;
                        t.relative.weekday = unit.multiplier();
                        t.relative.weekdayBehavior = 1;
                    }
                }
                case 'j', 'd' -> {
                    checkNumber(begin);
                    if ((t.d = s.getNr(2)) == Timelib.UNSET) {
                        s.addPbfError(0x209, "A two digit day could not be found", begin);
                    } else {
                        t.haveDate = 1;
                    }
                }
                case 'S' -> s.skipDaySuffix();
                case 'z' -> dayOfYear(begin);
                case 'n', 'm' -> {
                    checkNumber(begin);
                    if ((t.m = s.getNr(2)) == Timelib.UNSET) {
                        s.addPbfError(0x20b, "A two digit month could not be found", begin);
                    } else {
                        t.haveDate = 1;
                    }
                }
                case 'M', 'F' -> {
                    long tmp = s.lookupMonth();
                    if (tmp == 0) {
                        s.addPbfError(0x20c, "A textual month could not be found", begin);
                    } else {
                        t.haveDate = 1;
                        t.m = tmp;
                    }
                }
                case 'y' -> {
                    checkNumber(begin);
                    if ((t.y = s.getNrEx(2)) == Timelib.UNSET) {
                        s.addPbfError(0x20d, "A two digit year could not be found", begin);
                    } else {
                        t.haveDate = 1;
                        t.y = processYear(t.y, s.scannedLen);
                    }
                }
                case 'Y' -> {
                    checkNumber(begin);
                    if ((t.y = s.getNr(4)) == Timelib.UNSET) {
                        s.addPbfError(0x20e, "A four digit year could not be found", begin);
                    } else {
                        t.haveDate = 1;
                    }
                }
                case 'x', 'X' -> {
                    checkSignedNumber(begin);
                    if ((t.y = s.getSignedNr(19)) == Timelib.UNSET) {
                        s.addPbfError(0x20e, "An expanded digit year could not be found", begin);
                    } else {
                        t.haveDate = 1;
                    }
                }
                case 'h', 'g', 'H', 'G' -> hour(c == 'h' || c == 'g', begin);
                case 'a', 'A' -> meridian(begin);
                case 'i', 's' -> twoDigits(c == 'i', begin);
                case 'u', 'v' -> fraction(c == 'u', begin);
                case ' ' -> s.eatSpaces();
                case 'U' -> epoch(begin);
                default -> {
                    return special(c, begin);
                }
            }
            return true;
        }

        private void dayOfYear(int begin) {
            checkNumber(begin);
            if (t.y == Timelib.UNSET) {
                s.addPbfError(0x211, "A 'day of year' can only come after a year has been found", begin);
            }
            long tmp = s.getNr(3);
            if (tmp == Timelib.UNSET) {
                s.addPbfError(0x20a, "A three digit day-of-year could not be found", begin);
                return;
            }
            if (t.y != Timelib.UNSET) {
                t.haveDate = 1;
                t.m = 1;
                t.d = tmp + 1;
                Timelib.normalize(t);
            }
        }

        private void hour(boolean twelve, int begin) {
            checkNumber(begin);
            if ((t.h = s.getNr(2)) == Timelib.UNSET) {
                s.addPbfError(0x20f, "A two digit hour could not be found", begin);
                return;
            }
            if (twelve && t.h > 12) {
                s.addPbfError(0x210, "Hour cannot be higher than 12", begin);
                return;
            }
            t.haveTime = 1;
        }

        private void meridian(int begin) {
            if (t.h == Timelib.UNSET) {
                s.addPbfError(0x211, "Meridian can only come after an hour has been found", begin);
            }
            long tmp = meridianWithCheck(t.h);
            if (tmp == Timelib.UNSET) {
                s.addPbfError(0x212, "A meridian could not be found", begin);
                return;
            }
            t.haveTime = 1;
            if (t.h != Timelib.UNSET) {
                t.h += tmp;
            }
        }

        /** timelib_meridian_with_check: am, pm, a.m. or p.m. (any case), or UNSET. */
        private long meridianWithCheck(long h) {
            while (s.ch() != 0 && "AaPp".indexOf(s.ch()) < 0) {
                s.ptr++;
            }
            if (s.ch() == 0) {
                return Timelib.UNSET;
            }
            long retval = 0;
            if (s.ch() == 'a' || s.ch() == 'A') {
                if (h == 12) {
                    retval = -12;
                }
            } else if (h != 12) {
                retval = 12;
            }
            s.ptr++;
            if (s.ch() == '.') {
                s.ptr++;
                if (s.ch() != 'm' && s.ch() != 'M') {
                    return Timelib.UNSET;
                }
                s.ptr++;
                if (s.ch() != '.') {
                    return Timelib.UNSET;
                }
                s.ptr++;
            } else if (s.ch() == 'm' || s.ch() == 'M') {
                s.ptr++;
            } else {
                return Timelib.UNSET;
            }
            return retval;
        }

        private void twoDigits(boolean minute, int begin) {
            checkNumber(begin);
            long value = s.getNrEx(2);
            if (value == Timelib.UNSET || s.scannedLen != 2) {
                s.addPbfError(minute ? 0x213 : 0x214, minute ? "A two digit minute could not be found"
                        : "A two digit second could not be found", begin);
                return;
            }
            t.haveTime = 1;
            if (minute) {
                t.i = value;
            } else {
                t.s = value;
            }
        }

        private void fraction(boolean micro, int begin) {
            checkNumber(begin);
            int before = s.ptr;
            long value = s.getNr(micro ? 6 : 3);
            if (value == Timelib.UNSET || s.ptr - before < 1) {
                s.addPbfError(micro ? 0x215 : 0x21c, micro ? "A six digit microsecond could not be found"
                        : "A three digit millisecond could not be found", begin);
                return;
            }
            double f = value;
            t.us = micro ? (long) (f * Math.pow(10, 6 - (s.ptr - before)))
                    : (long) (f * Math.pow(10, 3 - (s.ptr - before)) * 1000);
        }

        private void epoch(int begin) {
            checkSignedNumber(begin);
            long tmp = s.getSignedNr(24);
            t.haveZone = 1;
            t.sse = tmp;
            t.isLocaltime = true;
            t.zoneType = Timelib.ZONETYPE_OFFSET;
            t.z = 0;
            t.dst = 0;
            Timelib.updateFromSse(t);
        }

        /** Separators, resets, escapes, skips and zones; false for a literal. */
        private boolean special(int c, int begin) {
            switch (c) {
                case '#' -> {
                    if (";:/.,-()".indexOf(s.ch()) < 0 || s.ch() == 0) {
                        s.addPbfError(0x216, "The separation symbol ([;:/.,-]) could not be found", begin);
                    } else {
                        s.ptr++;
                    }
                }
                case ';', ':', '/', '.', ',', '-', '(', ')' -> {
                    if (s.ch() != c) {
                        s.addPbfError(0x216, "The separation symbol could not be found", begin);
                    } else {
                        s.ptr++;
                    }
                }
                case '!' -> resetAll();
                case '|' -> resetUnset();
                case '?' -> s.ptr++;
                case '\\' -> {
                    if (f + 1 >= format.length || format[f + 1] == 0) {
                        s.addPbfError(0x217, "Escaped character expected", begin);
                    } else {
                        f++;
                        if (s.ch() != (format[f] & 0xff)) {
                            s.addPbfError(0x218, "The escaped character could not be found", begin);
                        } else {
                            s.ptr++;
                        }
                    }
                }
                case '*' -> {
                    s.ptr++;
                    while (" \t.,:;/-0123456789".indexOf(s.ch()) < 0 && s.ch() != 0) {
                        s.ptr++;
                    }
                }
                case '+' -> allowExtra = true;
                case 'e', 'P', 'p', 'T', 'O' -> {
                    t.z = (int) s.parseZone(t);
                    if (s.tzNotFound) {
                        s.addPbfError(ERR_TZID_NOT_FOUND, "The timezone could not be found in the database", begin);
                    } else {
                        t.haveZone = 1;
                    }
                }
                default -> {
                    return false;
                }
            }
            return true;
        }

        private void literal(int c, int begin) {
            if (c != s.ch()) {
                s.addPbfError(0x219, "The format separator does not match", begin);
            }
            s.ptr++;
        }

        private void resetAll() {
            t.y = 1970;
            t.m = 1;
            t.d = 1;
            t.h = t.i = t.s = 0;
            t.us = 0;
            t.tzInfo = null;
        }

        private void resetUnset() {
            if (t.y == Timelib.UNSET) {
                t.y = 1970;
            }
            if (t.m == Timelib.UNSET) {
                t.m = 1;
            }
            if (t.d == Timelib.UNSET) {
                t.d = 1;
            }
            if (t.h == Timelib.UNSET) {
                t.h = 0;
            }
            if (t.i == Timelib.UNSET) {
                t.i = 0;
            }
            if (t.s == Timelib.UNSET) {
                t.s = 0;
            }
            if (t.us == Timelib.UNSET) {
                t.us = 0;
            }
        }

        /** Trailing reset specifiers are valid; anything else is data missing. */
        private void trailingFormat() {
            while (fc() != 0) {
                int c = fc();
                if (c == '!') {
                    resetAll();
                } else if (c == '|') {
                    resetUnset();
                } else if (c != '+') {
                    s.addPbfError(0x21b, "Not enough data available to satisfy format", s.ptr);
                    f++;
                    return;
                }
                f++;
            }
        }

        private void finish() {
            if (t.h != Timelib.UNSET || t.i != Timelib.UNSET || t.s != Timelib.UNSET || t.us != Timelib.UNSET) {
                if (t.h == Timelib.UNSET) {
                    t.h = 0;
                }
                if (t.i == Timelib.UNSET) {
                    t.i = 0;
                }
                if (t.s == Timelib.UNSET) {
                    t.s = 0;
                }
                if (t.us == Timelib.UNSET) {
                    t.us = 0;
                }
            }
            if (t.h != Timelib.UNSET && t.i != Timelib.UNSET && t.s != Timelib.UNSET
                    && !Timelib.validTime(t.h, t.i, t.s)) {
                s.addPbfWarning(WARN_INVALID_TIME, "The parsed time was invalid", s.ptr);
            }
            if (t.y != Timelib.UNSET && t.m != Timelib.UNSET && t.d != Timelib.UNSET
                    && !Timelib.validDate(t.y, t.m, t.d)) {
                s.addPbfWarning(WARN_INVALID_DATE, "The parsed date was invalid", s.ptr);
            }
        }
    }

    // ------------------------------------------------------------------ timelib_fill_holes

    /** timelib_fill_holes(parsed, now, TIMELIB_NO_CLONE), with TIMELIB_OVERRIDE_TIME when overrideTime. */
    static void fillHoles(Timelib.Time parsed, Timelib.Time now, boolean overrideTime) {
        if (!overrideTime && parsed.haveDate != 0 && parsed.haveTime == 0) {
            parsed.h = 0;
            parsed.i = 0;
            parsed.s = 0;
            parsed.us = 0;
        }
        if (parsed.y != Timelib.UNSET || parsed.m != Timelib.UNSET || parsed.d != Timelib.UNSET
                || parsed.h != Timelib.UNSET || parsed.i != Timelib.UNSET || parsed.s != Timelib.UNSET) {
            if (parsed.us == Timelib.UNSET) {
                parsed.us = 0;
            }
        } else if (parsed.us == Timelib.UNSET) {
            parsed.us = now.us != Timelib.UNSET ? now.us : 0;
        }
        if (parsed.y == Timelib.UNSET) {
            parsed.y = now.y != Timelib.UNSET ? now.y : 0;
        }
        if (parsed.m == Timelib.UNSET) {
            parsed.m = now.m != Timelib.UNSET ? now.m : 0;
        }
        if (parsed.d == Timelib.UNSET) {
            parsed.d = now.d != Timelib.UNSET ? now.d : 0;
        }
        if (parsed.h == Timelib.UNSET) {
            parsed.h = now.h != Timelib.UNSET ? now.h : 0;
        }
        if (parsed.i == Timelib.UNSET) {
            parsed.i = now.i != Timelib.UNSET ? now.i : 0;
        }
        if (parsed.s == Timelib.UNSET) {
            parsed.s = now.s != Timelib.UNSET ? now.s : 0;
        }
        if (parsed.tzInfo == null) {
            parsed.tzInfo = now.tzInfo;
            if (parsed.z == Timelib.UNSET) {
                parsed.z = now.z != Timelib.UNSET ? now.z : 0;
            }
            if (parsed.dst == Timelib.UNSET) {
                parsed.dst = now.dst != Timelib.UNSET ? now.dst : 0;
            }
            if (parsed.tzAbbr == null) {
                parsed.tzAbbr = now.tzAbbr;
            }
        }
        if (parsed.zoneType == 0 && now.zoneType != 0) {
            parsed.zoneType = now.zoneType;
            parsed.isLocaltime = true;
        }
    }
}
