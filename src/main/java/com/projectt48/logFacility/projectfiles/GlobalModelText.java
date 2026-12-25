package com.projectt48.logFacility.projectfiles;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.projectt48.globalModel.api.GlobalModel;
import com.projectt48.globalModel.enums.ExportFormat;
import com.projectt48.globalModel.enums.ImportIssueKind;
import com.projectt48.globalModel.enums.ImportRequirement;
import com.projectt48.globalModel.models.ParameterExport;
import com.projectt48.globalModel.models.ParameterImport;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/** Objects in the formats of globalModel. */
final class GlobalModelText implements ObjectText.Codec {

    @Override
    public String write(Object model, FileFormat format) {
        final String text = export(model, format);
        final Object back;
        try {
            back = read(text, format, model.getClass());
        } catch (IllegalStateException e) {
            throw ObjectText.unusable("it would not read back in " + format + ": " + e.getMessage(), e);
        }
        final String lost = lost(model, back);
        if (lost != null) {
            throw ObjectText.unusable(lost + " does not survive " + format + ": globalModel replaces or removes some"
                    + " characters, the non-breaking space for one", null);
        }
        return text;
    }

    /** The first place where they differ, or {@code null}. The place only: the value may be a secret. */
    private static String lost(Object model, Object back) {
        if (model.equals(back)) return null;
        final JsonElement before;
        final JsonElement after;
        try {
            // Not through globalModel, which would clean both sides and see no difference.
            before = GsonText.tree(model);
            after = GsonText.tree(back);
        } catch (RuntimeException unknownToGson) {
            return tree(model).equals(tree(back)) ? null : model.getClass().getSimpleName();
        }
        return before.equals(after) ? null : model.getClass().getSimpleName() + place(before, after);
    }

    private static String place(JsonElement before, JsonElement after) {
        if (before instanceof JsonObject one && after instanceof JsonObject two) {
            for (Map.Entry<String, JsonElement> field : one.entrySet()) {
                final JsonElement other = two.get(field.getKey());
                if (field.getValue().equals(other)) continue;
                return "." + field.getKey() + (other == null ? "" : place(field.getValue(), other));
            }
        } else if (before instanceof JsonArray one && after instanceof JsonArray two && one.size() == two.size()) {
            for (int i = 0; i < one.size(); i++) {
                if (!one.get(i).equals(two.get(i))) return "[" + i + "]" + place(one.get(i), two.get(i));
            }
        }
        return "";
    }

    private static String export(Object model, FileFormat format) {
        final List<String> issues = new ArrayList<>();
        final String text;
        try {
            text = GlobalModel.exportModel(ParameterExport.builder(model)
                    .format(ExportFormat.valueOf(format.name()))
                    .includeXmlDeclaration(format == FileFormat.XML)
                    .diagnostic(issue -> issues.add(issue.kind().name()))
                    .build());
        } catch (RuntimeException e) {
            throw ObjectText.unusable("it cannot be written in " + format + " (" + e.getClass().getSimpleName() + ")", e);
        }
        if (!issues.isEmpty() || text == null) {
            throw ObjectText.unusable("it cannot be written in " + format + " " + issues, null);
        }
        return text;
    }

    /** Compared as trees: the order of the keys says nothing. */
    private static Map<String, Object> tree(Object model) {
        return GlobalModel.importMap(ParameterImport.builder(export(model, FileFormat.JSON), String.class)
                .valueType(Object.class)
                .readAs(ExportFormat.JSON)
                .build());
    }

    @Override
    public <T> T read(String text, FileFormat format, Class<T> type) {
        // No file of ours declares a document type, and without one there is no entity to expand.
        if (format == FileFormat.XML && text.contains("<!DOCTYPE")) {
            throw ObjectText.unusable("it declares a document type", null);
        }
        // The kind and the place only: a message may quote the value, hence a secret.
        final List<String> issues = new ArrayList<>();
        final EnumSet<ImportRequirement> requirements = EnumSet.of(ImportRequirement.CONVERSION);
        // Only JSON may come from gson, which adds no envelope.
        if (format != FileFormat.JSON) requirements.add(ImportRequirement.ENVELOPE);
        final T model;
        try {
            model = GlobalModel.importData(ParameterImport.builder(text, type)
                    .readAs(ExportFormat.valueOf(format.name()))
                    .requirements(requirements)
                    .diagnostic(issue -> {
                        if (issue.fatal() || issue.kind() == ImportIssueKind.VALUE_NOT_CONVERTIBLE) {
                            issues.add(issue.kind() + " (" + issue.target() + ")");
                        }
                    })
                    .build());
        } catch (RuntimeException e) {
            throw ObjectText.unusable("it cannot be read (" + e.getClass().getSimpleName() + ")", e);
        }
        if (!issues.isEmpty()) throw ObjectText.unusable(String.join(", ", issues), null);
        return model;
    }
}
