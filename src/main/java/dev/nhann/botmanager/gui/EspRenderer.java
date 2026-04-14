package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.chest.ChestEntry;
import dev.nhann.botmanager.chest.ChestRegistry;
import dev.nhann.botmanager.config.ConfigManager;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

public final class EspRenderer {
    private EspRenderer() {}

    public static void renderNametags(DrawContext context, float tickDelta) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null || client.player == null || client.options.hudHidden || !ConfigManager.isShowChestNametags()) {
            return;
        }

        Camera camera = client.gameRenderer.getCamera();
        Vec3d camPos = camera.getPos();
        
        int screenW = client.getWindow().getScaledWidth();
        int screenH = client.getWindow().getScaledHeight();

        // High precision projection requires using the camera's orientation
        Quaternionf rot = new Quaternionf(camera.getRotation()).conjugate();

        double fov = client.options.getFov().getValue();
        double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));
        double aspect = (double) screenW / (double) screenH;

        double maxDistSq = ConfigManager.getNametagRange() * ConfigManager.getNametagRange();

        List<ChestEntry> chests = ChestRegistry.snapshot();
        for (ChestEntry entry : chests) {
            if (!ChestRegistry.isEntryAvailableInCurrentWorld(entry, client)) {
                continue;
            }

            // Defensive Instant Cleanup: If the block is Air, don't render it.
            // (The background scan will handle the actual removal from memory safely)
            if (client.world.getBlockState(entry.getPos()).isAir()) {
                continue;
            }

            Vec3d worldPos = Vec3d.ofCenter(entry.getPos());
            
            // Handle double chest centering
            var state = client.world.getBlockState(entry.getPos());
            if (state.getBlock() instanceof ChestBlock && state.contains(ChestBlock.CHEST_TYPE)) {
                ChestType type = state.get(ChestBlock.CHEST_TYPE);
                if (type == ChestType.LEFT) {
                    Direction facing = state.get(ChestBlock.FACING);
                    Direction attached = facing.rotateYClockwise();
                    worldPos = worldPos.add(Vec3d.of(attached.getVector()).multiply(0.5));
                }
            }
            
            // Relative position to camera
            float dx = (float) (worldPos.x - camPos.x);
            float dy = (float) (worldPos.y + 0.8 - camPos.y); // Slightly higher than block center for better visibility
            float dz = (float) (worldPos.z - camPos.z);

            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > maxDistSq) continue;

            // Project to view space
            Vector3f viewPos = new Vector3f(dx, dy, dz);
            rot.transform(viewPos);

            // In Minecraft's camera system, -Z is forward.
            // If viewPos.z is positive, it's behind the camera.
            if (viewPos.z >= 0) continue; 

            double depth = -viewPos.z;
            double ndcX = viewPos.x / (depth * tanHalfFov * aspect);
            double ndcY = viewPos.y / (depth * tanHalfFov);

            // Map to screen coordinates
            int sx = (int) ((ndcX + 1.0) * 0.5 * screenW);
            int sy = (int) ((1.0 - ndcY) * 0.5 * screenH);

            // Final screen bounds check
            if (sx < 0 || sx > screenW || sy < 0 || sy > screenH) continue;

            renderLabel(context, client, entry, sx, sy, Math.sqrt(distSq));
        }
    }

    private static void renderLabel(DrawContext context, MinecraftClient client, ChestEntry entry, float x, float y, double distance) {
        String label = entry.isRegistered() ? (entry.getDisplayName() + " [" + Math.round(distance) + "m]") : "? [" + Math.round(distance) + "m]";
        int textColor = entry.isRegistered() ? (entry.hasCustomName() ? GuiColors.ACCENT : 0xFFFFFFFF) : 0xFFCCCCCC;
        
        int width = client.textRenderer.getWidth(label);
        int halfWidth = width / 2;
        
        context.fill((int)x - halfWidth - 2, (int)y - 1, (int)x + halfWidth + 2, (int)y + 9, 0x80000000);
        context.drawText(client.textRenderer, label, (int)x - halfWidth, (int)y, textColor, false);
    }
}
