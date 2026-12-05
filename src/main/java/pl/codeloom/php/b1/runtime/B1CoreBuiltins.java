package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreConstants;

/**
 * Zend/zend_builtin_functions.c and the runtime's own builtins on B1: var_dump, gc_collect_cycles, define,
 * defined, constant, the exception handler, object identity and the class and function lookups.
 */
final class B1CoreBuiltins extends B1Module {
    private static final int GC_COLLECT_CYCLES = 0, VAR_DUMP = 1, SET_EXCEPTION_HANDLER = 2, GET_OBJECT_VARS = 3,
            SPL_OBJECT_ID = 4, SPL_OBJECT_HASH = 5, DEFINE = 6, DEFINED = 7, CONSTANT = 8, FUNCTION_EXISTS = 9,
            CLASS_EXISTS = 10, INTERFACE_EXISTS = 11, TRAIT_EXISTS = 12, ENUM_EXISTS = 13, METHOD_EXISTS = 14,
            PROPERTY_EXISTS = 15, IS_A = 16, IS_SUBCLASS_OF = 17, GET_CLASS_METHODS = 18, PHPVERSION = 19,
            PHP_SAPI_NAME = 20, ZEND_VERSION = 21, EXTENSION_LOADED = 22, IS_CALLABLE = 23, ERROR_REPORTING = 24,
            INI_GET = 25, INI_SET = 26, SET_TIME_LIMIT = 27, HEADER = 28, HEADERS_SENT = 29, HTTP_RESPONSE_CODE = 30,
            GC_ENABLED = 31, IGNORE_USER_ABORT = 32, HEADERS_LIST = 33, HEADER_REMOVE = 34,
            EXIT = 35, SET_ERROR_HANDLER = 36, RESTORE_ERROR_HANDLER = 37, TRIGGER_ERROR = 38, REGISTER_SHUTDOWN_FUNCTION = 39,
            CALL_USER_FUNC = 40, GET_CFG_VAR = 41, PDO_DRIVERS = 42;

    static void register(B1BuiltinRegistry.Builder b) {
        B1CoreBuiltins m = new B1CoreBuiltins();
        b.add("gc_collect_cycles", m, GC_COLLECT_CYCLES);
        b.add("pdo_drivers", m, PDO_DRIVERS);
        b.add("var_dump", m, VAR_DUMP);
        b.add("set_exception_handler", m, SET_EXCEPTION_HANDLER);
        b.add("get_object_vars", m, GET_OBJECT_VARS, B1BuiltinRegistry.INTRINSIC);
        b.add("spl_object_id", m, SPL_OBJECT_ID);
        b.add("spl_object_hash", m, SPL_OBJECT_HASH);
        b.add("define", m, DEFINE);
        b.add("defined", m, DEFINED);
        b.add("constant", m, CONSTANT);
        b.add("function_exists", m, FUNCTION_EXISTS);
        b.add("phpversion", m, PHPVERSION);
        b.add("php_sapi_name", m, PHP_SAPI_NAME);
        b.add("zend_version", m, ZEND_VERSION);
        b.add("extension_loaded", m, EXTENSION_LOADED);
        b.add("is_callable", m, IS_CALLABLE);
        b.add("error_reporting", m, ERROR_REPORTING);
        b.add("ini_get", m, INI_GET);
        b.add("get_cfg_var", m, GET_CFG_VAR);
        b.add("ini_set", m, INI_SET);
        b.add("set_time_limit", m, SET_TIME_LIMIT);
        b.add("header", m, HEADER);
        b.add("headers_sent", m, HEADERS_SENT);
        b.add("http_response_code", m, HTTP_RESPONSE_CODE);
        b.add("headers_list", m, HEADERS_LIST);
        b.add("header_remove", m, HEADER_REMOVE);
        b.add("gc_enabled", m, GC_ENABLED);
        b.add("ignore_user_abort", m, IGNORE_USER_ABORT);
        b.add("exit", m, EXIT);
        b.add("die", m, EXIT);
        b.add("set_error_handler", m, SET_ERROR_HANDLER);
        b.add("restore_error_handler", m, RESTORE_ERROR_HANDLER);
        b.add("trigger_error", m, TRIGGER_ERROR);
        b.add("user_error", m, TRIGGER_ERROR);
        b.add("register_shutdown_function", m, REGISTER_SHUTDOWN_FUNCTION);
        b.add("call_user_func", m, CALL_USER_FUNC);
    }

    /**
     * The extensions loaded in the reference php-cli (PHP 8.5.13's `php -m`, lower case) whose functions B1
     * registers: extension_loaded() is true and phpversion() names the release.
     */
    private static final java.util.Set<String> EXTENSIONS = java.util.Set.of("core", "standard", "pcre", "json",
            "ctype", "date", "hash", "spl", "mbstring", "reflection"
            // W3-3b: an extension B1 now registers is added below its marker (and removed from UNMODELED)
            // W3-3b serialize
            // W3-3b date
            // W3-3b files
            // W3-3b mysqli
            , "mysqli", "pdo", "pdo_mysql", "pdo_sqlite"
            // W3-3b curl
            , "curl"
            // W3-3b misc
            // W3-3b random
            , "random"
            // W3-3b xml
            , "libxml", "dom", "simplexml"
            // W4 filter
            , "filter"
            );
    /**
     * The reference's other extensions: B1 registers none of their functions, so it stops rather than answer
     * (true would be PHP's answer, and the script would go on to call what B1 doesn't have).
     */
    private static final java.util.Set<String> UNMODELED = java.util.Set.of(
            "fileinfo", "iconv", "lexbor",
            "mysqlnd",
            "openssl", "phar", "posix",
            "readline", "session", "sodium", "sqlite3", "tokenizer", "uri", "xml",
            "xmlreader", "xmlwriter", "zend opcache", "zlib");

    /** extension_loaded() / phpversion() of an extension name (case-insensitive, as zend_hash_str_find_ptr_lc). */
    private static boolean loaded(B1RequestContext ctx, B1Builtin fn, String name) {
        String lower = pl.codeloom.php.core.Ascii.lower(name);
        if (UNMODELED.contains(lower)) throw ctx.unsupported(fn.name + "(\"" + name + "\")");
        return EXTENSIONS.contains(lower);
    }

    @Override protected Object run0(B1RequestContext ctx, B1Builtin fn) {
        return switch (fn.id) {
            case GC_COLLECT_CYCLES -> ctx.collectCycles();
            case PDO_DRIVERS -> B1Pdo.drivers(ctx);
            default -> run(ctx, fn, new Object[0]);
        };
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        return switch (fn.id) {
            case VAR_DUMP -> { new B1Dump(ctx).value(a, 0); yield null; }
            case GET_OBJECT_VARS -> {
                if (!(a instanceof B1Object obj)) throw typeError(ctx, fn, 0, "object", a);
                yield obj.publicProperties(ctx);
            }
            case SPL_OBJECT_ID -> {
                if (a instanceof B1Object obj) yield obj.id;
                if (a instanceof B1Closure closure) yield closure.id;
                throw typeError(ctx, fn, 0, "object", a);
            }
            case IS_CALLABLE -> ctx.isCallable(a);
            case DEFINED -> ctx.defined(B1Bytes.of(str(ctx, fn, a, 0)).toString());
            case SET_EXCEPTION_HANDLER -> {
                Object previous = ctx.exceptionHandler();
                ctx.exceptionHandler(a == null ? null : a.toString());
                yield previous;
            }
            default -> run(ctx, fn, new Object[] {a});
        };
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        if (fn.id == VAR_DUMP) {
            B1Dump dump = new B1Dump(ctx);
            dump.value(a, 0);
            dump.value(b, 0);
            return null;
        }
        return run(ctx, fn, new Object[] {a, b});
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            case GC_COLLECT_CYCLES -> ctx.collectCycles();
            case PDO_DRIVERS -> B1Pdo.drivers(ctx);
            case VAR_DUMP -> {
                B1Dump dump = new B1Dump(ctx);
                for (Object value : args) dump.value(value, 0);
                yield null;
            }
            case GET_OBJECT_VARS, SPL_OBJECT_ID, IS_CALLABLE, DEFINED, SET_EXCEPTION_HANDLER -> {
                if (fn.id == IS_CALLABLE && args.length > 1) {
                    if (has(args, 2)) throw ctx.unsupported("is_callable()'s $callable_name");
                    if (bool(ctx, fn, args, 1, false)) throw ctx.unsupported("is_callable() with $syntax_only");
                }
                yield run1(ctx, fn, args[0]);
            }
            case SPL_OBJECT_HASH -> {
                long id;
                if (args[0] instanceof B1Object obj) id = obj.id;
                else if (args[0] instanceof B1Closure closure) id = closure.id;
                else throw typeError(ctx, fn, 0, "object", args[0]);
                // php_spl_object_hash with SPL_G(hash_mask_init) off: the handle, then zeros
                yield ascii(String.format("%016x", id) + "0000000000000000");
            }
            case DEFINE -> {
                String constant = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                boolean ci = has(args, 2) && bool(ctx, fn, args[2], 2);
                yield ctx.define(constant, args[1], ci);
            }
            case CONSTANT -> ctx.constantByName(B1Bytes.of(str(ctx, fn, args[0], 0)).toString());
            case FUNCTION_EXISTS -> {
                String name = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                if (name.startsWith("\\")) name = name.substring(1);
                yield ctx.hasFunction(ctx.folded(name));
            }
            case PHPVERSION -> {
                if (has(args, 0) && args[0] != null) {
                    String ext = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                    yield loaded(ctx, fn, ext) ? ascii(CoreConstants.PHP_VERSION) : Boolean.FALSE;
                }
                yield ascii(CoreConstants.PHP_VERSION);
            }
            case PHP_SAPI_NAME -> ascii("cli");
            case ZEND_VERSION -> ascii("4.5.12");
            case EXTENSION_LOADED -> loaded(ctx, fn, B1Bytes.of(str(ctx, fn, args[0], 0)).toString());
            case ERROR_REPORTING -> {
                long previous = state(ctx).errorReporting;
                if (has(args, 0) && args[0] != null) state(ctx).errorReporting = state(ctx).iniErrorReporting = lng(ctx, fn, args[0], 0);
                yield previous;
            }
            case GET_CFG_VAR -> {
                str(ctx, fn, args[0], 0);
                // The standalone runtime has no startup php.ini file.
                yield false;
            }
            case INI_GET -> ctx.iniGet(B1Bytes.of(str(ctx, fn, args[0], 0)).toString());
            case INI_SET -> {
                String name = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                Object value = args[1];
                byte[] text = value instanceof Boolean flag ? (flag ? new byte[] {'1'} : new byte[0])
                        : value == null ? new byte[0] : str(ctx, fn, value, 1);
                yield ctx.iniSet(name, B1Bytes.of(text).toString());
            }
            case SET_TIME_LIMIT -> { lng(ctx, fn, args[0], 0); yield Boolean.TRUE; }
            case HEADER -> {
                // the CLI SAPI sends no headers: header() is accepted and does nothing (as php-cli)
                str(ctx, fn, args[0], 0);
                if (has(args, 1)) bool(ctx, fn, args[1], 1);
                if (has(args, 2)) lng(ctx, fn, args[2], 2);
                yield null;
            }
            case HEADERS_SENT -> {
                // php-cli sends its (empty) headers with the first output that reaches the SAPI
                if (args.length > 0) throw ctx.unsupported("headers_sent()'s $filename and $line");
                yield ctx.outputStarted();
            }
            case HEADERS_LIST -> new B1Array(0);
            case HEADER_REMOVE -> { if (has(args, 0) && args[0] != null) str(ctx, fn, args[0], 0); yield null; }
            case HTTP_RESPONSE_CODE -> {
                long previous = state(ctx).responseCode;
                if (has(args, 0) && args[0] != null) {
                    long code = lng(ctx, fn, args[0], 0);
                    state(ctx).responseCode = code;
                    yield previous == 0 ? Boolean.TRUE : (Object) previous;
                }
                yield previous == 0 ? Boolean.FALSE : (Object) previous;
            }
            case GC_ENABLED -> Boolean.TRUE;
            case EXIT -> {
                Object status = has(args, 0) ? args[0] : null;
                if (status instanceof Boolean flag) status = flag ? 1L : 0L;
                else if (status == null && has(args, 0)) {
                    ctx.diagnostic("Deprecated", fn.name + "(): Passing null to parameter #1 ($status) of type string|int is deprecated");
                    status = 0L;
                } else if (status instanceof Double) status = lng(ctx, fn, status, 0);
                else if (status != null && !(status instanceof Long) && !(status instanceof B1Bytes) && !(status instanceof String))
                    if (status instanceof B1Object object && object.definition().magic(B1Linkage.MAGIC_TO_STRING))
                        status = B1Bytes.of(str(ctx, fn, status, 0));
                    else throw ctx.error("TypeError", fn.name + "(): Argument #1 ($status) must be of type string|int, " + ctx.typeName(status) + " given");
                ctx.exit(status);
                yield null;
            }
            case SET_ERROR_HANDLER -> {
                Object callback = args[0];
                B1ArrayBuiltins.callback(ctx, fn, callback, 0, true);
                long levels = has(args, 1) ? lng(ctx, fn, args[1], 1) : pl.codeloom.php.core.ErrorLevels.E_ALL;
                yield ctx.setErrorHandler(callback, levels);
            }
            case RESTORE_ERROR_HANDLER -> { ctx.restoreErrorHandler(); yield Boolean.TRUE; }
            case TRIGGER_ERROR -> {
                String message = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                long level = has(args, 1) ? lng(ctx, fn, args[1], 1) : pl.codeloom.php.core.ErrorLevels.E_USER_NOTICE;
                if (level != pl.codeloom.php.core.ErrorLevels.E_USER_ERROR && level != pl.codeloom.php.core.ErrorLevels.E_USER_WARNING
                        && level != pl.codeloom.php.core.ErrorLevels.E_USER_NOTICE && level != pl.codeloom.php.core.ErrorLevels.E_USER_DEPRECATED)
                    throw ctx.error("ValueError", fn.name + "(): Argument #2 ($error_level) must be one of E_USER_ERROR, E_USER_WARNING, E_USER_NOTICE, or E_USER_DEPRECATED");
                ctx.userError((int) level, message, fn.name, java.util.Arrays.copyOf(args, has(args, 1) ? 2 : 1));
                yield Boolean.TRUE;
            }
            case REGISTER_SHUTDOWN_FUNCTION -> {
                B1ArrayBuiltins.callback(ctx, fn, args[0], 0, false);
                ctx.registerShutdownFunction(args[0], java.util.Arrays.copyOfRange(args, 1, args.length));
                yield null;
            }
            case IGNORE_USER_ABORT -> {
                if (has(args, 0) && args[0] != null) bool(ctx, fn, args[0], 0);
                yield 0L;
            }
            case CALL_USER_FUNC -> callUserFunc(ctx, fn, args);
            default -> throw new IllegalStateException(fn.name);
        };
    }

    private static Object callUserFunc(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        boolean direct = ctx.takeDirectCall(fn);
        B1Frame caller = ctx.frame();
        boolean discard = caller != null && caller.takeDiscard(fn) && direct;
        B1Array extra = ctx.nextNamedExtras;
        ctx.nextNamedExtras = null;
        Object callback = args[0];
        B1Array fwdArgs = null;
        B1RequestContext.ResolvedCallable relative = null;
        try {
            relative = ctx.resolveRelativeCallable(fn, callback, 0);
            if (relative == null) B1ArrayBuiltins.callback(ctx, fn, callback, 0, false);
            int posCount = args.length - 1;
            fwdArgs = new B1Array(posCount + (extra == null ? 0 : extra.size()));
            for (int i = 1; i < args.length; i++) fwdArgs.append(ctx, args[i]);
            if (extra != null) {
                for (int i = 0; i < extra.size(); i++) fwdArgs.putInit(ctx, extra.keyAt(i), extra.valueAt(i));
            }
        } catch (Throwable ex) {
            Throwable pending = ex;
            if (fwdArgs != null) pending = B1Thrown.released(ctx, fwdArgs, pending);
            if (extra != null) pending = B1Thrown.released(ctx, extra, pending);
            B1Thrown.propagate(pending);
            return null;
        }
        if (extra != null) {
            try { extra.release(ctx); }
            catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(ctx, fwdArgs, ex));
                return null;
            }
        }
        boolean previous = ctx.discardNextCall;
        ctx.discardNextCall = discard;
        try {
            if (relative != null) return ctx.forwardResolvedOwned(relative.target(), relative.self(), fwdArgs);
            return ctx.forwardOwned(callback, fwdArgs);
        } finally {
            ctx.discardNextCall = previous;
        }
    }
}
