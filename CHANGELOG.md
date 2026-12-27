# Changelog

English · [Français](CHANGELOG.fr.md)

## 0.13.0-beta.4

- **Crashes on computers with little memory** (8 GB, and a graphics card without its own): with a large scene, the graphics memory filled up, the graphics driver stopped answering, and Windows ended Blender and Minecraft together. Several causes are gone:
  - the images of a scene were kept uncompressed, twice in Minecraft: they are now kept once, compressed, and go to the graphics card little by little (the game no longer stops when a large scene appears);
  - pictures as large as the screen were made again each time a reflection was drawn;
  - Minecraft gives back to Windows the memory that it does not use while Blender is open.
- **Light mode**, by itself on computers with 12 GB or less: smaller images on the graphics card, less room for the shadows of EEVEE, and one EEVEE instead of two with F9. What is saved keeps its quality. `/blenmine light` tells and changes it.

## 0.13.0-beta.3

- **Materials that were grey metal in the game** although they were right in Blender: nodes and links that are switched off (M key), as in many character rigs, were read as if they were on. They now count as in Blender.
- Shaders inside of node groups are read, with their colour, roughness, metal and images; before, the object was plain grey.
- *Subsurface Scattering*, *Translucent*, *Toon*, *Sheen*, *Hair* and *Specular BSDF* keep their colour. *Shader to RGB* (cartoon materials) shows its colour in full light.
- For a scene saved with an older version: open it once in Blender (F8) and save it, its materials are read again.

## 0.13.0-beta.2

- CurseForge edition: the button downloads the Blender of Blenmine directly, and the game opens it by itself once it is extracted.

## 0.13.0-beta.1 — first beta

- **The mod is called Blenmine** (BlenderMine until 0.12.3). Worlds, projects and settings of before still work: the folders, the `.blendermine` files and the identifier of the mod keep the first name, and the command `/blendermine` still answers next to `/blenmine`.
- **The mod asks before it installs its Blender**, and says where: with F8, F9, the photo mode and the commands. Escape or *Not now* writes nothing.
- The folder is shown again during the installation, then in the chat, with a link to open it. `/blenmine install` says it at any time.
- The scripts of a world no longer install Blender by themselves: they wait, and the chat offers the installation.
- **A CurseForge edition** without any program in it: the player downloads the Blender of Blenmine and extracts it, the mod says how and finds it.
- F9 no longer switches itself off while Blender is being installed.
- The files of Blender no longer contain the folders of the computer that built them.

## Before

| Version | What came |
|---|---|
| 0.12 | Displacement, curved mirrors, shadows of Blender lamps, portals, carving the ground, objects that break blocks or hold water, world generation. English by default. A crashed Blender no longer stays in memory |
| 0.11 | Vehicles, joints, weapons, bosses, quests, live cloth and hair, fog, video cutting |
| 0.10 | Photo mode, menu of the scenes, zones of ambience, ziplines, moving platforms, soft shadows |
| 0.9 | Blender materials in the game, live |
| 0.8 | Live physics, breakable objects, colored light, mirrors, several players on one scene, export as a mod, one-file installation |
| 0.7 | Compositor in the game, sky, particles, motion capture, item of a scene, Asset Browser library |
| 0.4 – 0.6 | Minecraft's water: waves, tides, tsunamis and floods |
| 0.1 – 0.3 | Blender in Minecraft, MC Viewport, F9, collisions, Python scripts, shader packs |
