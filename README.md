# Blenmine

<img src="release/logo/logo-400.png" width="160" alt="Blenmine">

English · [Français](README.fr.md)

The real Blender inside Minecraft: its interface, its tools, its `.blend` files. What you make appears live
in the world and stays there, even with Blender closed.

Blenmine is neither published nor approved by the Blender Foundation, Mojang or Microsoft.
**Beta**: tested on a single computer; back up your worlds. Most of its code and texts was written by an AI (Claude), directed and tested by a human.

## Install

You need 64-bit Windows, Minecraft 26.3, Fabric Loader 0.19 or newer, Fabric API, and Java 25.

**In a single file**: `blenmine-fabric-26.3-<version>-complete.jar` (about 280 MB) contains the mod and its Blender. Put it
in the `mods` folder with Fabric API, nothing else. At the first F8, the mod **asks before it installs Blender**, and says where:
`%USERPROFILE%\.blendermine\runtimes` (740 MB, less than a minute); all your profiles use it. After a no, nothing is written, and F8 asks
again. `/blenmine install` tells where it is. To remove it, delete that folder; after an update of the mod, the folder of the version before
can go too. The complete jar is made with
`.\gradlew.bat :fabric-26.3:completeJar`, after step 1 below.

**From CurseForge**: `blenmine-fabric-26.3-<version>-curseforge.jar` (2 MB) contains no program and downloads none, as the rules of the site ask. At the
first F8, the mod says which archive to download ([the Blender of Blenmine](https://github.com/Raroes4G/Blenmine-Blender)) and where to extract it, then opens
it by itself. It has everything but the export as a mod.

**With a Blender built on this computer** (the light `.jar`):

1. Build the adapted Blender (less than a minute, from `build_windows_x64_vc18_Release`, which is not changed):
   `powershell -ExecutionPolicy Bypass -File blender\build_blender.ps1`
2. Build the mod, from `mod\`: `.\gradlew.bat :fabric-26.3:build`
3. Copy `mod\fabric-26.3\build\libs\blenmine-fabric-26.3-<version>.jar` and Fabric API into the `mods` folder.

The script of step 1 writes the location of Blender in `%USERPROFILE%\.blendermine\runtime.txt`; the mod reads it. So
do not move the folder of the project without running `build_blender.ps1 -RuntimeOnly` again.

## Language

Everything is in English by default. In Minecraft, the texts of Blenmine are in French when the game is in French. In Blender, they are in French
when its interface is (*Edit > Preferences > Interface > Language*); the titles of the panels follow at the next start of Blender.

## Use

| Action | Effect |
|---|---|
| **F8** | Opens the current scene; otherwise the nearest one (48 blocks), the last one opened, or a new one. In Blender: back to the game |
| **Shift + F8** | The menu of the scenes: miniatures, place, hide, duplicate, share, and what each one costs |
| **F12** | Photo mode: the game stops, the camera is free; a photo of the game or a Cycles render |
| **F4** | Starts and stops a take. **Shift + F4** puts a camera, **Ctrl + F4** opens cutting and video export |
| **F9** | Changes the engine that draws the game: Minecraft, or the one chosen in Blender (EEVEE, Cycles, Workbench, MC Renderer, add-on) |
| **F10** | Takes the nearby scene: left click to place it, wheel to turn, Shift + wheel for the size, right click to cancel. Holding sprint: off the grid |
| **Shift + F10** | Chooses blocks with two left clicks; right click: edit them in Blender |
| **Ctrl + S** (in Blender) | Saves in the world |
| **F7** (in Blender) | Changes the layout: full screen, Blender next to the world, window |
| Dropping a `.blend` on Blender | Opens this project in the scene |
| `/blenmine new`, `list`, `open`, `delete` | Manages the scenes |
| `/blenmine here`, `rotate`, `scale`, `rename` | Places and names a scene |
| `/blenmine play`, `stop` | Plays or stops the animation |
| `/blenmine import <from> <to>` | Turns blocks into a mesh that can be edited |
| `/blenmine blocks <scene> [block]` | Turns the meshes of a scene into blocks, and hides it. `blocks undo` goes back, `blocks undo 3` by three conversions |
| `/blenmine hide`, `show` | Hides a scene or shows it again |
| `/blenmine replace <scene> entity <player or mob>` | Gives this player or mob the look of the scene. `type <species>`: to the whole species; `nothing`: cancels |
| `/blenmine library save`, `list`, `place` | Keeps a scene in your library, to place it in any world |
| `/blenmine versions <scene>`, `restore <scene> <version>` | Shows what was saved, and goes back to it |
| `/blenmine share <scene>`, `receive <file>` | Puts a scene in a file to give away, or places the one of a file |
| Dropping a `.blendermine` on the game | Places this scene in front of you |
| `/blenmine light` | Tells whether light mode is on, for computers with little memory; `on`, `off` or `auto` after it to choose |
| `/blenmine install` | Tells where Blender is installed; if it is not, where it would be, and offers it |
| `/blenmine scripts allow <scene>` | Allows the scripts of a scene written elsewhere |
| `/blenmine item <scene> [count]` | Gives the scene as a survival item |
| `/blenmine duplicate <scene>` | Places a copy of the scene in front of you |
| `/blenmine grapple` | Gives a grapple |
| `/blenmine cutscene <scene> [players]` | Plays the cutscene of the scene |
| `/blenmine weapon <scene>` | Gives the scene as a weapon or a tool |
| `/blenmine boss <scene>` | Makes the boss of the scene come |
| `/blenmine tune <scene>` | Sets a building with sliders |
| `/blenmine generate <scene>`, `locate <scene>` | Makes a scene of the world generation appear here; says where the nearest one is |

F4, F7, F8, F9, F10 and F12 can be changed in the options of Minecraft. All other shortcuts go to Blender.

1 Blender unit = 1 block; the Z of Blender is up.

To make another scene: menu *Blenmine > Scenes of the World > New Scene Here*.

### Saving

The world always shows the scene that is open in Blender, saved or not. When you leave Blender, change scenes
or quit the world with unsaved changes, the game asks what to do. The button *Save in the
World*, at the top of Blender, is lit as long as something is left to save.

### Going back to an older version

Each save in the world is kept: the last 20 of each scene. Menu *Blenmine > Versions of the Scene*, or
`/blenmine versions <scene>` then a click. What was not saved is saved first: nothing is lost, one can go back
the other way.

### Sharing a scene

*Blenmine > Share in One File* writes `<game>/blendermine/shared/<name>.blendermine`, with the textures, the sounds, the
films and the scripts. To place a scene you received: drop the file on the window of the game, in a world, or put it in that
folder and use `/blenmine receive`. The scripts of a received scene do not run before
`/blenmine scripts allow`. The file contains the whole project, including what is not visible in the world; the
`.blend` also keeps the name of the folder where it was written.

### MC Viewport

In the *Editor Type* menu, next to *3D Viewport*. It is the same 3D view, with the blocks, the sun and the sky of
Minecraft around, and the nearby mobs and players in their pose of the moment, with what they hold and wear, and the items
lying on the ground. The *Minecraft* menu of its header sets the
distance, the light and the view of the player. The blocks are never written in the `.blend`.

### Minecraft's light in Blender

In the MC Viewport and with F9, EEVEE gets the light that Minecraft worked out block by block around the scene: a
torch lights your objects, a wall stops it, and a cave is dark even at noon. The other way round, blocks and
creatures stop Blender's lamps and cast shadows on your objects. Cycles works all this out by itself from the
blocks. Workbench has no lights.

Without F9, objects also follow this light, from block to block: a long wall is bright near a torch and dark at
the other end, with the normal rendering as well as with a shader pack.

### MC Renderer

One more engine in Blender's *Render Engine* list, next to EEVEE and Cycles.

- **In the game (F9)**: Minecraft draws the world, with its own rendering or the active shader pack, and Blender draws your objects.
  It is much faster than giving the whole world to Blender.
- **In the 3D view, *Rendered* mode**: the world as Minecraft shows it, live, creatures and players included.
- **Rendering an image or an animation (F12, Ctrl + F12)**: the world seen by Blender's camera. Set *Color Management > View*
  to *Standard* to keep the colors of the game.

**Who draws your objects** is chosen in the *Render* tab, at the very top: *Blender Objects* (also in the *Minecraft* menu
of the MC Viewport). The choice holds for all three, and the tab shows the settings of that engine.

| Blender Objects | For |
|---|---|
| **EEVEE** (default) | Metal, roughness, reflections and shadows, with the light of Minecraft |
| **Minecraft's shaders** | The rendering of the game, or its shader pack (Iris): same lighting as the blocks, shadows on the blocks. Metal, roughness and glow if the pack reads LabPBR on entities; no relief |
| **Cycles** | The most realistic: blocks and creatures are reflected in your objects. In the game the picture is grainy as soon as you move; for F12, it goes to the end of its samples |
| **Workbench** | Simple and fast |
| Engine of an add-on | If it can draw a 3D view. Not tested |

Without F9, the objects are drawn by Minecraft, or by its shader pack, and their materials by Blenmine:

### Materials in the game, without F9

The *Principled BSDF* material shows in the world as in Blender, live, with or without a shader pack:

- **Roughness and metal**: the object reflects what is around it (blocks, sky, other objects), sharp if it is polished, blurred if it is rough;
  the sun and the four nearest Blender lamps make a spot of light on it.
- **Ambient occlusion**: the corners of the objects, and where they touch a block or another object, are darker. An occlusion map
  works too: multiplied with the color, or plugged into *Occlusion* of the *glTF Material Output* group.
- **Opacity**: a number, an image, or a *Mix Shader* with *Transparent*. If the image is all or nothing (a grid, leaves), the object is cut out.
- **Relief**: *normal map* image. **Glow**: color or image. **Glass** (*Transmission*): one sees through, distorted by the *IOR* and
  blurred by the roughness. **Coat**, **Sheen**, *Specular*, and a little *Subsurface*.
- **Brushed metal** (*Anisotropic*, *Rotation*, *Tangent* node): the reflection stretches. **Thin film** (*Thin Film*): the colors of a soap bubble or of a
  puddle of petrol, which change with the angle; the thickness may come from an image or a noise.

- **Displacement** (*Displacement*, *Vector Displacement*): with *Displacement Only* or *Displacement and Bump*, the relief **really moves** the surface, as in
  Cycles, whatever the nodes. The object is cut finely (*Material* tab, *Minecraft: Relief*, *Thousands of Triangles*); its height is set
  live, the rest arrives a second later. One walks on the relief if the object is solid, and an animation keeps it.

A slider moved in Blender arrives in the game in about a tenth of a second. So does an image, even one passed through simple nodes (*Separate Color*, *Invert*,
*Color Ramp*, *Mix*, *Math*, *Curves*, *Map Range*, *Mapping*…). The rest (noise, bricks, *Bump*…) is converted to images a second after
the last change: see *Procedural colors*.

*Scene* tab, *Blenmine* panel: *Materials in the Game* (**As in Blender**, or **Simple**: faster; with a shader pack, the
pack then does what it can with LabPBR), and the strength of the *Ambient Occlusion*.

### Movie camera and takes (F4)

F4 records a take: the camera of the player and the mobs, players and items around (48 at most, 10 minutes at most),
in `<game>/blendermine/recordings`. In Blender, *Blenmine > Import the Last Take* makes an animated camera and one marker
per creature. With MC Renderer, an animation render (Ctrl + F12) plays the take again in the world: the creatures
come back to their place, frame by frame.

**Cutting in the game**: Shift + F4 puts a camera where you are looking; Ctrl + F4 (or *Cutting* in the menu of the scenes) opens the cutting
table. The world plays the take again above a timeline: *Cut Here* opens a new shot, *View* chooses its camera (the one of the
take, behind, in front of or around the person filmed, a camera you put, or a travelling shot from one camera to the next), *Follows Subject*
turns it towards the person, *Speed* goes from x0.10 (slow motion) to x4. *Make the Video* writes an `.mp4` (H.264, from 720p to 4K, 24, 30 or
60 frames per second) in `<game>/blendermine/videos`: the game draws the pictures, the Blender of Blenmine puts them together without showing itself.
The take is never changed. The video has no sound.

### PBR textures for blocks

*Blenmine > Paint a Minecraft Texture* opens the texture of the game (`block/oak_planks`) on a cube; paint it in
Blender (color, roughness, metal, relief, light). *Write the Textures to Minecraft* makes the pack "Blenmine" in the
LabPBR format (`_s` for the surface, `_n` for the relief), and switches it on. Shader packs that read LabPBR can
use it (checked with a small test pack only); the normal rendering uses only the color.

### Held items and armor

`/blenmine replace <scene> item minecraft:diamond_sword`: the scene replaces the item, in hand, in the hotbar and on the ground.
With a piece of armor (`diamond_helmet`, `iron_chestplate`…), it is worn on the head, the body or the legs, and follows
their movements. The origin of the scene is the center of the item; the front is -Y.

### Weapons and tools

*Scene* tab, panel *Blenmine: Weapon or Tool*. Make the object upright: the hand holds the origin, the blade or the barrel goes up (+Z).
Settings: damage, strikes per second, reach, knockback, fire, durability; for a pickaxe, an axe or a shovel, the digging speed and level.
An **Action** (or a marker) named *attack* is played during the strike. Shooting throws an **object of the scene** on a right click (its front towards -Y):
speed, gravity, damage, explosion, several shots at once, spread, ammunition. `/blenmine weapon <scene>` gives it; the recipe of the panel
lets you craft it. Save the scene again: the weapons already given follow. Players without Blenmine see a sword or a tool made of
iron, just as strong.

### Speakers and screens

A *Speaker* object of Blender plays its sound in a loop at its place in the world, louder as you come near (volume,
pitch and max distance of Blender; one minute at most, mono). An image texture whose source is a **film**
(*Movie*) is played on the object with its sound, which comes from the object: 15 frames per second, 512 pixels wide, three
minutes at most.

### Creatures with the look of a scene

`/blenmine creature <scene> minecraft:zombie` spawns a zombie that looks like the scene; it keeps doing all
that a zombie does. `/blenmine look <scene> @e[type=pig]` gives this look to existing creatures,
`/blenmine unlook @e[type=pig]` takes it away. Players without Blenmine see the normal mob.

### Exporting as a structure

`/blenmine export <scene>` writes the blocks that the scene would become in a structure file, without touching the world:
a structure block or `/place template minecraft:<name>` in this world; for another one, copy the data pack
`datapacks/blendermine_structures`, then `/place template blendermine:<name>`.

### Objects that move: Python scripts

A car, an elevator, a door with redstone: give the object a script (*Object* tab, *Minecraft* panel). Ready-made
templates are offered. Without writing Python: the node editor *Minecraft Logic*. Vehicles can
carry the blocks put on them. See [docs/SCRIPTS.md](docs/SCRIPTS.md).

### Solid objects

An object is solid in the world if it has the *Collision* or *Rigid Body* physics of Blender, or if *Solid in
Minecraft* is ticked (Physics tab). One walks on it, arrows stick in it, mobs do not see through it and
find their way around it or over it.

### Meshes into blocks

`/blenmine blocks` fills the inside of closed meshes and follows the surface of the others. A material that bears the name
of a block (`Oak Planks`, `minecraft:stone`) gives that block; otherwise, it is the concrete or terracotta of the nearest
color. At most 400,000 blocks. The last 20 conversions can be undone, even after the world was closed; a chest
that was replaced comes back with its content.

Blocks imported into Blender (`/blenmine import`) have one material per kind of block, with its name: sculpted, moved or
painted again, they become the same blocks again. **Digging**: an imported block whose faces have all been deleted (or
moved far from their place) is taken out of the world by the conversion. Chests, signs (with their text), beds,
banners and heads come as the game draws them.

### Replacing a mob or a player

`/blenmine replace` draws the scene in the place of the entity. The origin of the scene is at its feet, the front is -Y. The
whole timeline stands for two steps: it goes on when the entity walks and stops with it. The size for hits and
collisions remains the one of the game.

### Digging and sculpting the ground

In a 3D view, side panel (N key), *Minecraft* tab:

- **Sculpt the Ground** brings the natural ground around the 3D cursor, as one smooth mesh. Sculpt it with any tool: *Sculpt Mode*, *Edit Mode*,
  modifiers, booleans.
- Any object can **dig** (a tunnel, a cave) or **fill** (a hill, a bridge of rock): *Ground*, in the same panel.
- **Apply to the World** compares and changes the blocks. What is added is made of what is there: grass or sand under the sky, dirt below, then stone.
  Trees and houses are not touched. `/blenmine blocks undo` goes back.

### World generation

*Scene* tab, **Minecraft: World Generation**: other scenes like this one appear by themselves in places never visited, like villages. Settings:
spacing, chance, dimension, biome, on the ground, on the water, at the bottom of the sea, under the ground or in the sky, slope, make room, fill under it, and as Blender objects or
**as blocks**. When you change the original scene, all the others follow. An exported mod does it too, without Blender. `/blenmine generate` and `locate` to try.

### Portals

*Object* tab, **Minecraft: Portal** (*Add Two Linked Portals* makes a pair): one **sees the other side** through the largest flat face of the object, and **goes
through without loading**. Two portals with the same *link* lead to each other, even in two scenes; or a portal leads to a chosen place, in any
dimension. Creatures, items and arrows go through too. A portal can hang on a wall, move, or show another one.

### Lamps

Blender's lamps (except *Sun*) light the blocks around, with invisible blocks of light put in the air. The
power gives a level from 1 to 15: 10 W lights at 7, 1000 W at 15. **So does their color**: a red lamp lights blocks,
creatures and objects in red, more strongly in the dark than in full sun, and without going through walls (*Scene* tab, *Colored
Lamps on the World*).

**Their shadows** (*Shadows of the Lamps*, ticked): blocks, creatures and objects hide the four nearest lamps, even in a cave. The *Radius* of the
lamp makes the edge of the shadow soft, a *Spot* lights only its cone, and *Shadow* unticked in the lamp exempts it.

A **Sun** lamp has, in its *Data* tab, the setting *Minecraft Sun*: *Follows the Game* (it points where the
sun, or the moon, of Minecraft is) or *Gives the Time* (near the scene, within 160 blocks, the sun of the game is where
it points, also during its animation: it lights the world as the sun would).

### Shadows, sky and compositor in the game

*Scene* tab, *Blenmine* panel:

- **Object Shadows on Blocks** (ticked by default): your objects cast the shadow of the sun on the blocks, in the game, with F9
  (MC Renderer) and in F12 renders. With a shader pack, the pack does them. *Width of the Sun* sets their edges: sharp
  near the object, softer and softer where the shadow falls far away. Glass colors the light, a veil lets part of it through, a grid
  leaves its holes.
- **Blender World as Game Sky**: around the scene, the sky is the World of the scene (rendered once by Cycles).
- **Fog and Clouds (Volumes) in the Game** (ticked): a mesh whose material has only a **volume** (*Principled Volume*, *Volume Scatter*…, with its
  textures), a *Volume* object (OpenVDB, or made by nodes), and the volume of the *World* (a fog everywhere). The sun of the game lights them.
- **Compositor on the Game Picture**: colors go through Blender's real compositor (worked out once for all
  colors); *Glare* (*Bloom*, *Fog Glow*, *Streaks*, *Simple Star*, *Ghosts*, *Sun Beams*), *Blur*, *Bokeh Blur*, *Bilateral Blur*, *Directional
  Blur*, *Defocus*, *Filter*, *Kuwahara*, *Despeckle*, *Flip*, *Scale*, *Rotate*, *Translate*, *Transform*, *Crop*, *Lens Distortion*, *Pixelate*, an
  *Ellipse* mask (vignette), a color mixed by **depth** (*Depth*, *Mist*) and **grain** (a mixed noise) are done again by the game.
  The panel says which nodes are not applied.
- **Reach**: how far from the scene the sky and the compositor apply (0: the whole dimension).

### Zones of ambience

*Blenmine > Add a Zone of Ambience*, or *Object* tab, panel *Minecraft: Zone of Ambience*: the inside of the box of an object (an *Empty* or a cube, which is not
seen in the game) has its own sky (a color, or the World of the scene), its fog, its daylight, its colors (tint, saturation, contrast, exposure)
and its music (a Blender sound, three minutes at most, in a loop). Everything changes little by little from the edges. A small zone inside a large one comes first.

### Photo mode (F12)

Alone in their world, the player sees the game stop; the camera starts from their eyes and goes up to 64 blocks away, with the keys of the game. On the picture: drag to turn, click to
focus, wheel for the focal length. The panel sets the aperture (the blur, as with a real lens), the roll and the exposure. H hides everything.

- **Photo**: the picture of the game, as it is, in `screenshots`.
- **Render with Cycles**: Blender renders the same view with Cycles, the world around and your scene, in the background; the picture arrives in `screenshots` too. The first one needs
  Blender to start and to get the world.

![On the left the Cycles render, on the right the same view in the game](docs/images/photo.png)

### Menu of the scenes (Shift + F8)

One miniature per scene, even far away or hidden, and buttons: open, place with the mouse, duplicate, hide, share, play, rename, delete. The menu says how many
triangles, parts and how much memory each one takes, with advice to make it lighter. **Measure the Cost** draws the present view with and without each nearby scene, and gives the
milliseconds per frame.

### Animated creatures

A scene worn by creatures (`/blenmine creature`, `look`) plays, instead of its whole timeline, the action that
matches what the creature does: **Actions** (or markers of the timeline) named *walk*, *run*,
*attack*, *jump*, *death*, *idle*, *hurt*, *swim* (or in French). The creature is touched where the scene is
(*Hitbox Follows the Model*, *Scene* tab).

*Blenmine > Import a Creature with its Skeleton*: the creature you look at (or the nearest one, or your player)
arrives with one bone per part of its model, ready to animate. An F4 take also imports your player this way, animated as
you moved (**motion capture**).

### Bosses

*Scene* tab, panel *Blenmine: Boss*: a creature of the game (its way of walking and hunting) takes the look of the scene, with a bar
of life, armor, loot, and:

- **attacks**: strike in front, strike the ground (all around, thrown in the air), charge, shoot an object of the scene, call creatures.
  Each has its Blender **Action**, the moment when it touches, its reach, and the time before it can start again;
- **phases**: under a certain share of its life, it goes faster, strikes harder, attacks more often, says something, and new
  attacks become possible.

It comes when a player gets near the scene (in survival), or with `/blenmine boss <scene>`. Once beaten, it does not come back, or only after the chosen time.

### Characters: dialogues, trades, quests

*Object* tab, *Nodes*, button with a person: the object gets a complete example of **Minecraft Logic** to change. The nodes:

- **Dialogue**: who speaks, a text, and up to four answers, each leading elsewhere;
- **Trade**: takes a price, gives an item (*Yes*), or nothing if the player does not have enough (*No*);
- **Quest: Give** (bring items, beat creatures, go near an object of the scene, with a reward) and **Quest: How Far?**
  (not given yet, going on, just finished, already done). Progress is kept for each player, with the world;
- **Face the Player**, **Boss Comes**.

In Python: `obj.talk(player, text, answers)`, `obj.face(place)`, `quests.start(...)`, `quests.check(player, name)`. Like any script, they need the
trust of whoever hosts the world.

### Survival item and cutscenes

*Scene* tab, panel *Blenmine: Game*:

- **The Scene is an Item**: a 3 × 3 recipe (names of items, `minecraft:oak_planks`, or of tags), how many it
  makes, and whether it is solid once placed. Right click with the item: a copy of the scene is placed. Sneaking, empty
  hand, right click on it: it goes back to the inventory.
- **Cutscene**: the active camera of the scene, along the timeline, takes the view of the player, with black bars,
  a fade at the start and at the end, and the text strips of the *Video Sequencer* as subtitles. Trigger: a player
  comes near, a powered block under the scene, or the command alone. Escape skips it.

### Live physics

An object of type *Rigid Body*, **active**, falls, rolls, bounces and is pushed in the world: on the blocks, on the solid
objects of all scenes, and against other objects. Players and creatures push it by walking into it (a crate, not a
car: its mass counts), explosions throw it, arrows jostle it, and it floats or sinks according to its density, also
in Blender's water and its waves. Mass, friction, bounciness, damping, shape (*Box, Sphere, Capsule, Cylinder, Cone*,
otherwise the convex hull) and *Collections* are those of Blender. The constraints *Point*, *Hinge* and *Fixed* hold
objects together, and break if you set it so; *Slider*, *Piston*, *Generic*, *Generic Spring* and *Motor* make drawers, elevators,
suspensions, winches and fans. A **hollow** object (a bowl, a basket) really holds what is put in it: shape *Mesh*, or *Compound Parent*.

- A *Passive* or *Animated* Rigid Body does not fall: the others land on it. An animated or scripted platform, an elevator, a turning
  plate carry what is put on them, and what is put on that, without slipping.
- Where the objects are is kept with the world. `/blenmine physics reset <scene>`, or opening the scene in Blender, puts everything back in
  its place.
- *Physics* tab, *Live Rigid Bodies in Minecraft*: unticked, the world plays Blender's simulation on the timeline,
  as before version 0.8.

### Objects that break blocks

*Physics* tab, **Breaks the Blocks of Minecraft**: a wrecking ball, a meteorite, a ram, a drill.

- An **active Rigid Body** spends its energy: the heavier and faster it is, the more it breaks, and each block slows it down according to its hardness. *Force* helps it; *Explodes When
  It Lands* makes a meteorite of it.
- An **animated or scripted** object breaks all that is not harder than *Hardest Block* (stone 1.5, iron 5, obsidian 50; never bedrock).
- *Flying Rubble* sends blocks flying that land further away; *Blocks Back After* puts them back after a while, with what the chests contained.
  `/blenmine physics reset <scene>` puts everything back.

### Objects that hold water

*Physics* tab, **Water of Minecraft**:

- **Watertight Wall**: a gate, a dam. The water stops against it, and flows when it opens.
- **Basin**: the box of the object (which is not seen in the game) is the chamber of a lock. Its water rises and falls through what is open around it, to the level next door; the
  boats of the game rise with it. *Flow* sets the speed. Two basins side by side exchange their water.
- **Holds Water**: a bucket, a bath, a hull. It fills when its edge goes under water, keeps it while moving, and spills it when it leans. *Leak*: a hole,
  in litres per second. A Rigid Body **sinks when full**; as long as it is empty, the water of the sea is not seen inside.

### Vehicles without a script

*Physics* tab, panel *Minecraft: Vehicle*: a **car** (its wheels are the child objects named *wheel* or *roue*, or ticked), with an engine,
steering, suspension, grip of the tyres and a hand brake (*Space*: it drifts), or a **plane** (it follows the look; it takes off from a certain
speed on). The front is -Y. Right click to get in, Shift to get out. A child named *seat* says where one sits.

### Live cloth and hair

*Physics* tab, panel *Minecraft: Cloth and Hair*: a flag, a cape, a curtain, a mane move in the game with the wind, the blocks, the
players and the creatures that pass by; nothing is worked out in advance. *Held By*: a vertex group (otherwise the one of the *Cloth* physics, otherwise the
highest edge). Wind, weight, stiffness, *Keeps its Shape* (for hair, foliage). The wind of the scene has a strength and a direction, it is
stronger in the rain and the thunder, and Blender's *Wind* force fields blow too. **Hair** (the new *Hair* curves, or *Hair*
particles) is visible in the game, animated or not.

### Buildings with sliders

An object made with **Geometry Nodes**: *Modifiers* tab, tick *Minecraft: Sliders in the Game*. Its inputs (numbers, checkboxes, menus) become
sliders: *Set* in the menu of the scenes, or `/blenmine tune <scene>`. Blender, which stays behind, makes the object again at each move and the world
shows it at once. *Keep* saves, *Cancel* or Escape puts it back as it was. You need the right to change the scene.

### Zipline, rope and grapple

A Blender **curve** becomes a *zipline* or a *climbing rope*: *Object* tab, *Minecraft* panel. In the game, right click on the
rope to hold on.

- **Zipline**: one slides down by gravity; with a *motor speed*, one also goes up, towards where one looks. Space: let go, with
  the momentum.
- **Rope**: forward and back to go up and down; at the top, one climbs onto what holds it.
- **Grapple** (`/blenmine grapple`, the menu of the scenes, or crafted: two iron ingots, a tripwire hook, a lead): right click to throw it up to
  48 blocks away, on a block or a solid object. One swings; Space goes up, sneaking goes down, a right click lets go.

As long as one holds on, there is no fall damage.

### Objects that break

*Physics* tab, **Breaks in Minecraft**: the object is cut into pieces (Voronoi fracture) on saving. A
pickaxe breaks it in a few strikes, an explosion in one (and it throws the pieces, more or less far), and a Rigid Body can break when it falls. The pieces fall and
stay on the ground. Settings: number of pieces, strength (1: glass, 3: wood, 10: stone), inner material, noise, repair
and cleaning after a delay. `/blenmine physics break <scene>` breaks everything; in a script, `world.shatter("Wall")` and
`world.mend("Wall")`.

### Mirrors and surveillance screens

*Material* tab, panel *Minecraft: Mirror, Screen*:

- **Mirror**: what has this material reflects the world, with the creatures and yourself. A flat face is a true mirror; so is a **curved** shape (ball, column, distorting
  mirror). A **mirror in a mirror** is drawn from the right place as many times as you say, and goes on after that.
- **Camera Screen**: the faces show live what a camera of the scene sees, animated or put on a scripted vehicle.
  The picture fills the UVs from 0 to 1.

The world is drawn once more for each picture; *Pictures per Second* sets what this costs. Nothing is drawn when
nobody is looking.

### Exporting as a mod

*Blenmine > Export as a Mod (.jar)*, or `/blenmine mod <scene>`, writes `<game>/blendermine/mods/<name>-1.0.x.jar`. It is a complete
mod: an item with the name of the scene (creative tab *Functional Blocks*, and its recipe if you gave one) that places it
in the world, with its animation, its physics, its breaking, its lights, its mirrors, its portals and its **Python scripts** (a small Python for Windows goes with it; on Linux and
macOS, the one of the computer is used). If its world generation is on, it appears by itself in the worlds. Players and server install neither
Blender nor Blenmine, only Fabric API: Blenmine is in the file. The `.blend` project is not.

### Several players on one scene

When someone opens a scene that is already open, they join it, in their own Blender, from its state of the moment. To
each their objects: what one has selected bears their name for the others, who cannot take it. Moves,
shapes, materials, animations, objects added or deleted arrive for everyone. Undo only undoes your own work. Whoever
opened the scene first saves it (*Save* for another one asks them to); if they leave, it goes on with the next one.

### Particles, simulations and sowing

- A Blender particle system (*Particles* tab, *Minecraft* panel) can become particles of the game: smoke, flames,
  sparks, rain, snow, bubbles, hearts, dust with the color of the material…
- Cloth, soft bodies, particles and fluids of the scene touch the real blocks around them when the world
  is shown in Blender (MC Viewport).
- *Blenmine > Sow on the Blocks*: on top of the blocks around the 3D cursor (under the sky, not too steep, not on
  water), Geometry Nodes put the objects of a collection (a tuft of grass without a collection). The points stay even
  without the world.

### Minecraft library

*Blenmine > Minecraft Library (Asset Browser)*: all the blocks, items and creatures of the game, with your resource
packs, in the asset library "Minecraft" (`%USERPROFILE%\.blendermine\assets`). Drag them into the scene.

### Tablet, 3D mouse, Asian input

The pressure and the tilt of a pen, a 3D mouse (3Dconnexion) and the text composed by an input method
(Chinese, Japanese, Korean) go to Blender.

### The water of Minecraft

In the *Properties* editor, *World* tab, panel **Minecraft Water**: tick it, choose a preset (lake, ocean,
storm, tsunami, lagoon, swamp, acid, mercury, frozen, magic spring), then change what you want.

| Section | Settings |
|---|---|
| At the top | Everywhere or around the scene; let the shader pack draw the water and keep only the physics |
| Look | Realism (0: the water of Minecraft; 1: reflections, refraction, depth), color, opacity, clarity, roughness, metal, ripples, foam, light on the ground, glow |
| Texture and Material | Minecraft's texture, an image, or a Blender material; a second image for a transition; size and strength |
| Waves | Height, length, speed, direction, disorder, crests, level (tide) |
| Flood | Distance over the land, destruction, hollows that keep the water, holes ignored |
| Physics of the Water | Buoyancy, viscosity, push of the waves, current, spreading speed, damage or healing, walk on it, breathe in it |

**Keyframes**: each number, color and checkbox has its dot on the right, as everywhere in Blender (or the I key over it).
*Keyframe Everything* puts one on all the settings. Once the scene is saved, the animation plays in the world, Blender
closed, for all players, and in the F12 renders of MC Renderer. The choice of the material, of the images and of the area cannot be
animated: Blender does not allow it for a material or an image. To go from one texture to another, animate *To the
Second One*; the values of a material (color, roughness, emission) are animated in the material.

The waves are the same for the eye and for the physics: boats, items and creatures go up and down with
them, and the waves carry them: forward on the crests, back in the troughs, and a little forward overall. Boats
lean both ways with the slope of the water, with their passengers. *Push of the Waves* sets the strength; below
0, the waves pull towards where they come from.

**Tsunami**: the height and the length of the waves have no limit. The slider stops at 50 blocks, but you can type
any number. For a wave that looks real, keep a length of at least 5 times the height. Keyframes on
*Height* make the sea rise little by little.

**Flood**: over 2 blocks high, the waves pass the shore; from 6 blocks on, they arrive there with their whole
height. *Distance over the Land* says how far they go (60 blocks by default, 96 at most, 0 to stop them at the shore). The sea
goes down in the trough, then the wave covers the beach, the fields and the houses. Between two waves, a river, a pond or the edge
of the sea keep a part of their water: the bottom is not laid bare (a negative tide can still empty them).
The wave carries players, creatures, items and boats, and one can drown in it. The sea, here, is water under the open sky,
at least 5 blocks deep and 16 wide, and the waves follow the rivers that lead to it. A pond does not overflow by itself,
and its own waves are limited by its depth.

- **Water goes where it can**: an open door, a window, a hole. A closed house stays dry, and through its panes one
  sees the water rise outside, as long as the wave is not strong enough to break them. A closed door is watertight, a fence or
  bars are not.
- **Hollows keep the water**: a pool, a crater, a cellar, an open cave, but also a basin modelled in Blender. They fill
  from the bottom, more slowly if they are large, and stay full to the brim when the wave is gone. A wave that is too brief
  fills only a part of a large hollow. *Hollows Keep the Water* is switched off with a click.
- **Strong waves break** what is weak: glass, plants, torches and fire from about 4.5 blocks of wave at that place,
  wool, leaves and hay from 6, wood (planks, logs, doors, chests) from 8. What is no longer held falls: the top of the tree, the stone roof
  of a hut. Stone, earth and metal hold. *Destruction* multiplies the strength of the wave; 0: nothing breaks.
  Nothing drops on the ground, and a chest keeps what it contains.
- **Closed meshes stay dry**: a car with doors and windows shut, a submarine, a house made in Blender, even when moving.
  The collision setting does not count: it is the visible shape that is looked at, and objects that touch each other are taken together
  (the body of the car, its doors, its windows). A door opens, or a window is missing: the water comes in. Holes smaller than *Holes
  Ignored* (0.15 block) are taken as closed.
- **Everything follows the timeline**: go forward, the crater fills and the hut breaks; go back, it empties and the hut returns. In the world,
  an animation of the water starts again at each loop, with what it fills and breaks; without keyframes on the water, the waves start from
  the last save of the scene and the final state stays. Untick the water, hide or delete the scene: each block is put back.

The waves are high offshore and die near the shores and in shallow water. The same water is seen in the MC Viewport and
with F9. A material made of nodes shows as it is in Blender; for the game, click on *Convert Its Nodes to a Texture*.

Untick the panel, hide or delete the scene: the water is that of Minecraft again, and what the waves broke is put back.
Only spreading places real blocks of water, as usual.

### Procedural colors

Noise, bricks, gradients and mixes of nodes become by themselves, a moment after a change, one
image per object that the world can show (color, opacity, roughness, metal, relief, glow). Option *Convert Them by Themselves* of the *Minecraft* panel
of the material; the menu *Blenmine > Procedural Colors to Textures* does it at once.

## Where the data is

In `<world>/blendermine/scenes/<id>/`:

- `scene.blend`: a real Blender file, which Blender 5.4 opens normally;
- `display.bmd`: what Minecraft shows when Blender is closed, animation included;
- `versions/`: the last 20 saves.

`scenes.json` contains the positions, `lights.json` the blocks of light that were placed, `undo/` the blocks that conversions
replaced. The library is in
`%USERPROFILE%\.blendermine\library`. A deleted scene goes to `blendermine/deleted/`, it is not erased.

`scene.unsaved.blend` exists only if unsaved changes are left (a copy every 2 minutes): it is
opened again after a crash.

An outside `.blend` project **is never changed by itself**: the world keeps a copy of it. The menu *Blenmine >
Write Back to the Original Project* carries your changes over to it.

## What goes to the world

Meshes (with modifiers, shape keys and Geometry Nodes), instances, UVs, vertex colors, materials
(color, texture, opacity, emission, roughness, metal, occlusion, relief, glass, coat, even procedural), animations of objects, armatures and
shape keys, simulations baked by Blender (shapes that change go as whole meshes), speakers, films on textures. Lamps light
the blocks. The rest (cameras, complex nodes, compositing…) stays intact in the `.blend`, but is not seen in the world.

## Known limits

- Windows only, and Blender runs with OpenGL, not Vulkan.
- No VR. Tablet, 3D mouse and Asian input were tested with simulated events, not with the hardware;
  while an input method composes, the text in progress is shown by Blenmine, not by Blender.
- Materials in the game: the reflected world is seen from the middle of the object and made again one side at a time: a change around arrives there after one to a few
  seconds; creatures and players are there at each frame, drawn flat (eight at most). Four objects at most have a reflection of their own, within
  40 blocks; the others take that of the nearest one, or a simple sky and ground. Occlusion only takes into account what is on screen. Glass
  shows what is behind it, other glass included. The *Anisotropic* of an image is reduced to its average. EEVEE shows neither
  *Anisotropic* nor *Thin Film*: compare with Cycles. A *Mix Shader* is made in layers, one over the other (four at most). The images of one
  material must be laid in the same way (same UV, same *Mapping*); otherwise they are converted.
  Other shaders than the *Principled BSDF* are drawn near what they are: *Toon*, *Translucent*, *Subsurface Scattering* and *Sheen* as a matt color;
  *Shader to RGB* as its color in full light, without the bands of shadow of the cartoon (F9 shows them).
- An animation that changes the number of vertices (fluid, fracture, nodes) keeps a whole mesh per frame, compressed; over 256 MB, one frame
  in two, in four… Over 3000 frames, the animation is sampled; when the deformations exceed 160 MB,
  they are kept one frame in two, in three…, and the game goes smoothly from one to the next.
- F9: Minecraft itself draws the mobs, the players, the particles, the clouds, the hand, and the world when the head
  is under water. The picture of Blender is slightly late, which shows at the edge of near objects when you move.
- F9 asks a lot of the graphics card. On an integrated Radeon, with EEVEE: about 15 frames per second on simple
  ground, 4 to 13 in a dense forest; less with Cycles. *Minecraft* menu of the MC Viewport: distance, resolution, shadow
  detail.
- F9 with Cycles: as long as you do not move, the shadows of the creatures are made again only after 10 seconds, then 20, 40…; otherwise the picture
  would start again all the time and never get finer. The first picture of Blender appears only when its materials are ready (a few seconds the first time).
- Paths of the mobs: an object is cut there into cells of one block; a mob narrower than a block goes where it fits in the
  cell. A very irregular passage can still be judged impassable.
- `/blenmine import`: the text of signs becomes a Blender text object (Blender's font, not that of the game).
  A block dug in Blender is taken out of the world only by the conversion (`/blenmine blocks`), like the rest.
- MC Viewport and shadows: the 64 nearest creatures and items on the ground, within 48 blocks. Items on the ground do not
  turn there. A creature with the look of a scene is only a box there.
- Minecraft's light in EEVEE: it covers up to 48 blocks a side around the objects; in a larger scene, the
  part near the player. Without F9, the light around an object of more than 20 blocks in all three directions is measured
  every 2 blocks or more. With a shader pack, a shape that deforms gets it only at its vertices.
- Displacement: 200,000 triangles at most per object, 40,000 if you change nothing; not on instances made by nodes. *Bump Only* moves nothing, as in Blender.
- Shadows of Blender's lamps: the four nearest ones, up to 15 blocks from the lamp; a creature is a simple silhouette there; glass and blocks that give light
  cast none; corners keep a little light. Not with F9 (Blender does them).
- Objects that break blocks: 600 blocks per tick at most; the blocks broken by the explosion of a meteorite do not come back.
- Objects that hold water: a flood (tsunami, tide) only knows objects that do not move. The water of a basin rises by eighths of a block, like that of the game.
  The water of a container is opaque, has a single surface, and takes nothing from the sea it comes from.
- Ground: a box of 160 × 128 × 160 blocks at most at a time. The mesh is smooth but the world remains made of blocks.
- World generation: only in chunks created after the scene was saved.
- Portals: through a portal towards a place that the game does not have, one sees up to 6 chunks, without particles nor Blender's water, and its changed blocks arrive there in a quarter of a
  second; two such places at a time. The two openings should have the same size. One can neither hit nor build through it; a vehicle and what physics carries
  do not go through. Towards another dimension, the player stops for a fraction of a second. With a shader pack,
  Iris loads its shaders again for that dimension: a pause of a few seconds the first time the portal is in sight, and about a second of fog on crossing.
  Tested with and without Sodium.
- Shadows of the objects on the blocks: that of the sun (or of the moon) here, within 96 blocks. With a
  shader pack, they are its own: their edges are those of the pack, and transparent objects cast none.
- Ziplines and ropes: the curve at its place in Blender, without animation nor script. The grapple does not go around obstacles; the arms of the
  character do not rise.
- Zones of ambience: with a shader pack, the sky and the fog of the zone go over the picture of the pack (its clouds disappear in the sky of the
  zone); the daylight darkens the whole picture, lamps included. With F9, it is Blender's sky.
- Photo mode: with several players, the game goes on. The Cycles render shows the objects where they are in Blender (not where a script or physics took them), and the
  world up to 6 chunks, or to the distance of the MC Viewport if it is larger.
- Cost of a scene: measured for the view of the moment, on this computer; what its scripts, its physics and its water do is not counted.
- A render started by a Python script (`bpy.ops.render.render()` without `'INVOKE_DEFAULT'`) is always drawn by Minecraft.
- Water: reflections only show what is on screen; the rest is the color of the sky. Water seen through other water
  (behind a waterfall) is not seen. With a shader pack, it is drawn after the pack: it has neither its shadows nor its
  own reflections, and the rain in front of it is not seen. Beyond the render distance, the water of Distant Horizons remains
  its own.
  A boat leans for the eye only (60 degrees at most): its collision box stays straight, and the first-person view
  does not lean.
- Flood: floating debris is for the eye (260 at most): one does not walk on it. Frames and paintings hung on a broken wall
  fall as usual and do not come back when going back; nor do drowned creatures. A block placed instead of a broken block
  is kept, and the old one is lost. Caves fill up to 40 blocks below the sea. A hollow more than about 60 blocks
  wide may empty through its edge. Once opened, a car closed again under water is dry again. Animated objects do not hold back
  the water of a flood. After a change, the flood takes about one to
  a few seconds to be worked out again. When one arrives somewhere fast (flight, teleport), the water stays calm there meanwhile,
  and a neighbouring wave stops at the edge of the area, with a blue side.
- Compositor in the game: colors are exactly those of Blender; nodes that look around a pixel are approximated, in their order, then
  come the colors; an unknown node is ignored, and the panel says so. The picture of the game is never brighter than white: a *Glare* threshold
  over 1 is brought down to 0.97. It applies after the hand of the player, not on the interface. Sky of the scene: the clouds of the game stay in front;
  with a shader pack, the pack keeps its sky.
- Survival item: the item is a sheet of paper named after the scene; a placed copy is a scene of its own.
- Cutscenes: the player stays still meanwhile; the other players see nothing special.
- Minecraft library: the blocks that the game draws separately (chests…) are there only by their shape; the player is not there
  (*Import my Player* does it).
- Several players on one scene: the *World*, the water, the timeline, the compositor and the other settings of the scene are those of
  whoever opened it first. A changed shape arrives for the others about a second later, an object with large images
  later (200 MB at most). A renamed object is a new object for the others. A *driver* that runs Python is
  taken away when it comes from someone else. Tested with two players on one computer.
- Live physics: a hollow object is made of 28 convex pieces at most; an object that falls with another shape is convex; its deformations do not count; over
  some thirty blocks long it stays in its place; 400 objects
  per scene at most, and about 200 moving at the same time before the server slows down. A platform that
  changes its speed by more than 12 blocks per second at once lets what it carries slip.
- Weapons and bosses: the creature inside a boss has at most 1024 health points. A projectile follows its trajectory, without bouncing. Players are attacked
  in survival only.
- Quests: *going to* counts within 3 blocks of an object of the same scene. A quest is known to the whole scene, not to other scenes.
- Cloth and hair: 6000 vertices at most per cloth, 1500 strands per object (wider if there are more), within 72 blocks. A cloth does not touch
  itself and goes through Blender objects; each player sees their own. Still in the hand in first person, and with F9.
- Buildings with sliders: for those who have Blender (the complete jar is enough) and the right to change the scene; only one player at a time sets a scene.
- Volumes: 64 cells a side, six per scene, as they are at the frame where Blender is (animated smoke does not move); they cast no shadow on the
  blocks, go in front of the picture of a shader pack, and are seen neither in mirrors nor with F9 (Blender draws its own there).
- Cutting: the video has no sound; the blocks are those of the moment when the video is made, not those of the take; so are the particles and the time of day.
- Breaking: 120 pieces and 40,000 triangles at most per object. The pieces are made from the shape at the moment of saving.
- Colored light: it tints the picture of the game where a lamp gives light; the 64 nearest lamps, within 56 blocks. Water and
  glass take its color only through what is seen behind them. With a shader pack it comes after it, and the result depends
  on the pack. With F9, Blender lights its objects.
- Mirrors and screens: one picture per frame at most, in turn; 24 at a time, within 48 blocks; one sees about a hundred
  blocks in them. A curved mirror is seen from the middle of the object: what almost touches it may be a little displaced, and the picture changes there some ten times per second. A camera only sees what is
  loaded around the player. With F9, they keep their last picture, and in an F12 render a mirror shows the reflection seen from the player, not
  from the camera.
- Exported mod: its scripts have Python and its library, without *numpy* nor the other modules of Blender. Fabric 26.3 only. Not tested on a
  dedicated server, nor on Linux or macOS.
- Tested with Sodium 0.9.4, Iris 1.12.3 (packs MakeUp UltraFast and Lueur 8.1), Distant Horizons 3.4.1 and Entity Culling 1.12.3. Not tested
  with OptiFine nor other packs.
- With a shader pack, the objects are drawn by the pack (Iris 1.12.3, tested with MakeUp UltraFast), as entities, with their light and their shadows;
  the materials are added over the picture of the pack (tested with Lueur 8.1). In *Simple*, metal, roughness and glow are given to the pack in the
  LabPBR format; a pack that reads this format only on blocks does not show them. An F12 render takes 1.5 seconds more
  per frame.
- Blender add-ons work normally. Those that open their own Windows windows open them outside
  of Minecraft.
- Blender uses memory of its own, on top of Minecraft: 8 GB of RAM is a minimum. Up to 12 GB, **light mode** switches itself on: images of 1024 pixels at
  most in the world and in Blender (what is saved keeps its size), 128 MB instead of 512 for the shadows of EEVEE, viewports that rest while Blender is not on screen, and Minecraft gives back to
  Windows the memory that it does not use while Blender is open. `/blenmine light` tells whether it is on, `/blenmine light on`, `off` or `auto` changes it.
  With a graphics card that has no memory of its own, a scene that is too large can still stop the driver, which ends both programs: close what you do not
  use, and give Minecraft 3 GB rather than more.

## Versions

| Version | State | Reason |
|---|---|---|
| **Fabric 26.3** | **Supported** | Tested automatically in the game, and with the final `.jar` outside of development |
| NeoForge 26.x, Forge 26.x | Not supported | Adapter not written. The core (`mod/core`) depends on no loader |
| Fabric 26.1, 26.2 | Not supported | Adapter not written; drawing and input must be made again for these versions |
| 1.21.x | Not supported | Adapter not written; another rendering engine, GLFW input instead of SDL |
| 1.20.1 (Forge, Fabric), 1.19.2 | Not supported | Adapter not written; an even older rendering, Java 17 (the core compiles there) |
| macOS, Linux | Not supported | The Minecraft platform of Blender is written for Windows |

## Testing

From `mod\`:

- `.\gradlew.bat :core:probe`: Blender without Minecraft;
- `.\gradlew.bat :fabric-26.3:runClient -PbmTest=<scenario>`: in the game. Scenarios: `edit`, `restart` (after
  `edit`), `project`, `blocks`, `leave`, `crash` (after `leave`), `resize`, `windows`; `host` and `guest` together.
  With `"-PbmArgs=--python <folder of the project>/blender/tests/remote.py"`: `solid`,
  `scripts`, `tools`, `materials`, `replace`, `mcrenderer`, `flicker`, `mobs`, `save`, `viewport`, `game`, `terrain`,
  `shades`, `held`, `undo`, `versions`, `share`, `water`, `water_boats`, `water_tsunami`, `water_flood`, `deluge`, `deluge_loops`, `deluge_ponds` (waves that pass over ponds and full hollows), `deluge_car`, `deluge_render`, `deluge_cut` then `deluge_after` (game cut short), `deluge_host` and `deluge_guest` (two players), `water_tall`, `water_physics`, `water_keys`, `water_blender`, `water_more`, `water_sea`,
  `deluge_world` (a copy of another world, to put in `run/saves/Ditch`), `water_panel`, `f_render`, `f_world`, `f_creatures`, `f_play`, `f_input`, `f_library` (features of 0.7.0), `b_physics`, `b_lights`, `b_views`, `b_mod`, `b_labpbr` (with `-PbmRun=run-iris` and the pack
  "BM LabPBR" of `blender/tests`), `b_together_host` and `b_together_guest` together (0.8.0), `b_blast` (0.8.1), `m_gallery`, `m_live`, `m_cost` (materials, 0.9.0), `e_light`, `e_move`, `e_zones`, `e_photo`, `e_menu`, `e_two_host` and `e_two_guest` together (0.10.0), `g_looks`, `g_drive`, `g_water`, `g_post`, `g_arms`, `g_boss`, `g_talk`,
  `g_cloth`, `g_tune`, `g_fog`, `g_film` (0.11.0), `h_relief`, `h_mirror`, `h_portal`, `h_nether`, `h_lamps`, `h_wreck`, `h_lock`, `h_vessel`, `h_ground`, `h_grow`, `h_mod` (0.12.0), `still` (F9 without moving, 0.12.1); `try` opens a world and follows `run/try.txt`, to look for a bug;
- `.\gradlew.bat :core:crashProbe`: a Blender that crashes or is stuck never stays in memory (4 minutes);
- `.\gradlew.bat :core:physicsProbe`: the physics, without Blender nor Minecraft;
- `runtime\blendermine-blender.exe -b --factory-startup --python blender\tests\english.py -- en_US`: no French is left in an English Blender (`fr_FR`: what is translated);
- `runtime\blendermine-blender.exe -b --factory-startup --python blender\tests\materials.py`: the nodes of materials are read as Blender reads them (switched off, in groups, other shaders);
- `:fabric-26.3:prodClient -PbmTest=b_mod_after -PbmMods=<exported mod> -PbmRuntime=C:/none`: an exported mod, alone and without Blender (`h_mod_after`: with its scripts, and its world generation);
  `-PbmTest=b_bundle -PbmMods=<complete jar> -PbmRuntimes=<empty folder>`: the installation in a single file.

See also [CHANGELOG.md](CHANGELOG.md), [docs/BUILDING.md](docs/BUILDING.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [LICENSE](LICENSE) and [THIRD_PARTY.md](THIRD_PARTY.md).
