"""Importer for `.replay` v2.3+ `camera.json` (and direct Flashback camera data):
camera transforms, vertical FOV lens, 3D trajectory curve, animated Minecraft Sun + physical Sky,
timeline markers, customizable FPS re-timing (default 24 FPS), scene settings, and TimeWarp mapping.
"""

import json
import math
import os
from typing import Any

import bpy
from bpy.types import Collection, Context, Object, Scene
from mathutils import Euler, Vector

from . import common
from .replay_types import TimeWarpMap

SENSOR_HEIGHT_MM = 24.0
SENSOR_WIDTH_MM = 36.0


def load_camera_json(replay_root: str) -> dict[str, Any] | None:
    path = os.path.join(replay_root, 'camera.json')
    if not os.path.exists(path):
        return None
    with open(path, 'r', encoding='utf-8') as f:
        return json.load(f)


def resolve_target_fps(
    scene: Scene,
    camera_data: dict[str, Any] | None,
    fps_mode: str,
    target_fps: float,
) -> float:
    """Resolve the effective Blender output FPS according to user import settings."""
    mode = (fps_mode or 'CUSTOM').upper()
    if mode == 'KEEP_SCENE':
        return max(1.0, float(scene.render.fps) / float(scene.render.fps_base or 1.0))
    if mode == 'MATCH_REPLAY':
        if camera_data and float(camera_data.get('fps', 0.0) or 0.0) > 0.0:
            return max(1.0, float(camera_data['fps']))
        return max(1.0, float(target_fps or 24.0))
    # Default: 'CUSTOM' (24.0 FPS film speed unless customized)
    return max(1.0, float(target_fps or 24.0))


def retime_camera_data(camera_data: dict[str, Any], target_fps: float) -> dict[str, Any]:
    """Resample `camera_data` cleanly from its recorded FPS onto `target_fps` while preserving
    exact 1:1 real-time duration, speed ramps, freeze frames, and SLERP camera rotation.

    Example: a 60 FPS `.replay` imported at 24 FPS maps frames `0..9431` (157.2s) onto
    frames `0..3772` at 24 FPS (157.2s) — completely eliminating slow-motion playback.
    """
    source_fps = float(camera_data.get('fps', 0.0) or 0.0)
    raw_frames = camera_data.get('frames') or []
    if source_fps <= 0.0 or not raw_frames or abs(source_fps - target_fps) < 1e-3:
        return camera_data

    scale = float(target_fps) / source_fps
    src_f = [float(item.get('frame', i)) for i, item in enumerate(raw_frames)]
    f_min = src_f[0]
    f_max = src_f[-1]

    out_start = int(round(f_min * scale))
    out_end = max(out_start, int(round(f_max * scale)))

    new_frames: list[dict[str, Any]] = []
    n_src = len(raw_frames)
    cursor = 0

    for f_out in range(out_start, out_end + 1):
        f_src = f_out / scale
        if f_src <= src_f[0]:
            item = dict(raw_frames[0])
            item['frame'] = f_out
            new_frames.append(item)
            continue
        if f_src >= src_f[-1]:
            item = dict(raw_frames[-1])
            item['frame'] = f_out
            new_frames.append(item)
            continue

        while cursor + 1 < n_src and src_f[cursor + 1] < f_src:
            cursor += 1
        i0 = cursor
        i1 = min(n_src - 1, cursor + 1)
        denom = src_f[i1] - src_f[i0]
        alpha = (f_src - src_f[i0]) / denom if denom > 1e-9 else 0.0

        a = raw_frames[i0]
        b = raw_frames[i1]

        pa = a.get('pos') or [0.0, 0.0, 0.0]
        pb = b.get('pos') or [0.0, 0.0, 0.0]
        pos = [
            float(pa[0]) + (float(pb[0]) - float(pa[0])) * alpha,
            float(pa[1]) + (float(pb[1]) - float(pa[1])) * alpha,
            float(pa[2]) + (float(pb[2]) - float(pa[2])) * alpha,
        ]

        ra = a.get('rot') or [1.0, 0.0, 0.0, 0.0]
        rb = b.get('rot') or [1.0, 0.0, 0.0, 0.0]
        q_interp = common.slerp_quat_tuple(
            (float(ra[0]), float(ra[1]), float(ra[2]), float(ra[3])),
            (float(rb[0]), float(rb[1]), float(rb[2]), float(rb[3])),
            alpha,
        )

        st_a = float(a.get('serverTick', 0.0))
        st_b = float(b.get('serverTick', st_a))
        ct_a = float(a.get('clientTick', st_a))
        ct_b = float(b.get('clientTick', st_b))
        fov_a = float(a.get('fov', 70.0))
        fov_b = float(b.get('fov', fov_a))
        tod_a = float(a.get('timeOfDay', 6000.0))
        tod_b = float(b.get('timeOfDay', tod_a))
        rain_a = float(a.get('rainLevel', 0.0))
        rain_b = float(b.get('rainLevel', rain_a))
        th_a = float(a.get('thunderLevel', 0.0))
        th_b = float(b.get('thunderLevel', th_a))

        new_frames.append({
            'frame': f_out,
            'serverTick': st_a + (st_b - st_a) * alpha,
            'clientTick': ct_a + (ct_b - ct_a) * alpha,
            'frozen': bool(a.get('frozen', False) and b.get('frozen', False)),
            'pos': pos,
            'rot': [q_interp[0], q_interp[1], q_interp[2], q_interp[3]],
            'fov': fov_a + (fov_b - fov_a) * alpha,
            'timeOfDay': tod_a + (tod_b - tod_a) * alpha,
            'rainLevel': rain_a + (rain_b - rain_a) * alpha,
            'thunderLevel': th_a + (th_b - th_a) * alpha,
        })

    new_markers = []
    for m in (camera_data.get('markers') or []):
        nm = dict(m)
        if 'frame' in nm:
            nm['frame'] = float(nm['frame']) * scale
        new_markers.append(nm)

    retimed = dict(camera_data)
    retimed['fps'] = float(target_fps)
    retimed['frames'] = new_frames
    retimed['markers'] = new_markers
    return retimed


def build_time_warp(camera_data: dict[str, Any] | None) -> TimeWarpMap | None:
    if not camera_data:
        return None
    raw_frames = camera_data.get('frames') or []
    if not raw_frames:
        return None
    frames = [float(item.get('frame', i)) for i, item in enumerate(raw_frames)]
    client_ticks = [float(item.get('clientTick', item.get('serverTick', 0.0))) for item in raw_frames]
    tick_stride = int(camera_data.get('tickStride', 1) or 1)
    fps = float(camera_data.get('fps', 24.0) or 24.0)
    return TimeWarpMap(frames, client_ticks, tick_stride=tick_stride, fps=fps)


def apply_scene_fps(scene: Scene, fps: float):
    if fps > 0.0:
        int_fps = max(1, int(round(fps)))
        scene.render.fps = int_fps
        scene.render.fps_base = float(int_fps) / fps if abs(int_fps - fps) > 1e-4 else 1.0


def apply_scene_render_settings(
    scene: Scene,
    camera_data: dict[str, Any],
    optimize_cycles: bool = True,
    apply_fps: bool = True,
):
    if apply_fps:
        fps = float(camera_data.get('fps', 0.0) or 0.0)
        if fps > 0.0:
            apply_scene_fps(scene, fps)

    res = camera_data.get('resolution')
    if isinstance(res, list) and len(res) == 2:
        w, h = int(res[0]), int(res[1])
        if w >= 16 and h >= 16:
            scene.render.resolution_x = w
            scene.render.resolution_y = h

    raw_frames = camera_data.get('frames') or []
    if raw_frames:
        f_min = int(math.floor(min(float(f.get('frame', 0)) for f in raw_frames)))
        f_max = int(math.ceil(max(float(f.get('frame', 0)) for f in raw_frames)))
        scene.frame_start = f_min
        scene.frame_end = max(f_min, f_max)

    if optimize_cycles:
        optimize_scene_for_minecraft(scene)


def optimize_scene_for_minecraft(scene: Scene):
    """Apply Minecraft-friendly defaults (deep Cycles transparent bounces for leaves/glass)."""
    if hasattr(scene, 'cycles'):
        try:
            if scene.cycles.transparent_max_bounces < 32:
                scene.cycles.transparent_max_bounces = 32
            if scene.cycles.max_bounces < 12:
                scene.cycles.max_bounces = 12
        except Exception:
            pass


def store_scene_replay_metadata(scene: Scene, origin: tuple[int, int, int], camera_data: dict[str, Any] | None = None):
    scene['mc_replay_origin'] = [int(origin[0]), int(origin[1]), int(origin[2])]
    if camera_data:
        if camera_data.get('replayUuid'):
            scene['mc_replay_uuid'] = str(camera_data['replayUuid'])
        if camera_data.get('replayName'):
            scene['mc_replay_name'] = str(camera_data['replayName'])
        if camera_data.get('sceneName'):
            scene['mc_replay_scene'] = str(camera_data['sceneName'])
        if camera_data.get('source'):
            scene['mc_replay_source'] = str(camera_data['source'])


def import_camera_track(
    camera_data: dict[str, Any],
    bl_context: Context,
    camera_collection: Collection,
    environment_collection: Collection | None = None,
    import_camera: bool = True,
    import_environment: bool = True,
    import_markers: bool = True,
    apply_scene_settings: bool = True,
    apply_fps: bool = True,
    create_path_curve: bool = True,
    optimize_cycles: bool = True,
    camera_name: str = 'FlashbackCamera',
) -> Object | None:
    scene = bl_context.scene
    if scene is None:
        return None

    if apply_scene_settings:
        apply_scene_render_settings(scene, camera_data, optimize_cycles=optimize_cycles, apply_fps=apply_fps)

    origin = camera_data.get('origin')
    if isinstance(origin, (list, tuple)) and len(origin) == 3:
        store_scene_replay_metadata(scene, (int(origin[0]), int(origin[1]), int(origin[2])), camera_data)

    raw_frames: list[dict[str, Any]] = camera_data.get('frames') or []
    cam_obj: Object | None = None

    if import_camera and raw_frames:
        cam_obj = _build_camera_object(
            raw_frames,
            camera_collection,
            camera_name=camera_name,
            create_path_curve=create_path_curve,
        )
        if apply_scene_settings and cam_obj is not None:
            scene.camera = cam_obj

    if import_environment and raw_frames and environment_collection is not None:
        _build_minecraft_sun_and_sky(scene, raw_frames, environment_collection)

    if import_markers:
        _import_timeline_markers(scene, camera_data.get('markers') or [])

    return cam_obj


def _build_camera_object(
    raw_frames: list[dict[str, Any]],
    camera_collection: Collection,
    camera_name: str,
    create_path_curve: bool,
) -> Object:
    cam_data = bpy.data.cameras.new(camera_name)
    cam_data.sensor_fit = 'VERTICAL'
    cam_data.sensor_height = SENSOR_HEIGHT_MM
    cam_data.sensor_width = SENSOR_WIDTH_MM
    cam_data.lens_unit = 'FOV'
    cam_data.clip_start = 0.05
    cam_data.clip_end = 5000.0

    cam_obj = bpy.data.objects.new(camera_name, cam_data)
    cam_obj.rotation_mode = 'QUATERNION'
    camera_collection.objects.link(cam_obj)

    frame_nums: list[float] = []
    loc_x: list[float] = []
    loc_y: list[float] = []
    loc_z: list[float] = []
    quats_bl: list[tuple[float, float, float, float]] = []
    lenses: list[float] = []

    for i, item in enumerate(raw_frames):
        f_num = float(item.get('frame', i))
        pos = item.get('pos') or [0.0, 0.0, 0.0]
        rot = item.get('rot') or [1.0, 0.0, 0.0, 0.0]
        fov = float(item.get('fov', 70.0))

        bx, by, bz = common.convert_coords(float(pos[0]), float(pos[1]), float(pos[2]))
        q_bl = common.mc_camera_quat_to_blender(float(rot[0]), float(rot[1]), float(rot[2]), float(rot[3]))

        frame_nums.append(f_num)
        loc_x.append(bx)
        loc_y.append(by)
        loc_z.append(bz)
        quats_bl.append((q_bl.w, q_bl.x, q_bl.y, q_bl.z))
        lenses.append(common.fov_to_lens_mm(fov, SENSOR_HEIGHT_MM))

    quats_bl = common.enforce_quat_continuity(quats_bl)

    cam_obj.location = (loc_x[0], loc_y[0], loc_z[0])
    cam_obj.rotation_quaternion = quats_bl[0]
    cam_data.lens = lenses[0]

    _obj_act, obj_fcurves = common.create_action(cam_obj, f'{camera_name}_Action', id_type='OBJECT')
    common.populate_fcurve(obj_fcurves, 'location', 0, frame_nums, loc_x, interpolation=1)
    common.populate_fcurve(obj_fcurves, 'location', 1, frame_nums, loc_y, interpolation=1)
    common.populate_fcurve(obj_fcurves, 'location', 2, frame_nums, loc_z, interpolation=1)
    common.populate_fcurve(obj_fcurves, 'rotation_quaternion', 0, frame_nums, [q[0] for q in quats_bl], interpolation=1)
    common.populate_fcurve(obj_fcurves, 'rotation_quaternion', 1, frame_nums, [q[1] for q in quats_bl], interpolation=1)
    common.populate_fcurve(obj_fcurves, 'rotation_quaternion', 2, frame_nums, [q[2] for q in quats_bl], interpolation=1)
    common.populate_fcurve(obj_fcurves, 'rotation_quaternion', 3, frame_nums, [q[3] for q in quats_bl], interpolation=1)

    _cam_act, cam_fcurves = common.create_action(cam_data, f'{camera_name}_LensAction', id_type='CAMERA')
    f_lens, v_lens = common.prune_collinear_samples(frame_nums, lenses, eps=1e-4)
    common.populate_fcurve(cam_fcurves, 'lens', 0, f_lens, v_lens, interpolation=1)

    if create_path_curve and len(frame_nums) >= 2:
        _build_camera_path_curve(
            camera_collection,
            f'{camera_name}_Path',
            list(zip(loc_x, loc_y, loc_z)),
        )

    return cam_obj


def _build_camera_path_curve(
    collection: Collection,
    name: str,
    points: list[tuple[float, float, float]],
) -> Object:
    curve_data = bpy.data.curves.new(name, type='CURVE')
    curve_data.dimensions = '3D'
    curve_data.bevel_depth = 0.0

    step = max(1, len(points) // 600)
    sampled = points[::step]
    if sampled[-1] != points[-1]:
        sampled.append(points[-1])

    spline = curve_data.splines.new('POLY')
    spline.points.add(len(sampled) - 1)
    flat = []
    for x, y, z in sampled:
        flat.extend((x, y, z, 1.0))
    spline.points.foreach_set('co', flat)

    curve_obj = bpy.data.objects.new(name, curve_data)
    curve_obj.hide_render = True
    collection.objects.link(curve_obj)
    return curve_obj


def minecraft_time_to_sun_angles(time_of_day: float) -> tuple[float, float, float]:
    phase = (float(time_of_day) % 24000.0) / 24000.0
    theta = phase * 2.0 * math.pi
    tilt = math.radians(6.0)
    sx = math.cos(theta)
    sy = -math.sin(tilt) * math.sin(theta)
    sz = math.cos(tilt) * math.sin(theta)

    horiz = math.hypot(sx, sy)
    elevation = math.atan2(sz, horiz)
    azimuth = math.atan2(sx, sy)

    if elevation <= -0.08:
        energy = 0.0
    elif elevation < 0.12:
        t = (elevation + 0.08) / 0.20
        energy = 4.0 * (t * t * (3.0 - 2.0 * t))
    else:
        energy = 4.0

    return elevation, azimuth, energy


def _pick_physical_sky_type(sky_node) -> str:
    available = {item.identifier for item in sky_node.bl_rna.properties['sky_type'].enum_items}
    for preferred in ('MULTIPLE_SCATTERING', 'SINGLE_SCATTERING', 'NISHITA', 'HOSEK_WILKIE'):
        if preferred in available:
            return preferred
    return next(iter(available))


def setup_minecraft_sun_and_sky(
    scene: Scene,
    environment_collection: Collection,
    time_of_day: float = 6000.0,
    rain_level: float = 0.0,
) -> tuple[Object, Any]:
    sun_name = 'MinecraftSun'
    sun_obj = bpy.data.objects.get(sun_name)
    if sun_obj is None or sun_obj.type != 'LIGHT':
        sun_data = bpy.data.lights.new(sun_name, type='SUN')
        sun_data.angle = math.radians(2.0)
        sun_obj = bpy.data.objects.new(sun_name, sun_data)
        environment_collection.objects.link(sun_obj)
    else:
        sun_data = sun_obj.data
        common.move_to_collection(sun_obj, environment_collection)

    sun_obj.rotation_mode = 'XYZ'
    elev, azim, energy = minecraft_time_to_sun_angles(time_of_day)
    rain_atten = max(0.15, 1.0 - 0.75 * max(0.0, min(1.0, rain_level)))
    sun_data.energy = energy * rain_atten

    sun_dir = Vector((
        math.cos(elev) * math.sin(azim),
        math.cos(elev) * math.cos(azim),
        math.sin(elev),
    ))
    sun_quat = sun_dir.to_track_quat('Z', 'Y')
    sun_obj.rotation_euler = sun_quat.to_euler('XYZ')

    world = scene.world
    if world is None:
        world = bpy.data.worlds.new('MinecraftSky')
        scene.world = world
    node_tree = common.ensure_node_tree(world)
    nodes = node_tree.nodes
    links = node_tree.links

    sky = nodes.get('MinecraftSkyTexture')
    bg = nodes.get('MinecraftSkyBackground')
    out = next((n for n in nodes if n.type == 'OUTPUT_WORLD'), None)

    if sky is None or bg is None or out is None:
        nodes.clear()
        out = nodes.new('ShaderNodeOutputWorld')
        out.location = (400, 0)
        bg = nodes.new('ShaderNodeBackground')
        bg.name = 'MinecraftSkyBackground'
        bg.location = (150, 0)
        sky = nodes.new('ShaderNodeTexSky')
        sky.name = 'MinecraftSkyTexture'
        sky.location = (-180, 0)
        sky.sky_type = _pick_physical_sky_type(sky)
        if hasattr(sky, 'sun_disc'):
            sky.sun_disc = True
        links.new(sky.outputs['Color'], bg.inputs['Color'])
        links.new(bg.outputs['Background'], out.inputs['Surface'])

    if hasattr(sky, 'sun_elevation'):
        sky.sun_elevation = max(-0.18, min(1.55, elev))
    if hasattr(sky, 'sun_rotation'):
        sky.sun_rotation = azim
    bg.inputs['Strength'].default_value = max(0.05, (0.35 + 0.65 * (energy / 4.0)) * rain_atten)

    return sun_obj, sky


def _build_minecraft_sun_and_sky(
    scene: Scene,
    raw_frames: list[dict[str, Any]],
    environment_collection: Collection,
):
    first = raw_frames[0]
    first_tod = float(first.get('timeOfDay', 6000))
    first_rain = float(first.get('rainLevel', 0.0))
    sun_obj, sky_node = setup_minecraft_sun_and_sky(
        scene, environment_collection, time_of_day=first_tod, rain_level=first_rain
    )

    tods = [float(f.get('timeOfDay', first_tod)) for f in raw_frames]
    rains = [float(f.get('rainLevel', first_rain)) for f in raw_frames]
    if max(tods) - min(tods) < 1e-3 and max(rains) - min(rains) < 1e-3:
        return

    frames: list[float] = []
    rot_x: list[float] = []
    rot_y: list[float] = []
    rot_z: list[float] = []
    energies: list[float] = []
    sky_elevs: list[float] = []
    sky_rots: list[float] = []

    prev_euler: Euler | None = None
    for i, item in enumerate(raw_frames):
        f_num = float(item.get('frame', i))
        elev, azim, energy = minecraft_time_to_sun_angles(tods[i])
        rain_atten = max(0.15, 1.0 - 0.75 * max(0.0, min(1.0, rains[i])))

        sun_dir = Vector((
            math.cos(elev) * math.sin(azim),
            math.cos(elev) * math.cos(azim),
            math.sin(elev),
        ))
        eu = sun_dir.to_track_quat('Z', 'Y').to_euler('XYZ', prev_euler) if prev_euler else sun_dir.to_track_quat('Z', 'Y').to_euler('XYZ')
        prev_euler = eu

        frames.append(f_num)
        rot_x.append(eu.x)
        rot_y.append(eu.y)
        rot_z.append(eu.z)
        energies.append(energy * rain_atten)
        sky_elevs.append(max(-0.18, min(1.55, elev)))
        sky_rots.append(azim)

    _act, obj_fcurves = common.create_action(sun_obj, 'MinecraftSun_Action', id_type='OBJECT')
    for idx, vals in enumerate((rot_x, rot_y, rot_z)):
        pf, pv = common.prune_collinear_samples(frames, vals, eps=1e-4)
        common.populate_fcurve(obj_fcurves, 'rotation_euler', idx, pf, pv, interpolation=1)

    _lact, light_fcurves = common.create_action(sun_obj.data, 'MinecraftSun_EnergyAction', id_type='LIGHT')
    pf, pv = common.prune_collinear_samples(frames, energies, eps=1e-3)
    common.populate_fcurve(light_fcurves, 'energy', 0, pf, pv, interpolation=1)

    world = scene.world
    if world and world.node_tree and sky_node and hasattr(sky_node, 'sun_elevation'):
        _wact, nt_fcurves = common.create_action(world.node_tree, 'MinecraftSky_Action', id_type='NODETREE')
        node_prefix = f'nodes["{sky_node.name}"].'
        pf_e, pv_e = common.prune_collinear_samples(frames, sky_elevs, eps=1e-4)
        common.populate_fcurve(nt_fcurves, node_prefix + 'sun_elevation', 0, pf_e, pv_e, interpolation=1)
        if hasattr(sky_node, 'sun_rotation'):
            pf_r, pv_r = common.prune_collinear_samples(frames, sky_rots, eps=1e-4)
            common.populate_fcurve(nt_fcurves, node_prefix + 'sun_rotation', 0, pf_r, pv_r, interpolation=1)


def _import_timeline_markers(scene: Scene, markers: list[dict[str, Any]]):
    for m in markers:
        name = str(m.get('name') or f"Marker @{m.get('tick', 0)}")
        frame = int(round(float(m.get('frame', 0.0))))
        scene.timeline_markers.new(name, frame=frame)
