package com.igrium.worldexport.blockentity;

import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.replay.MaterialHolder;
import lombok.Getter;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

public abstract class BlockModelAdapter<T extends BlockEntity> {
    @Getter
    private final BlockEntityRenderer<? super T> renderer;

    public BlockModelAdapter(BlockEntityRenderer<? super T> renderer) {
        this.renderer = renderer;
    }

    public abstract void capture(T blockEntity, CapturedEntity capture,
                                 MaterialHolder materials, Vec3 offset, int tick);
}
