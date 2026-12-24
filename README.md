# Flashback & Minecraft Replay Exporter for Blender

Built on [Igrium's Replay Exporter (`mc-world-export`)](https://github.com/Igrium/mc-world-export) (GPL-3.0-or-later), adding **native Moulberry Flashback integration**, **`.replay` v2.3 camera / FOV / speed-ramp / freeze-frame / sky export**, a **standalone direct Flashback `.zip` & `editor_states/<uuid>.json` Blender importer**, and **Blender 4.4–5.2+ Shot Expansion tools**.

## What You Get

1. **Fabric Mod (`build/libs/worldexport-1.6.0.jar`)** — Minecraft `26.3`, Fabric Loader `>=0.19.3`, Java `25`, works with **Flashback `0.50.0`** and/or **Replay Mod**:
   - Adds **`File > Export to Blender (.replay)...`** directly inside Flashback's ImGui menu bar (and `/flashbackexport` client command).
   - Interactive ImGui **Top-Down Bounds Editor** with live chunk map, **Flashback camera-path overlay**, draggable World / Block Updates / Entities bounds, Y-depth sliders, and **Auto-Fit Bounds to Camera Path**.
   - Exports full world geometry, animated block updates, rigged articulated entities/players/skins/armor/held items/block entities, animated texture spritesheets, grass-side overlay shaders, **plus `camera.json` (v2.3)**: exact evaluated camera eye position, quaternion rotation (including roll & procedural `FastNoiseLite` camera shake), vertical FOV, speed ramps, timelapses, freeze frames, world time-of-day, weather, and timeline markers.

2. **Blender 4.4–5.2+ Extension (`build/libs/worldexport_blender-1.6.0.zip`)**:
   - **`File > Import > Minecraft / Flashback Replay (.replay)`**: Full scene import (World, Block Updates, Rigged Entities with OBJ vertex colors preserved, Spritesheets, Grass Overlay, Glint, Camera + 3D Path Curve, Animated Minecraft Sun + Physical Sky, Timeline Markers, and exact `TimeWarpMap` SLERP resampling so entities & block updates freeze and ramp in lockstep with Flashback's camera!).
   - **`File > Import > Flashback Save / Camera (.zip, .json)`** *(No Minecraft needed!)*: Directly parses Flashback's `.zip` (`metadata.json` + `c*.flashback` entity/player trajectories + optional Simple Voice Chat WAV) and `editor_states/<uuid>.json` in pure Python using exact ports of Flashback's Catmull-Rom, Hermite, Cubic Easing, Focal-Length FOV, RealTimeMapping, FreezeSlowdown, and `FastNoiseLite` shake math.
   - **3D Viewport `Flashback` N-Panel (Expand Shot Tools)**:
     - **Extend Camera Past Shot**: Smoothly appends tangent-matched Bezier motion past the end of your Minecraft shot so you can fly the camera outside Minecraft seamlessly.
     - **Add Depth-of-Field Target**: One-click DOF focus empty (snaps & constrains to selected entity/object).
     - **Minecraft Sun & Physical Sky**: One-click Sunrise / Noon / Golden Hour / Night presets (Blender 5.x `MULTIPLE_SCATTERING` / 4.4 `NISHITA`).
     - **Optimize for Minecraft**: Raises Cycles transparent bounces (`>=32`), camera `clip_end` (`5000m`), and sets pixel-crisp `Closest` texture interpolation.

## Building From Source

Requires **Java 25** and **Blender 4.4+** (tested on macOS arm64 with OpenJDK 25 and Blender 5.2.2 LTS):

```bash
./gradlew test build buildAddon
```

Artifacts are written to:
- `build/libs/worldexport-1.6.0.jar` — drop into `.minecraft/mods/` alongside Fabric API and Flashback `0.50.0`.
- `build/libs/worldexport_blender-1.6.0.zip` — install in Blender via **Edit > Preferences > Get Extensions > Install from Disk...**

## License

Licensed under **GPL-3.0-or-later** (see `LICENSE`), preserving attribution to Igrium's `mc-world-export`.
