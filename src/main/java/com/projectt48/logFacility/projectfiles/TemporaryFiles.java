package com.projectt48.logFacility.projectfiles;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Files that only serve for a while: this account's alone from their first instant. Whoever makes one removes it; what a
 * program cut short left behind is removed by the next one.
 *
 * <p>An {@link IOException} here, as from the streams they serve.
 */
public final class TemporaryFiles {

    /** In the folder of the system, where a file may serve a long download. */
    private static final Duration LEFT = Duration.ofDays(1);

    /** What was looked for since the program started. */
    private static final Set<String> CLEANED = ConcurrentHashMap.newKeySet();

    private TemporaryFiles() {
    }

    /** A new file in the temporary folder of the system. The prefix must be the project's own. */
    public static Path file(String prefix, String suffix) throws IOException {
        final Path system = system();
        if (CLEANED.add(prefix)) removeLeft(system, prefix, suffix, LEFT);
        return AccessRights.newFile(system, prefix, suffix, false);
    }

    /** A new folder in the temporary folder of the system. The prefix must be the project's own. */
    public static Path folder(String prefix) throws IOException {
        final Path system = system();
        if (CLEANED.add(prefix)) removeLeft(system, prefix, "", LEFT);
        return AccessRights.newFolder(system, prefix);
    }

    /** A new file in that folder, which must exist: beside the one it will replace, for instance. */
    public static Path fileIn(Path folder, String prefix, String suffix) throws IOException {
        return AccessRights.newFile(folder, prefix, suffix, false);
    }

    private static Path system() {
        return Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
    }

    /** Removes what begins and ends that way, untouched for that long. It is not worth stopping for. */
    static void removeLeft(Path folder, String prefix, String suffix, Duration age) {
        final Instant limit = Instant.now().minus(age);
        try (DirectoryStream<Path> all = Files.newDirectoryStream(folder, entry -> {
            final String name = entry.getFileName().toString();
            return name.startsWith(prefix) && name.endsWith(suffix);
        })) {
            for (Path one : all) {
                if (Files.getLastModifiedTime(one, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(limit)) removeTree(one);
            }
        } catch (IOException | RuntimeException notOurs) {
            // Someone else's, or still open: they will be looked for again at the next start.
        }
    }

    private static void removeTree(Path root) throws IOException {
        final List<Path> all;
        // Without following the links.
        try (Stream<Path> tree = Files.walk(root)) {
            all = new ArrayList<>(tree.collect(Collectors.toList()));
        }
        Collections.reverse(all);
        for (Path one : all) Files.deleteIfExists(one);
    }
}
