package com.igrium.worldexport.mesh.tessellate;

import com.igrium.worldexport.mesh.vertex.ColoredVertex;
import com.igrium.worldexport.mesh.vertex.ObjVertexConsumer;
import com.mojang.blaze3d.vertex.QuadInstance;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import lombok.Builder;
import lombok.NonNull;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.ReportedException;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.*;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.apache.commons.lang3.mutable.Mutable;
import org.apache.commons.lang3.mutable.MutableObject;
import org.joml.Vector3f;

import java.util.Collections;
import java.util.function.Function;

@Builder
public class BlockTessellator {
    public interface QuadConsumerFactory {
        /**
         * Called once per block to do per-block operations (override checking, etc.)
         * @param state Block being tessellated
         * @return Quad consumer for that block.
         */
        QuadConsumer forState(Obj obj, BlockState state);
    }

    public interface QuadConsumer {
        void accept(Obj obj, float x, float y, float z, BakedQuad quad, QuadInstance instance);
    }

    /**
     * Write a baked quad into an obj, applying the position offset and vertex colors.
     *
     * @param obj      Obj to write into.
     * @param x        Block X, relative to the obj origin.
     * @param y        Block Y, relative to the obj origin.
     * @param z        Block Z, relative to the obj origin.
     * @param quad     Quad to write.
     * @param instance Quad instance holding the baked vertex colors.
     */
    public static void addQuad(Obj obj, float x, float y, float z, BakedQuad quad, QuadInstance instance) {
        int n = obj.getNumVertices();
        for (int idx = 0; idx < 4; idx++) {
            // Quad positions are model-local
            var pos = quad.position(idx).add(x, y, z, new Vector3f());
            obj.addVertex(new ColoredVertex(pos, unpackColor(instance.getColor(idx), new Vector3f())));

            long packedUv = quad.packedUV(idx);
            obj.addTexCoord(UVPair.unpackU(packedUv), 1 - UVPair.unpackV(packedUv));
        }
        obj.addFaceWithTexCoords(n, n + 1, n + 2, n + 3);
    }

    // So much variable bloat because this is called for every quad and Java doesn't have structs lol
    public static void addQuad(Obj obj, float x, float y, float z, BakedQuad quad, QuadInstance instance,
                               float u0, float v0,
                               float u1, float v1,
                               float u2, float v2,
                               float u3, float v3) {
        int n = obj.getNumVertices();
        for (int idx = 0; idx < 4; idx++) {
            // Quad positions are model-local
            var pos = quad.position(idx).add(x, y, z, new Vector3f());
            obj.addVertex(new ColoredVertex(pos, unpackColor(instance.getColor(idx), new Vector3f())));

            float u = switch(idx) {
                case 0 -> u0;
                case 1 -> u1;
                case 2 -> u2;
                case 3 -> u3;
                default -> throw new IllegalStateException("Unexpected value: " + idx);
            };

            float v = switch(idx) {
                case 0 -> v0;
                case 1 -> v1;
                case 2 -> v2;
                case 3 -> v3;
                default -> throw new IllegalStateException("Unexpected value: " + idx);
            };
            obj.addTexCoord(u, 1 - v);
        }
        obj.addFaceWithTexCoords(n, n + 1, n + 2, n + 3);
    }

    private static Vector3f unpackColor(int color, Vector3f dest) {
        dest.x = (color >> 16 & 0xFF) / 255f;
        dest.y = (color >> 8 & 0xFF) / 255f;
        dest.z = (color & 0xFF) / 255f;
        return dest;
    }

    private final @NonNull BlockStateModelSupplier blockModelSet;
    private final @NonNull FluidStateModelSet fluidModelSet;
    private final @NonNull BlockColors blockColors;

    private final @NonNull Function<FluidState, String> fluidMatFactory;
    private final @NonNull QuadConsumerFactory quadConsumerFactory;

    private final boolean spritesheets;

    @Builder.Default
    private final boolean splitBlocks = true;

    /**
     * Tessellate a world section into an obj
     *
     * @param sectionPos Section pos to tessellate
     * @param region     RenderSectionRegion to use
     * @return The tessellated obj, relative to the section root
     */
    public Obj compileSection(SectionPos sectionPos, BlockAndTintGetter region) {
        BlockPos minPos = sectionPos.origin();
        BlockPos maxPos = minPos.offset(15, 15, 15);

        return compileBlocks(BlockPos.betweenClosed(minPos, maxPos), region, minPos);
    }

    /**
     * Tessellate an arbitrary collection of blocks into an obj.
     *
     * @param blocks Blocks to tessellate. Does not affect culling.
     * @param region RenderSectionRegion to use
     * @param origin Position the resulting geometry is relative to
     * @return The tessellated obj, relative to <code>origin</code>
     * @implNote {@link FluidRenderer} computes its vertex positions section-locally, so every block passed in
     * must belong to the section starting at <code>origin</code>. Blocks outside it will have their fluid
     * geometry placed incorrectly.
     */
    public Obj compileBlocks(Iterable<BlockPos> blocks, BlockAndTintGetter region, BlockPos origin) {
        VisGraph visGraph = new VisGraph();
        BlockModelLighter.enableCaching();

        ModelBlockRenderer blockRenderer = new ModelBlockRenderer(false, true, blockColors);
        FluidRenderer fluidRenderer = new FluidRenderer(fluidModelSet);

        Obj obj = Objs.create();
        final Mutable<QuadConsumer> curQuadConsumer = new MutableObject<>();

        BlockQuadOutput perFaceQuadOutput = (x, y, z, quad, instance) -> {
            curQuadConsumer.get().accept(obj, x, y, z, quad, instance);
        };

        final Mutable<FluidState> curFluidState = new MutableObject<>();
        final Mutable<String> curFluidMat = new MutableObject<>();
        ObjVertexConsumer objConsumer = new ObjVertexConsumer(obj);
        FluidRenderer.Output fluidOutput = _ -> new com.mojang.blaze3d.vertex.VertexConsumer() {
            private final float[] vx = new float[4];
            private final float[] vy = new float[4];
            private final float[] vz = new float[4];
            private final float[] vu = new float[4];
            private final float[] vv = new float[4];
            private final float[] vr = new float[4];
            private final float[] vg = new float[4];
            private final float[] vb = new float[4];
            private int count = 0;

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float fx, float fy, float fz) {
                vx[count] = fx;
                vy[count] = fy;
                vz[count] = fz;
                vr[count] = 1f;
                vg[count] = 1f;
                vb[count] = 1f;
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setColor(int r, int g, int b, int a) {
                vr[count] = r / 255f;
                vg[count] = g / 255f;
                vb[count] = b / 255f;
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setColor(int argb) {
                return setColor((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u, float v) {
                vu[count] = u;
                vv[count] = v;
                count++;
                if (count == 4) {
                    emitFluidQuad();
                    count = 0;
                }
                return this;
            }

            private void emitFluidQuad() {
                FluidState fs = curFluidState.get();
                if (spritesheets && fs != null) {
                    FluidModel fm = fluidModelSet.get(fs);
                    if (fm != null) {
                        var stillSprite = fm.stillMaterial().sprite();
                        var flowSprite = fm.flowingMaterial().sprite();
                        var matched = matchSprite(stillSprite, flowSprite);
                        if (matched != null && matched.isAnimated()) {
                            String matName = com.igrium.worldexport.mesh.WorldMesher.registerAnimatedSprite(matched);
                            obj.setActiveMaterialGroupName(matName);
                            int numFrames = Math.max(1, matched.contents().getUniqueFrames().size());
                            float uvSize = 1.0f / numFrames;
                            float su0 = matched.getU0();
                            float sv0 = matched.getV0();
                            float sw = Math.max(1e-6f, matched.getU1() - su0);
                            float sh = Math.max(1e-6f, matched.getV1() - sv0);
                            int base = obj.getNumVertices();
                            for (int i = 0; i < 4; i++) {
                                obj.addVertex(new ColoredVertex(new Vector3f(vx[i], vy[i], vz[i]), new Vector3f(vr[i], vg[i], vb[i])));
                                float u = (vu[i] - su0) / sw;
                                float v = (vv[i] - sv0) / sh * uvSize;
                                obj.addTexCoord(u, 1.0f - v);
                            }
                            obj.addFaceWithTexCoords(base, base + 1, base + 2, base + 3);
                            return;
                        }
                    }
                }
                obj.setActiveMaterialGroupName(curFluidMat.get());
                for (int i = 0; i < 4; i++) {
                    objConsumer.addVertex(vx[i], vy[i], vz[i])
                            .setColor(vr[i], vg[i], vb[i], 1.0f)
                            .setUv(vu[i], vv[i]);
                }
                objConsumer.pushFace();
            }

            private net.minecraft.client.renderer.texture.TextureAtlasSprite matchSprite(
                    net.minecraft.client.renderer.texture.TextureAtlasSprite a,
                    net.minecraft.client.renderer.texture.TextureAtlasSprite b) {
                if (a != null && insideSprite(a, vu[0], vv[0])) return a;
                if (b != null && insideSprite(b, vu[0], vv[0])) return b;
                return a;
            }

            private boolean insideSprite(net.minecraft.client.renderer.texture.TextureAtlasSprite s, float u, float v) {
                float eps = 1e-4f;
                return u >= s.getU0() - eps && u <= s.getU1() + eps && v >= s.getV0() - eps && v <= s.getV1() + eps;
            }

            @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u, int v) { return this; }
            @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u, int v) { return this; }
            @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv3(float u, float v) { return this; }
            @Override public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float w) { return this; }
        };

        for (BlockPos pos : blocks) {
            BlockState blockState = region.getBlockState(pos);
            if (blockState.isAir()) continue;

            try {

                if (blockState.isSolidRender()) {
                    visGraph.setOpaque(pos);
                }

                if (blockState.hasBlockEntity()) {
                    // TODO: do we need to handle block entities here?
                }

                FluidState fluidState = blockState.getFluidState();
                if (!fluidState.isEmpty()) {
                    String fluidMat = fluidMatFactory.apply(fluidState);
                    curFluidState.setValue(fluidState);
                    curFluidMat.setValue(fluidMat);
                    obj.setActiveMaterialGroupName(fluidMat);
                    if (splitBlocks) {
                        Identifier id = BuiltInRegistries.FLUID.getKey(fluidState.getType());
                        obj.setActiveGroupNames(Collections.singletonList("fluid." + id));
                    }
                    fluidRenderer.tesselate(region, pos, fluidOutput, blockState, fluidState);
                }

                if (blockState.getRenderShape() == RenderShape.MODEL) {
                    if (splitBlocks) {
                        Identifier id = BuiltInRegistries.BLOCK.getKey(blockState.getBlock());
                        obj.setActiveGroupNames(Collections.singletonList(id.toString()));
                    }
                    curQuadConsumer.setValue(quadConsumerFactory.forState(obj, blockState));
                    blockRenderer.tesselateBlock(
                            perFaceQuadOutput,
                            pos.getX() - origin.getX(),
                            pos.getY() - origin.getY(),
                            pos.getZ() - origin.getZ(),
                            region, pos, blockState,
                            blockModelSet.get(blockState),
                            blockState.getSeed(pos)
                    );
                }

            } catch (Throwable t) {
                CrashReport report = CrashReport.forThrowable(t, "Tessellating block in replay export");
                CrashReportCategory category = report.addCategory("Block being tessellated");
                CrashReportCategory.populateBlockDetails(category, region, pos, blockState);
                throw new ReportedException(report);
            }
        }
        return obj;
    }


}
