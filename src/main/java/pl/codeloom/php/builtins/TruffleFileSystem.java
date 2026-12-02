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
         * stat(2) from the file's attributes: the unix ones where the file system has them; otherwise inode, device,
         * owner and change time are 0 (the change time the modification time), and the mode is the file's type with
         * its POSIX permissions (0644 without them).
         */
        @Override
        @TruffleBoundary
        public long[] stat(boolean follow) throws IOException {
            checked();
            LinkOption[] options = links(follow);
            if (!file.exists(options)) {
                throw new NoSuchFileException(file.getPath());
            }
            boolean directory = file.isDirectory(options);
            boolean link = !follow && file.isSymbolicLink();
            long size = file.size(options);
            long mtime = file.getLastModifiedTime(options).toMillis() / 1000;
            long atime = file.getLastAccessTime(options).toMillis() / 1000;
            long dev = 0;
            long ino = 0;
            long mode = -1;
            long nlink = 1;
            long uid = 0;
            long gid = 0;
            long rdev = 0;
            long ctime = mtime;
            try {
                mode = file.getAttribute(TruffleFile.UNIX_MODE, options);
                dev = file.getAttribute(TruffleFile.UNIX_DEV, options);
                ino = file.getAttribute(TruffleFile.UNIX_INODE, options);
                nlink = file.getAttribute(TruffleFile.UNIX_NLINK, options);
                uid = file.getAttribute(TruffleFile.UNIX_UID, options);
                gid = file.getAttribute(TruffleFile.UNIX_GID, options);
                rdev = file.getAttribute(TruffleFile.UNIX_RDEV, options);
                ctime = file.getAttribute(TruffleFile.UNIX_CTIME, options).toMillis() / 1000;
            } catch (UnsupportedOperationException | IllegalArgumentException e) {
                // no unix attributes: the defaults above
            }
            if (mode < 0) {
                long type = directory ? 0040000 : link ? 0120000 : 0100000;
                long bits = 0644;
                try {
                    bits = 0;
                    for (PosixFilePermission permission : file.getPosixPermissions(options)) {
                        bits |= 1L << (8 - permission.ordinal());
                    }
                } catch (UnsupportedOperationException e) {
                    bits = 0644;
                }
                mode = type | bits;
            }
            return new long[] {dev, ino, mode, nlink, uid, gid, rdev, size, atime, mtime, ctime, 4096,
                (size + 511) / 512};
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
