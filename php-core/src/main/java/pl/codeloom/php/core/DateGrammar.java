package pl.codeloom.php.core;

/**
 * timelib's parse_date.re as data, verbatim in re2c's notation (backslashes doubled for Java): the definitions, the
 * rules in their order (a rule's index is its action in {@link DateParser}), and the lookup tables its actions use.
 */
final class DateGrammar {
    private DateGrammar() {
    }

    static final String DEFINITIONS = """
            any = [\\000-\\377];
            nbsp = [\\302][\\240];
            nnbsp = [\\342][\\200][\\257];
            space = [ \\t]+ | nbsp+ | nnbsp+;
            frac = "."[0-9]+;
            ago = 'ago';
            hour24 = [01]?[0-9] | "2"[0-4];
            hour24lz = [01][0-9] | "2"[0-4];
            hour12 = "0"?[1-9] | "1"[0-2];
            minute = [0-5]?[0-9];
            minutelz = [0-5][0-9];
            second = minute | "60";
            secondlz = minutelz | "60";
            meridian = ([AaPp] "."? [Mm] "."?) [\\000\\t ];
            tz = "("? [A-Za-z]{1,6} ")"? | [A-Z][a-z]+([_/-][A-Za-z]+)+;
            tzcorrection = "GMT"? [+-] ((hour24 (":"? minute)?) | (hour24lz minutelz secondlz)
                | (hour24lz ":" minutelz ":" secondlz));
            daysuf = "st" | "nd" | "rd" | "th";
            month = "0"? [0-9] | "1"[0-2];
            day   = (([0-2]?[0-9]) | ("3"[01])) daysuf?;
            year  = [0-9]{1,4};
            year2 = [0-9]{2};
            year4 = [0-9]{4};
            year4withsign = [+-]? [0-9]{4};
            yearx = [+-] [0-9]{5,19};
            dayofyear = "00"[1-9] | "0"[1-9][0-9] | [1-2][0-9][0-9] | "3"[0-5][0-9] | "36"[0-6];
            weekofyear = "0"[1-9] | [1-4][0-9] | "5"[0-3];
            monthlz = "0" [0-9] | "1" [0-2];
            daylz   = "0" [0-9] | [1-2][0-9] | "3" [01];
            dayfulls = 'sundays' | 'mondays' | 'tuesdays' | 'wednesdays' | 'thursdays' | 'fridays' | 'saturdays';
            dayfull = 'sunday' | 'monday' | 'tuesday' | 'wednesday' | 'thursday' | 'friday' | 'saturday';
            dayabbr = 'sun' | 'mon' | 'tue' | 'wed' | 'thu' | 'fri' | 'sat' | 'sun';
            dayspecial = 'weekday' | 'weekdays';
            daytext = dayfulls | dayfull | dayabbr | dayspecial;
            monthfull = 'january' | 'february' | 'march' | 'april' | 'may' | 'june' | 'july' | 'august'
                | 'september' | 'october' | 'november' | 'december';
            monthabbr = 'jan' | 'feb' | 'mar' | 'apr' | 'may' | 'jun' | 'jul' | 'aug' | 'sep' | 'sept' | 'oct'
                | 'nov' | 'dec';
            monthroman = "I" | "II" | "III" | "IV" | "V" | "VI" | "VII" | "VIII" | "IX" | "X" | "XI" | "XII";
            monthtext = monthfull | monthabbr | monthroman;
            timetiny12 = hour12 space? meridian;
            timeshort12 = hour12[:.]minutelz space? meridian;
            timelong12 = hour12[:.]minute[:.]secondlz space? meridian;
            timetiny24 = 't' hour24;
            timeshort24 = 't'? hour24[:.]minute;
            timelong24 =  't'? hour24[:.]minute[:.]second;
            iso8601long =  't'? hour24 [:.] minute [:.] second frac;
            iso8601normtz =  't'? hour24 [:.] minute [:.] secondlz space? (tzcorrection | tz);
            gnunocolon       = 't'? hour24lz minutelz;
            iso8601nocolon   = 't'? hour24lz minutelz secondlz;
            americanshort    = month "/" day;
            american         = month "/" day "/" year;
            iso8601dateslash = year4 "/" monthlz "/" daylz "/"?;
            dateslash        = year4 "/" month "/" day;
            iso8601date4     = year4withsign "-" monthlz "-" daylz;
            iso8601date2     = year2 "-" monthlz "-" daylz;
            iso8601datex     = yearx "-" monthlz "-" daylz;
            gnudateshorter   = year4 "-" month;
            gnudateshort     = year "-" month "-" day;
            pointeddate4     = day [.\\t-] month [.-] year4;
            pointeddate2     = day [.\\t] month "." year2;
            datefull         = day ([ \\t.-])* monthtext ([ \\t.-])* year;
            datenoday        = monthtext ([ .\\t-])* year4;
            datenodayrev     = year4 ([ .\\t-])* monthtext;
            datetextual      = monthtext ([ .\\t-])* day [,.stndrh\\t ]+ year;
            datenoyear       = monthtext ([ .\\t-])* day ([,.stndrh\\t ]+|[\\000]);
            datenoyearrev    = day ([ .\\t-])* monthtext;
            datenocolon      = year4 monthlz daylz;
            soap             = year4 "-" monthlz "-" daylz "T" hour24lz ":" minutelz ":" secondlz frac tzcorrection?;
            xmlrpc           = year4 monthlz daylz "T" hour24 ":" minutelz ":" secondlz;
            xmlrpcnocolon    = year4 monthlz daylz 't' hour24 minutelz secondlz;
            wddx             = year4 "-" month "-" day "T" hour24 ":" minute ":" second;
            pgydotd          = year4 [.-]? dayofyear;
            pgtextshort      = monthabbr "-" daylz "-" year;
            pgtextreverse    = year "-" monthabbr "-" daylz;
            mssqltime        = hour12 ":" minutelz ":" secondlz [:.] [0-9]+ meridian;
            isoweekday       = year4 "-"? "W" weekofyear "-"? [0-7];
            isoweek          = year4 "-"? "W" weekofyear;
            exif             = year4 ":" monthlz ":" daylz " " hour24lz ":" minutelz ":" secondlz;
            firstdayof       = 'first day of';
            lastdayof        = 'last day of';
            backof           = 'back of ' hour24 (space? meridian)?;
            frontof          = 'front of ' hour24 (space? meridian)?;
            clf              = day "/" monthabbr "/" year4 ":" hour24lz ":" minutelz ":" secondlz space tzcorrection;
            timestamp        = "@" "-"? [0-9]+;
            timestampms      = "@" "-"? [0-9]+ "." [0-9]{0,6};
            dateshortwithtimeshort12  = datenoyear timeshort12;
            dateshortwithtimelong12   = datenoyear timelong12;
            dateshortwithtimeshort  = datenoyear timeshort24;
            dateshortwithtimelong   = datenoyear timelong24;
            dateshortwithtimelongtz = datenoyear iso8601normtz;
            reltextnumber = 'first'|'second'|'third'|'fourth'|'fifth'|'sixth'|'seventh'|'eight'|'eighth'|'ninth'
                |'tenth'|'eleventh'|'twelfth';
            reltexttext = 'next'|'last'|'previous'|'this';
            reltextunit = 'ms' | '\\302\\265s' | (('msec'|'millisecond'|'\\302\\265sec'|'microsecond'|'usec'|'sec'
                |'second'|'min'|'minute'|'hour'|'day'|'fortnight'|'forthnight'|'month'|'year') 's'?) | 'weeks'
                | daytext;
            relnumber = ([+-]*[ \\t]*[0-9]{1,13});
            relative = relnumber space? (reltextunit | 'week' );
            relativetext = (reltextnumber|reltexttext) space reltextunit;
            relativetextweek = reltexttext space 'week';
            weekdayof        = (reltextnumber|reltexttext) space (dayfulls|dayfull|dayabbr) space 'of';
            """;

    /** The rules in parse_date.re's order. */
    static final String[] RULES = {
        "'yesterday'",
        "'now'",
        "'noon'",
        "'midnight' | 'today'",
        "'tomorrow'",
        "timestamp",
        "timestampms",
        "firstdayof | lastdayof",
        "backof | frontof",
        "weekdayof",
        "timetiny12 | timeshort12 | timelong12",
        "mssqltime",
        "timetiny24 | timeshort24 | timelong24 | iso8601long",
        "gnunocolon",
        "iso8601nocolon",
        "americanshort | american",
        "iso8601date4 | iso8601dateslash | dateslash",
        "iso8601date2",
        "iso8601datex",
        "gnudateshorter",
        "gnudateshort",
        "datefull",
        "pointeddate4",
        "pointeddate2",
        "datenoday",
        "datenodayrev",
        "datetextual | datenoyear",
        "datenoyearrev",
        "datenocolon",
        "xmlrpc | xmlrpcnocolon | soap | wddx | exif",
        "pgydotd",
        "isoweekday",
        "isoweek",
        "pgtextshort",
        "pgtextreverse",
        "clf",
        "year4",
        "ago",
        "daytext",
        "relativetextweek",
        "relativetext",
        "monthfull | monthabbr",
        "tzcorrection | tz",
        "dateshortwithtimeshort12 | dateshortwithtimelong12",
        "dateshortwithtimeshort | dateshortwithtimelong | dateshortwithtimelongtz",
        "relative",
        "[.,]",
        "space",
        "\"\\000\" | \"\\n\"",
        "any",
    };

    /** timelib_relunit_lookup: name unit multiplier (u00b5 is the UTF-8 micro sign). */
    static final String RELUNITS = "ms 9 1000, msec 9 1000, msecs 9 1000, millisecond 9 1000, milliseconds 9 1000,"
            + " u00b5s 9 1, usec 9 1, usecs 9 1, u00b5sec 9 1, u00b5secs 9 1, microsecond 9 1, microseconds 9 1,"
            + " sec 1 1, secs 1 1, second 1 1, seconds 1 1, min 2 1, mins 2 1, minute 2 1, minutes 2 1, hour 3 1,"
            + " hours 3 1, day 4 1, days 4 1, week 4 7, weeks 4 7, fortnight 4 14, fortnights 4 14, forthnight 4 14,"
            + " forthnights 4 14, month 5 1, months 5 1, year 6 1, years 6 1, mondays 7 1, monday 7 1, mon 7 1,"
            + " tuesdays 7 2, tuesday 7 2, tue 7 2, wednesdays 7 3, wednesday 7 3, wed 7 3, thursdays 7 4,"
            + " thursday 7 4, thu 7 4, fridays 7 5, friday 7 5, fri 7 5, saturdays 7 6, saturday 7 6, sat 7 6,"
            + " sundays 7 0, sunday 7 0, sun 7 0, weekday 8 1, weekdays 8 1";

    /** timelib_reltext_lookup: name, behavior, value. */
    static final String[][] RELTEXT = {
        {"first", "0", "1"}, {"next", "0", "1"}, {"second", "0", "2"}, {"third", "0", "3"}, {"fourth", "0", "4"},
        {"fifth", "0", "5"}, {"sixth", "0", "6"}, {"seventh", "0", "7"}, {"eight", "0", "8"}, {"eighth", "0", "8"},
        {"ninth", "0", "9"}, {"tenth", "0", "10"}, {"eleventh", "0", "11"}, {"twelfth", "0", "12"},
        {"last", "0", "-1"}, {"previous", "0", "-1"}, {"this", "1", "0"},
    };

    /** timelib_month_lookup. */
    static final String[] MONTHS = {"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "sept", "oct",
        "nov", "dec", "i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x", "xi", "xii", "january", "february",
        "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"};
    static final int[] MONTH_VALUES = {1, 2, 3, 4, 5, 6, 7, 8, 9, 9, 10, 11, 12, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11,
        12, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
}
