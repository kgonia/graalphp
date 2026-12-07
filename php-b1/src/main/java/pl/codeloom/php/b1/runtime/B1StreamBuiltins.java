package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.CsvCore;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.core.SprintfCore;
import pl.codeloom.php.core.StreamContextCore;
import pl.codeloom.php.core.StreamCore;

import java.util.List;

/**
 * ext/standard's stream functions on B1 (file.c, streamsfuncs.c): zend_parse_parameters here (a stream parameter
 * first, as php-src checks it before the others), the shared core's {@link StreamCore}, {@link StreamContextCore}
 * and {@link CsvCore} (Truffle PHP's too) for the rest. Streams are {@link pl.codeloom.php.core.PhpResource}
 * values, counted as B1 counts objects: the last reference closes the stream ({@link B1Resources}). The arguments
 * are held for the call, as php-src's frame holds them: a conversion, a warning's output handler or php://output's
 * buffers run PHP code meanwhile.
 */
final class B1StreamBuiltins extends B1Module {
    private static final int FOPEN = 0, FCLOSE = 1, FREAD = 2, FWRITE = 3, FPUTS = 4, FGETS = 5, FGETC = 6,
            FGETCSV = 7, FPUTCSV = 8, FEOF = 9, FSEEK = 10, FTELL = 11, REWIND = 12, FFLUSH = 13, FTRUNCATE = 14,
            FLOCK = 15, FPASSTHRU = 16, FSTAT = 17, TMPFILE = 18, STREAM_GET_CONTENTS = 19, STREAM_GET_META_DATA = 20,
            STREAM_SET_BLOCKING = 21, STREAM_SET_TIMEOUT = 22, STREAM_IS_LOCAL = 23, STREAM_GET_WRAPPERS = 24,
            FPRINTF = 25, VFPRINTF = 26, GET_RESOURCE_TYPE = 27, GET_RESOURCE_ID = 28, FILE_GET_CONTENTS = 29,
            FILE_PUT_CONTENTS = 30, FILE = 31, READFILE = 32, STREAM_CONTEXT_CREATE = 33,
            STREAM_CONTEXT_GET_OPTIONS = 34, STREAM_CONTEXT_SET_OPTION = 35, STREAM_CONTEXT_SET_OPTIONS = 36,
            STREAM_CONTEXT_GET_DEFAULT = 37, STREAM_CONTEXT_SET_DEFAULT = 38, STR_GETCSV = 39, STREAM_ISATTY = 40;
    /** The ids below are a stream's functions: their first parameter is checked first. */
    private static final int STREAM_FUNCTIONS = 29;

    /** The functions by id (an id is the position). */
    private static final List<String> NAMES = List.of("fopen", "fclose", "fread", "fwrite", "fputs", "fgets", "fgetc",
        "fgetcsv", "fputcsv", "feof", "fseek", "ftell", "rewind", "fflush", "ftruncate", "flock", "fpassthru", "fstat", "tmpfile",
        "stream_get_contents", "stream_get_meta_data", "stream_set_blocking", "stream_set_timeout",
        "stream_is_local", "stream_get_wrappers", "fprintf", "vfprintf", "get_resource_type", "get_resource_id",
        "file_get_contents", "file_put_contents", "file", "readfile", "stream_context_create",
        "stream_context_get_options", "stream_context_set_option", "stream_context_set_options",
        "stream_context_get_default", "stream_context_set_default", "str_getcsv", "stream_isatty");

    static void register(B1BuiltinRegistry.Builder b) {
        B1StreamBuiltins m = new B1StreamBuiltins();
        for (int id = 0; id < NAMES.size(); id++) b.add(NAMES.get(id), m, id);
    }

    /** Registers another extension's alias (ZEND_FALIAS, as ext/zlib's gzread of fread) of one of these functions. */
    static void registerAlias(B1BuiltinRegistry.Builder b, String alias, String target) {
        int id = NAMES.indexOf(target);
        if (id < 0) throw new IllegalStateException("no stream function " + target);
        b.add(alias, new B1StreamBuiltins(), id);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (args.length > 0 && (fn.id == FOPEN || fn.id == FILE_GET_CONTENTS || fn.id == FILE_PUT_CONTENTS
                || fn.id == FILE || fn.id == READFILE)) args = B1UserWrappers.decline(ctx, fn, args, 0);
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = fn.id < 10 ? streams(ctx, fn, args, held) : fn.id < STREAM_FUNCTIONS ? more(ctx, fn, args, held)
                    : files(ctx, fn, args, held);
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    /** fopen, fclose, fread, fwrite, fputs, fgets, fgetc, fgetcsv, fputcsv, feof. */
    private static Object streams(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case FOPEN: {
                byte[] filename = B1FileBuiltins.path(ctx, fn, args, held, 0);
                byte[] mode = B1FileBuiltins.path(ctx, fn, args, held, 1);
                boolean include = bool(ctx, fn, args, 2, false);
                return StreamCore.fopen(host, filename, mode, include, B1FileBuiltins.optional(args, 3));
            }
            case FCLOSE: return StreamCore.fclose(host, args[0]);
            case FREAD: {
                StreamCore.stream(host, args[0], fn.name);
                return StreamCore.fread(host, args[0], lng(ctx, fn, args[1], 1));
            }
            case FWRITE, FPUTS: {
                StreamCore.stream(host, args[0], fn.name);
                byte[] data = B1FileBuiltins.path(ctx, fn, args, held, 1);
                return StreamCore.fwrite(host, fn.name, args[0], data, nullableLng(ctx, fn, args, 2));
            }
            case FGETS: {
                StreamCore.stream(host, args[0], fn.name);
                return StreamCore.fgets(host, args[0], nullableLng(ctx, fn, args, 1));
            }
            case FGETC: return StreamCore.fgetc(host, args[0]);
            case FGETCSV: {
                StreamCore.stream(host, args[0], fn.name);
                Long length = nullableLng(ctx, fn, args, 1);
                byte delimiter = CsvCore.character(host, optionalString(ctx, fn, args, held, 2), fn.name, 3, "separator",
                        (byte) ',');
                byte enclosure = CsvCore.character(host, optionalString(ctx, fn, args, held, 3), fn.name, 4, "enclosure",
                        (byte) '"');
                int escape = CsvCore.escape(host, optionalString(ctx, fn, args, held, 4), fn.name, 5);
                return StreamCore.fgetcsv(host, args[0], length, delimiter, enclosure, escape);
            }
            case FPUTCSV: {
                StreamCore.stream(host, args[0], fn.name);
                B1Array fields = arr(ctx, fn, args[1], 1);
                byte delimiter = CsvCore.character(host, optionalString(ctx, fn, args, held, 2), fn.name, 3, "separator",
                        (byte) ',');
                byte enclosure = CsvCore.character(host, optionalString(ctx, fn, args, held, 3), fn.name, 4, "enclosure",
                        (byte) '"');
                int escape = CsvCore.escape(host, optionalString(ctx, fn, args, held, 4), fn.name, 5);
                byte[] eol = has(args, 5) && args[5] != null ? B1FileBuiltins.path(ctx, fn, args, held, 5) : null;
                return StreamCore.fputcsv(host, args[0], fields, delimiter, enclosure, escape, eol);
            }
            case FEOF: return StreamCore.feof(host, args[0]);
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** fseek to get_resource_id: the other functions of a stream (or resource). */
    private static Object more(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case FSEEK: {
                StreamCore.stream(host, args[0], fn.name);
                long offset = lng(ctx, fn, args[1], 1);
                return StreamCore.fseek(host, args[0], offset, lng(ctx, fn, args, 2, PhpStream.SEEK_SET));
            }
            case FTELL: return StreamCore.ftell(host, args[0]);
            case REWIND: return StreamCore.rewind(host, args[0]);
            case FFLUSH: return StreamCore.fflush(host, args[0]);
            case FTRUNCATE: {
                StreamCore.stream(host, args[0], fn.name);
                return StreamCore.ftruncate(host, args[0], lng(ctx, fn, args[1], 1));
            }
            case FLOCK: {
                StreamCore.stream(host, args[0], fn.name);
                long operation = lng(ctx, fn, args[1], 1);
                return StreamCore.flock(host, args[0], operation, has(args, 2) ? ref(args[2]) : null);
            }
            case FPASSTHRU: return StreamCore.fpassthru(host, args[0]);
            case FSTAT: return StreamCore.fstat(host, args[0]);
            case TMPFILE: return StreamCore.tmpfile(host);
            case STREAM_GET_CONTENTS: {
                StreamCore.stream(host, args[0], fn.name);
                Long length = nullableLng(ctx, fn, args, 1);
                return StreamCore.getContents(host, args[0], length, lng(ctx, fn, args, 2, -1));
            }
            case STREAM_GET_META_DATA: return StreamCore.metaData(host, args[0]);
            case STREAM_SET_BLOCKING: {
                StreamCore.stream(host, args[0], fn.name);
                return StreamCore.setBlocking(host, args[0], bool(ctx, fn, args[1], 1));
            }
            case STREAM_SET_TIMEOUT: {
                StreamCore.stream(host, args[0], fn.name);
                long seconds = lng(ctx, fn, args[1], 1);
                return StreamCore.setTimeout(host, args[0], seconds, has(args, 2) ? (Long) lng(ctx, fn, args[2], 2) : null);
            }
            case STREAM_IS_LOCAL: return StreamCore.isLocal(host, args[0]);
            case STREAM_GET_WRAPPERS: return B1UserWrappers.wrappers(ctx);
            case FPRINTF: {
                PhpStream stream = StreamCore.stream(host, args[0], fn.name);
                byte[] format = B1FileBuiltins.path(ctx, fn, args, held, 1);
                byte[] text = SprintfCore.format(host, format, java.util.Arrays.copyOfRange(args, 2, args.length), 2);
                return StreamCore.printTo(host, fn.name, stream, text);
            }
            case VFPRINTF: {
                PhpStream stream = StreamCore.stream(host, args[0], fn.name);
                byte[] format = B1FileBuiltins.path(ctx, fn, args, held, 1);
                B1Array values = arr(ctx, fn, args[2], 2);
                Object[] list = new Object[values.size()];
                for (int i = 0; i < list.length; i++) list[i] = values.valueAt(i);
                return StreamCore.printTo(host, fn.name, stream, SprintfCore.format(host, format, list, -1));
            }
            case GET_RESOURCE_TYPE: return StreamCore.resourceType(host, args[0]);
            case GET_RESOURCE_ID: return StreamCore.resourceId(host, args[0]);
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** The whole-file functions, the stream contexts and str_getcsv. */
    private static Object files(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case FILE_GET_CONTENTS: {
                byte[] filename = B1FileBuiltins.path(ctx, fn, args, held, 0);
                boolean include = bool(ctx, fn, args, 1, false);
                long offset = lng(ctx, fn, args, 3, 0);
                Long length = nullableLng(ctx, fn, args, 4);
                return StreamCore.getContents(host, filename, include, B1FileBuiltins.optional(args, 2), offset, length);
            }
            case FILE_PUT_CONTENTS: {
                byte[] filename = B1FileBuiltins.path(ctx, fn, args, held, 0);
                long flags = lng(ctx, fn, args, 2, 0);
                return StreamCore.putContents(host, filename, args[1], flags, B1FileBuiltins.optional(args, 3));
            }
            case FILE: {
                byte[] filename = B1FileBuiltins.path(ctx, fn, args, held, 0);
                return StreamCore.file(host, filename, lng(ctx, fn, args, 1, 0), B1FileBuiltins.optional(args, 2));
            }
            case READFILE: {
                byte[] filename = B1FileBuiltins.path(ctx, fn, args, held, 0);
                boolean include = bool(ctx, fn, args, 1, false);
                return StreamCore.readfile(host, filename, include, B1FileBuiltins.optional(args, 2));
            }
            case STREAM_CONTEXT_CREATE: {
                Object options = has(args, 0) ? CoreArgs.nullableArray(host, args[0], fn.name, 1, "options") : null;
                Object params = has(args, 1) ? CoreArgs.nullableArray(host, args[1], fn.name, 2, "params") : null;
                return StreamContextCore.create(host, options, params);
            }
            case STREAM_CONTEXT_GET_OPTIONS: return StreamContextCore.decode(host, args[0], fn.name).options();
            case STREAM_CONTEXT_SET_OPTION: {
                int count = 0;
                for (int i = 0; i < args.length; i++) if (has(args, i)) count = i + 1;
                return StreamContextCore.setOption(host, count, args[0], args[1], B1FileBuiltins.optional(args, 2),
                        has(args, 3), B1FileBuiltins.optional(args, 3));
            }
            case STREAM_CONTEXT_SET_OPTIONS: {
                StreamContextCore target = StreamContextCore.decode(host, args[0], fn.name);
                target.setOptions(arr(ctx, fn, args[1], 1));
                return Boolean.TRUE;
            }
            case STREAM_CONTEXT_GET_DEFAULT: {
                Object options = has(args, 0) ? CoreArgs.nullableArray(host, args[0], fn.name, 1, "options") : null;
                return out(StreamContextCore.getDefault(host, options));
            }
            case STREAM_CONTEXT_SET_DEFAULT: return out(StreamContextCore.getDefault(host, arr(ctx, fn, args[0], 0)));
            case STR_GETCSV: {
                // zpp converts all four strings before php_csv_handle_escape_argument and the checks look at them
                byte[] string = B1FileBuiltins.path(ctx, fn, args, held, 0);
                byte[] separator = optionalString(ctx, fn, args, held, 1);
                byte[] enclosureText = optionalString(ctx, fn, args, held, 2);
                byte[] escapeText = optionalString(ctx, fn, args, held, 3);
                byte delimiter = CsvCore.character(host, separator, fn.name, 2, "separator", (byte) ',');
                byte enclosure = CsvCore.character(host, enclosureText, fn.name, 3, "enclosure", (byte) '"');
                int escape = CsvCore.escape(host, escapeText, fn.name, 4);
                Object values = CsvCore.parse(host, null, string, delimiter, enclosure, escape, host.multibyteCtype());
                return values != null ? values : new B1Array(1).append(ctx, null);
            }
            case STREAM_ISATTY: {
                PhpStream stream = StreamCore.stream(host, args[0], fn.name);
                if (System.console() == null || stream.uri == null) return Boolean.FALSE;
                return Boolean.valueOf(stream.uri.equals("php://stdin") || stream.uri.equals("php://stdout")
                        || stream.uri.equals("php://stderr"));
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** An optional string parameter's bytes, or null when not passed. */
    private static byte[] optionalString(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held, int index) {
        return has(args, index) ? B1FileBuiltins.path(ctx, fn, args, held, index) : null;
    }
}
