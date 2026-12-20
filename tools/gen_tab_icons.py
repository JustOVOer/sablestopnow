#!/usr/bin/env python3
"""Generate 3D wireframe animated icons for the top-bar tabs (P5).

Requirement: top-bar tab icons are drawn as 3D shapes, exported as 36x36 frame
sheets with 1px lines, where "1px" means one physical screen pixel (the existing
convention is GUI scale 2: 36px frame -> 18 logical px -> 36 screen px, 1:1).

Outputs 10 horizontal sprite sheets (24 frames each, 864x36):
    textures/gui/tab/<tab>.png          light lines (inactive blue tab)
    textures/gui/tab/<tab>_active.png   dark lines  (active ivory tab)

Only Pillow is required. Run with the workspace Python runtime:
    python tools/gen_tab_icons.py
"""
from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "src/main/resources/assets/sablestopnow/textures/gui/tab"

FRAME = 36
FRAMES = 24
CENTER = FRAME / 2.0
FIT = 13.5  # keep every projected vertex inside the 36px frame with margin

LIGHT = {
    "primary": (0xF5, 0xF7, 0xFF, 255),
    "secondary": (0xAF, 0xC0, 0xF2, 255),
    "accent": (0xFF, 0xD2, 0x5A, 255),
}
DARK = {
    "primary": (0x1A, 0x1A, 0x1A, 255),
    "secondary": (0x3A, 0x4A, 0xB0, 255),
    "accent": (0x9A, 0x6A, 0x00, 255),
}


# ---------------------------------------------------------------------------
# tiny 3D wireframe renderer (no AA, 1px lines)
# ---------------------------------------------------------------------------

def project(p, yaw, pitch, dist=6.0, scale=1.0):
    x, y, z = p
    cy, sy = math.cos(yaw), math.sin(yaw)
    x1 = cy * x + sy * z
    z1 = -sy * x + cy * z
    cp, sp = math.cos(pitch), math.sin(pitch)
    y1 = cp * y - sp * z1
    z2 = sp * y + cp * z1
    f = dist / max(1.0, dist - z2)
    return (x1 * scale * f, -y1 * scale * f)


def box_edges(hx, hy, hz, cx=0.0, cy=0.0, cz=0.0):
    pts = [
        (cx - hx, cy - hy, cz - hz), (cx + hx, cy - hy, cz - hz),
        (cx + hx, cy + hy, cz - hz), (cx - hx, cy + hy, cz - hz),
        (cx - hx, cy - hy, cz + hz), (cx + hx, cy - hy, cz + hz),
        (cx + hx, cy + hy, cz + hz), (cx - hx, cy + hy, cz + hz),
    ]
    idx = [(0, 1), (1, 2), (2, 3), (3, 0), (4, 5), (5, 6), (6, 7), (7, 4),
           (0, 4), (1, 5), (2, 6), (3, 7)]
    return [([pts[a], pts[b]], "secondary") for a, b in idx]


def prism_edges(profile, half_depth, color="primary"):
    """Extrude a 2D profile (x,y) along z; returns front/back rings + side edges."""
    edges = []
    n = len(profile)
    front = [(x, y, -half_depth) for x, y in profile]
    back = [(x, y, half_depth) for x, y in profile]
    for i in range(n):
        j = (i + 1) % n
        edges.append(([front[i], front[j]], color))
        edges.append(([back[i], back[j]], color))
        edges.append(([front[i], back[i]], color))
    return edges


def gear_edges(spin):
    teeth = 6
    verts = []
    for i in range(teeth * 2):
        ang = 2.0 * math.pi * i / (teeth * 2) + spin
        r = 1.0 if i % 2 == 0 else 0.72
        verts.append((r * math.cos(ang), r * math.sin(ang)))
    edges = prism_edges(verts, 0.38, "primary")
    # centre bore rings (slightly lower segment count so 1px lines stay readable)
    for z in (-0.38, 0.38):
        ring = []
        for i in range(10):
            ang = 2.0 * math.pi * i / 10 + spin
            ring.append((0.30 * math.cos(ang), 0.30 * math.sin(ang), z))
        for i in range(10):
            edges.append(([ring[i], ring[(i + 1) % 10]], "secondary"))
    return edges


# ---------------------------------------------------------------------------
# scenes (phase 0..1; Tabs plays sheet ping-pong so motion returns smoothly)
# ---------------------------------------------------------------------------

def scene_part(phase):
    # spinning 3D gear
    return gear_edges(math.radians(60.0) * phase)


def scene_assembly(phase):
    # base plate + moving part sliding onto it + mating axis
    edges = []
    edges += box_edges(0.95, 0.24, 0.68, cx=0.0, cy=-0.55, cz=0.0)
    t = phase * phase * (3.0 - 2.0 * phase)
    bx = 1.35 - 1.0 * t
    edges += box_edges(0.40, 0.52, 0.48, cx=bx, cy=-0.05, cz=0.0)
    # gold mating axis (vertical pin) + a dashed alignment plane hint
    edges.append(([(0.35, -0.95, 0.0), (0.35, 0.75, 0.0)], "accent"))
    edges.append(([(0.35, -0.55, -0.55), (0.35, -0.55, 0.55)], "accent"))
    return edges


def scene_model(phase):
    # L-shaped extruded solid, rotating/tilting in 3D
    profile = [(-0.95, -0.85), (0.85, -0.85), (0.85, -0.10),
               (-0.05, -0.10), (-0.05, 0.90), (-0.95, 0.90)]
    edges = prism_edges(profile, 0.55, "primary")
    # triangulation hint on the top face
    edges.append(([(-0.05, 0.90, -0.55), (0.85, -0.85, -0.55)], "secondary"))
    edges.append(([(-0.05, -0.10, 0.55), (0.85, 0.3, 0.55)], "secondary"))
    return edges


def scene_view(phase):
    # camera body + lens + 3D viewing frustum + small target
    edges = []
    edges += box_edges(0.48, 0.36, 0.34, cx=0.0, cy=0.10, cz=1.75)
    # lens ring in the camera front plane (z = 1.41)
    ring = []
    for i in range(10):
        a = 2.0 * math.pi * i / 10 + phase * math.pi
        ring.append((0.20 * math.cos(a), 0.10 + 0.20 * math.sin(a), 1.40))
    for i in range(10):
        edges.append(([ring[i], ring[(i + 1) % 10]], "primary"))
    # frustum from four lens corners to target rectangle
    lens = [(-0.24, -0.14, 1.40), (0.24, -0.14, 1.40),
            (0.24, 0.34, 1.40), (-0.24, 0.34, 1.40)]
    scale = 0.78 + 0.14 * math.sin(phase * math.pi)
    target = [(-scale, -scale * 0.78, -1.10), (scale, -scale * 0.78, -1.10),
              (scale, scale * 0.78, -1.10), (-scale, scale * 0.78, -1.10)]
    for i in range(4):
        edges.append(([lens[i], target[i]], "secondary"))
    for i in range(4):
        edges.append(([target[i], target[(i + 1) % 4]], "accent"))
    # target point marker
    edges.append(([(0.0, 0.0, -1.10), (0.0, 0.0, -1.10)], "accent"))
    return edges


def scene_debug(phase):
    # 3D wireframe cube with a moving scanning plane and axis
    edges = []
    edges += box_edges(0.95, 0.95, 0.95, 0.0, 0.0, 0.0)
    y = -0.95 + 1.90 * phase
    # scan rectangle + cross grid
    edges.append(([(-0.95, y, -0.95), (0.95, y, -0.95)], "accent"))
    edges.append(([(0.95, y, -0.95), (0.95, y, 0.95)], "accent"))
    edges.append(([(0.95, y, 0.95), (-0.95, y, 0.95)], "accent"))
    edges.append(([(-0.95, y, 0.95), (-0.95, y, -0.95)], "accent"))
    edges.append(([(-0.95, y, 0.0), (0.95, y, 0.0)], "accent"))
    edges.append(([(0.0, y, -0.95), (0.0, y, 0.95)], "accent"))
    # coordinate axes
    edges.append(([(0.0, -1.15, 0.0), (0.0, 1.25, 0.0)], "secondary"))
    return edges


SCENES = {
    # (scene_fn, pitch, yaw_base, yaw_amp)
    "part": (scene_part, 0.55, 0.35, 0.65),
    "assembly": (scene_assembly, 0.58, 0.25, 0.55),
    "model": (scene_model, 0.55, 0.15, 0.70),
    "view": (scene_view, 0.42, 0.10, 0.55),
    "debug": (scene_debug, 0.55, 0.10, 0.50),
}


def render_sheet(name, scene_fn, pitch, yaw_base, yaw_amp, palette):
    # First pass: find a uniform scale that keeps every frame inside the margin.
    frames = []
    for i in range(FRAMES):
        phase = i / (FRAMES - 1)
        yaw = yaw_base + yaw_amp * math.sin(phase * math.pi)
        edges = scene_fn(phase)
        frames.append((yaw, edges))
    max_x = 1e-9
    max_y = 1e-9
    for yaw, edges in frames:
        for pts, _ in edges:
            for p in pts:
                x, y = project(p, yaw, pitch)
                max_x = max(max_x, abs(x))
                max_y = max(max_y, abs(y))
    scale = FIT / max(max_x, max_y)
    sheet = Image.new("RGBA", (FRAME * FRAMES, FRAME), (0, 0, 0, 0))
    for i, (yaw, edges) in enumerate(frames):
        frame = Image.new("RGBA", (FRAME, FRAME), (0, 0, 0, 0))
        d = ImageDraw.Draw(frame)
        for pts, role in edges:
            if len(pts) < 2:
                continue
            xy = []
            for p in pts:
                x, y = project(p, yaw, pitch, scale=scale)
                xy.append((int(round(CENTER + x)), int(round(CENTER + y))))
            for a, b in zip(xy, xy[1:]):
                if a == b:
                    continue
                d.line((a[0], a[1], b[0], b[1]), fill=palette[role], width=1)
        sheet.alpha_composite(frame, (i * FRAME, 0))
    return sheet


def verify(sheet, name):
    if sheet.size != (FRAME * FRAMES, FRAME):
        raise AssertionError(f"{name}: bad sheet size {sheet.size}")
    px = sheet.load()
    for f in range(FRAMES):
        count = 0
        for y in range(FRAME):
            for x in range(FRAME):
                a = px[f * FRAME + x, y][3]
                if a not in (0, 255):
                    raise AssertionError(f"{name}: partial alpha frame {f}")
                if a == 255:
                    count += 1
                    if not (2 <= x <= FRAME - 3 and 2 <= y <= FRAME - 3):
                        raise AssertionError(f"{name}: frame {f} clips at {x},{y}")
        if count < 20:
            raise AssertionError(f"{name}: frame {f} nearly empty ({count})")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, (scene_fn, pitch, yaw_base, yaw_amp) in SCENES.items():
        light = render_sheet(name, scene_fn, pitch, yaw_base, yaw_amp, LIGHT)
        dark = render_sheet(name, scene_fn, pitch, yaw_base, yaw_amp, DARK)
        verify(light, name)
        verify(dark, name + "_active")
        light.save(OUT / f"{name}.png", optimize=True)
        dark.save(OUT / f"{name}_active.png", optimize=True)
    print(f"wrote {len(SCENES) * 2} tab icon sheets to {OUT}")


if __name__ == "__main__":
    main()
