package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.nodes.AutoSmeltNode;
import dev.nhann.botmanager.nodes.SmeltingUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

public class FuelPickerScreen extends Screen {
    private static final int PANEL_WIDTH = 280;
    private static final int PANEL_HEIGHT = 312;
    private static final int GRID_COLUMNS = 5;
    private static final int GRID_CELL_SIZE = 40;
    private static final int SELECTED_CELL_SIZE = 24;
    private static final int SEARCH_TOP = 84;
    private static final int GRID_TOP = 110;
    private static final int GRID_BOTTOM_PADDING = 24;

    private final Screen parent;
    private final AutoSmeltNode node;

    private String searchText = "";
    private final List<FuelEntry> allEntries = new ArrayList<>();
    private List<FuelEntry> filteredEntries = new ArrayList<>();
    private double scrollAmount = 0;

    private record FuelEntry(String itemId, ItemStack previewStack, String displayName, int burnTime, boolean safeForAuto) {
    }

    public FuelPickerScreen(Screen parent, AutoSmeltNode node) {
        super(Text.literal("Fuel Selection"));
        this.parent = parent;
        this.node = node;
    }

    @Override
    protected void init() {
        if (allEntries.isEmpty()) {
            if (client == null || client.player == null || client.world == null) {
                return;
            }
            for (SmeltingUtils.FuelOption option : SmeltingUtils.getFuelOptions(client)) {
                if (option.previewStack().isEmpty()) {
                    continue;
                }
                allEntries.add(new FuelEntry(
                    option.itemId(),
                    option.previewStack().copy(),
                    option.displayName(),
                    option.burnTime(),
                    option.safeForAuto()
                ));
            }
            allEntries.sort((a, b) -> a.displayName.compareToIgnoreCase(b.displayName));
        }
        updateFilter();
    }

    private void updateFilter() {
        String query = normalizeSearch(searchText);
        if (query.isEmpty()) {
            filteredEntries = new ArrayList<>(allEntries);
        } else {
            filteredEntries = allEntries.stream()
                .filter(entry -> normalizeSearch(entry.displayName).contains(query) || normalizeSearch(entry.itemId).contains(query))
                .toList();
        }
        clampScroll();
    }

    private String normalizeSearch(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).trim();
    }

    private int getGridWindowHeight() {
        return Math.max(40, PANEL_HEIGHT - GRID_TOP - GRID_BOTTOM_PADDING);
    }

    private int getMaxScroll() {
        int totalRows = (int) Math.ceil((double) filteredEntries.size() / GRID_COLUMNS);
        int totalHeight = totalRows * GRID_CELL_SIZE;
        return Math.max(0, totalHeight - getGridWindowHeight());
    }

    private void clampScroll() {
        scrollAmount = MathHelper.clamp(scrollAmount, 0, getMaxScroll());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xCC111111);

        int panelX = (width - PANEL_WIDTH) / 2;
        int panelY = (height - PANEL_HEIGHT) / 2;

        GuiRenderer.drawPanel(context, panelX, panelY, PANEL_WIDTH, PANEL_HEIGHT);
        GuiRenderer.drawOutline(context, panelX, panelY, PANEL_WIDTH, PANEL_HEIGHT, GuiColors.ACCENT);
        context.drawCenteredTextWithShadow(textRenderer, "Fuel Selection", panelX + PANEL_WIDTH / 2, panelY + 8, GuiColors.ACCENT);
        context.drawText(textRenderer, "Fuel Mode: " + node.getFuelMode().getLabel(), panelX + 12, panelY + 24, GuiColors.TEXT_MUTED, false);

        renderSelectedSection(context, panelX, panelY, mouseX, mouseY);

        int searchY = panelY + SEARCH_TOP;
        context.fill(panelX + 10, searchY, panelX + PANEL_WIDTH - 10, searchY + 16, GuiColors.BG_LIGHT);
        GuiRenderer.drawOutline(context, panelX + 10, searchY, PANEL_WIDTH - 20, 16, GuiColors.ACCENT);
        String displaySearch = searchText.isBlank() ? "Search fuels..." : searchText;
        int searchColor = searchText.isBlank() ? GuiColors.TEXT_MUTED : GuiColors.TEXT;
        if (!searchText.isBlank() && (System.currentTimeMillis() / 500) % 2 == 0) {
            displaySearch += "|";
        }
        context.drawText(textRenderer, displaySearch, panelX + 15, searchY + 4, searchColor, false);

        int gridX = panelX + 10;
        int gridY = panelY + GRID_TOP;
        int gridWindowHeight = getGridWindowHeight();
        int maxScroll = getMaxScroll();
        int totalRows = (int) Math.ceil((double) filteredEntries.size() / GRID_COLUMNS);
        int totalHeight = totalRows * GRID_CELL_SIZE;

        context.enableScissor(panelX, gridY, panelX + PANEL_WIDTH, gridY + gridWindowHeight);
        for (int i = 0; i < filteredEntries.size(); i++) {
            int row = i / GRID_COLUMNS;
            int col = i % GRID_COLUMNS;
            int x = gridX + col * GRID_CELL_SIZE;
            int y = (int) (gridY + row * GRID_CELL_SIZE - scrollAmount);

            boolean hovered = mouseX >= x && mouseX < x + GRID_CELL_SIZE
                && mouseY >= y && mouseY < y + GRID_CELL_SIZE
                && mouseY >= gridY && mouseY < gridY + gridWindowHeight;

            context.fill(x + 2, y + 2, x + GRID_CELL_SIZE - 2, y + GRID_CELL_SIZE - 2, hovered ? GuiColors.BG_LIGHT : 0x33FFFFFF);
            if (hovered) {
                GuiRenderer.drawOutline(context, x + 2, y + 2, GRID_CELL_SIZE - 4, GRID_CELL_SIZE - 4, GuiColors.ACCENT);
            }

            context.drawItem(filteredEntries.get(i).previewStack, x + (GRID_CELL_SIZE - 16) / 2, y + (GRID_CELL_SIZE - 16) / 2);
            if (hovered) {
                context.drawTooltip(
                    textRenderer,
                    List.of(
                        Text.literal(filteredEntries.get(i).displayName),
                        Text.literal("Burn Time: " + filteredEntries.get(i).burnTime + " ticks"),
                        Text.literal(describeAutoFuelState(filteredEntries.get(i)))
                    ),
                    mouseX,
                    mouseY
                );
            }
        }
        context.disableScissor();

        if (maxScroll > 0) {
            int scrollbarX = panelX + PANEL_WIDTH - 6;
            int handleHeight = Math.max(16, (int) (gridWindowHeight * ((double) gridWindowHeight / Math.max(gridWindowHeight, totalHeight))));
            int handleY = gridY + (int) ((gridWindowHeight - handleHeight) * (scrollAmount / maxScroll));
            context.fill(scrollbarX, gridY, scrollbarX + 2, gridY + gridWindowHeight, 0x33FFFFFF);
            context.fill(scrollbarX, handleY, scrollbarX + 2, handleY + handleHeight, GuiColors.ACCENT);
        }

        context.drawText(textRenderer, "Click a selected fuel to remove it. Esc to go back.", panelX + 10, panelY + PANEL_HEIGHT - 14, GuiColors.TEXT_MUTED, false);
    }

    private void renderSelectedSection(DrawContext context, int panelX, int panelY, int mouseX, int mouseY) {
        context.drawText(textRenderer, selectedSectionTitle(), panelX + 10, panelY + 40, GuiColors.TEXT_MUTED, false);
        List<FuelEntry> selectedEntries = getSelectedEntries();
        int startX = panelX + 10;
        int startY = panelY + 50;
        int cellPitch = SELECTED_CELL_SIZE + 6;
        int clearButtonX = panelX + PANEL_WIDTH - 54;
        int maxVisibleSlots = Math.max(1, (clearButtonX - startX - 6) / cellPitch);
        int visibleSlots = Math.min(selectedEntries.size(), maxVisibleSlots);
        int slotCount = Math.max(1, visibleSlots);

        for (int i = 0; i < slotCount; i++) {
            int x = startX + i * cellPitch;
            int y = startY;
            boolean hovered = mouseX >= x && mouseX < x + SELECTED_CELL_SIZE && mouseY >= y && mouseY < y + SELECTED_CELL_SIZE;

            context.fill(x, y, x + SELECTED_CELL_SIZE, y + SELECTED_CELL_SIZE, hovered ? GuiColors.BG_LIGHT : 0x33FFFFFF);
            GuiRenderer.drawOutline(context, x, y, SELECTED_CELL_SIZE, SELECTED_CELL_SIZE, hovered ? GuiColors.ACCENT : 0x1AFFFFFF);

            if (i < selectedEntries.size()) {
                FuelEntry entry = selectedEntries.get(i);
                context.drawItem(entry.previewStack, x + (SELECTED_CELL_SIZE - 16) / 2, y + (SELECTED_CELL_SIZE - 16) / 2);
                if (hovered) {
                    context.drawTooltip(
                        textRenderer,
                        List.of(
                            Text.literal(entry.displayName),
                            Text.literal("Burn Time: " + entry.burnTime + " ticks"),
                            Text.literal("Click to remove")
                        ),
                        mouseX,
                        mouseY
                    );
                }
            } else if (hovered) {
                context.drawTooltip(textRenderer, List.of(Text.literal("No fuel selected")), mouseX, mouseY);
            }
        }

        if (selectedEntries.size() > visibleSlots) {
            String overflow = "+" + (selectedEntries.size() - visibleSlots) + " more";
            context.drawText(textRenderer, overflow, panelX + PANEL_WIDTH - 114, panelY + 40, GuiColors.TEXT_MUTED, false);
        }

        GuiRenderer.Rect clearRect = new GuiRenderer.Rect(panelX + PANEL_WIDTH - 54, panelY + 54, 44, 16);
        GuiRenderer.drawButton(context, textRenderer, clearRect, "Clear", false, clearRect.contains(mouseX, mouseY));
    }

    private String selectedSectionTitle() {
        return switch (node.getFuelMode()) {
            case EXACT -> "Selected Fuel";
            case PREFERRED, AUTO -> "Fuel Priority";
        };
    }

    private String describeAutoFuelState(FuelEntry entry) {
        if (entry == null) {
            return "Not used in Auto mode";
        }
        if (entry.safeForAuto) {
            return "Recommended for Auto mode";
        }
        return SmeltingUtils.isAutoFallbackFuel(entry.previewStack)
            ? "Allowed as backup fuel"
            : "Not used in Auto mode";
    }

    private List<FuelEntry> getSelectedEntries() {
        if (node.getFuelMode() == SmeltingUtils.FuelMode.EXACT) {
            String exactFuel = node.getExactFuelItemId();
            if (exactFuel == null || exactFuel.isBlank()) {
                return List.of();
            }
            return allEntries.stream().filter(entry -> entry.itemId.equals(exactFuel)).findFirst().map(List::of).orElse(List.of());
        }

        List<FuelEntry> selected = new ArrayList<>();
        for (String itemId : node.getPreferredFuelItems()) {
            allEntries.stream()
                .filter(entry -> entry.itemId.equals(itemId))
                .findFirst()
                .ifPresent(selected::add);
        }
        return selected;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int panelX = (width - PANEL_WIDTH) / 2;
        int panelY = (height - PANEL_HEIGHT) / 2;

        GuiRenderer.Rect clearRect = new GuiRenderer.Rect(panelX + PANEL_WIDTH - 54, panelY + 54, 44, 16);
        if (clearRect.contains(mouseX, mouseY)) {
            if (node.getFuelMode() == SmeltingUtils.FuelMode.EXACT) {
                node.setExactFuelItemId("");
            } else {
                node.clearPreferredFuelItems();
            }
            return true;
        }

        List<FuelEntry> selectedEntries = getSelectedEntries();
        int startX = panelX + 10;
        int startY = panelY + 50;
        int cellPitch = SELECTED_CELL_SIZE + 6;
        int clearButtonX = panelX + PANEL_WIDTH - 54;
        int maxVisibleSlots = Math.max(1, (clearButtonX - startX - 6) / cellPitch);
        int visibleSlots = Math.min(selectedEntries.size(), maxVisibleSlots);
        for (int i = 0; i < visibleSlots; i++) {
            int x = startX + i * cellPitch;
            int y = startY;
            if (mouseX >= x && mouseX < x + SELECTED_CELL_SIZE && mouseY >= y && mouseY < y + SELECTED_CELL_SIZE) {
                if (node.getFuelMode() == SmeltingUtils.FuelMode.EXACT) {
                    node.setExactFuelItemId("");
                } else {
                    node.removePreferredFuelItem(i);
                }
                return true;
            }
        }

        int gridX = panelX + 10;
        int gridY = panelY + GRID_TOP;
        for (int i = 0; i < filteredEntries.size(); i++) {
            int row = i / GRID_COLUMNS;
            int col = i % GRID_COLUMNS;
            int x = gridX + col * GRID_CELL_SIZE;
            int y = (int) (gridY + row * GRID_CELL_SIZE - scrollAmount);

            if (y + GRID_CELL_SIZE < gridY || y > gridY + getGridWindowHeight()) {
                continue;
            }
            if (mouseX >= x && mouseX < x + GRID_CELL_SIZE && mouseY >= y && mouseY < y + GRID_CELL_SIZE) {
                FuelEntry selected = filteredEntries.get(i);
                if (node.getFuelMode() == SmeltingUtils.FuelMode.EXACT) {
                    node.setExactFuelItemId(selected.itemId);
                    if (client != null) {
                        client.setScreen(parent);
                    }
                } else {
                    node.addPreferredFuelItem(selected.itemId);
                }
                return true;
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        scrollAmount = MathHelper.clamp(scrollAmount - verticalAmount * 20, 0, getMaxScroll());
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
            if (!searchText.isEmpty()) {
                searchText = searchText.substring(0, searchText.length() - 1);
                updateFilter();
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DELETE) {
            if (!searchText.isEmpty()) {
                searchText = "";
                updateFilter();
            }
            return true;
        }
        if (hasControlDown() && keyCode == GLFW.GLFW_KEY_V) {
            String clipboard = client != null && client.keyboard != null ? client.keyboard.getClipboard() : "";
            if (clipboard != null && !clipboard.isEmpty()) {
                searchText += clipboard;
                updateFilter();
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (client != null) {
                client.setScreen(parent);
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (!Character.isLetterOrDigit(chr)
            && !Character.isSpaceChar(chr)
            && chr != ':'
            && chr != '_'
            && chr != '-'
            && chr != '/') {
            return super.charTyped(chr, modifiers);
        }
        searchText += chr;
        updateFilter();
        return true;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
