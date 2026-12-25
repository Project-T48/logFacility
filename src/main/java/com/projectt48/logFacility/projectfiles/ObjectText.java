package com.projectt48.logFacility.projectfiles;

import com.projectt48.logFacility.projectfiles.ProjectFilesException.Reason;

/**
 * Objects as text. With globalModel on the class path, they are written in XML, or in any of its formats; without it,
 * in JSON by gson. Neither is loaded if it is not there.
 */
public final class ObjectText {

    /** What turns an object into text and back. */
    interface Codec {
        String write(Object model, FileFormat format);

        <T> T read(String text, FileFormat format, Class<T> type);
    }

    private static final boolean GLOBAL_MODEL = has("com.projectt48.globalModel.api.GlobalModel")
            && has("com.google.gson.Gson") && has("org.yaml.snakeyaml.Yaml") && has("org.slf4j.LoggerFactory");

    /** Apart, so that a project that only writes text needs neither of them. */
    private static final class Chosen {
        private static final Codec CODEC = GLOBAL_MODEL ? new GlobalModelText() : new GsonText();
    }

    private ObjectText() {
    }

    private static boolean has(String name) {
        try {
            Class.forName(name, false, ObjectText.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    /** Whether globalModel is here, with what it needs to work. */
    public static boolean hasGlobalModel() {
        return GLOBAL_MODEL;
    }

    /** The format objects are written in when none is asked for. */
    public static FileFormat defaultFormat() {
        return GLOBAL_MODEL ? FileFormat.XML : FileFormat.JSON;
    }

    /**
     * The text of this object, once sure that it reads back the same.
     *
     * @throws ProjectFilesException if it does not, or if this format needs globalModel and it is absent
     */
    public static String of(Object model, FileFormat format) {
        if (model == null) throw new IllegalArgumentException("Nothing to write.");
        requireAvailable(format);
        return Chosen.CODEC.write(model, format);
    }

    /**
     * The object this text holds.
     *
     * @throws ProjectFilesException if it is empty, damaged, or not that of this type
     */
    public static <T> T read(String text, FileFormat format, Class<T> type) {
        if (text == null || text.isBlank()) throw unusable("it is empty", null);
        requireAvailable(format);
        final T model = Chosen.CODEC.read(text, format, type);
        if (model == null) throw unusable("its content is not that of " + type.getSimpleName(), null);
        return model;
    }

    private static void requireAvailable(FileFormat format) {
        if (format != FileFormat.JSON && !GLOBAL_MODEL) {
            throw unusable("the format " + format + " needs globalModel, with gson, snakeyaml and slf4j, on the class path",
                    null);
        }
    }

    static ProjectFilesException unusable(String message, Throwable cause) {
        return new ProjectFilesException(Reason.CONTENT, message, cause);
    }
}
