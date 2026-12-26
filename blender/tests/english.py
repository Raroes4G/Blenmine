# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Blenmine speaks English unless Blender is set to French. Run it once for each language, in the background:

    blendermine-blender.exe -b --factory-startup --python blender/tests/english.py -- en_US
    blendermine-blender.exe -b --factory-startup --python blender/tests/english.py -- fr_FR

Looks at every name, label and description that the add-on registers, and at the scripts it writes."""
import os
import re
import sys

import bpy

language = sys.argv[sys.argv.index("--") + 1]
bpy.context.preferences.use_preferences_save = False
bpy.context.preferences.view.language = language
sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "addon"))
before = set(dir(bpy.types))
import blendermine_bridge  # noqa: E402

blendermine_bridge.register()
from blendermine_bridge import scripts, water  # noqa: E402

FRENCH = re.compile(r"[àâçèéêëîïôùûœÀÂÇÈÉÊËÎÏÔÙÛŒ«»]|\w :|\b(le|la|les|un|une|des|du|et|est|pour|dans|avec|sur|qui|eau|monde|objets?|blocs?|joueurs?|"
                    r"vagues|jeu|sans|aucune?|depuis|vers|nouveau|nouvelle|poser|jouer|roule|siege|curseurs|arme|outil|soleil|portail)\b", re.I)
texts = []
for name in sorted(set(dir(bpy.types))):
    cls = getattr(bpy.types, name)
    if name not in before or "blendermine" in name.lower() or name.startswith("BMLogic"):
        texts += [(name, getattr(cls, "bl_label", "")), (name, getattr(cls, "bl_description", "") or "")]
    rna = getattr(cls, "bl_rna", None)
    for prop in (rna.properties if rna is not None else ()):
        if name in before and "blendermine" not in prop.identifier:
            continue
        texts += [(name + "." + prop.identifier, prop.name), (name + "." + prop.identifier, prop.description)]
        if prop.type == 'ENUM':
            for item in prop.enum_items_static:
                texts += [(name + "." + prop.identifier, item.name), (name + "." + prop.identifier, item.description)]
for kind, names in scripts.TEMPLATES.items():
    bpy.ops.mesh.primitive_cube_add()
    text = scripts.create(bpy.context.object, kind, language.startswith("fr"))
    compile(text.as_string(), text.name, "exec")
    texts += [("script " + kind, text.name), ("script " + kind, text.as_string())]
    if language.startswith("fr") and kind != 'EMPTY' and re.search(r"# .*\b(the|when|player|click|per second)\b", text.as_string()):
        print("ENGLISH LEFT", kind)
texts += [("preset " + key, water.tr(*preset[0])) for key, preset in water.PRESETS.items()]
found = [(where, text) for where, text in texts if text and FRENCH.search(text)]
print("LANGUAGE", bpy.app.translations.locale, "texts", len(texts), "in French", len(found))
if language.startswith("fr"):
    for where, text in found:
        if where.startswith(("BLENDERMINE_PT", "WORLD_PT")):
            print("  ", where, "|", text)
else:
    for where, text in found:
        print("  FRENCH", where, "|", text[:120])
    print("ENGLISH", "FAILED" if found else "PASSED")
