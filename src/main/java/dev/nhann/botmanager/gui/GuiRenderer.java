package dev.nhann.botmanager.gui;

import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;

public final class GuiRenderer {
    private GuiRenderer() {
    }

    public static void drawPanel(DrawContext context, int x, int y, int width, int height) {
        context.fill(x, y, x + width, y + height, GuiColors.BG);
        drawOutline(context, x, y, width, height, GuiColors.BORDER);
    }

    public static void drawOutline(DrawContext context, int x, int y, int width, int height, int color) {
        context.fill(x, y, x + width, y + 1, color);
        context.fill(x, y + height - 1, x + width, y + height, color);
        context.fill(x, y, x + 1, y + height, color);
        context.fill(x + width - 1, y, x + width, y + height, color);
    }

    public static void drawButton(DrawContext context, TextRenderer textRenderer, Rect rect, String label, boolean active, boolean hovered) {
        int fill = active ? GuiColors.ACCENT_DIM : hovered ? GuiColors.BG_LIGHT : GuiColors.BG;
        int textColor = active ? GuiColors.ACCENT : GuiColors.TEXT;
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), fill);
        drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), active ? GuiColors.ACCENT : GuiColors.BORDER);
        int textY = rect.y() + (rect.height() - textRenderer.fontHeight) / 2;
        int maxTextWidth = rect.width() - 8;
        if (textRenderer.getWidth(label) <= maxTextWidth) {
            int textX = rect.x() + (rect.width() - textRenderer.getWidth(label)) / 2;
            context.drawText(textRenderer, label, textX, textY, textColor, false);
            return;
        }

        drawTextWithClipping(context, textRenderer, label, rect.x() + 4, textY, maxTextWidth, textColor);
    }

    public static int drawLabelValue(
        DrawContext context,
        TextRenderer textRenderer,
        int x,
        int y,
        String label,
        String value
    ) {
        context.drawText(textRenderer, label, x, y, GuiColors.TEXT_MUTED, false);
        context.drawText(textRenderer, value, x + 120, y, GuiColors.TEXT, false);
        return textRenderer.fontHeight;
    }

    public static void drawTextWithClipping(DrawContext context, TextRenderer textRenderer, String text, int x, int y, int maxWidth, int color) {
        if (textRenderer.getWidth(text) <= maxWidth) {
            context.drawText(textRenderer, text, x, y, color, false);
        } else {
            String dots = "...";
            String clipped = "";
            for (int i = 0; i < text.length(); i++) {
                String test = text.substring(0, i) + dots;
                if (textRenderer.getWidth(test) > maxWidth) {
                    break;
                }
                clipped = text.substring(0, i) + dots;
            }
            context.drawText(textRenderer, clipped, x, y, color, false);
        }
    }

    public static void drawMarqueeText(DrawContext context, TextRenderer textRenderer, String text, int x, int y, int maxWidth, int color, boolean hovered) {
        int textWidth = textRenderer.getWidth(text);
        if (textWidth <= maxWidth || !hovered) {
            drawTextWithClipping(context, textRenderer, text, x, y, maxWidth, color);
            return;
        }

        // Marquee logic
        long now = System.currentTimeMillis();
        int period = 5000; 
        int pause = 1000;
        int t = (int) (now % period);
        
        int scroll = 0;
        int over = textWidth - maxWidth + 20;
        if (t > pause && t < period - 500) {
            float progress = (float) (t - pause) / (period - pause - 500);
            scroll = (int) (progress * over);
        }

        context.enableScissor(x, y, x + maxWidth, y + textRenderer.fontHeight + 2);
        context.drawText(textRenderer, text, x - scroll, y, color, false);
        context.disableScissor();
    }

    public static void drawStyledSettingRow(DrawContext context, TextRenderer textRenderer, int x, int y, int width, String label, String value, boolean hovered, boolean focused, boolean isAction) {
        // Label on left
        context.drawText(textRenderer, label, x, y + (20 - textRenderer.fontHeight) / 2, GuiColors.TEXT_MUTED, false);
        
        // Button box on right (Fixed width 100)
        int btnW = 100;
        int btnX = x + width - btnW;
        Rect rect = new Rect(btnX, y, btnW, 20);
        
        int fill = focused ? GuiColors.ACCENT_DIM : (hovered ? (isAction ? GuiColors.ACCENT_DIM : GuiColors.BG_LIGHT) : GuiColors.BG);
        int borderColor = (focused || (isAction && hovered)) ? GuiColors.ACCENT : GuiColors.BORDER;
        int textColor = (focused || isAction) ? GuiColors.ACCENT : GuiColors.TEXT;
        
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), fill);
        drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), borderColor);
        
        // Value centered in box
        String displayValue = value;
        if (value.matches("-?\\d+\\.\\d+")) {
            try {
                double d = Double.parseDouble(value);
                displayValue = String.format("%.2f", d);
            } catch (Exception ignored) {}
        }
        
        if (focused && !isAction && (System.currentTimeMillis() / 500) % 2 == 0) displayValue += "|";
        
        int textWidth = textRenderer.getWidth(displayValue);
        int tx = btnX + (btnW - textWidth) / 2;
        int ty = y + (20 - textRenderer.fontHeight) / 2;
        
        if (textWidth > btnW - 8) {
            drawMarqueeText(context, textRenderer, displayValue, btnX + 4, ty, btnW - 8, textColor, hovered || focused);
        } else {
            context.drawText(textRenderer, displayValue, tx, ty, textColor, false);
        }
    }

    public static record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < right() && mouseY >= y && mouseY < bottom();
        }
    }
}
