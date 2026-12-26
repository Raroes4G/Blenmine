# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The Python scripts given to objects: which object has which, and what they need to know of the scene. They do not run
here but next to the world (`blendermine_scripts.py`), so they go on without Blender."""
import hashlib
import json
import math

import bpy
import mathutils
from bpy.app.handlers import persistent

from . import link

SEATS = ("seat", "siege", "siège")
MAX_OBJECTS = 2000
REFERENCE = "blendermine_reference"

_first_seen = {}   # text -> hash of what it was when it came, with a file
_sent = None
_watched = None


def digest(code):
    return hashlib.sha256(code.encode("utf-8")).hexdigest()


def _clips(scene):
    """A marker starts a clip, which lasts until the next marker."""
    markers = sorted(scene.timeline_markers, key=lambda m: m.frame)
    clips = {}
    for marker, after in zip(markers, markers[1:] + [None]):
        end = after.frame - 1 if after is not None else scene.frame_end
        clips[marker.name] = [marker.frame, max(marker.frame, end)]
    return clips


def _bounds(obj, depsgraph):
    """Of the object and what belongs to it: low x, y, z, high x, y, z."""
    low, high = [math.inf] * 3, [-math.inf] * 3
    for item in (obj, *obj.children_recursive):
        if item.type not in {'MESH', 'CURVE', 'SURFACE', 'META', 'FONT'}:
            continue
        item = item.evaluated_get(depsgraph)
        for corner in item.bound_box:
            at = item.matrix_world @ mathutils.Vector(corner)
            low = [min(a, b) for a, b in zip(low, at)]
            high = [max(a, b) for a, b in zip(high, at)]
    if low[0] > high[0]:
        at = obj.matrix_world.translation
        return [v - 0.5 for v in at] + [v + 0.5 for v in at]
    return low + high


def _props(obj):
    out = {}
    for key in obj.keys():
        value = obj[key]
        if not key.startswith("blendermine") and isinstance(value, (bool, int, float, str)):
            out[key] = value
    return out


def _message(scene, depsgraph, owners):
    """What Minecraft needs to run the scripts. `owners`: key of an instance -> its object, when they differ."""
    ours = [obj for obj in scene.objects if obj.blendermine_script is not None]
    if not ours:
        return {"type": "scripts", "texts": {}, "objects": [], "owners": {}, "clips": {}}
    objects = []
    for obj in scene.objects[:MAX_OBJECTS]:
        if obj.get(REFERENCE) or obj.get("blendermine_ground"):
            continue
        matrix = obj.matrix_world
        item = {"name": obj.name_full, "parent": obj.parent.name_full if obj.parent else "",
                "location": [round(v, 6) for v in matrix.translation],
                "rotation": [round(math.degrees(v), 5) for v in matrix.to_euler('XYZ')]}
        if obj.blendermine_script is not None:
            item["script"] = obj.blendermine_script.name
            item["bounds"] = [round(v, 4) for v in _bounds(obj, depsgraph)]
            item["seats"] = [[round(v, 4) for v in child.matrix_world.translation]
                             for child in sorted(obj.children_recursive, key=lambda o: o.name)
                             if child.name.lower().startswith(SEATS)]
            props = _props(obj)
            if props:
                item["props"] = props
        objects.append(item)
    return {"type": "scripts", "objects": objects, "owners": owners, "clips": _clips(scene),
            "texts": {obj.blendermine_script.name: obj.blendermine_script.as_string() for obj in ours}}


def send(scene, depsgraph, owners, again):
    """In a flush: what changed since the last one."""
    global _sent
    if again:
        _sent = None
    data = _message(scene, depsgraph, owners)
    text = json.dumps(data, sort_keys=True)
    if text == _sent or _sent is None and not data["objects"]:
        return
    _sent = text
    _trust()
    link.send(data)


def _look():
    for text in bpy.data.texts:
        if text.name not in _first_seen:
            _first_seen[text.name] = digest(text.as_string())


def _trust():
    """What was typed here, by the player, may run in their own world. What came with a file waits for their word."""
    _look()
    known = [digest(text.as_string()) for text in bpy.data.texts]
    known = [code for code, text in zip(known, bpy.data.texts) if _first_seen[text.name] != code]
    if known:
        link.send({"type": "scripts_trusted", "hashes": known})


def changed():
    """Typing a script, or moving a marker, does not go through the dependency graph. True if it happened."""
    global _watched
    _look()
    scene = bpy.data.window_managers[0].windows[0].scene
    used = {obj.blendermine_script for obj in scene.objects} - {None}
    now = {text.name: digest(text.as_string()) for text in used}
    if used:
        now[""] = [(m.name, m.frame) for m in scene.timeline_markers]
    before, _watched = _watched, now
    return before is not None and before != now


@persistent
def _loaded(*_):
    global _watched, _sent
    _first_seen.clear()
    _watched = _sent = None
    _look()


# ---------------------------------------------------------------- ready-made scripts

_HEAD = {
    True: "# Ce script tourne dans Minecraft, 20 fois par seconde. Z est la hauteur, l'avant d'un objet est -Y.\n"
          "# Tout ce qu'il peut faire : docs/SCRIPTS.fr.md\n",
    False: "# This script runs in Minecraft, 20 times per second. Z is up, the front of an object is -Y.\n"
           "# Everything it can do: docs/SCRIPTS.md\n",
}

TEMPLATES = {
    'BALL': ("Objet qu'on pousse", "Pushable Object", '''
# A ball, a crate: it falls, rolls when it is pushed and bounces off the walls.
PUSH = 9          # blocks per second
SLOW = 0.96       # what it keeps of its speed at each tick
BOUNCE = 0.5      # what it keeps of it against a wall
obj.radius = 1.6  # at this distance, a player pushes it

if player is not None and player_near:
    away = obj.location - player.location
    obj.rotation = (0, 0, math.degrees(math.atan2(away[0], -away[1])))
    if state.speed < PUSH / 2:
        obj.play_sound("entity.slime.squish", 0.5)
    state.speed = PUSH

state.speed *= SLOW
if abs(state.speed) < 0.05:
    state.speed = 0
if not obj.drive(state.speed):
    state.speed *= -BOUNCE
'''),
    'SOUND': ("Son", "Sound", '''
# A sound in a loop near the object, and another one on a click. Every sound of the game and of the resource packs works.
SOUND = "block.beacon.ambient"
EVERY = 4         # seconds
CLICK = "block.bell.use"

def on_tick():
    if player_near and time >= state.next:
        state.next = time + EVERY
        obj.play_sound(SOUND)

def on_start():
    state.next = 0

def on_click(player):
    obj.play_sound(CLICK)
'''),
    'CAR': ("Voiture", "Car", '''
# Right click to get in, Shift to get out.
# A child object whose name starts with "seat" gives the place of the driver.
SPEED = 10        # blocks per second
TURN = 110        # degrees per second

wanted = 0
if moving_forward:
    wanted = SPEED
elif moving_backward:
    wanted = -SPEED / 2

state.speed += (wanted - state.speed) * 0.1       # it speeds up and brakes gently
turn = TURN * (turning_left - turning_right) * min(1, abs(state.speed) / 3)
if state.speed < 0:
    turn = -turn
if not obj.drive(state.speed, turn):
    state.speed = 0                               # a wall

# A marker "drive" on the timeline: what follows it is the animation of the wheels
if "drive" in animation.clips:
    if abs(state.speed) > 0.2:
        animation.play("drive", loop=True)
    else:
        animation.pause()

if clicked:
    obj.mount(clicked_by)
'''),
    'PLANE': ("Avion", "Plane", '''
# Right click to get in. In flight: space to go up, Ctrl (sprint) to go down.
SPEED = 18

wanted = SPEED if moving_forward else 0
state.speed += (wanted - state.speed) * 0.05
flying = state.speed > 8
up = 6 * (jumping - sprinting) if flying else 0
side = turning_left - turning_right
obj.drive(state.speed, 70 * side if state.speed > 1 else 0, up=up, gravity=not flying)

# it leans into the turns
obj.rotation.y += (-20 * side * flying - obj.rotation.y) * 0.1

if clicked:
    obj.mount(clicked_by)
'''),
    'LIFT': ("Ascenseur", "Elevator", '''
# Right click, or redstone, to go up and then down. The object must be solid (Physics tab).
HEIGHT = 8
SPEED = 3

def on_click(player):
    state.up = not state.up
    obj.play_sound("block.piston.extend")

def on_redstone(power):
    state.up = power > 0

def on_tick():
    obj.move_to(obj.start_location + (0, 0, HEIGHT if state.up else 0), speed=SPEED)
'''),
    'DOOR': ("Porte", "Door", '''
# Opens with a right click, with redstone, or when a player comes near (AUTOMATIC = True).
# It turns around the origin of the object: put it on the hinges.
AUTOMATIC = False
ANGLE = 90

def on_click(player):
    state.open = not state.open
    obj.play_sound("block.wooden_door.open" if state.open else "block.wooden_door.close")

def on_redstone(power):
    state.open = power > 0

def on_enter(player):
    if AUTOMATIC:
        state.open = True

def on_leave(player):
    if AUTOMATIC:
        state.open = False

def on_tick():
    obj.rotate_to(obj.start_rotation + (0, 0, ANGLE if state.open else 0), speed=180)
'''),
    'TRIGGER': ("Déclencheur", "Trigger", '''
# Plays the animation of the timeline with a right click, with redstone, or when a player comes near.
# Take out the words you do not want.
obj.radius = 4

if clicked or powered or player_near:
    animation.play()
'''),
    'EMPTY': ("Script", "Script", '''
if moving_forward:
    animation.play(loop=True)
else:
    animation.stop()
'''),
}

# The templates are in English; these lines take their place when Blender is in French, the longest first.
_FRENCH = {
    '# A sound in a loop near the object, and another one on a click. Every sound of the game and of the resource packs works.':
        "# Un son joué en boucle près de l'objet, et un autre au clic. Tous les sons du jeu et des packs de ressources marchent.",
    '# Plays the animation of the timeline with a right click, with redstone, or when a player comes near.':
        "# Joue l'animation de la timeline d'un clic droit, avec la redstone, ou quand un joueur s'approche.",
    '# Right click, or redstone, to go up and then down. The object must be solid (Physics tab).':
        "# Clic droit, ou redstone, pour monter puis redescendre. L'objet doit être solide (onglet Physique).",
    '# Opens with a right click, with redstone, or when a player comes near (AUTOMATIC = True).':
        "# S'ouvre d'un clic droit, avec la redstone, ou quand un joueur s'approche (AUTOMATIC = True).",
    '# A marker "drive" on the timeline: what follows it is the animation of the wheels':
        '# Un marqueur "roule" sur la timeline : ce qui suit est l\'animation des roues',
    '# A ball, a crate: it falls, rolls when it is pushed and bounces off the walls.':
        '# Un ballon, une caisse : il tombe, roule quand on le pousse et rebondit sur les murs.',
    '# A child object whose name starts with "seat" gives the place of the driver.':
        '# Un objet enfant dont le nom commence par "siege" donne la place du conducteur.',
    '# Right click to get in. In flight: space to go up, Ctrl (sprint) to go down.':
        '# Clic droit pour monter. En vol : espace pour monter, Ctrl (sprint) pour descendre.',
    '# It turns around the origin of the object: put it on the hinges.':
        "# Elle tourne autour de l'origine de l'objet : mettez-la sur les gonds.",
    '# Right click to get in, Shift to get out.':
        '# Clic droit pour monter, Maj pour descendre.',
    '# what it keeps of its speed at each tick':
        "# ce qu'il garde de sa vitesse à chaque instant",
    '# at this distance, a player pushes it':
        '# à cette distance, un joueur le pousse',
    '# Take out the words you do not want.':
        '# Enlevez les mots dont vous ne voulez pas.',
    '# what it keeps of it against a wall':
        "# ce qu'il en garde contre un mur",
    '# it speeds up and brakes gently':
        '# elle accélère et freine doucement',
    '# it leans into the turns':
        '# il se penche dans les virages',
    '# degrees per second':
        '# degrés par seconde',
    '# blocks per second':
        '# blocs par seconde',
    '# seconds':
        '# secondes',
    '# a wall':
        '# un mur',
    '"drive"':
        '"roule"',
}


def create(obj, kind, french):
    names = TEMPLATES[kind]
    text = bpy.data.texts.new("%s.py" % names[0 if french else 1])
    code = names[2]
    if french:
        for line, translated in _FRENCH.items():
            code = code.replace(line, translated)
    text.from_string(_HEAD[french] + code)
    text.cursor_set(0)
    _first_seen[text.name] = ""  # made by a button of Blenmine: as good as typed
    obj.blendermine_script = text
    return text


def register():
    bpy.app.handlers.load_post.append(_loaded)


def unregister():
    if _loaded in bpy.app.handlers.load_post:
        bpy.app.handlers.load_post.remove(_loaded)
