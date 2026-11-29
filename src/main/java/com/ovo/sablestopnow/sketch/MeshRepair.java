package com.ovo.sablestopnow.sketch;

import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    // 小洞填补
    // ------------------------------------------------------------------

    /**
     * 只补**小面积、近平面、闭合**的边界环。用于镜像/布尔偶发丢失的小面：
     * 这种洞会让周围三角形变成孤岛，高亮/CTM 边框也拿不到相邻面。
     *
     * @param maxArea 允许补的最大面积（模型格²）；大孔（真实孔洞）不补
     */
    public static Result fillSmallHoles(final SolidMesh.Mesh mesh, final double maxArea) {
        if (mesh == null || mesh.isEmpty() || maxArea <= 0.0) {
            return new Result(mesh, 0, 0, 0, 0);
        }
        final int before = boundaryEdges(mesh.indices());
        final List<SolidMesh.Vertex> vs = new ArrayList<>(mesh.vertices());
        final List<Integer> idx = new ArrayList<>();
        for (final int i : mesh.indices()) {
            idx.add(i);
        }
        // 位置 -> 代表顶点；渲染网格的顶点默认不共享，必须按位置焊接后再判边界。
        final Map<String, Integer> rep = new HashMap<>();
        final int[] repOf = new int[vs.size()];
        for (int i = 0; i < vs.size(); i++) {
            final String k = posKey(vs.get(i).position());
            final Integer got = rep.get(k);
            if (got == null) {
                rep.put(k, i);
                repOf[i] = i;
            } else {
                repOf[i] = got;
            }
        }
        final Map<Long, int[]> count = new HashMap<>();
        final Map<Long, Vector3d> dirA = new HashMap<>();
        final Map<Long, Vector3d> dirB = new HashMap<>();
        final Map<Long, Vector3d> edgeN = new HashMap<>();
        for (int i = 0; i + 2 < idx.size(); i += 3) {
            final int a = repOf[idx.get(i)];
            final int b = repOf[idx.get(i + 1)];
            final int c = repOf[idx.get(i + 2)];
            final Vector3d n = new Vector3d(vs.get(b).position()).sub(vs.get(a).position())
                    .cross(new Vector3d(vs.get(c).position()).sub(vs.get(a).position()));
            addRepEdge(count, dirA, dirB, edgeN, a, b, n);
            addRepEdge(count, dirA, dirB, edgeN, b, c, n);
            addRepEdge(count, dirA, dirB, edgeN, c, a, n);
        }
        // 无向边界邻接：只处理每个顶点度数=2 的闭合分量。
        // （有向 next 在 T-junction/重复边处会断链，镜像小洞实测补不上。）
        final Map<Integer, List<Integer>> adj = new HashMap<>();
        for (final Map.Entry<Long, int[]> e : count.entrySet()) {
            if (e.getValue()[0] != 1) {
                continue;
            }
            final int a = e.getValue()[1];
            final int b = e.getValue()[2];
            adj.computeIfAbsent(a, k -> new ArrayList<>()).add(b);
            adj.computeIfAbsent(b, k -> new ArrayList<>()).add(a);
        }
        final Set<Integer> visited = new HashSet<>();
        int filled = 0;
        for (final Integer start : new ArrayList<>(adj.keySet())) {
            if (visited.contains(start)) {
                continue;
            }
            final List<Integer> loop = new ArrayList<>();
            int prev = -1;
            int cur = start;
            boolean closed = false;
            while (visited.add(cur)) {
                loop.add(cur);
                final List<Integer> ns = adj.get(cur);
                if (ns == null || ns.size() != 2) {
                    break;
                }
                final int nxt = ns.get(0) == prev ? ns.get(1) : ns.get(0);
                if (nxt == start) {
                    closed = true;
                    break;
                }
                prev = cur;
                cur = nxt;
            }
            if (!closed || loop.size() < 3) {
                continue;
            }
            final Vector3d loopN = loopNormal(vs, loop);
            final double area = loopN.length() * 0.5;
            if (area < 1.0e-5 || area > maxArea) {
                continue;
            }
            // 中心 + 平均法线/UV；用 loop 法线定绕序，避免补出来的面朝里。
            final Vector3d avgN = new Vector3d(loopN).normalize();
            final Vector3d center = new Vector3d();
            double uu = 0.0;
            double vv = 0.0;
            for (final int li : loop) {
                final SolidMesh.Vertex v = vs.get(li);
                center.add(v.position());
                uu += v.u();
                vv += v.v();
            }
            center.div(loop.size());
            uu /= loop.size();
            vv /= loop.size();
            final int centerIdx = vs.size();
            vs.add(new SolidMesh.Vertex(center, avgN, uu, vv));
            for (int li = 0; li < loop.size(); li++) {
                final int a = loop.get(li);
                final int b = loop.get((li + 1) % loop.size());
                final Vector3d pa = vs.get(a).position();
                final Vector3d pb = vs.get(b).position();
                final Vector3d cross = new Vector3d(pb).sub(pa).cross(
                        new Vector3d(center).sub(pa));
                if (cross.dot(avgN) >= 0.0) {
                    idx.add(a);
                    idx.add(b);
                    idx.add(centerIdx);
                } else {
                    idx.add(b);
                    idx.add(a);
                    idx.add(centerIdx);
                }
            }
            filled++;
        }
        // 分支/非度2 的边界分量（镜像布尔面常见）：取该分量的所有边界点，
        // 在最佳拟合平面上做凸包并扇形补面。只处理小面积分量。
        final Set<Integer> compSeen = new HashSet<>();
        for (final Integer start : new ArrayList<>(adj.keySet())) {
            if (visited.contains(start) || compSeen.contains(start)) {
                continue;
            }
            final List<Integer> comp = new ArrayList<>();
            final java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();
            q.add(start);
            compSeen.add(start);
            while (!q.isEmpty()) {
                final int cur = q.poll();
                comp.add(cur);
                for (final int nb : adj.getOrDefault(cur, List.of())) {
                    if (compSeen.add(nb)) {
                        q.add(nb);
                    }
                }
            }
            if (comp.size() < 3) {
                continue;
            }
            if (fillHullComponent(vs, idx, comp, maxArea)) {
                filled++;
            }
        }
        if (filled == 0) {
            return new Result(mesh, 0, 0, before, before);
        }
        final int[] outIdx = new int[idx.size()];
        for (int i = 0; i < outIdx.length; i++) {
            outIdx[i] = idx.get(i);
        }
        final SolidMesh.Mesh out = new SolidMesh.Mesh(vs, outIdx);
        return new Result(out, 0, filled, before, boundaryEdges(outIdx));
    }

    private static boolean fillHullComponent(final List<SolidMesh.Vertex> vs,
                                             final List<Integer> idx,
                                             final List<Integer> comp,
                                             final double maxArea) {
        if (comp.size() < 3) {
            return false;
        }
        // 三个尽量不共线的点定平面。
        final Vector3d p0 = vs.get(comp.get(0)).position();
        int i1 = -1;
        double best = -1.0;
        for (int i = 1; i < comp.size(); i++) {
            final double d = vs.get(comp.get(i)).position().distanceSquared(p0);
            if (d > best) {
                best = d;
                i1 = i;
            }
        }
        if (i1 < 0) {
            return false;
        }
        final Vector3d p1 = vs.get(comp.get(i1)).position();
        int i2 = -1;
        best = -1.0;
        final Vector3d axis = new Vector3d(p1).sub(p0);
        final double axisLen2 = axis.lengthSquared();
        if (axisLen2 < 1e-18) {
            return false;
        }
        for (int i = 1; i < comp.size(); i++) {
            if (i == i1) {
                continue;
            }
            final Vector3d d = new Vector3d(vs.get(comp.get(i)).position()).sub(p0);
            final double t = d.dot(axis) / axisLen2;
            final double dd = new Vector3d(p0).fma(t, axis).distanceSquared(
                    vs.get(comp.get(i)).position());
            if (dd > best) {
                best = dd;
                i2 = i;
            }
        }
        if (i2 < 0) {
            return false;
        }
        final Vector3d n = new Vector3d(p1).sub(p0).cross(
                new Vector3d(vs.get(comp.get(i2)).position()).sub(p0));
        if (n.lengthSquared() < 1e-18) {
            return false;
        }
        n.normalize();
        final Vector3d u = new Vector3d(axis).normalize();
        final Vector3d v = new Vector3d(n).cross(u).normalize();
        final List<double[]> pts = new ArrayList<>(comp.size());
        for (final int vi : comp) {
            final Vector3d d = new Vector3d(vs.get(vi).position()).sub(p0);
            pts.add(new double[] {d.dot(u), d.dot(v)});
        }
        final List<Integer> hull = convexHullIndices(pts);
        if (hull.size() < 3) {
            return false;
        }
        double area2 = 0.0;
        for (int i = 0; i < hull.size(); i++) {
            final double[] a = pts.get(hull.get(i));
            final double[] b = pts.get(hull.get((i + 1) % hull.size()));
            area2 += a[0] * b[1] - b[0] * a[1];
        }
        final double area = Math.abs(area2) * 0.5;
        if (area < 1e-5 || area > maxArea) {
            return false;
        }
        final Vector3d center = new Vector3d();
        double uu = 0.0;
        double vv = 0.0;
        for (final int vi : hull) {
            final SolidMesh.Vertex vvx = vs.get(vi);
            center.add(vvx.position());
            uu += vvx.u();
            vv += vvx.v();
        }
        center.div(hull.size());
        uu /= hull.size();
        vv /= hull.size();
        final int ci = vs.size();
        vs.add(new SolidMesh.Vertex(center, n, uu, vv));
        for (int i = 0; i < hull.size(); i++) {
            final int a = hull.get(i);
            final int b = hull.get((i + 1) % hull.size());
            final Vector3d pa = vs.get(a).position();
            final Vector3d pb = vs.get(b).position();
            final Vector3d cross = new Vector3d(pb).sub(pa).cross(
                    new Vector3d(center).sub(pa));
            if (cross.dot(n) >= 0.0) {
                idx.add(a);
                idx.add(b);
                idx.add(ci);
            } else {
                idx.add(b);
                idx.add(a);
                idx.add(ci);
            }
        }
        return true;
    }

    private static List<Integer> convexHullIndices(final List<double[]> pts) {
        final Integer[] order = new Integer[pts.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, (a, b) -> {
            final int c = Double.compare(pts.get(a)[0], pts.get(b)[0]);
            return c != 0 ? c : Double.compare(pts.get(a)[1], pts.get(b)[1]);
        });
        final List<Integer> lower = new ArrayList<>();
        for (final int i : order) {
            while (lower.size() >= 2 && hullCross(pts.get(lower.get(lower.size() - 2)),
                    pts.get(lower.get(lower.size() - 1)), pts.get(i)) <= 0) {
                lower.remove(lower.size() - 1);
            }
            lower.add(i);
        }
        final List<Integer> upper = new ArrayList<>();
        for (int k = order.length - 1; k >= 0; k--) {
            final int i = order[k];
            while (upper.size() >= 2 && hullCross(pts.get(upper.get(upper.size() - 2)),
                    pts.get(upper.get(upper.size() - 1)), pts.get(i)) <= 0) {
                upper.remove(upper.size() - 1);
            }
            upper.add(i);
        }
        lower.remove(lower.size() - 1);
        upper.remove(upper.size() - 1);
        lower.addAll(upper);
        return lower;
    }

    private static double hullCross(final double[] o, final double[] a, final double[] b) {
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]);
    }

    private static void addRepEdge(final Map<Long, int[]> count,
                                   final Map<Long, Vector3d> dirA,
                                   final Map<Long, Vector3d> dirB,
                                   final Map<Long, Vector3d> edgeN,
                                   final int a, final int b, final Vector3d n) {
        if (a == b) {
            return;
        }
        final int lo = Math.min(a, b);
        final int hi = Math.max(a, b);
        final long k = ((long) lo << 32) | (hi & 0xFFFFFFFFL);
        final int[] c = count.computeIfAbsent(k, x -> new int[] {0, a, b});
        c[0]++;
        dirA.putIfAbsent(k, new Vector3d());
        dirB.putIfAbsent(k, new Vector3d());
        edgeN.putIfAbsent(k, n);
    }

    private static Vector3d loopNormal(final List<SolidMesh.Vertex> vs,
                                       final List<Integer> loop) {
        final Vector3d n = new Vector3d();
        final Vector3d origin = vs.get(loop.get(0)).position();
        for (int i = 0; i < loop.size(); i++) {
            final Vector3d a = new Vector3d(vs.get(loop.get(i)).position()).sub(origin);
            final Vector3d b = new Vector3d(vs.get(loop.get((i + 1) % loop.size())).position())
                    .sub(origin);
            n.add(a.cross(b));
        }
        return n;
    }

    private static String posKey(final Vector3d p) {
        return String.format(java.util.Locale.ROOT, "%.4f,%.4f,%.4f", p.x, p.y, p.z);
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
