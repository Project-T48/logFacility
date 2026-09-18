module logFacility {
    // 1. Dépendances requises par ton module
    requires java.logging;
    requires com.google.common;
    requires jakarta.annotation;
    requires com.google.gson;
    requires java.sql;
    requires com.h2database;
    requires org.jspecify;

    // 2. EXPORTS : Uniquement la surface de l'API visible par les autres applications
    exports com.projectt48.logFacility;       // Contient la classe LogAPI
    exports com.projectt48.logFacility.model; // Contient tes records (modelPref, LogPayload)
    exports com.projectt48.logFacility.enums; // Contient tes enums si nécessaires

    // 3. OPENS : Autorise la réflexion uniquement pour les frameworks spécifiques (Sécurité & Encapsulation)

    // Permet à java.logging de manipuler tes handlers/formatters internes sans les exposer au public
    opens com.projectt48.logFacility.fonction to
            java.logging,
            jakarta.annotation;

    // Crucial : Permet à GSON de lire/écrire tes Records (JSON) via la réflexion
    opens com.projectt48.logFacility.model to com.google.gson;
}