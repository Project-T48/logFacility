package com.projectt48.logFacility.projectfiles;

import com.projectt48.logFacility.projectfiles.ProjectFilesException.Reason;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * One file: text, bytes, or a stream. {@link ProjectFiles#file} gives it; {@link #at} is for a path that comes from
 * elsewhere, chosen by the operator or by a test.
 *
 * <p>Every write replaces the file whole, one writer at a time, and leaves the previous content if it fails.
 */
public final class StoredFile {

    /** What to write, for a content too large to be held in memory. */
    @FunctionalInterface
    public interface Content {
        void to(OutputStream out) throws IOException;
    }

    private final Path path;
    private final Path root;
    private final boolean secret;

    StoredFile(Path path, Path root, boolean secret) {
        this.path = path.toAbsolutePath().normalize();
        this.root = root;
        this.secret = secret;
    }

    public static StoredFile at(Path path) {
        return new StoredFile(path, null, false);
    }

    /**
     * A secret whose path comes from elsewhere: refused if others than the program's account may reach it, and made once
     * even by two programs that start together.
     */
    public static StoredFile secretAt(Path path) {
        final Path file = path.toAbsolutePath().normalize();
        return new StoredFile(file, file.getParent(), true);
    }

    /** The same file, refused if others than the program's account may reach it. */
    public StoredFile secret() {
        return new StoredFile(path, root, true);
    }

    public Path path() {
        return path;
    }

    public boolean exists() {
        return Files.isRegularFile(path);
    }

    /** @return the content, or {@code null} if there is no such file */
    public byte[] bytes() {
        return FileLocks.reading(path, this::now);
    }

    /** The content, for whoever holds the lock already. */
    byte[] now() {
        if (secret && Files.exists(path)) AccessRights.requirePrivate(path);
        return WholeFile.read(path);
    }

    /** @return the content, or {@code null} if there is no such file */
    public String text() {
        return textOf(bytes());
    }

    static String textOf(byte[] content) {
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /** @return the lines, none if there is no such file */
    public List<String> lines() {
        return linesOf(text());
    }

    static List<String> linesOf(String content) {
        if (content == null || content.isEmpty()) return List.of();
        final List<String> lines = new ArrayList<>(List.of(content.split("\r?\n", -1)));
        if (lines.get(lines.size() - 1).isEmpty()) lines.remove(lines.size() - 1);
        return lines;
    }

    public void write(byte[] content) {
        write(out -> out.write(content));
    }

    public void write(String content) {
        write(content.getBytes(StandardCharsets.UTF_8));
    }

    public void write(Content content) {
        alone(() -> {
            WholeFile.replace(path, content, secret);
            return null;
        });
    }

    /**
     * The text of the file, made and written if it is not there. Two programs that start together have the same one:
     * the first makes it, the other reads it.
     */
    public String textOrCreate(Supplier<String> first) {
        final String there = text();
        if (there != null) return there;
        return alone(() -> {
            final String since = textOf(now());
            if (since != null) return since;
            final String made = first.get();
            WholeFile.replace(path, out -> out.write(made.getBytes(StandardCharsets.UTF_8)), secret);
            return made;
        });
    }

    /** @return whether there was one */
    public boolean delete() {
        if (!Files.isDirectory(path.getParent())) return false;
        return FileLocks.writing(path, ours(), () -> remove(path));
    }

    static boolean remove(Path file) {
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new ProjectFilesException(Reason.DISK, "Cannot remove " + file, e);
        }
    }

    /**
     * Does this alone on the file, other programs included: to read it, decide, then write it. It is read and written
     * inside as usual, and so may others be. The folder is created if needed.
     */
    public <T> T alone(Supplier<T> work) {
        AccessRights.prepare(path.getParent(), root, secret);
        return FileLocks.writing(path, ours(), work);
    }

    private boolean ours() {
        final Path folder = path.getParent();
        return root != null ? folder.startsWith(root) : ProjectRoot.holds(folder)
                || folder.equals(ProjectRoot.path().toAbsolutePath().normalize());
    }

    @Override
    public String toString() {
        return path.toString();
    }
}
