# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Cloth and hair that move in the game by themselves, with its wind and those who pass (extra "cloth", Cloths.java): a flag, a
cape, a curtain, the mane of a creature. Blender says what they are and what holds them; nothing is baked.

Hair (the new Curves, or a particle system of type Hair) is made of thin ribbons, live or not."""
import math

import bpy
import numpy as np

from . import extras, sync

HAIR = "#hair"
MAX_VERTICES = 6000     # of a cloth
MAX_STRANDS = 1500      # drawn: wider when there are more of them
POINTS = 6              # of a strand


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    sync.state.dirty = True


def _again(self, _context):
    """The shape is not sent the same way."""
    sync.state.dirty = True
    sync.state.dirty_objects.add(self.id_data.name_full)
    sync.state.revision += 1


class BlenderMineCloth(bpy.types.PropertyGroup):
    on: bpy.props.BoolProperty(name="Lives in the Game", default=False, update=_again,
                               description="It is a cloth, or hair, that the wind and the creatures of the game move; nothing of it is baked")
    pins: bpy.props.StringProperty(name="Held By", default="", update=_changed,
                                   description="A vertex group: 1 where it is held, 0 where it is free. Nothing: that of the Cloth physics, or its highest edge")
    wind: bpy.props.FloatProperty(name="Wind", default=1.0, min=0.0, max=10.0, update=_changed, description="How much the wind takes it")
    weight: bpy.props.FloatProperty(name="Weight", default=1.0, min=0.05, max=20.0, update=_changed, description="Silk 0.3, cotton 1, leather 3")
    stiff: bpy.props.FloatProperty(name="Stiffness", default=0.15, min=0.0, max=1.0, update=_changed, description="How much it resists being bent")
    keep: bpy.props.FloatProperty(name="Keeps its Shape", default=0.0, min=0.0, max=1.0, update=_changed, description="Comes back to the shape it has in Blender: for hair, a mane, leaves")
    damp: bpy.props.FloatProperty(name="Damping", default=0.15, min=0.0, max=1.0, update=_changed)
    touch: bpy.props.BoolProperty(name="Touched by Creatures", default=True, update=_changed, description="Players and creatures push it, and blocks stop it")


def lives(obj):
    return obj.original.blendermine_cloth.on


def is_hair(obj):
    return obj.type == 'CURVES' or obj.type == 'MESH' and any(_drawn(p.settings) for p in obj.particle_systems)


def _drawn(settings):
    """As strands: hair may also carry objects (grass, leaves), which come as instances."""
    return settings.type == 'HAIR' and settings.render_type == 'PATH'


def _resampled(points):
    """POINTS places as far from each other along a strand."""
    steps = np.linalg.norm(np.diff(points, axis=0), axis=1)
    along = np.concatenate(([0.0], np.cumsum(steps)))
    if along[-1] <= 1e-6:
        return None
    wanted = np.linspace(0.0, along[-1], POINTS)
    return np.stack([np.interp(wanted, along, points[:, k]) for k in range(3)], axis=1)


def strands(obj):
    """[(points, 3)] of each strand of an evaluated object, in its axes; their radius at the root; their material."""
    found, radius, name, total = [], 0.004, "", 0
    if obj.type == 'CURVES':
        data = obj.data
        if len(data.points) == 0:
            return [], radius, name, 0
        places = np.empty(len(data.points) * 3, dtype=np.float32)
        data.attributes["position"].data.foreach_get("vector", places)
        places = places.reshape(-1, 3)
        total = len(data.curves)
        every = max(1, math.ceil(total / MAX_STRANDS))
        for i in range(0, total, every):
            curve = data.curves[i]
            if curve.points_length > 1:
                found.append(places[curve.first_point_index:curve.first_point_index + curve.points_length])
        size = data.attributes.get("radius")
        radius = float(size.data[0].value) if size is not None and len(size.data) else 0.005
        name = next((s.material.name_full for s in obj.material_slots if s.material is not None), "")
    else:
        back = np.array(obj.matrix_world.inverted(), dtype=np.float32)
        for system in obj.particle_systems:
            settings = system.settings
            if not _drawn(settings):
                continue
            first, count = (len(system.particles), len(system.child_particles)) if len(system.child_particles) else (0, len(system.particles))
            total += count
            every = max(1, math.ceil(count / MAX_STRANDS))
            steps = 2 ** settings.display_step
            for i in range(first, first + count, every):
                line = np.array([system.co_hair(obj, particle_no=i, step=s) for s in range(steps + 1)], dtype=np.float32)
                line = line[np.any(line != 0, axis=1)]
                if len(line) > 1:
                    found.append(line @ back[:3, :3].T + back[:3, 3])
            radius = max(0.0005, settings.root_radius * settings.radius_scale)
            slot = obj.material_slots[settings.material - 1] if 0 < settings.material <= len(obj.material_slots) else None
            name = slot.material.name_full if slot is not None and slot.material is not None else name
    made = [m for m in (_resampled(s) for s in found[:MAX_STRANDS]) if m is not None]
    return made, radius * math.sqrt(max(1.0, total / max(1, len(made)))), name, total


def hair_arrays(obj):
    """As extract.mesh_arrays: a ribbon for each strand, thinner and thinner; two vertices for each point."""
    from . import extract
    lines, radius, name, _total = strands(obj)
    if not lines:
        return None
    points = np.stack(lines)                                   # strands, points, 3
    count = len(points)
    middle = points[:, 0].mean(axis=0)
    way = np.gradient(points, axis=1)
    way /= np.maximum(np.linalg.norm(way, axis=2, keepdims=True), 1e-9)
    away = points - middle
    away /= np.maximum(np.linalg.norm(away, axis=2, keepdims=True), 1e-9)
    turn = np.random.default_rng(1).random((count, 1, 1)) * math.pi
    one = np.cross(way, away)
    one /= np.maximum(np.linalg.norm(one, axis=2, keepdims=True), 1e-9)
    side = one * np.cos(turn) + np.cross(way, one) * np.sin(turn)
    wide = max(radius, 0.003) * (1.0 - 0.8 * np.linspace(0, 1, POINTS)[None, :, None] ** 2)
    both = np.stack((points - side * wide, points + side * wide), axis=2)          # strands, points, 2, 3
    normal = away - way * np.sum(away * way, axis=2, keepdims=True) * 0.7
    normal /= np.maximum(np.linalg.norm(normal, axis=2, keepdims=True), 1e-9)
    segment = np.array([0, 1, 3, 0, 3, 2])
    index = (np.arange(count)[:, None, None] * POINTS * 2 + np.arange(POINTS - 1)[None, :, None] * 2 + segment[None, None, :]).reshape(-1)
    vertices = both.reshape(-1, 3)
    out = np.zeros(len(index), dtype=extract.VERTEX)
    out["co"] = vertices[index]
    out["no"][:, :3] = np.clip(np.rint(np.repeat(normal, 2, axis=1).reshape(-1, 3)[index] * 127), -127, 127).astype(np.int8)
    out["uv"][:, 1] = np.repeat(np.tile(np.linspace(0, 1, POINTS), count), 2)[index]
    out["uv"][:, 0] = index & 1
    out["col"] = 255
    return [[name, 0, len(index)]], out.tobytes(), index.astype("<u4"), len(vertices)


def _pins(obj, original):
    """How much each vertex is held, from 0 to 1."""
    count = len(obj.data.vertices)
    co = np.empty(count * 3, dtype=np.float32)
    obj.data.vertices.foreach_get("co", co)
    co = co.reshape(-1, 3)
    name = original.blendermine_cloth.pins or next((m.settings.vertex_group_mass for m in original.modifiers if m.type == 'CLOTH'), "")
    group = obj.vertex_groups.get(name) if name else None
    if group is None:   # what is the highest, in the world
        high = co @ np.array(obj.matrix_world, dtype=np.float32)[2, :3]
        span = max(float(high.max() - high.min()), 1e-6)
        return (high > high.max() - span * 0.02).astype(np.float32), co
    weights = np.zeros(count, dtype=np.float32)
    for vertex in obj.data.vertices:
        for one in vertex.groups:
            if one.group == group.index:
                weights[vertex.index] = one.weight
    return weights, co


@extras.producer("cloth")
def _cloth(scene, depsgraph):
    items, blob = [], b""
    winds = []
    for obj in scene.objects:
        if obj.type == 'EMPTY' and obj.field is not None and obj.field.type == 'WIND' and obj.visible_get():
            way = obj.matrix_world.to_3x3().col[2].normalized() * obj.field.strength
            winds.append([round(v, 3) for v in (*obj.matrix_world.translation, *way, obj.field.distance_max if obj.field.use_max_distance else 0.0)])
        if not lives_one(obj):
            continue
        c = obj.blendermine_cloth
        said = {"wind": round(c.wind, 3), "weight": round(c.weight, 3), "stiff": round(c.stiff, 3), "keep": round(c.keep, 3), "damp": round(c.damp, 3), "touch": bool(c.touch)}
        evaluated = obj.evaluated_get(depsgraph)
        if is_hair(obj):
            items.append(dict(said, mesh=obj.name_full + HAIR, points=POINTS, stiff=round(max(c.stiff, 0.6), 3)))
        if obj.type != 'MESH' or is_hair(obj):
            continue
        if evaluated.data is None or not 3 <= len(evaluated.data.vertices) <= MAX_VERTICES:
            continue
        weights, co = _pins(evaluated, obj)
        one = dict(said, mesh=obj.name_full, points=0, offset=len(blob), vertices=len(weights))
        blob += np.rint(np.clip(weights, 0, 1) * 255).astype(np.uint8).tobytes()
        if len(obj.data.vertices) == len(weights) and any(m.type == 'CLOTH' for m in obj.modifiers) and obj.data.shape_keys is None:
            rest = np.empty(len(weights) * 3, dtype="<f4")   # as it was before Blender let it fall
            obj.data.vertices.foreach_get("co", rest)
            one["rest"] = len(blob)
            blob += rest.tobytes()
        items.append(one)
    if not items:
        return None
    return {"items": items, "winds": winds, "breeze": round(scene.blendermine_breeze, 2), "breeze_from": round(math.degrees(scene.blendermine_breeze_from), 1)}, blob


def lives_one(obj):
    return obj.type in {'MESH', 'CURVES'} and obj.blendermine_cloth.on and obj.visible_get()


class BLENDERMINE_PT_cloth(bpy.types.Panel):
    bl_label = "Minecraft: Cloth and Hair"
    bl_idname = "BLENDERMINE_PT_cloth"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "physics"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context):
        return context.object is not None and context.object.type in {'MESH', 'CURVES'}

    def draw_header(self, context):
        self.layout.prop(context.object.blendermine_cloth, "on", text="")

    def draw(self, context):
        obj, layout = context.object, self.layout
        c = obj.blendermine_cloth
        layout.use_property_split = True
        layout.active = c.on
        hair = is_hair(obj)
        if obj.type == 'MESH' and not hair:
            layout.prop_search(c, "pins", obj, "vertex_groups", text=tr("Tenu par", "Held By"))
            if len(obj.data.vertices) > MAX_VERTICES:
                layout.label(text=tr("Trop de sommets : %d au plus", "Too many vertices: %d at most") % MAX_VERTICES, icon='ERROR')
        col = layout.column(align=True)
        col.prop(c, "wind", text=tr("Prise au vent", "Wind"))
        col.prop(c, "weight", text=tr("Poids", "Weight"))
        if not hair:
            col.prop(c, "stiff", text=tr("Raideur", "Stiffness"))
        col.prop(c, "keep", text=tr("Garde sa forme", "Keeps its Shape"))
        col.prop(c, "damp", text=tr("Amortissement", "Damping"))
        layout.prop(c, "touch", text=tr("Touché par les joueurs et les créatures", "Touched by Creatures"))
        col = layout.column(align=True)
        col.prop(context.scene, "blendermine_breeze", text=tr("Vent de la scène (blocs/s)", "Wind of the Scene (blocks/s)"))
        col.prop(context.scene, "blendermine_breeze_from", text=tr("Direction", "Direction"))
        layout.label(text=tr("Les champs de force Wind de Blender soufflent aussi", "Blender's Wind force fields blow too"), icon='INFO')


CLASSES = (BlenderMineCloth, BLENDERMINE_PT_cloth)


def register():
    BLENDERMINE_PT_cloth.bl_label = tr("Minecraft : tissu et cheveux", "Minecraft: Cloth and Hair")
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Object.blendermine_cloth = bpy.props.PointerProperty(type=BlenderMineCloth)
    bpy.types.Scene.blendermine_breeze = bpy.props.FloatProperty(name="Wind", default=3.0, min=0.0, max=60.0, update=_changed,
                                                                 description="The wind that cloth and hair feel, in blocks per second; more of it in the rain and the thunder")
    bpy.types.Scene.blendermine_breeze_from = bpy.props.FloatProperty(name="Direction", default=math.radians(30), subtype='ANGLE', update=_changed)


def unregister():
    del bpy.types.Object.blendermine_cloth
    del bpy.types.Scene.blendermine_breeze
    del bpy.types.Scene.blendermine_breeze_from
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
