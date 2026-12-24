package com.igrium.worldexport.compat.flashback.gui;

import com.igrium.worldexport.compat.flashback.FlashbackExportSettings;
import com.igrium.worldexport.math.ChunkSectionBox;
import com.igrium.worldexport.util.WorldOverviewMap;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiMouseButton;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.List;

/**
 * Interactive Flashback ImGui bounds editor featuring a live top-down chunk map,
 * Flashback camera-path overlay, drag-to-resize World/Update/Entity boxes, and Y-depth sliders.
 */
public class ImGuiBoundsEditor {
    public enum EditMode {
        WORLD("worldexport.gui.export.world_bounds", 0xDDFF33FF, 0x33FF33FF),
        UPDATE("worldexport.gui.export.update_bounds", 0xDD33FFFF, 0x2A33FFFF),
        ENTITY("worldexport.gui.export.entity_bounds", 0xDDFFFF33, 0x2AFFFF33);

        final String langKey;
        final int strokeAbgr;
        final int fillAbgr;

        EditMode(String langKey, int strokeAbgr, int fillAbgr) {
            this.langKey = langKey;
            this.strokeAbgr = strokeAbgr;
            this.fillAbgr = fillAbgr;
        }
    }

    private boolean openRequested = false;
    private boolean isOpen = false;
    private EditMode editMode = EditMode.WORLD;

    private @Nullable WorldOverviewMap overviewMap;
    private boolean dirtyTexture = true;

    // Interactive map viewport (in chunk coordinates)
    private float viewCenterChunkX = 0f;
    private float viewCenterChunkZ = 0f;
    private float pixelsPerChunk = 14f;

    // Active drag state
    private boolean draggingBox = false;
    private int dragAnchorChunkX = 0;
    private int dragAnchorChunkZ = 0;

    private int minSecY = -4;
    private int maxSecY = 19;

    public void open(FlashbackExportSettings settings) {
        this.openRequested = true;
        this.isOpen = true;
        this.dirtyTexture = true;

        ClientLevel level = Minecraft.getInstance().level;
        if (level != null) {
            this.minSecY = level.getMinSectionY();
            this.maxSecY = level.getMaxSectionY();
        }

        SectionPos center = settings.getExportCenter();
        this.viewCenterChunkX = center.getX() + 0.5f;
        this.viewCenterChunkZ = center.getZ() + 0.5f;

        rebuildOverviewMap(center.chunk(), level);
    }

    public void close() {
        this.isOpen = false;
        this.draggingBox = false;
        if (this.overviewMap != null) {
            this.overviewMap.close();
            this.overviewMap = null;
        }
    }

    private void rebuildOverviewMap(ChunkPos centerChunk, @Nullable ClientLevel level) {
        if (this.overviewMap != null) {
            this.overviewMap.close();
            this.overviewMap = null;
        }
        if (level == null) return;

        int renderRadius = Math.clamp(Minecraft.getInstance().options.getEffectiveRenderDistance(), 8, 24);
        int diameter = renderRadius * 2 + 1;
        ChunkPos origin = new ChunkPos(centerChunk.x() - renderRadius, centerChunk.z() - renderRadius);
        this.overviewMap = new WorldOverviewMap(diameter, diameter, origin);
        this.dirtyTexture = true;
    }

    public void render(FlashbackExportSettings settings) {
        if (!isOpen) return;

        if (openRequested) {
            ImGui.openPopup("###WorldExportBoundsEditor");
            openRequested = false;
        }

        if (!ImGuiHelper.beginPopupModalCloseable(
                I18n.get("worldexport.flashback.bounds_title") + "###WorldExportBoundsEditor",
                ImGuiWindowFlags.AlwaysAutoResize)) {
            close();
            return;
        }

        ClientLevel level = Minecraft.getInstance().level;
        EditorState editorState = EditorStateManager.getCurrent();

        // Mode tabs
        for (EditMode mode : EditMode.values()) {
            boolean selected = (this.editMode == mode);
            if (selected) ImGui.beginDisabled();
            if (ImGui.button(I18n.get(mode.langKey) + "###Mode_" + mode.name())) {
                this.editMode = mode;
                this.dirtyTexture = true;
            }
            if (selected) ImGui.endDisabled();
            ImGui.sameLine();
        }

        if (ImGui.button(I18n.get("worldexport.flashback.auto_fit_camera") + "###AutoFitMap")) {
            settings.autoFitToCameraPath(editorState, level);
            this.viewCenterChunkX = settings.getExportCenter().getX() + 0.5f;
            this.viewCenterChunkZ = settings.getExportCenter().getZ() + 0.5f;
            rebuildOverviewMap(settings.getExportCenter().chunk(), level);
        }

        ImGui.textDisabled("Left-drag: select chunk box   |   Right/Middle-drag: pan   |   Scroll: zoom");

        ChunkSectionBox activeBox = getBox(settings, editMode);
        if (dirtyTexture && overviewMap != null && level != null) {
            overviewMap.updateTexture(level, activeBox.minY() * 16, activeBox.maxYInclusive() * 16 + 15);
            dirtyTexture = false;
        }

        // Interactive canvas
        float canvasW = 560f * ReplayUI.getUiScale();
        float canvasH = 380f * ReplayUI.getUiScale();
        float originScreenX = ImGui.getCursorScreenPosX();
        float originScreenY = ImGui.getCursorScreenPosY();

        ImGui.invisibleButton("##BoundsCanvas", canvasW, canvasH);
        boolean hovered = ImGui.isItemHovered();

        // Pan & Zoom
        if (hovered) {
            float wheel = ImGui.getIO().getMouseWheel();
            if (wheel != 0f) {
                pixelsPerChunk = Math.clamp(pixelsPerChunk * (wheel > 0 ? 1.15f : 0.87f), 4f, 48f);
            }
            if (ImGui.isMouseDragging(ImGuiMouseButton.Right) || ImGui.isMouseDragging(ImGuiMouseButton.Middle)) {
                viewCenterChunkX -= ImGui.getIO().getMouseDeltaX() / pixelsPerChunk;
                viewCenterChunkZ -= ImGui.getIO().getMouseDeltaY() / pixelsPerChunk;
            }
        }

        float mouseX = ImGui.getIO().getMousePosX();
        float mouseY = ImGui.getIO().getMousePosY();
        int hoveredChunkX = (int) Math.floor(screenToChunkX(mouseX, originScreenX, canvasW));
        int hoveredChunkZ = (int) Math.floor(screenToChunkZ(mouseY, originScreenY, canvasH));

        if (hovered && ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
            draggingBox = true;
            dragAnchorChunkX = hoveredChunkX;
            dragAnchorChunkZ = hoveredChunkZ;
            setBox(settings, editMode, ChunkSectionBox.from(
                    dragAnchorChunkX, activeBox.minY(), dragAnchorChunkZ,
                    hoveredChunkX, activeBox.maxYInclusive(), hoveredChunkZ));
        } else if (draggingBox) {
            if (ImGui.isMouseDown(ImGuiMouseButton.Left)) {
                setBox(settings, editMode, ChunkSectionBox.from(
                        dragAnchorChunkX, activeBox.minY(), dragAnchorChunkZ,
                        hoveredChunkX, activeBox.maxYInclusive(), hoveredChunkZ));
            } else {
                draggingBox = false;
            }
        }

        // Draw clipped map, grid, bounds boxes, origin crosshair, and Flashback camera path
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.pushClipRect(originScreenX, originScreenY, originScreenX + canvasW, originScreenY + canvasH, true);
        dl.addRectFilled(originScreenX, originScreenY, originScreenX + canvasW, originScreenY + canvasH, 0xFF1A1D24);

        if (overviewMap != null) {
            long texId = ReplayUI.imguiRenderer.getTextureId(overviewMap.getTexture().getTextureView());
            ReplayUI.imguiRenderer.setSampleNearest(texId);
            float mapX0 = chunkToScreenX(overviewMap.getOrigin().x(), originScreenX, canvasW);
            float mapY0 = chunkToScreenZ(overviewMap.getOrigin().z(), originScreenY, canvasH);
            float mapX1 = chunkToScreenX(overviewMap.getOrigin().x() + overviewMap.getWidth(), originScreenX, canvasW);
            float mapY1 = chunkToScreenZ(overviewMap.getOrigin().z() + overviewMap.getHeight(), originScreenY, canvasH);
            dl.addImage(texId, mapX0, mapY0, mapX1, mapY1);
        }

        // Subtle chunk grid
        int minVisX = (int) Math.floor(screenToChunkX(originScreenX, originScreenX, canvasW));
        int maxVisX = (int) Math.ceil(screenToChunkX(originScreenX + canvasW, originScreenX, canvasW));
        int minVisZ = (int) Math.floor(screenToChunkZ(originScreenY, originScreenY, canvasH));
        int maxVisZ = (int) Math.ceil(screenToChunkZ(originScreenY + canvasH, originScreenY, canvasH));
        if (pixelsPerChunk >= 7f) {
            for (int cx = minVisX; cx <= maxVisX; cx++) {
                float sx = chunkToScreenX(cx, originScreenX, canvasW);
                dl.addLine(sx, originScreenY, sx, originScreenY + canvasH, 0x22FFFFFF, 1f);
            }
            for (int cz = minVisZ; cz <= maxVisZ; cz++) {
                float sy = chunkToScreenZ(cz, originScreenY, canvasH);
                dl.addLine(originScreenX, sy, originScreenX + canvasW, sy, 0x22FFFFFF, 1f);
            }
        }

        // Draw World, Update, Entity bounds overlays
        for (EditMode mode : EditMode.values()) {
            ChunkSectionBox b = getBox(settings, mode);
            if (b.count() <= 0) continue;
            float x0 = chunkToScreenX(b.minX(), originScreenX, canvasW);
            float y0 = chunkToScreenZ(b.minZ(), originScreenY, canvasH);
            float x1 = chunkToScreenX(b.maxX(), originScreenX, canvasW);
            float y1 = chunkToScreenZ(b.maxZ(), originScreenY, canvasH);
            float thickness = (mode == editMode) ? 2.5f : 1.5f;
            dl.addRectFilled(x0, y0, x1, y1, mode.fillAbgr);
            dl.addRect(x0, y0, x1, y1, mode.strokeAbgr, 0f, 0, thickness);
        }

        // Draw Flashback camera path polyline in bright orange-white
        List<Vector3d> camPoints = FlashbackExportSettings.collectCameraControlPoints(editorState);
        for (int i = 0; i < camPoints.size(); i++) {
            Vector3d p = camPoints.get(i);
            float sx = chunkToScreenX((float) (p.x / 16.0), originScreenX, canvasW);
            float sy = chunkToScreenZ((float) (p.z / 16.0), originScreenY, canvasH);
            if (i > 0) {
                Vector3d prev = camPoints.get(i - 1);
                float px = chunkToScreenX((float) (prev.x / 16.0), originScreenX, canvasW);
                float py = chunkToScreenZ((float) (prev.z / 16.0), originScreenY, canvasH);
                dl.addLine(px, py, sx, sy, 0xFF3399FF, 2.0f);
            }
            dl.addCircleFilled(sx, sy, 4.0f, 0xFF00CCFF);
        }

        // Draw Export Origin crosshair
        float ox = chunkToScreenX(settings.getExportCenter().getX() + 0.5f, originScreenX, canvasW);
        float oy = chunkToScreenZ(settings.getExportCenter().getZ() + 0.5f, originScreenY, canvasH);
        dl.addLine(ox - 7, oy, ox + 7, oy, 0xFF33FF66, 2f);
        dl.addLine(ox, oy - 7, ox, oy + 7, 0xFF33FF66, 2f);

        dl.popClipRect();
        dl.addRect(originScreenX, originScreenY, originScreenX + canvasW, originScreenY + canvasH, 0xFF555E70);

        // Y-depth sliders for the active mode
        activeBox = getBox(settings, editMode);
        int[] lowerArr = new int[]{activeBox.minY()};
        int[] upperArr = new int[]{activeBox.maxYInclusive()};

        ImGui.setNextItemWidth(canvasW * 0.48f);
        if (ImGui.sliderInt("Lower Y (blocks: " + (lowerArr[0] * 16) + ")###LowerY", lowerArr, minSecY, maxSecY)) {
            int low = Math.clamp(lowerArr[0], minSecY, maxSecY);
            int high = Math.max(low, upperArr[0]);
            setBox(settings, editMode, ChunkSectionBox.from(
                    activeBox.minX(), low, activeBox.minZ(),
                    activeBox.maxXInclusive(), high, activeBox.maxZInclusive()));
            dirtyTexture = true;
        }
        ImGui.sameLine();
        ImGui.setNextItemWidth(canvasW * 0.48f);
        if (ImGui.sliderInt("Upper Y (blocks: " + (upperArr[0] * 16 + 15) + ")###UpperY", upperArr, minSecY, maxSecY)) {
            int high = Math.clamp(upperArr[0], minSecY, maxSecY);
            int low = Math.min(lowerArr[0], high);
            setBox(settings, editMode, ChunkSectionBox.from(
                    activeBox.minX(), low, activeBox.minZ(),
                    activeBox.maxXInclusive(), high, activeBox.maxZInclusive()));
            dirtyTexture = true;
        }

        ChunkSectionBox wb = settings.getWorldBounds();
        ImGui.text(String.format("Hovered chunk: (%d, %d)   |   World sections: %d (%dx%dx%d)",
                hoveredChunkX, hoveredChunkZ, wb.count(), wb.sizeX(), wb.sizeY(), wb.sizeZ()));

        ImGui.separator();
        if (ImGui.button(I18n.get("worldexport.gui.export.apply") + "###ApplyBounds")) {
            ImGui.closeCurrentPopup();
            close();
        }

        ImGuiHelper.endPopupModalCloseable();
    }

    private float chunkToScreenX(float chunkX, float originX, float canvasW) {
        return originX + canvasW * 0.5f + (chunkX - viewCenterChunkX) * pixelsPerChunk;
    }

    private float chunkToScreenZ(float chunkZ, float originY, float canvasH) {
        return originY + canvasH * 0.5f + (chunkZ - viewCenterChunkZ) * pixelsPerChunk;
    }

    private float screenToChunkX(float screenX, float originX, float canvasW) {
        return viewCenterChunkX + (screenX - (originX + canvasW * 0.5f)) / pixelsPerChunk;
    }

    private float screenToChunkZ(float screenY, float originY, float canvasH) {
        return viewCenterChunkZ + (screenY - (originY + canvasH * 0.5f)) / pixelsPerChunk;
    }

    private static ChunkSectionBox getBox(FlashbackExportSettings settings, EditMode mode) {
        return switch (mode) {
            case WORLD -> settings.getWorldBounds();
            case UPDATE -> settings.getUpdateBounds();
            case ENTITY -> settings.getEntityBounds();
        };
    }

    private static void setBox(FlashbackExportSettings settings, EditMode mode, ChunkSectionBox box) {
        switch (mode) {
            case WORLD -> settings.setWorldBounds(box);
            case UPDATE -> settings.setUpdateBounds(box);
            case ENTITY -> settings.setEntityBounds(box);
        }
    }
}
