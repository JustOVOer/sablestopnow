package com.ovo.sablestopnow.client.manifold;

import com.ovo.sablestopnow.sketch.csg.Csg;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用 Manifold 的 2D CrossSection 做**共面三角形合并**。
 *
 * <p>算法：
 * <ol>
 *   <li>按“法线 + 平面偏移”把多边形分成共面组；</li>
 *   <li>把组内所有多边形投影到 2D；</li>
 *   <li>{@code manifold_cross_section_of_polygons(..., POSITIVE)} 求并集
 *       —— T-junction / 重叠 / 重复三角形在这里消失；</li>
 *   <li>{@code manifold_triangulate} 带孔三角化（ear-clipping + keyhole）；</li>
 *   <li>映回 3D，并用原三角形做 UV 插值。</li>
 * </ol>
 *
 * <p>为什么不用原来的“边抵消 + 单一边界环”：
 * T-junction 会让一条边和两条半截边对不上，孔会产生两条边界环，
 * 凹边界会被凸性检查拒绝。2D 区域布尔没有这些问题。
 */
public final class PlanarMerge {

    /** 两个法线算“同一平面”的点积阈值（约 0.08°）。 */
    private static final double NORMAL_DOT = 1.0 - 1.0e-6;
    /** 小于这个面积（3D 或 2D 的绝对值）当退化片。 */
    private static final double MIN_AREA = 1.0e-12;
    /** 输出点吸附回原顶点的容差（平面内 2D 距离）。 */
    private static final double SNAP = 1.0e-6;
    /** 平面拟合的最大允许偏差；不能超过 Features 的 PLANAR 阈值 1e-3。 */
    private static final double PLANE_TOL_MAX = 9.0e-4;
    /** 调试日志开关：-Dsablestop.mergeDebug=true。 */
    private static final boolean DEBUG = Boolean.getBoolean("sablestop.mergeDebug");

    private PlanarMerge() {
    }

    private static final class Group {
        final List<Csg.Polygon> polys = new ArrayList<>();
        final Vector3d repN = new Vector3d();
        double repW;
    }

    private static Vector3d normalOf(final Csg.Polygon p) {
        final Csg.V3 n = p.plane.normal;
        final double len = Math.sqrt(n.x() * n.x() + n.y() * n.y() + n.z() * n.z());
        if (len < 1.0e-12) {
            return new Vector3d(0, 1, 0);
        }
        return new Vector3d(n.x() / len, n.y() / len, n.z() / len);
    }

    private static Vector3d centroid(final Csg.Polygon p) {
        double x = 0.0;
        double y = 0.0;
        double z = 0.0;
        for (final Csg.Vertex v : p.vertices) {
            final Csg.V3 q = v.pos();
            x += q.x();
            y += q.y();
            z += q.z();
        }
        final int n = Math.max(1, p.vertices.size());
        return new Vector3d(x / n, y / n, z / n);
    }

    private static double area(final Csg.Polygon p) {
        double ax = 0.0;
        double ay = 0.0;
        double az = 0.0;
        final int n = p.vertices.size();
        for (int i = 0; i < n; i++) {
            final Csg.V3 a = p.vertices.get(i).pos();
            final Csg.V3 b = p.vertices.get((i + 1) % n).pos();
            ax += a.y() * b.z() - a.z() * b.y();
            ay += a.z() * b.x() - a.x() * b.z();
            az += a.x() * b.y() - a.y() * b.x();
        }
        return 0.5 * Math.sqrt(ax * ax + ay * ay + az * az);
    }

    /**
     * 返回合并后的多边形列表。失败时返回 {@code null}，调用方保留原多边形。
     *
     * @param in  同一实体的 CSG 多边形
     * @param eps 平面偏差上限（建议 5e-4；内部会夹到 9e-4 以下）
     */
    public static List<Csg.Polygon> merge(final List<Csg.Polygon> in, final double eps) {
        if (in == null || in.size() < 2) {
            return null;
        }
        final double planeTol = Math.max(1.0e-7, Math.min(
                eps > 0 ? eps : 5.0e-4, PLANE_TOL_MAX));

        final List<Group> groups = new ArrayList<>();
        final Map<Csg.Polygon, Group> groupOf = new IdentityHashMap<>();
        for (final Csg.Polygon p : in) {
            if (!usable(p)) {
                continue;
            }
            final Vector3d n = normalOf(p);
            final Vector3d c = centroid(p);
            Group best = null;
            for (final Group g : groups) {
                if (g.repN.dot(n) < NORMAL_DOT) {
                    continue;
                }
                if (Math.abs(n.dot(c) - g.repW) > planeTol) {
                    continue;
                }
                best = g;
                break;
            }
            if (best == null) {
                best = new Group();
                best.repN.set(n);
                best.repW = n.dot(c);
                groups.add(best);
            }
            best.polys.add(p);
            groupOf.put(p, best);
        }
        if (groups.isEmpty()) {
            return null;
        }

        final List<Csg.Polygon> out = new ArrayList<>(in.size());
        final Set<Group> done = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final Csg.Polygon p : in) {
            final Group g = groupOf.get(p);
            if (g == null) {
                out.add(p);
                continue;
            }
            if (!done.add(g)) {
                continue;
            }
            List<Csg.Polygon> merged = null;
            if (g.polys.size() >= 2) {
                try {
                    merged = mergeGroup(g, planeTol);
                } catch (final Throwable t) {
                    System.out.println("[merge] planar group failed: " + t);
                }
            }
            if (merged != null && !merged.isEmpty()) {
                out.addAll(merged);
            } else {
                out.addAll(g.polys);
            }
        }
        return out;
    }

    private static boolean usable(final Csg.Polygon p) {
        return p != null && p.plane != null && p.vertices != null
                && p.vertices.size() >= 3 && area(p) > MIN_AREA;
    }

    private static List<Csg.Polygon> mergeGroup(final Group g, final double planeTol) {
        final PlaneFit fit = fit(g, planeTol);
        if (fit == null) {
            if (DEBUG) {
                System.out.println("[merge] skip group=" + g.polys.size()
                        + " reason=not-planar");
            }
            return null;
        }
        final Basis b = Basis.of(fit.normal);
        final List<double[]> contours = new ArrayList<>(g.polys.size());
        final List<List<Csg.Vertex>> contourVerts = new ArrayList<>(g.polys.size());
        for (final Csg.Polygon p : g.polys) {
            final Proj pj = project(p, b, fit.origin);
            if (pj == null) {
                continue;
            }
            contours.add(pj.xy);
            contourVerts.add(pj.verts);
        }
        if (contours.size() < 2) {
            return null;
        }
        final ManifoldBridge.Triangulated2D tri =
                ManifoldBridge.unionAndTriangulate(contours);
        if (tri == null || tri.triangles().length < 3) {
            return null;
        }
        final List<Csg.Polygon> out = build(tri, b, fit, contours, contourVerts);
        if (DEBUG) {
            System.out.println("[merge] group in=" + g.polys.size()
                    + " contours=" + tri.contours()
                    + " outTris=" + (out == null ? 0 : out.size()));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 平面拟合 / 投影
    // ------------------------------------------------------------------

    private record PlaneFit(Vector3d normal, double w, Vector3d origin) {
    }

    private record Basis(Vector3d u, Vector3d v) {
        static Basis of(final Vector3d n) {
            // helper 不能和 n 平行；u × v = n（右手系）。
            final Vector3d helper = Math.abs(n.y) < 0.9
                    ? new Vector3d(0, 1, 0) : new Vector3d(1, 0, 0);
            final Vector3d u = helper.cross(n, new Vector3d()).normalize();
            final Vector3d v = n.cross(u, new Vector3d()).normalize();
            return new Basis(u, v);
        }
    }

    private record Proj(double[] xy, List<Csg.Vertex> verts) {
    }

    private static PlaneFit fit(final Group g, final double tol) {
        double total = 0.0;
        final Vector3d n = new Vector3d();
        for (final Csg.Polygon p : g.polys) {
            final double a = area(p);
            total += a;
            n.x += a * p.plane.normal.x();
            n.y += a * p.plane.normal.y();
            n.z += a * p.plane.normal.z();
        }
        if (total < MIN_AREA || n.lengthSquared() < 1.0e-24) {
            return null;
        }
        n.normalize();

        double cx = 0.0;
        double cy = 0.0;
        double cz = 0.0;
        double wSum = 0.0;
        for (final Csg.Polygon p : g.polys) {
            final double a = area(p);
            final Vector3d c = centroid(p);
            cx += a * c.x;
            cy += a * c.y;
            cz += a * c.z;
            wSum += a * n.dot(c);
        }
        final Vector3d c = new Vector3d(cx / total, cy / total, cz / total);
        final double w = wSum / total;

        // 组内任何一个顶点离开拟合平面超过 tol ⇒ 不是同一个平面。
        for (final Csg.Polygon p : g.polys) {
            for (final Csg.Vertex v : p.vertices) {
                final Csg.V3 q = v.pos();
                final double d = Math.abs(n.x * q.x() + n.y * q.y() + n.z * q.z() - w);
                if (d > tol) {
                    return null;
                }
            }
        }
        final double d = n.dot(c) - w;
        final Vector3d origin = new Vector3d(
                c.x - n.x * d, c.y - n.y * d, c.z - n.z * d);
        return new PlaneFit(n, w, origin);
    }

    private static Proj project(final Csg.Polygon p, final Basis b,
                                final Vector3d origin) {
        final int nv = p.vertices.size();
        final double[] raw = new double[nv * 2];
        final List<Csg.Vertex> rawVerts = new ArrayList<>(nv);
        for (int i = 0; i < nv; i++) {
            final Csg.Vertex v = p.vertices.get(i);
            final Csg.V3 q = v.pos();
            final double dx = q.x() - origin.x;
            final double dy = q.y() - origin.y;
            final double dz = q.z() - origin.z;
            raw[i * 2] = dx * b.u.x + dy * b.u.y + dz * b.u.z;
            raw[i * 2 + 1] = dx * b.v.x + dy * b.v.y + dz * b.v.z;
            rawVerts.add(v);
        }

        // 去掉连续重复点（以及首尾重复），否则 SimplePolygon 会出现零长度边。
        final double[] compact = new double[raw.length];
        final List<Csg.Vertex> verts = new ArrayList<>(nv);
        int m = 0;
        for (int i = 0; i < nv; i++) {
            final double x = raw[i * 2];
            final double y = raw[i * 2 + 1];
            if (m > 0 && same2(compact[(m - 1) * 2], compact[(m - 1) * 2 + 1], x, y)) {
                continue;
            }
            compact[m * 2] = x;
            compact[m * 2 + 1] = y;
            verts.add(rawVerts.get(i));
            m++;
        }
        if (m > 2 && same2(compact[0], compact[1], compact[(m - 1) * 2],
                compact[(m - 1) * 2 + 1])) {
            m--;
            verts.remove(verts.size() - 1);
        }
        if (m < 3) {
            return null;
        }
        final double[] xy = Arrays.copyOf(compact, m * 2);
        if (verts.size() > m) {
            verts.subList(m, verts.size()).clear();
        }
        double a2 = signedArea2(xy);
        if (Math.abs(a2) * 0.5 < MIN_AREA) {
            return null;
        }
        if (a2 < 0.0) {
            reverse(xy);
            Collections.reverse(verts);
        }
        return new Proj(xy, verts);
    }

    private static boolean same2(final double ax, final double ay,
                                 final double bx, final double by) {
        final double dx = ax - bx;
        final double dy = ay - by;
        return dx * dx + dy * dy < 1.0e-18;
    }

    private static double signedArea2(final double[] xy) {
        double a = 0.0;
        final int n = xy.length / 2;
        for (int i = 0; i < n; i++) {
            final int j = (i + 1) % n;
            a += xy[i * 2] * xy[j * 2 + 1] - xy[j * 2] * xy[i * 2 + 1];
        }
        return a;
    }

    private static void reverse(final double[] xy) {
        final int n = xy.length / 2;
        for (int i = 0; i < n / 2; i++) {
            final int j = n - 1 - i;
            final double x = xy[i * 2];
            final double y = xy[i * 2 + 1];
            xy[i * 2] = xy[j * 2];
            xy[i * 2 + 1] = xy[j * 2 + 1];
            xy[j * 2] = x;
            xy[j * 2 + 1] = y;
        }
    }

    // ------------------------------------------------------------------
    // 2D -> 3D / UV
    // ------------------------------------------------------------------

    private static List<Csg.Polygon> build(final ManifoldBridge.Triangulated2D tri,
                                           final Basis b, final PlaneFit fit,
                                           final List<double[]> contours,
                                           final List<List<Csg.Vertex>> contourVerts) {
        final double[][] p2 = tri.points();
        final int np = p2.length;
        final Vector3d[] p3 = new Vector3d[np];
        final double[][] uv = new double[np][2];
        final SnapIndex snap = new SnapIndex(contours, contourVerts);
        final UvLookup lookup = new UvLookup(contours, contourVerts);
        final boolean hasUv = hasUv(contourVerts);
        boolean uvOk = hasUv;

        for (int i = 0; i < np; i++) {
            final double x = p2[i][0];
            final double y = p2[i][1];
            final SnapIndex.Entry se = snap.find(x, y);
            if (se != null) {
                // 精确命中原顶点：几何也用原坐标，避免边界被 Clipper 微移。
                p3[i] = new Vector3d(se.pos());
                if (hasUv) {
                    uv[i][0] = se.u;
                    uv[i][1] = se.v;
                }
            } else {
                p3[i] = new Vector3d(fit.origin)
                        .add(new Vector3d(b.u).mul(x))
                        .add(new Vector3d(b.v).mul(y));
                if (hasUv) {
                    final double[] q = lookup.uv(x, y);
                    if (q == null) {
                        uvOk = false;
                    } else {
                        uv[i][0] = q[0];
                        uv[i][1] = q[1];
                    }
                }
            }
        }
        if (!uvOk) {
            // 混用零/非零 UV 会让 CsgMesh.toMesh 只对部分顶点做投影 ⇒ 整组统一回退。
            for (final double[] q : uv) {
                q[0] = 0.0;
                q[1] = 0.0;
            }
        }

        final Csg.Plane plane = new Csg.Plane(
                new Csg.V3(fit.normal.x, fit.normal.y, fit.normal.z), fit.w);
        final int[] idx = tri.triangles();
        final List<Csg.Polygon> out = new ArrayList<>(idx.length / 3);
        for (int i = 0; i + 2 < idx.length; i += 3) {
            int ia = idx[i];
            int ib = idx[i + 1];
            int ic = idx[i + 2];
            if (ia < 0 || ib < 0 || ic < 0 || ia >= np || ib >= np || ic >= np) {
                continue;
            }
            final Vector3d a = p3[ia];
            final Vector3d b1 = p3[ib];
            final Vector3d c1 = p3[ic];
            final Vector3d cross = new Vector3d(b1).sub(a)
                    .cross(new Vector3d(c1).sub(a), new Vector3d());
            if (cross.dot(fit.normal) < 0.0) {
                final int t = ib;
                ib = ic;
                ic = t;
            }
            if (cross.lengthSquared() < 1.0e-20) {
                continue;
            }
            final boolean zeroUv = !hasUv || !uvOk;
            out.add(new Csg.Polygon(List.of(
                    vertex(p3[ia], fit.normal, zeroUv ? 0.0 : uv[ia][0],
                            zeroUv ? 0.0 : uv[ia][1]),
                    vertex(p3[ib], fit.normal, zeroUv ? 0.0 : uv[ib][0],
                            zeroUv ? 0.0 : uv[ib][1]),
                    vertex(p3[ic], fit.normal, zeroUv ? 0.0 : uv[ic][0],
                            zeroUv ? 0.0 : uv[ic][1])), plane));
        }
        return out.isEmpty() ? null : out;
    }

    private static Csg.Vertex vertex(final Vector3d p, final Vector3d n,
                                     final double u, final double v) {
        return new Csg.Vertex(
                new Csg.V3(p.x, p.y, p.z),
                new Csg.V3(n.x, n.y, n.z),
                new Csg.V3(u, v, 0.0));
    }

    private static boolean hasUv(final List<List<Csg.Vertex>> contourVerts) {
        for (final List<Csg.Vertex> vs : contourVerts) {
            for (final Csg.Vertex v : vs) {
                if (Math.abs(v.uv().x()) > 1.0e-6 || Math.abs(v.uv().y()) > 1.0e-6) {
                    return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 原顶点吸附
    // ------------------------------------------------------------------

    private static final class SnapIndex {
        private static final double CELL = 1.0e-5;
        private final Map<Long, List<Entry>> grid = new HashMap<>();

        record Entry(double x, double y, Vector3d pos, double u, double v) {
        }

        SnapIndex(final List<double[]> contours, final List<List<Csg.Vertex>> verts) {
            for (int s = 0; s < contours.size(); s++) {
                final double[] xy = contours.get(s);
                final List<Csg.Vertex> vs = verts.get(s);
                final int n = xy.length / 2;
                for (int i = 0; i < n; i++) {
                    final Csg.Vertex v = vs.get(i);
                    final Csg.V3 q = v.pos();
                    final double x = xy[i * 2];
                    final double y = xy[i * 2 + 1];
                    grid.computeIfAbsent(key(gx(x), gy(y)), k -> new ArrayList<>())
                            .add(new Entry(x, y, new Vector3d(q.x(), q.y(), q.z()),
                                    v.uv().x(), v.uv().y()));
                }
            }
        }

        Entry find(final double x, final double y) {
            Entry best = null;
            double bestD = SNAP * SNAP;
            final int cx = gx(x);
            final int cy = gy(y);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    final List<Entry> list = grid.get(key(cx + dx, cy + dy));
                    if (list == null) {
                        continue;
                    }
                    for (final Entry e : list) {
                        final double ddx = e.x - x;
                        final double ddy = e.y - y;
                        final double d = ddx * ddx + ddy * ddy;
                        if (d <= bestD) {
                            bestD = d;
                            best = e;
                        }
                    }
                }
            }
            return best;
        }

        private static int gx(final double x) {
            return (int) Math.floor(x / CELL);
        }

        private static int gy(final double y) {
            return (int) Math.floor(y / CELL);
        }

        private static long key(final int x, final int y) {
            return ((long) x << 32) ^ (y & 0xFFFFFFFFL);
        }
    }

    // ------------------------------------------------------------------
    // UV 点在原三角形内插值
    // ------------------------------------------------------------------

    private static final class UvLookup {
        private record Tri(double x0, double y0, double x1, double y1,
                           double x2, double y2,
                           double u0, double v0, double u1, double v1,
                           double u2, double v2) {
        }

        private final List<Tri> tris = new ArrayList<>();
        private final Map<Long, List<Integer>> grid = new HashMap<>();
        private final double cell;

        UvLookup(final List<double[]> contours, final List<List<Csg.Vertex>> verts) {
            double minX = Double.MAX_VALUE;
            double minY = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE;
            double maxY = -Double.MAX_VALUE;
            for (int s = 0; s < contours.size(); s++) {
                final double[] xy = contours.get(s);
                final List<Csg.Vertex> vs = verts.get(s);
                final int n = xy.length / 2;
                for (int i = 0; i < n; i++) {
                    minX = Math.min(minX, xy[i * 2]);
                    maxX = Math.max(maxX, xy[i * 2]);
                    minY = Math.min(minY, xy[i * 2 + 1]);
                    maxY = Math.max(maxY, xy[i * 2 + 1]);
                }
                // CSG 多边形是凸的，扇形三角化就够；只看用于 UV 定位。
                for (int i = 1; i + 1 < n; i++) {
                    final int a = 0;
                    final int b = i;
                    final int c = i + 1;
                    tris.add(new Tri(
                            xy[a * 2], xy[a * 2 + 1],
                            xy[b * 2], xy[b * 2 + 1],
                            xy[c * 2], xy[c * 2 + 1],
                            vs.get(a).uv().x(), vs.get(a).uv().y(),
                            vs.get(b).uv().x(), vs.get(b).uv().y(),
                            vs.get(c).uv().x(), vs.get(c).uv().y()));
                }
            }
            double size = Math.max(maxX - minX, maxY - minY);
            if (!Double.isFinite(size) || size <= 0.0) {
                size = 1.0;
            }
            cell = Math.max(1.0e-9, size / Math.max(1.0,
                    Math.min(1024.0, Math.sqrt(Math.max(1, tris.size())))));
            for (int i = 0; i < tris.size(); i++) {
                final Tri t = tris.get(i);
                final int x0 = gx(Math.min(t.x0, Math.min(t.x1, t.x2)));
                final int x1 = gx(Math.max(t.x0, Math.max(t.x1, t.x2)));
                final int y0 = gy(Math.min(t.y0, Math.min(t.y1, t.y2)));
                final int y1 = gy(Math.max(t.y0, Math.max(t.y1, t.y2)));
                for (int x = x0; x <= x1; x++) {
                    for (int y = y0; y <= y1; y++) {
                        grid.computeIfAbsent(key(x, y), k -> new ArrayList<>()).add(i);
                    }
                }
            }
        }

        /** 返回 {u,v}；点不在任何输入三角形里时返回 null。 */
        double[] uv(final double x, final double y) {
            double su = 0.0;
            double sv = 0.0;
            int hits = 0;
            final int cx = gx(x);
            final int cy = gy(y);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    final List<Integer> list = grid.get(key(cx + dx, cy + dy));
                    if (list == null) {
                        continue;
                    }
                    for (final int idx : list) {
                        final Tri t = tris.get(idx);
                        final double d = (t.y1 - t.y2) * (t.x0 - t.x2)
                                + (t.x2 - t.x1) * (t.y0 - t.y2);
                        if (Math.abs(d) < 1.0e-18) {
                            continue;
                        }
                        final double a = ((t.y1 - t.y2) * (x - t.x2)
                                + (t.x2 - t.x1) * (y - t.y2)) / d;
                        final double b = ((t.y2 - t.y0) * (x - t.x2)
                                + (t.x0 - t.x2) * (y - t.y2)) / d;
                        final double c = 1.0 - a - b;
                        if (a >= -1.0e-7 && b >= -1.0e-7 && c >= -1.0e-7) {
                            su += a * t.u0 + b * t.u1 + c * t.u2;
                            sv += a * t.v0 + b * t.v1 + c * t.v2;
                            hits++;
                        }
                    }
                }
            }
            return hits == 0 ? null : new double[] {su / hits, sv / hits};
        }

        private int gx(final double x) {
            return (int) Math.floor(x / cell);
        }

        private int gy(final double y) {
            return (int) Math.floor(y / cell);
        }

        private static long key(final int x, final int y) {
            return ((long) x << 32) ^ (y & 0xFFFFFFFFL);
        }
    }
}
