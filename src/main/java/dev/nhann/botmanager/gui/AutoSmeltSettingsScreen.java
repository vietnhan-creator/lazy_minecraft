package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.nodes.AutoSmeltNode;
import dev.nhann.botmanager.nodes.AutoSmeltNode.SmeltTarget;
import dev.nhann.botmanager.nodes.SmeltingUtils;
import java.util.List;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

public class AutoSmeltSettingsScreen extends Screen {
    private static final int PANEL_WIDTH = 360;
    private static final int PANEL_HEIGHT = 282;
    private static final int GRID_COLUMNS = 5;
    private static final int GRID_CELL_SIZE = 40;
    private static final int GRID_GAP = 10;
    private static final int GRID_TOP = 72;
    private static final int GRID_BOTTOM_PADDING = 72;
    private static final int TARGET_POPUP_WIDTH = 110;
    private static final int TARGET_POPUP_HEIGHT = 44;
    private static final int OPTIONS_POPUP_WIDTH = 138;
    private static final int OPTIONS_POPUP_HEIGHT = 92;

    private final Screen parent;
    private final AutoSmeltNode node;

    private boolean showOptionsPopup = false;
    private double scrollAmount = 0;

    private int editingTargetIndex = -1;
    private String targetAmountBuffer = "";
    private int targetPopupX = 0;
    private int targetPopupY = 0;

    private record Rect(int x, int y, int width, int height) {
        boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }
    }

    public AutoSmeltSettingsScreen(Screen parent, AutoSmeltNode node) {
        super(Text.literal("Auto Smelt Configuration"));
        this.parent = parent;
        this.node = node;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    protected void init() {
        clampScroll();
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xAA000000);

        int panelX = (width - PANEL_WIDTH) / 2;
        int panelY = (height - PANEL_HEIGHT) / 2;

        GuiRenderer.drawPanel(context, panelX, panelY, PANEL_WIDTH, PANEL_HEIGHT);
        GuiRenderer.drawOutline(context, panelX, panelY, PANEL_WIDTH, PANEL_HEIGHT, GuiColors.ACCENT);

        context.drawCenteredTextWithShadow(textRenderer, "Auto Smelt Setup", panelX + PANEL_WIDTH / 2, panelY + 10, GuiColors.ACCENT);
        context.drawText(textRenderer, "Click item to remove. Click badge to set amount.", panelX + 14, panelY + 26, GuiColors.TEXT_MUTED, false);
        context.drawText(
            textRenderer,
            "Station: " + node.getStationMode().getLabel() + " | Fuel: " + fuelSummary(),
            panelX + 14,
            panelY + 42,
            GuiColors.TEXT_MUTED,
            false
        );

        renderTargetGrid(context, panelX, panelY, mouseX, mouseY);
        renderFooter(context, panelX, panelY, mouseX, mouseY);

        if (showOptionsPopup) {
            renderOptionsPopup(context, panelX + PANEL_WIDTH - OPTIONS_POPUP_WIDTH - 12, panelY + PANEL_HEIGHT - OPTIONS_POPUP_HEIGHT - 38, mouseX, mouseY);
        }
        if (editingTargetIndex != -1) {
            renderTargetAmountPopup(context);
        }

        context.drawText(textRenderer, "Esc: Save & Close", panelX + 12, panelY + PANEL_HEIGHT - 14, GuiColors.TEXT_MUTED, false);
    }

    private void renderTargetGrid(DrawContext context, int panelX, int panelY, int mouseX, int mouseY) {
        List<SmeltTarget> targets = node.getTargets();
        int gridX = panelX + 18;
        int gridY = panelY + GRID_TOP;
        int cellPitch = GRID_CELL_SIZE + GRID_GAP;
        int visibleHeight = getVisibleGridHeight();
        int slotCount = Math.max(1, targets.size() + 1);
        int totalRows = (int) Math.ceil((double) slotCount / GRID_COLUMNS);
        int totalHeight = totalRows * cellPitch - GRID_GAP;
        int maxScroll = Math.max(0, totalHeight - visibleHeight);
        scrollAmount = MathHelper.clamp(scrollAmount, 0, maxScroll);

        context.enableScissor(panelX + 14, gridY, panelX + PANEL_WIDTH - 14, gridY + visibleHeight);
        for (int index = 0; index < slotCount; index++) {
            int row = index / GRID_COLUMNS;
            int col = index % GRID_COLUMNS;
            int slotX = gridX + col * cellPitch;
            int slotY = (int) (gridY + row * cellPitch - scrollAmount);

            if (slotY + GRID_CELL_SIZE < gridY || slotY > gridY + visibleHeight) {
                continue;
            }

            Rect slotRect = new Rect(slotX, slotY, GRID_CELL_SIZE, GRID_CELL_SIZE);
            boolean hovered = slotRect.contains(mouseX, mouseY);

            context.fill(slotX, slotY, slotX + GRID_CELL_SIZE, slotY + GRID_CELL_SIZE, hovered ? GuiColors.BG_LIGHT : 0x33FFFFFF);
            GuiRenderer.drawOutline(context, slotX, slotY, GRID_CELL_SIZE, GRID_CELL_SIZE, hovered ? GuiColors.ACCENT : 0x1AFFFFFF);

            if (index < targets.size()) {
                SmeltTarget target = targets.get(index);
                ItemStack previewStack = createPreviewStack(target.getItemId());
                if (!previewStack.isEmpty()) {
                    context.drawItem(previewStack, slotX + (GRID_CELL_SIZE - 16) / 2, slotY + (GRID_CELL_SIZE - 16) / 2);
                } else {
                    context.drawText(textRenderer, "?", slotX + GRID_CELL_SIZE / 2 - 2, slotY + GRID_CELL_SIZE / 2 - 4, GuiColors.ERROR, false);
                }

                Rect badgeRect = getAmountBadgeRect(slotX, slotY, target);
                boolean badgeHovered = badgeRect.contains(mouseX, mouseY);
                renderAmountBadge(context, badgeRect, target, badgeHovered);

                if (hovered) {
                    context.drawText(textRenderer, "X", slotX + GRID_CELL_SIZE - 8, slotY + 2, GuiColors.ERROR, false);
                    context.drawTooltip(
                        textRenderer,
                        List.of(
                            Text.literal(describeItem(target.getItemId())),
                            Text.literal("Amount: " + target.getAmount()),
                            Text.literal("Click badge: edit amount"),
                            Text.literal("Click slot: remove")
                        ),
                        mouseX,
                        mouseY
                    );
                } else if (badgeHovered) {
                    context.drawTooltip(textRenderer, List.of(Text.literal("Edit amount")), mouseX, mouseY);
                }
            } else {
                context.drawCenteredTextWithShadow(textRenderer, "+", slotX + GRID_CELL_SIZE / 2, slotY + GRID_CELL_SIZE / 2 - 4, hovered ? GuiColors.ACCENT : GuiColors.TEXT_MUTED);
                if (hovered) {
                    context.drawTooltip(textRenderer, List.of(Text.literal("Add smelt target")), mouseX, mouseY);
                }
            }
        }
        context.disableScissor();

        if (maxScroll > 0) {
            int barX = panelX + PANEL_WIDTH - 10;
            int barHeight = visibleHeight;
            int handleHeight = Math.max(18, (int) (barHeight * ((double) barHeight / Math.max(barHeight, totalHeight))));
            int handleY = gridY + (int) ((barHeight - handleHeight) * (scrollAmount / maxScroll));
            context.fill(barX, gridY, barX + 2, gridY + barHeight, 0x33FFFFFF);
            context.fill(barX, handleY, barX + 2, handleY + handleHeight, GuiColors.ACCENT);
        }
    }

    private void renderFooter(DrawContext context, int panelX, int panelY, int mouseX, int mouseY) {
        int footerY = panelY + PANEL_HEIGHT - 28;
        Rect fuelRect = new Rect(panelX + PANEL_WIDTH - 172, footerY, 46, 16);
        Rect clearRect = new Rect(panelX + PANEL_WIDTH - 118, footerY, 48, 16);
        Rect optionsRect = new Rect(panelX + PANEL_WIDTH - 62, footerY, 50, 16);

        renderButton(context, fuelRect, "Fuel", mouseX, mouseY, GuiColors.BG_LIGHT, GuiColors.ACCENT);
        renderButton(context, clearRect, "Clear", mouseX, mouseY, 0xAA662222, 0xFFAA4444);
        renderButton(context, optionsRect, "Options", mouseX, mouseY, GuiColors.BG_LIGHT, GuiColors.ACCENT);
    }

    private void renderOptionsPopup(DrawContext context, int x, int y, int mouseX, int mouseY) {
        GuiRenderer.drawPanel(context, x, y, OPTIONS_POPUP_WIDTH, OPTIONS_POPUP_HEIGHT);
        GuiRenderer.drawOutline(context, x, y, OPTIONS_POPUP_WIDTH, OPTIONS_POPUP_HEIGHT, GuiColors.ACCENT);

        renderOptionRow(context, new Rect(x + 6, y + 10, OPTIONS_POPUP_WIDTH - 12, 12), "Station", node.getStationMode().getLabel(), mouseX, mouseY);
        renderOptionRow(context, new Rect(x + 6, y + 28, OPTIONS_POPUP_WIDTH - 12, 12), "Fuel Mode", node.getFuelMode().getLabel(), mouseX, mouseY);
        renderOptionRow(context, new Rect(x + 6, y + 46, OPTIONS_POPUP_WIDTH - 12, 12), "Stop Missing", node.isStopOnMissing() ? "ON" : "OFF", mouseX, mouseY);
        renderOptionRow(context, new Rect(x + 6, y + 64, OPTIONS_POPUP_WIDTH - 12, 12), "Recycle", node.isRecycleWorkstation() ? "ON" : "OFF", mouseX, mouseY);
    }

    private void renderOptionRow(DrawContext context, Rect rect, String label, String value, int mouseX, int mouseY) {
        boolean hovered = rect.contains(mouseX, mouseY);
        context.drawText(textRenderer, label, rect.x(), rect.y(), hovered ? GuiColors.TEXT : GuiColors.TEXT_MUTED, false);
        context.drawText(
            textRenderer,
            value,
            rect.x() + rect.width() - textRenderer.getWidth(value),
            rect.y(),
            hovered ? GuiColors.ACCENT : GuiColors.TEXT,
            false
        );
    }

    private void renderTargetAmountPopup(DrawContext context) {
        Rect popupRect = getTargetPopupRect();
        GuiRenderer.drawPanel(context, popupRect.x(), popupRect.y(), TARGET_POPUP_WIDTH, TARGET_POPUP_HEIGHT);
        GuiRenderer.drawOutline(context, popupRect.x(), popupRect.y(), TARGET_POPUP_WIDTH, TARGET_POPUP_HEIGHT, GuiColors.ACCENT);
        context.drawText(textRenderer, "Amount", popupRect.x() + 6, popupRect.y() + 8, GuiColors.TEXT_MUTED, false);

        Rect inputRect = new Rect(popupRect.x() + 6, popupRect.y() + 22, TARGET_POPUP_WIDTH - 12, 14);
        context.fill(inputRect.x(), inputRect.y(), inputRect.x() + inputRect.width(), inputRect.y() + inputRect.height(), GuiColors.BG_LIGHT);
        GuiRenderer.drawOutline(context, inputRect.x(), inputRect.y(), inputRect.width(), inputRect.height(), GuiColors.ACCENT);
        context.drawText(textRenderer, formatInputBuffer(targetAmountBuffer), inputRect.x() + 4, inputRect.y() + 3, GuiColors.TEXT, false);
    }

    private void renderButton(DrawContext context, Rect rect, String label, int mouseX, int mouseY, int fillColor, int outlineColor) {
        boolean hovered = rect.contains(mouseX, mouseY);
        context.fill(rect.x(), rect.y(), rect.x() + rect.width(), rect.y() + rect.height(), hovered ? lighten(fillColor) : fillColor);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), hovered ? outlineColor : 0x55FFFFFF);
        context.drawCenteredTextWithShadow(textRenderer, label, rect.x() + rect.width() / 2, rect.y() + 4, GuiColors.TEXT);
    }

    private void renderAmountBadge(DrawContext context, Rect badgeRect, SmeltTarget target, boolean hovered) {
        context.fill(
            badgeRect.x(),
            badgeRect.y(),
            badgeRect.x() + badgeRect.width(),
            badgeRect.y() + badgeRect.height(),
            hovered ? GuiColors.ACCENT : 0xCC202020
        );
        GuiRenderer.drawOutline(context, badgeRect.x(), badgeRect.y(), badgeRect.width(), badgeRect.height(), hovered ? GuiColors.TEXT : 0x66FFFFFF);
        context.drawText(textRenderer, Integer.toString(target.getAmount()), badgeRect.x() + 3, badgeRect.y() + 2, GuiColors.TEXT, false);
    }

    private Rect getAmountBadgeRect(int slotX, int slotY, SmeltTarget target) {
        String label = Integer.toString(target.getAmount());
        int width = Math.max(12, textRenderer.getWidth(label) + 6);
        return new Rect(slotX + 3, slotY + GRID_CELL_SIZE - 13, width, 11);
    }

    private Rect getTargetPopupRect() {
        return new Rect(targetPopupX, targetPopupY, TARGET_POPUP_WIDTH, TARGET_POPUP_HEIGHT);
    }

    private String formatInputBuffer(String buffer) {
        String value = buffer == null ? "" : buffer;
        if ((System.currentTimeMillis() / 500) % 2 == 0) {
            value += "|";
        }
        return value;
    }

    private int lighten(int color) {
        int a = (color >> 24) & 0xFF;
        int r = Math.min(255, ((color >> 16) & 0xFF) + 18);
        int g = Math.min(255, ((color >> 8) & 0xFF) + 18);
        int b = Math.min(255, (color & 0xFF) + 18);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private ItemStack createPreviewStack(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return ItemStack.EMPTY;
        }
        try {
            Item item = Registries.ITEM.get(Identifier.of(itemId));
            if (item == null || item == Items.AIR) {
                return ItemStack.EMPTY;
            }
            return new ItemStack(item);
        } catch (Exception ignored) {
            return ItemStack.EMPTY;
        }
    }

    private String describeItem(String itemId) {
        ItemStack stack = createPreviewStack(itemId);
        return stack.isEmpty() ? itemId : stack.getName().getString();
    }

    private String fuelSummary() {
        return switch (node.getFuelMode()) {
            case AUTO -> "Auto";
            case EXACT -> {
                String exactFuel = node.getExactFuelItemId();
                yield exactFuel == null || exactFuel.isBlank() ? "Exact: none" : "Exact: " + describeItem(exactFuel);
            }
            case PREFERRED -> "Preferred: " + node.getPreferredFuelItems().size();
        };
    }

    private void clampScroll() {
        int slotCount = Math.max(1, node.getTargets().size() + 1);
        int totalRows = (int) Math.ceil((double) slotCount / GRID_COLUMNS);
        int totalHeight = totalRows * (GRID_CELL_SIZE + GRID_GAP) - GRID_GAP;
        int visibleHeight = getVisibleGridHeight();
        scrollAmount = MathHelper.clamp(scrollAmount, 0, Math.max(0, totalHeight - visibleHeight));
    }

    private void openTargetAmountEditor(int index, int mouseX, int mouseY) {
        if (index < 0 || index >= node.getTargets().size()) {
            return;
        }
        editingTargetIndex = index;
        targetAmountBuffer = Integer.toString(node.getTargets().get(index).getAmount());
        targetPopupX = MathHelper.clamp(mouseX - TARGET_POPUP_WIDTH / 2, 12, width - TARGET_POPUP_WIDTH - 12);
        targetPopupY = MathHelper.clamp(mouseY - TARGET_POPUP_HEIGHT - 6, 12, height - TARGET_POPUP_HEIGHT - 12);
    }

    private void commitTargetAmount() {
        if (editingTargetIndex < 0) {
            return;
        }
        int parsedAmount = 1;
        try {
            parsedAmount = Integer.parseInt(targetAmountBuffer.isBlank() ? "1" : targetAmountBuffer);
        } catch (NumberFormatException ignored) {
            parsedAmount = node.getTargets().get(editingTargetIndex).getAmount();
        }
        node.setTargetAmount(editingTargetIndex, parsedAmount);
        editingTargetIndex = -1;
        targetAmountBuffer = "";
    }

    private void cycleStationMode() {
        SmeltingUtils.StationMode[] values = SmeltingUtils.StationMode.values();
        int next = (node.getStationMode().ordinal() + 1) % values.length;
        node.setStationMode(values[next]);
    }

    private void cycleFuelMode() {
        SmeltingUtils.FuelMode[] values = SmeltingUtils.FuelMode.values();
        int next = (node.getFuelMode().ordinal() + 1) % values.length;
        node.setFuelMode(values[next]);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int panelX = (width - PANEL_WIDTH) / 2;
        int panelY = (height - PANEL_HEIGHT) / 2;

        if (editingTargetIndex != -1) {
            Rect popupRect = getTargetPopupRect();
            if (!popupRect.contains(mouseX, mouseY)) {
                commitTargetAmount();
            }
            return true;
        }

        if (showOptionsPopup) {
            int popupX = panelX + PANEL_WIDTH - OPTIONS_POPUP_WIDTH - 12;
            int popupY = panelY + PANEL_HEIGHT - OPTIONS_POPUP_HEIGHT - 38;
            Rect stationRect = new Rect(popupX + 6, popupY + 10, OPTIONS_POPUP_WIDTH - 12, 12);
            Rect fuelRect = new Rect(popupX + 6, popupY + 28, OPTIONS_POPUP_WIDTH - 12, 12);
            Rect stopRect = new Rect(popupX + 6, popupY + 46, OPTIONS_POPUP_WIDTH - 12, 12);
            Rect recycleRect = new Rect(popupX + 6, popupY + 64, OPTIONS_POPUP_WIDTH - 12, 12);

            if (stationRect.contains(mouseX, mouseY)) {
                cycleStationMode();
                return true;
            }
            if (fuelRect.contains(mouseX, mouseY)) {
                cycleFuelMode();
                return true;
            }
            if (stopRect.contains(mouseX, mouseY)) {
                node.setStopOnMissing(!node.isStopOnMissing());
                return true;
            }
            if (recycleRect.contains(mouseX, mouseY)) {
                node.setRecycleWorkstation(!node.isRecycleWorkstation());
                return true;
            }
            if (mouseX < popupX || mouseX > popupX + OPTIONS_POPUP_WIDTH || mouseY < popupY || mouseY > popupY + OPTIONS_POPUP_HEIGHT) {
                showOptionsPopup = false;
            }
            return true;
        }

        int footerY = panelY + PANEL_HEIGHT - 28;
        Rect fuelRect = new Rect(panelX + PANEL_WIDTH - 172, footerY, 46, 16);
        Rect clearRect = new Rect(panelX + PANEL_WIDTH - 118, footerY, 48, 16);
        Rect optionsRect = new Rect(panelX + PANEL_WIDTH - 62, footerY, 50, 16);

        if (fuelRect.contains(mouseX, mouseY)) {
            if (client != null) {
                client.setScreen(new FuelPickerScreen(this, node));
            }
            return true;
        }
        if (clearRect.contains(mouseX, mouseY)) {
            node.clearTargets();
            clampScroll();
            return true;
        }
        if (optionsRect.contains(mouseX, mouseY)) {
            showOptionsPopup = !showOptionsPopup;
            return true;
        }

        int gridX = panelX + 18;
        int gridY = panelY + GRID_TOP;
        int cellPitch = GRID_CELL_SIZE + GRID_GAP;
        int visibleHeight = getVisibleGridHeight();
        int slotCount = Math.max(1, node.getTargets().size() + 1);

        for (int index = 0; index < slotCount; index++) {
            int row = index / GRID_COLUMNS;
            int col = index % GRID_COLUMNS;
            int slotX = gridX + col * cellPitch;
            int slotY = (int) (gridY + row * cellPitch - scrollAmount);
            if (slotY + GRID_CELL_SIZE < gridY || slotY > gridY + visibleHeight) {
                continue;
            }

            Rect slotRect = new Rect(slotX, slotY, GRID_CELL_SIZE, GRID_CELL_SIZE);
            if (!slotRect.contains(mouseX, mouseY)) {
                continue;
            }

            if (index < node.getTargets().size()) {
                Rect badgeRect = getAmountBadgeRect(slotX, slotY, node.getTargets().get(index));
                if (badgeRect.contains(mouseX, mouseY)) {
                    openTargetAmountEditor(index, (int) mouseX, (int) mouseY);
                } else {
                    node.removeTarget(index);
                    clampScroll();
                }
            } else if (client != null) {
                client.setScreen(new SmeltableItemPickerScreen(this, node.getStationMode(), node::addTargetItem));
            }
            return true;
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        scrollAmount = MathHelper.clamp(scrollAmount - verticalAmount * 20, 0, Double.MAX_VALUE);
        clampScroll();
        return true;
    }

    private int getVisibleGridHeight() {
        return Math.max(40, PANEL_HEIGHT - GRID_TOP - GRID_BOTTOM_PADDING);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (editingTargetIndex != -1) {
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                if (!targetAmountBuffer.isEmpty()) {
                    targetAmountBuffer = targetAmountBuffer.substring(0, targetAmountBuffer.length() - 1);
                }
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                commitTargetAmount();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                editingTargetIndex = -1;
                targetAmountBuffer = "";
                return true;
            }
        } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (showOptionsPopup) {
                showOptionsPopup = false;
                return true;
            }
            if (client != null) {
                client.setScreen(parent);
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (editingTargetIndex != -1) {
            if (Character.isDigit(chr)) {
                targetAmountBuffer += chr;
            }
            return true;
        }
        return super.charTyped(chr, modifiers);
    }
}
