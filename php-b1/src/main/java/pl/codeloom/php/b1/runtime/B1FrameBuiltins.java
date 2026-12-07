package pl.codeloom.php.b1.runtime;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Builtins that inspect the calling PHP frame. */
final class B1FrameBuiltins extends B1Module {
    private static final int COUNT = 0, ARG = 1, DEFINED = 2, COMPACT = 3, EXTRACT = 4, TRACE = 5, ASSERT = 6, ARGS = 7;

    static void register(B1BuiltinRegistry.Builder registry) {
        B1FrameBuiltins module = new B1FrameBuiltins();
        registry.add("func_num_args", module, COUNT);
        registry.add("func_get_arg", module, ARG);
        registry.add("func_get_args", module, ARGS);
        registry.add("get_defined_vars", module, DEFINED);
        registry.add("compact", module, COMPACT);
        registry.add("extract", module, EXTRACT);
        registry.add("assert", module, ASSERT);
        registry.add("debug_backtrace", module, TRACE);
    }

    @Override protected Object run0(B1RequestContext ctx, B1Builtin fn) {
        switch (fn.id) {
            case COUNT -> {
                boolean direct = ctx.takeDirectCall(fn);
                B1Frame frame = ctx.frame();
                if (frame == null || frame.isTop()) throw ctx.error("Error", "func_num_args() must be called from a function context");
                forbidDynamic(ctx, fn, direct);
                return B1Frame.boxLong(frame.argumentCount());
            }
            case ARGS -> {
                boolean direct = ctx.takeDirectCall(fn);
                B1Frame frame = ctx.frame();
                if (frame == null || frame.isTop()) throw ctx.error("Error", "func_get_args() cannot be called from the global scope");
                forbidDynamic(ctx, fn, direct);
                int n = frame.argumentCount();
                B1Array result = new B1Array(n);
                for (int i = 0; i < n; i++) result.append(ctx, frame.argument(i));
                return result;
            }
            case DEFINED -> {
                boolean direct = ctx.takeDirectCall(fn);
                B1Frame frame = ctx.frame();
                forbidDynamic(ctx, fn, direct);
                return frame.definedVariables(ctx);
            }
            case TRACE -> {
                ctx.takeDirectCall(fn);
                return B1Exception.trace(ctx, ctx.frame(), 1L, 0L);
            }
            default -> {
                return super.run0(ctx, fn);
            }
        }
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        switch (fn.id) {
            case ARG -> {
                boolean direct = ctx.takeDirectCall(fn);
                B1Frame frame = ctx.frame();
                long i = lng(ctx, fn, a, 0);
                if (i < 0) throw valueError(ctx, fn, 0, "must be greater than or equal to 0");
                if (frame == null || frame.isTop()) throw ctx.error("Error", "func_get_arg() cannot be called from the global scope");
                forbidDynamic(ctx, fn, direct);
                if (i >= frame.argumentCount()) throw valueError(ctx, fn, 0,
                        "must be less than the number of the arguments passed to the currently executed function");
                return out(frame.argument((int) i));
            }
            case TRACE -> {
                ctx.takeDirectCall(fn);
                long options = a == B1Callable.OMITTED ? 1L : lng(ctx, fn, a, 0);
                return B1Exception.trace(ctx, ctx.frame(), options, 0L);
            }
            default -> {
                return super.run1(ctx, fn, a);
            }
        }
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        if (fn.id == TRACE) {
            ctx.takeDirectCall(fn);
            long options = a == B1Callable.OMITTED ? 1L : lng(ctx, fn, a, 0);
            long limit = b == B1Callable.OMITTED ? 0L : lng(ctx, fn, b, 1);
            return B1Exception.trace(ctx, ctx.frame(), options, limit);
        }
        return super.run2(ctx, fn, a, b);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        // zend_forbid_dynamic_call: only a direct call site (B1BytecodeEmit.directFrameCall) reaches the caller's frame
        boolean direct = ctx.takeDirectCall(fn);
        B1Frame frame = ctx.frame();
        return switch (fn.id) {
            case COUNT -> {
                if (frame == null || frame.isTop()) throw ctx.error("Error", "func_num_args() must be called from a function context");
                forbidDynamic(ctx, fn, direct);
                yield (long) frame.argumentCount();
            }
            case ARGS -> {
                if (frame == null || frame.isTop()) throw ctx.error("Error", "func_get_args() cannot be called from the global scope");
                forbidDynamic(ctx, fn, direct);
                B1Array result = new B1Array(frame.argumentCount());
                for (int i = 0; i < frame.argumentCount(); i++) result.append(ctx, frame.argument(i));
                yield result;
            }
            case ARG -> {
                long i = lng(ctx, fn, args[0], 0);
                if (i < 0) throw valueError(ctx, fn, 0, "must be greater than or equal to 0");
                if (frame == null || frame.isTop()) throw ctx.error("Error", "func_get_arg() cannot be called from the global scope");
                forbidDynamic(ctx, fn, direct);
                if (i >= frame.argumentCount()) throw valueError(ctx, fn, 0,
                        "must be less than the number of the arguments passed to the currently executed function");
                yield out(frame.argument((int) i));
            }
            case DEFINED -> {
                forbidDynamic(ctx, fn, direct);
                yield frame.definedVariables(ctx);
            }
            case COMPACT -> {
                forbidDynamic(ctx, fn, direct);
                B1Array result = new B1Array(args.length);
                Set<B1Array> path = Collections.newSetFromMap(new IdentityHashMap<>());
                try {
                    for (int i = 0; i < args.length; i++) compact(ctx, frame, result, args[i], i + 1, path);
                } catch (Throwable ex) { throw abandon(ctx, result, ex); }
                yield result;
            }
            case EXTRACT -> extract(ctx, fn, frame, args, direct);
            case ASSERT -> {
                if (B1RequestContext.truth(args[0])) yield true;
                Object description = has(args, 1) ? args[1] : null;
                if (description instanceof B1Object obj && B1Thrown.throwable(obj)) throw new B1Thrown(obj);
                String message = description == null ? "" : ctx.string(description);
                throw ctx.errorWithBuiltinFrame("AssertionError", message, "assert", args);
            }
            case TRACE -> B1Exception.trace(ctx, frame, lng(ctx, fn, args, 0, 1), lng(ctx, fn, args, 1, 0));
            default -> throw new IllegalStateException(fn.name);
        };
    }

    private static void forbidDynamic(B1RequestContext ctx, B1Builtin fn, boolean direct) {
        if (!direct) throw ctx.error("Error", "Cannot call " + fn.name + "() dynamically");
    }

    private static void compact(B1RequestContext ctx, B1Frame frame, B1Array result, Object arg,
                                int position, Set<B1Array> path) {
        if (arg instanceof B1Array array) {
            if (!path.add(array)) throw ctx.error("Error", "Recursion detected");
            try {
                for (int i = 0; i < array.size(); i++) compact(ctx, frame, result, array.valueAt(i), position, path);
            } finally { path.remove(array); }
        } else if (arg instanceof String || arg instanceof B1Bytes) {
            String name = arg.toString();
            if (name.equals("this")) {
                if (frame.calledThis != null) result.put(ctx, arg, frame.calledThis);
                return;
            }
            Object val = frame.symbolValue(ctx, name);
            if (val != B1Frame.UNDEF) result.put(ctx, arg, val);
            else ctx.diagnostic("Warning", "compact(): Undefined variable $" + name);
        } else ctx.diagnostic("Warning", "compact(): Argument #" + position
                + " must be string or array of strings, " + ctx.typeName(arg) + " given");
    }

    private static boolean identifier(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(c == '_' || c >= 128 || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                    || i != 0 && c >= '0' && c <= '9')) return false;
        }
        return true;
    }

    private static long extract(B1RequestContext ctx, B1Builtin fn, B1Frame frame, Object[] args, boolean direct) {
        B1Array array = arr(ctx, fn, deref(args[0]), 0);
        long flags = lng(ctx, fn, args, 1, 0);
        int mode = (int) (flags & ~256L);
        if ((flags & ~256L) < 0 || (flags & ~256L) > 6) throw valueError(ctx, fn, 1, "must be a valid extract type");
        if (mode >= 2 && mode <= 5 && !has(args, 2)) throw valueError(ctx, fn, 2, "is required when using this extract type");
        String prefix = has(args, 2) ? B1Bytes.of(str(ctx, fn, args[2], 2)).toString() : "";
        if (!prefix.isEmpty() && !identifier(prefix)) throw valueError(ctx, fn, 2, "must be a valid identifier");
        forbidDynamic(ctx, fn, direct);
        boolean refs = (flags & 256) != 0;
        if (refs && args[0] instanceof B1Ref ref) array = ref.writable(ctx);
        array.retain();
        try {
            long count = 0;
            for (int i = 0; i < array.size(); i++) {
                Object key = array.keyAt(i);
                String name = key.toString();
                boolean receiver = name.equals("this");
                if (receiver && (mode == 1 || mode == 5 || mode == 6)) continue;
                boolean exists = frame.symbolValue(ctx, name) != B1Frame.UNDEF;
                // php_extract_prefix_if_exists: an undefined compiled variable takes the value under its own name
                boolean unprefixed = mode == 5 && !exists && frame.declaresSymbol(ctx, name);
                if (mode == 1 && exists || (mode == 5 || mode == 6) && !exists && !unprefixed) continue;
                if (mode == 3 && !name.isEmpty() || mode == 4 && (!identifier(name) || receiver)
                        || mode == 2 && (exists || receiver) || mode == 5 && !unprefixed)
                    name = prefix + "_" + name;
                if (!identifier(name)) continue;
                if (name.equals("this")) throw ctx.error("Error", "Cannot re-assign $this");
                if (refs) frame.bindSymbol(ctx, name, array.reference(ctx, key));
                else frame.symbol(ctx, name).set(ctx, array.valueAt(i));
                count++;
            }
            return count;
        } finally { array.release(ctx); }
    }
}
