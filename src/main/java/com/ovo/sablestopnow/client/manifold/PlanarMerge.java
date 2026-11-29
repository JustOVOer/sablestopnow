package com.ovo.sablestopnow.client.manifold;

import com.ovo.sablestopnow.sketch.Solid;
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

    /** 小于这个面积（3D 或 2D 的绝对值）当退化片。 */
    private static final double MIN_AREA = 1.0e-12;
    /** 渲染用微面：面积小于此值的残片肉眼不可见，合并后直接丢掉。
     *  典型值 1e-8 格² 对应 0.0001 × 0.0001 格，远低于像素尺寸。 */
    private static final double MIN_OUTPUT_AREA = 1.0e-8;
    /** 输出点吸附回原顶点的容差（平面内 2D 距离）。 */
    private static final double SNAP = 1.0e-6;
    /** 法线同向要求：圆角切向三角形不能混进平面组（约 2.5°）。 */
    private static final double NORMAL_DOT = 0.999;
    /** 平面拟合的最大允许偏差；只并**真正共面**的三角形。
     *  圆角/贝塞尔孔边缘的切向条带即使看起来贴着面，也会偏出 >1e-5。 */
    private static final double PLANE_TOL_MAX = 1.0e-5;

    private PlanarMerge() {
    }

    private static final class Group {
        final List<Csg.Polygon> polys = new ArrayList<>();
        final Vector3d repN = new Vector3d();
        double repW;
    }

    /** 一次 merge 调用的日志预算，避免 6000+ 个碎组刷爆 trace。 */
    private static final class Diag {
        int budget = 24;

        void log(final String s) {
            if (budget-- > 0) {
                Solid.trace(s);
            }
        }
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
        final long t0 = System.nanoTime();
        // ★ 所有平面距离都在**局部参考点**下算。模型在 2e7 世界坐标量级时，
        //   dot(n, p) 与 w 都是 2e7，微小法线误差 × 世界坐标会被放大到几十格；
        //   先减去 ref，距离就回到模型尺寸，5e-4 的容差才有意义。
        final Vector3d ref = referenceOrigin(in);

        final List<Group> groups = new ArrayList<>();
        final Map<Csg.Polygon, Group> groupOf = new IdentityHashMap<>();
        // ★ 按面积从大到小建立参考平面：CSG/Manifold 的细长三角形法线可能被
        //   浮点噪声带偏；如果先拿小碎片当参考平面，会把整块大平面判成“不共面”。
        //   先让大面定平面，再用**顶点到平面的距离**判断加入，法线只用来分正反面。
        final List<Csg.Polygon> ordered = new ArrayList<>();
        for (final Csg.Polygon p : in) {
            if (usable(p)) {
                ordered.add(p);
            }
        }
        ordered.sort((a, b) -> Double.compare(area(b), area(a)));
        for (final Csg.Polygon p : ordered) {
            final Vector3d n = normalOf(p);
            final Vector3d c = centroid(p);
            Group best = null;
            for (final Group g : groups) {
                if (g.repN.dot(n) < NORMAL_DOT) {
                    continue; // 反面/圆角切向三角形不并
                }
                if (!withinPlane(p, g.repN, g.repW, planeTol, ref)) {
                    continue;
                }
                best = g;
                break;
            }
            if (best == null) {
                best = new Group();
                best.repN.set(n);
                best.repW = n.dot(new Vector3d(c).sub(ref));
                groups.add(best);
            }
            best.polys.add(p);
            groupOf.put(p, best);
        }
        if (groups.isEmpty()) {
            return null;
        }
        final Diag diag = new Diag();
        // 关键诊断：坐标为 2e7 时，平直面上孤立成组的三角形最可疑。
        // 它们要么是真正断开的岛，要么是平面判定把它踢出了大组。
        for (final Group g : groups) {
            if (g.polys.size() == 1) {
                final double a = groupArea(g);
                if (a > 0.05 && axisFlat(g.repN)) {
                    diag.log("[pmerge-single] area=" + fmt(a)
                            + " n=(" + fmt(g.repN.x) + "," + fmt(g.repN.y) + ","
                            + fmt(g.repN.z) + ") wLocal=" + fmt(g.repW));
                }
            }
        }

        final List<Csg.Polygon> out = new ArrayList<>(in.size());
        final Set<Group> done = Collections.newSetFromMap(new IdentityHashMap<>());
        int mergedGroups = 0;
        int fallbackGroups = 0;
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
                    merged = mergeGroup(g, planeTol, diag, ref);
                } catch (final Throwable t) {
                    diag.log("[pmerge] group polys=" + g.polys.size()
                            + " reason=exception " + t);
                }
            }
            if (merged != null && !merged.isEmpty()) {
                out.addAll(merged);
                if (g.polys.size() >= 2) {
                    mergedGroups++;
                }
            } else {
                out.addAll(g.polys);
                if (g.polys.size() >= 2) {
                    fallbackGroups++;
                }
            }
        }
        Solid.trace("[pmerge] in=" + in.size() + " groups=" + groups.size()
                + " merged=" + mergedGroups + " fallback=" + fallbackGroups
                + " out=" + out.size()
                + " ms=" + ((System.nanoTime() - t0) / 1_000_000L));
        final int beforeDrop = out.size();
        out.removeIf(p -> area(p) < MIN_OUTPUT_AREA);
        final int dropped = beforeDrop - out.size();
        if (dropped > 0) {
            Solid.trace("[pmerge] droppedMicro=" + dropped
                    + " (area<" + MIN_OUTPUT_AREA + ")");
        }
        return out;
    }

    private static boolean usable(final Csg.Polygon p) {
        return p != null && p.plane != null && p.vertices != null
                && p.vertices.size() >= 3 && area(p) > MIN_AREA;
    }

    /** 面积加权的局部参考点；所有平面距离都相对它计算。 */
    private static Vector3d referenceOrigin(final List<Csg.Polygon> in) {
        double x = 0.0;
        double y = 0.0;
        double z = 0.0;
        double total = 0.0;
        for (final Csg.Polygon p : in) {
            if (!usable(p)) {
                continue;
            }
            final double a = area(p);
            final Vector3d c = centroid(p);
            x += a * c.x;
            y += a * c.y;
            z += a * c.z;
            total += a;
        }
        return total > MIN_AREA
                ? new Vector3d(x / total, y / total, z / total) : new Vector3d();
    }

    /** 多边形的**所有顶点**都落在这个平面容差内 ⇒ 可以并进该组。 */
    private static boolean withinPlane(final Csg.Polygon p, final Vector3d n,
                                       final double w, final double tol,
                                       final Vector3d ref) {
        for (final Csg.Vertex v : p.vertices) {
            final Csg.V3 q = v.pos();
            final double d = Math.abs(n.x * (q.x() - ref.x)
                    + n.y * (q.y() - ref.y) + n.z * (q.z() - ref.z) - w);
            if (d > tol) {
                return false;
            }
        }
        return true;
    }

    private static double groupArea(final Group g) {
        double s = 0.0;
        for (final Csg.Polygon p : g.polys) {
            s += area(p);
        }
        return s;
    }

    /** 轴对齐的平面（立方体面/切割平面）——诊断重点。 */
    private static boolean axisFlat(final Vector3d n) {
        return Math.abs(n.x) > 0.9999 || Math.abs(n.y) > 0.9999
                || Math.abs(n.z) > 0.9999;
    }

    private static List<Csg.Polygon> mergeGroup(final Group g, final double planeTol,
                                                final Diag diag, final Vector3d ref) {
        final double groupArea = groupArea(g);
        final PlaneFit fit = fit(g, planeTol, ref);
        if (fit == null) {
            diag.log("[pmerge] group polys=" + g.polys.size()
                    + " area=" + fmt(groupArea)
                    + " reason=fit maxDev=" + fmt(maxDev(g, g.repN, g.repW, ref))
                    + " n=(" + fmt(g.repN.x) + "," + fmt(g.repN.y) + ","
                    + fmt(g.repN.z) + ") wLocal=" + fmt(g.repW));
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
            diag.log("[pmerge] group polys=" + g.polys.size()
                    + " area=" + fmt(groupArea)
                    + " reason=project contours=" + contours.size());
            return null;
        }
        final ManifoldBridge.Triangulated2D tri =
                ManifoldBridge.unionAndTriangulate(contours);
        if (tri == null || tri.triangles().length < 3) {
            diag.log("[pmerge] group polys=" + g.polys.size()
                    + " area=" + fmt(groupArea)
                    + " contours=" + contours.size() + " reason=native-or-empty");
            return null;
        }
        final BuildResult br = build(tri, b, fit, contours, contourVerts);
        if (br == null || br.polys == null || br.polys.isEmpty()) {
            diag.log("[pmerge] group polys=" + g.polys.size()
                    + " area=" + fmt(groupArea)
                    + " contours=" + tri.contours() + " reason=build");
            return null;
        }
        if (g.polys.size() >= 8 || br.uvFallback || groupArea >= 0.25
                || axisFlat(fit.normal)) {
            diag.log("[pmerge] group polys=" + g.polys.size()
                    + " area=" + fmt(groupArea)
                    + " contours=" + tri.contours() + " points=" + tri.points().length
                    + " tris=" + (tri.triangles().length / 3)
                    + " out=" + br.polys.size() + " uvFallback=" + br.uvFallback
                    + " n=(" + fmt(fit.normal.x) + "," + fmt(fit.normal.y) + ","
                    + fmt(fit.normal.z) + ") w=" + fmt(fit.w)
                    + " ref=(" + fmt(ref.x) + "," + fmt(ref.y) + "," + fmt(ref.z) + ")");
        }
        return br.polys;
    }

    // ------------------------------------------------------------------
    // 平面拟合 / 投影
    // ------------------------------------------------------------------

    private record PlaneFit(Vector3d normal, double w, Vector3d origin) {
    }

    private record BuildResult(List<Csg.Polygon> polys, boolean uvFallback) {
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

    private static PlaneFit fit(final Group g, final double tol, final Vector3d ref) {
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
            wSum += a * (n.x * (c.x - ref.x)
                    + n.y * (c.y - ref.y) + n.z * (c.z - ref.z));
        }
        final Vector3d c = new Vector3d(cx / total, cy / total, cz / total);
        final double wLocal = wSum / total;

        // 组内任何一个顶点离开拟合平面超过 tol ⇒ 不是同一个平面。
        for (final Csg.Polygon p : g.polys) {
            for (final Csg.Vertex v : p.vertices) {
                final Csg.V3 q = v.pos();
                final double d = Math.abs(n.x * (q.x() - ref.x)
                        + n.y * (q.y() - ref.y) + n.z * (q.z() - ref.z) - wLocal);
                if (d > tol) {
                    return null;
                }
            }
        }
        final double dLocal = n.x * (c.x - ref.x) + n.y * (c.y - ref.y)
                + n.z * (c.z - ref.z) - wLocal;
        final Vector3d origin = new Vector3d(
                c.x - n.x * dLocal, c.y - n.y * dLocal, c.z - n.z * dLocal);
        final double wWorld = n.dot(origin);
        return new PlaneFit(n, wWorld, origin);
    }

    /** 组内顶点到指定平面的最大距离（诊断用，局部参考点）。 */
    private static double maxDev(final Group g, final Vector3d n, final double wLocal,
                                 final Vector3d ref) {
        double max = 0.0;
        for (final Csg.Polygon p : g.polys) {
            for (final Csg.Vertex v : p.vertices) {
                final Csg.V3 q = v.pos();
                max = Math.max(max, Math.abs(n.x * (q.x() - ref.x)
                        + n.y * (q.y() - ref.y) + n.z * (q.z() - ref.z) - wLocal));
            }
        }
        return max;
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

    private static BuildResult build(final ManifoldBridge.Triangulated2D tri,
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
        // ★ 一个平面组必须共用**同一个仿射 UV 场**，否则就是混了不同贴图
        //   （典型：圆角切割留下的碎片和普通面同面不同图）⇒ 插值会在整个面上
        //   产生斜向拉伸。整组退回主轴投影，贴图至少是连续、对齐格子的。
        boolean uvOk = hasUv && uvAffine(contours, contourVerts, 0.02);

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
        if (Boolean.getBoolean("sablestopnow.reprojectPlanarUv")) {
            // 平面组统一用**并集平面坐标**做 UV。源三角形 UV 在孔/圆角附近可能
            // 跨贴图边框不连续，插值会抽出白边/尖刺。
            for (int i = 0; i < np; i++) {
                uv[i][0] = p2[i][0];
                uv[i][1] = p2[i][1];
            }
            uvOk = true;
        }

        final Csg.Plane plane = new Csg.Plane(
                new Csg.V3(fit.normal.x, fit.normal.y, fit.normal.z), fit.w);
        final int[] idx = tri.triangles();
        final List<Csg.Polygon> out = new ArrayList<>(idx.length / 3);
        final java.util.Set<String> seen = new java.util.HashSet<>();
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
            // 退化三角形/重复三角形会在孔边叠出白色边框尖刺。
            if (cross.length() * 0.5 < 1.0e-6) {
                continue;
            }
            final String k = triKey(p3[ia], p3[ib], p3[ic]);
            if (!seen.add(k)) {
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
        return new BuildResult(out.isEmpty() ? null : out, hasUv && !uvOk);
    }

    private static String triKey(final Vector3d a, final Vector3d b, final Vector3d c) {
        final String ka = Math.round(a.x * 1e6) + "," + Math.round(a.y * 1e6)
                + "," + Math.round(a.z * 1e6);
        final String kb = Math.round(b.x * 1e6) + "," + Math.round(b.y * 1e6)
                + "," + Math.round(b.z * 1e6);
        final String kc = Math.round(c.x * 1e6) + "," + Math.round(c.y * 1e6)
                + "," + Math.round(c.z * 1e6);
        final String[] s = {ka, kb, kc};
        java.util.Arrays.sort(s);
        return s[0] + "|" + s[1] + "|" + s[2];
    }

    private static Csg.Vertex vertex(final Vector3d p, final Vector3d n,
                                     final double u, final double v) {        return new Csg.Vertex(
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

    /**
     * 平面组的 UV 是否共用**同一个仿射场**（{@code u,v} 是平面 2D 坐标的线性函数）。
     *
     * <p>平面合并会把这个平面上的所有碎片放在一起重新三角化；如果碎片来自
     * 不同贴图（例如普通面和圆角切割残片），原来的 UV 插值会在整面上产生
     * 斜向拉伸。这里先做一次最小二乘拟合：残差超容差就说明不能保留原 UV，
     * 让调用方整组退回主轴投影 —— 至少保证贴图连续、对齐格子。
     */
    private static boolean uvAffine(final List<double[]> contours,
                                    final List<List<Csg.Vertex>> contourVerts,
                                    final double tol) {
        int n = 0;
        for (final List<Csg.Vertex> vs : contourVerts) {
            n += vs.size();
        }
        if (n < 6) {
            return true; // 点太少，无从判断；保留原 UV
        }
        final double[][] ata = new double[3][3];
        final double[] atu = new double[3];
        final double[] atv = new double[3];
        for (int s = 0; s < contours.size(); s++) {
            final double[] xy = contours.get(s);
            final List<Csg.Vertex> vs = contourVerts.get(s);
            for (int i = 0; i < vs.size(); i++) {
                final double x = xy[i * 2];
                final double y = xy[i * 2 + 1];
                final double[] row = {x, y, 1.0};
                for (int a = 0; a < 3; a++) {
                    for (int b = 0; b < 3; b++) {
                        ata[a][b] += row[a] * row[b];
                    }
                    atu[a] += row[a] * vs.get(i).uv().x();
                    atv[a] += row[a] * vs.get(i).uv().y();
                }
            }
        }
        final double[] cu = solve3(ata, atu);
        final double[] cv = solve3(ata, atv);
        if (cu == null || cv == null) {
            return false;
        }
        for (int s = 0; s < contours.size(); s++) {
            final double[] xy = contours.get(s);
            final List<Csg.Vertex> vs = contourVerts.get(s);
            for (int i = 0; i < vs.size(); i++) {
                final double x = xy[i * 2];
                final double y = xy[i * 2 + 1];
                final double ru = vs.get(i).uv().x() - (cu[0] * x + cu[1] * y + cu[2]);
                final double rv = vs.get(i).uv().y() - (cv[0] * x + cv[1] * y + cv[2]);
                if (Math.abs(ru) > tol || Math.abs(rv) > tol) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 3x3 线性方程组（Cramer）；奇异返回 null。 */
    private static double[] solve3(final double[][] m, final double[] rhs) {
        final double det = m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1])
                - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
                + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
        if (Math.abs(det) < 1.0e-18) {
            return null;
        }
        final double[] out = new double[3];
        for (int col = 0; col < 3; col++) {
            final double[][] q = new double[3][3];
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 3; c++) {
                    q[r][c] = c == col ? rhs[r] : m[r][c];
                }
            }
            out[col] = (q[0][0] * (q[1][1] * q[2][2] - q[1][2] * q[2][1])
                    - q[0][1] * (q[1][0] * q[2][2] - q[1][2] * q[2][0])
                    + q[0][2] * (q[1][0] * q[2][1] - q[1][1] * q[2][0])) / det;
        }
        return out;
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

    private static String fmt(final double v) {
        return String.format(java.util.Locale.ROOT, "%.6f", v);
    }
}
