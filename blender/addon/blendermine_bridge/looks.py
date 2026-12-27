# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""What a material looks like, read from its nodes for the game to draw it by itself, live: colour, opacity, roughness,
metal, ambient occlusion, relief, glow, glass, coat, sheen.

A number goes as a number: a slider that moves is seen at once. Images, and what plain nodes do to them (channels, curves,
mixes, inversions...), are worked out here in a moment, at their own size. The rest (noise, bricks, a colour that depends on
the shape...) only Blender can work out: it is painted in images by textures.py, a moment later."""
import math

import bpy
import numpy as np

from . import extract

SEPARATOR = "\x1f"
MAX_TEXTURE = 2048
KINDS = ("color", "surface", "relief", "glow")
FILM = 2000.0   # the thickest film, in nanometres: 1 in the alpha of the image of the surface
_LUMINANCE = np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)

# raised when the pixels of an image change: what was made of them is made again
versions = {}


def touch(name):
    versions[name] = versions.get(name, 0) + 1


_sizes = {}


def size_of(image):
    """Its width and height. Blender reads the whole file to say so: once is enough for one that nobody paints on."""
    if image.source != 'FILE' or image.is_dirty:
        return tuple(image.size)
    key = (versions.get(image.name_full, 0), getattr(image, "session_uid", 0), image.filepath)
    known = _sizes.get(image.name_full)
    if known is None or known[0] != key or known[1][0] == 0:
        known = _sizes[image.name_full] = (key, tuple(image.size))
    return known[1]


class Painted(Exception):
    """Only Blender can work this out: it is to be painted."""


def feed(socket, path=(), groups=True):
    """What gives a socket its value, as Blender works it out: past reroutes and into groups, and past the nodes and links that
    are switched off (M), which let one input through or nothing at all.

    Returns (node, its output, path, kinds), or (None, the socket whose own value counts, path, kinds). A path is the group nodes one is in;
    the kinds are those of the sockets on the way, the one asked for first."""
    kinds = [socket.type]
    asked = (socket, path, 1)   # the last one with a value of its own, if what feeds it leads nowhere
    loose = False
    for _step in range(2000):
        link = next((l for l in socket.links if l.is_valid and not l.is_muted), None) if socket.is_linked else None
        if link is None:
            if loose:
                socket, path, count = asked
                return None, socket, path, kinds[:count]
            return None, socket, path, kinds
        node, out = link.from_node, link.from_socket
        kinds.append(out.type)
        if node.type == 'REROUTE':
            socket, loose = node.inputs[0], True
        elif node.mute:
            socket = next((l.from_socket for l in node.internal_links if l.to_socket == out), None)
            if socket is None:
                socket, path, count = asked
                return None, socket, path, kinds[:count]
            loose = True
        elif groups and node.type == 'GROUP' and node.node_tree is not None and len(path) < 16:
            end = next((n for n in node.node_tree.nodes if n.type == 'GROUP_OUTPUT' and n.is_active_output), None)
            inner = next((s for s in end.inputs if s.identifier == out.identifier), None) if end is not None else None
            if inner is None:
                return node, out, path, kinds
            socket, path, loose = inner, path + (node,), False
        elif groups and node.type == 'GROUP_INPUT' and path:
            outer = next((s for s in path[-1].inputs if s.identifier == out.identifier), None)
            if outer is None:
                return node, out, path, kinds
            socket, path, loose = outer, path[:-1], False
        else:
            return node, out, path, kinds
        kinds.append(socket.type)
        if not loose:
            asked = (socket, path, len(kinds))
    return None, asked[0], asked[1], kinds[:asked[2]]


class Pin:
    """An input of a shader, that may be in a group."""
    __slots__ = ("socket", "path")

    def __init__(self, socket, path=()):
        self.socket, self.path = socket, path

    @property
    def type(self):
        return self.socket.type

    @property
    def is_linked(self):
        """Whether a node gives its value; a plugged node that is switched off does not."""
        return feed(self.socket, self.path)[0] is not None

    @property
    def default_value(self):
        """Its value if no node gives it; of the kind of this socket."""
        node, found, _path, kinds = feed(self.socket, self.path)
        value = (found if node is None else self.socket).default_value
        many = hasattr(self.socket.default_value, "__len__")
        if many and not hasattr(value, "__len__"):
            return [float(value)] * 3 + [1.0] * (len(self.socket.default_value) - 3)
        if not many and hasattr(value, "__len__"):
            return _convert(_constant(list(value)[:3]), kinds[-1], self.type).numbers()[0]
        return value


class Shader:
    """A shader node and the groups it is in."""
    __slots__ = ("node", "path", "type")

    def __init__(self, node, path=()):
        self.node, self.path, self.type = node, path, node.type

    def get(self, *names):
        """The first of these inputs that it has."""
        found = next((self.node.inputs[n] for n in names if n in self.node.inputs), None)
        return None if found is None else Pin(found, self.path)


class Value:
    """A number, a vector or a colour, for each pixel or for all of them. The last axis has 1 or 3 of them."""
    __slots__ = ("key", "images", "make")

    def __init__(self, key, make, images=()):
        self.key, self.make, self.images = key, make, images

    @property
    def constant(self):
        return not self.images

    def numbers(self):
        """Of a constant."""
        return [float(v) for v in np.asarray(self.make(None), dtype=np.float32).reshape(-1)]


def _constant(value):
    data = np.asarray(value, dtype=np.float32).reshape(-1)
    return Value(repr([round(float(v), 6) for v in data]), lambda _pixels: data)


def _apply(name, function, *values):
    """A function of other values; worked out at once if none of them changes over the surface."""
    images = tuple(dict.fromkeys(i for v in values for i in v.images))
    made = Value("%s(%s)" % (name, ",".join(v.key for v in values)), lambda pixels: function(*(v.make(pixels) for v in values)), images)
    return made if images else _constant(function(*(v.make(None) for v in values)))


def _convert(value, source, target):
    """Between the sockets of Blender: a colour as a number is how bright it is."""
    many = {'RGBA', 'VECTOR', 'ROTATION'}
    if source in many and target not in many:
        if source == 'RGBA':
            return _apply("grey", lambda c: (c * _LUMINANCE).sum(-1, keepdims=True), value)
        return _apply("mean", lambda c: c.mean(-1, keepdims=True), value)
    if source not in many and target in many:
        return _apply("all", lambda c: np.repeat(c, 3, axis=-1), value)
    return value


def _to_linear(c):
    return np.where(c <= 0.04045, c / 12.92, np.power(np.maximum(c + 0.055, 0.0) / 1.055, 2.4))


_FROM_SRGB = _to_linear(np.arange(256, dtype=np.float32) / 255.0).astype(np.float32)


def pixels_of(image):
    """Its numbers as they are in the file, the bottom row first, reduced to what goes to the game."""
    width, height = image.size
    if width == 0 or height == 0:
        raise Painted("empty image")
    data = np.empty(width * height * 4, dtype=np.float32)
    image.pixels.foreach_get(data)
    data = data.reshape(height, width, 4)
    step = max(1, -(-max(width, height) // MAX_TEXTURE))
    if step > 1:
        data = data[: height - height % step, : width - width % step]
        data = data.reshape(height // step, step, width // step, step, 4).mean(axis=(1, 3))
    return data


class _Pixels:
    """The images of one material, all at the same size."""
    def __init__(self, names, limit=None):
        self._data = {name: pixels_of(bpy.data.images[name]) for name in names}
        self.height = max(d.shape[0] for d in self._data.values())
        self.width = max(d.shape[1] for d in self._data.values())
        if limit is not None:
            self.height, self.width = min(self.height, limit), min(self.width, limit)

    def get(self, name):
        data = self._data[name]
        h, w = data.shape[:2]
        if (h, w) == (self.height, self.width):
            return data
        rows, columns = (np.arange(self.height) * h) // self.height, (np.arange(self.width) * w) // self.width
        data = self._data[name] = data[rows][:, columns]
        return data


def _clamp(v):
    return np.clip(v, 0.0, 1.0)


def _safe_divide(a, b):
    return np.where(np.abs(b) > 1e-12, a / np.where(np.abs(b) > 1e-12, b, 1.0), 0.0)


_MATH = {
    'ADD': lambda a, b, c: a + b, 'SUBTRACT': lambda a, b, c: a - b, 'MULTIPLY': lambda a, b, c: a * b, 'DIVIDE': lambda a, b, c: _safe_divide(a, b),
    'MULTIPLY_ADD': lambda a, b, c: a * b + c, 'POWER': lambda a, b, c: np.power(np.maximum(a, 0.0), b), 'SQRT': lambda a, b, c: np.sqrt(np.maximum(a, 0.0)),
    'ABSOLUTE': lambda a, b, c: np.abs(a), 'MINIMUM': lambda a, b, c: np.minimum(a, b), 'MAXIMUM': lambda a, b, c: np.maximum(a, b),
    'LESS_THAN': lambda a, b, c: (a < b).astype(np.float32), 'GREATER_THAN': lambda a, b, c: (a > b).astype(np.float32),
    'ROUND': lambda a, b, c: np.floor(a + 0.5), 'FLOOR': lambda a, b, c: np.floor(a), 'CEIL': lambda a, b, c: np.ceil(a), 'FRACT': lambda a, b, c: a - np.floor(a),
    'SIGN': lambda a, b, c: np.sign(a), 'SINE': lambda a, b, c: np.sin(a), 'COSINE': lambda a, b, c: np.cos(a),
    'EXPONENT': lambda a, b, c: np.exp(np.minimum(a, 50.0)), 'INVERSE_SQRT': lambda a, b, c: _safe_divide(np.ones_like(a), np.sqrt(np.maximum(a, 0.0))),
}


def _overlay(a, b):
    return np.where(a < 0.5, 2.0 * a * b, 1.0 - 2.0 * (1.0 - a) * (1.0 - b))


# of the colour below (a) and the one that comes over it (b); the factor is applied after
_BLEND = {
    'MIX': lambda a, b: b, 'DARKEN': np.minimum, 'LIGHTEN': np.maximum, 'MULTIPLY': lambda a, b: a * b, 'ADD': lambda a, b: a + b,
    'SUBTRACT': lambda a, b: a - b, 'SCREEN': lambda a, b: 1.0 - (1.0 - a) * (1.0 - b), 'OVERLAY': _overlay, 'DIFFERENCE': lambda a, b: np.abs(a - b),
    'EXCLUSION': lambda a, b: a + b - 2.0 * a * b, 'DIVIDE': lambda a, b: np.where(b != 0, a / np.where(b != 0, b, 1.0), a),
    'SOFT_LIGHT': lambda a, b: (1.0 - a) * b * a + a * (1.0 - (1.0 - b) * (1.0 - a)), 'LINEAR_LIGHT': lambda a, b: a + 2.0 * b - 1.0,
}


def _table(function, count=1024):
    """A curve or a ramp, read once: node after node would be too slow."""
    return np.array([function(i / (count - 1)) for i in range(count)], dtype=np.float32)


def _still(_pixels):
    raise Painted("film")


class Reader:
    """Follows the nodes behind the sockets of one material. All its images must lie on the surface in the same way."""

    def __init__(self):
        self.place = None    # (name of the UV map, or "" for the one that is rendered; how it is moved, or None)
        self.nearest = False
        self.depth = 0

    def socket(self, socket, path=()):
        if isinstance(socket, Pin):
            socket, path = socket.socket, socket.path
        node, found, path, kinds = feed(socket, path)
        if node is None:
            if not hasattr(found, "default_value"):
                raise Painted("no value")
            value = found.default_value
            made = _constant(list(value)[:3] if found.type in {'RGBA', 'VECTOR', 'ROTATION'} else float(value))
        else:
            self.depth += 1
            if self.depth > 400:
                raise Painted("too many nodes")
            made = self.output(node, found, path)
        for target, source in zip(kinds[-2::-1], kinds[:0:-1]):
            made = _convert(made, source, target)
        return made

    def output(self, node, out, path):
        method = getattr(self, "_" + node.type.lower(), None)
        if method is None:
            raise Painted(node.type)
        return method(node, out, path)

    # ------------------------------------------------------------ where images lie

    def _placed(self, socket, path):
        """(UV map, matrix or None) from what feeds the vector of an image."""
        node, out, path, _kinds = feed(socket, path)
        if node is None:
            return "", None
        if node.type == 'UVMAP' and not node.from_instancer:
            return node.uv_map, None
        if node.type == 'TEX_COORD' and out.identifier == 'UV' and not node.from_instancer:
            return "", None
        if node.type == 'MAPPING' and node.vector_type != 'NORMAL':
            name, inner = self._placed(node.inputs["Vector"], path)
            location = self.socket(node.inputs["Location"], path) if node.vector_type != 'VECTOR' else _constant([0, 0, 0])
            rotation, scale = self.socket(node.inputs["Rotation"], path), self.socket(node.inputs["Scale"], path)
            if not (location.constant and rotation.constant and scale.constant):
                raise Painted("mapping from an image")
            (lx, ly, _), (rx, ry, rz), (sx, sy, _) = location.numbers(), rotation.numbers(), scale.numbers()
            if abs(rx) > 1e-5 or abs(ry) > 1e-5:
                raise Painted("turned in depth")
            c, s = math.cos(rz), math.sin(rz)
            if node.vector_type == 'TEXTURE':  # the other way round
                if abs(sx) < 1e-9 or abs(sy) < 1e-9:
                    raise Painted("flat mapping")
                back = np.array([[c / sx, s / sx, 0], [-s / sy, c / sy, 0], [0, 0, 1]])
                own = back @ np.array([[1, 0, -lx], [0, 1, -ly], [0, 0, 1]])
            else:
                own = np.array([[c * sx, -s * sy, lx], [s * sx, c * sy, ly], [0, 0, 1]])
            whole = own if inner is None else own @ np.array(list(inner) + [0, 0, 1]).reshape(3, 3)
            return name, tuple(round(float(v), 6) for v in whole[:2].reshape(-1))
        raise Painted("placed by " + node.type)

    # ------------------------------------------------------------ nodes

    def _rgb(self, _node, out, _path):
        return _constant(list(out.default_value)[:3])

    def _value(self, _node, out, _path):
        return _constant(float(out.default_value))

    def _light_path(self, _node, out, _path):
        return _constant(1.0 if out.identifier == 'Is Camera Ray' else 0.0)

    def _new_geometry(self, _node, out, _path):
        if out.identifier != 'Backfacing':
            raise Painted("geometry")
        return _constant(0.0)

    def _shadertorgb(self, node, out, path):
        """The light on a shader, as a colour (drawings, cartoons): as if it was in full light."""
        if out.identifier == 'Alpha':
            return _constant(1.0)
        shader = first_shader(node.inputs[0], path)
        color = color_socket(shader)
        return _constant([1.0, 1.0, 1.0]) if color is None else self.socket(color)

    def _tex_image(self, node, out, path):
        image = node.image
        if image is None:
            return _constant(1.0 if out.identifier == 'Alpha' else [0.0, 0.0, 0.0])
        if image.source not in {'FILE', 'GENERATED', 'MOVIE'} or node.projection != 'FLAT':
            raise Painted("image")
        if image.source != 'MOVIE' and size_of(image)[0] == 0:  # its file is gone: Blender shows it so
            return _constant(1.0 if out.identifier == 'Alpha' else [1.0, 0.0, 1.0])
        place = self._placed(node.inputs["Vector"], path)
        if self.place is not None and place != self.place:
            raise Painted("images placed in several ways")
        self.place = place
        name = image.name_full
        if image.source == 'MOVIE':  # only as it is: it goes to the game as a film
            return Value("film[%s]" % name, _still, (name,))
        if out.identifier == 'Alpha':
            return Value("alpha[%s]" % name, lambda pixels: pixels.get(name)[..., 3:], (name,))
        space = image.colorspace_settings.name
        if space == 'sRGB':
            whole = not image.is_float

            def linear(pixels):
                data = pixels.get(name)[..., :3]
                return _FROM_SRGB[np.rint(_clamp(data) * 255.0).astype(np.int32)] if whole else _to_linear(data).astype(np.float32)
            return Value("srgb[%s]" % name, linear, (name,))
        if space not in {'Non-Color', 'Raw', 'Linear', 'Linear Rec.709'}:
            raise Painted("colour space " + space)
        return Value("plain[%s]" % name, lambda pixels: pixels.get(name)[..., :3], (name,))

    def _separate_color(self, node, out, path):
        if getattr(node, "mode", 'RGB') != 'RGB':
            raise Painted("not red, green and blue")
        index = [s.identifier for s in node.outputs].index(out.identifier)
        return _apply("channel%d" % index, lambda c: c[..., index:index + 1], self.socket(node.inputs[0], path))

    _seprgb = _separate_color
    _separate_xyz = _sepxyz = _separate_color

    def _combine_color(self, node, _out, path):
        if getattr(node, "mode", 'RGB') != 'RGB':
            raise Painted("not red, green and blue")
        return _apply("combine", lambda *c: np.concatenate(np.broadcast_arrays(*c), axis=-1), *(self.socket(s, path) for s in list(node.inputs)[:3]))

    _combrgb = _combxyz = _combine_xyz = _combine_color

    def _invert(self, node, _out, path):
        return _apply("invert", lambda f, c: c + (1.0 - 2.0 * c) * f, self.socket(node.inputs[0], path), self.socket(node.inputs[1], path))

    def _gamma(self, node, _out, path):
        return _apply("gamma", lambda c, g: np.power(np.maximum(c, 0.0), g), self.socket(node.inputs["Color"], path), self.socket(node.inputs["Gamma"], path))

    def _brightcontrast(self, node, _out, path):
        names = [s.name for s in node.inputs]
        bright, contrast = (node.inputs[names.index(n)] if n in names else node.inputs[i] for i, n in ((1, "Brightness"), (2, "Contrast")))
        return _apply("bright", lambda c, b, k: np.maximum((1.0 + k) * c + b - k * 0.5, 0.0), self.socket(node.inputs[0], path), self.socket(bright, path),
                      self.socket(contrast, path))

    def _hue_sat(self, node, _out, path):
        def change(hue, saturation, value, factor, color):
            top, low = color.max(-1, keepdims=True), color.min(-1, keepdims=True)
            size = top - low
            r, g, b = color[..., :1], color[..., 1:2], color[..., 2:3]
            h = np.where(top == r, _safe_divide(g - b, size), np.where(top == g, 2.0 + _safe_divide(b - r, size), 4.0 + _safe_divide(r - g, size))) / 6.0
            h = np.mod(h + hue + 0.5, 1.0)
            s = _clamp(_safe_divide(size, top) * saturation)
            v = top * value
            wheel = _clamp(np.abs(np.mod(h * 6.0 + np.array([0.0, 4.0, 2.0]), 6.0) - 3.0) - 1.0)
            made = np.maximum(v * (1.0 + s * (wheel - 1.0)), 0.0)
            return color + (made - color) * factor
        return _apply("hue", change, *(self.socket(node.inputs[n], path) for n in ("Hue", "Saturation", "Value")),
                      self.socket(next(s for s in node.inputs if s.name in {"Fac", "Factor"}), path), self.socket(node.inputs["Color"], path))

    def _rgbtobw(self, node, _out, path):
        return _apply("grey", lambda c: (c * _LUMINANCE).sum(-1, keepdims=True), self.socket(node.inputs[0], path))

    def _math(self, node, _out, path):
        function = _MATH.get(node.operation)
        if function is None:
            raise Painted(node.operation)
        used = [self.socket(s, path) if s.enabled or not s.is_linked else _constant(0.0) for s in node.inputs]
        while len(used) < 3:
            used.append(_constant(0.0))
        made = _apply(node.operation, function, *used[:3])
        return _apply("clamp", _clamp, made) if node.use_clamp else made

    def _clamped(self, made, clamp):
        return _apply("clamp", _clamp, made) if clamp else made

    def _mix(self, node, _out, path):
        inputs = {s.identifier: s for s in node.inputs}
        kind = {'FLOAT': "Float", 'VECTOR': "Vector", 'RGBA': "Color"}.get(node.data_type)
        if kind is None:
            raise Painted(node.data_type)
        varied = node.data_type == 'VECTOR' and node.factor_mode == 'NON_UNIFORM'
        factor = self._clamped(self.socket(inputs["Factor_Vector" if varied else "Factor_Float"], path), node.clamp_factor)
        a, b = self.socket(inputs["A_" + kind], path), self.socket(inputs["B_" + kind], path)
        blend = node.blend_type if node.data_type == 'RGBA' else 'MIX'
        return self._blended(blend, factor, a, b, node.data_type == 'RGBA' and node.clamp_result)

    def _mix_rgb(self, node, _out, path):
        return self._blended(node.blend_type, self._clamped(self.socket(node.inputs[0], path), True), self.socket(node.inputs[1], path), self.socket(node.inputs[2], path),
                             node.use_clamp)

    def _blended(self, blend, factor, a, b, clamp):
        function = _BLEND.get(blend)
        if function is None:
            raise Painted(blend)
        return self._clamped(_apply("mix" + blend, lambda f, x, y: x + (function(x, y) - x) * f, factor, a, b), clamp)

    def _clamp(self, node, _out, path):
        value, low, high = (self.socket(s, path) for s in list(node.inputs)[:3])
        return _apply("between", lambda v, a, b: np.minimum(np.maximum(v, np.minimum(a, b)), np.maximum(a, b)), value, low, high)

    def _map_range(self, node, _out, path):
        if node.data_type != 'FLOAT' or node.interpolation_type not in {'LINEAR', 'SMOOTHSTEP'}:
            raise Painted("map range")
        smooth, clamp = node.interpolation_type == 'SMOOTHSTEP', node.clamp

        def change(v, a, b, c, d):
            t = _safe_divide(v - a, b - a)
            t = _clamp(t) if clamp or smooth else t
            return c + (t * t * (3.0 - 2.0 * t) if smooth else t) * (d - c)
        return _apply("range%d%d" % (smooth, clamp), change, *(self.socket(node.inputs[n], path) for n in ("Value", "From Min", "From Max", "To Min", "To Max")))

    def _valtorgb(self, node, out, path):
        ramp = node.color_ramp
        stops = [(round(e.position, 5), [round(v, 5) for v in e.color]) for e in ramp.elements]
        alpha = out.identifier == 'Alpha'
        value = self.socket(node.inputs[0], path)
        table = []  # read when it is needed

        def change(v):
            if not table:
                table.append(_table(ramp.evaluate))
            found = table[0][np.rint(_clamp(v[..., 0]) * 1023.0).astype(np.int32)]
            return found[..., 3:] if alpha else found[..., :3]
        return _apply("ramp%s%s%s%d" % (stops, ramp.interpolation, ramp.color_mode, alpha), change, value)

    def _curve_rgb(self, node, _out, path):
        mapping = node.mapping
        mapping.initialize()
        points = [[(round(p.location[0], 5), round(p.location[1], 5), p.handle_type) for p in c.points] for c in mapping.curves]
        tables = []

        def change(factor, color):
            if not tables:
                whole = mapping.curves[3]
                tables.extend(_table(lambda x, c=mapping.curves[k]: mapping.evaluate(c, mapping.evaluate(whole, x))) for k in range(3))
            color = np.broadcast_to(color, color.shape[:-1] + (3,))
            at = np.rint(_clamp(color) * 1023.0).astype(np.int32)
            made = np.stack([tables[k][at[..., k]] for k in range(3)], axis=-1)
            return color + (made - color) * factor
        return _apply("curves%s" % points, change, self.socket(node.inputs[0], path), self.socket(node.inputs[1], path))


# ---------------------------------------------------------------- the shader


def first_shader(socket, path=()):
    """The shader that gives a surface its look, as far as one can stand for all: the first Principled BSDF, or else the first one that is known."""
    seen, stack, fallback = set(), [(socket, path)], None
    while stack and len(seen) < 400:
        node, _out, where, _kinds = feed(*stack.pop())
        if node is None or (node, where) in seen:
            continue
        seen.add((node, where))
        if node.type == 'BSDF_PRINCIPLED':
            return Shader(node, where)
        if node.type in _SHADERS:
            fallback = fallback or Shader(node, where)
        else:
            stack.extend((s, where) for s in reversed(node.inputs) if s.type == 'SHADER')
    return fallback


def drawn(shader):
    """Whether it shines with the light that another shader gets, turned into a colour: cartoons are made so."""
    if shader is None or shader.type != 'EMISSION':
        return False
    color = shader.get("Color")
    seen, stack = set(), [(color.socket, color.path)]
    while stack and len(seen) < 400:
        node, _out, path, _kinds = feed(*stack.pop())
        if node is None or (node, path) in seen:
            continue
        if node.type == 'SHADERTORGB':
            return True
        seen.add((node, path))
        stack.extend((s, path) for s in node.inputs if s.is_linked)
    return False


def _output_of(material):
    tree = material.node_tree if material is not None else None
    return tree.get_output_node('ALL') if tree is not None else None


def shader_of(material):
    """(the shader of the surface, what its opacity is multiplied with: [(factor, whether it is 1 - factor)])"""
    end = _output_of(material)
    if end is None:
        return None, []
    holes = []
    at = (end.inputs["Surface"], ())
    node, _out, path, _kinds = feed(*at)
    while node is not None and node.type == 'MIX_SHADER':  # Transparent mixed with the rest: the usual way to cut a hole
        first, second = feed(node.inputs[1], path)[0], feed(node.inputs[2], path)[0]
        if first is not None and first.type == 'BSDF_TRANSPARENT':
            holes.append((Pin(node.inputs[0], path), False))
            at = (node.inputs[2], path)
        elif second is not None and second.type == 'BSDF_TRANSPARENT':
            holes.append((Pin(node.inputs[0], path), True))
            at = (node.inputs[1], path)
        else:
            break
        node, _out, path, _kinds = feed(*at)
    return first_shader(*at), holes


MAX_LAYERS = 4


def leaves_of(material):
    """[(shader, what its part is multiplied with)] of all the shaders that Mix Shader and Add Shader put together. Factors as in shader_of()."""
    end = _output_of(material)
    if end is None:
        return []
    found = []

    def follow(socket, path, parts, depth):
        node, _out, path, _kinds = feed(socket, path)
        if node is None or depth > 12:
            return
        if node.type == 'MIX_SHADER':
            factor = Pin(node.inputs[0], path)
            follow(node.inputs[1], path, parts + [(factor, True)], depth + 1)
            follow(node.inputs[2], path, parts + [(factor, False)], depth + 1)
        elif node.type == 'ADD_SHADER':
            follow(node.inputs[0], path, parts, depth + 1)
            follow(node.inputs[1], path, parts, depth + 1)
        elif node.type in _SHADERS and not any(factor.is_linked is False and abs(float(factor.default_value) - (1.0 if other else 0.0)) < 1e-4 for factor, other in parts):
            found.append((Shader(node, path), parts))
    follow(end.inputs["Surface"], (), [], 0)
    return found


# those that the game shows as a plain matt colour
_MATT = {'BSDF_DIFFUSE', 'EMISSION', 'SUBSURFACE_SCATTERING', 'BSDF_TRANSLUCENT', 'BSDF_TOON', 'BSDF_SHEEN'}
_SHADERS = _MATT | {'BSDF_PRINCIPLED', 'BSDF_GLOSSY', 'BSDF_METALLIC', 'BSDF_GLASS', 'BSDF_REFRACTION', 'EEVEE_SPECULAR', 'BSDF_HAIR', 'BSDF_HAIR_PRINCIPLED'}
_COLORS = ("Base Color", "Color")


def color_socket(shader):
    return None if shader is None else shader.get(*_COLORS)


def occlusion_socket(material):
    """Where the glTF format of Blender puts the ambient occlusion: a group of that name."""
    tree = material.node_tree if material is not None else None
    for node in tree.nodes if tree is not None else ():
        if node.type == 'GROUP' and node.node_tree is not None and node.node_tree.name.split(".")[0] in {"glTF Material Output", "glTF Settings"}:
            found = node.inputs.get("Occlusion")
            return None if found is None or node.mute else Pin(found)
    return None


def glow_socket(shader):
    if shader is None:
        return None
    return shader.get("Color") if shader.type == 'EMISSION' else shader.get("Emission Color", "Emissive Color")


class Look:
    def __init__(self):
        self.numbers = {}       # what goes in the message as it is
        self.color = [0.8, 0.8, 0.8]
        self.maps = {}          # kind -> Value, or tuple of Values
        self.lit = False        # its colour is the light on a shader, turned into a colour
        self.painted = set()    # the kinds that only Blender can work out
        self.reasons = []
        self.place = ("", None)
        self.nearest = False
        self.image = None       # an image that is the colour just as it is
        self.layers = []        # [Look] when several shaders are mixed: each with part and plain (Values) and mean, how much of it there is

    @property
    def needs_paint(self):
        return bool(self.painted)


def _socket(shader, *names):
    return None if shader is None else shader.get(*names)


def read(material):
    leaves = leaves_of(material)
    if len(leaves) > 1:
        return _read_layers(material, leaves)
    return _read(material, *shader_of(material))


def _times(name, *values):
    def product(*all_):
        made = all_[0]
        for one in all_[1:]:
            made = made * one
        return made
    return _apply(name, product, *values)


def _read_layers(material, leaves):
    """Several shaders at once: each is read alone, with how much of it there is at each place."""
    reader = Reader()
    whole = Look()
    layers = []
    for shader, factors in leaves:
        one = _read(material, shader, [], reader)
        one.factors, one.shader = factors, shader
        if shader.type == 'EMISSION' and one.base is not None and not one.lit:
            one.base = _constant([0.0, 0.0, 0.0])   # it gives light, and shows none of what falls on it
        parts = [one.opacity]
        for socket, other in factors:
            try:
                factor = _apply("clamp", _clamp, reader.socket(socket))
                parts.append(_apply("rest", lambda f: 1.0 - f, factor) if other else factor)
            except Painted as reason:
                one.painted.add("color")
                one.reasons.append(str(reason))
                parts = [None]
                break
        one.raw = None if None in parts else _times("part", *parts)
        one.mean = 0.5 ** len(factors) if one.raw is None else one.raw.numbers()[0] if one.raw.constant else _mean(one.raw)
        layers.append(one)
    if len(layers) > MAX_LAYERS:
        kept = sorted(layers, key=lambda l: -l.mean)[:MAX_LAYERS]
        layers = [l for l in layers if l in kept]
    whole.layers = layers
    total = max(sum(l.mean for l in layers), 1e-4)
    for one in layers:
        one.mean /= min(total, 1.0)
        one.kinds = set(one.maps) | one.painted
        whole.reasons.extend(one.reasons)
    share = [l.mean / max(sum(k.mean for k in layers), 1e-6) for l in layers]

    def level(value, otherwise):
        return otherwise if value is None else value.numbers()[0] if value.constant else _mean(value)

    # from afar, and for a shader pack that draws it alone: something between them
    numbers = whole.numbers
    for key in ("occlusion", "relief", "specular", "ior", "transmission", "soft", "coat", "coatRoughness", "sheen", "film", "filmIor", "grain", "grainTurn"):
        numbers[key] = sum(s * l.numbers[key] for s, l in zip(share, layers))
    for key in ("specularTint", "coatTint", "sheenTint"):
        numbers[key] = [sum(s * l.numbers[key][i] for s, l in zip(share, layers)) for i in range(3)]
    numbers["glow"] = [min(1.0, sum(l.mean * l.numbers["glow"][i] for l in layers if "glow" not in l.kinds)) for i in range(3)]
    numbers["roughness"] = sum(s * level(l.rough, 0.5) for s, l in zip(share, layers))
    numbers["metallic"] = sum(s * level(l.metal, 0.0) for s, l in zip(share, layers))
    numbers["grainAlong"] = layers[0].numbers["grainAlong"]
    whole.blended = layers[0].blended
    whole.nearest = any(l.nearest for l in layers)

    if any(l.painted for l in layers) or reader.place is None and any(l.maps for l in layers):
        whole.painted.add("color")
        for one in layers:
            one.painted = one.kinds
            one.maps, one.image, one.color = {}, None, [1.0, 1.0, 1.0]   # the numbers are in its image too
            one.alpha_mapped, one.numbers["alpha"] = False, 1.0
        whole.color = [1.0, 1.0, 1.0]
        # its opacity is in the image, unless nothing makes it change
        whole.alpha_mapped = not all(l.opacity is not None and l.opacity.constant and l.opacity.numbers()[0] > 0.999 for l in layers) or bool(_clear(material))
        numbers["alpha"] = 1.0
        whole.film_mapped = False
        return whole
    opacity = _apply("sum", lambda *v: _clamp(sum(v)), *(l.raw for l in layers))
    parts = [_apply("share", lambda a, b: a / np.maximum(b, 1e-3), l.raw, opacity) for l in layers]
    plain = _apply("blend%d" % len(layers), lambda *v: _clamp(sum(v[2 * i] * v[2 * i + 1] for i in range(len(v) // 2))), *(v for p, l in zip(parts, layers) for v in (p, l.base)))
    whole.place = reader.place or ("", None)
    whole.alpha_mapped = not opacity.constant
    whole.film_mapped = False
    numbers["alpha"] = 1.0 if whole.alpha_mapped else opacity.numbers()[0]
    white = _constant([1.0, 1.0, 1.0])

    def colours(look, base):
        look.color = base.numbers() if base.constant else [1.0, 1.0, 1.0]
        look.image = None
        look.numbers["alpha"] = numbers["alpha"]
        look.maps.pop("color", None)
        if not base.constant or whole.alpha_mapped:
            look.maps["color"] = (white if base.constant else base, opacity if whole.alpha_mapped else _constant(1.0))
    colours(whole, plain)
    for part, one in zip(parts, layers):
        colours(one, one.base)
        one.alpha_mapped = whole.alpha_mapped
        one.weight = part.numbers()[0] if part.constant else 1.0
        one.plain = plain.numbers() if plain.constant else [1.0, 1.0, 1.0]
        if not part.constant or not plain.constant:
            one.maps["mask"] = (plain, part)
    return whole


def _clear(material):
    """Whether something in its mix lets one see through."""
    seen, stack = set(), [(_output_of(material).inputs["Surface"], ())]
    while stack:
        node, _out, path, _kinds = feed(*stack.pop())
        if node is None or (node, path) in seen:
            continue
        seen.add((node, path))
        if node.type == 'BSDF_TRANSPARENT':
            return True
        if node.type in {'MIX_SHADER', 'ADD_SHADER'}:
            stack.extend((s, path) for s in node.inputs if s.type == 'SHADER')
    return False


def _read(material, shader, holes, reader=None):
    look = Look()
    reader = reader or Reader()
    numbers = look.numbers

    def value(kind, socket, default):
        """A constant, or a map of this kind; None when it is to be painted."""
        if socket is None:
            return _constant(default)
        try:
            return reader.socket(socket)
        except Painted as reason:
            look.painted.add(kind)
            look.reasons.append(str(reason))
            return None

    def number(socket, default):
        """For what the game has one number for the whole material."""
        if socket is None:
            return default
        try:
            found = Reader().socket(socket)
            return found.numbers()[0] if found.constant else _mean(found)
        except Painted:
            return default

    kind = shader.type if shader is not None else None
    if kind == 'EEVEE_SPECULAR':
        holes = holes + [(shader.get("Transparency"), True)]
    base = value("color", color_socket(shader), [0.8, 0.8, 0.8]) if shader is not None else _constant(list(material.diffuse_color)[:3])
    alpha = value("color", _socket(shader, "Alpha"), 1.0) if shader is not None else _constant(float(material.diffuse_color[3]))
    for socket, other in holes:
        part = value("color", socket, 1.0)
        if part is not None and alpha is not None and not other and alpha.constant and alpha.numbers()[0] == 1.0:
            alpha = part
        elif part is not None and alpha is not None:
            alpha = _apply("hole%d" % other, (lambda a, f: a * (1.0 - _clamp(f))) if other else (lambda a, f: a * _clamp(f)), alpha, part)
        else:
            alpha = None
    look.nearest = _closest(color_socket(shader))
    look.base, look.opacity = base, alpha
    look.lit = drawn(shader)
    if look.lit:
        kind = 'BSDF_DIFFUSE'   # it does not shine: it shows the light it gets, in its own way
    matt = kind in _MATT
    rough = value("surface", None if matt else _socket(shader, "Roughness", "RoughnessU"), 1.0 if matt else 0.5)
    metal = value("surface", _socket(shader, "Metallic"), 1.0 if kind in {'BSDF_GLOSSY', 'BSDF_METALLIC'} else 0.0)
    look.rough, look.metal = rough, metal
    film = value("surface", _socket(shader, "Thin Film Thickness"), 0.0)
    shade = value("surface", occlusion_socket(material), 1.0)
    glow = value("glow", glow_socket(shader), [0.0, 0.0, 0.0])
    strength = 1.0 if kind == 'EEVEE_SPECULAR' else number(_socket(shader, "Strength") if kind == 'EMISSION' else _socket(shader, "Emission Strength"), 0.0)
    if strength <= 0.0:
        look.painted.discard("glow")
        glow = _constant([0.0, 0.0, 0.0])

    # relief: the image of a Normal Map node; its strength stays a number
    relief, force = None, 1.0
    normal = _socket(shader, "Normal")
    node, _out, path, _kinds = feed(normal.socket, normal.path) if normal is not None else (None, None, (), ())
    if node is not None:
        if node.type == 'NORMAL_MAP' and node.space == 'TANGENT':
            relief = value("relief", Pin(node.inputs["Color"], path), [0.5, 0.5, 1.0])
            force = number(Pin(node.inputs["Strength"], path), 1.0)
            if node.uv_map and reader.place is not None and reader.place[0] not in ("", node.uv_map):
                look.painted.add("relief")
        else:
            look.painted.add("relief")
            look.reasons.append(node.type)

    # numbers, or images
    color_mapped = base is None or not base.constant
    alpha_mapped = alpha is None or not alpha.constant
    look.color = [1.0, 1.0, 1.0] if color_mapped else base.numbers()
    opacity = 1.0 if alpha_mapped else min(max(alpha.numbers()[0], 0.0), 1.0)
    if base is not None and alpha is not None and (color_mapped or alpha_mapped):
        look.maps["color"] = (base if color_mapped else _constant([1.0, 1.0, 1.0]), alpha if alpha_mapped else _constant(1.0))
        look.image = _just(color_socket(shader), base, alpha, opacity) if color_mapped else None
    for name, one, plain in (("roughness", rough, 0.5), ("metallic", metal, 0.0)):
        numbers[name] = 1.0 if one is None or not one.constant else min(max(one.numbers()[0], 0.0), 1.0)
    numbers["occlusion"] = 1.0 if shade is None or not shade.constant else min(max(shade.numbers()[0], 0.0), 1.0)
    # a film as thin as a soap bubble: its thickness, in nanometres, is in the alpha of the same image
    look.film_mapped = film is None or not film.constant
    numbers["film"] = FILM if look.film_mapped else min(max(film.numbers()[0], 0.0), FILM)
    numbers["filmIor"] = max(1.0, number(_socket(shader, "Thin Film IOR"), 1.33))
    if None not in (rough, metal, shade, film) and not (rough.constant and metal.constant and shade.constant and film.constant):
        look.maps["surface"] = tuple(one if not one.constant else _constant(1.0) for one in (rough, metal, shade)) + (
            _constant(1.0) if film.constant else _apply("film", lambda v: v / FILM, film),)
    if relief is not None and not relief.constant:
        look.maps["relief"] = (relief,)
    numbers["relief"] = force
    if glow is not None and not glow.constant:
        look.maps["glow"] = (glow,)
    glows = [1.0, 1.0, 1.0] if glow is None or not glow.constant else glow.numbers()
    numbers["glow"] = [max(0.0, c * strength) for c in glows]

    # what light does at the surface
    ior = max(1.0, number(_socket(shader, "IOR"), 1.5))
    level = number(_socket(shader, "Specular IOR Level"), 0.5) * 2.0
    numbers["specular"] = 0.0 if matt else min(1.0, ((ior - 1.0) / (ior + 1.0)) ** 2 * level)
    if kind == 'EEVEE_SPECULAR':
        numbers["specular"] = min(max(number(shader.get("Specular"), 0.04), 0.0), 1.0)
    numbers["ior"] = ior
    tint = _socket(shader, "Specular Tint")
    numbers["specularTint"] = _color(tint, [1.0, 1.0, 1.0])
    numbers["transmission"] = 1.0 if kind in {'BSDF_GLASS', 'BSDF_REFRACTION'} else number(_socket(shader, "Transmission Weight"), 0.0)
    numbers["coat"] = number(_socket(shader, "Coat Weight", "Clear Coat"), 0.0)
    numbers["coatRoughness"] = number(_socket(shader, "Coat Roughness", "Clear Coat Roughness"), 0.03)
    numbers["coatTint"] = _color(_socket(shader, "Coat Tint"), [1.0, 1.0, 1.0])
    numbers["sheen"] = number(_socket(shader, "Sheen Weight"), 0.0)
    numbers["sheenTint"] = _color(_socket(shader, "Sheen Tint"), [1.0, 1.0, 1.0])
    numbers["soft"] = number(_socket(shader, "Subsurface Weight"), 0.0)
    _brushed(shader, kind, numbers, number)

    for kind_, values in look.maps.items():
        if any("film[" in v.key for v in values) and not (kind_ == "color" and look.image is not None):
            look.painted.add(kind_)
            look.reasons.append("film")

    if look.painted and "relief" not in look.painted:
        end = material.node_tree.get_output_node('ALL')
        if end is not None and end.inputs["Displacement"].is_linked and getattr(material, "displacement_method", 'BUMP') != 'DISPLACEMENT':
            look.painted.add("relief")   # Blender shades what the relief of the material is, too
    if look.painted:  # one image for all: the painted one is spread in its own way
        for kind_, mapped in (("color", color_mapped or alpha_mapped), ("surface", "surface" in look.maps), ("relief", node is not None), ("glow", "glow" in look.maps)):
            if mapped:
                look.painted.add(kind_)
        look.maps, look.image, look.place = {}, None, ("", None)
    else:
        look.place = reader.place or ("", None)
    if "glow" in look.painted or "glow" in look.maps:
        numbers["emission"] = [0.0, 0.0, 0.0]   # the image says where
    look.numbers["alpha"] = opacity
    look.alpha_mapped = alpha_mapped
    look.blended = getattr(material, "surface_render_method", 'DITHERED') == 'BLENDED'
    return look


def _brushed(shader, kind, numbers, number):
    """Brushed metal: how much longer than wide a spot of light is there (1: round), and which way."""
    much = number(_socket(shader, "Anisotropic", "Anisotropy"), 0.0)
    if kind in {'BSDF_GLOSSY', 'BSDF_GLASS'}:  # these count in another way
        much = min(max(much, -0.95), 0.95)
        numbers["grain"] = 1.0 + much if much < 0.0 else 1.0 / (1.0 - much)
    else:
        numbers["grain"] = math.sqrt(1.0 - 0.9 * min(max(much, 0.0), 1.0))
    numbers["grainTurn"] = number(_socket(shader, "Anisotropic Rotation", "Rotation"), 0.0)
    tangent = _socket(shader, "Tangent")
    node = feed(tangent.socket, tangent.path)[0] if tangent is not None else None
    along = 'Z'
    if node is not None and node.type == 'TANGENT':
        along = 'UV' if node.direction_type == 'UV_MAP' else node.axis
    elif node is not None:
        along = 'UV'
    numbers["grainAlong"] = ['UV', 'X', 'Y', 'Z'].index(along)


def beyond(tree, depth=0):
    """Whether the nodes have what was not read, or not well, before 0.13.0: what is switched off, groups, lights turned into colours."""
    return tree is not None and depth < 6 and any(n.mute or n.type in {'GROUP', 'SHADERTORGB'} for n in tree.nodes)


def spread_of(name):
    """(whether the material has to be painted, how its images lie on the surface)"""
    material = bpy.data.materials.get(name) if name else None
    if material is None or material.node_tree is None:
        return False, ("", None)
    look = read(material)
    return look.needs_paint, look.place


def _color(socket, default):
    if socket is None:
        return default
    try:
        found = Reader().socket(socket)
        return found.numbers() if found.constant else default
    except Painted:
        return default


_means = {}


def _mean(value):
    key = signature((value,))
    if key not in _means:
        if len(_means) > 256:
            _means.clear()
        try:
            _means[key] = float(np.mean(value.make(_Pixels(value.images, 256))))
        except (KeyError, Painted):
            return 0.0
    return _means[key]


def _closest(socket):
    node = extract._image_behind(socket)
    return node is not None and node.interpolation == 'Closest'


def _just(socket, base, alpha, opacity):
    """The image that is the colour as it is, if there is one: it goes to the game without a detour, films included."""
    node = feed(socket.socket, socket.path)[0] if socket is not None else None
    if node is None or node.type != 'TEX_IMAGE' or node.image is None or base.key not in {"%s[%s]" % (k, node.image.name_full) for k in ("srgb", "film")}:
        return None
    if alpha.constant and (opacity > 0.999 or base.key.startswith("film") or node.image.depth in {8, 16, 24, 48, 96}) or alpha.key == "alpha[%s]" % node.image.name_full:
        return node.image
    return None


def signature(values):
    return "%s %s" % ([v.key for v in values], sorted((i, versions.get(i, 0), size_of(bpy.data.images[i]), bpy.data.images[i].filepath)
                                                      for v in values for i in v.images if i in bpy.data.images))


def compose(kind, values):
    """(width, height, RGBA bytes) of the image of this kind."""
    pixels = _Pixels(tuple(dict.fromkeys(i for v in values for i in v.images)))
    out = np.empty((pixels.height, pixels.width, 4), dtype=np.float32)
    if kind in {"color", "mask"}:
        out[..., :3] = extract.linear_to_srgb(values[0].make(pixels))
        out[..., 3:] = values[1].make(pixels)
    elif kind == "surface":
        for channel, value in enumerate(values):
            out[..., channel:channel + 1] = value.make(pixels)
    elif kind == "glow":
        out[..., :3] = extract.linear_to_srgb(values[0].make(pixels))
        out[..., 3] = 1.0
    else:
        out[..., :3] = values[0].make(pixels)
        out[..., 3] = 1.0
    data = np.rint(np.clip(np.nan_to_num(out), 0.0, 1.0) * 255.0).astype(np.uint8)
    return pixels.width, pixels.height, data.tobytes()


def sharp(data):
    """Its opacity is all or nothing: a grid, leaves. It is cut out, and hides what is behind it as any solid thing."""
    alpha = np.frombuffer(data, dtype=np.uint8)[3::4]
    return bool(np.count_nonzero((alpha < 26) | (alpha > 229)) >= 0.93 * len(alpha))


def message(material):
    """The numbers of the material as the game reads them. Colours of the surface are as on a screen, light is linear."""
    look = read(material)
    info = _numbers(material, look)
    if look.layers:
        info["layers"] = []
        for one in look.layers:
            layer = _numbers(material, one)
            layer["blend"] = info["blend"]
            layer["weight"] = round(float(getattr(one, "weight", 1.0)), 5)
            layer["plain"] = [round(float(c), 5) for c in extract.linear_to_srgb(getattr(one, "plain", [1.0, 1.0, 1.0]))]
            layer["mask"] = ""
            info["layers"].append(layer)
    return info, look


def _numbers(material, look):
    n = look.numbers
    glow = extract.linear_to_srgb([min(c, 1.0) for c in n.get("emission", n["glow"])])
    info = {
        "type": "material", "id": material.name_full, "finish": 1, "texture": "", "surface": "", "normal": "", "glow": "",
        "color": [float(c) for c in extract.linear_to_srgb(look.color)] + [float(n["alpha"])],
        "metallic": n["metallic"], "roughness": n["roughness"], "occlusion": n["occlusion"], "relief": n["relief"],
        "emission": [float(c) for c in glow], "shine": [round(float(c), 5) for c in n["glow"]],
        "specular": n["specular"], "specularTint": n["specularTint"], "ior": n["ior"], "transmission": n["transmission"], "soft": n["soft"],
        "coat": n["coat"], "coatRoughness": n["coatRoughness"], "coatTint": n["coatTint"], "sheen": n["sheen"], "sheenTint": n["sheenTint"],
        "film": round(n["film"], 3), "filmIor": n["filmIor"], "grain": round(n["grain"], 5), "grainTurn": round(n["grainTurn"], 5), "grainAlong": n["grainAlong"],
        "nearest": look.nearest, "cull": bool(material.use_backface_culling), "cut": False,
        "blend": look.blended or n["alpha"] < 0.999 or look.alpha_mapped,
    }
    return info
