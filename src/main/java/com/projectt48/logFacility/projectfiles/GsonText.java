package com.projectt48.logFacility.projectfiles;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Objects in JSON, by gson. */
final class GsonText implements ObjectText.Codec {

    private static final Gson GSON = new Gson();

    /** What the object holds, to compare. */
    static JsonElement tree(Object model) {
        return GSON.toJsonTree(model);
    }

    @Override
    public String write(Object model, FileFormat format) {
        try {
            return GSON.toJson(model);
        } catch (RuntimeException e) {
            throw ObjectText.unusable("it cannot be written in JSON (" + e.getClass().getSimpleName() + ")", e);
        }
    }

    @Override
    public <T> T read(String text, FileFormat format, Class<T> type) {
        try {
            return GSON.fromJson(withoutEnvelope(JsonParser.parseString(text)), type);
        } catch (RuntimeException e) {
            // Without the message: it may quote the value.
            throw ObjectText.unusable("it cannot be read (" + e.getClass().getSimpleName() + ")", e);
        }
    }

    /** globalModel puts the object in an envelope: a JSON it wrote stays readable once it is gone. */
    private static JsonElement withoutEnvelope(JsonElement document) {
        if (!document.isJsonObject()) return document;
        JsonObject envelope = document.getAsJsonObject();
        if (envelope.size() == 1 && envelope.has("exportImport") && envelope.get("exportImport").isJsonObject()) {
            envelope = envelope.getAsJsonObject("exportImport");
        }
        return envelope.size() == 4 && envelope.has("type") && envelope.has("dataModel")
                && envelope.has("minify") && envelope.has("sanitizationMode") ? envelope.get("dataModel") : document;
    }
}
