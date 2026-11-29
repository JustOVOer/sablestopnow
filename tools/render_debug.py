"""Debug renders for a SolidMesh OBJ: normals / UV / open boundary edges.

Usage:
  python tools/render_debug.py <obj> <out-prefix> [size] [view]
Writes <prefix>_norm.png, <prefix>_uv.png, <prefix>_boundary.png
"""
import sys, math
from pathlib import Path
from collections import Counter
import numpy as np
from PIL import Image


def load_obj(path):
    vs, vts, fs = [], [], []
    for line in Path(path).read_text(errors='replace').splitlines():
        if line.startswith('v '):
            vs.append([float(x) for x in line.split()[1:4]])
        elif line.startswith('vt '):
            vts.append([float(x) for x in line.split()[1:3]])
        elif line.startswith('f '):
            vi, ti = [], []
            for tok in line.split()[1:]:
                p = tok.split('/')
                vi.append(int(p[0]) - 1)
                ti.append(int(p[1]) - 1 if len(p) > 1 and p[1] else -1)
            for k in range(1, len(vi) - 1):
                fs.append(([vi[0], vi[k], vi[k + 1]], [ti[0], ti[k], ti[k + 1]]))
    return (np.array(vs, np.float64), np.array(vts, np.float64) if vts else None, fs)


def setup(V, size, view):
    c = (V.min(0) + V.max(0)) / 2
    L = V - c
    radius = np.linalg.norm(L, axis=1).max() or 1.0
    L = L / radius
    f = np.array(view, float)
    f /= np.linalg.norm(f)
    up = np.array([0, 1, 0.0])
    if abs(f.dot(up)) > 0.98:
        up = np.array([0, 0, 1.0])
    right = np.cross(f, up)
    right /= np.linalg.norm(right)
    up2 = np.cross(right, f)
    X = L @ right
    Y = L @ up2
    Z = L @ f
    scale = size * 0.44 / max(np.abs(X).max(), np.abs(Y).max(), 1e-9)
    SX = X * scale + size / 2
    SY = -Y * scale + size / 2
    return L, SX, SY, Z, f


def raster_tri(img, zbuf, SX, SY, Z, idx, size, shade_fn):
    xs = np.array([SX[i] for i in idx])
    ys = np.array([SY[i] for i in idx])
    xmin = max(0, int(math.floor(xs.min())))
    xmax = min(size - 1, int(math.ceil(xs.max())))
    ymin = max(0, int(math.floor(ys.min())))
    ymax = min(size - 1, int(math.ceil(ys.max())))
    if xmax < xmin or ymax < ymin:
        return False
    den = (ys[1] - ys[2]) * (xs[0] - xs[2]) + (xs[2] - xs[1]) * (ys[0] - ys[2])
    if abs(den) < 1e-9:
        return False
    px = np.arange(xmin, xmax + 1) + 0.5
    py = np.arange(ymin, ymax + 1) + 0.5
    PX, PY = np.meshgrid(px, py)
    w0 = ((ys[1] - ys[2]) * (PX - xs[2]) + (xs[2] - xs[1]) * (PY - ys[2])) / den
    w1 = ((ys[2] - ys[0]) * (PX - xs[2]) + (xs[0] - xs[2]) * (PY - ys[2])) / den
    w2 = 1.0 - w0 - w1
    mask = (w0 >= -1e-9) & (w1 >= -1e-9) & (w2 >= -1e-9)
    if not mask.any():
        return False
    depth = w0 * Z[idx[0]] + w1 * Z[idx[1]] + w2 * Z[idx[2]]
    zsub = zbuf[ymin:ymax + 1, xmin:xmax + 1]
    upd = mask & (depth > zsub)
    if upd.any():
        zsub[upd] = depth[upd]
        rgb = shade_fn(idx, w0, w1, w2)
        img[ymin:ymax + 1, xmin:xmax + 1][upd] = rgb
    return True


def main(obj, prefix, size=1200, view=(0.75, 0.9, 0.6)):
    V, VT, F = load_obj(obj)
    L, SX, SY, Z, f = setup(V, size, view)
    tri = np.array([a for a, _ in F], np.int64)
    tti = np.array([b for _, b in F], np.int64)

    # ---- geometric normals (object space) ----
    P0 = V[tri[:, 0]]
    P1 = V[tri[:, 1]]
    P2 = V[tri[:, 2]]
    N = np.cross(P1 - P0, P2 - P0)
    nl = np.linalg.norm(N, axis=1)
    valid = nl > 1e-12
    N[valid] /= nl[valid, None]

    # ---- normal render ----
    img = np.zeros((size, size, 3), np.float32) + 18
    zbuf = np.full((size, size), -1e30, np.float32)
    def shade_norm(idx, w0, w1, w2):
        i = idx[0]
        # which face is this? idx is vertex triple; use first-vertex -> tri map is not direct.
        return None
    # simpler loop
    for ti, (vi, _) in enumerate(F):
        if not valid[ti]:
            continue
        rgb = (N[ti] * 0.5 + 0.5) * 255.0
        raster_tri(img, zbuf, SX, SY, Z, vi, size, lambda idx, w0, w1, w2, c=rgb: c)
    img = np.clip(img, 0, 255).astype(np.uint8)
    Image.fromarray(img).save(prefix + '_norm.png')
    print('wrote', prefix + '_norm.png', 'tris', len(F), 'slanted', int((~(np.abs(N).max(1) > 0.999)).sum()))

    # ---- uv render ----
    if VT is not None:
        img = np.zeros((size, size, 3), np.float32) + 18
        zbuf = np.full((size, size), -1e30, np.float32)
        for ti, (vi, ti_idx) in enumerate(F):
            if not valid[ti] or any(t < 0 for t in ti_idx[:3]):
                continue
            u = VT[ti_idx[:3], 0]
            v = VT[ti_idx[:3], 1]
            # hue-ish: R=fract(u), G=fract(v), B=triangle-wide uv-jump flag
            jump = (u.max() - u.min() > 0.5) or (v.max() - v.min() > 0.5)
            base = np.array([(u.mean() % 1.0) * 255, (v.mean() % 1.0) * 255, 255 if jump else 40])
            # per-vertex gradient via barycentric interpolation is complex here; flat per tri is enough
            rgb = base
            raster_tri(img, zbuf, SX, SY, Z, vi, size,
                       lambda idx, w0, w1, w2, c=rgb: c)
        img = np.clip(img, 0, 255).astype(np.uint8)
        Image.fromarray(img).save(prefix + '_uv.png')
        print('wrote', prefix + '_uv.png')

    # ---- boundary edges overlay ----
    q = np.round(V - V[0], 4)
    rep = {}
    rep_pos = []
    rep_of = np.empty(len(V), np.int64)
    rep_vert = np.empty(len(V), np.int64)
    for i, p in enumerate(q):
        k = (p[0], p[1], p[2])
        r = rep.get(k)
        if r is None:
            r = len(rep)
            rep[k] = r
            rep_pos.append(i)
        rep_of[i] = r
        rep_vert[r] = i
    rep_pos = np.array(rep_pos, np.int64)
    T = rep_of[tri]
    ec = Counter()
    tri_edge = {}
    for ti in range(len(T)):
        t = T[ti]
        for a, b in ((t[0], t[1]), (t[1], t[2]), (t[2], t[0])):
            k = (min(a, b), max(a, b))
            ec[k] += 1
            tri_edge.setdefault(k, ti)
    bnd = [e for e, c in ec.items() if c == 1]
    print('boundary edges', len(bnd), 'nonmanifold', sum(1 for c in ec.values() if c > 2))

    # texture base
    img = np.zeros((size, size, 3), np.float32) + 18
    zbuf = np.full((size, size), -1e30, np.float32)
    for ti, (vi, _) in enumerate(F):
        if not valid[ti]:
            continue
        shade = 0.55 + 0.45 * max(0.0, float(abs(N[ti] @ np.array([0.35, 0.75, 0.55]))))
        c = np.array([200.0, 170.0, 120.0]) * shade
        raster_tri(img, zbuf, SX, SY, Z, vi, size, lambda idx, w0, w1, w2, cc=c: cc)
    # draw boundary edges: sample along edge in screen space
    for a, b in bnd:
        ai = rep_vert[a]
        bi = rep_vert[b]
        x0, y0 = SX[ai], SY[ai]
        x1, y1 = SX[bi], SY[bi]
        steps = max(2, int(np.hypot(x1 - x0, y1 - y0)) + 1)
        for s in range(steps + 1):
            t = s / steps
            x = int(round(x0 + (x1 - x0) * t))
            y = int(round(y0 + (y1 - y0) * t))
            if 0 <= x < size and 0 <= y < size:
                img[y, x] = [255, 40, 40]
    img = np.clip(img, 0, 255).astype(np.uint8)
    Image.fromarray(img).save(prefix + '_boundary.png')
    print('wrote', prefix + '_boundary.png')


if __name__ == '__main__':
    view = tuple(float(x) for x in sys.argv[4].split(',')) if len(sys.argv) > 4 else (0.75, 0.9, 0.6)
    main(sys.argv[1], sys.argv[2],
         int(sys.argv[3]) if len(sys.argv) > 3 else 1200, view)
