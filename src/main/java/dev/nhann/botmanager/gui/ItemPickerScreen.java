package dev.nhann.botmanager.gui;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.function.Consumer;

/**
 * Item picker backed by the available client recipe sources.
 */
public class ItemPickerScreen extends Screen {
    private static final int PICKER_WIDTH = 220;
    private static final int PICKER_HEIGHT = 220;
    private static final int GRID_COLUMNS = 5;
    private static final int GRID_CELL_SIZE = 40;
    private static final int GRID_TOP_OFFSET = 60;
    private static final int GRID_BOTTOM_PADDING = 75;

    private final Screen parent;
    private final Consumer<String> onSelect;
    
    private String searchText = "";
    private final List<ItemEntry> allEntries = new ArrayList<>();
    private List<ItemEntry> filteredEntries = new ArrayList<>();
    private double scrollAmount = 0;

    private record ItemEntry(String id, ItemStack stack, String displayName) {}

    public ItemPickerScreen(Screen parent, Consumer<String> onSelect) {
        super(Text.literal("Choose Crafting Output"));
        this.parent = parent;
        this.onSelect = onSelect;
    }

    @Override
    protected void init() {
        if (allEntries.isEmpty()) {
            if (client.world == null || client.player == null) return;

            for (dev.nhann.botmanager.nodes.CraftingUtils.CraftableOutput output
                : dev.nhann.botmanager.nodes.CraftingUtils.getCraftableOutputs(client)) {
                ItemStack stack = output.previewStack().copy();
                if (stack.isEmpty()) {
                    continue;
                }
                allEntries.add(new ItemEntry(output.outputId(), stack, output.displayName()));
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
                .filter(entry -> matchesSearch(entry, query))
                .toList();
        }
        clampScroll();
    }

    private boolean matchesSearch(ItemEntry entry, String query) {
        return normalizeSearch(entry.displayName).contains(query) || normalizeSearch(entry.id).contains(query);
    }

    private String normalizeSearch(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).trim();
    }

    private void clampScroll() {
        int maxScroll = getMaxScroll();
        scrollAmount = net.minecraft.util.math.MathHelper.clamp(scrollAmount, 0, maxScroll);
    }

    private int getGridWindowHeight() {
        return PICKER_HEIGHT - GRID_BOTTOM_PADDING;
    }

    private int getMaxScroll() {
        int totalRows = (int) Math.ceil((double) filteredEntries.size() / GRID_COLUMNS);
        int totalHeight = totalRows * GRID_CELL_SIZE;
        return Math.max(0, totalHeight - getGridWindowHeight());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xCC111111);
        
        int mw = PICKER_WIDTH, mh = PICKER_HEIGHT;
        int mx = (width - mw) / 2, my = (height - mh) / 2;
        
        GuiRenderer.drawPanel(context, mx, my, mw, mh);
        GuiRenderer.drawOutline(context, mx, my, mw, mh, GuiColors.ACCENT);
        
        int gx = mx + 10, gy = my + GRID_TOP_OFFSET;
        context.drawCenteredTextWithShadow(textRenderer, "Choose Crafting Output", mx + mw / 2, my + 8, GuiColors.ACCENT);
        context.drawText(textRenderer, "Crafting Outputs", mx + 12, gy - 12, GuiColors.TEXT_MUTED, false);
        
        int sbY = my + 25;
        context.fill(mx + 10, sbY, mx + mw - 10, sbY + 16, GuiColors.BG_LIGHT);
        GuiRenderer.drawOutline(context, mx + 10, sbY, mw - 20, 16, GuiColors.ACCENT);
        
        String displaySearch = searchText.isBlank() ? "Search items..." : searchText;
        int searchColor = searchText.isBlank() ? GuiColors.TEXT_MUTED : GuiColors.TEXT;
        if (!searchText.isBlank() && (System.currentTimeMillis() / 500) % 2 == 0) {
            displaySearch += "|";
        }
        context.drawText(textRenderer, displaySearch, mx + 15, sbY + 4, searchColor, false);
        
        int cols = GRID_COLUMNS;
        int size = GRID_CELL_SIZE;
        int gridWindowHeight = getGridWindowHeight();
        int totalRows = (int) Math.ceil((double) filteredEntries.size() / cols);
        int totalHeight = totalRows * size;
        int maxScroll = getMaxScroll();
        
        context.enableScissor(mx, gy, mx + mw, gy + gridWindowHeight);
        for (int i = 0; i < filteredEntries.size(); i++) {
            int r = i / cols;
            int c = i % cols;
            int x = gx + c * size;
            int y = (int) (gy + r * size - scrollAmount);
            
            boolean h = mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size && mouseY >= gy && mouseY < gy + gridWindowHeight;
            context.fill(x + 2, y + 2, x + size - 2, y + size - 2, h ? GuiColors.BG_LIGHT : 0x33FFFFFF);
            if (h) GuiRenderer.drawOutline(context, x + 2, y + 2, size - 4, size - 4, GuiColors.ACCENT);
            
            context.drawItem(filteredEntries.get(i).stack, x + (size-16)/2, y + (size-16)/2);
            
            if (h) {
                context.drawTooltip(textRenderer, List.of(Text.literal(filteredEntries.get(i).displayName)), mouseX, mouseY);
            }
        }
        context.disableScissor();

        if (maxScroll > 0) {
            int scrollbarX = mx + mw - 6;
            int sbH = (int) (gridWindowHeight * ((double) gridWindowHeight / totalHeight));
            int sbHandleY = gy + (int) (scrollAmount * (gridWindowHeight - sbH) / maxScroll);
            context.fill(scrollbarX, gy, scrollbarX + 2, gy + gridWindowHeight, 0x33FFFFFF);
            context.fill(scrollbarX, sbHandleY, scrollbarX + 2, sbHandleY + sbH, GuiColors.ACCENT);
        }
        
        context.drawText(textRenderer, "Esc to go back", mx + 10, my + mh - 12, GuiColors.TEXT_MUTED, false);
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
            client.setScreen(parent);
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
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        int maxScroll = getMaxScroll();
        scrollAmount = net.minecraft.util.math.MathHelper.clamp(scrollAmount - verticalAmount * 20, 0, maxScroll);
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int mw = PICKER_WIDTH, mh = PICKER_HEIGHT;
        int mx = (width - mw) / 2, my = (height - mh) / 2;
        int gx = mx + 10, gy = my + GRID_TOP_OFFSET;
        int cols = GRID_COLUMNS, size = GRID_CELL_SIZE;
        
        for (int i = 0; i < filteredEntries.size(); i++) {
            int r = i / cols;
            int c = i % cols;
            int x = gx + c * size;
            int y = (int) (gy + r * size - scrollAmount);
            
            if (y + size < gy || y > gy + getGridWindowHeight()) continue;
            
            if (mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size) {
                onSelect.accept(filteredEntries.get(i).id);
                client.setScreen(parent);
                return true;
            }
        }
        
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
