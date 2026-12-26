# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Objects that hold the water of Minecraft back, even when they move (extra "tight"): the gates of a lock, the basin between them,
a bucket, a bath, the hull of a boat that may fill and sink."""
import bpy
from mathutils import Vector

from . import extract, extras, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


class BlenderMineTight(bpy.types.PropertyGroup):
    kind: bpy.props.EnumProperty(name="Water", default='NONE', update=_changed, items=(
        ('NONE', "Nothing", "The water of Minecraft goes through it"),
        ('WALL', "Watertight Wall", "A gate, a dam: the water of Minecraft stops there, and flows again when it opens"),
        ('VESSEL', "Holds Water", "A bucket, a bath, a boat: it fills when its edge goes under water, and spills when it leans"),
        ('BASIN', "Basin", "The box of this object is a basin, such as the chamber of a lock: its water rises and falls through what is open around it. It is not drawn")))
    fill: bpy.props.FloatProperty(name="Water at First", default=0.0, min=0.0, max=1.0, subtype='FACTOR', update=_changed)
    leak: bpy.props.FloatProperty(name="Leak", default=0.0, min=0.0, soft_max=200.0, update=_changed, description="Of a hole in it: litres in a second, in or out")
    sinks: bpy.props.BoolProperty(name="Sinks When Full", default=True, update=_changed, description="Of an active Rigid Body: its water weighs on it")
    flow: bpy.props.FloatProperty(name="Flow", default=0.3, min=0.01, max=4.0, update=_changed, description="How fast the water goes through what is open: 1 is as water falls, less is a small valve")


def is_basin(obj):
    return obj.original.type == 'MESH' and obj.original.blendermine_tight.kind == 'BASIN'


@extras.producer("tight")
def _tight(scene, depsgraph):
    walls, vessels, basins = [], [], []
    for obj in scene.objects:
        how = obj.blendermine_tight
        if how.kind == 'NONE' or not obj.visible_get():
            continue
        name = obj.name_full
        if how.kind == 'WALL':
            walls.append({"name": name, "keys": [one.name_full for one in (obj, *obj.children_recursive) if extract.has_geometry(one)]})
        elif how.kind == 'VESSEL' and extract.has_geometry(obj):
            vessels.append({"name": name, "fill": round(how.fill, 4), "leak": round(how.leak / 1000.0, 5), "sinks": how.sinks})
        elif how.kind == 'BASIN' and obj.type == 'MESH':
            evaluated = obj.evaluated_get(depsgraph)
            corners = [evaluated.matrix_world @ Vector(c) for c in evaluated.bound_box]
            box = [round(f(c[k] for c in corners), 4) for f in (min, max) for k in range(3)]
            basins.append({"name": name, "box": box, "fill": round(how.fill, 4), "flow": round(how.flow, 4)})
    return {"walls": walls, "vessels": vessels, "basins": basins} if walls or vessels or basins else None


def draw(layout, context):
    """In the Physics tab."""
    obj, how = context.object, context.object.blendermine_tight
    if obj.type != 'MESH':
        return
    box = layout.box()
    box.prop(how, "kind", text=tr("Eau de Minecraft", "Water of Minecraft"))
    column = box.column()
    column.use_property_split = True
    if how.kind == 'WALL':
        box.label(text=tr("Fermé, l'eau s'arrête ; ouvert, elle passe", "Closed, the water stops; open, it goes through"), icon='INFO')
    elif how.kind == 'VESSEL':
        column.prop(how, "fill", text=tr("Eau au départ", "Water at First"))
        column.prop(how, "leak", text=tr("Fuite (litres/s)", "Leak (litres/s)"))
        if obj.rigid_body is not None:
            column.prop(how, "sinks", text=tr("Coule quand il est plein", "Sinks When Full"))
        box.label(text=tr("Se remplit sous l'eau, se vide en penchant", "Fills under water, spills when it leans"), icon='INFO')
    elif how.kind == 'BASIN':
        column.prop(how, "fill", text=tr("Eau au départ", "Water at First"))
        column.prop(how, "flow", text=tr("Débit", "Flow"))
        box.label(text=tr("Sa boîte est le bassin ; elle ne se voit pas en jeu", "Its box is the basin; it is not seen in the game"), icon='INFO')


def register():
    bpy.utils.register_class(BlenderMineTight)
    bpy.types.Object.blendermine_tight = bpy.props.PointerProperty(type=BlenderMineTight)


def unregister():
    del bpy.types.Object.blendermine_tight
    bpy.utils.unregister_class(BlenderMineTight)
