package com.igrium.worldexport.mesh;

import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.minecraft.resources.ResourceLocation;

public class ExportModels {
    public static final ResourceLocation GRASS_BLOCK = ResourceLocation.parse("worldexport:block/export_grass_block");

    public static void register() {
        ModelLoadingPlugin.register(ctx -> ctx.addModels(GRASS_BLOCK));
    }
}
