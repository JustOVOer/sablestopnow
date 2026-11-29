"""Diagnose a SolidMesh OBJ dump: cracks, slanted (curved) tris, UV jumps.

Usage: python tools/analyze_mesh.py build/model-dump/s1_6006d0a9.obj
"""
import sys
from collections import Counter, defaultdict
import numpy as np


def load(path):
    vs, vts, faces = [], [], []
    for line in open(path, 'r', encoding='utf-8', errors='replace'):
        p = line.split()
        if not p:
            continue
        if p[0] == 'v':
            vs.append([float(x) for x in p[1:4]])
        elif p[0] == 'vt':
            vts.append([float(x) for x in p[1:3]])
        elif p[0] == 'f':
            vi, ti = [], []
            for tok in p[1:]:
                q = tok.split('/')
                vi.append(int(q[0]) - 1)
                ti.append(int(q[1]) - 1 if len(q) > 1 and q[1] else -1)
            for k in range(1, len(vi) - 1):
                faces.append(([vi[0], vi[k], vi[k + 1]], [ti[0], ti[k], ti[k + 1]]))
    return np.array(vs, np.float64), np.array(vts, np.float64) if vts else None, faces


def main(path):
    V, VT, F = load(path)
    ref = V[0].copy()
    L = V - ref                      # local coords (2e7 world -> ~0..100)
    tri = np.array([f[0] for f in F], np.int64)
    P = L[tri]                       # (T,3,3)
    n = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0])
    area = np.linalg.norm(n, axis=1) * 0.5
    nz = np.divide(n, np.maximum(area[:, None] * 2.0, 1e-30))
    mx = np.abs(nz).max(axis=1)
    axis_align = mx > 0.999
    slanted = ~axis_align
    print(f'tris={len(F)} verts={len(V)} area={area.sum():.3f}')
    print(f'axis-aligned={axis_align.sum()} slanted(curved/fillet)={slanted.sum()} '
          f'slantedArea={area[slanted].sum():.3f}')
    print(f'micro<1e-8={int((area < 1e-8).sum())} micro<1e-6={int((area < 1e-6).sum())} '
          f'micro<1e-4={int((area < 1e-4).sum())}')

    # --- UV jump per triangle ---
    if VT is not None:
        T = np.array([f[1] for f in F], np.int64)
        ok = (T >= 0).all(axis=1)
        UV = np.zeros((len(F), 3, 2))
        UV[ok] = VT[T[ok]]
        du = UV[:, :, 0].max(axis=1) - UV[:, :, 0].min(axis=1)
        dv = UV[:, :, 1].max(axis=1) - UV[:, :, 1].min(axis=1)
        jump = (du > 0.5) | (dv > 0.5)
        print(f'uvJump(>0.5 tile)={int(jump.sum())} slantedJump={int((jump & slanted).sum())}')
        print('  uv range du p50/p90/max:',
              np.percentile(du, [50, 90, 99]), du.max())

    # --- UV continuity across shared edges (tile-aware) ---
    if VT is not None:
        T = np.array([f[1] for f in F], np.int64)
        ok = (T >= 0).all(axis=1)
        UV = np.zeros((len(F), 3, 2))
        UV[ok] = VT[T[ok]]
        # position key per triangle corner -> uv
        poskey = np.round(L, 5)
        edge_uv = defaultdict(list)
        for ti in range(len(F)):
            for k in range(3):
                a = tuple(poskey[tri[ti, k]])
                b = tuple(poskey[tri[ti, (k + 1) % 3]])
                ea, eb = (a, b) if a <= b else (b, a)
                edge_uv[(ea, eb)].append((tuple(UV[ti, k]), tuple(UV[ti, (k + 1) % 3])))
        seam_edges = 0
        seam_len = 0.0
        for key, lst in edge_uv.items():
            if len(lst) != 2:
                continue
            (u0, u1), (v0, v1) = lst
            # match endpoints (they may be swapped)
            def close(p, q):
                du = (p[0] - q[0]) % 1.0
                dv = (p[1] - q[1]) % 1.0
                du = min(du, 1.0 - du)
                dv = min(dv, 1.0 - dv)
                return du, dv
            du0, dv0 = close(u0, v0)
            du1, dv1 = close(u1, v1)
            du_sw, dv_sw = close(u0, v1)
            du1s, dv1s = close(u1, v0)
            if du_sw + dv_sw + du1s + dv1s < du0 + dv0 + du1 + dv1:
                du0, dv0, du1, dv1 = du_sw, dv_sw, du1s, dv1s
            if max(du0, dv0, du1, dv1) > 0.02:
                seam_edges += 1
                a = np.array(key[0]) + ref
                b = np.array(key[1]) + ref
                seam_len += float(np.linalg.norm(a - b))
        print(f'uvSeamEdges(>0.02 tile)={seam_edges} len={seam_len:.3f}')

    # --- welded topology ---
    q = np.round(L, 3)               # 1e-3 quantisation -> representative keys
    key = q[:, 0] * 1e9 + q[:, 1] * 1e6 + q[:, 2]
    # robust: use dict of tuple
    rep = {}
    rep_of = np.empty(len(L), np.int64)
    for i, p in enumerate(q):
        k = (p[0], p[1], p[2])
        r = rep.get(k)
        if r is None:
            r = len(rep)
            rep[k] = r
        rep_of[i] = r
    T = rep_of[tri]
    # boundary edge counting
    ec = Counter()
    for t in T:
        for a, b in ((t[0], t[1]), (t[1], t[2]), (t[2], t[0])):
            ec[(min(a, b), max(a, b))] += 1
    bnd = [e for e, c in ec.items() if c == 1]
    nonman = sum(1 for c in ec.values() if c > 2)
    print(f'weldedVerts={len(rep)} edges={len(ec)} boundary={len(bnd)} nonManifold={nonman}')

    # cluster boundary edges by shared vertices (union-find)
    parent = {}

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    def union(a, b):
        ra, rb = find(a), find(b)
        if ra != rb:
            parent[rb] = ra

    for v in rep.values():
        parent[v] = v
    for a, b in bnd:
        union(a, b)
    comp = defaultdict(list)
    for a, b in bnd:
        comp[find(a)].append((a, b))
    inv = {r: k for k, r in rep.items()}
    comps = sorted(comp.values(), key=len, reverse=True)
    print(f'boundary components={len(comps)}')
    for ci, edges in enumerate(comps[:8]):
        pts = np.array([inv[v] for e in edges for v in e])
        lo, hi = pts.min(0), pts.max(0)
        lens = np.array([np.linalg.norm(np.array(inv[a]) - np.array(inv[b]))
                         for a, b in edges])
        print(f'  comp{ci}: edges={len(edges)} lenSum={lens.sum():.3f} '
              f'lenMed={np.median(lens):.4f} bbox={np.round(lo, 2)}..{np.round(hi, 2)}')

    # --- slanted triangles spatial extent + where boundary edges sit ---
    if slanted.any():
        sp = P[slanted].reshape(-1, 3)
        print('slanted bbox', np.round(sp.min(0), 2), '..', np.round(sp.max(0), 2))
    if bnd:
        bp = np.array([inv[v] for e in bnd for v in e])
        print('boundary bbox', np.round(bp.min(0), 2), '..', np.round(bp.max(0), 2))


if __name__ == '__main__':
    main(sys.argv[1] if len(sys.argv) > 1 else 'build/model-dump/s1_6006d0a9.obj')
