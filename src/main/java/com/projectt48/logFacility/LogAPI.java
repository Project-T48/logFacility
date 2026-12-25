package com.projectt48.logFacility;

import com.projectt48.logFacility.fonction.logFacility;
import com.projectt48.logFacility.fonction.logFolders;
import com.projectt48.logFacility.fonction.sqlDParam;
import com.projectt48.logFacility.model.LogPayload;
import com.projectt48.logFacility.model.modelPref;
import jakarta.annotation.Nullable;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Public API of the Project-t48 log system.
 * Centralises the interactions for the rest of the application (services, Jakarta EE, Vaadin).
 */
public final class LogAPI {


    private static final AtomicBoolean isInitialized = new AtomicBoolean(false);
    private static final AtomicBoolean isBootstrapping = new AtomicBoolean(false);
    private static volatile String currentAppId = null;

private LogAPI(){
    ensureReady();

}

    private static synchronized void initializeAPI() {
        // Already initialised, or being initialised: nothing to do
        if (isInitialized.get() || !isBootstrapping.compareAndSet(false, true)) {
            return;
        }

        try {
            System.out.println("[LogAPI] Initialisation de l'infrastructure H2 interne...");

            // try-with-resources is mandatory: an H2 connection left open ends up collected by
            // the GC, and H2 then raises "The connection was not closed by the
            // application and is garbage collected [90018]" on the next connection
            // (traces visible in system_logs.trace.db).
            try (java.sql.Connection bootConnection = sqlDParam.getConnection()) {
                bootConnection.getMetaData();
            }

            // 2. All is well: dynamic logging is let through
            logFolders.setSystemReady();
            isInitialized.set(true);

        } catch (Exception e) {
            System.err.println("[LogAPI] ÉCHEC CRITIQUE du boot H2. Mode dégradé (Fallback) activé : " + e.getMessage());
            // On an error (corrupted DB, etc.), the application is not blocked!
            // The API stays usable but writes everything to the default folder.
        } finally {
            isBootstrapping.set(false);
        }
    }

    /**
     * Check to call at the start of every public method of the API
     */
    private static void ensureReady() {
        if (!isInitialized.get() && !isBootstrapping.get()) {
            initializeAPI();
        }
    }

    /**
     * Returns the identifier of the application currently configured.
     */
    public static @Nullable String getIdApp() {
        return currentAppId;
    }

    /**
     * Initialises the application's context for the log system.
     * To be called once, when the module starts (e.g. in the Jakarta EE listener or in main).
     * <p>
     * This call is enough on its own: the H2 infrastructure is started and, if the application is
     * still unknown, its default configuration is recorded (retention of
     * {@value modelPref#DEFAULT_MAX_FILE_BY_CHANNEL} archives per channel, logs stored in
     * {@code <root>/<appId>/logFacility}). A configuration already recorded is never overwritten:
     * {@link #savePreferences(String, modelPref, boolean)} is only needed to customise it.
     *
     * @param appId The unique identifier of the module/application (e.g. "dnsUpdater")
     */
    public static void setIdApp(@Nullable String appId) {
        currentAppId = appId;
        ensureReady();

        if (appId != null && !appId.isBlank()) {
            com.projectt48.logFacility.fonction.prefPlace.ensurePrefExists(appId);
        }
    }

    // ==========================================
    // 1. WRITING LOGS (FLUENT & TYPED)
    // ==========================================

    public static void info(String channel, String message) {
        ensureReady();
        logFacility.save(currentAppId, Level.INFO, channel, message);
    }

    public static void warn(String channel, String message) {
        ensureReady();
        logFacility.save(currentAppId, Level.WARNING, channel, message);
    }

    public static void config(String channel, String message) {
        ensureReady();
        logFacility.save(currentAppId, Level.CONFIG, channel, message);
    }

    /**
     * Standard error log
     */
    public static void error(String channel, String message) {
        ensureReady();
        logFacility.save(currentAppId, Level.SEVERE, channel, message);
    }

    /**
     * Critical error log, with automatic capture of the exception's stack trace
     */
    public static void error(String channel, String message, Throwable throwable) {
        ensureReady();
        if (throwable == null) {
            error(channel, message);
            return;
        }

        logFacility.save(currentAppId, Level.SEVERE, channel, withStackTrace(message, throwable));
    }

    private static String withStackTrace(String message, Throwable throwable) {
        // Clean extraction of the stack trace, without blocking
        StringWriter sw = new StringWriter();
        try (PrintWriter pw = new PrintWriter(sw)) {
            throwable.printStackTrace(pw);
        }

        return message + " | Exception: " + throwable.getMessage() + "\n" + sw.toString();
    }

    // ==========================================
    // 2. READING & FILTERING (for UIs / dashboards)
    // ==========================================

    /**
     * Returns the logs of a given channel as a list of objects (records)
     */
    public static List<LogPayload> getLogs(String channel, Level minLevel, String keyword) {
        ensureReady();
        return logFacility.readAndFilterLog(currentAppId, channel, minLevel, keyword);
    }

    /**
     * Returns the whole content of a channel, unfiltered
     */
    public static List<LogPayload> getLogsRaw(String channel) {
        ensureReady();
        return logFacility.readAndFilterLog(currentAppId, channel, null, null);
    }

    /**
     * Triggers the synchronisation and sending of the logs to the remote server
     */
    public static boolean triggerRemoteSync() {
        ensureReady();
        logFacility.sendAndDeleteLogs(currentAppId);
        return true;
    }

    // ==========================================
    // 2 bis. THE SAME, NAMING THE APPLICATION
    // ==========================================
    //
    // setIdApp is one setting for the whole process: the last module to call it receives the logs of all the
    // others. A module that shares its process names itself here instead, and neither reads nor changes it.
    // They have their own names because error(channel, message, null) would otherwise become ambiguous.

    /** {@link #info(String, String)} for a named application, whatever the current one is. */
    public static void infoFor(String appId, String channel, String message) {
        saveFor(appId, Level.INFO, channel, message);
    }

    /** {@link #warn(String, String)} for a named application, whatever the current one is. */
    public static void warnFor(String appId, String channel, String message) {
        saveFor(appId, Level.WARNING, channel, message);
    }

    /** {@link #config(String, String)} for a named application, whatever the current one is. */
    public static void configFor(String appId, String channel, String message) {
        saveFor(appId, Level.CONFIG, channel, message);
    }

    /** {@link #error(String, String)} for a named application, whatever the current one is. */
    public static void errorFor(String appId, String channel, String message) {
        saveFor(appId, Level.SEVERE, channel, message);
    }

    /** {@link #error(String, String, Throwable)} for a named application, whatever the current one is. */
    public static void errorFor(String appId, String channel, String message, @Nullable Throwable throwable) {
        saveFor(appId, Level.SEVERE, channel, throwable == null ? message : withStackTrace(message, throwable));
    }

    /** {@link #getLogs(String, Level, String)} for a named application, whatever the current one is. */
    public static List<LogPayload> getLogsFor(String appId, String channel, @Nullable Level minLevel, @Nullable String keyword) {
        requireAppId(appId);
        ensureReady();
        return logFacility.readAndFilterLog(appId, channel, minLevel, keyword);
    }

    /** {@link #getLogsRaw(String)} for a named application, whatever the current one is. */
    public static List<LogPayload> getLogsRawFor(String appId, String channel) {
        return getLogsFor(appId, channel, null, null);
    }

    private static void saveFor(String appId, Level level, String channel, String message) {
        requireAppId(appId);
        ensureReady();
        logFacility.save(appId, level, channel, message);
    }

    private static void requireAppId(String appId) {
        if (appId == null || appId.isBlank()) {
            throw new IllegalArgumentException("Missing application identifier: use the form without it to log for the current one.");
        }
    }

    // ==========================================
    // 3. PREFERENCES MANAGEMENT (through H2)
    // ==========================================

    /**
     * Records or updates the configuration of a given module (e.g. "dnsUpdater").
     *
     * @param appId     The unique identifier of the module or application
     * @param pref      The preferences record to save
     * @param overwrite If true, overwrites the existing configuration
     */
    public static void savePreferences(String appId, modelPref pref, boolean overwrite) {
        if (pref == null) pref = new modelPref();
        com.projectt48.logFacility.fonction.prefPlace.writePrefCommonLogFacility(appId, pref, overwrite);
    }

    /**
     * Records or updates the global default configuration of the Project-t48 suite.
     *
     * @param pref      The preferences record to save
     * @param overwrite If true, overwrites the existing configuration
     */
    public static void saveDefaultPreferences(modelPref pref, boolean overwrite) {
        if (pref == null) pref = new modelPref();
        com.projectt48.logFacility.fonction.prefPlace.writePrefCommonLogFacility(null, pref, overwrite);
    }

    // ==========================================
    // 4. FILE RETENTION PER CHANNEL
    // ==========================================

    /**
     * Sets the number of archives kept per channel, active file not included.
     * The purge is triggered at each file rotation: the channel's oldest archives
     * beyond this limit are deleted.
     * <p>
     * Default value: {@value modelPref#DEFAULT_MAX_FILE_BY_CHANNEL}.
     * The value 0 disables automatic deletion entirely.
     * <p>
     * Note: if a centralisation URL ({@code urlSending}) is configured, the local purge
     * stays inactive whatever this value, so that no unsent log is lost.
     *
     * @param appId            The identifier of the module concerned (null = global default configuration)
     * @param maxFileByChannel Number of archives to keep per channel, 0 to disable
     */
    public static void setMaxFileByChannel(@Nullable String appId, int maxFileByChannel) {
        ensureReady();
        com.projectt48.logFacility.fonction.prefPlace.writeMaxFileByChannel(appId, maxFileByChannel);
    }

    /**
     * Returns the number of archives kept per channel for the current application
     * ({@value modelPref#DEFAULT_MAX_FILE_BY_CHANNEL} by default, 0 if the purge is disabled).
     */
    public static int getMaxFileByChannel() {
        ensureReady();
        return com.projectt48.logFacility.fonction.prefPlace.readMaxFileByChannel(currentAppId);
    }
}