"""3D Viewport `Flashback` N-Panel and cinematography tools for expanding Minecraft shots in Blender."""

import bpy
from bpy.props import FloatProperty, IntProperty
from bpy.types import Context, Operator, Panel
from mathutils import Vector

from .. import camera_importer, common


def _get_fcurves_for_id(id_data):
    anim = id_data.animation_data if id_data else None
    if not (anim and anim.action and anim.action_slot):
        return None
    for layer in anim.action.layers:
        for strip in layer.strips:
            bag = strip.channelbag(anim.action_slot)
            if bag:
                return bag.fcurves
    return None


class WORLDEXPORT_OT_extend_camera_shot(Operator):
    """Smoothly extend the active camera past the end of the Minecraft replay with tangent-matched Bezier motion so you can continue the shot outside Minecraft"""
    bl_idname = "worldexport.extend_camera_shot"
    bl_label = "Extend Camera Shot"
    bl_options = {'REGISTER', 'UNDO'}

    extra_frames: IntProperty(
        name="Extra Frames",
        description="Number of frames to append after the end of the imported shot",
        default=120,
        min=1,
        max=10000,
    )

    drift_scale: FloatProperty(
        name="Velocity Carry-Through",
        description="Fraction of the camera's ending velocity carried smoothly into the extended segment (0 = settle to stop, 1 = constant drift)",
        default=0.35,
        min=0.0,
        max=2.0,
    )

    def execute(self, context: Context):  # type: ignore
        scene = context.scene
        cam = scene.camera if scene else None
        if scene is None or cam is None or cam.type != 'CAMERA':
            self.report({'ERROR'}, "No active camera in scene.")
            return {'CANCELLED'}

        fcurves = _get_fcurves_for_id(cam)
        if fcurves is None:
            self.report({'ERROR'}, "Active camera has no animation action to extend.")
            return {'CANCELLED'}

        # Find end frame from existing location curves
        loc_curves = [fcurves.find('location', index=i) for i in range(3)]
        if not all(loc_curves):
            self.report({'ERROR'}, "Active camera is missing location F-curves.")
            return {'CANCELLED'}

        end_f = max(c.keyframe_points[-1].co.x for c in loc_curves if c and len(c.keyframe_points) > 0)
        new_end_f = end_f + float(self.extra_frames)

        # Sample outgoing velocity at the last 2 frames for smooth C1 tangent continuation
        dt = 1.0
        for axis, curve in enumerate(loc_curves):
            assert curve is not None
            val_end = curve.evaluate(end_f)
            val_prev = curve.evaluate(max(0.0, end_f - dt))
            vel = (val_end - val_prev) / dt
            target_val = val_end + vel * float(self.extra_frames) * self.drift_scale

            # Convert last imported keyframe to BEZIER and append smooth outgoing extension keyframe
            last_kp = curve.keyframe_points[-1]
            last_kp.interpolation = 'BEZIER'
            last_kp.handle_left_type = 'AUTO_CLAMPED'
            last_kp.handle_right_type = 'FREE'
            handle_dt = float(self.extra_frames) / 3.0
            last_kp.handle_right = (end_f + handle_dt, val_end + vel * handle_dt)

            new_kp = curve.keyframe_points.insert(new_end_f, target_val)
            new_kp.interpolation = 'BEZIER'
            new_kp.handle_left_type = 'AUTO_CLAMPED'
            new_kp.handle_right_type = 'AUTO_CLAMPED'
            curve.update()

        # Hold quaternion rotation smoothly across the extension (editable by user)
        rot_curves = [fcurves.find('rotation_quaternion', index=i) for i in range(4)]
        if all(rot_curves):
            for curve in rot_curves:
                assert curve is not None
                val_end = curve.evaluate(end_f)
                curve.keyframe_points[-1].interpolation = 'BEZIER'
                new_kp = curve.keyframe_points.insert(new_end_f, val_end)
                new_kp.interpolation = 'BEZIER'
                new_kp.handle_left_type = 'AUTO_CLAMPED'
                new_kp.handle_right_type = 'AUTO_CLAMPED'
                curve.update()

        scene.frame_end = max(scene.frame_end, int(round(new_end_f)))
        scene.frame_set(int(round(new_end_f)))
        self.report({'INFO'}, f"Extended '{cam.name}' by {self.extra_frames} frames (to frame {int(round(new_end_f))}).")
        return {'FINISHED'}


class WORLDEXPORT_OT_add_dof_target(Operator):
    """Create a Depth-of-Field focus empty for the active camera (snaps to selected object if any)"""
    bl_idname = "worldexport.add_dof_target"
    bl_label = "Add Camera DOF Target"
    bl_options = {'REGISTER', 'UNDO'}

    aperture_fstop: FloatProperty(
        name="F-Stop",
        default=2.8,
        min=0.1,
        max=64.0,
    )

    def execute(self, context: Context):  # type: ignore
        scene = context.scene
        cam = scene.camera if scene else None
        if scene is None or cam is None or cam.type != 'CAMERA':
            self.report({'ERROR'}, "No active camera in scene.")
            return {'CANCELLED'}

        cam_col = common.get_or_create_collection(scene.collection, "Camera")
        target = bpy.data.objects.new(f"{cam.name}_DOF_Target", None)
        target.empty_display_type = 'SPHERE'
        target.empty_display_size = 0.35
        cam_col.objects.link(target)

        # Snap to active selected non-camera object, or 8m in front of camera
        selected = context.active_object
        if selected is not None and selected != cam:
            target.location = selected.matrix_world.translation.copy()
            con = target.constraints.new('COPY_LOCATION')
            con.target = selected
        else:
            forward = cam.matrix_world.to_quaternion() @ Vector((0.0, 0.0, -1.0))
            target.location = cam.matrix_world.translation + forward * 8.0

        cam.data.dof.use_dof = True
        cam.data.dof.focus_object = target
        cam.data.dof.aperture_fstop = self.aperture_fstop

        self.report({'INFO'}, f"Attached DOF target '{target.name}' (f/{self.aperture_fstop:.1f}).")
        return {'FINISHED'}


class WORLDEXPORT_OT_setup_mc_sky(Operator):
    """Create or update a physical Minecraft Sun & Sky rig at the chosen time of day (0..24000)"""
    bl_idname = "worldexport.setup_mc_sky"
    bl_label = "Setup Minecraft Sun & Sky"
    bl_options = {'REGISTER', 'UNDO'}

    time_of_day: IntProperty(
        name="Time of Day",
        description="Minecraft day ticks: 0=Sunrise, 6000=Noon, 11200=Golden Hour, 12000=Sunset, 18000=Midnight",
        default=11200,
        min=0,
        max=24000,
    )

    def execute(self, context: Context):  # type: ignore
        scene = context.scene
        if scene is None:
            return {'CANCELLED'}
        env_col = common.get_or_create_collection(scene.collection, "Environment")
        camera_importer.setup_minecraft_sun_and_sky(scene, env_col, time_of_day=float(self.time_of_day))
        self.report({'INFO'}, f"Updated Minecraft Sun & Sky to tick {self.time_of_day}.")
        return {'FINISHED'}


class WORLDEXPORT_OT_optimize_mc_scene(Operator):
    """Optimize Cycles bounces, camera clip range, and pixel-sharp texture filtering for Minecraft scenes"""
    bl_idname = "worldexport.optimize_mc_scene"
    bl_label = "Optimize Scene for Minecraft"
    bl_options = {'REGISTER', 'UNDO'}

    def execute(self, context: Context):  # type: ignore
        scene = context.scene
        if scene is None:
            return {'CANCELLED'}

        camera_importer.optimize_scene_for_minecraft(scene)

        if scene.camera and scene.camera.type == 'CAMERA':
            scene.camera.data.clip_end = max(scene.camera.data.clip_end, 5000.0)

        fixed_tex = 0
        for mat in bpy.data.materials:
            if not mat.node_tree:
                continue
            for node in mat.node_tree.nodes:
                if node.type == 'TEX_IMAGE' and node.interpolation != 'Closest':
                    node.interpolation = 'Closest'
                    fixed_tex += 1

        self.report({'INFO'}, f"Optimized scene (transparent bounces >=32, clip_end >=5000m, {fixed_tex} textures set to Closest).")
        return {'FINISHED'}


class VIEW3D_PT_flashback_shot_tools(Panel):
    bl_label = "Flashback Replay Tools"
    bl_idname = "VIEW3D_PT_flashback_shot_tools"
    bl_space_type = 'VIEW_3D'
    bl_region_type = 'UI'
    bl_category = 'Flashback'

    def draw(self, context: Context):  # type: ignore
        layout = self.layout
        scene = context.scene

        col = layout.column(align=True)
        col.label(text="Import", icon='IMPORT')
        col.operator("worldexport.import_replay", text="Full Replay (.replay)", icon='WORLD_DATA')
        col.operator("worldexport.import_flashback_direct", text="Flashback Camera / Save (.zip / .json)", icon='CAMERA_DATA')

        if scene is not None:
            origin = scene.get('mc_replay_origin')
            if origin is not None and len(origin) == 3:
                box = layout.box()
                box.label(text="Synced Replay Origin", icon='EMPTY_AXIS')
                box.label(text=f"MC Origin: ({origin[0]}, {origin[1]}, {origin[2]})")
                if scene.get('mc_replay_name'):
                    box.label(text=f"Replay: {scene['mc_replay_name']}")

        layout.separator()
        col2 = layout.column(align=True)
        col2.label(text="Expand Shot", icon='CON_CAMERASOLVER')
        col2.operator("worldexport.extend_camera_shot", text="Extend Camera Past Shot", icon='CURVE_BEZCURVE')
        col2.operator("worldexport.add_dof_target", text="Add Depth-of-Field Target", icon='PIVOT_ACTIVE')

        layout.separator()
        col3 = layout.column(align=True)
        col3.label(text="Lighting & Render", icon='LIGHT_SUN')
        row = col3.row(align=True)
        op_sunrise = row.operator("worldexport.setup_mc_sky", text="Sunrise")
        op_sunrise.time_of_day = 200
        op_noon = row.operator("worldexport.setup_mc_sky", text="Noon")
        op_noon.time_of_day = 6000
        op_golden = row.operator("worldexport.setup_mc_sky", text="Golden")
        op_golden.time_of_day = 11200
        op_night = row.operator("worldexport.setup_mc_sky", text="Night")
        op_night.time_of_day = 18000
        col3.operator("worldexport.optimize_mc_scene", text="Optimize for Minecraft", icon='SHADERFX')


classes = (
    WORLDEXPORT_OT_extend_camera_shot,
    WORLDEXPORT_OT_add_dof_target,
    WORLDEXPORT_OT_setup_mc_sky,
    WORLDEXPORT_OT_optimize_mc_scene,
    VIEW3D_PT_flashback_shot_tools,
)


def register():
    for cls in classes:
        bpy.utils.register_class(cls)


def unregister():
    for cls in reversed(classes):
        bpy.utils.unregister_class(cls)
