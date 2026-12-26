# Building Blenmine from its sources

English · [Français](BUILDING.fr.md)

You need 64-bit Windows, about 60 GB free, Git with Git LFS, Visual Studio 2026 (C++ desktop) and a JDK 25.

## 1. Blender

Blenmine is built on an ordinary Blender. The folder names matter: `Code_Source_Blender` stands next to `blender/` and `mod/`.

```powershell
git clone https://projects.blender.org/blender/blender.git Code_Source_Blender
git -C Code_Source_Blender checkout 1af71923b265946ea69f15f9f71701935d40e8a3
git -C Code_Source_Blender -c submodule.lib/windows_x64.update=checkout submodule update --init lib/windows_x64
cd Code_Source_Blender
.\make.bat 2026
```

The libraries are those of the commit `877c39f494ea17402a1d9ce8cc078bddb754cc74` of
https://projects.blender.org/blender/lib-windows_x64; the recipes that build them, with the address of each source, are in
`Code_Source_Blender/build_files/build_environment`. The result must be in `build_windows_x64_vc18_Release`, next to `Code_Source_Blender`.
If you use the archive of the sources of Blender instead of Git, only the libraries remain to be fetched, into `Code_Source_Blender/lib/windows_x64`.

## 2. The Blender of Blenmine

```powershell
powershell -ExecutionPolicy Bypass -File blender\build_blender.ps1
```

It compiles the files of `blender/ghost` and `blender/source` and those that `blender/patches` changes, then links them with the build of
step 1, which is not changed. The result is in `runtime/`.

## 3. The mod

From `mod\`:

```powershell
.\gradlew.bat :fabric-26.3:build :fabric-26.3:completeJar
```

The jars are in `mod/fabric-26.3/build/libs`. `completeJar` puts `runtime/` in the jar; on the way it replaces the name of your user folder,
which the compiler wrote in the paths of the program, with another of the same length (`Blenmine-Builder`). Nothing else differs from
the program of step 2.

For CurseForge, where a mod may neither contain nor write a program:

```powershell
.\gradlew.bat :fabric-26.3:curseforgeJar
```

It makes `…-curseforge.jar`, without Blender and without the classes that write programs (`Unpacker`, `PythonBox`, `ModExport`), and
`blenmine-blender-<id>-windows-x64.zip`, which players download and extract themselves. `download_page` and `blender_release` in
`mod/gradle.properties` make the address that the button of the game gives to the browser.
