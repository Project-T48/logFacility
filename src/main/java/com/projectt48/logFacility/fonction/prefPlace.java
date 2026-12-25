package com.projectt48.logFacility.fonction;

import com.projectt48.logFacility.model.modelPref;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import java.sql.*;
import java.util.concurrent.Executors;

import static com.projectt48.logFacility.fonction.sqlDParam.getConnection;

public class prefPlace {

    private static final String DEFAULT_APP_ID = "project_t48_default";

    // Static block, ensuring the table exists from the first access to the class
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

            // Migrates databases created before per-channel retention was added
            stmt.execute("ALTER TABLE applicationPref ADD COLUMN IF NOT EXISTS maxFileByChannel INT DEFAULT "
                    + modelPref.DEFAULT_MAX_FILE_BY_CHANNEL + " NULL");
        } catch (SQLException ignored) {
        }
    }

    /**
     * An application's effective storage folder.
     * <p>
     * Without an explicit value, an application stores its logs under its own identifier
     * ({@code <root>/<idApp>/logFacility}), which keeps all the modules from writing to
     * the same folder. Only the global default configuration stays at the root.
     *
     * @param dirSave requested value, possibly {@code null} or empty
     */
    private static String resolveDirSave(String appId, @Nullable String dirSave) {
        if (dirSave != null && !dirSave.isBlank()) return dirSave;
        return DEFAULT_APP_ID.equals(appId) ? "" : appId;
    }

    /**
     * Records an application's configuration.
     *
     * @param eraseIfExist {@code true} to overwrite an existing configuration,
     *                     {@code false} to do nothing if the application is already known
     */
    public static void writePrefCommonLogFacility(@Nullable String appId, @Nonnull modelPref pref, boolean eraseIfExist) {
        if (appId == null) appId = DEFAULT_APP_ID;

        String sqlMerge = "MERGE INTO applicationPref (idApp, dirSave, dirSend, urlSending, maxFileByChannel) KEY(idApp) VALUES (?, ?, ?, ?, ?)";

        // Conditional insert: without the WHERE NOT EXISTS, recording again an application
        // already known raised a primary key violation instead of being ignored.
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

            // The storage folder may have changed: the memorised path no longer holds
            logFolders.invalidateCache();
        } catch (SQLException e) {
            System.err.println("[LogFacility] Écriture des préférences impossible pour " + appId + " : " + e.getMessage());
        }
    }

    /**
     * Records an application's default configuration if it is still unknown.
     * No existing configuration is changed.
     */
    public static void ensurePrefExists(@Nullable String appId) {
        writePrefCommonLogFacility(appId, new modelPref(), false);
    }

    /**
     * Reads the configuration of a given application from the H2 database.
     * If the ID is not found, automatically builds a model with the historical default values.
     */
    public static modelPref readPrefCommon(@Nullable String appId) {
        if (appId == null) appId = DEFAULT_APP_ID;

        String sql = "SELECT dirSave, dirSend, urlSending, maxFileByChannel FROM applicationPref WHERE idApp = ?";

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, appId);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    // Column added in v1.1: older rows may be NULL
                    int maxFileByChannel = rs.getInt("maxFileByChannel");
                    if (rs.wasNull()) maxFileByChannel = modelPref.DEFAULT_MAX_FILE_BY_CHANNEL;

                    // Rebuilds the record from the SQL columns
                    return new modelPref(
                            resolveDirSave(appId, rs.getString("dirSave")),
                            rs.getString("dirSend"),
                            rs.getString("urlSending"),
                            maxFileByChannel,
                            Executors.newSingleThreadScheduledExecutor(runnable -> {
                                Thread t = new Thread(runnable);
                                t.setDaemon(true); // <--- HERE: lets the JVM die at once on a crash
                                t.setName("ProjectT48-PrefScheduler");
                                return t;
                            })                    );
                }
            }
        } catch (SQLException ignored) {ignored.printStackTrace();
        }
        // Unknown application: historical values, but stored in its own folder
        return new modelPref().withDirSave(resolveDirSave(appId, null));
    }

    /**
     * Lightweight read of the configured retention (without instantiating a ScheduledExecutorService).
     * Used at each file rotation, hence deliberately minimal.
     *
     * @return the number of archives to keep per channel (active file excluded), 0 if the purge is disabled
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
            // Database unavailable (bootstrap, corrupted DB...): falls back to the default value
        }
        return modelPref.DEFAULT_MAX_FILE_BY_CHANNEL;
    }

    /**
     * Whether a centralisation URL is configured for this application.
     * If so, the files must be sent to the server (through {@code sendAndDeleteLogs})
     * before being deleted: the local purge on rotation is then forbidden.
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
            // Database unavailable: centralisation is taken as active (the cautious choice, nothing is deleted)
            return true;
        }
        return false;
    }

    /**
     * Updates the per-channel retention only, keeping the other preferences.
     *
     * @param maxFileByChannel number of archives kept per channel, active file excluded (0 = purge disabled)
     */
    public static void writeMaxFileByChannel(@Nullable String appId, int maxFileByChannel) {
        writePrefCommonLogFacility(appId, readPrefCommon(appId).withMaxFileByChannel(maxFileByChannel), true);
    }

}
