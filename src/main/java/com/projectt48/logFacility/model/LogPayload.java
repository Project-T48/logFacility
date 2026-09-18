package com.projectt48.logFacility.model;

import com.google.gson.annotations.SerializedName;

public record LogPayload(
        String timestamp,
        String level,
        @SerializedName("class") String className,
        @SerializedName("method") String methodName,
        String message
) {
}

