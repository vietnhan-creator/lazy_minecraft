package dev.nhann.botmanager.runtime.station;

import baritone.api.pathing.goals.GoalNear;
import dev.nhann.botmanager.nodes.BlockInteractionHelper;
import dev.nhann.botmanager.runtime.navigation.NavigationController;
import dev.nhann.botmanager.runtime.navigation.NavigationCondition;
import dev.nhann.botmanager.runtime.navigation.NavigationHandle;
import dev.nhann.botmanager.runtime.navigation.NavigationListener;
import dev.nhann.botmanager.runtime.navigation.NavigationRequest;
import dev.nhann.botmanager.runtime.navigation.NavigationSessionState;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

public final class StationWorkflow {
    private static final int DEFAULT_SEARCH_RADIUS = 20;
    private static final int DEFAULT_PLACEMENT_RADIUS = 8;
    private static final int DEFAULT_OPEN_RETRY_TICKS = 10;
    private static final int DEFAULT_MAX_OPEN_ATTEMPTS = 6;
    private static final int DEFAULT_PLACE_RETRY_TICKS = 8;
    private static final int DEFAULT_MAX_PLACE_ATTEMPTS = 8;
    private static final int DEFAULT_STAND_POSITION_COOLDOWN_TICKS = 100;
    private static final int DEFAULT_STATION_POSITION_COOLDOWN_TICKS = 200;
    private static final double INTERACTION_SAFETY_MARGIN = 0.25D;

    public enum EnsureProgress {
        PENDING,
        READY,
        NEED_STATION_ITEM,
        FAILED
    }

    public enum CleanupProgress {
        PENDING,
        COMPLETE,
        FAILED
    }

    public record EnsureResult(EnsureProgress progress, String statusDetail) {
    }

    public record CleanupResult(CleanupProgress progress, String statusDetail) {
    }

    public record PlacementTarget(BlockPos placePos, BlockPos standPos) {
    }

    public interface Context {
        Object owner();

        String stationLabel();

        Block stationBlock();

        default int searchRadius() {
            return DEFAULT_SEARCH_RADIUS;
        }

        default int placementSearchRadius() {
            return DEFAULT_PLACEMENT_RADIUS;
        }

        StationUsePolicy usePolicy();

        boolean matchesOpenHandler(MinecraftClient client);

        void closeOpenHandler(MinecraftClient client);

        boolean isExistingStationUsable(MinecraftClient client, BlockPos pos);

        boolean hasStationItemAvailable(MinecraftClient client);

        boolean ensureStationItemReady(MinecraftClient client);
    }

    private enum Phase {
        IDLE,
        NAVIGATING_TO_STATION,
        NAVIGATING_TO_PLACEMENT,
        WAITING_FOR_PLACEMENT_ACK,
        OPENING,
        READY,
        CLEANUP_NAVIGATING,
        CLEANUP_BREAKING,
        FAILURE
    }

    private final NavigationController navigationController;
    private final WorldAckTracker ackTracker = new WorldAckTracker();
    private final Map<BlockPos, Integer> blockedStandPositions = new HashMap<>();
    private final Map<BlockPos, Integer> blockedStationPositions = new HashMap<>();

    private Phase phase = Phase.IDLE;
    private NavigationHandle navigationHandle;
    private NavigationSessionState latestNavigationState;
    private BlockPos stationPos;
    private BlockPos stationStandPos;
    private BlockPos placementPos;
    private BlockPos placementStandPos;
    private BlockPos cleanupTargetPos;
    private int placementAttempts;
    private int openAttempts;
    private int phaseTicks;
    private int workflowTicks;
    private boolean placedByUs;
    private boolean placementSneakHeld;
    private String failureDetail = "";

    public StationWorkflow(NavigationController navigationController) {
        this.navigationController = navigationController;
    }

    public void reset() {
        phase = Phase.IDLE;
        navigationHandle = null;
        latestNavigationState = null;
        stationPos = null;
        stationStandPos = null;
        placementPos = null;
        placementStandPos = null;
        cleanupTargetPos = null;
        placementAttempts = 0;
        openAttempts = 0;
        phaseTicks = 0;
        workflowTicks = 0;
        placedByUs = false;
        failureDetail = "";
        ackTracker.reset();
        blockedStandPositions.clear();
        blockedStationPositions.clear();
        placementSneakHeld = false;
    }

    public void onStop(MinecraftClient client) {
        ackTracker.reset();
        cleanupTargetPos = null;
        if (navigationHandle != null) {
            navigationController.cancel(navigationHandle);
            navigationHandle = null;
        }
        latestNavigationState = null;
        if (client != null) {
            BlockInteractionHelper.resetBlockBreaking(client);
            setPlacementSneak(client, false);
        }
        phase = Phase.IDLE;
        placementSneakHeld = false;
    }

    public EnsureResult tickEnsureReady(MinecraftClient client, Context context) {
        if (client == null || client.player == null || client.world == null || client.interactionManager == null || context == null) {
            failureDetail = "Client unavailable";
            phase = Phase.FAILURE;
            return new EnsureResult(EnsureProgress.FAILED, failureDetail);
        }

        workflowTicks++;
        phaseTicks++;
        pruneBlockedStandPositions();
        pruneBlockedStationPositions();
        if (placementSneakHeld && (phase != Phase.WAITING_FOR_PLACEMENT_ACK || placementPos == null)) {
            setPlacementSneak(client, false);
        }

        if (context.matchesOpenHandler(client) && isCurrentStationStillUsable(client, context) && isWithinInteractRange(client, stationPos)) {
            phase = Phase.READY;
            openAttempts = 0;
            return new EnsureResult(EnsureProgress.READY, "Using " + context.stationLabel() + "...");
        }

        if (context.matchesOpenHandler(client) && (!isCurrentStationStillUsable(client, context) || !isWithinInteractRange(client, stationPos))) {
            context.closeOpenHandler(client);
            phase = stationPos != null ? Phase.OPENING : Phase.IDLE;
            return new EnsureResult(EnsureProgress.PENDING, "Reacquiring " + context.stationLabel() + "...");
        }

        if (phase == Phase.FAILURE) {
            return new EnsureResult(EnsureProgress.FAILED, failureDetail);
        }

        if (!isCurrentStationStillUsable(client, context)) {
            clearStationSelection();
        }

        if (stationPos == null) {
            BlockPos existing = findNearbyUsableStation(client, context);
            if (existing != null) {
                selectStation(existing, findAdjacentStandPos(client, existing));
            }
        }

        if (stationPos != null) {
            EnsureResult existingStationResult = ensureOpenExistingStation(client, context);
            if (existingStationResult.progress() != EnsureProgress.FAILED) {
                return existingStationResult;
            }
            return fallbackToPlacedStation(client, context, existingStationResult.statusDetail());
        }

        if (!context.hasStationItemAvailable(client)) {
            return new EnsureResult(EnsureProgress.NEED_STATION_ITEM, "Need " + context.stationLabel() + " item");
        }

        if (!context.ensureStationItemReady(client)) {
            return new EnsureResult(EnsureProgress.PENDING, "Preparing " + context.stationLabel() + "...");
        }

        return ensurePlacedStation(client, context);
    }

    public boolean isReady(MinecraftClient client, Context context) {
        return phase == Phase.READY
            && context != null
            && context.matchesOpenHandler(client)
            && isCurrentStationStillUsable(client, context)
            && isWithinInteractRange(client, stationPos);
    }

    public CleanupResult tickCleanup(MinecraftClient client, Context context) {
        if (client == null || client.player == null || client.world == null || context == null) {
            return new CleanupResult(CleanupProgress.COMPLETE, "Cleanup skipped");
        }

        workflowTicks++;
        pruneBlockedStandPositions();
        pruneBlockedStationPositions();
        if (placementSneakHeld) {
            setPlacementSneak(client, false);
        }
        context.closeOpenHandler(client);

        BlockPos target = resolveCleanupTarget(client, context);
        if (target == null) {
            clearStationSelection();
            return new CleanupResult(CleanupProgress.COMPLETE, "No workstation cleanup needed");
        }

        cleanupTargetPos = target;
        BlockPos cleanupStandPos = findAdjacentStandPos(client, cleanupTargetPos);
        if (navigationHandle != null) {
            EnsureResult navigationResult = ensureNavigation(
                client,
                context.owner(),
                cleanupTargetPos,
                cleanupStandPos,
                "Returning to reclaim " + context.stationLabel() + "...",
                mc -> BlockInteractionHelper.canBreakVisibleBlock(mc, cleanupTargetPos),
                cleanupInvalidationChecker(context, cleanupTargetPos)
            );
            if (navigationResult.progress() == EnsureProgress.FAILED) {
                clearStationSelection();
                return new CleanupResult(CleanupProgress.FAILED, navigationResult.statusDetail());
            }
            if (navigationHandle != null) {
                phase = Phase.CLEANUP_NAVIGATING;
                return new CleanupResult(CleanupProgress.PENDING, navigationResult.statusDetail());
            }
            if (cleanupTargetPos == null || stationPos == null) {
                return new CleanupResult(CleanupProgress.PENDING, navigationResult.statusDetail());
            }
            cleanupStandPos = findAdjacentStandPos(client, cleanupTargetPos);
        }

        if (!isWithinInteractRange(client, cleanupTargetPos)) {
            if (cleanupStandPos == null) {
                clearStationSelection();
                return new CleanupResult(CleanupProgress.COMPLETE, context.stationLabel() + " vanished during cleanup");
            }

            EnsureResult navigationResult = ensureNavigation(
                client,
                context.owner(),
                cleanupTargetPos,
                cleanupStandPos,
                "Returning to reclaim " + context.stationLabel() + "...",
                mc -> BlockInteractionHelper.canBreakVisibleBlock(mc, cleanupTargetPos),
                cleanupInvalidationChecker(context, cleanupTargetPos)
            );
            if (navigationResult.progress() == EnsureProgress.FAILED) {
                clearStationSelection();
                return new CleanupResult(CleanupProgress.FAILED, navigationResult.statusDetail());
            }
            phase = Phase.CLEANUP_NAVIGATING;
            return new CleanupResult(CleanupProgress.PENDING, navigationResult.statusDetail());
        }

        phase = Phase.CLEANUP_BREAKING;
        if (!BlockInteractionHelper.breakVisibleBlock(client, cleanupTargetPos)) {
            EnsureResult repositionResult = repositionForInteraction(
                client,
                context.owner(),
                cleanupTargetPos,
                "Repositioning to reclaim " + context.stationLabel() + "...",
                mc -> BlockInteractionHelper.canBreakVisibleBlock(mc, cleanupTargetPos),
                cleanupInvalidationChecker(context, cleanupTargetPos)
            );
            if (repositionResult != null) {
                if (repositionResult.progress() == EnsureProgress.FAILED) {
                    clearStationSelection();
                    return new CleanupResult(CleanupProgress.FAILED, repositionResult.statusDetail());
                }
                if (navigationHandle != null) {
                    phase = Phase.CLEANUP_NAVIGATING;
                }
                return new CleanupResult(CleanupProgress.PENDING, repositionResult.statusDetail());
            }
            return new CleanupResult(CleanupProgress.PENDING, "Aligning to reclaim " + context.stationLabel() + "...");
        }

        if (client.world.getBlockState(cleanupTargetPos).isAir()) {
            clearStationSelection();
            return new CleanupResult(CleanupProgress.COMPLETE, context.stationLabel() + " reclaimed");
        }
        return new CleanupResult(CleanupProgress.PENDING, "Recycling " + context.stationLabel() + "...");
    }

    public BlockPos getStationPos() {
        return stationPos != null ? stationPos.toImmutable() : null;
    }

    public boolean placedByUs() {
        return placedByUs;
    }

    private EnsureResult ensureOpenExistingStation(MinecraftClient client, Context context) {
        stationStandPos = stationStandPos != null ? stationStandPos : findAdjacentStandPos(client, stationPos);

        if (navigationHandle != null) {
            EnsureResult navigationResult = ensureNavigation(
                client,
                context.owner(),
                stationPos,
                stationStandPos,
                "Moving to " + context.stationLabel() + "...",
                mc -> BlockInteractionHelper.canInteractVisibleBlock(mc, stationPos, INTERACTION_SAFETY_MARGIN),
                existingStationInvalidationChecker(context, stationPos)
            );
            if (navigationResult.progress() == EnsureProgress.FAILED) {
                clearStationSelection();
                return navigationResult;
            }
            if (navigationHandle != null) {
                phase = Phase.NAVIGATING_TO_STATION;
                return navigationResult;
            }
            if (stationPos == null || stationStandPos == null) {
                return navigationResult;
            }
        }

        if (!isWithinInteractRange(client, stationPos)) {
            EnsureResult navigationResult = ensureNavigation(
                client,
                context.owner(),
                stationPos,
                stationStandPos,
                "Moving to " + context.stationLabel() + "...",
                mc -> BlockInteractionHelper.canInteractVisibleBlock(mc, stationPos, INTERACTION_SAFETY_MARGIN),
                existingStationInvalidationChecker(context, stationPos)
            );
            if (navigationResult.progress() == EnsureProgress.FAILED) {
                clearStationSelection();
            } else {
                phase = Phase.NAVIGATING_TO_STATION;
            }
            return navigationResult;
        }

        phase = Phase.OPENING;
        if (context.matchesOpenHandler(client)) {
            phase = Phase.READY;
            openAttempts = 0;
            return new EnsureResult(EnsureProgress.READY, "Using " + context.stationLabel() + "...");
        }

        if (phaseTicks == 1 || phaseTicks % DEFAULT_OPEN_RETRY_TICKS == 0) {
            BlockHitResult hit = BlockInteractionHelper.findVisibleHitAfterFacing(client, stationPos);
            if (hit != null && InteractionRangeResolver.isWithinBlockInteractionRange(client, hit.getPos(), INTERACTION_SAFETY_MARGIN)) {
                var result = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
                if (result.isAccepted()) {
                    client.player.swingHand(Hand.MAIN_HAND);
                }
                openAttempts++;
            } else {
                openAttempts++;
                EnsureResult repositionResult = repositionForInteraction(
                    client,
                    context.owner(),
                    stationPos,
                    "Repositioning for " + context.stationLabel() + "...",
                    mc -> BlockInteractionHelper.canInteractVisibleBlock(mc, stationPos, INTERACTION_SAFETY_MARGIN),
                    existingStationInvalidationChecker(context, stationPos)
                );
                if (repositionResult != null) {
                    if (repositionResult.progress() == EnsureProgress.FAILED) {
                        clearStationSelection();
                    } else if (navigationHandle != null) {
                        phase = Phase.NAVIGATING_TO_STATION;
                    }
                    return repositionResult;
                }
                return new EnsureResult(EnsureProgress.PENDING, "Adjusting for " + context.stationLabel() + "...");
            }
        }

        if (context.matchesOpenHandler(client)) {
            phase = Phase.READY;
            openAttempts = 0;
            return new EnsureResult(EnsureProgress.READY, "Opened " + context.stationLabel() + "...");
        }

        if (openAttempts >= DEFAULT_MAX_OPEN_ATTEMPTS) {
            openAttempts = 0;
            phaseTicks = 0;
            stationStandPos = findAdjacentStandPos(client, stationPos);
            return new EnsureResult(EnsureProgress.PENDING, "Retrying " + context.stationLabel() + "...");
        }

        return new EnsureResult(EnsureProgress.PENDING, "Opening " + context.stationLabel() + "...");
    }

    private EnsureResult ensurePlacedStation(MinecraftClient client, Context context) {
        PlacementTarget placementTarget = getPlacementTarget(client, context.placementSearchRadius());
        if (placementTarget == null) {
            failureDetail = "No valid spot to place " + context.stationLabel();
            phase = Phase.FAILURE;
            return new EnsureResult(EnsureProgress.FAILED, failureDetail);
        }

        placementPos = placementTarget.placePos().toImmutable();
        placementStandPos = placementTarget.standPos().toImmutable();

        if (navigationHandle != null) {
            EnsureResult navigationResult = ensureNavigation(
                client,
                context.owner(),
                placementPos,
                placementStandPos,
                "Moving to a clear spot for " + context.stationLabel() + "...",
                mc -> BlockInteractionHelper.canPlaceBlock(mc, placementPos, INTERACTION_SAFETY_MARGIN),
                placementInvalidationChecker(placementPos)
            );
            if (navigationResult.progress() == EnsureProgress.FAILED) {
                clearPlacementTarget();
                return navigationResult;
            }
            if (navigationHandle != null) {
                phase = Phase.NAVIGATING_TO_PLACEMENT;
                return navigationResult;
            }
            if (placementPos == null || placementStandPos == null) {
                return navigationResult;
            }
        }

        if (!BlockInteractionHelper.canPlaceBlock(client, placementPos, INTERACTION_SAFETY_MARGIN)) {
            EnsureResult navigationResult = ensureNavigation(
                client,
                context.owner(),
                placementPos,
                placementStandPos,
                "Moving to a clear spot for " + context.stationLabel() + "...",
                mc -> BlockInteractionHelper.canPlaceBlock(mc, placementPos, INTERACTION_SAFETY_MARGIN),
                placementInvalidationChecker(placementPos)
            );
            if (navigationResult.progress() == EnsureProgress.FAILED) {
                clearPlacementTarget();
            } else {
                phase = Phase.NAVIGATING_TO_PLACEMENT;
            }
            return navigationResult;
        }

        phase = Phase.WAITING_FOR_PLACEMENT_ACK;
        if (!placementSneakHeld) {
            setPlacementSneak(client, true);
            phaseTicks = 0;
            return new EnsureResult(EnsureProgress.PENDING, "Preparing to place " + context.stationLabel() + "...");
        }
        if (phaseTicks == 1 || phaseTicks % DEFAULT_PLACE_RETRY_TICKS == 0) {
            BlockHitResult hit = BlockInteractionHelper.findPlacementHitAfterFacing(client, placementPos);
            if (hit != null && InteractionRangeResolver.isWithinBlockInteractionRange(client, hit.getPos(), INTERACTION_SAFETY_MARGIN)) {
                var result = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
                if (result.isAccepted()) {
                    client.player.swingHand(Hand.MAIN_HAND);
                }
                placementAttempts++;
            } else {
                EnsureResult repositionResult = repositionForInteraction(
                    client,
                    context.owner(),
                    placementPos,
                    "Repositioning to place " + context.stationLabel() + "...",
                    mc -> BlockInteractionHelper.canPlaceBlock(mc, placementPos, INTERACTION_SAFETY_MARGIN),
                    placementInvalidationChecker(placementPos)
                );
                if (repositionResult != null) {
                    if (repositionResult.progress() == EnsureProgress.FAILED) {
                        clearPlacementTarget();
                        return repositionResult;
                    }
                    if (navigationHandle != null) {
                        phase = Phase.NAVIGATING_TO_PLACEMENT;
                    }
                    return repositionResult;
                }
                return new EnsureResult(EnsureProgress.PENDING, "Adjusting placement for " + context.stationLabel() + "...");
            }
        }

        int placementSafetyTicks = getPlacementSafetyTicks(client);
        if (ackTracker.confirmStableBlock(client, placementPos, state -> state.isOf(context.stationBlock()), placementSafetyTicks)) {
            selectStation(placementPos, findAdjacentStandPos(client, placementPos));
            placedByUs = true;
            clearPlacementTarget();
            phase = Phase.OPENING;
            phaseTicks = 0;
            openAttempts = 0;
            return new EnsureResult(EnsureProgress.PENDING, "Placed " + context.stationLabel() + ", opening...");
        }

        if (placementAttempts >= DEFAULT_MAX_PLACE_ATTEMPTS) {
            clearPlacementTarget();
            ackTracker.reset();
            placementAttempts = 0;
            return new EnsureResult(EnsureProgress.PENDING, "Placement was rejected, retrying " + context.stationLabel() + "...");
        }

        return new EnsureResult(EnsureProgress.PENDING, "Placing " + context.stationLabel() + "...");
    }

    private EnsureResult ensureNavigation(
        MinecraftClient client,
        Object owner,
        BlockPos targetPos,
        BlockPos standPos,
        String statusDetail,
        NavigationCondition completionChecker,
        NavigationCondition invalidationChecker
    ) {
        if (targetPos == null || standPos == null) {
            failureDetail = "No reachable stand position";
            phase = Phase.FAILURE;
            return new EnsureResult(EnsureProgress.FAILED, failureDetail);
        }

        if (navigationHandle == null || navigationHandle.state() == NavigationSessionState.CANCELLED) {
            NavigationCondition resolvedCompletionChecker = completionChecker != null
                ? completionChecker
                : mc -> mc != null
                    && mc.player != null
                    && mc.player.squaredDistanceTo(Vec3d.ofCenter(standPos)) <= 2.25D;
            NavigationRequest request = NavigationRequest.builder(
                    owner,
                    new GoalNear(standPos, 1),
                    statusDetail
                )
                .completionChecker(resolvedCompletionChecker)
                .invalidationChecker(invalidationChecker)
                .distanceSqProvider(mc -> mc.player.getPos().squaredDistanceTo(Vec3d.ofCenter(standPos)))
                .build();
            navigationHandle = navigationController.start(request, new StationNavigationListener());
            latestNavigationState = NavigationSessionState.CALCULATING_PATH;
        }

        if (navigationHandle.state() == NavigationSessionState.REACHED) {
            navigationHandle = null;
            latestNavigationState = null;
            phaseTicks = 0;
            return new EnsureResult(EnsureProgress.PENDING, statusDetail);
        }

        if (navigationHandle.state() == NavigationSessionState.STUCK) {
            blockStandPosition(standPos);
            navigationHandle = null;
            latestNavigationState = null;
            clearBlockedApproachReference(targetPos);
            return new EnsureResult(EnsureProgress.PENDING, "Re-evaluating approach to " + targetPos.getX() + ", " + targetPos.getY() + ", " + targetPos.getZ() + "...");
        }

        if (navigationHandle.state() == NavigationSessionState.FAILED) {
            blockStandPosition(standPos);
            navigationHandle = null;
            latestNavigationState = null;
            clearBlockedApproachReference(targetPos);
            return new EnsureResult(EnsureProgress.PENDING, "Retrying a different stand position for " + targetPos.getX() + ", " + targetPos.getY() + ", " + targetPos.getZ() + "...");
        }

        if (navigationHandle.state() == NavigationSessionState.INVALIDATED) {
            navigationHandle = null;
            latestNavigationState = null;
            clearStationSelection();
            clearPlacementTarget();
            return new EnsureResult(EnsureProgress.PENDING, "Target station changed, reacquiring...");
        }

        String prefix = latestNavigationState == NavigationSessionState.CALCULATING_PATH ? "Calculating path..." : statusDetail;
        return new EnsureResult(EnsureProgress.PENDING, prefix);
    }

    private BlockPos findNearbyUsableStation(MinecraftClient client, Context context) {
        BlockPos playerPos = client.player.getBlockPos();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        int radius = Math.max(1, context.searchRadius());
        for (BlockPos pos : BlockPos.iterate(
            playerPos.add(-radius, -6, -radius),
            playerPos.add(radius, 6, radius)
        )) {
            if (!client.world.getBlockState(pos).isOf(context.stationBlock())) {
                continue;
            }
            if (!context.isExistingStationUsable(client, pos)) {
                continue;
            }
            if (isStationPositionBlocked(pos) || findAdjacentStandPos(client, pos) == null) {
                continue;
            }

            double distSq = playerPos.getSquaredDistance(pos);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = pos.toImmutable();
            }
        }
        return best;
    }

    private PlacementTarget getPlacementTarget(MinecraftClient client, int searchRadius) {
        if (client == null || client.player == null || client.world == null) {
            return null;
        }

        if (placementPos != null
            && placementStandPos != null
            && isValidPlacementPos(client, placementPos)
            && canStandAt(client, placementStandPos)) {
            return new PlacementTarget(placementPos, placementStandPos);
        }

        BlockPos playerPos = client.player.getBlockPos();
        PlacementTarget best = null;
        double bestDistSq = Double.MAX_VALUE;
        int radius = Math.max(1, searchRadius);
        for (int y = -2; y <= 2; y++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos placePos = playerPos.add(dx, y, dz);
                    if (!isValidPlacementPos(client, placePos)) {
                        continue;
                    }

                    BlockPos standPos = findPlacementStandPos(client, placePos);
                    if (standPos == null) {
                        continue;
                    }

                    double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(standPos));
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        best = new PlacementTarget(placePos.toImmutable(), standPos.toImmutable());
                    }
                }
            }
        }
        return best;
    }

    private BlockPos findPlacementStandPos(MinecraftClient client, BlockPos placePos) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int y = -1; y <= 1; y++) {
            for (Direction dir : Direction.Type.HORIZONTAL) {
                BlockPos standPos = placePos.offset(dir).up(y);
                if (!canStandAt(client, standPos) || isStandPositionBlocked(standPos)) {
                    continue;
                }

                double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(standPos));
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = standPos.toImmutable();
                }
            }
        }
        return best;
    }

    private BlockPos findAdjacentStandPos(MinecraftClient client, BlockPos stationBlockPos) {
        if (client == null || stationBlockPos == null) {
            return null;
        }
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int y = -1; y <= 1; y++) {
            for (Direction dir : Direction.Type.HORIZONTAL) {
                BlockPos standPos = stationBlockPos.offset(dir).up(y);
                if (!canStandAt(client, standPos) || isStandPositionBlocked(standPos)) {
                    continue;
                }
                double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(standPos));
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = standPos.toImmutable();
                }
            }
        }
        return best;
    }

    private boolean isValidPlacementPos(MinecraftClient client, BlockPos pos) {
        return client != null
            && client.world != null
            && pos != null
            && client.world.getBlockState(pos).isReplaceable()
            && client.world.getFluidState(pos).isEmpty()
            && client.world.getBlockState(pos.down()).isSolidBlock(client.world, pos.down());
    }

    private boolean canStandAt(MinecraftClient client, BlockPos pos) {
        return client != null
            && client.world != null
            && pos != null
            && client.world.getBlockState(pos).isReplaceable()
            && client.world.getFluidState(pos).isEmpty()
            && client.world.getBlockState(pos.up()).isReplaceable()
            && client.world.getFluidState(pos.up()).isEmpty()
            && client.world.getBlockState(pos.down()).isSolidBlock(client.world, pos.down());
    }

    private int getPlacementSafetyTicks(MinecraftClient client) {
        int latencyMs = 150;
        if (client != null && client.getNetworkHandler() != null && client.player != null) {
            var entry = client.getNetworkHandler().getPlayerListEntry(client.player.getUuid());
            if (entry != null) {
                latencyMs = Math.max(0, entry.getLatency());
            }
        }
        return MathHelper.clamp((int) Math.ceil(latencyMs / 50.0D) + 2, 2, 10);
    }

    private boolean isCurrentStationStillUsable(MinecraftClient client, Context context) {
        return stationPos != null
            && client != null
            && client.world != null
            && context != null
            && client.world.getBlockState(stationPos).isOf(context.stationBlock());
    }

    private boolean isWithinInteractRange(MinecraftClient client, BlockPos pos) {
        if (client == null || client.player == null || pos == null) {
            return false;
        }
        double safeRange = InteractionRangeResolver.getSafeBlockInteractionRange(client, INTERACTION_SAFETY_MARGIN);
        return client.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) <= safeRange * safeRange;
    }

    private BlockPos resolveCleanupTarget(MinecraftClient client, Context context) {
        if (context == null) {
            return null;
        }
        if (context.usePolicy() == StationUsePolicy.OPPORTUNISTIC_LEAVE) {
            return null;
        }
        if (context.usePolicy() == StationUsePolicy.STRICT_OWNED && !placedByUs) {
            return null;
        }

        BlockPos target = stationPos;
        if (target == null || client == null || client.world == null || !client.world.getBlockState(target).isOf(context.stationBlock())) {
            return null;
        }
        return target.toImmutable();
    }

    private NavigationCondition existingStationInvalidationChecker(Context context, BlockPos targetPos) {
        return mc -> mc == null
            || mc.world == null
            || mc.player == null
            || context == null
            || targetPos == null
            || !context.isExistingStationUsable(mc, targetPos);
    }

    private NavigationCondition placementInvalidationChecker(BlockPos targetPos) {
        return mc -> mc == null
            || mc.world == null
            || mc.player == null
            || targetPos == null
            || !isValidPlacementPos(mc, targetPos);
    }

    private NavigationCondition cleanupInvalidationChecker(Context context, BlockPos targetPos) {
        return mc -> mc == null
            || mc.world == null
            || mc.player == null
            || context == null
            || targetPos == null
            || !mc.world.getBlockState(targetPos).isOf(context.stationBlock());
    }

    private void selectStation(BlockPos stationBlockPos, BlockPos standPos) {
        stationPos = stationBlockPos != null ? stationBlockPos.toImmutable() : null;
        stationStandPos = standPos != null ? standPos.toImmutable() : null;
        phase = Phase.OPENING;
        phaseTicks = 0;
        openAttempts = 0;
    }

    private void clearStationSelection() {
        stationPos = null;
        stationStandPos = null;
        placedByUs = false;
        cleanupTargetPos = null;
        if (navigationHandle != null && navigationHandle.state() != NavigationSessionState.CANCELLED) {
            navigationController.cancel(navigationHandle);
        }
        navigationHandle = null;
        latestNavigationState = null;
    }

    private void clearPlacementTarget() {
        placementPos = null;
        placementStandPos = null;
    }

    private void blockStandPosition(BlockPos pos) {
        if (pos == null) {
            return;
        }
        blockedStandPositions.put(pos.toImmutable(), workflowTicks + DEFAULT_STAND_POSITION_COOLDOWN_TICKS);
    }

    private boolean isStandPositionBlocked(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        Integer expiryTick = blockedStandPositions.get(pos);
        if (expiryTick == null) {
            return false;
        }
        if (expiryTick <= workflowTicks) {
            blockedStandPositions.remove(pos);
            return false;
        }
        return true;
    }

    private void pruneBlockedStandPositions() {
        blockedStandPositions.entrySet().removeIf(entry -> entry.getValue() == null || entry.getValue() <= workflowTicks);
    }

    private void blockStationPosition(BlockPos pos) {
        if (pos == null) {
            return;
        }
        blockedStationPositions.put(pos.toImmutable(), workflowTicks + DEFAULT_STATION_POSITION_COOLDOWN_TICKS);
    }

    private boolean isStationPositionBlocked(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        Integer expiryTick = blockedStationPositions.get(pos);
        if (expiryTick == null) {
            return false;
        }
        if (expiryTick <= workflowTicks) {
            blockedStationPositions.remove(pos);
            return false;
        }
        return true;
    }

    private void pruneBlockedStationPositions() {
        blockedStationPositions.entrySet().removeIf(entry -> entry.getValue() == null || entry.getValue() <= workflowTicks);
    }

    private EnsureResult repositionForInteraction(
        MinecraftClient client,
        Object owner,
        BlockPos targetPos,
        String statusDetail,
        NavigationCondition completionChecker,
        NavigationCondition invalidationChecker
    ) {
        BlockPos currentStandPos = currentPlayerStandPos(client);
        blockStandPosition(currentStandPos);

        BlockPos alternateStandPos = findAdjacentStandPos(client, targetPos);
        if (Objects.equals(stationPos, targetPos)) {
            stationStandPos = alternateStandPos != null ? alternateStandPos.toImmutable() : null;
        }
        if (Objects.equals(placementPos, targetPos)) {
            placementStandPos = alternateStandPos != null ? alternateStandPos.toImmutable() : null;
        }

        if (alternateStandPos == null || Objects.equals(alternateStandPos, currentStandPos)) {
            return null;
        }
        phaseTicks = 0;
        return ensureNavigation(client, owner, targetPos, alternateStandPos, statusDetail, completionChecker, invalidationChecker);
    }

    private void clearBlockedApproachReference(BlockPos targetPos) {
        if (Objects.equals(stationPos, targetPos)) {
            stationStandPos = null;
        }
        if (Objects.equals(placementPos, targetPos)) {
            placementStandPos = null;
        }
        if (Objects.equals(cleanupTargetPos, targetPos)) {
            cleanupTargetPos = null;
        }
    }

    private EnsureResult fallbackToPlacedStation(MinecraftClient client, Context context, String originalFailure) {
        if (context == null) {
            return new EnsureResult(EnsureProgress.FAILED, originalFailure);
        }

        BlockPos failedStationPos = stationPos != null ? stationPos.toImmutable() : null;
        if (failedStationPos != null) {
            blockStationPosition(failedStationPos);
        }

        clearStationSelection();
        clearPlacementTarget();
        ackTracker.reset();
        placementAttempts = 0;
        openAttempts = 0;
        phase = Phase.IDLE;
        phaseTicks = 0;
        failureDetail = "";

        if (!context.hasStationItemAvailable(client)) {
            return new EnsureResult(
                EnsureProgress.NEED_STATION_ITEM,
                "Reachable " + context.stationLabel() + " needed to continue"
            );
        }

        if (!context.ensureStationItemReady(client)) {
            return new EnsureResult(EnsureProgress.PENDING, "Preparing a nearby " + context.stationLabel() + "...");
        }

        return ensurePlacedStation(client, context);
    }

    private void setPlacementSneak(MinecraftClient client, boolean pressed) {
        placementSneakHeld = pressed;
        if (client == null || client.options == null) {
            return;
        }
        client.options.sneakKey.setPressed(pressed);
    }

    private BlockPos currentPlayerStandPos(MinecraftClient client) {
        return client != null && client.player != null ? client.player.getBlockPos().toImmutable() : null;
    }

    private final class StationNavigationListener implements NavigationListener {
        @Override
        public void onCalculatingPath(NavigationHandle handle) {
            latestNavigationState = NavigationSessionState.CALCULATING_PATH;
        }

        @Override
        public void onExecuting(NavigationHandle handle) {
            latestNavigationState = NavigationSessionState.EXECUTING;
        }

        @Override
        public void onReached(NavigationHandle handle) {
            latestNavigationState = NavigationSessionState.REACHED;
        }

        @Override
        public void onStuck(NavigationHandle handle) {
            latestNavigationState = NavigationSessionState.STUCK;
        }

        @Override
        public void onFailed(NavigationHandle handle) {
            latestNavigationState = NavigationSessionState.FAILED;
        }

        @Override
        public void onInvalidated(NavigationHandle handle) {
            latestNavigationState = NavigationSessionState.INVALIDATED;
        }

        @Override
        public void onCancelled(NavigationHandle handle) {
            latestNavigationState = NavigationSessionState.CANCELLED;
        }
    }
}
