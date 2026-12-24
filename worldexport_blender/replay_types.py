from bisect import bisect_right
from dataclasses import dataclass, field
from typing import Sequence

from bpy.types import Collection, Context

from .prefabs import PrefabDatablocks


class TimeWarpMap:
    """Maps replay ticks to Blender output frames, supporting Flashback speed ramps,
    timelapses, freeze frames, and custom target FPS re-timing accurately.
    """

    def __init__(
        self,
        frames: Sequence[float],
        client_ticks: Sequence[float],
        tick_stride: int = 1,
        fps: float = 24.0,
    ) -> None:
        self.frames: list[float] = [float(f) for f in frames]
        self.client_ticks: list[float] = [float(t) for t in client_ticks]
        self.tick_stride: int = max(1, int(tick_stride))
        self.fps: float = max(1e-3, float(fps))

        # Detect whether client ticks deviate from uniform constant-rate playback
        self.is_non_uniform: bool = False
        if len(self.frames) >= 2:
            t0 = self.client_ticks[0]
            f0 = self.frames[0]
            expected_rate = 20.0 / self.fps
            for f, ct in zip(self.frames, self.client_ticks):
                expected = t0 + (f - f0) * expected_rate
                if abs(ct - expected) > 1e-2:
                    self.is_non_uniform = True
                    break

    def tick_to_frame(self, replay_tick: float) -> float:
        """Map a captured `replayTick` (already divided by `tick_stride`) to its first matching Blender frame."""
        target_client_tick = float(replay_tick) * self.tick_stride
        if not self.frames:
            return target_client_tick * self.fps / 20.0

        if target_client_tick <= self.client_ticks[0]:
            delta = target_client_tick - self.client_ticks[0]
            return self.frames[0] + delta * self.fps / 20.0

        if target_client_tick >= self.client_ticks[-1]:
            # Find the first frame that reached the final tick (handles trailing freeze frames)
            last_val = self.client_ticks[-1]
            idx = len(self.client_ticks) - 1
            while idx > 0 and self.client_ticks[idx - 1] >= last_val - 1e-6:
                idx -= 1
            delta = target_client_tick - last_val
            if abs(delta) <= 1e-6:
                return self.frames[idx]
            return self.frames[-1] + delta * self.fps / 20.0

        # Binary search for first index where client_ticks[idx] > target_client_tick
        hi = bisect_right(self.client_ticks, target_client_tick)
        lo = max(0, hi - 1)
        # Walk back across any plateau equal to target_client_tick so we return the start of a freeze
        while lo > 0 and abs(self.client_ticks[lo - 1] - target_client_tick) <= 1e-6:
            lo -= 1
        if abs(self.client_ticks[lo] - target_client_tick) <= 1e-6:
            return self.frames[lo]

        hi = min(len(self.client_ticks) - 1, hi)
        ct0 = self.client_ticks[lo]
        ct1 = self.client_ticks[hi]
        f0 = self.frames[lo]
        f1 = self.frames[hi]
        denom = ct1 - ct0
        if denom <= 1e-9:
            return f0
        alpha = (target_client_tick - ct0) / denom
        return f0 + (f1 - f0) * alpha

    def output_frame_replay_ticks(self) -> list[tuple[float, float]]:
        """Return `(blender_frame, fractional_replay_tick)` for every output frame."""
        inv_stride = 1.0 / float(self.tick_stride)
        return [(f, ct * inv_stride) for f, ct in zip(self.frames, self.client_ticks)]


@dataclass
class ReplayImportSettings:
    use_scene_framerate: bool = True
    """Scale imported keyframes based on the scene's framerate (1 frame = 1 tick when False)."""

    fps_mode: str = 'CUSTOM'
    """How to set scene FPS & timing: 'CUSTOM' (use target_fps, default 24), 'KEEP_SCENE', or 'MATCH_REPLAY'."""

    target_fps: float = 24.0
    """Target scene FPS when `fps_mode == 'CUSTOM'` (default 24.0 film speed)."""

    process_materials: bool = True
    """Run post-processing on materials (nearest filtering, vertex tints, grass overlay, glint, spritesheets, damage flash)."""

    import_world: bool = True
    """Import the block world and animated block update deltas."""

    merge_vertices: bool = False
    """Run an additional 'merge by distance' pass on imported world meshes."""

    import_entities: bool = True
    """Import entities, players, armor, held items, dropped items, and animated block entities."""

    import_particles: bool = True
    """Import captured Minecraft particle effects (block break crumbs, flames, smoke, crits, splashes, etc.)."""

    local_root_bone: bool = False
    """Animate a root bone inside the armature instead of the armature object transform."""

    clean_curves: bool = True
    """Prune redundant collinear keyframes from imported animation curves."""

    interp_spritesheets: bool = True
    """Allow animated textures (fire, water, etc.) to interpolate between frames."""

    import_camera: bool = True
    """Import camera animation (position, rotation, roll, shake, FOV) when camera.json is present."""

    import_environment: bool = True
    """Create animated Minecraft Sun + physical Sky rig driven by timeOfDay when camera.json is present."""

    import_markers: bool = True
    """Import Flashback markers as Blender timeline markers."""

    apply_scene_settings: bool = True
    """Apply FPS, resolution, frame range, and active camera from camera.json."""

    optimize_cycles: bool = True
    """Set Cycles transparent_max_bounces >= 32 and camera clip_end >= 5000m for clean Minecraft renders."""


@dataclass
class ReplayImportContext:
    replay_root: str

    bl_context: Context
    world_collection: Collection
    entity_collection: Collection

    prefabs: PrefabDatablocks

    settings: ReplayImportSettings = field(default_factory=ReplayImportSettings)
    camera_collection: Collection | None = None
    environment_collection: Collection | None = None
    particles_collection: Collection | None = None
    time_warp: TimeWarpMap | None = None
    replay_origin: tuple[int, int, int] = (0, 0, 0)
    tick_stride: int = 1
    active_camera: object | None = None

    def fps(self) -> float:
        scene = self.bl_context.scene
        if scene is not None:
            return scene.render.fps / float(scene.render.fps_base)
        return self.settings.target_fps

    def tick_to_frame(self, tick: float) -> float:
        """Return the global scene frame that a captured replay tick falls on."""
        if self.time_warp is not None:
            return self.time_warp.tick_to_frame(tick)
        scene = self.bl_context.scene
        if self.settings.use_scene_framerate and scene is not None:
            return float(tick) * self.tick_stride * scene.render.fps / float(scene.render.fps_base * 20.0)
        return float(tick)
