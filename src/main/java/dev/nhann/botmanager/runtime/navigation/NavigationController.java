package dev.nhann.botmanager.runtime.navigation;

import net.minecraft.client.MinecraftClient;

public interface NavigationController {
    NavigationHandle start(NavigationRequest request, NavigationListener listener);

    void cancel(NavigationHandle handle);

    void cancelOwner(Object owner);

    void cancelAll();

    void tick(MinecraftClient client);

    NavigationHandle getActiveHandle();
}
