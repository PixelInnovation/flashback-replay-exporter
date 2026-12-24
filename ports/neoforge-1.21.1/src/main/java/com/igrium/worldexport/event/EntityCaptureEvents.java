package com.igrium.worldexport.event;

import com.igrium.worldexport.entity.EntityCapture;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class EntityCaptureEvents {
    private EntityCaptureEvents() {
    }

    /**
     * Called before an entity is captured during replay export.
     * Can be used to cancel entity capture by returning false.
     */
    public static final SimpleEvent<BeforeCaptureEntityCallback> BEFORE_CAPTURE_ENTITY =
            new SimpleEvent<>(listeners -> (capture, entity, tick) -> {
                for (var l : listeners) {
                    if (!l.beforeCaptureEntity(capture, entity, tick)) {
                        return false;
                    }
                }
                return true;
            });

    /**
     * Called before a block entity is captured during replay export.
     * Can be used to cancel entity capture by returning false.
     */
    public static final SimpleEvent<BeforeCaptureBlockEntityCallback> BEFORE_CAPTURE_BLOCK_ENTITY =
            new SimpleEvent<>(listeners -> (capture, entity, tick) -> {
                for (var l : listeners) {
                    if (!l.beforeCaptureBlockEntity(capture, entity, tick)) {
                        return false;
                    }
                }
                return true;
            });

    public static boolean fireBeforeCaptureEntity(EntityCapture capture, Entity entity, int tick) {
        for (var l : BEFORE_CAPTURE_ENTITY.listeners) {
            if (!l.beforeCaptureEntity(capture, entity, tick)) {
                return false;
            }
        }
        return true;
    }

    public static boolean fireBeforeCaptureBlockEntity(EntityCapture capture, BlockEntity blockEntity, int tick) {
        for (var l : BEFORE_CAPTURE_BLOCK_ENTITY.listeners) {
            if (!l.beforeCaptureBlockEntity(capture, blockEntity, tick)) {
                return false;
            }
        }
        return true;
    }

    public static final class SimpleEvent<T> {
        private final List<T> listeners = new CopyOnWriteArrayList<>();
        private final T invoker;

        public SimpleEvent(java.util.function.Function<List<T>, T> invokerFactory) {
            this.invoker = invokerFactory.apply(listeners);
        }

        public void register(T listener) {
            listeners.add(listener);
        }

        public T invoker() {
            return invoker;
        }
    }

    public interface BeforeCaptureEntityCallback {
        boolean beforeCaptureEntity(EntityCapture entityCapture, Entity entity, int tick);
    }

    public interface BeforeCaptureBlockEntityCallback {
        boolean beforeCaptureBlockEntity(EntityCapture entityCapture, BlockEntity blockEntity, int tick);
    }
}
