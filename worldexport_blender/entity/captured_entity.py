import hashlib
import os.path
from typing import BinaryIO, Iterable

import bpy
from bpy.types import EditBone, Object

from .. import binary_io, common, obj_loader
from ..anim import timeline_bounds
from ..anim.animation_curve import AnimationCurve, TickToFrame
from ..anim.curve_types import AnimationProvider
from ..anim.timeline_bounds import TimelineRange
from ..mesh import mesh_utils
from ..replay_types import ReplayImportContext

ROOT_NAME = 'transform'
_BLENDER_MAX_NAME_BYTES = 63


def _build_safe_bone_name_map(names: Iterable[str]) -> dict[str, str]:
    """Build a deterministic bijective mapping from Minecraft/EMF model part paths to
    Blender-safe bone / vertex-group names guaranteed <= 63 UTF-8 bytes.

    Blender silently truncates bone and vertex-group names at 63 bytes, which previously
    broke deep EMF / Fresh Animations paths (e.g. `root/head/hat/EMF_headwear/...`).
    """
    mapping: dict[str, str] = {}
    used: set[str] = set()
    for raw in sorted(set(names)):
        raw_bytes = raw.encode('utf-8')
        if len(raw_bytes) <= _BLENDER_MAX_NAME_BYTES and raw not in used:
            mapping[raw] = raw
            used.add(raw)
            continue

        digest = hashlib.sha1(raw_bytes).hexdigest()[:8]
        leaf = raw.rsplit('/', 1)[-1]
        # Keep the readable leaf suffix + short unique hash inside 63 UTF-8 bytes
        max_leaf = _BLENDER_MAX_NAME_BYTES - len(digest) - 1
        trimmed_leaf = leaf
        while len(trimmed_leaf.encode('utf-8')) > max_leaf and trimmed_leaf:
            trimmed_leaf = trimmed_leaf[:-1]
        base = f"{trimmed_leaf}_{digest}" if trimmed_leaf else digest

        cand = base
        idx = 1
        while cand in used:
            suffix = f"_{idx}"
            prefix = base
            while len((prefix + suffix).encode('utf-8')) > _BLENDER_MAX_NAME_BYTES and prefix:
                prefix = prefix[:-1]
            cand = prefix + suffix
            idx += 1

        mapping[raw] = cand
        used.add(cand)

    return mapping


class CapturedEntity(AnimationProvider):
    """In-memory representation of a replay entity before it is realized as Blender datablocks."""

    name: str
    parents: dict[str, str]
    curves: dict[str, list[AnimationCurve]]
    hurt_ranges: list[tuple[int, int]]
    white_ranges: list[tuple[int, int]]
    bone_name_map: dict[str, str]
    armature: Object | None
    mesh: Object | None
    part_meshes: dict[str, Object]
    entity_ranges: list[TimelineRange]

    def __init__(self, name: str) -> None:
        self.name = name
        self.parents = {}
        self.curves = {}
        self.hurt_ranges = []
        self.white_ranges = []
        self.bone_name_map = {}
        self.armature = None
        self.mesh = None
        self.part_meshes = {}
        self.entity_ranges = []

    def _safe_name(self, raw: str) -> str:
        mapped = self.bone_name_map.get(raw)
        if mapped is not None:
            return mapped
        # Fallback for an unexpected OBJ group not listed in curves/parents
        if len(raw.encode('utf-8')) <= _BLENDER_MAX_NAME_BYTES:
            return raw
        digest = hashlib.sha1(raw.encode('utf-8')).hexdigest()[:8]
        leaf = raw.rsplit('/', 1)[-1][:50]
        return f"{leaf}_{digest}"

    def load_anim_file(self, entity_folder: str):
        path = os.path.join(entity_folder, self.name + '.anim')
        with open(path, 'rb') as f:
            read_anim_file(f, self.curves)

        all_part_names = set(self.curves.keys()) | set(self.parents.keys()) | set(self.parents.values())
        self.bone_name_map = _build_safe_bone_name_map(all_part_names)

        self.entity_ranges = timeline_bounds.merge_ranges(
            [TimelineRange.from_curve(r) for c in self.curves.values() for r in c]
        )

    def get_curves(self):
        return self.curves

    def get_split_parts(self) -> set[str]:
        """Determine which model parts (by mapped safe name) have visibility ranges strictly narrower than the entity."""
        split_parts: set[str] = set()
        for pname, pcurves in self.curves.items():
            if pname == ROOT_NAME:
                continue
            ranges = timeline_bounds.merge_ranges(TimelineRange.from_curve(c) for c in pcurves)
            if ranges_need_split(ranges, self.entity_ranges):
                split_parts.add(self._safe_name(pname))
        return split_parts

    def load_mesh(self, entity_folder: str, context: ReplayImportContext):
        path = os.path.join(entity_folder, self.name + '.obj')
        if not os.path.exists(path):
            return

        imported = obj_loader.load_obj_bundled(
            context.bl_context,
            path,
            import_vertex_groups=True,
            vgroup_name_mapper=self._safe_name,
        )
        if not imported:
            return

        self.mesh = imported.pop()
        split_parts = self.get_split_parts()
        if split_parts:
            self.part_meshes = mesh_utils.split_vertex_groups(self.mesh, lambda p: p in split_parts)

        for m in self.part_meshes.values():
            common.move_to_collection(m, context.entity_collection)

        if self.mesh and len(self.mesh.data.vertices) > 0:  # type: ignore
            common.move_to_collection(self.mesh, context.entity_collection)
        elif self.mesh:
            # All vertices were split into part meshes; drop empty container mesh
            empty_mesh = self.mesh.data
            bpy.data.objects.remove(self.mesh, do_unlink=True)
            if empty_mesh and empty_mesh.users == 0:
                bpy.data.meshes.remove(empty_mesh)
            self.mesh = None

        targets = ([self.mesh] if self.mesh else []) + list(self.part_meshes.values())
        for m in targets:
            # Initialize damage/white flash custom properties cleanly for object-domain shader attributes
            m['mc_hurt_flash'] = 0.0
            m['mc_white_flash'] = 0.0
            if self.armature:
                m.parent = self.armature
                if self.armature.type == 'ARMATURE':
                    mod = m.modifiers.new('Armature', 'ARMATURE')
                    mod.object = self.armature  # type: ignore

    def gen_armature(self, context: ReplayImportContext):
        use_local_root = context.settings.local_root_bone

        if len(self.curves) <= 1 and not use_local_root:
            empty_obj = bpy.data.objects.new(self.name, None)
            empty_obj.empty_display_size = 1.0
            empty_obj.rotation_mode = 'QUATERNION'
            context.entity_collection.objects.link(empty_obj)
            self.armature = empty_obj
            return

        armature = bpy.data.armatures.new(self.name)
        obj = bpy.data.objects.new(self.name, armature)
        obj.rotation_mode = 'QUATERNION'
        context.entity_collection.objects.link(obj)

        context.bl_context.view_layer.objects.active = obj  # type: ignore
        bpy.ops.object.mode_set(mode='OBJECT', toggle=False)
        bpy.ops.object.mode_set(mode='EDIT', toggle=False)

        edit_bones = armature.edit_bones
        bl_bones: dict[str, EditBone] = {}

        root_bone: EditBone | None = None
        if use_local_root:
            root_bone = edit_bones.new(ROOT_NAME)
            root_bone.head = [0.0, 0.0, 0.0]
            root_bone.tail = [0.0, 0.0, 0.25]
            bl_bones[ROOT_NAME] = root_bone

        for raw_name in self.curves.keys():
            if raw_name == ROOT_NAME:
                continue
            safe = self._safe_name(raw_name)
            bone = edit_bones.new(safe)
            bone.head = [0.0, 0.0, 0.0]
            bone.tail = [0.0, 0.0, 0.16]
            bl_bones[raw_name] = bone

        for raw_name, bone in list(bl_bones.items()):
            if raw_name == ROOT_NAME:
                continue
            parent_raw = self.parents.get(raw_name)
            parent = bl_bones.get(parent_raw) if parent_raw else None
            if parent is not None:
                bone.parent = parent
            elif root_bone is not None:
                bone.parent = root_bone

        bpy.ops.object.mode_set(mode='OBJECT', toggle=False)

        for pb in obj.pose.bones:
            pb.rotation_mode = 'QUATERNION'

        self.armature = obj

    def load(self, entity_folder: str, context: ReplayImportContext):
        self.load_anim_file(entity_folder)
        self.gen_armature(context)
        self.load_mesh(entity_folder, context)

    def apply_animation(self, context: ReplayImportContext):
        if self.armature is None:
            raise RuntimeError("Armature has not been generated yet!")

        action, fcurves = common.create_action(self.armature, f'{self.name}_action')
        use_local_root = context.settings.local_root_bone and self.armature.type == 'ARMATURE'
        use_warp = context.time_warp is not None and context.time_warp.is_non_uniform
        warp_pairs = context.time_warp.output_frame_replay_ticks() if use_warp and context.time_warp else []

        flattened_curves: dict[tuple[str, int], list[tuple[float, float]]] = {}

        for raw_part_name, curve_list in self.curves.items():
            safe_part_name = self._safe_name(raw_part_name)
            if raw_part_name == ROOT_NAME:
                data_prefix = f'pose.bones["{ROOT_NAME}"].' if use_local_root else ''
                pos_operator = common.convert_coords
                rot_operator = common.convert_rotation
            else:
                data_prefix = f'pose.bones["{safe_part_name}"].'
                pos_operator = None
                rot_operator = None

            # Sort curves chronologically before merging
            for curve in sorted(curve_list, key=lambda c: c.tick_offset):
                if use_warp:
                    key_map = curve.to_warped_key_arrays(data_prefix, warp_pairs, pos_operator, rot_operator)
                else:
                    key_map = curve.to_key_arrays(data_prefix, context.tick_to_frame, pos_operator, rot_operator)
                for ref, pairs in key_map.items():
                    flattened_curves.setdefault(ref, []).extend(pairs)

            part_mesh = self.part_meshes.get(safe_part_name)
            if part_mesh:
                ranges = timeline_bounds.merge_ranges(TimelineRange.from_curve(c) for c in curve_list)
                _apply_visibility_keyframes(part_mesh, ranges, context.tick_to_frame)

        # Write FCurves with optional collinear pruning
        clean = context.settings.clean_curves
        for (data_path, index), pairs in flattened_curves.items():
            if not pairs:
                continue
            pairs.sort(key=lambda item: item[0])
            # Deduplicate identical frame timestamps (keep last sample)
            dedup_f: list[float] = []
            dedup_v: list[float] = []
            for f, v in pairs:
                if dedup_f and abs(dedup_f[-1] - f) < 1e-6:
                    dedup_v[-1] = v
                else:
                    dedup_f.append(f)
                    dedup_v.append(v)

            if clean:
                dedup_f, dedup_v = common.prune_collinear_samples(dedup_f, dedup_v, eps=1e-5)

            common.populate_fcurve(fcurves, data_path, index, dedup_f, dedup_v, interpolation=1)

        if self.mesh:
            _apply_visibility_keyframes(self.mesh, self.entity_ranges, context.tick_to_frame)

        # Keyframe damage red flash & Creeper white flash on all mesh objects belonging to this entity
        if self.hurt_ranges or self.white_ranges:
            targets = ([self.mesh] if self.mesh else []) + list(self.part_meshes.values())
            for target_obj in targets:
                if self.hurt_ranges:
                    _apply_flash_keyframes(target_obj, 'mc_hurt_flash', self.hurt_ranges, context.tick_to_frame)
                if self.white_ranges:
                    _apply_flash_keyframes(target_obj, 'mc_white_flash', self.white_ranges, context.tick_to_frame)


def _apply_flash_keyframes(
    obj: Object,
    prop_name: str,
    inclusive_ranges: list[tuple[int, int]],
    tick_to_frame: TickToFrame,
):
    """Keyframe an object custom property `0.0 -> 1.0 -> 0.0` with CONSTANT interpolation."""
    frames: list[float] = []
    values: list[float] = []

    first_start = tick_to_frame(inclusive_ranges[0][0])
    if first_start > 0.0:
        frames.append(0.0)
        values.append(0.0)
    else:
        frames.append(first_start - 1.0)
        values.append(0.0)

    for start_t, end_t in inclusive_ranges:
        f_on = tick_to_frame(start_t)
        f_off = tick_to_frame(end_t + 1)
        frames.append(f_on)
        values.append(1.0)
        frames.append(f_off)
        values.append(0.0)

    _act, fcurves = common.get_or_create_action_fcurves(obj, f'{obj.name}_Effects', id_type='OBJECT')
    common.populate_fcurve(fcurves, f'["{prop_name}"]', 0, frames, values, interpolation=0)


def _apply_visibility_keyframes(obj: Object, ranges: Iterable[TimelineRange], tick_to_frame: TickToFrame):
    """Keyframe `obj` visible across each `[start_tick, end_tick)` range and hidden elsewhere."""
    first_range = True
    for r in ranges:
        start_frame = tick_to_frame(r.start_tick)
        end_frame = tick_to_frame(r.end_tick)

        if first_range:
            if r.start_tick > 0:
                common.add_vis_keyframe(obj, False, min(0.0, start_frame - 1.0))
            else:
                common.add_vis_keyframe(obj, False, start_frame - 1.0)
            first_range = False

        common.add_vis_keyframe(obj, True, start_frame)
        common.add_vis_keyframe(obj, False, end_frame)


def read_anim_file(f: BinaryIO, curves: dict[str, list[AnimationCurve]]):
    size = binary_io.read_int(f)
    for _ in range(size):
        name = binary_io.read_utf(f)
        curve = AnimationCurve()
        curve.read(f)
        curves.setdefault(name, []).append(curve)


def ranges_need_split(child: Iterable[TimelineRange], parent: Iterable[TimelineRange]) -> bool:
    """Return True if any parent range is not completely covered by a child range."""
    child_list = list(child)
    parent_list = list(parent)
    if not child_list or not parent_list:
        return False

    for prange in parent_list:
        if not any(crange.contains(prange) for crange in child_list):
            return True
    return False
