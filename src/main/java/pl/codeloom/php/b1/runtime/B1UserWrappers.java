package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.PhpResource;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.core.StreamCore;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * main/streams/userspace.c on B1: stream_wrapper_register(), _unregister() and _restore(), and the one use of a
 * user wrapper B1 runs, include and require of a wrapper's URL (php_stream_open_for_zend_ex, then zend_stream_fixup
 * reading it all). Registrations are request state ({@link B1BuiltinState#userWrappers}). Any other stream function
 * on a user wrapper's URL stops B1 ({@link #decline}). Also stream_set_chunk_size().
 */
final class B1UserWrappers extends B1Module {
    private static final int STREAM_WRAPPER_REGISTER = 0, STREAM_REGISTER_WRAPPER = 1, STREAM_WRAPPER_UNREGISTER = 2,
            STREAM_WRAPPER_RESTORE = 3, STREAM_SET_CHUNK_SIZE = 4;
    /** The wrappers php-cli 8.5 (the official image) registers, in stream_get_wrappers()'s order. */
    private static final List<String> BUILTIN_ORDER = List.of("https", "ftps", "compress.zlib", "php", "file", "glob",
            "data", "http", "ftp", "phar");
    private static final Set<String> BUILTIN = Set.copyOf(BUILTIN_ORDER);
    /** STREAM_IS_URL: a URL wrapper, which include opens only with allow_url_include. */
    private static final long STREAM_IS_URL = 1;
    /** include's options as a wrapper's stream_open() gets them: USE_PATH | STREAM_OPEN_FOR_INCLUDE |
     * STREAM_OPEN_FOR_ZEND_STREAM (REPORT_ERRORS is taken out before the opener runs). */
    private static final long INCLUDE_OPTIONS = 0x10081;
    /** php_stream's default chunk size (and the read buffer a user stream's reads fill). */
    static final long CHUNK_SIZE = 8192;
    /** PHP_STREAM_OPTION_READ_BUFFER, PHP_STREAM_BUFFER_NONE, and BUFSIZ: php_stream_open_for_zend_ex's request. */
    private static final long READ_BUFFER = 2, BUFFER_NONE = 0, BUFSIZ = 8192;

    static void register(B1BuiltinRegistry.Builder b) {
        B1UserWrappers m = new B1UserWrappers();
        b.add("stream_wrapper_register", m, STREAM_WRAPPER_REGISTER);
        b.add("stream_register_wrapper", m, STREAM_REGISTER_WRAPPER);
        b.add("stream_wrapper_unregister", m, STREAM_WRAPPER_UNREGISTER);
        b.add("stream_wrapper_restore", m, STREAM_WRAPPER_RESTORE);
        b.add("stream_set_chunk_size", m, STREAM_SET_CHUNK_SIZE);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1BuiltinState state = state(ctx);
        switch (fn.id) {
            case STREAM_WRAPPER_REGISTER, STREAM_REGISTER_WRAPPER: {
                String protocol = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                String className = B1Bytes.of(str(ctx, fn, args[1], 1)).toString();
                // Z_PARAM_CLASS: the class autoloads
                B1RequestContext.ClassDef cls = ctx.classRuntime.lookup(className, true);
                if (cls == null) throw ctx.error("TypeError", fn.name + "(): Argument #2 ($class) must be a valid class "
                        + "name, " + className + " given");
                long flags = lng(ctx, fn, args, 2, 0);
                if (!validScheme(protocol)) {
                    ctx.diagnostic("Warning", fn.name + "(): Invalid protocol scheme specified. Unable to register "
                            + "wrapper class " + cls.name() + " to " + protocol + "://");
                    return Boolean.FALSE;
                }
                if (BUILTIN.contains(protocol) || state.userWrappers.containsKey(protocol)) {
                    ctx.diagnostic("Warning", fn.name + "(): Protocol " + protocol + ":// is already defined.");
                    return Boolean.FALSE;
                }
                state.userWrappers.put(protocol, new B1BuiltinState.UserWrapper(cls.name(), flags));
                return Boolean.TRUE;
            }
            case STREAM_WRAPPER_UNREGISTER: {
                String protocol = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                if (BUILTIN.contains(protocol))
                    throw ctx.unsupported(fn.name + "() of PHP's own " + protocol + ":// wrapper");
                if (state.userWrappers.remove(protocol) == null) {
                    ctx.diagnostic("Warning", fn.name + "(): Unable to unregister protocol " + protocol + "://");
                    return Boolean.FALSE;
                }
                return Boolean.TRUE;
            }
            case STREAM_WRAPPER_RESTORE: {
                String protocol = B1Bytes.of(str(ctx, fn, args[0], 0)).toString();
                if (!BUILTIN.contains(protocol)) {
                    ctx.diagnostic("Warning", fn.name + "(): " + protocol + ":// never existed, nothing to restore");
                    return Boolean.FALSE;
                }
                // a built-in wrapper can't be replaced on B1 (unregistering one stops), so it never changed
                ctx.diagnostic("Notice", fn.name + "(): " + protocol + ":// was never changed, nothing to restore");
                return Boolean.TRUE;
            }
            case STREAM_SET_CHUNK_SIZE: {
                if (!(args[0] instanceof PhpResource)) throw typeError(ctx, fn, 0, "resource", args[0]);
                long size = lng(ctx, fn, args[1], 1);
                if (size <= 0) throw ctx.error("ValueError", fn.name + "(): Argument #2 ($size) must be greater than 0");
                if (size > Integer.MAX_VALUE) throw ctx.error("ValueError", fn.name + "(): Argument #2 ($size) is too large");
                PhpStream stream = StreamCore.stream(host(ctx), args[0], fn.name);
                Long previous = state.chunkSizes.put(stream, size);
                return previous == null ? CHUNK_SIZE : previous;
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /**
     * stream_get_wrappers(): the url_stream_wrappers_hash keys in insertion order, PHP's own wrappers first (B1
     * can't unregister those), then the request's user wrappers as registered (a re-registered one goes last).
     */
    static B1Array wrappers(B1RequestContext ctx) {
        java.util.Map<String, B1BuiltinState.UserWrapper> user = state(ctx).userWrappers;
        B1Array list = new B1Array(BUILTIN_ORDER.size() + user.size());
        for (String name : BUILTIN_ORDER) list.append(ctx, B1Bytes.ofUtf8(name));
        for (String name : user.keySet()) list.append(ctx, B1Bytes.ofUtf8(name));
        return list;
    }

    /** php_stream_wrapper_scheme_validate: letters, digits, '+', '-' and '.'. */
    private static boolean validScheme(String protocol) {
        for (int i = 0; i < protocol.length(); i++) {
            char c = protocol.charAt(i);
            if (!(c < 128 && Character.isLetterOrDigit(c)) && c != '+' && c != '-' && c != '.') return false;
        }
        return true;
    }

    /** php_stream_locate_url_wrapper's protocol: "scheme://" (2+ characters) or "data:", else null. */
    static String protocol(String path) {
        int n = 0;
        while (n < path.length()) {
            char c = path.charAt(n);
            if (c < 128 && Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '.') n++;
            else break;
        }
        if (n <= 1 || n >= path.length() || path.charAt(n) != ':') return null;
        if (path.startsWith("//", n + 1) || n == 4 && path.regionMatches(true, 0, "data:", 0, 5)) return path.substring(0, n);
        return null;
    }

    /** The user wrapper a URL names (exact name, then lower case, as the hash lookup goes), or null. */
    private static B1BuiltinState.UserWrapper find(B1RequestContext ctx, String protocol) {
        java.util.Map<String, B1BuiltinState.UserWrapper> wrappers = state(ctx).userWrappers;
        B1BuiltinState.UserWrapper wrapper = wrappers.get(protocol);
        return wrapper != null ? wrapper : wrappers.get(protocol.toLowerCase(Locale.ROOT));
    }

    /**
     * Stops a stream function given a user wrapper's URL as a path argument: B1 runs user wrappers for include and
     * require only. Returns the argument the function goes on with: a Stringable object's string (zpp's
     * Z_PARAM_PATH calls __toString() once, here, so the function must not call it again), else the argument itself.
     */
    static Object decline(B1RequestContext ctx, B1Builtin fn, Object path) {
        if (state(ctx).userWrappers.isEmpty()) return path;
        Object text = path;
        if (path instanceof B1Object obj && obj.definition().methods().containsKey("__tostring"))
            text = B1Bytes.wrap(ctx.stringBytes(obj));
        if (!(text instanceof B1Bytes || text instanceof String)) return path;
        String protocol = protocol(text.toString());
        if (protocol != null && find(ctx, protocol) != null)
            throw ctx.unsupported(fn.name + "() of a user stream wrapper's URL (B1 runs user wrappers for include only)");
        return text;
    }

    /** {@link #decline} over args[index]: the arguments to go on with (a copy when the path was converted). */
    static Object[] decline(B1RequestContext ctx, B1Builtin fn, Object[] args, int index) {
        Object path = decline(ctx, fn, args[index]);
        if (path == args[index]) return args;
        Object[] converted = args.clone();
        converted[index] = path;
        return converted;
    }

    /** include and require's function names by ZEND_INCLUDE_OR_EVAL kind. */
    static String includeName(int kind) {
        return switch (kind) { case 2 -> "include"; case 4 -> "include_once"; case 8 -> "require"; default -> "require_once"; };
    }

    /**
     * How include treats a URL. Null: not a URL, or one of PHP's own wrappers (the plain include goes on). For a
     * scheme no wrapper has, php_stream_locate_url_wrapper's warnings (twice, thrice for *_once: the path resolution
     * looks too), then the plain file open's failure. For a user wrapper, its stream opened ({@link Opened}).
     */
    static Object openForInclude(B1RequestContext ctx, String path, int kind) {
        String protocol = protocol(path);
        if (protocol == null || BUILTIN.contains(protocol.toLowerCase(Locale.ROOT))) return null;
        String fn = includeName(kind);
        B1BuiltinState.UserWrapper wrapper = find(ctx, protocol);
        if (wrapper == null) {
            String shown = protocol.substring(0, Math.min(protocol.length(), 31));
            int times = kind == 4 || kind == 16 ? 3 : 2;
            for (int i = 0; i < times; i++) ctx.diagnostic("Warning", fn + "(): Unable to find the wrapper \"" + shown
                    + "\" - did you forget to enable it when you configured PHP?");
            return ctx.includeFailed(path, kind);
        }
        if ((wrapper.flags() & STREAM_IS_URL) != 0) throw ctx.unsupported(fn + "() of a URL wrapper's stream");
        return Opened.open(ctx, fn, path, kind, wrapper);
    }

    /** A user wrapper's stream opened for include: its object, and the name the included file goes by. */
    static final class Opened {
        private final B1RequestContext ctx;
        private final String function;
        private final B1RequestContext.ClassDef cls;
        private B1Object object;
        final String name;

        private Opened(B1RequestContext ctx, String function, B1RequestContext.ClassDef cls, B1Object object, String name) {
            this.ctx = ctx;
            this.function = function;
            this.cls = cls;
            this.object = object;
            this.name = name;
        }

        /**
         * user_wrapper_opener: the object (its context property null, then its constructor without arguments),
         * stream_open($path, "rb", options, &$opened_path); a string left in $opened_path names the file. A failed
         * open frees the object, then include warns (require throws). php_stream_open_for_zend_ex then asks the
         * stream for no read buffer (the wrapper's answer changes nothing: a user stream reports no "not
         * implemented").
         */
        static Object open(B1RequestContext ctx, String function, String path, int kind, B1BuiltinState.UserWrapper wrapper) {
            B1RequestContext.ClassDef cls = ctx.classRuntime.lookup(wrapper.className(), true);
            if (cls == null) throw ctx.unsupported(function + "() of a wrapper whose class is gone");
            B1Object object = ctx.allocate(cls.lower(), cls.name());
            Opened opened = null;
            Object result = null;
            B1Ref openedPath = null;
            try {
                B1Object.release(ctx, ctx.writeNamedPropertyValue(object, B1Bytes.ofUtf8("context"), null));
                B1Callable constructor = cls.methods().get("__construct");
                if (constructor != null) B1Object.release(ctx, ctx.callChecked(constructor, object, null, new Object[0]));
                object.constructing = false;
                B1Callable streamOpen = method(ctx, cls, "stream_open", function);
                openedPath = new B1Ref().asReference(ctx);
                result = ctx.callChecked(streamOpen, object, null, new Object[] {B1Bytes.ofUtf8(path), B1Bytes.ofUtf8("rb"),
                        INCLUDE_OPTIONS, openedPath});
                if (!B1RequestContext.truth(result)) {
                    B1Object drop = object;
                    object = null;
                    B1Object.release(ctx, drop);
                    return ctx.includeFailed(path, kind, path, "\"" + cls.name() + "::stream_open\" call failed");
                }
                Object named = openedPath.get();
                String name = named instanceof B1Bytes || named instanceof String ? named.toString() : path;
                opened = new Opened(ctx, function, cls, object, name);
                object = null;
                B1Object.release(ctx, opened.wrapperCall("stream_set_option", READ_BUFFER, BUFFER_NONE, BUFSIZ));
                return opened;
            } catch (Throwable ex) {
                Throwable pending = ex;
                if (opened != null) pending = opened.closeAfter(pending);
                if (object != null) pending = B1Thrown.released(ctx, object, pending);
                B1Thrown.propagate(pending);
                throw ex;
            } finally {
                B1Object.release(ctx, result);
                if (openedPath != null) B1Object.release(ctx, openedPath);
            }
        }

        /** A wrapper method, which must be there and public (B1 runs no "is not implemented!" paths of stream_open). */
        private static B1Callable method(B1RequestContext ctx, B1RequestContext.ClassDef cls, String lower, String function) {
            B1Callable method = cls.methods().get(lower);
            if (method == null || method.visibility != 1 || cls.methods().containsKey("__call"))
                throw ctx.unsupported(function + "() of a user wrapper without a public " + lower + "() method");
            return method;
        }

        /**
         * call_method_if_exists: the method with the arguments, its result owned; null with a warning when the
         * class has no such method (or B1 stops when __call could take it).
         */
        private Object wrapperCall(String lower, Object... args) {
            B1Callable method = cls.methods().get(lower);
            if (method == null && cls.methods().containsKey("__call"))
                throw ctx.unsupported(function + "() of a user wrapper answering " + lower + "() through __call");
            if (method == null) {
                ctx.diagnostic("Warning", function + "(): " + cls.name() + "::" + lower + " is not implemented!");
                return null;
            }
            if (method.visibility != 1)
                throw ctx.unsupported(function + "() of a user wrapper with a non-public " + lower + "() method");
            Object result = ctx.callChecked(method, object, null, args);
            return result;
        }

        /**
         * zend_stream_fixup over the user stream. Its size first (php_zend_stream_fsizer: stream_stat()'s "size",
         * 0 without one); with a size the source is that many bytes, read until they are there; without, reads
         * go on (4 KB, then doubling) until one gets nothing. Each read is php_stream_read over the stream's read
         * buffer: what is buffered first, then at most one fill, stream_read(8192) and stream_eof() after it (a
         * fill doesn't look at eof). What a fill brings beyond the request stays buffered.
         */
        byte[] readAll() {
            long fileSize = 0;
            Object stat = wrapperCall("stream_stat");
            try {
                if (stat instanceof B1Array array) {
                    Object size = array.get(B1Bytes.ofUtf8("size"));
                    if (size instanceof B1Array || size instanceof B1Object || size instanceof B1Closure)
                        throw ctx.unsupported(function + "() of a user stream whose stat size isn't a scalar");
                    fileSize = size == null ? 0 : ctx.coreHost().toLong(size);
                }
            } finally { B1Object.release(ctx, stat); }
            if (fileSize < 0) throw ctx.unsupported(function + "() of a user stream with a negative stat size");
            Buffered stream = new Buffered();
            if (fileSize > 0) {
                while (stream.source.size() < fileSize) if (stream.read(fileSize - stream.source.size()) == 0) break;
            } else {
                long remain = 4096;
                while (true) {
                    long read = stream.read(remain);
                    if (read == 0) break;
                    remain -= read;
                    if (remain == 0) remain = stream.source.size();
                }
            }
            return stream.source.toByteArray();
        }

        /** The stream's read buffer (php_stream's readbuf) and what the include has read. */
        private final class Buffered {
            final ByteArrayOutputStream source = new ByteArrayOutputStream();
            private byte[] buffer = new byte[0];
            private int position;

            /** _php_stream_read of up to size bytes: the bytes read, 0 at the end. */
            long read(long size) {
                long done = take(size);
                if (done == size) return done;
                byte[] filled = fill();
                if (filled.length == 0) return done;
                buffer = filled;
                position = 0;
                return done + take(size - done);
            }

            private long take(long size) {
                int n = (int) Math.min(size, buffer.length - position);
                source.write(buffer, position, n);
                position += n;
                return n;
            }

            /** php_userstreamop_read: stream_read(chunk size) as a string (false stops B1), then stream_eof(). */
            private byte[] fill() {
                B1Callable read = method(ctx, cls, "stream_read", function);
                B1Callable eof = method(ctx, cls, "stream_eof", function);
                Object chunk = ctx.callChecked(read, object, null, new Object[] {CHUNK_SIZE});
                byte[] bytes;
                try {
                    if (Boolean.FALSE.equals(chunk))
                        throw ctx.unsupported(function + "() of a user stream whose stream_read() failed");
                    bytes = ctx.stringBytes(chunk);
                } finally { B1Object.release(ctx, chunk); }
                if (bytes.length > CHUNK_SIZE)
                    throw ctx.unsupported(function + "() of a user stream reading more than it was asked for");
                B1Object.release(ctx, ctx.callChecked(eof, object, null, new Object[0]));
                return bytes;
            }
        }

        /** php_stream_close: stream_close() if the class has it (no warning without), then the object goes. */
        void close() { B1Thrown.propagate(closeAfter(null)); }

        /**
         * php_stream_close after a failure: with an exception pending, zend_call_function runs no callback, so
         * stream_close() is skipped and only the object's release (its destructor) runs.
         */
        Throwable closeAfter(Throwable pending) {
            B1Object drop = object;
            if (drop == null) return pending;
            if (pending == null) {
                try {
                    B1Callable method = cls.methods().get("stream_close");
                    if (method != null && method.visibility == 1)
                        B1Object.release(ctx, ctx.callChecked(method, drop, null, new Object[0]));
                } catch (Throwable ex) { pending = ex; }
            }
            object = null;
            return B1Thrown.released(ctx, drop, pending);
        }
    }
}
