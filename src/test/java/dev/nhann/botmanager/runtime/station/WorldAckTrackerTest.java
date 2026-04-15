package dev.nhann.botmanager.runtime.station;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldAckTrackerTest {
    @Test
    void observeMatchRequiresStableConsecutiveTicks() {
        WorldAckTracker tracker = new WorldAckTracker();

        assertFalse(tracker.observeMatch(true, 2));
        assertTrue(tracker.observeMatch(true, 2));
    }

    @Test
    void observeMatchResetsConsecutiveStabilityOnMismatch() {
        WorldAckTracker tracker = new WorldAckTracker();

        assertFalse(tracker.observeMatch(true, 2));
        assertFalse(tracker.observeMatch(false, 2));
        assertFalse(tracker.observeMatch(true, 2));
        assertTrue(tracker.observeMatch(true, 2));
    }

    @Test
    void observeMatchRequiresFullStableWindowAfterEarlierMismatches() {
        WorldAckTracker tracker = new WorldAckTracker();

        assertFalse(tracker.observeMatch(false, 4));
        assertFalse(tracker.observeMatch(false, 4));
        assertFalse(tracker.observeMatch(true, 4));
        assertFalse(tracker.observeMatch(true, 4));
        assertFalse(tracker.observeMatch(true, 4));
        assertTrue(tracker.observeMatch(true, 4));
    }
}
