package pl.codeloom.php.core;

/**
 * A stream of the request's stream layer ({@link PhpStream}, both runtimes' streams) as ext/curl uses it: the file a
 * transfer writes to or reads from, and a CURLFile part's file, which php-src reaches through php_stream_cast's
 * FILE*. A host that can make a FILE* over a stream (glibc's fopencookie) gives CURLOPT_STDERR one ({@link #stdio}).
 */
public class CurlPhpStream implements CurlStream {
    protected final PhpHost host;
    protected final PhpStream stream;

    public CurlPhpStream(PhpHost host, PhpStream stream) {
        this.host = host;
        this.stream = stream;
    }

    /**
     * php_stream_open_wrapper(name, "rb") of a CURLFile part, quietly (no warning): the stream (registered, as each
     * stream takes a resource), or null when it can't be opened.
     */
    public static PhpStream openPart(PhpHost host, byte[] filename) {
        if (filename.length == 0) {
            return null; // no file of that name (fopen's "Path must not be empty" is its own check)
        }
        return StreamCore.openQuietly(host, new String(filename, java.nio.charset.StandardCharsets.UTF_8), "rb");
    }

    @Override
    public long write(byte[] bytes) {
        return stream.write(bytes);
    }

    @Override
    public byte[] read(int max) {
        return stream.read(max);
    }

    @Override
    public int seek(long offset, int whence) {
        return stream.seek(offset, whence);
    }

    @Override
    public boolean writable() {
        return stream.mode.charAt(0) != 'r' || stream.mode.length() > 1 && stream.mode.charAt(1) == '+';
    }

    @Override
    public boolean directory() {
        return stream instanceof PhpStreams.Dir;
    }

    @Override
    public long size() {
        long[] stat = stream.stat();
        return stat != null ? stat[7] : -1;
    }

    /** php_stream_close of a stream curl opened (a CURLFile part's): its resource goes with it. */
    @Override
    public void close() {
        StreamCore.close(host, stream);
    }

    /** No FILE* over a PHP stream: a host whose C library has fopencookie overrides this. */
    @Override
    public Stdio stdio() {
        return null;
    }
}
