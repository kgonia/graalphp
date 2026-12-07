package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.PcreCore;

/**
 * ext/pcre on B1: zend_parse_parameters here, everything else in the shared core's PCRE2 engine ({@link PcreCore},
 * the request's, the same code Truffle PHP's PcreFunctions calls).
 */
final class B1PcreBuiltins extends B1Module {
    private static final int MATCH = 0, MATCH_ALL = 1, REPLACE = 2, FILTER = 3, REPLACE_CALLBACK = 4,
            REPLACE_CALLBACK_ARRAY = 5, SPLIT = 6, QUOTE = 7, GREP = 8, LAST_ERROR = 9, LAST_ERROR_MSG = 10;

    static void register(B1BuiltinRegistry.Builder b) {
        B1PcreBuiltins m = new B1PcreBuiltins();
        b.add("preg_match", m, MATCH);
        b.add("preg_match_all", m, MATCH_ALL);
        b.add("preg_replace", m, REPLACE);
        b.add("preg_filter", m, FILTER);
        b.add("preg_replace_callback", m, REPLACE_CALLBACK);
        b.add("preg_replace_callback_array", m, REPLACE_CALLBACK_ARRAY);
        b.add("preg_split", m, SPLIT);
        b.add("preg_quote", m, QUOTE);
        b.add("preg_grep", m, GREP);
        b.add("preg_last_error", m, LAST_ERROR);
        b.add("preg_last_error_msg", m, LAST_ERROR_MSG);
    }

    /**
     * preg_replace_callback(_array)'s calls, as from an internal function. Each callback is checked and its object
     * pinned in one step ({@link B1Module#pinned}); the pins last until {@link #unpinned} at the call's end.
     */
    private static final class Callbacks implements PcreCore.Callbacks {
        private final B1RequestContext ctx;
        private Checked first;
        private java.util.ArrayList<Checked> extra;

        Callbacks(B1RequestContext ctx) {
            this.ctx = ctx;
        }

        /** preg_replace_callback()'s Z_PARAM_FUNC: a TypeError with php-src's reason, or the callback pinned. */
        Checked checked(B1Builtin fn, Object callback, int index) {
            return track(B1Module.checked(ctx, fn, callback, index, false));
        }
        private Checked track(Checked checked) {
            if (first == null) first = checked;
            else {
                if (extra == null) extra = new java.util.ArrayList<>(4);
                extra.add(checked);
            }
            return checked;
        }

        /** preg_replace_callback_array's zend_is_callable_ex of one pair's callback: pinned, or null. */
        @Override public Object resolve(Object callable) {
            // 'self::m' and the like resolve in the caller's scope, with their deprecation
            Object relative = ctx.relativeCallable(callable);
            if (relative instanceof B1RequestContext.ResolvedCallable r)
                return track(new Checked(r.target(), B1Object.pin(r.self()), callable));
            if (relative != null) return null;
            return B1ArrayBuiltins.check(ctx, callable) instanceof B1Callable target ? track(pinned(ctx, target, callable)) : null;
        }

        @Override public Object matched(Object target, Object groups) {
            return ((Checked) target).call(ctx, groups);
        }

        /** Gives up the pins; returns the throw to raise. */
        Throwable unpinned(Throwable pending) {
            if (first != null) {
                pending = B1Module.unpinned(ctx, first, pending);
                first = null;
            }
            if (extra != null) {
                for (int i = 0; i < extra.size(); i++) pending = B1Module.unpinned(ctx, extra.get(i), pending);
                extra.clear();
            }
            return pending;
        }
    }

    @Override protected Object run0(B1RequestContext ctx, B1Builtin fn) {
        PcreCore pcre = state(ctx).pcre();
        return switch (fn.id) {
            case LAST_ERROR -> B1Frame.boxLong(pcre.lastError());
            case LAST_ERROR_MSG -> text(pcre.lastErrorMessage());
            default -> super.run0(ctx, fn);
        };
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        if (fn.id == QUOTE) return text(PcreCore.quote(str(ctx, fn, a, 0), null));
        return super.run1(ctx, fn, a);
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        PcreCore pcre = state(ctx).pcre();
        switch (fn.id) {
            case MATCH, MATCH_ALL:
                return pcre.match(string(ctx, fn, a, 0), str(ctx, fn, b, 1), null, 0L, 0L, fn.id == MATCH_ALL);
            case SPLIT:
                return pcre.split(string(ctx, fn, a, 0), str(ctx, fn, b, 1), -1L, 0L);
            case QUOTE: {
                byte[] s = str(ctx, fn, a, 0);
                byte[] delimiter = b == null || b == B1Callable.OMITTED ? null
                        : (b instanceof B1Bytes bb ? bb.raw()
                        : CoreArgs.string(host(ctx), b, fn.name, 2, fn.paramName(1), "?string"));
                return text(PcreCore.quote(s, delimiter));
            }
            case GREP:
                if (a instanceof B1Bytes pattern && b instanceof B1Array input) {
                    input.retain();
                    Object result = null;
                    Throwable pending = null;
                    try { result = pcre.grep(pattern, input, 0L); }
                    catch (Throwable ex) { pending = ex; }
                    return finish(ctx, result, B1Thrown.released(ctx, input, pending));
                }
                return super.run2(ctx, fn, a, b);
            default:
                return super.run2(ctx, fn, a, b);
        }
    }

    @Override protected Object run3(B1RequestContext ctx, B1Builtin fn, Object a, Object b, Object c) {
        PcreCore pcre = state(ctx).pcre();
        switch (fn.id) {
            case MATCH, MATCH_ALL:
                return pcre.match(string(ctx, fn, a, 0), str(ctx, fn, b, 1), c, 0L, 0L, fn.id == MATCH_ALL);
            case SPLIT:
                return pcre.split(string(ctx, fn, a, 0), str(ctx, fn, b, 1), lng(ctx, fn, c, 2), 0L);
            case REPLACE, FILTER:
                if (a instanceof B1Bytes && b instanceof B1Bytes && c instanceof B1Bytes) {
                    return pcre.replace(fn.name, a, b, c, -1L, null, fn.id == FILTER);
                }
                return super.run3(ctx, fn, a, b, c);
            case REPLACE_CALLBACK:
                if (a instanceof B1Bytes && c instanceof B1Bytes) {
                    B1Object.retain(b);
                    Callbacks callbacks = new Callbacks(ctx);
                    Object result = null;
                    Throwable pending = null;
                    try {
                        Checked checked = callbacks.checked(fn, b, 1);
                        result = pcre.replaceCallback(a, callbacks, checked, c, -1L, null, 0L);
                    } catch (Throwable ex) { pending = ex; }
                    pending = callbacks.unpinned(B1Thrown.released(ctx, b, pending));
                    return finish(ctx, result, pending);
                }
                return super.run3(ctx, fn, a, b, c);
            case GREP:
                if (a instanceof B1Bytes pattern && b instanceof B1Array input) {
                    input.retain();
                    Object result = null;
                    Throwable pending = null;
                    try { result = pcre.grep(pattern, input, lng(ctx, fn, c, 2)); }
                    catch (Throwable ex) { pending = ex; }
                    return finish(ctx, result, B1Thrown.released(ctx, input, pending));
                }
                return super.run3(ctx, fn, a, b, c);
            default:
                return super.run3(ctx, fn, a, b, c);
        }
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        PcreCore pcre = state(ctx).pcre();
        switch (fn.id) {
            case MATCH, MATCH_ALL: {
                B1Bytes pattern = string(ctx, fn, args[0], 0);
                byte[] subject = str(ctx, fn, args[1], 1);
                Object matches = has(args, 2) ? args[2] : null;
                long flags = lng(ctx, fn, args, 3, 0);
                long offset = lng(ctx, fn, args, 4, 0);
                return pcre.match(pattern, subject, matches, flags, offset, fn.id == MATCH_ALL);
            }
            case REPLACE, FILTER: {
                // php-src's frame holds the arguments from the start: a __toString (an argument's, an element's)
                // that clears the variables they came from destroys nothing in use
                Object[] held = hold(args[0], args[1], args[2]);
                Object result = null;
                Throwable pending = null;
                try {
                    Object pattern = arrayOrString(ctx, fn, held, 0);
                    Object replacement = arrayOrString(ctx, fn, held, 1);
                    Object subject = arrayOrString(ctx, fn, held, 2);
                    long limit = lng(ctx, fn, args, 3, -1);
                    Object count = has(args, 4) ? args[4] : null;
                    result = pcre.replace(fn.name, pattern, replacement, subject, limit, count, fn.id == FILTER);
                } catch (Throwable ex) { pending = ex; }
                return finish(ctx, result, release(ctx, held, pending));
            }
            case REPLACE_CALLBACK: {
                Object[] held = hold(args[0], args[1], args[2]);
                Callbacks callbacks = new Callbacks(ctx);
                Object result = null;
                Throwable pending = null;
                try {
                    Object pattern = arrayOrString(ctx, fn, held, 0);
                    // the subject's __toString comes after: the calls reach the object the callable names now
                    Checked checked = callbacks.checked(fn, args[1], 1);
                    Object subject = arrayOrString(ctx, fn, held, 2);
                    long limit = lng(ctx, fn, args, 3, -1);
                    Object count = has(args, 4) ? args[4] : null;
                    long flags = lng(ctx, fn, args, 5, 0);
                    result = pcre.replaceCallback(pattern, callbacks, checked, subject, limit, count, flags);
                } catch (Throwable ex) { pending = ex; }
                return finish(ctx, result, callbacks.unpinned(release(ctx, held, pending)));
            }
            case REPLACE_CALLBACK_ARRAY: {
                B1Array patterns = arr(ctx, fn, args[0], 0);
                // the held pattern array keeps each callback it holds (a write to it through a variable separates);
                // one reached through a reference, as &$cb, can still go (its object stays pinned)
                Object[] held = hold(patterns, args[1]);
                Callbacks callbacks = new Callbacks(ctx);
                Object result = null;
                Throwable pending = null;
                try {
                    Object subject = arrayOrString(ctx, fn, held, 1);
                    long limit = lng(ctx, fn, args, 2, -1);
                    Object count = has(args, 3) ? args[3] : null;
                    long flags = lng(ctx, fn, args, 4, 0);
                    result = pcre.replaceCallbackArray(patterns, callbacks, subject, limit, count, flags);
                } catch (Throwable ex) { pending = ex; }
                return finish(ctx, result, callbacks.unpinned(release(ctx, held, pending)));
            }
            case SPLIT: {
                B1Bytes pattern = string(ctx, fn, args[0], 0);
                byte[] subject = str(ctx, fn, args[1], 1);
                return pcre.split(pattern, subject, lng(ctx, fn, args, 2, -1), lng(ctx, fn, args, 3, 0));
            }
            case QUOTE: return text(PcreCore.quote(str(ctx, fn, args[0], 0), nullableStr(ctx, fn, args, 1)));
            case GREP: {
                // the input is held before the pattern's __toString, which may clear the variable it came from
                Object[] held = hold(args[0], args[1]);
                Object result = null;
                Throwable pending = null;
                try {
                    B1Bytes pattern = string(ctx, fn, held, 0);
                    B1Array input = arr(ctx, fn, args[1], 1);
                    long flags = lng(ctx, fn, args, 2, 0);
                    result = pcre.grep(pattern, input, flags);
                } catch (Throwable ex) { pending = ex; }
                return finish(ctx, result, release(ctx, held, pending));
            }
            case LAST_ERROR: return (long) pcre.lastError();
            case LAST_ERROR_MSG: return text(pcre.lastErrorMessage());
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** The call's result, or its throw (the result released with it). */
    private static Object finish(B1RequestContext ctx, Object result, Throwable pending) {
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    /** Z_PARAM_STR as a B1 string (the patterns' cache key). */
    private static B1Bytes string(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        return value instanceof B1Bytes b ? b : B1Bytes.wrap(str(ctx, fn, value, index));
    }
    /** Z_PARAM_STR of a {@link #hold held} argument: an object goes once converted ({@link #converted}). */
    private static B1Bytes string(B1RequestContext ctx, B1Builtin fn, Object[] held, int index) {
        Object value = held[index];
        if (value instanceof B1Bytes b) return b;
        B1Bytes s = B1Bytes.wrap(str(ctx, fn, value, index));
        converted(ctx, held, index);
        return s;
    }

    /**
     * Z_PARAM_ARRAY_HT_OR_STR of a {@link #hold held} argument: the array, or the argument as a string (an object
     * goes once converted, {@link #converted}).
     */
    private static Object arrayOrString(B1RequestContext ctx, B1Builtin fn, Object[] held, int index) {
        Object value = held[index];
        if (value instanceof B1Array || value instanceof B1Bytes) return value;
        B1Bytes s = B1Bytes.wrap(CoreArgs.string(host(ctx), value, fn.name, index + 1, fn.paramName(index), "array|string"));
        converted(ctx, held, index);
        return s;
    }
}
