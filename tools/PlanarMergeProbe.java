import com.ovo.sablestopnow.geometry.legacy.PlanarMerge;
import com.ovo.sablestopnow.geometry.legacy.Csg;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 无头验证 Manifold 平面合并：无孔 / T-junction / 孔 / 凹边界 / 多岛 / 大坐标。
 * 运行：
 *   javac -encoding UTF-8 -cp "build/classes/java/main;lib/jna-5.14.0.jar" \
 *       -d build/probe tools/PlanarMergeProbe.java
 *   java -cp "build/probe;build/classes/java/main;src/main/resources;lib/jna-5.14.0.jar" \
 *       PlanarMergeProbe
 */
public final class PlanarMergeProbe {

    private static int failures = 0;

    public static void main(String[] args) {
        log("manifold planar merge probe");
        quad();
        tJunction();
        ring();
        ringUv();
        nested();
        lShape();
        collinearBoundary();
        disjoint();
        overlapUv();
        largeOffset();
        reversedWinding();
        noisyNormal();
        noisyNormalFar();
        nearCoplanar();
        uvTransfer();
        benchGrid();
        reflectionPath();
        if (failures == 0) {
            System.out.println("PLANAR_MERGE_CHECK=OK");
        } else {
            System.out.println("PLANAR_MERGE_CHECK=FAIL failures=" + failures);
            System.exit(1);
        }
    }

    private static void quad() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(0, 0, 0, 1, 0, 0, 1, 1, 0));
        in.add(tri(0, 0, 0, 1, 1, 0, 0, 1, 0));
        check("quad", in, 1.0, 4);
    }

    /** 大三角形 (A,B,C) 与下方两个小三角形 (A,M,D)/(M,B,D)：AB 是 T-junction。 */
    private static void tJunction() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(0, 0, 0, 2, 0, 0, 1, 2, 0));
        in.add(tri(0, 0, 0, 1, -1, 0, 1, 0, 0));
        in.add(tri(1, 0, 0, 1, -1, 0, 2, 0, 0));
        check("t-junction", in, 3.0, 4);
    }

    /** 4x4 外方框，中间 2x2 孔：8 个三角形铺成环，孔必须保留。 */
    private static void ring() {
        final List<Csg.Polygon> in = new ArrayList<>();
        // bottom
        in.add(tri(0, 0, 0, 4, 0, 0, 3, 1, 0));
        in.add(tri(0, 0, 0, 3, 1, 0, 1, 1, 0));
        // right
        in.add(tri(4, 0, 0, 4, 4, 0, 3, 3, 0));
        in.add(tri(4, 0, 0, 3, 3, 0, 3, 1, 0));
        // top
        in.add(tri(4, 4, 0, 0, 4, 0, 1, 3, 0));
        in.add(tri(4, 4, 0, 1, 3, 0, 3, 3, 0));
        // left
        in.add(tri(0, 4, 0, 0, 0, 0, 1, 1, 0));
        in.add(tri(0, 4, 0, 1, 1, 0, 1, 3, 0));
        check("ring-hole", in, 12.0, 8);
    }

    /** 4x4 外方框，中间 2x2 孔，但带 UV：验证孔边界点的 UV 插值。 */
    private static void ringUv() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(triUv(0, 0, 0, 4, 0, 0, 3, 1, 0));
        in.add(triUv(0, 0, 0, 3, 1, 0, 1, 1, 0));
        in.add(triUv(4, 0, 0, 4, 4, 0, 3, 3, 0));
        in.add(triUv(4, 0, 0, 3, 3, 0, 3, 1, 0));
        in.add(triUv(4, 4, 0, 0, 4, 0, 1, 3, 0));
        in.add(triUv(4, 4, 0, 1, 3, 0, 3, 3, 0));
        in.add(triUv(0, 4, 0, 0, 0, 0, 1, 1, 0));
        in.add(triUv(0, 4, 0, 1, 1, 0, 1, 3, 0));
        checkUv("ring-uv", in, 12.0, 8);
    }

    /** 6x6 外框 + 4x4 孔 + 孔内 2x2 岛：测试嵌套孔。 */
    private static void nested() {
        final List<Csg.Polygon> in = new ArrayList<>();
        // ring: outer 6x6, hole 1..5
        in.add(tri(0, 0, 0, 6, 0, 0, 5, 1, 0));
        in.add(tri(0, 0, 0, 5, 1, 0, 1, 1, 0));
        in.add(tri(6, 0, 0, 6, 6, 0, 5, 5, 0));
        in.add(tri(6, 0, 0, 5, 5, 0, 5, 1, 0));
        in.add(tri(6, 6, 0, 0, 6, 0, 1, 5, 0));
        in.add(tri(6, 6, 0, 1, 5, 0, 5, 5, 0));
        in.add(tri(0, 6, 0, 0, 0, 0, 1, 1, 0));
        in.add(tri(0, 6, 0, 1, 1, 0, 1, 5, 0));
        // island 2..4
        in.add(tri(2, 2, 0, 4, 2, 0, 4, 4, 0));
        in.add(tri(2, 2, 0, 4, 4, 0, 2, 4, 0));
        check("nested-hole-island", in, 24.0, 12);
    }

    /** 两个 2x2 正方形错位 1：union 会产生新的交点，UV 必须插值正确。 */
    private static void overlapUv() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(triUv(0, 0, 0, 2, 0, 0, 2, 2, 0));
        in.add(triUv(0, 0, 0, 2, 2, 0, 0, 2, 0));
        in.add(triUv(1, 1, 0, 3, 1, 0, 3, 3, 0));
        in.add(triUv(1, 1, 0, 3, 3, 0, 1, 3, 0));
        checkUv("overlap-uv", in, 7.0, 8);
    }

    /** 2x2 正方形去掉右上 1x1：凹六边形。 */
    private static void lShape() {        final List<Csg.Polygon> in = new ArrayList<>();
        final double[][] outline = {
                {0, 0}, {2, 0}, {2, 1}, {1, 1}, {1, 2}, {0, 2}
        };
        for (int i = 1; i + 1 < outline.length; i++) {
            in.add(tri(outline[0][0], outline[0][1], 0,
                    outline[i][0], outline[i][1], 0,
                    outline[i + 1][0], outline[i + 1][1], 0));
        }
        check("l-shape", in, 3.0, 6);
    }

    /** 2x2 正方形，底边中间有一个共线顶点：union 轮廓应保留它。 */
    private static void collinearBoundary() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(0, 0, 0, 1, 0, 0, 0, 2, 0));
        in.add(tri(1, 0, 0, 2, 0, 0, 2, 2, 0));
        in.add(tri(1, 0, 0, 2, 2, 0, 0, 2, 0));
        check("collinear-boundary", in, 4.0, 5);
    }

    private static void disjoint() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(0, 0, 0, 1, 0, 0, 1, 1, 0));
        in.add(tri(0, 0, 0, 1, 1, 0, 0, 1, 0));
        in.add(tri(2, 0, 0, 3, 0, 0, 3, 1, 0));
        in.add(tri(2, 0, 0, 3, 1, 0, 2, 1, 0));
        check("disjoint", in, 2.0, 8);
    }

    private static void largeOffset() {
        final double o = 2.0e7;
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(o, o, 0, o + 1, o, 0, o + 1, o + 1, 0));
        in.add(tri(o, o, 0, o + 1, o + 1, 0, o, o + 1, 0));
        check("large-offset", in, 1.0, 4);
    }

    private static void reversedWinding() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(0, 0, 0, 1, 0, 0, 1, 1, 0));
        // 顶点反序，但平面仍取 +Z：project() 必须按有向面积翻回来。
        in.add(new Csg.Polygon(List.of(
                vert(0, 0, 0), vert(0, 1, 0), vert(1, 1, 0)),
                new Csg.Plane(new Csg.V3(0, 0, 1), 0)));
        check("reversed", in, 1.0, 4);
    }

    /**
     * 小三角形顶点都在大平面上，但 Csg.Plane 的法线被浮点噪声带偏。
     * 旧分组会因法线点积不够而把它拆成独立面；新分组按顶点到平面距离判定。
     */
    private static void noisyNormal() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(0, 0, 0, 2, 0, 0, 2, 2, 0));
        final Csg.V3 n = new Csg.V3(1.0e-7, 0, 1);
        final double len = Math.sqrt(n.x() * n.x() + n.z() * n.z());
        in.add(new Csg.Polygon(List.of(
                vert(2, 0, 0), vert(2, 0.2, 0), vert(1.8, 0.2, 0)),
                new Csg.Plane(new Csg.V3(n.x() / len, 0, n.z() / len), 0)));
        check("noisy-normal", in, 2.0, 4);
    }

    /** 2e7 世界坐标下的共面四边形，其中一个三角形的 Plane 法线带 1e-7 噪声。
     *  世界坐标下 dot(n,p) 会把这个噪声放大到 ~2 格；局部参考点下应正常合并。 */
    private static void noisyNormalFar() {
        final double o = 2.0e7;
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(o, o, o, o + 1, o, o, o + 1, o + 1, o));
        final Csg.V3 n = new Csg.V3(1.0e-7, 0, 1);
        final double len = Math.sqrt(n.x() * n.x() + n.z() * n.z());
        final Csg.V3 nn = new Csg.V3(n.x() / len, 0, n.z() / len);
        in.add(new Csg.Polygon(List.of(
                vert(o, o, o), vert(o + 1, o + 1, o), vert(o, o + 1, o)),
                new Csg.Plane(nn, nn.x() * o + nn.z() * o)));
        check("noisy-normal-far", in, 1.0, 4);
    }

    private static void nearCoplanar() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(tri(0, 0, 0, 1, 0, 0, 1, 1, 0));
        in.add(tri(0, 0, 0, 1, 1, 0, 0, 1, 0));
        in.add(tri(2, 0, 4.0e-4, 3, 0, 4.0e-4, 3, 1, 4.0e-4));
        in.add(tri(2, 0, 4.0e-4, 3, 1, 4.0e-4, 2, 1, 4.0e-4));
        check("near-coplanar", in, 2.0, 8);
    }

    private static void uvTransfer() {
        final List<Csg.Polygon> in = new ArrayList<>();
        in.add(triUv(0, 0, 0, 1, 0, 0, 1, 1, 0));
        in.add(triUv(0, 0, 0, 1, 1, 0, 0, 1, 0));
        final List<Csg.Polygon> out = PlanarMerge.merge(in, 5.0e-4);
        if (out == null || out.isEmpty()) {
            fail("uv", "merge returned null");
            return;
        }
        double max = 0;
        for (final Csg.Polygon p : out) {
            for (final Csg.Vertex v : p.vertices) {
                max = Math.max(max, Math.abs(v.uv().x() - v.pos().x()));
                max = Math.max(max, Math.abs(v.uv().y() - v.pos().y()));
            }
        }
        log("uv: maxUvError=" + max);
        if (max > 1.0e-6) {
            fail("uv", "uv error " + max);
        }
    }

    /** 32x32 共面小四边形：一个大的平面应被 union 成一个外环，再三角化。 */
    private static void benchGrid() {
        final int n = 32;
        final List<Csg.Polygon> in = new ArrayList<>(n * n * 2);
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                in.add(triUv(i, j, 0, i + 1, j, 0, i + 1, j + 1, 0));
                in.add(triUv(i, j, 0, i + 1, j + 1, 0, i, j + 1, 0));
            }
        }
        final long t = System.nanoTime();
        final List<Csg.Polygon> out = PlanarMerge.merge(in, 5.0e-4);
        final long ms = (System.nanoTime() - t) / 1_000_000L;
        if (out == null || out.isEmpty()) {
            fail("grid", "merge returned null");
            return;
        }
        final double area = area(out);
        final int boundary = boundaryEdges(out);
        final int bad = badEdges(out);
        log("grid32: in=" + in.size() + " out=" + out.size()
                + " area=" + fmt(area) + " boundary=" + boundary
                + " badEdges=" + bad + " ms=" + ms);
        if (Math.abs(area - 1024.0) > 1.0e-4) {
            fail("grid", "area " + area);
        }
        if (boundary != 128) {
            fail("grid", "boundary " + boundary + " != 128");
        }
        if (bad != 0) {
            fail("grid", "bad edges " + bad);
        }
    }

    /** 走 Solid 的反射入口，确认集成层没有把合并结果吞掉。 */
    private static void reflectionPath() {
        try {
            final Class<?> c = Class.forName("com.ovo.sablestopnow.sketch.Solid");
            final java.lang.reflect.Method m = c.getDeclaredMethod(
                    "mergePlanarFaces", List.class, double.class, String.class);
            m.setAccessible(true);
            final List<Csg.Polygon> in = new ArrayList<>();
            in.add(tri(0, 0, 0, 2, 0, 0, 1, 2, 0));
            in.add(tri(0, 0, 0, 1, -1, 0, 1, 0, 0));
            in.add(tri(1, 0, 0, 1, -1, 0, 2, 0, 0));
            final Object r = m.invoke(null, in, 5.0e-4, "probe");
            final int out = r instanceof List<?> list ? list.size() : -1;
            log("reflection: out=" + out);
            if (out != 2) {
                fail("reflection", "expected 2 triangles, got " + out);
            }
        } catch (final Throwable t) {
            fail("reflection", String.valueOf(t));
        }
    }

    private static void check(String name, List<Csg.Polygon> in,
                              double expectArea, int expectBoundary) {
        long t = System.nanoTime();
        final List<Csg.Polygon> out = PlanarMerge.merge(in, 5.0e-4);
        final long ms = (System.nanoTime() - t) / 1_000_000L;
        if (out == null || out.isEmpty()) {
            fail(name, "merge returned null");
            return;
        }
        final double area = area(out);
        final int boundary = boundaryEdges(out);
        final int bad = badEdges(out);
        log(name + ": in=" + in.size() + " out=" + out.size()
                + " area=" + fmt(area) + " boundary=" + boundary
                + " badEdges=" + bad + " ms=" + ms);
        if (Math.abs(area - expectArea) > 1.0e-6) {
            fail(name, "area " + area + " != " + expectArea);
        }
        if (boundary != expectBoundary) {
            fail(name, "boundary " + boundary + " != " + expectBoundary);
        }
        if (bad != 0) {
            fail(name, "edges with count != 1/2: " + bad);
        }
    }

    private static void checkUv(String name, List<Csg.Polygon> in,
                                double expectArea, int expectBoundary) {
        final List<Csg.Polygon> out = PlanarMerge.merge(in, 5.0e-4);
        if (out == null || out.isEmpty()) {
            fail(name, "merge returned null");
            return;
        }
        final double area = area(out);
        final int boundary = boundaryEdges(out);
        final int bad = badEdges(out);
        double maxUv = 0.0;
        for (final Csg.Polygon p : out) {
            for (final Csg.Vertex v : p.vertices) {
                maxUv = Math.max(maxUv, Math.abs(v.uv().x() - v.pos().x()));
                maxUv = Math.max(maxUv, Math.abs(v.uv().y() - v.pos().y()));
            }
        }
        log(name + ": in=" + in.size() + " out=" + out.size()
                + " area=" + fmt(area) + " boundary=" + boundary
                + " badEdges=" + bad + " maxUvError=" + fmt(maxUv));
        if (Math.abs(area - expectArea) > 1.0e-6) {
            fail(name, "area " + area + " != " + expectArea);
        }
        if (boundary != expectBoundary) {
            fail(name, "boundary " + boundary + " != " + expectBoundary);
        }
        if (bad != 0) {
            fail(name, "edges with count != 1/2: " + bad);
        }
        if (maxUv > 1.0e-6) {
            fail(name, "uv error " + maxUv);
        }
    }

    private static Csg.Polygon tri(double... p) {
        return new Csg.Polygon(List.of(
                vert(p[0], p[1], p[2]),
                vert(p[3], p[4], p[5]),
                vert(p[6], p[7], p[8])),
                Csg.Plane.fromPoints(
                        new Csg.V3(p[0], p[1], p[2]),
                        new Csg.V3(p[3], p[4], p[5]),
                        new Csg.V3(p[6], p[7], p[8])));
    }

    private static Csg.Polygon triUv(double... p) {
        return new Csg.Polygon(List.of(
                vertUv(p[0], p[1], p[2]),
                vertUv(p[3], p[4], p[5]),
                vertUv(p[6], p[7], p[8])),
                Csg.Plane.fromPoints(
                        new Csg.V3(p[0], p[1], p[2]),
                        new Csg.V3(p[3], p[4], p[5]),
                        new Csg.V3(p[6], p[7], p[8])));
    }

    private static Csg.Vertex vert(double x, double y, double z) {
        return new Csg.Vertex(new Csg.V3(x, y, z),
                new Csg.V3(0, 0, 1), new Csg.V3(0, 0, 0));
    }

    private static Csg.Vertex vertUv(double x, double y, double z) {
        return new Csg.Vertex(new Csg.V3(x, y, z),
                new Csg.V3(0, 0, 1), new Csg.V3(x, y, 0));
    }

    private static double area(List<Csg.Polygon> polys) {
        double sum = 0;
        for (final Csg.Polygon p : polys) {
            double ax = 0;
            double ay = 0;
            double az = 0;
            for (int i = 0; i < p.vertices.size(); i++) {
                final Csg.V3 a = p.vertices.get(i).pos();
                final Csg.V3 b = p.vertices.get((i + 1) % p.vertices.size()).pos();
                ax += a.y() * b.z() - a.z() * b.y();
                ay += a.z() * b.x() - a.x() * b.z();
                az += a.x() * b.y() - a.y() * b.x();
            }
            sum += 0.5 * Math.sqrt(ax * ax + ay * ay + az * az);
        }
        return sum;
    }

    private static int boundaryEdges(List<Csg.Polygon> polys) {
        final Map<String, Integer> count = new HashMap<>();
        for (final Csg.Polygon p : polys) {
            for (int i = 0; i < p.vertices.size(); i++) {
                final Csg.V3 a = p.vertices.get(i).pos();
                final Csg.V3 b = p.vertices.get((i + 1) % p.vertices.size()).pos();
                count.merge(key(a, b), 1, Integer::sum);
            }
        }
        int n = 0;
        for (final int c : count.values()) {
            if (c == 1) {
                n++;
            }
        }
        return n;
    }

    private static int badEdges(List<Csg.Polygon> polys) {
        final Map<String, Integer> count = new HashMap<>();
        for (final Csg.Polygon p : polys) {
            for (int i = 0; i < p.vertices.size(); i++) {
                final Csg.V3 a = p.vertices.get(i).pos();
                final Csg.V3 b = p.vertices.get((i + 1) % p.vertices.size()).pos();
                count.merge(key(a, b), 1, Integer::sum);
            }
        }
        int n = 0;
        for (final int c : count.values()) {
            if (c != 1 && c != 2) {
                n++;
            }
        }
        return n;
    }

    private static String key(Csg.V3 a, Csg.V3 b) {
        final String ka = q(a);
        final String kb = q(b);
        return ka.compareTo(kb) <= 0 ? ka + "|" + kb : kb + "|" + ka;
    }

    private static String q(Csg.V3 p) {
        return Math.round(p.x() * 1.0e6) + "," + Math.round(p.y() * 1.0e6)
                + "," + Math.round(p.z() * 1.0e6);
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.6f", v);
    }

    private static void log(String s) {
        System.out.println("[probe] " + s);
    }

    private static void fail(String name, String why) {
        failures++;
        System.out.println("[probe] FAIL " + name + ": " + why);
    }
}
