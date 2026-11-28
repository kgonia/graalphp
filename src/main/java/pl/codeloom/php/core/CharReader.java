package pl.codeloom.php.core;

/**
 * ext/standard/html.c's get_next_char over one string, with its cursor and status: the charset decoder
 * htmlspecialchars/htmlentities and json_encode's UTF-8 check share (Truffle's Html and the shared JsonCore).
 */
public final class CharReader {
    private static boolean utf8Lead(int c) {
        return c < 0x80 || c >= 0xC2 && c <= 0xF4;
    }

    private static boolean utf8Trail(int c) {
        return c >= 0x80 && c <= 0xBF;
    }

    private static boolean gb2312Lead(int c) {
        return c != 0x8E && c != 0x8F && c != 0xA0 && c != 0xFF;
    }

    private static boolean gb2312Trail(int c) {
        return c >= 0xA1 && c <= 0xFE;
    }

    private static boolean sjisLead(int c) {
        return c != 0x80 && c != 0xA0 && c < 0xFD;
    }

    private static boolean sjisTrail(int c) {
        return c >= 0x40 && c != 0x7F && c < 0xFD;
    }

    public final byte[] str;
    public final int length;
    public final int charset;
    /** The cursor. */
    public int pos;
    /** Whether the last {@link #next} met an invalid sequence. */
    public boolean failure;

    public CharReader(byte[] str, int length, int charset) {
        this.str = str;
        this.length = length;
        this.charset = charset;
    }

    private int at(int i) {
        return str[i] & 0xFF;
    }

    private int fail(int at, int advance) {
        pos = at + advance;
        failure = true;
        return 0;
    }

    /** get_next_char: the character at pos, advancing pos; on an invalid sequence, failure and how far to skip. */
    public int next() {
        failure = false;
        int p = pos;
        if (p >= length) {
            return fail(p, 1);
        }
        int c = at(p);
        int avail = length - p;
        switch (charset) {
            case HtmlTables.CS_UTF_8: {
                if (c < 0x80) {
                    pos = p + 1;
                    return c;
                } else if (c < 0xC2) {
                    return fail(p, 1);
                } else if (c < 0xE0) {
                    if (avail < 2) {
                        return fail(p, 1);
                    }
                    if (!utf8Trail(at(p + 1))) {
                        return fail(p, utf8Lead(at(p + 1)) ? 1 : 2);
                    }
                    int ch = (c & 0x1F) << 6 | at(p + 1) & 0x3F;
                    if (ch < 0x80) {
                        return fail(p, 2);
                    }
                    pos = p + 2;
                    return ch;
                } else if (c < 0xF0) {
                    if (avail < 3 || !utf8Trail(at(p + 1)) || !utf8Trail(at(p + 2))) {
                        if (avail < 2 || utf8Lead(at(p + 1))) {
                            return fail(p, 1);
                        } else if (avail < 3 || utf8Lead(at(p + 2))) {
                            return fail(p, 2);
                        }
                        return fail(p, 3);
                    }
                    int ch = (c & 0x0F) << 12 | (at(p + 1) & 0x3F) << 6 | at(p + 2) & 0x3F;
                    if (ch < 0x800 || ch >= 0xD800 && ch <= 0xDFFF) {
                        return fail(p, 3);
                    }
                    pos = p + 3;
                    return ch;
                } else if (c < 0xF5) {
                    if (avail < 4 || !utf8Trail(at(p + 1)) || !utf8Trail(at(p + 2)) || !utf8Trail(at(p + 3))) {
                        if (avail < 2 || utf8Lead(at(p + 1))) {
                            return fail(p, 1);
                        } else if (avail < 3 || utf8Lead(at(p + 2))) {
                            return fail(p, 2);
                        } else if (avail < 4 || utf8Lead(at(p + 3))) {
                            return fail(p, 3);
                        }
                        return fail(p, 4);
                    }
                    int ch = (c & 0x07) << 18 | (at(p + 1) & 0x3F) << 12 | (at(p + 2) & 0x3F) << 6
                            | at(p + 3) & 0x3F;
                    if (ch < 0x10000 || ch > 0x10FFFF) {
                        return fail(p, 4);
                    }
                    pos = p + 4;
                    return ch;
                }
                return fail(p, 1);
            }
            case HtmlTables.CS_BIG5:
                if (c >= 0x81 && c <= 0xFE) {
                    if (avail < 2) {
                        return fail(p, 1);
                    }
                    int next = at(p + 1);
                    if (next >= 0x40 && next <= 0x7E || next >= 0xA1 && next <= 0xFE) {
                        pos = p + 2;
                        return c << 8 | next;
                    }
                    return fail(p, 1);
                }
                pos = p + 1;
                return c;
            case HtmlTables.CS_BIG5HKSCS:
                if (c >= 0x81 && c <= 0xFE) {
                    if (avail < 2) {
                        return fail(p, 1);
                    }
                    int next = at(p + 1);
                    if (next >= 0x40 && next <= 0x7E || next >= 0xA1 && next <= 0xFE) {
                        pos = p + 2;
                        return c << 8 | next;
                    } else if (next != 0x80 && next != 0xFF) {
                        return fail(p, 1);
                    }
                    return fail(p, 2);
                }
                pos = p + 1;
                return c;
            case HtmlTables.CS_GB2312:
                if (c >= 0xA1 && c <= 0xFE) {
                    if (avail < 2) {
                        return fail(p, 1);
                    }
                    int next = at(p + 1);
                    if (gb2312Trail(next)) {
                        pos = p + 2;
                        return c << 8 | next;
                    } else if (gb2312Lead(next)) {
                        return fail(p, 1);
                    }
                    return fail(p, 2);
                } else if (gb2312Lead(c)) {
                    pos = p + 1;
                    return c;
                }
                return fail(p, 1);
            case HtmlTables.CS_SJIS:
                if (c >= 0x81 && c <= 0x9F || c >= 0xE0 && c <= 0xFC) {
                    if (avail < 2) {
                        return fail(p, 1);
                    }
                    int next = at(p + 1);
                    if (sjisTrail(next)) {
                        pos = p + 2;
                        return c << 8 | next;
                    } else if (sjisLead(next)) {
                        return fail(p, 1);
                    }
                    return fail(p, 2);
                } else if (c < 0x80 || c >= 0xA1 && c <= 0xDF) {
                    pos = p + 1;
                    return c;
                }
                return fail(p, 1);
            case HtmlTables.CS_EUCJP:
                if (c >= 0xA1 && c <= 0xFE) {
                    if (avail < 2) {
                        return fail(p, 1);
                    }
                    int next = at(p + 1);
                    if (next >= 0xA1 && next <= 0xFE) {
                        pos = p + 2;
                        return c << 8 | next;
                    }
                    return fail(p, next != 0xA0 && next != 0xFF ? 1 : 2);
                } else if (c == 0x8E) {
                    if (avail < 2) {
                        return fail(p, 1);
                    }
                    int next = at(p + 1);
                    if (next >= 0xA1 && next <= 0xDF) {
                        pos = p + 2;
                        return c << 8 | next;
                    }
                    return fail(p, next != 0xA0 && next != 0xFF ? 1 : 2);
                } else if (c == 0x8F) {
                    if (avail < 3 || !(at(p + 1) >= 0xA1 && at(p + 1) <= 0xFE)
                            || !(at(p + 2) >= 0xA1 && at(p + 2) <= 0xFE)) {
                        if (avail < 2 || at(p + 1) != 0xA0 && at(p + 1) != 0xFF) {
                            return fail(p, 1);
                        } else if (avail < 3 || at(p + 2) != 0xA0 && at(p + 2) != 0xFF) {
                            return fail(p, 2);
                        }
                        return fail(p, 3);
                    }
                    pos = p + 3;
                    return c << 16 | at(p + 1) << 8 | at(p + 2);
                } else if (c != 0xA0 && c != 0xFF) {
                    pos = p + 1;
                    return c;
                }
                return fail(p, 1);
            default:
                pos = p + 1;
                return c;
        }
    }
}
