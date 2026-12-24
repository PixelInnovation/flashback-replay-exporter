package com.igrium.worldexport.mesh.tessellate;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.level.block.state.BlockState;

public interface BlockStateModelSupplier {
    BakedModel get(BlockState blockState);
    BakedModel missingModel();

    static BlockStateModelSupplier of(BlockModelShaper shaper) {
        return new DefaultBlockStateModelSupplier(shaper);
    }
}

class DefaultBlockStateModelSupplier implements BlockStateModelSupplier {
    private final BlockModelShaper base;

    DefaultBlockStateModelSupplier(BlockModelShaper base) {
        this.base = base;
    }

    @Override
    public BakedModel get(BlockState blockState) {
        return base.getBlockModel(blockState);
    }

    @Override
    public BakedModel missingModel() {
        return Minecraft.getInstance().getModelManager().getMissingModel();
    }
}
