# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Files. The document of a Minecraft scene is a real .blend, saved by Blender itself.

- `scene.blend` in the world folder is the copy that belongs to the world.
- A project opened from elsewhere (File > Open) stays where it is: Ctrl+S writes it, as in Blender. The
  world still gets its own copy, so a world never depends on a file that may move."""
import contextlib
import os
import time

import bpy
from bpy.app.handlers import persistent

from . import bake, displace, extract, game, link, physics, sync

_world_file = os.environ.pop("BLENDERMINE_WORLD_FILE", "")
_linked = os.environ.pop("BLENDERMINE_LINKED", "")
_saved_revision = None  # of the world copy
_file_revision = None   # of the file that is open, once Blender has settled after loading it
_own_save = False      # the file being written is our copy, not a save of the user
_settling = True       # a file has just been loaded, and Blender is still working on it
_told = None           # whether Minecraft knows that something is not saved in the world


def _same(a, b):
    return bool(a) and bool(b) and os.path.normcase(os.path.abspath(a)) == os.path.normcase(os.path.abspath(b))


def _recovery_file():
    """What was not saved yet, for when Blender or Minecraft is cut short. Gone as soon as it is saved, or given up."""
    return os.path.join(os.path.dirname(_world_file), "scene.unsaved.blend") if _world_file else ""


def _ours(path):
    return _same(path, _world_file) or _same(path, _recovery_file())


def in_world():
    """Nothing but the world holds this scene: Ctrl+S is for the world."""
    return bool(_world_file) and (not bpy.data.filepath or _ours(bpy.data.filepath))


def linked_project():
    """The project outside of the world this scene comes from, if any."""
    path = bpy.data.filepath
    return path if path and not _ours(path) else _linked


def unsaved_in_world():
    from . import together
    return not together.guest() and bool(_world_file) and _saved_revision != sync.state.revision


def tell_unsaved():
    """Minecraft asks the player before it leaves something that is not saved."""
    global _told
    if _settling and _same(bpy.data.filepath, _world_file):
        return
    value = unsaved_in_world()
    if value != _told and link.connected():
        _told = value
        link.send({"type": "unsaved", "value": value})


def _watch():
    tell_unsaved()
    return 0.2


def _remove_recovery():
    path = _recovery_file()
    if path and os.path.exists(path) and not _same(path, bpy.data.filepath):
        os.remove(path)


@contextlib.contextmanager
def _without_preview():
    """Blender puts a small picture in every file it writes. With a viewport in Rendered mode, it renders the scene for it,
    which may take a minute: the files of the world, that nobody browses, do without."""
    preferences = bpy.context.preferences
    kept, dirty = preferences.filepaths.file_preview_type, preferences.is_dirty
    preferences.filepaths.file_preview_type = 'NONE'
    try:
        yield
    finally:
        preferences.filepaths.file_preview_type = kept
        preferences.is_dirty = dirty


def save_recovery():
    global _own_save
    _own_save = True
    try:
        with window_context(), _without_preview():
            bpy.ops.wm.save_as_mainfile(filepath=_recovery_file(), check_existing=False, compress=True, copy=True)
    except RuntimeError as error:
        link.log("No recovery file: %s" % error)
    finally:
        _own_save = False


def _unsaved():
    return bpy.data.is_dirty or (_file_revision is not None and _file_revision != sync.state.revision)


def _settled():
    """The file just loaded is as it was saved, if nobody has touched it yet."""
    global _file_revision, _saved_revision, _settling
    _settling = False
    _file_revision = sync.state.revision
    if bpy.data.filepath and _same(bpy.data.filepath, _world_file) and not bpy.data.is_dirty:
        _saved_revision = sync.state.revision
    tell_unsaved()


def window_context():
    return bpy.context.temp_override(window=bpy.data.window_managers[0].windows[0])


def save_world_copy():
    """Write the world's copy. Returns an error text, or None."""
    global _saved_revision, _own_save
    if not _world_file:
        return "no world file"
    os.makedirs(os.path.dirname(_world_file), exist_ok=True)
    # the user's own project: do not touch it, do not switch to the copy
    external = bool(bpy.data.filepath) and not _ours(bpy.data.filepath)
    _own_save = True
    try:
        with window_context(), _without_preview():
            bpy.ops.wm.save_as_mainfile(filepath=_world_file, check_existing=False, compress=True, copy=external)
    except RuntimeError as error:
        return str(error)
    finally:
        _own_save = False
    _saved_revision = sync.state.revision
    _remove_recovery()
    return None


def stop_playback():
    """Nobody looks at the timeline any more."""
    for window in bpy.data.window_managers[0].windows:
        if window.screen.is_animation_playing:
            with bpy.context.temp_override(window=window, screen=window.screen):
                bpy.ops.screen.animation_cancel(restore_frame=False)


def save_for_minecraft(request=0, reason="", bake_animation=True, write=True):
    """The world's copy, the live scene and the baked animation: all Minecraft needs to go on without Blender.
    Without `write`, only what is seen: the player does not want to save."""
    from . import together
    if together.guest():  # the scene is saved by the Blender of who opened it first
        if write:
            together.ask_save()
        return
    started = time.perf_counter()
    error = None
    changed = _saved_revision != sync.state.revision or not os.path.exists(_world_file)
    game.restore_frame()
    displace.finish()
    if reason == "close":
        stop_playback()
    sync.flush()
    scene, view_layer = extract.scene_of_window()
    if scene is not None:
        physics.send_pieces(scene, view_layer.depsgraph)
        if sync.state.dirty:
            sync.flush()
    if bake_animation:
        bake.bake()
        sync.state.dirty = True
        sync.flush()  # what the bake found (actions of creatures, the Sun lamp, cameras) goes with this save
    if changed and write:
        error = save_world_copy()
    linked = linked_project()
    link.send({
        "type": "saved",
        "request": request,
        "reason": reason,
        "error": error or "",
        "changed": changed,
        "written": write,
        "linked": linked,
        # the world copy is ahead of the linked project: it must be the one opened next time
        "ahead": bool(linked) and (_same(bpy.data.filepath, _world_file) or _unsaved()),
        "seconds": round(time.perf_counter() - started, 3),
    })
    tell_unsaved()


def write_back():
    """Write the scene over the project it was opened from."""
    target = linked_project()
    if target:
        with window_context():
            bpy.ops.wm.save_as_mainfile(filepath=target, check_existing=False)
    return target


@link.on("save")
def _save(message, _blob):
    save_for_minecraft(message.get("request", 0), message.get("reason", ""), message.get("bake", True))


@link.on("show")
def _show(message, _blob):
    save_for_minecraft(message.get("request", 0), message.get("reason", ""), message.get("bake", True), write=False)


@link.on("hidden")
def _hidden(_message, _blob):
    stop_playback()


@link.on("autosave")
def _autosave(_message, _blob):
    if unsaved_in_world():
        save_recovery()


@link.on("discard")
def _discard(_message, _blob):
    """The player gave up what is not saved."""
    global _saved_revision
    _remove_recovery()
    _saved_revision = sync.state.revision


@link.on("write_back")
def _write_back(_message, _blob):
    link.send({"type": "written_back", "path": write_back()})


@link.on("quit")
def _quit(message, _blob):
    if message.get("save", True):
        save_for_minecraft(message.get("request", 0), "quit")
    link.drain(20)
    _leave()


@link.on("lost")
def _lost(_message, _blob):
    """Minecraft crashed or was killed: keep the work, then leave."""
    if unsaved_in_world():
        link.log("Minecraft is gone, saving")
        save_recovery()
    _leave()


def _leave():
    from . import light
    light.leave()
    with window_context():
        bpy.ops.wm.quit_blender()


@link.on("open_project")
def _open_project(message, _blob):
    """Like File > Open: the scene of the world becomes this project."""
    with window_context():
        bpy.ops.wm.open_mainfile(filepath=message["path"])


@link.on("open")
def _open(message, _blob):
    global _world_file, _linked
    _world_file = message["world_file"]
    _linked = message.get("linked", "")
    path = message.get("path", "")
    with window_context():
        if path:
            if message.get("scripts", True):
                bpy.ops.wm.open_mainfile(filepath=path)
            else:
                bpy.ops.wm.open_mainfile(filepath=path, use_scripts=False)
        else:
            bpy.ops.wm.read_homefile()


def send_file_info():
    """Tell Minecraft which file is open, and if another version of Blender wrote it."""
    version, ours = tuple(bpy.data.version), tuple(bpy.app.version)
    path = bpy.data.filepath
    relation = "same"
    if path and version[:2] != ours[:2]:
        relation = "newer" if version[:2] > ours[:2] else "older"
    link.send({
        "type": "file",
        "path": path,
        "world": _same(path, _world_file),
        "version": list(version),
        "blender": list(ours),
        "relation": relation,
    })


@persistent
def _loaded(*_):
    global _saved_revision, _file_revision, _told, _settling
    _settling = True
    _saved_revision = _file_revision = _told = None
    bpy.app.timers.register(_settled, first_interval=1.5)
    send_file_info()


@persistent
def _file_saved(path, *_):
    """Ctrl+S, or the save offered when leaving: the world follows."""
    global _file_revision, _saved_revision
    if _same(path, bpy.data.filepath):
        _file_revision = sync.state.revision
    if _own_save or not link.connected():
        return
    if _same(path, _world_file):
        _saved_revision = sync.state.revision
    try:
        save_for_minecraft(reason="file")
        link.drain(5)  # Blender may be about to quit
    except Exception as error:
        link.log("Could not save in the world: %s" % error)


@persistent
def _load_failed(path, *_):
    link.send({"type": "notice", "level": "warning", "key": "load_failed", "name": str(path)})


def register():
    bpy.app.handlers.save_post.append(_file_saved)
    bpy.app.timers.register(_settled, first_interval=1.5)
    bpy.app.timers.register(_watch, first_interval=0.2, persistent=True)
    bpy.app.handlers.load_post.append(_loaded)
    bpy.app.handlers.load_post_fail.append(_load_failed)
    sync.after_flush.append(tell_unsaved)
    link.when_connected(send_file_info)


def unregister():
    for group, handler in ((bpy.app.handlers.load_post, _loaded), (bpy.app.handlers.save_post, _file_saved),
                           (bpy.app.handlers.load_post_fail, _load_failed)):
        if handler in group:
            group.remove(handler)
    if bpy.app.timers.is_registered(_watch):
        bpy.app.timers.unregister(_watch)
