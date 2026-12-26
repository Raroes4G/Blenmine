# Blenmine

**Le vrai Blender, dans Minecraft.** Pas une imitation : son interface, ses outils et ses fichiers `.blend`, dans le jeu. Ce que vous modélisez apparaît en direct dans le monde, et y reste quand Blender est fermé.

> **C'est une bêta.** Elle a été testée sur un seul ordinateur. Sauvegardez vos mondes, et dites-nous ce qui casse.

## Ce qu'on peut faire

- Appuyer sur **F8** : Blender s'ouvre dans le jeu. Modeler, sculpter, animer ; le monde le montre aussitôt.
- Marcher sur ses objets, les conduire, les casser, les laisser tomber : collisions, physique, véhicules, scripts Python.
- Voir les matériaux de Blender dans le jeu : métal, rugosité, verre, miroirs.
- Appuyer sur **F9** : EEVEE ou Cycles dessine le monde lui-même.
- Changer des blocs en maillages et des maillages en blocs ; remplacer une créature ou un objet par un modèle.
- Vagues, marées et tsunamis ; portails ; quêtes ; cinématiques ; mode photo.
- Plusieurs joueurs sur une même scène. Exporter une création comme un mod à part.

## Ce qu'il faut

- **Windows 64 bits uniquement**, 8 Go de mémoire au strict minimum, 1 Go libre sur le disque
- Minecraft 26.3, Fabric Loader 0.19 ou plus récent, Fabric API

## À lire avant d'installer

- **Le mod contient un programme.** Blenmine a besoin d'un Blender modifié, qui est dans le fichier (environ 280 Mo). Au premier F8, le mod **demande** s'il peut l'installer, et dit où : `.blendermine\runtimes` dans votre dossier utilisateur, 740 Mo. Si vous refusez, rien n'est écrit. Rien n'est téléchargé. Un Blender que vous avez déjà n'est pas modifié.
- Pour l'enlever : supprimez le mod, puis le dossier `.blendermine` de votre dossier utilisateur. Copiez d'abord `.blendermine\assets` et `.blendermine\library` pour garder votre bibliothèque.
- Le programme n'est pas signé : Windows ou un antivirus peut vous avertir. Les sources et les sommes de contrôle sont publiées avec le fichier.
- Une scène Blender peut contenir des scripts Python, et un script peut tout faire sur votre ordinateur. Ceux du monde d'un autre ne tournent pas sans votre accord : ne le donnez que si vous faites confiance à leur auteur.

## Pas encore testé

Cartes graphiques NVIDIA et Intel, serveurs dédiés, deux joueurs sur deux ordinateurs, OptiFine. Testé avec une carte AMD intégrée, Sodium, Iris (MakeUp UltraFast, Lueur) et Distant Horizons.

## Fait avec une IA

L'essentiel du code et des textes de Blenmine a été écrit par une IA (Claude), qui a aussi dessiné le logo avec un script, dirigée et testée par un humain. Blender lui-même est l'œuvre des auteurs de Blender.

## Licence

GPL-3.0-or-later, sources incluses. Blender © Blender Authors.

*Blenmine est un projet indépendant. Il n'est ni édité ni approuvé par la Blender Foundation, Mojang ou Microsoft. « Blender » est une marque déposée de la Blender Foundation.*
