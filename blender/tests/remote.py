# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Only for the tests: lets Minecraft run Python in Blender. Not part of the mod; passed with -PbmArgs="--python ..."."""
import sys

import bpy


def _install():
    link = sys.modules.get("blendermine_bridge.link")
    if link is None:
        return 0.2

    @link.on("exec")
    def _exec(message, _blob):
        window = bpy.data.window_managers[0].windows[0]
        area = max((a for a in window.screen.areas if a.type == 'VIEW_3D'), key=lambda a: a.width * a.height, default=None)
        with bpy.context.temp_override(window=window, area=area):
            exec(message["code"], {"bpy": bpy, "link": link, "window": window, "area": area, "sys": sys})

    return None


bpy.app.timers.register(_install, persistent=True)
