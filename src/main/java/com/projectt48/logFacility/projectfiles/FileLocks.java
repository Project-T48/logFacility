package com.projectt48.logFacility.projectfiles;

import com.projectt48.logFacility.projectfiles.ProjectFilesException.Reason;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * One writer at a time for a file: among the threads of this program, and among the programs of this machine.
 *
 * <p>Between programs, the lock is held on a file {@code .lock} beside the file written, at a place that depends on
 * its name: two files of a folder do not wait for each other. The system frees it if the program dies. It is only put
 * in this project's folders. Readers do not need it: a file is replaced whole.
 *
 * <p>A lock is on the object, whatever its format: {@code server.xml} and {@code server.json} have the same one.
 */
final class FileLocks {

    static final String FILE = ".lock";

    private static final long PATIENCE_MS = 15_000;

    /** In a fixed number: a map of one lock per file would only ever grow. */
    private static final ReentrantReadWriteLock[] THREADS = new ReentrantReadWriteLock[512];

    /** The {@code .lock} files open now. On Linux, closing one frees every lock this program holds on it. */
    private static final Map<Path, Shared> OPEN = new HashMap<>();

    /** What this thread already holds: it may write another file, or the same again, while it does. */
    private static final ThreadLocal<Set<Path>> MINE = ThreadLocal.withInitial(HashSet::new);

    static {
        for (int i = 0; i < THREADS.length; i++) THREADS[i] = new ReentrantReadWriteLock(true);
    }

    private FileLocks() {
    }

    private static final class Shared {
        private final FileChannel channel;
        private int users;

        private Shared(FileChannel channel) {
            this.channel = channel;
        }
    }

    static <T> T reading(Path file, Supplier<T> work) {
        final ReentrantReadWriteLock threads = threads(object(file));
        // A writer may read: it would wait for itself otherwise.
        if (threads.isWriteLockedByCurrentThread()) return work.get();
        acquire(threads.readLock(), file);
        try {
            return work.get();
        } finally {
            threads.readLock().unlock();
        }
    }

    /**
     * @param ours whether the folder is this project's: elsewhere, no {@code .lock} is left
     */
    static <T> T writing(Path file, boolean ours, Supplier<T> work) {
        final Path object = object(file);
        final Lock threads = threads(object).writeLock();
        acquire(threads, file);
        try {
            if (!ours || !Files.isDirectory(object.getParent()) || !MINE.get().add(object)) return work.get();
            try {
                return betweenPrograms(object, file, work);
            } finally {
                MINE.get().remove(object);
                if (MINE.get().isEmpty()) MINE.remove();
            }
        } finally {
            threads.unlock();
        }
    }

    private static <T> T betweenPrograms(Path object, Path file, Supplier<T> work) {
        final Path place = object.resolveSibling(FILE);
        final Shared shared;
        try {
            shared = open(place);
        } catch (IOException e) {
            throw AccessRights.failed("Cannot open ", place, e);
        }
        try {
            final FileLock lock = await(shared.channel, position(object), file);
            try {
                return work.get();
            } finally {
                if (lock != null) lock.release();
            }
        } catch (IOException e) {
            throw new ProjectFilesException(Reason.DISK, "Cannot free " + place, e);
        } finally {
            close(place, shared);
        }
    }

    /** @return {@code null} where the file system has no locks */
    private static FileLock await(FileChannel channel, long position, Path file) {
        final long limit = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PATIENCE_MS);
        long pause = 1;
        while (true) {
            try {
                final FileLock lock = channel.tryLock(position, 1, false);
                if (lock != null) return lock;
            } catch (OverlappingFileLockException heldInThisProgram) {
                // By a copy of this class in another project: same wait.
            } catch (IOException noLocksHere) {
                return null;
            }
            if (System.nanoTime() > limit) {
                throw new ProjectFilesException(Reason.BUSY, "Another program has kept " + file + " for "
                        + PATIENCE_MS / 1000 + " seconds");
            }
            pause(pause, file);
            pause = Math.min(pause * 2, 50);
        }
    }

    private static Shared open(Path place) throws IOException {
        synchronized (OPEN) {
            Shared shared = OPEN.get(place);
            if (shared == null) {
                if (!Files.exists(place)) AccessRights.newFile(place);
                shared = new Shared(FileChannel.open(place, StandardOpenOption.WRITE));
                OPEN.put(place, shared);
            }
            shared.users++;
            return shared;
        }
    }

    private static void close(Path place, Shared shared) {
        synchronized (OPEN) {
            if (--shared.users > 0) return;
            OPEN.remove(place);
            try {
                shared.channel.close();
            } catch (IOException ignored) {
                // Nothing is held on it any more.
            }
        }
    }

    /** The file without the extension of its format. */
    private static Path object(Path file) {
        final Path target = file.toAbsolutePath().normalize();
        return FileFormat.of(target).map(format -> {
            final String name = target.getFileName().toString();
            return target.resolveSibling(name.substring(0, name.length() - format.extension().length()));
        }).orElse(target);
    }

    /** Path compares as the system does, upper and lower case included. */
    private static ReentrantReadWriteLock threads(Path object) {
        final int hash = object.hashCode();
        return THREADS[Math.floorMod(hash ^ (hash >>> 16), THREADS.length)];
    }

    private static long position(Path object) {
        long hash = 1125899906842597L;
        final String name = object.getFileName().toString().toLowerCase(Locale.ROOT);
        for (int i = 0; i < name.length(); i++) hash = 31 * hash + name.charAt(i);
        return hash & 0x3fffffffffffffffL;
    }

    private static void acquire(Lock lock, Path file) {
        try {
            // Without a limit, two writers that each want the other's file would wait for ever.
            if (lock.tryLock(PATIENCE_MS, TimeUnit.MILLISECONDS)) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProjectFilesException(Reason.BUSY, "Interrupted while waiting for " + file, e);
        }
        throw new ProjectFilesException(Reason.BUSY, file + " has been in use for " + PATIENCE_MS / 1000 + " seconds");
    }

    static void pause(long milliseconds, Path file) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProjectFilesException(Reason.BUSY, "Interrupted while waiting for " + file, e);
        }
    }
}
