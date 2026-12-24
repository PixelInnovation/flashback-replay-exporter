package com.igrium.worldexport.entity.features;

import com.google.common.collect.ImmutableList;
import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.entity.model_adapters.ItemModelAdapter;
import com.igrium.worldexport.mesh.vertex.ObjVertexConsumer;
import com.igrium.worldexport.replay.MaterialHolder;
import com.igrium.worldexport.tex.ReplayMtl;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import net.minecraft.client.model.ArmedModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.effects.SpearAnimations;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwingAnimationType;

import java.util.*;

public class HeldItemFeatureAdapter<S extends ArmedEntityRenderState, M extends EntityModel<S> & ArmedModel<S>>
        extends FeatureAdapter<S, M> {

    public HeldItemFeatureAdapter(RenderLayer<S, M> renderer) {
        super(renderer);
    }

    private record HandedModel(HumanoidArm hand, boolean glint, ImmutableList<BakedQuad> model) {}

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <S extends ArmedEntityRenderState> FeatureAdapter<S, ?> create(RenderLayer<S, ?> renderer) {
        return new HeldItemFeatureAdapter<>((ItemInHandLayer) renderer);
    }

    @Override
    public void capture(CapturedEntity capture, MaterialHolder materials, S state, float limbAngle,
                        float limbDistance, int tick) {
        captureArmWithItem(capture, materials, state, state.rightHandItemState, state.rightHandItemStack, HumanoidArm.RIGHT, tick);
        captureArmWithItem(capture, materials, state, state.leftHandItemState, state.leftHandItemStack, HumanoidArm.LEFT, tick);
    }

    private final Map<HandedModel, String> itemModelNames = new HashMap<>();

    protected void captureArmWithItem(CapturedEntity capture, MaterialHolder materials, S state,
                                      ItemStackRenderState renderState, ItemStack itemStack, HumanoidArm arm, int tick) {
        if (renderState.isEmpty())
            return;

        if (captureSpecial(capture, materials, state, renderState, itemStack, arm, tick))
            return;

        PoseStack matrices = new PoseStack();
        matrices.mulPose(Axis.XP.rotationDegrees(-90.0F));
        matrices.mulPose(Axis.YP.rotationDegrees(180.0F));

        boolean isLeftHand = arm == HumanoidArm.LEFT;
        boolean useBabyOffset = state.isBaby && state.entityType != EntityType.ARMOR_STAND;
        float offsetX = useBabyOffset ? 0.0F : 1.0F;
        float offsetY = useBabyOffset ? 1.0F : 2.0F;
        float offsetZ = useBabyOffset ? -4.5F : -10.0F;
        matrices.translate((isLeftHand ? -1 : 1) * offsetX / 16.0F, offsetY / 16.0F, offsetZ / 16.0F);

        if (state.attackTime > 0.0F && state.mainArm == arm
                && state.swingAnimationType == SwingAnimationType.STAB) {
            SpearAnimations.thirdPersonAttackItem(state, matrices);
        }

        float ticksUsingItem = state.ticksUsingItem(arm);
        if (ticksUsingItem != 0.0F) {
            HumanoidModel.ArmPose armPose = arm == HumanoidArm.RIGHT ? state.rightArmPose : state.leftArmPose;
            armPose.animateUseItem(state, matrices, ticksUsingItem, arm, itemStack);
        }

        String parentName = arm == HumanoidArm.LEFT ? "root/left_arm" : "root/right_arm";
        if (!capture.getCurves().containsKey(parentName)) {
            parentName = CapturedEntity.ROOT_NAME;
            getContextModel().translateToHand(state, arm, matrices);
        }

        for (String name : captureItemMesh(capture, materials, renderState, arm)) {
            capture.getParents().put(name, parentName);
            capture.addFrame(name, tick, AnimationCurve.CurveFormat.POS_ROT, matrices.last().pose());
        }
    }

    protected boolean captureSpecial(CapturedEntity capture, MaterialHolder materials, S state,
                                     ItemStackRenderState renderState, ItemStack itemStack, HumanoidArm arm, int tick) {
        return false;
    }

    private List<String> captureItemMesh(CapturedEntity capture, MaterialHolder materials, ItemStackRenderState renderState,
                                         HumanoidArm arm) {
        PoseStack matrices = new PoseStack();
        ItemQuadCollector collector = new ItemQuadCollector();
        renderState.submit(matrices, collector, 1, OverlayTexture.NO_OVERLAY, 0);

        List<String> names = new ArrayList<>();
        for (var submission : collector.getSubmissions()) {
            boolean glint = submission.foilType() != FoilType.NONE;
            var model = new HandedModel(arm, glint, ImmutableList.copyOf(submission.quads()));

            String name = itemModelNames.computeIfAbsent(model, m -> "item." + itemModelNames.size());
            names.add(name);

            capture.getModelParts().computeIfAbsent(name, n -> {
                Identifier atlas = submission.quads().isEmpty() ? null
                        : submission.quads().getFirst().sprite().atlasLocation();
                ReplayMtl mat = ItemModelAdapter.getOrCreateItemMaterial(materials, glint, atlas);

                Obj obj = Objs.create();
                obj.setMtlFileNames(Set.of("entities.mtl"));
                obj.setActiveMaterialGroupName(mat.getName());

                ObjVertexConsumer consumer = new ObjVertexConsumer(obj);
                int[] tintLayers = submission.tintLayers();
                for (BakedQuad quad : submission.quads()) {
                    float r = 1f, g = 1f, b = 1f;
                    if (quad.isTinted() && tintLayers != null) {
                        int idx = quad.tintIndex();
                        if (idx >= 0 && idx < tintLayers.length) {
                            int c = tintLayers[idx];
                            r = ((c >> 16) & 0xFF) / 255f;
                            g = ((c >> 8) & 0xFF) / 255f;
                            b = (c & 0xFF) / 255f;
                        }
                    }
                    consumer.putBulkData(submission.pose(), quad, r, g, b, 1f, 0xF000F0, OverlayTexture.NO_OVERLAY);
                }
                consumer.pushFace();

                return obj;
            });
        }
        return names;
    }
}
