package com.projectt48.logFacility.model;

import com.projectt48.logFacility.fonction.cleanLog;
import jakarta.annotation.Nonnull;

import java.io.File;
import java.io.Serializable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Immutable configuration of the log preferences for Project-t48.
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
     * Number of archives kept per channel when no value is configured.
     * The file being written is never counted in this quota.
     */
    public static final int DEFAULT_MAX_FILE_BY_CHANNEL = 5;

    /**
     * Value disabling the automatic purge: no archive is deleted on rotation.
     */
    public static final int UNLIMITED_FILE_BY_CHANNEL = 0;

    public modelPref {
        // A negative value makes no sense: it is brought back to "disabled"
        if (maxFileByChannel < 0) maxFileByChannel = UNLIMITED_FILE_BY_CHANNEL;
    }

    /**
     * Alternative constructor with the historical default values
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
     * Compatibility constructor: applies the default retention ({@value #DEFAULT_MAX_FILE_BY_CHANNEL} files per channel)
     */
    public modelPref(String dirSave, String dirSend, String urlSending, ScheduledExecutorService service) {
        this(dirSave, dirSend, urlSending, DEFAULT_MAX_FILE_BY_CHANNEL, service);
    }

    /**
     * Returns a copy of the configuration with a new storage folder
     */
    public modelPref withDirSave(String dirSave) {
        return new modelPref(dirSave, dirSend, urlSending, maxFileByChannel, service);
    }

    /**
     * Returns a copy of the configuration with a new per-channel retention
     *
     * @param maxFileByChannel number of archives kept per channel, active file excluded (0 = purge disabled)
     */
    public modelPref withMaxFileByChannel(int maxFileByChannel) {
        return new modelPref(dirSave, dirSend, urlSending, maxFileByChannel, service);
    }

    /**
     * Whether the automatic deletion of old files is active
     */
    public boolean isCleanupEnabled() {
        return maxFileByChannel > UNLIMITED_FILE_BY_CHANNEL;
    }

    /**
     * Starts the scheduled thread if the centralisation URL is configured
     */
    public void initialiseService(long initialDelay, long period, @Nonnull TimeUnit unit) {
        if (urlSending != null && !urlSending.isEmpty()) {
            this.service.scheduleAtFixedRate(new cleanLog(), initialDelay, period, unit);
        }
    }

    /**
     * Returns the User-Agent formatted for HTTP requests
     */
    public String getHeaderSending() {
        return HEADER_SENDING + " " + VERSION;
    }
}
