package com.igrium.worldexport.compat.flashback;

import com.igrium.worldexport.compat.flashback.gui.FlashbackProgressWindow;
import com.igrium.worldexport.replay.*;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.keyframe.handler.MinecraftKeyframeHandler;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.record.ReplayMarker;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.visuals.AccurateEntityPositionHandler;
import lombok.Getter;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.SkinManager;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/**
 * Non-blocking, incremental main-thread exporter that drives Flashback's {@link ReplayServer}
 * and {@link EditorState} across normal Minecraft render frames while capturing the full block
 * world, block updates, animated rigged entities/block entities, textures/spritesheets, and
 * exact camera + FOV + roll + shake + sky/time-of-day into a {@code .replay} v2.3 archive.
 *
 * <p>Because it yields back to Minecraft's normal {@code runTick -> renderFrame} loop every
 * ~35ms without ever nulling {@code mc.level} or invoking nested {@code mc.renderFrame} calls,
 * it stays fully compatible with MC 26.3's {@code GpuSurface} lifecycle and heavy modpacks
 * (Xaero's World Map, Sodium, Iris, Dynamic FPS, ImmediatelyFast, etc.).
 */
public class FlashbackReplayExporter {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/FlashbackExporter");
    private static final AtomicInteger NEXT_SESSION_ID = new AtomicInteger(1);

    /**
     * Maximum wall-clock time spent per Minecraft frame stepping warmup/capture work before
     * yielding back to Minecraft's normal render loop so the progress modal stays smooth and
     * responsive (~25–30 FPS UI updates).
     */
    private static final long SLICE_BUDGET_NANOS = 35_000_000L;

    /**
     * Generous timeout waiting for ReplayServer to seek/replay to a target tick (covers large
     * initial snapshot jumps in long replays).
     */
    private static final long SERVER_TICK_TIMEOUT_MS = 60_000L;

    /**
     * Maximum time to wait for remote player skins to finish downloading before capturing.
     */
    private static final long SKIN_WAIT_TIMEOUT_MS = 5_000L;

    private enum State {
        INIT,
        WARMUP_JUMP_INITIAL,
        WARMUP_STEP_TICKS,
        WARMUP_APPLY_START,
        WAIT_SKINS,
        BEGIN_CAPTURE,
        CAPTURING_FRAMES,
        FINISH_CAPTURE,
        COMPILING_AND_SAVING,
        DONE
    }

    private enum ServerTickStatus {
        READY,
        PENDING,
        TIMED_OUT
    }

    private final Minecraft mc = Minecraft.getInstance();

    @Getter
    private final int sessionId = NEXT_SESSION_ID.getAndIncrement();

    @Getter
    private final FlashbackExportSettings flashbackSettings;

    @Getter
    private final ReplayExportSettings replaySettings;

    @Getter
    private @Nullable EditorState editorStateSnapshot;

    private final AtomicBoolean finishedServerTick = new AtomicBoolean(false);

    private State state = State.INIT;

    @Getter
    private volatile String phase = ExportPhase.INIT;
    @Getter
    private volatile String statusDetail = "Initializing export...";
    @Getter
    private volatile int framesDone = 0;
    @Getter
    private volatile int totalFrames = 0;
    @Getter
    private volatile long startTimeMillis = 0L;
    @Getter
    private volatile double currentTickDouble = 0.0;
    @Getter
    private volatile boolean cancelled = false;

    // Saved client state restored in cleanup()
    private boolean stateSaved = false;
    private final Map<SoundSource, Double> savedSoundVolumes = new EnumMap<>(SoundSource.class);
    private Vec3 savedCamPos = Vec3.ZERO;
    private float savedCamYaw = 0f;
    private float savedCamPitch = 0f;

    // Export range & progress state
    private int startTick = 0;
    private int endTick = 1;
    private double fps = 60.0;
    private int warmupTick = 0;
    private long skinWaitStartMillis = 0L;

    // Non-blocking server tick wait state
    private boolean awaitingServerTick = false;
    private int awaitingTargetTick = -1;
    private long awaitingDeadlineMillis = 0L;

    // Capture & compile state
    private List<FlashbackTickScheduler.TickFrame> schedule = List.of();
    private int frameIdx = 0;
    private int clientTickCount = 0;
    private double lastClientTickDouble = 0.0;
    private @Nullable ReplayCapture replayCapture;
    private @Nullable CameraTrack cameraTrack;
    private @Nullable CompletableFuture<?> saveFuture;
    private int exportedWorldMeshes = 0;
    private int exportedEntities = 0;

    public FlashbackReplayExporter(FlashbackExportSettings flashbackSettings) {
        this.flashbackSettings = flashbackSettings;
        this.replaySettings = flashbackSettings.toReplayExportSettings();
    }

    public void onFinishedServerTick() {
        this.finishedServerTick.set(true);
    }

    public void cancel() {
        if (!this.cancelled) {
            LOGGER.info("User requested cancellation of Flashback Blender export.");
            this.cancelled = true;
            this.statusDetail = "Cancelling export...";
        }
    }

    /**
     * Suppress vanilla/Flashback automatic client ticking while we are actively driving or
     * compiling an export so {@link ReplayCapture} only records our exact deterministic ticks.
     */
    public boolean shouldSuppressNormalTicks() {
        return state != State.INIT && state != State.DONE;
    }

    /**
     * Only spin-tick {@link ReplayServer} fast during warmup/capture; during compile/zip,
     * let the server thread sleep normally so all CPU cores go to meshing and serialization.
     */
    public boolean needsFastServerTicks() {
        return state == State.WARMUP_JUMP_INITIAL
                || state == State.WARMUP_STEP_TICKS
                || state == State.WARMUP_APPLY_START
                || state == State.CAPTURING_FRAMES;
    }

    public boolean isCapturingCamera() {
        return state == State.CAPTURING_FRAMES;
    }

    public int getSectionsDone() {
        ReplayCapture cap = this.replayCapture;
        return cap != null && cap.getWorldCapture() != null
                ? cap.getWorldCapture().getMesher().getFinishedSections()
                : 0;
    }

    public int getTotalSections() {
        ReplayCapture cap = this.replayCapture;
        return cap != null && cap.getWorldCapture() != null
                ? cap.getWorldCapture().getMesher().getTotalSections()
                : 0;
    }

    /**
     * Advance the export by one bounded time slice on the client main thread.
     *
     * @return {@code true} while the export is still in progress, {@code false} once completed,
     * cancelled, or aborted with error.
     */
    public boolean stepSlice() {
        if (state == State.DONE) {
            return false;
        }

        // Abort cleanly if the player left the replay or closed the window.
        ReplayServer replayServer = Flashback.getReplayServer();
        if (mc.getWindow().shouldClose() || mc.level == null || replayServer == null || !Flashback.isInReplay()) {
            finishCancelled("Export stopped because replay session closed.");
            return false;
        }

        if (cancelled) {
            finishCancelled("Blender replay export cancelled.");
            return false;
        }

        long sliceDeadline = System.nanoTime() + SLICE_BUDGET_NANOS;

        try {
            while (state != State.DONE) {
                if (cancelled) {
                    finishCancelled("Blender replay export cancelled.");
                    return false;
                }

                switch (state) {
                    case INIT -> {
                        if (!stepInit(replayServer)) {
                            return false;
                        }
                        // Yield once immediately so the ImGui progress modal displays before heavy warmup
                        return true;
                    }
                    case WARMUP_JUMP_INITIAL -> {
                        if (!stepWarmupJumpInitial(replayServer, sliceDeadline)) {
                            return state != State.DONE;
                        }
                    }
                    case WARMUP_STEP_TICKS -> {
                        if (!stepWarmupTicks(replayServer, sliceDeadline)) {
                            return state != State.DONE;
                        }
                    }
                    case WARMUP_APPLY_START -> {
                        if (!stepWarmupApplyStart(replayServer, sliceDeadline)) {
                            return state != State.DONE;
                        }
                    }
                    case WAIT_SKINS -> {
                        if (!stepWaitSkins()) {
                            return true;
                        }
                    }
                    case BEGIN_CAPTURE -> {
                        if (!stepBeginCapture(replayServer)) {
                            return false;
                        }
                        // Yield once right after base-world snapshot so the modal updates immediately
                        return true;
                    }
                    case CAPTURING_FRAMES -> {
                        if (!stepCapturingFrames(replayServer, sliceDeadline)) {
                            return state != State.DONE;
                        }
                    }
                    case FINISH_CAPTURE -> {
                        stepFinishCapture(replayServer);
                        return state != State.DONE;
                    }
                    case COMPILING_AND_SAVING -> {
                        return stepCompilingAndSaving();
                    }
                    case DONE -> {
                        return false;
                    }
                }

                if (System.nanoTime() >= sliceDeadline) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            abortWithError(t);
            return false;
        }
    }

    private boolean stepInit(ReplayServer replayServer) throws Exception {
        EditorState liveState = EditorStateManager.getCurrent();
        if (liveState == null || mc.level == null) {
            failWithError("Cannot export: Flashback editor state is unavailable.");
            return false;
        }

        if (!flashbackSettings.isExportWorld()
                && !flashbackSettings.isExportEntities()
                && !flashbackSettings.isExportParticles()
                && !flashbackSettings.isExportCamera()) {
            failWithError("Nothing selected to export (enable World, Entities, Particles, or Camera).");
            return false;
        }

        Path outputPath = replaySettings.getExportPath();
        if (outputPath.getParent() != null) {
            Files.createDirectories(outputPath.getParent());
        }

        this.editorStateSnapshot = liveState.copy();
        this.startTimeMillis = System.currentTimeMillis();
        this.phase = ExportPhase.INIT;

        // Ensure ReplayUI is visible so our ImGui progress modal is always shown
        if (mc.options.hideGui) {
            mc.options.hideGui = false;
        }

        mc.mouseHandler.releaseMouse();
        mc.getSoundManager().stop();

        this.savedSoundVolumes.clear();
        for (SoundSource src : SoundSource.values()) {
            if (src != SoundSource.MASTER) {
                this.savedSoundVolumes.put(src, mc.options.getSoundSourceOptionInstance(src).get());
                mc.options.getSoundSourceOptionInstance(src).set(0.0);
            }
        }

        this.savedCamPos = mc.player != null ? mc.player.position() : Vec3.ZERO;
        this.savedCamYaw = mc.player != null ? mc.player.getYRot() : 0f;
        this.savedCamPitch = mc.player != null ? mc.player.getXRot() : 0f;
        this.stateSaved = true;

        int maxTicks = Math.max(1, replayServer.getTotalReplayTicks());
        this.startTick = Math.clamp(flashbackSettings.getStartTick(), 0, Math.max(0, maxTicks - 1));
        this.endTick = Math.clamp(flashbackSettings.getEndTick(), this.startTick + 1, maxTicks);
        this.fps = Math.max(1.0, flashbackSettings.getFps());

        replayServer.setDesiredTickRate(20.0f, true);
        replayServer.replayPaused = true;

        this.warmupTick = Math.max(0, this.startTick - 40);
        this.statusDetail = "Jumping to warmup tick " + this.warmupTick + "...";

        LOGGER.info("Starting Flashback Blender export: ticks {}..{} @ {} fps (world={}, entities={}, camera={}) -> {}",
                startTick, endTick, fps,
                flashbackSettings.isExportWorld(),
                flashbackSettings.isExportEntities(),
                flashbackSettings.isExportCamera(),
                outputPath);

        this.state = State.WARMUP_JUMP_INITIAL;
        return true;
    }

    private boolean stepWarmupJumpInitial(ReplayServer replayServer, long sliceDeadline) {
        ServerTickStatus status = pollServerTick(replayServer, warmupTick, true, sliceDeadline);
        if (status == ServerTickStatus.PENDING) {
            return false;
        }
        if (status == ServerTickStatus.TIMED_OUT) {
            failWithError("Timed out waiting for ReplayServer to jump to warmup tick " + warmupTick + ".");
            return false;
        }

        runClientTick(false);
        mc.particleEngine.clearParticles();
        if (mc.level != null) {
            for (Entity entity : mc.level.entitiesForRendering()) {
                if (entity instanceof LivingEntity living) {
                    living.walkAnimation.stop();
                }
                entity.tickCount = 0;
            }
        }

        this.statusDetail = "Warming up replay (" + warmupTick + " / " + startTick + ")...";
        this.state = State.WARMUP_STEP_TICKS;
        return true;
    }

    private boolean stepWarmupTicks(ReplayServer replayServer, long sliceDeadline) {
        while (warmupTick < startTick) {
            if (cancelled) {
                return false;
            }
            int nextTick = warmupTick + 1;
            ServerTickStatus status = pollServerTick(replayServer, nextTick, true, sliceDeadline);
            if (status == ServerTickStatus.PENDING) {
                this.statusDetail = "Warming up replay (" + warmupTick + " / " + startTick + ")...";
                return false;
            }
            if (status == ServerTickStatus.TIMED_OUT) {
                failWithError("Timed out warming up ReplayServer at tick " + nextTick + ".");
                return false;
            }

            warmupTick = nextTick;
            runClientTick(false);
            this.statusDetail = "Warming up replay (" + warmupTick + " / " + startTick + ")...";

            if (System.nanoTime() >= sliceDeadline) {
                return false;
            }
        }

        LocalPlayer player = mc.player;
        if (player != null) {
            player.snapTo(savedCamPos.x, savedCamPos.y, savedCamPos.z, savedCamYaw, savedCamPitch);
            player.getInterpolation().cancel();
            player.setDeltaMovement(Vec3.ZERO);
        }

        if (editorStateSnapshot != null) {
            editorStateSnapshot.applyKeyframes(new MinecraftKeyframeHandler(mc), startTick);
        }
        runClientTick(false);

        this.statusDetail = "Syncing replay at start tick " + startTick + "...";
        this.state = State.WARMUP_APPLY_START;
        return true;
    }

    private boolean stepWarmupApplyStart(ReplayServer replayServer, long sliceDeadline) {
        ServerTickStatus status = pollServerTick(replayServer, startTick, true, sliceDeadline);
        if (status == ServerTickStatus.PENDING) {
            return false;
        }
        if (status == ServerTickStatus.TIMED_OUT) {
            failWithError("Timed out syncing ReplayServer at start tick " + startTick + ".");
            return false;
        }

        runClientTick(false);
        this.skinWaitStartMillis = System.currentTimeMillis();
        this.statusDetail = "Waiting for player skins to load...";
        this.state = State.WAIT_SKINS;
        return true;
    }

    private boolean stepWaitSkins() {
        mc.runAllTasks();
        ClientLevel level = mc.level;
        if (level == null) {
            return false;
        }

        long elapsed = System.currentTimeMillis() - skinWaitStartMillis;
        if (elapsed < SKIN_WAIT_TIMEOUT_MS) {
            SkinManager skinManager = mc.getSkinManager();
            for (AbstractClientPlayer player : level.players()) {
                if (player == mc.player) {
                    continue;
                }
                if (!skinManager.get(player.getGameProfile()).isDone()) {
                    return false; // Yield and check again next frame
                }
            }
        } else {
            LOGGER.warn("Timed out after {}ms waiting for remote player skins; continuing export.", SKIN_WAIT_TIMEOUT_MS);
        }

        this.state = State.BEGIN_CAPTURE;
        return true;
    }

    private boolean stepBeginCapture(ReplayServer replayServer) {
        if (mc.level == null || editorStateSnapshot == null) {
            failWithError("Replay level or editor state became unavailable before capture.");
            return false;
        }

        this.schedule = FlashbackTickScheduler.calculateFrames(
                editorStateSnapshot,
                startTick,
                endTick,
                fps,
                flashbackSettings.isRespectSpeedAndFreeze()
        );
        this.totalFrames = schedule.size();
        this.framesDone = 0;
        this.frameIdx = 0;
        this.clientTickCount = 0;
        this.lastClientTickDouble = 0.0;
        this.currentTickDouble = 0.0;

        this.phase = ExportPhase.CAPTURE;
        this.statusDetail = "Snapshotting base world chunks...";

        this.replayCapture = new ReplayCapture(mc.level, replaySettings);
        this.replayCapture.beginCapture();
        // Capture tick 0 entities at exact startTick BEFORE advancing to startTick + 1 so
        // tick 0 base world, tick 0 entities, and frame 0 camera are 0.0 ticks apart.
        this.replayCapture.onEndTick();

        this.cameraTrack = flashbackSettings.isExportCamera()
                ? initCameraTrack(replayServer, editorStateSnapshot, startTick, endTick, fps)
                : null;

        LOGGER.info("Warmup complete. Capturing {} frames ({} world sections queued)...",
                totalFrames, getTotalSections());

        this.statusDetail = String.format("Capturing frame 0 / %d...", totalFrames);
        this.state = State.CAPTURING_FRAMES;
        return true;
    }

    private boolean stepCapturingFrames(ReplayServer replayServer, long sliceDeadline) {
        if (replayCapture == null || mc.level == null || editorStateSnapshot == null) {
            failWithError("Capture state became unavailable mid-export.");
            return false;
        }

        BlockPos exportOffset = replaySettings.getOffset();

        while (frameIdx < schedule.size()) {
            if (cancelled) {
                return false;
            }
            if (replayCapture.getState() != ReplayCapture.ReplayCaptureState.RUNNING) {
                LOGGER.warn("ReplayCapture stopped early at frame {}/{} (likely dimension change); finishing capture.",
                        frameIdx, schedule.size());
                this.state = State.FINISH_CAPTURE;
                return true;
            }

            FlashbackTickScheduler.TickFrame tf = schedule.get(frameIdx);
            int targetServerTick = startTick + (int) tf.serverTick();

            // Non-blocking wait for ReplayServer to reach targetServerTick BEFORE mutating frame state
            ServerTickStatus status = pollServerTick(replayServer, targetServerTick, false, sliceDeadline);
            if (status == ServerTickStatus.PENDING) {
                return false;
            }
            if (status == ServerTickStatus.TIMED_OUT) {
                failWithError("Timed out waiting for ReplayServer at tick " + targetServerTick
                        + " (frame " + frameIdx + "/" + schedule.size() + ").");
                return false;
            }

            boolean frozen = tf.frozen();
            this.currentTickDouble = tf.serverTick();

            float deltaTicksFloat = (float) Math.max(0.0, tf.clientTick() - lastClientTickDouble);
            lastClientTickDouble = tf.clientTick();
            double partialClientTick = tf.clientTick() - (int) tf.clientTick();

            // Advance client ticks (each fires END_CLIENT_TICK -> ReplayCapture.onEndTick())
            while (clientTickCount < (int) tf.clientTick()) {
                runClientTick(frozen);
                clientTickCount++;
            }

            updateClientFreeze(frozen);

            DeltaTracker.Timer timer = mc.deltaTracker;
            timer.updateFrozenState(frozen);
            timer.updatePauseState(false);
            timer.deltaTicks = deltaTicksFloat;
            timer.realtimeDeltaTicks = deltaTicksFloat;
            timer.deltaTickResidual = (float) partialClientTick;
            timer.pausedDeltaTickResidual = (float) partialClientTick;

            AccurateEntityPositionHandler.apply(mc.level, timer);

            // Apply Flashback keyframes (camera, orbit, track entity, FOV, shake, time of day)
            KeyframeHandler keyframeHandler = new MinecraftKeyframeHandler(mc);
            editorStateSnapshot.applyKeyframes(keyframeHandler, (float) (startTick + tf.serverTick()));

            // Update active Camera so position(), rotation() (with roll & shake), and fov are exact
            Camera camera = mc.gameRenderer.getMainCamera();
            net.minecraft.world.entity.Entity camEntity = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
            if (camEntity != null) {
                camera.setup(mc.level, camEntity, !mc.options.getCameraType().isFirstPerson(),
                        mc.options.getCameraType().isMirrored(), (float) partialClientTick);
            }

            if (cameraTrack != null) {
                Vec3 camPos = camera.position();
                Quaternionf camRot = camera.rotation();
                float fov = mc.gameRenderer.getFov(camera, (float) partialClientTick, true);
                if (fov <= 0.01f) {
                    fov = editorStateSnapshot.replayVisuals.overrideFov
                            ? editorStateSnapshot.replayVisuals.overrideFovAmount
                            : mc.options.fov().get();
                }
                long timeOfDay = mc.level.getDayTime();
                float rainLevel = mc.level.getRainLevel((float) partialClientTick);
                float thunderLevel = mc.level.getThunderLevel((float) partialClientTick);

                cameraTrack.getFrames().add(new CameraTrack.CameraFrame(
                        frameIdx,
                        tf.serverTick(),
                        tf.clientTick(),
                        frozen,
                        new double[]{
                                camPos.x + exportOffset.getX(),
                                camPos.y + exportOffset.getY(),
                                camPos.z + exportOffset.getZ()
                        },
                        new float[]{camRot.w, camRot.x, camRot.y, camRot.z},
                        fov,
                        timeOfDay,
                        rainLevel,
                        thunderLevel
                ));
            }

            frameIdx++;
            this.framesDone = frameIdx;
            this.statusDetail = String.format("Frame %d / %d (tick %.1f)",
                    framesDone, totalFrames, startTick + tf.serverTick());

            if (System.nanoTime() >= sliceDeadline) {
                return false;
            }
        }

        this.state = State.FINISH_CAPTURE;
        return true;
    }

    private void stepFinishCapture(ReplayServer replayServer) {
        if (replayCapture != null && replayCapture.getState() == ReplayCapture.ReplayCaptureState.RUNNING) {
            replayCapture.finish();
        }

        if (cancelled) {
            finishCancelled("Blender replay export cancelled.");
            return;
        }

        if (cameraTrack != null) {
            populateMarkers(cameraTrack, replayServer.getMetadata(), schedule, startTick, endTick, replaySettings.getOffset());
        }

        LOGGER.info("Captured {} frames. Compiling world meshes, entities, textures, and writing {}...",
                framesDone, replaySettings.getExportPath());

        ReplayCompiler compiler = new ReplayCompiler(replayCapture);
        compiler.setPhaseListener(p -> this.phase = p);

        this.saveFuture = compiler.compile(cameraTrack).thenCompose(compiled -> {
            this.exportedWorldMeshes = compiled.getWorldMeshes().size();
            this.exportedEntities = compiled.getEntities().size();
            this.phase = ExportPhase.SERIALIZATION;
            this.statusDetail = "Writing " + replaySettings.getExportPath().getFileName() + "...";
            CompletableFuture<?> result;
            if (replaySettings.isExportZip()) {
                result = ReplayIO.saveReplayZip(replaySettings.getExportPath(), compiled, Util.backgroundExecutor());
            } else {
                result = ReplayIO.saveReplayAsync(replaySettings.getExportPath(), compiled, Util.backgroundExecutor());
            }
            return result;
        });

        this.state = State.COMPILING_AND_SAVING;
    }

    private boolean stepCompilingAndSaving() {
        CompletableFuture<?> future = this.saveFuture;
        if (future == null) {
            failWithError("Compilation task was unexpectedly null.");
            return false;
        }

        if (!future.isDone()) {
            // Update friendly phase detail while Minecraft's normal runTick/renderFrame pumps
            // runAllTasks() and GPU texture readback command submissions cleanly!
            String currentPhase = this.phase;
            if (ExportPhase.WORLD.equals(currentPhase)) {
                this.statusDetail = String.format("Meshing world sections (%d / %d)...",
                        getSectionsDone(), getTotalSections());
            } else if (ExportPhase.ENTITIES.equals(currentPhase)) {
                this.statusDetail = "Compiling animated entities & block entities...";
            } else if (ExportPhase.MATERIALS.equals(currentPhase)) {
                this.statusDetail = "Extracting atlas & entity textures from GPU...";
            } else if (ExportPhase.SERIALIZATION.equals(currentPhase)) {
                this.statusDetail = "Saving " + replaySettings.getExportPath().getFileName() + "...";
            }
            return true;
        }

        // Propagate any async compilation or I/O error cleanly
        future.join();

        this.phase = ExportPhase.FINISHED;
        this.statusDetail = "Export complete!";
        long elapsedMs = Math.max(0L, System.currentTimeMillis() - startTimeMillis);

        cleanup();
        this.state = State.DONE;

        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME, 1.0f));
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL, 1.0f));
        ReplayUI.setInfoOverlay("Exported Blender replay to: " + replaySettings.getExportPath().getFileName());
        FlashbackProgressWindow.showCompleted(
                replaySettings.getExportPath(),
                framesDone,
                exportedWorldMeshes,
                exportedEntities,
                elapsedMs
        );
        LOGGER.info("Finished exporting Flashback replay to {} ({} frames, {} world meshes, {} entities, {}ms)",
                replaySettings.getExportPath(), framesDone, exportedWorldMeshes, exportedEntities, elapsedMs);
        return false;
    }

    private ServerTickStatus pollServerTick(
            ReplayServer replayServer,
            int targetTick,
            boolean force,
            long sliceDeadline
    ) {
        if (!awaitingServerTick) {
            if (!force && replayServer.getReplayTick() == targetTick) {
                return ServerTickStatus.READY;
            }
            this.finishedServerTick.set(false);
            this.awaitingServerTick = true;
            this.awaitingTargetTick = targetTick;
            this.awaitingDeadlineMillis = System.currentTimeMillis() + SERVER_TICK_TIMEOUT_MS;

            replayServer.goToReplayTick(targetTick);
            replayServer.replayPaused = true;
            replayServer.sendFinishedServerTick.set(true);
        }

        while (true) {
            if (cancelled || mc.level == null || !Flashback.isInReplay() || mc.getWindow().shouldClose()) {
                this.awaitingServerTick = false;
                return ServerTickStatus.PENDING;
            }

            mc.packetProcessor().processQueuedPackets();
            mc.runAllTasks();

            if (this.finishedServerTick.compareAndExchange(true, false)) {
                this.awaitingServerTick = false;
                return ServerTickStatus.READY;
            }

            if (System.currentTimeMillis() > this.awaitingDeadlineMillis) {
                LOGGER.warn("Timed out after {}ms waiting for ReplayServer to reach tick {} (currently at {})",
                        SERVER_TICK_TIMEOUT_MS, awaitingTargetTick, replayServer.getReplayTick());
                this.awaitingServerTick = false;
                return ServerTickStatus.TIMED_OUT;
            }

            if (System.nanoTime() >= sliceDeadline) {
                return ServerTickStatus.PENDING;
            }

            LockSupport.parkNanos("waiting for flashback server tick", 150_000L);
        }
    }

    private void runClientTick(boolean frozen) {
        updateClientFreeze(frozen);
        mc.packetProcessor().processQueuedPackets();
        mc.runAllTasks();
        updateClientFreeze(frozen);
        if (!frozen) {
            mc.getTextureManager().tick();
        }
        // Keep partialTick pinned at 1.0 during tick-end entity/particle capture so mods
        // (e.g. NotEnoughAnimations) never receive stale deltaTick=0.0f across multi-tick slices.
        mc.deltaTracker.deltaTickResidual = 1.0f;
        mc.deltaTracker.pausedDeltaTickResidual = 1.0f;
        FlashbackExportManager.setSteppingOwnTick(true);
        try {
            mc.tick();
        } finally {
            FlashbackExportManager.setSteppingOwnTick(false);
        }
        updateClientFreeze(frozen);
    }

    private void updateClientFreeze(boolean frozen) {
        ClientLevel level = mc.level;
        if (level != null) {
            level.tickRateManager().setFrozen(frozen);
        }
    }

    private void finishCancelled(String message) {
        LOGGER.info("{}", message);
        if (saveFuture != null && !saveFuture.isDone()) {
            saveFuture.cancel(false);
        }
        cleanup();
        this.state = State.DONE;
        ReplayUI.setInfoOverlay(message);
        FlashbackProgressWindow.showCancelled(message);
    }

    private void failWithError(String reason) {
        LOGGER.error("Flashback Blender export failed: {}", reason);
        cleanup();
        this.state = State.DONE;
        ReplayUI.setInfoOverlay("Blender export failed: " + reason);
        FlashbackProgressWindow.showFailed(reason);
    }

    public void abortWithError(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && (root instanceof java.util.concurrent.CompletionException
                || root instanceof java.util.concurrent.ExecutionException)) {
            root = root.getCause();
        }
        LOGGER.error("Error exporting Flashback replay to Blender", t);
        String msg = root.getMessage() != null && !root.getMessage().isBlank()
                ? root.getMessage()
                : root.getClass().getSimpleName();
        cleanup();
        this.state = State.DONE;
        ReplayUI.setInfoOverlay("Blender export failed: " + msg);
        FlashbackProgressWindow.showFailed(msg);
    }

    private void cleanup() {
        this.awaitingServerTick = false;

        if (replayCapture != null && replayCapture.getState() == ReplayCapture.ReplayCaptureState.RUNNING) {
            try {
                replayCapture.finish();
            } catch (Throwable t) {
                LOGGER.warn("Error finishing ReplayCapture during cleanup", t);
            }
        }

        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer != null) {
            replayServer.replayPaused = true;
        }
        updateClientFreeze(true);

        if (stateSaved) {
            for (var entry : savedSoundVolumes.entrySet()) {
                mc.options.getSoundSourceOptionInstance(entry.getKey()).set(entry.getValue());
            }
            savedSoundVolumes.clear();
            stateSaved = false;
        }
    }

    private CameraTrack initCameraTrack(
            ReplayServer replayServer,
            EditorState editorState,
            int startTick,
            int endTick,
            double fps
    ) {
        CameraTrack track = new CameraTrack();
        track.setSource("flashback");
        track.setFps(fps);
        track.setResolution(new int[]{
                Math.max(16, flashbackSettings.getResolutionWidth()),
                Math.max(16, flashbackSettings.getResolutionHeight())
        });
        track.setStartTick(startTick);
        track.setEndTick(endTick);
        track.setTickStride(replaySettings.getTickStride());
        track.setOrigin(replaySettings.getOffset().multiply(-1));

        FlashbackMeta meta = replayServer.getMetadata();
        if (meta != null) {
            track.setReplayUuid(meta.replayIdentifier != null ? meta.replayIdentifier.toString() : null);
            track.setReplayName(meta.name);
        }

        long stamp = editorState.acquireRead();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);
            if (scene != null) {
                track.setSceneName(scene.name);
            }
        } finally {
            editorState.release(stamp);
        }
        return track;
    }

    private static void populateMarkers(
            CameraTrack track,
            @Nullable FlashbackMeta meta,
            List<FlashbackTickScheduler.TickFrame> schedule,
            int startTick,
            int endTick,
            BlockPos offset
    ) {
        if (meta == null || meta.replayMarkers == null || meta.replayMarkers.isEmpty()) {
            return;
        }
        for (Map.Entry<Integer, ReplayMarker> entry : meta.replayMarkers.entrySet()) {
            int tick = entry.getKey();
            if (tick < startTick || tick > endTick) {
                continue;
            }
            ReplayMarker marker = entry.getValue();
            double relTick = tick - startTick;
            double mappedFrame = findFrameForServerTick(schedule, relTick, track.getFps());
            String label = (marker.description() != null && !marker.description().isBlank())
                    ? marker.description()
                    : ("Marker @" + tick);

            double[] pos = null;
            if (marker.position() != null && marker.position().position() != null) {
                var p = marker.position().position();
                pos = new double[]{
                        p.x + offset.getX(),
                        p.y + offset.getY(),
                        p.z + offset.getZ()
                };
            }
            int rgb = marker.colour();
            float[] color = new float[]{
                    ((rgb >> 16) & 0xFF) / 255.0f,
                    ((rgb >> 8) & 0xFF) / 255.0f,
                    (rgb & 0xFF) / 255.0f
            };
            track.getMarkers().add(new CameraTrack.ReplayMarkerData(tick, mappedFrame, label, pos, color));
        }
    }

    private static double findFrameForServerTick(
            List<FlashbackTickScheduler.TickFrame> schedule,
            double relTick,
            double fps
    ) {
        if (schedule.isEmpty()) {
            return relTick * fps / 20.0;
        }
        for (int i = 0; i < schedule.size(); i++) {
            double st = schedule.get(i).serverTick();
            if (st >= relTick) {
                if (i == 0) return 0.0;
                double prev = schedule.get(i - 1).serverTick();
                double denom = st - prev;
                return denom > 1e-9 ? (i - 1) + (relTick - prev) / denom : i;
            }
        }
        return schedule.size() - 1;
    }
}
