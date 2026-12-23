package com.projectt48.logFacility.fonction;

import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Exclusive hold on a log file nobody is writing to, for as long as it is read, sent or deleted.
 * <p>
 * It takes the very lock {@link java.util.logging.FileHandler} uses ({@code xxx.log.lck}): a program
 * starting in the meantime sees the file as taken and writes elsewhere, whatever its logFacility version.
 * <p>
 * Never use this class on a file this JVM is writing to: on Linux, merely closing a channel
 * on the {@code .lck} releases every lock the process holds on it.
 */
final class fileClaim implements AutoCloseable {

    /** Files claimed by this JVM: their lock must not be probed (see above) */
    private static final Set<Path> CLAIMED = ConcurrentHashMap.newKeySet();

    private final Path lockPath;
    private final FileChannel channel;

    private fileClaim(Path lockPath, FileChannel channel) {
        this.lockPath = lockPath;
        this.channel = channel;
    }

    private static Path lockPathOf(File file) {
        return Path.of(file.getPath() + ".lck");
    }

    /**
     * Whether another program holds this file. A {@code .lck} left by a crash is no longer
     * locked: the file is then free.
     */
    static boolean isHeld(File file) {
        Path lockPath = lockPathOf(file);
        if (CLAIMED.contains(lockPath)) return true;
        if (!Files.exists(lockPath)) return false;

        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.WRITE);
             FileLock probe = channel.tryLock()) {
            return probe == null;
        } catch (IOException | OverlappingFileLockException e) {
            return true; // Unknown: the file is left alone
        }
    }

    /**
     * @return the hold on the file, or {@code null} if it is in use or cannot be locked
     */
    static @Nullable fileClaim tryClaim(File file) {
        Path lockPath = lockPathOf(file);
        if (!CLAIMED.add(lockPath)) return null;

        FileChannel channel = null;
        boolean claimed = false;
        try {
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            claimed = channel.tryLock() != null;
        } catch (IOException | OverlappingFileLockException e) {
            // In use, or not lockable: the file is left alone
        } finally {
            if (!claimed) {
                closeQuietly(channel);
                CLAIMED.remove(lockPath);
            }
        }
        return claimed ? new fileClaim(lockPath, channel) : null;
    }

    /**
     * Releases the file. The {@code .lck} is deleted while still locked, so that
     * the one of a program taking over right after is never deleted by mistake.
     */
    @Override
    public void close() {
        try {
            Files.deleteIfExists(lockPath);
        } catch (IOException ignored) {
            // An unlocked .lck left behind is harmless
        }
        closeQuietly(channel);
        CLAIMED.remove(lockPath);
    }

    private static void closeQuietly(@Nullable FileChannel channel) {
        if (channel == null) return;
        try {
            channel.close();
        } catch (IOException ignored) {
        }
    }
}
