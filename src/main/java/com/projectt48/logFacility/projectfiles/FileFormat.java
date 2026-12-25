package com.projectt48.logFacility.projectfiles;

import java.nio.file.Path;
import java.util.Optional;

/** The formats an object is written in. Without globalModel, JSON is the only one. */
public enum FileFormat {

    XML(".xml"), JSON(".json"), YAML(".yaml"), PROPERTIES(".properties");

    private final String extension;

    FileFormat(String extension) {
        this.extension = extension;
    }

    public String extension() {
        return extension;
    }

    /** The format this file's name tells. */
    static Optional<FileFormat> of(Path file) {
        final String name = file.getFileName().toString();
        for (FileFormat format : values()) {
            if (name.endsWith(format.extension)) return Optional.of(format);
        }
        return Optional.empty();
    }
}
