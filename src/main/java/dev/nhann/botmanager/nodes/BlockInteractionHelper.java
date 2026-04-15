package dev.nhann.botmanager.nodes;

import dev.nhann.botmanager.runtime.station.InteractionRangeResolver;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

public final class BlockInteractionHelper {
    private static final double[] AIM_POINT_OFFSETS = { 0.0D, 0.32D, -0.32D, 0.48D, -0.48D };
    private static final double[] FACE_AIM_OFFSETS = { 0.0D, 0.22D, -0.22D, 0.36D, -0.36D };
    private static final double FACE_SURFACE_EPSILON = 1.0E-3D;
    private static final Direction[] PLACEMENT_FACES = {
        Direction.UP,
        Direction.NORTH,
        Direction.SOUTH,
        Direction.WEST,
        Direction.EAST,
        Direction.DOWN
    };
    private static BlockPos activeBreakingPos;

    private BlockInteractionHelper() {
    }

    public static boolean isBlockVisible(MinecraftClient client, BlockPos pos) {
        return findVisibleHit(client, pos) != null;
    }

    public static boolean faceBlock(MinecraftClient client, BlockPos pos) {
        BlockHitResult hit = findVisibleHit(client, pos);
        if (hit == null) {
            return false;
        }
        applyPlayerRotation(client, hit.getPos());
        return true;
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

    public static boolean canPlaceBlock(MinecraftClient client, BlockPos placePos, double safetyMargin) {
        return findPlacementHit(client, placePos, safetyMargin) != null;
    }

    public static boolean breakVisibleBlock(MinecraftClient client, BlockPos pos) {
        if (client == null || client.player == null || client.world == null || client.interactionManager == null || pos == null) {
            setAttackPressed(client, false);
            return false;
        }
        if (client.world.getBlockState(pos).isAir()) {
            resetBlockBreaking(client);
            return true;
        }

        BlockHitResult hit = findVisibleHitAfterFacing(client, pos);
        if (hit == null) {
            setAttackPressed(client, false);
            return false;
        }
        if (!canBreakHit(client, hit)) {
            setAttackPressed(client, false);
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
        boolean activelyBreaking = startedBreaking || progressed || client.interactionManager.isBreakingBlock();
        setAttackPressed(client, activelyBreaking);
        if (startedBreaking) {
            client.player.swingHand(Hand.MAIN_HAND);
        }
        if (client.world.getBlockState(pos).isAir()) {
            resetBlockBreaking(client);
        } else {
            activeBreakingPos = pos.toImmutable();
        }
        return activelyBreaking;
    }

    public static BlockHitResult findPlacementHitAfterFacing(MinecraftClient client, BlockPos placePos) {
        BlockHitResult placementHit = findPlacementHit(client, placePos, 0.0D);
        if (placementHit == null) {
            return null;
        }

        applyPlayerRotation(client, placementHit.getPos());
        return InteractionRangeResolver.isWithinBlockInteractionRange(client, placementHit.getPos(), 0.0D)
            ? placementHit
            : null;
    }

    public static void resetBlockBreaking(MinecraftClient client) {
        activeBreakingPos = null;
        setAttackPressed(client, false);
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
        return canBreakHit(client, visibleHit) ? visibleHit : null;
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
        client.player.setHeadYaw(targetYaw);
        client.player.setBodyYaw(targetYaw);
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

    private static void setAttackPressed(MinecraftClient client, boolean pressed) {
        if (client == null || client.options == null) {
            return;
        }
        client.options.attackKey.setPressed(pressed);
    }

    private static boolean canBreakHit(MinecraftClient client, BlockHitResult hit) {
        return client != null
            && client.player != null
            && hit != null
            && InteractionRangeResolver.isWithinBlockInteractionRange(client, hit.getPos(), 0.0D);
    }

    private static BlockHitResult findPlacementHit(MinecraftClient client, BlockPos placePos, double safetyMargin) {
        if (client == null || client.player == null || client.world == null || placePos == null) {
            return null;
        }

        Vec3d eyePos = client.player.getEyePos();
        for (Direction side : PLACEMENT_FACES) {
            BlockPos anchorPos = placePos.offset(side.getOpposite());
            if (!canUsePlacementAnchor(client, anchorPos)) {
                continue;
            }

            for (Vec3d aimPoint : getFaceAimPoints(anchorPos, side)) {
                BlockHitResult hit = raycast(client, eyePos, aimPoint);
                if (matchesFace(hit, anchorPos, side)
                    && InteractionRangeResolver.isWithinBlockInteractionRange(client, hit.getPos(), safetyMargin)) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static boolean canUsePlacementAnchor(MinecraftClient client, BlockPos pos) {
        if (client == null || client.world == null || pos == null) {
            return false;
        }

        var state = client.world.getBlockState(pos);
        return !state.isAir()
            && !state.isReplaceable()
            && client.world.getFluidState(pos).isEmpty();
    }

    private static Vec3d[] getFaceAimPoints(BlockPos pos, Direction face) {
        Vec3d center = Vec3d.ofCenter(pos);
        Vec3d normal = Vec3d.of(face.getVector()).multiply(0.5D - FACE_SURFACE_EPSILON);
        Vec3d axisA;
        Vec3d axisB;

        switch (face.getAxis()) {
            case X -> {
                axisA = new Vec3d(0.0D, 1.0D, 0.0D);
                axisB = new Vec3d(0.0D, 0.0D, 1.0D);
            }
            case Y -> {
                axisA = new Vec3d(1.0D, 0.0D, 0.0D);
                axisB = new Vec3d(0.0D, 0.0D, 1.0D);
            }
            case Z -> {
                axisA = new Vec3d(1.0D, 0.0D, 0.0D);
                axisB = new Vec3d(0.0D, 1.0D, 0.0D);
            }
            default -> throw new IllegalStateException("Unexpected axis: " + face.getAxis());
        }

        Vec3d[] points = new Vec3d[FACE_AIM_OFFSETS.length * FACE_AIM_OFFSETS.length];
        int index = 0;
        for (double offsetA : FACE_AIM_OFFSETS) {
            for (double offsetB : FACE_AIM_OFFSETS) {
                points[index++] = center
                    .add(normal)
                    .add(axisA.multiply(offsetA))
                    .add(axisB.multiply(offsetB));
            }
        }
        return points;
    }

    private static boolean matchesFace(BlockHitResult hit, BlockPos targetPos, Direction face) {
        return matchesTarget(hit, targetPos) && hit.getSide() == face;
    }
}
