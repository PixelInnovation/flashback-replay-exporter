package com.igrium.worldexport.entity.features;

import com.mojang.blaze3d.vertex.PoseStack;
import lombok.Getter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.HitboxesRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.List;

public class ItemQuadCollector implements SubmitNodeCollector {

    public record Submission(PoseStack.Pose pose, List<BakedQuad> quads, int[] tintLayers,
                      ItemStackRenderState.FoilType foilType) {}

    @Getter
    private final List<Submission> submissions = new ArrayList<>();

    @Override
    public OrderedSubmitNodeCollector order(int order) {
        return this;
    }

    @Override
    public void submitItem(PoseStack poseStack, ItemDisplayContext displayContext, int lightCoords, int overlayCoords,
                           int outlineColor, int[] tintLayers, List<BakedQuad> quads, RenderType renderType,
                           ItemStackRenderState.FoilType foilType) {
        submissions.add(new Submission(poseStack.last().copy(), quads, tintLayers, foilType));
    }

    @Override
    public void submitHitbox(PoseStack poseStack, EntityRenderState state, HitboxesRenderState hitboxes) {}

    @Override
    public void submitShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {}

    @Override
    public void submitNameTag(PoseStack poseStack, @Nullable Vec3 nameTagAttachment, int offset, Component name,
                              boolean seeThrough, int lightCoords, double distanceToCameraSq, CameraRenderState camera) {}

    @Override
    public void submitText(PoseStack poseStack, float x, float y, FormattedCharSequence string, boolean dropShadow,
                           Font.DisplayMode displayMode, int lightCoords, int color, int backgroundColor,
                           int outlineColor) {}

    @Override
    public void submitFlame(PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {}

    @Override
    public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {}

    @Override
    public <S> void submitModel(Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
                                int lightCoords, int overlayCoords, int tintedColor,
                                @Nullable TextureAtlasSprite sprite, int outlineColor,
                                @Nullable ModelFeatureRenderer.CrumblingOverlay crumblingOverlay) {}

    @Override
    public void submitModelPart(ModelPart modelPart, PoseStack poseStack, RenderType renderType, int lightCoords,
                                int overlayCoords, @Nullable TextureAtlasSprite sprite, boolean sheeted,
                                boolean hasFoil, int tintedColor,
                                @Nullable ModelFeatureRenderer.CrumblingOverlay crumblingOverlay, int outlineColor) {}

    @Override
    public void submitBlock(PoseStack poseStack, BlockState state, int lightCoords, int overlayCoords, int outlineColor) {
        BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockModelShaper().getBlockModel(state);
        submitBlockModel(poseStack, null, model, 1f, 1f, 1f, lightCoords, overlayCoords, outlineColor);
    }

    @Override
    public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState movingBlockRenderState) {}

    @Override
    public void submitBlockModel(PoseStack poseStack, RenderType renderType, BlockStateModel model,
                                 float r, float g, float b, int lightCoords, int overlayCoords, int outlineColor) {
        List<BlockModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(42L), parts);
        List<BakedQuad> quads = new ArrayList<>();
        for (BlockModelPart part : parts) {
            for (Direction dir : Direction.values()) {
                quads.addAll(part.getQuads(dir));
            }
            quads.addAll(part.getQuads(null));
        }
        if (!quads.isEmpty()) {
            submissions.add(new Submission(poseStack.last().copy(), quads, new int[0], ItemStackRenderState.FoilType.NONE));
        }
    }

    @Override
    public void submitCustomGeometry(PoseStack poseStack, RenderType renderType,
                                     CustomGeometryRenderer customGeometryRenderer) {}

    @Override
    public void submitParticleGroup(ParticleGroupRenderer particleGroupRenderer) {}
}
