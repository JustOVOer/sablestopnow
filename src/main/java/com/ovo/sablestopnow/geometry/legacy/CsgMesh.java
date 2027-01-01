/*
 * CsgMesh.java —— 把我们的渲染网格（SolidMesh）与 CSG 多边形互相转换
 *
 * 本文件里"CSG 部分的结构"来自 csg.js 的 Java 移植（见 {@link Csg} 的版权声明）；
 * 本文件自身的代码（网格互转、坐标变换、锐边提取）是**我们自己写的**，同样以 MIT 发布。
 */
package com.ovo.sablestopnow.geometry.legacy;

import com.ovo.sablestopnow.sketch.SketchPlane;
import com.ovo.sablestopnow.sketch.SolidMesh;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.joml.Vector3d;
import org.joml.Vector3dc;

/** {@link SolidMesh.Mesh} ⇄ {@link Csg.Polygon} 的适配层（含坐标变换与锐边提取）。 */
public final class CsgMesh {

    private CsgMesh() {
    }

    /** 顶点属性变换（不同草图平面之间换算用；null = 原样）。 */
    public interface Xform {
        /** 位置变换 ✓（局部坐标 → 局部坐标）。 */
        double[] pos(double x, double y, double z);

        /** 法线变换 ✓（只转方向，不平移）。 */
        double[] normal(double x, double y, double z);
    }

    /**
     * 由**切割/目标的草图平面**构造一个坐标变换 ✓。
     *
     * <p>我们的网格顶点是"平面局部坐标" {@code (u, v, depth)}（depth 沿平面法线）✓
     * ⇒ 从 {@code from} 到 {@code to} 的换算是：
     * {@code 世界 = from.toLocal(u,v) + n_from·d}，再 {@code (u',v') = to.toPlane(世界)}、{@code d' = to.signedDistance(世界)} ✓
     */
    public static Xform between(final SketchPlane from, final SketchPlane to) {
        if (from == null || to == null) {
            return null;
        }
        final Vector3d fromNormal = from.normal();
        final Vector3d toU = to.axisU();
        final Vector3d toV = to.axisV();
        final Vector3d toNormal = to.normal();
        final Vector3d tmp = new Vector3d();
        return new Xform() {
            @Override
            public double[] pos(final double x, final double y, final double z) {
                final Vector3d local = from.toLocal(x, y).fma(z, fromNormal, new Vector3d());
                to.toPlane(local, tmp);
                return new double[] {tmp.x, tmp.y, to.signedDistance(local)};
            }

            @Override
            public double[] normal(final double x, final double y, final double z) {
                // 方向向量只需要换基（不平移）✓：N·u'、N·v'、N·n' ✓
                final double nx = x * toU.x + y * toU.y + z * toU.z;
                final double ny = x * toV.x + y * toV.y + z * toV.z;
                final double nz = x * toNormal.x + y * toNormal.y + z * toNormal.z;
                return new double[] {nx, ny, nz};
            }
        };
    }

    /** 网格 → CSG 多边形 ✓（三角形；退化三角形直接跳过 ✓）。 */
    public static List<Csg.Polygon> fromMesh(final SolidMesh.Mesh mesh, final Xform xf) {
        final List<Csg.Polygon> out = new ArrayList<>();
        if (mesh == null || mesh.isEmpty()) {
            return out;
        }
        final List<SolidMesh.Vertex> vs = mesh.vertices();
        final int[] idx = mesh.indices();
        for (int i = 0; i + 2 < idx.length; i += 3) {
            final Csg.Vertex[] tri = new Csg.Vertex[3];
            for (int k = 0; k < 3; k++) {
                final SolidMesh.Vertex v = vs.get(idx[i + k]);
                double[] p = {v.position().x, v.position().y, v.position().z};
                double[] n = {v.normal().x, v.normal().y, v.normal().z};
                if (xf != null) {
                    p = xf.pos(p[0], p[1], p[2]);
                    n = xf.normal(n[0], n[1], n[2]);
                }
                tri[k] = new Csg.Vertex(
                        new Csg.V3(p[0], p[1], p[2]),
                        new Csg.V3(n[0], n[1], n[2]),
                        new Csg.V3(v.u(), v.v(), 0.0));
            }
            final Csg.Plane plane = Csg.Plane.fromPoints(
                    tri[0].pos(), tri[1].pos(), tri[2].pos());
            if (plane == null) {
                continue; // 退化三角形：没有平面 ⇒ 跳过 ✓
            }
            final List<Csg.Vertex> verts = new ArrayList<>(3);
            verts.add(tri[0]);
            verts.add(tri[1]);
            verts.add(tri[2]);
            out.add(new Csg.Polygon(verts, plane));
        }
        return out;
    }

    /** CSG 多边形 → 网格 ✓（扇形三角化；UV 与法线沿用 CSG 顶点 ✓ 贴图不丢 ✓）。 */
    public static SolidMesh.Mesh toMesh(final List<Csg.Polygon> polys) {
        final List<SolidMesh.Vertex> vs = new ArrayList<>();
        final List<Integer> idx = new ArrayList<>();
        if (polys == null) {
            return new SolidMesh.Mesh(vs, new int[0]);
        }
        // ★★ UV 回退必须用**相对原点**：
        //   模型局部坐标在 2e7 量级，直接拿 px/py/pz 当 UV（方块量纲）会得到 ~2e7 的 UV。
        //   顶点 UV 最终传给显卡是 float（~7 位有效数字）⇒ 2e7 处**小数部分全丢**！
        //   采样时 UV 的小数部分恒定 ⇒ 整面是**一个 texel 的纯色**（用户实测
        //   "贴图变成纯色，像是被错误拉伸"）。用第一个顶点做原点后 UV 只剩 ~0..100 ✓
        double uvOx = 0.0;
        double uvOy = 0.0;
        double uvOz = 0.0;
        for (final Csg.Polygon p0 : polys) {
            if (p0.vertices.size() >= 3) {
                final Csg.V3 q = p0.vertices.get(0).pos();
                uvOx = q.x();
                uvOy = q.y();
                uvOz = q.z();
                break;
            }
        }
        // ★ 盒式投影的**轴**按"连通曲面片"统一：平面用自己的主轴；圆角带这类
        //   曲面把相邻条带并成一组，整组只用一个轴 —— 否则相邻条带在 45° 附近
        //   来回换轴，u/v 在条带之间整段跳变，贴图碎成白/灰尖刺（用户实测）。
        final int[] axes = uvAxes(polys, uvOx, uvOy, uvOz);
        // ★★ 平滑法线（用户实测「圆角/柱体侧面变成一条条细条」）：
        //   以前每个多边形都用**自己的平面法线** ⇒ 圆角带的每条细条一个朝向，
        //   光照下就是一条条硬边细条。这里按**共享顶点**做面积加权平均：
        //     · 圆周/圆角带：相邻条 normal 只差几度 ⇒ 平均后光滑 ✓
        //     · 方块棱边：90° 的两个面平均后偏离各自 45° ⇒ 超过阈值，仍用各自法线 ✓
        //   所以棱边保持锐利、曲面变光滑，不需要标记"这是曲面"。
        final Map<String, Vector3d> smoothN = new HashMap<>();
        final Map<String, Double> smoothW = new HashMap<>();
        for (final Csg.Polygon p : polys) {
            if (p.vertices == null || p.vertices.size() < 3 || p.plane == null) {
                continue;
            }
            final Vector3d pn = new Vector3d(p.plane.normal.x(), p.plane.normal.y(),
                    p.plane.normal.z());
            if (pn.lengthSquared() < 1.0e-18) {
                continue;
            }
            pn.normalize();
            final double w = Math.max(1.0e-9, polygonArea(p));
            for (final Csg.Vertex v : p.vertices) {
                final String k = key(v.pos());
                smoothN.computeIfAbsent(k, x -> new Vector3d()).fma(w, pn);
                smoothW.merge(k, w, Double::sum);
            }
        }
        final double smoothCos = Math.cos(Math.toRadians(30.0));
        for (int pi = 0; pi < polys.size(); pi++) {
            final Csg.Polygon p = polys.get(pi);
            final List<Csg.Vertex> verts = p.vertices;
            if (verts.size() < 3) {
                continue;
            }
            final int base = vs.size();
            // ★ 法线取**多边形平面的法线**（而不是顶点里存的法线）：
            //   减法会把切割体的多边形翻面，顶点法线若没跟着翻就会"从里面朝外"
            //   ⇒ 光照算出全黑（用户实测："圆角处是黑色的没有贴图"）✗
            final Vector3d pn = p.plane == null ? null
                    : new Vector3d(p.plane.normal.x(), p.plane.normal.y(), p.plane.normal.z())
                            .normalize();
            // ★ 方块贴图必须**与世界格子对齐**：用多边形主轴做平面投影，
            //   u/v 直接取模型坐标。之前沿轮廓弧长/草图坐标的 UV 会让贴图边框
            //   （Create 连接材质的灰边）落在模型内部任意位置 ⇒ "CTM 边框画在
            //   错误的边上"（用户实测）。盒式投影让边框只出现在整数格线处。
            final boolean boxUv = Boolean.parseBoolean(
                    System.getProperty("sablestopnow.boxUv", "true"));
            final int axis = axes[pi];
            final boolean flat = pn != null && Math.max(Math.abs(pn.x),
                    Math.max(Math.abs(pn.y), Math.abs(pn.z))) >= 0.999;
            boolean uvAllZero = true;
            for (final Csg.Vertex v : verts) {
                if (Math.abs(v.uv().x()) > 1.0e-6 || Math.abs(v.uv().y()) > 1.0e-6) {
                    uvAllZero = false;
                    break;
                }
            }
            for (final Csg.Vertex v : verts) {
                final Vector3d n = pn == null
                        ? new Vector3d(v.normal().x(), v.normal().y(), v.normal().z())
                        : pn;
                // 平滑法线：只有平均方向与当前多边形法线夹角 ≤30° 才采用（棱边保持锐利）。
                Vector3d useN = n;
                if (pn != null) {
                    final String nk = key(v.pos());
                    final Vector3d acc = smoothN.get(nk);
                    final Double wsum = smoothW.get(nk);
                    if (acc != null && wsum != null && wsum > 1.0e-12) {
                        final Vector3d avg = new Vector3d(acc).div(wsum);
                        if (avg.lengthSquared() > 1.0e-18) {
                            avg.normalize();
                            if (avg.dot(pn) >= smoothCos) {
                                useN = avg;
                            }
                        }
                    }
                }
                final double px = v.pos().x();
                final double py = v.pos().y();
                final double pz = v.pos().z();
                final double u;
                final double vv;
                // 平面：世界格盒式投影（框线落在整数格线上，和相邻平面对齐）。
                // 曲面（圆角带）：用从输入回传的参数 UV —— 圆角带比贴图边框还窄，
                //   盒式投影会让它在每个整数格线上压出一条白带（实测）。
                if (!uvAllZero && (boxUv ? !flat : true)) {
                    u = v.uv().x();
                    vv = v.uv().y();
                } else if (axis == 0) {
                    u = pz - uvOz;
                    vv = py - uvOy;
                } else if (axis == 1) {
                    u = px - uvOx;
                    vv = pz - uvOz;
                } else {
                    u = px - uvOx;
                    vv = py - uvOy;
                }
                vs.add(new SolidMesh.Vertex(
                        new Vector3d(px, py, pz), new Vector3d(useN), u, vv));
            }
            for (int k = 1; k + 1 < verts.size(); k++) {
                idx.add(base);
                idx.add(base + k);
                idx.add(base + k + 1);
            }
        }
        final int[] arr = new int[idx.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = idx.get(i);
        }
        return new SolidMesh.Mesh(vs, arr);
    }

    /**
     * 每个多边形盒式投影用哪个轴（0=X, 1=Y, 2=Z）。
     *
     * <p>平面多边形用自己的主轴。**曲面**（圆角带/圆孔壁）上相邻条带的法线
     * 只差几度，但主轴会在 45° 附近来回翻（X↔Z、Y↔Z）⇒ u/v 在条带之间整段
     * 跳变，贴图被撕成白/灰尖刺。这里把**共享一条边的曲面多边形**并成一组，
     * 整组用面积加权平均法线的主轴 —— 同一条圆角带只有一个投影方向。
     *
     * <p>平面多边形不参与合并（否则整块大平面会被圆角带带偏），所以圆角
     * 两端与平面相接处只是"换投影"的正常接缝，不会在带内部碎裂。
     */
    private static int[] uvAxes(final List<Csg.Polygon> polys,
                                final double ox, final double oy, final double oz) {
        final int n = polys.size();
        final int[] axes = new int[n];
        final Vector3d[] nrm = new Vector3d[n];
        final double[] area = new double[n];
        final boolean[] flat = new boolean[n];
        final boolean[] usable = new boolean[n];
        for (int i = 0; i < n; i++) {
            final Csg.Polygon p = polys.get(i);
            if (p == null || p.plane == null || p.vertices == null
                    || p.vertices.size() < 3) {
                continue;
            }
            final Vector3d v = new Vector3d(p.plane.normal.x(), p.plane.normal.y(),
                    p.plane.normal.z());
            if (v.lengthSquared() < 1.0e-24) {
                continue;
            }
            v.normalize();
            nrm[i] = v;
            area[i] = polygonArea(p);
            usable[i] = true;
            flat[i] = Math.max(Math.abs(v.x), Math.max(Math.abs(v.y), Math.abs(v.z)))
                    >= 0.999;
        }
        // 顶点（量化到 1e-5，局部原点）→ 多边形；共享**两个**顶点才算共享边。
        final Map<String, List<Integer>> byVert = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (!usable[i] || flat[i]) {
                continue; // 平面不参与曲面分组
            }
            final java.util.Set<String> keys = new java.util.HashSet<>();
            for (final Csg.Vertex v : polys.get(i).vertices) {
                final Csg.V3 q = v.pos();
                keys.add(Math.round((q.x() - ox) * 1.0e5) + ","
                        + Math.round((q.y() - oy) * 1.0e5) + ","
                        + Math.round((q.z() - oz) * 1.0e5));
            }
            for (final String k : keys) {
                byVert.computeIfAbsent(k, x -> new ArrayList<>()).add(i);
            }
        }
        final int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        final Map<Long, Integer> pairs = new HashMap<>();
        for (final List<Integer> list : byVert.values()) {
            for (int a = 0; a < list.size(); a++) {
                for (int b = a + 1; b < list.size(); b++) {
                    final int i = list.get(a);
                    final int j = list.get(b);
                    final int lo = Math.min(i, j);
                    final int hi = Math.max(i, j);
                    final Long key = ((long) lo << 32) | (hi & 0xFFFFFFFFL);
                    final int c = pairs.merge(key, 1, Integer::sum);
                    if (c == 2) {
                        union(parent, i, j);
                    }
                }
            }
        }
        final Map<Integer, Vector3d> groupN = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (!usable[i] || flat[i]) {
                continue;
            }
            groupN.computeIfAbsent(find(parent, i), x -> new Vector3d())
                    .fma(area[i], nrm[i]);
        }
        for (int i = 0; i < n; i++) {
            if (!usable[i]) {
                axes[i] = 1;
                continue;
            }
            Vector3d v = nrm[i];
            if (!flat[i]) {
                final Vector3d g = groupN.get(find(parent, i));
                if (g != null && g.lengthSquared() > 1.0e-18) {
                    v = g;
                }
            }
            axes[i] = Math.abs(v.x) >= Math.abs(v.y) && Math.abs(v.x) >= Math.abs(v.z)
                    ? 0 : (Math.abs(v.y) >= Math.abs(v.z) ? 1 : 2);
        }
        return axes;
    }

    /** 多边形面积（扇形求和；只用于分组权重）。 */
    private static double polygonArea(final Csg.Polygon p) {
        double sum = 0.0;
        final Csg.V3 o = p.vertices.get(0).pos();
        for (int i = 1; i + 1 < p.vertices.size(); i++) {
            final Csg.V3 a = p.vertices.get(i).pos();
            final Csg.V3 b = p.vertices.get(i + 1).pos();
            final double ux = a.x() - o.x();
            final double uy = a.y() - o.y();
            final double uz = a.z() - o.z();
            final double vx = b.x() - o.x();
            final double vy = b.y() - o.y();
            final double vz = b.z() - o.z();
            final double cx = uy * vz - uz * vy;
            final double cy = uz * vx - ux * vz;
            final double cz = ux * vy - uy * vx;
            sum += Math.sqrt(cx * cx + cy * cy + cz * cz) * 0.5;
        }
        return sum;
    }

    private static int find(final int[] parent, final int i) {
        return parent[i] == i ? i : (parent[i] = find(parent, parent[i]));
    }

    private static void union(final int[] parent, final int a, final int b) {
        final int ra = find(parent, a);
        final int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
    }

    /**
     * 从 CSG 结果里提取**要画的棱** ✓（边界边 + 锐边）。
     *
     * <p>为什么必须这么做 ✗✓：切割之后原来的"棱柱轮廓"已经不成立了 ✗
     * 如果还画旧轮廓，玩家会看到"线框是完整的、实体是有洞的" ✓（实测过这种不一致 ✓）
     * <p>做法：把每条边按端点量化后归档，统计相邻面法线夹角；
     * 只有 1 个面（边界）或夹角大于阈值（锐边）的边才画 ✓
     */
    public static List<Vector3d[]> sharpEdges(final List<Csg.Polygon> polys,
                                              final double angleDeg) {
        final Map<String, List<double[]>> edges = new HashMap<>();
        if (polys == null) {
            return new ArrayList<>();
        }
        final double cosLimit = Math.cos(Math.toRadians(angleDeg));
        for (final Csg.Polygon p : polys) {
            final List<Csg.Vertex> vs = p.vertices;
            for (int i = 0; i < vs.size(); i++) {
                final Csg.V3 a = vs.get(i).pos();
                final Csg.V3 b = vs.get((i + 1) % vs.size()).pos();
                final String ka = key(a);
                final String kb = key(b);
                final String key = ka.compareTo(kb) <= 0 ? ka + "|" + kb : kb + "|" + ka;
                edges.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(new double[] {p.plane.normal.x(), p.plane.normal.y(),
                                p.plane.normal.z()});
            }
        }
        final List<Vector3d[]> out = new ArrayList<>();
        for (final Map.Entry<String, List<double[]>> e : edges.entrySet()) {
            final List<double[]> normals = e.getValue();
            boolean keep = normals.size() == 1; // 边界边 ✓
            if (!keep && normals.size() >= 2) {
                final double[] n0 = normals.get(0);
                final double[] n1 = normals.get(1);
                final double d = n0[0] * n1[0] + n0[1] * n1[1] + n0[2] * n1[2];
                keep = d < cosLimit; // 锐边 ✓
            }
            if (!keep) {
                continue;
            }
            final String[] parts = e.getKey().split("\\|");
            out.add(new Vector3d[] {unkey(parts[0]), unkey(parts[1])});
        }
        return out;
    }

    private static String key(final Csg.V3 p) {
        return Math.round(p.x() * 10000.0) + "," + Math.round(p.y() * 10000.0) + ","
                + Math.round(p.z() * 10000.0);
    }

    private static Vector3d unkey(final String s) {
        final String[] q = s.split(",");
        return new Vector3d(Double.parseDouble(q[0]) / 10000.0,
                Double.parseDouble(q[1]) / 10000.0,
                Double.parseDouble(q[2]) / 10000.0);
    }

    /** 结果的包围盒（离线断言用）✓。 */
    public static double[] bounds(final List<Csg.Polygon> polys) {
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (final Csg.Polygon p : polys) {
            for (final Csg.Vertex v : p.vertices) {
                final Vector3dc q = new Vector3d(v.pos().x(), v.pos().y(), v.pos().z());
                minX = Math.min(minX, q.x());
                minY = Math.min(minY, q.y());
                minZ = Math.min(minZ, q.z());
                maxX = Math.max(maxX, q.x());
                maxY = Math.max(maxY, q.y());
                maxZ = Math.max(maxZ, q.z());
            }
        }
        return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
    }
}
