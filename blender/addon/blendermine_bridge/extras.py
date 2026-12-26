# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""What else a scene does in the game, one message of type "extra" for each kind, sent again only when it changes.

Minecraft keeps the last one of each kind with the scene (SceneModel.extra), saves it with it and gives it to every player.
A module adds a kind with @producer("kind"): a function of (scene, depsgraph) that returns None (nothing of this kind),
a dict, or a dict and bytes. It runs at each flush, so it keeps what takes long in a cache of its own.
"""
import hashlib
import json

from . import link

_producers = {}
_sent = {}


def producer(kind):
    def wrap(function):
        _producers[kind] = function
        return function
    return wrap


def forget():
    _sent.clear()


def send(scene, depsgraph, again):
    if again:
        _sent.clear()
    for kind, function in _producers.items():
        try:
            made = function(scene, depsgraph)
        except Exception as error:  # one broken kind must not stop the others
            import traceback
            traceback.print_exc()
            print("Blenmine: %s: %s" % (kind, error))
            continue
        if made is None:
            if _sent.pop(kind, None) is not None:
                link.send({"type": "extra", "kind": kind, "none": True})
            continue
        info, blob = made if isinstance(made, tuple) else (made, b"")
        signature = (json.dumps(info, sort_keys=True), hashlib.blake2b(blob, digest_size=16).digest() if blob else b"")
        if _sent.get(kind) == signature:
            continue
        _sent[kind] = signature
        message = dict(info)
        message["type"], message["kind"] = "extra", kind
        link.send(message, blob or b"")


# ---------------------------------------------------------------- what was dug out of imported blocks


@producer("dig")
def _dig(scene, depsgraph):
    """The middles of the imported blocks none of whose faces is left near its place, in the axes of the scene."""
    import numpy as np
    from . import world
    gone = []
    any_imported = False
    for obj in scene.objects:
        if obj.type != 'MESH' or world.CELLS not in obj.data or not obj.visible_get():
            continue  # hidden, it is not converted either: nothing is dug
        any_imported = True
        cells = np.array(obj.data[world.CELLS], dtype=np.float32).reshape(-1, 3)
        evaluated = obj.evaluated_get(depsgraph)
        mesh = evaluated.data
        attribute = mesh.attributes.get(world.CELL) if mesh is not None else None
        present = set()
        if attribute is not None and attribute.domain == 'FACE' and len(mesh.polygons):
            origin = np.empty(len(mesh.polygons) * 3, dtype=np.float32)
            attribute.data.foreach_get("vector", origin)
            middles = np.empty(len(mesh.polygons) * 3, dtype=np.float32)
            mesh.polygons.foreach_get("center", middles)
            matrix = np.array(evaluated.matrix_world, dtype=np.float32)
            origin, middles = origin.reshape(-1, 3), middles.reshape(-1, 3)
            placed = middles @ matrix[:3, :3].T + matrix[:3, 3]
            near = np.max(np.abs(placed - origin), axis=1) <= 0.75  # a face of a block is half a block from its middle
            present = {tuple(v) for v in np.rint(origin[near] * 2).astype(np.int64)}
        keys = np.rint(cells * 2).astype(np.int64)
        for i, key in enumerate(map(tuple, keys)):
            if key not in present:
                gone.append(cells[i])
    if not any_imported:
        return None
    data = np.array(gone, dtype="<f4").ravel().tobytes() if gone else b""
    return {"count": len(gone)}, data
