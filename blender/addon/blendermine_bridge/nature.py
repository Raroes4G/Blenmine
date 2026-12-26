# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Blender's simulations and Geometry Nodes on the real blocks of the world (terrain.py brings them):

- cloth, soft bodies, particles and fluids of the scene collide with the blocks around them: those sections of the world
  get the Collision physics (and are obstacles of fluids), and lose it when nothing simulates near them;
- "Sow on the Blocks" places points on the tops of the blocks around the 3D cursor (under the sky, not too steep, not on
  water), and a Geometry Nodes modifier puts the objects of a collection on them: grass, trees, rocks. The points are kept,
  so the sowing stays when the world is not shown."""
import math

import bpy
import numpy as np

from . import sync, terrain

COLLISION, EFFECTOR = "Blenmine collision", "Blenmine obstacle"
_BEFORE = {"BlenderMine collision": COLLISION, "BlenderMine obstacle": EFFECTOR}  # their names in the files of 0.12.3 and before
SIMULATED = {'CLOTH', 'SOFT_BODY', 'COLLISION'}


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


# ---------------------------------------------------------------- simulations


def _simulated(scene):
    """The boxes, in the world, of what simulates: cloth, soft bodies, particles with physics, fluid domains."""
    boxes, fluid = [], False
    for obj in scene.objects:
        if sync.of_world(obj) or obj.type != 'MESH':
            continue
        moves = any(m.type in {'CLOTH', 'SOFT_BODY'} for m in obj.modifiers)
        moves |= any(s.settings.physics_type != 'NO' and s.settings.type == 'EMITTER' for s in obj.particle_systems)
        domain = any(m.type == 'FLUID' and m.fluid_type == 'DOMAIN' for m in obj.modifiers)
        fluid |= domain
        if moves or domain:
            corners = np.array([obj.matrix_world @ __import__("mathutils").Vector(c) for c in obj.bound_box])
            boxes.append((corners.min(axis=0) - 8, corners.max(axis=0) + 8))
    return boxes, fluid


def touch(scene=None):
    """The sections of the world near what simulates take part in it; the others do not."""
    scene = scene or bpy.context.scene
    collection = bpy.data.collections.get(terrain.COLLECTION)
    if collection is None or scene is None:
        return
    wanted = getattr(scene, "blendermine_sim_terrain", True)
    boxes, fluid = _simulated(scene) if wanted else ([], False)
    for obj in collection.objects:
        if obj.type != 'MESH' or "version" not in obj:
            continue
        near = False
        if boxes:
            corners = np.array([obj.matrix_world @ __import__("mathutils").Vector(c) for c in obj.bound_box])
            low, high = corners.min(axis=0), corners.max(axis=0)
            near = any(np.all(low <= b_high) and np.all(high >= b_low) for b_low, b_high in boxes)
        for modifier in obj.modifiers:
            if modifier.name in _BEFORE:
                modifier.name = _BEFORE[modifier.name]
        collision = obj.modifiers.get(COLLISION)
        if near and collision is None:
            obj.modifiers.new(COLLISION, 'COLLISION')
            obj.collision.thickness_outer = 0.02
            obj.collision.cloth_friction = 5.0
        elif not near and collision is not None:
            obj.modifiers.remove(collision)
        effector = obj.modifiers.get(EFFECTOR)
        if near and fluid and effector is None:
            effector = obj.modifiers.new(EFFECTOR, 'FLUID')
            effector.fluid_type = 'EFFECTOR'
            effector.effector_settings.effector_type = 'COLLISION'
        elif not (near and fluid) and effector is not None:
            obj.modifiers.remove(effector)


def _after_flush():
    try:
        scene = bpy.context.scene
        if scene is not None:
            touch(scene)
    except Exception:
        import traceback
        traceback.print_exc()


# ---------------------------------------------------------------- sowing


SOW = "Blenmine sow"


def _tops(origin, radius, slope, sky_only):
    """Faces of the blocks that look up: middles of their corners (n, 4, 3), their sizes, in the world."""
    collection = bpy.data.collections.get(terrain.COLLECTION)
    if collection is None:
        return np.empty((0, 4, 3), dtype=np.float32), np.empty(0, dtype=np.float32)
    water = terrain.KINDS.index("Water")
    translucent = terrain.KINDS.index("Translucent")
    least = math.cos(math.radians(slope))
    found, areas = [], []
    for obj in collection.objects:
        if obj.type != 'MESH' or "version" not in obj or not len(obj.data.polygons):
            continue
        mesh = obj.data
        count = len(mesh.polygons)
        corners = np.empty(count * 4 * 3, dtype=np.float32)
        mesh.vertices.foreach_get("co", corners)  # four corners each, in order (terrain._fill)
        corners = corners.reshape(-1, 4, 3)
        matrix = np.array(obj.matrix_world, dtype=np.float32)
        corners = corners @ matrix[:3, :3].T + matrix[:3, 3]
        normals = np.cross(corners[:, 1] - corners[:, 0], corners[:, 2] - corners[:, 0])
        size = np.linalg.norm(normals, axis=1)
        up = normals[:, 2] / np.maximum(size, 1e-9)
        kinds = np.empty(count, dtype=np.int32)
        mesh.polygons.foreach_get("material_index", kinds)
        middles = corners.mean(axis=1)
        keep = (up >= least) & (kinds != water) & (kinds != translucent) & (size > 1e-4)
        keep &= np.linalg.norm(middles[:, :2] - np.array(origin[:2], dtype=np.float32), axis=1) <= radius
        if sky_only and "Tint" in mesh.color_attributes:
            tint = np.empty(count * 4 * 4, dtype=np.float32)
            mesh.color_attributes["Tint"].data.foreach_get("color_srgb", tint)
            keep &= tint.reshape(-1, 4, 4)[:, :, 3].mean(axis=1) > 0.5  # alpha: how much of the sky it sees
        found.append(corners[keep])
        areas.append(size[keep])
    if not found:
        return np.empty((0, 4, 3), dtype=np.float32), np.empty(0, dtype=np.float32)
    return np.concatenate(found), np.concatenate(areas)


def _tree(collection):
    """Instance on Points from a collection, turned and sized by the points' own attributes. One for each collection:
    change it in the node Collection Info."""
    name = "%s: %s" % (SOW, collection.name)
    tree = bpy.data.node_groups.get(name) or bpy.data.node_groups.get("BlenderMine sow: %s" % collection.name)  # as 0.12.3 called it
    if tree is not None:
        return tree
    tree = bpy.data.node_groups.new(name, 'GeometryNodeTree')
    face = tree.interface
    face.new_socket("Geometry", in_out='INPUT', socket_type='NodeSocketGeometry')
    face.new_socket("Geometry", in_out='OUTPUT', socket_type='NodeSocketGeometry')
    nodes, links = tree.nodes, tree.links
    group_in, group_out = nodes.new('NodeGroupInput'), nodes.new('NodeGroupOutput')
    plants = nodes.new('GeometryNodeCollectionInfo')
    plants.transform_space = 'ORIGINAL'
    plants.inputs["Separate Children"].default_value = True
    plants.inputs["Reset Children"].default_value = True
    place = nodes.new('GeometryNodeInstanceOnPoints')
    place.inputs["Pick Instance"].default_value = True
    turn = nodes.new('GeometryNodeInputNamedAttribute')
    turn.data_type = 'FLOAT_VECTOR'
    turn.inputs["Name"].default_value = "rotation"
    size = nodes.new('GeometryNodeInputNamedAttribute')
    size.data_type = 'FLOAT'
    size.inputs["Name"].default_value = "scale"
    pick = nodes.new('GeometryNodeInputNamedAttribute')
    pick.data_type = 'INT'
    pick.inputs["Name"].default_value = "pick"
    links.new(group_in.outputs[0], place.inputs["Points"])
    plants.inputs["Collection"].default_value = collection
    links.new(plants.outputs[0], place.inputs["Instance"])
    links.new(pick.outputs["Attribute"], place.inputs["Instance Index"])
    links.new(turn.outputs["Attribute"], place.inputs["Rotation"])
    links.new(size.outputs["Attribute"], place.inputs["Scale"])
    links.new(place.outputs[0], group_out.inputs[0])
    for i, node in enumerate((group_in, plants, turn, size, pick, place, group_out)):
        node.location = (i * 200 - 600, 0)
    return tree


def _plants():
    """A tuft of grass, for who has nothing else to sow."""
    collection = bpy.data.collections.get(tr("Plantes", "Plants"))
    if collection is not None and len(collection.objects):
        return collection
    collection = collection or bpy.data.collections.new(tr("Plantes", "Plants"))
    mesh = bpy.data.meshes.new(tr("Touffe", "Tuft"))
    blades = []
    for k in range(3):
        a = k * math.pi / 3
        dx, dy = math.cos(a) * 0.4, math.sin(a) * 0.4
        blades.append([(-dx, -dy, 0), (dx, dy, 0), (dx * 0.3, dy * 0.3, 0.7), (-dx * 0.3, -dy * 0.3, 0.7)])
    vertices = [v for blade in blades for v in blade]
    mesh.from_pydata(vertices, [], [(i * 4, i * 4 + 1, i * 4 + 2, i * 4 + 3) for i in range(3)])
    material = bpy.data.materials.new(tr("Herbe", "Grass"))
    material.diffuse_color = (0.25, 0.55, 0.18, 1.0)
    if material.node_tree is None:
        material.use_nodes = True
    shader = next((n for n in material.node_tree.nodes if n.type == 'BSDF_PRINCIPLED'), None)
    if shader is not None:
        shader.inputs["Base Color"].default_value = material.diffuse_color
    mesh.materials.append(material)
    tuft = bpy.data.objects.new(tr("Touffe", "Tuft"), mesh)
    collection.objects.link(tuft)
    collection.use_fake_user = True  # kept out of the scene: only its instances are seen
    return collection


def sow(scene, origin, radius=12.0, density=0.6, slope=30.0, seed=0, sky_only=True, plants=None, low=0.7, high=1.3):
    """Returns the object of the sowing, or None if no block is there to sow on."""
    faces, areas = _tops(origin, radius, slope, sky_only)
    if not len(faces):
        return None
    rng = np.random.default_rng(seed)
    counts = rng.poisson(areas * density)
    which = np.repeat(np.arange(len(faces)), counts)
    if not len(which):
        return None
    u, v = rng.random(len(which)), rng.random(len(which))
    c = faces[which]
    points = (c[:, 0] * ((1 - u) * (1 - v))[:, None] + c[:, 1] * (u * (1 - v))[:, None] + c[:, 2] * (u * v)[:, None] + c[:, 3] * ((1 - u) * v)[:, None])
    plants = plants or _plants()
    kinds = max(1, len([o for o in plants.objects if o.parent is None]))
    mesh = bpy.data.meshes.new(tr("Semis", "Sowing"))
    mesh.vertices.add(len(points))
    mesh.vertices.foreach_set("co", points.astype(np.float32).ravel())
    rotation = np.zeros((len(points), 3), dtype=np.float32)
    rotation[:, 2] = rng.random(len(points)) * 2 * math.pi
    mesh.attributes.new("rotation", 'FLOAT_VECTOR', 'POINT').data.foreach_set("vector", rotation.ravel())
    mesh.attributes.new("scale", 'FLOAT', 'POINT').data.foreach_set("value", (low + (high - low) * rng.random(len(points))).astype(np.float32))
    mesh.attributes.new("pick", 'INT', 'POINT').data.foreach_set("value", rng.integers(0, kinds, len(points)).astype(np.int32))
    obj = bpy.data.objects.new(tr("Semis", "Sowing"), mesh)
    scene.collection.objects.link(obj)
    modifier = obj.modifiers.new(SOW, 'NODES')
    modifier.node_group = _tree(plants)
    return obj


class BLENDERMINE_OT_sow(bpy.types.Operator):
    bl_idname = "blendermine.sow"
    bl_label = "Sow on the Blocks"
    bl_description = ("Grass, trees or rocks on the tops of the real blocks around the 3D cursor, with Geometry Nodes: the objects of a "
                      "collection, turned and sized at random. The world must be shown (MC Viewport)")
    bl_options = {'REGISTER', 'UNDO'}

    radius: bpy.props.FloatProperty(name="Radius", default=12.0, min=1.0, max=64.0)
    density: bpy.props.FloatProperty(name="Per Block", default=0.6, min=0.01, max=16.0)
    slope: bpy.props.FloatProperty(name="Steepest (degrees)", default=30.0, min=0.0, max=89.0)
    seed: bpy.props.IntProperty(name="Seed", default=0)
    sky: bpy.props.BoolProperty(name="Only Under the Sky", default=True)
    collection: bpy.props.StringProperty(name="Collection", default="", description="The collection whose objects are sown; a tuft of grass without one")

    def execute(self, context):
        plants = bpy.data.collections.get(self.collection) if self.collection else None
        obj = sow(context.scene, tuple(context.scene.cursor.location), self.radius, self.density, self.slope, self.seed, self.sky, plants)
        if obj is None:
            self.report({'WARNING'}, tr("Aucun bloc ici : montrez le monde (MC Viewport) et placez le curseur 3D dessus.",
                                        "No block here: show the world (MC Viewport) and put the 3D cursor on it."))
            return {'CANCELLED'}
        for other in context.view_layer.objects:
            other.select_set(False)
        obj.select_set(True)
        context.view_layer.objects.active = obj
        self.report({'INFO'}, tr("%d plantes semées", "%d plants sown") % len(obj.data.vertices))
        return {'FINISHED'}

    def draw(self, context):
        layout = self.layout
        layout.prop_search(self, "collection", bpy.data, "collections", text=tr("Collection", "Collection"))
        for name in ("radius", "density", "slope", "seed", "sky"):
            layout.prop(self, name)


def _menu(self, _context):
    self.layout.operator("blendermine.sow", icon='OUTLINER_OB_POINTCLOUD', text=tr("Semer sur les blocs", "Sow on the Blocks"))


def register():
    bpy.types.Scene.blendermine_sim_terrain = bpy.props.BoolProperty(
        name="Simulations Touch the Blocks", default=True,
        description="Cloth, soft bodies, particles and fluids of the scene collide with the blocks of the world around them")
    bpy.utils.register_class(BLENDERMINE_OT_sow)
    from . import ui
    ui.BLENDERMINE_MT_menu.append(_menu)
    sync.after_flush.append(_after_flush)


def unregister():
    if _after_flush in sync.after_flush:
        sync.after_flush.remove(_after_flush)
    from . import ui
    ui.BLENDERMINE_MT_menu.remove(_menu)
    bpy.utils.unregister_class(BLENDERMINE_OT_sow)
    del bpy.types.Scene.blendermine_sim_terrain
