"""Fast offline stitcher: weld + snap boundary verts to nearby edges + T-split.

Usage: python tools/stitch2.py <in.obj> <out.obj> [snap]
"""
import sys
from collections import Counter, defaultdict
import numpy as np


def load_obj(path):
    V, VT, lines = [], [], []
    for line in open(path, encoding='utf-8', errors='replace'):
        p = line.split()
        if not p:
            continue
        if p[0] == 'v':
            V.append([float(x) for x in p[1:4]])
        elif p[0] == 'vt':
            VT.append([float(x) for x in p[1:3]])
        elif p[0] == 'f':
            vi = [int(t.split('/')[0]) - 1 for t in p[1:]]
            ti = [int(t.split('/')[1]) - 1 if '/' in t and t.split('/')[1] else -1 for t in p[1:]]
            for k in range(1, len(vi) - 1):
                lines.append(([vi[0], vi[k], vi[k + 1]], [ti[0], ti[k], ti[k + 1]]))
    return np.array(V, float), (np.array(VT, float) if VT else None), lines


def weld(V, faces, tol):
    q = np.round((V - V[0]) / tol).astype(np.int64)
    key = (q[:, 0] << 42) ^ (q[:, 1] << 21) ^ q[:, 2]
    uniq, inv = np.unique(key, return_inverse=True)
    rep = np.zeros(len(uniq), np.int64)
    rep[inv] = np.arange(len(V))
    NV = V[rep]
    nf = []
    for vi, ti in faces:
        t = inv[np.array(vi)]
        if t[0] == t[1] or t[1] == t[2] or t[0] == t[2]:
            continue
        nf.append(([int(t[0]), int(t[1]), int(t[2])], ti))
    return NV, nf


def boundary_count(faces):
    ec = Counter()
    for vi, _ in faces:
        for a, b in ((vi[0], vi[1]), (vi[1], vi[2]), (vi[2], vi[0])):
            if a != b:
                ec[(min(a, b), max(a, b))] += 1
    return sum(1 for c in ec.values() if c == 1), sum(1 for c in ec.values() if c > 2)


def seg_dist(px, py, pz, ax, ay, az, bx, by, bz):
    ux, uy, uz = bx - ax, by - ay, bz - az
    l2 = ux * ux + uy * uy + uz * uz
    if l2 < 1e-20:
        return 1e9, 0.0, ax, ay, az
    t = ((px - ax) * ux + (py - ay) * uy + (pz - az) * uz) / l2
    if t <= 0.0 or t >= 1.0:
        return 1e9, t, 0, 0, 0
    qx, qy, qz = ax + t * ux, ay + t * uy, az + t * uz
    return ((px - qx) ** 2 + (py - qy) ** 2 + (pz - qz) ** 2) ** 0.5, t, qx, qy, qz


def main(inp, outp, snap=0.004):
    V, VT, faces = load_obj(inp)
    print('in verts', len(V), 'tris', len(faces), 'boundary', boundary_count(faces)[0], flush=True)
    tol = 1e-4
    for it in range(6):
        V, faces = weld(V, faces, tol)
        b, nm = boundary_count(faces)
        print(f'it{it}: verts={len(V)} tris={len(faces)} boundary={b} nonManifold={nm}', flush=True)
        if b == 0:
            break
        # --- grid of triangles ---
        cell = 0.2
        grid = defaultdict(list)
        for fi, (vi, _) in enumerate(faces):
            p = V[vi]
            lo = p.min(0); hi = p.max(0)
            for cx in range(int(np.floor(lo[0] / cell)), int(np.floor(hi[0] / cell)) + 1):
                for cy in range(int(np.floor(lo[1] / cell)), int(np.floor(hi[1] / cell)) + 1):
                    for cz in range(int(np.floor(lo[2] / cell)), int(np.floor(hi[2] / cell)) + 1):
                        grid[(cx, cy, cz)].append(fi)
        # --- boundary vertices ---
        ec = Counter()
        for vi, _ in faces:
            for a, b in ((vi[0], vi[1]), (vi[1], vi[2]), (vi[2], vi[0])):
                ec[(min(a, b), max(a, b))] += 1
        bverts = set()
        for e, c in ec.items():
            if c == 1:
                bverts.add(e[0]); bverts.add(e[1])
        # --- find split candidate per boundary vertex ---
        splits = defaultdict(list)   # edge key -> list of (t, v)
        for v in bverts:
            px, py, pz = V[v]
            cx, cy, cz = int(px // cell), int(py // cell), int(pz // cell)
            best = snap
            bestk = None
            bestt = 0.0
            seen = set()
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    for dz in (-1, 0, 1):
                        for fi in grid.get((cx + dx, cy + dy, cz + dz), ()):
                            vi = faces[fi][0]
                            for a, b in ((vi[0], vi[1]), (vi[1], vi[2]), (vi[2], vi[0])):
                                if a == v or b == v:
                                    continue
                                k = (min(a, b), max(a, b))
                                if k in seen:
                                    continue
                                seen.add(k)
                                d, t, qx, qy, qz = seg_dist(px, py, pz,
                                                            *V[a], *V[b])
                                if d < best:
                                    best = d
                                    bestk = k
                                    bestt = t
            if bestk is not None:
                # snap the vertex onto the edge, then split that edge at the vertex
                ax, ay, az = V[bestk[0]]
                bx, by, bz = V[bestk[1]]
                V[v] = (ax + bestt * (bx - ax), ay + bestt * (by - ay),
                        az + bestt * (bz - az))
                splits[bestk].append((bestt, v))
        print(f'   snap candidates: {len(splits)} edges, {sum(len(x) for x in splits.values())} verts', flush=True)
        if not splits:
            tol *= 5
            continue
        # --- rebuild triangles with splits inserted ---
        newfaces = []
        split_lists = {k: [v for _, v in sorted(vs)] for k, vs in splits.items()}
        for vi, ti in faces:
            poly_v, poly_t = [], []
            for i in range(3):
                a, b = vi[i], vi[(i + 1) % 3]
                poly_v.append(a); poly_t.append(ti[i])
                k = (min(a, b), max(a, b))
                vs = split_lists.get(k)
                if not vs:
                    continue
                for v in (vs if k == (a, b) else reversed(vs)):
                    poly_v.append(v); poly_t.append(ti[i])
            if len(poly_v) == 3:
                newfaces.append((poly_v, poly_t))
            else:
                for i in range(1, len(poly_v) - 1):
                    newfaces.append(([poly_v[0], poly_v[i], poly_v[i + 1]],
                                     [poly_t[0], poly_t[i], poly_t[i + 1]]))
        faces = newfaces
        tol = min(0.05, tol * 3)
    V, faces = weld(V, faces, tol)
    b, nm = boundary_count(faces)
    print(f'out verts={len(V)} tris={len(faces)} boundary={b} nonManifold={nm}', flush=True)
    with open(outp, 'w', encoding='utf-8') as f:
        for p in V:
            f.write('v %.9f %.9f %.9f\n' % tuple(p))
        if VT is not None:
            for p in VT:
                f.write('vt %.9f %.9f\n' % tuple(p))
        for vi, ti in faces:
            if VT is not None:
                f.write('f ' + ' '.join('%d/%d' % (a + 1, t + 1) for a, t in zip(vi, ti)) + '\n')
            else:
                f.write('f ' + ' '.join(str(a + 1) for a in vi) + '\n')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], float(sys.argv[3]) if len(sys.argv) > 3 else 0.004)
