package com.igrium.worldexport.entity.model_adapters;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.entity.ModelAdapter;
import com.igrium.worldexport.mesh.vertex.ObjVertexConsumer;
import com.igrium.worldexport.replay.MaterialHolder;
import com.igrium.worldexport.replay.ReplayCapture;
import com.igrium.worldexport.tex.ReplayMtl;
import com.mojang.blaze3d.vertex.PoseStack;
import de.javagl.obj.Mtls;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ItemModelAdapter extends ModelAdapter<ItemEntity> {

    public static final String ITEM_MTL = "items";
    public static final String BLOCK_ITEM_MTL = "items_block";
    public static final String ITEM_GLINT_MTL = "items_glint";

    public ItemModelAdapter(EntityRenderer<? super ItemEntity> renderer) {
        super(renderer);
    }

    public static ReplayMtl getOrCreateItemMaterial(MaterialHolder materials, boolean glint, @Nullable ResourceLocation atlas) {
        //noinspection deprecation
        boolean blockAtlas = TextureAtlas.LOCATION_BLOCKS.equals(atlas);
        String mat = glint ? ITEM_GLINT_MTL : blockAtlas ? BLOCK_ITEM_MTL : ITEM_MTL;
        String tex = blockAtlas ? ReplayCapture.WORLD_TEX : ReplayCapture.ITEM_TEX;

        return materials.getOrCreateMtl("entities.mtl", mat, n -> {
            var mtl = new ReplayMtl(Mtls.create(n));
            mtl.mtl().setMapKd(tex);
            mtl.mtl().setMapD(tex);
            mtl.properties().addProperty("item", true);
            mtl.properties().addProperty("vertexTint", true);
            if (glint) {
                mtl.properties().addProperty("glint", true);
            }
            return mtl;
        });
    }

    @Override
    public void capture(ItemEntity entity, CapturedEntity capture, MaterialHolder materials, Vec3 offset, int tick) {
        ItemStack stack = entity.getItem();
        if (stack.isEmpty()) return;
        capture.setDisplayNameIfAbsent(stack.getHoverName().getString());

        Vec3 pos = entity.position().add(offset);
        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS, pos.toVector3f(), null, null);

        float age = entity.getAge() + 1.0f;
        float bob = Mth.sin(age / 10.0F + entity.bobOffs) * 0.1F + 0.1F;
        float spin = entity.getSpin(1.0f);
        capture.addFrame("item", tick, AnimationCurve.CurveFormat.POS_ROT,
                new Vector3f(0, bob + 0.15f, 0), new Quaternionf().rotateY(spin), null);

        capture.getModelParts().computeIfAbsent("item", n -> {
            Minecraft mc = Minecraft.getInstance();
            BakedModel model = mc.getItemRenderer().getModel(stack, entity.level(), null, entity.getId());
            RandomSource random = RandomSource.create(42L);
            List<BakedQuad> quads = new ArrayList<>();
            for (Direction dir : Direction.values()) {
                quads.addAll(model.getQuads(null, dir, random));
            }
            quads.addAll(model.getQuads(null, null, random));

            Obj obj = Objs.create();
            obj.setMtlFileNames(Collections.singleton("entities.mtl"));
            ResourceLocation atlas = quads.isEmpty() ? TextureAtlas.LOCATION_BLOCKS : quads.getFirst().getSprite().atlasLocation();
            ReplayMtl mat = getOrCreateItemMaterial(materials, stack.hasFoil(), atlas);
            obj.setActiveMaterialGroupName(mat.getName());

            ObjVertexConsumer consumer = new ObjVertexConsumer(obj);
            PoseStack ps = new PoseStack();
            ps.translate(-0.5f, -0.5f, -0.5f);
            for (BakedQuad quad : quads) {
                float r = 1f, g = 1f, b = 1f;
                if (quad.isTinted()) {
                    // Use base white if ItemColors isn't exposed directly on Minecraft in 1.21.1
                    r = g = b = 1f;
                }
                consumer.putBulkData(ps.last(), quad, r, g, b, 1f, 0xF000F0, OverlayTexture.NO_OVERLAY);
            }
            consumer.pushFace();
            return obj;
        });
    }
}
