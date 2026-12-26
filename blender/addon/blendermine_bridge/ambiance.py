# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The look of the world around a scene, in the game:

- the shadows of its objects on the blocks (ObjectShadows.java draws them; here, only whether it does);
- a Sun lamp that follows the time of the game, or that gives its time to the game (SceneSun.java);
- its World as the sky, rendered once by Cycles into an equirectangular image (Ambiance.java draws it);
- its compositor on the picture of the game: Blender's own compositor works out what it does to each colour, once, on a
  table of colours; what spreads over the picture (glare, blur, lens, pixels, vignette) is read from its nodes and done by
  the game (Ambiance.java, post_final.fsh).

Renders happen in a timer, never in a handler of the dependency graph.
"""
import hashlib
import math
import os
import tempfile

import bpy
import numpy as np

from . import bake, extras, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _reach(scene):
    return round(float(scene.blendermine_ambiance_radius), 2)


# ---------------------------------------------------------------- shadows


@extras.producer("shadows")
def _shadows(scene, _depsgraph):
    if not scene.blendermine_object_shadows:
        return {"off": True}
    soft = round(math.degrees(scene.blendermine_shadow_angle), 3)
    return {"soft": soft} if soft > 0 else None


@extras.producer("finish")
def _finish(scene, _depsgraph):
    """How the game draws the materials (Surfaces.java)."""
    simple, shade = scene.blendermine_materials == 'SIMPLE', round(scene.blendermine_contact_shade, 3)
    return {"simple": simple, "shade": shade} if simple or shade != 1.0 else None


@extras.producer("lamps")
def _lamps(scene, _depsgraph):
    """What the shadows of the lamps need (LampShadows.java): x, y, z, level, where it looks, the cosines of a spot, how large it is."""
    if not scene.blendermine_lamp_shadows or not sync.shining:
        return None
    return {"lamps": [list(lamp) for lamp in sync.shining]}


@extras.producer("glow")
def _glow(scene, _depsgraph):
    """The colours of the lamps: Minecraft tints what they light (ColorLights.java)."""
    if not scene.blendermine_colored_lamps or not any(min(lamp[4:7]) < 0.95 for lamp in sync.glows):
        return None
    return {"lamps": [list(lamp) for lamp in sync.glows]}


# ---------------------------------------------------------------- the sun


def _toward_sun(matrix):
    """Towards the sun from a Sun lamp, which shines along its -Z: in Minecraft's axes, around the scene."""
    v = matrix.to_3x3() @ __import__("mathutils").Vector((0.0, 0.0, 1.0))
    v.normalize()
    return [round(v.x, 4), round(v.z, 4), round(-v.y, 4)]


def _leading(scene):
    for obj in scene.objects:
        if obj.type == 'LIGHT' and obj.data.type == 'SUN' and obj.data.blendermine_sun == 'LEADS' and obj.visible_get():
            return obj
    return None


class _SunSampler:
    """The direction of the leading Sun lamp at each baked frame."""
    def __init__(self):
        self.track = None   # (lamp name, fps, directions)
        self._now = None

    def begin(self, scene, frames, fps):
        lamp = _leading(scene)
        self._now = (lamp.name, fps, []) if lamp is not None else None

    def add(self, scene, depsgraph, index, frame):
        if self._now is not None:
            lamp = scene.objects.get(self._now[0])
            if lamp is not None:
                self._now[2].append(_toward_sun(lamp.evaluated_get(depsgraph).matrix_world))

    def end(self, scene):
        self.track = self._now if self._now is not None and len({tuple(d) for d in self._now[2]}) > 1 else None
        self._now = None


_sun_sampler = _SunSampler()
bake.SAMPLERS.append(_sun_sampler)


@extras.producer("sun")
def _sun(scene, depsgraph):
    lamp = _leading(scene)
    if lamp is None:
        return None
    track = _sun_sampler.track
    if track is not None and track[0] == lamp.name:
        return {"fps": round(track[1], 4), "directions": track[2]}
    return {"fps": 24.0, "directions": [_toward_sun(lamp.evaluated_get(depsgraph).matrix_world)]}


FOLLOW = "Blenmine: Sun of Minecraft"
# its names in the files of 0.12.3 and before, when the mod was called BlenderMine
_FOLLOW_BEFORE = ("BlenderMine: Sun of Minecraft", "BlenderMine: soleil de Minecraft")


def follow_sun():
    """The Sun lamps set to follow the game point where the sun of Minecraft is (terrain.py moves "Minecraft Sun")."""
    target = bpy.data.objects.get("Minecraft Sun")
    for obj in bpy.data.objects:
        if obj.type != 'LIGHT' or obj.data.type != 'SUN' or obj.library is not None:
            continue
        constraint = obj.constraints.get(FOLLOW)
        if constraint is None:
            constraint = next((c for c in obj.constraints if c.name in _FOLLOW_BEFORE), None)
            if constraint is not None:
                constraint.name = FOLLOW
        if obj.data.blendermine_sun == 'FOLLOW':
            if constraint is None:
                constraint = obj.constraints.new('COPY_ROTATION')
                constraint.name = FOLLOW
            if target is not None and constraint.target != target:
                constraint.target = target
        elif constraint is not None:
            obj.constraints.remove(constraint)


def _sun_mode_changed(_self, _context):
    follow_sun()
    sync.state.dirty = True


# ---------------------------------------------------------------- what a tree of nodes is


def _value(value):
    if hasattr(value, "__len__") and not isinstance(value, str):
        return tuple(round(v, 5) if isinstance(v, float) else v for v in value)
    if isinstance(value, float):
        return round(value, 5)
    if isinstance(value, bpy.types.ID):
        return (value.name_full, getattr(value, "is_dirty", False), getattr(value, "filepath", ""))
    return value


def _signature(tree, depth=0, without=None):
    """Changes when what the tree does changes."""
    if tree is None or depth > 4:
        return "none"
    parts = []
    for node in tree.nodes:
        parts.append((node.bl_idname, node.name, node.mute))
        for socket in node.inputs:
            if hasattr(socket, "default_value") and not socket.is_linked and node.type != without:
                parts.append((socket.identifier, _value(socket.default_value)))
        for prop in node.bl_rna.properties:
            if not prop.is_readonly and prop.identifier not in {"name", "label", "location", "width", "height", "select", "location_absolute"}:
                try:
                    parts.append((prop.identifier, _value(getattr(node, prop.identifier))))
                except (AttributeError, TypeError):
                    pass
        mapping = getattr(node, "mapping", None)
        for curve in getattr(mapping, "curves", ()):
            parts.append(tuple((round(p.location[0], 4), round(p.location[1], 4), p.handle_type) for p in curve.points))
        if getattr(node, "node_tree", None) is not None:
            parts.append(_signature(node.node_tree, depth + 1, without))
    for link in tree.links:
        parts.append((link.from_node.name, link.from_socket.identifier, link.to_node.name, link.to_socket.identifier, link.is_muted))
    return hashlib.blake2b(repr(parts).encode(), digest_size=16).hexdigest()


def _view(scene, into):
    """The colours as the scene shows them."""
    into.display_settings.display_device = scene.display_settings.display_device
    into.view_settings.view_transform = scene.view_settings.view_transform
    into.view_settings.look = scene.view_settings.look
    into.view_settings.exposure = scene.view_settings.exposure
    into.view_settings.gamma = scene.view_settings.gamma


def _render(scene, path):
    """Render a scene made for it into a PNG and read it: RGBA bytes, the bottom row first."""
    scene.render.image_settings.file_format = 'PNG'
    scene.render.image_settings.color_mode = 'RGBA'
    scene.render.image_settings.color_depth = '8'
    scene.render.filepath = path
    scene.render.use_file_extension = False
    with sync.suspended():
        bpy.ops.render.render(write_still=True, scene=scene.name)
    image = bpy.data.images.load(path, check_existing=False)
    try:
        image.colorspace_settings.name = 'Non-Color'
        width, height = image.size
        pixels = np.empty(width * height * 4, dtype=np.float32)
        image.pixels.foreach_get(pixels)
        data = (np.clip(pixels, 0.0, 1.0) * 255 + 0.5).astype(np.uint8)
        data.reshape(-1, 4)[:, 3] = 255
        return width, height, data.tobytes()
    finally:
        bpy.data.images.remove(image)
        try:
            os.remove(path)
        except OSError:
            pass


def _scratch_scene(name, engine, width, height):
    scene = bpy.data.scenes.new(name)
    scene.render.engine = engine
    scene.render.resolution_x, scene.render.resolution_y, scene.render.resolution_percentage = width, height, 100
    scene.render.film_transparent = False
    camera = bpy.data.cameras.new(name)
    obj = bpy.data.objects.new(name, camera)
    scene.collection.objects.link(obj)
    scene.camera = obj
    return scene, obj, camera


def _drop(scene, obj, camera):
    bpy.data.objects.remove(obj)
    bpy.data.cameras.remove(camera)
    bpy.data.scenes.remove(scene)


# ---------------------------------------------------------------- the sky


SKY_SIZE = (1024, 512)
_sky = {"signature": None, "wanted": None, "result": None, "busy": False}


def _sky_signature(scene):
    world = scene.world
    if world is None:
        return None
    return (world.name_full, _signature(world.node_tree) if world.use_nodes else tuple(world.color), scene.view_settings.view_transform,
            scene.view_settings.look, round(scene.view_settings.exposure, 4), round(scene.view_settings.gamma, 4))


def bake_sky(scene):
    """The World of the scene as Cycles sees it all around: an equirectangular image."""
    baked, obj, camera = _scratch_scene("Blenmine sky", 'CYCLES', *SKY_SIZE)
    try:
        baked.world = scene.world
        _view(scene, baked)
        camera.type = 'PANO'
        try:
            camera.panorama_type = 'EQUIRECTANGULAR'
        except (AttributeError, TypeError):
            camera.cycles.panorama_type = 'EQUIRECTANGULAR'
        obj.rotation_euler = (math.pi / 2, 0.0, -math.pi / 2)  # the middle of the image looks along +X, its top along +Z
        baked.cycles.samples = 4
        baked.cycles.device = 'CPU'
        baked.cycles.use_denoising = False
        return _render(baked, os.path.join(tempfile.gettempdir(), "blendermine_sky_%d.png" % os.getpid()))
    finally:
        _drop(baked, obj, camera)


def _sky_later():
    scene = bpy.data.scenes.get(_sky["scene"]) if _sky.get("scene") else None
    _sky["busy"] = False
    if scene is None or _sky["wanted"] is None:
        return None
    signature = _sky["wanted"]
    try:
        with sync.suspended():
            _sky["result"] = bake_sky(scene)
    except Exception as error:
        import traceback
        traceback.print_exc()
        print("Blenmine: the World cannot be rendered as a sky:", error)
        _sky["result"] = None
    _sky["signature"] = signature
    sync.state.dirty = True
    return None


@extras.producer("sky")
def _sky_extra(scene, _depsgraph):
    from . import zones
    everywhere = scene.blendermine_sky_in_game
    if scene.world is None or not everywhere and not zones.wants_world(scene):
        return None
    signature = _sky_signature(scene)
    if signature != _sky["signature"] and not _sky["busy"]:
        _sky["wanted"], _sky["scene"] = signature, scene.name
        _sky["busy"] = True
        bpy.app.timers.register(_sky_later, first_interval=0.5)
    if _sky["result"] is None:
        return None
    width, height, data = _sky["result"]
    return {"width": width, "height": height, "radius": _reach(scene), "zone": not everywhere}, data


# ---------------------------------------------------------------- the compositor


LUT = 32
# what works on each pixel alone goes into the table; these look around, or make a picture of their own
_SPREAD = {
    "CompositorNodeGlare", "CompositorNodeBlur", "CompositorNodeBokehBlur", "CompositorNodeDefocus", "CompositorNodeLensdist", "CompositorNodePixelate",
    "CompositorNodeFilter", "CompositorNodeDilateErode", "CompositorNodeDBlur", "CompositorNodeVecBlur", "CompositorNodeTranslate", "CompositorNodeTransform",
    "CompositorNodeScale", "CompositorNodeRotate", "CompositorNodeFlip", "CompositorNodeCrop", "CompositorNodeDenoise", "CompositorNodeKuwahara",
    "CompositorNodeInpaint", "CompositorNodeSunBeams", "CompositorNodeAntiAliasing", "CompositorNodeDespeckle", "CompositorNodeMovieDistortion",
    "CompositorNodeDisplace", "CompositorNodeMapUV", "CompositorNodeStabilize", "CompositorNodeBokehImage", "CompositorNodeEllipseMask",
    "CompositorNodeBoxMask", "CompositorNodeLevels", "CompositorNodeNormalize", "CompositorNodeTexture", "CompositorNodeMask", "CompositorNodeKeying",
    "CompositorNodeBilateralblur", "CompositorNodeCornerPin", "CompositorNodePlaneTrackDeform", "CompositorNodeZcombine", "CompositorNodeDoubleEdgeMask",
}
# what the game does itself
_DONE = {"CompositorNodeGlare", "CompositorNodeBlur", "CompositorNodeLensdist", "CompositorNodePixelate", "CompositorNodeEllipseMask"}
# what makes no difference on the picture of a game, which has neither noise nor holes
_NOTHING = {"CompositorNodeDenoise", "CompositorNodeAntiAliasing", "CompositorNodeInpaint"}
_post = {"signature": None, "wanted": None, "result": None, "busy": False}


def _group(scene):
    return getattr(scene, "compositing_node_group", None)


def _input(node, name, default=None):
    socket = node.inputs.get(name)
    return default if socket is None or not hasattr(socket, "default_value") else socket.default_value


def _spread(scene, tree):
    """What the game does itself, read from the nodes; and what it cannot do."""
    found, ignored = {}, []
    ops, stands = _chain(scene, tree)
    if ops:
        found["ops"] = ops
    for node in tree.nodes:
        if node.mute or node.name in stands or node.bl_idname in _NOTHING:
            continue
        kind = node.bl_idname
        if kind == "CompositorNodeGlare" and "glow" not in found:
            found.update(glow=round(float(_input(node, "Strength", 1.0)), 4), threshold=round(float(_input(node, "Threshold", 1.0)), 4),
                         smoothness=round(float(_input(node, "Smoothness", 0.1)), 4), size=round(float(_input(node, "Size", 0.5)), 4),
                         tint=[round(float(v), 4) for v in tuple(_input(node, "Tint", (1, 1, 1, 1)))[:3]])
            if str(_input(node, "Type", "Bloom")) not in {"Bloom", "Fog Glow"}:   # on something else than the picture
                ignored.append(node.name + tr(" (comme Bloom)", " (as Bloom)"))
        elif kind == "CompositorNodeBlur" and "blur" not in found:
            size = tuple(_input(node, "Size", (0.0, 0.0)))
            found.update(blur=1.0, blur_pixels=round(float(max(size)), 2))
        elif kind == "CompositorNodeLensdist":
            found.update(distortion=round(float(_input(node, "Distortion", 0.0)), 4), dispersion=round(float(_input(node, "Dispersion", 0.0)), 4))
        elif kind == "CompositorNodePixelate":
            found.update(pixel=int(_input(node, "Size", 1)))
        elif kind == "CompositorNodeEllipseMask":
            size = tuple(_input(node, "Size", (0.2, 0.1)))
            found.update(vignette=0.85, vignette_x=round(float(size[0]) / 2, 4), vignette_y=round(float(size[1]) / 2, 4), vignette_soft=0.25)
        elif kind in _SPREAD and kind not in _DONE:
            ignored.append(node.name)
    return found, ignored


# ---------------------------------------------------------------- what the game does one after the other (Ambiance.java, post_op.fsh)


_KERNELS = {
    'Soften': (1, (1, 2, 1, 2, 4, 2, 1, 2, 1), 1 / 16), 'Box Sharpen': (1, (-1, -1, -1, -1, 9, -1, -1, -1, -1), 1.0),
    'Diamond Sharpen': (1, (0, -1, 0, -1, 5, -1, 0, -1, 0), 1.0), 'Laplace': (2, (-1, -1, -1, -1, 8, -1, -1, -1, -1), 1 / 8),
    'Sobel': (2, (1, 0, -1, 2, 0, -2, 1, 0, -1), 1.0), 'Prewitt': (2, (1, 0, -1, 1, 0, -1, 1, 0, -1), 1.0),
    'Kirsch': (2, (5, -3, -2, 5, -3, -2, 5, -3, -2), 1.0), 'Shadow': (1, (1, 2, 1, 0, 1, 0, -1, -2, -1), 1.0),
}
DEPTHS = 32   # values of a factor that depends on how far things are, from 0 to 512 blocks, closer and closer to the eyes


def _source(socket):
    """(node, its output) behind a socket."""
    while socket is not None and socket.is_linked:
        link = next((l for l in socket.links if l.is_valid and not l.is_muted), None)
        if link is None:
            return None, None
        if link.from_node.type != 'REROUTE':
            return link.from_node, link.from_socket
        socket = link.from_node.inputs[0]
    return None, None


class _Other(Exception):
    pass


def _by_depth(scene, socket, depths, level=0):
    """The values of a socket for these depths, if it depends on nothing else than how far things are; otherwise raises _Other."""
    node, out = _source(socket)
    if level > 16:
        raise _Other
    if node is None:
        value = socket.default_value
        if hasattr(value, "__len__"):
            raise _Other
        return np.full(len(depths), float(value))
    if node.bl_idname == "CompositorNodeRLayers":
        if out.name in {"Depth", "Z"}:
            return depths.copy()
        if out.name == "Mist" and scene.world is not None:
            mist = scene.world.mist_settings
            t = np.clip((depths - mist.start) / max(mist.depth, 1e-3), 0.0, 1.0)
            return t * t if mist.falloff == 'QUADRATIC' else np.sqrt(t) if mist.falloff == 'INVERSE_QUADRATIC' else t
        raise _Other
    if node.mute:
        raise _Other

    def of(name_or_index):
        return _by_depth(scene, node.inputs[name_or_index], depths, level + 1)
    if node.type == 'MAP_RANGE' and node.data_type == 'FLOAT':
        v, a, b, c, d = (of(i) for i in range(5))
        t = (v - a) / np.where(np.abs(b - a) < 1e-9, 1e-9, b - a)
        smooth = node.interpolation_type in {'SMOOTHSTEP', 'SMOOTHERSTEP'}
        t = np.clip(t, 0.0, 1.0) if node.clamp or smooth else t
        return c + (t * t * (3 - 2 * t) if smooth else t) * (d - c)
    if node.type == 'MATH':
        from . import looks
        made = looks._MATH.get(node.operation)
        if made is None:
            raise _Other
        values = [of(i) if i < len(node.inputs) and (node.inputs[i].enabled or node.inputs[i].is_linked) else np.zeros(len(depths)) for i in range(3)]
        value = made(*values)
        return np.clip(value, 0.0, 1.0) if node.use_clamp else value
    if node.type == 'VALTORGB':
        return np.array([sum(c * w for c, w in zip(node.color_ramp.evaluate(min(max(float(v), 0.0), 1.0))[:3], (0.2126, 0.7152, 0.0722))) for v in of(0)])
    if node.type == 'CLAMP':
        return np.clip(of(0), of(1), of(2))
    if node.bl_idname == "CompositorNodeNormalize":
        v = of(0)
        return np.clip(v / max(float(depths[-1]), 1e-6), 0.0, 1.0)
    raise _Other


def _grain(socket, level=0):
    """The noise that is behind a socket, or None."""
    node, _out = _source(socket)
    if node is None or level > 8 or node.bl_idname == "CompositorNodeRLayers":
        return None
    if node.type in {'TEX_NOISE', 'TEX_WHITE_NOISE'}:
        return node
    for other in node.inputs:
        found = _grain(other, level + 1)
        if found is not None:
            return found
    return None


def _picture(socket, level=0):
    """The picture of the render comes through this socket."""
    node, out = _source(socket)
    if node is None or level > 60:
        return False
    if node.bl_idname == "CompositorNodeRLayers":
        return out.name in {"Image", "Combined"}
    return any(_picture(s, level + 1) for s in node.inputs if s.type == 'RGBA')


def _mixed(node):
    """(factor socket, first colour, second colour, how) of a node that mixes two pictures; or None."""
    if node.type == 'MIX' and node.data_type == 'RGBA':
        by = {s.identifier: s for s in node.inputs}
        return by["Factor_Float"], by["A_Color"], by["B_Color"], node.blend_type
    if node.bl_idname == "CompositorNodeAlphaOver":
        return node.inputs["Factor"], node.inputs["Background"], node.inputs["Foreground"], 'MIX'
    return None


def _colour(socket):
    value = list(socket.default_value)[:3]
    from . import extract
    return [round(float(c), 4) for c in extract.linear_to_srgb(value)]


def _chain(scene, tree):
    """[operation] of the nodes the picture goes through, the first first; and the names of the nodes that they stand for."""
    ops, stands = [], set()
    end = next((n for n in tree.nodes if n.type == 'GROUP_OUTPUT' and n.is_active_output), None)
    if end is None:
        return ops, stands
    socket = next((s for s in end.inputs if s.type == 'RGBA' or s.name == "Image"), None)
    height = max(1.0, scene.render.resolution_y * scene.render.resolution_percentage / 100.0)
    pixels = 1.0 / height   # sizes are in pixels of the render: here, parts of its height

    def menu(node, name, default=""):
        return str(_input(node, name, default))

    def number(node, name, default=0.0):
        return float(_input(node, name, default))
    for _ in range(100):
        node, _out = _source(socket)
        if node is None or node.bl_idname == "CompositorNodeRLayers":
            break
        kind, before = node.bl_idname, None
        mixed = _mixed(node)
        op = None
        if mixed is not None:
            factor, a, b, how = mixed
            first, second = _picture(a), _picture(b)
            before = a if first or not second else b
            other = b if before is a else a
            if not node.mute and first != second:
                grain = _grain(other)
                if grain is not None:
                    much = float(factor.default_value) if not factor.is_linked else 0.5
                    ops.append({"op": "grain", "v": [round(much if before is a else 1 - much, 4), round(1.0 / max(number(grain, "Scale", 200.0), 0.01), 5), 1.0 if how in {'MIX'} else 0.0]})
                    stands.add(node.name)
                elif factor.is_linked and not other.is_linked:
                    depths = np.power(2.0, np.arange(DEPTHS) / (DEPTHS - 1) * math.log2(513.0)) - 1.0
                    try:
                        values = np.clip(_by_depth(scene, factor, depths), 0.0, 1.0)
                        values = values if before is a else 1.0 - values
                        if how == 'MIX':
                            ops.append({"op": "depth", "v": _colour(other), "table": [round(float(v), 4) for v in values]})
                            stands.add(node.name)
                    except _Other:
                        pass
        elif not node.mute:
            if kind == "CompositorNodeFilter":
                how, weights, scale = _KERNELS.get(menu(node, "Type", "Soften"), _KERNELS['Soften'])
                op = {"op": "filter" if how == 1 else "edges", "v": [round(number(node, "Factor", 1.0), 4)] + [round(w * scale, 5) for w in weights]}
            elif kind == "CompositorNodeKuwahara":
                op = {"op": "kuwahara", "v": [round(number(node, "Size", 6.0) * pixels, 6)]}
            elif kind == "CompositorNodeBilateralblur":
                op = {"op": "bilateral", "v": [round(number(node, "Size") * pixels, 6), round(number(node, "Threshold", 0.1), 4)]}
            elif kind == "CompositorNodeDBlur":
                center = tuple(_input(node, "Center", (0.5, 0.5)))
                away, way = number(node, "Amount"), number(node, "Direction")
                op = {"op": "directional", "v": [round(center[0], 4), round(center[1], 4), round(number(node, "Rotation"), 5), round(number(node, "Scale", 1.0), 5),
                                                 round(away * math.cos(way), 5), round(away * math.sin(way), 5)]}
            elif kind == "CompositorNodeBokehBlur":
                size = number(node, "Size")
                op = {"op": "bokeh", "v": [round(size * pixels, 6)]} if size > 0 else None
            elif kind == "CompositorNodeDefocus" and scene.camera is not None and scene.camera.type == 'CAMERA':
                data = scene.camera.data
                focus = data.dof.focus_distance
                if data.dof.focus_object is not None:
                    focus = (scene.camera.matrix_world.inverted() @ data.dof.focus_object.matrix_world.translation).length
                op = {"op": "defocus", "v": [round(max(focus, 0.1), 3), round(data.lens / max(node.f_stop, 0.1) / max(data.sensor_height, 1.0) * data.lens / 1000.0, 6),
                                             round((node.blur_max or 24.0) * pixels, 5)]}
            elif kind == "CompositorNodeFlip":
                op = {"op": "place", "v": [-1.0 if _input(node, "Flip X", False) else 1.0, 0.0, 0.0, -1.0 if _input(node, "Flip Y", False) else 1.0, 0.0, 0.0]}
            elif kind in {"CompositorNodeScale", "CompositorNodeRotate", "CompositorNodeTranslate", "CompositorNodeTransform"}:
                angle = number(node, "Angle")
                sx = sy = 1.0
                if kind == "CompositorNodeScale" and menu(node, "Type", "Relative") == "Relative":
                    sx, sy = number(node, "X", 1.0), number(node, "Y", 1.0)
                elif kind == "CompositorNodeTransform":
                    sx = sy = number(node, "Scale", 1.0)
                moved = kind in {"CompositorNodeTranslate", "CompositorNodeTransform"}
                x, y = (number(node, "X") * pixels, number(node, "Y") * pixels) if moved else (0.0, 0.0)
                c, s = math.cos(angle), math.sin(angle)   # from the new picture back to the old one
                sx, sy = (v if abs(v) > 1e-4 else 1e-4 for v in (sx, sy))
                op = {"op": "place", "v": [round(v, 6) for v in (c / sx, s / sx, -s / sy, c / sy, x, y)]}
            elif kind == "CompositorNodeCrop":
                width = height * scene.render.resolution_x / max(1, scene.render.resolution_y)
                x, y, w, h = (number(node, n) for n in ("X", "Y", "Width", "Height"))
                op = {"op": "crop", "v": [round(v, 5) for v in (x / width, y / height, (x + w) / width, (y + h) / height)]}
            elif kind == "CompositorNodeDespeckle":
                op = {"op": "despeckle", "v": [round(number(node, "Factor", 1.0), 4), round(number(node, "Color Threshold", 0.5), 4)]}
            elif kind == "CompositorNodeGlare" and menu(node, "Type") in {"Streaks", "Simple Star", "Ghosts", "Sun Beams"}:
                how = menu(node, "Type")
                tint = [round(float(v), 4) for v in tuple(_input(node, "Tint", (1, 1, 1, 1)))[:3]]
                head = [round(number(node, n, d), 4) for n, d in (("Strength", 1.0), ("Threshold", 1.0), ("Smoothness", 0.1))]
                if how == "Sun Beams":
                    at = tuple(_input(node, "Sun Position", (0.5, 0.5)))
                    op = {"op": "beams", "v": head + tint + [round(at[0], 4), round(at[1], 4), round(number(node, "Size", 0.5), 4)]}
                elif how == "Ghosts":
                    op = {"op": "ghosts", "v": head + tint + [round(number(node, "Color Modulation", 0.25), 4)]}
                else:
                    star = how == "Simple Star"
                    count = 4 if star else max(1, int(_input(node, "Streaks", 4)))
                    angle = (math.pi / 4 if star and _input(node, "Diagonal", True) else 0.0 if star else number(node, "Streaks Angle"))
                    op = {"op": "streaks", "v": head + tint + [min(count, 12), round(angle, 4), round(number(node, "Fade", 0.9), 4), int(_input(node, "Iterations", 3))]}
            if op is not None:
                ops.append(op)
                stands.add(node.name)
        if before is None:
            before = next((s for s in node.inputs if s.type == 'RGBA' and _picture(s)), None) or next((s for s in node.inputs if s.type == 'RGBA' and s.is_linked), None)
        socket = before
        if socket is None:
            break
    return ops[::-1], stands


def _identity():
    """32 x 32 x 32 colours: red along x, green along y, blue in slices side by side."""
    r = np.tile(np.arange(LUT), LUT)  # x = r + 32 * b
    b = np.repeat(np.arange(LUT), LUT)
    g = np.arange(LUT)
    rgba = np.ones((LUT, LUT * LUT, 4), dtype=np.float32)
    rgba[:, :, 0] = r[None, :] / (LUT - 1)
    rgba[:, :, 1] = g[:, None] / (LUT - 1)
    rgba[:, :, 2] = b[None, :] / (LUT - 1)
    return rgba


def _colour_only(tree, image, stands=()):
    """A copy of the tree that does to an image only what it does to each colour. stands: nodes that the game does itself."""
    copy = tree.copy()
    copy.name = "Blenmine compositor table"
    nodes, links = copy.nodes, copy.links
    for node in [nodes[name] for name in stands if name in nodes and _mixed(nodes[name]) is not None]:
        _factor, a, b, _how = _mixed(node)
        kept = a if _picture(a) else b
        source = kept.links[0].from_socket if kept.is_linked else None
        for link in list(links):
            if link.from_node == node and source is not None:
                links.new(source, link.to_socket)
        nodes.remove(node)
    for node in list(nodes):
        if node.bl_idname == "CompositorNodeRLayers":
            source = nodes.new("CompositorNodeImage")
            source.image = image
            for link in list(links):
                if link.from_node == node:
                    links.new(source.outputs["Image"] if link.from_socket.name != "Alpha" else source.outputs["Alpha"], link.to_socket)
            nodes.remove(node)
    for node in list(nodes):
        if node.bl_idname not in _SPREAD:
            continue
        before = None
        for socket in node.inputs:
            if socket.is_linked and socket.type == 'RGBA':
                before = socket.links[0].from_socket
                break
        for link in list(links):
            if link.from_node == node:
                target = link.to_socket
                links.remove(link)
                if before is not None and node.outputs and target.type in {'RGBA', 'CUSTOM'}:
                    links.new(before, target)
                elif hasattr(target, "default_value") and target.type == 'VALUE':
                    target.default_value = 0.0 if target.name in {"Factor", "Fac"} else 1.0  # a mask: as if it were not there
        nodes.remove(node)
    return copy


def bake_post(scene):
    """The table of colours of the compositor: Blender's compositor runs on all the colours at once."""
    tree = _group(scene)
    image = bpy.data.images.new("Blenmine colours", LUT * LUT, LUT, alpha=False)
    image.pixels.foreach_set(_identity().ravel())
    image.update()
    table = None
    baked, obj, camera = _scratch_scene("Blenmine compositor", 'BLENDER_WORKBENCH', LUT * LUT, LUT)
    try:
        table = _colour_only(tree, image, _chain(scene, tree)[1])
        baked.compositing_node_group = table
        if hasattr(baked, "use_nodes"):
            baked.use_nodes = True
        baked.view_settings.view_transform = 'Standard'
        baked.view_settings.look = 'None'
        baked.display_settings.display_device = scene.display_settings.display_device
        return _render(baked, os.path.join(tempfile.gettempdir(), "blendermine_table_%d.png" % os.getpid()))[2]
    finally:
        _drop(baked, obj, camera)
        if table is not None:
            bpy.data.node_groups.remove(table)
        bpy.data.images.remove(image)


def _post_later():
    scene = bpy.data.scenes.get(_post.get("scene") or "")
    _post["busy"] = False
    if scene is None or _post["wanted"] is None or _group(scene) is None:
        return None
    signature = _post["wanted"]
    try:
        with sync.suspended():
            _post["result"] = bake_post(scene)
    except Exception as error:
        import traceback
        traceback.print_exc()
        print("Blenmine: the compositor cannot be worked out for the game:", error)
        _post["result"] = None
    _post["signature"] = signature
    sync.state.dirty = True
    return None


def compositor_report(scene):
    """What the game does of the compositor, for the panel."""
    tree = _group(scene)
    if tree is None:
        return [], []
    found, ignored = _spread(scene, tree)
    return sorted(found), ignored


@extras.producer("post")
def _post_extra(scene, _depsgraph):
    tree = _group(scene)
    if not scene.blendermine_post_in_game or tree is None:
        return None
    signature = (_signature(tree), scene.display_settings.display_device)
    if signature != _post["signature"] and not _post["busy"]:
        _post["wanted"], _post["scene"] = signature, scene.name
        _post["busy"] = True
        bpy.app.timers.register(_post_later, first_interval=0.5)
    found, ignored = _spread(scene, tree)
    info = {"radius": _reach(scene), "lut": _post["result"] is not None}
    info.update(found)
    return info, (_post["result"] or b"")


# ---------------------------------------------------------------- the panels


class BLENDERMINE_PT_ambiance(bpy.types.Panel):
    bl_label = "Blenmine"
    bl_idname = "BLENDERMINE_PT_ambiance"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "scene"

    def draw(self, context):
        scene = context.scene
        layout = self.layout
        layout.use_property_split = True
        layout.prop(scene, "blendermine_object_shadows", text=tr("Ombres des objets sur les blocs", "Object Shadows on Blocks"))
        row = layout.row()
        row.active = scene.blendermine_object_shadows
        row.prop(scene, "blendermine_shadow_angle", text=tr("Largeur du soleil (bords doux)", "Width of the Sun (Soft Edges)"))
        layout.prop(scene, "blendermine_materials", text=tr("Matériaux en jeu", "Materials in the Game"))
        row = layout.row()
        row.active = scene.blendermine_materials == 'BLENDER'
        row.prop(scene, "blendermine_contact_shade", text=tr("Occlusion ambiante", "Ambient Occlusion"))
        layout.prop(scene, "blendermine_colored_lamps", text=tr("Couleur des lampes sur le monde", "Colored Lamps on the World"))
        layout.prop(scene, "blendermine_lamp_shadows", text=tr("Ombres des lampes", "Shadows of the Lamps"))
        layout.prop(scene, "blendermine_sky_in_game", text=tr("World de Blender comme ciel du jeu", "Blender World as Game Sky"))
        layout.prop(scene, "blendermine_volumes", text=tr("Brouillard et nuages (volumes) en jeu", "Fog and Clouds (Volumes) in the Game"))
        layout.prop(scene, "blendermine_post_in_game", text=tr("Compositor sur l'image du jeu", "Compositor on the Game Picture"))
        if hasattr(scene, "blendermine_sim_terrain"):
            layout.prop(scene, "blendermine_sim_terrain", text=tr("Les simulations touchent les blocs", "Simulations Touch the Blocks"))
        if hasattr(scene, "blendermine_auto_paint"):
            layout.prop(scene, "blendermine_auto_paint", text=tr("Convertir les couleurs procédurales", "Convert Procedural Colors"))
        row = layout.row()
        row.active = scene.blendermine_sky_in_game or scene.blendermine_post_in_game
        row.prop(scene, "blendermine_ambiance_radius", text=tr("Portée (0 : toute la dimension)", "Reach (0: whole dimension)"))
        if scene.blendermine_post_in_game:
            if _group(scene) is None:
                layout.label(text=tr("La scène n'a pas de compositor.", "The scene has no compositor."), icon='INFO')
            else:
                found, ignored = compositor_report(scene)
                if ignored:
                    layout.label(text=tr("Pas en jeu : ", "Not in game: ") + ", ".join(ignored), icon='ERROR')


class BLENDERMINE_PT_sun(bpy.types.Panel):
    bl_label = "Blenmine"
    bl_idname = "BLENDERMINE_PT_sun"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "data"

    @classmethod
    def poll(cls, context):
        return context.light is not None and context.light.type == 'SUN'

    def draw(self, context):
        layout = self.layout
        layout.use_property_split = True
        layout.prop(context.light, "blendermine_sun", text=tr("Soleil de Minecraft", "Minecraft Sun"))


_CLASSES = (BLENDERMINE_PT_ambiance, BLENDERMINE_PT_sun)


def _changed(_self, _context):
    sync.state.dirty = True


def register():
    bpy.types.Scene.blendermine_lamp_shadows = bpy.props.BoolProperty(
        name="Shadows of the Lamps", default=True, update=_changed,
        description="Blocks, creatures and objects hide the lamps of this scene in the Minecraft world: the four nearest cast shadows")
    bpy.types.Scene.blendermine_colored_lamps = bpy.props.BoolProperty(
        name="Colored Lamps", default=True, update=_changed,
        description="What a lamp lights in the Minecraft world takes its color")
    bpy.types.Scene.blendermine_materials = bpy.props.EnumProperty(
        name="Materials in the Game", default='BLENDER', update=_changed,
        items=(('BLENDER', "As in Blender", "Without F9, live: reflections of the world around, roughness, metal, ambient occlusion, relief, glass, coat"),
               ('SIMPLE', "Simple", "Faster, with plain reflections; with a shader pack of Iris, the pack does what it can (LabPBR)")))
    bpy.types.Scene.blendermine_contact_shade = bpy.props.FloatProperty(
        name="Ambient Occlusion", default=1.0, min=0.0, max=2.0, update=_changed,
        description="How dark the corners of the objects are, and where they touch the blocks or each other")
    bpy.types.Scene.blendermine_object_shadows = bpy.props.BoolProperty(
        name="Object Shadows on Blocks", default=True, update=_changed,
        description="In the game, with F9 (MC Renderer) and in F12 renders, the objects of this scene cast the shadow of the sun on the blocks")
    bpy.types.Scene.blendermine_shadow_angle = bpy.props.FloatProperty(
        name="Width of the Sun", subtype='ANGLE', default=math.radians(2.0), min=0.0, max=math.radians(45.0), soft_max=math.radians(15.0), update=_changed,
        description="As the Angle of a Sun lamp: the wider, the softer the edges of the shadows, the more so the farther they fall. 0 for sharp shadows")
    bpy.types.Scene.blendermine_sky_in_game = bpy.props.BoolProperty(
        name="Blender World as Game Sky", default=False, update=_changed,
        description="Around this scene, the game shows the World of the scene instead of its own sky (rendered once by Cycles)")
    bpy.types.Scene.blendermine_post_in_game = bpy.props.BoolProperty(
        name="Compositor on the Game Picture", default=False, update=_changed,
        description="Around this scene, the compositor changes the picture of the game, live: colours exactly as Blender, glare, blur, "
                    "lens distortion, pixelate, an ellipse mask as a vignette, filters, Kuwahara, bokeh, defocus, streaks, sun beams, fog by depth and grain")
    bpy.types.Scene.blendermine_ambiance_radius = bpy.props.FloatProperty(
        name="Reach", default=64.0, min=0.0, soft_max=512.0, update=_changed,
        description="How far from the scene the sky and the compositor apply, in blocks; 0 for the whole dimension")
    bpy.types.Light.blendermine_sun = bpy.props.EnumProperty(
        name="Minecraft Sun", default='NONE', update=_sun_mode_changed,
        items=(('NONE', "Free", "The lamp lights the Blender scene only"),
               ('FOLLOW', "Follows the Game", "The lamp points where the sun (or the moon) of Minecraft is, at the time of the game"),
               ('LEADS', "Gives the Time", "Near the scene, the sun of Minecraft is where the lamp points, along its animation: "
                                           "it lights the world as the lamp would")))
    for cls in _CLASSES:
        bpy.utils.register_class(cls)


def unregister():
    for cls in reversed(_CLASSES):
        bpy.utils.unregister_class(cls)
    for name in ("blendermine_materials", "blendermine_contact_shade", "blendermine_object_shadows", "blendermine_shadow_angle", "blendermine_colored_lamps", "blendermine_lamp_shadows", "blendermine_sky_in_game", "blendermine_post_in_game", "blendermine_ambiance_radius"):
        delattr(bpy.types.Scene, name)
    del bpy.types.Light.blendermine_sun
