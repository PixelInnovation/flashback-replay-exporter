package com.igrium.worldexport.mixin;

import com.igrium.worldexport.mixin_helper.SpriteAnimMetaProvider;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceMetadata;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SpriteContents.class)
public class MixinSpriteContents implements SpriteAnimMetaProvider {

    @Unique
    private @Nullable AnimationMetadataSection animationMetadataSection;

    @Inject(method = "<init>(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/resources/metadata/animation/FrameSize;Lcom/mojang/blaze3d/platform/NativeImage;Lnet/minecraft/server/packs/resources/ResourceMetadata;)V",
            at = @At("RETURN"))
    void onInit(final ResourceLocation name,
                final FrameSize frameSize,
                final NativeImage image,
                final ResourceMetadata metadata,
                CallbackInfo ci) {
        this.animationMetadataSection = metadata.getSection(AnimationMetadataSection.SERIALIZER).orElse(null);
    }

    @Override
    public @Nullable AnimationMetadataSection worldexport$getAnimData() {
        return this.animationMetadataSection;
    }
}
