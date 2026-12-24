package com.igrium.worldexport.mixin;

import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(RenderLayer.class)
public interface AccessorRenderLayer<T extends Entity> {
    @Invoker("getTextureLocation")
    ResourceLocation invokeGetTextureLocation(T entity);
}
