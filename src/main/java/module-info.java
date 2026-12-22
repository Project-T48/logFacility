module logFacility {
    // 1. Dependencies this module requires
    requires java.logging;
    requires com.google.common;
    requires jakarta.annotation;
    requires com.google.gson;
    requires java.sql;
    requires com.h2database;
    requires org.jspecify;

    // 2. EXPORTS: only the API surface other applications see
    exports com.projectt48.logFacility;       // Holds the LogAPI class
    exports com.projectt48.logFacility.model; // Holds the records (modelPref, LogPayload)
    exports com.projectt48.logFacility.enums; // Holds the enums, where needed

    // 3. OPENS: allows reflection to specific frameworks only (security and encapsulation)

    // Lets java.logging handle the internal handlers/formatters without exposing them publicly
    opens com.projectt48.logFacility.fonction to
            java.logging,
            jakarta.annotation;

    // Crucial: lets GSON read/write the records (JSON) through reflection
    opens com.projectt48.logFacility.model to com.google.gson;
}