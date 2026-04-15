package dev.nhann.botmanager.runtime.navigation;

import java.util.UUID;

public interface NavigationHandle {
    UUID id();

    Object owner();

    NavigationRequest request();

    NavigationSessionState state();
}
