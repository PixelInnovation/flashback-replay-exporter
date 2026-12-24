package com.igrium.worldexport.entity;

import net.minecraft.client.model.EntityModel;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

public final class EmfCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/EmfCompat");

    private static boolean initialized = false;
    private static boolean available = false;
    private static @Nullable Method afterSetupAnimMethod;

    private static void init() {
        if (initialized) return;
        initialized = true;
        try {
            Class.forName("traben.entity_model_features.EMF");
            available = true;
            LOGGER.info("Enabled Entity Model Features (EMF) compatibility.");
        } catch (Throwable ignored) {
            available = false;
        }
    }

    public static Scope beginEntityCapture(EntityModel<?> model, Entity entity) {
        init();
        return Scope.NOOP;
    }

    public static void afterSetupAnim(EntityModel<?> model) {
        if (!available) return;
        try {
            if (afterSetupAnimMethod == null) {
                for (Method m : model.getClass().getMethods()) {
                    if (m.getName().equals("animateNoPause") && m.getParameterCount() == 0) {
                        afterSetupAnimMethod = m;
                        break;
                    }
                }
            }
            if (afterSetupAnimMethod != null) {
                afterSetupAnimMethod.invoke(model);
            }
        } catch (Throwable ignored) {}
    }

    public static final class Scope implements AutoCloseable {
        public static final Scope NOOP = new Scope();
        @Override public void close() {}
    }

    private EmfCompat() {}
}
