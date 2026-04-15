package dev.nhann.botmanager.orchestrator;

import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.config.PipelineConnectionConfig;
import dev.nhann.botmanager.config.PipelineStepConfig;
import dev.nhann.botmanager.nodes.NodeRegistry;
import dev.nhann.botmanager.nodes.NodeRole;
import dev.nhann.botmanager.nodes.NodeStatus;
import dev.nhann.botmanager.nodes.PipelineNode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import net.minecraft.client.MinecraftClient;

public final class Orchestrator {
    public enum State {
        IDLE,
        RUNNING,
        PAUSED
    }

    private final PipelineGraph graph = new PipelineGraph();
    private final Deque<String> logs = new ArrayDeque<>();

    private PipelineNode currentNode;
    private State state = State.IDLE;
    private int currentIndex = -1;
    private int nodeTicks;
    private boolean skipFailedNodes;

    private long sessionStartTime;
    private int blocksMined;
    private String statusMessage = "Idle";

    public void onTick(MinecraftClient client) {
        if (state != State.RUNNING || currentNode == null) {
            return;
        }

        try {
            currentNode.onTick(client);
        } catch (RuntimeException exception) {
            handleNodeException(client, "tick", exception);
            return;
        }
        nodeTicks++;

        NodeStatus status = currentNode.getStatus();
        if (status == NodeStatus.SUCCESS) {
            advance(client);
        } else if (status == NodeStatus.FAILURE) {
            handleFailure(client);
        } else if (nodeTicks > currentNode.getTimeoutTicks()) {
            log("Timeout: " + NodeRegistry.getDisplayNameFor(currentNode));
            handleFailure(client);
        }
    }

    public void start(MinecraftClient client) {
        if (graph.isEmpty() || client == null || state == State.RUNNING) {
            return;
        }

        // Find START node
        currentIndex = -1;
        for (int i = 0; i < graph.size(); i++) {
            if (graph.get(i).getRole() == NodeRole.START) {
                currentIndex = i;
                break;
            }
        }

        // Default to first if no START role defined
        if (currentIndex == -1) {
            currentIndex = 0;
        }

        currentNode = graph.get(currentIndex);
        currentNode.reset();
        try {
            currentNode.onStart(client);
        } catch (RuntimeException exception) {
            handleNodeException(client, "start", exception);
            return;
        }
        nodeTicks = 0;
        state = State.RUNNING;
        sessionStartTime = System.currentTimeMillis();
        blocksMined = 0;
        log("Started pipeline from " + NodeRegistry.getDisplayNameFor(currentNode));
    }

    public void stop(MinecraftClient client) {
        safeStopCurrentNode(client, "manual stop");
        state = State.IDLE;
        currentNode = null;
        currentIndex = -1;
        nodeTicks = 0;
        log("Stopped pipeline");
    }

    public void loadPipeline(List<PipelineStepConfig> steps, List<PipelineConnectionConfig> connectionConfigs) {
        List<PipelineNode> nodes = new ArrayList<>();
        for (PipelineStepConfig step : steps) {
            try {
                PipelineNode node = NodeRegistry.create(step.getType());
                node.deserialize(step.getData());
                nodes.add(node);
            } catch (RuntimeException exception) {
                BotManagerMod.LOGGER.error("Failed to load pipeline node {}", step.getType(), exception);
                log("Skipped invalid node: " + step.getType());
            }
        }
        graph.setNodes(nodes);

        List<PipelineGraph.Connection> connections = new ArrayList<>();
        if (connectionConfigs != null) {
            for (PipelineConnectionConfig connectionConfig : connectionConfigs) {
                if (connectionConfig == null) {
                    continue;
                }
                connections.add(new PipelineGraph.Connection(connectionConfig.getFrom(), connectionConfig.getTo()));
            }
        }
        graph.setConnections(connections);
    }

    public List<PipelineStepConfig> snapshotPipeline() {
        return graph.getNodes().stream()
            .map(node -> new PipelineStepConfig(NodeRegistry.getTypeFor(node), node.serialize()))
            .toList();
    }

    public List<PipelineConnectionConfig> snapshotConnections() {
        return graph.getConnections().stream()
            .map(connection -> new PipelineConnectionConfig(connection.from(), connection.to()))
            .toList();
    }

    public PipelineGraph getGraph() {
        return graph;
    }

    public PipelineNode getCurrentNode() {
        return currentNode;
    }

    public String getCurrentNodeName() {
        return currentNode != null ? NodeRegistry.getDisplayNameFor(currentNode) : "None";
    }

    public State getState() {
        return state;
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    public boolean isRunning() {
        return state == State.RUNNING;
    }

    public boolean isSkipFailedNodes() {
        return skipFailedNodes;
    }

    public void setSkipFailedNodes(boolean skipFailedNodes) {
        if (skipFailedNodes) {
            BotManagerMod.LOGGER.warn("skipFailedNodes is disabled until safe failure routing is implemented");
        }
        this.skipFailedNodes = false;
    }

    public List<String> getRecentLogs() {
        return List.copyOf(logs);
    }

    public int getNodeTicks() {
        return nodeTicks;
    }

    public long getSessionStartTime() {
        return sessionStartTime;
    }

    public int getBlocksMined() {
        return blocksMined;
    }

    public void onBlockMined() {
        if (state == State.RUNNING) {
            blocksMined++;
        }
    }

    public void onBlocksMined(int amount) {
        if (state != State.RUNNING || amount <= 0) {
            return;
        }
        blocksMined += amount;
    }

    private void advance(MinecraftClient client) {
        if (currentNode != null) {
            if (!safeStopCurrentNode(client, "advance")) {
                return;
            }

            // Check if we just finished an END node
            if (currentNode.getRole() == NodeRole.END) {
                state = State.IDLE;
                currentNode = null;
                log("Pipeline complete (at END node)");
                return;
            }
        }

        // Follow the wire
        PipelineNode nextNode = graph.getNextNode(currentNode);
        
        if (nextNode == null) {
            state = State.IDLE;
            currentNode = null;
            log("Pipeline complete (No more connections)");
            return;
        }

        currentNode = nextNode;
        currentIndex = graph.getNodes().indexOf(currentNode);
        currentNode.reset();
        try {
            currentNode.onStart(client);
        } catch (RuntimeException exception) {
            handleNodeException(client, "start", exception);
            return;
        }
        nodeTicks = 0;
        log("Advanced to " + NodeRegistry.getDisplayNameFor(currentNode));
    }

    private void handleFailure(MinecraftClient client) {
        String detail = currentNode != null ? currentNode.getStatusDetail() : "Unknown failure";
        log("Node failed: " + detail);

        if (!safeStopCurrentNode(client, "failure")) {
            return;
        }
        state = State.IDLE;
        currentNode = null;
        currentIndex = -1;
        nodeTicks = 0;
    }

    private void handleNodeException(MinecraftClient client, String phase, RuntimeException exception) {
        String nodeName = currentNode != null ? NodeRegistry.getDisplayNameFor(currentNode) : "Unknown node";
        BotManagerMod.LOGGER.error("Pipeline node {} crashed during {}", nodeName, phase, exception);

        try {
            if (currentNode != null) {
                currentNode.onStop(client);
            }
        } catch (RuntimeException stopException) {
            BotManagerMod.LOGGER.error("Failed to stop node {} cleanly after crash", nodeName, stopException);
        }

        state = State.IDLE;
        currentNode = null;
        currentIndex = -1;
        nodeTicks = 0;
        log("Node crashed during " + phase + ": " + nodeName);
    }

    private boolean safeStopCurrentNode(MinecraftClient client, String reason) {
        if (currentNode == null) {
            return true;
        }
        try {
            currentNode.onStop(client);
            return true;
        } catch (RuntimeException exception) {
            handleNodeException(client, "stop (" + reason + ")", exception);
            return false;
        }
    }

    private void log(String message) {
        statusMessage = message;
        while (logs.size() >= 6) {
            logs.removeFirst();
        }
        logs.addLast(message);
    }
}
