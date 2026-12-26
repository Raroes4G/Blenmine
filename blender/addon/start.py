# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Run by Minecraft with `blender --python start.py`: loads the bridge in this Blender session only.

Nothing is installed in the user's Blender configuration."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import blendermine_bridge  # noqa: E402

blendermine_bridge.register()
