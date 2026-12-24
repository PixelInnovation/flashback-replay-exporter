package com.igrium.worldexport.event;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Called on the client when a block has been updated.
 */
@FunctionalInterface
public interface ClientBlockUpdatedEvent {

    EventBus<ClientBlockUpdatedEvent> EVENT = new EventBus<>();

    void onBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, Level world);

    final class EventBus<T> {
        private final List<T> listeners = new CopyOnWriteArrayList<>();

        public void register(T listener) {
            listeners.add(listener);
        }

        public void invoke(BlockPos pos, BlockState oldState, BlockState newState, Level world) {
            for (var listener : listeners) {
                ((ClientBlockUpdatedEvent) listener).onBlockUpdated(pos, oldState, newState, world);
            }
        }

        public ClientBlockUpdatedEvent invoker() {
            return this::invoke;
        }
    }
}
