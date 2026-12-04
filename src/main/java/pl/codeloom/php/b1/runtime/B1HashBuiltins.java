package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.HashCore;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * ext/hash's streaming API on B1 ({@code hash_init} through {@code hash_hkdf}). One-shot {@code hash},
 * {@code hash_hmac} and {@code hash_equals} stay in {@link B1StringBuiltins}; both call {@link HashCore}.
 * {@code HashContext} is final, its constructor is private, and the object's internal state is a
 * {@link HashCore.Context} freed with the object.
 */
final class B1HashBuiltins extends B1Module {
    private static final int INIT = 1, UPDATE = 2, UPDATE_STREAM = 3, UPDATE_FILE = 4, FINAL = 5, COPY = 6,
            FILE = 7, HMAC_FILE = 8, PBKDF2 = 9, HKDF = 10, ALGOS = 11, HMAC_ALGOS = 12;
    private static final byte[] EMPTY = {};

    static void register(B1BuiltinRegistry.Builder b) {
        B1HashBuiltins m = new B1HashBuiltins();
        b.add("hash_init", m, INIT);
        b.add("hash_update", m, UPDATE);
        b.add("hash_update_stream", m, UPDATE_STREAM);
        b.add("hash_update_file", m, UPDATE_FILE);
        b.add("hash_final", m, FINAL);
        b.add("hash_copy", m, COPY);
        b.add("hash_file", m, FILE);
        b.add("hash_hmac_file", m, HMAC_FILE);
        b.add("hash_pbkdf2", m, PBKDF2);
        b.add("hash_hkdf", m, HKDF);
        b.add("hash_algos", m, ALGOS);
        b.add("hash_hmac_algos", m, HMAC_ALGOS);
        b.addClass("HashContext", B1HashBuiltins::hashContext);
    }

    private static B1RequestContext.ClassDef hashContext() {
        B1Callable construct = new HashMethod(HashMethod.CONSTRUCT);
        construct.visibility = 4;
        construct.access = 4;
        return new B1RequestContext.ClassDef("HashContext", java.util.List.of(), Map.of(
                "__construct", construct,
                "__serialize", new HashMethod(HashMethod.SERIALIZE),
                "__unserialize", new HashMethod(HashMethod.UNSERIALIZE),
                "__debuginfo", new HashMethod(HashMethod.DEBUG)));
    }

    @Override
    protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (fn.id == ALGOS || fn.id == HMAC_ALGOS) {
            return names(ctx, fn.id == HMAC_ALGOS);
        }
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = dispatch(ctx, fn, args);
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = release(ctx, held, pending);
        if (pending != null) {
            throw abandon(ctx, result, pending);
        }
        return result;
    }

    private static Object dispatch(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case INIT: {
                String algo = textOf(str(ctx, fn, args[0], 0));
                long flags = lng(ctx, fn, args, 1, 0);
                byte[] key = str(ctx, fn, args, 2, EMPTY);
                Object options = has(args, 3) ? arr(ctx, fn, args[3], 3) : null;
                return host.newInternalObject("HashContext", HashCore.init(host, algo, flags, key, options));
            }
            case UPDATE: {
                HashCore.Context context = HashCore.context(host, args[0], fn.name);
                byte[] data = str(ctx, fn, args[1], 1);
                HashCore.requireOpen(host, fn.name, context);
                context.update(data);
                return Boolean.TRUE;
            }
            case UPDATE_STREAM: {
                HashCore.Context context = HashCore.context(host, args[0], fn.name);
                long length = lng(ctx, fn, args, 2, -1);
                return (long) HashCore.updateStream(host, context, args[1], length);
            }
            case UPDATE_FILE: {
                HashCore.Context context = HashCore.context(host, args[0], fn.name);
                byte[] filename = str(ctx, fn, args[1], 1);
                if (has(args, 2)) {
                    HashCore.acceptContext(host, args[2]);
                }
                HashCore.requireOpen(host, fn.name, context);
                return HashCore.updateFile(host, context, filename);
            }
            case FINAL: {
                HashCore.Context context = HashCore.context(host, args[0], fn.name);
                boolean binary = bool(ctx, fn, args, 1, false);
                HashCore.requireOpen(host, fn.name, context);
                return text(context.finish(binary));
            }
            case COPY: {
                HashCore.Context context = HashCore.context(host, args[0], fn.name);
                HashCore.requireOpen(host, fn.name, context);
                return host.newInternalObject("HashContext", context.copy());
            }
            case FILE: {
                String algo = textOf(str(ctx, fn, args[0], 0));
                byte[] filename = str(ctx, fn, args[1], 1);
                boolean binary = bool(ctx, fn, args, 2, false);
                Object options = has(args, 3) ? arr(ctx, fn, args[3], 3) : null;
                byte[] hashed = HashCore.hashFile(host, algo, filename, binary, options);
                return hashed == null ? Boolean.FALSE : text(hashed);
            }
            case HMAC_FILE: {
                String algo = textOf(str(ctx, fn, args[0], 0));
                byte[] filename = str(ctx, fn, args[1], 1);
                byte[] key = str(ctx, fn, args[2], 2);
                boolean binary = bool(ctx, fn, args, 3, false);
                byte[] hashed = HashCore.hmacFile(host, algo, filename, key, binary);
                return hashed == null ? Boolean.FALSE : text(hashed);
            }
            case PBKDF2: {
                String algo = textOf(str(ctx, fn, args[0], 0));
                byte[] password = str(ctx, fn, args[1], 1);
                byte[] salt = str(ctx, fn, args[2], 2);
                long iterations = lng(ctx, fn, args[3], 3);
                long length = lng(ctx, fn, args, 4, 0);
                boolean binary = bool(ctx, fn, args, 5, false);
                if (has(args, 6)) {
                    arr(ctx, fn, args[6], 6);
                }
                return text(HashCore.pbkdf2(host, algo, password, salt, iterations, length, binary));
            }
            case HKDF: {
                String algo = textOf(str(ctx, fn, args[0], 0));
                byte[] key = str(ctx, fn, args[1], 1);
                long length = lng(ctx, fn, args, 2, 0);
                byte[] info = str(ctx, fn, args, 3, EMPTY);
                byte[] salt = str(ctx, fn, args, 4, EMPTY);
                return text(HashCore.hkdf(host, algo, key, length, info, salt));
            }
            default:
                throw new IllegalStateException(fn.name);
        }
    }

    private static B1Array names(B1RequestContext ctx, boolean hmac) {
        String[] algos = HashCore.names(hmac);
        B1Array list = new B1Array(algos.length);
        for (String name : algos) {
            list.append(ctx, B1Bytes.ofUtf8(name));
        }
        return list;
    }

    private static String textOf(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    /** {@code HashContext}'s methods. {@code new} never reaches the constructor: it is private. */
    private static final class HashMethod extends B1Callable {
        static final int CONSTRUCT = 0, SERIALIZE = 1, UNSERIALIZE = 2, DEBUG = 3;
        private final int kind;

        HashMethod(int kind) {
            super(new boolean[kind == UNSERIALIZE ? 1 : 0], kind == UNSERIALIZE ? new String[] {"data"} : new String[0]);
            this.kind = kind;
            String name = switch (kind) {
                case CONSTRUCT -> "__construct";
                case SERIALIZE -> "__serialize";
                case UNSERIALIZE -> "__unserialize";
                default -> "__debugInfo";
            };
            display = "HashContext::" + name;
        }

        @Override
        public Object invoke0(B1RequestContext ctx, B1Object self) {
            return call(ctx, self, 0, null);
        }

        @Override
        public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return call(ctx, self, 1, a);
        }

        @Override
        public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return call(ctx, self, 2, a);
        }

        @Override
        public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            return call(ctx, self, args.length, args.length > 0 ? args[0] : null);
        }

        private Object call(B1RequestContext ctx, B1Object self, int count, Object arg) {
            int expected = kind == UNSERIALIZE ? 1 : 0;
            if (count != expected) {
                throw ctx.error("ArgumentCountError", display + "() expects exactly " + expected + " argument"
                        + (expected == 1 ? "" : "s") + ", " + count + " given");
            }
            if (kind == CONSTRUCT) {
                throw ctx.error("Error", "Cannot directly construct HashContext, use hash_init() instead");
            }
            HashCore.Context state = self instanceof B1InternalObject internal
                    && internal.internal() instanceof HashCore.Context context ? context : null;
            if (state == null) {
                throw ctx.error("Error", "HashContext is already closed");
            }
            return switch (kind) {
                case SERIALIZE -> serialize(ctx, state);
                case UNSERIALIZE -> unserialize(ctx, state, arg);
                default -> debug(ctx, state);
            };
        }

        private static Object serialize(B1RequestContext ctx, HashCore.Context state) {
            if (state.hmac()) {
                throw ctx.error("Exception", "HashContext with HASH_HMAC option cannot be serialized");
            }
            if (state.finalized() || state.xxh3()) {
                throw ctx.error("Exception", "HashContext for algorithm \"" + state.algoName()
                        + "\" cannot be serialized");
            }
            B1Array data = new B1Array(3);
            data.append(ctx, B1Bytes.ofUtf8(state.algoName()));
            data.append(ctx, B1Bytes.wrap(state.pending()));
            data.append(ctx, state.seed());
            return data;
        }

        private static Object unserialize(B1RequestContext ctx, HashCore.Context state, Object arg) {
            if (!state.isBlank()) {
                throw ctx.error("Exception", "HashContext::__unserialize called on initialized object");
            }
            if (!(arg instanceof B1Array data)) {
                throw CoreArgs.typeError(host(ctx), "HashContext::__unserialize", 1, "data", "array", arg);
            }
            if (data.size() != 3) {
                throw ctx.error("Exception", "Incomplete or ill-formed serialization data");
            }
            Object name = data.valueAt(0);
            Object raw = data.valueAt(1);
            Object seed = data.valueAt(2);
            if (!(name instanceof B1Bytes || name instanceof String) || !(raw instanceof B1Bytes || raw instanceof String)
                    || !(seed instanceof Long)) {
                throw ctx.error("Exception", "Incomplete or ill-formed serialization data");
            }
            if (!state.restore(textOf(B1Bytes.bytes(name)), B1Bytes.bytes(raw), (Long) seed)) {
                throw ctx.error("Exception", "Incomplete or ill-formed serialization data");
            }
            return null;
        }

        private static Object debug(B1RequestContext ctx, HashCore.Context state) {
            B1Array info = new B1Array(1);
            info.put(ctx, B1Bytes.ofUtf8("algo"), B1Bytes.ofUtf8(state.algoName()));
            return info;
        }
    }
}
