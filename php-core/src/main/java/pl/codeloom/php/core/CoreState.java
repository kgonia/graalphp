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
    /** php_mb_get_encoding's MBSTRG(last_used_encoding_name) and _encoding (MbConvert): null until one is used. */
    public byte[] mbLastEncodingName;
    public int mbLastEncoding;
    /** date_default_timezone_set()'s zone as given (DATEG(timezone)); null until set (date.timezone, else UTC). */
    public String timezone;
    /** preg_last_error() for the engine made on first use (a restored request's, see {@link #restore}). */
    private int pcreLastError;

    // W3-3b: each extension's per-request state below its marker, e.g. `public final FileCore.State files = ...`
    // (keep the markers; insert directly after one). close() must release every OS/native handle it holds.
    // W3-3b serialize
    /** serialize()'s and unserialize()'s BG(serialize_lock), BG(serialize) and BG(unserialize). */
    public final SerializeCore.State serialize = new SerializeCore.State();

    // W3-3b date
    /** ext/date's per-request state: the default zone last looked up. */
    public final DateCore.State date = new DateCore.State();

    // W3-3b files
    /** The request's open streams, directory handles, default stream context and (B1's) current directory. */
    public final StreamCore.State files = new StreamCore.State();

    // W3-3b mysqli
    /** mysqli's globals (the report mode, the last connection error) and the request's open connections. */
    public final MysqlCore.State mysqli = new MysqlCore.State();

    // W3-3b curl
    /** ext/curl's handles, the exception a callback left pending, and the request's upcall stubs. */
    public final CurlState curl = new CurlState();

    // W3-3b misc

    // W3-3b random
    /** ext/random's default engine, the combined LCG and the CSPRNG (RandomCore): unseeded again by restore(). */
    public final RandomCore.State random = new RandomCore.State();
    /** strtok()'s position and setlocale()'s locales (SystemCore): a new request's again after restore(). */
    public final SystemCore.State system = new SystemCore.State();

    // W3-3b xml
    /** ext/libxml's per-request error list, last error, pending warnings, entity loader and streams context. */
    public final pl.codeloom.php.core.xml.LibxmlState libxml = new pl.codeloom.php.core.xml.LibxmlState();
    // W4 filter
    /** ext/filter's per-request cached host keys and e-mail regex patterns (FilterCore). */
    public final FilterCore.State filter = new FilterCore.State();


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
    public record Settings(int jsonLastError, int pcreLastError, String timezone, int mbSubstitute,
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
        // a mark array_walk_recursive left raised (leaveMarked) is the request's, as is the array it names
        recursion.clear();
        timezone = settings.timezone();
        mbSubstitute = settings.mbSubstitute();
        mbInternalEncoding = settings.mbInternalEncoding();
        mbLastEncodingName = null;
        pcreLastError = settings.pcreLastError();
        if (pcre != null) {
            pcre.restoreLastError(pcreLastError);
        }
        // W3-3b: each extension resets what a request set (an unseeded RNG, no stat cache, ...) below its marker
        // W3-3b restore serialize
        serialize.reset();

        // W3-3b restore date
        date.reset();

        // W3-3b restore files
        files.restore();

        // W3-3b restore mysqli
        mysqli.restore();

        // W3-3b restore curl
        curl.restore();

        // W3-3b restore misc

        // W3-3b restore random
        random.reset();
        system.reset();

        // W3-3b restore xml
        libxml.reset();

    }

    /** Whether the request holds native memory (a PCRE2 engine) that {@link #close} frees. */
    public boolean holdsNative() {
        return pcre != null;
    }

    /** Trims oversized idle PCRE2 native subject buffers and replacement pools between requests. */
    public void trimIdlePcre() {
        if (pcre != null) {
            pcre.trimIdle();
        }
    }

    /** Native subject/scratch buffer bytes currently held by this request's PCRE2 engine (0 if unused/closed). */
    public long pcreNativeSubjectBytes() {
        return pcre == null ? 0L : pcre.nativeSubjectBytes();
    }

    /**
     * Whether the request holds an OS or native handle a snapshot must not outlive (an open stream, a connection, a
     * cURL handle): B1's freezePureData refuses then.
     */
    public boolean holdsHandles() {
        boolean open = false;
        // W3-3b: each extension ORs its open handles below its marker (keep the markers)
        // W3-3b holdsHandles serialize

        // W3-3b holdsHandles date

        // W3-3b holdsHandles files
        open |= files.holdsHandles();

        // W3-3b holdsHandles mysqli
        open |= mysqli.holdsHandles();

        // W3-3b holdsHandles curl
        open |= curl.holdsHandles();

        // W3-3b holdsHandles misc

        // W3-3b holdsHandles random

        // W3-3b holdsHandles xml
        open |= libxml.holdsHandles();


        return open;
    }

    /** Frees the native memory and closes the OS handles this request holds (idempotent). */
    @Override
    public void close() {
        // W3-3b: each extension closes its handles below its marker (keep the markers)
        // W3-3b close serialize

        // W3-3b close date

        // W3-3b close files
        files.close();

        // W3-3b close mysqli
        mysqli.close();

        // W3-3b close curl
        curl.close();

        // W3-3b close misc

        // W3-3b close random

        // W3-3b close xml
        libxml.close();


        PcreCore engine = pcre;
        if (engine != null) {
            pcre = null;
            engine.close();
        }
    }
}
