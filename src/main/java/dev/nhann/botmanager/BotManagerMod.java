package dev.nhann.botmanager;

import dev.nhann.botmanager.chest.ChestRegistry;
import dev.nhann.botmanager.config.ConfigManager;
import dev.nhann.botmanager.gui.ClickGuiScreen;
import dev.nhann.botmanager.gui.hud.HudOverlay;
import dev.nhann.botmanager.nodes.CraftingUtils;
import dev.nhann.botmanager.nodes.NodeRegistry;
import dev.nhann.botmanager.nodes.SmeltingUtils;
import dev.nhann.botmanager.orchestrator.AutoEatManager;
import dev.nhann.botmanager.orchestrator.InputLockManager;
import dev.nhann.botmanager.orchestrator.Orchestrator;
import dev.nhann.botmanager.runtime.navigation.BaritoneNavigator;
import dev.nhann.botmanager.runtime.navigation.NavigationController;
import baritone.api.BaritoneAPI;
import net.minecraft.item.Items;
import java.util.Arrays;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientBlockEntityEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BotManagerMod implements ClientModInitializer {
    public static final String MOD_ID = "botmanager";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static final Orchestrator ORCHESTRATOR = new Orchestrator();
    private static final AutoEatManager AUTO_EAT_MANAGER = new AutoEatManager();
    private static final InputLockManager INPUT_LOCK_MANAGER = new InputLockManager();
    private static final NavigationController NAVIGATION_CONTROLLER = new BaritoneNavigator();
    private final long[] lastPressTimes = new long[4];
    private final boolean[] prevPressed = new boolean[4];

    private static KeyBinding openGuiKey;
    private static KeyBinding togglePipelineKey;
    private static KeyBinding scanChestsKey;

    public static Orchestrator getOrchestrator() {
        return ORCHESTRATOR;
    }

    public static AutoEatManager getAutoEatManager() {
        return AUTO_EAT_MANAGER;
    }

    public static InputLockManager getInputLockManager() {
        return INPUT_LOCK_MANAGER;
    }

    public static NavigationController getNavigationController() {
        return NAVIGATION_CONTROLLER;
    }

    public static KeyBinding getOpenGuiKey() {
        return openGuiKey;
    }

    public static KeyBinding getTogglePipelineKey() {
        return togglePipelineKey;
    }

    public static KeyBinding getScanChestsKey() {
        return scanChestsKey;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onInitializeClient() {
        NodeRegistry.init();
        
        // Fine-tune Baritone settings
        var settings = BaritoneAPI.getSettings();
        settings.allowParkour.value = true;
        settings.allowParkourPlace.value = true;
        settings.allowParkourAscend.value = true;
        settings.allowPlace.value = true;
        settings.allowInventory.value = true;
        settings.allowDownward.value = true;
        settings.allowVines.value = true;
        settings.allowBreak.value = true;
        settings.freeLook.value = false;
        settings.blockFreeLook.value = false;
        settings.smoothLook.value = true;
        settings.smoothLookTicks.value = 6;
        settings.remainWithExistingLookDirection.value = false;
        settings.antiCheatCompatibility.value = true;
        settings.walkWhileBreaking.value = false;
        settings.legitMine.value = true;
        settings.acceptableThrowawayItems.value.addAll(Arrays.asList(
            Items.DIRT, Items.COBBLESTONE, Items.NETHERRACK, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
            Items.OAK_PLANKS, Items.BIRCH_PLANKS, Items.SPRUCE_PLANKS, Items.JUNGLE_PLANKS,
            Items.ACACIA_PLANKS, Items.DARK_OAK_PLANKS, Items.MANGROVE_PLANKS, Items.CHERRY_PLANKS,
            Items.BAMBOO_PLANKS, Items.CRIMSON_PLANKS, Items.WARPED_PLANKS
        ));

        settings.renderPath.value = false;
        settings.renderSelection.value = false;
        settings.renderGoal.value = false;


        openGuiKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.botmanager.open_gui",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_RIGHT_SHIFT,
            "category.botmanager"
        ));
        togglePipelineKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.botmanager.toggle_pipeline",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_F6,
            "category.botmanager"
        ));
        scanChestsKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.botmanager.scan_chests",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_F7,
            "category.botmanager"
        ));

        ConfigManager.loadInto(ORCHESTRATOR);

        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ORCHESTRATOR.stop(client);
            INPUT_LOCK_MANAGER.clear();
            NAVIGATION_CONTROLLER.cancelAll();
            ChestRegistry.clearSessionState();
            CraftingUtils.invalidateCatalogCache();
            SmeltingUtils.invalidateCatalogCache();
            if (client.options != null) {
                client.options.useKey.setPressed(false);
                client.options.attackKey.setPressed(false);
            }
        });
        HudRenderCallback.EVENT.register((drawContext, tickCounter) -> HudOverlay.render(drawContext, ORCHESTRATOR, tickCounter));


        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            if (world.isClient && player == MinecraftClient.getInstance().player) {
                ChestRegistry.onBlockBroken(pos.toImmutable(), state);
            }
        });

        // Real-time discovery hook with radius check
        ClientBlockEntityEvents.BLOCK_ENTITY_LOAD.register((blockEntity, world) -> {
            if (world.isClient && MinecraftClient.getInstance().player != null) {
                double distSq = blockEntity.getPos().getSquaredDistance(MinecraftClient.getInstance().player.getPos());
                int radius = ConfigManager.getScanRadius();
                if (distSq <= radius * radius) {
                    ChestRegistry.registerBlockEntity(blockEntity);
                }
            }
        });


    }

    private void onClientTick(MinecraftClient client) {
        handleHotkeys(client);
        ConfigManager.tick(ORCHESTRATOR);

        if (client.world == null || client.player == null) {
            return;
        }

        if (client.world.getTime() % 40L == 0L) {
            ChestRegistry.scanNearby(client);
        }

        if (client.player != null && client.player.isDead()) {
            INPUT_LOCK_MANAGER.clear();
            NAVIGATION_CONTROLLER.cancelAll();
        }

        INPUT_LOCK_MANAGER.tick();
        AUTO_EAT_MANAGER.tick(client);
        NAVIGATION_CONTROLLER.tick(client);
        ORCHESTRATOR.onTick(client);
        checkDoubleTapCancel(client);
    }

    private void checkDoubleTapCancel(MinecraftClient client) {
        if (client.player == null) return;

        KeyBinding[] movementKeys = {
            client.options.forwardKey,
            client.options.backKey,
            client.options.leftKey,
            client.options.rightKey
        };

        for (int i = 0; i < 4; i++) {
            boolean pressed = movementKeys[i].isPressed();
            if (pressed && !prevPressed[i]) {
                long now = System.currentTimeMillis();
                if (now - lastPressTimes[i] < 300) {
                    cancelAll(client);
                }
                lastPressTimes[i] = now;
            }
            prevPressed[i] = pressed;
        }
    }

    private void cancelAll(MinecraftClient client) {
        if (ORCHESTRATOR.isRunning()) {
            ORCHESTRATOR.stop(client);
        }
        
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        baritone.getPathingBehavior().cancelEverything();
        baritone.getCustomGoalProcess().onLostControl();
        NAVIGATION_CONTROLLER.cancelAll();
    }

    private void handleHotkeys(MinecraftClient client) {
        while (openGuiKey.wasPressed()) {
            client.setScreen(new ClickGuiScreen());
        }

        while (togglePipelineKey.wasPressed()) {
            if (ORCHESTRATOR.isRunning()) {
                ORCHESTRATOR.stop(client);
            } else {
                ORCHESTRATOR.start(client);
            }
        }

        while (scanChestsKey.wasPressed()) {
            ChestRegistry.scanNearby(client);
        }
    }
}
