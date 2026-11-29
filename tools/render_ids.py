"""Render a triangle-id buffer for a SolidMesh OBJ (same camera as render_obj_textured).

Writes <prefix>_ids.png (random colours) and <prefix>_ids.npy (triangle index per pixel, -1 = bg).
Usage: python tools/render_ids.py <obj> <prefix> [size] [view]
"""
import sys
import numpy as np
from PIL import Image
from render_obj_textured import load_obj
from render_debug import setup, raster_tri


def main(obj, prefix, size=1200, view=(0.75, 0.9, 0.6)):
    V, VT, F = load_obj(obj)
    L, SX, SY, Z, f = setup(V, size, view)
    ids = np.full((size, size), -1, np.int32)
    zbuf = np.full((size, size), -1e30, np.float32)
    for ti, (vi, _) in enumerate(F):
        rgb = np.array([ti], np.int32)
        # raster_tri writes with `img[...] = rgb` into a 3-channel buffer; use a 1-channel variant here
        xs = np.array([SX[i] for i in vi])
        ys = np.array([SY[i] for i in vi])
        xmin = max(0, int(np.floor(xs.min())))
        xmax = min(size - 1, int(np.ceil(xs.max())))
        ymin = max(0, int(np.floor(ys.min())))
        ymax = min(size - 1, int(np.ceil(ys.max())))
        if xmax < xmin or ymax < ymin:
            continue
        den = (ys[1] - ys[2]) * (xs[0] - xs[2]) + (xs[2] - xs[1]) * (ys[0] - ys[2])
        if abs(den) < 1e-9:
            continue
        px = np.arange(xmin, xmax + 1) + 0.5
        py = np.arange(ymin, ymax + 1) + 0.5
        PX, PY = np.meshgrid(px, py)
        w0 = ((ys[1] - ys[2]) * (PX - xs[2]) + (xs[2] - xs[1]) * (PY - ys[2])) / den
        w1 = ((ys[2] - ys[0]) * (PX - xs[2]) + (xs[0] - xs[2]) * (PY - ys[2])) / den
        w2 = 1.0 - w0 - w1
        mask = (w0 >= -1e-9) & (w1 >= -1e-9) & (w2 >= -1e-9)
        if not mask.any():
            continue
        depth = w0 * Z[vi[0]] + w1 * Z[vi[1]] + w2 * Z[vi[2]]
        zsub = zbuf[ymin:ymax + 1, xmin:xmax + 1]
        upd = mask & (depth > zsub)
        if upd.any():
            zsub[upd] = depth[upd]
            sub = ids[ymin:ymax + 1, xmin:xmax + 1]
            sub[upd] = ti
    np.save(prefix + '_ids.npy', ids)
    rng = np.random.default_rng(1234)
    palette = rng.integers(40, 255, size=(len(F) + 1, 3), dtype=np.uint8)
    rgb = np.full((size, size, 3), 15, np.uint8)
    m = ids >= 0
    rgb[m] = palette[ids[m]]
    Image.fromarray(rgb).save(prefix + '_ids.png')
    print('wrote', prefix + '_ids.npy/_ids.png', 'faces', len(F))


if __name__ == '__main__':
    view = tuple(float(x) for x in sys.argv[4].split(',')) if len(sys.argv) > 4 else (0.75, 0.9, 0.6)
    main(sys.argv[1], sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 1200, view)
