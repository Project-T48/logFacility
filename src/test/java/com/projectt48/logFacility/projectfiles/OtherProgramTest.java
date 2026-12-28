package com.projectt48.logFacility.projectfiles;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Two programs on the same files, one that is cut short, and one run by hand then as a service. */
public class OtherProgramTest {

    private static final int TIMES = 60;
    private static final Folder DATA = Folder.of("data");

    private Path root;

    @BeforeEach
    void open() throws IOException {
        root = Files.createTempDirectory("projectfiles-").toRealPath();
    }

    @AfterEach
    void close() throws IOException {
        try (Stream<Path> all = Files.walk(root)) {
            for (Path path : all.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    /** The other program. */
    public static final class Program {
        public static void main(String[] args) throws Exception {
            final ProjectFiles files = ProjectFiles.at(Path.of(args[1]));
            if (args[0].equals("work")) work(files, args[2]);
            if (args[0].equals("secret")) {
                final StoredFile secret = files.secrets().file(DATA, "key.txt");
                try {
                    secret.text();
                } catch (LinkageError noLogHere) {
                    // The project's log is told once of the other account. This program may lack the library it needs.
                }
                if (!"by hand".equals(secret.text())) throw new IllegalStateException("Read: " + secret.text());
                secret.write("by the service");
                if (!"by the service".equals(secret.text())) throw new IllegalStateException("Not read back");
            }
            if (args[0].equals("hold")) {
                files.file(Folder.ROOT, "value.txt").write(out -> {
                    out.write("half".getBytes());
                    out.flush();
                    Files.writeString(Path.of(args[1], "started"), "");
                    try {
                        Thread.sleep(60_000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
        }
    }

    private static void work(ProjectFiles files, String who) {
        files.file(Folder.ROOT, "once-" + who).write(files.file(Folder.ROOT, "once").textOrCreate(() -> "made by " + who));
        final StoredFile counter = files.file(Folder.ROOT, "counter");
        for (int i = 0; i < TIMES; i++) {
            counter.alone(() -> {
                final String before = StoredFile.textOf(counter.now());
                WholeFile.replace(counter.path(), out -> out.write(
                        String.valueOf(before == null ? 1 : Integer.parseInt(before) + 1).getBytes()), false);
                return null;
            });
            files.journal(Folder.ROOT, "audit.log").limitedTo(2_000, 50).append(who + " " + i);
            // Read without lock, while the others replace it. No JUnit in the other programs.
            if (Integer.parseInt(counter.text()) <= i) throw new IllegalStateException("Went back: " + counter.text());
        }
    }

    @Test
    void nothingIsLostBetweenPrograms() throws Exception {
        final List<Process> programs = List.of(start("work", "A"), start("work", "B"));
        work(ProjectFiles.at(root), "C");
        for (Process program : programs) {
            assertTrue(program.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, program.exitValue());
        }

        assertEquals(String.valueOf(3 * TIMES), Files.readString(root.resolve("counter")));
        final List<String> entries = ProjectFiles.at(root).journal(Folder.ROOT, "audit.log").limitedTo(2_000, 50).lines();
        assertEquals(3 * TIMES, entries.size());
        assertEquals(3 * TIMES, Set.copyOf(entries).size());
        final String once = Files.readString(root.resolve("once"));
        for (String who : List.of("A", "B", "C")) assertEquals(once, Files.readString(root.resolve("once-" + who)));
    }

    @Test
    void aProgramCutShortLeavesNoLockAndItsTemporaryFileGoes() throws Exception {
        final StoredFile file = ProjectFiles.at(root).file(Folder.ROOT, "value.txt");
        final Process program = start("hold", "A");
        final long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!Files.exists(root.resolve("started")) && System.nanoTime() < limit) Thread.sleep(20);
        program.destroyForcibly().waitFor();
        assertFalse(file.exists());

        final Path left = temporary().get(0);
        file.write("first");
        // It might still be written by another program: only an old one goes, and it is looked for once per start.
        assertEquals(List.of(left), temporary());
        Files.setLastModifiedTime(left, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
        final Process next = start("work", "B");
        assertTrue(next.waitFor(60, TimeUnit.SECONDS));
        assertEquals(List.of(), temporary());
        assertEquals("first", file.text());
    }

    /** An administrator runs the program, installs it as a service, stops it and runs it by hand again. */
    @Test
    void byHandThenAsAServiceThenByHand() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        final StoredFile secret = ProjectFiles.at(root).secrets().file(DATA, "key.txt");
        secret.write("by hand");
        final String account = System.getProperty("user.name");
        assumeTrue(isNamed(secret.path(), account));
        // Started from most places, an administrator's files belong to the group.
        assumeTrue(giveToAdministrators(secret.path()) && giveToAdministrators(secret.path().getParent()));

        final Process service = command("-Duser.name=SYSTEM", "-Djava.io.tmpdir=" + root.resolve("none"), "secret", "S");
        assertTrue(service.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, service.exitValue());

        assertEquals("by the service", secret.text());
        assertTrue(isNamed(secret.path(), account));
        assertTrue(isNamed(secret.path().getParent(), account));
        secret.write("by hand");
        assertEquals("by hand", secret.text());
    }

    private static boolean isNamed(Path path, String account) throws IOException {
        return Files.getFileAttributeView(path, AclFileAttributeView.class).getAcl().stream()
                .anyMatch(entry -> entry.principal().getName().toLowerCase().endsWith("\\" + account.toLowerCase()));
    }

    /** @return whether this account may do it */
    private static boolean giveToAdministrators(Path path) throws IOException {
        final UserPrincipal system = path.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("SYSTEM");
        for (AclEntry entry : Files.getFileAttributeView(path, AclFileAttributeView.class).getAcl()) {
            if (!(entry.principal() instanceof GroupPrincipal) || entry.principal().equals(system)) continue;
            try {
                Files.setOwner(path, entry.principal());
                return true;
            } catch (IOException notAnAdministrator) {
                return false;
            }
        }
        return false;
    }

    private List<Path> temporary() throws IOException {
        try (Stream<Path> all = Files.list(root)) {
            return all.filter(path -> path.getFileName().toString().endsWith(".tmp")).toList();
        }
    }

    private Process start(String what, String who) throws Exception {
        return command("-Duser.name=" + System.getProperty("user.name"),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), what, who);
    }

    /** With no temporary folder, the program only knows its account by the name it is given. */
    private Process command(String account, String temporary, String what, String who) throws Exception {
        final Set<String> classPath = new LinkedHashSet<>();
        for (Class<?> one : List.of(ProjectFiles.class, OtherProgramTest.class)) classPath.add(place(one));
        final List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                account, temporary, "-cp", String.join(File.pathSeparator, classPath), Program.class.getName(), what,
                root.toString(), who));
        final ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        if (account.endsWith("=SYSTEM")) builder.environment().remove("USERDOMAIN");
        return builder.start();
    }

    /** The folder or the jar of a class, which a module path does not tell. */
    private static String place(Class<?> type) throws Exception {
        final URL url = type.getResource(type.getSimpleName() + ".class");
        final String name = "/" + type.getName().replace('.', '/') + ".class";
        String text = url.toString();
        text = text.substring(0, text.length() - name.length());
        if (text.startsWith("jar:")) text = text.substring(4, text.length() - 1);
        return Path.of(URI.create(text)).toString();
    }
}
