package com.projectt48.logFacility.fonction;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.projectt48.logFacility.enums.enumLength;
import com.projectt48.logFacility.model.LogPayload;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.logging.*;
import java.util.stream.Stream;

public class logFacility {

    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024; // Limit set to 10 MB

    /** Length of the prefix placed before the channel name (e.g. {@code aB3xY} + {@code test.log}) */
    private static final int PREFIX_LENGTH = enumLength.idShort.getValue();

    /**
     * Current file prefix, per channel ({@code test.log} -> {@code aB3xY}).
     * Each channel has its own rotation cycle: one channel overflowing
     * no longer creates a new file for all the others.
     */
    private static final ConcurrentHashMap<String, String> channelPrefix = new ConcurrentHashMap<>();

    private static final ConcurrentHashMap<String, Logger> mapLogger = new ConcurrentHashMap<>();
    private static final BlockingQueue<LogEvent> logQueue = new LinkedBlockingQueue<>();
    private static final StackWalker stackWalker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    // Single lock, synchronising prefix creation, rotation and concurrent access
    private static final Object LOCK = new Object();

    /**
     * Time left to the worker to finish the write in progress when the JVM stops
     */
    private static final long SHUTDOWN_JOIN_TIMEOUT_MS = 5_000;

    static {
        final Thread workerThread = new Thread(logFacility::processLogQueue);
        workerThread.setName("ProjectT48-LogWorker");
        workerThread.setDaemon(true);
        workerThread.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // The worker must be stopped BEFORE the queue is drained: two threads writing
            // at once would trigger concurrent rotations (duplicated files).
            workerThread.interrupt();
            try {
                workerThread.join(SHUTDOWN_JOIN_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            LogEvent event;
            while ((event = logQueue.poll()) != null) {
                writeToLogFile(event);
            }

            // Releases the file locks (.lck) left by the FileHandlers
            synchronized (LOCK) {
                closeAllHandlers();
                mapLogger.clear();
            }
        }, "ProjectT48-LogShutdown"));
    }

    /**
     * Returns the channel's current prefix, resolved at first use:
     * the channel's last file is resumed if it is not full, otherwise a new prefix is made.
     * To be called under {@link #LOCK}.
     *
     * @param baseName the channel's file name, {@code .log} suffix included
     */
    private static String resolvePrefix(@Nullable String idApp, String baseName) {
        String channelKey = channelKey(idApp, baseName);

        String known = channelPrefix.get(channelKey);
        if (known != null) return known;

        String prefix = null;
        File[] files = listChannelFiles(new File(pathUtil.getPath(idApp, "")), baseName);

        if (files != null && files.length > 0) {
            // Most recent first: writing resumes in the last file if there is room left
            Arrays.sort(files, (f1, f2) -> Long.compare(f2.lastModified(), f1.lastModified()));
            File latestFile = files[0];

            if (latestFile.length() < MAX_FILE_SIZE) {
                String fileName = latestFile.getName();
                prefix = fileName.substring(0, fileName.length() - baseName.length());
            }
        }

        if (prefix == null) prefix = fonctionIdUtil.generate(enumLength.idShort);

        channelPrefix.put(channelKey, prefix);
        return prefix;
    }

    /**
     * A channel's key: the application's identifier is part of it.
     * <p>
     * Without it, two modules using the same channel name (for instance {@code demarrage})
     * shared the same prefix and the same logger, and the second wrote to the first one's file.
     */
    private static String channelKey(@Nullable String idApp, String baseName) {
        return (idApp == null ? "" : idApp) + '|' + baseName;
    }

    /**
     * Lists the files belonging to one channel, and to it alone.
     * <p>
     * The length test is essential: a plain {@code endsWith(baseName)} would take
     * the files of the channel {@code monTest} for those of the channel {@code test}.
     *
     * @return the channel's files, or {@code null} if the folder does not exist
     */
    private static File @Nullable [] listChannelFiles(File dir, String baseName) {
        if (!dir.isDirectory()) return null;
        return dir.listFiles((d, name) ->
                name.length() == PREFIX_LENGTH + baseName.length() && name.endsWith(baseName));
    }

    private static void processLogQueue() {
        while (true) {
            try {
                LogEvent event = logQueue.take();
                writeToLogFile(event);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                System.err.println("[LogFacility] Erreur critique dans le worker : " + e.getMessage());
            }
        }
    }

    private static void writeToLogFile(LogEvent event) {
        // Size test, rotation and write form one indivisible whole: without this lock,
        // two threads (worker + shutdown hook) may see the same overflow and
        // each trigger a rotation, creating two files for a single overflow.
        synchronized (LOCK) {
            try {
                String baseName = event.nameFile();
                if (!baseName.endsWith(".log")) baseName += ".log";

                String prefix = resolvePrefix(event.idApp(), baseName);
                String logPath = pathUtil.getPath(event.idApp(), prefix + baseName);
                File logFile = new File(logPath);

                if (logFile.exists() && logFile.length() >= MAX_FILE_SIZE) {
                    System.out.println("[LogFacility] Limite de taille atteinte (" + (MAX_FILE_SIZE / 1024 / 1024)
                            + "Mo) sur le canal " + baseName + ". Rotation du fichier...");
                    prefix = rotateChannel(event.idApp(), baseName);
                    logPath = pathUtil.getPath(event.idApp(), prefix + baseName);
                }

                Logger logger = getLogger(logPath);

                LogRecord record = new LogRecord(event.level(), event.data());
                record.setSourceClassName(event.className());
                record.setSourceMethodName(event.methodName());
                record.setInstant(Instant.ofEpochMilli(event.timestamp()));
                logger.log(record);

            } catch (Exception e) {
                System.err.println("[LogFacility] Erreur d'écriture log : " + e.getMessage());
            }
        }
    }

    /**
     * Closes a channel's current file, gives the channel a new prefix and purges its archives.
     * The other channels keep writing, unaffected.
     *
     * @param idApp    application concerned (to find the folder and the preferences)
     * @param baseName the channel's file name ({@code xxx.log})
     * @return the channel's new prefix
     */
    private static String rotateChannel(@Nullable String idApp, String baseName) {
        synchronized (LOCK) {
            String channelKey = channelKey(idApp, baseName);

            String oldPrefix = channelPrefix.get(channelKey);
            if (oldPrefix != null) {
                closeHandlers(mapLogger.remove(pathUtil.getPath(idApp, oldPrefix + baseName)));
            }

            String newPrefix = fonctionIdUtil.generate(enumLength.idShort);
            channelPrefix.put(channelKey, newPrefix);

            // The handler is closed: the archive is no longer locked, the purge can run
            cleanOldChannelFiles(idApp, baseName);
            return newPrefix;
        }
    }

    /**
     * Closes every open handler, all channels together
     * (releases the files and their {@code .lck} locks). To be called under {@link #LOCK}.
     */
    private static void closeAllHandlers() {
        for (Logger logger : mapLogger.values()) {
            closeHandlers(logger);
        }
    }

    /**
     * Closes a logger's handlers, tolerating a file that fails to close
     */
    private static void closeHandlers(@Nullable Logger logger) {
        if (logger == null) return;
        for (Handler handler : logger.getHandlers()) {
            try {
                handler.close();
            } catch (Exception e) {
                System.err.println("[LogFacility] Fermeture de handler impossible : " + e.getMessage());
            }
        }
    }

    /**
     * Deletes a channel's oldest archives so as to keep only the last N,
     * N being set by the {@code maxFileByChannel} preference (0 = deletion disabled).
     * <p>
     * The purge is triggered right after the new prefix is generated: only the archives
     * (files already closed) count towards the quota, not the file about to be created for the
     * writes that follow. A channel therefore holds at most N archives + 1 active file.
     * <p>
     * The purge is always neutralised when a centralisation URL is configured:
     * in that mode, the files belong to the send/delete cycle of
     * {@link #sendAndDeleteLogs(String)}, and deleting them locally would lose logs.
     *
     * @param baseName the channel's file name, a suffix common to all its rotations (e.g. {@code test.log})
     */
    private static void cleanOldChannelFiles(@Nullable String idApp, String baseName) {
        try {
            int maxFiles = prefPlace.readMaxFileByChannel(idApp);
            if (maxFiles <= 0) return; // 0 = purge disabled

            if (prefPlace.isRemoteSendingConfigured(idApp)) {
                System.out.println("[LogFacility] Purge ignorée (" + baseName + ") : centralisation distante active, "
                        + "les fichiers seront supprimés après envoi.");
                return;
            }

            File[] files = listChannelFiles(new File(pathUtil.getPath(idApp, "")), baseName);
            if (files == null || files.length <= maxFiles) return;

            // Sorted oldest to newest: deletion always starts with the oldest
            Arrays.sort(files, Comparator.comparingLong(File::lastModified));

            int obsoleteCount = files.length - maxFiles;
            for (int i = 0; i < obsoleteCount; i++) {
                File obsolete = files[i];
                if (obsolete.delete()) {
                    // Possible leftover lock from a FileHandler (file.log.lck)
                    File lock = new File(obsolete.getPath() + ".lck");
                    if (lock.exists()) lock.delete();
                    System.out.println("[LogFacility] Purge du canal (" + baseName + ") : suppression de " + obsolete.getName());
                } else {
                    System.err.println("[LogFacility] Impossible de supprimer le fichier de log " + obsolete.getName()
                            + " (fichier encore ouvert ?)");
                }
            }
        } catch (Exception e) {
            System.err.println("[LogFacility] Échec de la purge des anciens logs : " + e.getMessage());
        }
    }

    public static void save(@Nullable String idApp, Level level, String nameFile, String data) {
        long timestamp = System.currentTimeMillis();

        String[] callerInfo = stackWalker.walk(frames -> frames
                .filter(f -> !f.getClassName().startsWith("com.projectt48.logFacility"))
                .findFirst()
                .map(f -> new String[]{f.getClassName(), f.getMethodName()})
                .orElse(new String[]{"unknown", "unknown"}));

        logQueue.offer(new LogEvent(idApp, level, nameFile, data, callerInfo[0], callerInfo[1], timestamp));
    }

    /**
     * @param key the channel's full file name, prefix included (e.g. {@code aB3xYtest.log})
     */
    /**
     * @param key absolute path of the log file: it identifies the logger uniquely,
     *            including when two applications use the same channel name
     */
    private static Logger getLogger(String key) throws IOException {
        Logger logger = mapLogger.get(key);
        if (logger != null) return logger;

        synchronized (LOCK) {
            logger = mapLogger.get(key);
            if (logger == null) {
                Path logPath = Paths.get(key);

                if (!Files.exists(logPath.getParent())) {
                    Files.createDirectories(logPath.getParent());
                }

                logger = Logger.getAnonymousLogger();
                logger.setUseParentHandlers(false);
                logger.setLevel(Level.ALL);

                FileHandler fileHandler = new FileHandler(logPath.toString(), true);
                fileHandler.setFormatter(new LogFormat());
                fileHandler.setFilter(new LogFilter());

                logger.addHandler(fileHandler);
                logger.addHandler(new LogHandler());

                mapLogger.put(key, logger);
            }
            return logger;
        }
    }

    public static void sendAndDeleteLogs(@Nullable String idApp) {
        final Set<String> oldPrefixes = new HashSet<>();
        final String appPrefixKey = (idApp == null ? "" : idApp) + '|';

        synchronized (LOCK) {
            // Only this application's channels switch to a new file:
            // the previous ones go to the server. No purge here, they are deleted once sent.
            for (Map.Entry<String, String> entry : channelPrefix.entrySet()) {
                if (!entry.getKey().startsWith(appPrefixKey)) continue;

                String baseName = entry.getKey().substring(appPrefixKey.length());
                oldPrefixes.add(entry.getValue());

                closeHandlers(mapLogger.remove(pathUtil.getPath(idApp, entry.getValue() + baseName)));
                entry.setValue(fonctionIdUtil.generate(enumLength.idShort));
            }

            if (oldPrefixes.isEmpty()) return;
        }

        final File directory = new File(pathUtil.getPath(idApp, ""));
        if (!directory.exists()) return;

        final File[] listFiles = directory.listFiles();
        if (listFiles == null) return;

        String param = "ResourceLog/";

        for (File listFile : listFiles) {
            if (matchesAnyPrefix(listFile.getName(), oldPrefixes) && listFile.exists() && listFile.length() > 0) {
                try {
                    byte[] bytes = Files.readAllBytes(listFile.toPath());

                    if (listFile.delete() && listFile.getName().endsWith(".log")) {
                        fonctionMultipartUtil multipart = new fonctionMultipartUtil(StandardCharsets.UTF_8);
                        multipart.addFormField("dir", param);
                        multipart.addFilePart("file", listFile.getName(), bytes);
                        multipart.finish();
                    }
                } catch (Exception e) {
                    System.err.println("[LogFacility] Échec de l'envoi/suppression du log " + listFile.getName() + " : " + e.getMessage());
                }
            }
        }
    }

    /**
     * Whether a file name matches one of the given channel prefixes
     */
    private static boolean matchesAnyPrefix(String fileName, Set<String> prefixes) {
        for (String prefix : prefixes) {
            if (fileName.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * Reads a channel in full: all its archives, then its active file,
     * in the chronological order of the rotations.
     * <p>
     * A channel's files carry a rotation prefix ({@code aB3xYtest.log}): simply opening
     * {@code test.log} never returned anything, as no such name exists on disk.
     * <p>
     * Lines still waiting in the write queue are not visible here.
     */
    public static List<LogPayload> readAndFilterLog(@Nullable String idApp, String nameFile, Level minLevel, String messageKeyword) {
        List<LogPayload> result = new ArrayList<>();

        String baseName = nameFile.endsWith(".log") ? nameFile : nameFile + ".log";

        File[] files = listChannelFiles(new File(pathUtil.getPath(idApp, "")), baseName);
        if (files == null || files.length == 0) return result;

        // Oldest to newest: reading follows the order of the rotations
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));

        Gson gson = new Gson();
        for (File file : files) {
            appendFilteredLines(file.toPath(), gson, minLevel, messageKeyword, result);
        }
        return result;
    }

    /**
     * Adds to the result the lines of a file that satisfy the requested filters
     */
    private static void appendFilteredLines(Path logPath, Gson gson, Level minLevel, String messageKeyword, List<LogPayload> result) {
        try (Stream<String> lines = Files.lines(logPath, StandardCharsets.UTF_8)) {
            lines.forEach(line -> {
                try {
                    LogPayload payload = gson.fromJson(line, LogPayload.class);
                    if (minLevel != null) {
                        Level payloadLevel = Level.parse(payload.level());
                        if (payloadLevel.intValue() < minLevel.intValue()) return;
                    }
                    if (messageKeyword != null && !messageKeyword.isBlank()) {
                        if (!payload.message().toLowerCase().contains(messageKeyword.toLowerCase())) return;
                    }
                    result.add(payload);
                } catch (Exception e) {
                    System.err.println("[LogFacility] Ligne ignorée (JSON invalide) : " + e.getMessage());
                }
            });
        } catch (IOException e) {
            System.err.println("[LogFacility] Erreur lors de la lecture du fichier de log "
                    + logPath.getFileName() + " : " + e.getMessage());
        }
    }

    public static void displayLogs(@Nullable String idApp, String nameFile, Level minLevel, String messageKeyword) {
        List<LogPayload> logs = readAndFilterLog(idApp, nameFile, minLevel, messageKeyword);
        System.out.println("--- AFFICHAGE DES LOGS (" + nameFile + ") ---");

        if (logs.isEmpty()) {
            System.out.println("Aucun log ne correspond aux critères.");
            return;
        }

        for (LogPayload log : logs) {
            System.out.printf("[%s] %s | %s.%s() -> %s%n",
                    log.timestamp(), log.level(), log.className(), log.methodName(), log.message());
        }
        System.out.println("----------------------------------------");
    }

    private record LogEvent(String idApp, Level level, String nameFile, String data, String className, String methodName, long timestamp) {}

    static class LogFilter implements Filter {
        @Override
        public boolean isLoggable(LogRecord log) {
            return log.getLevel().intValue() > Level.CONFIG.intValue();
        }
    }

    static class LogFormat extends Formatter {
        private static final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

        @Override
        public String format(LogRecord record) {
            LogPayload payload = new LogPayload(
                    Instant.ofEpochMilli(record.getMillis()).toString(),
                    record.getLevel().getName(),
                    record.getSourceClassName() != null ? record.getSourceClassName() : "unknown",
                    record.getSourceMethodName() != null ? record.getSourceMethodName() : "unknown",
                    record.getMessage() != null ? record.getMessage() : ""
            );
            return gson.toJson(payload) + "\n";
        }
    }

    static class LogHandler extends StreamHandler {
        @Override
        public void publish(LogRecord record) { super.publish(record); }
        @Override
        public void flush() { super.flush(); }
        @Override
        public void close() throws SecurityException { super.close(); }
    }
}