# Construire Blenmine depuis ses sources

[English](BUILDING.md) · Français

Il faut Windows 64 bits, environ 60 Go libres, Git avec Git LFS, Visual Studio 2026 (C++ pour ordinateur) et un JDK 25.

## 1. Blender

Blenmine part d'un Blender ordinaire. Les noms des dossiers comptent : `Code_Source_Blender` se place à côté de `blender/` et `mod/`.

```powershell
git clone https://projects.blender.org/blender/blender.git Code_Source_Blender
git -C Code_Source_Blender checkout 1af71923b265946ea69f15f9f71701935d40e8a3
git -C Code_Source_Blender -c submodule.lib/windows_x64.update=checkout submodule update --init lib/windows_x64
cd Code_Source_Blender
.\make.bat 2026
```

Les bibliothèques sont celles du commit `877c39f494ea17402a1d9ce8cc078bddb754cc74` de
https://projects.blender.org/blender/lib-windows_x64 ; les recettes qui les construisent, avec l'adresse de chaque source, sont dans
`Code_Source_Blender/build_files/build_environment`. Le résultat doit être dans `build_windows_x64_vc18_Release`, à côté de `Code_Source_Blender`.
Avec l'archive des sources de Blender au lieu de Git, il ne reste que les bibliothèques à récupérer, dans `Code_Source_Blender/lib/windows_x64`.

## 2. Le Blender de Blenmine

```powershell
powershell -ExecutionPolicy Bypass -File blender\build_blender.ps1
```

Le script compile les fichiers de `blender/ghost` et `blender/source` et ceux que `blender/patches` modifie, puis les lie au build de
l'étape 1, qui n'est pas modifié. Le résultat est dans `runtime/`.

## 3. Le mod

Depuis `mod\` :

```powershell
.\gradlew.bat :fabric-26.3:build :fabric-26.3:completeJar
```

Les jars sont dans `mod/fabric-26.3/build/libs`. `completeJar` met `runtime/` dans le jar ; au passage, il remplace le nom de votre dossier
utilisateur, que le compilateur a écrit dans les chemins du programme, par un autre de même longueur (`Blenmine-Builder`). Rien d'autre ne
diffère du programme de l'étape 2.

Pour CurseForge, où un mod n'a le droit ni de contenir ni d'écrire un programme :

```powershell
.\gradlew.bat :fabric-26.3:curseforgeJar
```

La tâche fabrique `…-curseforge.jar`, sans Blender et sans les classes qui écrivent des programmes (`Unpacker`, `PythonBox`, `ModExport`), et
`blenmine-blender-<id>-windows-x64.zip`, que les joueurs téléchargent et extraient eux-mêmes. `download_page` et `blender_release`, dans
`mod/gradle.properties`, forment l'adresse que le bouton du jeu donne au navigateur.
