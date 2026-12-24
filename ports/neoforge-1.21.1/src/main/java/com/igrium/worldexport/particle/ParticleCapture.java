package com.igrium.worldexport.particle;

import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Queue;

public class ParticleCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/ParticleCapture");

    @Getter @Setter @NonNull
    private AABB bounds;

    @Getter @Setter @NonNull
    private Vec3 globalOffset = Vec3.ZERO;

    @Getter
    private final ParticleTrack track = new ParticleTrack();

    private final Map<SingleQuadParticle, ParticleTrack.ParticleLifetime> activeTracks = new IdentityHashMap<>();

    public ParticleCapture(@NonNull AABB bounds) {
        this.bounds = bounds;
    }

    public void setGlobalOffset(Vec3i offset) {
        this.globalOffset = new Vec3(offset.getX(), offset.getY(), offset.getZ());
    }

    public void captureFrame(int tick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.particleEngine == null) {
            return;
        }

        Map<ParticleRenderType, Queue<Particle>> groups = mc.particleEngine.particles;
        if (groups == null || groups.isEmpty()) {
            return;
        }

        double ox = globalOffset.x;
        double oy = globalOffset.y;
        double oz = globalOffset.z;

        for (var entry : groups.entrySet()) {
            ParticleRenderType rt = entry.getKey();
            Queue<Particle> queue = entry.getValue();
            if (rt == null || queue == null || rt == ParticleRenderType.NO_RENDER || rt == ParticleRenderType.CUSTOM) {
                continue;
            }
            byte atlas = (rt == ParticleRenderType.TERRAIN_SHEET)
                    ? ParticleTrack.ATLAS_BLOCKS
                    : ParticleTrack.ATLAS_PARTICLES;
            boolean isTranslucent = (rt == ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT
                    || rt == ParticleRenderType.TERRAIN_SHEET);

            for (Particle raw : queue) {
                if (!(raw instanceof SingleQuadParticle p) || !p.isAlive()) {
                    continue;
                }
                if (!bounds.contains(p.x, p.y, p.z)) {
                    continue;
                }

                try {
                    float size = p.getQuadSize(1.0f);
                    float alpha = p.alpha;
                    if (size <= 0.001f || alpha <= 0.005f) {
                        continue;
                    }

                    byte flags = 0;
                    if (isTranslucent) {
                        flags |= ParticleTrack.FLAG_TRANSLUCENT;
                    }
                    int lightCoords = p.getLightColor(1.0f);
                    int blockLight = (lightCoords >> 4) & 0xF;
                    if (blockLight >= 14) {
                        flags |= ParticleTrack.FLAG_EMISSIVE;
                    }

                    ParticleTrack.ParticleLifetime lifetime = activeTracks.get(p);
                    if (lifetime == null
                            || lifetime.nextExpectedTick() != tick
                            || lifetime.getAtlas() != atlas) {
                        lifetime = new ParticleTrack.ParticleLifetime(atlas, flags, tick);
                        activeTracks.put(p, lifetime);
                        track.getParticles().add(lifetime);
                    }

                    lifetime.addSample(
                            (float) (p.x + ox),
                            (float) (p.y + oy),
                            (float) (p.z + oz),
                            size,
                            p.roll,
                            ((com.igrium.worldexport.mixin.AccessorSingleQuadParticle) p).invokeGetU0(),
                            ((com.igrium.worldexport.mixin.AccessorSingleQuadParticle) p).invokeGetV0(),
                            ((com.igrium.worldexport.mixin.AccessorSingleQuadParticle) p).invokeGetU1(),
                            ((com.igrium.worldexport.mixin.AccessorSingleQuadParticle) p).invokeGetV1(),
                            p.rCol,
                            p.gCol,
                            p.bCol,
                            alpha
                    );
                } catch (Throwable t) {
                    LOGGER.debug("Skipping unsupported particle {}: {}", p.getClass().getSimpleName(), t.toString());
                }
            }
        }
    }
}
