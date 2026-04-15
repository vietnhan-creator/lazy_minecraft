package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.nodes.AutoCraftNode;
import dev.nhann.botmanager.nodes.AutoCraftNode.CraftGoalMode;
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
    private static final int PANEL_WIDTH = 486;
    private static final int PANEL_HEIGHT = 340;
    private static final int LEFT_COLUMN_WIDTH = 174;
    private static final int CARD_GAP = 12;
    private static final int GRID_COLUMNS = 3;
    private static final int GRID_CELL_SIZE = 42;
    private static final int GRID_GAP = 10;
    private static final int GRID_TOP_PADDING = 52;
    private static final int GRID_BOTTOM_PADDING = 24;
    private static final int TARGET_CARD_HEIGHT = 150;
    private static final int BEHAVIOR_CARD_HEIGHT = 66;
    private static final int ADVANCED_HEADER_HEIGHT = 22;
    private static final int ADVANCED_BODY_HEIGHT = 30;
    private static final int PRESET_BUTTON_WIDTH = 30;
    private static final int PRESET_BUTTON_HEIGHT = 16;

    private final Screen parent;
    private final AutoCraftNode node;

    private int selectedTargetIndex = -1;
    private double gridScroll = 0;
    private boolean amountFocused = false;
    private boolean advancedExpanded = false;
    private String amountBuffer = "";

    private record Rect(int x, int y, int width, int height) {
        int right() {
            return x + width;
        }

        int bottom() {
            return y + height;
        }

        boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < right() && mouseY >= y && mouseY < bottom();
        }
    }

    public AutoCraftSettingsScreen(Screen parent, AutoCraftNode node) {
        super(Text.literal("Auto Craft Settings"));
        this.parent = parent;
        this.node = node;
    }

    @Override
    protected void init() {
        clampSelection();
        clampGridScroll();
        syncAmountBuffer();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        commitAmountBuffer();
        if (client != null) {
            client.setScreen(parent);
        }
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xAA000000);

        Rect panel = getPanelRect();
        Rect gridCard = getGridCardRect(panel);
        Rect targetCard = getTargetCardRect(panel);
        Rect behaviorCard = getBehaviorCardRect(panel);
        Rect advancedCard = getAdvancedCardRect(panel);

        GuiRenderer.drawPanel(context, panel.x(), panel.y(), panel.width(), panel.height());
        GuiRenderer.drawOutline(context, panel.x(), panel.y(), panel.width(), panel.height(), GuiColors.ACCENT);

        context.drawCenteredTextWithShadow(textRenderer, "Auto Craft Settings", panel.x() + panel.width() / 2, panel.y() + 10, GuiColors.ACCENT);
        drawWrappedText(
            context,
            "Choose craft targets on the left, then adjust the selected target here.",
            panel.x() + 16,
            panel.y() + 26,
            panel.width() - 32,
            GuiColors.TEXT_MUTED
        );

        renderGridCard(context, gridCard, mouseX, mouseY);
        renderTargetCard(context, targetCard, mouseX, mouseY);
        renderBehaviorCard(context, behaviorCard, mouseX, mouseY);
        renderAdvancedCard(context, advancedCard, mouseX, mouseY);

        context.drawText(textRenderer, "Esc to save and close", panel.x() + 16, panel.bottom() - 14, GuiColors.TEXT_MUTED, false);
    }

    private void renderGridCard(DrawContext context, Rect rect, int mouseX, int mouseY) {
        drawCard(context, rect, "Targets");
        drawWrappedText(
            context,
            "Click a target to edit it. Use + to add another target.",
            rect.x() + 10,
            rect.y() + 28,
            rect.width() - 24,
            GuiColors.TEXT_MUTED
        );

        int gridX = rect.x() + 10;
        int gridY = rect.y() + GRID_TOP_PADDING;
        int visibleHeight = rect.height() - GRID_TOP_PADDING - GRID_BOTTOM_PADDING;
        int slotCount = Math.max(1, node.getTargets().size() + 1);
        int cellPitch = GRID_CELL_SIZE + GRID_GAP;
        int totalRows = (int) Math.ceil((double) slotCount / GRID_COLUMNS);
        int totalHeight = totalRows * cellPitch - GRID_GAP;
        int maxScroll = Math.max(0, totalHeight - visibleHeight);
        gridScroll = MathHelper.clamp(gridScroll, 0, maxScroll);

        context.enableScissor(rect.x() + 8, gridY, rect.right() - 8, gridY + visibleHeight);
        for (int index = 0; index < slotCount; index++) {
            int row = index / GRID_COLUMNS;
            int col = index % GRID_COLUMNS;
            int slotX = gridX + col * cellPitch;
            int slotY = (int) (gridY + row * cellPitch - gridScroll);

            if (slotY + GRID_CELL_SIZE < gridY || slotY > gridY + visibleHeight) {
                continue;
            }

            Rect slotRect = new Rect(slotX, slotY, GRID_CELL_SIZE, GRID_CELL_SIZE);
            boolean hovered = slotRect.contains(mouseX, mouseY);
            boolean selected = index == selectedTargetIndex && index < node.getTargets().size();
            int itemRenderY = slotY + (GRID_CELL_SIZE - 16) / 2;
            int textRenderY = slotY + (GRID_CELL_SIZE - textRenderer.fontHeight) / 2;

            int fillColor = selected ? 0x1E21452F : hovered ? 0x44141414 : 0x28000000;
            int outlineColor = selected ? GuiColors.ACCENT : hovered ? 0x88FFFFFF : 0x22FFFFFF;

            context.fill(slotX, slotY, slotX + GRID_CELL_SIZE, slotY + GRID_CELL_SIZE, fillColor);
            GuiRenderer.drawOutline(context, slotX, slotY, GRID_CELL_SIZE, GRID_CELL_SIZE, outlineColor);

            if (index < node.getTargets().size()) {
                CraftTarget target = node.getTargets().get(index);
                ItemStack previewStack = createPreviewStack(target.getItemId());
                if (!previewStack.isEmpty()) {
                    context.drawItem(previewStack, slotX + (GRID_CELL_SIZE - 16) / 2, itemRenderY);
                } else {
                    context.drawCenteredTextWithShadow(textRenderer, "?", slotX + GRID_CELL_SIZE / 2, textRenderY, GuiColors.ERROR);
                }

                Rect badgeRect = getSlotBadgeRect(slotX, slotY, targetBadgeLabel(target));
                renderBadge(context, badgeRect, targetBadgeLabel(target), selected, hovered);

                if (hovered) {
                    context.drawTooltip(
                        textRenderer,
                        List.of(
                            Text.literal(describeItem(target.getItemId())),
                            Text.literal("Goal: " + getTargetMode(target).getLabel()),
                            Text.literal(getTargetMode(target) == CraftGoalMode.EXACT_COUNT
                                ? "Amount: " + Math.max(1, target.getCraftCount())
                                : "Use all available materials"),
                            Text.literal("Click to edit this target")
                        ),
                        mouseX,
                        mouseY
                    );
                }
            } else {
                context.drawCenteredTextWithShadow(textRenderer, "+", slotX + GRID_CELL_SIZE / 2, textRenderY, hovered ? GuiColors.ACCENT : GuiColors.TEXT_MUTED);
                if (hovered) {
                    context.drawTooltip(textRenderer, List.of(Text.literal("Add a new craft target")), mouseX, mouseY);
                }
            }
        }
        context.disableScissor();

        if (maxScroll > 0) {
            int barX = rect.right() - 7;
            int handleHeight = Math.max(18, (int) (visibleHeight * ((double) visibleHeight / Math.max(visibleHeight, totalHeight))));
            int handleY = gridY + (int) ((visibleHeight - handleHeight) * (gridScroll / maxScroll));
            context.fill(barX, gridY, barX + 2, gridY + visibleHeight, 0x33FFFFFF);
            context.fill(barX, handleY, barX + 2, handleY + handleHeight, GuiColors.ACCENT);
        }
    }

    private void renderTargetCard(DrawContext context, Rect rect, int mouseX, int mouseY) {
        drawCard(context, rect, "Selected Target");
        CraftTarget target = getSelectedTarget();
        if (target == null) {
            context.drawCenteredTextWithShadow(textRenderer, "Select a target to edit", rect.x() + rect.width() / 2, rect.y() + 48, GuiColors.TEXT_MUTED);
            context.drawCenteredTextWithShadow(textRenderer, "Target settings will appear here.", rect.x() + rect.width() / 2, rect.y() + 64, 0x88999999);
            return;
        }

        Rect previewRect = new Rect(rect.x() + 10, rect.y() + 24, 24, 24);
        context.fill(previewRect.x(), previewRect.y(), previewRect.right(), previewRect.bottom(), 0x33000000);
        GuiRenderer.drawOutline(context, previewRect.x(), previewRect.y(), previewRect.width(), previewRect.height(), 0x33FFFFFF);
        ItemStack previewStack = createPreviewStack(target.getItemId());
        if (!previewStack.isEmpty()) {
            context.drawItem(previewStack, previewRect.x() + 4, previewRect.y() + 4);
        }

        String itemName = describeItem(target.getItemId());
        GuiRenderer.drawTextWithClipping(context, textRenderer, itemName, rect.x() + 42, rect.y() + 28, rect.width() - 112, GuiColors.TEXT);

        Rect removeRect = getRemoveButtonRect(rect);
        renderButton(context, removeRect, "Remove", mouseX, mouseY, 0xAA662222, 0xFFAA4444);

        Rect modeRect = getModeButtonRect(rect);
        renderLabeledRow(context, modeRect, "Mode", getTargetMode(target).getLabel(), mouseX, mouseY, false);

        if (getTargetMode(target) == CraftGoalMode.EXACT_COUNT) {
            Rect amountRect = getAmountInputRect(rect);
            boolean hovered = amountRect.contains(mouseX, mouseY);
            context.drawText(textRenderer, "Amount", amountRect.x(), amountRect.y() - 11, GuiColors.TEXT_MUTED, false);
            context.fill(amountRect.x(), amountRect.y(), amountRect.right(), amountRect.bottom(), amountFocused ? GuiColors.ACCENT_DIM : GuiColors.BG_LIGHT);
            GuiRenderer.drawOutline(context, amountRect.x(), amountRect.y(), amountRect.width(), amountRect.height(), amountFocused ? GuiColors.ACCENT : (hovered ? GuiColors.TEXT : GuiColors.BORDER));
            context.drawText(textRenderer, formatAmountBuffer(), amountRect.x() + 6, amountRect.y() + 6, GuiColors.TEXT, false);

            int presetY = amountRect.bottom() + 10;
            int presetX = amountRect.x();
            int[] presets = {1, 8, 16, 32, 64};
            for (int i = 0; i < presets.length; i++) {
                Rect presetRect = new Rect(presetX + i * (PRESET_BUTTON_WIDTH + 6), presetY, PRESET_BUTTON_WIDTH, PRESET_BUTTON_HEIGHT);
                boolean active = target.getCraftCount() == presets[i];
                renderMiniButton(context, presetRect, Integer.toString(presets[i]), mouseX, mouseY, active);
            }
        } else {
            drawWrappedText(
                context,
                "This target keeps crafting until there are no usable materials left.",
                rect.x() + 10,
                rect.y() + 82,
                rect.width() - 20,
                GuiColors.TEXT_MUTED
            );
        }
    }

    private void renderBehaviorCard(DrawContext context, Rect rect, int mouseX, int mouseY) {
        drawCard(context, rect, "General");
        Rect stopRect = new Rect(rect.x() + 10, rect.y() + 30, rect.width() - 20, 22);
        renderLabeledRow(context, stopRect, "Stop If Missing Items", UiText.toggle(node.isStopOnMissing()), mouseX, mouseY, node.isStopOnMissing());
    }

    private void renderAdvancedCard(DrawContext context, Rect rect, int mouseX, int mouseY) {
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), GuiColors.BG);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), GuiColors.BORDER);

        Rect headerRect = getAdvancedHeaderRect(rect);
        boolean hovered = headerRect.contains(mouseX, mouseY);
        context.drawText(
            textRenderer,
            advancedExpanded ? "Hide Advanced Settings" : "Show Advanced Settings",
            headerRect.x() + 10,
            headerRect.y() + 7,
            hovered ? GuiColors.TEXT : GuiColors.TEXT_MUTED,
            false
        );

        if (!advancedExpanded) {
            return;
        }

        Rect recycleRect = new Rect(rect.x() + 10, rect.y() + ADVANCED_HEADER_HEIGHT + 8, rect.width() - 20, 22);
        renderLabeledRow(context, recycleRect, "Reclaim Crafting Table", UiText.toggle(node.isRecycleTable()), mouseX, mouseY, node.isRecycleTable());
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        Rect panel = getPanelRect();
        Rect gridCard = getGridCardRect(panel);
        Rect targetCard = getTargetCardRect(panel);
        Rect behaviorCard = getBehaviorCardRect(panel);
        Rect advancedCard = getAdvancedCardRect(panel);

        if (amountFocused && !getAmountInputRect(targetCard).contains(mouseX, mouseY)) {
            commitAmountBuffer();
            amountFocused = false;
        }

        if (handleGridClick(gridCard, mouseX, mouseY)) {
            return true;
        }

        CraftTarget target = getSelectedTarget();
        if (target != null) {
            if (getRemoveButtonRect(targetCard).contains(mouseX, mouseY)) {
                removeSelectedTarget();
                return true;
            }

            if (getModeButtonRect(targetCard).contains(mouseX, mouseY)) {
                CraftGoalMode nextMode = getTargetMode(target) == CraftGoalMode.EXACT_COUNT
                    ? CraftGoalMode.UNTIL_MATERIALS_EXHAUSTED
                    : CraftGoalMode.EXACT_COUNT;
                node.setTargetMode(selectedTargetIndex, nextMode);
                if (nextMode == CraftGoalMode.EXACT_COUNT) {
                    node.setTargetCraftCount(selectedTargetIndex, 1);
                    syncAmountBuffer();
                } else {
                    amountFocused = false;
                }
                return true;
            }

            if (getTargetMode(target) == CraftGoalMode.EXACT_COUNT) {
                Rect amountRect = getAmountInputRect(targetCard);
                if (amountRect.contains(mouseX, mouseY)) {
                    amountFocused = true;
                    syncAmountBuffer();
                    return true;
                }

                int[] presets = {1, 8, 16, 32, 64};
                int presetY = amountRect.bottom() + 10;
                int presetX = amountRect.x();
                for (int i = 0; i < presets.length; i++) {
                    Rect presetRect = new Rect(presetX + i * (PRESET_BUTTON_WIDTH + 6), presetY, PRESET_BUTTON_WIDTH, PRESET_BUTTON_HEIGHT);
                    if (presetRect.contains(mouseX, mouseY)) {
                        node.setTargetCraftCount(selectedTargetIndex, presets[i]);
                        syncAmountBuffer();
                        amountFocused = false;
                        return true;
                    }
                }
            }
        }

        Rect stopRect = new Rect(behaviorCard.x() + 10, behaviorCard.y() + 30, behaviorCard.width() - 20, 22);
        if (stopRect.contains(mouseX, mouseY)) {
            node.setStopOnMissing(!node.isStopOnMissing());
            return true;
        }

        Rect advancedHeaderRect = getAdvancedHeaderRect(advancedCard);
        if (advancedHeaderRect.contains(mouseX, mouseY)) {
            advancedExpanded = !advancedExpanded;
            return true;
        }

        if (advancedExpanded) {
            Rect recycleRect = new Rect(advancedCard.x() + 10, advancedCard.y() + ADVANCED_HEADER_HEIGHT + 8, advancedCard.width() - 20, 22);
            if (recycleRect.contains(mouseX, mouseY)) {
                node.setRecycleTable(!node.isRecycleTable());
                return true;
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        Rect gridCard = getGridCardRect(getPanelRect());
        Rect gridArea = getGridAreaRect(gridCard);
        if (gridArea.contains(mouseX, mouseY)) {
            int slotCount = Math.max(1, node.getTargets().size() + 1);
            int totalRows = (int) Math.ceil((double) slotCount / GRID_COLUMNS);
            int totalHeight = totalRows * (GRID_CELL_SIZE + GRID_GAP) - GRID_GAP;
            int maxScroll = Math.max(0, totalHeight - gridArea.height());
            gridScroll = MathHelper.clamp(gridScroll - verticalAmount * 20, 0, maxScroll);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }

        if (amountFocused) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                commitAmountBuffer();
                amountFocused = false;
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                if (!amountBuffer.isEmpty()) {
                    amountBuffer = amountBuffer.substring(0, amountBuffer.length() - 1);
                }
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_DELETE) {
                amountBuffer = "";
                return true;
            }
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (!amountFocused) {
            return super.charTyped(chr, modifiers);
        }
        if (Character.isDigit(chr) && amountBuffer.length() < 3) {
            amountBuffer += chr;
            return true;
        }
        return super.charTyped(chr, modifiers);
    }

    private boolean handleGridClick(Rect gridCard, double mouseX, double mouseY) {
        Rect gridArea = getGridAreaRect(gridCard);
        int slotCount = Math.max(1, node.getTargets().size() + 1);
        int cellPitch = GRID_CELL_SIZE + GRID_GAP;

        for (int index = 0; index < slotCount; index++) {
            int row = index / GRID_COLUMNS;
            int col = index % GRID_COLUMNS;
            int slotX = gridArea.x() + col * cellPitch;
            int slotY = (int) (gridArea.y() + row * cellPitch - gridScroll);

            if (slotY + GRID_CELL_SIZE < gridArea.y() || slotY > gridArea.bottom()) {
                continue;
            }

            Rect slotRect = new Rect(slotX, slotY, GRID_CELL_SIZE, GRID_CELL_SIZE);
            if (!slotRect.contains(mouseX, mouseY)) {
                continue;
            }

            if (index == node.getTargets().size()) {
                openItemPicker();
            } else {
                commitAmountBuffer();
                selectedTargetIndex = index;
                amountFocused = false;
                syncAmountBuffer();
            }
            return true;
        }

        return false;
    }

    private void openItemPicker() {
        if (client == null) {
            return;
        }
        client.setScreen(new ItemPickerScreen(this, itemId -> {
            node.addTargetItem(itemId);
            int newIndex = node.getTargets().size() - 1;
            if (newIndex >= 0) {
                node.setTargetMode(newIndex, CraftGoalMode.EXACT_COUNT);
                node.setTargetCraftCount(newIndex, 1);
                selectedTargetIndex = newIndex;
                clampGridScroll();
                syncAmountBuffer();
            }
        }));
    }

    private void removeSelectedTarget() {
        if (selectedTargetIndex < 0 || selectedTargetIndex >= node.getTargets().size()) {
            return;
        }
        node.removeTarget(selectedTargetIndex);
        clampSelection();
        clampGridScroll();
        syncAmountBuffer();
        amountFocused = false;
    }

    private void commitAmountBuffer() {
        CraftTarget target = getSelectedTarget();
        if (target == null || getTargetMode(target) != CraftGoalMode.EXACT_COUNT) {
            return;
        }

        int parsedAmount = 1;
        if (!amountBuffer.isBlank()) {
            try {
                parsedAmount = Integer.parseInt(amountBuffer);
            } catch (NumberFormatException ignored) {
                parsedAmount = Math.max(1, target.getCraftCount());
            }
        }
        node.setTargetCraftCount(selectedTargetIndex, Math.max(1, parsedAmount));
        syncAmountBuffer();
    }

    private void syncAmountBuffer() {
        CraftTarget target = getSelectedTarget();
        if (target == null || getTargetMode(target) != CraftGoalMode.EXACT_COUNT) {
            amountBuffer = "";
            return;
        }
        amountBuffer = Integer.toString(Math.max(1, target.getCraftCount()));
    }

    private void clampSelection() {
        int size = node.getTargets().size();
        if (size <= 0) {
            selectedTargetIndex = -1;
            return;
        }
        if (selectedTargetIndex < 0 || selectedTargetIndex >= size) {
            selectedTargetIndex = 0;
        }
    }

    private void clampGridScroll() {
        int slotCount = Math.max(1, node.getTargets().size() + 1);
        int totalRows = (int) Math.ceil((double) slotCount / GRID_COLUMNS);
        int totalHeight = totalRows * (GRID_CELL_SIZE + GRID_GAP) - GRID_GAP;
        gridScroll = MathHelper.clamp(gridScroll, 0, Math.max(0, totalHeight - getGridAreaRect(getGridCardRect(getPanelRect())).height()));
    }

    private CraftTarget getSelectedTarget() {
        if (selectedTargetIndex < 0 || selectedTargetIndex >= node.getTargets().size()) {
            return null;
        }
        return node.getTargets().get(selectedTargetIndex);
    }

    private CraftGoalMode getTargetMode(CraftTarget target) {
        return target != null && target.getMode() != null ? target.getMode() : CraftGoalMode.EXACT_COUNT;
    }

    private Rect getPanelRect() {
        return new Rect((width - PANEL_WIDTH) / 2, (height - PANEL_HEIGHT) / 2, PANEL_WIDTH, PANEL_HEIGHT);
    }

    private Rect getGridCardRect(Rect panel) {
        return new Rect(panel.x() + 16, panel.y() + 44, LEFT_COLUMN_WIDTH, panel.height() - 64);
    }

    private Rect getGridAreaRect(Rect gridCard) {
        return new Rect(
            gridCard.x() + 10,
            gridCard.y() + GRID_TOP_PADDING,
            gridCard.width() - 20,
            gridCard.height() - GRID_TOP_PADDING - GRID_BOTTOM_PADDING
        );
    }

    private Rect getTargetCardRect(Rect panel) {
        int x = panel.x() + 16 + LEFT_COLUMN_WIDTH + CARD_GAP;
        int width = panel.width() - (x - panel.x()) - 16;
        return new Rect(x, panel.y() + 44, width, TARGET_CARD_HEIGHT);
    }

    private Rect getBehaviorCardRect(Rect panel) {
        Rect targetCard = getTargetCardRect(panel);
        return new Rect(targetCard.x(), targetCard.bottom() + CARD_GAP, targetCard.width(), BEHAVIOR_CARD_HEIGHT);
    }

    private Rect getAdvancedCardRect(Rect panel) {
        Rect behaviorCard = getBehaviorCardRect(panel);
        int height = ADVANCED_HEADER_HEIGHT + (advancedExpanded ? ADVANCED_BODY_HEIGHT + 10 : 0);
        return new Rect(behaviorCard.x(), behaviorCard.bottom() + CARD_GAP, behaviorCard.width(), height);
    }

    private Rect getRemoveButtonRect(Rect cardRect) {
        return new Rect(cardRect.right() - 78, cardRect.y() + 22, 68, 18);
    }

    private Rect getModeButtonRect(Rect cardRect) {
        return new Rect(cardRect.x() + 10, cardRect.y() + 60, cardRect.width() - 20, 24);
    }

    private Rect getAmountInputRect(Rect cardRect) {
        return new Rect(cardRect.x() + 10, cardRect.y() + 100, 86, 22);
    }

    private Rect getAdvancedHeaderRect(Rect cardRect) {
        return new Rect(cardRect.x(), cardRect.y(), cardRect.width(), ADVANCED_HEADER_HEIGHT);
    }

    private void drawCard(DrawContext context, Rect rect, String title) {
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), 0x44000000);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), GuiColors.BORDER);
        context.drawText(textRenderer, title, rect.x() + 10, rect.y() + 8, GuiColors.TEXT_MUTED, false);
    }

    private void renderLabeledRow(DrawContext context, Rect rect, String label, String value, int mouseX, int mouseY, boolean active) {
        boolean hovered = rect.contains(mouseX, mouseY);
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), active ? GuiColors.ACCENT_DIM : hovered ? GuiColors.BG_LIGHT : GuiColors.BG);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), active ? GuiColors.ACCENT : hovered ? GuiColors.TEXT : GuiColors.BORDER);
        context.drawText(textRenderer, label, rect.x() + 8, rect.y() + 7, GuiColors.TEXT_MUTED, false);

        int valueWidth = Math.min(112, rect.width() / 2);
        int valueX = rect.right() - valueWidth - 6;
        context.fill(valueX, rect.y() + 2, rect.right() - 2, rect.bottom() - 2, active ? 0x55284A36 : 0x33000000);
        GuiRenderer.drawOutline(context, valueX, rect.y() + 2, valueWidth + 4, rect.height() - 4, active ? GuiColors.ACCENT : 0x33FFFFFF);
        GuiRenderer.drawTextWithClipping(context, textRenderer, value, valueX + 6, rect.y() + 7, valueWidth - 8, active ? GuiColors.ACCENT : GuiColors.TEXT);
    }

    private void renderButton(DrawContext context, Rect rect, String label, int mouseX, int mouseY, int fillColor, int outlineColor) {
        boolean hovered = rect.contains(mouseX, mouseY);
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), hovered ? lighten(fillColor) : fillColor);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), hovered ? outlineColor : 0x55FFFFFF);
        context.drawCenteredTextWithShadow(textRenderer, label, rect.x() + rect.width() / 2, rect.y() + 5, GuiColors.TEXT);
    }

    private void renderMiniButton(DrawContext context, Rect rect, String label, int mouseX, int mouseY, boolean active) {
        boolean hovered = rect.contains(mouseX, mouseY);
        int fillColor = active ? GuiColors.ACCENT_DIM : hovered ? GuiColors.BG_LIGHT : GuiColors.BG;
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), fillColor);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), active ? GuiColors.ACCENT : hovered ? GuiColors.TEXT : GuiColors.BORDER);
        context.drawCenteredTextWithShadow(textRenderer, label, rect.x() + rect.width() / 2, rect.y() + 4, active ? GuiColors.ACCENT : GuiColors.TEXT);
    }

    private void renderBadge(DrawContext context, Rect rect, String label, boolean selected, boolean hovered) {
        int fillColor = selected ? 0xEE0A2218 : hovered ? 0xDD181818 : 0xCC101010;
        int outlineColor = selected ? GuiColors.ACCENT : hovered ? GuiColors.TEXT : 0x55FFFFFF;
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), fillColor);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), outlineColor);
        context.drawText(textRenderer, label, rect.x() + 3, rect.y() + 2, GuiColors.TEXT, true);
    }

    private Rect getSlotBadgeRect(int slotX, int slotY, String label) {
        int width = Math.max(16, textRenderer.getWidth(label) + 6);
        return new Rect(slotX + 4, slotY + 4, width, 11);
    }

    private String targetBadgeLabel(CraftTarget target) {
        if (getTargetMode(target) == CraftGoalMode.UNTIL_MATERIALS_EXHAUSTED) {
            return "All";
        }
        return Integer.toString(Math.max(1, target.getCraftCount()));
    }

    private String formatAmountBuffer() {
        String display = amountBuffer == null ? "" : amountBuffer;
        if (amountFocused && (System.currentTimeMillis() / 500) % 2 == 0) {
            display += "|";
        }
        return display.isBlank() ? "1" : display;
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

    private void drawWrappedText(DrawContext context, String text, int x, int y, int maxWidth, int color) {
        if (text == null || text.isBlank()) {
            return;
        }

        String[] words = text.split("\\s+");
        StringBuilder line = new StringBuilder();
        int lineY = y;
        int linesDrawn = 0;

        for (String word : words) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (textRenderer.getWidth(candidate) <= maxWidth) {
                line.setLength(0);
                line.append(candidate);
                continue;
            }

            if (!line.isEmpty()) {
                context.drawText(textRenderer, line.toString(), x, lineY, color, false);
                lineY += textRenderer.fontHeight + 2;
                linesDrawn++;
                if (linesDrawn >= 2) {
                    return;
                }
                line.setLength(0);
                line.append(word);
            } else {
                context.drawText(textRenderer, word, x, lineY, color, false);
                lineY += textRenderer.fontHeight + 2;
                linesDrawn++;
                if (linesDrawn >= 2) {
                    return;
                }
            }
        }

        if (!line.isEmpty() && linesDrawn < 2) {
            context.drawText(textRenderer, line.toString(), x, lineY, color, false);
        }
    }

    private String describeItem(String itemId) {
        ItemStack stack = createPreviewStack(itemId);
        return stack.isEmpty() ? itemId : stack.getName().getString();
    }
}
