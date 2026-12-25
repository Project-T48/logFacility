package com.projectt48.logFacility.projectfiles;

import com.projectt48.logFacility.projectfiles.ProjectFilesException.Reason;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A file replaced whole, or not at all: the content goes to a neighbouring temporary file, on the disk before it takes
 * the place of the previous one. Without lock: its callers hold it.
 */
final class WholeFile {

    private static final String PREFIX = ".w-";
    private static final String SUFFIX = ".tmp";

    /** Beyond it, no write is still going on: the program was cut short. */
    private static final Duration LEFT = Duration.ofHours(1);

    /** The folders where what a program cut short left was removed, since this one started: it may be a secret. */
    private static final Set<Path> CLEANED = ConcurrentHashMap.newKeySet();

    private WholeFile() {
    }

    static void replace(Path target, StoredFile.Content content, boolean secret) {
        final Path folder = target.getParent();
        Path temp = null;
        try {
            if (CLEANED.add(folder)) TemporaryFiles.removeLeft(folder, PREFIX, SUFFIX, LEFT);
            temp = AccessRights.newFile(folder, PREFIX, SUFFIX, secret);
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                final OutputStream out = new BufferedOutputStream(Channels.newOutputStream(channel), 1 << 16);
                content.to(out);
                out.flush();
                channel.force(true);
            }
            moveOver(temp, target);
            temp = null;
            keepName(folder);
        } catch (IOException e) {
            throw AccessRights.failed("Cannot write ", target, e);
        } finally {
            removeQuietly(temp);
        }
    }

    /** @return the content, or {@code null} if there is no such file */
    static byte[] read(Path source) {
        for (int attempt = 1; ; attempt++) {
            try {
                return Files.readAllBytes(source);
            } catch (NoSuchFileException e) {
                return null;
            } catch (AccessDeniedException e) {
                // On Windows, the instant another program replaces it.
                if (attempt == 10) throw AccessRights.failed("Cannot read ", source, e);
                FileLocks.pause(attempt * 2L, source);
            } catch (IOException e) {
                throw new ProjectFilesException(Reason.DISK, "Cannot read " + source, e);
            }
        }
    }

    private static void moveOver(Path temp, Path target) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (NoSuchFileException e) {
                throw e;
            } catch (FileSystemException e) {
                // On Windows, as long as another program reads it: an antivirus, a backup.
                if (attempt == 20) throw e;
                FileLocks.pause(Math.min(attempt * 5L, 50), target);
            }
        }
    }

    /** On Linux, the new name itself is only sure once the folder is on the disk. */
    private static void keepName(Path folder) {
        if (Files.getFileAttributeView(folder, PosixFileAttributeView.class) == null) return;
        try (FileChannel names = FileChannel.open(folder, StandardOpenOption.READ)) {
            names.force(true);
        } catch (IOException ignored) {
            // This file system does not do it: the content is there all the same.
        }
    }

    private static void removeQuietly(Path temp) {
        if (temp == null) return;
        try {
            Files.deleteIfExists(temp);
        } catch (IOException ignored) {
            // The failure that led here is the one to report. The next start removes it.
        }
    }
}
