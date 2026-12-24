package com.igrium.worldexport.mesh;

import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.ModelEvent;

public class ExportModels {
    public static final ResourceLocation GRASS_BLOCK = ResourceLocation.parse("worldexport:block/export_grass_block");

    public static void onRegisterAdditionalModels(ModelEvent.RegisterAdditional event) {
        event.register(ModelResourceLocation.standalone(GRASS_BLOCK));
    }
}
