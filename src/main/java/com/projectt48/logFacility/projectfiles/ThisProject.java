package com.projectt48.logFacility.projectfiles;

/** What differs from one project to the next. Every other class of this folder is the same everywhere. */
final class ThisProject {

    /** Its folder, under {@code project-t48}. */
    static final String NAME = "logFacility";

    /** The variable, or the system property, that names another folder. */
    static final String VARIABLE = "LOGFACILITY_DATA_DIR";

    private ThisProject() {
    }

    /** Where these classes say what they could not do, without stopping for it. */
    static void warn(String message) {
        System.err.println("[" + NAME + "] " + message);
    }
}
