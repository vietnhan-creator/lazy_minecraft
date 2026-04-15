package dev.nhann.botmanager.runtime.navigation;

public interface NavigationListener {
    default void onCalculatingPath(NavigationHandle handle) {
    }

    default void onExecuting(NavigationHandle handle) {
    }

    default void onReached(NavigationHandle handle) {
    }

    default void onStuck(NavigationHandle handle) {
    }

    default void onFailed(NavigationHandle handle) {
    }

    default void onInvalidated(NavigationHandle handle) {
    }

    default void onCancelled(NavigationHandle handle) {
    }
}
