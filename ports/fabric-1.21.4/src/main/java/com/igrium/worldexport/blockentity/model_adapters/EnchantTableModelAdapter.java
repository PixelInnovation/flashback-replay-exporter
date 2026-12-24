package com.igrium.worldexport.blockentity.model_adapters;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.blockentity.ModelBlockModelAdapter;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.mixin.AccessorEnchantTableRenderer;
import net.minecraft.client.model.BookModel;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.EnchantTableRenderer;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public class EnchantTableModelAdapter extends ModelBlockModelAdapter<EnchantingTableBlockEntity, BookModel> {

    public static EnchantTableModelAdapter fromRenderer(BlockEntityRenderer<?> renderer) {
        return new EnchantTableModelAdapter((EnchantTableRenderer) renderer);
    }

    public EnchantTableModelAdapter(BlockEntityRenderer<? super EnchantingTableBlockEntity> renderer) {
        super(renderer);
    }

    @Override
    protected void setupTransforms(EnchantingTableBlockEntity blockEntity, CapturedEntity capture, Vec3 offset, int tick) {
        float time = blockEntity.time + 1.0f;
        float yOffset = 0.1F + Mth.sin(time * 0.1F) * 0.01F;
        Vector3f pos = Vec3.atLowerCornerOf(blockEntity.getBlockPos()).add(offset).toVector3f()
                .add(0.5F, 0.75F + yOffset, 0.5F);

        float rotDiff = blockEntity.rot - blockEntity.oRot;
        while (rotDiff >= (float) Math.PI) rotDiff -= (float) (Math.PI * 2);
        while (rotDiff < -(float) Math.PI) rotDiff += (float) (Math.PI * 2);
        float yRot = blockEntity.oRot + rotDiff;
        Quaternionf rot = new Quaternionf().rotateY(-yRot).rotateZ(Mth.DEG_TO_RAD * 80.0F);

        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS_ROT, pos, rot, null);
    }

    @Override
    protected BookModel getModel(EnchantingTableBlockEntity blockEntity) {
        return ((AccessorEnchantTableRenderer) getRenderer()).getBookModel();
    }

    @Override
    protected void setupAnim(BookModel model, EnchantingTableBlockEntity blockEntity) {
        float time = blockEntity.time + 1.0f;
        float flip = Mth.lerp(1.0f, blockEntity.oFlip, blockEntity.flip);
        float open = Mth.lerp(1.0f, blockEntity.oOpen, blockEntity.open);
        float ff1 = Mth.frac(flip + 0.25F) * 1.6F - 0.3F;
        float ff2 = Mth.frac(flip + 0.75F) * 1.6F - 0.3F;
        model.setupAnim(time, Mth.clamp(ff1, 0.0F, 1.0F), Mth.clamp(ff2, 0.0F, 1.0F), open);
    }

    @Override
    protected ResourceLocation getTexture(EnchantingTableBlockEntity blockEntity) {
        return SpriteSource.TEXTURE_ID_CONVERTER.idToFile(EnchantTableRenderer.BOOK_LOCATION.texture());
    }
}
