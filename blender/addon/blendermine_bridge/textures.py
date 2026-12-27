# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Minecraft draws images, not networks of nodes: noise, bricks, gradients and mixes are painted here, on request, in an
image per object, which goes with the scene."""
import json

import bpy
import numpy as np

from . import extract, looks, sync

LAYER = "Minecraft"   # the UV map of these images
SEPARATOR = looks.SEPARATOR    # between the name of a material and the image that stands for its colours

# on the image of colours: the names of those that go with it. The surface: roughness in red, metal in green, ambient occlusion in blue
OTHERS = {"surface": "blendermine_surface", "relief": "blendermine_relief", "glow": "blendermine_glow"}
FORMAT, NOW = "blendermine_format", 2   # since 2, what is a number in the material is not in the images


def needed(material):
    """Some of its look comes from nodes that only Blender can work out."""
    return material is not None and material.node_tree is not None and looks.read(material).needs_paint


def worked_out(material):
    """Its colour is more than one image as it is: what the water, that has one image, cannot show by itself."""
    socket = looks.color_socket(looks.shader_of(material)[0]) if material is not None else None
    node = looks.feed(socket.socket, socket.path)[0] if socket is not None else None
    return node is not None and node.type not in {'TEX_IMAGE', 'RGB'}


def other_of(image, kind):
    """The image of the surface, the relief or the glow that goes with an image of colours."""
    name = image.get(OTHERS[kind]) if image is not None else None
    other = bpy.data.images.get(name) if name else None
    return other if other is not None and other.size[0] > 0 else None


LAYERS = "blendermine_layers"


def layers_of(image):
    """For a mix of shaders: the images of each, by kind."""
    try:
        return json.loads(image.get(LAYERS, "[]")) if image is not None else []
    except ValueError:
        return []


def old(image):
    """Painted by an older version, that put the numbers of the material in it too."""
    return image.get(FORMAT, 1) < NOW


def of(obj):
    """The image of an object, if it has one that can be used."""
    image = getattr(obj.original, "blendermine_texture", None)
    return image if image is not None and image.size[0] > 0 else None


def candidates(scene):
    return [obj for obj in scene.objects if obj.type == 'MESH' and not sync.of_world(obj) and obj.visible_get()
            and len(obj.data.polygons) and any(needed(slot.material) for slot in obj.material_slots)]


def _unwrap(context, obj):
    """The UV map for the image: every face has its own place."""
    layers = obj.data.uv_layers
    if LAYER in layers:
        layers.remove(layers[LAYER])
    active, rendered = layers.active_index, next((i for i, layer in enumerate(layers) if layer.active_render), -1)
    layer = layers.new(name=LAYER, do_init=False)
    if layer is None:
        return False  # eight already
    layers.active = layers[LAYER]
    bpy.ops.object.mode_set(mode='EDIT')
    bpy.ops.mesh.reveal(select=True)
    bpy.ops.mesh.select_all(action='SELECT')
    bpy.ops.uv.smart_project(angle_limit=1.15, island_margin=0.01)
    bpy.ops.object.mode_set(mode='OBJECT')
    layers = obj.data.uv_layers
    if rendered >= 0:
        layers[rendered].active_render = True  # what the nodes of the material read
        layers.active_index = active
    return True


class _Painted:
    """While it lasts, a material shines with what is to be painted (nothing changes for its relief), and the image to paint
    is the active node. What is a plain number in the material is white: the game multiplies it with the number."""

    def __init__(self, material, image, kind, layer=None):
        self.tree = tree = material.node_tree
        self.output = tree.get_output_node('CYCLES') or tree.get_output_node('ALL')
        self.active = tree.nodes.active
        self.made, self.before, self.changed = [], None, False
        self.opened, self.moved = [], []   # what was added to groups; the links of before
        leaves = looks.leaves_of(material) if layer is not None else []
        leaves = leaves[:looks.MAX_LAYERS] if len(leaves) > 1 else []
        if kind == "relief" and leaves and self.output is not None:  # the relief of this shader alone
            surface = self.output.inputs["Surface"]
            self.before = surface.links[0].from_socket if surface.is_linked else None
            leaf = leaves[min(layer, len(leaves) - 1)][0]
            tree.links.new(self._out_of_groups(leaf.node.outputs[0], leaf.path), surface)
        if kind != "relief" and self.output is not None:
            surface = self.output.inputs["Surface"]
            self.before = surface.links[0].from_socket if surface.is_linked else None
            self.changed = True
            self._light(tree, ())
            shine = self._new('ShaderNodeEmission')
            shine.inputs["Color"].default_value = (1.0, 1.0, 1.0, 1.0)
            shader, holes = looks.shader_of(material)
            absent = layer is not None and layer >= max(1, len(leaves))
            if leaves:
                shader, holes = leaves[min(layer, len(leaves) - 1)]
            if kind == "opacity" and (leaves or absent):
                holes = [(socket, other) for socket, other in holes if socket.is_linked or not other and socket.default_value < 0.999 or other and socket.default_value > 0.001]
                shine.inputs["Strength"].default_value = 0.0 if absent else 1.0
                for socket, other in holes:  # what is the same everywhere counts too
                    if not socket.is_linked:
                        shine.inputs["Strength"].default_value *= 1.0 - socket.default_value if other else socket.default_value
                alone = shader.get("Alpha") if shader is not None else None
                if leaves and alone is not None and not alone.is_linked:
                    shine.inputs["Strength"].default_value *= alone.default_value
            if kind == "color" and leaves:  # white if it is a number, which the mix needs
                own = looks.color_socket(shader)
                if own is not None and not own.is_linked:
                    shine.inputs["Color"].default_value = tuple(own.default_value) if shader.type != 'EMISSION' or looks.drawn(shader) else (0.0, 0.0, 0.0, 1.0)
            if kind == "surface":
                combine = self._new('ShaderNodeCombineColor')
                sockets = (shader.get("Roughness", "RoughnessU") if shader is not None else None, shader.get("Metallic") if shader is not None else None,
                           looks.occlusion_socket(material))
                for channel, socket in zip(("Red", "Green", "Blue"), sockets):
                    combine.inputs[channel].default_value = 1.0
                    self._follow(socket, combine.inputs[channel])
                tree.links.new(combine.outputs[0], shine.inputs["Color"])
            elif kind == "film":
                shine.inputs["Strength"].default_value = 1.0 / looks.FILM
                film = shader.get("Thin Film Thickness") if shader is not None else None
                self._follow(film, shine.inputs["Color"])
                if film is None or not film.is_linked:
                    shine.inputs["Strength"].default_value = 1.0
            elif kind == "opacity":
                alpha = shader.get("Alpha") if shader is not None else None
                last = None
                for socket, other in [(alpha, False)] + holes:
                    if socket is None or not socket.is_linked:
                        continue
                    step = self._new('ShaderNodeMath')
                    step.operation, step.use_clamp = 'MULTIPLY', True
                    step.inputs[1].default_value = 1.0
                    if last is not None:
                        tree.links.new(last, step.inputs[1])
                    if other:
                        rest = self._new('ShaderNodeMath')
                        rest.operation, rest.inputs[0].default_value = 'SUBTRACT', 1.0
                        self._follow(socket, rest.inputs[1])
                        tree.links.new(rest.outputs[0], step.inputs[0])
                    else:
                        self._follow(socket, step.inputs[0])
                    last = step.outputs[0]
                if last is not None:
                    tree.links.new(last, shine.inputs["Color"])
            elif kind == "glow" or not leaves or shader.type != 'EMISSION' or looks.drawn(shader):
                self._follow(looks.color_socket(shader) if kind == "color" else looks.glow_socket(shader), shine.inputs["Color"])
            tree.links.new(shine.outputs[0], surface)
        self.target = self._new('ShaderNodeTexImage')
        self.target.image = image
        tree.nodes.active = self.target

    def _new(self, kind):
        node = self.tree.nodes.new(kind)
        self.made.append(node)
        return node

    def _follow(self, socket, into):
        if socket is not None:
            node, out, path, _kinds = looks.feed(socket.socket, socket.path)
            if node is not None:
                self.tree.links.new(self._out_of_groups(out, path), into)

    def _out_of_groups(self, out, path):
        """An output that is in groups, brought out of them by outputs that these get for a moment."""
        for group in reversed(path):
            inside = group.node_tree
            if not inside.is_editable:
                raise RuntimeError("its group %s is in another file" % inside.name)
            kind = {'RGBA': "NodeSocketColor", 'VECTOR': "NodeSocketVector", 'SHADER': "NodeSocketShader"}.get(out.type, "NodeSocketFloat")
            item = inside.interface.new_socket(name="Blenmine", in_out='OUTPUT', socket_type=kind)
            self.opened.append((inside, item))
            end = next(n for n in inside.nodes if n.type == 'GROUP_OUTPUT' and n.is_active_output)
            inside.links.new(out, next(s for s in end.inputs if s.identifier == item.identifier))
            out = next(s for s in group.outputs if s.identifier == item.identifier)
        return out

    def _light(self, tree, path):
        """Cycles does not know Shader to RGB: the colour of the shader takes its place, as in looks.py."""
        for node in list(tree.nodes):
            if node.type == 'GROUP' and node.node_tree is not None and len(path) < 6 and node.node_tree.is_editable:
                self._light(node.node_tree, path + (node,))
            elif node.type == 'SHADERTORGB' and not node.mute and any(s.is_linked for s in node.outputs):
                color = looks.color_socket(looks.first_shader(node.inputs[0], path))
                source, out, where, _kinds = looks.feed(color.socket, color.path) if color is not None else (None, None, path, ())
                if source is None or where != path:
                    plain = tree.nodes.new('ShaderNodeRGB')
                    plain.outputs[0].default_value = (tuple(color.default_value)[:3] if color is not None and source is None else (1.0, 1.0, 1.0)) + (1.0,)
                    self.moved.append((tree, plain, None, None))
                    out = plain.outputs[0]
                whole = tree.nodes.new('ShaderNodeValue')
                whole.outputs[0].default_value = 1.0
                self.moved.append((tree, whole, None, None))
                for own, other in zip(node.outputs, (out, whole.outputs[0])):
                    for target in [link.to_socket for link in own.links]:
                        self.moved.append((tree, None, own, target))
                        tree.links.new(other, target)

    def restore(self):
        for inside, item in reversed(self.opened):
            inside.interface.remove(item)
        for tree, node, own, target in reversed(self.moved):
            if node is None:
                tree.links.new(own, target)
            else:
                tree.nodes.remove(node)
        self.opened, self.moved = [], []
        if self.before is not None:
            self.tree.links.new(self.before, self.output.inputs["Surface"])
        for node in self.made:
            self.tree.nodes.remove(node)
        self.tree.nodes.active = self.active


def _bake(materials, image, kind, layer=None):
    painted = []
    try:
        for material in materials:
            painted.append(_Painted(material, image, kind, layer))
        if kind == "relief":
            bpy.ops.object.bake(type='NORMAL', normal_space='TANGENT', uv_layer=LAYER)
        else:
            bpy.ops.object.bake(type='EMIT', uv_layer=LAYER)
    finally:
        for material in painted:
            material.restore()


def _made(name, size, before, plain):
    """An image to paint in: the one of the last time if it is still there."""
    if before is not None and before.depth not in {0, 32}:
        before = None  # of an older version, that had no room for the film
    if before is None:
        before = bpy.data.images.new(name, size, size, alpha=True)
        before.alpha_mode = 'CHANNEL_PACKED'
        if plain:
            before.colorspace_settings.name = 'Non-Color'
    elif tuple(before.size) != (size, size):
        before.scale(size, size)
    return before


def _done(image):
    image.pack()
    looks.touch(image.name_full)
    sync.state.textures.pop(image.name_full, None)


def _merge(image, opacity):
    """The opacity goes with the colours."""
    count = image.size[0] * image.size[1] * 4
    colors, other = np.empty(count, dtype=np.float32), np.empty(count, dtype=np.float32)
    image.pixels.foreach_get(colors)
    opacity.pixels.foreach_get(other)
    colors[3::4] = other[::4]
    image.pixels.foreach_set(colors)
    image.update()


def _numbers_of(image):
    data = np.empty(image.size[0] * image.size[1] * 4, dtype=np.float32)
    image.pixels.foreach_get(data)
    return data.reshape(-1, 4)


def _paint_layers(obj, image, size, materials, read):
    """Each shader of a mix has its own images; then what all of them look like together."""
    count = max(len(look.layers) for look in read)
    before = layers_of(image)
    made, raws, bases = [], [], []
    for i in range(count):
        kinds = {kind for look in read if i < len(look.layers) for kind in look.layers[i].kinds}
        names = {}
        had = before[i] if i < len(before) else {}

        def one(kind):
            other = _made("Minecraft %s %d %s" % (kind, i + 1, obj.name), size, bpy.data.images.get(had.get(kind, "")), kind in {"surface", "relief"})
            names[kind] = other.name
            return other
        color, raw = one("color"), _made("Minecraft opacity " + obj.name, size, None, True)
        try:
            _bake(materials, color, "color", i)
            _bake(materials, raw, "opacity", i)
            raws.append(_numbers_of(raw)[:, :1].copy())
        finally:
            bpy.data.images.remove(raw)
        bases.append(_numbers_of(color).copy())
        for kind in ("surface", "relief", "glow"):
            if kind in kinds:
                other = one(kind)
                _bake(materials, other, kind, i)
                if kind == "surface" and any(i < len(look.layers) and look.layers[i].film_mapped for look in read):
                    film = _made("Minecraft film " + obj.name, size, None, True)
                    try:
                        _bake(materials, film, "film", i)
                        _merge(other, film)
                    finally:
                        bpy.data.images.remove(film)
                _done(other)
        one("mask")
        made.append(names)
    opacity = np.clip(sum(raws), 0.0, 1.0)
    parts = [raw / np.maximum(opacity, 1e-3) for raw in raws]
    plain = np.clip(sum(part * looks._to_linear(base[:, :3]) for part, base in zip(parts, bases)), 0.0, 1.0)
    whole = np.concatenate((extract.linear_to_srgb(plain), opacity), axis=1).astype(np.float32)

    def write(target, data):
        target.pixels.foreach_set(data.ravel())
        target.update()
        _done(target)
    for names, part, base in zip(made, parts, bases):
        base[:, 3:] = opacity
        write(bpy.data.images[names["color"]], base)
        write(bpy.data.images[names["mask"]], np.concatenate((whole[:, :3], np.clip(part, 0.0, 1.0)), axis=1).astype(np.float32))
    image.pixels.foreach_set(whole.ravel())
    image.update()
    image[LAYERS] = json.dumps(made)
    for key in OTHERS.values():
        if key in image:
            del image[key]


def _uses(tree, types, depth=0):
    return tree is not None and depth < 5 and any(n.type in types or n.type == 'GROUP' and _uses(n.node_tree, types, depth + 1) for n in tree.nodes)


def paint(context, objects, size):
    """Returns (how many were painted, names of those that could not be)."""
    scene, layer = context.scene, context.view_layer
    if context.object is not None and context.object.mode != 'OBJECT':
        bpy.ops.object.mode_set(mode='OBJECT')
    chosen, active = list(context.selected_objects), layer.objects.active
    cycles, bake = scene.cycles, scene.render.bake
    kept = [(scene.render, "engine"), (cycles, "samples"), (cycles, "device"), (cycles, "bake_type"), (cycles, "use_denoising"),
            (bake, "use_selected_to_active"), (bake, "use_clear"), (bake, "margin"), (bake, "target"), (bake, "normal_r"), (bake, "normal_g"), (bake, "normal_b")]
    kept = [(where, name, getattr(where, name)) for where, name in kept]
    done, failed = 0, []
    with sync.suspended():
        try:
            scene.render.engine = 'CYCLES'
            cycles.samples, cycles.device, cycles.use_denoising = 4, 'CPU', False
            bake.use_selected_to_active, bake.use_clear, bake.margin, bake.target = False, True, 4, 'IMAGE_TEXTURES'
            bake.normal_r, bake.normal_g, bake.normal_b = 'POS_X', 'POS_Y', 'POS_Z'
            for obj in objects:
                try:
                    if obj.data.library is not None or obj.data.shape_keys is not None and obj.data.is_editmode:
                        raise RuntimeError("linked data")
                    bpy.ops.object.select_all(action='DESELECT')
                    obj.select_set(True)
                    layer.objects.active = obj
                    if not _unwrap(context, obj):
                        raise RuntimeError("8 UV maps already")
                    image = obj.blendermine_texture
                    if image is None:
                        image = bpy.data.images.new("Minecraft " + obj.name, size, size)
                        obj.blendermine_texture = image
                    elif tuple(image.size) != (size, size):
                        image.scale(size, size)
                    materials = list({slot.material for slot in obj.material_slots if slot.material is not None and slot.material.node_tree is not None})
                    read = [looks.read(material) for material in materials]
                    # what the neighbours hide, or round edges, needs more than one look
                    cycles.samples = 24 if any(_uses(m.node_tree, {'AMBIENT_OCCLUSION', 'BEVEL'}) for m in materials) else 4
                    if any(look.needs_paint and look.layers for look in read):
                        image.alpha_mode = 'CHANNEL_PACKED'
                        _paint_layers(obj, image, size, materials, read)
                        image[FORMAT] = NOW
                        _done(image)
                        done += 1
                        continue
                    if LAYERS in image:
                        del image[LAYERS]
                    _bake(materials, image, "color")
                    if any(look.needs_paint and look.alpha_mapped for look in read):
                        opacity = _made("Minecraft opacity " + obj.name, size, None, True)
                        try:
                            _bake(materials, opacity, "opacity")
                            _merge(image, opacity)
                        finally:
                            bpy.data.images.remove(opacity)
                    for kind, key in OTHERS.items():
                        if any(kind in look.painted for look in read):
                            other = _made("Minecraft %s %s" % (kind, obj.name), size, other_of(image, kind), kind != "glow")
                            image[key] = other.name
                            _bake(materials, other, kind)
                            if kind == "surface" and any(look.needs_paint and look.film_mapped for look in read):
                                film = _made("Minecraft film " + obj.name, size, None, True)
                                try:
                                    _bake(materials, film, "film")
                                    _merge(other, film)
                                finally:
                                    bpy.data.images.remove(film)
                            _done(other)
                        elif key in image:
                            del image[key]
                    image[FORMAT] = NOW
                    _done(image)
                    done += 1
                except RuntimeError as error:
                    print("Blenmine: the colours of %s were not painted: %s" % (obj.name, error))
                    failed.append(obj.name)
        finally:
            for where, name, value in kept:
                setattr(where, name, value)
            bpy.ops.object.select_all(action='DESELECT')
            for obj in chosen:
                obj.select_set(True)
            layer.objects.active = active
    for obj in objects:
        obj[PAINTED] = _state_of(obj)  # also when it failed: not again until it changes
    state = sync.state
    state.dirty_objects.update(obj.name_full for obj in objects)
    state.dirty = state.dirty_shading = True
    state.revision += 1
    return done, failed


# ---------------------------------------------------------------- by itself

PAINTED = "blendermine_painted"   # on the object: what its materials and faces were when they were last painted
_seen = {"revision": None, "since": 0.0}


def _state_of(obj):
    from . import ambiance
    materials = sorted({slot.material for slot in obj.material_slots if slot.material is not None}, key=lambda m: m.name_full)
    # the numbers of the shader itself are not painted: they go to the game as they are, at once
    parts = [NOW] + [3 for m in materials if looks.beyond(m.node_tree)] + [(m.name_full, ambiance._signature(m.node_tree, without='BSDF_PRINCIPLED') if m.node_tree is not None else "") for m in materials]
    import hashlib
    return hashlib.blake2b(repr((parts, len(obj.data.polygons), len(obj.data.vertices), obj.data.name_full)).encode(), digest_size=12).hexdigest()


def stale(scene):
    """The objects whose procedural colours changed since they were last painted, or were never painted."""
    return [obj for obj in candidates(scene) if obj.get(PAINTED) != _state_of(obj) or of(obj) is None]


def _context():
    manager = bpy.data.window_managers[0]
    for window in manager.windows:
        for area in window.screen.areas:
            if area.type == 'VIEW_3D':
                region = next((r for r in area.regions if r.type == 'WINDOW'), None)
                return dict(window=window, area=area, region=region, scene=window.scene, view_layer=window.view_layer)
    return None


def _auto():
    """Paints, a moment after the last change, what changed: as if one had pressed the button."""
    import time
    try:
        from . import link
        scene, _ = extract.scene_of_window()
        if scene is None or not scene.blendermine_auto_paint or not link.connected() or sync.state.suspended:
            return 1.0
        if _seen["revision"] != sync.state.revision:
            _seen["revision"], _seen["since"] = sync.state.revision, time.perf_counter()
            return 0.5
        if time.perf_counter() - _seen["since"] < 1.0 or bpy.context.mode != 'OBJECT':
            return 0.5
        if any(w.screen.is_animation_playing for w in bpy.data.window_managers[0].windows):
            return 1.0
        objects = stale(scene)
        where = _context()
        if not objects or where is None:
            return 1.0
        with bpy.context.temp_override(**where):
            for obj in objects:
                size = of(obj).size[0] if of(obj) is not None else 512
                paint(bpy.context, [obj], size)
        _seen["revision"] = sync.state.revision  # its own changes do not count
    except Exception:
        import traceback
        traceback.print_exc()
    return 1.0


def register():
    bpy.types.Scene.blendermine_auto_paint = bpy.props.BoolProperty(
        name="Convert Procedural Colors by Themselves", default=True,
        description="A moment after a procedural material changes, its colors, opacity, roughness, metal, relief and glow are painted into images that Minecraft shows")
    bpy.app.timers.register(_auto, first_interval=2.0, persistent=True)


def unregister():
    if bpy.app.timers.is_registered(_auto):
        bpy.app.timers.unregister(_auto)
    del bpy.types.Scene.blendermine_auto_paint
