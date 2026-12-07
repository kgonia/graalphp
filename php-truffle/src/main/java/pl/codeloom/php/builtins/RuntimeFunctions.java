package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.object.DynamicObjectLibrary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CookieCore;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.DefinedConstants;
import pl.codeloom.php.core.SystemCore;
import pl.codeloom.php.bytecode.NamedExtras;
import pl.codeloom.php.bytecode.SpreadArguments;
import pl.codeloom.php.nodes.vars.PropNode;
import pl.codeloom.php.runtime.ArrayKey;
import pl.codeloom.php.runtime.Backtrace;
import pl.codeloom.php.runtime.Callables;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpClass;
import pl.codeloom.php.runtime.PhpClosure;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpFunction;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.PhpObject;
import pl.codeloom.php.runtime.PhpRef;
import pl.codeloom.php.runtime.SourceLocation;
import pl.codeloom.php.runtime.Str;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Map;

/**
 * The script's lifecycle and the CLI environment: exit, shutdown functions, clone, assert, the HTTP header
 * functions (no-ops in CLI, as in php-cli), the environment and PHP's self-description.
 */
final class RuntimeFunctions {
    private RuntimeFunctions() {
    }

    /** The extensions whose functions Truffle PHP provides (extension_loaded, get_loaded_extensions). */
    static final java.util.Set<String> EXTENSIONS = new java.util.TreeSet<>(java.util.List.of("core", "standard",
            "date", "pcre", "json", "mbstring", "ctype", "hash", "spl", "random", "mysqli", "curl", "filter",
            "openssl", "zlib"));

    private static final Callables.Parameter CALL_USER_FUNC = new Callables.Parameter("call_user_func", 1, false);
    private static final Callables.Parameter CALL_USER_FUNC_ARRAY =
            new Callables.Parameter("call_user_func_array", 1, false);
    private static final Callables.Parameter FORWARD_STATIC_CALL =
            new Callables.Parameter("forward_static_call", 1, false);
    private static final Callables.Parameter FORWARD_STATIC_CALL_ARRAY =
            new Callables.Parameter("forward_static_call_array", 1, false);

    static void register(Registry r) {
        // ---- lifecycle ----
        r.fn("exit", (context, a) -> exit(context, Args.get(a, 0, 0L)));
        r.fn("die", (context, a) -> exit(context, Args.get(a, 0, 0L)));
        r.fn("register_shutdown_function", (context, a) -> {
            // resolved now, from this scope, and kept (php-src's fci_cache): the shutdown runs from no scope
            Callables.Target target = Callables.parameter(context, Args.get(a, 0),
                    new Callables.Parameter("register_shutdown_function", 1, false));
            context.addShutdownFunction(Args.get(a, 0), target,
                    Arrays.copyOfRange(a, PhpFunction.ARG_FIRST + 1, a.length));
            return PhpNull.NULL;
        });
        r.fn("clone", (context, a) -> cloneObject(context, Args.get(a, 0), Args.get(a, 1, PhpNull.NULL)));
        // zend.assertions = -1, as in production: assert() is compiled out and returns true
        r.fn("assert", a -> Boolean.TRUE);
        r.fn("call_user_func", (context, a) -> {
            Callables.Target target = Callables.parameter(context, Args.get(a, 0), CALL_USER_FUNC);
            // its extra named arguments go on to the callable (Z_PARAM_VARIADIC_WITH_NAMED)
            PhpArray named = NamedExtras.forwarded(a, 1);
            if (named != null) {
                return callArray(target, named);
            }
            return target.call(Arrays.copyOfRange(a, PhpFunction.ARG_FIRST + 1, a.length));
        });
        // zend_call_function with the array as named_params: its string keys name parameters
        r.fn("call_user_func_array", (context, a) -> callArray(Callables.parameter(context, Args.get(a, 0),
                CALL_USER_FUNC_ARRAY), Args.array(a, 1, "call_user_func_array", "args")));
        // the called class of the calling code goes on to the callee (late static binding)
        r.fn("forward_static_call", (context, a) -> callArray(forwarded(Callables.parameter(context, Args.get(a, 0),
                FORWARD_STATIC_CALL), "forward_static_call"), pl.codeloom.php.runtime.Refcount.pendingTemporary(PhpArray.list(
                Arrays.copyOfRange(a, PhpFunction.ARG_FIRST + 1, a.length)))));
        r.fn("forward_static_call_array", (context, a) -> callArray(forwarded(Callables.parameter(context,
                Args.get(a, 0), FORWARD_STATIC_CALL_ARRAY), "forward_static_call_array"), Args.array(a, 1, "forward_static_call_array", "args")));
        r.fn("set_time_limit", a -> Boolean.TRUE);
        r.fn("getmypid", a -> ProcessHandle.current().pid());
        r.fn("ignore_user_abort", a -> 0L);
        // PG(connection_status): CONNECTION_NORMAL, the CLI's (a request's connection isn't watched)
        r.fn("php_sapi_name", (context, a) -> {
            Args.arity(a, "php_sapi_name", 0, 0);
            return Str.of(context.response() != null ? "cgi-fcgi" : "cli");
        });
        r.fn("ini_parse_quantity", (context, a) -> {
            Args.arity(a, "ini_parse_quantity", 1, 1);
            long[] result = new long[1];
            String error = Ini.parseQuantity(Str.java(Args.string(context, a, 0, "ini_parse_quantity", "shorthand",
                    false)), result);
            if (error != null) {
                ErrorFunctions.raise(context, ErrorFunctions.E_WARNING, Str.of(error), SourceLocation.current());
            }
            return result[0];
        });
        r.fn("connection_status", (context, a) -> {
            Args.arity(a, "connection_status", 0, 0);
            return 0L;
        });
        r.fn("connection_aborted", (context, a) -> {
            Args.arity(a, "connection_aborted", 0, 0);
            return 0L;
        });
        r.fn("flush", (context, a) -> {
            context.flush();
            return PhpNull.NULL;
        });

        // ---- HTTP headers and cookies: the CGI SAPI's response; php-cli sends none ----
        r.fn("header", (context, a) -> {
            if (context.response() != null && headersNotSent(context, "Cannot modify header information")) {
                context.response().header(Str.java(Args.str(a, 0)), Args.bool(a, 1, true), (int) Args.lng(a, 2, 0));
            }
            return PhpNull.NULL;
        });
        r.fn("header_remove", (context, a) -> {
            if (context.response() != null && headersNotSent(context, "Cannot modify header information")) {
                context.response().remove(Args.has(a, 0) && Args.get(a, 0) != PhpNull.NULL
                        ? Str.java(Args.str(a, 0)) : null);
            }
            return PhpNull.NULL;
        });
        // headers_sent(&$filename, &$line): where the output that sent them started
        r.fn("headers_sent", "11", (context, a) -> {
            boolean sent = context.response() != null && context.response().isSent();
            SourceLocation start = sent ? context.response().outputStart() : null;
            if (Args.has(a, 0)) {
                Args.ref(a, 0).set(start != null ? Str.of(start.file()) : Str.EMPTY);
            }
            if (Args.has(a, 1)) {
                Args.ref(a, 1).set(start != null ? (long) start.line() : 0L);
            }
            return sent;
        });
        r.fn("headers_list", (context, a) -> context.response() == null ? new PhpArray()
                : PhpArray.ofStrings(context.response().headers().toArray(new String[0])));
        r.fn("http_response_code", (context, a) -> {
            if (context.response() == null) {
                return Boolean.FALSE;
            }
            long previous = context.response().status();
            if (Args.has(a, 0) && Args.get(a, 0) != PhpNull.NULL) {
                // PHP_FUNCTION(http_response_code): no new code once the headers are out
                if (context.response().isSent()) {
                    SourceLocation start = context.response().outputStart();
                    ErrorFunctions.raise(context, ErrorFunctions.E_WARNING, Str.of(start != null
                            ? "http_response_code(): Cannot set response code - headers already sent (output started at " + start.file()
                            + ":" + start.line() + ")" : "http_response_code(): Cannot set response code - headers already sent"),
                            SourceLocation.current());
                    return Boolean.FALSE;
                }
                context.response().setStatus((int) Args.lng(a, 0, 200));
            }
            return previous;
        });
        r.fn("setcookie", (context, a) -> cookie(context, a, false));
        r.fn("setrawcookie", (context, a) -> cookie(context, a, true));

        // ---- environment and self-description ----
        r.fn("getenv", (context, a) -> {
            Args.arity(a, "getenv", 0, 2);
            TruffleString name = Args.has(a, 0) ? Args.string(context, a, 0, "getenv", "name", true) : null;
            if (Args.has(a, 1)) {
                Args.bool(context, a, 1, "getenv", "local_only");
            }
            return SystemCore.getenv(TruffleCoreHost.of(context), name == null ? null : Str.bytes(name));
        });
        r.fn("putenv", (context, a) -> putenv(context, a));
        r.fn("phpversion", a -> Args.has(a, 0) ? (Object) Boolean.FALSE : Str.of("8.5.12"));
        r.fn("php_uname", (context, a) -> {
            Args.arity(a, "php_uname", 0, 1);
            byte[] mode = Args.has(a, 0) ? Str.bytes(Args.string(context, a, 0, "php_uname", "mode", false))
                    : new byte[] {'a'};
            return Str.of(SystemCore.uname(TruffleCoreHost.of(context), mode));
        });
        r.fn("get_loaded_extensions", a -> PhpArray.ofStrings(EXTENSIONS.toArray(new String[0])));
        r.fn("error_log", (context, a) -> errorLog(context, Str.bytes(Args.str(a, 0))));
        // the trace without debug_backtrace's own frame (php-src's skip_last)
        r.fn("debug_backtrace", a -> Backtrace.here((int) Args.lng(a, 0, Backtrace.PROVIDE_OBJECT),
                (int) Args.lng(a, 1, 0), 1));
        r.fn("debug_print_backtrace", (context, a) -> {
            context.write(Backtrace.traceToString(Backtrace.here((int) Args.lng(a, 0, 0), (int) Args.lng(a, 1, 0), 1),
                    false));
            return PhpNull.NULL;
        });
        r.fn("get_defined_constants", (context, a) -> Args.has(a, 0) && CoreArgs.bool(TruffleCoreHost.of(context),
                Args.get(a, 0), "get_defined_constants", 1, "categorize") ? categorizedConstants(context)
                : context.constantsArray());
        r.fn("gc_collect_cycles", a -> 0L);
        // php-src's gc_enable/gc_disable alter zend.enable_gc; the cycle collector's numbers (gc_status) need not
        // match (D18, answer 2): no collection has run
        r.fn("gc_enable", (context, a) -> {
            context.ini().set("zend.enable_gc", "1");
            return PhpNull.NULL;
        });
        r.fn("gc_disable", (context, a) -> {
            context.ini().set("zend.enable_gc", "0");
            return PhpNull.NULL;
        });
        r.fn("gc_enabled", (context, a) -> context.ini().gcEnabled());
        r.fn("gc_mem_caches", a -> 0L);
        r.fn("gc_status", a -> gcStatus());
        r.fn("memory_get_usage", a -> Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        r.fn("memory_get_peak_usage", a -> Runtime.getRuntime().totalMemory());
    }

    /** gc_status()'s keys, in php-src 8.3+'s order. */
    @TruffleBoundary
    private static PhpArray gcStatus() {
        PhpArray status = new PhpArray();
        status.put(Str.of("runs"), 0L);
        status.put(Str.of("collected"), 0L);
        status.put(Str.of("threshold"), 10001L);
        status.put(Str.of("roots"), 0L);
        status.put(Str.of("running"), false);
        status.put(Str.of("protected"), false);
        status.put(Str.of("full"), false);
        status.put(Str.of("buffer_size"), 16384L);
        status.put(Str.of("application_time"), 0.0);
        status.put(Str.of("collector_time"), 0.0);
        status.put(Str.of("destructor_time"), 0.0);
        status.put(Str.of("free_time"), 0.0);
        return status;
    }

    @TruffleBoundary
    private static Object exit(PhpContext context, Object status) {
        if (status instanceof TruffleString message) {
            context.write(message);
            context.exit(0);
        }
        context.exit((int) Convert.toLong(status));
        return PhpNull.NULL;
    }

    /** error_log() with no error_log ini: the SAPI's logger, which in php-cli writes the message and \n to stderr. */
    @TruffleBoundary
    private static Object errorLog(PhpContext context, byte[] message) {
        try {
            if (context.response() == null) {
                context.flush(); // php-cli writes echo unbuffered, so it comes before the message
            }
            OutputStream err = context.getEnv().err();
            err.write(message);
            err.write('\n');
            err.flush();
            return Boolean.TRUE;
        } catch (IOException e) {
            return Boolean.FALSE;
        }
    }

    /**
     * clone(): a shallow copy (arrays copy on write), __clone() on the copy, then each of withProperties written
     * as the calling scope writes it (zend_objects_clone_obj_with), readonly ones writable once more.
     */
    @TruffleBoundary
    private static Object cloneObject(PhpContext context, Object value, Object withProperties) {
        if (value instanceof PhpClosure closure) {
            // zend_closure_clone: a new closure of the same function, scope, $this and variables
            return ClosureMethods.copy(closure);
        }
        if (!(value instanceof PhpObject object)) {
            throw new PhpError("TypeError", "clone(): Argument #1 ($object) must be of type object, "
                    + Convert.debugType(value) + " given");
        }
        if (withProperties != PhpNull.NULL && !(withProperties instanceof PhpArray)) {
            throw new PhpError("TypeError", "clone(): Argument #2 ($withProperties) must be of type array, "
                    + Convert.debugType(withProperties) + " given");
        }
        PhpClass.ObjectHandlers handlers = object.getPhpClass().getHandlers();
        if (handlers != null && handlers.uncloneable()) {
            throw new PhpError("Trying to clone an uncloneable object of class " + object.getPhpClass().getName());
        }
        PhpFunction cloner = object.getPhpClass().findMethod("__clone");
        if (cloner != null && !cloner.isPublic()) {
            // ZEND_CLONE checks __clone from the executing function's scope
            PhpClass self = Callables.callerClass(context, "self");
            String scope = self == null ? null : self.getLowerName();
            if (!object.getPhpClass().canCall(cloner, "__clone", scope)) {
                throw object.getPhpClass().callError(cloner.getName(), scope);
            }
        }
        if (handlers != null && handlers.cloneObject() != null) {
            // a built-in class's clone_obj
            return handlers.cloneObject().apply(object);
        }
        PhpObject real = object.initialized();
        if (real != object) {
            // an initialized proxy's clone proxies its instance's clone; no __clone() on the proxy
            PhpObject proxy = new PhpObject(object.getPhpClass().getRootShape(), object.getPhpClass(),
                    context.nextObjectId());
            proxy.proxyFor((PhpObject) cloneObject(context, real, PhpNull.NULL));
            return proxy;
        }
        PhpObject copy = new PhpObject(object.getPhpClass().getRootShape(), object.getPhpClass(),
                context.nextObjectId());
        for (Object name : object.propertyNames()) {
            Object property = object.getProperty((String) name);
            // zval_add_ref: a reference only this property holds is copied as its value, a shared one is shared
            if (property instanceof PhpRef ref) {
                if (ref.isShared()) {
                    ref.bind();
                } else {
                    property = ref.get();
                }
            }
            if (property instanceof PhpArray array) {
                array.addHolder();
            }
            // the copy's property holds an object too (zend_objects_clone_members' Z_ADDREF; initProperty counts it)
            copy.initProperty((String) name, property);
        }
        if (copy.getPhpClass().findMethod("__clone") != null) {
            reinitable(copy, () -> copy.callMethod("__clone"));
        }
        if (withProperties instanceof PhpArray properties && properties.size() > 0) {
            PhpClass scope = Callables.callerClass(context, "self");
            PropNode write = PropNode.forOperands(null, scope == null ? null : scope.getLowerName(), false, false,
                    null, true);
            reinitable(copy, () -> {
                for (int p = properties.firstPosition(); p >= 0; p = properties.nextPosition(p)) {
                    Object property = properties.rawAt(p);
                    if (property instanceof PhpRef ref) {
                        if (ref.isShared()) {
                            throw new PhpError("Cannot assign by reference when cloning with updated properties");
                        }
                        property = ref.get();
                    }
                    write.writeOn(null, copy, Str.key(Convert.toStr(properties.keyAt(p))), property);
                }
                return null;
            });
        }
        return copy;
    }

    /** Runs code while each readonly property of the copy may be set once more (IS_PROP_REINITABLE). */
    private static void reinitable(PhpObject copy, java.util.function.Supplier<Object> code) {
        for (Object name : copy.propertyNames()) {
            if (copy.isReadonly((String) name)) {
                copy.mark("reinit:" + name);
            }
        }
        try {
            code.get();
        } finally {
            for (Object name : copy.propertyNames()) {
                copy.unmark("reinit:" + name);
            }
        }
    }

    /** The arguments in order; an element that is a reference (`array(&$x)`) is passed as one, to by-ref params. */
    /** zend_call_function with named_params: the array bound as ZEND_SEND_ARRAY binds it (SpreadArguments). */
    @TruffleBoundary
    private static Object callArray(Callables.Target target, PhpArray arguments) {
        return pl.codeloom.php.runtime.Refcount.pending(PhpRef.deref(target.function().getCallTarget().call(
                SpreadArguments.sendArray(target, arguments, null))));
    }

    /**
     * forward_static_call's target: the calling code's called class (zend_get_called_scope) instead of the
     * callable's when it is an instance of it, as fci_cache.called_scope; a call with an object keeps its class.
     */
    @TruffleBoundary
    private static Callables.Target forwarded(Callables.Target target, String function) {
        // forward_static_call's own check (forward_static_call_array has none), on the code calling it once its
        // parameters are parsed: EX(prev_execute_data)->func->common.scope
        if (function.equals("forward_static_call") && Callables.callerScope() == null) {
            throw new PhpError("Cannot call forward_static_call() when no class scope is active");
        }
        if (target.thisObject() == null && target.staticClass() != null
                && Callables.callerArgument(PhpFunction.ARG_STATIC) instanceof PhpClass called
                && called.isSubclassOf(target.staticClass().getLowerName())) {
            return new Callables.Target(target.function(), null, called, target.closure(), target.magicName());
        }
        return target;
    }

    @TruffleBoundary
    /** The environment variables, as putenv() left them. */
    static Map<String, String> environment(PhpContext context) {
        Map<String, String> changed = context.builtinState().environment;
        return changed != null ? changed : context.getEnv().getEnvironment();
    }

    /** putenv(): "NAME=value" sets, "NAME" unsets. */
    @TruffleBoundary
    private static Object putenv(PhpContext context, Object[] a) {
        Args.arity(a, "putenv", 1, 1);
        String setting = Str.java(Args.string(context, a, 0, "putenv", "assignment", false));
        if (setting.isEmpty() || setting.charAt(0) == '=') {
            throw new PhpError("ValueError", "putenv(): Argument #1 ($assignment) must have a valid syntax");
        }
        BuiltinState state = context.builtinState();
        if (state.environment == null) {
            state.environment = new java.util.HashMap<>(context.getEnv().getEnvironment());
        }
        int equals = setting.indexOf('=');
        if (equals < 0) {
            state.environment.remove(setting);
        } else {
            state.environment.put(setting.substring(0, equals), setting.substring(equals + 1));
        }
        return Boolean.TRUE;
    }

    /**
     * setcookie()/setrawcookie(name, value = "", expires_or_options = 0, path = "", domain = "", secure = false,
     * httponly = false): php-src's php_setcookie_common over the shared core's {@link CookieCore} (php_setcookie's
     * line and ValueErrors, the code B1 runs). The options array takes expires, path, domain, secure, httponly,
     * samesite and partitioned (case-insensitive); the parts are checked before any header is set, under php-cli too
     * (which sends no headers).
     */
    @TruffleBoundary
    private static Object cookie(PhpContext context, Object[] a, boolean raw) {
        String function = raw ? "setrawcookie" : "setcookie";
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] name = CoreArgs.string(host, Args.get(a, 0), function, 1, "name");
        byte[] value = Args.has(a, 1) ? CoreArgs.string(host, Args.get(a, 1), function, 2, "value") : null;
        PhpArray options = Args.has(a, 2) && Args.get(a, 2) instanceof PhpArray array ? array : null;
        long expires = Args.has(a, 2) && options == null
                ? CoreArgs.integer(host, Args.get(a, 2), function, 3, "expires_or_options", "array|int") : 0L;
        byte[] path = Args.has(a, 3) ? CoreArgs.string(host, Args.get(a, 3), function, 4, "path") : null;
        byte[] domain = Args.has(a, 4) ? CoreArgs.string(host, Args.get(a, 4), function, 5, "domain") : null;
        boolean secure = Args.has(a, 5) && CoreArgs.bool(host, Args.get(a, 5), function, 6, "secure");
        boolean httpOnly = Args.has(a, 6) && CoreArgs.bool(host, Args.get(a, 6), function, 7, "httponly");
        byte[] sameSite = null;
        boolean partitioned = false;
        if (options != null) {
            if (Args.count(a) > 3) {
                throw new PhpError("ArgumentCountError", function + "(): Expects exactly 3 arguments when "
                        + "argument #3 ($expires_or_options) is an array");
            }
            // php_head_parse_cookie_options_array
            for (int p = options.firstPosition(); p >= 0; p = options.nextPosition(p)) {
                if (!(options.keyAt(p) instanceof TruffleString key)) {
                    throw new PhpError("ValueError", function + "(): option array cannot have numeric keys");
                }
                Object option = options.valueAt(p);
                switch (Str.lower(Str.java(key))) {
                    case "expires" -> expires = Convert.toLong(option);
                    case "path" -> path = Str.bytes(Convert.toStr(option));
                    case "domain" -> domain = Str.bytes(Convert.toStr(option));
                    case "secure" -> secure = Convert.toBool(option);
                    case "httponly" -> httpOnly = Convert.toBool(option);
                    case "samesite" -> sameSite = Str.bytes(Convert.toStr(option));
                    case "partitioned" -> partitioned = Convert.toBool(option);
                    default -> throw new PhpError("ValueError", function + "(): option \"" + Str.java(key)
                            + "\" is invalid");
                }
            }
        }
        byte[] line = CookieCore.setCookieLine(host, function, new CookieCore.Cookie(name, value, expires, path,
                domain, secure, httpOnly, sameSite, partitioned), !raw, System.currentTimeMillis() / 1000);
        for (byte b : line) {
            if (b == 0 || b == '\r' || b == '\n') {
                return Boolean.FALSE; // sapi_header_op: "Header may not contain NUL bytes" (or a new line)
            }
        }
        if (context.response() == null) {
            return Boolean.TRUE;
        }
        if (!headersNotSent(context, "Cannot modify header information")) {
            return Boolean.FALSE;
        }
        // the response keeps a header's bytes as ISO-8859-1 chars (CgiSapi.Response.block)
        context.response().header(new String(line, java.nio.charset.StandardCharsets.ISO_8859_1), false, 0);
        return Boolean.TRUE;
    }

    /** The reference php-cli's extension (module name) of each predefined constant ({@link DefinedConstants}). */
    private static final class ConstantCategories {
        static final Map<String, String> BY_NAME = load();

        private static Map<String, String> load() {
            Map<String, String> categories = new java.util.HashMap<>();
            for (DefinedConstants.Entry entry : DefinedConstants.entries()) {
                categories.putIfAbsent(entry.name(), entry.category());
            }
            return categories;
        }
    }

    /**
     * get_defined_constants(true): the constants grouped by the extension that registered them, the groups in the
     * order their first constant was defined (as php-src walks EG(zend_constants)); a predefined constant takes the
     * reference php-cli's module name ("Core" for one it doesn't list), anything the script defined is "user".
     */
    @TruffleBoundary
    private static PhpArray categorizedConstants(PhpContext context) {
        PhpArray all = context.constantsArray();
        Builtins.Table table = context.getLanguage().builtins();
        Map<String, PhpArray> groups = new java.util.LinkedHashMap<>();
        for (int p = all.firstPosition(); p >= 0; p = all.nextPosition(p)) {
            String name = Str.java((TruffleString) all.keyAt(p));
            boolean predefined = table.constant(name) != null || name.equals("STDIN") || name.equals("STDOUT")
                    || name.equals("STDERR");
            String category = predefined ? ConstantCategories.BY_NAME.getOrDefault(name, "Core") : "user";
            groups.computeIfAbsent(category, c -> new PhpArray()).put(all.keyAt(p), all.valueAt(p));
        }
        PhpArray result = new PhpArray();
        for (Map.Entry<String, PhpArray> group : groups.entrySet()) {
            result.put(Str.of(group.getKey()), group.getValue());
        }
        return result;
    }

    /**
     * sapi_header_op's check: once the headers are sent, a warning where the output started (php_output_header kept
     * it), and the header isn't changed.
     */
    @TruffleBoundary
    private static boolean headersNotSent(PhpContext context, String what) {
        if (!context.response().isSent()) {
            return true;
        }
        SourceLocation start = context.response().outputStart();
        ErrorFunctions.raise(context, ErrorFunctions.E_WARNING, Str.of(start != null
                ? what + " - headers already sent by (output started at " + start.file() + ":" + start.line() + ")"
                : what + " - headers already sent"), SourceLocation.current());
        return false;
    }

}
