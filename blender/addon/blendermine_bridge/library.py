# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Every block, item and creature of the game in Blender's Asset Browser: drag one into the scene. The game sends them once
(Library.java), with the textures of its resource packs; another Blender, in the background, writes them as an asset
library (blendermine_library.py), which is added to the preferences under the name "Minecraft"."""
import json
import os
import subprocess
import sys

import bpy

from . import link

NAME = "Minecraft"
_state = {"request": 0, "folder": None, "process": None}


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def folder():
    return os.path.join(os.path.expanduser("~"), ".blendermine", "assets")


def _report(text):
    print("Blenmine:", text)
    link.send({"type": "notice", "level": "info", "key": "text", "name": text})


def _save(name, message, blob):
    work = _state["folder"]
    if work is None:
        return
    with open(os.path.join(work, name + ".json"), "w", encoding="utf-8") as out:
        json.dump(message, out)
    with open(os.path.join(work, name + ".bin"), "wb") as out:
        out.write(blob)


@link.on("mc_library")
def _assets(message, blob):
    if message.get("request") == _state["request"]:
        _save("assets", message, blob)


def library_rig(message, blob):
    """A creature of the library (rigs.py gives it here)."""
    if message.get("request") == _state["request"]:
        _save("creature_" + message.get("name", "creature"), message, blob)


@link.on("mc_library_done")
def _done(message, _blob):
    if message.get("request") != _state["request"] or _state["folder"] is None:
        return
    script = os.path.join(os.path.dirname(os.path.dirname(__file__)), "blendermine_library.py")
    os.makedirs(folder(), exist_ok=True)
    out = os.path.join(folder(), NAME + ".blend")
    environment = dict(os.environ)
    environment.pop("BLENDERMINE_SESSION", None)
    _state["process"] = subprocess.Popen([bpy.app.binary_path, "-b", "--factory-startup", "--python", script, "--", _state["folder"], out],
                                         env=environment, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    _state["counts"] = (message.get("blocks", 0), message.get("items", 0), message.get("creatures", 0))
    _report(tr("Bibliothèque Minecraft : %d blocs, %d objets, %d créatures, en cours d'écriture…",
               "Minecraft library: %d blocks, %d items, %d creatures, being written…") % _state["counts"])
    bpy.app.timers.register(_wait, first_interval=1.0)


def _wait():
    process = _state["process"]
    if process is None:
        return None
    if process.poll() is None:
        return 1.0
    output = process.stdout.read().decode("utf-8", "replace") if process.stdout else ""
    _state["process"] = None
    if process.returncode != 0 or "LIBRARY WRITTEN" not in output:
        print(output[-4000:])
        _report(tr("La bibliothèque Minecraft n'a pas pu être écrite.", "The Minecraft library could not be written."))
        return None
    register_library()
    _report(tr("Bibliothèque « Minecraft » prête dans l'Asset Browser : %d blocs, %d objets, %d créatures.",
               "Library \"Minecraft\" ready in the Asset Browser: %d blocks, %d items, %d creatures.") % _state["counts"])
    return None


def register_library():
    libraries = bpy.context.preferences.filepaths.asset_libraries
    known = next((library for library in libraries if library.name == NAME or os.path.normcase(library.path) == os.path.normcase(folder())), None)
    if known is None:
        known = libraries.new(name=NAME, directory=folder())
    known.path = folder()
    for area in (a for w in bpy.data.window_managers[0].windows for a in w.screen.areas):
        if area.type == 'FILE_BROWSER':
            area.tag_redraw()


class BLENDERMINE_OT_library(bpy.types.Operator):
    bl_idname = "blendermine.library"
    bl_label = "Minecraft Library in the Asset Browser"
    bl_description = "Every block, item and creature of the game (with its resource packs), to drag from the Asset Browser into the scene"

    def execute(self, _context):
        import tempfile
        _state["request"] += 1
        _state["folder"] = tempfile.mkdtemp(prefix="blendermine_library_")
        link.send({"type": "mc_library_get", "request": _state["request"]})
        self.report({'INFO'}, tr("Le jeu envoie ses blocs, objets et créatures…", "The game sends its blocks, items and creatures…"))
        return {'FINISHED'}


def _english_catalogs():
    """The library written by 0.12.1 or before has its catalogs in French: only their names change, not what is in them."""
    path = os.path.join(folder(), "blender_assets.cats.txt")
    try:
        with open(path, encoding="utf-8", newline="") as cats:
            before = cats.read()
        after = before
        for french, english in (("Blocs", "Blocks"), ("Objets", "Items"), ("Créatures", "Creatures")):
            after = after.replace(":Minecraft/%s:Minecraft-%s" % (french, french), ":Minecraft/%s:Minecraft-%s" % (english, english))
        if after != before:
            with open(path, "w", encoding="utf-8", newline="") as cats:
                cats.write(after)
    except (OSError, UnicodeDecodeError):
        pass  # no library, or not readable: it is written in English next time


def _menu(self, _context):
    self.layout.operator("blendermine.library", icon='ASSET_MANAGER', text=tr("Bibliothèque Minecraft (Asset Browser)", "Minecraft Library (Asset Browser)"))


def register():
    bpy.utils.register_class(BLENDERMINE_OT_library)
    _english_catalogs()
    from . import ui
    ui.BLENDERMINE_MT_menu.append(_menu)


def unregister():
    from . import ui
    ui.BLENDERMINE_MT_menu.remove(_menu)
    bpy.utils.unregister_class(BLENDERMINE_OT_library)
