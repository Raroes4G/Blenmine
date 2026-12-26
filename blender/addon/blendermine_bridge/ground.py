# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The natural ground of the Minecraft world, dug and sculpted from Blender:

- "Sculpt the Ground" brings the ground around the 3D cursor as one smooth mesh. Any tool changes it: Sculpt Mode, Edit Mode,
  modifiers, booleans;
- any mesh may be a tool that digs (a tunnel, a cave) or that fills;
- "Apply to the World" compares: the blocks that are no longer inside are dug, those that are now are filled with the earth and
  the stone of the place. Minecraft can take it back (/blenmine blocks undo)."""
import json

import bpy
import numpy as np
from mathutils import Matrix, Vector
from mathutils.bvhtree import BVHTree

from . import extract, link, sync

GROUND = "blendermine_ground"      # on the mesh object: what it was made of
MASK = "blendermine_ground_mask"   # on its mesh: the blocks that were inside it at first
MOST = 160 * 128 * 160


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    pass   # it changes nothing in the game until it is applied


# ---------------------------------------------------------------- blocks to a mesh


def _nets(solid, smooth):
    """The surface between what is solid and what is not, a corner for each eight cells that are not all alike (Surface Nets).
    solid is [x, y, z], with air all around. Returns (vertices, quads), one unit for a cell, the cell 0 from 0 to 1."""
    s = solid.astype(np.int8)
    count = sum(s[i:i + s.shape[0] - 1, j:j + s.shape[1] - 1, k:k + s.shape[2] - 1] for i in (0, 1) for j in (0, 1) for k in (0, 1))
    mixed = (count > 0) & (count < 8)
    number = np.full(mixed.shape, -1, dtype=np.int64)
    number[mixed] = np.arange(np.count_nonzero(mixed))
    cells = np.argwhere(mixed)
    total, times = np.zeros((len(cells), 3), dtype=np.float32), np.zeros(len(cells), dtype=np.float32)
    corners = [np.array((i, j, k)) for i in (0, 1) for j in (0, 1) for k in (0, 1)]
    for a in corners:
        for axis in range(3):
            if a[axis]:
                continue
            b = a.copy()
            b[axis] = 1
            one, two = s[tuple((cells + a).T)], s[tuple((cells + b).T)]
            cut = one != two
            middle = (a + b) * 0.5
            total[cut] += middle
            times[cut] += 1.0
    vertices = cells + total / np.maximum(times, 1.0)[:, None] + 0.5   # the middles of the cells are at .5
    quads = []
    for axis in range(3):
        u, v = (axis + 1) % 3, (axis + 2) % 3
        low, high = [slice(None)] * 3, [slice(None)] * 3
        low[axis], high[axis] = slice(0, -1), slice(1, None)
        one, two = s[tuple(low)], s[tuple(high)]
        for sign in (1, -1):
            at = np.argwhere((one - two) == sign)
            if not len(at):
                continue
            du, dv = np.zeros(3, dtype=np.int64), np.zeros(3, dtype=np.int64)
            du[u], dv[v] = 1, 1
            ring = [number[tuple((at - o).T)] for o in (np.zeros(3, dtype=np.int64), du, du + dv, dv)]
            quad = np.stack(ring if sign > 0 else ring[::-1], axis=1)
            quads.append(quad)
    quads = np.concatenate(quads) if quads else np.empty((0, 4), dtype=np.int64)
    if smooth and len(vertices):
        first = vertices.copy()
        a, b = quads.reshape(-1), np.roll(quads, -1, axis=1).reshape(-1)
        for _ in range(smooth):
            total, times = np.zeros_like(vertices), np.zeros(len(vertices), dtype=np.float32)
            for p, q in ((a, b), (b, a)):
                for k in range(3):
                    total[:, k] += np.bincount(p, weights=vertices[q, k], minlength=len(vertices))
                times += np.bincount(p, minlength=len(vertices))
            vertices = np.clip(vertices + (total / np.maximum(times, 1.0)[:, None] - vertices) * 0.6, first - 0.45, first + 0.45)   # no block changes side
    return vertices.astype(np.float32), quads.astype(np.int32)


def _material():
    material = bpy.data.materials.get("Minecraft Ground")
    if material is None:
        material = bpy.data.materials.new("Minecraft Ground")
        material[sync.REFERENCE] = True
        tree = material.node_tree
        shader = next(n for n in tree.nodes if n.type == 'BSDF_PRINCIPLED')
        shader.inputs["Roughness"].default_value = 1.0
        color = tree.nodes.new("ShaderNodeVertexColor")
        color.layer_name = "Ground"
        tree.links.new(color.outputs["Color"], shader.inputs["Base Color"])
    return material


@link.on("mc_ground")
def _arrived(message, blob):
    """The blocks of a box of the world: whether each is ground (z, then y, then x), and the colours of those that are."""
    nx, ny, nz = message["size"]
    if not nx:
        return
    count = nx * ny * nz
    bits = np.unpackbits(np.frombuffer(blob, dtype=np.uint8, count=(count + 7) // 8), bitorder='little')[:count].astype(bool)
    solid = bits.reshape(nz, ny, nx).transpose(2, 1, 0)   # x, y, z of the world
    colors = np.frombuffer(blob, dtype=np.uint8, offset=(count + 7) // 8, count=count * 3).reshape(nz, ny, nx, 3).transpose(2, 1, 0, 3)
    if not solid.any():
        return
    padded = np.zeros((nx + 2, ny + 2, nz + 2), dtype=bool)
    padded[1:-1, 1:-1, 1:-1] = solid
    vertices, quads = _nets(padded, message.get("smooth", 2))
    vertices = vertices - 1.0
    corner = np.array(message["from"], dtype=np.float64)
    toscene = np.array(message["matrix"], dtype=np.float64).reshape(3, 4)   # from the world to Blender's axes
    placed = (vertices + corner) @ toscene[:, :3].T + toscene[:, 3]
    origin = placed.mean(axis=0)
    window = bpy.data.window_managers[0].windows[0]
    scene, layer = window.scene, window.view_layer
    with bpy.context.temp_override(window=window):
        if layer.objects.active is not None and layer.objects.active.mode != 'OBJECT':
            bpy.ops.object.mode_set(mode='OBJECT')
        mesh = bpy.data.meshes.new("Minecraft Ground")
        mesh.vertices.add(len(vertices))
        mesh.vertices.foreach_set("co", (placed - origin).astype(np.float32).ravel())
        mesh.loops.add(len(quads) * 4)
        mesh.loops.foreach_set("vertex_index", quads.ravel())
        mesh.polygons.add(len(quads))
        mesh.polygons.foreach_set("loop_start", np.arange(len(quads), dtype=np.int32) * 4)
        mesh.update(calc_edges=True)
        mesh.validate()
        near = np.clip(np.floor(vertices - 0.25).astype(np.int64), 0, (nx - 1, ny - 1, nz - 1))
        paint = np.zeros((len(vertices), 4), dtype=np.float32)
        best = np.zeros((len(vertices), 3), dtype=np.float32)
        for offset in ((0, 0, 0), (1, 0, 0), (0, 0, 1), (1, 0, 1), (0, -1, 0), (0, 1, 0), (-1, 0, 0), (0, 0, -1)):   # of a block that is there
            cell = np.clip(near + offset, 0, (nx - 1, ny - 1, nz - 1))
            found = solid[tuple(cell.T)] & (paint[:, 3] == 0)
            best[found] = colors[tuple(cell[found].T)] / 255.0
            paint[found, 3] = 1.0
        paint[:, :3], paint[:, 3] = best, 1.0
        attribute = mesh.color_attributes.new("Ground", 'BYTE_COLOR', 'POINT')
        attribute.data.foreach_set("color_srgb", paint.ravel())
        mesh.color_attributes.active_color = attribute
        mesh.materials.append(_material())
        mesh.shade_smooth()
        obj = bpy.data.objects.new("Minecraft Ground", mesh)
        obj.location = origin
        obj[GROUND] = json.dumps({"from": message["from"], "size": [nx, ny, nz]})
        scene.collection.objects.link(obj)
        for other in scene.objects:
            other.select_set(False, view_layer=layer)
        obj.select_set(True)
        layer.objects.active = obj
        layer.update()
        inside = _inside(obj, layer.depsgraph, toscene, corner, (nx, ny, nz))
        mesh[MASK] = np.packbits(inside.ravel(), bitorder='little').tobytes()
        _hide_world(scene, True)
        bpy.ops.ed.undo_push(message="Minecraft Ground")


def _hide_world(scene, hide):
    """The blocks of the world would be in the way."""
    from . import terrain
    collection = bpy.data.collections.get(terrain.COLLECTION)
    if collection is not None and scene.blendermine_ground_alone:
        collection.hide_viewport = hide


# ---------------------------------------------------------------- a mesh to blocks


def _inside(obj, depsgraph, toscene, corner, size):
    """Whether the middle of each block of a box of the world is inside the evaluated mesh: [x, y, z]."""
    nx, ny, nz = size
    out = np.zeros(size, dtype=bool)
    evaluated = obj.evaluated_get(depsgraph)
    mesh = evaluated.to_mesh()
    if mesh is None or not len(mesh.polygons):
        return out
    try:
        matrix = evaluated.matrix_world
        back = np.linalg.inv(np.vstack((toscene, (0, 0, 0, 1))))
        co = np.empty(len(mesh.vertices) * 3, dtype=np.float32)
        mesh.vertices.foreach_get("co", co)
        placed = co.reshape(-1, 3) @ np.array(matrix.to_3x3()).T + np.array(matrix.translation)
        world = placed @ back[:3, :3].T + back[:3, 3] - corner   # blocks, from the corner of the box
        mesh.calc_loop_triangles()
        triangles = np.empty(len(mesh.loop_triangles) * 3, dtype=np.int32)
        mesh.loop_triangles.foreach_get("vertices", triangles)
        low, high = world.min(axis=0), world.max(axis=0)
        x0, x1 = max(0, int(low[0])), min(nx, int(high[0]) + 1)
        z0, z1 = max(0, int(low[2])), min(nz, int(high[2]) + 1)
        tree = BVHTree.FromPolygons(world.tolist(), triangles.reshape(-1, 3).tolist(), all_triangles=True)
        down, top, middles = Vector((0.0, -1.0, 0.0)), high[1] + 1.0, np.arange(ny) + 0.5
        for x in range(x0, x1):
            for z in range(z0, z1):
                px, pz = x + 0.5 + 0.00137, z + 0.5 - 0.00113   # never along an edge
                y, hits = top, []
                for _ in range(400):
                    hit = tree.ray_cast(Vector((px, y, pz)), down)
                    if hit[0] is None:
                        break
                    if not hits or hits[-1] - hit[0].y > 1e-4:
                        hits.append(hit[0].y)
                    y = hit[0].y - 2e-4
                for i in range(0, len(hits) - 1, 2):   # in by one, out by the next
                    out[x, :, z] |= (middles < hits[i]) & (middles > hits[i + 1])
        return out
    finally:
        evaluated.to_mesh_clear()


def _tools(scene):
    return [obj for obj in scene.objects if obj.type in {'MESH', 'CURVE', 'SURFACE', 'META', 'FONT'} and obj.blendermine_digs != 'NONE' and obj.visible_get()]


def _box(obj, back):
    corners = np.array([obj.matrix_world @ Vector(c) for c in obj.bound_box]) @ back[:3, :3].T + back[:3, 3]
    low, high = np.floor(corners.min(axis=0)).astype(int), np.ceil(corners.max(axis=0)).astype(int)
    return low, high - low


@link.on("mc_ground_place")
def _placed(message, _blob):
    """Minecraft said where the scene is: the blocks to dig and to fill are worked out, and sent."""
    toscene = np.array(message["matrix"], dtype=np.float64).reshape(3, 4)
    back = np.linalg.inv(np.vstack((toscene, (0, 0, 0, 1))))
    window = bpy.data.window_managers[0].windows[0]
    scene, layer = window.scene, window.view_layer
    dug, filled = [], []
    with bpy.context.temp_override(window=window):
        if layer.objects.active is not None and layer.objects.active.mode != 'OBJECT':
            bpy.ops.object.mode_set(mode='OBJECT')
        depsgraph = bpy.context.evaluated_depsgraph_get()
        done = []
        for obj in list(scene.objects):
            if obj.get(GROUND) and obj.type == 'MESH' and MASK in obj.data:
                known = json.loads(obj[GROUND])
                corner, size = np.array(known["from"], dtype=np.float64), known["size"]
                before = np.unpackbits(np.frombuffer(bytes(obj.data[MASK]), dtype=np.uint8), bitorder='little')[:size[0] * size[1] * size[2]].astype(bool).reshape(size)
                now = _inside(obj, depsgraph, toscene, corner, size)
                dug.append(np.argwhere(before & ~now) + corner.astype(int))
                filled.append(np.argwhere(now & ~before) + corner.astype(int))
                obj.data[MASK] = np.packbits(now.ravel(), bitorder='little').tobytes()
                done.append(obj)
        for obj in _tools(scene):
            evaluated = obj.evaluated_get(depsgraph)
            low, size = _box(evaluated, back)
            if np.prod(size.astype(np.int64)) > MOST:
                link.send({"type": "notice", "level": "warning", "key": "ground_large", "name": obj.name})
                continue
            cells = np.argwhere(_inside(obj, depsgraph, toscene, low.astype(np.float64), tuple(int(v) for v in size))) + low
            (dug if obj.blendermine_digs == 'DIG' else filled).append(cells)
        if not message.get("keep"):
            for obj in done:
                mesh = obj.data
                bpy.data.objects.remove(obj)
                bpy.data.meshes.remove(mesh)
            if done:
                _hide_world(scene, False)
    removed = np.concatenate(dug) if dug else np.empty((0, 3), dtype=int)
    added = np.concatenate(filled) if filled else np.empty((0, 3), dtype=int)
    link.send({"type": "ground_edit", "removed": len(removed), "added": len(added), "grass": scene.blendermine_ground_grass},
              removed.astype("<i4").tobytes() + added.astype("<i4").tobytes())


# ---------------------------------------------------------------- operators


class BLENDERMINE_OT_ground(bpy.types.Operator):
    bl_idname = "blendermine.ground"
    bl_label = "Sculpt the Ground"
    bl_description = "Bring the natural ground of the Minecraft world around the 3D cursor as one mesh to sculpt"

    def execute(self, context):
        scene = context.scene
        size = [int(v) for v in scene.blendermine_ground_size]
        if size[0] * size[1] * size[2] > MOST:
            self.report({'WARNING'}, tr("Trop grand", "Too large"))
            return {'CANCELLED'}
        cursor = scene.cursor.location
        link.send({"type": "ground_get", "at": [cursor.x, cursor.y, cursor.z], "size": size})
        return {'FINISHED'}


class BLENDERMINE_OT_ground_apply(bpy.types.Operator):
    bl_idname = "blendermine.ground_apply"
    bl_label = "Apply to the World"
    bl_description = "Dig and fill the blocks of the Minecraft world as the sculpted ground and the digging objects say. /blenmine blocks undo takes it back"

    @classmethod
    def poll(cls, context):
        return any(obj.get(GROUND) for obj in context.scene.objects) or bool(_tools(context.scene))

    def execute(self, _context):
        link.send({"type": "ground_place"})
        return {'FINISHED'}


class BLENDERMINE_OT_ground_cancel(bpy.types.Operator):
    bl_idname = "blendermine.ground_cancel"
    bl_label = "Give Up"
    bl_description = "Forget the sculpted ground: the world stays as it is"
    bl_options = {'REGISTER', 'UNDO'}

    @classmethod
    def poll(cls, context):
        return any(obj.get(GROUND) for obj in context.scene.objects)

    def execute(self, context):
        if context.object is not None and context.object.mode != 'OBJECT':
            bpy.ops.object.mode_set(mode='OBJECT')
        for obj in [o for o in context.scene.objects if o.get(GROUND)]:
            mesh = obj.data
            bpy.data.objects.remove(obj)
            bpy.data.meshes.remove(mesh)
        _hide_world(context.scene, False)
        return {'FINISHED'}


class BLENDERMINE_PT_ground(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_ground"
    bl_label = "Minecraft: Ground"
    bl_space_type = 'VIEW_3D'
    bl_region_type = 'UI'
    bl_category = "Minecraft"

    def draw(self, context):
        layout, scene = self.layout, context.scene
        column = layout.column()
        column.label(text=tr("Autour du curseur 3D, en blocs :", "Around the 3D cursor, in blocks:"))
        column.prop(scene, "blendermine_ground_size", text="")
        column.prop(scene, "blendermine_ground_alone", text=tr("Cacher les blocs pendant ce temps", "Hide the Blocks Meanwhile"))
        column.operator("blendermine.ground", icon='SCULPTMODE_HLT', text=tr("Sculpter le terrain", "Sculpt the Ground"))
        layout.separator()
        obj = context.object
        if obj is not None and not sync.of_world(obj) and obj.type in {'MESH', 'CURVE', 'SURFACE', 'META', 'FONT'}:
            layout.label(text=obj.name, icon='OBJECT_DATA')
            layout.prop(obj, "blendermine_digs", text=tr("Terrain", "Ground"))
        layout.separator()
        layout.prop(scene, "blendermine_ground_grass", text=tr("Herbe sur ce qui est à l'air libre", "Grass Under the Sky"))
        layout.operator("blendermine.ground_apply", icon='CHECKMARK', text=tr("Appliquer au monde", "Apply to the World"))
        layout.operator("blendermine.ground_cancel", icon='X', text=tr("Abandonner", "Give Up"))


CLASSES = (BLENDERMINE_OT_ground, BLENDERMINE_OT_ground_apply, BLENDERMINE_OT_ground_cancel, BLENDERMINE_PT_ground)


def _digs_changed(_self, _context):
    sync.state.all_meshes = sync.state.dirty = True
    sync.state.revision += 1


def is_tool(obj):
    """It digs: the game does not draw it."""
    return obj.original.blendermine_digs != 'NONE'


def register():
    BLENDERMINE_PT_ground.bl_label = tr("Minecraft : terrain", "Minecraft: Ground")
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Object.blendermine_digs = bpy.props.EnumProperty(name="Ground", default='NONE', update=_digs_changed, items=(
        ('NONE', "Nothing", "An ordinary object"), ('DIG', "Digs", "What is inside it is dug out of the ground: a tunnel, a cave"),
        ('FILL', "Fills", "What is inside it becomes ground: a hill, a bridge of rock")))
    bpy.types.Scene.blendermine_ground_size = bpy.props.IntVectorProperty(name="Size", size=3, default=(48, 48, 48), min=8, max=160, description="Along X, along Y, and up")
    bpy.types.Scene.blendermine_ground_alone = bpy.props.BoolProperty(name="Hide the Blocks", default=True)
    bpy.types.Scene.blendermine_ground_grass = bpy.props.BoolProperty(name="Grass Under the Sky", default=True, description="What is dug or filled under the sky gets the grass or the sand that was there")


def unregister():
    for name in ("blendermine_ground_size", "blendermine_ground_alone", "blendermine_ground_grass"):
        delattr(bpy.types.Scene, name)
    del bpy.types.Object.blendermine_digs
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
