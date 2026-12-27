# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fog, smoke and clouds of Blender in the game (extra "volumes", Volumes.java): a mesh whose material has only a volume, a Volume
object (OpenVDB, or made by nodes), and the volume of the World, everywhere. What their nodes say is worked out by Blender in
SIZE slices of SIZE x SIZE; the game walks through them for each pixel, with its own sun and its own lights."""
import math
import os
import tempfile

import bpy
import numpy as np

from . import ambiance, extras, sync

VOLUME = "#volume"
SIZE, ACROSS = 64, 8          # slices of 64 x 64, 8 by 8 in an image
MOST = 6
LEAVES = {'PRINCIPLED_VOLUME', 'VOLUME_SCATTER', 'VOLUME_ABSORPTION', 'EMISSION', 'VOLUME_COEFFICIENTS'}
_known = {}       # object -> (signature, what is said, bytes)
_state = {"busy": False}
SKIPPED = {}      # object -> why it is not the same in the game, for the panel


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _output(material_or_world):
    tree = material_or_world.node_tree
    if tree is None:
        return None
    kind = {'OUTPUT_MATERIAL', 'OUTPUT_WORLD'}
    found = [n for n in tree.nodes if n.type in kind]
    return next((n for n in found if n.is_active_output), found[0] if found else None)


def _leaf(socket, depth=0):
    """The first volume shader behind a socket."""
    if socket is None or depth > 12:
        return None
    from . import looks
    node = looks.feed(socket, groups=False)[0]
    if node is None:
        return None
    if node.type in LEAVES:
        return node
    for one in node.inputs:
        if one.type in {'SHADER', 'CUSTOM'} or node.type == 'REROUTE':
            found = _leaf(one, depth + 1)
            if found is not None:
                return found
    return None


def material_of(obj):
    """The material of a mesh that is nothing but a volume, or None."""
    for slot in obj.material_slots:
        material = slot.material
        if material is None or not material.use_nodes:
            return None
        end = _output(material)
        if end is None or end.inputs["Surface"].is_linked or not end.inputs["Volume"].is_linked or _leaf(end.inputs["Volume"]) is None:
            return None
    return obj.material_slots[0].material if obj.material_slots else None


def is_one(obj):
    return obj.type == 'VOLUME' or obj.type == 'MESH' and len(obj.material_slots) > 0 and material_of(obj) is not None


# ---------------------------------------------------------------- what the nodes say, in slices


def _placed(tree, copies, depth=0):
    """In a copy of the nodes: the places come from the slices, not from where these lie."""
    nodes, links = tree.nodes, tree.links

    def attribute(name):
        one = nodes.new("ShaderNodeAttribute")
        one.attribute_name = name
        return one.outputs["Vector"]
    for node in list(nodes):
        if node.type in {'TEX_COORD', 'NEW_GEOMETRY', 'UVMAP'}:
            for output in node.outputs:
                if not output.is_linked:
                    continue
                name = {"Generated": "bm_g", "Object": "bm_p", "UV": "bm_g", "Position": "bm_w", "Camera": "bm_p", "Window": "bm_g"}.get(output.name)
                if name is None or node.type == 'TEX_COORD' and output.name == "Object" and node.object is not None:
                    continue
                source = attribute(name)
                for link in list(output.links):
                    links.new(source, link.to_socket)
        elif node.type.startswith('TEX_') and "Vector" in node.inputs and not node.inputs["Vector"].is_linked:
            links.new(attribute("bm_g"), node.inputs["Vector"])
        elif node.type == 'ATTRIBUTE' and node.attribute_name == "density":
            node.attribute_name = "bm_one"
        elif node.type == 'GROUP' and node.node_tree is not None and depth < 4:
            node.node_tree = node.node_tree.copy()
            copies.append(node.node_tree)
            _placed(node.node_tree, copies, depth + 1)


def _slices(low, high, matrix):
    """A mesh of SIZE squares side by side, each of which knows what slice of the box it is."""
    count = SIZE
    corner = np.array([[0, 0], [1, 0], [1, 1], [0, 1]], dtype=np.float32)
    tile = np.stack([np.arange(count) % ACROSS, np.arange(count) // ACROSS], axis=1).astype(np.float32)
    flat = (tile[:, None, :] + corner[None]).reshape(-1, 2)
    co = np.concatenate([flat - ACROSS / 2, np.zeros((len(flat), 1), dtype=np.float32)], axis=1)
    depth = np.repeat((np.arange(count) + 0.5) / count, 4)
    unit = np.stack([np.tile(corner[:, 0], count), np.tile(corner[:, 1], count), depth], axis=1).astype(np.float32)
    place = low + unit * (high - low)
    world = place @ np.array(matrix, dtype=np.float32)[:3, :3].T + np.array(matrix, dtype=np.float32)[:3, 3]
    mesh = bpy.data.meshes.new("Blenmine slices")
    mesh.from_pydata(co.tolist(), [], [[i * 4 + k for k in range(4)] for i in range(count)])
    for name, values in (("bm_g", unit), ("bm_p", place), ("bm_w", world), ("bm_one", np.ones_like(unit))):
        layer = mesh.attributes.new(name, 'FLOAT_VECTOR', 'POINT')
        layer.data.foreach_set("vector", values.astype(np.float32).ravel())
    return mesh


def _worked(owner, socket_of, mesh):
    """What a socket of the volume shader is in each place: SIZE, SIZE, SIZE, 3 (z, y, x, colour)."""
    copy = owner.copy()
    copies = []
    scene, camera, data = ambiance._scratch_scene("Blenmine volume", 'CYCLES', SIZE * ACROSS, SIZE * ACROSS)
    obj = bpy.data.objects.new("Blenmine slices", mesh)
    path = os.path.join(tempfile.gettempdir(), "blendermine_volume_%d.exr" % os.getpid())
    try:
        tree = copy.node_tree
        _placed(tree, copies)
        end = _output(copy)
        asked = socket_of(_leaf(end.inputs["Volume"]))
        light = tree.nodes.new("ShaderNodeEmission")
        tree.links.new(asked.links[0].from_socket, light.inputs["Color"])
        tree.links.new(light.outputs[0], end.inputs["Surface"])
        for link in list(end.inputs["Volume"].links):
            tree.links.remove(link)
        obj.data.materials.clear()
        obj.data.materials.append(copy)
        scene.collection.objects.link(obj)
        camera.location = (0, 0, 5)
        data.type, data.ortho_scale = 'ORTHO', ACROSS
        scene.cycles.samples, scene.cycles.device, scene.cycles.use_denoising, scene.cycles.use_adaptive_sampling = 1, 'CPU', False, False
        scene.cycles.pixel_filter_type = 'BOX'
        scene.cycles.max_bounces = 0
        settings = scene.render.image_settings
        settings.file_format, settings.color_mode, settings.color_depth = 'OPEN_EXR', 'RGB', '16'
        scene.render.filepath, scene.render.use_file_extension = path, False
        with sync.suspended():
            bpy.ops.render.render(write_still=True, scene=scene.name)
        image = bpy.data.images.load(path, check_existing=False)
        try:
            pixels = np.empty(image.size[0] * image.size[1] * 4, dtype=np.float32)
            image.pixels.foreach_get(pixels)
        finally:
            bpy.data.images.remove(image)
        pixels = np.nan_to_num(pixels.reshape(ACROSS, SIZE, ACROSS, SIZE, 4)[..., :3])
        return pixels.transpose(0, 2, 1, 3, 4).reshape(SIZE, SIZE, SIZE, 3)
    finally:
        bpy.data.objects.remove(obj)
        ambiance._drop(scene, camera, data)
        bpy.data.materials.remove(copy)
        for tree in copies:
            bpy.data.node_groups.remove(tree)
        if os.path.exists(path):
            os.remove(path)


def _grid(obj, low, high):
    """The density of a Volume object in each place of its box: SIZE, SIZE, SIZE (z, y, x)."""
    axis = (np.arange(SIZE) + 0.5) / SIZE
    z, y, x = np.meshgrid(axis, axis, axis, indexing="ij")
    places = low + np.stack([x, y, z], axis=-1).reshape(-1, 3) * (high - low)
    mesh = bpy.data.meshes.new("Blenmine places")
    mesh.vertices.add(len(places))
    mesh.vertices.foreach_set("co", places.astype(np.float32).ravel())
    tree = bpy.data.node_groups.new("Blenmine grid", 'GeometryNodeTree')
    scene = bpy.data.scenes.new("Blenmine grid")
    points = bpy.data.objects.new("Blenmine places", mesh)
    try:
        tree.interface.new_socket("Geometry", in_out='INPUT', socket_type='NodeSocketGeometry')
        tree.interface.new_socket("Geometry", in_out='OUTPUT', socket_type='NodeSocketGeometry')
        n, link = tree.nodes, tree.links.new
        a, b, info, named, sample, where, store = (n.new(k) for k in (
            "NodeGroupInput", "NodeGroupOutput", "GeometryNodeObjectInfo", "GeometryNodeGetNamedGrid", "GeometryNodeSampleGrid", "GeometryNodeInputPosition",
            "GeometryNodeStoreNamedAttribute"))
        info.inputs["Object"].default_value = obj.original
        info.transform_space = 'ORIGINAL'
        named.inputs["Name"].default_value = "density"
        store.data_type, store.domain = 'FLOAT', 'POINT'
        store.inputs["Name"].default_value = "bm_density"
        link(info.outputs["Geometry"], named.inputs["Volume"])
        link(named.outputs["Grid"], sample.inputs["Grid"])
        link(where.outputs[0], sample.inputs["Position"])
        link(a.outputs[0], store.inputs["Geometry"])
        link(sample.outputs["Value"], next(s for s in store.inputs if s.name == "Value" and s.enabled))
        link(store.outputs[0], b.inputs[0])
        points.modifiers.new("Grid", 'NODES').node_group = tree
        scene.collection.objects.link(points)
        layer = scene.view_layers[0]
        layer.update()
        made = points.evaluated_get(layer.depsgraph).data.attributes.get("bm_density")
        out = np.zeros(len(places), dtype=np.float32)
        if made is not None and len(made.data) == len(out):
            made.data.foreach_get("value", out)
        return np.nan_to_num(out).reshape(SIZE, SIZE, SIZE)
    finally:
        bpy.data.objects.remove(points)
        bpy.data.scenes.remove(scene)
        bpy.data.node_groups.remove(tree)
        bpy.data.meshes.remove(mesh)


def _numbers(leaf):
    """What the shader says when nothing is linked: (density, colour, anisotropy, light it gives)."""
    def value(name, default):
        socket = leaf.inputs.get(name) if leaf is not None else None
        return socket.default_value if socket is not None and hasattr(socket, "default_value") else default
    if leaf is None:
        return 1.0, (0.8, 0.8, 0.8), 0.0, (0.0, 0.0, 0.0)
    color = tuple(value("Color", (0.8, 0.8, 0.8, 1.0)))[:3]
    if leaf.type == 'EMISSION':
        return 0.0, (0.0, 0.0, 0.0), 0.0, tuple(c * float(value("Strength", 1.0)) for c in color)
    if leaf.type == 'VOLUME_ABSORPTION':
        return float(value("Density", 1.0)), (0.0, 0.0, 0.0), 0.0, (0.0, 0.0, 0.0)
    glow = tuple(c * float(value("Emission Strength", 0.0)) for c in tuple(value("Emission Color", (1, 1, 1, 1)))[:3])
    return float(value("Density", 1.0)), color, float(value("Anisotropy", 0.0)), glow


def _bake(obj, evaluated):
    """(what is said, image) of a volume."""
    corners = np.array([tuple(c) for c in evaluated.bound_box], dtype=np.float32)
    low, high = corners.min(axis=0), corners.max(axis=0)
    if np.min(high - low) <= 1e-5:
        return None
    volume = obj.type == 'VOLUME'
    material = next((s.material for s in obj.material_slots if s.material is not None), None)
    end = _output(material) if material is not None else None
    leaf = _leaf(end.inputs["Volume"]) if end is not None else None
    density, color, turned, glow = _numbers(leaf)
    amount, tint, light = np.full((SIZE,) * 3, density, dtype=np.float32), None, None
    mesh = _slices(low, high, obj.matrix_world) if leaf is not None and any(
        leaf.inputs.get(n) is not None and leaf.inputs[n].is_linked for n in ("Density", "Color", "Emission Strength", "Emission Color", "Strength")) else None
    try:
        if mesh is not None:
            def linked(name):
                return leaf.inputs.get(name) is not None and leaf.inputs[name].is_linked
            if linked("Density"):
                amount = _worked(material, lambda n: n.inputs["Density"], mesh).mean(axis=3)
            if linked("Color"):
                tint = _worked(material, lambda n: n.inputs["Color"], mesh)
            strength = "Strength" if leaf.type == 'EMISSION' else "Emission Strength"
            if linked(strength):
                shade = np.array(color if leaf.type == 'EMISSION' else tuple(leaf.inputs["Emission Color"].default_value)[:3], dtype=np.float32)
                light = _worked(material, lambda n: n.inputs[strength], mesh).mean(axis=3, keepdims=True) * shade
    finally:
        if mesh is not None:
            bpy.data.meshes.remove(mesh)
    if volume:
        held = _grid(obj, low, high)
        amount = amount * held
        if leaf is not None and leaf.type == 'PRINCIPLED_VOLUME' and light is None and any(glow):
            light = held[..., None] * np.array(glow, dtype=np.float32)
    amount = np.maximum(amount, 0.0)
    most = max(float(amount.max()), 1e-6)
    scale = np.linalg.norm(np.array(obj.matrix_world, dtype=np.float32)[:3, :3], axis=0).mean()
    said = {"low": [round(float(v), 5) for v in low], "high": [round(float(v), 5) for v in high], "density": round(most, 6), "turned": round(max(-0.9, min(0.9, turned)), 3),
            "color": [round(float(v), 4) for v in ((1, 1, 1) if tint is not None else color)], "glow": [round(float(v), 4) for v in ((0, 0, 0) if light is not None else glow)],
            "scale": round(float(scale), 5)}

    def image(rgb, alpha):
        cube = np.empty((SIZE, SIZE, SIZE, 4), dtype=np.uint8)
        cube[..., :3] = np.clip(np.rint(rgb * 255), 0, 255)
        cube[..., 3] = np.clip(np.rint(alpha * 255), 0, 255)
        return cube.reshape(ACROSS, ACROSS, SIZE, SIZE, 4).transpose(0, 2, 1, 3, 4).tobytes()
    data = image(np.clip(tint, 0, 1) if tint is not None else np.ones((SIZE, SIZE, SIZE, 3), dtype=np.float32), np.sqrt(amount / most))
    if light is not None and float(light.max()) > 1e-6:
        said["light"] = round(float(light.max()), 6)
        data += image(np.sqrt(np.maximum(light, 0) / said["light"]), np.ones((SIZE,) * 3, dtype=np.float32))
    return said, data


def _signature(scene, obj, evaluated):
    material = next((s.material for s in obj.material_slots if s.material is not None), None)
    box = tuple(round(v, 4) for c in evaluated.bound_box for v in c)
    out = [box, ambiance._signature(material.node_tree) if material is not None and material.node_tree is not None else ""]
    if obj.type == 'VOLUME':
        data = evaluated.data
        out += [data.filepath, data.frame_start, data.frame_offset, scene.frame_current if data.is_sequence else 0,
                sync.state.revision if len(obj.modifiers) else 0]
    if material is not None and material.node_tree is not None and any(n.type == 'NEW_GEOMETRY' for n in material.node_tree.nodes):
        out.append(tuple(round(v, 3) for row in obj.matrix_world for v in row))
    return repr(out)


def ones(scene):
    return [o for o in scene.objects if o.type in {'VOLUME', 'MESH'} and is_one(o) and o.visible_get()][:MOST]


def _later():
    _state["busy"] = False
    scene = bpy.data.scenes.get(_state["scene"])
    if scene is None:
        return None
    depsgraph = scene.view_layers[0].depsgraph
    for obj in ones(scene):
        evaluated = obj.evaluated_get(depsgraph)
        signature = _signature(scene, obj, evaluated)
        if _known.get(obj.name_full, ("",))[0] == signature:
            continue
        made = None
        try:
            with sync.suspended():
                made = _bake(obj, evaluated)
            SKIPPED.pop(obj.name_full, None)
        except Exception as error:   # nodes that have no place here
            import traceback
            traceback.print_exc()
            print("Blenmine: the volume %s cannot be worked out for the game: %s" % (obj.name, error))
            SKIPPED[obj.name_full] = str(error)
        _known[obj.name_full] = (signature, *(made or (None, b"")))
        depsgraph = scene.view_layers[0].depsgraph
    sync.state.dirty = True
    return None


@extras.producer("volumes")
def _volumes(scene, depsgraph):
    if not scene.blendermine_volumes:
        return None
    items, blob, wanted = [], [], False
    offset = 0
    for obj in ones(scene):
        known = _known.get(obj.name_full)
        wanted |= known is None or known[0] != _signature(scene, obj, obj.evaluated_get(depsgraph))
        if known is not None and known[1] is not None:
            items.append(dict(known[1], mesh=obj.name_full + VOLUME, offset=offset))
            blob.append(known[2])
            offset += len(known[2])
    if wanted and not _state["busy"]:
        _state.update(busy=True, scene=scene.name)
        bpy.app.timers.register(_later, first_interval=0.4)
    made = {"items": items}
    world = scene.world
    end = _output(world) if world is not None and world.use_nodes else None
    leaf = _leaf(end.inputs["Volume"]) if end is not None and "Volume" in end.inputs else None
    if leaf is not None:
        density, color, turned, glow = _numbers(leaf)
        made["world"] = {"density": round(density, 6), "color": [round(v, 4) for v in color], "turned": round(turned, 3), "glow": [round(v, 4) for v in glow]}
        made["radius"] = round(ambiance._reach(scene), 2)
    return (made, b"".join(blob)) if items or leaf is not None else None


def _changed(_self, _context):
    sync.state.dirty = True


def register():
    bpy.types.Scene.blendermine_volumes = bpy.props.BoolProperty(name="Fog and Clouds in the Game", default=True, update=_changed,
                                                                 description="Volumes of Blender (Principled Volume, OpenVDB, the volume of the World) are seen in Minecraft")


def unregister():
    del bpy.types.Scene.blendermine_volumes
