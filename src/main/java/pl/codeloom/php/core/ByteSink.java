package pl.codeloom.php.core;

import java.util.Arrays;

/** A growable byte buffer for the core's string builders (smart_str): plain Java, no host types. */
public final class ByteSink {
    private byte[] bytes;
    private int length;

    public ByteSink() {
        this(16);
    }

    public ByteSink(int capacity) {
        bytes = new byte[Math.max(capacity, 1)];
    }

    private void ensure(int extra) {
        int needed = length + extra;
        if (needed > bytes.length) {
            bytes = Arrays.copyOf(bytes, Math.max(needed, bytes.length * 2));
        }
    }

    public ByteSink write(int b) {
        ensure(1);
        bytes[length++] = (byte) b;
        return this;
    }

    public ByteSink write(byte[] b) {
        return write(b, 0, b.length);
    }

    public ByteSink write(byte[] b, int offset, int count) {
        ensure(count);
        System.arraycopy(b, offset, bytes, length, count);
        length += count;
        return this;
    }

    /** A long in decimal (smart_str_append_long). */
    public ByteSink writeLong(long value) {
        if (value >= 0 && value < 10) {
            return write('0' + (int) value);
        }
        return ascii(Long.toString(value));
    }

    /** Drops what was written after the first size bytes. */
    public void truncate(int size) {
        length = size;
    }

    /** ASCII text (the core writes no other Java strings). */
    public ByteSink ascii(String text) {
        ensure(text.length());
        for (int i = 0; i < text.length(); i++) {
            bytes[length++] = (byte) text.charAt(i);
        }
        return this;
    }

    public int length() {
        return length;
    }

    /** The buffer's size. */
    public int capacity() {
        return bytes.length;
    }

    /** Forgets what was written (the buffer is kept). */
    public void reset() {
        length = 0;
    }

    /** Replaces the last byte written. */
    public void setLast(int b) {
        bytes[length - 1] = (byte) b;
    }

    /** The buffer itself, for copying its first {@link #length()} bytes out (never kept, never written). */
    public byte[] buffer() {
        return bytes;
    }

    /** The bytes written, exactly sized (the buffer itself when it is full). */
    public byte[] toByteArray() {
        return length == bytes.length ? bytes : Arrays.copyOf(bytes, length);
    }
}
