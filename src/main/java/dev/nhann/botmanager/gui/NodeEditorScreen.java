package dev.nhann.botmanager.gui;

import dev.nhann.botmanager.BotManagerMod;
import dev.nhann.botmanager.config.ConfigManager;
import dev.nhann.botmanager.config.PipelineProfile;
import dev.nhann.botmanager.config.PipelineProfileRegistry;
import dev.nhann.botmanager.nodes.AbstractPipelineNode;
import dev.nhann.botmanager.nodes.AutoCraftNode;
import dev.nhann.botmanager.nodes.AutoSmeltNode;
import dev.nhann.botmanager.nodes.BotNode;
import dev.nhann.botmanager.nodes.NodeRegistry;
import dev.nhann.botmanager.nodes.NodeRole;
import dev.nhann.botmanager.nodes.NodeSetting;
import dev.nhann.botmanager.nodes.PipelineNode;
import dev.nhann.botmanager.orchestrator.HistoryManager;
import dev.nhann.botmanager.orchestrator.PipelineGraph;
import java.util.Arrays;
import java.util.HashMap;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Map;

public class NodeEditorScreen extends Screen {
    private static final int TOOLBAR_X = 10;
    private static final int TOOLBAR_Y = 10;
    private static final int TOOLBAR_BUTTON_H = 20;
    private static final int TOOLBAR_SMALL_BUTTON_W = 45;
    private static final int TOOLBAR_PROFILES_BUTTON_W = 70;
    private static final int TOOLBAR_GAP = 5;

    private static final int PROFILE_MODAL_W = 460;
    private static final int PROFILE_MODAL_H = 300;
    private static final int PROFILE_LIST_H = 178;
    private static final int PROFILE_ROW_H = 38;
    private static final int PROFILE_ROW_GAP = 4;
    private static final int PROFILE_BUTTON_H = 20;
    private static final int PROFILE_LIST_PADDING = 6;
    private static final int PROFILE_LOAD_W = 44;
    private static final int PROFILE_RENAME_W = 56;
    private static final int PROFILE_DELETE_W = 50;

    private final Screen parent;
    private final PipelineGraph graph;
    private final HistoryManager historyMan = new HistoryManager();

    private float panX = 0;
    private float panY = 0;
    private float zoom = 1.0f;

    private boolean draggingCanvas = false;
    private double lastMouseX;
    private double lastMouseY;

    private AbstractPipelineNode selectedNode = null;
    private boolean draggingNode = false;
    
    // Linking state
    private AbstractPipelineNode linkingSource = null;
    private boolean linking = false;
    
    // UI Modal state
    private AbstractPipelineNode settingsNode = null;
    private boolean showAddMenu = false;
    private int menuX, menuY;

    // Destruction Confirmation
    private boolean confirmingClear = false;

    // Settings Modal scroll and focus
    private float scrollOffset = 0;
    private String focusedKey = null;
    private String focusBuffer = "";
    private int listH = 180 - 45;
    
    private boolean showingProfileModal = false;
    private float profileScrollOffset = 0;
    private boolean newProfileNameFocused = true;
    private String newProfileName = "";
    private String renamingProfileId = null;
    private String renamingProfileValue = "";

    private Map<PipelineNode, Integer> cachedSequenceMap = new HashMap<>();

    private record ProfileModalLayout(
        int x,
        int y,
        int width,
        int height,
        GuiRenderer.Rect closeRect,
        GuiRenderer.Rect newNameRect,
        GuiRenderer.Rect createRect,
        GuiRenderer.Rect listRect
    ) {
    }

    private record ProfileRowLayout(
        GuiRenderer.Rect rowRect,
        GuiRenderer.Rect nameRect,
        GuiRenderer.Rect loadRect,
        GuiRenderer.Rect renameRect,
        GuiRenderer.Rect deleteRect
    ) {
    }

    private record ActiveProfileToolbarLayout(
        GuiRenderer.Rect labelRect,
        GuiRenderer.Rect saveRect
    ) {
    }

    private void refreshSequenceMap() {
        this.cachedSequenceMap = graph.getSequenceMap();
    }

    private void normalizeDefaultNodePositions() {
        List<PipelineNode> nodes = graph.getNodes();
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i) instanceof AbstractPipelineNode abs) {
                if (abs.getEditorX() == 100 && abs.getEditorY() == 100) {
                    abs.setEditorX(100 + i * 200);
                }
            }
        }
    }

    private GuiRenderer.Rect getClearRect() {
        return new GuiRenderer.Rect(TOOLBAR_X, TOOLBAR_Y, TOOLBAR_SMALL_BUTTON_W, TOOLBAR_BUTTON_H);
    }

    private GuiRenderer.Rect getUndoRect() {
        return new GuiRenderer.Rect(
            TOOLBAR_X + TOOLBAR_SMALL_BUTTON_W + TOOLBAR_GAP,
            TOOLBAR_Y,
            TOOLBAR_SMALL_BUTTON_W,
            TOOLBAR_BUTTON_H
        );
    }

    private GuiRenderer.Rect getRedoRect() {
        return new GuiRenderer.Rect(
            TOOLBAR_X + (TOOLBAR_SMALL_BUTTON_W + TOOLBAR_GAP) * 2,
            TOOLBAR_Y,
            TOOLBAR_SMALL_BUTTON_W,
            TOOLBAR_BUTTON_H
        );
    }

    private GuiRenderer.Rect getProfilesRect() {
        return new GuiRenderer.Rect(
            TOOLBAR_X + (TOOLBAR_SMALL_BUTTON_W + TOOLBAR_GAP) * 3,
            TOOLBAR_Y,
            TOOLBAR_PROFILES_BUTTON_W,
            TOOLBAR_BUTTON_H
        );
    }

    private ActiveProfileToolbarLayout getActiveProfileToolbarLayout(PipelineProfile profile) {
        if (profile == null || textRenderer == null) {
            return null;
        }

        int startX = getProfilesRect().right() + 10;
        int saveW = 48;
        int availableLabelW = width - startX - TOOLBAR_GAP - saveW - 10;
        if (availableLabelW < 90) {
            return null;
        }

        String label = "Current Profile: " + profile.getName();
        int labelW = Math.min(Math.max(140, textRenderer.getWidth(label) + 16), availableLabelW);
        GuiRenderer.Rect labelRect = new GuiRenderer.Rect(startX, TOOLBAR_Y, labelW, TOOLBAR_BUTTON_H);
        GuiRenderer.Rect saveRect = new GuiRenderer.Rect(labelRect.right() + TOOLBAR_GAP, TOOLBAR_Y, saveW, TOOLBAR_BUTTON_H);
        return new ActiveProfileToolbarLayout(labelRect, saveRect);
    }

    private ProfileModalLayout getProfileModalLayout() {
        int mx = (width - PROFILE_MODAL_W) / 2;
        int my = (height - PROFILE_MODAL_H) / 2;
        GuiRenderer.Rect closeRect = new GuiRenderer.Rect(mx + PROFILE_MODAL_W - 24, my + 8, 16, 16);
        GuiRenderer.Rect newNameRect = new GuiRenderer.Rect(mx + 12, my + 44, PROFILE_MODAL_W - 118, 20);
        GuiRenderer.Rect createRect = new GuiRenderer.Rect(mx + PROFILE_MODAL_W - 94, my + 44, 82, 20);
        GuiRenderer.Rect listRect = new GuiRenderer.Rect(mx + 12, my + 76, PROFILE_MODAL_W - 24, PROFILE_LIST_H);
        return new ProfileModalLayout(mx, my, PROFILE_MODAL_W, PROFILE_MODAL_H, closeRect, newNameRect, createRect, listRect);
    }

    private ProfileRowLayout getProfileRowLayout(ProfileModalLayout layout, int rowY) {
        int rowX = layout.listRect().x() + PROFILE_LIST_PADDING;
        int rowW = layout.listRect().width() - PROFILE_LIST_PADDING * 2;
        GuiRenderer.Rect rowRect = new GuiRenderer.Rect(rowX, rowY, rowW, PROFILE_ROW_H);

        int buttonsY = rowY + (PROFILE_ROW_H - PROFILE_BUTTON_H) / 2;
        int deleteX = rowRect.right() - 8 - PROFILE_DELETE_W;
        int renameX = deleteX - TOOLBAR_GAP - PROFILE_RENAME_W;
        int loadX = renameX - TOOLBAR_GAP - PROFILE_LOAD_W;

        GuiRenderer.Rect loadRect = new GuiRenderer.Rect(loadX, buttonsY, PROFILE_LOAD_W, PROFILE_BUTTON_H);
        GuiRenderer.Rect renameRect = new GuiRenderer.Rect(renameX, buttonsY, PROFILE_RENAME_W, PROFILE_BUTTON_H);
        GuiRenderer.Rect deleteRect = new GuiRenderer.Rect(deleteX, buttonsY, PROFILE_DELETE_W, PROFILE_BUTTON_H);
        GuiRenderer.Rect nameRect = new GuiRenderer.Rect(rowX + 8, rowY + 6, loadX - rowX - 16, 20);

        return new ProfileRowLayout(rowRect, nameRect, loadRect, renameRect, deleteRect);
    }

    private void openProfileModal() {
        showingProfileModal = true;
        profileScrollOffset = 0;
        newProfileNameFocused = true;
        renamingProfileId = null;
        renamingProfileValue = "";
    }

    private void closeProfileModal() {
        commitProfileRename();
        showingProfileModal = false;
        newProfileNameFocused = false;
    }

    private void startProfileRename(PipelineProfile profile) {
        if (profile == null) {
            return;
        }
        commitProfileRename();
        renamingProfileId = profile.getId();
        renamingProfileValue = profile.getName();
        newProfileNameFocused = false;
    }

    private void commitProfileRename() {
        if (renamingProfileId == null) {
            return;
        }
        PipelineProfileRegistry.rename(renamingProfileId, renamingProfileValue);
        renamingProfileId = null;
        renamingProfileValue = "";
    }

    private void createNewProfileFromCurrent() {
        PipelineProfileRegistry.saveCurrentAsNew(newProfileName, BotManagerMod.getOrchestrator());
        newProfileName = "";
        newProfileNameFocused = true;
        profileScrollOffset = 0;
        closeProfileModal();
    }

    private void saveCurrentToProfile(String id) {
        PipelineProfileRegistry.overwriteFromCurrent(id, BotManagerMod.getOrchestrator());
    }

    private void loadProfile(String id) {
        if (client == null) {
            return;
        }

        commitFocusBuffer();
        commitProfileRename();
        historyMan.push(graph.captureSnapshot());

        if (BotManagerMod.getOrchestrator().isRunning()) {
            BotManagerMod.getOrchestrator().stop(client);
        }

        if (PipelineProfileRegistry.loadInto(id, BotManagerMod.getOrchestrator())) {
            normalizeDefaultNodePositions();
            refreshSequenceMap();
            selectedNode = null;
            draggingNode = false;
            linking = false;
            linkingSource = null;
            historyMan.push(graph.captureSnapshot());
            ConfigManager.markDirty();
            closeProfileModal();
        }
    }

    private void pasteIntoFocusedProfileField() {
        if (client == null || client.keyboard == null) {
            return;
        }

        String clipboard = client.keyboard.getClipboard();
        if (clipboard == null || clipboard.isEmpty()) {
            return;
        }

        if (renamingProfileId != null) {
            renamingProfileValue = appendProfileText(renamingProfileValue, clipboard, 180);
        } else if (newProfileNameFocused) {
            newProfileName = appendProfileText(newProfileName, clipboard, 270);
        }
    }

    private String appendProfileText(String base, String addition, int maxWidth) {
        StringBuilder builder = new StringBuilder(base);
        for (int i = 0; i < addition.length(); i++) {
            char chr = addition.charAt(i);
            if (Character.isISOControl(chr)) {
                continue;
            }
            String next = builder.toString() + chr;
            if (textRenderer.getWidth(next) > maxWidth) {
                break;
            }
            builder.append(chr);
        }
        return builder.toString();
    }

    public NodeEditorScreen(Screen parent) {
        super(Text.literal("Pipeline Editor"));
        this.parent = parent;
        this.graph = BotManagerMod.getOrchestrator().getGraph();

        normalizeDefaultNodePositions();
        historyMan.push(graph.captureSnapshot());
    }

    private void pushState() {
        historyMan.push(graph.captureSnapshot());
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        commitFocusBuffer();
        commitProfileRename();
        ConfigManager.saveNow(BotManagerMod.getOrchestrator());
        client.setScreen(parent);
    }

    @Override
    protected void init() {
        refreshSequenceMap();
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xCC111111);
        
        var matrices = context.getMatrices();
        matrices.pushMatrix();
        matrices.translate(panX, panY);
        matrices.scale(zoom, zoom);
        
        drawGrid(context);

        float tMouseX = (mouseX - panX) / zoom;
        float tMouseY = (mouseY - panY) / zoom;
        
        // Calculate view boundaries for culling
        int viewLeft = (int)(-panX / zoom);
        int viewTop = (int)(-panY / zoom);
        int viewRight = viewLeft + (int)(width / zoom);
        int viewBottom = viewTop + (int)(height / zoom);

        renderConnections(context, viewLeft, viewTop, viewRight, viewBottom);

        for (PipelineNode node : graph.getNodes()) {
            if (node instanceof AbstractPipelineNode abs) {
                // Node Culling: Skip rendering if entirely off-screen
                int nx = abs.getEditorX(), ny = abs.getEditorY(), nw = 120, nh = 60;
                if (nx + nw < viewLeft || nx > viewRight || ny + nh < viewTop || ny > viewBottom) continue;
                
                renderNode(context, abs, (int)tMouseX, (int)tMouseY, cachedSequenceMap.getOrDefault(abs, -1));
            }
        }

        if (linking && linkingSource != null) {
            int x1 = linkingSource.getEditorX() + 120;
            int y1 = linkingSource.getEditorY() + 30;
            drawBezierWire(context, x1, y1, (int)tMouseX, (int)tMouseY, GuiColors.ACCENT);
        }

        matrices.popMatrix();

        renderToolbar(context, mouseX, mouseY);

        if (settingsNode != null) {
            renderSettingsModal(context, mouseX, mouseY);
        }

        if (showAddMenu) {
            renderAddMenu(context, mouseX, mouseY);
        }

        if (confirmingClear) {
            renderConfirmOverlay(context, mouseX, mouseY);
        }

        if (showingProfileModal) {
            renderProfileModal(context, mouseX, mouseY);
        }

        context.drawText(
            textRenderer,
            "Left Click: Drag | Shift + Left Click: Link | Right Click: Add | Middle Click: Pan | Ctrl + Z/Y: Undo/Redo",
            10,
            height - 20,
            GuiColors.TEXT_MUTED,
            false
        );
    }

    private void renderToolbar(DrawContext context, int mouseX, int mouseY) {
        GuiRenderer.Rect clearRect = getClearRect();
        GuiRenderer.Rect undoRect = getUndoRect();
        GuiRenderer.Rect redoRect = getRedoRect();
        GuiRenderer.Rect profilesRect = getProfilesRect();
        PipelineProfile activeProfile = PipelineProfileRegistry.getActive();

        GuiRenderer.drawButton(context, textRenderer, clearRect, "Clear", false, clearRect.contains(mouseX, mouseY));
        GuiRenderer.drawButton(context, textRenderer, undoRect, "Undo", false, historyMan.canUndo() && undoRect.contains(mouseX, mouseY));
        GuiRenderer.drawButton(context, textRenderer, redoRect, "Redo", false, historyMan.canRedo() && redoRect.contains(mouseX, mouseY));
        GuiRenderer.drawButton(context, textRenderer, profilesRect, "Profiles", showingProfileModal, profilesRect.contains(mouseX, mouseY));

        if (activeProfile != null) {
            renderActiveProfileToolbar(context, mouseX, mouseY, activeProfile);
        }
    }

    private void renderActiveProfileToolbar(DrawContext context, int mouseX, int mouseY, PipelineProfile activeProfile) {
        ActiveProfileToolbarLayout layout = getActiveProfileToolbarLayout(activeProfile);
        if (layout == null) {
            return;
        }

        String label = "Current Profile: " + activeProfile.getName();
        context.fill(
            layout.labelRect().x(),
            layout.labelRect().y(),
            layout.labelRect().right(),
            layout.labelRect().bottom(),
            GuiColors.ACCENT_DIM
        );
        GuiRenderer.drawOutline(
            context,
            layout.labelRect().x(),
            layout.labelRect().y(),
            layout.labelRect().width(),
            layout.labelRect().height(),
            GuiColors.ACCENT
        );
        GuiRenderer.drawTextWithClipping(
            context,
            textRenderer,
            label,
            layout.labelRect().x() + 6,
            layout.labelRect().y() + 6,
            layout.labelRect().width() - 12,
            GuiColors.TEXT
        );
        GuiRenderer.drawButton(context, textRenderer, layout.saveRect(), "Save", false, layout.saveRect().contains(mouseX, mouseY));
    }

    private void renderProfileModal(DrawContext context, int mouseX, int mouseY) {
        context.fill(0, 0, width, height, 0x88000000);

        ProfileModalLayout layout = getProfileModalLayout();
        GuiRenderer.drawPanel(context, layout.x(), layout.y(), layout.width(), layout.height());
        GuiRenderer.drawOutline(context, layout.x(), layout.y(), layout.width(), layout.height(), GuiColors.ACCENT);

        context.drawText(textRenderer, "Pipeline Profiles", layout.x() + 12, layout.y() + 10, GuiColors.ACCENT, false);
        boolean closeHovered = layout.closeRect().contains(mouseX, mouseY);
        context.drawText(textRenderer, "X", layout.closeRect().x() + 4, layout.closeRect().y() + 4, closeHovered ? GuiColors.ERROR : GuiColors.TEXT_MUTED, false);

        String summary = "Current pipeline: " + graph.getNodes().size() + " nodes, " + graph.getConnections().size() + " links";
        context.drawText(textRenderer, summary, layout.x() + 12, layout.y() + 28, GuiColors.TEXT_MUTED, false);

        drawProfileTextField(
            context,
            layout.newNameRect(),
            newProfileName,
            newProfileNameFocused && renamingProfileId == null,
            "New profile name"
        );
        GuiRenderer.drawButton(
            context,
            textRenderer,
            layout.createRect(),
            "Create",
            false,
            layout.createRect().contains(mouseX, mouseY)
        );

        GuiRenderer.drawPanel(context, layout.listRect().x(), layout.listRect().y(), layout.listRect().width(), layout.listRect().height());

        List<PipelineProfile> profiles = PipelineProfileRegistry.getAll();
        int contentHeight = profiles.isEmpty()
            ? 0
            : PROFILE_LIST_PADDING * 2 + profiles.size() * PROFILE_ROW_H + Math.max(0, profiles.size() - 1) * PROFILE_ROW_GAP;
        int maxScroll = Math.max(0, contentHeight - layout.listRect().height() + 2);
        profileScrollOffset = MathHelper.clamp(profileScrollOffset, 0, maxScroll);

        context.enableScissor(
            layout.listRect().x() + 1,
            layout.listRect().y() + 1,
            layout.listRect().right() - 1,
            layout.listRect().bottom() - 1
        );

        if (profiles.isEmpty()) {
            context.drawText(
                textRenderer,
                "No saved profiles yet. Create one from the current pipeline.",
                layout.listRect().x() + 12,
                layout.listRect().y() + 12,
                GuiColors.TEXT_MUTED,
                false
            );
        } else {
            int rowY = layout.listRect().y() + PROFILE_LIST_PADDING - (int) profileScrollOffset;
            for (PipelineProfile profile : profiles) {
                renderProfileRow(context, mouseX, mouseY, layout, profile, rowY);
                rowY += PROFILE_ROW_H + PROFILE_ROW_GAP;
            }
        }

        context.disableScissor();

        context.drawText(
            textRenderer,
            "Load a profile here, then use Save in the toolbar to update the profile you're editing.",
            layout.x() + 12,
            layout.y() + layout.height() - 24,
            GuiColors.TEXT_MUTED,
            false
        );
        context.drawText(
            textRenderer,
            "Enter saves text. Esc closes this window.",
            layout.x() + 12,
            layout.y() + layout.height() - 12,
            GuiColors.TEXT_MUTED,
            false
        );
    }

    private void renderProfileRow(
        DrawContext context,
        int mouseX,
        int mouseY,
        ProfileModalLayout layout,
        PipelineProfile profile,
        int rowY
    ) {
        ProfileRowLayout rowLayout = getProfileRowLayout(layout, rowY);
        boolean hovered = rowLayout.rowRect().contains(mouseX, mouseY);
        boolean renaming = profile.getId().equals(renamingProfileId);
        boolean active = profile.getId().equals(PipelineProfileRegistry.getActiveProfileId());
        int borderColor = renaming || active ? GuiColors.ACCENT : hovered ? GuiColors.TEXT_MUTED : GuiColors.BORDER;

        context.fill(
            rowLayout.rowRect().x(),
            rowLayout.rowRect().y(),
            rowLayout.rowRect().right(),
            rowLayout.rowRect().bottom(),
            active ? GuiColors.ACCENT_DIM : hovered ? GuiColors.BG_LIGHT : GuiColors.BG
        );
        GuiRenderer.drawOutline(
            context,
            rowLayout.rowRect().x(),
            rowLayout.rowRect().y(),
            rowLayout.rowRect().width(),
            rowLayout.rowRect().height(),
            borderColor
        );

        if (renaming) {
            drawProfileTextField(context, rowLayout.nameRect(), renamingProfileValue, true, "Profile name");
        } else {
            GuiRenderer.drawTextWithClipping(
                context,
                textRenderer,
                profile.getName(),
                rowLayout.nameRect().x(),
                rowLayout.nameRect().y(),
                rowLayout.nameRect().width(),
                GuiColors.TEXT
            );
        }

        String detail = (active ? "Active | " : "") + profile.getPipeline().size() + " nodes | " + profile.getPipelineConnections().size() + " links";
        context.drawText(textRenderer, detail, rowLayout.nameRect().x(), rowLayout.rowRect().y() + 22, GuiColors.TEXT_MUTED, false);

        GuiRenderer.drawButton(context, textRenderer, rowLayout.loadRect(), "Load", false, rowLayout.loadRect().contains(mouseX, mouseY));
        GuiRenderer.drawButton(
            context,
            textRenderer,
            rowLayout.renameRect(),
            renaming ? "Done" : "Rename",
            renaming,
            rowLayout.renameRect().contains(mouseX, mouseY)
        );
        GuiRenderer.drawButton(context, textRenderer, rowLayout.deleteRect(), "Remove", false, rowLayout.deleteRect().contains(mouseX, mouseY));
    }

    private void drawProfileTextField(DrawContext context, GuiRenderer.Rect rect, String value, boolean focused, String placeholder) {
        context.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), focused ? GuiColors.ACCENT_DIM : GuiColors.BG);
        GuiRenderer.drawOutline(context, rect.x(), rect.y(), rect.width(), rect.height(), focused ? GuiColors.ACCENT : GuiColors.BORDER);

        String display = value;
        int color = GuiColors.TEXT;
        if (display.isEmpty() && !focused) {
            display = placeholder;
            color = GuiColors.TEXT_MUTED;
        }
        if (focused && (System.currentTimeMillis() / 500) % 2 == 0) {
            display += "|";
        }

        GuiRenderer.drawTextWithClipping(context, textRenderer, display, rect.x() + 6, rect.y() + 6, rect.width() - 12, color);
    }

    private void renderConfirmOverlay(DrawContext context, int mouseX, int mouseY) {
        context.fill(0, 0, width, height, 0xAA000000);
        int mw = 160, mh = 60;
        int mx = (width - mw) / 2, my = (height - mh) / 2;
        
        GuiRenderer.drawPanel(context, mx, my, mw, mh);
        context.drawCenteredTextWithShadow(textRenderer, "Clear the current pipeline?", mx + mw / 2, my + 10, GuiColors.TEXT);
        
        GuiRenderer.Rect yes = new GuiRenderer.Rect(mx + 10, my + 30, 65, 20);
        GuiRenderer.Rect no = new GuiRenderer.Rect(mx + mw - 75, my + 30, 65, 20);
        
        GuiRenderer.drawButton(context, textRenderer, yes, "Clear All", false, yes.contains(mouseX, mouseY));
        GuiRenderer.drawButton(context, textRenderer, no, "Cancel", false, no.contains(mouseX, mouseY));
    }

    private void renderAddMenu(DrawContext context, int mouseX, int mouseY) {
        var metaList = NodeRegistry.getAllMeta();
        int mw = 100;
        int mh = metaList.size() * 15 + 10;
        GuiRenderer.drawPanel(context, menuX, menuY, mw, mh);
        int oy = menuY + 5;
        for (var meta : metaList) {
            boolean h = mouseX >= menuX && mouseX < menuX + mw && mouseY >= oy && mouseY < oy + 12;
            context.drawText(textRenderer, meta.displayName(), menuX + 5, oy, h ? GuiColors.ACCENT : GuiColors.TEXT, false);
            oy += 15;
        }
    }

    private void drawBezierWire(DrawContext context, int x1, int y1, int x2, int y2, int color) {
        int dx = Math.abs(x2 - x1);
        int offset = Math.max(40, dx / 2); // Reduced offset for tighter curves
        
        int prevX = x1, prevY = y1;
        int steps = 16; // Significant reduction from 50 to 16 steps
        for (int i = 1; i <= steps; i++) {
            float t = (float) i / steps;
            float it = 1.0f - t;
            
            float fx = it*it*it*x1 + 3*it*it*t*(x1 + offset) + 3*it*t*t*(x2 - offset) + t*t*t*x2;
            float fy = it*it*it*y1 + 3*it*it*t*y1 + 3*it*t*t*y2 + t*t*t*y2;
            
            int curX = Math.round(fx);
            int curY = Math.round(fy);
            
            drawLine(context, prevX, prevY, curX, curY, color);
            prevX = curX; prevY = curY;
        }
    }

    private void drawLine(DrawContext context, int x1, int y1, int x2, int y2, int color) {
        int dx = x2 - x1;
        int dy = y2 - y1;
        int absDx = Math.abs(dx);
        int absDy = Math.abs(dy);
        
        if (absDx == 0 && absDy == 0) return;

        // Optimized segments: Draw 5px chunks instead of pixels to reduce fill calls
        int steps = Math.max(absDx, absDy);
        float stepX = (float) dx / steps;
        float stepY = (float) dy / steps;
        
        int jump = 4;
        for (int i = 0; i < steps; i += jump) {
            int end = Math.min(i + jump, steps);
            int sx = Math.round(x1 + stepX * i);
            int sy = Math.round(y1 + stepY * i);
            int ex = Math.round(x1 + stepX * end);
            int ey = Math.round(y1 + stepY * end);
            
            context.fill(Math.min(sx, ex) - 1, Math.min(sy, ey) - 1, Math.max(sx, ex) + 1, Math.max(sy, ey) + 1, color);
        }
    }

    private void drawGrid(DrawContext context) {
        int spacing = 50;
        if (zoom < 0.6f) spacing = 100;
        if (zoom < 0.3f) spacing = 200;

        float sPanX = panX / zoom;
        float sPanY = panY / zoom;
        int startX = (int)(-sPanX / spacing) * spacing - spacing;
        int startY = (int)(-sPanY / spacing) * spacing - spacing;
        int endX = startX + (int)(width / zoom) + spacing * 2;
        int endY = startY + (int)(height / zoom) + spacing * 2;
        
        int gridColor = 0x0AFFFFFF;

        // Optimization: Draw grid using large fill calls for lines where possible
        // Vertical lines
        for (int x = startX; x < endX; x += spacing) {
            context.fill(x, startY, x + 1, endY, gridColor);
        }
        // Horizontal lines
        for (int y = startY; y < endY; y += spacing) {
            context.fill(startX, y, endX, y + 1, gridColor);
        }
    }

    private void renderConnections(DrawContext context, int viewLeft, int viewTop, int viewRight, int viewBottom) {
        for (PipelineGraph.Connection conn : graph.getConnections()) {
            if (graph.getNodes().get(conn.from()) instanceof AbstractPipelineNode n1 && 
                graph.getNodes().get(conn.to()) instanceof AbstractPipelineNode n2) {
                
                int x1 = n1.getEditorX() + 120, y1 = n1.getEditorY() + 30;
                int x2 = n2.getEditorX(), y2 = n2.getEditorY() + 30;

                // Connection Culling
                if (Math.max(x1, x2) < viewLeft || Math.min(x1, x2) > viewRight ||
                    Math.max(y1, y2) < viewTop || Math.min(y1, y2) > viewBottom) continue;

                drawBezierWire(context, x1, y1, x2, y2, GuiColors.ACCENT);
            }
        }
    }

    private void renderNode(DrawContext context, AbstractPipelineNode node, int tMouseX, int tMouseY, int seqNum) {
        int x = node.getEditorX(), y = node.getEditorY(), w = 120, h = 60;
        boolean hovered = tMouseX >= x && tMouseX < x + w && tMouseY >= y && tMouseY < y + h;
        int border = (node == selectedNode) ? GuiColors.ACCENT : (hovered ? GuiColors.TEXT_MUTED : GuiColors.BORDER);

        GuiRenderer.drawPanel(context, x, y, w, h);
        GuiRenderer.drawOutline(context, x, y, w, h, border);

        if (seqNum > 0) {
            context.drawText(textRenderer, "#" + seqNum, x + 3, y - 8, GuiColors.ACCENT, false);
        }

        BotNode meta = node.getClass().getAnnotation(BotNode.class);
        context.drawText(textRenderer, meta != null ? meta.displayName() : "Node", x + 5, y + 5, GuiColors.TEXT, false);

        String roleText = "[" + node.getRole().getLabel() + "]";
        context.drawText(textRenderer, roleText, x + w - textRenderer.getWidth(roleText) - 5, y + 5, GuiColors.ACCENT, false);
        context.drawText(textRenderer, UiText.humanizeIdentifier(node.getStatus().name()), x + 5, y + 20, GuiColors.TEXT_MUTED, false);

        // Side Pins
        context.fill(x - 3, y + 27, x + 3, y + 33, GuiColors.BORDER); // IN
        context.fill(x + w - 3, y + 27, x + w + 3, y + 33, GuiColors.ACCENT); // OUT

        context.drawText(textRenderer, "Ed", x + w - 30, y + h - 12, (tMouseX >= x + w - 32 && tMouseX < x + w - 18 && tMouseY >= y + h - 15) ? GuiColors.TEXT : GuiColors.TEXT_MUTED, false);
        context.drawText(textRenderer, "X", x + w - 12, y + h - 12, (tMouseX >= x + w - 15 && tMouseX < x + w && tMouseY >= y + h - 15) ? 0xFFFF4444 : GuiColors.TEXT_MUTED, false);
    }

    private void renderSettingsModal(DrawContext context, int mouseX, int mouseY) {
        List<NodeSetting> settings = settingsNode.getSettings();
        int mw = 260, mh = 180;
        int mx = (width - mw) / 2, my = (height - mh) / 2;
        GuiRenderer.drawPanel(context, mx, my, mw, mh);
        GuiRenderer.drawOutline(context, mx, my, mw, mh, GuiColors.ACCENT);
        context.drawText(textRenderer, "Node Settings: " + NodeRegistry.getDisplayNameFor(settingsNode), mx + 10, my + 10, GuiColors.ACCENT, false);
        context.drawText(textRenderer, "X", mx + mw - 20, my + 10, mouseX >= mx + mw - 25 && mouseX < mx + mw && mouseY >= my && mouseY < my + 20 ? 0xFFFF4444 : GuiColors.TEXT_MUTED, false);

        int listY = my + 30;
        float maxScroll = Math.max(0, settings.size() * 22 + 10 - listH);
        scrollOffset = MathHelper.clamp(scrollOffset, 0, maxScroll);
        
        context.enableScissor(mx + 5, listY, mx + mw - 5, listY + listH);
        int sy = (int) (listY + 5 - scrollOffset);
        for (var s : settings) {
            boolean focused = s.key().equals(focusedKey);
            boolean h = mouseX >= mx + 10 && mouseX < mx + mw - 10 && mouseY >= sy && mouseY < sy + 20;
            boolean isAction = s.kind() == NodeSetting.Kind.ACTION
                || s.kind() == NodeSetting.Kind.BLOCK_PICKER
                || s.kind() == NodeSetting.Kind.ITEM_PICKER
                || s.kind() == NodeSetting.Kind.SELECT;
            
            String displayVal = s.defaultValue() != null ? s.defaultValue().toString() : "";
            if (s.kind() == NodeSetting.Kind.BLOCK_PICKER && !displayVal.isEmpty()) {
                try {
                    displayVal = net.minecraft.registry.Registries.BLOCK.get(net.minecraft.util.Identifier.of(displayVal)).getName().getString();
                } catch (Exception e) { displayVal = "Unavailable Block"; }
            } else if (s.kind() == NodeSetting.Kind.ITEM_PICKER && !displayVal.isEmpty()) {
                try {
                    displayVal = net.minecraft.registry.Registries.ITEM.get(net.minecraft.util.Identifier.of(displayVal)).getName().getString();
                } catch (Exception e) { displayVal = "Unavailable Item"; }
            } else if (s.kind() == NodeSetting.Kind.SELECT || s.kind() == NodeSetting.Kind.ENUM) {
                displayVal = UiText.humanizeIdentifier(s.displayValue(s.defaultValue()));
            } else if (s.kind() == NodeSetting.Kind.BOOLEAN) {
                displayVal = UiText.toggle(Boolean.TRUE.equals(s.defaultValue()));
            } else if (s.kind() == NodeSetting.Kind.BLOCK_PICKER || s.kind() == NodeSetting.Kind.ITEM_PICKER) {
                displayVal = "Choose...";
            } else if (s.kind() == NodeSetting.Kind.ACTION) {
                displayVal = "Apply";
            } else {
                displayVal = focused ? focusBuffer : (s.defaultValue() != null ? s.defaultValue().toString() : "");
            }

            GuiRenderer.drawStyledSettingRow(context, textRenderer, mx + 10, sy, mw - 25, s.label(), displayVal, h, focused, isAction);
            sy += 22;
        }
        context.disableScissor();
        context.drawText(textRenderer, "Enter to save | Esc to close", mx + 10, my + mh - 12, GuiColors.TEXT_MUTED, false);
    }

    private void commitFocusBuffer() {
        if (focusedKey == null || settingsNode == null) return;
        var opt = settingsNode.getSettings().stream().filter(s -> s.key().equals(focusedKey)).findFirst();
        if (opt.isPresent()) {
            pushState();
            Object finalVal = focusBuffer;
            if (opt.get().kind() == NodeSetting.Kind.INTEGER) {
                try {
                    int val = Integer.parseInt(focusBuffer.isEmpty() ? "0" : focusBuffer);
                    finalVal = Math.min(99999, Math.max(0, val));
                } catch (Exception e) { finalVal = opt.get().defaultValue(); }
            } else if (opt.get().kind() == NodeSetting.Kind.DOUBLE) {
                try {
                    finalVal = Double.parseDouble(focusBuffer.isEmpty() ? "0.0" : focusBuffer.replace(",", "."));
                } catch (Exception e) { finalVal = opt.get().defaultValue(); }
            }
            settingsNode.setSetting(focusedKey, finalVal);
            ConfigManager.markDirty();
        }
        focusedKey = null; focusBuffer = "";
    }

    private void setFocus(String key) {
        if (key.equals(focusedKey)) return;
        commitFocusBuffer();
        focusedKey = key;
        var opt = settingsNode.getSettings().stream().filter(s -> s.key().equals(key)).findFirst();
        if (opt.isPresent()) focusBuffer = opt.get().defaultValue() != null ? opt.get().defaultValue().toString() : "";
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (showingProfileModal) {
            return handleProfileModalClick(mouseX, mouseY, button);
        }

        if (confirmingClear) {
            int mw = 160, mx = (width - mw) / 2, my = (height - 60) / 2;
            if (mouseX >= mx + 10 && mouseX < mx + 75 && mouseY >= my + 30 && mouseY < my + 50) {
                pushState(); graph.clearAll(); refreshSequenceMap();
                ConfigManager.markDirty();
            }
            confirmingClear = false; return true;
        }

        if (settingsNode != null) {
            int mw = 260, mh = 180, mx = (width - mw) / 2, my = (height - mh) / 2;
            // Close button (X)
            if (mouseX >= mx + mw - 25 && mouseX < mx + mw && mouseY >= my && mouseY < my + 25) { 
                commitFocusBuffer(); 
                settingsNode = null; 
                return true; 
            }
            int listY = my + 30;
            if (mouseX >= mx && mouseX < mx + mw && mouseY >= listY && mouseY < listY + listH) {
                int idx = (int)((mouseY - (listY + 5) + scrollOffset) / 22);
                if (idx >= 0 && idx < settingsNode.getSettings().size()) {
                    var s = settingsNode.getSettings().get(idx);
                    if (s.kind() == NodeSetting.Kind.INTEGER || s.kind() == NodeSetting.Kind.STRING || s.kind() == NodeSetting.Kind.DOUBLE) setFocus(s.key());
                    else if (s.kind() == NodeSetting.Kind.ACTION) { commitFocusBuffer(); settingsNode.setSetting(s.key(), "EXECUTE"); }
                    else if (s.kind() == NodeSetting.Kind.BLOCK_PICKER) {
                        commitFocusBuffer();
                        client.setScreen(new BlockPickerScreen(this, (newVal) -> {
                            pushState();
                            settingsNode.setSetting(s.key(), newVal);
                            ConfigManager.markDirty();
                        }));
                    }
                    else if (s.kind() == NodeSetting.Kind.ITEM_PICKER) {
                        commitFocusBuffer();
                        client.setScreen(new ItemPickerScreen(this, (newVal) -> {
                            pushState();
                            settingsNode.setSetting(s.key(), newVal);
                            ConfigManager.markDirty();
                        }));
                    }
                    else if (s.kind() == NodeSetting.Kind.SELECT) {
                        commitFocusBuffer();
                        handleSettingClick(s);
                    }
                    else { commitFocusBuffer(); handleSettingClick(s); }
                    ConfigManager.markDirty(); return true;
                }
            }
            // Click outside
            if (mouseX < mx || mouseX > mx + mw || mouseY < my || mouseY > my + mh) { commitFocusBuffer(); settingsNode = null; }
            return true; 
        }

        // Toolbar
        GuiRenderer.Rect clearRect = getClearRect();
        GuiRenderer.Rect undoRect = getUndoRect();
        GuiRenderer.Rect redoRect = getRedoRect();
        GuiRenderer.Rect profilesRect = getProfilesRect();
        PipelineProfile activeProfile = PipelineProfileRegistry.getActive();
        ActiveProfileToolbarLayout activeLayout = getActiveProfileToolbarLayout(activeProfile);
        if (mouseY >= TOOLBAR_Y && mouseY < TOOLBAR_Y + TOOLBAR_BUTTON_H) {
            if (clearRect.contains(mouseX, mouseY)) { confirmingClear = true; return true; }
            if (historyMan.canUndo() && undoRect.contains(mouseX, mouseY)) { graph.loadFromSnapshot(historyMan.undo()); refreshSequenceMap(); return true; }
            if (historyMan.canRedo() && redoRect.contains(mouseX, mouseY)) { graph.loadFromSnapshot(historyMan.redo()); refreshSequenceMap(); return true; }
            if (profilesRect.contains(mouseX, mouseY)) { openProfileModal(); return true; }
            if (activeProfile != null && activeLayout != null && activeLayout.saveRect().contains(mouseX, mouseY)) {
                saveCurrentToProfile(activeProfile.getId());
                return true;
            }
        }

        if (showAddMenu) {
            var metas = NodeRegistry.getAllMeta();
            if (mouseX >= menuX && mouseX < menuX + 100) {
                int idx = (int)((mouseY - menuY - 5) / 15);
                if (idx >= 0 && idx < metas.size()) {
                    pushState();
                    var n = NodeRegistry.create(metas.get(idx).type());
                    if (n instanceof AbstractPipelineNode abs) {
                        abs.setEditorX((int)((menuX - panX) / zoom)); abs.setEditorY((int)((menuY - panY) / zoom));
                        graph.addNode(abs); refreshSequenceMap(); ConfigManager.markDirty();
                    }
                }
            }
            showAddMenu = false; return true;
        }

        float tMouseX = (float)((mouseX - panX) / zoom);
        float tMouseY = (float)((mouseY - panY) / zoom);
        boolean nodeClicked = false;
        for (PipelineNode node : graph.getNodes()) {
            if (node instanceof AbstractPipelineNode abs) {
                int x = abs.getEditorX(), y = abs.getEditorY(), w = 120, h = 60;
                if (tMouseX >= x && tMouseX < x + w && tMouseY >= y && tMouseY < y + h) {
                    nodeClicked = true;
                    if (hasShiftDown() && button == 0) {
                        if (!linking) { linkingSource = abs; linking = true; }
                        else { 
                            pushState();
                            graph.addConnection(graph.getNodes().indexOf(linkingSource), graph.getNodes().indexOf(abs));
                            refreshSequenceMap(); linking = false; linkingSource = null; ConfigManager.markDirty();
                        }
                        return true;
                    }
                    if (button == 0) {
                        if (tMouseY < y + 15 && tMouseX > x + 70) { pushState(); cycleRole(abs); refreshSequenceMap(); ConfigManager.markDirty(); return true; }
                        if (tMouseX > x + w - 32 && tMouseX < x + w - 18 && tMouseY > y + h - 15) { 
                            if (abs instanceof AutoCraftNode acn) {
                                client.setScreen(new AutoCraftSettingsScreen(this, acn));
                            } else if (abs instanceof AutoSmeltNode asn) {
                                client.setScreen(new AutoSmeltSettingsScreen(this, asn));
                            } else {
                                settingsNode = abs; scrollOffset = 0; focusedKey = null; 
                            }
                            return true; 
                        }
                        if (tMouseX > x + w - 15 && tMouseY > y + h - 15) { pushState(); graph.removeNode(abs); refreshSequenceMap(); if (selectedNode == abs) selectedNode = null; ConfigManager.markDirty(); return true; }
                        selectedNode = abs; draggingNode = true; return true;
                    }
                }
            }
        }

        if (linking && button == 0 && !nodeClicked) { linking = false; linkingSource = null; return true; }

        if (button == 1) { menuX = (int)mouseX; menuY = (int)mouseY; showAddMenu = true; return true; }
        if (button == 2) { draggingCanvas = true; lastMouseX = mouseX; lastMouseY = mouseY; return true; }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean handleProfileModalClick(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return true;
        }

        ProfileModalLayout layout = getProfileModalLayout();
        boolean clickedRenameField = false;

        if (layout.closeRect().contains(mouseX, mouseY)) {
            closeProfileModal();
            return true;
        }

        if (layout.newNameRect().contains(mouseX, mouseY)) {
            commitProfileRename();
            newProfileNameFocused = true;
            return true;
        }

        if (layout.createRect().contains(mouseX, mouseY)) {
            commitProfileRename();
            createNewProfileFromCurrent();
            return true;
        }

        newProfileNameFocused = false;

        List<PipelineProfile> profiles = PipelineProfileRegistry.getAll();
        int rowY = layout.listRect().y() + PROFILE_LIST_PADDING - (int) profileScrollOffset;
        for (PipelineProfile profile : profiles) {
            ProfileRowLayout rowLayout = getProfileRowLayout(layout, rowY);
            if (rowLayout.loadRect().contains(mouseX, mouseY)) {
                loadProfile(profile.getId());
                return true;
            }
            if (rowLayout.renameRect().contains(mouseX, mouseY)) {
                if (profile.getId().equals(renamingProfileId)) {
                    commitProfileRename();
                } else {
                    startProfileRename(profile);
                }
                return true;
            }
            if (rowLayout.deleteRect().contains(mouseX, mouseY)) {
                if (profile.getId().equals(renamingProfileId)) {
                    renamingProfileId = null;
                    renamingProfileValue = "";
                }
                PipelineProfileRegistry.remove(profile.getId());
                profileScrollOffset = 0;
                return true;
            }
            if (profile.getId().equals(renamingProfileId) && rowLayout.nameRect().contains(mouseX, mouseY)) {
                clickedRenameField = true;
                return true;
            }
            rowY += PROFILE_ROW_H + PROFILE_ROW_GAP;
        }

        if (renamingProfileId != null && !clickedRenameField) {
            commitProfileRename();
        }
        return true;
    }

    private void handleSettingClick(NodeSetting s) {
        if (s.kind() == NodeSetting.Kind.BOOLEAN) settingsNode.setSetting(s.key(), !(boolean)s.defaultValue());
        else if (s.kind() == NodeSetting.Kind.ENUM) {
            settingsNode.setSetting(s.key(), s.nextOptionValue(s.defaultValue()));
        } else if (s.kind() == NodeSetting.Kind.SELECT) {
            settingsNode.setSetting(s.key(), s.nextOptionValue(s.defaultValue()));
        }
    }

    private void cycleRole(AbstractPipelineNode node) {
        NodeRole current = node.getRole();
        NodeRole[] roles = { NodeRole.START, NodeRole.NORMAL, NodeRole.END };
        int currentIndex = Arrays.asList(roles).indexOf(current);
        if (currentIndex < 0) {
            currentIndex = 0;
        }
        NodeRole next = roles[(currentIndex + 1) % roles.length];
        while (next == NodeRole.START || next == NodeRole.END) {
            boolean exists = false;
            for (PipelineNode p : graph.getNodes()) {
                if (p != node && p.getRole() == next) { exists = true; break; }
            }
            if (!exists) break;
            currentIndex = (Arrays.asList(roles).indexOf(next) + 1) % roles.length;
            next = roles[currentIndex];
        }
        node.setRole(next);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (showingProfileModal) {
            ProfileModalLayout layout = getProfileModalLayout();
            List<PipelineProfile> profiles = PipelineProfileRegistry.getAll();
            int contentHeight = profiles.isEmpty()
                ? 0
                : PROFILE_LIST_PADDING * 2 + profiles.size() * PROFILE_ROW_H + Math.max(0, profiles.size() - 1) * PROFILE_ROW_GAP;
            int maxScroll = Math.max(0, contentHeight - layout.listRect().height() + 2);
            profileScrollOffset = MathHelper.clamp(profileScrollOffset - (float)verticalAmount * 18, 0, maxScroll);
            return true;
        }

        if (settingsNode != null) {
            scrollOffset = Math.max(0, scrollOffset - (float)verticalAmount * 22);
            return true;
        }
        zoom = (float) Math.min(2.0, Math.max(0.5, zoom + verticalAmount * 0.1));
        return true;
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (showingProfileModal) {
            if (Character.isISOControl(chr)) {
                return true;
            }
            if (renamingProfileId != null) {
                renamingProfileValue = appendProfileText(renamingProfileValue, Character.toString(chr), 180);
                return true;
            }
            if (newProfileNameFocused) {
                newProfileName = appendProfileText(newProfileName, Character.toString(chr), 270);
                return true;
            }
            return true;
        }

        if (focusedKey != null) {
            NodeSetting s = settingsNode.getSettings().stream().filter(n -> n.key().equals(focusedKey)).findFirst().orElse(null);
            if (s != null) {
                if (s.kind() == NodeSetting.Kind.INTEGER && !Character.isDigit(chr)) return true;
                focusBuffer += chr;
                return true;
            }
        }
        return super.charTyped(chr, modifiers);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (showingProfileModal) {
            if (hasControlDown() && keyCode == GLFW.GLFW_KEY_V) {
                pasteIntoFocusedProfileField();
                return true;
            }
            if (renamingProfileId != null) {
                if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                    if (!renamingProfileValue.isEmpty()) {
                        renamingProfileValue = renamingProfileValue.substring(0, renamingProfileValue.length() - 1);
                    }
                    return true;
                }
                if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                    commitProfileRename();
                    return true;
                }
                if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                    renamingProfileId = null;
                    renamingProfileValue = "";
                    return true;
                }
                return true;
            }
            if (newProfileNameFocused) {
                if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                    if (!newProfileName.isEmpty()) {
                        newProfileName = newProfileName.substring(0, newProfileName.length() - 1);
                    }
                    return true;
                }
                if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                    createNewProfileFromCurrent();
                    return true;
                }
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                closeProfileModal();
                return true;
            }
            return true;
        }

        if (focusedKey != null) {
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE) { if (!focusBuffer.isEmpty()) focusBuffer = focusBuffer.substring(0, focusBuffer.length() - 1); return true; }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) { commitFocusBuffer(); return true; }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) { focusedKey = null; focusBuffer = ""; return true; }
            return true;
        }
        if (hasControlDown()) {
            if (keyCode == GLFW.GLFW_KEY_Z) { if (historyMan.canUndo()) { graph.loadFromSnapshot(historyMan.undo()); refreshSequenceMap(); } return true; }
            if (keyCode == GLFW.GLFW_KEY_Y) { if (historyMan.canRedo()) { graph.loadFromSnapshot(historyMan.redo()); refreshSequenceMap(); } return true; }
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (linking) { linking = false; linkingSource = null; return true; }
            if (settingsNode != null) { commitFocusBuffer(); settingsNode = null; return true; }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (showingProfileModal) {
            return true;
        }
        draggingCanvas = false;
        draggingNode = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (showingProfileModal) {
            return true;
        }
        if (draggingCanvas) { panX += (float) (mouseX - lastMouseX); panY += (float) (mouseY - lastMouseY); lastMouseX = mouseX; lastMouseY = mouseY; return true; }
        if (draggingNode && selectedNode != null) {
            selectedNode.setEditorX(selectedNode.getEditorX() + (int) (deltaX / zoom));
            selectedNode.setEditorY(selectedNode.getEditorY() + (int) (deltaY / zoom));
            ConfigManager.markDirty(); return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }
}
