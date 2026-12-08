package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.BuiltinMetadata;

/**
 * A builtin function as B1 links it: its php-src signature (BuiltinMetadata: names, arity, by-reference mask) and
 * the {@link B1BuiltinRegistry.Module} that runs it. Instances are immutable and shared by every request; the
 * request is the context argument.
 *
 * <p>A caller that hands its arguments over ({@link B1RequestContext#moved}: a direct or dynamic call, see
 * B1BytecodeEmit.moveArguments) makes the call own them as php-src's frame does; any other caller (a frameless call
 * site, a callback, call_user_func_array over a variable) lends them. The result is owned by the caller. An
 * argument a named call skipped is
 * {@link B1Callable#OMITTED}: a required one fails here ("not passed"), an optional one reaches the module, which
 * takes the parameter's default.
 */
public final class B1Builtin extends B1Callable {
    /** The name as PHP spells it in messages (lower case). */
    public final String name;
    /** php-src's required and maximum argument counts (maximum Integer.MAX_VALUE: variadic). */
    public final int required, max;
    /** The module that runs this builtin and its id there. */
    final B1BuiltinRegistry.Module module;
    final int id;
    /** {@link B1BuiltinRegistry#INTRINSIC} when B1BytecodeEmit binds direct calls to a B1Builtins entry. */
    public final int intrinsic;
    /** ZEND_SEND_PREFER_REF (array_multisort): its by-reference parameters take a value as it is. */
    final boolean preferRef;
    /** Builtins that accept and forward arbitrary unknown named arguments (call_user_func). */
    final boolean acceptsNamedExtras;
    /** Bitmask of argument positions that may invoke string __toString() conversion (0: none, ~1: skip arg 0, -1: any). */
    private final int convertibleMask;

    /** Builtins outside the array/type modules that never run CoreArgs.string / B1Module.converted on any argument. */
    private static final java.util.Set<String> NO_ARG_FRAME_BUILTINS = java.util.Set.of(
            "call_user_func", "spl_object_id", "spl_object_hash", "get_object_vars", "is_callable", "var_dump",
            "gc_collect_cycles", "gc_enabled", "pdo_drivers", "set_exception_handler", "restore_exception_handler",
            "set_error_handler", "restore_error_handler", "register_shutdown_function", "error_reporting",
            "headers_sent", "http_response_code", "headers_list", "ignore_user_abort", "set_time_limit",
            "get_class", "get_called_class", "get_parent_class", "clone", "class_implements", "class_parents",
            "class_uses", "get_class_methods", "spl_autoload_register", "spl_autoload_unregister",
            "spl_autoload_functions", "iterator_to_array", "iterator_count", "iterator_apply",
            "json_encode", "json_last_error", "json_last_error_msg", "serialize",
            "func_num_args", "func_get_arg", "func_get_args", "get_defined_vars", "compact", "debug_backtrace"
    );
    /** Builtins whose argument #1 is object|string/mixed (never string-converted) while later arguments may convert. */
    private static final java.util.Set<String> SKIP_ARG0_CONVERT_BUILTINS = java.util.Set.of(
            "method_exists", "property_exists", "is_a", "is_subclass_of"
    );

    B1Builtin(String name, BuiltinMetadata.Signature signature, B1BuiltinRegistry.Module module, int id, int intrinsic) {
        super(references(signature), signature.params());
        this.name = name;
        this.required = signature.required();
        this.requiredParams = signature.required();
        this.max = signature.max();
        this.module = module;
        this.id = id;
        this.intrinsic = intrinsic;
        preferRef = signature.refMask().indexOf('2') >= 0;
        acceptsNamedExtras = name.equals("call_user_func");
        if (module instanceof B1ArrayBuiltins || module instanceof B1ArrayExtraBuiltins
                || module instanceof B1TypeBuiltins || NO_ARG_FRAME_BUILTINS.contains(name)) {
            convertibleMask = 0;
        } else if (SKIP_ARG0_CONVERT_BUILTINS.contains(name)) {
            convertibleMask = ~1;
        } else {
            convertibleMask = -1;
        }
        display = name;
        variadic = signature.variadic();
        refTail = signature.variadic() && signature.refMask().endsWith("*");
        if (refTail) hasByRef = true;
        consumes = true;
        takesOwned = true;
    }

    private static boolean[] references(BuiltinMetadata.Signature signature) {
        boolean[] refs = new boolean[signature.params().length];
        for (int i = 0; i < refs.length; i++) refs[i] = signature.byRef(i);
        return refs;
    }

    /** zend_wrong_parameters_count_error. */
    B1Thrown arityError(B1RequestContext ctx, int count) {
        ctx.takeDirectCall(this);
        int expected = count < required ? required : max;
        String limit = required == max ? "exactly" : count < required ? "at least" : "at most";
        return ctx.error("ArgumentCountError", name + "() expects " + limit + " " + expected + " argument"
                + (expected == 1 ? "" : "s") + ", " + count + " given");
    }

    /**
     * zend_handle_undef_args for a parameter a named call skipped: a required one is "not passed", an optional one
     * whose default php-src doesn't know must be passed explicitly; any other optional one reaches the module.
     */
    private void omitted(B1RequestContext ctx, int index) {
        if (index < required) throw ctx.error("ArgumentCountError", name + "(): Argument #" + (index + 1) + " ($"
                + paramName(index) + ") not passed");
        if (!BuiltinMetadata.defaultKnown(name, index)) throw ctx.error("ArgumentCountError", name + "(): Argument #"
                + (index + 1) + " ($" + paramName(index) + ") must be passed explicitly, because the default value is not known");
    }

    private void check(B1RequestContext ctx, int count) {
        if (count < required || count > max) throw arityError(ctx, count);
    }

    @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
        ctx.returnRef = false;
        if (ctx.argFrame != null) return framed(ctx, 0, null, null, null, null);
        if (ctx.moved == this) {
            if (acceptsNamedExtras) return framed(ctx, 0, null, null, null, null);
            ctx.moved = null;
        }
        return call0(ctx);
    }
    @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
        ctx.returnRef = false;
        if (ctx.argFrame != null) return framed(ctx, 1, a, null, null, null);
        if (ctx.moved == this) {
            if (acceptsNamedExtras || B1Object.counted(a)) return framed(ctx, 1, a, null, null, null);
            ctx.moved = null;
        }
        return call1(ctx, a);
    }
    @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        ctx.returnRef = false;
        if (ctx.argFrame != null) return framed(ctx, 2, a, b, null, null);
        if (ctx.moved == this) {
            if (acceptsNamedExtras || B1Object.counted(a) || B1Object.counted(b))
                return framed(ctx, 2, a, b, null, null);
            ctx.moved = null;
        }
        return call2(ctx, a, b);
    }
    @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        ctx.returnRef = false;
        if (ctx.argFrame != null) return framed(ctx, 3, a, b, c, null);
        if (ctx.moved == this) {
            if (acceptsNamedExtras || B1Object.counted(a) || B1Object.counted(b) || B1Object.counted(c))
                return framed(ctx, 3, a, b, c, null);
            ctx.moved = null;
        }
        return call3(ctx, a, b, c);
    }
    @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
        ctx.returnRef = false;
        if (ctx.argFrame != null) return framed(ctx, -1, null, null, null, args);
        if (ctx.moved == this) {
            if (acceptsNamedExtras || anyCounted(args)) return framed(ctx, -1, null, null, null, args);
            ctx.moved = null;
        }
        return call(ctx, args);
    }

    private static boolean anyCounted(Object[] args) {
        for (int i = 0; i < args.length; i++) if (B1Object.counted(args[i])) return true;
        return false;
    }

    private static boolean stringableObject(Object v) {
        return v instanceof B1Object obj && obj.definition().magic(B1Linkage.MAGIC_TO_STRING);
    }

    /** True only when this builtin can run string-conversion OBJ_RELEASE on at least one Stringable object argument. */
    private boolean needsArgFrame(int count, Object a, Object b, Object c, Object[] args) {
        int mask = convertibleMask;
        if (mask == 0) return false;
        if (count < 0) {
            for (int i = 0; i < args.length; i++) {
                if ((i >= 32 || (mask & (1 << i)) != 0) && stringableObject(args[i])) return true;
            }
            return false;
        }
        return count > 0 && (mask & 1) != 0 && stringableObject(a)
                || count > 1 && (mask & 2) != 0 && stringableObject(b)
                || count > 2 && (mask & 4) != 0 && stringableObject(c);
    }
    @Override public Object invokeFrameless1(B1RequestContext ctx, B1Object self, Object a) {
        ctx.returnRef = false;
        if (ctx.argFrame != null) return framed(ctx, -2, a, null, null, null);
        return module.frameless1(ctx, this, a);
    }
    @Override public Object invokeFrameless2(B1RequestContext ctx, B1Object self, Object a, Object b) {
        ctx.returnRef = false;
        if (ctx.argFrame != null) return framed(ctx, -3, a, b, null, null);
        return module.frameless2(ctx, this, a, b);
    }

    private Object call0(B1RequestContext ctx) {
        if (required > 0) throw arityError(ctx, 0);
        return module.run0(ctx, this);
    }
    private Object call1(B1RequestContext ctx, Object a) {
        check(ctx, 1);
        if (a == OMITTED) omitted(ctx, 0);
        return module.run1(ctx, this, a);
    }
    private Object call2(B1RequestContext ctx, Object a, Object b) {
        check(ctx, 2);
        if (a == OMITTED) omitted(ctx, 0);
        if (b == OMITTED) omitted(ctx, 1);
        return module.run2(ctx, this, a, b);
    }
    private Object call3(B1RequestContext ctx, Object a, Object b, Object c) {
        check(ctx, 3);
        if (a == OMITTED) omitted(ctx, 0);
        if (b == OMITTED) omitted(ctx, 1);
        if (c == OMITTED) omitted(ctx, 2);
        return module.run3(ctx, this, a, b, c);
    }
    private Object call(B1RequestContext ctx, Object[] args) {
        check(ctx, args.length);
        for (int i = 0; i < args.length; i++) if (args[i] == OMITTED) omitted(ctx, i);
        return module.run(ctx, this, args);
    }
    /** count: the arguments a, b, c in use, -1 args, -2 and -3 the frameless forms with one and two. */
    private Object dispatch(B1RequestContext ctx, int count, Object a, Object b, Object c, Object[] args) {
        return switch (count) {
            case 0 -> call0(ctx);
            case 1 -> call1(ctx, a);
            case 2 -> call2(ctx, a, b);
            case 3 -> call3(ctx, a, b, c);
            case -2 -> module.frameless1(ctx, this, a);
            case -3 -> module.frameless2(ctx, this, a, b);
            default -> call(ctx, args);
        };
    }

    /**
     * A call whose caller handed its arguments over (ctx.moved), or one made while another builtin's frame is
     * current (its callback's, whose conversions are not that frame's). An owning call is php-src's frame: it
     * releases what remains of its arguments when the module returns (zend_vm_stack_free_args, in order, before a
     * pending exception is raised), and with an object among them it keeps a B1ArgFrame so that a string
     * conversion gives that object up at once.
     */
    private Object framed(B1RequestContext ctx, int count, Object a, Object b, Object c, Object[] args) {
        boolean owns = ctx.moved == this;
        // the frameless forms (-2, -3) carry no args array: their call sites never move arguments (moveArguments)
        if (owns && count < -1) throw new IllegalStateException(name + ": a frameless call owns no arguments");
        if (owns) ctx.moved = null;
        B1Array named = null;
        if (acceptsNamedExtras && ctx.nextNamedExtras != null) {
            named = ctx.nextNamedExtras;
            named.retain();
        }
        B1ArgFrame outer = ctx.argFrame;
        B1ArgFrame frame = owns && needsArgFrame(count, a, b, c, args) ? new B1ArgFrame(this, a, b, c, args) : null;
        if (outer != null || frame != null) ctx.argFrame = frame;
        Object result = null;
        Throwable thrown = null;
        try { result = dispatch(ctx, count, a, b, c, args); }
        catch (Throwable ex) { thrown = ex; }
        finally { if (outer != null || frame != null) ctx.argFrame = outer; }
        if (frame != null) {
            Throwable raised = null;
            boolean resultReleased = thrown != null;
            try { result = frame.left(ctx, result, thrown); }
            catch (Throwable ex) { raised = ex; resultReleased = true; }
            if (named != null) raised = B1Thrown.released(ctx, named, raised);
            if (raised != null) {
                if (!resultReleased) raised = B1Thrown.released(ctx, result, raised);
                B1Thrown.propagate(raised);
            }
            return result;
        }
        if (!owns) {
            Throwable raised = thrown;
            if (named != null) raised = B1Thrown.released(ctx, named, raised);
            if (raised != null) {
                if (thrown == null) raised = B1Thrown.released(ctx, result, raised);
                B1Thrown.propagate(raised);
            }
            return result;
        }
        Throwable raised = thrown;
        if (count < 0) for (Object arg : args) raised = B1Frame.unwindOwned(ctx, arg, raised);
        else {
            if (count > 0) raised = B1Frame.unwindOwned(ctx, a, raised);
            if (count > 1) raised = B1Frame.unwindOwned(ctx, b, raised);
            if (count > 2) raised = B1Frame.unwindOwned(ctx, c, raised);
        }
        if (named != null) raised = B1Thrown.released(ctx, named, raised);
        if (raised == null) return result;
        if (thrown == null) raised = B1Thrown.released(ctx, result, raised);
        B1Thrown.propagate(raised);
        return null;
    }
    @Override Object sparse(B1RequestContext ctx, B1Object self, ShortNamed args) {
        Object[] values = new Object[args.count()];
        for (int i = 0; i < values.length; i++) values[i] = args.at(i);
        return invoke(ctx, self, values);
    }
}
