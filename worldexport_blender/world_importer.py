import json
import os
from dataclasses import dataclass

import bmesh
from bpy.types import Mesh, Object

from . import common, obj_loader
from .replay_types import ReplayImportContext


@dataclass
class WorldMesh:
    name: str
    start_tick: int | None
    end_tick: int | None
    offset: tuple[float, float, float] = (0.0, 0.0, 0.0)
    """Mesh origin, in Minecraft coordinate space."""


def import_world(context: ReplayImportContext):
    json_path = os.path.join(context.replay_root, 'world.json')
    if not os.path.exists(json_path):
        return

    with open(json_path, 'r', encoding='utf-8') as file:
        world_json: dict[str, dict] = json.load(file)

    for name, meta in world_json.items():
        offset = meta.get('offset') or (0.0, 0.0, 0.0)
        mesh = WorldMesh(name, meta.get('startTick'), meta.get('endTick'), tuple(offset))
        _import_world_mesh(mesh, context)


def _import_world_mesh(mesh: WorldMesh, context: ReplayImportContext) -> Object | None:
    obj_path = os.path.join(context.replay_root, mesh.name + '.obj')
    if not os.path.exists(obj_path):
        return None

    imported = obj_loader.load_obj_native(obj_path)
    if not imported:
        return None
    obj = imported.pop()

    # Properly move imported world mesh into the World collection
    common.move_to_collection(obj, context.world_collection)

    # Optional additional merge-by-distance pass
    if context.settings.merge_vertices and obj.type == 'MESH' and isinstance(obj.data, Mesh):
        bm = bmesh.new()
        bm.from_mesh(obj.data)
        bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=0.001)
        bm.to_mesh(obj.data)
        bm.free()
        obj.data.update()

    # Section meshes are exported with section-local vertices; world.json holds their origin.
    obj.location = common.convert_coords(*mesh.offset)

    # Add visibility keyframes for time-bounded block-update delta meshes
    if mesh.start_tick is None and mesh.end_tick is None:
        return obj

    if mesh.start_tick is not None and mesh.start_tick > 0:
        common.add_vis_keyframe(obj, False, 0.0)
        common.add_vis_keyframe(obj, True, context.tick_to_frame(mesh.start_tick))
    else:
        common.add_vis_keyframe(obj, True, 0.0)

    if mesh.end_tick is not None:
        common.add_vis_keyframe(obj, False, context.tick_to_frame(mesh.end_tick + 1))

    return obj
