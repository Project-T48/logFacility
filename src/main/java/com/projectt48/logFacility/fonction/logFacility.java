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

    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024; // Limite fixée à 10 Mo

    /** Longueur du préfixe placé devant le nom de canal (ex: {@code aB3xY} + {@code test.log}) */
    private static final int PREFIX_LENGTH = enumLength.idShort.getValue();

    /**
     * Préfixe de fichier courant, par canal ({@code test.log} -> {@code aB3xY}).
     * Chaque canal possède son propre cycle de rotation : le débordement d'un canal
     * n'entraîne plus la création d'un nouveau fichier pour tous les autres.
     */
    private static final ConcurrentHashMap<String, String> channelPrefix = new ConcurrentHashMap<>();

    private static final ConcurrentHashMap<String, Logger> mapLogger = new ConcurrentHashMap<>();
    private static final BlockingQueue<LogEvent> logQueue = new LinkedBlockingQueue<>();
    private static final StackWalker stackWalker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    // Verrou unique pour synchroniser la création de préfixe, la rotation et l'accès concurrent
    private static final Object LOCK = new Object();

    /**
     * Délai laissé au worker pour terminer l'écriture en cours lors de l'arrêt de la JVM
     */
    private static final long SHUTDOWN_JOIN_TIMEOUT_MS = 5_000;

    static {
        final Thread workerThread = new Thread(logFacility::processLogQueue);
        workerThread.setName("ProjectT48-LogWorker");
        workerThread.setDaemon(true);
        workerThread.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // Le worker doit être arrêté AVANT de vider la file : deux threads écrivant
            // simultanément déclencheraient des rotations concurrentes (fichiers dupliqués).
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

            // Libération des verrous de fichiers (.lck) laissés par les FileHandler
            synchronized (LOCK) {
                closeAllHandlers();
                mapLogger.clear();
            }
        }, "ProjectT48-LogShutdown"));
    }

    /**
     * Retourne le préfixe courant du canal, résolu au premier usage :
     * reprise du dernier fichier du canal s'il n'est pas plein, sinon nouveau préfixe.
     * À appeler sous {@link #LOCK}.
     *
     * @param baseName nom de fichier du canal, suffixe {@code .log} inclus
     */
    private static String resolvePrefix(@Nullable String idApp, String baseName) {
        String channelKey = channelKey(idApp, baseName);

        String known = channelPrefix.get(channelKey);
        if (known != null) return known;

        String prefix = null;
        File[] files = listChannelFiles(new File(pathUtil.getPath(idApp, "")), baseName);

        if (files != null && files.length > 0) {
            // Le plus récent d'abord : on reprend l'écriture dans le dernier fichier s'il reste de la place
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
     * Clé d'un canal : l'identifiant de l'application en fait partie.
     * <p>
     * Sans lui, deux modules utilisant le même nom de canal (par exemple {@code demarrage})
     * partageaient le même préfixe et le même logger, et le second écrivait dans le fichier du premier.
     */
    private static String channelKey(@Nullable String idApp, String baseName) {
        return (idApp == null ? "" : idApp) + '|' + baseName;
    }

    /**
     * Liste les fichiers appartenant à un canal, et à lui seul.
     * <p>
     * Le test de longueur est indispensable : un simple {@code endsWith(baseName)} ferait
     * passer les fichiers du canal {@code monTest} pour ceux du canal {@code test}.
     *
     * @return les fichiers du canal, ou {@code null} si le dossier n'existe pas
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
        // Test de taille, rotation et écriture forment un tout indivisible : sans ce verrou,
        // deux threads (worker + hook d'arrêt) peuvent constater le même dépassement et
        // déclencher chacun une rotation, créant deux fichiers pour un seul dépassement.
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
     * Clôt le fichier courant d'un canal, lui attribue un nouveau préfixe et purge ses archives.
     * Les autres canaux poursuivent leur écriture sans être impactés.
     *
     * @param idApp    application concernée (pour retrouver le dossier et les préférences)
     * @param baseName nom de fichier du canal ({@code xxx.log})
     * @return le nouveau préfixe du canal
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

            // Le handler est fermé : l'archive n'est plus verrouillée, on peut purger
            cleanOldChannelFiles(idApp, baseName);
            return newPrefix;
        }
    }

    /**
     * Ferme tous les handlers ouverts, tous canaux confondus
     * (libère les fichiers et leurs verrous {@code .lck}). À appeler sous {@link #LOCK}.
     */
    private static void closeAllHandlers() {
        for (Logger logger : mapLogger.values()) {
            closeHandlers(logger);
        }
    }

    /**
     * Ferme les handlers d'un logger, en tolérant l'échec de fermeture d'un fichier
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
     * Supprime les archives les plus anciennes d'un canal pour n'en conserver que les N dernières,
     * N étant défini par la préférence {@code maxFileByChannel} (0 = suppression désactivée).
     * <p>
     * La purge est déclenchée juste après la génération du nouveau préfixe : seules les archives
     * (fichiers déjà fermés) entrent dans le quota, le fichier qui va être créé pour la suite
     * de l'écriture n'est pas décompté. Un canal contient donc au plus N archives + 1 fichier actif.
     * <p>
     * La purge est systématiquement neutralisée lorsqu'une URL de centralisation est configurée :
     * dans ce mode, les fichiers appartiennent au cycle envoi/suppression de
     * {@link #sendAndDeleteLogs(String)} et les supprimer localement entraînerait une perte de logs.
     *
     * @param baseName nom de fichier du canal, suffixe commun à toutes ses rotations (ex: {@code test.log})
     */
    private static void cleanOldChannelFiles(@Nullable String idApp, String baseName) {
        try {
            int maxFiles = prefPlace.readMaxFileByChannel(idApp);
            if (maxFiles <= 0) return; // 0 = purge désactivée

            if (prefPlace.isRemoteSendingConfigured(idApp)) {
                System.out.println("[LogFacility] Purge ignorée (" + baseName + ") : centralisation distante active, "
                        + "les fichiers seront supprimés après envoi.");
                return;
            }

            File[] files = listChannelFiles(new File(pathUtil.getPath(idApp, "")), baseName);
            if (files == null || files.length <= maxFiles) return;

            // Tri du plus ancien au plus récent : la suppression commence toujours par le plus ancien
            Arrays.sort(files, Comparator.comparingLong(File::lastModified));

            int obsoleteCount = files.length - maxFiles;
            for (int i = 0; i < obsoleteCount; i++) {
                File obsolete = files[i];
                if (obsolete.delete()) {
                    // Verrou résiduel éventuel laissé par un FileHandler (fichier.log.lck)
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
     * @param key nom de fichier complet du canal, préfixe compris (ex: {@code aB3xYtest.log})
     */
    /**
     * @param key chemin absolu du fichier de log : il identifie le logger de façon unique,
     *            y compris lorsque deux applications utilisent le même nom de canal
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
            // Seuls les canaux de cette application basculent sur un nouveau fichier :
            // les précédents partent au serveur. Pas de purge ici, ils sont supprimés après envoi.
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
     * Indique si un nom de fichier correspond à l'un des préfixes de canal fournis
     */
    private static boolean matchesAnyPrefix(String fileName, Set<String> prefixes) {
        for (String prefix : prefixes) {
            if (fileName.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * Lit un canal dans son intégralité : toutes ses archives puis son fichier actif,
     * dans l'ordre chronologique des rotations.
     * <p>
     * Les fichiers d'un canal portent un préfixe de rotation ({@code aB3xYtest.log}) : ouvrir
     * simplement {@code test.log} ne renvoyait jamais rien, ce nom n'existant pas sur le disque.
     * <p>
     * Les lignes encore en file d'attente d'écriture ne sont pas visibles ici.
     */
    public static List<LogPayload> readAndFilterLog(@Nullable String idApp, String nameFile, Level minLevel, String messageKeyword) {
        List<LogPayload> result = new ArrayList<>();

        String baseName = nameFile.endsWith(".log") ? nameFile : nameFile + ".log";

        File[] files = listChannelFiles(new File(pathUtil.getPath(idApp, "")), baseName);
        if (files == null || files.length == 0) return result;

        // Du plus ancien au plus récent : la lecture suit l'ordre des rotations
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));

        Gson gson = new Gson();
        for (File file : files) {
            appendFilteredLines(file.toPath(), gson, minLevel, messageKeyword, result);
        }
        return result;
    }

    /**
     * Ajoute au résultat les lignes d'un fichier qui satisfont les filtres demandés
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