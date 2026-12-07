package pl.codeloom.php.core;

/**
 * The Set-Cookie lines of ext/standard/head.c (php_setcookie) and ext/session (php_session_send_cookie): the
 * attribute order and spelling, the expiry date in GMT, and php_setcookie's ValueErrors.
 */
public final class CookieCore {
    private CookieCore() {
    }

    private static final String[] DAYS = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    private static final String[] MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct",
        "Nov", "Dec"};
    private static final String ILLEGAL = "\",\", \";\", \" \", \"\\t\", \"\\r\", \"\\n\", \"\\013\", or \"\\014\"";

    /** A cookie's attributes as php_setcookie takes them; null strings are absent. */
    public record Cookie(byte[] name, byte[] value, long expires, byte[] path, byte[] domain, boolean secure,
            boolean httponly, byte[] samesite, boolean partitioned) {
    }

    /**
     * php_setcookie's line: "Set-Cookie: name=value" (rawurlencode'd when urlEncode; "deleted" and an expiry in
     * 1970 for an empty value), then expires/Max-Age, path, domain, secure, HttpOnly, SameSite, Partitioned. Throws
     * php-src's ValueError for an invalid name, raw value, path, domain, expiry or partitioned without secure.
     */
    public static byte[] setCookieLine(PhpHost host, String function, Cookie c, boolean urlEncode, long now) {
        if (c.name().length == 0) {
            throw CoreArgs.valueError(host, function, 1, "name", "must not be empty");
        }
        if (strpbrk(c.name(), "=,; \t\r\n\013\014")) {
            throw CoreArgs.valueError(host, function, 1, "name", "cannot contain \"=\", " + ILLEGAL);
        }
        if (!urlEncode && c.value() != null && strpbrk(c.value(), ",; \t\r\n\013\014")) {
            throw CoreArgs.valueError(host, function, 2, "value", "cannot contain " + ILLEGAL);
        }
        if (c.path() != null && strpbrk(c.path(), ",; \t\r\n\013\014")) {
            throw host.error("ValueError", function + "(): \"path\" option cannot contain " + ILLEGAL);
        }
        if (c.domain() != null && strpbrk(c.domain(), ",; \t\r\n\013\014")) {
            throw host.error("ValueError", function + "(): \"domain\" option cannot contain " + ILLEGAL);
        }
        if (c.expires() >= 253402300800L) {
            throw host.error("ValueError", function + "(): \"expires\" option cannot have a year greater than 9999");
        }
        if (c.partitioned() && !c.secure()) {
            throw host.error("ValueError", function + "(): \"partitioned\" option cannot be used without \"secure\" "
                    + "option");
        }
        ByteSink buf = new ByteSink(64);
        buf.ascii("Set-Cookie: ").write(c.name());
        if (c.value() == null || c.value().length == 0) {
            buf.ascii("=deleted; expires=Thu, 01 Jan 1970 00:00:01 GMT; Max-Age=0");
        } else {
            buf.write('=').write(urlEncode ? StringCore.urlencode(c.value(), true) : c.value());
            if (c.expires() > 0) {
                buf.ascii("; expires=").ascii(gmtDate(c.expires()));
                buf.ascii("; Max-Age=").writeLong(Math.max(0, c.expires() - now));
            }
        }
        if (c.path() != null && c.path().length > 0) {
            buf.ascii("; path=").write(c.path());
        }
        if (c.domain() != null && c.domain().length > 0) {
            buf.ascii("; domain=").write(c.domain());
        }
        if (c.secure()) {
            buf.ascii("; secure");
        }
        if (c.httponly()) {
            buf.ascii("; HttpOnly");
        }
        if (c.samesite() != null && c.samesite().length > 0) {
            buf.ascii("; SameSite=").write(c.samesite());
        }
        if (c.partitioned()) {
            buf.ascii("; Partitioned");
        }
        return buf.toByteArray();
    }

    /**
     * php_session_send_cookie's line: the name, urlencode'd id, expires/Max-Age when lifetime is positive, path,
     * domain, secure, Partitioned, HttpOnly, SameSite (that order: not php_setcookie's).
     */
    public static byte[] sessionCookieLine(byte[] name, byte[] id, long lifetime, long now, byte[] path, byte[] domain,
            boolean secure, boolean partitioned, boolean httponly, byte[] samesite) {
        ByteSink buf = new ByteSink(64);
        buf.ascii("Set-Cookie: ").write(name).write('=').write(StringCore.urlencode(id, false));
        if (lifetime > 0) {
            long t = now + lifetime;
            if (t > 0) {
                buf.ascii("; expires=").ascii(gmtDate(t)).ascii("; Max-Age=").writeLong(lifetime);
            }
        }
        if (path.length > 0) {
            buf.ascii("; path=").write(path);
        }
        if (domain.length > 0) {
            buf.ascii("; domain=").write(domain);
        }
        if (secure) {
            buf.ascii("; secure");
        }
        if (partitioned) {
            buf.ascii("; Partitioned");
        }
        if (httponly) {
            buf.ascii("; HttpOnly");
        }
        if (samesite.length > 0) {
            buf.ascii("; SameSite=").write(samesite);
        }
        return buf.toByteArray();
    }

    /**
     * php_format_date("D, d M Y H:i:s \G\M\T", t, 0): the GMT date, the year at least 4 digits. timelib takes any
     * 64-bit time (java.time stops at year 1,000,000,000; a huge session.cookie_lifetime goes past it).
     */
    public static String gmtDate(long t) {
        Civil d = civil(t);
        StringBuilder sb = new StringBuilder(29);
        sb.append(DAYS[d.weekday()]).append(", ");
        two(sb, d.day());
        sb.append(' ').append(MONTHS[d.month() - 1]).append(' ');
        String y = Long.toString(Math.abs(d.year()));
        if (d.year() < 0) {
            sb.append('-');
        }
        sb.append("0".repeat(Math.max(0, 4 - y.length()))).append(y).append(' ');
        return time(sb, d).append(" GMT").toString();
    }

    /**
     * strcpy_gmt (ext/session's cache limiters): "%s, %02d %s %d %02d:%02d:%02d GMT" of php_gmtime_r, or "" when
     * gmtime_r fails (tm_year, an int, can't hold the year: EOVERFLOW). %d prints tm_year + 1900 as an int.
     */
    public static String sessionGmtDate(long t) {
        Civil d = civil(t);
        long tmYear = d.year() - 1900;
        if (tmYear != (int) tmYear) {
            return "";
        }
        StringBuilder sb = new StringBuilder(29);
        sb.append(DAYS[d.weekday()]).append(", ");
        two(sb, d.day());
        sb.append(' ').append(MONTHS[d.month() - 1]).append(' ').append((int) tmYear + 1900).append(' ');
        return time(sb, d).append(" GMT").toString();
    }

    /** A UTC time's proleptic Gregorian fields; weekday 0 is Monday. */
    private record Civil(long year, int month, int day, int hour, int minute, int second, int weekday) {
    }

    /** The UTC fields of any 64-bit Unix time (days to civil over 400-year eras, as timelib and glibc compute them). */
    private static Civil civil(long t) {
        long days = Math.floorDiv(t, 86400L);
        int secs = (int) Math.floorMod(t, 86400L);
        long z = days + 719468; // days since 0000-03-01
        long era = Math.floorDiv(z, 146097L);
        long doe = z - era * 146097; // [0, 146096]
        long yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365; // [0, 399]
        long doy = doe - (365 * yoe + yoe / 4 - yoe / 100); // [0, 365], from March 1st
        long mp = (5 * doy + 2) / 153;
        int day = (int) (doy - (153 * mp + 2) / 5 + 1);
        int month = (int) (mp < 10 ? mp + 3 : mp - 9);
        long year = yoe + era * 400 + (month <= 2 ? 1 : 0);
        int weekday = (int) Math.floorMod(days + 3, 7L); // 1970-01-01 was a Thursday
        return new Civil(year, month, day, secs / 3600, secs / 60 % 60, secs % 60, weekday);
    }

    private static StringBuilder time(StringBuilder sb, Civil d) {
        two(sb, d.hour());
        sb.append(':');
        two(sb, d.minute());
        sb.append(':');
        two(sb, d.second());
        return sb;
    }

    private static void two(StringBuilder sb, int n) {
        if (n < 10) {
            sb.append('0');
        }
        sb.append(n);
    }

    /** strpbrk over a C string: the bytes before the first NUL. */
    private static boolean strpbrk(byte[] s, String chars) {
        for (byte b : s) {
            if (b == 0) {
                return false;
            }
            if (chars.indexOf(b & 0xFF) >= 0) {
                return true;
            }
        }
        return false;
    }
}
