# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Runs the Python scripts of the objects of a Minecraft world: vehicles, elevators, doors...

Started by the server of the world with the Python that comes with Blender; Blender itself is not needed. One line of
JSON per message. Each tick of the game (20 per second), Minecraft says what happened and waits a few milliseconds for
where the objects go. Everything is in the units and the axes of Blender: Z is up, and an object faces -Y.

A script is run in one of two ways:
- it defines functions named on_... : its body runs once, then each function when its time comes;
- it does not: the whole script runs every tick. What must last goes in `state`."""
import ast
import ctypes
import json
import math
import random
import sys
import threading
import time
import traceback

TICK = 1 / 20
MAX_SECONDS = 2.0  # a script that takes longer is stopped: the world does not wait for it

_in = sys.stdin
_out = sys.stdout
_asking = False
scenes = {}


def _write(message):
    _out.write(json.dumps(message, separators=(",", ":"), ensure_ascii=True) + "\n")
    _out.flush()


def ask(kind, scene, **values):
    """Something only Minecraft knows or does. The answer comes at once."""
    global _asking
    _asking = True  # not to be cut in the middle of a conversation
    _write({"q": kind, "scene": scene.id, **values})
    line = _in.readline()
    _asking = False
    if not line:
        sys.exit(0)
    answer = json.loads(line)
    if answer.get("error"):
        raise ValueError(answer["error"])
    return answer.get("value")


# ---------------------------------------------------------------- math


class Vector(list):
    """x, y, z."""

    def __init__(self, values=(0.0, 0.0, 0.0)):
        super().__init__(float(v) for v in values)
        if len(self) != 3:
            raise ValueError("three numbers are needed: x, y, z")

    x = property(lambda s: s[0], lambda s, v: s.__setitem__(0, float(v)))
    y = property(lambda s: s[1], lambda s, v: s.__setitem__(1, float(v)))
    z = property(lambda s: s[2], lambda s, v: s.__setitem__(2, float(v)))

    def __add__(self, other):
        return Vector(a + b for a, b in zip(self, other))

    __radd__ = __add__

    def __iadd__(self, other):
        self[:] = self + other
        return self

    def __sub__(self, other):
        return Vector(a - b for a, b in zip(self, other))

    def __neg__(self):
        return Vector(-a for a in self)

    def __mul__(self, factor):
        return Vector(a * factor for a in self)

    __rmul__ = __mul__

    def __truediv__(self, factor):
        return Vector(a / factor for a in self)

    @property
    def length(self):
        return math.sqrt(sum(a * a for a in self))

    def distance(self, other):
        return (self - Vector(other)).length


def _rotation(degrees):
    """As the XYZ Euler angles of Blender: 3 rows."""
    (a, b, c) = (math.radians(d) for d in degrees)
    ca, sa, cb, sb, cc, sc = math.cos(a), math.sin(a), math.cos(b), math.sin(b), math.cos(c), math.sin(c)
    return ((cb * cc, sa * sb * cc - ca * sc, ca * sb * cc + sa * sc),
            (cb * sc, sa * sb * sc + ca * cc, ca * sb * sc - sa * cc),
            (-sb, sa * cb, ca * cb))


def _turn(m, v):
    return Vector(sum(m[r][k] * v[k] for k in range(3)) for r in range(3))


def _toward(value, target, step):
    return target if abs(target - value) <= step else value + math.copysign(step, target - value)


# ---------------------------------------------------------------- what scripts use


class State(dict):
    """What a script remembers, even after the world is closed. What was never set is 0."""

    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        return self.get(name, 0)

    def __setattr__(self, name, value):
        self[name] = value

    def __missing__(self, _name):
        return 0


class Animation:
    """The timeline, for one object and its children. A marker of the timeline starts a clip of that name."""

    def __init__(self, scene):
        self._scene = scene
        self._first, self._last = 0.0, 0.0
        self._at, self._rate, self._loop = 0.0, 0.0, False
        self._changed = False

    @property
    def clips(self):
        """The names of the markers of the timeline."""
        return list(self._scene.clips)

    def play(self, name=None, loop=False, speed=1.0, start=None, end=None):
        """Plays the timeline, the clip of a marker, or the frames from start to end. Asking again for what is
        already playing changes nothing, so it can be asked every tick. A negative speed plays backwards."""
        scene = self._scene
        if scene.frames < 2:
            raise ValueError("this scene has no animation: add keyframes in Blender, then save")
        if name is not None:
            if name not in scene.clips:
                raise ValueError("no clip is called %r. Markers of the timeline: %s" % (name, ", ".join(scene.clips) or "none"))
            start, end = scene.clips[name]
        top = scene.frames - 1.0
        first = min(max(scene.index(scene.first_frame if start is None else start), 0.0), top)
        last = min(max(scene.index(scene.last_frame if end is None else end), first), top)
        rate = speed * scene.fps * TICK
        if (first, last, loop, rate) == (self._first, self._last, self._loop, self._rate) and self.playing:
            return
        same = (first, last) == (self._first, self._last)
        self._first, self._last, self._loop, self._rate = first, last, loop, rate
        ended = not first <= self._at <= last or (self._at >= last if rate > 0 else self._at <= first)
        if not same or ended:
            self._at = first if rate > 0 else last
        self._changed = True

    def stop(self):
        """Back to the first frame."""
        if self._rate or self._at != self._first:
            self._at, self._rate, self._changed = self._first, 0.0, True

    def pause(self):
        """Stays where it is."""
        if self._rate:
            self._rate, self._changed = 0.0, True

    @property
    def playing(self):
        if not self._rate:
            return False
        return self._loop or (self._at < self._last if self._rate > 0 else self._at > self._first)

    @property
    def finished(self):
        return not self.playing

    @property
    def frame(self):
        return self._scene.frame(self._at)

    @frame.setter
    def frame(self, value):
        at = min(max(self._scene.index(value), 0.0), max(0.0, self._scene.frames - 1.0))
        if at != self._at or self._rate:
            self._at, self._rate, self._changed = at, 0.0, True

    def _advance(self):
        if not self._rate:
            return
        self._at += self._rate
        span = self._last - self._first
        if self._loop and span > 0:
            self._at = self._first + (self._at - self._first) % span
        else:
            self._at = min(max(self._at, self._first), self._last)

    def _told(self):
        return [self._at, self._rate, self._first, self._last, 1 if self._loop else 0]


class Player:
    def __init__(self, scene, data):
        self._scene = scene
        self.id = data["id"]
        self.name = data["name"]
        self.location = scene.from_game(data["at"])
        self.keys = data.get("keys", [0] * 7)

    def message(self, text):
        """Above the hotbar."""
        ask("message", self._scene, player=self.id, text=str(text), chat=False)

    def say(self, text):
        """In the chat, only for this player."""
        ask("message", self._scene, player=self.id, text=str(text), chat=True)

    def teleport(self, location):
        ask("teleport", self._scene, player=self.id, at=self._scene.to_game(location))

    def push(self, velocity):
        """Throws the player, in blocks per second."""
        ask("push", self._scene, player=self.id, by=[v * TICK for v in self._scene.turn_to_game(velocity)])

    def dismount(self):
        ask("dismount", self._scene, player=self.id)

    # inventory and health
    def give(self, item, count=1):
        """Puts items in the inventory ("diamond", "minecraft:bread"); on the ground if it is full."""
        ask("give", self._scene, player=self.id, item=str(item), count=int(count))

    def count(self, item):
        """How many of these items the player has."""
        return ask("count", self._scene, player=self.id, item=str(item))

    def has(self, item, count=1):
        return self.count(item) >= count

    def take(self, item, count=1):
        """Takes items from the inventory, all or none: whether they were there."""
        return ask("take", self._scene, player=self.id, item=str(item), count=int(count))

    @property
    def held(self):
        """The item in the hand: "minecraft:diamond_sword", or ""."""
        return ask("held", self._scene, player=self.id)

    @property
    def health(self):
        return ask("health", self._scene, player=self.id)

    def heal(self, amount):
        ask("heal", self._scene, player=self.id, amount=float(amount))

    def damage(self, amount):
        ask("damage", self._scene, player=self.id, amount=float(amount))

    def effect(self, name, seconds=10, level=1):
        """An effect such as "speed", "jump_boost", "levitation", "night_vision"."""
        ask("effect", self._scene, player=self.id, effect=str(name), seconds=float(seconds), level=int(level))

    def kills(self, kind):
        """How many creatures of this kind the player has beaten since the beginning of the world."""
        return ask("kills", self._scene, player=self.id, type=str(kind))

    def __repr__(self):
        return self.name


class Quests:
    """Small quests given by characters: what is asked of each player, how far it is, and what they get. Known to the whole
    scene, kept with the state of the script that gives them."""

    def __init__(self, scene, script):
        self._scene, self._script = scene, script

    def _mine(self, script):
        return script.state.setdefault("_quests", {})

    def _find(self, player, name):
        for script in self._scene.scripts.values():
            quest = script.state.get("_quests", {}).get(player.id, {}).get(name)
            if quest is not None:
                return quest
        return None

    def start(self, player, name, kind="item", target="", count=1, reward="", reward_count=1, text="", again=False):
        """Asks something of a player. kind: "item" (bring items), "kill" (beat creatures), "place" (go near an object)."""
        known = self._find(player, name)
        if known is not None and (known["state"] == "going" or not again):
            return False
        for script in self._scene.scripts.values():
            script.state.get("_quests", {}).get(player.id, {}).pop(name, None)
        quest = {"state": "going", "kind": kind, "target": str(target), "count": max(1, int(count)), "reward": str(reward), "reward_count": int(reward_count),
                 "from": player.kills(target) if kind == "kill" else 0, "seen": 0, "told": False}
        self._mine(self._script).setdefault(player.id, {})[name] = quest
        player.say("\u2726 %s%s" % (name, ": " + text if text else ""))
        return True

    def progress(self, player, name):
        """(how much is done, how much is asked) or None."""
        quest = self._find(player, name)
        if quest is None:
            return None
        if quest["state"] == "done":
            return quest["count"], quest["count"]
        if quest["kind"] == "item":
            now = player.count(quest["target"])
        elif quest["kind"] == "kill":
            now = player.kills(quest["target"]) - quest["from"]
        else:
            now = quest["seen"]
        return min(now, quest["count"]), quest["count"]

    def check(self, player, name):
        """"none", "going", "finished" (this very time: what was asked is taken, the reward is given) or "done"."""
        quest = self._find(player, name)
        if quest is None or quest["state"] == "done":
            return "none" if quest is None else "done"
        now, asked = self.progress(player, name)
        if now < asked or quest["kind"] == "item" and not player.take(quest["target"], asked):
            return "going"
        quest["state"] = "done"
        if quest["reward"]:
            player.give(quest["reward"], quest["reward_count"])
        return "finished"

    def tick(self, players):
        """Once a second: how far each quest is, told when it changes."""
        for player in players:
            for name, quest in self._script.state.get("_quests", {}).get(player.id, {}).items():
                if quest["state"] != "going":
                    continue
                if quest["kind"] == "place" and quest["target"] in self._scene.objects:
                    place = self._scene.objects[quest["target"]]
                    if player.location.distance(place.location) <= max(place.radius, 3):
                        quest["seen"] = quest["count"]
                now, asked = self.progress(player, name)
                if quest.get("shown") != now:
                    quest["shown"] = now
                    if now:
                        player.message("%s: %d / %d" % (name, now, asked))
                if now >= asked and not quest["told"]:
                    quest["told"] = True
                    player.say("\u2714 %s" % name)


class Creature:
    """A mob or another entity of the world, found or made by a script."""

    def __init__(self, scene, data):
        self._scene = scene
        self._take(data)

    def _take(self, data):
        self.id, self.kind, self.name = data["id"], data["kind"], data["name"]
        self._at, self._health, self.alive = data["at"], data["health"], data["alive"]

    def refresh(self):
        self._take(ask("creature", self._scene, id=self.id))
        return self

    @property
    def location(self):
        return self._scene.from_game(self._at)

    @property
    def health(self):
        return self._health

    @health.setter
    def health(self, value):
        ask("creature_health", self._scene, id=self.id, value=float(value))
        self._health = float(value)

    def move_to(self, location, speed=1.0):
        """Walks there, finding its way like a mob does. Whether a way was found."""
        return ask("creature_move", self._scene, id=self.id, at=self._scene.to_game(location), speed=float(speed))

    def look_at(self, location):
        ask("creature_look", self._scene, id=self.id, at=self._scene.to_game(location))

    def teleport(self, location):
        ask("creature_teleport", self._scene, id=self.id, at=self._scene.to_game(location))
        self._at = self._scene.to_game(location)

    def damage(self, amount):
        ask("creature_damage", self._scene, id=self.id, amount=float(amount))

    def remove(self):
        ask("creature_remove", self._scene, id=self.id)
        self.alive = False

    def distance(self, other):
        there = other.location if hasattr(other, "location") else Vector(other)
        return self.location.distance(there)

    def __repr__(self):
        return "%s (%s)" % (self.name, self.kind)


class Object:
    """An object of the scene. Its children follow it."""

    def __init__(self, scene, data):
        self._scene = scene
        self.name = data["name"]
        self._parent = data.get("parent", "")
        self._rest = Vector(data["location"]), Vector(data["rotation"])
        self._location, self._rotation = Vector(data["location"]), Vector(data["rotation"])
        self.props = data.get("props", {})
        self.animation = Animation(scene)
        self.passengers = []
        self.front = "-Y"      # the axis that goes first when it drives
        self.radius = 4.0      # how near a player must be
        self.on_ground = False
        self.visible = True
        self._fall = 0.0
        self._sent = None
        self._back = None

    @property
    def parent(self):
        return self._scene.objects.get(self._parent)

    @property
    def location(self):
        return self._location

    @location.setter
    def location(self, value):
        self._location = Vector(value)

    @property
    def rotation(self):
        """In degrees."""
        return self._rotation

    @rotation.setter
    def rotation(self, value):
        self._rotation = Vector(value)

    @property
    def rotation_euler(self):
        """In radians, to read or to set as a whole."""
        return Vector(math.radians(v) for v in self._rotation)

    @rotation_euler.setter
    def rotation_euler(self, value):
        self._rotation = Vector(math.degrees(v) for v in value)

    @property
    def start_location(self):
        """Where it is in Blender."""
        return Vector(self._rest[0])

    @property
    def start_rotation(self):
        return Vector(self._rest[1])

    @property
    def driver(self):
        return self.passengers[0] if self.passengers else None

    @property
    def forward(self):
        """Where it faces."""
        axis = "XYZ".index(self.front[-1].upper())
        local = [0.0, 0.0, 0.0]
        local[axis] = -1.0 if self.front[0] == "-" else 1.0
        return _turn(_rotation(self._rotation), local)

    def reset(self):
        """As in Blender."""
        self._location, self._rotation, self._fall = self.start_location, self.start_rotation, 0.0

    def move_to(self, location, speed=2.0):
        """One step towards a place, in blocks per second. True once it is there."""
        way = Vector(location) - self._location
        step = speed * TICK
        self._location = Vector(location) if way.length <= step else self._location + way * (step / way.length)
        return way.length <= step

    def rotate_to(self, rotation, speed=90.0):
        """One step towards an orientation, in degrees per second. True once it is there."""
        self._rotation = Vector(_toward(a, b, speed * TICK) for a, b in zip(self._rotation, rotation))
        return all(abs(a - b) < 1e-9 for a, b in zip(self._rotation, rotation))

    def drive(self, speed, turn=0.0, up=0.0, gravity=True, step=1.1):
        """One step over the blocks of Minecraft: it climbs a step, falls, and stops at walls. Speeds in blocks per
        second, turn in degrees per second (positive to the left). False if something is in the way."""
        self._rotation.z += turn * TICK
        ahead = self.forward
        level = math.hypot(ahead.x, ahead.y) or 1.0
        by = Vector((ahead.x / level * speed * TICK, ahead.y / level * speed * TICK, up * TICK))
        if gravity and not up:
            self._fall = max(self._fall - 0.08, -3.0)
            by.z = self._fall
        else:
            self._fall = 0.0
        moved, self.on_ground = ask("move", self._scene, object=self.name, by=by, matrix=self._matrix(), step=step)
        self._location += moved
        if self.on_ground or (by.z > 0 and moved[2] < by.z - 1e-6):
            self._fall = 0.0
        return math.hypot(moved[0] - by.x, moved[1] - by.y) < 1e-3

    def jump(self, speed=8.0):
        """Throws it up, if it stands on something. For things that `drive`."""
        if self.on_ground:
            self._fall = speed * TICK + 0.08
            self.on_ground = False

    def mount(self, player):
        """The player sits on it: on a child named "seat" or "siege" if there is one, otherwise on its top."""
        return ask("mount", self._scene, object=self.name, player=player.id)

    def eject(self):
        for player in self.passengers:
            player.dismount()

    def send(self, other, message, *values):
        """Calls on_message(sender, message, ...) in the script of another object of the scene, at the next instant."""
        name = other.name if isinstance(other, Object) else str(other)
        self._scene.post(self.name, name, message, values)

    def broadcast(self, message, *values):
        """on_message in every other script of the scene."""
        for name in self._scene.scripts:
            if name != self.name:
                self._scene.post(self.name, name, message, values)

    def show_buttons(self, player, labels, title=""):
        """Buttons on the screen of the player; the one chosen calls on_button(player, label)."""
        ask("buttons", self._scene, player=player.id, object=self.name, labels=[str(label) for label in list(labels)[:8]], title=str(title))

    def talk(self, player, text, choices=(), name=None):
        """The object speaks: its name, a text, and what the player may answer; on_button(player, label) tells what was chosen."""
        ask("buttons", self._scene, player=player.id, object=self.name, labels=[str(c) for c in list(choices)[:6]] or ["\u25b6"],
            title=str(self.name if name is None else name), text=str(text))

    def face(self, location, front=-90.0):
        """Turns about its height to look at a place; its front is towards -Y."""
        dx, dy = location[0] - self.location[0], location[1] - self.location[1]
        if dx * dx + dy * dy > 1e-6:
            self.rotation = Vector((self.rotation[0], self.rotation[1], math.degrees(math.atan2(dy, dx)) - front))

    def carry_blocks(self, above=2):
        """The blocks on the object, and up to `above` blocks over it, leave the world and ride it. Returns how many."""
        return ask("carry", self._scene, object=self.name, matrix=self._matrix(), above=float(above))

    def drop_blocks(self):
        """What the object carries is put down where it is now. Returns how many blocks found room."""
        return ask("drop", self._scene, object=self.name)

    def emit_redstone(self, on=True, below=1):
        """A block of redstone appears under the place it has in Blender (and goes away with on=False)."""
        self._scene.world.redstone(Vector((self._rest[0][0], self._rest[0][1], self._rest[0][2] - below)), on)

    def particles(self, kind="flame", count=8, spread=0.2, speed=0.0):
        self._scene.world.particles(kind, self.location, count, spread, speed)

    def play_sound(self, sound, volume=1.0, pitch=1.0):
        """A sound of Minecraft ("block.piston.extend") or of a resource pack, at this object."""
        self._scene.world.play_sound(sound, self._location, volume, pitch)

    def distance(self, other):
        return self._location.distance(getattr(other, "location", other))

    def _matrix(self):
        """From where it is in Blender to where it is now: 3 rows of 4."""
        if not self.visible:
            return [0.0] * 12
        if self._location == self._rest[0] and self._rotation == self._rest[1]:
            return [1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0]
        now = _rotation(self._rotation)
        if self._back is None:
            self._back = tuple(zip(*_rotation(self._rest[1])))  # the inverse of a rotation
        turn = [[sum(now[r][k] * self._back[k][c] for k in range(3)) for c in range(3)] for r in range(3)]
        shift = self._location - _turn(turn, self._rest[0])
        return [v for r in range(3) for v in (*turn[r], shift[r])]

    def __repr__(self):
        return "<%s>" % self.name


class World:
    """Minecraft around. Places are in the coordinates of the scene."""

    def __init__(self, scene):
        self._scene = scene
        self.time = 0     # of the day, 0 to 24000
        self.raining = False

    def block(self, location):
        """The name of a block: "minecraft:stone"."""
        return ask("block", self._scene, at=self._scene.to_game(location))

    def set_block(self, location, block):
        ask("set_block", self._scene, at=self._scene.to_game(location), block=block)

    def power(self, location):
        """The redstone signal at a place, 0 to 15."""
        return ask("power", self._scene, at=self._scene.to_game(location))

    def play_sound(self, sound, location, volume=1.0, pitch=1.0):
        ask("sound", self._scene, sound=sound, at=self._scene.to_game(location), volume=volume, pitch=pitch)

    def command(self, text):
        """Any command, as the server would type it."""
        ask("command", self._scene, text=text)

    def spawn(self, kind, location, name=None, ai=True, yaw=0.0, look=None):
        """Makes a creature: "pig", "minecraft:zombie"... It stays when the scene stops. With look="a scene", it does
        what the creature does but has the look of that scene."""
        return Creature(self._scene, ask("spawn", self._scene, type=str(kind), at=self._scene.to_game(location), name=name, ai=bool(ai),
                                         yaw=float(yaw), look=look))

    def creatures(self, location=(0, 0, 0), radius=16.0, kind=None):
        """The creatures around a place (players are not), nearest first."""
        return [Creature(self._scene, data) for data in ask("creatures", self._scene, at=self._scene.to_game(location), radius=float(radius),
                                                           type=kind)]

    def particles(self, kind, location, count=8, spread=0.2, speed=0.0):
        """Particles such as "flame", "heart", "happy_villager", "cloud", "end_rod"."""
        ask("particles", self._scene, type=str(kind), at=self._scene.to_game(location), count=int(count), spread=float(spread), speed=float(speed))

    def redstone(self, location, on=True):
        """A block of redstone at a place, which powers what is around; on=False puts back what was there."""
        ask("redstone", self._scene, at=self._scene.to_game(location), on=bool(on))

    def explode(self, location, power=2.0):
        ask("explode", self._scene, at=self._scene.to_game(location), power=power)

    def shatter(self, name):
        """Breaks an object of this scene that "Breaks in Minecraft". False if it is broken already."""
        return bool(ask("shatter", self._scene, name=str(name)))

    def mend(self, name):
        """It is whole again."""
        return bool(ask("mend", self._scene, name=str(name)))


# ---------------------------------------------------------------- running


class ScriptTimeout(BaseException):
    pass


KEYS = ("moving_forward", "moving_backward", "turning_left", "turning_right", "jumping", "sneaking", "sprinting")


class Script:
    def __init__(self, scene, obj, name, code):
        self.scene, self.obj, self.name = scene, obj, name
        self.state = State()
        self.failed = False
        self.started = False
        self.near = set()
        self.power = 0
        self.pending = []   # (event, values) for the next instant
        self.quests = Quests(scene, self)
        self.ticks = 0
        tree = ast.parse(code, name)
        self.events = any(isinstance(node, ast.FunctionDef) and node.name.startswith("on_") for node in tree.body)
        self.code = compile(tree, name, "exec")
        self.sits = not any(word in self.code.co_names for word in ("clicked", "clicked_by"))
        self.values = {
            "__name__": name, "obj": obj, "animation": obj.animation, "state": self.state, "objects": scene.objects,
            "world": scene.world, "math": math, "random": random, "Vector": Vector, "dt": TICK, "print": self.print, "Creature": Creature,
            "quests": self.quests,
        }

    def print(self, *values, sep=" ", **_):
        ask("print", self.scene, object=self.obj.name, text=sep.join(map(str, values)))

    def call(self, name, *arguments):
        """A function of the script, with as many arguments as it takes."""
        function = self.values.get(name)
        if function is None:
            return False
        count = function.__code__.co_argcount if hasattr(function, "__code__") else len(arguments)
        function(*arguments[:count])
        return True

    def tick(self, now, players, power, clicks):
        obj, values = self.obj, self.values
        self.ticks += 1
        if self.ticks % 20 == 0 and "_quests" in self.state:
            self.quests.tick(players)
        near = sorted((p for p in players if p.location.distance(obj.location) <= obj.radius),
                      key=lambda p: p.location.distance(obj.location))
        driver = obj.driver
        values.update(time=now, players=players, power=power, powered=power > 0, clicked=bool(clicks),
                      clicked_by=clicks[0] if clicks else None, player_near=bool(near), driver=driver,
                      passengers=obj.passengers, player=driver or (near[0] if near else None))
        values.update(zip(KEYS, map(bool, driver.keys if driver else [0] * 7)))
        if not self.events:
            self.pending = []
            exec(self.code, values)
            if clicks and self.sits:
                self.sit(clicks)
            return
        if not self.started:
            self.started = True
            exec(self.code, values)
            self.call("on_start")
        for player in clicks:
            if not self.call("on_click", player):
                self.sit([player])
        names = {p.id for p in near}
        for player in near:
            if player.id not in self.near:
                self.call("on_enter", player)
        for player_id in self.near - names:
            self.call("on_leave", next((p for p in players if p.id == player_id), None))
        self.near = names
        if power != self.power:
            self.power = power
            self.call("on_redstone", power)
        pending, self.pending = self.pending, []
        for event, values in pending:
            self.call("on_" + event, *values)
        self.call("on_tick")

    def sit(self, players):
        """A seat is enough: no need to say what a click does."""
        if self.scene.seats.get(self.obj.name):
            for player in players:
                if player.id not in [p.id for p in self.obj.passengers]:
                    self.obj.mount(player)


IDENTITY = [1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0]


class Scene:
    def __init__(self, data):
        self.id = data["scene"]
        self.placement = data["placement"]
        self.frames = data.get("frames", 0)
        self.fps = data.get("fps", 24.0)          # of what is baked
        self.first_frame = data.get("start", 1)
        self.step = data.get("step", 1)
        self.last_frame = self.frame(max(0, self.frames - 1))
        self.clips = data.get("clips", {})
        self.world = World(self)
        self.objects = {}
        self.seats = {}
        self.scripts = {}
        self.began = None
        for item in data["objects"]:
            self.objects[item["name"]] = Object(self, item)
            self.seats[item["name"]] = item.get("seats", [])
        for item in data["objects"]:
            text = item.get("script")
            if text:
                try:
                    self.scripts[item["name"]] = Script(self, self.objects[item["name"]], text, data["texts"][text])
                except SyntaxError as error:
                    ask("error", self, object=item["name"], text="%s, line %s: %s" % (text, error.lineno, error.msg))
        self.restore(data.get("state") or {})

    def index(self, frame):
        return (frame - self.first_frame) / self.step

    def frame(self, index):
        return self.first_frame + index * self.step

    def _angle(self):
        a = math.radians(-self.placement[3])
        return math.cos(a), math.sin(a)

    def turn_to_game(self, v):
        c, s = self._angle()
        x, y, z = v[0], v[2], -v[1]
        return [c * x + s * z, y, -s * x + c * z]

    def to_game(self, location):
        k = self.placement[4]
        return [p + v * k for p, v in zip(self.placement, self.turn_to_game(location))]

    def from_game(self, at):
        c, s = self._angle()
        x, y, z = ((a - p) / self.placement[4] for a, p in zip(at, self.placement))
        x, z = c * x - s * z, s * x + c * z
        return Vector((x, -z, y))

    def post(self, sender, target, message, values):
        script = self.scripted(target)
        if script is not None and len(script.pending) < 256:
            script.pending.append(("message", (self.objects.get(sender, sender), message) + tuple(values)))

    def scripted(self, name):
        """The script that answers for an object: its own, or the one of what it belongs to."""
        while name:
            if name in self.scripts:
                return self.scripts[name]
            name = self.objects[name]._parent if name in self.objects else ""
        return None

    def save(self):
        out = {}
        for name, obj in self.objects.items():
            moved = obj._location != obj._rest[0] or obj._rotation != obj._rest[1]
            script = self.scripts.get(name)
            state = {}
            for key, value in (script.state if script else {}).items():
                try:
                    json.dumps(value)
                    state[key] = value
                except (TypeError, ValueError):
                    pass  # an object, a function: it does not outlive the world
            if moved or state or obj.animation._at:
                out[name] = {"location": obj._location, "rotation": obj._rotation, "state": state, "frame": obj.animation._told()}
        return out

    def restore(self, saved):
        for name, item in saved.items():
            obj = self.objects.get(name)
            if obj is None:
                continue
            obj._location, obj._rotation = Vector(item["location"]), Vector(item["rotation"])
            a = obj.animation
            a._at, a._rate, a._first, a._last, loop = item["frame"]
            a._loop, a._changed = bool(loop), True
            if name in self.scripts:
                self.scripts[name].state.update(item["state"])

    def tick(self, now, data):
        if self.began is None:
            self.began = now
        self.placement = data["placement"]
        self.world.time, self.world.raining = data["day"], data["rain"]
        for obj in self.objects.values():
            obj.animation._advance()
            obj.passengers = []
        players = [Player(self, p) for p in data["players"]]
        known = {p.id: p for p in players}
        for name, riders in data["riders"].items():
            if name in self.objects:
                self.objects[name].passengers = [known[r] for r in riders if r in known]
        for name, player, kind, value in data.get("events", []):
            script = self.scripted(name)
            if script is not None and player in known:
                script.pending.append((kind, (known[player], value)))
        clicks = {}
        for name, player in data["clicks"]:
            script = self.scripted(name)
            if script is not None and player in known:
                clicks.setdefault(script.obj.name, []).append(known[player])
        for name, script in self.scripts.items():
            if script.failed:
                continue
            try:
                with watched():
                    script.tick((now - self.began) * TICK, players, data["power"].get(name, 0), clicks.get(name, []))
            except ScriptTimeout:
                script.failed = True
                ask("error", self, object=name, text="%s: stopped, it ran for more than %g seconds without an end" % (script.name, MAX_SECONDS))
            except Exception as error:
                script.failed = True
                lines = [f.lineno for f in traceback.extract_tb(error.__traceback__) if f.filename == script.name]
                where = ", line %d" % lines[-1] if lines else ""
                ask("error", self, object=name, text="%s%s: %s: %s" % (script.name, where, type(error).__name__, error))
        return self.motions()

    def motions(self):
        """What moved since the last time."""
        out = []
        for name, obj in self.objects.items():
            item = {}
            matrix = [round(v, 6) for v in obj._matrix()]
            if matrix != (obj._sent or IDENTITY):
                obj._sent = matrix
                item["m"] = matrix
            if obj.animation._changed:
                obj.animation._changed = False
                item["a"] = obj.animation._told()
            if item:
                item["o"] = name
                out.append(item)
        return out


# ---------------------------------------------------------------- a script without an end


class watched:
    """Stops what never ends: the game would wait for it."""
    deadline = None

    def __enter__(self):
        watched.deadline = time.monotonic() + MAX_SECONDS

    def __exit__(self, *_):
        watched.deadline = None


def _watch(thread):
    while True:
        time.sleep(0.1)
        deadline = watched.deadline
        if deadline is not None and time.monotonic() > deadline and not _asking:
            watched.deadline = None
            ctypes.pythonapi.PyThreadState_SetAsyncExc(ctypes.c_ulong(thread), ctypes.py_object(ScriptTimeout))


def main():
    sys.stdout = sys.stderr  # what a library prints must not look like a message
    threading.Thread(target=_watch, args=(threading.get_ident(),), daemon=True).start()
    for line in iter(_in.readline, ""):
        message = json.loads(line)
        result = {"done": True}
        op = message["op"]
        if op == "load":
            scenes[message["scene"]] = Scene(message)
        elif op == "unload":
            scenes.pop(message["scene"], None)
        elif op == "save":
            result["states"] = {key: scene.save() for key, scene in scenes.items()}
        elif op == "tick":
            result["motions"] = motions = {}
            for key, data in message["scenes"].items():
                if key in scenes:
                    moved = scenes[key].tick(message["now"], data)
                    if moved:
                        motions[key] = moved
        _write(result)


if __name__ == "__main__":
    main()
