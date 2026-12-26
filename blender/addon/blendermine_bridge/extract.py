# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Reads what Blender evaluated (modifiers, geometry nodes, shape keys, armatures: all applied) into
the arrays Minecraft draws. Positions stay in Blender's axes; Minecraft applies the axis change."""
import numpy as np

import bpy

from . import looks, textures

MAX_TEXTURE = looks.MAX_TEXTURE
# position 3f, uv 2f, normal 4b, color 4B
VERTEX = np.dtype([("co", "<f4", 3), ("uv", "<f4", 2), ("no", "i1", 4), ("col", "u1", 4)])


def linear_to_srgb(value):
    value = np.clip(np.asarray(value, dtype=np.float32), 0.0, 1.0)
    return np.where(value <= 0.0031308, value * 12.92, 1.055 * np.power(value, 1 / 2.4) - 0.055)


def mesh_arrays(obj, depsgraph, mesh_key=None, told=None):
    """The triangles of an evaluated object, grouped by material.

    Returns (ranges, vertex bytes, corner-to-vertex indices, vertex count) or None without faces."""
    try:
        mesh = obj.to_mesh(preserve_all_data_layers=False, depsgraph=depsgraph)
    except RuntimeError:   # curves of hair, without any surface
        mesh = None
    if mesh is None:
        return None
    try:
        mesh.calc_loop_triangles()
        count = len(mesh.loop_triangles)
        if count == 0:
            return None
        corners = np.empty(count * 3, dtype=np.int32)
        mesh.loop_triangles.foreach_get("loops", corners)
        slots = np.zeros(count, dtype=np.int32)
        mesh.loop_triangles.foreach_get("material_index", slots)

        order = np.argsort(slots, kind="stable")
        corners = corners.reshape(-1, 3)[order].reshape(-1)
        slots = slots[order]

        loops = len(mesh.loops)
        vertex_of = np.empty(loops, dtype=np.int32)
        mesh.loops.foreach_get("vertex_index", vertex_of)
        co = np.empty(len(mesh.vertices) * 3, dtype=np.float32)
        mesh.vertices.foreach_get("co", co)
        co = co.reshape(-1, 3)
        normals = np.empty(loops * 3, dtype=np.float32)
        mesh.corner_normals.foreach_get("vector", normals)
        normals = normals.reshape(-1, 3)

        index = vertex_of[corners]
        out = np.zeros(count * 3, dtype=VERTEX)
        out["co"] = co[index]
        out["no"][:, :3] = np.clip(np.rint(normals[corners] * 127.0), -127, 127).astype(np.int8)

        spread = {}

        def unwrapped(name):
            """The UV of each corner in a map; without a name, in the one that Blender renders with."""
            if name not in spread:
                layer = mesh.uv_layers.get(name) if name else next((l for l in mesh.uv_layers if l.active_render), mesh.uv_layers.active)
                spread[name] = None
                if layer is not None and len(layer.uv) == loops:
                    uv = np.empty(loops * 2, dtype=np.float32)
                    layer.uv.foreach_get("vector", uv)
                    spread[name] = uv.reshape(-1, 2)[corners]
            return spread[name]

        plain = unwrapped("")
        if plain is not None:
            out["uv"] = plain

        names = [m.name_full if m is not None else "" for m in mesh.materials]
        if not names:
            names = [s.material.name_full if s.material else "" for s in obj.material_slots]
        painted = textures.of(obj)
        for slot, name in enumerate(names):
            asked, (layer, moved) = looks.spread_of(name)
            if asked and painted is not None and mesh.uv_layers.get(textures.LAYER) is not None and unwrapped(textures.LAYER) is not None:
                names[slot] = name + textures.SEPARATOR + painted.name_full
                layer, moved = textures.LAYER, None
            if not layer and moved is None or unwrapped(layer) is None:
                continue
            here = np.repeat(slots == slot, 3)
            uv = unwrapped(layer)[here]
            if moved is not None:  # by a Mapping node
                a, b, c, d, e, f = moved
                uv = np.stack((uv[:, 0] * a + uv[:, 1] * b + c, uv[:, 0] * d + uv[:, 1] * e + f), axis=1)
            out["uv"][here] = uv

        out["col"] = 255
        colors = mesh.color_attributes.active_color
        if colors is not None:
            data = np.empty(len(colors.data) * 4, dtype=np.float32)
            colors.data.foreach_get("color_srgb", data)
            data = np.clip(np.rint(data.reshape(-1, 4) * 255.0), 0, 255).astype(np.uint8)
            if colors.domain == 'POINT' and len(data) == len(co):
                out["col"] = data[index]
            elif colors.domain == 'CORNER' and len(data) == loops:
                out["col"] = data[corners]

        from . import displace
        out, index, slots, vertices = displace.apply(obj, mesh_key, mesh, out, index, slots, co, told)
        count = len(slots)
        ranges = []
        starts = np.flatnonzero(np.concatenate(([True], slots[1:] != slots[:-1])))
        ends = np.append(starts[1:], count)
        for start, end in zip(starts.tolist(), ends.tolist()):
            slot = int(slots[start])
            name = names[slot] if slot < len(names) else ""
            ranges.append([name, start * 3, (end - start) * 3])
        return ranges, out.tobytes(), index.astype("<u4"), vertices
    finally:
        obj.to_mesh_clear()


def vertex_positions(obj, depsgraph, mesh_key=None):
    """Only the evaluated vertex positions (animation bake)."""
    try:
        mesh = obj.to_mesh(preserve_all_data_layers=False, depsgraph=depsgraph)
    except RuntimeError:
        mesh = None
    if mesh is None:
        return None
    try:
        co = np.empty(len(mesh.vertices) * 3, dtype=np.float32)
        mesh.vertices.foreach_get("co", co)
        from . import displace
        return displace.positions(obj, mesh_key, mesh, co.reshape(-1, 3))
    finally:
        obj.to_mesh_clear()


# ---------------------------------------------------------------- materials


def _principled(tree):
    """The shader that gives the surface its look: the Principled BSDF behind the active output."""
    output = tree.get_output_node('ALL')
    if output is None or not output.inputs["Surface"].is_linked:
        return None
    seen, stack = set(), [output.inputs["Surface"].links[0].from_node]
    fallback = None
    while stack:
        node = stack.pop()
        if node in seen:
            continue
        seen.add(node)
        if node.type == 'BSDF_PRINCIPLED':
            return node
        if node.type in {'BSDF_DIFFUSE', 'EMISSION', 'BSDF_GLASS', 'BSDF_GLOSSY'}:
            fallback = fallback or node
        for socket in node.inputs:
            if socket.is_linked and socket.type == 'SHADER':
                stack.extend(link.from_node for link in socket.links)
    return fallback


def _image_behind(socket):
    """The first image texture feeding a socket, through mix, curve and colour nodes."""
    if socket is None or not socket.is_linked:
        return None
    seen, queue = set(), [link.from_node for link in socket.links]
    while queue:
        node = queue.pop(0)
        if node in seen:
            continue
        seen.add(node)
        if node.type == 'TEX_IMAGE' and node.image is not None:
            return node
        for other in node.inputs:
            if other.is_linked:
                queue.extend(link.from_node for link in other.links)
    return None


def _ramp_color(socket):
    """A plain colour standing for a procedural network: what feeds the socket, as far as it is constant."""
    node = socket.links[0].from_node
    if node.type == 'RGB':
        return node.outputs[0].default_value[:]
    if node.type == 'VALTORGB':
        elements = node.color_ramp.elements
        return [sum(e.color[i] for e in elements) / len(elements) for i in range(4)]
    return None


def material_info(material):
    """(message, image or None) describing a material for Minecraft."""
    info = {
        "type": "material",
        "id": material.name_full,
        "color": [1.0, 1.0, 1.0, 1.0],
        "metallic": 0.0,
        "roughness": 0.5,
        "emission": [0.0, 0.0, 0.0],
        "texture": "",
        "nearest": False,
        "cull": bool(material.use_backface_culling),
        "blend": getattr(material, "surface_render_method", 'DITHERED') == 'BLENDED',
    }
    image = None
    color = list(material.diffuse_color)
    tree = material.node_tree
    shader = _principled(tree) if tree is not None else None
    if shader is not None:
        base = shader.inputs.get("Base Color") or shader.inputs.get("Color")
        if base is not None:
            color = list(base.default_value)
            node = _image_behind(base)
            if node is not None:
                image = node.image
                color = [1.0, 1.0, 1.0, 1.0]
                info["nearest"] = node.interpolation == 'Closest'
            elif base.is_linked:
                found = _ramp_color(base)
                color = list(found) if found else list(material.diffuse_color)
        alpha = shader.inputs.get("Alpha")
        if alpha is not None:
            if alpha.is_linked:
                info["blend"] = True
            else:
                color[3] = float(alpha.default_value)
                info["blend"] = info["blend"] or color[3] < 0.999
        for key, name in (("metallic", "Metallic"), ("roughness", "Roughness")):
            socket = shader.inputs.get(name)
            if socket is not None and not socket.is_linked:
                info[key] = float(socket.default_value)
        if shader.type == 'EMISSION':
            strength = float(shader.inputs["Strength"].default_value)
            info["emission"] = [min(1.0, c * min(strength, 1.0)) for c in color[:3]]
        else:
            emission, strength = shader.inputs.get("Emission Color"), shader.inputs.get("Emission Strength")
            if emission is not None and strength is not None:
                power = min(float(strength.default_value), 1.0)
                info["emission"] = [min(1.0, c * power) for c in emission.default_value[:3]]
    rgb = linear_to_srgb(color[:3])
    info["color"] = [float(c) for c in rgb] + [float(color[3])]
    info["emission"] = [float(c) for c in linear_to_srgb(info["emission"])]
    if image is not None:
        info["texture"] = image.name_full
    return info, image


def image_pixels(image):
    """(width, height, RGBA8 bytes, bottom row first), reduced to MAX_TEXTURE."""
    width, height = image.size
    if width == 0 or height == 0:
        return None
    data = np.empty(width * height * 4, dtype=np.float32)
    image.pixels.foreach_get(data)
    data = data.reshape(height, width, 4)
    step = max(1, -(-max(width, height) // MAX_TEXTURE))
    if step > 1:
        data = data[: height - height % step, : width - width % step]
        data = data.reshape(height // step, step, width // step, step, 4).mean(axis=(1, 3))
        height, width = data.shape[:2]
    if image.is_float:
        data = np.concatenate((linear_to_srgb(data[..., :3]), data[..., 3:]), axis=2)
    pixels = np.clip(np.rint(data * 255.0), 0, 255).astype(np.uint8)
    return width, height, pixels.tobytes()


def has_geometry(obj):
    return obj.type in {'MESH', 'CURVE', 'SURFACE', 'META', 'FONT'} or (
        obj.type in {'CURVES', 'POINTCLOUD'} and any(m.type == 'NODES' for m in obj.modifiers))


def scene_of_window():
    """The scene and view layer shown in the first window: what Minecraft displays."""
    manager = bpy.data.window_managers[0] if bpy.data.window_managers else None
    if manager is None or not manager.windows:
        return None, None
    window = manager.windows[0]
    return window.scene, window.view_layer
