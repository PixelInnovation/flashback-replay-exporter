package com.igrium.worldexport.mesh.tessellate;

import com.igrium.worldexport.mesh.vertex.ColoredVertex;
import com.igrium.worldexport.mesh.vertex.ObjVertexConsumer;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import lombok.Builder;
import lombok.NonNull;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.ReportedException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

@Builder
public class BlockTessellator {
    public interface QuadConsumerFactory {
        QuadConsumer forState(Obj obj, BlockState state);
    }

    public interface QuadConsumer {
        void accept(Obj obj, float x, float y, float z, BakedQuad quad, int color);
    }

    public static void addQuad(Obj obj, float x, float y, float z, BakedQuad quad, int color) {
        int n = obj.getNumVertices();
        Vector3f rgb = unpackColor(color, new Vector3f());
        int[] verts = quad.vertices();
        for (int idx = 0; idx < 4; idx++) {
            int base = idx * 8;
            Vector3f pos = new Vector3f(
                    Float.intBitsToFloat(verts[base]) + x,
                    Float.intBitsToFloat(verts[base + 1]) + y,
                    Float.intBitsToFloat(verts[base + 2]) + z
            );
            obj.addVertex(new ColoredVertex(pos, new Vector3f(rgb)));
            float u = Float.intBitsToFloat(verts[base + 4]);
            float v = Float.intBitsToFloat(verts[base + 5]);
            obj.addTexCoord(u, 1 - v);
        }
        obj.addFaceWithTexCoords(n, n + 1, n + 2, n + 3);
    }

    public static void addQuad(Obj obj, float x, float y, float z, BakedQuad quad, int color,
                               float u0, float v0,
                               float u1, float v1,
                               float u2, float v2,
                               float u3, float v3) {
        int n = obj.getNumVertices();
        Vector3f rgb = unpackColor(color, new Vector3f());
        int[] verts = quad.vertices();
        for (int idx = 0; idx < 4; idx++) {
            int base = idx * 8;
            Vector3f pos = new Vector3f(
                    Float.intBitsToFloat(verts[base]) + x,
                    Float.intBitsToFloat(verts[base + 1]) + y,
                    Float.intBitsToFloat(verts[base + 2]) + z
            );
            obj.addVertex(new ColoredVertex(pos, new Vector3f(rgb)));

            float u = switch (idx) {
                case 0 -> u0;
                case 1 -> u1;
                case 2 -> u2;
                case 3 -> u3;
                default -> throw new IllegalStateException("Unexpected value: " + idx);
            };
            float v = switch (idx) {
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
    private final @NonNull BlockColors blockColors;
    private final @NonNull Function<FluidState, String> fluidMatFactory;
    private final @NonNull QuadConsumerFactory quadConsumerFactory;

    @Builder.Default
    private final boolean splitBlocks = true;

    public Obj compileSection(SectionPos sectionPos, BlockAndTintGetter region) {
        BlockPos minPos = sectionPos.origin();
        BlockPos maxPos = minPos.offset(15, 15, 15);
        return compileBlocks(BlockPos.betweenClosed(minPos, maxPos), region, minPos);
    }

    public Obj compileBlocks(Iterable<BlockPos> blocks, BlockAndTintGetter region, BlockPos origin) {
        Obj obj = Objs.create();
        ObjVertexConsumer objConsumer = new ObjVertexConsumer(obj);
        RandomSource random = RandomSource.create();
        List<BlockModelPart> parts = new ArrayList<>();
        BlockPos.MutableBlockPos neighborPos = new BlockPos.MutableBlockPos();
        var blockRenderer = Minecraft.getInstance().getBlockRenderer();

        for (BlockPos pos : blocks) {
            BlockState blockState = region.getBlockState(pos);
            if (blockState.isAir()) continue;

            try {
                FluidState fluidState = blockState.getFluidState();
                if (!fluidState.isEmpty()) {
                    String fluidMat = fluidMatFactory.apply(fluidState);
                    obj.setActiveMaterialGroupName(fluidMat);
                    if (splitBlocks) {
                        ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluidState.getType());
                        obj.setActiveGroupNames(Collections.singletonList("fluid." + id));
                    }
                    blockRenderer.renderLiquid(pos, region, objConsumer, blockState, fluidState);
                    objConsumer.pushFace();
                }

                if (blockState.getRenderShape() == RenderShape.MODEL) {
                    if (splitBlocks) {
                        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(blockState.getBlock());
                        obj.setActiveGroupNames(Collections.singletonList(id.toString()));
                    }
                    QuadConsumer quadConsumer = quadConsumerFactory.forState(obj, blockState);
                    BlockStateModel model = blockModelSet.get(blockState);
                    random.setSeed(blockState.getSeed(pos));
                    parts.clear();
                    model.collectParts(random, parts);

                    float rx = pos.getX() - origin.getX();
                    float ry = pos.getY() - origin.getY();
                    float rz = pos.getZ() - origin.getZ();

                    for (BlockModelPart part : parts) {
                        for (Direction dir : Direction.values()) {
                            neighborPos.setWithOffset(pos, dir);
                            if (!Block.shouldRenderFace(blockState, region.getBlockState(neighborPos), dir)) {
                                continue;
                            }
                            for (BakedQuad quad : part.getQuads(dir)) {
                                int color = quad.isTinted()
                                        ? blockColors.getColor(blockState, region, pos, quad.tintIndex())
                                        : 0xFFFFFF;
                                quadConsumer.accept(obj, rx, ry, rz, quad, color);
                            }
                        }
                        for (BakedQuad quad : part.getQuads(null)) {
                            int color = quad.isTinted()
                                    ? blockColors.getColor(blockState, region, pos, quad.tintIndex())
                                    : 0xFFFFFF;
                            quadConsumer.accept(obj, rx, ry, rz, quad, color);
                        }
                    }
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
