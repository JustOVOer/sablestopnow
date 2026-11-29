"""Render a SolidMesh OBJ with every triangle edge highlighted.

red   = open boundary edge (edge count == 1, a crack)
orange= non-manifold edge (count > 2)
green = shared edge (count == 2)

Usage:
  python tools/render_wire.py <obj> <tex> <out> [size] [view] [zoomx0,y0,x1,y1]
"""
import sys, math
from collections import Counter
import numpy as np
from PIL import Image
from render_obj_textured import load_obj
from render_debug import setup


def raster_tri(img, zbuf, SX, SY, Z, vi, size, color):
    xs = np.array([SX[i] for i in vi])
    ys = np.array([SY[i] for i in vi])
    xmin = max(0, int(math.floor(xs.min())))
    xmax = min(size - 1, int(math.ceil(xs.max())))
    ymin = max(0, int(math.floor(ys.min())))
    ymax = min(size - 1, int(math.ceil(ys.max())))
    if xmax < xmin or ymax < ymin:
        return
    den = (ys[1] - ys[2]) * (xs[0] - xs[2]) + (xs[2] - xs[1]) * (ys[0] - ys[2])
    if abs(den) < 1e-9:
        return
    px = np.arange(xmin, xmax + 1) + 0.5
    py = np.arange(ymin, ymax + 1) + 0.5
    PX, PY = np.meshgrid(px, py)
    w0 = ((ys[1] - ys[2]) * (PX - xs[2]) + (xs[2] - xs[1]) * (PY - ys[2])) / den
    w1 = ((ys[2] - ys[0]) * (PX - xs[2]) + (xs[0] - xs[2]) * (PY - ys[2])) / den
    w2 = 1.0 - w0 - w1
    mask = (w0 >= -1e-9) & (w1 >= -1e-9) & (w2 >= -1e-9)
    if not mask.any():
        return
    depth = w0 * Z[vi[0]] + w1 * Z[vi[1]] + w2 * Z[vi[2]]
    zs = zbuf[ymin:ymax + 1, xmin:xmax + 1]
    upd = mask & (depth > zs)
    if upd.any():
        zs[upd] = depth[upd]
        img[ymin:ymax + 1, xmin:xmax + 1][upd] = color


def draw_line(img, zbuf, SX, SY, Z, a, b, size, color, bias=2e-3):
    x0, y0 = SX[a], SY[a]
    x1, y1 = SX[b], SY[b]
    z0, z1 = Z[a], Z[b]
    steps = max(2, int(np.hypot(x1 - x0, y1 - y0)) + 1)
    for s in range(steps + 1):
        t = s / steps
        x = int(round(x0 + (x1 - x0) * t))
        y = int(round(y0 + (y1 - y0) * t))
        if not (0 <= x < size and 0 <= y < size):
            continue
        z = z0 + (z1 - z0) * t + bias
        if z >= zbuf[y, x] - 1e-9:
            zbuf[y, x] = z
            # 1px wide + 4-neighbour so lines survive downscale
            img[y, x] = color
            if 0 <= y + 1 < size:
                img[y + 1, x] = color
            if 0 <= x + 1 < size:
                img[y, x + 1] = color


def main(obj, tex, out, size=1600, view=(0.75, 0.9, 0.6)):
    V, VT, F = load_obj(obj)
    T = np.asarray(Image.open(tex).convert('RGBA'))
    th, tw = T.shape[:2]
    L, SX, SY, Z, f = setup(V, size, view)
    light = np.array([0.35, 0.75, 0.55])
    light /= np.linalg.norm(light)
    img = np.zeros((size, size, 3), np.float32) + 15
    zbuf = np.full((size, size), -1e30, np.float32)
    for vi, tidx in F:
        p0, p1, p2 = V[vi[0]], V[vi[1]], V[vi[2]]
        nn = np.cross(p1 - p0, p2 - p0)
        ln = np.linalg.norm(nn)
        if ln < 1e-12:
            continue
        nn /= ln
        xs = np.array([SX[i] for i in vi])
        ys = np.array([SY[i] for i in vi])
        xmin = max(0, int(math.floor(xs.min())))
        xmax = min(size - 1, int(math.ceil(xs.max())))
        ymin = max(0, int(math.floor(ys.min())))
        ymax = min(size - 1, int(math.ceil(ys.max())))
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
        u = (w0 * VT[tidx[0], 0] + w1 * VT[tidx[1], 0] + w2 * VT[tidx[2], 0]) % 1.0
        v = (w0 * VT[tidx[0], 1] + w1 * VT[tidx[1], 1] + w2 * VT[tidx[2], 1]) % 1.0
        tx = np.clip((u * (tw - 1)).astype(np.int32), 0, tw - 1)
        ty = np.clip(((1 - v) * (th - 1)).astype(np.int32), 0, th - 1)
        col = T[ty, tx].astype(np.float32)[:, :, :3] / 255.0
        sh = 0.55 + 0.45 * max(0.0, float(nn @ light))
        rgb = col * (sh * 1.6 * 255.0)
        zs = zbuf[ymin:ymax + 1, xmin:xmax + 1]
        upd = mask & (depth > zs)
        if upd.any():
            zs[upd] = depth[upd]
            img[ymin:ymax + 1, xmin:xmax + 1][upd] = rgb[upd]

    # ---- welded topology: edge counts ----
    q = np.round(V - V[0], 4)
    rep = {}
    rep_of = np.empty(len(V), np.int64)
    rep_vert = {}
    for i, p in enumerate(q):
        k = (p[0], p[1], p[2])
        r = rep.get(k)
        if r is None:
            r = len(rep)
            rep[k] = r
            rep_vert[r] = i
        rep_of[i] = r
    tri = np.array([f[0] for f in F], np.int64)
    T3 = rep_of[tri]
    ec = Counter()
    for t in T3:
        for a, b in ((t[0], t[1]), (t[1], t[2]), (t[2], t[0])):
            ec[(min(a, b), max(a, b))] += 1
    bnd = [e for e, c in ec.items() if c == 1]
    nm = [e for e, c in ec.items() if c > 2]
    print(f'verts={len(V)} tris={len(F)} edges={len(ec)} boundary={len(bnd)} nonManifold={len(nm)}')

    for e, c in ec.items():
        a, b = e
        color = np.array([255, 30, 30], np.float32) if c == 1 else (
            np.array([255, 165, 0], np.float32) if c > 2 else np.array([40, 220, 90], np.float32))
        draw_line(img, zbuf, SX, SY, Z, rep_vert[a], rep_vert[b], size, color)

    Image.fromarray(np.clip(img, 0, 255).astype(np.uint8)).save(out)
    print('wrote', out, size)


if __name__ == '__main__':
    view = tuple(float(x) for x in sys.argv[5].split(',')) if len(sys.argv) > 5 else (0.75, 0.9, 0.6)
    main(sys.argv[1], sys.argv[2], sys.argv[3],
         int(sys.argv[4]) if len(sys.argv) > 4 else 1600, view)
