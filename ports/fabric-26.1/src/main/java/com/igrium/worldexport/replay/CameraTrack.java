package com.igrium.worldexport.replay;

import com.google.gson.annotations.JsonAdapter;
import com.igrium.worldexport.util.JsonAdapters;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Captured camera, timing, environment (time-of-day/weather), and timeline markers
 * stored as optional {@code camera.json} in {@code .replay} format v2.3+.
 */
@Getter
@Setter
public class CameraTrack {

    private @NonNull String source = "flashback";

    private double fps = 60.0;

    private int[] resolution = new int[]{1920, 1080};

    private int startTick = 0;

    private int endTick = 0;

    private int tickStride = 1;

    private @Nullable String replayUuid;

    private @Nullable String replayName;

    private @Nullable String sceneName;

    @JsonAdapter(JsonAdapters.BlockPosAdapter.class)
    private @NonNull BlockPos origin = BlockPos.ZERO;

    private final List<CameraFrame> frames = new ArrayList<>();

    private final List<ReplayMarkerData> markers = new ArrayList<>();

    /**
     * One evaluated output frame.
     *
     * @param frame        0-based output frame index.
     * @param serverTick   Replay-local server tick (relative to {@link #startTick}).
     * @param clientTick   Replay-local client tick (freezes during freeze-frame keyframes).
     * @param frozen       Whether the world tick rate is frozen on this frame.
     * @param pos          Camera eye position in replay-local Minecraft coordinates {@code [x, y, z]}.
     * @param rot          Minecraft {@code Camera.rotation()} quaternion {@code [w, x, y, z]} including roll &amp; shake.
     * @param fov          Vertical FOV in degrees.
     * @param timeOfDay    Minecraft world time-of-day ticks (typically {@code 0..24000}).
     * @param rainLevel    Rain intensity in {@code [0, 1]}.
     * @param thunderLevel Thunder intensity in {@code [0, 1]}.
     */
    public record CameraFrame(
            int frame,
            double serverTick,
            double clientTick,
            boolean frozen,
            double[] pos,
            float[] rot,
            float fov,
            long timeOfDay,
            float rainLevel,
            float thunderLevel
    ) {
    }

    /**
     * A timeline marker exported from the replay.
     *
     * @param tick     Original replay tick.
     * @param frame    Mapped output frame index.
     * @param name     Marker label / description.
     * @param position Optional replay-local Minecraft position {@code [x, y, z]}.
     * @param color    Optional RGB color floats {@code [r, g, b]} in {@code [0, 1]}.
     */
    public record ReplayMarkerData(
            int tick,
            double frame,
            String name,
            @Nullable double[] position,
            @Nullable float[] color
    ) {
    }
}
