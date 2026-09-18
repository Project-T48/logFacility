package com.projectt48.logFacility.fonction;

import com.google.gson.Gson;
import com.projectt48.logFacility.enums.enumLength;
import com.projectt48.logFacility.model.modelDbCredentials;
import jakarta.annotation.Nonnull;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Type;
import java.nio.file.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static com.projectt48.logFacility.fonction.pathUtil.getPath;


public class utilSave {
    // Utilisation de la nouvelle API Path pour la gestion des chemins
    private static final ConcurrentHashMap<Path, ReentrantReadWriteLock> fileLocks = new ConcurrentHashMap<>();
    private static final Gson GSON = new Gson(); // Réutilisation de l'instance Gson (Thread-safe)

    /**
     * Génère le chemin d'accès au fichier de manière sécurisée et propre.
     */
    private static Path getFilePath(@Nonnull String idApp, String name) {
        return Paths.get(getPath(idApp, name + ".json")).toAbsolutePath().normalize();
    }

    /**
     * Récupère ou crée un verrou pour un fichier donné (Opération atomique).
     */
    private static ReentrantReadWriteLock getFileLock(Path path) {
        return fileLocks.computeIfAbsent(path, p -> new ReentrantReadWriteLock(true));
    }

    public static void writeObjectFormatJSON(@Nonnull String idApp ,String name, Serializable object) {
        Path filePath = getFilePath(idApp,name);
        // On crée le chemin du fichier temporaire juste à côté (ex: config.json.tmp)
        Path tempFilePath = filePath.resolveSibling(filePath.getFileName().toString() + ".tmp");

        Lock writeLock = getFileLock(filePath).writeLock();

        writeLock.lock();
        try {
            // 1. Création des dossiers parents si nécessaire
            Files.createDirectories(filePath.getParent());

            // 2. Écriture ISOLÉE dans le fichier temporaire (pas de TRUNCATE sur le vrai fichier)
            try (BufferedWriter writer = Files.newBufferedWriter(tempFilePath,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                GSON.toJson(object, writer);
            }

            // 3. Le Switch Atomique au niveau du Système d'Exploitation
            // Cette opération remplace le vrai fichier en une fraction de microseconde
            Files.move(tempFilePath, filePath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);

        } catch (IOException e) {
            System.err.println("Erreur lors de l'écriture atomique du fichier : " + filePath);
            try {
                Files.deleteIfExists(tempFilePath);
            } catch (IOException ignored) {
            }

        } finally {
            writeLock.unlock();
        }
    }

    public static Object readObjectFromModel(@Nonnull String idApp,String name, Type model) {
        Path filePath = getFilePath(idApp,name);
        Lock readLock = getFileLock(filePath).readLock();

        readLock.lock();
        try {
            if (Files.exists(filePath)) {
                try (BufferedReader reader = Files.newBufferedReader(filePath)) {
                    return GSON.fromJson(reader, model);
                }
            }
        } catch (IOException e) {
            System.err.println("Erreur lors de la lecture du fichier : " + filePath);
        } finally {
            readLock.unlock();
        }
        return null;
    }

    public static modelDbCredentials generatePasswordBase(@Nonnull String idApp,String dbName) {

        // 1. Tenter de lire le record JSON existant via ta méthode générique
        modelDbCredentials credentials = (modelDbCredentials) utilSave.readObjectFromModel(idApp,
                dbName,
                modelDbCredentials.class
        );

        // 2. Si le fichier n'existe pas encore, on le génère
        if (credentials == null) {
            //String filePasswordHex = fonctionIdUtil.generate(enumLength.idLong).toLowerCase().replaceAll("[^a-f0-9]", "a");
            String filePasswordHex = java.util.UUID.randomUUID().toString().replace("-", "").toLowerCase()
                    + java.util.UUID.randomUUID().toString().replace("-", "").toLowerCase();
            String userPassword = fonctionIdUtil.generate(enumLength.idLong);

            credentials = new modelDbCredentials(filePasswordHex, userPassword);

            utilSave.writeObjectFormatJSON(idApp,dbName, credentials);

        }

        return credentials;
    }
}