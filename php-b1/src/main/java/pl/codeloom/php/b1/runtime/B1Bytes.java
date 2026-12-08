package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.ir.AsciiCase;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** An immutable PHP byte string. Hashes and symbol-table keys survive repeated dispatches.
 * Instances can be shared between requests (literals, caches): every lazily cached field is a benign race. The
 * cached values are immutable objects published through their final fields (String, Long, this, SymbolId), so
 * the fields need no volatile: a racing reader sees null (and computes the same value) or a complete one.
 * Long concatenation chains share an append-only {@link Tail} buffer when {@code len == tail.used}, giving O(1)
 * amortized {@code .=} without ever mutating an aliased prefix; {@link #sealed()} detaches before cross-request sharing. */
public final class B1Bytes {
    private static final class Tail {
        byte[] buf;
        int used;
        Tail(byte[] buf, int used) { this.buf = buf; this.used = used; }
    }

    private byte[] bytes;
    private Tail tail;
    private final int len;
    private int hash;
    private String name, lower;
    Object arrayKey;
    private byte scoped;
    /** A concatenation's result: only such a left operand (a likely accumulator, $s = $s . $x) gets a {@link Tail}
     * with room to grow; a one-shot join of a fresh string is sized exactly. */
    private boolean joined;

    static final B1Bytes EMPTY = new B1Bytes(new byte[0]);
    private static final B1Bytes[] SMALL_INTS = new B1Bytes[256];
    private static final B1Bytes[] SINGLE = new B1Bytes[256];
    private static final byte[] MIN_LONG_BYTES = "-9223372036854775808".getBytes(StandardCharsets.US_ASCII);
    static {
        for (int i = 0; i < 256; i++) {
            SMALL_INTS[i] = new B1Bytes(Integer.toString(i).getBytes(StandardCharsets.US_ASCII));
            // the digit characters '0'..'9' are the decimal spellings of 0..9 (one instance each)
            SINGLE[i] = i >= '0' && i <= '9' ? SMALL_INTS[i - '0'] : new B1Bytes(new byte[]{(byte)i});
        }
    }

    private B1Bytes(byte[] owned) {
        bytes = owned;
        len = owned.length;
        if (len > 0) {
            byte b0 = owned[0];
            if ((b0 < '0' || b0 > '9') && b0 != '-') arrayKey = this;
        }
    }
    private B1Bytes(byte[] owned, int hash, boolean nonNumeric) {
        bytes = owned;
        len = owned.length;
        this.hash = hash;
        if (nonNumeric) arrayKey = this;
        else if (len > 0) {
            byte b0 = owned[0];
            if ((b0 < '0' || b0 > '9') && b0 != '-') arrayKey = this;
        }
    }
    private B1Bytes(Tail tail, int len) {
        this.tail = tail;
        this.len = len;
        joined = true;
    }
    public static B1Bytes of(byte[] bytes) { return bytes.length == 0 ? EMPTY : new B1Bytes(bytes.clone()); }
    /** Takes ownership of a freshly built array. */
    static B1Bytes wrap(byte[] owned) {
        if (owned.length == 0) return EMPTY;
        if (owned.length == 1) return SINGLE[owned[0] & 0xff];
        return new B1Bytes(owned);
    }
    static B1Bytes single(byte b) { return SINGLE[b & 0xff]; }
    public static B1Bytes ofUtf8(String text) {
        if (text.isEmpty()) return EMPTY;
        B1Bytes result = new B1Bytes(text.getBytes(StandardCharsets.UTF_8));
        result.name = text;
        return result;
    }
    /** Detaches from any shared append buffer so this value can be safely shared across requests/threads. */
    B1Bytes sealed() {
        Tail t = tail;
        return t == null ? this : new B1Bytes(Arrays.copyOf(t.buf, len));
    }
    /** Read-only backing array (valid in [0..len)); callers must never mutate it. */
    byte[] backing() {
        Tail t = tail;
        return t == null ? bytes : t.buf;
    }
    /** The decimal spelling of an integer, cached for 0..255, formatted directly into bytes without String allocation. */
    static B1Bytes ofLong(long value) {
        if (value >= 0 && value < 256) return SMALL_INTS[(int)value];
        if (value == Long.MIN_VALUE) return new B1Bytes(MIN_LONG_BYTES);
        int digits = stringSize(value);
        byte[] buf = new byte[digits];
        writeLong(buf, digits, value);
        return new B1Bytes(buf);
    }
    private static int stringSize(long x) {
        int d = 1;
        if (x >= 0) { d = 0; x = -x; }
        long p = -10;
        for (int i = 1; i < 19; i++) {
            if (x > p) return i + d;
            p = 10 * p;
        }
        return 19 + d;
    }
    private static void writeLong(byte[] buf, int end, long value) {
        boolean neg = value < 0;
        long v = neg ? value : -value;
        int i = end;
        while (v <= -10) {
            long q = v / 10;
            buf[--i] = (byte) ('0' + (int) (q * 10 - v));
            v = q;
        }
        buf[--i] = (byte) ('0' - (int) v);
        if (neg) buf[--i] = '-';
    }

    /** The folded name's id in the last symbol registry that asked (an immutable pair, published whole). A
     * registry holds names only; another registry's request recomputes and replaces the pair. */
    private SymbolId symbol;
    private record SymbolId(pl.codeloom.php.b1.B1Symbols registry, int id) {}
    int symbol(B1RequestContext ctx) {
        SymbolId cached = symbol;
        if (cached != null && cached.registry() == ctx.symbols()) return cached.id();
        return computeSymbol(ctx);
    }
    private int computeSymbol(B1RequestContext ctx) {
        pl.codeloom.php.b1.B1Symbols registry = ctx.symbols();
        int id = registry.of(symbolKey());
        symbol = new SymbolId(registry, id);
        return id;
    }
    public String symbolKey() {
        String key = lower;
        if (key == null) lower = key = AsciiCase.lower(toString()).intern();
        return key;
    }
    /** Whether these bytes contain "::" (a static callable name like "Class::method"), cached lazily. */
    boolean isScoped() {
        byte s = scoped;
        return s != 0 ? s == 2 : computeScoped();
    }
    private boolean computeScoped() {
        byte[] src = backing();
        byte found = 1;
        for (int i = 1; i < len; i++) if (src[i] == ':' && src[i - 1] == ':') { found = 2; break; }
        scoped = found;
        return found == 2;
    }
    /** PHP accepts only the canonical decimal spelling of a signed zend_long. */
    Object arrayKey() {
        Object key = arrayKey;
        if (key == null) arrayKey = key = parseKey();
        return key;
    }
    private Object parseKey() {
        if (len == 0) return this;
        byte[] src = backing();
        boolean negative = src[0] == '-';
        int i = negative ? 1 : 0;
        if (i == len || src[i] == '0' && len != 1) return this;
        long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
        long value = 0;
        for (; i < len; i++) {
            int digit = src[i] - '0';
            if (digit < 0 || digit > 9 || value < limit / 10) return this;
            value *= 10;
            if (value < limit + digit) return this;
            value -= digit;
        }
        return negative ? value : -value;
    }
    public int length() { return len; }
    void copyTo(byte[] dest, int destPos) {
        System.arraycopy(backing(), 0, dest, destPos, len);
    }
    /** A copy of the bytes, for hosts. */
    public byte[] toByteArray() {
        Tail t = tail;
        return t == null ? bytes.clone() : Arrays.copyOf(t.buf, len);
    }
    /** The owned exact-length bytes; callers never write them. */
    byte[] raw() {
        Tail t = tail;
        if (t == null) return bytes;
        byte[] exact = Arrays.copyOf(t.buf, len);
        bytes = exact;
        tail = null;
        return exact;
    }
    boolean truth() { return len != 0 && !(len == 1 && backing()[0] == '0'); }
    private static int hashTail(byte[] buf, int n) {
        int r = 1;
        for (int i = 0; i < n; i++) r = 31 * r + buf[i];
        return r;
    }
    @Override public int hashCode() {
        int h = hash;
        return h != 0 || len == 0 ? h : computeHash();
    }
    private int computeHash() {
        int r = tail == null ? Arrays.hashCode(bytes) : hashTail(tail.buf, len);
        r *= 0x9E3779B9;
        r ^= (r >>> 16);
        return hash = r == 0 ? 1 : r;
    }
    /** Fast byte equality when hashes are already known equal (B1Array.positionBytes). Uses 2-arg Arrays.equals C2 intrinsic. */
    boolean equalsSameHash(B1Bytes b) {
        if (tail == null && b.tail == null) return Arrays.equals(bytes, b.bytes);
        return equalsTail(b);
    }
    private boolean equalsTail(B1Bytes b) {
        int n = len;
        if (n != b.len) return false;
        byte[] a = tail == null ? bytes : tail.buf;
        byte[] c = b.tail == null ? b.bytes : b.tail.buf;
        return Arrays.equals(a, 0, n, c, 0, n);
    }
    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof B1Bytes b) || len != b.len) return false;
        int h1 = hash, h2 = b.hash;
        if (h1 != 0 && h2 != 0 && h1 != h2) return false;
        return tail == null && b.tail == null ? Arrays.equals(bytes, b.bytes) : equalsTail(b);
    }
    @Override public String toString() {
        String text = name;
        if (text == null) name = text = new String(backing(), 0, len, StandardCharsets.UTF_8);
        return text;
    }
    static byte[] bytes(Object string) {
        return string instanceof B1Bytes b ? b.raw() : ((String) string).getBytes(StandardCharsets.UTF_8);
    }
    public static B1Bytes concat(byte[] left, byte[] right) {
        if (left.length == 0) return wrap(right.length < 2 ? right : right.clone());
        if (right.length == 0) return wrap(left.length < 2 ? left : left.clone());
        byte[] joined = Arrays.copyOf(left, left.length + right.length);
        System.arraycopy(right, 0, joined, left.length, right.length);
        return joined(new B1Bytes(joined));
    }
    private static B1Bytes joined(B1Bytes result) {
        result.joined = true;
        return result;
    }
    static B1Bytes concat(B1Bytes left, B1Bytes right) {
        int lLen = left.len, rLen = right.len;
        if (lLen == 0) return right;
        if (rLen == 0) return left;
        int needed = lLen + rLen;
        Tail t = left.tail;
        if (t != null && lLen == t.used) {
            byte[] rSrc = right.backing();
            if (needed > t.buf.length) {
                int cap = Math.max(needed, t.buf.length * 2);
                t.buf = Arrays.copyOf(t.buf, cap);
                if (right.tail == t) rSrc = t.buf;
            }
            System.arraycopy(rSrc, 0, t.buf, lLen, rLen);
            t.used = needed;
            return new B1Bytes(t, needed);
        }
        byte[] lSrc = left.backing();
        byte[] rSrc = right.backing();
        if (lLen >= 16 && left.joined) {
            int cap = Math.max(needed * 2, 64);
            byte[] buf = Arrays.copyOf(lSrc, cap);
            System.arraycopy(rSrc, 0, buf, lLen, rLen);
            return new B1Bytes(new Tail(buf, needed), needed);
        }
        byte[] joined = new byte[needed];
        System.arraycopy(lSrc, 0, joined, 0, lLen);
        System.arraycopy(rSrc, 0, joined, lLen, rLen);
        return joined(new B1Bytes(joined));
    }
    /** Three-way string concatenation into a single byte[] (avoids intermediate B1Bytes/byte[]). */
    static B1Bytes concat3(B1Bytes a, B1Bytes b, B1Bytes c) {
        int aLen = a.len, bLen = b.len, cLen = c.len;
        if (aLen == 0) return concat(b, c);
        if (bLen == 0) return concat(a, c);
        if (cLen == 0) return concat(a, b);
        int needed = aLen + bLen + cLen;
        Tail t = a.tail;
        if (t != null && aLen == t.used) {
            byte[] bSrc = b.backing(), cSrc = c.backing();
            if (needed > t.buf.length) {
                int cap = Math.max(needed, t.buf.length * 2);
                t.buf = Arrays.copyOf(t.buf, cap);
                if (b.tail == t) bSrc = t.buf;
                if (c.tail == t) cSrc = t.buf;
            }
            System.arraycopy(bSrc, 0, t.buf, aLen, bLen);
            System.arraycopy(cSrc, 0, t.buf, aLen + bLen, cLen);
            t.used = needed;
            return new B1Bytes(t, needed);
        }
        byte[] aSrc = a.backing(), bSrc = b.backing(), cSrc = c.backing();
        if (aLen >= 16 && a.joined) {
            int cap = Math.max(needed * 2, 64);
            byte[] buf = Arrays.copyOf(aSrc, cap);
            System.arraycopy(bSrc, 0, buf, aLen, bLen);
            System.arraycopy(cSrc, 0, buf, aLen + bLen, cLen);
            return new B1Bytes(new Tail(buf, needed), needed);
        }
        byte[] joined = new byte[needed];
        System.arraycopy(aSrc, 0, joined, 0, aLen);
        System.arraycopy(bSrc, 0, joined, aLen, bLen);
        System.arraycopy(cSrc, 0, joined, aLen + bLen, cLen);
        return joined(new B1Bytes(joined));
    }
    /** Four-way string concatenation into a single byte[] (or single Tail append). */
    static B1Bytes concat4(B1Bytes a, B1Bytes b, B1Bytes c, B1Bytes d) {
        int aLen = a.len, bLen = b.len, cLen = c.len, dLen = d.len;
        int needed = aLen + bLen + cLen + dLen;
        if (needed == 0) return EMPTY;
        if (aLen == needed) return a;
        if (bLen == needed) return b;
        if (cLen == needed) return c;
        if (dLen == needed) return d;
        Tail t = a.tail;
        if (t != null && aLen == t.used && aLen > 0) {
            byte[] bSrc = b.backing(), cSrc = c.backing(), dSrc = d.backing();
            if (needed > t.buf.length) {
                int cap = Math.max(needed, t.buf.length * 2);
                t.buf = Arrays.copyOf(t.buf, cap);
                if (b.tail == t) bSrc = t.buf;
                if (c.tail == t) cSrc = t.buf;
                if (d.tail == t) dSrc = t.buf;
            }
            int pos = aLen;
            if (bLen > 0) { System.arraycopy(bSrc, 0, t.buf, pos, bLen); pos += bLen; }
            if (cLen > 0) { System.arraycopy(cSrc, 0, t.buf, pos, cLen); pos += cLen; }
            if (dLen > 0) System.arraycopy(dSrc, 0, t.buf, pos, dLen);
            t.used = needed;
            return new B1Bytes(t, needed);
        }
        byte[] out;
        boolean useTail = aLen >= 16 && a.joined;
        if (useTail) {
            out = Arrays.copyOf(a.backing(), Math.max(needed * 2, 64));
        } else {
            out = new byte[needed];
            if (aLen > 0) System.arraycopy(a.backing(), 0, out, 0, aLen);
        }
        int pos = aLen;
        if (bLen > 0) { System.arraycopy(b.backing(), 0, out, pos, bLen); pos += bLen; }
        if (cLen > 0) { System.arraycopy(c.backing(), 0, out, pos, cLen); pos += cLen; }
        if (dLen > 0) System.arraycopy(d.backing(), 0, out, pos, dLen);
        return useTail ? new B1Bytes(new Tail(out, needed), needed) : joined(new B1Bytes(out));
    }
    /** Five-way string concatenation into a single byte[] (or single Tail append). */
    static B1Bytes concat5(B1Bytes a, B1Bytes b, B1Bytes c, B1Bytes d, B1Bytes e) {
        int aLen = a.len, bLen = b.len, cLen = c.len, dLen = d.len, eLen = e.len;
        int needed = aLen + bLen + cLen + dLen + eLen;
        if (needed == 0) return EMPTY;
        if (aLen == needed) return a;
        if (bLen == needed) return b;
        if (cLen == needed) return c;
        if (dLen == needed) return d;
        if (eLen == needed) return e;
        Tail t = a.tail;
        if (t != null && aLen == t.used && aLen > 0) {
            byte[] bSrc = b.backing(), cSrc = c.backing(), dSrc = d.backing(), eSrc = e.backing();
            if (needed > t.buf.length) {
                int cap = Math.max(needed, t.buf.length * 2);
                t.buf = Arrays.copyOf(t.buf, cap);
                if (b.tail == t) bSrc = t.buf;
                if (c.tail == t) cSrc = t.buf;
                if (d.tail == t) dSrc = t.buf;
                if (e.tail == t) eSrc = t.buf;
            }
            int pos = aLen;
            if (bLen > 0) { System.arraycopy(bSrc, 0, t.buf, pos, bLen); pos += bLen; }
            if (cLen > 0) { System.arraycopy(cSrc, 0, t.buf, pos, cLen); pos += cLen; }
            if (dLen > 0) { System.arraycopy(dSrc, 0, t.buf, pos, dLen); pos += dLen; }
            if (eLen > 0) System.arraycopy(eSrc, 0, t.buf, pos, eLen);
            t.used = needed;
            return new B1Bytes(t, needed);
        }
        byte[] out;
        boolean useTail = aLen >= 16 && a.joined;
        if (useTail) {
            out = Arrays.copyOf(a.backing(), Math.max(needed * 2, 64));
        } else {
            out = new byte[needed];
            if (aLen > 0) System.arraycopy(a.backing(), 0, out, 0, aLen);
        }
        int pos = aLen;
        if (bLen > 0) { System.arraycopy(b.backing(), 0, out, pos, bLen); pos += bLen; }
        if (cLen > 0) { System.arraycopy(c.backing(), 0, out, pos, cLen); pos += cLen; }
        if (dLen > 0) { System.arraycopy(d.backing(), 0, out, pos, dLen); pos += dLen; }
        if (eLen > 0) System.arraycopy(e.backing(), 0, out, pos, eLen);
        return useTail ? new B1Bytes(new Tail(out, needed), needed) : joined(new B1Bytes(out));
    }
    /** Concatenates prefix + decimal(value) + suffix in one byte[] allocation. */
    static B1Bytes concatBytesLongBytes(B1Bytes a, long value, B1Bytes c) {
        if (value == Long.MIN_VALUE) return concat3(a, new B1Bytes(MIN_LONG_BYTES), c);
        int aLen = a.len, cLen = c.len;
        if (a.tail != null && aLen == a.tail.used) return concat(concatLong(a, value), c);
        int bLen = stringSize(value);
        int needed = aLen + bLen + cLen;
        byte[] joined = new byte[needed];
        if (aLen > 0) System.arraycopy(a.backing(), 0, joined, 0, aLen);
        writeLong(joined, aLen + bLen, value);
        if (cLen > 0) System.arraycopy(c.backing(), 0, joined, aLen + bLen, cLen);
        return joined(new B1Bytes(joined));
    }
    /** Direct concatenation of a byte string and an integer without intermediate String/B1Bytes allocations.
     * For short non-tail prefixes + small ints 0..99, computes the result hash incrementally in O(1) via the
     * modular inverse of 0x9E3779B9 (0x144CBC89 mod 2^32), eliminating repeated hash scans on dynamic keys. */
    static B1Bytes concatLong(B1Bytes left, long value) {
        int lLen = left.len;
        if (lLen == 0) return ofLong(value);
        if (left.tail == null && lLen < 32 && value >= 0 && value < 100) {
            int v = (int) value;
            int rLen = v < 10 ? 1 : 2;
            byte[] joined = new byte[lLen + rLen];
            System.arraycopy(left.bytes, 0, joined, 0, lLen);
            int h = left.hashCode();
            byte first = left.bytes[0];
            boolean nonNum = left.arrayKey == left && first != '-' && (first < '0' || first > '9');
            if (rLen == 1) {
                byte d0 = (byte) ('0' + v);
                joined[lLen] = d0;
                int nh = 0;
                if (h != 1) {
                    int r = (h ^ (h >>> 16)) * 0x144CBC89;
                    r = 31 * r + d0;
                    r *= 0x9E3779B9;
                    r ^= (r >>> 16);
                    nh = r == 0 ? 1 : r;
                }
                return joined(new B1Bytes(joined, nh, nonNum));
            }
            int q = v / 10;
            byte d0 = (byte) ('0' + q);
            byte d1 = (byte) ('0' + (v - q * 10));
            joined[lLen] = d0;
            joined[lLen + 1] = d1;
            int nh = 0;
            if (h != 1) {
                int r = (h ^ (h >>> 16)) * 0x144CBC89;
                r = 31 * (31 * r + d0) + d1;
                r *= 0x9E3779B9;
                r ^= (r >>> 16);
                nh = r == 0 ? 1 : r;
            }
            return joined(new B1Bytes(joined, nh, nonNum));
        }
        return concatLongSlow(left, value);
    }
    private static B1Bytes concatLongSlow(B1Bytes left, long value) {
        if (value == Long.MIN_VALUE) return concat(left, new B1Bytes(MIN_LONG_BYTES));
        int lLen = left.len;
        int rLen = stringSize(value);
        int needed = lLen + rLen;
        Tail t = left.tail;
        if (t != null && lLen == t.used) {
            if (needed > t.buf.length) t.buf = Arrays.copyOf(t.buf, Math.max(needed, t.buf.length * 2));
            writeLong(t.buf, needed, value);
            t.used = needed;
            return new B1Bytes(t, needed);
        }
        byte[] lSrc = left.backing();
        if (lLen >= 32 && left.joined) {
            byte[] buf = Arrays.copyOf(lSrc, Math.max(needed * 2, 64));
            writeLong(buf, needed, value);
            return new B1Bytes(new Tail(buf, needed), needed);
        }
        byte[] joined = new byte[needed];
        System.arraycopy(lSrc, 0, joined, 0, lLen);
        writeLong(joined, needed, value);
        return joined(new B1Bytes(joined));
    }

    private static boolean trimByte(byte b) { return b == 0 || b == ' ' || b >= 9 && b <= 11 || b == 13; }
    /** trim() with the default characters; the same string when nothing is trimmed. */
    B1Bytes trim() {
        byte[] src = backing();
        int start = 0, end = len;
        while (start < end && trimByte(src[start])) start++;
        while (start < end && trimByte(src[end-1])) end--;
        if (start == 0 && end == len) return this;
        return wrap(Arrays.copyOfRange(src, start, end));
    }
    /** ucfirst(): ASCII only, as PHP 8. */
    B1Bytes ucfirst() {
        byte[] src = backing();
        if (len == 0 || src[0] < 'a' || src[0] > 'z') return this;
        byte[] copy = Arrays.copyOf(src, len);
        copy[0] -= 32;
        return wrap(copy);
    }
    /** str_replace() of one non-empty needle in one subject; the same string when the needle is absent. */
    B1Bytes replace(byte[] search, byte[] replacement) {
        byte[] src = raw();
        int first = indexOf(src, search, 0);
        if (first < 0) return this;
        int sLen = search.length, rLen = replacement.length;
        int next = indexOf(src, search, first + sLen);
        if (next < 0) {
            byte[] out = new byte[src.length - sLen + rLen];
            System.arraycopy(src, 0, out, 0, first);
            System.arraycopy(replacement, 0, out, first, rLen);
            System.arraycopy(src, first + sLen, out, first + rLen, src.length - first - sLen);
            return wrap(out);
        }
        int cap = Math.max(src.length + Math.max(0, rLen - sLen) * 4, 32);
        byte[] out = new byte[cap];
        int pos = 0, from = 0;
        for (int at = first; at >= 0; at = indexOf(src, search, from)) {
            int seg = at - from;
            int need = pos + seg + rLen;
            if (need > out.length) out = Arrays.copyOf(out, Math.max(need, out.length * 2));
            System.arraycopy(src, from, out, pos, seg);
            pos += seg;
            System.arraycopy(replacement, 0, out, pos, rLen);
            pos += rLen;
            from = at + sLen;
        }
        int tailLen = src.length - from;
        int total = pos + tailLen;
        if (total != out.length) out = Arrays.copyOf(out, total);
        System.arraycopy(src, from, out, pos, tailLen);
        return wrap(out);
    }
    static int indexOf(byte[] haystack, byte[] needle, int from) {
        int last = haystack.length - needle.length;
        byte first = needle[0];
        for (int i = from; i <= last; i++) {
            if (haystack[i] != first) continue;
            if (Arrays.equals(haystack, i, i + needle.length, needle, 0, needle.length)) return i;
        }
        return -1;
    }
}
