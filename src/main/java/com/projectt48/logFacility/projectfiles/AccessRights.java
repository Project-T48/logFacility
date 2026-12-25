package com.projectt48.logFacility.projectfiles;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Who may reach the files.
 *
 * <ul>
 *   <li>Windows: the account that runs the program, System and Administrators. The folder hands these rights down to
 *       all that is created in it, a database included.</li>
 *   <li>Elsewhere: the account that runs the program, and it alone.</li>
 * </ul>
 *
 * <p>The rights go to the account that runs, never to the folder's owner, who may be someone else. A folder is created
 * with them, not protected afterwards. When they cannot be set, a secret is refused; anything else is written, and the
 * log says so once.
 */
public final class AccessRights {

    private static final Set<PosixFilePermission> POSIX_FOLDER = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> POSIX_FILE = PosixFilePermissions.fromString("rw-------");
    private static final Set<AclEntryPermission> ALL = EnumSet.allOf(AclEntryPermission.class);
    private static final Set<AclEntryFlag> HANDED_DOWN =
            EnumSet.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
    private static final Set<AclEntryPermission> CONTENT = EnumSet.of(AclEntryPermission.READ_DATA,
            AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA);

    /** Said once per place: a folder that cannot be protected is written to again and again. */
    private static final Set<Path> SAID = ConcurrentHashMap.newKeySet();

    /** The roots already looked at. */
    private static final Set<Path> ROOTS = ConcurrentHashMap.newKeySet();

    /** When each folder was found in order. Looking costs as much as writing, and is not done again at once. */
    private static final Map<Path, Long> IN_ORDER = new ConcurrentHashMap<>();
    private static final long STAYS_NS = TimeUnit.SECONDS.toNanos(30);

    /** Whether each disk has access rights: a memory stick may not. */
    private static final Map<Path, Boolean> DISKS = new ConcurrentHashMap<>();

    private AccessRights() {
    }

    /**
     * Creates the folder and those above it. It is protected if it is new or one of this project's; a folder that
     * belongs elsewhere, {@code /var/log} for instance, keeps its rights.
     */
    public static Path createFolder(Path folder) {
        final Path target = folder.toAbsolutePath().normalize();
        prepare(target, target, false);
        return target;
    }

    /**
     * The folder, created and protected.
     *
     * @param root   the folders above it are shared with other projects or instances: they are left open
     * @param secret whether to refuse the folder rather than warn, when others may reach it
     */
    static void prepare(Path folder, Path root, boolean secret) {
        final boolean ours = ProjectRoot.holds(folder)
                || (root != null && folder.startsWith(root) && !folder.equals(root));
        try {
            final boolean created = create(folder, root);
            if (root != null && !folder.equals(root) && ProjectRoot.holds(root) && ROOTS.add(root)) {
                // It may have been created by another project's first line of log.
                prepare(root, root, false);
            }
            if (!created && !ours) return;
            final Long since = IN_ORDER.get(folder);
            if (!created && !secret && since != null && System.nanoTime() - since < STAYS_NS) return;
            final String problem = protect(folder);
            if (problem == null) {
                if (IN_ORDER.size() > 1000) IN_ORDER.clear();
                IN_ORDER.put(folder, System.nanoTime());
                return;
            }
            IN_ORDER.remove(folder);
            if (secret) throw refused(folder, problem);
            if (SAID.add(folder)) ThisProject.warn(folder + " is not protected: " + problem + ". " + remedy(folder, true));
        } catch (IOException e) {
            throw failed("Cannot create or protect ", folder, e);
        }
    }

    /** The failure, with what to do if this account has no right there. */
    static ProjectFilesException failed(String what, Path path, IOException cause) {
        final boolean denied = cause instanceof AccessDeniedException;
        final Path folder = Files.isDirectory(path) ? path : path.getParent();
        return new ProjectFilesException(ProjectFilesException.Reason.DISK, what + path
                + (denied && folder != null ? ": this account has no right there. " + remedy(folder, true) : ""), cause);
    }

    /** @return whether the last one was created */
    private static boolean create(Path folder, Path root) throws IOException {
        if (Files.isDirectory(folder)) return false;
        final Deque<Path> missing = new ArrayDeque<>();
        for (Path at = folder; at != null && !Files.isDirectory(at); at = at.getParent()) missing.push(at);
        for (Path at : missing) {
            // Protected from its first instant, from the root down: nobody can open it in between.
            final boolean guarded = at.equals(folder) || (root != null && at.startsWith(root)) || ProjectRoot.holds(at);
            try {
                if (guarded) createDirectory(at);
                else Files.createDirectory(at);
            } catch (FileAlreadyExistsException e) {
                if (!Files.isDirectory(at)) throw e;
            }
        }
        return true;
    }

    /** Like {@link Files#createDirectory}, for a caller that must know who made it, with the rights of this class. */
    public static void createDirectory(Path folder) throws IOException {
        try {
            Files.createDirectory(folder, attributes(folder.getParent(), true));
        } catch (UnsupportedOperationException noRightsHere) {
            Files.createDirectory(folder);
        }
    }

    /** A new empty file next to that one, already protected. */
    static Path newFile(Path folder, String prefix, String suffix, boolean secret) throws IOException {
        try {
            return Files.createTempFile(folder, prefix, suffix, attributes(folder, false));
        } catch (UnsupportedOperationException noRightsHere) {
            if (secret) throw refused(folder, "this file system has no access rights");
            if (SAID.add(folder)) ThisProject.warn(folder + " is on a disk without access rights: anyone may read it.");
            return Files.createTempFile(folder, prefix, suffix);
        }
    }

    /** A new folder in that one, already protected. */
    static Path newFolder(Path folder, String prefix) throws IOException {
        try {
            return Files.createTempDirectory(folder, prefix, attributes(folder, true));
        } catch (UnsupportedOperationException noRightsHere) {
            if (SAID.add(folder)) ThisProject.warn(folder + " is on a disk without access rights: anyone may read it.");
            return Files.createTempDirectory(folder, prefix);
        }
    }

    /** This file, empty and already protected, if nobody made it in the meantime. */
    static void newFile(Path file) throws IOException {
        try {
            Files.createFile(file, attributes(file.getParent(), false));
        } catch (UnsupportedOperationException noRightsHere) {
            Files.createFile(file);
        } catch (FileAlreadyExistsException ignored) {
            // Another program's: the same.
        }
    }

    /** The rights to give when creating something in that folder; none if it hands down the right ones. */
    private static FileAttribute<?>[] attributes(Path where, boolean folder) throws IOException {
        if (Files.getFileAttributeView(where, PosixFileAttributeView.class) != null) {
            return new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(folder ? POSIX_FOLDER : POSIX_FILE)};
        }
        final AclFileAttributeView parent = Files.getFileAttributeView(where, AclFileAttributeView.class);
        if (parent != null && hasAcl(where)) {
            final UserPrincipal owner = parent.getOwner();
            final List<AclEntry> handedDown = parent.getAcl();
            // Windows does it, as for the files other libraries create there. The account of the service keeps its access.
            if (exposure(owner, handedDown) == null && Accounts.holds(owner, handedDown)) return new FileAttribute<?>[0];
            final List<AclEntry> entries = Accounts.entries(folder);
            return new FileAttribute<?>[]{new FileAttribute<List<AclEntry>>() {
                @Override
                public String name() {
                    return "acl:acl";
                }

                @Override
                public List<AclEntry> value() {
                    return entries;
                }
            }};
        }
        throw new UnsupportedOperationException("neither POSIX nor ACL");
    }

    /**
     * Gives the folder its rights if they are not there yet.
     *
     * @return what still lets others in, or {@code null}
     */
    private static String protect(Path path) throws IOException {
        final PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posix != null) {
            if (posix.readAttributes().permissions().equals(POSIX_FOLDER)) return null;
            try {
                posix.setPermissions(POSIX_FOLDER);
            } catch (IOException | SecurityException refused) {
                // Someone else's: what counts is whether others may enter.
            }
            return exposure(path);
        }
        final AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl == null || !hasAcl(path)) {
            return "this file system has no access rights";
        }
        final UserPrincipal owner = acl.getOwner();
        final List<AclEntry> current = acl.getAcl();
        final boolean foreign = !Accounts.trusted().contains(owner);
        if (exposure(owner, current) == null && Accounts.holds(owner, current)) {
            // Set by these classes, under the account of a service: run by hand, the program does not shut it out.
            if (foreign && SAID.add(path)) {
                ThisProject.warn(path + " belongs to " + owner.getName() + ", who may read all it holds. That is right if"
                        + " the program also runs under this account.");
            }
            return null;
        }
        try {
            // Anyone may have made this folder before us, and an owner can always give himself the rights back.
            if (foreign) acl.setOwner(Accounts.current());
            acl.setAcl(Accounts.entries(true));
        } catch (IOException | SecurityException e) {
            return foreign ? "it belongs to " + owner.getName() : "its rights cannot be changed";
        }
        handDown(path);
        return exposure(path);
    }

    /** The files already there do not follow their folder by themselves. Those of a sub-folder wait for their turn. */
    private static void handDown(Path folder) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, Files::isRegularFile)) {
            for (Path file : files) {
                try {
                    Files.getFileAttributeView(file, AclFileAttributeView.class).setAcl(Accounts.entries(false));
                } catch (IOException | SecurityException e) {
                    ThisProject.warn("The rights of " + file + " cannot be changed: " + e.getClass().getSimpleName());
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            ThisProject.warn("The files of " + folder + " cannot be listed: " + e.getMessage());
        }
    }

    /** @throws ProjectFilesException if others than the program's account may read or change this secret */
    static void requirePrivate(Path file) {
        final String problem;
        try {
            problem = exposure(file);
        } catch (IOException e) {
            throw new ProjectFilesException(ProjectFilesException.Reason.DISK, "Cannot read the rights of " + file, e);
        }
        if (problem != null) throw refused(file, problem);
    }

    /** Whom the content is open to, besides those it should be; {@code null} for nobody. */
    static String exposure(Path path) throws IOException {
        final PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posix != null) {
            if (onlyOwner(posix) || (!Files.isDirectory(path) && onlyOwner(
                    Files.getFileAttributeView(path.getParent(), PosixFileAttributeView.class)))) return null;
            return "its rights are " + PosixFilePermissions.toString(posix.readAttributes().permissions());
        }
        final AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl == null || !hasAcl(path)) {
            return "this file system has no access rights";
        }
        return exposure(acl.getOwner(), acl.getAcl());
    }

    private static boolean hasAcl(Path path) throws IOException {
        final Path disk = path.toAbsolutePath().getRoot();
        final Boolean known = DISKS.get(disk);
        if (known != null) return known;
        final boolean has = Files.getFileStore(path).supportsFileAttributeView(AclFileAttributeView.class);
        DISKS.put(disk, has);
        return has;
    }

    private static boolean onlyOwner(PosixFileAttributeView view) throws IOException {
        for (PosixFilePermission permission : view.readAttributes().permissions()) {
            if (!permission.name().startsWith("OWNER_")) return false;
        }
        return true;
    }

    private static String exposure(UserPrincipal owner, List<AclEntry> entries) {
        final Set<String> others = new LinkedHashSet<>();
        for (AclEntry entry : entries) {
            // Handed down only, it opens what will be created there.
            if (entry.type() != AclEntryType.ALLOW) continue;
            if (entry.permissions().stream().noneMatch(CONTENT::contains)) continue;
            final UserPrincipal who = entry.principal();
            // The owner is the account that wrote it, another day: by hand, before the program was a service.
            if (Accounts.trusted().contains(who) || who.equals(owner)) continue;
            others.add(who.getName());
        }
        return others.isEmpty() ? null : "it is open to " + String.join(", ", others);
    }

    private static ProjectFilesException refused(Path path, String problem) {
        return new ProjectFilesException(ProjectFilesException.Reason.ACCESS, "Secret refused, " + path + ": " + problem
                + ". " + remedy(path, Files.isDirectory(path)));
    }

    /** What closes it, to copy as it is. */
    private static String remedy(Path path, boolean folder) {
        if (Files.getFileAttributeView(path, PosixFileAttributeView.class) != null) {
            return "To close it: chmod " + (folder ? "700" : "600") + " '" + path + "', from the account of the program.";
        }
        final String handedDown = folder ? "(OI)(CI)F" : "F";
        // The first one removes what was granted by hand, which the second would leave.
        return "To give it to this account, System and Administrators only, two commands: icacls \"" + path
                + "\" /reset , then: icacls \"" + path + "\" /inheritance:r /grant:r \"*S-1-5-18:" + handedDown
                + "\" \"*S-1-5-32-544:" + handedDown + "\" \"" + Accounts.current().getName() + ":" + handedDown + "\"";
    }

    /** The accounts of Windows. Looked for once, and only there. */
    private static final class Accounts {

        private static final UserPrincipal SYSTEM = system();
        private static final UserPrincipal ADMINISTRATORS = administrators();
        private static final UserPrincipal CURRENT = running();
        private static final Set<UserPrincipal> TRUSTED = trust();
        private static final List<AclEntry> FOLDER = grants(HANDED_DOWN);
        private static final List<AclEntry> FILE = grants(Set.of());

        static UserPrincipal current() {
            return CURRENT;
        }

        static Set<UserPrincipal> trusted() {
            return TRUSTED;
        }

        static List<AclEntry> entries(boolean folder) {
            return folder ? FOLDER : FILE;
        }

        /** Whether this folder gives System and Administrators their rights, and hands them down. */
        static boolean holds(UserPrincipal owner, List<AclEntry> entries) {
            for (AclEntry wanted : FOLDER) {
                if (entries.stream().anyMatch(entry -> entry.principal().equals(wanted.principal())
                        && entry.type() == AclEntryType.ALLOW && entry.permissions().containsAll(wanted.permissions())
                        && entry.flags().containsAll(wanted.flags()))) continue;
                // An administrator already enters through the group: two of them do not take the folder from each other.
                if (wanted.principal().equals(CURRENT) && ADMINISTRATORS != null && !CURRENT.equals(SYSTEM)
                        && !CURRENT.equals(owner)
                        && entries.stream().noneMatch(entry -> entry.principal().equals(CURRENT))) continue;
                return false;
            }
            return true;
        }

        private static Set<UserPrincipal> trust() {
            final Set<UserPrincipal> accounts = new LinkedHashSet<>();
            accounts.add(CURRENT);
            if (SYSTEM != null) accounts.add(SYSTEM);
            if (ADMINISTRATORS != null) accounts.add(ADMINISTRATORS);
            return Set.copyOf(accounts);
        }

        private static List<AclEntry> grants(Set<AclEntryFlag> flags) {
            final List<AclEntry> entries = new ArrayList<>();
            for (UserPrincipal account : TRUSTED) {
                entries.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(account).setPermissions(ALL)
                        .setFlags(flags).build());
            }
            return List.copyOf(entries);
        }

        /** Windows knows this name in every language. */
        private static UserPrincipal system() {
            return lookup("SYSTEM");
        }

        /**
         * This name, it only knows in its own. The Windows folder tells it: only System, Administrators and the
         * services of Windows itself may write there.
         */
        private static UserPrincipal administrators() {
            final UserPrincipal named = lookup("BUILTIN\\Administrators");
            if (named != null) return named;
            final String windows = System.getenv("SystemRoot");
            try {
                final AclFileAttributeView view = Files.getFileAttributeView(
                        Paths.get(windows == null ? "C:\\Windows" : windows), AclFileAttributeView.class);
                final Set<UserPrincipal> writers = new LinkedHashSet<>();
                for (AclEntry entry : view.getAcl()) {
                    final UserPrincipal who = entry.principal();
                    if (entry.type() == AclEntryType.ALLOW && entry.permissions().contains(AclEntryPermission.WRITE_DATA)
                            && who instanceof GroupPrincipal && !who.equals(SYSTEM)
                            && !who.getName().startsWith("NT SERVICE\\")
                            && !entry.flags().contains(AclEntryFlag.INHERIT_ONLY)) writers.add(who);
                }
                if (writers.size() == 1) return writers.iterator().next();
            } catch (IOException | RuntimeException e) {
                // Said below.
            }
            ThisProject.warn("The group Administrators was not found: it will not have access to the files.");
            return null;
        }

        /** The account that runs the program: the owner of what it creates, which its name alone does not always tell. */
        private static UserPrincipal running() {
            UserPrincipal owner = null;
            try {
                final Path probe = Files.createTempFile("project-t48-", ".tmp");
                try {
                    owner = Files.getOwner(probe);
                } finally {
                    Files.deleteIfExists(probe);
                }
            } catch (IOException | RuntimeException e) {
                // Its name, then.
            }
            // An administrator, or System, may give all he creates to the group.
            if (owner != null && !owner.equals(ADMINISTRATORS)) return owner;
            final String name = System.getProperty("user.name", "");
            UserPrincipal named = System.getenv("USERDOMAIN") == null ? null
                    : lookup(System.getenv("USERDOMAIN") + "\\" + name);
            if (named == null) named = lookup(name);
            if (named != null) return named;
            if (owner != null) return owner;
            throw new ProjectFilesException(ProjectFilesException.Reason.ACCESS, "The account that runs is unknown: " + name);
        }

        private static UserPrincipal lookup(String name) {
            try {
                final UserPrincipalLookupService accounts = Paths.get("").getFileSystem().getUserPrincipalLookupService();
                return accounts.lookupPrincipalByName(name);
            } catch (IOException | RuntimeException unknown) {
                return null;
            }
        }
    }
}
