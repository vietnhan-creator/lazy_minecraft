package dev.nhann.botmanager.nodes;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.util.Hand;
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
    icon = "⛏",
    category = "Mining"
)
public class AutoMineNode extends AbstractPipelineNode {
    private static final int BLOCKED_TARGET_TIMEOUT_TICKS = 40;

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
    private BlockPos currentTargetPos = null;
    private boolean originalChatControl;
    private boolean originalRenderPath;
    private boolean originalEchoCommands;
    private boolean originalAllowBreak;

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
        itemCountAtStart = countTargetItems(client);
        lastTrackedItemCount = itemCountAtStart;

        // Backup and silence Baritone
        var settings = BaritoneAPI.getSettings();
        originalChatControl = settings.chatControl.value;
        originalRenderPath = settings.renderPath.value;
        originalEchoCommands = settings.echoCommands.value;
        originalAllowBreak = settings.allowBreak.value;

        settings.chatControl.value = false;
        settings.renderPath.value = true;
        settings.echoCommands.value = false;
        settings.allowBreak.value = true;

        if (mode == MineMode.AUTO_SEARCH) {
            startMining(client);
        } else {
            boolean near = false;
            if (client.player != null) {
                double dx = client.player.getX() - targetX;
                double dy = client.player.getY() - targetY;
                double dz = client.player.getZ() - targetZ;
                double distSq = dx * dx + dy * dy + dz * dz;
                if (distSq < 2.25) near = true; // 1.5 blocks
            }

            if (mode == MineMode.DIRECTIONAL && (near || (targetX == 0 && targetY == 0 && targetZ == 0))) {
                startMining(client);
            } else {
                internalState = State.TRAVELING;
                internalStateTicks = 0;
                BlockPos targetPos = new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ));
                
                if (mode == MineMode.DIRECTIONAL) {
                    // Exact block goal for tunnel alignment
                    BaritoneAPI.getProvider().getPrimaryBaritone()
                        .getCustomGoalProcess()
                        .setGoalAndPath(new GoalBlock(targetPos));
                } else {
                    // Navigation range 3 for reachability
                    double radius = 3.0;
                    BaritoneAPI.getProvider().getPrimaryBaritone()
                        .getCustomGoalProcess()
                        .setGoalAndPath(new GoalNear(targetPos, (int)radius));
                }
            }
        }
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
        if (internalState != State.IDLE && internalState != State.SUCCESS && internalState != State.FAILURE) {
            dev.nhann.botmanager.orchestrator.InputLockManager lockManager = dev.nhann.botmanager.BotManagerMod.getInputLockManager();
            if (!lockManager.tryAcquire(this, dev.nhann.botmanager.orchestrator.InputLockManager.Priority.NORMAL)) {
                setStatus(NodeStatus.RUNNING, "Paused: Awaiting Input Lock...");
                // Ensure we stop attacking if we lost the lock
                if (client.options != null) client.options.attackKey.setPressed(false);
                return;
            }
            lockManager.refresh(this);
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
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
        setStatus(status, logMsg);
        if (client.player != null && actionbarMsg != null) {
            client.player.sendMessage(net.minecraft.text.Text.literal(actionbarMsg), true);
        }
        internalState = status == NodeStatus.SUCCESS ? State.SUCCESS : State.FAILURE;
        restoreBaritoneSettings();
    }

    private void tickTraveling(MinecraftClient client) {
        boolean stillPathing = BaritoneAPI.getProvider().getPrimaryBaritone()
            .getPathingBehavior().isPathing();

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
    }

    private void tickMining(MinecraftClient client) {
        if (client.player == null) return;

        int trackedItemCount = countTargetItems(client);
        if (mode == MineMode.AUTO_SEARCH) {
            reportAutoSearchProgress(trackedItemCount);
        }

        // Rotation Locking
        if (mode == MineMode.SPECIFIC_BLOCK || mode == MineMode.DIRECTIONAL) {
            float targetYaw, targetPitch;
            if (mode == MineMode.SPECIFIC_BLOCK) {
                Vec3d targetVec = Vec3d.ofCenter(new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ)));
                double dx = targetVec.x - client.player.getX();
                double dy = targetVec.y - client.player.getEyeY();
                double dz = targetVec.z - client.player.getZ();
                double dist = Math.sqrt(dx * dx + dz * dz);
                targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                targetPitch = (float) Math.toDegrees(Math.atan2(-dy, dist));
            } else {
                targetYaw = (float) mineYaw;
                targetPitch = (float) minePitch;
            }

            client.player.setYaw(targetYaw);
            client.player.setPitch(targetPitch);

            // Use reflection for prevYaw/prevPitch as they are often protected
            try {
                java.lang.reflect.Field fYaw = net.minecraft.entity.Entity.class.getDeclaredField("prevYaw");
                java.lang.reflect.Field fPitch = net.minecraft.entity.Entity.class.getDeclaredField("prevPitch");
                fYaw.setAccessible(true);
                fPitch.setAccessible(true);
                fYaw.setFloat(client.player, targetYaw);
                fPitch.setFloat(client.player, targetPitch);
            } catch (Exception e) {
                // Fallback: just hope setYaw is enough
            }
        }

        if (stopCondition == StopCondition.TARGET_COUNT && mode == MineMode.AUTO_SEARCH) {
            int gained = trackedItemCount - itemCountAtStart;
            int actualTarget = targetValue * (targetUnit == TargetUnit.STACK ? getMaxStackSize() : 1);
            if (gained >= actualTarget) {
                stopWithStatus(client, NodeStatus.SUCCESS, "Target reached", "✅ Target reached: " + gained);
                return;
            }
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
                miningReturnPos = client.player.getPos();
                currentTargetItem = item;
                lastTotalItemCount = countAllItems(client);
                collectionTicks = 0;
                internalState = State.COLLECTING;
                internalStateTicks = 0;
                BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(item.getBlockPos(), 0));
                setStatus(NodeStatus.RUNNING, "Collecting item...");
                return;
            }
        }

        if (elapsedTicks % 10 == 0 && client.player != null) {
            String msg = switch (mode) {
                case AUTO_SEARCH -> "Mining: " + describeTargetBlock();
                case SPECIFIC_BLOCK -> String.format("Targeted: %.1f, %.1f, %.1f", targetX, targetY, targetZ);
                case DIRECTIONAL -> String.format("Directional: %.1f°", mineYaw);
            };
            client.player.sendMessage(net.minecraft.text.Text.literal(msg), true);
        }
    }

    private void performForceMine(MinecraftClient client) {
        if (client.player == null || client.world == null) return;

        BlockPos targetPos = null;
        if (mode == MineMode.SPECIFIC_BLOCK) {
            targetPos = new BlockPos(MathHelper.floor(targetX), MathHelper.floor(targetY), MathHelper.floor(targetZ));
        } else {
            // Raycast in front first
            Vec3d start = client.player.getEyePos();
            Vec3d end = start.add(client.player.getRotationVec(1.0f).multiply(4.5));
            BlockHitResult hit = client.world.raycast(new RaycastContext(start, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, client.player));
            
            if (hit.getType() == HitResult.Type.BLOCK) {
                targetPos = hit.getBlockPos();
            } else {
                // Search for tunnel blocks if direct raycast misses
                BlockPos playerPos = client.player.getBlockPos();
                // Direction.fromHorizontal might be missing or named differently in 1.21.8
                int horizontalDir = net.minecraft.util.math.MathHelper.floor((double) (client.player.getYaw() * 4.0F / 360.0F) + 0.5D) & 3;
                net.minecraft.util.math.Direction dir = switch(horizontalDir) {
                    case 0 -> net.minecraft.util.math.Direction.SOUTH;
                    case 1 -> net.minecraft.util.math.Direction.WEST;
                    case 2 -> net.minecraft.util.math.Direction.NORTH;
                    case 3 -> net.minecraft.util.math.Direction.EAST;
                    default -> net.minecraft.util.math.Direction.NORTH;
                };
                
                // Check head level, feet level, and one block further
                BlockPos[] candidates = {
                    playerPos.offset(dir).up(),   // Head level
                    playerPos.offset(dir),        // Feet level
                    playerPos.offset(dir, 2).up(),// Reach further
                    playerPos.offset(dir, 2)
                };

                for (BlockPos pos : candidates) {
                    BlockState s = client.world.getBlockState(pos);
                    if (!s.isAir() && s.getHardness(client.world, pos) >= 0) {
                        targetPos = pos;
                        break;
                    }
                }
            }
        }

        if (targetPos == null) {
            handleNoMineTarget(client);
            return;
        }
        
        BlockState state = client.world.getBlockState(targetPos);
        if (state.isAir()) {
            // Stats trigger: If this was our current target and it just turned to Air, count it
            if (targetPos.equals(currentTargetPos)) {
                dev.nhann.botmanager.BotManagerMod.getOrchestrator().onBlockMined();
                lastManualBreakTick = elapsedTicks;
                currentTargetPos = null; // Mark target as "fulfilled"
            }

            if (mode == MineMode.SPECIFIC_BLOCK) {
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

        // Block found! Update last found marker
        lastBlockFoundTick = elapsedTicks;
        manualNoBlockTicks = 0;
        blockedTargetTicks = 0;

        // Visibility check (Safety) - ONLY if block is present
        if (mode == MineMode.SPECIFIC_BLOCK && !isBlockVisible(client, targetPos)) {
            blockedTargetTicks++;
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
        
        client.interactionManager.updateBlockBreakingProgress(targetPos, net.minecraft.util.math.Direction.UP);
        client.player.swingHand(Hand.MAIN_HAND);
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
        internalState = State.MINING;
        internalStateTicks = 0;
        lastBlockFoundTick = elapsedTicks; // Reset timeout starting now
        manualNoBlockTicks = 0;
        blockedTargetTicks = 0;
        collectionTicks = 0;
        miningReturnPos = null;
        currentTargetItem = null;

        if (miningStartedTick == -1) {
            miningStartedTick = elapsedTicks;
        }

        setStatus(NodeStatus.RUNNING, "Mining...");
        
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();

        if (mode == MineMode.AUTO_SEARCH) {
            Block block = resolveTargetBlock();
            if (block == null) {
                stopWithStatus(client, NodeStatus.FAILURE, "Unknown target block: " + targetBlockId, "Invalid target block");
                return;
            }
            BaritoneAPI.getProvider().getPrimaryBaritone()
                .getMineProcess().mine(block);
        }
    }

    @Override
    public void onStop(MinecraftClient client) {
        BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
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
    }

    @Override
    public void reset() {
        internalState = State.IDLE;
        setStatus(NodeStatus.IDLE, "Idle");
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
        currentTargetPos = null;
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
        
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        
        if (collectionTicks > 200) { // 10s total state timeout
            startReturning(client);
            return;
        }

        if (currentTargetItem == null || !currentTargetItem.isAlive()) {
            if (countAllItems(client) > lastTotalItemCount) {
                ItemEntity next = findNearestItem(client, collectionRange);
                if (next != null) {
                    currentTargetItem = next;
                    lastTotalItemCount = countAllItems(client);
                    collectionTicks = 0;
                    baritone.getCustomGoalProcess().setGoalAndPath(new GoalNear(next.getBlockPos(), 0));
                    return;
                }
            }
            startReturning(client);
            return;
        }

        // Proximity check: If very close, just wait for pickup (Don't spam Baritone)
        double distToItem = client.player.getPos().distanceTo(currentTargetItem.getPos());
        if (distToItem < 1.2) {
            if (collectionTicks > 30) startReturning(client); // Give 1.5s to pickup naturally
            return;
        }

        // Calculation timeout: If we've been in this state for a while and aren't moving, bail
        boolean isPathing = baritone.getPathingBehavior().isPathing();
        if (!isPathing && collectionTicks > 60) { // If no path found/moving after 3s
            client.player.sendMessage(net.minecraft.text.Text.literal("❌ Pathing too slow/failed"), true);
            startReturning(client);
            return;
        }

        // Live tracking: Update goal only every 40 ticks (2s) to prevent Baritone spam
        if (elapsedTicks % 40 == 0) {
            Vec3d itemPos = currentTargetItem.getPos();
            var currentGoal = baritone.getCustomGoalProcess().getGoal();
            if (currentGoal instanceof GoalNear gn) {
                double distSq = itemPos.squaredDistanceTo(gn.getGoalPos().getX() + 0.5, gn.getGoalPos().getY(), gn.getGoalPos().getZ() + 0.5);
                if (distSq > 0.25) {
                    baritone.getCustomGoalProcess().setGoalAndPath(new GoalNear(new BlockPos(MathHelper.floor(itemPos.x), MathHelper.floor(itemPos.y), MathHelper.floor(itemPos.z)), 0));
                }
            }
        }
    }

    private void tickReturning(MinecraftClient client) {
        if (miningReturnPos == null) {
            startMining(client);
            return;
        }

        double distSq = client.player.getPos().squaredDistanceTo(miningReturnPos);
        if (distSq < 0.25 || !BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().isPathing()) {
            startMining(client);
            return;
        }
    }

    private void startReturning(MinecraftClient client) {
        internalState = State.RETURNING;
        internalStateTicks = 0;
        if (miningReturnPos != null) {
            BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(new BlockPos(MathHelper.floor(miningReturnPos.x), MathHelper.floor(miningReturnPos.y), MathHelper.floor(miningReturnPos.z)), 0));
        } else {
            startMining(client);
        }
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

    private boolean isBlockVisible(MinecraftClient client, BlockPos pos) {
        if (client.player == null || client.world == null) return false;
        Vec3d eyePos = client.player.getEyePos();
        Vec3d center = Vec3d.ofCenter(pos);
        
        // Try 7 points: center, and centers of 6 faces (slightly offset inward to avoid edge artifacts)
        double offset = 0.45;
        Vec3d[] points = {
            center,
            center.add(0, offset, 0),  // Top
            center.add(0, -offset, 0), // Bottom
            center.add(offset, 0, 0),  // East
            center.add(-offset, 0, 0), // West
            center.add(0, 0, offset),  // South
            center.add(0, 0, -offset)  // North
        };

        for (Vec3d point : points) {
            if (checkPointVisibility(client, eyePos, point, pos)) {
                return true;
            }
        }
        return false;
    }

    private boolean checkPointVisibility(MinecraftClient client, Vec3d start, Vec3d end, BlockPos target) {
        BlockHitResult hit = client.world.raycast(new RaycastContext(
            start, end,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            client.player
        ));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target);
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
        settings.add(new NodeSetting("mode", "Mode", NodeSetting.Kind.ENUM, "Mining mode", mode.name(), List.of("AUTO_SEARCH", "SPECIFIC_BLOCK", "DIRECTIONAL")));
        settings.add(new NodeSetting("autoTool", "Auto Tool", NodeSetting.Kind.BOOLEAN, "Auto-swap tools", autoTool, List.of()));

        if (mode == MineMode.AUTO_SEARCH) {
            settings.add(new NodeSetting("targetBlockId", "Target Block", NodeSetting.Kind.BLOCK_PICKER, "Choose block to mine", targetBlockId, List.of()));
        } else {
            settings.add(new NodeSetting("targetX", mode == MineMode.DIRECTIONAL ? "Start X" : "Target X", NodeSetting.Kind.DOUBLE, "", targetX, List.of()));
            settings.add(new NodeSetting("targetY", mode == MineMode.DIRECTIONAL ? "Start Y" : "Target Y", NodeSetting.Kind.DOUBLE, "", targetY, List.of()));
            settings.add(new NodeSetting("targetZ", mode == MineMode.DIRECTIONAL ? "Start Z" : "Target Z", NodeSetting.Kind.DOUBLE, "", targetZ, List.of()));
            settings.add(new NodeSetting("SET_POS", "Select My Pos", NodeSetting.Kind.ACTION, "", "SET", List.of()));
            if (mode == MineMode.SPECIFIC_BLOCK) {
                settings.add(new NodeSetting("SET_TARGET", "Select Target", NodeSetting.Kind.ACTION, "", "SET", List.of()));
                settings.add(new NodeSetting("continuousMining", "Continuous (OneBlock)", NodeSetting.Kind.BOOLEAN, "Keep mining if block reappears", continuousMining, List.of()));
                if (continuousMining) {
                    settings.add(new NodeSetting("noBlockTimeout", "Idle Stop Timeout", NodeSetting.Kind.INTEGER, "Seconds without block", noBlockTimeout, List.of()));
                }
            }
            
            settings.add(new NodeSetting("collectItems", "Collect Items", NodeSetting.Kind.BOOLEAN, "Auto-pickup nearby drops", collectItems, List.of()));
            if (collectItems) {
                settings.add(new NodeSetting("collectionRange", "Collection Range", NodeSetting.Kind.INTEGER, "Blocks", collectionRange, List.of()));
            }
            if (mode == MineMode.DIRECTIONAL) {
                settings.add(new NodeSetting("noBlockTimeout", "Idle Stop Timeout", NodeSetting.Kind.INTEGER, "Seconds without a block ahead", noBlockTimeout, List.of()));
                settings.add(new NodeSetting("mineYaw", "Yaw", NodeSetting.Kind.DOUBLE, "Degrees", mineYaw, List.of()));
                settings.add(new NodeSetting("minePitch", "Pitch", NodeSetting.Kind.DOUBLE, "Degrees", minePitch, List.of()));
                settings.add(new NodeSetting("SET_YAW", "Set to Current Rotation", NodeSetting.Kind.ACTION, "", "SET", List.of()));
            }
        }

        List<String> stopOptions = new ArrayList<>(List.of("TIMEOUT", "INVENTORY_FULL"));
        if (mode == MineMode.AUTO_SEARCH) {
            stopOptions.add(0, "TARGET_COUNT");
        }

        settings.add(new NodeSetting("stopCondition", "Stop Condition", NodeSetting.Kind.ENUM, "Overall stop logic", stopCondition.name(), stopOptions));
        
        if (stopCondition == StopCondition.TARGET_COUNT && mode == MineMode.AUTO_SEARCH) {
            settings.add(new NodeSetting("targetValue", "Target", NodeSetting.Kind.INTEGER, "Count", targetValue, List.of()));
            settings.add(new NodeSetting("targetUnit", "Unit", NodeSetting.Kind.ENUM, "Unit", targetUnit.name(), List.of("ITEM", "STACK")));
        } else if (stopCondition == StopCondition.TIMEOUT) {
            settings.add(new NodeSetting("timeoutValue", "Max Activity Time", NodeSetting.Kind.INTEGER, "Work limit", timeoutValue, List.of()));
            settings.add(new NodeSetting("timeUnit", "Time Unit", NodeSetting.Kind.ENUM, "Unit", timeUnit.name(), List.of("MINUTES", "SECONDS")));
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
            case TRAVELING, MINING, COLLECTING, RETURNING -> NodeStatus.RUNNING;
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
