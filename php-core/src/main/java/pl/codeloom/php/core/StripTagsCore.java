package pl.codeloom.php.core;

/**
 * strip_tags(): php-src's php_strip_tags_ex state machine and php_tag_find (ext/standard/string.c), over bytes. The
 * shared core's: Truffle PHP's StripTags and B1's text builtins call it.
 */
public final class StripTagsCore {
    private StripTagsCore() {
    }

    /** isspace() in the C locale. */
    private static boolean isSpace(int c) {
        return c == ' ' || c >= '\t' && c <= '\r';
    }

    private static int lower(int c) {
        return c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : c;
    }

    /**
     * strip_tags's allowed tags given as an array: each element as a string (zval_get_string: an object's
     * __toString, an array's "Array" with its warning), "&lt;tag&gt;" by "&lt;tag&gt;"; null for an empty array
     * (no allow list at all).
     */
    public static byte[] allowList(PhpHost host, Object tags) {
        ByteSink list = new ByteSink();
        for (int p = host.first(tags); p >= 0; p = host.next(tags, p)) {
            list.write('<').write(host.toBytes(host.valueAt(tags, p))).write('>');
        }
        return list.length() == 0 ? null : list.toByteArray();
    }

    /**
     * php_strip_tags_ex: the text without its tags, PHP code and comments; a tag whose name the allow list (null:
     * none) names is kept. allowTagSpaces (FILTER_SANITIZE_STRING's) also takes a '&lt;' followed by whitespace as a
     * tag's start, where strip_tags() keeps it as text.
     */
    public static byte[] strip(byte[] buf, byte[] allow, boolean allowTagSpaces) {
        byte[] allowed = allow == null ? null : lowered(allow);
        int end = buf.length;
        ByteSink out = new ByteSink(end);
        ByteSink tag = allowed == null ? null : new ByteSink();
        int depth = 0;
        int inQuote = 0;
        int state = 0;
        int br = 0;
        int lc = 0;
        boolean isXml = false;
        for (int p = 0; p < end; p++) {
            int c = buf[p];
            // *(p + 1) of the NUL-terminated copy
            boolean spaceNext = p + 1 < end && isSpace(buf[p + 1]);
            switch (state) {
                case 0 -> {
                    if (c == 0) {
                        break;
                    } else if (c == '<') {
                        if (inQuote != 0) {
                            break;
                        }
                        if (spaceNext && !allowTagSpaces) {
                            out.write(c);
                            break;
                        }
                        lc = '<';
                        state = 1;
                        if (tag != null) {
                            tag.write('<');
                        }
                    } else if (c == '>') {
                        if (depth != 0) {
                            depth--;
                        } else if (inQuote == 0) {
                            out.write(c);
                        }
                    } else {
                        out.write(c);
                    }
                }
                case 1 -> {
                    if (c == 0) {
                        break;
                    } else if (c == '<') {
                        if (inQuote != 0) {
                            break;
                        }
                        if (spaceNext && !allowTagSpaces) {
                            if (tag != null) {
                                tag.write(c);
                            }
                            break;
                        }
                        depth++;
                    } else if (c == '>') {
                        if (depth != 0) {
                            depth--;
                            break;
                        }
                        if (inQuote != 0) {
                            break;
                        }
                        lc = '>';
                        if (isXml && p >= 1 && buf[p - 1] == '-') {
                            break;
                        }
                        inQuote = 0;
                        state = 0;
                        isXml = false;
                        if (tag != null) {
                            tag.write('>');
                            if (tagFound(tag.buffer(), tag.length(), allowed)) {
                                out.write(tag.buffer(), 0, tag.length());
                            }
                            tag.reset();
                        }
                    } else if (c == '"' || c == '\'') {
                        if (p != 0 && (inQuote == 0 || c == inQuote)) {
                            inQuote = inQuote != 0 ? 0 : c;
                        }
                        if (tag != null) {
                            tag.write(c);
                        }
                    } else if (c == '!' && p >= 1 && buf[p - 1] == '<') {
                        state = 3;
                        lc = c;
                    } else if (c == '?' && p >= 1 && buf[p - 1] == '<') {
                        br = 0;
                        state = 2;
                    } else if (tag != null) {
                        tag.write(c);
                    }
                }
                case 2 -> {
                    if (c == '(') {
                        if (lc != '"' && lc != '\'') {
                            lc = '(';
                            br++;
                        }
                    } else if (c == ')') {
                        if (lc != '"' && lc != '\'') {
                            lc = ')';
                            br--;
                        }
                    } else if (c == '>') {
                        if (depth != 0) {
                            depth--;
                        } else if (inQuote == 0 && br == 0 && p >= 1 && lc != '"' && buf[p - 1] == '?') {
                            inQuote = 0;
                            state = 0;
                            if (tag != null) {
                                tag.reset();
                            }
                        }
                    } else if (c == '"' || c == '\'') {
                        if (p >= 1 && buf[p - 1] != '\\') {
                            if (lc == c) {
                                lc = 0;
                            } else if (lc != '\\') {
                                lc = c;
                            }
                            if (p != 0 && (inQuote == 0 || c == inQuote)) {
                                inQuote = inQuote != 0 ? 0 : c;
                            }
                        }
                    } else if ((c == 'l' || c == 'L') && p > 4 && (buf[p - 1] == 'm' || buf[p - 1] == 'M')
                            && (buf[p - 2] == 'x' || buf[p - 2] == 'X') && buf[p - 3] == '?' && buf[p - 4] == '<') {
                        // "<?xml": back to HTML
                        state = 1;
                        isXml = true;
                    }
                }
                case 3 -> {
                    if (c == '>') {
                        if (depth != 0) {
                            depth--;
                        } else if (inQuote == 0) {
                            state = 0;
                            if (tag != null) {
                                tag.reset();
                            }
                        }
                    } else if (c == '"' || c == '\'') {
                        if (p != 0 && buf[p - 1] != '\\' && (inQuote == 0 || c == inQuote)) {
                            inQuote = inQuote != 0 ? 0 : c;
                        }
                    } else if (c == '-' && p >= 2 && buf[p - 1] == '-' && buf[p - 2] == '!') {
                        state = 4;
                    } else if ((c == 'E' || c == 'e') && p > 6 && doctype(buf, p)) {
                        // the !DOCTYPE exception
                        state = 1;
                    }
                }
                default -> {
                    if (c == '>' && inQuote == 0 && p >= 2 && buf[p - 1] == '-' && buf[p - 2] == '-') {
                        state = 0;
                        if (tag != null) {
                            tag.reset();
                        }
                    }
                }
            }
        }
        return out.toByteArray();
    }

    /** "doctyp" (any case) before p. */
    private static boolean doctype(byte[] b, int p) {
        byte[] word = {'d', 'o', 'c', 't', 'y', 'p'};
        for (int i = 0; i < 6; i++) {
            if (lower(b[p - 6 + i]) != word[i]) {
                return false;
            }
        }
        return true;
    }

    /** zend_str_tolower_dup_ex: ASCII letters lowered. */
    private static byte[] lowered(byte[] s) {
        byte[] copy = s.clone();
        for (int i = 0; i < copy.length; i++) {
            copy[i] = (byte) lower(copy[i]);
        }
        return copy;
    }

    /**
     * php_tag_find: the tag normalized (lowered, "&lt;a whatever&gt;" as "&lt;a&gt;", "&lt;/tag&gt;" and
     * "&lt;tag/&gt;" as "&lt;tag&gt;") must occur in the allow list, a C string (up to its first NUL).
     */
    private static boolean tagFound(byte[] tag, int length, byte[] set) {
        ByteSink norm = new ByteSink(length + 1);
        boolean started = false;
        for (int t = 0; t < length; t++) {
            int c = lower(tag[t]);
            if (c == '<') {
                norm.write(c);
            } else if (c == '>') {
                break;
            } else if (!isSpace(c)) {
                started = true;
                // a '/' right after '<' or right before '>' goes (the C reads past the buffer as NUL)
                int before = t > 0 ? tag[t - 1] : 0;
                int after = t + 1 < length ? tag[t + 1] : 0;
                if (c != '/' || before != '<' && after != '>') {
                    norm.write(c);
                }
            } else if (started) {
                break;
            }
        }
        norm.write('>');
        return indexOf(set, cLength(set), norm.buffer(), norm.length()) >= 0;
    }

    private static int cLength(byte[] s) {
        for (int i = 0; i < s.length; i++) {
            if (s[i] == 0) {
                return i;
            }
        }
        return s.length;
    }

    private static int indexOf(byte[] haystack, int haystackLength, byte[] needle, int needleLength) {
        outer:
        for (int i = 0; i + needleLength <= haystackLength; i++) {
            for (int j = 0; j < needleLength; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
