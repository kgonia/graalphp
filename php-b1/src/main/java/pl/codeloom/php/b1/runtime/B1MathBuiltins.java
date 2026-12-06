package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.EncodingCore;
import pl.codeloom.php.core.MathCore;

/**
 * ext/standard/math.c on B1: the C library's functions of Z_PARAM_DOUBLE arguments (Math's as Truffle's
 * CoreFunctions uses them), round() and the base conversions through the shared MathCore and EncodingCore, max()
 * and min() as PHP 8.5 compares their candidates.
 */
final class B1MathBuiltins extends B1Module {
    private static final int SQRT = 0, MAX = 1, MIN = 2, ABS = 3, CEIL = 4, FLOOR = 5, ROUND = 6, POW = 7,
            INTDIV = 8, FMOD = 9, PI = 10, IS_NAN = 11, IS_FINITE = 12, IS_INFINITE = 13, DECHEX = 14, HEXDEC = 15,
            DECBIN = 16, BINDEC = 17, DECOCT = 18, OCTDEC = 19, BASE_CONVERT = 20, EXP = 21, LOG = 22, LOG10 = 23,
            SIN = 24, COS = 25, TAN = 26, FDIV = 27, ATAN2 = 28, ASIN = 29, ACOS = 30, ATAN = 31, DEG2RAD = 32,
            RAD2DEG = 33, HYPOT = 34;

    static void register(B1BuiltinRegistry.Builder b) {
        B1MathBuiltins m = new B1MathBuiltins();
        b.add("sqrt", m, SQRT, B1BuiltinRegistry.INTRINSIC);
        b.add("max", m, MAX);
        b.add("min", m, MIN);
        b.add("abs", m, ABS);
        b.add("ceil", m, CEIL);
        b.add("floor", m, FLOOR);
        b.add("round", m, ROUND);
        b.add("pow", m, POW);
        b.add("intdiv", m, INTDIV);
        b.add("fmod", m, FMOD);
        b.add("fdiv", m, FDIV);
        b.add("pi", m, PI);
        b.add("is_nan", m, IS_NAN);
        b.add("is_finite", m, IS_FINITE);
        b.add("is_infinite", m, IS_INFINITE);
        b.add("dechex", m, DECHEX);
        b.add("hexdec", m, HEXDEC);
        b.add("decbin", m, DECBIN);
        b.add("bindec", m, BINDEC);
        b.add("decoct", m, DECOCT);
        b.add("octdec", m, OCTDEC);
        b.add("base_convert", m, BASE_CONVERT);
        b.add("exp", m, EXP);
        b.add("log", m, LOG);
        b.add("log10", m, LOG10);
        b.add("sin", m, SIN);
        b.add("cos", m, COS);
        b.add("tan", m, TAN);
        b.add("asin", m, ASIN);
        b.add("acos", m, ACOS);
        b.add("atan", m, ATAN);
        b.add("atan2", m, ATAN2);
        b.add("hypot", m, HYPOT);
        b.add("deg2rad", m, DEG2RAD);
        b.add("rad2deg", m, RAD2DEG);
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        switch (fn.id) {
            case SQRT: return Math.sqrt(dbl(ctx, fn, a, 0));
            case MAX, MIN: return extreme(ctx, fn, a, B1Callable.OMITTED, null);
            default: return run(ctx, fn, new Object[] {a});
        }
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        if (fn.id == MAX || fn.id == MIN) return extreme(ctx, fn, a, b, null);
        return run(ctx, fn, new Object[] {a, b});
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object a = arg(args, 0);
        switch (fn.id) {
            case SQRT: return run1(ctx, fn, a);
            case MAX, MIN: {
                if (args.length == 1) return extreme(ctx, fn, a, B1Callable.OMITTED, null);
                if (args.length == 2) return extreme(ctx, fn, a, args[1], null);
                return extreme(ctx, fn, a, args[1], args);
            }
            case ABS: {
                Number v = number(ctx, fn, a, 0);
                if (v instanceof Long l) return l == Long.MIN_VALUE ? -(double) l : (Object) Math.abs(l);
                return Math.abs(v.doubleValue());
            }
            case CEIL: return Math.ceil(number(ctx, fn, a, 0).doubleValue());
            case FLOOR: return Math.floor(number(ctx, fn, a, 0).doubleValue());
            case ROUND: {
                Number value = number(ctx, fn, a, 0);
                long precision = lng(ctx, fn, args, 1, 0);
                if (has(args, 2) && args[2] instanceof B1Object) throw ctx.unsupported("round() with a RoundingMode case");
                long mode = has(args, 2) ? pl.codeloom.php.core.CoreArgs.integer(host(ctx), args[2], "round", 3, "mode", "RoundingMode|int") : 1;
                if (mode < 1 || mode > 8) throw ctx.error("ValueError", "round(): Argument #3 ($mode) must be a valid rounding mode (RoundingMode::*)");
                int places = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, precision));
                return value instanceof Long l && places >= 0 ? (double) l : MathCore.round(value.doubleValue(), places, (int) mode);
            }
            case POW: return MathCore.pow(number(ctx, fn, a, 0), number(ctx, fn, args[1], 1));
            case INTDIV: {
                long dividend = lng(ctx, fn, a, 0), divisor = lng(ctx, fn, args[1], 1);
                if (divisor == 0) throw ctx.error("DivisionByZeroError", "Division by zero");
                if (dividend == Long.MIN_VALUE && divisor == -1) throw ctx.error("ArithmeticError", "Division of PHP_INT_MIN by -1 is not an integer");
                return dividend / divisor;
            }
            case FMOD: return dbl(ctx, fn, a, 0) % dbl(ctx, fn, args[1], 1);
            case FDIV: return dbl(ctx, fn, a, 0) / dbl(ctx, fn, args[1], 1);
            case PI: return Math.PI;
            case IS_NAN: return Double.isNaN(dbl(ctx, fn, a, 0));
            case IS_FINITE: return Double.isFinite(dbl(ctx, fn, a, 0));
            case IS_INFINITE: return Double.isInfinite(dbl(ctx, fn, a, 0));
            case DECHEX: return ascii(Long.toHexString(lng(ctx, fn, a, 0)));
            case DECBIN: return ascii(Long.toBinaryString(lng(ctx, fn, a, 0)));
            case DECOCT: return ascii(Long.toOctalString(lng(ctx, fn, a, 0)));
            case HEXDEC: return MathCore.baseToNumber(host(ctx), str(ctx, fn, a, 0), 16);
            case BINDEC: return MathCore.baseToNumber(host(ctx), str(ctx, fn, a, 0), 2);
            case OCTDEC: return MathCore.baseToNumber(host(ctx), str(ctx, fn, a, 0), 8);
            case BASE_CONVERT: {
                byte[] number = str(ctx, fn, a, 0);
                long from = lng(ctx, fn, args[1], 1), to = lng(ctx, fn, args[2], 2);
                if (from < 2 || from > 36) throw ctx.error("ValueError", "base_convert(): Argument #2 ($from_base) must be between 2 and 36 (inclusive)");
                if (to < 2 || to > 36) throw ctx.error("ValueError", "base_convert(): Argument #3 ($to_base) must be between 2 and 36 (inclusive)");
                return text(EncodingCore.toBase(host(ctx), MathCore.baseToNumber(host(ctx), number, (int) from), (int) to));
            }
            case EXP: return Math.exp(dbl(ctx, fn, a, 0));
            case LOG: return MathCore.log(host(ctx), dbl(ctx, fn, a, 0), has(args, 1) ? (Double) dbl(ctx, fn, args[1], 1) : null);
            case LOG10: return Math.log10(dbl(ctx, fn, a, 0));
            case SIN: return Math.sin(dbl(ctx, fn, a, 0));
            case COS: return Math.cos(dbl(ctx, fn, a, 0));
            case TAN: return Math.tan(dbl(ctx, fn, a, 0));
            case ASIN: return Math.asin(dbl(ctx, fn, a, 0));
            case ACOS: return Math.acos(dbl(ctx, fn, a, 0));
            case ATAN: return Math.atan(dbl(ctx, fn, a, 0));
            case ATAN2: return StrictMath.atan2(dbl(ctx, fn, a, 0), dbl(ctx, fn, args[1], 1));
            case HYPOT: return StrictMath.hypot(dbl(ctx, fn, a, 0), dbl(ctx, fn, args[1], 1));
            case DEG2RAD: return dbl(ctx, fn, a, 0) / 180.0 * Math.PI;
            case RAD2DEG: return dbl(ctx, fn, a, 0) / Math.PI * 180;
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** max()/min(): zend_compare keeps the first of equal candidates. A second argument (null included) compares the
     * arguments; only a single argument is the array of candidates. */
    private static Object extreme(B1RequestContext ctx, B1Builtin fn, Object first, Object second, Object[] all) {
        boolean max = fn.id == MAX;
        Object best;
        if (all == null && second == B1Callable.OMITTED) {
            if (!(first instanceof B1Array values)) throw typeError(ctx, fn, 0, "array", first);
            if (values.size() == 0) throw ctx.error("ValueError", fn.name + "(): Argument #1 ($value) must contain at least one element");
            best = values.valueAt(0);
            for (int i = 1; i < values.size(); i++) {
                int cmp = ctx.order(values.valueAt(i), best);
                if (max ? cmp > 0 : cmp < 0) best = values.valueAt(i);
            }
        } else if (all == null) {
            // PHP 8.5's two-argument path: min() returns the right operand of equal ones, max() the left.
            best = max ? (ctx.order(second, first) > 0 ? second : first) : (ctx.order(first, second) < 0 ? first : second);
        } else {
            best = all[0];
            for (int i = 1; i < all.length; i++) {
                int cmp = ctx.order(all[i], best);
                if (max ? cmp > 0 : cmp < 0) best = all[i];
            }
        }
        return B1Object.retain(best);
    }
}
