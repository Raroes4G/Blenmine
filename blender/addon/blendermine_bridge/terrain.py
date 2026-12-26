# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The Minecraft world in Blender: its blocks, its sun and its sky, for the MC Viewport and for the game rendered
by Blender (`game.py`).

All of it is runtime data: never written in a .blend, hidden from the ordinary 3D viewports (by the patched
Blender, which looks for the property `blendermine_reference`), and not selectable. Minecraft sends the world in
sections of 16 x 16 x 16 blocks, as it draws them, and sends again those that change."""
import math
import os
import time

import bpy
import numpy as np
from bpy.app.handlers import persistent

from . import link, native, sync

COLLECTION = "Minecraft World"
SKY_PREFIX = "blendermine_sky_"
CORNER = np.dtype([("co", "<f4", 3), ("uv", "<f4", 2), ("tint", "u1", 4), ("glow", "u1", 4)])
KEEP = 120  # seconds the world stays when nothing shows it: coming back to it is then immediate
KINDS = ("Solid", "Cutout", "Translucent", "Leaves", "Water")  # the last: the water that the scene changes (water.py)
FLOODED = len(KINDS) - 1  # its corners have more numbers, after all the others: what a flood does there (WorldFeed.java)
FLOOD = np.dtype([("hold", "<f4", 4), ("room", "<f4", 3)])
CREATURE_CORNER = np.dtype([("co", "<f4", 3), ("uv", "<f4", 2), ("tint", "u1", 4)])
CREATURE, LIGHT = "Minecraft Creature ", "Minecraft Light"


class World:
    def __init__(self):
        self.sections = {}   # (x, y, z) -> (quads of each kind, corner bytes, version)
        self.origin = None   # (matrix, base block)
        self.atlas = None    # (width, height, bytes)
        self.sky = None      # the last message
        self.sky_file = ""
        self.light = None    # the light around the objects: (size, from, level of the sky seen, level of lamps, valid)
        self.light_room = (-1e6, -1e6, -1e6)  # half of its size, in blocks: nothing is inside when there is none
        self.light_sky = True  # whether this dimension has a sky that gives light
        self.lamps = 1.0     # how much they count by day, when the light was last worked out
        self.eyes = None     # of the player, as the blocks are placed
        self.version = 0
        self.complete = False  # everything around the player has come
        self.game = False    # Blender draws the game
        self.photo = False   # a photo needs it (photo.py)
        self.idle = 0.0      # since when nothing shows the world
        self.shadows = None  # how fine they are, as last told to EEVEE
        self.wanted = None   # what was last asked to Minecraft: (chunks around, size of the game, its own sky)


state = World()


def _scene():
    windows = bpy.data.window_managers[0].windows if bpy.data.window_managers else ()
    return windows[0].scene if windows else None


def _own(data):
    """A data-block of this session, not of the project."""
    data.is_runtime_data = True
    data[sync.REFERENCE] = True
    return data


# ---------------------------------------------------------------- what Blender holds


def _collection(create=True):
    collection = bpy.data.collections.get(COLLECTION)
    scene = _scene()
    if collection is None and create:
        collection = _own(bpy.data.collections.new(COLLECTION))
        collection.hide_render = True
        collection.hide_select = True
        root = _own(bpy.data.objects.new(COLLECTION, None))
        root.hide_select = True
        root.empty_display_size = 0.0
        collection.objects.link(root)
        _place(root)
    if collection is not None and scene is not None and scene.collection.children.get(COLLECTION) is None:
        for other in bpy.data.scenes:
            if other.collection.children.get(COLLECTION) is not None:
                other.collection.children.unlink(collection)
        scene.collection.children.link(collection)
    return collection


def _place(root):
    if state.origin is not None:
        root.matrix_world = state.origin[0]


def _image():
    image = bpy.data.images.get("Minecraft Atlas")
    if image is None and state.atlas is not None:
        width, height, data = state.atlas
        image = _own(bpy.data.images.new("Minecraft Atlas", width, height, alpha=True))
        image.alpha_mode = 'CHANNEL_PACKED'
        image.pixels.foreach_set(np.frombuffer(data, dtype=np.uint8).astype(np.float32) / 255.0)
        image.update()
        image.pack()
    return image


def _material(kind):
    name = "Minecraft " + kind
    material = bpy.data.materials.get(name)
    if material is not None:
        return material
    if kind == "Water":
        return _material("Translucent")  # as long as water.py has nothing better
    material = _own(bpy.data.materials.new(name))
    if material.node_tree is None:
        material.use_nodes = True
    material.use_backface_culling = material.use_backface_culling_shadow = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    nodes.clear()
    texture = nodes.new("ShaderNodeTexImage")
    texture.image = _image()
    texture.interpolation = 'Closest'
    # Tint: the colour of the biome. Glow: the light of torches and lava, which Minecraft has already worked out. The
    # alpha of both: how much of the sky is seen.
    tint, glow = (nodes.new("ShaderNodeVertexColor") for _ in range(2))
    tint.layer_name, glow.layer_name = "Tint", "Glow"
    # where EEVEE has the light of Minecraft (see _apply_light), it needs no help
    place = nodes.new("ShaderNodeTexCoord")
    place.object = _light_volume()
    inside = _math(nodes, links, 'VECTOR', 'ABSOLUTE', place.outputs["Object"])
    inside = _math(nodes, links, 'VECTOR', 'SUBTRACT', (1.0, 1.0, 1.0), inside)
    inside = _math(nodes, links, 'VECTOR', 'MULTIPLY', inside, tuple(state.light_room), name="Light room")
    axes = nodes.new("ShaderNodeSeparateXYZ")
    links.new(inside, axes.inputs[0])
    inside = _math(nodes, links, 'NUMBER', 'MINIMUM', axes.outputs[0], axes.outputs[1])
    inside = _math(nodes, links, 'NUMBER', 'MINIMUM', inside, axes.outputs[2], clamp=True)
    by_day = _math(nodes, links, 'NUMBER', 'MULTIPLY', glow.outputs["Alpha"], state.sky["lamps"] - 1.0 if state.sky else 0.0, name="Lamps")
    strength = _math(nodes, links, 'NUMBER', 'ADD', by_day, 1.0)
    for target in ('EEVEE', 'CYCLES'):
        output = nodes.new("ShaderNodeOutputMaterial")
        output.target = target
        shader = nodes.new("ShaderNodeBsdfPrincipled")
        links.new(shader.outputs[0], output.inputs["Surface"])
        shader.inputs["Roughness"].default_value = 0.08 if kind == "Translucent" else 1.0
        if "Specular IOR Level" in shader.inputs and kind != "Translucent":
            shader.inputs["Specular IOR Level"].default_value = 0.0
        seen, shine = tint.outputs["Alpha"], strength
        if target == 'EEVEE':
            seen = _math(nodes, links, 'NUMBER', 'MAXIMUM', seen, inside)
            outside = _math(nodes, links, 'NUMBER', 'SUBTRACT', 1.0, inside)
            shine = _math(nodes, links, 'NUMBER', 'MULTIPLY', strength, outside)
        color = _math(nodes, links, 'VECTOR', 'MULTIPLY', texture.outputs["Color"], tint.outputs["Color"])
        scale = nodes.new("ShaderNodeVectorMath")
        scale.operation = 'SCALE'
        links.new(color, scale.inputs[0])
        links.new(seen, scale.inputs["Scale"])
        links.new(scale.outputs[0], shader.inputs["Base Color"])
        links.new(_math(nodes, links, 'VECTOR', 'MULTIPLY', texture.outputs["Color"], glow.outputs["Color"]), shader.inputs["Emission Color"])
        links.new(shine, shader.inputs["Emission Strength"])
        if kind in {"Cutout", "Leaves"}:
            links.new(_math(nodes, links, 'NUMBER', 'GREATER_THAN', texture.outputs["Alpha"], 0.1), shader.inputs["Alpha"])
        elif kind == "Translucent":
            links.new(texture.outputs["Alpha"], shader.inputs["Alpha"])
    if kind == "Leaves":
        material.use_transparent_shadow = False  # in a forest, the shadows of the holes take half of the time
    elif kind == "Translucent":
        material.surface_render_method = 'BLENDED'
    return material


def _math(nodes, links, kind, operation, *values, clamp=False, name=""):
    """A node of calculation: each value is a socket, or a number."""
    node = nodes.new("ShaderNodeVectorMath" if kind == 'VECTOR' else "ShaderNodeMath")
    node.operation = operation
    if clamp:
        node.use_clamp = True
    if name:
        node.name = name
    for socket, value in zip(node.inputs, values):
        if isinstance(value, bpy.types.NodeSocket):
            links.new(value, socket)
        else:
            socket.default_value = value
    return node.outputs[0]


def _section_name(key):
    return "Minecraft %d %d %d" % key


def _fill(mesh, counts, data):
    quads = sum(counts)
    corners = np.frombuffer(data, dtype=CORNER, count=quads * 4)
    mesh.clear_geometry()
    mesh.vertices.add(quads * 4)
    mesh.vertices.foreach_set("co", corners["co"].reshape(-1))
    mesh.loops.add(quads * 4)
    mesh.loops.foreach_set("vertex_index", np.arange(quads * 4, dtype=np.int32))
    mesh.polygons.add(quads)
    mesh.polygons.foreach_set("loop_start", np.arange(0, quads * 4, 4, dtype=np.int32))
    mesh.polygons.foreach_set("material_index", np.repeat(np.arange(len(KINDS), dtype=np.int32), counts))
    mesh.uv_layers.new(name="UVMap").uv.foreach_set("vector", corners["uv"].reshape(-1))
    for name, field in (("Tint", "tint"), ("Glow", "glow")):
        layer = mesh.color_attributes.new(name, 'BYTE_COLOR', 'CORNER')
        layer.data.foreach_set("color_srgb", (corners[field].astype(np.float32) / 255.0).reshape(-1))
    if counts[FLOODED]:
        flood = np.frombuffer(data, dtype=FLOOD, count=counts[FLOODED] * 4, offset=quads * 4 * CORNER.itemsize)
        flood_layers(mesh, quads * 4, (quads - counts[FLOODED]) * 4, flood["hold"], flood["room"])
    mesh.update(calc_edges=True)


def flood_layers(mesh, corners, first, hold, room):
    """What the material of the water (water.py) knows of a flood, for the last corners of a mesh."""
    for name, kind, field, values, width in (("Hold", 'FLOAT_COLOR', "color", hold, 4), ("Room", 'FLOAT_VECTOR', "vector", room, 3)):
        every = np.zeros((corners, width), dtype=np.float32)
        every[first:] = values
        mesh.attributes.new(name, kind, 'CORNER').data.foreach_set(field, every.reshape(-1))


def _show(key):
    """Make the object of a section what Minecraft last sent."""
    section = state.sections.get(key)
    name = _section_name(key)
    obj = bpy.data.objects.get(name)
    if section is None:
        if obj is not None:
            mesh = obj.data
            bpy.data.objects.remove(obj)
            bpy.data.meshes.remove(mesh)
        return
    counts, data, version = section
    if obj is None:
        collection = _collection()
        mesh = _own(bpy.data.meshes.new(name))
        for kind in KINDS:
            mesh.materials.append(_material(kind))
        obj = _own(bpy.data.objects.new(name, mesh))
        obj.hide_select = True
        obj.parent = bpy.data.objects.get(COLLECTION)
        collection.objects.link(obj)
    elif obj.get("version") == version:
        return
    _fill(obj.data, counts, data)
    obj["version"] = version
    base = state.origin[1]
    obj.location = (key[0] * 16 - base[0], base[2] - key[2] * 16, key[1] * 16 - base[1])


def water_material(material):
    """What water looks like from now on; None for the look of Minecraft."""
    old = bpy.data.materials.get("Minecraft Water")
    shown = material or _material("Translucent")
    for obj in bpy.data.collections[COLLECTION].objects:
        if obj.type == 'MESH' and "version" in obj:
            obj.data.materials[KINDS.index("Water")] = shown
    if old is not None and old != material:
        bpy.data.materials.remove(old)
    if material is not None:
        material.name = "Minecraft Water"


def _refresh_water():
    from . import water
    window = bpy.data.window_managers[0].windows[0]
    water.refresh(window.scene, window.view_layer.depsgraph)


def _sun():
    light = bpy.data.objects.get("Minecraft Sun")
    if light is None:
        data = _own(bpy.data.lights.new("Minecraft Sun", 'SUN'))
        data.angle = math.radians(0.6)
        data.shadow_maximum_resolution = 0.05  # the shadows of blocks: finer ones take twice as long
        light = _own(bpy.data.objects.new("Minecraft Sun", data))
        light.hide_select = True
        light.rotation_mode = 'QUATERNION'
        _collection().objects.link(light)
    return light


def remove():
    """The world leaves Blender."""
    collection = bpy.data.collections.get(COLLECTION)
    if collection is not None:
        meshes = {o.data for o in collection.objects if o.type == 'MESH'}
        lights = [o.data for o in collection.objects if o.type == 'LIGHT']
        bpy.data.batch_remove([*collection.objects, *meshes, *lights, collection])
    own = [bpy.data.materials.get("Minecraft " + kind) for kind in KINDS] + [bpy.data.images.get("Minecraft Atlas")]
    own += [data for group in (bpy.data.materials, bpy.data.images, bpy.data.lightprobes) for data in group
            if data.name.startswith((CREATURE, LIGHT))]
    bpy.data.batch_remove([data for data in own if data is not None])


def restore():
    """After an undo: the world is not part of what is undone."""
    if state.origin is None:
        return
    sync.state.world_touched = True
    collection = _collection()
    for data in (collection, *collection.objects, *(o.data for o in collection.objects if o.data is not None)):
        data.is_runtime_data = True
    for obj in list(collection.objects):
        if obj.type == 'MESH' and "version" in obj and tuple(map(int, obj.name.split()[1:])) not in state.sections:
            bpy.data.objects.remove(obj)
    for key in state.sections:
        _show(key)
    _apply_light()
    _apply_sky()
    _refresh_water()
    from . import water
    water.show_hulls()


# ---------------------------------------------------------------- from Minecraft


@link.on("mc_atlas")
def _atlas(message, blob):
    state.atlas = (message["width"], message["height"], blob)


@link.on("mc_world")
def _world(message, _blob):
    """Where the world is in the scene. `fresh`: forget the blocks known so far."""
    import mathutils
    global _held
    sync.state.world_touched = True
    if message.get("fresh"):
        _held = None  # counted from another place
        native.close_game_window()  # comes back with the world: until then every piece of it would be drawn
        remove()
        state.sections.clear()
        state.light = None
        state.complete = False
    m = message["matrix"]
    state.origin = (mathutils.Matrix([m[i:i + 4] for i in range(0, 16, 4)]), message["base"])
    _place(_collection().objects[COLLECTION])


@link.on("mc_sections")
def _sections(message, blob):
    offset = 0
    sync.state.world_touched = True
    for x, y, z, *counts in message["items"]:
        size = sum(counts) * 4 * CORNER.itemsize + counts[FLOODED] * 4 * FLOOD.itemsize
        key = (x, y, z)
        if size:
            state.version += 1
            state.sections[key] = (counts, blob[offset:offset + size], state.version)
        else:
            state.sections.pop(key, None)
        offset += size
        _show(key)
    link.send({"type": "mc_ack", "batch": message["batch"]})
    from . import nature
    nature.touch()


@link.on("mc_entity_texture")
def _entity_texture(message, blob):
    name = CREATURE + message["name"]
    image = bpy.data.images.get(name)
    if image is not None:
        bpy.data.images.remove(image)
    image = _own(bpy.data.images.new(name, message["width"], message["height"], alpha=True))
    image.pixels.foreach_set(np.frombuffer(blob, dtype=np.uint8).astype(np.float32) / 255.0)
    image.update()
    image.pack()
    _creature_material(message["name"], image)


def _creature_material(texture, image=None):
    name = CREATURE + texture
    material = bpy.data.materials.get(name)
    if material is not None and image is None:
        return material
    material = material or _own(bpy.data.materials.new(name))
    if material.node_tree is None:
        material.use_nodes = True
    material.use_backface_culling = True   # whoever looks from inside, as the player does, sees through
    material.use_backface_culling_shadow = False
    nodes, links = material.node_tree.nodes, material.node_tree.links
    nodes.clear()
    output, shader = nodes.new("ShaderNodeOutputMaterial"), nodes.new("ShaderNodeBsdfPrincipled")
    links.new(shader.outputs[0], output.inputs["Surface"])
    shader.inputs["Roughness"].default_value = 1.0
    shader.inputs["Specular IOR Level"].default_value = 0.0
    tint = nodes.new("ShaderNodeVertexColor")
    tint.layer_name = "Tint"
    if image is None:
        links.new(tint.outputs["Color"], shader.inputs["Base Color"])
        return material
    node = nodes.new("ShaderNodeTexImage")
    node.image, node.interpolation = image, 'Closest'
    if "#" in texture:   # an item: its faces go to the very edge of its image
        node.extension = 'EXTEND'
    links.new(_math(nodes, links, 'VECTOR', 'MULTIPLY', node.outputs["Color"], tint.outputs["Color"]), shader.inputs["Base Color"])
    links.new(_math(nodes, links, 'NUMBER', 'GREATER_THAN', node.outputs["Alpha"], 0.1), shader.inputs["Alpha"])
    return material


HOLD = 10.0           # seconds, then twice as long each time, while the player does not move
_hold = HOLD
_held = None          # the creatures of the moment, that Cycles waits for
_moved = 0.0          # when they last did in Blender
_engine = ""          # what draws the game


def game_engine(name):
    """Workbench would draw what only gives a shadow: the player would see the inside of their own head."""
    global _engine
    _engine = name
    _hide_shadows()


def _hide_shadows():
    for one in ("Player shadows", "Mobs shadows"):
        obj = bpy.data.objects.get(CREATURE + one)
        if obj is not None and obj.hide_viewport != (_engine == 'BLENDER_WORKBENCH'):
            sync.state.world_touched = True
            obj.hide_viewport = _engine == 'BLENDER_WORKBENCH'


def let_creatures_move():
    """The view of the game changed: Cycles starts again anyway."""
    global _held, _hold
    _hold = HOLD
    if _held is not None:
        held, _held = _held, None
        _entities(*held, wait=False)


@link.on("mc_entities")
def _entities(message, blob, wait=True):
    """The mobs and the players, in the pose of the moment. `self`: the player who uses this Blender."""
    global _held, _moved, _hold
    if state.origin is None:
        return
    now = time.monotonic()
    if wait and state.game and _engine == 'CYCLES' and next(spaces(False), None) is None:
        if now - _moved < _hold:
            _held = message, blob  # some creature always moves, and Cycles would never get past its first samples
            return
        _hold = min(_hold * 2, 16 * HOLD)
    _held, _moved = None, now
    sync.state.world_touched = True
    state.eyes = message["eyes"]
    corners = np.frombuffer(blob, dtype=CREATURE_CORNER)
    groups, offset = {False: [], True: []}, 0
    for texture, quads, own in message["items"]:
        groups[own].append((texture, corners[offset:offset + quads * 4]))
        offset += quads * 4
    for own, parts in groups.items():
        _creatures(CREATURE + ("Player" if own else "Mobs"), parts)
    _hide_own()
    _hide_shadows()


def _creatures(name, parts):
    obj = bpy.data.objects.get(name)
    if obj is None:
        if not parts:
            return
        collection = _collection()
        mesh = _own(bpy.data.meshes.new(name))
        # in the window of the game, Minecraft draws them: there, only their shadows
        for suffix, prop in (("", "blendermine_not_in_game"), (" shadows", "blendermine_only_in_game")):
            one = _own(bpy.data.objects.new(name + suffix, mesh))
            one[prop] = True
            one.hide_select = True
            one.parent = bpy.data.objects.get(COLLECTION)
            one.visible_camera = not suffix
            collection.objects.link(one)
        obj = bpy.data.objects[name]
    mesh = obj.data
    mesh.clear_geometry()
    mesh.materials.clear()
    if not parts:
        return
    for texture, _ in parts:
        mesh.materials.append(_creature_material(texture))
    corners = np.concatenate([part for _, part in parts])
    quads = len(corners) // 4
    mesh.vertices.add(quads * 4)
    mesh.vertices.foreach_set("co", corners["co"].reshape(-1))
    mesh.loops.add(quads * 4)
    mesh.loops.foreach_set("vertex_index", np.arange(quads * 4, dtype=np.int32))
    mesh.polygons.add(quads)
    mesh.polygons.foreach_set("loop_start", np.arange(0, quads * 4, 4, dtype=np.int32))
    mesh.polygons.foreach_set("material_index", np.repeat(np.arange(len(parts), dtype=np.int32), [len(part) // 4 for _, part in parts]))
    mesh.uv_layers.new(name="UVMap").uv.foreach_set("vector", corners["uv"].reshape(-1))
    layer = mesh.color_attributes.new("Tint", 'BYTE_COLOR', 'CORNER')
    layer.data.foreach_set("color_srgb", (corners["tint"].astype(np.float32) / 255.0).reshape(-1))
    mesh.update(calc_edges=True)


def _hide_own():
    """An MC viewport that looks from the eyes of the player would see the inside of their head."""
    import mathutils
    obj = bpy.data.objects.get(CREATURE + "Player")
    if obj is None or state.eyes is None or state.origin is None:
        return
    eyes = state.origin[0] @ mathutils.Vector(state.eyes)
    size = state.origin[0].to_scale().x
    inside = any((space.region_3d.view_matrix.inverted().translation - eyes).length < 0.8 * size for space in spaces(False))
    if obj.hide_viewport != inside:
        obj.hide_viewport = inside


# ---------------------------------------------------------------- the light of the blocks


def _light_volume():
    """The volume probe that holds it. Always there: the materials of the blocks ask whether they are inside."""
    obj = bpy.data.objects.get(LIGHT)
    if obj is None:
        data = _own(bpy.data.lightprobes.new(LIGHT, 'VOLUME'))
        data.show_data = False
        obj = _own(bpy.data.objects.new(LIGHT, data))
        obj.hide_select = True
        obj.parent = bpy.data.objects.get(COLLECTION)
        _collection().objects.link(obj)
    return obj


def _harmonics(value, towards, sharp):
    """Light of this strength from everywhere, more from where it grows: the four numbers of EEVEE for each place."""
    length = np.sqrt((towards ** 2).sum(-1))
    share = np.clip(length / (0.2 * value + 1e-4), 0.0, 1.0) * sharp * value / np.maximum(length, 1e-6)
    slope = towards * share[..., None] / 0.488603
    return np.stack((value / 0.282095, -slope[..., 1], slope[..., 2], -slope[..., 0]))


def _apply_light():
    """Minecraft knows how far torches light, and where the sky is not seen; EEVEE knows neither. What Minecraft worked out
    becomes the baked light of a volume around the objects of the scene."""
    if state.origin is None or bpy.data.collections.get(COLLECTION) is None:
        return
    obj = _light_volume()
    room = (-1e6, -1e6, -1e6)
    if state.light is None:
        native.set_light_volume(obj, (0, 0, 0))
    else:
        size, start, sky, lamps, valid = state.light
        nx, ny, nz = size
        seen = sky / (4.0 - 3.0 * sky)
        seen = np.maximum(seen, 0.03)
        if not state.light_sky:
            seen = np.full_like(seen, 0.35)  # the Nether and the End have the same light everywhere
        value = lamps / (4.0 - 3.0 * lamps) * (1.0 + (state.sky["lamps"] - 1.0 if state.sky else 0.0) * seen)

        def towards(field):
            padded = np.pad(np.where(valid, field, np.nan), 1, mode='edge')
            out = np.empty(field.shape + (3,), dtype=np.float32)
            for axis, k in ((2, 0), (1, 1), (0, 2)):  # the arrays go z, y, x
                cut = [slice(1, -1)] * 3
                after, before = list(cut), list(cut)
                after[axis], before[axis] = slice(2, None), slice(None, -2)
                after, before = padded[tuple(after)], padded[tuple(before)]
                after, before = np.where(np.isnan(after), field, after), np.where(np.isnan(before), field, before)
                out[..., k] = (after - before) * 0.5
            return out

        light = _harmonics(value, towards(value), 1.0)
        light = (light[..., None] * np.array((1.0, 0.79, 0.58))).astype(np.float32)
        open_sky = _harmonics(seen, towards(seen), 0.5).astype(np.float32)
        native.set_light_volume(obj, size, np.ascontiguousarray(light), np.ascontiguousarray(open_sky),
                                np.ascontiguousarray(np.where(valid, 255, 0).astype(np.uint8)))
        room = ((nx + 1) / 2, (ny + 1) / 2, (nz + 1) / 2)
        obj.location = (start[0] + nx / 2, -(start[2] + ny / 2), start[1] + nz / 2)
        obj.scale = room
    if room != state.light_room:
        state.light_room = room
        for kind in KINDS:
            material = bpy.data.materials.get("Minecraft " + kind)
            if material is not None and "Light room" in material.node_tree.nodes:
                material.node_tree.nodes["Light room"].inputs[1].default_value = room


@link.on("mc_light")
def _light(message, blob):
    """Two bytes for each block, x then z then y of Minecraft: sky and lamps, from 0 to 15; 1 inside of a block."""
    sync.state.world_touched = True
    nx, ny, nz = message["size"]
    if nx == 0:
        state.light = None
    else:
        data = np.frombuffer(blob, dtype=np.uint8).reshape(ny, nz, nx, 2)[:, ::-1]   # y of Blender is -z
        state.light = ((nx, nz, ny), message["from"], (data[..., 0] >> 4).astype(np.float32) / 15.0,
                       (data[..., 0] & 15).astype(np.float32) / 15.0, data[..., 1] == 0)
        state.light_sky = message["sky"]
    _apply_light()


@link.on("mc_complete")
def _complete(_message, _blob):
    state.complete = True
    _refresh_water()


@link.on("mc_clear")
def _clear(_message, _blob):
    sync.state.world_touched = True
    state.sections.clear()
    state.origin = state.light = None
    state.complete = False
    remove()


# ---------------------------------------------------------------- light


def _write_sky(path, sky):
    """The sky of Minecraft as a small environment image (equirectangular, Radiance HDR)."""
    width, height = 128, 64
    azimuth = -(np.arange(width) + 0.5) / width * 2 * np.pi + np.pi
    elevation = (0.5 - (np.arange(height) + 0.5) / height) * np.pi
    azimuth, elevation = np.meshgrid(azimuth, elevation)
    direction = np.stack((np.cos(elevation) * np.cos(azimuth), np.cos(elevation) * np.sin(azimuth), np.sin(elevation)), -1)
    zenith, horizon, ground = (np.array(sky[name]) for name in ("zenith", "horizon", "ground"))
    up = direction[..., 2:3]
    haze = np.exp(-np.maximum(up, 0.0) * 6.0)
    color = zenith * (1 - haze) + horizon * haze
    below = np.clip(-up * 8.0, 0.0, 1.0)
    color = color * (1 - below) + ground * below
    glow = np.array(sky["glow"])
    if glow[3] > 0:
        sun = np.array(sky["sun"])
        flat = sun[:2] / max(np.linalg.norm(sun[:2]), 1e-6)
        side = np.clip(direction[..., :2] @ flat, 0.0, 1.0)[..., None] ** 3
        amount = side * np.exp(-np.abs(up) * 5.0) * glow[3]
        color = color * (1 - amount) + glow[:3] * 1.4 * amount
    color = np.maximum(color, 1e-6).astype(np.float32)
    mantissa, exponent = np.frexp(color.max(-1))
    scale = mantissa * 256.0 / color.max(-1)
    data = np.empty((height, width, 4), dtype=np.uint8)
    data[..., :3] = np.clip(color * scale[..., None], 0, 255).astype(np.uint8)
    data[..., 3] = (exponent + 128).astype(np.uint8)
    with open(path, "wb") as file:
        file.write(b"#?RADIANCE\nFORMAT=32-bit_rle_rgbe\n\n-Y %d +X %d\n" % (height, width))
        file.write(data.tobytes())


def _apply_sky():
    """The sun and the moon, as the light of the moment."""
    sky = state.sky
    if sky is None or state.origin is None:
        return
    import mathutils
    light = _sun()
    light.rotation_quaternion = mathutils.Vector(sky["light"]).to_track_quat('Z', 'Y')
    light.data.color = sky["light_color"]
    light.data.energy = sky["light_energy"]
    scene = _scene()
    for kind in KINDS:
        material = bpy.data.materials.get("Minecraft " + kind)
        if material is not None and "Lamps" in material.node_tree.nodes:
            material.node_tree.nodes["Lamps"].inputs[1].default_value = sky["lamps"] - 1.0
    if state.light is not None and abs(sky["lamps"] - state.lamps) > 0.02:
        state.lamps = sky["lamps"]
        _apply_light()
    light.hide_viewport = not (scene.blendermine_sky if scene else True)
    from . import ambiance
    ambiance.follow_sun()


@link.on("mc_sky")
def _sky(message, _blob):
    sync.state.world_touched = True
    redraw = state.sky is None or any(state.sky[k] != message[k] for k in ("zenith", "horizon", "ground", "glow"))
    state.sky = message
    _apply_sky()
    if redraw:
        state.version += 1
        name = SKY_PREFIX + "%d.hdr" % state.version
        path = os.path.join(bpy.app.tempdir, name)
        _write_sky(path, message)
        lights = bpy.context.preferences.studio_lights
        lights.load(path, 'WORLD')
        state.sky_file = name
        for space in spaces():
            light_space(space)
        for old in [light for light in lights if light.name.startswith(SKY_PREFIX) and light.name != name]:
            file = old.path
            lights.remove(old)
            if os.path.exists(file):
                os.remove(file)


def spaces(game=None):
    """The MC viewports: all of them, the one of the game, or the others."""
    for window in bpy.data.window_managers[0].windows:
        for area in window.screen.areas:
            if area.type == 'VIEW_3D' and area.ui_type == 'MC_VIEW_3D':
                if game is None or game == (window == native.game_window()):
                    yield area.spaces.active


def light_space(space):
    """The light of Minecraft in a viewport, or the one of the project."""
    scene = _scene()
    minecraft = scene is None or scene.blendermine_sky
    shading = space.shading
    shading.use_scene_world = shading.use_scene_world_render = not minecraft
    shading.use_scene_lights = shading.use_scene_lights_render = True
    if minecraft and state.sky_file and shading.type in {'MATERIAL', 'RENDERED'}:
        shading.studio_light = state.sky_file
        shading.studiolight_intensity = 1.0
        shading.studiolight_rotate_z = 0.0
        shading.studiolight_background_alpha = 1.0
        shading.studiolight_background_blur = 0.0
        shading.use_studiolight_view_rotation = True  # "fixed": does not turn with the camera


def sky_option_changed(_self, _context):
    sync.state.world_touched = True
    _apply_sky()
    for space in spaces():
        light_space(space)


# ---------------------------------------------------------------- who needs the world


_shadings = {}        # MC viewport -> how it was before it became one
_after_load = True    # the viewports that came with a file are as their author wants them


def _enter(space):
    shading = space.shading
    _shadings[space.as_pointer()] = None if _after_load else (
        shading.type, shading.use_scene_world, shading.use_scene_lights, shading.use_scene_world_render,
        shading.use_scene_lights_render, space.clip_end)
    if not _after_load and shading.type in {'SOLID', 'WIREFRAME'}:
        shading.type = 'MATERIAL'  # shows the blocks with their textures
    space.clip_end = max(space.clip_end, 1000.0)
    light_space(space)


def _leave(space, before):
    if before is not None:
        shading = space.shading
        shading.type, shading.use_scene_world, shading.use_scene_lights, shading.use_scene_world_render, \
            shading.use_scene_lights_render, space.clip_end = before


def _look_at_viewports():
    """Asks Minecraft for the world while something shows it."""
    global _after_load
    try:
        if not link.connected():
            return 0.5
        game = native.game_window()
        shown = False
        for window in bpy.data.window_managers[0].windows:
            if window == game:
                continue
            for area in window.screen.areas:
                if area.type != 'VIEW_3D':
                    continue
                space = area.spaces.active
                if area.ui_type == 'MC_VIEW_3D':
                    shown = True
                    if space.as_pointer() not in _shadings:
                        _enter(space)
                    elif state.sky_file and space.shading.type in {'MATERIAL', 'RENDERED'} \
                            and space.shading.studio_light != state.sky_file:
                        light_space(space)
                elif space.as_pointer() in _shadings:
                    _leave(space, _shadings.pop(space.as_pointer()))
        _after_load = False
        scene = _scene()
        wanted = scene.blendermine_radius if scene and (shown or state.game or state.photo) else 0
        if wanted and state.photo:
            wanted = max(wanted, 6)
        if wanted:
            state.idle = 0.0
        elif state.origin is not None and state.wanted is not None and state.wanted[0]:
            state.idle = state.idle or time.monotonic()
            if time.monotonic() - state.idle < KEEP:
                wanted = state.wanted[0]
        if scene and scene.blendermine_shadows != state.shadows:
            state.shadows = scene.blendermine_shadows
            native.set_shadow_scale(state.shadows / 100)
            for window in bpy.data.window_managers[0].windows:
                for area in window.screen.areas:
                    if area.type == 'VIEW_3D' and area.ui_type == 'MC_VIEW_3D':
                        area.tag_redraw()
        settings = (wanted, scene.blendermine_scale, scene.blendermine_sky) if scene else (0, 100, True)
        if settings != state.wanted:
            state.wanted = settings
            link.send({"type": "want_world", "radius": wanted, "scale": settings[1], "sky": settings[2],
                       "fresh": state.origin is None})
    except Exception:
        import traceback
        traceback.print_exc()
    return 0.2


@link.on("mc_view")
def _view(message, _blob):
    """The MC viewports look from the eyes of the player."""
    import mathutils
    m = message["matrix"]
    matrix = mathutils.Matrix([m[i:i + 4] for i in range(0, 16, 4)])
    for space in spaces(False):
        space.region_3d.view_perspective = 'PERSP'
        space.region_3d.view_matrix = matrix
    _hide_own()


@persistent
def _undone(*_):
    restore()


@persistent
def _loading(*_):
    global _after_load
    _after_load = True
    _shadings.clear()
    state.sections.clear()
    state.origin = None
    state.light = None
    state.complete = False
    state.sky = None
    state.wanted = None  # Minecraft has to be told again


@persistent
def _loaded(*_):
    remove()  # a file recovered after a crash may hold the blocks of that time


def register():
    bpy.app.handlers.undo_post.append(_undone)
    bpy.app.handlers.redo_post.append(_undone)
    bpy.app.handlers.load_pre.append(_loading)
    bpy.app.handlers.load_post.append(_loaded)
    bpy.app.timers.register(_look_at_viewports, first_interval=1.0, persistent=True)


def unregister():
    for group, handler in ((bpy.app.handlers.undo_post, _undone), (bpy.app.handlers.redo_post, _undone),
                           (bpy.app.handlers.load_pre, _loading), (bpy.app.handlers.load_post, _loaded)):
        if handler in group:
            group.remove(handler)
    if bpy.app.timers.is_registered(_look_at_viewports):
        bpy.app.timers.unregister(_look_at_viewports)
