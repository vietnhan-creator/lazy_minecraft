package dev.nhann.botmanager.nodes;

import java.util.List;
import java.util.Map;
import net.minecraft.client.MinecraftClient;

public interface PipelineNode {
    NodeRole getRole();
    void setRole(NodeRole role);

    default boolean isInterruptActive() { return false; }
    default boolean shouldInterrupt() { return false; }

    void onStart(MinecraftClient client);
    void onTick(MinecraftClient client);
    void onStop(MinecraftClient client);
    void reset();

    NodeStatus getStatus();
    String getStatusDetail();
    int getTimeoutTicks();
    List<NodeSetting> getSettings();

    Map<String, Object> serialize();
    void deserialize(Map<String, Object> data);

    default void setSetting(String key, Object value) {}
}
