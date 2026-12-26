# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Creatures of the game with their skeleton (Rigs.java): one bone for each part of the model of the game, at its pivot,
and the boxes of the model weighted to it, with its texture. Ready to animate, as the game animates them.

Motion capture: a take filmed with F4 keeps where each part of the player was at each tick. It comes back as the same
skeleton, animated: walking, looking around, swinging the arms, in an action of its own."""
import bpy
import numpy as np
from bpy_extras import anim_utils
from mathutils import Matrix

from . import link

CORNER = np.dtype([("co", "<f4", 3), ("uv", "<f4", 2), ("bone", "<i4")])
_request = [0]


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _window():
    return bpy.data.window_managers[0].windows[0]


def _orthonormal(matrix):
    loc, rot, _scale = matrix.decompose()
    return Matrix.Translation(loc) @ rot.to_matrix().to_4x4()


def _texture(name, width, height, data):
    image = bpy.data.images.new(name, width, height, alpha=True)
    image.pixels.foreach_set(np.frombuffer(data, dtype=np.uint8, count=width * height * 4).astype(np.float32) / 255.0)
    image.update()
    image.pack()
    return image


def _material(name, image):
    material = bpy.data.materials.new(name)
    if material.node_tree is None:
        material.use_nodes = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    shader = next(n for n in nodes if n.type == 'BSDF_PRINCIPLED')
    shader.inputs["Roughness"].default_value = 1.0
    node = nodes.new("ShaderNodeTexImage")
    node.image = image
    node.interpolation = 'Closest'
    node.location = (shader.location.x - 320, shader.location.y)
    links.new(node.outputs["Color"], shader.inputs["Base Color"])
    links.new(node.outputs["Alpha"], shader.inputs["Alpha"])
    return material


def build(message, blob, scene, location=(0.0, 0.0, 0.0)):
    """The armature and its mesh; returns the armature object."""
    name = message.get("name") or "Creature"
    bones = message["bones"]
    width, height = message["width"], message["height"]
    corners = np.frombuffer(blob, dtype=CORNER, count=message["corners"], offset=width * height * 4)
    windows = bpy.data.window_managers[0].windows if bpy.data.window_managers else []
    window = windows[0] if len(windows) else None
    armature = bpy.data.armatures.new(name)
    rig = bpy.data.objects.new(name, armature)
    rig.location = location
    rig["blendermine_entity"] = message.get("entity", "")
    scene.collection.objects.link(rig)
    layer = window.view_layer if window is not None else bpy.context.view_layer
    override = dict(window=window) if window is not None else dict(active_object=rig, object=rig, selected_objects=[rig], scene=scene, view_layer=layer)
    with bpy.context.temp_override(**override):
        if layer.objects.active is not None and layer.objects.active.mode != 'OBJECT':
            bpy.ops.object.mode_set(mode='OBJECT')
        for other in layer.objects:
            other.select_set(False)
        rig.select_set(True)
        layer.objects.active = rig
        bpy.ops.object.mode_set(mode='EDIT')
        names = []
        for index, (part, parent, rows) in enumerate(bones):
            bone = armature.edit_bones.new(part if part not in names else "%s.%d" % (part, index))
            bone.head, bone.tail = (0.0, 0.0, 0.0), (0.0, 0.15, 0.0)
            bone.matrix = _orthonormal(Matrix([rows[i * 4:i * 4 + 4] for i in range(4)]))
            bone.length = 0.15 if part != "root" else 0.3
            if parent >= 0:
                bone.parent = armature.edit_bones[names[parent]]
            names.append(bone.name)
        bpy.ops.object.mode_set(mode='OBJECT')
    rig["blendermine_bones"] = names
    # the boxes: four corners each, weighted to the bone of their part
    count = len(corners) // 4
    mesh = bpy.data.meshes.new(name)
    mesh.vertices.add(count * 4)
    mesh.vertices.foreach_set("co", corners["co"][:count * 4].reshape(-1))
    mesh.loops.add(count * 4)
    mesh.loops.foreach_set("vertex_index", np.arange(count * 4, dtype=np.int32))
    mesh.polygons.add(count)
    mesh.polygons.foreach_set("loop_start", np.arange(0, count * 4, 4, dtype=np.int32))
    mesh.uv_layers.new(name="UVMap").uv.foreach_set("vector", corners["uv"][:count * 4].reshape(-1))
    mesh.update(calc_edges=True)
    mesh.validate(clean_customdata=False)
    image = _texture(message.get("texture") or name, width, height, blob)
    mesh.materials.append(_material(name, image))
    body = bpy.data.objects.new(name + " " + tr("corps", "body"), mesh)
    scene.collection.objects.link(body)
    for index, bone in enumerate(names):
        group = body.vertex_groups.new(name=bone)
        members = np.nonzero(corners["bone"][:count * 4] == index)[0]
        if len(members):
            group.add(members.tolist(), 1.0, 'REPLACE')
    body.parent = rig
    modifier = body.modifiers.new("Armature", 'ARMATURE')
    modifier.object = rig
    return rig


def _bag(obj, name):
    data = obj.animation_data or obj.animation_data_create()
    action = bpy.data.actions.new(name)
    slot = action.slots.new(id_type='OBJECT', name=obj.name)
    data.action = action
    data.action_slot = slot
    return anim_utils.action_ensure_channelbag_for_slot(action, slot)


def _animate(bag, path, index, frames, values, group=None):
    curve = bag.fcurves.new(path, index=index)
    if group:
        curve.group = bag.groups.get(group) or bag.groups.new(group)
    curve.keyframe_points.add(len(frames))
    co = np.empty(len(frames) * 2, dtype=np.float32)
    co[0::2], co[1::2] = frames, values
    curve.keyframe_points.foreach_set("co", co)
    curve.keyframe_points.foreach_set("interpolation", np.full(len(frames), 1, dtype=np.int32))  # LINEAR
    curve.update()


def capture(rig, message, blob, frames):
    """The poses of each tick become an action of the skeleton: where each part was, as the game drew it."""
    bones = message["bones"]
    count, parts = message["poses"], len(bones)
    width, height = message["width"], message["height"]
    offset = width * height * 4 + message["corners"] * CORNER.itemsize
    poses = np.frombuffer(blob, dtype="<f4", count=count * parts * 16, offset=offset).reshape(count, parts, 4, 4)
    names = list(rig["blendermine_bones"])
    rest = [_orthonormal(Matrix([r[i * 4:i * 4 + 4] for i in range(4)])) for _, _, r in bones]
    parents = [parent for _, parent, _ in bones]
    bag = _bag(rig, rig.name + " capture")
    for pose_bone in rig.pose.bones:
        pose_bone.rotation_mode = 'QUATERNION'
    for index, name in enumerate(names):
        locations = np.empty((count, 3), dtype=np.float32)
        rotations = np.empty((count, 4), dtype=np.float32)
        parent = parents[index]
        rest_local = rest[index].inverted() @ rest[parent] if parent >= 0 else rest[index].inverted()
        before = None
        for frame in range(count):
            now = _orthonormal(Matrix(poses[frame, index].tolist()))
            if parent >= 0:
                now = _orthonormal(Matrix(poses[frame, parent].tolist())).inverted() @ now
            basis = rest_local @ now
            loc, rot, _ = basis.decompose()
            if before is not None and before.dot(rot) < 0:
                rot.negate()  # the shorter way between two ticks
            before = rot
            locations[frame] = loc
            rotations[frame] = rot
        path = 'pose.bones["%s"].' % name
        for axis in range(3):
            _animate(bag, path + "location", axis, frames, locations[:, axis], name)
        for axis in range(4):
            _animate(bag, path + "rotation_quaternion", axis, frames, rotations[:, axis], name)
    return bag


@link.on("mc_rig")
def _arrived(message, blob):
    from . import takes
    if not message.get("bones"):
        _report(tr("Aucune créature à importer : regardez-en une, ou approchez-vous d'elle.",
                   "No creature to import: look at one, or come near it."))
        return
    if message.get("purpose") == "library":
        from . import library
        library.library_rig(message, blob)
        return
    window = _window()
    scene = window.scene
    if message.get("purpose") == "take":
        place = takes.LAST.get(message.get("take"))
        if place is None:
            return  # a take that was not asked for now
        rig = build(message, blob, scene)
        rig.name = tr("Capture ", "Capture ") + message.get("name", "")
        frames = place["start"] + np.arange(message["poses"], dtype=np.float32) * place["step"]
        bag = capture(rig, message, blob, frames)
        track = place["tracks"].get(message.get("uuid"))
        if track is not None:
            # it goes where its creature went, turned as its body
            times, where, body = track
            for axis in range(3):
                _animate(bag, "location", axis, times, where[:, axis])
            _animate(bag, "rotation_euler", 2, times, body)
        if place.get("collection") is not None:
            for obj in [rig] + list(rig.children):
                for collection in list(obj.users_collection):
                    collection.objects.unlink(obj)
                place["collection"].objects.link(obj)
        _report(tr("Capture de mouvement : le squelette de %s suit le tournage (%d images).",
                   "Motion capture: the skeleton of %s follows the take (%d frames).") % (message.get("name", ""), message["poses"]))
        return
    rig = build(message, blob, scene, tuple(scene.cursor.location))
    with bpy.context.temp_override(window=window):
        bpy.ops.ed.undo_push(message="Import a creature from Minecraft")
    _report(tr("%s importé avec son squelette : %d os.", "%s imported with its skeleton: %d bones.") % (message.get("name", ""), len(message["bones"])))


def _report(text):
    print("Blenmine:", text)
    link.send({"type": "notice", "level": "info", "key": "text", "name": text})


class BLENDERMINE_OT_rig_import(bpy.types.Operator):
    bl_idname = "blendermine.rig_import"
    bl_label = "Import a Creature with its Skeleton"
    bl_description = "The creature you look at in the game (or the nearest one, or yourself) comes into the scene with a bone for each part of its model, ready to animate"

    which: bpy.props.EnumProperty(name="Which", items=(('LOOKED', "Looked at or Nearest", ""), ('SELF', "The Player", "")))

    def execute(self, _context):
        _request[0] += 1
        link.send({"type": "mc_rig_get", "request": _request[0], "which": "self" if self.which == 'SELF' else "looked"})
        return {'FINISHED'}


def _menu(self, _context):
    self.layout.operator("blendermine.rig_import", icon='ARMATURE_DATA', text=tr("Importer une créature avec son squelette", "Import a Creature with its Skeleton")).which = 'LOOKED'
    self.layout.operator("blendermine.rig_import", icon='OUTLINER_OB_ARMATURE', text=tr("Importer mon joueur avec son squelette", "Import my Player with its Skeleton")).which = 'SELF'


def register():
    bpy.utils.register_class(BLENDERMINE_OT_rig_import)
    from . import ui
    ui.BLENDERMINE_MT_menu.append(_menu)


def unregister():
    from . import ui
    ui.BLENDERMINE_MT_menu.remove(_menu)
    bpy.utils.unregister_class(BLENDERMINE_OT_rig_import)
