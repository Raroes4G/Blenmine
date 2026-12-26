# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Writes the asset library "Minecraft" (library.py starts it in a Blender of its own, in the background):

    blendermine-blender.exe -b --factory-startup --python blendermine_library.py -- <what the game sent> <file.blend>

Blocks and items are objects, creatures are collections (their skeleton and their body); each is an asset of its
catalog, with a picture made of its own texture."""
import json
import os
import sys
import uuid

import bpy
import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

CATALOGS = {"block": ("Minecraft/Blocks", "e2b7f0a4-6b1e-4c43-9d0a-1d6d0b7e0001"),
            "item": ("Minecraft/Items", "e2b7f0a4-6b1e-4c43-9d0a-1d6d0b7e0002"),
            "creature": ("Minecraft/Creatures", "e2b7f0a4-6b1e-4c43-9d0a-1d6d0b7e0003")}
CORNER = np.dtype([("co", "<f4", 3), ("uv", "<f4", 2), ("col", "u1", 4)])


def _read(work, name):
    with open(os.path.join(work, name + ".json"), encoding="utf-8") as data:
        message = json.load(data)
    with open(os.path.join(work, name + ".bin"), "rb") as data:
        return message, data.read()


def _material(image):
    material = bpy.data.materials.new("Minecraft")
    material.use_nodes = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    shader = next(n for n in nodes if n.type == 'BSDF_PRINCIPLED')
    shader.inputs["Roughness"].default_value = 1.0
    texture = nodes.new("ShaderNodeTexImage")
    texture.image = image
    texture.interpolation = 'Closest'
    tint = nodes.new("ShaderNodeVertexColor")
    tint.layer_name = "Tint"
    mix = nodes.new("ShaderNodeMix")
    mix.data_type, mix.blend_type = 'RGBA', 'MULTIPLY'
    mix.inputs[0].default_value = 1.0
    colors = [s for s in mix.inputs if s.type == 'RGBA']
    links.new(texture.outputs["Color"], colors[0])
    links.new(tint.outputs["Color"], colors[1])
    links.new(next(s for s in mix.outputs if s.type == 'RGBA'), shader.inputs["Base Color"])
    links.new(texture.outputs["Alpha"], shader.inputs["Alpha"])
    material.surface_render_method = 'DITHERED'
    return material


def _icon(pixels, width, cell, columns, index, path):
    """The cell of a texture in the big image, as a small picture."""
    x0, y0 = index % columns * cell, index // columns * cell
    part = pixels[y0:y0 + cell, x0:x0 + cell].copy()
    image = bpy.data.images.new("icon", cell, cell, alpha=True)
    image.pixels.foreach_set((part.astype(np.float32) / 255.0).ravel())
    image.filepath_raw = path
    image.file_format = 'PNG'
    image.save()
    bpy.data.images.remove(image)


def _preview(datablock, path):
    try:
        with bpy.context.temp_override(id=datablock):
            bpy.ops.ed.lib_id_load_custom_preview(filepath=path)
    except Exception as error:
        print("no picture for", datablock.name, error)


def main():
    work, out = sys.argv[sys.argv.index("--") + 1:][:2]
    icons = os.path.join(work, "icons")
    os.makedirs(icons, exist_ok=True)
    scene = bpy.context.scene
    for obj in list(bpy.data.objects):
        bpy.data.objects.remove(obj)
    made = 0
    if os.path.exists(os.path.join(work, "assets.json")):
        message, blob = _read(work, "assets")
        width, height, cell, columns = message["width"], message["height"], message["cell"], message["columns"]
        pixels = np.frombuffer(blob, dtype=np.uint8, count=width * height * 4).reshape(height, width, 4)
        image = bpy.data.images.new("Minecraft Textures", width, height, alpha=True)
        image.pixels.foreach_set((pixels.astype(np.float32) / 255.0).ravel())
        image.pack()
        material = _material(image)
        offset = width * height * 4
        for kind, name, count, first_cell in message["assets"]:
            corners = np.frombuffer(blob, dtype=CORNER, count=count, offset=offset)
            offset += count * CORNER.itemsize
            quads = count // 4
            short = name.split(":")[-1]
            mesh = bpy.data.meshes.new(short)
            mesh.vertices.add(quads * 4)
            mesh.vertices.foreach_set("co", corners["co"][:quads * 4].ravel())
            mesh.loops.add(quads * 4)
            mesh.loops.foreach_set("vertex_index", np.arange(quads * 4, dtype=np.int32))
            mesh.polygons.add(quads)
            mesh.polygons.foreach_set("loop_start", np.arange(0, quads * 4, 4, dtype=np.int32))
            mesh.uv_layers.new(name="UVMap").uv.foreach_set("vector", corners["uv"][:quads * 4].ravel())
            tint = mesh.color_attributes.new("Tint", 'BYTE_COLOR', 'CORNER')
            tint.data.foreach_set("color_srgb", (corners["col"][:quads * 4].astype(np.float32) / 255.0).ravel())
            mesh.materials.append(material)
            mesh.update(calc_edges=True)
            mesh.validate(clean_customdata=False)
            obj = bpy.data.objects.new(short, mesh)
            obj["blendermine_block" if kind == "block" else "blendermine_item"] = name
            obj.asset_mark()
            obj.asset_data.catalog_id = CATALOGS[kind][1]
            obj.asset_data.description = name
            obj.asset_data.tags.new(kind)
            path = os.path.join(icons, "%d.png" % made)
            _icon(pixels, width, cell, columns, first_cell, path)
            _preview(obj, path)
            obj.use_fake_user = True
            made += 1
    # the skeletons as rigs.py makes them, without the rest of the add-on, which needs Minecraft
    import importlib
    import types
    package = types.ModuleType("blendermine_bridge")
    package.__path__ = [os.path.join(os.path.dirname(os.path.abspath(__file__)), "blendermine_bridge")]
    sys.modules["blendermine_bridge"] = package
    rigs = importlib.import_module("blendermine_bridge.rigs")
    for file in sorted(os.listdir(work)):
        if not (file.startswith("creature_") and file.endswith(".json")):
            continue
        message, blob = _read(work, file[:-5])
        try:
            rig = rigs.build(message, blob, scene)
        except Exception as error:
            print("creature", file, error)
            continue
        collection = bpy.data.collections.new(message.get("name", "creature"))
        for obj in [rig] + list(rig.children):
            for other in list(obj.users_collection):
                other.objects.unlink(obj)
            collection.objects.link(obj)
        collection.asset_mark()
        collection.asset_data.catalog_id = CATALOGS["creature"][1]
        collection.asset_data.description = message.get("entity", "")
        collection.asset_data.tags.new("creature")
        collection.use_fake_user = True
        width, height = message["width"], message["height"]
        if width > 1:
            skin = np.frombuffer(blob, dtype=np.uint8, count=width * height * 4).reshape(height, width, 4)
            path = os.path.join(icons, "c%d.png" % made)
            _icon(skin, width, min(width, height), 1, 0, path)
            _preview(collection, path)
        made += 1
    with open(os.path.join(os.path.dirname(out), "blender_assets.cats.txt"), "w", encoding="utf-8") as cats:
        cats.write("VERSION 1\n")
        for path, identifier in CATALOGS.values():
            cats.write("%s:%s:%s\n" % (identifier, path, path.replace("/", "-")))
    bpy.ops.wm.save_as_mainfile(filepath=out, compress=True)
    print("LIBRARY WRITTEN", made)


main()
