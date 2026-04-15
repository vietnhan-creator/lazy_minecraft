package dev.nhann.botmanager.chest;

import dev.nhann.botmanager.config.ConfigManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.EnderChestBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.block.enums.ChestType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.inventory.Inventory;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

public final class ChestRegistry {
    private static final Map<String, ChestEntry> CHESTS_BY_ID = new ConcurrentHashMap<>();
    private static final Map<String, String> CHEST_ID_BY_LOCATION = new ConcurrentHashMap<>();
    private static long lastGlobalScanTime = 0;
    private static long lastFullScanTick = 0;

    private ChestRegistry() {
    }

    public static void load(List<ChestEntry> entries) {
        CHESTS_BY_ID.clear();
        CHEST_ID_BY_LOCATION.clear();

        for (ChestEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            attach(entry);
        }
    }

    public static void clearSessionState() {
        lastGlobalScanTime = 0;
        lastFullScanTick = 0;
    }

    public static void add(ChestEntry entry) {
        if (entry == null) {
            return;
        }
        attach(entry);
        ConfigManager.markDirty();
    }

    public static void remove(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        if (detachById(id) != null) {
            ConfigManager.markDirty();
        }
    }

    public static void unregister(String id) {
        ChestEntry entry = getEntryById(id);
        if (entry != null) {
            entry.setRegistered(false);
            ConfigManager.markDirty();
        }
    }

    public static void onBlockBroken(BlockPos pos, BlockState brokenState) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) {
            return;
        }

        String worldScope = currentWorldScope(client);
        String dimension = client.world.getRegistryKey().getValue().toString();
        boolean changed = false;

        ChestEntry removedPrimary = detachAnyScopeAt(worldScope, dimension, pos);
        if (removedPrimary != null) {
            changed = true;
        }

        BlockPos attachedPos = getAttachedChestPos(pos, brokenState);
        if (attachedPos != null) {
            ChestEntry removedAttached = detachAnyScopeAt(worldScope, dimension, attachedPos);
            if (removedAttached != null) {
                changed = true;
            }

            ChestEntry preserved = choosePreservedEntry(removedPrimary, removedAttached);
            BlockEntity attachedBlockEntity = client.world.getBlockEntity(attachedPos);
            if (attachedBlockEntity != null) {
                registerBlockEntity(attachedBlockEntity);

                ChestEntry liveEntry = getEntryAt(worldScope, dimension, attachedPos);
                if (restoreEntryIdentity(preserved, liveEntry, worldScope, dimension, attachedPos)) {
                    changed = true;
                }
            } else if (preserved != null) {
                preserved.setPos(attachedPos.toImmutable());
                preserved.setDimension(dimension);
                preserved.setWorldScope(worldScope);
                attach(preserved);
                changed = true;
                changed |= updateMetadata(client, preserved);
            }
        }

        if (changed) {
            ConfigManager.markDirty();
        }
    }

    public static void rename(String id, String name) {
        ChestEntry entry = getEntryById(id);
        if (entry == null) {
            return;
        }

        entry.setName(name);
        entry.setRegistered(name != null && !name.isBlank());
        ConfigManager.markDirty();
    }

    public static ChestEntry getById(String id) {
        return getEntryById(id);
    }

    public static List<ChestEntry> getAll() {
        String worldScope = currentWorldScope(MinecraftClient.getInstance());
        return CHESTS_BY_ID.values().stream()
            .filter(entry -> scopeMatches(entry, worldScope))
            .sorted(Comparator.comparing(entry -> entry.getName() == null ? "" : entry.getName(), String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    public static boolean isEntryAvailableInCurrentWorld(ChestEntry entry, MinecraftClient client) {
        if (entry == null || client == null || client.world == null) {
            return false;
        }

        String currentDimension = client.world.getRegistryKey().getValue().toString();
        return scopeMatches(entry, currentWorldScope(client)) && currentDimension.equals(entry.getDimension());
    }

    public static boolean isTransferCompatible(ChestEntry entry) {
        if (entry == null) {
            return false;
        }
        return "Chest".equals(entry.getType()) || "Barrel".equals(entry.getType());
    }

    public static List<ChestEntry> getNearby(BlockPos pos, int radius) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) {
            return List.of();
        }

        String worldScope = currentWorldScope(client);
        String dimension = client.world.getRegistryKey().getValue().toString();
        int radiusSq = radius * radius;

        return CHESTS_BY_ID.values().stream()
            .filter(entry -> scopeMatches(entry, worldScope))
            .filter(entry -> dimension.equals(entry.getDimension()))
            .filter(entry -> entry.getPos().getSquaredDistance(pos) <= radiusSq)
            .filter(entry -> !entry.isBlocked())
            .filter(entry -> entry.isRegistered() || entry.hasCustomName())
            .sorted(Comparator.comparingDouble(entry -> entry.getPos().getSquaredDistance(pos)))
            .toList();
    }

    public static void registerBlockEntity(BlockEntity blockEntity) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null || blockEntity == null) {
            return;
        }

        BlockPos pos = blockEntity.getPos().toImmutable();
        String dimension = client.world.getRegistryKey().getValue().toString();
        String worldScope = currentWorldScope(client);

        String type = "Unknown";
        boolean isVirtual = false;
        boolean isValid = false;

        if (blockEntity instanceof ChestBlockEntity) {
            type = "Chest";
            isValid = true;
            BlockState state = client.world.getBlockState(pos);
            if (state.contains(ChestBlock.CHEST_TYPE) && state.get(ChestBlock.CHEST_TYPE) == ChestType.RIGHT) {
                normalizeRightChestHalf(client, worldScope, dimension, pos, state);
                return;
            }
        } else if (blockEntity instanceof BarrelBlockEntity) {
            type = "Barrel";
            isValid = true;
        } else if (blockEntity instanceof EnderChestBlockEntity) {
            type = "Ender Chest";
            isValid = true;
            isVirtual = true;
        } else if (blockEntity instanceof ShulkerBoxBlockEntity) {
            type = "Shulker Box";
            isValid = true;
        } else if (blockEntity instanceof Inventory) {
            type = blockEntity.getCachedState().getBlock().getName().getString();
            isValid = true;
        }

        if (!isValid) {
            return;
        }

        String key = locationKey(worldScope, dimension, pos);
        boolean changed = false;

        String existingId = CHEST_ID_BY_LOCATION.get(key);
        ChestEntry entry = getEntryById(existingId);

        if (entry == null && !worldScope.isBlank()) {
            String legacyKey = locationKey("", dimension, pos);
            String legacyId = CHEST_ID_BY_LOCATION.get(legacyKey);
            ChestEntry legacyEntry = getEntryById(legacyId);
            if (legacyEntry != null) {
                CHEST_ID_BY_LOCATION.remove(legacyKey);
                legacyEntry.setWorldScope(worldScope);
                CHEST_ID_BY_LOCATION.put(key, legacyEntry.getId());
                entry = legacyEntry;
                changed = true;
            }
        }

        if (entry != null && !type.equals(entry.getType())) {
            detachById(entry.getId());
            entry = null;
            changed = true;
        }

        if (entry == null) {
            long count = CHESTS_BY_ID.values().stream().filter(ChestEntry::isRegistered).count();
            String defaultName = "Container " + (count + 1);
            entry = new ChestEntry(
                UUID.randomUUID().toString(),
                defaultName,
                pos,
                dimension,
                FilterProfileRegistry.ALL_ITEMS_PROFILE_ID
            );
            entry.setRegistered(false);
            entry.setWorldScope(worldScope);
            attach(entry);
            changed = true;
        } else if (!worldScope.equals(entry.getWorldScope()) || !dimension.equals(entry.getDimension()) || !pos.equals(entry.getPos())) {
            CHEST_ID_BY_LOCATION.remove(locationKey(entry.getWorldScope(), entry.getDimension(), entry.getPos()));
            entry.setWorldScope(worldScope);
            entry.setDimension(dimension);
            entry.setPos(pos);
            CHEST_ID_BY_LOCATION.put(key, entry.getId());
            changed = true;
        }

        if (!type.equals(entry.getType())) {
            entry.setType(type);
            changed = true;
        }
        if (entry.isVirtual() != isVirtual) {
            entry.setVirtual(isVirtual);
            changed = true;
        }
        changed |= updateMetadata(client, entry);

        if (changed) {
            ConfigManager.markDirty();
        }
    }

    private static boolean updateMetadata(MinecraftClient client, ChestEntry entry) {
        if (client.world == null) {
            return false;
        }

        boolean changed = false;
        entry.setLastSeen(client.world.getTime());

        BlockPos above = entry.getPos().up();
        boolean needsAir = entry.getType().equals("Chest") || entry.getType().equals("Ender Chest") || entry.getType().equals("Shulker Box");
        boolean blocked = needsAir && client.world.getBlockState(above).isSolidBlock(client.world, above);
        if (entry.isBlocked() != blocked) {
            entry.setBlocked(blocked);
            changed = true;
        }

        boolean isDouble = false;
        if (entry.getType().equals("Chest")) {
            BlockState state = client.world.getBlockState(entry.getPos());
            if (state.getBlock() instanceof ChestBlock && state.contains(ChestBlock.CHEST_TYPE)) {
                isDouble = state.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE;
            }
        }
        if (entry.isDouble() != isDouble) {
            entry.setDouble(isDouble);
            changed = true;
        }

        return changed;
    }

    public static void scanNearby(MinecraftClient client) {
        if (client.world == null || client.player == null) {
            return;
        }

        if (client.world.getTime() - lastFullScanTick < 10) {
            return;
        }
        lastFullScanTick = client.world.getTime();

        String dimension = client.world.getRegistryKey().getValue().toString();
        String worldScope = currentWorldScope(client);
        BlockPos origin = client.player.getBlockPos();
        int radius = ConfigManager.getScanRadius();
        int chunkRadius = (radius >> 4) + 1;

        int centerCX = origin.getX() >> 4;
        int centerCZ = origin.getZ() >> 4;

        for (int x = -chunkRadius; x <= chunkRadius; x++) {
            for (int z = -chunkRadius; z <= chunkRadius; z++) {
                int chunkX = centerCX + x;
                int chunkZ = centerCZ + z;
                if (!client.world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }
                net.minecraft.world.chunk.WorldChunk chunk = client.world.getChunk(chunkX, chunkZ);
                if (chunk != null) {
                    for (BlockEntity be : chunk.getBlockEntities().values()) {
                        if (be.getPos().getSquaredDistance(origin) <= radius * radius) {
                            registerBlockEntity(be);
                        }
                    }
                }
            }
        }

        if (client.world.getTime() - lastGlobalScanTime > 20) {
            lastGlobalScanTime = client.world.getTime();
            List<String> toRemove = new ArrayList<>();
            for (ChestEntry entry : CHESTS_BY_ID.values()) {
                if (scopeMatches(entry, worldScope)
                    && entry.getDimension().equals(dimension)
                    && origin.getSquaredDistance(entry.getPos()) < radius * radius) {
                    if (client.world.isChunkLoaded(entry.getPos().getX() >> 4, entry.getPos().getZ() >> 4)) {
                        if (client.world.getBlockState(entry.getPos()).isAir() || client.world.getBlockEntity(entry.getPos()) == null) {
                            toRemove.add(entry.getId());
                        }
                    }
                }
            }
            for (String id : toRemove) {
                remove(id);
            }
        }
    }

    public static List<ChestEntry> snapshot() {
        return new ArrayList<>(CHESTS_BY_ID.values());
    }

    private static void normalizeRightChestHalf(MinecraftClient client, String worldScope, String dimension, BlockPos rightPos, BlockState rightState) {
        Direction facing = rightState.get(ChestBlock.FACING);
        BlockPos canonicalPos = rightPos.offset(facing.rotateYCounterclockwise()).toImmutable();

        ChestEntry staleRightEntry = detachAnyScopeAt(worldScope, dimension, rightPos);
        ChestEntry canonicalEntry = getEntryAt(worldScope, dimension, canonicalPos);
        boolean changed = staleRightEntry != null;

        if (canonicalEntry == null && staleRightEntry != null) {
            staleRightEntry.setPos(canonicalPos);
            staleRightEntry.setDimension(dimension);
            staleRightEntry.setWorldScope(worldScope);
            staleRightEntry.setType("Chest");
            staleRightEntry.setVirtual(false);
            attach(staleRightEntry);
            changed = true;
            changed |= updateMetadata(client, staleRightEntry);
        } else if (canonicalEntry != null && copyUserMetadata(canonicalEntry, staleRightEntry)) {
            changed = true;
        }

        if (changed) {
            ConfigManager.markDirty();
        }
    }

    private static boolean scopeMatches(ChestEntry entry, String worldScope) {
        if (worldScope == null || worldScope.isBlank()) {
            return true;
        }
        return worldScope.equals(normalizeWorldScope(entry.getWorldScope()));
    }

    private static String currentWorldScope(MinecraftClient client) {
        if (client == null) {
            return "";
        }
        if (client.getServer() != null && !client.getServer().isRemote()) {
            return "singleplayer:" + client.getServer().getSaveProperties().getLevelName();
        }
        if (client.getCurrentServerEntry() != null && client.getCurrentServerEntry().address != null) {
            return "multiplayer:" + client.getCurrentServerEntry().address.toLowerCase(Locale.ROOT);
        }
        return "";
    }

    private static String normalizeWorldScope(String worldScope) {
        return worldScope != null ? worldScope : "";
    }

    private static ChestEntry getEntryById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return CHESTS_BY_ID.get(id);
    }

    private static ChestEntry getEntryAt(String worldScope, String dimension, BlockPos pos) {
        ChestEntry entry = getEntryById(CHEST_ID_BY_LOCATION.get(locationKey(worldScope, dimension, pos)));
        if (entry == null && !normalizeWorldScope(worldScope).isBlank()) {
            entry = getEntryById(CHEST_ID_BY_LOCATION.get(locationKey("", dimension, pos)));
        }
        return entry;
    }

    private static void prepareEntry(ChestEntry entry) {
        if (entry.getId() == null || entry.getId().isBlank()) {
            entry.setId(UUID.randomUUID().toString());
        }
        if (entry.getPos() == null) {
            entry.setPos(BlockPos.ORIGIN);
        }
        if (entry.getDimension() == null) {
            entry.setDimension("");
        }
        if (entry.getWorldScope() == null) {
            entry.setWorldScope("");
        }
        if (entry.getName() == null) {
            entry.setName("");
        }
        if (entry.getFilterProfileId() == null || entry.getFilterProfileId().isBlank()) {
            entry.setFilterProfileId(FilterProfileRegistry.ALL_ITEMS_PROFILE_ID);
        }
        if (entry.getType() == null || entry.getType().isBlank()) {
            entry.setType("Chest");
        }
    }

    private static void attach(ChestEntry entry) {
        prepareEntry(entry);
        CHESTS_BY_ID.put(entry.getId(), entry);
        CHEST_ID_BY_LOCATION.put(locationKey(entry.getWorldScope(), entry.getDimension(), entry.getPos()), entry.getId());
    }

    private static ChestEntry detachAnyScopeAt(String worldScope, String dimension, BlockPos pos) {
        ChestEntry entry = detachAt(worldScope, dimension, pos);
        if (entry == null && !normalizeWorldScope(worldScope).isBlank()) {
            entry = detachAt("", dimension, pos);
        }
        return entry;
    }

    private static ChestEntry detachAt(String worldScope, String dimension, BlockPos pos) {
        return detachById(CHEST_ID_BY_LOCATION.get(locationKey(worldScope, dimension, pos)));
    }

    private static ChestEntry detachById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }

        ChestEntry removed = CHESTS_BY_ID.remove(id);
        if (removed != null) {
            CHEST_ID_BY_LOCATION.remove(locationKey(removed.getWorldScope(), removed.getDimension(), removed.getPos()));
        }
        return removed;
    }

    private static BlockPos getAttachedChestPos(BlockPos pos, BlockState state) {
        if (state == null || !(state.getBlock() instanceof ChestBlock) || !state.contains(ChestBlock.CHEST_TYPE)) {
            return null;
        }

        ChestType chestType = state.get(ChestBlock.CHEST_TYPE);
        if (chestType == ChestType.SINGLE) {
            return null;
        }

        Direction facing = state.get(ChestBlock.FACING);
        Direction attachedDirection = chestType == ChestType.LEFT
            ? facing.rotateYClockwise()
            : facing.rotateYCounterclockwise();
        return pos.offset(attachedDirection).toImmutable();
    }

    private static ChestEntry choosePreservedEntry(ChestEntry primary, ChestEntry secondary) {
        if (primary == null) {
            return secondary;
        }
        if (secondary == null) {
            return primary;
        }
        return metadataScore(primary) >= metadataScore(secondary) ? primary : secondary;
    }

    private static int metadataScore(ChestEntry entry) {
        int score = 0;
        if (entry.isRegistered()) {
            score += 4;
        }
        if (entry.hasCustomName()) {
            score += 2;
        }
        if (!Objects.equals(entry.getFilterProfileId(), FilterProfileRegistry.ALL_ITEMS_PROFILE_ID)) {
            score += 1;
        }
        return score;
    }

    private static boolean restoreEntryIdentity(ChestEntry preserved, ChestEntry liveEntry, String worldScope, String dimension, BlockPos pos) {
        if (preserved == null || liveEntry == null || preserved == liveEntry) {
            return false;
        }
        if (preserved.getId().equals(liveEntry.getId())) {
            return false;
        }

        detachById(liveEntry.getId());
        preserved.setPos(pos.toImmutable());
        preserved.setDimension(dimension);
        preserved.setWorldScope(worldScope);
        preserved.setType(liveEntry.getType());
        preserved.setVirtual(liveEntry.isVirtual());
        preserved.setBlocked(liveEntry.isBlocked());
        preserved.setDouble(liveEntry.isDouble());
        preserved.setLastSeen(liveEntry.getLastSeen());
        attach(preserved);
        return true;
    }

    private static boolean copyUserMetadata(ChestEntry target, ChestEntry source) {
        if (target == null || source == null || target == source) {
            return false;
        }

        boolean changed = false;
        if (!target.isRegistered() && source.isRegistered()) {
            target.setRegistered(true);
            changed = true;
        }
        if (!target.hasCustomName() && source.hasCustomName()) {
            target.setName(source.getName());
            changed = true;
        }

        boolean sourceHasCustomFilter = source.getFilterProfileId() != null
            && !source.getFilterProfileId().isBlank()
            && !Objects.equals(source.getFilterProfileId(), FilterProfileRegistry.ALL_ITEMS_PROFILE_ID);
        boolean targetHasCustomFilter = target.getFilterProfileId() != null
            && !target.getFilterProfileId().isBlank()
            && !Objects.equals(target.getFilterProfileId(), FilterProfileRegistry.ALL_ITEMS_PROFILE_ID);
        if (!targetHasCustomFilter && sourceHasCustomFilter) {
            target.setFilterProfileId(source.getFilterProfileId());
            changed = true;
        }
        return changed;
    }

    private static String locationKey(String worldScope, String dimension, BlockPos pos) {
        return normalizeWorldScope(worldScope) + "|" + dimension + "|" + pos.getX() + "|" + pos.getY() + "|" + pos.getZ();
    }
}
