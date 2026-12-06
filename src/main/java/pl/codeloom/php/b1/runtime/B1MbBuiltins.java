package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.Ascii;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.MbConvert;
import pl.codeloom.php.core.MbCore;

/**
 * ext/mbstring's UTF-8 (and ASCII) functions on B1: zend_parse_parameters here, the shared core's {@link MbCore}
 * (Truffle PHP's too) decodes; an omitted $encoding is the request's mb_internal_encoding() (CoreState). An encoding
 * the core doesn't model stops B1.
 */
final class B1MbBuiltins extends B1Module {
    private static final int CHECK_ENCODING = 0, SUBSTR = 1, STRLEN = 2, STRTOLOWER = 3, STRTOUPPER = 4, SCRUB = 5,
            ORD = 6, CHR = 7, INTERNAL_ENCODING = 8, SUBSTITUTE_CHARACTER = 9, CONVERT_ENCODING = 10, ICONV = 11;

    static void register(B1BuiltinRegistry.Builder b) {
        B1MbBuiltins m = new B1MbBuiltins();
        b.add("mb_check_encoding", m, CHECK_ENCODING);
        b.add("mb_substr", m, SUBSTR);
        b.add("mb_strlen", m, STRLEN);
        b.add("mb_strtolower", m, STRTOLOWER);
        b.add("mb_strtoupper", m, STRTOUPPER);
        b.add("mb_scrub", m, SCRUB);
        b.add("mb_ord", m, ORD);
        b.add("mb_chr", m, CHR);
        b.add("mb_internal_encoding", m, INTERNAL_ENCODING);
        b.add("mb_substitute_character", m, SUBSTITUTE_CHARACTER);
        b.add("mb_convert_encoding", m, CONVERT_ENCODING);
        b.add("iconv", m, ICONV);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        CoreState state = state(ctx).core;
        switch (fn.id) {
            case CHECK_ENCODING: {
                if (!has(args, 0) || args[0] == null) throw ctx.unsupported("mb_check_encoding() of the request's input");
                Object value = args[0];
                if (!(value instanceof B1Array)) value = text(str(ctx, fn, value, 0));
                return MbCore.checkEncoding(host(ctx), value, encoding(ctx, fn, args, 1));
            }
            case SUBSTR: {
                byte[] s = str(ctx, fn, args[0], 0);
                long start = lng(ctx, fn, args[1], 1);
                Long length = nullableLng(ctx, fn, args, 2);
                int[] range = MbCore.substrRange(s, start, length, encoding(ctx, fn, args, 3));
                if (range[0] == 0 && range[1] == s.length) return text(args[0], s, s);
                return text(java.util.Arrays.copyOfRange(s, range[0], range[1]));
            }
            case STRLEN: return MbCore.strlen(str(ctx, fn, args[0], 0), encoding(ctx, fn, args, 1));
            case STRTOLOWER, STRTOUPPER: return text(MbCore.changeCase(state, str(ctx, fn, args[0], 0),
                    encoding(ctx, fn, args, 1), fn.id == STRTOUPPER));
            case SCRUB: return text(MbCore.scrub(state, str(ctx, fn, args[0], 0), encoding(ctx, fn, args, 1)));
            case ORD: return MbCore.ord(host(ctx), str(ctx, fn, args[0], 0), encoding(ctx, fn, args, 1));
            case CHR: {
                byte[] character = MbCore.chr(lng(ctx, fn, args[0], 0), encoding(ctx, fn, args, 1));
                return character == null ? Boolean.FALSE : text(character);
            }
            case INTERNAL_ENCODING: {
                if (!has(args, 0) || args[0] == null) return ascii(state.mbInternalEncoding);
                // the request's default for every $encoding from now on
                state.mbInternalEncoding = encoding(ctx, fn, args, 0);
                return Boolean.TRUE;
            }
            case SUBSTITUTE_CHARACTER: {
                if (!has(args, 0) || args[0] == null) {
                    Object current = MbCore.substitute(state);
                    return current == null ? ascii("none") : current;
                }
                Object value = args[0];
                if (value instanceof B1Bytes || value instanceof String) {
                    String name = Ascii.lower(new String(B1Bytes.bytes(value), java.nio.charset.StandardCharsets.ISO_8859_1));
                    if (!name.equals("none")) throw ctx.unsupported("mb_substitute_character(\"" + name + "\")");
                    state.mbSubstitute = -1;
                    return Boolean.TRUE;
                }
                MbCore.substitute(host(ctx), state, lng(ctx, fn, value, 0));
                return Boolean.TRUE;
            }
            case CONVERT_ENCODING: {
                // zend_parse_parameters: array|string, string, array|string|null
                Object input = args[0] instanceof B1Ref r ? r.get() : args[0];
                Object source = input instanceof B1Array ? input
                        : CoreArgs.string(host(ctx), input, fn.name, 1, fn.paramName(0), "array|string");
                byte[] to = str(ctx, fn, args[1], 1);
                Object from = null;
                if (has(args, 2)) {
                    Object raw = args[2] instanceof B1Ref r ? r.get() : args[2];
                    if (raw != null) {
                        from = raw instanceof B1Array ? raw
                                : CoreArgs.string(host(ctx), raw, fn.name, 3, fn.paramName(2), "array|string|null");
                    }
                }
                Object result = MbConvert.convert(host(ctx), state, source, to, from);
                if (result instanceof byte[] converted) return text(input, (byte[]) source, converted);
                return result == null ? Boolean.FALSE : result;
            }
            case ICONV: {
                String fromEnc = new String(str(ctx, fn, args[0], 0), java.nio.charset.StandardCharsets.ISO_8859_1);
                String toEnc = new String(str(ctx, fn, args[1], 1), java.nio.charset.StandardCharsets.ISO_8859_1);
                byte[] input = str(ctx, fn, args[2], 2);
                byte[] converted = pl.codeloom.php.core.IconvCore.iconv(host(ctx), fromEnc, toEnc, input);
                return converted == null ? Boolean.FALSE : text(args[2], input, converted);
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** The ?string $encoding argument, normalized; null (or not passed) is mb_internal_encoding()'s. */
    private static String encoding(B1RequestContext ctx, B1Builtin fn, Object[] args, int index) {
        byte[] name = nullableStr(ctx, fn, args, index);
        if (name == null) return state(ctx).core.mbInternalEncoding;
        String upper = new String(name, java.nio.charset.StandardCharsets.ISO_8859_1).toUpperCase(java.util.Locale.ROOT);
        String encoding = MbCore.encoding(upper);
        if (encoding == null) throw ctx.unsupported("mbstring encoding " + upper);
        // php_mb_get_encoding remembers the name (mb_internal_encoding() looks names up directly)
        if (fn.id != INTERNAL_ENCODING) MbConvert.remember(state(ctx).core, name);
        return encoding;
    }
}
