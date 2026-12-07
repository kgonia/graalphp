package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.Ascii;
import pl.codeloom.php.core.BuiltinMetadata;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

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

    /** Collects a module's builtins (and the internal classes they create) while the table is built. */
    static final class Builder {
        private final Map<String, B1Builtin> table = new LinkedHashMap<>();
        private final Map<String, Supplier<B1RequestContext.ClassDef>> classes = new LinkedHashMap<>();
        private final Map<String, B1Builtin> sapi = new LinkedHashMap<>();

        /**
         * Adds an internal class the module's builtins create (CurlHandle, mysqli, ...): every request gets a fresh
         * definition from the factory (a definition's method sites are request-local).
         */
        void addClass(String name, Supplier<B1RequestContext.ClassDef> factory) {
            if (classes.put(Ascii.lower(name), factory) != null) throw new IllegalStateException("class registered twice: " + name);
        }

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

        /**
         * Adds a function of php -S itself (sapi/cli/php_cli_server.c, not in php-cli's function table, so not in
         * php-src's stubs): no parameters.
         */
        void addSapi(String name, Module module, int id) {
            BuiltinMetadata.Signature signature = new BuiltinMetadata.Signature(name, 0, 0, new String[0], "", false);
            if (table.containsKey(name) || sapi.put(name, new B1Builtin(name, signature, module, id, 0)) != null)
                throw new IllegalStateException("builtin registered twice: " + name);
        }
    }

    private static final Map<String, B1Builtin> TABLE;
    private static final Map<String, B1Builtin> SAPI_TABLE;
    private static final Map<String, Supplier<B1RequestContext.ClassDef>> CLASSES;

    static {
        Builder built = build();
        TABLE = Collections.unmodifiableMap(built.table);
        SAPI_TABLE = Collections.unmodifiableMap(built.sapi);
        CLASSES = Collections.unmodifiableMap(built.classes);
    }

    private static Builder build() {
        Builder builder = new Builder();
        B1CoreBuiltins.register(builder);
        B1ClassBuiltins.register(builder);
        B1FrameBuiltins.register(builder);
        B1StringBuiltins.register(builder);
        B1HashBuiltins.register(builder);
        B1ArrayBuiltins.register(builder);
        B1MathBuiltins.register(builder);
        B1TypeBuiltins.register(builder);
        B1OutputBuiltins.register(builder);
        B1PcreBuiltins.register(builder);
        B1JsonBuiltins.register(builder);
        B1MbBuiltins.register(builder);
        B1HtmlBuiltins.register(builder);
        B1DateBuiltins.register(builder);
        // W3-3b modules register below (keep the markers; insert directly after one)
        // W3-3b serialize
        B1SerializeBuiltins.register(builder);

        // W3-3b date

        // W3-3b files
        B1FileBuiltins.register(builder);
        B1StreamBuiltins.register(builder);
        B1UserWrappers.register(builder);

        // W3-3b mysqli
        B1MysqliBuiltins.register(builder);

        // W3-3b curl
        B1CurlBuiltins.register(builder);

        // W3-3b misc
        B1TextBuiltins.register(builder);
        B1UrlBuiltins.register(builder);
        B1BinaryBuiltins.register(builder);
        B1PasswordBuiltins.register(builder);

        // W3-3b random
        B1RandomBuiltins.register(builder);
        B1Random.register(builder);
        B1ArrayExtraBuiltins.register(builder);
        B1SystemBuiltins.register(builder);
        // W5-8 coverage
        B1ShellBuiltins.register(builder);
        B1XmlParserBuiltins.register(builder);

        // W3-3b xml
        B1XmlBuiltins.register(builder);
        // W4 filter
        B1FilterBuiltins.register(builder);
        // W5-7 web production pack
        B1OpenSslBuiltins.register(builder);
        B1ZlibBuiltins.register(builder);
        B1WebBuiltins.register(builder);
        B1WebBuiltins.registerSapi(builder);
        B1SessionBuiltins.register(builder);

        return builder;
    }

    /** Installs the internal classes the builtins create into a new request's class table (fresh definitions). */
    static void installClasses(Map<String, B1RequestContext.ClassDef> into) {
        CLASSES.forEach((lower, factory) -> into.put(lower, factory.get()));
        B1XmlBuiltins.installClasses(into);
        B1SplClasses.installClasses(into);
        B1WeakClasses.installClasses(into);
        B1PdoClasses.install(into);
    }

    /**
     * A final internal class whose objects only builtins make (zend_class_entry with a get_constructor that refuses
     * {@code new}): {@code new Name()} throws Error with php-src's message ("Cannot directly construct CurlHandle,
     * use curl_init() instead"). Its objects are {@link B1InternalObject}s with the declared properties given.
     */
    static B1RequestContext.ClassDef internalClass(String name, String constructError, List<String> properties) {
        B1Callable refuse = new B1Callable(new boolean[0], new String[0]) {
            private B1Thrown refuse(B1RequestContext ctx) { return ctx.error("Error", constructError); }
            @Override public Object invoke0(B1RequestContext ctx, B1Object self) { throw refuse(ctx); }
            @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { throw refuse(ctx); }
            @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { throw refuse(ctx); }
            @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { throw refuse(ctx); }
        };
        refuse.display = name + "::__construct";
        return new B1RequestContext.ClassDef(name, properties, Map.of("__construct", refuse));
    }

    /** Every builtin by folded name, in registration order. */
    public static Map<String, B1Builtin> table() {
        return TABLE;
    }

    /** php -S's own functions by folded name, which a web SAPI host's requests link ({@link B1RequestContext#useHttpSapi}). */
    public static Map<String, B1Builtin> sapiTable() {
        return SAPI_TABLE;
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
