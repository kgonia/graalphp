package pl.codeloom.php.core;

import java.io.IOException;
import java.util.Arrays;

/**
 * An open stream, as php-src's php_stream (main/streams/streams.c): a read buffer and a logical position over the
 * wrapper's raw operations. Reads fill the buffer a chunk at a time; fgets, fread, fseek, ftell, feof and writes
 * after reads behave as php-src's, including what stays buffered when the file changes underneath. The wrappers are
 * {@link PhpStreams}' (plain files, php://memory and temp, the standard streams, php://output, directories) and the
 * host's own (Truffle PHP's sockets and pipes).
 */
public abstract class PhpStream {
    /** php-src's stream chunk size: a stream's read buffer fills this much at a time. */
    static final int CHUNK = 8192;
    public static final int SEEK_SET = 0;
    public static final int SEEK_CUR = 1;
    public static final int SEEK_END = 2;
    /** PHP_STREAM_OPTION_RETURN_NOTIMPL. */
    public static final int OPTION_NOT_IMPLEMENTED = -2;
    static final byte[] EMPTY = new byte[0];

    /** The mode stream_get_meta_data() reports. */
    public final String mode;
    /** The path it was opened with (stream->orig_path), or null (a directory's: no "uri" entry). */
    public final String uri;
    private byte[] buffer = EMPTY;
    private int readPos;
    private int writePos;
    /** stream->position: ftell(); -1 after some failed seeks, as in php-src. */
    protected long position;
    /** stream->eof: set when a raw read returns nothing. */
    protected boolean eof;
    /**
     * stream->has_buffered_data: set while a read has taken bytes from the buffer, so a socket's raw read doesn't
     * wait for more (php_sockop_read).
     */
    protected boolean hasBufferedData;
    /** stream->ctx: the context the stream was opened with, or null (plain files have none). */
    public StreamContextCore context;
    /**
     * stream->res: the resource _php_stream_alloc registered for it (every stream has one, an internal one too, so
     * each takes a resource id), or null until registered.
     */
    PhpResource resource;
    /**
     * The notice a raw operation raised (php_stdiop_read's "Read of n bytes failed ..."), without the function's
     * name, until the builtin that called reports it ({@link #takeFailure}).
     */
    protected String failure;
    private boolean closed;

    protected PhpStream(String mode, String uri) {
        this.mode = mode;
        this.uri = uri;
    }

    // ---- the wrapper's operations (php_stream_ops) ----

    /** read(2): the count read, 0 at the end of the data (setting eof), or -1 on an error. */
    protected abstract int rawRead(byte[] into, int offset, int length);

    /** write(2): the count written, or -1 on an error. */
    protected abstract int rawWrite(byte[] bytes, int offset, int length);

    /** lseek for SEEK_SET or SEEK_END: 0 with position updated, or -1. Only called when seekable. */
    protected int rawSeek(long offset, int whence) {
        return -1;
    }

    public boolean seekable() {
        return false;
    }

    /** Reads bypass the buffer, as php-src's PHP_STREAM_FLAG_NO_BUFFER (memory and temp streams). */
    protected boolean unbuffered() {
        return false;
    }

    /** fread keeps reading to the length asked, as php-src does only for plain files, memory and temp. */
    protected boolean greedy() {
        return true;
    }

    protected void rawClose() throws IOException {
    }

    /** stream_get_meta_data()'s wrapper_type, or null for a stream without a wrapper (a socket). */
    public abstract String wrapperType();

    public abstract String streamType();

    /** ftruncate(): true, false, or null if the stream can't be truncated ("Can't truncate this stream!"). */
    public Boolean truncate(long size) {
        return null;
    }

    /** fstat(): the 13 values of {@link PhpFile#stat}, or null when the stream has no stat. */
    public long[] stat() {
        return null;
    }

    /** The bytes left from the position to the end as fstat's size tells them, or -1 when it can't. */
    protected long remainingHint() {
        return -1;
    }

    /** flock() support: false for streams without locking (php://memory, php://output, ...). */
    public boolean lockable() {
        return false;
    }

    /**
     * PHP_STREAM_OPTION_CHECK_LIVENESS with no wait, as php_stream_eof asks it: false when the wrapper finds the
     * stream dead (a socket's peer closed it); streams without the option are alive.
     */
    protected boolean alive() {
        return true;
    }

    /**
     * PHP_STREAM_OPTION_META_DATA_API: adds the wrapper's own entries to stream_get_meta_data()'s array (a host
     * array); false if the wrapper has none, for the generic timed_out, blocked and eof.
     */
    protected boolean populateMeta(PhpHost host, Object meta) {
        return false;
    }

    /** PHP_STREAM_OPTION_BLOCKING: the old mode (1 or 0), or OPTION_NOT_IMPLEMENTED; -1 on an error. */
    public int setBlocking(boolean block) {
        return OPTION_NOT_IMPLEMENTED;
    }

    /** PHP_STREAM_OPTION_READ_TIMEOUT: false where the wrapper has no timeout. */
    public boolean setReadTimeout(long seconds, long microseconds) {
        return false;
    }

    // ---- php-src's buffered layer ----

    /** ftell()'s position, -1 when unknown. */
    public final long position() {
        return position;
    }

    /** Whether fclose (or the request's end) closed the stream. */
    public final boolean isClosed() {
        return closed;
    }

    /** The notice the last raw operation left, taken (null if none). */
    public final String takeFailure() {
        String taken = failure;
        failure = null;
        return taken;
    }

    /** _php_stream_eof: not with data buffered; otherwise asks the wrapper whether the stream is alive. */
    public final boolean atEof() {
        if (writePos - readPos > 0) {
            return false;
        }
        if (!eof && !alive()) {
            eof = true;
        }
        return eof;
    }

    public final int unreadBytes() {
        return writePos - readPos;
    }

    /** _php_stream_fill_read_buffer: makes size bytes available if the wrapper has them; false on an error. */
    private boolean fill(int size) {
        if (writePos - readPos >= size) {
            return true;
        }
        if (buffer.length - writePos < CHUNK) {
            if (writePos > readPos) {
                System.arraycopy(buffer, readPos, buffer, 0, writePos - readPos);
            }
            writePos -= readPos;
            readPos = 0;
        }
        if (buffer.length - writePos < CHUNK) {
            buffer = Arrays.copyOf(buffer, buffer.length + CHUNK);
        }
        int n = rawRead(buffer, writePos, buffer.length - writePos);
        if (n < 0) {
            return false;
        }
        writePos += n;
        return true;
    }

    /** _php_stream_read: up to size bytes, or null if the first read failed. */
    public final byte[] read(int size) {
        byte[] out = new byte[Math.min(size, CHUNK)];
        int didread = 0;
        while (size > 0) {
            int available = writePos - readPos;
            if (available > 0) {
                int n = Math.min(available, size);
                out = room(out, didread + n);
                System.arraycopy(buffer, readPos, out, didread, n);
                readPos += n;
                size -= n;
                didread += n;
                hasBufferedData = true;
            }
            if (size == 0) {
                break;
            }
            int got;
            if (unbuffered()) {
                int want = Math.min(size, Math.max(CHUNK, out.length - didread));
                out = room(out, didread + want);
                got = rawRead(out, didread, want);
                if (got < 0) {
                    if (didread == 0) {
                        return null;
                    }
                    break;
                }
            } else {
                if (!fill(size)) {
                    if (didread == 0) {
                        return null;
                    }
                    break;
                }
                got = Math.min(writePos - readPos, size);
                if (got > 0) {
                    out = room(out, didread + got);
                    System.arraycopy(buffer, readPos, out, didread, got);
                    readPos += got;
                }
            }
            if (got <= 0) {
                break;
            }
            didread += got;
            size -= got;
            hasBufferedData = true;
            if (!greedy()) {
                break;
            }
        }
        if (didread > 0) {
            hasBufferedData = false;
        }
        position += didread;
        return didread == out.length ? out : Arrays.copyOf(out, didread);
    }

    /** _php_stream_get_line: up to and including \n, at most limit bytes (-1: no limit); null if none. */
    public final byte[] readLine(int limit) {
        byte[] line = EMPTY;
        int total = 0;
        for (;;) {
            int available = writePos - readPos;
            if (available > 0) {
                int n = available;
                boolean done = false;
                for (int i = readPos; i < writePos; i++) {
                    if (buffer[i] == '\n') {
                        n = i - readPos + 1;
                        done = true;
                        break;
                    }
                }
                if (limit >= 0 && n >= limit - total) {
                    n = limit - total;
                    done = true;
                }
                line = room(line, total + n);
                System.arraycopy(buffer, readPos, line, total, n);
                position += n;
                readPos += n;
                total += n;
                if (done) {
                    break;
                }
            } else if (eof) {
                break;
            } else {
                fill(limit < 0 ? CHUNK : Math.min(limit - total, CHUNK));
                if (writePos - readPos == 0) {
                    break;
                }
            }
        }
        return total == 0 ? null : total == line.length ? line : Arrays.copyOf(line, total);
    }

    /** _php_stream_write: the count written, or -1 if nothing could be. */
    public final int write(byte[] bytes) {
        if (bytes.length == 0) {
            return 0;
        }
        if (seekable() && readPos != writePos) {
            readPos = 0;
            writePos = 0;
            rawSeek(position, SEEK_SET);
        }
        int done = 0;
        while (done < bytes.length) {
            int n = rawWrite(bytes, done, bytes.length - done);
            if (n <= 0) {
                return done == 0 ? n : done;
            }
            done += n;
            position += n;
        }
        return done;
    }

    /** _php_stream_seek: 0 or -1. */
    public final int seek(long offset, int whence) {
        if (!unbuffered()) {
            if (whence == SEEK_CUR && offset > 0 && offset <= writePos - readPos) {
                readPos += (int) offset;
                position += offset;
                eof = false;
                return 0;
            }
            if (whence == SEEK_SET && offset > position && offset <= position + writePos - readPos) {
                readPos += (int) (offset - position);
                position = offset;
                eof = false;
                return 0;
            }
        }
        if (seekable()) {
            long target = offset;
            int mode = whence;
            if (whence == SEEK_CUR) {
                // _php_stream_seek: an offset past ZEND_LONG_MAX saturates there; a target before the start goes
                // on to the stream's own seek (only a SEEK_SET given as such is refused below)
                target = offset > Long.MAX_VALUE - position ? Long.MAX_VALUE : position + offset;
                mode = SEEK_SET;
            } else if (whence == SEEK_SET && offset < 0) {
                return -1;
            }
            int result = rawSeek(target, mode);
            if (result == 0) {
                eof = false;
            }
            readPos = 0;
            writePos = 0;
            return result;
        }
        if (whence == SEEK_CUR && offset >= 0) {
            long left = offset;
            while (left > 0) {
                byte[] skipped = read((int) Math.min(left, 1024));
                if (skipped == null || skipped.length == 0) {
                    return -1;
                }
                left -= skipped.length;
            }
            eof = false;
            return 0;
        }
        return -1;
    }

    /**
     * _php_stream_copy_to_mem: up to maxLength bytes (-1: to the end). As php-src, a whole plain file is read into
     * one array sized from its fstat, instead of through the buffer and arrays that double.
     */
    public final byte[] readAll(long maxLength) {
        if (maxLength == 0) {
            return EMPTY;
        }
        boolean small = maxLength > 0 && maxLength < 4 * CHUNK;
        byte[] out = EMPTY;
        int length = 0;
        long hint = maxLength < 0 && writePos == readPos ? remainingHint() : -1;
        if (hint > 0 && hint < Integer.MAX_VALUE - 8) {
            out = new byte[(int) hint];
            while (length < out.length) {
                int n = rawRead(out, length, out.length - length);
                if (n <= 0) {
                    break;
                }
                length += n;
            }
            position += length;
            if (length < out.length) {
                return Arrays.copyOf(out, length);
            }
            if (remainingHint() == 0) {
                // the read that would return nothing: it sets eof, as the loop below would
                eof = true;
                return out;
            }
            // the file grew since its fstat: what follows is read as before
        }
        while (maxLength < 0 || length < maxLength) {
            if (small && atEof()) {
                break;
            }
            long want = maxLength < 0 ? Integer.MAX_VALUE - 8 - length : maxLength - length;
            byte[] got = read((int) Math.min(want, Integer.MAX_VALUE - 8 - length));
            if (got == null || got.length == 0) {
                break;
            }
            out = room(out, length + got.length);
            System.arraycopy(got, 0, out, length, got.length);
            length += got.length;
        }
        return length == out.length ? out : Arrays.copyOf(out, length);
    }

    /** Discards what is buffered (the wrapper's data changed under it). */
    public final void dropBuffer() {
        readPos = 0;
        writePos = 0;
    }

    /** php_stream_free: the buffer goes and the wrapper closes (once: a second close does nothing). */
    public final void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        buffer = EMPTY;
        readPos = 0;
        writePos = 0;
        rawClose();
    }

    private static byte[] room(byte[] array, int needed) {
        return needed <= array.length ? array : Arrays.copyOf(array, Math.max(needed, array.length * 2));
    }
}
