package com.igrium.worldexport.particle;

import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.Vec3i;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Captures active Minecraft {@link SingleQuadParticle} instances (block-break crumbs, flames,
 * smoke, splashes, bubbles, crits, hearts, explosions, portal sparks, potion swirls, etc.)
 * into a {@link ParticleTrack}.
 */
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

        var groups = mc.particleEngine.particles;
        if (groups == null || groups.isEmpty()) {
            return;
        }

        double ox = globalOffset.x;
        double oy = globalOffset.y;
        double oz = globalOffset.z;

        for (ParticleGroup<?> group : groups.values()) {
            if (group == null || group.particles == null) {
                continue;
            }
            for (Particle raw : group.particles) {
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

                    SingleQuadParticle.Layer layer = p.getLayer();
                    byte atlas = resolveAtlas(layer != null ? layer.textureAtlasLocation() : null);

                    byte flags = 0;
                    if (layer != null && layer.translucent()) {
                        flags |= ParticleTrack.FLAG_TRANSLUCENT;
                    }
                    int lightCoords = p.getLightCoords(1.0f);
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
                            p.getU0(),
                            p.getV0(),
                            p.getU1(),
                            p.getV1(),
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

    @SuppressWarnings("deprecation")
    private static byte resolveAtlas(Identifier atlasLoc) {
        if (atlasLoc == null) {
            return ParticleTrack.ATLAS_PARTICLES;
        }
        if (AtlasIds.BLOCKS.equals(atlasLoc) || TextureAtlas.LOCATION_BLOCKS.equals(atlasLoc)) {
            return ParticleTrack.ATLAS_BLOCKS;
        }
        if (AtlasIds.ITEMS.equals(atlasLoc) || TextureAtlas.LOCATION_ITEMS.equals(atlasLoc)) {
            return ParticleTrack.ATLAS_ITEMS;
        }
        return ParticleTrack.ATLAS_PARTICLES;
    }
}
