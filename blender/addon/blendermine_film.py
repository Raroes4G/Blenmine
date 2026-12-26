# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Makes a video of the pictures that the game took of a take (see Montage.java): run by Blender without a window, whose
sequencer writes it. Arguments after --: the folder of the pictures (00001.jpg...), the pictures in a second, the video."""
import os
import sys

import bpy

folder, fps, out = sys.argv[sys.argv.index("--") + 1:][:3]
names = sorted(n for n in os.listdir(folder) if n.endswith(".jpg"))
if not names:
    sys.exit(4)
scene = bpy.data.scenes[0]
first = bpy.data.images.load(os.path.join(folder, names[0]))
render = scene.render
render.resolution_x, render.resolution_y, render.resolution_percentage = first.size[0] & ~1, first.size[1] & ~1, 100
render.fps, render.fps_base = int(fps), 1.0
scene.view_settings.view_transform, scene.view_settings.look = 'Standard', 'None'
editor = scene.sequence_editor_create()
strips = editor.strips if hasattr(editor, "strips") else editor.sequences
strip = strips.new_image("Film", os.path.join(folder, names[0]), 1, 1)
for name in names[1:]:
    strip.elements.append(name)
strip.frame_final_duration = len(names)
if hasattr(editor, "strips"):
    scene.frame_start, scene.frame_end = 1, len(names)
settings = render.image_settings
if hasattr(settings, "media_type"):
    settings.media_type = 'VIDEO'
settings.file_format = 'FFMPEG'
render.ffmpeg.format, render.ffmpeg.codec = 'MPEG4', 'H264'
render.ffmpeg.constant_rate_factor, render.ffmpeg.ffmpeg_preset = 'HIGH', 'GOOD'
render.ffmpeg.gopsize = int(fps)
render.use_sequencer, render.use_file_extension, render.use_overwrite = True, False, True
render.filepath = out
bpy.ops.render.render(animation=True)
sys.exit(0 if os.path.exists(out) and os.path.getsize(out) > 0 else 5)
