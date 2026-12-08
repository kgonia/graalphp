package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.SprintfCore;

import pl.codeloom.php.core.EncodingCore;
import pl.codeloom.php.core.StringCore;
import pl.codeloom.php.core.VersionCompare;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * ext/standard's string functions on B1: zend_parse_parameters through the shared CoreArgs, the bodies the shared
 * StringCore and EncodingCore (Truffle's StringFunctions runs the same ones). The implode family keeps B1's own
 * frameless entries, and str_replace of one string its B1Bytes fast path (both are B1Builtins intrinsics' slow
 * paths too).
 */
final class B1StringBuiltins extends B1Module {
    private static final int STRLEN = 0, STRTOLOWER = 1, STRTOUPPER = 2, UCFIRST = 3, LCFIRST = 4, UCWORDS = 5,
            TRIM = 6, LTRIM = 7, RTRIM = 8, CHOP = 9, STR_REPLACE = 10, STR_IREPLACE = 11, STR_REPEAT = 12,
            IMPLODE = 13, JOIN = 14, SUBSTR = 15, STRPOS = 16, STRIPOS = 17, STRRPOS = 18, STRRIPOS = 19,
            STR_CONTAINS = 20, STR_STARTS_WITH = 21, STR_ENDS_WITH = 22, STRSTR = 23, STRISTR = 24, STRCHR = 25,
            STRRCHR = 26, EXPLODE = 27, STR_SPLIT = 28, STR_PAD = 29, STRTR = 30, SUBSTR_REPLACE = 31,
            SUBSTR_COUNT = 32, SUBSTR_COMPARE = 33, STRCMP = 34, STRCASECMP = 35, STRNCMP = 36, STRNCASECMP = 37,
            STRNATCMP = 38, STRNATCASECMP = 39, STRSPN = 40, STRCSPN = 41, STRPBRK = 42, STRREV = 43, NL2BR = 44,
            WORDWRAP = 45, CHUNK_SPLIT = 46, ADDSLASHES = 47, STRIPSLASHES = 48, ADDCSLASHES = 49,
            STRIPCSLASHES = 50, QUOTEMETA = 51, ORD = 52, CHR = 53, NUMBER_FORMAT = 54, URLENCODE = 55,
            URLDECODE = 56, RAWURLENCODE = 57, RAWURLDECODE = 58, BASE64_ENCODE = 59, BASE64_DECODE = 60,
            MD5 = 61, SHA1 = 62, HASH = 63, HASH_HMAC = 64, HASH_EQUALS = 65, CRC32 = 66, BIN2HEX = 67,
            HEX2BIN = 68, VERSION_COMPARE = 69, DIRNAME = 70, BASENAME = 71, PATHINFO = 72, SPRINTF = 73,
            VSPRINTF = 74, LEVENSHTEIN = 75, SIMILAR_TEXT = 76, CTYPE = 77, LOCALECONV = 78;

    private static final String[] CTYPES = {"digit", "alpha", "alnum", "space", "xdigit", "upper", "lower", "punct",
        "print", "graph", "cntrl"};

    private static final Object[] NO_VALUES = {};

    static void register(B1BuiltinRegistry.Builder b) {
        B1StringBuiltins m = new B1StringBuiltins();
        b.add("strlen", m, STRLEN, B1BuiltinRegistry.INTRINSIC);
        b.add("strtolower", m, STRTOLOWER);
        b.add("strtoupper", m, STRTOUPPER);
        b.add("ucfirst", m, UCFIRST, B1BuiltinRegistry.INTRINSIC);
        b.add("lcfirst", m, LCFIRST);
        b.add("ucwords", m, UCWORDS);
        b.add("trim", m, TRIM, B1BuiltinRegistry.INTRINSIC);
        b.add("ltrim", m, LTRIM);
        b.add("rtrim", m, RTRIM);
        b.add("chop", m, CHOP);
        b.add("str_replace", m, STR_REPLACE, B1BuiltinRegistry.INTRINSIC);
        b.add("str_ireplace", m, STR_IREPLACE);
        b.add("str_repeat", m, STR_REPEAT);
        b.add("implode", m, IMPLODE);
        b.add("join", m, JOIN);
        b.add("substr", m, SUBSTR);
        b.add("strpos", m, STRPOS);
        b.add("stripos", m, STRIPOS);
        b.add("strrpos", m, STRRPOS);
        b.add("strripos", m, STRRIPOS);
        b.add("str_contains", m, STR_CONTAINS);
        b.add("str_starts_with", m, STR_STARTS_WITH);
        b.add("str_ends_with", m, STR_ENDS_WITH);
        b.add("strstr", m, STRSTR);
        b.add("stristr", m, STRISTR);
        b.add("strchr", m, STRCHR);
        b.add("strrchr", m, STRRCHR);
        b.add("explode", m, EXPLODE);
        b.add("str_split", m, STR_SPLIT);
        b.add("str_pad", m, STR_PAD);
        b.add("strtr", m, STRTR);
        b.add("substr_replace", m, SUBSTR_REPLACE);
        b.add("substr_count", m, SUBSTR_COUNT);
        b.add("substr_compare", m, SUBSTR_COMPARE);
        b.add("strcmp", m, STRCMP);
        b.add("strcasecmp", m, STRCASECMP);
        b.add("strncmp", m, STRNCMP);
        b.add("strncasecmp", m, STRNCASECMP);
        b.add("strnatcmp", m, STRNATCMP);
        b.add("strnatcasecmp", m, STRNATCASECMP);
        b.add("strspn", m, STRSPN);
        b.add("strcspn", m, STRCSPN);
        b.add("strpbrk", m, STRPBRK);
        b.add("strrev", m, STRREV);
        b.add("nl2br", m, NL2BR);
        b.add("wordwrap", m, WORDWRAP);
        b.add("chunk_split", m, CHUNK_SPLIT);
        b.add("addslashes", m, ADDSLASHES);
        b.add("stripslashes", m, STRIPSLASHES);
        b.add("addcslashes", m, ADDCSLASHES);
        b.add("stripcslashes", m, STRIPCSLASHES);
        b.add("quotemeta", m, QUOTEMETA);
        b.add("ord", m, ORD);
        b.add("chr", m, CHR);
        b.add("number_format", m, NUMBER_FORMAT);
        b.add("urlencode", m, URLENCODE);
        b.add("urldecode", m, URLDECODE);
        b.add("rawurlencode", m, RAWURLENCODE);
        b.add("rawurldecode", m, RAWURLDECODE);
        b.add("base64_encode", m, BASE64_ENCODE);
        b.add("base64_decode", m, BASE64_DECODE);
        b.add("md5", m, MD5);
        b.add("sha1", m, SHA1);
        b.add("hash", m, HASH);
        b.add("hash_hmac", m, HASH_HMAC);
        b.add("hash_equals", m, HASH_EQUALS);
        b.add("crc32", m, CRC32);
        b.add("bin2hex", m, BIN2HEX);
        b.add("hex2bin", m, HEX2BIN);
        b.add("version_compare", m, VERSION_COMPARE);
        b.add("dirname", m, DIRNAME);
        b.add("basename", m, BASENAME);
        b.add("pathinfo", m, PATHINFO);
        b.add("sprintf", m, SPRINTF);
        b.add("vsprintf", m, VSPRINTF);
        b.add("levenshtein", m, LEVENSHTEIN);
        b.add("similar_text", m, SIMILAR_TEXT);
        b.add("localeconv", m, LOCALECONV);
        for (int i = 0; i < CTYPES.length; i++) b.add("ctype_" + CTYPES[i], m, CTYPE + 100 + i);
    }

    // ------------------------------------------------------------------ fast entries

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        switch (fn.id) {
            case STRLEN: return (long) str(ctx, fn, a, 0).length;
            case STRTOLOWER: { byte[] v = str(ctx, fn, a, 0); return text(a, v, StringCore.lower(v)); }
            case STRTOUPPER: { byte[] v = str(ctx, fn, a, 0); return text(a, v, StringCore.upper(v)); }
            case UCFIRST: { byte[] v = str(ctx, fn, a, 0); return text(a, v, StringCore.caseFirst(v, true)); }
            case LCFIRST: { byte[] v = str(ctx, fn, a, 0); return text(a, v, StringCore.caseFirst(v, false)); }
            case TRIM: { byte[] v = str(ctx, fn, a, 0); return text(a, v, StringCore.trim(host(ctx), v, null, 3)); }
            case LTRIM: { byte[] v = str(ctx, fn, a, 0); return text(a, v, StringCore.trim(host(ctx), v, null, 1)); }
            case RTRIM, CHOP: { byte[] v = str(ctx, fn, a, 0); return text(a, v, StringCore.trim(host(ctx), v, null, 2)); }
            case IMPLODE, JOIN: return implode(ctx, fn, a, B1Callable.OMITTED);
            case SPRINTF: return text(SprintfCore.format(host(ctx), str(ctx, fn, a, 0), NO_VALUES, 1));
            default: return run(ctx, fn, new Object[] {a});
        }
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        switch (fn.id) {
            case STRPOS, STRIPOS: {
                int i = StringCore.strpos(host(ctx), str(ctx, fn, a, 0), str(ctx, fn, b, 1), 0, fn.id == STRIPOS);
                return i < 0 ? (Object) Boolean.FALSE : (Object) (long) i;
            }
            case STR_CONTAINS: return StringCore.indexOf(str(ctx, fn, a, 0), str(ctx, fn, b, 1), 0, false) >= 0;
            case STR_STARTS_WITH: return StringCore.startsWith(str(ctx, fn, a, 0), str(ctx, fn, b, 1));
            case STR_ENDS_WITH: return StringCore.endsWith(str(ctx, fn, a, 0), str(ctx, fn, b, 1));
            case IMPLODE, JOIN: return implode(ctx, fn, a, b);
            case SPRINTF: return text(SprintfCore.format(host(ctx), str(ctx, fn, a, 0), new Object[] {b}, 1));
            case STR_REPEAT: return text(StringCore.repeat(host(ctx), str(ctx, fn, a, 0), lng(ctx, fn, b, 1)));
            default: return run(ctx, fn, new Object[] {a, b});
        }
    }

    // Zend's frameless handlers validate a direct implode call in their own order.
    @Override protected Object run3(B1RequestContext ctx, B1Builtin fn, Object a, Object b, Object c) {
        return run(ctx, fn, new Object[] {a, b, c});
    }

    // ------------------------------------------------------------------ everything

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object a = arg(args, 0);
        switch (fn.id) {
            case STRLEN, STRTOLOWER, STRTOUPPER, UCFIRST, LCFIRST:
                return run1(ctx, fn, a);
            case TRIM, LTRIM, RTRIM, CHOP: {
                byte[] v = str(ctx, fn, a, 0);
                byte[] list = has(args, 1) ? str(ctx, fn, args[1], 1) : null;
                int mode = fn.id == TRIM ? 3 : fn.id == LTRIM ? 1 : 2;
                return text(a, v, StringCore.trim(host(ctx), v, list, mode));
            }
            case UCWORDS: {
                byte[] v = str(ctx, fn, a, 0);
                return text(a, v, StringCore.ucwords(host(ctx), v, str(ctx, fn, args, 1, DELIMITERS)));
            }
            case STR_REPLACE, STR_IREPLACE: return replace(ctx, fn, args, fn.id == STR_IREPLACE);
            case STR_REPEAT: return run2(ctx, fn, a, args[1]);
            case IMPLODE, JOIN: return implode(ctx, fn, a, has(args, 1) ? args[1] : B1Callable.OMITTED);
            case SUBSTR: {
                byte[] v = str(ctx, fn, a, 0);
                return text(a, v, StringCore.substr(v, lng(ctx, fn, args[1], 1), nullableLng(ctx, fn, args, 2)));
            }
            case STRPOS, STRIPOS, STRRPOS, STRRIPOS: {
                byte[] h = str(ctx, fn, a, 0), n = str(ctx, fn, args[1], 1);
                long offset = lng(ctx, fn, args, 2, 0);
                int i = fn.id <= STRIPOS ? StringCore.strpos(host(ctx), h, n, offset, fn.id == STRIPOS)
                        : StringCore.strrpos(host(ctx), h, n, offset, fn.id == STRRIPOS);
                return i < 0 ? (Object) Boolean.FALSE : (Object) (long) i;
            }
            case STR_CONTAINS, STR_STARTS_WITH, STR_ENDS_WITH: return run2(ctx, fn, a, args[1]);
            case STRSTR, STRISTR, STRCHR: {
                byte[] h = str(ctx, fn, a, 0);
                int i = StringCore.indexOf(h, str(ctx, fn, args[1], 1), 0, fn.id == STRISTR);
                if (i < 0) return Boolean.FALSE;
                return bool(ctx, fn, args, 2, false) ? text(java.util.Arrays.copyOf(h, i))
                        : text(java.util.Arrays.copyOfRange(h, i, h.length));
            }
            case STRRCHR: {
                byte[] h = str(ctx, fn, a, 0);
                int i = StringCore.strrchr(h, str(ctx, fn, args[1], 1));
                if (has(args, 2) && bool(ctx, fn, args[2], 2)) return i < 0 ? Boolean.FALSE : text(java.util.Arrays.copyOf(h, i));
                return i < 0 ? Boolean.FALSE : text(java.util.Arrays.copyOfRange(h, i, h.length));
            }
            case EXPLODE: {
                byte[] sep = str(ctx, fn, a, 0), s = str(ctx, fn, args[1], 1);
                int[] ranges = StringCore.explodeRanges(host(ctx), s, sep, lng(ctx, fn, args, 2, Long.MAX_VALUE));
                B1Array parts = new B1Array(ranges.length / 2);
                for (int i = 0; i < ranges.length; i += 2)
                    parts.append(ctx, text(java.util.Arrays.copyOfRange(s, ranges[i], ranges[i + 1])));
                return parts;
            }
            case STR_SPLIT: {
                byte[] s = str(ctx, fn, a, 0);
                int chunk = StringCore.splitLength(host(ctx), lng(ctx, fn, args, 1, 1));
                B1Array parts = new B1Array(s.length / chunk + 1);
                for (int i = 0; i < s.length; i += chunk)
                    parts.append(ctx, text(java.util.Arrays.copyOfRange(s, i, Math.min(s.length, i + chunk))));
                return parts;
            }
            case STR_PAD: {
                byte[] v = str(ctx, fn, a, 0), pad = str(ctx, fn, args, 2, SPACE);
                long type = lng(ctx, fn, args, 3, 1);
                long length = lng(ctx, fn, args[1], 1);
                StringCore.checkPad(host(ctx), pad, type);
                return text(a, v, StringCore.strPad(v, length, pad, type));
            }
            case STRTR: return strtr(ctx, fn, args);
            case SUBSTR_REPLACE: return substrReplace(ctx, fn, args);
            case SUBSTR_COUNT:
                return StringCore.substrCount(host(ctx), str(ctx, fn, a, 0), str(ctx, fn, args[1], 1),
                        lng(ctx, fn, args, 2, 0), nullableLng(ctx, fn, args, 3));
            case SUBSTR_COMPARE:
                return StringCore.substrCompare(host(ctx), str(ctx, fn, a, 0), str(ctx, fn, args[1], 1),
                        lng(ctx, fn, args[2], 2), nullableLng(ctx, fn, args, 3), bool(ctx, fn, args, 4, false));
            case STRCMP, STRCASECMP:
                return (long) StringCore.compare(str(ctx, fn, a, 0), 0, str(ctx, fn, args[1], 1), Long.MAX_VALUE,
                        fn.id == STRCASECMP);
            case STRNCMP, STRNCASECMP: {
                byte[] x = str(ctx, fn, a, 0), y = str(ctx, fn, args[1], 1);
                long length = StringCore.nonNegative(host(ctx), fn.name, lng(ctx, fn, args[2], 2));
                return (long) StringCore.compare(x, 0, y, length, fn.id == STRNCASECMP);
            }
            case STRNATCMP, STRNATCASECMP:
                return (long) StringCore.naturalCompare(str(ctx, fn, a, 0), str(ctx, fn, args[1], 1), fn.id == STRNATCASECMP);
            case STRSPN, STRCSPN:
                return StringCore.span(str(ctx, fn, a, 0), str(ctx, fn, args[1], 1), lng(ctx, fn, args, 2, 0),
                        nullableLng(ctx, fn, args, 3), fn.id == STRSPN);
            case STRPBRK: {
                byte[] h = str(ctx, fn, a, 0), chars = str(ctx, fn, args[1], 1);
                if (chars.length == 0) throw valueError(ctx, fn, 1, "must be a non-empty string");
                int i = StringCore.strpbrk(h, chars);
                return i < 0 ? Boolean.FALSE : text(java.util.Arrays.copyOfRange(h, i, h.length));
            }
            case STRREV: return text(StringCore.strrev(str(ctx, fn, a, 0)));
            case NL2BR: return text(StringCore.nl2br(str(ctx, fn, a, 0), bool(ctx, fn, args, 1, true)));
            case WORDWRAP:
                return text(StringCore.wordwrap(host(ctx), str(ctx, fn, a, 0), lng(ctx, fn, args, 1, 75),
                        str(ctx, fn, args, 2, NEWLINE), bool(ctx, fn, args, 3, false)));
            case CHUNK_SPLIT:
                return text(StringCore.chunkSplit(host(ctx), str(ctx, fn, a, 0), lng(ctx, fn, args, 1, 76),
                        str(ctx, fn, args, 2, CRLF)));
            case ADDSLASHES: return text(StringCore.addslashes(str(ctx, fn, a, 0)));
            case STRIPSLASHES: return text(StringCore.stripslashes(str(ctx, fn, a, 0)));
            case ADDCSLASHES: {
                byte[] v = str(ctx, fn, a, 0);
                return text(a, v, StringCore.addcslashes(host(ctx), v, str(ctx, fn, args[1], 1)));
            }
            case STRIPCSLASHES: return text(StringCore.stripcslashes(str(ctx, fn, a, 0)));
            case QUOTEMETA: {
                byte[] v = str(ctx, fn, a, 0);
                return v.length == 0 ? text(v) : text(StringCore.quotemeta(v));
            }
            case ORD: { byte[] v = str(ctx, fn, a, 0); return v.length == 0 ? 0L : (long) (v[0] & 0xFF); }
            case CHR: return B1Bytes.single((byte) Math.floorMod(lng(ctx, fn, a, 0), 256));
            case NUMBER_FORMAT: {
                Number number = number(ctx, fn, a, 0);
                long decimals = lng(ctx, fn, args, 1, 0);
                byte[] point = nullableStr(ctx, fn, args, 2), separator = nullableStr(ctx, fn, args, 3);
                return text(StringCore.numberFormat(number, decimals, point == null ? DOT : point,
                        separator == null ? COMMA : separator));
            }
            case URLENCODE, RAWURLENCODE: return text(StringCore.urlencode(str(ctx, fn, a, 0), fn.id == RAWURLENCODE));
            case URLDECODE, RAWURLDECODE: return text(StringCore.urldecode(str(ctx, fn, a, 0), fn.id == URLDECODE));
            case BASE64_ENCODE: return text(EncodingCore.base64Encode(str(ctx, fn, a, 0)));
            case BASE64_DECODE: {
                byte[] decoded = EncodingCore.base64Decode(str(ctx, fn, a, 0), bool(ctx, fn, args, 1, false));
                return decoded == null ? Boolean.FALSE : text(decoded);
            }
            case MD5, SHA1:
                return text(EncodingCore.digest(fn.id == MD5 ? "MD5" : "SHA-1", str(ctx, fn, a, 0), bool(ctx, fn, args, 1, false)));
            case HASH:
                return text(EncodingCore.hash(host(ctx), B1Bytes.of(str(ctx, fn, a, 0)).toString(), str(ctx, fn, args[1], 1),
                        bool(ctx, fn, args, 2, false), has(args, 3) ? args[3] : null));
            case HASH_HMAC:
                return text(EncodingCore.hmac(host(ctx), B1Bytes.of(str(ctx, fn, a, 0)).toString(), str(ctx, fn, args[1], 1),
                        str(ctx, fn, args[2], 2), bool(ctx, fn, args, 3, false)));
            case HASH_EQUALS: {
                if (!(a instanceof B1Bytes || a instanceof String))
                    throw ctx.error("TypeError", "hash_equals(): Argument #1 ($known_string) must be of type string, " + ctx.argumentType(a) + " given");
                if (!(args[1] instanceof B1Bytes || args[1] instanceof String))
                    throw ctx.error("TypeError", "hash_equals(): Argument #2 ($user_string) must be of type string, " + ctx.argumentType(args[1]) + " given");
                return EncodingCore.equal(B1Bytes.bytes(a), B1Bytes.bytes(args[1]));
            }
            case CRC32: return EncodingCore.crc32(str(ctx, fn, a, 0));
            case BIN2HEX: return text(EncodingCore.bin2hex(str(ctx, fn, a, 0)));
            case HEX2BIN: {
                byte[] hex = str(ctx, fn, a, 0);
                if (hex.length % 2 != 0) {
                    ctx.diagnostic("Warning", "hex2bin(): Hexadecimal input string must have an even length");
                    return Boolean.FALSE;
                }
                byte[] decoded = EncodingCore.hex2bin(hex);
                if (decoded == null) {
                    ctx.diagnostic("Warning", "hex2bin(): Input string must be hexadecimal string");
                    return Boolean.FALSE;
                }
                return text(decoded);
            }
            case VERSION_COMPARE: {
                String x = new String(str(ctx, fn, a, 0), StandardCharsets.UTF_8);
                String y = new String(str(ctx, fn, args[1], 1), StandardCharsets.UTF_8);
                int c = VersionCompare.compare(x, y);
                if (!has(args, 2) || args[2] == null) return (long) c;
                return VersionCompare.test(host(ctx), c, new String(str(ctx, fn, args[2], 2), StandardCharsets.UTF_8));
            }
            case DIRNAME: {
                byte[] path = str(ctx, fn, a, 0);
                long levels = lng(ctx, fn, args, 1, 1);
                if (levels < 1) throw valueError(ctx, fn, 1, "must be greater than or equal to 1");
                return text(StringCore.dirname(path, levels));
            }
            case BASENAME: return text(StringCore.basename(str(ctx, fn, a, 0), str(ctx, fn, args, 1, EMPTY)));
            case PATHINFO: {
                long options = lng(ctx, fn, args, 1, 15);
                byte[][] parts = StringCore.pathinfo(str(ctx, fn, a, 0), options);
                if (options != 15) return parts.length == 0 ? text(EMPTY) : text(parts[1]);
                B1Array info = new B1Array(parts.length / 2);
                for (int i = 0; i < parts.length; i += 2) info.put(ctx, text(parts[i]), text(parts[i + 1]));
                return info;
            }
            case SPRINTF: {
                byte[] format = str(ctx, fn, a, 0);
                return text(SprintfCore.format(host(ctx), format, java.util.Arrays.copyOfRange(args, 1, args.length), 1));
            }
            case VSPRINTF: {
                byte[] format = str(ctx, fn, a, 0);
                B1Array values = arr(ctx, fn, args[1], 1);
                Object[] list = new Object[values.size()];
                for (int i = 0; i < list.length; i++) list[i] = values.valueAt(i);
                return text(SprintfCore.format(host(ctx), format, list, -1));
            }
            case LEVENSHTEIN:
                return StringCore.levenshtein(str(ctx, fn, a, 0), str(ctx, fn, args[1], 1), lng(ctx, fn, args, 2, 1),
                        lng(ctx, fn, args, 3, 1), lng(ctx, fn, args, 4, 1));
            case SIMILAR_TEXT: {
                byte[] x = str(ctx, fn, a, 0), y = str(ctx, fn, args[1], 1);
                long sim = x.length + y.length == 0 ? 0 : StringCore.similar(x, 0, x.length, y, 0, y.length);
                if (has(args, 2)) assign(ctx, args[2], x.length + y.length == 0 ? 0.0 : sim * 200.0 / (x.length + y.length));
                return sim;
            }
            case LOCALECONV: return localeconv(ctx);
            default:
                if (fn.id >= CTYPE + 100 && fn.id < CTYPE + 100 + CTYPES.length) {
                    if (a instanceof Long || a instanceof Double || a == null || a instanceof Boolean)
                        throw ctx.unsupported(fn.name + "() of a non-string");
                    return (a instanceof B1Bytes || a instanceof String) && StringCore.ctype(B1Bytes.bytes(a), CTYPES[fn.id - CTYPE - 100]);
                }
                throw new IllegalStateException(fn.name);
        }
    }

    private static B1Array localeconv(B1RequestContext ctx) {
        B1Array conventions = new B1Array(18);
        for (String key : new String[] {"decimal_point", "thousands_sep", "int_curr_symbol", "currency_symbol",
            "mon_decimal_point", "mon_thousands_sep", "positive_sign", "negative_sign"}) {
            conventions.put(ctx, B1Bytes.ofUtf8(key), key.equals("decimal_point") ? text(DOT) : text(EMPTY));
        }
        for (String key : new String[] {"int_frac_digits", "frac_digits", "p_cs_precedes", "p_sep_by_space",
            "n_cs_precedes", "n_sep_by_space", "p_sign_posn", "n_sign_posn"}) {
            conventions.put(ctx, B1Bytes.ofUtf8(key), 127L);
        }
        conventions.put(ctx, B1Bytes.ofUtf8("grouping"), new B1Array(0));
        conventions.put(ctx, B1Bytes.ofUtf8("mon_grouping"), new B1Array(0));
        return conventions;
    }

    private static final byte[] EMPTY = {}, SPACE = {' '}, NEWLINE = {'\n'}, CRLF = {'\r', '\n'}, DOT = {'.'},
            COMMA = {','}, DELIMITERS = {' ', '\t', '\r', '\n', '\f', 0x0B};

    // ------------------------------------------------------------------ implode (B1's own: frameless entries)

    /** implode($separator, $array) or implode($array): $second is OMITTED for a call with one argument. */
    private Object implode(B1RequestContext ctx, B1Builtin fn, Object first, Object second) {
        Object pieces = second == B1Callable.OMITTED ? null : second;
        if (first instanceof B1Array) return implodeArray(ctx, fn, null, first, pieces);
        if (first instanceof B1Bytes s) return implodeArray(ctx, fn, s.raw(), first, pieces);
        return implodeConverted(ctx, fn, first, pieces, "array|string");
    }
    /**
     * A separator whose conversion runs PHP code (an object's __toString, a null's deprecation, which an output
     * handler sees): both arguments are held meanwhile, as php-src's frame holds them, the separator going once
     * converted ({@link #converted}).
     */
    private Object implodeConverted(B1RequestContext ctx, B1Builtin fn, Object first, Object pieces, String type) {
        Object[] held = hold(first, pieces);
        Object result = null;
        Throwable pending = null;
        try {
            byte[] separator = str(ctx, fn, first, 0, type);
            converted(ctx, held, 0);
            result = implodeArray(ctx, fn, separator, first, pieces);
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(release(ctx, held, pending));
        return result;
    }
    private Object implodeArray(B1RequestContext ctx, B1Builtin fn, byte[] separator, Object first, Object second) {
        if (second == null) {
            if (first instanceof B1Array pieces) return join(ctx, new byte[0], pieces);
            throw ctx.error("TypeError", fn.name + "(): If argument #1 ($separator) is of type string, argument #2 ($array) must be of type array, null given");
        }
        if (!(second instanceof B1Array pieces)) throw typeError(ctx, fn, 1, "?array", second);
        if (separator == null) throw typeError(ctx, fn, 0, "string", first);
        return join(ctx, separator, pieces);
    }
    @Override protected Object frameless1(B1RequestContext ctx, B1Builtin fn, Object a) {
        if (fn.id != IMPLODE) return super.frameless1(ctx, fn, a);
        return implodeArray(ctx, fn, null, a, null);
    }
    @Override protected Object frameless2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        if (fn.id != IMPLODE) return super.frameless2(ctx, fn, a, b);
        if (a instanceof B1Array || a instanceof B1Closure || a instanceof B1Object obj && obj.method(ctx, "__tostring") == null)
            throw typeError(ctx, fn, 0, "string", a);
        // the frameless handler's Z_FLF_PARAM_STR rejects a non-string under strict_types as "string"; without it,
        // a null falls back to the full function, whose deprecation names array|string
        if (a instanceof B1Bytes s) return implodeArray(ctx, fn, s.raw(), a, b);
        return implodeConverted(ctx, fn, a, b, ctx.strict() ? "string" : "array|string");
    }
    /**
     * php_implode. An element that converts by running PHP code (an object's __toString, an array's warning, which
     * an output handler sees) could clear the variable the array came from: from the first such element the array
     * is held, as php-src's frame holds it.
     */
    private static B1Bytes join(B1RequestContext ctx, byte[] sep, B1Array array) {
        int n = array.size();
        if (n == 0) return B1Bytes.EMPTY;
        if (n == 1 && array.valueAt(0) instanceof B1Bytes b) return b;
        long total = 0L;
        boolean allBytes = true;
        for (int i = 0; i < n; i++) {
            Object value = array.valueAt(i);
            if (value instanceof B1Bytes b) total += b.length();
            else { allBytes = false; break; }
        }
        if (allBytes) {
            int sepLen = sep.length;
            long full = total + (long) sepLen * (n - 1);
            if (full <= Integer.MAX_VALUE - 8) {
                byte[] out = new byte[(int) full];
                int pos = 0;
                for (int i = 0; i < n; i++) {
                    if (i > 0 && sepLen > 0) { System.arraycopy(sep, 0, out, pos, sepLen); pos += sepLen; }
                    B1Bytes b = (B1Bytes) array.valueAt(i);
                    int bl = b.length();
                    if (bl > 0) { b.copyTo(out, pos); pos += bl; }
                }
                return B1Bytes.wrap(out);
            }
        }
        return joinSlow(ctx, sep, array);
    }
    private static B1Bytes joinSlow(B1RequestContext ctx, byte[] sep, B1Array array) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        for (; i < array.size(); i++) {
            Object value = array.valueAt(i);
            if (!(value == null || value instanceof B1Bytes || value instanceof Long || value instanceof Double
                    || value instanceof Boolean || value instanceof String)) break;
            if (i > 0) out.writeBytes(sep);
            out.writeBytes(ctx.stringBytes(value));
        }
        if (i == array.size()) return B1Bytes.wrap(out.toByteArray());
        array.retain();
        Throwable pending = null;
        try {
            for (; i < array.size(); i++) {
                if (i > 0) out.writeBytes(sep);
                out.writeBytes(element(ctx, array.valueAt(i)));
            }
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(B1Thrown.released(ctx, array, pending));
        return B1Bytes.wrap(out.toByteArray());
    }
    /**
     * zval_get_tmp_string of an array element: while an argument's destructor throw is pending, zend_call_function
     * calls no __toString, so an object converts to "" without running PHP code (and without the "could not be
     * converted" Error); the builtin goes on (a later array still warns) and ends with that throw.
     */
    private static byte[] element(B1RequestContext ctx, Object value) {
        if (value instanceof B1Object && host(ctx).exceptionPending()) return EMPTY;
        return ctx.stringBytes(value);
    }

    // ------------------------------------------------------------------ str_replace

    /**
     * php_str_replace_common: search, replace and subject arrays or strings, the count by reference. Every array
     * element is zval_get_tmp_string'd (an array warns and is "Array", an object's __toString runs, one without
     * throws), and so is an argument given as an object: the arguments are held from the start, as php-src's frame
     * holds them, so that code clearing their variables destroys nothing in use.
     */
    private Object replace(B1RequestContext ctx, B1Builtin fn, Object[] args, boolean ignoreCase) {
        Object[] held = hold(args[0], args[1], args[2]);
        Object result = null;
        Throwable pending = null;
        try {
            Object search = arrayOrString(ctx, fn, held, 0);
            Object replacement = arrayOrString(ctx, fn, held, 1);
            Object subject = arrayOrString(ctx, fn, held, 2);
            if (!(search instanceof B1Array) && replacement instanceof B1Array)
                throw ctx.error("TypeError", fn.name + "(): Argument #2 ($replace) must be of type string when argument #1 ($search) is a string");
            long[] count = {0};
            if (subject instanceof B1Array subjects) {
                B1Array out = new B1Array(subjects.size());
                result = out;
                for (int i = 0; i < subjects.size(); i++) {
                    B1Bytes item = B1Bytes.of(element(ctx, subjects.valueAt(i)));
                    out.put(ctx, subjects.keyAt(i), replaceOne(ctx, item, search, replacement, ignoreCase, count));
                }
            } else result = replaceOne(ctx, (B1Bytes) subject, search, replacement, ignoreCase, count);
            // a throw here (the old value's destructor) discards the result
            if (has(args, 3)) assign(ctx, args[3], count[0]);
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }
    /**
     * Z_PARAM_ARRAY_HT_OR_STR of a {@link #hold held} argument: the array, or the argument as a string (an object
     * goes once converted, {@link #converted}).
     */
    private static Object arrayOrString(B1RequestContext ctx, B1Builtin fn, Object[] held, int index) {
        Object value = held[index];
        if (value instanceof B1Array || value instanceof B1Bytes) return value;
        B1Bytes s = text(str(ctx, fn, value, index, "array|string"));
        converted(ctx, held, index);
        return s;
    }
    private static byte[] str(B1RequestContext ctx, B1Builtin fn, Object value, int index, String type) {
        if (value instanceof B1Bytes b) return b.raw();
        return pl.codeloom.php.core.CoreArgs.string(host(ctx), value, fn.name, index + 1, fn.paramName(index), type);
    }
    /**
     * php_str_replace_in_subject: an empty subject is left as it is, nothing converted; each search entry is
     * converted, then its replacement; an empty search is skipped, and once the result is empty the remaining
     * entries are not even converted.
     */
    private static B1Bytes replaceOne(B1RequestContext ctx, B1Bytes subject, Object search, Object replacement,
                                      boolean ignoreCase, long[] count) {
        if (subject.raw().length == 0) return subject;
        if (!(search instanceof B1Array searches)) {
            byte[] s = subject.raw();
            return text(subject, s, StringCore.replace(s, B1Bytes.bytes(search), B1Bytes.bytes(replacement), ignoreCase, count));
        }
        B1Bytes result = subject;
        B1Array replacements = replacement instanceof B1Array array ? array : null;
        int r = 0;
        for (int p = 0; p < searches.size(); p++) {
            byte[] what = element(ctx, searches.valueAt(p));
            byte[] with;
            if (replacements == null) with = B1Bytes.bytes(replacement);
            else if (r < replacements.size()) with = element(ctx, replacements.valueAt(r++));
            else with = EMPTY;
            if (what.length == 0) continue;
            byte[] s = result.raw();
            result = text(result, s, StringCore.replace(s, what, with, ignoreCase, count));
            if (result.raw().length == 0) break;
        }
        return result;
    }

    // ------------------------------------------------------------------ strtr, substr_replace

    /**
     * strtr(string $string, array|string $from, ?string $to): the arguments are held from the start, as php-src's
     * frame holds them, since the string's __toString and a pair value's run PHP code.
     */
    private Object strtr(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try { result = strtr(ctx, fn, args, held); }
        catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(release(ctx, held, pending));
        return result;
    }
    private Object strtr(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        Object a = args[0];
        byte[] s = str(ctx, fn, a, 0);
        converted(ctx, held, 0);
        if (args.length == 2) {
            if (!(args[1] instanceof B1Array pairs)) throw typeError(ctx, fn, 1, "array", args[1]);
            int n = pairs.size();
            byte[][] keys = new byte[n][], values = new byte[n][];
            for (int k = 0; k < n; k++) {
                byte[] key = ctx.stringBytes(pairs.keyAt(k));
                if (key.length == 0) return text(a, s, s);
                keys[k] = key;
                values[k] = ctx.stringBytes(pairs.valueAt(k));
            }
            return text(a, s, StringCore.strtrPairs(s, keys, values));
        }
        if (args[1] instanceof B1Array) throw ctx.unsupported("strtr() with an array $from and a $to");
        byte[] from = str(ctx, fn, args[1], 1);
        converted(ctx, held, 1);
        byte[] to = str(ctx, fn, args[2], 2);
        converted(ctx, held, 2);
        return text(a, s, StringCore.strtrChars(s, from, to));
    }

    private Object substrReplace(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object string = args[0], replace = args[1], offset = args[2];
        Object length = has(args, 3) ? args[3] : null;
        if (string instanceof B1Array || replace instanceof B1Array || offset instanceof B1Array || length instanceof B1Array)
            throw ctx.unsupported("substr_replace() of arrays");
        byte[] s = str(ctx, fn, string, 0, "array|string"), r = str(ctx, fn, replace, 1, "array|string");
        long f = lng(ctx, fn, offset, 2);
        Long l = length == null ? null : (Long) pl.codeloom.php.core.CoreArgs.integer(host(ctx), length, fn.name, 4, "length", "array|int|null");
        return text(StringCore.spliced(s, r, f, l));
    }
}
