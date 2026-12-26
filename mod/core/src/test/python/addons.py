# SPDX-License-Identifier: GPL-3.0-or-later
"""Add-ons in Blender inside Minecraft. Run with a throwaway BLENDER_USER_RESOURCES: it installs things."""
import os
import tempfile
import traceback
import zipfile

import bpy

assert os.environ.get("BLENDER_USER_RESOURCES"), "this would change the real Blender configuration"
CODE = '''
import bpy
bl_info = {"name": "%(name)s", "blender": (2, 80, 0), "category": "Object"}
class OP(bpy.types.Operator):
    bl_idname = "object.%(name)s"
    bl_label = "Raise (%(name)s)"
    bl_options = {'REGISTER', 'UNDO'}
    def execute(self, context):
        context.object.location.z += 1.5
        return {'FINISHED'}
class PANEL(bpy.types.Panel):
    bl_idname = "VIEW3D_PT_%(name)s"
    bl_label = "%(name)s"
    bl_space_type, bl_region_type, bl_category = 'VIEW_3D', 'UI', "Item"
    def draw(self, context):
        self.layout.operator("object.%(name)s")
def register():
    bpy.utils.register_class(OP); bpy.utils.register_class(PANEL)
def unregister():
    bpy.utils.unregister_class(PANEL); bpy.utils.unregister_class(OP)
'''
MANIFEST = '''schema_version = "1.0.0"
id = "bm_extension"
version = "1.0.0"
name = "bm_extension"
tagline = "Test"
maintainer = "Test"
type = "add-on"
blender_version_min = "4.2.0"
license = ["SPDX:GPL-3.0-or-later"]
'''


def check(what, function):
    try:
        print("ADDONS", "ok    " if function() else "FAILED", what, flush=True)
    except Exception:
        traceback.print_exc()
        print("ADDONS FAILED", what, flush=True)


def raised(operator):
    before = bpy.context.scene.objects["Cube"].location.z
    with bpy.context.temp_override(object=bpy.context.scene.objects["Cube"], active_object=bpy.context.scene.objects["Cube"]):
        operator()
    return abs(bpy.context.scene.objects["Cube"].location.z - before - 1.5) < 1e-5


def run():
    window = bpy.context.window_manager.windows[0]
    area = next(a for a in window.screen.areas if a.type == 'VIEW_3D')
    folder = tempfile.mkdtemp()
    legacy = os.path.join(folder, "bm_legacy.py")
    with open(legacy, "w") as file:
        file.write(CODE % {"name": "bm_legacy"})
    extension = os.path.join(folder, "bm_extension.zip")
    with zipfile.ZipFile(extension, "w") as file:
        file.writestr("blender_manifest.toml", MANIFEST)
        file.writestr("__init__.py", CODE % {"name": "bm_extension"})
    with bpy.context.temp_override(window=window, area=area):
        for name in ("node_wrangler", "rigify", "cycles"):
            check("bundled " + name, lambda: bpy.ops.preferences.addon_enable(module=name) == {'FINISHED'} and name in bpy.context.preferences.addons)
        check("legacy add-on installs", lambda: bpy.ops.preferences.addon_install(filepath=legacy) == {'FINISHED'}
              and bpy.ops.preferences.addon_enable(module="bm_legacy") == {'FINISHED'})
        check("legacy add-on works", lambda: raised(bpy.ops.object.bm_legacy))
        check("extension installs", lambda: bpy.ops.extensions.package_install_files(filepath=extension, repo="user_default", enable_on_install=True) == {'FINISHED'})
        check("extension works", lambda: raised(bpy.ops.object.bm_extension))
        area.spaces.active.show_region_ui = True
    print("ADDONS done", flush=True)


bpy.app.timers.register(run, first_interval=3.0)
