# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""What a scene does in the game, beyond being seen (extras.py sends each kind):

- clips: actions or markers named after what a creature does (walk, attack, jump, death...), baked after the timeline
  (bake.py); a creature with the look of the scene plays the one it does (Worn.java);
- look: how big a creature with the look of the scene is, to be touched (Hitboxes.java);
- item: the scene as an item of survival: its recipe, how many, whether it is solid (SceneItems.java);
- cutscene: the camera of the scene takes the view of the player, with fades and subtitles (Cutscenes.java);
- particles: particle systems of Blender emit particles of Minecraft (SceneParticles.java).
"""
import math
import random

import bpy
import numpy as np

from . import bake, extras, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


# ---------------------------------------------------------------- creatures


@extras.producer("clips")
def _clips(scene, _depsgraph):
    if not bake.CLIPS:
        return None
    clips = {kind: list(span) for kind, span in bake.CLIPS.items()}
    clips["fps"] = round(scene.render.fps / scene.render.fps_base / bake.frame_step(scene), 4)
    return {"clips": clips}


def _bounds(scene, depsgraph):
    """The box of what the scene shows, in its axes: (low, high) or None."""
    low, high = np.full(3, np.inf), np.full(3, -np.inf)
    from . import combat
    flies = combat.projectiles(scene)
    for key, _mesh, obj, matrix in sync.instances(depsgraph):
        if key in flies:
            continue
        corners = np.array([matrix @ __import__("mathutils").Vector(c) for c in obj.bound_box])
        low, high = np.minimum(low, corners.min(axis=0)), np.maximum(high, corners.max(axis=0))
    return None if not np.isfinite(low).all() else (low, high)


@extras.producer("look")
def _look(scene, depsgraph):
    if not scene.blendermine_hitbox:
        return None
    box = _bounds(scene, depsgraph)
    if box is None:
        return None
    low, high = box
    # the origin is at the feet, in the middle: as wide as the widest side, as high as the top
    width = float(max(high[0] - low[0], high[1] - low[1]))
    return {"hitbox": [round(max(width, 0.1), 3), round(float(max(high[2], 0.1)), 3)]}


# ---------------------------------------------------------------- survival


@extras.producer("item")
def _item(scene, _depsgraph):
    if not scene.blendermine_item:
        return None
    recipe = [getattr(scene.blendermine_recipe, "slot_%d" % i).strip() for i in range(9)]
    return {"recipe": recipe, "count": int(scene.blendermine_item_count), "solid": bool(scene.blendermine_item_solid), "name": scene.name}


# ---------------------------------------------------------------- cutscenes


class _CameraSampler:
    """Where the camera of the scene is at each baked frame, and its field of view."""
    def __init__(self):
        self.track = None
        self._now = None

    def begin(self, scene, frames, fps):
        self._now = ([], [], fps) if scene.camera is not None else None

    def add(self, scene, depsgraph, index, frame):
        if self._now is not None and scene.camera is not None:
            camera = scene.camera.evaluated_get(depsgraph)
            self._now[0].append([round(v, 5) for row in camera.matrix_world for v in row])
            self._now[1].append(round(math.degrees(_vertical(camera, scene)), 3))

    def end(self, scene):
        self.track, self._now = self._now, None


def _vertical(camera, scene):
    data = camera.data
    if data.type != 'PERSP':
        return math.radians(70)
    width, height = scene.render.resolution_x * scene.render.pixel_aspect_x, scene.render.resolution_y * scene.render.pixel_aspect_y
    fit = data.sensor_fit if data.sensor_fit != 'AUTO' else ('HORIZONTAL' if width >= height else 'VERTICAL')
    if fit == 'VERTICAL':
        return data.angle_y
    return 2 * math.atan(math.tan(data.angle_x / 2) * height / max(width, 1))


_camera_sampler = _CameraSampler()
bake.SAMPLERS.append(_camera_sampler)


def _subtitles(scene):
    """The text strips of the sequencer, as subtitles: start and end in seconds from the first frame, and the text."""
    editor = scene.sequence_editor
    if editor is None:
        return []
    fps = scene.render.fps / scene.render.fps_base
    strips = editor.strips_all if hasattr(editor, "strips_all") else editor.sequences_all
    out = []
    for strip in strips:
        if strip.type == 'TEXT' and not strip.mute and strip.text.strip():
            out.append([round((strip.frame_final_start - scene.frame_start) / fps, 3), round((strip.frame_final_end - scene.frame_start) / fps, 3), strip.text])
    return sorted(out)


@extras.producer("cutscene")
def _cutscene(scene, depsgraph):
    if not scene.blendermine_cutscene or scene.camera is None:
        return None
    fps = scene.render.fps / scene.render.fps_base
    track = _camera_sampler.track
    if track is not None and track[0] and len({tuple(m) for m in track[0]}) > 1:
        matrices, fov, rate = track
    else:
        camera = scene.camera.evaluated_get(depsgraph)
        matrices, fov, rate = [[round(v, 5) for row in camera.matrix_world for v in row]], [round(math.degrees(_vertical(camera, scene)), 3)], fps
    duration = max((scene.frame_end - scene.frame_start + 1) / fps, 0.1)
    return {"cameras": matrices, "fov": fov, "fps": round(rate, 4), "duration": round(duration, 3), "subtitles": _subtitles(scene),
            "fade": [round(scene.blendermine_cutscene_fade_in, 3), round(scene.blendermine_cutscene_fade_out, 3)],
            "trigger": scene.blendermine_cutscene_trigger.lower(), "radius": round(scene.blendermine_cutscene_radius, 2),
            "once": bool(scene.blendermine_cutscene_once)}


# ---------------------------------------------------------------- particles


PARTICLES = (
    ('NONE', "None", "Blender's particles stay in Blender"),
    ('minecraft:smoke', "Smoke", ""), ('minecraft:large_smoke', "Large Smoke", ""), ('minecraft:campfire_cosy_smoke', "Campfire Smoke", ""),
    ('minecraft:flame', "Flame", ""), ('minecraft:soul_fire_flame', "Soul Flame", ""), ('minecraft:lava', "Lava", ""),
    ('minecraft:electric_spark', "Sparks", ""), ('minecraft:firework', "Firework", ""), ('minecraft:crit', "Crit", ""),
    ('minecraft:falling_water', "Rain (falling water)", ""), ('minecraft:dripping_water', "Dripping Water", ""), ('minecraft:snowflake', "Snow", ""),
    ('minecraft:bubble', "Bubbles", ""), ('minecraft:cloud', "Cloud", ""), ('minecraft:end_rod', "End Rod", ""), ('minecraft:heart', "Hearts", ""),
    ('minecraft:note', "Notes", ""), ('minecraft:portal', "Portal", ""), ('minecraft:enchant', "Enchant", ""), ('minecraft:cherry_leaves', "Petals", ""),
    ('minecraft:dust', "Dust (color of the material)", "Colored dust, with the color of the emitter's material"),
)


def _points(obj, depsgraph, count=256):
    """Places on the surface of an emitter, as many as its area deserves, with their normals: in the axes of the scene."""
    evaluated = obj.evaluated_get(depsgraph)
    mesh = evaluated.to_mesh()
    try:
        mesh.calc_loop_triangles()
        tris = len(mesh.loop_triangles)
        if tris == 0:
            return [], []
        corners = np.empty(tris * 3, dtype=np.int32)
        mesh.loop_triangles.foreach_get("vertices", corners)
        co = np.empty(len(mesh.vertices) * 3, dtype=np.float32)
        mesh.vertices.foreach_get("co", co)
        co = co.reshape(-1, 3)
        a, b, c = co[corners[0::3]], co[corners[1::3]], co[corners[2::3]]
        normals = np.cross(b - a, c - a)
        areas = np.linalg.norm(normals, axis=1)
        if areas.sum() <= 0:
            return [], []
        rng = np.random.default_rng(len(obj.name))
        picked = rng.choice(tris, size=count, p=areas / areas.sum())
        u, v = rng.random(count), rng.random(count)
        flip = u + v > 1
        u[flip], v[flip] = 1 - u[flip], 1 - v[flip]
        places = a[picked] + (b[picked] - a[picked]) * u[:, None] + (c[picked] - a[picked]) * v[:, None]
        n = normals[picked] / np.maximum(areas[picked][:, None], 1e-9)
        matrix = np.array(evaluated.matrix_world, dtype=np.float32)
        places = places @ matrix[:3, :3].T + matrix[:3, 3]
        n = n @ np.linalg.inv(matrix[:3, :3])
        n /= np.maximum(np.linalg.norm(n, axis=1)[:, None], 1e-9)
        return np.round(places, 3).ravel().tolist(), np.round(n, 3).ravel().tolist()
    finally:
        evaluated.to_mesh_clear()


@extras.producer("particles")
def _particles(scene, depsgraph):
    emitters = []
    fps = scene.render.fps / scene.render.fps_base
    for obj in scene.objects:
        if obj.type != 'MESH' or not obj.visible_get():
            continue
        for system in obj.particle_systems:
            settings = system.settings
            kind = getattr(settings, "blendermine_particle", 'NONE')
            if kind == 'NONE' or settings.type != 'EMITTER':
                continue
            places, normals = _points(obj, depsgraph)
            if not places:
                continue
            span = max((settings.frame_end - settings.frame_start) / fps, 1 / fps)
            color = [1.0, 1.0, 1.0]
            material = obj.active_material
            if material is not None:
                color = [round(v, 3) for v in material.diffuse_color[:3]]
            gravity = settings.effector_weights.gravity * (1.0 if scene.use_gravity else 0.0)
            emitters.append({
                "object": obj.name_full, "particle": kind, "rate": round(min(settings.count / span, 400.0), 3),
                "start": round((settings.frame_start - scene.frame_start) / fps, 3), "end": round((settings.frame_end - scene.frame_start) / fps, 3),
                "life": round(settings.lifetime / fps, 3), "normal": round(settings.normal_factor, 3), "random": round(settings.factor_random, 3),
                "gravity": round(gravity, 3), "size": round(settings.particle_size, 3), "color": color, "loop": bool(scene.blendermine_particles_loop),
                "places": places, "normals": normals,
            })
    return {"emitters": emitters} if emitters else None


# ---------------------------------------------------------------- panels


class BlenderMineRecipe(bpy.types.PropertyGroup):
    pass


for _i in range(9):
    BlenderMineRecipe.__annotations__["slot_%d" % _i] = bpy.props.StringProperty(
        name="", default="", description="An item of Minecraft (minecraft:oak_planks), a tag (#minecraft:planks), or nothing",
        update=lambda self, context: setattr(sync.state, "dirty", True))


class BLENDERMINE_PT_gameplay(bpy.types.Panel):
    bl_label = "Blenmine: Game"
    bl_idname = "BLENDERMINE_PT_gameplay"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "scene"
    bl_options = {'DEFAULT_CLOSED'}

    def draw(self, context):
        scene = context.scene
        layout = self.layout
        layout.use_property_split = True
        box = layout.box()
        box.label(text=tr("Créature à l'apparence de la scène", "Creature with the Look of the Scene"), icon='OUTLINER_OB_ARMATURE')
        box.prop(scene, "blendermine_hitbox", text=tr("Taille des coups selon le modèle", "Hitbox Follows the Model"))
        box.label(text=tr("Actions ou marqueurs : marche, course, attaque, saut, mort, repos, blessé, nage",
                          "Actions or markers: walk, run, attack, jump, death, idle, hurt, swim"))
        if bake.CLIPS:
            box.label(text=tr("Joués en jeu : ", "Played in game: ") + ", ".join(sorted(bake.CLIPS)), icon='CHECKMARK')
        box = layout.box()
        box.label(text=tr("Objet de survie", "Survival Item"), icon='PACKAGE')
        box.prop(scene, "blendermine_item", text=tr("La scène est un objet", "The Scene is an Item"))
        if scene.blendermine_item:
            grid = box.grid_flow(row_major=True, columns=3, even_columns=True, align=True)
            for i in range(9):
                grid.prop(scene.blendermine_recipe, "slot_%d" % i, text="")
            box.prop(scene, "blendermine_item_count", text=tr("Nombre fabriqué", "Count Made"))
            box.prop(scene, "blendermine_item_solid", text=tr("Solide une fois posée", "Solid Once Placed"))
        box = layout.box()
        box.label(text=tr("Cinématique", "Cutscene"), icon='CAMERA_DATA')
        box.prop(scene, "blendermine_cutscene", text=tr("La caméra prend la vue du joueur", "The Camera Takes the Player's View"))
        if scene.blendermine_cutscene:
            box.prop(scene, "blendermine_cutscene_trigger", text=tr("Déclencheur", "Trigger"))
            if scene.blendermine_cutscene_trigger == 'NEAR':
                box.prop(scene, "blendermine_cutscene_radius", text=tr("Distance", "Distance"))
            box.prop(scene, "blendermine_cutscene_once", text=tr("Une seule fois par joueur", "Once per Player"))
            box.prop(scene, "blendermine_cutscene_fade_in", text=tr("Fondu d'ouverture (s)", "Fade In (s)"))
            box.prop(scene, "blendermine_cutscene_fade_out", text=tr("Fondu de fermeture (s)", "Fade Out (s)"))
            box.label(text=tr("Sous-titres : les bandes de texte du Video Sequencer", "Subtitles: the text strips of the Video Sequencer"), icon='INFO')
        layout.prop(scene, "blendermine_particles_loop", text=tr("Particules en boucle", "Particles Loop"))


class BLENDERMINE_PT_particle(bpy.types.Panel):
    bl_label = "Minecraft"
    bl_idname = "BLENDERMINE_PT_particle"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "particle"

    @classmethod
    def poll(cls, context):
        return context.particle_system is not None

    def draw(self, context):
        layout = self.layout
        layout.use_property_split = True
        layout.prop(context.particle_system.settings, "blendermine_particle", text=tr("Particule de Minecraft", "Minecraft Particle"))


_CLASSES = (BlenderMineRecipe, BLENDERMINE_PT_gameplay, BLENDERMINE_PT_particle)


def _changed(_self, _context):
    sync.state.dirty = True


def register():
    BLENDERMINE_PT_gameplay.bl_label = tr("Blenmine : jeu", "Blenmine: Game")
    for cls in _CLASSES:
        bpy.utils.register_class(cls)
    Scene = bpy.types.Scene
    Scene.blendermine_hitbox = bpy.props.BoolProperty(name="Hitbox Follows the Model", default=True, update=_changed,
                                                      description="A creature with the look of this scene is touched where the scene is, not where the mob would be")
    Scene.blendermine_item = bpy.props.BoolProperty(name="Survival Item", default=False, update=_changed,
                                                    description="The scene can be crafted, placed with a right click and taken back by sneaking and right clicking it")
    Scene.blendermine_recipe = bpy.props.PointerProperty(type=BlenderMineRecipe)
    Scene.blendermine_item_count = bpy.props.IntProperty(name="Count", default=1, min=1, max=64, update=_changed)
    Scene.blendermine_item_solid = bpy.props.BoolProperty(name="Solid", default=True, update=_changed,
                                                          description="Once placed, nobody walks through it, as if each object had the Collision physics")
    Scene.blendermine_cutscene = bpy.props.BoolProperty(name="Cutscene", default=False, update=_changed,
                                                        description="The active camera of the scene, along the timeline, takes the view of the player")
    Scene.blendermine_cutscene_trigger = bpy.props.EnumProperty(
        name="Trigger", default='NEAR', update=_changed,
        items=(('NEAR', "A Player Comes Near", ""), ('REDSTONE', "Redstone Under the Scene", "A powered block under the origin of the scene"),
               ('COMMAND', "Command Only", "/blenmine cutscene <scene>")))
    Scene.blendermine_cutscene_radius = bpy.props.FloatProperty(name="Distance", default=8.0, min=1.0, max=128.0, update=_changed)
    Scene.blendermine_cutscene_once = bpy.props.BoolProperty(name="Once", default=True, update=_changed)
    Scene.blendermine_cutscene_fade_in = bpy.props.FloatProperty(name="Fade In", default=0.8, min=0.0, max=10.0, update=_changed)
    Scene.blendermine_cutscene_fade_out = bpy.props.FloatProperty(name="Fade Out", default=0.8, min=0.0, max=10.0, update=_changed)
    Scene.blendermine_particles_loop = bpy.props.BoolProperty(name="Particles Loop", default=True, update=_changed,
                                                              description="The particles of the scene come again each time its timeline starts again")
    bpy.types.ParticleSettings.blendermine_particle = bpy.props.EnumProperty(name="Minecraft Particle", items=PARTICLES, default='NONE', update=_changed)


def unregister():
    del bpy.types.ParticleSettings.blendermine_particle
    for name in ("blendermine_hitbox", "blendermine_item", "blendermine_recipe", "blendermine_item_count", "blendermine_item_solid",
                 "blendermine_cutscene", "blendermine_cutscene_trigger", "blendermine_cutscene_radius", "blendermine_cutscene_once",
                 "blendermine_cutscene_fade_in", "blendermine_cutscene_fade_out", "blendermine_particles_loop"):
        delattr(bpy.types.Scene, name)
    for cls in reversed(_CLASSES):
        bpy.utils.unregister_class(cls)
