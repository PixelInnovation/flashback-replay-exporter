package com.igrium.worldexport.entity;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.replay.MaterialHolder;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

public class BasicModelAdapter<T extends Entity> extends ModelAdapter<T> {
    public BasicModelAdapter(EntityRenderer<? super T> renderer) {
        super(renderer);
    }

    @Override
    public void capture(T entity, CapturedEntity capture, MaterialHolder materials, Vec3 offset, int tick) {
        capture.setDisplayNameIfAbsent(entity.getName().getString());
        Vec3 pos = entity.position().add(offset);
        float yRot = (float) Math.toRadians(entity.getYRot());
        capture.addFrame(CapturedEntity.ROOT_NAME, tick, AnimationCurve.CurveFormat.POS_ROT,
                pos.toVector3f(), new Quaternionf().rotateY(yRot), null);
    }
}
