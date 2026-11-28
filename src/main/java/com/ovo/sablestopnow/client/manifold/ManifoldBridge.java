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
                    || c.manifold_status(mB) != 0) return null;
            manifolds.add(mA);
            manifolds.add(mB);
            Pointer result = c.manifold_difference(mem(keep, manSize), mA, mB);
            if (result == null || c.manifold_status(result) != 0) return null;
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
            List<SolidMesh.Vertex> vs = new ArrayList<>(nv);
            for (int i = 0; i < nv; i++) {
                vs.add(new SolidMesh.Vertex(new Vector3d(ps[i * np], ps[i * np + 1],
                        ps[i * np + 2]), new Vector3d(0, 0, 1), 0, 0));
            }
            int[] idx = new int[nt * 3];
            for (int i = 0; i < idx.length; i++) idx[i] = (int) ts[i];
            return new SolidMesh.Mesh(vs, idx);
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
                    return null;
                }
                final int n = contour.length / 2;
                Memory vec = mem(keep, (long) n * 16);
                vec.write(0, contour, 0, n * 2);
                Pointer sp = c.manifold_simple_polygon(mem(keep, simpleSize), vec, n);
                if (sp == null) return null;
                simple.add(sp);
                simplePtrs.add(sp);
            }
            Pointer[] ptrs = simplePtrs.toArray(new Pointer[0]);
            Memory ptrArray = mem(keep, (long) ptrs.length * Native.POINTER_SIZE);
            for (int i = 0; i < ptrs.length; i++) {
                ptrArray.setPointer((long) i * Native.POINTER_SIZE, ptrs[i]);
            }
            Pointer polys = c.manifold_polygons(mem(keep, polygonsSize), ptrs, ptrs.length);
            if (polys == null) return null;
            polygons.add(polys);
            // POSITIVE = 2；先用 CrossSection 做一次规范化，保证孔/外圈填充分正确。
            Pointer cs = c.manifold_cross_section_of_polygons(
                    mem(keep, crossSize), polys, 2);
            if (cs == null) return null;
            crossSections.add(cs);
            Pointer norm = c.manifold_cross_section_to_polygons(
                    mem(keep, polygonsSize), cs);
            if (norm == null) return null;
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
}
