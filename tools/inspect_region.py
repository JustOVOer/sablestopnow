"""Inspect triangles covering a screen region: area, normal, UV span, brightness."""
import sys
from collections import Counter
import numpy as np
from PIL import Image
from analyze_mesh import load

prefix = sys.argv[5] if len(sys.argv) > 5 else r'G:\javadev\sablestop\build\model-dump\dbg'
obj = sys.argv[6] if len(sys.argv) > 6 else r'G:\javadev\sablestop\build\model-dump\s1_6006d0a9.obj'
x0, x1, y0, y1 = (int(v) for v in sys.argv[1:5]) if len(sys.argv) > 4 else (290, 520, 355, 585)

ids = np.load(prefix + '_ids.npy')
img = np.asarray(Image.open(r'G:\javadev\sablestop\build\model-dump\s1_bright.png').convert('RGB'))
if img.shape[0] != ids.shape[0]:
    img = np.asarray(Image.open(r'G:\javadev\sablestop\build\model-dump\s1_bright.png').convert('RGB').resize((ids.shape[1], ids.shape[0])))
V, VT, F = load(obj)
tri = np.array([a for a, _ in F], np.int64)
tti = np.array([b for _, b in F], np.int64)
P = V[tri]
nrm = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0])
area = np.linalg.norm(nrm, axis=1) * 0.5
nz = nrm / np.maximum(np.linalg.norm(nrm, axis=1)[:, None], 1e-30)
el = np.stack([np.linalg.norm(P[:, 1] - P[:, 0], axis=1),
               np.linalg.norm(P[:, 2] - P[:, 1], axis=1),
               np.linalg.norm(P[:, 0] - P[:, 2], axis=1)], 1)
longest = el.max(1)
uvs = VT[tti] if VT is not None else None

sub_ids = ids[y0:y1, x0:x1]
sub_img = img[y0:y1, x0:x1].astype(np.float32)
lum = sub_img.mean(axis=2)
cnt = Counter(sub_ids.ravel())
print(f'region {x0}..{x1} x {y0}..{y1}  pixels={sub_ids.size}  distinct tris={len(cnt)}')
print(f'{"id":>5} {"px":>5} {"area":>9} {"longest":>7} {"umin/umax":>10} {"v":>10} {"n":>22} {"lum":>5}')
rows = []
for ti, c in cnt.most_common(24):
    if ti < 0:
        continue
    m = sub_ids == ti
    l = float(lum[m].mean())
    u = uvs[ti] if uvs is not None and (tti[ti] >= 0).all() else None
    us = f'{u[:,0].min():.2f}/{u[:,0].max():.2f}' if u is not None else '-'
    vv = f'{u[:,1].min():.2f}/{u[:,1].max():.2f}' if u is not None else '-'
    print(f'{ti:5d} {c:5d} {area[ti]:9.5f} {longest[ti]:7.3f} {us:>10} {vv:>10} '
          f'{np.array2string(nz[ti], precision=2, suppress_small=True):>22} {l:5.0f}')
    rows.append(ti)

np.save(prefix + '_region_ids.npy', np.array(rows, np.int64))
# white-shard pixels: very high luminance
white = (lum > 235) & (sub_ids >= 0)
wc = Counter(sub_ids[white])
print(f'\nwhite pixels={int(white.sum())} distinct tris={len(wc)}')
for ti, c in wc.most_common(16):
    u = uvs[ti] if uvs is not None and (tti[ti] >= 0).all() else None
    print(f'  white id={ti} px={c} area={area[ti]:.6f} longest={longest[ti]:.3f} '
          f'n={np.round(nz[ti], 2)} uvspan='
          f'{np.round(u.max(0)-u.min(0), 3) if u is not None else None}')
    print('     p=', np.round(P[ti], 3).tolist())
