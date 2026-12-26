# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Blender to Minecraft: watches the dependency graph and sends what changed, as it changes.

Messages between two `commit` are applied together by Minecraft."""
import json
import math
import time
import traceback
import zlib

import bpy
import numpy as np
from mathutils import Vector
from bpy.app.handlers import persistent

from . import textures, extract, link, looks, scripts

INTERVAL = 1 / 30
MAX_PENDING = 48 << 20
MAX_INSTANCES = 20000
MAX_LAMPS = 500
REFERENCE = "blendermine_reference"  # custom property of what comes from the Minecraft world
GROUND = "blendermine_ground"  # and of its ground, to sculpt: seen in every view (Blender hides the other ones outside of the MC Viewport)
SIGN_TEXT = "blendermine_sign_text"  # the text of an imported sign: the sign shows it in the game


def of_world(data):
    """What comes from the Minecraft world is not a part of the scene."""
    return data.get(REFERENCE) or data.get(GROUND)


class State:
    def __init__(self):
        self.objects = {}
        self.meshes = {}
        self.materials = {}
        self.textures = {}
        self.sounds = {}
        self.dirty_objects = set()
        self.all_meshes = True
        self.dirty_shading = True
        self.dirty_materials = set()  # when only these changed
        self.spread = {}  # material -> how its images lie on the surface, as last sent with the shapes
        self.images = {}  # image -> the materials it is read by
        self.dirty = True
        self.reset = True
        self.last = 0.0
        self.suspended = 0
        self.world_touched = False  # the blocks of the Minecraft world have just changed (terrain.py)
        self.revision = 0  # raised by every change that is not a mere frame change
        self.stats = {"flushes": 0, "meshes": 0, "seconds": 0.0}


state = State()
_lamps = []
after_flush = []


def resync():
    """Send everything again (another file, an undo that renamed things)."""
    revision = state.revision
    state.__init__()
    state.revision = revision + 1


class suspended:
    """No sync while the scene is scrubbed for a bake."""
    def __enter__(self):
        state.suspended += 1

    def __exit__(self, *_):
        state.suspended -= 1


def instance_key(instance, name):
    if not instance.is_instance:
        return name
    ids = [i for i in instance.persistent_id if i != 0x7FFFFFFF]
    parent = instance.parent.name_full if instance.parent else ""
    return "%s>%s>%s" % (parent, name, ".".join(map(str, ids)))


def owner(key, obj):
    """The object of the scene an instance comes from."""
    return key.split(">", 1)[0] if ">" in key and key != obj.name_full else obj.name_full


def is_solid(obj):
    """Players and mobs of Minecraft stand on it and do not walk through it: because of the Collision or the Rigid Body
    physics of Blender, or of the Minecraft panel next to them."""
    original = obj.original
    if original.blendermine_portal.on:
        return False   # one goes through it
    if original.blendermine_solid or original.rigid_body is not None or original.type == 'MESH' and original.blendermine_vehicle.kind != 'NONE':
        return True
    return original.collision is not None and original.collision.use


def instances(depsgraph):
    """(key, mesh key, evaluated object, matrix) of everything with a surface, as the viewport shows it; and of hair."""
    from . import cloth, ground, tight, volumes
    count = 0
    for instance in depsgraph.object_instances:
        obj = instance.object
        if instance.show_self and (obj.type == 'CURVES' or obj.type == 'MESH' and len(obj.particle_systems)) and cloth.is_hair(obj) and not of_world(obj):
            yield instance_key(instance, obj.name_full) + cloth.HAIR, obj.name_full + cloth.HAIR, obj, instance.matrix_world
        if instance.show_self and (obj.type == 'VOLUME' or obj.type == 'MESH' and len(obj.material_slots)) and volumes.is_one(obj) and not of_world(obj):
            yield instance_key(instance, obj.name_full), obj.name_full + volumes.VOLUME, obj, instance.matrix_world   # it has no surface
            continue
        if not instance.show_self or not extract.has_geometry(obj) or of_world(obj) or obj.get(SIGN_TEXT) or obj.blendermine_zone.on or tight.is_basin(obj) or ground.is_tool(obj):
            continue
        name = obj.name_full
        mesh_key = name
        if instance.is_instance and obj.data is not None and instance.parent is not None \
                and instance.parent.name_full == name:
            mesh_key = name + "|" + obj.data.name_full  # geometry made by nodes, instanced by them
        count += 1
        if count > MAX_INSTANCES:
            return
        yield instance_key(instance, name), mesh_key, obj, instance.matrix_world


def _send_mesh(mesh_key, obj, depsgraph):
    from . import cloth, volumes
    arrays = None if mesh_key.endswith(volumes.VOLUME) else cloth.hair_arrays(obj) if mesh_key.endswith(cloth.HAIR) else extract.mesh_arrays(obj, depsgraph, mesh_key)
    if arrays is None:
        link.send({"type": "mesh", "id": mesh_key, "corners": 0, "vertices": 0, "ranges": []})
        return []
    ranges, vertices, index, count = arrays
    link.send({"type": "mesh", "id": mesh_key, "corners": len(index), "vertices": count, "ranges": ranges},
              vertices + index.tobytes())
    state.stats["meshes"] += 1
    return [r[0] for r in ranges]


def _send_image(image):
    signature = (image.size[0], image.size[1], image.filepath, getattr(image, "session_uid", 0))
    if image.source == 'MOVIE':
        from . import films
        signature = ("film", films.real(image), getattr(image, "session_uid", 0))
    if image.source == 'MOVIE' and state.textures.get(image.name_full) != signature:
        film = films.ready(image)
        if film is not None:
            width, height, fps, images, sound = film
            link.send({"type": "texture", "id": image.name_full, "width": width, "height": height, "frames": len(images),
                       "fps": fps, "encoding": "jpeg"}, films.pack(images))
            if sound:
                link.send({"type": "sound", "id": image.name_full + FILM_SOUND, "rate": films.SOUND_RATE}, sound)
            state.textures[image.name_full] = signature
            return True
        return False   # comes later, when the film is read
    if state.textures.get(image.name_full) != signature:
        pixels = extract.image_pixels(image)
        if pixels is None:
            return False
        width, height, data = pixels
        link.send({"type": "texture", "id": image.name_full, "width": width, "height": height}, data)
        state.textures[image.name_full] = signature
    return True


FIELDS = {"color": "texture", "surface": "surface", "relief": "normal", "glow": "glow", "mask": "mask"}  # where each image of a material is named


def _send_made(material, kind, values, layer=""):
    """An image worked out from those that the nodes read. Returns (its name in the game, whether its opacity is all or nothing)."""
    name = textures.SEPARATOR.join(("", kind + layer, material.name_full))
    signature = looks.signature(values)
    known = state.textures.get(name)
    if known is None or known[0] != signature:
        try:
            width, height, data = looks.compose(kind, values)
        except (KeyError, looks.Painted) as error:   # an image that is gone, or not read yet
            print("Blenmine: the %s of %s cannot be read: %s" % (kind, material.name, error))
            return "", False
        link.send({"type": "texture", "id": name, "width": width, "height": height}, data)
        known = state.textures[name] = (signature, kind == "color" and looks.sharp(data))
    return name, known[1]


def _send_material(name):
    plain, _, painted = name.partition(textures.SEPARATOR)
    material = bpy.data.materials.get(plain)
    if material is None:
        return
    info, look = looks.message(material)
    info["id"] = name
    read = {i for one in (look, *look.layers) for values in one.maps.values() for v in values for i in v.images}
    for one in read:
        state.images.setdefault(one, set()).add(plain)
    image = bpy.data.images.get(painted) if painted else None
    if image is not None and look.needs_paint:
        info["nearest"] = False
        if textures.old(image):
            info.update(color=[1.0, 1.0, 1.0, info["color"][3]], blend=look.blended or info["color"][3] < 0.999)
            if textures.other_of(image, "surface") is not None:
                info.update(roughness=1.0, metallic=1.0)
        if _send_image(image):
            info["texture"] = image.name_full
        layers = textures.layers_of(image)
        for i, layer in enumerate(info.get("layers", ())):
            layer["nearest"] = False
            for kind, one in (layers[i] if i < len(layers) else {}).items():
                other = bpy.data.images.get(one)
                if other is not None and other.size[0] and _send_image(other):
                    layer[FIELDS[kind]] = other.name_full
        if "layers" in info and not (layers and all(layer["mask"] for layer in info["layers"])):
            del info["layers"]
        for kind in textures.OTHERS if not look.layers else ():
            other = textures.other_of(image, kind)
            if other is not None and _send_image(other):
                info[FIELDS[kind]] = other.name_full
    elif look.needs_paint:   # nothing painted yet: something near it meanwhile
        info.pop("layers", None)
        old, image = extract.material_info(material)
        if image is not None and _send_image(image):
            info["texture"] = image.name_full
            state.images.setdefault(image.name_full, set()).add(plain)
        info["color"] = old["color"]
        for key, kind, plain_value in (("roughness", "surface", 0.5), ("metallic", "surface", 0.0), ("shine", "glow", [0.0, 0.0, 0.0]), ("emission", "glow", [0.0, 0.0, 0.0])):
            if kind in look.painted and info[key] in (1.0, plain_value) or kind == "glow" and kind in look.painted:
                info[key] = plain_value
        if look.film_mapped:
            info["film"] = 400.0
        info["blend"] = look.blended or info["color"][3] < 0.999
    else:
        for kind, values in look.maps.items():
            if kind == "color" and look.image is not None:
                if _send_image(look.image):
                    info["texture"] = look.image.name_full
                    cut = look.alpha_mapped and _sharp(look.image)
            else:
                info[FIELDS[kind]], cut = _send_made(material, kind, values)
            if kind == "color" and info["texture"] and look.alpha_mapped and cut and not look.blended:
                info["cut"], info["blend"] = True, False
        for i, one in enumerate(look.layers):
            layer = info["layers"][i]
            for kind, values in one.maps.items():
                layer[FIELDS[kind]], _ = _send_made(material, kind, values, str(i))
            layer["cut"], layer["blend"] = info["cut"], info["blend"]
    for one in (info, *info.get("layers", ())):
        for key in ("metallic", "roughness", "occlusion", "relief", "specular", "ior", "transmission", "soft", "coat", "coatRoughness", "sheen"):
            one[key] = round(float(one[key]), 5)
    signature = json.dumps(info, sort_keys=True)
    if state.materials.get(name) != signature:
        state.materials[name] = signature
        link.send(info)


_sharpness = {}


def _sharp(image):
    """Whether the opacity of an image is all or nothing; looked at once for each state of its pixels."""
    key = (looks.versions.get(image.name_full, 0), getattr(image, "session_uid", 0), tuple(image.size))
    known = _sharpness.get(image.name_full)
    if known is None or known[0] != key:
        if image.source == 'MOVIE':
            return False
        pixels = extract.image_pixels(image)
        known = _sharpness[image.name_full] = (key, pixels is not None and looks.sharp(pixels[2]))
    return known[1]


def lamp_color(data):
    """Red, green, blue as they look on a screen, the strongest being 1."""
    color = [max(c, 0.0) for c in data.color]
    if getattr(data, "use_temperature", False):
        color = [a * b for a, b in zip(color, data.temperature_color)]
    most = max(max(color), 1e-6)
    return [round(float(v), 3) for v in extract.linear_to_srgb([c / most for c in color])]


shining = []  # for their shadows (ambiance.py)
glows = []  # as _lamps, with the colour of each (ambiance.py sends them)


def _send_lamps(depsgraph, again):
    """Lamps light the blocks of Minecraft, whose light has 15 levels and no colour. The sun is the one of Minecraft."""
    global _lamps
    lamps = []
    glows.clear()
    shining.clear()
    for instance in depsgraph.object_instances:
        obj = instance.object
        if obj.type != 'LIGHT' or obj.data.type == 'SUN' or not instance.show_self or len(lamps) >= MAX_LAMPS:
            continue
        power = obj.data.energy * 2 ** getattr(obj.data, "exposure", 0.0) * max(obj.data.color)
        level = round(3 + 4 * math.log10(max(power, 0.01)))
        if level > 0:
            lamps.append([round(v, 3) for v in instance.matrix_world.translation] + [min(level, 15)])
            glows.append(lamps[-1] + lamp_color(obj.data))
            if getattr(obj.data, "use_shadow", True):
                ahead = instance.matrix_world.to_3x3() @ Vector((0.0, 0.0, -1.0))
                cone = [-2.0, -2.0]
                if obj.data.type == 'SPOT':
                    half = obj.data.spot_size / 2.0
                    cone = [math.cos(half), math.cos(half * (1.0 - obj.data.spot_blend))]
                elif obj.data.type == 'AREA':
                    cone = [-0.02, 0.35]   # one side only
                size = max(obj.data.size, 0.05) / 2.0 if obj.data.type == 'AREA' else obj.data.shadow_soft_size
                shining.append(lamps[-1] + [round(v, 4) for v in (*ahead.normalized(), *cone, size)])
    if not again and lamps == _lamps or again and not lamps:
        _lamps = lamps
        return
    _lamps = lamps
    link.send({"type": "lamps", "items": lamps})


MAX_SPEAKERS, SOUND_RATE, SOUND_SECONDS = 32, 22050, 60
_speakers = None


def _sound_samples(sound, seconds=SOUND_SECONDS):
    """The sound as Minecraft plays it where a speaker stands: mono, 16 bits, at most a minute."""
    import aud
    import os
    import tempfile
    path = bpy.path.abspath(sound.filepath)
    temporary = None
    if sound.packed_file is not None or not os.path.isfile(path):
        if sound.packed_file is None:
            return None
        temporary = os.path.join(tempfile.gettempdir(), "blendermine_sound_%d%s" % (os.getpid(), os.path.splitext(sound.filepath)[1] or ".wav"))
        with open(temporary, "wb") as out:
            out.write(sound.packed_file.data)
        path = temporary
    try:
        data = aud.Sound(path).rechannel(1).resample(SOUND_RATE, False).limit(0, seconds).data()
    finally:
        if temporary is not None:
            os.remove(temporary)
    import numpy as np
    return (np.clip(data[:, 0], -1.0, 1.0) * 32767).astype("<i2").tobytes()


FILM_SOUND = "#sound"


def _film_speakers(depsgraph, items):
    """An object that shows a film with a sound is a speaker too, in its middle; its sound follows the images."""
    from . import films
    from mathutils import Vector
    for instance in depsgraph.object_instances:
        obj = instance.object
        if obj.type != 'MESH' or not instance.show_self or of_world(obj) or len(items) >= MAX_SPEAKERS:
            continue
        for slot in obj.material_slots:
            if slot.material is None:
                continue
            _, image = extract.material_info(slot.material)
            if image is None or image.source != 'MOVIE':
                continue
            film = films.ready(image)
            if film is None or not film[4]:
                continue
            middle = sum((Vector(corner) for corner in obj.bound_box), Vector()) / 8.0
            at = instance.matrix_world @ middle
            items.append([round(v, 3) for v in at] + [image.name_full + FILM_SOUND, 1.0, 1.0, 24.0, round(len(film[3]) / film[2], 4)])
            break


def _send_speakers(depsgraph, again):
    """Speakers loop their sound in the world, where they are."""
    global _speakers
    items = []
    _film_speakers(depsgraph, items)
    for instance in depsgraph.object_instances:
        obj = instance.object
        if obj.type != 'SPEAKER' or obj.data.sound is None or obj.data.muted or len(items) >= MAX_SPEAKERS:
            continue
        sound = obj.data.sound.original
        signature = (sound.filepath, sound.packed_file is not None, getattr(sound, "session_uid", 0))
        if state.sounds.get(sound.name_full) != signature:
            try:
                samples = _sound_samples(sound)
            except Exception as error:   # a format aud cannot read
                print("Blenmine: the sound %s cannot be read: %s" % (sound.name, error))
                samples = None
            state.sounds[sound.name_full] = signature
            if samples:
                link.send({"type": "sound", "id": sound.name_full, "rate": SOUND_RATE}, samples)
        distance = obj.data.distance_max if obj.data.distance_max < 1e6 else 24.0
        items.append([round(v, 3) for v in instance.matrix_world.translation] + [sound.name_full, round(obj.data.volume, 3), round(obj.data.pitch, 3),
                                                                                round(min(max(distance, 1.0), 48.0), 2)])
    if not again and items == _speakers or again and not items:
        _speakers = items
        return
    _speakers = items
    link.send({"type": "speakers", "items": items})


def flush(depsgraph=None):
    """Compare the evaluated scene with what Minecraft has and send the difference."""
    if not link.connected() or state.suspended:
        return
    scene, view_layer = extract.scene_of_window()
    if scene is None:
        return
    if depsgraph is None:
        depsgraph = view_layer.depsgraph
        if depsgraph is None:
            return
    if link.pending_bytes() > MAX_PENDING:
        return  # Minecraft is behind: the next flush sends the latest state only
    started = time.perf_counter()
    again = state.reset
    if again:
        state.objects.clear()
        state.meshes.clear()
        state.materials.clear()
        state.textures.clear()
        state.sounds.clear()
        from . import bake
        bake.forget()
        link.send({"type": "reset"})
        state.reset = False
    dirty, everything = state.dirty_objects, state.all_meshes
    shading, restyled = state.dirty_shading, state.dirty_materials
    state.dirty_objects, state.all_meshes, state.dirty, state.dirty_shading, state.dirty_materials = set(), False, False, False, set()
    moved = set()  # the materials whose images lie in another way: the shapes carry it
    for name in list(state.spread) if shading or restyled else ():
        if shading or name in restyled:
            now = looks.spread_of(name)
            if now != state.spread[name]:
                moved.add(name)
                state.spread[name] = now

    seen, seen_meshes, changed, matrices, owners = set(), set(), [], [], {}
    for key, mesh_key, obj, matrix in instances(depsgraph):
        if key in seen:
            continue
        seen.add(key)
        if mesh_key not in seen_meshes:
            seen_meshes.add(mesh_key)
            if everything or mesh_key not in state.meshes or obj.name_full in dirty \
                    or moved and any(n.partition(textures.SEPARATOR)[0] in moved for n in state.meshes[mesh_key]):
                state.meshes[mesh_key] = _send_mesh(mesh_key, obj, depsgraph)
        base = owner(key, obj)
        if base != key:
            owners[key] = base
        flat = np.array(matrix, dtype="<f4").tobytes()
        solid = is_solid(obj) and not mesh_key.endswith(("#hair", "#volume"))
        signature = (mesh_key, flat, solid)
        if state.objects.get(key) != signature:
            state.objects[key] = signature
            changed.append([key, mesh_key, solid])
            matrices.append(flat)

    used = {name for names in state.meshes.values() for name in names if name}
    for name in used:
        plain = name.partition(textures.SEPARATOR)[0]
        if shading or name not in state.materials or plain in restyled:
            _send_material(name)
        if plain not in state.spread:
            state.spread[plain] = looks.spread_of(plain)
    if changed:
        link.send({"type": "objects", "items": changed}, b"".join(matrices))
    gone = [key for key in state.objects if key not in seen]
    gone_meshes = [key for key in state.meshes if key not in seen_meshes]
    for key in gone:
        del state.objects[key]
    for key in gone_meshes:
        del state.meshes[key]
    if gone or gone_meshes:
        link.send({"type": "remove", "objects": gone, "meshes": gone_meshes})
    scripts.send(scene, depsgraph, owners, again)
    _send_lamps(depsgraph, again)
    _send_speakers(depsgraph, again)
    from . import water, extras
    water.send(scene, depsgraph, again)
    extras.send(scene, depsgraph, again)
    commit(scene)
    water.refresh(scene, depsgraph)
    for task in after_flush:
        task()
    state.last = time.perf_counter()
    state.stats["flushes"] += 1
    state.stats["seconds"] += state.last - started


def commit(scene):
    """What was sent since the last commit is one state of the scene."""
    link.send({
        "type": "commit",
        "frame": scene.frame_current,
        "playing": any(w.screen.is_animation_playing for w in bpy.data.window_managers[0].windows),
        "dirty": bpy.data.is_dirty,
        "file": bpy.data.filepath,
    })


def _from_minecraft(data, touched):
    """The blocks, the sky and the sun of Minecraft are not changes of the scene."""
    if of_world(data):
        return True
    return touched and (data.is_embedded_data or isinstance(data, (bpy.types.Scene, bpy.types.Collection)))


def _in_place(obj):
    """It is where Minecraft has it already."""
    known = state.objects.get(obj.name_full)
    return known is not None and known[1] == np.array(obj.matrix_world, dtype="<f4").tobytes()


def _note(depsgraph, frame_change):
    touched, state.world_touched = state.world_touched, False
    changed = False
    for update in depsgraph.updates:
        data = update.id
        if _from_minecraft(data, touched):
            continue
        if touched and isinstance(data, bpy.types.Object) and update.is_updated_shading \
                and not update.is_updated_geometry and (not update.is_updated_transform or _in_place(data)):
            continue  # Blender looks again at every object when the blocks come
        changed = True
        if isinstance(data, bpy.types.Object):
            if update.is_updated_geometry:
                state.dirty_objects.add(data.name_full)
        elif isinstance(data, (bpy.types.Material, bpy.types.NodeTree, bpy.types.Image, bpy.types.Texture)):
            if isinstance(data, bpy.types.Material):
                from . import water
                water.material_changed(data.name_full)
                state.dirty_materials.add(data.name_full)
            elif not data.is_embedded_data:  # the nodes of a material come with the material
                state.dirty_shading = True
            if isinstance(data, bpy.types.Image):
                looks.touch(data.name_full)
                state.textures.pop(data.name_full, None)
        state.dirty = True
    if not frame_change and changed:
        state.revision += 1


def _on_update(scene, depsgraph, frame_change):
    if state.suspended:
        return
    try:
        if depsgraph.mode != 'VIEWPORT':
            return  # a render evaluates its own copy
        _note(depsgraph, frame_change)
        if frame_change:
            from . import water
            state.dirty = state.dirty or water.wanted(scene)  # its waves go on with the timeline
        current, _ = extract.scene_of_window()
        if current is None or scene.name_full != current.name_full:
            return
        if state.dirty and time.perf_counter() - state.last >= INTERVAL:
            flush(depsgraph)
    except Exception:
        traceback.print_exc()


@persistent
def _depsgraph_update(scene, depsgraph):
    _on_update(scene, depsgraph, False)


@persistent
def _frame_change(scene, depsgraph):
    _on_update(scene, depsgraph, True)


@persistent
def _all_changed(*_):
    state.all_meshes = state.dirty_shading = state.dirty = True
    state.revision += 1


@persistent
def _loaded(*_):
    resync()


_painted = {}  # image -> what its pixels were
_turn = 0


def _painted_images():
    """Painting does not go through the dependency graph: look at the images that are not saved, one after the other."""
    global _turn
    names = [name for name in state.images if (image := bpy.data.images.get(name)) is not None and image.is_dirty and image.source != 'MOVIE' and image.size[0]]
    if not names:
        return
    _turn += 1
    name = names[_turn % len(names)]
    _, view_layer = extract.scene_of_window()
    obj = view_layer.objects.active if view_layer else None
    if obj is not None and obj.mode == 'TEXTURE_PAINT':  # the one under the brush first
        canvas = obj.active_material.paint_active_slot if obj.active_material is not None else -1
        images = obj.active_material.texture_paint_images if obj.active_material is not None else ()
        if 0 <= canvas < len(images) and images[canvas] is not None and images[canvas].name_full in names:
            name = images[canvas].name_full
    image = bpy.data.images[name]
    data = np.empty(image.size[0] * image.size[1] * 4, dtype=np.float32)
    image.pixels.foreach_get(data)
    now = zlib.crc32(data)
    if _painted.get(name) != now:
        _painted[name] = now
        looks.touch(name)
        state.textures.pop(name, None)
        state.dirty_materials.update(state.images[name])
        state.dirty = True


_tick_count = 0


def _tick():
    global _tick_count
    try:
        _tick_count += 1
        if _tick_count % 15 == 0:
            _painted_images()
            if scripts.changed():
                state.dirty = True
                state.revision += 1
        if state.dirty and not state.suspended:
            flush()
    except Exception:
        state.dirty = False
        traceback.print_exc()
    return INTERVAL


@link.on("resync")
def _resync(_message, _blob):
    resync()


_HANDLERS = (
    ("depsgraph_update_post", _depsgraph_update),
    ("frame_change_post", _frame_change),
    ("undo_post", _all_changed),
    ("redo_post", _all_changed),
    ("load_post", _loaded),
)


def register():
    for group, handler in _HANDLERS:
        getattr(bpy.app.handlers, group).append(handler)
    bpy.app.timers.register(_tick, first_interval=INTERVAL, persistent=True)


def unregister():
    for group, handler in _HANDLERS:
        if handler in getattr(bpy.app.handlers, group):
            getattr(bpy.app.handlers, group).remove(handler)
    if bpy.app.timers.is_registered(_tick):
        bpy.app.timers.unregister(_tick)
