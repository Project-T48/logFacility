package com.projectt48.logFacility.fonction;

import jakarta.annotation.Nullable;
import java.io.File;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

import static com.projectt48.logFacility.fonction.prefPlace.readPrefCommon;

public class pathUtil {

    // The switch: false = safe bootstrap mode, true = dynamic mode with the DB
    private static volatile boolean systemReady = false;

    /**
     * Resolved storage root, per application.
     * <p>
     * Without this cache, every log line triggered an H2 query (and the instantiation of a
     * ScheduledExecutorService in {@link prefPlace#readPrefCommon}) to rebuild a path
     * that almost never changes.
     */
    private static final ConcurrentHashMap<String, String> rootCache = new ConcurrentHashMap<>();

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

    private static String getAppRoot(@Nullable String parentDir) {
        if (parentDir == null) parentDir = "";
        if (parentDir.endsWith("/")) parentDir = parentDir.substring(0, parentDir.length() - 1);
        if (parentDir.startsWith("/")) parentDir = parentDir.substring(1);

        String os = System.getProperty("os.name").toLowerCase();
        if (os.contains("win")) {
            return System.getenv("ProgramData") + File.separator + (parentDir.isBlank() ? "" : parentDir + File.separator) + "logFacility";
        } else {
            return "/var/lib/" + (parentDir.isBlank() ? "" : parentDir + "/") + "logFacility";
        }
    }

    public static String getPath(@Nullable String idApp, @Nullable String nameFile) {
        if (nameFile == null) nameFile = "";

        // 1. BOOTSTRAP PHASE: as long as the system is not ready,
        // or for a system log, the default folder is returned IMMEDIATELY.
        // Nothing is memorised here: the root will change once the switch is made.
        if (!systemReady || idApp == null || idApp.isEmpty() || "system_logs".equals(idApp)) {
            return resolve(getAppRoot(""), nameFile);
        }

        // 2. OPERATIONAL PHASE: the system is ready, H2 can be queried safely.
        // The root is read from the database once per application, then served from the cache.
        String root = rootCache.get(idApp);

        if (root == null) {
            try {
                root = getAppRoot(readPrefCommon(idApp).dirSave());
            } catch (Exception e) {
                e.printStackTrace();
                root = getAppRoot("");
            }
            rootCache.put(idApp, root);
        }

        return resolve(root, nameFile);
    }

    private static String resolve(String root, String nameFile) {
        return Path.of(root, nameFile).toAbsolutePath().normalize().toString();
    }
}
