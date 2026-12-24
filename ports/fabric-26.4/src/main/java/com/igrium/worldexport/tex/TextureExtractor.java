package com.igrium.worldexport.tex;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;

public class TextureExtractor {

    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/TextureExtractor");

    public static CompletableFuture<ManagedNativeImage> pullTextureAsync(TextureHandle texture) {
        if (!RenderSystem.isOnRenderThread()) {
            return CompletableFuture.supplyAsync(() -> pullTextureAsync(texture), Minecraft.getInstance()).thenCompose(f -> f);
        }
        return CompletableFuture.supplyAsync(() -> downloadTexture(texture.textureView().texture()),
                        TextureExtractor::onRenderThread)
                .thenCompose(f -> f);
    }

    private static TextureHandle getTexture(Identifier texID) {
        return Minecraft.getInstance().getTextureManager().getTexture(texID);
    }

    public static ManagedNativeImage pullTexture(Identifier texID) {
        LOGGER.info("Fetching texture: {}", texID);
        try {
            return ManagedNativeImage.of(loadTextureFromResources(texID));
        } catch (IOException e) {
            TextureHandle handle = getTexture(texID);
            if (handle != null && handle.textureView() != null) {
                return downloadTexture(handle.textureView().texture()).join();
            }
            throw new RuntimeException(e);
        }
    }

    public static CompletableFuture<ManagedNativeImage> pullTextureAsync(Identifier texID) {
        LOGGER.info("Fetching texture: {}", texID);
        if (!RenderSystem.isOnRenderThread()) {
            return CompletableFuture.supplyAsync(() -> pullTextureAsync(texID), Minecraft.getInstance())
                    .thenCompose(f -> f);
        }
        if (Minecraft.getInstance().getResourceManager().getResource(texID).isPresent()) {
            return loadTextureFromResourcesAsync(texID).thenApply(ManagedNativeImage::of);
        }
        TextureHandle handle = getTexture(texID);
        if (handle != null && handle.textureView() != null) {
            return downloadTexture(handle.textureView().texture());
        }
        return loadTextureFromResourcesAsync(texID).thenApply(ManagedNativeImage::of);
    }

    @SuppressWarnings("resource")
    private static NativeImage loadTextureFromResources(Identifier texID) throws IOException {
        return TextureContents.load(Minecraft.getInstance().getResourceManager(), texID).image();
    }

    private static CompletableFuture<NativeImage> loadTextureFromResourcesAsync(Identifier texID) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return loadTextureFromResources(texID);
            } catch (IOException e) {
                throw ExceptionUtils.asRuntimeException(e);
            }
        }, Util.ioPool());
    }

    public static TextureHandle getAtlasTexture(Identifier atlasID) {
        return Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(atlasID).getTexture();
    }

    public static CompletableFuture<ManagedNativeImage> pullAtlasTextureAsync(Identifier atlasID) {
        return pullTextureAsync(getAtlasTexture(atlasID));
    }

    private static CompletableFuture<ManagedNativeImage> downloadTexture(GpuTexture texture) {
        int width = texture.getWidth(0);
        int height = texture.getHeight(0);
        int blockSize = texture.getFormat().blockSize();

        GpuDevice device = RenderSystem.getDevice();
        GpuBuffer buffer = device.createBuffer(() -> "Texture readback buffer",
                GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, (long) width * height * blockSize);

        CompletableFuture<ManagedNativeImage> future = new CompletableFuture<>();
        device.createCommandEncoder().copyTextureToBuffer(texture, buffer, 0L, 0);
        RenderSystem.queueFencedTask(() -> {
            try (GpuBufferSlice.MappedView view = buffer.map(true, false)) {
                NativeImage image = new NativeImage(width, height, false);
                ByteBuffer data = view.data();
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        image.setPixelABGR(x, y, data.getInt((x + y * width) * blockSize));
                    }
                }
                future.complete(ManagedNativeImage.of(image));
            } catch (Exception e) {
                future.completeExceptionally(e);
            } finally {
                buffer.close();
            }
        });

        return future;
    }

    private static void onRenderThread(Runnable r) {
        if (RenderSystem.isOnRenderThread()) {
            r.run();
        } else {
            Minecraft.getInstance().execute(r);
        }
    }
}
