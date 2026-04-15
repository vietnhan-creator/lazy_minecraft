package dev.nhann.botmanager.config;

import dev.nhann.botmanager.chest.ChestEntry;
import dev.nhann.botmanager.chest.FilterProfile;
import java.util.ArrayList;
import java.util.List;

public class BotManagerConfig {
    private int formatVersion = 1;
    private int scanRadius = 15;
    private boolean skipFailedNodes;
    private List<ChestEntry> chests = new ArrayList<>();
    private List<FilterProfile> filterProfiles = new ArrayList<>();
    private List<PipelineStepConfig> pipeline = new ArrayList<>();
    private List<PipelineConnectionConfig> pipelineConnections = new ArrayList<>();
    private List<PipelineProfile> pipelineProfiles = new ArrayList<>();
    private String activePipelineProfileId = "";
    private boolean showChestNametags = true;
    private int nametagRange = 20;
    private int openGuiKeyCode = 344; // Default Right Shift
    private int togglePipelineKeyCode = 295; // Default F6
    private int scanChestsKeyCode = 296; // Default F7
    
    // Auto Eat Settings
    private boolean autoEat = true;
    private AutoEatMode autoEatMode = AutoEatMode.EFFICIENT;
    private int hungerThreshold = 14;
    private int hpThreshold = 12;

    // Legacy fields (Retained for config migration safety)
    private boolean maintainFullHealth = false;
    private int emergencyHpThreshold = 15;
    private String foodPriority = "LOW_SATURATION";

    public enum AutoEatMode {
        EFFICIENT("Efficient"),
        THRESHOLD("Hunger Threshold"),
        HP_BASED("Health Threshold");

        private final String label;

        AutoEatMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    public int getFormatVersion() {
        return formatVersion;
    }

    public void setFormatVersion(int formatVersion) {
        this.formatVersion = formatVersion;
    }

    public int getScanRadius() {
        return scanRadius;
    }

    public void setScanRadius(int scanRadius) {
        this.scanRadius = scanRadius;
    }

    public boolean isSkipFailedNodes() {
        return skipFailedNodes;
    }

    public void setSkipFailedNodes(boolean skipFailedNodes) {
        this.skipFailedNodes = skipFailedNodes;
    }

    public List<ChestEntry> getChests() {
        return chests;
    }

    public void setChests(List<ChestEntry> chests) {
        this.chests = chests;
    }

    public List<FilterProfile> getFilterProfiles() {
        return filterProfiles;
    }

    public void setFilterProfiles(List<FilterProfile> filterProfiles) {
        this.filterProfiles = filterProfiles;
    }

    public List<PipelineStepConfig> getPipeline() {
        return pipeline;
    }

    public void setPipeline(List<PipelineStepConfig> pipeline) {
        this.pipeline = pipeline != null ? pipeline : new ArrayList<>();
    }

    public List<PipelineConnectionConfig> getPipelineConnections() {
        return pipelineConnections;
    }

    public void setPipelineConnections(List<PipelineConnectionConfig> pipelineConnections) {
        this.pipelineConnections = pipelineConnections != null ? pipelineConnections : new ArrayList<>();
    }

    public List<PipelineProfile> getPipelineProfiles() {
        return pipelineProfiles != null ? pipelineProfiles : new ArrayList<>();
    }

    public void setPipelineProfiles(List<PipelineProfile> pipelineProfiles) {
        this.pipelineProfiles = pipelineProfiles != null ? pipelineProfiles : new ArrayList<>();
    }

    public String getActivePipelineProfileId() {
        return activePipelineProfileId;
    }

    public void setActivePipelineProfileId(String activePipelineProfileId) {
        this.activePipelineProfileId = activePipelineProfileId;
    }

    public boolean isShowChestNametags() {
        return showChestNametags;
    }

    public void setShowChestNametags(boolean showChestNametags) {
        this.showChestNametags = showChestNametags;
    }

    public int getNametagRange() {
        return nametagRange;
    }

    public void setNametagRange(int nametagRange) {
        this.nametagRange = nametagRange;
    }

    public int getOpenGuiKeyCode() {
        return openGuiKeyCode;
    }

    public void setOpenGuiKeyCode(int openGuiKeyCode) {
        this.openGuiKeyCode = openGuiKeyCode;
    }

    public int getTogglePipelineKeyCode() {
        return togglePipelineKeyCode;
    }

    public void setTogglePipelineKeyCode(int togglePipelineKeyCode) {
        this.togglePipelineKeyCode = togglePipelineKeyCode;
    }

    public int getScanChestsKeyCode() {
        return scanChestsKeyCode;
    }

    public void setScanChestsKeyCode(int scanChestsKeyCode) {
        this.scanChestsKeyCode = scanChestsKeyCode;
    }

    public boolean isAutoEat() {
        return autoEat;
    }

    public void setAutoEat(boolean autoEat) {
        this.autoEat = autoEat;
    }

    public boolean isMaintainFullHealth() {
        return maintainFullHealth;
    }

    public void setMaintainFullHealth(boolean maintainFullHealth) {
        this.maintainFullHealth = maintainFullHealth;
    }

    public int getEmergencyHpThreshold() {
        return emergencyHpThreshold;
    }

    public void setEmergencyHpThreshold(int emergencyHpThreshold) {
        this.emergencyHpThreshold = emergencyHpThreshold;
    }

    public String getFoodPriority() {
        return foodPriority;
    }

    public void setFoodPriority(String foodPriority) {
        this.foodPriority = foodPriority;
    }

    public AutoEatMode getAutoEatMode() {
        return autoEatMode;
    }

    public void setAutoEatMode(AutoEatMode autoEatMode) {
        this.autoEatMode = autoEatMode;
    }

    public int getHungerThreshold() {
        return hungerThreshold;
    }

    public void setHungerThreshold(int hungerThreshold) {
        this.hungerThreshold = hungerThreshold;
    }

    public int getHpThreshold() {
        return hpThreshold;
    }

    public void setHpThreshold(int hpThreshold) {
        this.hpThreshold = hpThreshold;
    }
}
