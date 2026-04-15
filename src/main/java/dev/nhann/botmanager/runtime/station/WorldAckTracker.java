package dev.nhann.botmanager.runtime.station;

import java.util.Objects;
import java.util.function.Predicate;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

public final class WorldAckTracker {
    private BlockPos trackedPos;
    private int observedTicks;
    private int matchingTicks;

    public void reset() {
        trackedPos = null;
        observedTicks = 0;
        matchingTicks = 0;
    }

    public boolean confirmStableBlock(
        MinecraftClient client,
        BlockPos pos,
        Predicate<BlockState> matcher,
        int requiredObservedTicks
    ) {
        if (client == null || client.world == null || pos == null || matcher == null) {
            reset();
            return false;
        }

        if (!Objects.equals(trackedPos, pos)) {
            trackedPos = pos.toImmutable();
            observedTicks = 0;
            matchingTicks = 0;
        }

        return observeMatch(matcher.test(client.world.getBlockState(pos)), requiredObservedTicks);
    }

    public boolean observeMatch(boolean matches, int requiredObservedTicks) {
        observedTicks++;
        if (matches) {
            matchingTicks++;
        } else {
            matchingTicks = 0;
        }
        return observedTicks >= Math.max(1, requiredObservedTicks)
            && matchingTicks >= Math.max(1, requiredObservedTicks);
    }
}
