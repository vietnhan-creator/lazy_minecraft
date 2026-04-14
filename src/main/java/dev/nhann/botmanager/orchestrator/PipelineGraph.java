package dev.nhann.botmanager.orchestrator;

import dev.nhann.botmanager.nodes.PipelineNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class PipelineGraph {
    private final List<PipelineNode> nodes = new ArrayList<>();
    private final List<Connection> connections = new ArrayList<>();

    public static record Connection(int from, int to) {}

    public void setNodes(List<PipelineNode> newNodes) {
        nodes.clear();
        nodes.addAll(newNodes);
    }

    public List<PipelineNode> getNodes() {
        return Collections.unmodifiableList(nodes);
    }

    public void setConnections(List<Connection> newConnections) {
        connections.clear();
        if (newConnections == null) {
            return;
        }

        for (Connection connection : newConnections) {
            if (connection == null) {
                continue;
            }
            if (connection.from() < 0 || connection.to() < 0) {
                continue;
            }
            if (connection.from() >= nodes.size() || connection.to() >= nodes.size()) {
                continue;
            }
            if (connection.from() == connection.to()) {
                continue;
            }
            connections.add(connection);
        }
    }

    public List<Connection> getConnections() {
        return Collections.unmodifiableList(connections);
    }

    public void addConnection(int from, int to) {
        if (from < 0 || to < 0 || from >= nodes.size() || to >= nodes.size() || from == to) {
            return;
        }
        // Remove existing connection from the same node if any (one output only for now)
        connections.removeIf(c -> c.from() == from);
        connections.add(new Connection(from, to));
    }

    public void removeConnection(int from) {
        connections.removeIf(c -> c.from() == from);
    }

    public PipelineNode getNextNode(PipelineNode current) {
        int index = nodes.indexOf(current);
        if (index == -1) return null;
        
        for (Connection c : connections) {
            if (c.from() == index) {
                return c.to() >= 0 && c.to() < nodes.size() ? nodes.get(c.to()) : null;
            }
        }
        return null;
    }

    public void addNode(PipelineNode node) {
        nodes.add(node);
    }

    public void removeNode(PipelineNode node) {
        int index = nodes.indexOf(node);
        if (index != -1) {
            nodes.remove(index);
            // Cleanup connections
            connections.removeIf(c -> c.from() == index || c.to() == index);
            // Shift remaining connection indices
            for (int i = 0; i < connections.size(); i++) {
                Connection c = connections.get(i);
                int from = c.from() > index ? c.from() - 1 : c.from();
                int to = c.to() > index ? c.to() - 1 : c.to();
                connections.set(i, new Connection(from, to));
            }
        }
    }

    public boolean isEmpty() {
        return nodes.isEmpty();
    }

    public void clearAll() {
        nodes.clear();
        connections.clear();
    }

    public int size() {
        return nodes.size();
    }

    public PipelineNode get(int index) {
        return nodes.get(index);
    }

    public HistoryState captureSnapshot() {
        List<HistoryState.NodeSnapshot> nodeSnapshots = new ArrayList<>();
        for (PipelineNode node : nodes) {
            nodeSnapshots.add(new HistoryState.NodeSnapshot(
                dev.nhann.botmanager.nodes.NodeRegistry.getTypeFor(node),
                node.serialize()
            ));
        }
        
        List<HistoryState.ConnectionSnapshot> connSnapshots = new ArrayList<>();
        for (Connection c : connections) {
            connSnapshots.add(new HistoryState.ConnectionSnapshot(c.from(), c.to()));
        }
        
        return new HistoryState(nodeSnapshots, connSnapshots);
    }

    public void loadFromSnapshot(HistoryState state) {
        nodes.clear();
        connections.clear();
        if (state == null) return;

        for (var ns : state.nodes()) {
            PipelineNode node = dev.nhann.botmanager.nodes.NodeRegistry.create(ns.type());
            node.deserialize(ns.data());
            nodes.add(node);
        }
        
        for (var cs : state.connections()) {
            connections.add(new Connection(cs.from(), cs.to()));
        }
    }

    /**
     * Returns a map of node -> sequence number (1, 2, 3...) for nodes reachable from START node.
     */
    public java.util.Map<PipelineNode, Integer> getSequenceMap() {
        java.util.Map<PipelineNode, Integer> sequence = new java.util.HashMap<>();
        
        PipelineNode startNode = nodes.stream()
            .filter(n -> n.getRole() == dev.nhann.botmanager.nodes.NodeRole.START)
            .findFirst().orElse(null);
            
        if (startNode == null) return sequence;
        
        java.util.Queue<PipelineNode> queue = new java.util.LinkedList<>();
        queue.add(startNode);
        sequence.put(startNode, 1);
        
        int nextIdx = 2;
        while (!queue.isEmpty()) {
            PipelineNode current = queue.poll();
            PipelineNode next = getNextNode(current);
            if (next != null && !sequence.containsKey(next)) {
                sequence.put(next, nextIdx++);
                queue.add(next);
            }
        }
        return sequence;
    }
}
