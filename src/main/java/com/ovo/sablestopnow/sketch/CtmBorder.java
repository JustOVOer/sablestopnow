package com.ovo.sablestopnow.sketch;

import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * **连接纹理的"边框"计算** ✓（item 11）。
 *
 * <p>思路：CTM 的边框本质上表达的是"**这个面的某条边/某个角外面还有没有邻居**"。
 * 我们不去采样别人的边框贴图（那需要把 ctm 图集注册进纹理图集，属于另一块工程），
 * 而是**直接从模型自己的面邻接关系**算出该画哪些边框段 —— 于是
 * "面/棱/角"三种情形天然正确 ✓ 且渲染与碰撞同源 ✓
 *
 * <p>输出的是**局部坐标**的线段，交给渲染侧用同一套 3D 棒图元画 ✓
 */
public final class CtmBorder {

    private CtmBorder() {
    }

    /** 边框内缩比例（相对面尺寸）✓ 0.06 = 往面里缩 6%，看起来像贴图边框 */
    public static final double INSET = 0.06;

    /**
     * 给一个面算它需要的**边框段** ✓。
     *
     * <p>判据：把面的三角形投影到自己的平面上取包围盒，
     * 沿 4 条边各取一条内缩线；**只有当该边上没有相邻面时**才输出这一段 ✓
     * 相邻面的判定用"共享顶点"（与 {@code Features} 的共面生长同一套判据 ✓）
     *
     * @param face 目标面
     * @param all  同一实体的所有面（含自己）
     * @return 边框段（局部坐标，两两成对）
     */
    public static List<Vector3d[]> borderOf(final Features.Face face,
                                           final List<Features.Face> all) {
        final List<Vector3d[]> out = new ArrayList<>();
        if (face == null || all == null || face.triangles().isEmpty()) {
            return out;
        }
        // 面的包围盒（在自身的平面内取，足够做"四条边"的近似）
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (final Vector3d[] tri : face.triangles()) {
            for (final Vector3d p : tri) {
                minX = Math.min(minX, p.x);
                minY = Math.min(minY, p.y);
                minZ = Math.min(minZ, p.z);
                maxX = Math.max(maxX, p.x);
                maxY = Math.max(maxY, p.y);
                maxZ = Math.max(maxZ, p.z);
            }
        }
        final double sx = Math.max(1.0e-6, maxX - minX);
        final double sy = Math.max(1.0e-6, maxY - minY);
        final double sz = Math.max(1.0e-6, maxZ - minZ);
        // 选"最薄"的轴作为法线方向 ⇒ 其余两轴构成面内平面 ✓
        final int thin = sz <= sx && sz <= sy ? 2 : (sy <= sx ? 1 : 0);
        final int a1 = (thin + 1) % 3;
        final int a2 = (thin + 2) % 3;
        final double[] lo = {minX, minY, minZ};
        final double[] hi = {maxX, maxY, maxZ};
        final double inset1 = (hi[a1] - lo[a1]) * INSET;
        final double inset2 = (hi[a2] - lo[a2]) * INSET;
        final double plane = (lo[thin] + hi[thin]) * 0.5;
        // 四条边：哪条边上没有邻居 ⇒ 画内缩线
        final boolean[] has = new boolean[4]; // 0=-a1 1=+a1 2=-a2 3=+a2
        for (final Features.Face other : all) {
            if (other == face) {
                continue;
            }
            final int[] sides = sidesTouching(face, other, thin, a1, a2, lo, hi);
            for (int i = 0; i < 4; i++) {
                if (sides[i] > 0) {
                    has[i] = true;
                }
            }
        }
        for (int side = 0; side < 4; side++) {
            if (has[side]) {
                continue;
            }
            final double[] p0 = new double[3];
            final double[] p1 = new double[3];
            p0[thin] = plane;
            p1[thin] = plane;
            if (side == 0 || side == 1) {
                // 沿 a1 的边：线沿 a2 走，位置在 a1 的内缩处
                p0[a1] = side == 0 ? lo[a1] + inset1 : hi[a1] - inset1;
                p1[a1] = p0[a1];
                p0[a2] = lo[a2] + inset2;
                p1[a2] = hi[a2] - inset2;
            } else {
                p0[a2] = side == 2 ? lo[a2] + inset2 : hi[a2] - inset2;
                p1[a2] = p0[a2];
                p0[a1] = lo[a1] + inset1;
                p1[a1] = hi[a1] - inset1;
            }
            out.add(new Vector3d[] {new Vector3d(p0[0], p0[1], p0[2]),
                    new Vector3d(p1[0], p1[1], p1[2])});
        }
        return out;
    }

    /** 一条**带宽度**的边框四边形：outer → inner，四角按外/内顺序 ✓ */
    public record Strip(Vector3d outer0, Vector3d outer1,
                        Vector3d inner1, Vector3d inner0, Vector3d normal,
                        int side, double along0, double along1) {
    }

    /**
     * 贴图式边框：返回沿面**真实边缘**的四边形条带（而不是一条内缩线）。
     *
     * <p>只在该边**没有相邻面**时输出；条带从外边界向内缩 {@link #INSET}，
     * 渲染侧用贴图边缘的像素填满它。
     */
    public static List<Strip> stripsOf(final Features.Face face,
                                       final List<Features.Face> all) {
        final List<Strip> out = new ArrayList<>();
        if (face == null || all == null || face.triangles().isEmpty()) {
            return out;
        }
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (final Vector3d[] tri : face.triangles()) {
            for (final Vector3d p : tri) {
                minX = Math.min(minX, p.x);
                minY = Math.min(minY, p.y);
                minZ = Math.min(minZ, p.z);
                maxX = Math.max(maxX, p.x);
                maxY = Math.max(maxY, p.y);
                maxZ = Math.max(maxZ, p.z);
            }
        }
        final double sx = Math.max(1.0e-6, maxX - minX);
        final double sy = Math.max(1.0e-6, maxY - minY);
        final double sz = Math.max(1.0e-6, maxZ - minZ);
        final int thin = sz <= sx && sz <= sy ? 2 : (sy <= sx ? 1 : 0);
        final int a1 = (thin + 1) % 3;
        final int a2 = (thin + 2) % 3;
        final double[] lo = {minX, minY, minZ};
        final double[] hi = {maxX, maxY, maxZ};
        final double inset1 = (hi[a1] - lo[a1]) * INSET;
        final double inset2 = (hi[a2] - lo[a2]) * INSET;
        final double plane = (lo[thin] + hi[thin]) * 0.5;
        final boolean[] has = new boolean[4];
        for (final Features.Face other : all) {
            if (other == face) {
                continue;
            }
            final int[] sides = sidesTouching(face, other, thin, a1, a2, lo, hi);
            for (int i = 0; i < 4; i++) {
                if (sides[i] > 0) {
                    has[i] = true;
                }
            }
        }
        final Vector3d n = face.normal() == null
                ? new Vector3d(0, 1, 0) : new Vector3d(face.normal()).normalize();
        for (int side = 0; side < 4; side++) {
            // ★ 贴图边框沿**每个平面面的四条边**走（立方体每个面都要有框）。
            //   以前只画“没有相邻面”的边 ⇒ 立方体边都有垂直邻面 ⇒ 一条边框都没有，
            //   用户实测“连接材质完全没生效”。
            final double[] o0 = new double[3];
            final double[] o1 = new double[3];
            final double[] i0 = new double[3];
            final double[] i1 = new double[3];
            for (final double[] p : new double[][] {o0, o1, i0, i1}) {
                p[thin] = plane;
            }
            if (side == 0 || side == 1) {
                final double outer = side == 0 ? lo[a1] : hi[a1];
                final double inner = side == 0 ? lo[a1] + inset1 : hi[a1] - inset1;
                o0[a1] = outer;
                o1[a1] = outer;
                i0[a1] = inner;
                i1[a1] = inner;
                o0[a2] = lo[a2];
                i0[a2] = lo[a2] + inset2;
                o1[a2] = hi[a2];
                i1[a2] = hi[a2] - inset2;
            } else {
                final double outer = side == 2 ? lo[a2] : hi[a2];
                final double inner = side == 2 ? lo[a2] + inset2 : hi[a2] - inset2;
                o0[a2] = outer;
                o1[a2] = outer;
                i0[a2] = inner;
                i1[a2] = inner;
                o0[a1] = lo[a1];
                i0[a1] = lo[a1] + inset1;
                o1[a1] = hi[a1];
                i1[a1] = hi[a1] - inset1;
            }
            out.add(new Strip(new Vector3d(o0[0], o0[1], o0[2]),
                    new Vector3d(o1[0], o1[1], o1[2]),
                    new Vector3d(i1[0], i1[1], i1[2]),
                    new Vector3d(i0[0], i0[1], i0[2]), n, side, 0.0, 0.0));
        }
        return out;
    }

    /**
     * **真实边界**的边框条带：从 {@link Features.Face#triangles()} 提取只出现一次的边，
     * 串成有向外环/孔环，再沿每个顶点做 miter 内偏移。
     *
     * <p>旧版按包围盒四条边画，三角形/凹面/带孔面都会错；这里直接用网格边界。
     *
     * @param width 边框往面内缩的宽度（模型局部单位）
     */
    public static List<Strip> stripsOf(final Features.Face face, final double width) {
        final List<Strip> out = new ArrayList<>();
        if (face == null || face.triangles() == null || face.triangles().isEmpty()
                || face.normal() == null || width <= 0.0) {
            return out;
        }
        final Vector3d n = new Vector3d(face.normal()).normalize();
        if (n.lengthSquared() < 1.0e-12) {
            return out;
        }
        // ★ 破面/碎片不画边框：布尔切割会留下大量面积 ~0.0x 的平面小岛，
        //   它们各自带一圈"闭合"边界 ⇒ 每圈都画边框就是满屏灰色尖刺。
        //   真实面（哪怕是一格的小面）面积也远大于这个阈值。
        if (face.area() < 0.15) {
            return out;
        }
        // 边框段太多的面基本是碎面（真实圆角带 ≈ 内外两条 64~128 段的环）。
        // 这种面画出来只会是满屏尖刺，宁可整块不画。
        if (face.segments() != null && face.segments().size() > 400) {
            return out;
        }

        // ★ 曲面（圆角带）的边框必须用**逐顶点局部法线**做内缩方向：
        //   面级平均法线在圆角带两端是斜的，照着它内缩会切进/切出表面。
        final Map<String, Vector3d> vnormals = new HashMap<>();
        for (final Vector3d[] tri : face.triangles()) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            final Vector3d tn = new Vector3d(tri[1]).sub(tri[0])
                    .cross(new Vector3d(tri[2]).sub(tri[0]));
            if (tn.lengthSquared() < 1.0e-18) {
                continue;
            }
            tn.normalize();
            for (final Vector3d p : tri) {
                vnormals.computeIfAbsent(key(p), k -> new Vector3d()).add(tn);
            }
        }
        for (final Vector3d vn : vnormals.values()) {
            if (vn.lengthSquared() > 1.0e-18) {
                vn.normalize();
            }
        }

        // ★ 直接用 Features 已恢复的**真实面边界**；不要再从三角形重建
        //   edge count。后者会把平面内部的 T-junction 假边当成外轮廓
        //   （一个面 839 段、CTM 边框沿假边画尖刺）。
        List<double[]> boundary = face.segments();
        if (boundary == null || boundary.isEmpty()) {
            // 兼容手工构造的 Face（测试/旧路径）：没有 segments 时退回三角形边界。
            boundary = rawBoundary(face);
        }

        // ★ 无向邻接走环：曲面的边界段方向不保证首尾一致（合并后来自不同小面），
        //   有向 next 链会断在半个环上 ⇒ 曲面的边框一条都画不出来（用户实测）。
        final Map<String, List<String>> adj = new HashMap<>();
        final Map<String, Vector3d> pts = new HashMap<>();
        for (final double[] s : boundary) {
            if (s == null || s.length < 6) {
                continue;
            }
            final Vector3d a = new Vector3d(s[0], s[1], s[2]);
            final Vector3d b = new Vector3d(s[3], s[4], s[5]);
            final String ka = key(a);
            final String kb = key(b);
            if (ka.equals(kb)) {
                continue;
            }
            pts.put(ka, a);
            pts.put(kb, b);
            adj.computeIfAbsent(ka, k -> new ArrayList<>()).add(kb);
            adj.computeIfAbsent(kb, k -> new ArrayList<>()).add(ka);
        }

        final Set<String> used = new HashSet<>();
        for (final String start : new ArrayList<>(adj.keySet())) {
            if (used.contains(start)) {
                continue;
            }
            final List<Vector3d> loop = new ArrayList<>();
            boolean closed = false;
            boolean broken = false;
            String prev = null;
            String cur = start;
            while (cur != null) {
                if (!used.add(cur)) {
                    break;
                }
                final Vector3d p = pts.get(cur);
                final List<String> nbs = adj.get(cur);
                if (p == null || nbs == null || nbs.size() != 2) {
                    broken = true; // 分叉/断链：不是干净的闭合环，不画
                    break;
                }
                loop.add(p);
                final String a = nbs.get(0);
                final String b = nbs.get(1);
                final String nxt = a.equals(prev) ? b : a;
                if (nxt.equals(start)) {
                    closed = true;
                    break;
                }
                prev = cur;
                cur = nxt;
            }
            if (broken || !closed || loop.size() < 3) {
                continue;
            }
            // 绕序统一到面法线：内缩方向依赖它，反了会把边框画到面外。
            final Vector3d loopN = loopNormal(loop);
            if (loopN.dot(n) < 0.0) {
                java.util.Collections.reverse(loop);
            }
            // 细碎的闭合小环（布尔残片/针孔）同样不画：面积太小。
            if (loopArea(loop, n) < 0.01) {
                continue;
            }
            addLoop(out, loop, n, width, vnormals,
                    face.planar() ? 0.03 : 0.006, face.triangles());
        }
        return out;
    }

    private static List<double[]> rawBoundary(final Features.Face face) {
        final List<double[]> out = new ArrayList<>();
        if (face == null || face.triangles() == null) {
            return out;
        }
        final Map<String, Integer> count = new HashMap<>();
        final Map<String, double[]> dir = new HashMap<>();
        for (final Vector3d[] tri : face.triangles()) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            for (int k = 0; k < 3; k++) {
                final Vector3d a = tri[k];
                final Vector3d b = tri[(k + 1) % 3];
                final String ka = key(a);
                final String kb = key(b);
                final String edge = ka.compareTo(kb) <= 0 ? ka + "|" + kb : kb + "|" + ka;
                final int c = count.merge(edge, 1, Integer::sum);
                if (c == 1) {
                    dir.put(edge, new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
                }
            }
        }
        for (final Map.Entry<String, Integer> e : count.entrySet()) {
            if (e.getValue() == 1) {
                final double[] s = dir.get(e.getKey());
                if (s != null) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private static void addLoop(final List<Strip> out, final List<Vector3d> loop,
                                final Vector3d n, final double width,
                                final Map<String, Vector3d> vnormals,
                                final double minLen,
                                final List<Vector3d[]> triangles) {
        final int m = loop.size();
        final Vector3d[] inner = new Vector3d[m];
        final Vector3d[] local = new Vector3d[m];
        for (int i = 0; i < m; i++) {
            local[i] = vnormals.getOrDefault(key(loop.get(i)), n);
            if (local[i].lengthSquared() < 1.0e-18) {
                local[i] = n;
            }
        }
        for (int i = 0; i < m; i++) {
            final Vector3d prev = loop.get((i + m - 1) % m);
            final Vector3d cur = loop.get(i);
            final Vector3d nxt = loop.get((i + 1) % m);
            final Vector3d dPrev = new Vector3d(cur).sub(prev);
            final Vector3d dNext = new Vector3d(nxt).sub(cur);
            if (dPrev.lengthSquared() < 1.0e-18 || dNext.lengthSquared() < 1.0e-18) {
                inner[i] = new Vector3d(cur);
                continue;
            }
            dPrev.normalize();
            dNext.normalize();
            final Vector3d ln = local[i];
            final Vector3d inPrev = ln.cross(dPrev, new Vector3d()).normalize();
            final Vector3d inNext = ln.cross(dNext, new Vector3d()).normalize();
            final Vector3d bis = new Vector3d(inPrev).add(inNext);
            if (bis.lengthSquared() < 1.0e-18) {
                bis.set(inNext);
            }
            bis.normalize();
            double cos = bis.dot(inPrev);
            cos = Math.max(0.25, Math.min(1.0, cos));
            final double len = Math.min(width / cos, width * 4.0);
            inner[i] = new Vector3d(cur).fma(len, bis, new Vector3d());
        }
        // ★★ 孔环修正：环被统一成"绕 +n 逆时针"后，`n×d` 对**外环**指向面内 ✓，
        //   但对**孔环**指向孔洞 ✗ —— 切割产生的孔，边框会画进孔里（用户实测
        //   「洞的边框在洞内侧而不是外侧」）。这里不猜外环/孔环，直接用面自己的
        //   三角形验证：沿内缩方向偏 δ 取一点，只有在
        //     「当前侧不在面上 且 反侧在面上」
        //   时才整体翻转。对平面（孔/凹口）和曲面带（局部法线）都成立。
        if (flipInset(loop, inner, local, triangles, width)) {
            for (int i = 0; i < m; i++) {
                inner[i] = new Vector3d(loop.get(i)).mul(2.0).sub(inner[i]);
            }
        }

        // 面的 2D 参考轴：用于把外法向映射到边框图的四条边（0 下/1 右/2 上/3 左）。
        final Vector3d ref = Math.abs(n.y) > 0.9
                ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
        final Vector3d uAxis = new Vector3d(ref).cross(n).normalize();
        final Vector3d vAxis = new Vector3d(n).cross(uAxis).normalize();

        double along = 0.0;
        for (int i = 0; i < m; i++) {
            final int j = (i + 1) % m;
            final Vector3d o0 = loop.get(i);
            final Vector3d o1 = loop.get(j);
            final double len = o0.distance(o1);
            if (len < 1.0e-9) {
                continue;
            }
            final Vector3d d = new Vector3d(o1).sub(o0).normalize();
            // 条带法线用两端局部法线的平均：曲面边框贴上去才会跟着表面走。
            final Vector3d segN = new Vector3d(local[i]).add(local[j]);
            if (segN.lengthSquared() < 1.0e-18) {
                segN.set(n);
            } else {
                segN.normalize();
            }
            final Vector3d outward = d.cross(segN, new Vector3d()).normalize();
            final double ou = outward.dot(uAxis);
            final double ov = outward.dot(vAxis);
            final int side;
            if (Math.abs(ou) > Math.abs(ov)) {
                side = ou > 0.0 ? 1 : 3;
            } else {
                side = ov > 0.0 ? 2 : 0;
            }
            // 几厘米以下的短边是布尔噪声：画出来只会是一根根细刺。
            // 曲面（圆角带）的边界是密集小段（0.02 左右）串成的**一条**闭合环，
            // 用同一条阈值会把整条边框全部滤掉 —— 曲面的阈值要小一个量级。
            if (len >= minLen) {
                out.add(new Strip(new Vector3d(o0), new Vector3d(o1),
                        new Vector3d(inner[j]), new Vector3d(inner[i]),
                        segN, side, along, along + len));
            }
            along += len;
        }
    }

    private static String key(final Vector3d p) {
        return Math.round(p.x * 1.0e6) + "," + Math.round(p.y * 1.0e6)
                + "," + Math.round(p.z * 1.0e6);
    }

    /** 闭合环的面积（Newell 扇形，局部原点避免 2e7 抵消误差）。 */
    private static double loopArea(final List<Vector3d> loop, final Vector3d n) {
        return Math.abs(loopNormal(loop).dot(n)) * 0.5;
    }

    /** 环的 Newell 法线（未归一化，长度 = 2×面积）。 */
    private static Vector3d loopNormal(final List<Vector3d> loop) {
        final Vector3d sum = new Vector3d();
        if (loop == null || loop.size() < 3) {
            return sum;
        }
        final Vector3d o = loop.get(0);
        final Vector3d e1 = new Vector3d();
        final Vector3d e2 = new Vector3d();
        for (int i = 1; i + 1 < loop.size(); i++) {
            e1.set(loop.get(i)).sub(o);
            e2.set(loop.get(i + 1)).sub(o);
            sum.add(e1.cross(e2, new Vector3d()));
        }
        return sum;
    }

    /** 判断 other 贴着 face 的哪几条边（返回长度 4 的计数数组）✓ */
    private static int[] sidesTouching(final Features.Face face, final Features.Face other,                                       final int thin, final int a1, final int a2,
                                       final double[] lo, final double[] hi) {
        final int[] out = new int[4];
        final double tol = 1.0e-4;
        for (final Vector3d[] t : other.triangles()) {
            for (final Vector3d p : t) {
                // 只认"就在这个面边界上"的顶点（该轴接近边界值）
                final double v1 = axis(p, a1);
                final double v2 = axis(p, a2);
                if (Math.abs(v1 - lo[a1]) < tol) {
                    out[0]++;
                }
                if (Math.abs(v1 - hi[a1]) < tol) {
                    out[1]++;
                }
                if (Math.abs(v2 - lo[a2]) < tol) {
                    out[2]++;
                }
                if (Math.abs(v2 - hi[a2]) < tol) {
                    out[3]++;
                }
            }
        }
        return out;
    }

    private static double axis(final Vector3d p, final int a) {
        return a == 0 ? p.x : (a == 1 ? p.y : p.z);
    }

    // ================================================================
    // 内缩方向校验（孔环 / 凹口 / 曲面带通用）
    // ================================================================

    /**
     * 内缩方向是否需要翻转。
     *
     * <p>取**最长的那条边**做采样（最可靠，不会被细碎短段带偏）：
     * 从中点沿"左手法线"偏 δ 得到 {@code p+}，沿反方向偏 δ 得到 {@code p-}。
     * 只有当 {@code p+} **不在**面上、而 {@code p-} **在**面上时才判定反了。
     * 这个判据同时覆盖：
     * <ul>
     *   <li>外环：内侧是材料（在面上）⇒ 不翻；</li>
     *   <li>孔环：环内是空洞（不在面上）⇒ 翻到材料侧；</li>
     *   <li>曲面带：局部法线给出的切平面两侧，只有一侧还有本面的三角形。</li>
     * </ul>
     */
    private static boolean flipInset(final List<Vector3d> loop, final Vector3d[] inner,
                                     final Vector3d[] local, final List<Vector3d[]> triangles,
                                     final double width) {
        if (triangles == null || triangles.isEmpty() || loop.size() < 3) {
            return false;
        }
        int best = -1;
        double bestLen = 0.0;
        for (int i = 0; i < loop.size(); i++) {
            final double len = loop.get(i).distance(loop.get((i + 1) % loop.size()));
            if (len > bestLen) {
                bestLen = len;
                best = i;
            }
        }
        if (best < 0 || bestLen < 1.0e-3) {
            return false;
        }
        final Vector3d a = loop.get(best);
        final Vector3d b = loop.get((best + 1) % loop.size());
        final Vector3d mid = new Vector3d(a).add(b).mul(0.5);
        final Vector3d along = new Vector3d(b).sub(a).normalize();
        final Vector3d ln = local[best];
        if (ln.lengthSquared() < 1.0e-18) {
            return false;
        }
        final Vector3d left = new Vector3d(ln).cross(along, new Vector3d());
        if (left.lengthSquared() < 1.0e-18) {
            return false;
        }
        left.normalize();
        // δ 要小于半个边长，也不能超过边框宽度（否则会跨过窄条到对面去）。
        final double delta = Math.max(1.0e-3,
                Math.min(Math.min(width, bestLen * 0.45), 0.02));
        final double tol = Math.max(1.5e-3, delta * 0.6);
        final boolean leftOn = onFace(new Vector3d(mid).fma(delta, left, new Vector3d()),
                triangles, tol);
        final boolean rightOn = onFace(new Vector3d(mid).fma(-delta, left, new Vector3d()),
                triangles, tol);
        return !leftOn && rightOn;
    }

    /** 点是否落在面的任一三角形上（距离 ≤ tol）。 */
    private static boolean onFace(final Vector3d p, final List<Vector3d[]> triangles,
                                  final double tol) {
        final double t2 = tol * tol;
        for (final Vector3d[] tri : triangles) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            if (pointTriangleDistanceSq(p, tri[0], tri[1], tri[2]) <= t2) {
                return true;
            }
        }
        return false;
    }

    /**
     * 点到三角形的最近距离平方（Ericson《Real-Time Collision Detection》5.1.5，
     * 分区域取最近特征：顶点 / 边 / 面内部）。
     */
    private static double pointTriangleDistanceSq(final Vector3d p, final Vector3d a,
                                                  final Vector3d b, final Vector3d c) {
        final Vector3d ab = new Vector3d(b).sub(a);
        final Vector3d ac = new Vector3d(c).sub(a);
        final Vector3d ap = new Vector3d(p).sub(a);
        final double d1 = ab.dot(ap);
        final double d2 = ac.dot(ap);
        if (d1 <= 0.0 && d2 <= 0.0) {
            return ap.lengthSquared();
        }
        final Vector3d bp = new Vector3d(p).sub(b);
        final double d3 = ab.dot(bp);
        final double d4 = ac.dot(bp);
        if (d3 >= 0.0 && d4 <= d3) {
            return bp.lengthSquared();
        }
        final double vc = d1 * d4 - d3 * d2;
        if (vc <= 0.0 && d1 >= 0.0 && d3 <= 0.0) {
            final double v = d1 / (d1 - d3);
            final Vector3d q = new Vector3d(a).fma(v, ab, new Vector3d());
            return q.sub(p, new Vector3d()).lengthSquared();
        }
        final Vector3d cp = new Vector3d(p).sub(c);
        final double d5 = ab.dot(cp);
        final double d6 = ac.dot(cp);
        if (d6 >= 0.0 && d5 <= d6) {
            return cp.lengthSquared();
        }
        final double vb = d5 * d2 - d1 * d6;
        if (vb <= 0.0 && d2 >= 0.0 && d6 <= 0.0) {
            final double w = d2 / (d2 - d6);
            final Vector3d q = new Vector3d(a).fma(w, ac, new Vector3d());
            return q.sub(p, new Vector3d()).lengthSquared();
        }
        final double va = d3 * d6 - d5 * d4;
        if (va <= 0.0 && (d4 - d3) >= 0.0 && (d5 - d6) >= 0.0) {
            final double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            final Vector3d q = new Vector3d(b)
                    .fma(w, new Vector3d(c).sub(b), new Vector3d());
            return q.sub(p, new Vector3d()).lengthSquared();
        }
        final double denom = 1.0 / (va + vb + vc);
        final double v = vb * denom;
        final double w = vc * denom;
        final Vector3d q = new Vector3d(a).fma(v, ab, new Vector3d())
                .fma(w, ac, new Vector3d());
        return new Vector3d(p).sub(q).lengthSquared();
    }
}
