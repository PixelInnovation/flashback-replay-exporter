package com.igrium.worldexport.entity.features;

import com.igrium.worldexport.mixin.AccessorItemStackRenderState;
import com.igrium.worldexport.mixin.AccessorLayerRenderState;
import com.mojang.blaze3d.vertex.PoseStack;
import lombok.Getter;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.item.ItemStackRenderState;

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
        boolean leftHand = itemAcc.getDisplayContext().leftHand();

        for (int i = 0; i < count && i < layers.length; i++) {
            AccessorLayerRenderState layer = (AccessorLayerRenderState) layers[i];
            List<BakedQuad> quads = layer.getQuads();
            if (quads == null || quads.isEmpty()) {
                continue;
            }
            basePose.pushPose();
            ItemTransform transform = layer.getTransform();
            if (transform != null) {
                transform.apply(leftHand, basePose.last());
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
