package dev.nhann.botmanager.config;

import dev.nhann.botmanager.orchestrator.Orchestrator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class PipelineProfileRegistry {
    private static final Map<String, PipelineProfile> PROFILES = new LinkedHashMap<>();
    private static String activeProfileId = "";

    private PipelineProfileRegistry() {
    }

    public static void load(List<PipelineProfile> profiles, String activeId) {
        PROFILES.clear();
        activeProfileId = "";
        if (profiles == null) {
            return;
        }

        for (PipelineProfile profile : profiles) {
            if (profile == null) {
                continue;
            }

            PipelineProfile normalized = copyProfile(profile);
            if (normalized.getId() == null || normalized.getId().isBlank()) {
                normalized.setId(UUID.randomUUID().toString());
            }

            String name = normalizeName(normalized.getName());
            normalized.setName(name.isBlank() ? nextDefaultName() : name);
            PROFILES.put(normalized.getId(), normalized);
        }

        if (activeId != null && PROFILES.containsKey(activeId)) {
            activeProfileId = activeId;
        }
    }

    public static List<PipelineProfile> getAll() {
        return PROFILES.values().stream()
            .map(PipelineProfileRegistry::copyProfile)
            .sorted(Comparator.comparing(PipelineProfile::getName, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    public static List<PipelineProfile> snapshot() {
        List<PipelineProfile> snapshot = new ArrayList<>();
        for (PipelineProfile profile : PROFILES.values()) {
            snapshot.add(copyProfile(profile));
        }
        return snapshot;
    }

    public static String getActiveProfileId() {
        return activeProfileId != null ? activeProfileId : "";
    }

    public static PipelineProfile getActive() {
        PipelineProfile profile = PROFILES.get(activeProfileId);
        return profile != null ? copyProfile(profile) : null;
    }

    public static PipelineProfile saveCurrentAsNew(String requestedName, Orchestrator orchestrator) {
        if (orchestrator == null) {
            return null;
        }

        PipelineProfile profile = new PipelineProfile();
        profile.setId(UUID.randomUUID().toString());
        profile.setName(resolveName(requestedName));
        profile.setPipeline(copySteps(orchestrator.snapshotPipeline()));
        profile.setPipelineConnections(copyConnections(orchestrator.snapshotConnections()));

        PROFILES.put(profile.getId(), profile);
        activeProfileId = profile.getId();
        ConfigManager.markDirty();
        return copyProfile(profile);
    }

    public static PipelineProfile overwriteFromCurrent(String id, Orchestrator orchestrator) {
        if (id == null || id.isBlank() || orchestrator == null) {
            return null;
        }

        PipelineProfile profile = PROFILES.get(id);
        if (profile == null) {
            return null;
        }

        profile.setPipeline(copySteps(orchestrator.snapshotPipeline()));
        profile.setPipelineConnections(copyConnections(orchestrator.snapshotConnections()));
        if (normalizeName(profile.getName()).isBlank()) {
            profile.setName(nextDefaultName());
        }

        ConfigManager.markDirty();
        return copyProfile(profile);
    }

    public static boolean rename(String id, String requestedName) {
        if (id == null || id.isBlank()) {
            return false;
        }

        PipelineProfile profile = PROFILES.get(id);
        if (profile == null) {
            return false;
        }

        String name = normalizeName(requestedName);
        if (name.isBlank()) {
            return false;
        }
        if (name.equals(profile.getName())) {
            return true;
        }

        profile.setName(name);
        ConfigManager.markDirty();
        return true;
    }

    public static boolean loadInto(String id, Orchestrator orchestrator) {
        if (id == null || id.isBlank() || orchestrator == null) {
            return false;
        }

        PipelineProfile profile = PROFILES.get(id);
        if (profile == null) {
            return false;
        }

        orchestrator.loadPipeline(
            copySteps(profile.getPipeline()),
            copyConnections(profile.getPipelineConnections())
        );
        activeProfileId = id;
        ConfigManager.markDirty();
        return true;
    }

    public static void remove(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        if (PROFILES.remove(id) != null) {
            if (id.equals(activeProfileId)) {
                activeProfileId = "";
            }
            ConfigManager.markDirty();
        }
    }

    private static String resolveName(String requestedName) {
        String normalized = normalizeName(requestedName);
        return normalized.isBlank() ? nextDefaultName() : normalized;
    }

    private static String nextDefaultName() {
        int index = PROFILES.size() + 1;
        String candidate = "Pipeline " + index;
        while (hasName(candidate)) {
            index++;
            candidate = "Pipeline " + index;
        }
        return candidate;
    }

    private static boolean hasName(String candidate) {
        String normalizedCandidate = normalizeName(candidate);
        for (PipelineProfile profile : PROFILES.values()) {
            if (normalizeName(profile.getName()).equalsIgnoreCase(normalizedCandidate)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeName(String name) {
        return name == null ? "" : name.trim();
    }

    private static PipelineProfile copyProfile(PipelineProfile profile) {
        PipelineProfile copy = new PipelineProfile();
        copy.setId(profile.getId());
        copy.setName(profile.getName());
        copy.setPipeline(copySteps(profile.getPipeline()));
        copy.setPipelineConnections(copyConnections(profile.getPipelineConnections()));
        return copy;
    }

    private static List<PipelineStepConfig> copySteps(List<PipelineStepConfig> steps) {
        List<PipelineStepConfig> copies = new ArrayList<>();
        if (steps == null) {
            return copies;
        }

        for (PipelineStepConfig step : steps) {
            if (step == null) {
                continue;
            }
            copies.add(new PipelineStepConfig(step.getType(), step.getData()));
        }
        return copies;
    }

    private static List<PipelineConnectionConfig> copyConnections(List<PipelineConnectionConfig> connections) {
        List<PipelineConnectionConfig> copies = new ArrayList<>();
        if (connections == null) {
            return copies;
        }

        for (PipelineConnectionConfig connection : connections) {
            if (connection == null) {
                continue;
            }
            copies.add(new PipelineConnectionConfig(connection.getFrom(), connection.getTo()));
        }
        return copies;
    }
}
