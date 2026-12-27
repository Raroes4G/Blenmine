# Blenmine

<img src="release/logo/logo-400.png" width="160" alt="Blenmine">

[English](README.md) · Français

Le vrai Blender dans Minecraft : son interface, ses outils, ses fichiers `.blend`. Ce que vous créez apparaît en direct
dans le monde et y reste, même Blender fermé.

Blenmine n'est ni édité ni approuvé par la Blender Foundation, Mojang ou Microsoft.
**Bêta** : testée sur un seul ordinateur ; sauvegardez vos mondes. L'essentiel du code et des textes a été écrit par une IA (Claude), dirigée et testée par un humain.

## Installer

Il faut Windows 64 bits, Minecraft 26.3, Fabric Loader 0.19 ou plus récent, Fabric API, et Java 25.

**En un seul fichier** : `blenmine-fabric-26.3-<version>-complete.jar` (environ 280 Mo) contient le mod et son Blender. Mettez-le
avec Fabric API dans le dossier `mods`, rien d'autre. Au premier F8, le mod **demande avant d'installer Blender**, et dit où :
`%USERPROFILE%\.blendermine\runtimes` (740 Mo, moins d'une minute) ; tous vos profils s'en servent. Après un refus, rien n'est écrit, et F8
redemande. `/blenmine install` dit où il est. Pour l'enlever, supprimez ce dossier ; après une mise à jour du mod, celui de la version
d'avant peut partir aussi. Le jar complet se fabrique avec
`.\gradlew.bat :fabric-26.3:completeJar`, après l'étape 1 ci-dessous.

**Depuis CurseForge** : `blenmine-fabric-26.3-<version>-curseforge.jar` (2 Mo) ne contient aucun programme et n'en télécharge aucun, comme le veulent les
règles du site. Au premier F8, le mod dit quelle archive télécharger ([le Blender de Blenmine](https://github.com/Raroes4G/Blenmine-Blender)) et où l'extraire,
puis l'ouvre tout seul. Il a tout, sauf l'export en mod.

**Avec un Blender construit sur cet ordinateur** (le `.jar` léger) :

1. Construire le Blender adapté (moins d'une minute, à partir de `build_windows_x64_vc18_Release`, qui n'est pas modifié) :
   `powershell -ExecutionPolicy Bypass -File blender\build_blender.ps1`
2. Construire le mod, depuis `mod\` : `.\gradlew.bat :fabric-26.3:build`
3. Copier `mod\fabric-26.3\build\libs\blenmine-fabric-26.3-<version>.jar` et Fabric API dans le dossier `mods`.

Le script de l'étape 1 écrit l'emplacement de Blender dans `%USERPROFILE%\.blendermine\runtime.txt` ; le mod le lit. Ne
déplacez donc pas le dossier du projet sans relancer `build_blender.ps1 -RuntimeOnly`.

## Langue

Tout est en anglais par défaut. Dans Minecraft, les textes de Blenmine sont en français quand le jeu est en français. Dans Blender, ils le sont quand son
interface l'est (*Edit > Preferences > Interface > Language*) ; les titres des panneaux suivent au démarrage suivant de Blender.

## Utiliser

| Action | Effet |
|---|---|
| **F8** | Ouvre la scène en cours ; sinon la plus proche (48 blocs), la dernière ouverte, ou une nouvelle. Dans Blender : revient au jeu |
| **Maj + F8** | Le menu des scènes : miniatures, poser, cacher, dupliquer, partager, et ce que chacune coûte |
| **F12** | Mode photo : le jeu s'arrête, la caméra est libre ; photo du jeu ou rendu Cycles |
| **F4** | Commence et arrête un tournage. **Maj + F4** pose une caméra, **Ctrl + F4** ouvre le montage et l'export vidéo |
| **F9** | Change le moteur qui dessine le jeu : Minecraft, ou celui choisi dans Blender (EEVEE, Cycles, Workbench, MC Renderer, extension) |
| **F10** | Prend la scène proche : clic gauche pour la poser, molette pour tourner, Maj + molette pour la taille, clic droit pour annuler. Sprint maintenu : hors de la grille |
| **Maj + F10** | Choisit des blocs en deux clics gauches ; clic droit : les modifier dans Blender |
| **Ctrl + S** (dans Blender) | Sauvegarde dans le monde |
| **F7** (dans Blender) | Change la disposition : plein écran, Blender à côté du monde, fenêtre |
| Glisser un `.blend` sur Blender | Ouvre ce projet dans la scène |
| `/blenmine new`, `list`, `open`, `delete` | Gère les scènes |
| `/blenmine here`, `rotate`, `scale`, `rename` | Place et nomme une scène |
| `/blenmine play`, `stop` | Joue ou arrête l'animation |
| `/blenmine import <de> <à>` | Transforme des blocs en maillage modifiable |
| `/blenmine blocks <scène> [bloc]` | Transforme les maillages d'une scène en blocs, et la cache. `blocks undo` revient en arrière, `blocks undo 3` de trois conversions |
| `/blenmine hide`, `show` | Cache ou remontre une scène |
| `/blenmine replace <scène> entity <joueur ou mob>` | Donne à ce joueur ou à ce mob l'apparence de la scène. `type <espèce>` : à toute l'espèce ; `nothing` : annule |
| `/blenmine library save`, `list`, `place` | Garde une scène dans votre bibliothèque, pour la poser dans n'importe quel monde |
| `/blenmine versions <scène>`, `restore <scène> <version>` | Montre ce qui a été sauvegardé, et y revient |
| `/blenmine share <scène>`, `receive <fichier>` | Met une scène dans un fichier à donner, ou pose celle d'un fichier |
| Glisser un `.blendermine` sur le jeu | Pose cette scène devant vous |
| `/blenmine light` | Dit si le mode léger est actif, pour les ordinateurs qui ont peu de mémoire ; `on`, `off` ou `auto` après pour choisir |
| `/blenmine install` | Dit où Blender est installé ; sinon, où il le serait, et le propose |
| `/blenmine scripts allow <scène>` | Autorise les scripts d'une scène écrite ailleurs |
| `/blenmine item <scène> [nombre]` | Donne la scène comme objet de survie |
| `/blenmine duplicate <scène>` | Pose une copie de la scène devant vous |
| `/blenmine grapple` | Donne un grappin |
| `/blenmine cutscene <scène> [joueurs]` | Joue la cinématique de la scène |
| `/blenmine weapon <scène>` | Donne la scène comme arme ou outil |
| `/blenmine boss <scène>` | Fait venir le boss de la scène |
| `/blenmine tune <scène>` | Règle un bâtiment à curseurs |
| `/blenmine generate <scène>`, `locate <scène>` | Fait apparaître ici une scène de la génération du monde ; dit où est la plus proche |

F4, F7, F8, F9, F10 et F12 se changent dans les options de Minecraft. Tous les autres raccourcis vont à Blender.

1 unité Blender = 1 bloc ; le Z de Blender est la hauteur.

Pour faire une autre scène : menu *Blenmine > Scènes du monde > Nouvelle scène ici*.

### Sauvegarder

Le monde montre toujours la scène ouverte dans Blender, sauvegardée ou non. En sortant de Blender, en changeant de scène
ou en quittant le monde avec des changements non sauvegardés, le jeu demande quoi faire. Le bouton *Sauvegarder dans le
monde*, en haut de Blender, est allumé tant qu'il reste quelque chose à sauvegarder.

### Revenir à une ancienne version

Chaque sauvegarde dans le monde est gardée : les 20 dernières de chaque scène. Menu *Blenmine > Versions de la scène*, ou
`/blenmine versions <scène>` puis un clic. Ce qui n'était pas sauvegardé l'est d'abord : rien ne se perd, on peut revenir
dans l'autre sens.

### Partager une scène

*Blenmine > Partager dans un fichier* écrit `<jeu>/blendermine/shared/<nom>.blendermine`, avec les textures, les sons, les
films et les scripts. Pour poser une scène reçue : glissez le fichier sur la fenêtre du jeu, dans un monde, ou mettez-le dans ce
dossier et utilisez `/blenmine receive`. Les scripts d'une scène reçue ne tournent pas avant
`/blenmine scripts allow`. Le fichier contient tout le projet, y compris ce qui n'est pas visible dans le monde ; le
`.blend` garde aussi le nom du dossier où il a été écrit.

### MC Viewport

Dans le menu *Editor Type*, à côté de *3D Viewport*. C'est la même vue 3D, avec les blocs, le soleil et le ciel de
Minecraft autour, et les mobs et joueurs proches dans leur pose du moment, avec ce qu'ils tiennent et portent, et les objets
posés au sol. Le menu *Minecraft* de son en-tête règle la
distance, la lumière et la vue du joueur. Les blocs ne sont jamais écrits dans le `.blend`.

### La lumière de Minecraft dans Blender

Dans le MC Viewport et avec F9, EEVEE reçoit la lumière que Minecraft a calculée bloc par bloc autour de la scène : une
torche éclaire vos objets, un mur l'arrête, et une grotte est sombre même à midi. Dans l'autre sens, les blocs et les
créatures arrêtent les lampes de Blender et font de l'ombre sur vos objets. Cycles calcule tout cela lui-même à partir des
blocs. Workbench n'a pas de lumières.

Sans F9, les objets suivent aussi cette lumière, de bloc en bloc : un long mur est clair près d'une torche et sombre à
l'autre bout, avec le rendu normal comme avec un pack de shaders.

### MC Renderer

Un moteur de plus dans la liste *Render Engine* de Blender, à côté d'EEVEE et Cycles.

- **En jeu (F9)** : Minecraft dessine le monde, avec son rendu ou le pack de shaders actif, et Blender dessine vos objets.
  C'est bien plus rapide que de confier tout le monde à Blender.
- **Dans la vue 3D, mode *Rendered*** : le monde tel que Minecraft le montre, en direct, créatures et joueurs compris.
- **Rendu d'image ou d'animation (F12, Ctrl + F12)** : le monde vu par la caméra Blender. Mettez *Color Management > View*
  sur *Standard* pour garder les couleurs du jeu.

**Qui dessine vos objets** se choisit dans l'onglet *Render*, tout en haut : *Objets Blender* (aussi dans le menu *Minecraft*
du MC Viewport). Le choix vaut pour les trois, et l'onglet montre les réglages de ce moteur.

| Objets Blender | Pour |
|---|---|
| **EEVEE** (par défaut) | Métal, rugosité, reflets et ombres, avec la lumière de Minecraft |
| **Shaders de Minecraft** | Le rendu du jeu, ou son pack de shaders (Iris) : même éclairage que les blocs, ombres sur les blocs. Métal, rugosité et lueur si le pack lit le LabPBR sur les entités ; pas le relief |
| **Cycles** | Le plus réaliste : les blocs et les créatures se reflètent dans vos objets. En jeu l'image est granuleuse dès qu'on bouge ; pour F12, il va au bout de ses échantillons |
| **Workbench** | Simple et rapide |
| Moteur d'une extension | S'il sait dessiner une vue 3D. Pas testé |

Sans F9, les objets sont dessinés par Minecraft, ou par son pack de shaders, et leurs matériaux par Blenmine :

### Matériaux en jeu, sans F9

Le matériau *Principled BSDF* se voit dans le monde comme dans Blender, en direct, avec ou sans pack de shaders :

- **Rugosité et métal** : l'objet reflète ce qui l'entoure (blocs, ciel, autres objets), net s'il est poli, flou s'il est rugueux ;
  le soleil et les quatre lampes de Blender les plus proches y font une tache de lumière.
- **Occlusion ambiante** : les coins des objets, et là où ils touchent un bloc ou un autre objet, sont plus sombres. Une carte d'occlusion
  marche aussi : multipliée avec la couleur, ou branchée sur *Occlusion* du groupe *glTF Material Output*.
- **Opacité** : un nombre, une image, ou un *Mix Shader* avec *Transparent*. Si l'image est tout ou rien (grille, feuilles), l'objet est découpé.
- **Relief** : image de *normal map*. **Lueur** : couleur ou image. **Verre** (*Transmission*) : on voit au travers, déformé selon l'*IOR* et
  flou selon la rugosité. **Vernis** (*Coat*), **velours** (*Sheen*), *Specular*, et un peu de *Subsurface*.
- **Métal brossé** (*Anisotropic*, *Rotation*, nœud *Tangent*) : le reflet s'étire. **Film mince** (*Thin Film*) : les couleurs d'une bulle de savon ou d'une
  flaque d'essence, qui changent avec l'angle ; l'épaisseur peut venir d'une image ou d'un bruit.

- **Déplacement** (*Displacement*, *Vector Displacement*) : avec *Displacement Only* ou *Displacement and Bump*, le relief **déforme vraiment** la surface, comme dans
  Cycles, quels que soient les nœuds. L'objet est découpé finement (onglet *Matériau*, *Minecraft : relief*, *Milliers de triangles*) ; sa hauteur se règle en
  direct, le reste arrive une seconde après. On marche sur le relief si l'objet est solide, et une animation le garde.

Un curseur bougé dans Blender arrive dans le jeu en un dixième de seconde environ. Une image aussi, même passée par des nœuds simples (*Separate Color*, *Invert*,
*Color Ramp*, *Mix*, *Math*, *Curves*, *Map Range*, *Mapping*…). Le reste (bruit, briques, *Bump*…) est converti en images une seconde après
le dernier changement : voir *Couleurs procédurales*.

Onglet *Scène*, panneau *Blenmine* : *Matériaux en jeu* (**Comme dans Blender**, ou **Simples** : plus rapide ; avec un pack de shaders, le
pack fait alors ce qu'il sait faire du LabPBR), et la force de l'*occlusion ambiante*.

### Caméra cinéma et prises (F4)

F4 enregistre une prise : la caméra du joueur et les mobs, joueurs et objets autour (48 au plus, 10 minutes au plus),
dans `<jeu>/blendermine/recordings`. Dans Blender, *Blenmine > Importer une prise* crée une caméra animée et un repère
par créature. Avec le MC Renderer, un rendu d'animation (Ctrl + F12) rejoue la prise dans le monde : les créatures
reviennent à leur place, image par image.

**Montage en jeu** : Maj + F4 pose une caméra là où vous regardez ; Ctrl + F4 (ou *Montage* dans le menu des scènes) ouvre la table de
montage. Le monde rejoue la prise au-dessus d'une ligne de temps : *Couper ici* ouvre un nouveau plan, *Vue* choisit sa caméra (celle de la
prise, derrière, devant ou autour de la personne filmée, une caméra posée, ou un travelling d'une caméra à la suivante), *Suit le sujet*
la tourne vers la personne, *Vitesse* va de x0,10 (ralenti) à x4. *Faire la vidéo* écrit un `.mp4` (H.264, de 720p à 4K, 24, 30 ou
60 images par seconde) dans `<jeu>/blendermine/videos` : le jeu dessine les images, le Blender de Blenmine les assemble sans se montrer.
La prise n'est jamais modifiée. La vidéo n'a pas de son.

### Textures PBR pour les blocs

*Blenmine > Nouvelle texture de bloc* ouvre la texture du jeu (`block/oak_planks`) sur un cube ; peignez-la dans
Blender (couleur, rugosité, métal, relief, lumière). *Écrire dans le pack de ressources* crée le pack « Blenmine » au
format LabPBR (`_s` pour la surface, `_n` pour le relief), et l'active. Les packs de shaders qui lisent le LabPBR peuvent
s'en servir (pas encore vérifié avec un pack précis) ; le rendu normal n'utilise que la couleur.

### Objets tenus et armures

`/blenmine replace <scène> item minecraft:diamond_sword` : la scène remplace l'objet, en main, dans la barre et au sol.
Avec une pièce d'armure (`diamond_helmet`, `iron_chestplate`…), elle est portée sur la tête, le corps ou les jambes, et suit
leurs mouvements. L'origine de la scène est le centre de l'objet ; l'avant est -Y.

### Armes et outils

Onglet *Scène*, panneau *Blenmine : arme ou outil*. Faites l'objet debout : la main tient l'origine, la lame ou le canon va vers le haut (+Z).
Réglages : dégâts, coups par seconde, portée, recul, feu, solidité ; pour une pioche, une hache ou une pelle, la vitesse et le niveau de minage.
Une **Action** (ou un marqueur) nommée *attaque* est jouée pendant le coup. *Tire* lance au clic droit un **objet de la scène** (l'avant vers -Y) :
vitesse, gravité, dégâts, explosion, plusieurs tirs à la fois, dispersion, munition. `/blenmine weapon <scène>` la donne ; la recette du panneau
permet de la fabriquer. Sauvegardez de nouveau la scène : les armes déjà données suivent. Les joueurs sans Blenmine voient une épée ou un outil en
fer, aussi fort.

### Haut-parleurs et écrans

Un objet *Speaker* de Blender joue son son en boucle à sa place dans le monde, plus fort quand on approche (volume,
hauteur et distance max. de Blender ; une minute au plus, mono). Une texture d'image dont la source est un **film**
(*Movie*) est jouée sur l'objet avec son son, qui vient de l'objet : 15 images par seconde, 512 pixels de large, trois
minutes au plus.

### Créatures à l'apparence d'une scène

`/blenmine creature <scène> minecraft:zombie` fait naître un zombie qui a l'apparence de la scène ; il garde tout ce
que fait un zombie. `/blenmine look <scène> @e[type=pig]` donne cette apparence à des créatures existantes,
`/blenmine unlook @e[type=pig]` la leur retire. Les joueurs sans Blenmine voient le mob normal.

### Exporter en structure

`/blenmine export <scène>` écrit les blocs que deviendrait la scène dans un fichier de structure, sans toucher au monde :
bloc de structure ou `/place template minecraft:<nom>` dans ce monde ; pour un autre, copiez le pack de données
`datapacks/blendermine_structures`, puis `/place template blendermine:<nom>`.

### Objets qui bougent : scripts Python

Une voiture, un ascenseur, une porte à redstone : donnez un script à l'objet (onglet *Objet*, panneau *Minecraft*). Des
modèles tout prêts sont proposés. Sans écrire de Python : l'éditeur de nœuds *Logique Minecraft*. Les véhicules peuvent
emporter les blocs posés dessus. Voir [docs/SCRIPTS.fr.md](docs/SCRIPTS.fr.md).

### Objets solides

Un objet est solide dans le monde s'il a la physique *Collision* ou *Rigid Body* de Blender, ou si *Solide dans
Minecraft* est coché (onglet Physique). On marche dessus, les flèches s'y plantent, les mobs ne voient pas à travers et
trouvent leur chemin autour ou dessus.

### Maillages en blocs

`/blenmine blocks` remplit l'intérieur des maillages fermés et suit la surface des autres. Un matériau qui porte le nom
d'un bloc (`Oak Planks`, `minecraft:stone`) donne ce bloc ; sinon, c'est le béton ou la terre cuite de la couleur la plus
proche. Au plus 400 000 blocs. Les 20 dernières conversions peuvent être annulées, même après avoir fermé le monde ; un coffre
remplacé revient avec son contenu.

Les blocs importés dans Blender (`/blenmine import`) ont un matériau par sorte de bloc, à son nom : sculptés, déplacés ou
repeints, ils redeviennent ces mêmes blocs. **Creuser** : un bloc importé dont toutes les faces ont été supprimées (ou
déplacées loin de leur place) est retiré du monde par la conversion. Les coffres, panneaux (avec leur texte), lits,
bannières et têtes viennent comme le jeu les dessine.

### Remplacer un mob ou un joueur

`/blenmine replace` dessine la scène à la place de l'entité. L'origine de la scène est à ses pieds, l'avant est -Y. La
timeline entière correspond à deux pas : elle avance quand l'entité marche et s'arrête avec elle. La taille des coups et des
collisions reste celle du jeu.

### Creuser et sculpter le terrain

Dans une vue 3D, panneau latéral (touche N), onglet *Minecraft* :

- **Sculpter le terrain** apporte le sol naturel autour du curseur 3D, comme un seul maillage lisse. Sculptez-le avec n'importe quel outil : *Sculpt Mode*, *Edit Mode*,
  modificateurs, booléens.
- N'importe quel objet peut **creuser** (un tunnel, une grotte) ou **remplir** (une colline, un pont de roche) : *Terrain*, dans le même panneau.
- **Appliquer au monde** compare et change les blocs. Ce qui est ajouté est fait de ce qu'il y a là : herbe ou sable à l'air libre, terre dessous, puis pierre.
  Les arbres et les maisons ne sont pas touchés. `/blenmine blocks undo` revient en arrière.

### Génération du monde

Onglet *Scène*, **Minecraft : génération du monde** : d'autres scènes comme celle-ci apparaissent seules dans les endroits jamais visités, comme les villages. Réglages :
écart, chance, dimension, biome, au sol, sur l'eau, au fond de la mer, sous terre ou dans le ciel, pente, faire la place, combler dessous, et en objets de Blender ou
**en blocs**. Quand vous modifiez la scène d'origine, toutes les autres suivent. Un mod exporté le fait aussi, sans Blender. `/blenmine generate` et `locate` pour essayer.

### Portails

Onglet *Objet*, **Minecraft : portail** (*Ajouter deux portails reliés* en pose une paire) : on **voit l'autre côté** à travers la plus grande face plate de l'objet, et on **y
passe sans chargement**. Deux portails avec le même *lien* mènent l'un à l'autre, même dans deux scènes ; ou bien un portail mène à un endroit choisi, dans n'importe
quelle dimension. Les créatures, les objets et les flèches passent aussi. Un portail peut pendre à un mur, bouger, ou en montrer un autre.

### Lampes

Les lampes de Blender (sauf *Sun*) éclairent les blocs autour, avec des blocs de lumière invisibles posés dans l'air. La
puissance donne un niveau de 1 à 15 : 10 W éclaire à 7, 1000 W à 15. **Leur couleur aussi** : une lampe rouge éclaire les blocs, les
créatures et les objets en rouge, plus fort dans le noir qu'en plein soleil, et sans traverser les murs (onglet *Scène*, *Couleur
des lampes sur le monde*).

**Leurs ombres** (*Ombres des lampes*, coché) : les blocs, les créatures et les objets cachent les quatre lampes les plus proches, même dans une grotte. Le *Radius* de la
lampe rend le bord de l'ombre doux, un *Spot* n'éclaire que son cône, et *Shadow* décoché dans la lampe l'en dispense.

Une lampe **Sun** a, dans son onglet *Données*, le réglage *Soleil de Minecraft* : *Suit le jeu* (elle pointe où est le
soleil, ou la lune, de Minecraft) ou *Donne l'heure* (près de la scène, à moins de 160 blocs, le soleil du jeu est là où
elle pointe, aussi pendant son animation : elle éclaire le monde comme le ferait le soleil).

### Ombres, ciel et compositor en jeu

Onglet *Scène*, panneau *Blenmine* :

- **Ombres des objets sur les blocs** (coché par défaut) : vos objets font l'ombre du soleil sur les blocs, en jeu, avec F9
  (MC Renderer) et dans les rendus F12. Avec un pack de shaders, c'est le pack qui les fait. *Largeur du soleil* règle leurs bords : nets
  près de l'objet, de plus en plus doux là où l'ombre tombe loin. Le verre colore la lumière, un voile la laisse passer en partie, une grille
  laisse ses trous.
- **World de Blender comme ciel du jeu** : autour de la scène, le ciel est le World de la scène (rendu une fois par Cycles).
- **Brouillard et nuages (volumes) en jeu** (coché) : un maillage dont le matériau n'a qu'un **volume** (*Principled Volume*, *Volume Scatter*…, avec ses
  textures), un objet *Volume* (OpenVDB, ou fait par des nœuds), et le volume du *World* (un brouillard partout). Le soleil du jeu les éclaire.
- **Compositor sur l'image du jeu** : les couleurs passent par le vrai compositor de Blender (calculé une fois sur toutes
  les couleurs) ; *Glare* (*Bloom*, *Fog Glow*, *Streaks*, *Simple Star*, *Ghosts*, *Sun Beams*), *Blur*, *Bokeh Blur*, *Bilateral Blur*, *Directional
  Blur*, *Defocus*, *Filter*, *Kuwahara*, *Despeckle*, *Flip*, *Scale*, *Rotate*, *Translate*, *Transform*, *Crop*, *Lens Distortion*, *Pixelate*, un masque
  *Ellipse* (vignette), une couleur mélangée selon la **profondeur** (*Depth*, *Mist*) et du **grain** (un bruit mélangé) sont refaits par le jeu.
  Le panneau dit quels nœuds ne sont pas appliqués.
- **Portée** : à quelle distance de la scène le ciel et le compositor s'appliquent (0 : toute la dimension).

### Zones d'ambiance

*Blenmine > Ajouter une zone d'ambiance*, ou onglet *Objet*, panneau *Minecraft : zone d'ambiance* : l'intérieur de la boîte d'un objet (un *Empty* ou un cube, qui ne se
voit pas en jeu) a son propre ciel (une couleur, ou le World de la scène), son brouillard, sa lumière du jour, ses couleurs (teinte, saturation, contraste, exposition)
et sa musique (un son de Blender, trois minutes au plus, en boucle). Tout change peu à peu depuis les bords. Une petite zone dans une grande passe devant.

### Mode photo (F12)

Seul dans son monde, le jeu s'arrête ; la caméra part de vos yeux et va jusqu'à 64 blocs, avec les touches du jeu. Sur l'image : glisser pour tourner, cliquer pour la mise au
point, molette pour la focale. Le panneau règle l'ouverture (le flou, comme avec un vrai objectif), l'inclinaison et l'exposition. H cache tout.

- **Photo** : l'image du jeu, telle quelle, dans `screenshots`.
- **Rendu Cycles** : Blender rend la même vue avec Cycles, le monde autour et votre scène, en arrière-plan ; l'image arrive aussi dans `screenshots`. Le premier demande
  que Blender démarre et reçoive le monde.

![À gauche le rendu Cycles, à droite la même vue dans le jeu](docs/images/photo.png)

### Menu des scènes (Maj + F8)

Une miniature par scène, même loin ou cachée, et des boutons : ouvrir, poser à la souris, dupliquer, cacher, partager, animer, renommer, supprimer. Le menu dit combien de
triangles, de morceaux et de mémoire chacune prend, avec un conseil pour l'alléger. **Mesurer le coût** dessine la vue actuelle avec et sans chaque scène proche, et donne les
millisecondes par image.

### Créatures animées

Une scène portée par des créatures (`/blenmine creature`, `look`) joue, au lieu de toute sa timeline, l'action qui
correspond à ce que fait la créature : des **Actions** (ou des marqueurs de la timeline) nommées *marche*, *course*,
*attaque*, *saut*, *mort*, *repos*, *blessé*, *nage* (ou en anglais). La créature est touchée là où est la scène
(*Taille des coups selon le modèle*, onglet *Scène*).

*Blenmine > Importer une créature avec son squelette* : la créature regardée (ou la plus proche, ou votre joueur)
arrive avec un os par partie de son modèle, prête à animer. Une prise F4 importe aussi votre joueur ainsi, animé comme
vous avez bougé (**capture de mouvement**).

### Boss

Onglet *Scène*, panneau *Blenmine : boss* : une créature du jeu (sa façon de marcher et de chasser) prend l'apparence de la scène, avec une barre
de vie, une armure, un butin, et :

- des **attaques** : frapper devant, frapper le sol (tout autour, projeté en l'air), charger, tirer un objet de la scène, appeler des créatures.
  Chacune a son **Action** de Blender, le moment où elle touche, sa portée, et le temps avant de pouvoir recommencer ;
- des **phases** : sous un certain pourcentage de vie, il va plus vite, frappe plus fort, attaque plus souvent, dit quelque chose, et de nouvelles
  attaques deviennent possibles.

Il arrive quand un joueur approche de la scène (en survie), ou avec `/blenmine boss <scène>`. Battu, il ne revient pas, ou après le temps choisi.

### Personnages : dialogues, échanges, quêtes

Onglet *Objet*, *Nœuds*, bouton au personnage : l'objet reçoit un exemple complet de **Logique Minecraft** à modifier. Les nœuds :

- **Dialogue** : qui parle, un texte, et jusqu'à quatre réponses, qui mènent chacune ailleurs ;
- **Échanger** : prend un prix, donne un objet (*Oui*), ou rien si le joueur n'a pas assez (*Non*) ;
- **Quête : donner** (apporter des objets, battre des créatures, aller près d'un objet de la scène, avec une récompense) et **Quête : où en est-elle ?**
  (pas encore donnée, en cours, réussie à l'instant, déjà réussie). L'avancement est gardé pour chaque joueur, avec le monde ;
- **Regarder le joueur**, **Le boss arrive**.

En Python : `obj.talk(player, texte, réponses)`, `obj.face(place)`, `quests.start(...)`, `quests.check(player, nom)`. Comme tout script, ils demandent la
confiance de qui héberge le monde.

### Objet de survie et cinématiques

Onglet *Scène*, panneau *Blenmine : jeu* :

- **La scène est un objet** : une recette de 3 × 3 (des noms d'objets, `minecraft:oak_planks`, ou de tags), combien elle
  en fabrique, et si elle est solide une fois posée. Clic droit avec l'objet : une copie de la scène est posée. Accroupi, main
  vide, clic droit dessus : elle revient dans l'inventaire.
- **Cinématique** : la caméra active de la scène, le long de la timeline, prend la vue du joueur, avec des bandes noires,
  un fondu au début et à la fin, et pour sous-titres les bandes de texte du *Video Sequencer*. Déclencheur : un joueur
  approche, un bloc alimenté sous la scène, ou la commande seule. Échap la passe.

### Physique en direct

Un objet de type *Rigid Body* **actif** tombe, roule, rebondit et se fait pousser dans le monde : sur les blocs, sur les objets
solides de toutes les scènes, et entre objets. Les joueurs et les créatures le poussent en marchant dedans (une caisse, pas une
voiture : sa masse compte), les explosions le projettent, les flèches le bousculent, et il flotte ou coule selon sa densité, aussi
dans l'eau de Blender et ses vagues. Masse, frottement, rebond, amortissement, forme (*Box, Sphere, Capsule, Cylinder, Cone*,
sinon l'enveloppe convexe) et *Collections* sont ceux de Blender. Les contraintes *Point*, *Hinge* et *Fixed* tiennent les
objets ensemble, et cassent si vous l'avez réglé ; *Slider*, *Piston*, *Generic*, *Generic Spring* et *Motor* font les tiroirs, les ascenseurs, les
suspensions, les treuils et les ventilateurs. Un objet **creux** (un bol, un panier) contient vraiment ce qu'on y met : forme *Mesh*, ou *Compound Parent*.

- Un Rigid Body *Passive* ou *Animated* ne tombe pas : les autres se posent dessus. Une plateforme animée ou à script, un ascenseur, un plateau
  tournant emportent ce qui est posé dessus, et ce qui est posé sur ça, sans glisser.
- Où sont les objets est gardé avec le monde. `/blenmine physics reset <scène>`, ou ouvrir la scène dans Blender, remet tout en
  place.
- Onglet *Physique*, *Rigid Body en direct dans Minecraft* : décoché, le monde joue la simulation de Blender sur la timeline,
  comme avant la version 0.8.

### Objets qui cassent les blocs

Onglet *Physique*, **Casse les blocs de Minecraft** : une boule de démolition, une météorite, un bélier, une foreuse.

- Un **Rigid Body actif** dépense son énergie : plus il est lourd et rapide, plus il casse, et chaque bloc le ralentit selon sa dureté. *Force* l'aide ; *Explose à
  l'impact* en fait une météorite.
- Un objet **animé ou à script** casse tout ce qui n'est pas plus dur que *Bloc le plus dur* (pierre 1,5, fer 5, obsidienne 50 ; jamais la bedrock).
- *Gravats* fait voler des blocs qui retombent plus loin ; *Blocs remis après* les remet au bout d'un moment, avec ce que contenaient les coffres.
  `/blenmine physics reset <scène>` remet tout.

### Objets qui retiennent l'eau

Onglet *Physique*, **Eau de Minecraft** :

- **Paroi étanche** : une porte, un barrage. L'eau s'arrête contre lui, et coule quand il s'ouvre.
- **Bassin** : la boîte de l'objet (qu'on ne voit pas en jeu) est un sas d'écluse. Son eau monte et descend par ce qui est ouvert autour, jusqu'au niveau d'à côté ; les
  bateaux du jeu montent avec elle. *Débit* règle la vitesse. Deux bassins côte à côte s'échangent leur eau.
- **Récipient** : un seau, une baignoire, une coque. Il se remplit quand son bord passe sous l'eau, la garde en se déplaçant, et la verse en penchant. *Fuite* : un trou,
  en litres par seconde. Un Rigid Body **coule quand il est plein** ; tant qu'il est vide, on ne voit pas l'eau de la mer dedans.

### Véhicules sans script

Onglet *Physique*, panneau *Minecraft : véhicule* : **voiture** (ses roues sont les objets enfants nommés *roue* ou *wheel*, ou cochés), avec moteur,
direction, suspension, adhérence des pneus et frein à main (*Espace* : elle dérape), ou **avion** (il suit le regard ; décollage à partir d'une certaine
vitesse). L'avant est -Y. Clic droit pour monter, Maj pour descendre. Un enfant nommé *siège* dit où l'on s'assied.

### Tissu et cheveux en direct

Onglet *Physique*, panneau *Minecraft : tissu et cheveux* : un drapeau, une cape, un rideau, une crinière bougent dans le jeu avec le vent, les blocs, les
joueurs et les créatures qui passent ; rien n'est calculé d'avance. *Tenu par* : un groupe de sommets (sinon celui de la physique *Cloth*, sinon le bord
le plus haut). Prise au vent, poids, raideur, *Garde sa forme* (pour des cheveux, un feuillage). Le vent de la scène a une force et une direction, il est
plus fort sous la pluie et l'orage, et les champs de force *Wind* de Blender soufflent aussi. Les **cheveux** (les nouvelles courbes *Hair*, ou des
particules *Hair*) sont visibles en jeu, animés ou non.

### Bâtiments à curseurs

Un objet fait avec des **Geometry Nodes** : onglet *Modifiers*, cochez *Minecraft : curseurs en jeu*. Ses entrées (nombres, cases, menus) deviennent des
curseurs : *Régler* dans le menu des scènes, ou `/blenmine tune <scène>`. Blender, qui reste derrière, refait l'objet à chaque mouvement et le monde
le montre aussitôt. *Garder* sauvegarde, *Annuler* ou Échap remet comme avant. Il faut avoir le droit de modifier la scène.

### Tyrolienne, corde et grappin

Une **courbe** de Blender devient une *tyrolienne* ou une *corde à grimper* : onglet *Objet*, panneau *Minecraft*. En jeu, un clic droit sur la
corde pour s'accrocher.

- **Tyrolienne** : on glisse vers le bas par gravité ; avec une *vitesse du moteur*, on avance aussi en montée, du côté où l'on regarde. Espace : lâcher, avec
  son élan.
- **Corde** : avancer et reculer pour monter et descendre ; en haut, on se hisse sur ce qui la tient.
- **Grappin** (`/blenmine grapple`, le menu des scènes, ou à fabriquer : deux lingots de fer, un crochet, une laisse) : clic droit pour le lancer jusqu'à
  48 blocs, sur un bloc ou un objet solide. On se balance ; Espace fait monter, s'accroupir fait descendre, un clic droit lâche.

Tant qu'on tient, on ne prend pas de dégâts de chute.

### Objets qui se cassent

Onglet *Physique*, **Se casse dans Minecraft** : l'objet est découpé en morceaux (fracture de Voronoï) à la sauvegarde. Une
pioche le casse en quelques coups, une explosion d'un seul (et elle projette les morceaux, plus ou moins loin), et un Rigid Body peut se casser en tombant. Les morceaux tombent et
restent au sol. Réglages : nombre de morceaux, solidité (1 : verre, 3 : bois, 10 : pierre), matériau intérieur, bruit, réparation
et nettoyage après un délai. `/blenmine physics break <scène>` casse tout ; dans un script, `world.shatter("Mur")` et
`world.mend("Mur")`.

### Miroirs et écrans de surveillance

Onglet *Matériau*, panneau *Minecraft : miroir, écran* :

- **Miroir** : ce qui a ce matériau reflète le monde, avec les créatures et vous-même. Une face plate est un vrai miroir ; une forme **courbe** (boule, colonne, miroir
  déformant) aussi. Un **miroir dans un miroir** est dessiné de la bonne place autant de fois que vous le dites, et continue ensuite.
- **Écran d'une caméra** : elles montrent en direct ce que voit une caméra de la scène, animée ou posée sur un véhicule à script.
  L'image remplit les UV de 0 à 1.

Le monde est dessiné une fois de plus pour chaque image ; *Images par seconde* règle ce que cela coûte. Rien n'est dessiné quand
personne ne regarde.

### Exporter en mod

*Blenmine > Exporter en mod (.jar)*, ou `/blenmine mod <scène>`, écrit `<jeu>/blendermine/mods/<nom>-1.0.x.jar`. C'est un mod
complet : un objet au nom de la scène (onglet créatif *Blocs fonctionnels*, et sa recette si vous en avez donné une) qui la pose
dans le monde, avec son animation, sa physique, sa casse, ses lumières, ses miroirs, ses portails et ses **scripts Python** (un petit Python pour Windows part avec elle ; sur Linux et
macOS, celui de l'ordinateur sert). Si sa génération du monde est activée, elle apparaît seule dans les mondes. Les joueurs et le serveur n'installent ni
Blender ni Blenmine, seulement Fabric API : Blenmine est dans le fichier. Le projet `.blend` n'y est pas.

### À plusieurs sur la même scène

Quand quelqu'un ouvre une scène déjà ouverte, il la rejoint, dans son propre Blender, à partir de son état du moment. Chacun
travaille sur ses objets : ce que l'un a sélectionné porte son nom chez les autres, qui ne peuvent pas le prendre. Déplacements,
formes, matériaux, animations, objets ajoutés ou supprimés arrivent chez tous. Annuler ne défait que votre travail. Celui qui a
ouvert la scène le premier la sauvegarde (*Sauvegarder* chez un autre le lui demande) ; s'il part, elle continue avec le suivant.

### Particules, simulations et semis

- Une particule de Blender (onglet *Particules*, panneau *Minecraft*) peut devenir une particule du jeu : fumée, flammes,
  étincelles, pluie, neige, bulles, cœurs, poussière de la couleur du matériau…
- Le tissu, les corps mous, les particules et les fluides de la scène touchent les vrais blocs autour d'eux quand le monde
  est montré dans Blender (MC Viewport).
- *Blenmine > Semer sur les blocs* : sur le dessus des blocs autour du curseur 3D (sous le ciel, pas trop pentu, pas sur
  l'eau), des Geometry Nodes posent les objets d'une collection (une touffe d'herbe sans collection). Les points restent même
  sans le monde.

### Bibliothèque Minecraft

*Blenmine > Bibliothèque Minecraft (Asset Browser)* : tous les blocs, objets et créatures du jeu, avec vos packs de
ressources, dans la bibliothèque d'assets « Minecraft » (`%USERPROFILE%\.blendermine\assets`). Glissez-les dans la scène.

### Tablette, souris 3D, saisie asiatique

La pression et l'inclinaison d'un stylet, une souris 3D (3Dconnexion) et le texte composé par une méthode de saisie
(chinois, japonais, coréen) vont à Blender.

### L'eau de Minecraft

Dans l'éditeur *Properties*, onglet *World*, panneau **Eau de Minecraft** : cochez-le, choisissez un préréglage (lac, océan,
tempête, tsunami, lagon, marécage, acide, mercure, gelée, source magique), puis changez ce que vous voulez.

| Section | Réglages |
|---|---|
| En tête | Partout ou autour de la scène ; laisser le pack de shaders dessiner l'eau et ne garder que la physique |
| Apparence | Réalisme (0 : l'eau de Minecraft ; 1 : reflets, réfraction, profondeur), couleur, opacité, clarté, rugosité, métal, rides, écume, lumière au fond, lueur |
| Texture et matériau | Texture de Minecraft, image, ou matériau Blender ; une deuxième image pour un fondu ; taille et force |
| Vagues | Hauteur, longueur, vitesse, direction, désordre, crêtes, niveau (marée) |
| Inondation | Distance sur la terre, force de destruction, creux qui gardent l'eau, fentes ignorées |
| Physique de l'eau | Flottabilité, viscosité, poussée des vagues, courant, vitesse d'écoulement, dégâts ou soin, marcher dessus, respirer dedans |

**Keyframes** : chaque nombre, couleur et case a son point à droite, comme partout dans Blender (ou la touche I au-dessus).
*Keyframe partout* en pose une sur tous les réglages. Une fois la scène sauvegardée, l'animation se joue dans le monde, Blender
fermé, pour tous les joueurs, et dans les rendus F12 du MC Renderer. Le choix du matériau, des images et de la zone ne s'anime
pas : Blender ne le permet pas pour un matériau ou une image. Pour passer d'une texture à une autre, animez *Vers la
deuxième* ; les valeurs d'un matériau (couleur, rugosité, émission) s'animent dans le matériau.

Les vagues sont les mêmes pour l'œil et pour la physique : les bateaux, les objets et les créatures montent et descendent avec
elles, et les vagues les emportent : en avant sur les crêtes, en arrière dans les creux, et un peu en avant au total. Les bateaux
s'inclinent dans les deux sens avec la pente de l'eau, avec leurs passagers. *Poussée des vagues* règle la force ; en dessous de
0, les vagues attirent vers l'endroit d'où elles viennent.

**Tsunami** : la hauteur et la longueur des vagues n'ont pas de limite. Le curseur s'arrête à 50 blocs, mais on peut taper
n'importe quel nombre. Pour une vague qui a l'air vraie, gardez une longueur d'au moins 5 fois la hauteur. Des keyframes sur
*Hauteur* font monter la mer peu à peu.

**Inondation** : au-dessus de 2 blocs de haut, les vagues passent la rive ; à partir de 6 blocs, elles y arrivent avec toute leur
hauteur. *Distance sur la terre* dit jusqu'où elles vont (60 blocs par défaut, 96 au plus, 0 pour les arrêter à la rive). La mer
baisse dans le creux, puis la vague recouvre la plage, les champs et les maisons. Entre deux vagues, une rivière, un étang ou le bord
de la mer gardent une partie de leur eau : le fond ne se découvre pas (une marée négative peut encore les vider).
La vague emporte les joueurs, les créatures, les objets et les bateaux, et on peut s'y noyer. La mer, ici, est une eau à ciel ouvert,
d'au moins 5 blocs de profondeur et 16 de large, et les vagues suivent les rivières qui y mènent. Une mare ne déborde pas toute seule,
et ses propres vagues sont limitées par sa profondeur.

- **L'eau passe par où elle peut** : une porte ouverte, une fenêtre, un trou. Une maison fermée reste sèche, et par ses vitres on
  voit l'eau monter dehors, tant que la vague n'est pas assez forte pour les casser. Une porte fermée est étanche, une barrière ou des
  barreaux non.
- **Les creux gardent l'eau** : piscine, cratère, cave, grotte ouverte, mais aussi un bassin modelé dans Blender. Ils se remplissent
  par le fond, plus lentement s'ils sont grands, et restent pleins jusqu'au bord quand la vague est partie. Une vague trop brève ne
  remplit un grand creux qu'en partie. *Les creux gardent l'eau* s'arrête d'un clic.
- **Les vagues fortes cassent** ce qui est fragile : verre, plantes, torches et feu à partir d'environ 4,5 blocs de vague à cet endroit,
  laine, feuilles et foin à partir de 6, bois (planches, troncs, portes, coffres) à partir de 8. Ce qui n'est plus tenu tombe : le haut de l'arbre, le toit de pierre
  d'une cabane. La pierre, la terre et le métal tiennent. *Force de destruction* multiplie la force de la vague ; 0 : rien ne casse.
  Rien ne tombe au sol, et un coffre garde ce qu'il contient.
- **Les meshes fermés restent secs** : une voiture portes et vitres fermées, un sous-marin, une maison de Blender, même en mouvement.
  Le réglage de collision ne compte pas : c'est la forme visible qui est regardée, et les objets qui se touchent le sont ensemble
  (la carrosserie, ses portes, ses vitres). Une porte s'ouvre, ou une vitre manque : l'eau entre. Les trous de moins de *Fentes
  ignorées* (0,15 bloc) sont tenus pour fermés.
- **Tout suit la timeline** : avancez, le cratère se remplit et la cabane casse ; reculez, il se vide et elle revient. Dans le monde,
  une animation de l'eau recommence à chaque boucle, avec ce qu'elle remplit et casse ; sans keyframes sur l'eau, les vagues partent de
  la dernière sauvegarde de la scène et l'état final reste. Décochez l'eau, cachez ou supprimez la scène : chaque bloc est remis.

Les vagues sont hautes au large et meurent près des rives et dans l'eau peu profonde. La même eau se voit dans le MC Viewport et
avec F9. Un matériau fait de nœuds s'affiche tel quel dans Blender ; pour le jeu, cliquez sur *Convertir ses nœuds en texture*.

Décochez le panneau, cachez ou supprimez la scène : l'eau redevient celle de Minecraft, et ce que les vagues ont cassé est remis.
Seul l'écoulement pose de vrais blocs d'eau, comme d'habitude.

### Couleurs procédurales

Le bruit, les briques, les dégradés et les mélanges de nœuds deviennent tout seuls, un instant après un changement, une
image par objet que le monde peut afficher (couleur, opacité, rugosité, métal, relief, lueur). Option *Convertir tout seul* du panneau *Minecraft*
du matériau ; le menu *Blenmine > Couleurs procédurales en textures* le fait tout de suite.

## Où sont les données

Dans `<monde>/blendermine/scenes/<id>/` :

- `scene.blend` : un vrai fichier Blender, que Blender 5.4 ouvre normalement ;
- `display.bmd` : ce que Minecraft affiche quand Blender est fermé, animation comprise ;
- `versions/` : les 20 dernières sauvegardes.

`scenes.json` contient les positions, `lights.json` les blocs de lumière posés, `undo/` les blocs que les conversions ont
remplacés. La bibliothèque est dans
`%USERPROFILE%\.blendermine\library`. Une scène supprimée va dans `blendermine/deleted/`, elle n'est pas effacée.

`scene.unsaved.blend` n'existe que s'il reste des changements non sauvegardés (copie toutes les 2 minutes) : il est
rouvert après un plantage.

Un projet `.blend` extérieur **n'est jamais modifié tout seul** : le monde en garde une copie. Le menu *Blenmine >
Réécrire le projet d'origine* y reporte vos changements.

## Ce qui est transmis au monde

Maillages (avec modificateurs, clés de forme et Geometry Nodes), instances, UV, couleurs de sommets, matériaux
(couleur, texture, opacité, émission, rugosité, métal, occlusion, relief, verre, vernis, même procéduraux), animations d'objets, d'armatures et de
clés de forme, simulations cuites par Blender (les formes qui changent passent en maillages entiers), haut-parleurs, films sur les textures. Les lampes éclairent
les blocs. Le reste (caméras, nœuds complexes, compositing…) reste intact dans le `.blend`, mais ne se voit pas dans le monde.

## Limites connues

- Windows seulement, et Blender tourne avec OpenGL, pas Vulkan.
- Pas de VR. Tablette, souris 3D et saisie asiatique ont été testées avec des événements simulés, pas avec le matériel ;
  pendant qu'une méthode de saisie compose, le texte en cours est montré par Blenmine, pas par Blender.
- Matériaux en jeu : le monde reflété est vu du milieu de l'objet et refait une face à la fois : un changement autour y arrive après une à quelques
  secondes ; les créatures et les joueurs y sont à chaque image, dessinés à plat (huit au plus). Quatre objets au plus ont leur propre reflet, à
  moins de 40 blocs ; les autres prennent celui du plus proche, ou un ciel et un sol simples. L'occlusion ne tient compte que de ce qui est à l'écran. Le verre
  montre ce qui est derrière, un autre verre compris. L'*Anisotropic* d'une image est ramené à sa moyenne. EEVEE ne montre ni
  *Anisotropic* ni *Thin Film* : comparez avec Cycles. Un *Mix Shader* se fait en couches, l'une sur l'autre (quatre au plus). Les images d'un même
  matériau doivent être posées de la même façon (même UV, même *Mapping*) ; sinon elles sont converties.
  Les shaders autres que le *Principled BSDF* sont dessinés au plus près : *Toon*, *Translucent*, *Subsurface Scattering* et *Sheen* comme une couleur mate ;
  *Shader to RGB* comme sa couleur en pleine lumière, sans les bandes d'ombre du dessin animé (F9 les montre).
- Une animation qui change le nombre de sommets (fluide, fracture, nœuds) garde un maillage entier par image, compressé ; au-delà de 256 Mo, une image
  sur deux, sur quatre… Au-delà de 3000 images, l'animation est échantillonnée ; quand les déformations dépassent 160 Mo,
  elles sont gardées une image sur deux, sur trois…, et le jeu passe de l'une à l'autre en douceur.
- F9 : Minecraft dessine lui-même les mobs, les joueurs, les particules, les nuages, la main, et le monde quand la tête
  est sous l'eau. L'image de Blender a un léger retard, visible au bord des objets proches quand on bouge.
- F9 demande beaucoup à la carte graphique. Sur un Radeon intégré, avec EEVEE : environ 15 images par seconde en terrain
  simple, 4 à 13 en forêt dense ; moins avec Cycles. Menu *Minecraft* du MC Viewport : distance, résolution, finesse
  des ombres.
- F9 avec Cycles : tant que vous ne bougez pas, les ombres des créatures ne sont refaites qu'au bout de 10 secondes, puis 20, 40… ; sinon l'image
  recommencerait sans cesse et ne s'affinerait jamais. La première image de Blender n'apparaît que quand ses matériaux sont prêts (quelques secondes la première fois).
- Chemins des mobs : un objet y est découpé en cases d'un bloc ; un mob plus étroit qu'un bloc passe où il tient dans la
  case. Un passage très irrégulier peut encore être jugé infranchissable.
- `/blenmine import` : le texte des panneaux devient un objet texte de Blender (la police de Blender, pas celle du jeu).
  Un bloc creusé dans Blender n'est retiré du monde qu'à la conversion (`/blenmine blocks`), comme le reste.
- MC Viewport et ombres : les 64 créatures et objets au sol les plus proches, à moins de 48 blocs. Les objets au sol n'y
  tournent pas. Une créature à l'apparence d'une scène n'y est qu'une boîte.
- Lumière de Minecraft dans EEVEE : elle couvre jusqu'à 48 blocs de côté autour des objets ; dans une scène plus grande, la
  partie proche du joueur. Sans F9, la lumière autour d'un objet de plus de 20 blocs dans les trois sens est mesurée
  tous les 2 blocs ou plus. Avec un pack de shaders, une forme qui se déforme ne la reçoit qu'à ses sommets.
- Déplacement : 200 000 triangles au plus par objet, 40 000 si vous ne changez rien ; pas sur les instances faites par des nœuds. *Bump Only* ne déforme rien, comme dans Blender.
- Ombres des lampes de Blender : les quatre plus proches, jusqu'à 15 blocs de la lampe ; une créature y est une silhouette simple ; le verre et les blocs qui éclairent
  n'en font pas ; les coins gardent un peu de lumière. Pas avec F9 (c'est Blender qui les fait).
- Objets qui cassent les blocs : 600 blocs par tick au plus ; les blocs cassés par l'explosion d'une météorite ne reviennent pas.
- Objets qui retiennent l'eau : une inondation (tsunami, marée) ne connaît que les objets immobiles. L'eau d'un bassin monte par huitièmes de bloc, comme celle du jeu.
  L'eau d'un récipient est opaque, a une seule surface, et n'enlève rien à la mer où on la prend.
- Terrain : une boîte de 160 × 128 × 160 blocs au plus à la fois. Le maillage est lisse mais le monde reste en blocs.
- Génération du monde : seulement dans les chunks créés après la sauvegarde de la scène.
- Portails : à travers un portail vers un lieu que le jeu n'a pas, on voit à 6 chunks, sans les particules ni l'eau de Blender, et ses blocs changés y arrivent en un quart de
  seconde ; deux lieux comme cela à la fois. Les deux ouvertures devraient avoir la même taille. On ne peut ni frapper ni construire à travers ; un véhicule et ce que porte la physique
  n'y passent pas. Vers une autre dimension, le joueur s'arrête une fraction de seconde. Avec un pack de shaders,
  Iris recharge ses shaders pour cette dimension : quelques secondes de pause la première fois que le portail est en vue, et environ une seconde de brouillard au passage.
  Testé avec et sans Sodium.
- Ombres des objets sur les blocs : celle du soleil (ou de la lune) ici, à moins de 96 blocs. Avec un pack de
  shaders, ce sont les siennes : leurs bords sont ceux du pack, et les objets transparents n'en font pas.
- Tyroliennes et cordes : la courbe à sa place dans Blender, sans animation ni script. Le grappin ne passe pas autour des obstacles ; les bras du
  personnage ne se lèvent pas.
- Zones d'ambiance : avec un pack de shaders, le ciel et le brouillard de la zone passent par-dessus l'image du pack (ses nuages disparaissent dans le ciel de la
  zone) ; la lumière du jour assombrit l'image entière, lampes comprises. Avec F9, c'est le ciel de Blender.
- Mode photo : à plusieurs, le jeu continue. Le rendu Cycles montre les objets où ils sont dans Blender (pas là où un script ou la physique les a menés), et le
  monde à 6 chunks, ou à la distance du MC Viewport si elle est plus grande.
- Coût d'une scène : mesuré pour la vue du moment, sur cet ordinateur ; ce que font ses scripts, sa physique et son eau n'est pas compté.
- Un rendu lancé par un script Python (`bpy.ops.render.render()` sans `'INVOKE_DEFAULT'`) est toujours dessiné par Minecraft.
- Eau : les reflets ne montrent que ce qui est à l'écran ; le reste est la couleur du ciel. L'eau vue à travers une autre eau
  (derrière une cascade) ne se voit pas. Avec un pack de shaders, elle est dessinée après le pack : elle n'a ni ses ombres ni ses
  propres reflets, et la pluie devant elle ne se voit pas. Au-delà de la distance d'affichage, l'eau de Distant Horizons reste
  la sienne.
  Un bateau s'incline à l'œil seulement (60 degrés au plus) : sa boîte de collision reste droite, et la vue à la première personne
  ne penche pas.
- Inondation : les débris qui flottent sont pour l'œil (260 au plus) : on ne marche pas dessus. Les cadres et tableaux accrochés à un mur cassé
  tombent comme d'habitude et ne reviennent pas en arrière ; les créatures noyées non plus. Un bloc posé à la place d'un bloc cassé
  est gardé, et l'ancien est perdu. Les grottes se remplissent jusqu'à 40 blocs sous la mer. Un creux de plus de 60 blocs de large
  environ peut se vider par son bord. Une fois ouverte, une voiture refermée sous l'eau est de nouveau sèche. Les objets animés ne retiennent pas
  l'eau d'une inondation. Après un changement, l'inondation met environ une à
  quelques secondes à être recalculée. Quand on arrive vite quelque part (vol, téléportation), l'eau y reste calme pendant ce temps,
  et une vague voisine s'arrête au bord de la zone, avec un côté bleu.
- Compositor en jeu : les couleurs sont exactement celles de Blender ; les nœuds qui regardent autour d'un pixel sont approchés, dans leur ordre, puis
  viennent les couleurs ; un nœud inconnu est ignoré, et le panneau le dit. L'image du jeu n'est jamais plus claire que le blanc : un seuil de *Glare*
  au-dessus de 1 est ramené à 0,97. Il s'applique après la main du joueur, pas sur l'interface. Ciel de la scène : les nuages du jeu restent devant ;
  avec un pack de shaders, le pack garde son ciel.
- Objet de survie : l'objet est une feuille de papier nommée d'après la scène ; une copie posée est une scène à part.
- Cinématiques : le joueur reste immobile pendant ce temps ; les autres joueurs ne voient rien de spécial.
- Bibliothèque Minecraft : les blocs que le jeu dessine à part (coffres…) n'y sont que par leur forme ; le joueur n'y est pas
  (*Importer mon joueur* le fait).
- À plusieurs sur une scène : le monde (*World*), l'eau, la timeline, le compositor et les autres réglages de la scène sont ceux de
  qui l'a ouverte le premier. Une forme modifiée arrive chez les autres environ une seconde après, un objet avec de grandes images
  plus tard (200 Mo au plus). Un objet renommé est un nouvel objet pour les autres. Un pilote (*driver*) qui exécute du Python est
  retiré quand il vient de quelqu'un d'autre. Testé avec deux joueurs sur un même ordinateur.
- Physique en direct : un objet creux est fait de 28 morceaux convexes au plus ; un objet qui tombe avec une autre forme est convexe ; ses déformations ne comptent pas ; au-delà d'une
  trentaine de blocs de long il reste à sa place ; 400 objets
  par scène au plus, et environ 200 qui bougent en même temps avant que le serveur ralentisse. Une plateforme qui
  change de vitesse de plus de 12 blocs par seconde d'un coup laisse glisser ce qu'elle porte.
- Armes et boss : la créature qui est dans un boss a au plus 1024 points de vie. Un projectile suit sa trajectoire, sans rebondir. En survie seulement, un
  joueur est attaqué.
- Quêtes : *Aller à* compte à 3 blocs d'un objet de la même scène. Une quête est connue de toute la scène, pas des autres scènes.
- Tissu et cheveux : 6000 sommets au plus par tissu, 1500 mèches par objet (plus larges s'il y en a davantage), à moins de 72 blocs. Un tissu ne se touche pas
  lui-même et traverse les objets de Blender ; chaque joueur voit le sien. Immobile dans la main à la première personne, et avec F9.
- Bâtiments à curseurs : pour qui a Blender (le jar complet suffit) et le droit de modifier la scène ; un seul joueur à la fois règle une scène.
- Volumes : 64 cases de côté, six par scène, ce qu'ils sont à l'image où Blender se trouve (une fumée animée ne bouge pas) ; ils ne font pas d'ombre sur les
  blocs, passent devant l'image d'un pack de shaders, et ne se voient ni dans les miroirs ni avec F9 (Blender y dessine les siens).
- Montage : la vidéo n'a pas de son ; les blocs sont ceux du moment où l'on fait la vidéo, pas ceux du tournage ; les particules et l'heure du jour aussi.
- Casse : 120 morceaux et 40 000 triangles au plus par objet. Les morceaux sont faits de la forme du moment où l'on sauvegarde.
- Lumière colorée : elle teinte l'image du jeu là où une lampe éclaire ; les 64 lampes les plus proches, à moins de 56 blocs. L'eau et
  le verre n'en prennent la couleur que par ce qu'on voit au travers. Avec un pack de shaders elle vient après lui, et le résultat dépend
  du pack. Avec F9, c'est Blender qui éclaire ses objets.
- Miroirs et écrans : une image par trame au plus, à tour de rôle ; 24 à la fois, à moins de 48 blocs ; on y voit à une centaine de
  blocs. Un miroir courbe est vu du milieu de l'objet : ce qui le touche presque peut être un peu déplacé, et l'image y change une dizaine de fois par seconde. Une caméra ne voit que ce qui est
  chargé autour du joueur. Avec F9, ils gardent leur dernière image, et dans un rendu F12 un miroir montre le reflet vu du joueur, pas
  de la caméra.
- Mod exporté : ses scripts ont Python et sa bibliothèque, sans *numpy* ni les autres modules de Blender. Fabric 26.3 seulement. Pas testé sur un
  serveur dédié, ni sur Linux ou macOS.
- Testé avec Sodium 0.9.4, Iris 1.12.3 (pack MakeUp UltraFast), Distant Horizons 3.4.1 et Entity Culling 1.12.3. Pas testé
  avec OptiFine ni d'autres packs.
- Avec un pack de shaders, les objets sont dessinés par le pack (Iris 1.12.3, testé avec MakeUp UltraFast), comme des entités, avec leur lumière et leurs ombres ;
  les matériaux sont ajoutés par-dessus l'image du pack (testé avec Lueur 8.1). En *Simples*, le métal, la rugosité et la lueur sont donnés au pack au format
  LabPBR ; un pack qui ne lit ce format que sur les blocs ne les montre pas. Un rendu F12 prend 1,5 seconde de plus
  par image.
- Les extensions Blender fonctionnent normalement. Celles qui ouvrent leurs propres fenêtres Windows les ouvrent hors
  de Minecraft.
- Blender consomme sa propre mémoire, en plus de Minecraft : 8 Go de RAM sont un minimum. Jusqu'à 12 Go, le **mode léger** s'active tout seul : images de 1024 pixels
  au plus dans le monde et dans Blender (ce qui est enregistré garde sa taille), 128 Mo au lieu de 512 pour les ombres d'EEVEE, des vues au repos tant que Blender n'est pas à l'écran, et Minecraft rend à Windows
  la mémoire qu'il n'utilise pas tant que Blender est ouvert. `/blenmine light` dit s'il est actif, `/blenmine light on`, `off` ou `auto` le change.
  Avec une carte graphique sans mémoire à elle, une scène trop grosse peut encore bloquer le pilote, ce qui ferme les deux programmes : fermez ce qui ne
  sert pas, et donnez 3 Go à Minecraft plutôt que davantage.

## Versions

| Version | État | Raison |
|---|---|---|
| **Fabric 26.3** | **Supportée** | Testée automatiquement dans le jeu, et avec le `.jar` final hors développement |
| NeoForge 26.x, Forge 26.x | Non supportée | Adaptateur pas écrit. Le cœur (`mod/core`) ne dépend d'aucun chargeur |
| Fabric 26.1, 26.2 | Non supportée | Adaptateur pas écrit ; il faut refaire l'affichage et les entrées pour ces versions |
| 1.21.x | Non supportée | Adaptateur pas écrit ; autre moteur de rendu, entrées GLFW au lieu de SDL |
| 1.20.1 (Forge, Fabric), 1.19.2 | Non supportée | Adaptateur pas écrit ; rendu plus ancien encore, Java 17 (le cœur s'y compile) |
| macOS, Linux | Non supportée | La plateforme Minecraft de Blender est écrite pour Windows |

## Tester

Depuis `mod\` :

- `.\gradlew.bat :core:probe` : Blender sans Minecraft ;
- `.\gradlew.bat :fabric-26.3:runClient -PbmTest=<scénario>` : dans le jeu. Scénarios : `edit`, `restart` (après
  `edit`), `project`, `blocks`, `leave`, `crash` (après `leave`), `resize`, `windows` ; `host` et `guest` ensemble.
  Avec `"-PbmArgs=--python <dossier du projet>/blender/tests/remote.py"` : `solid`,
  `scripts`, `tools`, `materials`, `replace`, `mcrenderer`, `flicker`, `mobs`, `save`, `viewport`, `game`, `terrain`,
  `shades`, `held`, `undo`, `versions`, `share`, `water`, `water_boats`, `water_tsunami`, `water_flood`, `deluge`, `deluge_loops`, `deluge_ponds` (vagues qui passent sur des étangs et des creux pleins), `deluge_car`, `deluge_render`, `deluge_cut` puis `deluge_after` (jeu coupé net), `deluge_host` et `deluge_guest` (deux joueurs), `water_tall`, `water_physics`, `water_keys`, `water_blender`, `water_more`, `water_sea`,
  `deluge_world` (copie d'un autre monde, à placer dans `run/saves/Ditch`), `water_panel`, `f_render`, `f_world`, `f_creatures`, `f_play`, `f_input`, `f_library` (fonctions de la 0.7.0), `b_physics`, `b_lights`, `b_views`, `b_mod`, `b_labpbr` (avec `-PbmRun=run-iris` et le pack
  « BM LabPBR » de `blender/tests`), `b_together_host` et `b_together_guest` ensemble (0.8.0), `b_blast` (0.8.1), `m_gallery`, `m_live`, `m_cost` (matériaux, 0.9.0), `e_light`, `e_move`, `e_zones`, `e_photo`, `e_menu`, `e_two_host` et `e_two_guest` ensemble (0.10.0), `g_looks`, `g_drive`, `g_water`, `g_post`, `g_arms`, `g_boss`, `g_talk`,
  `g_cloth`, `g_tune`, `g_fog`, `g_film` (0.11.0), `h_relief`, `h_mirror`, `h_portal`, `h_nether`, `h_lamps`, `h_wreck`, `h_lock`, `h_vessel`, `h_ground`, `h_grow`, `h_mod` (0.12.0), `still` (F9 sans bouger, 0.12.1) ; `try` ouvre un monde et suit `run/try.txt`, pour chercher un bug ;
- `.\gradlew.bat :core:crashProbe` : un Blender qui plante ou se fige ne reste jamais en mémoire (4 minutes) ;
- `.\gradlew.bat :core:physicsProbe` : la physique, sans Blender ni Minecraft ;
- `runtime\blendermine-blender.exe -b --factory-startup --python blender\tests\english.py -- en_US` : il ne reste pas de français dans un Blender en anglais (`fr_FR` : ce qui est traduit) ;
- `runtime\blendermine-blender.exe -b --factory-startup --python blender\tests\materials.py` : les nœuds des matériaux sont lus comme Blender les lit (désactivés, dans des groupes, autres shaders) ;
- `:fabric-26.3:prodClient -PbmTest=b_mod_after -PbmMods=<mod exporté> -PbmRuntime=C:/none` : un mod exporté, seul et sans Blender (`h_mod_after` : avec ses scripts, et sa génération du monde) ;
  `-PbmTest=b_bundle -PbmMods=<jar complet> -PbmRuntimes=<dossier vide>` : l'installation en un seul fichier.

Voir aussi [CHANGELOG.fr.md](CHANGELOG.fr.md), [docs/BUILDING.fr.md](docs/BUILDING.fr.md), [docs/ARCHITECTURE.fr.md](docs/ARCHITECTURE.fr.md), [LICENSE](LICENSE) et [THIRD_PARTY.fr.md](THIRD_PARTY.fr.md).
