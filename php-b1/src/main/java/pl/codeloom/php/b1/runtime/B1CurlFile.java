package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.CurlCore;

import java.util.List;
import java.util.Map;

/**
 * curl_file.c on B1: the CURLFile and CURLStringFile classes (their typed public properties and methods) and
 * curl_file_create; the properties are set by the shared core ({@link CurlCore#fileProperties},
 * {@link CurlCore#stringFileProperties}), as on Truffle PHP. A CURLFile in CURLOPT_POSTFIELDS needs its file opened as
 * a PHP stream, which B1 declines; a CURLStringFile's part is its data.
 */
final class B1CurlFile {
    private B1CurlFile() {
    }

    private static final int CONSTRUCT = 0, GET_FILENAME = 1, GET_MIME_TYPE = 2, GET_POST_FILENAME = 3,
            SET_MIME_TYPE = 4, SET_POST_FILENAME = 5, STRING_CONSTRUCT = 6;

    /** CURLFile: public string $name = "", $mime = "", $postname = "". */
    static B1RequestContext.ClassDef curlFile() {
        B1RequestContext.Property empty = new B1RequestContext.Property("string", false, true, B1Bytes.ofUtf8(""));
        Map<String, B1Callable> methods = Map.of(
                "__construct", new Method("CURLFile::__construct", CONSTRUCT, 1, "filename", "mime_type",
                        "posted_filename"),
                "getfilename", new Method("CURLFile::getFilename", GET_FILENAME, 0),
                "getmimetype", new Method("CURLFile::getMimeType", GET_MIME_TYPE, 0),
                "getpostfilename", new Method("CURLFile::getPostFilename", GET_POST_FILENAME, 0),
                "setmimetype", new Method("CURLFile::setMimeType", SET_MIME_TYPE, 1, "mime_type"),
                "setpostfilename", new Method("CURLFile::setPostFilename", SET_POST_FILENAME, 1, "posted_filename"));
        return new B1RequestContext.ClassDef("CURLFile", List.of("name", "mime", "postname"), methods, Map.of(),
                Map.of("name", empty, "mime", empty, "postname", empty), null);
    }

    /** CURLStringFile: public string $data, $postname, $mime (set by its constructor). */
    static B1RequestContext.ClassDef curlStringFile() {
        B1RequestContext.Property unset = new B1RequestContext.Property("string", false, false, null);
        Map<String, B1Callable> methods = Map.of("__construct", new Method("CURLStringFile::__construct",
                STRING_CONSTRUCT, 2, "data", "postname", "mime"));
        return new B1RequestContext.ClassDef("CURLStringFile", List.of("data", "postname", "mime"), methods, Map.of(),
                Map.of("data", unset, "postname", unset, "mime", unset), null);
    }

    /** curl_file_create: a CURLFile (owned) from the arguments held for the call. */
    static Object create(B1RequestContext ctx, B1Builtin fn, Object[] held) {
        B1CoreHost host = ctx.builtins().host;
        Object file = host.newObject("CURLFile");
        try {
            byte[] filename = path(ctx, fn.name, held[0]);
            byte[] mime = B1CurlBuiltins.nullableString(ctx, fn, held, 1);
            byte[] postname = B1CurlBuiltins.nullableString(ctx, fn, held, 2);
            CurlCore.fileProperties(host, file, filename, mime, postname);
            return file;
        } catch (Throwable ex) {
            throw B1Module.abandon(ctx, file, ex);
        }
    }

    /** Z_PARAM_PATH_STR: a string without NUL bytes. */
    private static byte[] path(B1RequestContext ctx, String function, Object value) {
        byte[] path = CoreArgs.string(ctx.builtins().host, value, function, 1, "filename");
        for (byte b : path) {
            if (b == 0) throw ctx.error("ValueError", function + "(): Argument #1 ($filename) must not contain any null bytes");
        }
        return path;
    }

    /** A method of the two classes: php-src's arity check, then the body with up to three arguments. */
    private static final class Method extends B1Callable {
        private final int kind;
        private final int min;

        Method(String display, int kind, int min, String... params) {
            super(new boolean[params.length], params);
            this.display = display;
            this.kind = kind;
            this.min = min;
            this.requiredParams = min;
        }

        @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
            return run(ctx, self, 0, OMITTED, OMITTED, OMITTED);
        }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return run(ctx, self, 1, a, OMITTED, OMITTED);
        }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return run(ctx, self, 2, a, b, OMITTED);
        }
        @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
            return run(ctx, self, 3, a, b, c);
        }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            if (args.length > 3) throw arityError(ctx, args.length);
            return run(ctx, self, args.length, args.length > 0 ? args[0] : OMITTED, args.length > 1 ? args[1] : OMITTED,
                    args.length > 2 ? args[2] : OMITTED);
        }

        /** zend_wrong_parameters_count_error. */
        private B1Thrown arityError(B1RequestContext ctx, int count) {
            int max = arity();
            int expected = count < min ? min : max;
            String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
            return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                    + (expected == 1 ? "" : "s") + ", " + count + " given");
        }

        private Object run(B1RequestContext ctx, B1Object self, int count, Object a, Object b, Object c) {
            if (count < min || count > arity()) throw arityError(ctx, count);
            if (min > 0 && a == OMITTED || min > 1 && b == OMITTED) {
                int index = a == OMITTED ? 0 : 1;
                throw ctx.error("ArgumentCountError", display + "(): Argument #" + (index + 1) + " ($"
                        + paramName(index) + ") not passed");
            }
            switch (kind) {
                case GET_FILENAME: return B1Object.retain(self.read("name"));
                case GET_MIME_TYPE: return B1Object.retain(self.read("mime"));
                case GET_POST_FILENAME: return B1Object.retain(self.read("postname"));
                default: return set(ctx, self, a, b, c);
            }
        }

        /** The constructors and setters: their arguments held while ZPP converts them (a __toString may run). */
        private Object set(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
            Held held = new Held(a, b, c);
            Throwable pending = null;
            try {
                properties(ctx, self, held);
            } catch (Throwable ex) {
                pending = ex;
            }
            B1Thrown.propagate(held.release(ctx, pending));
            return null;
        }

        private void properties(B1RequestContext ctx, B1Object self, Held held) {
            B1CoreHost host = ctx.builtins().host;
            switch (kind) {
                case CONSTRUCT -> {
                    byte[] filename = path(ctx, display, held.a);
                    held.converted(ctx, 0);
                    byte[] mime = held.string(ctx, this, 1, "?string");
                    byte[] postname = held.string(ctx, this, 2, "?string");
                    CurlCore.fileProperties(host, self, filename, mime, postname);
                }
                case SET_MIME_TYPE -> update(host, self, "mime", held.string(ctx, this, 0, "string"));
                case SET_POST_FILENAME -> update(host, self, "postname", held.string(ctx, this, 0, "string"));
                default -> {
                    byte[] data = held.string(ctx, this, 0, "string");
                    byte[] postname = held.string(ctx, this, 1, "string");
                    CurlCore.stringFileProperties(host, self, data, postname, held.string(ctx, this, 2, "string"));
                }
            }
        }

        /** curlfile_set_property: zend_update_property_str. */
        private static void update(B1CoreHost host, B1Object self, String name, byte[] value) {
            host.setPropertyOwned(self, B1Bytes.ofUtf8(name), B1Bytes.wrap(value.clone()));
        }
    }

    /** A method's arguments, counted as php-src's frame counts them until ZPP converts them. */
    private static final class Held {
        private Object a;
        private Object b;
        private Object c;

        Held(Object a, Object b, Object c) {
            this.a = B1Object.retain(a);
            this.b = B1Object.retain(b);
            this.c = B1Object.retain(c);
        }

        private Object at(int index) {
            return index == 0 ? a : index == 1 ? b : c;
        }

        /**
         * Z_PARAM_STR (type "string") or Z_PARAM_STR_OR_NULL ("?string") of an argument: null when not passed (or
         * null for ?string); an object goes once converted, as zend_parse_arg_str_weak replaces it.
         */
        byte[] string(B1RequestContext ctx, B1Callable method, int index, String type) {
            Object value = at(index);
            if (value == B1Callable.OMITTED || value == null && type.startsWith("?")) return null;
            byte[] s = CoreArgs.string(ctx.builtins().host, value, method.display, index + 1, method.paramName(index),
                    type);
            converted(ctx, index);
            return s;
        }

        /** B1Module.converted: an object argument given up once ZPP made its string. */
        void converted(B1RequestContext ctx, int index) {
            Object value = at(index);
            if (value instanceof B1Bytes) return;
            if (index == 0) a = null;
            else if (index == 1) b = null;
            else c = null;
            B1Object.release(ctx, value);
        }

        Throwable release(B1RequestContext ctx, Throwable pending) {
            pending = B1Thrown.released(ctx, a, pending);
            pending = B1Thrown.released(ctx, b, pending);
            pending = B1Thrown.released(ctx, c, pending);
            a = b = c = null;
            return pending;
        }
    }
}
