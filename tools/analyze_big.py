"""Report the biggest / weirdest triangles in a SolidMesh OBJ dump."""
import sys
import numpy as np
from analyze_mesh import load


def main(path, top=15):
    V, VT, F = load(path)
    tri = np.array([a for a, _ in F], np.int64)
    tti = np.array([b for _, b in F], np.int64)
    P = V[tri]
    e = np.stack([np.linalg.norm(P[:, 1] - P[:, 0], axis=1),
                  np.linalg.norm(P[:, 2] - P[:, 1], axis=1),
                  np.linalg.norm(P[:, 0] - P[:, 2], axis=1)], 1)
    nrm = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0])
    area = np.linalg.norm(nrm, axis=1) * 0.5
    longest = e.max(1)
    nz = nrm / np.maximum(np.linalg.norm(nrm, axis=1)[:, None], 1e-30)
    print('--- top by longest edge ---')
    for i in np.argsort(-longest)[:top]:
        u = VT[tti[i]] if VT is not None and (tti[i] >= 0).all() else None
        print(f'#{i} long={longest[i]:.4f} area={area[i]:.6f} '
              f'n={np.round(nz[i], 3)} '
              f'uvspan={np.round(u.max(0)-u.min(0), 3) if u is not None else None}')
        print('   p=', np.round(P[i], 3).tolist())
    sliv = (longest > 0.5) & (area < 0.02) & (area > 1e-9)
    print(f'--- long slivers (long>0.5, area<0.02): {int(sliv.sum())} ---')
    shown = 0
    for i in np.argsort(-longest):
        if not sliv[i] or shown >= top:
            continue
        shown += 1
        print(f'#{i} long={longest[i]:.4f} area={area[i]:.6f} n={np.round(nz[i], 3)}')
        print('   p=', np.round(P[i], 3).tolist())
    print('area sum', area.sum(), 'top10 area', np.round(np.sort(area)[-10:], 4))


if __name__ == '__main__':
    main(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 15)
