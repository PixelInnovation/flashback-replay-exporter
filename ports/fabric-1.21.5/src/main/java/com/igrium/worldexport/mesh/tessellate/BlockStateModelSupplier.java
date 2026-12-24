package com.igrium.worldexport.mesh.tessellate;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.world.level.block.state.BlockState;

public interface BlockStateModelSupplier {
    BlockStateModel get(BlockState blockState);
    BlockStateModel missingModel();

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
    public BlockStateModel get(BlockState blockState) {
        return base.getBlockModel(blockState);
    }

    @Override
    public BlockStateModel missingModel() {
        return Minecraft.getInstance().getModelManager().getMissingBlockStateModel();
    }
}
