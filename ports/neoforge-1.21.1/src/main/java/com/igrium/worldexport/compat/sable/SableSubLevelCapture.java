package com.igrium.worldexport.compat.sable;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.mesh.postprocess.MeshUtils;
import com.igrium.worldexport.mesh.tessellate.BlockTessellator;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import lombok.Getter;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.*;

/**
 * Optional reflection-based capture bridge for Create: Aeronautics / Sable physics sub-levels.
 *
 * <p>Sable places moving ships/airships/contraptions on separate {@code LevelPlot}s ~20 million
 * blocks from the main world origin. During each export tick this helper queries
 * {@code SubLevelContainer.getContainer(ClientLevel).getAllSubLevels()}, tessellates each active
 * sub-level once in local plot space centered at its {@code rotationPoint()}, and records its
 * world-space {@code Pose3d} (position, orientation, scale) into a {@link CapturedEntity} curve.
 */
public final class SableSubLevelCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/Sable");
    private static final String PART_NAME = "sublevel";

    private static boolean initAttempted = false;
    private static boolean available = false;

    private static Method getContainerMethod;
    private static Method getAllSubLevelsMethod;
    private static Method isRemovedMethod;
    private static Method getUniqueIdMethod;
    private static Method getNameMethod;
    private static Method logicalPoseMethod;
    private static Method getPlotMethod;
    private static Method getLoadedChunksMethod;
    private static Method holderGetChunkMethod;
    private static Method posePosMethod;
    private static Method poseOrientMethod;
    private static Method poseRotPointMethod;
    private static Method poseScaleMethod;
    private static Method plotContainsVecMethod;
    private static Method poseTransformPosMethod;

    @Getter
    private final Map<UUID, CapturedEntity> subLevels = new LinkedHashMap<>();
    private final Set<UUID> meshedIds = new HashSet<>();
    private final Map<UUID, Vector3dc> initialRotPoints = new HashMap<>();

    private static void ensureInit() {
        if (initAttempted) {
            return;
        }
        initAttempted = true;
        try {
            Class<?> containerClass = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
            getContainerMethod = containerClass.getMethod("getContainer", ClientLevel.class);
            getAllSubLevelsMethod = containerClass.getMethod("getAllSubLevels");

            Class<?> subLevelClass = Class.forName("dev.ryanhcode.sable.sublevel.SubLevel");
            isRemovedMethod = subLevelClass.getMethod("isRemoved");
            getUniqueIdMethod = subLevelClass.getMethod("getUniqueId");
            getNameMethod = subLevelClass.getMethod("getName");
            logicalPoseMethod = subLevelClass.getMethod("logicalPose");
            getPlotMethod = subLevelClass.getMethod("getPlot");

            Class<?> plotClass = Class.forName("dev.ryanhcode.sable.sublevel.plot.LevelPlot");
            getLoadedChunksMethod = plotClass.getMethod("getLoadedChunks");

            Class<?> holderClass = Class.forName("dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder");
            holderGetChunkMethod = holderClass.getMethod("getChunk");

            Class<?> poseClass = Class.forName("dev.ryanhcode.sable.companion.math.Pose3dc");
            posePosMethod = poseClass.getMethod("position");
            poseOrientMethod = poseClass.getMethod("orientation");
            poseRotPointMethod = poseClass.getMethod("rotationPoint");
            poseScaleMethod = poseClass.getMethod("scale");
            poseTransformPosMethod = poseClass.getMethod("transformPosition", net.minecraft.world.phys.Vec3.class);
            plotContainsVecMethod = plotClass.getMethod("contains", net.minecraft.world.phys.Vec3.class);

            available = true;
            LOGGER.info("Enabled Sable / Create: Aeronautics sub-level export bridge.");
        } catch (ClassNotFoundException ignored) {
            available = false;
        } catch (Throwable t) {
            LOGGER.warn("Sable detected, but sub-level bridge failed to bind: {}", t.toString());
            available = false;
        }
    }

    public static boolean isAvailable() {
        ensureInit();
        return available;
    }

    /**
     * If {@code plotSpacePos} lies inside a Sable sub-level plot (~20M blocks from origin),
     * transforms both the position and local orientation into global world space.
     *
     * @return {@code true} if the position was inside a sub-level plot and transformed in place.
     */
    public static boolean transformFromPlotIfInside(ClientLevel level, org.joml.Vector3f posInOut, Quaternionf rotInOut) {
        if (!isAvailable() || level == null) {
            return false;
        }
        try {
            Object container = getContainerMethod.invoke(null, level);
            if (container == null) return false;
            @SuppressWarnings("unchecked")
            List<?> list = (List<?>) getAllSubLevelsMethod.invoke(container);
            if (list == null || list.isEmpty()) return false;

            net.minecraft.world.phys.Vec3 probe = new net.minecraft.world.phys.Vec3(posInOut.x, posInOut.y, posInOut.z);
            for (Object sl : list) {
                if (sl == null || Boolean.TRUE.equals(isRemovedMethod.invoke(sl))) continue;
                Object plot = getPlotMethod.invoke(sl);
                if (plot == null) continue;
                if (!Boolean.TRUE.equals(plotContainsVecMethod.invoke(plot, probe))) continue;
                Object pose = logicalPoseMethod.invoke(sl);
                if (pose == null) continue;

                net.minecraft.world.phys.Vec3 worldPos = (net.minecraft.world.phys.Vec3) poseTransformPosMethod.invoke(pose, probe);
                Quaterniondc slOrient = (Quaterniondc) poseOrientMethod.invoke(pose);
                posInOut.set((float) worldPos.x, (float) worldPos.y, (float) worldPos.z);
                if (slOrient != null) {
                    Quaternionf qParent = new Quaternionf(
                            (float) slOrient.x(), (float) slOrient.y(), (float) slOrient.z(), (float) slOrient.w());
                    qParent.mul(rotInOut, rotInOut);
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Captures the pose (and initial mesh on first encounter) of all active Sable sub-levels.
     */
    public void captureFrame(ClientLevel level, BlockTessellator tessellator, BlockPos exportOffset, int replayTick) {
        if (!isAvailable() || level == null) {
            return;
        }
        try {
            Object container = getContainerMethod.invoke(null, level);
            if (container == null) {
                return;
            }
            @SuppressWarnings("unchecked")
            List<?> list = (List<?>) getAllSubLevelsMethod.invoke(container);
            if (list == null || list.isEmpty()) {
                return;
            }

            for (Object sl : list) {
                if (sl == null) continue;
                boolean removed = Boolean.TRUE.equals(isRemovedMethod.invoke(sl));
                if (removed) continue;

                UUID id = (UUID) getUniqueIdMethod.invoke(sl);
                if (id == null) continue;

                Object pose = logicalPoseMethod.invoke(sl);
                if (pose == null) continue;

                Vector3dc pos = (Vector3dc) posePosMethod.invoke(pose);
                Quaterniondc orient = (Quaterniondc) poseOrientMethod.invoke(pose);
                Vector3dc rotPoint = (Vector3dc) poseRotPointMethod.invoke(pose);
                Vector3dc scale = (Vector3dc) poseScaleMethod.invoke(pose);

                CapturedEntity entity = subLevels.get(id);
                if (entity == null) {
                    entity = new CapturedEntity();
                    String name = (String) getNameMethod.invoke(sl);
                    if (name == null || name.isBlank()) {
                        name = "SableSubLevel_" + id.toString().substring(0, 8);
                    } else if (!name.startsWith("Sable_")) {
                        name = "Sable_" + name;
                    }
                    entity.setDisplayNameIfAbsent(name);
                    subLevels.put(id, entity);
                }

                // Mesh sub-level once on first encounter with loaded chunks
                if (!meshedIds.contains(id)) {
                    Object plot = getPlotMethod.invoke(sl);
                    if (plot != null) {
                        Obj mesh = tessellatePlot(level, plot, tessellator, rotPoint);
                        if (mesh != null && mesh.getNumFaces() > 0) {
                            mesh.setMtlFileNames(List.of("world.mtl"));
                            entity.getModelParts().put(PART_NAME, mesh);
                            meshedIds.add(id);
                            if (rotPoint != null) {
                                initialRotPoints.put(id, new org.joml.Vector3d(rotPoint.x(), rotPoint.y(), rotPoint.z()));
                            }
                            LOGGER.info("Meshed Sable sub-level '{}' ({} faces)", entity.getDisplayName(), mesh.getNumFaces());
                        }
                    }
                }

                // Record world-space transform (relative to export origin) into ROOT_NAME curve
                Quaternionf rot = new Quaternionf((float) orient.x(), (float) orient.y(), (float) orient.z(), (float) orient.w());
                double px = pos.x();
                double py = pos.y();
                double pz = pos.z();
                Vector3dc initPivot = initialRotPoints.get(id);
                if (initPivot != null && rotPoint != null) {
                    Vector3f pivotDelta = new Vector3f(
                            (float) (initPivot.x() - rotPoint.x()),
                            (float) (initPivot.y() - rotPoint.y()),
                            (float) (initPivot.z() - rotPoint.z())
                    );
                    if (pivotDelta.lengthSquared() > 1e-8f) {
                        rot.transform(pivotDelta);
                        px += pivotDelta.x;
                        py += pivotDelta.y;
                        pz += pivotDelta.z;
                    }
                }
                Vector3f blPos = new Vector3f(
                        (float) (px + exportOffset.getX()),
                        (float) (py + exportOffset.getY()),
                        (float) (pz + exportOffset.getZ())
                );
                Vector3f scl = scale != null
                        ? new Vector3f((float) scale.x(), (float) scale.y(), (float) scale.z())
                        : new Vector3f(1f, 1f, 1f);

                entity.addFrame(
                        CapturedEntity.ROOT_NAME, replayTick,
                        AnimationCurve.CurveFormat.POS_ROT_SCALE,
                        blPos, rot, scl
                );
            }
        } catch (Throwable t) {
            LOGGER.warn("Error capturing Sable sub-levels at tick {}: {}", replayTick, t.toString());
        }
    }

    private @Nullable Obj tessellatePlot(ClientLevel level, Object plot, BlockTessellator tessellator, Vector3dc rotPoint) {
        try {
            @SuppressWarnings("unchecked")
            Collection<?> holders = (Collection<?>) getLoadedChunksMethod.invoke(plot);
            if (holders == null || holders.isEmpty()) {
                return null;
            }
            Map<ChunkPos, LevelChunk> chunkMap = new HashMap<>();
            List<SectionPos> sections = new ArrayList<>();
            for (Object holder : holders) {
                if (holder == null) continue;
                LevelChunk chunk = (LevelChunk) holderGetChunkMethod.invoke(holder);
                if (chunk == null) continue;
                ChunkPos cp = chunk.getPos();
                chunkMap.put(cp, chunk);
                LevelChunkSection[] chunkSections = chunk.getSections();
                for (int i = 0; i < chunkSections.length; i++) {
                    LevelChunkSection sec = chunkSections[i];
                    if (sec != null && !sec.hasOnlyAir()) {
                        int secY = chunk.getSectionYFromSectionIndex(i);
                        sections.add(SectionPos.of(cp, secY));
                    }
                }
            }
            if (sections.isEmpty()) {
                return null;
            }

            PlotBlockView view = new PlotBlockView(level, chunkMap);
            Obj merged = Objs.create();
            double px = rotPoint != null ? rotPoint.x() : 0.0;
            double py = rotPoint != null ? rotPoint.y() : 0.0;
            double pz = rotPoint != null ? rotPoint.z() : 0.0;

            for (SectionPos sp : sections) {
                Obj secObj = tessellator.compileSection(sp, view);
                if (secObj == null || secObj.getNumFaces() == 0) continue;
                Vector3f relOffset = new Vector3f(
                        (float) (sp.minBlockX() - px),
                        (float) (sp.minBlockY() - py),
                        (float) (sp.minBlockZ() - pz)
                );
                MeshUtils.merge(secObj, merged, relOffset);
            }
            return merged;
        } catch (Throwable t) {
            LOGGER.warn("Failed to tessellate Sable plot: {}", t.toString());
            return null;
        }
    }

    private static final class PlotBlockView implements BlockAndTintGetter {
        private final ClientLevel level;
        private final Map<ChunkPos, LevelChunk> chunks;

        PlotBlockView(ClientLevel level, Map<ChunkPos, LevelChunk> chunks) {
            this.level = level;
            this.chunks = chunks;
        }

        private @Nullable LevelChunk getChunkAt(BlockPos pos) {
            return chunks.get(new ChunkPos(pos.getX() >> 4, pos.getZ() >> 4));
        }

        @Override
        public @NotNull BlockState getBlockState(@NotNull BlockPos pos) {
            LevelChunk chunk = getChunkAt(pos);
            return chunk != null ? chunk.getBlockState(pos) : Blocks.AIR.defaultBlockState();
        }

        @Override
        public @NotNull FluidState getFluidState(@NotNull BlockPos pos) {
            LevelChunk chunk = getChunkAt(pos);
            return chunk != null ? chunk.getFluidState(pos) : Fluids.EMPTY.defaultFluidState();
        }

        @Override
        public @Nullable BlockEntity getBlockEntity(@NotNull BlockPos pos) {
            LevelChunk chunk = getChunkAt(pos);
            return chunk != null ? chunk.getBlockEntity(pos) : null;
        }

        @Override
        public int getHeight() {
            return level.getHeight();
        }

        @Override
        public int getMinBuildHeight() {
            return level.getMinBuildHeight();
        }

        @Override
        public float getShade(@NotNull Direction direction, boolean shade) {
            return level.getShade(direction, shade);
        }

        @Override
        public @NotNull LevelLightEngine getLightEngine() {
            return level.getLightEngine();
        }

        @Override
        public int getBlockTint(@NotNull BlockPos pos, @NotNull ColorResolver resolver) {
            return level.getBlockTint(pos, resolver);
        }
    }
}
