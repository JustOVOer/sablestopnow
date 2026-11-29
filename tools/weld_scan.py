"""Fast: boundary/non-manifold counts after welding at several tolerances."""
import sys
from collections import Counter
import numpy as np
from analyze_mesh import load


def weld(V, F, tol):
    q = np.round(V / tol).astype(np.int64)
    q = q - q.min(0)
    key = (q[:, 0].astype(np.int64) << 42) ^ (q[:, 1].astype(np.int64) << 21) ^ q[:, 2]
    uniq, inv = np.unique(key, return_inverse=True)
    T = inv[F]
    ec = Counter()
    for t in T:
        for a, b in ((t[0], t[1]), (t[1], t[2]), (t[2], t[0])):
            if a != b:
                ec[(min(a, b), max(a, b))] += 1
    b = sum(1 for c in ec.values() if c == 1)
    nm = sum(1 for c in ec.values() if c > 2)
    return len(uniq), b, nm


if __name__ == '__main__':
    V, VT, faces = load(sys.argv[1])
    F = np.array([f[0] for f in faces], np.int64)
    print('verts', len(V), 'tris', len(F))
    # local coords: huge world coords break the shift key packing -> use relative
    V = V - V[0]
    for tol in (1e-5, 5e-5, 1e-4, 5e-4, 1e-3, 2e-3, 5e-3):
        nv, b, nm = weld(V, F, tol)
        print(f'weld {tol:g}: verts={nv} boundary={b} nonManifold={nm}')
