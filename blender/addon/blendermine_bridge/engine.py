# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""MC Renderer, in the list of the render engines: the world as Minecraft draws it, with the shader pack the player uses,
and the objects of Blender drawn by the engine of one's choice (`blendermine_content`): EEVEE, Cycles, any other, or
Minecraft and its shader pack.

In the game (F9), both are put together by Minecraft. For a render (F12) or a 3D view in Rendered mode, Minecraft is
asked for the picture, and gets the objects from the same hidden window as in the game (`game.py`)."""
import threading
import time
import zlib

import bpy
import numpy as np
from bpy.app.handlers import persistent

from . import bake, link, sync

LIVE = {}  # 3D view -> Live

ID = "BLENDERMINE_MC"
TIMEOUT = 30.0
BETTER = 2.5   # seconds
ENOUGH = 40    # pictures: shader packs get used to the light of a place little by little
SLOWLY = 1.0   # seconds between two pictures while an engine goes on refining the objects

_answers = {}
_request = 0
_rendering = False   # a render waits for Minecraft: the 3D views let it go first


class Live:
    """What a 3D view in Rendered mode shows: the last picture of Minecraft, and the question for the next one."""

    def __init__(self):
        self.texture = None
        self.size = (0, 0)
        self.asked = None      # the view of the last question
        self.number = 0        # of the question that waits for an answer, or 0
        self.stale = False     # the scene changed since
        self.since = 0.0       # when it was asked
        self.changed = 0.0     # when what it shows last changed
        self.again = False     # the next picture of the same will be better
        self.refining = False  # the engine of the objects is not done with them
        self.pictures = 0      # since the last change

    def wants_better(self):
        """The same view once more: at once at first, then now and then."""
        if not self.again:
            return False
        since = time.monotonic() - self.changed
        if since < BETTER or self.pictures < ENOUGH:
            return True
        return self.refining and time.monotonic() - self.since > SLOWLY


def waiting_for_objects():
    """A render needs the window of the game."""
    return _rendering


def active(scene):
    return scene is not None and scene.render.engine == ID


# ---------------------------------------------------------------- what draws the objects

EEVEE, MINECRAFT = 'BLENDER_EEVEE', 'MINECRAFT'
_choices = []   # Blender needs the texts of a dynamic list to stay alive
_shown_for = []  # the panels that show the settings of the chosen engine


def _engines():
    """(identifier, name) of everything in this Blender that can draw a 3D view."""
    found = [(EEVEE, "EEVEE"), ('CYCLES', "Cycles"), ('BLENDER_WORKBENCH', "Workbench")]
    there = {}
    waiting = list(bpy.types.RenderEngine.__subclasses__())
    while waiting:
        kind = waiting.pop()
        waiting += kind.__subclasses__()
        name = getattr(kind, "bl_idname", "")
        if name and name != ID and "bl_rna" in kind.__dict__ and hasattr(kind, "view_draw"):
            there[name] = getattr(kind, "bl_label", name)
    found = [item for item in found if item[0] != 'CYCLES' or 'CYCLES' in there]
    return found + sorted((name, label) for name, label in there.items() if name != 'CYCLES')


def _content_items(_self, _context):
    from .ui import tr
    texts = {
        EEVEE: tr("Métal, rugosité, reflets et ombres, avec la lumière de Minecraft",
                  "Metal, roughness, reflections and shadows, with the light of Minecraft"),
        'CYCLES': tr("Le plus réaliste, et le plus lent", "The most realistic, and the slowest"),
        'BLENDER_WORKBENCH': tr("Simple et rapide, sans matériaux", "Simple and fast, without materials"),
        MINECRAFT: tr("Comme les blocs et les mobs : le rendu du jeu, ou son pack de shaders. Ce qu'il ne connaît pas (métal, rugosité, "
                      "relief...) ne se voit pas",
                      "Like blocks and mobs: the rendering of the game, or its shader pack. What it does not know (metal, roughness, "
                      "bumps...) is not seen"),
    }
    numbers = {EEVEE: 0, MINECRAFT: 1, 'CYCLES': 2, 'BLENDER_WORKBENCH': 3}
    names = _engines()[:]
    names.insert(1, (MINECRAFT, tr("Shaders de Minecraft", "Minecraft Shaders")))
    _choices[:] = [(name, label, texts.get(name, label), 'NONE', numbers.get(name, 16 + zlib.crc32(name.encode()) % 0x7fffff))
                   for name, label in names]
    return _choices


def content(scene):
    """The engine of the objects; EEVEE if the one that was chosen is gone."""
    return scene.blendermine_content or EEVEE


def _content_changed(scene, _context):
    _show_settings(scene)
    for live in LIVE.values():
        live.stale = True
    for window in bpy.data.window_managers[0].windows:
        for area in window.screen.areas:
            area.tag_redraw()


def _show_settings(scene):
    """The properties editor shows the settings of the engine that draws the objects."""
    wanted = content(scene) if scene is not None else EEVEE
    wanted = EEVEE if wanted == MINECRAFT else wanted
    for engines in _shown_for:
        engines.discard(ID)
    _shown_for.clear()
    waiting, seen = list(bpy.types.Panel.__subclasses__()), set()
    while waiting:
        panel = waiting.pop()
        waiting += panel.__subclasses__()
        engines = getattr(panel, "COMPAT_ENGINES", None)
        if isinstance(engines, set) and id(engines) not in seen and wanted in engines and ID not in engines:
            engines.add(ID)
            _shown_for.append(engines)
        seen.add(id(engines))


class RENDER_PT_blendermine_content(bpy.types.Panel):
    bl_idname = "RENDER_PT_blendermine_content"
    bl_label = "Minecraft"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "render"
    bl_options = {'HIDE_HEADER'}
    bl_order = -1

    @classmethod
    def poll(cls, context):
        return active(context.scene)

    def draw(self, context):
        from .ui import tr
        layout = self.layout
        layout.use_property_split = True
        layout.use_property_decorate = False
        layout.prop(context.scene, "blendermine_content", text=tr("Objets Blender", "Blender Objects"))


class MinecraftEngine(bpy.types.RenderEngine):
    bl_idname = ID
    bl_label = "MC Renderer"
    bl_use_preview = False
    bl_use_eevee_viewport = True   # Material Preview, which the game uses for the objects, stays EEVEE
    bl_use_shading_nodes_custom = False

    def view_update(self, context, _depsgraph):
        live = LIVE.setdefault(context.space_data.as_pointer(), Live())
        live.stale = True

    def view_draw(self, context, _depsgraph):
        import gpu
        from gpu_extras.presets import draw_texture_2d
        region, view = context.region, context.region_data
        live = LIVE.setdefault(context.space_data.as_pointer(), Live())
        answer = _answers.get(live.number)
        if live.number and (answer is None or answer[0].is_set()):
            _answers.pop(live.number, None)
            live.number = 0
            live.again = answer is not None and answer[2]
            live.refining = answer is not None and answer[3]
            live.pictures += 1
            if answer is not None and answer[1]:
                width, height = live.size
                pixels = np.frombuffer(answer[1], dtype=np.uint8).astype(np.float32) / 255.0
                live.texture = gpu.types.GPUTexture((width, height), format='SRGB8_A8', data=gpu.types.Buffer('FLOAT', len(pixels), pixels))
        if view.is_perspective:
            asked = ([v for row in view.view_matrix for v in row], 1.0 / view.window_matrix[1][1], region.width, region.height)
            if live.stale or asked != live.asked:
                live.changed, live.pictures = time.monotonic(), 0
            if not live.number and not _rendering and (live.stale or asked != live.asked or live.wants_better()):
                same = not live.stale and asked == live.asked
                live.asked, live.stale, live.size = asked, False, (region.width, region.height)
                live.since = time.monotonic()
                live.number = _ask({"matrix": asked[0], "tangent": asked[1], "width": region.width, "height": region.height,
                                    "frame": context.scene.frame_current_final, **_take(context.scene), **_drawn_by(context.scene), "live": True, "same": same,
                                    "fast": live.texture is not None})
            self.update_stats("", "")
        else:
            self.update_stats("Minecraft", "only has perspective views: press 5 on the numeric keypad")
        if live.texture is not None:
            gpu.state.depth_mask_set(False)
            draw_texture_2d(live.texture, (0, 0), region.width, region.height)
            gpu.state.depth_mask_set(True)
        if live.number and not bpy.app.timers.is_registered(_refresh):
            bpy.app.timers.register(_refresh, first_interval=0.01)
        elif not live.number and live.refining and not bpy.app.timers.is_registered(_later):
            bpy.app.timers.register(_later, first_interval=SLOWLY)

    def render(self, depsgraph):
        scene = depsgraph.scene
        scale = scene.render.resolution_percentage / 100.0
        width, height = max(1, int(scene.render.resolution_x * scale)), max(1, int(scene.render.resolution_y * scale))
        camera = scene.camera
        if camera is None:
            self.report({'ERROR'}, "No camera")
            return
        if camera.data.type != 'PERSP':
            self.report({'WARNING'}, "Minecraft only has perspective cameras")
        camera = camera.evaluated_get(depsgraph)
        matrix = camera.matrix_world.normalized().inverted()
        window = camera.calc_matrix_camera(depsgraph, x=width, y=height)
        self.update_stats("", "Minecraft")
        question = {"matrix": [v for row in matrix for v in row], "tangent": 1.0 / window[1][1],
                    "width": width, "height": height, "frame": scene.frame_current_final, **_take(scene), **_drawn_by(scene)}
        restore = None
        if threading.current_thread() is not threading.main_thread():
            restore = _in_main(lambda: _prepare(scene.name, scene.frame_current_final))
        elif "content" in question:
            # a render started by a script holds Blender until its end: nothing else can be drawn meanwhile
            self.report({'WARNING'}, "Rendered from a script: Minecraft draws the objects")
            del question["content"]
        if restore is None:
            sync.flush()  # this frame, if nothing has told it to Minecraft yet
        global _rendering
        _rendering = True
        try:
            image = _picture(self, question)
        finally:
            _rendering = False
            if restore is not None:
                _in_main(restore)
        if image is None:
            self.report({'ERROR'}, "Minecraft did not answer: the render needs the world to be open")
            return
        pixels = np.frombuffer(image, dtype=np.uint8).reshape(height, width, 4).astype(np.float32) / 255.0
        # the colours of the game are ready for a screen; a render holds light
        rgb = pixels[..., :3]
        pixels[..., :3] = np.where(rgb <= 0.04045, rgb / 12.92, np.power((rgb + 0.055) / 1.055, 2.4))
        pixels[..., 3] = 1.0
        result = self.begin_result(0, 0, width, height)
        result.layers[0].passes["Combined"].rect.foreach_set(pixels.reshape(-1))
        self.end_result(result)


def _take(scene):
    """A take filmed in Minecraft is played again under its camera (see takes.py)."""
    name, fps = scene.get("blendermine_recording"), scene.render.fps / scene.render.fps_base
    if not name:
        return {"fps": fps}
    return {"recording": str(name), "recording_start": float(scene.get("blendermine_recording_start", 1.0)), "fps": fps}


def _drawn_by(scene):
    """What Minecraft does not draw itself."""
    name = content(scene)
    return {} if name == MINECRAFT else {"content": name}


def _in_main(task):
    """Runs this in Blender's main thread, from the one of a render, and gives its answer."""
    done, answer = threading.Event(), []

    def run():
        try:
            answer.append(task())
        except Exception:
            import traceback
            traceback.print_exc()
        done.set()

    bpy.app.timers.register(run, first_interval=0.0)
    done.wait(TIMEOUT)
    return answer[0] if answer else None


def _prepare(name, frame):
    """The hidden window shows the frame of the render, as finely as a render. Returns what puts everything back."""
    scene = bpy.data.scenes.get(name)
    kept = []
    # what was changed right before the render may only be known now
    sync.flush()
    bake.bake()

    def change(owner, prop, value):
        if hasattr(owner, prop):
            kept.append((owner, prop, getattr(owner, prop)))
            setattr(owner, prop, value)

    with sync.suspended():
        if abs(scene.frame_current_final - frame) > 1e-4:
            scene.frame_set(int(frame), subframe=frame % 1.0)
        else:
            scene.frame_set(scene.frame_current, subframe=scene.frame_subframe)  # the timeline moved without the views
    change(scene.eevee, "taa_samples", max(scene.eevee.taa_samples, min(scene.eevee.taa_render_samples, 64)))
    if content(scene) == 'CYCLES' and hasattr(scene, "cycles"):
        change(scene.cycles, "preview_samples", scene.cycles.samples)
        change(scene.cycles, "use_preview_denoising", scene.cycles.use_denoising)
    change(scene.render, "preview_pixel_size", '1')

    def restore():
        for owner, prop, value in reversed(kept):
            setattr(owner, prop, value)
    return restore


def _ask(question):
    global _request
    _request += 1
    _answers[_request] = [threading.Event(), None, False, False]
    link.send({"type": "want_picture", "request": _request, **question})
    return _request


def _later():
    """The objects of the views are a little finer by now."""
    for window in bpy.data.window_managers[0].windows:
        for area in window.screen.areas:
            live = LIVE.get(area.spaces.active.as_pointer()) if area.type == 'VIEW_3D' else None
            if live is not None and live.refining and not live.number:
                area.tag_redraw()


def _refresh():
    """Draws the views whose picture came."""
    waiting = None
    for window in bpy.data.window_managers[0].windows:
        for area in window.screen.areas:
            live = LIVE.get(area.spaces.active.as_pointer()) if area.type == 'VIEW_3D' else None
            if live is None or not live.number:
                continue
            # Minecraft answers later when Blender is hidden
            wait = 0.01 if time.monotonic() - live.since < 1 else 0.1
            waiting = wait if waiting is None else min(waiting, wait)
            answer = _answers.get(live.number)
            if answer is None or answer[0].is_set():
                area.tag_redraw()
    return waiting


def _picture(engine, question):
    """Asks from the thread of the render; Blender's main thread receives the answer."""
    if not link.connected():
        return None
    number = _ask(question)
    ready = _answers[number][0]
    waited = 0.0
    # Minecraft answers by itself when an engine takes too long (Picture.ENGINE)
    limit = 720.0 if "content" in question else TIMEOUT
    while not ready.wait(0.1) and waited < limit and not engine.test_break() and link.connected():
        waited += 0.1
    return _answers.pop(number)[1]


@link.directly("mc_picture")
def _arrived(message, blob):
    answer = _answers.get(message["request"])
    if answer is not None:
        answer[1] = blob if blob else None
        answer[2] = message.get("again", False)
        answer[3] = message.get("refining", False)
        answer[0].set()


def _moved():
    """Minecraft has the changes of the scene: the views may ask again."""
    if not LIVE or sync.state.revision == _moved.revision:
        return
    _moved.revision = sync.state.revision
    for window in bpy.data.window_managers[0].windows:
        for area in window.screen.areas:
            if area.type == 'VIEW_3D' and area.spaces.active.shading.type == 'RENDERED' and active(window.scene):
                live = LIVE.get(area.spaces.active.as_pointer())
                if live is not None:
                    live.stale = True
                    area.tag_redraw()


_moved.revision = 0


@persistent
def _before(scene, *_):
    """Minecraft shows the objects at the frame of the picture: it needs the animation as it is now."""
    if active(scene) and link.connected():
        sync.flush()
        bake.bake()


@persistent
def _loaded(*_):
    LIVE.clear()
    _show_settings(bpy.context.scene)


def _accept(there):
    """Parts of Blender only know its own engines by name. The materials of MC Renderer are those of EEVEE and Cycles: images
    as planes can be made, and the menu of the nodes is whole."""
    try:
        from bl_operators import image_as_planes
        (image_as_planes.COMPATIBLE_ENGINES.add if there else image_as_planes.COMPATIBLE_ENGINES.discard)(ID)
    except (ImportError, AttributeError):
        pass
    try:
        from bl_ui import node_add_menu_shader as menu
    except ImportError:
        return
    for name, engine in (("cycles_shader_nodes_poll", 'CYCLES'), ("eevee_shader_nodes_poll", EEVEE)):
        known = getattr(menu, name, None)
        if known is None:
            continue
        if not there:
            setattr(menu, name, getattr(known, "blendermine_before", known))
        elif not hasattr(known, "blendermine_before"):
            def poll(context, known=known, engine=engine):
                if context.engine != ID:
                    return known(context)
                drawn = content(context.scene)
                return engine == (EEVEE if drawn in {MINECRAFT, 'BLENDER_WORKBENCH'} else drawn)
            poll.blendermine_before = known
            setattr(menu, name, poll)


def register():
    bpy.utils.register_class(MinecraftEngine)
    bpy.utils.register_class(RENDER_PT_blendermine_content)
    bpy.types.Scene.blendermine_content = bpy.props.EnumProperty(
        name="Blender Objects", items=_content_items, update=_content_changed,
        description="What draws the objects of Blender when MC Renderer draws the world")
    bpy.app.handlers.render_init.append(_before)
    bpy.app.handlers.load_post.append(_loaded)
    sync.after_flush.append(_moved)
    _accept(True)
    _show_settings(None)


def unregister():
    _accept(False)
    for engines in _shown_for:
        engines.discard(ID)
    _shown_for.clear()
    bpy.utils.unregister_class(RENDER_PT_blendermine_content)
    del bpy.types.Scene.blendermine_content
    bpy.utils.unregister_class(MinecraftEngine)
    for group, handler in ((bpy.app.handlers.render_init, _before), (bpy.app.handlers.load_post, _loaded)):
        if handler in group:
            group.remove(handler)
