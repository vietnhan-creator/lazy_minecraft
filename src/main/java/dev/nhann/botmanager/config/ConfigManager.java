package dev.nhann.botmanager.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.chest.ChestRegistry;
import dev.nhann.botmanager.chest.FilterProfileRegistry;
import dev.nhann.botmanager.orchestrator.Orchestrator;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.math.MathHelper;

public final class ConfigManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("botmanager.json");
    private static final int SAVE_DEBOUNCE_TICKS = 20;

    private static boolean dirty;
    private static int dirtyTicks;
    private static int scanRadius = 16;
    private static boolean showChestNametags = true;
    private static int nametagRange = 20;

    private static boolean autoEat = true;
    private static boolean maintainFullHealth = false;
    private static int emergencyHpThreshold = 15;
    private static String foodPriority = "LOW_SATURATION";
    private static BotManagerConfig.AutoEatMode autoEatMode = BotManagerConfig.AutoEatMode.EFFICIENT;
    private static int hungerThreshold = 14;
    private static int hpThreshold = 12;

    private ConfigManager() {
    }

    public static Path getConfigPath() {
        return CONFIG_PATH;
    }

    public static int getScanRadius() {
        return scanRadius;
    }

    public static void setScanRadius(int newRadius) {
        scanRadius = Math.max(4, newRadius);
        markDirty();
    }

    public static boolean isShowChestNametags() {
        return showChestNametags;
    }

    public static void setShowChestNametags(boolean show) {
        showChestNametags = show;
        markDirty();
    }

    public static int getNametagRange() {
        return nametagRange;
    }

    public static void setNametagRange(int range) {
        nametagRange = Math.max(1, range);
        markDirty();
    }

    public static boolean isAutoEat() {
        return autoEat;
    }

    public static void setAutoEat(boolean enabled) {
        autoEat = enabled;
        markDirty();
    }

    public static boolean isMaintainFullHealth() {
        return maintainFullHealth;
    }

    public static void setMaintainFullHealth(boolean enabled) {
        maintainFullHealth = enabled;
        markDirty();
    }

    public static int getEmergencyHpThreshold() {
        return emergencyHpThreshold;
    }

    public static void setEmergencyHpThreshold(int threshold) {
        emergencyHpThreshold = MathHelper.clamp(threshold, 0, 20);
        markDirty();
    }

    public static String getFoodPriority() {
        return foodPriority;
    }

    public static void setFoodPriority(String priority) {
        foodPriority = priority;
        markDirty();
    }

    public static BotManagerConfig.AutoEatMode getAutoEatMode() {
        return autoEatMode;
    }

    public static void setAutoEatMode(BotManagerConfig.AutoEatMode mode) {
        autoEatMode = mode;
        markDirty();
    }

    public static int getHungerThreshold() {
        return hungerThreshold;
    }

    public static void setHungerThreshold(int threshold) {
        hungerThreshold = MathHelper.clamp(threshold, 0, 19);
        markDirty();
    }

    public static int getHpThreshold() {
        return hpThreshold;
    }

    public static void setHpThreshold(int threshold) {
        hpThreshold = MathHelper.clamp(threshold, 0, 19);
        markDirty();
    }

    public static void loadInto(Orchestrator orchestrator) {
        dirty = false;
        dirtyTicks = 0;

        BotManagerConfig config = readOrCreate();

        scanRadius = Math.max(4, config.getScanRadius());
        showChestNametags = config.isShowChestNametags();
        nametagRange = Math.max(1, config.getNametagRange());
        autoEat = config.isAutoEat();
        autoEatMode = config.getAutoEatMode();
        hungerThreshold = MathHelper.clamp(config.getHungerThreshold(), 0, 19);
        hpThreshold = MathHelper.clamp(config.getHpThreshold(), 0, 19);
        
        maintainFullHealth = config.isMaintainFullHealth();
        emergencyHpThreshold = config.getEmergencyHpThreshold();
        foodPriority = config.getFoodPriority();
        
        // Restore hotkeys
        setKeyBindingCode(BotManagerMod.getOpenGuiKey(), config.getOpenGuiKeyCode());
        setKeyBindingCode(BotManagerMod.getTogglePipelineKey(), config.getTogglePipelineKeyCode());
        setKeyBindingCode(BotManagerMod.getScanChestsKey(), config.getScanChestsKeyCode());
        
        FilterProfileRegistry.load(config.getFilterProfiles());
        ChestRegistry.load(config.getChests());
        PipelineProfileRegistry.load(config.getPipelineProfiles(), config.getActivePipelineProfileId());
        orchestrator.setSkipFailedNodes(config.isSkipFailedNodes());
        orchestrator.loadPipeline(config.getPipeline(), config.getPipelineConnections());

        if (FilterProfileRegistry.ensureDefaults()) {
            markDirty();
        }
    }

    public static void reloadFromDisk(Orchestrator orchestrator) {
        loadInto(orchestrator);
    }

    public static void tick(Orchestrator orchestrator) {
        if (!dirty) {
            return;
        }

        dirtyTicks++;
        if (dirtyTicks >= SAVE_DEBOUNCE_TICKS) {
            saveNow(orchestrator);
        }
    }

    public static void markDirty() {
        dirty = true;
        dirtyTicks = 0;
    }

    public static void saveNow(Orchestrator orchestrator) {
        dirty = false;
        dirtyTicks = 0;

        BotManagerConfig snapshot = new BotManagerConfig();
        snapshot.setScanRadius(scanRadius);
        snapshot.setSkipFailedNodes(orchestrator.isSkipFailedNodes());
        snapshot.setShowChestNametags(showChestNametags);
        snapshot.setNametagRange(nametagRange);
        snapshot.setAutoEat(autoEat);
        snapshot.setAutoEatMode(autoEatMode);
        snapshot.setHungerThreshold(hungerThreshold);
        snapshot.setHpThreshold(hpThreshold);
        
        snapshot.setMaintainFullHealth(maintainFullHealth);
        snapshot.setEmergencyHpThreshold(emergencyHpThreshold);
        snapshot.setFoodPriority(foodPriority);
        snapshot.setChests(ChestRegistry.snapshot());
        snapshot.setFilterProfiles(FilterProfileRegistry.snapshot());
        snapshot.setPipeline(orchestrator.snapshotPipeline());
        snapshot.setPipelineConnections(orchestrator.snapshotConnections());
        snapshot.setPipelineProfiles(PipelineProfileRegistry.snapshot());
        snapshot.setActivePipelineProfileId(PipelineProfileRegistry.getActiveProfileId());
        
        // Save hotkeys
        snapshot.setOpenGuiKeyCode(getKeyBindingCode(BotManagerMod.getOpenGuiKey()));
        snapshot.setTogglePipelineKeyCode(getKeyBindingCode(BotManagerMod.getTogglePipelineKey()));
        snapshot.setScanChestsKeyCode(getKeyBindingCode(BotManagerMod.getScanChestsKey()));

        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            try (Writer writer = Files.newBufferedWriter(CONFIG_PATH)) {
                GSON.toJson(snapshot, writer);
            }
        } catch (IOException exception) {
            BotManagerMod.LOGGER.error("Failed to save config to {}", CONFIG_PATH, exception);
        }
    }

    private static BotManagerConfig readOrCreate() {
        if (!Files.exists(CONFIG_PATH)) {
            BotManagerConfig config = createDefaultConfig();
            try {
                Files.createDirectories(CONFIG_PATH.getParent());
                try (Writer writer = Files.newBufferedWriter(CONFIG_PATH)) {
                    GSON.toJson(config, writer);
                }
            } catch (IOException exception) {
                BotManagerMod.LOGGER.error("Failed to create default config at {}", CONFIG_PATH, exception);
            }
            return config;
        }

        try (Reader reader = Files.newBufferedReader(CONFIG_PATH)) {
            BotManagerConfig config = GSON.fromJson(reader, BotManagerConfig.class);
            return config != null ? config : createDefaultConfig();
        } catch (IOException | RuntimeException exception) {
            BotManagerMod.LOGGER.error("Failed to read or parse config at {}", CONFIG_PATH, exception);
            return createDefaultConfig();
        }
    }

    private static int getKeyBindingCode(net.minecraft.client.option.KeyBinding binding) {
        return net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.getBoundKeyOf(binding).getCode();
    }

    private static void setKeyBindingCode(net.minecraft.client.option.KeyBinding binding, int code) {
        if (code != 0) {
            binding.setBoundKey(net.minecraft.client.util.InputUtil.fromKeyCode(code, -1));
            net.minecraft.client.option.KeyBinding.updateKeysByCode();
        }
    }

    private static BotManagerConfig createDefaultConfig() {
        BotManagerConfig config = new BotManagerConfig();
        config.setScanRadius(15);
        config.setSkipFailedNodes(false);
        return config;
    }
}
