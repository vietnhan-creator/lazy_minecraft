package dev.nhann.botmanager.nodes;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import dev.nhann.botmanager.orchestrator.InputLockManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.screen.AbstractCraftingScreenHandler;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

@BotNode(
    type = "autocraft",
    displayName = "Auto Craft",
    icon = "⚒",
    category = "Automation"
)
public class AutoCraftNode extends AbstractPipelineNode {
    private static final String CRAFTING_TABLE_ID = "minecraft:crafting_table";
    private static final int TABLE_SEARCH_RADIUS = 20;
    private static final int OUTPUT_WAIT_TICKS = 12;
    private static final int CRAFT_SYNC_GRACE_TICKS = 4;
    private static final int TABLE_OPEN_RETRY_TICKS = 10;
    private static final int MAX_TABLE_OPEN_ATTEMPTS = 6;
    private static final int MAX_DEPENDENCY_DEPTH = 4;
    private static final int PLACEMENT_SEARCH_RADIUS = 8;

    private enum State {
        IDLE,
        PREPARING,
        CRAFTING_PREREQUISITE,
        SEARCHING_TABLE,
        TRAVELING,
        TRAVELING_TO_PLACEMENT,
        PLACING_TABLE,
        OPENING_TABLE,
        CLICKING_RECIPE,
        WAITING_OUTPUT,
        TAKING_RESULT,
        CLEANUP,
        SUCCESS,
        FAILURE
    }

    private enum CraftPurpose {
        TARGET,
        PREREQUISITE_TABLE
    }

    private enum PrerequisiteReason {
        TARGET_MATERIALS,
        CRAFTING_TABLE
    }

    public enum CraftGoalMode {
        EXACT_COUNT("Exact Count"),
        UNTIL_MATERIALS_EXHAUSTED("Until Materials Exhausted");

        private final String label;

        CraftGoalMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public static CraftGoalMode fromString(String rawValue) {
            if (rawValue == null || rawValue.isBlank()) {
                return EXACT_COUNT;
            }
            try {
                return CraftGoalMode.valueOf(rawValue.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                return EXACT_COUNT;
            }
        }
    }

    private enum TablePreparationResult {
        STARTED,
        NO_RECIPE,
        MISSING_INGREDIENTS
    }

    private record DependencyPlan(String itemId, int craftCount, String displayName, List<DependencyPlan> prerequisites) {
    }

    private record ResolveResult(boolean resolved, DependencyPlan plan) {
    }

    private record PlacementTarget(BlockPos placePos, BlockPos standPos) {
    }

    public static final class CraftTarget {
        private String itemId;
        private int craftCount;
        private CraftGoalMode mode;

        public CraftTarget(String itemId, int craftCount) {
            this(itemId, craftCount, CraftGoalMode.EXACT_COUNT);
        }

        public CraftTarget(String itemId, int craftCount, CraftGoalMode mode) {
            this.itemId = itemId;
            this.craftCount = craftCount;
            this.mode = mode != null ? mode : CraftGoalMode.EXACT_COUNT;
        }

        public String getItemId() {
            return itemId;
        }

        public void setItemId(String itemId) {
            this.itemId = itemId;
        }

        public int getCraftCount() {
            return craftCount;
        }

        public void setCraftCount(int craftCount) {
            this.craftCount = craftCount;
        }

        public CraftGoalMode getMode() {
            return mode;
        }

        public void setMode(CraftGoalMode mode) {
            this.mode = mode != null ? mode : CraftGoalMode.EXACT_COUNT;
        }
    }

    private State internalState = State.IDLE;
    private CraftPurpose craftPurpose = CraftPurpose.TARGET;
    private List<CraftTarget> targets = new ArrayList<>();
    private int currentItemIndex = 0;
    private int itemsCraftedForCurrent = 0;

    // Settings
    private int maxCraftsEach = 1;
    private boolean stopOnMissing = true;
    private boolean recycleTable = false;

    private List<CraftingUtils.CraftingRecipeCandidate> currentCandidates = List.of();
    private CraftingUtils.CraftingRecipeCandidate currentCandidate = null;
    private int currentCandidateIndex = -1;
    private CraftingUtils.CraftingRecipeCandidate tablePrerequisiteCandidate = null;
    private AutoCraftNode prerequisiteCrafter = null;
    private String prerequisiteSummary = "";
    private PrerequisiteReason prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
    private int dependencyDepth = 0;

    private BlockPos tablePos = null;
    private int stateTicks = 0;
    private int outputWaitTicks = 0;
    private int tableOpenAttempts = 0;
    private boolean placedTableByUs = false;
    private BlockPos placedTablePos = null;
    private BlockPos plannedPlacementPos = null;
    private BlockPos plannedPlacementStandPos = null;

    // Getters and Setters for UI and Serialization
    public List<CraftTarget> getTargets() {
        return targets;
    }

    public List<String> getTargetItems() {
        return targets.stream().map(CraftTarget::getItemId).toList();
    }

    public int getMaxCraftsEach() {
        return maxCraftsEach;
    }

    public void setMaxCraftsEach(int val) {
        this.maxCraftsEach = Math.max(1, Math.min(999, val));
    }

    public void addTargetItem(String itemId) {
        if (itemId == null) {
            return;
        }
        String trimmed = itemId.trim();
        if (trimmed.isBlank()) {
            return;
        }
        targets.add(new CraftTarget(trimmed, normalizeCraftCount(maxCraftsEach), CraftGoalMode.EXACT_COUNT));
    }

    public void removeTarget(int index) {
        if (index < 0 || index >= targets.size()) {
            return;
        }
        targets.remove(index);
    }

    public void clearTargets() {
        targets.clear();
    }

    public void setTargetCraftCount(int index, int craftCount) {
        if (index < 0 || index >= targets.size()) {
            return;
        }
        targets.get(index).setCraftCount(normalizeCraftCount(craftCount));
    }

    public CraftGoalMode getTargetMode(int index) {
        if (index < 0 || index >= targets.size()) {
            return CraftGoalMode.EXACT_COUNT;
        }
        CraftGoalMode mode = targets.get(index).getMode();
        return mode != null ? mode : CraftGoalMode.EXACT_COUNT;
    }

    public void setTargetMode(int index, CraftGoalMode mode) {
        if (index < 0 || index >= targets.size()) {
            return;
        }
        targets.get(index).setMode(mode);
        if (getTargetMode(index) == CraftGoalMode.EXACT_COUNT) {
            targets.get(index).setCraftCount(normalizeCraftCount(targets.get(index).getCraftCount()));
        }
    }

    public boolean isStopOnMissing() {
        return stopOnMissing;
    }

    public void setStopOnMissing(boolean val) {
        this.stopOnMissing = val;
    }

    public boolean isRecycleTable() {
        return recycleTable;
    }

    public void setRecycleTable(boolean val) {
        this.recycleTable = val;
    }

    public void setDependencyDepth(int dependencyDepth) {
        this.dependencyDepth = Math.max(0, dependencyDepth);
    }

    @Override
    public void onStart(MinecraftClient client) {
        reset();
        if (client == null || client.player == null || client.world == null || client.interactionManager == null) {
            setStatus(NodeStatus.FAILURE, "Client unavailable");
            internalState = State.FAILURE;
            return;
        }
        if (targets.isEmpty()) {
            stopWithStatus(client, NodeStatus.FAILURE, "No items selected for crafting", "No items selected");
            return;
        }
        internalState = State.PREPARING;
        setStatus(NodeStatus.RUNNING, "Preparing Auto Craft...");
    }

    @Override
    public void onTick(MinecraftClient client) {
        if (internalState == State.IDLE || internalState == State.SUCCESS || internalState == State.FAILURE) {
            return;
        }

        if (client.player == null || client.world == null || client.interactionManager == null) {
            stopWithStatus(client, NodeStatus.FAILURE, "Client unavailable", "Client unavailable");
            return;
        }

        stateTicks++;

        InputLockManager lockManager = dev.nhann.botmanager.BotManagerMod.getInputLockManager();
        if (!lockManager.tryAcquire(this, InputLockManager.Priority.NORMAL)) {
            setStatus(NodeStatus.RUNNING, "Paused: Awaiting Input Lock...");
            return;
        }
        lockManager.refresh(this);

        switch (internalState) {
            case PREPARING -> tickPreparing(client);
            case CRAFTING_PREREQUISITE -> tickCraftingPrerequisite(client);
            case SEARCHING_TABLE -> tickSearchingTable(client);
            case TRAVELING -> tickTraveling(client);
            case TRAVELING_TO_PLACEMENT -> tickTravelingToPlacement(client);
            case PLACING_TABLE -> tickPlacingTable(client);
            case OPENING_TABLE -> tickOpeningTable(client);
            case CLICKING_RECIPE -> tickClickingRecipe(client);
            case WAITING_OUTPUT -> tickWaitingOutput(client);
            case TAKING_RESULT -> tickTakingResult(client);
            case CLEANUP -> tickCleanup(client);
            case IDLE, SUCCESS, FAILURE -> {
            }
        }
    }

    private void tickPreparing(MinecraftClient client) {
        if (currentItemIndex >= targets.size()) {
            if (recycleTable && placedTableByUs) {
                internalState = State.CLEANUP;
                setStatus(NodeStatus.RUNNING, "Cleaning up placed Crafting Table...");
            } else {
                stopWithStatus(client, NodeStatus.SUCCESS, "All items crafted successfully", "Crafting complete");
            }
            return;
        }

        String itemId = getCurrentTargetItemId();
        if (itemId == null) {
            advanceToNextTarget(client, "Skipping invalid target entry");
            return;
        }

        if (!isKnownItemId(itemId)) {
            handleTargetUnavailable(client, "Unknown item id: " + itemId);
            return;
        }

        currentCandidates = CraftingUtils.getRecipesForItem(client, itemId);
        if (currentCandidates.isEmpty()) {
            handleTargetUnavailable(client, "No known crafting recipe for " + describeItem(itemId));
            return;
        }

        if (!selectCraftableTargetCandidate(client, 0)) {
            if (tryBeginPrerequisiteCraft(client)) {
                return;
            }
            if (isCurrentTargetUntilMaterialsExhausted()) {
                advanceToNextTarget(client, "No craftable materials left for " + describeItem(itemId));
            } else {
                handleTargetUnavailable(client, "Missing materials for " + describeItem(itemId));
            }
        }
    }

    private void tickSearchingTable(MinecraftClient client) {
        if (currentCandidate == null || !currentCandidate.requiresCraftingTable()) {
            internalState = State.CLICKING_RECIPE;
            stateTicks = 0;
            return;
        }

        if (client.currentScreen instanceof InventoryScreen) {
            closeCraftingScreenIfOpen(client);
            setStatus(NodeStatus.RUNNING, "Closing inventory before using Crafting Table...");
            return;
        }

        BlockPos foundPos = findNearbyCraftingTable(client);
        if (foundPos != null) {
            tablePos = foundPos;
            double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(tablePos));
            if (distSq < 16.0) {
                internalState = State.OPENING_TABLE;
                stateTicks = 0;
                tableOpenAttempts = 0;
                setStatus(NodeStatus.RUNNING, "Opening nearby Crafting Table...");
            } else {
                internalState = State.TRAVELING;
                stateTicks = 0;
                BaritoneAPI.getProvider().getPrimaryBaritone()
                    .getCustomGoalProcess()
                    .setGoalAndPath(new GoalNear(tablePos, 2));
                setStatus(NodeStatus.RUNNING, "Moving to Crafting Table...");
            }
            return;
        }

        if (findCraftingTableInventorySlot(client) != -1) {
            internalState = State.PLACING_TABLE;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Placing Crafting Table...");
            return;
        }

        switch (beginCraftingTablePreparation(client)) {
            case STARTED -> {
                stateTicks = 0;
            }
            case NO_RECIPE -> handleTableRequirementUnavailable(
                client,
                "Crafting table required but no known recipe is available"
            );
            case MISSING_INGREDIENTS -> handleTableRequirementUnavailable(
                client,
                "Crafting table required but missing materials"
            );
        }
    }

    private void tickTraveling(MinecraftClient client) {
        if (tablePos == null || !client.world.getBlockState(tablePos).isOf(Blocks.CRAFTING_TABLE)) {
            internalState = State.SEARCHING_TABLE;
            stateTicks = 0;
            return;
        }

        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(tablePos));
        if (distSq < 16.0) {
            BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
            internalState = State.OPENING_TABLE;
            stateTicks = 0;
            tableOpenAttempts = 0;
            setStatus(NodeStatus.RUNNING, "Opening Crafting Table...");
        } else if (!BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().isPathing() && stateTicks % 20 == 0) {
            BaritoneAPI.getProvider().getPrimaryBaritone()
                .getCustomGoalProcess()
                .setGoalAndPath(new GoalNear(tablePos, 2));
        }
    }

    private void tickPlacingTable(MinecraftClient client) {
        if (!(client.player.currentScreenHandler instanceof PlayerScreenHandler handler)) {
            client.player.closeHandledScreen();
            setStatus(NodeStatus.RUNNING, "Returning to inventory before placing Crafting Table...");
            return;
        }

        int hotbarSlot = findCraftingTableHotbarSlot(client);
        if (hotbarSlot == -1) {
            int inventorySlot = findCraftingTableInventorySlot(client);
            if (inventorySlot == -1) {
                internalState = State.SEARCHING_TABLE;
                stateTicks = 0;
                return;
            }

            int slotId = findPlayerInventorySlotId(handler, inventorySlot);
            if (slotId == -1) {
                stopWithStatus(client, NodeStatus.FAILURE, "Unable to access Crafting Table slot", "Crafting Table slot unavailable");
                return;
            }

            int targetHotbar = chooseStagingHotbarSlot(client, Items.CRAFTING_TABLE);

            client.interactionManager.clickSlot(handler.syncId, slotId, targetHotbar, SlotActionType.SWAP, client.player);
            refreshHeldHotbarSlot(client, targetHotbar);
            setStatus(NodeStatus.RUNNING, "Moving Crafting Table to hotbar...");
            return;
        }

        if (!prepareHeldCraftingTable(client, hotbarSlot)) {
            return;
        }

        PlacementTarget placementTarget = getPlacementTarget(client);
        if (placementTarget == null) {
            handleTableRequirementUnavailable(client, "No valid spot to place Crafting Table");
            return;
        }

        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(placementTarget.standPos()));
        if (distSq > 9.0) {
            plannedPlacementPos = placementTarget.placePos().toImmutable();
            plannedPlacementStandPos = placementTarget.standPos().toImmutable();
            internalState = State.TRAVELING_TO_PLACEMENT;
            stateTicks = 0;
            BaritoneAPI.getProvider().getPrimaryBaritone()
                .getCustomGoalProcess()
                .setGoalAndPath(new GoalNear(plannedPlacementStandPos, 1));
            setStatus(NodeStatus.RUNNING, "Moving to a clear spot for Crafting Table...");
            return;
        }

        BlockPos placementPos = placementTarget.placePos();
        BlockHitResult hit = new BlockHitResult(Vec3d.ofCenter(placementPos.down()), Direction.UP, placementPos.down(), false);
        client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
        client.player.swingHand(Hand.MAIN_HAND);

        tablePos = placementPos;
        placedTablePos = placementPos.toImmutable();
        placedTableByUs = true;
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        internalState = State.OPENING_TABLE;
        stateTicks = 0;
        tableOpenAttempts = 0;
        setStatus(NodeStatus.RUNNING, "Placed Crafting Table, opening...");
    }

    private void tickTravelingToPlacement(MinecraftClient client) {
        PlacementTarget placementTarget = getPlacementTarget(client);
        if (placementTarget == null) {
            plannedPlacementPos = null;
            plannedPlacementStandPos = null;
            internalState = State.PLACING_TABLE;
            stateTicks = 0;
            return;
        }

        plannedPlacementPos = placementTarget.placePos().toImmutable();
        plannedPlacementStandPos = placementTarget.standPos().toImmutable();
        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(plannedPlacementStandPos));
        if (distSq <= 9.0) {
            BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
            internalState = State.PLACING_TABLE;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Found a clear placement spot...");
            return;
        }

        if (!BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().isPathing() || stateTicks % 20 == 0) {
            BaritoneAPI.getProvider().getPrimaryBaritone()
                .getCustomGoalProcess()
                .setGoalAndPath(new GoalNear(plannedPlacementStandPos, 1));
        }
        setStatus(NodeStatus.RUNNING, "Moving to a clear spot for Crafting Table...");
    }

    private void tickOpeningTable(MinecraftClient client) {
        if (!(getActiveCandidate() != null && getActiveCandidate().requiresCraftingTable())) {
            internalState = State.CLICKING_RECIPE;
            stateTicks = 0;
            return;
        }

        if (client.player.currentScreenHandler instanceof CraftingScreenHandler) {
            internalState = State.CLICKING_RECIPE;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Crafting station ready");
            return;
        }

        if (tablePos == null) {
            internalState = State.SEARCHING_TABLE;
            stateTicks = 0;
            return;
        }

        if (!client.world.getBlockState(tablePos).isOf(Blocks.CRAFTING_TABLE)) {
            if (stateTicks < 5) {
                return;
            }
            internalState = State.SEARCHING_TABLE;
            stateTicks = 0;
            return;
        }

        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(tablePos));
        if (distSq > 20.25) {
            internalState = State.TRAVELING;
            stateTicks = 0;
            return;
        }

        if (stateTicks == 1 || stateTicks % TABLE_OPEN_RETRY_TICKS == 0) {
            BlockHitResult hit = new BlockHitResult(Vec3d.ofCenter(tablePos), Direction.UP, tablePos, false);
            client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
            tableOpenAttempts++;
        }

        if (tableOpenAttempts > MAX_TABLE_OPEN_ATTEMPTS) {
            stopWithStatus(client, NodeStatus.FAILURE, "Unable to open Crafting Table", "Failed to open Crafting Table");
        }
    }

    private void tickClickingRecipe(MinecraftClient client) {
        CraftingUtils.CraftingRecipeCandidate candidate = getActiveCandidate();
        if (candidate == null) {
            internalState = craftPurpose == CraftPurpose.TARGET ? State.PREPARING : State.SEARCHING_TABLE;
            stateTicks = 0;
            return;
        }

        if (candidate.requiresCraftingTable()) {
            if (!(client.player.currentScreenHandler instanceof CraftingScreenHandler)) {
                internalState = State.OPENING_TABLE;
                stateTicks = 0;
                return;
            }
        } else {
            if (!ensureInventoryCraftingScreen(client)) {
                return;
            }
            if (!(client.player.currentScreenHandler instanceof PlayerScreenHandler)) {
                client.player.closeHandledScreen();
                setStatus(NodeStatus.RUNNING, "Returning to inventory crafting...");
                return;
            }
        }

        AbstractCraftingScreenHandler handler = getActiveCraftingHandler(client);
        if (handler == null) {
            return;
        }

        if (candidate.usesManualPlacement() && isExpectedOutput(handler.getOutputSlot().getStack(), getActiveOutputItemId())) {
            internalState = State.TAKING_RESULT;
            stateTicks = 0;
            return;
        }

        if (!CraftingUtils.isRecipeReady(client, candidate)
            && !CraftingUtils.requestIntegratedRecipeUnlock(client, candidate)) {
            handleActiveCraftUnavailable(client, "Recipe is unavailable for " + candidate.displayName());
            return;
        }

        if (!CraftingUtils.canCraft(client.player, candidate)) {
            if (stateTicks <= CRAFT_SYNC_GRACE_TICKS) {
                setStatus(NodeStatus.RUNNING, "Waiting for inventory sync...");
                return;
            }
            if (handleExhaustedTarget(client, "Finished crafting all possible " + describeItem(getCurrentTargetItemId()))) {
                return;
            }
            handleActiveCraftUnavailable(client, "Missing materials for " + candidate.displayName());
            return;
        }

        if (candidate.usesManualPlacement()) {
            if (!fillManualCraftingGrid(client, handler, candidate)) {
                return;
            }
        } else {
            client.interactionManager.clickRecipe(handler.syncId, candidate.recipeId(), false);
            client.player.onRecipeDisplayed(candidate.recipeId());
        }
        outputWaitTicks = 0;
        internalState = State.WAITING_OUTPUT;
        stateTicks = 0;
        setStatus(
            NodeStatus.RUNNING,
            (candidate.usesManualPlacement() ? "Placing recipe for " : "Filling recipe for ") + candidate.displayName() + "..."
        );
    }

    private void tickWaitingOutput(MinecraftClient client) {
        CraftingUtils.CraftingRecipeCandidate candidate = getActiveCandidate();
        if (candidate == null) {
            internalState = craftPurpose == CraftPurpose.TARGET ? State.PREPARING : State.SEARCHING_TABLE;
            stateTicks = 0;
            return;
        }

        AbstractCraftingScreenHandler handler = getActiveCraftingHandler(client);
        if (handler == null) {
            internalState = candidate.requiresCraftingTable() ? State.OPENING_TABLE : State.CLICKING_RECIPE;
            stateTicks = 0;
            return;
        }

        if (isExpectedOutput(handler.getOutputSlot().getStack(), getActiveOutputItemId())) {
            internalState = State.TAKING_RESULT;
            stateTicks = 0;
            return;
        }

        outputWaitTicks++;
        if (outputWaitTicks < OUTPUT_WAIT_TICKS) {
            return;
        }

        if (!CraftingUtils.canCraft(client.player, candidate)) {
            if (handleExhaustedTarget(client, "Finished crafting all possible " + describeItem(getCurrentTargetItemId()))) {
                return;
            }
            handleActiveCraftUnavailable(client, "Missing materials for " + candidate.displayName());
            return;
        }

        if (candidate.source() == CraftingUtils.RecipeSource.CLIENT_MANAGER && !candidate.availableInRecipeBook()) {
            handleActiveCraftUnavailable(
                client,
                "Server rejected recipe autofill or recipe is unavailable on this server for " + candidate.displayName()
            );
            return;
        }

        handleActiveCraftUnavailable(
            client,
            (candidate.usesManualPlacement() ? "Manual recipe did not populate output for " : "Recipe did not populate output for ")
                + candidate.displayName()
        );
    }

    private void tickTakingResult(MinecraftClient client) {
        CraftingUtils.CraftingRecipeCandidate candidate = getActiveCandidate();
        AbstractCraftingScreenHandler handler = getActiveCraftingHandler(client);
        if (candidate == null || handler == null) {
            internalState = craftPurpose == CraftPurpose.TARGET ? State.PREPARING : State.SEARCHING_TABLE;
            stateTicks = 0;
            return;
        }

        Slot outputSlot = handler.getOutputSlot();
        ItemStack output = outputSlot.getStack();
        if (!isExpectedOutput(output, getActiveOutputItemId())) {
            internalState = State.WAITING_OUTPUT;
            stateTicks = 0;
            outputWaitTicks = 0;
            return;
        }

        int expectedOutputCount = output.getCount();
        int movedItemCount = takeSingleCraftResult(client, handler, output.copy(), getActiveOutputItemId());

        if (movedItemCount < expectedOutputCount) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Unable to move crafted result for " + candidate.displayName(),
                "Inventory full while taking result"
            );
            return;
        }

        if (craftPurpose == CraftPurpose.PREREQUISITE_TABLE) {
            closeCraftingScreenIfOpen(client);
            tablePrerequisiteCandidate = null;
            craftPurpose = CraftPurpose.TARGET;
            internalState = State.SEARCHING_TABLE;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Crafting Table crafted successfully");
            return;
        }

        itemsCraftedForCurrent += movedItemCount;

        int targetCraftCount = getCurrentTargetCraftCount();
        if (isCurrentTargetExactCount() && itemsCraftedForCurrent >= targetCraftCount) {
            advanceToNextTarget(client, "Finished crafting " + describeItem(getCurrentTargetItemId()));
            return;
        }

        internalState = State.CLICKING_RECIPE;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, "Preparing next craft for " + currentCandidate.displayName() + "...");
    }

    private void tickCleanup(MinecraftClient client) {
        closeCraftingScreenIfOpen(client);

        BlockPos cleanupTablePos = placedTablePos != null ? placedTablePos : tablePos;
        if (cleanupTablePos == null || !client.world.getBlockState(cleanupTablePos).isOf(Blocks.CRAFTING_TABLE)) {
            placedTableByUs = false;
            placedTablePos = null;
            stopWithStatus(client, NodeStatus.SUCCESS, "All done", "Task finished");
            return;
        }

        BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(cleanupTablePos, 2));
        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(cleanupTablePos));
        if (distSq < 16.0) {
            if (!BlockInteractionHelper.breakVisibleBlock(client, cleanupTablePos)) {
                setStatus(NodeStatus.RUNNING, "Aligning to reclaim placed Crafting Table...");
                return;
            }
            if (client.world.getBlockState(cleanupTablePos).isAir()) {
                placedTableByUs = false;
                placedTablePos = null;
                tablePos = null;
                stopWithStatus(client, NodeStatus.SUCCESS, "All done, placed Crafting Table reclaimed", "Task finished");
            } else {
                setStatus(NodeStatus.RUNNING, "Recycling placed Crafting Table...");
            }
        } else {
            setStatus(NodeStatus.RUNNING, "Returning to reclaim placed Crafting Table...");
        }
    }

    private void tickCraftingPrerequisite(MinecraftClient client) {
        if (prerequisiteCrafter == null) {
            internalState = prerequisiteReason == PrerequisiteReason.CRAFTING_TABLE ? State.SEARCHING_TABLE : State.PREPARING;
            stateTicks = 0;
            return;
        }

        if (prerequisiteCrafter.getStatus() == NodeStatus.RUNNING || prerequisiteCrafter.getStatus() == NodeStatus.IDLE) {
            prerequisiteCrafter.onTick(client);
            setStatus(
                NodeStatus.RUNNING,
                prerequisiteSummary.isBlank()
                    ? prerequisiteCrafter.getStatusDetail()
                    : prerequisiteSummary + " -> " + prerequisiteCrafter.getStatusDetail()
            );
            return;
        }

        NodeStatus result = prerequisiteCrafter.getStatus();
        prerequisiteCrafter.onStop(client);
        prerequisiteCrafter = null;
        prerequisiteSummary = "";
        PrerequisiteReason completedReason = prerequisiteReason;
        prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
        stateTicks = 0;

        if (result == NodeStatus.SUCCESS) {
            if (completedReason == PrerequisiteReason.CRAFTING_TABLE) {
                internalState = State.SEARCHING_TABLE;
                setStatus(NodeStatus.RUNNING, "Crafting Table crafted, preparing placement...");
            } else {
                internalState = State.PREPARING;
                setStatus(NodeStatus.RUNNING, "Prerequisite crafted, resuming " + describeItem(getCurrentTargetItemId()));
            }
        } else {
            if (completedReason == PrerequisiteReason.CRAFTING_TABLE) {
                handleTableRequirementUnavailable(client, "Missing materials to craft prerequisite Crafting Table");
            } else {
                handleTargetUnavailable(client, "Missing materials to craft prerequisite for " + describeItem(getCurrentTargetItemId()));
            }
        }
    }

    private boolean tryBeginPrerequisiteCraft(MinecraftClient client) {
        if (client == null || client.player == null || craftPurpose != CraftPurpose.TARGET) {
            return false;
        }
        if (prerequisiteCrafter != null || dependencyDepth >= MAX_DEPENDENCY_DEPTH) {
            return false;
        }

        DependencyPlan plan = findCraftableDependencyPlan(client, getCurrentTargetItemId(), getRequiredOutputCountForCurrentTarget());
        if (plan == null || plan.itemId() == null || plan.itemId().isBlank()) {
            return false;
        }

        AutoCraftNode crafter = new AutoCraftNode();
        crafter.addTargetItem(plan.itemId());
        crafter.setTargetCraftCount(0, Math.max(1, plan.craftCount()));
        crafter.setTargetMode(0, CraftGoalMode.EXACT_COUNT);
        crafter.setStopOnMissing(true);
        crafter.setRecycleTable(true);
        crafter.setMaxCraftsEach(Math.max(1, plan.craftCount()));
        crafter.setDependencyDepth(dependencyDepth + 1);
        crafter.onStart(client);
        if (crafter.getStatus() == NodeStatus.FAILURE) {
            crafter.onStop(client);
            return false;
        }

        prerequisiteCrafter = crafter;
        prerequisiteSummary = "Crafting prerequisite " + (plan.displayName() == null || plan.displayName().isBlank()
            ? describeItem(plan.itemId())
            : plan.displayName());
        prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
        dev.nhann.botmanager.BotManagerMod.getInputLockManager().release(this);
        internalState = State.CRAFTING_PREREQUISITE;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, prerequisiteSummary + "...");
        return true;
    }

    private boolean tryBeginCraftingTablePrerequisiteCraft(MinecraftClient client) {
        if (client == null || client.player == null || prerequisiteCrafter != null || dependencyDepth >= MAX_DEPENDENCY_DEPTH) {
            return false;
        }

        AutoCraftNode crafter = new AutoCraftNode();
        crafter.addTargetItem(CRAFTING_TABLE_ID);
        crafter.setTargetCraftCount(0, 1);
        crafter.setTargetMode(0, CraftGoalMode.EXACT_COUNT);
        crafter.setStopOnMissing(true);
        crafter.setRecycleTable(false);
        crafter.setMaxCraftsEach(1);
        crafter.setDependencyDepth(dependencyDepth + 1);
        crafter.onStart(client);
        if (crafter.getStatus() == NodeStatus.FAILURE) {
            crafter.onStop(client);
            return false;
        }

        prerequisiteCrafter = crafter;
        prerequisiteSummary = "Crafting prerequisite Crafting Table";
        prerequisiteReason = PrerequisiteReason.CRAFTING_TABLE;
        dev.nhann.botmanager.BotManagerMod.getInputLockManager().release(this);
        internalState = State.CRAFTING_PREREQUISITE;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, prerequisiteSummary + "...");
        return true;
    }

    private DependencyPlan findCraftableDependencyPlan(
        MinecraftClient client,
        String targetItemId,
        int requiredOutputCount
    ) {
        if (targetItemId == null || targetItemId.isBlank() || requiredOutputCount <= 0) {
            return null;
        }

        Map<String, Integer> availableItems = snapshotInventoryCounts(client);
        availableItems.put(targetItemId, 0);

        ResolveResult result = resolveCraftRequirement(
            client,
            targetItemId,
            requiredOutputCount,
            availableItems,
            new HashSet<>(),
            dependencyDepth
        );
        if (!result.resolved() || result.plan() == null) {
            return null;
        }

        return findDeepestPrerequisite(result.plan());
    }

    private ResolveResult resolveCraftRequirement(
        MinecraftClient client,
        String targetItemId,
        int requiredCount,
        Map<String, Integer> availableItems,
        Set<String> visiting,
        int depth
    ) {
        if (targetItemId == null || targetItemId.isBlank() || requiredCount <= 0) {
            return new ResolveResult(false, null);
        }

        int availableCount = availableItems.getOrDefault(targetItemId, 0);
        if (availableCount >= requiredCount) {
            availableItems.put(targetItemId, availableCount - requiredCount);
            return new ResolveResult(true, null);
        }

        if (depth > MAX_DEPENDENCY_DEPTH || !visiting.add(targetItemId)) {
            return new ResolveResult(false, null);
        }

        int missingOutput = requiredCount - availableCount;
        availableItems.put(targetItemId, 0);
        List<CraftingUtils.CraftingRecipeCandidate> candidates = CraftingUtils.getRecipesForItem(client, targetItemId);
        for (CraftingUtils.CraftingRecipeCandidate candidate : candidates) {
            if (!targetItemId.equals(candidate.outputId())) {
                continue;
            }

            int outputCount = Math.max(1, candidate.previewStack().getCount());
            int craftsNeeded = Math.max(1, (missingOutput + outputCount - 1) / outputCount);
            Map<String, Integer> workingItems = new HashMap<>(availableItems);
            List<DependencyPlan> prerequisitePlans = new ArrayList<>();
            boolean resolvable = true;

            for (CraftingUtils.IngredientRequirement requirement : CraftingUtils.getResolvedIngredients(client, candidate)) {
                int neededAmount = requirement.count() * craftsNeeded;
                ResolveResult ingredientResult = resolveCraftRequirementForIngredientOptions(
                    client,
                    requirement,
                    neededAmount,
                    workingItems,
                    new HashSet<>(visiting),
                    depth + 1
                );
                if (!ingredientResult.resolved()) {
                    resolvable = false;
                    break;
                }
                if (ingredientResult.plan() != null) {
                    prerequisitePlans.add(ingredientResult.plan());
                }
            }

            if (resolvable) {
                int remainingOutput = workingItems.getOrDefault(targetItemId, 0) + craftsNeeded * outputCount - requiredCount;
                workingItems.put(targetItemId, Math.max(0, remainingOutput));
                availableItems.clear();
                availableItems.putAll(workingItems);
                return new ResolveResult(
                    true,
                    new DependencyPlan(targetItemId, requiredCount, candidate.displayName(), List.copyOf(prerequisitePlans))
                );
            }
        }

        return new ResolveResult(false, null);
    }

    private ResolveResult resolveCraftRequirementForIngredientOptions(
        MinecraftClient client,
        CraftingUtils.IngredientRequirement requirement,
        int requiredCount,
        Map<String, Integer> availableItems,
        Set<String> visiting,
        int depth
    ) {
        if (requirement == null || requirement.itemIds() == null || requirement.itemIds().isEmpty()) {
            return new ResolveResult(false, null);
        }

        if (requiredCount <= 0) {
            return new ResolveResult(true, null);
        }

        return resolveCraftRequirementAcrossAlternatives(
            client,
            requirement.itemIds(),
            requiredCount,
            availableItems,
            visiting,
            depth
        );
    }

    private ResolveResult resolveCraftRequirementAcrossAlternatives(
        MinecraftClient client,
        List<String> itemIds,
        int remainingCount,
        Map<String, Integer> availableItems,
        Set<String> visiting,
        int depth
    ) {
        if (remainingCount <= 0) {
            return new ResolveResult(true, null);
        }

        for (String itemId : itemIds) {
            if (itemId == null || itemId.isBlank()) {
                continue;
            }

            Map<String, Integer> workingItems = new HashMap<>(availableItems);
            ResolveResult currentResult = resolveCraftRequirement(client, itemId, 1, workingItems, new HashSet<>(visiting), depth);
            if (!currentResult.resolved()) {
                continue;
            }

            ResolveResult remainingResult = resolveCraftRequirementAcrossAlternatives(
                client,
                itemIds,
                remainingCount - 1,
                workingItems,
                new HashSet<>(visiting),
                depth
            );
            if (!remainingResult.resolved()) {
                continue;
            }

            availableItems.clear();
            availableItems.putAll(workingItems);
            return new ResolveResult(
                true,
                currentResult.plan() != null ? currentResult.plan() : remainingResult.plan()
            );
        }

        return new ResolveResult(false, null);
    }

    private DependencyPlan findDeepestPrerequisite(DependencyPlan rootPlan) {
        if (rootPlan == null || rootPlan.prerequisites() == null || rootPlan.prerequisites().isEmpty()) {
            return null;
        }

        DependencyPlan current = rootPlan.prerequisites().getFirst();
        while (current.prerequisites() != null && !current.prerequisites().isEmpty()) {
            current = current.prerequisites().getFirst();
        }
        return current;
    }

    private int getRequiredOutputCountForCurrentTarget() {
        if (isCurrentTargetExactCount()) {
            return Math.max(1, getCurrentTargetCraftCount() - itemsCraftedForCurrent);
        }
        return 1;
    }

    private Map<String, Integer> snapshotInventoryCounts(MinecraftClient client) {
        Map<String, Integer> counts = new HashMap<>();
        if (client == null || client.player == null) {
            return counts;
        }

        for (int i = 0; i < 36 && i < client.player.getInventory().size(); i++) {
            ItemStack stack = client.player.getInventory().getStack(i);
            if (stack.isEmpty()) {
                continue;
            }

            String itemId = Registries.ITEM.getId(stack.getItem()).toString();
            counts.merge(itemId, stack.getCount(), Integer::sum);
        }
        return counts;
    }

    private boolean selectCraftableTargetCandidate(MinecraftClient client, int startIndex) {
        String expectedOutputId = getCurrentTargetItemId();
        for (int i = Math.max(0, startIndex); i < currentCandidates.size(); i++) {
            CraftingUtils.CraftingRecipeCandidate candidate = currentCandidates.get(i);
            if (expectedOutputId != null && !expectedOutputId.equals(candidate.outputId())) {
                continue;
            }
            if (!CraftingUtils.canCraft(client.player, candidate)) {
                continue;
            }

            currentCandidateIndex = i;
            currentCandidate = candidate;
            craftPurpose = CraftPurpose.TARGET;
            outputWaitTicks = 0;
            tableOpenAttempts = 0;
            stateTicks = 0;

            if (candidate.requiresCraftingTable()) {
                internalState = State.SEARCHING_TABLE;
                setStatus(NodeStatus.RUNNING, "Preparing crafting station for " + candidate.displayName());
            } else {
                internalState = State.CLICKING_RECIPE;
                setStatus(NodeStatus.RUNNING, "Preparing inventory crafting for " + candidate.displayName());
            }
            return true;
        }
        return false;
    }

    private TablePreparationResult beginCraftingTablePreparation(MinecraftClient client) {
        List<CraftingUtils.CraftingRecipeCandidate> candidates = CraftingUtils.getRecipesForItem(client, CRAFTING_TABLE_ID);
        if (candidates.isEmpty()) {
            return TablePreparationResult.NO_RECIPE;
        }
        return tryBeginCraftingTablePrerequisiteCraft(client)
            ? TablePreparationResult.STARTED
            : TablePreparationResult.MISSING_INGREDIENTS;
    }

    private void handleTargetUnavailable(MinecraftClient client, String detail) {
        if (stopOnMissing) {
            stopWithStatus(client, NodeStatus.FAILURE, detail, detail);
        } else {
            advanceToNextTarget(client, detail + " - skipping");
        }
    }

    private void handleTableRequirementUnavailable(MinecraftClient client, String detail) {
        if (stopOnMissing) {
            stopWithStatus(client, NodeStatus.FAILURE, detail, detail);
        } else {
            advanceToNextTarget(client, detail + " - skipping");
        }
    }

    private void handleActiveCraftUnavailable(MinecraftClient client, String detail) {
        if (craftPurpose == CraftPurpose.PREREQUISITE_TABLE) {
            tablePrerequisiteCandidate = null;
            craftPurpose = CraftPurpose.TARGET;
            if (stopOnMissing) {
                stopWithStatus(client, NodeStatus.FAILURE, detail, detail);
            } else {
                advanceToNextTarget(client, detail + " - skipping");
            }
            return;
        }

        if (selectCraftableTargetCandidate(client, currentCandidateIndex + 1)) {
            return;
        }

        if (tryBeginPrerequisiteCraft(client)) {
            return;
        }

        if (stopOnMissing) {
            stopWithStatus(client, NodeStatus.FAILURE, detail, detail);
        } else {
            advanceToNextTarget(client, detail + " - skipping");
        }
    }

    private boolean handleExhaustedTarget(MinecraftClient client, String statusDetail) {
        if (craftPurpose != CraftPurpose.TARGET || !isCurrentTargetUntilMaterialsExhausted()) {
            return false;
        }

        if (selectCraftableTargetCandidate(client, currentCandidateIndex + 1)) {
            return true;
        }

        advanceToNextTarget(client, statusDetail);
        return true;
    }

    private void advanceToNextTarget(MinecraftClient client, String statusDetail) {
        closeCraftingScreenIfOpen(client);
        currentItemIndex++;
        itemsCraftedForCurrent = 0;
        currentCandidates = List.of();
        currentCandidate = null;
        currentCandidateIndex = -1;
        craftPurpose = CraftPurpose.TARGET;
        tablePrerequisiteCandidate = null;
        prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        internalState = State.PREPARING;
        stateTicks = 0;
        outputWaitTicks = 0;
        setStatus(NodeStatus.RUNNING, statusDetail);
    }

    private AbstractCraftingScreenHandler getActiveCraftingHandler(MinecraftClient client) {
        if (client.player == null) {
            return null;
        }
        return client.player.currentScreenHandler instanceof AbstractCraftingScreenHandler handler ? handler : null;
    }

    private CraftingUtils.CraftingRecipeCandidate getActiveCandidate() {
        return craftPurpose == CraftPurpose.PREREQUISITE_TABLE ? tablePrerequisiteCandidate : currentCandidate;
    }

    private String getActiveOutputItemId() {
        return craftPurpose == CraftPurpose.PREREQUISITE_TABLE ? CRAFTING_TABLE_ID : getCurrentTargetItemId();
    }

    private CraftTarget getCurrentTarget() {
        if (currentItemIndex < 0 || currentItemIndex >= targets.size()) {
            return null;
        }
        return targets.get(currentItemIndex);
    }

    private CraftGoalMode getCurrentTargetMode() {
        CraftTarget target = getCurrentTarget();
        return target != null && target.getMode() != null ? target.getMode() : CraftGoalMode.EXACT_COUNT;
    }

    private boolean isCurrentTargetExactCount() {
        return getCurrentTargetMode() == CraftGoalMode.EXACT_COUNT;
    }

    private boolean isCurrentTargetUntilMaterialsExhausted() {
        return getCurrentTargetMode() == CraftGoalMode.UNTIL_MATERIALS_EXHAUSTED;
    }

    private String getCurrentTargetItemId() {
        CraftTarget target = getCurrentTarget();
        return target != null ? target.getItemId() : null;
    }

    private int getCurrentTargetCraftCount() {
        CraftTarget target = getCurrentTarget();
        return target != null ? normalizeCraftCount(target.getCraftCount()) : 0;
    }

    private int findCraftingTableInventorySlot(MinecraftClient client) {
        for (int i = 0; i < 36; i++) {
            if (client.player.getInventory().getStack(i).isOf(Items.CRAFTING_TABLE)) {
                return i;
            }
        }
        return -1;
    }

    private int findCraftingTableHotbarSlot(MinecraftClient client) {
        for (int i = 0; i < 9; i++) {
            if (client.player.getInventory().getStack(i).isOf(Items.CRAFTING_TABLE)) {
                return i;
            }
        }
        return -1;
    }

    private int findPlayerInventorySlotId(PlayerScreenHandler handler, int inventoryIndex) {
        var playerInventory = MinecraftClient.getInstance().player != null
            ? MinecraftClient.getInstance().player.getInventory()
            : null;
        if (playerInventory == null) {
            return -1;
        }
        for (Slot slot : handler.slots) {
            if (slot.inventory == playerInventory && slot.getIndex() == inventoryIndex) {
                return slot.id;
            }
        }
        return -1;
    }

    private BlockPos findNearbyCraftingTable(MinecraftClient client) {
        BlockPos playerPos = client.player.getBlockPos();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (BlockPos pos : BlockPos.iterate(
            playerPos.add(-TABLE_SEARCH_RADIUS, -6, -TABLE_SEARCH_RADIUS),
            playerPos.add(TABLE_SEARCH_RADIUS, 6, TABLE_SEARCH_RADIUS)
        )) {
            if (!client.world.getBlockState(pos).isOf(Blocks.CRAFTING_TABLE)) {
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

    private BlockPos findPlacementPos(MinecraftClient client) {
        PlacementTarget placementTarget = getPlacementTarget(client);
        return placementTarget != null ? placementTarget.placePos() : null;
    }

    private PlacementTarget getPlacementTarget(MinecraftClient client) {
        if (client == null || client.player == null || client.world == null) {
            return null;
        }

        if (plannedPlacementPos != null
            && plannedPlacementStandPos != null
            && isValidPlacementPos(client, plannedPlacementPos)
            && canStandAt(client, plannedPlacementStandPos)) {
            return new PlacementTarget(plannedPlacementPos, plannedPlacementStandPos);
        }

        BlockPos playerPos = client.player.getBlockPos();
        PlacementTarget best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int y = -2; y <= 2; y++) {
            for (int dx = -PLACEMENT_SEARCH_RADIUS; dx <= PLACEMENT_SEARCH_RADIUS; dx++) {
                for (int dz = -PLACEMENT_SEARCH_RADIUS; dz <= PLACEMENT_SEARCH_RADIUS; dz++) {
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
        if (client == null || placePos == null) {
            return null;
        }

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int y = -1; y <= 1; y++) {
            for (Direction dir : Direction.Type.HORIZONTAL) {
                BlockPos standPos = placePos.offset(dir).up(y);
                if (!canStandAt(client, standPos)) {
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
        if (client == null || client.world == null || pos == null) {
            return false;
        }
        return client.world.getBlockState(pos).isReplaceable()
            && client.world.getFluidState(pos).isEmpty()
            && client.world.getBlockState(pos.up()).isReplaceable()
            && client.world.getFluidState(pos.up()).isEmpty()
            && client.world.getBlockState(pos.down()).isSolidBlock(client.world, pos.down());
    }

    private void selectHotbarSlot(MinecraftClient client, int hotbarSlot) {
        if (!net.minecraft.entity.player.PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
            return;
        }
        client.player.getInventory().setSelectedSlot(hotbarSlot);
        if (client.getNetworkHandler() != null) {
            client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(hotbarSlot));
        }
    }

    private int chooseStagingHotbarSlot(MinecraftClient client, Item desiredItem) {
        int selectedSlot = getSelectedHotbarSlot(client);
        int fallbackSlot = -1;

        for (int slot = 0; slot < 9; slot++) {
            if (slot == selectedSlot) {
                continue;
            }

            ItemStack stack = client.player.getInventory().getStack(slot);
            if (stack.isEmpty()) {
                return slot;
            }
            if (desiredItem != null && stack.isOf(desiredItem)) {
                return slot;
            }
            if (fallbackSlot == -1) {
                fallbackSlot = slot;
            }
        }

        if (net.minecraft.entity.player.PlayerInventory.isValidHotbarIndex(selectedSlot)) {
            return selectedSlot;
        }
        return fallbackSlot != -1 ? fallbackSlot : 0;
    }

    private int getSelectedHotbarSlot(MinecraftClient client) {
        if (client == null || client.player == null) {
            return 0;
        }
        return Math.max(0, client.player.getInventory().getSelectedSlot());
    }

    private void refreshHeldHotbarSlot(MinecraftClient client, int hotbarSlot) {
        if (client == null
            || client.player == null
            || !net.minecraft.entity.player.PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
            return;
        }

        int currentSlot = getSelectedHotbarSlot(client);
        if (currentSlot == hotbarSlot) {
            int temporarySlot = hotbarSlot == 8 ? 7 : hotbarSlot + 1;
            if (!net.minecraft.entity.player.PlayerInventory.isValidHotbarIndex(temporarySlot)) {
                temporarySlot = hotbarSlot == 0 ? 1 : 0;
            }
            if (net.minecraft.entity.player.PlayerInventory.isValidHotbarIndex(temporarySlot)) {
                selectHotbarSlot(client, temporarySlot);
            }
        }

        selectHotbarSlot(client, hotbarSlot);
    }

    private boolean prepareHeldCraftingTable(MinecraftClient client, int hotbarSlot) {
        if (!net.minecraft.entity.player.PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
            return false;
        }
        if (client.currentScreen != null) {
            closeCraftingScreenIfOpen(client);
            setStatus(NodeStatus.RUNNING, "Closing inventory before placing Crafting Table...");
            return false;
        }
        if (client.player.getInventory().getSelectedSlot() != hotbarSlot
            || !client.player.getMainHandStack().isOf(Items.CRAFTING_TABLE)) {
            refreshHeldHotbarSlot(client, hotbarSlot);
            setStatus(NodeStatus.RUNNING, "Equipping Crafting Table...");
            return false;
        }
        return true;
    }

    private void closeCraftingScreenIfOpen(MinecraftClient client) {
        if (client == null || client.player == null) {
            return;
        }

        if (client.currentScreen instanceof InventoryScreen) {
            client.player.closeHandledScreen();
            client.setScreen(null);
            return;
        }

        if (client.player.currentScreenHandler instanceof CraftingScreenHandler) {
            client.player.closeHandledScreen();
        }
        if (client.currentScreen != null) {
            client.setScreen(null);
        }
    }

    private boolean ensureInventoryCraftingScreen(MinecraftClient client) {
        if (client == null || client.player == null) {
            return false;
        }
        if (client.currentScreen instanceof InventoryScreen) {
            return true;
        }
        if (client.currentScreen != null) {
            client.player.closeHandledScreen();
            client.setScreen(null);
            setStatus(NodeStatus.RUNNING, "Closing screen before inventory crafting...");
            return false;
        }

        client.setScreen(new InventoryScreen(client.player));
        setStatus(NodeStatus.RUNNING, "Opening inventory crafting...");
        return false;
    }

    private boolean isExpectedOutput(ItemStack stack, String expectedItemId) {
        if (stack == null || stack.isEmpty() || expectedItemId == null || expectedItemId.isBlank()) {
            return false;
        }
        return expectedItemId.equals(Registries.ITEM.getId(stack.getItem()).toString());
    }

    private boolean fillManualCraftingGrid(
        MinecraftClient client,
        AbstractCraftingScreenHandler handler,
        CraftingUtils.CraftingRecipeCandidate candidate
    ) {
        if (client.player == null || client.interactionManager == null || candidate == null || candidate.manualRecipe() == null) {
            return false;
        }

        List<Slot> inputSlots = getCraftingInputSlots(handler);
        if (inputSlots.isEmpty()) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Unable to resolve crafting grid slots for " + candidate.displayName(),
                "Crafting grid unavailable"
            );
            return false;
        }

        int gridWidth = inputSlots.size() == 4 ? 2 : 3;
        int gridHeight = inputSlots.size() == 4 ? 2 : 3;
        if (candidate.manualRecipe().width() > gridWidth || candidate.manualRecipe().height() > gridHeight) {
            handleActiveCraftUnavailable(client, "Recipe does not fit the available crafting grid for " + candidate.displayName());
            return false;
        }

        if (!handler.getCursorStack().isEmpty() && !stowCursorStackInPlayerInventory(client, handler)) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Unable to stow carried stack before manual crafting",
                "Inventory full before crafting"
            );
            return false;
        }

        if (!clearCraftingInputSlots(client, handler, inputSlots)) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Unable to clear crafting grid for " + candidate.displayName(),
                "Inventory full while clearing crafting grid"
            );
            return false;
        }

        List<String> ingredientSelection = CraftingUtils.resolveManualIngredientSelection(candidate, snapshotInventoryCounts(client));
        if (ingredientSelection.isEmpty()) {
            handleActiveCraftUnavailable(client, "Missing materials for " + candidate.displayName());
            return false;
        }

        List<String> targetGridItems = buildManualGridAssignment(candidate.manualRecipe(), inputSlots.size(), ingredientSelection);
        if (targetGridItems.isEmpty()) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Unable to map manual recipe layout for " + candidate.displayName(),
                "Recipe layout error"
            );
            return false;
        }

        for (int i = 0; i < inputSlots.size(); i++) {
            String itemId = targetGridItems.get(i);
            if (itemId == null || itemId.isBlank()) {
                continue;
            }

            if (!placeSingleIngredientIntoSlot(client, handler, inputSlots.get(i), itemId)) {
                if (stateTicks <= CRAFT_SYNC_GRACE_TICKS) {
                    setStatus(NodeStatus.RUNNING, "Waiting for inventory sync before manual crafting...");
                } else {
                    handleActiveCraftUnavailable(client, "Unable to place materials for " + candidate.displayName());
                }
                return false;
            }
        }

        if (!handler.getCursorStack().isEmpty() && !stowCursorStackInPlayerInventory(client, handler)) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Unable to stow remaining cursor stack after manual crafting",
                "Inventory full after crafting"
            );
            return false;
        }

        return true;
    }

    private List<Slot> getCraftingInputSlots(AbstractCraftingScreenHandler handler) {
        if (handler == null) {
            return List.of();
        }

        int inputSlotCount;
        if (handler instanceof PlayerScreenHandler) {
            inputSlotCount = 4;
        } else if (handler instanceof CraftingScreenHandler) {
            inputSlotCount = 9;
        } else {
            return List.of();
        }

        if (handler.slots.size() <= inputSlotCount) {
            return List.of();
        }

        List<Slot> inputSlots = new ArrayList<>(inputSlotCount);
        for (int slotId = 1; slotId <= inputSlotCount; slotId++) {
            inputSlots.add(handler.slots.get(slotId));
        }
        return List.copyOf(inputSlots);
    }

    private boolean clearCraftingInputSlots(
        MinecraftClient client,
        AbstractCraftingScreenHandler handler,
        List<Slot> inputSlots
    ) {
        if (client.player == null || client.interactionManager == null) {
            return false;
        }

        for (Slot inputSlot : inputSlots) {
            if (inputSlot == null || inputSlot.getStack().isEmpty()) {
                continue;
            }

            if (!handler.getCursorStack().isEmpty() && !stowCursorStackInPlayerInventory(client, handler)) {
                return false;
            }

            client.interactionManager.clickSlot(handler.syncId, inputSlot.id, 0, SlotActionType.PICKUP, client.player);
            if (!stowCursorStackInPlayerInventory(client, handler) || !inputSlot.getStack().isEmpty()) {
                return false;
            }
        }

        return true;
    }

    private List<String> buildManualGridAssignment(
        OfflineVanillaCraftingCatalog.ManualRecipe recipe,
        int inputSlotCount,
        List<String> ingredientSelection
    ) {
        if (recipe == null || ingredientSelection == null || ingredientSelection.isEmpty()) {
            return List.of();
        }

        List<String> assignment = new ArrayList<>(Collections.nCopies(inputSlotCount, null));
        if (!recipe.shaped()) {
            int ingredientIndex = 0;
            for (int slotIndex = 0; slotIndex < assignment.size() && ingredientIndex < ingredientSelection.size(); slotIndex++) {
                assignment.set(slotIndex, ingredientSelection.get(ingredientIndex++));
            }
            return Collections.unmodifiableList(assignment);
        }

        int gridWidth = inputSlotCount == 4 ? 2 : 3;
        for (int y = 0; y < recipe.height(); y++) {
            for (int x = 0; x < recipe.width(); x++) {
                int recipeIndex = y * recipe.width() + x;
                int slotIndex = y * gridWidth + x;
                if (recipeIndex >= ingredientSelection.size() || slotIndex >= assignment.size()) {
                    return List.of();
                }
                assignment.set(slotIndex, ingredientSelection.get(recipeIndex));
            }
        }
        return Collections.unmodifiableList(assignment);
    }

    private boolean placeSingleIngredientIntoSlot(
        MinecraftClient client,
        AbstractCraftingScreenHandler handler,
        Slot targetSlot,
        String itemId
    ) {
        if (client.player == null || client.interactionManager == null || targetSlot == null || itemId == null || itemId.isBlank()) {
            return false;
        }
        if (!targetSlot.getStack().isEmpty()) {
            return isExpectedOutput(targetSlot.getStack(), itemId);
        }
        if (!handler.getCursorStack().isEmpty() && !stowCursorStackInPlayerInventory(client, handler)) {
            return false;
        }

        Slot sourceSlot = findPlayerInventorySlotWithItem(client, handler, itemId);
        if (sourceSlot == null) {
            return false;
        }

        client.interactionManager.clickSlot(handler.syncId, sourceSlot.id, 0, SlotActionType.PICKUP, client.player);
        if (!isExpectedOutput(handler.getCursorStack(), itemId)) {
            if (!handler.getCursorStack().isEmpty()) {
                stowCursorStackInPlayerInventory(client, handler);
            }
            return false;
        }

        client.interactionManager.clickSlot(handler.syncId, targetSlot.id, 1, SlotActionType.PICKUP, client.player);
        if (!isExpectedOutput(targetSlot.getStack(), itemId)) {
            if (!handler.getCursorStack().isEmpty()) {
                client.interactionManager.clickSlot(handler.syncId, sourceSlot.id, 0, SlotActionType.PICKUP, client.player);
                if (!handler.getCursorStack().isEmpty()) {
                    stowCursorStackInPlayerInventory(client, handler);
                }
            }
            return false;
        }

        if (!handler.getCursorStack().isEmpty()) {
            client.interactionManager.clickSlot(handler.syncId, sourceSlot.id, 0, SlotActionType.PICKUP, client.player);
            if (!handler.getCursorStack().isEmpty()) {
                return stowCursorStackInPlayerInventory(client, handler);
            }
        }

        return true;
    }

    private Slot findPlayerInventorySlotWithItem(
        MinecraftClient client,
        AbstractCraftingScreenHandler handler,
        String itemId
    ) {
        if (client.player == null || handler == null || itemId == null || itemId.isBlank()) {
            return null;
        }

        Slot bestSlot = null;
        int bestCount = -1;
        for (Slot slot : handler.slots) {
            if (!isMainPlayerInventorySlot(client, slot) || slot.getStack().isEmpty()) {
                continue;
            }

            String slotItemId = Registries.ITEM.getId(slot.getStack().getItem()).toString();
            if (!itemId.equals(slotItemId)) {
                continue;
            }

            if (slot.getStack().getCount() > bestCount) {
                bestCount = slot.getStack().getCount();
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    private boolean isMainPlayerInventorySlot(MinecraftClient client, Slot slot) {
        return isPlayerInventorySlot(client, slot) && slot.getIndex() >= 0 && slot.getIndex() < 36;
    }

    private boolean isKnownItemId(String itemId) {
        try {
            return Registries.ITEM.get(Identifier.of(itemId)) != Items.AIR;
        } catch (Exception exception) {
            return false;
        }
    }

    private String describeItem(String itemId) {
        if (itemId == null) {
            return "Unknown item";
        }
        try {
            Item item = Registries.ITEM.get(Identifier.of(itemId));
            if (item != Items.AIR) {
                return item.getName().getString();
            }
        } catch (Exception ignored) {
        }
        return itemId;
    }

    private void stopWithStatus(MinecraftClient client, NodeStatus status, String logMsg, String actionbarMsg) {
        closeCraftingScreenIfOpen(client);
        setStatus(status, logMsg);
        if (client.player != null && actionbarMsg != null) {
            client.player.sendMessage(Text.literal(actionbarMsg), true);
        }
        internalState = status == NodeStatus.SUCCESS ? State.SUCCESS : State.FAILURE;
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
    }

    @Override
    public void onStop(MinecraftClient client) {
        closeCraftingScreenIfOpen(client);
        if (prerequisiteCrafter != null) {
            prerequisiteCrafter.onStop(client);
            prerequisiteCrafter = null;
        }
        prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
        dev.nhann.botmanager.BotManagerMod.getInputLockManager().release(this);
        internalState = State.IDLE;
    }

    @Override
    public void reset() {
        internalState = State.IDLE;
        craftPurpose = CraftPurpose.TARGET;
        currentItemIndex = 0;
        itemsCraftedForCurrent = 0;
        currentCandidates = List.of();
        currentCandidate = null;
        currentCandidateIndex = -1;
        tablePrerequisiteCandidate = null;
        prerequisiteCrafter = null;
        prerequisiteSummary = "";
        prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
        tablePos = null;
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        stateTicks = 0;
        outputWaitTicks = 0;
        tableOpenAttempts = 0;
        placedTableByUs = false;
        placedTablePos = null;
        dependencyDepth = Math.max(0, dependencyDepth);
        setStatus(NodeStatus.IDLE, "Idle");
    }

    private int takeSingleCraftResult(
        MinecraftClient client,
        AbstractCraftingScreenHandler handler,
        ItemStack expectedOutput,
        String expectedItemId
    ) {
        if (client.player == null || client.interactionManager == null || expectedOutput.isEmpty()) {
            return -1;
        }

        if (!hasRoomForCraftResult(client, handler, expectedOutput)) {
            return -1;
        }

        if (!handler.getCursorStack().isEmpty() && !stowCursorStackInPlayerInventory(client, handler)) {
            return -1;
        }

        int inventoryCountBefore = countInventoryItem(client, expectedItemId);
        client.interactionManager.clickSlot(handler.syncId, handler.getOutputSlot().id, 0, SlotActionType.PICKUP, client.player);

        ItemStack cursorStack = handler.getCursorStack();
        if (!isExpectedOutput(cursorStack, expectedItemId)) {
            return -1;
        }

        if (!stowCursorStackInPlayerInventory(client, handler)) {
            return -1;
        }

        return countInventoryItem(client, expectedItemId) - inventoryCountBefore;
    }

    private boolean hasRoomForCraftResult(MinecraftClient client, AbstractCraftingScreenHandler handler, ItemStack stack) {
        if (client.player == null || stack.isEmpty()) {
            return false;
        }

        int remaining = stack.getCount();
        for (Slot slot : handler.slots) {
            if (!isPlayerInventorySlot(client, slot) || !slot.canInsert(stack)) {
                continue;
            }

            ItemStack slotStack = slot.getStack();
            if (slotStack.isEmpty()) {
                remaining -= Math.min(stack.getMaxCount(), slot.getMaxItemCount(stack));
            } else if (ItemStack.areItemsAndComponentsEqual(slotStack, stack)) {
                int slotLimit = Math.min(slot.getMaxItemCount(stack), slotStack.getMaxCount());
                remaining -= Math.max(0, slotLimit - slotStack.getCount());
            }

            if (remaining <= 0) {
                return true;
            }
        }

        return false;
    }

    private boolean stowCursorStackInPlayerInventory(MinecraftClient client, AbstractCraftingScreenHandler handler) {
        if (client.player == null || client.interactionManager == null) {
            return false;
        }

        int guard = 0;
        while (!handler.getCursorStack().isEmpty() && guard++ < handler.slots.size() * 2) {
            int slotId = findOutputDestinationSlot(client, handler, handler.getCursorStack());
            if (slotId == -1) {
                return false;
            }

            int before = handler.getCursorStack().getCount();
            client.interactionManager.clickSlot(handler.syncId, slotId, 0, SlotActionType.PICKUP, client.player);
            if (!handler.getCursorStack().isEmpty() && handler.getCursorStack().getCount() >= before) {
                return false;
            }
        }

        return handler.getCursorStack().isEmpty();
    }

    private int findOutputDestinationSlot(MinecraftClient client, AbstractCraftingScreenHandler handler, ItemStack cursorStack) {
        for (Slot slot : handler.slots) {
            if (!isPlayerInventorySlot(client, slot) || !slot.canInsert(cursorStack)) {
                continue;
            }

            ItemStack slotStack = slot.getStack();
            if (!slotStack.isEmpty()
                && ItemStack.areItemsAndComponentsEqual(slotStack, cursorStack)
                && slotStack.getCount() < Math.min(slot.getMaxItemCount(cursorStack), slotStack.getMaxCount())) {
                return slot.id;
            }
        }

        for (Slot slot : handler.slots) {
            if (!isPlayerInventorySlot(client, slot) || !slot.canInsert(cursorStack)) {
                continue;
            }
            if (slot.getStack().isEmpty()) {
                return slot.id;
            }
        }

        return -1;
    }

    private boolean isPlayerInventorySlot(MinecraftClient client, Slot slot) {
        return client.player != null && slot.inventory == client.player.getInventory();
    }

    @Override
    public List<NodeSetting> getSettings() {
        return List.of(); // Custom UI used instead
    }

    @Override
    public void setSetting(String key, Object value) {
        // Handled by custom serialization and screen
    }

    @Override
    public Map<String, Object> serialize() {
        Map<String, Object> data = new HashMap<>(super.serialize());
        List<Map<String, Object>> serializedTargets = new ArrayList<>();
        List<String> legacyTargetItems = new ArrayList<>();
        for (CraftTarget target : targets) {
            if (target == null || target.getItemId() == null || target.getItemId().isBlank()) {
                continue;
            }
            serializedTargets.add(Map.of(
                "itemId", target.getItemId(),
                "count", normalizeSerializedCraftCount(target),
                "mode", serializeGoalMode(target)
            ));
            legacyTargetItems.add(target.getItemId());
        }
        data.put("targets", serializedTargets);
        data.put("targetItems", legacyTargetItems);
        data.put("maxCraftsEach", maxCraftsEach);
        data.put("stopOnMissing", stopOnMissing);
        data.put("recycleTable", recycleTable);
        return data;
    }

    @Override
    public void deserialize(Map<String, Object> data) {
        super.deserialize(data);
        int legacyDefaultCraftCount = Math.max(0, readInt(data, "maxCraftsEach", 1));
        this.targets = readTargets(data.get("targets"), data.get("targetItems"), legacyDefaultCraftCount);
        this.maxCraftsEach = Math.max(1, legacyDefaultCraftCount == 0 ? 1 : legacyDefaultCraftCount);
        this.stopOnMissing = readBoolean(data, "stopOnMissing", true);
        this.recycleTable = readBoolean(data, "recycleTable", false);
    }

    private int countInventoryItem(MinecraftClient client, String itemId) {
        if (client.player == null || itemId == null || itemId.isBlank()) {
            return 0;
        }

        int count = 0;
        for (int i = 0; i < client.player.getInventory().size(); i++) {
            ItemStack stack = client.player.getInventory().getStack(i);
            if (!stack.isEmpty() && itemId.equals(Registries.ITEM.getId(stack.getItem()).toString())) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private List<CraftTarget> readTargets(Object rawTargets, Object rawLegacyItems, int legacyDefaultCraftCount) {
        List<CraftTarget> parsedTargets = parseTargetList(rawTargets, legacyDefaultCraftCount);
        if (!parsedTargets.isEmpty()) {
            return parsedTargets;
        }
        return parseTargetList(rawLegacyItems, legacyDefaultCraftCount);
    }

    private List<CraftTarget> parseTargetList(Object rawValue, int fallbackCount) {
        if (!(rawValue instanceof List<?> rawList)) {
            return new ArrayList<>();
        }

        List<CraftTarget> parsedTargets = new ArrayList<>();
        for (Object entry : rawList) {
            CraftTarget target = parseTarget(entry, fallbackCount);
            if (target != null) {
                parsedTargets.add(target);
            }
        }
        return parsedTargets;
    }

    private CraftTarget parseTarget(Object rawValue, int fallbackCount) {
        if (rawValue instanceof String itemId) {
            String trimmed = itemId.trim();
            if (!trimmed.isBlank()) {
                CraftGoalMode mode = inferLegacyCraftGoalMode(fallbackCount);
                return new CraftTarget(trimmed, defaultCraftCountForMode(mode, fallbackCount), mode);
            }
            return null;
        }

        if (rawValue instanceof Map<?, ?> rawMap) {
            Object itemIdValue = rawMap.get("itemId");
            if (!(itemIdValue instanceof String itemId)) {
                itemIdValue = rawMap.get("id");
            }
            if (itemIdValue instanceof String itemId) {
                String trimmed = itemId.trim();
                if (trimmed.isBlank()) {
                    return null;
                }
                Map<String, Object> converted = rawMapAsStringObject(rawMap);
                int rawCount = readInt(converted, "count",
                    readInt(converted, "craftCount",
                        readInt(converted, "quantity", fallbackCount)));
                CraftGoalMode mode = converted.containsKey("mode")
                    ? CraftGoalMode.fromString(readString(converted, "mode", CraftGoalMode.EXACT_COUNT.name()))
                    : inferLegacyCraftGoalMode(rawCount);
                return new CraftTarget(trimmed, defaultCraftCountForMode(mode, rawCount), mode);
            }
        }

        return null;
    }

    private Map<String, Object> rawMapAsStringObject(Map<?, ?> rawMap) {
        Map<String, Object> converted = new HashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (entry.getKey() instanceof String key) {
                converted.put(key, entry.getValue());
            }
        }
        return converted;
    }

    private int normalizeCraftCount(int craftCount) {
        return Math.max(0, Math.min(999, craftCount));
    }

    private int normalizeSerializedCraftCount(CraftTarget target) {
        if (target == null) {
            return 1;
        }
        if ((target.getMode() != null ? target.getMode() : CraftGoalMode.EXACT_COUNT) == CraftGoalMode.UNTIL_MATERIALS_EXHAUSTED) {
            return 1;
        }
        return Math.max(1, normalizeCraftCount(target.getCraftCount()));
    }

    private String serializeGoalMode(CraftTarget target) {
        CraftGoalMode mode = target != null && target.getMode() != null ? target.getMode() : CraftGoalMode.EXACT_COUNT;
        return mode.name();
    }

    private CraftGoalMode inferLegacyCraftGoalMode(int rawCount) {
        return rawCount == 0 ? CraftGoalMode.UNTIL_MATERIALS_EXHAUSTED : CraftGoalMode.EXACT_COUNT;
    }

    private int defaultCraftCountForMode(CraftGoalMode mode, int rawCount) {
        if (mode == CraftGoalMode.UNTIL_MATERIALS_EXHAUSTED) {
            return 1;
        }
        return Math.max(1, normalizeCraftCount(rawCount));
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
}
