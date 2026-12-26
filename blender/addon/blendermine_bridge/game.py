# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The game rendered by Blender: a window of Blender, invisible on its desktop, with a single MC Viewport in
Rendered mode that follows the eyes of the player. Whatever engine the scene uses (EEVEE, Cycles, an add-on)
draws it, with its own settings; Minecraft shows the result in place of its own world."""
import os
import struct
import time

import bpy
import mathutils
from bpy.app.handlers import persistent

from . import bake, engine, link, native, sync, terrain

VIEW = struct.Struct("<IIII 16f ffffff")  # sequence, number, width, height, view matrix, lens, near, far, frame
INTERVAL = 0.004
MIN_FRAME = 1 / 40  # leaves some of the graphics card to Minecraft
READY, PATIENCE = 0.25, 30.0  # seconds without anything to compile before the first image is shown; and at most


class Game:
    def __init__(self):
        self.on = False
        self.size = (0, 0)
        self.number = 0
        self.drawn = 0.0
        self.frame = None       # of the timeline, before the game moved it
        self.engine = ("", "")
        self.content = ""       # what draws the objects there, with MC Renderer
        self.done_since = None  # the engine says that it is done with this view
        self.told = 0           # the last view Minecraft knows to be done
        self.opened = 0.0       # the window, and whether what it draws is shown yet
        self.shown = False
        self.calm = None


state = Game()


def _configure(window):
    area = window.screen.areas[0]
    with bpy.context.temp_override(window=window, area=area):
        area.ui_type = 'MC_VIEW_3D'
    space = area.spaces.active
    for name in ("header", "tool_header", "toolbar", "ui", "hud"):
        if hasattr(space, "show_region_" + name):
            setattr(space, "show_region_" + name, False)
    space.show_gizmo = False
    space.overlay.show_overlays = False
    _shade(space, window.scene)
    space.region_3d.view_perspective = 'PERSP'
    native.game_space(space)
    terrain.light_space(space)


def _shade(space, scene):
    """MC Renderer leaves the world to Minecraft, and the objects to the engine that was chosen. EEVEE is the one of Material
    Preview; another takes the place of MC Renderer in this window (`blendermine_content_engine`)."""
    ours = engine.active(scene)
    content = engine.content(scene) if ours else ""
    kind = 'MATERIAL' if ours and content == engine.EEVEE else 'RENDERED'
    if content != state.content:
        state.content = content
        native.set_content_engine(content)
        if space.shading.type == 'RENDERED':
            space.shading.type = 'SOLID'  # the engine before lets go of this view
    if space.shading.type != kind:
        space.shading.type = kind
        terrain.light_space(space)
        return True
    return False


def restore_frame():
    """The timeline goes back to where the user left it."""
    if state.frame is not None:
        scene = terrain._scene()
        if scene is not None:
            with sync.suspended():
                scene.frame_set(state.frame[0], subframe=state.frame[1])
        state.frame = None


@link.on("mc_game")
def _game(message, _blob):
    state.on = terrain.state.game = message["on"]
    state.size = (message.get("width", 0), message.get("height", 0))
    if state.on:
        if not bpy.app.timers.is_registered(_follow):
            bpy.app.timers.register(_follow, first_interval=0.0, persistent=True)
    else:
        native.close_game_window()
        restore_frame()


def _read_view():
    memory = native.view_memory()
    for _ in range(8):
        data = VIEW.unpack_from(memory, native.VIEW_OFFSET)
        if data[0] % 2 == 0 and VIEW.unpack_from(memory, native.VIEW_OFFSET)[0] == data[0]:
            return data
    return None


def _follow():
    """Moves the viewport to where the player is now."""
    if not state.on or not link.connected():
        return None
    try:
        scene = terrain._scene()
        if scene is not None:
            _report_engine(scene)
            if engine.active(scene) and engine.content(scene) == engine.MINECRAFT:
                # Minecraft draws the objects too: there is nothing to do here
                terrain.state.game = False
                native.close_game_window()
                return 0.2
        terrain.state.game = True
        window = native.game_window()
        if window is None:
            if not terrain.state.complete:
                return 0.02
            window = native.open_game_window(*state.size)
            _configure(window)
            state.number = state.told = 0
            state.opened, state.shown, state.calm = time.perf_counter(), False, None
        now = time.perf_counter()
        if now - state.drawn < MIN_FRAME:
            return INTERVAL
        area = window.screen.areas[0]
        if _shade(area.spaces.active, window.scene):
            area.tag_redraw()  # another engine, even if the player does not move
        if engine.waiting_for_objects():
            native.keep_drawing(area.spaces.active.region_3d)
        if not state.shown and state.number:
            _wait_for_materials(area, now)
        view = _read_view()
        if view is None or view[1] == state.number:
            _look_if_done(area.spaces.active.region_3d, now)
            return INTERVAL
        state.done_since = None
        state.number, state.drawn = view[1], now
        space = area.spaces.active
        region = next(r for r in area.regions if r.type == 'WINDOW')
        space.region_3d.view_matrix = mathutils.Matrix([view[i:i + 4] for i in range(4, 20, 4)])
        lens, near, far, frame = view[20:24]
        if abs(space.lens - lens) > 1e-4:
            space.lens = lens
        if space.clip_start != near:
            space.clip_start = near
        if space.clip_end != far:
            space.clip_end = far
        if frame >= 0:
            _play(window.scene, frame)
        else:
            restore_frame()
        native.set_view(view[1] if state.shown else 0)
        terrain.let_creatures_move()
        region.tag_redraw()
    except Exception:
        import traceback
        traceback.print_exc()
        link.send({"type": "mc_game_failed", "text": traceback.format_exc()[-600:]})
        state.on = terrain.state.game = False
        return None
    return INTERVAL


def _wait_for_materials(area, now):
    """Minecraft goes on drawing its world until Blender has all of its own: an image without a number is not shown."""
    waits = native.shaders_pending()
    if 'CYCLES' in state.engine:  # nothing before its first sample
        text = native.engine_text(area.spaces.active.region_3d)
        waits = waits or "Sample" not in text and "Done" not in text
    if waits:
        state.calm = None
    elif state.calm is None:
        state.calm = now
    if state.calm is not None and now - state.calm > READY or now - state.opened > PATIENCE:
        state.shown = True
        native.set_view(state.number)
        area.tag_redraw()


def _look_if_done(region_3d, now):
    """A render waits for the end of Cycles. Right after a change, it still says that it is done with what was before."""
    if state.told == state.number:
        return
    if "Done" not in native.engine_text(region_3d):
        state.done_since = None
    elif state.done_since is None:
        state.done_since = now
    elif now - state.done_since > 0.5:
        state.told = state.number
        link.send({"type": "mc_done", "view": state.number})


def _play(scene, offset):
    """The animation is at this point in the world: same frame here. The timeline of the user is put back after."""
    if state.frame is None:
        state.frame = (scene.frame_current, scene.frame_subframe)
    frame = scene.frame_start + offset * bake.frame_step(scene)
    if abs(scene.frame_current_final - frame) > 1e-3:
        with sync.suspended():
            scene.frame_set(int(frame), subframe=frame % 1.0)


def _report_engine(scene):
    content = engine.content(scene) if engine.active(scene) else ""
    if (scene.render.engine, content) != state.engine:
        state.engine = (scene.render.engine, content)
        terrain.game_engine(content or scene.render.engine)
        item = type(scene.render).bl_rna.properties["engine"].enum_items.get(state.engine[0])
        ours = [kind.bl_label for kind in bpy.types.RenderEngine.__subclasses__() if getattr(kind, "bl_idname", "") == state.engine[0]]
        link.send({"type": "mc_engine", "id": state.engine[0], "name": item.name if item else ours[0] if ours else state.engine[0].title(),
                   "content": content, "content_name": dict(engine._engines()).get(content, content.title())})


@persistent
def _loading(*_):
    """Another file comes with its own windows: ours opens again after it."""
    native.close_game_window()
    state.frame = None
    state.engine = ("", "")


def _first_engine():
    """Without a project, the engine the player used last."""
    name = os.environ.pop("BLENDERMINE_ENGINE", "")
    if name:
        try:
            terrain._scene().render.engine = name
        except TypeError:
            pass  # its add-on is gone


def register():
    link.when_connected(_first_engine)
    bpy.app.handlers.load_pre.append(_loading)


def unregister():
    if _loading in bpy.app.handlers.load_pre:
        bpy.app.handlers.load_pre.remove(_loading)
