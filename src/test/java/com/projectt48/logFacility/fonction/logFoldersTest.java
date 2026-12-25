package com.projectt48.logFacility.fonction;

import com.projectt48.logFacility.LogAPI;
import com.projectt48.logFacility.projectfiles.ProjectFiles;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class logFoldersTest {

    private static final Path ROOT = Path.of(System.getenv("LOGFACILITY_DATA_DIR")).toAbsolutePath().normalize();

    @Test
    void eachApplicationKeepsItsOwnFolder() {
        assertEquals(ROOT, logFolders.filesOf("").root());
        assertEquals(ROOT.resolve("T10"), logFolders.filesOf("/T10/").root());
        assertEquals(ROOT.resolve("globalEncrypt/prism"), logFolders.filesOf("globalEncrypt/prism").root());
        assertThrows(IllegalArgumentException.class, () -> logFolders.filesOf("a/../../b"));
    }

    @Test
    void aLogIsWrittenAndReadUnderTheRootOfTheTest() {
        LogAPI.setIdApp("essai");
        LogAPI.info("canal", "bonjour");
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            while (logFacility.readAndFilterLog("essai", "canal", Level.INFO, "bonjour").isEmpty()) Thread.sleep(50);
        });
        assertTrue(Files.isDirectory(ROOT.resolve("essai")));
        assertTrue(Files.isRegularFile(ROOT.resolve("system_logs" + ProjectFiles.defaultFormat().extension())));
        assertTrue(Files.isRegularFile(ROOT.resolve("system_logs.mv.db")));
    }
}
