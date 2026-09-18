package com.projectt48.logFacility.model;

import com.projectt48.logFacility.fonction.cleanLog;
import jakarta.annotation.Nonnull;

import java.io.File;
import java.io.Serializable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Configuration immuable des préférences de Log pour Project-t48.
 */
public record modelPref(
        String dirSave,
        String dirSend,
        String urlSending,
        int maxFileByChannel,
        ScheduledExecutorService service
) implements Serializable {

    public static final String VERSION = "1.1";
    public static final String HEADER_SENDING = "logFacility";

    /**
     * Nombre d'archives conservées par canal (channel) lorsqu'aucune valeur n'est configurée.
     * Le fichier en cours d'écriture n'est jamais compté dans ce quota.
     */
    public static final int DEFAULT_MAX_FILE_BY_CHANNEL = 5;

    /**
     * Valeur désactivant la purge automatique : aucune archive n'est supprimée lors de la rotation.
     */
    public static final int UNLIMITED_FILE_BY_CHANNEL = 0;

    public modelPref {
        // Une valeur négative n'a pas de sens : on la ramène à "désactivé"
        if (maxFileByChannel < 0) maxFileByChannel = UNLIMITED_FILE_BY_CHANNEL;
    }

    /**
     * Constructeur alternatif avec les valeurs par défaut historiques
     */
    public modelPref() {
        this(
                "",
                File.separator + ".logFacility" + File.separator,
                "",
                DEFAULT_MAX_FILE_BY_CHANNEL,
                Executors.newSingleThreadScheduledExecutor()
        );
    }

    /**
     * Constructeur de compatibilité : applique la rétention par défaut ({@value #DEFAULT_MAX_FILE_BY_CHANNEL} fichiers par canal)
     */
    public modelPref(String dirSave, String dirSend, String urlSending, ScheduledExecutorService service) {
        this(dirSave, dirSend, urlSending, DEFAULT_MAX_FILE_BY_CHANNEL, service);
    }

    /**
     * Retourne une copie de la configuration avec un nouveau dossier de stockage
     */
    public modelPref withDirSave(String dirSave) {
        return new modelPref(dirSave, dirSend, urlSending, maxFileByChannel, service);
    }

    /**
     * Retourne une copie de la configuration avec une nouvelle rétention par canal
     *
     * @param maxFileByChannel nombre d'archives conservées par canal, hors fichier actif (0 = purge désactivée)
     */
    public modelPref withMaxFileByChannel(int maxFileByChannel) {
        return new modelPref(dirSave, dirSend, urlSending, maxFileByChannel, service);
    }

    /**
     * Indique si la suppression automatique des anciens fichiers est active
     */
    public boolean isCleanupEnabled() {
        return maxFileByChannel > UNLIMITED_FILE_BY_CHANNEL;
    }

    /**
     * Lance le thread planifié si l'URL de centralisation est configurée
     */
    public void initialiseService(long initialDelay, long period, @Nonnull TimeUnit unit) {
        if (urlSending != null && !urlSending.isEmpty()) {
            this.service.scheduleAtFixedRate(new cleanLog(), initialDelay, period, unit);
        }
    }

    /**
     * Retourne le User-Agent formaté pour les requêtes HTTP
     */
    public String getHeaderSending() {
        return HEADER_SENDING + " " + VERSION;
    }
}
