"""Shared Blender 4.4–5.2+ helpers across the importer and Flashback tools."""

import math
from typing import Iterable, Sequence

import bpy
from bpy.types import Collection, FCurve, Object
from mathutils import Quaternion


# Proper rigid rotation R_x(+90 deg) mapping Minecraft right-handed Y-up (x, y, z)
# onto Blender right-handed Z-up (x, -z, y).
_Q_MC_TO_BL = Quaternion((1.0, 0.0, 0.0), math.pi * 0.5)


def create_action(id_data, name: str, id_type: str = 'OBJECT'):
    """Create a slotted action, assign it to `id_data`, and return `(action, fcurves)`.

    Blender 4.4+ actions are slotted (channelbags inside strips); legacy `Action.fcurves`
    was removed in Blender 5.0.
    """
    anim_data = id_data.animation_data or id_data.animation_data_create()
    action = bpy.data.actions.new(name=name)
    anim_data.action = action

    slot = action.slots.new(id_type=id_type, name=id_data.name)
    anim_data.action_slot = slot

    strip = action.layers.new("Layer").strips.new(type='KEYFRAME')
    return action, strip.channelbag(slot, ensure=True).fcurves


def get_or_create_action_fcurves(id_data, name: str, id_type: str = 'OBJECT'):
    """Return existing slotted fcurves for `id_data` or create a fresh slotted action."""
    anim_data = id_data.animation_data
    if anim_data and anim_data.action and anim_data.action_slot:
        action = anim_data.action
        if not action.layers:
            layer = action.layers.new("Layer")
        else:
            layer = action.layers[0]
        if not layer.strips:
            strip = layer.strips.new(type='KEYFRAME')
        else:
            strip = layer.strips[0]
        return action, strip.channelbag(anim_data.action_slot, ensure=True).fcurves
    return create_action(id_data, name, id_type=id_type)


def convert_coords(x: float, y: float, z: float) -> tuple[float, float, float]:
    """Convert Minecraft (X East, Y Up, Z South) to Blender (X East, Y North, Z Up)."""
    return (x, -z, y)


def convert_rotation(w: float, x: float, y: float, z: float) -> tuple[float, float, float, float]:
    """Convert a Minecraft entity root quaternion into Blender space (conjugation by R_x(+90))."""
    return (w, x, -z, y)


def mc_camera_quat_to_blender(w: float, x: float, y: float, z: float) -> Quaternion:
    """Convert Minecraft's `Camera.rotation()` quaternion (local -Z forward, +Y up)
    into a Blender Camera world quaternion (local -Z forward, +Y up).

    Because MC -> Blender world coordinate mapping is the proper rotation `R_x(+90 deg)`
    and both camera local frames match (-Z look, +Y up, +X right), this is exact:
        q_blender = q_Rx90 @ q_mc
    """
    q_mc = Quaternion((w, x, y, z))
    q_mc.normalize()
    q_bl = _Q_MC_TO_BL @ q_mc
    q_bl.normalize()
    return q_bl


def mc_yaw_pitch_roll_to_quat(yaw_deg: float, pitch_deg: float, roll_deg: float = 0.0) -> Quaternion:
    """Build Minecraft's `Camera.rotation()` quaternion matching `Camera.setRotation` + `CameraRotation`."""
    q_y = Quaternion((0.0, 1.0, 0.0), math.pi - math.radians(yaw_deg))
    q_x = Quaternion((1.0, 0.0, 0.0), -math.radians(pitch_deg))
    q_z = Quaternion((0.0, 0.0, 1.0), math.radians(roll_deg))
    q = q_y @ q_x @ q_z
    q.normalize()
    return q


def fov_to_lens_mm(fov_deg: float, sensor_height_mm: float = 24.0) -> float:
    """Convert vertical FOV in degrees to Blender focal length (mm) for `sensor_fit='VERTICAL'`."""
    clamped = max(0.5, min(179.0, float(fov_deg)))
    return sensor_height_mm / (2.0 * math.tan(math.radians(clamped) * 0.5))


def slerp_quat_tuple(
    q0: tuple[float, float, float, float],
    q1: tuple[float, float, float, float],
    t: float,
) -> tuple[float, float, float, float]:
    """Shortest-path SLERP between two `(w, x, y, z)` quaternions."""
    a = Quaternion(q0)
    b = Quaternion(q1)
    if a.magnitude > 0.0:
        a.normalize()
    if b.magnitude > 0.0:
        b.normalize()
    if a.dot(b) < 0.0:
        b = -b
    res = a.slerp(b, t)
    return (res.w, res.x, res.y, res.z)


def enforce_quat_continuity(quats: list[tuple[float, float, float, float]]) -> list[tuple[float, float, float, float]]:
    """Flip quaternion signs where needed so adjacent frames stay in the same hemisphere."""
    if not quats:
        return quats
    out: list[tuple[float, float, float, float]] = [quats[0]]
    pw, px, py, pz = quats[0]
    for w, x, y, z in quats[1:]:
        if pw * w + px * x + py * y + pz * z < 0.0:
            w, x, y, z = -w, -x, -y, -z
        out.append((w, x, y, z))
        pw, px, py, pz = w, x, y, z
    return out


def populate_fcurve(
    fcurves,
    data_path: str,
    index: int,
    frames: Sequence[float],
    values: Sequence[float],
    interpolation: int = 1,
) -> FCurve:
    """Create/replace an FCurve and bulk-write `(frame, value)` pairs via `foreach_set`.

    `interpolation`: 0 = CONSTANT, 1 = LINEAR, 2 = BEZIER.
    """
    existing = fcurves.find(data_path, index=index)
    if existing is not None:
        fcurves.remove(existing)
    curve = fcurves.new(data_path, index=index)
    n = len(frames)
    if n == 0:
        return curve

    co = [0.0] * (n * 2)
    co[0::2] = frames
    co[1::2] = values

    kp = curve.keyframe_points
    kp.add(n)
    kp.foreach_set('co', co)
    kp.foreach_set('interpolation', [interpolation] * n)
    curve.update()
    return curve


def prune_collinear_samples(
    frames: Sequence[float],
    values: Sequence[float],
    eps: float = 1e-5,
) -> tuple[list[float], list[float]]:
    """Remove interior samples that lie on the linear segment between their neighbors."""
    n = len(frames)
    if n <= 2:
        return list(frames), list(values)

    kept_f: list[float] = [frames[0]]
    kept_v: list[float] = [values[0]]

    for i in range(1, n - 1):
        f_prev, v_prev = kept_f[-1], kept_v[-1]
        f_curr, v_curr = frames[i], values[i]
        f_next, v_next = frames[i + 1], values[i + 1]

        df = f_next - f_prev
        if abs(df) <= 1e-9:
            if abs(v_curr - v_prev) > eps:
                kept_f.append(f_curr)
                kept_v.append(v_curr)
            continue

        t = (f_curr - f_prev) / df
        interp = v_prev + (v_next - v_prev) * t
        if abs(v_curr - interp) > eps:
            kept_f.append(f_curr)
            kept_v.append(v_curr)

    kept_f.append(frames[-1])
    kept_v.append(values[-1])
    return kept_f, kept_v


def add_vis_keyframe(obj: Object, visible: bool, frame: float):
    """Keyframe viewport & render visibility at `frame` with CONSTANT interpolation."""
    obj.hide_viewport = not visible
    obj.hide_render = not visible
    obj.keyframe_insert('hide_viewport', frame=frame)
    obj.keyframe_insert('hide_render', frame=frame)

    anim_data = obj.animation_data
    if anim_data and anim_data.action and anim_data.action_slot:
        for layer in anim_data.action.layers:
            for strip in layer.strips:
                channelbag = strip.channelbag(anim_data.action_slot)
                if not channelbag:
                    continue
                for fcurve in channelbag.fcurves:
                    if fcurve.data_path in ('hide_viewport', 'hide_render'):
                        for kp in fcurve.keyframe_points:
                            if abs(kp.co.x - frame) < 1e-4:
                                kp.interpolation = 'CONSTANT'


def get_or_create_collection(parent: Collection, name: str) -> Collection:
    """Find a child collection by `name` under `parent`, or create and link it."""
    existing = parent.children.get(name)
    if existing is not None:
        return existing
    col = bpy.data.collections.new(name)
    parent.children.link(col)
    return col


def move_to_collection(obj: Object, target: Collection):
    """Link `obj` to `target` and unlink it from all other collections."""
    if obj.name not in target.objects:
        target.objects.link(obj)
    for col in list(obj.users_collection):
        if col != target:
            col.objects.unlink(obj)


def ensure_node_tree(datablock):
    """Return `datablock.node_tree`, enabling `use_nodes` only when needed (avoids Blender 6.0 deprecation warning)."""
    tree = getattr(datablock, 'node_tree', None)
    if tree is None:
        datablock.use_nodes = True
        tree = datablock.node_tree
    return tree


def find_principled_bsdf(node_tree):
    """Locate the Principled BSDF node regardless of UI language/localization."""
    if node_tree is None:
        return None
    for node in node_tree.nodes:
        if node.type == 'BSDF_PRINCIPLED':
            return node
    return None
