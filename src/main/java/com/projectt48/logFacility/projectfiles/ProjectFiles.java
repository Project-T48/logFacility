package com.projectt48.logFacility.projectfiles;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Where this project keeps its files, and how it writes them.
 *
 * <p><b>The same folder is in every Project-T48 project that writes to disk</b>: this class, {@link FilePermissions}
 * and the project's own {@code CommonDir}. Only the package and the block "This project" below differ. The reference
 * copy is {@code P:/project/java/projectFiles}: a correction is made there, then in all of them.
 *
 * <h2>Where</h2>
 * {@code %ProgramData%\project-t48\<project>} on Windows, {@code /var/lib/project-t48/<project>} elsewhere. The
 * variable {@code <PROJECT>_DATA_DIR} names another folder, taken as it is; a system property of the same name comes
 * before it, for a host or a test that cannot set its own environment.
 *
 * <h2>Format</h2>
 * With globalModel on the class path, objects are written in XML, or in any of its formats on request. Without it,
 * they are written in JSON by gson. One object is one file, whatever its format: a file already there in another
 * format is read, then replaced by the next write. A file that is there and cannot be read is refused, never taken
 * for an absent one: that would regenerate the password of a database that still exists.
 *
 * <h2>Permissions</h2>
 * Those of T10: the folder and the file belong to the account that writes them, and to it alone.
 *
 * <h2>Failures</h2>
 * A disk failure is an {@link UncheckedIOException}, a content that cannot be used an {@link IllegalStateException}.
 * In both cases the previous content is still in place.
 */
public final class ProjectFiles {

    // ----- This project: the only lines that differ from one project to the next -----

    private static final String PROJECT = "logFacility";
    private static final String VARIABLE = "LOGFACILITY_DATA_DIR";

    /** Where the class says what it could not do, without stopping for it. */
    static void warn(String message) {
        System.err.println("[" + PROJECT + "] " + message);
    }

    // ----- Common to every project -----

    private static final String COMMON_ROOT = "project-t48";

    /** A folder of the project, under its root: implemented by the project's enumeration of folders. */
    public interface Folder {
        String getValue();
    }

    public enum Format {
        XML(".xml"), JSON(".json"), YAML(".yaml"), PROPERTIES(".properties");

        private final String extension;

        Format(String extension) {
            this.extension = extension;
        }

        public String extension() {
            return extension;
        }
    }

    /**
     * In a fixed number: a map of one lock per file would only ever grow. Apart, because writing an object takes its
     * lock then that of its file: always in that order, and never two of the same kind.
     */
    private static final ReentrantReadWriteLock[] OBJECTS = locks();
    private static final ReentrantReadWriteLock[] FILES = locks();

    private static ReentrantReadWriteLock[] locks() {
        final ReentrantReadWriteLock[] locks = new ReentrantReadWriteLock[256];
        for (int i = 0; i < locks.length; i++) locks[i] = new ReentrantReadWriteLock(true);
        return locks;
    }

    private final Path root;

    private ProjectFiles(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** The files under this project's own root. */
    public static ProjectFiles project() {
        return new ProjectFiles(appRoot());
    }

    /** The files under a root the caller names: an instance's folder, or one given by the host. */
    public static ProjectFiles at(Path root) {
        if (root == null || root.toString().trim().isEmpty()) {
            throw new IllegalArgumentException("No root given: an empty one would be the current directory.");
        }
        return new ProjectFiles(root);
    }

    // ----- Where -----

    /** The folder common to every project of this machine. */
    public static Path commonRoot() {
        return commonRoot(System.getProperty("os.name", ""), System.getenv("ProgramData"));
    }

    static Path commonRoot(String system, String programData) {
        if (!system.toLowerCase(Locale.ROOT).startsWith("windows")) return Paths.get("/var/lib", COMMON_ROOT);
        if (programData == null || programData.trim().isEmpty()) {
            // Without this, the path would begin with "null", in the current directory.
            throw new IllegalStateException("The variable ProgramData is missing: set " + VARIABLE
                    + " to name the data folder of " + PROJECT + ".");
        }
        return Paths.get(programData, COMMON_ROOT);
    }

    /** This project's root. */
    public static Path appRoot() {
        final String given = given();
        return given != null ? Paths.get(given) : commonRoot().resolve(PROJECT);
    }

    /** Whether the variable, or the property, names the root. */
    public static boolean isRootGiven() {
        return given() != null;
    }

    private static String given() {
        final String property = System.getProperty(VARIABLE);
        if (property != null && !property.trim().isEmpty()) return property.trim();
        final String variable = System.getenv(VARIABLE);
        return variable != null && !variable.trim().isEmpty() ? variable.trim() : null;
    }

    public Path root() {
        return root;
    }

    /** The folder itself. It is not created. */
    public Path folder(Folder folder) {
        return within(root, folder.getValue());
    }

    /**
     * A file of that folder, its extension included in the name.
     *
     * @param name the file, or {@code null} for the folder itself
     * @throws IllegalArgumentException if the name leads out of the folder: it may come from the network
     */
    public Path path(Folder folder, String name) {
        return within(folder(folder), name == null ? "" : name);
    }

    /** Same as {@link #path(Folder, String)}, as text. */
    public String getPath(Folder folder, String name) {
        return path(folder, name).toString();
    }

    private static Path within(Path base, String name) {
        // Paths.get joins the segments: unlike resolve, an absolute name does not replace the base.
        final Path resolved = Paths.get(base.toString(), name).toAbsolutePath().normalize();
        if (!resolved.startsWith(base)) {
            throw new IllegalArgumentException("Path outside " + base + " refused.");
        }
        return resolved;
    }

    // ----- Objects -----

    /** Whether globalModel is here, with what it needs to work. */
    public static boolean hasGlobalModel() {
        return Presence.GLOBAL_MODEL;
    }

    /** The format objects are written in when none is asked for. */
    public static Format defaultFormat() {
        return hasGlobalModel() ? Format.XML : Format.JSON;
    }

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
     * @throws IllegalStateException if it would not come back the same in JSON either; what was there is still there
     */
    public Path write(Folder folder, String name, Object model) {
        final Format format = defaultFormat();
        String text;
        Format used = format;
        try {
            text = toText(model, format);
        } catch (IllegalStateException refused) {
            if (format == Format.JSON) throw refused;
            used = Format.JSON;
            try {
                text = toText(model, used);
            } catch (IllegalStateException both) {
                both.addSuppressed(refused);
                throw both;
            }
        }
        return put(folder, name, used, text);
    }

    /** Writes the object in this format. Without globalModel, only JSON is possible. */
    public Path write(Folder folder, String name, Object model, Format format) {
        return put(folder, name, format, toText(model, format));
    }

    private Path put(Folder folder, String name, Format format, String text) {
        final Path file = path(folder, name + format.extension());
        final Lock lock = lockOf(folder, name).writeLock();
        lock.lock();
        try {
            replace(file, text.getBytes(StandardCharsets.UTF_8), root);
            for (Format other : Format.values()) {
                if (other != format) Files.deleteIfExists(path(folder, name + other.extension()));
            }
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot replace the former file of " + file, e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads the object back, in whatever format it was written.
     *
     * @return the object, or {@code null} if it was never written: the only case
     */
    public <T> T read(Folder folder, String name, Class<T> type) {
        final Lock lock = lockOf(folder, name).readLock();
        lock.lock();
        try {
            final Path file = current(folder, name);
            if (file == null) return null;
            try {
                return fromText(readText(file), formatOf(file), type);
            } catch (IllegalStateException e) {
                throw new IllegalStateException(file + " is there and cannot be used: " + e.getMessage(), e);
            }
        } finally {
            lock.unlock();
        }
    }

    /** Removes the object, in every format. */
    public void delete(Folder folder, String name) {
        final Lock lock = lockOf(folder, name).writeLock();
        lock.lock();
        try {
            for (Format format : Format.values()) Files.deleteIfExists(path(folder, name + format.extension()));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot remove " + path(folder, name), e);
        } finally {
            lock.unlock();
        }
    }

    /** The object's file. A write cut short may leave two: the last one written is the current one. */
    private Path current(Folder folder, String name) {
        Path found = null;
        try {
            for (Format format : Format.values()) {
                final Path file = path(folder, name + format.extension());
                if (Files.isRegularFile(file) && (found == null
                        || Files.getLastModifiedTime(file).compareTo(Files.getLastModifiedTime(found)) > 0)) {
                    found = file;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot look for " + path(folder, name), e);
        }
        return found;
    }

    private static Format formatOf(Path file) {
        for (Format format : Format.values()) {
            if (file.getFileName().toString().endsWith(format.extension())) return format;
        }
        throw new IllegalArgumentException("Unknown format: " + file);
    }

    /**
     * The text of this object, once sure that it reads back the same.
     *
     * @throws IllegalStateException if it does not, or if this format needs globalModel and it is absent
     */
    public static String toText(Object model, Format format) {
        if (model == null) throw new IllegalArgumentException("Nothing to write.");
        requireAvailable(format);
        return hasGlobalModel() ? WithGlobalModel.toText(model, format) : WithGson.toText(model);
    }

    /**
     * The object this text holds.
     *
     * @throws IllegalStateException if it is empty, damaged, or not that of this type
     */
    public static <T> T fromText(String text, Format format, Class<T> type) {
        if (text == null || text.trim().isEmpty()) throw new IllegalStateException("it is empty");
        requireAvailable(format);
        final T model = hasGlobalModel()
                ? WithGlobalModel.fromText(text, format, type) : WithGson.fromText(text, type);
        if (model == null) throw new IllegalStateException("its content is not that of " + type.getSimpleName());
        return model;
    }

    private static void requireAvailable(Format format) {
        if (format != Format.JSON && !hasGlobalModel()) {
            throw new IllegalStateException("the format " + format + " needs globalModel, with gson, snakeyaml and"
                    + " slf4j, on the class path");
        }
    }

    // ----- Files -----

    /**
     * Replaces the file whole, or not at all: the content goes to a neighbouring temporary file, protected before it
     * is written and on the disk before it takes the place of the previous one.
     */
    public static void writeBytes(Path file, byte[] content) {
        replace(file, content, null);
    }

    private static void replace(Path file, byte[] content, Path root) {
        final Path target = file.toAbsolutePath().normalize();
        final Lock lock = lockOf(FILES, target).writeLock();
        lock.lock();
        Path temp = null;
        try {
            protectedFolder(target.getParent(), root);
            temp = Files.createTempFile(target.getParent(), ".w-", ".tmp");
            FilePermissions.restrictToOwner(temp);
            Files.write(temp, content);
            try (FileChannel written = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                written.force(true);
            }
            moveOver(temp, target);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + target, e);
        } finally {
            removeQuietly(temp);
            lock.unlock();
        }
    }

    /** Same as {@link #writeBytes(Path, byte[])}, in UTF-8. */
    public static void writeText(Path file, String content) {
        writeBytes(file, content.getBytes(StandardCharsets.UTF_8));
    }

    /** @return the content, or {@code null} if there is no such file */
    public static byte[] readBytes(Path file) {
        final Path source = file.toAbsolutePath().normalize();
        final Lock lock = lockOf(FILES, source).readLock();
        lock.lock();
        try {
            return Files.readAllBytes(source);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + source, e);
        } finally {
            lock.unlock();
        }
    }

    /** @return the content, or {@code null} if there is no such file */
    public static String readText(Path file) {
        final byte[] content = readBytes(file);
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /** Adds one line at the end of the file, created if needed. */
    public static void appendLine(Path file, String line) {
        final Path target = file.toAbsolutePath().normalize();
        final Lock lock = lockOf(FILES, target).writeLock();
        lock.lock();
        try {
            protectedFolder(target.getParent(), null);
            if (!Files.exists(target)) {
                Files.createFile(target);
                FilePermissions.restrictToOwner(target);
            }
            Files.write(target, (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot add to " + target, e);
        } finally {
            lock.unlock();
        }
    }

    /** @return the lines, none if there is no such file */
    public static List<String> readLines(Path file) {
        final String content = readText(file);
        if (content == null || content.isEmpty()) return Collections.emptyList();
        final List<String> lines = new ArrayList<>();
        Collections.addAll(lines, content.split("\r?\n", -1));
        if (lines.get(lines.size() - 1).isEmpty()) lines.remove(lines.size() - 1);
        return lines;
    }

    /** Creates the folder and those above it, and leaves access to it to the owner alone. */
    public static Path createFolder(Path folder) {
        final Path target = folder.toAbsolutePath().normalize();
        try {
            protectedFolder(target, null);
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create " + target, e);
        }
    }

    /**
     * Protected at each write, as T10 does: a folder copied by hand is then protected too. The folders above are
     * not, other projects or instances share them.
     *
     * <p>A folder this class did not create, and which is not under the project's root, keeps its permissions: it is
     * someone else's, {@code /var/log} for instance.
     */
    private static void protectedFolder(Path folder, Path root) throws IOException {
        final boolean created = !Files.isDirectory(folder);
        Files.createDirectories(folder);
        if (created || (root != null && isUnder(folder, root)) || isOurs(folder)) {
            FilePermissions.restrictToOwner(folder);
        }
    }

    private static boolean isOurs(Path folder) {
        return isUnder(folder, isRootGiven() ? appRoot() : commonRoot());
    }

    private static boolean isUnder(Path folder, Path root) {
        final Path above = root.toAbsolutePath().normalize();
        return folder.startsWith(above) && !folder.equals(above);
    }

    private static void moveOver(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void removeQuietly(Path temp) {
        if (temp == null) return;
        try {
            Files.deleteIfExists(temp);
        } catch (IOException ignored) {
            // The failure that led here is the one to report.
        }
    }

    /** One lock for the object, whatever its format. */
    private ReentrantReadWriteLock lockOf(Folder folder, String name) {
        return lockOf(OBJECTS, path(folder, name));
    }

    private static ReentrantReadWriteLock lockOf(ReentrantReadWriteLock[] locks, Path path) {
        return locks[Math.floorMod(path.toString().hashCode(), locks.length)];
    }

    // ----- Formats. Each class below is loaded only if its library is here. -----

    private static final class Presence {

        static final boolean GLOBAL_MODEL = has("com.projectt48.globalModel.api.GlobalModel")
                && has("com.google.gson.Gson") && has("org.yaml.snakeyaml.Yaml") && has("org.slf4j.LoggerFactory");

        private static boolean has(String name) {
            try {
                Class.forName(name, false, ProjectFiles.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException | LinkageError absent) {
                return false;
            }
        }
    }

    private static final class WithGlobalModel {

        static String toText(Object model, Format format) {
            final String text = export(model, format);
            final Object back;
            try {
                back = fromText(text, format, model.getClass());
            } catch (IllegalStateException e) {
                throw new IllegalStateException("it would not read back in " + format + ": " + e.getMessage(), e);
            }
            final String lost = lost(model, back);
            if (lost != null) {
                throw new IllegalStateException(lost + " does not survive " + format + ": globalModel replaces or removes"
                        + " some characters, the non-breaking space for one");
            }
            return text;
        }

        /** The first place where they differ, or {@code null}. The place only: the value may be a secret. */
        private static String lost(Object model, Object back) {
            if (model.equals(back)) return null;
            final com.google.gson.JsonElement before;
            final com.google.gson.JsonElement after;
            try {
                // Not through globalModel, which would clean both sides and see no difference.
                before = WithGson.GSON.toJsonTree(model);
                after = WithGson.GSON.toJsonTree(back);
            } catch (RuntimeException unknownToGson) {
                return tree(model).equals(tree(back)) ? null : model.getClass().getSimpleName();
            }
            return before.equals(after) ? null : model.getClass().getSimpleName() + place(before, after);
        }

        private static String place(com.google.gson.JsonElement before, com.google.gson.JsonElement after) {
            if (before.isJsonObject() && after.isJsonObject()) {
                for (Map.Entry<String, com.google.gson.JsonElement> field : before.getAsJsonObject().entrySet()) {
                    final com.google.gson.JsonElement other = after.getAsJsonObject().get(field.getKey());
                    if (!field.getValue().equals(other)) {
                        return "." + field.getKey() + (other == null ? "" : place(field.getValue(), other));
                    }
                }
            } else if (before.isJsonArray() && after.isJsonArray()
                    && before.getAsJsonArray().size() == after.getAsJsonArray().size()) {
                for (int i = 0; i < before.getAsJsonArray().size(); i++) {
                    final com.google.gson.JsonElement one = before.getAsJsonArray().get(i);
                    final com.google.gson.JsonElement other = after.getAsJsonArray().get(i);
                    if (!one.equals(other)) return "[" + i + "]" + place(one, other);
                }
            }
            return "";
        }

        private static String export(Object model, Format format) {
            final List<String> issues = new ArrayList<>();
            final String text;
            try {
                text = com.projectt48.globalModel.api.GlobalModel.exportModel(
                        com.projectt48.globalModel.models.ParameterExport.builder(model)
                                .format(com.projectt48.globalModel.enums.ExportFormat.valueOf(format.name()))
                                .includeXmlDeclaration(format == Format.XML)
                                .diagnostic(issue -> issues.add(issue.kind().name()))
                                .build());
            } catch (RuntimeException e) {
                throw new IllegalStateException("it cannot be written in " + format + " ("
                        + e.getClass().getSimpleName() + ")", e);
            }
            if (!issues.isEmpty() || text == null) {
                throw new IllegalStateException("it cannot be written in " + format + " " + issues);
            }
            return text;
        }

        /** Compared as trees: the order of the keys says nothing. */
        private static Map<String, Object> tree(Object model) {
            return com.projectt48.globalModel.api.GlobalModel.importMap(
                    com.projectt48.globalModel.models.ParameterImport.builder(export(model, Format.JSON), String.class)
                            .valueType(Object.class)
                            .readAs(com.projectt48.globalModel.enums.ExportFormat.JSON)
                            .build());
        }

        static <T> T fromText(String text, Format format, Class<T> type) {
            // No file of ours declares a document type, and without one there is no entity to expand.
            if (format == Format.XML && text.contains("<!DOCTYPE")) {
                throw new IllegalStateException("it declares a document type");
            }
            // The kind and the place only: a message may quote the value, hence a secret.
            final List<String> issues = new ArrayList<>();
            final EnumSet<com.projectt48.globalModel.enums.ImportRequirement> requirements =
                    EnumSet.of(com.projectt48.globalModel.enums.ImportRequirement.CONVERSION);
            // Only JSON may come from gson, which adds no envelope.
            if (format != Format.JSON) requirements.add(com.projectt48.globalModel.enums.ImportRequirement.ENVELOPE);
            final T model;
            try {
                model = com.projectt48.globalModel.api.GlobalModel.importData(
                        com.projectt48.globalModel.models.ParameterImport.builder(text, type)
                                .readAs(com.projectt48.globalModel.enums.ExportFormat.valueOf(format.name()))
                                .requirements(requirements)
                                .diagnostic(issue -> {
                                    if (issue.fatal() || issue.kind() == com.projectt48.globalModel.enums
                                            .ImportIssueKind.VALUE_NOT_CONVERTIBLE) {
                                        issues.add(issue.kind() + " (" + issue.target() + ")");
                                    }
                                })
                                .build());
            } catch (RuntimeException e) {
                throw new IllegalStateException("it cannot be read (" + e.getClass().getSimpleName() + ")", e);
            }
            if (!issues.isEmpty()) throw new IllegalStateException(String.join(", ", issues));
            return model;
        }
    }

    private static final class WithGson {

        private static final com.google.gson.Gson GSON = new com.google.gson.Gson();

        static String toText(Object model) {
            try {
                return GSON.toJson(model);
            } catch (RuntimeException e) {
                throw new IllegalStateException("it cannot be written in JSON (" + e.getClass().getSimpleName() + ")", e);
            }
        }

        static <T> T fromText(String text, Class<T> type) {
            try {
                final com.google.gson.JsonElement document = com.google.gson.JsonParser.parseString(text);
                return GSON.fromJson(withoutEnvelope(document), type);
            } catch (RuntimeException e) {
                // Without the message: it may quote the value.
                throw new IllegalStateException("it cannot be read (" + e.getClass().getSimpleName() + ")", e);
            }
        }

        /** globalModel puts the object in an envelope: a JSON it wrote stays readable once it is gone. */
        private static com.google.gson.JsonElement withoutEnvelope(com.google.gson.JsonElement document) {
            if (!document.isJsonObject()) return document;
            com.google.gson.JsonObject envelope = document.getAsJsonObject();
            if (envelope.size() == 1 && envelope.has("exportImport") && envelope.get("exportImport").isJsonObject()) {
                envelope = envelope.getAsJsonObject("exportImport");
            }
            return envelope.size() == 4 && envelope.has("type") && envelope.has("dataModel")
                    && envelope.has("minify") && envelope.has("sanitizationMode")
                    ? envelope.get("dataModel") : document;
        }
    }
}
