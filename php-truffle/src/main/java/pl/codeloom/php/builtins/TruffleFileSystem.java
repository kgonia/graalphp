package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.TruffleLanguage;
import pl.codeloom.php.core.FileLocks;
import pl.codeloom.php.core.PhpFile;
import pl.codeloom.php.core.PhpFileSystem;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Truffle PHP's file system for the shared file and stream builtins: the context's {@link TruffleLanguage.Env}
 * ({@link TruffleFile}), so the embedder's IO policy and file system apply, and the Env's current directory. Its
 * flock() table is the JVM's: Truffle PHP's contexts are threads of one process.
 */
final class TruffleFileSystem implements PhpFileSystem {
    /** flock()'s state for every context of the JVM, as the kernel's is the machine's. */
    private static final FileLocks LOCKS = new FileLocks(true);

    private final TruffleLanguage.Env env;

    TruffleFileSystem(TruffleLanguage.Env env) {
        this.env = env;
    }

    @Override
    @TruffleBoundary
    public PhpFile file(String path) {
        TruffleFile file = env.getPublicTruffleFile(path);
        if (!file.isAbsolute()) {
            // resolved now: TruffleFile's operations with LinkOptions don't resolve against the Env's directory
            file = env.getCurrentWorkingDirectory().resolve(path);
        }
        return new Entry(file, path.length() > 1 && path.endsWith("/"));
    }

    @Override
    @TruffleBoundary
    public PhpFile currentDirectory() {
        return new Entry(env.getCurrentWorkingDirectory());
    }

    /** chdir(2): the directory must exist and be one; the Env resolves relative files against it from now on. */
    @Override
    @TruffleBoundary
    public void changeDirectory(PhpFile directory) throws IOException {
        TruffleFile file = ((Entry) directory).file;
        if (!file.exists()) {
            throw new NoSuchFileException(file.getPath());
        }
        if (!file.isDirectory()) {
            throw new NotDirectoryException(file.getPath());
        }
        try {
            env.setCurrentWorkingDirectory(file.getCanonicalFile());
        } catch (IllegalStateException e) {
            throw new IOException("Operation not permitted", e);
        }
    }

    @Override
    @TruffleBoundary
    public PhpFile createTempFile(PhpFile directory, String prefix) throws IOException {
        return new Entry(env.createTempFile(directory == null ? null : ((Entry) directory).file, prefix, ""));
    }

    @Override
    public String temporaryDirectory() {
        return System.getProperty("java.io.tmpdir").replaceAll("[/\\\\]$", "");
    }

    @Override
    public FileLocks locks() {
        return LOCKS;
    }

    /** The basic attributes stat() reads. */
    private static final List<TruffleFile.AttributeDescriptor<?>> BASIC_STAT = List.of(TruffleFile.SIZE,
            TruffleFile.LAST_MODIFIED_TIME, TruffleFile.LAST_ACCESS_TIME, TruffleFile.IS_DIRECTORY,
            TruffleFile.IS_SYMBOLIC_LINK);
    /** stat()'s attributes on a unix file system: the basic ones and the numeric unix ones (no owner or group). */
    private static final List<TruffleFile.AttributeDescriptor<?>> UNIX_STAT = List.of(TruffleFile.SIZE,
            TruffleFile.LAST_MODIFIED_TIME, TruffleFile.LAST_ACCESS_TIME, TruffleFile.IS_DIRECTORY,
            TruffleFile.IS_SYMBOLIC_LINK, TruffleFile.UNIX_MODE, TruffleFile.UNIX_DEV, TruffleFile.UNIX_INODE,
            TruffleFile.UNIX_NLINK, TruffleFile.UNIX_UID, TruffleFile.UNIX_GID, TruffleFile.UNIX_RDEV,
            TruffleFile.UNIX_CTIME);

    private static LinkOption[] links(boolean follow) {
        return follow ? new LinkOption[0] : new LinkOption[] {LinkOption.NOFOLLOW_LINKS};
    }

    /** A TruffleFile seen as the core's {@link PhpFile}. */
    static final class Entry implements PhpFile {
        final TruffleFile file;
        /** Whether the PHP path ended in "/" (which TruffleFile drops): it then names a directory or fails. */
        private final boolean slash;

        Entry(TruffleFile file) {
            this(file, false);
        }

        Entry(TruffleFile file, boolean slash) {
            this.file = file;
            this.slash = slash;
        }

        /** POSIX path resolution: "name/" is ENOTDIR when name is a file that isn't a directory. */
        private boolean notDirectory() {
            return slash && file.exists() && !file.isDirectory();
        }

        /** The file, or ENOTDIR (see {@link #notDirectory}). */
        private TruffleFile checked() throws NotDirectoryException {
            if (notDirectory()) {
                throw new NotDirectoryException(file.getPath());
            }
            return file;
        }

        @Override
        public String path() {
            return file.getPath();
        }

        @Override
        public String name() {
            String name = file.getName();
            return name == null ? "" : name;
        }

        @Override
        public boolean isAbsolute() {
            return file.isAbsolute();
        }

        @Override
        @TruffleBoundary
        public PhpFile parent() {
            TruffleFile parent = file.getParent();
            return parent == null ? null : new Entry(parent);
        }

        @Override
        @TruffleBoundary
        public PhpFile resolveSibling(String name) {
            return new Entry(file.resolveSibling(name));
        }

        @Override
        @TruffleBoundary
        public PhpFile absolute() {
            return new Entry(file.getAbsoluteFile().normalize());
        }

        @Override
        @TruffleBoundary
        public PhpFile canonical() throws IOException {
            return new Entry(checked().getCanonicalFile());
        }

        @Override
        @TruffleBoundary
        public boolean exists(boolean follow) {
            return file.exists(links(follow)) && !notDirectory();
        }

        @Override
        @TruffleBoundary
        public boolean isReadable() {
            return file.isReadable() && !notDirectory();
        }

        @Override
        @TruffleBoundary
        public boolean isWritable() {
            return file.isWritable() && !notDirectory();
        }

        @Override
        @TruffleBoundary
        public boolean isExecutable() {
            return file.isExecutable() && !notDirectory();
        }

        /**
         * stat(2) from the file's attributes, read in one {@link TruffleFile#getAttributes} call (one stat of the
         * file on the default file system): the unix ones where the file system has them, numeric only (uid and gid,
         * never the owner and group principals, whose names would cost NSS lookups); otherwise the basic ones, with
         * inode, device, owner and change time 0 (the change time the modification time), and the mode the file's
         * type with its POSIX permissions (0644 without them).
         */
        @Override
        @TruffleBoundary
        public long[] stat(boolean follow) throws IOException {
            checked();
            LinkOption[] options = links(follow);
            TruffleFile.Attributes unix = null;
            TruffleFile.Attributes basic;
            try {
                unix = file.getAttributes(UNIX_STAT, options);
                basic = unix;
            } catch (UnsupportedOperationException | IllegalArgumentException e) {
                // no unix attributes (a file system without the view): the basic ones
                basic = file.getAttributes(BASIC_STAT, options);
            } catch (NoSuchFileException e) {
                throw new NoSuchFileException(file.getPath());
            }
            boolean directory = basic.get(TruffleFile.IS_DIRECTORY);
            boolean link = !follow && basic.get(TruffleFile.IS_SYMBOLIC_LINK);
            long size = basic.get(TruffleFile.SIZE);
            long mtime = basic.get(TruffleFile.LAST_MODIFIED_TIME).toMillis() / 1000;
            long atime = basic.get(TruffleFile.LAST_ACCESS_TIME).toMillis() / 1000;
            if (unix != null) {
                return new long[] {unix.get(TruffleFile.UNIX_DEV), unix.get(TruffleFile.UNIX_INODE),
                    unix.get(TruffleFile.UNIX_MODE), unix.get(TruffleFile.UNIX_NLINK), unix.get(TruffleFile.UNIX_UID),
                    unix.get(TruffleFile.UNIX_GID), unix.get(TruffleFile.UNIX_RDEV), size, atime, mtime,
                    unix.get(TruffleFile.UNIX_CTIME).toMillis() / 1000, 4096, (size + 511) / 512};
            }
            long type = directory ? 0040000 : link ? 0120000 : 0100000;
            long bits;
            try {
                bits = 0;
                for (PosixFilePermission permission : file.getPosixPermissions(options)) {
                    bits |= 1L << (8 - permission.ordinal());
                }
            } catch (UnsupportedOperationException e) {
                bits = 0644;
            }
            return new long[] {0, 0, type | bits, 1, 0, 0, 0, size, atime, mtime, mtime, 4096, (size + 511) / 512};
        }

        @Override
        @TruffleBoundary
        public void setPermissions(long mode) throws IOException {
            if (!checked().exists()) {
                throw new NoSuchFileException(file.getPath());
            }
            try {
                file.setPosixPermissions(permissions(mode));
            } catch (UnsupportedOperationException e) {
                // a file system without POSIX permissions (Windows) keeps the file as it is
            }
        }

        @Override
        @TruffleBoundary
        public void setTimes(long modified, long accessed) throws IOException {
            checked().setLastModifiedTime(java.nio.file.attribute.FileTime.fromMillis(modified * 1000));
            file.setLastAccessTime(java.nio.file.attribute.FileTime.fromMillis(accessed * 1000));
        }

        @Override
        @TruffleBoundary
        public SeekableByteChannel open(Set<OpenOption> options) throws IOException {
            if (slash && !file.isDirectory() && (options.contains(StandardOpenOption.CREATE)
                    || options.contains(StandardOpenOption.CREATE_NEW))) {
                // open(2) with O_CREAT of "name/" where name isn't a directory
                throw new FileSystemException(file.getPath(), null, "Is a directory");
            }
            return checked().newByteChannel(options);
        }

        @Override
        @TruffleBoundary
        public List<String> list() throws IOException {
            List<String> names = new ArrayList<>();
            try (DirectoryStream<TruffleFile> stream = checked().newDirectoryStream()) {
                for (TruffleFile entry : stream) {
                    names.add(entry.getName());
                }
            }
            return names;
        }

        /** mkdir(2) with the mode's permissions (the umask applies); a file system without them takes none. */
        @Override
        @TruffleBoundary
        public void createDirectory(long mode) throws IOException {
            FileAttribute<?> attribute = PosixFilePermissions.asFileAttribute(permissions(mode));
            try {
                file.createDirectory(attribute);
            } catch (UnsupportedOperationException e) {
                file.createDirectory();
            }
        }

        @Override
        @TruffleBoundary
        public void delete() throws IOException {
            checked().delete();
        }

        @Override
        @TruffleBoundary
        public void move(PhpFile target) throws IOException {
            Entry to = (Entry) target;
            if (to.slash && file.exists() && !file.isDirectory()) {
                throw new NotDirectoryException(to.file.getPath());
            }
            checked().move(to.checked(), StandardCopyOption.REPLACE_EXISTING);
        }

        @Override
        @TruffleBoundary
        public long usableSpace() throws IOException {
            return checked().getFileStoreInfo().getUsableSpace();
        }

        /**
         * TruffleFile's channels don't expose FileChannel's locks, so the lock channel is opened on the host path of
         * the file's canonical name; a virtual file system has none.
         */
        @Override
        @TruffleBoundary
        public FileChannel lockChannel(boolean write) throws IOException {
            Path host;
            try {
                host = Path.of(checked().getCanonicalFile().getPath());
            } catch (IllegalArgumentException | UnsupportedOperationException e) {
                return null;
            }
            return FileChannel.open(host, write ? EnumSet.of(StandardOpenOption.READ, StandardOpenOption.WRITE)
                    : EnumSet.of(StandardOpenOption.READ));
        }
    }

    /** The rwx bits of a mode as POSIX permissions. */
    private static Set<PosixFilePermission> permissions(long mode) {
        StringBuilder text = new StringBuilder();
        String letters = "rwxrwxrwx";
        for (int i = 0; i < 9; i++) {
            text.append((mode & (1L << (8 - i))) != 0 ? letters.charAt(i) : '-');
        }
        return PosixFilePermissions.fromString(text.toString());
    }
}
