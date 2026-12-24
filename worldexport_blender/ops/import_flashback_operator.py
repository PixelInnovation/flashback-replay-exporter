"""Direct standalone Flashback (.zip / editor_states .json) importer operator for Blender 4.4–5.2+."""

import os
from typing import Any

import bpy
from bpy.props import BoolProperty, EnumProperty, FloatProperty, FloatVectorProperty, IntProperty, StringProperty
from bpy.types import Context, Operator
from bpy_extras.io_utils import ImportHelper

from .. import camera_importer, common
from ..flashback_direct import (
    evaluate_flashback_scene,
    find_editor_state_for_zip,
    load_editor_state_json,
    read_flashback_zip,
)
from ..flashback_direct.zip_reader import FlashbackRecording, export_voice_clips_wav


def _detect_first_camera_pos(editor_state: dict[str, Any] | None, scene_index: int) -> tuple[float, float, float] | None:
    if not editor_state:
        return None
    scenes = editor_state.get('scenes') or []
    if not (0 <= scene_index < len(scenes)):
        return None
    for tr in scenes[scene_index].get('keyframeTracks') or []:
        if not tr.get('enabled', True):
            continue
        tt = tr.get('keyframeType')
        kfs = tr.get('keyframesByTick') or {}
        if not kfs:
            continue
        first_kf = kfs[str(min(int(k) for k in kfs.keys()))]
        if tt == 'CAMERA' and isinstance(first_kf.get('position'), list):
            p = first_kf['position']
            return (float(p[0]), float(p[1]), float(p[2]))
        if tt == 'CAMERA_ORBIT' and isinstance(first_kf.get('center'), list):
            p = first_kf['center']
            return (float(p[0]), float(p[1]), float(p[2]))
    return None


def _import_entity_trajectories(
    recording: FlashbackRecording,
    camera_data: dict[str, Any],
    bl_context: Context,
    origin: tuple[float, float, float],
    max_entities: int = 64,
) -> int:
    """Create animated Blender Empties for entity/player trajectories decoded from `c*.flashback`."""
    scene = bl_context.scene
    if scene is None or not recording.entity_tracks:
        return 0

    time_warp = camera_importer.build_time_warp(camera_data)
    start_tick = int(camera_data.get('startTick', 0))
    end_tick = int(camera_data.get('endTick', recording.total_ticks))
    fps = float(camera_data.get('fps', 60.0))

    col = common.get_or_create_collection(scene.collection, "FlashbackTrajectories")
    ox, oy, oz = origin

    # Pick the dimension with the most entity samples
    primary_dim_name, dim_tracks = max(
        recording.entity_tracks.items(),
        key=lambda kv: sum(len(v) for v in kv[1].values()),
    )

    # Sort entities by number of samples inside [start_tick, end_tick] (most active first)
    ranked: list[tuple[int, list]] = []
    for eid, samples in dim_tracks.items():
        in_range = [s for s in samples if start_tick <= s.tick <= end_tick]
        if in_range:
            ranked.append((eid, in_range))
    ranked.sort(key=lambda pair: len(pair[1]), reverse=True)

    created = 0
    for eid, samples in ranked[:max_entities]:
        empty_name = f"Entity_{eid}"
        empty = bpy.data.objects.new(empty_name, None)
        empty.empty_display_type = 'ARROWS'
        empty.empty_display_size = 0.6
        empty.rotation_mode = 'QUATERNION'
        col.objects.link(empty)

        frames: list[float] = []
        lx: list[float] = []
        ly: list[float] = []
        lz: list[float] = []
        quats: list[tuple[float, float, float, float]] = []

        for s in samples:
            rel = float(s.tick - start_tick)
            f = time_warp.tick_to_frame(rel) if time_warp else (rel * fps / 20.0)
            bx, by, bz = common.convert_coords(s.x - ox, s.y - oy, s.z - oz)
            q_mc = common.mc_yaw_pitch_roll_to_quat(s.head_y_rot, s.pitch, 0.0)
            q_bl = common.mc_camera_quat_to_blender(q_mc.w, q_mc.x, q_mc.y, q_mc.z)
            frames.append(f)
            lx.append(bx)
            ly.append(by)
            lz.append(bz)
            quats.append((q_bl.w, q_bl.x, q_bl.y, q_bl.z))

        quats = common.enforce_quat_continuity(quats)
        empty.location = (lx[0], ly[0], lz[0])
        empty.rotation_quaternion = quats[0]

        _act, fcurves = common.create_action(empty, f'{empty_name}_Action', id_type='OBJECT')
        for idx, vals in enumerate((lx, ly, lz)):
            pf, pv = common.prune_collinear_samples(frames, vals, eps=1e-4)
            common.populate_fcurve(fcurves, 'location', idx, pf, pv, interpolation=1)
        for idx in range(4):
            pf, pv = common.prune_collinear_samples(frames, [q[idx] for q in quats], eps=1e-4)
            common.populate_fcurve(fcurves, 'rotation_quaternion', idx, pf, pv, interpolation=1)

        created += 1

    print(f"Imported {created} entity trajectory empties from dimension '{primary_dim_name}'")
    return created


def import_flashback_direct(
    filepath: str,
    bl_context: Context,
    editor_state_override: str = "",
    scene_index: int = -1,
    fps: float = 24.0,
    eye_height: float = 1.62,
    origin_mode: str = 'SCENE_ORIGIN',
    custom_origin: tuple[float, float, float] = (0.0, 0.0, 0.0),
    respect_speed_and_freeze: bool = True,
    use_realtime_interp: bool = True,
    import_environment: bool = True,
    import_markers: bool = True,
    import_entity_trajectories: bool = True,
    create_path_curve: bool = True,
    apply_scene_settings: bool = True,
    extract_voice_wav: bool = False,
) -> tuple[dict[str, Any], int]:
    """Import a Flashback `.zip` or `editor_states/<uuid>.json` directly into Blender."""
    scene = bl_context.scene
    if scene is None:
        raise RuntimeError("No active Blender scene.")

    ext = os.path.splitext(filepath)[1].lower()
    recording: FlashbackRecording | None = None
    editor_state: dict[str, Any] | None = None

    if ext == '.zip':
        recording = read_flashback_zip(
            filepath,
            parse_entities=import_entity_trajectories,
            parse_voice_chat=extract_voice_wav,
        )
        es_path = editor_state_override.strip() if editor_state_override else ""
        if not es_path and recording.uuid:
            found = find_editor_state_for_zip(filepath, recording.uuid)
            if found:
                es_path = found
        if es_path and os.path.isfile(es_path):
            editor_state = load_editor_state_json(es_path)
    else:
        editor_state = load_editor_state_json(filepath)
        # If editor_state lists `usedByPaths`, try to auto-locate the matching `.zip` for markers/entities!
        for candidate in (editor_state.get('usedByPaths') or []):
            if isinstance(candidate, str) and os.path.isfile(candidate) and candidate.lower().endswith('.zip'):
                try:
                    recording = read_flashback_zip(
                        candidate,
                        parse_entities=import_entity_trajectories,
                        parse_voice_chat=extract_voice_wav,
                    )
                    break
                except Exception:
                    pass

    resolved_scene_idx = scene_index if scene_index >= 0 else int((editor_state or {}).get('sceneIndex', 0))

    # Determine world origin offset
    if origin_mode == 'SCENE_ORIGIN':
        stored = scene.get('mc_replay_origin')
        if stored is not None and len(stored) == 3:
            origin = (float(stored[0]), float(stored[1]), float(stored[2]))
        else:
            origin = (0.0, 0.0, 0.0)
    elif origin_mode == 'FIRST_KEYFRAME':
        first_p = _detect_first_camera_pos(editor_state, resolved_scene_idx)
        origin = (round(first_p[0]), round(first_p[1]), round(first_p[2])) if first_p else (0.0, 0.0, 0.0)
    elif origin_mode == 'CUSTOM':
        origin = (float(custom_origin[0]), float(custom_origin[1]), float(custom_origin[2]))
    else:
        origin = (0.0, 0.0, 0.0)

    camera_data = evaluate_flashback_scene(
        editor_state=editor_state,
        recording=recording,
        scene_index=resolved_scene_idx,
        fps=fps,
        eye_height=eye_height,
        origin=origin,
        respect_speed_and_freeze=respect_speed_and_freeze,
        use_realtime_interp=use_realtime_interp,
    )

    camera_col = common.get_or_create_collection(scene.collection, "Camera")
    env_col = common.get_or_create_collection(scene.collection, "Environment")

    camera_importer.import_camera_track(
        camera_data,
        bl_context,
        camera_collection=camera_col,
        environment_collection=env_col,
        import_camera=True,
        import_environment=import_environment,
        import_markers=import_markers,
        apply_scene_settings=apply_scene_settings,
        create_path_curve=create_path_curve,
        optimize_cycles=True,
        camera_name='FlashbackCamera',
    )

    entity_count = 0
    if import_entity_trajectories and recording is not None:
        entity_count = _import_entity_trajectories(recording, camera_data, bl_context, origin)

    if extract_voice_wav and recording is not None and recording.voice_clips:
        wav_path = os.path.splitext(filepath)[0] + "_voicechat.wav"
        if export_voice_clips_wav(recording.voice_clips, wav_path):
            print(f"Exported Simple Voice Chat audio track to {wav_path}")

    return camera_data, entity_count


class WORLDEXPORT_OT_import_flashback_direct(Operator, ImportHelper):  # type: ignore
    """Directly import Flashback cameras, FOV, shake, speed ramps, sky, markers & entity trajectories from a Flashback .zip or editor_state .json (no Minecraft required)"""
    bl_idname = "worldexport.import_flashback_direct"
    bl_label = "Import Flashback Save / Camera"
    bl_options = {'REGISTER', 'UNDO'}

    filename_ext = ".zip"

    filter_glob: StringProperty(
        default="*.zip;*.json",
        options={'HIDDEN'},
        maxlen=255,
    )

    editor_state_path: StringProperty(
        name="Editor State JSON (Optional)",
        description="Optional path to flashback/editor_states/<uuid>.json if importing a .zip located outside your .minecraft folder",
        default="",
        subtype='FILE_PATH',
    )

    scene_index: IntProperty(
        name="Scene Index",
        description="-1 uses the active scene saved in EditorState; >= 0 selects a specific Flashback scene",
        default=-1,
        min=-1,
        max=64,
    )

    fps: FloatProperty(
        name="Output FPS",
        description="Framerate to evaluate Flashback camera keyframes and speed ramps at (default 24 FPS)",
        default=24.0,
        min=1.0,
        max=240.0,
    )

    eye_height: FloatProperty(
        name="Camera Eye Height",
        description="Standing player eye height offset added to Flashback CameraKeyframe Y (1.62 in vanilla Minecraft)",
        default=1.62,
        min=0.0,
        max=5.0,
    )

    origin_mode: EnumProperty(
        name="World Origin",
        description="How to align Minecraft world coordinates in Blender",
        items=(
            ('SCENE_ORIGIN', "Match Scene Replay Origin", "Align to the origin of an already-imported .replay world (or 0,0,0)"),
            ('FIRST_KEYFRAME', "Center on First Keyframe", "Place the first camera keyframe near Blender origin (0,0,0)"),
            ('WORLD_ZERO', "Minecraft World Origin (0,0,0)", "Keep raw Minecraft world coordinates"),
            ('CUSTOM', "Custom Origin", "Subtract a manual Minecraft world origin [X, Y, Z]"),
        ),
        default='SCENE_ORIGIN',
    )

    custom_origin: FloatVectorProperty(
        name="Custom MC Origin",
        description="Minecraft world coordinate [X, Y, Z] that maps to Blender (0, 0, 0)",
        size=3,
        default=(0.0, 0.0, 0.0),
    )

    respect_speed_and_freeze: BoolProperty(
        name="Speed Ramps & Freeze Frames",
        description="Evaluate Flashback SPEED, TIMELAPSE, and FREEZE keyframes using Flashback's exact Decimal128 scheduler",
        default=True,
    )

    use_realtime_interp: BoolProperty(
        name="Real-Time Spline Warping",
        description="Match Flashback's default RealTimeMapping so camera speed stays smooth across speed ramps",
        default=True,
    )

    import_environment: BoolProperty(
        name="Sun & Physical Sky",
        description="Create animated Minecraft Sun + Sky driven by TIME_OF_DAY keyframes",
        default=True,
    )

    import_markers: BoolProperty(
        name="Timeline Markers",
        description="Import markers from metadata.json onto Blender's timeline",
        default=True,
    )

    import_entity_trajectories: BoolProperty(
        name="Entity Trajectory Empties",
        description="Decode entity & player trajectories directly from c*.flashback chunks as animated Empties",
        default=True,
    )

    create_path_curve: BoolProperty(
        name="3D Camera Path Curve",
        description="Create a non-rendering 3D curve visualizing the camera path in the viewport",
        default=True,
    )

    apply_scene_settings: BoolProperty(
        name="Apply Scene FPS & Frame Range",
        description="Update scene FPS, resolution, frame range, and active camera",
        default=True,
    )

    extract_voice_wav: BoolProperty(
        name="Extract Voice Chat WAV",
        description="If Simple Voice Chat audio is recorded in the replay, save a synced WAV file beside the zip",
        default=False,
    )

    def execute(self, context):  # type: ignore
        try:
            cam_data, ent_count = import_flashback_direct(
                filepath=self.filepath,
                bl_context=context,
                editor_state_override=self.editor_state_path,
                scene_index=self.scene_index,
                fps=self.fps,
                eye_height=self.eye_height,
                origin_mode=self.origin_mode,
                custom_origin=tuple(self.custom_origin),
                respect_speed_and_freeze=self.respect_speed_and_freeze,
                use_realtime_interp=self.use_realtime_interp,
                import_environment=self.import_environment,
                import_markers=self.import_markers,
                import_entity_trajectories=self.import_entity_trajectories,
                create_path_curve=self.create_path_curve,
                apply_scene_settings=self.apply_scene_settings,
                extract_voice_wav=self.extract_voice_wav,
            )
            n_frames = len(cam_data.get('frames') or [])
            self.report({'INFO'}, f"Imported Flashback camera ({n_frames} frames, {ent_count} entity tracks).")
            return {'FINISHED'}
        except Exception as e:
            self.report({'ERROR'}, f"Failed to import Flashback file: {e}")
            return {'CANCELLED'}

    def draw(self, context):  # type: ignore
        layout = self.layout
        layout.use_property_split = False  # type: ignore
        layout.use_property_decorate = False  # type: ignore

        layout.prop(self, 'fps')  # type: ignore
        layout.prop(self, 'scene_index')  # type: ignore
        layout.prop(self, 'eye_height')  # type: ignore
        layout.prop(self, 'origin_mode')  # type: ignore
        if self.origin_mode == 'CUSTOM':
            layout.prop(self, 'custom_origin')  # type: ignore

        layout.separator()
        layout.prop(self, 'respect_speed_and_freeze')  # type: ignore
        layout.prop(self, 'use_realtime_interp')  # type: ignore
        layout.prop(self, 'import_environment')  # type: ignore
        layout.prop(self, 'import_markers')  # type: ignore
        layout.prop(self, 'import_entity_trajectories')  # type: ignore
        layout.prop(self, 'create_path_curve')  # type: ignore
        layout.prop(self, 'apply_scene_settings')  # type: ignore
        layout.prop(self, 'extract_voice_wav')  # type: ignore

        layout.separator()
        layout.prop(self, 'editor_state_path')  # type: ignore


def menu_func_import_flashback(self, context):
    self.layout.operator(
        WORLDEXPORT_OT_import_flashback_direct.bl_idname,
        text="Flashback Save / Camera (.zip, .json)",
    )


classes = (
    WORLDEXPORT_OT_import_flashback_direct,
)


def register():
    for cls in classes:
        bpy.utils.register_class(cls)
    bpy.types.TOPBAR_MT_file_import.append(menu_func_import_flashback)  # type: ignore


def unregister():
    bpy.types.TOPBAR_MT_file_import.remove(menu_func_import_flashback)  # type: ignore
    for cls in reversed(classes):
        bpy.utils.unregister_class(cls)
