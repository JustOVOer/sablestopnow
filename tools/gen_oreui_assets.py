#!/usr/bin/env python3
"""Generate the Ore UI-derived GUI texture set used by sablestopnow.

Source: OREUI风格界面设计/Ore_UI-ify_v1.1.zip (MIT, by Sodie).
The source PNGs are recoloured by luminance (preserving the original bevel and
alpha) and a small number of project-specific variants are drawn from scratch:
pressed buttons, tree-root rows, tabs, checkboxes, sliders and sketch icons.

Run from the repository root:
    python tools/gen_oreui_assets.py
"""
from __future__ import annotations

import io
import math
import os
import zipfile
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
ZIP = ROOT / "OREUI风格界面设计" / "Ore_UI-ify_v1.1.zip"
OUT = ROOT / "src/main/resources/assets/sablestopnow/textures/gui/oreui"

# ---------------------------------------------------------------------------
# palette
# ---------------------------------------------------------------------------

# luminance -> colour stops (0..255)
# Panel: stays dark so buttons can pop.
PANEL_BLUE = [
    (30, (0x11, 0x17, 0x44)),
    (49, (0x14, 0x1B, 0x58)),
    (72, (0x1A, 0x21, 0x68)),
    (90, (0x23, 0x2B, 0x78)),
    (109, (0x2C, 0x35, 0x8C)),
    (124, (0x4A, 0x56, 0xA8)),
    (255, (0xDC, 0xE4, 0xFF)),
]
# Button: one step brighter than the panel.
BUTTON_BLUE = [
    (30, (0x14, 0x1B, 0x5E)),
    (49, (0x20, 0x28, 0x78)),
    (72, (0x2C, 0x35, 0x8C)),
    (90, (0x36, 0x42, 0x9E)),
    (109, (0x44, 0x51, 0xB2)),
    (124, (0x4A, 0x56, 0xA8)),
    (255, (0xD8, 0xE2, 0xFF)),
]
# Hover: same shape, no bright outer frame, body lifted.
BUTTON_HOVER = [
    (30, (0x1A, 0x21, 0x68)),
    (49, (0x23, 0x2B, 0x78)),
    (72, (0x3A, 0x4A, 0xB0)),
    (90, (0x45, 0x56, 0xC4)),
    (109, (0x55, 0x67, 0xD8)),
    (124, (0x64, 0x76, 0xE0)),
    (255, (0xE8, 0xEE, 0xFF)),
]
# Pressed: sunk, dark.
BUTTON_PRESS = [
    (30, (0x0B, 0x10, 0x33)),
    (49, (0x10, 0x14, 0x3F)),
    (72, (0x16, 0x1C, 0x52)),
    (90, (0x1B, 0x23, 0x64)),
    (109, (0x25, 0x2F, 0x7A)),
    (124, (0x33, 0x40, 0x9A)),
    (255, (0xB9, 0xC8, 0xF0)),
]
BLUE_MUTED = [
    (30, (0x18, 0x1C, 0x3A)),
    (49, (0x21, 0x26, 0x4A)),
    (72, (0x2B, 0x31, 0x5C)),
    (90, (0x34, 0x3B, 0x6C)),
    (109, (0x42, 0x4B, 0x84)),
    (124, (0x50, 0x59, 0x92)),
    (255, (0x9C, 0xA6, 0xC8)),
]
TITLE_BLUE = [
    (30, (0x7D, 0x8E, 0xC9)),
    (49, (0x8F, 0xA0, 0xD8)),
    (72, (0xAF, 0xC0, 0xF2)),
    (90, (0xC2, 0xD0, 0xFA)),
    (109, (0xD7, 0xE1, 0xFF)),
    (124, (0xE6, 0xED, 0xFF)),
    (255, (0xFF, 0xFF, 0xFF)),
]
# Whiter than v1 (user feedback #5).
IVORY = [
    (30, (0x6E, 0x6A, 0x60)),
    (49, (0xC8, 0xC3, 0xB6)),
    (72, (0xF2, 0xEF, 0xE6)),
    (90, (0xF8, 0xF6, 0xF0)),
    (109, (0xFC, 0xFB, 0xF7)),
    (124, (0xFF, 0xFF, 0xFF)),
    (255, (0xFF, 0xFF, 0xFF)),
]
IVORY_HOVER = [
    (30, (0x6E, 0x6A, 0x60)),
    (49, (0xD8, 0xD4, 0xC8)),
    (72, (0xFB, 0xFA, 0xF4)),
    (90, (0xFF, 0xFF, 0xFF)),
    (109, (0xFF, 0xFF, 0xFF)),
    (124, (0xFF, 0xFF, 0xFF)),
    (255, (0xFF, 0xFF, 0xFF)),
]
IVORY_SELECTED = [
    (30, (0x4A, 0x56, 0xA8)),
    (49, (0x8F, 0xA0, 0xD8)),
    (72, (0xDC, 0xE6, 0xFF)),
    (90, (0xEC, 0xF2, 0xFF)),
    (109, (0xF6, 0xF9, 0xFF)),
    (124, (0xFF, 0xFF, 0xFF)),
    (255, (0xFF, 0xFF, 0xFF)),
]


def _lut(stops: list[tuple[int, tuple[int, int, int]]]) -> list[tuple[int, int, int]]:
    out = []
    for i in range(256):
        if i <= stops[0][0]:
            out.append(stops[0][1])
            continue
        if i >= stops[-1][0]:
            out.append(stops[-1][1])
            continue
        for (a, ca), (b, cb) in zip(stops, stops[1:]):
            if a <= i <= b:
                t = 0.0 if b == a else (i - a) / (b - a)
                out.append(tuple(round(ca[k] + (cb[k] - ca[k]) * t) for k in range(3)))
                break
    return out


def recolor(img: Image.Image, stops) -> Image.Image:
    img = img.convert("RGBA")
    lut = _lut(stops)
    out = Image.new("RGBA", img.size, (0, 0, 0, 0))
    src = img.load()
    dst = out.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = src[x, y]
            if a == 0:
                continue
            lum = round((r * 299 + g * 587 + b * 114) / 1000)
            nr, ng, nb = lut[lum]
            dst[x, y] = (nr, ng, nb, a)
    return out


def save(img: Image.Image, name: str) -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    img.save(OUT / name, optimize=True)


def source(name: str) -> Image.Image:
    with zipfile.ZipFile(ZIP) as z:
        return Image.open(io.BytesIO(z.read(name))).convert("RGBA")


# ---------------------------------------------------------------------------
# derived Ore UI widgets
# ---------------------------------------------------------------------------

def buttons() -> None:
    base = source("assets/minecraft/textures/gui/sprites/widget/button.png")
    disabled = source("assets/minecraft/textures/gui/sprites/widget/button_disabled.png")

    # normal = brighter than the panel; hover = same shape, body lifted, no bright frame.
    save(recolor(base, BUTTON_BLUE), "button_normal.png")
    save(recolor(base, BUTTON_HOVER), "button_hover.png")
    save(recolor(disabled, BLUE_MUTED), "button_disabled.png")
    # kept for old call sites / fallback; toggles now use pressed instead.
    save(recolor(base, BUTTON_HOVER), "button_active.png")
    # Pressed = vertically flipped normal (top shadow / bottom highlight) + dark ramp.
    save(recolor(base.transpose(Image.Transpose.FLIP_TOP_BOTTOM), BUTTON_PRESS), "button_pressed.png")

    # Panels stay darker; buttons pop.
    save(recolor(base, PANEL_BLUE), "panel.png")
    save(recolor(base, BUTTON_PRESS), "panel_dark.png")
    save(recolor(base, TITLE_BLUE), "title.png")


def inputs() -> None:
    base = source("assets/minecraft/textures/gui/sprites/widget/text_field.png")
    focused = source("assets/minecraft/textures/gui/sprites/widget/text_field_highlighted.png")
    save(recolor(base, BUTTON_PRESS), "input_normal.png")
    save(recolor(focused, PANEL_BLUE), "input_focused.png")


def tabs() -> None:
    base = source("assets/minecraft/textures/gui/sprites/widget/button.png")
    inactive = base.resize((64, 16), Image.Resampling.NEAREST)
    save(recolor(inactive, BUTTON_BLUE), "tab_inactive.png")

    # Active: derived from the original button texture, recoloured ivory.
    active = base.resize((64, 16), Image.Resampling.NEAREST)
    save(recolor(active, IVORY), "tab_active.png")

    # 45-degree upward arrow (base 10, height 5), 3D bevel, no separator.
    arrow = Image.new("RGBA", (11, 6), (0, 0, 0, 0))
    d = ImageDraw.Draw(arrow)
    d.polygon([(5, 0), (10, 5), (0, 5)], fill=(0x6E, 0x6A, 0x60, 255))
    d.polygon([(5, 1), (9, 5), (1, 5)], fill=(0xF2, 0xEF, 0xE6, 255))
    d.line((2, 5, 8, 5), fill=(0xFB, 0xFA, 0xF4, 255))
    d.line((4, 2, 5, 1), fill=(0xFF, 0xFF, 0xFF, 255))
    d.line((5, 1, 6, 2), fill=(0xFF, 0xFF, 0xFF, 255))
    save(arrow, "tab_arrow_up.png")


def tree_roots() -> None:
    # Start from the original button bevel (user: all ivory elements must be button variants).
    base = source("assets/minecraft/textures/gui/sprites/widget/button.png").resize((64, 12), Image.Resampling.NEAREST)
    for name, stops, body, light, dark, line, edge in (
            ("tree_root_normal.png", IVORY, (0xF2, 0xEF, 0xE6), (0xFC, 0xFB, 0xF7), (0xC8, 0xC3, 0xB6), (0xA8, 0xA8, 0xA8), (0x6E, 0x6A, 0x60)),
            ("tree_root_hover.png", IVORY_HOVER, (0xFB, 0xFA, 0xF4), (0xFF, 0xFF, 0xFF), (0xD8, 0xD4, 0xC8), (0xC0, 0xBC, 0xB0), (0x6E, 0x6A, 0x60)),
            ("tree_root_selected.png", IVORY_SELECTED, (0xDC, 0xE6, 0xFF), (0xF6, 0xF9, 0xFF), (0x8F, 0xA0, 0xD8), (0x8F, 0xA0, 0xD8), (0x4A, 0x56, 0xA8)),
    ):
        img = recolor(base, stops)
        d = ImageDraw.Draw(img)
        # Clear the old right-edge framing; body ends at x=56, then a continuous
        # 45-degree cap from x=57 to the tip at x=63. No vertical separator line.
        d.rectangle((57, 0, 63, 11), fill=(0, 0, 0, 0))
        d.polygon([(57, 0), (63, 6), (57, 12)], fill=body)
        # Fill the base column with the same body colour (invisible seam).
        d.line((57, 0, 57, 11), fill=body)
        # outer outline: only the body top/bottom/left and the two cap slopes
        d.line((0, 0, 57, 0), fill=edge)
        d.point((57, 0), fill=edge)
        d.line((0, 11, 56, 11), fill=edge)
        d.line((0, 0, 0, 11), fill=edge)
        d.line((57, 0, 63, 6), fill=light)
        d.line((63, 6, 57, 11), fill=dark)
        # recessed inner lines: left + top, continuing into the arrow cap
        d.line((3, 2, 56, 2), fill=line)
        d.line((57, 2, 61, 6), fill=line)
        d.line((3, 2, 3, 10), fill=line)
        d.line((3, 1, 56, 1), fill=light)
        save(img, name)


def checkboxes() -> None:
    # The pack checkbox is a diamond. Rotate 45 degrees first (becomes an
    # axis-aligned square), crop, then downscale to our 12x12 size.
    for name, src in (
            ("checkbox_off.png", "checkbox.png"),
            ("checkbox_on.png", "checkbox_selected.png"),
            ("checkbox_hover.png", "checkbox_highlighted.png"),
            ("checkbox_on_hover.png", "checkbox_selected_highlighted.png"),
    ):
        img = source("assets/minecraft/textures/gui/sprites/widget/" + src).convert("RGBA")
        rot = img.rotate(45, expand=True, resample=Image.Resampling.BICUBIC)
        bbox = rot.getbbox()
        if bbox:
            rot = rot.crop(bbox)
        # Rotation anti-aliases the diamond edge; threshold alpha so the
        # checkbox stays crisp on the dark blue panel.
        alpha = rot.getchannel("A").point(lambda v: 255 if v >= 128 else 0)
        rot.putalpha(alpha)
        rot = rot.resize((12, 12), Image.Resampling.NEAREST)
        save(rot, name)


def switches() -> None:
    # Literal pack switch textures (26x14), as requested.
    save(source("assets/minecraft/textures/gui/sprites/icon/toggle_off.png"), "switch_off.png")
    save(source("assets/minecraft/textures/gui/sprites/icon/toggle_on.png"), "switch_on.png")


def sliders() -> None:
    # Use the pack's widget slider bar/handle (200x20 / 8x20), including the
    # highlighted variants for hover/drag.
    track = source("assets/minecraft/textures/gui/sprites/widget/slider.png")
    track_hot_src = source("assets/minecraft/textures/gui/sprites/widget/slider_highlighted.png")
    handle = source("assets/minecraft/textures/gui/sprites/widget/slider_handle.png")
    handle_hot_src = source("assets/minecraft/textures/gui/sprites/widget/slider_handle_highlighted.png")
    track_hot = recolor(track_hot_src, BUTTON_HOVER)
    handle_hot = recolor(handle_hot_src, IVORY_HOVER)
    save(track, "slider_track.png")
    save(track_hot, "slider_track_highlighted.png")
    save(recolor(track_hot_src, BUTTON_HOVER), "slider_fill.png")
    save(recolor(track_hot_src, BUTTON_HOVER), "slider_fill_highlighted.png")
    save(recolor(handle, IVORY), "slider_handle.png")
    save(handle_hot, "slider_handle_highlighted.png")


def scrollbars() -> None:
    track = Image.new("RGBA", (6, 32), (0, 0, 0, 0))
    d = ImageDraw.Draw(track)
    d.rectangle((0, 0, 5, 31), fill=(0x11, 0x17, 0x44, 255), outline=(0x2C, 0x37, 0x8C, 255))
    save(track, "scroll_track.png")

    thumb = Image.new("RGBA", (6, 32), (0, 0, 0, 0))
    d = ImageDraw.Draw(thumb)
    d.rectangle((0, 0, 5, 31), fill=(0x3A, 0x6F, 0xD8, 255), outline=(0x8F, 0xA0, 0xD8, 255))
    d.line((1, 1, 1, 30), fill=(0xDC, 0xE4, 0xFF, 200))
    save(thumb, "scroll_thumb.png")


def chevrons() -> None:
    for name, points in (
            ("chevron_down.png", [(0, 0), (4, 4), (8, 0)]),
            ("chevron_up.png", [(0, 4), (4, 0), (8, 4)]),
            ("chevron_right.png", [(0, 0), (4, 4), (0, 8)]),
    ):
        size = (9, 5) if name != "chevron_right.png" else (5, 9)
        img = Image.new("RGBA", size, (0, 0, 0, 0))
        d = ImageDraw.Draw(img)
        d.line(points, fill=(0xDC, 0xE4, 0xFF, 255), width=1)
        save(img, name)

    # Crisp native-size small chevron for the tree (no downscale blur).
    small = Image.new("RGBA", (7, 4), (0, 0, 0, 0))
    d = ImageDraw.Draw(small)
    d.line([(0, 0), (3, 3), (6, 0)], fill=(0xDC, 0xE4, 0xFF, 255), width=1)
    save(small, "chevron_small.png")


# ---------------------------------------------------------------------------
# sketch primitive icons (drawn from scratch, Ore UI line style)
# ---------------------------------------------------------------------------

WHITE = (0xF5, 0xF7, 0xFF, 255)
BLUE_LINE = (0xAF, 0xC0, 0xF2, 255)
SHADOW = (0x11, 0x17, 0x44, 255)


def _icon() -> tuple[Image.Image, ImageDraw.ImageDraw]:
    # 20x20 native size: 1px lines stay crisp at the button's 20px icon size.
    img = Image.new("RGBA", (20, 20), (0, 0, 0, 0))
    return img, ImageDraw.Draw(img)


def sketch_icons() -> None:
    # select: 1px cursor arrow
    img, d = _icon()
    pts = [(4, 2), (4, 15), (8, 11), (10, 17), (12, 16), (10, 10), (15, 10)]
    d.polygon(pts, fill=(0x1A, 0x21, 0x68, 255), outline=WHITE)
    save(img, "sketch_select.png")

    # line: diagonal + endpoint squares
    img, d = _icon()
    d.line((3, 16, 16, 4), fill=WHITE, width=1)
    for x, y in ((3, 16), (16, 4)):
        d.rectangle((x - 1, y - 1, x + 1, y + 1), outline=BLUE_LINE)
    save(img, "sketch_line.png")

    # rectangle: 1px outline + corner nodes
    img, d = _icon()
    d.rectangle((3, 4, 16, 15), outline=WHITE)
    for x, y in ((3, 4), (16, 4), (3, 15), (16, 15)):
        d.rectangle((x - 1, y - 1, x + 1, y + 1), fill=BLUE_LINE)
    save(img, "sketch_rectangle.png")

    # circle: 1px outline + centre
    img, d = _icon()
    d.ellipse((3, 3, 16, 16), outline=WHITE)
    d.rectangle((9, 9, 10, 10), fill=BLUE_LINE)
    save(img, "sketch_circle.png")

    # arc: 1px arc + endpoints/centre
    img, d = _icon()
    d.arc((3, 4, 16, 17), 200, 340, fill=WHITE, width=1)
    d.rectangle((9, 16, 10, 17), fill=BLUE_LINE)
    d.rectangle((2, 10, 3, 11), fill=BLUE_LINE)
    d.rectangle((16, 10, 17, 11), fill=BLUE_LINE)
    save(img, "sketch_arc.png")

    # bezier: 1px curve + four nodes
    img, d = _icon()
    d.line([(3, 16), (7, 4), (13, 15), (17, 4)], fill=WHITE, width=1)
    for x, y in ((3, 16), (7, 4), (13, 15), (17, 4)):
        d.rectangle((x - 1, y - 1, x + 1, y + 1), outline=BLUE_LINE)
    save(img, "sketch_bezier.png")

    # construction: dashed line + axis cross
    img, d = _icon()
    for i in range(0, 14, 4):
        d.line((3 + i, 16 - i, 5 + i, 14 - i), fill=WHITE, width=1)
    d.line((10, 3, 10, 17), fill=BLUE_LINE, width=1)
    d.line((3, 10, 17, 10), fill=BLUE_LINE, width=1)
    save(img, "sketch_construction.png")


def feature_sheets() -> None:
    """Redraw three animated top-bar icons with crisp 1px lines (18x18 frames)."""
    out = ROOT / "src/main/resources/assets/sablestopnow/textures/gui/feature"
    out.mkdir(parents=True, exist_ok=True)
    gold = (0xFF, 0xD2, 0x5A, 255)

    def frame(kind: str, i: int) -> Image.Image:
        img = Image.new("RGBA", (18, 18), (0, 0, 0, 0))
        d = ImageDraw.Draw(img)
        t = i / 24.0
        if kind == "trigger":
            # expanding force ring + four inward ticks + centre point
            r = 2.0 + 5.5 * (0.5 - 0.5 * math.cos(2.0 * math.pi * t))
            d.ellipse((9 - r, 9 - r, 9 + r, 9 + r), outline=BLUE_LINE)
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                d.line((9 + dx * 6, 9 + dy * 6, 9 + dx * 7, 9 + dy * 7), fill=WHITE)
            d.rectangle((8, 8, 9, 9), fill=gold)
        elif kind == "animation":
            # a ball looping around a 1px track
            cx, cy, rr = 9.0, 9.0, 5.5
            bx = cx + rr * math.cos(2.0 * math.pi * t)
            by = cy + rr * math.sin(2.0 * math.pi * t)
            d.ellipse((cx - rr, cy - rr, cx + rr, cy + rr), outline=BLUE_LINE)
            d.rectangle((round(bx) - 1, round(by) - 1, round(bx), round(by)), fill=WHITE)
            d.line((9, 9, round(bx), round(by)), fill=gold)
        else:
            # a capital A + blinking text caret
            d.line((5, 14, 9, 4, 13, 14), fill=WHITE)
            d.line((6, 10, 12, 10), fill=BLUE_LINE)
            if (i // 4) % 2 == 0:
                d.line((15, 4, 15, 14), fill=gold)
        return img

    for kind in ("trigger", "animation", "text"):
        sheet = Image.new("RGBA", (18 * 24, 18), (0, 0, 0, 0))
        for i in range(24):
            sheet.alpha_composite(frame(kind, i), (i * 18, 0))
        sheet.save(out / (kind + ".png"), optimize=True)


def main() -> None:
    if not ZIP.exists():
        raise SystemExit(f"missing resource pack: {ZIP}")
    buttons()
    inputs()
    tabs()
    tree_roots()
    checkboxes()
    switches()
    sliders()
    scrollbars()
    chevrons()
    sketch_icons()
    feature_sheets()
    print(f"wrote Ore UI textures to {OUT}")


if __name__ == "__main__":
    main()
