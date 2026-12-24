package com.igrium.worldexport.mixin;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(ItemStackRenderState.LayerRenderState.class)
public interface AccessorLayerRenderState {
    @Accessor("quads")
    List<BakedQuad> getQuads();

    @Accessor("transform")
    ItemTransform getTransform();

    @Accessor("foilType")
    ItemStackRenderState.FoilType getFoilType();

    @Accessor("tintLayers")
    int[] getTintLayers();
}
