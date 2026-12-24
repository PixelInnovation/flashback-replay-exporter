package com.igrium.worldexport.entity;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.blockentity.BlockModelAdapter;
import com.igrium.worldexport.blockentity.BlockModelAdapters;
import com.igrium.worldexport.event.EntityCaptureEvents;
import com.igrium.worldexport.math.ChunkSections;
import com.igrium.worldexport.replay.MaterialHolder;
import com.igrium.worldexport.tex.ReplayMtl;
import com.igrium.worldexport.tex.TextureExtractor;
import de.javagl.obj.Mtls;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.experimental.Tolerate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

public class EntityCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger(EntityCapture.class);

    private final Map<EntityType<?>, ModelAdapter<?>> modelAdapters = new HashMap<>();
    private final Map<BlockEntityType<?>, BlockModelAdapter<?>> blockModelAdapters = new HashMap<>();

    @Getter @Setter @NonNull
    private AABB bounds;

    @Getter @Setter @NonNull
    private Predicate<? super Entity> entityPredicate = e -> true;

    @Getter @Setter @NonNull
    private Predicate<? super BlockEntity> blockEntityPredicate = e -> true;

    @Getter @Setter @NonNull
    private Vec3 globalOffset = Vec3.ZERO;

    @Getter @Setter @NonNull
    private MaterialHolder materialHolder = new MaterialHolder();

    @Tolerate
    public void setGlobalOffset(Vec3i offset) {
        this.globalOffset = new Vec3(offset.getX(), offset.getY(), offset.getZ());
    }

    @Getter
    private final Map<Entity, CapturedEntity> entities = new HashMap<>();

    @Getter
    private final Map<BlockEntity, CapturedEntity> blockEntities = new HashMap<>();

    public EntityCapture(@NotNull AABB bounds) {
        this.bounds = bounds;
    }

    @SuppressWarnings("unchecked")
    public <T extends Entity> ModelAdapter<T> getModelAdapter(T entity) {
        EntityType<?> type = entity.getType();
        return (ModelAdapter<T>) modelAdapters.computeIfAbsent(type, t -> ModelAdapters.createModelAdapter(entity));
    }

    @SuppressWarnings("unchecked")
    public <T extends BlockEntity> BlockModelAdapter<T> getBlockModelAdapter(T blockEntity) {
        BlockEntityType<?> type = blockEntity.getType();
        return (BlockModelAdapter<T>) blockModelAdapters.computeIfAbsent(type,
                t -> BlockModelAdapters.createModelAdapter(blockEntity));
    }

    public void captureFrame(Level world, int tick) {
        NeaCompat.prepareForCapture();
        Minecraft client = Minecraft.getInstance();
        client.getEntityRenderDispatcher().prepare(world, client.gameRenderer.getMainCamera(), client.crosshairPickEntity);
        client.getBlockEntityRenderDispatcher().prepare(world, client.gameRenderer.getMainCamera(), client.hitResult);

        var entities = world.getEntities((Entity) null, bounds, entityPredicate);
        for (var entity : entities) {
            try {
                captureEntity(entity, tick);
            } catch (Exception e) {
                LOGGER.error("Error capturing pose for entity {} on tick {}:", entity.getName(), tick, e);
            }
        }

        int minChunkX = SectionPos.blockToSectionCoord(bounds.minX);
        int minChunkZ = SectionPos.blockToSectionCoord(bounds.minZ);
        int maxChunkX = SectionPos.blockToSectionCoord(bounds.maxX);
        int maxChunkZ = SectionPos.blockToSectionCoord(bounds.maxZ);

        for (ChunkPos cPos : ChunkSections.iterate(minChunkX, maxChunkX, minChunkZ, maxChunkZ)) {
            ChunkAccess cAccess = world.getChunk(cPos.x, cPos.z, ChunkStatus.FULL, false);
            if (!(cAccess instanceof LevelChunk chunk)) continue;

            for (var entry : chunk.getBlockEntities().entrySet()) {
                BlockPos pos = entry.getKey();
                BlockEntity ent = entry.getValue();
                if (client.getBlockEntityRenderDispatcher().getRenderer(ent) == null) continue;
                if (!bounds.contains(Vec3.atCenterOf(pos)) || !blockEntityPredicate.test(ent)) continue;
                try {
                    captureBlockEntity(ent, tick);
                } catch (Exception e) {
                    LOGGER.error("Error capturing pose for block entity at {} ({}) on tick {}:", pos, ent, tick, e);
                }
            }
        }
    }

    private <T extends Entity> void captureEntity(T entity, int tick) {
        if (!EntityCaptureEvents.BEFORE_CAPTURE_ENTITY.invoker().beforeCaptureEntity(this, entity, tick)) {
            return;
        }
        var modelAdapter = getModelAdapter(entity);
        CapturedEntity capture = entities.computeIfAbsent(entity, e -> new CapturedEntity());
        modelAdapter.capture(entity, capture, materialHolder, globalOffset, tick);
    }

    private <T extends BlockEntity> void captureBlockEntity(T blockEntity, int tick) {
        if (!EntityCaptureEvents.BEFORE_CAPTURE_BLOCK_ENTITY.invoker().beforeCaptureBlockEntity(this, blockEntity, tick)) {
            return;
        }
        var modelAdapter = getBlockModelAdapter(blockEntity);
        CapturedEntity capture = blockEntities.computeIfAbsent(blockEntity, e -> new CapturedEntity());
        modelAdapter.capture(blockEntity, capture, materialHolder, globalOffset, tick);
    }
}
