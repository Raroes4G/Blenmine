# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Takes filmed in Minecraft (F4): the camera becomes an animated camera of the scene, each creature a moving marker.
A render with MC Renderer (Ctrl+F12) then shows the world through that camera, the creatures where they were: a film
of the game, with its shader pack, that Blender can cut, slow down and write as a video."""
import gzip
import json
import math

import bpy
import numpy as np
from bpy_extras import anim_utils
from mathutils import Matrix

from . import link

RECORDING, START = "blendermine_recording", "blendermine_recording_start"
_request = 0
_asked = {}
# the takes just imported: for the motion capture that comes after them (rigs.py)
LAST = {}


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _curves(obj):
    """The channels of a new action of this object."""
    data = obj.animation_data or obj.animation_data_create()
    action = bpy.data.actions.new(obj.name)
    slot = action.slots.new(id_type='OBJECT', name=obj.name)
    data.action = action
    data.action_slot = slot
    return anim_utils.action_ensure_channelbag_for_slot(action, slot)


def _animate(bag, path, index, frames, values):
    curve = bag.fcurves.new(path, index=index)
    curve.keyframe_points.add(len(frames))
    co = np.empty(len(frames) * 2, dtype=np.float32)
    co[0::2], co[1::2] = frames, values
    curve.keyframe_points.foreach_set("co", co)
    curve.keyframe_points.foreach_set("interpolation", np.full(len(frames), 1, dtype=np.int32))   # LINEAR
    curve.update()


def _unwrap(angles):
    """No jump of 360 degrees between two ticks."""
    return np.unwrap(np.radians(np.asarray(angles, dtype=np.float64)))


def build(take, name, to_scene, entry_yaw, scene, start=1):
    fps = scene.render.fps / scene.render.fps_base
    step = fps / 20.0
    matrix = Matrix([to_scene[i * 4:i * 4 + 4] for i in range(4)])
    collection = bpy.data.collections.new(tr("Tournage ", "Take ") + name)
    scene.collection.children.link(collection)

    def places(rows):
        points = np.array([list(matrix @ Matrix.Translation((r[0], r[1], r[2])).to_translation()) for r in rows], dtype=np.float32)
        return points

    camera_rows = take["camera"]
    place = LAST[name] = {"start": start, "step": step, "tracks": {}, "collection": collection}
    frames = start + np.arange(len(camera_rows), dtype=np.float32) * step
    data = bpy.data.cameras.new(tr("Caméra ", "Camera ") + name)
    data.sensor_fit, data.lens_unit = 'VERTICAL', 'FOV'
    data.angle_y = math.radians(min(max(camera_rows[0][5], 10), 150))
    data.clip_start, data.clip_end = 0.05, 1000
    camera = bpy.data.objects.new(data.name, data)
    collection.objects.link(camera)
    camera.rotation_mode = 'XYZ'
    bag = _curves(camera)
    where = places(camera_rows)
    for axis in range(3):
        _animate(bag, "location", axis, frames, where[:, axis])
    yaw = _unwrap([r[3] - entry_yaw for r in camera_rows])
    _animate(bag, "rotation_euler", 0, frames, np.radians([90 - r[4] for r in camera_rows]))
    _animate(bag, "rotation_euler", 1, frames, np.zeros(len(frames)))
    _animate(bag, "rotation_euler", 2, frames, math.pi - yaw)

    for track in take["entities"]:
        steps = track["steps"]
        known = [(i, s) for i, s in enumerate(steps) if s is not None]
        if len(known) < 2:
            continue
        marker = bpy.data.objects.new(track["name"], None)
        marker.empty_display_type, marker.empty_display_size = 'CONE', 0.4 if not track["player"] else 0.6
        marker["blendermine_entity"] = track["type"]
        collection.objects.link(marker)
        bag = _curves(marker)
        times = start + (track["first"] + np.array([i for i, _ in known], dtype=np.float32)) * step
        rows = [s for _, s in known]
        where = places(rows)
        for axis in range(3):
            _animate(bag, "location", axis, times, where[:, axis])
        _animate(bag, "rotation_euler", 2, times, math.pi - _unwrap([r[3] - entry_yaw for r in rows]))
        body = -_unwrap([(r[6] if len(r) > 6 else r[3]) - entry_yaw for r in rows])  # a skeleton looks along -Y
        place["tracks"][track.get("uuid")] = (times, where, body)
        seen = np.array([1.0 if s is not None else 0.0 for s in steps], dtype=np.float32)
        _animate(bag, "hide_render", 0, start + (track["first"] + np.arange(len(steps), dtype=np.float32)) * step, 1 - seen)

    scene.camera = camera
    scene.frame_start = start
    scene.frame_end = int(math.ceil(start + (len(camera_rows) - 1) * step))
    scene[RECORDING], scene[START] = name, float(start)
    scene.render.engine = 'BLENDERMINE_MC'
    return camera


@link.on("mc_recording")
def _arrived(message, blob):
    if _asked.pop(message.get("request"), None) is None:
        return
    if not message.get("found"):
        _report(tr("Aucun tournage : appuyez sur F4 en jeu pour en commencer un, puis encore pour l'arrêter.",
                   "No take: press F4 in the game to start one, then again to stop it."))
        return
    take = json.loads(gzip.decompress(blob).decode("utf-8"))
    scene = bpy.context.scene
    camera = build(take, message["name"], message["to_scene"], message.get("yaw", 0.0), scene)
    _report(tr("Tournage « %s » importé : %d créatures. Ctrl+F12 rend le film avec Minecraft (MC Renderer).",
               "Take \"%s\" imported: %d creatures. Ctrl+F12 renders the film with Minecraft (MC Renderer).")
            % (message["name"], len(take["entities"])))
    for other in bpy.context.view_layer.objects:
        other.select_set(False)
    if camera.name in bpy.context.view_layer.objects:
        camera.select_set(True)
        bpy.context.view_layer.objects.active = camera


def _report(text):
    print("Blenmine:", text)
    link.send({"type": "notice", "level": "info", "key": "text", "name": text})


class BLENDERMINE_OT_take_import(bpy.types.Operator):
    bl_idname = "blendermine.take_import"
    bl_label = "Import a Take"
    bl_description = "Bring the last take filmed in Minecraft (F4): its camera, and its creatures played again by MC Renderer"

    name: bpy.props.StringProperty(name="Take", default="", description="Empty: the last one")

    def execute(self, _context):
        global _request
        if not link.connected():
            self.report({'ERROR'}, "Minecraft is not there")
            return {'CANCELLED'}
        _request += 1
        _asked[_request] = True
        link.send({"type": "mc_recording_get", "request": _request, "name": self.name})
        return {'FINISHED'}


def _menu(self, _context):
    self.layout.operator("blendermine.take_import", icon='CAMERA_DATA', text=tr("Importer le dernier tournage (F4 en jeu)", "Import the Last Take (F4 in Game)"))


CLASSES = (BLENDERMINE_OT_take_import,)


def register():
    from . import ui
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    ui.BLENDERMINE_MT_menu.append(_menu)


def unregister():
    from . import ui
    ui.BLENDERMINE_MT_menu.remove(_menu)
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
