# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""What Blenmine's Blender has in addition (`blender/source/minecraft_view.cc`), and the memory shared with
Minecraft."""
import ctypes
import mmap
import os

import bpy
from bpy.app.handlers import persistent

from . import sync

VIEW_OFFSET = 0x32000
VIEW_SIZE = 256

_shared = os.environ.pop("BLENDERMINE_SHARED", "")
_library = None
_memory = None
_window = None  # (winid, pointer)


def _functions():
    global _library
    if _library is None:
        kernel = ctypes.WinDLL("kernel32")
        kernel.GetModuleHandleW.restype = ctypes.c_void_p
        kernel.GetModuleHandleW.argtypes = (ctypes.c_wchar_p,)
        # PyDLL: these functions may call back into Python
        _library = ctypes.PyDLL("blendermine", handle=kernel.GetModuleHandleW(None))
        _library.blendermine_game_window_open.restype = ctypes.c_int
        _library.blendermine_game_window_open.argtypes = (ctypes.c_int, ctypes.c_int)
        _library.blendermine_detach.argtypes = (ctypes.c_int,)
        _library.blendermine_game_view.argtypes = (ctypes.c_uint,)
        _library.blendermine_shadow_scale.argtypes = (ctypes.c_float,)
        _library.blendermine_game_space.argtypes = (ctypes.c_void_p,)
        _library.blendermine_engine_text.restype = ctypes.c_char_p
        _library.blendermine_engine_text.argtypes = (ctypes.c_void_p,)
        _library.blendermine_keep_drawing.argtypes = (ctypes.c_void_p,)
        _library.blendermine_content_engine.argtypes = (ctypes.c_char_p,)
        _library.blendermine_light_volume.argtypes = (ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_void_p,
                                                      ctypes.c_void_p, ctypes.c_void_p)
    return _library


def game_window():
    """The window that shows the world to the player, or None."""
    if _window is None:
        return None
    for window in bpy.data.window_managers[0].windows:
        if window.as_pointer() == _window[1]:
            return window
    return None


def open_game_window(width, height):
    global _window
    sync.state.world_touched = True  # a new window makes Blender evaluate the scene again: nobody changed it
    before = {w.as_pointer() for w in bpy.data.window_managers[0].windows}
    winid = _functions().blendermine_game_window_open(width, height)
    if winid < 0:
        raise RuntimeError("no window for the game")
    window = next(w for w in bpy.data.window_managers[0].windows if w.as_pointer() not in before)
    _window = (winid, window.as_pointer())
    return window


def close_game_window():
    global _window
    window = game_window()
    if window is not None:
        sync.state.world_touched = True
        with bpy.context.temp_override(window=window):
            bpy.ops.wm.window_close()
    _window = None


def set_view(number):
    _functions().blendermine_game_view(number)


def set_shadow_scale(scale):
    _functions().blendermine_shadow_scale(scale)


def game_space(space):
    """This viewport shows the game: without the creatures, which Minecraft draws, but with their shadows."""
    _functions().blendermine_game_space(space.as_pointer())


def set_content_engine(name):
    """What draws the objects in the window of the game when the scene uses MC Renderer."""
    _functions().blendermine_content_engine(name.encode())


def engine_text(region_3d):
    """What Cycles, or the engine of an add-on, says of its progress in a viewport."""
    return _functions().blendermine_engine_text(region_3d.as_pointer()).decode("utf-8", "replace")


def shaders_pending():
    """Materials are still being compiled: a viewport shows an empty scene until then."""
    try:
        return bool(_functions().blendermine_shaders_pending())
    except AttributeError:  # a Blender from before this function
        return False


def keep_drawing(region_3d):
    """Blender pauses the viewports of Cycles during a render; not this one."""
    _functions().blendermine_keep_drawing(region_3d.as_pointer())


def set_light_volume(obj, size, light=None, sky=None, valid=None):
    """The light of a volume probe, see `terrain._apply_light`. Without data, it has none."""
    if light is None:
        _functions().blendermine_light_volume(obj.as_pointer(), 0, 0, 0, None, None, None)
    else:
        _functions().blendermine_light_volume(obj.as_pointer(), *size, light.ctypes.data, sky.ctypes.data, valid.ctypes.data)


def view_memory():
    """The bytes where Minecraft writes what the player sees."""
    global _memory
    if _memory is None:
        with open(os.path.join(_shared, "control.bin"), "r+b") as file:
            _memory = mmap.mmap(file.fileno(), 0)
    return _memory


@persistent
def _before_save(*_):
    _functions().blendermine_detach(_window[0] if _window else -1)


@persistent
def _after_save(*_):
    _functions().blendermine_attach()


_HANDLERS = (("save_pre", _before_save), ("save_post", _after_save), ("save_post_fail", _after_save))


def register():
    for group, handler in _HANDLERS:
        getattr(bpy.app.handlers, group).append(handler)
    # first of all: the other handlers must find everything in its place
    bpy.app.handlers.save_post.insert(0, bpy.app.handlers.save_post.pop())


def unregister():
    for group, handler in _HANDLERS:
        if handler in getattr(bpy.app.handlers, group):
            getattr(bpy.app.handlers, group).remove(handler)
