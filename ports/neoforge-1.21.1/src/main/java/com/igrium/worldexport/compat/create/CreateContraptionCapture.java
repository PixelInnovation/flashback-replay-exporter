package com.igrium.worldexport.compat.create;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.compat.sable.SableSubLevelCapture;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.*;

/**
 * Optional reflection-based capture bridge for Create {@code AbstractContraptionEntity} instances
 * (Propeller Bearing Contraptions, Mechanical Bearings, Windmills, Trains, Gantries, Elevators).
 *
 * <p>Automatically transforms contraptions mounted inside Sable / Create: Aeronautics sub-level
 * plots (~20 million blocks from origin) into global world space via {@link SableSubLevelCapture}.
 */
public final class CreateContraptionCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/Create");
    private static final String PART_NAME = "contraption";

    private static boolean initAttempted = false;
    private static boolean available = false;

    private static Class<?> contraptionEntityClass;
    private static Method getContraptionMethod;
    private static Method getBlocksMethod;
    private static Method applyRotationMethod;
    private static Method getAnchorVecMethod;

    @Getter
    private final Map<UUID, CapturedEntity> contraptions = new LinkedHashMap<>();
    private final Set<UUID> meshedIds = new HashSet<>();

    private static void ensureInit() {
        if (initAttempted) {
            return;
        }
        initAttempted = true;
        try {
            contraptionEntityClass = Class.forName("com.simibubi.create.content.contraptions.AbstractContraptionEntity");
            getContraptionMethod = contraptionEntityClass.getMethod("getContraption");
            applyRotationMethod = contraptionEntityClass.getMethod("applyRotation", Vec3.class, float.class);
            getAnchorVecMethod = contraptionEntityClass.getMethod("getAnchorVec");

            Class<?> contraptionClass = Class.forName("com.simibubi.create.content.contraptions.Contraption");
            getBlocksMethod = contraptionClass.getMethod("getBlocks");

            available = true;
            LOGGER.info("Enabled Create contraption mesh & animation export bridge.");
        } catch (ClassNotFoundException ignored) {
            available = false;
        } catch (Throwable t) {
            LOGGER.warn("Create detected, but contraption bridge failed to bind: {}", t.toString());
            available = false;
        }
    }

    public static boolean isAvailable() {
        ensureInit();
        return available;
    }

    public void captureFrame(ClientLevel level, BlockTessellator tessellator, BlockPos exportOffset, int replayTick) {
        if (!isAvailable() || level == null) {
            return;
        }
        try {
            for (Entity entity : level.entitiesForRendering()) {
                if (entity == null || !contraptionEntityClass.isInstance(entity)) continue;

                Object contraption = getContraptionMethod.invoke(entity);
                if (contraption == null) continue;

                UUID id = entity.getUUID();
                CapturedEntity captured = contraptions.get(id);
                if (captured == null) {
                    captured = new CapturedEntity();
                    String name = entity.getName().getString();
                    if (name == null || name.isBlank()) {
                        name = "CreateContraption_" + id.toString().substring(0, 8);
                    }
                    captured.setDisplayNameIfAbsent(name);
                    contraptions.put(id, captured);
                }

                // Mesh contraption blocks once in local contraption space (relative to anchor 0,0,0)
                if (!meshedIds.contains(id)) {
                    @SuppressWarnings("unchecked")
                    Map<BlockPos, StructureTemplate.StructureBlockInfo> blocks =
                            (Map<BlockPos, StructureTemplate.StructureBlockInfo>) getBlocksMethod.invoke(contraption);
                    if (blocks != null && !blocks.isEmpty()) {
                        Obj mesh = tessellateContraption(level, tessellator, blocks);
                        if (mesh != null && mesh.getNumFaces() > 0) {
                            mesh.setMtlFileNames(List.of("world.mtl"));
                            captured.getModelParts().put(PART_NAME, mesh);
                            meshedIds.add(id);
                            LOGGER.info("Meshed Create contraption '{}' ({} blocks, {} faces)",
                                    captured.getDisplayName(), blocks.size(), mesh.getNumFaces());
                        }
                    }
                }

                // Compute exact local rotation from Create's applyRotation(axis, 1.0f)
                Vec3 rX = (Vec3) applyRotationMethod.invoke(entity, new Vec3(1, 0, 0), 1.0f);
                Vec3 rY = (Vec3) applyRotationMethod.invoke(entity, new Vec3(0, 1, 0), 1.0f);
                Vec3 rZ = (Vec3) applyRotationMethod.invoke(entity, new Vec3(0, 0, 1), 1.0f);
                Matrix3f rotMat = new Matrix3f(
                        (float) rX.x, (float) rX.y, (float) rX.z,
                        (float) rY.x, (float) rY.y, (float) rY.z,
                        (float) rZ.x, (float) rZ.y, (float) rZ.z
                );
                Quaternionf rot = new Quaternionf().setFromNormalized(rotMat).normalize();

                // Anchor block center (exact pivot Create rotates around), transformed out of Sable plot space if needed
                Vec3 anchor = (Vec3) getAnchorVecMethod.invoke(entity);
                Vector3f pos = new Vector3f(
                        (float) (anchor.x + 0.5),
                        (float) (anchor.y + 0.5),
                        (float) (anchor.z + 0.5)
                );
                SableSubLevelCapture.transformFromPlotIfInside(level, pos, rot);
                pos.add(exportOffset.getX(), exportOffset.getY(), exportOffset.getZ());

                captured.addFrame(
                        CapturedEntity.ROOT_NAME, replayTick,
                        AnimationCurve.CurveFormat.POS_ROT_SCALE,
                        pos, rot, new Vector3f(1f, 1f, 1f)
                );
            }
        } catch (Throwable t) {
            LOGGER.warn("Error capturing Create contraptions at tick {}: {}", replayTick, t.toString());
        }
    }

    private @Nullable Obj tessellateContraption(
            ClientLevel level,
            BlockTessellator tessellator,
            Map<BlockPos, StructureTemplate.StructureBlockInfo> blocks
    ) {
        ContraptionBlockView view = new ContraptionBlockView(level, blocks);
        Set<SectionPos> sections = new HashSet<>();
        for (BlockPos bp : blocks.keySet()) {
            sections.add(SectionPos.of(bp));
        }
        Obj merged = Objs.create();
        for (SectionPos sp : sections) {
            Obj secObj = tessellator.compileSection(sp, view);
            if (secObj == null || secObj.getNumFaces() == 0) continue;
            MeshUtils.merge(secObj, merged, new Vector3f(
                    sp.minBlockX() - 0.5f,
                    sp.minBlockY() - 0.5f,
                    sp.minBlockZ() - 0.5f
            ));
        }
        return merged;
    }

    private static final class ContraptionBlockView implements BlockAndTintGetter {
        private final ClientLevel level;
        private final Map<BlockPos, StructureTemplate.StructureBlockInfo> blocks;

        ContraptionBlockView(ClientLevel level, Map<BlockPos, StructureTemplate.StructureBlockInfo> blocks) {
            this.level = level;
            this.blocks = blocks;
        }

        @Override
        public @NotNull BlockState getBlockState(@NotNull BlockPos pos) {
            StructureTemplate.StructureBlockInfo info = blocks.get(pos);
            return info != null ? info.state() : Blocks.AIR.defaultBlockState();
        }

        @Override
        public @NotNull FluidState getFluidState(@NotNull BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public @Nullable BlockEntity getBlockEntity(@NotNull BlockPos pos) {
            return null;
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
