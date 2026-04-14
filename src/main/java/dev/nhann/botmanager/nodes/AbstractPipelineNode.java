package dev.nhann.botmanager.nodes;

import java.util.Map;

public abstract class AbstractPipelineNode implements PipelineNode {
    private NodeStatus status = NodeStatus.IDLE;
    private String statusDetail = "Idle";
    private int timeoutTicks = 6000;
    private NodeRole role = NodeRole.NORMAL;
    
    // Editor metadata (non-functional)
    private int editorX = 100;
    private int editorY = 100;

    public int getEditorX() { return editorX; }
    public void setEditorX(int x) { this.editorX = x; }
    public int getEditorY() { return editorY; }
    public void setEditorY(int y) { this.editorY = y; }

    @Override
    public NodeRole getRole() {
        return role;
    }

    @Override
    public void setRole(NodeRole role) {
        this.role = role;
    }

    @Override
    public NodeStatus getStatus() {
        return status;
    }

    @Override
    public String getStatusDetail() {
        return statusDetail;
    }

    @Override
    public int getTimeoutTicks() {
        return timeoutTicks;
    }

    protected void setStatus(NodeStatus status, String statusDetail) {
        this.status = status;
        this.statusDetail = statusDetail;
    }

    protected void setTimeoutTicks(int timeoutTicks) {
        this.timeoutTicks = timeoutTicks;
    }

    @Override
    public Map<String, Object> serialize() {
        return Map.of(
            "role", role.name(),
            "editorX", editorX,
            "editorY", editorY
        );
    }

    @Override
    public void deserialize(Map<String, Object> data) {
        this.role = NodeRole.valueOf(readString(data, "role", "NORMAL"));
        this.editorX = readInt(data, "editorX", 100);
        this.editorY = readInt(data, "editorY", 100);
    }

    protected int readInt(Map<String, Object> data, String key, int fallback) {
        Object value = data.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String stringValue) {
            try {
                return Integer.parseInt(stringValue);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    protected String readString(Map<String, Object> data, String key, String fallback) {
        Object value = data.get(key);
        return value instanceof String stringValue ? stringValue : fallback;
    }
}

