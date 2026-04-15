package dev.nhann.botmanager.nodes;

import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.orchestrator.InputLockManager;
import dev.nhann.botmanager.runtime.station.StationUsePolicy;
import dev.nhann.botmanager.runtime.station.StationWorkflow;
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
    private final StationWorkflow tableWorkflow = new StationWorkflow(BotManagerMod.getNavigationController());

    private BlockPos tablePos = null;
    private int stateTicks = 0;
    private int outputWaitTicks = 0;
    private boolean placedTableByUs = false;
    private BlockPos placedTablePos = null;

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

        if (internalState == State.CRAFTING_PREREQUISITE) {
            tickCraftingPrerequisite(client);
            return;
        }

        InputLockManager lockManager = dev.nhann.botmanager.BotManagerMod.getInputLockManager();
        if (!lockManager.tryAcquire(this, InputLockManager.Priority.NORMAL)) {
            setStatus(NodeStatus.RUNNING, "Paused: Awaiting Input Lock...");
            return;
        }
        lockManager.refresh(this);

        switch (internalState) {
            case PREPARING -> tickPreparing(client);
            case SEARCHING_TABLE, TRAVELING, TRAVELING_TO_PLACEMENT, PLACING_TABLE, OPENING_TABLE -> tickSearchingTable(client);
            case CLICKING_RECIPE -> tickClickingRecipe(client);
            case WAITING_OUTPUT -> tickWaitingOutput(client);
            case TAKING_RESULT -> tickTakingResult(client);
            case CLEANUP -> tickCleanup(client);
            case IDLE, SUCCESS, FAILURE, CRAFTING_PREREQUISITE -> {
            }
        }
    }

    private void tickPreparing(MinecraftClient client) {
        if (currentItemIndex >= targets.size()) {
            if (recycleTable) {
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

        StationWorkflow.EnsureResult result = tableWorkflow.tickEnsureReady(client, craftingTableContext());
        syncTableWorkflowState();

        if (result.progress() == StationWorkflow.EnsureProgress.READY) {
            internalState = State.CLICKING_RECIPE;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Crafting station ready");
            return;
        }

        if (result.progress() == StationWorkflow.EnsureProgress.NEED_STATION_ITEM) {
            switch (beginCraftingTablePreparation(client)) {
                case STARTED -> stateTicks = 0;
                case NO_RECIPE -> handleTableRequirementUnavailable(
                    client,
                    "Crafting table required but no known recipe is available"
                );
                case MISSING_INGREDIENTS -> handleTableRequirementUnavailable(
                    client,
                    "Crafting table required but missing materials"
                );
            }
            return;
        }

        if (result.progress() == StationWorkflow.EnsureProgress.FAILED) {
            handleTableRequirementUnavailable(client, result.statusDetail());
            return;
        }

        setStatus(NodeStatus.RUNNING, result.statusDetail());
    }

    private void tickTraveling(MinecraftClient client) {
        tickSearchingTable(client);
    }

    private void tickPlacingTable(MinecraftClient client) {
        tickSearchingTable(client);
    }

    private void tickTravelingToPlacement(MinecraftClient client) {
        tickSearchingTable(client);
    }

    private void tickOpeningTable(MinecraftClient client) {
        tickSearchingTable(client);
    }

    private void tickClickingRecipe(MinecraftClient client) {
        CraftingUtils.CraftingRecipeCandidate candidate = getActiveCandidate();
        if (candidate == null) {
            internalState = craftPurpose == CraftPurpose.TARGET ? State.PREPARING : State.SEARCHING_TABLE;
            stateTicks = 0;
            return;
        }

        if (candidate.requiresCraftingTable()) {
            if (!ensureCraftingTableReadyForUse(client)) {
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

        if (candidate.requiresCraftingTable() && !ensureCraftingTableReadyForUse(client)) {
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
        if (candidate != null && candidate.requiresCraftingTable() && !ensureCraftingTableReadyForUse(client)) {
            return;
        }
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
        StationWorkflow.CleanupResult cleanupResult = tableWorkflow.tickCleanup(client, craftingTableContext());
        syncTableWorkflowState();
        if (cleanupResult.progress() == StationWorkflow.CleanupProgress.COMPLETE) {
            stopWithStatus(client, NodeStatus.SUCCESS, "All done", "Task finished");
            return;
        }
        if (cleanupResult.progress() == StationWorkflow.CleanupProgress.FAILED) {
            stopWithStatus(client, NodeStatus.FAILURE, cleanupResult.statusDetail(), cleanupResult.statusDetail());
            return;
        }
        setStatus(NodeStatus.RUNNING, cleanupResult.statusDetail());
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

        RecipePlanner.DependencyPlan plan = RecipePlanner.findCraftableDependencyPlan(
            client,
            getCurrentTargetItemId(),
            getRequiredOutputCountForCurrentTarget(),
            dependencyDepth,
            MAX_DEPENDENCY_DEPTH
        );
        if (plan == null || plan.itemId() == null || plan.itemId().isBlank()) {
            return false;
        }

        if (!beginPrerequisiteCrafter(client, plan.itemId(), Math.max(1, plan.craftCount()), true)) {
            return false;
        }
        prerequisiteSummary = "Crafting prerequisite " + (plan.displayName() == null || plan.displayName().isBlank()
            ? describeItem(plan.itemId())
            : plan.displayName());
        prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
        BotManagerMod.getInputLockManager().release(this);
        internalState = State.CRAFTING_PREREQUISITE;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, prerequisiteSummary + "...");
        return true;
    }

    private boolean tryBeginCraftingTablePrerequisiteCraft(MinecraftClient client) {
        if (client == null || client.player == null || prerequisiteCrafter != null || dependencyDepth >= MAX_DEPENDENCY_DEPTH) {
            return false;
        }

        if (!beginPrerequisiteCrafter(client, CRAFTING_TABLE_ID, 1, false)) {
            return false;
        }
        prerequisiteSummary = "Crafting prerequisite Crafting Table";
        prerequisiteReason = PrerequisiteReason.CRAFTING_TABLE;
        BotManagerMod.getInputLockManager().release(this);
        internalState = State.CRAFTING_PREREQUISITE;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, prerequisiteSummary + "...");
        return true;
    }

    private int getRequiredOutputCountForCurrentTarget() {
        if (isCurrentTargetExactCount()) {
            return Math.max(1, getCurrentTargetCraftCount() - itemsCraftedForCurrent);
        }
        return 1;
    }

    private boolean beginPrerequisiteCrafter(MinecraftClient client, String itemId, int craftCount, boolean recycleCraftingTable) {
        AutoCraftNode crafter = new AutoCraftNode();
        crafter.addTargetItem(itemId);
        crafter.setTargetCraftCount(0, Math.max(1, craftCount));
        crafter.setTargetMode(0, CraftGoalMode.EXACT_COUNT);
        crafter.setStopOnMissing(true);
        crafter.setRecycleTable(recycleCraftingTable);
        crafter.setMaxCraftsEach(Math.max(1, craftCount));
        crafter.setDependencyDepth(dependencyDepth + 1);
        crafter.onStart(client);
        if (crafter.getStatus() == NodeStatus.FAILURE) {
            crafter.onStop(client);
            return false;
        }
        prerequisiteCrafter = crafter;
        return true;
    }

    private boolean selectCraftableTargetCandidate(MinecraftClient client, int startIndex) {
        String expectedOutputId = getCurrentTargetItemId();
        CraftingUtils.CraftingRecipeCandidate candidate = RecipePlanner.findCraftableCandidate(
            client,
            expectedOutputId,
            currentCandidates,
            startIndex
        );
        if (candidate != null) {
            currentCandidateIndex = currentCandidates.indexOf(candidate);
            currentCandidate = candidate;
            craftPurpose = CraftPurpose.TARGET;
            outputWaitTicks = 0;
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
        tableWorkflow.reset();
        syncTableWorkflowState();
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

    private StationWorkflow.Context craftingTableContext() {
        return new StationWorkflow.Context() {
            @Override
            public Object owner() {
                return AutoCraftNode.this;
            }

            @Override
            public String stationLabel() {
                return "Crafting Table";
            }

            @Override
            public net.minecraft.block.Block stationBlock() {
                return Blocks.CRAFTING_TABLE;
            }

            @Override
            public int searchRadius() {
                return TABLE_SEARCH_RADIUS;
            }

            @Override
            public int placementSearchRadius() {
                return PLACEMENT_SEARCH_RADIUS;
            }

            @Override
            public StationUsePolicy usePolicy() {
                return recycleTable ? StationUsePolicy.OPPORTUNISTIC_RECLAIM : StationUsePolicy.OPPORTUNISTIC_LEAVE;
            }

            @Override
            public boolean matchesOpenHandler(MinecraftClient client) {
                return client != null && client.player != null && client.player.currentScreenHandler instanceof CraftingScreenHandler;
            }

            @Override
            public void closeOpenHandler(MinecraftClient client) {
                closeCraftingScreenIfOpen(client);
            }

            @Override
            public boolean isExistingStationUsable(MinecraftClient client, BlockPos pos) {
                return client != null
                    && client.world != null
                    && pos != null
                    && client.world.getBlockState(pos).isOf(Blocks.CRAFTING_TABLE);
            }

            @Override
            public boolean hasStationItemAvailable(MinecraftClient client) {
                return client != null && client.player != null && findCraftingTableInventorySlot(client) != -1;
            }

            @Override
            public boolean ensureStationItemReady(MinecraftClient client) {
                if (client == null || client.player == null || client.interactionManager == null) {
                    return false;
                }
                if (!(client.player.currentScreenHandler instanceof PlayerScreenHandler handler)) {
                    client.player.closeHandledScreen();
                    setStatus(NodeStatus.RUNNING, "Returning to inventory before placing Crafting Table...");
                    return false;
                }

                int hotbarSlot = findCraftingTableHotbarSlot(client);
                if (hotbarSlot == -1) {
                    int inventorySlot = findCraftingTableInventorySlot(client);
                    if (inventorySlot == -1) {
                        return false;
                    }

                    int slotId = findPlayerInventorySlotId(handler, inventorySlot);
                    if (slotId == -1) {
                        stopWithStatus(client, NodeStatus.FAILURE, "Unable to access Crafting Table slot", "Crafting Table slot unavailable");
                        return false;
                    }

                    int targetHotbar = chooseStagingHotbarSlot(client, Items.CRAFTING_TABLE);
                    client.interactionManager.clickSlot(handler.syncId, slotId, targetHotbar, SlotActionType.SWAP, client.player);
                    refreshHeldHotbarSlot(client, targetHotbar);
                    setStatus(NodeStatus.RUNNING, "Moving Crafting Table to hotbar...");
                    return false;
                }

                return prepareHeldCraftingTable(client, hotbarSlot);
            }
        };
    }

    private void syncTableWorkflowState() {
        tablePos = tableWorkflow.getStationPos();
        placedTableByUs = tableWorkflow.placedByUs();
        placedTablePos = placedTableByUs ? tablePos : null;
    }

    private boolean ensureCraftingTableReadyForUse(MinecraftClient client) {
        StationWorkflow.EnsureResult result = tableWorkflow.tickEnsureReady(client, craftingTableContext());
        syncTableWorkflowState();
        if (result.progress() == StationWorkflow.EnsureProgress.READY) {
            return true;
        }
        if (result.progress() == StationWorkflow.EnsureProgress.NEED_STATION_ITEM) {
            handleActiveCraftUnavailable(client, "Crafting table required but unavailable");
            return false;
        }
        if (result.progress() == StationWorkflow.EnsureProgress.FAILED) {
            handleActiveCraftUnavailable(client, result.statusDetail());
            return false;
        }
        internalState = State.SEARCHING_TABLE;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, result.statusDetail());
        return false;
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
        if (candidate.manualRecipe().shaped()) {
            if (candidate.manualRecipe().width() > gridWidth || candidate.manualRecipe().height() > gridHeight) {
                handleActiveCraftUnavailable(client, "Recipe does not fit the available crafting grid for " + candidate.displayName());
                return false;
            }
        } else if (countManualIngredients(candidate.manualRecipe()) > inputSlots.size()) {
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

        List<String> ingredientSelection = CraftingUtils.resolveManualIngredientSelection(
            candidate,
            RecipePlanner.snapshotInventoryCounts(client)
        );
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

    private int countManualIngredients(OfflineVanillaCraftingCatalog.ManualRecipe recipe) {
        if (recipe == null || recipe.ingredients() == null) {
            return 0;
        }

        int count = 0;
        for (OfflineVanillaCraftingCatalog.ManualIngredient ingredient : recipe.ingredients()) {
            if (ingredient != null && !ingredient.acceptedItemIds().isEmpty()) {
                count++;
            }
        }
        return count;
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
        tableWorkflow.onStop(client);
        syncTableWorkflowState();
        BlockInteractionHelper.resetBlockBreaking(client);
        setStatus(status, logMsg);
        if (client.player != null && actionbarMsg != null) {
            client.player.sendMessage(Text.literal(actionbarMsg), true);
        }
        internalState = status == NodeStatus.SUCCESS ? State.SUCCESS : State.FAILURE;
    }

    @Override
    public void onStop(MinecraftClient client) {
        closeCraftingScreenIfOpen(client);
        tableWorkflow.onStop(client);
        syncTableWorkflowState();
        BlockInteractionHelper.resetBlockBreaking(client);
        if (prerequisiteCrafter != null) {
            prerequisiteCrafter.onStop(client);
            prerequisiteCrafter = null;
        }
        prerequisiteReason = PrerequisiteReason.TARGET_MATERIALS;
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
        tableWorkflow.reset();
        stateTicks = 0;
        outputWaitTicks = 0;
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
