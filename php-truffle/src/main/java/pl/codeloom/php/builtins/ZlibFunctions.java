package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.ZlibCore;
import pl.codeloom.php.core.ZlibDeflate;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpClass;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpObject;
import pl.codeloom.php.runtime.Str;

/**
 * ext/zlib on Truffle PHP (W5-8a): zend_parse_parameters here, the compression in the shared core
 * ({@link ZlibCore}, {@link ZlibDeflate}, {@link pl.codeloom.php.core.ZlibInflate}), the code B1 runs. DeflateContext
 * and InflateContext are final internal classes whose internal is the stream; an InflateContext's JDK Inflater is
 * ended when the object is freed (Refcount.closeInternal), else by the JDK's own cleaner. gzopen, gzfile, readgzfile
 * (the compress.zlib stream) and ob_gzhandler (output compression) are not supported. php-src's gz* aliases of the
 * file functions (gzread is fread, ...) run those functions' bodies ({@link Registry#alias}).
 */
final class ZlibFunctions {
    private ZlibFunctions() {
    }

    static final String DEFLATE_CONTEXT = "DeflateContext";
    static final String INFLATE_CONTEXT = "InflateContext";

    /** php-src's aliases of the file functions (ZEND_FALIAS), alias then target: they work on any stream. */
    private static final String[] ALIASES = {"gzwrite", "fwrite", "gzputs", "fwrite", "gzrewind", "rewind",
        "gzclose", "fclose", "gzeof", "feof", "gzgetc", "fgetc", "gzpassthru", "fpassthru", "gzseek", "fseek",
        "gztell", "ftell", "gzread", "fread", "gzgets", "fgets"};

    static void register(Registry r) {
        r.fnArginfo("gzdeflate", (context, a) -> encode(context, a, "gzdeflate", ZlibCore.ENCODING_RAW));
        r.fnArginfo("gzencode", (context, a) -> encode(context, a, "gzencode", ZlibCore.ENCODING_GZIP));
        r.fnArginfo("gzcompress", (context, a) -> encode(context, a, "gzcompress", ZlibCore.ENCODING_DEFLATE));
        r.fnArginfo("zlib_encode", (context, a) -> encode(context, a, "zlib_encode", 0));
        r.fnArginfo("gzinflate", (context, a) -> decode(context, a, "gzinflate", ZlibCore.ENCODING_RAW));
        r.fnArginfo("gzdecode", (context, a) -> decode(context, a, "gzdecode", ZlibCore.ENCODING_GZIP));
        r.fnArginfo("gzuncompress", (context, a) -> decode(context, a, "gzuncompress", ZlibCore.ENCODING_DEFLATE));
        r.fnArginfo("zlib_decode", (context, a) -> decode(context, a, "zlib_decode", ZlibCore.ENCODING_ANY));
        r.fnArginfo("deflate_init", ZlibFunctions::deflateInit);
        r.fnArginfo("deflate_add", ZlibFunctions::deflateAdd);
        r.fnArginfo("inflate_init", ZlibFunctions::inflateInit);
        r.fnArginfo("inflate_add", ZlibFunctions::inflateAdd);
        r.fnArginfo("inflate_get_status", (context, a) -> inflateState(context, a, "inflate_get_status").status());
        r.fnArginfo("inflate_get_read_len",
                (context, a) -> inflateState(context, a, "inflate_get_read_len").readLength());
        // zlib.output_compression can't be turned on and ob_gzhandler isn't there: no output coding is ever chosen
        r.fnArginfo("zlib_get_coding_type", (context, a) -> Boolean.FALSE);
        for (int i = 0; i < ALIASES.length; i += 2) {
            r.alias(ALIASES[i], ALIASES[i + 1]);
        }
        for (String name : new String[] {"gzopen", "gzfile", "readgzfile", "ob_gzhandler"}) {
            r.fn(name, a -> {
                throw new PhpError(name + "() is not supported");
            });
        }
    }

    /** MINIT's classes: final, not constructible with new, not cloneable, comparable or serializable. */
    static void declareClasses(PhpContext context) {
        internalClass(context, DEFLATE_CONTEXT, "Cannot directly construct DeflateContext, use deflate_init() instead");
        internalClass(context, INFLATE_CONTEXT, "Cannot directly construct InflateContext, use inflate_init() instead");
    }

    /** A final internal class whose objects only a function makes (zlib's and openssl's handle classes). */
    static PhpClass internalClass(PhpContext context, String name, String constructError) {
        PhpClass phpClass = new PhpClass(name, null, false, false, context.getLanguage().rootShape(), name);
        phpClass.setHandlers(new PhpClass.ObjectHandlers(constructError, null, true, false, true, true));
        context.declareClass(phpClass);
        return phpClass;
    }

    // ---- encoding and decoding ----

    /**
     * gzdeflate/gzencode/gzcompress "S|ll" (data, level, encoding) and zlib_encode "Sl|l" (data, encoding, level);
     * encoding is 0 for zlib_encode, whose encoding is an argument.
     */
    @TruffleBoundary
    private static Object encode(PhpContext context, Object[] a, String function, int fixed) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] data = CoreArgs.string(host, Args.get(a, 0), function, 1, "data");
        boolean named = fixed != 0;
        long level;
        long encoding;
        if (named) {
            level = Args.has(a, 1) ? CoreArgs.integer(host, Args.get(a, 1), function, 2, "level") : -1;
            encoding = Args.has(a, 2) ? CoreArgs.integer(host, Args.get(a, 2), function, 3, "encoding") : fixed;
        } else {
            encoding = CoreArgs.integer(host, Args.get(a, 1), function, 2, "encoding");
            level = Args.has(a, 2) ? CoreArgs.integer(host, Args.get(a, 2), function, 3, "level") : -1;
        }
        if (level < -1 || level > 9) {
            throw CoreArgs.valueError(host, function, named ? 2 : 3, "level", "must be between -1 and 9");
        }
        if (encoding != ZlibCore.ENCODING_RAW && encoding != ZlibCore.ENCODING_GZIP
                && encoding != ZlibCore.ENCODING_DEFLATE) {
            throw CoreArgs.valueError(host, function, named ? 3 : 2, "encoding",
                    "must be one of ZLIB_ENCODING_RAW, ZLIB_ENCODING_GZIP, or ZLIB_ENCODING_DEFLATE");
        }
        try {
            return string(ZlibCore.encode(host, function, data, (int) encoding, (int) level));
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    /** gzinflate/gzdecode/gzuncompress/zlib_decode "S|l" (data, max_length). */
    @TruffleBoundary
    private static Object decode(PhpContext context, Object[] a, String function, int encoding) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] data = CoreArgs.string(host, Args.get(a, 0), function, 1, "data");
        long max = Args.has(a, 1) ? CoreArgs.integer(host, Args.get(a, 1), function, 2, "max_length") : 0;
        if (max < 0) {
            throw CoreArgs.valueError(host, function, 2, "max_length", "must be greater than or equal to 0");
        }
        try {
            return string(ZlibCore.decode(host, function, data, encoding, max));
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    // ---- incremental streams ----

    /** deflate_init "l|H" (encoding, options). */
    @TruffleBoundary
    private static Object deflateInit(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        long encoding = CoreArgs.integer(host, Args.get(a, 0), "deflate_init", 1, "encoding");
        Object options = options(host, a, "deflate_init");
        ZlibDeflate z;
        try {
            z = ZlibCore.deflateInit(host, "deflate_init", encoding, options);
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
        return z == null ? Boolean.FALSE : host.newInternalObject(DEFLATE_CONTEXT, z);
    }

    /** deflate_add "OS|l" (context, data, flush_mode). */
    @TruffleBoundary
    private static Object deflateAdd(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        Object value = Args.get(a, 0);
        if (!(host.internal(value) instanceof ZlibDeflate z)) {
            throw CoreArgs.typeError(host, "deflate_add", 1, "context", DEFLATE_CONTEXT, value);
        }
        byte[] data = CoreArgs.string(host, Args.get(a, 1), "deflate_add", 2, "data");
        long flush = Args.has(a, 2) ? CoreArgs.integer(host, Args.get(a, 2), "deflate_add", 3, "flush_mode")
                : ZlibCore.SYNC_FLUSH;
        try {
            return string(ZlibCore.deflateAdd(host, "deflate_add", z, data, flush));
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    /** inflate_init "l|H" (encoding, options). */
    @TruffleBoundary
    private static Object inflateInit(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        long encoding = CoreArgs.integer(host, Args.get(a, 0), "inflate_init", 1, "encoding");
        Object options = options(host, a, "inflate_init");
        try {
            return host.newInternalObject(INFLATE_CONTEXT, ZlibCore.inflateInit(host, "inflate_init", encoding,
                    options));
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    /** inflate_add "OS|l" (context, data, flush_mode). */
    @TruffleBoundary
    private static Object inflateAdd(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        ZlibCore.InflateState state = inflateState(context, a, "inflate_add");
        byte[] data = CoreArgs.string(host, Args.get(a, 1), "inflate_add", 2, "data");
        long flush = Args.has(a, 2) ? CoreArgs.integer(host, Args.get(a, 2), "inflate_add", 3, "flush_mode")
                : ZlibCore.SYNC_FLUSH;
        try {
            return string(ZlibCore.inflateAdd(host, "inflate_add", state, data, flush));
        } catch (UnsupportedOperationException e) {
            throw unsupported(e);
        }
    }

    /** "O" with InflateContext. */
    private static ZlibCore.InflateState inflateState(PhpContext context, Object[] a, String function) {
        Object value = Args.get(a, 0);
        if (value instanceof PhpObject object && object.getInternal() instanceof ZlibCore.InflateState state) {
            return state;
        }
        throw CoreArgs.typeError(TruffleCoreHost.of(context), function, 1, "context", INFLATE_CONTEXT, value);
    }

    /** "H": an array, or an object (whose property table the core reads); omitted is none. */
    private static Object options(TruffleCoreHost host, Object[] a, String function) {
        if (!Args.has(a, 1)) {
            return null;
        }
        Object value = Args.get(a, 1);
        if (value instanceof PhpArray || host.isObject(value)) {
            return value;
        }
        throw CoreArgs.typeError(host, function, 2, "options", "array", value);
    }

    private static Object string(byte[] bytes) {
        return bytes == null ? Boolean.FALSE : Str.of(bytes);
    }

    /** What the core declines (ZlibCore's unmodeled cases): Truffle PHP's not-supported Error. */
    static PhpError unsupported(UnsupportedOperationException e) {
        return new PhpError(e.getMessage() + " is not supported");
    }
}
