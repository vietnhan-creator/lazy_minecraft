package dev.nhann.botmanager.gui;

import java.util.Locale;
import java.util.Set;

public final class UiText {
    private static final Set<String> UPPERCASE_TOKENS = Set.of("HP", "GUI", "XP", "ID", "UI");

    private UiText() {
    }

    public static String toggle(boolean enabled) {
        return enabled ? "On" : "Off";
    }

    public static String humanizeIdentifier(String rawValue) {
        if (rawValue == null) {
            return "Not Set";
        }

        String trimmed = rawValue.trim();
        if (trimmed.isEmpty()) {
            return "Not Set";
        }

        if (!looksLikeIdentifier(trimmed)) {
            return trimmed;
        }

        String normalized = trimmed.replace('-', '_').replace(' ', '_');
        String[] parts = normalized.split("_+");
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isBlank()) {
                continue;
            }

            if (!builder.isEmpty()) {
                builder.append(' ');
            }
            builder.append(formatToken(part));
        }

        return builder.isEmpty() ? trimmed : builder.toString();
    }

    private static boolean looksLikeIdentifier(String value) {
        return value.indexOf('_') >= 0
            || value.equals(value.toUpperCase(Locale.ROOT))
            || value.equals(value.toLowerCase(Locale.ROOT)) && value.indexOf('-') >= 0;
    }

    private static String formatToken(String token) {
        String upper = token.toUpperCase(Locale.ROOT);
        if (UPPERCASE_TOKENS.contains(upper)) {
            return upper;
        }

        String lower = token.toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return "";
        }

        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }
}
