"""Run by the classic Blender: a project with a bit of everything Blenmine must show or keep."""
import math
import sys

import bpy

path = sys.argv[sys.argv.index("--") + 1]
bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
scene.frame_start, scene.frame_end = 1, 40
scene.render.fps = 20

# an arm: a column with loops, two bones, automatic weights, keyframes on the pose
bpy.ops.mesh.primitive_cylinder_add(vertices=12, radius=0.4, depth=4, location=(0, 0, 2))
arm = bpy.context.object
arm.name = "Arm"
bpy.ops.object.mode_set(mode='EDIT')
bpy.ops.mesh.select_all(action='SELECT')
bpy.ops.mesh.subdivide(number_cuts=6)
bpy.ops.object.mode_set(mode='OBJECT')
bpy.ops.object.armature_add(location=(0, 0, 0))
rig = bpy.context.object
rig.name = "Rig"
bpy.ops.object.mode_set(mode='EDIT')
bones = rig.data.edit_bones
bones[0].name, bones[0].head, bones[0].tail = "Lower", (0, 0, 0), (0, 0, 2)
upper = bones.new("Upper")
upper.head, upper.tail, upper.parent = (0, 0, 2), (0, 0, 4), bones[0]
bpy.ops.object.mode_set(mode='OBJECT')
arm.select_set(True)
bpy.context.view_layer.objects.active = rig
bpy.ops.object.parent_set(type='ARMATURE_AUTO')
bone = rig.pose.bones["Upper"]
bone.rotation_mode = 'XYZ'
for frame, angle in ((1, 0), (20, 80), (40, 0)):
    bone.rotation_euler.x = math.radians(angle)
    bone.keyframe_insert("rotation_euler", frame=frame)

# a textured, spinning cube with a bevel modifier
image = bpy.data.images.new("Checker", 8, 8)
image.pixels = [c for y in range(8) for x in range(8) for c in ((1, 0.2, 0.1, 1) if (x + y) % 2 else (0.1, 0.3, 1, 1))]
image.pack()
material = bpy.data.materials.new("Painted")
material.use_nodes = True
nodes = material.node_tree.nodes
texture = nodes.new("ShaderNodeTexImage")
texture.image = image
texture.interpolation = 'Closest'
shader = next(n for n in nodes if n.type == 'BSDF_PRINCIPLED')
material.node_tree.links.new(texture.outputs["Color"], shader.inputs["Base Color"])
bpy.ops.mesh.primitive_cube_add(size=2, location=(4, 0, 1))
cube = bpy.context.object
cube.name = "Painted Cube"
cube.data.materials.append(material)
bevel = cube.modifiers.new("Bevel", 'BEVEL')
bevel.width = 0.2
cube.rotation_euler.z = 0
cube.keyframe_insert("rotation_euler", frame=1)
cube.rotation_euler.z = math.pi
cube.keyframe_insert("rotation_euler", frame=40)

# shape keys on a sphere, with an emissive material
bpy.ops.mesh.primitive_uv_sphere_add(segments=12, ring_count=8, location=(-4, 0, 1))
ball = bpy.context.object
ball.name = "Ball"
glow = bpy.data.materials.new("Glow")
glow.use_nodes = True
shader = next(n for n in glow.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
shader.inputs["Base Color"].default_value = (0.0, 0.8, 0.2, 1)
shader.inputs["Emission Color"].default_value = (0.0, 0.8, 0.2, 1)
shader.inputs["Emission Strength"].default_value = 1
ball.data.materials.append(glow)
ball.shape_key_add(name="Basis")
key = ball.shape_key_add(name="Tall")
for point in key.data:
    point.co.z *= 2
key.value = 0
key.keyframe_insert("value", frame=1)
key.value = 1
key.keyframe_insert("value", frame=40)

# geometry nodes: instances on a grid
tree = bpy.data.node_groups.new("Scatter", 'GeometryNodeTree')
tree.interface.new_socket("Geometry", in_out='INPUT', socket_type='NodeSocketGeometry')
tree.interface.new_socket("Geometry", in_out='OUTPUT', socket_type='NodeSocketGeometry')
group_out = tree.nodes.new("NodeGroupOutput")
grid = tree.nodes.new("GeometryNodeMeshGrid")
grid.inputs["Vertices X"].default_value = grid.inputs["Vertices Y"].default_value = 3
grid.inputs["Size X"].default_value = grid.inputs["Size Y"].default_value = 4
cone = tree.nodes.new("GeometryNodeMeshCone")
cone.inputs["Radius Bottom"].default_value = 0.3
cone.inputs["Depth"].default_value = 1
scatter = tree.nodes.new("GeometryNodeInstanceOnPoints")
tree.links.new(grid.outputs["Mesh"], scatter.inputs["Points"])
tree.links.new(cone.outputs["Mesh"], scatter.inputs["Instance"])
tree.links.new(scatter.outputs["Instances"], group_out.inputs[0])
bpy.ops.mesh.primitive_plane_add(location=(0, 6, 0))
field = bpy.context.object
field.name = "Field"
field.modifiers.new("Scatter", 'NODES').node_group = tree

# what Minecraft does not draw, and must survive
bpy.ops.object.camera_add(location=(0, -12, 5), rotation=(1.2, 0, 0))
scene.camera = bpy.context.object
bpy.ops.object.light_add(type='AREA', location=(3, -3, 8))
bpy.context.object.data.energy = 1234
bpy.data.texts.new("Notes").write("kept as is")
collection = bpy.data.collections.new("Set")
scene.collection.children.link(collection)
collection.objects.link(cube)
scene["author_note"] = "classic"

bpy.ops.wm.save_as_mainfile(filepath=path)
print("MADE", path)
