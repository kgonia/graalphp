package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.BuiltinMetadata;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The builtin functions B1 links, one immutable table for every request (no request state: B1-04, B1-11). Each
 * entry is a {@link B1Builtin}: the function's php-src signature from the shared {@link BuiltinMetadata} (folded
 * name, required and maximum argument counts, parameter names, by-reference mask), whether B1BytecodeEmit binds
 * direct calls to an intrinsic, and the {@link Module} whose dispatch runs it. A request's function table starts
 * as this table ({@link B1RequestContext#registeredBuiltins()} reads it); PHP forbids redeclaring a builtin.
 *
 * <p>The modules hold no state: what a builtin keeps between calls (json_last_error(), the output buffers, the
 * PCRE2 match context, ...) lives in the request's {@link B1BuiltinState}.
 */
public final class B1BuiltinRegistry {
    private B1BuiltinRegistry() {
    }

    /** The builtin has a direct entry in B1Builtins, which B1BytecodeEmit calls for a call by name (B1Analysis.INTRINSICS). */
    public static final int INTRINSIC = 1;

    /**
     * A group of builtins and their dispatch: {@link #run} takes the arguments as an array (named calls' skipped
     * optional ones are {@link B1Callable#OMITTED}); a module overrides the fixed-arity entries for builtins that
     * should not allocate one.
     */
    public abstract static class Module {
        private static final Object[] NONE = {};

        protected abstract Object run(B1RequestContext ctx, B1Builtin fn, Object[] args);

        protected Object run0(B1RequestContext ctx, B1Builtin fn) {
            return run(ctx, fn, NONE);
        }

        protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
            return run(ctx, fn, new Object[] {a});
        }

        protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
            return run(ctx, fn, new Object[] {a, b});
        }

        protected Object run3(B1RequestContext ctx, B1Builtin fn, Object a, Object b, Object c) {
            return run(ctx, fn, new Object[] {a, b, c});
        }

        /** A direct call's entries (Zend's frameless handlers: B1BytecodeEmit binds implode's). */
        protected Object frameless1(B1RequestContext ctx, B1Builtin fn, Object a) {
            return fn.invoke1(ctx, null, a);
        }

        protected Object frameless2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
            return fn.invoke2(ctx, null, a, b);
        }

        /** The argument at index, or OMITTED past the end. */
        protected static Object arg(Object[] args, int index) {
            return index < args.length ? args[index] : B1Callable.OMITTED;
        }

        /** Whether the argument at index was passed. */
        protected static boolean has(Object[] args, int index) {
            return index < args.length && args[index] != B1Callable.OMITTED;
        }
    }

    /** Collects a module's builtins while the table is built. */
    static final class Builder {
        private final Map<String, B1Builtin> table = new LinkedHashMap<>();

        /** Adds a builtin by its folded name; its signature is php-src's. */
        void add(String name, Module module, int id) {
            add(name, module, id, 0);
        }

        void add(String name, Module module, int id, int intrinsic) {
            BuiltinMetadata.Signature signature = BuiltinMetadata.signature(name);
            if (signature == null) throw new IllegalStateException("PHP 8.5 has no builtin " + name);
            if (table.put(name, new B1Builtin(name, signature, module, id, intrinsic)) != null)
                throw new IllegalStateException("builtin registered twice: " + name);
        }
    }

    private static final Map<String, B1Builtin> TABLE = build();

    private static Map<String, B1Builtin> build() {
        Builder builder = new Builder();
        B1CoreBuiltins.register(builder);
        B1StringBuiltins.register(builder);
        B1ArrayBuiltins.register(builder);
        B1MathBuiltins.register(builder);
        B1TypeBuiltins.register(builder);
        B1OutputBuiltins.register(builder);
        B1PcreBuiltins.register(builder);
        B1JsonBuiltins.register(builder);
        B1MbBuiltins.register(builder);
        B1HtmlBuiltins.register(builder);
        B1DateBuiltins.register(builder);
        return Collections.unmodifiableMap(builder.table);
    }

    /** Every builtin by folded name, in registration order. */
    public static Map<String, B1Builtin> table() {
        return TABLE;
    }

    /** A builtin by folded name, or null. */
    public static B1Builtin builtin(String folded) {
        return TABLE.get(folded);
    }

    /** The folded names of every builtin, sorted. */
    public static Set<String> names() {
        return Collections.unmodifiableSet(new TreeSet<>(TABLE.keySet()));
    }
}
