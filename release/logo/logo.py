# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Draws the logo of Blenmine: a B of cubes, blocks on the left, and on the right the lines and the points of a mesh. Nothing in it comes from the logo of Blender nor from Minecraft.

    blender -b --factory-startup --python release/logo/logo.py -- <file.png> [size] [samples]"""
import random
import sys

import bpy
from mathutils import Vector

target, *more = sys.argv[sys.argv.index("--") + 1:]
size = int(more[0]) if more else 800
samples = int(more[1]) if len(more) > 1 else 96

GREENS = ("#5FB23A", "#6CC244", "#53A032", "#7ACB50")
BROWNS = ("#8A5530", "#7A4827", "#9A6238", "#6C3F22")
WHITE = "#EAF3FF"
ORANGES = ("#F5821F", "#FF9433", "#E87414", "#FA8A28")
BLUES = ("#2F7FD6", "#2872C4")

bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
pick = random.Random(7)


def linear(code):
    values = [int(code[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    return (*[v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4 for v in values], 1.0)


def material(code, rough=0.55, coat=0.0):
    name = "%s %.2f" % (code, rough)
    made = bpy.data.materials.get(name)
    if made is None:
        made = bpy.data.materials.new(name)
        made.use_nodes = True
        shader = next(n for n in made.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
        shader.inputs["Base Color"].default_value = linear(code)
        shader.inputs["Roughness"].default_value = rough
        shader.inputs["Coat Weight"].default_value = coat
    return made


def add(name, data, mat):
    obj = bpy.data.objects.new(name, data)
    scene.collection.objects.link(obj)
    data.materials.append(mat)
    return obj


def block(center, edge, code):
    h = edge / 2 * 0.985
    corners = [(x, y, z) for x in (-h, h) for y in (-h, h) for z in (-h, h)]
    mesh = bpy.data.meshes.new("Block")
    mesh.from_pydata(corners, [], [(0, 1, 3, 2), (4, 6, 7, 5), (0, 4, 5, 1), (2, 3, 7, 6), (0, 2, 6, 4), (1, 5, 7, 3)])
    obj = add("Block", mesh, material(code, 0.7))
    obj.location = center
    bevel = obj.modifiers.new("Bevel", 'BEVEL')
    bevel.width, bevel.segments = edge * 0.05, 2
    return obj


def drawn(rows, depth):
    """A letter from its pixels: g green, d brown, o orange, b blue, w white."""
    kinds = {"g": GREENS, "d": BROWNS, "o": ORANGES, "b": BLUES, "w": (WHITE,)}
    wide, tall = max(len(row) for row in rows), len(rows)
    edge = 4.0 / tall
    for r, row in enumerate(rows):
        for c, mark in enumerate(row):
            for j in range(depth if mark in kinds else 0):
                block(((c + 0.5 - wide / 2) * edge, (j + 0.5 - depth / 2) * edge, (tall - r - 0.5 - tall / 2) * edge), edge, pick.choice(kinds[mark]))
    return Vector((0.3, -1, 0.24)), Vector((0, 0, 0)), 4.75


LINE = ("gggooooo...",  # the lines and the points of a mesh, in blue and white
        "gggbbbwoo..",
        "gggoooobbo.",
        "ggg....obo.",
        "gdg....owo.",
        "ddg....obo.",
        "dddoooobbo.",
        "dddbbbwoo..",
        "dddoooobbo.",
        "ddd....oobo",
        "ddd.....owo",
        "ddd....oobo",
        "dddoooobbbo",
        "dddbbbwooo.",
        "dddoooooo..")


direction, middle, width = drawn(LINE, 3)
direction.normalize()
camera = bpy.data.objects.new("Camera", bpy.data.cameras.new("Camera"))
camera.data.type, camera.data.ortho_scale = 'ORTHO', width
camera.location = middle + direction * 12
camera.rotation_euler = (-direction).to_track_quat('-Z', 'Y').to_euler()
scene.collection.objects.link(camera)
scene.camera = camera
view = camera.rotation_euler.to_matrix()
for place, power, span in (((-5, 6, 7), 900, 4), ((7, 3, 6), 420, 6), ((0, -5, 6), 160, 6)):  # in the axes of the picture
    lamp = bpy.data.objects.new("Lamp", bpy.data.lights.new("Lamp", 'AREA'))
    lamp.data.energy, lamp.data.size = power, span
    lamp.location = middle + view @ Vector(place)
    lamp.rotation_euler = (middle - lamp.location).to_track_quat('-Z', 'Y').to_euler()
    scene.collection.objects.link(lamp)
world = bpy.data.worlds.new("World")
world.use_nodes = True
next(n for n in world.node_tree.nodes if n.type == 'BACKGROUND').inputs[0].default_value = (0.55, 0.62, 0.75, 1)
next(n for n in world.node_tree.nodes if n.type == 'BACKGROUND').inputs[1].default_value = 0.45
scene.world = world
scene.render.engine = 'CYCLES'
scene.cycles.device, scene.cycles.samples, scene.cycles.use_denoising = 'CPU', samples, True
scene.render.film_transparent = True
scene.render.resolution_x = scene.render.resolution_y = size
scene.view_settings.view_transform = 'Standard'
scene.render.image_settings.file_format, scene.render.image_settings.color_mode = 'PNG', 'RGBA'
scene.render.filepath = target
bpy.ops.render.render(write_still=True)
print("LOGO", target, flush=True)
