import bpy

from bpy.props import BoolProperty, EnumProperty, FloatProperty, StringProperty
from bpy.types import Context, Event, Operator, Panel
from bpy_extras.io_utils import ImportHelper

from .. import replay_importer
from ..replay_types import ReplayImportSettings

_pending_import: tuple[str, ReplayImportSettings] | None = None


class WORLDEXPORT_OT_import_replay(Operator, ImportHelper):  # type: ignore
    """Import a Minecraft/Flashback .replay archive (world, block updates, entities, particles, camera, and sky)"""
    bl_idname = "worldexport.import_replay"
    bl_label = "Import Minecraft Replay"
    bl_options = {'REGISTER', 'UNDO'}

    filename_ext = ".replay"

    filter_glob: StringProperty(
        default="*.replay",
        options={'HIDDEN'},
        maxlen=255,
    )

    fps_mode: EnumProperty(
        name="Framerate Mode",
        description="Control Blender scene FPS and real-time animation resampling",
        items=(
            ('CUSTOM', "Custom FPS (Default 24)", "Set scene to Target FPS and resample animation cleanly to real time (prevents 60fps slow-mo)"),
            ('KEEP_SCENE', "Keep Scene FPS", "Keep Blender's current scene FPS and resample the replay to match real time"),
            ('MATCH_REPLAY', "Match Exported FPS", "Use the exact FPS recorded inside camera.json"),
        ),
        default='CUSTOM',
    )

    target_fps: FloatProperty(
        name="Target FPS",
        description="Output framerate when Framerate Mode is Custom FPS (24 = cinematic film speed)",
        default=24.0,
        min=1.0,
        max=240.0,
    )

    use_scene_framerate: BoolProperty(
        name="Use Scene Framerate",
        description="Scale legacy (non-camera.json) keyframes based on the scene's framerate",
        default=True,
    )

    process_materials: BoolProperty(
        name="Process Materials",
        description="Apply pixel-sharp nearest filtering, vertex tinting, grass overlay, enchantment glint, spritesheets, and damage flash",
        default=True,
    )

    interp_spritesheets: BoolProperty(
        name="Interpolate Animated Textures",
        description="Allow animated textures to blend between frames",
        default=True,
    )

    optimize_cycles: BoolProperty(
        name="Optimize for Minecraft Renders",
        description="Raise Cycles transparent bounce limit (>=32) and camera clip distance (5000m) for leaves, glass, and large worlds",
        default=True,
    )

    import_world: BoolProperty(
        name="World",
        description="Import the block world and animated block updates",
        default=True,
    )

    merge_vertices: BoolProperty(
        name="Merge Vertices",
        description="Run an additional 'merge by distance' pass on imported world meshes",
        default=False,
    )

    import_entities: BoolProperty(
        name="Entities",
        description="Import animated entities, players, armor, held items, dropped blocks/items, damage flash, and block entities",
        default=True,
    )

    import_particles: BoolProperty(
        name="Particles (v2.4+)",
        description="Import captured Minecraft particles (block-break crumbs, flames, smoke, splashes, crits, etc.)",
        default=True,
    )

    local_root_bone: BoolProperty(
        name="Local Root Bone",
        description="Create a root bone inside each entity armature rather than animating the armature object",
        default=False,
    )

    clean_curves: BoolProperty(
        name="Clean Curves",
        description="Prune redundant collinear keyframes from imported entity animations",
        default=True,
    )

    import_camera: BoolProperty(
        name="Camera & FOV",
        description="Import evaluated camera trajectory, rotation, roll, shake, and vertical FOV from camera.json",
        default=True,
    )

    import_environment: BoolProperty(
        name="Sun & Physical Sky",
        description="Create an animated Minecraft Sun lamp and physical Sky shader driven by time-of-day keyframes",
        default=True,
    )

    import_markers: BoolProperty(
        name="Timeline Markers",
        description="Import Flashback timeline markers into Blender's timeline",
        default=True,
    )

    apply_scene_settings: BoolProperty(
        name="Apply Resolution, Frame Range & Camera",
        description="Match render resolution, frame range, and active camera to the exported shot",
        default=True,
    )

    def _build_settings(self) -> ReplayImportSettings:
        return ReplayImportSettings(
            use_scene_framerate=self.use_scene_framerate,
            fps_mode=self.fps_mode,
            target_fps=self.target_fps,
            process_materials=self.process_materials,
            import_world=self.import_world,
            merge_vertices=self.merge_vertices,
            import_entities=self.import_entities,
            import_particles=self.import_particles,
            local_root_bone=self.local_root_bone,
            clean_curves=self.clean_curves,
            interp_spritesheets=self.interp_spritesheets,
            import_camera=self.import_camera,
            import_environment=self.import_environment,
            import_markers=self.import_markers,
            apply_scene_settings=self.apply_scene_settings,
            optimize_cycles=self.optimize_cycles,
        )

    def execute(self, context):  # type: ignore
        supported = replay_importer.REPLAY_FORMAT_VERSION
        version = replay_importer.read_replay_version(self.filepath)
        settings = self._build_settings()

        if version is None:
            self.report({'WARNING'}, "Unable to determine replay format version. Import might be incomplete.")
        elif version[0] > supported[0]:
            self.report({'ERROR'}, f"Cannot import format version {version[0]}.{version[1]}. Please update the addon.")
            return {'CANCELLED'}
        elif version > supported:
            global _pending_import
            _pending_import = (self.filepath, settings)
            ver_string = f"{version[0]}.{version[1]}"
            support_string = f"{supported[0]}.{supported[1]}"
            bpy.ops.worldexport.confirm_replay_version(
                'INVOKE_DEFAULT',
                message=(
                    f"This replay was exported with a newer format version ({ver_string} > {support_string}). "
                    "Some features may be missing."
                ),
            )
            return {'CANCELLED'}

        replay_importer.import_replay(self.filepath, settings, context)
        return {'FINISHED'}

    def draw(self, context):  # type: ignore
        layout = self.layout
        layout.use_property_split = False  # type: ignore
        layout.use_property_decorate = False  # type: ignore

        layout.prop(self, 'fps_mode')  # type: ignore
        if self.fps_mode == 'CUSTOM':
            layout.prop(self, 'target_fps')  # type: ignore
        layout.separator()
        layout.prop(self, 'import_particles')  # type: ignore
        layout.prop(self, 'process_materials')  # type: ignore
        layout.prop(self, 'interp_spritesheets')  # type: ignore
        layout.prop(self, 'optimize_cycles')  # type: ignore


def _is_replay_operator(context: Context) -> bool:
    sfile = context.space_data
    if sfile is None:
        return False
    operator = getattr(sfile, 'active_operator', None)
    return operator is not None and operator.bl_idname == "WORLDEXPORT_OT_import_replay"


class WORLDEXPORT_PT_import_world(Panel):
    bl_space_type = 'FILE_BROWSER'
    bl_region_type = 'TOOL_PROPS'
    bl_label = "World"
    bl_parent_id = "FILE_PT_operator"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context: Context):  # type: ignore
        return _is_replay_operator(context)

    def draw_header(self, context):  # type: ignore
        operator = context.space_data.active_operator  # type: ignore
        self.layout.prop(operator, "import_world", text='')  # type: ignore

    def draw(self, context):  # type: ignore
        layout = self.layout
        layout.use_property_split = False  # type: ignore
        layout.use_property_decorate = False  # type: ignore
        operator = context.space_data.active_operator  # type: ignore
        layout.enabled = operator.import_world  # type: ignore
        layout.prop(operator, 'merge_vertices')  # type: ignore


class WORLDEXPORT_PT_import_entities(Panel):
    bl_space_type = 'FILE_BROWSER'
    bl_region_type = 'TOOL_PROPS'
    bl_label = "Entities"
    bl_parent_id = "FILE_PT_operator"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context: Context):  # type: ignore
        return _is_replay_operator(context)

    def draw_header(self, context):  # type: ignore
        operator = context.space_data.active_operator  # type: ignore
        self.layout.prop(operator, "import_entities", text='')  # type: ignore

    def draw(self, context):  # type: ignore
        layout = self.layout
        layout.use_property_split = False  # type: ignore
        layout.use_property_decorate = False  # type: ignore
        operator = context.space_data.active_operator  # type: ignore
        layout.enabled = operator.import_entities  # type: ignore
        layout.prop(operator, 'local_root_bone')  # type: ignore
        layout.prop(operator, 'clean_curves')  # type: ignore


class WORLDEXPORT_PT_import_camera(Panel):
    bl_space_type = 'FILE_BROWSER'
    bl_region_type = 'TOOL_PROPS'
    bl_label = "Camera & Sky (v2.3+)"
    bl_parent_id = "FILE_PT_operator"

    @classmethod
    def poll(cls, context: Context):  # type: ignore
        return _is_replay_operator(context)

    def draw_header(self, context):  # type: ignore
        operator = context.space_data.active_operator  # type: ignore
        self.layout.prop(operator, "import_camera", text='')  # type: ignore

    def draw(self, context):  # type: ignore
        layout = self.layout
        layout.use_property_split = False  # type: ignore
        layout.use_property_decorate = False  # type: ignore
        operator = context.space_data.active_operator  # type: ignore
        layout.prop(operator, 'import_environment')  # type: ignore
        layout.prop(operator, 'import_markers')  # type: ignore
        layout.prop(operator, 'apply_scene_settings')  # type: ignore


class WORLDEXPORT_OT_confirm_replay_version(Operator):
    bl_idname = "worldexport.confirm_replay_version"
    bl_label = "Import Anyway"
    bl_options = {'INTERNAL'}

    message: StringProperty(options={'HIDDEN', 'SKIP_SAVE'})

    def invoke(self, context: Context | None, event: Event | None):
        return context.window_manager.invoke_confirm(  # type: ignore
            self,
            event,
            title="Newer Replay Format",
            message=self.message,
            confirm_text="Import Anyway",
            icon='WARNING',
        )

    def execute(self, context: Context | None):  # type: ignore
        global _pending_import
        pending = _pending_import
        _pending_import = None
        if pending is None:
            return {'CANCELLED'}
        replay_importer.import_replay(pending[0], pending[1], context)
        return {'FINISHED'}


def menu_func_import(self, context):
    self.layout.operator(WORLDEXPORT_OT_import_replay.bl_idname, text="Minecraft / Flashback Replay (.replay)")


classes = (
    WORLDEXPORT_OT_import_replay,
    WORLDEXPORT_PT_import_world,
    WORLDEXPORT_PT_import_entities,
    WORLDEXPORT_PT_import_camera,
    WORLDEXPORT_OT_confirm_replay_version,
)


def register():
    for cls in classes:
        bpy.utils.register_class(cls)
    bpy.types.TOPBAR_MT_file_import.append(menu_func_import)  # type: ignore


def unregister():
    bpy.types.TOPBAR_MT_file_import.remove(menu_func_import)  # type: ignore
    for cls in reversed(classes):
        bpy.utils.unregister_class(cls)
