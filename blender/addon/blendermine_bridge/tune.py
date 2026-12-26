# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""What may be set from the game (extra "tune", TuneScreen.java): the inputs of the Geometry Nodes of the objects that say so.
The game shows sliders; Blender, which stays behind, works out the object again at each move, and the world shows it at once."""
import bpy

from . import extras, link, sync

KINDS = {'NodeSocketFloat': "float", 'NodeSocketInt': "int", 'NodeSocketBool': "bool"}


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    sync.state.dirty = True


def _value(modifier, identifier):
    """What holds the value of an input, or None."""
    try:
        return getattr(modifier.properties.inputs, identifier)
    except AttributeError:
        return None


def inputs(obj):
    """(modifier, socket of the interface, what holds its value) of what may be set."""
    for modifier in obj.modifiers:
        if modifier.type != 'NODES' or modifier.node_group is None:
            continue
        for socket in modifier.node_group.interface.items_tree:
            if socket.item_type != 'SOCKET' or socket.in_out != 'INPUT' or getattr(socket, "hide_in_modifier", False):
                continue
            holder = _value(modifier, socket.identifier)
            if holder is not None and hasattr(holder, "value") and (socket.socket_type in KINDS or socket.socket_type == 'NodeSocketMenu'):
                yield modifier, socket, holder


def _range(socket, value):
    """From where to where the slider goes: a socket without limits has those of a sensible building."""
    low, high = float(socket.min_value), float(socket.max_value)
    if high > 1e5:
        high = max(10.0, abs(value) * 4)
    if low < -1e5:
        low = 0.0 if value >= 0 else value * 4
    return low, max(high, low + 1e-3)


@extras.producer("tune")
def _tune(scene, _depsgraph):
    items = []
    for obj in scene.objects:
        if not obj.blendermine_tune:
            continue
        for modifier, socket, holder in inputs(obj):
            one = {"object": obj.name_full, "modifier": modifier.name, "input": socket.identifier, "name": socket.name}
            if socket.socket_type == 'NodeSocketMenu':
                try:
                    names = [i.identifier for i in holder.bl_rna.properties["value"].enum_items]
                except (AttributeError, KeyError):
                    names = []
                if not names:
                    continue
                one.update(kind="menu", names=names, value=names.index(holder.value) if holder.value in names else 0)
            elif socket.socket_type == 'NodeSocketBool':
                one.update(kind="bool", value=1 if holder.value else 0)
            else:
                low, high = _range(socket, holder.value)
                one.update(kind=KINDS[socket.socket_type], value=round(float(holder.value), 5), low=round(low, 5), high=round(high, 5))
            items.append(one)
    return {"items": items[:64]} if items else None


@link.on("mc_tune")
def _set(message, _blob):
    """The game moved some sliders."""
    for one in message["items"]:
        obj = bpy.data.objects.get(one["object"])
        modifier = obj.modifiers.get(one["modifier"]) if obj is not None else None
        holder = _value(modifier, one["input"]) if modifier is not None else None
        if holder is None:
            continue
        kind, value = one["kind"], one["value"]
        if kind == "menu":
            names = [i.identifier for i in holder.bl_rna.properties["value"].enum_items]
            holder.value = names[min(max(int(value), 0), len(names) - 1)]
        else:
            holder.value = bool(value) if kind == "bool" else int(round(value)) if kind == "int" else float(value)
        obj.update_tag()
        sync.state.dirty_objects.add(obj.name_full)
        sync.state.dirty = True
        sync.state.revision += 1


class BLENDERMINE_PT_tune(bpy.types.Panel):
    bl_label = "Minecraft: Sliders in the Game"
    bl_idname = "BLENDERMINE_PT_tune"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "modifier"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context):
        return context.object is not None and any(m.type == 'NODES' for m in context.object.modifiers)

    def draw_header(self, context):
        self.layout.prop(context.object, "blendermine_tune", text="")

    def draw(self, context):
        obj, layout = context.object, self.layout
        layout.active = obj.blendermine_tune
        found = [socket.name for _m, socket, _h in inputs(obj)]
        layout.label(text=tr("Réglables en jeu : ", "Set from the game: ") + (", ".join(found) or tr("rien", "nothing")), icon='MODIFIER')
        layout.label(text=tr("En jeu : /blenmine tune \"<nom de la scène>\"", "In the game: /blenmine tune \"<name of the scene>\""), icon='CONSOLE')


CLASSES = (BLENDERMINE_PT_tune,)


def register():
    BLENDERMINE_PT_tune.bl_label = tr("Minecraft : curseurs en jeu", "Minecraft: Sliders in the Game")
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Object.blendermine_tune = bpy.props.BoolProperty(name="Sliders in the Game", default=False, update=_changed,
                                                               description="The inputs of its Geometry Nodes may be set from Minecraft: floors, width, roof...")


def unregister():
    del bpy.types.Object.blendermine_tune
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
