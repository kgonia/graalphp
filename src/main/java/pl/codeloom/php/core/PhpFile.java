package pl.codeloom.php.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.OpenOption;
import java.util.List;
import java.util.Set;

/**
 * A file of a {@link PhpFileSystem}, as the C library's calls reach one by path: the plain-files wrapper's view
 * (php-src's main/streams/plain_wrapper.c). Failures are java.nio.file's exceptions (NoSuchFileException,
 * FileAlreadyExistsException, AccessDeniedException, DirectoryNotEmptyException, NotDirectoryException, ...), which
 * {@link FileCore#strerror} turns into the C library's text; a SecurityException is the host's IO policy refusing
 * the access, an IllegalArgumentException a path the file system can't represent.
 */
public interface PhpFile {
    /** The path as resolved from the PHP string (relative ones stay relative to the current directory). */
    String path();

    /** The last name of the path. */
    String name();

    boolean isAbsolute();

    /** The parent directory, or null at a root. */
    PhpFile parent();

    /** A path beside this one (the same parent). */
    PhpFile resolveSibling(String name);

    /** The path absolute and normalized ("." and ".." folded, no I/O). */
    PhpFile absolute();

    /** realpath(3): absolute, links and "." / ".." resolved; fails if the file doesn't exist. */
    PhpFile canonical() throws IOException;

    /** access(F_OK) (follow), or lstat succeeding (no follow). */
    boolean exists(boolean follow);

    /** access(R_OK). */
    boolean isReadable();

    /** access(W_OK). */
    boolean isWritable();

    /** access(X_OK) as the platform's PHP answers it. */
    boolean isExecutable();

    /**
     * stat(2) (follow) or lstat(2): the 13 values of php's stat() in its order, dev, ino, mode, nlink, uid, gid,
     * rdev, size, atime, mtime, ctime, blksize, blocks (times in seconds).
     */
    long[] stat(boolean follow) throws IOException;

    /** chmod(2): the permission bits of mode (0777 and below). */
    void setPermissions(long mode) throws IOException;

    /** utime(2): modification and access times in seconds. */
    void setTimes(long modified, long accessed) throws IOException;

    /** open(2) with the options; a file it creates gets 0666 less the umask, as the plain wrapper's. */
    SeekableByteChannel open(Set<OpenOption> options) throws IOException;

    /** readdir(3) without "." and "..": the entry names in the file system's order. */
    List<String> list() throws IOException;

    /** mkdir(2) of this directory with mode (the umask applies). */
    void createDirectory(long mode) throws IOException;

    /** unlink(2) of a file or rmdir(2) of an empty directory. */
    void delete() throws IOException;

    /** rename(2): replaces an existing target as POSIX does. */
    void move(PhpFile target) throws IOException;

    /** statvfs(2)'s space available to the process, in bytes. */
    long usableSpace() throws IOException;

    /**
     * A channel to hold the process's OS lock on this file with (opened for reading, and writing when write), or
     * null when the file has no host path to lock (a virtual file system): flock() is then the process's alone.
     */
    FileChannel lockChannel(boolean write) throws IOException;
}
