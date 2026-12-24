import json
import os
from typing import Any, Iterable, TypedDict, cast

from bpy.types import (
    Material,
    ShaderNodeBsdfPrincipled,
    ShaderNodeGroup,
    ShaderNodeTexImage,
    ShaderNodeTree,
)

from . import common
from .replay_types import ReplayImportContext


def process_materials(mats: Iterable[Material], context: ReplayImportContext):
    custom_props: dict[str, dict] = {}
    for root, _dirs, files in os.walk(context.replay_root):
        for file in files:
            if not file.endswith('.mtl.json'):
                continue

            with open(os.path.join(root, file), 'r', encoding='utf-8') as f:
                json_data: dict[str, dict] = json.load(f)

            for mat_name, mat_props in json_data.items():
                custom_props.setdefault(mat_name, {}).update(mat_props)

    for mat in mats:
        process_material(mat, custom_props.get(mat.name), context)


def process_material(mat: Material, custom_props: dict[str, Any] | None, context: ReplayImportContext):
    node_tree = mat.node_tree
    if not node_tree:
        return

    for node in node_tree.nodes:
        if node.type == 'TEX_IMAGE':
            cast(ShaderNodeTexImage, node).interpolation = 'Closest'

    if custom_props:
        apply_custom_props(mat, custom_props, context)


def apply_custom_props(mat: Material, custom_props: dict[str, Any], context: ReplayImportContext):
    render_mode = custom_props.get('renderMode')
    if isinstance(render_mode, str) and render_mode.lower() == 'blended':
        mat.surface_render_method = 'BLENDED'
    else:
        mat.surface_render_method = 'DITHERED'

    node_tree = mat.node_tree
    if not node_tree:
        return

    principled_node = common.find_principled_bsdf(node_tree)
    if not isinstance(principled_node, ShaderNodeBsdfPrincipled):
        print(f"Unable to find Principled BSDF node on material '{mat.name}'!")
        return

    grass_overlay = (
        float(custom_props.get('grassOverlayU', 0.0)),
        float(custom_props.get('grassOverlayV', 0.0)),
    )

    principled_inputs = principled_node.inputs
    if not principled_inputs:
        return

    if grass_overlay[0] or grass_overlay[1]:
        apply_grass_overlay(node_tree, principled_node, grass_overlay, context)
    elif custom_props.get('vertexTint'):  # Grass overlay handles its own tint
        vert_tint_node = cast(ShaderNodeGroup, node_tree.nodes.new('ShaderNodeGroup'))
        vert_tint_node.node_tree = context.prefabs.mul_vertex_color
        vert_tint_node.location = (-160.0, 300.0)

        color_socket = principled_node.inputs['Base Color']
        color_links = color_socket.links
        from_socket = color_links[0].from_socket if color_links else None
        if from_socket:
            node_tree.links.new(from_socket, vert_tint_node.inputs[0])
            node_tree.links.new(vert_tint_node.outputs[0], color_socket)

    if custom_props.get('glint'):
        apply_glint(node_tree, principled_node, context)

    spritesheet = custom_props.get('spritesheet')
    if spritesheet:
        apply_spritesheet(node_tree, spritesheet, context)

    # Wire Minecraft damage red overlay + Creeper white flash for living entity materials
    if custom_props.get('entityType'):
        apply_entity_damage_flash(node_tree, principled_node)

    # Wire block-breaking crack overlay (`destroy_stage_0..9.png`)
    if custom_props.get('blockBreak'):
        apply_block_break_material(mat, node_tree, principled_node)

    # Wire subtle emission on glowing animated textures (fire, soul fire, lava, magma, portal, firefly bush)
    if _is_emissive_animated_material(mat.name, custom_props):
        apply_emissive_glow(node_tree, principled_node, strength=1.8)


def _is_emissive_animated_material(name: str, custom_props: dict[str, Any]) -> bool:
    if not custom_props.get('spritesheet'):
        return False
    low = name.lower()
    return any(tok in low for tok in (
        'fire_0', 'fire_1', 'soul_fire_', 'campfire_fire', 'soul_campfire_fire',
        'lava_still', 'lava_flow', 'magma', 'firefly_bush_emissive', 'nether_portal',
    ))


def apply_emissive_glow(node_tree: ShaderNodeTree, principled: ShaderNodeBsdfPrincipled, strength: float = 1.8):
    em_color = principled.inputs.get('Emission Color')
    em_strength = principled.inputs.get('Emission Strength')
    color_in = principled.inputs.get('Base Color')
    if em_color is None or em_strength is None or color_in is None:
        return
    if not em_color.links and color_in.links:
        node_tree.links.new(color_in.links[0].from_socket, em_color)
    if not em_strength.links:
        em_strength.default_value = strength


def apply_block_break_material(mat: Material, node_tree: ShaderNodeTree, principled: ShaderNodeBsdfPrincipled):
    mat.surface_render_method = 'BLENDED'
    mat.use_backface_culling = True
    color_in = principled.inputs.get('Base Color')
    if color_in is not None and not color_in.links:
        color_in.default_value = (0.0, 0.0, 0.0, 1.0)
    spec = principled.inputs.get('Specular IOR Level')
    if spec is not None:
        spec.default_value = 0.0
    rough = principled.inputs.get('Roughness')
    if rough is not None:
        rough.default_value = 1.0


def _attr_factor_output(attr_node):
    if 'Factor' in attr_node.outputs:
        return attr_node.outputs['Factor']
    if 'Fac' in attr_node.outputs:
        return attr_node.outputs['Fac']
    return attr_node.outputs[2]


def apply_entity_damage_flash(node_tree: ShaderNodeTree, principled: ShaderNodeBsdfPrincipled):
    """Add per-object Minecraft red hurt flash (`mc_hurt_flash`) and white swell flash
    (`mc_white_flash`) driven by OBJECT-domain Attribute nodes so multiple entities sharing
    the same texture material flash independently.
    """
    nodes = node_tree.nodes
    links = node_tree.links
    if nodes.get('MC_HurtFlashAttr') is not None:
        return

    base_color_socket = principled.inputs.get('Base Color')
    if base_color_socket is None or not base_color_socket.links:
        return
    upstream_color = base_color_socket.links[0].from_socket

    # --- Red damage flash (matches Minecraft OverlayTexture red tint) ---
    hurt_attr = nodes.new('ShaderNodeAttribute')
    hurt_attr.name = 'MC_HurtFlashAttr'
    hurt_attr.attribute_type = 'OBJECT'
    hurt_attr.attribute_name = 'mc_hurt_flash'
    hurt_attr.location = (-440.0, 520.0)

    hurt_fac = nodes.new('ShaderNodeMath')
    hurt_fac.name = 'MC_HurtFlashScale'
    hurt_fac.operation = 'MULTIPLY'
    hurt_fac.inputs[1].default_value = 0.50
    hurt_fac.location = (-260.0, 520.0)
    links.new(_attr_factor_output(hurt_attr), hurt_fac.inputs[0])

    hurt_mix = nodes.new('ShaderNodeMix')
    hurt_mix.name = 'MC_HurtFlashMix'
    hurt_mix.data_type = 'RGBA'
    hurt_mix.blend_type = 'MIX'
    hurt_mix.clamp_factor = True
    hurt_mix.inputs['B'].default_value = (0.78, 0.02, 0.02, 1.0)
    hurt_mix.location = (-80.0, 440.0)
    links.new(hurt_fac.outputs['Value'], hurt_mix.inputs['Factor'])
    links.new(upstream_color, hurt_mix.inputs['A'])

    # --- White flash (Creeper swell / TNT) ---
    white_attr = nodes.new('ShaderNodeAttribute')
    white_attr.name = 'MC_WhiteFlashAttr'
    white_attr.attribute_type = 'OBJECT'
    white_attr.attribute_name = 'mc_white_flash'
    white_attr.location = (-440.0, 680.0)

    white_fac = nodes.new('ShaderNodeMath')
    white_fac.name = 'MC_WhiteFlashScale'
    white_fac.operation = 'MULTIPLY'
    white_fac.inputs[1].default_value = 0.70
    white_fac.location = (-260.0, 680.0)
    links.new(_attr_factor_output(white_attr), white_fac.inputs[0])

    white_mix = nodes.new('ShaderNodeMix')
    white_mix.name = 'MC_WhiteFlashMix'
    white_mix.data_type = 'RGBA'
    white_mix.blend_type = 'MIX'
    white_mix.clamp_factor = True
    white_mix.inputs['B'].default_value = (1.0, 1.0, 1.0, 1.0)
    white_mix.location = (80.0, 440.0)
    links.new(white_fac.outputs['Value'], white_mix.inputs['Factor'])
    links.new(hurt_mix.outputs['Result'], white_mix.inputs['A'])

    links.new(white_mix.outputs['Result'], base_color_socket)

    # Subtle self-illuminated red glow during hurt flash (only if Emission isn't already driven by glint)
    em_color = principled.inputs.get('Emission Color')
    em_strength = principled.inputs.get('Emission Strength')
    if em_color is not None and em_strength is not None and not em_color.links and not em_strength.links:
        em_color.default_value = (0.85, 0.04, 0.04, 1.0)
        em_scale = nodes.new('ShaderNodeMath')
        em_scale.name = 'MC_HurtEmissionScale'
        em_scale.operation = 'MULTIPLY'
        em_scale.inputs[1].default_value = 0.25
        em_scale.location = (-80.0, 200.0)
        links.new(_attr_factor_output(hurt_attr), em_scale.inputs[0])
        links.new(em_scale.outputs['Value'], em_strength)


def apply_grass_overlay(
    node_tree: ShaderNodeTree,
    principled: ShaderNodeBsdfPrincipled,
    overlay: tuple[float, float],
    context: ReplayImportContext,
):
    nodes = node_tree.nodes
    if not principled.inputs:
        return
    color_socket = principled.inputs['Base Color']
    color_links = color_socket.links
    if not color_links:
        return

    base_tex = color_links[0].from_node
    if not isinstance(base_tex, ShaderNodeTexImage):
        return
    base_tex.location = (-580, 480)

    overlay_tex = cast(ShaderNodeTexImage, nodes.new('ShaderNodeTexImage'))
    overlay_tex.image = base_tex.image
    overlay_tex.interpolation = base_tex.interpolation
    overlay_tex.extension = base_tex.extension
    overlay_tex.projection = base_tex.projection
    overlay_tex.location = (-580, 200)

    pre = cast(ShaderNodeGroup, nodes.new('ShaderNodeGroup'))
    pre.node_tree = context.prefabs.grass_tint_pre
    pre.location = (-900, 260)
    pre.inputs['Offset'].default_value = (overlay[0], -overlay[1], 0.0)

    post = cast(ShaderNodeGroup, nodes.new('ShaderNodeGroup'))
    post.node_tree = context.prefabs.grass_tint_post
    post.location = (-280, 280)

    links = node_tree.links
    links.new(pre.outputs['UV0'], base_tex.inputs['Vector'])
    links.new(pre.outputs['UV1'], overlay_tex.inputs['Vector'])
    links.new(base_tex.outputs['Color'], post.inputs['Color'])
    links.new(overlay_tex.outputs['Color'], post.inputs['Overlay'])
    links.new(overlay_tex.outputs['Alpha'], post.inputs['OverlayMask'])
    links.new(post.outputs['Result'], principled.inputs['Base Color'])


class SpritesheetData(TypedDict):
    frames: int
    frametime: int | None
    interpolate: bool


def apply_glint(
    node_tree: ShaderNodeTree,
    principled: ShaderNodeBsdfPrincipled,
    context: ReplayImportContext,
):
    nodes = node_tree.nodes
    if not principled.inputs:
        return

    group = cast(ShaderNodeGroup, nodes.new('ShaderNodeGroup'))
    group.node_tree = context.prefabs.glint
    group.location = (-500, -20)
    group.name = "Glint"

    divisor = (context.fps() * 200.0) / 30.0
    fcurve = group.inputs['W'].driver_add('default_value')
    driver = fcurve.driver
    driver.type = 'SCRIPTED'
    driver.expression = f'frame / {divisor}'

    links = node_tree.links
    links.new(group.outputs['Color'], principled.inputs['Emission Color'])
    links.new(group.outputs['Strength'], principled.inputs['Emission Strength'])

    color_socket = principled.inputs['Base Color']
    color_links = color_socket.links
    from_socket = color_links[0].from_socket if color_links else None
    if from_socket:
        links.new(from_socket, group.inputs['Texture'])


def apply_spritesheet(node_tree: ShaderNodeTree, data: SpritesheetData, context: ReplayImportContext) -> None:
    nodes = node_tree.nodes
    tex_nodes = [cast(ShaderNodeTexImage, node) for node in nodes if node.type == 'TEX_IMAGE']
    for node in tex_nodes:
        node.interpolation = 'Closest'
        node.extension = 'REPEAT'

    frames = max(1, int(data.get('frames') or 1))
    interp = bool(data.get('interpolate')) and context.settings.interp_spritesheets
    group = cast(ShaderNodeGroup, nodes.new('ShaderNodeGroup'))
    group.node_tree = context.prefabs.spritesheet_interp if interp else context.prefabs.spritesheet
    group.location = (-980, 180)
    group.name = "Spritesheet"
    group.inputs['Frames'].default_value = frames

    render = context.bl_context.scene.render
    frametime = max(1, int(data.get('frametime') or 1))

    fcurve = group.inputs['FrameIdx'].driver_add('default_value')
    driver = fcurve.driver
    driver.type = 'SCRIPTED'
    if interp:
        driver.expression = f'((frame * 20.0 * {render.fps_base}) / ({render.fps} * {frametime})) % {frames}'
    else:
        driver.expression = f'int((frame * 20.0 * {render.fps_base}) / ({render.fps} * {frametime})) % {frames}'

    out_socket = group.outputs['Vector']
    links = node_tree.links
    for node in tex_nodes:
        links.new(out_socket, node.inputs['Vector'])
