package dev.nhann.botmanager.nodes;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

@BotNode(type = "goto", displayName = "Go To", icon = "GO", category = "Navigation")
public class GotoNode extends AbstractPipelineNode {
    private static final int BARITONE_SETTLE_TICKS = 5;
    private static final int STUCK_TICKS = 120;

    private int targetX;
    private int targetY;
    private int targetZ;
    private int toleranceBlocks = 1;

    private int runningTicks;
    private int doneConfirmationTicks;
    private int stagnantTicks;
    private double bestDistanceSq = Double.MAX_VALUE;
    private BlockPos lastBlockPos = BlockPos.ORIGIN;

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

        setStatus(NodeStatus.RUNNING, "Starting Baritone path");
        lastBlockPos = client.player.getBlockPos();
        bestDistanceSq = distanceSq(client);

        BaritoneAPI.getProvider().getPrimaryBaritone()
            .getCustomGoalProcess()
            .setGoalAndPath(new GoalNear(new BlockPos(targetX, targetY, targetZ), toleranceBlocks));
    }

    @Override
    public void onTick(MinecraftClient client) {
        if (getStatus() != NodeStatus.RUNNING || client.player == null) {
            return;
        }

        runningTicks++;
        double currentDistanceSq = distanceSq(client);
        boolean pathing = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().isPathing();

        if (currentDistanceSq + 0.1D < bestDistanceSq) {
            bestDistanceSq = currentDistanceSq;
            stagnantTicks = 0;
        } else {
            stagnantTicks++;
        }

        BlockPos currentBlockPos = client.player.getBlockPos();
        if (!currentBlockPos.equals(lastBlockPos)) {
            lastBlockPos = currentBlockPos;
            stagnantTicks = 0;
        }

        boolean withinTolerance = currentDistanceSq <= (double) toleranceBlocks * (double) toleranceBlocks;
        if (runningTicks > BARITONE_SETTLE_TICKS && withinTolerance && !pathing) {
            doneConfirmationTicks++;
            if (doneConfirmationTicks >= BARITONE_SETTLE_TICKS) {
                setStatus(NodeStatus.SUCCESS, "Reached target");
            }
            return;
        }

        doneConfirmationTicks = 0;

        if (runningTicks > 40 && !withinTolerance && !pathing) {
            setStatus(NodeStatus.FAILURE, "Baritone stopped before goal");
            return;
        }

        if (stagnantTicks > STUCK_TICKS && !withinTolerance) {
            setStatus(NodeStatus.FAILURE, "Movement stalled");
            return;
        }

        setStatus(NodeStatus.RUNNING, "Distance " + Math.round(Math.sqrt(currentDistanceSq)) + "m");
    }

    @Override
    public void onStop(MinecraftClient client) {
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
    }

    @Override
    public void reset() {
        runningTicks = 0;
        doneConfirmationTicks = 0;
        stagnantTicks = 0;
        bestDistanceSq = Double.MAX_VALUE;
        lastBlockPos = BlockPos.ORIGIN;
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
                "Tolerance",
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
