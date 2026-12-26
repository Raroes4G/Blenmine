"""Run by the classic Blender: the project after Blenmine edited it. Everything must still be there."""
import bpy

problems = []


def expect(what, ok):
    print(("kept " if ok else "LOST ") + what)
    if not ok:
        problems.append(what)


objects = bpy.data.objects
expect("armature and its keyframes", "Rig" in objects and objects["Rig"].animation_data.action is not None
       and len(objects["Rig"].data.bones) == 2)
expect("bevel modifier", objects["Painted Cube"].modifiers[0].type == 'BEVEL')
expect("packed texture", bpy.data.images["Checker"].packed_file is not None)
expect("shape keys", len(objects["Ball"].data.shape_keys.key_blocks) == 2)
expect("geometry nodes", len(bpy.data.node_groups["Scatter"].nodes) == 4)
expect("camera", bpy.context.scene.camera is not None)
expect("light", any(l.energy == 1234 for l in bpy.data.lights))
expect("text block", bpy.data.texts["Notes"].as_string() == "kept as is")
expect("collection", "Set" in bpy.data.collections and "Painted Cube" in bpy.data.collections["Set"].objects)
expect("custom property", bpy.context.scene["author_note"] == "classic")
expect("the edit made in Blenmine", abs(objects["Ball"].location.z - 3.5) < 1e-4)
expect("nothing of the Minecraft bridge", not any("minecraft" in c.name.lower() for c in bpy.data.collections))
print("CHECK OK" if not problems else "CHECK FAILED")
