# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Vehicles that need no script: a car on its wheels, with springs and tyres that hold or slide, or a plane. They are bodies of the
physics of the world (physics.py, core/physics/Vehicle.java), and who right clicks them drives.

The front is -Y of the object, as for the scripts. Its wheels are the objects that belong to it and are named after one, or marked."""
import math
import re

import bpy
from mathutils import Vector

from . import sync

WHEELS = re.compile(r"wheel|roue|tire|tyre|pneu", re.IGNORECASE)
SEATS = ("seat", "siege", "siège")


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def is_one(obj):
    return obj is not None and obj.type == 'MESH' and obj.blendermine_vehicle.kind != 'NONE'


def is_wheel(obj):
    how = obj.blendermine_wheel
    return how == 'YES' or how == 'AUTO' and WHEELS.search(obj.name) is not None


def wheels_of(obj):
    """Those that belong to it, but not what belongs to a wheel."""
    out = []

    def look(one):
        for child in one.children:
            if child.type in {'MESH', 'CURVE', 'EMPTY', 'SURFACE'} and is_wheel(child):
                out.append(child)
            else:
                look(child)
    look(obj)
    return sorted(out, key=lambda o: o.name)


def _box(objects, depsgraph, turn):
    """Around some objects, in axes of our own: (low, high)."""
    low, high = Vector((1e9,) * 3), Vector((-1e9,) * 3)
    for one in objects:
        if one.type == 'EMPTY':
            continue
        evaluated = one.evaluated_get(depsgraph)
        for corner in evaluated.bound_box:
            at = turn @ (evaluated.matrix_world @ Vector(corner))
            low = Vector(map(min, low, at))
            high = Vector(map(max, high, at))
    return low, high


def front_of(matrix):
    front = matrix.to_3x3() @ Vector((0.0, -1.0, 0.0))
    front.z = 0.0
    return front.normalized() if front.length > 1e-6 else Vector((0.0, -1.0, 0.0))


def describe(obj, depsgraph, rest):
    """What goes with its body, in the axes of the scene as it is at rest. rest: gives the matrix of an object there."""
    settings = obj.blendermine_vehicle
    front = front_of(rest)
    right = front.cross(Vector((0.0, 0.0, 1.0)))
    now = obj.evaluated_get(depsgraph).matrix_world
    back = rest @ now.inverted_safe()
    from mathutils import Matrix
    turn = Matrix((right, front, Vector((0.0, 0.0, 1.0))))   # to its own right, front and up
    wheels = []
    found = wheels_of(obj)
    boxes = []
    for wheel in found:
        parts = [wheel, *wheel.children_recursive]
        a, b = _box(parts, depsgraph, turn)
        if a.x > b.x:
            at = turn @ wheel.matrix_world.translation
            a, b = at - Vector((0.1, 0.35, 0.35)), at + Vector((0.1, 0.35, 0.35))
        boxes.append(((a + b) / 2, max(b.y - a.y, b.z - a.z) / 2, parts))
    middle = sum((b[0].y for b in boxes), 0.0) / max(1, len(boxes))
    for at, radius, parts in boxes:
        ahead = at.y > middle + 0.05
        place = back @ (turn.transposed() @ at)
        wheels.append({"keys": [p.name_full for p in parts], "at": [round(v, 5) for v in place], "radius": round(max(radius, 0.05), 4),
                       "steers": ahead or len(boxes) < 3 and settings.kind == 'PLANE',
                       "drives": settings.drive == 'ALL' or settings.drive == ('FRONT' if ahead else 'REAR')})
    if wheels and not any(w["drives"] for w in wheels):
        for wheel in wheels:
            wheel["drives"] = True
    seats = [[round(v, 4) for v in back @ child.matrix_world.translation] for child in sorted(obj.children_recursive, key=lambda o: o.name)
             if child.name.lower().startswith(SEATS)]
    if not seats:
        a, b = _box([obj], depsgraph, turn)
        top = back @ (turn.transposed() @ Vector(((a.x + b.x) / 2, (a.y + b.y) / 2, b.z)))
        seats = [[round(v, 4) for v in top]]
    return {"kind": settings.kind.lower(), "speed": round(settings.speed, 3), "power": round(settings.power, 3), "grip": round(settings.grip, 3),
            "travel": round(settings.travel, 4), "steer": round(settings.steer, 4), "front": [round(v, 5) for v in front], "wheels": wheels, "seats": seats}


def _changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


def _kind(self, context):
    if self.kind == 'PLANE' and abs(self.speed - 20.0) < 1e-6:
        self.speed, self.power = 32.0, 10.0
    _changed(self, context)


class BlenderMineVehicle(bpy.types.PropertyGroup):
    kind: bpy.props.EnumProperty(name="Vehicle", default='NONE', update=_kind, items=(
        ('NONE', "Not a Vehicle", ""), ('CAR', "Car", "Wheels, springs, a hand brake to drift. Right click to drive"),
        ('PLANE', "Plane", "It takes off once it is fast enough, and goes where the pilot looks")))
    speed: bpy.props.FloatProperty(name="Speed", default=20.0, min=1.0, max=55.0, update=_changed, description="The fastest, in blocks per second")
    power: bpy.props.FloatProperty(name="Power", default=9.0, min=0.5, max=60.0, soft_max=30.0, update=_changed, description="Blocks per second that it gains each second")
    grip: bpy.props.FloatProperty(name="Grip", default=1.1, min=0.05, max=4.0, soft_max=2.0, update=_changed, description="1.1 is a road; 0.5 slides in every turn")
    travel: bpy.props.FloatProperty(name="Suspension", default=0.25, min=0.03, max=2.0, soft_max=0.8, subtype='DISTANCE', update=_changed, description="How far its wheels go up and down")
    steer: bpy.props.FloatProperty(name="Steering", default=math.radians(35), min=math.radians(5), max=math.radians(70), subtype='ANGLE', update=_changed)
    drive: bpy.props.EnumProperty(name="Driven Wheels", default='REAR', update=_changed, items=(('REAR', "Rear", ""), ('FRONT', "Front", ""), ('ALL', "All", "")))
    mass: bpy.props.FloatProperty(name="Mass", default=900.0, min=1.0, soft_max=10000.0, update=_changed, description="In kilograms, when it has no Rigid Body")


class BLENDERMINE_PT_vehicle(bpy.types.Panel):
    bl_label = "Minecraft: Vehicle"
    bl_idname = "BLENDERMINE_PT_vehicle"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "physics"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context):
        return context.object is not None and context.object.type in {'MESH', 'CURVE', 'EMPTY', 'SURFACE'}

    def draw(self, context):
        obj, layout = context.object, self.layout
        layout.use_property_split = True
        settings = obj.blendermine_vehicle
        if obj.type == 'MESH':
            layout.prop(settings, "kind", text=tr("Véhicule", "Vehicle"))
        if obj.type != 'MESH' or settings.kind == 'NONE':
            if any(is_one(p) for p in _above(obj)):
                layout.prop(obj, "blendermine_wheel", text=tr("C'est une roue", "It Is a Wheel"))
            return
        found = wheels_of(obj)
        for name, text in (("speed", tr("Vitesse (blocs/s)", "Speed (blocks/s)")), ("power", tr("Accélération", "Power"))):
            layout.prop(settings, name, text=text)
        if settings.kind == 'CAR':
            layout.prop(settings, "grip", text=tr("Adhérence", "Grip"))
            layout.prop(settings, "steer", text=tr("Braquage", "Steering"))
            layout.prop(settings, "drive", text=tr("Roues motrices", "Driven Wheels"))
        layout.prop(settings, "travel", text=tr("Suspension", "Suspension"))
        if obj.rigid_body is None:
            layout.prop(settings, "mass", text=tr("Masse (kg)", "Mass (kg)"))
        if found:
            layout.label(text=tr("Roues : ", "Wheels: ") + ", ".join(w.name for w in found[:8]), icon='CHECKMARK')
        elif settings.kind == 'CAR':
            layout.label(text=tr("Pas de roue : un objet enfant dont le nom contient « roue »", "No wheel: a child object with \"wheel\" in its name"), icon='ERROR')
        layout.label(text=tr("L'avant est -Y ; un enfant « siège » donne une place", "The front is -Y; a child named \"seat\" is a place"), icon='INFO')
        layout.label(text=tr("En jeu : clic droit pour conduire", "In the game: right click to drive"), icon='INFO')
        if obj.blendermine_script is not None:
            layout.label(text=tr("Son script passe avant : ce n'est pas un véhicule", "Its script comes first: it is no vehicle"), icon='ERROR')


def _above(obj):
    obj = obj.parent
    while obj is not None:
        yield obj
        obj = obj.parent


_CLASSES = (BlenderMineVehicle, BLENDERMINE_PT_vehicle)


def register():
    BLENDERMINE_PT_vehicle.bl_label = tr("Minecraft : véhicule", "Minecraft: Vehicle")
    for cls in _CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Object.blendermine_vehicle = bpy.props.PointerProperty(type=BlenderMineVehicle)
    bpy.types.Object.blendermine_wheel = bpy.props.EnumProperty(name="Wheel", default='AUTO', update=_changed, items=(
        ('AUTO', "By Its Name", "It is a wheel if its name says so"), ('YES', "Yes", ""), ('NO', "No", "")))


def unregister():
    del bpy.types.Object.blendermine_wheel, bpy.types.Object.blendermine_vehicle
    for cls in reversed(_CLASSES):
        bpy.utils.unregister_class(cls)
