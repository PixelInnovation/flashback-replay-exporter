package com.igrium.worldexport.blockentity.model_adapters;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.blockentity.ModelBlockModelAdapter;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.entity.ModelParts;
import com.igrium.worldexport.mixin.AccessorChestRenderer;
import com.igrium.worldexport.replay.MaterialHolder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.object.chest.ChestModel;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.resources.model.Material;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public class ChestModelAdapter<T extends BlockEntity & LidBlockEntity>
        extends ModelBlockModelAdapter<T, ChestRenderState, ChestModel> {

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T extends BlockEntity> ChestModelAdapter fromRenderer(BlockEntityRenderer<? super T, ?> renderer) {
        return new ChestModelAdapter((BlockEntityRenderer) renderer);
    }

    public ChestModelAdapter(BlockEntityRenderer<? super T, ChestRenderState> renderer) {
        super(renderer);
    }

    private static String variantRoot(ChestType type) {
        return "root/" + type.getSerializedName();
    }

    @Override
    protected ChestModel getModel(ChestRenderState state) {
        var acc = (AccessorChestRenderer) getRenderer();
        return switch (state.type) {
            case LEFT -> acc.getDoubleLeftModel();
            case RIGHT -> acc.getDoubleRightModel();
            default -> acc.getSingleModel();
        };
    }

    @Override
    public void capture(T blockEntity, ChestRenderState state, CapturedEntity capture, MaterialHolder materials,
                        Vec3 offset, int tick) {
        setupTransforms(blockEntity, state, capture, offset, tick);

        ChestModel model = getModel(state);
        setupAnim(model, state);

        String variant = variantRoot(state.type);
        ModelParts.captureModelPose(model.root(), variant, AnimationCurve.CurveFormat.POS_ROT, capture, tick, true);
        captureBaseModel(variant, state, capture, materials);
    }

    @Override
    protected void setupTransforms(T blockEntity, ChestRenderState state, CapturedEntity capture,
                                   Vec3 offset, int tick) {
        PoseStack stack = new PoseStack();
        stack.translate(0.5f, 0.5f, 0.5f);
        stack.mulPose(Axis.YP.rotationDegrees(-state.angle));
        stack.translate(-0.5f, -0.5f, -0.5f);
        Matrix4f transform = stack.last().pose();

        Vector3f pos = Vec3.atLowerCornerOf(blockEntity.getBlockPos()).add(offset).toVector3f()
                .add(transform.getTranslation(new Vector3f()));
        Quaternionf rot = transform.getNormalizedRotation(new Quaternionf());

        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS_ROT, pos, rot, null);
    }

    @Override
    protected void setupAnim(ChestModel model, ChestRenderState state) {
        float open = 1 - state.open;
        open = 1 - open * open * open;
        model.setupAnim(open);
    }

    @Override
    protected Identifier getTexture(ChestRenderState state) {
        Material mat = Sheets.chooseMaterial(state.material, state.type);
        return SpriteSource.TEXTURE_ID_CONVERTER.idToFile(mat.texture());
    }
}
