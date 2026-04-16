package dev.nhann.botmanager.nodes;

import baritone.api.pathing.goals.GoalNear;
import dev.nhann.botmanager.chest.ChestEntry;
import dev.nhann.botmanager.chest.ChestRegistry;
import dev.nhann.botmanager.chest.FilterProfile;
import dev.nhann.botmanager.chest.FilterProfileRegistry;
import dev.nhann.botmanager.orchestrator.InputLockManager;
import dev.nhann.botmanager.runtime.navigation.NavigationHandle;
import dev.nhann.botmanager.runtime.navigation.NavigationListener;
import dev.nhann.botmanager.runtime.navigation.NavigationRequest;
import dev.nhann.botmanager.runtime.navigation.NavigationSessionState;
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
import net.minecraft.util.math.Vec3d;

public abstract class AbstractChestTransferNode extends AbstractPipelineNode {
    private static final double CHEST_INTERACTION_SAFETY_MARGIN = 0.25D;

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
    private NavigationHandle navigationHandle;
    private NavigationSessionState latestNavigationState;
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

        phase = Phase.NAVIGATING;
        setStatus(NodeStatus.RUNNING, actionLabel() + ": awaiting input lock");
    }

    @Override
    public void onTick(MinecraftClient client) {
        if (getStatus() != NodeStatus.RUNNING || client.player == null || client.interactionManager == null) {
            return;
        }
        if (!validateActiveChest(client)) {
            return;
        }

        InputLockManager lockManager = dev.nhann.botmanager.BotManagerMod.getInputLockManager();
        if (!lockManager.tryAcquire(this, InputLockManager.Priority.NORMAL)) {
            setStatus(NodeStatus.RUNNING, actionLabel() + ": awaiting input lock");
            pauseForInputLock(client);
            return;
        }
        lockManager.refresh(this);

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
        cancelNavigation();
        closeContainerScreenIfOpen(client);
        dev.nhann.botmanager.BotManagerMod.getInputLockManager().release(this);
    }

    @Override
    public void reset() {
        phase = Phase.IDLE;
        navigationHandle = null;
        latestNavigationState = null;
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
        if (navigationHandle == null) {
            startChestNavigation();
        }

        NavigationSessionState navigationState = currentNavigationState();
        if (navigationState == NavigationSessionState.REACHED) {
            cancelNavigation();
            phase = Phase.INTERACTING;
            phaseTicks = 0;
            interactionAttempts = 0;
            setStatus(NodeStatus.RUNNING, actionLabel() + ": opening container");
            return;
        }
        if (navigationState == NavigationSessionState.CALCULATING_PATH) {
            setStatus(NodeStatus.RUNNING, actionLabel() + ": calculating path");
            return;
        }
        if (navigationState == NavigationSessionState.EXECUTING) {
            setStatus(NodeStatus.RUNNING, actionLabel() + ": moving to container");
            return;
        }
        if ((navigationState == NavigationSessionState.STUCK
            || navigationState == NavigationSessionState.FAILED
            || navigationState == NavigationSessionState.CANCELLED)
            && canInteract(client, activeChest.getPos())) {
            cancelNavigation();
            phase = Phase.INTERACTING;
            phaseTicks = 0;
            interactionAttempts = 0;
            setStatus(NodeStatus.RUNNING, actionLabel() + ": opening container");
            return;
        }
        if (navigationState == NavigationSessionState.STUCK) {
            setStatus(NodeStatus.FAILURE, "Could not reach container");
            return;
        }
        if (navigationState == NavigationSessionState.FAILED) {
            setStatus(NodeStatus.FAILURE, "Navigation failed before reaching container");
            return;
        }
        if (navigationState == NavigationSessionState.INVALIDATED) {
            setStatus(NodeStatus.FAILURE, "Container became unavailable");
            return;
        }
        if (navigationState == NavigationSessionState.CANCELLED) {
            cancelNavigation();
            phaseTicks = 0;
            startChestNavigation();
            setStatus(NodeStatus.RUNNING, actionLabel() + ": reacquiring container");
        }
    }

    private void tickInteract(MinecraftClient client) {
        if (phaseTicks < 10) { // Interaction delay (0.5s)
            return;
        }

        if (!canInteract(client, activeChest.getPos())) {
            phase = Phase.NAVIGATING;
            phaseTicks = 0;
            startChestNavigation();
            setStatus(NodeStatus.RUNNING, actionLabel() + ": repositioning for container");
            return;
        }

        BlockHitResult hitResult = BlockInteractionHelper.findVisibleHitAfterFacing(client, activeChest.getPos());
        if (hitResult == null) {
            phase = Phase.NAVIGATING;
            phaseTicks = 0;
            startChestNavigation();
            setStatus(NodeStatus.RUNNING, actionLabel() + ": repositioning for container");
            return;
        }

        ActionResult result = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hitResult);
        interactionAttempts++;
        if (result == ActionResult.FAIL) {
            if (interactionAttempts >= 3) {
                phase = Phase.NAVIGATING;
                phaseTicks = 0;
                interactionAttempts = 0;
                startChestNavigation();
                setStatus(NodeStatus.RUNNING, actionLabel() + ": repositioning for container");
            } else {
                phaseTicks = 0;
                setStatus(NodeStatus.RUNNING, actionLabel() + ": retrying container open");
            }
            return;
        }

        if (result.isAccepted()) {
            client.player.swingHand(Hand.MAIN_HAND);
        }

        phase = Phase.WAITING_FOR_SCREEN;
        phaseTicks = 0;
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
            if (!canInteract(client, activeChest.getPos())) {
                phase = Phase.NAVIGATING;
                phaseTicks = 0;
                interactionAttempts = 0;
                startChestNavigation();
                setStatus(NodeStatus.RUNNING, actionLabel() + ": reacquiring container");
                return;
            }
            setStatus(NodeStatus.FAILURE, "Container screen did not open");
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
        closeContainerScreenIfOpen(client);
        setStatus(NodeStatus.SUCCESS, successDetail());
    }

    private boolean canInteract(MinecraftClient client, BlockPos pos) {
        return BlockInteractionHelper.canInteractVisibleBlock(client, pos, CHEST_INTERACTION_SAFETY_MARGIN);
    }

    private void startChestNavigation() {
        if (activeChest == null) {
            return;
        }

        cancelNavigation();
        BlockPos chestPos = activeChest.getPos();
        navigationHandle = dev.nhann.botmanager.BotManagerMod.getNavigationController().start(
            NavigationRequest.builder(this, new GoalNear(chestPos, 1), "Container transfer")
                .completionChecker(mc -> canInteract(mc, chestPos))
                .invalidationChecker(mc -> activeChest == null
                    || activeChest.isBlocked()
                    || !ChestRegistry.isEntryAvailableInCurrentWorld(activeChest, mc)
                    || !ChestRegistry.isTransferCompatible(activeChest))
                .distanceSqProvider(mc -> mc != null && mc.player != null
                    ? mc.player.getPos().squaredDistanceTo(Vec3d.ofCenter(chestPos))
                    : Double.NaN)
                .build(),
            new NavigationListener() {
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
        );
        latestNavigationState = NavigationSessionState.CALCULATING_PATH;
    }

    private NavigationSessionState currentNavigationState() {
        return navigationHandle != null ? navigationHandle.state() : latestNavigationState;
    }

    private void cancelNavigation() {
        if (navigationHandle != null) {
            dev.nhann.botmanager.BotManagerMod.getNavigationController().cancel(navigationHandle);
            navigationHandle = null;
        }
        latestNavigationState = null;
    }

    private void pauseForInputLock(MinecraftClient client) {
        cancelNavigation();
        closeContainerScreenIfOpen(client);
        pendingSlot = -1;
        pendingCount = 0;
        transferCooldown = 0;
        failedTransferAttempts = 0;
        if (phase == Phase.INTERACTING || phase == Phase.WAITING_FOR_SCREEN || phase == Phase.TRANSFERRING || phase == Phase.CLOSING) {
            phase = Phase.NAVIGATING;
            phaseTicks = 0;
            interactionAttempts = 0;
        }
    }

    private void closeContainerScreenIfOpen(MinecraftClient client) {
        if (client == null || client.player == null) {
            return;
        }
        if (client.player.currentScreenHandler instanceof GenericContainerScreenHandler) {
            client.player.closeHandledScreen();
        }
    }

    private boolean validateActiveChest(MinecraftClient client) {
        if (activeChest == null) {
            setStatus(NodeStatus.FAILURE, "Container is no longer selected");
            return false;
        }
        if (!ChestRegistry.isEntryAvailableInCurrentWorld(activeChest, client)) {
            setStatus(NodeStatus.FAILURE, "Container is no longer available in this world");
            return false;
        }
        if (activeChest.isVirtual() || !ChestRegistry.isTransferCompatible(activeChest)) {
            setStatus(NodeStatus.FAILURE, "Container type is no longer supported");
            return false;
        }
        if (activeChest.isBlocked() && phase != Phase.TRANSFERRING && phase != Phase.CLOSING) {
            setStatus(NodeStatus.FAILURE, "Container became blocked");
            return false;
        }
        return true;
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
