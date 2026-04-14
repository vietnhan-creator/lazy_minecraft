package dev.nhann.botmanager.nodes;

import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class NodeRegistry {
    private static final Map<String, Class<? extends PipelineNode>> NODES = new LinkedHashMap<>();

    private NodeRegistry() {
    }

    public static void init() {
        NODES.clear();
        register(GotoNode.class);
        register(StoreNode.class);
        register(TakeNode.class);
        register(AutoMineNode.class);
        register(AutoCraftNode.class);
        register(AutoSmeltNode.class);
    }

    public static void register(Class<? extends PipelineNode> nodeClass) {
        BotNode annotation = nodeClass.getAnnotation(BotNode.class);
        if (annotation != null) {
            NODES.put(annotation.type(), nodeClass);
        }
    }

    public static PipelineNode create(String type) {
        Class<? extends PipelineNode> nodeClass = NODES.get(type);
        if (nodeClass == null) {
            throw new IllegalArgumentException("Unknown node type: " + type);
        }

        try {
            return nodeClass.getDeclaredConstructor().newInstance();
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException | NoSuchMethodException exception) {
            throw new IllegalStateException("Failed to create node for type: " + type, exception);
        }
    }

    public static java.util.List<BotNode> getAllMeta() {
        return NODES.values().stream()
            .map(nodeClass -> nodeClass.getAnnotation(BotNode.class))
            .toList();
    }

    public static String getTypeFor(PipelineNode node) {
        BotNode annotation = node.getClass().getAnnotation(BotNode.class);
        return annotation != null ? annotation.type() : "unknown";
    }

    public static String getDisplayNameFor(PipelineNode node) {
        BotNode annotation = node.getClass().getAnnotation(BotNode.class);
        return annotation != null ? annotation.displayName() : node.getClass().getSimpleName();
    }
}
