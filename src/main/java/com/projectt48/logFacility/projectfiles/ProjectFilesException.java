package com.projectt48.logFacility.projectfiles;

/**
 * A file that could not be used. Whatever the reason, the previous content is still in place.
 *
 * <p>The message names the file and the field, never a value: it may be a secret.
 */
public final class ProjectFilesException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public enum Reason {
        /** The disk refused: no room, no permission, a file held by another program. */
        DISK,
        /** The content is empty, damaged, or would not read back the same. */
        CONTENT,
        /** Others than the program's account may reach a secret. */
        ACCESS,
        /** Another program kept the file too long. */
        BUSY
    }

    private final Reason reason;

    ProjectFilesException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    ProjectFilesException(Reason reason, String message) {
        this(reason, message, null);
    }

    public Reason reason() {
        return reason;
    }
}
