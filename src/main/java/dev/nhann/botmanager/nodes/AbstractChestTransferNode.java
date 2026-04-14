package dev.nhann.botmanager.nodes;

import dev.nhann.botmanager.chest.ChestEntry;
import dev.nhann.botmanager.chest.ChestRegistry;
import dev.nhann.botmanager.chest.FilterProfile;
import dev.nhann.botmanager.chest.FilterProfileRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public abstract class AbstractChestTransferNode extends AbstractPipelineNode {
    private enum Phase {
        IDLE,
        NAVIGATING,
        INTERACTING,
        WAITING_FOR_SCREEN,
        TRANSFERRING,
        CLOSING
    }

    protected String chestId = "";
    protected String filterProfileId = "";

    private Phase phase = Phase.IDLE;
    private GotoNode gotoNode;
    private ChestEntry activeChest;
    private int phaseTicks;
    private int interactionAttempts;
    private int pendingSlot = -1;
    private int pendingCount;
    private int transferCooldown;
    private int failedTransferAttempts;

    protected AbstractChestTransferNode() {
        setTimeoutTicks(12000);
    }

    @Override
    public void onStart(MinecraftClient client) {
        reset();
        activeChest = ChestRegistry.getById(chestId);
        if (activeChest == null) {
            setStatus(NodeStatus.FAILURE, "Unknown chest id");
            return;
        }

        if (!ChestRegistry.isEntryAvailableInCurrentWorld(activeChest, client)) {
            setStatus(NodeStatus.FAILURE, "Chest is not available in this dimension/world");
            return;
        }

        if (activeChest.isVirtual()) {
            setStatus(NodeStatus.FAILURE, "Virtual containers (Ender Chests) do not support automated transfer");
            return;
        }

        if (!ChestRegistry.isTransferCompatible(activeChest)) {
            setStatus(NodeStatus.FAILURE, "Container type is not supported for automated transfer");
            return;
        }

        if (activeChest.isBlocked()) {
            setStatus(NodeStatus.FAILURE, "Chest is blocked overhead");
            return;
        }

        gotoNode = new GotoNode(activeChest.getPos(), 1);
        gotoNode.onStart(client);
        phase = Phase.NAVIGATING;
        setStatus(NodeStatus.RUNNING, actionLabel() + ": navigating");
    }

    @Override
    public void onTick(MinecraftClient client) {
        if (getStatus() != NodeStatus.RUNNING || client.player == null || client.interactionManager == null) {
            return;
        }

        phaseTicks++;
        switch (phase) {
            case NAVIGATING -> tickNavigation(client);
            case INTERACTING -> tickInteract(client);
            case WAITING_FOR_SCREEN -> tickWaitForScreen(client);
            case TRANSFERRING -> tickTransfer(client);
            case CLOSING -> tickClose(client);
            default -> {
            }
        }
    }

    @Override
    public void onStop(MinecraftClient client) {
        if (gotoNode != null) {
            gotoNode.onStop(client);
        }
        if (client.player != null && client.player.currentScreenHandler != client.player.playerScreenHandler) {
            client.player.closeHandledScreen();
        }
    }

    @Override
    public void reset() {
        phase = Phase.IDLE;
        gotoNode = null;
        activeChest = null;
        phaseTicks = 0;
        interactionAttempts = 0;
        pendingSlot = -1;
        pendingCount = 0;
        transferCooldown = 0;
        failedTransferAttempts = 0;
        resetTransferState();
        setStatus(NodeStatus.IDLE, "Idle");
    }

    protected Map<String, Object> serializeCommon() {
        Map<String, Object> data = new LinkedHashMap<>(super.serialize());
        data.put("chestId", chestId);
        data.put("filterProfileId", filterProfileId);
        return data;
    }

    protected void deserializeCommon(Map<String, Object> data) {
        super.deserialize(data);
        chestId = readString(data, "chestId", chestId);
        filterProfileId = readString(data, "filterProfileId", filterProfileId);
    }

    @Override
    public void setSetting(String key, Object value) {
        if ("chestId".equals(key)) this.chestId = value instanceof String stringValue ? stringValue : chestId;
        if ("filterProfileId".equals(key)) this.filterProfileId = value instanceof String stringValue ? stringValue : filterProfileId;
    }

    protected FilterProfile getActiveProfile() {
        return FilterProfileRegistry.resolve(filterProfileId, activeChest != null ? activeChest.getFilterProfileId() : "");
    }

    protected List<String> chestSelectOptions() {
        List<String> options = new ArrayList<>();
        options.add(NodeSetting.option("", "Not selected"));
        for (ChestEntry entry : ChestRegistry.getAll()) {
            if (!entry.isRegistered() || entry.isVirtual() || !ChestRegistry.isTransferCompatible(entry)) {
                continue;
            }
            String label = entry.getName();
            if (label == null || label.isBlank()) {
                label = entry.getType();
            }
            String coords = entry.getPos().getX() + ", " + entry.getPos().getY() + ", " + entry.getPos().getZ();
            options.add(NodeSetting.option(entry.getId(), label + " [" + entry.getType() + "] @ " + coords));
        }
        appendMissingOption(options, chestId, "Missing chest");
        return options;
    }

    protected List<String> filterSelectOptions() {
        List<String> options = new ArrayList<>();
        options.add(NodeSetting.option("", "Use chest default"));
        for (FilterProfile profile : FilterProfileRegistry.getAll()) {
            options.add(NodeSetting.option(profile.getId(), profile.getName()));
        }
        appendMissingOption(options, filterProfileId, "Missing filter");
        return options;
    }

    private void tickNavigation(MinecraftClient client) {
        if (activeChest != null && activeChest.isBlocked()) {
            setStatus(NodeStatus.FAILURE, "Chest became blocked");
            return;
        }
        gotoNode.onTick(client);
        if (gotoNode.getStatus() == NodeStatus.SUCCESS) {
            phase = Phase.INTERACTING;
            phaseTicks = 0;
            setStatus(NodeStatus.RUNNING, actionLabel() + ": opening chest");
        } else if (gotoNode.getStatus() == NodeStatus.FAILURE) {
            setStatus(NodeStatus.FAILURE, gotoNode.getStatusDetail());
        } else {
            setStatus(NodeStatus.RUNNING, actionLabel() + ": " + gotoNode.getStatusDetail());
        }
    }

    private void tickInteract(MinecraftClient client) {
        if (phaseTicks < 10) { // Interaction delay (0.5s)
            return;
        }

        if (!canInteract(client, activeChest.getPos())) {
            setStatus(NodeStatus.FAILURE, "Too far to open chest");
            return;
        }

        BlockHitResult hitResult = new BlockHitResult(Vec3d.ofCenter(activeChest.getPos()), Direction.UP, activeChest.getPos(), false);
        ActionResult result = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hitResult);
        if (result != ActionResult.FAIL) {
            client.player.swingHand(Hand.MAIN_HAND);
        }

        phase = Phase.WAITING_FOR_SCREEN;
        phaseTicks = 0;
        interactionAttempts++;
        setStatus(NodeStatus.RUNNING, actionLabel() + ": waiting for container");
    }

    private void tickWaitForScreen(MinecraftClient client) {
        if (client.currentScreen instanceof HandledScreen<?> && client.player.currentScreenHandler instanceof GenericContainerScreenHandler) {
            phase = Phase.TRANSFERRING;
            phaseTicks = 0;
            setStatus(NodeStatus.RUNNING, actionLabel() + ": transferring");
            return;
        }

        if (phaseTicks >= 20 && interactionAttempts < 3) {
            phase = Phase.INTERACTING;
            phaseTicks = 0;
            return;
        }

        if (phaseTicks >= 60) {
            setStatus(NodeStatus.FAILURE, "Chest screen did not open");
        }
    }

    private void tickTransfer(MinecraftClient client) {
        if (!(client.player.currentScreenHandler instanceof GenericContainerScreenHandler handler)) {
            setStatus(NodeStatus.FAILURE, "Container closed unexpectedly");
            return;
        }

        FilterProfile profile = getActiveProfile();
        if (transferCooldown > 0) {
            transferCooldown--;
            return;
        }

        if (pendingSlot >= 0) {
            ItemStack current = handler.slots.get(pendingSlot).getStack();
            int currentCount = current.isEmpty() ? 0 : current.getCount();
            if (currentCount < pendingCount) {
                onTransferProgress(pendingCount - currentCount);
                failedTransferAttempts = 0;
            } else {
                failedTransferAttempts++;
                if (failedTransferAttempts >= 8) {
                    setStatus(NodeStatus.FAILURE, "Transfer made no progress");
                    return;
                }
            }

            pendingSlot = -1;
            pendingCount = 0;
        }

        int slot = findNextCandidateSlot(handler, profile);
        if (slot < 0) {
            phase = Phase.CLOSING;
            phaseTicks = 0;
            return;
        }

        ItemStack before = handler.slots.get(slot).getStack().copy();
        int requestedCount = Math.max(0, Math.min(before.getCount(), getRequestedTransferCount(handler, profile, slot, before)));
        if (requestedCount <= 0) {
            phase = Phase.CLOSING;
            phaseTicks = 0;
            return;
        }

        if (requestedCount < before.getCount()) {
            if (!transferExactToPlayerInventory(client, handler, slot, requestedCount)) {
                failedTransferAttempts++;
                if (failedTransferAttempts >= 3) {
                    setStatus(NodeStatus.FAILURE, "Transfer made no progress");
                    return;
                }
                transferCooldown = 4;
                setStatus(NodeStatus.RUNNING, actionLabel() + ": waiting for inventory space");
                return;
            }

            int moved = before.getCount() - handler.slots.get(slot).getStack().getCount();
            if (moved <= 0) {
                failedTransferAttempts++;
                if (failedTransferAttempts >= 3) {
                    setStatus(NodeStatus.FAILURE, "Transfer made no progress");
                    return;
                }
                transferCooldown = 4;
                return;
            }

            onTransferProgress(moved);
            failedTransferAttempts = 0;
            transferCooldown = 2;
            setStatus(NodeStatus.RUNNING, actionLabel() + ": moved " + transferProgressDetail());
            return;
        }

        pendingSlot = slot;
        pendingCount = before.getCount();
        client.interactionManager.clickSlot(
            handler.syncId,
            slot,
            0,
            SlotActionType.QUICK_MOVE,
            client.player
        );
        transferCooldown = 2;
        setStatus(NodeStatus.RUNNING, actionLabel() + ": moved " + transferProgressDetail());
    }

    private void tickClose(MinecraftClient client) {
        if (client.player.currentScreenHandler != client.player.playerScreenHandler) {
            client.player.closeHandledScreen();
        }
        setStatus(NodeStatus.SUCCESS, successDetail());
    }

    private boolean canInteract(MinecraftClient client, BlockPos pos) {
        return client.player.squaredDistanceTo(Vec3d.ofCenter(pos)) <= 25.0D;
    }

    protected abstract String actionLabel();

    protected abstract String successDetail();

    protected abstract void resetTransferState();

    protected abstract int findNextCandidateSlot(GenericContainerScreenHandler handler, FilterProfile profile);

    protected int getRequestedTransferCount(
        GenericContainerScreenHandler handler,
        FilterProfile profile,
        int slot,
        ItemStack stack
    ) {
        return stack.getCount();
    }

    protected abstract void onTransferProgress(int movedItems);

    protected abstract String transferProgressDetail();

    private void appendMissingOption(List<String> options, String currentValue, String missingLabelPrefix) {
        if (currentValue == null || currentValue.isBlank()) {
            return;
        }
        for (String option : options) {
            if (NodeSetting.optionValue(option).equals(currentValue)) {
                return;
            }
        }
        options.add(NodeSetting.option(currentValue, missingLabelPrefix + ": " + currentValue));
    }

    private boolean transferExactToPlayerInventory(
        MinecraftClient client,
        GenericContainerScreenHandler handler,
        int sourceSlot,
        int amount
    ) {
        int chestSlots = handler.getRows() * 9;
        client.interactionManager.clickSlot(handler.syncId, sourceSlot, 0, SlotActionType.PICKUP, client.player);

        ItemStack cursorStack = handler.getCursorStack();
        if (cursorStack.isEmpty()) {
            return false;
        }

        int remaining = Math.min(amount, cursorStack.getCount());
        while (remaining > 0) {
            int targetSlot = findPlayerDestinationSlot(handler, chestSlots, handler.getCursorStack());
            if (targetSlot < 0) {
                putCursorBack(handler, client, sourceSlot);
                return false;
            }

            client.interactionManager.clickSlot(handler.syncId, targetSlot, 1, SlotActionType.PICKUP, client.player);
            remaining--;
            if (handler.getCursorStack().isEmpty() && remaining > 0) {
                return false;
            }
        }

        if (!handler.getCursorStack().isEmpty()) {
            putCursorBack(handler, client, sourceSlot);
        }

        return handler.getCursorStack().isEmpty();
    }

    private int findPlayerDestinationSlot(GenericContainerScreenHandler handler, int chestSlots, ItemStack cursorStack) {
        if (cursorStack.isEmpty()) {
            return -1;
        }

        int emptySlot = -1;
        for (int slot = chestSlots; slot < handler.slots.size(); slot++) {
            ItemStack targetStack = handler.slots.get(slot).getStack();
            if (targetStack.isEmpty()) {
                if (emptySlot < 0) {
                    emptySlot = slot;
                }
                continue;
            }

            if (ItemStack.areItemsAndComponentsEqual(targetStack, cursorStack) && targetStack.getCount() < targetStack.getMaxCount()) {
                return slot;
            }
        }

        return emptySlot;
    }

    private void putCursorBack(GenericContainerScreenHandler handler, MinecraftClient client, int sourceSlot) {
        if (!handler.getCursorStack().isEmpty()) {
            client.interactionManager.clickSlot(handler.syncId, sourceSlot, 0, SlotActionType.PICKUP, client.player);
        }
    }
}
