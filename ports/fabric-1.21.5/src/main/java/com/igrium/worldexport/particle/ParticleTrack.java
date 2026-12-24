package com.igrium.worldexport.particle;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import lombok.Getter;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Compact binary container for captured Minecraft particles ({@code particles.bin}, format v2.4+).
 * Each {@link ParticleLifetime} stores one contiguous tick span of a single quad particle
 * (position, half-size, roll, sprite UV sub-rect, RGBA tint, atlas ID, translucent/emissive flags).
 */
public class ParticleTrack {
    public static final int MAGIC = 0x57505254; // "WPRT"
    public static final byte FORMAT_VERSION = 1;

    public static final byte ATLAS_PARTICLES = 0;
    public static final byte ATLAS_BLOCKS = 1;
    public static final byte ATLAS_ITEMS = 2;

    public static final byte FLAG_TRANSLUCENT = 1 << 0;
    public static final byte FLAG_EMISSIVE = 1 << 1;

    @Getter
    private final List<ParticleLifetime> particles = new ArrayList<>();

    public boolean isEmpty() {
        return particles.isEmpty();
    }

    public static class ParticleLifetime {
        @Getter
        private final byte atlas;
        @Getter
        private final byte flags;
        @Getter
        private final int startTick;

        // 9 floats per sample: x, y, z, size, roll, u0, v0, u1, v1
        private final FloatArrayList floats = new FloatArrayList(36);
        // 4 unsigned bytes per sample: r, g, b, a
        private final ByteArrayList rgba = new ByteArrayList(16);
        @Getter
        private int length = 0;

        public ParticleLifetime(byte atlas, byte flags, int startTick) {
            this.atlas = atlas;
            this.flags = flags;
            this.startTick = startTick;
        }

        public int nextExpectedTick() {
            return startTick + length;
        }

        public void addSample(
                float x, float y, float z,
                float size, float roll,
                float u0, float v0, float u1, float v1,
                float r, float g, float b, float a
        ) {
            floats.add(x);
            floats.add(y);
            floats.add(z);
            floats.add(size);
            floats.add(roll);
            floats.add(u0);
            floats.add(v0);
            floats.add(u1);
            floats.add(v1);

            rgba.add(toUByte(r));
            rgba.add(toUByte(g));
            rgba.add(toUByte(b));
            rgba.add(toUByte(a));
            length++;
        }

        public void write(DataOutput out) throws IOException {
            out.writeByte(atlas);
            out.writeByte(flags);
            out.writeInt(startTick);
            out.writeInt(length);

            for (int i = 0; i < length; i++) {
                int fBase = i * 9;
                for (int k = 0; k < 9; k++) {
                    out.writeFloat(floats.getFloat(fBase + k));
                }
                int cBase = i * 4;
                out.writeByte(rgba.getByte(cBase));
                out.writeByte(rgba.getByte(cBase + 1));
                out.writeByte(rgba.getByte(cBase + 2));
                out.writeByte(rgba.getByte(cBase + 3));
            }
        }

        public static ParticleLifetime read(DataInput in) throws IOException {
            byte atlas = in.readByte();
            byte flags = in.readByte();
            int startTick = in.readInt();
            int length = in.readInt();

            ParticleLifetime lt = new ParticleLifetime(atlas, flags, startTick);
            for (int i = 0; i < length; i++) {
                float x = in.readFloat();
                float y = in.readFloat();
                float z = in.readFloat();
                float size = in.readFloat();
                float roll = in.readFloat();
                float u0 = in.readFloat();
                float v0 = in.readFloat();
                float u1 = in.readFloat();
                float v1 = in.readFloat();
                float r = (in.readUnsignedByte()) / 255.0f;
                float g = (in.readUnsignedByte()) / 255.0f;
                float b = (in.readUnsignedByte()) / 255.0f;
                float a = (in.readUnsignedByte()) / 255.0f;
                lt.addSample(x, y, z, size, roll, u0, v0, u1, v1, r, g, b, a);
            }
            return lt;
        }

        private static byte toUByte(float v) {
            return (byte) Math.clamp(Math.round(v * 255.0f), 0, 255);
        }
    }

    public void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeByte(FORMAT_VERSION);
        out.writeInt(particles.size());
        for (ParticleLifetime lt : particles) {
            lt.write(out);
        }
    }

    public void read(DataInput in) throws IOException {
        int magic = in.readInt();
        if (magic != MAGIC) {
            throw new IOException("Invalid particles.bin magic: 0x" + Integer.toHexString(magic));
        }
        byte ver = in.readByte();
        if (ver != FORMAT_VERSION) {
            throw new IOException("Unsupported particles.bin version: " + ver);
        }
        int count = in.readInt();
        particles.clear();
        for (int i = 0; i < count; i++) {
            particles.add(ParticleLifetime.read(in));
        }
    }
}
