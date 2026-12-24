package com.igrium.worldexport.mesh;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Iterables;
import com.igrium.worldexport.mesh.postprocess.MeshMergeVerts;
import com.igrium.worldexport.mesh.tessellate.BlockModelOverride;
import com.igrium.worldexport.mesh.tessellate.BlockStateModelSupplier;
import com.igrium.worldexport.mesh.tessellate.BlockTessellator;
import com.igrium.worldexport.replay.MaterialHolder;
import com.igrium.worldexport.replay.ReplayCapture;
import com.igrium.worldexport.tex.ManagedNativeImage;
import com.igrium.worldexport.tex.MaterialGen;
import com.igrium.worldexport.tex.ReplayMtl;
import com.igrium.worldexport.tex.TextureExtractor;
import com.igrium.worldexport.util.TaskManager;
import com.igrium.worldexport.world.BlockUpdateCache;
import com.igrium.worldexport.world.SectionColumnRenderRegion;
import com.igrium.worldexport.world.SimpleSectionColumn;
import com.igrium.worldexport.world.SnapshotRenderView;
import com.igrium.worldexport.world.WorldCapture;
import de.javagl.obj.Mtls;
import de.javagl.obj.Obj;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectSortedMap;
import lombok.Getter;
import lombok.Setter;
import net.fabricmc.fabric.api.client.model.loading.v1.ExtraModelKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class WorldMesher {
    public static final String WORLD = "world";
    public static final String WORLD_TRANS = "world_trans";
    public static final String WORLD_CUTOUT = "world_dithered";
    public static final String GRASS_MAT = "grass_block";

    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/WorldMesher");

    private final ClientLevel baseWorld;
    private final MaterialHolder materials;

    @Getter @Setter
    private @Nullable BlockPos offset;

    @Getter @Setter
    private boolean mergeBaseMeshes;

    @Getter @Setter
    private boolean mergeDoubleVertices;

    @Getter @Setter
    private boolean splitBlocks = true;

    @Getter @Setter
    private int maxThreads = Math.max(Runtime.getRuntime().availableProcessors() - 1, 1);

    @Getter @Setter
    private @Nullable Consumer<SectionPos> onSectionTessellated;

    @Getter @Setter
    private boolean spritesheets;

    private final BlockTessellator tessellator;
    private final TaskManager<SectionPos, BlockAndTintGetter, Obj> taskManager;

    @Getter
    private final Map<BlockState, Supplier<BlockModelOverride>> modelOverrides = new HashMap<>();

    private @Nullable ImmutableMap<BlockState, BlockModelOverride> modelOverrideCache;
    private final AtomicInteger totalSections = new AtomicInteger(0);

    public int getTotalSections() {
        return totalSections.get();
    }

    public int getFinishedSections() {
        return taskManager.getFinishedTasks();
    }

    private final ExportBlockColors blockColors;

    public WorldMesher(ClientLevel baseWorld, MaterialHolder materials) {
        this.baseWorld = baseWorld;
        this.materials = materials;

        var modelManager = Minecraft.getInstance().getModelManager();
        var modelSupplier = new OverrideBlockStateModelSupplier(modelManager.getBlockModelShaper());
        blockColors = new ExportBlockColors(Minecraft.getInstance().getBlockColors());
        tessellator = BlockTessellator.builder()
                .blockColors(blockColors)
                .blockModelSet(modelSupplier)
                .quadConsumerFactory(this::getQuadConsumer)
                .fluidMatFactory(this::getDefaultMaterialName)
                .splitBlocks(this.splitBlocks)
                .build();

        registerDefaultOverrides();
        taskManager = new TaskManager<>(Math.max(Runtime.getRuntime().availableProcessors() - 1, 1), this::tessellateSection);
    }

    private String getFaceMaterial(BlockState state) {
        ChunkSectionLayer layer = ItemBlockRenderTypes.getChunkRenderType(state);
        if (layer == ChunkSectionLayer.TRANSLUCENT) {
            return WORLD_TRANS;
        } else if (layer == ChunkSectionLayer.SOLID) {
            return WORLD;
        }
        return WORLD_CUTOUT;
    }

    @SuppressWarnings("resource")
    private void consumeDefaultQuad(BlockState state, Obj obj, float x, float y, float z, BakedQuad quad, int color) {
        TextureAtlasSprite sprite = quad.sprite();
        if (spritesheets && sprite.isAnimated()) {
            String mat = MaterialGen.getAnimatedTex(materials, "world.mtl", sprite.contents());
            obj.setActiveMaterialGroupName(mat);

            int numFrames = Math.max(1, (int) sprite.contents().getUniqueFrames().count());
            float uvSize = 1.0f / numFrames;

            float su0 = sprite.getU0();
            float sv0 = sprite.getV0();
            float width = sprite.getU1() - su0;
            float height = sprite.getV1() - sv0;

            long uv0 = quad.packedUV(0);
            long uv1 = quad.packedUV(1);
            long uv2 = quad.packedUV(2);
            long uv3 = quad.packedUV(3);

            float u0 = (UVPair.unpackU(uv0) - su0) / width;
            float v0 = (UVPair.unpackV(uv0) - sv0) / height * uvSize;
            float u1 = (UVPair.unpackU(uv1) - su0) / width;
            float v1 = (UVPair.unpackV(uv1) - sv0) / height * uvSize;
            float u2 = (UVPair.unpackU(uv2) - su0) / width;
            float v2 = (UVPair.unpackV(uv2) - sv0) / height * uvSize;
            float u3 = (UVPair.unpackU(uv3) - su0) / width;
            float v3 = (UVPair.unpackV(uv3) - sv0) / height * uvSize;

            BlockTessellator.addQuad(obj, x, y, z, quad, color, u0, v0, u1, v1, u2, v2, u3, v3);
        } else {
            obj.setActiveMaterialGroupName(getFaceMaterial(state));
            BlockTessellator.addQuad(obj, x, y, z, quad, color);
        }
    }

    private final Map<BlockState, BlockTessellator.QuadConsumer> quadConsumerCache = new ConcurrentHashMap<>();

    private BlockTessellator.QuadConsumer getQuadConsumer(Obj obj, BlockState state) {
        return quadConsumerCache.computeIfAbsent(state, this::computeQuadConsumer);
    }

    private BlockTessellator.QuadConsumer computeQuadConsumer(BlockState state) {
        var override = modelOverrideCache != null ? modelOverrideCache.get(state) : null;
        if (override == null) {
            return (obj, x, y, z, quad, color) -> consumeDefaultQuad(state, obj, x, y, z, quad, color);
        }

        Int2ObjectMap<String> overrideMats = override.faceMats();
        String material = override.material();

        if (overrideMats == null || overrideMats.isEmpty()) {
            if (material == null) {
                return (obj, x, y, z, quad, color) -> consumeDefaultQuad(state, obj, x, y, z, quad, color);
            }
            return (obj, x, y, z, quad, color) -> {
                obj.setActiveMaterialGroupName(material);
                BlockTessellator.addQuad(obj, x, y, z, quad, color);
            };
        }

        return (obj, x, y, z, quad, color) -> {
            String faceMat = overrideMats.get(quad.tintIndex());
            if (faceMat == null) {
                faceMat = material != null ? material : getFaceMaterial(state);
            }
            obj.setActiveMaterialGroupName(faceMat);
            BlockTessellator.addQuad(obj, x, y, z, quad, color);
        };
    }

    public String getDefaultMaterialName(FluidState state) {
        return WORLD_TRANS;
    }

    public static List<ReplayMtl> getDefaultWorldMtls() {
        List<ReplayMtl> mtls = new ArrayList<>(4);

        ReplayMtl world = new ReplayMtl(Mtls.create(WORLD));
        world.mtl().setMapKd(ReplayCapture.WORLD_TEX);
        world.properties().addProperty("vertexTint", true);
        mtls.add(world);

        ReplayMtl worldTrans = new ReplayMtl(Mtls.create(WORLD_TRANS));
        worldTrans.mtl().setMapKd(ReplayCapture.WORLD_TEX);
        worldTrans.mtl().setMapD(ReplayCapture.WORLD_TEX);
        worldTrans.properties().addProperty("vertexTint", true);
        worldTrans.properties().addProperty("renderMode", "blended");
        mtls.add(worldTrans);

        ReplayMtl worldCutout = new ReplayMtl(Mtls.create(WORLD_CUTOUT));
        worldCutout.mtl().setMapKd(ReplayCapture.WORLD_TEX);
        worldCutout.mtl().setMapD(ReplayCapture.WORLD_TEX);
        worldCutout.properties().addProperty("vertexTint", true);
        worldCutout.properties().addProperty("renderMode", "dithered");
        mtls.add(worldCutout);

        ReplayMtl grassBlock = new ReplayMtl(Mtls.create(GRASS_MAT));
        grassBlock.mtl().setMapKd(ReplayCapture.WORLD_TEX);
        grassBlock.properties().addProperty("vertexTint", true);

        Vector2f overlayOffset = getGrassOverlayOffset(new Vector2f());
        grassBlock.properties().addProperty("grassOverlayU", overlayOffset.x);
        grassBlock.properties().addProperty("grassOverlayV", overlayOffset.y);
        mtls.add(grassBlock);
        return mtls;
    }

    private static Vector2f getGrassOverlayOffset(Vector2f dest) {
        var atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
        TextureAtlasSprite sideSprite = atlas.getSprite(Identifier.withDefaultNamespace("block/grass_block_side"));
        TextureAtlasSprite overlaySprite = atlas.getSprite(Identifier.withDefaultNamespace("block/grass_block_side_overlay"));
        return dest.set(overlaySprite.getU0() - sideSprite.getU0(), overlaySprite.getV0() - sideSprite.getV0());
    }

    public static CompletableFuture<ManagedNativeImage> getDefaultWorldTexture() {
        return TextureExtractor.pullAtlasTextureAsync(AtlasIds.BLOCKS);
    }

    public static CompletableFuture<ManagedNativeImage> getDefaultItemTexture() {
        return TextureExtractor.pullAtlasTextureAsync(AtlasIds.ITEMS);
    }

    public static CompletableFuture<ManagedNativeImage> getDefaultParticleTexture() {
        return TextureExtractor.pullAtlasTextureAsync(AtlasIds.PARTICLES);
    }

    private Obj tessellateSection(SectionPos pos, BlockAndTintGetter region) {
        Obj obj = tessellator.compileSection(pos, region);
        return mergeDoubleVertices ? MeshMergeVerts.mergeByDistance(obj, .001f, true, .15f) : obj;
    }

    public CompletableFuture<Map<SectionPos, List<WorldMesh>>> tessellateDeltas(WorldCapture capture) {
        BlockUpdateCache cache = BlockUpdateCache.generate(capture);
        buildOverrideCache();
        Map<SectionPos, List<WorldMesh>> results = new ConcurrentHashMap<>();

        var dirtySections = capture.getDirtySections();
        var futures = new CompletableFuture<?>[dirtySections.size()];

        int i = 0;
        for (SectionPos sPos : dirtySections) {
            futures[i++] = CompletableFuture
                    .runAsync(() -> results.put(sPos, tessellateSectionMeshes(sPos, capture, cache)),
                            Util.backgroundExecutor())
                    .exceptionally(e -> {
                        LOGGER.error("Error meshing deltas for section {}", sPos, e);
                        return null;
                    });
        }

        return CompletableFuture.allOf(futures).thenApply(v -> results);
    }

    public void queueChunk(ChunkPos cPos, Map<ChunkPos, SimpleSectionColumn> baseWorld, int minY, int height) {
        SectionColumnRenderRegion region = SectionColumnRenderRegion.build(baseWorld, cPos, this.baseWorld);
        Map<SectionPos, SectionColumnRenderRegion> sections = new HashMap<>(height);
        for (int i = minY; i < minY + height; i++) {
            sections.put(SectionPos.of(cPos, i), region);
        }
        totalSections.addAndGet(sections.size());
        taskManager.addTasks(sections);
    }

    public void cancelSection(SectionPos pos) {
        taskManager.cancelTask(pos);
    }

    private void tessellateSectionFrame(SectionPos sPos, int tick, Collection<BlockPos> blocks,
                                        BlockAndTintGetter renderView, BlockUpdateCache cache,
                                        Consumer<WorldMesh> meshConsumer) {
        BlockPos origin = sPos.origin();
        Int2ObjectMap<Set<BlockPos>> overrideMap = new Int2ObjectOpenHashMap<>();
        Set<BlockPos> blocksWithoutOverrides = new HashSet<>();

        for (var bPos : blocks) {
            if (!sPos.equals(SectionPos.of(bPos))) continue;
            int nextKeyframe = cache.getNextBlockUpdate(bPos, tick);
            if (nextKeyframe >= 0) {
                overrideMap.computeIfAbsent(nextKeyframe, k -> new HashSet<>()).add(bPos);
            } else {
                blocksWithoutOverrides.add(bPos);
            }
        }

        for (var entry : overrideMap.int2ObjectEntrySet()) {
            Obj mesh = tessellator.compileBlocks(entry.getValue(), renderView, origin);
            meshConsumer.accept(new WorldMesh(mesh, tick, entry.getIntKey() - 1));
        }
        if (!blocksWithoutOverrides.isEmpty()) {
            Obj mesh = tessellator.compileBlocks(blocksWithoutOverrides, renderView, origin);
            meshConsumer.accept(new WorldMesh(mesh, tick, null));
        }
    }

    private List<WorldMesh> tessellateSectionMeshes(SectionPos sPos, WorldCapture capture, BlockUpdateCache cache) {
        Int2ObjectSortedMap<Set<BlockPos>> updates = cache.getSectionUpdates(sPos);
        List<WorldMesh> meshes = new ArrayList<>();
        Set<BlockPos> overwrittenBlocks = new HashSet<>();

        for (var entry : updates.int2ObjectEntrySet()) {
            var renderView = new SnapshotRenderView(capture, baseWorld, entry.getIntKey());
            tessellateSectionFrame(sPos, entry.getIntKey(), entry.getValue(), renderView, cache, meshes::add);
            overwrittenBlocks.addAll(entry.getValue());
        }

        var baseRenderView = SectionColumnRenderRegion.build(capture.getCopiedBaseWorld(), sPos.chunk(), baseWorld);

        if (!overwrittenBlocks.isEmpty()) {
            tessellateSectionFrame(sPos, 0, overwrittenBlocks, baseRenderView, cache, meshes::add);
        }

        BlockPos origin = sPos.origin();
        Iterable<BlockPos> staticBlocks = Iterables.filter(
                BlockPos.betweenClosed(origin, origin.offset(15, 15, 15)),
                p -> !overwrittenBlocks.contains(p)
        );

        Obj baseMesh = tessellator.compileBlocks(staticBlocks, baseRenderView, origin);
        if (baseMesh.getNumFaces() > 0) {
            meshes.add(new WorldMesh(baseMesh));
        }

        if (mergeDoubleVertices) {
            meshes.replaceAll(m -> new WorldMesh(MeshMergeVerts.mergeByDistance(
                    m.obj(), .001f, true, 0f), m.meta()));
        }
        return meshes;
    }

    public void startBase() {
        buildOverrideCache();
        taskManager.start();
    }

    public CompletableFuture<Map<SectionPos, Obj>> finishBase() {
        return taskManager.finish().whenComplete((res, ex) -> {
            int tasks = taskManager.getCanceledTasks();
            if (tasks > 0) {
                LOGGER.warn("Computed {} redundant section meshes.", tasks);
            }
        });
    }

    public void registerDefaultOverrides() {
        registerBlockOverride(Blocks.GRASS_BLOCK, ExportModels.GRASS_BLOCK_KEY, null, Int2ObjectMaps.singleton(5, GRASS_MAT));
    }

    public void registerBlockOverride(Block block, ExtraModelKey<BlockStateModel> modelKey, @Nullable String material,
                                      @Nullable Int2ObjectMap<String> faceMats) {
        LOGGER.info("Registering model override for {}: {}", block, modelKey);
        Supplier<BlockModelOverride> supplier = () -> {
            BlockStateModel model = Minecraft.getInstance().getModelManager().getModel(modelKey);
            if (model == null) {
                LOGGER.warn("Export model {} was not baked; falling back to vanilla model.", modelKey);
                return null;
            }
            return new BlockModelOverride(model, material, faceMats);
        };
        for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            modelOverrides.put(state, supplier);
        }
    }

    private void buildOverrideCache() {
        var builder = ImmutableMap.<BlockState, BlockModelOverride>builder();
        for (var entry : modelOverrides.entrySet()) {
            var model = entry.getValue().get();
            if (model != null)
                builder.put(entry.getKey(), model);
        }
        modelOverrideCache = builder.build();
        quadConsumerCache.clear();
    }

    private class OverrideBlockStateModelSupplier implements BlockStateModelSupplier {
        private final BlockModelShaper base;

        private OverrideBlockStateModelSupplier(BlockModelShaper base) {
            this.base = base;
        }

        @Override
        public BlockStateModel get(BlockState blockState) {
            BlockModelOverride override = modelOverrideCache != null ? modelOverrideCache.get(blockState) : null;
            return override != null ? override.model() : base.getBlockModel(blockState);
        }

        @Override
        public BlockStateModel missingModel() {
            return Minecraft.getInstance().getModelManager().getMissingBlockStateModel();
        }
    }

    private class ExportBlockColors extends BlockColors {
        private final BlockColors base;

        private ExportBlockColors(BlockColors base) {
            this.base = base;
        }

        @Override
        public int getColor(BlockState state, @Nullable BlockAndTintGetter level, @Nullable BlockPos pos, int tintIndex) {
            BlockModelOverride override = modelOverrideCache != null ? modelOverrideCache.get(state) : null;
            if (override != null && override.faceMats() != null && override.faceMats().containsKey(tintIndex)) {
                return base.getColor(state, level, pos, 0);
            }
            return base.getColor(state, level, pos, tintIndex);
        }
    }
}
