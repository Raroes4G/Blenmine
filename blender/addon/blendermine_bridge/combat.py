# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Weapons, tools and bosses (extras.py sends each kind):

- weapon: the scene is held as a weapon or a tool: its damage, its reach, how fast it strikes, what it digs, and an object of
  the scene that it shoots (Weapons.java, Shots.java). Made upright: the hand holds the origin, the blade goes up (+Z);
- boss: a creature with the look of the scene, its bar of life, its phases, and attacks that go with Actions of Blender
  (Bosses.java). It stands on the origin and looks towards -Y, as any creature with the look of a scene.
"""
import bpy

from . import bake, extras, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    sync.state.dirty = True


def _animated(_self, _context):
    """What is baked is not the same."""
    sync.state.dirty = True
    sync.state.revision += 1


def _number(name, default, low, high, text="", update=_changed, **more):
    return bpy.props.FloatProperty(name=name, default=default, min=low, max=high, description=text, update=update, **more)


def _whole(name, default, low, high, text=""):
    return bpy.props.IntProperty(name=name, default=default, min=low, max=high, description=text, update=_changed)


def _choice(name, default, items, text=""):
    return bpy.props.EnumProperty(name=name, default=default, items=items, description=text, update=_changed)


def _has_shape(_self, obj):
    return obj.type in {'MESH', 'CURVE', 'SURFACE', 'FONT', 'META'}


class BlenderMineWeapon(bpy.types.PropertyGroup):
    on: bpy.props.BoolProperty(name="Weapon or Tool", default=False, update=_changed,
                               description="The scene is held: the hand is at the origin, the blade or the barrel goes up (+Z)")
    kind: _choice("Kind", 'SWORD', (('SWORD', "Weapon", "Strikes"), ('PICKAXE', "Pickaxe", "Digs stone and ores"), ('AXE', "Axe", "Cuts wood, disables shields"),
                                    ('SHOVEL', "Shovel", "Digs earth and sand"), ('SHOOT', "Shoots", "A right click shoots an object of the scene")))
    damage: _number("Damage", 7.0, 0.0, 1000.0, "In half hearts, as a diamond sword (7) or an iron axe (9)")
    speed: _number("Strikes per Second", 1.6, 0.1, 20.0)
    reach: _number("Reach", 3.0, 1.0, 64.0, "How far it touches, in blocks (3 in the game)")
    knockback: _number("Knockback", 0.0, 0.0, 10.0, "Added to that of the game")
    fire: _number("Sets Fire (s)", 0.0, 0.0, 60.0)
    swing: _number("Swing (s)", 0.3, 0.05, 5.0, "How long a strike lasts on the screen; an Action named attack plays meanwhile")
    durability: _whole("Durability", 500, 0, 100000, "How many times it is used before it breaks; 0 for ever")
    dig: _number("Digging Speed", 8.0, 1.0, 100.0, "Iron 6, diamond 8, netherite 9")
    level: _choice("Digs", 'DIAMOND', (('WOODEN', "As Wood", ""), ('STONE', "As Stone", ""), ('IRON', "As Iron", ""), ('DIAMOND', "As Diamond", ""), ('NETHERITE', "As Netherite", "")),
                   "What it can take from the ground")
    shot: bpy.props.PointerProperty(type=bpy.types.Object, name="Projectile", poll=_has_shape, update=_changed,
                                    description="An object of the scene, its front towards -Y: it is not seen in the hand, it flies")
    shot_damage: _number("Damage of the Projectile", 9.0, 0.0, 1000.0)
    shot_speed: _number("Speed (blocks/s)", 40.0, 1.0, 300.0)
    shot_gravity: _number("Gravity", 10.0, 0.0, 100.0, "How fast it falls (blocks/s2): 20 for an arrow, 0 for a straight ray")
    shot_explosion: _number("Explosion", 0.0, 0.0, 10.0, "How strong it explodes where it lands: 4 for a TNT")
    shot_count: _whole("Shots at Once", 1, 1, 24)
    shot_spread: _number("Spread (degrees)", 0.0, 0.0, 90.0)
    cooldown: _number("Every (s)", 0.6, 0.05, 60.0, "The time between two shots")
    ammo: bpy.props.StringProperty(name="Ammunition", default="", update=_changed, description="An item of the game that each shot takes (minecraft:arrow), or nothing")


class BlenderMineAttack(bpy.types.PropertyGroup):
    name: bpy.props.StringProperty(name="Name", default="Attack", update=_changed)
    kind: _choice("What it Does", 'STRIKE', (('STRIKE', "Strikes", "What is in front of it, within reach"), ('SLAM', "Hits the Ground", "Everything around, thrown upwards"),
                                             ('CHARGE', "Charges", "Rushes at its target and hurts what it touches"), ('SHOOT', "Shoots", "An object of the scene, at its target"),
                                             ('SUMMON', "Calls for Help", "Creatures of the game appear around it")))
    action: bpy.props.PointerProperty(type=bpy.types.Action, name="Action", update=_animated, description="Plays while it attacks")
    damage: _number("Damage", 6.0, 0.0, 1000.0)
    reach: _number("Reach", 4.0, 0.5, 64.0, "Up to how far, in blocks, its target may be")
    every: _number("Every (s)", 4.0, 0.2, 600.0, "The time before it may do it again")
    moment: _number("Touches After (s)", 0.5, 0.0, 30.0, "The moment of the Action when it hurts")
    phase: _whole("From Phase", 1, 1, 9, "Only from this phase on")
    push: _number("Push", 1.0, 0.0, 10.0)
    shot: bpy.props.PointerProperty(type=bpy.types.Object, name="Projectile", poll=_has_shape, update=_changed, description="An object of the scene, its front towards -Y")
    count: _whole("How Many", 1, 1, 24)
    explosion: _number("Explosion", 0.0, 0.0, 10.0)
    creature: bpy.props.StringProperty(name="Creature", default="minecraft:zombie", update=_changed)


class BlenderMinePhase(bpy.types.PropertyGroup):
    below: _number("Below", 50.0, 0.0, 100.0, "The phase begins when it has less of its life than this", subtype='PERCENTAGE')
    speed: _number("Speed", 1.3, 0.1, 10.0, "Times that of the first phase")
    damage: _number("Damage", 1.3, 0.1, 10.0, "Times that of the first phase")
    haste: _number("Attacks", 1.3, 0.1, 10.0, "How much more often it attacks than in the first phase")
    text: bpy.props.StringProperty(name="Says", default="", update=_changed, description="Told to those who fight it when the phase begins")


COLORS = tuple((c, c.capitalize(), "") for c in ('RED', 'PINK', 'PURPLE', 'BLUE', 'GREEN', 'YELLOW', 'WHITE'))


class BlenderMineBoss(bpy.types.PropertyGroup):
    on: bpy.props.BoolProperty(name="Boss", default=False, update=_animated, description="A creature with the look of the scene, that fights")
    title: bpy.props.StringProperty(name="Name", default="", update=_changed, description="Over its bar of life; nothing for the name of the scene")
    mob: bpy.props.StringProperty(name="Creature", default="minecraft:husk", update=_changed, description="The creature of the game that it is inside: how it walks and whom it hunts")
    health: _number("Health", 200.0, 1.0, 100000.0, "In half hearts: 20 for a player, 300 for the Wither")
    armor: _number("Armor", 6.0, 0.0, 30.0)
    damage: _number("Damage", 6.0, 0.0, 1000.0, "When it touches, without any attack of the list")
    speed: _number("Speed", 1.0, 0.0, 10.0, "Times that of the creature")
    firm: _number("Holds its Ground", 0.8, 0.0, 1.0, "Knockback resistance: 1 when nothing pushes it")
    color: _choice("Bar", 'RED', COLORS)
    trigger: _choice("Comes", 'NEAR', (('NEAR', "When a Player is Near", "Where the scene is"), ('COMMAND', "Command Only", "/blenmine boss <scene>")))
    radius: _number("Distance", 12.0, 1.0, 128.0)
    again: _number("Comes Again After (s)", 0.0, 0.0, 86400.0, "0: beaten once and for all")
    loot: bpy.props.StringProperty(name="Leaves", default="diamond 5, experience_bottle 16", update=_changed, description="Items and how many, between commas")
    sound: bpy.props.StringProperty(name="Hurt Sound", default="", update=_changed, description="A sound of the game when it is hurt (minecraft:entity.iron_golem.hurt)")
    dark: bpy.props.BoolProperty(name="Darkens the Sky", default=False, update=_changed)
    attacks: bpy.props.CollectionProperty(type=BlenderMineAttack)
    attack: bpy.props.IntProperty()
    phases: bpy.props.CollectionProperty(type=BlenderMinePhase)
    phase: bpy.props.IntProperty()


def clip(attack):
    """What the clip of an attack is called in the game."""
    return "attack:" + attack.name


def boss_actions(scene):
    boss = scene.blendermine_boss
    return {clip(a): a.action for a in boss.attacks if a.action is not None} if boss.on else {}


bake.MORE_CLIPS.append(boss_actions)


def projectiles(scene):
    """The objects that fly: they are no part of who has them."""
    weapon, boss = scene.blendermine_weapon, scene.blendermine_boss
    found = {weapon.shot.name_full} if weapon.on and weapon.kind == 'SHOOT' and weapon.shot is not None else set()
    return found | ({a.shot.name_full for a in boss.attacks if a.kind == 'SHOOT' and a.shot is not None} if boss.on else set())


@extras.producer("weapon")
def _weapon(scene, _depsgraph):
    w = scene.blendermine_weapon
    if not w.on:
        return None
    recipe = [getattr(scene.blendermine_recipe, "slot_%d" % i).strip() for i in range(9)]
    shoots = w.kind == 'SHOOT'
    made = {"name": scene.name, "weapon": w.kind.lower(), "recipe": recipe, "count": 1, "damage": round(w.damage, 3), "speed": round(w.speed, 3),
            "reach": round(w.reach, 3), "knockback": round(w.knockback, 3), "fire": round(w.fire, 2), "swing": round(w.swing, 3), "durability": w.durability,
            "dig": round(w.dig, 2), "level": w.level.lower()}
    if shoots and w.shot is not None:
        made.update(shot=w.shot.name_full, shot_damage=round(w.shot_damage, 3), shot_speed=round(w.shot_speed, 3), shot_gravity=round(w.shot_gravity, 3),
                    explosion=round(w.shot_explosion, 2), shots=w.shot_count, spread=round(w.shot_spread, 2), cooldown=round(w.cooldown, 3), ammo=w.ammo.strip())
    return made


def _loot(text):
    out = []
    for one in text.split(","):
        words = one.split()
        if words:
            out.append([words[0], int(words[1]) if len(words) > 1 and words[1].isdigit() else 1])
    return out


@extras.producer("boss")
def _boss(scene, _depsgraph):
    b = scene.blendermine_boss
    if not b.on:
        return None
    attacks = []
    for a in b.attacks:
        one = {"name": a.name, "clip": clip(a), "do": a.kind.lower(), "damage": round(a.damage, 3), "reach": round(a.reach, 3), "every": round(a.every, 3),
               "moment": round(a.moment, 3), "phase": a.phase, "push": round(a.push, 3), "many": a.count, "seconds": 0.0}
        if a.action is not None:
            one["seconds"] = round((a.action.frame_range[1] - a.action.frame_range[0] + 1) / (scene.render.fps / scene.render.fps_base), 3)
        if a.kind == 'SHOOT' and a.shot is not None:
            one.update(shot=a.shot.name_full, explosion=round(a.explosion, 2))
        if a.kind == 'SUMMON':
            one["creature"] = a.creature.strip()
        attacks.append(one)
    phases = [{"below": round(p.below / 100, 4), "speed": round(p.speed, 3), "damage": round(p.damage, 3), "haste": round(p.haste, 3), "text": p.text}
              for p in sorted(b.phases, key=lambda p: -p.below)]
    return {"name": b.title.strip() or scene.name, "mob": b.mob.strip() or "minecraft:husk", "health": round(b.health, 2), "armor": round(b.armor, 2),
            "damage": round(b.damage, 2), "speed": round(b.speed, 3), "firm": round(b.firm, 3), "color": b.color.lower(), "trigger": b.trigger.lower(),
            "radius": round(b.radius, 2), "again": round(b.again, 2), "loot": _loot(b.loot), "sound": b.sound.strip(), "dark": bool(b.dark),
            "attacks": attacks, "phases": phases}


# ---------------------------------------------------------------- panels


class BLENDERMINE_PT_weapon(bpy.types.Panel):
    bl_label = "Blenmine: Weapon or Tool"
    bl_idname = "BLENDERMINE_PT_weapon"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "scene"
    bl_options = {'DEFAULT_CLOSED'}

    def draw_header(self, context):
        self.layout.prop(context.scene.blendermine_weapon, "on", text="")

    def draw(self, context):
        w, layout = context.scene.blendermine_weapon, self.layout
        layout.use_property_split = True
        layout.active = w.on
        layout.label(text=tr("La main tient l'origine, la lame va vers le haut (+Z)", "The hand holds the origin, the blade goes up (+Z)"), icon='INFO')
        layout.prop(w, "kind", text=tr("Sorte", "Kind"))
        col = layout.column(align=True)
        col.prop(w, "damage", text=tr("Dégâts", "Damage"))
        col.prop(w, "speed", text=tr("Coups par seconde", "Strikes per Second"))
        col.prop(w, "reach", text=tr("Portée", "Reach"))
        col.prop(w, "knockback", text=tr("Recul", "Knockback"))
        col.prop(w, "fire", text=tr("Met le feu (s)", "Sets Fire (s)"))
        col.prop(w, "swing", text=tr("Durée du coup (s)", "Swing (s)"))
        col.prop(w, "durability", text=tr("Solidité", "Durability"))
        layout.label(text=tr("Une Action ou un marqueur « attaque » est joué pendant le coup", "An Action or a marker named attack plays with the strike"), icon='ACTION')
        if w.kind in {'PICKAXE', 'AXE', 'SHOVEL'}:
            col = layout.column(align=True)
            col.prop(w, "dig", text=tr("Vitesse de minage", "Digging Speed"))
            col.prop(w, "level", text=tr("Mine comme", "Digs"))
        if w.kind == 'SHOOT':
            box = layout.box()
            box.prop(w, "shot", text=tr("Projectile", "Projectile"))
            col = box.column(align=True)
            col.prop(w, "shot_damage", text=tr("Dégâts", "Damage"))
            col.prop(w, "shot_speed", text=tr("Vitesse", "Speed"))
            col.prop(w, "shot_gravity", text=tr("Gravité", "Gravity"))
            col.prop(w, "shot_explosion", text=tr("Explosion", "Explosion"))
            col.prop(w, "shot_count", text=tr("Tirs à la fois", "Shots at Once"))
            col.prop(w, "shot_spread", text=tr("Dispersion", "Spread"))
            col.prop(w, "cooldown", text=tr("Toutes les (s)", "Every (s)"))
            col.prop(w, "ammo", text=tr("Munition", "Ammunition"))
        layout.label(text=tr("Recette :", "Recipe:"))
        grid = layout.grid_flow(row_major=True, columns=3, even_columns=True, align=True)
        for i in range(9):
            grid.prop(context.scene.blendermine_recipe, "slot_%d" % i, text="")
        layout.label(text=tr("En jeu : /blenmine weapon \"<nom de la scène>\"", "In the game: /blenmine weapon \"<name of the scene>\""), icon='CONSOLE')


class BLENDERMINE_OT_boss_list(bpy.types.Operator):
    """Adds or removes an attack or a phase"""
    bl_idname = "blendermine.boss_list"
    bl_label = "Edit the Boss"
    bl_options = {'REGISTER', 'UNDO'}
    which: bpy.props.EnumProperty(items=(('attack', "Attack", ""), ('phase', "Phase", "")))
    remove: bpy.props.BoolProperty()

    def execute(self, context):
        boss = context.scene.blendermine_boss
        items = boss.attacks if self.which == 'attack' else boss.phases
        if self.remove:
            items.remove(getattr(boss, self.which))
            setattr(boss, self.which, max(0, min(getattr(boss, self.which), len(items) - 1)))
        else:
            one = items.add()
            if self.which == 'attack':
                names = {a.name for a in items}
                one.name = next(n for n in (tr("Attaque %d", "Attack %d") % i for i in range(1, 1000)) if n not in names)
            else:
                one.below = 50.0 / len(items)
            setattr(boss, self.which, len(items) - 1)
        _animated(None, None)
        return {'FINISHED'}


class BLENDERMINE_UL_attacks(bpy.types.UIList):
    def draw_item(self, _context, layout, _data, item, _icon, _active, _property):
        layout.prop(item, "name", text="", emboss=False, icon='ACTION' if item.action else 'DOT')
        layout.label(text=layout.enum_item_name(item, "kind", item.kind))


class BLENDERMINE_UL_phases(bpy.types.UIList):
    def draw_item(self, _context, layout, _data, item, _icon, _active, _property):
        layout.label(text="< %g %%" % item.below)


class BLENDERMINE_PT_boss(bpy.types.Panel):
    bl_label = "Blenmine: Boss"
    bl_idname = "BLENDERMINE_PT_boss"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "scene"
    bl_options = {'DEFAULT_CLOSED'}

    def draw_header(self, context):
        self.layout.prop(context.scene.blendermine_boss, "on", text="")

    def _list(self, layout, boss, kind, which, title):
        layout.label(text=title)
        row = layout.row()
        row.template_list(kind, "", boss, which + "s", boss, which, rows=3)
        col = row.column(align=True)
        col.operator("blendermine.boss_list", text="", icon='ADD').which = which
        op = col.operator("blendermine.boss_list", text="", icon='REMOVE')
        op.which, op.remove = which, True
        items = getattr(boss, which + "s")
        return items[getattr(boss, which)] if 0 <= getattr(boss, which) < len(items) else None

    def draw(self, context):
        b, layout = context.scene.blendermine_boss, self.layout
        layout.use_property_split = True
        layout.active = b.on
        layout.prop(b, "title", text=tr("Nom", "Name"))
        col = layout.column(align=True)
        col.prop(b, "mob", text=tr("Créature", "Creature"))
        col.prop(b, "health", text=tr("Vie", "Health"))
        col.prop(b, "armor", text=tr("Armure", "Armor"))
        col.prop(b, "damage", text=tr("Dégâts au contact", "Damage"))
        col.prop(b, "speed", text=tr("Vitesse", "Speed"))
        col.prop(b, "firm", text=tr("Tient bon", "Holds its Ground"))
        col = layout.column(align=True)
        col.prop(b, "color", text=tr("Barre de vie", "Bar"))
        col.prop(b, "dark", text=tr("Assombrit le ciel", "Darkens the Sky"))
        col.prop(b, "sound", text=tr("Son quand il a mal", "Hurt Sound"))
        col = layout.column(align=True)
        col.prop(b, "trigger", text=tr("Arrive", "Comes"))
        if b.trigger == 'NEAR':
            col.prop(b, "radius", text=tr("Distance", "Distance"))
            col.prop(b, "again", text=tr("Revient après (s)", "Comes Again After (s)"))
        col.prop(b, "loot", text=tr("Laisse", "Leaves"))
        a = self._list(layout, b, "BLENDERMINE_UL_attacks", "attack", tr("Attaques", "Attacks"))
        if a is not None:
            col = layout.column(align=True)
            col.prop(a, "kind", text=tr("Que fait-elle", "What it Does"))
            col.prop(a, "action", text="Action")
            col.prop(a, "moment", text=tr("Touche après (s)", "Touches After (s)"))
            col.prop(a, "reach", text=tr("Portée", "Reach"))
            col.prop(a, "every", text=tr("Toutes les (s)", "Every (s)"))
            col.prop(a, "phase", text=tr("Dès la phase", "From Phase"))
            if a.kind != 'SUMMON':
                col.prop(a, "damage", text=tr("Dégâts", "Damage"))
                col.prop(a, "push", text=tr("Recul", "Push"))
            if a.kind == 'SHOOT':
                col.prop(a, "shot", text="Projectile")
                col.prop(a, "explosion", text="Explosion")
            if a.kind == 'SUMMON':
                col.prop(a, "creature", text=tr("Créature", "Creature"))
            if a.kind in {'SHOOT', 'SUMMON'}:
                col.prop(a, "count", text=tr("Combien", "How Many"))
        p = self._list(layout, b, "BLENDERMINE_UL_phases", "phase", tr("Phases (en plus de la première)", "Phases (after the first)"))
        if p is not None:
            col = layout.column(align=True)
            col.prop(p, "below", text=tr("Sous", "Below"))
            col.prop(p, "speed", text=tr("Vitesse ×", "Speed ×"))
            col.prop(p, "damage", text=tr("Dégâts ×", "Damage ×"))
            col.prop(p, "haste", text=tr("Attaques ×", "Attacks ×"))
            col.prop(p, "text", text=tr("Dit", "Says"))
        layout.label(text=tr("En jeu : /blenmine boss \"<nom de la scène>\"", "In the game: /blenmine boss \"<name of the scene>\""), icon='CONSOLE')


_CLASSES = (BlenderMineWeapon, BlenderMineAttack, BlenderMinePhase, BlenderMineBoss, BLENDERMINE_OT_boss_list, BLENDERMINE_UL_attacks, BLENDERMINE_UL_phases,
            BLENDERMINE_PT_weapon, BLENDERMINE_PT_boss)


def register():
    BLENDERMINE_PT_boss.bl_label = tr("Blenmine : boss", "Blenmine: Boss")
    BLENDERMINE_PT_weapon.bl_label = tr("Blenmine : arme ou outil", "Blenmine: Weapon or Tool")
    for cls in _CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Scene.blendermine_weapon = bpy.props.PointerProperty(type=BlenderMineWeapon)
    bpy.types.Scene.blendermine_boss = bpy.props.PointerProperty(type=BlenderMineBoss)


def unregister():
    del bpy.types.Scene.blendermine_weapon
    del bpy.types.Scene.blendermine_boss
    for cls in reversed(_CLASSES):
        bpy.utils.unregister_class(cls)
