package com.igrium.worldexport.blockentity.model_adapters;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.blockentity.ModelBlockModelAdapter;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.mixin.AccessorShulkerBoxRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.ShulkerBoxRenderer;
import net.minecraft.client.renderer.blockentity.ShulkerBoxRenderer.ShulkerBoxModel;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.resources.model.Material;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public class ShulkerBoxModelAdapter extends ModelBlockModelAdapter<ShulkerBoxBlockEntity, ShulkerBoxModel> {

    public static ShulkerBoxModelAdapter fromRenderer(BlockEntityRenderer<?> renderer) {
        return new ShulkerBoxModelAdapter((ShulkerBoxRenderer) renderer);
    }

    public ShulkerBoxModelAdapter(BlockEntityRenderer<? super ShulkerBoxBlockEntity> renderer) {
        super(renderer);
    }

    @Override
    protected ShulkerBoxModel getModel(ShulkerBoxBlockEntity blockEntity) {
        return ((AccessorShulkerBoxRenderer) getRenderer()).getModel();
    }

    @Override
    protected void setupTransforms(ShulkerBoxBlockEntity blockEntity, CapturedEntity capture, Vec3 offset, int tick) {
        BlockState state = blockEntity.getBlockState();
        Direction dir = state.hasProperty(ShulkerBoxBlock.FACING) ? state.getValue(ShulkerBoxBlock.FACING) : Direction.UP;

        PoseStack stack = new PoseStack();
        stack.translate(0.5f, 0.5f, 0.5f);
        stack.scale(0.9995f, 0.9995f, 0.9995f);
        stack.mulPose(dir.getRotation());
        stack.scale(1.0f, -1.0f, -1.0f);
        stack.translate(0.0f, -1.0f, 0.0f);
        Matrix4f transform = stack.last().pose();

        Vector3f pos = Vec3.atLowerCornerOf(blockEntity.getBlockPos()).add(offset).toVector3f()
                .add(transform.getTranslation(new Vector3f()));
        Quaternionf rot = transform.getNormalizedRotation(new Quaternionf());

        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS_ROT, pos, rot, null);
    }

    @Override
    protected void setupAnim(ShulkerBoxModel model, ShulkerBoxBlockEntity blockEntity) {
        model.animate(blockEntity.getProgress(1.0f));
    }

    @Override
    protected ResourceLocation getTexture(ShulkerBoxBlockEntity blockEntity) {
        DyeColor color = blockEntity.getColor();
        Material mat = color == null ? Sheets.DEFAULT_SHULKER_TEXTURE_LOCATION : Sheets.getShulkerBoxMaterial(color);
        return SpriteSource.TEXTURE_ID_CONVERTER.idToFile(mat.texture());
    }
}
