package dev.nhann.botmanager.orchestrator;

import java.util.List;
import java.util.Map;

/**
 * A snapshot of the PipelineGraph state for Undo/Redo history.
 * Minimal memory footprint using serialized maps of node settings.
 */
public record HistoryState(
    List<NodeSnapshot> nodes,
    List<ConnectionSnapshot> connections
) {
    public record NodeSnapshot(String type, Map<String, Object> data) {}
    public record ConnectionSnapshot(int from, int to) {}
}
