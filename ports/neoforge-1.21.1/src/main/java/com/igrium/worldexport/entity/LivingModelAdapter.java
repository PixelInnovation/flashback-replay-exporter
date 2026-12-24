package com.igrium.worldexport.entity;

import com.igrium.worldexport.anim.AnimationCurve;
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
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class LivingModelAdapter<T extends LivingEntity, M extends EntityModel<T>>
        extends ModelAdapter<T> {

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T extends Entity> ModelAdapter<T> fromEntityRenderer(EntityRenderer<? super T> renderer) {
        return new LivingModelAdapter<>((LivingEntityRenderer) renderer);
    }

    @Getter @Setter @NonNull
    private AnimationCurve.CurveFormat curveFormat = AnimationCurve.CurveFormat.POS_ROT_SCALE;

    @Getter
    private final LivingEntityRenderer<? super T, M> renderer;

    public LivingModelAdapter(LivingEntityRenderer<? super T, M> renderer) {
        super(renderer);
        this.renderer = renderer;
    }

    @Override
    public void capture(T entity, CapturedEntity capture, MaterialHolder materials, Vec3 offset, int tick) {
        capture.setDisplayNameIfAbsent(entity.getName().getString());

        M model = getModel(entity);
        if (model == null) return;

        AccessorLivingEntityRenderer<? super T, M> rendererAccessor = getRendererAccessor(renderer);

        Vec3 pos = renderer.getRenderOffset(entity, 1.0f).add(offset).add(entity.position());
        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS, pos.toVector3f(), null, null);

        // Red damage flash & Creeper white swell flash
        if (entity.hurtTime > 0 || entity.deathTime > 0) {
            capture.markHurt(tick);
        }
        if (entity instanceof Creeper creeper) {
            float swelling = creeper.getSwelling(1.0f);
            if (swelling > 0.05f) {
                float flash = ((int) (swelling * 10.0f) % 2 == 0) ? 0.0f : Mth.clamp(swelling, 0.5f, 1.0f);
                if (flash > 0.01f) {
                    capture.markWhiteFlash(tick, flash);
                }
            }
        }

        float scale = entity.getScale();
        float bodyRot = Mth.rotLerp(1.0f, entity.yBodyRotO, entity.yBodyRot);
        float headRot = Mth.rotLerp(1.0f, entity.yHeadRotO, entity.yHeadRot);
        float netHeadYaw = headRot - bodyRot;
        float headPitch = Mth.lerp(1.0f, entity.xRotO, entity.getXRot());
        float ageInTicks = entity.tickCount + 1.0f;
        float limbSpeed = entity.walkAnimation.speed(1.0f);
        float limbPos = entity.walkAnimation.position(1.0f);

        model.attackTime = entity.getAttackAnim(1.0f);
        model.riding = entity.isPassenger();
        model.young = entity.isBaby();

        PoseStack matrixStack = new PoseStack();
        matrixStack.pushPose();
        if (entity.hasPose(Pose.SLEEPING)) {
            Direction direction = entity.getBedOrientation();
            if (direction != null) {
                float f = entity.getEyeHeight(Pose.STANDING) - 0.1f;
                matrixStack.translate(-direction.getStepX() * f, 0, -direction.getStepZ() * f);
            }
        }

        matrixStack.scale(scale, scale, scale);
        rendererAccessor.invokeSetupRotations(entity, matrixStack, ageInTicks, bodyRot, 1.0f, scale);
        matrixStack.scale(-1, -1, 1);
        rendererAccessor.invokeScale(entity, matrixStack, 1.0f);
        matrixStack.translate(0, -1.501, 0);

        ModelPart rootPart = resolveRootPart(model);
        if (rootPart == null) {
            matrixStack.popPose();
            return;
        }

        try (EmfCompat.Scope ignored = EmfCompat.beginEntityCapture(model, entity)) {
            model.prepareMobModel(entity, limbPos, limbSpeed, 1.0f);
            model.setupAnim(entity, limbPos, limbSpeed, ageInTicks, netHeadYaw, headPitch);
            EmfCompat.afterSetupAnim(model);

            Matrix4f rootMat = new Matrix4f(matrixStack.last().pose());
            rootMat.translate(rootPart.x / 16f, rootPart.y / 16f, rootPart.z / 16f);
            if (rootPart.zRot != 0f || rootPart.yRot != 0f || rootPart.xRot != 0f) {
                rootMat.rotateZYX(rootPart.zRot, rootPart.yRot, rootPart.xRot);
            }
            if (rootPart.xScale != 1f || rootPart.yScale != 1f || rootPart.zScale != 1f) {
                rootMat.scale(rootPart.xScale, rootPart.yScale, rootPart.zScale);
            }

            Vector3f rPos = new Vector3f();
            Quaternionf rRot = new Quaternionf();
            Vector3f rScale = new Vector3f(1, 1, 1);
            ModelParts.decomposeTransform(rootMat, rPos, rRot, rScale);
            if (!rootPart.visible) {
                rScale.set(0, 0, 0);
            }
            capture.addFrame("root", tick, curveFormat, rPos, rRot, rScale);

            for (var childEntry : ModelParts.getChildren(rootPart).entrySet()) {
                ModelParts.captureModelPose(childEntry.getValue(), "root/" + childEntry.getKey(),
                        curveFormat, capture, tick, true);
            }
            captureBaseModel(entity, rootPart, capture, materials);
        } finally {
            matrixStack.popPose();
        }
    }

    private void captureBaseModel(T entity, ModelPart rootPart, CapturedEntity capture, MaterialHolder materials) {
        ResourceLocation texId = getTexture(entity);
        String texName = MaterialGen.getTexturePath(texId);
        materials.getTextures().computeIfAbsent(texName, k -> TextureExtractor.pullTextureAsync(texId));

        String entityTypeName = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
        ReplayMtl mat = materials.getOrCreateMtl("entities.mtl", texName, n -> {
            ReplayMtl mtl = new ReplayMtl(Mtls.create(n));
            mtl.mtl().setMapKd(texName);
            mtl.mtl().setMapD(texName);
            mtl.properties().addProperty("entityType", entityTypeName);
            return mtl;
        });

        ModelParts.buildParentHierarchy(rootPart, "root", capture.getParents()::put);
        ModelParts.forEachPart(rootPart, "root", (path, part) -> {
            capture.getModelParts().computeIfAbsent(path, ignored -> {
                Obj obj = Objs.create();
                obj.setMtlFileNames(Collections.singleton("entities.mtl"));
                obj.setActiveMaterialGroupName(mat.getName());
                return ModelParts.modelPartToMesh(part, obj);
            });
        });
    }

    protected @Nullable M getModel(T entity) {
        return renderer.getModel();
    }

    protected ResourceLocation getTexture(T entity) {
        return renderer.getTextureLocation(entity);
    }

    @SuppressWarnings("unchecked")
    private AccessorLivingEntityRenderer<? super T, M> getRendererAccessor(LivingEntityRenderer<? super T, M> r) {
        return (AccessorLivingEntityRenderer<? super T, M>) r;
    }

    private static @Nullable ModelPart resolveRootPart(EntityModel<?> model) {
        if (model instanceof HierarchicalModel<?> hm) {
            return hm.root();
        }
        Map<String, ModelPart> parts = new HashMap<>();
        for (Class<?> c = model.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (ModelPart.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        ModelPart mp = (ModelPart) f.get(model);
                        if (mp != null) {
                            parts.putIfAbsent(f.getName(), mp);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (parts.containsKey("root")) {
            return parts.get("root");
        }
        if (parts.isEmpty()) return null;
        return new ModelPart(Collections.emptyList(), parts);
    }
}
