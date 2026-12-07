package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;

/**
 * What B1's builtin modules share: zend_parse_parameters through the shared {@link CoreArgs} (with the builtin's
 * php-src name and parameter names), results as B1 values, and the request's state. A module borrows its arguments
 * (B1Builtin owns them for the call when its caller handed them over, and releases them when the module returns);
 * results are owned (strings are not counted; a borrowed array or object is handed out through retain).
 */
abstract class B1Module extends B1BuiltinRegistry.Module {
    static B1CoreHost host(B1RequestContext ctx) { return ctx.builtins().host; }
    static B1BuiltinState state(B1RequestContext ctx) { return ctx.builtins(); }

    // ------------------------------------------------------------------ parameters (index is 0-based)

    static byte[] str(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        if (value instanceof B1Bytes b) return b.raw();
        return CoreArgs.string(host(ctx), value, fn.name, index + 1, fn.paramName(index));
    }
    static byte[] str(B1RequestContext ctx, B1Builtin fn, Object[] args, int index, byte[] missing) {
        return has(args, index) ? str(ctx, fn, args[index], index) : missing;
    }
    /** ?string: null (or not passed) is null. */
    static byte[] nullableStr(B1RequestContext ctx, B1Builtin fn, Object[] args, int index) {
        if (!has(args, index) || args[index] == null) return null;
        return CoreArgs.string(host(ctx), args[index], fn.name, index + 1, fn.paramName(index), "?string");
    }
    static long lng(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        if (value instanceof Long n) return n;
        return CoreArgs.integer(host(ctx), value, fn.name, index + 1, fn.paramName(index));
    }
    static long lng(B1RequestContext ctx, B1Builtin fn, Object[] args, int index, long missing) {
        return has(args, index) ? lng(ctx, fn, args[index], index) : missing;
    }
    /** ?int: null (or not passed) is null. */
    static Long nullableLng(B1RequestContext ctx, B1Builtin fn, Object[] args, int index) {
        if (!has(args, index) || args[index] == null) return null;
        return CoreArgs.integer(host(ctx), args[index], fn.name, index + 1, fn.paramName(index), "?int");
    }
    static double dbl(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        if (value instanceof Double d) return d;
        return CoreArgs.number(host(ctx), value, fn.name, index + 1, fn.paramName(index));
    }
    static Number number(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        return CoreArgs.intOrFloat(host(ctx), value, fn.name, index + 1, fn.paramName(index));
    }
    static boolean bool(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        if (value instanceof Boolean flag) return flag;
        return CoreArgs.bool(host(ctx), value, fn.name, index + 1, fn.paramName(index));
    }
    static boolean bool(B1RequestContext ctx, B1Builtin fn, Object[] args, int index, boolean missing) {
        return has(args, index) ? bool(ctx, fn, args[index], index) : missing;
    }
    static B1Array arr(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        if (value instanceof B1Array a) return a;
        throw CoreArgs.typeError(host(ctx), fn.name, index + 1, fn.paramName(index), "array", value);
    }
    static B1Thrown typeError(B1RequestContext ctx, B1Builtin fn, int index, String type, Object value) {
        return (B1Thrown) CoreArgs.typeError(host(ctx), fn.name, index + 1, fn.paramName(index), type, value);
    }
    static B1Thrown valueError(B1RequestContext ctx, B1Builtin fn, int index, String rest) {
        return (B1Thrown) CoreArgs.valueError(host(ctx), fn.name, index + 1, fn.paramName(index), rest);
    }

    /** A by-reference parameter's variable: the reference the caller sent (null when it sent a value). */
    static B1Ref ref(Object value) { return value instanceof B1Ref r ? r : null; }
    /** A by-reference parameter's value. */
    static Object deref(Object value) { return value instanceof B1Ref r ? r.get() : value; }
    /** Stores an owned value into a by-reference out parameter (a value passed instead is dropped). */
    static void assign(B1RequestContext ctx, Object place, Object owned) {
        try { if (place instanceof B1Ref r) r.set(ctx, owned); }
        finally { B1Object.release(ctx, owned); }
    }

    /**
     * Counts borrowed arguments for a call that runs PHP code (a callback, __toString), as php-src's call frame
     * holds them: clearing the caller's variables meanwhile destroys nothing in use. {@link #release} gives them up.
     * A builtin holds them before it converts any of them, since a conversion is already PHP code.
     */
    static Object[] hold(Object... values) {
        for (Object value : values) B1Object.retain(value);
        return values;
    }
    /**
     * Held argument index, which a string parameter converted: zend_parse_arg_str_weak's OBJ_RELEASE replaces it
     * with the string in php-src's frame. The call's own reference (when its caller handed the arguments over, see
     * B1ArgFrame) and the hold both go now, so its destructor runs here when nothing else owns it; a throw from it is
     * pending until the builtin returns (B1ArgFrame). held[index] must be argument index.
     */
    static void converted(B1RequestContext ctx, Object[] held, int index) {
        Object value = held[index];
        held[index] = null;
        ctx.argumentConverted(null, index, value);
        ctx.releaseHeld(value);
    }
    /** Gives up what {@link #hold} took; a destructor's throw goes on once all are released. */
    static void release(B1RequestContext ctx, Object[] held) {
        B1Thrown.propagate(release(ctx, held, null));
    }
    /**
     * Gives up what {@link #hold} took after an operation whose own throw (or null) is pending: a destructor's throw
     * is chained onto it (php-src makes the pending exception the newer one's previous). Returns the throw to raise.
     */
    static Throwable release(B1RequestContext ctx, Object[] held, Throwable pending) {
        for (Object value : held) pending = B1Thrown.released(ctx, value, pending);
        return pending;
    }
    /**
     * A callback a builtin checked (zend_fcall_info_cache): its method, the object that binds and the callable value
     * (a closure's scope). The object is pinned ({@link B1Object#pin}) in the same step that resolves the method, so
     * the calls reach it whatever later PHP code (another argument's __toString, a deprecation's output handler, a
     * collection) does to the variable it came from; {@link #unpinned} gives it up.
     */
    record Checked(B1Callable fn, B1Object self, Object callback) {
        /** Calls the callback with borrowed arguments; the result is owned. */
        Object call(B1RequestContext ctx, Object... args) { return ctx.callChecked(fn, self, callback, args); }
    }
    /**
     * Checks a callable argument as zend_parse_arg_func does (a TypeError with php-src's reason) and pins the object
     * it binds at once. Null for a null callback when nullable. Every way out of the builtin from here on gives
     * the pin up through {@link #unpinned}.
     */
    static Checked checked(B1RequestContext ctx, B1Builtin fn, Object callback, int index, boolean nullable) {
        if (callback != null) {
            // a relative callable binds the caller's $this when it is one of the class's (zend_is_callable_check_class)
            B1RequestContext.ResolvedCallable relative = ctx.resolveRelativeCallable(fn, callback, index, nullable);
            if (relative != null) return new Checked(relative.target(), B1Object.pin(relative.self()), callback);
        }
        B1Callable target = B1ArrayBuiltins.callback(ctx, fn, callback, index, nullable);
        return target == null ? null : pinned(ctx, target, callback);
    }
    /** A resolved callback with its object pinned; nothing runs between resolving and pinning. */
    static Checked pinned(B1RequestContext ctx, B1Callable target, Object callback) {
        Object invoked = B1RequestContext.closureCallback(callback);
        return new Checked(target, B1Object.pin(ctx.receiver(invoked)), invoked);
    }
    /** Gives up a {@link #checked} callback's pin (none: nothing); returns the throw to raise. */
    static Throwable unpinned(B1RequestContext ctx, Checked checked, Throwable pending) {
        return checked == null ? pending : B1Object.unpinned(ctx, checked.self(), pending);
    }
    /**
     * A result built partway when building it threw: it is released (and the values it took with it), and the
     * throw goes on; a destructor's throw meanwhile is chained onto it.
     */
    static RuntimeException abandon(B1RequestContext ctx, Object partial, Throwable thrown) {
        Throwable pending = B1Thrown.released(ctx, partial, thrown);
        if (pending instanceof Error error) throw error;
        return pending instanceof RuntimeException ex ? ex : new IllegalStateException(pending);
    }

    // ------------------------------------------------------------------ results

    /** A string result: the input itself when the core returned its bytes unchanged. */
    static B1Bytes text(Object input, byte[] view, byte[] result) {
        if (result == view && input instanceof B1Bytes b) return b;
        return B1Bytes.wrap(result == view ? result.clone() : result);
    }
    static B1Bytes text(byte[] fresh) { return B1Bytes.wrap(fresh); }
    static B1Bytes ascii(String s) { return B1Bytes.ofUtf8(s); }
    /** A value read from a container, handed out as the call's (owned) result. */
    static Object out(Object borrowed) { return B1Object.retain(borrowed); }
}
