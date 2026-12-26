# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""What falls, rolls and breaks in the world:

- extra "physics": the active Rigid Bodies of the scene, their shape, mass, friction and bounciness, and the Rigid Body
  Constraints between them. Minecraft simulates them (core/physics), among its blocks and its creatures;
- extra "breakable": the objects one can break, already cut in pieces here. The pieces are meshes like the others, unseen
  as long as the object is whole.

The simulation of Blender itself, on the timeline, is not sent for those: it is another one."""
import hashlib
import math
import random

import bpy
import numpy as np

from . import extract, extras, link, sync, vehicles

PIECE = "#piece"
MAX_BODIES = 400
MAX_TRIANGLES = 40000


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _parents(obj):
    while obj is not None:
        yield obj
        obj = obj.parent


def falls(obj):
    """Its place comes from the physics of the world, rather than from Blender's timeline or from a script."""
    body = obj.rigid_body
    if any(one.blendermine_script is not None for one in _parents(obj)):
        return False
    if vehicles.is_one(obj):
        return True
    if any(vehicles.is_one(one) or one.rigid_body is not None and one.rigid_body.type == 'ACTIVE' and one.rigid_body.collision_shape == 'COMPOUND'
           for one in _parents(obj.parent)):
        return False   # a part of that
    return body is not None and body.enabled and body.type == 'ACTIVE' and not body.kinematic


def live(scene):
    return scene.blendermine_physics


def driven(scene):
    """The names of the objects that fall, and of those that belong to them: their baked animation means nothing."""
    if not live(scene):
        return set()
    found = set()
    for obj in scene.objects:
        if falls(obj):
            found.update(one.name_full for one in (obj, *obj.children_recursive))
    return found


def rest(obj):
    """Where it is before anything falls: Blender's own simulation is only in the evaluated copy."""
    obj = obj.original
    if not falls(obj):
        return obj.matrix_world.copy()
    if obj.parent is None:
        return obj.matrix_basis.copy()
    if obj.parent_type == 'OBJECT':
        return rest(obj.parent) @ obj.matrix_parent_inverse @ obj.matrix_basis
    return obj.matrix_world.copy()


def _flat(matrix):
    return [round(v, 6) for row in matrix for v in row]


def _shape(kind):
    if kind == 'MESH':
        return 'HOLLOW'
    return kind if kind in {'BOX', 'SPHERE', 'CAPSULE', 'CYLINDER', 'CONE', 'COMPOUND'} else 'HULL'


def _ways(bond, scene):
    """What a constraint lets move along and around its three axes: low, high (low > high: free), stiffness, damping, and a motor."""
    free, held = [1.0, -1.0, 0.0, 0.0], [0.0, 0.0, 0.0, 0.0]
    ways = []
    for turns in (False, True):
        for axis in "xyz":
            name = "%s_%s" % ("ang" if turns else "lin", axis)
            limited = getattr(bond, "use_limit_" + name)
            low, high = getattr(bond, "limit_%s_lower" % name), getattr(bond, "limit_%s_upper" % name)
            limit = [round(low, 5), round(high, 5), 0.0, 0.0] if limited and low <= high else list(free)
            way = list(held)
            if bond.type in {'GENERIC', 'GENERIC_SPRING'}:
                way = limit
                if bond.type == 'GENERIC_SPRING' and getattr(bond, "use_spring_%s%s" % ("ang_" if turns else "", axis)):
                    way[2] = round(getattr(bond, "spring_stiffness_%s%s" % ("ang_" if turns else "", axis)), 4)
                    way[3] = round(getattr(bond, "spring_damping_%s%s" % ("ang_" if turns else "", axis)), 4)
            elif bond.type == 'HINGE' and name == "ang_z" or bond.type in {'SLIDER', 'PISTON'} and name == "lin_x" or bond.type == 'PISTON' and name == "ang_x":
                way = limit
            elif bond.type == 'MOTOR':
                way = list(free)
                if name == "lin_x" and bond.use_motor_lin:
                    way += [round(bond.motor_lin_target_velocity, 4), round(bond.motor_lin_max_impulse, 4)]
                if name == "ang_x" and bond.use_motor_ang:
                    way += [round(bond.motor_ang_target_velocity, 4), round(bond.motor_ang_max_impulse, 4)]
            ways.append(way)
    return ways


def _groups(body):
    return sum(1 << i for i, on in enumerate(body.collision_collections) if on)


@extras.producer("physics")
def _physics(scene, depsgraph):
    if not live(scene):
        return None
    bodies, by_name = [], {}
    for obj in scene.objects:
        if len(bodies) >= MAX_BODIES:
            break
        if obj.type != 'MESH' or not falls(obj) or not obj.visible_get() or not len(obj.data.vertices):
            continue
        body = obj.rigid_body
        by_name[obj.name] = obj.name_full
        if body is None:   # a vehicle
            numbers = {"shape": 'HULL', "mass": round(obj.blendermine_vehicle.mass, 4), "friction": 0.4, "bounce": 0.05, "linear": 0.01, "angular": 0.1, "groups": 1}
        else:
            numbers = {"shape": _shape(body.collision_shape), "mass": round(body.mass, 4), "friction": round(body.friction, 4), "bounce": round(body.restitution, 4),
                       "linear": round(body.linear_damping, 4), "angular": round(body.angular_damping, 4), "groups": _groups(body)}
        if vehicles.is_one(obj):
            numbers["vehicle"] = vehicles.describe(obj, depsgraph, rest(obj))
        bodies.append({"name": obj.name_full, "key": obj.name_full, "parts": {obj.name_full: _flat(rest(obj))}, **numbers})
    if not bodies:
        return None
    index = {body["name"]: body for body in bodies}
    # what belongs to a body goes with it
    for instance in depsgraph.object_instances:
        obj = instance.object
        if not instance.show_self or not extract.has_geometry(obj):
            continue
        key = sync.instance_key(instance, obj.name_full)
        if key in index:
            continue
        base = obj.original if not instance.is_instance else instance.parent.original if instance.parent else None
        owner = next((one for one in _parents(base) if one.name_full in index), None) if base is not None else None
        if owner is None:
            continue
        now = owner.evaluated_get(depsgraph).matrix_world
        index[owner.name_full]["parts"][key] = _flat(rest(owner) @ now.inverted_safe() @ instance.matrix_world)
    bonds = []
    for obj in scene.objects:
        bond = obj.rigid_body_constraint
        if bond is None or not bond.enabled:
            continue
        ends = [one.name_full if one is not None else "" for one in (bond.object1, bond.object2)]
        if not any(name in index for name in ends):
            continue
        matrix = obj.matrix_world
        middle, places = matrix.translation, []
        more = {}
        if bond.type not in {'POINT', 'HINGE', 'FIXED'} or bond.type == 'HINGE' and bond.use_limit_ang_z:
            places = [middle]
            more = {"axes": [round(v, 6) for axis in matrix.to_3x3().normalized().col for v in axis], "ways": _ways(bond, scene)}
        elif bond.type == 'POINT':
            places = [middle]
        elif bond.type == 'HINGE':  # around its Z
            axis = matrix.to_3x3().col[2].normalized() * 0.5
            places = [middle - axis, middle + axis]
        else:
            axes = matrix.to_3x3().normalized()
            places = [middle, middle + axes.col[0] * 0.5, middle + axes.col[1] * 0.5]
        bonds.append({"a": ends[0], "b": ends[1], "places": [[round(v, 5) for v in p] for p in places],
                      "breaks": round(bond.breaking_threshold * scene.render.fps, 3) if bond.use_breaking else 0, "touch": not bond.disable_collisions, **more})
    gravity = -scene.gravity[2] if scene.use_gravity else 0.0
    return {"gravity": round(gravity, 4), "bodies": bodies, "bonds": bonds}


# ---------------------------------------------------------------- pieces


_cut = {}      # name of an object -> (signature, [pieces: (ranges, bytes, corner count, vertex count)])
_shown = {}    # name of an object -> signature of the pieces that Minecraft has


def forget():
    """Minecraft forgot everything."""
    _shown.clear()


def breakable(obj):
    return obj.type in {'MESH', 'CURVE', 'SURFACE', 'META', 'FONT'} and obj.blendermine_breaks and obj.visible_get()


def _signature(obj, arrays):
    ranges, vertices, index, _count = arrays
    inside = obj.blendermine_break_inside
    text = repr((ranges, obj.blendermine_break_pieces, obj.blendermine_break_seed, inside.name_full if inside is not None else ""))
    return hashlib.blake2b(vertices + index.tobytes() + text.encode("utf-8"), digest_size=16).hexdigest()


def _to_bmesh(arrays):
    """The triangles as Minecraft has them, with what each corner carries."""
    import bmesh
    ranges, raw, index, count = arrays
    data = np.frombuffer(raw, dtype=extract.VERTEX)
    bm = bmesh.new()
    normal, uv, color = bm.loops.layers.float_vector.new("n"), bm.loops.layers.uv.new("uv"), bm.loops.layers.float_color.new("c")
    places = np.zeros((count, 3), dtype=np.float32)
    places[index] = data["co"]
    verts = [bm.verts.new(p) for p in places.tolist()]
    co_n, co_uv, co_c = (data["no"][:, :3] / 127.0).tolist(), data["uv"].tolist(), (data["col"] / 255.0).tolist()
    corners = index.tolist()
    for slot, (_name, first, size) in enumerate(ranges):
        for i in range(first, first + size, 3):
            a, b, c = corners[i], corners[i + 1], corners[i + 2]
            if a == b or b == c or a == c:
                continue
            try:
                face = bm.faces.new((verts[a], verts[b], verts[c]))
            except ValueError:
                continue  # the same one twice
            face.material_index = slot
            for k, loop in enumerate(face.loops):
                loop[normal], loop[uv].uv, loop[color] = co_n[i + k], co_uv[i + k], co_c[i + k]
    loose = [v for v in bm.verts if not v.link_faces]
    for v in loose:
        bm.verts.remove(v)
    return bm


def _close(bm, edges, plane, inside, size):
    """The new side that a cut makes."""
    import bmesh
    edges = [e for e in edges if e.is_valid and len(e.link_faces) == 1]
    if len(edges) < 3:
        return
    made = bmesh.ops.triangle_fill(bm, use_beauty=False, use_dissolve=False, edges=edges, normal=plane)
    faces = [f for f in made["geom"] if isinstance(f, bmesh.types.BMFace)]
    normal, uv, color = bm.loops.layers.float_vector["n"], bm.loops.layers.uv["uv"], bm.loops.layers.float_color["c"]
    a = plane.orthogonal().normalized()
    b = plane.cross(a)
    for face in faces:
        face.normal_update()
        if face.normal.dot(plane) < 0:
            face.normal_flip()
        face.material_index = inside
        for loop in face.loops:
            co = loop.vert.co
            loop[normal] = plane
            loop[uv].uv = (co.dot(a) / size, co.dot(b) / size)
            loop[color] = (1.0, 1.0, 1.0, 1.0)


def _pack(bm, names):
    triangles = bm.calc_loop_triangles()
    if not triangles:
        return None
    normal, uv, color = bm.loops.layers.float_vector["n"], bm.loops.layers.uv["uv"], bm.loops.layers.float_color["c"]
    triangles.sort(key=lambda t: t[0].face.material_index)
    bm.verts.index_update()
    corners = [loop for triangle in triangles for loop in triangle]
    out = np.zeros(len(corners), dtype=extract.VERTEX)
    out["co"] = [loop.vert.co[:] for loop in corners]
    n = np.array([loop[normal][:] for loop in corners], dtype=np.float32)
    n /= np.maximum(np.linalg.norm(n, axis=1)[:, None], 1e-6)
    out["no"][:, :3] = np.clip(np.rint(n * 127.0), -127, 127).astype(np.int8)
    out["uv"] = [loop[uv].uv[:] for loop in corners]
    out["col"] = np.clip(np.rint(np.array([loop[color][:] for loop in corners]) * 255.0), 0, 255).astype(np.uint8)
    ranges = []
    for i, triangle in enumerate(triangles):
        name = names[triangle[0].face.material_index]
        if ranges and ranges[-1][0] == name:
            ranges[-1][2] += 3
        else:
            ranges.append([name, i * 3, 3])
    index = np.array([loop.vert.index for loop in corners], dtype="<u4")
    return ranges, out.tobytes() + index.tobytes(), len(corners), len(bm.verts)


def cut(obj, arrays):
    """The pieces of an object: the cells around points thrown in it (a Voronoi fracture)."""
    import bmesh
    from mathutils import Vector
    names = [r[0] for r in arrays[0]]
    inside = obj.blendermine_break_inside
    if inside is not None:
        names.append(inside.name_full)
    inner = len(names) - 1 if inside is not None else 0
    whole = _to_bmesh(arrays)
    pieces = []
    try:
        if not len(whole.verts):
            return []
        co = np.array([v.co[:] for v in whole.verts])
        low, high = co.min(axis=0), co.max(axis=0)
        size = float(max(high - low)) or 1.0
        rng = random.Random(obj.blendermine_break_seed * 7919 + len(co))
        count = max(2, obj.blendermine_break_pieces)
        # as evenly as chance allows: each new point is the farthest of a few
        points = []
        for _ in range(count):
            tries = [Vector([rng.uniform(low[k], high[k]) for k in range(3)]) for _ in range(6)]
            points.append(max(tries, key=lambda p: min(((p - q).length for q in points), default=0)))
        for i, point in enumerate(points):
            bm = whole.copy()
            try:
                others = sorted((q for j, q in enumerate(points) if j != i), key=lambda q: (q - point).length_squared)
                for other in others:
                    if not bm.faces:
                        break
                    reach = max((v.co - point).length for v in bm.verts)
                    away = other - point
                    if away.length / 2 >= reach:
                        break  # the farther ones are out of reach too
                    plane = away.normalized()
                    done = bmesh.ops.bisect_plane(bm, geom=bm.verts[:] + bm.edges[:] + bm.faces[:], dist=size * 1e-6, plane_co=(point + other) / 2, plane_no=plane,
                                                  clear_outer=True)
                    _close(bm, [e for e in done["geom_cut"] if isinstance(e, bmesh.types.BMEdge)], plane, inner, size)
                packed = _pack(bm, names) if bm.faces else None
                if packed is not None:
                    pieces.append(packed)
            finally:
                bm.free()
    finally:
        whole.free()
    return pieces


def send_pieces(scene, depsgraph):
    """Before a save: cuts what is new or has changed, and gives its pieces to Minecraft."""
    if not link.connected():
        return
    present, any_sent = set(), False
    for obj in scene.objects:
        if not breakable(obj):
            continue
        evaluated = obj.evaluated_get(depsgraph)
        arrays = extract.mesh_arrays(evaluated, depsgraph)
        if arrays is None:
            continue
        if len(arrays[2]) > MAX_TRIANGLES * 3:
            link.send({"type": "notice", "level": "warning", "key": "break_too_big", "name": obj.name})
            continue
        name = obj.name_full
        present.add(name)
        signature = _signature(obj, arrays)
        if name not in _cut or _cut[name][0] != signature:
            _cut[name] = (signature, cut(obj, arrays))
        solid = sync.is_solid(evaluated)
        state = (signature, solid)
        if _shown.get(name) == state:
            continue
        old = _shown.get(name)
        pieces = _cut[name][1]
        items = []
        for i, (ranges, data, corners, vertices) in enumerate(pieces):
            key = "%s%s%d" % (name, PIECE, i)
            for material in {r[0] for r in ranges}:
                if material and material not in sync.state.materials:
                    sync._send_material(material)
            link.send({"type": "mesh", "id": key, "corners": corners, "vertices": vertices, "ranges": ranges}, data)
            items.append([key, key, solid])
        if items:
            link.send({"type": "objects", "items": items}, bytes(64 * len(items)))  # unseen until it breaks
        if old is not None:
            gone = ["%s%s%d" % (name, PIECE, i) for i in range(len(pieces), 200)]
            link.send({"type": "remove", "objects": gone, "meshes": gone})
        _shown[name] = state
        any_sent = True
    for name in [name for name in _shown if name not in present]:
        gone = ["%s%s%d" % (name, PIECE, i) for i in range(200)]
        link.send({"type": "remove", "objects": gone, "meshes": gone})
        del _shown[name]
        _cut.pop(name, None)
        any_sent = True
    if any_sent:
        sync.state.dirty = True


@extras.producer("breakable")
def _breakable(scene, depsgraph):
    objects = []
    for obj in scene.objects:
        name = obj.name_full
        if name not in _shown or name not in _cut or not breakable(obj):
            continue
        body = obj.rigid_body
        keys = [name] + [child.name_full for child in obj.children_recursive if extract.has_geometry(child)]
        objects.append({
            "name": name, "key": name, "keys": keys, "rest": _flat(rest(obj)), "strength": round(obj.blendermine_break_strength, 3),
            "falls": bool(obj.blendermine_break_falling), "mends": round(obj.blendermine_break_mends, 2), "cleans": round(obj.blendermine_break_cleans, 2),
            "sound": obj.blendermine_break_sound.lower(), "mass": round(body.mass if body is not None else obj.blendermine_break_mass, 4),
            "friction": round(body.friction if body is not None else 0.6, 4), "bounce": round(body.restitution if body is not None else 0.05, 4),
            "pieces": ["%s%s%d" % (name, PIECE, i) for i in range(len(_cut[name][1]))]})
    return {"objects": objects} if objects else None


# ---------------------------------------------------------------- panel


def draw(layout, context):
    """In the Physics tab, under "Solid in Minecraft"."""
    obj, scene = context.object, context.scene
    if obj.rigid_body is not None:
        box = layout.box()
        box.prop(scene, "blendermine_physics", text=tr("Rigid Body en direct dans Minecraft (toute la scène)", "Live Rigid Bodies in Minecraft (whole scene)"))
        if live(scene):
            if falls(obj):
                box.label(text=tr("Tombe, roule et se fait pousser dans le monde", "Falls, rolls and is pushed in the world"), icon='CHECKMARK')
                if obj.rigid_body.collision_shape == 'MESH':
                    box.label(text=tr("Avec ses creux : il peut contenir des choses", "With its hollows: it can hold things"), icon='CHECKMARK')
                elif obj.rigid_body.collision_shape == 'CONVEX_HULL':
                    box.label(text=tr("Forme « Mesh » : un bol, un panier garde ses creux", "Shape \"Mesh\": a bowl, a basket keeps its hollows"), icon='INFO')
            elif obj.blendermine_script is not None:
                box.label(text=tr("Son script le déplace : pas de physique", "Its script moves it: no physics"), icon='INFO')
            else:
                box.label(text=tr("Les autres tombent dessus ; lui ne tombe pas", "Others land on it; it does not fall"), icon='INFO')
    if obj.type not in {'MESH', 'CURVE', 'SURFACE', 'META', 'FONT'}:
        return
    box = layout.box()
    box.prop(obj, "blendermine_breaks", text=tr("Se casse dans Minecraft", "Breaks in Minecraft"))
    if obj.blendermine_breaks:
        col = box.column()
        col.use_property_split = True
        col.prop(obj, "blendermine_break_pieces", text=tr("Morceaux", "Pieces"))
        col.prop(obj, "blendermine_break_seed", text=tr("Hasard", "Seed"))
        col.prop(obj, "blendermine_break_strength", text=tr("Solidité", "Strength"))
        if obj.rigid_body is not None:
            col.prop(obj, "blendermine_break_falling", text=tr("Se casse en tombant", "Breaks When It Falls"))
        else:
            col.prop(obj, "blendermine_break_mass", text=tr("Masse (kg)", "Mass (kg)"))
        col.prop(obj, "blendermine_break_inside", text=tr("Matériau intérieur", "Inner Material"))
        col.prop(obj, "blendermine_break_sound", text=tr("Bruit", "Noise"))
        col.prop(obj, "blendermine_break_mends", text=tr("Se répare après (s)", "Whole Again After (s)"))
        col.prop(obj, "blendermine_break_cleans", text=tr("Morceaux effacés après (s)", "Pieces Gone After (s)"))
        box.label(text=tr("Avec une pioche, ou une explosion", "With a pickaxe, or an explosion"), icon='INFO')


def _changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


_PROPS = ("blendermine_breaks", "blendermine_break_pieces", "blendermine_break_seed", "blendermine_break_strength", "blendermine_break_falling", "blendermine_break_mass",
          "blendermine_break_inside", "blendermine_break_sound", "blendermine_break_mends", "blendermine_break_cleans")


def register():
    bpy.types.Scene.blendermine_physics = bpy.props.BoolProperty(
        name="Live Rigid Bodies", default=True, update=_changed,
        description="The active Rigid Bodies fall, roll and push each other in the Minecraft world, among its blocks and creatures. Otherwise the world plays their simulation on the timeline")
    Object = bpy.types.Object
    Object.blendermine_breaks = bpy.props.BoolProperty(name="Breaks in Minecraft", default=False, update=_changed, description="A pickaxe or an explosion breaks this object in pieces")
    Object.blendermine_break_pieces = bpy.props.IntProperty(name="Pieces", default=15, min=2, max=120, soft_max=60, update=_changed)
    Object.blendermine_break_seed = bpy.props.IntProperty(name="Seed", default=0, min=0, max=100000, update=_changed, description="Another number, other pieces")
    Object.blendermine_break_strength = bpy.props.FloatProperty(name="Strength", default=3.0, min=0.1, max=100.0, soft_max=20.0, update=_changed,
                                                                description="1 is glass, 3 is wood, 10 is stone: how many blows of a stone pickaxe, or how near the explosion")
    Object.blendermine_break_falling = bpy.props.BoolProperty(name="Breaks When It Falls", default=True, update=_changed, description="A blow that is strong enough breaks it")
    Object.blendermine_break_mass = bpy.props.FloatProperty(name="Mass", default=50.0, min=0.01, soft_max=5000.0, update=_changed, description="Of all its pieces together, in kilograms")
    Object.blendermine_break_inside = bpy.props.PointerProperty(type=bpy.types.Material, name="Inner Material", update=_changed, description="What one sees inside. Its first material if there is none")
    Object.blendermine_break_sound = bpy.props.EnumProperty(name="Noise", default='STONE', update=_changed, items=(
        ('STONE', "Stone", ""), ('WOOD', "Wood", ""), ('GLASS', "Glass", ""), ('METAL', "Metal", ""), ('POTTERY', "Pottery", "")))
    Object.blendermine_break_mends = bpy.props.FloatProperty(name="Whole Again", default=0.0, min=0.0, soft_max=600.0, update=_changed, description="Seconds after which it is whole again at its place; 0 for never")
    Object.blendermine_break_cleans = bpy.props.FloatProperty(name="Pieces Gone", default=0.0, min=0.0, soft_max=600.0, update=_changed, description="Seconds after which its pieces are gone; 0 for never")


def unregister():
    for name in _PROPS:
        delattr(bpy.types.Object, name)
    del bpy.types.Scene.blendermine_physics
