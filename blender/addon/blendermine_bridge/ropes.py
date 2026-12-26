# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Curves that a player holds on to in the game (extra "ropes", Ropes.java): a zipline, down which one slides, or a rope,
along which one climbs. What is sent is the line itself; what one sees is the bevel of the curve, like any other object."""
import bpy
from mathutils import Vector
from mathutils.geometry import interpolate_bezier

from . import extras, sync

MOST = 400  # points of one line


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _nurbs(spline):
    """Places along a NURBS spline, as Blender counts its knots."""
    points = [Vector((p.co[0], p.co[1], p.co[2])) for p in spline.points]
    weights = [p.co[3] for p in spline.points]
    count, order = len(points), min(spline.order_u, len(points))
    if count < 2 or order < 2:
        return points
    if spline.use_cyclic_u:
        points, weights = points + points[:order - 1], weights + weights[:order - 1]
        knots = list(range(len(points) + order))
    elif spline.use_endpoint_u:
        knots = [0] * order + list(range(1, count - order + 1)) + [count - order + 1] * order
    else:
        knots = list(range(count + order))
    low, high = knots[order - 1], knots[len(points)]
    out, steps = [], max(8, count * 8)
    for step in range(steps + 1):
        t = low + (high - low) * step / steps
        k = max(i for i in range(order - 1, len(points)) if knots[i] <= t) if t < high else max(i for i in range(order - 1, len(points)) if knots[i] < high)
        near = [(points[j + k - order + 1] * weights[j + k - order + 1], weights[j + k - order + 1]) for j in range(order)]
        for r in range(1, order):
            for j in range(order - 1, r - 1, -1):
                i = j + k - order + 1
                span = knots[i + order - r] - knots[i]
                a = (t - knots[i]) / span if span else 0.0
                near[j] = (near[j - 1][0] * (1 - a) + near[j][0] * a, near[j - 1][1] * (1 - a) + near[j][1] * a)
        place, weight = near[order - 1]
        out.append(place / weight if weight else place)
    return out


def line(curve):
    """The longest spline of a curve, as places in its own axes."""
    best = []
    for spline in curve.splines:
        if spline.type == 'BEZIER':
            knots = list(spline.bezier_points)
            pairs = list(zip(knots, knots[1:])) + ([(knots[-1], knots[0])] if spline.use_cyclic_u and len(knots) > 1 else [])
            places = [knots[0].co.copy()] if knots else []
            for a, b in pairs:
                places += interpolate_bezier(a.co, a.handle_right, b.handle_left, b.co, max(spline.resolution_u, 6) + 1)[1:]
        elif spline.type == 'NURBS':
            places = _nurbs(spline)
        else:
            places = [Vector(p.co[:3]) for p in spline.points]
            if spline.use_cyclic_u and places:
                places.append(places[0].copy())
        if len(places) > len(best):
            best = places
    if len(best) > MOST:
        best = [best[round(i * (len(best) - 1) / (MOST - 1))] for i in range(MOST)]
    return best


@extras.producer("ropes")
def _ropes(scene, depsgraph):
    out = []
    for obj in scene.objects:
        if obj.type != 'CURVE' or obj.blendermine_rope == 'NONE' or not obj.visible_get():
            continue
        matrix = obj.evaluated_get(depsgraph).matrix_world
        places = [matrix @ p for p in line(obj.data)]
        if len(places) < 2:
            continue
        out.append({"object": obj.name_full, "kind": obj.blendermine_rope.lower(), "speed": round(obj.blendermine_rope_speed, 3),
                    "points": [round(v, 4) for p in places for v in p]})
    return {"ropes": out} if out else None


def _changed(obj, _context):
    """A line without thickness would not be seen."""
    data = obj.data
    if obj.type == 'CURVE' and obj.blendermine_rope != 'NONE' and data.bevel_depth == 0 and data.extrude == 0 and data.bevel_object is None:
        data.bevel_depth, data.bevel_resolution = 0.04, 2
        data.use_fill_caps = True
    sync.state.dirty = True
    sync.state.revision += 1


def draw(layout, obj):
    """In the panel Minecraft of the tab Object."""
    if obj.type != 'CURVE':
        return
    box = layout.box()
    box.label(text=tr("Corde de cette courbe", "Rope along this Curve"), icon='CURVE_PATH')
    box.prop(obj, "blendermine_rope", text="")
    if obj.blendermine_rope == 'ZIPLINE':
        box.prop(obj, "blendermine_rope_speed", text=tr("Vitesse du moteur (0 : gravité)", "Motor Speed (0: gravity)"))
        box.label(text=tr("En jeu : clic droit pour s'accrocher, Espace pour lâcher", "In the game: right click to hold on, Space to let go"), icon='INFO')
    elif obj.blendermine_rope == 'ROPE':
        box.label(text=tr("En jeu : clic droit, puis avancer et reculer pour monter et descendre", "In the game: right click, then forward and back to climb"), icon='INFO')


def register():
    bpy.types.Object.blendermine_rope = bpy.props.EnumProperty(name="Rope", default='NONE', update=_changed, items=(
        ('NONE', "Not a Rope", "An ordinary curve"), ('ZIPLINE', "Zipline", "Players hang under it and slide to its lower end"),
        ('ROPE', "Climbing Rope", "Players climb along it")))
    bpy.types.Object.blendermine_rope_speed = bpy.props.FloatProperty(
        name="Motor Speed", default=0.0, min=0.0, max=25.0, update=_changed,
        description="Blocks per second, even uphill, the way the player looks; 0 to slide down by gravity alone")


def unregister():
    del bpy.types.Object.blendermine_rope, bpy.types.Object.blendermine_rope_speed
