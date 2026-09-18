package com.projectt48.logFacility.fonction;

import com.projectt48.logFacility.model.modelPref;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import java.sql.*;
import java.util.concurrent.Executors;

import static com.projectt48.logFacility.fonction.sqlDParam.getConnection;

public class prefPlace {

    private static final String DEFAULT_APP_ID = "project_t48_default";

    // Bloc statique pour s'assurer que la table existe dès le premier accès à la classe
    static {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS applicationPref (
                    idApp VARCHAR(100) PRIMARY KEY,
                    dirSave VARCHAR(500) NOT NULL,
                    dirSend VARCHAR(250)  NULL,
                    urlSending VARCHAR(500) NULL,
                    maxFileByChannel INT DEFAULT %d NULL
                )
            """.formatted(modelPref.DEFAULT_MAX_FILE_BY_CHANNEL));

            // Migration des bases créées avant l'ajout de la rétention par canal
            stmt.execute("ALTER TABLE applicationPref ADD COLUMN IF NOT EXISTS maxFileByChannel INT DEFAULT "
                    + modelPref.DEFAULT_MAX_FILE_BY_CHANNEL + " NULL");
        } catch (SQLException ignored) {
        }
    }

    /**
     * Dossier de stockage effectif d'une application.
     * <p>
     * Faute de valeur explicite, une application range ses logs sous son propre identifiant
     * ({@code <racine>/<idApp>/logFacility}), ce qui évite que tous les modules écrivent dans
     * le même dossier. Seule la configuration globale par défaut reste à la racine.
     *
     * @param dirSave valeur demandée, éventuellement {@code null} ou vide
     */
    private static String resolveDirSave(String appId, @Nullable String dirSave) {
        if (dirSave != null && !dirSave.isBlank()) return dirSave;
        return DEFAULT_APP_ID.equals(appId) ? "" : appId;
    }

    /**
     * Enregistre la configuration d'une application.
     *
     * @param eraseIfExist {@code true} pour écraser une configuration existante,
     *                     {@code false} pour ne rien faire si l'application est déjà connue
     */
    public static void writePrefCommonLogFacility(@Nullable String appId, @Nonnull modelPref pref, boolean eraseIfExist) {
        if (appId == null) appId = DEFAULT_APP_ID;

        String sqlMerge = "MERGE INTO applicationPref (idApp, dirSave, dirSend, urlSending, maxFileByChannel) KEY(idApp) VALUES (?, ?, ?, ?, ?)";

        // Insertion conditionnelle : sans le WHERE NOT EXISTS, réenregistrer une application
        // déjà connue levait une violation de clé primaire au lieu d'être ignorée.
        String sqlInsertIfAbsent = "INSERT INTO applicationPref (idApp, dirSave, dirSend, urlSending, maxFileByChannel) "
                + "SELECT ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM applicationPref WHERE idApp = ?)";

        String finalSql = eraseIfExist ? sqlMerge : sqlInsertIfAbsent;

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(finalSql)) {

            pstmt.setString(1, appId);
            pstmt.setString(2, resolveDirSave(appId, pref.dirSave()));
            pstmt.setString(3, pref.dirSend());
            pstmt.setString(4, pref.urlSending());
            pstmt.setInt(5, pref.maxFileByChannel());
            if (!eraseIfExist) pstmt.setString(6, appId);

            int updated = pstmt.executeUpdate();

            if (updated == 0) {
                System.out.println("[LogFacility] Configuration déjà présente pour " + appId + " : conservée telle quelle.");
            }

            // Le dossier de stockage a pu changer : le chemin mémorisé ne vaut plus
            pathUtil.invalidateCache();
        } catch (SQLException e) {
            System.err.println("[LogFacility] Écriture des préférences impossible pour " + appId + " : " + e.getMessage());
        }
    }

    /**
     * Enregistre la configuration par défaut d'une application si elle est encore inconnue.
     * Aucune configuration existante n'est modifiée.
     */
    public static void ensurePrefExists(@Nullable String appId) {
        writePrefCommonLogFacility(appId, new modelPref(), false);
    }

    /**
     * Récupère les configurations d'une application spécifique depuis la base H2.
     * Si l'ID n'est pas trouvé, génère automatiquement un modèle avec les valeurs par défaut historiques.
     */
    public static modelPref readPrefCommon(@Nullable String appId) {
        if (appId == null) appId = DEFAULT_APP_ID;

        String sql = "SELECT dirSave, dirSend, urlSending, maxFileByChannel FROM applicationPref WHERE idApp = ?";

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, appId);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    // Colonne ajoutée en v1.1 : les anciennes lignes peuvent être NULL
                    int maxFileByChannel = rs.getInt("maxFileByChannel");
                    if (rs.wasNull()) maxFileByChannel = modelPref.DEFAULT_MAX_FILE_BY_CHANNEL;

                    // Reconstruction du Record à partir des colonnes SQL
                    return new modelPref(
                            resolveDirSave(appId, rs.getString("dirSave")),
                            rs.getString("dirSend"),
                            rs.getString("urlSending"),
                            maxFileByChannel,
                            Executors.newSingleThreadScheduledExecutor(runnable -> {
                                Thread t = new Thread(runnable);
                                t.setDaemon(true); // <--- ICI : Permet à la JVM de mourir instantanément en cas de crash
                                t.setName("ProjectT48-PrefScheduler");
                                return t;
                            })                    );
                }
            }
        } catch (SQLException ignored) {ignored.printStackTrace();
        }
        // Application inconnue : valeurs historiques, mais rangée dans son propre dossier
        return new modelPref().withDirSave(resolveDirSave(appId, null));
    }

    /**
     * Lecture légère de la rétention configurée (sans instancier de ScheduledExecutorService).
     * Utilisée à chaque rotation de fichier, donc volontairement minimaliste.
     *
     * @return le nombre d'archives à conserver par canal (hors fichier actif), 0 si la purge est désactivée
     */
    public static int readMaxFileByChannel(@Nullable String appId) {
        if (appId == null) appId = DEFAULT_APP_ID;

        String sql = "SELECT maxFileByChannel FROM applicationPref WHERE idApp = ?";

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, appId);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    int value = rs.getInt(1);
                    if (rs.wasNull()) return modelPref.DEFAULT_MAX_FILE_BY_CHANNEL;
                    return Math.max(value, modelPref.UNLIMITED_FILE_BY_CHANNEL);
                }
            }
        } catch (SQLException ignored) {
            // Base indisponible (amorçage, DB corrompue...) : on retombe sur la valeur par défaut
        }
        return modelPref.DEFAULT_MAX_FILE_BY_CHANNEL;
    }

    /**
     * Indique si une URL de centralisation est configurée pour cette application.
     * Dans ce cas, les fichiers doivent être envoyés au serveur (via {@code sendAndDeleteLogs})
     * avant d'être supprimés : la purge locale par rotation est alors interdite.
     */
    public static boolean isRemoteSendingConfigured(@Nullable String appId) {
        if (appId == null) appId = DEFAULT_APP_ID;

        String sql = "SELECT urlSending FROM applicationPref WHERE idApp = ?";

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, appId);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    String url = rs.getString(1);
                    return url != null && !url.isBlank();
                }
            }
        } catch (SQLException ignored) {
            // Base indisponible : on considère la centralisation comme active (choix prudent, aucune suppression)
            return true;
        }
        return false;
    }

    /**
     * Met à jour uniquement la rétention par canal, en conservant les autres préférences.
     *
     * @param maxFileByChannel nombre d'archives conservées par canal, hors fichier actif (0 = purge désactivée)
     */
    public static void writeMaxFileByChannel(@Nullable String appId, int maxFileByChannel) {
        writePrefCommonLogFacility(appId, readPrefCommon(appId).withMaxFileByChannel(maxFileByChannel), true);
    }

}
