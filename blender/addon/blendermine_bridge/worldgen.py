# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""A scene that appears by itself in the new parts of the Minecraft world, as villages and temples do (extra "worldgen")."""
import bpy

from . import extras, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


BIOMES = (
    ('ANY', "Anywhere", ""), ('#minecraft:is_forest', "Forests", ""), ('minecraft:plains', "Plains", ""), ('minecraft:desert', "Desert", ""), ('#minecraft:is_mountain', "Mountains", ""),
    ('#minecraft:is_ocean', "Oceans", ""), ('#minecraft:is_beach', "Beaches", ""), ('#minecraft:is_taiga', "Taiga", ""), ('#minecraft:is_jungle', "Jungles", ""),
    ('#minecraft:is_savanna', "Savanna", ""), ('minecraft:snowy_plains', "Snowy Plains", ""), ('minecraft:swamp', "Swamps", ""), ('OTHER', "Others", "Names of biomes, or tags with #, separated by commas"))


class BlenderMineWorldGen(bpy.types.PropertyGroup):
    on: bpy.props.BoolProperty(name="World Generation", default=False, update=_changed, description="Others like this scene appear by themselves in the parts of the world that nobody has seen yet")
    spacing: bpy.props.IntProperty(name="Spacing", default=24, min=2, max=512, update=_changed, description="In chunks: at the most one in each square of this size. Villages: 34")
    chance: bpy.props.FloatProperty(name="Chance", default=1.0, min=0.01, max=1.0, subtype='FACTOR', update=_changed, description="Of finding one in such a square, if its biome suits")
    dimension: bpy.props.EnumProperty(name="Dimension", default='minecraft:overworld', update=_changed, items=(
        ('minecraft:overworld', "Overworld", ""), ('minecraft:the_nether', "Nether", ""), ('minecraft:the_end', "End", "")))
    biome: bpy.props.EnumProperty(name="Biome", default='ANY', items=BIOMES, update=_changed)
    biomes: bpy.props.StringProperty(name="Biomes", default="", update=_changed, description="minecraft:forest, #minecraft:is_hill...")
    where: bpy.props.EnumProperty(name="Where", default='SURFACE', update=_changed, items=(
        ('SURFACE', "On the Ground", "On dry ground that is flat enough"), ('WATER', "On the Water", "Its floor is the surface of the sea"), ('FLOOR', "Under the Sea", "On the bottom"),
        ('UNDERGROUND', "Under the Ground", "Between two heights, on the floor of a cave if there is one"), ('SKY', "In the Sky", "So many blocks over the ground")))
    low: bpy.props.IntProperty(name="From", default=0, min=-64, max=320, update=_changed)
    high: bpy.props.IntProperty(name="To", default=40, min=-64, max=320, update=_changed)
    offset: bpy.props.IntProperty(name="Higher By", default=0, min=-64, max=64, update=_changed, description="In blocks; below 0, it is partly buried")
    slope: bpy.props.IntProperty(name="Slope", default=3, min=0, max=32, update=_changed, description="The most blocks between the highest and the lowest ground around it")
    turn: bpy.props.BoolProperty(name="Turned at Random", default=True, update=_changed)
    blocks: bpy.props.BoolProperty(name="As Blocks", default=False, update=_changed, description="Made of blocks of Minecraft, as with /blenmine blocks, instead of objects of Blender")
    clear: bpy.props.BoolProperty(name="Make Room", default=True, update=_changed, description="What is where it stands goes: earth, trees")
    foundation: bpy.props.BoolProperty(name="Fill Under It", default=True, update=_changed, description="The ground comes up to it")


@extras.producer("worldgen")
def _worldgen(scene, _depsgraph):
    how = scene.blendermine_worldgen
    if not how.on:
        return None
    biomes = [b.strip() for b in how.biomes.split(",") if b.strip()] if how.biome == 'OTHER' else [] if how.biome == 'ANY' else [how.biome]
    return {"spacing": how.spacing, "chance": round(how.chance, 4), "dimension": how.dimension, "biomes": biomes, "where": how.where, "low": how.low, "high": max(how.low, how.high),
            "offset": how.offset, "slope": how.slope, "turn": how.turn, "blocks": how.blocks, "clear": how.clear, "foundation": how.foundation and how.where in {'SURFACE', 'FLOOR'}}


class BLENDERMINE_PT_worldgen(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_worldgen"
    bl_label = "Minecraft: World Generation"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "scene"
    bl_options = {'DEFAULT_CLOSED'}

    def draw_header(self, context):
        self.layout.prop(context.scene.blendermine_worldgen, "on", text="")

    def draw(self, context):
        layout, how = self.layout, context.scene.blendermine_worldgen
        layout.use_property_split = True
        layout.active = how.on
        layout.prop(how, "spacing", text=tr("Une au plus tous les (chunks)", "At Most One Every (Chunks)"))
        layout.prop(how, "chance", text=tr("Chance", "Chance"))
        layout.prop(how, "dimension", text=tr("Dimension", "Dimension"))
        layout.prop(how, "biome", text=tr("Biome", "Biome"))
        if how.biome == 'OTHER':
            layout.prop(how, "biomes", text=tr("Noms", "Names"))
        layout.prop(how, "where", text=tr("Où", "Where"))
        if how.where in {'UNDERGROUND', 'SKY'}:
            row = layout.row(align=True)
            row.prop(how, "low", text=tr("Hauteur, de", "Height, From") if how.where == 'UNDERGROUND' else tr("Au-dessus du sol, de", "Over the Ground, From"))
            row.prop(how, "high", text=tr("à", "To"))
        elif how.where == 'SURFACE':
            layout.prop(how, "slope", text=tr("Pente la plus forte (blocs)", "Steepest Slope (Blocks)"))
        layout.prop(how, "offset", text=tr("Plus haut de", "Higher By"))
        layout.prop(how, "turn", text=tr("Tournée au hasard", "Turned at Random"))
        layout.prop(how, "clear", text=tr("Faire la place", "Make Room"))
        if how.where in {'SURFACE', 'FLOOR'}:
            layout.prop(how, "foundation", text=tr("Combler dessous", "Fill Under It"))
        layout.prop(how, "blocks", text=tr("En blocs de Minecraft", "As Blocks of Minecraft"))
        layout.label(text=tr("Dans les endroits jamais visités, une fois sauvegardée", "In places never visited, once it is saved"), icon='INFO')
        layout.label(text=tr("Essayer : /blenmine generate, locate", "To try: /blenmine generate, locate"), icon='CONSOLE')


def register():
    BLENDERMINE_PT_worldgen.bl_label = tr("Minecraft : génération du monde", "Minecraft: World Generation")
    bpy.utils.register_class(BlenderMineWorldGen)
    bpy.utils.register_class(BLENDERMINE_PT_worldgen)
    bpy.types.Scene.blendermine_worldgen = bpy.props.PointerProperty(type=BlenderMineWorldGen)


def unregister():
    del bpy.types.Scene.blendermine_worldgen
    bpy.utils.unregister_class(BLENDERMINE_PT_worldgen)
    bpy.utils.unregister_class(BlenderMineWorldGen)
