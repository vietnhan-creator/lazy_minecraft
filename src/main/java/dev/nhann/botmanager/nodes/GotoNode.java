package dev.nhann.botmanager.nodes;

import baritone.api.pathing.goals.GoalNear;
import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.orchestrator.InputLockManager;
import dev.nhann.botmanager.runtime.navigation.NavigationHandle;
import dev.nhann.botmanager.runtime.navigation.NavigationListener;
import dev.nhann.botmanager.runtime.navigation.NavigationRequest;
import dev.nhann.botmanager.runtime.navigation.NavigationSessionState;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

@BotNode(type = "goto", displayName = "Go To", icon = "GO", category = "Navigation")
public class GotoNode extends AbstractPipelineNode {
    private int targetX;
    private int targetY;
    private int targetZ;
    private int toleranceBlocks = 1;

    private NavigationHandle navigationHandle;
    private NavigationSessionState latestNavigationState;
    private String lastNavigationDetail = "Idle";

    public GotoNode() {
    }

    public GotoNode(BlockPos target, int toleranceBlocks) {
        this.targetX = target.getX();
        this.targetY = target.getY();
        this.targetZ = target.getZ();
        this.toleranceBlocks = toleranceBlocks;
    }

    @Override
    public void onStart(MinecraftClient client) {
        reset();
        if (client.player == null) {
            setStatus(NodeStatus.FAILURE, "Player unavailable");
            return;
        }
        setStatus(NodeStatus.RUNNING, "Awaiting input lock...");
    }

    @Override
    public void onTick(MinecraftClient client) {
        if (getStatus() != NodeStatus.RUNNING || client.player == null) {
            return;
        }

        InputLockManager lockManager = BotManagerMod.getInputLockManager();
        if (!lockManager.tryAcquire(this, InputLockManager.Priority.NORMAL)) {
            pauseForInputLock();
            setStatus(NodeStatus.RUNNING, "Awaiting input lock...");
            return;
        }
        lockManager.refresh(this);

        if (navigationHandle == null) {
            if (latestNavigationState == NavigationSessionState.REACHED) {
                setStatus(NodeStatus.SUCCESS, "Reached target");
                return;
            }
            if (latestNavigationState == NavigationSessionState.STUCK) {
                setStatus(NodeStatus.FAILURE, "Movement stalled");
                return;
            }
            if (latestNavigationState == NavigationSessionState.FAILED) {
                setStatus(NodeStatus.FAILURE, "Baritone stopped before goal");
                return;
            }
            if (latestNavigationState == NavigationSessionState.INVALIDATED) {
                setStatus(NodeStatus.FAILURE, "Goal became invalid");
                return;
            }
            startNavigation();
            setStatus(NodeStatus.RUNNING, lastNavigationDetail);
            return;
        }

        if (latestNavigationState == NavigationSessionState.REACHED) {
            setStatus(NodeStatus.SUCCESS, "Reached target");
            return;
        }
        if (latestNavigationState == NavigationSessionState.STUCK) {
            setStatus(NodeStatus.FAILURE, "Movement stalled");
            return;
        }
        if (latestNavigationState == NavigationSessionState.FAILED) {
            setStatus(NodeStatus.FAILURE, "Baritone stopped before goal");
            return;
        }
        if (latestNavigationState == NavigationSessionState.INVALIDATED) {
            setStatus(NodeStatus.FAILURE, "Goal became invalid");
            return;
        }
        if (latestNavigationState == NavigationSessionState.CANCELLED) {
            setStatus(NodeStatus.FAILURE, "Navigation cancelled");
            return;
        }

        double currentDistanceSq = distanceSq(client);
        if (latestNavigationState == NavigationSessionState.CALCULATING_PATH) {
            setStatus(NodeStatus.RUNNING, "Calculating path...");
        } else {
            setStatus(NodeStatus.RUNNING, "Executing path... " + Math.round(Math.sqrt(currentDistanceSq)) + "m");
        }
    }

    @Override
    public void onStop(MinecraftClient client) {
        if (navigationHandle != null) {
            BotManagerMod.getNavigationController().cancel(navigationHandle);
            navigationHandle = null;
        }
        BotManagerMod.getInputLockManager().release(this);
    }

    @Override
    public void reset() {
        navigationHandle = null;
        latestNavigationState = null;
        lastNavigationDetail = "Idle";
        setStatus(NodeStatus.IDLE, "Idle");
    }

    @Override
    public List<NodeSetting> getSettings() {
        return List.of(
            new NodeSetting("targetX", "Target X", NodeSetting.Kind.INTEGER, "Target X coordinate", targetX, List.of()),
            new NodeSetting("targetY", "Target Y", NodeSetting.Kind.INTEGER, "Target Y coordinate", targetY, List.of()),
            new NodeSetting("targetZ", "Target Z", NodeSetting.Kind.INTEGER, "Target Z coordinate", targetZ, List.of()),
            new NodeSetting(
                "toleranceBlocks",
                "Arrival Range",
                NodeSetting.Kind.INTEGER,
                "Goal tolerance in blocks",
                toleranceBlocks,
                List.of()
            )
        );
    }

    @Override
    public Map<String, Object> serialize() {
        Map<String, Object> data = new LinkedHashMap<>(super.serialize());
        data.put("targetX", targetX);
        data.put("targetY", targetY);
        data.put("targetZ", targetZ);
        data.put("toleranceBlocks", toleranceBlocks);
        return data;
    }

    @Override
    public void deserialize(Map<String, Object> data) {
        super.deserialize(data);
        targetX = readInt(data, "targetX", targetX);
        targetY = readInt(data, "targetY", targetY);
        targetZ = readInt(data, "targetZ", targetZ);
        toleranceBlocks = Math.max(1, readInt(data, "toleranceBlocks", toleranceBlocks));
    }

    @Override
    public void setSetting(String key, Object value) {
        if ("targetX".equals(key)) this.targetX = coerceInt(value, targetX);
        if ("targetY".equals(key)) this.targetY = coerceInt(value, targetY);
        if ("targetZ".equals(key)) this.targetZ = coerceInt(value, targetZ);
        if ("toleranceBlocks".equals(key)) this.toleranceBlocks = Math.max(1, coerceInt(value, toleranceBlocks));
    }

    private double distanceSq(MinecraftClient client) {
        return client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(new BlockPos(targetX, targetY, targetZ)));
    }

    private void startNavigation() {
        BlockPos goalPos = new BlockPos(targetX, targetY, targetZ);
        navigationHandle = BotManagerMod.getNavigationController().start(
            NavigationRequest.builder(this, new GoalNear(goalPos, toleranceBlocks), "Going to target")
                .completionChecker(mc -> mc != null
                    && mc.player != null
                    && distanceSq(mc) <= (double) toleranceBlocks * (double) toleranceBlocks)
                .distanceSqProvider(this::distanceSq)
                .build(),
            new NavigationListener() {
                @Override
                public void onCalculatingPath(NavigationHandle handle) {
                    latestNavigationState = NavigationSessionState.CALCULATING_PATH;
                    lastNavigationDetail = "Calculating path...";
                }

                @Override
                public void onExecuting(NavigationHandle handle) {
                    latestNavigationState = NavigationSessionState.EXECUTING;
                    lastNavigationDetail = "Executing path...";
                }

                @Override
                public void onReached(NavigationHandle handle) {
                    latestNavigationState = NavigationSessionState.REACHED;
                    lastNavigationDetail = "Reached target";
                }

                @Override
                public void onStuck(NavigationHandle handle) {
                    latestNavigationState = NavigationSessionState.STUCK;
                    lastNavigationDetail = "Movement stalled";
                }

                @Override
                public void onFailed(NavigationHandle handle) {
                    latestNavigationState = NavigationSessionState.FAILED;
                    lastNavigationDetail = "Baritone stopped before goal";
                }

                @Override
                public void onInvalidated(NavigationHandle handle) {
                    latestNavigationState = NavigationSessionState.INVALIDATED;
                    lastNavigationDetail = "Goal became invalid";
                }

                @Override
                public void onCancelled(NavigationHandle handle) {
                    latestNavigationState = NavigationSessionState.CANCELLED;
                    lastNavigationDetail = "Navigation cancelled";
                    navigationHandle = null;
                }
            }
        );
    }

    private void pauseForInputLock() {
        if (navigationHandle != null) {
            BotManagerMod.getNavigationController().cancel(navigationHandle);
            navigationHandle = null;
        }
        latestNavigationState = null;
        lastNavigationDetail = "Awaiting input lock...";
    }

    private int coerceInt(Object value, int fallback) {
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
}
