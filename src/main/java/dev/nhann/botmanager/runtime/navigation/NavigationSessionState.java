package dev.nhann.botmanager.runtime.navigation;

public enum NavigationSessionState {
    CALCULATING_PATH,
    EXECUTING,
    REACHED,
    STUCK,
    FAILED,
    INVALIDATED,
    CANCELLED
}
