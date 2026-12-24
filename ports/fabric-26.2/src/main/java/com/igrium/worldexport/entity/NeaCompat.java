package com.igrium.worldexport.entity;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Optional runtime bridge to NotEnoughAnimations (NEA).
 *
 * <p>NEA's {@code PlayerTransformer} caches {@code deltaTick} during {@code LevelRenderer.render()}.
 * When an exporter steps multiple client ticks between rendered progress frames, a stale
 * {@code deltaTick == 0.0f} causes NEA's angle-smoothing feedback loop to lock player limbs
 * mid-stride. Setting {@code deltaTick = 1.0f} immediately before tick-end entity capture
 * keeps player animations completely smooth and deterministic.
 */
public final class NeaCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/NeaCompat");

    private static boolean initialized = false;
    private static boolean available = false;

    private static Field loaderInstanceField;
    private static Field playerTransformerField;
    private static Method setDeltaTickMethod;

    private NeaCompat() {
    }

    private static void ensureInit() {
        if (initialized) {
            return;
        }
        initialized = true;
        if (!FabricLoader.getInstance().isModLoaded("notenoughanimations")) {
            return;
        }
        try {
            Class<?> loaderClass = Class.forName("dev.tr7zw.notenoughanimations.NEAnimationsLoader");
            loaderInstanceField = loaderClass.getField("INSTANCE");
            playerTransformerField = loaderClass.getField("playerTransformer");
            Class<?> transformerClass = Class.forName("dev.tr7zw.notenoughanimations.logic.PlayerTransformer");
            setDeltaTickMethod = transformerClass.getMethod("setDeltaTick", float.class);
            available = true;
            LOGGER.info("Enabled NotEnoughAnimations tick-sync compatibility.");
        } catch (Throwable t) {
            LOGGER.warn("NotEnoughAnimations detected, but reflection bridge could not bind: {}", t.toString());
            available = false;
        }
    }

    /**
     * Ensures NotEnoughAnimations evaluates at {@code deltaTick = 1.0f} (matching
     * {@link ModelAdapter#getAndUpdateRenderState}'s {@code partialTick = 1.0f}).
     */
    public static void prepareForCapture() {
        ensureInit();
        if (!available) {
            return;
        }
        try {
            Object loader = loaderInstanceField.get(null);
            if (loader != null) {
                Object transformer = playerTransformerField.get(loader);
                if (transformer != null) {
                    setDeltaTickMethod.invoke(transformer, 1.0f);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
