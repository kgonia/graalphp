package pl.codeloom.php.core;

import java.lang.foreign.MemorySegment;

/**
 * A PHP stream as ext/curl uses it, through its host ({@link PhpHost#curlStream}, {@link PhpHost#curlOpen}): the file
 * a transfer writes to or reads from (CURLOPT_FILE, CURLOPT_WRITEHEADER, CURLOPT_INFILE, CURLOPT_STDERR) and a
 * CURLFile part's file. php-src reaches these through the FILE* php_stream_cast gives it.
 */
public interface CurlStream {
    /** fwrite of the bytes: the count written. */
    long write(byte[] bytes);

    /** fread of up to max bytes; null on an error. */
    byte[] read(int max);

    /** php_stream_seek (whence as SEEK_SET...): 0 when it moved. */
    int seek(long offset, int whence);

    /** Whether the stream's mode writes (not "r", or "r+"): what CURLOPT_FILE and its kin require. */
    boolean writable();

    /** Whether it is a directory stream, which php_stream_cast can't make a FILE* of. */
    boolean directory();

    /** The size php_stream_stat gives, or -1 when it gives none. */
    long size();

    /** php_stream_close of a stream curl opened itself (a CURLFile part's). */
    void close();

    /**
     * php_stream_cast(PHP_STREAM_AS_STDIO) for CURLOPT_STDERR: a FILE* writing to the stream, or null where the
     * platform can't make one (it needs glibc's fopencookie).
     */
    Stdio stdio();

    /** A FILE* over a PHP stream, closed when CURLOPT_STDERR lets it go. */
    interface Stdio extends AutoCloseable {
        MemorySegment fp();

        @Override
        void close();
    }
}
