package com.igrium.worldexport.compat.flashback;

import com.igrium.worldexport.compat.flashback.gui.FlashbackProgressWindow;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates the active Flashback-to-Blender export session so Mixins can synchronize
 * cleanly with Flashback's ReplayServer, ReplayUI, Minecraft tick loop, and CameraRotation.
 */
public final class FlashbackExportManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/FlashbackManager");

    private static volatile @Nullable FlashbackReplayExporter activeExporter = null;
    private static boolean steppingOwnTick = false;

    private FlashbackExportManager() {
    }

    public static void scheduleExport(FlashbackReplayExporter exporter) {
        if (activeExporter != null) {
            LOGGER.warn("Ignoring duplicate Flashback Blender export request while another export is active.");
            return;
        }
        FlashbackProgressWindow.clearResult();
        activeExporter = exporter;
    }

    public static boolean isExportActive() {
        return activeExporter != null;
    }

    public static boolean shouldSuppressNormalTicks() {
        FlashbackReplayExporter exp = activeExporter;
        return exp != null && exp.shouldSuppressNormalTicks() && !steppingOwnTick;
    }

    public static boolean needsFastServerTicks() {
        FlashbackReplayExporter exp = activeExporter;
        return exp != null && exp.needsFastServerTicks();
    }

    public static void setSteppingOwnTick(boolean stepping) {
        steppingOwnTick = stepping;
    }

    public static @Nullable FlashbackReplayExporter getActiveExporter() {
        return activeExporter;
    }

    public static double getCurrentTickDouble() {
        FlashbackReplayExporter exp = activeExporter;
        return exp != null ? exp.getCurrentTickDouble() : 0.0;
    }

    public static void onFinishedServerTick() {
        FlashbackReplayExporter exp = activeExporter;
        if (exp != null) {
            exp.onFinishedServerTick();
        }
    }

    /**
     * Invoked on the client main thread from {@code MixinMinecraftFlashback} during every
     * normal {@code Minecraft.runTick} after {@code runAllTasks()}. Advances the active export
     * by a bounded time slice and returns cleanly so Minecraft's own render loop draws the frame.
     */
    public static void tickActiveExport() {
        FlashbackReplayExporter exp = activeExporter;
        if (exp == null) {
            return;
        }
        try {
            boolean stillRunning = exp.stepSlice();
            if (!stillRunning) {
                activeExporter = null;
            }
        } catch (Throwable t) {
            LOGGER.error("Unexpected error while stepping Flashback Blender export", t);
            try {
                exp.abortWithError(t);
            } catch (Throwable ignored) {
            }
            activeExporter = null;
        }
    }
}
