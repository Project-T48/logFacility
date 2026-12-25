package com.projectt48.logFacility.fonction;

import com.projectt48.logFacility.LogAPI;
import com.projectt48.logFacility.enums.enumLength;
import com.projectt48.logFacility.model.modelDbCredentials;
import com.projectt48.logFacility.projectfiles.CommonDir;
import com.projectt48.logFacility.projectfiles.ProjectFiles;

import java.io.File;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import static com.projectt48.logFacility.fonction.logFolders.getPath;

public class sqlDParam {

    private static final String idInternal = "system_logs";
    // CRITICAL FIX: "system_logs" is passed to break the initialisation loop
    private static final String DB_DIR = getPath(idInternal, "");
    private static final String USER = "sa";
    private static final String CHANNEL_LOG = "database_system";
    private static final String URL = "jdbc:h2:" + DB_DIR + File.separator + idInternal + ";CIPHER=AES256;DB_CLOSE_DELAY=-1;AUTO_SERVER=TRUE;";

    /**
     * H2 driver instantiated directly, without going through {@link java.sql.DriverManager}.
     * <p>
     * DriverManager discovers {@code org.h2.Driver} through the ServiceLoader (META-INF/services), and
     * that scan happens only once, with the ClassLoader active at the time of its static
     * initialisation. Under a container (Tomcat / Jakarta EE, Vaadin) or any isolated application
     * ClassLoader, the scan may already have run without seeing the H2 jar: the driver is then never
     * registered, and the boot fails with
     * "No suitable driver found for jdbc:h2:..." — which switches LogAPI to degraded mode.
     * <p>
     * By holding the instance ourselves, the link to H2 is resolved at compile time
     * (module-info: {@code requires com.h2database}) and no longer depends on any global registry.
     */
    private static final org.h2.Driver DRIVER = new org.h2.Driver();

    /** Read once: every preference opens a connection. */
    private static volatile modelDbCredentials known;

    /**
     * The password of the database, made at the first start.
     *
     * @throws SQLException if the file is there and cannot be read: another password would not open the database
     */
    private static synchronized modelDbCredentials credentials() throws SQLException {
        if (known != null) return known;
        try {
            final boolean firstStart = !new File(DB_DIR).exists();
            final ProjectFiles files = ProjectFiles.at(Path.of(DB_DIR));
            modelDbCredentials credentials = files.read(CommonDir.logs, idInternal, modelDbCredentials.class);
            if (credentials == null) {
                credentials = new modelDbCredentials(
                        (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                        fonctionIdUtil.generate(enumLength.idLong));
                files.write(CommonDir.logs, idInternal, credentials);
            }
            if (firstStart) LogAPI.info(CHANNEL_LOG, "Création du dossier de la base de données : " + DB_DIR);
            known = credentials;
            return credentials;
        } catch (UncheckedIOException | IllegalStateException e) {
            throw new SQLException("Mot de passe de la base des journaux inutilisable : " + e.getMessage(), e);
        }
    }

    public static Connection getConnection() throws SQLException {
        final modelDbCredentials credentials = credentials();

        java.util.Properties props = new java.util.Properties();
        props.setProperty("user", USER);
        // Encrypted database (CIPHER=AES256): H2 expects "<filePassword> <userPassword>"
        props.setProperty("password", credentials.filePasswordHex() + " " + credentials.userPassword());

        Connection connection = DRIVER.connect(URL, props);
        if (connection == null) {
            // Can only happen if URL no longer starts with "jdbc:h2:".
            throw new SQLException("URL JDBC rejetée par le driver H2 : " + URL);
        }
        return connection;
    }
}
