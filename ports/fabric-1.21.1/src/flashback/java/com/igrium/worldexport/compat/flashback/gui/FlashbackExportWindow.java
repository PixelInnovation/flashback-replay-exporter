package com.igrium.worldexport.compat.flashback.gui;

import com.igrium.worldexport.replay.CompatChecker;
import com.igrium.worldexport.compat.flashback.FlashbackExportManager;
import com.igrium.worldexport.compat.flashback.FlashbackExportSettings;
import com.igrium.worldexport.compat.flashback.FlashbackReplayExporter;
import com.igrium.worldexport.replay.ReplayCompiler;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.configuration.FlashbackConfigV1;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.exporting.AsyncFileDialogs;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiTreeNodeFlags;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import imgui.moulberry90.type.ImString;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.SectionPos;
import org.jetbrains.annotations.Nullable;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * Native Flashback ImGui modal dialog for configuring and launching a Blender (.replay) export.
 */
public final class FlashbackExportWindow {
    private static boolean openRequested = false;
    private static @Nullable FlashbackExportSettings settings = null;
    private static @Nullable UUID currentReplayUuid = null;
    private static final ImGuiBoundsEditor boundsEditor = new ImGuiBoundsEditor();

    private static final ImString outputPathBuf = ImGuiHelper.createResizableImString("");
    private static volatile @Nullable String pendingChosenPath = null;
    private static final int[] startEndTicks = new int[]{0, 200};
    private static final float[] fpsBuf = new float[]{24.0f};
    private static final int[] resolutionBuf = new int[]{1920, 1080};
    private static final int[] tickStrideBuf = new int[]{1};
    private static final int[] centerBuf = new int[]{0, 0, 0};

    private static List<ModMetadata> incompatibleMods = List.of();

    private FlashbackExportWindow() {
    }

    public static void open() {
        if (FlashbackExportManager.isExportActive()) {
            return;
        }
        ReplayServer replayServer = Flashback.getReplayServer();
        EditorState editorState = EditorStateManager.getCurrent();
        if (replayServer == null || editorState == null) {
            return;
        }

        incompatibleMods = CompatChecker.checkModCompat();

        FlashbackMeta meta = replayServer.getMetadata();
        UUID uuid = meta != null ? meta.replayIdentifier : null;
        currentReplayUuid = uuid;

        FlashbackExportSettings loaded = uuid != null ? FlashbackExportSettings.load(uuid) : null;
        if (loaded == null) {
            loaded = new FlashbackExportSettings();
            String safeName = (meta != null && meta.name != null && !meta.name.isBlank())
                    ? ReplayCompiler.sanitizeFilename(meta.name)
                    : "flashback_shot";
            loaded.setOutputFile(FabricLoader.getInstance().getGameDir()
                    .resolve("replay_exports")
                    .resolve(safeName + ".replay"));

            FlashbackConfigV1 cfg = Flashback.getConfig();
            if (cfg != null && cfg.internalExport != null) {
                if (cfg.internalExport.resolution != null && cfg.internalExport.resolution.length == 2) {
                    loaded.setResolutionWidth(cfg.internalExport.resolution[0]);
                    loaded.setResolutionHeight(cfg.internalExport.resolution[1]);
                }
            }
            // Default to cinematic 24 FPS for Blender (editable below or on Blender import)
            loaded.setFps(24.0f);

            syncTicksFromScene(loaded, editorState, replayServer);
            loaded.autoFitToCameraPath(editorState, Minecraft.getInstance().level);
        }

        settings = loaded;
        syncBuffersFromSettings();
        openRequested = true;
    }

    private static void syncTicksFromScene(FlashbackExportSettings target, EditorState editorState, ReplayServer replayServer) {
        int totalTicks = Math.max(1, replayServer.getTotalReplayTicks());
        var range = editorState.getExportStartAndEnd();
        if (range.start() < 0 || range.end() <= range.start()) {
            range = editorState.getFirstAndLastTicksInTracks();
        }
        int start = range.start() >= 0 ? Math.clamp(range.start(), 0, totalTicks - 1) : 0;
        int end = range.end() > start ? Math.clamp(range.end(), start + 1, totalTicks) : totalTicks;
        target.setStartTick(start);
        target.setEndTick(end);
    }

    private static void syncBuffersFromSettings() {
        if (settings == null) return;
        outputPathBuf.set(settings.getOutputFile().toString());
        startEndTicks[0] = settings.getStartTick();
        startEndTicks[1] = settings.getEndTick();
        fpsBuf[0] = settings.getFps();
        resolutionBuf[0] = settings.getResolutionWidth();
        resolutionBuf[1] = settings.getResolutionHeight();
        tickStrideBuf[0] = settings.getTickStride();
        SectionPos c = settings.getExportCenter();
        centerBuf[0] = c.getX();
        centerBuf[1] = c.getY();
        centerBuf[2] = c.getZ();
    }

    public static void render() {
        if (settings == null) {
            return;
        }

        String chosenOnDialogThread = pendingChosenPath;
        if (chosenOnDialogThread != null) {
            pendingChosenPath = null;
            try {
                String normalized = chosenOnDialogThread.endsWith(".replay") || !settings.isExportZip()
                        ? chosenOnDialogThread
                        : chosenOnDialogThread + ".replay";
                settings.setOutputFile(Path.of(normalized));
                outputPathBuf.set(normalized);
            } catch (InvalidPathException ignored) {
            }
        }

        if (openRequested) {
            ImGui.openPopup("###FlashbackBlenderExport");
            openRequested = false;
        }

        if (ImGuiHelper.beginPopupModalCloseable(
                I18n.get("worldexport.flashback.window_title") + "###FlashbackBlenderExport",
                ImGuiWindowFlags.AlwaysAutoResize)) {

            ReplayServer replayServer = Flashback.getReplayServer();
            EditorState editorState = EditorStateManager.getCurrent();
            int maxTicks = replayServer != null ? Math.max(1, replayServer.getTotalReplayTicks()) : 1;

            // --- Output file ---
            ImGuiHelper.separatorWithText(I18n.get("worldexport.gui.export.outFile"));
            ImGui.setNextItemWidth(380f);
            if (ImGui.inputText("##OutputFile", outputPathBuf)) {
                try {
                    String raw = ImGuiHelper.getString(outputPathBuf).trim();
                    if (!raw.isEmpty()) {
                        settings.setOutputFile(Path.of(raw));
                    }
                } catch (InvalidPathException ignored) {
                }
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("worldexport.gui.export.browse") + "###BrowseOut")) {
                Path current = settings.getOutputFile();
                Path fallbackDir = FabricLoader.getInstance().getGameDir().resolve("replay_exports");
                Path parent = current.getParent() != null ? current.getParent() : fallbackDir;
                try {
                    java.nio.file.Files.createDirectories(parent);
                } catch (Exception ignored) {
                    parent = fallbackDir;
                    try {
                        java.nio.file.Files.createDirectories(parent);
                    } catch (Exception ignored2) {
                    }
                }
                String defaultName = current.getFileName() != null ? current.getFileName().toString() : "shot.replay";
                try {
                    AsyncFileDialogs.saveFileDialog(parent.toAbsolutePath().toString(), defaultName, "Minecraft Replay (*.replay)", "replay")
                            .thenAccept(chosen -> {
                                if (chosen != null && !chosen.isBlank()) {
                                    pendingChosenPath = chosen;
                                }
                            })
                            .exceptionally(ex -> null);
                } catch (Throwable ignored) {
                }
            }

            // --- Shot timing & camera settings ---
            ImGuiHelper.separatorWithText("Timeline & Camera");
            if (ImGuiHelper.inputInt("Start / End Tick", startEndTicks)) {
                startEndTicks[0] = Math.clamp(startEndTicks[0], 0, Math.max(0, maxTicks - 1));
                startEndTicks[1] = Math.clamp(startEndTicks[1], startEndTicks[0] + 1, maxTicks);
                settings.setStartTick(startEndTicks[0]);
                settings.setEndTick(startEndTicks[1]);
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("worldexport.flashback.use_scene_ticks") + "###UseSceneTicks")
                    && editorState != null && replayServer != null) {
                syncTicksFromScene(settings, editorState, replayServer);
                syncBuffersFromSettings();
            }

            ImGui.setNextItemWidth(120f);
            if (ImGuiHelper.inputFloat("Output FPS", fpsBuf)) {
                fpsBuf[0] = Math.clamp(fpsBuf[0], 1f, 240f);
                settings.setFps(fpsBuf[0]);
            }
            ImGui.sameLine();
            if (ImGui.button("24###Fps24")) {
                fpsBuf[0] = 24.0f;
                settings.setFps(24.0f);
            }
            ImGui.sameLine();
            if (ImGui.button("30###Fps30")) {
                fpsBuf[0] = 30.0f;
                settings.setFps(30.0f);
            }
            ImGui.sameLine();
            if (ImGui.button("60###Fps60")) {
                fpsBuf[0] = 60.0f;
                settings.setFps(60.0f);
            }
            ImGuiHelper.tooltip("Default 24 FPS (film speed). Can also be overridden when importing into Blender.");
            if (ImGuiHelper.inputInt("Resolution (W x H)", resolutionBuf)) {
                resolutionBuf[0] = Math.max(16, resolutionBuf[0]);
                resolutionBuf[1] = Math.max(16, resolutionBuf[1]);
                settings.setResolutionWidth(resolutionBuf[0]);
                settings.setResolutionHeight(resolutionBuf[1]);
            }
            if (ImGuiHelper.inputInt("Entity/Block Tick Stride", tickStrideBuf)) {
                tickStrideBuf[0] = Math.clamp(tickStrideBuf[0], 1, 200);
                settings.setTickStride(tickStrideBuf[0]);
            }
            ImGuiHelper.tooltip("1 = full 20 TPS capture. Increase for huge timelapses.");

            // --- Spatial bounds & origin ---
            ImGuiHelper.separatorWithText(I18n.get("worldexport.gui.export.bounds"));
            if (ImGui.button(I18n.get("worldexport.gui.export.edit_bounds") + "###OpenBoundsEditor")) {
                boundsEditor.open(settings);
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("worldexport.flashback.auto_fit_camera") + "###AutoFitBtn")) {
                settings.autoFitToCameraPath(editorState, Minecraft.getInstance().level);
                syncBuffersFromSettings();
            }

            if (ImGui.inputInt3(I18n.get("worldexport.gui.export.export_center") + "###CenterChunks", centerBuf)) {
                settings.setExportCenter(SectionPos.of(centerBuf[0], centerBuf[1], centerBuf[2]));
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("worldexport.gui.export.use_camera_pos") + "###UseCamOrigin")) {
                LocalPlayer player = Minecraft.getInstance().player;
                if (player != null) {
                    SectionPos pos = SectionPos.of(player.blockPosition());
                    settings.setExportCenter(pos);
                    syncBuffersFromSettings();
                }
            }

            var wb = settings.getWorldBounds();
            var ub = settings.getUpdateBounds();
            var eb = settings.getEntityBounds();
            ImGui.textDisabled(String.format("World: %d sections | Updates: %d sections | Entities: %d sections",
                    wb.count(), ub.count(), eb.count()));

            // --- Include checkboxes ---
            if (ImGui.treeNodeEx(I18n.get("worldexport.gui.export.include") + "###IncludeNode", ImGuiTreeNodeFlags.DefaultOpen)) {
                if (ImGui.checkbox(I18n.get("worldexport.gui.export.world"), settings.isExportWorld())) {
                    settings.setExportWorld(!settings.isExportWorld());
                }
                if (settings.isExportWorld()) {
                    ImGui.indent();
                    if (ImGui.checkbox(I18n.get("worldexport.gui.export.updates"), settings.isExportUpdates())) {
                        settings.setExportUpdates(!settings.isExportUpdates());
                    }
                    if (ImGui.checkbox(I18n.get("worldexport.gui.export.spritesheets"), settings.isExportSpritesheets())) {
                        settings.setExportSpritesheets(!settings.isExportSpritesheets());
                    }
                    if (ImGui.checkbox(I18n.get("worldexport.flashback.merge_base"), settings.isMergeBaseMeshes())) {
                        settings.setMergeBaseMeshes(!settings.isMergeBaseMeshes());
                    }
                    ImGui.unindent();
                }

                if (ImGui.checkbox(I18n.get("worldexport.gui.export.entities"), settings.isExportEntities())) {
                    settings.setExportEntities(!settings.isExportEntities());
                }
                if (ImGui.checkbox(I18n.get("worldexport.flashback.particles"), settings.isExportParticles())) {
                    settings.setExportParticles(!settings.isExportParticles());
                }
                if (ImGui.checkbox(I18n.get("worldexport.flashback.camera"), settings.isExportCamera())) {
                    settings.setExportCamera(!settings.isExportCamera());
                }
                if (ImGui.checkbox(I18n.get("worldexport.flashback.respect_speed"), settings.isRespectSpeedAndFreeze())) {
                    settings.setRespectSpeedAndFreeze(!settings.isRespectSpeedAndFreeze());
                }
                if (ImGui.checkbox(I18n.get("worldexport.flashback.respect_filters"), settings.isRespectFlashbackFilters())) {
                    settings.setRespectFlashbackFilters(!settings.isRespectFlashbackFilters());
                }
                if (ImGui.checkbox(I18n.get("worldexport.flashback.export_zip"), settings.isExportZip())) {
                    settings.setExportZip(!settings.isExportZip());
                }
                ImGui.treePop();
            }

            if (!incompatibleMods.isEmpty()) {
                ImGui.separator();
                ImGui.textColored(0xFF5555FF, "Warning: incompatible mod(s) detected:");
                for (ModMetadata mod : incompatibleMods) {
                    ImGui.bulletText(mod.getName() + " (" + mod.getId() + ")");
                }
            }

            ImGui.separator();

            if (ImGui.button(I18n.get("worldexport.gui.export") + "###StartBlenderExport")) {
                if (currentReplayUuid != null) {
                    settings.save(currentReplayUuid);
                }
                FlashbackReplayExporter exporter = new FlashbackReplayExporter(settings);
                boundsEditor.close();
                ImGui.closeCurrentPopup();
                FlashbackExportManager.scheduleExport(exporter);
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("worldexport.gui.cancel") + "###CancelBlenderExport")) {
                if (currentReplayUuid != null) {
                    settings.save(currentReplayUuid);
                }
                boundsEditor.close();
                ImGui.closeCurrentPopup();
            }

            boundsEditor.render(settings);
            ImGuiHelper.endPopupModalCloseable();
        }
    }
}
