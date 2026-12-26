# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Run by a second Blender, without a window: `blender --background project.blend --python blendermine_share.py -- folder`.

Writes in the folder a copy of the project that needs nothing else: textures, sounds, fonts and libraries are packed in
it, and what a .blend cannot hold (films, image sequences, volumes, caches) goes next to it, in `files`."""
import json
import os
import re
import shutil
import sys

import bpy

OUT = sys.argv[sys.argv.index("--") + 1]
FILES = os.path.join(OUT, "files")
missing = []
copied = {}  # where it was -> its name in the folder


def find(path, library=None):
    """Where the file is, or None, and then it is missed."""
    if not path:
        return None
    full = os.path.normpath(bpy.path.abspath(path, library=library))
    if os.path.isfile(full):
        return full
    missing.append(bpy.path.basename(path) or path)
    return None


def put(full):
    """The file goes next to the project; returns its path from there."""
    key = os.path.normcase(full)
    if key not in copied:
        base, extension = os.path.splitext(re.sub(r'[\\/:*?"<>|]', "_", os.path.basename(full)))
        taken = {name.lower() for name in copied.values()}
        name, n = base + extension, 2
        while name.lower() in taken:
            name, n = "%s_%d%s" % (base, n, extension), n + 1
        os.makedirs(FILES, exist_ok=True)
        shutil.copyfile(full, os.path.join(FILES, name))
        copied[key] = name
    return "//files/" + copied[key]


def put_sequence(full):
    """All the images that are numbered like this one."""
    folder, name = os.path.split(full)
    match = re.match(r"(.*?)(\d+)(\D*)$", name)
    if match is not None:
        same = re.compile(re.escape(match.group(1)) + r"\d+" + re.escape(match.group(3)) + "$", re.IGNORECASE)
        for other in sorted(os.listdir(folder)):
            if same.match(other):
                put(os.path.join(folder, other))
    return put(full)


def attempt(what, item):
    try:
        what(item)
    except Exception as error:
        print("Blenmine share: %s: %s" % (item.name, error))
        missing.append(item.name)


def pack_image(image):
    if image.source in {'GENERATED', 'VIEWER'} and not image.filepath:
        if image.is_dirty and not image.packed_files:
            image.pack()
        return
    if not image.packed_files:
        if image.source != 'TILED':
            full = find(image.filepath)
            if full is None:
                image.filepath_raw = "//" + bpy.path.basename(image.filepath)
                return
            if image.source in {'MOVIE', 'SEQUENCE'}:
                image.filepath = put(full) if image.source == 'MOVIE' else put_sequence(full)
                return
        image.pack()
    # where it was on this computer is nobody's business, for those that are missing either
    image.filepath_raw = "//textures/" + bpy.path.basename(image.filepath)
    for packed in image.packed_files:
        packed.filepath = "//textures/" + bpy.path.basename(packed.filepath)


def pack_sound(sound):
    if sound.packed_file is None:
        if find(sound.filepath) is None:
            sound.filepath = "//" + bpy.path.basename(sound.filepath)
            return
        sound.pack()
    sound.filepath = "//sounds/" + bpy.path.basename(sound.filepath)


def pack_font(font):
    if font.packed_file is None and find(font.filepath) is not None:
        font.pack()


def beside(item):
    full = find(item.filepath)
    item.filepath = put(full) if full is not None else "//" + bpy.path.basename(item.filepath)


def pack_strip(strip):
    if strip.type == 'MOVIE':
        beside(strip)
    elif strip.type == 'IMAGE':
        found = [find(os.path.join(strip.directory, element.filename)) for element in strip.elements]
        if all(found):
            names = [put(full)[len("//files/"):] for full in found]
            strip.directory = "//files/"
            for element, name in zip(strip.elements, names):
                element.filename = name


def main():
    # from now on, the relative paths are those of the copy
    bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, "scene.blend"), compress=True, relative_remap=True)
    if bpy.data.libraries:
        for library in bpy.data.libraries:
            if library.packed_file is None:
                find(library.filepath)
        try:
            bpy.ops.file.pack_libraries()
        except RuntimeError as error:
            print("Blenmine share: libraries: %s" % error)
    for group, what in ((bpy.data.images, pack_image), (bpy.data.sounds, pack_sound), (bpy.data.movieclips, beside),
                        (bpy.data.volumes, beside), (bpy.data.cache_files, beside)):
        for item in group:
            if item.library is None:
                attempt(what, item)
    for font in bpy.data.fonts:
        if font.library is None and font.filepath != "<builtin>":
            attempt(pack_font, font)
    for scene in bpy.data.scenes:
        if scene.sequence_editor is not None:
            for strip in scene.sequence_editor.strips_all:
                attempt(pack_strip, strip)
        if not scene.render.filepath.startswith("//"):
            scene.render.filepath = "//"
    for text in bpy.data.texts:
        if text.filepath and text.library is None:
            text.filepath = ""
    bpy.ops.wm.save_mainfile(compress=True)
    with open(os.path.join(OUT, "report.json"), "w", encoding="utf-8") as file:
        json.dump({"missing": sorted(set(missing)), "blender": list(bpy.app.version)}, file)


main()
