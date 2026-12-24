package com.igrium.worldexport.entity;

import com.igrium.worldexport.replay.MaterialHolder;
import lombok.Getter;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

public abstract class ModelAdapter<T extends Entity> {
    @Getter
    private final EntityRenderer<? super T> renderer;

    protected ModelAdapter(EntityRenderer<? super T> renderer) {
        this.renderer = renderer;
    }

    public abstract void capture(T entity, CapturedEntity capture, MaterialHolder materials, Vec3 offset, int tick);
}
