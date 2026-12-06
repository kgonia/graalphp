package pl.codeloom.php.core;

import java.security.SecureRandom;

/**
 * ext/random's functions on the request's default engine (php-src's RANDOM_G(mt19937), engine_mt19937.c and
 * random.c): mt_srand()/srand(), mt_rand()/rand() in both MT19937 modes, mt_getrandmax(), the CSPRNG's
 * random_int() and random_bytes(), the combined LCG of lcg_value(), and the draws shuffle(), str_shuffle() and
 * array_rand() make (php_random_range on the default engine). A request's engine is its own ({@link State} in
 * {@link CoreState}); it is unseeded until mt_srand() or the first draw, which seeds it from the CSPRNG.
 */
public final class RandomCore {
    private RandomCore() {
    }

    /** PHP_MT_RAND_MAX: mt_getrandmax() and getrandmax(). */
    public static final long MT_RAND_MAX = 0x7FFFFFFFL;
    /** mt_srand()'s modes: MT_RAND_MT19937 (the default) and the deprecated MT_RAND_PHP. */
    public static final long MT_RAND_MT19937 = 0, MT_RAND_PHP = 1;
    /** The Mt19937 state vector's length and period parameter. */
    private static final int N = 624, M = 397;
    /** PHP_RANDOM_RANGE_ATTEMPTS: rejected draws in a row before an engine counts as broken. */
    private static final int RANGE_ATTEMPTS = 50;
    private static final long UINT32_MAX = 0xFFFFFFFFL;

    /**
     * A request's RANDOM_G: the default Mt19937 engine (its state vector, position and mode, and whether it has
     * been seeded), the combined LCG's two states, and the request's CSPRNG (made on first use).
     */
    public static final class State {
        private final int[] mt = new int[N];
        private int count;
        /** MT_RAND_PHP: php-src's twist of the low bit of u instead of v, and the scaled ranges of mt_rand(). */
        private boolean legacy;
        private boolean seeded;
        private int lcg0, lcg1;
        private boolean lcgSeeded;
        private SecureRandom csprng;
        /** The microsecond of the request's last uniqid() (uniqid.c's prev_tv). */
        private long uniqidLast;

        /** Back to unseeded, as a new request's engine: the next draw seeds it again from the CSPRNG. */
        public void reset() {
            seeded = false;
            legacy = false;
            lcgSeeded = false;
        }

        /**
         * uniqid()'s gettimeofday() in microseconds, read again until it differs from the request's last one (two ids
         * of a request never share it).
         */
        public long uniqidMicros() {
            long micros;
            do {
                java.time.Instant now = java.time.Instant.now();
                micros = now.getEpochSecond() * 1_000_000L + now.getNano() / 1000;
            } while (micros == uniqidLast);
            uniqidLast = micros;
            return micros;
        }

        /** php_random_bytes: the operating system's CSPRNG (made on the request's first use). */
        SecureRandom csprng() {
            SecureRandom random = csprng;
            if (random == null) {
                random = new SecureRandom();
                csprng = random;
            }
            return random;
        }
    }

    // ------------------------------------------------------------------ the Mt19937 engine

    private static int twist(int m, int u, int v) {
        return m ^ (((u & 0x80000000) | (v & 0x7FFFFFFF)) >>> 1) ^ (-(v & 1) & 0x9908b0df);
    }

    /** MT_RAND_PHP's twist_php: the low bit of u, the bug PHP 7.1 fixed. */
    private static int twistPhp(int m, int u, int v) {
        return m ^ (((u & 0x80000000) | (v & 0x7FFFFFFF)) >>> 1) ^ (-(u & 1) & 0x9908b0df);
    }

    /** mt19937_reload: the next N words of the state. */
    private static void reload(State s) {
        int[] st = s.mt;
        int p = 0;
        if (!s.legacy) {
            for (int i = N - M; i-- > 0; ++p) {
                st[p] = twist(st[p + M], st[p], st[p + 1]);
            }
            for (int i = M; --i > 0; ++p) {
                st[p] = twist(st[p + M - N], st[p], st[p + 1]);
            }
            st[p] = twist(st[p + M - N], st[p], st[0]);
        } else {
            for (int i = N - M; i-- > 0; ++p) {
                st[p] = twistPhp(st[p + M], st[p], st[p + 1]);
            }
            for (int i = M; --i > 0; ++p) {
                st[p] = twistPhp(st[p + M - N], st[p], st[p + 1]);
            }
            st[p] = twistPhp(st[p + M - N], st[p], st[0]);
        }
        s.count = 0;
    }

    /** php_random_mt19937_seed32 (Knuth's multiplier, then the first reload). */
    private static void seed32(State s, int seed) {
        int[] st = s.mt;
        st[0] = seed;
        for (int i = 1; i < N; i++) {
            int prev = st[i - 1];
            st[i] = 1812433253 * (prev ^ (prev >>> 30)) + i;
        }
        s.count = N;
        reload(s);
    }

    /** The engine's generate: the next tempered 32-bit word, unsigned. */
    private static long generate(State s) {
        if (s.count >= N) {
            reload(s);
        }
        int s1 = s.mt[s.count++];
        s1 ^= s1 >>> 11;
        s1 ^= (s1 << 7) & 0x9d2c5680;
        s1 ^= (s1 << 15) & 0xefc60000;
        return Integer.toUnsignedLong(s1 ^ (s1 >>> 18));
    }

    /** php_random_default_status: the request's engine, seeded from the CSPRNG (in MT19937 mode) if it isn't yet. */
    private static State engine(PhpHost host) {
        State s = host.state().random;
        if (!s.seeded) {
            s.legacy = false;
            seed32(s, s.csprng().nextInt());
            s.seeded = true;
        }
        return s;
    }

    /** php_random_range: uniform in [min, max] (max >= min), with rejection, a 64-bit draw past UINT32_MAX. */
    private static long range(PhpHost host, State s, long min, long max) {
        long umax = max - min;
        if (Long.compareUnsigned(umax, UINT32_MAX) > 0) {
            return range64(host, s, umax) + min;
        }
        return range32(host, s, umax) + min;
    }

    /** php_random_range32: one draw; umax + 1 a power of two masks it, else draws past the limit are rejected. */
    private static long range32(PhpHost host, State s, long umax) {
        long result = generate(s);
        if (umax == UINT32_MAX) {
            return result;
        }
        umax++;
        if ((umax & (umax - 1)) == 0) {
            return result & (umax - 1);
        }
        long limit = UINT32_MAX - (UINT32_MAX % umax) - 1;
        int count = 0;
        while (result > limit) {
            if (++count > RANGE_ATTEMPTS) {
                throw broken(host);
            }
            result = generate(s);
        }
        return result % umax;
    }

    /** php_random_range64: two draws make the word (the first its low half), unsigned arithmetic. */
    private static long range64(PhpHost host, State s, long umax) {
        long result = generate(s) | generate(s) << 32;
        if (umax == -1L) {
            return result;
        }
        umax++;
        if ((umax & (umax - 1)) == 0) {
            return result & (umax - 1);
        }
        long limit = -1L - Long.remainderUnsigned(-1L, umax) - 1;
        int count = 0;
        while (Long.compareUnsigned(result, limit) > 0) {
            if (++count > RANGE_ATTEMPTS) {
                throw broken(host);
            }
            result = generate(s) | generate(s) << 32;
        }
        return Long.remainderUnsigned(result, umax);
    }

    private static RuntimeException broken(PhpHost host) {
        return host.error("Random\\BrokenRandomEngineError",
                "Failed to generate an acceptable random number in " + RANGE_ATTEMPTS + " attempts");
    }

    // ------------------------------------------------------------------ mt_srand, mt_rand, rand

    /**
     * mt_srand()/srand(): MT_RAND_PHP selects the legacy mode (deprecated), any other mode MT19937; a null seed
     * seeds from the CSPRNG, an int seed by its low 32 bits. php-src's deprecation doesn't stop the seeding (a
     * throwing error handler's exception is pending until the function returns), so it is raised last.
     */
    public static void seed(PhpHost host, Long seed, long mode) {
        State s = host.state().random;
        s.legacy = mode == MT_RAND_PHP;
        seed32(s, seed == null ? s.csprng().nextInt() : (int) (long) seed);
        s.seeded = true;
        if (s.legacy) {
            host.deprecated("The MT_RAND_PHP variant of Mt19937 is deprecated");
        }
    }

    /** mt_rand() and rand() without arguments: genrand_int31, a draw shifted right once. */
    public static long next(PhpHost host) {
        return generate(engine(host)) >>> 1;
    }

    /** mt_rand($min, $max): php_mt_rand_common, a ValueError when max < min. */
    public static long mtRand(PhpHost host, long min, long max) {
        if (max < min) {
            throw CoreArgs.valueError(host, "mt_rand", 2, "max", "must be greater than or equal to argument #1 ($min)");
        }
        return common(host, min, max);
    }

    /** rand($min, $max): mt_rand's, the bounds swapped when max < min (rand()'s legacy). */
    public static long rand(PhpHost host, long min, long max) {
        return max < min ? common(host, max, min) : common(host, min, max);
    }

    /**
     * php_mt_rand_common: MT19937 draws uniformly (php_mt_rand_range); MT_RAND_PHP scales a 31-bit draw
     * (RAND_RANGE_BADSCALING, without its overflow).
     */
    private static long common(PhpHost host, long min, long max) {
        State s = engine(host);
        if (!s.legacy) {
            return range(host, s, min, max);
        }
        long r = generate(s) >>> 1;
        double offset = ((double) max - (double) min + 1.0) * (r / (MT_RAND_MAX + 1.0));
        return unsigned(offset) + min;
    }

    /** C's (zend_ulong) of a double in [0, 2^64), as x86-64 compilers convert it. */
    private static long unsigned(double value) {
        return value < 0x1p63 ? (long) value : (long) (value - 0x1p63) ^ Long.MIN_VALUE;
    }

    // ------------------------------------------------------------------ the CSPRNG and the combined LCG

    /** random_int(): php_random_int over the CSPRNG; a ValueError when min > max. */
    public static long randomInt(PhpHost host, long min, long max) {
        if (min > max) {
            throw CoreArgs.valueError(host, "random_int", 1, "min", "must be less than or equal to argument #2 ($max)");
        }
        if (min == max) {
            return min;
        }
        SecureRandom random = host.state().random.csprng();
        long umax = max - min;
        long trial = random.nextLong();
        if (umax == -1L) {
            return trial;
        }
        umax++;
        if ((umax & (umax - 1)) != 0) {
            long limit = -1L - Long.remainderUnsigned(-1L, umax) - 1;
            while (Long.compareUnsigned(trial, limit) > 0) {
                trial = random.nextLong();
            }
        }
        return Long.remainderUnsigned(trial, umax) + min;
    }

    /** random_bytes(): length bytes of the CSPRNG; a ValueError when length < 1. */
    public static byte[] randomBytes(PhpHost host, long length) {
        if (length < 1) {
            throw CoreArgs.valueError(host, "random_bytes", 1, "length", "must be greater than 0");
        }
        byte[] bytes = new byte[Math.toIntExact(length)];
        host.state().random.csprng().nextBytes(bytes);
        return bytes;
    }

    /**
     * uniqid(): the prefix (as a C string: up to its first NUL), then the time's seconds (8 hex digits) and
     * microseconds (5), and with more_entropy a CSPRNG word scaled into [0, 10] printed "%.8F".
     */
    public static byte[] uniqid(PhpHost host, byte[] prefix, boolean moreEntropy) {
        for (int i = 0; i < prefix.length; i++) {
            if (prefix[i] == 0) {
                prefix = java.util.Arrays.copyOf(prefix, i);
                break;
            }
        }
        long micros = host.uniqidMicros();
        StringBuilder id = new StringBuilder(32);
        String sec = Integer.toHexString((int) (micros / 1_000_000L));
        String usec = Integer.toHexString((int) (micros % 1_000_000L % 0x100000));
        id.append("00000000", sec.length(), 8).append(sec).append("00000", Math.min(usec.length(), 5), 5).append(usec);
        if (moreEntropy) {
            long bytes = Integer.toUnsignedLong(host.state().random.csprng().nextInt());
            double seed = (double) bytes / UINT32_MAX * 10.0;
            id.append(new java.math.BigDecimal(seed).setScale(8, java.math.RoundingMode.HALF_EVEN).toPlainString());
        }
        byte[] tail = id.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] out = java.util.Arrays.copyOf(prefix, prefix.length + tail.length);
        System.arraycopy(tail, 0, out, prefix.length, tail.length);
        return out;
    }

    /**
     * lcg_value() (deprecated since 8.4): php_combined_lcg, L'Ecuyer's two generators combined, seeded from the
     * CSPRNG on the request's first call.
     */
    public static double lcgValue(PhpHost host) {
        host.deprecated("Function lcg_value() is deprecated since 8.4, use \\Random\\Randomizer::getFloat() instead");
        State s = host.state().random;
        if (!s.lcgSeeded) {
            long seed = s.csprng().nextLong();
            s.lcg0 = (int) seed;
            s.lcg1 = (int) (seed >>> 32);
            s.lcgSeeded = true;
        }
        int q = s.lcg0 / 53668;
        s.lcg0 = 40014 * (s.lcg0 - 53668 * q) - 12211 * q;
        if (s.lcg0 < 0) {
            s.lcg0 += 2147483563;
        }
        q = s.lcg1 / 52774;
        s.lcg1 = 40692 * (s.lcg1 - 52774 * q) - 3791 * q;
        if (s.lcg1 < 0) {
            s.lcg1 += 2147483399;
        }
        int z = s.lcg0 - s.lcg1;
        if (z < 1) {
            z += 2147483562;
        }
        return Integer.toUnsignedLong(z) * 4.656613e-10;
    }

    // ------------------------------------------------------------------ shuffle, str_shuffle, array_rand

    /**
     * php_array_data_shuffle's order of n elements: entry k of the result is the original position of the k-th
     * element (Fisher-Yates from the end, one php_random_range draw per step).
     */
    public static int[] shuffleOrder(PhpHost host, int n) {
        int[] order = new int[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        if (n > 1) {
            State s = engine(host);
            for (int left = n - 1; left > 0; left--) {
                int pick = (int) range(host, s, 0, left);
                if (pick != left) {
                    int t = order[left];
                    order[left] = order[pick];
                    order[pick] = t;
                }
            }
        }
        return order;
    }

    /** str_shuffle(): php_binary_string_shuffle of a copy, the draws array shuffle's. */
    public static byte[] shuffle(PhpHost host, byte[] string) {
        byte[] s = string.clone();
        if (s.length > 1) {
            State engine = engine(host);
            for (int left = s.length - 1; left > 0; left--) {
                int pick = (int) range(host, engine, 0, left);
                if (pick != left) {
                    byte t = s[left];
                    s[left] = s[pick];
                    s[pick] = t;
                }
            }
        }
        return s;
    }

    /**
     * array_rand()'s php_array_pick_keys over an array of size elements laid out without holes: the positions
     * picked, ascending (one for num 1). php-src checks emptiness first, then samples one slot for num 1, then
     * checks the range; past half the elements it picks the ones to leave out instead.
     */
    public static int[] pick(PhpHost host, int size, long num) {
        if (size == 0) {
            throw CoreArgs.valueError(host, "array_rand", 1, "array", "must not be empty");
        }
        if (num == 1) {
            return new int[] {(int) range(host, engine(host), 0, size - 1)};
        }
        if (num <= 0 || num > size) {
            throw CoreArgs.valueError(host, "array_rand", 2, "num",
                    "must be between 1 and the number of elements in argument #1 ($array)");
        }
        boolean negative = false;
        long wanted = num;
        if (wanted > (size >> 1)) {
            negative = true;
            wanted = size - wanted;
        }
        boolean[] chosen = new boolean[size];
        int failures = 0;
        if (wanted > 0) {
            State s = engine(host);
            while (wanted > 0) {
                int at = (int) range(host, s, 0, size - 1);
                if (chosen[at]) {
                    if (++failures > RANGE_ATTEMPTS) {
                        throw broken(host);
                    }
                } else {
                    chosen[at] = true;
                    wanted--;
                    failures = 0;
                }
            }
        }
        int[] positions = new int[(int) num];
        int n = 0;
        for (int i = 0; i < size; i++) {
            if (chosen[i] != negative) {
                positions[n++] = i;
            }
        }
        return positions;
    }
}
