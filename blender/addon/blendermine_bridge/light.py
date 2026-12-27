# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""For computers with little memory (Machine.java decides, `/blenmine light` too), whose graphics card takes its own from the same place.
When Minecraft, Blender and the images of a scene fill it, the graphics driver stops answering, and Windows ends both programs.

There, Blender draws images of 1024 pixels at most, EEVEE has less room for its shadows, images leave the memory once they were read, and
the viewports of a Blender that nobody looks at give back what EEVEE or Cycles took for them: with F9, there would be two of them.
Neither the project nor the preferences of the user keep any trace of it: what is changed is put back before they are written."""
import os
import time

import bpy
from bpy.app.handlers import persistent

from . import link, native, sync

SIDE = 1024
POOL = 128             # MB, for the shadows of EEVEE: 512 otherwise
REST = 5.0             # seconds between two looks
LIMITS = ('CLAMP_OFF', 'CLAMP_8192', 'CLAMP_4096', 'CLAMP_2048')

on = os.environ.get("BLENDERMINE_LIGHT") == "1"
_limit = None          # of the preferences, as the user has it
_pools = {}            # name of a scene -> what it has in the project


def _shadows():
    for scene in bpy.data.scenes:
        eevee = getattr(scene, "eevee", None)
        if eevee is None or scene.library is not None or scene.name_full in _pools:
            continue   # once for each scene: what the user chooses after that is theirs
        _pools[scene.name_full] = eevee.shadow_pool_size
        if int(eevee.shadow_pool_size) > POOL:
            sync.state.world_touched = True
            eevee.shadow_pool_size = str(POOL)


_freed = {}            # name of an image -> when it last left, and how long it may stay the next time


def _again(image):
    """What comes back each time it leaves is in use: less and less often, or Blender would read it all the time."""
    now = time.monotonic()
    last, pause = _freed.get(image.name_full, (0.0, REST))
    if now - last < pause:
        return False
    _freed[image.name_full] = (now, min(pause * 4, 600.0))
    return True


def _images():
    """What was read once is read again if it is needed, from the project or from its file."""
    window = bpy.data.window_managers[0].windows[0]
    if any(o.mode == 'TEXTURE_PAINT' for o in window.view_layer.objects.selected) or window.view_layer.objects.active is not None \
            and window.view_layer.objects.active.mode == 'TEXTURE_PAINT':
        return
    shown = {a.spaces.active.image for w in bpy.data.window_managers[0].windows for a in w.screen.areas if a.type == 'IMAGE_EDITOR'}
    for image in bpy.data.images:
        if image.source == 'FILE' and image.has_data and not image.is_dirty and image not in shown and image.size[0] * image.size[1] > 512 * 512 and _again(image) \
                and (image.packed_file is not None or os.path.isfile(bpy.path.abspath(image.filepath, library=image.library))):
            image.buffers_free()


_resting = []          # (space of a viewport, its shading) while nobody looks at this Blender


def _rest():
    game = native.game_window()
    for window in bpy.data.window_managers[0].windows:
        if window == game:
            continue
        for area in window.screen.areas:
            shading = area.spaces.active.shading if area.type == 'VIEW_3D' else None
            if shading is not None and shading.type in {'MATERIAL', 'RENDERED'}:
                _resting.append((area.spaces.active, shading.type))
                shading.type = 'SOLID'
                area.tag_redraw()


def _wake():
    from . import terrain
    for space, kind in _resting:
        try:
            if space.shading.type == 'SOLID':
                space.shading.type = kind
                if space in set(terrain.spaces(False)):
                    terrain.light_space(space)
        except ReferenceError:   # another file since
            pass
    _resting.clear()


@link.on("looked")
def _looked(message, _blob):
    global _seen
    _seen = message["value"]
    _wake() if _seen else _rest()


_seen = True


def _look():
    try:
        _shadows()
        _images()
    except (ReferenceError, RuntimeError, AttributeError) as error:   # a window that opens, a file that is being read
        print("Blenmine: light mode waits:", error)
    return REST


def _textures(name):
    system, dirty = bpy.context.preferences.system, bpy.context.preferences.is_dirty
    system.gl_texture_limit = name
    bpy.context.preferences.is_dirty = dirty


def leave():
    """Blender writes its preferences when it ends."""
    global _limit
    if _limit is not None:
        _textures(_limit)
        _limit = None


@persistent
def _before_save(*_):
    _wake()   # the project keeps the viewports as the user left them
    for name, size in _pools.items():
        scene = bpy.data.scenes.get(name)
        if scene is not None and scene.eevee.shadow_pool_size == str(POOL):
            sync.state.world_touched = True
            scene.eevee.shadow_pool_size = size


@persistent
def _after_save(*_):
    _pools.clear()
    _shadows()
    if not _seen:
        _rest()


@persistent
def _loaded(*_):
    _resting.clear()
    _pools.clear()
    _shadows()
    if not _seen:
        _rest()


_HANDLERS = (("save_pre", _before_save), ("save_post", _after_save), ("save_post_fail", _after_save), ("load_post", _loaded))


def register():
    global _limit
    if not on:
        return
    limit = bpy.context.preferences.system.gl_texture_limit
    if limit in LIMITS:
        _limit = limit
        _textures('CLAMP_%d' % SIDE)
    for group, handler in _HANDLERS:
        getattr(bpy.app.handlers, group).append(handler)
    _shadows()   # before the first image: what EEVEE takes for one, the driver keeps
    bpy.app.timers.register(_look, first_interval=0.1, persistent=True)
    print("Blenmine: light mode")


def unregister():
    leave()
    if bpy.app.timers.is_registered(_look):
        bpy.app.timers.unregister(_look)
    for group, handler in _HANDLERS:
        if handler in getattr(bpy.app.handlers, group):
            getattr(bpy.app.handlers, group).remove(handler)
