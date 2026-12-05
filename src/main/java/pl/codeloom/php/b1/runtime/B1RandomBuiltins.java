package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.RandomCore;

/**
 * ext/random on B1 (mt_srand, mt_rand, rand, random_int, random_bytes, lcg_value, the getrandmax pair) and the
 * functions that draw from its default engine (shuffle, str_shuffle, array_rand) or name a unique value (uniqid):
 * zend_parse_parameters here, the shared core's {@link RandomCore} (Truffle PHP's too) for the rest. The engine is
 * the request's (CoreState): unseeded until mt_srand() or the first draw.
 */
final class B1RandomBuiltins extends B1Module {
    private static final int MT_SRAND = 0, SRAND = 1, MT_RAND = 2, RAND = 3, MT_GETRANDMAX = 4, GETRANDMAX = 5,
            RANDOM_INT = 6, RANDOM_BYTES = 7, LCG_VALUE = 8, SHUFFLE = 9, STR_SHUFFLE = 10, ARRAY_RAND = 11,
            UNIQID = 12, SESSION_CREATE_ID = 13;
    /** random_bytes() lengths B1 declines: php-src allocates them against memory_limit, which B1 doesn't enforce. */
    private static final long BYTES_LIMIT = 1L << 26;

    static void register(B1BuiltinRegistry.Builder b) {
        B1RandomBuiltins m = new B1RandomBuiltins();
        b.add("mt_srand", m, MT_SRAND);
        b.add("srand", m, SRAND);
        b.add("mt_rand", m, MT_RAND);
        b.add("rand", m, RAND);
        b.add("mt_getrandmax", m, MT_GETRANDMAX);
        b.add("getrandmax", m, GETRANDMAX);
        b.add("random_int", m, RANDOM_INT);
        b.add("random_bytes", m, RANDOM_BYTES);
        b.add("lcg_value", m, LCG_VALUE);
        b.add("shuffle", m, SHUFFLE);
        b.add("str_shuffle", m, STR_SHUFFLE);
        b.add("array_rand", m, ARRAY_RAND);
        b.add("session_create_id", m, SESSION_CREATE_ID);
        b.add("uniqid", m, UNIQID);
    }

    @Override protected Object run0(B1RequestContext ctx, B1Builtin fn) {
        return switch (fn.id) {
            case MT_RAND, RAND -> RandomCore.next(host(ctx));
            case MT_GETRANDMAX, GETRANDMAX -> RandomCore.MT_RAND_MAX;
            default -> run(ctx, fn, new Object[0]);
        };
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case MT_SRAND, SRAND: {
                Long seed = nullableLng(ctx, fn, args, 0);
                long mode = lng(ctx, fn, args, 1, RandomCore.MT_RAND_MT19937);
                RandomCore.seed(host(ctx), seed, mode);
                return null;
            }
            case MT_RAND, RAND: {
                if (args.length == 0) return run0(ctx, fn);
                // php-src parses no arguments or both bounds, though its arginfo allows one
                if (args.length != 2) throw ctx.error("ArgumentCountError", fn.name + "() expects exactly 2 arguments, "
                        + args.length + " given");
                long min = lng(ctx, fn, args[0], 0), max = lng(ctx, fn, args[1], 1);
                return fn.id == MT_RAND ? RandomCore.mtRand(host(ctx), min, max) : RandomCore.rand(host(ctx), min, max);
            }
            case MT_GETRANDMAX, GETRANDMAX: return RandomCore.MT_RAND_MAX;
            case SESSION_CREATE_ID: {
                byte[] prefix = str(ctx, fn, args, 0, new byte[0]);
                if (prefix.length > 256) throw valueError(ctx, fn, 0, "cannot be longer than 256 characters");
                for (byte ch : prefix) {
                    if (!(ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9' || ch == '-' || ch == ',')) {
                        ctx.diagnostic("Warning", "session_create_id(): Prefix cannot contain special characters. Only the A-Z, a-z, 0-9, \"-\", and \",\" characters are allowed");
                        return false;
                    }
                }
                String id = java.util.HexFormat.of().formatHex(RandomCore.randomBytes(host(ctx), 16));
                return ascii(new String(prefix, java.nio.charset.StandardCharsets.US_ASCII) + id);
            }
            case RANDOM_INT: return RandomCore.randomInt(host(ctx), lng(ctx, fn, args[0], 0), lng(ctx, fn, args[1], 1));
            case RANDOM_BYTES: {
                long length = lng(ctx, fn, args[0], 0);
                if (length > BYTES_LIMIT) throw ctx.unsupported("random_bytes() of more than " + BYTES_LIMIT + " bytes");
                return text(RandomCore.randomBytes(host(ctx), length));
            }
            case LCG_VALUE: return RandomCore.lcgValue(host(ctx));
            case SHUFFLE: return shuffle(ctx, fn, args[0]);
            case STR_SHUFFLE: return text(RandomCore.shuffle(host(ctx), str(ctx, fn, args[0], 0)));
            case ARRAY_RAND: return pick(ctx, fn, args);
            case UNIQID: {
                byte[] prefix = str(ctx, fn, args, 0, new byte[0]);
                boolean entropy = bool(ctx, fn, args, 1, false);
                return text(RandomCore.uniqid(host(ctx), prefix, entropy));
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /**
     * shuffle(array &$array): php_array_data_shuffle on the separated array, which becomes a list of the shuffled
     * values (references kept) with its pointer reset; an empty one stays as it is.
     */
    private static Object shuffle(B1RequestContext ctx, B1Builtin fn, Object argument) {
        B1Ref place = ref(argument);
        Object value = deref(argument);
        if (!(value instanceof B1Array)) throw typeError(ctx, fn, 0, "array", value);
        if (place == null) throw ctx.unsupported("shuffle() of a value");
        B1Array array = place.writable(ctx);
        if (array.size() > 0) array.reorder(RandomCore.shuffleOrder(host(ctx), array.size()), true);
        return Boolean.TRUE;
    }

    /**
     * array_rand(array $array, int $num = 1): a key, or a list of keys in the array's order. For one key php-src
     * samples the hash's slots, holes included: an array whose PHP layout may hold one is declined.
     */
    private static Object pick(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Array array = arr(ctx, fn, args[0], 0);
        long num = lng(ctx, fn, args, 1, 1);
        if (num == 1 && array.size() > 0 && array.mayHaveHoles())
            throw ctx.unsupported("array_rand() of an array that lost elements (php-src samples its slots)");
        int[] positions = RandomCore.pick(host(ctx), array.size(), num);
        if (num == 1) return array.keyAt(positions[0]);
        B1Array keys = new B1Array(positions.length);
        for (int position : positions) keys.append(ctx, array.keyAt(position));
        return keys;
    }
}
