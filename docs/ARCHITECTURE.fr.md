# Architecture de Blenmine

[English](ARCHITECTURE.md) · Français

## L'idée

Blender accède au système par une couche nommée GHOST : une implémentation pour Windows, une pour macOS, deux pour Linux.
Blenmine en ajoute une : **Minecraft**. Pour Blender, Minecraft est le système d'exploitation. Il y ouvre ses fenêtres
et en reçoit la souris et le clavier. Tout le reste de Blender est inchangé.

```
Minecraft (Java)                                  blendermine-blender.exe
  BlenderScreen   <-- images (mémoire partagée) --  GHOST_WindowMinecraft
                  --- souris, clavier ----------->  GHOST_SystemMinecraft
  Studio          <-- maillages, animations ------  blendermine_bridge (Python)
                  --- ouvrir, enregistrer ------->        (TCP local, avec jeton)
  SceneServer     --- fichiers du monde, joueurs
```

## Pourquoi un processus séparé

Charger Blender dans le processus de Minecraft a été écarté :

- Blender repose sur un état global et appelle `exit()` : on ne pourrait pas le fermer sans fermer le jeu ;
- un plantage de Blender ou d'une extension emporterait Minecraft et le monde ;
- son allocateur mémoire remplace celui du processus entier, donc celui de Java.

Le coût est une copie d'image par trame. Elle est asynchrone et n'a pas fait descendre le jeu sous 55 à 60 images par
seconde dans les tests, sur un processeur graphique intégré.

Autres pistes écartées : recréer Blender en Java (ce ne serait plus Blender), capturer sa fenêtre Windows (focus, menus
et curseur ne suivent pas), un simple import/export (pas d'édition dans le jeu).

## Les parties

| Dossier | Rôle |
|---|---|
| `blender/ghost/` | La plateforme Minecraft de GHOST |
| `blender/source/` | La fenêtre invisible où Blender dessine le jeu, et la sauvegarde sans les blocs |
| `blender/patches/` | Les six petites modifications de fichiers de Blender : plateforme, blocs cachés hors du MC Viewport, MC Viewport, ombres, moteur des objets en jeu, volume de lumière sans cadre |
| `blender/build_blender.ps1` | Compile ces fichiers et relie Blender avec les bibliothèques du build existant |
| `blender/addon/` | Le pont Python : suit la scène, l'envoie, calcule les animations, enregistre |
| `mod/core/` | Java 17, sans Minecraft : sessions, protocoles, modèle de scène, stockage, règles du serveur |
| `mod/fabric-26.3/` | L'adaptateur : écran, rendu, commandes, réseau, mixins |

## Images et entrées

Un dossier de session contient `control.bin` (état des fenêtres, file d'entrées, curseur) et une image par fenêtre, en
trois exemplaires pour que Minecraft ne lise jamais une trame en cours d'écriture.

Blender dessine dans une texture à lui, relue sans attendre la carte graphique. Minecraft la copie dans la sienne et
l'affiche avec un pipeline **opaque** : les vues 3D de Blender laissent un alpha nul, que les pipelines du jeu
interprètent comme « ne rien dessiner ».

Les touches sont transmises par position physique ; la plateforme en déduit le caractère selon la disposition du clavier.

Personne ne voit le processus de Blender : il ne doit donc jamais rester. Il est lancé avec `--console-crash-handler` : un plantage écrit son journal et s'arrête, sans fenêtre
(quand c'est le pilote graphique qui a planté, cette fenêtre le fait planter encore et Blender se fige). `GHOST_SystemMinecraft` ajoute un gardien, sur son propre fil : un deuxième plantage
pendant que le premier s'écrit, ou une minute figé après la disparition de Minecraft, arrête le processus ; une sauvegarde encore au travail se termine. `:core:crashProbe` vérifie tout cela.

## Données

Un message est un JSON suivi de données binaires. Le même format sert au lien avec Blender, au fichier `display.bmd` et
au réseau du jeu.

Après une modification, seuls les objets touchés sont renvoyés. Les animations sont calculées par Blender (matrices par
image, positions des sommets sur 16 bits) et rejouées par Minecraft : contraintes, modificateurs et armatures donnent
donc le résultat exact de Blender, sans que Blender tourne.

Axes : `(x, y, z)` dans Blender devient `(x, z, −y)` dans Minecraft.

## Scènes et sauvegarde

`scene.blend` et `display.bmd` ne sont écrits que si le joueur sauvegarde. Sinon, le serveur garde ce qu'il montre en
mémoire seulement. Le pont compte les changements de la scène (`sync.state.revision`) : le monde est à jour quand le
numéro sauvegardé est le numéro courant. Ce qui vient de Minecraft (blocs, ciel, soleil) ne compte pas.

## Le monde dans Blender

`WorldFeed` compile les sections autour du joueur avec le compilateur de Minecraft, donc avec les packs de ressources,
les fluides et les couleurs de biome, et les envoie à `terrain.py`. Ce sont des données *runtime* : Blender ne les écrit
pas, l'annulation ne les touche pas, et un patch les cache des vues 3D ordinaires.

Trois choix viennent des mesures en forêt : les feuilles lointaines sont pleines, les feuilles proches ont un matériau à
l'ombre opaque, et les ombres d'EEVEE sont quatre fois moins fines dans les MC Viewports. Les faces à trous sont
décalées de 3 mm : EEVEE affiche en noir deux faces exactement superposées, comme les côtés d'un bloc d'herbe.

## Le jeu dessiné par Blender (F9)

Une fenêtre de Blender, invisible, contient un MC Viewport en mode *Rendered* qui suit les yeux du joueur. Tout moteur
qui sait dessiner une vue 3D convient. Elle ne s'ouvre qu'une fois le monde arrivé.

L'image a toujours un peu de retard. Minecraft calcule donc la profondeur du monde de maintenant, retrouve où chaque
point était dans l'image de Blender (`GameView`, `game.fsh`), puis dessine le reste par-dessus.

## Objets solides

`core/solid` garde les triangles des objets solides, animés ou non, côté serveur et côté client.

- Déplacements : `LevelMixin` ajoute des formes de collision, `EntityMixin` les pentes et les objets qui bougent.
- Projectiles et regards : `Level.clip` lance aussi le rayon sur les triangles et rend un `MeshHit`.
- Chemins des mobs : `Triangles.cell` dit si une case est libre, un sol ou un mur. `PathfindingContextMixin` le donne au
  chercheur de chemin ; `WalkNodeEvaluatorMixin` refuse de passer à travers un mur plus mince qu'un bloc.

## Scripts

`blendermine_scripts.py` tourne dans un processus Python à part, celui livré avec Blender, lancé par le serveur du monde
(`ScriptServer`). À chaque tick, Minecraft envoie une ligne de JSON (joueurs, touches, redstone, clics), répond aux
questions (`ScriptWorld`), puis reçoit ce qui a bougé. Il attend au plus 25 ms ; un script sans fin est interrompu.

`Motion` garde, des deux côtés, la matrice de chaque objet au tick d'avant et à celui-ci, et sa place dans la timeline.
L'affichage, les collisions et les sièges lisent la même chose, ce qui évite les tremblements. Un siège est une entité
vanilla invisible : `EntityMixin` place son passager selon l'objet, pas selon le réseau.

`ScriptTrust` retient l'empreinte des scripts autorisés dans le dossier de l'utilisateur, jamais dans le monde.

## MC Renderer

`engine.py` déclare le moteur. En jeu, `SceneRenderer` dessine les objets normalement, puis une seconde fois avec les
couleurs de l'image de Blender, au même endroit ; après la fin du rendu si un pack de shaders est actif. Pour F12 et la
vue 3D, `Picture` fait dessiner le monde une fois de plus depuis la caméra de Blender, comme les panoramas du jeu.

Le moteur des objets (`Scene.blendermine_content`) dessine dans la fenêtre cachée de F9. EEVEE y est en *Material Preview* ;
un autre y prend la place de MC Renderer (patch 0005, `blendermine_content_engine`). Pour F12 et la vue 3D, `Picture` fait
d'abord viser cette fenêtre depuis la caméra (`GameView.aim`), attend son image, puis la pose sur les objets. EEVEE et
Workbench dessinent sans pause jusqu'à la fin ; les autres doivent dire « Done » (`mc_done`). Blender met en pause les vues de
Cycles pendant un rendu : `blendermine_keep_drawing` réveille celle-là.

## La lumière de Minecraft sans F9

`LightField` lit la lumière des blocs dans la boîte de chaque objet, deux fois par seconde, et en fait une petite image : les
couches côte à côte, et la place de la boîte dans la première ligne. `scene.fsh` y cherche la lumière de chaque pixel, entre les
huit cases autour, du côté de la face qu'on voit ; les blocs pleins ne comptent pas. Un objet dans une lumière égale n'a pas
d'image. Un pack de shaders ne connaît la lumière qu'aux sommets : `ShadedBuffer` l'y écrit, et découpe les grands triangles.

## Les matériaux en jeu, sans F9

- Images : `Packer` garde chacune compressée, et une seule fois pour tout le jeu ; `ImageTexture` les prépare sur un autre fil et les donne une par une à la carte graphique ; `Canvases` garde une image pour chaque taille dessinée. `Machine` décide du mode léger, `light.py` l'applique dans Blender sans trace dans le projet ni les préférences.
- `looks.py` lit le matériau : un nombre part en nombre ; une image, même passée par des nœuds simples, est recalculée tout de suite (`Reader`,
  `compose`) : surface = rugosité en rouge, métal en vert, occlusion en bleu ; relief ; lueur ; couleur et opacité. Le reste lève `Painted` et passe
  par `textures.py` (Cycles, UV *Minecraft*). Seuls les liens y sont peints : les nombres du *Principled* restent des nombres.
  La façon dont l'image est posée (UV, *Mapping*) est écrite dans les UV des maillages (`extract.mesh_arrays`).
- `SceneModel.Finish` porte ce qui n'est pas dans `Material`. Les scènes d'avant 0.9 n'ont que des valeurs par défaut.
- `Surfaces` : le jeu, ou le pack, dessine d'abord l'objet mat ; `surface.fsh` (`OVER`) repasse au même endroit et relit l'image et la
  profondeur : il garde la couleur éclairée et les ombres, ajoute occlusion, relief, reflets, vernis, lueur. Ce qu'on voit au travers est dessiné là en
  entier, après l'eau. Avec un pack, tout cela vient après lui, donc dans ses couleurs finales.
- `Probes` : le monde vu du milieu de quatre objets au plus, une face à la fois, avec la mécanique des miroirs (`Views.take`), puis déplié en une
  image pour six rugosités (`probe_map.fsh`, `probe.glsl`). La distance est gardée dans l'alpha, pour que ce qui est près se reflète à la bonne place.

## La lumière de Minecraft dans EEVEE

`LightVolume` envoie, pour les blocs autour de la scène, la lumière des lampes et la part de ciel visible calculées par le
jeu. `terrain._apply_light` en fait les données d'un *Volume Probe* déjà cuit (`blendermine_light_volume`) : la lumière des
lampes est l'irradiance locale, la part de ciel est la visibilité de la lumière lointaine, et leurs pentes donnent la
direction. EEVEE éclaire ainsi tout ce qui est dedans, reflets compris. Les blocs portent déjà leur lumière : leur matériau
la retire dans ce volume, pour qu'elle ne compte pas deux fois. Les lampes de Blender éclairent les blocs par des blocs de
lumière invisibles : près d'elles, `LightVolume` refait le calcul sans ces blocs.

`Creatures` capture les modèles des créatures en répondant à leur propre rendu ; les faces des objets et des blocs y ont la
texture de leur propre image, plutôt que de l'atlas. Ils sont visibles dans les MC Viewports, et
seulement par leurs ombres dans la fenêtre du jeu, où Minecraft les dessine. Workbench ignore *visible_camera* : ces doubles y sont cachés.
Chaque mouvement d'une créature relance Cycles : dans la fenêtre du jeu, elles attendent que la vue change, ou 10 secondes (`terrain.HOLD`), puis deux fois plus à chaque fois.

## L'eau

`water.py` déclare les réglages (`World.blendermine_water`) et envoie leurs valeurs du moment (`water`) ; un calcul d'animation y
ajoute une colonne par réglage qui change. `core/water` les lit : `Water` donne les valeurs à un instant, `WaterState` les vagues,
une somme de six sinus, et `Shore` dit combien l'eau est ouverte à un coin de bloc. Le dessin, la physique du client et celle du
serveur utilisent ces mêmes classes avec le temps du monde, donc ils sont d'accord sans rien s'envoyer.

Ce qui avance avec le temps (phase des vagues, dérive du courant) est une somme, pas une vitesse multipliée par l'heure : changer
la vitesse par keyframes ne fait pas sauter les vagues.

- Dessin : `FluidRendererMixin` (et son double pour Sodium) retire l'eau concernée des sections. `WaterMesh` refait ses faces avec
  le code de Minecraft ; `WaterRenderer` les dessine par-dessus une copie de l'image et de la profondeur (`water.fsh`). La passe
  principale de Minecraft est coupée en deux pour cela. Avec un pack de shaders, l'eau vient après lui.
- Physique : `Waters.surface` donne la hauteur réelle de l'eau. `EntityFluidInteractionMixin`, `AbstractBoatMixin` et `CameraMixin`
  la mettent à la place de celle du bloc ; `Waters.push` ajoute courant, viscosité et flottabilité.
- Inondation : `Flood` calcule, par tuiles de 64 blocs et à partir des seuls blocs, la distance de chaque lieu à la mer ; `Shores` le
  fait un peu à chaque tick, de chaque côté. `WaterState.open` en tire la hauteur qui reste aux hautes vagues.
- L'eau du monde garde une part de sa profondeur : `Shore.fall` dit, à chaque coin de bloc, de combien la surface peut descendre, et
  `WaterState.held` amortit la vague avant. Pour l'eau que la mer n'atteint pas, la limite vaut aussi vers le haut. La même formule est
  dans `water.glsl` et dans `water.py` (`_held`), avec ces deux nombres dans `Room`.
- Ce que l'inondation remplit et casse (`Deluge`) : tout est calculé une fois pour toute la durée (`Story` : la timeline, ou les vagues
  depuis la sauvegarde), par carrés de 128 blocs, à partir des blocs tels qu'ils sont sans la vague. L'état à un instant n'est qu'une
  comparaison de dates : reculer défait donc tout, et le client et le serveur trouvent la même chose sans se parler.
  1. L'eau avance de bloc en bloc depuis la mer (parcours par dates croissantes), si rien ne sépare deux blocs et si la vague y est assez
     haute à ce moment. `Kinds` dit quelles faces un bloc ferme, d'après sa forme. Un bloc fragile cède quand la vague est assez forte.
  2. Ce qui n'a plus de support tombe : chaque bloc tient aussi longtemps que son meilleur appui.
  3. Entre sols et plafonds, la hauteur de débordement de chaque lieu (*priority flood*) donne les creux. Niveau de l'eau :
     `min(max(vague, reste), montée)`, où `montée = fond + vitesse * (temps - début)`. Cette vitesse est celle du remplissage : une fois le
     creux plein, `montée` rattrape la vague à 24 blocs par seconde (`Deluge.Result.risen`), sinon l'eau qui passe ensuite dessus aurait un
     trou. La même formule est dans `water.vsh`, `Waters.surface` et les nœuds de Blender (`water.py`) : changer les quatre ensemble.
     Un étang est un lieu comme un autre, son sol est sa surface ; là où la mer arrive, ses propres vagues s'effacent (`WaterState.calm`).
  4. `MeshWalls` fait des triangles d'une scène des murs entre les milieux des blocs, et coupe la surface d'un bassin au huitième de bloc.
- L'eau part des colonnes à moins d'un bloc du milieu de la mer, et du bord du carré quand la mer est dehors (`Deluge.enters`) : une
  rivière étroite n'a parfois aucune colonne à distance zéro. Tant qu'un carré n'est pas connu, son eau suit les vagues d'une eau fermée,
  et le carré voisin dessine le côté de la sienne (`edges` dans `WaterMesh.flood`).
- `Deluges` lance ces calculs à part, les carrés inconnus d'abord, et les refait quand les blocs, les meshes ou les vagues changent. `Wrecks` casse et remet les blocs sur
  le serveur ; il garde chaque bloc avec son contenu, aussi dans `blendermine/flood.nbt`, et remet tout à la fermeture du monde.
  Le monde étant en pause derrière Blender, `ClientWrecks` montre l'état de la timeline dans le seul niveau du client, et `Picture`
  attend que tout soit prêt avant chaque image d'un rendu.
- Objets fermés (`Hulls`) : les objets qui se touchent sont mis en cubes de 0,1 bloc dans les axes du plus grand ; ce qu'on n'atteint
  pas de l'extérieur est l'intérieur. Les shaders lisent ces cubes dans une image (`HullView`, `dry()` dans `water.glsl`), Blender aussi
  (`HullFeed`, `mc_hulls`). Les parois par lesquelles on voit l'eau depuis un lieu sec sont des faces à part.
- Bateaux : `Waters.sail` agit entre le freinage de Minecraft et le déplacement, du côté qui décide du mouvement. Le bateau est freiné
  par rapport à l'eau qui bouge (`WaterState.carry`), glisse sur la pente et suit la surface. `Waters.lean` calcule son inclinaison
  sur chaque client ; `EntityRenderDispatcherMixin` l'applique au bateau et à ses passagers. Rien ne passe par le réseau.
- Blender : `WorldFeed` envoie l'eau à part, avec l'ouverture dans l'alpha de *Glow*. Le matériau `Minecraft Water` refait les
  vagues en nœuds, par déplacement. Avec F9, `mc_water` donne l'heure des vagues du jeu.

## Ce qu'une scène fait d'autre (« extras »)

`extras.py` envoie un message `extra` par sorte (`kind`), seulement quand il change ; `SceneModel.extra(kind)` le garde,
l'écrit avec la scène et le donne à tous. Le serveur garde le modèle de chaque scène (`SceneServer.shown`, `extras`).

| Sorte | Fait par | Lu par |
|---|---|---|
| `shadows` | `ambiance.py` | `ObjectShadows` : les objets vus du soleil dans une carte de profondeur, puis chaque pixel du monde assombri d'après la profondeur du jeu (entre deux passes, comme l'eau) |
| `sun` | `ambiance.py` (échantillonné pendant la cuisson) | `SceneSun` : l'horloge de la dimension, par l'inverse de la courbe de `day.json` (`SunTime`) |
| `sky` | `ambiance.py` : rendu équirectangulaire du World par Cycles, dans un timer | `Ambiance.drawSky` à la place de `SkyRenderer.render` |
| `post` | `ambiance.py` : une copie du compositor sans ses nœuds « spatiaux », rendue sur une table 32³ de couleurs ; les autres nœuds lus | `Ambiance.drawPost` après le rendu du monde |
| `dig` | `extras.py` : attribut de face `blendermine_cell` mis à l'import | `Voxels.dug`, `SceneBlocks.build` |
| `clips` | `bake.py` : marqueurs, ou actions jouées après la timeline (`Animation.total` > `frames`) | `Worn.frame` |
| `look` | `gameplay.py` : la boîte de la scène | `Hitboxes`, `LivingEntityMixin.getDimensions` |
| `item` | `gameplay.py` | `SurvivalItems` : commande, pack de données de recettes, pose et reprise, `SolidScene` |
| `cutscene` | `gameplay.py` (caméra échantillonnée pendant la cuisson, bandes de texte du VSE) | `SceneCutscenes` (déclencheurs), `Cutscenes` (caméra, fondus, sous-titres) |
| `particles` | `gameplay.py` : points tirés sur l'émetteur | `SceneParticles` |

Les rendus et cuissons que Blender fait pour cela (ciel, table de couleurs, textures procédurales) ont lieu dans un timer,
jamais dans un gestionnaire du graphe de dépendances. La cuisson, à la sauvegarde, est suivie d'un `flush` : ce qu'elle a
trouvé part avec la sauvegarde.

| `glow` | `ambiance.py` : les lampes et leur couleur | `ColorLights` : la lumière de chaque lampe va de bloc en bloc dans un champ de couleurs, puis l'image du jeu est teintée là où une lampe est ce qui éclaire |
| `physics` | `physics.py` : les Rigid Body actifs au repos, ce qui est posé dessus, les contraintes | `Physical` (les deux côtés), `PhysicsServer` |
| `breakable` | `physics.py` : les objets qui se cassent ; leurs morceaux sont des maillages ordinaires, de matrice nulle | les mêmes |
| `ropes` | `ropes.py` : la ligne des courbes, sans leur épaisseur | `Rope`, `Ropes` (le mouvement se calcule chez le joueur), `Holding` (le serveur : ni chute ni vol) |
| `zones` | `zones.py` : la boîte de l'objet et ses réglages ; le son part en `sound` | `Zones` : les attributs d'environnement du jeu (`EnvironmentAttributeProbeMixin`), `Ambiance` pour les couleurs, `SceneSounds` |
| `views` | `views.py` : les matériaux miroir ou écran, et leur caméra | `Views` |

## Physique et casse

`core/physics` est un petit moteur : coques convexes (`Hull`), contacts par axes séparateurs (`Narrow`), impulsions successives avec un
ressort amorti pour ce qui s'interpénètre, sommeil par groupes (`Dynamics`). Trois pas par tick, sur le fil du serveur.
`PhysicsServer` a une simulation par dimension, pour que les objets de toutes les scènes se touchent ; `Nature` lui donne les blocs
(réunis en grandes boîtes : rien ne bute entre deux blocs), les créatures, l'eau et les explosions, et les triangles des objets
solides qui ne tombent pas (`SolidWorld.nearStill`).

Où sont les corps va dans `Motion`, comme ce que font les scripts : le dessin, les collisions et les clics n'ont rien à savoir de plus.
Le message `scene_physics` numérote les corps comme `Physical` les trouve ; `mark` dit de quelle scène il parle, et ce qui arrive avant
elle attend. Un objet cassé est caché et ses morceaux montrés par `Motion.matrix`.

Ce qui bouge sans tomber (animation, script) donne avec chaque triangle où il était un tick avant (`Surroundings.Face`) : le contact a donc une vitesse, et
`Dynamics.ride` ajoute d'un coup le changement de vitesse à ce qui est posé dessus. Le client ne voit pas l'animation au même instant que le serveur : le message dit sur
quel objet est chaque corps et à quelle image, et `Motion.follow` l'y remet.

## Ombres, photo, menu

- `ObjectShadows` : une carte des objets pleins (les trous d'une image y sont), une du verre avec ce qu'il laisse de la lumière ; `shadow_apply.fsh` cherche d'abord à
  quelle distance est l'obstacle, puis lit une surface d'autant plus large. La carte n'entoure que les objets : l'ombre tombe le long du regard du soleil.
- `PhotoMode` donne sa caméra à `CameraMixin` par `Cutscenes.shot` ; `Lens` floute après tout le reste. Le rendu Cycles (`photo.py`) copie la scène, montre les blocs au rendu,
  et remet tout en place après.
- `Portrait` dessine une miniature sur le processeur ; `Weight` compte ; `SceneInfos` mesure, en ôtant la scène du dessin une fois sur deux.

## Matériaux mélangés, créatures dans les reflets, objets tenus (0.11)

Un *Mix Shader* devient des couches (`SceneModel.Material.layers`, au plus quatre) : chacune est redessinée sur la précédente, en couleurs linéaires, avec un
poids ou un masque peint. `Crowd` dessine à chaque image les créatures proches vues d'une sonde de reflet, dans un atlas, et `surface.fsh` les pose sur le
reflet. Les objets tenus et portés ne passent plus par les tubes du jeu : `SceneItems` les note, `SceneRenderer.finish` les dessine comme ceux du monde.

## Physique : creux, contraintes, véhicules

`Hollow` découpe un maillage en morceaux convexes en comptant les places vides sur une grille ; un `Body` a plusieurs coques. `Rig` est une contrainte à six
axes (butées, ressorts, moteurs) ; quand un axe approche du quart de tour, les axes sont permutés. `Vehicle` ajoute à un corps des roues en rayons, ou une aile.

## Eau : marée, débris, vagues qui cassent

Une marée inonde par la même machine que les vagues (`Water.TIDE`, `WaterState.fade`). La place d'un débris (`Debris`) ne dépend que de l'horloge : la timeline
peut revenir en arrière. `WaveBreaks` casse les objets dont la solidité est sous la force de la vague.

## Animations à nombre de sommets variable

Le message `anim` porte des livres (`books`, `Book.java`) : une page compressée par image (sommets uniques sur 16 bits, normales, UV, couleurs, indices), ouverte
juste avant d'être montrée, sur un autre fil. Un livre est gardé et oublié avec son animation.

## Compositor

`ambiance.py` remonte le chemin de l'image (`_chain`) et en tire une liste d'opérations, faites dans l'ordre par `post_op.fsh` ; ce qui reste passe par la table
des couleurs. Un facteur qui ne dépend que de la profondeur est évalué en 32 distances.

## Armes, boss, personnages

`combat.py` décrit, `Weapons` fait des objets du jeu avec leurs composants (dégâts, portée, durée du coup), et `Shots` des trajectoires : une place ne dépend que
de l'instant du départ, les joueurs ne reçoivent que le départ et l'arrivée. `Bosses` ajoute à une créature du jeu une barre, des phases et des attaques, et dit
quel clip jouer (`scene_clip`, `Worn.plays`) ; `bosses.json` retient qui est battu. Les Actions des attaques sont calculées après la timeline, comme celles des créatures.
Les dialogues sont des boutons avec un texte (`script_buttons`) ; un nœud *Dialogue* écrit la suite dans `on_button`. Les quêtes sont dans l'état du script qui les donne.

## Tissu et cheveux

`core/physics/Cloth` : des particules, beaucoup de petits pas, et une longueur au-delà de laquelle rien ne s'éloigne de ce qui le tient. `Cloths` (client) lui donne le
vent, les blocs et les créatures. `cloth.py` fait un ruban par mèche ; les cheveux sont une instance de plus, `<objet>#hair`.

## Curseurs, volumes, montage

- `TuneScreen` ouvre la scène dans Blender sans le montrer (`Studio.openQuietly`), envoie `mc_tune`, et `Studio.finish` garde ou jette.
- `volumes.py` fait calculer à Cycles la densité et la couleur d'un matériau sur 64 tranches côte à côte (les coordonnées viennent d'attributs), ou lit une grille
  OpenVDB avec *Sample Grid*. `volume.fsh` traverse la boîte, à la moitié de la taille de l'image ; l'objet est une instance sans surface, `<objet>#volume`.
- `Montage` coupe une prise ; `Picture.Reel` dessine plusieurs images d'affilée à une autre taille, avec une horloge à elles (`Picture.clock`) ;
  `blendermine_film.py` en fait une vidéo.

## Relief, ombres des lampes (0.12)

- `displace.py` : un plan de découpe (`Plan`, arêtes trop longues coupées en deux, sans trou) gardé tant que les faces sont les mêmes ; Cycles calcule les hauteurs aux coins
  (*bake* en couleurs de sommets, dans un timer) ; `extract.mesh_arrays` déplace les sommets, donc aussi à chaque image d'une animation (`positions`).
- `LampShadows` : pour quatre lampes, six vues de profondeur côte à côte dans un atlas, refaites seulement quand quelque chose bouge (`mark`). Les faces des blocs autour sont un
  maillage à part. `lamp_shadows.fsh` ôte à chaque pixel la part de lumière que la lampe ne voit pas ; cette part vient du champ de `ColorLights`.

## Portails et autres mondes

`Gate` (cœur) est l'ouverture : la même des deux côtés, tirée du maillage. `server/Portals` relie, fait passer les créatures, et envoie aux joueurs ce qui est de l'autre côté
quand ils ne l'ont pas. Chez le joueur, un portail est une fenêtre de `Views` comme un miroir, vue depuis les yeux transportés. Un lieu que le jeu n'a pas est un `Realm` : un second
`ClientLevel` avec son `LevelRenderer`, mis à la place de ceux du jeu le temps d'une image (`Realm.enter`). Ce que nos classes gardent du monde du joueur (eau, lampes) ne doit
pas bouger pendant ce temps : tester `Realm.active()`. Le passage se fait dans l'image même où les yeux traversent ; le serveur place le joueur sans rien renvoyer. Vers une autre
dimension, `Views.cover` couvre l'écran avec l'autre côté jusqu'à ce que le jeu ait compilé ses sections. `Portals.Holes` ouvre les murs derrière un portail.

Le jeu n'a qu'un tampon de brouillard et de nuages par image, que la carte lit plus tard : chaque monde dessiné avant le sien a les siens (`Views.rings`), sinon tous prennent le
dernier brouillard. Un `submit()` sépare ces mondes, et un autre les sépare du jeu, qui peut tout recharger à ce moment (Sodium attend alors la carte). Ce qui est vu dans un miroir ou
un portail est dessiné une deuxième fois après les ombres (`Views.drawOver`).

Sodium range ses morceaux par `LevelRenderer` et prend toujours celui du moment : tout appel à l'`extractor` d'un `Realm` se fait dans `Realm.enter`, et `SodiumLink` lui dit quand la
lumière d'un chunk est là. Iris a un jeu de shaders par dimension, et `IrisLink` un deuxième pour chacune.

## Objets et monde (0.12)

- `Wreckers` : un corps dépense son énergie bloc par bloc (`PhysicsServer.wreck`, avant le pas de simulation) ; ce qui est animé balaie les cases de sa surface
  (`SolidScene.sweep`). Un journal (`wrecked.nbt`) garde ce qui était là.
- `Tanks` : parois (`FlowingFluid.canPassThroughWall`), bassins (volume, ouvertures, blocs d'eau par huitièmes), récipients (`Vessel` : cases, débordement par *priority flood*
  selon l'inclinaison). L'eau d'un corps change sa flottaison dans `Dynamics.forces`. `Fills` dessine la surface, et un masque qui cache la mer dans une coque.
- `ground.py` : *Surface Nets* pour l'aller, parité de rayons verticaux pour le retour ; seule la différence avec l'état de départ part au serveur (`Grounds`).
- `WorldGen` : une place par carré de chunks, fonction de la graine. Une scène apparue a un `SceneEntry.of` : pas de fichiers, le modèle de son origine, et elle n'est chargée que
  près d'un joueur (`SceneServer.wake`).
- `PythonBox` : le Python de Blender réduit à sa bibliothèque, dans un mod exporté qui a des scripts. `PocketPython` : là où il va, et le Python du système.
- `Edition` : le jar pour CurseForge ne contient et ne fabrique aucun programme ; `Unpacker`, `PythonBox` et `ModExport` n'y sont pas, `FetchScreen` guide le joueur et `Installation` trouve ce qu'il a extrait.

## Miroirs et écrans

`Views.render` dessine le monde une fois de plus, avant la trame du jeu, dans une petite cible à lui. Un miroir est vu depuis les yeux
reflétés, à travers une fenêtre dont le plan proche est le miroir. Le graphe d'occlusion, les sections autour du joueur et le tri de la
transparence de Minecraft ne doivent pas bouger pendant ce temps : `LevelExtractorMixin`, `LevelRendererMixin`, et
`isFrustumCaptured`. Avec un pack de shaders, l'image est dessinée à la taille du jeu puis copiée : changer de taille lui ferait tout
oublier.

## À plusieurs

`SceneServer.editors` garde, par scène, ceux qui l'ont dans Blender ; le premier la possède : lui seul sauvegarde et la montre. Un autre
reçoit le `.blend` du moment (`share_blend`) et devient invité. Ensuite `together.py` parle à ses semblables par le serveur, qui ne fait
que transmettre (`scene_together`) : sélections, places, et objets modifiés dans un petit `.blend` écrit par `bpy.data.libraries`. À
l'arrivée, ce que l'expéditeur dit avoir changé remplace le nôtre (`user_remap`), et ce qui l'accompagne s'efface devant le nôtre.
Quand le premier part, le suivant est promu et renvoie tout.

## Un mod exporté, un seul fichier

`ModExport` écrit un mod sans code : `blendermine.creation.json`, la scène, l'objet, et Blenmine en *jar-in-jar*. `Creations` le lit au
démarrage et enregistre l'objet. `completeJar` ajoute au `.jar` le contenu de `runtime/` ; `Bundle` le déballe une fois, après un oui (`InstallScreen`, ou `/blenmine install`), dans le dossier
de l'utilisateur, nommé d'après l'empreinte du programme.

## Créatures, capture, bibliothèque

`Rigs` parcourt l'arbre des `ModelPart` d'un modèle du jeu (pivots, cubes, UV) dans les axes de Blender, au repos ou dans
la pose d'un tick. `rigs.py` en fait une armature dont chaque os a la matrice de sa partie ; une prise F4 enregistre la pose
de chaque tick (`<prise>.rig`), et l'action se déduit des matrices : `rest_local⁻¹ · parent⁻¹ · pose`. `Library` envoie
tous les blocs, objets et créatures ; un Blender en arrière-plan (`blendermine_library.py`) écrit la bibliothèque d'assets.

## Entrées en plus

`Devices` lit, par un observateur d'événements SDL, la pression d'un stylet et une souris 3D (un joystick à six axes pour
SDL) ; le texte d'une méthode de saisie vient de `charTyped`. Le protocole (version 3) a les événements `PEN`, `NDOF`,
`NDOF_BUTTON` et `TEXT` ; `GHOST_SystemMinecraft` donne la pression à chaque mouvement et passe la souris 3D au
`GHOST_NDOFManager` de Blender.

## Versions, annulations, partage

- `SceneServer.archive` copie `scene.blend` et `display.bmd` dans `versions/<date>/` après chaque sauvegarde, et à l'ouverture.
  Revenir à une version passe par le joueur : son `Studio` sauvegarde d'abord ce que Blender a de plus, puis rouvre le fichier.
- `SceneBlocks.remember` écrit dans `undo/` les blocs qu'une conversion va remplacer, avant d'y toucher.
- `Parcel` fait un `.blendermine` (un zip) : un second Blender, sans fenêtre, ouvre une copie du projet et y range ce dont il a
  besoin (`blendermine_share.py`). À la réception, seuls les noms attendus sont sortis du zip.

## Langues

L'anglais est la langue par défaut partout. Les textes du jeu sont dans `en_us.json` (celui que Minecraft prend à défaut d'un autre) et `fr_fr.json` ; ceux de l'add-on sont écrits en
anglais, et `tr(french, english)` ne donne le français que si l'interface de Blender est elle-même en français. `blender/tests/english.py` le vérifie.

## Multijoueur

Le serveur possède les scènes. Plusieurs joueurs peuvent en modifier une (voir *À plusieurs*) ; les autres voient les changements en direct.
Il faut être en créatif ou opérateur. Un joueur distant reçoit le `.blend` du serveur et le lui renvoie en enregistrant.

Un serveur n'est pas digne de confiance par défaut : il ne peut désigner aucun fichier du joueur, et les `.blend` reçus d'un
serveur ou trouvés dans un monde s'ouvrent sans exécution automatique des scripts Python (Blender propose alors de
l'autoriser). N'acceptez que pour une source de confiance.

## Ajouter une version ou un chargeur

Écrire un dossier à côté de `fabric-26.3`, avec : l'écran et ses entrées, le rendu des maillages et des fenêtres, le
réseau, les commandes, et l'interface `Studio.Host`. Le cœur ne change pas.
