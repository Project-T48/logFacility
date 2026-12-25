package com.projectt48.logFacility.projectfiles;

/** A folder of the project, under its root: implemented by the project's enumeration of folders. */
@FunctionalInterface
public interface Folder {

    /** The root itself. */
    Folder ROOT = () -> "";

    /** Its path under the root. */
    String getValue();

    /** A folder whose name is only known at run time. */
    static Folder of(String path) {
        return () -> path;
    }

    /** A folder of this one. */
    default Folder sub(String path) {
        return () -> getValue().isEmpty() ? path : getValue() + "/" + path;
    }
}
