package com.igrium.worldexport.mesh.tessellate;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import org.jetbrains.annotations.Nullable;

public record BlockModelOverride(BlockStateModel model, @Nullable String material,
                                 @Nullable Int2ObjectMap<String> faceMats) {
}
