package pl.codeloom.php.core;

import java.io.IOException;

/**
 * The file system a request reaches plain files through ({@link PhpHost#files()}): what the C library's path calls
 * are for php-src. Truffle PHP's goes through the context's TruffleFile, so the embedder's IO policy and file system
 * apply; B1's through java.nio.file against the request's own current directory (a request never changes the
 * JVM's). Errors are as {@link PhpFile}'s.
 */
public interface PhpFileSystem {
    /** A file by its PHP path; a relative one is relative to the current directory. */
    PhpFile file(String path);

    /** getcwd(3). */
    PhpFile currentDirectory();

    /** chdir(2): fails (NoSuchFileException, NotDirectoryException, ...) unless directory is one. */
    void changeDirectory(PhpFile directory) throws IOException;

    /**
     * mkstemp(3) in directory (the temporary directory when null): a new empty file named prefix and random
     * characters, made only for the process.
     */
    PhpFile createTempFile(PhpFile directory, String prefix) throws IOException;

    /** php_get_temporary_directory: TMPDIR or the platform's, without a trailing separator. */
    String temporaryDirectory();

    /** The flock() state of this file system's files: as the kernel's, shared by everyone the host lets lock. */
    FileLocks locks();
}
