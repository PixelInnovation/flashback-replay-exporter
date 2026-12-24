package com.igrium.worldexport.util;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import lombok.Getter;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;

/**
 * Top-down heightmap/map-color texture generator for interactive chunk bounds selection UIs.
 */
@Getter
public class WorldOverviewMap implements AutoCloseable {
    private static final int EMPTY_COLOR = ARGB.color(255, 40, 42, 48);

    private final int width;
    private final int height;
    private final ChunkPos origin;
    private final NativeImage pixels;
    private final TextureResources texture;

    private int lastHeight = 0;

    public WorldOverviewMap(int width, int height, ChunkPos origin) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.origin = origin;
        this.pixels = new NativeImage(this.width * 16, this.height * 16, true);
        this.texture = TextureResources.from2dImage(() -> "WorldExport/WorldOverviewMap", this.pixels);
    }

    public void updateTexture(Level world, int lowerDepth, int maxHeight) {
        RenderSystem.assertOnRenderThread();

        lastHeight = 0;
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < height; z++) {
                ChunkPos pos = new ChunkPos(x + origin.x(), z + origin.z());
                updateChunk(world, pos, lowerDepth, maxHeight);
            }
        }
        pixels.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), texture.texture());
    }

    private void updateChunk(Level world, ChunkPos chunkPos, int lowerDepth, int maxHeight) {
        int offsetX = chunkPos.x() - origin.x();
        int offsetZ = chunkPos.z() - origin.z();
        if (offsetX < 0 || offsetZ < 0 || offsetX >= width || offsetZ >= height) {
            return;
        }

        LevelChunk chunk = world.getChunk(chunkPos.x(), chunkPos.z());
        if (chunk.isEmpty()) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    pixels.setPixel(offsetX * 16 + x, offsetZ * 16 + z, EMPTY_COLOR);
                }
            }
            return;
        }

        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int imageX = offsetX * 16 + x;
                int imageY = offsetZ * 16 + z;
                int color = EMPTY_COLOR;

                int height = Math.min(chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z), maxHeight);
                mutable.set(x, height, z);
                if (height >= lowerDepth) {
                    BlockState blockState;
                    while ((blockState = chunk.getBlockState(mutable)).getMapColor(world, mutable) == MapColor.NONE
                            && height > lowerDepth) {
                        mutable.setY(--height);
                    }

                    int deltaHeight = height - lastHeight;
                    MapColor mapColor = blockState.getMapColor(world, mutable);
                    MapColor.Brightness brightness;
                    if (deltaHeight > 0) {
                        brightness = MapColor.Brightness.HIGH;
                    } else if (deltaHeight < 0) {
                        brightness = MapColor.Brightness.LOW;
                    } else {
                        brightness = MapColor.Brightness.NORMAL;
                    }

                    color = mapColor.calculateARGBColor(brightness);
                }

                pixels.setPixel(imageX, imageY, color);
                lastHeight = height;
            }
        }
    }

    @Override
    public void close() {
        texture.close();
        pixels.close();
    }
}
