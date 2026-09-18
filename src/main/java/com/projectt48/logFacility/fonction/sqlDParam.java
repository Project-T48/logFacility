package com.projectt48.logFacility.fonction;

import com.projectt48.logFacility.LogAPI;
import com.projectt48.logFacility.model.modelDbCredentials;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;

import static com.projectt48.logFacility.fonction.pathUtil.getPath;

public class sqlDParam {

    private static final String idInternal = "system_logs";
    // CORRECTION CRITIQUE : On passe "system_logs" pour briser la boucle d'initialisation
    private static final String DB_DIR = getPath(idInternal, "");
    private static final String USER = "sa";
    private static final String CHANNEL_LOG = "database_system";
    private static final String URL = "jdbc:h2:" + DB_DIR + File.separator + idInternal + ";CIPHER=AES256;DB_CLOSE_DELAY=-1;AUTO_SERVER=TRUE;";

    /**
     * Driver H2 instancié directement, sans passer par {@link java.sql.DriverManager}.
     * <p>
     * DriverManager découvre {@code org.h2.Driver} via le ServiceLoader (META-INF/services), et ce
     * scan n'a lieu qu'une seule fois, avec le ClassLoader actif au moment de son initialisation
     * statique. Sous un conteneur (Tomcat / Jakarta EE, Vaadin) ou tout ClassLoader applicatif
     * isolé, ce scan peut avoir déjà été effectué sans voir le jar H2 : le driver n'est alors jamais
     * enregistré, et le boot échoue sur
     * « No suitable driver found for jdbc:h2:... » — ce qui bascule LogAPI en mode dégradé.
     * <p>
     * En tenant l'instance nous-mêmes, le lien vers H2 est résolu à la compilation
     * (module-info : {@code requires com.h2database}) et ne dépend plus d'aucun registre global.
     */
    private static final org.h2.Driver DRIVER = new org.h2.Driver();

    public static Connection getConnection() throws SQLException {
        File directory = new File(DB_DIR);
        if (!directory.exists()) {
            if (directory.mkdirs()) {
                LogAPI.info(CHANNEL_LOG, "Création du dossier de la base de données : " + DB_DIR);
            }
        }

        modelDbCredentials credentials = utilSave.generatePasswordBase(idInternal, idInternal);

        java.util.Properties props = new java.util.Properties();
        props.setProperty("user", USER);
        // Base chiffrée (CIPHER=AES256) : H2 attend "<motDePasseFichier> <motDePasseUtilisateur>"
        props.setProperty("password", credentials.filePasswordHex() + " " + credentials.userPassword());

        Connection connection = DRIVER.connect(URL, props);
        if (connection == null) {
            // Ne peut arriver que si URL cesse de commencer par "jdbc:h2:".
            throw new SQLException("URL JDBC rejetée par le driver H2 : " + URL);
        }
        return connection;
    }
}
