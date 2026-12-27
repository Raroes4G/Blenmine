# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""What the add-on reads in the nodes of a material is what Blender itself makes of them: nodes and links that are switched off (M),
groups, shaders other than the Principled BSDF, light turned into a colour. In the background:

    blendermine-blender.exe -b --factory-startup --python blender/tests/materials.py"""
import os
import sys

import bpy
import numpy as np

bpy.context.preferences.use_preferences_save = False
sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "addon"))
import blendermine_bridge  # noqa: E402

blendermine_bridge.register()
from blendermine_bridge import extract, looks, textures  # noqa: E402

failed = []
RED, GREEN, GREY = (0.8, 0.05, 0.02, 1.0), (0.03, 0.6, 0.1, 1.0), (0.8, 0.8, 0.8, 1.0)


def check(what, right, seen=""):
    print("MATERIALS", "ok    " if right else "FAILED", what, "" if right else seen)
    if not right:
        failed.append(what)


def near(a, b, much=0.02):
    return bool(np.all(np.abs(np.asarray(a, dtype=float) - np.asarray(b, dtype=float)) <= much))


def screen(color):
    return [float(c) for c in extract.linear_to_srgb(color[:3])]


class Made:
    """A material with nothing but its output; n() adds a node, l() a link."""

    def __init__(self, name, tree=None):
        self.material = None
        if tree is None:
            self.material = bpy.data.materials.new(name)
            self.material.use_nodes = True
            tree = self.material.node_tree
            tree.nodes.clear()
            self.end = tree.nodes.new('ShaderNodeOutputMaterial')
        self.tree = tree

    def n(self, kind, mute=False, **values):
        node = self.tree.nodes.new(kind)
        node.mute = mute
        for key, value in values.items():
            node.inputs[key.replace("_", " ")].default_value = value
        return node

    def l(self, out, into):
        return self.tree.links.new(out, into)

    def show(self, node):
        self.l(node.outputs[0], self.end.inputs["Surface"])
        return self

    def look(self):
        return looks.message(self.material)


def group(name, *sockets):
    tree = bpy.data.node_groups.new(name, 'ShaderNodeTree')
    for label, way, kind in sockets:
        tree.interface.new_socket(name=label, in_out=way, socket_type=kind)
    made = Made(name, tree)
    made.inside, made.out = tree.nodes.new('NodeGroupInput'), tree.nodes.new('NodeGroupOutput')
    return made


def skin(name, size=8):
    image = bpy.data.images.new(name, size, size, alpha=True)
    data = np.ones((size, size, 4), dtype=np.float32)
    data[:, : size // 2, :3], data[:, size // 2:, :3] = (0.9, 0.1, 0.1), (0.1, 0.2, 0.9)
    data[0, 0, 3] = 0.0
    image.pixels.foreach_set(data.ravel())
    image.pack()
    return image


# ---- the rigs whose Glossy is switched off (2026-12-27: they were all grey metal)
m = Made("Rig")
steve = skin("steve")
picture = m.n('ShaderNodeTexImage')
picture.image, picture.interpolation = steve, 'Closest'
over = m.n('ShaderNodeMix', mute=True)
over.data_type, over.blend_type = 'RGBA', 'OVERLAY'
inputs = {s.identifier: s for s in over.inputs}
m.l(picture.outputs["Color"], inputs["A_Color"])
relief, bump = m.n('ShaderNodeNormalMap', mute=True), m.n('ShaderNodeTexImage', mute=True)
m.l(bump.outputs["Color"], relief.inputs["Strength"])
matt, shiny, clear = m.n('ShaderNodeBsdfDiffuse'), m.n('ShaderNodeBsdfAnisotropic', mute=True, Roughness=0.316), m.n('ShaderNodeBsdfTransparent')
m.l(next(s for s in over.outputs if s.identifier == "Result_Color"), matt.inputs["Color"])
m.l(relief.outputs[0], matt.inputs["Normal"])
hole, mix = m.n('ShaderNodeMixShader'), m.n('ShaderNodeMixShader', mute=True)
m.l(picture.outputs["Alpha"], hole.inputs[0])
m.l(clear.outputs[0], hole.inputs[1])
m.l(matt.outputs[0], hole.inputs[2])
m.l(hole.outputs[0], mix.inputs[1])
m.l(shiny.outputs[0], mix.inputs[2])
info, look = m.show(mix).look()
check("rig: no metal, matt", info["metallic"] == 0.0 and info["roughness"] == 1.0, info)
check("rig: its skin, as it is", look.image == steve and not look.needs_paint and info["nearest"], (look.image, look.reasons))
check("rig: its holes", look.alpha_mapped)
check("rig: simple materials too", extract.material_info(m.material)[1] == steve)

# ---- links and nodes that are switched off
m = Made("Off")
shader = m.n('ShaderNodeBsdfPrincipled', Base_Color=RED, Roughness=0.3, Metallic=0.2)
number = m.n('ShaderNodeValue')
number.outputs[0].default_value = 0.9
m.l(number.outputs[0], shader.inputs["Metallic"]).is_muted = True
rgb = m.n('ShaderNodeRGB', mute=True)
rgb.outputs[0].default_value = GREEN
m.l(rgb.outputs[0], shader.inputs["Base Color"])
info, look = m.show(shader).look()
check("a link that is switched off counts for nothing", near(info["metallic"], 0.2), info["metallic"])
check("a node without input that is switched off counts for nothing", near(info["color"][:3], screen(RED)), info["color"])
steps = m.n('ShaderNodeMath', mute=True)
steps.operation = 'MULTIPLY'
steps.inputs[0].default_value, steps.inputs[1].default_value = 0.7, 0.1
m.l(steps.outputs[0], shader.inputs["Roughness"])
check("a node that is switched off and not plugged lets the value of the shader count", near(m.look()[0]["roughness"], 0.3), m.look()[0]["roughness"])
m.l(number.outputs[0], steps.inputs[0])
check("a node that is switched off lets its first input through", near(m.look()[0]["roughness"], 0.9), m.look()[0]["roughness"])

# ---- shaders in groups
inner = group("Inner", ("Tint", 'INPUT', 'NodeSocketColor'), ("Shader", 'OUTPUT', 'NodeSocketShader'))
shader = inner.n('ShaderNodeBsdfPrincipled', Roughness=0.15, Metallic=1.0)
inner.l(inner.inside.outputs["Tint"], shader.inputs["Base Color"])
inner.l(shader.outputs[0], inner.out.inputs["Shader"])
outer = group("Outer", ("Paint", 'INPUT', 'NodeSocketColor'), ("Shader", 'OUTPUT', 'NodeSocketShader'))
nested = outer.n('ShaderNodeGroup')
nested.node_tree = inner.tree
outer.l(outer.inside.outputs["Paint"], nested.inputs["Tint"])
outer.l(nested.outputs[0], outer.out.inputs["Shader"])


def grouped(name, tree=outer.tree):
    made = Made(name)
    node = made.n('ShaderNodeGroup')
    node.node_tree = tree
    return made.show(node), node


m, node = grouped("Grouped")
node.inputs["Paint"].default_value = GREEN
info, look = m.look()
check("group: its colour, metal and roughness", near(info["color"][:3], screen(GREEN)) and info["metallic"] == 1.0 and near(info["roughness"], 0.15) and not look.needs_paint, info)
picture = m.n('ShaderNodeTexImage')
picture.image = steve
m.l(picture.outputs[0], node.inputs["Paint"])
check("group: an image from outside", m.look()[1].image == steve, m.look()[1].reasons)
node.mute = True
check("group: switched off, there is no shader", looks.shader_of(m.material)[0] is None)

# ---- other shaders
for kind, color in (('ShaderNodeBsdfToon', "Color"), ('ShaderNodeBsdfTranslucent', "Color"), ('ShaderNodeSubsurfaceScattering', "Color"), ('ShaderNodeBsdfSheen', "Color"),
                    ('ShaderNodeEeveeSpecular', "Base_Color"), ('ShaderNodeBsdfHairPrincipled', "Color")):
    m = Made(kind)
    info, look = m.show(m.n(kind, **{color: GREEN})).look()
    check(kind + ": its colour, no metal", near(info["color"][:3], screen(GREEN)) and info["metallic"] == 0.0 and not look.needs_paint, info)

# ---- light turned into a colour
m = Made("Cartoon")
matt, to, ramp, shine = m.n('ShaderNodeBsdfDiffuse', Color=(1, 1, 1, 1)), m.n('ShaderNodeShaderToRGB'), m.n('ShaderNodeValToRGB'), m.n('ShaderNodeEmission')
ramp.color_ramp.interpolation = 'CONSTANT'
ramp.color_ramp.elements[0].color, ramp.color_ramp.elements[1].color = (0.2, 0.0, 0.0, 1.0), RED
ramp.color_ramp.elements[1].position = 0.5
m.l(matt.outputs[0], to.inputs[0])
m.l(to.outputs[0], ramp.inputs[0])
m.l(ramp.outputs[0], shine.inputs["Color"])
info, look = m.show(shine).look()
check("cartoon: its colour in the light, and it does not shine", near(info["color"][:3], screen(RED), 0.03) and max(info["shine"]) == 0.0 and not look.needs_paint, info)
plain = Made("Lamp")
info, _ = plain.show(plain.n('ShaderNodeEmission', Color=RED, Strength=2.0)).look()
check("a real glow stays one", near(info["shine"], [2 * c for c in RED[:3]]), info["shine"])

# ---- what only Blender can work out is painted, in groups too
noisy = group("Noisy", ("Paint", 'INPUT', 'NodeSocketColor'), ("Shader", 'OUTPUT', 'NodeSocketShader'))
shader, checks = noisy.n('ShaderNodeBsdfPrincipled', Metallic=0.0), noisy.n('ShaderNodeTexChecker', Color2=(0.0, 0.0, 1.0, 1.0), Scale=2.0)
noisy.l(noisy.inside.outputs["Paint"], checks.inputs["Color1"])
noisy.l(checks.outputs["Color"], shader.inputs["Base Color"])
noisy.l(shader.outputs[0], noisy.out.inputs["Shader"])
in_group, node = grouped("Noisy", noisy.tree)
node.inputs["Paint"].default_value = (1.0, 0.0, 0.0, 1.0)

toon = Made("Toon with a pattern")
checks, matt, to, shine = toon.n('ShaderNodeTexChecker', Color1=(1.0, 0.0, 0.0, 1.0), Color2=(0.0, 0.0, 1.0, 1.0), Scale=2.0), toon.n('ShaderNodeBsdfDiffuse'), \
    toon.n('ShaderNodeShaderToRGB'), toon.n('ShaderNodeEmission')
toon.l(checks.outputs[0], matt.inputs[0])
toon.l(matt.outputs[0], to.inputs[0])
toon.l(to.outputs[0], shine.inputs[0])
toon.show(shine)

before = {t: (len(t.nodes), len(t.links), len(t.interface.items_tree)) for t in (noisy.tree, toon.tree, in_group.tree)}
for made in (in_group, toon):
    check(made.material.name + ": to be painted", looks.read(made.material).needs_paint)
    bpy.ops.mesh.primitive_cube_add()
    cube = bpy.context.object
    cube.data.materials.append(made.material)
    done, bad = textures.paint(bpy.context, [cube], 64)
    data = np.empty(64 * 64 * 4, dtype=np.float32)
    cube.blendermine_texture.pixels.foreach_get(data)
    data = data.reshape(-1, 4)
    red, blue = np.mean(near_ := (np.abs(data[:, :3] - (1, 0, 0)).max(1) < 0.1)), np.mean(np.abs(data[:, :3] - (0, 0, 1)).max(1) < 0.1)
    check(made.material.name + ": painted with its two colours", done == 1 and not bad and red > 0.1 and blue > 0.1, (done, bad, red, blue, data.mean(0)))
check("nothing is left in the nodes after painting", before == {t: (len(t.nodes), len(t.links), len(t.interface.items_tree)) for t in before})

print("MATERIALS", "FAILED" if failed else "PASSED", flush=True)
