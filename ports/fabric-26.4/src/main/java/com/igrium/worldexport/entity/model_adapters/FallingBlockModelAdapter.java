package com.igrium.worldexport.entity.model_adapters;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.entity.ModelAdapter;
import com.igrium.worldexport.mesh.vertex.ObjVertexConsumer;
import com.igrium.worldexport.replay.MaterialHolder;
import com.igrium.worldexport.tex.ReplayMtl;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.FallingBlockRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Captures falling sand, gravel, anvils, concrete powder, and dripstone ({@link FallingBlockEntity}).
 */
public class FallingBlockModelAdapter extends ModelAdapter<FallingBlockEntity, FallingBlockRenderState> {

    public FallingBlockModelAdapter(EntityRenderer<? super FallingBlockEntity, ? extends FallingBlockRenderState> renderer) {
        super(renderer);
    }

    @Override
    public void capture(FallingBlockEntity entity, FallingBlockRenderState state, CapturedEntity capture,
                        MaterialHolder materials, Vec3 offset, int tick) {
        BlockState blockState = entity.getBlockState();
        capture.setDisplayNameIfAbsent(blockState.getBlock().getName().getString());

        Vec3 pos = entity.position().add(offset);
        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS, pos.toVector3f(), null, null);
        capture.addFrame("block", tick, AnimationCurve.CurveFormat.POS, new org.joml.Vector3f(-0.5f, 0f, -0.5f), null, null);

        capture.getModelParts().computeIfAbsent("block", n -> {
            Obj obj = Objs.create();
            obj.setMtlFileNames(Collections.singleton("entities.mtl"));

            //noinspection deprecation
            ReplayMtl mat = ItemModelAdapter.getOrCreateItemMaterial(materials, false, TextureAtlas.LOCATION_BLOCKS);
            obj.setActiveMaterialGroupName(mat.getName());

            ObjVertexConsumer consumer = new ObjVertexConsumer(obj);
            BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(blockState);
            List<BlockStateModelPart> parts = new ArrayList<>();
            model.collectParts(RandomSource.create(42L), parts);

            PoseStack.Pose identity = new PoseStack().last();
            QuadInstance quadInstance = new QuadInstance();
            quadInstance.setColor(0xFFFFFFFF);

            for (BlockStateModelPart part : parts) {
                for (Direction dir : Direction.values()) {
                    for (BakedQuad quad : part.getQuads(dir)) {
                        consumer.putBakedQuad(identity, quad, quadInstance);
                    }
                }
                for (BakedQuad quad : part.getQuads(null)) {
                    consumer.putBakedQuad(identity, quad, quadInstance);
                }
            }
            consumer.pushFace();
            return obj;
        });
    }
}
