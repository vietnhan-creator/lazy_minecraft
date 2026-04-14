package dev.nhann.botmanager.nodes;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import dev.nhann.botmanager.orchestrator.InputLockManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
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
    private static final int TABLE_OPEN_RETRY_TICKS = 10;
    private static final int MAX_TABLE_OPEN_ATTEMPTS = 6;

    private enum State {
        IDLE,
        PREPARING,
        SEARCHING_TABLE,
        TRAVELING,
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

    private enum TablePreparationResult {
        STARTED,
        NO_RECIPE,
        MISSING_INGREDIENTS
    }

    public static final class CraftTarget {
        private String itemId;
        private int craftCount;

        public CraftTarget(String itemId, int craftCount) {
            this.itemId = itemId;
            this.craftCount = craftCount;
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

    private BlockPos tablePos = null;
    private int stateTicks = 0;
    private int outputWaitTicks = 0;
    private int tableOpenAttempts = 0;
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
        targets.add(new CraftTarget(trimmed, normalizeCraftCount(maxCraftsEach)));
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
            case SEARCHING_TABLE -> tickSearchingTable(client);
            case TRAVELING -> tickTraveling(client);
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
            handleTargetUnavailable(client, "No synced crafting recipe for " + describeItem(itemId));
            return;
        }

        if (!selectCraftableTargetCandidate(client, 0)) {
            handleTargetUnavailable(client, "Missing materials for " + describeItem(itemId));
        }
    }

    private void tickSearchingTable(MinecraftClient client) {
        if (currentCandidate == null || !currentCandidate.requiresCraftingTable()) {
            internalState = State.CLICKING_RECIPE;
            stateTicks = 0;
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
                "Crafting table required but no synced recipe is known"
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

        BlockPos placementPos = findPlacementPos(client);
        if (placementPos == null) {
            handleTableRequirementUnavailable(client, "No valid spot to place Crafting Table");
            return;
        }

        BlockHitResult hit = new BlockHitResult(Vec3d.ofCenter(placementPos.down()), Direction.UP, placementPos.down(), false);
        client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
        client.player.swingHand(Hand.MAIN_HAND);

        tablePos = placementPos;
        placedTablePos = placementPos.toImmutable();
        placedTableByUs = true;
        internalState = State.OPENING_TABLE;
        stateTicks = 0;
        tableOpenAttempts = 0;
        setStatus(NodeStatus.RUNNING, "Placed Crafting Table, opening...");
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
        } else if (!(client.player.currentScreenHandler instanceof PlayerScreenHandler)) {
            client.player.closeHandledScreen();
            setStatus(NodeStatus.RUNNING, "Returning to inventory crafting...");
            return;
        }

        if (!CraftingUtils.isRecipeReady(client, candidate)
            && !CraftingUtils.requestIntegratedRecipeUnlock(client, candidate)) {
            handleActiveCraftUnavailable(client, "Recipe is unavailable for " + candidate.displayName());
            return;
        }

        if (!CraftingUtils.canCraft(client.player, candidate)) {
            handleActiveCraftUnavailable(client, "Missing materials for " + candidate.displayName());
            return;
        }

        AbstractCraftingScreenHandler handler = getActiveCraftingHandler(client);
        if (handler == null) {
            return;
        }

        client.interactionManager.clickRecipe(handler.syncId, candidate.recipeId(), false);
        client.player.onRecipeDisplayed(candidate.recipeId());
        outputWaitTicks = 0;
        internalState = State.WAITING_OUTPUT;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, "Filling recipe for " + candidate.displayName() + "...");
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
            handleActiveCraftUnavailable(client, "Missing materials for " + candidate.displayName());
            return;
        }

        handleActiveCraftUnavailable(client, "Recipe did not populate output for " + candidate.displayName());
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
            tablePrerequisiteCandidate = null;
            craftPurpose = CraftPurpose.TARGET;
            internalState = State.SEARCHING_TABLE;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Crafting Table crafted successfully");
            return;
        }

        itemsCraftedForCurrent += movedItemCount;

        int targetCraftCount = getCurrentTargetCraftCount();
        if (targetCraftCount > 0 && itemsCraftedForCurrent >= targetCraftCount) {
            advanceToNextTarget(client, "Finished crafting " + describeItem(getCurrentTargetItemId()));
            return;
        }

        if (CraftingUtils.canCraft(client.player, currentCandidate)) {
            internalState = State.CLICKING_RECIPE;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Crafting " + currentCandidate.displayName() + "...");
            return;
        }

        if (selectCraftableTargetCandidate(client, currentCandidateIndex + 1)) {
            return;
        }

        if (stopOnMissing) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Missing materials to continue crafting " + describeItem(getCurrentTargetItemId()),
                "Missing materials"
            );
        } else {
            advanceToNextTarget(client, "Skipping " + describeItem(getCurrentTargetItemId()) + " due to missing materials");
        }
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
            client.interactionManager.updateBlockBreakingProgress(cleanupTablePos, Direction.UP);
            client.player.swingHand(Hand.MAIN_HAND);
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

    private boolean selectCraftableTargetCandidate(MinecraftClient client, int startIndex) {
        for (int i = Math.max(0, startIndex); i < currentCandidates.size(); i++) {
            CraftingUtils.CraftingRecipeCandidate candidate = currentCandidates.get(i);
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

        for (CraftingUtils.CraftingRecipeCandidate candidate : candidates) {
            if (candidate.requiresCraftingTable()) {
                continue;
            }
            if (!CraftingUtils.canCraft(client.player, candidate)) {
                continue;
            }

            tablePrerequisiteCandidate = candidate;
            craftPurpose = CraftPurpose.PREREQUISITE_TABLE;
            internalState = State.CLICKING_RECIPE;
            setStatus(NodeStatus.RUNNING, "Crafting prerequisite Crafting Table...");
            return TablePreparationResult.STARTED;
        }

        return TablePreparationResult.MISSING_INGREDIENTS;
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

        if (stopOnMissing) {
            stopWithStatus(client, NodeStatus.FAILURE, detail, detail);
        } else {
            advanceToNextTarget(client, detail + " - skipping");
        }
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
        BlockPos playerPos = client.player.getBlockPos();
        for (int y = -1; y <= 1; y++) {
            for (Direction dir : Direction.Type.HORIZONTAL) {
                BlockPos pos = playerPos.offset(dir).up(y);
                if (client.world.getBlockState(pos).isReplaceable()
                    && client.world.getFluidState(pos).isEmpty()
                    && client.world.getBlockState(pos.down()).isSolidBlock(client.world, pos.down())) {
                    return pos;
                }
            }
        }
        return null;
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
            client.player.closeHandledScreen();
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
        if (client.player != null && client.player.currentScreenHandler instanceof CraftingScreenHandler) {
            client.player.closeHandledScreen();
        }
    }

    private boolean isExpectedOutput(ItemStack stack, String expectedItemId) {
        if (stack == null || stack.isEmpty() || expectedItemId == null || expectedItemId.isBlank()) {
            return false;
        }
        return expectedItemId.equals(Registries.ITEM.getId(stack.getItem()).toString());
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
        tablePos = null;
        stateTicks = 0;
        outputWaitTicks = 0;
        tableOpenAttempts = 0;
        placedTableByUs = false;
        placedTablePos = null;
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
                "count", normalizeCraftCount(target.getCraftCount())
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
                return new CraftTarget(trimmed, normalizeCraftCount(fallbackCount));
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
                int count = normalizeCraftCount(readInt(converted, "count",
                    readInt(converted, "craftCount",
                        readInt(converted, "quantity", fallbackCount))));
                return new CraftTarget(trimmed, count);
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
