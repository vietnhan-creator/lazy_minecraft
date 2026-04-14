package dev.nhann.botmanager.chest;

import net.minecraft.util.math.BlockPos;

public class ChestEntry {
    private String id = "";
    private String name = "";
    private BlockPos pos = BlockPos.ORIGIN;
    private String dimension = "";
    private String worldScope = "";
    private String filterProfileId = "";
    private boolean registered = false;
    private boolean blocked = false;
    private boolean isDouble = false;
    private boolean virtual = false;
    private String type = "Chest";
    private transient long lastSeen = 0;

    public ChestEntry() {
    }

    public ChestEntry(String id, String name, BlockPos pos, String dimension, String filterProfileId) {
        this.id = id;
        this.name = name;
        this.pos = pos;
        this.dimension = dimension;
        this.filterProfileId = filterProfileId;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public String getDisplayName() {
        return name == null || name.isBlank() ? "[?]" : "[" + name + "]";
    }

    public boolean hasCustomName() {
        return name != null && !name.isBlank();
    }

    public void setName(String name) {
        this.name = name;
    }

    public BlockPos getPos() {
        return pos;
    }

    public void setPos(BlockPos pos) {
        this.pos = pos;
    }

    public String getDimension() {
        return dimension;
    }

    public void setDimension(String dimension) {
        this.dimension = dimension;
    }

    public String getWorldScope() {
        return worldScope;
    }

    public void setWorldScope(String worldScope) {
        this.worldScope = worldScope;
    }

    public String getFilterProfileId() {
        return filterProfileId;
    }

    public void setFilterProfileId(String filterProfileId) {
        this.filterProfileId = filterProfileId;
    }
    
    public boolean isRegistered() {
        return registered;
    }
    
    public void setRegistered(boolean registered) {
        this.registered = registered;
    }

    public boolean isBlocked() {
        return blocked;
    }

    public void setBlocked(boolean blocked) {
        this.blocked = blocked;
    }

    public boolean isDouble() {
        return isDouble;
    }

    public void setDouble(boolean isDouble) {
        this.isDouble = isDouble;
    }

    public long getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(long lastSeen) {
        this.lastSeen = lastSeen;
    }

    public boolean isVirtual() {
        return virtual;
    }

    public void setVirtual(boolean virtual) {
        this.virtual = virtual;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }
}
