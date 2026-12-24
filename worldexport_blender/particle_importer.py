"""Camera-facing pooled billboard importer for `.replay` v2.4 `particles.bin`."""

from dataclasses import dataclass
import math
import os
import struct
from typing import BinaryIO

import bpy
from bpy.types import Collection, Image, Material, Mesh, Object

from . import common
from .replay_types import ReplayImportContext

PARTICLES_MAGIC = 0x57505254  # "WPRT"
PARTICLES_VERSION = 1

ATLAS_FILES = {
    0: 'particles.png',
    1: 'world.png',
    2: 'item.png',
}

FLAG_TRANSLUCENT = 1 << 0
FLAG_EMISSIVE = 1 << 1

# Limit pooled objects per bucket so extreme particle storms stay fast in Blender
MAX_SLOTS_PER_BUCKET = 512


@dataclass
class ParticleLifetime:
    atlas: int
    flags: int
    start_tick: int
    length: int
    # Parallel arrays of length `length`
    x: list[float]
    y: list[float]
    z: list[float]
    size: list[float]
    roll: list[float]
    u0: list[float]
    v0: list[float]
    u1: list[float]
    v1: list[float]
    r: list[float]
    g: list[float]
    b: list[float]
    a: list[float]

    @property
    def end_tick(self) -> int:
        return self.start_tick + self.length

    @property
    def translucent(self) -> bool:
        return bool(self.flags & FLAG_TRANSLUCENT)

    @property
    def emissive(self) -> bool:
        return bool(self.flags & FLAG_EMISSIVE)


def read_particles_bin(filepath: str) -> list[ParticleLifetime]:
    with open(filepath, 'rb') as f:
        return _parse_particles_stream(f)


def _parse_particles_stream(f: BinaryIO) -> list[ParticleLifetime]:
    header = f.read(9)
    if len(header) < 9:
        return []
    magic, version, count = struct.unpack('>IBi', header)
    if magic != PARTICLES_MAGIC or version != PARTICLES_VERSION:
        print(f"Warning: unrecognized particles.bin header (magic=0x{magic:08x}, ver={version})")
        return []

    out: list[ParticleLifetime] = []
    sample_struct = struct.Struct('>9f4B')
    sample_size = sample_struct.size

    for _ in range(max(0, count)):
        meta = f.read(10)
        if len(meta) < 10:
            break
        atlas, flags, start_tick, length = struct.unpack('>BBii', meta)
        if length <= 0:
            continue
        blob = f.read(length * sample_size)
        if len(blob) < length * sample_size:
            break

        xs: list[float] = []
        ys: list[float] = []
        zs: list[float] = []
        sizes: list[float] = []
        rolls: list[float] = []
        u0s: list[float] = []
        v0s: list[float] = []
        u1s: list[float] = []
        v1s: list[float] = []
        rs: list[float] = []
        gs: list[float] = []
        bs: list[float] = []
        as_: list[float] = []

        for x, y, z, sz, rl, u0, v0, u1, v1, rb, gb, bb, ab in sample_struct.iter_unpack(blob):
            xs.append(x)
            ys.append(y)
            zs.append(z)
            sizes.append(sz)
            rolls.append(rl)
            u0s.append(u0)
            v0s.append(v0)
            u1s.append(u1)
            v1s.append(v1)
            rs.append(rb / 255.0)
            gs.append(gb / 255.0)
            bs.append(bb / 255.0)
            as_.append(ab / 255.0)

        out.append(ParticleLifetime(
            atlas=atlas,
            flags=flags,
            start_tick=start_tick,
            length=length,
            x=xs, y=ys, z=zs,
            size=sizes, roll=rolls,
            u0=u0s, v0=v0s, u1=u1s, v1=v1s,
            r=rs, g=gs, b=bs, a=as_,
        ))
    return out


def _attr_factor_output(attr_node):
    if 'Factor' in attr_node.outputs:
        return attr_node.outputs['Factor']
    if 'Fac' in attr_node.outputs:
        return attr_node.outputs['Fac']
    return attr_node.outputs[2]


def _get_or_create_particle_quad_mesh() -> Mesh:
    name = 'MC_ParticleQuad_Mesh'
    existing = bpy.data.meshes.get(name)
    if existing is not None:
        return existing

    me = bpy.data.meshes.new(name)
    # Unit billboard quad in local XY plane (normal +Z faces active camera via COPY_ROTATION)
    verts = [
        (-1.0, -1.0, 0.0),
        (1.0, -1.0, 0.0),
        (1.0, 1.0, 0.0),
        (-1.0, 1.0, 0.0),
    ]
    faces = [(0, 1, 2, 3)]
    me.from_pydata(verts, [], faces)
    uv_layer = me.uv_layers.new(name='UVMap')
    uvs = [(0.0, 0.0), (1.0, 0.0), (1.0, 1.0), (0.0, 1.0)]
    for loop_idx, uv in enumerate(uvs):
        uv_layer.data[loop_idx].uv = uv
    me.update()
    return me


def _load_atlas_image(replay_root: str, atlas_id: int) -> Image | None:
    filename = ATLAS_FILES.get(atlas_id, 'particles.png')
    path = os.path.join(replay_root, filename)
    if not os.path.exists(path):
        return None
    # Reuse already-loaded image if matching filepath
    abs_path = os.path.abspath(path)
    for img in bpy.data.images:
        if img.filepath and os.path.abspath(bpy.path.abspath(img.filepath)) == abs_path:
            return img
    return bpy.data.images.load(path, check_existing=True)


def _create_particle_material(
    atlas_id: int,
    translucent: bool,
    emissive: bool,
    image: Image | None,
) -> Material:
    atlas_tag = {0: 'Particles', 1: 'Blocks', 2: 'Items'}.get(atlas_id, 'Particles')
    mat_name = f"MC_Particle_{atlas_tag}{'_Blend' if translucent else ''}{'_Emit' if emissive else ''}"
    existing = bpy.data.materials.get(mat_name)
    if existing is not None:
        return existing

    mat = bpy.data.materials.new(mat_name)
    mat.surface_render_method = 'BLENDED' if translucent else 'DITHERED'
    nt = common.ensure_node_tree(mat)
    nodes = nt.nodes
    links = nt.links
    nodes.clear()

    out = nodes.new('ShaderNodeOutputMaterial')
    out.location = (560.0, 0.0)

    bsdf = nodes.new('ShaderNodeBsdfPrincipled')
    bsdf.location = (240.0, 0.0)
    if 'Roughness' in bsdf.inputs:
        bsdf.inputs['Roughness'].default_value = 1.0
    if 'Specular IOR Level' in bsdf.inputs:
        bsdf.inputs['Specular IOR Level'].default_value = 0.0
    links.new(bsdf.outputs['BSDF'], out.inputs['Surface'])

    # Dynamic UV sub-rect mapped from object custom properties mc_uv_u0, mc_uv_v0, mc_uv_du, mc_uv_dv
    tex_coord = nodes.new('ShaderNodeTexCoord')
    tex_coord.location = (-980.0, 120.0)

    sep_uv = nodes.new('ShaderNodeSeparateXYZ')
    sep_uv.location = (-780.0, 120.0)
    links.new(tex_coord.outputs['UV'], sep_uv.inputs['Vector'])

    def _obj_attr(attr_name: str, y: float):
        a = nodes.new('ShaderNodeAttribute')
        a.attribute_type = 'OBJECT'
        a.attribute_name = attr_name
        a.location = (-780.0, y)
        return _attr_factor_output(a)

    u0_s = _obj_attr('mc_uv_u0', -40.0)
    v0_s = _obj_attr('mc_uv_v0', -160.0)
    du_s = _obj_attr('mc_uv_du', -280.0)
    dv_s = _obj_attr('mc_uv_dv', -400.0)

    u_ma = nodes.new('ShaderNodeMath')
    u_ma.operation = 'MULTIPLY_ADD'
    u_ma.location = (-520.0, 60.0)
    links.new(sep_uv.outputs['X'], u_ma.inputs[0])
    links.new(du_s, u_ma.inputs[1])
    links.new(u0_s, u_ma.inputs[2])

    v_ma = nodes.new('ShaderNodeMath')
    v_ma.operation = 'MULTIPLY_ADD'
    v_ma.location = (-520.0, -140.0)
    links.new(sep_uv.outputs['Y'], v_ma.inputs[0])
    links.new(dv_s, v_ma.inputs[1])
    links.new(v0_s, v_ma.inputs[2])

    comb_uv = nodes.new('ShaderNodeCombineXYZ')
    comb_uv.location = (-340.0, 0.0)
    links.new(u_ma.outputs['Value'], comb_uv.inputs['X'])
    links.new(v_ma.outputs['Value'], comb_uv.inputs['Y'])

    tex = nodes.new('ShaderNodeTexImage')
    tex.interpolation = 'Closest'
    tex.extension = 'CLIP'
    tex.location = (-160.0, 60.0)
    if image is not None:
        tex.image = image
    links.new(comb_uv.outputs['Vector'], tex.inputs['Vector'])

    obj_info = nodes.new('ShaderNodeObjectInfo')
    obj_info.location = (-160.0, 320.0)

    # Tint texture RGB with object color RGB
    mul_rgb = nodes.new('ShaderNodeMix')
    mul_rgb.data_type = 'RGBA'
    mul_rgb.blend_type = 'MULTIPLY'
    mul_rgb.inputs['Factor'].default_value = 1.0
    mul_rgb.location = (60.0, 220.0)
    links.new(tex.outputs['Color'], mul_rgb.inputs['A'])
    links.new(obj_info.outputs['Color'], mul_rgb.inputs['B'])
    links.new(mul_rgb.outputs['Result'], bsdf.inputs['Base Color'])

    # Combine texture Alpha * object Alpha
    mul_alpha = nodes.new('ShaderNodeMath')
    mul_alpha.operation = 'MULTIPLY'
    mul_alpha.location = (60.0, -60.0)
    links.new(tex.outputs['Alpha'], mul_alpha.inputs[0])
    links.new(obj_info.outputs['Alpha'], mul_alpha.inputs[1])
    links.new(mul_alpha.outputs['Value'], bsdf.inputs['Alpha'])

    if emissive and 'Emission Color' in bsdf.inputs and 'Emission Strength' in bsdf.inputs:
        links.new(mul_rgb.outputs['Result'], bsdf.inputs['Emission Color'])
        bsdf.inputs['Emission Strength'].default_value = 2.5

    return mat


def _pack_lifetimes_into_slots(
    lifetimes: list[ParticleLifetime],
    max_slots: int = MAX_SLOTS_PER_BUCKET,
) -> list[list[ParticleLifetime]]:
    """Greedily pack non-overlapping particle lifetimes into reusable billboard slots."""
    ordered = sorted(lifetimes, key=lambda lt: (lt.start_tick, lt.end_tick))
    slots: list[list[ParticleLifetime]] = []
    slot_end_ticks: list[int] = []

    for lt in ordered:
        placed = False
        # Leave at least a 1-tick gap so scale=0 transition frames never overlap
        for idx, end_t in enumerate(slot_end_ticks):
            if end_t + 1 <= lt.start_tick:
                slots[idx].append(lt)
                slot_end_ticks[idx] = lt.end_tick
                placed = True
                break
        if not placed:
            if len(slots) < max_slots:
                slots.append([lt])
                slot_end_ticks.append(lt.end_tick)
            # If exceeding max_slots simultaneously, drop shortest overflow gracefully
    return slots


def import_particles(context: ReplayImportContext) -> int:
    """Import `particles.bin` as pooled camera-facing billboard quads in the `Particles` collection."""
    bin_path = os.path.join(context.replay_root, 'particles.bin')
    if not os.path.exists(bin_path):
        return 0

    lifetimes = read_particles_bin(bin_path)
    if not lifetimes:
        return 0

    scene = context.bl_context.scene
    if scene is None:
        return 0

    particles_col = context.particles_collection or common.get_or_create_collection(scene.collection, 'Particles')
    quad_mesh = _get_or_create_particle_quad_mesh()
    target_cam = context.active_camera or scene.camera

    # Group lifetimes by (atlas, translucent, emissive) so each bucket shares ONE material
    buckets: dict[tuple[int, bool, bool], list[ParticleLifetime]] = {}
    for lt in lifetimes:
        buckets.setdefault((lt.atlas, lt.translucent, lt.emissive), []).append(lt)

    total_slots = 0
    tick_to_frame = context.tick_to_frame

    for (atlas_id, translucent, emissive), bucket_lts in buckets.items():
        img = _load_atlas_image(context.replay_root, atlas_id)
        mat = _create_particle_material(atlas_id, translucent, emissive, img)

        # Create a dedicated mesh copy with this bucket's material assigned (all slots in bucket share 1 mesh!)
        bucket_mesh = quad_mesh.copy()
        bucket_mesh.name = f"MC_ParticleQuad_{mat.name}"
        bucket_mesh.materials.clear()
        bucket_mesh.materials.append(mat)

        slots = _pack_lifetimes_into_slots(bucket_lts)
        print(f"Importing {len(bucket_lts)} particles ({mat.name}) packed into {len(slots)} billboard slots")

        for slot_idx, slot_lts in enumerate(slots):
            obj_name = f"{mat.name}_Slot_{slot_idx:03d}"
            obj = bpy.data.objects.new(obj_name, bucket_mesh)
            obj.rotation_mode = 'XYZ'
            obj.scale = (0.0, 0.0, 0.0)
            obj.color = (1.0, 1.0, 1.0, 1.0)
            obj['mc_uv_u0'] = 0.0
            obj['mc_uv_v0'] = 0.0
            obj['mc_uv_du'] = 1.0
            obj['mc_uv_dv'] = 1.0
            particles_col.objects.link(obj)

            # Camera-facing billboard constraint (local Z roll applied BEFORE copying camera orientation!)
            if isinstance(target_cam, Object):
                con = obj.constraints.new('COPY_ROTATION')
                con.target = target_cam
                con.mix_mode = 'AFTER'

            _animate_particle_slot(obj, slot_lts, tick_to_frame)
            total_slots += 1

    return total_slots


def _animate_particle_slot(obj: Object, slot_lts: list[ParticleLifetime], tick_to_frame):
    f_loc: list[float] = []
    lx: list[float] = []
    ly: list[float] = []
    lz: list[float] = []

    f_scale: list[float] = []
    sv: list[float] = []

    f_roll: list[float] = []
    rv: list[float] = []

    f_col: list[float] = []
    cr: list[float] = []
    cg: list[float] = []
    cb: list[float] = []
    ca: list[float] = []

    f_uv: list[float] = []
    u0_vals: list[float] = []
    v0_vals: list[float] = []
    du_vals: list[float] = []
    dv_vals: list[float] = []

    # Hidden before first spawn
    first_f = tick_to_frame(slot_lts[0].start_tick)
    pre_f = min(0.0, first_f - 1.0) if slot_lts[0].start_tick > 0 else first_f - 1.0
    f_scale.append(pre_f)
    sv.append(0.0)

    for lt in slot_lts:
        f_start = tick_to_frame(lt.start_tick)
        f_pre = f_start - 0.01

        # Park at spawn location with scale=0 right before appearing so there is zero streak between lifetimes
        bx0, by0, bz0 = common.convert_coords(lt.x[0], lt.y[0], lt.z[0])
        if f_scale[-1] < f_pre - 1e-4:
            f_scale.append(f_pre)
            sv.append(0.0)
        f_loc.append(f_pre)
        lx.append(bx0)
        ly.append(by0)
        lz.append(bz0)

        for i in range(lt.length):
            f = tick_to_frame(lt.start_tick + i)
            bx, by, bz = common.convert_coords(lt.x[i], lt.y[i], lt.z[i])

            f_loc.append(f)
            lx.append(bx)
            ly.append(by)
            lz.append(bz)

            f_scale.append(f)
            sv.append(lt.size[i])

            f_roll.append(f)
            rv.append(lt.roll[i])

            f_col.append(f)
            cr.append(lt.r[i])
            cg.append(lt.g[i])
            cb.append(lt.b[i])
            ca.append(lt.a[i])

            # Convert Minecraft top-left V to Blender bottom-left V
            bl_u0 = lt.u0[i]
            bl_du = lt.u1[i] - lt.u0[i]
            bl_v0 = 1.0 - lt.v1[i]
            bl_dv = lt.v1[i] - lt.v0[i]

            f_uv.append(f)
            u0_vals.append(bl_u0)
            v0_vals.append(bl_v0)
            du_vals.append(bl_du)
            dv_vals.append(bl_dv)

        # Collapse to scale=0 cleanly after final tick of this lifetime
        f_end = tick_to_frame(lt.end_tick)
        f_scale.append(f_end)
        sv.append(0.0)

    _act, fcurves = common.create_action(obj, f'{obj.name}_Action', id_type='OBJECT')

    for axis, vals in enumerate((lx, ly, lz)):
        common.populate_fcurve(fcurves, 'location', axis, f_loc, vals, interpolation=1)
    for axis in range(3):
        common.populate_fcurve(fcurves, 'scale', axis, f_scale, sv, interpolation=1)
    if any(abs(v) > 1e-5 for v in rv):
        common.populate_fcurve(fcurves, 'rotation_euler', 2, f_roll, rv, interpolation=1)

    for c_idx, c_vals in enumerate((cr, cg, cb, ca)):
        pf, pv = common.prune_collinear_samples(f_col, c_vals, eps=1e-3)
        common.populate_fcurve(fcurves, 'color', c_idx, pf, pv, interpolation=1)

    # UV sub-rects step discretely (CONSTANT) so sprite animation frames snap sharply!
    for prop, vals in (('mc_uv_u0', u0_vals), ('mc_uv_v0', v0_vals), ('mc_uv_du', du_vals), ('mc_uv_dv', dv_vals)):
        # Deduplicate consecutive identical values
        kf_f: list[float] = []
        kf_v: list[float] = []
        for f, v in zip(f_uv, vals):
            if not kf_v or abs(kf_v[-1] - v) > 1e-6:
                kf_f.append(f)
                kf_v.append(v)
        if kf_f:
            common.populate_fcurve(fcurves, f'["{prop}"]', 0, kf_f, kf_v, interpolation=0)
