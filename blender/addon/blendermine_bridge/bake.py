# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Animation for Minecraft without Blender: the timeline evaluated by Blender, frame by frame.

Blender stays the only evaluator, so whatever moves in the viewport (keyframes, interpolation, drivers,
constraints, armatures, shape keys, modifiers, geometry nodes) moves the same in Minecraft: matrices for
what moves, vertex positions for what deforms."""
import bpy
import zlib

import numpy as np

from . import extract, link, sync, water

MAX_FRAMES = 3000
MAX_BYTES = 160 << 20
MAX_PAGES = 256 << 20  # of the squeezed meshes of those whose topology changes: fewer frames of them rather than more

SIMULATIONS = {'CLOTH', 'SOFT_BODY', 'OCEAN', 'WAVE', 'DYNAMIC_PAINT', 'FLUID', 'PARTICLE_SYSTEM'}

_baked_revision = None


def has_animation(scene):
    for group in (bpy.data.objects, bpy.data.meshes, bpy.data.armatures, bpy.data.shape_keys,
                  bpy.data.curves, bpy.data.node_groups):
        for data in group:
            animation = data.animation_data
            if animation is not None and (animation.action is not None or len(animation.drivers)
                                          or any(len(track.strips) for track in animation.nla_tracks)):
                return True
    if water.wanted(scene) and water.animated(scene):
        return True
    if clip_actions(scene):
        return True
    # motion without keyframes: simulations, and nodes that read the time
    for obj in scene.objects:
        if obj.rigid_body is not None and not scene.blendermine_physics:
            return True
        for modifier in obj.modifiers:
            if modifier.type in SIMULATIONS and not obj.blendermine_cloth.on:
                return True
            if modifier.type == 'NODES' and modifier.node_group is not None \
                    and _reads_time(modifier.node_group, set()):
                return True
    return False


def _reads_time(tree, seen):
    if tree in seen:
        return False
    seen.add(tree)
    for node in tree.nodes:
        if node.type in {'INPUT_SCENE_TIME', 'SIMULATION_INPUT'}:
            return True
        if node.type == 'GROUP' and node.node_tree is not None and _reads_time(node.node_tree, seen):
            return True
    return False


def _may_deform(obj):
    if obj.original.type in {'MESH', 'CURVES'} and obj.original.blendermine_cloth.on:
        return False   # it moves by itself in the game (cloth.py)
    if obj.type != 'MESH':
        return True
    original = obj.original
    data = original.data
    return bool(original.modifiers) or (
        data is not None and (data.shape_keys is not None or data.animation_data is not None))


def bake(force=False):
    """Evaluate the frame range and send it. Does nothing if nothing changed since the last bake."""
    global _baked_revision
    scene, view_layer = extract.scene_of_window()
    if scene is None:
        return
    revision = (sync.state.revision, scene.name, scene.frame_start, scene.frame_end, scene.render.fps)
    if revision == _baked_revision and not force:
        return
    if not has_animation(scene):
        link.send({"type": "anim", "frames": 0})
        _baked_revision = revision
        return
    start, end = scene.frame_start, scene.frame_end
    step = frame_step(scene)
    frames = list(range(start, end + 1, step))
    samples = water.Samples(scene)
    for sampler in SAMPLERS:
        sampler.begin(scene, frames, scene.render.fps / scene.render.fps_base / step)
    changing = set()   # meshes whose number of vertices is not always the same
    tracks, shapes = _evaluate(scene, view_layer, frames, samples, changing=changing)
    for sampler in SAMPLERS:
        sampler.end(scene)
    CLIPS.clear()
    CLIPS.update(_marked(scene, frames))
    total = _evaluate_clips(scene, view_layer, step, tracks, shapes, len(frames))
    from . import physics
    for name in physics.driven(scene):
        tracks.pop(name, None)  # the physics of the world moves it
    for positions in shapes.values():
        positions.extend([None] * (total - len(positions)))
    sync.state.dirty = True  # what the samplers found goes with the next flush (extras.py)
    for key in {key for key, positions in shapes.items() if len({len(p) for p in positions if p is not None}) > 1} | changing:
        shapes.pop(key, None)
    names, blobs = _pack_tracks(tracks, total)
    meshes = _pack_shapes(shapes, total, blobs)
    settings, numbers = samples.pack()
    blobs.append(numbers)
    books = _books(scene, view_layer, frames, changing, blobs)
    link.send({
        "type": "anim",
        "frames": total,
        "main": len(frames),
        "fps": scene.render.fps / scene.render.fps_base / step,
        "start": start,
        "step": step,
        "objects": names,
        "meshes": meshes,
        "water": settings,
        "books": books,
    }, b"".join(blobs))
    if books:
        sync.commit(scene)  # materials may have come with them
    _baked_revision = revision


# ---------------------------------------------------------------- what creatures do (actions and markers)

# what a creature does in the game, and the names an action or a marker of the timeline may have for it
CLIP_NAMES = {
    "walk": ("walk", "walking", "marche", "marcher"), "run": ("run", "running", "course", "courir"),
    "attack": ("attack", "attaque", "attaquer"), "jump": ("jump", "saut", "sauter", "fall", "chute"),
    "death": ("death", "die", "dies", "mort", "mourir", "meurt"), "idle": ("idle", "repos", "attente", "rest"),
    "hurt": ("hurt", "blesse", "blessé", "degat", "dégât", "hit"), "swim": ("swim", "nage", "nager"),
}
MAX_CLIP_FRAMES = 300
MORE_CLIPS = []  # functions of a scene that give more: what it is called in the game -> an action (combat.py)
CLIPS = {}  # of the last bake: what a creature does -> [first baked frame, how many]


def clip_of(name):
    import re
    words = set(re.split(r"[^a-zàâçéèêëîïôûùüÿ]+", name.lower()))
    for kind, names in CLIP_NAMES.items():
        if words & set(names):
            return kind
    return None


def _marked(scene, frames):
    """Markers of the timeline named after what a creature does: from each to the next, a part of the timeline."""
    found = {}
    markers = sorted(scene.timeline_markers, key=lambda m: m.frame)
    for i, marker in enumerate(markers):
        kind = clip_of(marker.name)
        if kind is None or kind in found:
            continue
        end = markers[i + 1].frame - 1 if i + 1 < len(markers) else scene.frame_end
        indices = [k for k, f in enumerate(frames) if marker.frame <= f <= end]
        if len(indices) >= 1:
            found[kind] = [indices[0], len(indices)]
    return found


def clip_actions(scene):
    """Actions named after what a creature does, which no marker already gives."""
    marked = {clip_of(m.name) for m in scene.timeline_markers}
    found = {}
    for action in bpy.data.actions:
        kind = clip_of(action.name)
        if kind is not None and kind not in marked and kind not in found and any(slot.target_id_type == 'OBJECT' for slot in action.slots):
            found[kind] = action
    for more in MORE_CLIPS:
        found.update(more(scene))
    return found


def _wearers(scene, action):
    """The objects an action is for: those whose own action has a slot of the same name; else the armature, alone."""
    slots = [slot for slot in action.slots if slot.target_id_type == 'OBJECT']
    chosen = []
    for obj in scene.objects:
        data = obj.animation_data
        current = data.action_slot.identifier if data is not None and data.action_slot is not None else "OB" + obj.name
        slot = next((s for s in slots if s.identifier == current), None)
        if slot is not None:
            chosen.append((obj, slot))
    if not chosen:
        armatures = [obj for obj in scene.objects if obj.type == 'ARMATURE']
        if len(armatures) >= 1 and len(slots) >= 1:
            chosen.append((armatures[0], slots[0]))
    return chosen


def _evaluate_clips(scene, view_layer, step, tracks, shapes, total):
    """Each action played on its objects, after the timeline: frames of their own, that the game plays when the creature does so."""
    for kind, action in clip_actions(scene).items():
        wearers = _wearers(scene, action)
        if not wearers:
            continue
        saved = []
        for obj, slot in wearers:
            data = obj.animation_data or obj.animation_data_create()
            saved.append((data, data.action, data.action_slot))
            data.action = action
            data.action_slot = slot
        try:
            first, last = (int(round(v)) for v in action.frame_range)
            frames = list(range(first, last + 1, step))[:MAX_CLIP_FRAMES] or [first]
            more_tracks, more_shapes = _evaluate(scene, view_layer, frames, water.Samples(scene), clip=True)
        finally:
            for data, before, slot in saved:
                data.action = before
                if before is not None:
                    data.action_slot = slot
        for key, matrices in more_tracks.items():
            track = tracks.setdefault(key, {})
            for index, matrix in matrices.items():
                track[total + index] = matrix
        for key, positions in more_shapes.items():
            known = shapes.setdefault(key, [None] * total)
            known.extend([None] * (total - len(known)))
            known.extend(positions)
        CLIPS[kind] = [total, len(frames)]
        total += len(frames)
    return total


# Others that need something at each baked frame: objects with begin(scene, frames, fps), add(scene, depsgraph, index,
# frame) and end(scene). The Sun lamp (ambiance.py), cameras of cutscenes and actions of creatures (gameplay.py).
SAMPLERS = []


def frame_step(scene):
    """One frame out of how many is baked."""
    return max(1, -(-(scene.frame_end - scene.frame_start + 1) // MAX_FRAMES))


def _evaluate(scene, view_layer, frames, samples, clip=False, changing=None):
    current, subframe = scene.frame_current, scene.frame_subframe
    tracks = {}  # key -> {frame index: matrix}
    shapes = {}  # mesh key -> [positions or None per frame]
    size, too_big = 0, False
    if not clip:
        SHAPES_EVERY[0] = 1
    every = SHAPES_EVERY[0]  # a long animation keeps the shapes of fewer frames, rather than none
    manager = bpy.data.window_managers[0]
    manager.progress_begin(0, len(frames))
    with sync.suspended():
        try:
            for index, frame in enumerate(frames):
                scene.frame_set(frame)
                manager.progress_update(index)
                depsgraph = view_layer.depsgraph
                samples.add(depsgraph, frame)
                for sampler in SAMPLERS if not clip else ():
                    sampler.add(scene, depsgraph, index, frame)
                seen = set()
                frame_bytes = 0
                for key, mesh_key, obj, matrix in sync.instances(depsgraph):
                    tracks.setdefault(key, {})[index] = np.array(matrix, dtype="<f4")
                    if too_big or mesh_key in seen or mesh_key.endswith(("#hair", "#volume")) or changing and mesh_key in changing or not _may_deform(obj) or index % every:
                        continue
                    seen.add(mesh_key)
                    positions = extract.vertex_positions(obj, depsgraph, mesh_key)
                    if positions is None:
                        continue
                    if changing is not None:
                        before = next((p for p in shapes.get(mesh_key, ()) if p is not None), None)
                        if before is not None and len(before) != len(positions):
                            size -= sum(p.nbytes // 2 for p in shapes.pop(mesh_key) if p is not None)
                            changing.add(mesh_key)
                            continue
                    size += positions.nbytes // 2
                    frame_bytes += positions.nbytes // 2
                    if size > MAX_BYTES:
                        link.send({"type": "notice", "level": "warning", "key": "bake_too_big"})
                        shapes.clear()
                        too_big = True
                        continue
                    shapes.setdefault(mesh_key, [None] * len(frames))[index] = positions
                if index == 0 and frame_bytes and not clip:
                    every = max(1, -(-len(frames) * frame_bytes // MAX_BYTES))
                    SHAPES_EVERY[0] = every
        finally:
            scene.frame_set(current, subframe=subframe)
            manager.progress_end()
    return tracks, shapes


def forget():
    """Minecraft forgot everything (a reset): the next bake starts afresh."""
    global _baked_revision
    _baked_revision = None
    from . import physics
    physics.forget()


def _page(obj, depsgraph):
    """A whole mesh, squeezed (see Book.java): (what is said of it, its bytes, the materials it wears)."""
    arrays = extract.mesh_arrays(obj, depsgraph)
    if arrays is None:
        return {"unique": 0, "corners": 0, "ranges": [], "min": [0, 0, 0], "extent": [1, 1, 1]}, zlib.compress(b"", 1), []
    ranges, vertices, _index, _count = arrays
    corners = np.frombuffer(vertices, dtype=extract.VERTEX)

    def squeezed(values):
        low = values.min(axis=0)
        extent = np.maximum(values.max(axis=0) - low, 1e-6)
        return low, extent, np.rint((values - low) / extent * 65535.0).astype("<u2")
    low, extent, co = squeezed(corners["co"])
    no = corners["no"].copy()
    columns = [co, no.view("<u2").reshape(-1, 2)]
    info = {"corners": len(corners), "ranges": ranges, "min": low.tolist(), "extent": extent.tolist()}
    if corners["uv"].any():
        uv_low, uv_extent, uv = squeezed(np.nan_to_num(corners["uv"]))
        info["uv"] = uv_low.tolist() + uv_extent.tolist()
        columns.append(uv)
    if (corners["col"] != 255).any():
        info["colored"] = True
        columns.append(corners["col"].copy().view("<u2").reshape(-1, 2))
    table = np.ascontiguousarray(np.concatenate(columns, axis=1))
    rows = table.view(np.dtype((np.void, table.shape[1] * 2))).reshape(-1)
    _kept, first, where = np.unique(rows, return_index=True, return_inverse=True)
    order = np.argsort(first, kind="stable")   # in the order they come: it squeezes better
    rank = np.empty(len(order), dtype=np.int64)
    rank[order] = np.arange(len(order))
    first, where = first[order], rank[where.reshape(-1)]
    info["unique"] = len(first)
    data = b"".join(np.ascontiguousarray(c[first]).tobytes() for c in columns) + where.astype("<u2" if len(first) < 65536 else "<u4").tobytes()
    return info, zlib.compress(data, 1), [r[0] for r in ranges]


def _books(scene, view_layer, frames, changing, blobs):
    """The meshes whose number of vertices changes (fluids, fractures, nodes that add and remove): the whole of them at each
    frame, like the pages of a flipbook; at fewer frames when that is too much. Adds their bytes to blobs."""
    if not changing:
        return []
    made = {key: {} for key in changing}   # mesh key -> {frame index: page}
    current, subframe = scene.frame_current, scene.frame_subframe
    size, every = 0, 1
    with sync.suspended():
        try:
            for index, frame in enumerate(frames):
                if index % every:
                    continue
                scene.frame_set(frame)
                depsgraph = view_layer.depsgraph
                seen = set()
                for _key, mesh_key, obj, _matrix in sync.instances(depsgraph):
                    if mesh_key not in changing or mesh_key in seen:
                        continue
                    seen.add(mesh_key)
                    page = _page(obj, depsgraph)
                    size += len(page[1])
                    made[mesh_key][index] = page
                    for name in page[2]:
                        if name and name not in sync.state.materials:
                            sync._send_material(name)
                while size > MAX_PAGES and every < len(frames):
                    every *= 2
                    for pages in made.values():
                        for gone in [i for i in pages if i % every]:
                            size -= len(pages.pop(gone)[1])
        finally:
            scene.frame_set(current, subframe=subframe)
    offset, books = sum(len(b) for b in blobs), []
    for mesh_key, pages in made.items():
        said = []
        for index, (info, data, _names) in sorted(pages.items()):
            said.append(dict(info, at=index, offset=offset, size=len(data)))
            blobs.append(data)
            offset += len(data)
        if said:
            books.append({"id": mesh_key, "pages": said})
    return books


def _pack_tracks(tracks, count):
    names, blobs = [], []
    for key, matrices in tracks.items():
        data = np.zeros((count, 4, 4), dtype="<f4")  # a missing frame is a null matrix: nothing is drawn
        for index, matrix in matrices.items():
            data[index] = matrix
        if len(matrices) == count and np.allclose(data, data[0], atol=1e-6):
            continue  # it does not move
        names.append(key)
        blobs.append(data.tobytes())
    return names, blobs


SHAPES_EVERY = [1]  # of the last bake


def _pack_shapes(shapes, count, blobs):
    meshes = []
    every = SHAPES_EVERY[0]
    for mesh_key, positions in shapes.items():
        positions = positions[::every]
        count_kept = len(positions)
        known = [p for p in positions if p is not None]
        if not known:
            continue
        vertices = len(known[0])
        if vertices == 0:
            continue
        if any(len(p) != vertices for p in known):
            # the topology changes with time: in Minecraft it keeps the shape of the saved frame
            link.send({"type": "notice", "level": "info", "key": "bake_topology", "name": mesh_key})
            continue
        data = np.empty((count_kept, vertices, 3), dtype=np.float32)
        last = known[0]
        for index, p in enumerate(positions):
            last = p if p is not None else last
            data[index] = last
        if np.allclose(data, data[0], atol=1e-5):
            continue  # it does not deform
        low = data.min(axis=(0, 1))
        extent = np.maximum(data.max(axis=(0, 1)) - low, 1e-6)
        meshes.append({"id": mesh_key, "vertices": vertices, "frames": count_kept, "every": every,
                       "min": [float(v) for v in low], "size": [float(v) for v in extent]})
        blobs.append(np.rint((data - low) / extent * 65535.0).astype("<u2").tobytes())
    return meshes
