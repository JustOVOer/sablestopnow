"""Fast offline stitcher v3: weld -> snap boundary verts onto nearby edges -> T-split.

Only boundary edges are searched against a vertex grid (DDA sampling along the
edge), so it stays O(E * length/cell) instead of scanning triangles.

Usage: python tools/stitch3.py <in.obj> <out.obj> [snap]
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
            ti = [int(t.split('/')[1]) - 1 if '/' in t and t.split('/')[1] else -1
                  for t in p[1:]]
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


def edge_counts(faces):
    ec = Counter()
    for vi, _ in faces:
        for a, b in ((vi[0], vi[1]), (vi[1], vi[2]), (vi[2], vi[0])):
            ec[(min(a, b), max(a, b))] += 1
    return ec


def stats(faces):
    ec = edge_counts(faces)
    return sum(1 for c in ec.values() if c == 1), sum(1 for c in ec.values() if c > 2)


def dda_cells(a, b, cell):
    d = b - a
    ln = float(np.linalg.norm(d))
    n = max(1, int(ln / (cell * 0.5)) + 1)
    out = set()
    for i in range(n + 1):
        p = a + d * (i / n)
        out.add((int(np.floor(p[0] / cell)), int(np.floor(p[1] / cell)),
                 int(np.floor(p[2] / cell))))
    return out


def main(inp, outp, snap=0.006):
    V, VT, faces = load_obj(inp)
    print('in verts', len(V), 'tris', len(faces), 'boundary', stats(faces)[0], flush=True)
    tol = 5e-5
    for it in range(8):
        V, faces = weld(V, faces, tol)
        b, nm = stats(faces)
        print(f'it{it}: verts={len(V)} tris={len(faces)} boundary={b} nonManifold={nm} snap={snap:g}', flush=True)
        if b == 0:
            break
        ec = edge_counts(faces)
        # vertex grid
        cell = 0.2
        vgrid = defaultdict(list)
        for i, p in enumerate(V):
            vgrid[(int(np.floor(p[0] / cell)), int(np.floor(p[1] / cell)),
                   int(np.floor(p[2] / cell)))].append(i)
        splits = defaultdict(list)   # edge -> list of (t, v)
        used_vert = set()
        for (a, b), cnt in ec.items():
            if cnt != 1:
                continue
            pa, pb = V[a], V[b]
            d = pb - pa
            ln2 = float(d @ d)
            if ln2 < 1e-16:
                continue
            for c in dda_cells(pa, pb, cell):
                for v in vgrid.get(c, ()):
                    if v == a or v == b or v in used_vert:
                        continue
                    p = V[v]
                    t = float((p - pa) @ d) / ln2
                    if not (1e-5 < t < 1 - 1e-5):
                        continue
                    q = pa + t * d
                    if float(np.linalg.norm(p - q)) <= snap:
                        splits[(a, b)].append((t, v))
                        used_vert.add(v)
        print(f'   split edges={len(splits)} verts={len(used_vert)}', flush=True)
        if not splits:
            snap = min(0.03, snap * 2)
            continue
        # snap vertices onto the edges, then split
        for (a, b), lst in splits.items():
            pa, pb = V[a], V[b]
            for t, v in lst:
                V[v] = pa + t * (pb - pa)
        split_lists = {k: [v for _, v in sorted(vs)] for k, vs in splits.items()}
        newfaces = []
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
        tol = 1e-4
    V, faces = weld(V, faces, tol)
    b, nm = stats(faces)
    print(f'out verts={len(V)} tris={len(faces)} boundary={b} nonManifold={nm}', flush=True)
    with open(outp, 'w', encoding='utf-8') as f:
        for p in V:
            f.write('v %.9f %.9f %.9f\n' % tuple(p))
        if VT is not None:
            for p in VT:
                f.write('vt %.9f %.9f\n' % tuple(p))
        for vi, ti in faces:
            if VT is not None:
                f.write('f ' + ' '.join('%d/%d' % (a + 1, t + 1)
                                        for a, t in zip(vi, ti)) + '\n')
            else:
                f.write('f ' + ' '.join(str(a + 1) for a in vi) + '\n')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], float(sys.argv[3]) if len(sys.argv) > 3 else 0.006)
