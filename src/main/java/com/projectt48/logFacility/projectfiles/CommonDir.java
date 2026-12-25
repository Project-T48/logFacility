package com.projectt48.logFacility.projectfiles;

/** The folders of logFacility, under the root {@link ProjectFiles} resolves. */
public enum CommonDir implements ProjectFiles.Folder {

    /** The log files, the preferences database and its password: all in the root itself. */
    logs("");

    private final String value;

    CommonDir(String value) {
        this.value = value;
    }

    @Override
    public String getValue() {
        return value;
    }
}
