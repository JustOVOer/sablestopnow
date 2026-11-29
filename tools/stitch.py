"""Offline mesh stitcher: close geometric cracks (open edges) in a SolidMesh OBJ.

Strategy, repeated until the boundary edge count stops dropping:
  1. weld vertices by position (tolerance grows);
  2. for every boundary vertex, snap it onto the nearest non-incident edge
     (this closes T-junctions AND small parallel gaps);
  3. split every edge at vertices lying on it;
  4. weld again.

Usage: python tools/stitch.py <in.obj> <out.obj> [snap]
Prints boundary/non-manifold counts after every pass.
"""
import sys
from collections import Counter, defaultdict
import numpy as np


def load(path):
    V, VT, F, FT = [], [], [], []
    for line in open(path, 'r', encoding='utf-8', errors='replace'):
        p = line.split()
        if not p:
            continue
        if p[0] == 'v':
            V.append([float(x) for x in p[1:4]])
        elif p[0] == 'vt':
            VT.append([float(x) for x in p[1:3]])
        elif p[0] == 'f':
            vi, ti = [], []
            for tok in p[1:]:
                q = tok.split('/')
                vi.append(int(q[0]) - 1)
                ti.append(int(q[1]) - 1 if len(q) > 1 and q[1] else -1)
            for k in range(1, len(vi) - 1):
                F.append([vi[0], vi[k], vi[k + 1]])
                FT.append([ti[0], ti[k], ti[k + 1]])
    return np.array(V, float), (np.array(VT, float) if VT else None), np.array(F, np.int64), np.array(FT, np.int64)


def write(path, V, VT, F, FT):
    with open(path, 'w', encoding='utf-8') as f:
        f.write('# stitched\n')
        for p in V:
            f.write('v %.9f %.9f %.9f\n' % (p[0], p[1], p[2]))
        if VT is not None:
            for p in VT:
                f.write('vt %.9f %.9f\n' % (p[0], p[1]))
        for tri, ti in zip(F, FT):
            if VT is not None:
                f.write('f %d/%d %d/%d %d/%d\n' % (
                    tri[0] + 1, ti[0] + 1, tri[1] + 1, ti[1] + 1, tri[2] + 1, ti[2] + 1))
            else:
                f.write('f %d %d %d\n' % (tri[0] + 1, tri[1] + 1, tri[2] + 1))


def weld(V, F, FT, tol):
    q = np.round(V / tol).astype(np.int64)
    rep = {}
    order = []
    remap = np.empty(len(V), np.int64)
    for i, k in enumerate(map(tuple, q)):
        r = rep.get(k)
        if r is None:
            r = len(order)
            rep[k] = r
            order.append(i)
        remap[i] = r
    NV = V[np.array(order, np.int64)]
    nf, nft = [], []
    for tri, ti in zip(F, FT):
        a, b, c = remap[tri]
        if a == b or b == c or c == a:
            continue
        nf.append([a, b, c])
        nft.append(ti)
    return NV, np.array(nf, np.int64).reshape(-1, 3), np.array(nft, np.int64).reshape(-1, 3)


def edges_of(F):
    e = Counter()
    for t in F:
        for a, b in ((t[0], t[1]), (t[1], t[2]), (t[2], t[0])):
            e[(min(a, b), max(a, b))] += 1
    return e


def stats(F):
    e = edges_of(F)
    b = sum(1 for c in e.values() if c == 1)
    nm = sum(1 for c in e.values() if c > 2)
    return b, nm


def build_edge_grid(V, F, cell):
    grid = defaultdict(list)
    edges = set()
    for t in F:
        for a, b in ((t[0], t[1]), (t[1], t[2]), (t[2], t[0])):
            k = (min(a, b), max(a, b))
            if k in edges:
                continue
            edges.add(k)
            lo = np.minimum(V[a], V[b]) - cell
            hi = np.maximum(V[a], V[b]) + cell
            for cx in range(int(np.floor(lo[0] / cell)), int(np.floor(hi[0] / cell)) + 1):
                for cy in range(int(np.floor(lo[1] / cell)), int(np.floor(hi[1] / cell)) + 1):
                    for cz in range(int(np.floor(lo[2] / cell)), int(np.floor(hi[2] / cell)) + 1):
                        grid[(cx, cy, cz)].append(k)
    return grid, edges


def closest_on_seg(p, a, b):
    ab = b - a
    l2 = float(ab @ ab)
    if l2 < 1e-18:
        return a, 0.0, 0.0
    t = float((p - a) @ ab) / l2
    t = max(0.0, min(1.0, t))
    q = a + t * ab
    return q, t, float(np.linalg.norm(p - q))


def main(inp, outp, snap=0.02):
    V, VT, F, FT = load(inp)
    print(f'[in ] verts={len(V)} tris={len(F)} boundary={stats(F)[0]} nonManifold={stats(F)[1]}')
    tol = 1e-5
    prev = None
    for it in range(12):
        V, F, FT = weld(V, F, FT, tol)
        b, nm = stats(F)
        print(f'[it{it:02d}] weld={tol:g} verts={len(V)} tris={len(F)} boundary={b} nonManifold={nm}')
        if b == 0:
            break
        if prev is not None and b >= prev and tol > 0.2:
            break
        prev = b
        # --- snap boundary vertices onto nearby edges ---
        cell = max(snap * 4, 0.05)
        grid, all_edges = build_edge_grid(V, F, cell)
        e = edges_of(F)
        bverts = set()
        for (a, c), cnt in e.items():
            if cnt == 1:
                bverts.add(a)
                bverts.add(c)
        moved = 0
        for v in bverts:
            p = V[v]
            cx, cy, cz = (int(np.floor(p[i] / cell)) for i in range(3))
            best = None
            bestd = snap
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    for dz in (-1, 0, 1):
                        for k in grid.get((cx + dx, cy + dy, cz + dz), ()):
                            if v == k[0] or v == k[1]:
                                continue
                            q, t, d = closest_on_seg(p, V[k[0]], V[k[1]])
                            if d < bestd and 1e-6 < t < 1 - 1e-6:
                                bestd = d
                                best = q
            if best is not None:
                V[v] = best
                moved += 1
        print(f'        snapped {moved} boundary verts (tol {snap:g})')
        # --- split edges at vertices lying on them ---
        # rebuild grid after movement
        grid, all_edges = build_edge_grid(V, F, cell)
        verts_by_cell = defaultdict(list)
        for i, p in enumerate(V):
            verts_by_cell[(int(np.floor(p[0] / cell)), int(np.floor(p[1] / cell)),
                           int(np.floor(p[2] / cell)))].append(i)
        splits = defaultdict(list)   # edge -> [vertices]
        tol_on = max(tol * 2, 2e-4)
        seen = set()
        for (a, b) in all_edges:
            p0, p1 = V[a], V[b]
            lo = np.minimum(p0, p1) - cell
            hi = np.maximum(p0, p1) + cell
            cand = set()
            for cx in range(int(np.floor(lo[0] / cell)), int(np.floor(hi[0] / cell)) + 1):
                for cy in range(int(np.floor(lo[1] / cell)), int(np.floor(hi[1] / cell)) + 1):
                    for cz in range(int(np.floor(lo[2] / cell)), int(np.floor(hi[2] / cell)) + 1):
                        cand.update(verts_by_cell.get((cx, cy, cz), ()))
            for v in cand:
                if v == a or v == b:
                    continue
                q, t, d = closest_on_seg(V[v], p0, p1)
                if d <= tol_on and 1e-6 < t < 1 - 1e-6:
                    splits[(a, b)].append((t, v))
        # apply splits
        newF, newFT = [], []
        split_map = {}
        for k, lst in splits.items():
            lst.sort()
            split_map[k] = [v for _, v in lst]
        for tri, ti in zip(F, FT):
            # ensure every edge's split vertices are included in order
            poly_v, poly_t = [], []
            for idx in range(3):
                a = tri[idx]
                b = tri[(idx + 1) % 3]
                ta = ti[idx]
                tb = ti[(idx + 1) % 3]
                poly_v.append(a)
                poly_t.append(ta)
                keyk = (min(a, b), max(a, b))
                vs = split_map.get(keyk)
                if not vs:
                    continue
                if keyk == (a, b):
                    order = vs
                else:
                    order = list(reversed(vs))
                for v in order:
                    poly_v.append(v)
                    poly_t.append(ti[idx])  # UV of the starting corner (approx)
            if len(poly_v) == 3:
                newF.append(poly_v)
                newFT.append(poly_t)
            else:
                for i in range(1, len(poly_v) - 1):
                    newF.append([poly_v[0], poly_v[i], poly_v[i + 1]])
                    newFT.append([poly_t[0], poly_t[i], poly_t[i + 1]])
        F = np.array(newF, np.int64)
        FT = np.array(newFT, np.int64)
        tol = min(0.2, tol * 3)
    V, F, FT = weld(V, F, FT, tol)
    b, nm = stats(F)
    print(f'[out] verts={len(V)} tris={len(F)} boundary={b} nonManifold={nm}')
    write(outp, V, VT, F, FT)


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], float(sys.argv[3]) if len(sys.argv) > 3 else 0.02)
