package com.igrium.worldexport.mesh.tessellate;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.client.resources.model.BakedModel;
import org.jetbrains.annotations.Nullable;

public record BlockModelOverride(BakedModel model, @Nullable String material,
                                 @Nullable Int2ObjectMap<String> faceMats) {
}
