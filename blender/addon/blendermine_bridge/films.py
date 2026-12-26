# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Screens: an image texture whose source is a film plays in Minecraft, with its sound. Blender's own video sequencer reads
the film, which has any format Blender opens, and writes its images as JPEG (512 pixels wide, 15 a second, at most three
minutes), which the game unpacks as it shows them (Films.java). The sound loops with the images, where the object is."""
import os
import tempfile

import bpy
import numpy as np

WIDTH, FPS, SECONDS, QUALITY = 512, 15, 180, 85
SOUND_RATE = 22050
_known = {}
_pending = set()


def ready(image):
    """What frames() gave for this film, or None while it is being read: never in the middle of an update."""
    path = real(image)
    if not os.path.isfile(path):
        return None
    key = (path, os.path.getmtime(path))
    if key in _known:
        return _known[key]
    if image.name_full not in _pending:
        _pending.add(image.name_full)
        bpy.app.timers.register(lambda: _read(image.name_full), first_interval=0.1)
    return None


def _read(name):
    from . import sync
    _pending.discard(name)
    image = bpy.data.images.get(name)
    if image is not None:
        with sync.suspended():
            frames(image)
        sync.state.materials.clear()   # sent again, with the film this time
        sync.state.dirty = sync.state.dirty_shading = True
    return None


def real(image):
    """The file, whatever way its path is written (it becomes relative when the project is saved)."""
    return os.path.normcase(os.path.realpath(bpy.path.abspath(image.filepath, library=image.library)))


def frames(image):
    """(width, height, fps, JPEG of every image, sound as mono 16 bits at SOUND_RATE or None) or None."""
    path = real(image)
    if not os.path.isfile(path):
        return None
    key = (path, os.path.getmtime(path))
    if key in _known:
        return _known[key]
    scene = bpy.data.scenes.new("Blenmine film")
    folder = tempfile.mkdtemp(prefix="blendermine_film_")
    try:
        editor = scene.sequence_editor_create()
        strip = editor.strips.new_movie("film", path, 1, 1)
        rate = strip.fps if strip.fps > 0 else 24.0
        element = strip.elements[0]
        width = WIDTH
        height = max(2, round(element.orig_height * WIDTH / max(element.orig_width, 1) / 2) * 2)
        if hasattr(strip, "fit_method"):
            strip.fit_method = 'FIT'
        else:  # Blender 5: placed at its own size, made smaller by hand
            strip.transform.scale_x = strip.transform.scale_y = width / max(element.orig_width, 1)
        render = scene.render
        render.resolution_x, render.resolution_y, render.resolution_percentage = width, height, 100
        render.fps, render.fps_base = max(1, round(rate)), max(1, round(rate)) / rate
        scene.frame_start, scene.frame_step = 1, max(1, round(rate / FPS))
        scene.frame_end = int(min(strip.frame_final_duration, SECONDS * rate))
        render.image_settings.file_format, render.image_settings.color_mode = 'JPEG', 'RGB'
        render.image_settings.quality = QUALITY
        render.use_sequencer = True
        render.filepath = os.path.join(folder, "frame_####")
        bpy.ops.render.render(animation=True, scene=scene.name)
        out = []
        for frame in range(scene.frame_start, scene.frame_end + 1, scene.frame_step):
            file = scene.render.frame_path(frame=frame)
            if os.path.isfile(file):
                with open(file, "rb") as data:
                    out.append(data.read())
        fps = rate / scene.frame_step
        result = (width, height, fps, out, _sound(path, len(out) / fps)) if out else None
    except Exception as error:
        print("Blenmine: the film %s cannot be read: %s" % (path, error))
        result = None
    finally:
        bpy.data.scenes.remove(scene)
        for name in os.listdir(folder):
            os.remove(os.path.join(folder, name))
        os.rmdir(folder)
    _known[key] = result
    return result


def _sound(path, seconds):
    """The sound of the film, exactly as long as its images, so that both loop together; None without any."""
    try:
        import aud
        data = aud.Sound(path).rechannel(1).resample(SOUND_RATE, False).limit(0, seconds).data()
    except Exception:   # no sound, or a format aud cannot read
        return None
    if data is None or len(data) == 0 or not np.any(data):
        return None
    samples = np.zeros(int(round(seconds * SOUND_RATE)), dtype=np.float32)
    count = min(len(samples), len(data))
    samples[:count] = data[:count, 0]
    return (np.clip(samples, -1.0, 1.0) * 32767).astype("<i2").tobytes()


def pack(images):
    """Where each JPEG starts, then all of them (Films.java)."""
    offsets = np.zeros(len(images) + 1, dtype="<i4")
    offsets[1:] = np.cumsum([len(image) for image in images])
    return offsets.tobytes() + b"".join(images)
