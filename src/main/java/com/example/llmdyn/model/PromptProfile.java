package com.example.llmdyn.model;

import java.util.Locale;

public enum PromptProfile {
    FULL,
    MINIMAL;

    public static PromptProfile from(String raw) {
        if (raw == null || raw.isBlank()) {
            return FULL;
        }

        try {
            return PromptProfile.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Invalid promptProfile: " + raw + ". Allowed values: FULL, MINIMAL"
            );
        }
    }
}

