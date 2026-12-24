package com.igrium.worldexport.test;

import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.entity.ModelParts;
import com.igrium.worldexport.particle.ParticleTrack;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class TransformAndParticleTest {

    private static void assertMatrixMatchesTRS(Matrix4f original) {
        Vector3f pos = new Vector3f();
        Quaternionf rot = new Quaternionf();
        Vector3f scale = new Vector3f();
        ModelParts.decomposeTransform(original, pos, rot, scale);

        Matrix4f rebuilt = new Matrix4f()
                .translation(pos)
                .rotate(rot)
                .scale(scale);

        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                assertEquals(original.get(c, r), rebuilt.get(c, r), 1e-4f,
                        "Mismatch at (" + c + "," + r + ") for pos=" + pos + " rot=" + rot + " scale=" + scale);
            }
        }
    }

    @Test
    public void testDecomposeVanillaAndBabyLivingRoot() {
        // Adult living entity: scale(1) * rotY(135 deg) * scale(-1, -1, 1) * translate(0, -1.501, 0)
        Matrix4f adult = new Matrix4f()
                .rotateY((float) Math.toRadians(135.0))
                .scale(-1f, -1f, 1f)
                .translate(0f, -1.501f, 0f);
        assertMatrixMatchesTRS(adult);

        // Baby mob: scale(0.5) * rotY(-42 deg) * scale(-1, -1, 1) * scale(0.9375) * translate(0, -1.501, 0)
        Matrix4f baby = new Matrix4f()
                .scale(0.5f, 0.5f, 0.5f)
                .rotateY((float) Math.toRadians(-42.0))
                .scale(-1f, -1f, 1f)
                .scale(0.9375f, 0.9375f, 0.9375f)
                .translate(0f, -1.501f, 0f);
        assertMatrixMatchesTRS(baby);

        // Mirrored negative-determinant EMF transform
        Matrix4f mirrored = new Matrix4f()
                .translate(0.25f, 1.1f, -0.3f)
                .rotateXYZ(0.3f, -0.7f, 0.2f)
                .scale(-1.2f, 0.8f, 1.5f);
        assertMatrixMatchesTRS(mirrored);
    }

    @Test
    public void testParticleTrackBinaryRoundTrip() throws Exception {
        ParticleTrack track = new ParticleTrack();
        ParticleTrack.ParticleLifetime lt = new ParticleTrack.ParticleLifetime(
                ParticleTrack.ATLAS_BLOCKS,
                (byte) (ParticleTrack.FLAG_TRANSLUCENT | ParticleTrack.FLAG_EMISSIVE),
                42
        );
        lt.addSample(1.5f, 2.25f, -3.75f, 0.12f, 0.5f, 0.1f, 0.2f, 0.15f, 0.25f, 1.0f, 0.5f, 0.0f, 0.8f);
        lt.addSample(1.6f, 2.50f, -3.80f, 0.10f, 0.7f, 0.1f, 0.2f, 0.15f, 0.25f, 1.0f, 0.4f, 0.0f, 0.5f);
        track.getParticles().add(lt);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            track.write(out);
        }

        ParticleTrack decoded = new ParticleTrack();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            decoded.read(in);
        }

        assertEquals(1, decoded.getParticles().size());
        ParticleTrack.ParticleLifetime outLt = decoded.getParticles().getFirst();
        assertEquals(ParticleTrack.ATLAS_BLOCKS, outLt.getAtlas());
        assertEquals(ParticleTrack.FLAG_TRANSLUCENT | ParticleTrack.FLAG_EMISSIVE, outLt.getFlags());
        assertEquals(42, outLt.getStartTick());
        assertEquals(2, outLt.getLength());
    }

    @Test
    public void testCapturedEntityEffectsAndDisplayName() {
        CapturedEntity ent = new CapturedEntity();
        ent.setDisplayNameIfAbsent("Oak Log");
        ent.setDisplayNameIfAbsent("Air");
        assertEquals("Oak Log", ent.getDisplayName());

        ent.markHurt(10);
        ent.markHurt(11);
        ent.markHurt(12);
        ent.markHurt(50);
        List<int[]> ranges = ent.getHurtRanges();
        assertEquals(2, ranges.size());
        assertArrayEquals(new int[]{10, 12}, ranges.get(0));
        assertArrayEquals(new int[]{50, 50}, ranges.get(1));
    }
}
