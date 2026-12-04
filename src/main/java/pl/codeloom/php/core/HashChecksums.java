package pl.codeloom.php.core;

import java.util.zip.Adler32;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

/**
 * The non-cryptographic digests ext/hash adds beside JCA: PHP's {@code crc32} is bzip2's non-reflected
 * polynomial, {@code crc32b} and {@code crc32c} and {@code adler32} are the java.util.zip ones, and the FNV
 * family is the public-domain FNV-1 / FNV-1a mix. Every digest is big-endian, which is how ext/hash prints it.
 */
final class HashChecksums {
    private HashChecksums() {
    }

    private static final int[] CRC32_BZIP = bzipTable();

    private static int[] bzipTable() {
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int crc = i << 24;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
            }
            table[i] = crc;
        }
        return table;
    }

    /** ITU-T V.42 / bzip2 CRC, PHP's {@code crc32} (not the reflected {@code crc32()} builtin). */
    static byte[] crc32(byte[] data, int length) {
        int crc = 0xFFFFFFFF;
        int[] table = CRC32_BZIP;
        for (int i = 0; i < length; i++) {
            crc = table[((crc >>> 24) ^ data[i]) & 0xFF] ^ (crc << 8);
        }
        // ext/hash writes this CRC little-endian (the bzip2 register), unlike crc32b
        int value = crc ^ 0xFFFFFFFF;
        return new byte[] {(byte) value, (byte) (value >>> 8), (byte) (value >>> 16), (byte) (value >>> 24)};
    }

    /** PKZIP / PHP {@code crc32b}, the same polynomial as {@code crc32()}. */
    static byte[] crc32b(byte[] data, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, length);
        return be32((int) crc.getValue());
    }

    /** Castagnoli CRC, PHP's {@code crc32c}. */
    static byte[] crc32c(byte[] data, int length) {
        CRC32C crc = new CRC32C();
        crc.update(data, 0, length);
        return be32((int) crc.getValue());
    }

    static byte[] adler32(byte[] data, int length) {
        Adler32 adler = new Adler32();
        adler.update(data, 0, length);
        return be32((int) adler.getValue());
    }

    static byte[] fnv32(byte[] data, int length, boolean alternate) {
        long hash = 0x811c9dc5L;
        for (int i = 0; i < length; i++) {
            int b = data[i] & 0xFF;
            if (alternate) {
                hash ^= b;
                hash = (hash * 0x01000193L) & 0xFFFFFFFFL;
            } else {
                hash = (hash * 0x01000193L) & 0xFFFFFFFFL;
                hash ^= b;
            }
        }
        return be32((int) hash);
    }

    static byte[] fnv64(byte[] data, int length, boolean alternate) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < length; i++) {
            int b = data[i] & 0xFF;
            if (alternate) {
                hash ^= b;
                hash *= 0x100000001b3L;
            } else {
                hash *= 0x100000001b3L;
                hash ^= b;
            }
        }
        return be64(hash);
    }

    private static byte[] be32(int value) {
        return new byte[] {(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    private static byte[] be64(long value) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) value;
            value >>>= 8;
        }
        return out;
    }
}
