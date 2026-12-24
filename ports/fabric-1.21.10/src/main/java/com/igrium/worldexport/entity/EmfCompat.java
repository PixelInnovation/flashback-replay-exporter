package com.igrium.worldexport.entity;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Optional runtime bridge to Entity Model Features (EMF) & Entity Texture Features (ETF)
 * so Fresh Animations / OptiFine JEM custom entity models animate and texture identically
 * to in-game rendering without adding a compile-time dependency on EMF/ETF.
 */
public final class EmfCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/EmfCompat");

    private static boolean initialized = false;
    private static boolean available = false;

    private static Class<?> holdsEtfRenderStateClass;
    private static Method etfGetStateMethod;
    private static Method etfStateMountMethod;
    private static Method etfStateUnMountMethod;

    private static Class<?> iEmfModelClass;
    private static Method emfIsModelMethod;
    private static Method emfGetRootModelMethod;

    private static Method emfRootHasAnimationMethod;
    private static Method emfRootAnimateNoPauseMethod;
    private static Method emfRootDoVariantCheckMethod;
    private static Method emfRootGetTopLevelTextureMethod;

    private static Class<?> emfModelPartClass;
    private static Field emfPartTextureOverrideField;

    private static Method emfManagerGetInstanceMethod;
    private static Field emfManagerRenderCountField;
    private static Field emfStateIsMainPhaseField;
    private static Field emfStateIsLayerPhaseField;

    private EmfCompat() {
    }

    public interface Scope extends AutoCloseable {
        Scope NOOP = () -> {};

        @Override
        void close();
    }

    private static void ensureInit() {
        if (initialized) {
            return;
        }
        initialized = true;
        if (!FabricLoader.getInstance().isModLoaded("entity_model_features")) {
            return;
        }
        try {
            holdsEtfRenderStateClass = Class.forName("traben.entity_texture_features.features.state.HoldsETFRenderState");
            etfGetStateMethod = holdsEtfRenderStateClass.getMethod("etf$getState");

            Class<?> etfStateClass = Class.forName("traben.entity_texture_features.features.state.ETFState");
            Class<?> etfEntityRenderStateClass = Class.forName("traben.entity_texture_features.features.state.ETFEntityRenderState");
            etfStateMountMethod = etfStateClass.getMethod("mount", etfEntityRenderStateClass);
            etfStateUnMountMethod = etfStateClass.getMethod("unMount");

            iEmfModelClass = Class.forName("traben.entity_model_features.models.IEMFModel");
            emfIsModelMethod = iEmfModelClass.getMethod("emf$isEMFModel");
            emfGetRootModelMethod = iEmfModelClass.getMethod("emf$getEMFRootModel");

            Class<?> emfRootClass = Class.forName("traben.entity_model_features.models.parts.EMFModelPartRoot");
            emfRootHasAnimationMethod = emfRootClass.getMethod("hasAnimation");
            emfRootAnimateNoPauseMethod = emfRootClass.getMethod("animateNoPause");
            Class<?> emfEntityRenderStateClass = Class.forName("traben.entity_model_features.models.animation.state.EMFEntityRenderState");
            emfRootDoVariantCheckMethod = emfRootClass.getMethod("doVariantCheck", emfEntityRenderStateClass);
            emfRootGetTopLevelTextureMethod = emfRootClass.getMethod("getTopLevelJemTexture");

            emfModelPartClass = Class.forName("traben.entity_model_features.models.parts.EMFModelPart");
            emfPartTextureOverrideField = emfModelPartClass.getField("textureOverride");

            Class<?> emfManagerClass = Class.forName("traben.entity_model_features.EMFManager");
            emfManagerGetInstanceMethod = emfManagerClass.getMethod("getInstance");
            emfManagerRenderCountField = emfManagerClass.getField("entityRenderCount");

            Class<?> emfStateClass = Class.forName("traben.entity_model_features.models.animation.state.EMFState");
            emfStateIsMainPhaseField = emfStateClass.getField("isMainPhase");
            emfStateIsLayerPhaseField = emfStateClass.getField("isLayerPhase");

            available = true;
            LOGGER.info("Enabled Entity Model Features (EMF) animation & JEM texture compatibility.");
        } catch (Throwable t) {
            LOGGER.warn("Entity Model Features detected, but reflection bridge could not bind: {}", t.toString());
            available = false;
        }
    }

    /**
     * Mounts ETF/EMF render state for {@code state} and triggers variant selection before
     * {@code model.setupAnim(state)}. Always close the returned scope in a {@code try}-with-resources.
     */
    public static Scope beginEntityCapture(EntityModel<?> model, EntityRenderState state) {
        ensureInit();
        if (!available || model == null || state == null) {
            return Scope.NOOP;
        }
        try {
            if (!holdsEtfRenderStateClass.isInstance(state)) {
                return Scope.NOOP;
            }
            Object etfState = etfGetStateMethod.invoke(state);
            if (etfState == null) {
                return Scope.NOOP;
            }

            etfStateMountMethod.invoke(null, etfState);

            Object mgr = emfManagerGetInstanceMethod.invoke(null);
            if (mgr != null) {
                long count = emfManagerRenderCountField.getLong(mgr);
                emfManagerRenderCountField.setLong(mgr, count + 1L);
            }
            emfStateIsMainPhaseField.setBoolean(null, true);
            emfStateIsLayerPhaseField.setBoolean(null, false);

            if (iEmfModelClass.isInstance(model) && Boolean.TRUE.equals(emfIsModelMethod.invoke(model))) {
                Object root = emfGetRootModelMethod.invoke(model);
                if (root != null) {
                    emfRootDoVariantCheckMethod.invoke(root, etfState);
                }
            }

            return () -> {
                try {
                    emfStateIsMainPhaseField.setBoolean(null, false);
                    emfStateIsLayerPhaseField.setBoolean(null, false);
                } catch (Throwable ignored) {
                }
                try {
                    etfStateUnMountMethod.invoke(null);
                } catch (Throwable ignored) {
                }
            };
        } catch (Throwable t) {
            LOGGER.debug("EMF beginEntityCapture failed: {}", t.toString());
            return Scope.NOOP;
        }
    }

    /**
     * Evaluates EMF JEM animation expressions (e.g. Fresh Animations) right after vanilla
     * {@code model.setupAnim(state)} has run.
     */
    public static void afterSetupAnim(EntityModel<?> model) {
        if (!available || model == null) {
            return;
        }
        try {
            if (iEmfModelClass.isInstance(model) && Boolean.TRUE.equals(emfIsModelMethod.invoke(model))) {
                Object root = emfGetRootModelMethod.invoke(model);
                if (root != null && Boolean.TRUE.equals(emfRootHasAnimationMethod.invoke(root))) {
                    emfRootAnimateNoPauseMethod.invoke(root);
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("EMF afterSetupAnim failed: {}", t.toString());
        }
    }

    /**
     * Returns EMF's top-level JEM texture override for {@code model}, if any.
     */
    public static @Nullable ResourceLocation getTopLevelTextureOverride(EntityModel<?> model) {
        if (!available || model == null) {
            return null;
        }
        try {
            if (iEmfModelClass.isInstance(model) && Boolean.TRUE.equals(emfIsModelMethod.invoke(model))) {
                Object root = emfGetRootModelMethod.invoke(model);
                if (root != null) {
                    Object tex = emfRootGetTopLevelTextureMethod.invoke(root);
                    if (tex instanceof ResourceLocation id) {
                        return id;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Returns EMF's per-part texture override on {@code part}, if any.
     */
    public static @Nullable ResourceLocation getPartTextureOverride(ModelPart part) {
        if (!available || part == null) {
            return null;
        }
        try {
            if (emfModelPartClass.isInstance(part)) {
                Object tex = emfPartTextureOverrideField.get(part);
                if (tex instanceof ResourceLocation id) {
                    return id;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
