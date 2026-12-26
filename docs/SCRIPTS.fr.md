# Scripts des objets

[English](SCRIPTS.md) · Français

Un script Python fait bouger un objet Blender dans le monde Minecraft : voiture, avion, ascenseur, porte, piège. Il
tourne 20 fois par seconde à côté du monde, **même quand Blender est fermé**.

## Commencer

1. Dans Blender, sélectionnez l'objet, puis ouvrez l'onglet *Objet* des propriétés, panneau *Minecraft*.
2. *Nouveau script* propose Voiture, Avion, Ascenseur, Porte, Déclencheur, Objet qu'on pousse, Son ou Script vide. Le crayon l'ouvre.
3. Revenez dans le jeu avec F8. Pendant que Blender est affiché, les scripts de la scène attendent.

Les enfants de l'objet le suivent. Pour un ascenseur ou un véhicule sur lequel on marche, cochez aussi *Solide dans
Minecraft* (onglet Physique).

## Deux façons d'écrire

**Simple** : tout le script est relu à chaque instant.

```python
if moving_forward:
    animation.play(loop=True)
else:
    animation.stop()
```

**Par événements** : dès qu'une fonction s'appelle `on_...`, le reste du script ne s'exécute qu'une fois, au début.

```python
def on_click(player):
    state.open = not state.open

def on_tick():
    obj.rotate_to(obj.start_rotation + (0, 0, 90 if state.open else 0), speed=180)
```

Les fonctions possibles : `on_start()`, `on_tick()`, `on_click(player)`, `on_enter(player)`, `on_leave(player)` (un
joueur s'approche ou s'éloigne de `obj.radius` blocs), `on_redstone(power)`.

## Ce qu'un script connaît

| Nom | Sens |
|---|---|
| `moving_forward`, `moving_backward`, `turning_left`, `turning_right`, `jumping`, `sprinting` | Les touches du conducteur |
| `driver`, `passengers` | Qui est assis dessus |
| `clicked`, `clicked_by` | Clic droit pendant cet instant, et par qui |
| `player_near`, `player`, `players` | Un joueur est proche ; le plus proche ; tous |
| `powered`, `power` | La redstone autour et sous la place d'origine de l'objet, de 0 à 15 |
| `state` | Ce que le script retient, même après avoir fermé le monde. `state.vitesse` vaut 0 au départ |
| `time`, `dt` | Secondes depuis le début ; durée d'un instant (0,05) |
| `obj`, `objects["Roue"]` | Cet objet ; un autre objet de la scène |
| `obj.props["vitesse"]` | Une propriété personnalisée de l'objet dans Blender |
| `math`, `random`, `Vector`, `print()` | `print` écrit dans le chat |

## L'objet

Les axes sont ceux de Blender : Z est la hauteur, l'avant est -Y (changez `obj.front`, par exemple `"+X"`).

- `obj.location`, `obj.rotation` (en degrés), `obj.visible`
- `obj.start_location`, `obj.start_rotation` : comme dans Blender ; `obj.reset()` y revient
- `obj.move_to((0, 0, 5), speed=2)`, `obj.rotate_to((0, 0, 90), speed=90)` : un pas vers le but, vrai une fois arrivé
- `obj.drive(speed, turn, up=0, gravity=True)` : avance sur les blocs, monte les marches, tombe, s'arrête aux murs (faux
  si quelque chose bloque). En blocs et en degrés par seconde
- `obj.jump(8)` avec `drive` ; `obj.on_ground`
- `obj.mount(player)`, `obj.eject()` : la place est un enfant dont le nom commence par `siege` ou `seat`, sinon le dessus
  de l'objet. Plusieurs sièges font plusieurs places ; le premier conduit
- `obj.play_sound("block.piston.extend")`, `obj.distance(player)`

- `obj.carry_blocks(2)` : les blocs posés sur l'objet (et jusqu'à 2 blocs au-dessus) quittent le monde et voyagent avec
  lui ; `obj.drop_blocks()` les repose là où il est, tournés comme lui. Ni coffres, ni fourneaux, ni blocs incassables ;
  512 blocs au plus. Si le monde s'arrête, ils sont reposés
- `obj.emit_redstone(True, below=1)` : un bloc de redstone sous la place d'origine (`False` le retire)
- `obj.particles("flame", 8)`, `obj.show_buttons(player, ["Haut", "Bas"], "Ascenseur")` (8 boutons au plus)
- `obj.talk(player, "Bonjour !", ["Du travail ?", "Au revoir"], name="Marchand")` : une fenêtre de dialogue ; la réponse arrive dans `on_button`
- `obj.face(player.location)` : se tourne vers un lieu (l'avant est -Y)
- `obj.send("Porte", "ouvrir", 3)`, `obj.broadcast("alarme")` : un message aux scripts des autres objets

## Évènements

Un script qui définit des fonctions `on_...` est appelé seulement quand il se passe quelque chose :

| Fonction | Quand |
|---|---|
| `on_start()` | Les scripts démarrent |
| `on_tick()` | À chaque instant (20 fois par seconde) |
| `on_click(player)` | Clic droit sur l'objet ; une seule fois par appui, même long |
| `on_enter(player)`, `on_leave(player)` | Un joueur entre dans l'objet, en sort |
| `on_redstone(power)` | Le signal de redstone change |
| `on_button(player, label)` | Un bouton de `show_buttons`, ou une réponse de `talk`, est choisi |
| `on_message(sender, message, *valeurs)` | Un autre objet a envoyé un message |

## Logique Minecraft : des nœuds au lieu du Python

Panneau *Minecraft* de l'objet, ligne *Nœuds*, bouton **+** : un éditeur de nœuds *Logique Minecraft* (aussi dans la
liste des éditeurs). Des **évènements** (au démarrage, clic, un joueur entre, redstone, bouton, message, toutes les N
ticks) mènent à des **actions** (déplacer, glisser vers, tourner, animation, poser un bloc, son, particules, dire,
donner, prendre, effet, téléporter, faire naître une créature, redstone, emporter les blocs, message, boutons,
commande, explosion, retenir) et à des **questions** (par hasard, une fois sur deux, le joueur a, est, le bloc est), qui
ont une sortie *Oui* et une sortie *Non*. Les nœuds écrivent un script ordinaire, « Logic <nom>.py », donné à l'objet :
on peut le lire pour apprendre le Python.

Pour un **personnage** : *Dialogue* (jusqu'à quatre réponses, chacune avec sa suite), *Échanger*, *Quête : donner*, *Quête : où en est-elle ?*,
*Regarder le joueur*, *Le boss arrive*. Le bouton au personnage, à côté du **+**, crée un exemple complet à modifier.

## L'animation

- `animation.play()` joue la timeline une fois, pour cet objet et ses enfants seulement ; `loop=True` la répète
- `animation.play("roule")` joue un **marqueur** de la timeline : de ce marqueur au suivant
- `animation.play(start=10, end=40)`, `speed=2`, `speed=-1` (à l'envers)
- `animation.stop()`, `animation.pause()`, `animation.playing`, `animation.frame`, `animation.clips`

Redemander ce qui joue déjà ne change rien : on peut l'écrire dans un script relu à chaque instant.

## Les joueurs et le monde

- `player.name`, `player.location`, `player.message("au-dessus des objets")`, `player.say("dans le chat")`,
  `player.push((0, 0, 10))`, `player.teleport((0, 0, 1))`
- `world.block((0, 0, 0))`, `world.set_block((0, 0, 0), "stone")`, `world.power((0, 0, 0))`
- `world.play_sound(nom, lieu)`, `world.explode(lieu, 2)`, `world.command("summon pig")`, `world.time`, `world.raining`
- `world.shatter("Mur")`, `world.mend("Mur")` : casse, ou répare, un objet de la scène qui *Se casse dans Minecraft*
- `player.give("diamond", 3)`, `player.count("diamond")`, `player.has("emerald", 2)`, `player.take("emerald")`,
  `player.held`, `player.health`, `player.heal(4)`, `player.damage(2)`, `player.effect("speed", 10, 1)`
- `world.spawn("pig", lieu, name="Rosa", ai=True, look="Dragon")` : une créature, qui reste quand la scène s'arrête (64
  par scène au plus). Avec `look`, elle a l'apparence de la scène « Dragon » et garde le comportement du mob
- `world.creatures(lieu, 16, "pig")` : les créatures autour. Une créature : `c.location`, `c.health`, `c.move_to(lieu)`,
  `c.look_at(lieu)`, `c.teleport(lieu)`, `c.damage(2)`, `c.remove()`, `c.distance(player)`
- `world.particles("heart", lieu, 10)`, `world.redstone(lieu, True)`

Les lieux sont dans les coordonnées de la scène, comme dans Blender.

### Quêtes

`quests` garde, pour chaque joueur, ce qu'on lui demande ; c'est sauvegardé avec le monde et connu de toute la scène.

- `quests.start(player, "Des émeraudes", "item", "emerald", 5, reward="diamond", reward_count=1, text="rapporter 5 émeraudes")`. La sorte
  est `"item"` (apporter), `"kill"` (battre des créatures) ou `"place"` (aller près d'un objet de la scène). `again=True` : elle peut être refaite.
- `quests.check(player, "Des émeraudes")` répond `"none"`, `"going"`, `"finished"` (cette fois-ci : les objets sont pris et la récompense
  donnée) ou `"done"`.
- `quests.progress(player, nom)` : `(fait, demandé)`. `player.kills("zombie")` : combien le joueur en a battus depuis le début du monde.

## Erreurs et sécurité

- Une erreur s'affiche dans le chat avec son numéro de ligne. Ce script s'arrête, les autres continuent. Il repart quand
  la scène est ouverte puis fermée dans Blender.
- Un script qui tourne plus de 2 secondes sans finir est arrêté.
- Un script peut **tout faire sur l'ordinateur** qui fait tourner le monde, comme un programme. Ceux que vous écrivez dans
  Blender sont autorisés tout seuls. Ceux qui viennent d'un autre monde, d'un fichier ou d'un autre joueur attendent
  votre accord : `/blenmine scripts allow <scène>`.
