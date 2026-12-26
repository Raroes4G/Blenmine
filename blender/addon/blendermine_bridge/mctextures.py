# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Textures of Minecraft painted in Blender: a block, an item or a creature gets its image here, with images for its
roughness, metal, relief and light. Written back, they make a resource pack in the LabPBR format that shader packs such
as Complementary read: the blocks of the whole world then shine, reflect and glow as painted."""
import bpy
import numpy as np

from . import extract, link

PATH = "blendermine_mc_texture"   # on the material: which texture of the game it paints
LAYERS = (("color", "Base Color", None, 'sRGB'),
          ("roughness", "Roughness", (1.0, 1.0, 1.0, 1.0), 'Non-Color'),
          ("metal", "Metallic", (0.0, 0.0, 0.0, 1.0), 'Non-Color'),
          ("relief", "Normal", (0.5, 0.5, 1.0, 1.0), 'Non-Color'),
          ("light", "Emission Color", (0.0, 0.0, 0.0, 1.0), 'sRGB'))

_request = 0
_asked = {}


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _image(name, width, height, colorspace, fill=None, pixels=None):
    image = bpy.data.images.get(name)
    if image is not None and tuple(image.size) != (width, height):
        bpy.data.images.remove(image)
        image = None
    if image is None:
        image = bpy.data.images.new(name, width, height, alpha=True)
    image.colorspace_settings.name = colorspace
    if pixels is not None:
        image.pixels.foreach_set(pixels)
    else:
        image.pixels.foreach_set(np.tile(np.array(fill, dtype=np.float32), width * height))
    image.pack()
    return image


def _material(path, images):
    material = bpy.data.materials.get("MC " + path) or bpy.data.materials.new("MC " + path)
    material.use_nodes = True
    tree = material.node_tree
    tree.nodes.clear()
    output = tree.nodes.new('ShaderNodeOutputMaterial')
    output.location = (500, 0)
    shader = tree.nodes.new('ShaderNodeBsdfPrincipled')
    shader.location = (200, 0)
    tree.links.new(shader.outputs[0], output.inputs["Surface"])
    for row, (key, socket, _fill, _space) in enumerate(LAYERS):
        node = tree.nodes.new('ShaderNodeTexImage')
        node.image, node.interpolation, node.label = images[key], 'Closest', key
        node.location = (-500, 250 - row * 280)
        if key == "relief":
            bump = tree.nodes.new('ShaderNodeNormalMap')
            bump.location = (-150, 250 - row * 280)
            tree.links.new(node.outputs["Color"], bump.inputs["Color"])
            tree.links.new(bump.outputs["Normal"], shader.inputs["Normal"])
        else:
            tree.links.new(node.outputs["Color"], shader.inputs[socket])
        if key == "color":
            tree.links.new(node.outputs["Alpha"], shader.inputs["Alpha"])
            tree.nodes.active = node
    shader.inputs["Emission Strength"].default_value = 1.0
    material[PATH] = path
    return material


def _shape(path, width, height):
    """A cube for blocks, an upright plate for the rest; each face shows the whole image."""
    name = "Texture " + path
    mesh = bpy.data.meshes.new(name)
    if path.split(":")[-1].startswith("block/"):
        h = 0.5
        corners = [(-h, -h, 0), (h, -h, 0), (h, h, 0), (-h, h, 0), (-h, -h, 1), (h, -h, 1), (h, h, 1), (-h, h, 1)]
        faces = [(0, 3, 2, 1), (4, 5, 6, 7), (0, 1, 5, 4), (1, 2, 6, 5), (2, 3, 7, 6), (3, 0, 4, 7)]
    else:
        tall = height / max(width, 1)
        corners = [(-0.5, 0, 0), (0.5, 0, 0), (0.5, 0, tall), (-0.5, 0, tall)]
        faces = [(0, 1, 2, 3)]
    mesh.from_pydata(corners, [], faces)
    uv = mesh.uv_layers.new(name="UVMap")
    square = [(0, 0), (1, 0), (1, 1), (0, 1)]
    for polygon in mesh.polygons:
        for corner, loop in enumerate(polygon.loop_indices):
            uv.data[loop].uv = square[corner]
    if len(faces) == 6:  # the bottom is seen from below
        uv.data[0].uv, uv.data[1].uv, uv.data[2].uv, uv.data[3].uv = (0, 0), (0, 1), (1, 1), (1, 0)
    mesh.update()
    obj = bpy.data.objects.new(name, mesh)
    return obj


@link.on("mc_texture")
def _arrived(message, blob):
    path = message.get("path", "")
    if _asked.pop(message.get("request"), None) is None:
        return
    if not message.get("found"):
        _report(tr("Minecraft ne connaît pas la texture « %s ».", "Minecraft knows no texture \"%s\".") % path)
        return
    width, height = message["width"], message["height"]
    rgba = np.frombuffer(blob, dtype=np.uint8).reshape(height, width, 4)
    pixels = (np.flipud(rgba).astype(np.float32) / 255.0).ravel()   # Blender starts at the bottom row
    images = {}
    for key, _socket, fill, space in LAYERS:
        name = "MC " + path + ("" if key == "color" else " " + key)
        images[key] = _image(name, width, height, space, fill=fill, pixels=pixels if key == "color" else None)
    material = _material(path, images)
    obj = _shape(path, width, height)
    obj.data.materials.append(material)
    context = bpy.context
    context.scene.collection.objects.link(obj)
    obj.location = context.scene.cursor.location
    for other in context.view_layer.objects:
        other.select_set(False)
    obj.select_set(True)
    context.view_layer.objects.active = obj
    _report(tr("Texture « %s » prête : peignez-la (mode Texture Paint), puis Blenmine > Écrire les textures dans Minecraft.",
               "Texture \"%s\" ready: paint it (Texture Paint mode), then Blenmine > Write the Textures to Minecraft.") % path)


def _report(text):
    print("Blenmine:", text)
    link.send({"type": "notice", "level": "info", "key": "text", "name": text})


def _pixels(image):
    """(height, width, 4) floats, top row first, colours as stored (sRGB for colour images)."""
    width, height = image.size
    data = np.empty(width * height * 4, dtype=np.float32)
    image.pixels.foreach_get(data)
    data = data.reshape(height, width, 4)
    if image.is_float and image.colorspace_settings.name != 'Non-Color':
        data = np.concatenate((extract.linear_to_srgb(data[..., :3]), data[..., 3:]), axis=2)
    return np.flipud(data)


def _bytes(data):
    return np.clip(np.rint(data * 255.0), 0, 255).astype(np.uint8)


def labpbr(images, width, height):
    """The images of the game: colour, specular (_s) and normal (_n) in LabPBR 1.3; None where nothing was painted."""
    def layer(key, fill):
        image = images.get(key)
        if image is None or tuple(image.size) != (width, height):
            return np.tile(np.array(fill, dtype=np.float32), (height, width, 1))
        return _pixels(image)

    color = layer("color", (1, 1, 1, 1))
    rough = layer("roughness", (1, 1, 1, 1))[..., 0]
    metal = layer("metal", (0, 0, 0, 1))[..., 0]
    relief = layer("relief", (0.5, 0.5, 1, 1))
    light = layer("light", (0, 0, 0, 1))[..., :3].max(axis=2)
    specular = np.zeros((height, width, 4), dtype=np.float32)
    specular[..., 0] = 1.0 - np.sqrt(np.clip(rough, 0, 1))         # perceptual smoothness
    specular[..., 1] = np.where(metal > 0.5, 1.0, 10.0 / 255.0)      # 255: a metal whose colour is the reflection; else 4 %
    specular[..., 3] = np.where(light > 1.5 / 255, np.clip(light, 0, 1) * 254.0 / 255.0, 1.0)  # 255: no light
    normal = np.empty((height, width, 4), dtype=np.float32)
    normal[..., 0:2] = relief[..., 0:2]
    normal[..., 2] = 1.0   # ambient occlusion: none
    normal[..., 3] = 1.0   # height: flat
    shines = bool(np.any(rough < 0.98) or np.any(metal > 0.5) or np.any(light > 1.5 / 255))
    raised = bool(np.any(np.abs(relief[..., 0:2] - 0.5) > 2.0 / 255))
    return _bytes(color), _bytes(specular) if shines else None, _bytes(normal) if raised else None


def _images_of(material):
    found = {}
    tree = material.node_tree
    for node in tree.nodes if tree is not None else ():
        if node.type == 'TEX_IMAGE' and node.image is not None and node.label in {key for key, *_ in LAYERS}:
            found[node.label] = node.image
    return found


def painted_materials():
    return [m for m in bpy.data.materials if m.get(PATH) and m.users]


class BLENDERMINE_OT_texture_new(bpy.types.Operator):
    bl_idname = "blendermine.texture_new"
    bl_label = "Paint a Minecraft Texture"
    bl_description = "Bring a texture of the game (block, item, creature) into Blender, with images for its roughness, metal, relief and light"
    bl_options = {'REGISTER'}

    path: bpy.props.StringProperty(name="Texture", default="block/oak_planks",
                                   description="As in a resource pack: block/stone, block/iron_block, item/diamond_sword, entity/pig/temperate_pig...")

    def invoke(self, context, _event):
        return context.window_manager.invoke_props_dialog(self)

    def execute(self, _context):
        global _request
        if not link.connected():
            self.report({'ERROR'}, "Minecraft is not there")
            return {'CANCELLED'}
        _request += 1
        _asked[_request] = self.path
        link.send({"type": "mc_texture_get", "request": _request, "path": self.path.strip()})
        return {'FINISHED'}


class BLENDERMINE_OT_texture_write(bpy.types.Operator):
    bl_idname = "blendermine.texture_write"
    bl_label = "Write the Textures to Minecraft"
    bl_description = "Write every painted texture of the game in the resource pack \"Blenmine\", in the LabPBR format of shader packs, and switch it on"

    def execute(self, _context):
        count = 0
        for material in painted_materials():
            images = _images_of(material)
            color = images.get("color")
            if color is None or color.size[0] == 0:
                continue
            width, height = color.size
            path = material[PATH]
            for suffix, data in zip(("", "_s", "_n"), labpbr(images, width, height)):
                if data is not None:
                    link.send({"type": "mc_texture_put", "path": path, "suffix": suffix, "width": width, "height": height}, data.tobytes())
            count += 1
        if count == 0:
            self.report({'WARNING'}, tr("Aucune texture de Minecraft à écrire : Blenmine > Peindre une texture de Minecraft.",
                                        "No Minecraft texture to write: Blenmine > Paint a Minecraft Texture."))
            return {'CANCELLED'}
        link.send({"type": "mc_texture_done", "count": count})
        return {'FINISHED'}


def _menu(self, _context):
    self.layout.separator()
    self.layout.operator("blendermine.texture_new", icon='BRUSH_DATA', text=tr("Peindre une texture de Minecraft", "Paint a Minecraft Texture"))
    self.layout.operator("blendermine.texture_write", icon='EXPORT', text=tr("Écrire les textures dans Minecraft", "Write the Textures to Minecraft"))


CLASSES = (BLENDERMINE_OT_texture_new, BLENDERMINE_OT_texture_write)


def register():
    from . import ui
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    ui.BLENDERMINE_MT_menu.append(_menu)


def unregister():
    from . import ui
    ui.BLENDERMINE_MT_menu.remove(_menu)
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
