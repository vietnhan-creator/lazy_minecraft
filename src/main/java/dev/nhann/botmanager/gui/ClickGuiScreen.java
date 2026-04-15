package dev.nhann.botmanager.gui;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalGetToBlock;
import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.chest.ChestEntry;
import dev.nhann.botmanager.chest.ChestRegistry;
import dev.nhann.botmanager.chest.FilterProfile;
import dev.nhann.botmanager.chest.FilterProfileRegistry;
import dev.nhann.botmanager.config.BotManagerConfig;
import dev.nhann.botmanager.config.ConfigManager;
import dev.nhann.botmanager.nodes.NodeRegistry;
import dev.nhann.botmanager.orchestrator.Orchestrator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

public class ClickGuiScreen extends Screen {
    private static final int SIDEBAR_W = 180;
    private static final int ITEM_H = 20;
    private static final int PADDING = 8;
    private static final int SPACING = 4;
    private static final int SECTION_GAP = 12;
    private static final int OUTER_MARGIN = 16;

    private final Map<String, GuiRenderer.Rect> clickTargets = new LinkedHashMap<>();
    private Tab selectedTab = Tab.OVERVIEW;
    private int scrollOffset;
    private int scrollOffsetManaged;
    private int scrollOffsetDiscovered;
    private int maxScroll;
    private int maxScrollManaged;
    private int maxScrollDiscovered;

    private KeyBinding pendingKeyBinding;
    private String renamingChestId;
    private StringBuilder renamingValue = new StringBuilder();

    private enum DropdownSide { NONE, MANAGED, DISCOVERED }
    private DropdownSide activeDropdown = DropdownSide.NONE;
    private String filterManaged = "All";
    private String filterDiscovered = "All";
    private String searchQueryManaged = "";
    private boolean searchFocused = false;
    private int dropdownScrollManaged = 0;
    private int dropdownScrollDiscovered = 0;

    public ClickGuiScreen() {
        super(Text.literal("BotManager"));
    }

    private float getUiScale() {
        if (width < 600) {
            return Math.max(0.75f, (float)width / 600f);
        }
        return 1.0f;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        clickTargets.clear();

        float scale = getUiScale();
        int smX = (int)(mouseX / scale);
        int smY = (int)(mouseY / scale);

        context.getMatrices().pushMatrix();
        context.getMatrices().scale(scale, scale);

        int sidebarX = OUTER_MARGIN;
        int sidebarY = OUTER_MARGIN;
        int sidebarH = (int)((height / scale) - OUTER_MARGIN * 2);
        int contentX = sidebarX + SIDEBAR_W + SECTION_GAP;
        int contentMaxW = (int)((width / scale) - contentX - OUTER_MARGIN);
        int contentW = Math.min(520, contentMaxW);
        int contentY = OUTER_MARGIN;
        int contentMaxH = (int)((height / scale) - OUTER_MARGIN * 2);

        GuiRenderer.drawPanel(context, sidebarX, sidebarY, SIDEBAR_W, sidebarH);
        renderSidebar(context, sidebarX, sidebarY, sidebarH, smX, smY);

        int innerW = contentW - PADDING * 2;
        int measuredContentH = measureContent(innerW);
        int visibleInnerH = Math.min(contentMaxH - PADDING * 2, measuredContentH);
        int contentH = visibleInnerH + PADDING * 2;
        maxScroll = Math.max(0, measuredContentH - visibleInnerH);
        scrollOffset = MathHelper.clamp(scrollOffset, 0, maxScroll);

        if (selectedTab == Tab.CONTAINERS) {
            renderChestsTab(context, contentX, contentY, contentW, contentMaxH, smX, smY);
        } else {
            GuiRenderer.drawPanel(context, contentX, contentY, contentW, contentH);
            int scissorX = contentX + PADDING;
            int scissorY = contentY + PADDING;
            
            enableScaledScissor(context, scale, scissorX, scissorY, scissorX + innerW, scissorY + visibleInnerH);
            renderContent(context, scissorX, scissorY - scrollOffset, innerW, smX, smY);
            context.disableScissor();
        }

        context.getMatrices().popMatrix();
    }

    private void enableScaledScissor(DrawContext context, float scale, int x1, int y1, int x2, int y2) {
        // Minecraft's DrawContext.enableScissor in 1.21.x applies its own scale factor.
        // If we have scaled the matrix, we must transform the coordinates back to 
        // what the unscaled scissor expects.
        context.enableScissor(
            Math.round(x1 * scale), 
            Math.round(y1 * scale), 
            Math.round(x2 * scale), 
            Math.round(y2 * scale)
        );
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        float scale = getUiScale();
        int smX = (int)(mouseX / scale);
        int smY = (int)(mouseY / scale);

        for (Map.Entry<String, GuiRenderer.Rect> entry : clickTargets.entrySet()) {
            if (!entry.getValue().contains(smX, smY)) {
                continue;
            }
            if (button != 0) {
                return super.mouseClicked(mouseX, mouseY, button);
            }

            if (renamingChestId != null) {
                return super.mouseClicked(mouseX, mouseY, button);
            }

            if (activeDropdown != DropdownSide.NONE && !entry.getKey().startsWith("filter_item:")) {
                activeDropdown = DropdownSide.NONE;
            }

            if (searchFocused && !entry.getKey().equals("action:search")) {
                searchFocused = false;
            }

            handleClick(entry.getKey());
            return true;
        }

        if (activeDropdown != DropdownSide.NONE) {
            activeDropdown = DropdownSide.NONE;
        }
        
        if (searchFocused) {
            searchFocused = false;
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (searchFocused) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_ENTER) {
                searchFocused = false;
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE && searchQueryManaged.length() > 0) {
                searchQueryManaged = searchQueryManaged.substring(0, searchQueryManaged.length() - 1);
                scrollOffsetManaged = 0;
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_V && (InputUtil.isKeyPressed(MinecraftClient.getInstance().getWindow().getHandle(), GLFW.GLFW_KEY_LEFT_CONTROL) || InputUtil.isKeyPressed(MinecraftClient.getInstance().getWindow().getHandle(), GLFW.GLFW_KEY_RIGHT_CONTROL))) {
                String clipboard = client.keyboard.getClipboard();
                if (clipboard != null) {
                    searchQueryManaged += clipboard;
                    scrollOffsetManaged = 0;
                }
                return true;
            }
            return true; // Block other keys while searching
        }

        if (renamingChestId != null) {
            if (keyCode == GLFW.GLFW_KEY_ENTER) {
                ChestRegistry.rename(renamingChestId, renamingValue.toString());
                renamingChestId = null;
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE && renamingValue.length() > 0) {
                renamingValue.setLength(renamingValue.length() - 1);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                renamingChestId = null;
                return true;
            }
            return true;
        }

        if (pendingKeyBinding != null) {
            if (keyCode != GLFW.GLFW_KEY_ESCAPE) {
                InputUtil.Key key = InputUtil.fromKeyCode(keyCode, scanCode);
                pendingKeyBinding.setBoundKey(key);
                KeyBinding.updateKeysByCode();
                ConfigManager.saveNow(BotManagerMod.getOrchestrator());
            }
            pendingKeyBinding = null;
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (searchFocused) {
            searchQueryManaged += chr;
            scrollOffsetManaged = 0;
            return true;
        }
        if (renamingChestId != null) {
            if (textRenderer.getWidth(renamingValue.toString() + chr) < 140) {
                renamingValue.append(chr);
            }
            return true;
        }
        return super.charTyped(chr, modifiers);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        float scale = getUiScale();
        int smY = (int)(mouseY / scale);
        int scrollDelta = (int) (verticalAmount * 18);
        
        if (activeDropdown != DropdownSide.NONE) {
            if (activeDropdown == DropdownSide.MANAGED) dropdownScrollManaged -= scrollDelta;
            else dropdownScrollDiscovered -= scrollDelta;
            return true;
        }

        if (selectedTab == Tab.CONTAINERS) {
            int halfH = (int)((height / scale) / 2);
            if (smY < halfH) {
                scrollOffsetManaged = MathHelper.clamp(scrollOffsetManaged - scrollDelta, 0, maxScrollManaged);
            } else {
                scrollOffsetDiscovered = MathHelper.clamp(scrollOffsetDiscovered - scrollDelta, 0, maxScrollDiscovered);
            }
        } else {
            scrollOffset = MathHelper.clamp(scrollOffset - scrollDelta, 0, maxScroll);
        }
        return true;
    }

    private void renderSidebar(DrawContext context, int x, int y, int height, int mouseX, int mouseY) {
        context.drawText(textRenderer, title, x + PADDING, y + PADDING, GuiColors.TEXT, false);

        int tabY = y + PADDING + textRenderer.fontHeight + SECTION_GAP;
        for (Tab tab : Tab.values()) {
            GuiRenderer.Rect rect = new GuiRenderer.Rect(x + PADDING, tabY, SIDEBAR_W - PADDING * 2, ITEM_H);
            clickTargets.put("tab:" + tab.name(), rect);
            GuiRenderer.drawButton(context, textRenderer, rect, tab.label, selectedTab == tab, rect.contains(mouseX, mouseY));
            tabY += ITEM_H + SPACING;
        }

        Orchestrator orchestrator = BotManagerMod.getOrchestrator();
        int statusY = y + height - (textRenderer.fontHeight + SPACING) * 3 - PADDING;
        context.drawText(textRenderer, "State", x + PADDING, statusY, GuiColors.TEXT_MUTED, false);
        context.drawText(
            textRenderer,
            UiText.humanizeIdentifier(orchestrator.getState().name()),
            x + PADDING,
            statusY + textRenderer.fontHeight + SPACING,
            stateColor(orchestrator),
            false
        );
        String nodeName = orchestrator.getCurrentNodeName();
        if (nodeName.length() > 20) nodeName = nodeName.substring(0, 17) + "...";
        context.drawText(textRenderer, nodeName, x + PADDING, statusY + (textRenderer.fontHeight + SPACING) * 2, GuiColors.TEXT, false);
    }

    private int measureContent(int width) {
        return renderContent(null, 0, 0, width, 0, 0);
    }

    private int renderContent(DrawContext context, int x, int y, int width, int mouseX, int mouseY) {
        return switch (selectedTab) {
            case OVERVIEW -> renderOverview(context, x, y, width, mouseX, mouseY);
            case SETTINGS -> renderSettings(context, x, y, width, mouseX, mouseY);
            default -> 0;
        };
    }

    private int renderOverview(DrawContext context, int x, int y, int width, int mouseX, int mouseY) {
        int currentY = y;
        currentY += drawHeading(context, x, currentY, "Overview");
        currentY += SPACING;

        Orchestrator orchestrator = BotManagerMod.getOrchestrator();
        currentY += drawLabelValue(context, x, currentY, "Pipeline Status", UiText.humanizeIdentifier(orchestrator.getState().name()));
        currentY += SPACING;
        currentY += drawLabelValue(context, x, currentY, "Current Node", orchestrator.getCurrentNodeName());
        currentY += SPACING;
        currentY += drawLabelValue(context, x, currentY, "Known Containers", Integer.toString(ChestRegistry.getAll().size()));
        currentY += SECTION_GAP;

        int buttonW = (width - SPACING) / 2;
        currentY += drawActionButton(context, "action:start", "Start", x, currentY, buttonW, mouseX, mouseY);
        drawActionButton(context, "action:stop", "Stop", x + buttonW + SPACING, currentY - ITEM_H, buttonW, mouseX, mouseY);
        currentY += SECTION_GAP;

        currentY += drawHeading(context, x, currentY, "Pipeline");
        currentY += drawActionButton(context, "action:node_editor", "Open Pipeline Editor", x, currentY, width, mouseX, mouseY);
        currentY += SPACING;
        
        List<dev.nhann.botmanager.nodes.PipelineNode> nodes = orchestrator.getGraph().getNodes();
        if (nodes.isEmpty()) {
            currentY += drawTextLine(context, x + 8, currentY, "No nodes yet. Open the editor to add one.", GuiColors.TEXT_MUTED);
        } else {
            for (int i = 0; i < nodes.size(); i++) {
                String line = (i + 1) + ". " + NodeRegistry.getDisplayNameFor(nodes.get(i));
                currentY += drawTextLine(context, x + 8, currentY, line, GuiColors.TEXT);
            }
        }

        currentY += SECTION_GAP;
        currentY += drawHeading(context, x, currentY, "Status");
        currentY += drawTextLine(context, x + 8, currentY, orchestrator.getStatusMessage(), GuiColors.TEXT);

        return currentY - y;
    }

    private void renderChestsTab(DrawContext context, int x, int y, int width, int height, int mouseX, int mouseY) {
        int halfH = height / 2;
        int innerW = width - PADDING * 2;
        int headerH = PADDING + (ITEM_H + SPACING) * 2; // Two rows of height
        int listH = halfH - headerH - PADDING;

        List<ChestEntry> all = ChestRegistry.getAll();
        
        // 1. Managed Containers (Top)
        GuiRenderer.drawPanel(context, x, y, width, halfH);
        
        List<ChestEntry> registered = all.stream()
            .filter(ChestEntry::isRegistered)
            .filter(e -> filterManaged.equals("All") || e.getType().equals(filterManaged))
            .filter(e -> searchQueryManaged.isBlank() || (e.getName() != null && e.getName().toLowerCase().contains(searchQueryManaged.toLowerCase())))
            .toList();

        if (context != null) {
            // Row 1: Heading
            drawHeading(context, x + PADDING, y + PADDING, "Managed Containers");

            // Row 2: Search and Buttons
            int row2Y = y + PADDING + ITEM_H + SPACING;
            
            // Search Box (Responsive width)
            int searchW = width - 205 - PADDING * 3 - 5;
            GuiRenderer.Rect searchRect = new GuiRenderer.Rect(x + PADDING, row2Y, searchW, ITEM_H);
            clickTargets.put("action:search", searchRect);
            
            String displayText = (searchQueryManaged.isEmpty() && !searchFocused) ? "Search containers..." : searchQueryManaged;
            if (searchFocused && (System.currentTimeMillis() / 500) % 2 == 0) displayText += "|";
            GuiRenderer.drawButton(context, textRenderer, searchRect, displayText, searchFocused, searchRect.contains(mouseX, mouseY));

            // Buttons
            drawActionButton(context, "dropdown:managed", "Filter: " + filterManaged, x + width - 205 - PADDING, row2Y, 100, mouseX, mouseY);
            drawActionButton(context, "action:scan", "Scan Nearby", x + width - 100 - PADDING, row2Y, 100, mouseX, mouseY);
        }
        
        int managedContentH = measureChestList(innerW, registered, "", true);
        maxScrollManaged = Math.max(0, managedContentH - listH);
        
        int listY = y + headerH;
        float scale = getUiScale();
        enableScaledScissor(context, scale, x + PADDING, listY, x + width - PADDING, listY + listH);
        drawChestList(context, x + PADDING, listY - scrollOffsetManaged, innerW, registered, "", mouseX, mouseY, true);
        context.disableScissor();

        // 2. New Discoveries (Bottom)
        int panelGap = 10;
        int bottomY = (int)((height / scale) / 2) + panelGap;
        int bottomH = (int)((height / scale) - bottomY);
        GuiRenderer.drawPanel(context, x, bottomY, width, bottomH);
        
        List<ChestEntry> discovered = all.stream()
            .filter(e -> !e.isRegistered())
            .filter(e -> filterDiscovered.equals("All") || e.getType().equals(filterDiscovered))
            .toList();

        if (context != null) {
            drawHeading(context, x + PADDING, bottomY + PADDING, "New Discoveries");
            int row2Y = bottomY + PADDING + ITEM_H + SPACING;
            drawActionButton(context, "dropdown:discovered", "Filter: " + filterDiscovered, x + width - 100 - PADDING, row2Y, 100, mouseX, mouseY);
        }

        int discListY = bottomY + headerH;
        int discListH = bottomH - headerH - PADDING;
        
        int discoveredContentH = measureChestList(innerW, discovered, "", false);
        maxScrollDiscovered = Math.max(0, discoveredContentH - discListH);

        enableScaledScissor(context, scale, x + PADDING, discListY, x + width - PADDING, discListY + discListH);
        drawChestList(context, x + PADDING, discListY - scrollOffsetDiscovered, innerW, discovered, "", mouseX, mouseY, false);
        context.disableScissor();

        // 3. Render Filter Dropdowns (Above everything else)
        if (activeDropdown == DropdownSide.MANAGED) {
            int row2Y = y + PADDING + ITEM_H + SPACING;
            renderFilterDropdown(context, x + width - 205 - PADDING, row2Y + ITEM_H, all.stream().filter(ChestEntry::isRegistered).map(ChestEntry::getType).distinct().toList(), true, mouseX, mouseY);
        } else if (activeDropdown == DropdownSide.DISCOVERED) {
            int row2Y = bottomY + PADDING + ITEM_H + SPACING;
            renderFilterDropdown(context, x + width - 100 - PADDING, row2Y + ITEM_H, all.stream().filter(e -> !e.isRegistered()).map(ChestEntry::getType).distinct().toList(), false, mouseX, mouseY);
        }
    }

    private void renderFilterDropdown(DrawContext context, int x, int y, List<String> types, boolean managed, int mouseX, int mouseY) {
        List<String> options = new ArrayList<>();
        options.add("All");
        options.addAll(types.stream().sorted().toList());

        int count = options.size();
        int visibleCount = Math.min(5, count);
        int dropdownH = visibleCount * ITEM_H + 4;
        int dropdownW = 100;
        
        // Flip detection
        int renderY = y;
        if (y + dropdownH > height - OUTER_MARGIN) {
            renderY = y - ITEM_H - dropdownH;
        }

        GuiRenderer.drawPanel(context, x, renderY, dropdownW, dropdownH);
        
        int scissorY = renderY + 2;
        int scissorH = visibleCount * ITEM_H;
        enableScaledScissor(context, getUiScale(), x, scissorY, x + dropdownW, scissorY + scissorH);
        
        int offset = managed ? dropdownScrollManaged : dropdownScrollDiscovered;
        int max = Math.max(0, (count * ITEM_H) - scissorH);
        offset = MathHelper.clamp(offset, 0, max);
        if (managed) dropdownScrollManaged = offset; else dropdownScrollDiscovered = offset;

        for (int i = 0; i < count; i++) {
            String opt = options.get(i);
            int optY = renderY + 2 + (i * ITEM_H) - offset;
            GuiRenderer.Rect rect = new GuiRenderer.Rect(x + 2, optY, dropdownW - 4, ITEM_H);
            
            boolean isSelected = opt.equals(managed ? filterManaged : filterDiscovered);
            boolean isHovered = rect.contains(mouseX, mouseY);
            
            clickTargets.put("filter_item:" + (managed ? "m:" : "d:") + opt, rect);
            GuiRenderer.drawButton(context, textRenderer, rect, opt, isSelected, isHovered);
        }
        
        context.disableScissor();
    }

    private int measureChestList(int width, List<ChestEntry> entries, String heading, boolean isManaged) {
        return drawChestList(null, 0, 0, width, entries, heading, 0, 0, isManaged);
    }

    private int drawChestList(DrawContext context, int x, int y, int width, List<ChestEntry> entries, String heading, int mouseX, int mouseY, boolean isManaged) {
        int currentY = y;
        if (heading != null && !heading.isEmpty()) {
            currentY += drawHeading(context, x, currentY, heading);
            currentY += SPACING;
        }

        if (entries.isEmpty()) {
            currentY += drawTextLine(context, x + 8, currentY, "No containers found for this filter.", GuiColors.TEXT_MUTED);
        } else {
            for (ChestEntry entry : entries) {
                currentY += drawChestEntry(context, x, currentY, width, entry, mouseX, mouseY, isManaged);
            }
        }
        return currentY - y;
    }

    private int drawChestEntry(DrawContext context, int x, int y, int width, ChestEntry entry, int mouseX, int mouseY, boolean isManaged) {
        int currentY = y;
        boolean isRenaming = renamingChestId != null && renamingChestId.equals(entry.getId());
        
        String typeTag = "[" + entry.getType() + "]";
        if (entry.isVirtual()) typeTag += " [Virtual]";
        currentY += drawTextLine(context, x, currentY, typeTag, GuiColors.TEXT_MUTED);

        String name = isRenaming ? renamingValue.toString() + "_" : (entry.isRegistered() ? entry.getDisplayName() : "Unregistered Container");
        int color = isRenaming ? GuiColors.ACCENT : (entry.hasCustomName() ? GuiColors.ACCENT : GuiColors.TEXT);
        
        // Make name clickable for renaming if registered
        if (entry.isRegistered() && context != null) {
            GuiRenderer.Rect nameRect = new GuiRenderer.Rect(x, currentY, 150, textRenderer.fontHeight);
            clickTargets.put("chest:rename_start:" + entry.getId(), nameRect);
        }
        
        currentY += drawTextLine(context, x, currentY, name, color);
        
        String coords = entry.getPos().getX() + ", " + entry.getPos().getY() + ", " + entry.getPos().getZ();
        currentY += drawTextLine(context, x + 8, currentY, coords, GuiColors.TEXT_MUTED);

        int buttonY = currentY;
        if (!isManaged) {
            drawActionButton(context, "chest:register:" + entry.getId(), "Add", x + 8, buttonY, 70, mouseX, mouseY);
        } else {
            drawActionButton(context, "chest:go:" + entry.getId(), "Visit", x + 8, buttonY, 60, mouseX, mouseY);
            drawActionButton(context, "chest:delete:" + entry.getId(), "Remove", x + 72, buttonY, 60, mouseX, mouseY);
        }

        return (currentY - y) + ITEM_H + SPACING;
    }

    private int renderSettings(DrawContext context, int x, int y, int width, int mouseX, int mouseY) {
        int currentY = y;
        currentY += drawHeading(context, x, currentY, "Settings");
        currentY += SPACING;
        
        currentY += drawSettingsRow(context, x, currentY, "Scan Radius", Integer.toString(ConfigManager.getScanRadius()), "setting:radius", mouseX, mouseY);
        currentY += SPACING;
        currentY += drawSettingsRow(context, x, currentY, "Chest Labels", UiText.toggle(ConfigManager.isShowChestNametags()), "setting:nametags", mouseX, mouseY);
        currentY += SPACING;
        currentY += drawSettingsRow(context, x, currentY, "Label Range", ConfigManager.getNametagRange() + "m", "setting:range", mouseX, mouseY);
        currentY += SPACING;
        currentY += SPACING;

        currentY += drawHeading(context, x, currentY, "Auto Eat");
        currentY += SPACING;
        currentY += drawSettingsRow(context, x, currentY, "Auto Eat", UiText.toggle(ConfigManager.isAutoEat()), "setting:auto_eat", mouseX, mouseY);
        currentY += SPACING;

        if (ConfigManager.isAutoEat()) {
            BotManagerConfig.AutoEatMode mode = ConfigManager.getAutoEatMode();
            currentY += drawSettingsRow(context, x, currentY, "Mode", mode.getLabel(), "setting:autoeat_mode", mouseX, mouseY);
            currentY += SPACING;

            if (mode == BotManagerConfig.AutoEatMode.THRESHOLD) {
                currentY += drawSettingsRow(context, x, currentY, "Hunger At", ConfigManager.getHungerThreshold() + "/20", "setting:autoeat_hunger", mouseX, mouseY);
                currentY += SPACING;
            } else if (mode == BotManagerConfig.AutoEatMode.HP_BASED) {
                currentY += drawSettingsRow(context, x, currentY, "Health At", ConfigManager.getHpThreshold() + " HP", "setting:autoeat_hp", mouseX, mouseY);
                currentY += SPACING;
            }
        }
        currentY += SPACING;

        currentY += drawHotkeyButton(context, x, currentY, "Open Menu", BotManagerMod.getOpenGuiKey(), mouseX, mouseY);
        currentY += SPACING;
        currentY += drawHotkeyButton(context, x, currentY, "Toggle Run", BotManagerMod.getTogglePipelineKey(), mouseX, mouseY);
        currentY += SPACING;
        currentY += drawHotkeyButton(context, x, currentY, "Scan Nearby", BotManagerMod.getScanChestsKey(), mouseX, mouseY);
        currentY += SECTION_GAP;

        currentY += drawActionButton(context, "action:reload", "Reload Settings", x, currentY, 140, mouseX, mouseY);
        currentY += SPACING;
        currentY += drawActionButton(context, "action:save", "Save Settings", x, currentY, 140, mouseX, mouseY);
        currentY += SPACING;
        currentY += drawActionButton(context, "action:node_editor", "Open Editor", x, currentY, 140, mouseX, mouseY);
        currentY += SECTION_GAP;

        currentY += drawHeading(context, x, currentY, "Item Filters");
        for (FilterProfile profile : FilterProfileRegistry.getAll()) {
            String mode = profile.isWhitelist() ? "Whitelist" : "Blacklist";
            currentY += drawTextLine(context, x, currentY, profile.getName() + "  [" + mode + "]", GuiColors.TEXT);
        }

        return currentY - y;
    }

    private int drawSettingsRow(DrawContext context, int x, int y, String label, String value, String id, int mouseX, int mouseY) {
        if (context != null) {
            context.drawText(textRenderer, label, x, y + 6, GuiColors.TEXT_MUTED, false);
            GuiRenderer.Rect btnRect = new GuiRenderer.Rect(x + 80, y, 80, ITEM_H);
            clickTargets.put(id, btnRect);
            GuiRenderer.drawButton(context, textRenderer, btnRect, value, false, btnRect.contains(mouseX, mouseY));
        }
        return ITEM_H;
    }

    private int drawHotkeyButton(DrawContext context, int x, int y, String label, KeyBinding binding, int mouseX, int mouseY) {
        String keyName = binding.getBoundKeyLocalizedText().getString();
        if (pendingKeyBinding == binding) {
            keyName = "Press a Key";
        }
        
        String id = "hotkey:" + binding.getTranslationKey();
        return drawSettingsRow(context, x, y, label, keyName, id, mouseX, mouseY);
    }

    private int drawHeading(DrawContext context, int x, int y, String text) {
        if (context != null) {
            context.drawText(textRenderer, text, x, y, GuiColors.ACCENT, false);
        }
        return textRenderer.fontHeight;
    }

    private int drawLabelValue(DrawContext context, int x, int y, String label, String value) {
        if (context != null) {
            return GuiRenderer.drawLabelValue(context, textRenderer, x, y, label, value);
        }
        return textRenderer.fontHeight;
    }

    private int drawTextLine(DrawContext context, int x, int y, String text, int color) {
        if (context != null) {
            context.drawText(textRenderer, text, x, y, color, false);
        }
        return textRenderer.fontHeight + SPACING;
    }

    private int drawActionButton(DrawContext context, String id, String label, int x, int y, int width, int mouseX, int mouseY) {
        GuiRenderer.Rect rect = new GuiRenderer.Rect(x, y, width, ITEM_H);
        if (context != null) {
            clickTargets.put(id, rect);
            GuiRenderer.drawButton(context, textRenderer, rect, label, false, rect.contains(mouseX, mouseY));
        }
        return ITEM_H;
    }

    private int stateColor(Orchestrator orchestrator) {
        return switch (orchestrator.getState()) {
            case RUNNING -> GuiColors.SUCCESS;
            case PAUSED -> GuiColors.WARNING;
            case IDLE -> GuiColors.TEXT;
        };
    }

    private void handleClick(String id) {
        MinecraftClient client = MinecraftClient.getInstance();
        Orchestrator orchestrator = BotManagerMod.getOrchestrator();

        if (id.equals("action:search")) {
            searchFocused = true;
            activeDropdown = DropdownSide.NONE;
            return;
        }

        if (id.startsWith("tab:")) {
            selectedTab = Tab.valueOf(id.substring(4).toUpperCase());
            scrollOffset = 0;
            searchQueryManaged = "";
            searchFocused = false;
            return;
        }

        if (id.startsWith("chest:rename_start:")) {
            renamingChestId = id.substring(19);
            ChestEntry entry = ChestRegistry.getById(renamingChestId);
            if (entry != null) {
                renamingValue = new StringBuilder(entry.getName());
            }
            return;
        }

        if (id.startsWith("chest:register:")) {
            String chestId = id.substring(15);
            ChestEntry entry = ChestRegistry.getById(chestId);
            if (entry != null) {
                entry.setRegistered(true);
                ConfigManager.saveNow(orchestrator);
            }
            return;
        }

        if (id.startsWith("chest:delete:")) {
            String chestId = id.substring(13);
            ChestRegistry.unregister(chestId);
            return;
        }

        if (id.startsWith("chest:go:")) {
            String chestId = id.substring(9);
            ChestEntry entry = ChestRegistry.getById(chestId);
            if (entry != null) {
                if (!ChestRegistry.isEntryAvailableInCurrentWorld(entry, client)) {
                    if (client.player != null) {
                        client.player.sendMessage(Text.literal("Container is in another dimension or world."), true);
                    }
                    return;
                }

                // Keep the primary path visible, but hide secondary noise
                BaritoneAPI.getSettings().renderPath.value = true; 
                BaritoneAPI.getSettings().renderGoal.value = false;
                BaritoneAPI.getSettings().renderSelection.value = false;
                
                // Maximize parkour capabilities
                BaritoneAPI.getSettings().allowParkour.value = true;
                BaritoneAPI.getSettings().allowParkourAscend.value = true;
                BaritoneAPI.getSettings().allowParkourPlace.value = true;
                
                BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().setGoalAndPath(new GoalGetToBlock(entry.getPos()));
                client.setScreen(null);
            }
            return;
        }

        if (id.equals("setting:radius")) {
            int r = ConfigManager.getScanRadius();
            if (r >= 32) r = 8;
            else r += 8;
            ConfigManager.setScanRadius(r);
            return;
        }

        if (id.equals("setting:range")) {
            int range = ConfigManager.getNametagRange();
            if (range >= 50) range = 10;
            else range += 10;
            ConfigManager.setNametagRange(range);
            return;
        }

        if (id.equals("setting:nametags")) {
            ConfigManager.setShowChestNametags(!ConfigManager.isShowChestNametags());
            return;
        }

        if (id.equals("setting:auto_eat")) {
            ConfigManager.setAutoEat(!ConfigManager.isAutoEat());
            return;
        }

        if (id.equals("setting:autoeat_mode")) {
            BotManagerConfig.AutoEatMode mode = ConfigManager.getAutoEatMode();
            BotManagerConfig.AutoEatMode[] modes = BotManagerConfig.AutoEatMode.values();
            int nextIdx = (mode.ordinal() + 1) % modes.length;
            ConfigManager.setAutoEatMode(modes[nextIdx]);
            return;
        }

        if (id.equals("setting:autoeat_hunger")) {
            int h = ConfigManager.getHungerThreshold();
            if (h >= 19) h = 5;
            else h += 1;
            ConfigManager.setHungerThreshold(h);
            return;
        }

        if (id.equals("setting:autoeat_hp")) {
            int hp = ConfigManager.getHpThreshold();
            int maxPossible = client.player != null ? (int)client.player.getMaxHealth() : 20;
            int limit = maxPossible - 1;

            if (hp >= limit) hp = 5;
            else hp += 1;
            ConfigManager.setHpThreshold(hp);
            return;
        }

        if (id.startsWith("hotkey:")) {
            String translationKey = id.substring(7);
            if (BotManagerMod.getOpenGuiKey().getTranslationKey().equals(translationKey)) pendingKeyBinding = BotManagerMod.getOpenGuiKey();
            if (BotManagerMod.getTogglePipelineKey().getTranslationKey().equals(translationKey)) pendingKeyBinding = BotManagerMod.getTogglePipelineKey();
            if (BotManagerMod.getScanChestsKey().getTranslationKey().equals(translationKey)) pendingKeyBinding = BotManagerMod.getScanChestsKey();
            return;
        }

        if (id.startsWith("dropdown:")) {
            boolean isManaged = id.substring(9).equals("managed");
            if (isManaged) {
                activeDropdown = activeDropdown == DropdownSide.MANAGED ? DropdownSide.NONE : DropdownSide.MANAGED;
            } else {
                activeDropdown = activeDropdown == DropdownSide.DISCOVERED ? DropdownSide.NONE : DropdownSide.DISCOVERED;
            }
            return;
        }

        if (id.startsWith("filter_item:")) {
            String data = id.substring(12);
            boolean managed = data.startsWith("m:");
            String filter = data.substring(2);
            if (managed) {
                filterManaged = filter;
                dropdownScrollManaged = 0;
            } else {
                filterDiscovered = filter;
                dropdownScrollDiscovered = 0;
            }
            activeDropdown = DropdownSide.NONE;
            return;
        }

        switch (id) {
            case "action:start" -> orchestrator.start(client);
            case "action:stop" -> orchestrator.stop(client);
            case "action:scan" -> ChestRegistry.scanNearby(client);
            case "action:reload" -> {
                if (orchestrator.isRunning()) {
                    orchestrator.stop(client);
                }
                ConfigManager.reloadFromDisk(orchestrator);
            }
            case "action:save" -> ConfigManager.saveNow(orchestrator);
            case "action:node_editor" -> client.setScreen(new NodeEditorScreen(this));
            default -> {
            }
        }
    }

    private enum Tab {
        OVERVIEW("Overview"),
        CONTAINERS("Containers"),
        SETTINGS("Settings");

        private final String label;

        Tab(String label) {
            this.label = label;
        }
    }
}
