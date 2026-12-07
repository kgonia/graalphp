package pl.codeloom.php.core;

import java.util.zip.Adler32;
import java.util.zip.CRC32;
import java.util.zip.Checksum;

/**
 * zlib 1.3.1's deflate (deflate.c and trees.c, without LIT_MEM, gzhead or deflateParams): the compressor PHP links.
 * java.util.zip's Deflater can't be used: it fixes memLevel at 8 where PHP's one-shot encoders pass 9 (MAX_MEM_LEVEL),
 * and it has no gzip wrapper, no Z_PARTIAL_FLUSH and no Z_BLOCK; a different memLevel changes the bytes. The port keeps
 * zlib's buffers and their sizes (the window, pending_buf and the symbol buffer), since the stored blocks and the block
 * boundaries depend on them and on avail_out. One instance is one z_stream; not thread-safe.
 */
public final class ZlibDeflate {
    public static final int NO_FLUSH = 0, PARTIAL_FLUSH = 1, SYNC_FLUSH = 2, FULL_FLUSH = 3, FINISH = 4, BLOCK = 5;
    public static final int OK = 0, STREAM_END = 1, STREAM_ERROR = -2, BUF_ERROR = -5;
    public static final int FILTERED = 1, HUFFMAN_ONLY = 2, RLE = 3, FIXED = 4;

    private static final int MIN_MATCH = 3, MAX_MATCH = 258, MIN_LOOKAHEAD = MAX_MATCH + MIN_MATCH + 1;
    private static final int WIN_INIT = MAX_MATCH, MAX_STORED = 65535, TOO_FAR = 4096, PRESET_DICT = 0x20;
    private static final int LENGTH_CODES = 29, LITERALS = 256, L_CODES = LITERALS + 1 + LENGTH_CODES, D_CODES = 30;
    private static final int BL_CODES = 19, HEAP_SIZE = 2 * L_CODES + 1, MAX_BITS = 15, MAX_BL_BITS = 7;
    private static final int END_BLOCK = 256, REP_3_6 = 16, REPZ_3_10 = 17, REPZ_11_138 = 18;
    private static final int STORED_BLOCK = 0, STATIC_TREES = 1, DYN_TREES = 2;
    private static final int INIT_STATE = 42, GZIP_STATE = 57, BUSY_STATE = 113, FINISH_STATE = 666;
    private static final int NEED_MORE = 0, BLOCK_DONE = 1, FINISH_STARTED = 2, FINISH_DONE = 3;
    /** OS_CODE of a Unix build (zutil.h), the gzip header's OS byte. */
    private static final int OS_CODE = 3;

    // configuration_table: good_length, max_lazy, nice_length, max_chain per level
    private static final int[] GOOD = {0, 4, 4, 4, 4, 8, 8, 8, 32, 32};
    private static final int[] LAZY = {0, 4, 5, 6, 4, 16, 16, 32, 128, 258};
    private static final int[] NICE = {0, 8, 16, 32, 16, 32, 128, 128, 258, 258};
    private static final int[] CHAIN = {0, 4, 8, 32, 16, 32, 128, 256, 1024, 4096};

    private static final int[] EXTRA_LBITS = {0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4,
        5, 5, 5, 5, 0};
    private static final int[] EXTRA_DBITS = {0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10,
        11, 11, 12, 12, 13, 13};
    private static final int[] EXTRA_BLBITS = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 3, 7};
    private static final int[] BL_ORDER = {16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15};

    // tr_static_init's tables (trees.h)
    private static final int[] LENGTH_CODE = new int[MAX_MATCH - MIN_MATCH + 1];
    private static final int[] DIST_CODE = new int[512];
    private static final int[] BASE_LENGTH = new int[LENGTH_CODES];
    private static final int[] BASE_DIST = new int[D_CODES];
    private static final int[] STATIC_LTREE_CODE = new int[L_CODES + 2];
    private static final int[] STATIC_LTREE_LEN = new int[L_CODES + 2];
    private static final int[] STATIC_DTREE_CODE = new int[D_CODES];
    private static final int[] STATIC_DTREE_LEN = new int[D_CODES];

    static {
        staticInit();
    }

    /** tr_static_init. */
    private static void staticInit() {
        int length = 0;
        int code;
        for (code = 0; code < LENGTH_CODES - 1; code++) {
            BASE_LENGTH[code] = length;
            for (int n = 0; n < (1 << EXTRA_LBITS[code]); n++) {
                LENGTH_CODE[length++] = code;
            }
        }
        LENGTH_CODE[length - 1] = code;
        int dist = 0;
        for (code = 0; code < 16; code++) {
            BASE_DIST[code] = dist;
            for (int n = 0; n < (1 << EXTRA_DBITS[code]); n++) {
                DIST_CODE[dist++] = code;
            }
        }
        dist >>= 7;
        for (; code < D_CODES; code++) {
            BASE_DIST[code] = dist << 7;
            for (int n = 0; n < (1 << (EXTRA_DBITS[code] - 7)); n++) {
                DIST_CODE[256 + dist++] = code;
            }
        }
        int[] blCount = new int[MAX_BITS + 1];
        int n = 0;
        while (n <= 143) { STATIC_LTREE_LEN[n++] = 8; blCount[8]++; }
        while (n <= 255) { STATIC_LTREE_LEN[n++] = 9; blCount[9]++; }
        while (n <= 279) { STATIC_LTREE_LEN[n++] = 7; blCount[7]++; }
        while (n <= 287) { STATIC_LTREE_LEN[n++] = 8; blCount[8]++; }
        genCodes(STATIC_LTREE_CODE, STATIC_LTREE_LEN, L_CODES + 1, blCount);
        for (n = 0; n < D_CODES; n++) {
            STATIC_DTREE_LEN[n] = 5;
            STATIC_DTREE_CODE[n] = biReverse(n, 5);
        }
    }

    // ------------------------------------------------------------------ z_stream

    private byte[] input = new byte[0];
    private int nextIn, availIn;
    private byte[] output;
    private int nextOut, availOut;
    private long totalIn, totalOut;
    /** strm->adler: Adler-32 for the zlib wrapper, CRC-32 for gzip, none for raw. */
    private final Checksum check;

    // ------------------------------------------------------------------ deflate_state

    private int status, wrap, lastFlush, level, strategy;
    private final int wBits, wSize, wMask, hashSize, hashMask, hashShift, litBufsize, pendingBufSize, symEnd;
    private final int windowSize;
    private final byte[] window;
    private final char[] prev, head;
    private final byte[] pendingBuf;
    private int pending, pendingOut;
    /** sym_buf: where the symbol buffer starts in pending_buf, which it shares as in zlib. */
    private final int symBuf;
    private int symNext;
    private int insH, strstart, matchLength, prevMatch, matchStart, lookahead, prevLength, insert, highWater;
    private long blockStart;
    private boolean matchAvailable;
    private int maxChainLength, maxLazyMatch, goodMatch, niceMatch;

    // trees: ct_data's unions as two arrays, freq/code and dad/len
    private final int[] dynLtreeFc = new int[HEAP_SIZE], dynLtreeDl = new int[HEAP_SIZE];
    private final int[] dynDtreeFc = new int[2 * D_CODES + 1], dynDtreeDl = new int[2 * D_CODES + 1];
    private final int[] blTreeFc = new int[2 * BL_CODES + 1], blTreeDl = new int[2 * BL_CODES + 1];
    private int lMaxCode, dMaxCode;
    private final int[] blCount = new int[MAX_BITS + 1];
    private final int[] heap = new int[2 * L_CODES + 1];
    private int heapLen, heapMax;
    private final int[] depth = new int[2 * L_CODES + 1];
    private long optLen, staticLen;
    private int biBuf, biValid;

    private ZlibDeflate(int level, int wrap, int windowBits, int memLevel, int strategy, long totalInput) {
        this.wrap = wrap;
        this.check = wrap == 1 ? new Adler32() : wrap == 2 ? new CRC32() : null;
        wBits = windowBits;
        wSize = 1 << wBits;
        wMask = wSize - 1;
        int hashBits = memLevel + 7;
        hashSize = 1 << hashBits;
        hashMask = hashSize - 1;
        hashShift = (hashBits + MIN_MATCH - 1) / MIN_MATCH;
        // with the whole input known, nothing past its end + WIN_INIT is ever written or read
        long used = totalInput < 0 ? Long.MAX_VALUE : totalInput + 2L * MAX_MATCH;
        window = new byte[(int) Math.min(wSize * 2L, used)];
        prev = new char[(int) Math.min(wSize, used)];
        head = new char[hashSize];
        litBufsize = 1 << (memLevel + 6);
        pendingBufSize = litBufsize * 4;
        // pending never holds more than the stream's whole output (deflateBound's stored-block bound plus slack) and
        // fewer than lit_bufsize - 1 symbols never fill sym_buf: a small known input needs only that much of it
        long pendingNeed = totalInput < 0 ? Long.MAX_VALUE
                : totalInput + (totalInput >> 5) + (totalInput >> 7) + (totalInput >> 11) + 128;
        if (totalInput >= 0 && totalInput < litBufsize - 1 && pendingNeed + 3 * (totalInput + 1) < pendingBufSize) {
            symBuf = (int) pendingNeed;
            pendingBuf = new byte[(int) (pendingNeed + 3 * (totalInput + 1))];
        } else {
            symBuf = litBufsize;
            pendingBuf = new byte[pendingBufSize];
        }
        symEnd = (litBufsize - 1) * 3;
        windowSize = 2 * wSize;
        this.level = level;
        this.strategy = strategy;
        resetKeep();
    }

    /**
     * deflateInit2 with Z_DEFLATED: null where zlib returns Z_STREAM_ERROR (a level, window, memLevel or strategy out of
     * range, or a window of 8 for raw or gzip).
     */
    public static ZlibDeflate init(int level, int windowBits, int memLevel, int strategy) {
        return init(level, windowBits, memLevel, strategy, -1);
    }

    /**
     * {@link #init(int, int, int, int)} for a stream whose whole input is totalInput bytes (-1: unknown), given in one
     * {@link #input} call: the window, prev and pending arrays are cut to what that input can reach (the same output).
     */
    public static ZlibDeflate init(int level, int windowBits, int memLevel, int strategy, long totalInput) {
        int wrap = 1;
        if (level == -1) level = 6;
        if (windowBits < 0) {
            wrap = 0;
            if (windowBits < -15) return null;
            windowBits = -windowBits;
        } else if (windowBits > 15) {
            wrap = 2;
            windowBits -= 16;
        }
        if (memLevel < 1 || memLevel > 9 || windowBits < 8 || windowBits > 15 || level < 0 || level > 9
                || strategy < 0 || strategy > FIXED || windowBits == 8 && wrap != 1) {
            return null;
        }
        if (windowBits == 8) windowBits = 9;
        return new ZlibDeflate(level, wrap, windowBits, memLevel, strategy, totalInput);
    }

    /** Sets next_in/avail_in. */
    public void input(byte[] data, int offset, int length) {
        input = data;
        nextIn = offset;
        availIn = length;
    }

    /** Sets next_out/avail_out. */
    public void output(byte[] buffer, int offset, int length) {
        output = buffer;
        nextOut = offset;
        availOut = length;
    }

    public int availIn() { return availIn; }
    public int availOut() { return availOut; }
    public int nextOut() { return nextOut; }
    public long totalOut() { return totalOut; }

    // ------------------------------------------------------------------ deflate.c

    private void clearHash() {
        java.util.Arrays.fill(head, (char) 0);
    }

    private void slideHash() {
        int wsize = wSize;
        for (int n = 0; n < hashSize; n++) {
            int m = head[n];
            head[n] = (char) (m >= wsize ? m - wsize : 0);
        }
        for (int n = 0; n < wsize; n++) {
            int m = prev[n];
            prev[n] = (char) (m >= wsize ? m - wsize : 0);
        }
    }

    private int readBuf(byte[] buf, int offset, int size) {
        int len = Math.min(availIn, size);
        if (len == 0) return 0;
        availIn -= len;
        System.arraycopy(input, nextIn, buf, offset, len);
        if (wrap == 1 || wrap == 2) check.update(buf, offset, len);
        nextIn += len;
        totalIn += len;
        return len;
    }

    private void fillWindow() {
        int wsize = wSize;
        do {
            int more = windowSize - lookahead - strstart;
            if (strstart >= wsize + wsize - MIN_LOOKAHEAD) {
                System.arraycopy(window, wsize, window, 0, wsize - more);
                matchStart -= wsize;
                strstart -= wsize;
                blockStart -= wsize;
                if (insert > strstart) insert = strstart;
                slideHash();
                more += wsize;
            }
            if (availIn == 0) break;
            int n = readBuf(window, strstart + lookahead, more);
            lookahead += n;
            if (lookahead + insert >= MIN_MATCH) {
                int str = strstart - insert;
                insH = window[str] & 0xff;
                insH = ((insH << hashShift) ^ (window[str + 1] & 0xff)) & hashMask;
                while (insert != 0) {
                    insH = ((insH << hashShift) ^ (window[str + MIN_MATCH - 1] & 0xff)) & hashMask;
                    prev[str & wMask] = head[insH];
                    head[insH] = (char) str;
                    str++;
                    insert--;
                    if (lookahead + insert < MIN_MATCH) break;
                }
            }
        } while (lookahead < MIN_LOOKAHEAD && availIn != 0);
        if (highWater < windowSize) {
            int curr = strstart + lookahead;
            if (highWater < curr) {
                int init = Math.min(windowSize - curr, WIN_INIT);
                java.util.Arrays.fill(window, curr, curr + init, (byte) 0);
                highWater = curr + init;
            } else if (highWater < curr + WIN_INIT) {
                int init = Math.min(curr + WIN_INIT - highWater, windowSize - highWater);
                java.util.Arrays.fill(window, highWater, highWater + init, (byte) 0);
                highWater += init;
            }
        }
    }

    /** deflateSetDictionary: Z_STREAM_ERROR for gzip or once the zlib header is out. */
    public int setDictionary(byte[] dictionary) {
        int saved = wrap;
        if (saved == 2 || saved == 1 && status != INIT_STATE || lookahead != 0) return STREAM_ERROR;
        int offset = 0;
        int dictLength = dictionary.length;
        if (saved == 1) check.update(dictionary, 0, dictLength);
        wrap = 0;
        if (dictLength >= wSize) {
            if (saved == 0) {
                clearHash();
                strstart = 0;
                blockStart = 0;
                insert = 0;
            }
            offset = dictLength - wSize;
            dictLength = wSize;
        }
        byte[] savedInput = input;
        int savedNext = nextIn, savedAvail = availIn;
        input(dictionary, offset, dictLength);
        fillWindow();
        while (lookahead >= MIN_MATCH) {
            int str = strstart;
            int n = lookahead - (MIN_MATCH - 1);
            do {
                insH = ((insH << hashShift) ^ (window[str + MIN_MATCH - 1] & 0xff)) & hashMask;
                prev[str & wMask] = head[insH];
                head[insH] = (char) str;
                str++;
            } while (--n != 0);
            strstart = str;
            lookahead = MIN_MATCH - 1;
            fillWindow();
        }
        strstart += lookahead;
        blockStart = strstart;
        insert = lookahead;
        lookahead = 0;
        matchLength = prevLength = MIN_MATCH - 1;
        matchAvailable = false;
        // total_in keeps the dictionary's bytes read_buf counted, as in zlib
        input(savedInput, savedNext, savedAvail);
        wrap = saved;
        return OK;
    }

    /** deflateReset. */
    public void reset() {
        resetKeep();
        clearHash();
    }

    /** deflateReset but CLEAR_HASH (a new state's head is all zero already). */
    private void resetKeep() {
        totalIn = totalOut = 0;
        pending = 0;
        pendingOut = 0;
        if (wrap < 0) wrap = -wrap;
        status = wrap == 2 ? GZIP_STATE : INIT_STATE;
        if (check != null) check.reset();
        lastFlush = -2;
        trInit();
        maxLazyMatch = LAZY[level];
        goodMatch = GOOD[level];
        niceMatch = NICE[level];
        maxChainLength = CHAIN[level];
        strstart = 0;
        blockStart = 0;
        lookahead = 0;
        insert = 0;
        matchLength = prevLength = MIN_MATCH - 1;
        matchAvailable = false;
        insH = 0;
    }

    private void putByte(int c) {
        pendingBuf[pending++] = (byte) c;
    }

    private void putShortMsb(int b) {
        putByte(b >> 8);
        putByte(b & 0xff);
    }

    private void flushPending() {
        biFlush();
        int len = Math.min(pending, availOut);
        if (len == 0) return;
        System.arraycopy(pendingBuf, pendingOut, output, nextOut, len);
        nextOut += len;
        pendingOut += len;
        totalOut += len;
        availOut -= len;
        pending -= len;
        if (pending == 0) pendingOut = 0;
    }

    private static int rank(int f) {
        return f * 2 - (f > 4 ? 9 : 0);
    }

    /** deflate(). */
    public int deflate(int flush) {
        if (flush > BLOCK || flush < 0) return STREAM_ERROR;
        if (status == FINISH_STATE && flush != FINISH) return STREAM_ERROR;
        if (availOut == 0) return BUF_ERROR;
        int oldFlush = lastFlush;
        lastFlush = flush;
        if (pending != 0) {
            flushPending();
            if (availOut == 0) {
                lastFlush = -1;
                return OK;
            }
        } else if (availIn == 0 && rank(flush) <= rank(oldFlush) && flush != FINISH) {
            return BUF_ERROR;
        }
        if (status == FINISH_STATE && availIn != 0) return BUF_ERROR;
        if (status == INIT_STATE && wrap == 0) status = BUSY_STATE;
        if (status == INIT_STATE) {
            int header = (8 + ((wBits - 8) << 4)) << 8;
            int levelFlags = strategy >= HUFFMAN_ONLY || level < 2 ? 0 : level < 6 ? 1 : level == 6 ? 2 : 3;
            header |= levelFlags << 6;
            if (strstart != 0) header |= PRESET_DICT;
            header += 31 - header % 31;
            putShortMsb(header);
            if (strstart != 0) {
                long adler = check.getValue();
                putShortMsb((int) (adler >>> 16));
                putShortMsb((int) (adler & 0xffff));
            }
            check.reset();
            status = BUSY_STATE;
            flushPending();
            if (pending != 0) {
                lastFlush = -1;
                return OK;
            }
        }
        if (status == GZIP_STATE) {
            check.reset();
            putByte(31);
            putByte(139);
            putByte(8);
            putByte(0);
            putByte(0);
            putByte(0);
            putByte(0);
            putByte(0);
            putByte(level == 9 ? 2 : strategy >= HUFFMAN_ONLY || level < 2 ? 4 : 0);
            putByte(OS_CODE);
            status = BUSY_STATE;
            flushPending();
            if (pending != 0) {
                lastFlush = -1;
                return OK;
            }
        }
        if (availIn != 0 || lookahead != 0 || flush != NO_FLUSH && status != FINISH_STATE) {
            int bstate = level == 0 ? deflateStored(flush) : strategy == HUFFMAN_ONLY ? deflateHuff(flush)
                    : strategy == RLE ? deflateRle(flush) : level <= 3 ? deflateFast(flush) : deflateSlow(flush);
            if (bstate == FINISH_STARTED || bstate == FINISH_DONE) status = FINISH_STATE;
            if (bstate == NEED_MORE || bstate == FINISH_STARTED) {
                if (availOut == 0) lastFlush = -1;
                return OK;
            }
            if (bstate == BLOCK_DONE) {
                if (flush == PARTIAL_FLUSH) {
                    trAlign();
                } else if (flush != BLOCK) {
                    trStoredBlock(-1, 0, 0);
                    if (flush == FULL_FLUSH) {
                        clearHash();
                        if (lookahead == 0) {
                            strstart = 0;
                            blockStart = 0;
                            insert = 0;
                        }
                    }
                }
                flushPending();
                if (availOut == 0) {
                    lastFlush = -1;
                    return OK;
                }
            }
        }
        if (flush != FINISH) return OK;
        if (wrap <= 0) return STREAM_END;
        long adler = check.getValue();
        if (wrap == 2) {
            putByte((int) adler);
            putByte((int) (adler >>> 8));
            putByte((int) (adler >>> 16));
            putByte((int) (adler >>> 24));
            putByte((int) totalIn);
            putByte((int) (totalIn >>> 8));
            putByte((int) (totalIn >>> 16));
            putByte((int) (totalIn >>> 24));
        } else {
            putShortMsb((int) (adler >>> 16));
            putShortMsb((int) (adler & 0xffff));
        }
        flushPending();
        if (wrap > 0) wrap = -wrap;
        return pending != 0 ? OK : STREAM_END;
    }

    /** longest_match (the byte-at-a-time variant; the UNALIGNED_OK one finds the same matches). */
    private int longestMatch(int curMatch) {
        int chainLength = maxChainLength;
        byte[] win = window;
        int scan = strstart;
        int bestLen = prevLength;
        int nice = niceMatch;
        int limit = strstart > wSize - MIN_LOOKAHEAD ? strstart - (wSize - MIN_LOOKAHEAD) : 0;
        int strend = strstart + MAX_MATCH;
        byte scanEnd1 = win[scan + bestLen - 1];
        byte scanEnd = win[scan + bestLen];
        if (prevLength >= goodMatch) chainLength >>= 2;
        if (nice > lookahead) nice = lookahead;
        do {
            int match = curMatch;
            if (win[match + bestLen] != scanEnd || win[match + bestLen - 1] != scanEnd1 || win[match] != win[scan]
                    || win[++match] != win[scan + 1]) {
                continue;
            }
            int s = scan + 2;
            match++;
            do {
                // the unrolled loop of eight comparisons checks strend only after each group
            } while (win[++s] == win[++match] && win[++s] == win[++match] && win[++s] == win[++match]
                    && win[++s] == win[++match] && win[++s] == win[++match] && win[++s] == win[++match]
                    && win[++s] == win[++match] && win[++s] == win[++match] && s < strend);
            int len = MAX_MATCH - (strend - s);
            if (len > bestLen) {
                matchStart = curMatch;
                bestLen = len;
                if (len >= nice) break;
                scanEnd1 = win[scan + bestLen - 1];
                scanEnd = win[scan + bestLen];
            }
        } while ((curMatch = prev[curMatch & wMask]) > limit && --chainLength != 0);
        return Math.min(bestLen, lookahead);
    }

    private int flushBlockOnly(boolean last) {
        trFlushBlock(blockStart >= 0 ? (int) blockStart : -1, strstart - blockStart, last ? 1 : 0);
        blockStart = strstart;
        flushPending();
        return availOut;
    }

    private int deflateStored(int flush) {
        int minBlock = Math.min(pendingBufSize - 5, wSize);
        int len, left, have;
        int last = 0;
        int used = availIn;
        do {
            len = MAX_STORED;
            have = (biValid + 42) >> 3;
            if (availOut < have) break;
            have = availOut - have;
            left = (int) (strstart - blockStart);
            if (len > (long) left + availIn) len = left + availIn;
            if (len > have) len = have;
            if (len < minBlock && (len == 0 && flush != FINISH || flush == NO_FLUSH || len != left + availIn)) break;
            last = flush == FINISH && len == left + availIn ? 1 : 0;
            trStoredBlock(-1, 0, last);
            pendingBuf[pending - 4] = (byte) len;
            pendingBuf[pending - 3] = (byte) (len >> 8);
            pendingBuf[pending - 2] = (byte) ~len;
            pendingBuf[pending - 1] = (byte) (~len >> 8);
            flushPending();
            if (left != 0) {
                if (left > len) left = len;
                System.arraycopy(window, (int) blockStart, output, nextOut, left);
                nextOut += left;
                availOut -= left;
                totalOut += left;
                blockStart += left;
                len -= left;
            }
            if (len != 0) {
                readBuf(output, nextOut, len);
                nextOut += len;
                availOut -= len;
                totalOut += len;
            }
        } while (last == 0);
        used -= availIn;
        if (used != 0) {
            if (used >= wSize) {
                matches = 2;
                System.arraycopy(input, nextIn - wSize, window, 0, wSize);
                strstart = wSize;
                insert = strstart;
            } else {
                if (windowSize - strstart <= used) {
                    strstart -= wSize;
                    System.arraycopy(window, wSize, window, 0, strstart);
                    if (matches < 2) matches++;
                    if (insert > strstart) insert = strstart;
                }
                System.arraycopy(input, nextIn - used, window, strstart, used);
                strstart += used;
                insert += Math.min(used, wSize - insert);
            }
            blockStart = strstart;
        }
        if (highWater < strstart) highWater = strstart;
        if (last != 0) return FINISH_DONE;
        if (flush != NO_FLUSH && flush != FINISH && availIn == 0 && strstart == blockStart) return BLOCK_DONE;
        have = windowSize - strstart;
        if (availIn > have && blockStart >= wSize) {
            blockStart -= wSize;
            strstart -= wSize;
            System.arraycopy(window, wSize, window, 0, strstart);
            if (matches < 2) matches++;
            have += wSize;
            if (insert > strstart) insert = strstart;
        }
        if (have > availIn) have = availIn;
        if (have != 0) {
            readBuf(window, strstart, have);
            strstart += have;
            insert += Math.min(have, wSize - insert);
        }
        if (highWater < strstart) highWater = strstart;
        have = (biValid + 42) >> 3;
        have = Math.min(pendingBufSize - have, MAX_STORED);
        minBlock = Math.min(have, wSize);
        left = (int) (strstart - blockStart);
        if (left >= minBlock || (left != 0 || flush == FINISH) && flush != NO_FLUSH && availIn == 0 && left <= have) {
            len = Math.min(left, have);
            last = flush == FINISH && availIn == 0 && len == left ? 1 : 0;
            trStoredBlock((int) blockStart, len, last);
            blockStart += len;
            flushPending();
        }
        return last != 0 ? FINISH_STARTED : NEED_MORE;
    }

    /** deflate_stored's count of pending slide_hash() calls (s->matches; only deflateParams reads it). */
    private int matches;

    private int insertString(int str) {
        insH = ((insH << hashShift) ^ (window[str + MIN_MATCH - 1] & 0xff)) & hashMask;
        int matchHead = head[insH];
        prev[str & wMask] = (char) matchHead;
        head[insH] = (char) str;
        return matchHead;
    }

    private int deflateFast(int flush) {
        for (;;) {
            if (lookahead < MIN_LOOKAHEAD) {
                fillWindow();
                if (lookahead < MIN_LOOKAHEAD && flush == NO_FLUSH) return NEED_MORE;
                if (lookahead == 0) break;
            }
            int hashHead = 0;
            if (lookahead >= MIN_MATCH) hashHead = insertString(strstart);
            if (hashHead != 0 && strstart - hashHead <= wSize - MIN_LOOKAHEAD) {
                matchLength = longestMatch(hashHead);
            }
            boolean bflush;
            if (matchLength >= MIN_MATCH) {
                bflush = tallyDist(strstart - matchStart, matchLength - MIN_MATCH);
                lookahead -= matchLength;
                if (matchLength <= maxLazyMatch && lookahead >= MIN_MATCH) {
                    matchLength--;
                    do {
                        strstart++;
                        insertString(strstart);
                    } while (--matchLength != 0);
                    strstart++;
                } else {
                    strstart += matchLength;
                    matchLength = 0;
                    insH = window[strstart] & 0xff;
                    insH = ((insH << hashShift) ^ (window[strstart + 1] & 0xff)) & hashMask;
                }
            } else {
                bflush = tallyLit(window[strstart] & 0xff);
                lookahead--;
                strstart++;
            }
            if (bflush && flushBlockOnly(false) == 0) return NEED_MORE;
        }
        insert = Math.min(strstart, MIN_MATCH - 1);
        return endOfInput(flush);
    }

    /** The common tail of deflate_fast, deflate_slow, deflate_rle and deflate_huff once the input is used up. */
    private int endOfInput(int flush) {
        if (flush == FINISH) {
            if (flushBlockOnly(true) == 0) return FINISH_STARTED;
            return FINISH_DONE;
        }
        if (symNext != 0 && flushBlockOnly(false) == 0) return NEED_MORE;
        return BLOCK_DONE;
    }

    private int deflateSlow(int flush) {
        for (;;) {
            if (lookahead < MIN_LOOKAHEAD) {
                fillWindow();
                if (lookahead < MIN_LOOKAHEAD && flush == NO_FLUSH) return NEED_MORE;
                if (lookahead == 0) break;
            }
            int hashHead = 0;
            if (lookahead >= MIN_MATCH) hashHead = insertString(strstart);
            prevLength = matchLength;
            prevMatch = matchStart;
            matchLength = MIN_MATCH - 1;
            if (hashHead != 0 && prevLength < maxLazyMatch && strstart - hashHead <= wSize - MIN_LOOKAHEAD) {
                matchLength = longestMatch(hashHead);
                if (matchLength <= 5 && (strategy == FILTERED
                        || matchLength == MIN_MATCH && strstart - matchStart > TOO_FAR)) {
                    matchLength = MIN_MATCH - 1;
                }
            }
            if (prevLength >= MIN_MATCH && matchLength <= prevLength) {
                int maxInsert = strstart + lookahead - MIN_MATCH;
                boolean bflush = tallyDist(strstart - 1 - prevMatch, prevLength - MIN_MATCH);
                lookahead -= prevLength - 1;
                prevLength -= 2;
                do {
                    if (++strstart <= maxInsert) insertString(strstart);
                } while (--prevLength != 0);
                matchAvailable = false;
                matchLength = MIN_MATCH - 1;
                strstart++;
                if (bflush && flushBlockOnly(false) == 0) return NEED_MORE;
            } else if (matchAvailable) {
                boolean bflush = tallyLit(window[strstart - 1] & 0xff);
                if (bflush) flushBlockOnly(false);
                strstart++;
                lookahead--;
                if (availOut == 0) return NEED_MORE;
            } else {
                matchAvailable = true;
                strstart++;
                lookahead--;
            }
        }
        if (matchAvailable) {
            tallyLit(window[strstart - 1] & 0xff);
            matchAvailable = false;
        }
        insert = Math.min(strstart, MIN_MATCH - 1);
        return endOfInput(flush);
    }

    private int deflateRle(int flush) {
        byte[] win = window;
        for (;;) {
            if (lookahead <= MAX_MATCH) {
                fillWindow();
                if (lookahead <= MAX_MATCH && flush == NO_FLUSH) return NEED_MORE;
                if (lookahead == 0) break;
            }
            matchLength = 0;
            if (lookahead >= MIN_MATCH && strstart > 0) {
                int scan = strstart - 1;
                byte prevByte = win[scan];
                if (prevByte == win[++scan] && prevByte == win[++scan] && prevByte == win[++scan]) {
                    int strend = strstart + MAX_MATCH;
                    do {
                        // eight comparisons per strend check, as zlib's unrolled loop
                    } while (prevByte == win[++scan] && prevByte == win[++scan] && prevByte == win[++scan]
                            && prevByte == win[++scan] && prevByte == win[++scan] && prevByte == win[++scan]
                            && prevByte == win[++scan] && prevByte == win[++scan] && scan < strend);
                    matchLength = MAX_MATCH - (strend - scan);
                    if (matchLength > lookahead) matchLength = lookahead;
                }
            }
            boolean bflush;
            if (matchLength >= MIN_MATCH) {
                bflush = tallyDist(1, matchLength - MIN_MATCH);
                lookahead -= matchLength;
                strstart += matchLength;
                matchLength = 0;
            } else {
                bflush = tallyLit(win[strstart] & 0xff);
                lookahead--;
                strstart++;
            }
            if (bflush && flushBlockOnly(false) == 0) return NEED_MORE;
        }
        insert = 0;
        return endOfInput(flush);
    }

    private int deflateHuff(int flush) {
        for (;;) {
            if (lookahead == 0) {
                fillWindow();
                if (lookahead == 0) {
                    if (flush == NO_FLUSH) return NEED_MORE;
                    break;
                }
            }
            matchLength = 0;
            boolean bflush = tallyLit(window[strstart] & 0xff);
            lookahead--;
            strstart++;
            if (bflush && flushBlockOnly(false) == 0) return NEED_MORE;
        }
        insert = 0;
        return endOfInput(flush);
    }

    // ------------------------------------------------------------------ trees.c

    private static int biReverse(int code, int len) {
        int res = 0;
        do {
            res |= code & 1;
            code >>>= 1;
            res <<= 1;
        } while (--len > 0);
        return res >>> 1;
    }

    private void biFlush() {
        if (biValid == 16) {
            putByte(biBuf);
            putByte(biBuf >>> 8);
            biBuf = 0;
            biValid = 0;
        } else if (biValid >= 8) {
            putByte(biBuf);
            biBuf >>>= 8;
            biValid -= 8;
        }
    }

    private void biWindup() {
        if (biValid > 8) {
            putByte(biBuf);
            putByte(biBuf >>> 8);
        } else if (biValid > 0) {
            putByte(biBuf);
        }
        biBuf = 0;
        biValid = 0;
    }

    private void sendBits(int value, int length) {
        if (biValid > 16 - length) {
            biBuf = (biBuf | value << biValid) & 0xffff;
            putByte(biBuf);
            putByte(biBuf >>> 8);
            biBuf = (value & 0xffff) >>> (16 - biValid);
            biValid += length - 16;
        } else {
            biBuf = (biBuf | value << biValid) & 0xffff;
            biValid += length;
        }
    }

    private static void genCodes(int[] code, int[] len, int maxCode, int[] blCount) {
        int[] nextCode = new int[MAX_BITS + 1];
        int c = 0;
        for (int bits = 1; bits <= MAX_BITS; bits++) {
            c = (c + blCount[bits - 1]) << 1;
            nextCode[bits] = c & 0xffff;
        }
        for (int n = 0; n <= maxCode; n++) {
            int l = len[n];
            if (l == 0) continue;
            code[n] = biReverse(nextCode[l]++, l);
        }
    }

    private void initBlock() {
        java.util.Arrays.fill(dynLtreeFc, 0, L_CODES, 0);
        java.util.Arrays.fill(dynDtreeFc, 0, D_CODES, 0);
        java.util.Arrays.fill(blTreeFc, 0, BL_CODES, 0);
        dynLtreeFc[END_BLOCK] = 1;
        optLen = staticLen = 0;
        symNext = 0;
        matches = 0;
    }

    private void trInit() {
        biBuf = 0;
        biValid = 0;
        initBlock();
    }

    private boolean smaller(int[] fc, int n, int m) {
        return fc[n] < fc[m] || fc[n] == fc[m] && depth[n] <= depth[m];
    }

    private void pqDownHeap(int[] fc, int k) {
        int v = heap[k];
        int j = k << 1;
        while (j <= heapLen) {
            if (j < heapLen && smaller(fc, heap[j + 1], heap[j])) j++;
            if (smaller(fc, v, heap[j])) break;
            heap[k] = heap[j];
            k = j;
            j <<= 1;
        }
        heap[k] = v;
    }

    private void genBitlen(int[] fc, int[] dl, int maxCode, int[] stree, int[] extra, int base, int maxLength) {
        int overflow = 0;
        java.util.Arrays.fill(blCount, 0);
        dl[heap[heapMax]] = 0;
        int h;
        for (h = heapMax + 1; h < HEAP_SIZE; h++) {
            int n = heap[h];
            int bits = dl[dl[n]] + 1;
            if (bits > maxLength) {
                bits = maxLength;
                overflow++;
            }
            dl[n] = bits;
            if (n > maxCode) continue;
            blCount[bits]++;
            int xbits = n >= base ? extra[n - base] : 0;
            long f = fc[n];
            optLen += f * (bits + xbits);
            if (stree != null) staticLen += f * (stree[n] + xbits);
        }
        if (overflow == 0) return;
        do {
            int bits = maxLength - 1;
            while (blCount[bits] == 0) bits--;
            blCount[bits]--;
            blCount[bits + 1] += 2;
            blCount[maxLength]--;
            overflow -= 2;
        } while (overflow > 0);
        for (int bits = maxLength; bits != 0; bits--) {
            int n = blCount[bits];
            while (n != 0) {
                int m = heap[--h];
                if (m > maxCode) continue;
                if (dl[m] != bits) {
                    optLen += ((long) bits - dl[m]) * fc[m];
                    dl[m] = bits;
                }
                n--;
            }
        }
    }

    /** build_tree: returns max_code. */
    private int buildTree(int[] fc, int[] dl, int[] stree, int[] extra, int base, int elems, int maxLength) {
        int maxCode = -1;
        heapLen = 0;
        heapMax = HEAP_SIZE;
        for (int n = 0; n < elems; n++) {
            if (fc[n] != 0) {
                heap[++heapLen] = maxCode = n;
                depth[n] = 0;
            } else {
                dl[n] = 0;
            }
        }
        while (heapLen < 2) {
            int node = maxCode < 2 ? ++maxCode : 0;
            heap[++heapLen] = node;
            fc[node] = 1;
            depth[node] = 0;
            optLen--;
            if (stree != null) staticLen -= stree[node];
        }
        for (int n = heapLen / 2; n >= 1; n--) pqDownHeap(fc, n);
        int node = elems;
        do {
            int n = heap[1];
            heap[1] = heap[heapLen--];
            pqDownHeap(fc, 1);
            int m = heap[1];
            heap[--heapMax] = n;
            heap[--heapMax] = m;
            fc[node] = (fc[n] + fc[m]) & 0xffff;
            depth[node] = ((depth[n] >= depth[m] ? depth[n] : depth[m]) + 1) & 0xff;
            dl[n] = dl[m] = node;
            heap[1] = node++;
            pqDownHeap(fc, 1);
        } while (heapLen >= 2);
        heap[--heapMax] = heap[1];
        genBitlen(fc, dl, maxCode, stree, extra, base, maxLength);
        genCodes(fc, dl, maxCode, blCount);
        return maxCode;
    }

    private void scanTree(int[] dl, int maxCode) {
        int prevlen = -1;
        int nextlen = dl[0];
        int count = 0;
        int maxCount = 7, minCount = 4;
        if (nextlen == 0) {
            maxCount = 138;
            minCount = 3;
        }
        dl[maxCode + 1] = 0xffff;
        for (int n = 0; n <= maxCode; n++) {
            int curlen = nextlen;
            nextlen = dl[n + 1];
            if (++count < maxCount && curlen == nextlen) {
                continue;
            } else if (count < minCount) {
                blTreeFc[curlen] += count;
            } else if (curlen != 0) {
                if (curlen != prevlen) blTreeFc[curlen]++;
                blTreeFc[REP_3_6]++;
            } else if (count <= 10) {
                blTreeFc[REPZ_3_10]++;
            } else {
                blTreeFc[REPZ_11_138]++;
            }
            count = 0;
            prevlen = curlen;
            if (nextlen == 0) {
                maxCount = 138;
                minCount = 3;
            } else if (curlen == nextlen) {
                maxCount = 6;
                minCount = 3;
            } else {
                maxCount = 7;
                minCount = 4;
            }
        }
    }

    private void sendTree(int[] dl, int maxCode) {
        int prevlen = -1;
        int nextlen = dl[0];
        int count = 0;
        int maxCount = 7, minCount = 4;
        if (nextlen == 0) {
            maxCount = 138;
            minCount = 3;
        }
        for (int n = 0; n <= maxCode; n++) {
            int curlen = nextlen;
            nextlen = dl[n + 1];
            if (++count < maxCount && curlen == nextlen) {
                continue;
            } else if (count < minCount) {
                do {
                    sendBits(blTreeFc[curlen], blTreeDl[curlen]);
                } while (--count != 0);
            } else if (curlen != 0) {
                if (curlen != prevlen) {
                    sendBits(blTreeFc[curlen], blTreeDl[curlen]);
                    count--;
                }
                sendBits(blTreeFc[REP_3_6], blTreeDl[REP_3_6]);
                sendBits(count - 3, 2);
            } else if (count <= 10) {
                sendBits(blTreeFc[REPZ_3_10], blTreeDl[REPZ_3_10]);
                sendBits(count - 3, 3);
            } else {
                sendBits(blTreeFc[REPZ_11_138], blTreeDl[REPZ_11_138]);
                sendBits(count - 11, 7);
            }
            count = 0;
            prevlen = curlen;
            if (nextlen == 0) {
                maxCount = 138;
                minCount = 3;
            } else if (curlen == nextlen) {
                maxCount = 6;
                minCount = 3;
            } else {
                maxCount = 7;
                minCount = 4;
            }
        }
    }

    private int buildBlTree() {
        scanTree(dynLtreeDl, lMaxCode);
        scanTree(dynDtreeDl, dMaxCode);
        buildTree(blTreeFc, blTreeDl, null, EXTRA_BLBITS, 0, BL_CODES, MAX_BL_BITS);
        int maxBlindex;
        for (maxBlindex = BL_CODES - 1; maxBlindex >= 3; maxBlindex--) {
            if (blTreeDl[BL_ORDER[maxBlindex]] != 0) break;
        }
        optLen += 3 * ((long) maxBlindex + 1) + 5 + 5 + 4;
        return maxBlindex;
    }

    private void sendAllTrees(int lcodes, int dcodes, int blcodes) {
        sendBits(lcodes - 257, 5);
        sendBits(dcodes - 1, 5);
        sendBits(blcodes - 4, 4);
        for (int rank = 0; rank < blcodes; rank++) {
            sendBits(blTreeDl[BL_ORDER[rank]], 3);
        }
        sendTree(dynLtreeDl, lcodes - 1);
        sendTree(dynDtreeDl, dcodes - 1);
    }

    /** _tr_stored_block: buf is a window offset, or -1 for none (the header alone). */
    private void trStoredBlock(int buf, int storedLen, int last) {
        sendBits((STORED_BLOCK << 1) + last, 3);
        biWindup();
        putByte(storedLen);
        putByte(storedLen >>> 8);
        putByte(~storedLen);
        putByte(~storedLen >>> 8);
        if (storedLen != 0) System.arraycopy(window, buf, pendingBuf, pending, storedLen);
        pending += storedLen;
    }

    private void trAlign() {
        sendBits(STATIC_TREES << 1, 3);
        sendBits(STATIC_LTREE_CODE[END_BLOCK], STATIC_LTREE_LEN[END_BLOCK]);
        biFlush();
    }

    private static int dCode(int dist) {
        return dist < 256 ? DIST_CODE[dist] : DIST_CODE[256 + (dist >>> 7)];
    }

    private void compressBlock(int[] lcode, int[] llen, int[] dcode, int[] dlen) {
        int sx = 0;
        if (symNext != 0) {
            do {
                int dist = pendingBuf[symBuf + sx++] & 0xff;
                dist += (pendingBuf[symBuf + sx++] & 0xff) << 8;
                int lc = pendingBuf[symBuf + sx++] & 0xff;
                if (dist == 0) {
                    sendBits(lcode[lc], llen[lc]);
                } else {
                    int code = LENGTH_CODE[lc];
                    sendBits(lcode[code + LITERALS + 1], llen[code + LITERALS + 1]);
                    int extra = EXTRA_LBITS[code];
                    if (extra != 0) {
                        lc -= BASE_LENGTH[code];
                        sendBits(lc, extra);
                    }
                    dist--;
                    code = dCode(dist);
                    sendBits(dcode[code], dlen[code]);
                    extra = EXTRA_DBITS[code];
                    if (extra != 0) {
                        dist -= BASE_DIST[code];
                        sendBits(dist, extra);
                    }
                }
            } while (sx < symNext);
        }
        sendBits(lcode[END_BLOCK], llen[END_BLOCK]);
    }

    /** _tr_flush_block: buf is the block's window offset, or -1 when it left the window. */
    private void trFlushBlock(int buf, long storedLen, int last) {
        long optLenb, staticLenb;
        int maxBlindex = 0;
        if (level > 0) {
            lMaxCode = buildTree(dynLtreeFc, dynLtreeDl, STATIC_LTREE_LEN, EXTRA_LBITS, LITERALS + 1, L_CODES,
                    MAX_BITS);
            dMaxCode = buildTree(dynDtreeFc, dynDtreeDl, STATIC_DTREE_LEN, EXTRA_DBITS, 0, D_CODES, MAX_BITS);
            maxBlindex = buildBlTree();
            optLenb = (optLen + 3 + 7) >>> 3;
            staticLenb = (staticLen + 3 + 7) >>> 3;
            if (Long.compareUnsigned(staticLenb, optLenb) <= 0 || strategy == FIXED) optLenb = staticLenb;
        } else {
            optLenb = staticLenb = storedLen + 5;
        }
        if (Long.compareUnsigned(storedLen + 4, optLenb) <= 0 && buf != -1) {
            trStoredBlock(buf, (int) storedLen, last);
        } else if (staticLenb == optLenb) {
            sendBits((STATIC_TREES << 1) + last, 3);
            compressBlock(STATIC_LTREE_CODE, STATIC_LTREE_LEN, STATIC_DTREE_CODE, STATIC_DTREE_LEN);
        } else {
            sendBits((DYN_TREES << 1) + last, 3);
            sendAllTrees(lMaxCode + 1, dMaxCode + 1, maxBlindex + 1);
            compressBlock(dynLtreeFc, dynLtreeDl, dynDtreeFc, dynDtreeDl);
        }
        initBlock();
        if (last != 0) biWindup();
    }

    private boolean tallyLit(int c) {
        pendingBuf[symBuf + symNext++] = 0;
        pendingBuf[symBuf + symNext++] = 0;
        pendingBuf[symBuf + symNext++] = (byte) c;
        dynLtreeFc[c]++;
        return symNext == symEnd;
    }

    private boolean tallyDist(int dist, int len) {
        pendingBuf[symBuf + symNext++] = (byte) dist;
        pendingBuf[symBuf + symNext++] = (byte) (dist >>> 8);
        pendingBuf[symBuf + symNext++] = (byte) len;
        dist--;
        dynLtreeFc[LENGTH_CODE[len] + LITERALS + 1]++;
        dynDtreeFc[dCode(dist)]++;
        return symNext == symEnd;
    }
}
