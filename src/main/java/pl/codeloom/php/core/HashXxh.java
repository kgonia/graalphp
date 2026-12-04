package pl.codeloom.php.core;

/**
 * xxHash (Yann Collet's public-domain mix) as ext/hash's {@code xxh32}, {@code xxh64}, {@code xxh3} and
 * {@code xxh128}. A seed on XXH3 uses the default secret for inputs of at most 240 bytes and a derived secret
 * only past that ({@code XXH3_*_withSeed}); a custom secret is used unchanged on every length
 * ({@code XXH3_*_withSecret}). Digests are the canonical big-endian form PHP's hash extension writes.
 */
final class HashXxh {
    private HashXxh() {
    }

    private static final int P32_1 = 0x9E3779B1;
    private static final int P32_2 = 0x85EBCA77;
    private static final int P32_3 = 0xC2B2AE3D;
    private static final int P32_4 = 0x27D4EB2F;
    private static final int P32_5 = 0x165667B1;
    private static final long P64_1 = 0x9E3779B185EBCA87L;
    private static final long P64_2 = 0xC2B2AE3D27D4EB4FL;
    private static final long P64_3 = 0x165667B19E3779F9L;
    private static final long P64_4 = 0x85EBCA77C2B2AE63L;
    private static final long P64_5 = 0x27D4EB2F165667C5L;

    /** xxHash's default XXH3 secret (192 bytes). */
    private static final byte[] SECRET = hex(
            "b8fe6c3923a44bbe7c01812cf721ad1cded46de9839097db7240a4a4b7b3671f"
                    + "cb79e64eccc0e578825ad07dccff7221b8084674f743248ee03590e6813a264c"
                    + "3c2852bb91c300cb88d0658b1b532ea371644897a20df94e3819ef46a9deacd8"
                    + "a8fa763fe39c343ff9dcbbc7c70b4f1d8a51e04bcdb45931c89f7ec9d9787364"
                    + "eac5ac8334d3ebc3c581a0fffa1363eb170ddd51b7f0da49d316552629d4689e"
                    + "2b16be587d47a1fc8ff8b8d17ad031ce45cb3a8f95160428afd7fbcabb4b407e");

    static byte[] xxh32(byte[] data, int length, long seed64) {
        int seed = (int) seed64;
        int hash;
        int i = 0;
        if (length >= 16) {
            int v1 = seed + P32_1 + P32_2;
            int v2 = seed + P32_2;
            int v3 = seed;
            int v4 = seed - P32_1;
            int limit = length - 16;
            while (i <= limit) {
                v1 = round32(v1, read32(data, i));
                v2 = round32(v2, read32(data, i + 4));
                v3 = round32(v3, read32(data, i + 8));
                v4 = round32(v4, read32(data, i + 12));
                i += 16;
            }
            hash = rotl32(v1, 1) + rotl32(v2, 7) + rotl32(v3, 12) + rotl32(v4, 18);
        } else {
            hash = seed + P32_5;
        }
        hash += length;
        while (i + 4 <= length) {
            hash += read32(data, i) * P32_3;
            hash = rotl32(hash, 17) * P32_4;
            i += 4;
        }
        while (i < length) {
            hash += (data[i] & 0xFF) * P32_5;
            hash = rotl32(hash, 11) * P32_1;
            i++;
        }
        hash ^= hash >>> 15;
        hash *= P32_2;
        hash ^= hash >>> 13;
        hash *= P32_3;
        hash ^= hash >>> 16;
        return be32(hash);
    }

    static byte[] xxh64(byte[] data, int length, long seed) {
        long hash;
        int i = 0;
        if (length >= 32) {
            long v1 = seed + P64_1 + P64_2;
            long v2 = seed + P64_2;
            long v3 = seed;
            long v4 = seed - P64_1;
            int limit = length - 32;
            while (i <= limit) {
                v1 = round64(v1, read64(data, i));
                v2 = round64(v2, read64(data, i + 8));
                v3 = round64(v3, read64(data, i + 16));
                v4 = round64(v4, read64(data, i + 24));
                i += 32;
            }
            hash = rotl64(v1, 1) + rotl64(v2, 7) + rotl64(v3, 12) + rotl64(v4, 18);
            hash = merge64(hash, v1);
            hash = merge64(hash, v2);
            hash = merge64(hash, v3);
            hash = merge64(hash, v4);
        } else {
            hash = seed + P64_5;
        }
        hash += length;
        while (i + 8 <= length) {
            long k = round64(0, read64(data, i));
            hash ^= k;
            hash = rotl64(hash, 27) * P64_1 + P64_4;
            i += 8;
        }
        if (i + 4 <= length) {
            hash ^= (read32(data, i) & 0xFFFFFFFFL) * P64_1;
            hash = rotl64(hash, 23) * P64_2 + P64_3;
            i += 4;
        }
        while (i < length) {
            hash ^= (data[i] & 0xFFL) * P64_5;
            hash = rotl64(hash, 11) * P64_1;
            i++;
        }
        return be64(avalanche64(hash));
    }

    static byte[] xxh3(byte[] data, int length, long seed) {
        // withSeed keeps kSecret through midsize; folding the seed into the secret as well hashes it twice.
        byte[] secret = length <= 240 ? SECRET : secret(seed);
        return xxh3With(data, length, secret, seed);
    }

    /** {@code XXH3_64bits_withSecret}: the supplied secret and a zero seed, on the short, mid and long paths. */
    static byte[] xxh3WithSecret(byte[] data, int length, byte[] secret) {
        return xxh3With(data, length, secret, 0);
    }

    private static byte[] xxh3With(byte[] data, int length, byte[] secret, long seed) {
        long hash;
        if (length <= 16) {
            hash = xxh3Short(data, length, secret, seed);
        } else if (length <= 128) {
            hash = xxh3_17to128(data, length, secret, seed);
        } else if (length <= 240) {
            hash = xxh3_129to240(data, length, secret, seed);
        } else {
            hash = mergeAccs(longAcc(data, length, secret), secret, 11, length * P64_1);
            hash = avalanche3(hash);
        }
        return be64(hash);
    }

    /** Canonical 16 bytes: high 64 then low 64, both big-endian (XXH128_canonicalFromHash). */
    static byte[] xxh128(byte[] data, int length, long seed) {
        byte[] secret = length <= 240 ? SECRET : secret(seed);
        return xxh128With(data, length, secret, seed);
    }

    /** {@code XXH3_128bits_withSecret}: the supplied secret and a zero seed, on the short, mid and long paths. */
    static byte[] xxh128WithSecret(byte[] data, int length, byte[] secret) {
        return xxh128With(data, length, secret, 0);
    }

    private static byte[] xxh128With(byte[] data, int length, byte[] secret, long seed) {
        long low;
        long high;
        if (length <= 16) {
            long[] pair = xxh128Short(data, length, secret, seed);
            low = pair[0];
            high = pair[1];
        } else if (length <= 128) {
            long[] pair = xxh128_17to128(data, length, secret, seed);
            low = pair[0];
            high = pair[1];
        } else if (length <= 240) {
            long[] pair = xxh128_129to240(data, length, secret, seed);
            low = pair[0];
            high = pair[1];
        } else {
            long[] acc = longAcc(data, length, secret);
            low = avalanche3(mergeAccs(acc, secret, 11, length * P64_1));
            high = avalanche3(mergeAccs(acc, secret, secret.length - 64 - 11, ~(length * P64_2)));
        }
        byte[] out = new byte[16];
        write64(out, 0, high);
        write64(out, 8, low);
        return out;
    }

    private static long xxh3Short(byte[] data, int length, byte[] secret, long seed) {
        if (length > 8) {
            return xxh3_9to16(data, length, secret, seed);
        }
        if (length >= 4) {
            return xxh3_4to8(data, length, secret, seed);
        }
        if (length > 0) {
            return xxh3_1to3(data, length, secret, seed);
        }
        return avalanche64(seed ^ (read64(secret, 56) ^ read64(secret, 64)));
    }

    private static long xxh3_1to3(byte[] data, int length, byte[] secret, long seed) {
        int c1 = data[0] & 0xFF;
        int c2 = data[length >>> 1] & 0xFF;
        int c3 = data[length - 1] & 0xFF;
        int combined = (c1 << 16) | (c2 << 24) | c3 | (length << 8);
        long bitflip = ((read32(secret, 0) ^ read32(secret, 4)) & 0xFFFFFFFFL) + seed;
        return avalanche64((combined & 0xFFFFFFFFL) ^ bitflip);
    }

    private static long xxh3_4to8(byte[] data, int length, byte[] secret, long seed) {
        seed ^= (Integer.reverseBytes((int) seed) & 0xFFFFFFFFL) << 32;
        int input1 = read32(data, 0);
        int input2 = read32(data, length - 4);
        long bitflip = (read64(secret, 8) ^ read64(secret, 16)) - seed;
        long input64 = (input2 & 0xFFFFFFFFL) + ((input1 & 0xFFFFFFFFL) << 32);
        return rrmxmx(input64 ^ bitflip, length);
    }

    private static long xxh3_9to16(byte[] data, int length, byte[] secret, long seed) {
        long bitflip1 = (read64(secret, 24) ^ read64(secret, 32)) + seed;
        long bitflip2 = (read64(secret, 40) ^ read64(secret, 48)) - seed;
        long lo = read64(data, 0) ^ bitflip1;
        long hi = read64(data, length - 8) ^ bitflip2;
        long acc = length + Long.reverseBytes(lo) + hi + fold(lo, hi);
        return avalanche3(acc);
    }

    private static long xxh3_17to128(byte[] data, int length, byte[] secret, long seed) {
        long acc = length * P64_1;
        if (length > 32) {
            if (length > 64) {
                if (length > 96) {
                    acc += mix16(data, 48, secret, 96, seed);
                    acc += mix16(data, length - 64, secret, 112, seed);
                }
                acc += mix16(data, 32, secret, 64, seed);
                acc += mix16(data, length - 48, secret, 80, seed);
            }
            acc += mix16(data, 16, secret, 32, seed);
            acc += mix16(data, length - 32, secret, 48, seed);
        }
        acc += mix16(data, 0, secret, 0, seed);
        acc += mix16(data, length - 16, secret, 16, seed);
        return avalanche3(acc);
    }

    private static long xxh3_129to240(byte[] data, int length, byte[] secret, long seed) {
        long acc = length * P64_1;
        int rounds = length / 16;
        for (int i = 0; i < 8; i++) {
            acc += mix16(data, 16 * i, secret, 16 * i, seed);
        }
        acc = avalanche3(acc);
        for (int i = 8; i < rounds; i++) {
            acc += mix16(data, 16 * i, secret, 16 * (i - 8) + 3, seed);
        }
        acc += mix16(data, length - 16, secret, 136 - 17, seed);
        return avalanche3(acc);
    }

    private static long[] xxh128Short(byte[] data, int length, byte[] secret, long seed) {
        if (length > 8) {
            return xxh128_9to16(data, length, secret, seed);
        }
        if (length >= 4) {
            return xxh128_4to8(data, length, secret, seed);
        }
        if (length > 0) {
            return xxh128_1to3(data, length, secret, seed);
        }
        long bitflipl = read64(secret, 64) ^ read64(secret, 72);
        long bitfliph = read64(secret, 80) ^ read64(secret, 88);
        return new long[] {avalanche64(seed ^ bitflipl), avalanche64(seed ^ bitfliph)};
    }

    private static long[] xxh128_1to3(byte[] data, int length, byte[] secret, long seed) {
        int c1 = data[0] & 0xFF;
        int c2 = data[length >>> 1] & 0xFF;
        int c3 = data[length - 1] & 0xFF;
        int combinedl = (c1 << 16) | (c2 << 24) | c3 | (length << 8);
        int combinedh = rotl32(Integer.reverseBytes(combinedl), 13);
        long bitflipl = ((read32(secret, 0) ^ read32(secret, 4)) & 0xFFFFFFFFL) + seed;
        long bitfliph = ((read32(secret, 8) ^ read32(secret, 12)) & 0xFFFFFFFFL) - seed;
        return new long[] {
                avalanche64((combinedl & 0xFFFFFFFFL) ^ bitflipl),
                avalanche64((combinedh & 0xFFFFFFFFL) ^ bitfliph)};
    }

    private static long[] xxh128_4to8(byte[] data, int length, byte[] secret, long seed) {
        seed ^= (Integer.reverseBytes((int) seed) & 0xFFFFFFFFL) << 32;
        int inputLo = read32(data, 0);
        int inputHi = read32(data, length - 4);
        long input64 = (inputLo & 0xFFFFFFFFL) + ((inputHi & 0xFFFFFFFFL) << 32);
        long bitflip = (read64(secret, 16) ^ read64(secret, 24)) + seed;
        long keyed = input64 ^ bitflip;
        long m128Hi = Math.unsignedMultiplyHigh(keyed, P64_1 + (length << 2));
        long m128Lo = keyed * (P64_1 + (length << 2));
        long high = m128Hi;
        long low = m128Lo;
        high += low << 1;
        low ^= high >>> 3;
        low = xorshift(low, 35);
        low *= 0x9FB21C651E98DF25L;
        low = xorshift(low, 28);
        high = avalanche3(high);
        return new long[] {low, high};
    }

    private static long[] xxh128_9to16(byte[] data, int length, byte[] secret, long seed) {
        long bitflipl = (read64(secret, 32) ^ read64(secret, 40)) - seed;
        long bitfliph = (read64(secret, 48) ^ read64(secret, 56)) + seed;
        long inputLo = read64(data, 0);
        long inputHi = read64(data, length - 8);
        long keyed = inputLo ^ inputHi ^ bitflipl;
        long mLo = keyed * P64_1;
        long mHi = Math.unsignedMultiplyHigh(keyed, P64_1);
        mLo += (length - 1L) << 54;
        inputHi ^= bitfliph;
        mHi += inputHi + (inputHi & 0xFFFFFFFFL) * ((P32_2 & 0xFFFFFFFFL) - 1);
        mLo ^= Long.reverseBytes(mHi);
        long hLo = mLo * P64_2;
        long hHi = Math.unsignedMultiplyHigh(mLo, P64_2) + mHi * P64_2;
        return new long[] {avalanche3(hLo), avalanche3(hHi)};
    }

    private static long[] mix32(long[] acc, byte[] data, int first, int second, byte[] secret, int secretAt, long seed) {
        acc[0] += mix16(data, first, secret, secretAt, seed);
        acc[0] ^= read64(data, second) + read64(data, second + 8);
        acc[1] += mix16(data, second, secret, secretAt + 16, seed);
        acc[1] ^= read64(data, first) + read64(data, first + 8);
        return acc;
    }

    private static long[] xxh128Mid(long low, long high, int length, long seed) {
        long mixedLow = low + high;
        long mixedHigh = low * P64_1 + high * P64_4 + (length - seed) * P64_2;
        return new long[] {avalanche3(mixedLow), -avalanche3(mixedHigh)};
    }

    private static long[] xxh128_17to128(byte[] data, int length, byte[] secret, long seed) {
        long[] acc = {length * P64_1, 0};
        if (length > 32) {
            if (length > 64) {
                if (length > 96) {
                    mix32(acc, data, 48, length - 64, secret, 96, seed);
                }
                mix32(acc, data, 32, length - 48, secret, 64, seed);
            }
            mix32(acc, data, 16, length - 32, secret, 32, seed);
        }
        mix32(acc, data, 0, length - 16, secret, 0, seed);
        return xxh128Mid(acc[0], acc[1], length, seed);
    }

    private static long[] xxh128_129to240(byte[] data, int length, byte[] secret, long seed) {
        int rounds = length / 32;
        long[] acc = {length * P64_1, 0};
        for (int i = 0; i < 4; i++) {
            mix32(acc, data, 32 * i, 32 * i + 16, secret, 32 * i, seed);
        }
        acc[0] = avalanche3(acc[0]);
        acc[1] = avalanche3(acc[1]);
        for (int i = 4; i < rounds; i++) {
            mix32(acc, data, 32 * i, 32 * i + 16, secret, 3 + 32 * (i - 4), seed);
        }
        mix32(acc, data, length - 16, length - 32, secret, 136 - 17 - 16, -seed);
        return xxh128Mid(acc[0], acc[1], length, seed);
    }

    /** Stripes of 64 bytes, then the tail stripe against the end of the secret. Eight 64-bit lanes. */
    private static long[] longAcc(byte[] data, int length, byte[] secret) {
        long[] acc = {P32_3 & 0xFFFFFFFFL, P64_1, P64_2, P64_3, P64_4, P32_2 & 0xFFFFFFFFL, P64_5, P32_1 & 0xFFFFFFFFL};
        int stripesPerBlock = (secret.length - 64) / 8;
        int blockLen = 64 * stripesPerBlock;
        int blocks = (length - 1) / blockLen;
        for (int n = 0; n < blocks; n++) {
            accumulate(acc, data, n * blockLen, secret, 0, stripesPerBlock);
            scramble(acc, secret, secret.length - 64);
        }
        int stripes = ((length - 1) - blockLen * blocks) / 64;
        accumulate(acc, data, blocks * blockLen, secret, 0, stripes);
        accumulate512(acc, data, length - 64, secret, secret.length - 64 - 7);
        return acc;
    }

    private static void accumulate(long[] acc, byte[] data, int inputAt, byte[] secret, int secretAt, int stripes) {
        for (int n = 0; n < stripes; n++) {
            accumulate512(acc, data, inputAt + n * 64, secret, secretAt + n * 8);
        }
    }

    private static void accumulate512(long[] acc, byte[] data, int inputAt, byte[] secret, int secretAt) {
        for (int i = 0; i < 8; i++) {
            long value = read64(data, inputAt + 8 * i);
            long keyed = value ^ read64(secret, secretAt + 8 * i);
            acc[i ^ 1] += value;
            acc[i] += (keyed & 0xFFFFFFFFL) * (keyed >>> 32);
        }
    }

    private static void scramble(long[] acc, byte[] secret, int secretAt) {
        for (int i = 0; i < 8; i++) {
            long lane = xorshift(acc[i], 47);
            lane ^= read64(secret, secretAt + 8 * i);
            acc[i] = lane * (P32_1 & 0xFFFFFFFFL);
        }
    }

    private static long mergeAccs(long[] acc, byte[] secret, int secretAt, long start) {
        long result = start;
        for (int i = 0; i < 4; i++) {
            result += fold(acc[2 * i] ^ read64(secret, secretAt + 16 * i),
                    acc[2 * i + 1] ^ read64(secret, secretAt + 16 * i + 8));
        }
        return result;
    }

    private static long mix16(byte[] data, int inputAt, byte[] secret, int secretAt, long seed) {
        long lo = read64(data, inputAt) ^ (read64(secret, secretAt) + seed);
        long hi = read64(data, inputAt + 8) ^ (read64(secret, secretAt + 8) - seed);
        return fold(lo, hi);
    }

    private static byte[] secret(long seed) {
        if (seed == 0) {
            return SECRET;
        }
        byte[] custom = new byte[SECRET.length];
        for (int i = 0; i < SECRET.length; i += 16) {
            write64le(custom, i, read64(SECRET, i) + seed);
            write64le(custom, i + 8, read64(SECRET, i + 8) - seed);
        }
        return custom;
    }

    private static int round32(int acc, int input) {
        acc += input * P32_2;
        acc = rotl32(acc, 13);
        return acc * P32_1;
    }

    private static long round64(long acc, long input) {
        acc += input * P64_2;
        acc = rotl64(acc, 31);
        return acc * P64_1;
    }

    private static long merge64(long acc, long value) {
        value = round64(0, value);
        acc ^= value;
        return acc * P64_1 + P64_4;
    }

    private static long avalanche64(long hash) {
        hash ^= hash >>> 33;
        hash *= P64_2;
        hash ^= hash >>> 29;
        hash *= P64_3;
        hash ^= hash >>> 32;
        return hash;
    }

    private static long avalanche3(long hash) {
        hash = xorshift(hash, 37);
        hash *= 0x165667919E3779F9L;
        return xorshift(hash, 32);
    }

    private static long rrmxmx(long hash, int length) {
        hash ^= rotl64(hash, 49) ^ rotl64(hash, 24);
        hash *= 0x9FB21C651E98DF25L;
        hash ^= (hash >>> 35) + length;
        hash *= 0x9FB21C651E98DF25L;
        return xorshift(hash, 28);
    }

    private static long fold(long left, long right) {
        return (left * right) ^ Math.unsignedMultiplyHigh(left, right);
    }

    private static long xorshift(long value, int shift) {
        return value ^ (value >>> shift);
    }

    private static int rotl32(int value, int bits) {
        return (value << bits) | (value >>> (32 - bits));
    }

    private static long rotl64(long value, int bits) {
        return (value << bits) | (value >>> (64 - bits));
    }

    private static int read32(byte[] data, int at) {
        return (data[at] & 0xFF) | ((data[at + 1] & 0xFF) << 8) | ((data[at + 2] & 0xFF) << 16)
                | ((data[at + 3] & 0xFF) << 24);
    }

    private static long read64(byte[] data, int at) {
        return (read32(data, at) & 0xFFFFFFFFL) | ((read32(data, at + 4) & 0xFFFFFFFFL) << 32);
    }

    private static void write64le(byte[] out, int at, long value) {
        for (int i = 0; i < 8; i++) {
            out[at + i] = (byte) value;
            value >>>= 8;
        }
    }

    private static void write64(byte[] out, int at, long value) {
        for (int i = 7; i >= 0; i--) {
            out[at + i] = (byte) value;
            value >>>= 8;
        }
    }

    private static byte[] be32(int value) {
        return new byte[] {(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    private static byte[] be64(long value) {
        byte[] out = new byte[8];
        write64(out, 0, value);
        return out;
    }

    private static byte[] hex(String digits) {
        byte[] out = new byte[digits.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(digits.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
