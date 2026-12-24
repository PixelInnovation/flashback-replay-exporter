package com.igrium.worldexport.entity;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.entity.features.FeatureAdapter;
import com.igrium.worldexport.entity.features.FeatureAdapters;
import com.igrium.worldexport.mixin.AccessorLivingEntityRenderer;
import com.igrium.worldexport.replay.MaterialHolder;
import com.igrium.worldexport.tex.MaterialGen;
import com.igrium.worldexport.tex.ReplayMtl;
import com.igrium.worldexport.tex.TextureExtractor;
import com.mojang.blaze3d.vertex.PoseStack;
import de.javagl.obj.Mtls;
import de.javagl.obj.Obj;
import de.javagl.obj.Objs;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.CreeperRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class LivingModelAdapter<T extends LivingEntity, S extends LivingEntityRenderState, M extends EntityModel<? super S>>
        extends ModelAdapter<T, S> {

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T extends Entity, S extends EntityRenderState> ModelAdapter<T, S> fromEntityRenderer(EntityRenderer<? super T, ? extends S> renderer) throws ClassCastException {
        return new LivingModelAdapter<>((LivingEntityRenderer) renderer);
    }

    private final List<FeatureAdapter<S, ?>> features = new ArrayList<>();

    protected final void addFeature(@NonNull FeatureAdapter<S, ?> feature) {
        features.add(feature);
    }

    @Getter @Setter @NonNull
    private AnimationCurve.CurveFormat curveFormat = AnimationCurve.CurveFormat.POS_ROT_SCALE;

    @Getter
    private final LivingEntityRenderer<? super T, S, M> renderer;

    public LivingModelAdapter(LivingEntityRenderer<? super T, S, M> renderer) {
        super(renderer);
        this.renderer = renderer;

        for (var feature : getRendererAccessor(renderer).getLayers()) {
            var adapter = FeatureAdapters.create(feature);
            if (adapter != null)
                addFeature(adapter);
        }
    }

    public LivingModelAdapter(LivingEntityRenderer<T, S, M> renderer, @NonNull AnimationCurve.CurveFormat curveFormat) {
        this(renderer);
        this.curveFormat = curveFormat;
    }

    @Override
    public void capture(T entity, S state, CapturedEntity capture, MaterialHolder materials, Vec3 offset, int tick) {
        capture.setDisplayNameIfAbsent(entity.getName().getString());

        AccessorLivingEntityRenderer<? super T, S, M> rendererAccessor = getRendererAccessor(renderer);
        M model = renderer.getModel();

        Vec3 pos = renderer.getRenderOffset(state).add(offset).add(entity.position());
        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS, pos.toVector3f(), null, null);

        // Capture red damage flash (hurtTime / deathTime) and white overlay flash (e.g. Creeper swell)
        if (state.hasRedOverlay || entity.hurtTime > 0 || entity.deathTime > 0) {
            capture.markHurt(tick);
        }
        if (state instanceof CreeperRenderState creeperState && creeperState.swelling > 0.05f) {
            float flash = ((int) (creeperState.swelling * 10.0f) % 2 == 0) ? 0.0f : Math.clamp(creeperState.swelling, 0.5f, 1.0f);
            if (flash > 0.01f) {
                capture.markWhiteFlash(tick, flash);
            }
        }

        PoseStack matrixStack = new PoseStack();
        matrixStack.pushPose();

        if (state.hasPose(Pose.SLEEPING)) {
            Direction direction = state.bedOrientation;
            if (direction != null) {
                float f = state.eyeHeight - 0.1f;
                matrixStack.translate(-direction.getStepX() * f, 0, -direction.getStepZ() * f);
            }
        }

        float scale = state.scale;
        matrixStack.scale(scale, scale, scale);
        rendererAccessor.invokeSetupRotations(state, matrixStack, state.bodyRot, scale);

        matrixStack.scale(-1, -1, 1);
        rendererAccessor.invokeScale(state, matrixStack);
        matrixStack.translate(0, -1.501, 0);

        try (EmfCompat.Scope ignored = EmfCompat.beginEntityCapture(model, state)) {
            model.setupAnim(state);
            EmfCompat.afterSetupAnim(model);

            boolean isVisible = rendererAccessor.invokeIsBodyVisible(state);
            ModelPart rootPart = model.root();

            // Compose root PoseStack with rootPart's own local transform so root offset/rot/scale are never dropped.
            PoseStack rootStack = new PoseStack();
            rootStack.last().pose().set(matrixStack.last().pose());
            rootPart.translateAndRotate(rootStack);

            Matrix4f rootTransform = rootStack.last().pose();
            Vector3f rootPos = new Vector3f();
            Quaternionf rootRot = new Quaternionf();
            Vector3f rootScale = new Vector3f(1f, 1f, 1f);
            ModelParts.decomposeTransform(rootTransform, rootPos, rootRot, rootScale);
            if (!isVisible || !rootPart.visible) {
                rootScale.set(0f, 0f, 0f);
            }

            // Capture children first, then write composed root transform.
            ModelParts.captureModelPose(rootPart, "root", curveFormat, capture, tick, true);
            capture.addFrame(
                    "root",
                    tick,
                    curveFormat,
                    rootPos,
                    curveFormat.hasRotation() ? rootRot : null,
                    curveFormat.hasScale() ? rootScale : null
            );

            captureBaseModel(entity, state, capture, materials);

            if (rendererAccessor.invokeShouldRenderLayers(state)) {
                for (var feature : features) {
                    feature.capture(capture, materials, state, state.yRot, state.xRot, tick);
                }
            }
        }
    }

    protected void captureBaseModel(T entity, S state, CapturedEntity capture, MaterialHolder materials) {
        M model = getModel(entity);
        if (model == null) return;

        ResourceLocation texId = EmfCompat.getTopLevelTextureOverride(model);
        if (texId == null) {
            texId = renderer.getTextureLocation(state);
        }
        String entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
        ReplayMtl baseMat = getOrCreateEntityMtl(materials, texId, entityTypeId);

        ModelParts.buildParentHierarchy(model.root(), "root", capture.getParents()::put);

        // Add part meshes if needed (skipping skipDraw parts so EMF doesn't duplicate vanilla geometry).
        ModelParts.forEachPart(model.root(), "root", (path, part) -> {
            if (part.skipDraw) {
                return;
            }
            capture.getModelParts().computeIfAbsent(path, p -> {
                ResourceLocation partTex = EmfCompat.getPartTextureOverride(part);
                ReplayMtl partMat = partTex != null ? getOrCreateEntityMtl(materials, partTex, entityTypeId) : baseMat;
                Obj obj = Objs.create();
                obj.setMtlFileNames(Collections.singleton("entities.mtl"));
                obj.setActiveMaterialGroupName(partMat.getName());
                return ModelParts.modelPartToMesh(part, obj);
            });
        });
    }

    private static ReplayMtl getOrCreateEntityMtl(MaterialHolder materials, ResourceLocation texId, String entityTypeId) {
        String texName = MaterialGen.getTexturePath(texId);
        String texPath = texName.endsWith(".png") ? texName : texName + ".png";

        materials.getTextures().computeIfAbsent(texName, tex ->
                TextureExtractor.pullTextureAsync(texId));

        return materials.getOrCreateMtl("entities.mtl", texName, n -> {
            ReplayMtl mtl = new ReplayMtl(Mtls.create(n));
            mtl.mtl().setMapKd(texPath);
            mtl.mtl().setMapD(texPath);
            mtl.properties().addProperty("entityType", entityTypeId);
            return mtl;
        });
    }

    @SuppressWarnings("unchecked")
    protected @Nullable M getModel(T entity) {
        var renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
        return ((LivingEntityRenderer<T, S, M>) renderer).getModel();
    }

    @SuppressWarnings("unchecked")
    protected static <T extends LivingEntity, S extends LivingEntityRenderState, M extends EntityModel<? super S>> AccessorLivingEntityRenderer<T, S, M> getRendererAccessor(LivingEntityRenderer<T, S, M> renderer) {
        return ((AccessorLivingEntityRenderer<T, S, M>) renderer);
    }
}
