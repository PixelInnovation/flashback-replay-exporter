"""Standalone pure-Python Flashback (.zip and editor_states/<uuid>.json) parser and evaluator.

Allows importing exact Flashback camera paths, FOV, roll, procedural camera shake,
speed ramps, timelapses, freeze frames, sun/time-of-day, timeline markers, and entity/player
trajectories directly into Blender without running Minecraft.
"""

from .evaluator import evaluate_flashback_scene
from .zip_reader import (
    FlashbackRecording,
    find_editor_state_for_zip,
    load_editor_state_json,
    read_flashback_zip,
)

__all__ = [
    "FlashbackRecording",
    "evaluate_flashback_scene",
    "find_editor_state_for_zip",
    "load_editor_state_json",
    "read_flashback_zip",
]
