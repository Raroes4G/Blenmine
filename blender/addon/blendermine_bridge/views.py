# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Mirrors and screens: a material that shows the Minecraft world live, seen from its other side or from a camera of the
scene (extra "views"). Minecraft draws the world once more for each (Views.java)."""
import math

import bpy

from . import bake, extras, gameplay, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _camera_of(material):
    camera = material.blendermine_view_camera
    return camera if camera is not None and camera.type == 'CAMERA' else None


def _screens(scene):
    """The cameras that screens of this scene show."""
    found = {}
    for material in _used(scene):
        if material.blendermine_view == 'SCREEN':
            camera = _camera_of(material) or scene.camera
            if camera is not None:
                found[camera.name_full] = camera
    return found


def _used(scene):
    seen = set()
    for obj in scene.objects:
        for slot in obj.material_slots:
            material = slot.material
            if material is not None and material.name_full not in seen and material.blendermine_view != 'NONE':
                seen.add(material.name_full)
                yield material


def _flat(matrix):
    return [round(v, 5) for row in matrix.normalized() for v in row]


class _CameraSampler:
    """Where those cameras are at each baked frame."""
    def __init__(self):
        self.tracks, self.fps = {}, 24.0
        self._now = {}

    def begin(self, scene, _frames, fps):
        self._now, self.fps = {name: [] for name in _screens(scene)}, fps

    def add(self, scene, depsgraph, _index, _frame):
        for name, camera in _screens(scene).items():
            if name in self._now:
                self._now[name].append(_flat(camera.evaluated_get(depsgraph).matrix_world))

    def end(self, _scene):
        self.tracks, self._now = {name: track for name, track in self._now.items() if len({tuple(m) for m in track}) > 1}, {}


_sampler = _CameraSampler()
bake.SAMPLERS.append(_sampler)


@extras.producer("views")
def _views(scene, depsgraph):
    out = []
    for material in _used(scene):
        one = {"material": material.name_full, "kind": material.blendermine_view.lower(), "rate": material.blendermine_view_rate, "bounces": material.blendermine_view_bounces}
        if material.blendermine_view == 'SCREEN':
            camera = _camera_of(material) or scene.camera
            if camera is None:
                continue
            render = scene.render
            one.update(camera=camera.name_full, matrices=_sampler.tracks.get(camera.name_full) or [_flat(camera.evaluated_get(depsgraph).matrix_world)],
                       fps=round(_sampler.fps, 4), fov=round(math.degrees(gameplay._vertical(camera, scene)), 3),
                       aspect=round(render.resolution_x * render.pixel_aspect_x / max(render.resolution_y * render.pixel_aspect_y, 1), 4))
        out.append(one)
    return {"views": out} if out else None


class BLENDERMINE_PT_view(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_view"
    bl_label = "Minecraft: Mirror, Screen"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "material"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context):
        return context.object is not None and context.object.active_material is not None

    def draw(self, context):
        layout, material = self.layout, context.object.active_material
        layout.use_property_split = True
        layout.prop(material, "blendermine_view", text=tr("Montre le monde", "Shows the World"))
        if material.blendermine_view == 'NONE':
            return
        if material.blendermine_view == 'SCREEN':
            layout.prop(material, "blendermine_view_camera", text=tr("Caméra", "Camera"))
            if _camera_of(material) is None:
                layout.label(text=tr("Sans caméra choisie : celle de la scène", "With no camera chosen: the one of the scene"), icon='INFO')
            layout.label(text=tr("L'image remplit les UV, de 0 à 1", "The picture fills the UVs, from 0 to 1"), icon='UV')
        else:
            layout.prop(material, "blendermine_view_bounces", text=tr("Miroir dans un miroir", "Mirror in a Mirror"))
            layout.label(text=tr("Plat, ou courbe (boule, miroir déformant)", "Flat, or curved (a ball, a distorting mirror)"), icon='INFO')
        layout.prop(material, "blendermine_view_rate", text=tr("Images par seconde", "Pictures per Second"))


def _changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


def register():
    BLENDERMINE_PT_view.bl_label = tr("Minecraft : miroir, écran", "Minecraft: Mirror, Screen")
    Material = bpy.types.Material
    Material.blendermine_view = bpy.props.EnumProperty(name="Shows the World", default='NONE', update=_changed, items=(
        ('NONE', "Nothing", "An ordinary material"), ('MIRROR', "Mirror", "In the Minecraft world, the faces with this material reflect it, creatures and players included"),
        ('SCREEN', "Camera Screen", "In the Minecraft world, the faces with this material show live what a camera of the scene sees")))
    Material.blendermine_view_camera = bpy.props.PointerProperty(type=bpy.types.Object, name="Camera", update=_changed, poll=lambda _self, obj: obj.type == 'CAMERA')
    Material.blendermine_view_rate = bpy.props.IntProperty(name="Pictures per Second", default=30, min=1, max=60, update=_changed,
                                                           description="The world is drawn once more for each: fewer is faster")
    Material.blendermine_view_bounces = bpy.props.IntProperty(name="Mirror in a Mirror", default=2, min=1, max=5, update=_changed,
                                                              description="How many times a mirror seen in this one is drawn from the right place; beyond, it shows what it showed a moment before")
    bpy.utils.register_class(BLENDERMINE_PT_view)


def unregister():
    bpy.utils.unregister_class(BLENDERMINE_PT_view)
    for name in ("blendermine_view", "blendermine_view_camera", "blendermine_view_rate", "blendermine_view_bounces"):
        delattr(bpy.types.Material, name)
