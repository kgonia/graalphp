package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.FileLocks;
import pl.codeloom.php.core.PhpFile;
import pl.codeloom.php.core.PhpFileSystem;
import pl.codeloom.php.core.StreamCore;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * B1's file system for the shared file and stream builtins: java.nio.file, with the request's own current directory
 * (the core's state keeps it; a request never changes the JVM's), so a relative path is the request's. On a POSIX
 * platform stat() is the unix attributes'; elsewhere (Windows) it is PHP for Windows' answer from the basic and DOS
 * attributes (a directory 040777, a file 0100666, 0100444 when read-only, executable as .exe, .com, .bat and .cmd
 * are). Its flock() table is the request's (see {@link FileLocks}).
 */
final class B1FileSystem implements PhpFileSystem {
    /** Whether the platform's files have POSIX permissions and the unix attribute view. */
    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("unix");

    /** The host is Windows, where a backslash separates path segments too. */
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    /**
     * A host path as B1's PHP reports it. B1 is php-src on POSIX (PHP_OS_FAMILY Linux, DIRECTORY_SEPARATOR "/"), whose
     * tsrm_realpath, getcwd and the compiled __FILE__ separate segments with "/": a Windows host's backslashes become
     * slashes (java.nio reads either back), so dirname(), basename() and str_replace(DIRECTORY_SEPARATOR, ...) see
     * the segments PHP on Linux sees.
     */
    static String phpPath(String host) {
        return WINDOWS ? host.replace('\\', '/') : host;
    }

    private final StreamCore.State state;
    private final FileLocks locks = new FileLocks(false);

    B1FileSystem(StreamCore.State state) {
        this.state = state;
    }

    private Path cwd() {
        return state.currentDirectory == null ? Path.of("").toAbsolutePath() : Path.of(state.currentDirectory);
    }

    @Override
    public PhpFile file(String path) {
        Path given = Path.of(path);
        // PHP for Windows' IS_SLASH: a trailing backslash is a trailing separator there too
        boolean slash = path.length() > 1 && (path.endsWith("/") || WINDOWS && path.endsWith("\\"));
        return new Entry(given.isAbsolute() ? given : cwd().resolve(given), slash);
    }

    @Override
    public PhpFile currentDirectory() {
        return new Entry(cwd());
    }

    /** chdir(2): the request's directory becomes the given one's real path. */
    @Override
    public void changeDirectory(PhpFile directory) throws IOException {
        Path path = ((Entry) directory).path;
        if (!Files.exists(path)) {
            throw new NoSuchFileException(path.toString());
        }
        if (!Files.isDirectory(path)) {
            throw new NotDirectoryException(path.toString());
        }
        state.currentDirectory = phpPath(path.toRealPath().toString());
    }

    @Override
    public PhpFile createTempFile(PhpFile directory, String prefix) throws IOException {
        Path in = directory == null ? Path.of(temporaryDirectory()) : ((Entry) directory).path;
        return new Entry(Files.createTempFile(in, prefix, ""));
    }

    @Override
    public String temporaryDirectory() {
        return phpPath(System.getProperty("java.io.tmpdir").replaceAll("[/\\\\]$", ""));
    }

    @Override
    public FileLocks locks() {
        return locks;
    }

    private static LinkOption[] links(boolean follow) {
        return follow ? new LinkOption[0] : new LinkOption[] {LinkOption.NOFOLLOW_LINKS};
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

    /** PHP for Windows' executables: by extension. */
    private static boolean windowsExecutable(Path path) {
        Path name = path.getFileName();
        String text = name == null ? "" : name.toString().toLowerCase(Locale.ROOT);
        return text.endsWith(".exe") || text.endsWith(".com") || text.endsWith(".bat") || text.endsWith(".cmd");
    }

    /** An absolute java.nio path seen as the core's {@link PhpFile}. */
    static final class Entry implements PhpFile {
        final Path path;
        /** Whether the PHP path ended in "/" (which java.nio drops): it then names a directory or fails. */
        private final boolean slash;

        Entry(Path path) {
            this(path, false);
        }

        Entry(Path path, boolean slash) {
            this.path = path;
            this.slash = slash;
        }

        /** POSIX path resolution: "name/" is ENOTDIR when name is a file that isn't a directory. */
        private boolean notDirectory() {
            return slash && Files.exists(path) && !Files.isDirectory(path);
        }

        /** The path, or ENOTDIR (see {@link #notDirectory}). */
        private Path checked() throws NotDirectoryException {
            if (notDirectory()) {
                throw new NotDirectoryException(path.toString());
            }
            return path;
        }

        @Override
        public String path() {
            return phpPath(path.toString());
        }

        @Override
        public String name() {
            Path name = path.getFileName();
            return name == null ? "" : name.toString();
        }

        @Override
        public boolean isAbsolute() {
            return path.isAbsolute();
        }

        @Override
        public PhpFile parent() {
            Path parent = path.getParent();
            return parent == null ? null : new Entry(parent);
        }

        @Override
        public PhpFile resolveSibling(String name) {
            return new Entry(path.resolveSibling(name));
        }

        @Override
        public PhpFile absolute() {
            return new Entry(path.toAbsolutePath().normalize());
        }

        @Override
        public PhpFile canonical() throws IOException {
            return new Entry(checked().toRealPath());
        }

        @Override
        public boolean exists(boolean follow) {
            return Files.exists(path, links(follow)) && !notDirectory();
        }

        @Override
        public boolean isReadable() {
            return Files.isReadable(path) && !notDirectory();
        }

        @Override
        public boolean isWritable() {
            return Files.isWritable(path) && !notDirectory();
        }

        @Override
        public boolean isExecutable() {
            if (notDirectory()) {
                return false;
            }
            if (POSIX) {
                return Files.isExecutable(path);
            }
            return Files.isRegularFile(path) && windowsExecutable(path);
        }

        @Override
        public long[] stat(boolean follow) throws IOException {
            checked();
            LinkOption[] options = links(follow);
            if (POSIX) {
                // Request only numeric/timestamp fields so OpenJDK skips POSIX owner/group NSS lookups (getpwuid/getgrgid).
                Map<String, Object> unix = Files.readAttributes(path,
                        "unix:dev,ino,mode,nlink,uid,gid,rdev,size,lastAccessTime,lastModifiedTime,ctime", options);
                long size = (Long) unix.get("size");
                return new long[] {(Long) unix.get("dev"), (Long) unix.get("ino"), (Integer) unix.get("mode"),
                    (Integer) unix.get("nlink"), (Integer) unix.get("uid"), (Integer) unix.get("gid"),
                    (Long) unix.get("rdev"), size, seconds(unix.get("lastAccessTime")),
                    seconds(unix.get("lastModifiedTime")), seconds(unix.get("ctime")), 4096, (size + 511) / 512};
            }
            BasicFileAttributes basic = Files.readAttributes(path, BasicFileAttributes.class, options);
            DosFileAttributeView dos = Files.getFileAttributeView(path, DosFileAttributeView.class, options);
            boolean readOnly = dos != null && dos.readAttributes().isReadOnly();
            long mode;
            if (basic.isDirectory()) {
                mode = 0040000 | (readOnly ? 0555 : 0777);
            } else if (basic.isSymbolicLink()) {
                mode = 0120000 | 0777;
            } else {
                mode = 0100000 | (readOnly ? 0444 : 0666) | (windowsExecutable(path) ? 0111 : 0);
            }
            long size = basic.isDirectory() ? 0 : basic.size();
            return new long[] {0, 0, mode, 1, 0, 0, 0, size, basic.lastAccessTime().toMillis() / 1000,
                basic.lastModifiedTime().toMillis() / 1000, basic.creationTime().toMillis() / 1000, -1, -1};
        }

        private static long seconds(Object time) {
            return ((FileTime) time).toMillis() / 1000;
        }

        /** chmod(2); on Windows (_chmod) the owner's write bit sets or clears the read-only attribute. */
        @Override
        public void setPermissions(long mode) throws IOException {
            checked();
            if (POSIX) {
                Files.setPosixFilePermissions(path, permissions(mode));
                return;
            }
            DosFileAttributeView dos = Files.getFileAttributeView(path, DosFileAttributeView.class);
            if (!Files.exists(path) || dos == null) {
                throw new NoSuchFileException(path.toString());
            }
            dos.setReadOnly((mode & 0200) == 0);
        }

        @Override
        public void setTimes(long modified, long accessed) throws IOException {
            Files.getFileAttributeView(checked(), BasicFileAttributeView.class).setTimes(
                    FileTime.fromMillis(modified * 1000), FileTime.fromMillis(accessed * 1000), null);
        }

        @Override
        public SeekableByteChannel open(Set<OpenOption> options) throws IOException {
            if (slash && !Files.isDirectory(path) && (options.contains(StandardOpenOption.CREATE)
                    || options.contains(StandardOpenOption.CREATE_NEW))) {
                // open(2) with O_CREAT of "name/" where name isn't a directory
                throw new FileSystemException(path.toString(), null, "Is a directory");
            }
            return Files.newByteChannel(checked(), options);
        }

        @Override
        public List<String> list() throws IOException {
            List<String> names = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(checked())) {
                for (Path entry : stream) {
                    names.add(entry.getFileName().toString());
                }
            }
            return names;
        }

        @Override
        public void createDirectory(long mode) throws IOException {
            if (POSIX) {
                Files.createDirectory(path, PosixFilePermissions.asFileAttribute(permissions(mode)));
            } else {
                Files.createDirectory(path);
            }
        }

        @Override
        public void delete() throws IOException {
            Files.delete(checked());
        }

        @Override
        public void move(PhpFile target) throws IOException {
            Entry to = (Entry) target;
            if (to.slash && Files.exists(path) && !Files.isDirectory(path)) {
                throw new NotDirectoryException(to.path.toString());
            }
            Files.move(checked(), to.checked(), StandardCopyOption.REPLACE_EXISTING);
        }

        @Override
        public long usableSpace() throws IOException {
            return Files.getFileStore(checked()).getUsableSpace();
        }

        @Override
        public FileChannel lockChannel(boolean write) throws IOException {
            return FileChannel.open(checked(), write ? EnumSet.of(StandardOpenOption.READ, StandardOpenOption.WRITE)
                    : EnumSet.of(StandardOpenOption.READ));
        }
    }
}
