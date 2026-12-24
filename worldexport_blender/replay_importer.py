import json
import os
import tempfile
import zipfile

import bpy
from bpy.types import Context, Scene

from . import camera_importer, common, material_merge, materials, particle_importer, prefabs, world_importer
from .entity import entity_loader
from .replay_types import ReplayImportContext, ReplayImportSettings

REPLAY_FORMAT_VERSION = (2, 4)
"""The replay format version this addon implements (see doc/ReplayFormat.md)."""


def read_replay_version(file: str, extract_zip: bool | None = None) -> tuple[int, int] | None:
    """Extract the `(major, minor)` format version from a `.replay` zip or directory."""
    if extract_zip is None:
        extract_zip = os.path.isfile(file)

    try:
        if extract_zip:
            with zipfile.ZipFile(file, 'r') as zf:
                raw = zf.read('meta.json')
        else:
            with open(os.path.join(file, 'meta.json'), 'r', encoding='utf-8') as f:
                raw = f.read()

        version = str(json.loads(raw)['version'])
        major, minor = version.split('.')
        return (int(major), int(minor))
    except Exception:
        return None


def _read_meta_origin(replay_root: str) -> tuple[int, int, int]:
    meta_path = os.path.join(replay_root, 'meta.json')
    if not os.path.exists(meta_path):
        return (0, 0, 0)
    try:
        with open(meta_path, 'r', encoding='utf-8') as f:
            meta = json.load(f)
        origin = meta.get('origin')
        if isinstance(origin, (list, tuple)) and len(origin) == 3:
            return (int(origin[0]), int(origin[1]), int(origin[2]))
    except Exception:
        pass
    return (0, 0, 0)


def import_replay(
    file: str,
    settings: ReplayImportSettings,
    bl_context: Context,
    extract_zip: bool | None = None,
):
    if extract_zip is None:
        extract_zip = os.path.isfile(file)

    if extract_zip:
        temp_dir = tempfile.TemporaryDirectory()
        replay_root = temp_dir.name
        with zipfile.ZipFile(file, 'r') as zf:
            zf.extractall(replay_root)
            print(f'Extracted replay file to {replay_root}')
    else:
        temp_dir = None
        replay_root = file

    try:
        existing_meshes = set(bpy.data.meshes)
        existing_tex = set(bpy.data.images)
        existing_mats = set(bpy.data.materials)

        scene: Scene | None = bl_context.scene
        if scene is None:
            return

        world_collection = common.get_or_create_collection(scene.collection, "World")
        entity_collection = common.get_or_create_collection(scene.collection, "Entities")
        camera_collection = common.get_or_create_collection(scene.collection, "Camera")
        environment_collection = common.get_or_create_collection(scene.collection, "Environment")
        particles_collection = common.get_or_create_collection(scene.collection, "Particles")

        origin = _read_meta_origin(replay_root)
        raw_camera_data = camera_importer.load_camera_json(replay_root)

        # Resolve target FPS (default 24 FPS customizable) & re-time camera_data cleanly BEFORE building TimeWarpMap!
        resolved_fps = camera_importer.resolve_target_fps(
            scene, raw_camera_data, settings.fps_mode, settings.target_fps
        )
        should_change_fps = settings.fps_mode != 'KEEP_SCENE'
        camera_data = (
            camera_importer.retime_camera_data(raw_camera_data, resolved_fps)
            if raw_camera_data is not None
            else None
        )

        time_warp = camera_importer.build_time_warp(camera_data)
        tick_stride = int(camera_data.get('tickStride', 1) or 1) if camera_data else 1

        # Apply FPS/resolution BEFORE importing world/entities/particles/spritesheets so drivers & curves match!
        if camera_data is not None and settings.apply_scene_settings:
            camera_importer.apply_scene_render_settings(
                scene, camera_data, optimize_cycles=settings.optimize_cycles, apply_fps=should_change_fps
            )
        else:
            if should_change_fps and settings.apply_scene_settings:
                camera_importer.apply_scene_fps(scene, resolved_fps)
            if settings.optimize_cycles:
                camera_importer.optimize_scene_for_minecraft(scene)

        camera_importer.store_scene_replay_metadata(scene, origin, camera_data)

        prefab_datablocks = prefabs.load(prefabs.prefab_file)

        context = ReplayImportContext(
            replay_root=replay_root,
            bl_context=bl_context,
            world_collection=world_collection,
            entity_collection=entity_collection,
            prefabs=prefab_datablocks,
            settings=settings,
            camera_collection=camera_collection,
            environment_collection=environment_collection,
            particles_collection=particles_collection,
            time_warp=time_warp,
            replay_origin=origin,
            tick_stride=tick_stride,
        )

        if settings.import_world:
            world_importer.import_world(context)

        if settings.import_entities:
            entity_loader.import_entities(context)

        if camera_data is not None:
            cam_obj = camera_importer.import_camera_track(
                camera_data,
                bl_context,
                camera_collection=camera_collection,
                environment_collection=environment_collection,
                import_camera=settings.import_camera,
                import_environment=settings.import_environment,
                import_markers=settings.import_markers,
                apply_scene_settings=settings.apply_scene_settings,
                apply_fps=should_change_fps,
                create_path_curve=True,
                optimize_cycles=settings.optimize_cycles,
            )
            context.active_camera = cam_obj

        if settings.import_particles:
            particle_importer.import_particles(context)

        new_meshes = set(bpy.data.meshes) - existing_meshes
        new_mats = set(bpy.data.materials) - existing_mats
        new_tex = set(bpy.data.images) - existing_tex

        material_merge.merge_duplicate_materials(new_meshes)

        orphaned_meshes = [m for m in new_meshes if m.users == 0]
        bpy.data.batch_remove(orphaned_meshes)

        orphaned_mats = [m for m in new_mats if m.users == 0]
        bpy.data.batch_remove(orphaned_mats)

        orphaned_tex = [t for t in new_tex if t.users == 0]
        bpy.data.batch_remove(orphaned_tex)

        surviving_mats = [m for m in new_mats if m not in orphaned_mats]
        if settings.process_materials:
            materials.process_materials(surviving_mats, context)

        if temp_dir is not None:
            for tex in new_tex:
                if tex not in orphaned_tex:
                    try:
                        tex.pack()
                    except Exception as e:
                        print(f"Warning: could not pack texture '{tex.name}': {e}")

        prefab_datablocks.clear_unused()
    finally:
        if temp_dir is not None:
            temp_dir.cleanup()
