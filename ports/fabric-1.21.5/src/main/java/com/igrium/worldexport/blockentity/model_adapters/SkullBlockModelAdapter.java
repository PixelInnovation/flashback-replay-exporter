package com.igrium.worldexport.blockentity.model_adapters;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.blockentity.ModelBlockModelAdapter;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.mixin.AccessorSkullBlockRenderer;
import com.igrium.worldexport.replay.MaterialHolder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.SkullModelBase;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public class SkullBlockModelAdapter extends ModelBlockModelAdapter<SkullBlockEntity, SkullModelBase> {

    public static SkullBlockModelAdapter fromRenderer(BlockEntityRenderer<?> renderer) {
        return new SkullBlockModelAdapter((SkullBlockRenderer) renderer);
    }

    private @Nullable ResourceLocation currentTexture;

    public SkullBlockModelAdapter(BlockEntityRenderer<? super SkullBlockEntity> renderer) {
        super(renderer);
    }

    private static SkullBlock.Type getSkullType(SkullBlockEntity blockEntity) {
        if (blockEntity.getBlockState().getBlock() instanceof AbstractSkullBlock skull) {
            return skull.getType();
        }
        return SkullBlock.Types.SKELETON;
    }

    @Override
    public void capture(SkullBlockEntity blockEntity, CapturedEntity capture,
                        MaterialHolder materials, Vec3 offset, int tick) {
        currentTexture = resolveTexture(blockEntity);
        super.capture(blockEntity, capture, materials, offset, tick);
    }

    private ResourceLocation resolveTexture(SkullBlockEntity blockEntity) {
        SkullBlock.Type type = getSkullType(blockEntity);
        if (type == SkullBlock.Types.PLAYER) {
            ResolvableProfile profile = blockEntity.getOwnerProfile();
            if (profile != null) {
                return Minecraft.getInstance().getSkinManager().getInsecureSkin(profile.gameProfile()).texture();
            }
        }
        return AccessorSkullBlockRenderer.getSkinByType().get(type);
    }

    @Override
    protected void setupTransforms(SkullBlockEntity blockEntity, CapturedEntity capture, Vec3 offset, int tick) {
        BlockState blockState = blockEntity.getBlockState();
        boolean isWall = blockState.getBlock() instanceof WallSkullBlock;
        Direction dir = isWall ? blockState.getValue(WallSkullBlock.FACING) : null;

        PoseStack stack = new PoseStack();
        if (dir == null) {
            stack.translate(0.5f, 0.0f, 0.5f);
        } else {
            stack.translate(0.5f - dir.getStepX() * 0.25f, 0.25f, 0.5f - dir.getStepZ() * 0.25f);
        }
        stack.scale(-1.0f, -1.0f, 1.0f);
        Matrix4f transform = stack.last().pose();

        Vector3f pos = Vec3.atLowerCornerOf(blockEntity.getBlockPos()).add(offset).toVector3f()
                .add(transform.getTranslation(new Vector3f()));
        Quaternionf rot = transform.getNormalizedRotation(new Quaternionf());

        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS_ROT, pos, rot, null);
    }

    @Override
    protected SkullModelBase getModel(SkullBlockEntity blockEntity) {
        return ((AccessorSkullBlockRenderer) getRenderer()).getModelByType().apply(getSkullType(blockEntity));
    }

    @Override
    protected void setupAnim(SkullModelBase model, SkullBlockEntity blockEntity) {
        BlockState blockState = blockEntity.getBlockState();
        boolean isWall = blockState.getBlock() instanceof WallSkullBlock;
        Direction dir = isWall ? blockState.getValue(WallSkullBlock.FACING) : null;
        int rotation = isWall ? RotationSegment.convertToSegment(dir.getOpposite()) : blockState.getValue(SkullBlock.ROTATION);
        float rotDeg = RotationSegment.convertToDegrees(rotation);
        model.setupAnim(blockEntity.getAnimation(1.0f), rotDeg, 0.0f);
    }

    @Override
    protected ResourceLocation getTexture(SkullBlockEntity blockEntity) {
        return currentTexture;
    }
}
