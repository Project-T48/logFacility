package com.projectt48.logFacility.fonction;

import com.projectt48.logFacility.projectfiles.CommonDir;
import com.projectt48.logFacility.projectfiles.ProjectFiles;
import com.projectt48.logFacility.projectfiles.ProjectRoot;
import jakarta.annotation.Nullable;

import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

import static com.projectt48.logFacility.fonction.prefPlace.readPrefCommon;

/**
 * The folder each application's logs go to: {@code project-t48/<dirSave>/logFacility}, or
 * {@code project-t48/logFacility} without one.
 */
public class logFolders {

    private static final String FOLDER = "logFacility";

    // The switch: false = safe bootstrap mode, true = dynamic mode with the DB
    private static volatile boolean systemReady = false;

    /**
     * Resolved storage root, per application.
     * <p>
     * Without this cache, every log line triggered an H2 query (and the instantiation of a
     * ScheduledExecutorService in {@link prefPlace#readPrefCommon}) to rebuild a path
     * that almost never changes.
     */
    private static final ConcurrentHashMap<String, ProjectFiles> rootCache = new ConcurrentHashMap<>();

    /**
     * Called by the application once the whole boot (H2, passwords) is done.
     */
    public static void setSystemReady() {
        systemReady = true;
        // The paths memorised during bootstrap pointed to the default folder
        invalidateCache();
        // A short log could even be added here to confirm the switch
        System.out.println("[logFacility] Bascule en mode opérationnel : Logging externe activé.");
    }

    /**
     * Forgets the memorised paths. To be called whenever a {@code dirSave} preference changes.
     */
    public static void invalidateCache() {
        rootCache.clear();
    }

    /**
     * @param parentDir the application's folder, under the common one; empty for none
     * @throws IllegalArgumentException if it leads out of the common folder
     */
    static ProjectFiles filesOf(@Nullable String parentDir) {
        final String parent = parentDir == null ? "" : parentDir.replaceAll("^[/\\\\]+|[/\\\\]+$", "");
        if (parent.isBlank()) return ProjectFiles.project();

        // A root named by LOGFACILITY_DATA_DIR already is logFacility's own: only the application is added.
        final Path base = ProjectRoot.isGiven() ? ProjectRoot.path() : ProjectRoot.common();
        final Path application = base.resolve(parent).normalize();
        if (!application.startsWith(base) || application.equals(base)) {
            throw new IllegalArgumentException("Log folder outside " + base + " refused: " + parentDir);
        }
        return ProjectFiles.at(ProjectRoot.isGiven() ? application : application.resolve(FOLDER));
    }

    public static String getPath(@Nullable String idApp, @Nullable String nameFile) {
        // 1. BOOTSTRAP PHASE: as long as the system is not ready,
        // or for a system log, the default folder is returned IMMEDIATELY.
        // Nothing is memorised here: the root will change once the switch is made.
        if (!systemReady || idApp == null || idApp.isEmpty() || "system_logs".equals(idApp)) {
            return filesOf("").getPath(CommonDir.logs, nameFile);
        }

        // 2. OPERATIONAL PHASE: the system is ready, H2 can be queried safely.
        // The root is read from the database once per application, then served from the cache.
        ProjectFiles root = rootCache.get(idApp);

        if (root == null) {
            try {
                root = filesOf(readPrefCommon(idApp).dirSave());
            } catch (Exception e) {
                e.printStackTrace();
                root = filesOf("");
            }
            rootCache.put(idApp, root);
        }

        return root.getPath(CommonDir.logs, nameFile);
    }
}
