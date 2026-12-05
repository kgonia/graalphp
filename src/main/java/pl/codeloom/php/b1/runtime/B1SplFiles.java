package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.PhpFile;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.util.ArrayList;

/** {@code SplFileInfo}, {@code DirectoryIterator}, {@code FilesystemIterator}, {@code RecursiveDirectoryIterator}. */
final class B1SplFiles {
    static final int CURRENT_AS_PATHNAME = 32;
    static final int CURRENT_AS_SELF = 16;
    static final int KEY_AS_FILENAME = 256;
    static final int SKIP_DOTS = 4096;
    static final int UNIX_PATHS = 8192;
    static final int FOLLOW_SYMLINKS = 16384;

    static final int FI_CONSTRUCT = 250, FI_PATH = 251, FI_FILENAME = 252, FI_EXT = 253, FI_BASENAME = 254,
            FI_PATHNAME = 255, FI_REAL = 256, FI_SIZE = 257, FI_TYPE = 258, FI_READ = 259, FI_WRITE = 260,
            FI_EXEC = 261, FI_FILE = 262, FI_DIR = 263, FI_LINK = 264, FI_MTIME = 265, FI_ATIME = 266, FI_CTIME = 267,
            FI_PERMS = 268, FI_PATHINFO = 269, FI_FILEINFO = 270, FI_STRING = 271;
    static final int DI_CONSTRUCT = 280, DI_REWIND = 281, DI_NEXT = 282, DI_VALID = 283, DI_KEY = 284, DI_CURRENT = 285,
            DI_SEEK = 286, DI_DOT = 287, DI_STRING = 288;
    static final int FS_CONSTRUCT = 290, FS_CURRENT = 291, FS_KEY = 292, FS_GET_FLAGS = 293, FS_SET_FLAGS = 294;
    static final int RD_CONSTRUCT = 295, RD_HAS = 296, RD_CHILDREN = 297, RD_SUB_PATH = 298, RD_SUB_PATHNAME = 299;

    private B1SplFiles() {
    }

    static Object exec(B1RequestContext ctx, Object self, int id, int n, Object a, Object b, Object c) {
        switch (id) {
            case FI_CONSTRUCT: return fileConstruct(ctx, self, a);
            case FI_PATH: return text(file(ctx, self) instanceof B1SplDirState dir ? dir.directory : dirOf(file(ctx, self).path));
            case FI_FILENAME: return text(file(ctx, self).filename);
            case FI_EXT: return text(extension(file(ctx, self).filename));
            case FI_BASENAME: return text(basename(file(ctx, self).filename, n >= 1 ? B1Spl.str(ctx, a) : ""));
            case FI_PATHNAME: return text(file(ctx, self).path);
            case FI_REAL: return real(ctx, file(ctx, self).path);
            case FI_SIZE: return Long.valueOf(statOrFail(ctx, self, "getSize", "stat", true)[7]);
            case FI_TYPE: return text(type(ctx, self));
            case FI_READ: return Boolean.valueOf(safe(ctx, file(ctx, self).path).isReadable());
            case FI_WRITE: return Boolean.valueOf(safe(ctx, file(ctx, self).path).isWritable());
            case FI_EXEC: return Boolean.valueOf(safe(ctx, file(ctx, self).path).isExecutable());
            case FI_FILE: return Boolean.valueOf(kind(ctx, file(ctx, self).path, true, 0100000));
            case FI_DIR: return Boolean.valueOf(kind(ctx, file(ctx, self).path, true, 0040000));
            case FI_LINK: return Boolean.valueOf(kind(ctx, file(ctx, self).path, false, 0120000));
            case FI_MTIME: return Long.valueOf(statOrFail(ctx, self, "getMTime", "stat", true)[9]);
            case FI_ATIME: return Long.valueOf(statOrFail(ctx, self, "getATime", "stat", true)[8]);
            case FI_CTIME: return Long.valueOf(statOrFail(ctx, self, "getCTime", "stat", true)[10]);
            case FI_PERMS: return Long.valueOf(statOrFail(ctx, self, "getPerms", "stat", true)[2]);
            case FI_PATHINFO: return pathInfo(ctx, self, n >= 1 ? a : B1Callable.OMITTED);
            case FI_FILEINFO: return info(ctx, self, file(ctx, self).path, n >= 1 ? a : B1Callable.OMITTED, "getFileInfo");
            case FI_STRING: return text(file(ctx, self).path);
            case DI_CONSTRUCT: return dirConstruct(ctx, self, a, 0, "DirectoryIterator");
            case FS_CONSTRUCT: return dirConstruct(ctx, self, a, n >= 2 ? (int) B1Spl.lng(ctx, b, SKIP_DOTS) : SKIP_DOTS, "FilesystemIterator");
            case RD_CONSTRUCT: return dirConstruct(ctx, self, a, n >= 2 ? (int) B1Spl.lng(ctx, b, 0) : 0, "RecursiveDirectoryIterator");
            case DI_REWIND: load(ctx, self); return null;
            case DI_NEXT: {
                B1SplDirState st = dir(ctx, self);
                st.index++;
                sync(st);
                return null;
            }
            case DI_VALID: {
                B1SplDirState st = dir(ctx, self);
                return Boolean.valueOf(st.index >= 0 && st.index < st.names.size());
            }
            case DI_KEY: return Long.valueOf(dir(ctx, self).index);
            case DI_CURRENT: B1Object.retain((B1Object) self); return self;
            case DI_SEEK: return seek(ctx, self, a);
            case DI_DOT: {
                String name = dir(ctx, self).filename;
                return Boolean.valueOf(".".equals(name) || "..".equals(name));
            }
            case DI_STRING: return text(file(ctx, self).filename);
            case FS_CURRENT: return fsCurrent(ctx, self);
            case FS_KEY: return fsKey(ctx, self);
            case FS_GET_FLAGS: return Long.valueOf(dir(ctx, self).flags);
            case FS_SET_FLAGS: {
                B1SplDirState st = dir(ctx, self);
                st.flags = (int) B1Spl.lng(ctx, a, 0);
                sync(st);
                return null;
            }
            case RD_HAS: return hasChild(ctx, self, n > 0 && pl.codeloom.php.core.CoreArgs.bool(
                    ctx.builtins().host, a, "RecursiveDirectoryIterator::hasChildren", 1, "allowLinks"));
            case RD_CHILDREN: return childDir(ctx, self);
            case RD_SUB_PATH: return text(dir(ctx, self).subPath);
            case RD_SUB_PATHNAME: {
                B1SplDirState st = dir(ctx, self);
                String val = st.subPath.isEmpty() ? st.filename : join(st.subPath, st.filename, (st.flags & UNIX_PATHS) != 0);
                return text(val);
            }
            default: throw new IllegalStateException("spl file " + id);
        }
    }

    static String stripTrailingSlash(String path) {
        if (path == null || path.isEmpty()) return "";
        int end = path.length();
        while (end > 1 && (path.charAt(end - 1) == '/' || path.charAt(end - 1) == '\\')) {
            if (end == 3 && path.charAt(1) == ':') break;
            end--;
        }
        return end == path.length() ? path : path.substring(0, end);
    }

    static String baseName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static String dirOf(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        if (slash < 0) return "";
        if (slash == 0) return path.substring(0, 1);
        return path.substring(0, slash);
    }

    private static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0) return "";
        return filename.substring(dot + 1);
    }

    private static String basename(String filename, String suffix) {
        if (suffix != null && !suffix.isEmpty() && filename.endsWith(suffix) && filename.length() > suffix.length()) {
            return filename.substring(0, filename.length() - suffix.length());
        }
        return filename;
    }

    private static B1Bytes text(String value) {
        return B1Bytes.ofUtf8(value == null ? "" : value);
    }

    private static Object fileConstruct(B1RequestContext ctx, Object self, Object path) {
        B1Spl.setState(self, new B1SplFileState(ctx, B1Spl.str(ctx, path)));
        return null;
    }

    private static B1SplFileState file(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplFileState st && st.path != null) return st;
        throw ctx.error("Error", "The " + B1Spl.who(self) + " object has not been initialized");
    }

    private static B1SplDirState dir(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplDirState st && st.opened) return st;
        throw ctx.error("Error", "Object not initialized");
    }

    private static PhpFile safe(B1RequestContext ctx, String path) {
        return ctx.builtinState().files.file(path);
    }

    private static long[] stat(B1RequestContext ctx, String path, boolean follow) {
        try {
            return safe(ctx, path).stat(follow);
        } catch (IOException ex) {
            return null;
        }
    }

    private static long[] statOrFail(B1RequestContext ctx, Object self, String method, String call, boolean follow) {
        B1SplFileState st = file(ctx, self);
        long[] value = stat(ctx, st.path, follow);
        if (value == null) {
            throw ctx.error("RuntimeException", "SplFileInfo::" + method + "(): " + call + " failed for " + st.path);
        }
        return value;
    }

    private static boolean kind(B1RequestContext ctx, String path, boolean follow, int type) {
        if (path == null || path.isEmpty()) return false;
        long[] value = stat(ctx, path, follow);
        return value != null && (value[2] & 0170000) == type;
    }

    private static String type(B1RequestContext ctx, Object self) {
        B1SplFileState st = file(ctx, self);
        long[] value = stat(ctx, st.path, false);
        if (value == null) {
            throw ctx.error("RuntimeException", "SplFileInfo::getType(): Lstat failed for " + st.path);
        }
        long mode = value[2] & 0170000;
        if (mode == 0120000) return "link";
        if (mode == 0040000) return "dir";
        if (mode == 0100000) return "file";
        throw ctx.error("RuntimeException", "SplFileInfo::getType(): Lstat failed for " + st.path);
    }

    private static Object real(B1RequestContext ctx, String path) {
        if (path == null || path.isEmpty()) return Boolean.FALSE;
        try {
            PhpFile f = safe(ctx, path);
            if (!f.exists(true)) return Boolean.FALSE;
            return text(f.canonical().path());
        } catch (IOException ex) {
            return Boolean.FALSE;
        }
    }

    private static Object pathInfo(B1RequestContext ctx, Object self, Object className) {
        B1SplFileState st = file(ctx, self);
        if (st.path == null || st.path.isEmpty()) return null;
        String parent = st instanceof B1SplDirState d ? d.directory : dirOf(st.path);
        if (parent.isEmpty()) parent = ".";
        return info(ctx, self, parent, className, "getPathInfo");
    }

    private static Object info(B1RequestContext ctx, Object self, String path, Object className, String method) {
        String typeName = className != B1Callable.OMITTED && className != null ? B1Spl.str(ctx, className) : "SplFileInfo";
        B1RequestContext.ClassDef def = ctx.classRuntime.lookup(typeName, true);
        if (def == null || !def.isA("splfileinfo")) {
            throw ctx.error("TypeError", "SplFileInfo::" + method
                    + "(): Argument #1 ($class) must be a class name derived from SplFileInfo, " + typeName + " given");
        }
        B1Object obj = ctx.allocate(def.lower(), def.name());
        try {
            B1Object.release(ctx, B1Spl.call1(ctx, obj, "__construct", B1Bytes.ofUtf8(path)));
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, obj, ex));
        }
        return obj;
    }

    private static String openErrorReason(IOException ex) {
        if (ex instanceof NoSuchFileException || ex instanceof FileNotFoundException) {
            return "No such file or directory";
        }
        if (ex instanceof NotDirectoryException) {
            return "Not a directory";
        }
        if (ex instanceof AccessDeniedException) {
            return "Permission denied";
        }
        return "No such file or directory";
    }

    private static Object dirConstruct(B1RequestContext ctx, Object self, Object path, int flags, String display) {
        String raw = B1Spl.str(ctx, path);
        if (raw.isEmpty()) {
            throw ctx.error("ValueError", display + "::__construct(): Argument #1 ($directory) must not be empty");
        }
        B1SplDirState st = new B1SplDirState(ctx, raw, flags);
        st.opened = true;
        B1Spl.setState(self, st);
        loadDir(ctx, self, st, display, raw);
        return null;
    }

    private static void load(B1RequestContext ctx, Object self) {
        B1SplDirState st = dir(ctx, self);
        if (st.directory.isEmpty()) return;
        loadDir(ctx, self, st, B1Spl.who(self), st.directory);
    }

    private static void loadDir(B1RequestContext ctx, Object self, B1SplDirState st, String display, String rawPath) {
        st.names.clear();
        boolean skip = (st.flags & SKIP_DOTS) != 0;
        if (!skip) {
            st.names.add(".");
            st.names.add("..");
        }
        try {
            PhpFile dirFile = safe(ctx, st.directory);
            long[] stbuf = stat(ctx, st.directory, true);
            if (stbuf == null) {
                throw new NoSuchFileException(st.directory);
            }
            if ((stbuf[2] & 0170000) != 0040000) {
                throw new NotDirectoryException(st.directory);
            }
            ArrayList<String> found = new ArrayList<String>(dirFile.list());
            for (int i = 0; i < found.size(); i++) {
                String name = found.get(i);
                if (skip && (".".equals(name) || "..".equals(name))) continue;
                st.names.add(name);
            }
        } catch (IOException ex) {
            throw ctx.error("UnexpectedValueException", display + "::__construct(" + rawPath
                    + "): Failed to open directory: " + openErrorReason(ex));
        }
        st.index = 0;
        sync(st);
    }

    private static void sync(B1SplDirState st) {
        if (st.index < 0 || st.index >= st.names.size()) {
            st.filename = "";
            st.path = "";
            return;
        }
        String name = st.names.get(st.index);
        st.filename = name;
        boolean unix = (st.flags & UNIX_PATHS) != 0;
        st.path = join(st.directory, name, unix);
    }

    static String join(String dir, String name, boolean unix) {
        if (dir.isEmpty() || ".".equals(dir)) return name.equals(".") ? (dir.isEmpty() ? "." : dir) : name;
        String sep = unix ? "/" : (dir.indexOf('\\') >= 0 && dir.indexOf('/') < 0 ? "\\" : (dir.indexOf('/') >= 0 ? "/" : java.io.File.separator));
        if (dir.endsWith("/") || dir.endsWith("\\")) return dir + name;
        return dir + sep + name;
    }

    private static Object seek(B1RequestContext ctx, Object self, Object offset) {
        B1SplDirState st = dir(ctx, self);
        long at = B1Spl.lng(ctx, offset, 0);
        if (at < 0 || at >= st.names.size()) throw ctx.error("OutOfBoundsException", "Seek position " + at + " is out of range");
        st.index = (int) at;
        sync(st);
        return null;
    }

    private static Object fsCurrent(B1RequestContext ctx, Object self) {
        B1SplDirState st = dir(ctx, self);
        if ((st.flags & CURRENT_AS_PATHNAME) != 0) return text(st.path);
        if ((st.flags & CURRENT_AS_SELF) != 0) {
            B1Object.retain((B1Object) self);
            return self;
        }
        return info(ctx, self, st.path, B1Callable.OMITTED, "getFileInfo");
    }

    private static Object fsKey(B1RequestContext ctx, Object self) {
        B1SplDirState st = dir(ctx, self);
        if ((st.flags & KEY_AS_FILENAME) != 0) return text(st.filename);
        return text(st.path);
    }

    private static boolean hasChild(B1RequestContext ctx, Object self, boolean allowLinks) {
        B1SplDirState st = dir(ctx, self);
        if (st.filename.isEmpty() || ".".equals(st.filename) || "..".equals(st.filename)) return false;
        boolean link = kind(ctx, st.path, false, 0120000);
        if (link && !allowLinks && (st.flags & FOLLOW_SYMLINKS) == 0) return false;
        return kind(ctx, st.path, true, 0040000);
    }

    private static Object childDir(B1RequestContext ctx, Object self) {
        B1SplDirState st = dir(ctx, self);
        B1Object obj = (B1Object) self;
        B1Object child = ctx.allocate(obj.type, obj.definition().name());
        try {
            B1Object.release(ctx, B1Spl.call2(ctx, child, "__construct", B1Bytes.ofUtf8(st.path), Long.valueOf(st.flags)));
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, child, ex));
        }
        B1SplDirState childState = dir(ctx, child);
        boolean unix = (st.flags & UNIX_PATHS) != 0;
        childState.subPath = st.subPath.isEmpty() ? st.filename : join(st.subPath, st.filename, unix);
        return child;
    }
}
