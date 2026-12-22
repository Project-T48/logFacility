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
    // Uses the newer Path API to handle paths
    private static final ConcurrentHashMap<Path, ReentrantReadWriteLock> fileLocks = new ConcurrentHashMap<>();
    private static final Gson GSON = new Gson(); // Reuses the Gson instance (thread-safe)

    /**
     * Builds the path to the file safely and cleanly.
     */
    private static Path getFilePath(@Nonnull String idApp, String name) {
        return Paths.get(getPath(idApp, name + ".json")).toAbsolutePath().normalize();
    }

    /**
     * Returns or creates a lock for a given file (atomic operation).
     */
    private static ReentrantReadWriteLock getFileLock(Path path) {
        return fileLocks.computeIfAbsent(path, p -> new ReentrantReadWriteLock(true));
    }

    public static void writeObjectFormatJSON(@Nonnull String idApp ,String name, Serializable object) {
        Path filePath = getFilePath(idApp,name);
        // The temporary file's path is created right next to it (e.g. config.json.tmp)
        Path tempFilePath = filePath.resolveSibling(filePath.getFileName().toString() + ".tmp");

        Lock writeLock = getFileLock(filePath).writeLock();

        writeLock.lock();
        try {
            // 1. Creates the parent folders if needed
            Files.createDirectories(filePath.getParent());

            // 2. ISOLATED write to the temporary file (no TRUNCATE on the real file)
            try (BufferedWriter writer = Files.newBufferedWriter(tempFilePath,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                GSON.toJson(object, writer);
            }

            // 3. The atomic switch, at operating system level
            // This operation replaces the real file in a fraction of a microsecond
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

        // 1. Try to read the existing JSON record through the generic method
        modelDbCredentials credentials = (modelDbCredentials) utilSave.readObjectFromModel(idApp,
                dbName,
                modelDbCredentials.class
        );

        // 2. If the file does not exist yet, it is generated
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