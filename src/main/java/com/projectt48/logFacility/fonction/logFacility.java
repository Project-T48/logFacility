package com.projectt48.logFacility.fonction;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.projectt48.logFacility.enums.enumLength;
import com.projectt48.logFacility.model.LogPayload;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.logging.*;
import java.util.regex.Pattern;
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
     * One send at a time. Distinct from {@link #LOCK}, so that a slow server never blocks the writes;
     * always taken before it.
     */
    private static final Object SEND_LOCK = new Object();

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
     * the channel's most recent file that has room left and that no other program holds is resumed,
     * otherwise a new prefix is made. Two programs sharing a channel thus each write to their own file.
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

        if (files != null) {
            // Most recent first
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());

            for (File file : files) {
                String fileName = file.getName();
                // A .log.N is never resumed: its name does not give a prefix
                if (fileName.endsWith(baseName) && file.length() < MAX_FILE_SIZE && !isInUse(file)) {
                    prefix = fileName.substring(0, PREFIX_LENGTH);
                    break;
                }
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
     * The exact prefix length is essential: a plain {@code endsWith(baseName)} would take
     * the files of the channel {@code monTest} for those of the channel {@code test}.
     * <p>
     * The {@code .log.N} files are included: {@link FileHandler} silently creates them when the
     * {@code .log} is already held by another program. Their {@code .lck} are not.
     *
     * @return the channel's files, or {@code null} if the folder does not exist
     */
    private static File @Nullable [] listChannelFiles(File dir, String baseName) {
        if (!dir.isDirectory()) return null;
        Pattern own = Pattern.compile(".{" + PREFIX_LENGTH + "}" + Pattern.quote(baseName) + "(\\.\\d+)?");
        return dir.listFiles((d, name) -> own.matcher(name).matches());
    }

    /**
     * Whether this JVM is writing to this file, or to its {@code .log.N} variant.
     * To be called under {@link #LOCK}.
     */
    private static boolean isOpenHere(File file) {
        return mapLogger.containsKey(file.getPath().replaceFirst("(\\.log)\\.\\d+$", "$1"));
    }

    /**
     * Whether a program, this one included, is writing to this file. To be called under {@link #LOCK}.
     */
    private static boolean isInUse(File file) {
        return isOpenHere(file) || fileClaim.isHeld(file);
    }

    /**
     * Whether the file has reached the size limit. The {@code .log.1} counts as well: two programs starting
     * at the very same moment may still pick the same file, and one of them then writes there.
     */
    private static boolean isFull(String logPath) {
        return new File(logPath).length() >= MAX_FILE_SIZE
                || new File(logPath + ".1").length() >= MAX_FILE_SIZE;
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

                if (isFull(logPath)) {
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
     * writes that follow. A channel therefore holds at most N archives + 1 active file per program
     * writing to it: a file another program holds is neither counted nor deleted.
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
            if (files == null) return;

            files = Arrays.stream(files).filter(file -> !isInUse(file)).toArray(File[]::new);
            if (files.length <= maxFiles) return;

            // Sorted oldest to newest: deletion always starts with the oldest
            Arrays.sort(files, Comparator.comparingLong(File::lastModified));

            int obsoleteCount = files.length - maxFiles;
            for (int i = 0; i < obsoleteCount; i++) {
                File obsolete = files[i];
                // Closing the claim also deletes a possible leftover lock (file.log.lck)
                try (fileClaim claim = fileClaim.tryClaim(obsolete)) {
                    if (claim == null) continue; // Taken by another program in the meantime

                    if (obsolete.delete()) {
                        System.out.println("[LogFacility] Purge du canal (" + baseName + ") : suppression de " + obsolete.getName());
                    } else if (obsolete.exists()) {
                        System.err.println("[LogFacility] Impossible de supprimer le fichier de log " + obsolete.getName()
                                + " (fichier encore ouvert ?)");
                    }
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

    /**
     * Sends to the server the files of the channels this program writes to, then deletes them.
     * <p>
     * A file is deleted only once the server has accepted it: after a failure it stays on disk
     * and is sent again next time. The files another program is writing to are left alone.
     */
    public static void sendAndDeleteLogs(@Nullable String idApp) {
        // Without a URL nothing can be sent: the logs stay under the local purge
        if (!prefPlace.isRemoteSendingConfigured(idApp)) return;

        final String appPrefixKey = (idApp == null ? "" : idApp) + '|';

        synchronized (SEND_LOCK) {
            final List<File> toSend = new ArrayList<>();

            synchronized (LOCK) {
                final File directory = new File(pathUtil.getPath(idApp, ""));

                // Only this application's channels switch to a new file:
                // the previous ones go to the server. No purge here, they are deleted once sent.
                for (Map.Entry<String, String> entry : channelPrefix.entrySet()) {
                    if (!entry.getKey().startsWith(appPrefixKey)) continue;

                    String baseName = entry.getKey().substring(appPrefixKey.length());

                    closeHandlers(mapLogger.remove(pathUtil.getPath(idApp, entry.getValue() + baseName)));
                    entry.setValue(fonctionIdUtil.generate(enumLength.idShort));

                    // The whole channel, not just the file closed above: a previous send may have failed
                    File[] files = listChannelFiles(directory, baseName);
                    if (files == null) continue;
                    for (File file : files) {
                        if (!isOpenHere(file)) toSend.add(file);
                    }
                }
            }

            // Oldest first, so that the server receives them in order
            toSend.sort(Comparator.comparingLong(File::lastModified));

            for (File file : toSend) {
                if (!sendAndDeleteFile(file)) break;
            }
        }
    }

    /**
     * Sends one file, and deletes it if the server has accepted it.
     *
     * @return {@code false} if the server is unreachable or silent: trying the next files is then pointless
     */
    private static boolean sendAndDeleteFile(File file) {
        try (fileClaim claim = fileClaim.tryClaim(file)) {
            if (claim == null) return true; // Another program is writing to it or sending it
            if (file.length() == 0) return true;

            byte[] bytes = Files.readAllBytes(file.toPath());

            fonctionMultipartUtil multipart = new fonctionMultipartUtil(StandardCharsets.UTF_8);
            multipart.addFormField("dir", "ResourceLog/");
            multipart.addFilePart("file", file.getName(), bytes);
            multipart.finish(); // Throws unless the server answers 200

            if (!file.delete()) {
                System.err.println("[LogFacility] Log " + file.getName()
                        + " envoyé, mais impossible à supprimer : il sera renvoyé.");
            }
        } catch (ConnectException | SocketTimeoutException | UnknownHostException e) {
            System.err.println("[LogFacility] Serveur de logs injoignable, fichiers conservés : " + e.getMessage());
            return false;
        } catch (Exception e) {
            System.err.println("[LogFacility] Échec de l'envoi du log " + file.getName()
                    + ", fichier conservé : " + e.getMessage());
        }
        return true;
    }

    /**
     * Reads a channel in full, all its files together, in chronological order.
     * Several programs may write to it at once, each to its own file: the lines are therefore
     * sorted by date, not merely file by file.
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

        // Stable sort: lines with the same date keep the order they were written in
        if (files.length > 1) result.sort(Comparator.comparing(logFacility::instantOf));
        return result;
    }

    /**
     * A line's date, or the earliest possible one if it is missing or unreadable
     */
    private static Instant instantOf(LogPayload payload) {
        try {
            return payload.timestamp() == null ? Instant.MIN : Instant.parse(payload.timestamp());
        } catch (DateTimeException e) {
            return Instant.MIN;
        }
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