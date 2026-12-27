# Historique

[English](CHANGELOG.md) · Français

## 0.13.0-beta.3

- **Des matériaux étaient gris et métalliques dans le jeu** alors qu'ils étaient bons dans Blender : les nœuds et les liens désactivés (touche M), comme dans beaucoup de rigs de personnages, étaient lus comme s'ils étaient actifs. Ils comptent maintenant comme dans Blender.
- Les shaders placés dans des groupes de nœuds sont lus, avec leur couleur, leur rugosité, leur métal et leurs images ; avant, l'objet était gris uni.
- *Subsurface Scattering*, *Translucent*, *Toon*, *Sheen*, *Hair* et *Specular BSDF* gardent leur couleur. *Shader to RGB* (matériaux de dessin animé) montre sa couleur en pleine lumière.
- Pour une scène enregistrée avec une version d'avant : ouvrez-la une fois dans Blender (F8) et enregistrez-la, ses matériaux sont relus.

## 0.13.0-beta.2

- Édition CurseForge : le bouton télécharge directement le Blender de Blenmine, et le jeu l'ouvre tout seul une fois extrait.

## 0.13.0-beta.1 — première bêta

- **Le mod s'appelle Blenmine** (BlenderMine jusqu'à la 0.12.3). Les mondes, les projets et les réglages d'avant marchent toujours : les dossiers, les fichiers `.blendermine` et l'identifiant du mod gardent le premier nom, et la commande `/blendermine` répond encore à côté de `/blenmine`.
- **Le mod demande avant d'installer son Blender**, et dit où : avec F8, F9, le mode photo et les commandes. Échap ou *Pas maintenant* n'écrit rien.
- Le dossier est rappelé pendant l'installation, puis dans le chat, avec un lien pour l'ouvrir. `/blenmine install` le redit à tout moment.
- Les scripts d'un monde n'installent plus Blender d'eux-mêmes : ils attendent, et le chat propose l'installation.
- **Une édition CurseForge** sans aucun programme dedans : le joueur télécharge le Blender de Blenmine et l'extrait, le mod dit comment et le trouve.
- F9 ne s'éteint plus tout seul pendant que Blender s'installe.
- Les fichiers de Blender ne contiennent plus les dossiers de l'ordinateur qui les a construits.

## Avant

| Version | Ce qui est arrivé |
|---|---|
| 0.12 | Relief, miroirs courbes, ombres des lampes de Blender, portails, terrain à sculpter, objets qui cassent les blocs ou retiennent l'eau, génération du monde. Anglais par défaut. Un Blender planté ne reste plus en mémoire |
| 0.11 | Véhicules, articulations, armes, boss, quêtes, tissus et cheveux en direct, brouillard, montage vidéo |
| 0.10 | Mode photo, menu des scènes, zones d'ambiance, tyroliennes, plateformes mobiles, ombres douces |
| 0.9 | Matériaux de Blender dans le jeu, en direct |
| 0.8 | Physique en direct, objets cassables, lumière colorée, miroirs, plusieurs joueurs sur une scène, export en mod, installation en un seul fichier |
| 0.7 | Compositeur dans le jeu, ciel, particules, capture de mouvement, objet d'une scène, bibliothèque |
| 0.4 – 0.6 | L'eau de Minecraft : vagues, marées, tsunamis et inondations |
| 0.1 – 0.3 | Blender dans Minecraft, MC Viewport, F9, collisions, scripts Python, packs de shaders |
