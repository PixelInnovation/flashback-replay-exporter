package com.igrium.worldexport.blockentity.model_adapters;

import com.igrium.worldexport.blockentity.ModelBlockModelAdapter;
import com.igrium.worldexport.mixin.AccessorBellRenderer;
import net.minecraft.client.model.BellModel;
import net.minecraft.client.renderer.blockentity.BellRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

public class BellModelAdapter extends ModelBlockModelAdapter<BellBlockEntity, BellModel> {

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T extends BlockEntity> BellModelAdapter fromRenderer(BlockEntityRenderer<? super T> renderer) {
        return new BellModelAdapter((BlockEntityRenderer) renderer);
    }

    public BellModelAdapter(BlockEntityRenderer<? super BellBlockEntity> renderer) {
        super(renderer);
    }

    @Override
    protected BellModel getModel(BellBlockEntity blockEntity) {
        return ((AccessorBellRenderer) getRenderer()).getModel();
    }

    @Override
    protected void setupAnim(BellModel model, BellBlockEntity blockEntity) {
        model.setupAnim(blockEntity, 1.0f);
    }

    @Override
    protected ResourceLocation getTexture(BellBlockEntity blockEntity) {
        return SpriteSource.TEXTURE_ID_CONVERTER.idToFile(BellRenderer.BELL_RESOURCE_LOCATION.texture());
    }
}
