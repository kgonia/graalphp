package pl.codeloom.php.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * ext/standard's CSV parsing and formatting (file.c's php_fgetcsv and php_fputcsv): str_getcsv() parses one string,
 * fgetcsv() a stream's line and, for an enclosure that spans lines, the lines after it; fputcsv() writes one line.
 * Characters are php_mblen's: a UTF-8 LC_CTYPE ({@link PhpHost#multibyteCtype}) reads a multibyte character whole.
 */
public final class CsvCore {
    private CsvCore() {
    }

    /** PHP_CSV_NO_ESCAPE: an empty $escape. */
    public static final int NO_ESCAPE = -1;

    /** A separator or enclosure argument (null when not passed: missing): one byte, else php-src's ValueError. */
    public static byte character(PhpHost host, byte[] given, String function, int argument, String name,
                                 byte missing) {
        if (given == null) {
            return missing;
        }
        if (given.length != 1) {
            throw host.error("ValueError", function + "(): Argument #" + argument + " ($" + name
                    + ") must be a single character");
        }
        return given[0];
    }

    /**
     * php_csv_handle_escape_argument: the escape character, or NO_ESCAPE for ""; not passed (null) is deprecated
     * and '\\'.
     */
    public static int escape(PhpHost host, byte[] given, String function, int argument) {
        if (given == null) {
            host.deprecated(function + "(): the $escape parameter must be provided as its default value will change");
            return '\\';
        }
        if (given.length > 1) {
            throw host.error("ValueError", function + "(): Argument #" + argument + " ($escape) must be empty or a "
                    + "single character");
        }
        return given.length == 0 ? NO_ESCAPE : given[0] & 0xFF;
    }

    /**
     * glibc's mblen() in C.UTF-8 (php_mblen of a non-ZTS build): the length of the character at i (s ends at end),
     * 0 for NUL, -1 for an invalid or incomplete one. glibc's decoder takes the 5- and 6-byte forms (up to
     * 0x7FFFFFFF) and refuses overlong forms and surrogates.
     */
    public static int mblen(byte[] s, int i, int end) {
        int ch = s[i] & 0xFF;
        if (ch < 0x80) {
            return ch == 0 ? 0 : 1;
        }
        int count;
        if (ch >= 0xC2 && ch < 0xE0) {
            count = 2;
            ch &= 0x1F;
        } else if ((ch & 0xF0) == 0xE0) {
            count = 3;
            ch &= 0x0F;
        } else if ((ch & 0xF8) == 0xF0) {
            count = 4;
            ch &= 0x07;
        } else if ((ch & 0xFC) == 0xF8) {
            count = 5;
            ch &= 0x03;
        } else if ((ch & 0xFE) == 0xFC) {
            count = 6;
            ch &= 0x01;
        } else {
            return -1;
        }
        if (i + count > end) {
            return -1;
        }
        for (int k = 1; k < count; k++) {
            int trail = s[i + k] & 0xFF;
            if ((trail & 0xC0) != 0x80) {
                return -1;
            }
            ch = (ch << 6) | (trail & 0x3F);
        }
        if ((count > 2 && (ch >>> (5 * count - 4)) == 0) || (ch >= 0xD800 && ch <= 0xDFFF)) {
            return -1;
        }
        return count;
    }

    /** php_mblen as php_fgetcsv calls it: 1 for a NUL, the character's length in a UTF-8 LC_CTYPE. */
    private static int length(byte[] s, int i, int limit, boolean utf8) {
        return i >= limit ? 0 : s[i] == 0 || !utf8 ? 1 : mblen(s, i, limit);
    }

    /** php_fgetcsv_lookup_trailing_spaces: where a final \r\n, \r or \n of s[from, from + length) begins. */
    private static int trailing(byte[] s, int from, int length, boolean utf8) {
        int last0 = 0;
        int last1 = 0;
        int p = from;
        int end = from + length;
        while (p < end) {
            int n = length(s, p, end, utf8);
            if (n == 0) {
                break;
            }
            if (n < 0) {
                n = 1;
            } else {
                last0 = last1;
                last1 = s[p] & 0xFF;
            }
            p += n;
        }
        if (last1 == '\n' && last0 == '\r') {
            return p - 2;
        }
        return last1 == '\n' || last1 == '\r' ? p - 1 : p;
    }

    private static int at(byte[] bytes, int index) {
        return index < bytes.length ? bytes[index] & 0xff : 0;
    }

    private static boolean isSpace(int c) {
        return c == ' ' || c >= 9 && c <= 13;
    }

    /**
     * php_fgetcsv: the fields of line as a new host array (owned), or null for a blank line. With a stream, an
     * enclosure still open at the line's end takes the stream's next lines (str_getcsv has none).
     */
    public static Object parse(PhpHost host, PhpStream stream, byte[] line, byte delimiter, byte enclosure, int escape,
                               boolean utf8) {
        byte[] buf = Arrays.copyOf(line, line.length + 1); // the NUL after the line, which C reads
        int bufLength = line.length;
        int limit = trailing(buf, 0, bufLength, utf8);
        int lineEnd = limit;
        int lineEndLength = bufLength - limit;
        Object values = host.newArray(0);
        boolean firstField = true;
        int bptr = 0;
        int inc;
        int d = delimiter & 0xFF;
        int e = enclosure & 0xFF;
        do {
            ByteArrayOutputStream temp = new ByteArrayOutputStream();
            inc = length(buf, bptr, limit, utf8);
            if (inc == 1) {
                int tmp = bptr;
                while (at(buf, tmp) != d && isSpace(at(buf, tmp))) {
                    tmp++;
                }
                if (at(buf, tmp) == e && tmp < limit) {
                    bptr = tmp;
                }
            }
            if (firstField && bptr == lineEnd) {
                host.release(values);
                return null;
            }
            firstField = false;
            int compEnd;
            if (inc != 0 && at(buf, bptr) == e) {
                int state = 0;
                bptr++;
                int hunk = bptr;
                enclosed:
                while (true) {
                    if (inc == 0) {
                        if (state == 2) {
                            temp.write(buf, hunk, bptr - hunk - 1);
                            hunk = bptr;
                            break;
                        }
                        if (state == 1) {
                            temp.write(buf, hunk, bptr - hunk);
                            hunk = bptr;
                        }
                        if (hunk != lineEnd) {
                            temp.write(buf, hunk, bptr - hunk);
                            hunk = bptr;
                        }
                        temp.write(buf, lineEnd, lineEndLength);
                        byte[] next = stream == null ? null : stream.readLine(-1);
                        if (next == null) {
                            // the enclosure is unterminated: what follows it to the end is the last field
                            if (bptr > limit) {
                                if (hunk == bptr) {
                                    hunk--;
                                }
                                bptr--;
                            }
                            break;
                        }
                        buf = Arrays.copyOf(next, next.length + 1);
                        bufLength = next.length;
                        bptr = 0;
                        hunk = 0;
                        limit = trailing(buf, 0, bufLength, utf8);
                        lineEnd = limit;
                        lineEndLength = bufLength - limit;
                        state = 0;
                    } else if (inc < 0 || inc == 1) {
                        if (state == 1) {
                            bptr++;
                            state = 0;
                        } else if (state == 2) {
                            if (at(buf, bptr) != e) {
                                temp.write(buf, hunk, bptr - hunk - 1);
                                hunk = bptr;
                                break enclosed;
                            }
                            temp.write(buf, hunk, bptr - hunk);
                            bptr++;
                            hunk = bptr;
                            state = 0;
                        } else {
                            if (at(buf, bptr) == e) {
                                state = 2;
                            } else if (escape != NO_ESCAPE && at(buf, bptr) == escape) {
                                state = 1;
                            }
                            bptr++;
                        }
                    } else {
                        if (state == 2) {
                            temp.write(buf, hunk, bptr - hunk - 1);
                            hunk = bptr;
                            break;
                        } else if (state == 1) {
                            bptr += inc;
                            temp.write(buf, hunk, bptr - hunk);
                            hunk = bptr;
                            state = 0;
                        } else {
                            bptr += inc;
                        }
                    }
                    inc = length(buf, bptr, limit, utf8);
                }
                // the delimiter
                while (inc != 0) {
                    if (inc < 0) {
                        inc = 1;
                    }
                    if (inc == 1 && at(buf, bptr) == d) {
                        break;
                    }
                    bptr += inc;
                    inc = length(buf, bptr, limit, utf8);
                }
                temp.write(buf, hunk, bptr - hunk);
                bptr += inc;
                compEnd = temp.size();
            } else {
                int hunk = bptr;
                while (inc != 0) {
                    if (inc < 0) {
                        inc = 1;
                    }
                    if (inc == 1 && at(buf, bptr) == d) {
                        break;
                    }
                    bptr += inc;
                    inc = length(buf, bptr, limit, utf8);
                }
                temp.write(buf, hunk, bptr - hunk);
                byte[] field = temp.toByteArray();
                compEnd = trailing(field, 0, field.length, utf8);
                if (at(buf, bptr) == d) {
                    bptr++;
                }
            }
            host.appendOwned(values, host.string(Arrays.copyOf(temp.toByteArray(), compEnd)));
        } while (inc > 0);
        return values;
    }

    /**
     * php_fputcsv's line: each field as a string (zval_get_tmp_string: the host's conversion), enclosed when it
     * holds the delimiter, the enclosure, the escape character, a line break, a tab or a space; then eol ("\n"
     * when null).
     */
    public static byte[] format(PhpHost host, Object fields, byte delimiter, byte enclosure, int escape, byte[] eol,
                                Throwable[] pending) {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int count = host.size(fields);
        int i = 0;
        for (int p = host.first(fields); p >= 0; p = host.next(fields, p)) {
            byte[] field = element(host, host.valueAt(fields, p), pending);
            if (contains(field, delimiter) || contains(field, enclosure)
                    || escape != NO_ESCAPE && contains(field, (byte) escape) || contains(field, (byte) '\n')
                    || contains(field, (byte) '\r') || contains(field, (byte) '\t') || contains(field, (byte) ' ')) {
                boolean escaped = false;
                line.write(enclosure);
                for (byte c : field) {
                    if (escape != NO_ESCAPE && (c & 0xFF) == escape) {
                        escaped = true;
                    } else if (!escaped && c == enclosure) {
                        line.write(enclosure);
                    } else {
                        escaped = false;
                    }
                    line.write(c);
                }
                line.write(enclosure);
            } else {
                line.writeBytes(field);
            }
            if (++i != count) {
                line.write(delimiter);
            }
        }
        if (eol == null) {
            line.write('\n');
        } else {
            line.writeBytes(eol);
        }
        return line.toByteArray();
    }

    /**
     * zval_get_tmp_string of an element in a loop that php-src goes on with after a throw (fputcsv's fields,
     * file_put_contents' array): the element whose conversion threw is "", and so is every later object, whose
     * __toString zend_call_function no longer calls while the exception is pending; the first throw is kept in
     * pending[0] for the caller to rethrow once its loop and write are done. A later throw (a handler php-src
     * wouldn't call with one pending) is given up: the first is the one PHP raises.
     */
    static byte[] element(PhpHost host, Object element, Throwable[] pending) {
        if (pending[0] != null && host.isObject(host.deref(element))) {
            return new byte[0];
        }
        try {
            return host.toBytes(element);
        } catch (RuntimeException | Error e) {
            keep(host, e, pending);
            return new byte[0];
        }
    }

    /**
     * A throw while the loop goes on: the first is kept in pending[0]; a later one is cleared (zend_clear_exception),
     * unless it isn't a PHP exception, which goes on with the first as its previous.
     */
    static void keep(PhpHost host, Throwable thrown, Throwable[] pending) {
        if (pending[0] == null) {
            pending[0] = thrown;
            // EG(exception) is set from here on: no handler runs until the builtin is done ({@link #done})
            host.exceptionPending(true);
            return;
        }
        Throwable raise = host.cleared(thrown);
        if (raise != null) {
            pending[0] = host.chained(raise, pending[0]);
        }
    }

    /**
     * The end of a builtin that kept a throw in pending[0] (fputcsv, file_put_contents): a throw from its write or
     * diagnostics is kept the same way, then the kept one is raised.
     */
    static RuntimeException settle(PhpHost host, Throwable thrown, Throwable[] pending) {
        keep(host, thrown, pending);
        PhpHost.propagate(pending[0]);
        throw new IllegalStateException("unreachable");
    }

    /** The builtin that kept a throw in pending[0] is done with it (raised or not): handlers may run again. */
    static void done(PhpHost host, Throwable[] pending) {
        if (pending[0] != null) {
            host.exceptionPending(false);
        }
    }

    private static boolean contains(byte[] field, byte c) {
        for (byte b : field) {
            if (b == c) {
                return true;
            }
        }
        return false;
    }
}
