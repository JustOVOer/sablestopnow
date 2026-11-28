package com.ovo.sablestopnow.sketch;

import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 最终网格的**焊接 + T-junction 拆分**。
 *
 * <p>平面合并/布尔之后，一条长边对面可能已经是两条短边（T-junction）。
 * 拓扑上看每条边都只有一个面，但几何上并不是边界面；CTM 边框会把它们
 * 当外边缘，沿这些裂缝画出尖刺状边框。这里把落在三角形边上的顶点插进去，
 * 让长边和短边在拓扑上也对上。
 *
 * <p>只改拓扑索引，不移动任何顶点；不改 UV/法线。纯 JDK，可离线验证。
 */
public final class MeshRepair {

    private MeshRepair() {
    }

    public record Result(SolidMesh.Mesh mesh, int welded, int splitTris,
                         int beforeBoundary, int afterBoundary) {
    }

    public static Result repair(final SolidMesh.Mesh mesh, final double weldTol,
                                final double onEdgeTol) {
        if (mesh == null || mesh.isEmpty() || mesh.indices().length < 3) {
            return new Result(mesh, 0, 0, 0, 0);
        }
        final int before = boundaryEdges(mesh.indices());
        final Welded w = weld(mesh, weldTol);
        final List<int[]> tris = w.triangles;
        if (tris.isEmpty()) {
            return new Result(mesh, w.welded, 0, before, before);
        }
        final List<SolidMesh.Vertex> verts = w.vertices;
        // ★ 网格坐标在 2e7 量级：空间哈希必须用**局部参考点**，否则
        //   p/cell 转 int 直接溢出，所有点挤进同一个格，退化成 O(n²)。
        final Vector3d root = verts.get(0).position();

        // 顶点空间哈希，查询“落在某条边上的顶点”。
        final double cell = Math.max(onEdgeTol * 4.0, 0.02);
        final Map<Cell, List<Integer>> grid = new HashMap<>();
        for (int i = 0; i < verts.size(); i++) {
            final Vector3d p = verts.get(i).position();
            grid.computeIfAbsent(cellOf(p, cell, root), k -> new ArrayList<>()).add(i);
        }

        final List<int[]> out = new ArrayList<>(tris.size() + tris.size() / 4);
        int splitTris = 0;
        for (final int[] t : tris) {
            final int a = t[0];
            final int b = t[1];
            final int c = t[2];
            final List<Integer> ab = interiorOnEdge(verts, grid, cell, root, a, b, onEdgeTol);
            final List<Integer> bc = interiorOnEdge(verts, grid, cell, root, b, c, onEdgeTol);
            final List<Integer> ca = interiorOnEdge(verts, grid, cell, root, c, a, onEdgeTol);
            if (ab.isEmpty() && bc.isEmpty() && ca.isEmpty()) {
                out.add(t);
                continue;
            }
            final List<Integer> poly = new ArrayList<>(3 + ab.size() + bc.size() + ca.size());
            poly.add(a);
            poly.addAll(ab);
            poly.add(b);
            poly.addAll(bc);
            poly.add(c);
            poly.addAll(ca);
            if (poly.size() <= 3) {
                out.add(t);
                continue;
            }
            splitTris++;
            for (int i = 1; i + 1 < poly.size(); i++) {
                final int x = poly.get(0);
                final int y = poly.get(i);
                final int z = poly.get(i + 1);
                if (x == y || y == z || z == x) {
                    continue;
                }
                if (area(verts.get(x), verts.get(y), verts.get(z)) < 1.0e-14) {
                    continue;
                }
                out.add(new int[] {x, y, z});
            }
        }
        final int[] idx = new int[out.size() * 3];
        for (int i = 0; i < out.size(); i++) {
            final int[] t = out.get(i);
            idx[i * 3] = t[0];
            idx[i * 3 + 1] = t[1];
            idx[i * 3 + 2] = t[2];
        }
        final SolidMesh.Mesh repaired = new SolidMesh.Mesh(verts, idx);
        return new Result(repaired, w.welded, splitTris, before,
                boundaryEdges(repaired.indices()));
    }

    // ------------------------------------------------------------------
    // 焊接
    // ------------------------------------------------------------------

    private record Welded(List<SolidMesh.Vertex> vertices, List<int[]> triangles,
                          int welded) {
    }

    private static Welded weld(final SolidMesh.Mesh mesh, final double tol) {
        final List<SolidMesh.Vertex> in = mesh.vertices();
        final List<SolidMesh.Vertex> outV = new ArrayList<>(in.size());
        final int[] remap = new int[in.size()];
        final double cell = Math.max(tol * 2.0, 1.0e-7);
        final Vector3d root = in.isEmpty() ? new Vector3d() : in.get(0).position();
        final Map<Cell, List<Integer>> grid = new HashMap<>();
        int welded = 0;
        for (int i = 0; i < in.size(); i++) {
            final SolidMesh.Vertex v = in.get(i);
            final Vector3d p = v.position();
            final Cell base = cellOf(p, cell, root);
            int found = -1;
            for (int dx = -1; dx <= 1 && found < 0; dx++) {
                for (int dy = -1; dy <= 1 && found < 0; dy++) {
                    for (int dz = -1; dz <= 1 && found < 0; dz++) {
                        final List<Integer> list = grid.get(new Cell(base.x + dx,
                                base.y + dy, base.z + dz));
                        if (list == null) {
                            continue;
                        }
                        for (final int j : list) {
                            if (outV.get(j).position().distanceSquared(p) <= tol * tol) {
                                found = j;
                                break;
                            }
                        }
                    }
                }
            }
            if (found >= 0) {
                remap[i] = found;
                welded++;
            } else {
                remap[i] = outV.size();
                outV.add(v);
                grid.computeIfAbsent(base, k -> new ArrayList<>()).add(outV.size() - 1);
            }
        }
        final int[] src = mesh.indices();
        final List<int[]> tris = new ArrayList<>(src.length / 3);
        for (int i = 0; i + 2 < src.length; i += 3) {
            final int a = remap[src[i]];
            final int b = remap[src[i + 1]];
            final int c = remap[src[i + 2]];
            if (a != b && b != c && c != a) {
                tris.add(new int[] {a, b, c});
            }
        }
        return new Welded(List.copyOf(outV), tris, welded);
    }

    // ------------------------------------------------------------------
    // T-junction：找落在三角形边内部的顶点
    // ------------------------------------------------------------------

    private static List<Integer> interiorOnEdge(final List<SolidMesh.Vertex> verts,
                                                final Map<Cell, List<Integer>> grid,
                                                final double cell, final Vector3d root,
                                                final int ai, final int bi,
                                                final double tol) {
        final Vector3d a = verts.get(ai).position();
        final Vector3d b = verts.get(bi).position();
        final Vector3d ab = new Vector3d(b).sub(a);
        final double len2 = ab.lengthSquared();
        if (len2 < 1.0e-14) {
            return List.of();
        }
        final double tol2 = tol * tol;
        final double ax = a.x - root.x;
        final double ay = a.y - root.y;
        final double az = a.z - root.z;
        final double bx = b.x - root.x;
        final double by = b.y - root.y;
        final double bz = b.z - root.z;
        final int minX = (int) Math.floor(Math.min(ax, bx) / cell) - 1;
        final int maxX = (int) Math.floor(Math.max(ax, bx) / cell) + 1;
        final int minY = (int) Math.floor(Math.min(ay, by) / cell) - 1;
        final int maxY = (int) Math.floor(Math.max(ay, by) / cell) + 1;
        final int minZ = (int) Math.floor(Math.min(az, bz) / cell) - 1;
        final int maxZ = (int) Math.floor(Math.max(az, bz) / cell) + 1;
        final Map<Integer, Double> hits = new LinkedHashMap<>();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    final List<Integer> list = grid.get(new Cell(x, y, z));
                    if (list == null) {
                        continue;
                    }
                    for (final int vi : list) {
                        if (vi == ai || vi == bi) {
                            continue;
                        }
                        final Vector3d p = verts.get(vi).position();
                        final double t = new Vector3d(p).sub(a).dot(ab) / len2;
                        if (t <= 1.0e-7 || t >= 1.0 - 1.0e-7) {
                            continue;
                        }
                        final Vector3d q = new Vector3d(a).fma(t, ab);
                        if (q.distanceSquared(p) <= tol2) {
                            hits.putIfAbsent(vi, t);
                        }
                    }
                }
            }
        }
        if (hits.isEmpty()) {
            return List.of();
        }
        final List<Map.Entry<Integer, Double>> sorted = new ArrayList<>(hits.entrySet());
        sorted.sort(Map.Entry.comparingByValue());
        final List<Integer> out = new ArrayList<>(sorted.size());
        for (final Map.Entry<Integer, Double> e : sorted) {
            out.add(e.getKey());
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 统计
    // ------------------------------------------------------------------

    public static int boundaryEdges(final int[] idx) {
        final Map<Long, Integer> edges = new HashMap<>();
        for (int i = 0; i + 2 < idx.length; i += 3) {
            addEdge(edges, idx[i], idx[i + 1]);
            addEdge(edges, idx[i + 1], idx[i + 2]);
            addEdge(edges, idx[i + 2], idx[i]);
        }
        int boundary = 0;
        for (final int n : edges.values()) {
            if (n == 1) {
                boundary++;
            }
        }
        return boundary;
    }

    private static void addEdge(final Map<Long, Integer> edges, final int a, final int b) {
        final int lo = Math.min(a, b);
        final int hi = Math.max(a, b);
        edges.merge(((long) lo << 32) | (hi & 0xFFFFFFFFL), 1, Integer::sum);
    }

    private static double area(final SolidMesh.Vertex a, final SolidMesh.Vertex b,
                               final SolidMesh.Vertex c) {
        return new Vector3d(b.position()).sub(a.position())
                .cross(new Vector3d(c.position()).sub(a.position())).length() * 0.5;
    }

    private record Cell(int x, int y, int z) {
    }

    private static Cell cellOf(final Vector3d p, final double cell, final Vector3d root) {
        return new Cell((int) Math.floor((p.x - root.x) / cell),
                (int) Math.floor((p.y - root.y) / cell),
                (int) Math.floor((p.z - root.z) / cell));
    }
}
