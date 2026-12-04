package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.FilterCore;

/**
 * ext/filter on B1: zend_parse_parameters here, everything else in the shared core's {@link FilterCore} (the same
 * code Truffle PHP's FilterFunctions calls).
 */
final class B1FilterBuiltins extends B1Module {
    private static final int HAS_VAR = 0;
    private static final int INPUT = 1;
    private static final int VAR = 2;
    private static final int INPUT_ARRAY = 3;
    private static final int VAR_ARRAY = 4;
    private static final int LIST = 5;
    private static final int ID = 6;

    static void register(B1BuiltinRegistry.Builder b) {
        B1FilterBuiltins m = new B1FilterBuiltins();
        b.add("filter_has_var", m, HAS_VAR);
        b.add("filter_input", m, INPUT);
        b.add("filter_var", m, VAR);
        b.add("filter_input_array", m, INPUT_ARRAY);
        b.add("filter_var_array", m, VAR_ARRAY);
        b.add("filter_list", m, LIST);
        b.add("filter_id", m, ID);
    }

    @Override
    protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            case LIST -> FilterCore.filterList(host(ctx));
            case ID -> FilterCore.filterId(str(ctx, fn, args[0], 0));
            case HAS_VAR -> {
                Object[] held = holdArgs(args);
                Object result = null;
                Throwable pending = null;
                try {
                    long type = lng(ctx, fn, args[0], 0);
                    B1Bytes name = string(ctx, fn, held, 1);
                    result = FilterCore.filterHasVar(host(ctx), type, name, name.raw());
                } catch (Throwable ex) {
                    pending = ex;
                }
                yield finish(ctx, result, release(ctx, held, pending));
            }
            case VAR -> {
                Object[] held = holdArgs(args);
                Object result = null;
                Throwable pending = null;
                try {
                    Object data = args[0];
                    long filter = lng(ctx, fn, args, 1, FilterCore.DEFAULT);
                    long argsLong = arrayOrLong(ctx, fn, args, 2, 0L);
                    B1Array filterArgs = arrayOrNull(args, 2);
                    result = FilterCore.filterVar(host(ctx), data, filter, filterArgs, argsLong);
                } catch (Throwable ex) {
                    pending = ex;
                }
                yield finish(ctx, result, release(ctx, held, pending));
            }
            case VAR_ARRAY -> {
                Object[] held = holdArgs(args);
                Object result = null;
                Throwable pending = null;
                try {
                    B1Array input = arr(ctx, fn, args[0], 0);
                    long op = arrayOrLong(ctx, fn, args, 1, FilterCore.DEFAULT);
                    B1Array definition = arrayOrNull(args, 1);
                    boolean addEmpty = bool(ctx, fn, args, 2, true);
                    result = FilterCore.filterVarArray(host(ctx), input, definition, op, addEmpty);
                } catch (Throwable ex) {
                    pending = ex;
                }
                yield finish(ctx, result, release(ctx, held, pending));
            }
            case INPUT -> {
                Object[] held = holdArgs(args);
                Object result = null;
                Throwable pending = null;
                try {
                    long type = lng(ctx, fn, args[0], 0);
                    B1Bytes name = string(ctx, fn, held, 1);
                    long filter = lng(ctx, fn, args, 2, FilterCore.DEFAULT);
                    long argsLong = arrayOrLong(ctx, fn, args, 3, 0L);
                    B1Array filterArgs = arrayOrNull(args, 3);
                    result = FilterCore.filterInput(host(ctx), type, name, name.raw(), filter, filterArgs, argsLong);
                } catch (Throwable ex) {
                    pending = ex;
                }
                yield finish(ctx, result, release(ctx, held, pending));
            }
            case INPUT_ARRAY -> {
                Object[] held = holdArgs(args);
                Object result = null;
                Throwable pending = null;
                try {
                    long type = lng(ctx, fn, args[0], 0);
                    long op = arrayOrLong(ctx, fn, args, 1, FilterCore.DEFAULT);
                    B1Array definition = arrayOrNull(args, 1);
                    boolean addEmpty = bool(ctx, fn, args, 2, true);
                    result = FilterCore.filterInputArray(host(ctx), type, definition, op, addEmpty);
                } catch (Throwable ex) {
                    pending = ex;
                }
                yield finish(ctx, result, release(ctx, held, pending));
            }
            default -> throw new IllegalStateException(fn.name);
        };
    }

    private static Object[] holdArgs(Object[] args) {
        Object[] copy = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            Object value = args[i];
            if (value != B1Callable.OMITTED) {
                copy[i] = B1Object.retain(value);
            }
        }
        return copy;
    }

    private static B1Bytes string(B1RequestContext ctx, B1Builtin fn, Object[] held, int index) {
        Object value = held[index];
        if (value instanceof B1Bytes b) {
            return b;
        }
        B1Bytes s = B1Bytes.wrap(str(ctx, fn, value, index));
        converted(ctx, held, index);
        return s;
    }

    private static B1Array arrayOrNull(Object[] args, int index) {
        return has(args, index) && args[index] instanceof B1Array array ? array : null;
    }

    private static long arrayOrLong(B1RequestContext ctx, B1Builtin fn, Object[] args, int index, long missing) {
        if (!has(args, index)) {
            return missing;
        }
        return args[index] instanceof B1Array ? 0L
                : CoreArgs.integer(host(ctx), args[index], fn.name, index + 1, fn.paramName(index), "array|int");
    }

    private static Object finish(B1RequestContext ctx, Object result, Throwable pending) {
        if (pending != null) {
            throw abandon(ctx, result, pending);
        }
        return result;
    }
}
