package com.igrium.worldexport.world;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.Registry;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * A simplified, vertical column of chunk sections without all the overhead of a world chunk.
 */
public class SimpleSectionColumn implements LevelHeightAccessor {
    /**
     * The section y coordinate of the bottom-most section.
     */
    private final int lowerSectionY;

    /**
     * All the sections in this column, in order.
     */
    private final LevelChunkSection[] sections;

    public SimpleSectionColumn(int lowerSectionY, int numSections, Registry<Biome> biomeRegistry) {
        this(lowerSectionY, numSections);
        for (int i = 0; i < sections.length; i++) {
            sections[i] = new LevelChunkSection(biomeRegistry);
        }
    }

    private SimpleSectionColumn(int lowerSectionY, int numSections) {
        this.lowerSectionY = lowerSectionY;

        sections = new LevelChunkSection[numSections];
    }

    /**
     * Get the section at a given index.
     *
     * @param yIndex 0-based Y index to get.
     * @return A reference to the section.
     * @throws IndexOutOfBoundsException If the index is out of range for this column.
     */
    public LevelChunkSection getSection(int yIndex) throws IndexOutOfBoundsException {
        return sections[yIndex];
    }

    /**
     * Get the block at a specific coordinate (relative to the chunk)
     *
     * @param x Local X coord.
     * @param y Local Y coord.
     * @param z Local Z coord.
     * @return The block.
     * @throws IndexOutOfBoundsException If the supplied coordinates are out of range.
     */
    public BlockState getBlockState(int x, int y, int z) throws IndexOutOfBoundsException {
        // Stone is default instead of air to trigger occlusion culling
        if (x < 0 || x >= 16) {
            return Blocks.STONE.defaultBlockState();
        }
        if (z < 0 || z >= 16) {
            return Blocks.STONE.defaultBlockState();
        }
        int yIndex = getSectionIndexFromSectionY(SectionPos.blockToSectionCoord(y));
        if (yIndex < 0 || yIndex >= sections.length)
            return Blocks.STONE.defaultBlockState();

        int localY = SectionPos.sectionRelative(y);
        return sections[yIndex].getBlockState(x, localY, z);
    }

    /**
     * Get the biome at a specific coordinate (relative to the chunk)
     *
     * @param x Local X coord.
     * @param y Local Y coord.
     * @param z Local Z coord.
     * @return The block.
     * @throws IndexOutOfBoundsException If the supplied coordinates are out of range.
     */
    public Holder<Biome> getBiome(int x, int y, int z) throws IndexOutOfBoundsException {
        if (x < 0 || x >= 16) {
            throw new IndexOutOfBoundsException("X position " + x + " out of bounds for chunk.");
        }
        if (z < 0 || z >= 16) {
            throw new IndexOutOfBoundsException("Z position " + z + " out of bounds for chunk.");
        }
        int localY = SectionPos.sectionRelative(y);
        return getSection(getSectionIndex(y)).getNoiseBiome(x, localY, z);
    }

    @Override
    public int getHeight() {
        return sections.length * 16;
    }

    @Override
    public int getMinBuildHeight() {
        return lowerSectionY * 16;
    }

    @Override
    public int getSectionsCount() {
        return sections.length;
    }

    @Override
    public int getMinSection() {
        return lowerSectionY;
    }

    @Override
    public int getMaxSection() {
        return lowerSectionY + sections.length;
    }

    private static LevelChunkSection copySection(LevelChunkSection s) {
        return new LevelChunkSection(s.getStates().copy(), s.getBiomes().recreate());
    }

    public SimpleSectionColumn copy() {
        SimpleSectionColumn col = new SimpleSectionColumn(lowerSectionY, sections.length);
        for (int i = 0; i < sections.length; i++) {
            col.sections[i] = copySection(this.sections[i]);
        }
        return col;
    }

    public static SimpleSectionColumn fromChunk(ChunkAccess chunk) {
        SimpleSectionColumn col = new SimpleSectionColumn(chunk.getMinSection(), chunk.getSectionsCount());
        for (int i = 0; i < col.sections.length; i++) {
            assert chunk.getSection(i) != null;
            col.sections[i] = copySection(chunk.getSection(i));
        }
        return col;
    }

    public static SimpleSectionColumn fromChunk(ChunkAccess chunk, int lowerSectionY, int height,
                                                Registry<Biome> biomeRegistry) {
        SimpleSectionColumn col = new SimpleSectionColumn(lowerSectionY, height);

        for (int i = 0; i < height; i++) {
            int sectionY = lowerSectionY + i;
            int chunkSectionIndex = chunk.getSectionIndexFromSectionY(sectionY);

            if (chunkSectionIndex >= 0 && chunkSectionIndex < chunk.getSectionsCount()) {
                LevelChunkSection section = chunk.getSection(chunkSectionIndex);
                col.sections[i] = section != null ? copySection(section) : new LevelChunkSection(biomeRegistry);
            } else {
                col.sections[i] = new LevelChunkSection(biomeRegistry);
            }
        }

        return col;
    }

}
