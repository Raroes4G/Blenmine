# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""A menu in Blender's own menu bar, for what only exists because Minecraft is around."""
import os

import bpy

from . import scripts, bake, engine, link, physics, project, ropes, sync, terrain, textures, tight, wreck


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


class BLENDERMINE_OT_back(bpy.types.Operator):
    bl_idname = "blendermine.back"
    bl_label = "Back to Minecraft"
    bl_description = "Hide Blender and go back to the game. The scene stays in the world"

    def execute(self, _context):
        link.send({"type": "close_ui"})
        return {'FINISHED'}


class BLENDERMINE_OT_save(bpy.types.Operator):
    bl_idname = "blendermine.save"
    bl_label = "Save in the World"
    bl_description = "Save the scene and its baked animation in the Minecraft world"

    def execute(self, _context):
        project.save_for_minecraft(reason="menu")
        if project.unsaved_in_world():
            self.report({'ERROR'}, tr("La scène n'a pas pu être sauvegardée", "The scene could not be saved"))
            return {'CANCELLED'}
        self.report({'INFO'}, tr("Scène sauvegardée dans le monde", "Scene saved in the world"))
        return {'FINISHED'}


class BLENDERMINE_OT_save_file(bpy.types.Operator):
    """Ctrl+S: a scene made here has no other file than the one of the world."""
    bl_idname = "blendermine.save_file"
    bl_label = "Save"
    bl_description = "Save in the Minecraft world, or in the project this scene was opened from"

    def execute(self, _context):
        if project.in_world():
            return bpy.ops.blendermine.save()
        return bpy.ops.wm.save_mainfile('INVOKE_DEFAULT')


class BLENDERMINE_OT_new_scene(bpy.types.Operator):
    bl_idname = "blendermine.new_scene"
    bl_label = "New Scene Here"
    bl_description = "Add another scene to the Minecraft world, in front of the player, and open it"

    def execute(self, _context):
        link.send({"type": "new_scene"})
        return {'FINISHED'}


class BLENDERMINE_OT_open_scene(bpy.types.Operator):
    bl_idname = "blendermine.open_scene"
    bl_label = "Open This Scene"
    bl_description = "Edit another scene of the Minecraft world"
    bl_options = {'INTERNAL'}

    scene: bpy.props.StringProperty()

    def execute(self, _context):
        link.send({"type": "open_scene", "id": self.scene})
        return {'FINISHED'}


_scenes = []


@link.on("mc_scenes")
def _list(message, _blob):
    _scenes[:] = message["items"]


class BLENDERMINE_MT_scenes(bpy.types.Menu):
    bl_idname = "BLENDERMINE_MT_scenes"
    bl_label = "Scenes of the World"

    def draw(self, _context):
        layout = self.layout
        layout.operator("blendermine.new_scene", text=tr("Nouvelle scène ici", "New Scene Here"), icon='ADD')
        layout.separator()
        for item in _scenes:
            row = layout.row()
            row.enabled = not item["current"]
            row.operator("blendermine.open_scene", text=item["name"],
                         icon='RADIOBUT_ON' if item["current"] else 'RADIOBUT_OFF').scene = item["id"]


_versions = []


@link.on("mc_versions")
def _list_versions(message, _blob):
    _versions[:] = message["items"]


def _date(version):
    """2026-12-19_14-05-33 as people write it."""
    day, hour = version.rstrip("u").split("_")
    return "/".join(reversed(day.split("-"))) + "  " + hour.replace("-", ":")


class BLENDERMINE_OT_restore(bpy.types.Operator):
    bl_idname = "blendermine.restore"
    bl_label = "Back to This Version"
    bl_description = "The scene is again as it was saved at that time. What is there now is kept in the list"
    bl_options = {'INTERNAL'}

    version: bpy.props.StringProperty()

    def invoke(self, context, event):
        return context.window_manager.invoke_confirm(
            self, event, title=tr("Revenir à cette version ?", "Go back to this version?"), confirm_text=tr("Revenir", "Go Back"),
            message=_date(self.version) + ". " + tr("L'état actuel est sauvegardé et reste dans la liste.",
                                                    "What is there now is saved and stays in the list."))

    def execute(self, _context):
        link.send({"type": "restore_version", "version": self.version})
        return {'FINISHED'}


class BLENDERMINE_MT_versions(bpy.types.Menu):
    bl_idname = "BLENDERMINE_MT_versions"
    bl_label = "Versions of the Scene"

    def draw(self, _context):
        layout = self.layout
        if not _versions:
            layout.label(text=tr("Aucune pour l'instant : chaque sauvegarde en ajoute une", "None yet: each save adds one"))
        for version in _versions:
            text = _date(version)
            if version.endswith("u"):
                text += tr("  (pas sauvegardée, après un plantage)", "  (not saved, after a crash)")
            layout.operator("blendermine.restore", text=text, translate=False, icon='RECOVER_LAST').version = version


class BLENDERMINE_OT_share(bpy.types.Operator):
    bl_idname = "blendermine.share"
    bl_label = "Share in One File"
    bl_description = "Save the scene, then put it in one .blendermine file with its textures, sounds and scripts, to give to someone"

    def execute(self, _context):
        link.send({"type": "share_scene"})
        return {'FINISHED'}


class BLENDERMINE_OT_export_mod(bpy.types.Operator):
    bl_idname = "blendermine.export_mod"
    bl_label = "Export as a Mod"
    bl_description = "Save the scene, then make a mod (.jar) of it: an item that places it, for players and servers without Blender"

    def execute(self, _context):
        link.send({"type": "export_mod"})
        return {'FINISHED'}


class BLENDERMINE_OT_write_back(bpy.types.Operator):
    bl_idname = "blendermine.write_back"
    bl_label = "Write Back to the Original Project"
    bl_description = "Save the scene over the .blend file it was opened from"

    @classmethod
    def poll(cls, _context):
        return bool(project.linked_project())

    def invoke(self, context, event):
        return context.window_manager.invoke_confirm(self, event, message=project.linked_project())

    def execute(self, _context):
        self.report({'INFO'}, project.write_back() or "")
        return {'FINISHED'}


class BLENDERMINE_OT_bake(bpy.types.Operator):
    bl_idname = "blendermine.bake"
    bl_label = "Bake the Animation for Minecraft"
    bl_description = "Evaluate the timeline now, so that Minecraft can play it without Blender"

    def execute(self, _context):
        bake.bake(force=True)
        return {'FINISHED'}


class BLENDERMINE_OT_paint(bpy.types.Operator):
    bl_idname = "blendermine.paint"
    bl_label = "Procedural Colors to Textures"
    bl_description = "Paint the colors made by nodes (noise, bricks, mixes) in images, which Minecraft can show. Do it again after changing them"
    bl_options = {'REGISTER', 'UNDO'}

    size: bpy.props.EnumProperty(name="Size", default='512', items=[(s, s + " px", "") for s in ('128', '256', '512', '1024', '2048')])

    def execute(self, context):
        objects = textures.candidates(context.scene)
        if not objects:
            self.report({'INFO'}, tr("Aucune couleur procédurale dans cette scène", "No procedural color in this scene"))
            return {'CANCELLED'}
        done, failed = textures.paint(context, objects, int(self.size))
        if failed:
            self.report({'WARNING'}, tr("Pas converti : ", "Not converted: ") + ", ".join(failed[:5]))
        else:
            self.report({'INFO'}, tr("%d objets ont leurs couleurs dans Minecraft", "%d objects have their colors in Minecraft") % done)
        return {'FINISHED'}


class BLENDERMINE_PT_material(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_material"
    bl_label = "Minecraft"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "material"

    @classmethod
    def poll(cls, context):
        return context.object is not None and textures.needed(context.object.active_material)

    def draw(self, context):
        layout = self.layout
        layout.label(text=tr("Ces couleurs sont calculées par des nœuds", "These colors are made by nodes"), icon='INFO')
        layout.prop(context.scene, "blendermine_auto_paint", text=tr("Les convertir tout seul", "Convert Them by Themselves"))
        layout.operator("blendermine.paint", icon='TEXTURE', text=tr("Les convertir en textures pour Minecraft", "Convert Them to Textures for Minecraft"))
        if context.object.blendermine_texture is not None:
            layout.prop(context.object, "blendermine_texture", text="")


class BLENDERMINE_OT_mc_viewport(bpy.types.Operator):
    bl_idname = "blendermine.mc_viewport"
    bl_label = "MC Viewport"
    bl_description = "Turn the 3D viewport into an MC Viewport, with the Minecraft world in it, or back"

    def execute(self, context):
        area = context.area if context.area and context.area.type == 'VIEW_3D' else max(
            (a for a in context.window.screen.areas if a.type == 'VIEW_3D'), key=lambda a: a.width * a.height, default=None)
        if area is None:
            return {'CANCELLED'}
        area.ui_type = 'VIEW_3D' if area.ui_type == 'MC_VIEW_3D' else 'MC_VIEW_3D'
        return {'FINISHED'}


class BLENDERMINE_OT_player_view(bpy.types.Operator):
    bl_idname = "blendermine.player_view"
    bl_label = "View from the Player"
    bl_description = "Look at the MC Viewport from where the player is in the game"

    def execute(self, _context):
        link.send({"type": "want_view"})
        return {'FINISHED'}


class BLENDERMINE_OT_game(bpy.types.Operator):
    bl_idname = "blendermine.game"
    bl_label = "Render the Game with Blender"
    bl_description = "Minecraft shows its world as the render engine of this scene draws it, instead of its own rendering"

    def execute(self, _context):
        link.send({"type": "toggle_game"})
        return {'FINISHED'}


class BLENDERMINE_OT_solid(bpy.types.Operator):
    bl_idname = "blendermine.solid"
    bl_label = "Solid in Minecraft"
    bl_description = "Players and mobs stand on the selected objects and do not walk through them"
    bl_options = {'REGISTER', 'UNDO'}

    solid: bpy.props.BoolProperty(name="Solid", default=True)

    @classmethod
    def poll(cls, context):
        return bool(context.selected_objects)

    def execute(self, context):
        for obj in context.selected_objects:
            obj.blendermine_solid = self.solid
        return {'FINISHED'}


class BLENDERMINE_OT_script(bpy.types.Operator):
    bl_idname = "blendermine.script"
    bl_label = "New Minecraft Script"
    bl_description = "Give the active object a Python script that runs in the Minecraft world: vehicle, elevator, door..."
    bl_options = {'REGISTER', 'UNDO'}

    kind: bpy.props.EnumProperty(name="Kind", items=lambda _self, _context: _script_kinds())

    @classmethod
    def poll(cls, context):
        return context.object is not None

    def execute(self, context):
        text = scripts.create(context.object, self.kind, tr("fr", "en") == "fr")
        sync.state.dirty = True
        sync.state.revision += 1
        _show_text(context, text)
        return {'FINISHED'}


class BLENDERMINE_OT_edit_script(bpy.types.Operator):
    bl_idname = "blendermine.edit_script"
    bl_label = "Edit the Script"
    bl_description = "Show the Minecraft script of this object in the Text Editor"

    @classmethod
    def poll(cls, context):
        return context.object is not None and context.object.blendermine_script is not None

    def execute(self, context):
        _show_text(context, context.object.blendermine_script)
        return {'FINISHED'}


_kinds = []  # Blender needs the texts of a dynamic list to stay alive


def _script_kinds():
    if not _kinds:
        _kinds.extend((key, tr(names[0], names[1]), "") for key, names in scripts.TEMPLATES.items())
    return _kinds


def _show_text(context, text):
    """In the text editor that is there, or in the Scripting workspace."""
    window = context.window
    for _ in range(2):
        for area in window.screen.areas:
            if area.type == 'TEXT_EDITOR':
                area.spaces.active.text = text
                area.spaces.active.top = 0
                return
        workspace = bpy.data.workspaces.get("Scripting")
        if workspace is None:
            return
        window.workspace = workspace
        for screen in workspace.screens:
            for area in screen.areas:
                if area.type == 'TEXT_EDITOR':
                    area.spaces.active.text = text
                    area.spaces.active.top = 0
        return


class BLENDERMINE_MT_scripts(bpy.types.Menu):
    bl_idname = "BLENDERMINE_MT_scripts"
    bl_label = "New Minecraft Script"

    def draw(self, _context):
        for key, name, _ in _script_kinds():
            self.layout.operator("blendermine.script", text=name, translate=False).kind = key


class BLENDERMINE_PT_script(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_script"
    bl_label = "Minecraft"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "object"

    @classmethod
    def poll(cls, context):
        return context.object is not None

    def draw(self, context):
        layout = self.layout
        layout.label(text=tr("Script dans le monde (véhicule, porte...)", "Script in the World (vehicle, door...)"), icon='SCRIPT')
        row = layout.row(align=True)
        row.prop(context.object, "blendermine_script", text="")
        if context.object.blendermine_script is not None:
            row.operator("blendermine.edit_script", text="", icon='GREASEPENCIL')
        layout.menu("BLENDERMINE_MT_scripts", text=tr("Nouveau script", "New Script"), icon='ADD')
        row = layout.row(align=True)
        row.prop(context.object, "blendermine_logic", text=tr("Nœuds", "Nodes"), icon='NODETREE')
        row.operator("blendermine.logic_new", text="", icon='ADD').character = False
        row.operator("blendermine.logic_new", text="", icon='USER').character = True   # who talks, trades and gives a quest
        ropes.draw(layout, context.object)


class BLENDERMINE_PT_solid(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_solid"
    bl_label = "Minecraft"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "physics"

    @classmethod
    def poll(cls, context):
        return context.object is not None

    def draw(self, context):
        layout = self.layout
        layout.prop(context.object, "blendermine_solid", text=tr("Solide dans Minecraft", "Solid in Minecraft"))
        if not context.object.blendermine_solid and sync.is_solid(context.object):
            layout.label(text=tr("Déjà solide par sa physique Blender", "Already solid because of its Blender physics"), icon='CHECKMARK')
        physics.draw(layout, context)
        wreck.draw(layout, context)
        tight.draw(layout, context)


class BLENDERMINE_PT_viewport(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_viewport"
    bl_label = "Minecraft"
    bl_space_type = 'VIEW_3D'
    bl_region_type = 'HEADER'
    bl_ui_units_x = 13

    def draw(self, context):
        layout, scene = self.layout, context.scene
        layout.operator("blendermine.player_view", text=tr("Vue du joueur", "View from the Player"), icon='HIDE_OFF')
        layout.prop(scene, "blendermine_radius", text=tr("Distance (chunks)", "Distance (chunks)"))
        layout.prop(scene, "blendermine_sky", text=tr("Soleil et ciel de Minecraft", "Sun and Sky of Minecraft"))
        layout.separator()
        layout.operator("blendermine.game", icon='SCENE',
                        text=tr("Rendre le jeu avec Blender (F9 en jeu)", "Render the Game with Blender (F9 in Game)"))
        layout.prop(scene.render, "engine", text=tr("Moteur", "Engine"))
        if engine.active(scene):
            layout.prop(scene, "blendermine_content", text=tr("Objets Blender", "Blender Objects"))
        layout.prop(scene, "blendermine_scale", text=tr("Résolution en jeu", "Resolution in Game"))
        layout.prop(scene, "blendermine_shadows", text=tr("Finesse des ombres", "Shadow Detail"))


class BLENDERMINE_MT_menu(bpy.types.Menu):
    bl_idname = "BLENDERMINE_MT_menu"
    bl_label = "Blenmine"

    def draw(self, _context):
        layout = self.layout
        layout.operator("blendermine.back", text=tr("Retour à Minecraft", "Back to Minecraft"), icon='LOOP_BACK')
        layout.separator()
        layout.operator("blendermine.save", text=tr("Sauvegarder dans le monde", "Save in the World"), icon='WORLD')
        layout.menu("BLENDERMINE_MT_scenes", text=tr("Scènes du monde", "Scenes of the World"), icon='SCENE_DATA')
        layout.menu("BLENDERMINE_MT_versions", text=tr("Versions de la scène", "Versions of the Scene"), icon='RECOVER_LAST')
        layout.operator("blendermine.share", text=tr("Partager dans un fichier", "Share in One File"), icon='EXPORT')
        layout.operator("blendermine.export_mod", text=tr("Exporter en mod (.jar)", "Export as a Mod (.jar)"), icon='PACKAGE')
        text = tr("Réécrire le projet d'origine", "Write Back to the Original Project")
        if project.linked_project():
            text += " (%s)" % os.path.basename(project.linked_project())
        layout.operator("blendermine.write_back", text=text, icon='FILE_BLEND')
        layout.operator("blendermine.bake", icon='ACTION',
                        text=tr("Préparer l'animation pour Minecraft", "Bake the Animation for Minecraft"))
        layout.operator("blendermine.paint", icon='TEXTURE',
                        text=tr("Couleurs procédurales en textures", "Procedural Colors to Textures"))
        layout.separator()
        layout.operator("blendermine.mc_viewport", icon='VIEW3D',
                        text=tr("Vue 3D avec le monde Minecraft (MC Viewport)", "MC Viewport (3D Viewport with the Minecraft World)"))
        layout.operator("blendermine.game", icon='SCENE',
                        text=tr("Rendre le jeu avec Blender (F9 en jeu)", "Render the Game with Blender (F9 in Game)"))
        layout.operator("blendermine.solid", icon='PHYSICS',
                        text=tr("Rendre solide dans Minecraft", "Make Solid in Minecraft")).solid = True
        layout.operator("blendermine.solid", text=tr("Rendre traversable", "Make Not Solid")).solid = False


_keys = []
CLASSES = (
    BLENDERMINE_OT_back,
    BLENDERMINE_OT_save,
    BLENDERMINE_OT_save_file,
    BLENDERMINE_OT_new_scene,
    BLENDERMINE_OT_open_scene,
    BLENDERMINE_MT_scenes,
    BLENDERMINE_OT_restore,
    BLENDERMINE_MT_versions,
    BLENDERMINE_OT_share,
    BLENDERMINE_OT_export_mod,
    BLENDERMINE_OT_write_back,
    BLENDERMINE_OT_bake,
    BLENDERMINE_OT_paint,
    BLENDERMINE_PT_material,
    BLENDERMINE_OT_mc_viewport,
    BLENDERMINE_OT_player_view,
    BLENDERMINE_OT_game,
    BLENDERMINE_OT_solid,
    BLENDERMINE_OT_script,
    BLENDERMINE_OT_edit_script,
    BLENDERMINE_MT_scripts,
    BLENDERMINE_PT_script,
    BLENDERMINE_PT_solid,
    BLENDERMINE_PT_viewport,
    BLENDERMINE_MT_menu,
)


def _menu(self, _context):
    self.layout.menu("BLENDERMINE_MT_menu")


def _file_menu(self, _context):
    self.layout.operator("blendermine.save", icon='WORLD',
                         text=tr("Sauvegarder dans le monde Minecraft", "Save in the Minecraft World"))
    self.layout.separator()


def _top_bar(self, context):
    """Next to the scene: always in sight, lit as long as something is not saved."""
    if context.region.alignment == 'RIGHT':
        unsaved = project.unsaved_in_world()
        self.layout.operator("blendermine.save", icon='WORLD', depress=unsaved, text=tr(
            "Sauvegarder dans le monde", "Save in the World") if unsaved else tr("Sauvegardé", "Saved"))


def _viewport_header(self, context):
    if context.area.ui_type == 'MC_VIEW_3D':
        self.layout.popover("BLENDERMINE_PT_viewport", text="Minecraft", icon='WORLD')


def _solid_changed(_self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


def register():
    bpy.types.Object.blendermine_solid = bpy.props.BoolProperty(
        name="Solid in Minecraft", update=_solid_changed,
        description="Players and mobs of Minecraft stand on this object and do not walk through it")
    bpy.types.Object.blendermine_script = bpy.props.PointerProperty(
        type=bpy.types.Text, name="Minecraft Script", update=_solid_changed,
        description="Python script that moves this object and plays its animation in the Minecraft world")
    bpy.types.Object.blendermine_texture = bpy.props.PointerProperty(
        type=bpy.types.Image, name="Colors for Minecraft", update=_solid_changed,
        description="Stands in Minecraft for the colors of this object that nodes make")
    bpy.types.Scene.blendermine_radius = bpy.props.IntProperty(
        name="Distance", default=4, min=2, max=16, description="How far the Minecraft world is shown, in chunks of 16 blocks")
    bpy.types.Scene.blendermine_scale = bpy.props.IntProperty(
        name="Game Resolution", default=60, min=20, max=100, subtype='PERCENTAGE',
        description="Size of the image when Blender renders the game: smaller is faster")
    bpy.types.Scene.blendermine_shadows = bpy.props.IntProperty(
        name="Shadow Detail", default=25, min=5, max=100, subtype='PERCENTAGE',
        description="How fine EEVEE makes the shadows in the MC viewports and in the game: "
                    "those of a forest take most of the time. Renders are not affected")
    bpy.types.Scene.blendermine_sky = bpy.props.BoolProperty(
        name="Sun and Sky of Minecraft", default=True, update=terrain.sky_option_changed,
        description="Light the Minecraft world with its own sun and sky, rather than with the world of this scene only")
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.VIEW3D_HT_header.append(_viewport_header)
    bpy.types.TOPBAR_MT_editor_menus.append(_menu)
    bpy.types.TOPBAR_MT_file.prepend(_file_menu)
    bpy.types.TOPBAR_HT_upper_bar.prepend(_top_bar)
    keys = bpy.context.window_manager.keyconfigs.addon
    if keys is not None:
        keymap = keys.keymaps.new(name="Window", space_type='EMPTY')
        _keys.append((keymap, keymap.keymap_items.new("blendermine.save_file", 'S', 'PRESS', ctrl=True)))


def unregister():
    for keymap, item in _keys:
        keymap.keymap_items.remove(item)
    _keys.clear()
    bpy.types.TOPBAR_HT_upper_bar.remove(_top_bar)
    bpy.types.TOPBAR_MT_file.remove(_file_menu)
    bpy.types.TOPBAR_MT_editor_menus.remove(_menu)
    bpy.types.VIEW3D_HT_header.remove(_viewport_header)
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
    del bpy.types.Object.blendermine_texture, bpy.types.Object.blendermine_solid, bpy.types.Object.blendermine_script, bpy.types.Scene.blendermine_radius, bpy.types.Scene.blendermine_sky, \
        bpy.types.Scene.blendermine_scale, bpy.types.Scene.blendermine_shadows
