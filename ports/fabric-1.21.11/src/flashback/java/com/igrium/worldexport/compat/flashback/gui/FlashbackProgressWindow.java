package com.igrium.worldexport.compat.flashback.gui;

import com.igrium.worldexport.compat.flashback.FlashbackExportManager;
import com.igrium.worldexport.compat.flashback.FlashbackReplayExporter;
import net.minecraft.util.Util;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiViewport;
import imgui.moulberry90.flag.ImGuiCond;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Native Flashback ImGui modal showing live export progress (and a post-export summary / error
 * dialog) cleanly inside Flashback's normal render pass — never touching {@code mc.level} or
 * issuing nested {@code mc.renderFrame} calls.
 */
public final class FlashbackProgressWindow {
    private static final String PROGRESS_POPUP_ID = "###FlashbackBlenderProgress";
    private static final String RESULT_POPUP_ID = "###FlashbackBlenderResult";

    private enum ResultKind {
        COMPLETED,
        CANCELLED,
        FAILED
    }

    private record ExportResult(
            ResultKind kind,
            @Nullable Path outputPath,
            long fileSizeBytes,
            int frames,
            int worldMeshes,
            int entities,
            long elapsedMs,
            String message
    ) {
    }

    private static volatile @Nullable ExportResult pendingResult = null;
    private static volatile boolean openResultRequested = false;
    private static boolean resultModalWasOpen = false;

    private FlashbackProgressWindow() {
    }

    public static void clearResult() {
        pendingResult = null;
        openResultRequested = false;
        resultModalWasOpen = false;
    }

    public static void showCompleted(Path outputPath, int frames, int worldMeshes, int entities, long elapsedMs) {
        long size = -1L;
        try {
            if (Files.isRegularFile(outputPath)) {
                size = Files.size(outputPath);
            }
        } catch (IOException ignored) {
        }
        pendingResult = new ExportResult(
                ResultKind.COMPLETED,
                outputPath,
                size,
                frames,
                worldMeshes,
                entities,
                elapsedMs,
                "Export completed successfully!"
        );
        openResultRequested = true;
    }

    public static void showCancelled(String message) {
        pendingResult = new ExportResult(ResultKind.CANCELLED, null, -1L, 0, 0, 0, 0L, message);
        openResultRequested = true;
    }

    public static void showFailed(String reason) {
        pendingResult = new ExportResult(ResultKind.FAILED, null, -1L, 0, 0, 0, 0L, reason);
        openResultRequested = true;
    }

    public static void render() {
        FlashbackReplayExporter exporter = FlashbackExportManager.getActiveExporter();
        if (exporter != null) {
            renderProgressModal(exporter);
            return;
        }

        // If progress modal was open on the previous frame, close it first and let the result
        // modal open cleanly on the next frame with an empty popup stack.
        if (ImGui.isPopupOpen(PROGRESS_POPUP_ID)) {
            if (ImGuiHelper.beginPopupModal(
                    I18n.get("worldexport.gui.exporting.title") + PROGRESS_POPUP_ID,
                    ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoMove)) {
                ImGui.closeCurrentPopup();
                ImGui.endPopup();
            }
            return;
        }

        renderResultModal();
    }

    private static void renderProgressModal(FlashbackReplayExporter exporter) {
        if (!ImGui.isPopupOpen(PROGRESS_POPUP_ID)) {
            ImGui.openPopup(PROGRESS_POPUP_ID);
        }

        ImGuiViewport viewport = ImGui.getMainViewport();
        ImGui.setNextWindowPos(viewport.getCenterX(), viewport.getCenterY(), ImGuiCond.Always, 0.5f, 0.5f);

        float width = 420f * ReplayUI.getUiScale();
        ImGui.setNextWindowSizeConstraints(width, 0f, width * 1.4f, Float.MAX_VALUE);

        if (ImGuiHelper.beginPopupModal(
                I18n.get("worldexport.gui.exporting.title") + PROGRESS_POPUP_ID,
                ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoMove | ImGuiWindowFlags.NoCollapse)) {

            String phaseText = I18n.get(exporter.getPhase());
            ImGui.textUnformatted(phaseText);

            String detail = exporter.getStatusDetail();
            if (detail != null && !detail.isBlank()) {
                ImGui.textDisabled(detail);
            }

            ImGui.spacing();

            // Frame capture progress bar
            int framesDone = exporter.getFramesDone();
            int totalFrames = exporter.getTotalFrames();
            float frameFrac = totalFrames > 0
                    ? Math.clamp((float) framesDone / totalFrames, 0f, 1f)
                    : 0f;
            String frameOverlay = totalFrames > 0
                    ? I18n.get("worldexport.gui.exporting.frame_progress", framesDone, totalFrames)
                    : "Preparing timeline...";
            ImGui.progressBar(frameFrac, width - 24f * ReplayUI.getUiScale(), 20f * ReplayUI.getUiScale(), frameOverlay);

            // World meshing progress bar
            int secDone = exporter.getSectionsDone();
            int totalSec = exporter.getTotalSections();
            if (exporter.getFlashbackSettings().isExportWorld()) {
                float secFrac = totalSec > 0
                        ? Math.clamp((float) secDone / totalSec, 0f, 1f)
                        : 0f;
                String secOverlay = totalSec > 0
                        ? I18n.get("worldexport.gui.exporting.world_progress", secDone, totalSec)
                        : "World sections: waiting...";
                ImGui.progressBar(secFrac, width - 24f * ReplayUI.getUiScale(), 20f * ReplayUI.getUiScale(), secOverlay);
            }

            ImGui.spacing();

            long startMs = exporter.getStartTimeMillis();
            long elapsedMs = startMs > 0L ? Math.max(0L, System.currentTimeMillis() - startMs) : 0L;
            String timing = "Elapsed: " + formatDuration(elapsedMs);
            if (framesDone > 5 && totalFrames > framesDone) {
                long etaMs = elapsedMs * (totalFrames - framesDone) / framesDone;
                timing += "   |   Capture ETA: " + formatDuration(etaMs);
            }
            ImGui.textDisabled(timing);

            ImGui.separator();

            if (exporter.isCancelled()) {
                ImGui.beginDisabled();
                ImGui.button("Cancelling...###CancelBlenderProgress");
                ImGui.endDisabled();
            } else if (ImGui.button(I18n.get("worldexport.gui.cancel") + "###CancelBlenderProgress")) {
                exporter.cancel();
            }

            ImGui.endPopup();
        }
    }

    private static void renderResultModal() {
        ExportResult result = pendingResult;
        if (result == null) {
            return;
        }

        if (openResultRequested) {
            ImGui.openPopup(RESULT_POPUP_ID);
            openResultRequested = false;
            resultModalWasOpen = false;
        }

        ImGuiViewport viewport = ImGui.getMainViewport();
        ImGui.setNextWindowPos(viewport.getCenterX(), viewport.getCenterY(), ImGuiCond.Appearing, 0.5f, 0.5f);

        String title = switch (result.kind()) {
            case COMPLETED -> "Blender Export Complete";
            case CANCELLED -> "Blender Export Cancelled";
            case FAILED -> "Blender Export Failed";
        };

        if (ImGuiHelper.beginPopupModalCloseable(
                title + RESULT_POPUP_ID,
                ImGuiWindowFlags.AlwaysAutoResize)) {
            resultModalWasOpen = true;

            float wrapW = 420f * ReplayUI.getUiScale();
            ImGui.pushTextWrapPos(wrapW);

            switch (result.kind()) {
                case COMPLETED -> {
                    ImGui.textColored(0xFF70E070, result.message());
                    if (result.outputPath() != null) {
                        ImGui.spacing();
                        ImGui.textUnformatted("File: " + result.outputPath().toAbsolutePath());
                    }
                    StringBuilder summary = new StringBuilder();
                    summary.append(String.format("Frames: %d  |  World meshes: %d  |  Entities: %d",
                            result.frames(), result.worldMeshes(), result.entities()));
                    if (result.fileSizeBytes() >= 0L) {
                        summary.append("  |  Size: ").append(formatSize(result.fileSizeBytes()));
                    }
                    summary.append("  |  Time: ").append(formatDuration(result.elapsedMs()));
                    ImGui.textDisabled(summary.toString());
                }
                case CANCELLED -> ImGui.textColored(0xFF66D9FF, result.message());
                case FAILED -> {
                    ImGui.textColored(0xFF5555FF, result.message());
                    ImGui.textDisabled("See logs/latest.log for full details.");
                }
            }

            ImGui.popTextWrapPos();
            ImGui.separator();

            if (result.kind() == ResultKind.COMPLETED && result.outputPath() != null) {
                Path folder = result.outputPath().toAbsolutePath().getParent();
                if (folder != null && ImGui.button("Open Folder###OpenExportFolder")) {
                    try { Util.getPlatform().openPath(folder); } catch (Throwable ignored) {}
                }
                ImGui.sameLine();
            }

            if (ImGui.button(I18n.get("gui.ok") + "###CloseExportResult")) {
                pendingResult = null;
                resultModalWasOpen = false;
                ImGui.closeCurrentPopup();
            }

            ImGuiHelper.endPopupModalCloseable();
        } else if (resultModalWasOpen) {
            // User closed modal via X or ESC after it had actually been displayed
            pendingResult = null;
            resultModalWasOpen = false;
        }
    }

    private static String formatDuration(long millis) {
        long sec = (millis / 1000L) % 60L;
        long min = (millis / 60000L) % 60L;
        long hrs = millis / 3600000L;
        if (hrs > 0) return hrs + "h " + min + "m " + sec + "s";
        if (min > 0) return min + "m " + sec + "s";
        return sec + "s";
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format("%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format("%.2f MB", mb);
        return String.format("%.2f GB", mb / 1024.0);
    }
}
