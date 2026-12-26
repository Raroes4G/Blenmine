# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Portals: an object of the scene through whose largest flat face one sees another place of the Minecraft world, and goes there
(extra "portals"). The other place is another portal with the same link, in any scene of the world, or a place given by its coordinates."""
import bpy

from . import extras, sync


def tr(french, english):
    return french if bpy.app.translations.locale.startswith("fr") else english


def _changed(self, _context):
    sync.state.dirty = True
    sync.state.revision += 1


DIMENSIONS = (
    ('minecraft:overworld', "Overworld", ""), ('minecraft:the_nether', "Nether", ""), ('minecraft:the_end', "End", ""), ('OTHER', "Other", "The dimension of another mod, by its name"))


class BlenderMinePortal(bpy.types.PropertyGroup):
    on: bpy.props.BoolProperty(name="Portal", default=False, update=_changed, description="In the Minecraft world, one sees another place through this object, and goes there")
    kind: bpy.props.EnumProperty(name="Leads To", default='LINK', update=_changed, items=(
        ('LINK', "Another Portal", "The portal that has the same link, in this scene or in another one"), ('PLACE', "A Place", "Coordinates of the world")))
    link: bpy.props.StringProperty(name="Link", default="A", update=_changed, description="Two portals with the same link lead to each other")
    place: bpy.props.FloatVectorProperty(name="Place", size=3, default=(0.0, 80.0, 0.0), update=_changed, description="X, Y and Z of Minecraft (F3): where one's feet come out")
    yaw: bpy.props.FloatProperty(name="Facing", default=0.0, update=_changed, description="In degrees of Minecraft: 0 south, 90 west, 180 north, 270 east")
    dimension: bpy.props.EnumProperty(name="Dimension", default='minecraft:overworld', items=DIMENSIONS, update=_changed)
    other: bpy.props.StringProperty(name="Name", default="", update=_changed, description="As in commands: mod:dimension")
    both: bpy.props.BoolProperty(name="Both Sides", default=True, update=_changed, description="One may go through it from behind too")


def is_one(obj):
    return obj.original.blendermine_portal.on


@extras.producer("portals")
def _portals(scene, _depsgraph):
    items = []
    for obj in scene.objects:
        portal = obj.blendermine_portal
        if not portal.on or obj.type != 'MESH' or not obj.visible_get():
            continue
        one = {"object": obj.name_full, "link": portal.link.strip() if portal.kind == 'LINK' else "", "both": portal.both}
        if portal.kind == 'PLACE':
            one["place"] = [round(v, 3) for v in portal.place] + [round(portal.yaw, 2)]
            one["dimension"] = portal.other.strip() if portal.dimension == 'OTHER' else portal.dimension
        items.append(one)
    return {"items": items} if items else None


class BLENDERMINE_OT_portal_pair(bpy.types.Operator):
    bl_idname = "blendermine.portal_pair"
    bl_label = "Add Two Portals"
    bl_description = "Add two portals that lead to each other, each 2 blocks wide and 3 high"
    bl_options = {'REGISTER', 'UNDO'}

    apart: bpy.props.FloatProperty(name="Distance", default=10.0, min=1.0)

    def execute(self, context):
        used = {obj.blendermine_portal.link for obj in context.scene.objects if obj.blendermine_portal.on}
        link = next(name for name in ["A", "B", "C", "D", "E", "F"] + ["P%d" % i for i in range(1000)] if name not in used)
        cursor = context.scene.cursor.location
        for i in range(2):
            mesh = bpy.data.meshes.new("Portal " + link)
            mesh.from_pydata([(-1, 0, 0), (1, 0, 0), (1, 0, 3), (-1, 0, 3)], [], [(0, 1, 2, 3)])
            mesh.uv_layers.new(name="UVMap")
            obj = bpy.data.objects.new("Portal %s%d" % (link, i + 1), mesh)
            obj.location = (cursor.x + i * self.apart, cursor.y, cursor.z)
            context.collection.objects.link(obj)
            obj.blendermine_portal.link = link
            obj.blendermine_portal.on = True
        _changed(None, None)
        return {'FINISHED'}


class BLENDERMINE_PT_portal(bpy.types.Panel):
    bl_idname = "BLENDERMINE_PT_portal"
    bl_label = "Minecraft: Portal"
    bl_space_type = 'PROPERTIES'
    bl_region_type = 'WINDOW'
    bl_context = "object"
    bl_options = {'DEFAULT_CLOSED'}

    @classmethod
    def poll(cls, context):
        return context.object is not None and context.object.type == 'MESH'

    def draw_header(self, context):
        self.layout.prop(context.object.blendermine_portal, "on", text="")

    def draw(self, context):
        layout, portal = self.layout, context.object.blendermine_portal
        layout.use_property_split = True
        layout.operator("blendermine.portal_pair", icon='ADD', text=tr("Ajouter deux portails reliés", "Add Two Linked Portals"))
        column = layout.column()
        column.enabled = portal.on
        column.prop(portal, "kind", text=tr("Mène à", "Leads To"))
        if portal.kind == 'LINK':
            column.prop(portal, "link", text=tr("Lien", "Link"))
            others = [obj.name for obj in context.scene.objects if obj != context.object and obj.blendermine_portal.on and obj.blendermine_portal.kind == 'LINK' and obj.blendermine_portal.link == portal.link]
            column.label(text=tr("Relié à ", "Linked to ") + ", ".join(others[:3]) if others else tr("L'autre portail peut être dans une autre scène", "The other portal may be in another scene"), icon='LINKED' if others else 'INFO')
        else:
            column.prop(portal, "dimension", text=tr("Dimension", "Dimension"))
            if portal.dimension == 'OTHER':
                column.prop(portal, "other", text=tr("Nom", "Name"))
            column.prop(portal, "place", text=tr("Place", "Place"))
            column.prop(portal, "yaw", text=tr("Tourné vers", "Facing"))
        column.prop(portal, "both", text=tr("Des deux côtés", "Both Sides"))
        column.label(text=tr("L'ouverture est sa plus grande face plate", "The opening is its largest flat face"), icon='MESH_PLANE')


CLASSES = (BlenderMinePortal, BLENDERMINE_OT_portal_pair, BLENDERMINE_PT_portal)


def register():
    BLENDERMINE_PT_portal.bl_label = tr("Minecraft : portail", "Minecraft: Portal")
    for cls in CLASSES:
        bpy.utils.register_class(cls)
    bpy.types.Object.blendermine_portal = bpy.props.PointerProperty(type=BlenderMinePortal)


def unregister():
    del bpy.types.Object.blendermine_portal
    for cls in reversed(CLASSES):
        bpy.utils.unregister_class(cls)
