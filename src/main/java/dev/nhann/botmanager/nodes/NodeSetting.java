package dev.nhann.botmanager.nodes;

import java.util.List;

public record NodeSetting(
    String key,
    String label,
    Kind kind,
    String description,
    Object defaultValue,
    List<String> options
) {
    private static final String OPTION_SEPARATOR = "\u001F";

    public enum Kind {
        INTEGER,
        STRING,
        SELECT,
        BOOLEAN,
        ENUM,
        ACTION,
        DOUBLE,
        BLOCK_PICKER,
        ITEM_PICKER
    }

    public static String option(String value, String displayLabel) {
        return (value != null ? value : "") + OPTION_SEPARATOR + (displayLabel != null ? displayLabel : "");
    }

    public static String optionValue(String option) {
        if (option == null) {
            return "";
        }
        int separator = option.indexOf(OPTION_SEPARATOR);
        return separator >= 0 ? option.substring(0, separator) : option;
    }

    public static String optionLabel(String option) {
        if (option == null) {
            return "";
        }
        int separator = option.indexOf(OPTION_SEPARATOR);
        return separator >= 0 ? option.substring(separator + OPTION_SEPARATOR.length()) : option;
    }

    public String displayValue(Object value) {
        String currentValue = value != null ? value.toString() : "";
        for (String option : options) {
            if (optionValue(option).equals(currentValue)) {
                return optionLabel(option);
            }
        }
        return currentValue.isBlank() ? "Not set" : currentValue;
    }

    public String nextOptionValue(Object value) {
        if (options.isEmpty()) {
            return value != null ? value.toString() : "";
        }

        String currentValue = value != null ? value.toString() : "";
        for (int i = 0; i < options.size(); i++) {
            if (optionValue(options.get(i)).equals(currentValue)) {
                return optionValue(options.get((i + 1) % options.size()));
            }
        }

        return optionValue(options.getFirst());
    }
}
