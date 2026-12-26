# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The water of Minecraft, as the World of the scene wants it: the settings in the World tab, all of which take keyframes,
what Minecraft is told of them (`Water.java`), and the same water in the MC viewports.

The waves are the same sum in Minecraft, for who sees them and who floats on them (`WaterState.java`, `water.glsl`), and
here in the material of the blocks of water."""
import math

import bpy
import numpy as np
from bpy.app.handlers import persistent

from . import extract, link, sync, terrain, textures

# each wave next to the longest: its length, its share of the height, how far it turns from the wind
WAVES = ((1.0, 0.40, 0.0), (0.71, 0.23, 0.55), (0.47, 0.16, -0.75), (0.31, 0.10, 1.15), (0.21, 0.07, -0.4), (0.13, 0.04, 0.95))
GROWN = ("phase", "ripple", "drift_x", "drift_y")
MATERIAL = "Minecraft Water"


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(_self, _context):
    sync.state.dirty = True


def _number(name, default, low, high, soft=None, text="", low_soft=None, **more):
    return bpy.props.FloatProperty(name=name, default=default, min=low, max=high, soft_max=soft if soft is not None else high,
                                   soft_min=low_soft if low_soft is not None else low,
                                   description=text, update=_changed, **more)


def _image_changed(self, _context):
    if self.texture is not None and self.source == 'MINECRAFT':
        self.source = 'IMAGE'
    _changed(self, _context)


class BlenderMineWater(bpy.types.PropertyGroup):
    enabled: bpy.props.BoolProperty(name="Change the Water of Minecraft", default=False, update=_changed,
                                    description="The water of the Minecraft world looks and behaves as set here")
    area: bpy.props.EnumProperty(name="Where", default='WORLD', update=_changed, options=set(), items=(
        ('WORLD', tr("Partout", "Everywhere"), "All the water of this dimension"),
        ('RADIUS', tr("Autour de la scène", "Around the Scene"), "Only the water near the origin of the scene")))
    radius: bpy.props.FloatProperty(name="Distance", default=48.0, min=4.0, max=2000.0, soft_max=300.0, options=set(), update=_changed,
                                    description="How far from the origin of the scene, in blocks")
    keep_pack: bpy.props.BoolProperty(name="Leave It to the Shader Pack", default=False, options=set(), update=_changed,
                                      description="With a shader pack (Iris), the pack draws the water as it wants: only the physics are those set here")

    realism: _number("Realism", 0.8, 0.0, 1.0, subtype='FACTOR', text="0: as Minecraft draws it. 1: transparent, with reflections and refraction")
    color: bpy.props.FloatVectorProperty(name="Color", subtype='COLOR_GAMMA', size=3, default=(0.05, 0.38, 0.48), min=0.0, max=1.0, update=_changed,
                                         description="Color of the water")
    color_mix: _number("Use This Color", 0.0, 0.0, 1.0, subtype='FACTOR', text="0: the color that the biome gives to the water. 1: the one chosen here")
    opacity: _number("Opacity", 0.7, 0.0, 1.0, subtype='FACTOR', text="0.7 is the water of Minecraft")
    clarity: _number("Clarity", 16.0, 0.1, 500.0, 64.0, text="Through how many blocks of water one can see")
    roughness: _number("Roughness", 0.05, 0.0, 1.0, subtype='FACTOR', text="How blurred the reflections are")
    metallic: _number("Metallic", 0.0, 0.0, 1.0, subtype='FACTOR', text="1: liquid metal")
    reflection: _number("Reflections", 1.0, 0.0, 2.0, text="How much it mirrors what is around")
    refraction: _number("Refraction", 1.0, 0.0, 4.0, 2.0, text="How much what is under it is bent")
    glow: bpy.props.FloatVectorProperty(name="Glow", subtype='COLOR_GAMMA', size=3, default=(0.2, 0.9, 0.6), min=0.0, max=1.0, update=_changed,
                                        description="Color of the light the water gives")
    glow_strength: _number("Glow Strength", 0.0, 0.0, 1.0, subtype='FACTOR', text="The water shines by itself, even at night")
    foam: _number("Foam", 0.5, 0.0, 1.0, subtype='FACTOR', text="On the crests of the waves and at the shore")
    caustics: _number("Light on the Ground", 0.5, 0.0, 2.0, 1.0, text="The moving net of light that the sun throws under water")
    ripples: _number("Ripples", 0.5, 0.0, 2.0, 1.0, text="Small waves that only bend the light")
    ripple_scale: _number("Ripple Size", 1.0, 0.05, 50.0, 5.0, text="In blocks")

    material: bpy.props.PointerProperty(type=bpy.types.Material, name="Material", update=_changed,
                                        description="A material of Blender for the water: its color, image, roughness, metal, opacity and emission")
    material_image: bpy.props.PointerProperty(type=bpy.types.Image, name="Painted Material", update=_changed)
    source: bpy.props.EnumProperty(name="Texture", default='MINECRAFT', update=_changed, options=set(), items=(
        ('MINECRAFT', "Minecraft", "The texture of the resource packs"), ('IMAGE', "Image", "An image of this project"), ('NONE', tr("Aucune", "None"), "A plain color")))
    texture: bpy.props.PointerProperty(type=bpy.types.Image, name="Image", update=_image_changed)
    texture_b: bpy.props.PointerProperty(type=bpy.types.Image, name="Second Image", update=_changed,
                                         description="The texture may turn into this one")
    texture_blend: _number("Second Image", 0.0, 0.0, 1.0, subtype='FACTOR', text="From the first texture to the second one")
    texture_mix: _number("Texture Strength", 1.0, 0.0, 1.0, subtype='FACTOR')
    texture_scale: _number("Texture Size", 1.0, 0.05, 500.0, 32.0, text="In blocks")

    wave_height: _number("Height", 0.0, 0.0, 1e5, 50.0, text="From hollow to crest, in blocks, far from the shore and over deep water. Type any number: there is no limit")
    wave_length: _number("Length", 12.0, 1.0, 1e5, 300.0, text="From crest to crest, in blocks")
    wave_speed: _number("Speed", 1.0, 0.0, 10.0, 3.0, text="1: as fast as on a real sea")
    wave_direction: bpy.props.FloatProperty(name="Direction", subtype='ANGLE', default=0.0, update=_changed, description="Where they go, from the X axis")
    wave_spread: _number("Disorder", 0.5, 0.0, 1.0, subtype='FACTOR', text="0: all in the same direction")
    choppiness: _number("Choppiness", 0.5, 0.0, 1.0, subtype='FACTOR', text="Sharper crests, flatter hollows")
    flood: _number("Flood", 60.0, 0.0, 96.0, text="How far waves higher than 2 blocks go over the land, in blocks from the sea. 0: they stop at the shore")
    destruction: _number("Destruction", 1.0, 0.0, 100.0, 5.0, text="How strong high waves are against glass, plants, leaves, wool and wood. 0: they break nothing. "
                         "Blocks come back when the timeline goes back")
    keep: bpy.props.BoolProperty(name="Hollows Keep the Water", default=True, update=_changed,
                                 description="Pools, craters, caves and cellars that a wave has filled stay full once it is gone")
    gap: _number("Holes Ignored", 0.15, 0.0, 1.0, text="A mesh with no hole wider than this is closed: no water gets in. In blocks")
    level: _number("Level", 0.0, -0.85, 1.0, text="Tide, in blocks. Over 0.1, the shore stays where it is")

    wave_push: _number("Waves Push", 1.0, -20.0, 20.0, 5.0, low_soft=-5.0, text="How much waves take along boats and what floats. Less than 0: they draw it towards where they come from")
    buoyancy: _number("Buoyancy", 1.0, 0.0, 4.0, text="1: as in Minecraft. 0: everything sinks. 2: everything floats up")
    viscosity: _number("Viscosity", 1.0, 0.3, 20.0, 8.0, text="1: as in Minecraft. More: thick as honey")
    current: _number("Current", 0.0, 0.0, 20.0, 8.0, text="In blocks a second")
    current_direction: bpy.props.FloatProperty(name="Current Direction", subtype='ANGLE', default=0.0, update=_changed, description="From the X axis")
    flow: _number("Spreading", 1.0, 0.0, 1.0, subtype='FACTOR', text="How fast water spreads from its source. 0: it does not. It places real blocks")
    damage: _number("Damage", 0.0, -20.0, 20.0, 10.0, text="Half hearts a second for who is in it. Less than 0: it heals")
    solid: bpy.props.BoolProperty(name="Walk on It", default=False, update=_changed, description="The surface holds who comes from above")
    breathable: bpy.props.BoolProperty(name="Breathable", default=False, update=_changed, description="Nobody drowns in it")


ANIMATED = ("enabled", "realism", "color", "color_mix", "opacity", "clarity", "roughness", "metallic", "reflection", "refraction", "glow", "glow_strength",
            "foam", "caustics", "ripples", "ripple_scale", "texture_blend", "texture_mix", "texture_scale", "wave_height", "wave_length", "wave_speed",
            "wave_direction", "wave_spread", "choppiness", "flood", "destruction", "keep", "gap", "level", "wave_push", "buoyancy", "viscosity", "current", "current_direction", "flow",
            "damage", "solid", "breathable")
PLAIN = ("realism", "opacity", "clarity", "roughness", "metallic", "reflection", "refraction", "foam", "caustics", "ripples", "ripple_scale", "texture_blend",
         "texture_mix", "texture_scale", "wave_height", "wave_length", "wave_speed", "wave_spread", "choppiness", "flood", "gap", "level", "wave_push", "buoyancy",
         "viscosity", "current", "flow", "damage")

PRESETS = {
    "minecraft": (("Minecraft", "Minecraft"), {"realism": 0.0}),
    "lake": (("Lac calme", "Calm Lake"), {"realism": 1.0, "color": (0.04, 0.30, 0.36), "color_mix": 0.7, "clarity": 18.0, "wave_height": 0.12, "wave_length": 7.0,
                                          "ripples": 0.35, "foam": 0.2}),
    "ocean": (("Océan", "Ocean"), {"realism": 1.0, "color": (0.02, 0.22, 0.36), "color_mix": 0.85, "clarity": 14.0, "wave_height": 1.1, "wave_length": 18.0,
                                   "ripples": 0.6, "foam": 0.6}),
    "storm": (("Tempête", "Storm"), {"realism": 1.0, "color": (0.06, 0.16, 0.20), "color_mix": 1.0, "clarity": 6.0, "wave_height": 3.2, "wave_length": 30.0,
                                     "wave_speed": 1.3, "choppiness": 1.0, "ripples": 1.0, "foam": 1.0, "wave_push": 2.0}),
    "tsunami": (("Tsunami", "Tsunami"), {"realism": 1.0, "color": (0.04, 0.17, 0.20), "color_mix": 1.0, "clarity": 5.0, "wave_height": 35.0, "wave_length": 180.0,
                                         "wave_speed": 1.5, "wave_spread": 0.15, "choppiness": 1.0, "ripples": 1.0, "ripple_scale": 2.0, "foam": 1.0,
                                         "wave_push": 2.0, "flood": 96.0}),
    "tropical": (("Lagon tropical", "Tropical Lagoon"), {"realism": 1.0, "color": (0.05, 0.72, 0.70), "color_mix": 0.9, "clarity": 45.0, "wave_height": 0.25,
                                                         "wave_length": 9.0, "ripples": 0.4, "caustics": 1.0, "foam": 0.5}),
    "swamp": (("Marécage", "Swamp"), {"realism": 0.9, "color": (0.20, 0.24, 0.08), "color_mix": 1.0, "clarity": 2.5, "ripples": 0.15, "foam": 0.0,
                                      "caustics": 0.0, "viscosity": 1.8}),
    "toxic": (("Acide", "Acid"), {"realism": 0.9, "color": (0.35, 0.85, 0.05), "color_mix": 1.0, "clarity": 4.0, "glow": (0.25, 0.75, 0.05), "glow_strength": 0.35,
                                  "ripples": 0.8, "ripple_scale": 0.6, "foam": 0.4, "damage": 4.0}),
    "mercury": (("Mercure", "Mercury"), {"realism": 1.0, "color": (0.80, 0.82, 0.85), "color_mix": 1.0, "metallic": 1.0, "roughness": 0.04, "ripples": 0.3,
                                         "wave_height": 0.1, "wave_length": 8.0, "foam": 0.0, "buoyancy": 3.0, "viscosity": 1.5}),
    "frozen": (("Gelée", "Frozen"), {"realism": 1.0, "color": (0.62, 0.82, 0.92), "color_mix": 0.9, "opacity": 0.85, "clarity": 5.0, "roughness": 0.35, "ripples": 0.15,
                                     "wave_speed": 0.0, "foam": 0.0, "caustics": 0.0, "solid": True, "flow": 0.0}),
    "magic": (("Source magique", "Magic Spring"), {"realism": 1.0, "color": (0.45, 0.25, 0.95), "color_mix": 1.0, "clarity": 10.0, "glow": (0.45, 0.25, 0.95),
                                                   "glow_strength": 0.4, "ripples": 0.5, "wave_height": 0.15, "damage": -2.0, "breathable": True, "buoyancy": 2.0}),
}


# ---------------------------------------------------------------- what Minecraft is told


def of(scene):
    """The settings of a scene, or None."""
    world = scene.world if scene is not None else None
    return world.blendermine_water if world is not None else None


def _curves(world):
    """The keyframes of the settings: data path and index -> curve."""
    found = {}
    animation = world.animation_data if world is not None else None
    if animation is None:
        return found
    actions = [(animation.action, animation.action_slot)] if animation.action is not None else []
    actions += [(strip.action, strip.action_slot) for track in animation.nla_tracks for strip in track.strips if strip.action is not None]
    for action, slot in actions:
        for layer in action.layers:
            for strip in layer.strips:
                bag = strip.channelbag(slot) if slot is not None else None
                for curve in bag.fcurves if bag is not None else ():
                    if curve.data_path.startswith("blendermine_water."):
                        found[curve.data_path[18:], curve.array_index] = curve
    for curve in animation.drivers:
        if curve.data_path.startswith("blendermine_water."):
            found[curve.data_path[18:], curve.array_index] = curve
    return found


def animated(scene):
    """Something of the water changes with the timeline."""
    water = of(scene)
    if water is None:
        return False
    if _curves(scene.world):
        return True
    material = water.material
    for data in (material, material.node_tree) if material is not None else ():
        if data is not None and data.animation_data is not None and (data.animation_data.action is not None or len(data.animation_data.drivers)):
            return True
    return False


def wanted(scene):
    water = of(scene)
    return water is not None and (water.enabled or ("enabled", 0) in _curves(scene.world))


def phase_rate(length, speed):
    """Radians a second of the longest wave: as `Water.phaseRate`."""
    return speed * math.sqrt(9.81 * 2 * math.pi / max(length, 0.5))


def _rates(get):
    angle = get("current_direction")
    return (phase_rate(get("wave_length"), get("wave_speed")), get("wave_speed"), get("current") * math.cos(angle), get("current") * math.sin(angle))


_table = (None, None)


def grown(scene, frame):
    """What has gone by since the first frame: the waves do not jump when their speed changes."""
    global _table
    water, curves = of(scene), _curves(scene.world)
    fps = scene.render.fps / scene.render.fps_base
    moving = {name: curves[name, 0] for name in ("wave_length", "wave_speed", "current", "current_direction") if (name, 0) in curves}
    if not moving:
        return tuple(rate * frame / fps for rate in _rates(lambda name: getattr(water, name)))
    key = (sync.state.revision, scene.name_full, scene.frame_start, scene.frame_end, fps)
    if _table[0] != key:
        sums = np.zeros((scene.frame_end - scene.frame_start + 2, 4))
        for index in range(1, len(sums)):
            at = scene.frame_start + index - 0.5
            rates = _rates(lambda name: moving[name].evaluate(at) if name in moving else getattr(water, name))
            sums[index] = sums[index - 1] + np.array(rates) / fps
        _table = (key, sums)
    sums = _table[1]
    place = min(max(frame - scene.frame_start, 0.0), len(sums) - 1.0)
    low = min(int(place), len(sums) - 2)
    return tuple(sums[low] + (sums[low + 1] - sums[low]) * (place - low))


def values(scene, depsgraph, frame):
    """(numbers by name, image, second image, sharp pixels) of the settings as they are evaluated now."""
    water = scene.world.evaluated_get(depsgraph).blendermine_water
    original = of(scene)
    out = {name: float(getattr(water, name)) for name in PLAIN}
    out.update({"break": float(water.destruction)}, keep=float(water.keep))
    out.update(enabled=float(water.enabled), solid=float(water.solid), breathable=float(water.breathable), keep_pack=float(original.keep_pack),
               radius=original.radius if original.area == 'RADIUS' else 0.0, color_mix=float(water.color_mix),
               wave_direction=math.degrees(water.wave_direction), current_direction=math.degrees(water.current_direction))
    out.update(zip(("color_r", "color_g", "color_b"), map(float, water.color)))
    out.update(zip(("glow_r", "glow_g", "glow_b"), (float(c) * water.glow_strength for c in water.glow)))
    out.update(zip(GROWN, map(float, grown(scene, frame))))
    image = original.texture if original.source == 'IMAGE' else None
    second, sharp, source = original.texture_b, False, original.source
    if original.material is not None:
        info, found = extract.material_info(original.material.evaluated_get(depsgraph))
        if textures.worked_out(original.material) and original.material_image is not None:
            found = original.material_image
            info["color"][:3] = [1.0, 1.0, 1.0]
        source, image, sharp = ('IMAGE', found.original, info["nearest"]) if found is not None else ('NONE', None, False)
        out.update(zip(("color_r", "color_g", "color_b"), info["color"]))
        out.update(zip(("glow_r", "glow_g", "glow_b"), (max(a, b) for a, b in zip(info["emission"], (out["glow_r"], out["glow_g"], out["glow_b"])))))
        out.update(color_mix=1.0, roughness=info["roughness"], metallic=info["metallic"], opacity=out["opacity"] * info["color"][3])
    if source == 'IMAGE' and (image is None or image.size[0] == 0):
        source, image = 'NONE', None
    if source == 'IMAGE' and original.material is None:
        # an image has its own colours: the biome does not tint it, only the chosen colour does
        mix = out["color_mix"]
        out.update({name: 1.0 - mix + mix * out[name] for name in ("color_r", "color_g", "color_b")}, color_mix=1.0)
    return out, source, image, second, sharp


_sent = None


def send(scene, depsgraph, again):
    """With each change of the scene: the water of the moment."""
    global _sent, _flow, _flow_key
    if not wanted(scene):
        if _sent is not None and not again:
            link.send({"type": "water", "names": [], "values": []})
            link.send({"type": "flow", "frames": 0})
        _sent = _flow = _flow_key = None
        return
    numbers, source, image, second, sharp = values(scene, depsgraph, scene.frame_current_final)
    image = image if image is not None and sync._send_image(image) else None
    second = second if second is not None and second.size[0] and sync._send_image(second) else None
    message = {"type": "water", "names": list(numbers), "values": [round(v, 6) for v in numbers.values()], "source": source,
               "texture": image.name_full if image else "", "texture_b": second.name_full if second else "", "nearest": sharp}
    if again or message != _sent:
        _sent = message
        link.send(message)
    _send_flow(scene, numbers, again)


_flow = None       # what Minecraft has of the timeline, and what it was made of
_flow_key = None


def _at(scene, base, curves, frame):
    """The numbers of `values` at a frame, from the keyframes alone: the scene is not evaluated for it."""
    out, water = dict(base), of(scene)
    glow = None
    for (name, index), curve in curves.items():
        if name not in ANIMATED:
            continue
        value = curve.evaluate(frame)
        if name in {"enabled", "keep", "solid", "breathable"}:
            out[name] = float(value > 0.5)
        elif name == "destruction":
            out["break"] = value
        elif name in {"wave_direction", "current_direction"}:
            out[name] = math.degrees(value)
        elif name == "color":
            if water.material is None and water.source != 'IMAGE':
                out["color_" + "rgb"[index]] = value
        elif name in {"glow", "glow_strength"}:
            glow = glow or [*water.glow, water.glow_strength]
            glow[index if name == "glow" else 3] = value
        elif water.material is None or name not in {"color_mix", "roughness", "metallic", "opacity"}:
            out[name] = value
    if glow is not None and water.material is None:
        out.update(zip(("glow_r", "glow_g", "glow_b"), (c * glow[3] for c in glow[:3])))
    out.update(zip(GROWN, grown(scene, frame)))
    return out


def _moves(obj, seen=()):
    """It is not always at the same place, or does not always have the same shape."""
    def animated(data):
        animation = data.animation_data if data is not None else None
        return animation is not None and (animation.action is not None or len(animation.drivers) or any(len(track.strips) for track in animation.nla_tracks))
    if obj is None or obj in seen:
        return False
    shape = getattr(obj.data, "shape_keys", None) if obj.data is not None else None
    if animated(obj) or animated(obj.data) or animated(shape) or obj.rigid_body is not None or any(not c.mute for c in obj.constraints):
        return True
    for modifier in obj.modifiers:
        if modifier.type in {'CLOTH', 'SOFT_BODY', 'WAVE', 'OCEAN', 'FLUID', 'DYNAMIC_PAINT'} or modifier.type in {'ARMATURE', 'HOOK', 'CURVE', 'LATTICE', 'MESH_DEFORM'} \
                and _moves(modifier.object, (*seen, obj)):
            return True
    return _moves(obj.parent, (*seen, obj))


def _send_flow(scene, base, again):
    """All of the timeline, when its waves may pass the shore: what they fill and break at a frame depends on those before."""
    global _flow, _flow_key
    from . import bake
    curves = _curves(scene.world)
    key = (sync.state.revision, scene.name_full, scene.frame_start, scene.frame_end, scene.render.fps, scene.render.fps_base)
    if key == _flow_key and not again:
        return
    _flow_key = key
    keyed = {place: curve for place, curve in curves.items() if hasattr(curve, "keyframe_points") and len(curve.keyframe_points)}
    step = bake.frame_step(scene)
    frames = range(scene.frame_start, scene.frame_end + 1, step)
    rows = [_at(scene, base, keyed, frame) for frame in frames]
    floods = rows and (max(row["wave_height"] for row in rows) > 2.0 or max(row["level"] for row in rows) > 0.12) and max(row["flood"] for row in rows) > 0.0
    if not floods:
        if _flow is not None:
            link.send({"type": "flow", "frames": 0})
        _flow = None
        return
    names = list(rows[0])
    data = np.array([[row[name] for name in names] for row in rows], dtype="<f4")
    changing = [i for i, name in enumerate(names) if name in GROWN or np.ptp(data[:, i]) > 1e-6]
    blob = data[:, changing].tobytes()
    message = {"type": "flow", "frames": len(rows), "start": scene.frame_start, "step": step, "fps": scene.render.fps / scene.render.fps_base / step,
               "names": names, "values": [round(float(v), 6) for v in data[0]], "source": _sent["source"], "texture": _sent["texture"], "texture_b": _sent["texture_b"],
               "nearest": _sent["nearest"], "changing": [names[i] for i in changing], "moving": [obj.name_full for obj in scene.objects if _moves(obj)]}
    if again or (message, blob) != _flow:
        _flow = (message, blob)
        link.send(message, blob)


class Samples:
    """The water during a bake, frame by frame."""

    def __init__(self, scene):
        self.scene = scene if wanted(scene) and animated(scene) else None
        self.rows = []

    def add(self, depsgraph, frame):
        if self.scene is not None:
            self.rows.append(values(self.scene, depsgraph, frame)[0])

    def pack(self):
        """(names, bytes) of what changes."""
        if len(self.rows) < 2:
            return [], b""
        names = [name for name in self.rows[0] if name not in {"radius", "keep_pack"}]
        data = np.array([[row[name] for name in names] for row in self.rows], dtype="<f4")
        changing = [i for i, name in enumerate(names) if name in GROWN or np.ptp(data[:, i]) > 1e-6]
        if all(names[i] in GROWN for i in changing):
            return [], b""  # nothing but time: Minecraft knows how it goes by
        return [names[i] for i in changing], data[:, changing].tobytes()


# ---------------------------------------------------------------- the same water in the MC viewports


class Clock:
    """The time of the waves when Minecraft draws the game with Blender: it comes from there (`mc_water`)."""
    game = None


def _direction(angle):
    """From the scene to the blocks of the world, whose east is X and north is Y here."""
    matrix = terrain.state.origin[0]
    return angle - math.atan2(matrix[1][0], matrix[0][0])


def _follow(tree, numbers):
    """The numbers of the material, at this moment."""
    nodes = tree.nodes
    matrix, base = terrain.state.origin
    size = matrix.to_scale().x
    clock = Clock.game or [numbers[name] for name in GROWN]
    length, height = max(0.5, numbers["wave_length"]), numbers["wave_height"] * 0.5
    total = sum(share for _, share, _ in WAVES)
    for index, (short, share, turn) in enumerate(WAVES):
        angle = _direction(math.radians(numbers["wave_direction"])) + turn * numbers["wave_spread"]
        k = 2 * math.pi / (length * short)
        x, y = k * math.cos(angle), k * math.sin(angle)
        phase = (x * base[0] - y * base[2] - clock[0] / math.sqrt(short)) % (2 * math.pi)
        _set(nodes["Wave %d" % index], (x, y, 0.0))
        _set(nodes["Phase %d" % index], phase)
        _set(nodes["Height %d" % index], height * share / total)
        _set(nodes["Steep %d" % index], (-x / size, -y / size, 0.0))
    _set(nodes["Sharp"], 0.25 * min(max(numbers["choppiness"], 0.0), 1.0))
    _set(nodes["Sharp 2"], 0.5 * min(max(numbers["choppiness"], 0.0), 1.0))
    _set(nodes["Level"], min(numbers["level"], 0.1))
    _set(nodes["Tide"], max(numbers["level"] - 0.1, 0.0))
    scene = terrain._scene()
    fps = scene.render.fps / scene.render.fps_base
    _set(nodes["Story"], Clock.game[4] if Clock.game else (scene.frame_current_final - scene.frame_start) / fps)
    # the ripples and the texture drift with the current
    turn = _direction(0.0)
    drift = (clock[2] * math.cos(turn) - clock[3] * math.sin(turn), clock[2] * math.sin(turn) + clock[3] * math.cos(turn))
    scale = 1.0 / max(numbers["texture_scale"], 0.01)
    _put(nodes["Place"].inputs["Location"], ((base[0] - drift[0]) * scale % 1.0, (-base[2] - drift[1]) * scale % 1.0, 0.0))
    _put(nodes["Place"].inputs["Scale"], (scale, scale, scale))
    small = 1.0 / max(numbers["ripple_scale"], 0.05)
    _put(nodes["Ripples place"].inputs["Location"], ((base[0] - drift[0]) * small % 1000.0, (-base[2] - drift[1]) * small % 1000.0, clock[1] * 0.6 % 1000.0))
    _put(nodes["Ripples place"].inputs["Scale"], (small, small, small))
    _set(nodes["Ripples"], 0.12 * numbers["ripples"] * numbers["realism"])


def _put(socket, value):
    """Only when it changes: EEVEE would start its image again."""
    now = socket.default_value
    if abs(now - value) > 1e-6 if isinstance(value, (int, float)) else any(abs(a - b) > 1e-6 for a, b in zip(now, value)):
        sync.state.world_touched = True
        socket.default_value = value


def _set(node, value):
    """The number, or the vector, that a node of `_waves` holds."""
    _put(node.outputs[0] if node.type == 'VALUE' else node.inputs[node["socket"]], value)


def _look(tree, numbers, source):
    """The colours of our own material."""
    nodes = tree.nodes
    linear, glow = ([((c + 0.055) / 1.055) ** 2.4 if c > 0.04045 else c / 12.92 for c in (numbers[name + end] for end in ("_r", "_g", "_b"))]
                    for name in ("color", "glow"))
    realism, metal = numbers["realism"], numbers["metallic"]
    _put(nodes["Own color"].inputs[0], numbers["color_mix"])
    _put(nodes["Own color"].inputs[7], (*linear, 1.0))
    if source != 'NONE':
        _put(nodes["Texture strength"].inputs[0], numbers["texture_mix"] * (1.0 - 0.65 * realism if source == 'MINECRAFT' else 1.0))
    cover = min(numbers["opacity"] / 0.7, 1.0 / 0.7)
    solid = max(metal, min(max((numbers["opacity"] - 0.7) / 0.3, 0.0), 1.0))
    _set(nodes["Depth rate"], 1.8 * min(cover, 1.0) / max(numbers["clarity"], 0.1))
    _set(nodes["Depth share"], realism * (1.0 - solid))
    _set(nodes["Depth flat"], 0.7 * (1.0 - realism) * cover * (1.0 - solid) + solid)
    height = numbers["wave_height"]
    calm = min(max((height - 0.1) / 0.9, 0.0), 1.0)
    _set(nodes["Foam"], numbers["foam"] * 1.6 * realism)
    _set(nodes["Foam crest"], 1.0 / max(height * 0.5, 0.01))
    _set(nodes["Foam high"], calm * calm * (3.0 - 2.0 * calm))
    if "Second texture" in nodes:
        _put(nodes["Second texture"].inputs[0], min(max(numbers["texture_blend"], 0.0), 1.0))
    for name in ("Rough", "Rough cycles"):
        if name in nodes:
            _put(nodes[name].inputs[2], max(numbers["roughness"], 0.02) * realism + 0.08 * (1.0 - realism))
    for node in nodes:
        if node.type == 'BSDF_PRINCIPLED':
            _put(node.inputs["Metallic"], metal)
            if not node.inputs["Emission Color"].is_linked:
                _put(node.inputs["Emission Color"], (*glow, 1.0))


def _value(nodes, name):
    node = nodes.new("ShaderNodeValue")
    node.name = name
    return node


def _waves(tree):
    """Nodes: the height of the surface, and its direction. Returns (displacement, normal)."""
    nodes, links, math_ = tree.nodes, tree.links, terrain._math
    root = nodes.new("ShaderNodeTexCoord")
    root.object = bpy.data.objects.get(terrain.COLLECTION)
    place = root.outputs["Object"]
    glow = nodes.new("ShaderNodeVertexColor")
    glow.layer_name = "Glow"
    open_ = glow.outputs["Alpha"]
    axes = nodes.new("ShaderNodeSeparateXYZ")
    links.new(place, axes.inputs[0])
    # the corners of the surface move, those at the bottom of a block do not
    follows = math_(nodes, links, 'NUMBER', 'GREATER_THAN', math_(nodes, links, 'NUMBER', 'FRACT', axes.outputs[2]), 0.05)
    sharp, sharp2 = _value(nodes, "Sharp").outputs[0], _value(nodes, "Sharp 2").outputs[0]
    height, slope = 0.0, (0.0, 0.0, 0.0)
    for index in range(len(WAVES)):
        dot = nodes.new("ShaderNodeVectorMath")
        dot.operation, dot.name, dot["socket"] = 'DOT_PRODUCT', "Wave %d" % index, 1
        links.new(place, dot.inputs[0])
        angle = math_(nodes, links, 'NUMBER', 'ADD', dot.outputs["Value"], _value(nodes, "Phase %d" % index).outputs[0])
        twice = math_(nodes, links, 'NUMBER', 'MULTIPLY', angle, 2.0)
        high = _value(nodes, "Height %d" % index).outputs[0]
        up = math_(nodes, links, 'NUMBER', 'ADD', math_(nodes, links, 'NUMBER', 'COSINE', angle),
                   math_(nodes, links, 'NUMBER', 'MULTIPLY', math_(nodes, links, 'NUMBER', 'COSINE', twice), sharp))
        height = math_(nodes, links, 'NUMBER', 'ADD', height, math_(nodes, links, 'NUMBER', 'MULTIPLY', up, high))
        side = math_(nodes, links, 'NUMBER', 'ADD', math_(nodes, links, 'NUMBER', 'SINE', angle),
                     math_(nodes, links, 'NUMBER', 'MULTIPLY', math_(nodes, links, 'NUMBER', 'SINE', twice), sharp2))
        side = math_(nodes, links, 'NUMBER', 'MULTIPLY', side, high)
        steep = nodes.new("ShaderNodeVectorMath")
        steep.operation, steep.name, steep["socket"] = 'SCALE', "Steep %d" % index, 0
        links.new(side, steep.inputs["Scale"])
        slope = math_(nodes, links, 'VECTOR', 'ADD', slope, steep.outputs[0])
    tide = math_(nodes, links, 'NUMBER', 'ADD', height, _value(nodes, "Tide").outputs[0])
    level = _value(nodes, "Level").outputs[0]
    lifted, held, less = _held(tree, math_(nodes, links, 'NUMBER', 'MULTIPLY', tide, open_), level)
    lifted = math_(nodes, links, 'NUMBER', 'ADD', lifted, level)
    held = math_(nodes, links, 'NUMBER', 'ADD', held, level)
    lifted, open_, seen = _flooded(tree, axes.outputs[2], lifted, held, less, follows, open_)
    move = nodes.new("ShaderNodeCombineXYZ")
    links.new(lifted, move.inputs[2])
    # normal = up - slope, with the small waves
    still = nodes.new("ShaderNodeNewGeometry")
    scaled = nodes.new("ShaderNodeVectorMath")
    scaled.operation = 'SCALE'
    links.new(slope, scaled.inputs[0])
    links.new(open_, scaled.inputs["Scale"])
    turn = nodes.new("ShaderNodeVectorTransform")
    turn.vector_type, turn.convert_from, turn.convert_to = 'VECTOR', 'OBJECT', 'WORLD'
    links.new(scaled.outputs[0], turn.inputs[0])
    tops = nodes.new("ShaderNodeSeparateXYZ")
    links.new(still.outputs["True Normal"], tops.inputs[0])
    # the true normal is the one of the moved surface, face by face: the waves give a smoother one; the sides keep theirs
    flat = math_(nodes, links, 'NUMBER', 'GREATER_THAN', math_(nodes, links, 'NUMBER', 'ABSOLUTE', tops.outputs[2]), 0.2)
    way = math_(nodes, links, 'NUMBER', 'MULTIPLY', flat, math_(nodes, links, 'NUMBER', 'SIGN', tops.outputs[2]))
    tilt, side = nodes.new("ShaderNodeVectorMath"), nodes.new("ShaderNodeVectorMath")
    tilt.operation = side.operation = 'SCALE'
    links.new(math_(nodes, links, 'VECTOR', 'SUBTRACT', (0.0, 0.0, 1.0), turn.outputs[0]), tilt.inputs[0])
    links.new(way, tilt.inputs["Scale"])
    links.new(still.outputs["True Normal"], side.inputs[0])
    links.new(math_(nodes, links, 'NUMBER', 'SUBTRACT', 1.0, flat), side.inputs["Scale"])
    normal = math_(nodes, links, 'VECTOR', 'NORMALIZE', math_(nodes, links, 'VECTOR', 'ADD', tilt.outputs[0], side.outputs[0]))
    small = nodes.new("ShaderNodeMapping")
    small.name = "Ripples place"
    links.new(place, small.inputs["Vector"])
    noise = nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 1.6
    noise.inputs["Detail"].default_value = 2.0
    links.new(small.outputs[0], noise.inputs["Vector"])
    bump = nodes.new("ShaderNodeBump")
    links.new(noise.outputs[0], bump.inputs["Height"])
    links.new(normal, bump.inputs["Normal"])
    links.new(_value(nodes, "Ripples").outputs[0], bump.inputs["Distance"])
    crest = math_(nodes, links, 'NUMBER', 'MULTIPLY', height, open_)
    return move.outputs[0], bump.outputs[0], place, math_(nodes, links, 'NUMBER', 'MULTIPLY', seen, _dry(tree)), crest


def _held(tree, up, level):
    """The water of the world keeps a part of its depth, and what the sea does not reach has no high waves: the same as
    `WaterState.held`. Returns (how far the waves go up, the same for that water, how steep they still are on it)."""
    nodes, links, math_ = tree.nodes, tree.links, terrain._math

    def number(operation, *values):
        return math_(nodes, links, 'NUMBER', operation, *values)

    room, parts = nodes.new("ShaderNodeAttribute"), nodes.new("ShaderNodeSeparateXYZ")
    room.attribute_name = "Room"
    links.new(room.outputs["Vector"], parts.inputs[0])
    most = number('MAXIMUM', number('ADD', parts.outputs[0], number('MULTIPLY', number('MINIMUM', level, 0.0), 0.6)), 1e-3)
    size = number('ABSOLUTE', up)
    free = number('MULTIPLY', number('GREATER_THAN', up, 0.0), number('LESS_THAN', parts.outputs[1], 0.5))
    free = number('MAXIMUM', free, number('LESS_THAN', size, number('MULTIPLY', most, 0.5)))
    less = number('EXPONENT', number('SUBTRACT', 1.0, number('DIVIDE', number('MULTIPLY', size, 2.0), most)))
    held = number('MULTIPLY', number('MULTIPLY', number('SIGN', up), most), number('SUBTRACT', 1.0, number('MULTIPLY', less, 0.5)))
    kept = number('SUBTRACT', 1.0, free)
    return (up, number('ADD', number('MULTIPLY', up, free), number('MULTIPLY', held, kept)),
            number('ADD', free, number('MULTIPLY', number('MINIMUM', less, 1.0), kept)))


def _flooded(tree, z, lifted, held, less, follows, open_):
    """Where a flood brings the water: the same as in `water.vsh`. Returns (how far a corner goes up, how much of the waves there
    is, whether the water is there)."""
    nodes, links, math_ = tree.nodes, tree.links, terrain._math

    def number(operation, *values):
        return math_(nodes, links, 'NUMBER', operation, *values)

    hold, room = nodes.new("ShaderNodeAttribute"), nodes.new("ShaderNodeAttribute")
    hold.attribute_name, room.attribute_name = "Hold", "Room"
    stays, rises, between = nodes.new("ShaderNodeSeparateXYZ"), hold.outputs["Alpha"], nodes.new("ShaderNodeSeparateXYZ")
    links.new(hold.outputs["Vector"], stays.inputs[0])
    links.new(room.outputs["Vector"], between.inputs[0])
    flood = number('GREATER_THAN', rises, 0.0)
    wall = number('MULTIPLY', flood, number('LESS_THAN', between.outputs[1], -1.5e5))
    wave = number('ADD', between.outputs[2], lifted)
    comes = number('ADD', stays.outputs[1], number('MULTIPLY', rises, number('SUBTRACT', _value(nodes, "Story").outputs[0], stays.outputs[2])))
    # once a hollow is full, the wave goes over it
    over = number('MAXIMUM', number('SUBTRACT', comes, stays.outputs[0]), 0.0)
    faster = number('MAXIMUM', number('SUBTRACT', number('DIVIDE', 24.0, number('MAXIMUM', rises, 1e-6)), 1.0), 0.0)
    comes = number('ADD', comes, number('MULTIPLY', number('MULTIPLY', over, faster), number('GREATER_THAN', stays.outputs[0], -5e4)))
    level = number('MINIMUM', number('MAXIMUM', wave, stays.outputs[0]), comes)

    def choose(yes, no, which):
        return number('ADD', number('MULTIPLY', yes, which), number('MULTIPLY', no, number('SUBTRACT', 1.0, which)))

    up = choose(choose(0.0, number('SUBTRACT', level, z), wall), number('MULTIPLY', held, follows), flood)
    still = number('GREATER_THAN', number('ABSOLUTE', number('SUBTRACT', level, wave)), 0.05)  # what stays in a hollow has no waves
    moving = number('MULTIPLY', number('MULTIPLY', open_, choose(1.0, less, flood)), number('SUBTRACT', 1.0, number('MULTIPLY', flood, still)))
    wet = number('MULTIPLY', number('GREATER_THAN', level, number('ADD', between.outputs[0], 0.04)), number('LESS_THAN', level, number('ADD', between.outputs[1], 0.02)))
    return up, moving, choose(choose(number('LESS_THAN', z, level), wet, wall), 1.0, flood)


HULLS = 4  # as many closed things have no water in them in the MC viewports: the nearest
_hulls = {}
CUBES, HULL = "Minecraft Cubes", "Minecraft Hull "


def _dry(tree):
    """0 inside of what is closed (HullView.java): an image of its cubes, layer by layer, in the axes of an object."""
    nodes, links, math_ = tree.nodes, tree.links, terrain._math

    def number(operation, *values, **more):
        return math_(nodes, links, 'NUMBER', operation, *values, **more)

    out = 1.0
    for index in range(HULLS):
        axes = nodes.new("ShaderNodeTexCoord")
        axes.name = "Hull %d" % index
        cubes = math_(nodes, links, 'VECTOR', 'SUBTRACT', axes.outputs["Object"], (0.0, 0.0, 0.0), name="Hull %d from" % index)
        cubes = math_(nodes, links, 'VECTOR', 'MULTIPLY', cubes, (0.0, 0.0, 0.0), name="Hull %d side" % index)
        # from 0 to 1 in its box
        share = nodes.new("ShaderNodeSeparateXYZ")
        links.new(math_(nodes, links, 'VECTOR', 'MULTIPLY', cubes, (0.0, 0.0, 0.0), name="Hull %d size" % index), share.inputs[0])
        inside = 1.0
        for axis in range(3):
            inside = number('MULTIPLY', inside, number('COMPARE', share.outputs[axis], 0.5, 0.499))
        at = nodes.new("ShaderNodeSeparateXYZ")
        links.new(cubes, at.inputs[0])
        layer = number('FLOOR', at.outputs[2])
        across, wide, deep, row = (_value(nodes, "Hull %d %s" % (index, name)).outputs[0] for name in ("across", "wide", "deep", "row"))
        u = number('ADD', number('MULTIPLY', number('FLOORED_MODULO', layer, across), wide), at.outputs[0])
        v = number('ADD', number('ADD', number('MULTIPLY', number('FLOOR', number('DIVIDE', layer, across)), deep), at.outputs[1]), row)
        place = nodes.new("ShaderNodeCombineXYZ")
        links.new(u, place.inputs[0])
        links.new(v, place.inputs[1])
        image = nodes.new("ShaderNodeTexImage")
        image.name, image.interpolation, image.extension = "Hull %d image" % index, 'Closest', 'CLIP'
        links.new(math_(nodes, links, 'VECTOR', 'MULTIPLY', place.outputs[0], (1.0, 1.0, 0.0), name="Hull %d pixel" % index), image.inputs["Vector"])
        closed = number('MULTIPLY', inside, number('GREATER_THAN', image.outputs["Color"], 0.75))
        height = nodes.new("ShaderNodeSeparateXYZ")
        root = nodes.new("ShaderNodeTexCoord")
        root.object = bpy.data.objects.get(terrain.COLLECTION)
        links.new(root.outputs["Object"], height.inputs[0])
        closed = number('MULTIPLY', closed, number('GREATER_THAN', height.outputs[2], _value(nodes, "Hull %d water" % index).outputs[0]))
        out = number('MULTIPLY', out, number('SUBTRACT', 1.0, closed))
    return out


def _put_waves(tree):
    """Adds the waves to a material, whatever draws its surface."""
    nodes, links = tree.nodes, tree.links
    move, normal, place, seen, crest = _waves(tree)
    where = nodes.new("ShaderNodeMapping")
    where.name = "Place"
    links.new(place, where.inputs["Vector"])
    displace = nodes.new("ShaderNodeVectorDisplacement")
    displace.space = 'OBJECT'
    displace.inputs["Midlevel"].default_value = 0.0
    displace.inputs["Scale"].default_value = 1.0  # not what it is in a new node
    links.new(move, displace.inputs["Vector"])
    for node in [n for n in nodes if n.type == 'OUTPUT_MATERIAL']:
        links.new(displace.outputs[0], node.inputs["Displacement"])
        if node.inputs["Surface"].is_linked:
            nothing, mix = nodes.new("ShaderNodeBsdfTransparent"), nodes.new("ShaderNodeMixShader")
            links.new(seen, mix.inputs[0])
            links.new(nothing.outputs[0], mix.inputs[1])
            links.new(node.inputs["Surface"].links[0].from_socket, mix.inputs[2])
            links.new(mix.outputs[0], node.inputs["Surface"])
    for node in nodes:
        socket = node.inputs.get("Normal") if node.type.startswith("BSDF") else None
        if socket is not None and not socket.is_linked:
            links.new(normal, socket)
    return where.outputs[0], normal, place, crest


def _depth(tree, normal, place, crest):
    """How much of what is behind the water one still sees, by how much of it there is on the way; and the foam. The same as in water.fsh.
    Returns (opacity, foam)."""
    nodes, links, math_ = tree.nodes, tree.links, terrain._math

    def number(operation, *values, **more):
        return math_(nodes, links, 'NUMBER', operation, *values, **more)

    def smooth(low, high, value):
        t = number('DIVIDE', number('SUBTRACT', value, low), max(high - low, 1e-6), clamp=True)
        return number('MULTIPLY', number('MULTIPLY', t, t), number('SUBTRACT', 3.0, number('MULTIPLY', t, 2.0)))

    hold, room = nodes.new("ShaderNodeAttribute"), nodes.new("ShaderNodeAttribute")
    hold.attribute_name, room.attribute_name = "Hold", "Room"
    world, between, at = (nodes.new("ShaderNodeSeparateXYZ") for _ in range(3))
    links.new(hold.outputs["Vector"], world.inputs[0])
    links.new(room.outputs["Vector"], between.inputs[0])
    links.new(place, at.inputs[0])
    flood = number('GREATER_THAN', hold.outputs["Alpha"], 0.0)
    over = number('MAXIMUM', number('SUBTRACT', at.outputs[2], between.outputs[0]), 0.0)   # over the ground, where a flood is
    deep = number('ADD', number('MULTIPLY', over, flood), number('MULTIPLY', number('MAXIMUM', number('ADD', world.outputs[0], crest), 0.0), number('SUBTRACT', 1.0, flood)))
    seen_from = nodes.new("ShaderNodeNewGeometry")
    facing = nodes.new("ShaderNodeVectorMath")
    facing.operation = 'DOT_PRODUCT'
    links.new(seen_from.outputs["Incoming"], facing.inputs[0])
    links.new(normal, facing.inputs[1])
    slant = number('ABSOLUTE', facing.outputs["Value"])
    # bent by the surface: the way down is never flat
    down = number('SQRT', number('SUBTRACT', 1.0, number('DIVIDE', number('SUBTRACT', 1.0, number('MULTIPLY', slant, slant)), 1.77)))
    way = number('DIVIDE', deep, number('MAXIMUM', down, 0.3))
    lost = number('SUBTRACT', 1.0, number('EXPONENT', number('MULTIPLY', way, number('MULTIPLY', _value(nodes, "Depth rate").outputs[0], -1.0))))
    fresnel = number('POWER', number('SUBTRACT', 1.0, slant), 5.0)
    lost = number('ADD', lost, number('MULTIPLY', number('SUBTRACT', 1.0, lost), number('ADD', 0.06, number('MULTIPLY', fresnel, 0.9))))
    real = _value(nodes, "Depth share").outputs[0]
    alpha = number('ADD', number('MULTIPLY', lost, real), _value(nodes, "Depth flat").outputs[0])
    # foam: on the crests, and at the shore
    noise = nodes.new("ShaderNodeTexNoise")
    noise.name = "Foam grain"
    noise.inputs["Scale"].default_value, noise.inputs["Detail"].default_value = 1.7, 3.0
    links.new(nodes["Ripples place"].outputs[0], noise.inputs["Vector"])
    top = smooth(0.45, 1.0, number('MULTIPLY', crest, _value(nodes, "Foam crest").outputs[0]))
    top = number('MULTIPLY', top, _value(nodes, "Foam high").outputs[0])
    # under a wave that goes on over the land, there is no shore any more
    edge = number('MULTIPLY', smooth(0.55, 1.0, world.outputs[1]), number('SUBTRACT', 1.0, smooth(0.55, 1.6, crest)))
    shore = number('MAXIMUM', number('MULTIPLY', edge, number('SUBTRACT', 1.0, flood)),
                   number('MULTIPLY', number('SUBTRACT', 1.0, smooth(0.0, 0.55, over)), flood))
    white = number('MULTIPLY', number('MAXIMUM', top, number('MULTIPLY', shore, 0.85)), _value(nodes, "Foam").outputs[0])
    grain = number('ADD', noise.outputs[0], 0.12)
    foam = number('DIVIDE', number('SUBTRACT', grain, number('SUBTRACT', 1.0, white)), number('ADD', 0.2, number('MULTIPLY', white, 0.6)), clamp=True)
    foam = number('MULTIPLY', foam, number('GREATER_THAN', white, 0.02))
    foam = number('MULTIPLY', foam, 0.92)
    return number('MAXIMUM', alpha, foam, clamp=True), foam


def _own(source, image, shines, second=None):
    """The material of the water without one of the user: that of the translucent blocks, with the settings."""
    terrain._material("Translucent")
    material = terrain._own(bpy.data.materials["Minecraft Translucent"].copy())
    material.name = MATERIAL
    material["kind"] = source
    tree = material.node_tree
    nodes, links = tree.nodes, tree.links
    where, normal, place, crest = _put_waves(tree)
    alpha, foam = _depth(tree, normal, place, crest)
    texture, tint = next(n for n in nodes if n.type == 'TEX_IMAGE'), next(n for n in nodes if n.type == 'VERTEX_COLOR' and n.layer_name == "Tint")
    if source != 'MINECRAFT' and image is not None:
        texture.image, texture.interpolation, texture.extension = image, 'Linear', 'REPEAT'
        links.new(where, texture.inputs["Vector"])
    strength = nodes.new("ShaderNodeMix")
    strength.name, strength.data_type = "Texture strength", 'RGBA'
    strength.inputs[6].default_value = (0.48, 0.48, 0.48, 1.0) if source == 'MINECRAFT' else (1.0, 1.0, 1.0, 1.0)
    own = nodes.new("ShaderNodeMix")
    own.name, own.data_type = "Own color", 'RGBA'
    for old, new, socket in ((texture.outputs["Color"], strength, 7), (tint.outputs["Color"], own, 6)):
        for target in [used.to_socket for used in old.links]:
            links.new(new.outputs[2], target)
        links.new(old, new.inputs[socket])
    if source == 'NONE':
        strength.inputs[0].default_value = 0.0
    if second is not None:   # over the first, as much as the setting says
        other, blend = nodes.new("ShaderNodeTexImage"), nodes.new("ShaderNodeMix")
        other.image, other.extension = second, 'REPEAT'
        links.new(where, other.inputs["Vector"])
        blend.name, blend.data_type = "Second texture", 'RGBA'
        links.new(texture.outputs["Color"], blend.inputs[6])
        links.new(other.outputs["Color"], blend.inputs[7])
        links.new(blend.outputs[2], strength.inputs[7])
    links.new(tint.outputs["Alpha"], nodes["Lamps"].inputs[0])  # the alpha of the glow is for the waves here
    for node in nodes:
        if node.type == 'BSDF_PRINCIPLED':
            node.inputs["IOR"].default_value = 1.33
            for name in ("Alpha", "Emission Color", "Emission Strength") if shines else ("Alpha",):
                for used in list(node.inputs[name].links):
                    links.remove(used)
            links.new(alpha, node.inputs["Alpha"])
            before = node.inputs["Base Color"].links[0].from_socket
            white = nodes.new("ShaderNodeMix")
            white.data_type = 'RGBA'
            white.inputs[7].default_value = (0.82, 0.82, 0.82, 1.0)
            links.new(foam, white.inputs[0])
            links.new(before, white.inputs[6])
            links.new(white.outputs[2], node.inputs["Base Color"])
            rough = nodes.new("ShaderNodeMix")
            rough.name = "Rough" + (" cycles" if "Rough" in nodes else "")
            links.new(foam, rough.inputs[0])
            rough.inputs[3].default_value = 0.9
            links.new(rough.outputs[0], node.inputs["Roughness"])
            if shines:
                node.inputs["Emission Strength"].default_value = 1.0
            if "Specular IOR Level" in node.inputs:
                node.inputs["Specular IOR Level"].default_value = 0.5
    return material


def _of_user(original):
    """A copy of the material of the user, on the surface of the water."""
    material = terrain._own(original.copy())
    material.name = MATERIAL
    material["kind"] = "material"
    material["of"] = original.name_full
    if material.node_tree is None:
        material.use_nodes = True
    tree = material.node_tree
    before = list(tree.nodes)
    where = _put_waves(tree)[0]
    for node in before:
        if node.type.startswith("TEX_") and node.type != 'TEX_COORD' and "Vector" in node.inputs and not node.inputs["Vector"].is_linked:
            tree.links.new(where, node.inputs["Vector"])
        if node.type == 'TEX_COORD' and node.object is None:
            for target in [used.to_socket for name in ("Generated", "UV", "Object") for used in node.outputs[name].links]:
                tree.links.new(where, target)
    return material


def refresh(scene, depsgraph):
    """The water of the MC viewports follows the settings. Called with each change, and each frame."""
    if terrain.state.origin is None or bpy.data.collections.get(terrain.COLLECTION) is None:
        return
    material = bpy.data.materials.get(MATERIAL)
    if not wanted(scene):
        if material is not None:
            terrain.water_material(None)
        return
    numbers, source, image, second, _sharp = values(scene, depsgraph, scene.frame_current_final)
    if numbers["enabled"] < 0.5:
        if material is not None:
            terrain.water_material(None)
        return
    user = of(scene).material
    shines = numbers["glow_r"] + numbers["glow_g"] + numbers["glow_b"] > 0
    key = "material:%s:%d" % (user.name_full, _material_version) if user is not None else "%s:%s:%s:%d" % (source, image.name_full if image else "", second.name_full if second else "", shines)
    if material is None or material.get("key") != key:
        sync.state.world_touched = True
        fresh = _of_user(user) if user is not None else _own(source, image, shines, second if second is not None and second.size[0] else None)
        fresh["key"] = key
        fresh.displacement_method = 'DISPLACEMENT'
        terrain.water_material(fresh)
        material = fresh
        show_hulls()
    room = 1.0 + abs(numbers["level"]) + numbers["wave_height"] + (48.0 if (numbers["wave_height"] > 2.0 or numbers["level"] > 0.12) and numbers["flood"] > 0.0 else 0.0)
    if abs(material.max_vertex_displacement - room) > 0.01:
        material.max_vertex_displacement = room
    _follow(material.node_tree, numbers)
    if user is None:
        _look(material.node_tree, numbers, source)


_material_version = 0


def material_changed(name):
    """The user works on the material of the water."""
    global _material_version
    scene = terrain._scene()
    water = of(scene)
    if water is not None and water.material is not None and water.material.name_full == name:
        _material_version += 1


@link.on("mc_water")
def _clock(message, _blob):
    """The game is drawn by Blender: the waves are those of the game. Nothing: those of the timeline."""
    Clock.game = message.get("grown")
    scene = terrain._scene()
    if scene is not None:
        layer = bpy.data.window_managers[0].windows[0].view_layer
        refresh(scene, layer.depsgraph)


def _hull_object(index, item):
    """An empty at the axes of what is closed: with the object itself, if it has a name."""
    name = HULL + str(index)
    empty = bpy.data.objects.get(name)
    if empty is None:
        empty = terrain._own(bpy.data.objects.new(name, None))
        empty.hide_select = True
        empty.empty_display_size = 0.0
        terrain._collection().objects.link(empty)
    import mathutils
    owner = bpy.data.objects.get(item["key"])
    if empty.parent != owner:
        empty.parent = owner
        empty.matrix_parent_inverse.identity()
    m = item["matrix"]
    here = mathutils.Matrix.Identity(4) if owner is not None else mathutils.Matrix([m[i:i + 4] for i in range(0, 16, 4)])
    if empty.matrix_basis != here:
        empty.matrix_basis = here
    return empty


def _hull_sides(index, item, cubes):
    """What eyes inside of it see: the water against its windows. One only sees these faces from inside."""
    name = HULL + "sides %d" % index
    obj = bpy.data.objects.get(name)
    key = "%s %s" % (item["stamp"], item["sea"])
    if obj is not None and obj.get("key") == key:
        return
    nx, ny, nz = item["size"]
    inside = np.pad(cubes.reshape(nz, ny, nx) > 0, 1)  # with its walls: the faces are just behind the windows
    quads = []
    for axis, (dz, dy, dx) in enumerate(((0, 0, 1), (0, 1, 0), (1, 0, 0))):
        for way in (1, -1):
            edge = inside & ~np.roll(inside, (-dz * way, -dy * way, -dx * way), (0, 1, 2))
            z, y, x = (c.astype(np.float32) - 1.0 for c in np.nonzero(edge))
            base = np.stack((x, y, z), 1)
            base[:, axis] += way > 0
            u, v = np.zeros(3, np.float32), np.zeros(3, np.float32)
            u[(axis + 1) % 3], v[(axis + 2) % 3] = 1.0, 1.0
            ring = (0 * u, v, u + v, u) if way > 0 else (0 * u, u, u + v, v)   # they look at the inside
            quads.append(np.stack([base + c for c in ring], 1))
    corners = np.concatenate(quads).reshape(-1, 3) * np.array(item["side"], np.float32) + np.array(item["from"], np.float32)
    if obj is None:
        obj = terrain._own(bpy.data.objects.new(name, terrain._own(bpy.data.meshes.new(name))))
        obj.hide_select = True
        terrain._collection().objects.link(obj)
    mesh, count = obj.data, len(corners)
    mesh.clear_geometry()
    mesh.vertices.add(count)
    mesh.vertices.foreach_set("co", corners.reshape(-1))
    mesh.loops.add(count)
    mesh.loops.foreach_set("vertex_index", np.arange(count, dtype=np.int32))
    mesh.polygons.add(count // 4)
    mesh.polygons.foreach_set("loop_start", np.arange(0, count, 4, dtype=np.int32))
    mesh.uv_layers.new(name="UVMap")
    for layer, color in (("Tint", (*item["tint"], 1.0)), ("Glow", (0.0, 0.0, 0.0, item["open"]))):
        mesh.color_attributes.new(layer, 'BYTE_COLOR', 'CORNER').data.foreach_set("color_srgb", np.tile(np.array(color, np.float32), count))
    terrain.flood_layers(mesh, count, 0, np.array((item["stays"], 1e5, 0.0, 1e-6), np.float32), np.array((0.0, -2e5, item["sea"]), np.float32))
    mesh.update(calc_edges=True)
    obj["key"] = key


def show_hulls():
    """What Minecraft last said to be closed."""
    if terrain.state.origin is None or not _hulls:
        return
    sync.state.world_touched = True
    items, width, height, data = _hulls["items"], _hulls["width"], _hulls["height"], _hulls["data"]
    image = bpy.data.images.get(CUBES)
    if image is None or image.get("stamp") != _hulls["stamp"]:
        if image is not None and tuple(image.size) != (width, height):
            bpy.data.images.remove(image)
            image = None
        if image is None:
            image = terrain._own(bpy.data.images.new(CUBES, width, height, is_data=True))
        pixels = np.ones((width * height, 4), dtype=np.float32)
        pixels[:, :3] = (data.astype(np.float32) / 2.0)[:, None]
        image.pixels.foreach_set(pixels.reshape(-1))
        image.update()
        image["stamp"] = _hulls["stamp"]
    material = bpy.data.materials.get(MATERIAL)
    nodes = material.node_tree.nodes if material is not None else None
    ready = nodes is not None and "Hull 0" in nodes
    for index in range(HULLS):
        item = items[index] if index < len(items) else None
        if item is None:
            for name in (HULL + "sides %d" % index, HULL + str(index)):
                if bpy.data.objects.get(name) is not None:
                    bpy.data.objects.remove(bpy.data.objects[name])
        else:
            empty = _hull_object(index, item)
            layers = data.reshape(height, width)
            nx, ny, nz = item["size"]
            cubes = np.stack([layers[item["row"] + z // item["across"] * ny:, z % item["across"] * nx:][:ny, :nx] for z in range(nz)])
            _hull_sides(index, item, cubes.reshape(-1))
            sides = bpy.data.objects[HULL + "sides %d" % index]
            if sides.parent != empty:
                sides.parent = empty
            if ready and (not sides.data.materials or sides.data.materials[0] != material):
                sides.data.materials.clear()
                sides.data.materials.append(material)
        if not ready:
            continue
        axes = nodes["Hull %d" % index]
        target = bpy.data.objects.get(HULL + str(index)) if item else None
        if axes.object != target:
            axes.object = target
        if nodes["Hull %d image" % index].image != image:
            nodes["Hull %d image" % index].image = image
        _put(nodes["Hull %d from" % index].inputs[1], item["from"] if item else (1e6, 1e6, 1e6))
        _put(nodes["Hull %d side" % index].inputs[1], [1.0 / s for s in item["side"]] if item else (1.0, 1.0, 1.0))
        _put(nodes["Hull %d size" % index].inputs[1], [1.0 / s for s in item["size"]] if item else (1.0, 1.0, 1.0))
        _put(nodes["Hull %d pixel" % index].inputs[1], (1.0 / width, 1.0 / height, 0.0))
        for name, value in (("across", item["across"] if item else 1), ("wide", item["size"][0] if item else 1), ("deep", item["size"][1] if item else 1),
                            ("row", item["row"] if item else 0), ("water", item["water"] if item else 1e6)):
            _put(nodes["Hull %d %s" % (index, name)].outputs[0], float(value))


@link.on("mc_hulls")
def _hulls_come(message, blob):
    if blob:
        _hulls.update(data=np.frombuffer(blob, dtype=np.uint8).copy(), width=message["width"], height=message["height"], stamp=message["stamp"])
    _hulls["items"] = message["items"]
    show_hulls()


# ---------------------------------------------------------------- the panels


class _Panel:
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "world"

    @classmethod
    def poll(cls, context):
        return context.world is not None

    def ready(self, context):
        layout, water = self.layout, context.world.blendermine_water
        layout.use_property_split = True
        layout.use_property_decorate = True
        layout.active = water.enabled or bool(_curves(context.world))
        return layout, water


class WORLD_PT_blendermine_water(_Panel, bpy.types.Panel):
    bl_label = "Minecraft Water"

    def draw_header(self, context):
        self.layout.prop(context.world.blendermine_water, "enabled", text="")

    def draw(self, context):
        layout, water = self.ready(context)
        layout.menu("WORLD_MT_blendermine_water_presets", text=tr("Préréglages", "Presets"), icon='PRESET')
        layout.prop(water, "enabled", text=tr("Modifier l'eau", "Change the Water"))
        row = layout.row()
        row.prop(water, "area", text=tr("Où", "Where"))
        if water.area == 'RADIUS':
            layout.prop(water, "radius", text=tr("Distance (blocs)", "Distance (blocks)"))
        layout.prop(water, "keep_pack", text=tr("Garder l'eau du pack de shaders", "Keep the Water of the Shader Pack"))
        row = layout.row(align=True)
        row.operator("blendermine.water_keys", text=tr("Keyframe partout", "Keyframe Everything"), icon='KEY_HLT').remove = False
        row.operator("blendermine.water_keys", text=tr("Retirer", "Remove"), icon='KEY_DEHLT').remove = True


class WORLD_PT_blendermine_water_look(_Panel, bpy.types.Panel):
    bl_label = "Look"
    bl_parent_id = "WORLD_PT_blendermine_water"

    def draw(self, context):
        layout, water = self.ready(context)
        layout.prop(water, "realism", text=tr("Réalisme", "Realism"), slider=True)
        column = layout.column(align=True)
        column.active = water.material is None
        column.prop(water, "color", text=tr("Couleur", "Color"))
        column.prop(water, "color_mix", text=tr("Force de la couleur", "Use This Color"), slider=True)
        column = layout.column(align=True)
        column.prop(water, "opacity", text=tr("Opacité", "Opacity"), slider=True)
        column.prop(water, "clarity", text=tr("Clarté (blocs)", "Clarity (blocks)"))
        column = layout.column(align=True)
        column.prop(water, "reflection", text=tr("Reflets", "Reflections"))
        column.prop(water, "refraction", text=tr("Réfraction", "Refraction"))
        sub = column.column(align=True)
        sub.active = water.material is None
        sub.prop(water, "roughness", text=tr("Rugosité", "Roughness"), slider=True)
        sub.prop(water, "metallic", text=tr("Métal", "Metallic"), slider=True)
        column = layout.column(align=True)
        column.prop(water, "ripples", text=tr("Petites rides", "Ripples"))
        column.prop(water, "ripple_scale", text=tr("Taille des rides", "Ripple Size"))
        column = layout.column(align=True)
        column.prop(water, "foam", text=tr("Écume", "Foam"), slider=True)
        column.prop(water, "caustics", text=tr("Lumière au fond", "Light on the Ground"))
        column = layout.column(align=True)
        column.prop(water, "glow", text=tr("Lueur", "Glow"))
        column.prop(water, "glow_strength", text=tr("Force de la lueur", "Glow Strength"), slider=True)


class WORLD_PT_blendermine_water_texture(_Panel, bpy.types.Panel):
    bl_label = "Texture and Material"
    bl_parent_id = "WORLD_PT_blendermine_water"
    bl_options = {'DEFAULT_CLOSED'}

    def draw(self, context):
        layout, water = self.ready(context)
        layout.template_ID(water, "material", new="material.new", text=tr("Matériau", "Material"))
        if water.material is not None:
            if textures.worked_out(water.material):
                layout.operator("blendermine.water_paint", icon='TEXTURE', text=tr("Convertir ses nœuds en texture", "Convert Its Nodes to a Texture"))
                if water.material_image is not None:
                    layout.prop(water, "material_image", text="")
        else:
            layout.prop(water, "source", text="Texture")
            if water.source == 'IMAGE':
                layout.template_ID(water, "texture", new="image.new", open="image.open")
        layout.prop(water, "texture_mix", text=tr("Force de la texture", "Texture Strength"), slider=True)
        layout.prop(water, "texture_scale", text=tr("Taille (blocs)", "Size (blocks)"))
        layout.separator()
        layout.label(text=tr("Deuxième texture, pour un fondu animé", "Second Texture, for an Animated Transition"))
        layout.template_ID(water, "texture_b", new="image.new", open="image.open")
        layout.prop(water, "texture_blend", text=tr("Vers la deuxième", "To the Second One"), slider=True)


class WORLD_PT_blendermine_water_waves(_Panel, bpy.types.Panel):
    bl_label = "Waves"
    bl_parent_id = "WORLD_PT_blendermine_water"

    def draw(self, context):
        layout, water = self.ready(context)
        layout.prop(water, "wave_height", text=tr("Hauteur (blocs)", "Height (blocks)"))
        layout.prop(water, "wave_length", text=tr("Longueur (blocs)", "Length (blocks)"))
        layout.prop(water, "wave_speed", text=tr("Vitesse", "Speed"))
        layout.prop(water, "wave_direction", text=tr("Direction", "Direction"))
        layout.prop(water, "wave_spread", text=tr("Désordre", "Disorder"), slider=True)
        layout.prop(water, "choppiness", text=tr("Crêtes pointues", "Sharp Crests"), slider=True)
        layout.prop(water, "level", text=tr("Niveau (marée)", "Level (Tide)"))


class WORLD_PT_blendermine_water_flood(_Panel, bpy.types.Panel):
    bl_label = "Flood"
    bl_parent_id = "WORLD_PT_blendermine_water"

    def draw(self, context):
        layout, water = self.ready(context)
        layout.active = layout.active and (water.wave_height > 2.0 or ("wave_height", 0) in _curves(context.world))
        layout.prop(water, "flood", text=tr("Distance sur la terre (blocs)", "Distance over the Land (blocks)"))
        layout.prop(water, "destruction", text=tr("Force de destruction", "Destruction"))
        layout.prop(water, "keep", text=tr("Les creux gardent l'eau", "Hollows Keep the Water"))
        layout.prop(water, "gap", text=tr("Fentes ignorées (blocs)", "Holes Ignored (blocks)"))


class WORLD_PT_blendermine_water_physics(_Panel, bpy.types.Panel):
    bl_label = "Physics of the Water"
    bl_parent_id = "WORLD_PT_blendermine_water"

    def draw(self, context):
        layout, water = self.ready(context)
        column = layout.column(align=True)
        column.prop(water, "buoyancy", text=tr("Flottabilité", "Buoyancy"))
        column.prop(water, "viscosity", text=tr("Viscosité", "Viscosity"))
        column.prop(water, "wave_push", text=tr("Poussée des vagues", "Push of the Waves"))
        column = layout.column(align=True)
        column.prop(water, "current", text=tr("Courant (blocs/s)", "Current (blocks/s)"))
        column.prop(water, "current_direction", text=tr("Direction", "Direction"))
        layout.prop(water, "flow", text=tr("Vitesse d'écoulement", "Spreading Speed"), slider=True)
        layout.prop(water, "damage", text=tr("Dégâts par seconde", "Damage a Second"))
        layout.prop(water, "solid", text=tr("On marche dessus", "Walk on It"))
        layout.prop(water, "breathable", text=tr("Respirable", "Breathable"))


class WORLD_MT_blendermine_water_presets(bpy.types.Menu):
    bl_label = "Minecraft Water"

    def draw(self, _context):
        for key, (names, _) in PRESETS.items():
            self.layout.operator("blendermine.water_preset", text=tr(*names), translate=False).preset = key


class BLENDERMINE_OT_water_preset(bpy.types.Operator):
    bl_idname = "blendermine.water_preset"
    bl_label = "Water Preset"
    bl_description = "Set the look, the waves and the physics of the water; where it applies and its textures stay as they are"
    bl_options = {'REGISTER', 'UNDO'}

    preset: bpy.props.StringProperty()

    @classmethod
    def poll(cls, context):
        return context.scene.world is not None

    def execute(self, context):
        if self.preset not in PRESETS:
            return {'CANCELLED'}
        water = context.scene.world.blendermine_water
        for name in ANIMATED:
            if not name.startswith("texture"):
                water.property_unset(name)
        for name, value in PRESETS[self.preset][1].items():
            setattr(water, name, value)
        water.enabled = True
        if context.scene.tool_settings.use_keyframe_insert_auto:
            _keys(context.scene, False)
        return {'FINISHED'}


def _keys(scene, remove):
    for name in ANIMATED:
        path = "blendermine_water." + name
        try:
            if remove:
                scene.world.keyframe_delete(path, frame=scene.frame_current)
            else:
                scene.world.keyframe_insert(path, frame=scene.frame_current)
        except RuntimeError:
            pass  # it has none


class BLENDERMINE_OT_water_keys(bpy.types.Operator):
    bl_idname = "blendermine.water_keys"
    bl_label = "Keyframe the Water"
    bl_description = "Insert, or remove, a keyframe on every setting of the water at this frame"
    bl_options = {'REGISTER', 'UNDO'}

    remove: bpy.props.BoolProperty()

    @classmethod
    def poll(cls, context):
        return context.scene.world is not None

    def execute(self, context):
        _keys(context.scene, self.remove)
        sync.state.dirty = True
        sync.state.revision += 1
        return {'FINISHED'}


class BLENDERMINE_OT_water_paint(bpy.types.Operator):
    bl_idname = "blendermine.water_paint"
    bl_label = "Paint the Material of the Water"
    bl_description = "Work out the colors that the nodes of this material make, in an image that Minecraft repeats on its water"
    bl_options = {'REGISTER', 'UNDO'}

    size: bpy.props.IntProperty(name="Size", default=512, min=16, max=4096)

    @classmethod
    def poll(cls, context):
        water = of(context.scene)
        return water is not None and water.material is not None

    def execute(self, context):
        water = of(context.scene)
        mesh = bpy.data.meshes.new("Minecraft water")
        mesh.from_pydata([(0, 0, 0), (1, 0, 0), (1, 1, 0), (0, 1, 0)], [], [(0, 1, 2, 3)])
        mesh.uv_layers.new(name="UVMap").uv.foreach_set("vector", [0, 0, 1, 0, 1, 1, 0, 1])
        mesh.materials.append(water.material)
        obj = bpy.data.objects.new("Minecraft water", mesh)
        context.scene.collection.objects.link(obj)
        obj.blendermine_texture = water.material_image
        try:
            context.view_layer.update()
            done, _failed = textures.paint(context, [obj], self.size)
            water.material_image = obj.blendermine_texture
        finally:
            bpy.data.objects.remove(obj)
            bpy.data.meshes.remove(mesh)
        if not done:
            self.report({'ERROR'}, tr("Ce matériau n'a pas pu être converti", "This material could not be converted"))
            return {'CANCELLED'}
        water.material_image.name = "Minecraft water " + water.material.name
        _changed(water, context)
        return {'FINISHED'}


CLASSES = (BlenderMineWater, BLENDERMINE_OT_water_preset, BLENDERMINE_OT_water_keys, BLENDERMINE_OT_water_paint, WORLD_MT_blendermine_water_presets,
           WORLD_PT_blendermine_water, WORLD_PT_blendermine_water_look, WORLD_PT_blendermine_water_texture, WORLD_PT_blendermine_water_waves,
           WORLD_PT_blendermine_water_flood, WORLD_PT_blendermine_water_physics)
_LABELS = {"WORLD_PT_blendermine_water": ("Eau de Minecraft", "Minecraft Water"), "WORLD_PT_blendermine_water_look": ("Apparence", "Look"),
           "WORLD_PT_blendermine_water_texture": ("Texture et matériau", "Texture and Material"), "WORLD_PT_blendermine_water_waves": ("Vagues", "Waves"),
           "WORLD_PT_blendermine_water_flood": ("Inondation", "Flood"),
           "WORLD_PT_blendermine_water_physics": ("Physique de l'eau", "Physics of the Water")}


@persistent
def _loaded(*_):
    global _sent, _table, _flow, _flow_key
    _sent, _table, Clock.game = None, (None, None), None
    _flow = _flow_key = None
    _hulls.clear()


def register():
    for cls in CLASSES:
        if cls.__name__ in _LABELS:
            cls.bl_label = tr(*_LABELS[cls.__name__])
        bpy.utils.register_class(cls)
    bpy.types.World.blendermine_water = bpy.props.PointerProperty(type=BlenderMineWater)
    bpy.app.handlers.load_post.append(_loaded)


def unregister():
    if _loaded in bpy.app.handlers.load_post:
        bpy.app.handlers.load_post.remove(_loaded)
    del bpy.types.World.blendermine_water
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
