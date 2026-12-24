package com.igrium.worldexport.tex;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.lwjgl.opengl.GL11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CompletableFuture;

public class TextureExtractor {

    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/TextureExtractor");

    public static CompletableFuture<ManagedNativeImage> pullTextureAsync(AbstractTexture texture) {
        if (!RenderSystem.isOnRenderThread()) {
            return CompletableFuture.supplyAsync(() -> pullTextureAsync(texture), Minecraft.getInstance()).thenCompose(f -> f);
        }
        if (texture instanceof DynamicTexture dynamicTexture && dynamicTexture.getPixels() != null) {
            return CompletableFuture.completedFuture(ManagedNativeImage.copyOf(dynamicTexture.getPixels()));
        }
        return CompletableFuture.completedFuture(downloadGlTexture(texture));
    }

    private static AbstractTexture getTexture(ResourceLocation texID) {
        return Minecraft.getInstance().getTextureManager().getTexture(texID);
    }

    public static ManagedNativeImage pullTexture(ResourceLocation texID) {
        LOGGER.info("Fetching texture: {}", texID);
        AbstractTexture texture = getTexture(texID);
        if (texture instanceof DynamicTexture dynamicTexture && dynamicTexture.getPixels() != null) {
            return ManagedNativeImage.copyOf(dynamicTexture.getPixels());
        }
        try {
            return ManagedNativeImage.of(loadTextureFromResources(texID));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static CompletableFuture<ManagedNativeImage> pullTextureAsync(ResourceLocation texID) {
        LOGGER.info("Fetching texture: {}", texID);
        if (!RenderSystem.isOnRenderThread()) {
            return CompletableFuture.supplyAsync(() -> pullTextureAsync(texID), Minecraft.getInstance())
                    .thenCompose(f -> f);
        }
        AbstractTexture texture = getTexture(texID);
        if (texture instanceof DynamicTexture dynamicTexture && dynamicTexture.getPixels() != null) {
            return CompletableFuture.completedFuture(ManagedNativeImage.copyOf(dynamicTexture.getPixels()));
        }
        String path = texID.getPath();
        if (texture != null && (path.startsWith("skins/") || path.startsWith("capes/") || path.startsWith("elytras/"))) {
            return CompletableFuture.completedFuture(downloadGlTexture(texture));
        }
        return loadTextureFromResourcesAsync(texID).thenApply(ManagedNativeImage::of);
    }

    private static NativeImage loadTextureFromResources(ResourceLocation texID) throws IOException {
        var res = Minecraft.getInstance().getResourceManager().getResourceOrThrow(texID);
        try (InputStream is = res.open()) {
            return NativeImage.read(is);
        }
    }

    private static CompletableFuture<NativeImage> loadTextureFromResourcesAsync(ResourceLocation texID) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return loadTextureFromResources(texID);
            } catch (IOException e) {
                throw ExceptionUtils.asRuntimeException(e);
            }
        }, Util.ioPool());
    }

    public static TextureAtlas getAtlasTexture(ResourceLocation atlasID) {
        if (TextureAtlas.LOCATION_PARTICLES.equals(atlasID)) {
            AbstractTexture tex = Minecraft.getInstance().getTextureManager().getTexture(atlasID);
            if (tex instanceof TextureAtlas atlas) {
                return atlas;
            }
        }
        return Minecraft.getInstance().getModelManager().getAtlas(atlasID);
    }

    public static CompletableFuture<ManagedNativeImage> pullAtlasTextureAsync(ResourceLocation atlasID) {
        return pullTextureAsync(getAtlasTexture(atlasID));
    }

    private static ManagedNativeImage downloadGlTexture(AbstractTexture texture) {
        texture.bind();
        int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        NativeImage image = new NativeImage(Math.max(1, width), Math.max(1, height), false);
        image.downloadTexture(0, false);
        return ManagedNativeImage.of(image);
    }
}
