package dev.nhann.botmanager.nodes;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.orchestrator.InputLockManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.screen.AbstractFurnaceScreenHandler;
import net.minecraft.screen.BlastFurnaceScreenHandler;
import net.minecraft.screen.FurnaceScreenHandler;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.SmokerScreenHandler;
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
    type = "autosmelt",
    displayName = "Auto Smelt",
    icon = "S",
    category = "Automation"
)
public class AutoSmeltNode extends AbstractPipelineNode {
    private static final String FURNACE_ITEM_ID = "minecraft:furnace";
    private static final int STATION_SEARCH_RADIUS = 20;
    private static final int STATION_OPEN_RETRY_TICKS = 10;
    private static final int MAX_STATION_OPEN_ATTEMPTS = 6;
    private static final int PLACEMENT_SEARCH_RADIUS = 8;

    private enum State {
        IDLE,
        PREPARING_TARGET,
        SEARCHING_STATION,
        TRAVELING,
        TRAVELING_TO_PLACEMENT,
        PLACING_STATION,
        OPENING_STATION,
        CRAFTING_PREREQUISITE_FURNACE,
        LOADING_INPUT,
        LOADING_FUEL,
        WAITING_COOK,
        TAKING_OUTPUT,
        CLEANUP,
        SUCCESS,
        FAILURE
    }

    public enum SmeltGoalMode {
        EXACT_AMOUNT("Exact Amount"),
        ALL_MATCHING_INPUT("All Matching Input");

        private final String label;

        SmeltGoalMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public static SmeltGoalMode fromString(String rawValue) {
            if (rawValue == null || rawValue.isBlank()) {
                return EXACT_AMOUNT;
            }
            try {
                return SmeltGoalMode.valueOf(rawValue.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                return EXACT_AMOUNT;
            }
        }
    }

    public static final class SmeltTarget {
        private String itemId;
        private int amount;
        private SmeltGoalMode mode;

        public SmeltTarget(String itemId, int amount) {
            this(itemId, amount, SmeltGoalMode.EXACT_AMOUNT);
        }

        public SmeltTarget(String itemId, int amount, SmeltGoalMode mode) {
            this.itemId = itemId;
            this.amount = amount;
            this.mode = mode != null ? mode : SmeltGoalMode.EXACT_AMOUNT;
        }

        public String getItemId() {
            return itemId;
        }

        public void setItemId(String itemId) {
            this.itemId = itemId;
        }

        public int getAmount() {
            return amount;
        }

        public void setAmount(int amount) {
            this.amount = amount;
        }

        public SmeltGoalMode getMode() {
            return mode;
        }

        public void setMode(SmeltGoalMode mode) {
            this.mode = mode != null ? mode : SmeltGoalMode.EXACT_AMOUNT;
        }
    }

    private record PlacementTarget(BlockPos placePos, BlockPos standPos) {
    }

    private State internalState = State.IDLE;

    private List<SmeltTarget> targets = new ArrayList<>();
    private SmeltingUtils.StationMode stationMode = SmeltingUtils.StationMode.AUTO;
    private SmeltingUtils.FuelMode fuelMode = SmeltingUtils.FuelMode.AUTO;
    private List<String> preferredFuelItems = new ArrayList<>();
    private String exactFuelItemId = "";
    private boolean stopOnMissing = true;
    private boolean recycleWorkstation = false;

    private int currentTargetIndex = 0;
    private int processedInputCount = 0;
    private int collectedOutputCount = 0;
    private int stateTicks = 0;
    private int stationOpenAttempts = 0;
    private int idleTicks = 0;

    private List<SmeltingUtils.SmeltingRecipeCandidate> currentCandidates = List.of();
    private SmeltingUtils.SmeltingRecipeCandidate currentCandidate = null;
    private int currentCandidateIndex = -1;

    private BlockPos stationPos = null;
    private boolean placedStationByUs = false;
    private BlockPos placedStationPos = null;
    private SmeltingUtils.StationType placedStationType = null;
    private BlockPos plannedPlacementPos = null;
    private BlockPos plannedPlacementStandPos = null;

    private AutoCraftNode furnaceCrafter = null;

    public List<SmeltTarget> getTargets() {
        return targets;
    }

    public SmeltingUtils.StationMode getStationMode() {
        return stationMode;
    }

    public void setStationMode(SmeltingUtils.StationMode stationMode) {
        this.stationMode = stationMode != null ? stationMode : SmeltingUtils.StationMode.AUTO;
    }

    public SmeltingUtils.FuelMode getFuelMode() {
        return fuelMode;
    }

    public void setFuelMode(SmeltingUtils.FuelMode fuelMode) {
        this.fuelMode = fuelMode != null ? fuelMode : SmeltingUtils.FuelMode.AUTO;
    }

    public List<String> getPreferredFuelItems() {
        return preferredFuelItems;
    }

    public void addPreferredFuelItem(String itemId) {
        if (itemId == null) {
            return;
        }
        String trimmed = itemId.trim();
        if (!trimmed.isBlank()) {
            preferredFuelItems.add(trimmed);
        }
    }

    public void removePreferredFuelItem(int index) {
        if (index >= 0 && index < preferredFuelItems.size()) {
            preferredFuelItems.remove(index);
        }
    }

    public void clearPreferredFuelItems() {
        preferredFuelItems.clear();
    }

    public String getExactFuelItemId() {
        return exactFuelItemId;
    }

    public void setExactFuelItemId(String exactFuelItemId) {
        this.exactFuelItemId = exactFuelItemId != null ? exactFuelItemId.trim() : "";
    }

    public boolean isStopOnMissing() {
        return stopOnMissing;
    }

    public void setStopOnMissing(boolean stopOnMissing) {
        this.stopOnMissing = stopOnMissing;
    }

    public boolean isRecycleWorkstation() {
        return recycleWorkstation;
    }

    public void setRecycleWorkstation(boolean recycleWorkstation) {
        this.recycleWorkstation = recycleWorkstation;
    }

    public void addTargetItem(String itemId) {
        if (itemId == null) {
            return;
        }
        String trimmed = itemId.trim();
        if (trimmed.isBlank()) {
            return;
        }
        targets.add(new SmeltTarget(trimmed, 1, SmeltGoalMode.EXACT_AMOUNT));
    }

    public void removeTarget(int index) {
        if (index >= 0 && index < targets.size()) {
            targets.remove(index);
        }
    }

    public void clearTargets() {
        targets.clear();
    }

    public void setTargetAmount(int index, int amount) {
        if (index < 0 || index >= targets.size()) {
            return;
        }
        targets.get(index).setAmount(normalizeAmount(amount));
    }

    public SmeltGoalMode getTargetMode(int index) {
        if (index < 0 || index >= targets.size()) {
            return SmeltGoalMode.EXACT_AMOUNT;
        }
        SmeltGoalMode mode = targets.get(index).getMode();
        return mode != null ? mode : SmeltGoalMode.EXACT_AMOUNT;
    }

    public void setTargetMode(int index, SmeltGoalMode mode) {
        if (index < 0 || index >= targets.size()) {
            return;
        }
        targets.get(index).setMode(mode);
        if (getTargetMode(index) == SmeltGoalMode.EXACT_AMOUNT) {
            targets.get(index).setAmount(normalizeAmount(targets.get(index).getAmount()));
        }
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
            stopWithStatus(client, NodeStatus.FAILURE, "No items selected for smelting", "No smelt targets");
            return;
        }
        setTimeoutTicks(estimateTimeoutTicks(client));
        internalState = State.PREPARING_TARGET;
        setStatus(NodeStatus.RUNNING, "Preparing Auto Smelt...");
    }

    @Override
    public void onTick(MinecraftClient client) {
        if (internalState == State.IDLE || internalState == State.SUCCESS || internalState == State.FAILURE) {
            return;
        }

        if (client == null || client.player == null || client.world == null || client.interactionManager == null) {
            stopWithStatus(client, NodeStatus.FAILURE, "Client unavailable", "Client unavailable");
            return;
        }

        stateTicks++;

        if (internalState == State.CRAFTING_PREREQUISITE_FURNACE) {
            tickCraftingPrerequisiteFurnace(client);
            return;
        }

        InputLockManager lockManager = BotManagerMod.getInputLockManager();
        if (!lockManager.tryAcquire(this, InputLockManager.Priority.NORMAL)) {
            setStatus(NodeStatus.RUNNING, "Paused: Awaiting Input Lock...");
            return;
        }
        lockManager.refresh(this);

        switch (internalState) {
            case PREPARING_TARGET -> tickPreparingTarget(client);
            case SEARCHING_STATION -> tickSearchingStation(client);
            case TRAVELING -> tickTraveling(client);
            case TRAVELING_TO_PLACEMENT -> tickTravelingToPlacement(client);
            case PLACING_STATION -> tickPlacingStation(client);
            case OPENING_STATION -> tickOpeningStation(client);
            case LOADING_INPUT -> tickLoadingInput(client);
            case LOADING_FUEL -> tickLoadingFuel(client);
            case WAITING_COOK -> tickWaitingCook(client);
            case TAKING_OUTPUT -> tickTakingOutput(client);
            case CLEANUP -> tickCleanup(client);
            case IDLE, SUCCESS, FAILURE, CRAFTING_PREREQUISITE_FURNACE -> {
            }
        }
    }

    private void tickPreparingTarget(MinecraftClient client) {
        if (currentTargetIndex >= targets.size()) {
            if (recycleWorkstation && placedStationByUs) {
                internalState = State.CLEANUP;
                stateTicks = 0;
                setStatus(NodeStatus.RUNNING, "Cleaning up placed workstation...");
            } else {
                stopWithStatus(client, NodeStatus.SUCCESS, "All targets processed", "Smelting complete");
            }
            return;
        }

        String inputItemId = getCurrentTargetItemId();
        if (inputItemId == null) {
            advanceToNextTarget(client, "Skipping invalid smelt target");
            return;
        }

        if (!isKnownItemId(inputItemId)) {
            handleTargetUnavailable(client, "Unknown item id: " + inputItemId);
            return;
        }

        int availableInputCount = countInventoryItem(client, inputItemId);
        if (isCurrentTargetAllMatchingInput()) {
            if (availableInputCount <= 0) {
                advanceToNextTarget(client, "No matching input left for " + describeItem(inputItemId));
                return;
            }
        } else if (availableInputCount < getCurrentTargetAmount()) {
            handleTargetUnavailable(client, "Missing input items for " + describeItem(inputItemId));
            return;
        }

        currentCandidates = SmeltingUtils.getRecipesForInput(client, inputItemId, stationMode);
        if (currentCandidates.isEmpty()) {
            handleTargetUnavailable(client, "No smelting recipe for " + describeItem(inputItemId));
            return;
        }

        if (!selectTargetCandidate(client, 0)) {
            handleTargetUnavailable(client, missingFuelMessage(inputItemId));
        }
    }

    private void tickSearchingStation(MinecraftClient client) {
        if (currentCandidate == null) {
            internalState = State.PREPARING_TARGET;
            stateTicks = 0;
            return;
        }

        BlockPos foundPos = findNearbyCleanStation(client, currentCandidate.stationType());
        if (foundPos != null) {
            stationPos = foundPos;
            double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(stationPos));
            if (distSq < 16.0) {
                internalState = State.OPENING_STATION;
                stateTicks = 0;
                stationOpenAttempts = 0;
                setStatus(NodeStatus.RUNNING, "Opening " + currentCandidate.stationType().getLabel() + "...");
            } else {
                internalState = State.TRAVELING;
                stateTicks = 0;
                BaritoneAPI.getProvider().getPrimaryBaritone()
                    .getCustomGoalProcess()
                    .setGoalAndPath(new GoalNear(stationPos, 2));
                setStatus(NodeStatus.RUNNING, "Moving to " + currentCandidate.stationType().getLabel() + "...");
            }
            return;
        }

        if (findWorkstationInventorySlot(client, currentCandidate.stationType()) != -1) {
            internalState = State.PLACING_STATION;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Placing " + currentCandidate.stationType().getLabel() + "...");
            return;
        }

        if (currentCandidate.stationType() == SmeltingUtils.StationType.FURNACE && beginFurnacePrerequisiteCraft(client)) {
            return;
        }

        if (selectTargetCandidate(client, currentCandidateIndex + 1)) {
            return;
        }

        handleTargetUnavailable(client, noStationMessage(currentCandidate));
    }

    private void tickTraveling(MinecraftClient client) {
        if (stationPos == null || !matchesStationBlock(client, stationPos, currentCandidate != null ? currentCandidate.stationType() : null)) {
            internalState = State.SEARCHING_STATION;
            stateTicks = 0;
            return;
        }

        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(stationPos));
        if (distSq < 16.0) {
            BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
            internalState = State.OPENING_STATION;
            stateTicks = 0;
            stationOpenAttempts = 0;
            setStatus(NodeStatus.RUNNING, "Opening " + currentCandidate.stationType().getLabel() + "...");
        } else if (!BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().isPathing() && stateTicks % 20 == 0) {
            BaritoneAPI.getProvider().getPrimaryBaritone()
                .getCustomGoalProcess()
                .setGoalAndPath(new GoalNear(stationPos, 2));
        }
    }

    private void tickPlacingStation(MinecraftClient client) {
        if (!(client.player.currentScreenHandler instanceof PlayerScreenHandler handler)) {
            client.player.closeHandledScreen();
            setStatus(NodeStatus.RUNNING, "Returning to inventory before placing workstation...");
            return;
        }

        if (currentCandidate == null) {
            internalState = State.PREPARING_TARGET;
            stateTicks = 0;
            return;
        }

        int hotbarSlot = findWorkstationHotbarSlot(client, currentCandidate.stationType());
        if (hotbarSlot == -1) {
            int inventorySlot = findWorkstationInventorySlot(client, currentCandidate.stationType());
            if (inventorySlot == -1) {
                internalState = State.SEARCHING_STATION;
                stateTicks = 0;
                return;
            }

            int slotId = findPlayerInventorySlotId(handler, inventorySlot);
            if (slotId == -1) {
                stopWithStatus(client, NodeStatus.FAILURE, "Unable to access workstation slot", "Workstation slot unavailable");
                return;
            }

            int targetHotbar = chooseStagingHotbarSlot(client, currentCandidate.stationType().getItem());

            client.interactionManager.clickSlot(handler.syncId, slotId, targetHotbar, SlotActionType.SWAP, client.player);
            refreshHeldHotbarSlot(client, targetHotbar);
            setStatus(NodeStatus.RUNNING, "Moving " + currentCandidate.stationType().getLabel() + " to hotbar...");
            return;
        }

        if (!prepareHeldWorkstation(client, hotbarSlot, currentCandidate.stationType())) {
            return;
        }

        PlacementTarget placementTarget = getPlacementTarget(client);
        if (placementTarget == null) {
            handleTargetUnavailable(client, "No valid spot to place " + currentCandidate.stationType().getLabel());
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
            setStatus(NodeStatus.RUNNING, "Moving to a clear spot for " + currentCandidate.stationType().getLabel() + "...");
            return;
        }

        BlockPos placementPos = placementTarget.placePos();
        BlockHitResult hit = new BlockHitResult(Vec3d.ofCenter(placementPos.down()), Direction.UP, placementPos.down(), false);
        client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
        client.player.swingHand(Hand.MAIN_HAND);

        stationPos = placementPos.toImmutable();
        placedStationPos = stationPos.toImmutable();
        placedStationByUs = true;
        placedStationType = currentCandidate.stationType();
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        internalState = State.OPENING_STATION;
        stateTicks = 0;
        stationOpenAttempts = 0;
        setStatus(NodeStatus.RUNNING, "Placed " + currentCandidate.stationType().getLabel() + ", opening...");
    }

    private void tickTravelingToPlacement(MinecraftClient client) {
        PlacementTarget placementTarget = getPlacementTarget(client);
        if (placementTarget == null) {
            plannedPlacementPos = null;
            plannedPlacementStandPos = null;
            internalState = State.PLACING_STATION;
            stateTicks = 0;
            return;
        }

        plannedPlacementPos = placementTarget.placePos().toImmutable();
        plannedPlacementStandPos = placementTarget.standPos().toImmutable();
        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(plannedPlacementStandPos));
        if (distSq <= 9.0) {
            BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
            internalState = State.PLACING_STATION;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Found a clear placement spot...");
            return;
        }

        if (!BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().isPathing() || stateTicks % 20 == 0) {
            BaritoneAPI.getProvider().getPrimaryBaritone()
                .getCustomGoalProcess()
                .setGoalAndPath(new GoalNear(plannedPlacementStandPos, 1));
        }
        setStatus(NodeStatus.RUNNING, "Moving to a clear spot for " + currentCandidate.stationType().getLabel() + "...");
    }

    private void tickOpeningStation(MinecraftClient client) {
        if (currentCandidate == null) {
            internalState = State.PREPARING_TARGET;
            stateTicks = 0;
            return;
        }

        AbstractFurnaceScreenHandler handler = getActiveStationHandler(client);
        if (handler != null && matchesHandler(handler, currentCandidate.stationType())) {
            internalState = State.LOADING_INPUT;
            stateTicks = 0;
            idleTicks = 0;
            setStatus(NodeStatus.RUNNING, currentCandidate.stationType().getLabel() + " ready");
            return;
        }

        if (stationPos == null || !matchesStationBlock(client, stationPos, currentCandidate.stationType())) {
            internalState = State.SEARCHING_STATION;
            stateTicks = 0;
            return;
        }

        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(stationPos));
        if (distSq > 20.25) {
            internalState = State.TRAVELING;
            stateTicks = 0;
            return;
        }

        if (stateTicks == 1 || stateTicks % STATION_OPEN_RETRY_TICKS == 0) {
            BlockHitResult hit = new BlockHitResult(Vec3d.ofCenter(stationPos), Direction.UP, stationPos, false);
            client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
            stationOpenAttempts++;
        }

        if (stationOpenAttempts > MAX_STATION_OPEN_ATTEMPTS) {
            if (selectTargetCandidate(client, currentCandidateIndex + 1)) {
                return;
            }
            stopWithStatus(client, NodeStatus.FAILURE, "Unable to open " + currentCandidate.stationType().getLabel(), "Failed to open workstation");
        }
    }

    private void tickLoadingInput(MinecraftClient client) {
        AbstractFurnaceScreenHandler handler = getActiveStationHandler(client);
        if (handler == null || currentCandidate == null) {
            internalState = State.OPENING_STATION;
            stateTicks = 0;
            return;
        }

        if (!matchesStationBlock(client, stationPos, currentCandidate.stationType())) {
            internalState = State.SEARCHING_STATION;
            stateTicks = 0;
            return;
        }

        Slot outputSlot = handler.getOutputSlot();
        if (!outputSlot.getStack().isEmpty()) {
            internalState = State.TAKING_OUTPUT;
            stateTicks = 0;
            return;
        }

        if (isCurrentTargetExactAmount() && processedInputCount >= getCurrentTargetAmount()) {
            finishCurrentTarget(client);
            return;
        }

        Slot inputSlot = handler.slots.getFirst();
        ItemStack inputStack = inputSlot.getStack();
        String targetItemId = getCurrentTargetItemId();
        if (!inputStack.isEmpty() && !isExpectedItem(inputStack, targetItemId)) {
            handleTargetUnavailable(client, "Workstation input slot was occupied by another item");
            return;
        }

        if (!inputStack.isEmpty()) {
            internalState = State.LOADING_FUEL;
            stateTicks = 0;
            return;
        }

        int requiredInputAmount = isCurrentTargetExactAmount()
            ? Math.max(1, getCurrentTargetAmount() - processedInputCount)
            : 1;
        int inventoryIndex = findInventorySlotForInput(client, targetItemId, requiredInputAmount);
        if (inventoryIndex == -1) {
            if (isCurrentTargetAllMatchingInput() && !hasMoreMatchingInput(client)) {
                finishCurrentTarget(client);
            } else {
                handleTargetUnavailable(client, "Missing input items for " + describeItem(targetItemId));
            }
            return;
        }

        int slotId = findPlayerInventorySlotId(handler, inventoryIndex);
        if (slotId == -1) {
            handleTargetUnavailable(client, "Unable to access input stack for " + describeItem(targetItemId));
            return;
        }

        client.interactionManager.clickSlot(handler.syncId, slotId, 0, SlotActionType.QUICK_MOVE, client.player);
        setStatus(NodeStatus.RUNNING, "Loading " + describeItem(targetItemId) + "...");
    }

    private void tickLoadingFuel(MinecraftClient client) {
        AbstractFurnaceScreenHandler handler = getActiveStationHandler(client);
        if (handler == null || currentCandidate == null) {
            internalState = State.OPENING_STATION;
            stateTicks = 0;
            return;
        }

        Slot outputSlot = handler.getOutputSlot();
        if (!outputSlot.getStack().isEmpty()) {
            internalState = State.TAKING_OUTPUT;
            stateTicks = 0;
            return;
        }

        Slot fuelSlot = handler.slots.get(1);
        if (handler.isBurning() || !fuelSlot.getStack().isEmpty()) {
            internalState = State.WAITING_COOK;
            stateTicks = 0;
            idleTicks = 0;
            return;
        }

        int fuelInventoryIndex = findFuelInventorySlot(client);
        if (fuelInventoryIndex == -1) {
            handleTargetUnavailable(client, missingFuelMessage(getCurrentTargetItemId()));
            return;
        }

        int slotId = findPlayerInventorySlotId(handler, fuelInventoryIndex);
        if (slotId == -1) {
            handleTargetUnavailable(client, "Unable to access fuel stack");
            return;
        }

        client.interactionManager.clickSlot(handler.syncId, slotId, 0, SlotActionType.QUICK_MOVE, client.player);
        setStatus(NodeStatus.RUNNING, "Loading fuel...");
    }

    private void tickWaitingCook(MinecraftClient client) {
        AbstractFurnaceScreenHandler handler = getActiveStationHandler(client);
        if (handler == null || currentCandidate == null) {
            internalState = State.OPENING_STATION;
            stateTicks = 0;
            idleTicks = 0;
            return;
        }

        if (!matchesStationBlock(client, stationPos, currentCandidate.stationType())) {
            internalState = State.SEARCHING_STATION;
            stateTicks = 0;
            idleTicks = 0;
            return;
        }

        Slot outputSlot = handler.getOutputSlot();
        if (!outputSlot.getStack().isEmpty()) {
            internalState = State.TAKING_OUTPUT;
            stateTicks = 0;
            idleTicks = 0;
            return;
        }

        if (isCurrentTargetExactAmount() && processedInputCount >= getCurrentTargetAmount()) {
            finishCurrentTarget(client);
            return;
        }

        Slot inputSlot = handler.slots.getFirst();
        Slot fuelSlot = handler.slots.get(1);

        if (inputSlot.getStack().isEmpty()) {
            if (isCurrentTargetAllMatchingInput() && !hasMoreMatchingInput(client)) {
                finishCurrentTarget(client);
                return;
            }
            internalState = State.LOADING_INPUT;
            stateTicks = 0;
            idleTicks = 0;
            return;
        }

        if (!handler.isBurning() && fuelSlot.getStack().isEmpty()) {
            internalState = State.LOADING_FUEL;
            stateTicks = 0;
            idleTicks = 0;
            return;
        }

        idleTicks++;
        if (idleTicks > 200) {
            handleTargetUnavailable(client, "Smelting stalled for " + describeItem(getCurrentTargetItemId()));
            return;
        }

        int progressPercent = Math.min(100, Math.max(0, Math.round(handler.getCookProgress() * 100.0F)));
        if (isCurrentTargetExactAmount()) {
            int remaining = Math.max(0, getCurrentTargetAmount() - processedInputCount);
            setStatus(
                NodeStatus.RUNNING,
                "Smelting " + describeItem(getCurrentTargetItemId()) + " (" + remaining + " left, " + progressPercent + "%)"
            );
        } else {
            setStatus(
                NodeStatus.RUNNING,
                "Smelting all matching " + describeItem(getCurrentTargetItemId()) + " (" + progressPercent + "%)"
            );
        }
    }

    private void tickTakingOutput(MinecraftClient client) {
        AbstractFurnaceScreenHandler handler = getActiveStationHandler(client);
        if (handler == null || currentCandidate == null) {
            internalState = State.OPENING_STATION;
            stateTicks = 0;
            return;
        }

        Slot outputSlot = handler.getOutputSlot();
        ItemStack outputStack = outputSlot.getStack();
        if (outputStack.isEmpty()) {
            internalState = State.WAITING_COOK;
            stateTicks = 0;
            idleTicks = 0;
            return;
        }

        if (!isExpectedItem(outputStack, currentCandidate.outputId())) {
            handleTargetUnavailable(client, "Unexpected output while smelting " + describeItem(getCurrentTargetItemId()));
            return;
        }

        int inventoryCountBefore = countInventoryItem(client, currentCandidate.outputId());
        int expectedMoveCount = outputStack.getCount();
        client.interactionManager.clickSlot(handler.syncId, outputSlot.id, 0, SlotActionType.QUICK_MOVE, client.player);
        int movedCount = countInventoryItem(client, currentCandidate.outputId()) - inventoryCountBefore;
        if (movedCount < expectedMoveCount) {
            stopWithStatus(
                client,
                NodeStatus.FAILURE,
                "Unable to move smelted output for " + currentCandidate.outputDisplayName(),
                "Inventory full while taking output"
            );
            return;
        }

        collectedOutputCount += movedCount;
        int totalProcessed = collectedOutputCount / Math.max(1, currentCandidate.outputCount());
        processedInputCount = isCurrentTargetExactAmount()
            ? Math.min(getCurrentTargetAmount(), totalProcessed)
            : totalProcessed;
        idleTicks = 0;

        if (isCurrentTargetExactAmount() && processedInputCount >= getCurrentTargetAmount()) {
            finishCurrentTarget(client);
            return;
        }

        internalState = State.WAITING_COOK;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, "Collected " + currentCandidate.outputDisplayName() + "...");
    }

    private void tickCleanup(MinecraftClient client) {
        closeStationScreenIfOpen(client);

        BlockPos cleanupPos = placedStationPos != null ? placedStationPos : stationPos;
        if (cleanupPos == null || placedStationType == null || !matchesStationBlock(client, cleanupPos, placedStationType)) {
            clearPlacedStationState();
            stopWithStatus(client, NodeStatus.SUCCESS, "All done", "Task finished");
            return;
        }

        BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(cleanupPos, 2));
        double distSq = client.player.getPos().squaredDistanceTo(Vec3d.ofCenter(cleanupPos));
        if (distSq < 16.0) {
            if (!BlockInteractionHelper.breakVisibleBlock(client, cleanupPos)) {
                setStatus(NodeStatus.RUNNING, "Aligning to reclaim placed workstation...");
                return;
            }
            if (client.world.getBlockState(cleanupPos).isAir()) {
                clearPlacedStationState();
                stationPos = null;
                stopWithStatus(client, NodeStatus.SUCCESS, "All done, placed workstation reclaimed", "Task finished");
            } else {
                setStatus(NodeStatus.RUNNING, "Recycling placed workstation...");
            }
        } else {
            setStatus(NodeStatus.RUNNING, "Returning to reclaim placed workstation...");
        }
    }

    private boolean beginFurnacePrerequisiteCraft(MinecraftClient client) {
        AutoCraftNode crafter = new AutoCraftNode();
        crafter.addTargetItem(FURNACE_ITEM_ID);
        crafter.setTargetCraftCount(0, 1);
        crafter.setMaxCraftsEach(1);
        crafter.setStopOnMissing(true);
        crafter.setRecycleTable(true);
        crafter.onStart(client);
        if (crafter.getStatus() == NodeStatus.FAILURE) {
            crafter.onStop(client);
            return false;
        }
        furnaceCrafter = crafter;
        BotManagerMod.getInputLockManager().release(this);
        internalState = State.CRAFTING_PREREQUISITE_FURNACE;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, "Crafting prerequisite Furnace...");
        return true;
    }

    private void tickCraftingPrerequisiteFurnace(MinecraftClient client) {
        if (furnaceCrafter == null) {
            internalState = State.SEARCHING_STATION;
            stateTicks = 0;
            return;
        }

        if (furnaceCrafter.getStatus() == NodeStatus.RUNNING || furnaceCrafter.getStatus() == NodeStatus.IDLE) {
            furnaceCrafter.onTick(client);
            setStatus(NodeStatus.RUNNING, furnaceCrafter.getStatusDetail());
            return;
        }

        NodeStatus result = furnaceCrafter.getStatus();
        furnaceCrafter.onStop(client);
        furnaceCrafter = null;
        stateTicks = 0;

        if (result == NodeStatus.SUCCESS) {
            internalState = State.SEARCHING_STATION;
            setStatus(NodeStatus.RUNNING, "Furnace crafted successfully");
        } else {
            handleTargetUnavailable(client, "Missing materials to craft Furnace prerequisite");
        }
    }

    private boolean selectTargetCandidate(MinecraftClient client, int startIndex) {
        for (int i = Math.max(0, startIndex); i < currentCandidates.size(); i++) {
            SmeltingUtils.SmeltingRecipeCandidate candidate = currentCandidates.get(i);
            if (!SmeltingUtils.hasEnoughFuel(
                client,
                candidate,
                getFuelPlanningAmount(),
                fuelMode,
                preferredFuelItems,
                exactFuelItemId
            )) {
                continue;
            }

            currentCandidateIndex = i;
            currentCandidate = candidate;
            processedInputCount = 0;
            collectedOutputCount = 0;
            stationPos = null;
            stationOpenAttempts = 0;
            idleTicks = 0;
            internalState = State.SEARCHING_STATION;
            stateTicks = 0;
            setStatus(NodeStatus.RUNNING, "Preparing " + candidate.stationType().getLabel() + " for " + candidate.outputDisplayName());
            return true;
        }
        return false;
    }

    private void finishCurrentTarget(MinecraftClient client) {
        if (!reclaimStationSlots(client)) {
            stopWithStatus(client, NodeStatus.FAILURE, "Unable to reclaim workstation contents", "Inventory full during cleanup");
            return;
        }
        advanceToNextTarget(client, "Finished smelting " + describeItem(getCurrentTargetItemId()));
    }

    private boolean reclaimStationSlots(MinecraftClient client) {
        AbstractFurnaceScreenHandler handler = getActiveStationHandler(client);
        if (handler == null) {
            closeStationScreenIfOpen(client);
            return true;
        }
        if (!moveSlotFullyToInventory(client, handler, handler.getOutputSlot())) {
            return false;
        }
        if (!moveSlotFullyToInventory(client, handler, handler.slots.getFirst())) {
            return false;
        }
        if (!moveSlotFullyToInventory(client, handler, handler.slots.get(1))) {
            return false;
        }
        closeStationScreenIfOpen(client);
        return true;
    }

    private boolean moveSlotFullyToInventory(MinecraftClient client, ScreenHandler handler, Slot slot) {
        if (slot == null || slot.getStack().isEmpty()) {
            return true;
        }
        ItemStack before = slot.getStack().copy();
        int inventoryCountBefore = countInventoryItem(client, Registries.ITEM.getId(before.getItem()).toString());
        client.interactionManager.clickSlot(handler.syncId, slot.id, 0, SlotActionType.QUICK_MOVE, client.player);
        int inventoryCountAfter = countInventoryItem(client, Registries.ITEM.getId(before.getItem()).toString());
        return inventoryCountAfter - inventoryCountBefore >= before.getCount();
    }

    private AbstractFurnaceScreenHandler getActiveStationHandler(MinecraftClient client) {
        if (client.player == null) {
            return null;
        }
        return client.player.currentScreenHandler instanceof AbstractFurnaceScreenHandler handler ? handler : null;
    }

    private boolean matchesHandler(AbstractFurnaceScreenHandler handler, SmeltingUtils.StationType stationType) {
        if (handler == null || stationType == null) {
            return false;
        }
        return switch (stationType) {
            case FURNACE -> handler instanceof FurnaceScreenHandler;
            case BLAST_FURNACE -> handler instanceof BlastFurnaceScreenHandler;
            case SMOKER -> handler instanceof SmokerScreenHandler;
        };
    }

    private boolean matchesStationBlock(MinecraftClient client, BlockPos pos, SmeltingUtils.StationType stationType) {
        if (client.world == null || pos == null || stationType == null) {
            return false;
        }
        Block block = client.world.getBlockState(pos).getBlock();
        return stationType.matchesBlock(block);
    }

    private BlockPos findNearbyCleanStation(MinecraftClient client, SmeltingUtils.StationType stationType) {
        if (stationType == null) {
            return null;
        }

        BlockPos playerPos = client.player.getBlockPos();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.iterate(
            playerPos.add(-STATION_SEARCH_RADIUS, -6, -STATION_SEARCH_RADIUS),
            playerPos.add(STATION_SEARCH_RADIUS, 6, STATION_SEARCH_RADIUS)
        )) {
            if (!matchesStationBlock(client, pos, stationType) || !isStationClean(client, pos)) {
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

    private boolean isStationClean(MinecraftClient client, BlockPos pos) {
        if (client.world == null || pos == null) {
            return false;
        }
        if (!(client.world.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace)) {
            return false;
        }
        return furnace.getStack(0).isEmpty() && furnace.getStack(1).isEmpty() && furnace.getStack(2).isEmpty();
    }

    private int findWorkstationInventorySlot(MinecraftClient client, SmeltingUtils.StationType stationType) {
        if (stationType == null) {
            return -1;
        }
        Item item = stationType.getItem();
        for (int i = 0; i < 36; i++) {
            if (client.player.getInventory().getStack(i).isOf(item)) {
                return i;
            }
        }
        return -1;
    }

    private int findWorkstationHotbarSlot(MinecraftClient client, SmeltingUtils.StationType stationType) {
        if (stationType == null) {
            return -1;
        }
        Item item = stationType.getItem();
        for (int i = 0; i < 9; i++) {
            if (client.player.getInventory().getStack(i).isOf(item)) {
                return i;
            }
        }
        return -1;
    }

    private int findInventorySlotForInput(MinecraftClient client, String itemId, int remainingAmount) {
        int bestSlot = -1;
        int bestCount = Integer.MAX_VALUE;
        for (int i = 0; i < client.player.getInventory().size(); i++) {
            ItemStack stack = client.player.getInventory().getStack(i);
            if (!isExpectedItem(stack, itemId)) {
                continue;
            }
            if (stack.getCount() >= remainingAmount && stack.getCount() < bestCount) {
                bestCount = stack.getCount();
                bestSlot = i;
            } else if (bestSlot == -1 && stack.getCount() < bestCount) {
                bestCount = stack.getCount();
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private int findFuelInventorySlot(MinecraftClient client) {
        List<Integer> preferredMatches = new ArrayList<>();
        List<Integer> safeMatches = new ArrayList<>();
        List<Integer> fallbackMatches = new ArrayList<>();
        int requiredTicks = SmeltingUtils.requiredBurnTicks(
            currentCandidate,
            getFuelPlanningAmount()
        );

        for (int i = 0; i < client.player.getInventory().size(); i++) {
            ItemStack stack = client.player.getInventory().getStack(i);
            if (stack.isEmpty() || !SmeltingUtils.isFuel(client, stack)) {
                continue;
            }

            String stackItemId = Registries.ITEM.getId(stack.getItem()).toString();
            switch (fuelMode) {
                case EXACT -> {
                    if (stackItemId.equals(exactFuelItemId)) {
                        return i;
                    }
                }
                case PREFERRED -> {
                    if (SmeltingUtils.isPreferredFuel(stackItemId, preferredFuelItems)) {
                        preferredMatches.add(i);
                    } else if (SmeltingUtils.isSafeAutoFuel(stack)) {
                        safeMatches.add(i);
                    } else if (SmeltingUtils.isAutoFallbackFuel(stack)) {
                        fallbackMatches.add(i);
                    }
                }
                case AUTO -> {
                    if (SmeltingUtils.isSafeAutoFuel(stack)) {
                        safeMatches.add(i);
                    } else if (SmeltingUtils.isAutoFallbackFuel(stack)) {
                        fallbackMatches.add(i);
                    }
                }
            }
        }

        if (fuelMode == SmeltingUtils.FuelMode.PREFERRED && !preferredMatches.isEmpty()) {
            return pickBestFuelSlot(client, preferredMatches, requiredTicks);
        }
        if (!safeMatches.isEmpty()) {
            return pickBestFuelSlot(client, safeMatches, requiredTicks);
        }
        return pickBestFuelSlot(client, fallbackMatches, requiredTicks);
    }

    private int pickBestFuelSlot(MinecraftClient client, List<Integer> slots, int requiredTicks) {
        int bestSlot = -1;
        int bestWaste = Integer.MAX_VALUE;
        int bestBurnTime = Integer.MAX_VALUE;
        for (int slot : slots) {
            ItemStack stack = client.player.getInventory().getStack(slot);
            int burnTime = SmeltingUtils.getBurnTime(client, stack);
            if (burnTime <= 0) {
                continue;
            }
            int waste = Math.abs(requiredTicks - burnTime);
            if (bestSlot == -1 || waste < bestWaste || (waste == bestWaste && burnTime < bestBurnTime)) {
                bestSlot = slot;
                bestWaste = waste;
                bestBurnTime = burnTime;
            }
        }
        return bestSlot;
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

    private int findPlayerInventorySlotId(ScreenHandler handler, int inventoryIndex) {
        PlayerInventory playerInventory = MinecraftClient.getInstance().player != null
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

    private void selectHotbarSlot(MinecraftClient client, int hotbarSlot) {
        if (!PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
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

        if (PlayerInventory.isValidHotbarIndex(selectedSlot)) {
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
        if (client == null || client.player == null || !PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
            return;
        }

        int currentSlot = getSelectedHotbarSlot(client);
        if (currentSlot == hotbarSlot) {
            int temporarySlot = hotbarSlot == 8 ? 7 : hotbarSlot + 1;
            if (!PlayerInventory.isValidHotbarIndex(temporarySlot)) {
                temporarySlot = hotbarSlot == 0 ? 1 : 0;
            }
            if (PlayerInventory.isValidHotbarIndex(temporarySlot)) {
                selectHotbarSlot(client, temporarySlot);
            }
        }

        selectHotbarSlot(client, hotbarSlot);
    }

    private boolean prepareHeldWorkstation(MinecraftClient client, int hotbarSlot, SmeltingUtils.StationType stationType) {
        if (stationType == null || !PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
            return false;
        }
        if (client.currentScreen != null) {
            client.player.closeHandledScreen();
            setStatus(NodeStatus.RUNNING, "Closing inventory before placing " + stationType.getLabel() + "...");
            return false;
        }
        if (client.player.getInventory().getSelectedSlot() != hotbarSlot
            || !client.player.getMainHandStack().isOf(stationType.getItem())) {
            refreshHeldHotbarSlot(client, hotbarSlot);
            setStatus(NodeStatus.RUNNING, "Equipping " + stationType.getLabel() + "...");
            return false;
        }
        return true;
    }

    private boolean isExpectedItem(ItemStack stack, String expectedItemId) {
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

    private String getCurrentTargetItemId() {
        SmeltTarget target = getCurrentTarget();
        return target != null ? target.getItemId() : null;
    }

    private int getCurrentTargetAmount() {
        SmeltTarget target = getCurrentTarget();
        return target != null ? normalizeAmount(target.getAmount()) : 1;
    }

    private SmeltGoalMode getCurrentTargetMode() {
        SmeltTarget target = getCurrentTarget();
        return target != null && target.getMode() != null ? target.getMode() : SmeltGoalMode.EXACT_AMOUNT;
    }

    private boolean isCurrentTargetExactAmount() {
        return getCurrentTargetMode() == SmeltGoalMode.EXACT_AMOUNT;
    }

    private boolean isCurrentTargetAllMatchingInput() {
        return getCurrentTargetMode() == SmeltGoalMode.ALL_MATCHING_INPUT;
    }

    private SmeltTarget getCurrentTarget() {
        if (currentTargetIndex < 0 || currentTargetIndex >= targets.size()) {
            return null;
        }
        return targets.get(currentTargetIndex);
    }

    private boolean hasMoreMatchingInput(MinecraftClient client) {
        return countInventoryItem(client, getCurrentTargetItemId()) > 0;
    }

    private int getFuelPlanningAmount() {
        if (isCurrentTargetAllMatchingInput()) {
            return 1;
        }
        return Math.max(1, getCurrentTargetAmount() - processedInputCount);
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

    private String noStationMessage(SmeltingUtils.SmeltingRecipeCandidate candidate) {
        if (candidate == null) {
            return "No compatible workstation";
        }
        return "No compatible " + candidate.stationType().getLabel() + " available for " + describeItem(getCurrentTargetItemId());
    }

    private String missingFuelMessage(String inputItemId) {
        return "Not enough fuel to smelt " + describeItem(inputItemId);
    }

    private void handleTargetUnavailable(MinecraftClient client, String detail) {
        if (stopOnMissing) {
            stopWithStatus(client, NodeStatus.FAILURE, detail, detail);
        } else {
            advanceToNextTarget(client, detail + " - skipping");
        }
    }

    private void advanceToNextTarget(MinecraftClient client, String statusDetail) {
        closeStationScreenIfOpen(client);
        currentTargetIndex++;
        currentCandidates = List.of();
        currentCandidate = null;
        currentCandidateIndex = -1;
        processedInputCount = 0;
        collectedOutputCount = 0;
        stationPos = null;
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        stationOpenAttempts = 0;
        idleTicks = 0;
        internalState = State.PREPARING_TARGET;
        stateTicks = 0;
        setStatus(NodeStatus.RUNNING, statusDetail);
    }

    private void closeStationScreenIfOpen(MinecraftClient client) {
        if (client.player != null && client.player.currentScreenHandler instanceof AbstractFurnaceScreenHandler) {
            client.player.closeHandledScreen();
        }
    }

    private void clearPlacedStationState() {
        placedStationByUs = false;
        placedStationPos = null;
        placedStationType = null;
    }

    private void stopWithStatus(MinecraftClient client, NodeStatus status, String logMsg, String actionbarMsg) {
        closeStationScreenIfOpen(client);
        setStatus(status, logMsg);
        if (client != null && client.player != null && actionbarMsg != null) {
            client.player.sendMessage(Text.literal(actionbarMsg), true);
        }
        internalState = status == NodeStatus.SUCCESS ? State.SUCCESS : State.FAILURE;
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
    }

    private int estimateTimeoutTicks(MinecraftClient client) {
        int totalAmount = 0;
        for (SmeltTarget target : targets) {
            if (target != null) {
                if ((target.getMode() != null ? target.getMode() : SmeltGoalMode.EXACT_AMOUNT) == SmeltGoalMode.ALL_MATCHING_INPUT) {
                    totalAmount += Math.max(1, countInventoryItem(client, target.getItemId()));
                } else {
                    totalAmount += normalizeAmount(target.getAmount());
                }
            }
        }
        return Math.min(72000, Math.max(6000, 1200 + totalAmount * 240));
    }

    private int normalizeAmount(int amount) {
        return Math.max(1, Math.min(9999, amount));
    }

    private boolean readBoolean(Map<String, Object> data, String key, boolean fallback) {
        Object value = data.get(key);
        if (value instanceof Boolean booleanValue) {
            return booleanValue;
        }
        if (value instanceof String stringValue) {
            if ("true".equalsIgnoreCase(stringValue)) {
                return true;
            }
            if ("false".equalsIgnoreCase(stringValue)) {
                return false;
            }
        }
        return fallback;
    }

    @Override
    public void onStop(MinecraftClient client) {
        closeStationScreenIfOpen(client);
        if (furnaceCrafter != null) {
            furnaceCrafter.onStop(client);
            furnaceCrafter = null;
        }
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
        BotManagerMod.getInputLockManager().release(this);
        internalState = State.IDLE;
    }

    @Override
    public void reset() {
        internalState = State.IDLE;
        currentTargetIndex = 0;
        processedInputCount = 0;
        collectedOutputCount = 0;
        stateTicks = 0;
        stationOpenAttempts = 0;
        idleTicks = 0;
        currentCandidates = List.of();
        currentCandidate = null;
        currentCandidateIndex = -1;
        stationPos = null;
        plannedPlacementPos = null;
        plannedPlacementStandPos = null;
        clearPlacedStationState();
        if (furnaceCrafter != null) {
            furnaceCrafter.reset();
            furnaceCrafter = null;
        }
        setTimeoutTicks(6000);
        setStatus(NodeStatus.IDLE, "Idle");
    }

    @Override
    public List<NodeSetting> getSettings() {
        return List.of();
    }

    @Override
    public void setSetting(String key, Object value) {
        // Custom UI only.
    }

    @Override
    public Map<String, Object> serialize() {
        Map<String, Object> data = new HashMap<>(super.serialize());
        List<Map<String, Object>> serializedTargets = new ArrayList<>();
        for (SmeltTarget target : targets) {
            if (target == null || target.getItemId() == null || target.getItemId().isBlank()) {
                continue;
            }
            serializedTargets.add(Map.of(
                "itemId", target.getItemId(),
                "amount", normalizeSerializedAmount(target),
                "mode", serializeGoalMode(target)
            ));
        }
        data.put("targets", serializedTargets);
        data.put("stationMode", stationMode.name());
        data.put("fuelMode", fuelMode.name());
        data.put("preferredFuelItems", new ArrayList<>(preferredFuelItems));
        data.put("exactFuelItemId", exactFuelItemId);
        data.put("stopOnMissing", stopOnMissing);
        data.put("recycleWorkstation", recycleWorkstation);
        return data;
    }

    @Override
    public void deserialize(Map<String, Object> data) {
        super.deserialize(data);
        targets = parseTargets(data.get("targets"));
        stationMode = SmeltingUtils.StationMode.fromString(readString(data, "stationMode", SmeltingUtils.StationMode.AUTO.name()));
        fuelMode = SmeltingUtils.FuelMode.fromString(readString(data, "fuelMode", SmeltingUtils.FuelMode.AUTO.name()));
        preferredFuelItems = parseStringList(data.get("preferredFuelItems"));
        exactFuelItemId = readString(data, "exactFuelItemId", "");
        stopOnMissing = readBoolean(data, "stopOnMissing", true);
        recycleWorkstation = readBoolean(data, "recycleWorkstation", false);
    }

    private List<SmeltTarget> parseTargets(Object rawValue) {
        if (!(rawValue instanceof List<?> rawList)) {
            return new ArrayList<>();
        }
        List<SmeltTarget> parsed = new ArrayList<>();
        for (Object entry : rawList) {
            if (entry instanceof Map<?, ?> rawMap) {
                Map<String, Object> converted = new HashMap<>();
                for (Map.Entry<?, ?> mapEntry : rawMap.entrySet()) {
                    if (mapEntry.getKey() instanceof String key) {
                        converted.put(key, mapEntry.getValue());
                    }
                }
                String itemId = readString(converted, "itemId", readString(converted, "id", ""));
                if (itemId.isBlank()) {
                    continue;
                }
                int rawAmount = readInt(converted, "amount", readInt(converted, "count", 1));
                SmeltGoalMode mode = converted.containsKey("mode")
                    ? SmeltGoalMode.fromString(readString(converted, "mode", SmeltGoalMode.EXACT_AMOUNT.name()))
                    : SmeltGoalMode.EXACT_AMOUNT;
                parsed.add(new SmeltTarget(itemId, defaultAmountForMode(mode, rawAmount), mode));
            } else if (entry instanceof String itemId && !itemId.isBlank()) {
                parsed.add(new SmeltTarget(itemId, 1, SmeltGoalMode.EXACT_AMOUNT));
            }
        }
        return parsed;
    }

    private int normalizeSerializedAmount(SmeltTarget target) {
        if (target == null) {
            return 1;
        }
        if ((target.getMode() != null ? target.getMode() : SmeltGoalMode.EXACT_AMOUNT) == SmeltGoalMode.ALL_MATCHING_INPUT) {
            return 1;
        }
        return normalizeAmount(target.getAmount());
    }

    private String serializeGoalMode(SmeltTarget target) {
        SmeltGoalMode mode = target != null && target.getMode() != null ? target.getMode() : SmeltGoalMode.EXACT_AMOUNT;
        return mode.name();
    }

    private int defaultAmountForMode(SmeltGoalMode mode, int rawAmount) {
        if (mode == SmeltGoalMode.ALL_MATCHING_INPUT) {
            return 1;
        }
        return normalizeAmount(rawAmount);
    }

    private List<String> parseStringList(Object rawValue) {
        if (!(rawValue instanceof List<?> rawList)) {
            return new ArrayList<>();
        }
        List<String> parsed = new ArrayList<>();
        for (Object entry : rawList) {
            if (entry instanceof String stringValue && !stringValue.isBlank()) {
                parsed.add(stringValue);
            }
        }
        return parsed;
    }
}
