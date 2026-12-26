# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Objects that break the blocks of the Minecraft world (extra "wreckers"): a wrecking ball, a meteorite, a drill, a bulldozer.
An active Rigid Body spends its energy on them; what an animation or a script moves breaks all that is not too hard for it."""
import bpy

from . import extract, extras, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


class BlenderMineWreck(bpy.types.PropertyGroup):
    on: bpy.props.BoolProperty(name="Breaks Blocks", default=False, update=_changed, description="This object breaks the blocks of the Minecraft world that it hits")
    force: bpy.props.FloatProperty(name="Force", default=1.0, min=0.01, soft_max=20.0, max=1000.0, update=_changed,
                                   description="Of a Rigid Body: at 1, half its mass times its speed squared is what it can break: about 5000 joules for a block of stone")
    hard: bpy.props.FloatProperty(name="Hardest Block", default=5.0, min=0.1, max=100.0, update=_changed,
                                  description="As the game counts: earth 0.5, stone 1.5, planks 2, iron 5, obsidian 50. Bedrock never breaks")
    rubble: bpy.props.BoolProperty(name="Rubble", default=True, update=_changed, description="Some of the blocks fly away, and fall again farther")
    drops: bpy.props.BoolProperty(name="Items", default=False, update=_changed, description="The blocks leave what one gets when mining them")
    mends: bpy.props.FloatProperty(name="Back After", default=0.0, min=0.0, soft_max=600.0, update=_changed, description="Seconds after which the blocks are there again; 0 for never")
    boom: bpy.props.FloatProperty(name="Explodes", default=0.0, min=0.0, max=20.0, update=_changed, description="Of a Rigid Body: the strength of its explosion when it lands (TNT is 4), after which it is gone; 0 for none")


@extras.producer("wreckers")
def _wreckers(scene, _depsgraph):
    objects = []
    for obj in scene.objects:
        how = obj.blendermine_wreck
        if not how.on or not obj.visible_get() or not extract.has_geometry(obj) and not obj.children:
            continue
        keys = [one.name_full for one in (obj, *obj.children_recursive) if extract.has_geometry(one)]
        objects.append({"name": obj.name_full, "keys": keys, "force": round(how.force, 4), "hard": round(how.hard, 3), "rubble": how.rubble, "drops": how.drops,
                        "mends": round(how.mends, 2), "boom": round(how.boom, 2)})
    return {"objects": objects} if objects else None


def draw(layout, context):
    """In the Physics tab."""
    obj, how = context.object, context.object.blendermine_wreck
    box = layout.box()
    box.prop(how, "on", text=tr("Casse les blocs de Minecraft", "Breaks the Blocks of Minecraft"))
    if not how.on:
        return
    column = box.column()
    column.use_property_split = True
    body = obj.rigid_body is not None and obj.rigid_body.type == 'ACTIVE'
    if body:
        column.prop(how, "force", text=tr("Force", "Force"))
    column.prop(how, "hard", text=tr("Bloc le plus dur", "Hardest Block"))
    column.prop(how, "rubble", text=tr("Gravats qui volent", "Flying Rubble"))
    column.prop(how, "drops", text=tr("Laisse les objets", "Leaves Items"))
    column.prop(how, "mends", text=tr("Blocs remis après (s)", "Blocks Back After (s)"))
    if body:
        column.prop(how, "boom", text=tr("Explose à l'impact", "Explodes When It Lands"))
        box.label(text=tr("Plus il est lourd et rapide, plus il casse", "The heavier and faster, the more it breaks"), icon='INFO')
    else:
        box.label(text=tr("Déplacé par son animation ou son script", "Moved by its animation or its script"), icon='INFO')


def register():
    bpy.utils.register_class(BlenderMineWreck)
    bpy.types.Object.blendermine_wreck = bpy.props.PointerProperty(type=BlenderMineWreck)


def unregister():
    del bpy.types.Object.blendermine_wreck
    bpy.utils.unregister_class(BlenderMineWreck)
