package dev.nhann.botmanager.orchestrator;

import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.config.BotManagerConfig;
import dev.nhann.botmanager.config.ConfigManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public class AutoEatManager {
    private int originalSlot = -1;
    private int hotbarSlotUsed = -1;
    private int reacquireCooldown = 0;

    public void tick(MinecraftClient client) {
        if (client.player == null || client.world == null) return;
        
        InputLockManager lockManager = BotManagerMod.getInputLockManager();
        
        if (!ConfigManager.isAutoEat() || client.currentScreen != null) {
            if (lockManager.hasLock(this)) stopEating(client);
            return;
        }

        float health = client.player.getHealth();
        int foodLevel = client.player.getHungerManager().getFoodLevel();
        BotManagerConfig.AutoEatMode mode = ConfigManager.getAutoEatMode();

        boolean shouldEat = false;
        boolean emergency = false;

        if (mode == BotManagerConfig.AutoEatMode.EFFICIENT) {
            int lowestNutrition = findLowestNutrition(client);
            if (lowestNutrition != -1 && foodLevel <= 20 - lowestNutrition) {
                shouldEat = true;
            }
        } else if (mode == BotManagerConfig.AutoEatMode.THRESHOLD) {
            if (foodLevel <= ConfigManager.getHungerThreshold()) {
                shouldEat = true;
            }
        } else if (mode == BotManagerConfig.AutoEatMode.HP_BASED) {
            if (health < client.player.getMaxHealth() && health <= ConfigManager.getHpThreshold() && foodLevel < 20) {
                shouldEat = true;
                emergency = true; // HP-based is high priority
            }
        }

        if (reacquireCooldown > 0) reacquireCooldown--;

        if (lockManager.hasLock(this)) {
            if (foodLevel >= 20) {
                stopEating(client);
                return;
            }
            lockManager.refresh(this); // Heartbeat
            tickEating(client, health, foodLevel);
        } else if (shouldEat && reacquireCooldown <= 0) {
            startEating(client, emergency);
        }
    }

    private int findLowestNutrition(MinecraftClient client) {
        PlayerInventory inv = client.player.getInventory();
        int lowest = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty() || !isFood(stack)) continue;
            if (isDangerous(stack)) continue;
            
            int nutrition = getFoodNutrition(stack);
            if (lowest == -1 || nutrition < lowest) {
                lowest = nutrition;
            }
        }
        return lowest;
    }

    private void startEating(MinecraftClient client, boolean emergency) {
        InputLockManager lockManager = BotManagerMod.getInputLockManager();
        InputLockManager.Priority priority = emergency ? InputLockManager.Priority.EMERGENCY : InputLockManager.Priority.NORMAL;

        if (!lockManager.tryAcquire(this, priority)) return;

        int foodSlot = findBestFood(client);
        if (foodSlot == -1) {
            lockManager.release(this);
            return;
        }

        originalSlot = getSelectedSlot(client.player.getInventory());

        if (foodSlot < 9) {
            hotbarSlotUsed = foodSlot;
        } else {
            hotbarSlotUsed = findEmptyOrSafeHotbarSlot(client);
            client.interactionManager.clickSlot(client.player.currentScreenHandler.syncId, foodSlot, hotbarSlotUsed, SlotActionType.SWAP, client.player);
        }

        setSelectedSlot(client, hotbarSlotUsed);
        client.options.useKey.setPressed(true);
    }

    private void tickEating(MinecraftClient client, float health, int foodLevel) {
        InputLockManager lockManager = BotManagerMod.getInputLockManager();
        InputLockManager.Priority priority = lockManager.getCurrentPriority();
        
        int currentSlot = getSelectedSlot(client.player.getInventory());

        if (currentSlot != hotbarSlotUsed) {
            if (priority != InputLockManager.Priority.EMERGENCY) {
                stopEating(client);
                return;
            } else {
                setSelectedSlot(client, hotbarSlotUsed);
            }
        }

        client.options.useKey.setPressed(true);

        ItemStack stack = client.player.getInventory().getStack(hotbarSlotUsed);
        if (stack.isEmpty() || !isFood(stack)) {
            evaluateNextStep(client, health, foodLevel);
        }
    }

    private void evaluateNextStep(MinecraftClient client, float health, int foodLevel) {
        BotManagerConfig.AutoEatMode mode = ConfigManager.getAutoEatMode();
        boolean stillNeedsEating = false;

        if (mode == BotManagerConfig.AutoEatMode.EFFICIENT) {
            int lowest = findLowestNutrition(client);
            if (lowest != -1 && foodLevel <= 20 - lowest) stillNeedsEating = true;
        } else if (mode == BotManagerConfig.AutoEatMode.THRESHOLD || mode == BotManagerConfig.AutoEatMode.HP_BASED) {
            // HP-Based and Threshold both eat until full (20) to be safe/efficient
            if (foodLevel < 20) stillNeedsEating = true;
        }

        if (stillNeedsEating) {
            int nextFoodSlot = findBestFood(client);
            if (nextFoodSlot != -1) {
                if (nextFoodSlot < 9) {
                    hotbarSlotUsed = nextFoodSlot;
                } else {
                    client.interactionManager.clickSlot(client.player.currentScreenHandler.syncId, nextFoodSlot, hotbarSlotUsed, SlotActionType.SWAP, client.player);
                }
                setSelectedSlot(client, hotbarSlotUsed);
                return;
            }
        }

        stopEating(client);
    }

    private void stopEating(MinecraftClient client) {
        client.options.useKey.setPressed(false);
        if (originalSlot != -1) {
            setSelectedSlot(client, originalSlot);
        }
        BotManagerMod.getInputLockManager().release(this);
        originalSlot = -1;
        hotbarSlotUsed = -1;
        reacquireCooldown = 20; // Prevent immediate re-acquisition
    }

    private boolean isFood(ItemStack stack) {
        if (stack.isEmpty()) return false;
        try {
            Class<?> dataComponentTypes = Class.forName("net.minecraft.component.DataComponentTypes");
            Object foodType = dataComponentTypes.getField("FOOD").get(null);
            Method getMethod = stack.getClass().getMethod("get", Class.forName("net.minecraft.component.ComponentType"));
            return getMethod.invoke(stack, foodType) != null;
        } catch (Exception e) {
            try {
                return (boolean) stack.getItem().getClass().getMethod("isFood").invoke(stack.getItem());
            } catch (Exception e2) {
                return false;
            }
        }
    }

    private boolean isDangerous(ItemStack stack) {
        return stack.isOf(Items.CHORUS_FRUIT) || stack.isOf(Items.ROTTEN_FLESH) || 
               stack.isOf(Items.POISONOUS_POTATO) || stack.isOf(Items.PUFFERFISH) ||
               stack.isOf(Items.GOLDEN_APPLE) || stack.isOf(Items.ENCHANTED_GOLDEN_APPLE);
    }

    private int getFoodNutrition(ItemStack stack) {
        try {
            // 1.21+
            Class<?> dataComponentTypes = Class.forName("net.minecraft.component.DataComponentTypes");
            Object foodType = dataComponentTypes.getField("FOOD").get(null);
            Method getMethod = stack.getClass().getMethod("get", Class.forName("net.minecraft.component.ComponentType"));
            Object foodComp = getMethod.invoke(stack, foodType);
            if (foodComp != null) {
                return (int) foodComp.getClass().getMethod("nutrition").invoke(foodComp);
            }
        } catch (Exception e) {}
        try {
            // Older
            Object foodComponent = stack.getItem().getClass().getMethod("getFoodComponent").invoke(stack.getItem());
            if (foodComponent != null) {
                return (int) foodComponent.getClass().getMethod("getHunger").invoke(foodComponent);
            }
        } catch (Exception e) {}
        return 0;
    }

    private int findBestFood(MinecraftClient client) {
        PlayerInventory inv = client.player.getInventory();
        List<FoodEntry> foods = new ArrayList<>();

        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty() || !isFood(stack)) continue;
            if (isDangerous(stack)) continue;

            try {
                // 1.21+
                Class<?> dataComponentTypes = Class.forName("net.minecraft.component.DataComponentTypes");
                Object foodType = dataComponentTypes.getField("FOOD").get(null);
                Method getMethod = stack.getClass().getMethod("get", Class.forName("net.minecraft.component.ComponentType"));
                Object foodComp = getMethod.invoke(stack, foodType);
                if (foodComp != null) {
                    float saturation = (float) foodComp.getClass().getMethod("saturation").invoke(foodComp);
                    int hunger = (int) foodComp.getClass().getMethod("nutrition").invoke(foodComp);
                    foods.add(new FoodEntry(i, saturation, hunger));
                    continue;
                }
            } catch (Exception e) {}

            try {
                // Older
                Object foodComponent = stack.getItem().getClass().getMethod("getFoodComponent").invoke(stack.getItem());
                if (foodComponent != null) {
                    float saturation = (float) foodComponent.getClass().getMethod("getSaturationModifier").invoke(foodComponent);
                    int hunger = (int) foodComponent.getClass().getMethod("getHunger").invoke(foodComponent);
                    foods.add(new FoodEntry(i, saturation, hunger));
                }
            } catch (Exception e) {
                foods.add(new FoodEntry(i, 1.0f, 1));
            }
        }

        if (foods.isEmpty()) return -1;

        // VALUE RATIO: (Saturation / Nutrition). Lower ratio means "cheaper" food.
        // Tie-break with nutrition (ascending).
        foods.sort(Comparator.comparingDouble((FoodEntry f) -> (double)f.saturation / Math.max(1, f.hunger))
                             .thenComparingInt(f -> f.hunger));

        return foods.get(0).slot;
    }

    private int findEmptyOrSafeHotbarSlot(MinecraftClient client) {
        PlayerInventory inv = client.player.getInventory();
        int selected = getSelectedSlot(inv);
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isEmpty()) return i;
        }
        return selected == 8 ? 0 : 8;
    }

    private int getSelectedSlot(PlayerInventory inv) {
        try {
            Field field = PlayerInventory.class.getDeclaredField("selectedSlot");
            field.setAccessible(true);
            return field.getInt(inv);
        } catch (Exception e) {
            try {
                Field field = PlayerInventory.class.getDeclaredField("field_7545");
                field.setAccessible(true);
                return field.getInt(inv);
            } catch (Exception e2) {
                return 0;
            }
        }
    }

    private void setSelectedSlot(MinecraftClient client, int slot) {
        try {
            Field field = PlayerInventory.class.getDeclaredField("selectedSlot");
            field.setAccessible(true);
            field.setInt(client.player.getInventory(), slot);
        } catch (Exception e) {
            try {
                Field field = PlayerInventory.class.getDeclaredField("field_7545");
                field.setAccessible(true);
                field.setInt(client.player.getInventory(), slot);
            } catch (Exception e2) {}
        }
        if (client.getNetworkHandler() != null) {
            client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
        }
    }

    public boolean isEating() {
        return BotManagerMod.getInputLockManager().hasLock(this);
    }

    private record FoodEntry(int slot, float saturation, int hunger) {}
}
