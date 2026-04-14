package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.nodes.AutoCraftNode;
import dev.nhann.botmanager.nodes.AutoCraftNode.CraftTarget;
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

public class AutoCraftSettingsScreen extends Screen {
    private static final int PANEL_WIDTH = 340;
    private static final int PANEL_HEIGHT = 260;
    private static final int GRID_COLUMNS = 5;
    private static final int GRID_CELL_SIZE = 40;
    private static final int GRID_GAP = 10;
    private static final int GRID_TOP = 58;
    private static final int GRID_BOTTOM_PADDING = 72;
    private static final int TARGET_POPUP_WIDTH = 110;
    private static final int TARGET_POPUP_HEIGHT = 44;

    private final Screen parent;
    private final AutoCraftNode node;

    private boolean showSettingsPopup = false;
    private String defaultCountBuffer = "";
    private boolean focusingDefaultCount = false;
    private double scrollAmount = 0;

    private int editingTargetIndex = -1;
    private String targetCountBuffer = "";
    private int targetPopupX = 0;
    private int targetPopupY = 0;

    private record Rect(int x, int y, int width, int height) {
        boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }
    }

    public AutoCraftSettingsScreen(Screen parent, AutoCraftNode node) {
        super(Text.literal("Auto Craft Configuration"));
        this.parent = parent;
        this.node = node;
        this.defaultCountBuffer = Integer.toString(node.getMaxCraftsEach());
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

        context.drawCenteredTextWithShadow(textRenderer, "Auto Craft Setup", panelX + PANEL_WIDTH / 2, panelY + 10, GuiColors.ACCENT);
        context.drawText(textRenderer, "Click item to remove. Click badge to set amount.", panelX + 14, panelY + 26, GuiColors.TEXT_MUTED, false);

        renderTargetGrid(context, panelX, panelY, mouseX, mouseY);
        renderFooter(context, panelX, panelY, mouseX, mouseY);

        if (showSettingsPopup) {
            renderSettingsPopup(context, panelX + PANEL_WIDTH - 132, panelY + PANEL_HEIGHT - 118, mouseX, mouseY);
        }
        if (editingTargetIndex != -1) {
            renderTargetCountPopup(context, mouseX, mouseY);
        }

        context.drawText(textRenderer, "Esc: Save & Close", panelX + 12, panelY + PANEL_HEIGHT - 14, GuiColors.TEXT_MUTED, false);
    }

    private void renderTargetGrid(DrawContext context, int panelX, int panelY, int mouseX, int mouseY) {
        List<CraftTarget> targets = node.getTargets();
        int gridX = panelX + 18;
        int gridY = panelY + GRID_TOP;
        int cellSize = GRID_CELL_SIZE;
        int cellPitch = cellSize + GRID_GAP;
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

            if (slotY + cellSize < gridY || slotY > gridY + visibleHeight) {
                continue;
            }

            Rect slotRect = new Rect(slotX, slotY, cellSize, cellSize);
            boolean hovered = slotRect.contains(mouseX, mouseY);

            context.fill(slotX, slotY, slotX + cellSize, slotY + cellSize, hovered ? GuiColors.BG_LIGHT : 0x33FFFFFF);
            GuiRenderer.drawOutline(context, slotX, slotY, cellSize, cellSize, hovered ? GuiColors.ACCENT : 0x1AFFFFFF);

            if (index < targets.size()) {
                CraftTarget target = targets.get(index);
                ItemStack stack = createPreviewStack(target.getItemId());
                if (!stack.isEmpty()) {
                    context.drawItem(stack, slotX + (cellSize - 16) / 2, slotY + (cellSize - 16) / 2);
                } else {
                    context.drawText(textRenderer, "?", slotX + cellSize / 2 - 2, slotY + cellSize / 2 - 4, 0xFFFF4444, false);
                }

                Rect badgeRect = getCountBadgeRect(slotX, slotY, target);
                boolean badgeHovered = badgeRect.contains(mouseX, mouseY);
                renderCountBadge(context, badgeRect, target, badgeHovered);

                if (hovered) {
                    context.drawText(textRenderer, "X", slotX + cellSize - 8, slotY + 2, 0xFFFF6666, false);
                    context.drawTooltip(
                        textRenderer,
                        List.of(
                            Text.literal(describeItem(target.getItemId())),
                            Text.literal("Amount: " + formatCraftCount(target.getCraftCount())),
                            Text.literal("Click badge: edit amount"),
                            Text.literal("Click slot: remove")
                        ),
                        mouseX,
                        mouseY
                    );
                } else if (badgeHovered) {
                    context.drawTooltip(
                        textRenderer,
                        List.of(
                            Text.literal(describeItem(target.getItemId())),
                            Text.literal("Edit amount")
                        ),
                        mouseX,
                        mouseY
                    );
                }
            } else {
                context.drawCenteredTextWithShadow(textRenderer, "+", slotX + cellSize / 2, slotY + cellSize / 2 - 4, hovered ? GuiColors.ACCENT : GuiColors.TEXT_MUTED);
                if (hovered) {
                    context.drawTooltip(textRenderer, List.of(Text.literal("Add craft target")), mouseX, mouseY);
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
        Rect clearRect = new Rect(panelX + PANEL_WIDTH - 118, footerY, 48, 16);
        Rect optionsRect = new Rect(panelX + PANEL_WIDTH - 62, footerY, 50, 16);

        renderButton(context, clearRect, "Clear", mouseX, mouseY, 0xAA662222, 0xFFAA4444);
        renderButton(context, optionsRect, "Options", mouseX, mouseY, GuiColors.BG_LIGHT, GuiColors.ACCENT);
    }

    private void renderSettingsPopup(DrawContext context, int x, int y, int mouseX, int mouseY) {
        int popupWidth = 118;
        int popupHeight = 86;
        GuiRenderer.drawPanel(context, x, y, popupWidth, popupHeight);
        GuiRenderer.drawOutline(context, x, y, popupWidth, popupHeight, GuiColors.ACCENT);

        context.drawText(textRenderer, "Default Amount", x + 6, y + 10, GuiColors.TEXT_MUTED, false);
        Rect inputRect = new Rect(x + 6, y + 24, popupWidth - 12, 14);
        context.fill(inputRect.x(), inputRect.y(), inputRect.x() + inputRect.width(), inputRect.y() + inputRect.height(), GuiColors.BG_LIGHT);
        GuiRenderer.drawOutline(context, inputRect.x(), inputRect.y(), inputRect.width(), inputRect.height(), focusingDefaultCount ? GuiColors.ACCENT : 0x55FFFFFF);
        context.drawText(textRenderer, formatInputBuffer(defaultCountBuffer, focusingDefaultCount), inputRect.x() + 4, inputRect.y() + 3, GuiColors.TEXT, false);

        renderToggle(context, new Rect(x + 6, y + 46, popupWidth - 12, 12), "Stop Missing", node.isStopOnMissing(), mouseX, mouseY);
        renderToggle(context, new Rect(x + 6, y + 62, popupWidth - 12, 12), "Recycle Table", node.isRecycleTable(), mouseX, mouseY);
    }

    private void renderTargetCountPopup(DrawContext context, int mouseX, int mouseY) {
        Rect popupRect = getTargetPopupRect();
        int popupX = popupRect.x();
        int popupY = popupRect.y();

        GuiRenderer.drawPanel(context, popupX, popupY, TARGET_POPUP_WIDTH, TARGET_POPUP_HEIGHT);
        GuiRenderer.drawOutline(context, popupX, popupY, TARGET_POPUP_WIDTH, TARGET_POPUP_HEIGHT, GuiColors.ACCENT);
        context.drawText(textRenderer, "Amount", popupX + 6, popupY + 8, GuiColors.TEXT_MUTED, false);
        context.drawText(textRenderer, "0 = infinite", popupX + 50, popupY + 8, GuiColors.TEXT_MUTED, false);

        Rect inputRect = new Rect(popupX + 6, popupY + 22, TARGET_POPUP_WIDTH - 12, 14);
        context.fill(inputRect.x(), inputRect.y(), inputRect.x() + inputRect.width(), inputRect.y() + inputRect.height(), GuiColors.BG_LIGHT);
        GuiRenderer.drawOutline(context, inputRect.x(), inputRect.y(), inputRect.width(), inputRect.height(), GuiColors.ACCENT);
        context.drawText(textRenderer, formatInputBuffer(targetCountBuffer, true), inputRect.x() + 4, inputRect.y() + 3, GuiColors.TEXT, false);
    }

    private void renderToggle(DrawContext context, Rect rect, String label, boolean value, int mouseX, int mouseY) {
        boolean hovered = rect.contains(mouseX, mouseY);
        context.drawText(textRenderer, label, rect.x(), rect.y(), hovered ? GuiColors.TEXT : GuiColors.TEXT_MUTED, false);
        String state = value ? "ON" : "OFF";
        int stateX = rect.x() + rect.width() - textRenderer.getWidth(state);
        context.drawText(textRenderer, state, stateX, rect.y(), value ? 0xFF6DFF8A : 0xFFFF7777, false);
    }

    private void renderButton(DrawContext context, Rect rect, String label, int mouseX, int mouseY, int fillColor, int outlineColor) {
        boolean hovered = rect.contains(mouseX, mouseY);
        context.fill(rect.x(), rect.y(), rect.x() + rect.width(), rect.y() + rect.height(), hovered ? lighten(fillColor) : fillColor);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), hovered ? outlineColor : 0x55FFFFFF);
        context.drawCenteredTextWithShadow(textRenderer, label, rect.x() + rect.width() / 2, rect.y() + 4, GuiColors.TEXT);
    }

    private void renderCountBadge(DrawContext context, Rect badgeRect, CraftTarget target, boolean hovered) {
        context.fill(
            badgeRect.x(),
            badgeRect.y(),
            badgeRect.x() + badgeRect.width(),
            badgeRect.y() + badgeRect.height(),
            hovered ? GuiColors.ACCENT : 0xCC202020
        );
        GuiRenderer.drawOutline(context, badgeRect.x(), badgeRect.y(), badgeRect.width(), badgeRect.height(), hovered ? GuiColors.TEXT : 0x66FFFFFF);
        context.drawText(textRenderer, formatCraftCount(target.getCraftCount()), badgeRect.x() + 3, badgeRect.y() + 2, GuiColors.TEXT, false);
    }

    private Rect getCountBadgeRect(int slotX, int slotY, CraftTarget target) {
        String label = formatCraftCount(target.getCraftCount());
        int width = Math.max(12, textRenderer.getWidth(label) + 6);
        return new Rect(slotX + 3, slotY + GRID_CELL_SIZE - 13, width, 11);
    }

    private String formatCraftCount(int craftCount) {
        return craftCount == 0 ? "INF" : Integer.toString(craftCount);
    }

    private String formatInputBuffer(String buffer, boolean focused) {
        String value = buffer == null ? "" : buffer;
        if (focused && (System.currentTimeMillis() / 500) % 2 == 0) {
            value += "|";
        }
        return value;
    }

    private ItemStack createPreviewStack(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return ItemStack.EMPTY;
        }
        try {
            Item item = Registries.ITEM.get(Identifier.of(itemId));
            if (item == Items.AIR) {
                return ItemStack.EMPTY;
            }
            return new ItemStack(item);
        } catch (Exception exception) {
            return ItemStack.EMPTY;
        }
    }

    private String describeItem(String itemId) {
        ItemStack stack = createPreviewStack(itemId);
        return stack.isEmpty() ? itemId : stack.getName().getString();
    }

    private int lighten(int color) {
        int alpha = (color >>> 24) & 0xFF;
        int red = Math.min(255, ((color >>> 16) & 0xFF) + 18);
        int green = Math.min(255, ((color >>> 8) & 0xFF) + 18);
        int blue = Math.min(255, (color & 0xFF) + 18);
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    private void clampScroll() {
        int slotCount = Math.max(1, node.getTargets().size() + 1);
        int totalRows = (int) Math.ceil((double) slotCount / GRID_COLUMNS);
        int totalHeight = totalRows * (GRID_CELL_SIZE + GRID_GAP) - GRID_GAP;
        int visibleHeight = getVisibleGridHeight();
        scrollAmount = MathHelper.clamp(scrollAmount, 0, Math.max(0, totalHeight - visibleHeight));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int panelX = (width - PANEL_WIDTH) / 2;
        int panelY = (height - PANEL_HEIGHT) / 2;

        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        if (editingTargetIndex != -1) {
            Rect popupRect = getTargetPopupRect();
            Rect inputRect = new Rect(popupRect.x() + 6, popupRect.y() + 22, TARGET_POPUP_WIDTH - 12, 14);
            if (!inputRect.contains(mouseX, mouseY)) {
                closeTargetEditor();
            } else {
                return true;
            }
        }

        Rect clearRect = new Rect(panelX + PANEL_WIDTH - 118, panelY + PANEL_HEIGHT - 28, 48, 16);
        Rect optionsRect = new Rect(panelX + PANEL_WIDTH - 62, panelY + PANEL_HEIGHT - 28, 50, 16);
        if (clearRect.contains(mouseX, mouseY)) {
            node.clearTargets();
            clampScroll();
            return true;
        }
        if (optionsRect.contains(mouseX, mouseY)) {
            showSettingsPopup = !showSettingsPopup;
            if (!showSettingsPopup) {
                focusingDefaultCount = false;
            }
            return true;
        }

        if (showSettingsPopup) {
            int popupX = panelX + PANEL_WIDTH - 132;
            int popupY = panelY + PANEL_HEIGHT - 118;
            Rect inputRect = new Rect(popupX + 6, popupY + 24, 106, 14);
            if (inputRect.contains(mouseX, mouseY)) {
                focusingDefaultCount = true;
                return true;
            }
            focusingDefaultCount = false;

            Rect stopRect = new Rect(popupX + 6, popupY + 46, 106, 12);
            Rect recycleRect = new Rect(popupX + 6, popupY + 62, 106, 12);
            if (stopRect.contains(mouseX, mouseY)) {
                node.setStopOnMissing(!node.isStopOnMissing());
                return true;
            }
            if (recycleRect.contains(mouseX, mouseY)) {
                node.setRecycleTable(!node.isRecycleTable());
                return true;
            }
        }

        List<CraftTarget> targets = node.getTargets();
        int gridX = panelX + 18;
        int gridY = panelY + GRID_TOP;
        int visibleHeight = getVisibleGridHeight();
        int slotCount = Math.max(1, targets.size() + 1);
        int cellPitch = GRID_CELL_SIZE + GRID_GAP;

        for (int index = 0; index < slotCount; index++) {
            int row = index / GRID_COLUMNS;
            int col = index % GRID_COLUMNS;
            int slotX = gridX + col * cellPitch;
            int slotY = (int) (gridY + row * cellPitch - scrollAmount);
            Rect slotRect = new Rect(slotX, slotY, GRID_CELL_SIZE, GRID_CELL_SIZE);

            if (slotY + GRID_CELL_SIZE < gridY || slotY > gridY + visibleHeight || !slotRect.contains(mouseX, mouseY)) {
                continue;
            }

            if (index < targets.size()) {
                Rect badgeRect = getCountBadgeRect(slotX, slotY, targets.get(index));
                if (badgeRect.contains(mouseX, mouseY)) {
                    openTargetEditor(index, slotX, slotY);
                } else {
                    node.removeTarget(index);
                    if (editingTargetIndex == index) {
                        closeTargetEditor();
                    } else if (editingTargetIndex > index) {
                        editingTargetIndex--;
                    }
                    clampScroll();
                }
            } else {
                client.setScreen(new ItemPickerScreen(this, node::addTargetItem));
            }
            return true;
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        int slotCount = Math.max(1, node.getTargets().size() + 1);
        int totalRows = (int) Math.ceil((double) slotCount / GRID_COLUMNS);
        int totalHeight = totalRows * (GRID_CELL_SIZE + GRID_GAP) - GRID_GAP;
        int visibleHeight = getVisibleGridHeight();
        int maxScroll = Math.max(0, totalHeight - visibleHeight);
        scrollAmount = MathHelper.clamp(scrollAmount - verticalAmount * 18, 0, maxScroll);
        return true;
    }

    private int getVisibleGridHeight() {
        return Math.max(40, PANEL_HEIGHT - GRID_TOP - GRID_BOTTOM_PADDING);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (editingTargetIndex != -1) {
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                if (!targetCountBuffer.isEmpty()) {
                    targetCountBuffer = targetCountBuffer.substring(0, targetCountBuffer.length() - 1);
                    applyTargetCountBuffer();
                }
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_ESCAPE) {
                closeTargetEditor();
                return true;
            }
        }

        if (focusingDefaultCount) {
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                if (!defaultCountBuffer.isEmpty()) {
                    defaultCountBuffer = defaultCountBuffer.substring(0, defaultCountBuffer.length() - 1);
                    applyDefaultCountBuffer();
                }
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                focusingDefaultCount = false;
                return true;
            }
        }

        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (showSettingsPopup) {
                showSettingsPopup = false;
                focusingDefaultCount = false;
                return true;
            }
            client.setScreen(parent);
            return true;
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (!Character.isDigit(chr)) {
            return super.charTyped(chr, modifiers);
        }

        if (editingTargetIndex != -1) {
            if (targetCountBuffer.length() < 3) {
                targetCountBuffer += chr;
                applyTargetCountBuffer();
            }
            return true;
        }

        if (focusingDefaultCount) {
            if (defaultCountBuffer.length() < 3) {
                defaultCountBuffer += chr;
                applyDefaultCountBuffer();
            }
            return true;
        }

        return super.charTyped(chr, modifiers);
    }

    private void openTargetEditor(int index, int slotX, int slotY) {
        editingTargetIndex = index;
        targetCountBuffer = Integer.toString(node.getTargets().get(index).getCraftCount());
        targetPopupX = slotX + GRID_CELL_SIZE + 4;
        targetPopupY = slotY - 4;
    }

    private void closeTargetEditor() {
        applyTargetCountBuffer();
        editingTargetIndex = -1;
    }

    private void applyTargetCountBuffer() {
        if (editingTargetIndex < 0 || editingTargetIndex >= node.getTargets().size()) {
            return;
        }
        int craftCount = parseCount(targetCountBuffer, 0);
        node.setTargetCraftCount(editingTargetIndex, craftCount);
    }

    private Rect getTargetPopupRect() {
        int popupX = MathHelper.clamp(targetPopupX, 10, width - TARGET_POPUP_WIDTH - 10);
        int popupY = MathHelper.clamp(targetPopupY, 10, height - TARGET_POPUP_HEIGHT - 10);
        return new Rect(popupX, popupY, TARGET_POPUP_WIDTH, TARGET_POPUP_HEIGHT);
    }

    private void applyDefaultCountBuffer() {
        int defaultCount = Math.max(1, parseCount(defaultCountBuffer, 1));
        node.setMaxCraftsEach(defaultCount);
        defaultCountBuffer = Integer.toString(node.getMaxCraftsEach());
    }

    private int parseCount(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return MathHelper.clamp(Integer.parseInt(value), 0, 999);
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }
}
