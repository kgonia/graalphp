package pl.codeloom.php.core;

import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * One z_stream of zlib's inflate as PHP drives it, over java.util.zip's Inflater (zlib's inflate itself, window 15).
 * The Inflater decodes raw deflate and the zlib wrapper; the gzip wrapper (windowBits 31, and 47's gzip branch) is
 * zlib 1.3.1's HEAD..HCRC and CHECK/LENGTH states here, around a raw Inflater for the body. Each {@link #inflate} is
 * one inflate() call: the same input consumed, output written and status returned (Z_BUF_ERROR when nothing moved or
 * under Z_FINISH, Z_NEED_DICT without counting the call's input in total_in). The Inflater's native memory is freed
 * by {@link #close}.
 */
public final class ZlibInflate implements AutoCloseable {
    public static final int OK = 0, STREAM_END = 1, NEED_DICT = 2, DATA_ERROR = -3, BUF_ERROR = -5;
    public static final int FINISH = 4;

    // zlib's inflate modes for the gzip wrapper
    private static final int HEAD = 0, FLAGS = 1, TIME = 2, OS = 3, EXLEN = 4, EXTRA = 5, NAME = 6, COMMENT = 7,
            HCRC = 8, BODY = 9, CHECK = 10, LENGTH = 11, DONE = 12, BAD = 13;

    private final Inflater inflater;
    /** The gzip wrapper is decoded here (windowBits 31 or 47); otherwise the Inflater sees every byte. */
    private final boolean gzip;
    private int mode;
    private long hold;
    private int bits;
    private int flags;
    private int length;
    /** The header's CRC (FHCRC), then the data's. */
    private final CRC32 crc;
    private long totalIn;
    // next_in/avail_in and next_out/avail_out
    private byte[] in = new byte[0];
    private int nextIn, availIn;
    private byte[] out;
    private int nextOut, availOut;

    private ZlibInflate(boolean raw, boolean gzip) {
        this.gzip = gzip;
        this.inflater = new Inflater(raw || gzip);
        this.crc = gzip ? new CRC32() : null;
    }

    /** inflateInit2 with windowBits -15 (raw), 15 (zlib) or 31 (gzip). */
    public static ZlibInflate raw() { return new ZlibInflate(true, false); }
    public static ZlibInflate zlib() { return new ZlibInflate(false, false); }
    public static ZlibInflate gzip() { return new ZlibInflate(false, true); }

    /**
     * windowBits 47 (detect): zlib takes the gzip wrapper when the stream starts 1f 8b, the zlib wrapper otherwise.
     * The first two bytes must be at hand (a whole one-shot input with its terminating NUL).
     */
    public static ZlibInflate detect(byte[] data, int offset, int length) {
        boolean gz = length >= 2 && (data[offset] & 0xff) == 0x1f && (data[offset + 1] & 0xff) == 0x8b;
        return gz ? gzip() : zlib();
    }

    public long totalIn() { return totalIn; }
    public int availIn() { return availIn; }
    public int availOut() { return availOut; }

    /** inflateSetDictionary: Z_OK, or Z_DATA_ERROR when it doesn't match the stream's dictionary id. */
    public int setDictionary(byte[] dictionary) {
        try {
            inflater.setDictionary(dictionary);
            return OK;
        } catch (IllegalArgumentException mismatch) {
            return DATA_ERROR;
        }
    }

    /** inflateReset. */
    public void reset() {
        inflater.reset();
        mode = HEAD;
        hold = 0;
        bits = 0;
        totalIn = 0;
        if (crc != null) crc.reset();
    }

    @Override
    public void close() {
        inflater.end();
    }

    /** Sets next_in/avail_in. */
    public void input(byte[] data, int offset, int length) {
        in = data;
        nextIn = offset;
        availIn = length;
    }

    /** Sets next_out/avail_out. */
    public void output(byte[] buffer, int offset, int length) {
        out = buffer;
        nextOut = offset;
        availOut = length;
    }

    public int nextOut() { return nextOut; }

    /** inflate(strm, flush) over next_in/avail_in and next_out/avail_out; returns zlib's status. */
    public int inflate(int flush) {
        int inLength = availIn, outLength = availOut;
        int ret = gzip ? gzipCall() : inflaterCall();
        if (ret == NEED_DICT) return ret;
        int consumed = inLength - availIn, produced = outLength - availOut;
        totalIn += consumed;
        if ((consumed == 0 && produced == 0 || flush == FINISH) && ret == OK) ret = BUF_ERROR;
        return ret;
    }

    /** One native inflate() call; Z_BUF_ERROR (no progress) comes back as Z_OK and is told apart by the caller. */
    private int inflaterCall() {
        inflater.setInput(in, nextIn, availIn);
        int before = inflater.getRemaining();
        int written;
        int ret;
        try {
            written = inflater.inflate(out, nextOut, availOut);
            ret = inflater.finished() ? STREAM_END : inflater.needsDictionary() ? NEED_DICT : OK;
        } catch (DataFormatException bad) {
            written = 0;
            ret = DATA_ERROR;
        }
        int used = before - inflater.getRemaining();
        nextIn += used;
        availIn -= used;
        nextOut += written;
        availOut -= written;
        return ret;
    }

    /** Pulls input bytes into hold until it has n bits (NEEDBITS); false when the input ran out first. */
    private boolean needBits(int n) {
        while (bits < n) {
            if (availIn == 0) return false;
            availIn--;
            hold += (long) (in[nextIn++] & 0xff) << bits;
            bits += 8;
        }
        return true;
    }

    private void initBits() {
        hold = 0;
        bits = 0;
    }

    private void crcHold(int bytes) {
        for (int i = 0; i < bytes; i++) crc.update((int) (hold >>> (8 * i)) & 0xff);
    }

    /** inflate() with wrap 6 (gzip, checked): zlib's header and trailer states around the raw body. */
    private int gzipCall() {
        for (;;) {
            switch (mode) {
                case HEAD:
                    if (!needBits(16)) return OK;
                    if (hold != 0x8b1f) {
                        mode = BAD;
                        break;
                    }
                    crc.reset();
                    crcHold(2);
                    initBits();
                    mode = FLAGS;
                    break;
                case FLAGS:
                    if (!needBits(16)) return OK;
                    flags = (int) hold;
                    if ((flags & 0xff) != 8 || (flags & 0xe000) != 0) {
                        mode = BAD;
                        break;
                    }
                    if ((flags & 0x0200) != 0) crcHold(2);
                    initBits();
                    mode = TIME;
                    break;
                case TIME:
                    if (!needBits(32)) return OK;
                    if ((flags & 0x0200) != 0) crcHold(4);
                    initBits();
                    mode = OS;
                    break;
                case OS:
                    if (!needBits(16)) return OK;
                    if ((flags & 0x0200) != 0) crcHold(2);
                    initBits();
                    mode = EXLEN;
                    break;
                case EXLEN:
                    if ((flags & 0x0400) != 0) {
                        if (!needBits(16)) return OK;
                        length = (int) hold;
                        if ((flags & 0x0200) != 0) crcHold(2);
                        initBits();
                    }
                    mode = EXTRA;
                    break;
                case EXTRA:
                    if ((flags & 0x0400) != 0) {
                        int copy = Math.min(length, availIn);
                        if (copy != 0) {
                            if ((flags & 0x0200) != 0) crc.update(in, nextIn, copy);
                            availIn -= copy;
                            nextIn += copy;
                            length -= copy;
                        }
                        if (length != 0) return OK;
                    }
                    length = 0;
                    mode = NAME;
                    break;
                case NAME:
                case COMMENT:
                    if ((flags & (mode == NAME ? 0x0800 : 0x1000)) != 0) {
                        if (availIn == 0) return OK;
                        int copy = 0;
                        int c;
                        do {
                            c = in[nextIn + copy++] & 0xff;
                        } while (c != 0 && copy < availIn);
                        if ((flags & 0x0200) != 0) crc.update(in, nextIn, copy);
                        availIn -= copy;
                        nextIn += copy;
                        if (c != 0) return OK;
                    }
                    mode = mode == NAME ? COMMENT : HCRC;
                    break;
                case HCRC:
                    if ((flags & 0x0200) != 0) {
                        if (!needBits(16)) return OK;
                        if (hold != (crc.getValue() & 0xffff)) {
                            mode = BAD;
                            break;
                        }
                        initBits();
                    }
                    crc.reset();
                    mode = BODY;
                    break;
                case BODY: {
                    int start = nextOut;
                    int ret = inflaterCall();
                    if (nextOut > start) crc.update(out, start, nextOut - start);
                    if (ret == DATA_ERROR) {
                        mode = BAD;
                        break;
                    }
                    if (ret != STREAM_END) return OK;
                    mode = CHECK;
                    break;
                }
                case CHECK:
                    if (!needBits(32)) return OK;
                    if (hold != crc.getValue()) {
                        mode = BAD;
                        break;
                    }
                    initBits();
                    mode = LENGTH;
                    break;
                case LENGTH:
                    if (!needBits(32)) return OK;
                    if (hold != ((inflater.getBytesWritten()) & 0xffffffffL)) {
                        mode = BAD;
                        break;
                    }
                    initBits();
                    mode = DONE;
                    break;
                case DONE:
                    return STREAM_END;
                default:
                    return DATA_ERROR;
            }
        }
    }
}
