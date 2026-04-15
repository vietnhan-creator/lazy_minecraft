package dev.nhann.botmanager.nodes;

import java.lang.reflect.Field;
import net.minecraft.client.MinecraftClient;
import dev.nhann.botmanager.runtime.station.InteractionRangeResolver;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

public final class BlockInteractionHelper {
    private static final double[] AIM_POINT_OFFSETS = { 0.0D, 0.32D, -0.32D, 0.48D, -0.48D };
    private static final Field LAST_YAW_FIELD = resolveEntityRotationField("lastYaw", "field_5982");
    private static final Field LAST_PITCH_FIELD = resolveEntityRotationField("lastPitch", "field_6004");
    private static BlockPos activeBreakingPos;

    private BlockInteractionHelper() {
    }

    public static boolean isBlockVisible(MinecraftClient client, BlockPos pos) {
        return findVisibleHit(client, pos) != null;
    }

    public static boolean faceBlock(MinecraftClient client, BlockPos pos) {
        return findVisibleHitAfterFacing(client, pos) != null;
    }

    public static boolean canBreakVisibleBlock(MinecraftClient client, BlockPos pos) {
        if (client == null || client.player == null || pos == null) {
            return false;
        }

        BlockHitResult hit = findVisibleHit(client, pos);
        if (hit == null) {
            return false;
        }

        double reachDistance = InteractionRangeResolver.getBlockInteractionRange(client);
        return client.player.getEyePos().squaredDistanceTo(hit.getPos()) <= reachDistance * reachDistance;
    }

    public static boolean canInteractVisibleBlock(MinecraftClient client, BlockPos pos, double safetyMargin) {
        if (client == null || client.player == null || pos == null) {
            return false;
        }
        BlockHitResult hit = findVisibleHit(client, pos);
        return hit != null && InteractionRangeResolver.isWithinBlockInteractionRange(client, hit.getPos(), safetyMargin);
    }

    public static boolean breakVisibleBlock(MinecraftClient client, BlockPos pos) {
        if (client == null || client.player == null || client.world == null || client.interactionManager == null || pos == null) {
            return false;
        }
        if (client.world.getBlockState(pos).isAir()) {
            resetBlockBreaking(client);
            return true;
        }

        BlockHitResult hit = findVisibleHitAfterFacing(client, pos);
        if (hit == null) {
            return false;
        }
        if (!canBreakHit(client, hit)) {
            return false;
        }

        boolean targetChanged = activeBreakingPos == null || !activeBreakingPos.equals(pos);
        boolean startedBreaking = false;
        if (targetChanged) {
            resetBlockBreaking(client);
            startedBreaking = client.interactionManager.attackBlock(pos, hit.getSide());
            activeBreakingPos = pos.toImmutable();
        } else if (!client.interactionManager.isBreakingBlock()) {
            startedBreaking = client.interactionManager.attackBlock(pos, hit.getSide());
        }

        boolean progressed = client.interactionManager.updateBlockBreakingProgress(pos, hit.getSide());
        client.player.swingHand(Hand.MAIN_HAND);
        if (client.world.getBlockState(pos).isAir()) {
            resetBlockBreaking(client);
        } else {
            activeBreakingPos = pos.toImmutable();
        }
        return startedBreaking || progressed || client.interactionManager.isBreakingBlock();
    }

    public static void resetBlockBreaking(MinecraftClient client) {
        activeBreakingPos = null;
        if (client == null || client.interactionManager == null) {
            return;
        }
        client.interactionManager.cancelBlockBreaking();
    }

    public static BlockHitResult findVisibleHit(MinecraftClient client, BlockPos pos) {
        if (client == null || client.player == null || client.world == null || pos == null) {
            return null;
        }

        Vec3d eyePos = client.player.getEyePos();
        for (Vec3d point : getBlockAimPoints(pos)) {
            BlockHitResult hit = raycast(client, eyePos, point);
            if (matchesTarget(hit, pos)) {
                return hit;
            }
        }
        return null;
    }

    public static BlockHitResult findVisibleHitAfterFacing(MinecraftClient client, BlockPos pos) {
        BlockHitResult visibleHit = findVisibleHit(client, pos);
        if (visibleHit == null || client == null || client.player == null) {
            return null;
        }

        applyPlayerRotation(client, visibleHit.getPos());
        BlockHitResult confirmedHit = raycast(client, client.player.getEyePos(), visibleHit.getPos());
        if (matchesTarget(confirmedHit, pos)) {
            return confirmedHit;
        }

        BlockHitResult retryHit = findVisibleHit(client, pos);
        if (retryHit == null) {
            return null;
        }

        applyPlayerRotation(client, retryHit.getPos());
        confirmedHit = raycast(client, client.player.getEyePos(), retryHit.getPos());
        return matchesTarget(confirmedHit, pos) ? confirmedHit : null;
    }

    private static Vec3d[] getBlockAimPoints(BlockPos pos) {
        Vec3d center = Vec3d.ofCenter(pos);
        Vec3d[] points = new Vec3d[AIM_POINT_OFFSETS.length * AIM_POINT_OFFSETS.length * AIM_POINT_OFFSETS.length];
        int index = 0;
        for (double yOffset : AIM_POINT_OFFSETS) {
            for (double xOffset : AIM_POINT_OFFSETS) {
                for (double zOffset : AIM_POINT_OFFSETS) {
                    points[index++] = center.add(xOffset, yOffset, zOffset);
                }
            }
        }
        return points;
    }

    private static void applyPlayerRotation(MinecraftClient client, Vec3d targetVec) {
        if (client == null || client.player == null || targetVec == null) {
            return;
        }

        Vec3d eyePos = client.player.getEyePos();
        double dx = targetVec.x - eyePos.x;
        double dy = targetVec.y - eyePos.y;
        double dz = targetVec.z - eyePos.z;
        double horizontalDistance = Math.sqrt(dx * dx + dz * dz);
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float targetPitch = (float) Math.toDegrees(Math.atan2(-dy, horizontalDistance));

        client.player.setYaw(targetYaw);
        client.player.setPitch(targetPitch);
        syncPlayerRotationHistory(client, targetYaw, targetPitch);
    }

    static void syncPlayerRotationHistory(MinecraftClient client, float targetYaw, float targetPitch) {
        if (client == null || client.player == null) {
            return;
        }
        writeEntityRotationField(LAST_YAW_FIELD, client.player, targetYaw);
        writeEntityRotationField(LAST_PITCH_FIELD, client.player, targetPitch);
    }

    private static Field resolveEntityRotationField(String... candidateNames) {
        if (candidateNames == null) {
            return null;
        }

        for (String candidateName : candidateNames) {
            if (candidateName == null || candidateName.isBlank()) {
                continue;
            }
            try {
                Field field = net.minecraft.entity.Entity.class.getDeclaredField(candidateName);
                field.setAccessible(true);
                return field;
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return null;
    }

    private static void writeEntityRotationField(Field field, net.minecraft.entity.Entity entity, float value) {
        if (field == null || entity == null) {
            return;
        }
        try {
            field.setFloat(entity, value);
        } catch (IllegalAccessException ignored) {
        }
    }

    private static BlockHitResult raycast(MinecraftClient client, Vec3d start, Vec3d end) {
        if (client == null || client.world == null || client.player == null || start == null || end == null) {
            return null;
        }

        return client.world.raycast(new RaycastContext(
            start,
            end,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            client.player
        ));
    }

    private static boolean matchesTarget(BlockHitResult hit, BlockPos targetPos) {
        return hit != null && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(targetPos);
    }

    private static boolean canBreakHit(MinecraftClient client, BlockHitResult hit) {
        return client != null
            && client.player != null
            && hit != null
            && InteractionRangeResolver.isWithinBlockInteractionRange(client, hit.getPos(), 0.0D);
    }
}
