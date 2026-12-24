package com.igrium.worldexport.blockentity;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.entity.ModelParts;
import com.igrium.worldexport.replay.MaterialHolder;
import com.igrium.worldexport.tex.MaterialGen;
import com.igrium.worldexport.tex.ReplayMtl;
import com.igrium.worldexport.tex.TextureExtractor;
import de.javagl.obj.Mtls;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;

public abstract class ModelBlockModelAdapter<T extends BlockEntity, M extends Model> extends BlockModelAdapter<T> {

    public ModelBlockModelAdapter(BlockEntityRenderer<? super T> renderer) {
        super(renderer);
    }

    @Override
    public void capture(T blockEntity, CapturedEntity capture, MaterialHolder materials, Vec3 offset, int tick) {
        setupTransforms(blockEntity, capture, offset, tick);

        M model = getModel(blockEntity);
        setupAnim(model, blockEntity);

        ModelParts.captureModelPose(model.root(), "root", AnimationCurve.CurveFormat.POS_ROT, capture, tick, true);

        captureBaseModel(blockEntity, capture, materials);
    }

    protected void setupTransforms(T blockEntity, CapturedEntity capture, Vec3 offset, int tick) {
        Vec3 pos = Vec3.atLowerCornerOf(blockEntity.getBlockPos()).add(offset);
        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS,
                pos.toVector3f(), null, null);
    }

    protected void captureBaseModel(T blockEntity, CapturedEntity capture, MaterialHolder materials) {
        captureBaseModel("root", blockEntity, capture, materials);
    }

    protected void captureBaseModel(String rootName, T blockEntity, CapturedEntity capture, MaterialHolder materials) {
        M model = getModel(blockEntity);
        if (model == null) return;

        ResourceLocation texId = getTexture(blockEntity);
        String texName = MaterialGen.getTexturePath(texId);

        materials.getTextures().computeIfAbsent(texName, tex -> TextureExtractor.pullTextureAsync(texId));

        ReplayMtl mat = materials.getOrCreateMtl("entities.mtl", texName, n -> {
            ReplayMtl mtl = new ReplayMtl(Mtls.create(n));
            mtl.mtl().setMapKd(texName);
            mtl.mtl().setMapD(texName);
            return mtl;
        });

        ModelParts.buildParentHierarchy(model.root(), rootName, capture.getParents()::put);

        ModelParts.forEachPart(model.root(), rootName, (path, part) -> {
            capture.getModelParts().computeIfAbsent(path, ignored -> {
                Obj obj = Objs.create();
                obj.setMtlFileNames(Collections.singleton("entities.mtl"));
                obj.setActiveMaterialGroupName(mat.getName());
                return ModelParts.modelPartToMesh(part, obj);
            });
        });
    }

    protected abstract M getModel(T blockEntity);

    protected abstract void setupAnim(M model, T blockEntity);

    protected abstract ResourceLocation getTexture(T blockEntity);
}
