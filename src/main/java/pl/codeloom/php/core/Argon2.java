package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Argon2i and Argon2id as the reference libargon2 (RFC 9106) that php-src's password_hash() links: the memory-hard
 * hash over BLAKE2b, and the "$argon2id$v=19$m=..,t=..,p=..$salt$hash" encoding (encoding.c) its verify decodes.
 * Lanes are filled one after another (threads change nothing in the result).
 */
public final class Argon2 {
    private Argon2() {
    }

    /** argon2_type: Argon2_i, Argon2_id. */
    public static final int ARGON2_I = 1;
    public static final int ARGON2_ID = 2;
    /** ARGON2_VERSION_NUMBER (0x13); 0x10 hashes overwrite where 0x13 XORs. */
    public static final int VERSION = 0x13;
    private static final int VERSION_10 = 0x10;
    private static final int SYNC_POINTS = 4;
    private static final int BLOCK_WORDS = 128;

    /** The error argon2_hash reports for parameters it refuses (php-src raises its argon2_error_message). */
    public static final class Refused extends Exception {
        Refused(String message) {
            super(message, null, false, false);
        }
    }

    /** argon2_type2string(type, 0). */
    public static String name(int type) {
        return type == ARGON2_I ? "argon2i" : "argon2id";
    }

    /** argon2_hash's encoded result for a password, salt and costs (memory in KiB), a 32-byte hash. */
    public static byte[] hashEncoded(int type, long timeCost, long memoryCost, long lanes, byte[] password, byte[] salt)
            throws Refused {
        byte[] out = hash(type, VERSION, timeCost, memoryCost, lanes, password, salt, 32);
        String encoded = "$" + name(type) + "$v=" + VERSION + "$m=" + memoryCost + ",t=" + timeCost + ",p=" + lanes
                + "$" + base64(salt) + "$" + base64(out);
        return encoded.getBytes(StandardCharsets.US_ASCII);
    }

    /** argon2_verify: whether the encoded hash (a C string) decodes and is the password's, in constant time. */
    public static boolean verify(int type, byte[] encoded, byte[] password) {
        Decoded decoded = decode(type, encoded);
        if (decoded == null) {
            return false;
        }
        try {
            byte[] out = hash(type, decoded.version, decoded.timeCost, decoded.memoryCost, decoded.lanes, password,
                    decoded.salt, decoded.out.length);
            return MessageDigest.isEqual(out, decoded.out);
        } catch (Refused refused) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the encoding

    private record Decoded(long version, long memoryCost, long timeCost, long lanes, byte[] salt, byte[] out) {
    }

    private static final char[] BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            .toCharArray();

    /** to_base64: standard alphabet, no padding. */
    private static String base64(byte[] data) {
        StringBuilder out = new StringBuilder();
        int acc = 0;
        int bits = 0;
        for (byte b : data) {
            acc = (acc << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 6) {
                bits -= 6;
                out.append(BASE64[(acc >> bits) & 0x3F]);
            }
        }
        if (bits > 0) {
            out.append(BASE64[(acc << (6 - bits)) & 0x3F]);
        }
        return out.toString();
    }

    private static int base64Value(int c) {
        if (c >= 'A' && c <= 'Z') {
            return c - 'A';
        } else if (c >= 'a' && c <= 'z') {
            return c - 'a' + 26;
        } else if (c >= '0' && c <= '9') {
            return c - '0' + 52;
        }
        return c == '+' ? 62 : c == '/' ? 63 : -1;
    }

    /** A cursor over the encoded C string. */
    private static final class Reader {
        final byte[] s;
        int at;

        Reader(byte[] s) {
            this.s = s;
        }

        int peek() {
            return at < s.length ? s[at] & 0xFF : 0;
        }

        boolean prefix(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (at + i >= s.length || s[at + i] != text.charAt(i)) {
                    return false;
                }
            }
            at += text.length();
            return true;
        }

        /** decode_decimal and DECIMAL_U32: digits without a leading zero, at most UINT32_MAX; -1 if not. */
        long decimal() {
            int start = at;
            long value = 0;
            while (peek() >= '0' && peek() <= '9') {
                value = value * 10 + (peek() - '0');
                at++;
                if (value > 0xFFFFFFFFL) {
                    return -1;
                }
            }
            if (at == start || s[start] == '0' && at != start + 1) {
                return -1;
            }
            return value;
        }

        /** from_base64: up to the first non-alphabet character; null if its trailing bits are not all zero. */
        byte[] base64() {
            ByteSink out = new ByteSink();
            int acc = 0;
            int bits = 0;
            int d;
            while ((d = base64Value(peek())) >= 0) {
                at++;
                acc = ((acc << 6) | d) & 0xFFFFFF;
                bits += 6;
                if (bits >= 8) {
                    bits -= 8;
                    out.write((acc >> bits) & 0xFF);
                }
            }
            if (bits > 4 || (acc & ((1 << bits) - 1)) != 0) {
                return null;
            }
            return out.toByteArray();
        }
    }

    /** decode_string and validate_inputs: the encoded hash's fields, or null when it doesn't decode. */
    private static Decoded decode(int type, byte[] encoded) {
        int length = 0;
        while (length < encoded.length && encoded[length] != 0) {
            length++;
        }
        Reader r = new Reader(Arrays.copyOf(encoded, length));
        if (!r.prefix("$") || !r.prefix(name(type))) {
            return null;
        }
        long version = VERSION_10;
        if (r.prefix("$v=")) {
            version = r.decimal();
            if (version < 0) {
                return null;
            }
        }
        if (!r.prefix("$m=")) {
            return null;
        }
        long memory = r.decimal();
        if (memory < 0 || !r.prefix(",t=")) {
            return null;
        }
        long time = r.decimal();
        if (time < 0 || !r.prefix(",p=")) {
            return null;
        }
        long lanes = r.decimal();
        if (lanes < 0 || !r.prefix("$")) {
            return null;
        }
        byte[] salt = r.base64();
        if (salt == null || !r.prefix("$")) {
            return null;
        }
        byte[] out = r.base64();
        if (out == null || r.at != length || invalid(memory, time, lanes, salt.length, out.length) != null) {
            return null;
        }
        return new Decoded(version, memory, time, lanes, salt, out);
    }

    /** validate_inputs' checks of the costs and lengths; the error message, or null when they are valid. */
    private static String invalid(long memory, long time, long lanes, int saltLength, int outLength) {
        if (outLength < 4) {
            return "Output is too short";
        } else if (saltLength < 8) {
            return "Salt is too short";
        } else if (memory < 2 * SYNC_POINTS || memory < 8 * lanes) {
            return "Memory cost is too small";
        } else if (time < 1) {
            return "Time cost is too small";
        } else if (lanes < 1) {
            return "Too few lanes";
        } else if (lanes > 0xFFFFFF) {
            return "Too many lanes";
        }
        return null;
    }

    // ------------------------------------------------------------------ the hash

    /** argon2_ctx: the outLength-byte hash. */
    static byte[] hash(int type, long version, long timeCost, long memoryCost, long lanes, byte[] password,
                       byte[] salt, int outLength) throws Refused {
        String refused = invalid(memoryCost, timeCost, lanes, salt.length, outLength);
        if (refused != null) {
            throw new Refused(refused);
        }
        int laneCount = (int) lanes;
        long segment = memoryCost / (lanes * SYNC_POINTS);
        long blocks = segment * lanes * SYNC_POINTS;
        long[] memory;
        try {
            memory = new long[Math.toIntExact(blocks * BLOCK_WORDS)];
        } catch (ArithmeticException | OutOfMemoryError tooLarge) {
            throw new Refused("Memory allocation error");
        }
        Instance instance = new Instance(type, (int) version, timeCost, laneCount, (int) segment, (int) blocks, memory);
        byte[] h0 = initialHash(type, version, timeCost, memoryCost, lanes, password, salt, outLength);
        instance.fillFirstBlocks(h0);
        for (long pass = 0; pass < timeCost; pass++) {
            for (int slice = 0; slice < SYNC_POINTS; slice++) {
                for (int lane = 0; lane < laneCount; lane++) {
                    instance.fillSegment(pass, lane, slice);
                }
            }
        }
        return instance.finish(outLength);
    }

    /** initial_hash: H0 over the parameters, the password and the salt (no secret, no associated data). */
    private static byte[] initialHash(int type, long version, long timeCost, long memoryCost, long lanes,
                                      byte[] password, byte[] salt, int outLength) {
        Blake2b h = new Blake2b(64);
        h.int32(lanes).int32(outLength).int32(memoryCost).int32(timeCost).int32(version).int32(type);
        h.int32(password.length).update(password, 0, password.length);
        h.int32(salt.length).update(salt, 0, salt.length);
        h.int32(0).int32(0);
        return h.digest();
    }

    /** blake2b_long, H': a hash of any length, chained BLAKE2b-512s past 64 bytes. */
    static byte[] longHash(int outLength, byte[] in) {
        if (outLength <= 64) {
            return new Blake2b(outLength).int32(outLength).update(in, 0, in.length).digest();
        }
        byte[] out = new byte[outLength];
        byte[] v = new Blake2b(64).int32(outLength).update(in, 0, in.length).digest();
        System.arraycopy(v, 0, out, 0, 32);
        int at = 32;
        int toProduce = outLength - 32;
        while (toProduce > 64) {
            v = new Blake2b(64).update(v, 0, 64).digest();
            System.arraycopy(v, 0, out, at, 32);
            at += 32;
            toProduce -= 32;
        }
        v = new Blake2b(toProduce).update(v, 0, 64).digest();
        System.arraycopy(v, 0, out, at, toProduce);
        return out;
    }

    /** argon2_instance_t: the memory (blocks of 128 words, lane after lane) and the fill. */
    private static final class Instance {
        final int type;
        final int version;
        final long passes;
        final int lanes;
        final int segmentLength;
        final int laneLength;
        final int memoryBlocks;
        final long[] memory;
        final long[] r = new long[BLOCK_WORDS];
        final long[] tmp = new long[BLOCK_WORDS];
        final long[] zero = new long[BLOCK_WORDS];
        final long[] input = new long[BLOCK_WORDS];
        final long[] address = new long[BLOCK_WORDS];

        Instance(int type, int version, long passes, int lanes, int segmentLength, int memoryBlocks, long[] memory) {
            this.type = type;
            this.version = version;
            this.passes = passes;
            this.lanes = lanes;
            this.segmentLength = segmentLength;
            this.laneLength = segmentLength * SYNC_POINTS;
            this.memoryBlocks = memoryBlocks;
            this.memory = memory;
        }

        /** fill_first_blocks: blocks 0 and 1 of each lane from H0. */
        void fillFirstBlocks(byte[] h0) {
            byte[] seed = Arrays.copyOf(h0, 72);
            for (int lane = 0; lane < lanes; lane++) {
                for (int i = 0; i < 2; i++) {
                    store32(seed, 64, i);
                    store32(seed, 68, lane);
                    byte[] block = longHash(1024, seed);
                    int base = (lane * laneLength + i) * BLOCK_WORDS;
                    for (int w = 0; w < BLOCK_WORDS; w++) {
                        memory[base + w] = load64(block, w * 8);
                    }
                }
            }
        }

        /** next_addresses: the next block of argon2i's pseudo-random reference positions. */
        private void nextAddresses() {
            input[6]++;
            fillBlock(zero, 0, input, 0, address, 0, false);
            fillBlock(zero, 0, address, 0, address, 0, false);
        }

        /** fill_segment. */
        void fillSegment(long pass, int lane, int slice) {
            boolean independent = type == ARGON2_I || pass == 0 && slice < SYNC_POINTS / 2;
            if (independent) {
                Arrays.fill(input, 0);
                input[0] = pass;
                input[1] = lane;
                input[2] = slice;
                input[3] = memoryBlocks;
                input[4] = passes;
                input[5] = type;
            }
            int start = 0;
            if (pass == 0 && slice == 0) {
                start = 2;
                if (independent) {
                    nextAddresses();
                }
            }
            int current = lane * laneLength + slice * segmentLength + start;
            int previous = current % laneLength == 0 ? current + laneLength - 1 : current - 1;
            for (int i = start; i < segmentLength; i++, current++, previous++) {
                if (current % laneLength == 1) {
                    previous = current - 1;
                }
                long pseudoRandom;
                if (independent) {
                    if (i % BLOCK_WORDS == 0) {
                        nextAddresses();
                    }
                    pseudoRandom = address[i % BLOCK_WORDS];
                } else {
                    pseudoRandom = memory[previous * BLOCK_WORDS];
                }
                int refLane = (int) Long.remainderUnsigned(pseudoRandom >>> 32, lanes);
                if (pass == 0 && slice == 0) {
                    refLane = lane;
                }
                long refIndex = indexAlpha(pass, slice, i, pseudoRandom & 0xFFFFFFFFL, refLane == lane);
                int ref = (int) (laneLength * (long) refLane + refIndex);
                boolean xor = version != VERSION_10 && pass != 0;
                fillBlock(memory, previous * BLOCK_WORDS, memory, ref * BLOCK_WORDS, memory, current * BLOCK_WORDS,
                        xor);
            }
        }

        /** index_alpha: the reference block's position in its lane. */
        private long indexAlpha(long pass, int slice, int index, long pseudoRandom, boolean sameLane) {
            long area;
            if (pass == 0) {
                if (slice == 0) {
                    area = index - 1;
                } else if (sameLane) {
                    area = (long) slice * segmentLength + index - 1;
                } else {
                    area = (long) slice * segmentLength + (index == 0 ? -1 : 0);
                }
            } else if (sameLane) {
                area = laneLength - segmentLength + index - 1;
            } else {
                area = laneLength - segmentLength + (index == 0 ? -1 : 0);
            }
            area &= 0xFFFFFFFFL;
            long relative = pseudoRandom * pseudoRandom >>> 32;
            relative = area - 1 - (area * relative >>> 32);
            long startPosition = pass == 0 || slice == SYNC_POINTS - 1 ? 0 : (long) (slice + 1) * segmentLength;
            return Long.remainderUnsigned(startPosition + relative, laneLength);
        }

        /** fill_block: next = G(prev ^ ref) (XORed over next's old value when xor). */
        void fillBlock(long[] prevMem, int prev, long[] refMem, int ref, long[] nextMem, int next, boolean xor) {
            for (int i = 0; i < BLOCK_WORDS; i++) {
                r[i] = refMem[ref + i] ^ prevMem[prev + i];
                tmp[i] = xor ? r[i] ^ nextMem[next + i] : r[i];
            }
            for (int i = 0; i < 8; i++) {
                int b = 16 * i;
                round(b, b + 1, b + 2, b + 3, b + 4, b + 5, b + 6, b + 7, b + 8, b + 9, b + 10, b + 11, b + 12, b + 13,
                        b + 14, b + 15);
            }
            for (int i = 0; i < 8; i++) {
                int b = 2 * i;
                round(b, b + 1, b + 16, b + 17, b + 32, b + 33, b + 48, b + 49, b + 64, b + 65, b + 80, b + 81, b + 96,
                        b + 97, b + 112, b + 113);
            }
            for (int i = 0; i < BLOCK_WORDS; i++) {
                nextMem[next + i] = tmp[i] ^ r[i];
            }
        }

        /** BLAKE2_ROUND_NOMSG over sixteen words of r. */
        private void round(int v0, int v1, int v2, int v3, int v4, int v5, int v6, int v7, int v8, int v9, int v10,
                           int v11, int v12, int v13, int v14, int v15) {
            g(v0, v4, v8, v12);
            g(v1, v5, v9, v13);
            g(v2, v6, v10, v14);
            g(v3, v7, v11, v15);
            g(v0, v5, v10, v15);
            g(v1, v6, v11, v12);
            g(v2, v7, v8, v13);
            g(v3, v4, v9, v14);
        }

        /** fBlaMka's G. */
        private void g(int a, int b, int c, int d) {
            long[] v = r;
            v[a] = blaMka(v[a], v[b]);
            v[d] = Long.rotateRight(v[d] ^ v[a], 32);
            v[c] = blaMka(v[c], v[d]);
            v[b] = Long.rotateRight(v[b] ^ v[c], 24);
            v[a] = blaMka(v[a], v[b]);
            v[d] = Long.rotateRight(v[d] ^ v[a], 16);
            v[c] = blaMka(v[c], v[d]);
            v[b] = Long.rotateRight(v[b] ^ v[c], 63);
        }

        private static long blaMka(long x, long y) {
            return x + y + 2 * (x & 0xFFFFFFFFL) * (y & 0xFFFFFFFFL);
        }

        /** finalize: H' over the XOR of each lane's last block. */
        byte[] finish(int outLength) {
            long[] last = new long[BLOCK_WORDS];
            for (int lane = 0; lane < lanes; lane++) {
                int base = (lane * laneLength + laneLength - 1) * BLOCK_WORDS;
                for (int w = 0; w < BLOCK_WORDS; w++) {
                    last[w] ^= memory[base + w];
                }
            }
            byte[] block = new byte[1024];
            for (int w = 0; w < BLOCK_WORDS; w++) {
                store64(block, w * 8, last[w]);
            }
            return longHash(outLength, block);
        }
    }

    private static void store32(byte[] b, int at, long v) {
        for (int i = 0; i < 4; i++) {
            b[at + i] = (byte) (v >>> (8 * i));
        }
    }

    private static void store64(byte[] b, int at, long v) {
        for (int i = 0; i < 8; i++) {
            b[at + i] = (byte) (v >>> (8 * i));
        }
    }

    private static long load64(byte[] b, int at) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[at + i] & 0xFF);
        }
        return v;
    }

    /** BLAKE2b (RFC 7693), unkeyed, of a digest length of 1 to 64 bytes. */
    private static final class Blake2b {
        private static final long[] IV = {0x6a09e667f3bcc908L, 0xbb67ae8584caa73bL, 0x3c6ef372fe94f82bL,
            0xa54ff53a5f1d36f1L, 0x510e527fade682d1L, 0x9b05688c2b3e6c1fL, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L};
        private static final byte[] SIGMA = {
            0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
            14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3,
            11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4,
            7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8,
            9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13,
            2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9,
            12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11,
            13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10,
            6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5,
            10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0,
        };

        private final long[] h = IV.clone();
        private final byte[] buffer = new byte[128];
        private int filled;
        private long counter;
        private final int digestLength;
        private final long[] v = new long[16];
        private final long[] m = new long[16];

        Blake2b(int digestLength) {
            this.digestLength = digestLength;
            h[0] ^= 0x01010000L ^ digestLength;
        }

        Blake2b int32(long value) {
            byte[] b = new byte[4];
            store32(b, 0, value);
            return update(b, 0, 4);
        }

        Blake2b update(byte[] in, int offset, int length) {
            for (int i = 0; i < length; i++) {
                if (filled == 128) {
                    counter += 128;
                    compress(false);
                    filled = 0;
                }
                buffer[filled++] = in[offset + i];
            }
            return this;
        }

        byte[] digest() {
            counter += filled;
            Arrays.fill(buffer, filled, 128, (byte) 0);
            compress(true);
            byte[] all = new byte[64];
            for (int i = 0; i < 8; i++) {
                store64(all, i * 8, h[i]);
            }
            return Arrays.copyOf(all, digestLength);
        }

        private void compress(boolean last) {
            for (int i = 0; i < 16; i++) {
                m[i] = load64(buffer, i * 8);
            }
            System.arraycopy(h, 0, v, 0, 8);
            System.arraycopy(IV, 0, v, 8, 8);
            v[12] ^= counter;
            if (last) {
                v[14] = ~v[14];
            }
            for (int round = 0; round < 12; round++) {
                int s = (round % 10) * 16;
                mix(0, 4, 8, 12, m[SIGMA[s]], m[SIGMA[s + 1]]);
                mix(1, 5, 9, 13, m[SIGMA[s + 2]], m[SIGMA[s + 3]]);
                mix(2, 6, 10, 14, m[SIGMA[s + 4]], m[SIGMA[s + 5]]);
                mix(3, 7, 11, 15, m[SIGMA[s + 6]], m[SIGMA[s + 7]]);
                mix(0, 5, 10, 15, m[SIGMA[s + 8]], m[SIGMA[s + 9]]);
                mix(1, 6, 11, 12, m[SIGMA[s + 10]], m[SIGMA[s + 11]]);
                mix(2, 7, 8, 13, m[SIGMA[s + 12]], m[SIGMA[s + 13]]);
                mix(3, 4, 9, 14, m[SIGMA[s + 14]], m[SIGMA[s + 15]]);
            }
            for (int i = 0; i < 8; i++) {
                h[i] ^= v[i] ^ v[i + 8];
            }
        }

        private void mix(int a, int b, int c, int d, long x, long y) {
            v[a] = v[a] + v[b] + x;
            v[d] = Long.rotateRight(v[d] ^ v[a], 32);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 24);
            v[a] = v[a] + v[b] + y;
            v[d] = Long.rotateRight(v[d] ^ v[a], 16);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 63);
        }
    }
}
