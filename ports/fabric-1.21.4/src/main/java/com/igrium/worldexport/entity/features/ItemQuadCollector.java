package com.igrium.worldexport.entity.features;

import com.igrium.worldexport.mixin.AccessorItemStackRenderState;
import com.igrium.worldexport.mixin.AccessorLayerRenderState;
import com.mojang.blaze3d.vertex.PoseStack;
import lombok.Getter;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.List;

public class ItemQuadCollector {

    public record Submission(PoseStack.Pose pose, List<BakedQuad> quads, int[] tintLayers,
                             ItemStackRenderState.FoilType foilType) {}

    @Getter
    private final List<Submission> submissions = new ArrayList<>();

    public void collect(PoseStack basePose, ItemStackRenderState item) {
        AccessorItemStackRenderState itemAcc = (AccessorItemStackRenderState) item;
        int count = itemAcc.getActiveLayerCount();
        ItemStackRenderState.LayerRenderState[] layers = itemAcc.getLayers();
        var ctx = itemAcc.getDisplayContext();
        boolean leftHand = ctx == net.minecraft.world.item.ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                || ctx == net.minecraft.world.item.ItemDisplayContext.THIRD_PERSON_LEFT_HAND;
        RandomSource random = RandomSource.create(42L);

        for (int i = 0; i < count && i < layers.length; i++) {
            AccessorLayerRenderState layer = (AccessorLayerRenderState) layers[i];
            BakedModel model = layer.getModel();
            if (model == null) {
                continue;
            }
            List<BakedQuad> quads = new ArrayList<>();
            for (Direction dir : Direction.values()) {
                quads.addAll(model.getQuads(null, dir, random));
            }
            quads.addAll(model.getQuads(null, null, random));
            if (quads.isEmpty()) {
                continue;
            }
            basePose.pushPose();
            ItemTransform transform = layer.invokeTransform();
            if (transform != null) {
                transform.apply(leftHand, basePose);
            }
            submissions.add(new Submission(
                    basePose.last().copy(),
                    quads,
                    layer.getTintLayers(),
                    layer.getFoilType() != null ? layer.getFoilType() : ItemStackRenderState.FoilType.NONE
            ));
            basePose.popPose();
        }
    }
}
