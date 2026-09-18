package com.projectt48.logFacility;

import com.projectt48.logFacility.fonction.logFacility;
import com.projectt48.logFacility.fonction.pathUtil;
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
 * API d'exposition publique pour le système de Log de Project-t48.
 * Centralise les interactions pour le reste de l'application (Services, Jakarta EE, Vaadin).
 */
public final class LogAPI {


    private static final AtomicBoolean isInitialized = new AtomicBoolean(false);
    private static final AtomicBoolean isBootstrapping = new AtomicBoolean(false);
    private static volatile String currentAppId = null;

private LogAPI(){
    ensureReady();

}

    private static synchronized void initializeAPI() {
        // Si déjà initialisé ou en cours d'initialisation, on ne fait rien
        if (isInitialized.get() || !isBootstrapping.compareAndSet(false, true)) {
            return;
        }

        try {
            System.out.println("[LogAPI] Initialisation de l'infrastructure H2 interne...");

            // try-with-resources obligatoire : une connexion H2 laissée ouverte finit par être
            // récupérée par le GC, et H2 lève alors « The connection was not closed by the
            // application and is garbage collected [90018] » sur la connexion suivante
            // (traces visibles dans system_logs.trace.db).
            try (java.sql.Connection bootConnection = sqlDParam.getConnection()) {
                bootConnection.getMetaData();
            }

            // 2. Tout est OK, on ouvre les vannes du logging dynamique
            pathUtil.setSystemReady();
            isInitialized.set(true);

        } catch (Exception e) {
            System.err.println("[LogAPI] ÉCHEC CRITIQUE du boot H2. Mode dégradé (Fallback) activé : " + e.getMessage());
            // En cas d'erreur (DB corrompue, etc.), on ne bloque pas l'application !
            // L'API reste utilisable mais écrira tout dans le dossier par défaut.
        } finally {
            isBootstrapping.set(false);
        }
    }

    /**
     * Vérificateur à appeler au début de chaque méthode publique de l'API
     */
    private static void ensureReady() {
        if (!isInitialized.get() && !isBootstrapping.get()) {
            initializeAPI();
        }
    }

    /**
     * Récupère l'identifiant de l'application actuellement configuré.
     */
    public static @Nullable String getIdApp() {
        return currentAppId;
    }

    /**
     * Initialise le contexte de l'application pour le système de logs.
     * À appeler une seule fois au démarrage du module (ex: dans le Listener Jakarta EE ou le Main).
     * <p>
     * Cet appel se suffit à lui-même : l'infrastructure H2 est démarrée et, si l'application est
     * encore inconnue, sa configuration par défaut est enregistrée (rétention de
     * {@value modelPref#DEFAULT_MAX_FILE_BY_CHANNEL} archives par canal, logs rangés dans
     * {@code <racine>/<appId>/logFacility}). Une configuration déjà enregistrée n'est jamais écrasée :
     * {@link #savePreferences(String, modelPref, boolean)} n'est nécessaire que pour la personnaliser.
     *
     * @param appId L'identifiant unique du module/application (ex: "dnsUpdater")
     */
    public static void setIdApp(@Nullable String appId) {
        currentAppId = appId;
        ensureReady();

        if (appId != null && !appId.isBlank()) {
            com.projectt48.logFacility.fonction.prefPlace.ensurePrefExists(appId);
        }
    }

    // ==========================================
    // 1. ÉCRITURE DES LOGS (FLUIDE & TYPÉE)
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
     * Log d'erreur standard
     */
    public static void error(String channel, String message) {
        ensureReady();
        logFacility.save(currentAppId, Level.SEVERE, channel, message);
    }

    /**
     * Log d'erreur critique avec capture automatique de la StackTrace de l'exception
     */
    public static void error(String channel, String message, Throwable throwable) {
        ensureReady();
        if (throwable == null) {
            error(channel, message);
            return;
        }

        // Extraction propre de la stacktrace sans bloquer
        StringWriter sw = new StringWriter();
        try (PrintWriter pw = new PrintWriter(sw)) {
            throwable.printStackTrace(pw);
        }

        String fullMessage = message + " | Exception: " + throwable.getMessage() + "\n" + sw.toString();
        logFacility.save(currentAppId, Level.SEVERE, channel, fullMessage);
    }

    // ==========================================
    // 2. LECTURE & FILTRAGE (Pour UI / Dashboards)
    // ==========================================

    /**
     * Récupère les logs d'un canal spécifique sous forme de liste d'objets (Record)
     */
    public static List<LogPayload> getLogs(String channel, Level minLevel, String keyword) {
        ensureReady();
        return logFacility.readAndFilterLog(currentAppId, channel, minLevel, keyword);
    }

    /**
     * Récupère absolument tout le contenu d'un canal sans filtre
     */
    public static List<LogPayload> getLogsRaw(String channel) {
        ensureReady();
        return logFacility.readAndFilterLog(currentAppId, channel, null, null);
    }

    /**
     * Déclenche la synchronisation et l'envoi des logs vers le serveur distant
     */
    public static boolean triggerRemoteSync() {
        ensureReady();
        logFacility.sendAndDeleteLogs(currentAppId);
        return true;
    }

    // ==========================================
    // 3. GESTION DES PRÉFÉRENCES (Via H2)
    // ==========================================

    /**
     * Enregistre ou met à jour la configuration d'un module spécifique (ex: "dnsUpdater").
     *
     * @param appId     L'identifiant unique du module ou de l'application
     * @param pref      Le record de préférences à enregistrer
     * @param overwrite Si true, écrase la configuration existante
     */
    public static void savePreferences(String appId, modelPref pref, boolean overwrite) {
        if (pref == null) pref = new modelPref();
        com.projectt48.logFacility.fonction.prefPlace.writePrefCommonLogFacility(appId, pref, overwrite);
    }

    /**
     * Enregistre ou met à jour la configuration globale par défaut de la suite Project-t48.
     *
     * @param pref      Le record de préférences à enregistrer
     * @param overwrite Si true, écrase la configuration existante
     */
    public static void saveDefaultPreferences(modelPref pref, boolean overwrite) {
        if (pref == null) pref = new modelPref();
        com.projectt48.logFacility.fonction.prefPlace.writePrefCommonLogFacility(null, pref, overwrite);
    }

    // ==========================================
    // 4. RÉTENTION DES FICHIERS PAR CANAL
    // ==========================================

    /**
     * Définit le nombre d'archives conservées par canal (channel), fichier actif non compris.
     * La purge est déclenchée à chaque rotation de fichier : les archives les plus anciennes
     * du canal au-delà de cette limite sont supprimées.
     * <p>
     * Valeur par défaut : {@value modelPref#DEFAULT_MAX_FILE_BY_CHANNEL}.
     * La valeur 0 désactive complètement la suppression automatique.
     * <p>
     * Note : si une URL de centralisation ({@code urlSending}) est configurée, la purge locale
     * reste inactive quelle que soit cette valeur, afin de ne pas perdre de logs non envoyés.
     *
     * @param appId            L'identifiant du module concerné (null = configuration globale par défaut)
     * @param maxFileByChannel Nombre d'archives à conserver par canal, 0 pour désactiver
     */
    public static void setMaxFileByChannel(@Nullable String appId, int maxFileByChannel) {
        ensureReady();
        com.projectt48.logFacility.fonction.prefPlace.writeMaxFileByChannel(appId, maxFileByChannel);
    }

    /**
     * Retourne le nombre d'archives conservées par canal pour l'application courante
     * ({@value modelPref#DEFAULT_MAX_FILE_BY_CHANNEL} par défaut, 0 si la purge est désactivée).
     */
    public static int getMaxFileByChannel() {
        ensureReady();
        return com.projectt48.logFacility.fonction.prefPlace.readMaxFileByChannel(currentAppId);
    }
}