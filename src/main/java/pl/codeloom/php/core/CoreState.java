package pl.codeloom.php.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * The per-request state of the shared builtins: what php-src keeps in its extension globals (JSON_G, PCRE_G, the
 * date extension's default timezone, ...). One instance belongs to one request (a Truffle context, a B1 request
 * context); nothing of it is static, so concurrent requests never see each other's errors, buffers or handles.
 * {@link #close} frees what it holds natively (PCRE2 match contexts and JIT stacks, patterns compiled for this
 * request alone).
 */
public final class CoreState implements AutoCloseable {
    /** json_last_error(). */
    public int jsonLastError;
    /** The objects whose jsonSerialize() runs: json_encode's recursion guard across nested calls. */
    public final List<Object> jsonSerializing = new ArrayList<>();
    /** The arrays and objects json_encode()/var_export()/print_r() are inside (their recursion guard). */
    public final RecursionGuard recursion;
    /** The request's PCRE2 engine (its match context, pattern views and preg_last_error()), made on first use. */
    private PcreCore pcre;
    /** mb_substitute_character(): a code point, or -1 for "none". */
    public int mbSubstitute = '?';
    /** mb_internal_encoding(): one of MbCore's normalized names, UTF-8 until set (php.ini's default_charset). */
    public String mbInternalEncoding = MbCore.UTF_8;
    /** date_default_timezone_set()'s zone: UTC until set, as php.ini's date.timezone default. */
    public java.time.ZoneId timezone = DateCore.DEFAULT_ZONE;
    /** preg_last_error() for the engine made on first use (a restored request's, see {@link #restore}). */
    private int pcreLastError;

    /** The state of a request on a host whose frozen (immutable, unmarked) arrays {@code frozen} tells. */
    public CoreState(Predicate<Object> frozen) {
        recursion = new RecursionGuard(frozen);
    }

    /** The request's PCRE2 engine, made on first use over the host, sharing compiled patterns through shared. */
    public PcreCore pcre(PhpHost host, PcreCore.Patterns shared, PcreCore.Probe probe) {
        PcreCore engine = pcre;
        if (engine == null) {
            engine = new PcreCore(host, shared, probe);
            engine.restoreLastError(pcreLastError);
            pcre = engine;
        }
        return engine;
    }

    /**
     * What a script set in a request's state: json_last_error(), preg_last_error(), the default timezone and
     * mbstring's settings. A request restored from a snapshot starts from the seed's.
     */
    public record Settings(int jsonLastError, int pcreLastError, java.time.ZoneId timezone, int mbSubstitute,
                           String mbInternalEncoding) {
    }

    /** This request's settings (between builtin calls). */
    public Settings settings() {
        return new Settings(jsonLastError, pcre == null ? pcreLastError : pcre.lastError(), timezone, mbSubstitute,
                mbInternalEncoding);
    }

    /**
     * Starts the request over from settings, between builtin calls: what a script set before is gone; the native
     * engine and the compiled patterns stay.
     */
    public void restore(Settings settings) {
        jsonLastError = settings.jsonLastError();
        jsonSerializing.clear();
        timezone = settings.timezone();
        mbSubstitute = settings.mbSubstitute();
        mbInternalEncoding = settings.mbInternalEncoding();
        pcreLastError = settings.pcreLastError();
        if (pcre != null) {
            pcre.restoreLastError(pcreLastError);
        }
    }

    /** Whether the request holds native memory (a PCRE2 engine) that {@link #close} frees. */
    public boolean holdsNative() {
        return pcre != null;
    }

    /** Frees the native memory this request holds (idempotent). */
    @Override
    public void close() {
        PcreCore engine = pcre;
        if (engine != null) {
            pcre = null;
            engine.close();
        }
    }
}
