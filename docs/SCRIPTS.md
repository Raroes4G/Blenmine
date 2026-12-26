# Scripts of the objects

English · [Français](SCRIPTS.fr.md)

A Python script makes a Blender object move in the Minecraft world: a car, a plane, an elevator, a door, a trap. It
runs 20 times per second next to the world, **even when Blender is closed**.

## To begin

1. In Blender, select the object, then open the *Object* tab of the properties, *Minecraft* panel.
2. *New Script* offers Car, Plane, Elevator, Door, Trigger, Pushable Object, Sound or an empty Script. The pencil opens it.
3. Go back to the game with F8. While Blender is shown, the scripts of the scene wait.

The children of the object follow it. For an elevator or a vehicle that one walks on, also tick *Solid in
Minecraft* (Physics tab).

## Two ways to write

**Simple**: the whole script is read again at each tick.

```python
if moving_forward:
    animation.play(loop=True)
else:
    animation.stop()
```

**With events**: as soon as a function is called `on_...`, the rest of the script runs only once, at the start.

```python
def on_click(player):
    state.open = not state.open

def on_tick():
    obj.rotate_to(obj.start_rotation + (0, 0, 90 if state.open else 0), speed=180)
```

The possible functions: `on_start()`, `on_tick()`, `on_click(player)`, `on_enter(player)`, `on_leave(player)` (a
player comes within `obj.radius` blocks, or goes away), `on_redstone(power)`.

## What a script knows

| Name | Meaning |
|---|---|
| `moving_forward`, `moving_backward`, `turning_left`, `turning_right`, `jumping`, `sprinting` | The keys of the driver |
| `driver`, `passengers` | Who sits on it |
| `clicked`, `clicked_by` | A right click during this tick, and by whom |
| `player_near`, `player`, `players` | A player is near; the nearest one; all of them |
| `powered`, `power` | The redstone around and under the original place of the object, from 0 to 15 |
| `state` | What the script remembers, even after the world was closed. `state.speed` is 0 at first |
| `time`, `dt` | Seconds since the start; length of a tick (0.05) |
| `obj`, `objects["Wheel"]` | This object; another object of the scene |
| `obj.props["speed"]` | A custom property of the object in Blender |
| `math`, `random`, `Vector`, `print()` | `print` writes in the chat |

## The object

The axes are those of Blender: Z is up, the front is -Y (change `obj.front`, for example `"+X"`).

- `obj.location`, `obj.rotation` (in degrees), `obj.visible`
- `obj.start_location`, `obj.start_rotation`: as in Blender; `obj.reset()` goes back to them
- `obj.move_to((0, 0, 5), speed=2)`, `obj.rotate_to((0, 0, 90), speed=90)`: a step towards the goal, true once there
- `obj.drive(speed, turn, up=0, gravity=True)`: goes forward on the blocks, climbs steps, falls, stops at walls (false
  if something is in the way). In blocks and in degrees per second
- `obj.jump(8)` with `drive`; `obj.on_ground`
- `obj.mount(player)`, `obj.eject()`: the seat is a child whose name starts with `seat` or `siege`, otherwise the top
  of the object. Several seats make several places; the first one drives
- `obj.play_sound("block.piston.extend")`, `obj.distance(player)`

- `obj.carry_blocks(2)`: the blocks put on the object (and up to 2 blocks above) leave the world and travel with
  it; `obj.drop_blocks()` puts them down where it is, turned like it. No chests, no furnaces, no unbreakable blocks;
  512 blocks at most. If the world stops, they are put down
- `obj.emit_redstone(True, below=1)`: a block of redstone under the original place (`False` takes it away)
- `obj.particles("flame", 8)`, `obj.show_buttons(player, ["Up", "Down"], "Elevator")` (8 buttons at most)
- `obj.talk(player, "Hello!", ["Any work?", "Goodbye"], name="Merchant")`: a dialogue window; the answer comes in `on_button`
- `obj.face(player.location)`: turns towards a place (the front is -Y)
- `obj.send("Door", "open", 3)`, `obj.broadcast("alarm")`: a message to the scripts of the other objects

## Events

A script that defines functions `on_...` is called only when something happens:

| Function | When |
|---|---|
| `on_start()` | The scripts start |
| `on_tick()` | At each tick (20 times per second) |
| `on_click(player)` | A right click on the object; only once per press, even a long one |
| `on_enter(player)`, `on_leave(player)` | A player comes near the object, goes away |
| `on_redstone(power)` | The redstone signal changes |
| `on_button(player, label)` | A button of `show_buttons`, or an answer of `talk`, is chosen |
| `on_message(sender, message, *values)` | Another object sent a message |

## Minecraft Logic: nodes instead of Python

*Minecraft* panel of the object, *Nodes* line, **+** button: a node editor, *Minecraft Logic* (also in the
list of the editors). **Events** (on start, click, a player enters, redstone, button, message, every so many
ticks) lead to **actions** (move, glide to, turn, animation, set a block, sound, particles, tell,
give, take, effect, teleport, spawn a creature, redstone, carry blocks, message, buttons,
command, explode, remember) and to **questions** (by chance, every other time, the player has, is, the block is), which
have a *Yes* output and a *No* output. The nodes write an ordinary script, "Logic <name>.py", given to the object:
reading it is a way to learn Python.

For a **character**: *Dialogue* (up to four answers, each with what follows), *Trade*, *Quest: Give*, *Quest: How Far?*,
*Face the Player*, *Boss Comes*. The button with a person, next to the **+**, makes a complete example to change.

## The animation

- `animation.play()` plays the timeline once, for this object and its children only; `loop=True` repeats it
- `animation.play("drive")` plays a **marker** of the timeline: from this marker to the next one
- `animation.play(start=10, end=40)`, `speed=2`, `speed=-1` (backwards)
- `animation.stop()`, `animation.pause()`, `animation.playing`, `animation.frame`, `animation.clips`

Asking again for what is already playing changes nothing: it can be written in a script that is read at each tick.

## The players and the world

- `player.name`, `player.location`, `player.message("above the hotbar")`, `player.say("in the chat")`,
  `player.push((0, 0, 10))`, `player.teleport((0, 0, 1))`
- `world.block((0, 0, 0))`, `world.set_block((0, 0, 0), "stone")`, `world.power((0, 0, 0))`
- `world.play_sound(name, place)`, `world.explode(place, 2)`, `world.command("summon pig")`, `world.time`, `world.raining`
- `world.shatter("Wall")`, `world.mend("Wall")`: breaks, or repairs, an object of the scene that *Breaks in Minecraft*
- `player.give("diamond", 3)`, `player.count("diamond")`, `player.has("emerald", 2)`, `player.take("emerald")`,
  `player.held`, `player.health`, `player.heal(4)`, `player.damage(2)`, `player.effect("speed", 10, 1)`
- `world.spawn("pig", place, name="Rosa", ai=True, look="Dragon")`: a creature, which stays when the scene stops (64
  per scene at most). With `look`, it looks like the scene "Dragon" and still behaves like the mob
- `world.creatures(place, 16, "pig")`: the creatures around. A creature: `c.location`, `c.health`, `c.move_to(place)`,
  `c.look_at(place)`, `c.teleport(place)`, `c.damage(2)`, `c.remove()`, `c.distance(player)`
- `world.particles("heart", place, 10)`, `world.redstone(place, True)`

Places are in the coordinates of the scene, as in Blender.

### Quests

`quests` keeps, for each player, what they are asked; it is saved with the world and known to the whole scene.

- `quests.start(player, "Emeralds", "item", "emerald", 5, reward="diamond", reward_count=1, text="bring 5 emeralds")`. The kind
  is `"item"` (bring), `"kill"` (beat creatures) or `"place"` (go near an object of the scene). `again=True`: it can be done again.
- `quests.check(player, "Emeralds")` answers `"none"`, `"going"`, `"finished"` (this very time: the items are taken and the reward
  given) or `"done"`.
- `quests.progress(player, name)`: `(done, asked)`. `player.kills("zombie")`: how many the player has beaten since the world began.

## Errors and safety

- An error is shown in the chat with its line number. That script stops, the others go on. It starts again when
  the scene is opened then closed in Blender.
- A script that runs for more than 2 seconds without ending is stopped.
- A script can do **anything on the computer** that runs the world, like a program. Those you write in
  Blender are allowed by themselves. Those that come from another world, a file or another player wait
  for your consent: `/blenmine scripts allow <scene>`.
