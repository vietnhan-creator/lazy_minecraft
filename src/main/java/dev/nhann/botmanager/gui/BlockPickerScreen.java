package dev.nhann.botmanager.gui;

import net.minecraft.block.Block;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

public class BlockPickerScreen extends Screen {
    private final Screen parent;
    private final Consumer<String> onSelect;
    
    private String searchText = "";
    private final List<BlockEntry> allEntries = new ArrayList<>();
    private List<BlockEntry> filteredEntries = new ArrayList<>();
    private double scrollAmount = 0;
    
    private static final List<Identifier> CURATED_BLOCKS = List.of(
        Identifier.of("minecraft:coal_ore"), Identifier.of("minecraft:iron_ore"),
        Identifier.of("minecraft:gold_ore"), Identifier.of("minecraft:diamond_ore"),
        Identifier.of("minecraft:emerald_ore"), Identifier.of("minecraft:lapis_ore"),
        Identifier.of("minecraft:redstone_ore"), Identifier.of("minecraft:copper_ore"),
        Identifier.of("minecraft:deepslate_coal_ore"), Identifier.of("minecraft:deepslate_iron_ore"),
        Identifier.of("minecraft:deepslate_gold_ore"), Identifier.of("minecraft:deepslate_diamond_ore"),
        Identifier.of("minecraft:deepslate_emerald_ore"), Identifier.of("minecraft:deepslate_lapis_ore"),
        Identifier.of("minecraft:deepslate_redstone_ore"), Identifier.of("minecraft:deepslate_copper_ore"),
        Identifier.of("minecraft:nether_gold_ore"), Identifier.of("minecraft:nether_quartz_ore"),
        Identifier.of("minecraft:ancient_debris"),
        
        Identifier.of("minecraft:oak_log"), Identifier.of("minecraft:spruce_log"),
        Identifier.of("minecraft:birch_log"), Identifier.of("minecraft:jungle_log"),
        Identifier.of("minecraft:acacia_log"), Identifier.of("minecraft:dark_oak_log"),
        Identifier.of("minecraft:mangrove_log"), Identifier.of("minecraft:cherry_log"),
        Identifier.of("minecraft:pale_oak_log"), Identifier.of("minecraft:crimson_stem"),
        Identifier.of("minecraft:warped_stem"), Identifier.of("minecraft:bamboo_block"),
        Identifier.of("minecraft:stripped_oak_log"), Identifier.of("minecraft:stripped_spruce_log"),
        Identifier.of("minecraft:stripped_birch_log"), Identifier.of("minecraft:stripped_jungle_log"),
        Identifier.of("minecraft:stripped_acacia_log"), Identifier.of("minecraft:stripped_dark_oak_log"),
        Identifier.of("minecraft:stripped_mangrove_log"), Identifier.of("minecraft:stripped_cherry_log"),
        Identifier.of("minecraft:stripped_pale_oak_log"), Identifier.of("minecraft:stripped_crimson_stem"),
        Identifier.of("minecraft:stripped_warped_stem"),
        
        Identifier.of("minecraft:stone"), Identifier.of("minecraft:cobblestone"),
        Identifier.of("minecraft:deepslate"), Identifier.of("minecraft:cobbled_deepslate"),
        Identifier.of("minecraft:granite"), Identifier.of("minecraft:diorite"),
        Identifier.of("minecraft:andesite"), Identifier.of("minecraft:tuff"),
        Identifier.of("minecraft:calcite"), Identifier.of("minecraft:dripstone_block"),
        Identifier.of("minecraft:smooth_basalt"), Identifier.of("minecraft:basalt"),
        Identifier.of("minecraft:blackstone"),
        
        Identifier.of("minecraft:dirt"), Identifier.of("minecraft:grass_block"),
        Identifier.of("minecraft:coarse_dirt"), Identifier.of("minecraft:rooted_dirt"),
        Identifier.of("minecraft:podzol"), Identifier.of("minecraft:mycelium"),
        Identifier.of("minecraft:mud"), Identifier.of("minecraft:sand"),
        Identifier.of("minecraft:red_sand"), Identifier.of("minecraft:gravel"),
        Identifier.of("minecraft:clay"), Identifier.of("minecraft:obsidian"),
        Identifier.of("minecraft:netherrack"), Identifier.of("minecraft:soul_sand"),
        Identifier.of("minecraft:soul_soil"), Identifier.of("minecraft:end_stone")
    );

    private record BlockEntry(String id, ItemStack stack, String displayName) {}

    public BlockPickerScreen(Screen parent, Consumer<String> onSelect) {
        super(Text.literal("Choose Mining Block"));
        this.parent = parent;
        this.onSelect = onSelect;
    }

    @Override
    protected void init() {
        if (allEntries.isEmpty()) {
            for (Identifier id : CURATED_BLOCKS) {
                if (id == null) continue;
                Block block = Registries.BLOCK.get(id);
                if (block == null || block == net.minecraft.block.Blocks.AIR) continue;
                ItemStack stack = new ItemStack(block.asItem());
                if (!stack.isEmpty()) {
                    allEntries.add(new BlockEntry(id.toString(), stack, stack.getName().getString()));
                }
            }
        }
        updateFilter();
    }

    private void updateFilter() {
        if (searchText.isEmpty()) {
            filteredEntries = new ArrayList<>(allEntries);
        } else {
            String q = searchText.toLowerCase(Locale.ROOT);
            filteredEntries = allEntries.stream()
                .filter(e -> e.displayName.toLowerCase(Locale.ROOT).contains(q) || e.id.contains(q))
                .toList();
        }
        clampScroll();
    }

    private int getGridWindowHeight() {
        return 220 - 75;
    }

    private int getMaxScroll() {
        int cols = 5;
        int size = 40;
        int totalRows = (int) Math.ceil((double) filteredEntries.size() / cols);
        int totalHeight = totalRows * size;
        return Math.max(0, totalHeight - getGridWindowHeight());
    }

    private void clampScroll() {
        scrollAmount = MathHelper.clamp(scrollAmount, 0, getMaxScroll());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xCC111111);
        
        int mw = 220, mh = 220;
        int mx = (width - mw) / 2, my = (height - mh) / 2;
        
        GuiRenderer.drawPanel(context, mx, my, mw, mh);
        GuiRenderer.drawOutline(context, mx, my, mw, mh, GuiColors.ACCENT);
        
        // Title and Header
        int gx = mx + 10, gy = my + 60;
        context.drawCenteredTextWithShadow(textRenderer, "Choose Mining Block", mx + mw / 2, my + 8, GuiColors.ACCENT);
        context.drawText(textRenderer, "Suggested Blocks", mx + 12, gy - 12, GuiColors.TEXT_MUTED, false);
        
        // Search bar label and input
        int sbY = my + 25;
        boolean searchFocused = true; // Always focused for now as we capture all chars
        int sbBorder = searchFocused ? GuiColors.ACCENT : GuiColors.BORDER;
        
        context.fill(mx + 10, sbY, mx + mw - 10, sbY + 16, GuiColors.BG_LIGHT);
        GuiRenderer.drawOutline(context, mx + 10, sbY, mw - 20, 16, sbBorder);
        
        String displaySearch = searchText.isBlank() ? "Search blocks..." : searchText;
        int searchColor = searchText.isBlank() ? GuiColors.TEXT_MUTED : GuiColors.TEXT;
        if (!searchText.isBlank() && (System.currentTimeMillis() / 500) % 2 == 0) {
            displaySearch += "|";
        }
        context.drawText(textRenderer, displaySearch, mx + 15, sbY + 4, searchColor, false);
        
        // Grid Viewport
        int cols = 5;
        int size = 40;
        int gridWindowHeight = getGridWindowHeight();
        int totalRows = (int) Math.ceil((double) filteredEntries.size() / cols);
        int totalHeight = totalRows * size;
        int maxScroll = getMaxScroll();
        
        // Render items with scroll offset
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
                context.drawTooltip(textRenderer, java.util.List.of(Text.literal(filteredEntries.get(i).displayName)), mouseX, mouseY);
            }
        }
        context.disableScissor();

        // Scrollbar
        if (maxScroll > 0) {
            int scrollbarX = mx + mw - 6;
            int sbH = (int) (gridWindowHeight * ((double) gridWindowHeight / totalHeight));
            int sbHandleY = gy + (int) (scrollAmount * (gridWindowHeight - sbH) / maxScroll);
            context.fill(scrollbarX, gy, scrollbarX + 2, gy + gridWindowHeight, 0x33FFFFFF); // Background
            context.fill(scrollbarX, sbHandleY, scrollbarX + 2, sbHandleY + sbH, GuiColors.ACCENT); // Handle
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
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        scrollAmount = MathHelper.clamp(scrollAmount - verticalAmount * 20, 0, getMaxScroll());
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int mw = 220, mh = 220;
        int mx = (width - mw) / 2, my = (height - mh) / 2;
        int gx = mx + 10, gy = my + 60;
        int cols = 5, size = 40;
        
        for (int i = 0; i < filteredEntries.size(); i++) {
            int r = i / cols;
            int c = i % cols;
            int x = gx + c * size;
            int y = (int) (gy + r * size - scrollAmount);
            
            if (y + size < gy || y > gy + getGridWindowHeight()) continue;
            
            if (mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size) {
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
    public boolean shouldPause() {
        return false;
    }
}
