package pl.codeloom.php.core;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.InvalidPathException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * The filesystem functions of ext/standard (filestat.c, file.c, dir.c) and the plain-files wrapper's path
 * operations (main/streams/plain_wrapper.c) over the host's {@link PhpFileSystem}: php_stat and its family,
 * realpath, the current and temporary directories, mkdir, rmdir, unlink, rename, copy, touch, chmod, directory
 * handles, scandir and glob. Failures warn as php-src does, with the C library's strerror text ({@link #strerror}).
 */
public final class FileCore {
    private FileCore() {
    }

    // php_stat's types (filestat.c)
    public static final int FS_PERMS = 0;
    public static final int FS_INODE = 1;
    public static final int FS_SIZE = 2;
    public static final int FS_OWNER = 3;
    public static final int FS_GROUP = 4;
    public static final int FS_ATIME = 5;
    public static final int FS_MTIME = 6;
    public static final int FS_CTIME = 7;
    public static final int FS_TYPE = 8;
    public static final int FS_IS_W = 9;
    public static final int FS_IS_R = 10;
    public static final int FS_IS_X = 11;
    public static final int FS_IS_FILE = 12;
    public static final int FS_IS_DIR = 13;
    public static final int FS_IS_LINK = 14;
    public static final int FS_EXISTS = 15;
    public static final int FS_LSTAT = 16;
    public static final int FS_STAT = 17;
    public static final int FS_LPERMS = 18;

    private static final int S_IFMT = 0170000;
    private static final int S_IFDIR = 0040000;
    private static final int S_IFREG = 0100000;
    private static final int S_IFLNK = 0120000;

    // ------------------------------------------------------------------ errors and paths

    /** Z_PARAM_PATH: the path as a Java string; a NUL byte is php-src's ValueError. */
    public static String path(PhpHost host, byte[] value, String function, int index, String name) {
        for (byte b : value) {
            if (b == 0) {
                throw host.error("ValueError", function + "(): Argument #" + index + " ($" + name
                        + ") must not contain any null bytes");
            }
        }
        return new String(value, StandardCharsets.UTF_8);
    }

    /** strerror(errno) of a failed file operation, as glibc words it. */
    public static String strerror(Throwable e) {
        return switch (errno(e)) {
            case 2 -> "No such file or directory";
            case 13 -> "Permission denied";
            case 17 -> "File exists";
            case 20 -> "Not a directory";
            case 21 -> "Is a directory";
            case 22 -> "Invalid argument";
            case 39 -> "Directory not empty";
            default -> e instanceof FileSystemException failure && failure.getReason() != null ? failure.getReason()
                    : e.getMessage() == null ? "Input/output error" : e.getMessage();
        };
    }

    /** The errno of a failed file operation (Linux's numbers), 5 (EIO) when the exception doesn't tell. */
    public static int errno(Throwable e) {
        if (e instanceof NoSuchFileException) {
            return 2;
        }
        if (e instanceof AccessDeniedException || e instanceof SecurityException) {
            return 13;
        }
        if (e instanceof FileAlreadyExistsException) {
            return 17;
        }
        if (e instanceof NotDirectoryException) {
            return 20;
        }
        if (e instanceof DirectoryNotEmptyException) {
            return 39;
        }
        if (e instanceof InvalidPathException) {
            // a name the host's file system can't hold (a ":" on Windows) names no file there
            return 2;
        }
        if (e instanceof IllegalArgumentException) {
            return 22;
        }
        if (e instanceof FileSystemException failure && failure.getReason() != null) {
            return switch (failure.getReason()) {
                case "No such file or directory" -> 2;
                case "Permission denied" -> 13;
                case "File exists" -> 17;
                case "Not a directory" -> 20;
                case "Is a directory" -> 21;
                case "Invalid argument" -> 22;
                case "Directory not empty" -> 39;
                default -> 5;
            };
        }
        return 5;
    }

    /** A plain path's file; "" is ENOENT, as every system call answers it (never the current directory). */
    private static PhpFile file(PhpHost host, String path) throws IOException {
        if (path.isEmpty()) {
            throw new NoSuchFileException(path);
        }
        return host.files().file(path);
    }

    /** S_ISDIR of stat(2); false when the file can't be stat'ed. */
    static boolean isDirectory(PhpFile file) {
        try {
            return (file.stat(true)[2] & S_IFMT) == S_IFDIR;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /** A failure as an IOException's errno would tell it (for the checks the core makes itself). */
    private static FileSystemException failure(String path, int errno) {
        return switch (errno) {
            case 2 -> new NoSuchFileException(path);
            case 20 -> new NotDirectoryException(path);
            default -> new FileSystemException(path, null, errno == 21 ? "Is a directory" : "Input/output error");
        };
    }

    private static final String[] STAT_KEYS = {"dev", "ino", "mode", "nlink", "uid", "gid", "rdev", "size", "atime",
        "mtime", "ctime", "blksize", "blocks"};

    /** stat()'s array: the 13 values by index, then by name (owned). */
    public static Object statArray(PhpHost host, long[] values) {
        Object stat = host.newHash(26);
        for (int i = 0; i < values.length; i++) {
            host.put(stat, (long) i, values[i]);
        }
        for (int i = 0; i < values.length; i++) {
            host.putOwned(stat, StreamCore.ascii(host, STAT_KEYS[i]), values[i]);
        }
        return stat;
    }

    // ------------------------------------------------------------------ php_stat

    private static boolean isLinkOperation(int type) {
        return type == FS_TYPE || type == FS_IS_LINK || type == FS_LSTAT || type == FS_LPERMS;
    }

    private static boolean isExistsCheck(int type) {
        return type == FS_EXISTS || type == FS_IS_W || type == FS_IS_R || type == FS_IS_X || type == FS_IS_FILE
                || type == FS_IS_DIR || type == FS_IS_LINK || type == FS_LPERMS;
    }

    /**
     * php_stat(filename, type) for file_exists, is_writable, is_readable, is_executable, is_file, is_dir, is_link,
     * filesize, fileperms, fileinode, fileowner, filegroup, fileatime, filemtime, filectime, filetype, stat and
     * lstat. The access checks ask access(2); the others stat(2) or lstat(2), warning "stat failed for" unless the
     * function only tests. php-src's single-entry stat cache is not kept: a result is always the file's now (the
     * cache is cleared by every write, read and change PHP itself makes).
     */
    public static Object stat(PhpHost host, String function, int type, byte[] filename) {
        boolean exists = isExistsCheck(type);
        boolean link = isLinkOperation(type);
        boolean hasNul = false;
        for (byte b : filename) {
            hasNul |= b == 0;
        }
        if (filename.length == 0 || hasNul) {
            if (filename.length != 0 && !exists) {
                host.warning(function + "(): Filename contains null byte");
            }
            return Boolean.FALSE;
        }
        String name = new String(filename, StandardCharsets.UTF_8);
        String protocol = StreamCore.protocol(name);
        String local = name;
        if (protocol != null) {
            if (protocol.equals("file")) {
                local = name.substring(7);
            } else if (protocol.equals("php")) {
                // the php:// wrapper has no url_stat
                if (!exists) {
                    host.warning(function + "(): " + (link ? "L" : "") + "stat failed for " + name);
                }
                return Boolean.FALSE;
            } else if (StreamCore.foreign(protocol)) {
                host.unmodeled(function + "() of a " + protocol + ":// URL");
                return Boolean.FALSE;
            }
        }
        PhpFile file;
        try {
            file = host.files().file(local);
        } catch (IllegalArgumentException | UnsupportedOperationException | SecurityException e) {
            return statFailed(host, function, type, name);
        }
        switch (type) {
            case FS_EXISTS:
                return file.exists(true);
            case FS_IS_W:
                return file.isWritable();
            case FS_IS_R:
                return file.isReadable();
            case FS_IS_X:
                return file.isExecutable();
            default:
                break;
        }
        long[] sb;
        try {
            sb = file.stat(!link);
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return statFailed(host, function, type, name);
        }
        long mode = sb[2];
        return switch (type) {
            case FS_PERMS, FS_LPERMS -> mode;
            case FS_INODE -> sb[1];
            case FS_SIZE -> sb[7];
            case FS_OWNER -> sb[4];
            case FS_GROUP -> sb[5];
            case FS_ATIME -> sb[8];
            case FS_MTIME -> sb[9];
            case FS_CTIME -> sb[10];
            case FS_TYPE -> fileType(host, mode);
            case FS_IS_FILE -> (mode & S_IFMT) == S_IFREG;
            case FS_IS_DIR -> (mode & S_IFMT) == S_IFDIR;
            case FS_IS_LINK -> (mode & S_IFMT) == S_IFLNK;
            case FS_LSTAT, FS_STAT -> statArray(host, sb);
            default -> throw new IllegalArgumentException("php_stat type " + type);
        };
    }

    private static Object statFailed(PhpHost host, String function, int type, String name) {
        if (!isExistsCheck(type)) {
            host.warning(function + "(): " + (isLinkOperation(type) ? "L" : "") + "stat failed for " + name);
        }
        return Boolean.FALSE;
    }

    /** filetype()'s name of a mode's type. */
    private static Object fileType(PhpHost host, long mode) {
        String name = switch ((int) (mode & S_IFMT)) {
            case S_IFLNK -> "link";
            case 0010000 -> "fifo";
            case 0020000 -> "char";
            case S_IFDIR -> "dir";
            case 0060000 -> "block";
            case S_IFREG -> "file";
            case 0140000 -> "socket";
            default -> null;
        };
        if (name == null) {
            host.notice("filetype(): Unknown file type (" + (mode & S_IFMT) + ")");
            name = "unknown";
        }
        return StreamCore.ascii(host, name);
    }

    /** clearstatcache(clear_realpath_cache, filename): no cache is kept (see {@link #stat}). */
    public static void clearStatCache(PhpHost host, byte[] filename) {
        path(host, filename, "clearstatcache", 2, "filename");
    }

    // ------------------------------------------------------------------ paths and directories

    /** realpath(path): links, "." and ".." resolved; "" is the current directory; false if it doesn't exist. */
    public static Object realpath(PhpHost host, byte[] path) {
        String name = path(host, path, "realpath", 1, "path");
        try {
            PhpFile file = name.isEmpty() ? host.files().currentDirectory() : host.files().file(name);
            return text(host, file.canonical().path());
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return Boolean.FALSE;
        }
    }

    /** getcwd(). */
    public static Object getcwd(PhpHost host) {
        try {
            return text(host, host.files().currentDirectory().path());
        } catch (UnsupportedOperationException | SecurityException e) {
            return Boolean.FALSE;
        }
    }

    /** chdir(directory): "strerror (errno n)" when it fails. */
    public static boolean chdir(PhpHost host, byte[] directory) {
        String name = path(host, directory, "chdir", 1, "directory");
        try {
            PhpFileSystem files = host.files();
            files.changeDirectory(file(host, name));
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("chdir(): " + strerror(e) + " (errno " + errno(e) + ")");
            return false;
        }
    }

    /** sys_get_temp_dir(). */
    public static Object tempDirectory(PhpHost host) {
        return text(host, host.files().temporaryDirectory());
    }

    /**
     * tempnam(directory, prefix): a new file named prefix (its basename, at most 63 bytes) and random characters in
     * directory, or in the temporary directory (with a notice when directory was given but can't take it).
     */
    public static Object tempnam(PhpHost host, byte[] directory, byte[] prefix) {
        String dir = path(host, directory, "tempnam", 1, "directory");
        path(host, prefix, "tempnam", 2, "prefix");
        byte[] base = StringCore.basename(prefix, new byte[0]);
        String pfx = new String(base.length > 63 ? Arrays.copyOf(base, 63) : base, StandardCharsets.UTF_8);
        PhpFileSystem files = host.files();
        try {
            if (!dir.isEmpty()) {
                try {
                    PhpFile target = files.file(dir);
                    if (target.exists(true) && (target.stat(true)[2] & S_IFMT) == S_IFDIR) {
                        // php_do_open_temporary_file: in the directory's realpath
                        return text(host, files.createTempFile(target.canonical(), pfx).path());
                    }
                } catch (IOException | UnsupportedOperationException | SecurityException
                         | IllegalArgumentException e) {
                    // php_do_open_temporary_file failed: the default directory
                }
                host.notice("tempnam(): file created in the system's temporary directory");
            }
            return text(host, files.createTempFile(null, pfx).path());
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return Boolean.FALSE;
        }
    }

    /** mkdir(directory, permissions, recursive, context): the plain wrapper's mkdir, its warning php-src's. */
    public static boolean mkdir(PhpHost host, byte[] directory, long mode, boolean recursive, Object context) {
        String name = path(host, directory, "mkdir", 1, "directory");
        StreamContextCore.fromArgument(host, context, "mkdir", 4, "context", false);
        String local = plainPath(host, "mkdir", name);
        if (local == null) {
            return false;
        }
        try {
            PhpFile file = file(host, local);
            if (!recursive) {
                file.createDirectory(mode);
                return true;
            }
            List<PhpFile> missing = new ArrayList<>();
            for (PhpFile at = file.absolute(); at != null && !at.exists(true); at = at.parent()) {
                missing.add(at);
            }
            if (missing.isEmpty()) {
                throw new FileAlreadyExistsException(local);
            }
            for (int i = missing.size() - 1; i >= 0; i--) {
                try {
                    missing.get(i).createDirectory(mode);
                } catch (FileAlreadyExistsException e) {
                    if (i == 0) {
                        throw e;
                    }
                }
            }
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("mkdir(): " + strerror(e));
            return false;
        }
    }

    /** rmdir(directory, context): rmdir(2), so a file is "Not a directory". */
    public static boolean rmdir(PhpHost host, byte[] directory, Object context) {
        String name = path(host, directory, "rmdir", 1, "directory");
        StreamContextCore.fromArgument(host, context, "rmdir", 2, "context", false);
        String local = plainPath(host, "rmdir", name);
        if (local == null) {
            return false;
        }
        try {
            PhpFile file = file(host, local);
            if ((file.stat(false)[2] & S_IFMT) != S_IFDIR) {
                throw failure(local, 20);
            }
            file.delete();
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("rmdir(" + name + "): " + strerror(e));
            return false;
        }
    }

    /** unlink(filename, context): unlink(2), so a directory is "Is a directory". */
    public static boolean unlink(PhpHost host, byte[] filename, Object context) {
        String name = path(host, filename, "unlink", 1, "filename");
        StreamContextCore.fromArgument(host, context, "unlink", 2, "context", false);
        String local = plainPath(host, "unlink", name);
        if (local == null) {
            return false;
        }
        try {
            PhpFile file = file(host, local);
            if ((file.stat(false)[2] & S_IFMT) == S_IFDIR) {
                throw failure(local, 21);
            }
            file.delete();
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("unlink(" + name + "): " + strerror(e));
            return false;
        }
    }

    /** rename(from, to, context): rename(2)'s rules (a file can't replace a directory, nor a directory a file). */
    public static boolean rename(PhpHost host, byte[] from, byte[] to, Object context) {
        String source = path(host, from, "rename", 1, "from");
        String target = path(host, to, "rename", 2, "to");
        String sourceProtocol = StreamCore.protocol(source);
        String targetProtocol = StreamCore.protocol(target);
        if (!wrapperOf(sourceProtocol).equals(wrapperOf(targetProtocol))) {
            host.warning("rename(): Cannot rename a file across wrapper types");
            return false;
        }
        StreamContextCore.fromArgument(host, context, "rename", 3, "context", false);
        String sourceLocal = plainPath(host, "rename", source);
        String targetLocal = sourceLocal == null ? null : plainPath(host, "rename", target);
        if (targetLocal == null) {
            return false;
        }
        try {
            PhpFile old = file(host, sourceLocal);
            PhpFile renamed = file(host, targetLocal);
            boolean sourceIsDirectory = (old.stat(false)[2] & S_IFMT) == S_IFDIR;
            if (renamed.exists(false)) {
                boolean targetIsDirectory = (renamed.stat(false)[2] & S_IFMT) == S_IFDIR;
                if (targetIsDirectory && !sourceIsDirectory) {
                    throw failure(targetLocal, 21);
                }
                if (sourceIsDirectory && !targetIsDirectory) {
                    throw failure(targetLocal, 20);
                }
            }
            old.move(renamed);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("rename(" + source + "," + target + "): " + strerror(e));
            return false;
        }
    }

    /** The wrapper a path names, for rename()'s check: plain files for paths and file:// URLs. */
    private static String wrapperOf(String protocol) {
        return protocol == null ? "file" : protocol;
    }

    /**
     * A path for a plain-files operation (unlink, rename, mkdir, rmdir): a file:// URL's path, the path itself;
     * null after declining a URL of a wrapper the core doesn't have.
     */
    private static String plainPath(PhpHost host, String function, String name) {
        String protocol = StreamCore.protocol(name);
        if (protocol == null) {
            return name;
        }
        if (protocol.equals("file")) {
            return name.substring(7);
        }
        host.unmodeled(function + "() of a " + protocol + ":// URL");
        return null;
    }

    /**
     * copy(from, to, context): php_copy_file_ctx: neither may be a directory, a file isn't copied onto itself (no
     * warning), and the source's and target's open warnings are the stream layer's.
     */
    public static boolean copy(PhpHost host, byte[] from, byte[] to, Object context) {
        String source = path(host, from, "copy", 1, "from");
        String target = path(host, to, "copy", 2, "to");
        StreamContextCore.fromArgument(host, context, "copy", 3, "context", false);
        long[] sourceStat = plainStat(host, source);
        if (sourceStat != null) {
            if ((sourceStat[2] & S_IFMT) == S_IFDIR) {
                host.warning("copy(): The first argument to copy() function cannot be a directory");
                return false;
            }
            long[] targetStat = plainStat(host, target);
            if (targetStat != null) {
                if ((targetStat[2] & S_IFMT) == S_IFDIR) {
                    host.warning("copy(): The second argument to copy() function cannot be a directory");
                    return false;
                }
                if (sourceStat[1] != 0 && targetStat[1] != 0) {
                    if (sourceStat[1] == targetStat[1] && sourceStat[0] == targetStat[0]) {
                        return false;
                    }
                } else if (sameFile(host, source, target)) {
                    return false;
                }
            }
        }
        PhpStream in = StreamCore.open(host, "copy", source, "rb");
        if (in == null) {
            return false;
        }
        try {
            PhpStream out = StreamCore.open(host, "copy", target, "wb");
            if (out == null) {
                return false;
            }
            try {
                byte[] bytes = in.readAll(-1);
                StreamCore.reported(host, "copy", in);
                boolean copied = bytes.length == 0 || out.write(bytes) == bytes.length;
                StreamCore.reported(host, "copy", out);
                return copied;
            } finally {
                StreamCore.close(host, out);
            }
        } finally {
            StreamCore.close(host, in);
        }
    }

    /** php_stream_stat_path of a plain path (file:// too), or null: not statable (missing, another wrapper). */
    private static long[] plainStat(PhpHost host, String name) {
        String protocol = StreamCore.protocol(name);
        if (protocol != null && !protocol.equals("file")) {
            return null;
        }
        try {
            return file(host, protocol == null ? name : name.substring(7)).stat(true);
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    /** expand_filepath of both, compared: no inode to tell (a file system without them). */
    private static boolean sameFile(PhpHost host, String a, String b) {
        try {
            PhpFileSystem files = host.files();
            return files.file(a).absolute().path().equals(files.file(b).absolute().path());
        } catch (UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /** touch(filename, mtime, atime): null mtime and atime are now; a missing file is created first. */
    public static boolean touch(PhpHost host, byte[] filename, Long mtime, Long atime) {
        String name = path(host, filename, "touch", 1, "filename");
        if (name.isEmpty()) {
            return false;
        }
        long modified;
        long accessed;
        if (mtime == null && atime != null) {
            throw host.error("ValueError", "touch(): Argument #2 ($mtime) cannot be null when argument #3 ($atime) "
                    + "is an integer");
        }
        if (mtime == null) {
            modified = System.currentTimeMillis() / 1000;
            accessed = modified;
        } else {
            modified = mtime;
            accessed = atime == null ? mtime : atime;
        }
        String local = plainPath(host, "touch", name);
        if (local == null) {
            return false;
        }
        PhpFile file;
        try {
            file = host.files().file(local);
            if (!file.exists(true)) {
                Set<OpenOption> options = new HashSet<>(List.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING));
                try (SeekableByteChannel created = file.open(options)) {
                    created.position(0);
                }
            }
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("touch(): Unable to create file " + name + " because " + strerror(e));
            return false;
        }
        try {
            file.setTimes(modified, accessed);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("touch(): Utime failed: " + strerror(e));
            return false;
        }
    }

    /** chmod(filename, permissions). */
    public static boolean chmod(PhpHost host, byte[] filename, long mode) {
        String name = path(host, filename, "chmod", 1, "filename");
        String local = plainPath(host, "chmod", name);
        if (local == null) {
            return false;
        }
        try {
            file(host, local).setPermissions(mode);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("chmod(): " + strerror(e));
            return false;
        }
    }

    /** disk_free_space(directory): statvfs's available bytes as a float. */
    public static Object diskFreeSpace(PhpHost host, byte[] directory) {
        String name = path(host, directory, "disk_free_space", 1, "directory");
        if (name.isEmpty()) {
            return Boolean.FALSE; // expand_filepath fails
        }
        try {
            return (double) host.files().file(name).usableSpace();
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning("disk_free_space(): " + strerror(e));
            return Boolean.FALSE;
        }
    }

    /** md5_file(filename, binary) and sha1_file: the digest of the file's bytes, or false. */
    public static Object hashFile(PhpHost host, String function, String algorithm, byte[] filename, boolean binary) {
        String name = path(host, filename, function, 1, "filename");
        PhpStream stream = StreamCore.open(host, function, name, "rb");
        if (stream == null) {
            return Boolean.FALSE;
        }
        byte[] bytes;
        try {
            bytes = stream.readAll(-1);
            StreamCore.reported(host, function, stream);
        } finally {
            StreamCore.close(host, stream);
        }
        try {
            byte[] digest = MessageDigest.getInstance(algorithm).digest(bytes);
            return binary ? host.string(digest) : text(host, HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ directory handles

    /** readdir(3) without "." and "..", which the C library gives first: the entries a directory stream reads. */
    private static List<String> entries(PhpFile directory) throws IOException {
        List<String> names = new ArrayList<>();
        names.add(".");
        names.add("..");
        names.addAll(directory.list());
        return names;
    }

    /** php_stream_dirent_alphasort: strcoll in the C collation, which is strcmp's byte order. */
    private static final Comparator<String> BYTE_ORDER = (a, b) -> Arrays.compareUnsigned(
            a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));

    /** opendir(directory, context): the handle (a "stream" resource), which becomes DIRG(default_dir). */
    public static Object opendir(PhpHost host, byte[] directory, Object context) {
        String name = path(host, directory, "opendir", 1, "directory");
        StreamContextCore.fromArgument(host, context, "opendir", 2, "context", false);
        PhpStreams.Dir dir = openDirectory(host, "opendir", name, false);
        if (dir == null) {
            return Boolean.FALSE;
        }
        PhpResource resource = StreamCore.resource(host, dir);
        StreamCore.State state = host.state().files;
        PhpResource previous = state.defaultDir;
        state.defaultDir = (PhpResource) host.retained(resource);
        state.dirHost(host);
        if (previous != null) {
            host.release(previous);
        }
        return resource;
    }

    /**
     * php_stream_opendir of a plain path: its directory stream (registered: it takes a resource id), or null after
     * "Failed to open directory: reason" (and scandir's "(errno n): reason").
     */
    private static PhpStreams.Dir openDirectory(PhpHost host, String function, String name, boolean errnoLine) {
        if (name.isEmpty()) {
            return null; // _php_stream_opendir: no path, no stream, no warning
        }
        String local = name;
        String protocol = StreamCore.protocol(name);
        if (protocol != null) {
            if (!protocol.equals("file")) {
                host.unmodeled(function + "() of a " + protocol + ":// URL");
                return null;
            }
            local = name.substring(7);
        }
        try {
            return StreamCore.registered(host, new PhpStreams.Dir(entries(host.files().file(local))));
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            host.warning(function + "(" + name + "): Failed to open directory: " + strerror(e));
            if (errnoLine) {
                host.warning(function + "(): (errno " + errno(e) + "): " + strerror(e));
            }
            return null;
        }
    }

    /**
     * php_dir_get_directory_stream_from_user_arg: the handle given, or DIRG(default_dir) for null (deprecated);
     * php-src's TypeErrors for another resource.
     */
    private static PhpStreams.Dir directory(PhpHost host, Object value, String function) {
        Object given = value == null ? null : host.deref(value);
        if (given == null || host.isNull(given)) {
            host.deprecated(function + "(): Passing null is deprecated, instead the last opened directory stream "
                    + "should be provided");
            PhpResource dir = host.state().files.defaultDir;
            if (dir == null) {
                throw host.error("TypeError", "No resource supplied");
            }
            return (PhpStreams.Dir) dir.getHandle();
        }
        PhpResource resource = StreamCore.resource(host, given, function, 1, "dir_handle", true);
        if (resource.getHandle() instanceof PhpStreams.Dir dir) {
            return dir;
        }
        if (!(resource.getHandle() instanceof PhpStream)) {
            throw host.error("TypeError", function + "(): Argument #1 ($dir_handle) must be an open stream resource");
        }
        throw host.error("TypeError", function + "(): Argument #1 ($dir_handle) must be a valid Directory resource");
    }

    /** readdir(dir_handle = null): the next entry, or false. */
    public static Object readdir(PhpHost host, Object value) {
        PhpStreams.Dir dir = directory(host, value, "readdir");
        return dir.next < dir.entries.size() ? text(host, dir.entries.get(dir.next++)) : (Object) Boolean.FALSE;
    }

    /** rewinddir(dir_handle = null). */
    public static void rewinddir(PhpHost host, Object value) {
        directory(host, value, "rewinddir").seek(0, PhpStream.SEEK_SET);
    }

    /** closedir(dir_handle = null): the handle closes (zend_list_close); the default one is dropped. */
    public static void closedir(PhpHost host, Object value) {
        PhpStreams.Dir dir = directory(host, value, "closedir");
        PhpResource closed = dir.resource;
        StreamCore.close(host, dir);
        StreamCore.State state = host.state().files;
        if (closed != null && closed == state.defaultDir) {
            state.defaultDir = null;
            host.release(closed);
        }
    }

    /** scandir(directory, sorting_order, context): sorted (0), descending (any other), or as read (2). */
    public static Object scandir(PhpHost host, byte[] directory, long order, Object context) {
        String name = path(host, directory, "scandir", 1, "directory");
        if (name.isEmpty()) {
            throw host.error("ValueError", "scandir(): Argument #1 ($directory) must not be empty");
        }
        if (context != null && !host.isNull(host.deref(context))) {
            StreamContextCore.fromArgument(host, context, "scandir", 3, "context", false);
        }
        PhpStreams.Dir dir = openDirectory(host, "scandir", name, true);
        if (dir == null) {
            return Boolean.FALSE;
        }
        List<String> names = new ArrayList<>(dir.entries);
        StreamCore.close(host, dir);
        if (order == 0) {
            names.sort(BYTE_ORDER);
        } else if (order != 2) {
            names.sort(BYTE_ORDER.reversed());
        }
        return list(host, names);
    }

    private static Object list(PhpHost host, List<String> items) {
        Object array = host.newArray(items.size());
        for (String item : items) {
            host.appendOwned(array, text(host, item));
        }
        return array;
    }

    static Object text(PhpHost host, String text) {
        return host.string(text.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ glob

    // PHP 8.5's php_glob flags (main/php_glob.h)
    private static final long GLOB_ERR = 0x0004;
    private static final long GLOB_MARK = 0x0008;
    private static final long GLOB_NOCHECK = 0x0010;
    private static final long GLOB_NOSORT = 0x0020;
    private static final long GLOB_BRACE = 0x0080;
    private static final long GLOB_NOESCAPE = 0x1000;
    private static final long GLOB_ONLYDIR = 1L << 30;
    private static final long GLOB_AVAILABLE = GLOB_ERR | GLOB_MARK | GLOB_NOCHECK | GLOB_NOSORT | GLOB_BRACE
            | GLOB_NOESCAPE | GLOB_ONLYDIR;

    /**
     * glob(pattern, flags): php_glob (the BSD glob(3) PHP 8.5 carries): GLOB_BRACE's alternatives are globbed one
     * after the other, each one's matches sorted in byte order (unless GLOB_NOSORT); a wildcard segment matches a
     * name starting with "." only when it starts with "." itself; GLOB_MARK marks directories with "/",
     * GLOB_NOCHECK returns an alternative that matched nothing as it is, GLOB_ONLYDIR keeps the directories.
     */
    public static Object glob(PhpHost host, byte[] pattern, long flags) {
        String text = path(host, pattern, "glob", 1, "pattern");
        if (pattern.length >= 4096) {
            host.warning("glob(): Pattern exceeds the maximum allowed length of 4096 characters");
            return Boolean.FALSE;
        }
        if ((GLOB_AVAILABLE & flags) != flags) {
            host.warning("glob(): At least one of the passed flags is invalid or not supported on this platform");
            return Boolean.FALSE;
        }
        if (text.contains("[:")) {
            host.unmodeled("glob() character classes");
        }
        List<String> patterns = (flags & GLOB_BRACE) != 0
                ? Glob.braces(text, Glob.WINDOWS || (flags & GLOB_NOESCAPE) != 0) : List.of(text);
        List<String> found = new ArrayList<>();
        for (String each : patterns) {
            List<String> matched = new ArrayList<>();
            // PHP calls php_glob without an errfunc: a directory it can't read (GLOB_ERR or not) matches nothing
            Glob.expand(host.files(), each, flags, matched);
            if (matched.isEmpty() && (flags & GLOB_NOCHECK) != 0) {
                // php_glob's globextend of the pattern: its quotes taken off (M_PROTECT) unless GLOB_NOESCAPE
                matched.add(Glob.unescape(each, Glob.WINDOWS || (flags & GLOB_NOESCAPE) != 0));
            } else if ((flags & GLOB_NOSORT) == 0) {
                matched.sort(BYTE_ORDER);
            }
            found.addAll(matched);
        }
        List<String> result = new ArrayList<>();
        for (String path : found) {
            boolean marked = path.endsWith("/") && path.length() > 1;
            if ((flags & GLOB_ONLYDIR) != 0 && !Glob.isDirectory(host.files(), marked
                    ? path.substring(0, path.length() - 1) : path)) {
                continue;
            }
            result.add(path);
        }
        return list(host, result);
    }

    /** php_glob's matching (main/php_glob.c): brace expansion, wildcard segments and the pattern match. */
    private static final class Glob {
        private Glob() {
        }

        /** M_PROTECT: a character a backslash quoted, which brace expansion takes literally. */
        private static final int PROTECT = 0x10000;

        /**
         * php_glob with GLOB_BRACE: the alternatives globexp1/globexp2 expand to, in order. As php_glob, a
         * backslash first protects the character after it (unless noEscape); the alternatives keep it, for the
         * matching that follows to unquote.
         */
        static List<String> braces(String pattern, boolean noEscape) {
            List<Integer> quoted = new ArrayList<>();
            for (int i = 0; i < pattern.length(); i++) {
                char c = pattern.charAt(i);
                if (c == '\\' && !noEscape) {
                    // a trailing backslash protects itself
                    quoted.add((i + 1 < pattern.length() ? pattern.charAt(++i) : '\\') | PROTECT);
                } else {
                    quoted.add((int) c);
                }
            }
            int[] chars = new int[quoted.size()];
            for (int i = 0; i < chars.length; i++) {
                chars[i] = quoted.get(i);
            }
            List<String> out = new ArrayList<>();
            globexp1(chars, out);
            return out;
        }

        /** globexp1: "{}" alone is literal (as csh, for find(1)); else the first '{' is expanded. */
        private static void globexp1(int[] pattern, List<String> out) {
            if (pattern.length == 2 && pattern[0] == '{' && pattern[1] == '}') {
                out.add(unquote(pattern, 0, 2));
                return;
            }
            for (int i = 0; i < pattern.length; i++) {
                if (pattern[i] == '{') {
                    globexp2(pattern, i, out);
                    return;
                }
            }
            out.add(unquote(pattern, 0, pattern.length));
        }

        /**
         * globexp2: the alternatives of the brace at ptr, each with the rest of the pattern after the balanced
         * closing brace, expanded again; [...] is skipped (an unclosed '[' is an ordinary character). Unbalanced,
         * only the part before the brace is globbed, as php_glob does.
         */
        private static void globexp2(int[] pattern, int ptr, List<String> out) {
            int length = pattern.length;
            int depth = 0;
            int pe;
            for (pe = ++ptr; pe < length; pe++) {
                if (pattern[pe] == '[') {
                    int pm = pe;
                    for (pe++; pe < length && pattern[pe] != ']'; pe++) {
                        // to the closing bracket
                    }
                    if (pe == length) {
                        pe = pm;
                    }
                } else if (pattern[pe] == '{') {
                    depth++;
                } else if (pattern[pe] == '}') {
                    if (depth == 0) {
                        break;
                    }
                    depth--;
                }
            }
            String head = unquote(pattern, 0, ptr - 1);
            if (depth != 0 || pe == length) {
                out.add(head);
                return;
            }
            depth = 0;
            int pl = ptr;
            for (int pm = ptr; pm <= pe; pm++) {
                int c = pattern[pm];
                if (c == '[') {
                    int pb = pm;
                    for (pm++; pm < length && pattern[pm] != ']'; pm++) {
                        // to the closing bracket
                    }
                    if (pm == length) {
                        pm = pb;
                    }
                } else if (c == '{') {
                    depth++;
                } else if (c == '}' && depth > 0) {
                    depth--;
                } else if (c == '}' || c == ',' && depth == 0) {
                    int[] alternative = new int[(ptr - 1) + (pm - pl) + (length - pe - 1)];
                    System.arraycopy(pattern, 0, alternative, 0, ptr - 1);
                    System.arraycopy(pattern, pl, alternative, ptr - 1, pm - pl);
                    System.arraycopy(pattern, pe + 1, alternative, ptr - 1 + pm - pl, length - pe - 1);
                    globexp1(alternative, out);
                    pl = pm + 1;
                }
            }
        }

        /** The characters back as a pattern: a protected one with its backslash again. */
        private static String unquote(int[] pattern, int from, int to) {
            StringBuilder out = new StringBuilder(to - from);
            for (int i = from; i < to; i++) {
                if ((pattern[i] & PROTECT) != 0) {
                    out.append('\\');
                }
                out.append((char) (pattern[i] & 0xFFFF));
            }
            return out.toString();
        }

        private static boolean magic(String segment, boolean noEscape) {
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c == '\\' && !noEscape) {
                    i++;
                } else if (c == '*' || c == '?' || c == '[') {
                    return true;
                }
            }
            return false;
        }

        /** The segment's first character with its quote taken off. */
        private static char leading(String segment, boolean noEscape) {
            return !noEscape && segment.length() > 1 && segment.charAt(0) == '\\' ? segment.charAt(1)
                    : segment.charAt(0);
        }

        private static String unescape(String segment, boolean noEscape) {
            if (noEscape || segment.indexOf('\\') < 0) {
                return segment;
            }
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c == '\\' && i + 1 < segment.length()) {
                    c = segment.charAt(++i);
                }
                out.append(c);
            }
            return out.toString();
        }

        /** The host is Windows: PHP for Windows' glob separates path segments with a backslash too. */
        static final boolean WINDOWS = java.io.File.separatorChar == '\\';

        static boolean isDirectory(PhpFileSystem files, String path) {
            try {
                return (files.file(path).stat(true)[2] & S_IFMT) == S_IFDIR;
            } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
                return false;
            }
        }

        /** glob0 of one pattern: its matches (unsorted) into out; false when a directory couldn't be read. */
        static boolean expand(PhpFileSystem files, String pattern, long flags, List<String> out) {
            if (pattern.isEmpty()) {
                return true; // glob1: an empty pattern (what an unbalanced brace leaves of "{a,b") matches nothing
            }
            // PHP for Windows: a backslash separates path segments there (C:\dir\*.txt), so it quotes nothing
            boolean windows = WINDOWS;
            boolean noEscape = windows || (flags & GLOB_NOESCAPE) != 0;
            List<String> segments = new ArrayList<>();
            List<String> separators = new ArrayList<>();
            int start = 0;
            for (int i = 0; i < pattern.length(); i++) {
                char c = pattern.charAt(i);
                if (c == '/' || windows && c == '\\') {
                    segments.add(pattern.substring(start, i));
                    separators.add(String.valueOf(c));
                    start = i + 1;
                }
            }
            segments.add(pattern.substring(start));
            boolean absolute = !separators.isEmpty() && segments.get(0).isEmpty();
            List<String> prefixes = new ArrayList<>();
            prefixes.add(absolute ? separators.get(0) : "");
            boolean ok = true;
            for (int s = absolute ? 1 : 0; s < segments.size(); s++) {
                String segment = segments.get(s);
                boolean last = s == segments.size() - 1;
                String separator = last ? "" : separators.get(s);
                List<String> next = new ArrayList<>();
                if (segment.isEmpty()) {
                    // "a//b", or a trailing "/": kept as written
                    for (String prefix : prefixes) {
                        next.add(prefix + separator);
                    }
                    prefixes = next;
                    continue;
                }
                if (!magic(segment, noEscape)) {
                    String literal = unescape(segment, noEscape);
                    for (String prefix : prefixes) {
                        next.add(prefix + literal + separator);
                    }
                } else {
                    for (String prefix : prefixes) {
                        String directory = prefix.isEmpty() ? "." : prefix;
                        List<String> names;
                        try {
                            names = new ArrayList<>(List.of(".", ".."));
                            names.addAll(files.file(directory).list());
                        } catch (IOException | UnsupportedOperationException | SecurityException
                                 | IllegalArgumentException e) {
                            ok = false;
                            continue;
                        }
                        for (String name : names) {
                            // glob0's pattern has its quotes taken off (CHAR() drops M_PROTECT): an escaped
                            // leading dot matches the dot entries too
                            if (name.startsWith(".") && leading(segment, noEscape) != '.') {
                                continue;
                            }
                            if (match(name, 0, segment, 0, noEscape)) {
                                next.add(prefix + name + separator);
                            }
                        }
                    }
                }
                prefixes = next;
            }
            for (String path : prefixes) {
                try {
                    PhpFile file = files.file(path);
                    if (!file.exists(false)) {
                        continue;
                    }
                    if ((flags & GLOB_MARK) != 0 && !path.endsWith("/") && !(windows && path.endsWith("\\"))
                            && isDirectory(files, path)) {
                        path = path + "/";
                    }
                    out.add(path);
                } catch (UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
                    // not there
                }
            }
            return ok;
        }

        /** php_glob's match(): *, ? and [...] (with ! and ranges); a backslash escapes unless GLOB_NOESCAPE. */
        private static boolean match(String name, int n, String pattern, int p, boolean noEscape) {
            while (p < pattern.length()) {
                char c = pattern.charAt(p++);
                switch (c) {
                    case '*' -> {
                        while (p < pattern.length() && pattern.charAt(p) == '*') {
                            p++;
                        }
                        if (p == pattern.length()) {
                            return true;
                        }
                        for (int i = n; i <= name.length(); i++) {
                            if (match(name, i, pattern, p, noEscape)) {
                                return true;
                            }
                        }
                        return false;
                    }
                    case '?' -> {
                        if (n >= name.length()) {
                            return false;
                        }
                        n++;
                    }
                    case '[' -> {
                        // glob0's compile: '!' (or '^', as fnmatch) negates; without a member and a ']' after it
                        // the '[' is an ordinary character (and so is the '!' after it)
                        int q = p;
                        boolean negate = q < pattern.length() && (pattern.charAt(q) == '!' || pattern.charAt(q) == '^');
                        if (negate) {
                            q++;
                        }
                        if (q >= pattern.length() || pattern.indexOf(']', q + 1) < 0) {
                            if (n >= name.length() || name.charAt(n++) != '[') {
                                return false;
                            }
                            continue;
                        }
                        if (n >= name.length()) {
                            return false;
                        }
                        char k = name.charAt(n++);
                        boolean ok = false;
                        // the first member is taken as it is (a ']' too), then members up to the next ']'
                        char low = pattern.charAt(q++);
                        do {
                            if (q + 1 < pattern.length() && pattern.charAt(q) == '-' && pattern.charAt(q + 1) != ']') {
                                char high = pattern.charAt(q + 1);
                                q += 2;
                                ok |= low <= k && k <= high;
                            } else {
                                ok |= low == k;
                            }
                        } while (q < pattern.length() && (low = pattern.charAt(q++)) != ']');
                        p = q;
                        if (ok == negate) {
                            return false;
                        }
                    }
                    case '\\' -> {
                        if (!noEscape && p < pattern.length()) {
                            c = pattern.charAt(p++);
                        }
                        if (n >= name.length() || name.charAt(n++) != c) {
                            return false;
                        }
                    }
                    default -> {
                        if (n >= name.length() || name.charAt(n++) != c) {
                            return false;
                        }
                    }
                }
            }
            return n == name.length();
        }
    }
}
