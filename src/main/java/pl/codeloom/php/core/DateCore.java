package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;

/**
 * ext/date's request state for both runtimes: date_default_timezone_set()/get() over {@link CoreState#timezone}
 * (UTC until set, as php.ini's date.timezone default). Truffle PHP's date formatting reads the same zone.
 */
public final class DateCore {
    private DateCore() {
    }

    /** The zone of a request that set none. */
    public static final ZoneId DEFAULT_ZONE = ZoneId.of("UTC");

    /** date_default_timezone_get()'s zone. */
    public static ZoneId defaultZone(CoreState state) {
        return state.timezone;
    }

    /** date_default_timezone_set(): false, after php-src's notice, for an id the zone database doesn't know. */
    public static boolean setDefaultZone(PhpHost host, CoreState state, byte[] id) {
        String name = new String(id, StandardCharsets.UTF_8);
        try {
            state.timezone = ZoneId.of(name);
            return true;
        } catch (DateTimeException e) {
            host.notice("date_default_timezone_set(): Timezone ID '" + name + "' is invalid");
            return false;
        }
    }
}
