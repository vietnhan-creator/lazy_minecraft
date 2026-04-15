package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.nodes.AutoSmeltNode;
import dev.nhann.botmanager.nodes.AutoSmeltNode.SmeltGoalMode;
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
    private static final int PANEL_WIDTH = 506;
    private static final int PANEL_HEIGHT = 404;
    private static final int LEFT_COLUMN_WIDTH = 174;
    private static final int CARD_GAP = 12;
    private static final int GRID_COLUMNS = 3;
    private static final int GRID_CELL_SIZE = 42;
    private static final int GRID_GAP = 10;
    private static final int GRID_TOP_PADDING = 52;
    private static final int GRID_BOTTOM_PADDING = 24;
    private static final int TARGET_CARD_HEIGHT = 150;
    private static final int BEHAVIOR_CARD_HEIGHT = 132;
    private static final int ADVANCED_HEADER_HEIGHT = 22;
    private static final int ADVANCED_BODY_HEIGHT = 30;
    private static final int PRESET_BUTTON_WIDTH = 30;
    private static final int PRESET_BUTTON_HEIGHT = 16;

    private final Screen parent;
    private final AutoSmeltNode node;
    private int selectedTargetIndex = -1;
    private double gridScroll = 0;
    private boolean amountFocused = false;
    private boolean advancedExpanded = false;
    private String amountBuffer = "";

    private record Rect(int x, int y, int width, int height) {
        int right() { return x + width; }
        int bottom() { return y + height; }
        boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < right() && mouseY >= y && mouseY < bottom();
        }
    }

    public AutoSmeltSettingsScreen(Screen parent, AutoSmeltNode node) {
        super(Text.literal("Auto Smelt Settings"));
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
        context.drawCenteredTextWithShadow(textRenderer, "Auto Smelt Settings", panel.x() + panel.width() / 2, panel.y() + 10, GuiColors.ACCENT);
        drawWrappedText(
            context,
            "Choose smelt targets on the left, then adjust the selected target and station options here.",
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
                SmeltTarget target = node.getTargets().get(index);
                ItemStack previewStack = createPreviewStack(target.getItemId());
                if (!previewStack.isEmpty()) {
                    context.drawItem(previewStack, slotX + (GRID_CELL_SIZE - 16) / 2, itemRenderY);
                } else {
                    context.drawCenteredTextWithShadow(textRenderer, "?", slotX + GRID_CELL_SIZE / 2, textRenderY, GuiColors.ERROR);
                }

                String badge = targetBadgeLabel(target);
                Rect badgeRect = getSlotBadgeRect(slotX, slotY, badge);
                renderBadge(context, badgeRect, badge, selected, hovered);
                if (hovered) {
                    context.drawTooltip(
                        textRenderer,
                        List.of(
                            Text.literal(describeItem(target.getItemId())),
                            Text.literal("Goal: " + getTargetMode(target).getLabel()),
                            Text.literal(getTargetMode(target) == SmeltGoalMode.EXACT_AMOUNT ? "Amount: " + Math.max(1, target.getAmount()) : "Use all matching input items"),
                            Text.literal("Click to edit this target")
                        ),
                        mouseX,
                        mouseY
                    );
                }
            } else {
                context.drawCenteredTextWithShadow(textRenderer, "+", slotX + GRID_CELL_SIZE / 2, textRenderY, hovered ? GuiColors.ACCENT : GuiColors.TEXT_MUTED);
                if (hovered) {
                    context.drawTooltip(textRenderer, List.of(Text.literal("Add a new smelt target")), mouseX, mouseY);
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
        SmeltTarget target = getSelectedTarget();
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

        GuiRenderer.drawTextWithClipping(context, textRenderer, describeItem(target.getItemId()), rect.x() + 42, rect.y() + 28, rect.width() - 112, GuiColors.TEXT);
        renderButton(context, getRemoveButtonRect(rect), "Remove", mouseX, mouseY, 0xAA662222, 0xFFAA4444);
        renderInlineRow(context, getModeButtonRect(rect), "Mode", getTargetMode(target).getLabel(), mouseX, mouseY, false);

        if (getTargetMode(target) == SmeltGoalMode.EXACT_AMOUNT) {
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
                renderMiniButton(context, presetRect, Integer.toString(presets[i]), mouseX, mouseY, target.getAmount() == presets[i]);
            }
        } else {
            drawWrappedText(
                context,
                "This target keeps smelting until the matching input is gone from your inventory.",
                rect.x() + 10,
                rect.y() + 82,
                rect.width() - 20,
                GuiColors.TEXT_MUTED
            );
        }
    }

    private void renderBehaviorCard(DrawContext context, Rect rect, int mouseX, int mouseY) {
        drawCard(context, rect, "General");
        renderInlineRow(context, new Rect(rect.x() + 10, rect.y() + 30, rect.width() - 20, 20), "Station Mode", node.getStationMode().getLabel(), mouseX, mouseY, false);
        renderInlineRow(context, new Rect(rect.x() + 10, rect.y() + 54, rect.width() - 20, 20), "Fuel Mode", node.getFuelMode().getLabel(), mouseX, mouseY, false);
        renderInlineRow(context, new Rect(rect.x() + 10, rect.y() + 78, rect.width() - 20, 20), "Fuel Selection", fuelSummary(), mouseX, mouseY, false);
        renderInlineRow(context, new Rect(rect.x() + 10, rect.y() + 102, rect.width() - 20, 20), "Stop If Missing Items", UiText.toggle(node.isStopOnMissing()), mouseX, mouseY, node.isStopOnMissing());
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
        if (advancedExpanded) {
            renderInlineRow(context, new Rect(rect.x() + 10, rect.y() + ADVANCED_HEADER_HEIGHT + 8, rect.width() - 20, 22), "Reclaim Workstation", UiText.toggle(node.isRecycleWorkstation()), mouseX, mouseY, node.isRecycleWorkstation());
        }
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

        SmeltTarget target = getSelectedTarget();
        if (target != null) {
            if (getRemoveButtonRect(targetCard).contains(mouseX, mouseY)) {
                removeSelectedTarget();
                return true;
            }
            if (getModeButtonRect(targetCard).contains(mouseX, mouseY)) {
                SmeltGoalMode nextMode = getTargetMode(target) == SmeltGoalMode.EXACT_AMOUNT ? SmeltGoalMode.ALL_MATCHING_INPUT : SmeltGoalMode.EXACT_AMOUNT;
                node.setTargetMode(selectedTargetIndex, nextMode);
                if (nextMode == SmeltGoalMode.EXACT_AMOUNT) {
                    node.setTargetAmount(selectedTargetIndex, 1);
                    syncAmountBuffer();
                } else {
                    amountFocused = false;
                }
                return true;
            }
            if (getTargetMode(target) == SmeltGoalMode.EXACT_AMOUNT) {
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
                        node.setTargetAmount(selectedTargetIndex, presets[i]);
                        syncAmountBuffer();
                        amountFocused = false;
                        return true;
                    }
                }
            }
        }

        Rect stationRect = new Rect(behaviorCard.x() + 10, behaviorCard.y() + 30, behaviorCard.width() - 20, 20);
        Rect fuelModeRect = new Rect(behaviorCard.x() + 10, behaviorCard.y() + 54, behaviorCard.width() - 20, 20);
        Rect editFuelRect = new Rect(behaviorCard.x() + 10, behaviorCard.y() + 78, behaviorCard.width() - 20, 20);
        Rect stopRect = new Rect(behaviorCard.x() + 10, behaviorCard.y() + 102, behaviorCard.width() - 20, 20);
        if (stationRect.contains(mouseX, mouseY)) { cycleStationMode(); return true; }
        if (fuelModeRect.contains(mouseX, mouseY)) { cycleFuelMode(); return true; }
        if (editFuelRect.contains(mouseX, mouseY)) { openFuelPicker(); return true; }
        if (stopRect.contains(mouseX, mouseY)) { node.setStopOnMissing(!node.isStopOnMissing()); return true; }

        Rect advancedHeaderRect = getAdvancedHeaderRect(advancedCard);
        if (advancedHeaderRect.contains(mouseX, mouseY)) {
            advancedExpanded = !advancedExpanded;
            return true;
        }
        if (advancedExpanded) {
            Rect recycleRect = new Rect(advancedCard.x() + 10, advancedCard.y() + ADVANCED_HEADER_HEIGHT + 8, advancedCard.width() - 20, 22);
            if (recycleRect.contains(mouseX, mouseY)) {
                node.setRecycleWorkstation(!node.isRecycleWorkstation());
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        Rect gridArea = getGridAreaRect(getGridCardRect(getPanelRect()));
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
        if (Character.isDigit(chr) && amountBuffer.length() < 4) {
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
                openTargetPicker();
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

    private void openTargetPicker() {
        if (client != null) {
            client.setScreen(new SmeltableItemPickerScreen(this, node.getStationMode(), itemId -> {
                node.addTargetItem(itemId);
                int newIndex = node.getTargets().size() - 1;
                if (newIndex >= 0) {
                    node.setTargetMode(newIndex, SmeltGoalMode.EXACT_AMOUNT);
                    node.setTargetAmount(newIndex, 1);
                    selectedTargetIndex = newIndex;
                    clampGridScroll();
                    syncAmountBuffer();
                }
            }));
        }
    }

    private void openFuelPicker() {
        if (client != null) {
            client.setScreen(new FuelPickerScreen(this, node));
        }
    }

    private void cycleStationMode() {
        SmeltingUtils.StationMode[] values = SmeltingUtils.StationMode.values();
        node.setStationMode(values[(node.getStationMode().ordinal() + 1) % values.length]);
    }

    private void cycleFuelMode() {
        SmeltingUtils.FuelMode[] values = SmeltingUtils.FuelMode.values();
        node.setFuelMode(values[(node.getFuelMode().ordinal() + 1) % values.length]);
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
        SmeltTarget target = getSelectedTarget();
        if (target == null || getTargetMode(target) != SmeltGoalMode.EXACT_AMOUNT) {
            return;
        }
        int parsedAmount = 1;
        if (!amountBuffer.isBlank()) {
            try {
                parsedAmount = Integer.parseInt(amountBuffer);
            } catch (NumberFormatException ignored) {
                parsedAmount = Math.max(1, target.getAmount());
            }
        }
        node.setTargetAmount(selectedTargetIndex, Math.max(1, parsedAmount));
        syncAmountBuffer();
    }

    private void syncAmountBuffer() {
        SmeltTarget target = getSelectedTarget();
        if (target == null || getTargetMode(target) != SmeltGoalMode.EXACT_AMOUNT) {
            amountBuffer = "";
            return;
        }
        amountBuffer = Integer.toString(Math.max(1, target.getAmount()));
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

    private SmeltTarget getSelectedTarget() {
        if (selectedTargetIndex < 0 || selectedTargetIndex >= node.getTargets().size()) {
            return null;
        }
        return node.getTargets().get(selectedTargetIndex);
    }

    private SmeltGoalMode getTargetMode(SmeltTarget target) {
        return target != null && target.getMode() != null ? target.getMode() : SmeltGoalMode.EXACT_AMOUNT;
    }

    private Rect getPanelRect() {
        return new Rect((width - PANEL_WIDTH) / 2, (height - PANEL_HEIGHT) / 2, PANEL_WIDTH, PANEL_HEIGHT);
    }

    private Rect getGridCardRect(Rect panel) {
        return new Rect(panel.x() + 16, panel.y() + 44, LEFT_COLUMN_WIDTH, panel.height() - 64);
    }

    private Rect getGridAreaRect(Rect gridCard) {
        return new Rect(gridCard.x() + 10, gridCard.y() + GRID_TOP_PADDING, gridCard.width() - 20, gridCard.height() - GRID_TOP_PADDING - GRID_BOTTOM_PADDING);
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
        return new Rect(behaviorCard.x(), behaviorCard.bottom() + CARD_GAP, behaviorCard.width(), ADVANCED_HEADER_HEIGHT + (advancedExpanded ? ADVANCED_BODY_HEIGHT + 10 : 0));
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

    private void renderInlineRow(DrawContext context, Rect rect, String label, String value, int mouseX, int mouseY, boolean active) {
        boolean hovered = rect.contains(mouseX, mouseY);
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), active ? GuiColors.ACCENT_DIM : hovered ? GuiColors.BG_LIGHT : GuiColors.BG);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), active ? GuiColors.ACCENT : hovered ? GuiColors.TEXT : GuiColors.BORDER);
        context.drawText(textRenderer, label, rect.x() + 8, rect.y() + 5, GuiColors.TEXT_MUTED, false);
        int valueWidth = Math.min(112, rect.width() / 2);
        int valueX = rect.right() - valueWidth - 6;
        context.fill(valueX, rect.y() + 2, rect.right() - 2, rect.bottom() - 2, active ? 0x55284A36 : 0x33000000);
        GuiRenderer.drawOutline(context, valueX, rect.y() + 2, valueWidth + 4, rect.height() - 4, active ? GuiColors.ACCENT : 0x33FFFFFF);
        GuiRenderer.drawTextWithClipping(context, textRenderer, value, valueX + 6, rect.y() + 5, valueWidth - 8, active ? GuiColors.ACCENT : GuiColors.TEXT);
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
        return new Rect(slotX + 4, slotY + 4, Math.max(16, textRenderer.getWidth(label) + 6), 11);
    }

    private String targetBadgeLabel(SmeltTarget target) {
        return getTargetMode(target) == SmeltGoalMode.ALL_MATCHING_INPUT ? "All" : Integer.toString(Math.max(1, target.getAmount()));
    }

    private String formatAmountBuffer() {
        String display = amountBuffer == null ? "" : amountBuffer;
        if (amountFocused && (System.currentTimeMillis() / 500) % 2 == 0) {
            display += "|";
        }
        return display.isBlank() ? "1" : display;
    }

    private String fuelSummary() {
        return switch (node.getFuelMode()) {
            case AUTO -> "Auto";
            case PREFERRED -> node.getPreferredFuelItems().isEmpty() ? "Choose Fuels" : "Selected: " + node.getPreferredFuelItems().size();
            case EXACT -> {
                String exactFuel = node.getExactFuelItemId();
                yield exactFuel == null || exactFuel.isBlank() ? "Not Set" : describeItem(exactFuel);
            }
        };
    }

    private int lighten(int color) {
        int a = (color >> 24) & 0xFF;
        int r = Math.min(255, ((color >> 16) & 0xFF) + 18);
        int g = Math.min(255, ((color >> 8) & 0xFF) + 18);
        int b = Math.min(255, (color & 0xFF) + 18);
        return (a << 24) | (r << 16) | (g << 8) | b;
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
}
