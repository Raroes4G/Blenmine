# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""A photo of the game rendered by Cycles (PhotoMode.java): the Minecraft world around the player and the scene, seen from
the camera of the photo mode. A copy of the scene is rendered, in the background, and goes away afterwards."""
import math
import os

import bpy
import mathutils

from . import bake, link, sync, terrain

_job = {"message": None, "scene": None, "kept": [], "end": None, "told": ""}


def _tell(step, **more):
    link.send({"type": "mc_photo_state", "step": step, **more})


@link.on("mc_photo_world")
def _world(message, _blob):
    """The world of Minecraft is needed here, or not any more."""
    terrain.state.photo = bool(message["on"])


@link.on("mc_photo")
def _photo(message, _blob):
    if _job["message"] is not None or bpy.app.is_job_running('RENDER'):
        _tell("failed", text="busy")
        return
    _job.update(message=message, end=None, told="")
    bpy.app.timers.register(_begin, first_interval=0.1)


def _change(owner, name, value):
    if hasattr(owner, name):
        _job["kept"].append((owner, name, getattr(owner, name)))
        setattr(owner, name, value)


def _settle():
    """What a photo adds and takes away is no change of the scene: Blender looks at it while nobody counts."""
    for window in bpy.data.window_managers[0].windows:
        window.view_layer.update()
    sync.state.world_touched = True


def _begin():
    message = _job["message"]
    try:
        with sync.suspended():
            _start(message)
            _settle()
    except Exception as error:
        import traceback
        traceback.print_exc()
        _job["end"] = ("failed", str(error))
        _finish()
    return None


def _sky(scene, own):
    """The light of Minecraft at this moment, as in an MC Viewport."""
    sky = next((light for light in bpy.context.preferences.studio_lights if light.name == terrain.state.sky_file), None)
    if not own or sky is None:
        return
    world = bpy.data.worlds.new("Blenmine photo")
    world.use_nodes = True
    nodes, links = world.node_tree.nodes, world.node_tree.links
    background = next(n for n in nodes if n.type == 'BACKGROUND')
    image = nodes.new('ShaderNodeTexEnvironment')
    image.image = bpy.data.images.load(sky.path, check_existing=False)
    links.new(image.outputs[0], background.inputs[0])
    scene.world = world


def _start(message):
    source = terrain._scene()
    scene = _job["scene"] = source.copy()
    scene.name = "Blenmine photo"
    collection = bpy.data.collections.get(terrain.COLLECTION)
    if collection is not None:
        _change(collection, "hide_render", False)
        for obj in collection.objects:
            if obj.get("blendermine_only_in_game"):
                _change(obj, "hide_render", True)
            elif obj.type == 'LIGHT':
                _change(obj, "hide_render", not source.blendermine_sky)
    _sky(scene, source.blendermine_sky)
    if message.get("frame", -1) >= 0:
        frame = scene.frame_start + message["frame"] * bake.frame_step(source)
        scene.frame_set(int(frame), subframe=frame % 1.0)

    render = scene.render
    render.engine = 'CYCLES'
    render.resolution_x, render.resolution_y, render.resolution_percentage = message["width"], message["height"], 100
    render.pixel_aspect_x = render.pixel_aspect_y = 1.0
    render.use_border = render.film_transparent = render.use_sequencer = render.use_compositing = render.use_motion_blur = False
    render.use_file_extension = True
    render.image_settings.file_format, render.image_settings.color_mode = 'PNG', 'RGB'
    scene.cycles.samples, scene.cycles.use_adaptive_sampling, scene.cycles.adaptive_threshold = message["samples"], True, 0.02
    scene.cycles.time_limit = 0
    scene.cycles.use_denoising = True

    data = bpy.data.cameras.new("Blenmine photo")
    camera = bpy.data.objects.new("Blenmine photo", data)
    scene.collection.objects.link(camera)
    m = message["matrix"]
    camera.matrix_world = mathutils.Matrix([m[i:i + 4] for i in range(0, 16, 4)]).inverted()
    size = camera.matrix_world.to_scale().x
    data.sensor_fit, data.sensor_height, data.lens_unit = 'VERTICAL', 24.0, 'FOV'
    data.angle_y = math.radians(message["fov"])
    data.clip_start, data.clip_end = 0.02 * size, 3000 * size
    if message["aperture"] > 0:
        data.dof.use_dof = True
        data.dof.focus_distance, data.dof.aperture_fstop = message["focus"], message["aperture"]
    scene.camera = camera

    _change(bpy.context.preferences.view, "render_display_type", 'NONE')
    window = bpy.data.window_managers[0].windows[0]
    bpy.app.handlers.render_complete.append(_complete)
    bpy.app.handlers.render_cancel.append(_cancelled)
    bpy.app.handlers.render_stats.append(_progress)
    _tell("rendering")
    with bpy.context.temp_override(window=window, screen=window.screen, scene=scene):
        result = bpy.ops.render.render('INVOKE_DEFAULT', scene=scene.name, use_viewport=False)
    if 'CANCELLED' in result:
        raise RuntimeError("the render did not start")


def _progress(stats, *_):
    text = str(stats)
    _job["told"] = text
    if "Sample" in text:
        part = text.split("Sample", 1)[1].strip().split()[0]
        try:
            done, whole = (int(v) for v in part.split("/"))
        except ValueError:
            return
        link.send({"type": "mc_photo_state", "step": "rendering", "part": round(done / max(whole, 1), 3)})


def _complete(scene, *_):
    if _job["scene"] is not None and _job["end"] is None:
        _job["end"] = ("done", "")
        bpy.app.timers.register(_finish, first_interval=0.2)


def _cancelled(*_):
    if _job["scene"] is not None and _job["end"] is None:
        _job["end"] = ("failed", "cancelled")
        bpy.app.timers.register(_finish, first_interval=0.2)


def _finish():
    """The render has let go of everything: write the image, and put all back."""
    if bpy.app.is_job_running('RENDER'):
        return 0.1
    step, text = _job["end"]
    message, scene = _job["message"], _job["scene"]
    path = message.get("path", "")
    try:
        if step == "done":
            os.makedirs(os.path.dirname(path), exist_ok=True)
            bpy.data.images["Render Result"].save_render(path, scene=scene)
    except Exception as error:
        step, text = "failed", str(error)
    for group, handler in ((bpy.app.handlers.render_complete, _complete), (bpy.app.handlers.render_cancel, _cancelled), (bpy.app.handlers.render_stats, _progress)):
        if handler in group:
            group.remove(handler)
    with sync.suspended():
        for owner, name, value in reversed(_job["kept"]):
            try:
                setattr(owner, name, value)
            except ReferenceError:
                pass
        _job["kept"].clear()
        if scene is not None:
            camera, world = scene.camera, scene.world
            bpy.data.scenes.remove(scene)
            if camera is not None and camera.name.startswith("Blenmine photo"):
                data = camera.data
                bpy.data.objects.remove(camera)
                bpy.data.cameras.remove(data)
            if world is not None and world.name.startswith("Blenmine photo"):
                images = [n.image for n in world.node_tree.nodes if n.type == 'TEX_ENVIRONMENT' and n.image is not None]
                bpy.data.worlds.remove(world)
                for image in images:
                    bpy.data.images.remove(image)
        _settle()
    _job.update(message=None, scene=None, end=None)
    _tell(step, path=path, text=text)
    return None
