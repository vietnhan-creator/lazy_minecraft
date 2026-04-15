package dev.nhann.botmanager.orchestrator;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Centralized manager for arbitrating control over the player's hotbar and inputs.
 * Uses a priority-based locking system with a heartbeat (TTL) to prevent deadlocks.
 */
public final class InputLockManager {
    public enum Priority {
        NONE(0),
        LOW(1),
        NORMAL(2),
        EMERGENCY(3),
        USER(4);

        public final int level;
        Priority(int level) { this.level = level; }
    }

    private static final int DEFAULT_TTL = 10; // Ticks before a lock expires if not refreshed
    private final AtomicReference<LockSession> currentLock = new AtomicReference<>(null);

    /**
     * Called every client tick to manage lock expirations.
     */
    public void tick() {
        LockSession session = currentLock.get();
        if (session != null) {
            session.remainingTicks--;
            if (session.remainingTicks <= 0) {
                currentLock.compareAndSet(session, null);
            }
        }
    }

    /**
     * Attempts to acquire control over the inputs.
     * @return true if control was granted or already held by the requester.
     */
    public boolean tryAcquire(Object owner, Priority priority) {
        if (owner == null) return false;

        while (true) {
            LockSession existing = currentLock.get();
            if (existing != null) {
                // If already owned by requestor, allow it and reset TTL
                if (existing.owner == owner) {
                    existing.priority = priority; // Allow priority upgrades
                    existing.remainingTicks = DEFAULT_TTL;
                    return true;
                }

                // Equal-priority owners should not thrash the lock every tick.
                if (existing.priority.level >= priority.level) {
                    return false;
                }
            }

            LockSession newSession = new LockSession(owner, priority, DEFAULT_TTL);
            if (currentLock.compareAndSet(existing, newSession)) {
                return true;
            }
        }
    }

    /**
     * Extends the lifespan of the current lock. Must be called every tick by owners.
     */
    public void refresh(Object owner) {
        LockSession existing = currentLock.get();
        if (existing != null && existing.owner == owner) {
            existing.remainingTicks = DEFAULT_TTL;
        }
    }

    /**
     * Voluntarily releases control.
     */
    public void release(Object owner) {
        LockSession existing = currentLock.get();
        if (existing != null && existing.owner == owner) {
            currentLock.compareAndSet(existing, null);
        }
    }

    /**
     * Checks if the given object currently holds the control lock.
     */
    public boolean hasLock(Object owner) {
        LockSession existing = currentLock.get();
        return existing != null && existing.owner == owner;
    }

    /**
     * Gets the priority level of the active lock, if any.
     */
    public Priority getCurrentPriority() {
        LockSession existing = currentLock.get();
        return existing != null ? existing.priority : Priority.NONE;
    }

    /**
     * Forcefully clears all locks. Use on player death or disconnect.
     */
    public void clear() {
        currentLock.set(null);
    }

    private static final class LockSession {
        final Object owner;
        Priority priority;
        volatile int remainingTicks;

        LockSession(Object owner, Priority priority, int remainingTicks) {
            this.owner = owner;
            this.priority = priority;
            this.remainingTicks = remainingTicks;
        }
    }
}
