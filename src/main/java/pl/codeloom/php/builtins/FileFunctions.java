package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CsvCore;
import pl.codeloom.php.core.FileCore;
import pl.codeloom.php.core.PhpResource;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.core.PhpStreams;
import pl.codeloom.php.core.StreamCore;
import pl.codeloom.php.runtime.ArrayKey;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.SourceLocation;
import pl.codeloom.php.runtime.Str;

import java.io.IOException;

/**
 * The filesystem and stream functions on Truffle PHP: Args parses, the shared core ({@link StreamCore},
 * {@link FileCore}, {@link CsvCore}: plain files and php://memory, temp, input, stdin, stdout, stderr and output)
 * runs them, as it does for B1. Files are reached through the context's Env ({@link TruffleFileSystem}), so the
 * embedder's IO policy and file system apply; the standard streams are the Env's. What stays here is Truffle PHP's
 * own: the CLI's STDIN/STDOUT/STDERR constants, the scanners' file reads, the ini parser and fscanf.
 */
final class FileFunctions {
    private FileFunctions() {
    }

    static void register(Registry r) {
        registerStreams(r);
        registerFiles(r);
        StreamContext.register(r);
        SocketFunctions.register(r);
    }

    private static void registerStreams(Registry r) {
        r.fn("fopen", (context, a) -> StreamCore.fopen(host(context), bytes(a, 0), bytes(a, 1), Args.bool(a, 2, false),
                Args.get(a, 3, PhpNull.NULL)));
        r.fn("fclose", (context, a) -> StreamCore.fclose(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("fread", (context, a) -> StreamCore.fread(host(context), Args.get(a, 0, PhpNull.NULL), Args.lng(a, 1, 0)));
        r.fn("fwrite", (context, a) -> write(context, a, "fwrite"));
        r.fn("fputs", (context, a) -> write(context, a, "fputs"));
        r.fn("fprintf", (context, a) -> {
            Args.arity(a, "fprintf", 2, Integer.MAX_VALUE);
            TruffleCoreHost host = host(context);
            PhpStream stream = StreamCore.stream(host, Args.get(a, 0), "fprintf");
            Args.string(context, a, 1, "fprintf", "format", false);
            return StreamCore.printTo(host, "fprintf", stream, Str.bytes(Sprintf.format(a, 1, "fprintf")));
        });
        r.fn("vfprintf", (context, a) -> {
            Args.arity(a, "vfprintf", 3, 3);
            TruffleCoreHost host = host(context);
            PhpStream stream = StreamCore.stream(host, Args.get(a, 0), "vfprintf");
            return StreamCore.printTo(host, "vfprintf", stream, Str.bytes(Sprintf.formatArray(context, a, 1,
                    "vfprintf")));
        });
        r.fn("fscanf", "00*", (context, a) -> {
            Args.arity(a, "fscanf", 2, Integer.MAX_VALUE);
            PhpResource resource = StreamCore.resource(host(context), Args.get(a, 0), "fscanf", 1, "stream", false);
            TruffleString format = Args.string(context, a, 1, "fscanf", "format", false);
            if (resource.isClosed() || !(resource.getHandle() instanceof PhpStream stream)) {
                throw new PhpError("TypeError", "fscanf(): supplied resource is not a valid File-Handle resource");
            }
            byte[] line = stream.readLine(-1);
            return line == null ? Boolean.FALSE : Scanf.scan(line, Str.readBytes(format), a, 2);
        });
        r.fn("fgets", (context, a) -> StreamCore.fgets(host(context), Args.get(a, 0, PhpNull.NULL), optionalLong(a, 1)));
        r.fn("fgetc", (context, a) -> StreamCore.fgetc(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("feof", (context, a) -> StreamCore.feof(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("fseek", (context, a) -> StreamCore.fseek(host(context), Args.get(a, 0, PhpNull.NULL), Args.lng(a, 1, 0),
                Args.lng(a, 2, PhpStream.SEEK_SET)));
        r.fn("ftell", (context, a) -> StreamCore.ftell(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("rewind", (context, a) -> StreamCore.rewind(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("fflush", (context, a) -> StreamCore.fflush(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("flock", "001", (context, a) -> StreamCore.flock(host(context), Args.get(a, 0, PhpNull.NULL),
                Args.lng(a, 1, 0), Args.has(a, 2) ? Args.ref(a, 2) : null));
        r.fn("ftruncate", (context, a) -> StreamCore.ftruncate(host(context), Args.get(a, 0, PhpNull.NULL),
                Args.lng(a, 1, 0)));
        r.fn("fpassthru", (context, a) -> StreamCore.fpassthru(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("fstat", (context, a) -> StreamCore.fstat(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("tmpfile", (context, a) -> StreamCore.tmpfile(host(context)));
        r.fn("fgetcsv", (context, a) -> {
            TruffleCoreHost host = host(context);
            Object stream = Args.get(a, 0, PhpNull.NULL);
            StreamCore.stream(host, stream, "fgetcsv");
            Long length = optionalLong(a, 1);
            byte delimiter = CsvCore.character(host, optionalBytes(a, 2), "fgetcsv", 3, "separator", (byte) ',');
            byte enclosure = CsvCore.character(host, optionalBytes(a, 3), "fgetcsv", 4, "enclosure", (byte) '"');
            int escape = CsvCore.escape(host, optionalBytes(a, 4), "fgetcsv", 5);
            return StreamCore.fgetcsv(host, stream, length, delimiter, enclosure, escape);
        });
        r.fn("fputcsv", (context, a) -> {
            TruffleCoreHost host = host(context);
            Object stream = Args.get(a, 0, PhpNull.NULL);
            StreamCore.stream(host, stream, "fputcsv");
            Object fields = Args.array(a, 1, "fputcsv", "fields");
            byte delimiter = CsvCore.character(host, optionalBytes(a, 2), "fputcsv", 3, "separator", (byte) ',');
            byte enclosure = CsvCore.character(host, optionalBytes(a, 3), "fputcsv", 4, "enclosure", (byte) '"');
            int escape = CsvCore.escape(host, optionalBytes(a, 4), "fputcsv", 5);
            byte[] eol = Args.has(a, 5) && Args.get(a, 5) != PhpNull.NULL ? bytes(a, 5) : null;
            return StreamCore.fputcsv(host, stream, fields, delimiter, enclosure, escape, eol);
        });
        r.fn("stream_get_contents", (context, a) -> StreamCore.getContents(host(context), Args.get(a, 0, PhpNull.NULL),
                optionalLong(a, 1), Args.lng(a, 2, -1)));
        r.fn("stream_get_meta_data", (context, a) -> StreamCore.metaData(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("stream_set_blocking", (context, a) -> StreamCore.setBlocking(host(context), Args.get(a, 0, PhpNull.NULL),
                Args.bool(a, 1, false)));
        r.fn("stream_set_timeout", (context, a) -> StreamCore.setTimeout(host(context), Args.get(a, 0, PhpNull.NULL),
                Args.lng(a, 1, 0), Args.has(a, 2) ? (Long) Args.lng(a, 2, 0) : null));
        r.fn("stream_get_wrappers", (context, a) -> StreamCore.wrappers(host(context)));
        r.fn("stream_is_local", (context, a) -> StreamCore.isLocal(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("is_resource", (context, a) -> StreamCore.isResource(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("get_resource_type", (context, a) -> StreamCore.resourceType(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("get_resource_id", (context, a) -> StreamCore.resourceId(host(context), Args.get(a, 0, PhpNull.NULL)));

        // ---- whole files ----
        r.fn("file_put_contents", (context, a) -> StreamCore.putContents(host(context), bytes(a, 0),
                Args.get(a, 1), Args.lng(a, 2, 0), Args.get(a, 3, PhpNull.NULL)));
        r.fn("file", (context, a) -> StreamCore.file(host(context), bytes(a, 0), Args.lng(a, 1, 0),
                Args.get(a, 2, PhpNull.NULL)));
        r.fn("file_get_contents", (context, a) -> StreamCore.getContents(host(context), bytes(a, 0),
                Args.bool(a, 1, false), Args.get(a, 2, PhpNull.NULL), Args.lng(a, 3, 0), optionalLong(a, 4)));
        r.fn("readfile", (context, a) -> StreamCore.readfile(host(context), bytes(a, 0), Args.bool(a, 1, false),
                Args.get(a, 2, PhpNull.NULL)));
        r.fn("parse_ini_string", (context, a) -> {
            Args.arity(a, "parse_ini_string", 1, 3);
            TruffleString ini = Args.string(context, a, 0, "parse_ini_string", "ini_string", false);
            return IniParser.parse(context, Str.bytes(ini), iniSections(context, a, "parse_ini_string"),
                    iniMode(context, a, "parse_ini_string"), null);
        });
        r.fn("parse_ini_file", (context, a) -> {
            Args.arity(a, "parse_ini_file", 1, 3);
            String name = Str.java(Args.string(context, a, 0, "parse_ini_file", "filename", false));
            if (name.indexOf(0) >= 0) {
                throw new PhpError("ValueError", "parse_ini_file(): Argument #1 ($filename) must not contain any null "
                        + "bytes");
            }
            boolean sections = iniSections(context, a, "parse_ini_file");
            long mode = iniMode(context, a, "parse_ini_file");
            if (name.isEmpty()) {
                throw new PhpError("ValueError", "parse_ini_file(): Argument #1 ($filename) must not be empty");
            }
            byte[] text = readForZend(context, "parse_ini_file", name);
            return text == null ? Boolean.FALSE : IniParser.parse(context, text, sections, mode, name);
        });
        r.fn("md5_file", (context, a) -> FileCore.hashFile(host(context), "md5_file", "MD5", bytes(a, 0),
                Args.bool(a, 1, false)));
        r.fn("sha1_file", (context, a) -> FileCore.hashFile(host(context), "sha1_file", "SHA-1", bytes(a, 0),
                Args.bool(a, 1, false)));
    }

    private static void registerFiles(Registry r) {
        // ---- metadata (php_stat) ----
        stat(r, "file_exists", FileCore.FS_EXISTS);
        stat(r, "is_file", FileCore.FS_IS_FILE);
        stat(r, "is_dir", FileCore.FS_IS_DIR);
        stat(r, "is_link", FileCore.FS_IS_LINK);
        stat(r, "is_readable", FileCore.FS_IS_R);
        stat(r, "is_writable", FileCore.FS_IS_W);
        stat(r, "is_writeable", FileCore.FS_IS_W);
        stat(r, "is_executable", FileCore.FS_IS_X);
        stat(r, "filesize", FileCore.FS_SIZE);
        stat(r, "filemtime", FileCore.FS_MTIME);
        stat(r, "fileatime", FileCore.FS_ATIME);
        stat(r, "filectime", FileCore.FS_CTIME);
        stat(r, "fileperms", FileCore.FS_PERMS);
        stat(r, "fileinode", FileCore.FS_INODE);
        stat(r, "fileowner", FileCore.FS_OWNER);
        stat(r, "filegroup", FileCore.FS_GROUP);
        stat(r, "filetype", FileCore.FS_TYPE);
        stat(r, "stat", FileCore.FS_STAT);
        stat(r, "lstat", FileCore.FS_LSTAT);
        r.fn("realpath", (context, a) -> FileCore.realpath(host(context), bytes(a, 0)));
        r.fn("clearstatcache", (context, a) -> {
            FileCore.clearStatCache(host(context), Args.has(a, 1) ? bytes(a, 1) : new byte[0]);
            return PhpNull.NULL;
        });
        r.fn("disk_free_space", (context, a) -> FileCore.diskFreeSpace(host(context), bytes(a, 0)));

        // ---- changes ----
        r.fn("touch", (context, a) -> FileCore.touch(host(context), bytes(a, 0), optionalLong(a, 1), optionalLong(a, 2)));
        r.fn("unlink", (context, a) -> FileCore.unlink(host(context), bytes(a, 0), Args.get(a, 1, PhpNull.NULL)));
        r.fn("mkdir", (context, a) -> FileCore.mkdir(host(context), bytes(a, 0), Args.lng(a, 1, 0777),
                Args.bool(a, 2, false), Args.get(a, 3, PhpNull.NULL)));
        r.fn("rmdir", (context, a) -> FileCore.rmdir(host(context), bytes(a, 0), Args.get(a, 1, PhpNull.NULL)));
        r.fn("rename", (context, a) -> FileCore.rename(host(context), bytes(a, 0), bytes(a, 1),
                Args.get(a, 2, PhpNull.NULL)));
        r.fn("copy", (context, a) -> FileCore.copy(host(context), bytes(a, 0), bytes(a, 1), Args.get(a, 2, PhpNull.NULL)));
        r.fn("chmod", (context, a) -> FileCore.chmod(host(context), bytes(a, 0), Args.lng(a, 1, 0)));
        r.fn("umask", a -> 18L);
        r.fn("sys_get_temp_dir", (context, a) -> FileCore.tempDirectory(host(context)));
        r.fn("tempnam", (context, a) -> FileCore.tempnam(host(context), bytes(a, 0), bytes(a, 1)));

        // ---- directories ----
        r.fn("scandir", (context, a) -> FileCore.scandir(host(context), bytes(a, 0), Args.lng(a, 1, 0),
                Args.get(a, 2, PhpNull.NULL)));
        r.fn("glob", (context, a) -> FileCore.glob(host(context), bytes(a, 0), Args.lng(a, 1, 0)));
        r.fn("opendir", (context, a) -> FileCore.opendir(host(context), bytes(a, 0), Args.get(a, 1, PhpNull.NULL)));
        r.fn("readdir", (context, a) -> FileCore.readdir(host(context), Args.get(a, 0, PhpNull.NULL)));
        r.fn("rewinddir", (context, a) -> {
            FileCore.rewinddir(host(context), Args.get(a, 0, PhpNull.NULL));
            return PhpNull.NULL;
        });
        r.fn("closedir", (context, a) -> {
            FileCore.closedir(host(context), Args.get(a, 0, PhpNull.NULL));
            return PhpNull.NULL;
        });
        r.fn("getcwd", (context, a) -> FileCore.getcwd(host(context)));
        r.fn("chdir", (context, a) -> FileCore.chdir(host(context), bytes(a, 0)));
    }

    private static void stat(Registry r, String name, int type) {
        r.fn(name, (context, a) -> FileCore.stat(host(context), name, type, bytes(a, 0)));
    }

    // ---- helpers ----

    static TruffleCoreHost host(PhpContext context) {
        return TruffleCoreHost.of(context);
    }

    /** A string argument's bytes (Args' conversion). */
    private static byte[] bytes(Object[] a, int index) {
        return Str.readBytes(Args.str(a, index));
    }

    /** An optional string argument's bytes, or null when not passed. */
    private static byte[] optionalBytes(Object[] a, int index) {
        return Args.has(a, index) ? bytes(a, index) : null;
    }

    /** An optional ?int argument: null when not passed or null. */
    private static Long optionalLong(Object[] a, int index) {
        return Args.has(a, index) && Args.get(a, index) != PhpNull.NULL ? (Long) Args.lng(a, index, 0) : null;
    }

    /** fwrite(stream, data, length = null) and fputs. */
    private static Object write(PhpContext context, Object[] a, String function) {
        TruffleCoreHost host = host(context);
        Object stream = Args.get(a, 0, PhpNull.NULL);
        StreamCore.stream(host, stream, function);
        return StreamCore.fwrite(host, function, stream, bytes(a, 1), optionalLong(a, 2));
    }

    /** The argument as an open stream, with php-src's TypeErrors (the first argument). */
    static PhpStream stream(Object[] a, String function) {
        return StreamCore.stream(TruffleCoreHost.AMBIENT, Args.get(a, 0, PhpNull.NULL), function);
    }

    /** A stream's resource; the context closes the stream at its end if the script doesn't. */
    static PhpResource resource(PhpContext context, PhpStream stream) {
        return StreamCore.resource(host(context), stream);
    }

    /** A stream the context closes at its end if nothing else does (curl's CURLFile sources). */
    static void track(PhpContext context, PhpStream stream) {
        context.builtinState().core().files.track(stream);
    }

    /** A stream closed by its owner (a process's pipes): no longer the context's to close. */
    static void close(PhpContext context, PhpStream stream) {
        StreamCore.close(host(context), stream);
    }

    /** php_stream_open_wrapper without REPORT_ERRORS: the stream or null, nothing reported. */
    @TruffleBoundary
    static PhpStream openStream(PhpContext context, String name, String mode) {
        return StreamCore.openQuietly(host(context), name, mode);
    }

    /** php_stream_free of a stream the caller owns. */
    @TruffleBoundary
    static void closeStream(PhpStream stream) {
        try {
            stream.close();
        } catch (IOException e) {
            // php-src's fclose returns true whatever close(2) says
        }
    }

    static Object key(String name) {
        return ArrayKey.of(Str.of(name));
    }

    /** sapi/cli's cli_register_file_handles: STDIN, STDOUT and STDERR, resources 1 to 3. */
    static void defineStdStreams(PhpContext context) {
        String[] names = {"STDIN", "STDOUT", "STDERR"};
        TruffleCoreHost host = host(context);
        for (int fd = 0; fd < 3; fd++) {
            context.defineConstant(names[fd], new PhpResource(fd + 1, "stream", new PhpStreams.Standard(host, fd,
                    fd == 0 ? "rb" : "wb", "php://" + names[fd].toLowerCase(java.util.Locale.ROOT))));
        }
    }

    /**
     * A file as zend_stream_open reads it for the scanners (php_stream_open_for_zend_ex): through the include path
     * ("."), then beside the running script (php_resolve_path); null after the warning if it can't be read.
     */
    @TruffleBoundary
    static byte[] readForZend(PhpContext context, String function, String name) {
        try {
            TruffleFile file = context.getEnv().getPublicTruffleFile(name);
            if (!file.exists() && !file.isAbsolute() && !name.startsWith("./") && !name.startsWith("../")) {
                TruffleFile beside = context.getEnv().getPublicTruffleFile(SourceLocation.current().file())
                        .resolveSibling(name);
                file = beside.exists() ? beside : file;
            }
            return file.readAllBytes();
        } catch (IOException e) {
            ErrorFunctions.raise(context, ErrorFunctions.E_WARNING, Str.of(function + "(" + name
                    + "): Failed to open stream: " + MailFunctions.reason(e)), SourceLocation.current());
            return null;
        }
    }

    private static boolean iniSections(PhpContext context, Object[] a, String function) {
        return Args.has(a, 1) && Args.bool(context, a, 1, function, "process_sections");
    }

    private static long iniMode(PhpContext context, Object[] a, String function) {
        return Args.has(a, 2) ? Args.integer(context, a, 2, function, "scanner_mode", "int") : IniParser.NORMAL;
    }
}
