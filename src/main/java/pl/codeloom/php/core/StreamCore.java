package pl.codeloom.php.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.OpenOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The stream functions of ext/standard (file.c, streamsfuncs.c) over php-src's stream layer ({@link PhpStream}):
 * opening (php_stream_open_wrapper: the php:// streams and plain files), reading and writing, whole-file reads and
 * writes, locks, and the resources that name streams. Each runtime parses the arguments; the bodies here are the
 * one implementation both run. A stream argument is the host value as given (a {@link PhpResource}).
 */
public final class StreamCore {
    private StreamCore() {
    }

    /**
     * The request's streams (php-src's EG(regular_list) entries of type stream, FG(default_context),
     * DIRG(default_dir)): what is open is closed when the request ends (B1's shutdown, Truffle PHP's context close)
     * and before a restored request starts.
     */
    public static final class State {
        /** The streams opened and not closed yet. */
        private Set<PhpStream> open = Collections.newSetFromMap(new IdentityHashMap<>());
        /** FG(default_context), made on first use. */
        StreamContextCore defaultContext;
        /** DIRG(default_dir): the last opendir()'s handle, held (counted), or null. */
        PhpResource defaultDir;
        /** The host that holds defaultDir. */
        private PhpHost dirHost;
        /** The current directory a host without its own keeps (B1's), or null for the process's. */
        public String currentDirectory;

        /**
         * Truffle PHP frees a stream nothing refers to when its collector does (its channel closed by the JDK's
         * cleaner): its open streams are held weakly, and closed at the context's end if still there.
         */
        public void trackWeakly() {
            Set<PhpStream> weak = Collections.newSetFromMap(new WeakHashMap<>());
            weak.addAll(open);
            open = weak;
        }

        /** A stream the request closes at its end if the script doesn't (a socket, a pipe, ...). */
        public void track(PhpStream stream) {
            open.add(stream);
        }

        /** A stream closed by its own owner (a process's pipes): no longer the request's to close. */
        public void untrack(PhpStream stream) {
            open.remove(stream);
        }

        /** The host defaultDir was retained through, which releases it. */
        void dirHost(PhpHost host) {
            dirHost = host;
        }

        /** Whether a stream (an OS handle, a directory handle) is open. */
        public boolean holdsHandles() {
            return !open.isEmpty();
        }

        /** Closes every stream left open and drops the default context and directory (idempotent). */
        public void close() {
            PhpResource dir = defaultDir;
            if (dir != null) {
                defaultDir = null;
                dirHost.release(dir);
            }
            for (PhpStream stream : new ArrayList<>(open)) {
                closeQuietly(stream);
            }
            open.clear();
            StreamContextCore context = defaultContext;
            if (context != null) {
                defaultContext = null;
                context.free();
            }
        }

        /** A restored request starts with nothing of the previous one: no stream, the process's directory. */
        public void restore() {
            close();
            currentDirectory = null;
        }
    }

    // ------------------------------------------------------------------ resources

    /** Z_PARAM_RESOURCE (open: and the open-stream check of PHP_Z_PARAM_STREAM), with php-src's TypeErrors. */
    public static PhpResource resource(PhpHost host, Object value, String function, int index, String parameter,
                                       boolean open) {
        Object given = value == null ? null : host.deref(value);
        if (!(given instanceof PhpResource resource)) {
            throw host.error("TypeError", function + "(): Argument #" + index + " ($" + parameter
                    + ") must be of type resource, " + CoreArgs.typeName(host, given == null ? host.nil() : given)
                    + " given");
        }
        if (open && resource.isClosed()) {
            throw host.error("TypeError", function + "(): Argument #" + index + " ($" + parameter
                    + ") must be an open stream resource");
        }
        return resource;
    }

    /** PHP_Z_PARAM_STREAM: the first argument as an open stream (a resource of another type isn't one). */
    public static PhpStream stream(PhpHost host, Object value, String function) {
        if (resource(host, value, function, 1, "stream", true).getHandle() instanceof PhpStream stream) {
            return stream;
        }
        throw host.error("TypeError", function + "(): Argument #1 ($stream) must be an open stream resource");
    }

    /**
     * _php_stream_alloc's zend_register_resource: a new stream takes its resource (and so the next resource id)
     * whether a script ever sees it or not; the request closes it at its end if nothing does before.
     */
    static <S extends PhpStream> S registered(PhpHost host, S stream) {
        stream.resource = host.newResource("stream", stream);
        if (stream instanceof PhpStreams.Memory memory && memory.isTemp()) {
            // _php_stream_temp_create_ex allocates the inner memory stream after the temp stream
            host.newResource("stream", null);
        }
        host.state().files.track(stream);
        return stream;
    }

    /** php_stream_to_zval: a stream's resource (owned by the caller), registered now if it isn't yet. */
    public static PhpResource resource(PhpHost host, PhpStream stream) {
        if (stream.resource == null) {
            registered(host, stream);
        }
        return stream.resource;
    }

    /** php_stream_memory_open(TEMP_STREAM_READONLY, ...): a read-only memory stream resource over a copy of bytes. */
    public static PhpResource memoryStream(PhpHost host, byte[] contents) {
        return resource(host, new PhpStreams.Memory("MEMORY", "rb", null, true, false, contents.clone()));
    }

    /** php_stream_free: the stream closes, quietly as php-src's fclose returns true whatever close(2) says. */
    public static void close(PhpHost host, PhpStream stream) {
        host.state().files.untrack(stream);
        closeQuietly(stream);
        if (stream.resource != null) {
            stream.resource.close();
        }
    }

    /** Raises the notice a stream's raw operation left as the builtin's (php_error_docref's "function(): "). */
    public static void reported(PhpHost host, String function, PhpStream stream) {
        String failure = stream.takeFailure();
        if (failure != null) {
            host.notice(function + "(): " + failure);
        }
    }

    static void closeQuietly(PhpStream stream) {
        try {
            stream.close();
        } catch (IOException e) {
            // php-src's fclose returns true whatever close(2) says
        }
    }

    /**
     * The last reference to a resource went (zend_list_free): its stream closes, its context's options go. Hosts
     * that count values (B1) call it; Truffle PHP's collector frees resources.
     */
    public static void freeResource(PhpHost host, PhpResource resource) {
        Object handle = resource.getHandle();
        if (handle instanceof PhpStream stream) {
            close(host, stream);
        } else if (handle instanceof StreamContextCore context) {
            context.free();
        }
        resource.close();
    }

    /** is_resource(): an open resource. */
    public static boolean isResource(PhpHost host, Object value) {
        return host.deref(value) instanceof PhpResource resource && !resource.isClosed();
    }

    /** get_resource_type(): "Unknown" once closed. */
    public static Object resourceType(PhpHost host, Object value) {
        return ascii(host, resource(host, value, "get_resource_type", 1, "resource", false).getType());
    }

    /** get_resource_id(). */
    public static long resourceId(PhpHost host, Object value) {
        return resource(host, value, "get_resource_id", 1, "resource", false).getId();
    }

    // ------------------------------------------------------------------ opening

    /** The wrappers PHP has that the core doesn't open (is_url: whether stream_is_local() is false for them). */
    private static final List<String> FOREIGN = List.of("http", "https", "ftp", "ftps", "data", "glob", "phar",
            "compress.zlib");

    /** Whether PHP has a wrapper for the protocol that the core doesn't open. */
    static boolean foreign(String protocol) {
        return FOREIGN.contains(protocol);
    }

    /**
     * php_stream_locate_url_wrapper's protocol: [A-Za-z0-9+.-]{2,} before "://" (or "data:"), lower-cased; null for
     * a plain path.
     */
    static String protocol(String name) {
        int n = 0;
        while (n < name.length()) {
            char c = name.charAt(n);
            if (!(Character.isLetterOrDigit(c) && c < 128 || c == '+' || c == '-' || c == '.')) {
                break;
            }
            n++;
        }
        if (n > 1 && n < name.length() && name.charAt(n) == ':'
                && (name.startsWith("//", n + 1) || n == 4 && name.regionMatches(true, 0, "data:", 0, 5))) {
            return name.substring(0, n).toLowerCase(Locale.ROOT);
        }
        return null;
    }

    /**
     * php_stream_open_wrapper_ex(name, mode, REPORT_ERRORS): a php:// stream or a plain file, registered (it takes a
     * resource id), or null after the warning ("function(name): Failed to open stream: reason"). An empty name is
     * php-src's ValueError.
     */
    public static PhpStream open(PhpHost host, String function, String name, String mode) {
        PhpStream stream = open(host, function, name, mode, true);
        return stream == null ? null : registered(host, stream);
    }

    /** php_stream_open_wrapper_ex without REPORT_ERRORS: the stream (registered), or null with nothing reported. */
    public static PhpStream openQuietly(PhpHost host, String name, String mode) {
        PhpStream stream = open(host, null, name, mode, false);
        return stream == null ? null : registered(host, stream);
    }

    private static PhpStream open(PhpHost host, String function, String name, String mode, boolean report) {
        if (name.isEmpty()) {
            throw host.error("ValueError", "Path must not be empty");
        }
        String protocol = protocol(name);
        if (protocol == null) {
            return openFile(host, function, name, mode, name, report);
        }
        if (protocol.equals("php")) {
            return openPhp(host, function, name, mode, report);
        }
        if (protocol.equals("file")) {
            return openFile(host, function, name.substring(7), mode, name, report);
        }
        if (FOREIGN.contains(protocol)) {
            host.unmodeled("the " + protocol + ":// wrapper");
            return null;
        }
        // php_stream_locate_url_wrapper warns whatever the options, with the name as written (up to 31 bytes); the
        // quiet opens (Truffle PHP's curl and mail sources) have no function name to warn with
        if (function != null) {
            host.warning(function + "(): Unable to find the wrapper \"" + name.substring(0, Math.min(protocol.length(),
                    31)) + "\" - did you forget to enable it when you configured PHP?");
        }
        return openFile(host, function, name, mode, name, report);
    }

    /** php_stream_url_wrap_php: php://memory, temp, input, stdin, stdout, stderr and output. */
    private static PhpStream openPhp(PhpHost host, String function, String name, String mode, boolean report) {
        String target = name.substring(6).toLowerCase(Locale.ROOT);
        if (target.startsWith("temp")) {
            return temp(host, function, name, mode, target);
        }
        switch (target) {
            case "memory":
                return PhpStreams.Memory.open(host, "MEMORY", mode, name);
            case "input":
                return new PhpStreams.Memory("Input", "rb", name, true, false, host.requestBody());
            case "stdin":
                return new PhpStreams.Standard(host, 0, mode, name);
            case "stdout":
                return new PhpStreams.Standard(host, 1, mode, name);
            case "stderr":
                return new PhpStreams.Standard(host, 2, mode, name);
            case "output":
                return new PhpStreams.Output(host, name);
            default:
                break;
        }
        if (target.startsWith("fd/") || target.startsWith("filter/")) {
            host.unmodeled("php://" + target.substring(0, target.indexOf('/') + 1));
            return null;
        }
        if (report) {
            host.warning(function + "(): Invalid php:// URL specified");
            host.warning(function + "(" + name + "): Failed to open stream: operation failed");
        }
        return null;
    }

    /**
     * php://temp, and any php://temp... name: PHP_STREAM_MAX_MEM (2 MiB) or the strtol of what follows
     * "/maxmemory:"; a negative one is zend_argument_value_error(2) of the function opening it.
     */
    private static PhpStream temp(PhpHost host, String function, String name, String mode, String target) {
        long maxMemory = 2 * 1024 * 1024;
        if (target.startsWith("/maxmemory:", 4)) {
            maxMemory = strtol(target, 15);
            if (maxMemory < 0) {
                String parameter = switch (function == null ? "" : function) {
                    case "fopen" -> "mode";
                    case "file_get_contents", "readfile" -> "use_include_path";
                    case "file_put_contents" -> "data";
                    case "file" -> "flags";
                    case "copy" -> "to";
                    case "md5_file", "sha1_file" -> "binary";
                    default -> null;
                };
                if (parameter == null) {
                    host.unmodeled("a negative php://temp maxmemory");
                    return null;
                }
                throw host.error("ValueError", function + "(): Argument #2 ($" + parameter
                        + ") must be greater than or equal to 0");
            }
        }
        return PhpStreams.Memory.temp(host, mode, name, maxMemory);
    }

    /** strtol(s + from, NULL, 10): leading space, a sign, the digits; clamped to the long range on overflow. */
    static long strtol(String s, int from) {
        int i = from;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) >= '\t' && s.charAt(i) <= '\r')) {
            i++;
        }
        boolean negative = false;
        if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
            negative = s.charAt(i) == '-';
            i++;
        }
        long value = 0;
        boolean overflow = false;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            int digit = s.charAt(i) - '0';
            if (value > (Long.MAX_VALUE - digit) / 10) {
                overflow = true;
            } else {
                value = value * 10 + digit;
            }
            i++;
        }
        if (overflow) {
            return negative ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
        return negative ? -value : value;
    }

    /** IS_SLASH: '/', and on Windows a backslash too. */
    private static boolean separator(char c) {
        return c == '/' || c == '\\' && java.io.File.separatorChar == '\\';
    }

    /**
     * _php_stream_fopen's expand_filepath: "name/" where name is a file but not a directory fails (tsrm_realpath_r,
     * ENOENT) before any open(2).
     */
    private static boolean expandFails(PhpHost host, String path) {
        int end = path.length();
        while (end > 1 && separator(path.charAt(end - 1))) {
            end--;
        }
        if (end == path.length() || end == 1 && separator(path.charAt(0))) {
            return false;
        }
        PhpFile named = host.files().file(path.substring(0, end));
        return named.exists(true) && !FileCore.isDirectory(named);
    }

    /**
     * php_stream_parse_fopen_modes and the plain wrapper's open: r, w (truncate), a (append), x (create, failing
     * if the file exists: atomic, as O_EXCL), c (create, no truncation); + adds the other direction.
     */
    private static PhpStream openFile(PhpHost host, String function, String path, String mode, String uri,
                                      boolean report) {
        char kind = mode.isEmpty() ? 0 : mode.charAt(0);
        boolean plus = mode.indexOf('+') >= 0;
        Set<OpenOption> options = new HashSet<>();
        switch (kind) {
            case 'r' -> {
            }
            case 'w' -> {
                options.add(StandardOpenOption.CREATE);
                options.add(StandardOpenOption.TRUNCATE_EXISTING);
            }
            case 'a', 'c' -> options.add(StandardOpenOption.CREATE);
            case 'x' -> options.add(StandardOpenOption.CREATE_NEW);
            default -> {
                if (report) {
                    host.warning(function + "(" + uri + "): Failed to open stream: `" + mode + "' is not a valid "
                            + "mode for fopen");
                }
                return null;
            }
        }
        boolean appendOnWrite = false;
        if (plus) {
            options.add(StandardOpenOption.READ);
            options.add(StandardOpenOption.WRITE);
            appendOnWrite = kind == 'a';
        } else if (kind == 'r') {
            options.add(StandardOpenOption.READ);
        } else {
            options.add(StandardOpenOption.WRITE);
            if (kind == 'a') {
                options.add(StandardOpenOption.APPEND);
            }
        }
        String failure;
        try {
            PhpFile file = host.files().file(path);
            if (expandFails(host, path)) {
                failure = "No such file or directory";
            } else if (kind == 'x' && file.exists(false)) {
                failure = "File exists";
            } else if (FileCore.isDirectory(file)) {
                failure = "Is a directory";
            } else {
                return new PhpStreams.Plain(file, file.open(options), appendOnWrite, mode, uri);
            }
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            failure = FileCore.strerror(e);
        }
        if (kind == 'r' && !plus && failure.equals("Is a directory")) {
            // open(2) reads a directory on Linux (its reads then fail): not modelled
            host.unmodeled("fopen() of a directory for reading");
        }
        if (report) {
            host.warning(function + "(" + uri + "): Failed to open stream: " + failure);
        }
        return null;
    }

    // ------------------------------------------------------------------ the functions

    /** fopen(filename, mode, use_include_path = false, context = null). */
    public static Object fopen(PhpHost host, byte[] filename, byte[] mode, boolean useIncludePath, Object context) {
        String name = FileCore.path(host, filename, "fopen", 1, "filename");
        StreamContextCore.fromArgument(host, context, "fopen", 4, "context", false);
        if (useIncludePath) {
            host.unmodeled("fopen() through the include path");
        }
        PhpStream stream = open(host, "fopen", name, new String(mode, StandardCharsets.ISO_8859_1));
        return stream == null ? (Object) Boolean.FALSE : resource(host, stream);
    }

    /** fclose(stream): a directory handle refuses ("must not be manually closed"). */
    public static boolean fclose(PhpHost host, Object value) {
        PhpStream stream = stream(host, value, "fclose");
        if (stream instanceof PhpStreams.Dir) {
            host.warning("fclose(): cannot close the provided stream, as it must not be manually closed");
            return false;
        }
        PhpResource resource = (PhpResource) host.deref(value);
        close(host, stream);
        resource.close();
        return true;
    }

    /** fread(stream, length). */
    public static Object fread(PhpHost host, Object value, long length) {
        PhpStream stream = stream(host, value, "fread");
        if (length <= 0) {
            throw host.error("ValueError", "fread(): Argument #2 ($length) must be greater than 0");
        }
        byte[] bytes = stream.read((int) Math.min(length, Integer.MAX_VALUE - 8));
        reported(host, "fread", stream);
        return bytes == null ? (Object) Boolean.FALSE : host.string(bytes);
    }

    /** fwrite(stream, data, length = null) and fputs. */
    public static Object fwrite(PhpHost host, String function, Object value, byte[] data, Long length) {
        PhpStream stream = stream(host, value, function);
        byte[] bytes = data;
        if (length != null) {
            bytes = Arrays.copyOf(data, (int) Math.min(data.length, Math.max(0, length)));
        }
        if (bytes.length == 0) {
            return 0L;
        }
        int written = stream.write(bytes);
        reported(host, function, stream);
        return written < 0 ? (Object) Boolean.FALSE : (Object) (long) written;
    }

    /** fprintf and vfprintf: the formatted text written, its length returned whether or not the stream took it. */
    public static long printTo(PhpHost host, String function, PhpStream stream, byte[] text) {
        // the stream was looked up before the formatting, whose __toString or warning handler may have closed it:
        // php-src then writes to the freed stream (PHP 8.5.13 crashes), this writes nothing
        if (text.length > 0 && !stream.isClosed()) {
            stream.write(text);
            reported(host, function, stream);
        }
        return text.length;
    }

    /** fgets(stream, length = null). */
    public static Object fgets(PhpHost host, Object value, Long length) {
        PhpStream stream = stream(host, value, "fgets");
        int limit = -1;
        if (length != null) {
            if (length <= 0) {
                throw host.error("ValueError", "fgets(): Argument #2 ($length) must be greater than 0");
            }
            limit = (int) Math.min(length - 1, Integer.MAX_VALUE - 8);
        }
        byte[] line = stream.readLine(limit);
        reported(host, "fgets", stream);
        return line == null ? (Object) Boolean.FALSE : host.string(line);
    }

    /** fgetc(stream). */
    public static Object fgetc(PhpHost host, Object value) {
        PhpStream stream = stream(host, value, "fgetc");
        byte[] c = stream.read(1);
        reported(host, "fgetc", stream);
        return c == null || c.length == 0 ? (Object) Boolean.FALSE : host.string(c);
    }

    public static boolean feof(PhpHost host, Object value) {
        return stream(host, value, "feof").atEof();
    }

    public static long fseek(PhpHost host, Object value, long offset, long whence) {
        return seek(host, "fseek", stream(host, value, "fseek"), offset, (int) whence);
    }

    /**
     * _php_stream_seek with its warning where a stream can't seek (beyond its buffer) and a forward SEEK_CUR can't
     * be read past.
     */
    static int seek(PhpHost host, String function, PhpStream stream, long offset, int whence) {
        int result = stream.seek(offset, whence);
        if (result != 0 && !stream.seekable() && !(whence == PhpStream.SEEK_CUR && offset >= 0)) {
            host.warning(function + "(): Stream does not support seeking");
        }
        reported(host, function, stream);
        return result;
    }

    public static Object ftell(PhpHost host, Object value) {
        long position = stream(host, value, "ftell").position();
        // only -1 is php_stream_tell's failure: a memory stream past 2^63 tells a negative offset
        return position == -1 ? (Object) Boolean.FALSE : (Object) position;
    }

    public static boolean rewind(PhpHost host, Object value) {
        return seek(host, "rewind", stream(host, value, "rewind"), 0, PhpStream.SEEK_SET) == 0;
    }

    public static boolean fflush(PhpHost host, Object value) {
        stream(host, value, "fflush");
        return true;
    }

    /** ftruncate(stream, size). */
    public static boolean ftruncate(PhpHost host, Object value, long size) {
        PhpStream stream = stream(host, value, "ftruncate");
        if (size < 0) {
            throw host.error("ValueError", "ftruncate(): Argument #2 ($size) must be greater than or equal to 0");
        }
        Boolean result = stream.truncate(size);
        if (result == null) {
            host.warning("ftruncate(): Can't truncate this stream!");
            return false;
        }
        return result;
    }

    /**
     * flock(stream, operation, &would_block): php_flock_common. LOCK_SH = 1, LOCK_EX = 2, LOCK_UN = 3, LOCK_NB = 4;
     * would_block (a by-reference argument, or null) becomes 1 when LOCK_NB found the lock taken. Streams without
     * locking return false.
     */
    public static boolean flock(PhpHost host, Object value, long operation, Object wouldBlock) {
        PhpStream stream = stream(host, value, "flock");
        int action = (int) (operation & 3);
        if (action == 0) {
            throw host.error("ValueError", "flock(): Argument #2 ($operation) must be one of LOCK_SH, LOCK_EX, "
                    + "or LOCK_UN");
        }
        if (wouldBlock != null) {
            host.assign(wouldBlock, 0L);
        }
        if (!stream.lockable()) {
            return false;
        }
        if (!(stream instanceof PhpStreams.Plain file)) {
            return true; // a standard stream: flock(2) on a pipe or terminal succeeds
        }
        if (action == 3) {
            FileLocks.unlock(file);
            return true;
        }
        int result = host.files().locks().lock(host, file, action == 2, (operation & 4) != 0);
        if (result == FileLocks.WOULD_BLOCK && wouldBlock != null) {
            host.assign(wouldBlock, 1L);
        }
        return result == FileLocks.LOCKED;
    }

    /** fpassthru(stream): the rest of the stream to the output; its length. */
    public static long fpassthru(PhpHost host, Object value) {
        PhpStream stream = stream(host, value, "fpassthru");
        byte[] rest = stream.readAll(-1);
        reported(host, "fpassthru", stream);
        if (stream instanceof PhpStreams.Plain && rest.length > 0) {
            // _php_stream_passthru maps a plain file and seeks past the mapping: eof stays unset
            stream.seek(stream.position(), PhpStream.SEEK_SET);
        }
        if (rest.length > 0) {
            host.writeOutput(rest);
        }
        return rest.length;
    }

    /** fstat(stream), or false. */
    public static Object fstat(PhpHost host, Object value) {
        PhpStream stream = stream(host, value, "fstat");
        if (stream instanceof PhpStreams.Memory memory && memory.spilled()) {
            host.unmodeled("fstat() of a php://temp stream past its maxmemory (a temporary file's stat)");
        }
        long[] stat = stream.stat();
        return stat == null ? (Object) Boolean.FALSE : FileCore.statArray(host, stat);
    }

    /** tmpfile(): a new file in the temporary directory, "r+b", deleted when closed. */
    public static Object tmpfile(PhpHost host) {
        PhpFile file;
        try {
            file = host.files().createTempFile(null, "php");
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return Boolean.FALSE;
        }
        try {
            Set<OpenOption> options = new HashSet<>(EnumSet.of(StandardOpenOption.READ, StandardOpenOption.WRITE,
                    StandardOpenOption.DELETE_ON_CLOSE));
            return resource(host, new PhpStreams.Plain(file, file.open(options), false, "r+b",
                    file.path()));
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            // php_open_temporary_fd_ex made the file: a stream that can't be opened on it doesn't leave it behind
            try {
                file.delete();
            } catch (IOException | RuntimeException ignored) {
                // nothing more to do
            }
            return Boolean.FALSE;
        }
    }

    /** stream_get_contents(stream, length = null, offset = -1). */
    public static Object getContents(PhpHost host, Object value, Long length, long offset) {
        PhpStream stream = stream(host, value, "stream_get_contents");
        long max = length == null ? -1 : length;
        if (max < -1) {
            throw host.error("ValueError", "stream_get_contents(): Argument #2 ($length) must be greater than or "
                    + "equal to -1");
        }
        if (offset >= 0) {
            long position = stream.position();
            int result = 0;
            if (position >= 0 && offset > position) {
                result = seek(host, "stream_get_contents", stream, offset - position, PhpStream.SEEK_CUR);
            } else if (offset < position) {
                result = seek(host, "stream_get_contents", stream, offset, PhpStream.SEEK_SET);
            }
            if (result != 0) {
                host.warning("stream_get_contents(): Failed to seek to position " + offset + " in the stream");
                return Boolean.FALSE;
            }
        }
        byte[] contents = stream.readAll(max);
        reported(host, "stream_get_contents", stream);
        return host.string(contents);
    }

    /** stream_get_meta_data(); a stream without a wrapper (a socket) has no wrapper_type, a directory no uri. */
    public static Object metaData(PhpHost host, Object value) {
        PhpStream stream = stream(host, value, "stream_get_meta_data");
        Object meta = host.newHash(10);
        if (!stream.populateMeta(host, meta)) {
            host.put(meta, ascii(host, "timed_out"), Boolean.FALSE);
            host.put(meta, ascii(host, "blocked"), Boolean.TRUE);
            host.put(meta, ascii(host, "eof"), stream.atEof());
        }
        if (stream.wrapperType() != null) {
            host.putOwned(meta, ascii(host, "wrapper_type"), ascii(host, stream.wrapperType()));
        }
        host.putOwned(meta, ascii(host, "stream_type"), ascii(host, stream.streamType()));
        host.putOwned(meta, ascii(host, "mode"), ascii(host, stream.mode));
        host.put(meta, ascii(host, "unread_bytes"), (long) stream.unreadBytes());
        host.put(meta, ascii(host, "seekable"), stream.seekable());
        if (stream.uri != null) {
            host.putOwned(meta, ascii(host, "uri"), host.string(stream.uri.getBytes(StandardCharsets.UTF_8)));
        }
        return meta;
    }

    /** stream_set_blocking(stream, enable). */
    public static boolean setBlocking(PhpHost host, Object value, boolean enable) {
        return stream(host, value, "stream_set_blocking").setBlocking(enable) != -1;
    }

    /** stream_set_timeout(stream, seconds, microseconds): microseconds given (count 3) carry into the seconds. */
    public static boolean setTimeout(PhpHost host, Object value, long seconds, Long microseconds) {
        PhpStream stream = stream(host, value, "stream_set_timeout");
        long sec = seconds;
        long usec = 0;
        if (microseconds != null) {
            usec = microseconds % 1000000;
            sec += microseconds / 1000000;
        }
        return stream.setReadTimeout(sec, usec);
    }

    /** stream_is_local(stream_or_url): a stream's wrapper, or the URL's, is not a URL wrapper. */
    public static boolean isLocal(PhpHost host, Object value) {
        Object given = host.deref(value);
        if (given instanceof PhpResource resource) {
            if (!(resource.getHandle() instanceof PhpStream stream)) {
                throw host.error("TypeError", "stream_is_local(): supplied resource is not a valid stream resource");
            }
            return stream.wrapperType() != null;
        }
        String protocol = protocol(new String(host.toBytes(given), StandardCharsets.UTF_8));
        if (protocol == null || protocol.equals("php") || protocol.equals("file")) {
            return true;
        }
        if (!FOREIGN.contains(protocol)) {
            host.unmodeled("stream_is_local() of an unknown wrapper");
        }
        return !(protocol.equals("http") || protocol.equals("https") || protocol.equals("ftp")
                || protocol.equals("ftps") || protocol.equals("data"));
    }

    /** stream_get_wrappers(): the wrappers the core opens. */
    public static Object wrappers(PhpHost host) {
        host.unmodeled("stream_get_wrappers() (the php and file wrappers only)");
        Object list = host.newArray(2);
        host.appendOwned(list, ascii(host, "php"));
        host.appendOwned(list, ascii(host, "file"));
        return list;
    }

    // ------------------------------------------------------------------ whole files

    /**
     * file_get_contents(filename, use_include_path, context, offset, length): the stream from offset (from the end
     * when negative) up to length bytes (all when null); false if it can't be opened or seeked.
     */
    public static Object getContents(PhpHost host, byte[] filename, boolean useIncludePath, Object context,
                                     long offset, Long length) {
        String name = FileCore.path(host, filename, "file_get_contents", 1, "filename");
        if (length != null && length < 0) {
            throw host.error("ValueError", "file_get_contents(): Argument #5 ($length) must be greater than or "
                    + "equal to 0");
        }
        StreamContextCore.fromArgument(host, context, "file_get_contents", 3, "context", false);
        if (useIncludePath) {
            host.unmodeled("file_get_contents() through the include path");
        }
        PhpStream stream = open(host, "file_get_contents", name, "rb");
        if (stream == null) {
            return Boolean.FALSE;
        }
        try {
            if (offset != 0
                    && seek(host, "file_get_contents", stream, offset, offset > 0 ? PhpStream.SEEK_SET
                            : PhpStream.SEEK_END) < 0) {
                host.warning("file_get_contents(): Failed to seek to position " + offset + " in the stream");
                return Boolean.FALSE;
            }
            byte[] contents = stream.readAll(length == null ? -1 : length);
            reported(host, "file_get_contents", stream);
            return host.string(contents);
        } finally {
            close(host, stream);
        }
    }

    /** readfile(filename, use_include_path, context): the file to the output; its length, or false. */
    public static Object readfile(PhpHost host, byte[] filename, boolean useIncludePath, Object context) {
        String name = FileCore.path(host, filename, "readfile", 1, "filename");
        StreamContextCore.fromArgument(host, context, "readfile", 3, "context", false);
        if (useIncludePath) {
            host.unmodeled("readfile() through the include path");
        }
        PhpStream stream = open(host, "readfile", name, "rb");
        if (stream == null) {
            return Boolean.FALSE;
        }
        byte[] bytes;
        try {
            bytes = stream.readAll(-1);
            reported(host, "readfile", stream);
        } finally {
            close(host, stream);
        }
        if (bytes.length > 0) {
            host.writeOutput(bytes);
        }
        return (long) bytes.length;
    }

    /**
     * file_put_contents(filename, data, flags, context): opens with "wb" ("ab" with FILE_APPEND = 8) through the
     * stream layer, so php:// targets work too; data may be a string, an array of strings or a stream resource.
     * LOCK_EX (2) takes an exclusive lock before writing, so it opens with "cb" and truncates once locked; only
     * plain files can be locked. False if the file can't be opened, locked or written.
     */
    public static Object putContents(PhpHost host, byte[] filename, Object data, long flags, Object context) {
        String name = FileCore.path(host, filename, "file_put_contents", 1, "filename");
        PhpStream source = null;
        Object given = host.deref(data);
        if (given instanceof PhpResource resource) {
            if (!(resource.getHandle() instanceof PhpStream stream)) {
                throw host.error("TypeError", "file_put_contents(): supplied resource is not a valid stream "
                        + "resource");
            }
            source = stream;
        }
        StreamContextCore.fromArgument(host, context, "file_put_contents", 4, "context", (flags & 16) != 0);
        boolean append = (flags & 8) != 0;
        boolean lock = (flags & 2) != 0;
        if ((flags & 1) != 0) {
            host.unmodeled("file_put_contents() through the include path");
        }
        if (lock && !append) {
            String protocol = protocol(name);
            if (protocol != null && !protocol.equals("file")) {
                host.warning("file_put_contents(): Exclusive locks may only be set for regular files");
                return Boolean.FALSE;
            }
        }
        PhpStream stream = open(host, "file_put_contents", name, append ? "ab" : lock ? "cb" : "wb");
        if (stream == null) {
            return Boolean.FALSE;
        }
        try {
            if (lock) {
                if (!(stream instanceof PhpStreams.Plain file)
                        || host.files().locks().lock(host, file, true, false) != FileLocks.LOCKED) {
                    close(host, stream);
                    host.warning("file_put_contents(): Exclusive locks are not supported for this stream");
                    return Boolean.FALSE;
                }
                if (!append) {
                    file.truncate(0);
                }
            }
            if (source != null) {
                byte[] bytes = source.readAll(-1);
                reported(host, "file_put_contents", source);
                boolean failed = bytes.length > 0 && stream.write(bytes) != bytes.length;
                reported(host, "file_put_contents", stream);
                return failed ? (Object) Boolean.FALSE : (Object) (long) bytes.length;
            }
            if (host.isArray(given)) {
                long total = 0;
                Throwable[] pending = new Throwable[1];
                try {
                    for (int p = host.first(given); p >= 0; p = host.next(given, p)) {
                        byte[] bytes = CsvCore.element(host, host.valueAt(given, p), pending);
                        if (bytes.length > 0) {
                            try {
                                // a __toString may have closed the stream (php-src then writes freed memory)
                                boolean failed = stream.isClosed() || stream.write(bytes) != bytes.length;
                                reported(host, "file_put_contents", stream);
                                if (failed) {
                                    host.warning("file_put_contents(): Failed to write " + bytes.length
                                            + " bytes to " + name);
                                    total = -1;
                                    break;
                                }
                            } catch (RuntimeException | Error e) {
                                throw CsvCore.settle(host, e, pending);
                            }
                            total += bytes.length;
                        }
                    }
                    PhpHost.propagate(pending[0]);
                    return total < 0 ? (Object) Boolean.FALSE : (Object) total;
                } finally {
                    CsvCore.done(host, pending);
                }
            }
            if (host.isObject(given) && !host.hasToString(given)) {
                return Boolean.FALSE; // zend_std_cast_object_tostring fails quietly
            }
            byte[] bytes = host.toBytes(given);
            int count = bytes.length == 0 ? 0 : stream.write(bytes);
            reported(host, "file_put_contents", stream);
            return written(host, count, bytes.length);
        } finally {
            close(host, stream);
        }
    }

    /** A string's write: its length, or false (with php-src's warning when only part of it was written). */
    private static Object written(PhpHost host, int written, int length) {
        if (written == -1) {
            return Boolean.FALSE;
        }
        if (written != length) {
            host.warning("file_put_contents(): Only " + written + " of " + length + " bytes written, possibly out "
                    + "of free disk space");
            return Boolean.FALSE;
        }
        return (long) length;
    }

    /**
     * file(filename, flags, context): the lines with their \n. FILE_IGNORE_NEW_LINES (2) drops the \n and a \r
     * before it (not on a last line without \n); with it, FILE_SKIP_EMPTY_LINES (4) leaves out the empty lines.
     */
    public static Object file(PhpHost host, byte[] filename, long flags, Object context) {
        String name = FileCore.path(host, filename, "file", 1, "filename");
        if (flags < 0 || flags > (1 | 2 | 4 | 16)) {
            throw host.error("ValueError", "file(): Argument #2 ($flags) must be a valid flag value");
        }
        StreamContextCore.fromArgument(host, context, "file", 3, "context", (flags & 16) != 0);
        if ((flags & 1) != 0) {
            host.unmodeled("file() through the include path");
        }
        PhpStream stream = open(host, "file", name, "rb");
        if (stream == null) {
            return Boolean.FALSE;
        }
        byte[] bytes;
        try {
            bytes = stream.readAll(-1);
            reported(host, "file", stream);
        } finally {
            close(host, stream);
        }
        boolean ignoreNewLines = (flags & 2) != 0;
        boolean skipEmpty = (flags & 4) != 0;
        Object lines = host.newArray(0);
        int start = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] != '\n') {
                continue;
            }
            if (!ignoreNewLines) {
                host.appendOwned(lines, host.string(bytes, start, i + 1 - start));
            } else {
                int end = i > 0 && bytes[i - 1] == '\r' ? i - 1 : i;
                if (!skipEmpty || end > start) {
                    host.appendOwned(lines, host.string(bytes, start, Math.max(start, end) - start));
                }
            }
            start = i + 1;
        }
        if (start < bytes.length) {
            host.appendOwned(lines, host.string(bytes, start, bytes.length - start));
        }
        return lines;
    }

    // ------------------------------------------------------------------ CSV

    /** fgetcsv(stream, length, separator, enclosure, escape): the line's fields, [null] for a blank line. */
    public static Object fgetcsv(PhpHost host, Object value, Long length, byte delimiter, byte enclosure,
                                 int escape) {
        PhpStream stream = stream(host, value, "fgetcsv");
        long len = length == null || length == 0 ? -1 : length;
        if (length != null && (length < 0 || length == Long.MAX_VALUE)) {
            throw host.error("ValueError", "fgetcsv(): Argument #2 ($length) must be between 0 and "
                    + (Long.MAX_VALUE - 1));
        }
        byte[] line = stream.readLine(len < 0 ? -1 : (int) Math.min(len, Integer.MAX_VALUE - 8));
        reported(host, "fgetcsv", stream);
        if (line == null) {
            return Boolean.FALSE;
        }
        Object values = CsvCore.parse(host, stream, line, delimiter, enclosure, escape, host.multibyteCtype());
        reported(host, "fgetcsv", stream);
        if (values == null) {
            values = host.newArray(1);
            host.append(values, host.nil());
        }
        return values;
    }

    /** fputcsv(stream, fields, separator, enclosure, escape, eol): the length written, or false. */
    public static Object fputcsv(PhpHost host, Object value, Object fields, byte delimiter, byte enclosure,
                                 int escape, byte[] eol) {
        PhpStream stream = stream(host, value, "fputcsv");
        Throwable[] pending = new Throwable[1];
        try {
            byte[] line = CsvCore.format(host, fields, delimiter, enclosure, escape, eol, pending);
            int written;
            try {
                // a __toString may have closed the stream: php-src writes freed memory there, this writes nothing
                written = stream.isClosed() ? -1 : stream.write(line);
                reported(host, "fputcsv", stream);
            } catch (RuntimeException | Error e) {
                throw CsvCore.settle(host, e, pending);
            }
            PhpHost.propagate(pending[0]);
            return written < 0 ? (Object) Boolean.FALSE : (Object) (long) written;
        } finally {
            CsvCore.done(host, pending);
        }
    }

    static Object ascii(PhpHost host, String text) {
        return host.string(text.getBytes(StandardCharsets.UTF_8));
    }
}
