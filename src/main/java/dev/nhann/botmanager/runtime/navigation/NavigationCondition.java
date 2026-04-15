package dev.nhann.botmanager.runtime.navigation;

import net.minecraft.client.MinecraftClient;

@FunctionalInterface
public interface NavigationCondition {
    boolean test(MinecraftClient client);
}
