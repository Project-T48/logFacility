package com.projectt48.logFacility.fonction;

import jakarta.annotation.Nullable;
import java.io.File;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

import static com.projectt48.logFacility.fonction.prefPlace.readPrefCommon;

public class pathUtil {

    // Le commutateur : false = mode amorçage sécurisé, true = mode dynamique avec DB
    private static volatile boolean systemReady = false;

    /**
     * Racine de stockage résolue, par application.
     * <p>
     * Sans ce cache, chaque ligne de log déclenchait une requête H2 (et l'instanciation d'un
     * ScheduledExecutorService dans {@link prefPlace#readPrefCommon}) pour reconstruire un chemin
     * qui ne change quasiment jamais.
     */
    private static final ConcurrentHashMap<String, String> rootCache = new ConcurrentHashMap<>();

    /**
     * Cette méthode sera appelée par ton application une fois que tout le boot (H2, mots de passe) est OK.
     */
    public static void setSystemReady() {
        systemReady = true;
        // Les chemins mémorisés pendant l'amorçage pointaient sur le dossier par défaut
        invalidateCache();
        // On peut même imaginer un petit log ici pour confirmer la bascule
        System.out.println("[logFacility] Bascule en mode opérationnel : Logging externe activé.");
    }

    /**
     * Oublie les chemins mémorisés. À appeler dès qu'une préférence {@code dirSave} est modifiée.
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

        // 1. PHASE D'AMORÇAGE : Tant que le système n'est pas prêt,
        // ou si c'est un log système, on renvoie IMMÉDIATEMENT le dossier par défaut.
        // Rien n'est mémorisé ici : la racine changera une fois la bascule effectuée.
        if (!systemReady || idApp == null || idApp.isEmpty() || "system_logs".equals(idApp)) {
            return resolve(getAppRoot(""), nameFile);
        }

        // 2. PHASE OPÉRATIONNELLE : Le système est prêt, on peut interroger H2 sereinement.
        // La racine n'est lue en base qu'une fois par application, puis servie depuis le cache.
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
