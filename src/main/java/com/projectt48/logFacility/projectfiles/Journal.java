package com.projectt48.logFacility.projectfiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A log that only grows at its end: one line per entry, on the disk before {@link #append} returns. What is already
 * written is never written again, so an entry costs the same on a full day as on an empty one.
 *
 * <p>With a limit, the full file becomes {@code <name>.1}, the former {@code .1} becomes {@code .2}, and the oldest is
 * removed.
 */
public final class Journal {

    /** The size of each log after our last line. An antivirus makes reading its end cost ten times what writing does. */
    private static final Map<Path, Long> ENDS = new ConcurrentHashMap<>();

    private final StoredFile file;
    private final long maxBytes;
    private final int former;

    Journal(StoredFile file, long maxBytes, int former) {
        this.file = file;
        this.maxBytes = maxBytes;
        this.former = former;
    }

    /** The log of this path, which comes from elsewhere. {@link ProjectFiles#journal} gives those of the project. */
    public static Journal at(Path path) {
        return new Journal(StoredFile.at(path), 0, 0);
    }

    /**
     * @param maxBytes for each file
     * @param former   how many full files are kept beside the current one
     */
    public Journal limitedTo(long maxBytes, int former) {
        if (maxBytes <= 0 || former < 0) throw new IllegalArgumentException("Limit: " + maxBytes + " bytes, " + former);
        return new Journal(file, maxBytes, former);
    }

    public Path path() {
        return file.path();
    }

    /**
     * Adds an entry.
     *
     * @throws IllegalArgumentException if it holds a line break: it would read back as two. {@link #join} takes care of
     * them
     */
    public void append(String line) {
        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("An entry is one line.");
        }
        final byte[] entry = (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        file.alone(() -> {
            try {
                add(entry);
                return null;
            } catch (IOException e) {
                throw AccessRights.failed("Cannot add to ", file.path(), e);
            }
        });
    }

    private void add(byte[] entry) throws IOException {
        final Path path = file.path();
        if (maxBytes > 0 && Files.exists(path) && Files.size(path) > 0 && Files.size(path) + entry.length > maxBytes) {
            turn(path);
        }
        if (!Files.exists(path)) AccessRights.newFile(path);
        final long size = Files.size(path);
        // A line cut short by a crash stays alone: it does not take this one with it.
        final boolean cut = size > 0 && !Long.valueOf(size).equals(ENDS.get(path)) && !endsWithLine(path, size);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            long end = size;
            if (cut) end = write(channel, System.lineSeparator().getBytes(StandardCharsets.UTF_8), end);
            end = write(channel, entry, end);
            channel.force(false);
            if (ENDS.size() > 100) ENDS.clear();
            ENDS.put(path, end);
        }
    }

    private static boolean endsWithLine(Path path, long size) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            final ByteBuffer last = ByteBuffer.allocate(1);
            channel.read(last, size - 1);
            return last.get(0) == '\n';
        }
    }

    /** @return where it ends */
    private static long write(FileChannel channel, byte[] content, long from) throws IOException {
        final ByteBuffer buffer = ByteBuffer.wrap(content);
        long at = from;
        while (buffer.hasRemaining()) at += channel.write(buffer, at);
        return at;
    }

    private void turn(Path path) throws IOException {
        Files.deleteIfExists(numbered(path, former));
        for (int number = former - 1; number >= 0; number--) {
            final Path from = numbered(path, number);
            if (Files.exists(from)) Files.move(from, numbered(path, number + 1), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Path numbered(Path path, int number) {
        return number == 0 ? path : path.resolveSibling(path.getFileName() + "." + number);
    }

    /** Every entry kept, from the oldest to the most recent. */
    public List<String> lines() {
        if (!Files.isDirectory(file.path().getParent())) return List.of();
        // As a writer: the files change names when one is full.
        return file.alone(() -> {
            final List<String> lines = new ArrayList<>();
            for (int number = former; number >= 0; number--) {
                lines.addAll(StoredFile.linesOf(StoredFile.textOf(WholeFile.read(numbered(file.path(), number)))));
            }
            return lines;
        });
    }

    // ----- Fields -----

    /** One line of these fields, separated by tabs; {@link #split} gives them back, whatever they hold. */
    public static String join(String... fields) {
        final StringBuilder line = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) line.append('\t');
            if (fields[i] == null) {
                line.append("\\0");
                continue;
            }
            for (int at = 0; at < fields[i].length(); at++) {
                final char c = fields[i].charAt(at);
                switch (c) {
                    case '\\' -> line.append("\\\\");
                    case '\t' -> line.append("\\t");
                    case '\n' -> line.append("\\n");
                    case '\r' -> line.append("\\r");
                    default -> line.append(c);
                }
            }
        }
        return line.toString();
    }

    public static List<String> split(String line) {
        final List<String> fields = new ArrayList<>();
        for (String field : line.split("\t", -1)) fields.add(field.equals("\\0") ? null : plain(field));
        return fields;
    }

    private static String plain(String field) {
        if (field.indexOf('\\') < 0) return field;
        final StringBuilder text = new StringBuilder(field.length());
        for (int at = 0; at < field.length(); at++) {
            final char c = field.charAt(at);
            if (c != '\\' || at + 1 == field.length()) {
                text.append(c);
                continue;
            }
            final char next = field.charAt(++at);
            text.append(switch (next) {
                case 't' -> '\t';
                case 'n' -> '\n';
                case 'r' -> '\r';
                default -> next;
            });
        }
        return text.toString();
    }
}
