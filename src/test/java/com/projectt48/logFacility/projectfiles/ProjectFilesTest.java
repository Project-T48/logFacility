package com.projectt48.logFacility.projectfiles;

import com.projectt48.logFacility.projectfiles.ProjectFilesException.Reason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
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

/** The same test is beside the same classes in every project. It passes with globalModel, and without it. */
public class ProjectFilesTest {

    public record Sample(String name, int count, List<String> tags, Map<String, String> labels) implements Serializable {
    }

    private static final Sample SAMPLE = new Sample("été & <co>", 3, List.of("a", "b"), Map.of("k", "v"));
    private static final Folder DATA = Folder.of("data");

    private Path root;
    private ProjectFiles files;

    @BeforeEach
    void open() throws IOException {
        root = Files.createTempDirectory("projectfiles-").toRealPath();
        files = ProjectFiles.at(root);
    }

    @AfterEach
    void close() throws IOException {
        try (Stream<Path> all = Files.walk(root)) {
            for (Path path : all.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    // ----- Where -----

    @Test
    void theCommonRootIsTheSameForEveryProject() {
        assertEquals(Path.of("C:\\ProgramData", "project-t48"), ProjectRoot.common("Windows 11", "C:\\ProgramData"));
        assertEquals(Path.of("/var/lib", "project-t48"), ProjectRoot.common("Linux", null));
        assertEquals(Path.of("/var/lib", "project-t48"), ProjectRoot.common("Darwin", null));
        assertThrows(IllegalStateException.class, () -> ProjectRoot.common("Windows 11", " "));
    }

    @Test
    void aNameNeverLeavesItsFolder() {
        assertThrows(IllegalArgumentException.class, () -> files.path(DATA, "../x"));
        assertThrows(IllegalArgumentException.class, () -> files.write(DATA, "../../x", SAMPLE));
        assertThrows(IllegalArgumentException.class, () -> files.read(DATA, "../x", Sample.class));
        assertThrows(IllegalArgumentException.class, () -> files.file(DATA, "../x"));
        assertEquals(root.resolve("data"), files.path(DATA, null));
        assertEquals(root.resolve("data/sub"), files.folder(DATA.sub("sub")));
        assertEquals(root, files.folder(Folder.ROOT));
    }

    // ----- Objects -----

    @Test
    void anObjectComesBackTheSame() {
        assertNull(files.read(DATA, "sample", Sample.class));
        assertFalse(files.exists(DATA, "sample"));

        final Path file = files.write(DATA, "sample", SAMPLE);

        assertEquals(root.resolve("data").resolve("sample" + ObjectText.defaultFormat().extension()), file);
        assertEquals(SAMPLE, files.read(DATA, "sample", Sample.class));
        files.delete(DATA, "sample");
        assertFalse(files.exists(DATA, "sample"));
    }

    @Test
    void everyFormatOfGlobalModelIsReadBack() throws IOException {
        assumeTrue(ObjectText.hasGlobalModel());
        for (FileFormat format : FileFormat.values()) {
            files.write(DATA, "sample", SAMPLE, format);
            assertEquals(SAMPLE, files.read(DATA, "sample", Sample.class));
            // one object, one file
            assertEquals(List.of("sample" + format.extension()), names(root.resolve("data")));
        }
    }

    @Test
    void withoutGlobalModelOnlyJsonIsPossibleAndAnXmlIsNeverTakenForAbsent() throws IOException {
        assumeTrue(!ObjectText.hasGlobalModel());
        assertEquals(FileFormat.JSON, ObjectText.defaultFormat());
        assertThrows(ProjectFilesException.class, () -> files.write(DATA, "sample", SAMPLE, FileFormat.XML));

        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("data/other.xml"), "<exportImport/>");
        assertThrows(ProjectFilesException.class, () -> files.read(DATA, "other", Sample.class));
    }

    @Test
    void theJsonOfGsonIsReadThenReplaced() throws IOException {
        final Path folder = Files.createDirectories(root.resolve("data"));
        Files.writeString(folder.resolve("sample.json"),
                "{\"name\":\"été & <co>\",\"count\":3,\"tags\":[\"a\",\"b\"],\"labels\":{\"k\":\"v\"}}");

        assertEquals(SAMPLE, files.read(DATA, "sample", Sample.class));
        files.write(DATA, "sample", SAMPLE);

        assertEquals(List.of("sample" + ObjectText.defaultFormat().extension()), names(folder));
    }

    @Test
    void theJsonOfGlobalModelIsReadWithOrWithoutIt() throws IOException {
        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("data/sample.json"), "{\"type\":\"" + Sample.class.getName() + "\",\"dataModel\":"
                + "{\"name\":\"n\",\"count\":1,\"tags\":[],\"labels\":{}},\"minify\":false,\"sanitizationMode\":\"NONE\"}");
        assertEquals("n", files.read(DATA, "sample", Sample.class).name());
    }

    @Test
    void whatXmlDoesNotKeepGoesToJson() {
        final Sample odd = new Sample("a\u0001b\r\nc", 1, List.of(" "), Map.of());
        final Path file = files.write(DATA, "odd", odd);
        assertEquals("odd.json", file.getFileName().toString());
        assertEquals(odd, files.read(DATA, "odd", Sample.class));
    }

    @Test
    void whatNoFormatKeepsIsRefusedAndTheFormerFileStays() throws IOException {
        assumeTrue(ObjectText.hasGlobalModel());
        files.write(DATA, "sample", SAMPLE);
        final Sample lossy = new Sample("n", 1, List.of("ok", "secret\u00a0value"), Map.of());

        final ProjectFilesException refusal =
                assertThrows(ProjectFilesException.class, () -> files.write(DATA, "sample", lossy));

        assertEquals(Reason.CONTENT, refusal.reason());
        assertTrue(refusal.getMessage().contains("Sample.tags[1]"));
        assertFalse(refusal.getMessage().contains("secret"));
        for (FileFormat format : FileFormat.values()) {
            assertThrows(ProjectFilesException.class, () -> files.write(DATA, "sample", lossy, format));
        }
        assertEquals(SAMPLE, files.read(DATA, "sample", Sample.class));
        assertEquals(List.of("sample.xml"), names(root.resolve("data")));
    }

    @Test
    void aDamagedFileIsRefusedAndLeftAsItIs() throws IOException {
        final Path file = files.write(DATA, "sample", SAMPLE);
        for (String damaged : List.of("", "   ", "{\"name\":", "<exportImport><type>")) {
            Files.writeString(file, damaged);
            assertThrows(ProjectFilesException.class, () -> files.read(DATA, "sample", Sample.class));
            assertThrows(ProjectFilesException.class, () -> files.readOrCreate(DATA, "sample", Sample.class, () -> SAMPLE));
            assertThrows(ProjectFilesException.class, () -> files.update(DATA, "sample", Sample.class, old -> SAMPLE));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test
    void anUpdateThatGivesNothingWritesNothing() throws IOException {
        assertNull(files.update(DATA, "sample", Sample.class, old -> null));
        assertEquals(List.of(), names(root.resolve("data")));
        files.write(DATA, "sample", SAMPLE);
        assertEquals(SAMPLE, files.update(DATA, "sample", Sample.class, old -> null));
    }

    // ----- Text, bytes, streams -----

    @Test
    void textBytesAndLines() throws IOException {
        final StoredFile file = files.file(Folder.of("made/for/it"), "notes.txt");
        assertNull(file.text());
        assertNull(file.bytes());
        assertEquals(List.of(), file.lines());
        assertFalse(file.delete());
        file.write("é\nsecond\r\n");
        assertEquals(List.of("é", "second"), file.lines());
        assertEquals("é\nsecond\r\n", file.textOrCreate(() -> "other"));
        // no temporary file is left
        assertEquals(List.of("notes.txt"), names(file.path().getParent()));
        assertTrue(file.delete());
        assertEquals("other", file.textOrCreate(() -> "other"));
        assertEquals("other", file.text());
    }

    @Test
    void aStreamCutShortLeavesTheFormerContent() throws IOException {
        final StoredFile file = files.file(DATA, "large.bin");
        file.write("before");
        final ProjectFilesException failure = assertThrows(ProjectFilesException.class, () -> file.write(out -> {
            out.write(new byte[100_000]);
            throw new IOException("cut");
        }));
        assertEquals(Reason.DISK, failure.reason());
        assertEquals("before", file.text());
        assertEquals(List.of("large.bin"), names(root.resolve("data")));
    }

    // ----- Logs -----

    @Test
    void aLogKeepsItsLinesAndTurnsWhenFull() throws IOException {
        final Journal log = files.journal(DATA, "audit.log").limitedTo(100, 2);
        assertEquals(List.of(), log.lines());
        for (int i = 10; i < 60; i++) log.append("entry number " + i);

        final List<String> kept = log.lines();
        assertEquals("entry number 59", kept.get(kept.size() - 1));
        for (int i = 1; i < kept.size(); i++) {
            assertEquals(1, Integer.parseInt(kept.get(i).substring(13)) - Integer.parseInt(kept.get(i - 1).substring(13)));
        }
        assertEquals(List.of("audit.log", "audit.log.1", "audit.log.2"), names(root.resolve("data")));
        for (String name : names(root.resolve("data"))) assertTrue(Files.size(root.resolve("data").resolve(name)) <= 100);
    }

    @Test
    void aLineCutShortDoesNotTakeTheNextOneWithIt() throws IOException {
        final Journal log = files.journal(DATA, "audit.log");
        log.append("first");
        Files.writeString(log.path(), Files.readString(log.path()) + "cut sho");
        log.append("second");
        assertEquals(List.of("first", "cut sho", "second"), log.lines());
        assertThrows(IllegalArgumentException.class, () -> log.append("two\nlines"));
    }

    @Test
    void fieldsComeBackWhateverTheyHold() {
        final List<String> odd = new ArrayList<>(List.of("a\tb", "c\r\nd", "\\t \\ \\0", "", "é\u00a0«"));
        odd.add(null);
        final String line = Journal.join(odd.toArray(String[]::new));
        assertFalse(line.contains("\n"));
        assertEquals(odd, Journal.split(line));
    }

    // ----- Who may reach them -----

    @Test
    void theFolderAndAllItHoldsAreProtected() throws IOException {
        final Path file = files.write(DATA, "sample", SAMPLE);
        files.journal(DATA, "audit.log").append("x");
        // What another library creates there: a database.
        final Path database = Files.writeString(file.resolveSibling("base.mv.db"), "x");
        final Path below = Files.createDirectory(file.resolveSibling("below"));

        assertProtected(file.getParent());
        assertProtected(file);
        assertProtected(root.resolve("data/audit.log"));
        if (windows()) {
            assertProtected(database);
            assertProtected(below);
            assertEquals(everyone(file), everyone(database));
        }
    }

    @Test
    void theFolderOfAnotherKeepsItsRights() throws IOException {
        final Path foreign = Files.createDirectories(root.resolve("foreign"));
        final Object before = access(foreign);
        StoredFile.at(foreign.resolve("x.txt")).write("x");
        ProjectFiles.at(foreign).write(Folder.ROOT, "sample", SAMPLE);
        assertEquals(before, access(foreign));
        assertProtected(foreign.resolve("x.txt"));
    }

    @Test
    void theFolderFoundOpenIsClosedAtTheFirstWrite() throws IOException {
        final Path folder = Files.createDirectories(root.resolve("data"));
        openToOthers(folder);
        files.write(DATA, "sample", SAMPLE);
        assertProtected(folder);
    }

    @Test
    void aSecretOpenToOthersIsRefused() throws IOException {
        final ProjectFiles secrets = files.secrets();
        final Path file = secrets.write(DATA, "key", SAMPLE);
        assertEquals(SAMPLE, secrets.read(DATA, "key", Sample.class));

        openToOthers(file);
        if (!windows()) openToOthers(file.getParent());

        final ProjectFilesException refusal =
                assertThrows(ProjectFilesException.class, () -> secrets.read(DATA, "key", Sample.class));
        assertEquals(Reason.ACCESS, refusal.reason());
        assertTrue(refusal.getMessage().contains(windows() ? "icacls" : "chmod"));
        assertThrows(ProjectFilesException.class, () -> StoredFile.at(file).secret().text());
        assertThrows(ProjectFilesException.class,
                () -> secrets.readOrCreate(DATA, "key", Sample.class, () -> SAMPLE));
        // What is no secret is read.
        assertEquals(SAMPLE, files.read(DATA, "key", Sample.class));
    }

    @Test
    void aFolderThatBelongsToSomeoneElseIsTakenBackOrRefused() throws IOException {
        assumeTrue(windows());
        final Path folder = Files.createDirectories(root.resolve("data"));
        openToOthers(folder);
        final UserPrincipal other = other(folder);
        try {
            Files.setOwner(folder, other);
        } catch (IOException notAnAdministrator) {
            assumeTrue(false);
        }
        files.secrets().write(DATA, "key", SAMPLE);
        assertFalse(other.equals(Files.getOwner(folder)));
        assertProtected(folder);
        assertEquals(SAMPLE, files.secrets().read(DATA, "key", Sample.class));
    }

    @Test
    void runByHandOnTheFolderOfAServiceItLeavesItsAccess() throws IOException {
        assumeTrue(windows());
        final Path folder = files.write(DATA, "before", SAMPLE).getParent();
        final UserPrincipal service = other(folder);
        final List<AclEntry> entries = new ArrayList<>(acl(folder).getAcl());
        // By its name: what an administrator creates may belong to the group, whose access must stay.
        final String account = "\\" + System.getProperty("user.name");
        entries.removeIf(entry -> entry.principal().getName().regionMatches(true,
                entry.principal().getName().length() - account.length(), account, 0, account.length()));
        assumeTrue(entries.size() == 2);
        entries.add(AclEntry.newBuilder(entries.get(0)).setPrincipal(service).build());
        acl(folder).setAcl(entries);
        try {
            Files.setOwner(folder, service);
        } catch (IOException notAnAdministrator) {
            assumeTrue(false);
        }

        final Path file = files.write(DATA, "sample", SAMPLE);

        assertEquals(service, Files.getOwner(folder));
        assertTrue(everyone(file).contains(service.getName()));
        assertEquals(everyone(folder), everyone(file));
    }

    @Test
    void anAccountOfTheFolderDoesNotCloseItsSecrets() throws IOException {
        assumeTrue(windows());
        final ProjectFiles secrets = files.secrets();
        final Path file = secrets.write(DATA, "key", SAMPLE);
        final UserPrincipal service = other(file);
        // Both belong to someone else than this service, as when the program was run by hand in between.
        allow(file.getParent(), service);
        allow(file, service);
        assertEquals(SAMPLE, secrets.read(DATA, "key", Sample.class));

        secrets.write(DATA, "key", SAMPLE);

        assertEquals(SAMPLE, secrets.read(DATA, "key", Sample.class));
        assertTrue(everyone(file.getParent()).contains(service.getName()));
        assertTrue(everyone(file).contains(service.getName()));
    }

    @Test
    void anAccountGivenOneSecretAloneIsRefused() throws IOException {
        assumeTrue(windows());
        final ProjectFiles secrets = files.secrets();
        final Path file = secrets.write(DATA, "key", SAMPLE);
        allow(file, other(file));
        final ProjectFilesException refusal =
                assertThrows(ProjectFilesException.class, () -> secrets.read(DATA, "key", Sample.class));
        assertEquals(Reason.ACCESS, refusal.reason());
        // Naming the accounts on the file would shut out the next one.
        assertTrue(refusal.getMessage().endsWith("/reset"));
    }

    @Test
    void aGroupIsRefusedEvenIfTheFolderNamesIt() throws IOException {
        assumeTrue(windows());
        final ProjectFiles secrets = files.secrets();
        final Path file = secrets.write(DATA, "key", SAMPLE);
        openToOthers(file.getParent());
        openToOthers(file);
        assertThrows(ProjectFilesException.class, () -> secrets.read(DATA, "key", Sample.class));
        assertFalse(AccessRights.exposure(file.getParent()) == null);
    }

    @Test
    void closingAFolderPutsOutTheGroupsNotTheAccounts() throws IOException {
        assumeTrue(windows());
        final Path file = files.write(DATA, "sample", SAMPLE);
        final Path folder = file.getParent();
        final Path database = Files.writeString(folder.resolve("base.mv.db"), "x");
        final UserPrincipal service = other(folder);
        allow(folder, service);
        openToOthers(folder);
        openToOthers(database);

        files.secrets().write(DATA, "key", SAMPLE);

        for (Path path : List.of(folder, file, database, folder.resolve(".lock"))) {
            assertFalse(everyone(path).contains(users().getName()));
            assertTrue(everyone(path).contains(service.getName()));
        }
    }

    @Test
    void whatServesForAWhileIsProtectedAndWhatACrashLeftIsRemoved() throws IOException {
        final Path folder = TemporaryFiles.folder("projectfiles-test-folder-");
        final Path file = TemporaryFiles.fileIn(folder, "a-", ".tmp");
        try {
            assertProtected(folder);
            assertProtected(file);
            final Path old = Files.createDirectories(root.resolve("left-1/sub")).getParent();
            Files.writeString(old.resolve("sub/x"), "x");
            Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofDays(2))));
            final Path recent = Files.createDirectories(root.resolve("left-2"));
            TemporaryFiles.removeLeft(root, "left-", "", Duration.ofDays(1));
            assertFalse(Files.exists(old));
            assertTrue(Files.exists(recent));
        } finally {
            Files.delete(file);
            Files.delete(folder);
        }
    }

    // ----- Together -----

    @Test
    void writersAndReadersNeverSeeHalfAFile() throws Exception {
        for (int i = 0; i < 4; i++) files.write(DATA, "f" + i, SAMPLE);
        together(8, n -> {
            for (int i = 0; i < 25; i++) {
                final String name = "f" + (n + i) % 4;
                if ((n + i) % 2 == 0) files.write(DATA, name, SAMPLE);
                assertEquals(SAMPLE, files.read(DATA, name, Sample.class));
            }
            return null;
        });
    }

    @Test
    void whatIsMadeOnceIsMadeOnceAndNoUpdateIsLost() throws Exception {
        final Set<String> made = new HashSet<>(together(8, n -> {
            final String name = files.readOrCreate(DATA, "once", Sample.class,
                    () -> new Sample("made by " + n, 0, List.of(), Map.of())).name();
            for (int i = 0; i < 10; i++) {
                files.update(DATA, "once", Sample.class,
                        old -> new Sample(old.name(), old.count() + 1, old.tags(), old.labels()));
            }
            return name;
        }));
        assertEquals(1, made.size());
        assertEquals(80, files.read(DATA, "once", Sample.class).count());
    }

    private interface Task<T> {
        T run(int number) throws Exception;
    }

    private static <T> List<T> together(int threads, Task<T> task) throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<T>> all = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int number = i;
                final Callable<T> one = () -> {
                    start.await();
                    return task.run(number);
                };
                all.add(pool.submit(one));
            }
            start.countDown();
            final List<T> results = new ArrayList<>();
            for (Future<T> one : all) results.add(one.get(60, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    // ----- Helpers -----

    private static List<String> names(Path folder) throws IOException {
        try (Stream<Path> entries = Files.list(folder)) {
            return entries.map(entry -> entry.getFileName().toString()).filter(name -> !name.equals(FileLocks.FILE))
                    .sorted().toList();
        }
    }

    private static boolean windows() {
        return System.getProperty("os.name").startsWith("Windows");
    }

    private static AclFileAttributeView acl(Path path) {
        return Files.getFileAttributeView(path, AclFileAttributeView.class);
    }

    private static Object access(Path path) throws IOException {
        return windows() ? acl(path).getAcl() : Files.getPosixFilePermissions(path);
    }

    private static Set<String> everyone(Path path) throws IOException {
        final Set<String> names = new HashSet<>();
        for (AclEntry entry : acl(path).getAcl()) names.add(entry.principal().getName());
        return names;
    }

    private static void assertProtected(Path path) throws IOException {
        assertNull(AccessRights.exposure(path));
        if (windows()) {
            // The account, System, Administrators; two if the account is one of them.
            assertTrue(everyone(path).size() >= 2 && everyone(path).size() <= 3);
        } else {
            assertTrue(PosixFilePermissions.toString(Files.getPosixFilePermissions(path)).endsWith("------"));
        }
    }

    /** Gives this account all the rights there. */
    private static void allow(Path path, UserPrincipal who) throws IOException {
        final List<AclEntry> entries = new ArrayList<>(acl(path).getAcl());
        entries.add(AclEntry.newBuilder(entries.get(0)).setPrincipal(who).setPermissions(AclEntryPermission.values()).build());
        acl(path).setAcl(entries);
    }

    /** An account that is neither the one running, nor System, nor Administrators. */
    private static UserPrincipal other(Path path) throws IOException {
        // The same name in every language, unlike the other accounts of Windows.
        return path.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName("NT SERVICE\\TrustedInstaller");
    }

    /** The group Users, whose name depends on the language: it may read the Windows folder. */
    private static UserPrincipal users() throws IOException {
        final Path windows = Path.of(System.getenv("SystemRoot"));
        for (AclEntry entry : acl(windows).getAcl()) {
            if (entry.type() == AclEntryType.ALLOW && entry.permissions().contains(AclEntryPermission.READ_DATA)
                    && !entry.permissions().contains(AclEntryPermission.WRITE_DATA)
                    && !entry.flags().contains(AclEntryFlag.INHERIT_ONLY)) return entry.principal();
        }
        throw new IllegalStateException("Nobody else may read " + windows);
    }

    private static void openToOthers(Path path) throws IOException {
        if (!windows()) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(
                    Files.isDirectory(path) ? "rwxr-xr-x" : "rw-r--r--"));
            return;
        }
        final List<AclEntry> entries = new ArrayList<>(acl(path).getAcl());
        entries.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(users())
                .setPermissions(AclEntryPermission.READ_DATA, AclEntryPermission.READ_ATTRIBUTES)
                .setFlags(Files.isDirectory(path) ? Set.of(AclEntryFlag.FILE_INHERIT) : Set.of()).build());
        acl(path).setAcl(entries);
    }
}
