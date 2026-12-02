package pl.codeloom.php.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * flock()'s advisory locks, kept as flock(2) keeps them: per open stream, shared (LOCK_SH) or exclusive (LOCK_EX);
 * converting a lock drops it before taking the new one, so a failed LOCK_NB upgrade leaves none, as on Linux;
 * closing the stream releases it.
 *
 * <p>php-src's processes exclude each other through the kernel. Here one table stands for the kernel's: the host's
 * file system owns it ({@link PhpFileSystem#locks}) and decides who shares it (Truffle PHP: the whole JVM, whose
 * contexts are threads of one process, as FileChannel's locks belong to the JVM; B1: its request). For other
 * processes the table holds one OS lock per locked file while it has holders, shared or exclusive as they are, on
 * one byte far past the data: Windows enforces a locked range on reads and writes, where flock() is advisory. Other
 * processes of this runtime see that lock; php-src processes on Linux don't, since Java's locks are fcntl locks
 * there, which flock(2) ignores.
 */
public final class FileLocks {
    static final int LOCKED = 0;
    static final int WOULD_BLOCK = 1;
    static final int FAILED = -1;
    private static final long OS_LOCK_POSITION = Long.MAX_VALUE - 1;

    /** The locked (or waited-for) files by canonical path. */
    private final Map<String, Lock> files = new ConcurrentHashMap<>();
    /**
     * Whether the table is the JVM's only one: the JVM's OS lock on a file then belongs to this table, and finding
     * it taken under another path (a hard link) is no conflict. A table of one request among others can't tell.
     */
    private final boolean jvmWide;

    public FileLocks(boolean jvmWide) {
        this.jvmWide = jvmWide;
    }

    /** One file's lock state. Its monitor guards it and its holders' lock fields; waiters wait on it. */
    static final class Lock {
        private final String key;
        private PhpStreams.Plain exclusive;
        /** Identity set: streams don't override equals. */
        private final Set<PhpStreams.Plain> shared = new HashSet<>();
        private int waiting;
        private boolean removed;
        /** The channel holding the OS lock on the file, or null. */
        private FileChannel osChannel;

        Lock(String key) {
            this.key = key;
        }

        private boolean unheld() {
            return exclusive == null && shared.isEmpty();
        }
    }

    /** flock(LOCK_SH or LOCK_EX, with LOCK_NB if nonBlocking): LOCKED, WOULD_BLOCK or FAILED. */
    int lock(PhpHost host, PhpStreams.Plain stream, boolean exclusive, boolean nonBlocking) {
        String key = key(stream.file);
        if (stream.lock != null && !stream.lock.key.equals(key)) {
            unlock(stream); // the file was renamed since it was locked
        }
        for (;;) {
            Lock lock = files.computeIfAbsent(key, Lock::new);
            synchronized (lock) {
                if (lock.removed) {
                    continue;
                }
                lock.waiting++;
                try {
                    return acquire(host, lock, stream, exclusive, nonBlocking);
                } finally {
                    lock.waiting--;
                    forgetIfUnused(lock);
                }
            }
        }
    }

    /** flock(LOCK_UN), and fclose: releases what the stream holds, if anything. */
    static void unlock(PhpStreams.Plain stream) {
        Lock lock = stream.lock;
        if (lock == null) {
            return;
        }
        FileLocks table = stream.locks;
        synchronized (lock) {
            if (stream.lock == lock) {
                release(lock, stream);
            }
            table.forgetIfUnused(lock);
        }
    }

    private int acquire(PhpHost host, Lock lock, PhpStreams.Plain stream, boolean exclusive, boolean nonBlocking) {
        if (stream.lock == lock) {
            if (stream.lockExclusive == exclusive) {
                return LOCKED;
            }
            release(lock, stream);
        }
        while (lock.exclusive != null || exclusive && !lock.shared.isEmpty()) {
            if (nonBlocking) {
                return WOULD_BLOCK;
            }
            host.await(lock);
        }
        if (lock.unheld()) {
            int result = lockOs(host, lock, stream.file, exclusive, nonBlocking);
            if (result != LOCKED) {
                return result;
            }
        }
        if (exclusive) {
            lock.exclusive = stream;
        } else {
            lock.shared.add(stream);
        }
        stream.lock = lock;
        stream.locks = this;
        stream.lockExclusive = exclusive;
        return LOCKED;
    }

    private static void release(Lock lock, PhpStreams.Plain stream) {
        if (lock.exclusive == stream) {
            lock.exclusive = null;
        } else {
            lock.shared.remove(stream);
        }
        stream.lock = null;
        if (lock.unheld()) {
            closeOs(lock);
        }
        lock.notifyAll();
    }

    /**
     * Takes the file's OS lock for the table's first holder, through a channel the file system opens on the file
     * (no data is read or written through it). A shared lock reads the file, an exclusive one needs it writable;
     * without that, or when the file has no host path (a virtual file system), the lock is the table's alone.
     */
    private int lockOs(PhpHost host, Lock lock, PhpFile file, boolean exclusive, boolean nonBlocking) {
        FileChannel channel;
        try {
            channel = file.lockChannel(exclusive);
        } catch (IOException | UnsupportedOperationException | SecurityException | IllegalArgumentException e) {
            return LOCKED;
        }
        if (channel == null) {
            return LOCKED;
        }
        try {
            FileLock os = nonBlocking ? channel.tryLock(OS_LOCK_POSITION, 1, !exclusive)
                    : channel.lock(OS_LOCK_POSITION, 1, !exclusive);
            if (os == null) {
                closeQuietly(channel);
                return WOULD_BLOCK;
            }
            lock.osChannel = channel;
            return LOCKED;
        } catch (OverlappingFileLockException e) {
            closeQuietly(channel);
            if (!jvmWide) {
                // another table of this JVM (another request) holds the file: its exclusion isn't this table's
                host.unmodeled("flock() of a file another request of this JVM has locked");
            }
            // the JVM holds this file's OS lock under another path (a link): the JVM-wide state excludes
            return LOCKED;
        } catch (IOException e) {
            closeQuietly(channel);
            return FAILED;
        }
    }

    private static void closeOs(Lock lock) {
        if (lock.osChannel != null) {
            closeQuietly(lock.osChannel); // releases the OS lock
            lock.osChannel = null;
        }
    }

    private void forgetIfUnused(Lock lock) {
        if (lock.waiting == 0 && lock.unheld() && !lock.removed) {
            lock.removed = true;
            files.remove(lock.key, lock);
        }
    }

    private static String key(PhpFile file) {
        try {
            return file.canonical().path();
        } catch (IOException | SecurityException | UnsupportedOperationException e) {
            return file.absolute().path();
        }
    }

    private static void closeQuietly(FileChannel channel) {
        try {
            channel.close();
        } catch (IOException e) {
            // nothing more to release
        }
    }
}
