package dev.nhann.botmanager.runtime.station;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InteractionRangeResolverTest {
    @Test
    void clampSafeRangeSubtractsMargin() {
        assertEquals(4.25D, InteractionRangeResolver.clampSafeRange(4.5D, 0.25D));
    }

    @Test
    void clampSafeRangeKeepsMinimumFloor() {
        assertEquals(0.5D, InteractionRangeResolver.clampSafeRange(0.6D, 1.0D));
    }
}
