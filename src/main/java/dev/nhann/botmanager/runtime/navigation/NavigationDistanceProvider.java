package dev.nhann.botmanager.runtime.navigation;

import net.minecraft.client.MinecraftClient;

@FunctionalInterface
public interface NavigationDistanceProvider {
    double getDistanceSq(MinecraftClient client);
}
