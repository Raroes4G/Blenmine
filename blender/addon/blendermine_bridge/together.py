# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Several players in one scene, each in their own Blender, each on their own objects.

The one who opened the scene first keeps it: their Blender has everything, saves it, and shows it to the world. The others
start from a copy of it. Then each Blender tells the others what its player changes, through the server of Minecraft:

- `claims`: what a player has selected is theirs; the others cannot select it, and see the name of who has it;
- `move`: places of objects, as they are dragged;
- `data`: objects whose shape, material, animation... changed, as a small .blend with all they need;
- `gone`: objects that were deleted;
- `save`: a player who is not the first asks for a save.

What comes from others is never typed here: its scripts wait for the word of the owner of the world, and drivers that run
Python are taken off."""
import os
import tempfile
import time

import bpy
from bpy.app.handlers import persistent

from . import extract, link, scripts, sync

VERSION = "blendermine_version"  # on each object that was sent: which state of it this is
MOVE_EVERY, DATA_EVERY, CLAIM_EVERY = 0.1, 0.7, 0.25
QUIET = 0.8  # seconds during which Blender may still tell of what has just come

# what a payload may bring, by the name it has in bpy.data
KINDS = ("actions", "armatures", "cameras", "curves", "fonts", "images", "lattices", "lights", "materials", "meshes", "metaballs", "node_groups", "particles",
         "sounds", "speakers", "texts", "textures", "volumes", "objects")
OF_TYPE = {'ACTION': "actions", 'ARMATURE': "armatures", 'CAMERA': "cameras", 'CURVE': "curves", 'FONT': "fonts", 'IMAGE': "images", 'LATTICE': "lattices",
           'LIGHT': "lights", 'MATERIAL': "materials", 'MESH': "meshes", 'META': "metaballs", 'NODETREE': "node_groups", 'PARTICLE': "particles", 'SOUND': "sounds",
           'SPEAKER': "speakers", 'TEXT': "texts", 'TEXTURE': "textures", 'VOLUME': "volumes", 'OBJECT': "objects"}


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


class Company:
    def __init__(self):
        self.me, self.guest, self.players = "", False, {}
        self.forget()

    def forget(self):
        """Another file."""
        self.names = None          # of the objects, as the others know them
        self.places = {}           # name -> its place, as the others know it
        self.moved, self.changed = set(), set()
        self.fresh = {}            # kind -> names of what changed
        self.claims = {}           # player -> set of names
        self.mine = None
        self.quiet = {}            # name of an object -> until when
        self.remote = {}           # name -> (message, bytes) of the last payload of others that has it
        self.remote_places = {}    # name -> row
        self.waiting = []          # came while a tool was running
        self.last_move = self.last_data = self.last_claim = 0.0
        self.count = 0


company = Company()


def active():
    return len(company.players) > 1


def guest():
    """This Blender is not the one that saves."""
    return company.guest


def _post(op, blob=b"", **values):
    link.send({"type": "together", "op": op, **values}, blob)


def _scene():
    return extract.scene_of_window()


def _ours(scene):
    return {obj.name: obj for obj in scene.objects if not sync.of_world(obj) and obj.library is None}


def _busy():
    """A tool is running (a drag, a render...): its data must not be changed under it."""
    if bpy.app.is_job_running('RENDER'):
        return True
    return any(len(window.modal_operators) > 0 for window in bpy.data.window_managers[0].windows) if hasattr(bpy.types.Window, "modal_operators") else False


# ---------------------------------------------------------------- places


def _place(obj):
    rotation = {'QUATERNION': obj.rotation_quaternion, 'AXIS_ANGLE': obj.rotation_axis_angle}.get(obj.rotation_mode, obj.rotation_euler)
    return [obj.name, [round(v, 6) for v in obj.location], obj.rotation_mode, [round(v, 6) for v in rotation], [round(v, 6) for v in obj.scale]]


def _put(obj, row):
    _name, location, mode, rotation, scale = row
    if obj.rotation_mode != mode:
        obj.rotation_mode = mode
    obj.location, obj.scale = location, scale
    if mode == 'QUATERNION':
        obj.rotation_quaternion = rotation
    elif mode == 'AXIS_ANGLE':
        obj.rotation_axis_angle = rotation
    else:
        obj.rotation_euler = rotation


# ---------------------------------------------------------------- what changes here


def _users(block, depth=0):
    """The objects that use a data-block, through what is between."""
    found = set()
    for users in bpy.data.user_map(subset={block}).values():
        for user in users:
            if isinstance(user, bpy.types.Object):
                found.add(user.name)
            elif depth < 4 and not isinstance(user, (bpy.types.Scene, bpy.types.Collection, bpy.types.WindowManager, bpy.types.Screen, bpy.types.WorkSpace)):
                found |= _users(user, depth + 1)
    return found


@persistent
def _updated(scene, depsgraph):
    if not active() or sync.state.suspended or depsgraph.mode != 'VIEWPORT':
        return
    now = time.perf_counter()
    for update in depsgraph.updates:
        block = update.id.original
        if isinstance(block, bpy.types.Object):
            if sync.of_world(block) or company.quiet.get(block.name, 0) > now:
                continue
            if update.is_updated_geometry:
                company.changed.add(block.name)
            if update.is_updated_transform:
                company.moved.add(block.name)
            continue
        kind = OF_TYPE.get(getattr(block, "id_type", ""))
        if kind is None or block.is_embedded_data:
            if block.is_embedded_data and isinstance(block, bpy.types.NodeTree):  # the nodes of a material
                owner = next((m for m in bpy.data.materials if m.node_tree == block), None)
                if owner is None:
                    continue
                block, kind = owner, "materials"
            else:
                continue
        users = {name for name in _users(block) if company.quiet.get(name, 0) <= now}
        if users:
            company.fresh.setdefault(kind, set()).add(block.name)
            company.changed |= users


def _claimed(name):
    """Who has it, other than us; or None."""
    return next((player for player, names in company.claims.items() if player != company.me and player in company.players and name in names), None)


def _claim(scene, view_layer):
    mine = sorted(obj.name for obj in view_layer.objects if obj.select_get(view_layer=view_layer) and not sync.of_world(obj))
    kept = []
    for name in mine:
        other = _claimed(name)
        if other is None:
            kept.append(name)
            continue
        obj = bpy.data.objects.get(name)
        if obj is not None and obj.mode == 'OBJECT':
            obj.select_set(False, view_layer=view_layer)
            if view_layer.objects.active == obj:
                view_layer.objects.active = None
            _say(tr("%s a déjà cet objet : %s", "%s has this object already: %s") % (company.players.get(other, "?"), name))
    if kept != company.mine:
        company.mine = kept
        _post("claims", names=kept)


def _say(text):
    for window in bpy.data.window_managers[0].windows:
        window.workspace.status_text_set(text)
    if not bpy.app.timers.is_registered(_unsay):
        bpy.app.timers.register(_unsay, first_interval=4.0)


def _unsay():
    for window in bpy.data.window_managers[0].windows:
        window.workspace.status_text_set(None)


def _temporary():
    return os.path.join(tempfile.gettempdir(), "blendermine_together_%d.blend" % os.getpid())


def _send_moves(objects):
    rows = []
    for name in list(company.moved):
        obj = objects.get(name)
        if obj is None or _claimed(name):
            continue
        row = _place(obj)
        if company.places.get(name) != row:
            company.places[name] = row
            rows.append(row)
    company.moved.clear()
    if rows:
        _post("move", rows=rows)


def _send_data(scene, objects):
    names = sorted(name for name in company.changed if name in objects and not _claimed(name))
    fresh, company.fresh, company.changed = company.fresh, {}, set()
    if not names:
        return
    company.count += 1
    version = "%s:%d" % (company.me[:8], company.count)
    blocks, collections = set(), {}
    for name in names:
        obj = objects[name]
        if obj.mode == 'EDIT':
            obj.update_from_editmode()
        obj[VERSION] = version
        company.quiet[name] = time.perf_counter() + 0.2  # that very mark
        blocks.add(obj)
        collections[name] = [c.name for c in obj.users_collection if c != scene.collection]
        if obj.data is not None:
            kind = OF_TYPE.get(obj.data.id_type)
            if kind is not None:
                fresh.setdefault(kind, set()).add(obj.data.name)
        company.places[name] = _place(obj)
        company.remote.pop(name, None)
        company.remote_places.pop(name, None)
    path = _temporary()
    try:
        bpy.data.libraries.write(path, blocks, compress=True)
        with open(path, "rb") as file:
            data = file.read()
    finally:
        if os.path.exists(path):
            os.remove(path)
    if len(data) > 200 << 20:
        _say(tr("Trop lourd pour être envoyé aux autres : ", "Too heavy to be sent to the others: ") + ", ".join(names[:3]))
        return
    fresh["objects"] = set(names)
    _post("data", data, names=names, version=version, fresh={kind: sorted(values) for kind, values in fresh.items()}, collections=collections)


def _tick():
    try:
        if active() and link.connected() and not sync.state.suspended:
            _work()
    except Exception:
        import traceback
        traceback.print_exc()
    return 0.05


def _work():
    scene, view_layer = _scene()
    if scene is None:
        return
    now = time.perf_counter()
    objects = _ours(scene)
    if company.names is None:
        company.names = set(objects)
        company.places = {name: _place(obj) for name, obj in objects.items()}
        company.moved.clear()
        company.changed.clear()
        company.fresh.clear()
    if now - company.last_claim > CLAIM_EVERY:
        company.last_claim = now
        _claim(scene, view_layer)
    if now - company.last_move > MOVE_EVERY:  # even while dragging: that is what one wants to see
        company.last_move = now
        _send_moves(objects)
    if _busy():
        return
    if company.waiting:
        waiting, company.waiting = company.waiting, []
        for message, blob in waiting:
            _apply(message, blob)
        return
    names = set(objects)
    company.changed |= names - company.names
    gone = [name for name in company.names - names if not _claimed(name)]
    company.names = names
    if gone:
        for name in gone:
            company.places.pop(name, None)
            company.remote.pop(name, None)
            company.remote_places.pop(name, None)
        _post("gone", names=sorted(gone))
    if company.changed and now - company.last_data > DATA_EVERY:
        company.last_data = now
        _send_data(scene, objects)


# ---------------------------------------------------------------- what comes from the others


@link.on("together")
def _received(message, blob):
    op = message["op"]
    if op == "claims":
        company.claims[message["from"]] = set(message["names"])
        # both at the same moment: the first in the alphabet has it
        if company.mine and message["from"] < company.me:
            company.mine = None
        _redraw()
    elif op == "save":
        if not company.guest:
            from . import project
            project.save_for_minecraft(reason="menu")
    elif _busy():
        if op != "move":
            company.waiting.append((message, blob))
    else:
        _apply(message, blob)


def _apply(message, blob):
    op = message["op"]
    if op == "move":
        for row in message["rows"]:
            company.remote_places[row[0]] = row
            _move(row)
    elif op == "gone":
        for name in message["names"]:
            obj = bpy.data.objects.get(name)
            company.remote.pop(name, None)
            if obj is not None and name not in (company.mine or ()):
                bpy.data.objects.remove(obj, do_unlink=True)
                if company.names is not None:
                    company.names.discard(name)
    elif op == "data":
        _bring(message, blob)
        for name in message["names"]:
            company.remote[name] = (message, blob)
            company.remote_places.pop(name, None)


def _move(row):
    obj = bpy.data.objects.get(row[0])
    if obj is None or row[0] in (company.mine or ()) or _place(obj) == row:
        return
    _put(obj, row)
    company.places[row[0]] = _place(obj)


def _harmless(block):
    """A driver may run Python as soon as it is evaluated: from someone else, only plain expressions stay."""
    data = getattr(block, "animation_data", None)
    for driver in list(data.drivers) if data is not None else ():
        if driver.driver.type == 'SCRIPTED' and not driver.driver.is_simple_expression:
            data.drivers.remove(driver)


def _bring(message, blob):
    path = _temporary() + ".in.blend"
    with open(path, "wb") as file:
        file.write(blob)
    scene, view_layer = _scene()
    before, names = {}, {}
    try:
        with bpy.data.libraries.load(path, link=False) as (source, target):
            for kind in KINDS:
                found = list(getattr(source, kind, ()))
                if found:
                    names[kind] = found
                    before[kind] = {name: getattr(bpy.data, kind).get(name) for name in found}
                    setattr(target, kind, list(found))
        brought = {kind: list(getattr(target, kind)) for kind in names}
    finally:
        os.remove(path)
    until = time.perf_counter() + QUIET
    fresh = {kind: set(values) for kind, values in message["fresh"].items()}
    mine = set(company.mine or ())
    for kind, blocks in brought.items():
        group = getattr(bpy.data, kind)
        for name, new in zip(names[kind], blocks):
            if new is None:
                continue
            _harmless(new)
            if kind == "materials" and new.node_tree is not None:
                _harmless(new.node_tree)
            if kind == "texts":
                scripts._first_seen[name] = scripts.digest(new.as_string())  # it was not typed here
            old = before[kind][name]
            wins = name in fresh.get(kind, ()) and not (kind == "objects" and name in mine)
            if old is None:
                new.name = name
                if kind == "objects":
                    _link(new, message.get("collections", {}).get(name, ()), scene)
            elif wins:
                old.user_remap(new)
                group.remove(old)
                new.name = name
                if kind == "objects" and not new.users_collection:
                    _link(new, message.get("collections", {}).get(name, ()), scene)
            else:  # it only came along: ours stays
                new.user_remap(old)
                group.remove(new)
    for name in message["names"]:
        obj = bpy.data.objects.get(name)
        if obj is None:
            continue
        company.quiet[name] = until
        company.places[name] = _place(obj)
        if company.names is not None:
            company.names.add(name)
        if obj.rigid_body is not None and scene.rigidbody_world is not None and scene.rigidbody_world.collection is not None \
                and scene.rigidbody_world.collection.objects.get(name) is None:
            scene.rigidbody_world.collection.objects.link(obj)
    # what shares its data has been told of too
    for name in {user for kind, blocks in brought.items() if kind != "objects" for block_name in fresh.get(kind, ())
                 for block in [getattr(bpy.data, kind).get(block_name)] if block is not None for user in _users(block)}:
        company.quiet[name] = until
    sync.state.all_meshes = sync.state.dirty_shading = sync.state.dirty = True
    sync.state.revision += 1


def _link(obj, collections, scene):
    linked = False
    for name in collections:
        collection = bpy.data.collections.get(name)
        if collection is None:
            collection = bpy.data.collections.new(name)
            scene.collection.children.link(collection)
        if collection.objects.get(obj.name) is None:
            collection.objects.link(obj)
        linked = True
    if not linked and scene.collection.objects.get(obj.name) is None:
        scene.collection.objects.link(obj)


@persistent
def _undone(*_):
    """An undo goes back over what the others did meanwhile: that comes again. What it did to ours goes to them."""
    if not active() or company.names is None:
        return
    bpy.app.timers.register(_after_undo, first_interval=0.05)


def _after_undo():
    scene, _view_layer = _scene()
    if scene is None or not active():
        return
    objects = _ours(scene)
    mine = set(company.mine or ())
    again = []
    for name, (message, blob) in company.remote.items():
        obj = objects.get(name)
        if name not in mine and (obj is None or obj.get(VERSION) != message["version"]) and all(message is not other for other, _ in again):
            again.append((message, blob))
    for message, blob in again:
        _bring(message, blob)
    for row in list(company.remote_places.values()):
        _move(row)
    theirs = set(company.remote) | set(company.remote_places)
    for name, obj in _ours(scene).items():
        if name in theirs:
            continue
        if company.places.get(name) != _place(obj):
            company.moved.add(name)
        if name in mine:
            company.changed.add(name)


# ---------------------------------------------------------------- who is there


@link.on("mc_company")
def _company(message, _blob):
    was = active()
    promoted = company.guest and not message["guest"]
    company.me, company.guest = message["me"], message["guest"]
    company.players = {one["id"]: one["name"] for one in message["players"]}
    company.claims = {player: names for player, names in company.claims.items() if player in company.players}
    company.mine = None  # said again: someone may be new
    if not was and active():
        company.names = None
    if promoted:  # the first one left: this Blender has the scene now, and what it has is not saved yet
        sync.resync()
    _redraw()


@link.on("share_blend")
def _share_blend(message, _blob):
    """Someone joins: they start from the scene as it is now, saved or not."""
    from . import project
    path = os.path.join(tempfile.gettempdir(), "blendermine_join_%d.blend" % os.getpid())
    error = ""
    project._own_save = True
    try:
        with project.window_context(), project._without_preview():
            for obj in bpy.data.objects:
                if obj.mode == 'EDIT':
                    obj.update_from_editmode()
            bpy.ops.wm.save_as_mainfile(filepath=path, check_existing=False, compress=True, copy=True)
    except RuntimeError as problem:
        error = str(problem)
    finally:
        project._own_save = False
    link.send({"type": "shared_blend", "for": message["for"], "path": "" if error else path})


def ask_save():
    """From a player who is not the first: the first saves for all."""
    _post("save")


@persistent
def _loaded(*_):
    company.forget()


# ---------------------------------------------------------------- on the screen


def _redraw():
    for window in bpy.data.window_managers[0].windows:
        for area in window.screen.areas:
            if area.type in {'VIEW_3D', 'TOPBAR'}:
                area.tag_redraw()


_COLORS = ((0.95, 0.45, 0.2), (0.25, 0.75, 0.95), (0.55, 0.9, 0.35), (0.9, 0.4, 0.85), (0.98, 0.85, 0.25))


def _color(player):
    return _COLORS[sorted(company.players).index(player) % len(_COLORS)] if player in company.players else (1, 1, 1)


def _names():
    """The name of who has it, over each object of the others."""
    if not active():
        return
    import blf
    from bpy_extras.view3d_utils import location_3d_to_region_2d
    context = bpy.context
    region, view = context.region, context.region_data
    if region is None or view is None:
        return
    size = 12 * context.preferences.system.ui_scale
    for player, names in company.claims.items():
        if player == company.me or player not in company.players:
            continue
        for name in list(names)[:50]:
            obj = bpy.data.objects.get(name)
            if obj is None:
                continue
            at = location_3d_to_region_2d(region, view, obj.matrix_world.translation)
            if at is None:
                continue
            blf.size(0, size)
            blf.enable(0, blf.SHADOW)
            blf.shadow(0, 3, 0.0, 0.0, 0.0, 1.0)
            blf.color(0, *_color(player), 1.0)
            blf.position(0, at.x + 8, at.y + 8, 0)
            blf.draw(0, "● " + company.players[player])
            blf.disable(0, blf.SHADOW)


def _top_bar(self, context):
    if context.region.alignment == 'RIGHT' and active():
        others = ", ".join(name for player, name in company.players.items() if player != company.me)
        self.layout.label(text=tr("Avec ", "With ") + others, icon='COMMUNITY')


_handle = None


def register():
    global _handle
    bpy.app.handlers.depsgraph_update_post.append(_updated)
    bpy.app.handlers.undo_post.append(_undone)
    bpy.app.handlers.redo_post.append(_undone)
    bpy.app.handlers.load_post.append(_loaded)
    bpy.app.timers.register(_tick, first_interval=0.5, persistent=True)
    bpy.types.TOPBAR_HT_upper_bar.prepend(_top_bar)
    _handle = bpy.types.SpaceView3D.draw_handler_add(_names, (), 'WINDOW', 'POST_PIXEL')


def unregister():
    bpy.types.SpaceView3D.draw_handler_remove(_handle, 'WINDOW')
    bpy.types.TOPBAR_HT_upper_bar.remove(_top_bar)
    if bpy.app.timers.is_registered(_tick):
        bpy.app.timers.unregister(_tick)
    for group, handler in ((bpy.app.handlers.depsgraph_update_post, _updated), (bpy.app.handlers.undo_post, _undone), (bpy.app.handlers.redo_post, _undone),
                           (bpy.app.handlers.load_post, _loaded)):
        if handler in group:
            group.remove(handler)
