package dev.nhann.botmanager.nodes;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

public final class BlockInteractionHelper {
    private static final double AIM_POINT_OFFSET = 0.45D;

    private BlockInteractionHelper() {
    }

    public static boolean isBlockVisible(MinecraftClient client, BlockPos pos) {
        return findVisibleHit(client, pos) != null;
    }

    public static boolean faceBlock(MinecraftClient client, BlockPos pos) {
        return findVisibleHitAfterFacing(client, pos) != null;
    }

    public static boolean breakVisibleBlock(MinecraftClient client, BlockPos pos) {
        if (client == null || client.player == null || client.world == null || client.interactionManager == null || pos == null) {
            return false;
        }

        BlockHitResult hit = findVisibleHitAfterFacing(client, pos);
        if (hit == null) {
            return false;
        }

        client.interactionManager.updateBlockBreakingProgress(pos, hit.getSide());
        client.player.swingHand(Hand.MAIN_HAND);
        return true;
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
        return new Vec3d[] {
            center,
            center.add(0, AIM_POINT_OFFSET, 0),
            center.add(0, -AIM_POINT_OFFSET, 0),
            center.add(AIM_POINT_OFFSET, 0, 0),
            center.add(-AIM_POINT_OFFSET, 0, 0),
            center.add(0, 0, AIM_POINT_OFFSET),
            center.add(0, 0, -AIM_POINT_OFFSET)
        };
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

        try {
            java.lang.reflect.Field fYaw = net.minecraft.entity.Entity.class.getDeclaredField("prevYaw");
            java.lang.reflect.Field fPitch = net.minecraft.entity.Entity.class.getDeclaredField("prevPitch");
            fYaw.setAccessible(true);
            fPitch.setAccessible(true);
            fYaw.setFloat(client.player, targetYaw);
            fPitch.setFloat(client.player, targetPitch);
        } catch (Exception ignored) {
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
}
