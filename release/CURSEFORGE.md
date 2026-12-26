# Blenmine

**The real Blender, inside Minecraft.** Not an imitation: its interface, its tools and its `.blend` files, in the game. What you model appears live in the world, and stays there when Blender is closed.

> **This is a beta.** It was tested on a single computer. Back up your worlds, and tell us what breaks.

## Before you install: one program to download yourself

**This mod does not contain Blender, and downloads nothing by itself.** To model, it needs *the Blender of Blenmine*: a modified version of Blender, free and open source, that can draw inside the window of Minecraft. The ordinary Blender does not work here, because it cannot do that.

1. Put the mod and Fabric API in the `mods` folder.
2. In a world, press **F8**, then **Download**: your browser downloads [`@FILE@`](@LINK@) (@MB@ MB) from [our page on GitHub](@PAGE@).
3. Press **Open the folder**, and extract the archive there: `%USERPROFILE%\.blendermine\runtimes`
4. Come back to the game: it sees Blender and opens it by itself.

*Disclaimer: this program comes from the authors of Blenmine. It is neither published nor approved by the Blender Foundation, CurseForge, Mojang or Microsoft, and CurseForge does not check it. It is not signed, so Windows or an antivirus may warn you. Its complete sources and its checksums are published next to it, and the sources of the mod are at https://github.com/Raroes4G/Blenmine. A Blender you already have is not changed. To remove it, delete the folder.*

Without it, the mod still shows the scenes that others made: a player who only visits needs nothing more.

## What you can do

- Press **F8**: Blender opens in the game. Model, sculpt, animate; the world shows it at once.
- Walk on your objects, drive them, break them, let them fall: collisions, physics, vehicles, Python scripts.
- See Blender's materials in the game: metal, roughness, glass, mirrors.
- Press **F9**: EEVEE or Cycles draws the world itself.
- Turn blocks into meshes and meshes into blocks; replace a creature or an item with a model.
- Waves, tides and tsunamis; portals; quests; cutscenes; photo mode.
- Several players on one scene.

One thing is missing from this edition: exporting a creation as a mod of its own, because a mod may not write programs here.

## What you need

- **64-bit Windows** to model, 8 GB of memory at the very least, 1 GB free on the disk
- Minecraft 26.3, Fabric Loader 0.19 or newer, Fabric API

## Safety

A Blender scene can contain Python scripts, and a script can do anything on your computer. Those of someone else's world do not run until you allow them: do it only if you trust their author.

## Not tested yet

NVIDIA and Intel graphics cards, Linux and macOS, dedicated servers, two players on two computers, OptiFine. Tested with an AMD integrated card, Sodium, Iris (MakeUp UltraFast, Lueur) and Distant Horizons.

## Made with AI

Most of the code and of the texts of Blenmine was written by an AI (Claude), which also drew the logo with a script, directed and tested by a human. Blender itself is the work of the Blender authors.

## License

GPL-3.0-or-later, sources included. Blender © Blender Authors.

*Blenmine is an independent project. It is neither published nor approved by the Blender Foundation, Mojang or Microsoft. "Blender" is a registered trademark of the Blender Foundation.*
