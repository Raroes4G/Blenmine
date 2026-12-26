# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Zones of ambience: the box around an object, inside which the sky, the fog, the light, the colours of the picture and the
music of the game are others, little by little from its sides (extra "zones", Zones.java)."""

import bpy
from mathutils import Vector

from . import extras, extract, link, sync

SECONDS = 180
SOUND = "#zone"   # after the name of a sound: longer than the one of a speaker


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def is_zone(obj):
    settings = getattr(obj, "blendermine_zone", None)
    return settings is not None and settings.on


def of(scene):
    return [obj for obj in scene.objects if is_zone(obj) and obj.visible_get()]


def wants_world(scene):
    """The sky of one of them is the World of the scene."""
    return any(obj.blendermine_zone.sky == 'WORLD' for obj in of(scene))


def _box(obj, depsgraph):
    """Its middle, and its three half sides, in the axes of the scene."""
    evaluated = obj.evaluated_get(depsgraph)
    if obj.type == 'EMPTY':
        half = obj.empty_display_size
        low, high = Vector((-half,) * 3), Vector((half,) * 3)
    else:
        corners = [Vector(c) for c in evaluated.bound_box]
        low = Vector(min(c[k] for c in corners) for k in range(3))
        high = Vector(max(c[k] for c in corners) for k in range(3))
    matrix = evaluated.matrix_world
    middle, turn = matrix @ ((low + high) / 2), matrix.to_3x3()
    return [round(v, 4) for v in middle], [[round(v, 4) for v in turn @ Vector((high[k] - low[k]) / 2 if i == k else 0.0 for i in range(3))] for k in range(3)]


def _send_sound(sound):
    """Once for each state of it. Returns its name in the game, or None if it cannot be read."""
    name = sound.name_full + SOUND
    signature = (sound.filepath, sound.packed_file is not None, getattr(sound, "session_uid", 0))
    known = sync.state.sounds.get(name)
    if known is None or known[0] != signature:
        try:
            samples = sync._sound_samples(sound, SECONDS)
        except Exception as error:   # a format aud cannot read
            print("Blenmine: the sound %s cannot be read: %s" % (sound.name, error))
            samples = None
        known = sync.state.sounds[name] = (signature, bool(samples))
        if samples:
            link.send({"type": "sound", "id": name, "rate": sync.SOUND_RATE}, samples)
    return name if known[1] else None


def _screen(color):
    return [round(float(c), 4) for c in extract.linear_to_srgb(list(color)[:3])]


@extras.producer("zones")
def _zones(scene, depsgraph):
    out = []
    for obj in of(scene):
        z = obj.blendermine_zone
        middle, sides = _box(obj, depsgraph)
        one = {"object": obj.name_full, "middle": middle, "sides": sides, "fade": round(z.fade, 3)}
        if z.sky == 'COLOR':
            one["sky"] = _screen(z.sky_color)
        elif z.sky == 'WORLD':
            one["world"] = True
        if z.fog:
            one.update(fog=_screen(z.fog_color), fog_start=round(z.fog_start, 2), fog_end=round(max(z.fog_end, z.fog_start + 0.5), 2))
        if z.light:
            one.update(light=_screen(z.light_color), light_power=round(z.light_power, 3))
        if z.grade:
            one.update(tint=_screen(z.tint), saturation=round(z.saturation, 3), contrast=round(z.contrast, 3), exposure=round(z.exposure, 3))
        if z.sound is not None:
            name = _send_sound(z.sound)
            if name is not None:
                one.update(sound=name, volume=round(z.volume, 3))
        one["quiet"] = bool(z.quiet or z.sound is not None)
        out.append(one)
    return {"zones": out} if out else None


def _changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


def _switched(self, context):
    """What marks a zone is not an object to look at."""
    obj = self.id_data
    if self.on and obj.type != 'EMPTY':
        obj.display_type, obj.hide_render = 'WIRE', True
    sync.state.all_meshes = True
    _changed(self, context)


class BlenderMineZone(bpy.types.PropertyGroup):
    on: bpy.props.BoolProperty(name="Zone of Ambience", default=False, update=_switched,
                               description="The box around this object is a zone of the Minecraft world with an ambience of its own. The object itself is not seen in the game")
    fade: bpy.props.FloatProperty(name="Fade", default=6.0, min=0.0, soft_max=32.0, update=_changed, description="How far inside of its sides the ambience is whole, in blocks")
    sky: bpy.props.EnumProperty(name="Sky", default='NONE', update=_changed, items=(
        ('NONE', "Unchanged", "The sky of the game"), ('COLOR', "Color", "The color of the sky"), ('WORLD', "World of the Scene", "The World of this Blender scene, as Cycles renders it")))
    sky_color: bpy.props.FloatVectorProperty(name="Sky Color", subtype='COLOR', size=3, default=(0.1, 0.02, 0.2), min=0.0, max=1.0, update=_changed)
    fog: bpy.props.BoolProperty(name="Fog", default=False, update=_changed)
    fog_color: bpy.props.FloatVectorProperty(name="Fog Color", subtype='COLOR', size=3, default=(0.3, 0.35, 0.4), min=0.0, max=1.0, update=_changed)
    fog_start: bpy.props.FloatProperty(name="Fog Start", default=2.0, min=-64.0, soft_min=0.0, soft_max=128.0, update=_changed, description="In blocks from the eyes")
    fog_end: bpy.props.FloatProperty(name="Fog End", default=32.0, min=0.5, soft_max=256.0, update=_changed, description="Beyond, one sees nothing but fog")
    light: bpy.props.BoolProperty(name="Daylight", default=False, update=_changed)
    light_color: bpy.props.FloatVectorProperty(name="Daylight Color", subtype='COLOR', size=3, default=(1.0, 1.0, 1.0), min=0.0, max=1.0, update=_changed)
    light_power: bpy.props.FloatProperty(name="Daylight Strength", default=1.0, min=0.0, max=1.0, update=_changed, description="0: as dark as the night, whatever the time")
    grade: bpy.props.BoolProperty(name="Colors of the Picture", default=False, update=_changed)
    tint: bpy.props.FloatVectorProperty(name="Tint", subtype='COLOR', size=3, default=(1.0, 1.0, 1.0), min=0.0, max=1.0, update=_changed)
    saturation: bpy.props.FloatProperty(name="Saturation", default=1.0, min=0.0, max=3.0, update=_changed)
    contrast: bpy.props.FloatProperty(name="Contrast", default=1.0, min=0.0, max=3.0, update=_changed)
    exposure: bpy.props.FloatProperty(name="Exposure", default=0.0, min=-5.0, max=5.0, update=_changed)
    sound: bpy.props.PointerProperty(type=bpy.types.Sound, name="Music", update=_changed, description="Heard everywhere in the zone, in a loop; three minutes at most")
    volume: bpy.props.FloatProperty(name="Volume", default=0.6, min=0.0, max=2.0, update=_changed)
    quiet: bpy.props.BoolProperty(name="No Music of the Game", default=False, update=_changed)


class BLENDERMINE_PT_zone(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_zone"
    bl_label = "Minecraft: Zone of Ambience"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "object"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context):
        return context.object is not None and context.object.type in {'EMPTY', 'MESH'}

    def draw_header(self, context):
        self.layout.prop(context.object.blendermine_zone, "on", text="")

    def draw(self, context):
        layout, z = self.layout, context.object.blendermine_zone
        layout.use_property_split = True
        layout.active = z.on
        layout.prop(z, "fade", text=tr("Fondu depuis les bords", "Fade from its Sides"))
        layout.prop(z, "sky", text=tr("Ciel", "Sky"))
        if z.sky == 'COLOR':
            layout.prop(z, "sky_color", text=tr("Couleur", "Color"))
        layout.prop(z, "fog", text=tr("Brouillard", "Fog"))
        if z.fog:
            layout.prop(z, "fog_color", text=tr("Couleur", "Color"))
            layout.prop(z, "fog_start", text=tr("Début (blocs)", "Start (blocks)"))
            layout.prop(z, "fog_end", text=tr("Fin (blocs)", "End (blocks)"))
        layout.prop(z, "light", text=tr("Lumière du jour", "Daylight"))
        if z.light:
            layout.prop(z, "light_color", text=tr("Couleur", "Color"))
            layout.prop(z, "light_power", text=tr("Force", "Strength"), slider=True)
        layout.prop(z, "grade", text=tr("Couleurs de l'image", "Colors of the Picture"))
        if z.grade:
            layout.prop(z, "tint", text=tr("Teinte", "Tint"))
            layout.prop(z, "saturation", text="Saturation")
            layout.prop(z, "contrast", text=tr("Contraste", "Contrast"))
            layout.prop(z, "exposure", text=tr("Exposition", "Exposure"))
        layout.template_ID(z, "sound", open="sound.open", text=tr("Musique", "Music"))
        if z.sound is not None:
            layout.prop(z, "volume", text=tr("Volume", "Volume"), slider=True)
        else:
            layout.prop(z, "quiet", text=tr("Couper la musique du jeu", "No Music of the Game"))


class BLENDERMINE_OT_zone_add(bpy.types.Operator):
    bl_idname = "blendermine.zone_add"
    bl_label = "Add a Zone of Ambience"
    bl_description = "A box at the 3D cursor inside which the sky, the fog, the colors and the music of the game are others"
    bl_options = {'REGISTER', 'UNDO'}

    size: bpy.props.FloatProperty(name="Size", default=24.0, min=1.0, soft_max=256.0)

    def execute(self, context):
        zone = bpy.data.objects.new(tr("Zone d'ambiance", "Ambience"), None)
        zone.empty_display_type, zone.empty_display_size = 'CUBE', self.size / 2
        context.collection.objects.link(zone)
        zone.location = context.scene.cursor.location
        zone.blendermine_zone.on = True
        zone.blendermine_zone.fog = True
        for obj in context.selected_objects:
            obj.select_set(False)
        zone.select_set(True)
        context.view_layer.objects.active = zone
        return {'FINISHED'}


_CLASSES = (BlenderMineZone, BLENDERMINE_PT_zone, BLENDERMINE_OT_zone_add)


def _menu(self, _context):
    self.layout.operator("blendermine.zone_add", icon='OUTLINER_DATA_VOLUME', text=tr("Ajouter une zone d'ambiance", "Add a Zone of Ambience"))


def register():
    BLENDERMINE_PT_zone.bl_label = tr("Minecraft : zone d'ambiance", "Minecraft: Zone of Ambience")
    from . import ui
    for cls in _CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Object.blendermine_zone = bpy.props.PointerProperty(type=BlenderMineZone)
    ui.BLENDERMINE_MT_menu.append(_menu)


def unregister():
    from . import ui
    ui.BLENDERMINE_MT_menu.remove(_menu)
    del bpy.types.Object.blendermine_zone
    for cls in reversed(_CLASSES):
        bpy.utils.unregister_class(cls)
