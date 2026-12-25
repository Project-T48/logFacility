package com.projectt48.logFacility.projectfiles;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The same test is beside the same class in every project. It passes with globalModel, and without it. */
public class ProjectFilesTest {

    public record Sample(String name, int count, List<String> tags, Map<String, String> labels) implements Serializable {
    }

    private static final Sample SAMPLE = new Sample("été & <co>", 3, List.of("a", "b"), Map.of("k", "v"));

    private enum Dir implements ProjectFiles.Folder {
        data("data"), self("");

        private final String value;

        Dir(String value) {
            this.value = value;
        }

        @Override
        public String getValue() {
            return value;
        }
    }

    @TempDir
    Path root;

    @Test
    void theCommonRootIsTheSameForEveryProject() {
        assertEquals(Path.of("C:\\ProgramData", "project-t48"), ProjectFiles.commonRoot("Windows 11", "C:\\ProgramData"));
        assertEquals(Path.of("/var/lib", "project-t48"), ProjectFiles.commonRoot("Linux", null));
        assertEquals(Path.of("/var/lib", "project-t48"), ProjectFiles.commonRoot("Darwin", null));
        assertThrows(IllegalStateException.class, () -> ProjectFiles.commonRoot("Windows 11", " "));
    }

    @Test
    void anObjectComesBackTheSame() {
        final ProjectFiles files = ProjectFiles.at(root);
        assertNull(files.read(Dir.data, "sample", Sample.class));
        assertFalse(files.exists(Dir.data, "sample"));

        final Path file = files.write(Dir.data, "sample", SAMPLE);

        assertEquals(root.resolve("data").resolve("sample" + ProjectFiles.defaultFormat().extension()), file);
        assertEquals(SAMPLE, files.read(Dir.data, "sample", Sample.class));
        files.delete(Dir.data, "sample");
        assertFalse(files.exists(Dir.data, "sample"));
    }

    @Test
    void everyFormatOfGlobalModelIsReadBack() {
        assumeTrue(ProjectFiles.hasGlobalModel());
        final ProjectFiles files = ProjectFiles.at(root);
        for (ProjectFiles.Format format : ProjectFiles.Format.values()) {
            files.write(Dir.data, "sample", SAMPLE, format);
            assertEquals(SAMPLE, files.read(Dir.data, "sample", Sample.class), format.name());
            assertEquals(List.of("sample" + format.extension()), names(root.resolve("data")), "one object, one file");
        }
    }

    @Test
    void withoutGlobalModelOnlyJsonIsPossibleAndAnXmlIsNeverTakenForAbsent() throws IOException {
        assumeTrue(!ProjectFiles.hasGlobalModel());
        final ProjectFiles files = ProjectFiles.at(root);
        assertEquals(ProjectFiles.Format.JSON, ProjectFiles.defaultFormat());
        assertThrows(IllegalStateException.class, () -> files.write(Dir.data, "sample", SAMPLE, ProjectFiles.Format.XML));

        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("data/other.xml"), "<exportImport/>");
        assertThrows(IllegalStateException.class, () -> files.read(Dir.data, "other", Sample.class));
    }

    @Test
    void theJsonOfGsonIsReadThenReplaced() throws IOException {
        final Path folder = Files.createDirectories(root.resolve("data"));
        Files.writeString(folder.resolve("sample.json"),
                "{\"name\":\"été & <co>\",\"count\":3,\"tags\":[\"a\",\"b\"],\"labels\":{\"k\":\"v\"}}");
        final ProjectFiles files = ProjectFiles.at(root);

        assertEquals(SAMPLE, files.read(Dir.data, "sample", Sample.class));
        files.write(Dir.data, "sample", SAMPLE);

        assertEquals(List.of("sample" + ProjectFiles.defaultFormat().extension()), names(folder));
    }

    @Test
    void theJsonOfGlobalModelIsReadWithOrWithoutIt() throws IOException {
        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("data/sample.json"), "{\"type\":\"" + Sample.class.getName() + "\",\"dataModel\":"
                + "{\"name\":\"n\",\"count\":1,\"tags\":[],\"labels\":{}},\"minify\":false,\"sanitizationMode\":\"NONE\"}");
        assertEquals("n", ProjectFiles.at(root).read(Dir.data, "sample", Sample.class).name());
    }

    @Test
    void whatXmlDoesNotKeepGoesToJson() {
        final ProjectFiles files = ProjectFiles.at(root);
        final Sample odd = new Sample("a\u0001b\r\nc", 1, List.of(" "), Map.of());
        final Path file = files.write(Dir.data, "odd", odd);
        assertEquals("odd.json", file.getFileName().toString());
        assertEquals(odd, files.read(Dir.data, "odd", Sample.class));
    }

    @Test
    void whatNoFormatKeepsIsRefusedAndTheFormerFileStays() {
        assumeTrue(ProjectFiles.hasGlobalModel());
        final ProjectFiles files = ProjectFiles.at(root);
        files.write(Dir.data, "sample", SAMPLE);
        final Sample lossy = new Sample("n", 1, List.of("ok", "secret\u00a0value"), Map.of());

        final IllegalStateException refusal =
                assertThrows(IllegalStateException.class, () -> files.write(Dir.data, "sample", lossy));

        assertTrue(refusal.getMessage().contains("Sample.tags[1]"), refusal.getMessage());
        assertFalse(refusal.getMessage().contains("secret"), refusal.getMessage());
        for (ProjectFiles.Format format : ProjectFiles.Format.values()) {
            assertThrows(IllegalStateException.class, () -> files.write(Dir.data, "sample", lossy, format), format.name());
        }
        assertEquals(SAMPLE, files.read(Dir.data, "sample", Sample.class));
        assertEquals(List.of("sample.xml"), names(root.resolve("data")));
    }

    @Test
    void aDamagedFileIsRefusedAndLeftAsItIs() throws IOException {
        final ProjectFiles files = ProjectFiles.at(root);
        final Path file = files.write(Dir.data, "sample", SAMPLE);
        for (String damaged : new String[]{"", "   ", "{\"name\":", "<exportImport><type>"}) {
            Files.writeString(file, damaged);
            assertThrows(IllegalStateException.class, () -> files.read(Dir.data, "sample", Sample.class), damaged);
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test
    void aNameNeverLeavesItsFolder() {
        final ProjectFiles files = ProjectFiles.at(root);
        assertThrows(IllegalArgumentException.class, () -> files.path(Dir.data, "../x"));
        assertThrows(IllegalArgumentException.class, () -> files.write(Dir.data, "../../x", SAMPLE));
        assertThrows(IllegalArgumentException.class, () -> files.read(Dir.data, "../x", Sample.class));
        assertEquals(root.resolve("data"), files.path(Dir.data, null));
    }

    @Test
    void textBytesAndLines() {
        final Path file = root.resolve("made/for/it/notes.txt");
        assertNull(ProjectFiles.readText(file));
        assertEquals(List.of(), ProjectFiles.readLines(file));
        ProjectFiles.writeText(file, "é\n");
        ProjectFiles.appendLine(file, "second");
        assertEquals(List.of("é", "second"), ProjectFiles.readLines(file));
        assertEquals(List.of("notes.txt"), names(file.getParent()), "no temporary file is left");
    }

    @Test
    void theFolderAndTheFileAreTheOwnersAlone() throws IOException {
        final ProjectFiles files = ProjectFiles.at(root);
        final Path file = files.write(Dir.data, "sample", SAMPLE);
        assertOwnerOnly(file);
        assertOwnerOnly(file.getParent());

        final Path log = root.resolve("logs/audit.log");
        ProjectFiles.appendLine(log, "x");
        assertOwnerOnly(log);
        assertOwnerOnly(log.getParent());
    }

    @Test
    void aFolderThatIsNotOursKeepsItsPermissions() throws IOException {
        final Path foreign = Files.createDirectories(root.resolve("foreign"));
        final Object before = access(foreign);
        ProjectFiles.writeText(foreign.resolve("x.txt"), "x");
        ProjectFiles.at(foreign).write(Dir.self, "sample", SAMPLE);
        assertEquals(before, access(foreign));
        assertOwnerOnly(foreign.resolve("x.txt"));
    }

    @Test
    void writersAndReadersNeverSeeHalfAFile() throws Exception {
        final ProjectFiles files = ProjectFiles.at(root);
        for (int i = 0; i < 4; i++) files.write(Dir.data, "f" + i, SAMPLE);
        final int threads = 8;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<?>> all = Stream.iterate(0, i -> i + 1).limit(threads).<Future<?>>map(n -> pool.submit(() -> {
                start.await();
                for (int i = 0; i < 25; i++) {
                    final String name = "f" + (n + i) % 4;
                    if ((n + i) % 2 == 0) files.write(Dir.data, name, SAMPLE);
                    assertEquals(SAMPLE, files.read(Dir.data, name, Sample.class));
                }
                return null;
            })).toList();
            start.countDown();
            for (Future<?> one : all) one.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private static List<String> names(Path folder) {
        try (Stream<Path> entries = Files.list(folder)) {
            return entries.map(entry -> entry.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static Object access(Path path) throws IOException {
        final AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        return acl != null ? acl.getAcl() : Files.getPosixFilePermissions(path);
    }

    private static void assertOwnerOnly(Path path) throws IOException {
        final AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl != null) {
            assertEquals(1, acl.getAcl().size(), path.toString());
            assertEquals(Files.getOwner(path), acl.getAcl().get(0).principal());
        } else {
            assertTrue(PosixFilePermissions.toString(Files.getPosixFilePermissions(path)).endsWith("------"), path.toString());
        }
    }
}
