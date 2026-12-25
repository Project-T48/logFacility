package com.projectt48.logFacility.projectfiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Restricts a file or directory to the account that owns it, so that nothing the project writes under its
 * data directory is readable by other accounts on the machine.
 */
public final class FilePermissions {

    private FilePermissions() {
        // utility class
    }

    /** Owner may read and write (and traverse, for a directory); nobody else has any access. */
    private static final Set<PosixFilePermission> OWNER_ONLY_FILE =
            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private static final Set<PosixFilePermission> OWNER_ONLY_DIRECTORY =
            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE);

    /**
     * Removes every non-owner permission from {@code path}.
     *
     * @param path file or directory to restrict
     */
    public static void restrictToOwner(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            if (applyPosix(path)) {
                return;
            }
            applyAcl(path);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            // Never fatal: see the class javadoc.
            ProjectFiles.warn("Restrictive permissions not applied to " + path
                    + ": " + e.getMessage() + ". Protect the data directory at the system level.");
        }
    }

    /** @return true if this filesystem speaks POSIX and the mode was applied */
    private static boolean applyPosix(Path path) throws IOException {
        PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posix == null) {
            return false;
        }
        posix.setPermissions(Files.isDirectory(path) ? OWNER_ONLY_DIRECTORY : OWNER_ONLY_FILE);
        return true;
    }

    /**
     * Windows path: replaces the inherited ACL with a single entry granting the owner full control.
     */
    private static void applyAcl(Path path) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl == null) {
            throw new UnsupportedOperationException("neither POSIX nor ACL on this file system");
        }
        UserPrincipal owner = Files.getOwner(path);
        AclEntry ownerEntry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .build();
        acl.setAcl(List.of(ownerEntry));
    }
}
