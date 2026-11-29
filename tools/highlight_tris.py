"""Highlight selected triangle ids over a flat-shaded render, plus dump their data."""
import sys
import numpy as np
from PIL import Image
from render_obj_textured import load_obj
from render_debug import setup, raster_tri
from analyze_mesh import load

obj = sys.argv[1]
out = sys.argv[2]
ids_want = [int(x) for x in sys.argv[3].split(',')]
size = 1200
V, VT, F = load_obj(obj)
L, SX, SY, Z, f = setup(V, size, (0.75, 0.9, 0.6))
img = np.zeros((size, size, 3), np.float32) + 18
zbuf = np.full((size, size), -1e30, np.float32)
for ti, (vi, _) in enumerate(F):
    p0, p1, p2 = V[vi[0]], V[vi[1]], V[vi[2]]
    n = np.cross(p1 - p0, p2 - p0)
    ln = np.linalg.norm(n)
    if ln < 1e-12:
        continue
    n /= ln
    shade = 0.5 + 0.5 * max(0.0, float(abs(n @ np.array([0.35, 0.75, 0.55]))))
    c = np.array([150.0, 140.0, 130.0]) * shade
    raster_tri(img, zbuf, SX, SY, Z, vi, size, lambda idx, w0, w1, w2, cc=c: cc)
# overlay highlighted tris
colors = [(255, 0, 0), (0, 255, 0), (60, 120, 255), (255, 0, 255), (0, 255, 255),
          (255, 255, 0), (255, 128, 0), (128, 0, 255)]
# separate z-buffer slightly in front
zb2 = zbuf.copy() + 1e-6
for k, ti in enumerate(ids_want):
    vi, _ = F[ti]
    c = np.array(colors[k % len(colors)], np.float32)
    raster_tri(img, zb2, SX, SY, Z, vi, size, lambda idx, w0, w1, w2, cc=c: cc)
Image.fromarray(np.clip(img, 0, 255).astype(np.uint8)).save(out)
print('wrote', out, 'highlighted', len(ids_want))
