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
            GC_ENABLED = 31, IGNORE_USER_ABORT = 32, HEADERS_LIST = 33, HEADER_REMOVE = 34;

    static void register(B1BuiltinRegistry.Builder b) {
        B1CoreBuiltins m = new B1CoreBuiltins();
        b.add("gc_collect_cycles", m, GC_COLLECT_CYCLES);
        b.add("var_dump", m, VAR_DUMP);
        b.add("set_exception_handler", m, SET_EXCEPTION_HANDLER);
        b.add("get_object_vars", m, GET_OBJECT_VARS, B1BuiltinRegistry.INTRINSIC);
        b.add("spl_object_id", m, SPL_OBJECT_ID);
        b.add("spl_object_hash", m, SPL_OBJECT_HASH);
        b.add("define", m, DEFINE);
        b.add("defined", m, DEFINED);
        b.add("constant", m, CONSTANT);
        b.add("function_exists", m, FUNCTION_EXISTS);
        b.add("class_exists", m, CLASS_EXISTS);
        b.add("interface_exists", m, INTERFACE_EXISTS);
        b.add("trait_exists", m, TRAIT_EXISTS);
        b.add("enum_exists", m, ENUM_EXISTS);
        b.add("method_exists", m, METHOD_EXISTS);
        b.add("property_exists", m, PROPERTY_EXISTS);
        b.add("is_a", m, IS_A);
        b.add("is_subclass_of", m, IS_SUBCLASS_OF);
        b.add("phpversion", m, PHPVERSION);
        b.add("php_sapi_name", m, PHP_SAPI_NAME);
        b.add("zend_version", m, ZEND_VERSION);
        b.add("extension_loaded", m, EXTENSION_LOADED);
        b.add("is_callable", m, IS_CALLABLE);
        b.add("error_reporting", m, ERROR_REPORTING);
        b.add("ini_get", m, INI_GET);
        b.add("ini_set", m, INI_SET);
        b.add("set_time_limit", m, SET_TIME_LIMIT);
        b.add("header", m, HEADER);
        b.add("headers_sent", m, HEADERS_SENT);
        b.add("http_response_code", m, HTTP_RESPONSE_CODE);
        b.add("headers_list", m, HEADERS_LIST);
        b.add("header_remove", m, HEADER_REMOVE);
        b.add("gc_enabled", m, GC_ENABLED);
        b.add("ignore_user_abort", m, IGNORE_USER_ABORT);
    }

    /**
     * The extensions loaded in the reference php-cli (PHP 8.5.13's `php -m`, lower case) whose functions B1
     * registers: extension_loaded() is true and phpversion() names the release.
     */
    private static final java.util.Set<String> EXTENSIONS = java.util.Set.of("core", "standard", "pcre", "json",
            "ctype", "date", "hash", "spl", "mbstring"
            // W3-3b: an extension B1 now registers is added below its marker (and removed from UNMODELED)
            // W3-3b serialize
            // W3-3b date
            // W3-3b files
            // W3-3b mysqli
            , "mysqli"
            // W3-3b curl
            , "curl"
            // W3-3b misc
            // W3-3b random
            , "random"
            );
    /**
     * The reference's other extensions: B1 registers none of their functions, so it stops rather than answer
     * (true would be PHP's answer, and the script would go on to call what B1 doesn't have).
     */
    private static final java.util.Set<String> UNMODELED = java.util.Set.of(
            "dom", "fileinfo", "filter", "iconv", "lexbor", "libxml",
            "mysqlnd",
            "openssl", "pdo", "pdo_sqlite", "phar", "posix",
            "readline", "reflection", "session", "simplexml", "sodium", "sqlite3", "tokenizer", "uri", "xml",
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
            case CLASS_EXISTS, INTERFACE_EXISTS, TRAIT_EXISTS, ENUM_EXISTS -> {
                String name = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                // $autoload: B1 registers no autoloaders yet (spl_autoload_register is W3-4), so it changes nothing
                if (has(args, 1)) bool(ctx, fn, args[1], 1);
                if (name.startsWith("\\")) name = name.substring(1);
                String lower = ctx.folded(name);
                yield switch (fn.id) {
                    case CLASS_EXISTS -> ctx.hasClass(lower) || lower.equals("closure");
                    case INTERFACE_EXISTS -> B1RequestContext.BUILTIN_INTERFACES.contains(lower);
                    default -> false;
                };
            }
            case METHOD_EXISTS -> {
                Object target = args[0];
                String method = ctx.folded(B1Bytes.of(str(ctx, fn, args[1], 1)).toString());
                if (target instanceof B1Object obj) yield obj.method(ctx, method) != null;
                if (target instanceof B1Closure) yield method.equals("__invoke") || method.equals("bind")
                        || method.equals("bindto") || method.equals("call") || method.equals("fromcallable");
                if (target instanceof B1Bytes || target instanceof String) {
                    String cls = target.toString();
                    if (cls.startsWith("\\")) cls = cls.substring(1);
                    yield ctx.method(ctx.folded(cls), method) != null;
                }
                throw typeError(ctx, fn, 0, "object|string", target);
            }
            case PROPERTY_EXISTS -> {
                Object target = args[0];
                String property = B1Bytes.of(str(ctx, fn, args[1], 1)).toString();
                if (target instanceof B1IncompleteObject incomplete) yield incomplete.exists(ctx);
                if (target instanceof B1Object obj) yield obj.has(property);
                if (target instanceof B1Bytes || target instanceof String) {
                    String cls = target.toString();
                    if (cls.startsWith("\\")) cls = cls.substring(1);
                    B1RequestContext.ClassDef def = ctx.classDefinition(ctx.folded(cls));
                    yield def != null && def.props().contains(property);
                }
                throw typeError(ctx, fn, 0, "object|string", target);
            }
            case IS_A, IS_SUBCLASS_OF -> {
                Object target = args[0];
                String cls = B1Bytes.of(str(ctx, fn, args[1], 1)).toString();
                if (cls.startsWith("\\")) cls = cls.substring(1);
                String lower = ctx.folded(cls);
                boolean allowString = has(args, 2) ? bool(ctx, fn, args[2], 2) : fn.id == IS_SUBCLASS_OF;
                if (target instanceof B1Object || target instanceof B1Closure) {
                    boolean same = ctx.typeName(target).equalsIgnoreCase(cls);
                    yield fn.id == IS_A ? ctx.instanceOf(target, lower) : !same && ctx.instanceOf(target, lower);
                }
                if (allowString && (target instanceof B1Bytes || target instanceof String)) {
                    String own = target.toString();
                    if (own.startsWith("\\")) own = own.substring(1);
                    String ownLower = ctx.folded(own);
                    // Closure is a class B1 knows without a definition (as class_exists answers)
                    if (!ctx.hasClass(ownLower) && !ownLower.equals("closure")) yield false;
                    if (fn.id == IS_A && ownLower.equals(lower)) yield true;
                    yield !ownLower.equals(lower) && ctx.classImplements(ownLower, lower);
                }
                yield false;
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
                if (has(args, 0) && args[0] != null) state(ctx).errorReporting = lng(ctx, fn, args[0], 0);
                yield previous;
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
            case IGNORE_USER_ABORT -> {
                if (has(args, 0) && args[0] != null) bool(ctx, fn, args[0], 0);
                yield 0L;
            }
            default -> throw new IllegalStateException(fn.name);
        };
    }
}
