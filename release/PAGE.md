# Blenmine

**The real Blender, inside Minecraft.** Not an imitation: its interface, its tools and its `.blend` files, in the game. What you model appears live in the world, and stays there when Blender is closed.

> **This is a beta.** It was tested on a single computer. Back up your worlds, and tell us what breaks.

## What you can do

- Press **F8**: Blender opens in the game. Model, sculpt, animate; the world shows it at once.
- Walk on your objects, drive them, break them, let them fall: collisions, physics, vehicles, Python scripts.
- See Blender's materials in the game: metal, roughness, glass, mirrors.
- Press **F9**: EEVEE or Cycles draws the world itself.
- Turn blocks into meshes and meshes into blocks; replace a creature or an item with a model.
- Waves, tides and tsunamis; portals; quests; cutscenes; photo mode.
- Several players on one scene. Export a creation as a mod of its own.

## What you need

- **64-bit Windows only**, 8 GB of memory at the very least, 1 GB free on the disk
- Minecraft 26.3, Fabric Loader 0.19 or newer, Fabric API

## Read before installing

- **The mod contains a program.** Blenmine needs a modified Blender, which is in the file (about 280 MB). At the first F8 the mod **asks** whether it may install it, and says where: `.blendermine\runtimes` in your user folder, 740 MB. Say no and nothing is written. Nothing is downloaded. A Blender you already have is not changed.
- To remove it: delete the mod, then the folder `.blendermine` of your user folder. Copy `.blendermine\assets` and `.blendermine\library` first if you want to keep your library.
- The program is not signed: Windows or an antivirus may warn you. The sources and the checksums are published with the file.
- A Blender scene can contain Python scripts, and a script can do anything on your computer. Those of someone else's world do not run until you allow them: do it only if you trust their author.

## Not tested yet

NVIDIA and Intel graphics cards, dedicated servers, two players on two computers, OptiFine. Tested with an AMD integrated card, Sodium, Iris (MakeUp UltraFast, Lueur) and Distant Horizons.

## Made with AI

Most of the code and of the texts of Blenmine was written by an AI (Claude), which also drew the logo with a script, directed and tested by a human. Blender itself is the work of the Blender authors.

## License

GPL-3.0-or-later, sources included. Blender © Blender Authors.

*Blenmine is an independent project. It is neither published nor approved by the Blender Foundation, Mojang or Microsoft. "Blender" is a registered trademark of the Blender Foundation.*
