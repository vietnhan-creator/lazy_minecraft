package dev.nhann.botmanager.nodes;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.runtime.navigation.NavigationHandle;
import dev.nhann.botmanager.runtime.navigation.NavigationListener;
import dev.nhann.botmanager.runtime.navigation.NavigationRequest;
import dev.nhann.botmanager.runtime.navigation.NavigationSessionState;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import net.minecraft.entity.ItemEntity;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@BotNode(
    type = "automine",
    displayName = "Auto Mine",
    icon = "MI",
    category = "Mining"
)
public class AutoMineNode extends AbstractPipelineNode {
    private static final int BLOCKED_TARGET_TIMEOUT_TICKS = 40;
    private static final int AUTO_SEARCH_HORIZONTAL_RADIUS = 32;
    private static final int AUTO_SEARCH_VERTICAL_RADIUS = 16;
    private static final int AUTO_SEARCH_EXPLORE_STEP_BLOCKS = 48;
    private static final int AUTO_SEARCH_EXPLORE_WAYPOINT_RADIUS = 6;
    private static final double SPECIFIC_BLOCK_APPROACH_DISTANCE_SQ = 25.0D;
    private static final int AUTO_SEARCH_TARGET_IGNORE_TICKS = 60;
    private static final int NAVIGATION_SETTLE_TICKS = 5;

    public enum StopCondition {
        TARGET_COUNT,
        TIMEOUT,
        INVENTORY_FULL
    }

    public enum TargetUnit {
        ITEM,
        STACK
    }

    public enum TimeUnit {
        SECONDS,
        MINUTES
    }

    private enum State {
        IDLE,
        EXPLORING,
        TRAVELING,
        MINING,
        COLLECTING,
        RETURNING,
        SUCCESS,
        FAILURE
    }

    private State internalState = State.IDLE;
    private MineMode mode = MineMode.AUTO_SEARCH;
    private String targetBlockId = "minecraft:diamond_ore";
    
    // Stop Settings
    private StopCondition stopCondition = StopCondition.INVENTORY_FULL;
    private int targetValue = 64;
    private TargetUnit targetUnit = TargetUnit.ITEM;
    private int timeoutValue = 5;
    private TimeUnit timeUnit = TimeUnit.MINUTES;

    private double targetX, targetY, targetZ;
    private double mineYaw;
    private double minePitch;
    private int mineDistance = 5;
    private boolean autoTool = true;
    private boolean continuousMining = false;
    private int noBlockTimeout = 20;
    private boolean collectItems = true;
    private int collectionRange = 8;

    private int miningStartedTick = -1;
    private int elapsedTicks = 0;
    private int internalStateTicks = 0;
    private int lastBlockFoundTick = 0;
    private int itemCountAtStart = 0;
    private int lastTotalItemCount = 0;
    private int collectionTicks = 0;
    private int manualNoBlockTicks = 0;
    private int blockedTargetTicks = 0;
    private int lastManualBreakTick = -1;
    private int lastTrackedItemCount = 0;
    private Vec3d miningReturnPos = null;
    private ItemEntity currentTargetItem = null;
    private BlockPos collectionNavigationPos = null;
    private BlockPos currentTargetPos = null;
    private int autoSearchOriginX;
    private int autoSearchOriginZ;
    private BlockPos currentExploreWaypoint = null;
    private int autoSearchExploreGridX = 0;
    private int autoSearchExploreGridZ = 0;
    private int autoSearchExploreDirX = 1;
    private int autoSearchExploreDirZ = 0;
    private int autoSearchExploreLegLength = 1;
    private int autoSearchExploreLegProgress = 0;
    private int autoSearchExploreLegsAtLength = 0;
    private final Map<BlockPos, Integer> ignoredAutoSearchTargets = new HashMap<>();
    private NavigationHandle navigationHandle;
    private NavigationSessionState latestNavigationState;
    private boolean originalChatControl;
    private boolean originalRenderPath;
    private boolean originalEchoCommands;
    private boolean originalAllowBreak;
    private boolean originalAutoToolSetting;
    private boolean originalExploreForBlocks;
    private boolean originalLegitMine;
    private boolean pendingInitialActivation;

    @Override
    public void onStart(MinecraftClient client) {
        reset();
        if (client == null || client.player == null || client.world == null) {
            setStatus(NodeStatus.FAILURE, "Player unavailable");
            internalState = State.FAILURE;
            return;
        }
        elapsedTicks = 0;
        miningStartedTick = -1;
        currentTargetPos = null;
        autoSearchOriginX = client.player.getBlockX();
        autoSearchOriginZ = client.player.getBlockZ();
        currentExploreWaypoint = null;
        autoSearchExploreGridX = 0;
        autoSearchExploreGridZ = 0;
        autoSearchExploreDirX = 1;
        autoSearchExploreDirZ = 0;
        autoSearchExploreLegLength = 1;
        autoSearchExploreLegProgress = 0;
        autoSearchExploreLegsAtLength = 0;
        itemCountAtStart = countTargetItems(client);
        lastTrackedItemCount = itemCountAtStart;

        // Backup and silence Baritone
        var settings = BaritoneAPI.getSettings();
        originalChatControl = settings.chatControl.value;
        originalRenderPath = settings.renderPath.value;
        originalEchoCommands = settings.echoCommands.value;
        originalAllowBreak = settings.allowBreak.value;
        originalAutoToolSetting = settings.autoTool.value;
        originalExploreForBlocks = settings.exploreForBlocks.value;
        originalLegitMine = settings.legitMine.value;

        settings.chatControl.value = false;
        settings.renderPath.value = true;
        settings.echoCommands.value = false;
        settings.allowBreak.value = true;

        pendingInitialActivation = true;
        internalState = State.TRAVELING;
        setStatus(NodeStatus.RUNNING, "Awaiting input lock...");
    }

    @Override
    public void onTick(MinecraftClient client) {
        if (client == null || client.player == null || client.world == null) {
            if (internalState != State.IDLE && internalState != State.SUCCESS && internalState != State.FAILURE) {
                stopWithStatus(client, NodeStatus.FAILURE, "Player unavailable", "Player unavailable");
            }
            return;
        }

        elapsedTicks++;

        // --- LOCK MANAGEMENT ---
        if (pendingInitialActivation || (internalState != State.IDLE && internalState != State.SUCCESS && internalState != State.FAILURE)) {
            dev.nhann.botmanager.orchestrator.InputLockManager lockManager = dev.nhann.botmanager.BotManagerMod.getInputLockManager();
            if (!lockManager.tryAcquire(this, dev.nhann.botmanager.orchestrator.InputLockManager.Priority.NORMAL)) {
                setStatus(NodeStatus.RUNNING, "Paused: Awaiting Input Lock...");
                pauseForInputLock(client);
                return;
            }
            lockManager.refresh(this);
        }

        if (pendingInitialActivation) {
            pendingInitialActivation = false;
            activateInitialMiningFlow(client);
            return;
        }

        if (stopCondition == StopCondition.TIMEOUT && miningStartedTick != -1) {
            long maxTicks = (long) timeoutValue * (timeUnit == TimeUnit.MINUTES ? 1200 : 20);
            if ((elapsedTicks - miningStartedTick) > maxTicks) {
                stopWithStatus(client, NodeStatus.SUCCESS, "Activity timeout reached", "⌛ Activity timeout reached");
                return;
            }
        }

        if (stopCondition == StopCondition.INVENTORY_FULL && isInventoryFull(client)) {
            stopWithStatus(client, NodeStatus.SUCCESS, "Inventory Full", "🎒 Inventory Full!");
            return;
        }

        switch (internalState) {
            case EXPLORING -> {
                internalStateTicks++;
                tickAutoSearchExploring(client);
            }
            case TRAVELING -> {
                internalStateTicks++;
                tickTraveling(client);
            }
            case MINING -> {
                internalStateTicks++;
                tickMining(client);
            }
            case COLLECTING -> {
                internalStateTicks++;
                tickCollecting(client);
            }
            case RETURNING -> {
                internalStateTicks++;
                tickReturning(client);
            }
            default -> {}
        }
    }

    private void stopWithStatus(MinecraftClient client, NodeStatus status, String logMsg, String actionbarMsg) {
        BotManagerMod.getNavigationController().cancelOwner(this);
        navigationHandle = null;
        latestNavigationState = null;
        releaseBaritoneAutomationControl(client);
        BlockInteractionHelper.resetBlockBreaking(client);
        setStatus(status, logMsg);
        if (client.player != null && actionbarMsg != null) {
            client.player.sendMessage(net.minecraft.text.Text.literal(actionbarMsg), true);
        }
        internalState = status == NodeStatus.SUCCESS ? State.SUCCESS : State.FAILURE;
        restoreBaritoneSettings();
    }

    private void tickTraveling(MinecraftClient client) {
        if (mode == MineMode.SPECIFIC_BLOCK && navigationHandle == null && latestNavigationState == null) {
            startSpecificBlockNavigation();
            return;
        }
        if (mode == MineMode.DIRECTIONAL && navigationHandle == null && latestNavigationState == null) {
            startDirectionalNavigation();
            return;
        }

        if (mode != MineMode.AUTO_SEARCH) {
            NavigationSessionState navigationState = currentNavigationState();
            if (navigationState == NavigationSessionState.CALCULATING_PATH) {
                setStatus(NodeStatus.RUNNING, "Calculating path to mining target...");
                return;
            }
            if (navigationState == NavigationSessionState.EXECUTING) {
                setStatus(NodeStatus.RUNNING, "Navigating to mining target...");
                return;
            }
            if (navigationState == NavigationSessionState.REACHED) {
                clearNavigationState();
                startMining(client);
                return;
            }
            if (navigationState == NavigationSessionState.INVALIDATED) {
                clearNavigationState();
                startMining(client);
                return;
            }
            if (navigationState == NavigationSessionState.CANCELLED) {
                clearNavigationState();
                if (mode == MineMode.SPECIFIC_BLOCK) {
                    startSpecificBlockNavigation();
                    return;
                }
                if (mode == MineMode.DIRECTIONAL) {
                    startDirectionalNavigation();
                    return;
                }
            }
            if (navigationState == NavigationSessionState.STUCK || navigationState == NavigationSessionState.FAILED) {
                if (mode == MineMode.SPECIFIC_BLOCK && isNearSpecificBlockTarget(client)) {
                    clearNavigationState();
                    startMining(client);
                    return;
                }
                if (mode == MineMode.DIRECTIONAL && isNearDirectionalStart(client)) {
                    clearNavigationState();
                    startMining(client);
                    return;
                }
                clearNavigationState();
                stopWithStatus(client, NodeStatus.FAILURE, "Failed to reach target", "Navigation failed");
                return;
            }
        }

        setStatus(NodeStatus.RUNNING, "Navigating to mining target...");
        /* legacy direct-path fallback removed
        if (!stillPathing && internalStateTicks > 15) { // Wait 0.75s for Baritone to start
            double dx = client.player.getX() - targetX;
            double dy = client.player.getY() - targetY;
            double dz = client.player.getZ() - targetZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            
            if (mode == MineMode.SPECIFIC_BLOCK && distSq < 25.0) { // 5 blocks range
                startMining(client);
            } else if (mode == MineMode.DIRECTIONAL && distSq < 0.25) { // Exact start (0.5 blocks)
                startMining(client);
            } else if (mode == MineMode.AUTO_SEARCH && distSq < 7.0) {
                startMining(client);
            } else {
                stopWithStatus(client, NodeStatus.FAILURE, "Failed to reach target", "❌ Navigation Failed");
            }
        }
        */
    }

    private void tickMining(MinecraftClient client) {
        if (client.player == null) return;

        int trackedItemCount = countTargetItems(client);
        if (mode == MineMode.AUTO_SEARCH) {
            reportAutoSearchProgress(trackedItemCount);
        }

        // Only directional mode needs an external rotation lock here.
        if (mode == MineMode.DIRECTIONAL) {
            applyPlayerRotation(client, (float) mineYaw, (float) minePitch);
        }

        if (stopCondition == StopCondition.TARGET_COUNT && mode == MineMode.AUTO_SEARCH) {
            int gained = trackedItemCount - itemCountAtStart;
            int actualTarget = targetValue * (targetUnit == TargetUnit.STACK ? getMaxStackSize() : 1);
            if (gained >= actualTarget) {
                stopWithStatus(client, NodeStatus.SUCCESS, "Target reached", "✅ Target reached: " + gained);
                return;
            }
        }

        if (mode == MineMode.AUTO_SEARCH) {
            tickAutoSearchMining(client);
            return;
        }

        if (mode == MineMode.DIRECTIONAL || mode == MineMode.SPECIFIC_BLOCK) {
            // Manual stationary mining logic
            performForceMine(client);
        } else {
            // Standard Baritone search mining
            boolean isMining = BaritoneAPI.getProvider().getPrimaryBaritone().getMineProcess().isActive();
            if (!isMining && miningStartedTick != -1 && (elapsedTicks - miningStartedTick) > 100) { // Increased timeout
                stopWithStatus(client, NodeStatus.FAILURE, "No more blocks", "❌ Finished searching");
            }
        }
        
        // Item Collection Scanning
        boolean shouldScanForDrops = collectItems
            && mode != MineMode.AUTO_SEARCH
            && lastManualBreakTick != -1
            && (elapsedTicks - lastManualBreakTick) <= 60;
        if (shouldScanForDrops && elapsedTicks % 10 == 0) {
            ItemEntity item = findNearestItem(client, collectionRange);
            if (item != null) {
                miningReturnPos = captureMiningReturnPos(client);
                currentTargetItem = item;
                collectionNavigationPos = null;
                lastTotalItemCount = countAllItems(client);
                collectionTicks = 0;
                internalState = State.COLLECTING;
                internalStateTicks = 0;
                startCollectionNavigation(client, item);
                setStatus(NodeStatus.RUNNING, "Collecting item...");
                return;
            }
        }

        if (elapsedTicks % 10 == 0 && client.player != null) {
            String msg = switch (mode) {
                case AUTO_SEARCH -> "Mining: " + describeTargetBlock();
                case SPECIFIC_BLOCK -> String.format("Targeted: %.1f, %.1f, %.1f", targetX, targetY, targetZ);
                case DIRECTIONAL -> String.format("Directional: %.1f°, %.1f° (%d blocks)", mineYaw, minePitch, mineDistance);
            };
            client.player.sendMessage(net.minecraft.text.Text.literal(msg), true);
        }
    }

    private void performForceMine(MinecraftClient client) {
        if (client == null || client.player == null || client.world == null) {
            return;
        }

        flushCompletedManualTarget(client);
        if (mode == MineMode.SPECIFIC_BLOCK) {
            mineSpecificBlock(client, getSpecificTargetPos());
            return;
        }
        if (mode == MineMode.DIRECTIONAL) {
            mineDirectional(client);
        }
    }

    private void mineSpecificBlock(MinecraftClient client, BlockPos targetPos) {
        if (targetPos == null || client == null || client.player == null || client.world == null) {
            return;
        }

        // Keep the runtime on the cleaned path while the legacy body stays as fallback.
        boolean useRefinedSpecificFlow = client.interactionManager != null;
        if (useRefinedSpecificFlow) {
            BlockState manualState = client.world.getBlockState(targetPos);
            if (manualState.isAir()) {
                if (shouldFinishSpecificBlock(client, targetPos)) {
                    stopWithStatus(client, NodeStatus.SUCCESS, "Mining complete", "Finished");
                }
                return;
            }

            lastBlockFoundTick = elapsedTicks;
            manualNoBlockTicks = 0;

            if (!BlockInteractionHelper.canBreakVisibleBlock(client, targetPos)) {
                handleSpecificBlockBlocked(client, targetPos);
                return;
            }

            if (!tryBreakManualTarget(client, targetPos, manualState)) {
                handleSpecificBlockBlocked(client, targetPos);
            }
            return;
        }

        BlockState state = client.world.getBlockState(targetPos);
        if (state.isAir()) {
            if (shouldFinishSpecificBlock(client, targetPos)) {
                // Determine if we should finish
                boolean shouldFinish;
                if (continuousMining) {
                    // OneBlock mode: finish only after timeout with no block
                    shouldFinish = (elapsedTicks - lastBlockFoundTick) > (noBlockTimeout * 20);
                } else {
                    // Standard mode: finish after verification window
                    shouldFinish = internalStateTicks >= 20;
                }

                if (shouldFinish && client.player.squaredDistanceTo(Vec3d.ofCenter(targetPos)) <= 25.0) {
                    stopWithStatus(client, NodeStatus.SUCCESS, "Mining complete", "✅ Finished");
                }
            } else if (mode == MineMode.DIRECTIONAL) {
                handleNoMineTarget(client);
            }
            return;
        }

        lastBlockFoundTick = elapsedTicks;
        manualNoBlockTicks = 0;
        blockedTargetTicks = 0;

        if (mode == MineMode.SPECIFIC_BLOCK && !BlockInteractionHelper.canBreakVisibleBlock(client, targetPos)) {
            blockedTargetTicks++;
            if (tryStartSpecificBlockReposition(client, targetPos, "Repositioning to exact block...")) {
                return;
            }
            if (blockedTargetTicks >= BLOCKED_TARGET_TIMEOUT_TICKS) {
                stopWithStatus(client, NodeStatus.FAILURE, "Target blocked by wall", "Target blocked");
                return;
            }
            if (elapsedTicks % 20 == 0) {
                client.player.sendMessage(net.minecraft.text.Text.literal("❌ Target blocked by wall"), true);
            }
            return;
        }

        if (autoTool) selectBestTool(client, state);
        
        // Track the current block we are attacking for stats
        currentTargetPos = targetPos;

        if (BlockInteractionHelper.breakVisibleBlock(client, targetPos)) {
            blockedTargetTicks = 0;
            return;
        }

        if (mode == MineMode.SPECIFIC_BLOCK) {
            blockedTargetTicks++;
            if (tryStartSpecificBlockReposition(client, targetPos, "Repositioning to exact block...")) {
                return;
            }
            if (blockedTargetTicks >= BLOCKED_TARGET_TIMEOUT_TICKS) {
                stopWithStatus(client, NodeStatus.FAILURE, "Target blocked by wall", "Target blocked");
            }
            return;
        }

        if (mode == MineMode.DIRECTIONAL) {
            handleNoMineTarget(client);
        }
    }

    private void mineDirectional(MinecraftClient client) {
        if (client == null || client.world == null) {
            return;
        }

        BlockPos targetPos = findDirectionalMineTarget(client);
        if (targetPos == null) {
            handleNoMineTarget(client);
            return;
        }

        BlockState state = client.world.getBlockState(targetPos);
        if (state.isAir()) {
            handleNoMineTarget(client);
            return;
        }

        lastBlockFoundTick = elapsedTicks;
        manualNoBlockTicks = 0;

        if (tryBreakManualTarget(client, targetPos, state)) {
            return;
        }

        blockedTargetTicks++;
        if (blockedTargetTicks >= BLOCKED_TARGET_TIMEOUT_TICKS / 2
            && tryStartDirectionalReposition(client, "Repositioning to mining lane...")) {
            return;
        }
        if (blockedTargetTicks >= BLOCKED_TARGET_TIMEOUT_TICKS) {
            blockedTargetTicks = 0;
            handleNoMineTarget(client);
            return;
        }
        setStatus(NodeStatus.RUNNING, "Retrying block ahead...");
    }

    private boolean tryBreakManualTarget(MinecraftClient client, BlockPos targetPos, BlockState state) {
        if (client == null || targetPos == null || state == null || state.isAir()) {
            return false;
        }
        if (autoTool) {
            selectBestTool(client, state);
        }
        currentTargetPos = targetPos.toImmutable();
        if (BlockInteractionHelper.breakVisibleBlock(client, targetPos)) {
            if (client.world != null && client.world.getBlockState(targetPos).isAir()) {
                BotManagerMod.getOrchestrator().onBlockMined();
                lastManualBreakTick = elapsedTicks;
                currentTargetPos = null;
            }
            blockedTargetTicks = 0;
            return true;
        }
        return false;
    }

    private void handleSpecificBlockBlocked(MinecraftClient client, BlockPos targetPos) {
        blockedTargetTicks++;
        if (tryStartSpecificBlockReposition(client, targetPos, "Repositioning to exact block...")) {
            return;
        }
        if (blockedTargetTicks >= BLOCKED_TARGET_TIMEOUT_TICKS) {
            stopWithStatus(client, NodeStatus.FAILURE, "Target blocked by wall", "Target blocked");
            return;
        }
        if (client != null && client.player != null && elapsedTicks % 20 == 0) {
            client.player.sendMessage(net.minecraft.text.Text.literal("Target blocked"), true);
        }
    }

    private boolean shouldFinishSpecificBlock(MinecraftClient client, BlockPos targetPos) {
        if (client == null || client.player == null || targetPos == null) {
            return false;
        }
        boolean shouldFinish = continuousMining
            ? (elapsedTicks - lastBlockFoundTick) > (noBlockTimeout * 20)
            : internalStateTicks >= 20;
        return shouldFinish
            && client.player.squaredDistanceTo(Vec3d.ofCenter(targetPos)) <= SPECIFIC_BLOCK_APPROACH_DISTANCE_SQ;
    }

    private void flushCompletedManualTarget(MinecraftClient client) {
        if (client == null || client.world == null || currentTargetPos == null) {
            return;
        }
        if (!client.world.getBlockState(currentTargetPos).isAir()) {
            return;
        }
        BotManagerMod.getOrchestrator().onBlockMined();
        lastManualBreakTick = elapsedTicks;
        currentTargetPos = null;
    }

    private BlockPos getSpecificTargetPos() {
        return new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ));
    }

    private void selectBestTool(MinecraftClient client, BlockState state) {
        
        int bestSlot = -1;
        float bestSpeed = 1.0f;
        
        for (int i = 0; i < 9; i++) {
            ItemStack stack = client.player.getInventory().getStack(i);
            float speed = stack.getMiningSpeedMultiplier(state);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                bestSlot = i;
            }
        }
        
        if (bestSlot != -1) {
            client.player.getInventory().setSelectedSlot(bestSlot);
            if (client.getNetworkHandler() != null) {
                client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(bestSlot));
            }
        }
    }

    private void startMining(MinecraftClient client) {
        if (mode == MineMode.AUTO_SEARCH) {
            startStableAutoSearch(client);
            return;
        }

        internalState = State.MINING;
        internalStateTicks = 0;
        lastBlockFoundTick = elapsedTicks; // Reset timeout starting now
        manualNoBlockTicks = 0;
        blockedTargetTicks = 0;
        collectionTicks = 0;
        miningReturnPos = null;
        currentTargetItem = null;
        collectionNavigationPos = null;

        if (miningStartedTick == -1) {
            miningStartedTick = elapsedTicks;
        }

        setStatus(NodeStatus.RUNNING, "Mining...");
        
        clearNavigationState();
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
        BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().onLostControl();
    }

    private boolean isSpecificBlockReadyToMine(MinecraftClient client, BlockPos targetPos) {
        if (client == null || targetPos == null) {
            return false;
        }
        if (BlockInteractionHelper.canBreakVisibleBlock(client, targetPos)) {
            return true;
        }
        return shouldWaitAtSpecificBlockTarget(client, targetPos);
    }

    private boolean shouldWaitAtSpecificBlockTarget(MinecraftClient client, BlockPos targetPos) {
        return isNearSpecificBlockTarget(client, targetPos)
            && client != null
            && client.world != null
            && (continuousMining || client.world.getBlockState(targetPos).isAir());
    }

    private boolean isNearSpecificBlockTarget(MinecraftClient client) {
        return isNearSpecificBlockTarget(client, new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ)));
    }

    private boolean isNearSpecificBlockTarget(MinecraftClient client, BlockPos targetPos) {
        return client != null
            && client.player != null
            && targetPos != null
            && client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(targetPos)) <= SPECIFIC_BLOCK_APPROACH_DISTANCE_SQ;
    }

    private boolean isNearDirectionalStart(MinecraftClient client) {
        return client != null
            && client.player != null
            && client.player.getPos().squaredDistanceTo(targetX, targetY, targetZ) <= 0.25D;
    }

    @Override
    public void onStop(MinecraftClient client) {
        BotManagerMod.getNavigationController().cancelOwner(this);
        navigationHandle = null;
        latestNavigationState = null;
        pendingInitialActivation = false;
        releaseBaritoneAutomationControl(client);
        BlockInteractionHelper.resetBlockBreaking(client);
        restoreBaritoneSettings();
        dev.nhann.botmanager.BotManagerMod.getInputLockManager().release(this);
        internalState = State.IDLE;
    }

    private void restoreBaritoneSettings() {
        var settings = BaritoneAPI.getSettings();
        settings.chatControl.value = originalChatControl;
        settings.renderPath.value = originalRenderPath;
        settings.echoCommands.value = originalEchoCommands;
        settings.allowBreak.value = originalAllowBreak;
        settings.autoTool.value = originalAutoToolSetting;
        settings.exploreForBlocks.value = originalExploreForBlocks;
        settings.legitMine.value = originalLegitMine;
    }

    @Override
    public void reset() {
        internalState = State.IDLE;
        setStatus(NodeStatus.IDLE, "Idle");
        pendingInitialActivation = false;
        miningStartedTick = -1;
        elapsedTicks = 0;
        internalStateTicks = 0;
        lastBlockFoundTick = 0;
        itemCountAtStart = 0;
        lastTotalItemCount = 0;
        collectionTicks = 0;
        manualNoBlockTicks = 0;
        blockedTargetTicks = 0;
        lastManualBreakTick = -1;
        lastTrackedItemCount = 0;
        miningReturnPos = null;
        currentTargetItem = null;
        collectionNavigationPos = null;
        currentTargetPos = null;
        autoSearchOriginX = 0;
        autoSearchOriginZ = 0;
        currentExploreWaypoint = null;
        autoSearchExploreGridX = 0;
        autoSearchExploreGridZ = 0;
        autoSearchExploreDirX = 1;
        autoSearchExploreDirZ = 0;
        autoSearchExploreLegLength = 1;
        autoSearchExploreLegProgress = 0;
        autoSearchExploreLegsAtLength = 0;
        ignoredAutoSearchTargets.clear();
        navigationHandle = null;
        latestNavigationState = null;
    }

    private void activateInitialMiningFlow(MinecraftClient client) {
        if (mode == MineMode.AUTO_SEARCH) {
            startMining(client);
            return;
        }

        boolean near = false;
        if (client != null && client.player != null) {
            double dx = client.player.getX() - targetX;
            double dy = client.player.getY() - targetY;
            double dz = client.player.getZ() - targetZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            near = distSq < 2.25D;
        }

        if (mode == MineMode.DIRECTIONAL && (near || (targetX == 0 && targetY == 0 && targetZ == 0))) {
            startMining(client);
        } else if (mode == MineMode.DIRECTIONAL) {
            startDirectionalNavigation();
        } else {
            startSpecificBlockNavigation();
        }
    }

    private int countTargetItems(MinecraftClient client) {
        int count = 0;
        if (client.player == null) return 0;
        Set<String> trackedItemIds = getTrackedItemIds();
        if (trackedItemIds.isEmpty()) {
            return 0;
        }
        for (int i = 0; i < client.player.getInventory().size(); i++) {
            ItemStack stack = client.player.getInventory().getStack(i);
            if (stack.isEmpty()) continue;
            String mid = Registries.ITEM.getId(stack.getItem()).toString();
            if (trackedItemIds.contains(mid)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private Set<String> getTrackedItemIds() {
        Set<String> tracked = new LinkedHashSet<>();
        if (targetBlockId == null || targetBlockId.isBlank()) {
            return tracked;
        }

        tracked.add(targetBlockId);
        switch (targetBlockId) {
            case "minecraft:stone" -> tracked.add("minecraft:cobblestone");
            case "minecraft:deepslate" -> tracked.add("minecraft:cobbled_deepslate");
            case "minecraft:coal_ore", "minecraft:deepslate_coal_ore" -> tracked.add("minecraft:coal");
            case "minecraft:iron_ore", "minecraft:deepslate_iron_ore" -> tracked.add("minecraft:raw_iron");
            case "minecraft:gold_ore", "minecraft:deepslate_gold_ore" -> tracked.add("minecraft:raw_gold");
            case "minecraft:copper_ore", "minecraft:deepslate_copper_ore" -> tracked.add("minecraft:raw_copper");
            case "minecraft:diamond_ore", "minecraft:deepslate_diamond_ore" -> tracked.add("minecraft:diamond");
            case "minecraft:emerald_ore", "minecraft:deepslate_emerald_ore" -> tracked.add("minecraft:emerald");
            case "minecraft:lapis_ore", "minecraft:deepslate_lapis_ore" -> tracked.add("minecraft:lapis_lazuli");
            case "minecraft:redstone_ore", "minecraft:deepslate_redstone_ore" -> tracked.add("minecraft:redstone");
            case "minecraft:nether_gold_ore" -> tracked.add("minecraft:gold_nugget");
            case "minecraft:nether_quartz_ore" -> tracked.add("minecraft:quartz");
            default -> {
            }
        }
        return tracked;
    }

    private int getMaxStackSize() {
        if (targetBlockId == null || targetBlockId.isEmpty()) return 64;
        try {
            var item = Registries.ITEM.get(Identifier.of(targetBlockId));
            return item != Items.AIR ? item.getMaxCount() : 64;
        } catch (Exception exception) {
            return 64;
        }
    }

    private void tickCollecting(MinecraftClient client) {
        collectionTicks++;

        if (collectionTicks > 200) {
            startReturning(client);
            return;
        }

        if (currentTargetItem == null || !currentTargetItem.isAlive()) {
            if (countAllItems(client) > lastTotalItemCount) {
                ItemEntity next = findNearestItem(client, collectionRange);
                if (next != null) {
                    currentTargetItem = next;
                    collectionNavigationPos = null;
                    lastTotalItemCount = countAllItems(client);
                    collectionTicks = 0;
                    startCollectionNavigation(client, next);
                    return;
                }
            }
            startReturning(client);
            return;
        }

        // Proximity check: If very close, just wait for pickup (Don't spam Baritone)
        double distToItem = client.player.getPos().distanceTo(currentTargetItem.getPos());
        if (distToItem < 1.2D) {
            if (collectionTicks > 30) {
                startReturning(client);
            }
            return;
        }

        if (navigationHandle == null && latestNavigationState == null) {
            startCollectionNavigation(client, currentTargetItem);
            return;
        }

        NavigationSessionState navigationState = currentNavigationState();
        if (navigationState == NavigationSessionState.CALCULATING_PATH || navigationState == NavigationSessionState.EXECUTING) {
            setStatus(NodeStatus.RUNNING, "Collecting item...");
            return;
        }
        if (navigationState == NavigationSessionState.REACHED) {
            clearNavigationState();
            return;
        }
        if (navigationState == NavigationSessionState.STUCK
            || navigationState == NavigationSessionState.FAILED
            || navigationState == NavigationSessionState.INVALIDATED
            || navigationState == NavigationSessionState.CANCELLED) {
            clearNavigationState();
            startReturning(client);
            return;
        }

        if (collectionTicks > 60) {
            clearNavigationState();
            client.player.sendMessage(net.minecraft.text.Text.literal("❌ Pathing too slow/failed"), true);
            startReturning(client);
            return;
        }

        if (elapsedTicks % 40 == 0) {
            BlockPos itemPos = currentTargetItem.getBlockPos().toImmutable();
            if (collectionNavigationPos == null || !collectionNavigationPos.equals(itemPos)) {
                startCollectionNavigation(client, currentTargetItem);
            }
        }
    }

    private void tickReturning(MinecraftClient client) {
        if (miningReturnPos == null) {
            startMining(client);
            return;
        }

        double distSq = client.player.getPos().squaredDistanceTo(miningReturnPos);
        if (distSq < 0.25D) {
            clearNavigationState();
            startMining(client);
            return;
        }

        if (navigationHandle == null && latestNavigationState == null) {
            startReturnNavigation(client);
            return;
        }

        NavigationSessionState navigationState = currentNavigationState();
        if (navigationState == NavigationSessionState.CALCULATING_PATH || navigationState == NavigationSessionState.EXECUTING) {
            setStatus(NodeStatus.RUNNING, "Returning to mining position...");
            return;
        }
        if (navigationState == NavigationSessionState.REACHED) {
            clearNavigationState();
            startMining(client);
            return;
        }
        if (navigationState == NavigationSessionState.CANCELLED) {
            clearNavigationState();
            startReturnNavigation(client);
            return;
        }
        if (navigationState == NavigationSessionState.STUCK
            || navigationState == NavigationSessionState.FAILED
            || navigationState == NavigationSessionState.INVALIDATED) {
            clearNavigationState();
            if (mode == MineMode.SPECIFIC_BLOCK) {
                BlockPos targetPos = new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ));
                if (isSpecificBlockReadyToMine(client, targetPos)) {
                    startMining(client);
                    return;
                }
                if (tryStartSpecificBlockReposition(client, targetPos, "Repositioning to exact block...")) {
                    return;
                }
                stopWithStatus(client, NodeStatus.FAILURE, "Could not return to mining position", "Return path blocked");
                return;
            }
            if (mode == MineMode.DIRECTIONAL) {
                if (isNearDirectionalStart(client)) {
                    startMining(client);
                    return;
                }
                if (tryStartDirectionalReposition(client, "Repositioning to mining lane...")) {
                    return;
                }
                stopWithStatus(client, NodeStatus.FAILURE, "Could not return to mining position", "Return path blocked");
                return;
            }
            startMining(client);
        }
    }

    private void startReturning(MinecraftClient client) {
        internalState = State.RETURNING;
        internalStateTicks = 0;
        if (miningReturnPos != null) {
            startReturnNavigation(client);
        } else {
            startMining(client);
        }
    }

    private void startCollectionNavigation(MinecraftClient client, ItemEntity item) {
        if (client == null || client.player == null || item == null || !item.isAlive()) {
            return;
        }
        collectionNavigationPos = item.getBlockPos().toImmutable();
        startNavigation(
            NavigationRequest.builder(this, new GoalNear(collectionNavigationPos, 0), "Collect dropped item")
                .completionChecker(mc -> mc != null
                    && mc.player != null
                    && currentTargetItem != null
                    && currentTargetItem.isAlive()
                    && mc.player.getPos().distanceTo(currentTargetItem.getPos()) < 1.2D)
                .distanceSqProvider(mc -> mc != null
                    && mc.player != null
                    && currentTargetItem != null
                    && currentTargetItem.isAlive()
                    ? mc.player.getPos().squaredDistanceTo(currentTargetItem.getPos())
                    : Double.NaN)
                .settleTicks(NAVIGATION_SETTLE_TICKS)
                .build()
        );
        setStatus(NodeStatus.RUNNING, "Collecting item...");
    }

    private void startReturnNavigation(MinecraftClient client) {
        if (client == null || client.player == null || miningReturnPos == null) {
            return;
        }
        BlockPos returnPos = new BlockPos(
            MathHelper.floor(miningReturnPos.x),
            MathHelper.floor(miningReturnPos.y),
            MathHelper.floor(miningReturnPos.z)
        );
        startNavigation(
            NavigationRequest.builder(this, new GoalNear(returnPos, 0), "Return to mining position")
                .completionChecker(mc -> mc != null
                    && mc.player != null
                    && miningReturnPos != null
                    && mc.player.getPos().squaredDistanceTo(miningReturnPos) < 0.25D)
                .distanceSqProvider(mc -> mc != null
                    && mc.player != null
                    && miningReturnPos != null
                    ? mc.player.getPos().squaredDistanceTo(miningReturnPos)
                    : Double.NaN)
                .settleTicks(NAVIGATION_SETTLE_TICKS)
                .build()
        );
        setStatus(NodeStatus.RUNNING, "Returning to mining position...");
    }

    private Vec3d captureMiningReturnPos(MinecraftClient client) {
        if (mode == MineMode.DIRECTIONAL) {
            return new Vec3d(targetX, targetY, targetZ);
        }
        return client != null && client.player != null ? client.player.getPos() : null;
    }

    private ItemEntity findNearestItem(MinecraftClient client, double range) {
        if (client.world == null || client.player == null) return null;
        List<ItemEntity> items = client.world.getEntitiesByClass(ItemEntity.class, client.player.getBoundingBox().expand(range), entity -> {
            if (!entity.isAlive()) return false;
            // Unreachable filter: Ignore if buried in solid full blocks (like regenerated stone)
            BlockPos pos = entity.getBlockPos();
            BlockState s = client.world.getBlockState(pos);
            if (s.isFullCube(client.world, pos) && !s.isReplaceable()) return false;
            return true;
        });
        ItemEntity nearest = null;
        double minDist = Double.MAX_VALUE;
        for (ItemEntity item : items) {
            double d = item.squaredDistanceTo(client.player);
            if (d < minDist) {
                minDist = d;
                nearest = item;
            }
        }
        return nearest;
    }

    private int countAllItems(MinecraftClient client) {
        if (client.player == null) return 0;
        int count = 0;
        for (int i = 0; i < client.player.getInventory().size(); i++) {
            count += client.player.getInventory().getStack(i).getCount();
        }
        return count;
    }

    private BlockPos findDirectionalMineTarget(MinecraftClient client) {
        if (client == null || client.player == null || client.world == null) {
            return null;
        }

        Vec3d eyePos = client.player.getEyePos();
        Vec3d lookVec = client.player.getRotationVec(1.0F).normalize();
        double searchDistance = Math.max(1.0D, mineDistance);
        LinkedHashSet<BlockPos> candidates = new LinkedHashSet<>();

        if (currentTargetPos != null) {
            candidates.add(currentTargetPos.toImmutable());
        }

        BlockHitResult directHit = client.world.raycast(new RaycastContext(
            eyePos,
            eyePos.add(lookVec.multiply(searchDistance)),
            RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE,
            client.player
        ));
        if (directHit.getType() == HitResult.Type.BLOCK) {
            candidates.add(directHit.getBlockPos().toImmutable());
        }

        int sampleSteps = Math.max(2, mineDistance * 2);
        for (int step = 1; step <= sampleSteps; step++) {
            double distance = searchDistance * step / sampleSteps;
            BlockPos samplePos = BlockPos.ofFloored(eyePos.add(lookVec.multiply(distance)));
            candidates.add(samplePos.toImmutable());
            candidates.add(samplePos.up().toImmutable());
            candidates.add(samplePos.down().toImmutable());
        }

        BlockPos bestTarget = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockPos candidate : candidates) {
            double score = scoreDirectionalMineCandidate(client, eyePos, lookVec, candidate, searchDistance);
            if (!Double.isFinite(score) || score >= bestScore) {
                continue;
            }
            bestScore = score;
            bestTarget = candidate.toImmutable();
        }

        return bestTarget;
    }

    private double scoreDirectionalMineCandidate(
        MinecraftClient client,
        Vec3d eyePos,
        Vec3d lookVec,
        BlockPos candidate,
        double searchDistance
    ) {
        if (client == null || client.world == null || candidate == null) {
            return Double.NaN;
        }

        BlockState state = client.world.getBlockState(candidate);
        if (state.isAir() || state.getHardness(client.world, candidate) < 0.0F) {
            return Double.NaN;
        }
        if (!BlockInteractionHelper.canBreakVisibleBlock(client, candidate)) {
            return Double.NaN;
        }

        Vec3d toCandidate = Vec3d.ofCenter(candidate).subtract(eyePos);
        double projectedDistance = toCandidate.dotProduct(lookVec);
        if (projectedDistance < 0.0D || projectedDistance > searchDistance + 1.0D) {
            return Double.NaN;
        }

        double perpendicularDistanceSq = Math.max(0.0D, toCandidate.lengthSquared() - projectedDistance * projectedDistance);
        return perpendicularDistanceSq * 8.0D + projectedDistance;
    }

    private boolean tryStartSpecificBlockReposition(MinecraftClient client, BlockPos targetPos, String statusDetail) {
        if (client == null || targetPos == null || mode != MineMode.SPECIFIC_BLOCK) {
            return false;
        }
        if (navigationHandle != null || latestNavigationState != null) {
            return false;
        }
        if (BlockInteractionHelper.canBreakVisibleBlock(client, targetPos)) {
            return false;
        }
        startSpecificBlockNavigation();
        setStatus(NodeStatus.RUNNING, statusDetail);
        return true;
    }

    private boolean tryStartDirectionalReposition(MinecraftClient client, String statusDetail) {
        if (client == null || mode != MineMode.DIRECTIONAL) {
            return false;
        }
        if (navigationHandle != null || latestNavigationState != null) {
            return false;
        }
        if (isNearDirectionalStart(client)) {
            return false;
        }
        startDirectionalNavigation();
        setStatus(NodeStatus.RUNNING, statusDetail);
        return true;
    }

    private void applyPlayerRotation(MinecraftClient client, float targetYaw, float targetPitch) {
        if (client == null || client.player == null) {
            return;
        }

        client.player.setYaw(targetYaw);
        client.player.setPitch(targetPitch);
        BlockInteractionHelper.syncPlayerRotationHistory(client, targetYaw, targetPitch);
    }

    private boolean isInventoryFull(MinecraftClient client) {
        if (client.player == null) return false;
        for (int i = 0; i < 36; i++) {
            if (client.player.getInventory().getStack(i).isEmpty()) return false;
        }
        return true;
    }

    @Override
    public Map<String, Object> serialize() {
        Map<String, Object> data = new HashMap<>(super.serialize());
        data.put("mode", mode.name());
        data.put("targetBlockId", targetBlockId);
        data.put("stopCondition", stopCondition.name());
        data.put("targetValue", targetValue);
        data.put("targetUnit", targetUnit.name());
        data.put("timeoutValue", timeoutValue);
        data.put("timeUnit", timeUnit.name());
        data.put("targetX", targetX);
        data.put("targetY", targetY);
        data.put("targetZ", targetZ);
        data.put("mineYaw", mineYaw);
        data.put("minePitch", minePitch);
        data.put("mineDistance", mineDistance);
        data.put("autoTool", autoTool);
        data.put("continuousMining", continuousMining);
        data.put("noBlockTimeout", noBlockTimeout);
        data.put("collectItems", collectItems);
        data.put("collectionRange", collectionRange);
        return data;
    }

    @Override
    public void deserialize(Map<String, Object> data) {
        super.deserialize(data);
        this.mode = parseMineMode(readString(data, "mode", "AUTO_SEARCH"));
        
        if (data.containsKey("blockIds") && !data.containsKey("targetBlockId")) {
            String legacy = readString(data, "blockIds", "");
            if (!legacy.isEmpty()) {
                this.targetBlockId = legacy.split(",")[0];
                dev.nhann.botmanager.BotManagerMod.LOGGER.info("Migrated legacy blockIds '{}' to targetBlockId '{}'", legacy, targetBlockId);
            }
        } else {
            this.targetBlockId = readString(data, "targetBlockId", "minecraft:diamond_ore");
        }
        
        this.stopCondition = parseStopCondition(readString(data, "stopCondition", "INVENTORY_FULL"));
        this.targetValue = Math.max(0, readInt(data, "targetValue", 64));
        this.targetUnit = parseTargetUnit(readString(data, "targetUnit", "ITEM"));
        this.timeoutValue = Math.max(1, readInt(data, "timeoutValue", 5));
        this.timeUnit = parseTimeUnit(readString(data, "timeUnit", "MINUTES"));
        this.targetX = readDouble(data, "targetX", 0.0);
        this.targetY = readDouble(data, "targetY", 0.0);
        this.targetZ = readDouble(data, "targetZ", 0.0);
        this.mineYaw = readDouble(data, "mineYaw", 0.0);
        this.minePitch = readDouble(data, "minePitch", 0.0);
        this.mineDistance = Math.max(1, readInt(data, "mineDistance", 5));
        this.autoTool = readBoolean(data, "autoTool", true);
        this.continuousMining = readBoolean(data, "continuousMining", false);
        this.noBlockTimeout = Math.max(1, readInt(data, "noBlockTimeout", 20));
        this.collectItems = readBoolean(data, "collectItems", true);
        this.collectionRange = Math.max(1, readInt(data, "collectionRange", 8));
    }

    @Override
    public List<NodeSetting> getSettings() {
        List<NodeSetting> settings = new ArrayList<>();
        settings.add(new NodeSetting(
            "mode",
            "Mining Strategy",
            NodeSetting.Kind.ENUM,
            "How this node approaches and mines blocks",
            mode.name(),
            List.of(
                NodeSetting.option("AUTO_SEARCH", "Search Nearby"),
                NodeSetting.option("SPECIFIC_BLOCK", "Exact Block"),
                NodeSetting.option("DIRECTIONAL", "Fixed Direction")
            )
        ));
        settings.add(new NodeSetting(
            "autoTool",
            "Auto Tool Swap",
            NodeSetting.Kind.BOOLEAN,
            "Automatically switch to the best tool",
            autoTool,
            List.of()
        ));

        if (mode == MineMode.AUTO_SEARCH) {
            settings.add(new NodeSetting(
                "targetBlockId",
                "Target Block",
                NodeSetting.Kind.BLOCK_PICKER,
                "Choose which block type to search for nearby",
                targetBlockId,
                List.of()
            ));
        } else {
            settings.add(new NodeSetting("targetX", mode == MineMode.DIRECTIONAL ? "Start X" : "Target X", NodeSetting.Kind.DOUBLE, "", targetX, List.of()));
            settings.add(new NodeSetting("targetY", mode == MineMode.DIRECTIONAL ? "Start Y" : "Target Y", NodeSetting.Kind.DOUBLE, "", targetY, List.of()));
            settings.add(new NodeSetting("targetZ", mode == MineMode.DIRECTIONAL ? "Start Z" : "Target Z", NodeSetting.Kind.DOUBLE, "", targetZ, List.of()));
            settings.add(new NodeSetting("SET_POS", "Use Current Position", NodeSetting.Kind.ACTION, "", "SET", List.of()));
            if (mode == MineMode.SPECIFIC_BLOCK) {
                settings.add(new NodeSetting("SET_TARGET", "Use Targeted Block", NodeSetting.Kind.ACTION, "", "SET", List.of()));
                settings.add(new NodeSetting(
                    "continuousMining",
                    "Continuous Mining",
                    NodeSetting.Kind.BOOLEAN,
                    "Keep waiting for the same block to reappear",
                    continuousMining,
                    List.of()
                ));
                if (continuousMining) {
                    settings.add(new NodeSetting(
                        "noBlockTimeout",
                        "Idle Timeout",
                        NodeSetting.Kind.INTEGER,
                        "Seconds to wait with no target block",
                        noBlockTimeout,
                        List.of()
                    ));
                }
            }
            
            settings.add(new NodeSetting("collectItems", "Collect Items", NodeSetting.Kind.BOOLEAN, "Auto-pickup nearby drops", collectItems, List.of()));
            if (collectItems) {
                settings.add(new NodeSetting("collectionRange", "Collection Range", NodeSetting.Kind.INTEGER, "Blocks", collectionRange, List.of()));
            }
            if (mode == MineMode.DIRECTIONAL) {
                settings.add(new NodeSetting("noBlockTimeout", "Idle Timeout", NodeSetting.Kind.INTEGER, "Seconds without a block ahead", noBlockTimeout, List.of()));
                settings.add(new NodeSetting("mineYaw", "Yaw", NodeSetting.Kind.DOUBLE, "Degrees", mineYaw, List.of()));
                settings.add(new NodeSetting("minePitch", "Pitch", NodeSetting.Kind.DOUBLE, "Degrees", minePitch, List.of()));
                settings.add(new NodeSetting("mineDistance", "Forward Range", NodeSetting.Kind.INTEGER, "Blocks to scan ahead", mineDistance, List.of()));
                settings.add(new NodeSetting("SET_YAW", "Use Current Rotation", NodeSetting.Kind.ACTION, "", "SET", List.of()));
            }
        }

        List<String> stopOptions = new ArrayList<>(List.of("TIMEOUT", "INVENTORY_FULL"));
        if (mode == MineMode.AUTO_SEARCH) {
            stopOptions.add(0, "TARGET_COUNT");
        }

        settings.add(new NodeSetting(
            "stopCondition",
            "Stop When",
            NodeSetting.Kind.ENUM,
            "Overall stop logic",
            stopCondition.name(),
            stopOptions.stream()
                .map(option -> switch (option) {
                    case "TARGET_COUNT" -> NodeSetting.option(option, "Target Count");
                    case "TIMEOUT" -> NodeSetting.option(option, "Time Limit");
                    case "INVENTORY_FULL" -> NodeSetting.option(option, "Inventory Full");
                    default -> option;
                })
                .toList()
        ));
        
        if (stopCondition == StopCondition.TARGET_COUNT && mode == MineMode.AUTO_SEARCH) {
            settings.add(new NodeSetting("targetValue", "Target Amount", NodeSetting.Kind.INTEGER, "Count", targetValue, List.of()));
            settings.add(new NodeSetting(
                "targetUnit",
                "Count By",
                NodeSetting.Kind.ENUM,
                "Unit",
                targetUnit.name(),
                List.of(
                    NodeSetting.option("ITEM", "Items"),
                    NodeSetting.option("STACK", "Stacks")
                )
            ));
        } else if (stopCondition == StopCondition.TIMEOUT) {
            settings.add(new NodeSetting("timeoutValue", "Time Limit", NodeSetting.Kind.INTEGER, "Work limit", timeoutValue, List.of()));
            settings.add(new NodeSetting(
                "timeUnit",
                "Time Unit",
                NodeSetting.Kind.ENUM,
                "Unit",
                timeUnit.name(),
                List.of(
                    NodeSetting.option("MINUTES", "Minutes"),
                    NodeSetting.option("SECONDS", "Seconds")
                )
            ));
        }
        
        return settings;
    }

    @Override
    public void setSetting(String key, Object value) {
        MinecraftClient client = MinecraftClient.getInstance();
        if ("SET_POS".equals(key) && client.player != null) {
            this.targetX = client.player.getX(); this.targetY = client.player.getY(); this.targetZ = client.player.getZ();
            return;
        }
        if ("SET_TARGET".equals(key) && client.crosshairTarget != null && client.crosshairTarget.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = ((BlockHitResult)client.crosshairTarget).getBlockPos();
            this.targetX = pos.getX(); this.targetY = pos.getY(); this.targetZ = pos.getZ();
            return;
        }
        if ("SET_YAW".equals(key) && client.player != null) {
            this.mineYaw = client.player.getYaw();
            this.minePitch = client.player.getPitch();
            return;
        }

        if ("targetX".equals(key)) this.targetX = coerceDouble(value, targetX);
        if ("targetY".equals(key)) this.targetY = coerceDouble(value, targetY);
        if ("targetZ".equals(key)) this.targetZ = coerceDouble(value, targetZ);
        if ("mineYaw".equals(key)) this.mineYaw = coerceDouble(value, mineYaw);
        if ("minePitch".equals(key)) this.minePitch = coerceDouble(value, minePitch);
        if ("mineDistance".equals(key)) this.mineDistance = Math.max(1, coerceInt(value, mineDistance));
        if ("autoTool".equals(key)) this.autoTool = coerceBoolean(value, autoTool);
        if ("continuousMining".equals(key)) this.continuousMining = coerceBoolean(value, continuousMining);
        if ("noBlockTimeout".equals(key)) this.noBlockTimeout = Math.max(1, coerceInt(value, noBlockTimeout));
        if ("collectItems".equals(key)) this.collectItems = coerceBoolean(value, collectItems);
        if ("collectionRange".equals(key)) this.collectionRange = Math.max(1, coerceInt(value, collectionRange));
        
        if ("targetValue".equals(key)) this.targetValue = Math.max(0, coerceInt(value, targetValue));
        if ("timeoutValue".equals(key)) this.timeoutValue = Math.max(1, coerceInt(value, timeoutValue));
        if ("targetUnit".equals(key)) this.targetUnit = parseTargetUnit(value != null ? value.toString() : targetUnit.name());
        if ("timeUnit".equals(key)) this.timeUnit = parseTimeUnit(value != null ? value.toString() : timeUnit.name());
        if ("stopCondition".equals(key)) this.stopCondition = parseStopCondition(value != null ? value.toString() : stopCondition.name());
        if ("targetBlockId".equals(key) && value instanceof String stringValue) this.targetBlockId = stringValue;
        if ("blockIds".equals(key) && value instanceof String legacy) {
            this.targetBlockId = legacy.split(",")[0];
            dev.nhann.botmanager.BotManagerMod.LOGGER.info("Auto-migrating legacy blockIds setting: {}", legacy);
        }
        if ("mode".equals(key)) {
            this.mode = parseMineMode(value != null ? value.toString() : mode.name());
            // Auto-initialize coordinates if they are zero
            if (this.mode != MineMode.AUTO_SEARCH && client.player != null) {
                if (targetX == 0 && targetY == 0 && targetZ == 0) {
                    this.targetX = client.player.getX();
                    this.targetY = client.player.getY();
                    this.targetZ = client.player.getZ();
                    this.mineYaw = client.player.getYaw();
                    this.minePitch = client.player.getPitch();
                }
            }
            // Reset Target Count stop condition if not in Auto Search
            if (this.mode != MineMode.AUTO_SEARCH && this.stopCondition == StopCondition.TARGET_COUNT) {
                this.stopCondition = StopCondition.INVENTORY_FULL;
            }
        }
    }

    @Override
    public NodeStatus getStatus() {
        return switch (internalState) {
            case EXPLORING, TRAVELING, MINING, COLLECTING, RETURNING -> NodeStatus.RUNNING;
            case SUCCESS -> NodeStatus.SUCCESS;
            case FAILURE -> NodeStatus.FAILURE;
            default -> NodeStatus.IDLE;
        };
    }

    private void handleNoMineTarget(MinecraftClient client) {
        currentTargetPos = null;
        blockedTargetTicks = 0;

        if (mode != MineMode.DIRECTIONAL) {
            return;
        }

        if (tryStartDirectionalReposition(client, "Repositioning to mining lane...")) {
            return;
        }

        manualNoBlockTicks++;
        int idleLimitTicks = Math.max(20, noBlockTimeout * 20);
        if (manualNoBlockTicks >= idleLimitTicks) {
            stopWithStatus(client, NodeStatus.SUCCESS, "No more reachable blocks in direction", "No more blocks ahead");
        }
    }

    private void reportAutoSearchProgress(int trackedItemCount) {
        if (trackedItemCount > lastTrackedItemCount) {
            dev.nhann.botmanager.BotManagerMod.getOrchestrator().onBlocksMined(trackedItemCount - lastTrackedItemCount);
        }
        lastTrackedItemCount = trackedItemCount;
    }

    private void startStableAutoSearch(MinecraftClient client) {
        Block targetBlock = resolveTargetBlock();
        if (targetBlock == null) {
            stopWithStatus(client, NodeStatus.FAILURE, "Unknown target block: " + targetBlockId, "Invalid target block");
            return;
        }

        internalState = State.MINING;
        internalStateTicks = 0;
        lastBlockFoundTick = elapsedTicks;
        manualNoBlockTicks = 0;
        blockedTargetTicks = 0;
        collectionTicks = 0;
        miningReturnPos = null;
        currentTargetItem = null;

        if (miningStartedTick == -1) {
            miningStartedTick = elapsedTicks;
        }

        configureAutoSearchBaritoneSettings();
        clearNavigationState();

        if (!acquireAutoSearchTarget(client)) {
            startAutoSearchExplore(client);
            return;
        }

        startBaritoneAutoSearchMining(client, targetBlock, "Mining " + describeTargetBlock() + "...");
    }

    private void tickAutoSearchMining(MinecraftClient client) {
        if (client.player == null || client.world == null) {
            return;
        }

        Block targetBlock = resolveTargetBlock();
        if (targetBlock == null) {
            stopWithStatus(client, NodeStatus.FAILURE, "Unknown target block: " + targetBlockId, "Invalid target block");
            return;
        }

        configureAutoSearchBaritoneSettings();

        if (isBaritoneAutoSearchMiningActive()) {
            if (autoTool) {
                BlockState visibleTargetState = currentTargetPos != null && client.world.getBlockState(currentTargetPos).isOf(targetBlock)
                    ? client.world.getBlockState(currentTargetPos)
                    : null;
                if (visibleTargetState != null && !visibleTargetState.isAir()) {
                    selectBestTool(client, visibleTargetState);
                }
            }
            lastBlockFoundTick = elapsedTicks;
            setStatus(NodeStatus.RUNNING, "Mining " + describeTargetBlock() + "...");
            return;
        }

        BlockPos previousTarget = currentTargetPos != null ? currentTargetPos.toImmutable() : null;
        currentTargetPos = null;

        if (acquireAutoSearchTarget(client)) {
            if (previousTarget != null
                && previousTarget.equals(currentTargetPos)
                && isAutoSearchTargetValid(client)) {
                ignoreAutoSearchTarget(previousTarget);
                currentTargetPos = null;
                if (!acquireAutoSearchTarget(client)) {
                    startAutoSearchExplore(client);
                    return;
                }
            }
            startBaritoneAutoSearchMining(client, targetBlock, "Moving in to mine " + describeTargetBlock() + "...");
            return;
        }

        startAutoSearchExplore(client);
    }

    private void tickAutoSearchExploring(MinecraftClient client) {
        if (client.player == null || client.world == null) {
            return;
        }

        if (currentExploreWaypoint == null) {
            issueNextAutoSearchExploreWaypoint(client);
            return;
        }

        NavigationSessionState navigationState = currentNavigationState();
        if (navigationState == NavigationSessionState.CALCULATING_PATH) {
            setStatus(NodeStatus.RUNNING, "Calculating path to scan farther out...");
            return;
        }
        if (navigationState == NavigationSessionState.EXECUTING) {
            setStatus(
                NodeStatus.RUNNING,
                "Scanning sector around "
                    + currentExploreWaypoint.getX() + ", " + currentExploreWaypoint.getZ()
                    + " for " + describeTargetBlock() + "..."
            );
            return;
        }

        clearNavigationState();

        if (acquireAutoSearchTarget(client)) {
            startBaritoneAutoSearchMining(client, resolveTargetBlock(), "Found " + describeTargetBlock() + ", moving in to mine...");
            return;
        }

        issueNextAutoSearchExploreWaypoint(client);
    }

    private boolean acquireAutoSearchTarget(MinecraftClient client) {
        Block targetBlock = resolveTargetBlock();
        if (targetBlock == null) {
            stopWithStatus(client, NodeStatus.FAILURE, "Unknown target block: " + targetBlockId, "Invalid target block");
            return false;
        }

        BlockPos nextTarget = findNearestAutoSearchTarget(client, targetBlock);
        if (nextTarget == null) {
            currentTargetPos = null;
            return false;
        }

        currentTargetPos = nextTarget.toImmutable();
        blockedTargetTicks = 0;
        currentExploreWaypoint = null;
        return true;
    }

    private void ignoreAutoSearchTarget(BlockPos pos) {
        if (pos == null) {
            return;
        }
        ignoredAutoSearchTargets.put(pos.toImmutable(), elapsedTicks + AUTO_SEARCH_TARGET_IGNORE_TICKS);
    }

    private boolean isAutoSearchTargetIgnored(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        Integer expiryTick = ignoredAutoSearchTargets.get(pos);
        if (expiryTick == null) {
            return false;
        }
        if (expiryTick <= elapsedTicks) {
            ignoredAutoSearchTargets.remove(pos);
            return false;
        }
        return true;
    }

    private void pruneIgnoredAutoSearchTargets() {
        ignoredAutoSearchTargets.entrySet().removeIf(entry -> entry.getValue() == null || entry.getValue() <= elapsedTicks);
    }

    private void startAutoSearchExplore(MinecraftClient client) {
        currentTargetPos = null;
        BaritoneAPI.getProvider().getPrimaryBaritone().getMineProcess().cancel();
        BlockInteractionHelper.resetBlockBreaking(client);
        internalState = State.EXPLORING;
        internalStateTicks = 0;
        blockedTargetTicks = 0;
        clearNavigationState();
        issueNextAutoSearchExploreWaypoint(client);
    }

    private void startBaritoneAutoSearchMining(MinecraftClient client, Block targetBlock, String statusMessage) {
        if (targetBlock == null) {
            stopWithStatus(client, NodeStatus.FAILURE, "Unknown target block: " + targetBlockId, "Invalid target block");
            return;
        }

        configureAutoSearchBaritoneSettings();
        BlockInteractionHelper.resetBlockBreaking(client);
        clearNavigationState();
        internalState = State.MINING;
        internalStateTicks = 0;
        blockedTargetTicks = 0;
        currentExploreWaypoint = null;
        if (miningStartedTick == -1) {
            miningStartedTick = elapsedTicks;
        }

        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        baritone.getCustomGoalProcess().onLostControl();
        baritone.getMineProcess().cancel();
        baritone.getMineProcess().mine(targetBlock);
        setStatus(NodeStatus.RUNNING, statusMessage);
    }

    private boolean isBaritoneAutoSearchMiningActive() {
        return BaritoneAPI.getProvider().getPrimaryBaritone().getMineProcess().isActive();
    }

    private void configureAutoSearchBaritoneSettings() {
        var settings = BaritoneAPI.getSettings();
        settings.autoTool.value = autoTool;
        settings.exploreForBlocks.value = false;
        settings.legitMine.value = false;
    }

    private boolean isAutoSearchTargetValid(MinecraftClient client) {
        if (client == null || client.world == null || currentTargetPos == null) {
            return false;
        }

        Block targetBlock = resolveTargetBlock();
        return targetBlock != null && client.world.getBlockState(currentTargetPos).isOf(targetBlock);
    }

    private void issueNextAutoSearchExploreWaypoint(MinecraftClient client) {
        if (client == null || client.player == null) {
            return;
        }

        advanceAutoSearchExploreSpiral();
        int waypointX = autoSearchOriginX + autoSearchExploreGridX * AUTO_SEARCH_EXPLORE_STEP_BLOCKS;
        int waypointZ = autoSearchOriginZ + autoSearchExploreGridZ * AUTO_SEARCH_EXPLORE_STEP_BLOCKS;
        currentExploreWaypoint = new BlockPos(waypointX, client.player.getBlockY(), waypointZ);

        clearNavigationState();
        startNavigation(
            NavigationRequest.builder(this, new GoalNear(currentExploreWaypoint, AUTO_SEARCH_EXPLORE_WAYPOINT_RADIUS), "Auto-search explore")
                .completionChecker(mc -> mc != null
                    && mc.player != null
                    && currentExploreWaypoint != null
                    && mc.player.squaredDistanceTo(Vec3d.ofCenter(currentExploreWaypoint))
                        <= (AUTO_SEARCH_EXPLORE_WAYPOINT_RADIUS * AUTO_SEARCH_EXPLORE_WAYPOINT_RADIUS))
                .distanceSqProvider(mc -> mc.player.getPos().squaredDistanceTo(Vec3d.ofCenter(currentExploreWaypoint)))
                .settleTicks(NAVIGATION_SETTLE_TICKS)
                .build()
        );

        setStatus(
            NodeStatus.RUNNING,
            "Searching farther for "
                + describeTargetBlock() + " near "
                + currentExploreWaypoint.getX() + ", " + currentExploreWaypoint.getZ()
                + "..."
        );
    }

    private void advanceAutoSearchExploreSpiral() {
        autoSearchExploreGridX += autoSearchExploreDirX;
        autoSearchExploreGridZ += autoSearchExploreDirZ;
        autoSearchExploreLegProgress++;

        if (autoSearchExploreLegProgress < autoSearchExploreLegLength) {
            return;
        }

        autoSearchExploreLegProgress = 0;
        int previousDirX = autoSearchExploreDirX;
        autoSearchExploreDirX = -autoSearchExploreDirZ;
        autoSearchExploreDirZ = previousDirX;
        autoSearchExploreLegsAtLength++;
        if (autoSearchExploreLegsAtLength >= 2) {
            autoSearchExploreLegsAtLength = 0;
            autoSearchExploreLegLength++;
        }
    }

    private void startNavigation(NavigationRequest request) {
        clearNavigationState();
        navigationHandle = BotManagerMod.getNavigationController().start(request, new NavigationListener() {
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
        });
    }

    private NavigationSessionState currentNavigationState() {
        return navigationHandle != null ? navigationHandle.state() : latestNavigationState;
    }

    private void clearNavigationState() {
        if (navigationHandle != null) {
            BotManagerMod.getNavigationController().cancel(navigationHandle);
            navigationHandle = null;
        }
        latestNavigationState = null;
    }

    private BlockPos findNearestAutoSearchTarget(MinecraftClient client, Block targetBlock) {
        if (client == null || client.world == null || client.player == null || targetBlock == null) {
            return null;
        }

        pruneIgnoredAutoSearchTargets();
        BlockPos origin = client.player.getBlockPos();
        BlockPos bestPos = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int dy = -AUTO_SEARCH_VERTICAL_RADIUS; dy <= AUTO_SEARCH_VERTICAL_RADIUS; dy++) {
            for (int dx = -AUTO_SEARCH_HORIZONTAL_RADIUS; dx <= AUTO_SEARCH_HORIZONTAL_RADIUS; dx++) {
                for (int dz = -AUTO_SEARCH_HORIZONTAL_RADIUS; dz <= AUTO_SEARCH_HORIZONTAL_RADIUS; dz++) {
                    BlockPos pos = origin.add(dx, dy, dz);
                    if (!client.world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                        continue;
                    }
                    if (!client.world.getBlockState(pos).isOf(targetBlock)) {
                        continue;
                    }
                    if (isAutoSearchTargetIgnored(pos)) {
                        continue;
                    }

                    double distSq = pos.getSquaredDistance(origin);
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        bestPos = pos.toImmutable();
                    }
                }
            }
        }

        return bestPos;
    }

    private Block resolveTargetBlock() {
        if (targetBlockId == null || targetBlockId.isBlank()) {
            return null;
        }
        try {
            Block block = Registries.BLOCK.get(Identifier.of(targetBlockId.trim()));
            return block != Blocks.AIR ? block : null;
        } catch (Exception exception) {
            return null;
        }
    }

    private String describeTargetBlock() {
        Block block = resolveTargetBlock();
        if (block != null) {
            return block.getName().getString();
        }
        return targetBlockId == null || targetBlockId.isBlank() ? "Unknown block" : targetBlockId;
    }

    private double readDouble(Map<String, Object> data, String key, double fallback) {
        Object value = data.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String stringValue) {
            try {
                return Double.parseDouble(stringValue);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private void startSpecificBlockNavigation() {
        BlockPos targetPos = new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ));
        internalState = State.TRAVELING;
        internalStateTicks = 0;
        startNavigation(
            NavigationRequest.builder(this, new GoalNear(targetPos, 3), "Mining target")
                .completionChecker(mc -> mc != null && isSpecificBlockReadyToMine(mc, targetPos))
                .distanceSqProvider(mc -> mc.player.getPos().squaredDistanceTo(Vec3d.ofCenter(targetPos)))
                .settleTicks(NAVIGATION_SETTLE_TICKS)
                .build()
        );
        setStatus(NodeStatus.RUNNING, "Calculating path to mining target...");
    }

    private void startDirectionalNavigation() {
        BlockPos targetPos = new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ));
        internalState = State.TRAVELING;
        internalStateTicks = 0;
        startNavigation(
            NavigationRequest.builder(this, new GoalBlock(targetPos), "Mining target")
                .completionChecker(this::isNearDirectionalStart)
                .distanceSqProvider(mc -> mc != null && mc.player != null
                    ? mc.player.getPos().squaredDistanceTo(targetX, targetY, targetZ)
                    : Double.NaN)
                .settleTicks(NAVIGATION_SETTLE_TICKS)
                .build()
        );
        setStatus(NodeStatus.RUNNING, "Calculating path to mining target...");
    }

    private void pauseForInputLock(MinecraftClient client) {
        NavigationHandle activeHandle = BotManagerMod.getNavigationController().getActiveHandle();
        boolean safeToReleaseDirectBaritone = activeHandle == null || activeHandle.owner() == this;
        boolean usesAutoSearchProcesses = mode == MineMode.AUTO_SEARCH || internalState == State.EXPLORING;
        clearNavigationState();
        BotManagerMod.getNavigationController().cancelOwner(this);
        if (client != null && client.options != null) {
            client.options.attackKey.setPressed(false);
        }
        BlockInteractionHelper.resetBlockBreaking(client);
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (usesAutoSearchProcesses) {
            baritone.getMineProcess().cancel();
            baritone.getExploreProcess().onLostControl();
        }
        if (!safeToReleaseDirectBaritone) {
            return;
        }

        baritone.getCustomGoalProcess().onLostControl();
        baritone.getPathingBehavior().cancelEverything();
        if (client != null && client.options != null) {
            client.options.attackKey.setPressed(false);
        }
        baritone.getInputOverrideHandler().clearAllKeys();
    }

    private void releaseBaritoneAutomationControl(MinecraftClient client) {
        NavigationHandle activeHandle = BotManagerMod.getNavigationController().getActiveHandle();
        boolean safeToReleaseDirectBaritone = activeHandle == null || activeHandle.owner() == this;
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        baritone.getMineProcess().cancel();
        baritone.getExploreProcess().onLostControl();
        if (!safeToReleaseDirectBaritone) {
            return;
        }
        baritone.getCustomGoalProcess().onLostControl();
        baritone.getPathingBehavior().cancelEverything();
        if (client != null && client.options != null) {
            client.options.attackKey.setPressed(false);
        }
        baritone.getInputOverrideHandler().clearAllKeys();
    }

    private boolean readBoolean(Map<String, Object> data, String key, boolean fallback) {
        Object value = data.get(key);
        if (value instanceof Boolean boolValue) {
            return boolValue;
        }
        if (value instanceof String stringValue) {
            String normalized = stringValue.trim();
            if ("true".equalsIgnoreCase(normalized)) {
                return true;
            }
            if ("false".equalsIgnoreCase(normalized)) {
                return false;
            }
            return fallback;
        }
        return fallback;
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

    private double coerceDouble(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String stringValue) {
            try {
                return Double.parseDouble(stringValue);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private boolean coerceBoolean(Object value, boolean fallback) {
        if (value instanceof Boolean boolValue) {
            return boolValue;
        }
        if (value instanceof String stringValue) {
            String normalized = stringValue.trim();
            if ("true".equalsIgnoreCase(normalized)) {
                return true;
            }
            if ("false".equalsIgnoreCase(normalized)) {
                return false;
            }
            return fallback;
        }
        return fallback;
    }

    private MineMode parseMineMode(String value) {
        try {
            return MineMode.valueOf(value);
        } catch (Exception exception) {
            return MineMode.AUTO_SEARCH;
        }
    }

    private StopCondition parseStopCondition(String value) {
        try {
            return StopCondition.valueOf(value);
        } catch (Exception exception) {
            return StopCondition.INVENTORY_FULL;
        }
    }

    private TargetUnit parseTargetUnit(String value) {
        try {
            return TargetUnit.valueOf(value);
        } catch (Exception exception) {
            return TargetUnit.ITEM;
        }
    }

    private TimeUnit parseTimeUnit(String value) {
        try {
            return TimeUnit.valueOf(value);
        } catch (Exception exception) {
            return TimeUnit.MINUTES;
        }
    }
}

