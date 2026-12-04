package pl.codeloom.php.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.NonReadableChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.util.Arrays;
import java.util.List;

/**
 * The wrappers' streams the shared core opens: plain files (php-src's plain_wrapper.c), php://memory and php://temp
 * (memory.c), php://input, the standard streams and php://output (ext/standard/php_fopen_wrapper.c) and directory
 * handles (opendir's).
 */
public final class PhpStreams {
    private PhpStreams() {
    }

    /** A plain file (php-src's plain_wrapper): a channel the host's file system opened. */
    public static final class Plain extends PhpStream {
        final PhpFile file;
        final SeekableByteChannel channel;
        /** a+: the channel can't both read and append, so each write moves to the end first (O_APPEND). */
        private final boolean appendOnWrite;
        /** The flock() this stream holds: its file's lock state in the table locks, or null; guarded by the state. */
        FileLocks.Lock lock;
        FileLocks locks;
        boolean lockExclusive;

        Plain(PhpFile file, SeekableByteChannel channel, boolean appendOnWrite, String mode, String uri) {
            super(mode, uri);
            this.file = file;
            this.channel = channel;
            this.appendOnWrite = appendOnWrite;
        }

        /** php_stdiop_read: a failed read(2) is noticed, "Read of n bytes failed" (EBADF leaves eof unset). */
        @Override
        protected int rawRead(byte[] into, int offset, int length) {
            try {
                int n = channel.read(ByteBuffer.wrap(into, offset, length));
                if (n <= 0) {
                    eof = true;
                    return 0;
                }
                return n;
            } catch (NonReadableChannelException e) {
                failure = "Read of " + length + " bytes failed with errno=9 Bad file descriptor";
                return -1;
            } catch (IOException e) {
                failure = "Read of " + length + " bytes failed with errno=" + FileCore.errno(e) + " "
                        + FileCore.strerror(e);
                eof = true;
                return -1;
            }
        }

        /** php_stdiop_write: a failed write(2) is noticed, "Write of n bytes failed". */
        @Override
        protected int rawWrite(byte[] bytes, int offset, int length) {
            try {
                if (appendOnWrite) {
                    channel.position(channel.size());
                }
                return channel.write(ByteBuffer.wrap(bytes, offset, length));
            } catch (NonWritableChannelException e) {
                failure = "Write of " + length + " bytes failed with errno=9 Bad file descriptor";
                return -1;
            } catch (IOException e) {
                failure = "Write of " + length + " bytes failed with errno=" + FileCore.errno(e) + " "
                        + FileCore.strerror(e);
                return -1;
            }
        }

        @Override
        protected int rawSeek(long offset, int whence) {
            try {
                long target = whence == SEEK_SET ? offset : whence == SEEK_END ? channel.size() + offset : -1;
                if (target < 0) {
                    return -1;
                }
                channel.position(target);
                position = target;
                return 0;
            } catch (IOException e) {
                return -1;
            }
        }

        @Override
        public boolean seekable() {
            return true;
        }

        @Override
        protected void rawClose() throws IOException {
            FileLocks.unlock(this);
            channel.close();
        }

        @Override
        public String wrapperType() {
            return "plainfile";
        }

        @Override
        public String streamType() {
            return "STDIO";
        }

        /** ftruncate(2): the file offset stays where it was, so a later write past the end leaves a hole. */
        @Override
        public Boolean truncate(long size) {
            try {
                long offset = channel.position();
                long current = channel.size();
                if (size < current) {
                    channel.truncate(size);
                } else if (size > current) {
                    if (mode.indexOf('a') >= 0 && !appendOnWrite) {
                        // "a": an O_APPEND channel writes at the end whatever its position, so the last byte of
                        // the extension (ftruncate(2) extends with zeros) goes through a channel of its own
                        try (SeekableByteChannel extend = file.open(java.util.Set.<java.nio.file.OpenOption>of(
                                java.nio.file.StandardOpenOption.WRITE))) {
                            extend.position(size - 1);
                            extend.write(ByteBuffer.wrap(new byte[1]));
                        }
                    } else {
                        channel.position(size - 1);
                        channel.write(ByteBuffer.wrap(new byte[1]));
                    }
                }
                channel.position(offset);
                return Boolean.TRUE;
            } catch (NonWritableChannelException | IOException e) {
                return Boolean.FALSE;
            }
        }

        /** fstat(2), as the file's stat(2). */
        @Override
        public long[] stat() {
            try {
                return file.stat(true);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        @Override
        protected long remainingHint() {
            try {
                return Math.max(channel.size() - channel.position(), -1);
            } catch (IOException e) {
                return -1;
            }
        }

        @Override
        public boolean lockable() {
            return true;
        }
    }

    /**
     * php://memory and php://temp (php-src's memory streams), and the read-only php://input over the request body.
     * A temp stream keeps its bytes in memory here too; at the write that reaches its maxmemory, where php-src moves
     * them to a temporary file stream (r+b), it takes that stream's resource id and the file's semantics.
     */
    public static final class Memory extends PhpStream {
        private final String type;
        private boolean readOnly;
        private boolean append;
        private byte[] data;
        private int size;
        /**
         * ms->fpos: the memory's own offset, which the buffered layer's position may differ from. php-src's is a
         * size_t: one past 2^63 (a seek past the end by nearly PHP_INT_MAX) reads as negative here, as it does as
         * zend_off_t, and lies past the end either way.
         */
        private long offset;
        /** The request's host (null for php://input), and a temp stream's ts->smax (-1 for the others). */
        private PhpHost host;
        private long maxMemory = -1;
        /** Whether a temp stream's bytes are (in php-src) in a temporary file now. */
        private boolean spilled;

        Memory(String type, String mode, String uri, boolean readOnly, boolean append, byte[] contents) {
            super(mode, uri);
            this.type = type;
            this.readOnly = readOnly;
            this.append = append;
            this.data = contents;
            this.size = contents.length;
        }

        /** php://memory opened with the fopen mode: read-only without w, a or +; a appends. */
        static Memory open(PhpHost host, String type, String fopenMode, String uri) {
            boolean append = fopenMode.indexOf('a') >= 0;
            boolean readOnly = !append && fopenMode.indexOf('w') < 0 && fopenMode.indexOf('+') < 0;
            Memory memory = new Memory(type, readOnly ? "rb" : append ? "a+b" : "w+b", uri, readOnly, append, EMPTY);
            memory.host = host;
            return memory;
        }

        /** php://temp: a memory stream until a write reaches maxMemory bytes. */
        static Memory temp(PhpHost host, String fopenMode, String uri, long maxMemory) {
            Memory memory = open(host, "TEMP", fopenMode, uri);
            memory.maxMemory = maxMemory;
            return memory;
        }

        /** Whether this is a php://temp stream (whose inner memory stream takes a resource id of its own). */
        boolean isTemp() {
            return maxMemory >= 0;
        }

        /** Whether a temp stream has (in php-src) moved to a temporary file, whose stat this doesn't model. */
        public boolean spilled() {
            return spilled;
        }

        @Override
        protected int rawRead(byte[] into, int at, int length) {
            if (offset < 0 || offset >= size) {
                eof = true;
                return 0;
            }
            int n = Math.min(length, size - (int) offset);
            System.arraycopy(data, (int) offset, into, at, n);
            offset += n;
            return n;
        }

        /** The most bytes the memory holds (a Java array's limit). */
        private static final int LIMIT = Integer.MAX_VALUE - 8;

        /**
         * Past LIMIT bytes php-src's string (or a temp stream's file) goes on growing, where PHP's memory_limit
         * stops the script ("Allowed memory size ... exhausted"): a host that declines such a request does here;
         * otherwise the operation fails.
         */
        private void beyondLimit(String what) {
            if (host != null) {
                host.unmodeled(what + " of a php://" + type.toLowerCase(java.util.Locale.ROOT) + " stream past "
                        + LIMIT + " bytes (PHP's memory_limit stops the script)");
            }
        }

        @Override
        protected int rawWrite(byte[] bytes, int at, int length) {
            if (maxMemory >= 0 && !spilled && (offset < 0 || offset >= maxMemory - length)) {
                // php_stream_temp_write: php_stream_fopen_temporary_file, a new r+b stream, before any mode check
                spilled = true;
                readOnly = false;
                append = false;
                host.newResource("stream", null);
            }
            if (readOnly) {
                return -1;
            }
            if (append) {
                offset = size;
            }
            if (offset < 0 || offset > LIMIT - length) {
                beyondLimit("A write");
                return -1;
            }
            int from = (int) offset;
            if (from + length > data.length) {
                data = Arrays.copyOf(data, (int) Math.min(LIMIT, Math.max(data.length * 2L, from + length)));
            }
            if (from > size) {
                Arrays.fill(data, size, from, (byte) 0);
            }
            System.arraycopy(bytes, at, data, from, length);
            offset = from + length;
            size = Math.max(size, from + length);
            return length;
        }

        /**
         * php_stream_memory_seek: past the end is allowed; before the start fails and resets to the start with no
         * position (-1). A SEEK_SET before the start comes from a SEEK_CUR (_php_stream_seek refuses one given as
         * such): php://memory resets; a temp stream's (or php://input's) inner seek refuses it, changing nothing.
         */
        @Override
        protected int rawSeek(long target, int whence) {
            if (whence == SEEK_SET) {
                if (target < 0) {
                    if (type.equals("MEMORY")) {
                        offset = 0;
                        position = -1;
                    }
                    return -1;
                }
                offset = target;
            } else if (whence == SEEK_END) {
                // ZSTR_LEN(ms->data) < (size_t)(-offset): PHP_INT_MIN too (its negation is itself)
                boolean before = target < -(long) size;
                if (before && spilled) {
                    return -1;
                }
                if (before) {
                    offset = 0;
                    position = -1;
                    return -1;
                }
                offset = size + target;
            } else {
                return -1;
            }
            position = offset;
            return 0;
        }

        @Override
        public boolean seekable() {
            return true;
        }

        @Override
        protected boolean unbuffered() {
            return !type.equals("Input");
        }

        @Override
        public String wrapperType() {
            return uri == null ? null : "PHP";
        }

        @Override
        public String streamType() {
            return type;
        }

        /** php_stream_temp_set_option: the temp stream's own meta, none here (no timed_out, blocked or eof). */
        @Override
        protected boolean populateMeta(PhpHost host, Object meta) {
            return type.equals("TEMP");
        }

        @Override
        public Boolean truncate(long newSize) {
            if (type.equals("Input")) {
                return null;
            }
            if (readOnly) {
                return Boolean.FALSE;
            }
            if (newSize > LIMIT) {
                beyondLimit("ftruncate()");
                return Boolean.FALSE;
            }
            int target = (int) newSize;
            if (target <= size) {
                if (!spilled && Long.compareUnsigned(target, offset) < 0) {
                    offset = target;
                }
            } else {
                if (target > data.length) {
                    data = Arrays.copyOf(data, target);
                }
                Arrays.fill(data, size, target, (byte) 0);
            }
            size = target;
            return Boolean.TRUE;
        }

        /** php_stream_memory_stat: a regular file of the memory's size, rw (or r) for everyone, no times. */
        @Override
        public long[] stat() {
            if (type.equals("Input")) {
                return null;
            }
            return new long[] {0xC, 0, (readOnly ? 0444 : 0666) | 0100000, 1, 0, 0, -1, size, 0, 0, 0, -1, -1};
        }
    }

    /** php://stdin, php://stdout and php://stderr: the host's standard streams (unseekable, as pipes). */
    public static final class Standard extends PhpStream {
        private final PhpHost host;
        private final int fd;

        public Standard(PhpHost host, int fd, String mode, String uri) {
            super(mode, uri);
            this.host = host;
            this.fd = fd;
        }

        /** The file descriptor: 0, 1 or 2. */
        public int fd() {
            return fd;
        }

        @Override
        protected int rawRead(byte[] into, int offset, int length) {
            if (fd != 0) {
                return -1;
            }
            int n = host.readStandardInput(into, offset, length);
            if (n <= 0) {
                eof = true;
                return n < 0 ? -1 : 0;
            }
            return n;
        }

        /** php://stdout and php://stderr bypass output buffering, as php-src's write to fd 1 or 2. */
        @Override
        protected int rawWrite(byte[] bytes, int offset, int length) {
            if (fd == 0) {
                return -1;
            }
            return host.writeStandard(fd, bytes, offset, length) ? length : -1;
        }

        @Override
        protected boolean greedy() {
            return false;
        }

        @Override
        public String wrapperType() {
            return "PHP";
        }

        @Override
        public String streamType() {
            return "STDIO";
        }

        @Override
        public Boolean truncate(long size) {
            return Boolean.FALSE;
        }

        @Override
        public boolean lockable() {
            return true;
        }
    }

    /** php://output: writes go through the output layer (output buffers, then the SAPI). */
    public static final class Output extends PhpStream {
        private final PhpHost host;

        Output(PhpHost host, String uri) {
            super("wb", uri);
            this.host = host;
        }

        @Override
        protected int rawRead(byte[] into, int offset, int length) {
            eof = true;
            return -1;
        }

        @Override
        protected int rawWrite(byte[] bytes, int offset, int length) {
            host.writeOutput(Arrays.copyOfRange(bytes, offset, offset + length));
            return length;
        }

        @Override
        protected boolean greedy() {
            return false;
        }

        @Override
        public String wrapperType() {
            return "PHP";
        }

        @Override
        public String streamType() {
            return "Output";
        }
    }

    /**
     * opendir's handle: the entries, read in order by readdir. php-src's directory streams are streams too, whose
     * byte reads and writes fail and whose seek to 0 is rewinddir; they have no "uri".
     */
    public static final class Dir extends PhpStream {
        final List<String> entries;
        int next;

        Dir(List<String> entries) {
            super("r", null);
            this.entries = entries;
        }

        @Override
        protected int rawRead(byte[] into, int offset, int length) {
            return -1;
        }

        @Override
        protected int rawWrite(byte[] bytes, int offset, int length) {
            return -1;
        }

        @Override
        protected int rawSeek(long offset, int whence) {
            if (offset != 0 || whence != SEEK_SET) {
                return -1;
            }
            next = 0;
            position = 0;
            return 0;
        }

        @Override
        public boolean seekable() {
            return true;
        }

        @Override
        public String wrapperType() {
            return "plainfile";
        }

        @Override
        public String streamType() {
            return "dir";
        }
    }
}
