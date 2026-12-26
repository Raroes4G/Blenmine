# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Minecraft to Blender: blocks as real meshes, to edit (`import_blocks`). The world around is in `terrain.py`.

Blob: the texture (RGBA8, bottom row first), then the quads, 4 corners each of position 3f, uv 2f, colour 4B; the kind of
block of each quad (u16), and the block it comes from (3 x i32, from the corner of the box).

Each face keeps, in the attribute "blendermine_cell", the middle of the block it came from, in the axes of the scene; the
object keeps all of them ("blendermine_cells"). A block none of whose faces is left near its place is dug out of the
world by /blenmine blocks (extra "dig")."""
import math
import bpy
import numpy as np

from . import link

CORNER = np.dtype([("co", "<f4", 3), ("uv", "<f4", 2), ("col", "u1", 4)])
CELL, CELLS = "blendermine_cell", "blendermine_cells"


def _window():
    return bpy.data.window_managers[0].windows[0]


def _texture(message, blob):
    name, width, height = message["texture"], message["width"], message["height"]
    pixels = np.frombuffer(blob, dtype=np.uint8, count=width * height * 4).astype(np.float32) / 255.0
    image = bpy.data.images.new(name, width, height, alpha=True)
    image.pixels.foreach_set(pixels)
    image.update()
    image.pack()
    return image


def _material(image):
    material = bpy.data.materials.new(image.name)
    if material.node_tree is None:
        material.use_nodes = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    shader = next((n for n in nodes if n.type == 'BSDF_PRINCIPLED'), None)
    if shader is None:
        shader = nodes.new("ShaderNodeBsdfPrincipled")
        output = next((n for n in nodes if n.type == 'OUTPUT_MATERIAL'), None) or nodes.new("ShaderNodeOutputMaterial")
        links.new(shader.outputs[0], output.inputs["Surface"])
    shader.inputs["Roughness"].default_value = 1.0
    node = nodes.new("ShaderNodeTexImage")
    node.image = image
    node.interpolation = 'Closest'
    node.location = (shader.location.x - 320, shader.location.y)
    # grass, leaves and water are grey textures that the game tints
    tint = nodes.new("ShaderNodeVertexColor")
    tint.layer_name = "Tint"
    tint.location = (node.location.x, node.location.y + 160)
    mix = nodes.new("ShaderNodeMix")
    mix.data_type, mix.blend_type = 'RGBA', 'MULTIPLY'
    mix.location = (shader.location.x - 160, shader.location.y + 40)
    node.location.x -= 160
    tint.location.x -= 160
    colors = [s for s in mix.inputs if s.type == 'RGBA']
    mix.inputs[0].default_value = 1.0
    links.new(node.outputs["Color"], colors[0])
    links.new(tint.outputs["Color"], colors[1])
    links.new(next(s for s in mix.outputs if s.type == 'RGBA'), shader.inputs["Base Color"])
    links.new(node.outputs["Alpha"], shader.inputs["Alpha"])
    return material


def _mesh(name, message, blob):
    count = message["quads"]
    corners = np.frombuffer(blob, dtype=CORNER, count=count * 4, offset=message["width"] * message["height"] * 4)
    # blocks share their corners: one vertex each, so that the mesh is pleasant to edit
    keys = np.rint(corners["co"] * 4096).astype(np.int64)
    _, first, inverse = np.unique(keys, axis=0, return_index=True, return_inverse=True)
    vertices, inverse = corners["co"][first], inverse.reshape(-1).astype(np.int32)
    mesh = bpy.data.meshes.new(name)
    mesh.vertices.add(len(vertices))
    mesh.vertices.foreach_set("co", vertices.reshape(-1))
    mesh.loops.add(count * 4)
    mesh.loops.foreach_set("vertex_index", inverse)
    mesh.polygons.add(count)
    mesh.polygons.foreach_set("loop_start", np.arange(0, count * 4, 4, dtype=np.int32))
    mesh.uv_layers.new(name="UVMap").uv.foreach_set("vector", corners["uv"].reshape(-1))
    color = mesh.color_attributes.new("Tint", 'BYTE_COLOR', 'CORNER')
    color.data.foreach_set("color_srgb", (corners["col"].astype(np.float32) / 255.0).reshape(-1))
    base = _material(_texture(message, blob))
    names = message.get("blocks")
    if names:
        # a material for each kind of block, named after it: sculpted, moved or cut, the mesh becomes the same blocks
        # again (/blenmine blocks)
        offset = message["width"] * message["height"] * 4 + count * 4 * CORNER.itemsize
        kinds = np.frombuffer(blob, dtype="<u2", count=count, offset=offset).astype(np.int32)
        for index, name in enumerate(names):
            material = base if index == 0 else base.copy()
            material.name = name
            material["blendermine_block"] = name
            mesh.materials.append(material)
        mesh.polygons.foreach_set("material_index", kinds)
        if message.get("cells"):
            cells = np.frombuffer(blob, dtype="<i4", count=count * 3, offset=offset + count * 2).reshape(-1, 3).astype(np.float32)
            location = np.array(message.get("location", (0.0, 0.0, 0.0)), dtype=np.float32)
            middles = np.stack((cells[:, 0] + 0.5, -(cells[:, 2] + 0.5), cells[:, 1] + 0.5), axis=1) + location
            attribute = mesh.attributes.new(CELL, 'FLOAT_VECTOR', 'FACE')
            attribute.data.foreach_set("vector", middles.ravel())
            mesh[CELLS] = np.unique(middles, axis=0).ravel().tolist()
    else:
        mesh.materials.append(base)
    mesh.update(calc_edges=True)
    mesh.validate(clean_customdata=False)
    mesh.shade_flat()
    return mesh


def _texts(scene, owner, texts):
    """The texts of signs, as texts of Blender over them; the game shows those of the signs themselves."""
    from mathutils import Matrix, Vector
    from . import sync
    for at in texts:
        origin, right, down = Vector(at[0:3]), Vector(at[3:6]), Vector(at[6:9])
        pixel = max(down.length, 1e-6)
        curve = bpy.data.curves.new("Sign", 'FONT')
        curve.body = at[9]
        curve.size = pixel * 10.0
        curve.align_x = 'LEFT'
        color = at[10]
        material = bpy.data.materials.new("Sign %06X" % color)
        material.diffuse_color = ((color >> 16 & 255) / 255.0, (color >> 8 & 255) / 255.0, (color & 255) / 255.0, 1.0)
        if material.node_tree is None:
            material.use_nodes = True
        shader = next((n for n in material.node_tree.nodes if n.type == 'BSDF_PRINCIPLED'), None)
        if shader is not None:
            shader.inputs["Base Color"].default_value = material.diffuse_color
        curve.materials.append(material)
        text = bpy.data.objects.new("Sign: " + at[9][:20], curve)
        x, y = right.normalized(), -down.normalized()
        z = x.cross(y)
        basis = Matrix((x, y, z)).transposed().to_4x4()
        basis.translation = origin + down * 7.0  # from the corner of the box, where the owner is
        text[sync.SIGN_TEXT] = True
        scene.collection.objects.link(text)
        text.parent = owner
        text.matrix_basis = basis


@link.on("import_blocks")
def _import_blocks(message, blob):
    """Blocks of the world become an object of the scene, selected, ready for Edit Mode."""
    window = _window()
    scene, layer = window.scene, window.view_layer
    with bpy.context.temp_override(window=window):
        if layer.objects.active is not None and layer.objects.active.mode != 'OBJECT':
            bpy.ops.object.mode_set(mode='OBJECT')
        if message.get("alone"):
            # the scene was made for these blocks: without the cube every new file starts with
            cube = bpy.data.objects.get("Cube")
            if cube is not None and cube.type == 'MESH' and len(cube.data.vertices) == 8:
                mesh = cube.data
                bpy.data.objects.remove(cube)
                bpy.data.meshes.remove(mesh)
                layer.update()
        obj = bpy.data.objects.new(message["name"], _mesh(message["name"], message, blob))
        obj.location = message.get("location", (0.0, 0.0, 0.0))
        scene.collection.objects.link(obj)
        _texts(scene, obj, message.get("texts") or [])
        for other in scene.objects:
            other.select_set(False, view_layer=layer)
        obj.select_set(True)
        layer.objects.active = obj
        bpy.ops.ed.undo_push(message="Import from Minecraft")
