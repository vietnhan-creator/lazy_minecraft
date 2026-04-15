package dev.nhann.botmanager.runtime.station;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.util.math.Vec3d;

public final class InteractionRangeResolver {
    private static final double DEFAULT_BLOCK_RANGE = 4.5D;

    private InteractionRangeResolver() {
    }

    public static double getBlockInteractionRange(MinecraftClient client) {
        if (client == null || client.player == null) {
            return DEFAULT_BLOCK_RANGE;
        }
        try {
            double resolved = client.player.getAttributeValue(EntityAttributes.BLOCK_INTERACTION_RANGE);
            return resolved > 0.0D ? resolved : DEFAULT_BLOCK_RANGE;
        } catch (RuntimeException ignored) {
            return DEFAULT_BLOCK_RANGE;
        }
    }

    public static double getSafeBlockInteractionRange(MinecraftClient client, double safetyMargin) {
        return clampSafeRange(getBlockInteractionRange(client), safetyMargin);
    }

    public static boolean isWithinBlockInteractionRange(MinecraftClient client, Vec3d interactionPoint, double safetyMargin) {
        if (client == null || client.player == null || interactionPoint == null) {
            return false;
        }
        double safeRange = getSafeBlockInteractionRange(client, safetyMargin);
        return client.player.getEyePos().squaredDistanceTo(interactionPoint) <= safeRange * safeRange;
    }

    public static double clampSafeRange(double baseRange, double safetyMargin) {
        return Math.max(0.5D, baseRange - Math.max(0.0D, safetyMargin));
    }
}
