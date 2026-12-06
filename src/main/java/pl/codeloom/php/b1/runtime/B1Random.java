package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.RandomCore;

import java.util.List;
import java.util.Map;

/**
 * ext/random's object API on B1: final class Random\Randomizer over the default Random\Engine\Secure (the CSPRNG
 * random_int() and random_bytes() use), and Random\Engine\Secure itself. The interfaces Random\Engine and
 * Random\CryptoSafeEngine are B1Linkage's builtin interfaces. Other engines (Mt19937, PcgOneseq128XslRr64,
 * Xoshiro256StarStar, a user engine), the float and getBytesFromString methods and Randomizer::__unserialize() stop
 * B1. Both classes are uncloneable; Random\Engine\Secure is not serializable (B1CoreHost#serialFlags), so
 * serializing a Randomizer over it throws there too.
 */
final class B1Random {
    private B1Random() {
    }

    private static final String RANDOMIZER = "Random\\Randomizer", SECURE = "Random\\Engine\\Secure";
    private static final int CONSTRUCT = 0, NEXT_INT = 1, GET_INT = 2, GET_BYTES = 3, SHUFFLE_ARRAY = 4,
            SHUFFLE_BYTES = 5, PICK_ARRAY_KEYS = 6, GENERATE = 7, DECLINED = 8, SERIALIZE = 9;

    /** Whether a class (lower case) is one of these: php-src gives neither a clone_obj handler. */
    static boolean uncloneable(String lower) {
        return lower.equals("random\\randomizer") || lower.equals("random\\engine\\secure");
    }

    static void register(B1BuiltinRegistry.Builder b) {
        b.addClass(SECURE, B1Random::secure);
        b.addClass(RANDOMIZER, B1Random::randomizer);
    }

    /** final class Random\Engine\Secure implements Random\CryptoSafeEngine: generate(): string. */
    static B1RequestContext.ClassDef secure() {
        return new B1RequestContext.ClassDef(SECURE, List.of(), Map.of("generate", new Method(SECURE + "::generate",
                GENERATE, 0)), Map.of(), Map.of(), null, java.util.Set.of("random\\cryptosafeengine"), false);
    }

    /** final class Random\Randomizer: public readonly Random\Engine $engine, set by the constructor. */
    static B1RequestContext.ClassDef randomizer() {
        B1RequestContext.Property engine = new B1RequestContext.Property("Random\\Engine", false, false, null, null, 1, true);
        Map<String, B1Callable> methods = new java.util.HashMap<>(Map.of(
                "__construct", new Method(RANDOMIZER + "::__construct", CONSTRUCT, 0, "engine"),
                "nextint", new Method(RANDOMIZER + "::nextInt", NEXT_INT, 0),
                "getint", new Method(RANDOMIZER + "::getInt", GET_INT, 2, "min", "max"),
                "getbytes", new Method(RANDOMIZER + "::getBytes", GET_BYTES, 1, "length"),
                "shufflearray", new Method(RANDOMIZER + "::shuffleArray", SHUFFLE_ARRAY, 1, "array"),
                "shufflebytes", new Method(RANDOMIZER + "::shuffleBytes", SHUFFLE_BYTES, 1, "bytes"),
                "pickarraykeys", new Method(RANDOMIZER + "::pickArrayKeys", PICK_ARRAY_KEYS, 2, "array", "num")));
        methods.put("nextfloat", new Method(RANDOMIZER + "::nextFloat", DECLINED, 0));
        methods.put("getfloat", new Method(RANDOMIZER + "::getFloat", DECLINED, 2, "min", "max", "boundary"));
        methods.put("getbytesfromstring", new Method(RANDOMIZER + "::getBytesFromString", DECLINED, 2, "string", "length"));
        methods.put("__serialize", new Method(RANDOMIZER + "::__serialize", SERIALIZE, 0));
        methods.put("__unserialize", new Method(RANDOMIZER + "::__unserialize", DECLINED, 1, "data"));
        return new B1RequestContext.ClassDef(RANDOMIZER, List.of("engine"), methods, Map.of(), Map.of("engine", engine), null);
    }

    /** A method: php-src's arity check, then the body with up to two arguments (borrowed). */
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

        @Override public Object invoke0(B1RequestContext ctx, B1Object self) { return run(ctx, self, 0, OMITTED, OMITTED); }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { return run(ctx, self, 1, a, OMITTED); }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { return run(ctx, self, 2, a, b); }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            if (args.length > 2) return run(ctx, self, args.length, OMITTED, OMITTED);
            return run(ctx, self, args.length, args.length > 0 ? args[0] : OMITTED, args.length > 1 ? args[1] : OMITTED);
        }

        /** zend_wrong_parameters_count_error. */
        private B1Thrown arityError(B1RequestContext ctx, int count) {
            int max = arity();
            int expected = count < min ? min : max;
            String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
            return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                    + (expected == 1 ? "" : "s") + ", " + count + " given");
        }

        private Object run(B1RequestContext ctx, B1Object self, int count, Object a, Object b) {
            if (kind == DECLINED) throw ctx.unsupported(display + "()");
            if (count < min || count > arity()) throw arityError(ctx, count);
            B1CoreHost host = ctx.builtins().host;
            switch (kind) {
                case CONSTRUCT: return construct(ctx, self, a == OMITTED ? null : a);
                case GENERATE: return B1Bytes.wrap(RandomCore.randomBytes(host, 8));
                case SERIALIZE: return serializeState(ctx, self);
                default: break;
            }
            // every Randomizer method draws from its engine: B1 has the Secure one only
            Object engine = self.read("engine");
            if (!(engine instanceof B1Object e && e.definition().lower().equals("random\\engine\\secure")))
                throw ctx.unsupported(display + "() over a Random\\Engine other than Random\\Engine\\Secure");
            switch (kind) {
                case NEXT_INT: return RandomCore.randomInt(host, 0, Long.MAX_VALUE);
                case GET_INT: {
                    long low = integer(ctx, a, 0), high = integer(ctx, b, 1);
                    if (high < low) throw ctx.error("ValueError", display
                            + "(): Argument #2 ($max) must be greater than or equal to argument #1 ($min)");
                    return RandomCore.randomInt(host, low, high);
                }
                case GET_BYTES: {
                    long length = integer(ctx, a, 0);
                    if (length < 1) throw ctx.error("ValueError", display + "(): Argument #1 ($length) must be greater than 0");
                    return B1Bytes.wrap(RandomCore.randomBytes(host, length));
                }
                case SHUFFLE_BYTES: {
                    byte[] bytes = CoreArgs.string(host, a, display, 1, paramName(0)).clone();
                    // php_binary_string_shuffle: Fisher-Yates from the end
                    for (int left = bytes.length - 1; left > 0; left--) {
                        int j = (int) RandomCore.randomInt(host, 0, left);
                        byte t = bytes[left];
                        bytes[left] = bytes[j];
                        bytes[j] = t;
                    }
                    return B1Bytes.wrap(bytes);
                }
                case SHUFFLE_ARRAY: return shuffle(ctx, array(ctx, a, 0));
                case PICK_ARRAY_KEYS: return pick(ctx, array(ctx, a, 0), b);
                default: throw new IllegalStateException(display);
            }
        }

        private long integer(B1RequestContext ctx, Object value, int index) {
            if (value instanceof Long n) return n;
            return CoreArgs.integer(ctx.builtins().host, value, display, index + 1, paramName(index));
        }

        private B1Array array(B1RequestContext ctx, Object value, int index) {
            if (value instanceof B1Array array) return array;
            throw (B1Thrown) CoreArgs.typeError(ctx.builtins().host, display, index + 1, paramName(index), "array", value);
        }

        /** The constructor: the engine (?Random\Engine, a new Secure one for null) into the readonly property. */
        private Object construct(B1RequestContext ctx, B1Object self, Object engine) {
            if (engine != null && !(engine instanceof B1Object obj && obj.definition().isA("random\\engine")))
                throw (B1Thrown) CoreArgs.typeError(ctx.builtins().host, display, 1, "engine", "?Random\\Engine", engine);
            if (engine != null && !((B1Object) engine).definition().lower().equals("random\\engine\\secure"))
                throw ctx.unsupported(display + "() with a Random\\Engine other than Random\\Engine\\Secure");
            Object owned = engine != null ? B1Object.retain(engine) : ctx.builtins().host.newObject(SECURE);
            try {
                if (!self.initializeReadonly(ctx, "engine", owned))
                    throw ctx.error("Error", "Cannot modify readonly property " + RANDOMIZER + "::$engine");
            } finally { B1Object.release(ctx, owned); }
            return null;
        }

        /** Randomizer::__serialize: [the object's properties] (the readonly $engine; a Randomizer has no others). */
        private static B1Array serializeState(B1RequestContext ctx, B1Object self) {
            B1Array properties = new B1Array(1);
            B1Array state = new B1Array(1);
            try {
                properties.put(ctx, B1Bytes.ofUtf8("engine"), self.read("engine"));
                state.append(ctx, properties);
            } finally { B1Object.release(ctx, properties); }
            return state;
        }

        /** shuffleArray: the values in a new list, Fisher-Yates from the end (php_array_data_shuffle). */
        private B1Array shuffle(B1RequestContext ctx, B1Array array) {
            int n = array.size();
            Object[] values = new Object[n];
            for (int i = 0; i < n; i++) {
                Object value = array.valueAt(i);
                if (value instanceof B1Ref) throw ctx.unsupported(display + "() of an array holding references");
                values[i] = value;
            }
            B1CoreHost host = ctx.builtins().host;
            for (int left = n - 1; left > 0; left--) {
                int j = (int) RandomCore.randomInt(host, 0, left);
                Object t = values[left];
                values[left] = values[j];
                values[j] = t;
            }
            B1Array result = new B1Array(n);
            for (Object value : values) result.append(ctx, value);
            return result;
        }

        /** pickArrayKeys: num distinct keys, uniformly, in the array's order. */
        private B1Array pick(B1RequestContext ctx, B1Array array, Object numValue) {
            long num = integer(ctx, numValue, 1);
            int n = array.size();
            if (n == 0) throw ctx.error("ValueError", display + "(): Argument #1 ($array) must not be empty");
            if (num < 1 || num > n) throw ctx.error("ValueError", display + "(): Argument #2 ($num) must be between 1 "
                    + "and the number of elements in argument #1 ($array)");
            B1CoreHost host = ctx.builtins().host;
            boolean[] chosen = new boolean[n];
            // Floyd's sampling: num distinct positions, each subset equally likely
            for (int j = n - (int) num; j < n; j++) {
                int t = (int) RandomCore.randomInt(host, 0, j);
                chosen[chosen[t] ? j : t] = true;
            }
            B1Array keys = new B1Array((int) num);
            for (int i = 0; i < n; i++) if (chosen[i]) keys.append(ctx, array.keyAt(i));
            return keys;
        }
    }
}
