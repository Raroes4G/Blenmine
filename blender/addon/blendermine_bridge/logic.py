# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Minecraft Logic: scripts made of nodes, for those who do not write Python. Events (a click, a player who comes,
redstone...) lead to actions (move, put a block, play a sound...) and to questions (by chance, has the player an
item...). The nodes write an ordinary script, which the object then has: it can be read, and copied to learn."""
import zlib

import bpy
import nodeitems_utils
from nodeitems_utils import NodeCategory, NodeItem

from . import scripts

TREE = "BlenderMineLogicTree"
FLOW = "BlenderMineFlowSocket"


def tr(french, english):
    from .ui import tr as translate
    return translate(french, english)


class BlenderMineLogicTree(bpy.types.NodeTree):
    """What an object does in Minecraft, as nodes"""
    bl_idname = TREE
    bl_label = "Minecraft Logic"
    bl_icon = 'NODETREE'

    def update(self):
        _changed(self)


class BlenderMineFlowSocket(bpy.types.NodeSocket):
    """What happens next"""
    bl_idname = FLOW
    bl_label = "Flow"

    def draw(self, context, layout, node, text):
        layout.label(text=text)

    @classmethod
    def draw_color_simple(cls):
        return (1.0, 0.75, 0.2, 1.0)


def _touched(node, _context):
    _changed(node.id_data)


_pending = set()


def _changed(tree):
    """Many changes come at once: the script is written once, a moment later."""
    if tree is None or tree.bl_idname != TREE:
        return
    if not _pending:
        bpy.app.timers.register(_write_pending, first_interval=0.2)
    _pending.add(tree.name)


def _write_pending():
    names = set(_pending)
    _pending.clear()
    for name in names:
        tree = bpy.data.node_groups.get(name)
        if tree is not None:
            write(tree)
    return None


# ---------------------------------------------------------------- nodes

class _Node:
    @classmethod
    def poll(cls, tree):
        return tree.bl_idname == TREE

    def draw_buttons(self, context, layout):
        for name in self.FIELDS:
            layout.prop(self, name)


class _Event(_Node):
    FUNCTION = ""
    PLAYER = False

    def init(self, context):
        self.outputs.new(FLOW, tr("Alors", "Then"))

    def condition(self):
        return None


class _Action(_Node):
    def init(self, context):
        self.inputs.new(FLOW, tr("Faire", "Do"))
        self.outputs.new(FLOW, tr("Ensuite", "Then"))


class _Question(_Node):
    def init(self, context):
        self.inputs.new(FLOW, tr("Faire", "Do"))
        self.outputs.new(FLOW, tr("Oui", "Yes"))
        self.outputs.new(FLOW, tr("Non", "No"))


class _Many(_Node):
    """Leads elsewhere according to what happens."""
    def init(self, context):
        self.inputs.new(FLOW, tr("Faire", "Do"))
        for name in self.names():
            self.outputs.new(FLOW, name)


def _float(name, default=0.0, **more):
    return bpy.props.FloatProperty(name=name, default=default, update=_touched, **more)


def _int(name, default=1, **more):
    return bpy.props.IntProperty(name=name, default=default, update=_touched, **more)


def _text(name, default=""):
    return bpy.props.StringProperty(name=name, default=default, update=_touched)


def _bool(name, default=False):
    return bpy.props.BoolProperty(name=name, default=default, update=_touched)


def _vector(name, default=(0.0, 0.0, 0.0)):
    return bpy.props.FloatVectorProperty(name=name, default=default, size=3, subtype='XYZ', update=_touched)


# events

class BMLogicStart(_Event, bpy.types.Node):
    """When the scripts start: the world opens, the scene was saved"""
    bl_idname = "BMLogicStart"
    bl_label = "On Start"
    FUNCTION, FIELDS = "on_start()", ()


class BMLogicTick(_Event, bpy.types.Node):
    """Again and again: 20 times a second, or every so many ticks"""
    bl_idname = "BMLogicTick"
    bl_label = "Every Tick"
    FUNCTION, FIELDS = "on_tick()", ("every",)
    every: _int("Every (ticks)", 20, min=1, max=72000)

    def condition(self):
        return "state.get('_ticks', 0) %% %d == 0" % self.every


class BMLogicClick(_Event, bpy.types.Node):
    """A player clicks the object"""
    bl_idname = "BMLogicClick"
    bl_label = "On Click"
    FUNCTION, FIELDS, PLAYER = "on_click(player)", (), True


class BMLogicEnter(_Event, bpy.types.Node):
    """A player comes into the object (a trigger)"""
    bl_idname = "BMLogicEnter"
    bl_label = "Player Enters"
    FUNCTION, FIELDS, PLAYER = "on_enter(player)", (), True


class BMLogicLeave(_Event, bpy.types.Node):
    """A player goes out of the object"""
    bl_idname = "BMLogicLeave"
    bl_label = "Player Leaves"
    FUNCTION, FIELDS, PLAYER = "on_leave(player)", (), True


class BMLogicRedstone(_Event, bpy.types.Node):
    """The redstone signal under the object changes"""
    bl_idname = "BMLogicRedstone"
    bl_label = "Redstone Changes"
    FUNCTION, FIELDS = "on_redstone(power)", ("powered",)
    powered: _bool("When Powered", True)

    def condition(self):
        return "power > 0" if self.powered else "power == 0"


class BMLogicButton(_Event, bpy.types.Node):
    """A player chose a button that the object showed"""
    bl_idname = "BMLogicButton"
    bl_label = "Button Chosen"
    FUNCTION, FIELDS, PLAYER = "on_button(player, label)", ("label",), True
    label: _text("Button", "OK")

    def condition(self):
        return "label == %r" % self.label


class BMLogicMessage(_Event, bpy.types.Node):
    """Another object sent a message"""
    bl_idname = "BMLogicMessage"
    bl_label = "Message Received"
    FUNCTION, FIELDS = "on_message(sender, message, *values)", ("message",)
    message: _text("Message", "open")

    def condition(self):
        return "message == %r" % self.message


# actions

class BMLogicMove(_Action, bpy.types.Node):
    """Moves the object by so much, at once"""
    bl_idname = "BMLogicMove"
    bl_label = "Move By"
    FIELDS = ("by",)
    by: _vector("By", (0.0, 0.0, 1.0))

    def code(self):
        return ["obj.location = obj.location + Vector(%r)" % (tuple(round(v, 4) for v in self.by),)]


class BMLogicMoveTo(_Action, bpy.types.Node):
    """Goes smoothly to a place, from where it is in Blender"""
    bl_idname = "BMLogicMoveTo"
    bl_label = "Glide To"
    FIELDS = ("offset", "speed")
    offset: _vector("Offset from Start", (0.0, 0.0, 3.0))
    speed: _float("Speed (blocks/s)", 2.0, min=0.01)

    def code(self):
        return ["obj.move_to(obj.start_location + Vector(%r), %r)" % (tuple(round(v, 4) for v in self.offset), self.speed)]


class BMLogicTurn(_Action, bpy.types.Node):
    """Turns the object about its height"""
    bl_idname = "BMLogicTurn"
    bl_label = "Turn By"
    FIELDS = ("degrees",)
    degrees: _float("Degrees", 90.0)

    def code(self):
        return ["obj.rotation = obj.rotation + Vector((0, 0, %r))" % self.degrees]


class BMLogicReset(_Action, bpy.types.Node):
    """Back where it is in Blender"""
    bl_idname = "BMLogicReset"
    bl_label = "Back to Start"
    FIELDS = ()

    def code(self):
        return ["obj.reset()"]


class BMLogicAnimation(_Action, bpy.types.Node):
    """Plays the animation of the object (a marker names a clip)"""
    bl_idname = "BMLogicAnimation"
    bl_label = "Play Animation"
    FIELDS = ("clip", "loop")
    clip: _text("Clip (empty: all)")
    loop: _bool("Loop")

    def code(self):
        return ["animation.play(%r, loop=%r)" % (self.clip or None, self.loop)]


class BMLogicSetBlock(_Action, bpy.types.Node):
    """Puts a block of Minecraft, near the object"""
    bl_idname = "BMLogicSetBlock"
    bl_label = "Set Block"
    FIELDS = ("block", "offset")
    block: _text("Block", "stone")
    offset: _vector("Offset from Object", (0.0, 0.0, 2.0))

    def code(self):
        return ["world.set_block(obj.location + Vector(%r), %r)" % (tuple(round(v, 4) for v in self.offset), self.block)]


class BMLogicSound(_Action, bpy.types.Node):
    """Plays a sound of Minecraft at the object"""
    bl_idname = "BMLogicSound"
    bl_label = "Play Sound"
    FIELDS = ("sound", "volume", "pitch")
    sound: _text("Sound", "block.note_block.bell")
    volume: _float("Volume", 1.0, min=0.0, max=4.0)
    pitch: _float("Pitch", 1.0, min=0.5, max=2.0)

    def code(self):
        return ["obj.play_sound(%r, %r, %r)" % (self.sound, self.volume, self.pitch)]


class BMLogicParticles(_Action, bpy.types.Node):
    """Particles at the object"""
    bl_idname = "BMLogicParticles"
    bl_label = "Particles"
    FIELDS = ("kind", "count")
    kind: _text("Kind", "happy_villager")
    count: _int("Count", 10, min=1, max=200)

    def code(self):
        return ["obj.particles(%r, %d)" % (self.kind, self.count)]


class BMLogicTell(_Action, bpy.types.Node):
    """Writes to the player (or to everyone, with a command, when no player is there)"""
    bl_idname = "BMLogicTell"
    bl_label = "Tell"
    FIELDS = ("text",)
    text: _text("Text", "Hello!")

    def code(self):
        return ["if player is not None:", "    player.message(%r)" % self.text, "else:", "    world.command('say ' + %r)" % self.text]


class BMLogicGive(_Action, bpy.types.Node):
    """Gives items to the player"""
    bl_idname = "BMLogicGive"
    bl_label = "Give Item"
    FIELDS = ("item", "count")
    item: _text("Item", "diamond")
    count: _int("Count", 1, min=1, max=64)

    def code(self):
        return ["if player is not None:", "    player.give(%r, %d)" % (self.item, self.count)]


class BMLogicTake(_Action, bpy.types.Node):
    """Takes items from the player"""
    bl_idname = "BMLogicTake"
    bl_label = "Take Item"
    FIELDS = ("item", "count")
    item: _text("Item", "emerald")
    count: _int("Count", 1, min=1, max=64)

    def code(self):
        return ["if player is not None:", "    player.take(%r, %d)" % (self.item, self.count)]


class BMLogicEffect(_Action, bpy.types.Node):
    """An effect on the player: speed, jump_boost, levitation..."""
    bl_idname = "BMLogicEffect"
    bl_label = "Effect"
    FIELDS = ("effect", "seconds", "level")
    effect: _text("Effect", "speed")
    seconds: _float("Seconds", 10.0, min=0.05)
    level: _int("Level", 1, min=1, max=10)

    def code(self):
        return ["if player is not None:", "    player.effect(%r, %r, %d)" % (self.effect, self.seconds, self.level)]


class BMLogicTeleport(_Action, bpy.types.Node):
    """Sends the player somewhere, from the object"""
    bl_idname = "BMLogicTeleport"
    bl_label = "Teleport Player"
    FIELDS = ("offset",)
    offset: _vector("Offset from Object", (0.0, 0.0, 10.0))

    def code(self):
        return ["if player is not None:", "    player.teleport(obj.location + Vector(%r))" % (tuple(round(v, 4) for v in self.offset),)]


class BMLogicSpawn(_Action, bpy.types.Node):
    """Makes a creature near the object, with the look of a scene if one is named"""
    bl_idname = "BMLogicSpawn"
    bl_label = "Spawn Creature"
    FIELDS = ("kind", "name", "look", "offset")
    kind: _text("Creature", "pig")
    name: _text("Name")
    look: _text("Look (scene)")
    offset: _vector("Offset from Object", (0.0, -2.0, 0.0))

    def code(self):
        return ["world.spawn(%r, obj.location + Vector(%r), name=%r, look=%r)" % (
            self.kind, tuple(round(v, 4) for v in self.offset), self.name or None, self.look or None)]


class BMLogicRedstoneOut(_Action, bpy.types.Node):
    """Gives (or takes back) a redstone signal under the object"""
    bl_idname = "BMLogicRedstoneOut"
    bl_label = "Emit Redstone"
    FIELDS = ("on",)
    on: _bool("On", True)

    def code(self):
        return ["obj.emit_redstone(%r)" % self.on]


class BMLogicCarry(_Action, bpy.types.Node):
    """The blocks on the object ride with it (or are put down)"""
    bl_idname = "BMLogicCarry"
    bl_label = "Carry Blocks"
    FIELDS = ("carry", "above")
    carry: _bool("Take (off: put down)", True)
    above: _int("Height Above", 2, min=0, max=16)

    def code(self):
        return ["obj.carry_blocks(%d)" % self.above] if self.carry else ["obj.drop_blocks()"]


class BMLogicSend(_Action, bpy.types.Node):
    """Sends a message to another object (or to all, without a name)"""
    bl_idname = "BMLogicSend"
    bl_label = "Send Message"
    FIELDS = ("target", "message")
    target: _text("To Object")
    message: _text("Message", "open")

    def code(self):
        if self.target:
            return ["obj.send(%r, %r)" % (self.target, self.message)]
        return ["obj.broadcast(%r)" % self.message]


class BMLogicButtons(_Action, bpy.types.Node):
    """Shows buttons to the player; "Button Chosen" answers"""
    bl_idname = "BMLogicButtons"
    bl_label = "Show Buttons"
    FIELDS = ("labels", "title")
    labels: _text("Buttons (a, b, c)", "Up, Down")
    title: _text("Title")

    def code(self):
        labels = [label.strip() for label in self.labels.split(",") if label.strip()]
        return ["if player is not None:", "    obj.show_buttons(player, %r, %r)" % (labels, self.title)]


def _choices(node, context):
    node.show()
    _touched(node, context)


class BMLogicTalk(_Many, bpy.types.Node):
    """The object speaks to the player, who may answer: each answer leads elsewhere. Without any answer, "Then" follows"""
    bl_idname = "BMLogicTalk"
    bl_label = "Dialogue"
    bl_width_default = 260
    FIELDS = ("speaker", "text", "choice_1", "choice_2", "choice_3", "choice_4")
    speaker: _text("Speaker")
    text: _text("Text", "Hello, traveller!")
    choice_1: bpy.props.StringProperty(name="Answer 1", update=_choices)
    choice_2: bpy.props.StringProperty(name="Answer 2", update=_choices)
    choice_3: bpy.props.StringProperty(name="Answer 3", update=_choices)
    choice_4: bpy.props.StringProperty(name="Answer 4", update=_choices)

    def names(self):
        return [tr("Ensuite", "Then")] + [tr("Réponse %d", "Answer %d") % i for i in range(1, 5)]

    def init(self, context):
        super().init(context)
        self.show()

    def answers(self):
        """[(what is chosen, the output that follows)]"""
        found = [(label.strip(), i) for i, label in enumerate((self.choice_1, self.choice_2, self.choice_3, self.choice_4), 1) if label.strip()]
        return found or [("\u25b6", 0)]

    def show(self):
        used = dict((i, label) for label, i in self.answers())
        for i, output in enumerate(self.outputs):
            output.hide = i not in used and not output.is_linked
            if i and i in used:
                output.name = used[i]

    def draw_buttons(self, context, layout):
        layout.prop(self, "speaker", text=tr("Qui", "Speaker"))
        layout.prop(self, "text", text="")
        for i in range(1, 5):
            layout.prop(self, "choice_%d" % i, text=str(i))

    def write(self, pad, follow):
        labels = [label for label, _i in self.answers()]
        return [pad + "if player is not None:",
                pad + "    state.setdefault('_talk', {})[player.id] = %r" % self.name,
                pad + "    obj.talk(player, %r, %r, %r)" % (self.text, [] if labels == ["\u25b6"] else labels, self.speaker or None)]


class BMLogicQuest(_Many, bpy.types.Node):
    """How far is this quest of the player? When what was asked is there, it is taken, and the reward is given"""
    bl_idname = "BMLogicQuest"
    bl_label = "Quest: How Far?"
    FIELDS = ("quest",)
    quest: _text("Quest", "Quest")

    def names(self):
        return [tr("Pas encore donnée", "Not Given Yet"), tr("En cours", "Going"), tr("Réussie à l'instant", "Finished Now"), tr("Déjà réussie", "Done Before")]

    def write(self, pad, follow):
        name = "_q%d" % (zlib.crc32(self.name.encode("utf-8")) % 100000)   # the same each time: a script that changes has to be trusted again
        out = [pad + "%s = quests.check(player, %r) if player is not None else ''" % (name, self.quest)]
        for output, state in zip(self.outputs, ("none", "going", "finished", "done")):
            then = follow(output, 1)
            if then:
                out.append(pad + "if %s == %r:" % (name, state))
                out.extend(then)
        return out


class BMLogicQuestStart(_Action, bpy.types.Node):
    """Asks something of the player: items to bring, creatures to beat, an object of the scene to go near"""
    bl_idname = "BMLogicQuestStart"
    bl_label = "Quest: Give"
    bl_width_default = 220
    FIELDS = ("quest", "kind", "target", "count", "reward", "reward_count", "text")
    quest: _text("Quest", "Quest")
    kind: bpy.props.EnumProperty(name="Asks", default='ITEM', update=_touched, items=(('ITEM', "Bring", "Items, taken when they are brought"),
                                                                                     ('KILL', "Beat", "Creatures of the game"), ('PLACE', "Go To", "Near an object of the scene")))
    target: _text("What", "emerald")
    count: _int("How Many", 5, min=1)
    reward: _text("Reward", "diamond")
    reward_count: _int("Reward Count", 1, min=1, max=64)
    text: _text("Told")

    def code(self):
        return ["if player is not None:", "    quests.start(player, %r, %r, %r, %d, %r, %d, %r)" % (
            self.quest, self.kind.lower(), self.target, self.count, self.reward, self.reward_count, self.text)]


class BMLogicFace(_Action, bpy.types.Node):
    """Turns the object to look at the player (its front is towards -Y)"""
    bl_idname = "BMLogicFace"
    bl_label = "Face the Player"
    FIELDS = ()

    def code(self):
        return ["if player is not None:", "    obj.face(player.location)"]


class BMLogicBoss(_Action, bpy.types.Node):
    """The boss of a scene comes, where that scene is"""
    bl_idname = "BMLogicBoss"
    bl_label = "Boss Comes"
    FIELDS = ("scene",)
    scene: _text("Scene")

    def code(self):
        return ["world.command('blendermine boss ' + %r)" % ('"%s"' % self.scene.replace('"', ""))]


class BMLogicCommand(_Action, bpy.types.Node):
    """A command of Minecraft, as the server types it"""
    bl_idname = "BMLogicCommand"
    bl_label = "Command"
    FIELDS = ("command",)
    command: _text("Command", "time set day")

    def code(self):
        return ["world.command(%r)" % self.command]


class BMLogicExplode(_Action, bpy.types.Node):
    """An explosion at the object"""
    bl_idname = "BMLogicExplode"
    bl_label = "Explode"
    FIELDS = ("power",)
    power: _float("Power", 2.0, min=0.1, max=8.0)

    def code(self):
        return ["world.explode(obj.location, %r)" % self.power]


class BMLogicRemember(_Action, bpy.types.Node):
    """Keeps a value, for "Is" to look at; numbers are added to"""
    bl_idname = "BMLogicRemember"
    bl_label = "Remember"
    FIELDS = ("key", "value", "add")
    key: _text("Name", "count")
    value: _text("Value", "1")
    add: _bool("Add to it")

    def code(self):
        value = _literal(self.value)
        if self.add:
            return ["state[%r] = state.get(%r, 0) + %r" % (self.key, self.key, value)]
        return ["state[%r] = %r" % (self.key, value)]


class BMLogicPrint(_Action, bpy.types.Node):
    """Writes in the chat of those who may change the world"""
    bl_idname = "BMLogicPrint"
    bl_label = "Print"
    FIELDS = ("text",)
    text: _text("Text", "here")

    def code(self):
        return ["print(%r)" % self.text]


# questions

class BMLogicChance(_Question, bpy.types.Node):
    """Yes so many times in a hundred"""
    bl_idname = "BMLogicChance"
    bl_label = "By Chance"
    FIELDS = ("percent",)
    percent: _float("Percent", 50.0, min=0.0, max=100.0, subtype='PERCENTAGE')

    def question(self):
        return "random.random() * 100 < %r" % self.percent


class BMLogicToggle(_Question, bpy.types.Node):
    """Yes, then no, then yes...: a door that opens and closes"""
    bl_idname = "BMLogicToggle"
    bl_label = "Every Other Time"
    FIELDS = ()

    def before(self):
        key = "_toggle_%s" % self.name
        return ["state[%r] = not state.get(%r, False)" % (key, key)]

    def question(self):
        return "state[%r]" % ("_toggle_%s" % self.name)


class BMLogicHas(_Question, bpy.types.Node):
    """Has the player so many of an item?"""
    bl_idname = "BMLogicHas"
    bl_label = "Player Has"
    FIELDS = ("item", "count")
    item: _text("Item", "emerald")
    count: _int("Count", 1, min=1)

    def question(self):
        return "player is not None and player.has(%r, %d)" % (self.item, self.count)


class BMLogicTrade(_Question, bpy.types.Node):
    """Takes items from the player and gives others: yes when it is done, no when they have not enough"""
    bl_idname = "BMLogicTrade"
    bl_label = "Trade"
    FIELDS = ("price", "price_count", "item", "count")
    price: _text("Price", "emerald")
    price_count: _int("Price Count", 3, min=1)
    item: _text("Gives", "golden_apple")
    count: _int("Gives Count", 1, min=1, max=64)

    def question(self):
        return "player is not None and player.take(%r, %d)" % (self.price, self.price_count)

    def yes(self):
        return ["player.give(%r, %d)" % (self.item, self.count)]


class BMLogicIs(_Question, bpy.types.Node):
    """Is a remembered value this one (or more)?"""
    bl_idname = "BMLogicIs"
    bl_label = "Is"
    FIELDS = ("key", "value", "at_least")
    key: _text("Name", "count")
    value: _text("Value", "3")
    at_least: _bool("At Least")

    def question(self):
        value = _literal(self.value)
        if self.at_least and isinstance(value, (int, float)):
            return "state.get(%r, 0) >= %r" % (self.key, value)
        return "state.get(%r) == %r" % (self.key, value)


class BMLogicBlockIs(_Question, bpy.types.Node):
    """Is this block near the object?"""
    bl_idname = "BMLogicBlockIs"
    bl_label = "Block Is"
    FIELDS = ("block", "offset")
    block: _text("Block", "air")
    offset: _vector("Offset from Object", (0.0, 0.0, -1.0))

    def question(self):
        name = self.block if ":" in self.block else "minecraft:" + self.block
        return "world.block(obj.location + Vector(%r)) == %r" % (tuple(round(v, 4) for v in self.offset), name)


def _literal(text):
    for kind in (int, float):
        try:
            return kind(text)
        except ValueError:
            pass
    return {"true": True, "false": False}.get(text.strip().lower(), text)


EVENTS = (BMLogicStart, BMLogicTick, BMLogicClick, BMLogicEnter, BMLogicLeave, BMLogicRedstone, BMLogicButton, BMLogicMessage)
ACTIONS = (BMLogicMove, BMLogicMoveTo, BMLogicTurn, BMLogicReset, BMLogicAnimation, BMLogicSetBlock, BMLogicSound, BMLogicParticles,
           BMLogicTell, BMLogicGive, BMLogicTake, BMLogicEffect, BMLogicTeleport, BMLogicSpawn, BMLogicRedstoneOut, BMLogicCarry,
           BMLogicSend, BMLogicButtons, BMLogicTalk, BMLogicQuestStart, BMLogicFace, BMLogicBoss, BMLogicCommand, BMLogicExplode, BMLogicRemember, BMLogicPrint)
QUESTIONS = (BMLogicQuest, BMLogicTrade, BMLogicChance, BMLogicToggle, BMLogicHas, BMLogicIs, BMLogicBlockIs)


# ---------------------------------------------------------------- the script

MAX_DEPTH = 40


def _follow(socket, indent, path, out):
    """What comes after an output: each node linked to it, in order from top to bottom."""
    targets = sorted((link.to_node for link in socket.links if link.is_valid and not link.is_muted), key=lambda n: -n.location.y)
    for node in targets:
        if node.mute or node in path or len(path) > MAX_DEPTH:
            continue
        pad = "    " * indent
        if isinstance(node, _Action):
            out.extend(pad + line for line in node.code())
            _follow(node.outputs[0], indent, path | {node}, out)
        elif isinstance(node, _Question):
            out.extend(pad + line for line in getattr(node, "before", lambda: [])())
            out.append(pad + "if %s:" % node.question())
            size = len(out)
            out.extend(pad + "    " + line for line in getattr(node, "yes", lambda: [])())
            _follow(node.outputs[0], indent + 1, path | {node}, out)
            if len(out) == size:
                out.append(pad + "    pass")
            no = []
            _follow(node.outputs[1], indent + 1, path | {node}, no)
            if no:
                out.append(pad + "else:")
                out.extend(no)
        elif isinstance(node, _Many):
            def follow(output, deeper):
                then = []
                _follow(output, indent + deeper, path | {node}, then)
                return then
            out.extend(node.write(pad, follow))


def source(tree):
    """The Python the nodes say."""
    functions = {}
    for node in sorted(tree.nodes, key=lambda n: -n.location.y):
        if not isinstance(node, _Event) or node.mute:
            continue
        body = []
        _follow(node.outputs[0], 1, set(), body)
        if not body:
            continue
        condition = node.condition()
        if condition:
            body = ["    if %s:" % condition] + ["    " + line for line in body]
        functions.setdefault(node.FUNCTION, (node.PLAYER, []))[1].append(body)
    # what is answered to a dialogue comes later, as a button
    talks = []
    for node in tree.nodes:
        if isinstance(node, BMLogicTalk) and not node.mute:
            for label, i in node.answers():
                body = []
                _follow(node.outputs[i], 2, {node}, body)
                if body:
                    talks.append(["    if talk == %r and label == %r:" % (node.name, label)] + body)
    if talks:
        functions.setdefault("on_button(player, label)", (True, []))[1].insert(0, ["    talk = state.get('_talk', {}).pop(player.id, None)"])
        functions["on_button(player, label)"][1].extend(talks)
    lines = ["# " + tr("Écrit par les nœuds « Logique Minecraft » « %s » : changez les nœuds, pas ce texte.",
                       "Written by the Minecraft Logic nodes \"%s\": change the nodes, not this text.") % tree.name, ""]
    for function, (has_player, bodies) in functions.items():
        lines.append("def %s:" % function)
        if not has_player:
            lines.append("    player = None")
        if function == "on_tick()":
            lines.append("    state['_ticks'] = state.get('_ticks', 0) + 1")
        for body in bodies:
            lines.extend(body)
        lines.append("")
    if len(lines) == 2:
        lines.append(tr("# Pas encore d'évènement relié à une action.", "# No event leads to an action yet."))
    return "\n".join(lines) + "\n"


def write(tree):
    """The text of the tree, given to every object that uses it."""
    name = "Logic %s.py" % tree.name
    text = bpy.data.texts.get(name)
    if text is None:
        text = bpy.data.texts.new(name)
        scripts._first_seen[text.name] = ""  # made here: as good as typed
    code = source(tree)
    if text.as_string() != code:
        text.from_string(code)
    for obj in bpy.data.objects:
        if getattr(obj, "blendermine_logic", None) == tree and obj.blendermine_script != text:
            obj.blendermine_script = text
    return text


def _logic_changed(obj, _context):
    if obj.blendermine_logic is not None:
        write(obj.blendermine_logic)


def _character(tree, obj):
    """Someone who talks, trades, and asks for something: to be changed."""
    def node(kind, x, y, **values):
        made = tree.nodes.new(kind)
        made.location = (x, y)
        for name, value in values.items():
            setattr(made, name, value)
        return made

    def link(a, i, b):
        tree.links.new(a.outputs[i], b.inputs[0])
    name, quest = obj.name, tr("Des émeraudes", "Emeralds")
    click = node("BMLogicClick", -900, 0)
    face = node("BMLogicFace", -700, 0)
    far = node("BMLogicQuest", -500, 0, quest=quest)
    hello = node("BMLogicTalk", -250, 300, speaker=name, text=tr("Bonjour, voyageur ! Que puis-je pour toi ?", "Hello, traveller! What can I do for you?"),
                 choice_1=tr("As-tu du travail ?", "Any work for me?"), choice_2=tr("Que vends-tu ?", "What do you sell?"), choice_3=tr("Rien, au revoir", "Nothing, goodbye"))
    work = node("BMLogicTalk", 100, 400, speaker=name, text=tr("Rapporte-moi 5 émeraudes : tu auras un diamant.", "Bring me 5 emeralds, and a diamond is yours."),
                choice_1=tr("D'accord", "All right"), choice_2=tr("Pas maintenant", "Not now"))
    give = node("BMLogicQuestStart", 450, 400, quest=quest, target="emerald", count=5, reward="diamond", text=tr("rapporter 5 émeraudes", "bring 5 emeralds"))
    trade = node("BMLogicTrade", 100, 100, price="iron_ingot", price_count=3, item="golden_apple")
    sold = node("BMLogicTalk", 450, 160, speaker=name, text=tr("Marché conclu !", "It's a deal!"))
    poor = node("BMLogicTalk", 450, -20, speaker=name, text=tr("Une pomme dorée coûte 3 lingots de fer. Reviens quand tu les auras.",
                                                             "A golden apple is 3 iron ingots. Come back when you have them."))
    going = node("BMLogicTalk", -250, -120, speaker=name, text=tr("Alors, ces émeraudes ?", "So, where are those emeralds?"))
    thanks = node("BMLogicTalk", -250, -320, speaker=name, text=tr("Merci ! Voilà ton diamant.", "Thank you! Here is your diamond."))
    friend = node("BMLogicTalk", -250, -520, speaker=name, text=tr("Content de te revoir, mon ami.", "Good to see you again, my friend."))
    link(click, 0, face)
    link(face, 0, far)
    for i, then in enumerate((hello, going, thanks, friend)):
        link(far, i, then)
    link(hello, 1, work)
    link(work, 1, give)
    link(hello, 2, trade)
    link(trade, 0, sold)
    link(trade, 1, poor)


class BLENDERMINE_OT_logic_new(bpy.types.Operator):
    """New Minecraft Logic nodes for the active object, opened in this editor or a new window"""
    bl_idname = "blendermine.logic_new"
    bl_label = "New Minecraft Logic"
    bl_options = {'REGISTER', 'UNDO'}
    character: bpy.props.BoolProperty(name="Character", description="Begins with a dialogue, a trade and a small quest")

    @classmethod
    def poll(cls, context):
        return context.object is not None

    def execute(self, context):
        obj = context.object
        tree = bpy.data.node_groups.new("Logic " + obj.name, TREE)
        if self.character:
            _character(tree, obj)
            obj.blendermine_logic = tree
            write(tree)
            space = context.space_data
            if space is not None and space.type == 'NODE_EDITOR':
                space.tree_type = TREE
                space.node_tree = tree
            return {'FINISHED'}
        start = tree.nodes.new("BMLogicClick")
        start.location = (-300, 100)
        act = tree.nodes.new("BMLogicSound")
        act.location = (0, 100)
        tree.links.new(start.outputs[0], act.inputs[0])
        obj.blendermine_logic = tree
        write(tree)
        space = context.space_data
        if space is not None and space.type == 'NODE_EDITOR':
            space.tree_type = TREE
            space.node_tree = tree
        return {'FINISHED'}


class _Category(NodeCategory):
    @classmethod
    def poll(cls, context):
        return context.space_data.tree_type == TREE


def _categories():
    return [
        _Category("BM_LOGIC_EVENTS", tr("Évènements", "Events"), items=[NodeItem(kind.bl_idname) for kind in EVENTS]),
        _Category("BM_LOGIC_ACTIONS", tr("Actions", "Actions"), items=[NodeItem(kind.bl_idname) for kind in ACTIONS]),
        _Category("BM_LOGIC_QUESTIONS", tr("Questions", "Questions"), items=[NodeItem(kind.bl_idname) for kind in QUESTIONS]),
    ]


FRENCH = {
    "BMLogicStart": "Au démarrage", "BMLogicTick": "À chaque instant", "BMLogicClick": "Clic d'un joueur", "BMLogicEnter": "Un joueur entre",
    "BMLogicLeave": "Un joueur sort", "BMLogicRedstone": "Signal de redstone", "BMLogicButton": "Bouton choisi", "BMLogicMessage": "Message reçu",
    "BMLogicMove": "Déplacer de", "BMLogicMoveTo": "Glisser vers", "BMLogicTurn": "Tourner de", "BMLogicReset": "Revenir au départ",
    "BMLogicAnimation": "Jouer l'animation", "BMLogicSetBlock": "Poser un bloc", "BMLogicSound": "Jouer un son", "BMLogicParticles": "Particules",
    "BMLogicTell": "Dire", "BMLogicGive": "Donner un objet", "BMLogicTake": "Prendre un objet", "BMLogicEffect": "Effet",
    "BMLogicTeleport": "Téléporter le joueur", "BMLogicSpawn": "Faire naître une créature", "BMLogicRedstoneOut": "Émettre de la redstone",
    "BMLogicCarry": "Emporter les blocs", "BMLogicSend": "Envoyer un message", "BMLogicButtons": "Montrer des boutons", "BMLogicCommand": "Commande",
    "BMLogicTalk": "Dialogue", "BMLogicQuest": "Quête : où en est-elle ?", "BMLogicQuestStart": "Quête : donner", "BMLogicFace": "Regarder le joueur",
    "BMLogicBoss": "Le boss arrive", "BMLogicTrade": "Échanger",
    "BMLogicExplode": "Exploser", "BMLogicRemember": "Retenir", "BMLogicPrint": "Écrire", "BMLogicChance": "Par hasard",
    "BMLogicToggle": "Une fois sur deux", "BMLogicHas": "Le joueur a", "BMLogicIs": "Est", "BMLogicBlockIs": "Le bloc est",
    TREE: "Logique Minecraft",
}

CLASSES = (BlenderMineLogicTree, BlenderMineFlowSocket, *EVENTS, *ACTIONS, *QUESTIONS, BLENDERMINE_OT_logic_new)


def _tree_poll(_obj, tree):
    return tree.bl_idname == TREE


def register():
    for cls in CLASSES:
        if cls.bl_idname in FRENCH:
            cls.bl_label = tr(FRENCH[cls.bl_idname], cls.bl_label)
        bpy.utils.register_class(cls)
    bpy.types.Object.blendermine_logic = bpy.props.PointerProperty(
        type=bpy.types.NodeTree, name="Minecraft Logic", poll=_tree_poll, update=_logic_changed,
        description="Nodes that say what this object does in Minecraft: they write its script")
    nodeitems_utils.register_node_categories("BLENDERMINE_LOGIC", _categories())


def unregister():
    nodeitems_utils.unregister_node_categories("BLENDERMINE_LOGIC")
    del bpy.types.Object.blendermine_logic
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
