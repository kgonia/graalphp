package pl.codeloom.php.b1.runtime;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;

/**
 * ext/session's request globals (php_ps_globals) of one request: the status, the id, $_SESSION's reference, the data
 * as read (lazy_write), the cookie and SID flags, where the session started, and the files save handler's open data
 * file (ps_files) with its flock(LOCK_EX). {@link B1SessionBuiltins} works on it; RSHUTDOWN and a restore reset it.
 */
final class B1SessionState {
    static final int DISABLED = 0, NONE = 1, ACTIVE = 2;

    int status = NONE;
    /** PS(id), or null. */
    byte[] id;
    /** PS(http_session_vars): the reference $_SESSION was bound to by the last php_session_track_init, or null. */
    B1Ref vars;
    /** PS(session_vars): the data the save handler read, kept for lazy_write; null when none. */
    byte[] readData;
    boolean sendCookie;
    boolean defineSid = true;
    /** The SID constant once php_session_reset_id registered it (its value), else null. */
    byte[] sid;
    /** The user constants defined before SID was: its place in get_defined_constants()'s order. */
    int sidPosition;
    /** PS(session_started_filename) / _lineno, or null. */
    String startedFile;
    int startedLine;
    /** The open files save handler (PS(mod_data)), or null. */
    Files mod;
    /** PS(random): php_session_gc's draw. */
    java.util.SplittableRandom random;

    /** ps_files: the save directory, its depth and file mode, and the data file open for the last key. */
    static final class Files {
        String basedir;
        int dirdepth;
        int filemode;
        byte[] lastKey;
        FileChannel fd;
        FileLock lock;

        /** ps_files_close: the lock goes with the descriptor. */
        void close() {
            FileChannel channel = fd;
            fd = null;
            lock = null;
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // close(2)'s failure is not reported
                }
            }
        }
    }

    /** The request's end (php_rshutdown_session_globals then php_rinit_session_globals) without PHP's frees. */
    void reset() {
        if (mod != null) {
            mod.close();
            mod = null;
        }
        status = NONE;
        id = null;
        vars = null;
        readData = null;
        sendCookie = false;
        defineSid = true;
        sid = null;
        sidPosition = 0;
        startedFile = null;
        startedLine = 0;
    }
}
