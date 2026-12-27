# Architecture of Blenmine

English · [Français](ARCHITECTURE.fr.md)

## The idea

Blender reaches the system through a layer named GHOST: one implementation for Windows, one for macOS, two for Linux.
Blenmine adds one: **Minecraft**. For Blender, Minecraft is the operating system. It opens its windows there
and gets the mouse and the keyboard from it. All the rest of Blender is unchanged.

```
Minecraft (Java)                                  blendermine-blender.exe
  BlenderScreen   <-- pictures (shared memory) ---  GHOST_WindowMinecraft
                  --- mouse, keyboard ----------->  GHOST_SystemMinecraft
  Studio          <-- meshes, animations ---------  blendermine_bridge (Python)
                  --- open, save ---------------->        (local TCP, with a token)
  SceneServer     --- files of the world, players
```

## Why a separate process

Loading Blender into the process of Minecraft was ruled out:

- Blender relies on a global state and calls `exit()`: it could not be closed without closing the game;
- a crash of Blender or of an add-on would take Minecraft and the world with it;
- its memory allocator replaces the one of the whole process, hence the one of Java.

The cost is one copy of the picture per frame. It is asynchronous and did not bring the game under 55 to 60 frames per
second in the tests, on an integrated graphics processor.

Other ways that were ruled out: rebuilding Blender in Java (it would no longer be Blender), capturing its Windows window (focus, menus
and cursor do not follow), a plain import/export (no editing in the game).

## The parts

| Folder | Role |
|---|---|
| `blender/ghost/` | The Minecraft platform of GHOST |
| `blender/source/` | The invisible window where Blender draws the game, and saving without the blocks |
| `blender/patches/` | The six small changes to files of Blender: platform, blocks hidden outside of the MC Viewport, MC Viewport, shadows, engine of the objects in the game, light volume without its frame |
| `blender/build_blender.ps1` | Compiles these files and links Blender with the libraries of the existing build |
| `blender/addon/` | The Python bridge: follows the scene, sends it, works out the animations, saves |
| `mod/core/` | Java 17, without Minecraft: sessions, protocols, scene model, storage, rules of the server |
| `mod/fabric-26.3/` | The adapter: screen, rendering, commands, network, mixins |

## Pictures and input

A session folder contains `control.bin` (state of the windows, queue of inputs, cursor) and one picture per window, in
three copies so that Minecraft never reads a frame that is being written.

Blender draws into a texture of its own, read back without waiting for the graphics card. Minecraft copies it into its own and
shows it with an **opaque** pipeline: the 3D views of Blender leave an alpha of zero, which the pipelines of the game
take for "draw nothing".

Keys are passed by physical position; the platform works out the character from the keyboard layout.

Nobody sees the process of Blender, so it must never stay behind. It is started with `--console-crash-handler`: a crash writes its log and ends, without a window
(when the graphics driver is what crashed, that window crashes it again and Blender is stuck). `GHOST_SystemMinecraft` adds a guard, on a thread of its own: a second crash while
the first is told, or a minute stuck after Minecraft is gone, ends the process; a save that is still working is left to finish. `:core:crashProbe` checks all this.

## Data

A message is a JSON followed by binary data. The same format serves the link with Blender, the file `display.bmd` and
the network of the game.

After a change, only the objects concerned are sent again. Animations are worked out by Blender (matrices for each
frame, positions of the vertices on 16 bits) and played back by Minecraft: constraints, modifiers and armatures
thus give the exact result of Blender, without Blender running.

Axes: `(x, y, z)` in Blender becomes `(x, z, −y)` in Minecraft.

## Scenes and saving

`scene.blend` and `display.bmd` are written only if the player saves. Otherwise, the server keeps what it shows in
memory only. The bridge counts the changes of the scene (`sync.state.revision`): the world is up to date when the
number saved is the current number. What comes from Minecraft (blocks, sky, sun) does not count.

## The world in Blender

`WorldFeed` compiles the sections around the player with the compiler of Minecraft, hence with the resource packs,
the fluids and the biome colors, and sends them to `terrain.py`. They are *runtime* data: Blender does not write
them, undo does not touch them, and a patch hides them from ordinary 3D views.

Three choices come from measurements in a forest: far leaves are solid, near leaves have a material with an
opaque shadow, and the shadows of EEVEE are four times less fine in the MC Viewports. Faces with holes are
moved by 3 mm: EEVEE shows two faces that coincide exactly in black, such as the sides of a grass block.

## The game drawn by Blender (F9)

A window of Blender, invisible, contains an MC Viewport in *Rendered* mode that follows the eyes of the player. Any engine
that can draw a 3D view will do. It opens only once the world has arrived.

The picture is always a little late. So Minecraft works out the depth of the world of now, finds where each
point was in the picture of Blender (`GameView`, `game.fsh`), then draws the rest over it.

## Solid objects

`core/solid` keeps the triangles of the solid objects, animated or not, on the server side and on the client side.

- Movement: `LevelMixin` adds collision shapes, `EntityMixin` slopes and objects that move.
- Projectiles and looks: `Level.clip` also casts the ray on the triangles and returns a `MeshHit`.
- Paths of the mobs: `Triangles.cell` says whether a cell is free, a floor or a wall. `PathfindingContextMixin` gives it to the
  path finder; `WalkNodeEvaluatorMixin` refuses to go through a wall thinner than a block.

## Scripts

`blendermine_scripts.py` runs in a separate Python process, the one shipped with Blender, started by the server of the world
(`ScriptServer`). At each tick, Minecraft sends a line of JSON (players, keys, redstone, clicks), answers the
questions (`ScriptWorld`), then gets what moved. It waits for 25 ms at most; an endless script is interrupted.

`Motion` keeps, on both sides, the matrix of each object at the tick before and at this one, and its place in the timeline.
Drawing, collisions and seats read the same thing, which avoids jitter. A seat is an invisible
vanilla entity: `EntityMixin` places its passenger from the object, not from the network.

`ScriptTrust` remembers the fingerprints of the allowed scripts in the folder of the user, never in the world.

## MC Renderer

`engine.py` declares the engine. In the game, `SceneRenderer` draws the objects normally, then a second time with the
colors of Blender's picture, at the same place; after the end of the rendering if a shader pack is active. For F12 and the
3D view, `Picture` has the world drawn once more from Blender's camera, like the panoramas of the game.

The engine of the objects (`Scene.blendermine_content`) draws in the hidden window of F9. EEVEE is there in *Material Preview*;
another one takes the place of MC Renderer there (patch 0005, `blendermine_content_engine`). For F12 and the 3D view, `Picture`
first aims this window from the camera (`GameView.aim`), waits for its picture, then puts it on the objects. EEVEE and
Workbench draw without a pause to the end; the others must say "Done" (`mc_done`). Blender pauses the views of
Cycles during a render: `blendermine_keep_drawing` wakes that one up.

## Minecraft's light without F9

`LightField` reads the light of the blocks in the box of each object, twice a second, and makes a small image of it: the
layers side by side, and the place of the box in the first row. `scene.fsh` looks up the light of each pixel there, between the
eight cells around, on the side of the face that is seen; solid blocks do not count. An object in an even light has no
image. A shader pack knows light at the vertices only: `ShadedBuffer` writes it there, and cuts up large triangles.

## Materials in the game, without F9

- Images: `Packer` keeps each one compressed, and once for the whole game; `ImageTexture` makes them ready on another thread and gives them to the graphics card one by one; `Canvases` keeps a picture for each size it is drawn in. `Machine` decides on light mode, `light.py` applies it in Blender without a trace in the project or the preferences.
- `looks.py` reads the material: a number goes as a number; an image, even one passed through simple nodes, is worked out again at once (`Reader`,
  `compose`): surface = roughness in red, metal in green, occlusion in blue; relief; glow; color and opacity. The rest raises `Painted` and goes
  through `textures.py` (Cycles, UV *Minecraft*). Only links are painted there: the numbers of the *Principled* remain numbers.
  The way the image is laid (UV, *Mapping*) is written into the UVs of the meshes (`extract.mesh_arrays`).
- `SceneModel.Finish` carries what is not in `Material`. Scenes from before 0.9 have default values only.
- `Surfaces`: the game, or the pack, first draws the object matt; `surface.fsh` (`OVER`) goes over the same place and reads the picture and the
  depth again: it keeps the lit color and the shadows, adds occlusion, relief, reflections, coat, glow. What one sees through is drawn there in
  full, after the water. With a pack, all this comes after it, hence in its final colors.
- `Probes`: the world seen from the middle of four objects at most, one side at a time, with the machinery of the mirrors (`Views.take`), then unfolded into an
  image for six roughnesses (`probe_map.fsh`, `probe.glsl`). The distance is kept in the alpha, so that what is near is reflected in the right place.

## Minecraft's light in EEVEE

`LightVolume` sends, for the blocks around the scene, the light of the lamps and the share of visible sky worked out by the
game. `terrain._apply_light` makes of it the data of an already baked *Volume Probe* (`blendermine_light_volume`): the light of the
lamps is the local irradiance, the share of sky is the visibility of distant light, and their slopes give the
direction. So EEVEE lights all that is inside, reflections included. The blocks already carry their light: their material
takes it away in this volume, so that it does not count twice. Blender's lamps light the blocks through invisible blocks of
light: near them, `LightVolume` works it out again without these blocks.

`Creatures` captures the models of the creatures by answering to their own rendering; there, the faces of items and blocks have the
texture of their own image rather than of the atlas. They are visible in the MC Viewports, and
only through their shadows in the window of the game, where Minecraft draws them. Workbench ignores *visible_camera*: these doubles are hidden there.
Each move of a creature restarts Cycles: in the window of the game, they wait until the view changes, or 10 seconds (`terrain.HOLD`), then twice as long each time.

## Water

`water.py` declares the settings (`World.blendermine_water`) and sends their values of the moment (`water`); baking an animation
adds a column for each setting that changes. `core/water` reads them: `Water` gives the values at an instant, `WaterState` the waves,
a sum of six sines, and `Shore` says how open the water is at a corner of a block. The drawing, the physics of the client and that of the
server use these same classes with the time of the world, so they agree without sending each other anything.

What advances with time (phase of the waves, drift of the current) is a sum, not a speed multiplied by the time: changing
the speed with keyframes does not make the waves jump.

- Drawing: `FluidRendererMixin` (and its twin for Sodium) takes the water concerned out of the sections. `WaterMesh` makes its faces again with
  the code of Minecraft; `WaterRenderer` draws them over a copy of the picture and of the depth (`water.fsh`). The main
  pass of Minecraft is cut in two for that. With a shader pack, the water comes after it.
- Physics: `Waters.surface` gives the real height of the water. `EntityFluidInteractionMixin`, `AbstractBoatMixin` and `CameraMixin`
  put it in the place of the height of the block; `Waters.push` adds current, viscosity and buoyancy.
- Flood: `Flood` works out, by tiles of 64 blocks and from the blocks alone, the distance of each place to the sea; `Shores` does
  a little of it at each tick, on each side. `WaterState.open` gets from it the height left to high waves.
- The water of the world keeps a share of its depth: `Shore.fall` says, at each corner of a block, how far the surface may go down, and
  `WaterState.held` softens the wave before that. For water that the sea does not reach, the limit also holds upwards. The same formula is
  in `water.glsl` and in `water.py` (`_held`), with these two numbers in `Room`.
- What the flood fills and breaks (`Deluge`): everything is worked out once for the whole duration (`Story`: the timeline, or the waves
  since the save), by squares of 128 blocks, from the blocks as they are without the wave. The state at an instant is only a
  comparison of dates: so going back undoes everything, and client and server find the same thing without talking to each other.
  1. The water goes from block to block from the sea (a walk by increasing dates), if nothing separates two blocks and if the wave is high
     enough there at that moment. `Kinds` says which faces a block closes, from its shape. A weak block gives way when the wave is strong enough.
  2. What has no support any more falls: each block holds as long as its best support.
  3. Between floors and ceilings, the overflow height of each place (*priority flood*) gives the hollows. Level of the water:
     `min(max(wave, rest), rise)`, where `rise = floor + speed * (time - start)`. This speed is that of the filling: once the
     hollow is full, `rise` catches up with the wave at 24 blocks per second (`Deluge.Result.risen`), otherwise the water that passes over it later would have a
     hole. The same formula is in `water.vsh`, `Waters.surface` and the Blender nodes (`water.py`): change all four together.
     A pond is a place like any other, its floor is its surface; where the sea arrives, its own waves fade (`WaterState.calm`).
  4. `MeshWalls` makes walls between the middles of the blocks from the triangles of a scene, and cuts the surface of a basin to an eighth of a block.
- The water leaves from the columns within a block of the middle of the sea, and from the edge of the square when the sea is outside (`Deluge.enters`): a
  narrow river sometimes has no column at distance zero. As long as a square is not known, its water follows the waves of enclosed water,
  and the square next to it draws the side of its own (`edges` in `WaterMesh.flood`).
- `Deluges` runs these computations aside, unknown squares first, and does them again when the blocks, the meshes or the waves change. `Wrecks` breaks and puts back the blocks on
  the server; it keeps each block with its content, also in `blendermine/flood.nbt`, and puts everything back when the world closes.
  Since the world is paused behind Blender, `ClientWrecks` shows the state of the timeline in the level of the client only, and `Picture`
  waits until everything is ready before each frame of a render.
- Closed objects (`Hulls`): objects that touch each other are turned into cubes of 0.1 block in the axes of the largest one; what cannot be reached
  from outside is the inside. The shaders read these cubes in an image (`HullView`, `dry()` in `water.glsl`), and so does Blender
  (`HullFeed`, `mc_hulls`). The walls through which one sees the water from a dry place are separate faces.
- Boats: `Waters.sail` acts between Minecraft's braking and the movement, on the side that decides on the motion. The boat is braked
  relative to the moving water (`WaterState.carry`), slides on the slope and follows the surface. `Waters.lean` works out its lean
  on each client; `EntityRenderDispatcherMixin` applies it to the boat and its passengers. Nothing goes through the network.
- Blender: `WorldFeed` sends the water separately, with the openness in the alpha of *Glow*. The material `Minecraft Water` makes the
  waves again in nodes, by displacement. With F9, `mc_water` gives the time of the waves of the game.

## What else a scene does ("extras")

`extras.py` sends one `extra` message per kind (`kind`), only when it changes; `SceneModel.extra(kind)` keeps it,
writes it with the scene and gives it to everyone. The server keeps the model of each scene (`SceneServer.shown`, `extras`).

| Kind | Made by | Read by |
|---|---|---|
| `shadows` | `ambiance.py` | `ObjectShadows`: the objects seen from the sun in a depth map, then each pixel of the world darkened from the depth of the game (between two passes, like the water) |
| `sun` | `ambiance.py` (sampled while baking) | `SceneSun`: the clock of the dimension, through the inverse of the curve of `day.json` (`SunTime`) |
| `sky` | `ambiance.py`: equirectangular render of the World by Cycles, in a timer | `Ambiance.drawSky` instead of `SkyRenderer.render` |
| `post` | `ambiance.py`: a copy of the compositor without its "spatial" nodes, rendered on a 32³ table of colors; the other nodes are read | `Ambiance.drawPost` after the world is rendered |
| `dig` | `extras.py`: face attribute `blendermine_cell` set on import | `Voxels.dug`, `SceneBlocks.build` |
| `clips` | `bake.py`: markers, or actions played after the timeline (`Animation.total` > `frames`) | `Worn.frame` |
| `look` | `gameplay.py`: the box of the scene | `Hitboxes`, `LivingEntityMixin.getDimensions` |
| `item` | `gameplay.py` | `SurvivalItems`: command, data pack of recipes, placing and taking back, `SolidScene` |
| `cutscene` | `gameplay.py` (camera sampled while baking, text strips of the VSE) | `SceneCutscenes` (triggers), `Cutscenes` (camera, fades, subtitles) |
| `particles` | `gameplay.py`: points drawn on the emitter | `SceneParticles` |
| `glow` | `ambiance.py`: the lamps and their color | `ColorLights`: the light of each lamp goes from block to block in a field of colors, then the picture of the game is tinted where a lamp is what lights it |
| `physics` | `physics.py`: the active Rigid Bodies at rest, what is put on them, the constraints | `Physical` (both sides), `PhysicsServer` |
| `breakable` | `physics.py`: the objects that break; their pieces are ordinary meshes, with a null matrix | the same |
| `ropes` | `ropes.py`: the line of the curves, without their thickness | `Rope`, `Ropes` (the movement is worked out on the player's side), `Holding` (the server: neither falling nor flying) |
| `zones` | `zones.py`: the box of the object and its settings; the sound goes as `sound` | `Zones`: the environment attributes of the game (`EnvironmentAttributeProbeMixin`), `Ambiance` for the colors, `SceneSounds` |
| `views` | `views.py`: the mirror or screen materials, and their camera | `Views` |

The renders and bakes that Blender does for this (sky, table of colors, procedural textures) take place in a timer,
never in a handler of the dependency graph. The bake, on saving, is followed by a `flush`: what it
found goes with the save.

## Physics and breaking

`core/physics` is a small engine: convex hulls (`Hull`), contacts by separating axes (`Narrow`), sequential impulses with a
damped spring for what overlaps, sleep by groups (`Dynamics`). Three steps per tick, on the thread of the server.
`PhysicsServer` has one simulation per dimension, so that the objects of all scenes touch each other; `Nature` gives it the blocks
(joined into large boxes: nothing trips between two blocks), the creatures, the water and the explosions, and the triangles of the solid
objects that do not fall (`SolidWorld.nearStill`).

Where the bodies are goes into `Motion`, like what the scripts do: drawing, collisions and clicks have nothing more to know.
The message `scene_physics` numbers the bodies as `Physical` finds them; `mark` says which scene it speaks of, and what arrives before
it waits. A broken object is hidden and its pieces shown by `Motion.matrix`.

What moves without falling (animation, script) gives with each triangle where it was a tick before (`Surroundings.Face`): so the contact has a speed, and
`Dynamics.ride` adds at once the change of speed to what is put on it. The client does not see the animation at the same instant as the server: the message says on
which object each body is and at which frame, and `Motion.follow` puts it back there.

## Shadows, photo, menu

- `ObjectShadows`: one map of the solid objects (the holes of an image are in it), one of the glass with what it lets through of the light; `shadow_apply.fsh` first looks for
  how far the obstacle is, then reads an area that is the wider for it. The map surrounds the objects only: the shadow falls along the look of the sun.
- `PhotoMode` gives its camera to `CameraMixin` through `Cutscenes.shot`; `Lens` blurs after all the rest. The Cycles render (`photo.py`) copies the scene, shows the blocks to the render,
  and puts everything back after.
- `Portrait` draws a miniature on the processor; `Weight` counts; `SceneInfos` measures, by leaving the scene out of the drawing every other time.

## Mixed materials, creatures in reflections, held items (0.11)

A *Mix Shader* becomes layers (`SceneModel.Material.layers`, four at most): each is drawn over the one before, in linear colors, with a
weight or a painted mask. `Crowd` draws at each frame the nearby creatures seen from a reflection probe, in an atlas, and `surface.fsh` puts them on the
reflection. Held and worn items no longer go through the pipes of the game: `SceneItems` notes them, `SceneRenderer.finish` draws them like those of the world.

## Physics: hollows, constraints, vehicles

`Hollow` cuts a mesh into convex pieces by counting the empty places on a grid; a `Body` has several hulls. `Rig` is a constraint with six
axes (limits, springs, motors); when an axis comes near a quarter turn, the axes are swapped. `Vehicle` adds to a body wheels made of rays, or a wing.

## Water: tide, debris, waves that break

A tide floods through the same machinery as the waves (`Water.TIDE`, `WaterState.fade`). The place of a piece of debris (`Debris`) depends on the clock alone: the timeline
can go back. `WaveBreaks` breaks the objects whose strength is under the force of the wave.

## Animations with a changing number of vertices

The message `anim` carries books (`books`, `Book.java`): one compressed page per frame (unique vertices on 16 bits, normals, UVs, colors, indices), opened
just before it is shown, on another thread. A book is kept and forgotten with its animation.

## Compositor

`ambiance.py` walks up the path of the image (`_chain`) and makes of it a list of operations, done in order by `post_op.fsh`; what is left goes through the table
of colors. A factor that depends on depth alone is evaluated at 32 distances.

## Weapons, bosses, characters

`combat.py` describes, `Weapons` makes items of the game with their components (damage, reach, length of the swing), and `Shots` trajectories: a place depends only
on the instant of departure, players only get the departure and the arrival. `Bosses` adds to a creature of the game a bar, phases and attacks, and says
which clip to play (`scene_clip`, `Worn.plays`); `bosses.json` remembers who is beaten. The Actions of the attacks are worked out after the timeline, like those of the creatures.
Dialogues are buttons with a text (`script_buttons`); a *Dialogue* node writes what follows in `on_button`. Quests are in the state of the script that gives them.

## Cloth and hair

`core/physics/Cloth`: particles, many small steps, and a length beyond which nothing goes away from what holds it. `Cloths` (client) gives it the
wind, the blocks and the creatures. `cloth.py` makes a ribbon for each strand; hair is one more instance, `<object>#hair`.

## Sliders, volumes, cutting

- `TuneScreen` opens the scene in Blender without showing it (`Studio.openQuietly`), sends `mc_tune`, and `Studio.finish` keeps or throws away.
- `volumes.py` has Cycles work out the density and the color of a material on 64 slices side by side (the coordinates come from attributes), or reads an
  OpenVDB grid with *Sample Grid*. `volume.fsh` goes through the box, at half the size of the picture; the object is an instance without a surface, `<object>#volume`.
- `Montage` cuts a take; `Picture.Reel` draws several pictures in a row at another size, with a clock of their own (`Picture.clock`);
  `blendermine_film.py` makes a video of them.

## Relief, shadows of the lamps (0.12)

- `displace.py`: a cutting plan (`Plan`, edges that are too long cut in two, without a hole) kept as long as the faces are the same; Cycles works out the heights at the corners
  (*bake* to vertex colors, in a timer); `extract.mesh_arrays` moves the vertices, hence also at each frame of an animation (`positions`).
- `LampShadows`: for four lamps, six depth views side by side in an atlas, made again only when something moves (`mark`). The faces of the blocks around are a
  separate mesh. `lamp_shadows.fsh` takes from each pixel the share of light that the lamp does not see; that share comes from the field of `ColorLights`.

## Portals and other worlds

`Gate` (core) is the opening: the same on both sides, drawn from the mesh. `server/Portals` links, lets creatures through, and sends players what is on the other side
when they do not have it. On the player's side, a portal is a window of `Views` like a mirror, seen from the eyes carried over. A place that the game does not have is a `Realm`: a second
`ClientLevel` with its `LevelRenderer`, put in the place of those of the game for the time of one picture (`Realm.enter`). What our classes keep of the world of the player (water, lamps) must
not move meanwhile: test `Realm.active()`. The crossing happens in the very frame where the eyes go through; the server places the player without sending anything back. Towards another
dimension, `Views.cover` covers the screen with the other side until the game has compiled its sections. `Portals.Holes` opens the walls behind a portal.

The game has only one buffer of fog and clouds per frame, which the card reads later: each world drawn before its own has its own (`Views.rings`), otherwise all take the
last fog. A `submit()` separates these worlds, and another one separates them from the game, which may reload everything at that moment (Sodium then waits for the card). What is seen in a mirror or
a portal is drawn a second time after the shadows (`Views.drawOver`).

Sodium stores its chunks per `LevelRenderer` and always takes the one of the moment: every call to the `extractor` of a `Realm` is made inside `Realm.enter`, and `SodiumLink` tells it when the
light of a chunk is there. Iris has one set of shaders per dimension, and `IrisLink` a second one for each.

## Objects and world (0.12)

- `Wreckers`: a body spends its energy block by block (`PhysicsServer.wreck`, before the simulation step); what is animated sweeps the cells of its surface
  (`SolidScene.sweep`). A journal (`wrecked.nbt`) keeps what was there.
- `Tanks`: walls (`FlowingFluid.canPassThroughWall`), basins (volume, openings, blocks of water by eighths), containers (`Vessel`: cells, overflow by *priority flood*
  according to the lean). The water of a body changes its buoyancy in `Dynamics.forces`. `Fills` draws the surface, and a mask that hides the sea in a hull.
- `ground.py`: *Surface Nets* on the way in, parity of vertical rays on the way back; only the difference with the starting state goes to the server (`Grounds`).
- `WorldGen`: one place per square of chunks, a function of the seed. A scene that appeared has a `SceneEntry.of`: no files, the model of its origin, and it is loaded only
  near a player (`SceneServer.wake`).
- `PythonBox`: Blender's Python reduced to its library, in an exported mod that has scripts. `PocketPython`: where it fits, and the Python of the system.
- `Edition`: the jar for CurseForge holds and makes no program; `Unpacker`, `PythonBox` and `ModExport` are not in it, `FetchScreen` guides the player and `Installation` finds what they extracted.

## Mirrors and screens

`Views.render` draws the world once more, before the frame of the game, in a small target of its own. A mirror is seen from the reflected
eyes, through a window whose near plane is the mirror. The occlusion graph, the sections around the player and the sorting of
transparency of Minecraft must not move meanwhile: `LevelExtractorMixin`, `LevelRendererMixin`, and
`isFrustumCaptured`. With a shader pack, the picture is drawn at the size of the game then copied: changing its size would make it forget
everything.

## Several players on one scene

`SceneServer.editors` keeps, for each scene, those who have it in Blender; the first one owns it: they alone save it and show it. Another
one gets the `.blend` of the moment (`share_blend`) and becomes a guest. After that `together.py` talks to its peers through the server, which only
passes things on (`scene_together`): selections, places, and changed objects in a small `.blend` written by `bpy.data.libraries`. On
arrival, what the sender says they changed replaces ours (`user_remap`), and what comes along with it gives way to ours.
When the first one leaves, the next one is promoted and sends everything again.

## An exported mod, a single file

`ModExport` writes a mod without code: `blendermine.creation.json`, the scene, the item, and Blenmine as a *jar-in-jar*. `Creations` reads it at
startup and registers the item. `completeJar` adds to the `.jar` the content of `runtime/`; `Bundle` unpacks it once, after a yes (`InstallScreen`, or `/blenmine install`), in the folder
of the user, named after the fingerprint of the program.

## Creatures, capture, library

`Rigs` walks the tree of the `ModelPart` of a model of the game (pivots, cubes, UVs) in the axes of Blender, at rest or in
the pose of a tick. `rigs.py` makes of it an armature where each bone has the matrix of its part; an F4 take records the pose
of each tick (`<take>.rig`), and the action follows from the matrices: `rest_local⁻¹ · parent⁻¹ · pose`. `Library` sends
all the blocks, items and creatures; a Blender in the background (`blendermine_library.py`) writes the asset library.

## More inputs

`Devices` reads, through an SDL event watcher, the pressure of a pen and a 3D mouse (a joystick with six axes for
SDL); the text of an input method comes from `charTyped`. The protocol (version 3) has the events `PEN`, `NDOF`,
`NDOF_BUTTON` and `TEXT`; `GHOST_SystemMinecraft` gives the pressure at each move and passes the 3D mouse to the
`GHOST_NDOFManager` of Blender.

## Versions, undo, sharing

- `SceneServer.archive` copies `scene.blend` and `display.bmd` into `versions/<date>/` after each save, and on opening.
  Going back to a version goes through the player: their `Studio` first saves what Blender has more, then opens the file again.
- `SceneBlocks.remember` writes in `undo/` the blocks that a conversion is about to replace, before touching them.
- `Parcel` makes a `.blendermine` (a zip): a second Blender, without a window, opens a copy of the project and puts in it what it
  needs (`blendermine_share.py`). On receiving, only the expected names are taken out of the zip.

## Languages

English is the default everywhere. The texts of the game are in `en_us.json` (what Minecraft falls back to) and `fr_fr.json`; those of the add-on are written in
English, and `tr(french, english)` gives the French ones only when Blender's own interface is in French. `blender/tests/english.py` checks it.

## Multiplayer

The server owns the scenes. Several players may change one (see *Several players on one scene*); the others see the changes live.
One must be in creative mode or an operator. A distant player gets the `.blend` from the server and sends it back on saving.

A server is not trusted by default: it cannot name any file of the player, and the `.blend` files received from a
server or found in a world open without running Python scripts automatically (Blender then offers to
allow it). Accept only for a source you trust.

## Adding a version or a loader

Write a folder next to `fabric-26.3`, with: the screen and its inputs, the drawing of the meshes and of the windows, the
network, the commands, and the interface `Studio.Host`. The core does not change.
