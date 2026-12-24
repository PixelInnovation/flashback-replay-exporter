package com.igrium.worldexport.compat.flashback;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.igrium.worldexport.math.ChunkSectionBox;
import com.igrium.worldexport.replay.ReplayExportSettings;
import com.igrium.worldexport.util.JsonAdapters;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.impl.CameraKeyframe;
import com.moulberry.flashback.keyframe.impl.CameraOrbitKeyframe;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.KeyframeTrack;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Persistent per-replay export configuration for Flashback -> Blender exports.
 */
@Getter
@Setter
public class FlashbackExportSettings {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/FlashbackSettings");
    private static final Gson GSON = JsonAdapters.registerAdapters(new GsonBuilder()).setPrettyPrinting().create();

    private @NonNull Path outputFile = FabricLoader.getInstance().getGameDir()
            .resolve("replay_exports")
            .resolve("flashback_shot.replay");

    private @NonNull ChunkSectionBox worldBounds = ChunkSectionBox.ZERO;
    private @NonNull ChunkSectionBox updateBounds = ChunkSectionBox.ZERO;
    private @NonNull ChunkSectionBox entityBounds = ChunkSectionBox.ZERO;
    private @NonNull SectionPos exportCenter = SectionPos.of(0, 0, 0);

    private int startTick = 0;
    private int endTick = 200;
    private float fps = 24.0f;
    private int resolutionWidth = 1920;
    private int resolutionHeight = 1080;
    private int tickStride = 1;

    private boolean exportWorld = true;
    private boolean exportUpdates = true;
    private boolean exportSpritesheets = true;
    private boolean exportEntities = true;
    private boolean exportParticles = true;
    private boolean exportCamera = true;
    private boolean mergeBaseMeshes = true;
    private boolean respectSpeedAndFreeze = true;
    private boolean respectFlashbackFilters = true;
    private boolean exportZip = true;

    public ReplayExportSettings toReplayExportSettings() {
        BlockPos offset = exportCenter.origin().multiply(-1);
        return ReplayExportSettings.builder()
                .exportPath(outputFile)
                .exportZip(exportZip)
                .worldBounds(worldBounds)
                .updateBounds(updateBounds)
                .entityBounds(entityBounds.toBox())
                .offset(offset)
                .exportWorld(exportWorld)
                .exportUpdates(exportWorld && exportUpdates)
                .exportSpritesheets(exportWorld && exportSpritesheets)
                .exportEntities(exportEntities)
                .exportParticles(exportParticles)
                .tickStride(Math.max(1, tickStride))
                .mergeBaseMeshes(mergeBaseMeshes)
                .build();
    }

    /**
     * Collect all camera keyframe / orbit center positions from the active Flashback scene.
     */
    public static List<Vector3d> collectCameraControlPoints(@Nullable EditorState editorState) {
        List<Vector3d> points = new ArrayList<>();
        if (editorState == null) return points;

        long stamp = editorState.acquireRead();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);
            if (scene == null) return points;
            for (KeyframeTrack track : scene.keyframeTracks) {
                if (!track.enabled) continue;
                for (Keyframe kf : track.keyframesByTick.values()) {
                    if (kf instanceof CameraKeyframe cam) {
                        points.add(new Vector3d(cam.position));
                    } else if (kf instanceof CameraOrbitKeyframe orbit) {
                        points.add(new Vector3d(orbit.center));
                    }
                }
            }
        } finally {
            editorState.release(stamp);
        }
        return points;
    }

    /**
     * Automatically fits world, update, and entity bounds plus export origin around the active
     * Flashback camera path (falling back to the current player position if no camera keyframes exist).
     */
    public void autoFitToCameraPath(@Nullable EditorState editorState, @Nullable Level level) {
        List<Vector3d> points = collectCameraControlPoints(editorState);
        Minecraft mc = Minecraft.getInstance();
        if (points.isEmpty() && mc.player != null) {
            points.add(new Vector3d(mc.player.getX(), mc.player.getY(), mc.player.getZ()));
        }
        if (points.isEmpty()) {
            return;
        }

        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        double sumX = 0, sumY = 0, sumZ = 0;

        for (Vector3d p : points) {
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x);
            maxY = Math.max(maxY, p.y);
            maxZ = Math.max(maxZ, p.z);
            sumX += p.x;
            sumY += p.y;
            sumZ += p.z;
        }

        int worldMinSecY = level != null ? level.getMinSectionY() : -4;
        int worldMaxSecY = level != null ? level.getMaxSectionY() : 19;

        int minSecX = SectionPos.blockToSectionCoord((int) Math.floor(minX));
        int maxSecX = SectionPos.blockToSectionCoord((int) Math.floor(maxX));
        int minSecZ = SectionPos.blockToSectionCoord((int) Math.floor(minZ));
        int maxSecZ = SectionPos.blockToSectionCoord((int) Math.floor(maxZ));
        int minSecY = Math.clamp(SectionPos.blockToSectionCoord((int) Math.floor(minY)) - 2, worldMinSecY, worldMaxSecY);
        int maxSecY = Math.clamp(SectionPos.blockToSectionCoord((int) Math.floor(maxY)) + 3, minSecY, worldMaxSecY);

        int centerSecX = SectionPos.blockToSectionCoord((int) Math.floor(sumX / points.size()));
        int centerSecY = Math.clamp(SectionPos.blockToSectionCoord((int) Math.floor(sumY / points.size())), worldMinSecY, worldMaxSecY);
        int centerSecZ = SectionPos.blockToSectionCoord((int) Math.floor(sumZ / points.size()));

        this.exportCenter = SectionPos.of(centerSecX, centerSecY, centerSecZ);
        // Generous world scenery pad (6 chunks) and entity/update pad (4 chunks)
        this.worldBounds = ChunkSectionBox.from(minSecX - 6, minSecY, minSecZ - 6, maxSecX + 6, maxSecY, maxSecZ + 6);
        this.updateBounds = ChunkSectionBox.from(minSecX - 4, minSecY, minSecZ - 4, maxSecX + 4, maxSecY, maxSecZ + 4);
        this.entityBounds = ChunkSectionBox.from(minSecX - 4, minSecY, minSecZ - 4, maxSecX + 4, maxSecY, maxSecZ + 4);
    }

    public static Path getSettingsPath(UUID replayUuid) {
        return Flashback.getDataDirectory()
                .resolve("worldexport_settings")
                .resolve(replayUuid + ".json");
    }

    public static @Nullable FlashbackExportSettings load(UUID replayUuid) {
        Path path = getSettingsPath(replayUuid);
        if (!Files.exists(path)) return null;
        try (Reader reader = Files.newBufferedReader(path)) {
            return GSON.fromJson(reader, FlashbackExportSettings.class);
        } catch (Exception e) {
            LOGGER.warn("Failed to load saved Flashback WorldExport settings for {}", replayUuid, e);
            return null;
        }
    }

    public void save(UUID replayUuid) {
        Path path = getSettingsPath(replayUuid);
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path)) {
                GSON.toJson(this, writer);
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to save Flashback WorldExport settings for {}", replayUuid, e);
        }
    }
}
