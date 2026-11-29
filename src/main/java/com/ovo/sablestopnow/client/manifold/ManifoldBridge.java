package com.ovo.sablestopnow.client.manifold;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.joml.Vector3d;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Manifold C API JNA wrapper (Apache-2.0 native library). */
public final class ManifoldBridge {
    private static volatile boolean failed;
    private static Api api;

    private ManifoldBridge() {
    }

    private interface Api extends Library {
        long manifold_manifold_size();
        long manifold_meshgl64_size();
        long manifold_simple_polygon_size();
        long manifold_polygons_size();
        long manifold_cross_section_size();
        long manifold_triangulation_size();
        Pointer manifold_simple_polygon(Pointer mem, Pointer points, long length);
        Pointer manifold_polygons(Pointer mem, Pointer[] polys, long length);
        Pointer manifold_cross_section_of_polygons(Pointer mem, Pointer polys, int fillRule);
        Pointer manifold_cross_section_to_polygons(Pointer mem, Pointer cs);
        long manifold_polygons_length(Pointer ps);
        long manifold_polygons_simple_length(Pointer ps, long idx);
        Vec2.ByValue manifold_polygons_get_point(Pointer ps, long simpleIdx, long ptIdx);
        Pointer manifold_triangulate(Pointer mem, Pointer ps, double epsilon);
        long manifold_triangulation_num_tri(Pointer tri);
        Pointer manifold_triangulation_tri_verts(Pointer mem, Pointer tri);
        Pointer manifold_revolve(Pointer mem, Pointer polygons, int segments, double degrees);
        void manifold_destruct_simple_polygon(Pointer p);
        void manifold_destruct_polygons(Pointer p);
        void manifold_destruct_cross_section(Pointer cs);
        void manifold_destruct_triangulation(Pointer tri);
        Pointer manifold_meshgl64(Pointer mem, double[] v, long nv, long np,
                                  long[] t, long nt);
        Pointer manifold_meshgl64_merge(Pointer mem, Pointer mesh);
        Pointer manifold_of_meshgl64(Pointer mem, Pointer mesh);
        int manifold_status(Pointer m);
        Pointer manifold_difference(Pointer mem, Pointer a, Pointer b);
        Pointer manifold_simplify(Pointer mem, Pointer m, double tolerance);
        Pointer manifold_get_meshgl64(Pointer mem, Pointer m);
        long manifold_meshgl64_num_vert(Pointer m);
        long manifold_meshgl64_num_tri(Pointer m);
        long manifold_meshgl64_num_prop(Pointer m);
        Pointer manifold_meshgl64_vert_properties(Pointer dest, Pointer m);
        Pointer manifold_meshgl64_tri_verts(Pointer dest, Pointer m);
        void manifold_destruct_manifold(Pointer m);
        void manifold_destruct_meshgl64(Pointer m);
    }

    /** C API 的 ManifoldVec2（两个 double，按值返回）。 */
    public static class Vec2 extends Structure {
        public double x;
        public double y;

        @Override
        protected List<String> getFieldOrder() {
            return List.of("x", "y");
        }

        /** JNA 的按值返回标记；get_point 的 C 返回值是 16 字节结构体。 */
        public static final class ByValue extends Vec2 implements Structure.ByValue {
        }
    }

    /** 一次 2D 平面并集 + 三角化的结果（坐标仍是平面内 2D）。 */
    public record Triangulated2D(double[][] points, int[] triangles, int contours) {
    }

    private static synchronized Api api() {
        if (api != null || failed) return api;
        try {
            if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
                failed = true;
                return null;
            }
            Path dir = Files.createTempDirectory("sablestopnow-manifold");
            Path m = extract(dir, "manifold.dll");
            Path c = extract(dir, "manifoldc.dll");
            System.load(m.toAbsolutePath().toString());
            System.load(c.toAbsolutePath().toString());
            api = Native.load(c.toAbsolutePath().toString(), Api.class);
        } catch (Throwable t) {
            failed = true;
            System.out.println("[manifold] load failed: " + t);
        }
        return api;
    }

    private static Path extract(Path dir, String name) throws Exception {
        String res = "/sablestopnow/native/win-x86_64/" + name;
        try (InputStream in = ManifoldBridge.class.getResourceAsStream(res)) {
            if (in == null) throw new IllegalStateException("missing " + res);
            Path out = dir.resolve(name);
            Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            return out;
        }
    }

    public static SolidMesh.Mesh difference(SolidMesh.Mesh a, SolidMesh.Mesh b) {
        Api c = api();
        if (c == null || a == null || b == null) return null;
        List<Memory> keep = new ArrayList<>();
        List<Pointer> meshes = new ArrayList<>();
        List<Pointer> manifolds = new ArrayList<>();
        try {
            long meshSize = c.manifold_meshgl64_size();
            long manSize = c.manifold_manifold_size();
            Pointer amMesh = mesh(c, keep, meshSize, a);
            Pointer bmMesh = mesh(c, keep, meshSize, b);
            if (amMesh == null || bmMesh == null) return null;
            meshes.add(amMesh);
            meshes.add(bmMesh);
            Pointer mergedA = c.manifold_meshgl64_merge(mem(keep, meshSize), amMesh);
            if (mergedA != null) {
                amMesh = mergedA;
                meshes.add(amMesh);
            }
            Pointer mergedB = c.manifold_meshgl64_merge(mem(keep, meshSize), bmMesh);
            if (mergedB != null) {
                bmMesh = mergedB;
                meshes.add(bmMesh);
            }
            Pointer mA = c.manifold_of_meshgl64(mem(keep, manSize), amMesh);
            Pointer mB = c.manifold_of_meshgl64(mem(keep, manSize), bmMesh);
            if (mA == null || mB == null || c.manifold_status(mA) != 0
                    || c.manifold_status(mB) != 0) {
                if (Boolean.getBoolean("sablestopnow.debugManifold")) {
                    System.out.println("[manifold] reject input: statusA="
                            + (mA == null ? "null" : c.manifold_status(mA))
                            + " statusB=" + (mB == null ? "null" : c.manifold_status(mB))
                            + " trisA=" + (a.indices().length / 3)
                            + " trisB=" + (b.indices().length / 3));
                }
                return null;
            }
            manifolds.add(mA);
            manifolds.add(mB);
            Pointer result = c.manifold_difference(mem(keep, manSize), mA, mB);
            if (result == null || c.manifold_status(result) != 0) {
                if (Boolean.getBoolean("sablestopnow.debugManifold")) {
                    System.out.println("[manifold] reject difference: status="
                            + (result == null ? "null" : c.manifold_status(result)));
                }
                return null;
            }
            manifolds.add(result);
            // 去掉切面边缘 < 2e-3 的残片/短边，不改动正常曲面。
            Pointer simplified = c.manifold_simplify(mem(keep, manSize), result, 5.0e-4);
            if (simplified != null && c.manifold_status(simplified) == 0) {
                result = simplified;
                manifolds.add(result);
            }
            Pointer outMesh = c.manifold_get_meshgl64(mem(keep, meshSize), result);
            if (outMesh == null) return null;
            meshes.add(outMesh);
            int nv = (int) c.manifold_meshgl64_num_vert(outMesh);
            int nt = (int) c.manifold_meshgl64_num_tri(outMesh);
            int np = (int) c.manifold_meshgl64_num_prop(outMesh);
            if (nv <= 0 || nt <= 0 || np < 3) return null;
            Memory p = mem(keep, (long) nv * np * 8);
            Memory t = mem(keep, (long) nt * 3 * 8);
            c.manifold_meshgl64_vert_properties(p, outMesh);
            c.manifold_meshgl64_tri_verts(t, outMesh);
            double[] ps = p.getDoubleArray(0, nv * np);
            long[] ts = t.getLongArray(0, nt * 3);
            int[] idx = new int[nt * 3];
            for (int i = 0; i < idx.length; i++) idx[i] = (int) ts[i];
            // ★ Manifold 不携带 UV：结果顶点的 u/v 全是 0，`CsgMesh.toMesh` 会退化成
            //   **按多边形主轴投影**。圆角/圆孔壁上相邻多边形的"主轴"会在 X/Z 之间翻转，
            //   u 在两条带之间整段跳变 ⇒ 贴图被撕成白色/灰色尖刺（用户实测）。
            //   结果表面必是输入 A/B 的子集 ⇒ 从输入网格把 UV 传回来即可。
            return meshWithTransferredUv(ps, np, idx, new SolidMesh.Mesh[] {a, b});
        } catch (Throwable x) {
            System.out.println("[manifold] difference failed: " + x);
            return null;
        } finally {
            for (Pointer p : meshes) {
                try { c.manifold_destruct_meshgl64(p); } catch (Throwable ignored) { }
            }
            for (Pointer p : manifolds) {
                try { c.manifold_destruct_manifold(p); } catch (Throwable ignored) { }
            }
        }
    }

    /** 用 Manifold 原生 CrossSection.revolve 生成整圈旋转体（轴顶点由库处理）。 */
    public static SolidMesh.Mesh revolve(List<double[]> contours, int segments,
                                         double degrees) {
        Api c = api();
        if (c == null || contours == null || contours.isEmpty()) return null;
        List<Memory> keep = new ArrayList<>();
        List<Pointer> simple = new ArrayList<>();
        List<Pointer> polygons = new ArrayList<>();
        List<Pointer> crossSections = new ArrayList<>();
        List<Pointer> manifolds = new ArrayList<>();
        try {
            long simpleSize = c.manifold_simple_polygon_size();
            long polygonsSize = c.manifold_polygons_size();
            long crossSize = c.manifold_cross_section_size();
            long manSize = c.manifold_manifold_size();
            List<Pointer> simplePtrs = new ArrayList<>();
            for (final double[] contour : contours) {
                if (contour == null || contour.length < 6) {
                    System.out.println("[manifold] revolve: contour too short len="
                            + (contour == null ? "null" : contour.length));
                    return null;
                }
                final int n = contour.length / 2;
                Memory vec = mem(keep, (long) n * 16);
                vec.write(0, contour, 0, n * 2);
                Pointer sp = c.manifold_simple_polygon(mem(keep, simpleSize), vec, n);
                if (sp == null) {
                    System.out.println("[manifold] revolve: simple_polygon null n=" + n);
                    return null;
                }
                simple.add(sp);
                simplePtrs.add(sp);
            }
            Pointer[] ptrs = simplePtrs.toArray(new Pointer[0]);
            Memory ptrArray = mem(keep, (long) ptrs.length * Native.POINTER_SIZE);
            for (int i = 0; i < ptrs.length; i++) {
                ptrArray.setPointer((long) i * Native.POINTER_SIZE, ptrs[i]);
            }
            Pointer polys = c.manifold_polygons(mem(keep, polygonsSize), ptrs, ptrs.length);
            if (polys == null) {
                System.out.println("[manifold] revolve: polygons null count=" + ptrs.length);
                return null;
            }
            polygons.add(polys);
            // POSITIVE = 2；先用 CrossSection 做一次规范化，保证孔/外圈填充分正确。
            Pointer cs = c.manifold_cross_section_of_polygons(
                    mem(keep, crossSize), polys, 2);
            if (cs == null) {
                System.out.println("[manifold] revolve: cross_section null");
                return null;
            }
            crossSections.add(cs);
            Pointer norm = c.manifold_cross_section_to_polygons(
                    mem(keep, polygonsSize), cs);
            if (norm == null) {
                System.out.println("[manifold] revolve: cross_section_to_polygons null");
                return null;
            }
            polygons.add(norm);
            Pointer result = c.manifold_revolve(
                    mem(keep, manSize), norm, Math.max(8, segments), degrees);
            if (result == null || c.manifold_status(result) != 0) {
                System.out.println("[manifold] revolve status="
                        + (result == null ? "null" : c.manifold_status(result)));
                return null;
            }
            manifolds.add(result);
            return extract(c, keep, result);
        } catch (Throwable x) {
            System.out.println("[manifold] revolve failed: " + x);
            return null;
        } finally {
            for (Pointer p : manifolds) {
                try { c.manifold_destruct_manifold(p); } catch (Throwable ignored) { }
            }
            for (Pointer p : crossSections) {
                try { c.manifold_destruct_cross_section(p); } catch (Throwable ignored) { }
            }
            for (Pointer p : polygons) {
                try { c.manifold_destruct_polygons(p); } catch (Throwable ignored) { }
            }
            for (Pointer p : simple) {
                try { c.manifold_destruct_simple_polygon(p); } catch (Throwable ignored) { }
            }
        }
    }

    /**
     * 把一组共面多边形（每条 contour 是 x0,y0,x1,y1,...）投影后求并集，
     * 再做带孔三角化。返回的 points 是**并集轮廓**的扁平顶点，triangles
     * 是这些顶点的索引（Manifold 的 Triangulate 只返回索引）。
     *
     * <p>输入必须已经是正面积（CCW）轮廓；T-junction、重叠、重复三角形
     * 都由 CrossSection 的 POSITIVE 填充规则处理。
     */
    public static Triangulated2D unionAndTriangulate(final List<double[]> contours) {
        return crossSectionTriangulate(contours, 2, 2);
    }

    /**
     * 给草图/拉伸盖面做一次**带孔**的稳健三角化。
     *
     * <p>和 {@link #unionAndTriangulate} 的区别是使用 EVEN_ODD（0）填充规则：
     * 外圈 CCW、孔 CW 组成的草图区域可以直接送入，不要求所有轮廓同向。
     * 返回的三角形保持 CCW，便于 {@code SolidMesh.capTriangle} 直接用。
     */
    public static List<double[][]> triangulateContours(final List<double[]> contours) {
        final Triangulated2D tri = crossSectionTriangulate(contours, 0, 1);
        if (tri == null || tri.triangles() == null || tri.triangles().length < 3) {
            return null;
        }
        final List<double[][]> out = new ArrayList<>(tri.triangles().length / 3);
        for (int i = 0; i + 2 < tri.triangles().length; i += 3) {
            final double[] a = tri.points()[tri.triangles()[i]];
            final double[] b = tri.points()[tri.triangles()[i + 1]];
            final double[] c = tri.points()[tri.triangles()[i + 2]];
            final double cross = (b[0] - a[0]) * (c[1] - a[1])
                    - (c[0] - a[0]) * (b[1] - a[1]);
            if (Math.abs(cross) < 1.0e-14) {
                continue;
            }
            out.add(cross > 0.0
                    ? new double[][] {a, b, c}
                    : new double[][] {a, c, b});
        }
        return out.isEmpty() ? null : out;
    }

    /**
     * 只做 2D 并集，返回**轮廓环**（不三角化）。
     *
     * <p>用途：从一堆共面三角形里恢复真正的外轮廓/孔轮廓。三角形内部的
     * T-junction/重叠边会被 CrossSection 合并掉，得到的面边界不会再出现
     * “一个平面有 839 段”的内部假边。
     *
     * <p>输入每条 contour 是 x0,y0,...；这里会先把负面积环翻成正面积，
     * 再按 POSITIVE 规则求并集。
     */
    public static List<List<double[]>> unionContours(final List<double[]> contours) {
        final Api c = api();
        if (c == null || contours == null || contours.isEmpty()) {
            return null;
        }
        final List<Memory> keep = new ArrayList<>();
        final List<Pointer> simples = new ArrayList<>();
        final List<Pointer> polygons = new ArrayList<>();
        final List<Pointer> crossSections = new ArrayList<>();
        try {
            final long simpleSize = c.manifold_simple_polygon_size();
            final long polygonsSize = c.manifold_polygons_size();
            final long crossSize = c.manifold_cross_section_size();
            final List<Pointer> ptrs = new ArrayList<>();
            for (final double[] contour : contours) {
                if (contour == null || contour.length < 6) {
                    continue;
                }
                double[] src = contour;
                if (signedArea2(contour) < 0.0) {
                    final int n = contour.length / 2;
                    src = new double[contour.length];
                    for (int i = 0; i < n; i++) {
                        src[i * 2] = contour[(n - 1 - i) * 2];
                        src[i * 2 + 1] = contour[(n - 1 - i) * 2 + 1];
                    }
                }
                final int n = src.length / 2;
                final Memory vec = mem(keep, (long) n * 16);
                vec.write(0, src, 0, n * 2);
                final Pointer sp = c.manifold_simple_polygon(
                        mem(keep, simpleSize), vec, n);
                if (sp == null) {
                    return null;
                }
                simples.add(sp);
                ptrs.add(sp);
            }
            if (ptrs.isEmpty()) {
                return null;
            }
            final Pointer[] arr = ptrs.toArray(new Pointer[0]);
            final Memory ptrArray = mem(keep, (long) arr.length * Native.POINTER_SIZE);
            for (int i = 0; i < arr.length; i++) {
                ptrArray.setPointer((long) i * Native.POINTER_SIZE, arr[i]);
            }
            final Pointer ps = c.manifold_polygons(
                    mem(keep, polygonsSize), arr, arr.length);
            if (ps == null) {
                return null;
            }
            polygons.add(ps);
            final Pointer cs = c.manifold_cross_section_of_polygons(
                    mem(keep, crossSize), ps, 2);
            if (cs == null) {
                return null;
            }
            crossSections.add(cs);
            final Pointer out = c.manifold_cross_section_to_polygons(
                    mem(keep, polygonsSize), cs);
            if (out == null) {
                return null;
            }
            polygons.add(out);
            final int nContour = (int) c.manifold_polygons_length(out);
            if (nContour <= 0) {
                return null;
            }
            final List<List<double[]>> loops = new ArrayList<>(nContour);
            for (int i = 0; i < nContour; i++) {
                final long n = c.manifold_polygons_simple_length(out, i);
                if (n < 2) {
                    continue;
                }
                final List<double[]> loop = new ArrayList<>((int) n);
                for (int k = 0; k < n; k++) {
                    final Vec2.ByValue q = c.manifold_polygons_get_point(out, i, k);
                    if (q == null) {
                        return null;
                    }
                    loop.add(new double[] {q.x, q.y});
                }
                loops.add(loop);
            }
            return loops.isEmpty() ? null : loops;
        } catch (final Throwable x) {
            System.out.println("[manifold] face union failed: " + x);
            return null;
        } finally {
            for (final Pointer p : crossSections) {
                try { c.manifold_destruct_cross_section(p); } catch (final Throwable ignored) { }
            }
            for (final Pointer p : polygons) {
                try { c.manifold_destruct_polygons(p); } catch (final Throwable ignored) { }
            }
            for (final Pointer p : simples) {
                try { c.manifold_destruct_simple_polygon(p); } catch (final Throwable ignored) { }
            }
        }
    }

    private static double signedArea2(final double[] p) {
        double a = 0.0;
        final int n = p.length / 2;
        for (int i = 0; i < n; i++) {
            final int j = (i + 1) % n;
            a += p[i * 2] * p[j * 2 + 1] - p[j * 2] * p[i * 2 + 1];
        }
        return a * 0.5;
    }

    private static Triangulated2D crossSectionTriangulate(final List<double[]> contours,
                                                          final int fillRule,
                                                          final int minContours) {
        final Api c = api();
        if (c == null || contours == null || contours.size() < minContours) {
            return null;
        }
        final List<Memory> keep = new ArrayList<>();
        final List<Pointer> simples = new ArrayList<>();
        final List<Pointer> polygons = new ArrayList<>();
        final List<Pointer> crossSections = new ArrayList<>();
        final List<Pointer> triangulations = new ArrayList<>();
        try {
            final long simpleSize = c.manifold_simple_polygon_size();
            final long polygonsSize = c.manifold_polygons_size();
            final long crossSize = c.manifold_cross_section_size();
            final long triSize = c.manifold_triangulation_size();
            final List<Pointer> simplePtrs = new ArrayList<>();
            for (final double[] contour : contours) {
                if (contour == null || contour.length < 6) {
                    return null;
                }
                final int n = contour.length / 2;
                final Memory vec = mem(keep, (long) n * 16);
                vec.write(0, contour, 0, n * 2);
                final Pointer sp = c.manifold_simple_polygon(
                        mem(keep, simpleSize), vec, n);
                if (sp == null) {
                    return null;
                }
                simples.add(sp);
                simplePtrs.add(sp);
            }
            final Pointer[] ptrs = simplePtrs.toArray(new Pointer[0]);
            final Memory ptrArray = mem(keep, (long) ptrs.length * Native.POINTER_SIZE);
            for (int i = 0; i < ptrs.length; i++) {
                ptrArray.setPointer((long) i * Native.POINTER_SIZE, ptrs[i]);
            }
            final Pointer ps = c.manifold_polygons(
                    mem(keep, polygonsSize), ptrs, ptrs.length);
            if (ps == null) {
                return null;
            }
            polygons.add(ps);
            // POSITIVE=2：所有轮廓同向 ⇒ 重叠/相邻区域取并集。
            // EVEN_ODD=0：草图的“外圈 + 孔”按奇偶规则挖孔。
            final Pointer cs = c.manifold_cross_section_of_polygons(
                    mem(keep, crossSize), ps, fillRule);
            if (cs == null) {
                return null;
            }
            crossSections.add(cs);
            final Pointer out = c.manifold_cross_section_to_polygons(
                    mem(keep, polygonsSize), cs);
            if (out == null) {
                return null;
            }
            polygons.add(out);
            final int nContour = (int) c.manifold_polygons_length(out);
            if (nContour <= 0) {
                return null;
            }
            final List<double[]> points = new ArrayList<>();
            for (int i = 0; i < nContour; i++) {
                final long n = c.manifold_polygons_simple_length(out, i);
                for (int k = 0; k < n; k++) {
                    final Vec2.ByValue q = c.manifold_polygons_get_point(out, i, k);
                    if (q == null) {
                        return null;
                    }
                    points.add(new double[] {q.x, q.y});
                }
            }
            if (points.size() < 3) {
                return null;
            }
            final Pointer tri = c.manifold_triangulate(
                    mem(keep, triSize), out, -1.0);
            if (tri == null) {
                return null;
            }
            triangulations.add(tri);
            final int nTri = (int) c.manifold_triangulation_num_tri(tri);
            if (nTri <= 0) {
                return null;
            }
            // 注意：tri_verts 会在自己的 mem 里拷一份，不能和 tri 共用 mem。
            final Pointer triVerts = c.manifold_triangulation_tri_verts(
                    mem(keep, (long) nTri * 3 * 4), tri);
            if (triVerts == null) {
                return null;
            }
            final int[] indices = triVerts.getIntArray(0, nTri * 3);
            return new Triangulated2D(points.toArray(new double[0][]), indices, nContour);
        } catch (final Throwable x) {
            System.out.println("[manifold] planar merge failed: " + x);
            return null;
        } finally {
            for (final Pointer p : triangulations) {
                try { c.manifold_destruct_triangulation(p); } catch (final Throwable ignored) { }
            }
            for (final Pointer p : crossSections) {
                try { c.manifold_destruct_cross_section(p); } catch (final Throwable ignored) { }
            }
            for (final Pointer p : polygons) {
                try { c.manifold_destruct_polygons(p); } catch (final Throwable ignored) { }
            }
            for (final Pointer p : simples) {
                try { c.manifold_destruct_simple_polygon(p); } catch (final Throwable ignored) { }
            }
        }
    }

    private static SolidMesh.Mesh extract(Api c, List<Memory> keep, Pointer result) {
        long meshSize = c.manifold_meshgl64_size();
        Pointer outMesh = c.manifold_get_meshgl64(mem(keep, meshSize), result);
        if (outMesh == null) return null;
        int nv = (int) c.manifold_meshgl64_num_vert(outMesh);
        int nt = (int) c.manifold_meshgl64_num_tri(outMesh);
        int np = (int) c.manifold_meshgl64_num_prop(outMesh);
        if (nv <= 0 || nt <= 0 || np < 3) return null;
        Memory p = mem(keep, (long) nv * np * 8);
        Memory t = mem(keep, (long) nt * 3 * 8);
        c.manifold_meshgl64_vert_properties(p, outMesh);
        c.manifold_meshgl64_tri_verts(t, outMesh);
        double[] ps = p.getDoubleArray(0, nv * np);
        long[] ts = t.getLongArray(0, nt * 3);
        List<SolidMesh.Vertex> vs = new ArrayList<>(nv);
        for (int i = 0; i < nv; i++) {
            vs.add(new SolidMesh.Vertex(new Vector3d(ps[i * np], ps[i * np + 1],
                    ps[i * np + 2]), new Vector3d(0, 0, 1), 0, 0));
        }
        int[] idx = new int[nt * 3];
        for (int i = 0; i < idx.length; i++) idx[i] = (int) ts[i];
        return new SolidMesh.Mesh(vs, idx);
    }

    private static Pointer mesh(Api c, List<Memory> keep, long size, SolidMesh.Mesh m) {
        double[] v = new double[m.vertices().size() * 3];
        for (int i = 0; i < m.vertices().size(); i++) {
            v[i * 3] = m.vertices().get(i).position().x;
            v[i * 3 + 1] = m.vertices().get(i).position().y;
            v[i * 3 + 2] = m.vertices().get(i).position().z;
        }
        int[] src = m.indices();
        long[] t = new long[src.length];
        for (int i = 0; i < src.length; i++) t[i] = src[i] & 0xFFFFFFFFL;
        return c.manifold_meshgl64(mem(keep, size), v, m.vertices().size(), 3,
                t, src.length / 3);
    }

    private static Memory mem(List<Memory> keep, long bytes) {
        Memory m = new Memory(Math.max(bytes, 8));
        keep.add(m);
        return m;
    }

    // ------------------------------------------------------------------
    // 布尔结果的 UV 回传
    // ------------------------------------------------------------------

    /** 结果顶点到源三角形的最远距离（模型格）：超过它才算"没有源面"。 */
    private static final double UV_SNAP = 2.0e-3;

    /**
     * 给 Manifold 差集结果补回 UV。
     *
     * <p>Manifold 的 MeshGL 只带位置，不带我们的 u/v；若在 {@code CsgMesh.toMesh}
     * 里按多边形主轴投影，**曲面**（圆角带、圆孔壁、圆弧凹槽）上相邻多边形的
     * 主轴会在 X/Z 之间翻转 ⇒ u 整段跳变，贴图被撕成白色/灰色尖刺。
     *
     * <p>布尔结果的每个面都来自 A 或 B 的边界，因此把 A/B 的三角形连同 UV
     * 建空间哈希，对每个结果顶点找最近源三角形并插值 UV 即可。找不到源面的
     * 三角形单独拆顶点、按自身主轴投影，绝不把 0 和非 0 的 UV 混在一条边上。
     */
    private static SolidMesh.Mesh meshWithTransferredUv(final double[] ps, final int np,
                                                        final int[] idx,
                                                        final SolidMesh.Mesh[] sources) {
        final int nv = ps.length / np;
        final int nt = idx.length / 3;
        final boolean enabled = Boolean.parseBoolean(
                System.getProperty("sablestopnow.uvTransfer", "true"));
        final double rx = ps[0];
        final double ry = ps[1];
        final double rz = ps[2];
        // ---- 1) 源三角形（局部坐标 + UV + 法线），建空间哈希 ----
        int cap = 0;
        for (final SolidMesh.Mesh src : sources) {
            if (src != null && !src.isEmpty()) {
                cap += src.indices().length / 3;
            }
        }
        final double[] tri = new double[Math.max(1, cap) * 18];
        int ns = 0;
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (final SolidMesh.Mesh src : sources) {
            if (!enabled || src == null || src.isEmpty()) {
                continue;
            }
            final List<SolidMesh.Vertex> vs = src.vertices();
            final int[] si = src.indices();
            int nonZeroUv = 0;
            for (final SolidMesh.Vertex v : vs) {
                if (Math.abs(v.u()) > 1.0e-9 || Math.abs(v.v()) > 1.0e-9) {
                    nonZeroUv++;
                }
            }
            // 源网格自己也没有 UV（旧 Manifold 结果）⇒ 不能拿来传。
            if (vs.isEmpty() || nonZeroUv * 20 < vs.size()) {
                continue;
            }
            for (int i = 0; i + 2 < si.length && ns < cap; i += 3) {
                final SolidMesh.Vertex va = vs.get(si[i]);
                final SolidMesh.Vertex vb = vs.get(si[i + 1]);
                final SolidMesh.Vertex vc = vs.get(si[i + 2]);
                final double[] pa = {va.position().x - rx, va.position().y - ry,
                        va.position().z - rz};
                final double[] pb = {vb.position().x - rx, vb.position().y - ry,
                        vb.position().z - rz};
                final double[] pc = {vc.position().x - rx, vc.position().y - ry,
                        vc.position().z - rz};
                final double[] nr = cross(pa, pb, pc);
                final double len = Math.sqrt(nr[0] * nr[0] + nr[1] * nr[1] + nr[2] * nr[2]);
                if (len < 1.0e-14) {
                    continue;
                }
                final int o = ns * 18;
                tri[o] = pa[0];
                tri[o + 1] = pa[1];
                tri[o + 2] = pa[2];
                tri[o + 3] = pb[0];
                tri[o + 4] = pb[1];
                tri[o + 5] = pb[2];
                tri[o + 6] = pc[0];
                tri[o + 7] = pc[1];
                tri[o + 8] = pc[2];
                tri[o + 9] = va.u();
                tri[o + 10] = va.v();
                tri[o + 11] = vb.u();
                tri[o + 12] = vb.v();
                tri[o + 13] = vc.u();
                tri[o + 14] = vc.v();
                tri[o + 15] = nr[0] / len;
                tri[o + 16] = nr[1] / len;
                tri[o + 17] = nr[2] / len;
                for (int k = 0; k < 3; k++) {
                    final double qx = tri[o + k * 3];
                    final double qy = tri[o + k * 3 + 1];
                    final double qz = tri[o + k * 3 + 2];
                    minX = Math.min(minX, qx);
                    maxX = Math.max(maxX, qx);
                    minY = Math.min(minY, qy);
                    maxY = Math.max(maxY, qy);
                    minZ = Math.min(minZ, qz);
                    maxZ = Math.max(maxZ, qz);
                }
                ns++;
            }
        }
        java.util.Map<Long, int[]> grid = null;
        double cell = 1.0;
        if (ns > 0) {
            double diag = Math.sqrt((maxX - minX) * (maxX - minX)
                    + (maxY - minY) * (maxY - minY) + (maxZ - minZ) * (maxZ - minZ));
            cell = Math.max(0.15, Math.min(2.0, (diag > 0 ? diag : 6.0) / 64.0));
            grid = new java.util.HashMap<>(ns * 2);
            for (int t = 0; t < ns; t++) {
                final int ti = t;
                final int o = t * 18;
                final double x0 = Math.min(tri[o], Math.min(tri[o + 3], tri[o + 6])) - UV_SNAP;
                final double x1 = Math.max(tri[o], Math.max(tri[o + 3], tri[o + 6])) + UV_SNAP;
                final double y0 = Math.min(tri[o + 1], Math.min(tri[o + 4], tri[o + 7])) - UV_SNAP;
                final double y1 = Math.max(tri[o + 1], Math.max(tri[o + 4], tri[o + 7])) + UV_SNAP;
                final double z0 = Math.min(tri[o + 2], Math.min(tri[o + 5], tri[o + 8])) - UV_SNAP;
                final double z1 = Math.max(tri[o + 2], Math.max(tri[o + 5], tri[o + 8])) + UV_SNAP;
                for (int cx = cellOf(x0, cell); cx <= cellOf(x1, cell); cx++) {
                    for (int cy = cellOf(y0, cell); cy <= cellOf(y1, cell); cy++) {
                        for (int cz = cellOf(z0, cell); cz <= cellOf(z1, cell); cz++) {
                            grid.compute(cellKey(cx, cy, cz), (k, old) -> append(old, ti));
                        }
                    }
                }
            }
        }
        // ---- 2) 每个结果三角形**单独**决定 UV，并拆出自己的 3 个顶点 ----
        //    Manifold 结果是共享顶点的：同一个顶点可能同时属于顶面和侧壁，
        //    如果按顶点传 UV，会把侧壁的 UV 带到顶面 ⇒ 三角形被大幅拉伸。
        final List<SolidMesh.Vertex> out = new ArrayList<>(Math.max(nv, nt * 3));
        final int[] ni = new int[idx.length];
        final double[] bary = new double[3];
        final double[] org = {rx, ry, rz};
        final double tol2 = UV_SNAP * UV_SNAP;
        int hit = 0;
        for (int t = 0; t < nt; t++) {
            final int ia = idx[t * 3];
            final int ib = idx[t * 3 + 1];
            final int ic = idx[t * 3 + 2];
            final double[] pa = {ps[ia * np] - rx, ps[ia * np + 1] - ry, ps[ia * np + 2] - rz};
            final double[] pb = {ps[ib * np] - rx, ps[ib * np + 1] - ry, ps[ib * np + 2] - rz};
            final double[] pc = {ps[ic * np] - rx, ps[ic * np + 1] - ry, ps[ic * np + 2] - rz};
            final double[] n = cross(pa, pb, pc);
            final double nl = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
            final double ccx = (pa[0] + pb[0] + pc[0]) / 3.0;
            final double ccy = (pa[1] + pb[1] + pc[1]) / 3.0;
            final double ccz = (pa[2] + pb[2] + pc[2]) / 3.0;
            int best = -1;
            double bestScore = tol2;
            if (grid != null && nl > 1.0e-14) {
                final int cx = cellOf(ccx, cell);
                final int cy = cellOf(ccy, cell);
                final int cz = cellOf(ccz, cell);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            final int[] list = grid.get(cellKey(cx + dx, cy + dy, cz + dz));
                            if (list == null) {
                                continue;
                            }
                            for (final int s : list) {
                                final int o = s * 18;
                                final double d2 = closestBary(ccx, ccy, ccz, tri, o, bary);
                                if (d2 > bestScore) {
                                    continue;
                                }
                                final double dot = n[0] * tri[o + 15] + n[1] * tri[o + 16]
                                        + n[2] * tri[o + 17];
                                final double align = Math.abs(dot) / Math.max(nl, 1.0e-30);
                                if (align < 0.5) {
                                    continue;
                                }
                                final double score = d2 + (1.0 - align) * 1.0e-8;
                                if (score <= bestScore) {
                                    bestScore = score;
                                    best = s;
                                }
                            }
                        }
                    }
                }
            }
            final int base = out.size();
            if (best >= 0) {
                hit++;
                final int o = best * 18;
                for (final double[] q : new double[][] {pa, pb, pc}) {
                    closestBary(q[0], q[1], q[2], tri, o, bary);
                    final double uu = bary[0] * tri[o + 9] + bary[1] * tri[o + 11]
                            + bary[2] * tri[o + 13];
                    final double vv = bary[0] * tri[o + 10] + bary[1] * tri[o + 12]
                            + bary[2] * tri[o + 14];
                    out.add(new SolidMesh.Vertex(
                            new Vector3d(q[0] + rx, q[1] + ry, q[2] + rz),
                            new Vector3d(0, 0, 1), uu, vv));
                }
            } else {
                final int axis = axisOf(n);
                final int a1 = (axis + 1) % 3;
                final int a2 = (axis + 2) % 3;
                for (final double[] q : new double[][] {pa, pb, pc}) {
                    out.add(new SolidMesh.Vertex(new Vector3d(q[0] + rx, q[1] + ry, q[2] + rz),
                            new Vector3d(0, 0, 1), q[a1] - org[a1], q[a2] - org[a2]));
                }
            }
            ni[t * 3] = base;
            ni[t * 3 + 1] = base + 1;
            ni[t * 3 + 2] = base + 2;
        }
        if (Boolean.getBoolean("sablestopnow.debugUv")) {
            System.out.println("[uv] manifold-result srcTris=" + ns
                    + " tris=" + nt + " matched=" + hit);
        }
        return new SolidMesh.Mesh(out, ni);
    }

    /** 三角形法线的主轴（0=X, 1=Y, 2=Z）。 */
    private static int axisOf(final double[] n) {
        return Math.abs(n[0]) >= Math.abs(n[1]) && Math.abs(n[0]) >= Math.abs(n[2])
                ? 0 : (Math.abs(n[1]) >= Math.abs(n[2]) ? 1 : 2);
    }

    /** 点到三角形的最近点（Ericson），返回距离²并写入重心坐标。 */
    private static double closestBary(final double px, final double py, final double pz,
                                      final double[] tri, final int o, final double[] bary) {
        final double ax = tri[o];
        final double ay = tri[o + 1];
        final double az = tri[o + 2];
        final double bx = tri[o + 3];
        final double by = tri[o + 4];
        final double bz = tri[o + 5];
        final double cx = tri[o + 6];
        final double cy = tri[o + 7];
        final double cz = tri[o + 8];
        final double abx = bx - ax;
        final double aby = by - ay;
        final double abz = bz - az;
        final double acx = cx - ax;
        final double acy = cy - ay;
        final double acz = cz - az;
        final double apx = px - ax;
        final double apy = py - ay;
        final double apz = pz - az;
        final double d1 = abx * apx + aby * apy + abz * apz;
        final double d2 = acx * apx + acy * apy + acz * apz;
        if (d1 <= 0.0 && d2 <= 0.0) {
            bary[0] = 1.0;
            bary[1] = 0.0;
            bary[2] = 0.0;
            return apx * apx + apy * apy + apz * apz;
        }
        final double bpx = px - bx;
        final double bpy = py - by;
        final double bpz = pz - bz;
        final double d3 = abx * bpx + aby * bpy + abz * bpz;
        final double d4 = acx * bpx + acy * bpy + acz * bpz;
        if (d3 >= 0.0 && d4 <= d3) {
            bary[0] = 0.0;
            bary[1] = 1.0;
            bary[2] = 0.0;
            return bpx * bpx + bpy * bpy + bpz * bpz;
        }
        final double vc = d1 * d4 - d3 * d2;
        if (vc <= 0.0 && d1 >= 0.0 && d3 <= 0.0) {
            final double v = d1 / (d1 - d3);
            bary[0] = 1.0 - v;
            bary[1] = v;
            bary[2] = 0.0;
            final double qx = apx - v * abx;
            final double qy = apy - v * aby;
            final double qz = apz - v * abz;
            return qx * qx + qy * qy + qz * qz;
        }
        final double cpx = px - cx;
        final double cpy = py - cy;
        final double cpz = pz - cz;
        final double d5 = abx * cpx + aby * cpy + abz * cpz;
        final double d6 = acx * cpx + acy * cpy + acz * cpz;
        if (d6 >= 0.0 && d5 <= d6) {
            bary[0] = 0.0;
            bary[1] = 0.0;
            bary[2] = 1.0;
            return cpx * cpx + cpy * cpy + cpz * cpz;
        }
        final double vb = d5 * d2 - d1 * d6;
        if (vb <= 0.0 && d2 >= 0.0 && d6 <= 0.0) {
            final double w = d2 / (d2 - d6);
            bary[0] = 1.0 - w;
            bary[1] = 0.0;
            bary[2] = w;
            final double qx = apx - w * acx;
            final double qy = apy - w * acy;
            final double qz = apz - w * acz;
            return qx * qx + qy * qy + qz * qz;
        }
        final double va = d3 * d6 - d5 * d4;
        if (va <= 0.0 && (d4 - d3) >= 0.0 && (d5 - d6) >= 0.0) {
            final double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            bary[0] = 0.0;
            bary[1] = 1.0 - w;
            bary[2] = w;
            final double qx = bpx + w * (cx - bx);
            final double qy = bpy + w * (cy - by);
            final double qz = bpz + w * (cz - bz);
            return qx * qx + qy * qy + qz * qz;
        }
        final double denom = 1.0 / (va + vb + vc);
        final double v = vb * denom;
        final double w = vc * denom;
        bary[0] = 1.0 - v - w;
        bary[1] = v;
        bary[2] = w;
        final double qx = apx - (v * abx + w * acx);
        final double qy = apy - (v * aby + w * acy);
        final double qz = apz - (v * abz + w * acz);
        return qx * qx + qy * qy + qz * qz;
    }

    private static int cellOf(final double v, final double cell) {
        return (int) Math.floor(v / cell);
    }

    private static long cellKey(final int x, final int y, final int z) {
        return ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21)
                | (z & 0x1FFFFF);
    }

    private static int[] append(final int[] old, final int v) {
        if (old == null) {
            return new int[] {v};
        }
        final int[] out = java.util.Arrays.copyOf(old, old.length + 1);
        out[old.length] = v;
        return out;
    }

    private static double[] cross(final double[] a, final double[] b, final double[] c) {
        final double abx = b[0] - a[0];
        final double aby = b[1] - a[1];
        final double abz = b[2] - a[2];
        final double acx = c[0] - a[0];
        final double acy = c[1] - a[1];
        final double acz = c[2] - a[2];
        return new double[] {aby * acz - abz * acy, abz * acx - abx * acz,
                abx * acy - aby * acx};
    }
}
