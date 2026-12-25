package com.projectt48.logFacility.projectfiles;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Where this project keeps its files: {@code %ProgramData%\project-t48\<project>} on Windows,
 * {@code /var/lib/project-t48/<project>} elsewhere.
 *
 * <p>The variable {@code <PROJECT>_DATA_DIR} names another folder, taken as it is. A system property of the same name
 * comes before it, for a host or a test that cannot set its own environment.
 */
public final class ProjectRoot {

    private static final String COMMON = "project-t48";

    private ProjectRoot() {
    }

    /** The folder common to every project of this machine. */
    public static Path common() {
        return common(System.getProperty("os.name", ""), System.getenv("ProgramData"));
    }

    static Path common(String system, String programData) {
        if (!system.toLowerCase(Locale.ROOT).startsWith("windows")) return Paths.get("/var/lib", COMMON);
        if (programData == null || programData.isBlank()) {
            // Without this, the path would begin with "null", in the current directory.
            throw new IllegalStateException("The variable ProgramData is missing: set " + ThisProject.VARIABLE
                    + " to name the data folder of " + ThisProject.NAME + ".");
        }
        return Paths.get(programData, COMMON);
    }

    /** This project's root. */
    public static Path path() {
        final String given = given();
        return given != null ? Paths.get(given) : common().resolve(ThisProject.NAME);
    }

    /** Whether the variable, or the property, names the root. */
    public static boolean isGiven() {
        return given() != null;
    }

    private static String given() {
        final String property = System.getProperty(ThisProject.VARIABLE);
        if (property != null && !property.isBlank()) return property.strip();
        final String variable = System.getenv(ThisProject.VARIABLE);
        return variable != null && !variable.isBlank() ? variable.strip() : null;
    }

    /**
     * Whether this folder is ours to protect: below the common root, or below the root the variable names. That root
     * itself is the operator's choice, and keeps the rights he gave it.
     */
    static boolean holds(Path folder) {
        final Path above = (isGiven() ? path() : common()).toAbsolutePath().normalize();
        return folder.startsWith(above) && !folder.equals(above);
    }

    /**
     * @param name relative to the base, folders included
     * @throws IllegalArgumentException if it leads out of the base: it may come from the network
     */
    static Path within(Path base, String name) {
        // Paths.get joins the segments: unlike resolve, an absolute name does not replace the base.
        final Path resolved = Paths.get(base.toString(), name).toAbsolutePath().normalize();
        if (!resolved.startsWith(base)) throw new IllegalArgumentException("Path outside " + base + " refused.");
        return resolved;
    }
}
