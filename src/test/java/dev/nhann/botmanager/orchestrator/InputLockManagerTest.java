package dev.nhann.botmanager.orchestrator;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputLockManagerTest {
    @Test
    void equalPriorityOwnerCannotStealActiveLock() {
        InputLockManager manager = new InputLockManager();
        Object firstOwner = new Object();
        Object secondOwner = new Object();

        assertTrue(manager.tryAcquire(firstOwner, InputLockManager.Priority.NORMAL));
        assertFalse(manager.tryAcquire(secondOwner, InputLockManager.Priority.NORMAL));
        assertTrue(manager.hasLock(firstOwner));
        assertFalse(manager.hasLock(secondOwner));
        assertEquals(InputLockManager.Priority.NORMAL, manager.getCurrentPriority());
    }

    @Test
    void higherPriorityOwnerCanPreemptActiveLock() {
        InputLockManager manager = new InputLockManager();
        Object normalOwner = new Object();
        Object emergencyOwner = new Object();

        assertTrue(manager.tryAcquire(normalOwner, InputLockManager.Priority.NORMAL));
        assertTrue(manager.tryAcquire(emergencyOwner, InputLockManager.Priority.EMERGENCY));
        assertFalse(manager.hasLock(normalOwner));
        assertTrue(manager.hasLock(emergencyOwner));
        assertEquals(InputLockManager.Priority.EMERGENCY, manager.getCurrentPriority());
    }

    @Test
    void refreshKeepsCurrentOwnerAliveAcrossTicks() {
        InputLockManager manager = new InputLockManager();
        Object owner = new Object();

        assertTrue(manager.tryAcquire(owner, InputLockManager.Priority.NORMAL));
        for (int i = 0; i < 25; i++) {
            manager.refresh(owner);
            manager.tick();
            assertTrue(manager.hasLock(owner));
        }
    }

    @Test
    void lockExpiresWithoutRefresh() {
        InputLockManager manager = new InputLockManager();
        Object owner = new Object();

        assertTrue(manager.tryAcquire(owner, InputLockManager.Priority.NORMAL));
        for (int i = 0; i < 10; i++) {
            manager.tick();
        }

        assertFalse(manager.hasLock(owner));
        assertEquals(InputLockManager.Priority.NONE, manager.getCurrentPriority());
    }
}
