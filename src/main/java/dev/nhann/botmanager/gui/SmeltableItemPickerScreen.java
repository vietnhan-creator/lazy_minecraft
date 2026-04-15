package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.nodes.SmeltingUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

public class SmeltableItemPickerScreen extends Screen {
    private static final int PICKER_WIDTH = 240;
    private static final int PICKER_HEIGHT = 236;
    private static final int GRID_COLUMNS = 5;
    private static final int GRID_CELL_SIZE = 40;
    private static final int GRID_TOP_OFFSET = 60;
    private static final int GRID_BOTTOM_PADDING = 76;

    private final Screen parent;
    private final Consumer<String> onSelect;
    private final SmeltingUtils.StationMode stationMode;

    private String searchText = "";
    private final List<ItemEntry> allEntries = new ArrayList<>();
    private List<ItemEntry> filteredEntries = new ArrayList<>();
    private double scrollAmount = 0;

    private record ItemEntry(
        String id,
        ItemStack stack,
        String displayName,
        String outputName,
        Set<SmeltingUtils.StationType> stations
    ) {
    }

    public SmeltableItemPickerScreen(Screen parent, SmeltingUtils.StationMode stationMode, Consumer<String> onSelect) {
        super(Text.literal("Choose Smelting Input"));
        this.parent = parent;
        this.stationMode = stationMode != null ? stationMode : SmeltingUtils.StationMode.AUTO;
        this.onSelect = onSelect;
    }

    @Override
    protected void init() {
        if (allEntries.isEmpty()) {
            if (client == null || client.world == null || client.player == null) {
                return;
            }
            try {
                for (SmeltingUtils.ProcessableInput input : SmeltingUtils.getProcessableInputs(client, stationMode)) {
                    if (input.previewStack().isEmpty()) {
                        continue;
                    }
                    allEntries.add(new ItemEntry(
                        input.inputId(),
                        input.previewStack().copy(),
                        input.displayName(),
                        input.outputDisplayName(),
                        input.compatibleStations()
                    ));
                }
                allEntries.sort((a, b) -> a.displayName.compareToIgnoreCase(b.displayName));
            } catch (RuntimeException ignored) {
                allEntries.clear();
            }
        }
        updateFilter();
    }

    private void updateFilter() {
        String query = normalizeSearch(searchText);
        if (query.isEmpty()) {
            filteredEntries = new ArrayList<>(allEntries);
        } else {
            filteredEntries = allEntries.stream()
                .filter(entry -> normalizeSearch(entry.displayName).contains(query)
                    || normalizeSearch(entry.id).contains(query)
                    || normalizeSearch(entry.outputName).contains(query))
                .toList();
        }
        clampScroll();
    }

    private String normalizeSearch(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).trim();
    }

    private int getGridWindowHeight() {
        return PICKER_HEIGHT - GRID_BOTTOM_PADDING;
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

        int panelX = (width - PICKER_WIDTH) / 2;
        int panelY = (height - PICKER_HEIGHT) / 2;

        GuiRenderer.drawPanel(context, panelX, panelY, PICKER_WIDTH, PICKER_HEIGHT);
        GuiRenderer.drawOutline(context, panelX, panelY, PICKER_WIDTH, PICKER_HEIGHT, GuiColors.ACCENT);
        context.drawCenteredTextWithShadow(textRenderer, "Choose Smelting Input", panelX + PICKER_WIDTH / 2, panelY + 8, GuiColors.ACCENT);
        context.drawText(textRenderer, "Station Mode: " + stationMode.getLabel(), panelX + 12, panelY + 24, GuiColors.TEXT_MUTED, false);

        int searchY = panelY + 38;
        context.fill(panelX + 10, searchY, panelX + PICKER_WIDTH - 10, searchY + 16, GuiColors.BG_LIGHT);
        GuiRenderer.drawOutline(context, panelX + 10, searchY, PICKER_WIDTH - 20, 16, GuiColors.ACCENT);

        String displaySearch = searchText.isBlank() ? "Search items..." : searchText;
        int searchColor = searchText.isBlank() ? GuiColors.TEXT_MUTED : GuiColors.TEXT;
        if (!searchText.isBlank() && (System.currentTimeMillis() / 500) % 2 == 0) {
            displaySearch += "|";
        }
        context.drawText(textRenderer, displaySearch, panelX + 15, searchY + 4, searchColor, false);

        int gridX = panelX + 10;
        int gridY = panelY + GRID_TOP_OFFSET;
        int gridWindowHeight = getGridWindowHeight();
        int maxScroll = getMaxScroll();
        int totalRows = (int) Math.ceil((double) filteredEntries.size() / GRID_COLUMNS);
        int totalHeight = totalRows * GRID_CELL_SIZE;

        context.enableScissor(panelX, gridY, panelX + PICKER_WIDTH, gridY + gridWindowHeight);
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

            context.drawItem(filteredEntries.get(i).stack, x + (GRID_CELL_SIZE - 16) / 2, y + (GRID_CELL_SIZE - 16) / 2);

            if (hovered) {
                context.drawTooltip(
                    textRenderer,
                    List.of(
                        Text.literal(filteredEntries.get(i).displayName),
                        Text.literal("Result: " + filteredEntries.get(i).outputName),
                        Text.literal("Available In: " + formatStations(filteredEntries.get(i).stations))
                    ),
                    mouseX,
                    mouseY
                );
            }
        }
        context.disableScissor();

        if (maxScroll > 0) {
            int scrollbarX = panelX + PICKER_WIDTH - 6;
            int handleHeight = Math.max(16, (int) (gridWindowHeight * ((double) gridWindowHeight / Math.max(gridWindowHeight, totalHeight))));
            int handleY = gridY + (int) ((gridWindowHeight - handleHeight) * (scrollAmount / maxScroll));
            context.fill(scrollbarX, gridY, scrollbarX + 2, gridY + gridWindowHeight, 0x33FFFFFF);
            context.fill(scrollbarX, handleY, scrollbarX + 2, handleY + handleHeight, GuiColors.ACCENT);
        }

        context.drawText(textRenderer, "Esc to go back", panelX + 10, panelY + PICKER_HEIGHT - 12, GuiColors.TEXT_MUTED, false);
    }

    private String formatStations(Set<SmeltingUtils.StationType> stations) {
        if (stations == null || stations.isEmpty()) {
            return "None";
        }
        return stations.stream().map(SmeltingUtils.StationType::getLabel).toList().toString().replace("[", "").replace("]", "");
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int panelX = (width - PICKER_WIDTH) / 2;
        int panelY = (height - PICKER_HEIGHT) / 2;
        int gridX = panelX + 10;
        int gridY = panelY + GRID_TOP_OFFSET;

        for (int i = 0; i < filteredEntries.size(); i++) {
            int row = i / GRID_COLUMNS;
            int col = i % GRID_COLUMNS;
            int x = gridX + col * GRID_CELL_SIZE;
            int y = (int) (gridY + row * GRID_CELL_SIZE - scrollAmount);

            if (y + GRID_CELL_SIZE < gridY || y > gridY + getGridWindowHeight()) {
                continue;
            }
            if (mouseX >= x && mouseX < x + GRID_CELL_SIZE && mouseY >= y && mouseY < y + GRID_CELL_SIZE) {
                onSelect.accept(filteredEntries.get(i).id);
                if (client != null) {
                    client.setScreen(parent);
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
