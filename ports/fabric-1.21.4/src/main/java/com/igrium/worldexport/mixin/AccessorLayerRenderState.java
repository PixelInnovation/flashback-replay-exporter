package com.igrium.worldexport.mixin;

import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.BakedModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ItemStackRenderState.LayerRenderState.class)
public interface AccessorLayerRenderState {
    @Accessor("model")
    BakedModel getModel();

    @Invoker("transform")
    ItemTransform invokeTransform();

    @Accessor("foilType")
    ItemStackRenderState.FoilType getFoilType();

    @Accessor("tintLayers")
    int[] getTintLayers();
}
