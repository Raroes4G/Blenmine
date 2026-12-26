"""Loaded next to the bridge: the edit a user would make."""
import bpy


def edit():
    if "Ball" not in bpy.data.objects:
        return 0.2
    bpy.data.objects["Ball"].location.z = 3.5
    return None


bpy.app.timers.register(edit, first_interval=3.0, persistent=True)
