package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.ErrorLevels;
import pl.codeloom.php.core.IniCore;
import pl.codeloom.php.core.SystemCore;

/**
 * ext/standard's process, environment, configuration and C-library functions WordPress calls, on B1: strtok(),
 * setlocale(), settype(), php_uname(), getenv() and parse_ini_string() through the shared core ({@link SystemCore},
 * {@link IniCore}; Truffle PHP's too), and B1's own answers for ini_restore(), error_get_last(),
 * error_clear_last() and the memory functions.
 */
final class B1SystemBuiltins extends B1Module {
    private static final int STRTOK = 0, SETLOCALE = 1, SETTYPE = 2, PHP_UNAME = 3, GETENV = 4, INI_RESTORE = 5,
            ERROR_GET_LAST = 6, ERROR_CLEAR_LAST = 7, MEMORY_GET_USAGE = 8, MEMORY_GET_PEAK_USAGE = 9,
            PARSE_INI_STRING = 10, PARSE_INI_FILE = 11, MEMORY_RESET_PEAK_USAGE = 12, GC_STATUS = 13,
            GC_ENABLE = 14, GC_DISABLE = 15, GC_MEM_CACHES = 16, GETMYPID = 17;
    /**
     * What memory_get_usage() and memory_get_peak_usage() report, real or not: one Zend MM chunk (2 MiB, php-cli's
     * real usage at startup). B1's heap is the JVM's and shared by requests, so a stable figure stands in for it.
     */
    private static final long MEMORY = 2L << 20;

    static void register(B1BuiltinRegistry.Builder b) {
        B1SystemBuiltins m = new B1SystemBuiltins();
        b.add("strtok", m, STRTOK);
        b.add("setlocale", m, SETLOCALE);
        b.add("settype", m, SETTYPE);
        b.add("php_uname", m, PHP_UNAME);
        b.add("getenv", m, GETENV);
        b.add("ini_restore", m, INI_RESTORE);
        b.add("error_get_last", m, ERROR_GET_LAST);
        b.add("error_clear_last", m, ERROR_CLEAR_LAST);
        b.add("memory_get_usage", m, MEMORY_GET_USAGE);
        b.add("memory_get_peak_usage", m, MEMORY_GET_PEAK_USAGE);
        b.add("memory_reset_peak_usage", m, MEMORY_RESET_PEAK_USAGE);
        b.add("gc_status", m, GC_STATUS);
        b.add("gc_enable", m, GC_ENABLE);
        b.add("gc_disable", m, GC_DISABLE);
        b.add("gc_mem_caches", m, GC_MEM_CACHES);
        b.add("getmypid", m, GETMYPID);
        b.add("parse_ini_string", m, PARSE_INI_STRING);
        b.add("parse_ini_file", m, PARSE_INI_FILE);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case STRTOK: return strtok(ctx, fn, args);
            case SETLOCALE: {
                // the category's deprecation (an output handler) and a locale's __toString are PHP code: the
                // arguments stay alive, as php-src's frame holds them, whatever it does to their variables
                Object[] held = hold(args.clone());
                Object result = null;
                Throwable pending = null;
                try {
                    long category = lng(ctx, fn, args[0], 0);
                    result = SystemCore.setlocale(host(ctx), category, java.util.Arrays.copyOfRange(args, 1, args.length));
                } catch (Throwable ex) { pending = ex; }
                pending = release(ctx, held, pending);
                if (pending != null) throw abandon(ctx, result, pending);
                return result;
            }
            case SETTYPE: return settype(ctx, fn, args);
            case PHP_UNAME: return text(SystemCore.uname(host(ctx), str(ctx, fn, args, 0, new byte[] {'a'})));
            case GETENV: {
                byte[] name = nullableStr(ctx, fn, args, 0);
                if (has(args, 1)) bool(ctx, fn, args[1], 1);
                return SystemCore.getenv(host(ctx), name);
            }
            case INI_RESTORE: {
                ctx.iniRestore(B1Bytes.of(str(ctx, fn, args[0], 0)).toString());
                return null;
            }
            case ERROR_GET_LAST: {
                B1BuiltinState state = state(ctx);
                if (state.lastErrorMessage == null) return null;
                B1Array last = B1Array.hashed(4);
                last.put(ctx, ascii("type"), (long) ErrorLevels.ofLabel(state.lastErrorLevel));
                last.put(ctx, ascii("message"), ascii(state.lastErrorMessage));
                last.put(ctx, ascii("file"), ascii(state.lastErrorFile));
                last.put(ctx, ascii("line"), state.lastErrorLine);
                return last;
            }
            case ERROR_CLEAR_LAST: {
                state(ctx).clearLastError();
                return null;
            }
            case MEMORY_GET_USAGE, MEMORY_GET_PEAK_USAGE: {
                if (has(args, 0)) bool(ctx, fn, args[0], 0);
                return MEMORY;
            }
            case MEMORY_RESET_PEAK_USAGE: return null;
            case GC_ENABLE: ctx.iniSet("zend.enable_gc", "1"); return null;
            case GC_DISABLE: ctx.iniSet("zend.enable_gc", "0"); return null;
            case GC_MEM_CACHES: return 0L;
            case GETMYPID: return ProcessHandle.current().pid();
            case GC_STATUS: {
                B1Array status = B1Array.hashed(12);
                status.put(ctx, ascii("runs"), 0L);
                status.put(ctx, ascii("collected"), 0L);
                status.put(ctx, ascii("threshold"), 10001L);
                status.put(ctx, ascii("roots"), (long) ctx.gcRootCount());
                status.put(ctx, ascii("running"), Boolean.FALSE);
                status.put(ctx, ascii("protected"), Boolean.FALSE);
                status.put(ctx, ascii("full"), Boolean.FALSE);
                status.put(ctx, ascii("buffer_size"), 16384L);
                status.put(ctx, ascii("application_time"), 0.0);
                status.put(ctx, ascii("collector_time"), 0.0);
                status.put(ctx, ascii("destructor_time"), 0.0);
                status.put(ctx, ascii("free_time"), 0.0);
                return status;
            }
            case PARSE_INI_STRING: {
                byte[] ini = str(ctx, fn, args[0], 0);
                boolean sections = bool(ctx, fn, args, 1, false);
                long mode = lng(ctx, fn, args, 2, IniCore.NORMAL);
                return IniCore.parse(host(ctx), ini, sections, mode, null);
            }
            case PARSE_INI_FILE: {
                byte[] name = str(ctx, fn, args[0], 0);
                if (name.length == 0) throw valueError(ctx, fn, 0, "must not be empty");
                String path = pl.codeloom.php.core.FileCore.path(host(ctx), name, fn.name, 1, "filename");
                boolean sections = bool(ctx, fn, args, 1, false);
                long mode = lng(ctx, fn, args, 2, IniCore.NORMAL);
                byte[] text;
                try {
                    text = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(path));
                } catch (java.io.IOException | RuntimeException failure) {
                    host(ctx).warning("parse_ini_file(" + path + "): Failed to open stream: "
                            + pl.codeloom.php.core.FileCore.strerror(failure));
                    return Boolean.FALSE;
                }
                return IniCore.parse(host(ctx), text, sections, mode, path);
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /**
     * settype(mixed &$var, string $type): the type checked by the shared core, the value converted as the casts
     * convert it and assigned back through the reference (a typed one checks it).
     */
    private static Object settype(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Ref place = ref(args[0]);
        // $type's and the value's __toString are PHP code: the reference and the type stay alive, as php-src's
        // frame holds them (an unset() of the variable leaves the assignment a reference the hold then frees)
        Object[] held = hold(args[0], args[1]);
        Throwable pending = null;
        try {
            byte[] type = str(ctx, fn, args[1], 1);
            converted(ctx, held, 1);
            settype(ctx, place, SystemCore.settypeTarget(host(ctx), type), args[0]);
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(release(ctx, held, pending));
        return Boolean.TRUE;
    }

    private static Object settype(B1RequestContext ctx, B1Ref place, int type, Object var) {
        Object value = deref(var);
        Object converted = switch (type) {
            case SystemCore.INT -> host(ctx).toLong(value);
            case SystemCore.FLOAT -> host(ctx).toDouble(value);
            case SystemCore.STRING -> value instanceof B1Bytes || value instanceof String ? value
                    : B1Bytes.wrap(host(ctx).toBytes(value));
            case SystemCore.BOOL -> B1RequestContext.truth(value);
            case SystemCore.ARRAY -> ctx.convert(value, "array");
            case SystemCore.OBJECT -> {
                if (!(value instanceof B1Object || value instanceof B1Closure)) throw ctx.unsupported("settype() to object");
                yield B1Object.retain(value);
            }
            default -> null;
        };
        if (place == null) B1Object.release(ctx, converted);
        else assign(ctx, place, converted);
        return Boolean.TRUE;
    }

    /**
     * strtok(string $string, ?string $token = null): with one argument the string is the token of the string
     * strtok() last started on. A __toString is PHP code: the arguments stay alive, as php-src's frame holds them.
     */
    private static Object strtok(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object second = arg(args, 1);
        if ((args[0] instanceof B1Bytes || args[0] instanceof String)
                && (second instanceof B1Bytes || second instanceof String || second == null || second == B1Callable.OMITTED))
            return strtok(ctx, str(ctx, fn, args[0], 0), nullableStr(ctx, fn, args, 1));
        Object[] held = hold(args[0], second);
        Object result = null;
        Throwable pending = null;
        try {
            byte[] string = str(ctx, fn, args[0], 0);
            converted(ctx, held, 0);
            byte[] token = nullableStr(ctx, fn, args, 1);
            converted(ctx, held, 1);
            result = strtok(ctx, string, token);
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    private static Object strtok(B1RequestContext ctx, byte[] string, byte[] token) {
        return token == null ? SystemCore.strtok(host(ctx), null, string) : SystemCore.strtok(host(ctx), string, token);
    }
}
