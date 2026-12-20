#!/usr/bin/env python3
"""Generate 36x36 x 24-frame animated 3D line icons for part/assembly function buttons.

Matches the model-tab feature button style (vertical 36x44, 18 logical icon px,
36px source frames, 1px lines at GUI scale 2). Only Pillow is required.
"""
from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw

import gen_tab_icons as base

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "src/main/resources/assets/sablestopnow/textures/gui/function"
FRAME = base.FRAME
FRAMES = base.FRAMES
CENTER = base.CENTER


def smooth(t):
    return t * t * (3.0 - 2.0 * t)


def box(hx, hy, hz, cx=0.0, cy=0.0, cz=0.0, color="primary"):
    return [([a, b], color) for a, b in [
        ((cx - hx, cy - hy, cz - hz), (cx + hx, cy - hy, cz - hz)),
        ((cx + hx, cy - hy, cz - hz), (cx + hx, cy + hy, cz - hz)),
        ((cx + hx, cy + hy, cz - hz), (cx - hx, cy + hy, cz - hz)),
        ((cx - hx, cy + hy, cz - hz), (cx - hx, cy - hy, cz - hz)),
        ((cx - hx, cy - hy, cz + hz), (cx + hx, cy - hy, cz + hz)),
        ((cx + hx, cy - hy, cz + hz), (cx + hx, cy + hy, cz + hz)),
        ((cx + hx, cy + hy, cz + hz), (cx - hx, cy + hy, cz + hz)),
        ((cx - hx, cy + hy, cz + hz), (cx - hx, cy - hy, cz + hz)),
        ((cx - hx, cy - hy, cz - hz), (cx - hx, cy - hy, cz + hz)),
        ((cx + hx, cy - hy, cz - hz), (cx + hx, cy - hy, cz + hz)),
        ((cx + hx, cy + hy, cz - hz), (cx + hx, cy + hy, cz + hz)),
        ((cx - hx, cy + hy, cz - hz), (cx - hx, cy + hy, cz + hz)),
    ]]


def line(a, b, role="accent"):
    return [([a, b], role)]


def circle(r, n=14, plane="xz", cy=0.0, phase=0.0):
    pts = []
    for i in range(n):
        a = 2.0 * math.pi * i / n + phase
        if plane == "xz":
            pts.append((r * math.cos(a), cy, r * math.sin(a)))
        else:
            pts.append((r * math.cos(a), cy + r * math.sin(a), 0.0))
    return pts


# ---------------------------------------------------------------------------
# scenes
# ---------------------------------------------------------------------------

def scene_part_new(phase):
    e = []
    # rotating cube
    e += box(0.72, 0.72, 0.72)
    # gold plus centred in front, grows in
    s = 0.28 + 0.34 * math.sin(math.pi * phase)
    z = 0.83
    e += line((-s, 0.0, z), (s, 0.0, z), "accent")
    e += line((0.0, -s, z), (0.0, s, z), "accent")
    return e


def scene_part_library(phase):
    e = []
    # three part blocks on a shelf; selected block lifts up
    heights = [0.46, 0.62, 0.38]
    xs = [-0.66, 0.0, 0.66]
    for i, (x, h) in enumerate(zip(xs, heights)):
        cy = -0.55 + h * 0.5
        color = "primary"
        if i == 1:
            cy += 0.22 * math.sin(math.pi * phase)
            color = "accent"
        e += box(0.24, h * 0.5, 0.34, cx=x, cy=cy, cz=0.0, color=color)
    # shelf bar
    e += line((-0.95, -0.62, 0.0), (0.95, -0.62, 0.0), "secondary")
    e += line((-0.95, -0.62, -0.36), (-0.95, -0.62, 0.36), "secondary")
    e += line((0.95, -0.62, -0.36), (0.95, -0.62, 0.36), "secondary")
    return e


def scene_part_favorites(phase):
    pts = []
    for i in range(10):
        a = math.pi / 2.0 + 2.0 * math.pi * i / 10
        r = 0.88 if i % 2 == 0 else 0.40
        pts.append((r * math.cos(a), r * math.sin(a)))
    e = base.prism_edges(pts, 0.24, "accent")
    # inner hint ring
    ring = []
    for i in range(8):
        a = 2.0 * math.pi * i / 8 + phase * math.pi
        ring.append((0.28 * math.cos(a), 0.28 * math.sin(a), 0.26))
    for i in range(8):
        e.append(([ring[i], ring[(i + 1) % 8]], "secondary"))
    return e


def scene_part_place(phase):
    e = []
    # ground plane square + cross
    y = -0.55
    e += line((-0.80, y, -0.80), (0.80, y, -0.80), "accent")
    e += line((0.80, y, -0.80), (0.80, y, 0.80), "accent")
    e += line((0.80, y, 0.80), (-0.80, y, 0.80), "accent")
    e += line((-0.80, y, 0.80), (-0.80, y, -0.80), "accent")
    e += line((-0.80, y, 0.0), (0.80, y, 0.0), "secondary")
    e += line((0.0, y, -0.80), (0.0, y, 0.80), "secondary")
    # descending cube
    cy = 0.15 + 0.62 * math.sin(math.pi * phase)
    e += box(0.40, 0.40, 0.40, cx=0.0, cy=cy, cz=0.0, color="primary")
    # guide arrow down
    e += line((0.0, y + 0.12, 0.0), (0.0, cy - 0.55, 0.0), "secondary")
    return e


def scene_part_exit(phase):
    e = []
    # door frame
    e += line((-0.80, -0.78, -0.28), (-0.80, 0.78, -0.28), "primary")
    e += line((-0.80, 0.78, -0.28), (0.10, 0.78, -0.28), "primary")
    e += line((0.10, 0.78, -0.28), (0.10, -0.78, -0.28), "primary")
    e += line((0.10, -0.78, -0.28), (-0.80, -0.78, -0.28), "primary")
    e += line((-0.80, -0.78, 0.28), (0.10, -0.78, 0.28), "secondary")
    e += line((0.10, -0.78, 0.28), (0.10, 0.78, 0.28), "secondary")
    e += line((0.10, 0.78, 0.28), (-0.80, 0.78, 0.28), "secondary")
    # arrow sliding out to the right
    t = smooth(phase)
    ax = 0.25 + 0.45 * math.sin(math.pi * phase)
    ay = 0.0
    z = 0.0
    e += line((ax - 0.15, ay, z), (ax + 0.55, ay, z), "accent")
    e += line((ax + 0.30, ay + 0.30, z), (ax + 0.58, ay, z), "accent")
    e += line((ax + 0.30, ay - 0.30, z), (ax + 0.58, ay, z), "accent")
    return e


def scene_mate(phase):
    e = []
    t = smooth(phase)
    left_x = -0.68
    right_x = 0.68 + 0.55 * (1.0 - t)
    e += box(0.42, 0.55, 0.45, cx=left_x, cy=0.0, cz=0.0, color="primary")
    e += box(0.42, 0.55, 0.45, cx=right_x, cy=0.0, cz=0.0, color="primary")
    # gold mating plane/axis
    e += line((0.0, -0.78, -0.60), (0.0, 0.78, -0.60), "accent")
    e += line((0.0, 0.78, -0.60), (0.0, 0.78, 0.60), "accent")
    e += line((0.0, 0.78, 0.60), (0.0, -0.78, 0.60), "accent")
    e += line((0.0, -0.78, 0.60), (0.0, -0.78, -0.60), "accent")
    e += line((-0.80, 0.0, 0.0), (0.80, 0.0, 0.0), "accent")
    return e


def scene_instance_props(phase):
    e = []
    e += box(0.58, 0.58, 0.58, color="primary")
    # orbiting ring
    ring = circle(1.08, n=18, plane="xz", cy=0.0, phase=math.pi * phase)
    for i in range(len(ring)):
        e.append(([ring[i], ring[(i + 1) % len(ring)]], "secondary"))
    # gold corner nodes
    for sx in (-0.58, 0.58):
        for sy in (-0.58, 0.58):
            for sz in (-0.58, 0.58):
                e += line((sx, sy, sz), (sx * 1.12, sy * 1.12, sz * 1.12), "accent")
    return e


SCENES = {
    "part_new": (scene_part_new, 0.48, 0.35, 0.55),
    "part_library": (scene_part_library, 0.52, 0.28, 0.45),
    "part_favorites": (scene_part_favorites, 0.42, 0.50, 0.60),
    "part_place": (scene_part_place, 0.58, 0.30, 0.40),
    "part_exit": (scene_part_exit, 0.46, 0.25, 0.35),
    "mate": (scene_mate, 0.54, 0.25, 0.45),
    "instance_props": (scene_instance_props, 0.48, 0.25, 0.50),
}


def render_sheet(name, scene_fn, pitch, yaw_base, yaw_amp):
    frames = []
    for i in range(FRAMES):
        phase = i / (FRAMES - 1)
        yaw = yaw_base + yaw_amp * math.sin(phase * math.pi)
        frames.append((yaw, scene_fn(phase)))
    max_x = 1e-9
    max_y = 1e-9
    for yaw, edges in frames:
        for pts, _ in edges:
            for p in pts:
                x, y = base.project(p, yaw, pitch)
                max_x = max(max_x, abs(x))
                max_y = max(max_y, abs(y))
    scale = base.FIT / max(max_x, max_y)
    sheet = Image.new("RGBA", (FRAME * FRAMES, FRAME), (0, 0, 0, 0))
    for i, (yaw, edges) in enumerate(frames):
        frame = Image.new("RGBA", (FRAME, FRAME), (0, 0, 0, 0))
        d = ImageDraw.Draw(frame)
        for pts, role in edges:
            if len(pts) < 2:
                continue
            xy = []
            for p in pts:
                x, y = base.project(p, yaw, pitch, scale=scale)
                xy.append((int(round(CENTER + x)), int(round(CENTER + y))))
            for a, b in zip(xy, xy[1:]):
                if a == b:
                    continue
                d.line((a[0], a[1], b[0], b[1]), fill=base.LIGHT[role], width=1)
        sheet.alpha_composite(frame, (i * FRAME, 0))
    return sheet


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, (scene_fn, pitch, yaw_base, yaw_amp) in SCENES.items():
        sheet = render_sheet(name, scene_fn, pitch, yaw_base, yaw_amp)
        base.verify(sheet, name)
        sheet.save(OUT / f"{name}.png", optimize=True)
    print(f"wrote {len(SCENES)} function icon sheets to {OUT}")


if __name__ == "__main__":
    main()
