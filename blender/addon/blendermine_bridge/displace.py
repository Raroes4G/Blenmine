# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Displacement: the relief of a material that really moves the surface.

Cycles cuts such a mesh finely when it renders, and moves its corners. Minecraft draws the triangles it is given, so the same is
done here: the triangles are cut until they are small enough (a plan, kept as long as the faces stay the same), Cycles works
out the heights of the material at each corner, whatever its nodes are, and the corners are moved along their normals, live."""
import hashlib
import time
import zlib

import bpy
import numpy as np

from . import link, sync

LIMIT = 200000          # triangles of one object, whatever is asked for
BIAS = 64.0             # light is never below nothing: the heights are baked with this added
KINDS = {'DISPLACEMENT', 'BOTH'}

_plans = {}             # mesh key -> Plan
_waiting = {}           # objects whose heights are to be worked out -> since when


def _socket(material):
    """The node that gives the relief of a material, when it moves the surface: (socket of the output, node or None)."""
    if material is None or material.node_tree is None or getattr(material, "displacement_method", 'BUMP') not in KINDS:
        return None, None
    end = material.node_tree.get_output_node('CYCLES') or material.node_tree.get_output_node('ALL')
    socket = end.inputs.get("Displacement") if end is not None else None
    if socket is None or not socket.is_linked:
        return None, None
    from . import looks
    return socket, looks.feed(socket, groups=False)[0]


def wanted(obj):
    if obj.type not in {'MESH', 'CURVE', 'SURFACE', 'META', 'FONT'} or obj.original.blendermine_relief_triangles <= 0:
        return False
    return any(_socket(slot.material)[0] is not None for slot in obj.material_slots)


def _how(material):
    """What a height becomes, without another bake: (whether it is a vector, its space, middle, scale), or None without relief."""
    socket, node = _socket(material)
    if socket is None:
        return None
    if node is not None and node.type in {'DISPLACEMENT', 'VECTOR_DISPLACEMENT'} and not node.mute:
        middle, scale = node.inputs.get("Midlevel"), node.inputs.get("Scale")
        number = lambda s, other: other if s is None or s.is_linked else float(s.default_value)
        return node.type == 'VECTOR_DISPLACEMENT', node.space, number(middle, 0.0), number(scale, 1.0)
    return True, 'OBJECT', 0.0, 1.0   # any vector


class Plan:
    """How the triangles of a mesh are cut: each new corner is a mean of the three of the triangle it is in."""

    def __init__(self, key, corners, points, triangles):
        self.key = key
        count = len(corners) // 3
        tri = corners.reshape(-1, 3).astype(np.int64)
        src = np.arange(count, dtype=np.int64)
        bary = np.broadcast_to(np.eye(3, dtype=np.float32), (count, 3, 3)).copy()
        where = points.astype(np.float64)
        area = 0.5 * np.linalg.norm(np.cross(where[tri[:, 1]] - where[tri[:, 0]], where[tri[:, 2]] - where[tri[:, 0]]), axis=1).sum()
        # equal triangles of side s have an area of 0.433 s²; the cuts leave some that are longer than wide
        side = max(np.sqrt(area / max(triangles, 1) / 0.433), 1e-5) * 1.35
        for _ in range(14):
            made = self._cut(tri, src, bary, where, side)
            if made is None or len(made[0]) > min(LIMIT, max(triangles * 2, count)):
                break
            tri, src, bary, where = made
        order = np.argsort(src, kind="stable")   # the materials stay one after the other
        self.tri, self.src, self.bary = tri[order], src[order], bary[order]
        self.count, self.points = len(tri), len(where)
        # any corner stands for its vertex: all of them say the same place
        flat = self.tri.reshape(-1)
        _, first = np.unique(flat, return_index=True)
        self.first = first
        self.heights = None     # for each corner: three numbers of its material
        self.signature = None   # what they were worked out from

    @staticmethod
    def _cut(tri, src, bary, where, side):
        """Every edge that is too long is cut in its middle, on both of its sides at once: there is never a hole."""
        a, b = tri, np.roll(tri, -1, axis=1)
        low, high = np.minimum(a, b), np.maximum(a, b)
        long_ = np.linalg.norm(where[low] - where[high], axis=2) > side
        if not long_.any():
            return None
        codes = low * len(where) + high
        edges, at = np.unique(codes[long_], return_inverse=True)
        middle = np.full(tri.shape, -1, dtype=np.int64)
        middle[long_] = at.reshape(-1) + len(where)
        made = (where[edges // len(where)] + where[edges % len(where)]) * 0.5
        where = np.concatenate((where, made))
        halves = (bary + np.roll(bary, -1, axis=1)) * 0.5   # of the edges, for each triangle
        out_tri, out_src, out_bary = [tri[~long_.any(1)]], [src[~long_.any(1)]], [bary[~long_.any(1)]]
        cuts = long_.sum(1)

        def add(rows, *corners):
            """@param corners (whether it is the middle of an edge, which one) for each row"""
            points, parts = [], []
            for half, index in corners:
                points.append((middle if half else tri)[rows, index])
                parts.append((halves if half else bary)[rows, index])
            out_tri.append(np.stack(points, 1))
            out_src.append(src[rows])
            out_bary.append(np.stack(parts, 1))
        rows = np.flatnonzero(cuts == 1)
        if len(rows):
            e = np.argmax(long_[rows], axis=1)
            add(rows, (True, e), (False, (e + 1) % 3), (False, (e + 2) % 3))
            add(rows, (True, e), (False, (e + 2) % 3), (False, e))
        rows = np.flatnonzero(cuts == 2)
        if len(rows):
            e = np.argmin(long_[rows], axis=1)   # the one that stays whole: from e to e + 1
            add(rows, (True, (e + 1) % 3), (False, (e + 2) % 3), (True, (e + 2) % 3))
            add(rows, (False, e), (False, (e + 1) % 3), (True, (e + 1) % 3))
            add(rows, (False, e), (True, (e + 1) % 3), (True, (e + 2) % 3))
        rows = np.flatnonzero(cuts == 3)
        if len(rows):
            zero = np.zeros(len(rows), dtype=np.int64)
            add(rows, (False, zero), (True, zero), (True, zero + 2))
            add(rows, (True, zero), (False, zero + 1), (True, zero + 1))
            add(rows, (True, zero + 2), (True, zero + 1), (False, zero + 2))
            add(rows, (True, zero), (True, zero + 1), (True, zero + 2))
        return np.concatenate(out_tri), np.concatenate(out_src), np.concatenate(out_bary), where

    def spread(self, corners):
        """What each corner of the triangles has (three rows for a triangle), at the new corners."""
        data = corners.reshape(-1, 3, corners.shape[-1])[self.src]
        return np.einsum("tcs,tsk->tck", self.bary, data).reshape(-1, corners.shape[-1])


def _plan(obj, mesh_key, index, co, normals):
    """The plan for these faces; another one is made when they are others."""
    asked = int(obj.original.blendermine_relief_triangles) * 1000
    key = (zlib.crc32(index.tobytes()), len(co), asked)
    plan = _plans.get(mesh_key)
    if plan is None or plan.key != key:
        scale = np.array(obj.matrix_world.to_scale(), dtype=np.float32)
        plan = _plans[mesh_key] = Plan(key, index, co * np.where(np.abs(scale) > 1e-6, scale, 1.0), asked)
    return plan


def _vertex_normals(mesh, count):
    out = np.empty(count * 3, dtype=np.float32)
    mesh.vertex_normals.foreach_get("vector", out)
    return out.reshape(-1, 3)


def _signature(obj, co, uv):
    from . import ambiance
    parts = []
    for slot in obj.material_slots:
        material = slot.material
        if _socket(material)[0] is not None:
            parts.append((material.name_full, _tree(material)))
        else:
            parts.append(None)
    return hashlib.blake2b(repr((parts, zlib.crc32(np.rint(co * 1000.0).astype(np.int32).tobytes()), zlib.crc32(uv.tobytes()))).encode(), digest_size=12).hexdigest()


def _tree(material):
    """What the relief depends on: not the numbers of its last node, which are applied live."""
    from . import looks
    socket, last = _socket(material)
    if last is None:
        return ""
    direct = last.type in {'DISPLACEMENT', 'VECTOR_DISPLACEMENT'}
    seen, said, stack = set(), [], [last]
    while stack:
        node = stack.pop()
        if node.name in seen:
            continue
        seen.add(node.name)
        said.append(_node(node, node == last and direct))
        for other in node.inputs:
            if other.is_linked:
                said.append((node.name, other.identifier, other.links[0].from_node.name, other.links[0].from_socket.identifier))
                stack.append(other.links[0].from_node)
        image = getattr(node, "image", None)
        if image is not None:
            said.append((image.name_full, looks.versions.get(image.name_full, 0), tuple(image.size)))
        if node.type == 'GROUP' and node.node_tree is not None:
            from . import ambiance
            said.append(ambiance._signature(node.node_tree))
    return sorted(map(repr, said))


def _node(node, last):
    said = [node.name, node.type, node.mute]
    for prop in node.bl_rna.properties:
        if prop.identifier in {'location', 'location_absolute', 'width', 'height', 'select', 'name', 'label', 'dimensions', 'color', 'show_options', 'show_preview', 'show_texture', 'hide',
                               'warning_propagation', 'parent', 'inputs', 'outputs', 'internal_links', 'rna_type'} or prop.type in {'POINTER', 'COLLECTION'}:
            continue
        value = getattr(node, prop.identifier)
        said.append((prop.identifier, repr(value[:]) if getattr(prop, "is_array", False) else repr(value)))
    if node.type == 'VALTORGB':
        said.append([(round(e.position, 5), tuple(e.color)) for e in node.color_ramp.elements])
    if hasattr(node, "mapping") and hasattr(node.mapping, "curves"):
        said.append([[tuple(p.location) for p in c.points] for c in node.mapping.curves])
    for socket in node.inputs:
        if not socket.is_linked and hasattr(socket, "default_value") and not (last and socket.identifier in {"Midlevel", "Scale"}):
            value = socket.default_value
            said.append((socket.identifier, repr(value[:]) if hasattr(value, "__len__") and not isinstance(value, str) else repr(value)))
    return said


def _tangents(points, uv, normals, tri):
    """Along the U of the image, at each vertex."""
    p, t = points[tri], uv.reshape(-1, 3, 2)
    e1, e2, d1, d2 = p[:, 1] - p[:, 0], p[:, 2] - p[:, 0], t[:, 1] - t[:, 0], t[:, 2] - t[:, 0]
    r = d1[:, 0] * d2[:, 1] - d2[:, 0] * d1[:, 1]
    along = (e1 * d2[:, 1:] - e2 * d1[:, 1:]) * np.sign(r)[:, None]
    out = np.zeros_like(points)
    for k in range(3):
        np.add.at(out, tri[:, k], along)
    out -= normals * (out * normals).sum(1, keepdims=True)
    size = np.linalg.norm(out, axis=1, keepdims=True)
    return np.where(size > 1e-9, out / np.maximum(size, 1e-9), 0.0)


def _unit(v):
    return v / np.maximum(np.linalg.norm(v, axis=-1, keepdims=True), 1e-12)


def _moved(obj, plan, co, index, smooth, slots, uv):
    """(the places of the new vertices, or None when nothing is known of their heights)"""
    rest = plan.spread(co[index])[plan.first]
    if plan.heights is None:
        return None, rest
    normals = _unit(plan.spread(smooth[index])[plan.first])
    offset = np.zeros((plan.count * 3, 3), dtype=np.float32)
    corner = plan.tri.reshape(-1)
    slot_of = np.repeat(slots[plan.src], 3)
    tangents = None
    world = np.array(obj.matrix_world, dtype=np.float32)[:3, :3]
    for number, slot in enumerate(obj.material_slots):
        how = _how(slot.material)
        here = slot_of == min(number, max(len(obj.material_slots) - 1, 0))
        if how is None or not here.any():
            continue
        vector, space, middle, scale = how
        found, along = plan.heights[here], normals[corner[here]]
        if not vector:
            move = along * ((found[:, :1] - middle) * scale)
            if space == 'WORLD':   # blocks of the world, whatever the scale of the object
                move = _unit(along @ np.linalg.inv(world)) * ((found[:, :1] - middle) * scale) @ np.linalg.inv(world).T
        else:
            move = (found - middle) * scale
            if space == 'TANGENT':
                if tangents is None:
                    tangents = _tangents(rest, uv, normals, plan.tri)
                side = tangents[corner[here]]
                move = side * move[:, :1] + along * move[:, 1:2] + np.cross(along, side) * move[:, 2:]
            elif space == 'WORLD':
                move = move @ np.linalg.inv(world).T
        offset[here] = move
    # a vertex between two materials takes the mean
    total = np.zeros((plan.points, 3), dtype=np.float32)
    for k in range(3):
        total[:, k] = np.bincount(corner, weights=offset[:, k], minlength=plan.points)
    times = np.maximum(np.bincount(corner, minlength=plan.points), 1)[:, None]
    return rest + np.nan_to_num(total / times), rest


def _shaded(points, plan, before):
    """The normals of the moved surface; what was a sharp edge stays one."""
    tri = plan.tri
    p = points[tri]
    faces = np.cross(p[:, 1] - p[:, 0], p[:, 2] - p[:, 0])   # longer for a larger triangle: it counts more
    groups = np.concatenate((tri.reshape(-1, 1), np.rint(before * 16.0).astype(np.int64) + 16), axis=1)
    code = ((groups[:, 0] * 64 + groups[:, 1]) * 64 + groups[:, 2]) * 64 + groups[:, 3]
    _, which = np.unique(code, return_inverse=True)
    which = which.reshape(-1)
    repeated = np.repeat(faces, 3, axis=0)
    total = np.stack([np.bincount(which, weights=repeated[:, k]) for k in range(3)], axis=1)
    return _unit(total)[which].astype(np.float32)


def apply(obj, mesh_key, mesh, out, index, slots, co, told=None):
    """The arrays of extract.mesh_arrays() with the relief of the materials: (corners, index of their vertex, slots, count of vertices)."""
    if mesh_key is None or not wanted(obj):
        return out, index, slots, len(co)
    plan = _plan(obj, mesh_key, index, co, None)
    smooth = _vertex_normals(mesh, len(co))
    uv = plan.spread(out["uv"].astype(np.float32))
    now = _signature(obj, co, out["uv"])
    if told is not None:
        told.append(now)
    elif plan.signature != now and not sync.state.suspended:
        _waiting.setdefault(obj.original.name_full, time.perf_counter())
    points, _rest = _moved(obj, plan, co, index, smooth, slots, uv)
    if points is None:
        return out, index, slots, len(co)
    made = np.zeros(plan.count * 3, dtype=out.dtype)
    flat = plan.tri.reshape(-1)
    made["co"] = points[flat]
    made["uv"] = uv
    before = _unit(plan.spread(out["no"][:, :3].astype(np.float32)))
    made["no"][:, :3] = np.clip(np.rint(_shaded(points, plan, before) * 127.0), -127, 127).astype(np.int8)
    made["col"] = np.clip(np.rint(plan.spread(out["col"].astype(np.float32))), 0, 255).astype(np.uint8)
    return made, flat.astype(np.int32), slots[plan.src], plan.points


def positions(obj, mesh_key, mesh, co):
    """The same for one frame of an animation, where only the places change."""
    if mesh_key not in _plans or _plans[mesh_key].heights is None or not wanted(obj):
        return co
    plan = _plans[mesh_key]
    mesh.calc_loop_triangles()
    count = len(mesh.loop_triangles)
    corners, vertex_of, slots = np.empty(count * 3, dtype=np.int32), np.empty(len(mesh.loops), dtype=np.int32), np.empty(count, dtype=np.int32)
    mesh.loop_triangles.foreach_get("loops", corners)
    mesh.loop_triangles.foreach_get("material_index", slots)
    mesh.loops.foreach_get("vertex_index", vertex_of)
    order = np.argsort(slots, kind="stable")
    index = vertex_of[corners.reshape(-1, 3)[order].reshape(-1)]
    if plan.key[:2] != (zlib.crc32(index.tobytes()), len(co)):
        return co
    layer = mesh.uv_layers.active
    uv = np.zeros((count * 3, 2), dtype=np.float32)
    if layer is not None:
        all_ = np.empty(len(mesh.loops) * 2, dtype=np.float32)
        layer.uv.foreach_get("vector", all_)
        uv = all_.reshape(-1, 2)[corners.reshape(-1, 3)[order].reshape(-1)]
    points, _ = _moved(obj, plan, co, index, _vertex_normals(mesh, len(co)), slots[order], plan.spread(uv))
    return co if points is None else points.astype(np.float32)


# ---------------------------------------------------------------- the heights, by Cycles


class _Shines:
    """While it lasts, a material shines with its heights."""

    def __init__(self, material):
        self.tree = tree = material.node_tree
        self.made, self.before, self.output = [], None, tree.get_output_node('CYCLES') or tree.get_output_node('ALL')
        self.method = material.displacement_method
        self.material = material
        socket, node = _socket(material)
        source = None
        if node is not None:
            own = node.inputs.get("Height") or node.inputs.get("Vector") if node.type in {'DISPLACEMENT', 'VECTOR_DISPLACEMENT'} and not node.mute else None
            source = own if own is not None else socket
        surface = self.output.inputs["Surface"]
        self.before = surface.links[0].from_socket if surface.is_linked else None
        shine = self._new('ShaderNodeEmission')
        add = self._new('ShaderNodeVectorMath')
        add.operation = 'ADD'
        add.inputs[1].default_value = (BIAS, BIAS, BIAS)
        if source is not None and source.is_linked:
            tree.links.new(source.links[0].from_socket, add.inputs[0])
        elif source is not None:
            value = source.default_value
            add.inputs[0].default_value = tuple(value)[:3] if hasattr(value, "__len__") else (value, value, value)
        tree.links.new(add.outputs[0], shine.inputs["Color"])
        tree.links.new(shine.outputs[0], surface)
        material.displacement_method = 'BUMP'    # the heights are those of the smooth surface
        self.moving = socket.links[0].from_socket if socket is not None and socket.is_linked else None
        if self.moving is not None:
            tree.links.remove(socket.links[0])
        self.displacement = socket

    def _new(self, kind):
        node = self.tree.nodes.new(kind)
        self.made.append(node)
        return node

    def restore(self):
        surface = self.output.inputs["Surface"]
        for node in self.made:
            self.tree.nodes.remove(node)
        if self.before is not None:
            self.tree.links.new(self.before, surface)
        if self.moving is not None:
            self.tree.links.new(self.moving, self.output.inputs["Displacement"])
        self.material.displacement_method = self.method


def _stand_in(obj, depsgraph):
    """A mesh cut as the plan says, with all that the nodes may read: (mesh, plan, mesh key, signature) or None."""
    evaluated = obj.evaluated_get(depsgraph)
    source = evaluated.to_mesh(preserve_all_data_layers=True, depsgraph=depsgraph)
    if source is None:
        return None
    try:
        source.calc_loop_triangles()
        count = len(source.loop_triangles)
        if count == 0:
            return None
        corners, slots, vertex_of = np.empty(count * 3, dtype=np.int32), np.empty(count, dtype=np.int32), np.empty(len(source.loops), dtype=np.int32)
        source.loop_triangles.foreach_get("loops", corners)
        source.loop_triangles.foreach_get("material_index", slots)
        source.loops.foreach_get("vertex_index", vertex_of)
        order = np.argsort(slots, kind="stable")
        corners, slots = corners.reshape(-1, 3)[order].reshape(-1), slots[order]
        co = np.empty(len(source.vertices) * 3, dtype=np.float32)
        source.vertices.foreach_get("co", co)
        co = co.reshape(-1, 3)
        index = vertex_of[corners]
        plan = _plan(evaluated, obj.name_full, index, co, None)
        points = plan.spread(co[index])[plan.first]
        made = bpy.data.meshes.new("Minecraft relief")
        made.vertices.add(plan.points)
        made.vertices.foreach_set("co", points.ravel())
        made.loops.add(plan.count * 3)
        made.loops.foreach_set("vertex_index", plan.tri.reshape(-1).astype(np.int32))
        made.polygons.add(plan.count)
        made.polygons.foreach_set("loop_start", np.arange(plan.count, dtype=np.int32) * 3)
        made.polygons.foreach_set("material_index", slots[plan.src].astype(np.int32))
        made.update(calc_edges=True)
        made.validate()
        if len(made.polygons) != plan.count:
            bpy.data.meshes.remove(made)
            return None
        for layer in source.uv_layers:
            data = np.empty(len(source.loops) * 2, dtype=np.float32)
            layer.uv.foreach_get("vector", data)
            new = made.uv_layers.new(name=layer.name, do_init=False)
            if new is not None:
                new.uv.foreach_set("vector", plan.spread(data.reshape(-1, 2)[corners]).ravel())
                new.active_render = layer.active_render
        for attribute in source.color_attributes:
            data = np.empty(len(attribute.data) * 4, dtype=np.float32)
            attribute.data.foreach_get("color", data)
            data = data.reshape(-1, 4)[index if attribute.domain == 'POINT' else corners]
            made.color_attributes.new(attribute.name, 'FLOAT_COLOR', 'CORNER').data.foreach_set("color", plan.spread(data).ravel())
        for attribute in source.attributes:   # those of geometry nodes
            if attribute.domain == 'POINT' and attribute.data_type in {'FLOAT', 'FLOAT_VECTOR'} and not attribute.name.startswith(".") and attribute.name != "position":
                wide, name = (1, "value") if attribute.data_type == 'FLOAT' else (3, "vector")
                data = np.empty(len(attribute.data) * wide, dtype=np.float32)
                attribute.data.foreach_get(name, data)
                made.attributes.new(attribute.name, attribute.data_type, 'POINT').data.foreach_set(name, plan.spread(data.reshape(-1, wide)[index])[plan.first].ravel())
        for material in source.materials if len(source.materials) else [s.material for s in obj.material_slots]:
            made.materials.append(material)
        made.shade_smooth()
        if obj.type == 'MESH':   # "Generated" is where it was before its modifiers
            made.use_auto_texspace = False
            made.texspace_location, made.texspace_size = obj.data.texspace_location, obj.data.texspace_size
        uv = np.zeros((count * 3, 2), dtype=np.float32)
        return made, plan, co, corners
    finally:
        evaluated.to_mesh_clear()


def bake(context, obj):
    """Works out the heights of an object. Outside of the handlers of the dependency graph only."""
    scene, view_layer = context.scene, context.view_layer
    chosen, active = list(context.selected_objects), view_layer.objects.active
    cycles, how = scene.cycles, scene.render.bake
    kept = [(scene.render, "engine"), (cycles, "samples"), (cycles, "device"), (cycles, "bake_type"), (cycles, "use_denoising"), (how, "use_selected_to_active"), (how, "target"),
            (how, "use_clear")]
    kept = [(where, name, getattr(where, name)) for where, name in kept]
    double, mesh, shining = None, None, []
    with sync.suspended():
        try:
            made = _stand_in(obj, context.evaluated_depsgraph_get())
            if made is None:
                return False
            mesh, plan, _co, _corners = made
            target = mesh.color_attributes.new("blendermine_height", 'FLOAT_COLOR', 'CORNER')
            mesh.color_attributes.active_color = target
            mesh.color_attributes.render_color_index = mesh.color_attributes.find("blendermine_height")
            double = bpy.data.objects.new("Minecraft relief", mesh)
            double.matrix_world = obj.matrix_world
            scene.collection.objects.link(double)
            materials = {m for m in mesh.materials if m is not None and m.node_tree is not None}
            plain = [m for m in materials if _socket(m)[0] is None]
            for material in materials:
                if material not in plain:
                    shining.append(_Shines(material))
            if plain:   # these stay flat, and are not looked at
                for i, material in enumerate(mesh.materials):
                    if material in plain:
                        mesh.materials[i] = None
            scene.render.engine = 'CYCLES'
            cycles.samples, cycles.device, cycles.use_denoising = 1, 'CPU', False
            how.use_selected_to_active, how.target, how.use_clear = False, 'VERTEX_COLORS', True
            for other in chosen:
                other.select_set(False)
            double.select_set(True)
            view_layer.objects.active = double
            view_layer.update()
            bpy.ops.object.bake(type='EMIT', target='VERTEX_COLORS')
            found = np.empty(plan.count * 3 * 4, dtype=np.float32)
            mesh.color_attributes["blendermine_height"].data.foreach_get("color", found)
            heights = found.reshape(-1, 4)[:, :3] - BIAS
            plan.heights = np.where(heights < -BIAS + 1e-3, 0.0, heights)   # nothing was baked there
            return True
        finally:
            for one in shining:
                one.restore()
            for where, name, value in kept:
                setattr(where, name, value)
            if double is not None:
                bpy.data.objects.remove(double)
            if mesh is not None:
                bpy.data.meshes.remove(mesh)
            for other in chosen:
                other.select_set(True)
            view_layer.objects.active = active


def _now(obj, depsgraph):
    """The signature of the heights that an object should have."""
    evaluated = obj.evaluated_get(depsgraph)
    from . import extract
    told = []
    extract.mesh_arrays(evaluated, depsgraph, obj.name_full, told)
    return told[0] if told else None


def work(context, wait=0.8):
    """Bakes what waits since a moment. Returns how many were."""
    done = 0
    for name, since in list(_waiting.items()):
        if time.perf_counter() - since < wait:
            continue
        obj = bpy.data.objects.get(name)
        _waiting.pop(name, None)
        if obj is None or not wanted(obj) or name not in context.view_layer.objects:
            continue
        started = time.perf_counter()
        try:
            made = bake(context, obj)
        except RuntimeError as error:
            print("Blenmine: the relief of %s could not be worked out: %s" % (name, error))
            made = False
        plan = _plans.get(name)
        if plan is not None:
            plan.signature = _now(obj, context.evaluated_depsgraph_get())   # also when it failed: not again until it changes
        print("Blenmine: relief of %s: %s triangles, %.2f s" % (name, plan.count if plan else 0, time.perf_counter() - started))
        if made:
            done += 1
            sync.state.dirty_objects.add(name)
            sync.state.dirty = True
            sync.state.revision += 1
    return done


def _tick():
    try:
        from . import textures
        if _waiting and link.connected() and not sync.state.suspended and bpy.context.mode == 'OBJECT' \
                and not any(w.screen.is_animation_playing for w in bpy.data.window_managers[0].windows):
            where = textures._context()
            if where is not None:
                with bpy.context.temp_override(**where):
                    work(bpy.context)
    except Exception:
        import traceback
        traceback.print_exc()
    return 0.4


def finish():
    """Before a save: nothing waits any more."""
    from . import textures
    where = textures._context() if _waiting and bpy.context.mode == 'OBJECT' else None
    if where is not None:
        with bpy.context.temp_override(**where):
            work(bpy.context, wait=0.0)


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


class BLENDERMINE_PT_relief(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_relief"
    bl_label = "Minecraft: Relief"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "material"

    @classmethod
    def poll(cls, context):
        material = context.object.active_material if context.object is not None else None
        end = material.node_tree.get_output_node('ALL') if material is not None and material.node_tree is not None else None
        return end is not None and end.inputs["Displacement"].is_linked

    def draw(self, context):
        layout, obj, material = self.layout, context.object, context.object.active_material
        layout.use_property_split = True
        layout.prop(material, "displacement_method", text=tr("Déplacement", "Displacement"))
        if material.displacement_method not in KINDS:
            layout.label(text=tr("« Relief seulement » ne déforme pas la surface", "\"Bump Only\" does not move the surface"), icon='INFO')
            return
        layout.prop(obj, "blendermine_relief_triangles", text=tr("Milliers de triangles", "Thousands of Triangles"))
        plan = _plans.get(obj.name_full)
        if obj.name_full in _waiting:
            layout.label(text=tr("Calcul en cours...", "Being worked out..."), icon='TIME')
        elif plan is not None and plan.heights is not None:
            layout.label(text=tr("%d triangles dans le jeu", "%d triangles in the game") % plan.count, icon='CHECKMARK')


def _changed(self, _context):
    sync.state.dirty_objects.add(self.name_full)
    sync.state.dirty = True
    sync.state.revision += 1


@bpy.app.handlers.persistent
def _loaded(*_):
    _plans.clear()
    _waiting.clear()


def register():
    BLENDERMINE_PT_relief.bl_label = tr("Minecraft : relief", "Minecraft: Relief")
    bpy.types.Object.blendermine_relief_triangles = bpy.props.IntProperty(
        name="Thousands of Triangles", default=40, min=0, max=200, soft_max=120, update=_changed,
        description="How finely Minecraft cuts this object for the displacement of its materials; 0 for none")
    bpy.utils.register_class(BLENDERMINE_PT_relief)
    bpy.app.timers.register(_tick, first_interval=1.0, persistent=True)
    bpy.app.handlers.load_post.append(_loaded)


def unregister():
    if _loaded in bpy.app.handlers.load_post:
        bpy.app.handlers.load_post.remove(_loaded)
    if bpy.app.timers.is_registered(_tick):
        bpy.app.timers.unregister(_tick)
    bpy.utils.unregister_class(BLENDERMINE_PT_relief)
    del bpy.types.Object.blendermine_relief_triangles
