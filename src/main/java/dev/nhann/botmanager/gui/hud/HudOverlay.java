package dev.nhann.botmanager.gui.hud;

import dev.nhann.botmanager.gui.EspRenderer;
import dev.nhann.botmanager.gui.GuiColors;
import dev.nhann.botmanager.gui.GuiRenderer;
import dev.nhann.botmanager.nodes.PipelineNode;
import dev.nhann.botmanager.orchestrator.Orchestrator;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;

public final class HudOverlay {
    private HudOverlay() {
    }

    public static void render(DrawContext context, Orchestrator orchestrator, RenderTickCounter tickCounter) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) {
            return;
        }

        // Render stable 2D nametags
        // Render stable 2D nametags with full frame delta for HUD
        EspRenderer.renderNametags(context, 1.0f);


        if (orchestrator.getState() != Orchestrator.State.RUNNING) {
            return;
        }

        int x = 8;
        int y = 8;
        int width = 220;
        int height = 72; // Increased height for more stats
        GuiRenderer.drawPanel(context, x, y, width, height);

        context.drawText(client.textRenderer, "BotManager [RUNNING]", x + 8, y + 8, GuiColors.ACCENT, false);
        
        long elapsedMillis = System.currentTimeMillis() - orchestrator.getSessionStartTime();
        String duration = formatDuration(elapsedMillis);
        context.drawText(client.textRenderer, "Time: " + duration, x + 8, y + 22, GuiColors.TEXT, false);
        context.drawText(client.textRenderer, "Mined: " + orchestrator.getBlocksMined(), x + 8, y + 36, GuiColors.SUCCESS, false);

        PipelineNode currentNode = orchestrator.getCurrentNode();
        String detail = currentNode != null ? currentNode.getStatusDetail() : "Working...";
        context.drawText(client.textRenderer, detail, x + 8, y + 50, GuiColors.TEXT_MUTED, false);
    }

    private static String formatDuration(long millis) {
        long seconds = (millis / 1000) % 60;
        long minutes = (millis / (1000 * 60)) % 60;
        long hours = (millis / (1000 * 60 * 60));
        return String.format("%02d:%02d:%02d", hours, minutes, seconds);
    }
}
