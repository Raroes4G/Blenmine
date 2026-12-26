# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The files made when the mod was called BlenderMine keep working under its new name. In the background:

    blendermine-blender.exe -b --factory-startup --python blender/tests/renamed.py"""
import os
import sys

import bpy

bpy.context.preferences.use_preferences_save = False
sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "addon"))
import blendermine_bridge  # noqa: E402

blendermine_bridge.register()
from blendermine_bridge import ambiance, logic, nature  # noqa: E402

failed = []


def check(what, right):
    print("RENAMED", "ok    " if right else "FAILED", what)
    if not right:
        failed.append(what)


for old in ("BlenderMine: Sun of Minecraft", "BlenderMine: soleil de Minecraft"):
    sun = bpy.data.objects.new("Sun", bpy.data.lights.new("Sun", 'SUN'))
    bpy.context.scene.collection.objects.link(sun)
    sun.constraints.new('COPY_ROTATION').name = old
    sun.data.blendermine_sun = 'FOLLOW'
    ambiance.follow_sun()
    check("one constraint, renamed: " + old, [c.name for c in sun.constraints] == [ambiance.FOLLOW])

plants = bpy.data.collections.new("Flowers")
mine = bpy.data.node_groups.new("BlenderMine sow: Flowers", 'GeometryNodeTree')
check("the nodes of an older sowing are used again", nature._tree(plants) == mine)

bpy.ops.mesh.primitive_cube_add()
block = bpy.context.object
block["version"] = 1
for old, kind in (("BlenderMine collision", 'COLLISION'), ("BlenderMine obstacle", 'FLUID')):
    block.modifiers.new(old, kind)
from blendermine_bridge import terrain  # noqa: E402
blocks = bpy.data.collections.get(terrain.COLLECTION) or bpy.data.collections.new(terrain.COLLECTION)
blocks.objects.link(block)
nature.touch(bpy.context.scene)
check("no older collision is left on the blocks", not any(m.name.startswith("BlenderMine") for m in block.modifiers))

check("the logic trees keep their type", logic.TREE == "BlenderMineLogicTree" and bpy.data.node_groups.new("Door", logic.TREE).bl_idname == logic.TREE)

shown = []
for name in dir(bpy.types):
    cls = getattr(bpy.types, name)
    shown += [name + ": " + text for text in (getattr(cls, "bl_label", ""), getattr(cls, "bl_description", ""), getattr(cls, "bl_category", ""))
              if isinstance(text, str) and "BlenderMine" in text]
check("the old name is shown nowhere " + str(shown[:3]), not shown)
print("RENAMED", "FAILED" if failed else "PASSED", flush=True)
