package dev.nhann.botmanager.chest;

import dev.nhann.botmanager.config.ConfigManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FilterProfileRegistry {
    public static final String ALL_ITEMS_PROFILE_ID = "all_items";

    private static final Map<String, FilterProfile> PROFILES = new LinkedHashMap<>();

    private FilterProfileRegistry() {
    }

    public static void load(List<FilterProfile> profiles) {
        PROFILES.clear();
        for (FilterProfile profile : profiles) {
            PROFILES.put(profile.getId(), profile);
        }
    }

    public static boolean ensureDefaults() {
        if (PROFILES.containsKey(ALL_ITEMS_PROFILE_ID)) {
            return false;
        }

        FilterProfile allItems = new FilterProfile(
            ALL_ITEMS_PROFILE_ID,
            "All Items",
            false,
            List.of()
        );
        PROFILES.put(allItems.getId(), allItems);
        return true;
    }

    public static void add(FilterProfile profile) {
        PROFILES.put(profile.getId(), profile);
        ConfigManager.markDirty();
    }

    public static void remove(String id) {
        if (ALL_ITEMS_PROFILE_ID.equals(id)) {
            return;
        }
        PROFILES.remove(id);
        ConfigManager.markDirty();
    }

    public static FilterProfile get(String id) {
        return PROFILES.get(id);
    }

    public static FilterProfile resolve(String preferredId, String fallbackId) {
        FilterProfile profile = PROFILES.get(preferredId);
        if (profile != null) {
            return profile;
        }

        profile = PROFILES.get(fallbackId);
        if (profile != null) {
            return profile;
        }

        profile = PROFILES.get(ALL_ITEMS_PROFILE_ID);
        return profile != null ? profile : new FilterProfile(ALL_ITEMS_PROFILE_ID, "All Items", false, List.of());
    }

    public static List<FilterProfile> getAll() {
        return PROFILES.values().stream()
            .sorted(Comparator.comparing(FilterProfile::getName, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    public static List<FilterProfile> snapshot() {
        return new ArrayList<>(PROFILES.values());
    }
}

