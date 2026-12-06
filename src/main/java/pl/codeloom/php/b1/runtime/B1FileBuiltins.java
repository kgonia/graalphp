package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.FileCore;

/**
 * ext/standard's filesystem functions on B1 (filestat.c, file.c, dir.c): zend_parse_parameters here, the shared
 * core's {@link FileCore} (Truffle PHP's too) for the rest, over the request's {@link B1FileSystem}. The arguments
 * are held for the call, as php-src's frame holds them: a path's __toString, a warning's output handler or a
 * directory handle's release run PHP code meanwhile.
 */
final class B1FileBuiltins extends B1Module {
    /** The php_stat family, by id: its FileCore type. */
    private static final String[] STAT_NAMES = {"file_exists", "is_file", "is_dir", "is_link", "is_readable",
        "is_writable", "is_writeable", "is_executable", "filesize", "filemtime", "fileatime", "filectime", "fileperms",
        "fileinode", "fileowner", "filegroup", "filetype", "stat", "lstat"};
    private static final int[] STAT_TYPES = {FileCore.FS_EXISTS, FileCore.FS_IS_FILE, FileCore.FS_IS_DIR,
        FileCore.FS_IS_LINK, FileCore.FS_IS_R, FileCore.FS_IS_W, FileCore.FS_IS_W, FileCore.FS_IS_X, FileCore.FS_SIZE,
        FileCore.FS_MTIME, FileCore.FS_ATIME, FileCore.FS_CTIME, FileCore.FS_PERMS, FileCore.FS_INODE,
        FileCore.FS_OWNER, FileCore.FS_GROUP, FileCore.FS_TYPE, FileCore.FS_STAT, FileCore.FS_LSTAT};
    private static final int STATS = 100;
    private static final int CLEARSTATCACHE = 0, REALPATH = 1, TEMPNAM = 2, SYS_GET_TEMP_DIR = 3, GETCWD = 4,
            CHDIR = 5, MKDIR = 6, RMDIR = 7, UNLINK = 8, RENAME = 9, COPY = 10, TOUCH = 11, CHMOD = 12, SCANDIR = 13,
            OPENDIR = 14, READDIR = 15, CLOSEDIR = 16, REWINDDIR = 17, GLOB = 18, DISK_FREE_SPACE = 19,
            MD5_FILE = 20, SHA1_FILE = 21;

    static void register(B1BuiltinRegistry.Builder b) {
        B1FileBuiltins m = new B1FileBuiltins();
        for (int i = 0; i < STAT_NAMES.length; i++) b.add(STAT_NAMES[i], m, STATS + i);
        b.add("clearstatcache", m, CLEARSTATCACHE);
        b.add("realpath", m, REALPATH);
        b.add("tempnam", m, TEMPNAM);
        b.add("sys_get_temp_dir", m, SYS_GET_TEMP_DIR);
        b.add("getcwd", m, GETCWD);
        b.add("chdir", m, CHDIR);
        b.add("mkdir", m, MKDIR);
        b.add("rmdir", m, RMDIR);
        b.add("unlink", m, UNLINK);
        b.add("rename", m, RENAME);
        b.add("copy", m, COPY);
        b.add("touch", m, TOUCH);
        b.add("chmod", m, CHMOD);
        b.add("scandir", m, SCANDIR);
        b.add("opendir", m, OPENDIR);
        b.add("readdir", m, READDIR);
        b.add("closedir", m, CLOSEDIR);
        b.add("rewinddir", m, REWINDDIR);
        b.add("glob", m, GLOB);
        b.add("disk_free_space", m, DISK_FREE_SPACE);
        b.add("md5_file", m, MD5_FILE);
        b.add("sha1_file", m, SHA1_FILE);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        // the functions whose first parameter is a path (clearstatcache's is a bool, the dir functions' a handle)
        if (args.length > 0 && fn.id != CLEARSTATCACHE && fn.id != READDIR && fn.id != CLOSEDIR && fn.id != REWINDDIR)
            args = B1UserWrappers.decline(ctx, fn, args, 0);
        if (args.length > 1 && (fn.id == RENAME || fn.id == COPY)) args = B1UserWrappers.decline(ctx, fn, args, 1);
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = fn.id >= STATS ? FileCore.stat(host(ctx), fn.name, STAT_TYPES[fn.id - STATS], path(ctx, fn, args, held, 0))
                    : fn.id < SCANDIR ? paths(ctx, fn, args, held) : directories(ctx, fn, args, held);
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    private static Object paths(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case CLEARSTATCACHE: {
                if (has(args, 0)) bool(ctx, fn, args[0], 0);
                FileCore.clearStatCache(host, has(args, 1) ? path(ctx, fn, args, held, 1) : EMPTY);
                return null;
            }
            case REALPATH: return FileCore.realpath(host, path(ctx, fn, args, held, 0));
            case TEMPNAM: {
                byte[] directory = path(ctx, fn, args, held, 0);
                return FileCore.tempnam(host, directory, path(ctx, fn, args, held, 1));
            }
            case SYS_GET_TEMP_DIR: return FileCore.tempDirectory(host);
            case GETCWD: return FileCore.getcwd(host);
            case CHDIR: return FileCore.chdir(host, path(ctx, fn, args, held, 0));
            case MKDIR: {
                byte[] directory = path(ctx, fn, args, held, 0);
                long mode = lng(ctx, fn, args, 1, 0777);
                boolean recursive = bool(ctx, fn, args, 2, false);
                return FileCore.mkdir(host, directory, mode, recursive, optional(args, 3));
            }
            case RMDIR: return FileCore.rmdir(host, path(ctx, fn, args, held, 0), optional(args, 1));
            case UNLINK: return FileCore.unlink(host, path(ctx, fn, args, held, 0), optional(args, 1));
            case RENAME: {
                byte[] from = path(ctx, fn, args, held, 0);
                return FileCore.rename(host, from, path(ctx, fn, args, held, 1), optional(args, 2));
            }
            case COPY: {
                byte[] from = path(ctx, fn, args, held, 0);
                return FileCore.copy(host, from, path(ctx, fn, args, held, 1), optional(args, 2));
            }
            case TOUCH: {
                byte[] filename = path(ctx, fn, args, held, 0);
                Long mtime = nullableLng(ctx, fn, args, 1);
                return FileCore.touch(host, filename, mtime, nullableLng(ctx, fn, args, 2));
            }
            case CHMOD: {
                byte[] filename = path(ctx, fn, args, held, 0);
                return FileCore.chmod(host, filename, lng(ctx, fn, args[1], 1));
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    private static Object directories(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        B1CoreHost host = host(ctx);
        switch (fn.id) {
            case SCANDIR: {
                byte[] directory = path(ctx, fn, args, held, 0);
                long order = lng(ctx, fn, args, 1, 0);
                return FileCore.scandir(host, directory, order, optional(args, 2));
            }
            case OPENDIR: return FileCore.opendir(host, path(ctx, fn, args, held, 0), optional(args, 1));
            case READDIR: return FileCore.readdir(host, optional(args, 0));
            case CLOSEDIR: { FileCore.closedir(host, optional(args, 0)); return null; }
            case REWINDDIR: { FileCore.rewinddir(host, optional(args, 0)); return null; }
            case GLOB: {
                byte[] pattern = path(ctx, fn, args, held, 0);
                return FileCore.glob(host, pattern, lng(ctx, fn, args, 1, 0));
            }
            case DISK_FREE_SPACE: return FileCore.diskFreeSpace(host, path(ctx, fn, args, held, 0));
            case MD5_FILE, SHA1_FILE: {
                byte[] filename = path(ctx, fn, args, held, 0);
                boolean binary = bool(ctx, fn, args, 1, false);
                return FileCore.hashFile(host, fn.name, fn.id == MD5_FILE ? "MD5" : "SHA-1", filename, binary);
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    private static final byte[] EMPTY = {};

    /** A string (path) parameter of a held call: an object given goes once converted, as php-src's frame lets it. */
    static byte[] path(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held, int index) {
        Object value = args[index];
        if (value instanceof B1Bytes b) return b.raw();
        byte[] bytes = str(ctx, fn, value, index);
        if (value instanceof B1Object) converted(ctx, held, index);
        return bytes;
    }

    /** An optional parameter as given (a context, a directory handle), or null when not passed. */
    static Object optional(Object[] args, int index) {
        return has(args, index) ? args[index] : null;
    }
}
