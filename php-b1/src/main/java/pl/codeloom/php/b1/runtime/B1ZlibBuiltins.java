package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.ZlibCore;
import pl.codeloom.php.core.ZlibDeflate;

import java.util.List;

/**
 * ext/zlib on B1 (W5-7): zend_parse_parameters here, the compression in the shared core ({@link ZlibCore}). The
 * gz* stream functions that php-src declares as aliases of the file functions (gzread is fread, ...) are those
 * builtins under their own names. gzopen, gzfile, readgzfile (the compress.zlib stream) and ob_gzhandler (output
 * compression) decline. DeflateContext and InflateContext are final internal classes whose state is the stream.
 */
final class B1ZlibBuiltins extends B1Module {
    private static final int ENCODE_RAW = 1, ENCODE_GZIP = 2, ENCODE_DEFLATE = 3, ENCODE = 4, DECODE_RAW = 5,
            DECODE_GZIP = 6, DECODE_DEFLATE = 7, DECODE = 8, DEFLATE_INIT = 9, DEFLATE_ADD = 10, INFLATE_INIT = 11,
            INFLATE_ADD = 12, INFLATE_STATUS = 13, INFLATE_READ_LEN = 14, CODING_TYPE = 15, DECLINED = 16;

    /** php-src's aliases of the file functions (ZEND_FALIAS): alias, target. */
    private static final List<String> ALIASES = List.of("gzwrite", "fwrite", "gzputs", "fwrite", "gzrewind", "rewind",
            "gzclose", "fclose", "gzeof", "feof", "gzgetc", "fgetc", "gzpassthru", "fpassthru", "gzseek", "fseek",
            "gztell", "ftell", "gzread", "fread", "gzgets", "fgets");

    static void register(B1BuiltinRegistry.Builder b) {
        B1ZlibBuiltins m = new B1ZlibBuiltins();
        b.add("gzdeflate", m, ENCODE_RAW);
        b.add("gzencode", m, ENCODE_GZIP);
        b.add("gzcompress", m, ENCODE_DEFLATE);
        b.add("zlib_encode", m, ENCODE);
        b.add("gzinflate", m, DECODE_RAW);
        b.add("gzdecode", m, DECODE_GZIP);
        b.add("gzuncompress", m, DECODE_DEFLATE);
        b.add("zlib_decode", m, DECODE);
        b.add("deflate_init", m, DEFLATE_INIT);
        b.add("deflate_add", m, DEFLATE_ADD);
        b.add("inflate_init", m, INFLATE_INIT);
        b.add("inflate_add", m, INFLATE_ADD);
        b.add("inflate_get_status", m, INFLATE_STATUS);
        b.add("inflate_get_read_len", m, INFLATE_READ_LEN);
        b.add("zlib_get_coding_type", m, CODING_TYPE);
        for (String name : new String[] {"gzopen", "gzfile", "readgzfile", "ob_gzhandler"}) b.add(name, m, DECLINED);
        for (int i = 0; i < ALIASES.size(); i += 2) B1StreamBuiltins.registerAlias(b, ALIASES.get(i), ALIASES.get(i + 1));
        b.addClass("DeflateContext", () -> B1BuiltinRegistry.internalClass("DeflateContext",
                "Cannot directly construct DeflateContext, use deflate_init() instead", List.of()));
        b.addClass("InflateContext", () -> B1BuiltinRegistry.internalClass("InflateContext",
                "Cannot directly construct InflateContext, use inflate_init() instead", List.of()));
    }

    @Override
    protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (fn.id == DECLINED) throw ctx.unsupported(fn.name + "()");
        if (fn.id == CODING_TYPE) {
            // zlib.output_compression is off and ob_gzhandler declines: no output compression coding is ever chosen
            return Boolean.FALSE;
        }
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = dispatch(ctx, fn, args);
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    private static Object dispatch(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case ENCODE_RAW:
            case ENCODE_GZIP:
            case ENCODE_DEFLATE:
            case ENCODE: {
                // "S|ll" (data, level, encoding), zlib_encode "Sl|l" (data, encoding, level)
                byte[] data = str(ctx, fn, args[0], 0);
                boolean named = fn.id != ENCODE;
                long level, encoding;
                if (named) {
                    level = lng(ctx, fn, args, 1, -1);
                    encoding = lng(ctx, fn, args, 2, fn.id == ENCODE_RAW ? ZlibCore.ENCODING_RAW
                            : fn.id == ENCODE_GZIP ? ZlibCore.ENCODING_GZIP : ZlibCore.ENCODING_DEFLATE);
                } else {
                    encoding = lng(ctx, fn, args[1], 1);
                    level = lng(ctx, fn, args, 2, -1);
                }
                if (level < -1 || level > 9) throw valueError(ctx, fn, named ? 1 : 2, "must be between -1 and 9");
                if (encoding != ZlibCore.ENCODING_RAW && encoding != ZlibCore.ENCODING_GZIP
                        && encoding != ZlibCore.ENCODING_DEFLATE) {
                    throw valueError(ctx, fn, named ? 2 : 1,
                            "must be one of ZLIB_ENCODING_RAW, ZLIB_ENCODING_GZIP, or ZLIB_ENCODING_DEFLATE");
                }
                byte[] out = ZlibCore.encode(host, fn.name, data, (int) encoding, (int) level);
                return out == null ? Boolean.FALSE : text(out);
            }
            case DECODE_RAW:
            case DECODE_GZIP:
            case DECODE_DEFLATE:
            case DECODE: {
                byte[] data = str(ctx, fn, args[0], 0);
                long max = lng(ctx, fn, args, 1, 0);
                if (max < 0) throw valueError(ctx, fn, 1, "must be greater than or equal to 0");
                int encoding = fn.id == DECODE_RAW ? ZlibCore.ENCODING_RAW : fn.id == DECODE_GZIP
                        ? ZlibCore.ENCODING_GZIP : fn.id == DECODE_DEFLATE ? ZlibCore.ENCODING_DEFLATE
                        : ZlibCore.ENCODING_ANY;
                byte[] out = ZlibCore.decode(host, fn.name, data, encoding, max);
                return out == null ? Boolean.FALSE : text(out);
            }
            case DEFLATE_INIT: {
                long encoding = lng(ctx, fn, args[0], 0);
                Object options = has(args, 1) ? options(ctx, fn, args[1]) : null;
                ZlibDeflate z = ZlibCore.deflateInit(host, fn.name, encoding, options);
                return z == null ? Boolean.FALSE : host.newInternalObject("DeflateContext", z);
            }
            case DEFLATE_ADD: {
                ZlibDeflate z = host.internal(args[0]) instanceof ZlibDeflate d ? d : null;
                if (z == null) throw typeError(ctx, fn, 0, "DeflateContext", args[0]);
                byte[] data = str(ctx, fn, args[1], 1);
                long flush = lng(ctx, fn, args, 2, ZlibCore.SYNC_FLUSH);
                byte[] out = ZlibCore.deflateAdd(host, fn.name, z, data, flush);
                return out == null ? Boolean.FALSE : text(out);
            }
            case INFLATE_INIT: {
                long encoding = lng(ctx, fn, args[0], 0);
                Object options = has(args, 1) ? options(ctx, fn, args[1]) : null;
                return host.newInternalObject("InflateContext", ZlibCore.inflateInit(host, fn.name, encoding, options));
            }
            case INFLATE_ADD: {
                ZlibCore.InflateState state = inflateState(ctx, fn, args[0]);
                byte[] data = str(ctx, fn, args[1], 1);
                long flush = lng(ctx, fn, args, 2, ZlibCore.SYNC_FLUSH);
                byte[] out = ZlibCore.inflateAdd(host, fn.name, state, data, flush);
                return out == null ? Boolean.FALSE : text(out);
            }
            case INFLATE_STATUS:
                return inflateState(ctx, fn, args[0]).status();
            case INFLATE_READ_LEN:
                return inflateState(ctx, fn, args[0]).readLength();
            default:
                throw new IllegalStateException(fn.name);
        }
    }

    /** "O" with InflateContext. */
    private static ZlibCore.InflateState inflateState(B1RequestContext ctx, B1Builtin fn, Object value) {
        if (host(ctx).internal(value) instanceof ZlibCore.InflateState state) return state;
        throw typeError(ctx, fn, 0, "InflateContext", value);
    }

    /** "H": an array, or an object (its property table). */
    private static Object options(B1RequestContext ctx, B1Builtin fn, Object value) {
        if (value instanceof B1Array || value instanceof B1Object || value instanceof B1Closure) return value;
        throw typeError(ctx, fn, 1, "array", value);
    }
}
