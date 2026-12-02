package pl.codeloom.php.b1.runtime;

/**
 * The arguments a builtin call owns as php-src's call frame does, when its caller handed them over
 * ({@link B1RequestContext#moved}) and one of them is an object. A string parameter's conversion gives its object up
 * at once ({@link #converted}: zend_parse_arg_str_weak's OBJ_RELEASE, whose destructor runs there when the frame was
 * the last owner); the others go when the call returns ({@link #left}: zend_vm_stack_free_args).
 *
 * <p>A destructor's throw during the call is pending, as EG(exception) is in php-src: the builtin goes on, but no
 * PHP code runs for it (a __toString or a callback: zend_call_function returns at once), its argument errors are
 * dropped (zend_argument_error_variadic returns while an exception is set), a throw of its own takes the pending one
 * as its previous, and the call ends with it, its result released.
 *
 * <p>{@link B1RequestContext#argFrame} is the running builtin call's frame (null when it has none); fibers keep their
 * own with their parked frames.
 */
final class B1ArgFrame {
    private final B1Builtin fn;
    /** Positional arguments 0..2 of a call with at most three, or every argument (a copy) of a longer one. */
    private Object a, b, c;
    private final Object[] rest;
    /** A destructor's throw since a conversion gave its object up (EG(exception)); null when none. */
    private Throwable pending;

    B1ArgFrame(B1Builtin fn, Object a, Object b, Object c, Object[] args) {
        this.fn = fn;
        this.a = a;
        this.b = b;
        this.c = c;
        rest = args == null ? null : args.clone();
    }

    /** Whether one of the arguments is an object, whose conversion php-src's frame would release. */
    static boolean anyObject(int count, Object a, Object b, Object c, Object[] args) {
        if (count < 0) {
            for (Object arg : args) if (arg instanceof B1Object) return true;
            return false;
        }
        return count > 0 && a instanceof B1Object || count > 1 && b instanceof B1Object || count > 2 && c instanceof B1Object;
    }

    Throwable pending() { return pending; }

    /**
     * Argument index of the builtin named function was converted from value: the frame gives value up now when it
     * still owns that argument. Another builtin or method converting (a callback's) is not this frame's.
     */
    void converted(B1RequestContext ctx, String function, int index, Object value) {
        if (!(value instanceof B1Object) || function != null && !function.equals(fn.name)) return;
        if (rest != null) {
            if (index < 0 || index >= rest.length || rest[index] != value) return;
            rest[index] = null;
        } else if (index == 0 && a == value) a = null;
        else if (index == 1 && b == value) b = null;
        else if (index == 2 && c == value) c = null;
        else return;
        release(ctx, value);
    }

    /** Releases a value the builtin itself counted; a destructor's PHP throw becomes (or chains onto) the pending one. */
    void release(B1RequestContext ctx, Object value) {
        try { B1Object.release(ctx, value); }
        catch (B1Thrown ex) { pending = B1Thrown.chain(ctx, ex, pending); }
    }

    /**
     * The call returned result (null when it threw thrown): the remaining arguments are released in order and the
     * call ends as php-src's does with a pending exception. Returns the result or throws.
     */
    Object left(B1RequestContext ctx, Object result, Throwable thrown) {
        Throwable raised = pending;
        if (thrown != null && thrown != raised) {
            if (raised != null && argumentError(thrown)) B1Object.release(ctx, ((B1Thrown) thrown).exception);
            else raised = B1Thrown.chain(ctx, thrown, raised);
        }
        pending = null;
        if (rest != null) for (Object value : rest) raised = B1Frame.unwindOwned(ctx, value, raised);
        else {
            raised = B1Frame.unwindOwned(ctx, a, raised);
            raised = B1Frame.unwindOwned(ctx, b, raised);
            raised = B1Frame.unwindOwned(ctx, c, raised);
        }
        a = b = c = null;
        if (raised == null) return result;
        if (thrown == null) raised = B1Thrown.released(ctx, result, raised);
        B1Thrown.propagate(raised);
        return null;
    }

    /** zend_argument_error and the ZPP errors ("f(): Argument #n ..."), which php-src skips while an exception is set. */
    private boolean argumentError(Throwable thrown) {
        if (!(thrown instanceof B1Thrown t) || t.exception.read("message") == null) return false;
        return t.exception.read("message").toString().startsWith(fn.name + "(): Argument #");
    }
}
