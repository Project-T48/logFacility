package com.projectt48.logFacility.projectfiles;

import com.projectt48.logFacility.projectfiles.ProjectFilesException.Reason;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The files of this project: the way in to the classes of this folder.
 *
 * <p><b>The same folder is in every Project-T48 project that writes to disk.</b> Only {@link ThisProject} and the
 * package differ. The reference is {@code P:/project/java/projectFiles}: a correction is made there, then everywhere.
 *
 * <ul>
 *   <li>Where: {@link ProjectRoot}.</li>
 *   <li>Who may reach them: {@link AccessRights}. A secret goes through {@link #secrets()}.</li>
 *   <li>One writer at a time, other programs included: {@link FileLocks}.</li>
 *   <li>Objects, in the format of globalModel if it is here: this class and {@link ObjectText}. One object is one file:
 *       one already there in another format is read, then replaced by the next write.</li>
 *   <li>Text, bytes and streams: {@link #file}. Logs: {@link #journal}. What only serves for a while:
 *       {@link TemporaryFiles}.</li>
 * </ul>
 *
 * <p>globalEncrypt-core also runs on Android: nothing here calls what its API 29 lacks, {@code Path.of} for one.
 *
 * <p>Any failure is a {@link ProjectFilesException}, and leaves the previous content in place. A file that is there and
 * cannot be read is refused, never taken for an absent one: that would make a new password for a database that exists.
 */
public final class ProjectFiles {

    private final Path root;
    private final boolean secret;

    private ProjectFiles(Path root, boolean secret) {
        this.root = root.toAbsolutePath().normalize();
        this.secret = secret;
    }

    /** The files under this project's own root. */
    public static ProjectFiles project() {
        return new ProjectFiles(ProjectRoot.path(), false);
    }

    /** The files under a root the caller names: an instance's folder, or one given by the host. */
    public static ProjectFiles at(Path root) {
        if (root == null || root.toString().isBlank()) {
            throw new IllegalArgumentException("No root given: an empty one would be the current directory.");
        }
        return new ProjectFiles(root, false);
    }

    /**
     * The same files, for passwords and keys: neither read nor written if others than the program's account may reach
     * them.
     */
    public ProjectFiles secrets() {
        return new ProjectFiles(root, true);
    }

    // ----- Where -----

    public Path root() {
        return root;
    }

    /** The folder itself. It is not created. */
    public Path folder(Folder folder) {
        return ProjectRoot.within(root, folder.getValue());
    }

    /**
     * A file of that folder, its extension included in the name.
     *
     * @param name the file, or {@code null} for the folder itself
     * @throws IllegalArgumentException if the name leads out of the folder: it may come from the network
     */
    public Path path(Folder folder, String name) {
        return ProjectRoot.within(folder(folder), name == null ? "" : name);
    }

    /** Same as {@link #path(Folder, String)}, as text. */
    public String getPath(Folder folder, String name) {
        return path(folder, name).toString();
    }

    /** The folder, created if needed, with the rights of {@link AccessRights}. */
    public Path createFolder(Folder folder) {
        final Path target = folder(folder);
        AccessRights.prepare(target, root, secret);
        return target;
    }

    /** A file that holds no object: text, bytes, or a stream. */
    public StoredFile file(Folder folder, String name) {
        return new StoredFile(path(folder, name), root, secret);
    }

    /** A log, one line per entry. */
    public Journal journal(Folder folder, String name) {
        return new Journal(file(folder, name), 0, 0);
    }

    // ----- Objects -----

    /** Whether this object was written, in any format. */
    public boolean exists(Folder folder, String name) {
        return current(folder, name) != null;
    }

    /**
     * Writes the object in the default format.
     *
     * <p>XML does not keep every character: an object that would not come back the same is written in globalModel's
     * JSON.
     *
     * @param name the file, without extension
     * @return the file written
     * @throws ProjectFilesException if it would not come back the same in JSON either; what was there is still there
     */
    public Path write(Folder folder, String name, Object model) {
        final Written written = Written.of(model);
        return writing(folder, name, () -> put(folder, name, written));
    }

    /** Writes the object in this format. Without globalModel, only JSON is possible. */
    public Path write(Folder folder, String name, Object model, FileFormat format) {
        final Written written = new Written(ObjectText.of(model, format), format);
        return writing(folder, name, () -> put(folder, name, written));
    }

    private record Written(String text, FileFormat format) {

        static Written of(Object model) {
            final FileFormat format = ObjectText.defaultFormat();
            try {
                return new Written(ObjectText.of(model, format), format);
            } catch (ProjectFilesException refused) {
                if (format == FileFormat.JSON) throw refused;
                try {
                    return new Written(ObjectText.of(model, FileFormat.JSON), FileFormat.JSON);
                } catch (ProjectFilesException both) {
                    both.addSuppressed(refused);
                    throw both;
                }
            }
        }
    }

    /**
     * Reads the object back, in whatever format it was written.
     *
     * @return the object, or {@code null} if it was never written: the only case
     */
    public <T> T read(Folder folder, String name, Class<T> type) {
        return FileLocks.reading(path(folder, objectName(name)), () -> now(folder, name, type));
    }

    /**
     * The object, made and written if it was never: the password of a database, the identifier of an installation. Two
     * programs that start together have the same one: the first makes it, the other reads it.
     */
    public <T> T readOrCreate(Folder folder, String name, Class<T> type, Supplier<T> first) {
        final T there = read(folder, name, type);
        if (there != null) return there;
        return writing(folder, name, () -> {
            final T since = now(folder, name, type);
            if (since != null) return since;
            final T made = first.get();
            put(folder, name, Written.of(made));
            return made;
        });
    }

    /**
     * Changes the object, alone on it from the reading to the writing: what another thread or program adds in between is
     * not lost.
     *
     * @param change receives {@code null} if it was never written; if it returns {@code null}, nothing is written
     * @return what is now in place
     */
    public <T> T update(Folder folder, String name, Class<T> type, UnaryOperator<T> change) {
        return writing(folder, name, () -> {
            final T before = now(folder, name, type);
            final T after = change.apply(before);
            if (after == null) return before;
            put(folder, name, Written.of(after));
            return after;
        });
    }

    /** Removes the object, in every format. */
    public void delete(Folder folder, String name) {
        if (!Files.isDirectory(folder(folder))) return;
        writing(folder, name, () -> {
            for (FileFormat format : FileFormat.values()) StoredFile.remove(path(folder, name + format.extension()));
            return null;
        });
    }

    // ----- For whoever holds the lock -----

    /** Alone on this object, whatever its format, in a folder that is there and protected. */
    private <T> T writing(Folder folder, String name, Supplier<T> work) {
        return file(folder, objectName(name)).alone(work);
    }

    /** The lock is on the name without the extension: any of them will do, but there must be one. */
    private static String objectName(String name) {
        return name + FileFormat.XML.extension();
    }

    private Path put(Folder folder, String name, Written written) {
        final Path file = path(folder, name + written.format().extension());
        final byte[] content = written.text().getBytes(StandardCharsets.UTF_8);
        WholeFile.replace(file, out -> out.write(content), secret);
        for (FileFormat other : FileFormat.values()) {
            if (other != written.format()) StoredFile.remove(path(folder, name + other.extension()));
        }
        return file;
    }

    private <T> T now(Folder folder, String name, Class<T> type) {
        Path file;
        String text;
        do {
            file = current(folder, name);
            // Twice: between two looks, another program may have gone from one format to another.
            if (file == null) file = current(folder, name);
            if (file == null) return null;
            text = StoredFile.textOf(new StoredFile(file, root, secret).now());
            // Gone since: another program has just written it in another format. It is not absent.
        } while (text == null);
        try {
            return ObjectText.read(text, FileFormat.of(file).orElseThrow(), type);
        } catch (ProjectFilesException e) {
            throw new ProjectFilesException(e.reason(), file + " is there and cannot be used: " + e.getMessage(), e);
        }
    }

    /** The object's file. A write cut short may leave two: the last one written is the current one. */
    private Path current(Folder folder, String name) {
        Path found = null;
        FileTime latest = null;
        for (FileFormat format : FileFormat.values()) {
            final Path file = path(folder, name + format.extension());
            if (!Files.isRegularFile(file)) continue;
            try {
                final FileTime written = Files.getLastModifiedTime(file);
                if (latest != null && written.compareTo(latest) <= 0) continue;
                found = file;
                latest = written;
            } catch (IOException e) {
                // Just replaced by another format: that one is looked at next, or was already.
                if (Files.isRegularFile(file)) throw new ProjectFilesException(Reason.DISK, "Cannot look at " + file, e);
            }
        }
        return found;
    }
}
