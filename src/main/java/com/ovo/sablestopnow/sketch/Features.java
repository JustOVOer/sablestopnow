package com.ovo.sablestopnow.sketch;

import com.ovo.sablestopnow.geometry.GeometryRuntime;
import com.ovo.sablestopnow.geometry.eval.GeometryTopologyCache;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * **从模型重建几何特征**（面 / 棱 / 顶点）✓ —— 设计见
 * {@code docs/几何特征重建与基准面草图.md}。
 *
 * <p>为什么从**网格**重建而不是从参数化形状：切割（CSG）之后已经没有参数化真相了 ✗
 * ⇒ 统一从 {@link Solid.Placed#mesh()} 走一条路，参数化实体与切割实体都能覆盖 ✓
 * （网格本身就是从参数化生成的 ✓ 面也是精确的 ✓）
 *
 * <h2>算法（紧凑版）</h2>
 * <ol>
 *   <li><b>焊接</b>：位置按 1e-4 量化成 key ⇒ 顶点下标（CSG 会吐出重复顶点 ✓ 不焊会全碎）</li>
 *   <li><b>邻接</b>：把每条边归一成 {@code (min,max)} ⇒ 挂上用它的一到两个三角形</li>
 *   <li><b>共面生长</b>：先按"法线 + 平面偏移"分桶，再在同桶内用共享边做**连通分量** ⇒ 一个面 ✓
 *       （只分桶不做连通会把"两个平行的面"糊成一个 ✗）</li>
 *   <li><b>边界环</b>：只被本面用一次的边 ⇒ 串成环 ⇒ 合并共线 ⇒ **直线边**（参考线就取这些 ✓）</li>
 *   <li>非平面（顶点到平面偏差超容差）⇒ {@link Kind#CURVED}，**不产参考线** ✓</li>
 * </ol>
 *
 * <p>缓存按 {@link Solid.Placed} **实例**（模型一变就换实例 ⇒ 自动失效 ✓ 不用手动清）。
 */
public final class Features {

    private Features() {
    }

    /** 面的平面性。 */
    public enum Kind {
        /** 平面 ✓ 可以当草图基准面、可以产参考线 ✓ */
        PLANAR,
        /** 曲面（圆柱/斜条带…）✗ 不能当基准面、不产参考线 ✓ */
        CURVED,
    }

    /**
     * 一个面 ✓。
     *
     * @param triangles 组成这个面的三角形（每个 3 个顶点，**局部坐标** ✓ 渲染高亮直接用）
     * @param segments  面上的**直线边** ✓ {@code {x1,y1,z1,x2,y2,z2}}（参考线取这些）
     * @param origin    面积质心（平面面的基准面原点 ✓）
     * @param normal    面积加权的单位法线 ✓
     */
    public record Face(int id, Kind kind, Vector3d origin, Vector3d normal,
                       List<Vector3d[]> triangles, List<double[]> segments, double area) {

        public boolean planar() {
            return kind == Kind.PLANAR;
        }
    }

    /** 一个实体的特征图 ✓。 */
    public record Graph(java.util.UUID solidId, List<Face> faces,
                        List<Vector3d[]> edges, List<Vector3d> vertices) {
    }

    /**
     * 把**相邻且法线渐变**的平面块合并成**曲面**面 ✓（修"一个曲面识别成多个平面"✗）。
     *
     * <p>判据（2026-10 重做）：
     * <ul>
     *   <li>法线夹角 ≤ 25°（低模圆柱的一个条带也可能到 30°，取 25° 兼顾两者）；</li>
     *   <li>两块共享任一顶点；</li>
     *   <li><b>两块都得是"窄条"或"小面"</b> —— 这是本次修"圆角曲面点不中"的关键：
     *       以前只看法线，圆角条带的第一块与相邻的大平面**法线恰好相切**（夹角 0°），
     *       于是整个实体被合并成一个"曲面"，悬停时轮廓变成整个实体的外轮廓，
     *       圆角那一圈反而没有独立描边；反过来，微面在合并**之前**就被面积阈值删掉，
     *       小半径圆角的条带全是微面 ⇒ 曲面整块从特征图里消失 ⇒ 鼠标移上去毫无反应 ✗。</li>
     * </ul>
     *
     * <p>现在：只合并"窄条/小面"，大平面永远独立；微面先参与合并，合并后再按面积过滤。
     * 圆角/圆柱的条带会合成一整块曲面，边界由**并集的只出现一次的边**重算（不画内部
     * 细分线），悬停与描边都正常 ✓
     */
    private static List<Face> mergeSmooth(final List<Face> faces, final Vector3d ref) {
        final int n = faces.size();
        if (n < 2) {
            return faces;
        }
        final int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        // 每个面的"窄条程度"只算一次：两两比较时不再遍历三角形
        final double[] aspects = new double[n];
        for (int i = 0; i < n; i++) {
            aspects[i] = aspect(faces.get(i));
        }
        // ★ 普通大面的法线（"主导平面"）：**按同法线的总面积**统计，
        //   而不是看单个面 —— 普通面被 CSG 切成碎片后，碎片面积小，但同一法线的
        //   总面积仍然很大 ⇒ 仍能挡住碎片并入圆角曲面（用户实测的"尖三角形泄漏"）。
        //   圆角条带每一小面的法线都不同，各自面积也小 ⇒ 不会被误当成主导平面。
        final Map<String, Vector3d> normalByKey = new HashMap<>();
        final Map<String, Double> areaByKey = new HashMap<>();
        for (final Face face : faces) {
            final String key = quant(face.normal());
            normalByKey.putIfAbsent(key, face.normal());
            areaByKey.merge(key, face.area(), Double::sum);
        }
        final List<Vector3d> dominants = new ArrayList<>();
        for (final Map.Entry<String, Double> e : areaByKey.entrySet()) {
            if (e.getValue() >= DOMINANT_AREA) {
                dominants.add(normalByKey.get(e.getKey()));
            }
        }
        final int[] dominantOf = new int[n];
        for (int i = 0; i < n; i++) {
            dominantOf[i] = dominantIndex(faces.get(i).normal(), dominants);
        }
        // 顶点 → 共用它的面（按 1e-4 量化，和特征图的焊接同一口径）
        final Map<String, List<Integer>> byVertex = new HashMap<>();
        for (int i = 0; i < n; i++) {
            final java.util.Set<String> keys = new java.util.HashSet<>();
            for (final Vector3d[] tri : faces.get(i).triangles()) {
                for (final Vector3d p : tri) {
                    keys.add(quant(p));
                }
            }
            for (final String key : keys) {
                byVertex.computeIfAbsent(key, x -> new ArrayList<>()).add(i);
            }
        }
        // ★ 只合并**至少共享两个顶点（一条边）**的面：只蹭到一个角的面不并
        //   （尖三角形常常只是搭在一个顶点上，以前按"共享任一顶点"就把它并进来了）。
        final Map<Long, int[]> pairCount = new HashMap<>();
        for (final List<Integer> around : byVertex.values()) {
            for (int i = 0; i < around.size(); i++) {
                for (int j = i + 1; j < around.size(); j++) {
                    final int a = around.get(i);
                    final int b = around.get(j);
                    final int lo = Math.min(a, b);
                    final int hi = Math.max(a, b);
                    final long key = ((long) lo << 32) | (hi & 0xFFFFFFFFL);
                    pairCount.computeIfAbsent(key, x -> new int[1])[0]++;
                }
            }
        }
        for (final Map.Entry<Long, int[]> e : pairCount.entrySet()) {
            final int a = (int) (e.getKey() >>> 32);
            final int b = (int) (e.getKey() & 0xFFFFFFFFL);
            if (find(parent, a) == find(parent, b)) {
                continue;
            }
            // ★ 普通平面被 CSG 切成多块时（共面、共享一个或多个顶点）要重新并回一整块，
            //   否则悬停会只亮一个三角形/多边形（用户实测"普通平面碎掉了"✗）。
            //   共面合并与曲面合并分开：前者不受"窄条/面积比/主导平面"限制，
            //   但仍然要求共享顶点（不能把两块隔空的共面面糊在一起）。
            if (coplanar(faces.get(a), faces.get(b), ref)) {
                // ★ 共面也必须**共享一条边**才并；只碰一个顶点的两块并起来
                //   会得到“一个面多个外环/内部有缝”的假面，悬停描边会连到
                //   不该连的碎片上（7a 拉伸本体实测）。
                if (e.getValue()[0] >= 2) {
                    union(parent, a, b);
                }
                continue;
            }
            if (e.getValue()[0] < 2) {
                continue; // 曲面合并只认共享一条边（≥2 个顶点）
            }
            if (canMerge(faces.get(a), faces.get(b), aspects[a], aspects[b],
                    dominantOf[a], dominantOf[b])) {
                union(parent, a, b);
            }
        }
        final Map<Integer, List<Integer>> groups = new HashMap<>();
        for (int i = 0; i < n; i++) {
            groups.computeIfAbsent(find(parent, i), x -> new ArrayList<>()).add(i);
        }
        final List<Face> out = new ArrayList<>();
        for (final List<Integer> g : groups.values()) {
            if (g.size() == 1) {
                out.add(faces.get(g.get(0)));
                continue;
            }
            // 合并：只有"所有法线都一致"才是平面，否则是曲面 ✓
            final List<Vector3d[]> tris = new ArrayList<>();
            final Vector3d nSum = new Vector3d();
            final Vector3d centroid = new Vector3d();
            double area = 0;
            double maxDev = 0;
            for (final int idx : g) {
                final Face f = faces.get(idx);
                tris.addAll(f.triangles());
                nSum.fma(f.area(), f.normal());
                centroid.fma(f.area(), f.origin());
                area += f.area();
            }
            final Vector3d normal = area > 0 ? nSum.normalize(new Vector3d())
                    : new Vector3d(faces.get(g.get(0)).normal());
            final Vector3d origin = area > 0 ? centroid.div(area, new Vector3d()) : new Vector3d();
            final double w0 = normal.dot(new Vector3d(origin).sub(ref));
            for (final Vector3d[] tri : tris) {
                for (final Vector3d p : tri) {
                    maxDev = Math.max(maxDev, Math.abs(normal.dot(
                            new Vector3d(p).sub(ref)) - w0));
                }
            }
            final Kind kind = maxDev < 1.0e-3 ? Kind.PLANAR : Kind.CURVED;
            // ★ 边界 = 并集里**只出现一次**的边（内部细分线不再画进悬停轮廓）
            final List<double[]> segs = new ArrayList<>();
            boundarySegments(tris, segs);
            out.add(new Face(out.size(), kind, origin, normal, tris, segs, area));
        }
        return out;
    }

    /** 两个平面面**严格共面**（同一朝法线 + 同一局部平面偏移）✓。 */
    private static boolean coplanar(final Face a, final Face b, final Vector3d ref) {
        if (!a.planar() || !b.planar()) {
            return false;
        }
        if (a.normal().dot(b.normal()) < DOMINANT_DOT) {
            return false;
        }
        // ★ 必须在**局部参考点**下比较偏移；模型在 2e7 世界坐标时，
        //   微小法线误差 × 世界坐标会把同一平面放大成几十格的偏移。
        final double da = a.normal().dot(new Vector3d(a.origin()).sub(ref));
        final double db = a.normal().dot(new Vector3d(b.origin()).sub(ref));
        return Math.abs(da - db) < 1.0e-3;
    }

    /** 合并判据：法线近 + 至少一块是窄条/小面 + 尺度相差不大（防止圆角条带吞并大平面）。 */
    private static boolean canMerge(final Face a, final Face b,
                                    final double aspectA, final double aspectB,
                                    final int dominantA, final int dominantB) {
        if (!a.planar() || !b.planar()) {
            return false;
        }
        if (a.normal().dot(b.normal()) < SMOOTH_COS) {
            return false;
        }
        final double minArea = Math.min(a.area(), b.area());
        final double maxArea = Math.max(a.area(), b.area());
        if (minArea < 1.0e-9 || maxArea / minArea > SMOOTH_MAX_AREA_RATIO) {
            return false;
        }
        final boolean small = a.area() < SMOOTH_SMALL_AREA && b.area() < SMOOTH_SMALL_AREA;
        // ★ 细长程度用**旋转不变**的 PCA（见 slenderness）：旧的世界轴包围跨度
        //   会把 45° 的同一根细条算成 ≈1 ⇒「同半径圆角，有的合并、有的不合并」。
        final boolean thin = aspectA >= SMOOTH_MIN_ASPECT && aspectB >= SMOOTH_MIN_ASPECT;
        // ★ 窄条：圆角带的一条可能**很短**（短棱）⇒ 长宽比不够、面积又超过 small 阈值，
        //   但它在短方向上的等效宽度很小（≈ 弧长/分段数）。用"宽度"判据补上这一档。
        final double wa = aspectA > 1.0e-9 ? Math.sqrt(Math.max(0.0, a.area()) / aspectA) : 0.0;
        final double wb = aspectB > 1.0e-9 ? Math.sqrt(Math.max(0.0, b.area()) / aspectB) : 0.0;
        final boolean narrow = wa > 0.0 && wb > 0.0
                && Math.min(wa, wb) < SMOOTH_NARROW_WIDTH;
        if (!small && !thin && !narrow) {
            return false;
        }
        // ★ 细长条**不受**「主导平面」限制：圆角带最外的一条三角形可能正好与大平面
        //   共面（切点处法线完全相同）⇒ 旧规则会在这里把整条带切断、并不起来。
        //   小面（squarish）仍然要求同主导平面，防止把大平面碎片吞进曲面。
        if (!thin && (dominantA != -1 || dominantB != -1) && dominantA != dominantB) {
            return false;
        }
        return true;
    }

    /** 法线与某个"普通大面"严格共面时返回其下标；否则 -1。 */
    private static int dominantIndex(final Vector3d normal, final List<Vector3d> dominants) {
        for (int i = 0; i < dominants.size(); i++) {
            if (normal.dot(dominants.get(i)) >= DOMINANT_DOT) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 面的**细长程度**（与朝向无关）：面内两个主方向的标准差之比。
     *
     * <p>矩形 {@code w×l} ⇒ ≈ {@code l/w}；正方形 ⇒ 1。
     *
     * <p>⚠ 旧实现用**世界轴对齐的 u/v 跨度**（{@link #extents}）：同一根细条
     * 转 45° 后两个方向的包围跨度都变成 {@code (l+w)/√2}，比值 → 1，
     * 于是「同半径圆角，棱的方向不同，有的合并、有的不合并」（用户实测）。
     * 这里改成对顶点做**面积加权的 PCA**，旋转不变。
     */
    public static double slenderness(final Face face) {
        if (face == null || face.normal() == null || face.triangles().isEmpty()) {
            return 0.0;
        }
        final Vector3d n = new Vector3d(face.normal()).normalize();
        if (n.lengthSquared() < 1.0e-18) {
            return 0.0;
        }
        Vector3d u = Math.abs(n.y) > 0.9 ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
        u = n.cross(u, new Vector3d());
        if (u.lengthSquared() < 1.0e-18) {
            u = n.cross(new Vector3d(1, 0, 0), new Vector3d());
        }
        if (u.lengthSquared() < 1.0e-18) {
            return 0.0;
        }
        u.normalize();
        final Vector3d v = n.cross(u, new Vector3d()).normalize();
        // 面积加权的一阶/二阶矩：用**三角形均匀密度的解析积分**（不是顶点取样，
        // 顶点取样会让对角线顶点被重复计入，正方形会算成 √2）。
        double areaSum = 0.0;
        double mx = 0.0;
        double my = 0.0;
        double mxx = 0.0;
        double myy = 0.0;
        double mxy = 0.0;
        for (final Vector3d[] tri : face.triangles()) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            final double ax = tri[0].dot(u);
            final double ay = tri[0].dot(v);
            final double bx = tri[1].dot(u);
            final double by = tri[1].dot(v);
            final double cx = tri[2].dot(u);
            final double cy = tri[2].dot(v);
            final double a = Math.max(0.0,
                    (bx - ax) * (cy - ay) - (cx - ax) * (by - ay)) * 0.5;
            if (a <= 1.0e-14) {
                continue;
            }
            areaSum += a;
            mx += a * (ax + bx + cx) / 3.0;
            my += a * (ay + by + cy) / 3.0;
            mxx += a * (ax * ax + bx * bx + cx * cx
                    + ax * bx + bx * cx + cx * ax) / 6.0;
            myy += a * (ay * ay + by * by + cy * cy
                    + ay * by + by * cy + cy * ay) / 6.0;
            mxy += a * (2.0 * (ax * ay + bx * by + cx * cy)
                    + ax * by + ay * bx + bx * cy + by * cx + cx * ay + cy * ax) / 12.0;
        }
        if (areaSum <= 1.0e-14) {
            return 0.0;
        }
        final double mu = mx / areaSum;
        final double mv = my / areaSum;
        final double suu = mxx / areaSum - mu * mu;
        final double svv = myy / areaSum - mv * mv;
        final double suv = mxy / areaSum - mu * mv;
        // 主方差：λ = (suu+svv)/2 ± sqrt(((suu-svv)/2)² + suv²)
        final double half = (suu + svv) * 0.5;
        final double d = Math.sqrt(Math.max(0.0,
                (suu - svv) * 0.5 * (suu - svv) * 0.5 + suv * suv));
        final double lMax = half + d;
        final double lMin = half - d;
        if (lMin <= 1.0e-14) {
            return lMax <= 1.0e-14 ? 0.0 : 1.0e6; // 完全退化成一条线
        }
        return Math.sqrt(lMax / lMin);
    }

    /** 面的两个最大平面跨度之比（长条 ≫ 1，方块 ≈ 1）。 */
    private static double aspect(final Face face) {
        return slenderness(face);
    }

    /**
     * 面在**短方向**上的等效宽度（矩形 {@code w×l} 正好给出 {@code w}）。
     *
     * <p>用来判断"这是圆角带的一条窄条吗" —— 比面积阈值可靠：圆角条带可能很长
     * （长棱），面积不小，但它**窄**；大平面的等效宽度是整块面的尺寸。
     */
    public static double minorWidth(final Face face) {
        final double s = slenderness(face);
        if (s <= 1.0e-9) {
            return 0.0;
        }
        return Math.sqrt(Math.max(0.0, face.area()) / s);
    }

    /** 面在其平面内的两个方向的跨度 ✓。 */
    private static double[] extents(final Face face) {
        final Vector3d n = new Vector3d(face.normal()).normalize();
        Vector3d u = n.cross(new Vector3d(0, 1, 0), new Vector3d());
        if (u.lengthSquared() < 1.0e-9) {
            u = n.cross(new Vector3d(1, 0, 0), new Vector3d());
        }
        u.normalize();
        final Vector3d v = n.cross(u, new Vector3d()).normalize();
        double minU = Double.MAX_VALUE;
        double maxU = -Double.MAX_VALUE;
        double minV = Double.MAX_VALUE;
        double maxV = -Double.MAX_VALUE;
        for (final Vector3d[] tri : face.triangles()) {
            for (final Vector3d p : tri) {
                final Vector3d d = new Vector3d(p).sub(face.origin());
                final double du = d.dot(u);
                final double dv = d.dot(v);
                minU = Math.min(minU, du);
                maxU = Math.max(maxU, du);
                minV = Math.min(minV, dv);
                maxV = Math.max(maxV, dv);
            }
        }
        if (minU > maxU || minV > maxV) {
            return new double[] {0, 0};
        }
        return new double[] {maxU - minU, maxV - minV};
    }

    /** 由一组三角形的并集重算边界边（只出现一次的边），再合并共线 ✓。 */
    private static void boundarySegments(final List<Vector3d[]> tris, final List<double[]> out) {
        final Map<String, int[]> count = new HashMap<>();
        final Map<String, double[]> coords = new HashMap<>();
        for (final Vector3d[] tri : tris) {
            for (int k = 0; k < 3; k++) {
                final Vector3d a = tri[k];
                final Vector3d b = tri[(k + 1) % 3];
                if (a.distanceSquared(b) < 1.0e-12) {
                    continue;
                }
                final String ka = quant(a);
                final String kb = quant(b);
                final String key = ka.compareTo(kb) <= 0 ? ka + "|" + kb : kb + "|" + ka;
                count.computeIfAbsent(key, x -> new int[1])[0]++;
                coords.putIfAbsent(key, new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
            }
        }
        final List<double[]> raw = new ArrayList<>();
        for (final Map.Entry<String, int[]> e : count.entrySet()) {
            if (e.getValue()[0] != 1) {
                continue;
            }
            final double[] s = coords.get(e.getKey());
            if (s != null) {
                raw.add(s);
            }
        }
        mergeCollinear(raw, out);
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

    /** 面的最小面积（格²）✓ 小于它的当噪声丢掉（圆柱条带、CSG 碎三角形）✗。 */
    public static final double MIN_FACE_AREA = 0.02;

    /** 平滑合并：法线夹角阈值（低模圆柱条带可能接近 25°）。 */
    private static final double SMOOTH_COS = Math.cos(Math.toRadians(25.0));
    /** 小面的面积阈值：两块都小于它 ⇒ 允许合并（球面/小圆角的三角汤）。 */
    private static final double SMOOTH_SMALL_AREA = 0.35;
    /** 长条判据：面内两个跨度的比值 ≥ 2 视为"窄条"（圆角/圆柱条带）。 */
    private static final double SMOOTH_MIN_ASPECT = 2.0;
    /**
     * 窄条判据：面在短方向上的**等效宽度**小于它（格）就算窄条。
     *
     * <p>补的是「短棱上的圆角」：条带很短时长度/宽度 &lt; 2、面积又超过
     * {@link #SMOOTH_SMALL_AREA}，按旧的"长宽比或小面积"都会被拒 ⇒ 并不起来。
     * 圆角带一条的宽度 ≈ 弧长 / 分段数，通常 0.02~0.1 格。
     */
    private static final double SMOOTH_NARROW_WIDTH = 0.12;
    /** 面积比上限：避免小圆角条带吞并大平面。 */
    private static final double SMOOTH_MAX_AREA_RATIO = 8.0;
    /**
     * "主导平面"的面积阈值：达到它的原始面被视为普通大面。
     *
     * <p>它的法线用于挡住**普通平面上的碎片**：这些碎片（CSG 产生的尖三角形/细条）
     * 面积可能很小、也可能很窄，光看"窄条/小面"会把它们并进圆角曲面 ⇒ 用户实测
     * "圆角面泄漏，把普通面的一部分当成圆角面"✗。碎片与大平面**严格共面**
     *（法线点积 ≈ 1），而圆角条带的每一小面相对大平面都有半个分段角，所以能区分 ✓
     */
    private static final double DOMINANT_AREA = 0.30;
    /** 判断"严格共面"的点积容差（约 0.08°）。 */
    private static final double DOMINANT_DOT = 1.0 - 1.0e-6;

    private static boolean sameSeg(final Vector3d[] e, final double[] seg) {
        return (Math.abs(e[0].x - seg[0]) < 1.0e-6 && Math.abs(e[0].y - seg[1]) < 1.0e-6
                && Math.abs(e[0].z - seg[2]) < 1.0e-6
                && Math.abs(e[1].x - seg[3]) < 1.0e-6 && Math.abs(e[1].y - seg[4]) < 1.0e-6
                && Math.abs(e[1].z - seg[5]) < 1.0e-6)
                || (Math.abs(e[0].x - seg[3]) < 1.0e-6 && Math.abs(e[0].y - seg[4]) < 1.0e-6
                && Math.abs(e[0].z - seg[5]) < 1.0e-6
                && Math.abs(e[1].x - seg[0]) < 1.0e-6 && Math.abs(e[1].y - seg[1]) < 1.0e-6
                && Math.abs(e[1].z - seg[2]) < 1.0e-6);
    }

    /**
     * 按**身份**比较的弱键。
     *
     * <p>⚠ 不能直接拿 {@link Solid.Placed} 当 {@code WeakHashMap} 的键：
     * 它的 record {@code hashCode()} 会递归哈希 mesh（遍历全部顶点/索引），
     * 而 {@code Features.of} 在渲染路径上每帧都会查缓存 —— 大网格会直接把帧率拖死。
     */
    private static final class PlacedKey extends java.lang.ref.WeakReference<Solid.Placed> {
        private final int hash;

        PlacedKey(final Solid.Placed placed) {
            super(placed);
            this.hash = System.identityHashCode(placed);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof final PlacedKey that)) {
                return false;
            }
            final Solid.Placed mine = get();
            return mine != null && mine == that.get();
        }
    }

    /** 网格身份的弱键（同上，避免对 mesh 做深度 hashCode）。 */
    private static final class MeshKey extends java.lang.ref.WeakReference<SolidMesh.Mesh> {
        private final int hash;

        MeshKey(final SolidMesh.Mesh mesh) {
            super(mesh);
            this.hash = System.identityHashCode(mesh);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof final MeshKey that)) {
                return false;
            }
            final SolidMesh.Mesh mine = get();
            return mine != null && mine == that.get();
        }
    }

    /** 缓存（键是 {@link Solid.Placed} 实例 ⇒ 模型变了键就变了 ✓）。 */
    private static final Map<PlacedKey, Graph> CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * 同步取特征图（服务端配合校验等需要“立即拿到重建几何”的路径用）。
     *
     * <p>{@link #of} 是异步的：第一次遇到新的 {@code Placed} 只入队并返回空图；
     * 服务端验证配合时如果拿到空图，会把所有端点都判成“几何不匹配”而拒绝创建。
     * 这里在缓存缺失时当场构建（同一份缓存，后续调用走缓存）。
     */
    public static Graph ofNow(final Solid.Placed placed) {
        if (placed == null) {
            return EMPTY;
        }
        Graph cached = CACHE.get(new PlacedKey(placed));
        if (cached != null) {
            return cached;
        }
        final Graph exact = GeometryTopologyCache.get(placed.mesh());
        if (exact != null) {
            CACHE.put(new PlacedKey(placed), exact);
            return exact;
        }
        if (FAILED.contains(placed)) {
            return EMPTY;
        }
        try {
            buildInto(placed);
        } catch (final Throwable t) {
            FAILED.add(placed);
            System.err.println("[features] synchronous build failed: " + t);
        }
        cached = CACHE.get(new PlacedKey(placed));
        return cached == null ? EMPTY : cached;
    }

    /** 取（或建）一个实体的特征图 ✓。 */
    public static Graph of(final Solid.Placed placed) {
        if (placed == null) {
            return EMPTY;
        }
        final Graph cached = CACHE.get(new PlacedKey(placed));
        if (cached != null) {
            return cached;
        }
        final Graph exact = GeometryTopologyCache.get(placed.mesh());
        if (exact != null) {
            CACHE.put(new PlacedKey(placed), exact);
            return exact;
        }
        if (FAILED.contains(placed)) {
            return EMPTY;
        }
        // ★ **绝不在渲染线程建图**：大模型（40k 多边形 CSG 网格）的焊接/分桶/合并
        //   会让游戏卡几分钟（用户实测未响应）。这里只入队；建完之前返回空图，
        //   悬停/边框暂时没有，等后台线程完成后下一帧自然出现。
        schedule(placed);
        return EMPTY;
    }

    /** 空图（后台还没建好时用）✓。 */
    private static final Graph EMPTY = new Graph(null, List.of(), List.of(), List.of());

    /** 后台建图线程（单线程：顺序建，避免和渲染抢 CPU、也避免并发改静态缓存）✓。 */
    private static final java.util.concurrent.ExecutorService WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                final Thread t = new Thread(r, "sablestopnow-features");
                t.setDaemon(true);
                return t;
            });

    /** 已入队 / 已失败（按对象身份）✓。 */
    private static final java.util.Set<Solid.Placed> PENDING =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    private static final java.util.Set<Solid.Placed> FAILED =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));

    /** 是否所有图都已经在缓存里（进入模型视图时可跳过等待/提示）✓。 */
    public static boolean isPrepared(final java.util.List<Solid.Placed> placedList) {
        if (placedList == null) {
            return true;
        }
        for (final Solid.Placed p : placedList) {
            if (p != null && CACHE.get(new PlacedKey(p)) == null && !FAILED.contains(p)) {
                return false;
            }
        }
        return true;
    }

    /** 清空失败标记（进入模型视图重试时用）✓。 */
    public static void clearFailures() {
        FAILED.clear();
    }

    private static void schedule(final Solid.Placed placed) {
        if (!PENDING.add(placed)) {
            return;
        }
        WORKER.execute(() -> {
            try {
                buildInto(placed);
            } catch (final Throwable t) {
                FAILED.add(placed);
                System.err.println("[features] background build failed: " + t);
            } finally {
                PENDING.remove(placed);
            }
        });
    }

    /** 真正建图：如果登记过"源图 + 变换"，就复用源图；否则从 placed.mesh 重建。 */
    private static void buildInto(final Solid.Placed placed) {
        if (placed == null || CACHE.get(new PlacedKey(placed)) != null) {
            return;
        }
        final long t0 = System.nanoTime();
        final TransformSpec spec = TRANSFORMS.remove(new PlacedKey(placed));
        final Graph graph;
        if (spec != null) {
            final Graph source = ofMeshCached(spec.sourceId(), spec.mesh());
            graph = transform(source, placed.solid().id(),
                    spec.point(), spec.direction(), spec.areaScale());
        } else {
            graph = build(placed);
        }
        CACHE.put(new PlacedKey(placed), graph);
        final SolidMesh.Mesh mesh = placed.mesh();
        System.out.println("[load] featureGraph body=" + placed.solid().body()
                + " idx=" + placed.solid().index()
                + " id=" + shortId(placed.solid().id())
                + " shape=" + placed.solid().shape().getClass().getSimpleName()
                + " transform=" + (spec != null)
                + " tris=" + (mesh == null ? 0 : mesh.indices().length / 3)
                + " faces=" + graph.faces().size()
                + " edges=" + graph.edges().size()
                + " ms=" + ((System.nanoTime() - t0) / 1_000_000L));
    }

    private static String shortId(final java.util.UUID id) {
        return id == null ? "?" : id.toString().substring(0, 8);
    }

    /**
     * 后台把一批实体建好（进入模型视图前调用）✓。
     *
     * <p>返回 future 供调用方在完成后切 UI；建图过程中游戏线程不被占用。
     */
    public static java.util.concurrent.CompletableFuture<Void> prepareAll(
            final java.util.List<Solid.Placed> placedList) {
        final java.util.List<Solid.Placed> snapshot =
                placedList == null ? List.of() : new java.util.ArrayList<>(placedList);
        return java.util.concurrent.CompletableFuture.runAsync(() -> {
            final long t0 = System.nanoTime();
            int built = 0;
            for (final Solid.Placed p : snapshot) {
                if (p == null || CACHE.get(new PlacedKey(p)) != null || FAILED.contains(p)) {
                    continue;
                }
                try {
                    buildInto(p);
                    built++;
                } catch (final Throwable t) {
                    FAILED.add(p);
                    System.err.println("[features] prepare failed: " + t);
                }
            }
            System.out.println("[load] featureGraph-prepare requested=" + snapshot.size()
                    + " built=" + built + " ms=" + ((System.nanoTime() - t0) / 1_000_000L));
        }, WORKER);
    }

    /** 派生副本的图变换登记（源网格 + 变换），由后台线程真正执行 ✓。 */
    private record TransformSpec(java.util.UUID sourceId, SolidMesh.Mesh mesh,
                                 java.util.function.UnaryOperator<Vector3d> point,
                                 java.util.function.UnaryOperator<Vector3d> direction,
                                 double areaScale) {
    }

    private static final Map<PlacedKey, TransformSpec> TRANSFORMS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * 登记"这个副本的图 = 源图做一次变换"。
     *
     * <p>不在渲染线程立即变换；第一次 {@link #of} 时由后台线程做。
     */
    public static void putTransform(
            final Solid.Placed placed,
            final java.util.UUID sourceId,
            final SolidMesh.Mesh sourceMesh,
            final java.util.function.UnaryOperator<Vector3d> point,
            final java.util.function.UnaryOperator<Vector3d> direction,
            final double areaScale) {
        if (placed == null) {
            return;
        }
        TRANSFORMS.put(new PlacedKey(placed), new TransformSpec(sourceId, sourceMesh, point, direction, areaScale));
    }

    /**
     * 给**派生特征**（克隆/镜像/阵列）预置一份图 ✓。
     *
     * <p>派生副本的网格是由源几何做刚体变换/等比缩放得到的，拓扑完全一样
     * （哪些三角形属于一个面、哪些边是边界都不变）⇒ 只需要对源图做同一套
     * 坐标变换，不必再对新网格重新焊接/分桶/合并。大网格（如 40k 多边形镜像体）
     * 的创建/加载开销因此从"重建拓扑"降到"变换顶点"。
     */
    public static void put(final Solid.Placed placed, final Graph graph) {
        if (placed != null && graph != null) {
            CACHE.put(new PlacedKey(placed), graph);
        }
    }

    /**
     * 按网格对象缓存特征图（克隆的源几何来自 `evaluateSelected` 的缓存，
     * 同一个网格对象在多次创建/参数调整间复用，没必要反复建图）。
     */
    private static final Map<MeshKey, Graph> MESH_CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static Graph ofMeshCached(final java.util.UUID solidId, final SolidMesh.Mesh mesh) {
        if (mesh == null || mesh.isEmpty()) {
            return new Graph(solidId, List.of(), List.of(), List.of());
        }
        final Graph cached = MESH_CACHE.get(new MeshKey(mesh));
        if (cached != null) {
            return cached;
        }
        final Graph built = buildMesh(solidId, mesh);
        MESH_CACHE.put(new MeshKey(mesh), built);
        return built;
    }

    /**
     * 把一张特征图整体做**仿射变换**（刚体/等比缩放/镜像）✓。
     *
     * @param point     顶点/原点变换
     * @param direction 法线/方向变换（只旋转/反射，不平移）
     * @param areaScale 面积缩放（平移/镜像为 1；等比缩放为 s，面积乘 s²）
     */
    public static Graph transform(
            final Graph source,
            final java.util.UUID solidId,
            final java.util.function.UnaryOperator<Vector3d> point,
            final java.util.function.UnaryOperator<Vector3d> direction,
            final double areaScale) {
        if (source == null) {
            return new Graph(solidId, List.of(), List.of(), List.of());
        }
        final List<Face> faces = new ArrayList<>(source.faces().size());
        for (final Face f : source.faces()) {
            final List<Vector3d[]> tris = new ArrayList<>(f.triangles().size());
            for (final Vector3d[] tri : f.triangles()) {
                tris.add(new Vector3d[] {point.apply(tri[0]), point.apply(tri[1]),
                        point.apply(tri[2])});
            }
            final List<double[]> segs = new ArrayList<>(f.segments().size());
            for (final double[] s : f.segments()) {
                final Vector3d a = point.apply(new Vector3d(s[0], s[1], s[2]));
                final Vector3d b = point.apply(new Vector3d(s[3], s[4], s[5]));
                segs.add(new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
            }
            final Vector3d n = direction.apply(new Vector3d(f.normal()));
            if (n.lengthSquared() < 1.0e-12) {
                n.set(0, 1, 0);
            }
            n.normalize();
            faces.add(new Face(f.id(), f.kind(), point.apply(new Vector3d(f.origin())),
                    n, tris, segs, f.area() * areaScale * areaScale));
        }
        final List<Vector3d[]> edges = new ArrayList<>(source.edges().size());
        for (final Vector3d[] e : source.edges()) {
            edges.add(new Vector3d[] {point.apply(e[0]), point.apply(e[1])});
        }
        final List<Vector3d> vertices = new ArrayList<>(source.vertices().size());
        for (final Vector3d v : source.vertices()) {
            vertices.add(point.apply(v));
        }
        return new Graph(solidId, faces, edges, vertices);
    }

    // ================== 主流程 ==================

    /** 直接从**网格**建特征图 ✓（离线用例用；生产走 {@link #of(Solid.Placed)} ✓）。 */
    public static Graph ofMesh(final java.util.UUID id, final SolidMesh.Mesh mesh) {
        return buildMesh(id, mesh);
    }

    private static Graph build(final Solid.Placed placed) {
        SolidMesh.Mesh mesh = placed.mesh();
        if (mesh == null || mesh.isEmpty()) {
            // 没有贴图网格时用几何网格兜底（与切割渲染同一条纪律 ✓）
            mesh = SolidMesh.fromBoxes(placed.boxes());
        }
        return buildMesh(placed.solid().id(), mesh);
    }

    // ------------------------------------------------------------------
    // 平面面边界：用三角形 2D 并集恢复真实外环/孔环
    // ------------------------------------------------------------------

    /**
     * 用面内三角形的 2D 并集重算边界。
     *
     * <p>原始边界的判定是“在同面内只出现一次的边”（edge count=1）。平面
     * 合并/CSG 留下 T-junction 时，内部边也会 count=1，于是高亮和 CTM 边框
     * 把内部裂缝当轮廓 —— 一个面能出现 839 段。并集后内部边消失，只剩外环
     * 和孔环。
     */
    private static Face rebuildPlanarBoundary(final Face face) {
        if (face == null || face.kind() != Kind.PLANAR
                || face.triangles() == null || face.triangles().size() < 1
                || face.normal() == null || face.origin() == null) {
            return face;
        }
        final Vector3d n = new Vector3d(face.normal());
        if (n.lengthSquared() < 1.0e-12) {
            return face;
        }
        n.normalize();
        final Vector3d ref = Math.abs(n.y) > 0.9
                ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
        final Vector3d u = new Vector3d(ref).cross(n);
        if (u.lengthSquared() < 1.0e-12) {
            return face;
        }
        u.normalize();
        final Vector3d v = new Vector3d(n).cross(u).normalize();
        final Vector3d o = new Vector3d(face.origin());
        final List<double[]> contours = new ArrayList<>(face.triangles().size());
        for (final Vector3d[] tri : face.triangles()) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            final double[] a = project2(tri[0], o, u, v);
            final double[] b = project2(tri[1], o, u, v);
            final double[] c = project2(tri[2], o, u, v);
            final double area2 = (b[0] - a[0]) * (c[1] - a[1])
                    - (c[0] - a[0]) * (b[1] - a[1]);
            if (Math.abs(area2) < 1.0e-14) {
                continue;
            }
            if (area2 < 0.0) {
                contours.add(new double[] {a[0], a[1], c[0], c[1], b[0], b[1]});
            } else {
                contours.add(new double[] {a[0], a[1], b[0], b[1], c[0], c[1]});
            }
        }
        if (contours.isEmpty()) {
            return face;
        }
        final List<List<double[]>> loops = unionContours(contours);
        if (loops == null || loops.isEmpty()) {
            return face;
        }
        final List<double[]> segs = new ArrayList<>();
        for (final List<double[]> loop : loops) {
            if (loop == null || loop.size() < 3) {
                continue;
            }
            final double area2 = signedArea2(loop);
            final double loopArea = Math.abs(area2) * 0.5;
            // 并集之后还剩大量面积 ~1e-4 的“针孔/孤岛”，它们是布尔/平面合并
            // 留下的裂缝，不是真实孔。保留它们会让一个面的边界重新膨胀到
            // 几百段。真实孔面积远大于这个阈值。
            if (loopArea < 1.0e-3) {
                continue;
            }
            final List<double[]> simple = simplifyLoop(loop, boundarySimplifyEps());
            if (simple.size() < 3) {
                continue;
            }
            for (int i = 0; i < simple.size(); i++) {
                final double[] p = simple.get(i);
                final double[] q = simple.get((i + 1) % simple.size());
                if (Math.hypot(p[0] - q[0], p[1] - q[1]) < 1.0e-9) {
                    continue;
                }
                final Vector3d a = unproject(p, o, u, v);
                final Vector3d b = unproject(q, o, u, v);
                segs.add(new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
            }
        }
        if (segs.isEmpty()) {
            return face;
        }
        return new Face(face.id(), face.kind(), face.origin(), face.normal(),
                face.triangles(), List.copyOf(segs), face.area());
    }

    private static List<List<double[]>> unionContours(final List<double[]> contours) {
        // Manifold 原生兜底封装在 legacy 后端里；这里只走应用层门面。
        try {
            final List<List<double[]>> raw =
                    GeometryRuntime.backend().unionContours(contours);
            if (raw == null || raw.isEmpty()) {
                return null;
            }
            final List<List<double[]>> out = new ArrayList<>(raw.size());
            for (final List<double[]> lone : raw) {
                if (lone == null || lone.size() < 2) {
                    continue;
                }
                final List<double[]> loop = new ArrayList<>(lone.size());
                for (final double[] xy : lone) {
                    if (xy != null && xy.length >= 2) {
                        loop.add(xy);
                    }
                }
                if (loop.size() >= 2) {
                    out.add(loop);
                }
            }
            return out.isEmpty() ? null : out;
        } catch (final Throwable t) {
            return null;
        }
    }

    private static double[] project2(final Vector3d p, final Vector3d o,
                                     final Vector3d u, final Vector3d v) {
        final Vector3d d = new Vector3d(p).sub(o);
        return new double[] {d.dot(u), d.dot(v)};
    }

    private static double doubleProp(final String key, final double def) {
        try {
            return Double.parseDouble(System.getProperty(key, Double.toString(def)));
        } catch (final NumberFormatException e) {
            return def;
        }
    }

    private static double signedArea2(final List<double[]> loop) {
        double a = 0.0;
        for (int i = 0; i < loop.size(); i++) {
            final double[] p = loop.get(i);
            final double[] q = loop.get((i + 1) % loop.size());
            a += p[0] * q[1] - q[0] * p[1];
        }
        return a * 0.5;
    }

    /** 边界折线简化容差（模型格）。0 表示关闭。2cm 能清掉布尔接缝抖动，
     *  又不会改变真实圆角/孔的轮廓。 */
    private static double boundarySimplifyEps() {
        final String raw = System.getProperty("sablestopnow.faceSimplifyEps", "0.02");
        try {
            return Math.max(0.0, Double.parseDouble(raw));
        } catch (final NumberFormatException e) {
            return 0.02;
        }
    }

    /**
     * 闭合环的 RDP 简化。并集轮廓上常有大量几乎共线的微小边；
     * 不简化时一个真实孔环能膨胀到几百段，perimeter 也会被噪声撑大。
     */
    private static List<double[]> simplifyLoop(final List<double[]> loop, final double eps) {
        if (loop == null || loop.size() <= 4 || eps <= 0.0) {
            return loop;
        }
        // 找环上距离最远的一对点，切成两条开链分别 RDP，再拼回闭合环。
        int ai = 0;
        int bi = 0;
        double best = -1.0;
        for (int i = 0; i < loop.size(); i++) {
            final double[] a = loop.get(i);
            for (int j = i + 1; j < loop.size(); j++) {
                final double[] b = loop.get(j);
                final double d = sq(a[0] - b[0]) + sq(a[1] - b[1]);
                if (d > best) {
                    best = d;
                    ai = i;
                    bi = j;
                }
            }
        }
        if (ai == bi) {
            return loop;
        }
        final List<double[]> c1 = new ArrayList<>();
        for (int i = ai; ; i = (i + 1) % loop.size()) {
            c1.add(loop.get(i));
            if (i == bi) {
                break;
            }
        }
        final List<double[]> c2 = new ArrayList<>();
        for (int i = bi; ; i = (i + 1) % loop.size()) {
            c2.add(loop.get(i));
            if (i == ai) {
                break;
            }
        }
        final List<double[]> s1 = rdp(c1, eps);
        final List<double[]> s2 = rdp(c2, eps);
        final List<double[]> out = new ArrayList<>(s1.size() + s2.size());
        out.addAll(s1);
        // s2 首尾已经由 s1 覆盖；去掉两端重复点
        for (int i = 1; i + 1 < s2.size(); i++) {
            out.add(s2.get(i));
        }
        return out.size() >= 3 ? out : loop;
    }

    private static List<double[]> rdp(final List<double[]> pts, final double eps) {
        if (pts.size() <= 2) {
            return pts;
        }
        final boolean[] keep = new boolean[pts.size()];
        keep[0] = true;
        keep[pts.size() - 1] = true;
        rdpRec(pts, 0, pts.size() - 1, eps * eps, keep);
        final List<double[]> out = new ArrayList<>();
        for (int i = 0; i < pts.size(); i++) {
            if (keep[i]) {
                out.add(pts.get(i));
            }
        }
        return out;
    }

    private static void rdpRec(final List<double[]> pts, final int a, final int b,
                               final double eps2, final boolean[] keep) {
        if (b <= a + 1) {
            return;
        }
        final double[] pa = pts.get(a);
        final double[] pb = pts.get(b);
        double max = -1.0;
        int idx = -1;
        for (int i = a + 1; i < b; i++) {
            final double d = pointSegDist2(pts.get(i), pa, pb);
            if (d > max) {
                max = d;
                idx = i;
            }
        }
        if (idx >= 0 && max > eps2) {
            keep[idx] = true;
            rdpRec(pts, a, idx, eps2, keep);
            rdpRec(pts, idx, b, eps2, keep);
        }
    }

    private static double pointSegDist2(final double[] p, final double[] a,
                                        final double[] b) {
        final double dx = b[0] - a[0];
        final double dy = b[1] - a[1];
        final double len2 = dx * dx + dy * dy;
        if (len2 < 1.0e-18) {
            return sq(p[0] - a[0]) + sq(p[1] - a[1]);
        }
        double t = ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len2;
        t = Math.max(0.0, Math.min(1.0, t));
        return sq(p[0] - (a[0] + t * dx)) + sq(p[1] - (a[1] + t * dy));
    }

    private static double sq(final double x) {
        return x * x;
    }

    private static Vector3d unproject(final double[] p, final Vector3d o,
                                      final Vector3d u, final Vector3d v) {
        return new Vector3d(o).fma(p[0], u).fma(p[1], v);
    }

    private static Graph buildMesh(final java.util.UUID solidId, final SolidMesh.Mesh mesh) {        // ★ 只给**特征图/CTM 边框**用修好的拓扑；渲染网格保持原样。
        //   平面合并/布尔会留下 T-junction：长边对面是两条短边时，按“边只出现
        //   一次”提取边界就会把内部裂缝当成外轮廓，CTM 边框沿假边画出尖刺。
        final MeshRepair.Result rep = MeshRepair.repair(mesh,
                doubleProp("sablestopnow.weldTol", 1.0e-5),
                doubleProp("sablestopnow.stitchTol", 1.0e-4));
        final SolidMesh.Mesh featureMesh = rep.mesh();
        final List<SolidMesh.Vertex> vs = featureMesh.vertices();
        final int[] idx = featureMesh.indices();
        if (vs.isEmpty() || idx.length < 3) {
            return new Graph(solidId, List.of(), List.of(), List.of());
        }

        // ① 焊接
        final Map<String, Integer> keyToVert = new HashMap<>();
        final List<Vector3d> verts = new ArrayList<>();
        final List<int[]> tris = new ArrayList<>();
        for (int i = 0; i + 2 < idx.length; i += 3) {
            final int[] tri = new int[3];
            boolean ok = true;
            for (int k = 0; k < 3; k++) {
                final Vector3dc p = vs.get(idx[i + k]).position();
                final String key = quant(p);
                final Integer got = keyToVert.get(key);
                if (got == null) {
                    final int ni = verts.size();
                    verts.add(new Vector3d(p));
                    keyToVert.put(key, ni);
                    tri[k] = ni;
                } else {
                    tri[k] = got;
                }
            }
            if (tri[0] == tri[1] || tri[1] == tri[2] || tri[0] == tri[2]) {
                ok = false; // 焊接后退化 ✓ 丢掉
            }
            if (ok) {
                tris.add(tri);
            }
        }

        // ② 邻接：边 ⇒ 三角形列表（边界判定要用）＋ 顶点 ⇒ 三角形列表（连通判定要用）
        //   ★ 连通必须按**共享顶点**算：CSG 的三角汤有 T 型接点（一条边被对面切成两段 ✗）
        //     只认同一条边会把**同一块平面**拆成好几块 ⇒ 实测"一个平面识别成几个三角形/梯形"✗
        final Map<Long, List<Integer>> edgeTris = new HashMap<>();
        final Map<Integer, List<Integer>> vertTris = new HashMap<>();
        for (int t = 0; t < tris.size(); t++) {
            final int[] tri = tris.get(t);
            for (int k = 0; k < 3; k++) {
                edgeTris.computeIfAbsent(edgeKey(tri[k], tri[(k + 1) % 3]), x -> new ArrayList<>())
                        .add(t);
                vertTris.computeIfAbsent(tri[k], x -> new ArrayList<>()).add(t);
            }
        }

        // ③ 共面：先按"法线+偏移"分桶，再在桶内做连通分量
        // ★ 偏移必须在**局部参考点**下算：模型在 2e7 世界坐标量级时，
        //   微小法线误差 × 世界坐标会把同一平面分到不同桶。
        final Vector3d ref = verts.isEmpty() ? new Vector3d() : new Vector3d(verts.get(0));
        final Map<String, List<Integer>> buckets = new HashMap<>();
        final List<Vector3d> triNormal = new ArrayList<>();
        final List<Double> triW = new ArrayList<>();
        for (int t = 0; t < tris.size(); t++) {
            final int[] tri = tris.get(t);
            final Vector3d n = normal(verts.get(tri[0]), verts.get(tri[1]), verts.get(tri[2]));
            final double w = n.dot(new Vector3d(verts.get(tri[0])).sub(ref));
            triNormal.add(n);
            triW.add(w);
            buckets.computeIfAbsent(quant(n) + "|" + Math.round(w * 1000.0), x -> new ArrayList<>())
                    .add(t);
        }

        // ★ 微面**先不丢**：小半径圆角的曲面条带全是微面，先丢就会让整个圆角
        //   从特征图里消失（用户实测"圆角曲面鼠标移上去没反应、没有描边"）。
        //   现在先让它们参与平滑合并（合成一整块曲面），合并后再按面积过滤。
        final List<Face> raw = new ArrayList<>();
        for (final List<Integer> bucket : buckets.values()) {
            for (final List<Integer> component : components(bucket, tris, edgeTris)) {
                if (component.isEmpty()) {
                    continue;
                }
                raw.add(makeFace(raw.size(), component, tris, verts, triNormal, triW, ref));
            }
        }

        // ★ 修实测"一个曲面被识别成多个平面"✗：把**相邻且法线渐变**的窄条/小面合并成曲面 ✓
        final List<Face> merged = mergeSmooth(raw, ref);
        // 平面面：用三角形 2D 并集恢复真实外环/孔环（去掉内部 T-junction 假边）。
        final List<Face> bounded = new ArrayList<>(merged.size());
        for (final Face f : merged) {
            bounded.add(rebuildPlanarBoundary(f));
        }
        final List<Face> faces = new ArrayList<>();
        final List<Vector3d[]> allEdges = new ArrayList<>();
        for (final Face f : bounded) {
            // 合并后的**平面**微面当噪声丢掉；**曲面**即使面积小也保留
            //（小半径圆角/小圆柱的曲面本来就窄，但它是玩家看得见、点得到的真实表面）
            if (f.area() < MIN_FACE_AREA && f.kind() == Kind.PLANAR) {
                continue;
            }
            faces.add(f);
            for (final double[] s : f.segments()) {
                allEdges.add(new Vector3d[] {new Vector3d(s[0], s[1], s[2]),
                        new Vector3d(s[3], s[4], s[5])});
            }
        }

        final List<Vector3d> usedVerts = new ArrayList<>();
        final java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (final Vector3d[] e : allEdges) {
            for (final Vector3d p : e) {
                final String key = quant(p);
                final Integer id = keyToVert.get(key);
                if (id != null && seen.add(id)) {
                    usedVerts.add(verts.get(id));
                }
            }
        }
        // 棱去重（两个面共享一条棱会各报一次 ✗）
        final List<Vector3d[]> uniqueEdges = new ArrayList<>();
        final Map<String, Boolean> seenEdge = new HashMap<>();
        for (final Vector3d[] e : allEdges) {
            final String k1 = quant(e[0]);
            final String k2 = quant(e[1]);
            final String key = k1.compareTo(k2) <= 0 ? k1 + "|" + k2 : k2 + "|" + k1;
            if (seenEdge.put(key, Boolean.TRUE) == null) {
                uniqueEdges.add(e);
            }
        }
        int planar = 0;
        int curved = 0;
        int singlePlanar = 0;
        for (final Face f : faces) {
            if (f.planar()) {
                planar++;
                if (f.triangles().size() == 1 && f.area() > 0.10) {
                    singlePlanar++;
                    if (singlePlanar <= 8) {
                        final Vector3d n = f.normal();
                        Solid.trace("[feat] single-tri solid=" + shortId(solidId)
                                + " area=" + String.format(java.util.Locale.ROOT, "%.3f", f.area())
                                + " segs=" + f.segments().size()
                                + " n=(" + String.format(java.util.Locale.ROOT, "%.4f", n.x)
                                + "," + String.format(java.util.Locale.ROOT, "%.4f", n.y)
                                + "," + String.format(java.util.Locale.ROOT, "%.4f", n.z)
                                + ") wLocal=" + String.format(java.util.Locale.ROOT, "%.5f",
                                        n.dot(new Vector3d(f.origin()).sub(ref)))
                                + " o=(" + String.format(java.util.Locale.ROOT, "%.3f", f.origin().x)
                                + "," + String.format(java.util.Locale.ROOT, "%.3f", f.origin().y)
                                + "," + String.format(java.util.Locale.ROOT, "%.3f", f.origin().z)
                                + ")");
                    }
                }
            } else {
                curved++;
            }
        }
        Solid.trace("[feat] solid=" + shortId(solidId) + " tris=" + tris.size()
                + " faces=" + faces.size() + " planar=" + planar + " curved=" + curved
                + " singlePlanar=" + singlePlanar);
        return new Graph(solidId, faces, uniqueEdges, usedVerts);
    }

    /** 同一平面桶内按共享边做连通分量 ✓。 */
    private static List<List<Integer>> components(final List<Integer> bucket, final List<int[]> tris,
                                                  final Map<Long, List<Integer>> edgeTris) {
        final java.util.Set<Integer> remain = new java.util.HashSet<>(bucket);
        final List<List<Integer>> out = new ArrayList<>();
        for (final int seed : bucket) {
            if (!remain.remove(seed)) {
                continue;
            }
            final List<Integer> comp = new ArrayList<>();
            final java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
            queue.add(seed);
            comp.add(seed);
            while (!queue.isEmpty()) {
                final int t = queue.poll();
                final int[] tri = tris.get(t);
                for (int k = 0; k < 3; k++) {
                    final List<Integer> around = edgeTris.get(edgeKey(tri[k], tri[(k + 1) % 3]));
                    if (around == null) {
                        continue;
                    }
                    for (final int other : around) {
                        if (remain.remove(other)) {
                            comp.add(other);
                            queue.add(other);
                        }
                    }
                }
            }
            out.add(comp);
        }
        return out;
    }

    /** 把一个连通分量做成面（含边界环 ⇒ 直线边）✓。 */
    private static Face makeFace(final int id, final List<Integer> comp, final List<int[]> tris,
                                 final List<Vector3d> verts, final List<Vector3d> triNormal,
                                 final List<Double> triW, final Vector3d ref) {
        // 面积加权法线 / 质心
        final Vector3d nSum = new Vector3d();
        final Vector3d centroid = new Vector3d();
        double areaSum = 0;
        double maxDev = 0;
        final List<Vector3d[]> triangles = new ArrayList<>(comp.size());
        for (final int t : comp) {
            final int[] tri = tris.get(t);
            final Vector3d a = verts.get(tri[0]);
            final Vector3d b = verts.get(tri[1]);
            final Vector3d c = verts.get(tri[2]);
            final double area = new Vector3d(b).sub(a).cross(new Vector3d(c).sub(a)).length() * 0.5;
            if (area < 1.0e-9) {
                continue;
            }
            areaSum += area;
            nSum.fma(area, triNormal.get(t));
            centroid.fma(area / 3.0, new Vector3d(a).add(b).add(c));
            triangles.add(new Vector3d[] {new Vector3d(a), new Vector3d(b), new Vector3d(c)});
        }
        final Vector3d normal = areaSum > 0 ? nSum.normalize(new Vector3d()) : new Vector3d(0, 0, 1);
        final Vector3d origin = areaSum > 0 ? centroid.div(areaSum, new Vector3d()) : new Vector3d();
        final double w = normal.dot(new Vector3d(origin).sub(ref));
        for (final Vector3d[] tri : triangles) {
            for (final Vector3d p : tri) {
                maxDev = Math.max(maxDev, Math.abs(normal.dot(
                        new Vector3d(p).sub(ref)) - w));
            }
        }
        final Kind kind = maxDev < 1.0e-3 ? Kind.PLANAR : Kind.CURVED;

        // 边界边（本分量里只用了一次的边）
        final Map<Long, Integer> count = new HashMap<>();
        final Map<Long, int[]> pair = new HashMap<>();
        for (final int t : comp) {
            final int[] tri = tris.get(t);
            for (int k = 0; k < 3; k++) {
                final int a = tri[k];
                final int b = tri[(k + 1) % 3];
                final long key = edgeKey(a, b);
                count.merge(key, 1, Integer::sum);
                pair.putIfAbsent(key, new int[] {a, b});
            }
        }
        final List<double[]> segments = new ArrayList<>();
        {   // ★ 曲面也要描边（用户实测"曲面只有变色没有描边"✗）⇒ 边界边对**所有面**都算 ✓
            //   是否用它当参考线由上层按 planar 过滤 ✓
            // 直接取边界边的**并集**当"直线边"候选，再按方向合并共线 ✓
            final List<double[]> raw = new ArrayList<>();
            for (final Map.Entry<Long, Integer> e : count.entrySet()) {
                if (e.getValue() != 1) {
                    continue;
                }
                final int[] pr = pair.get(e.getKey());
                if (pr == null) {
                    continue;
                }
                final Vector3d a = verts.get(pr[0]);
                final Vector3d b = verts.get(pr[1]);
                if (a.distance(b) < 1.0e-6) {
                    continue;
                }
                raw.add(new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
            }
            mergeCollinear(raw, segments);
        }
        return new Face(id, kind, origin, normal, triangles, segments, areaSum);
    }

    /**
     * 合并共线且相接/重叠的短段 ⇒ 长直线 ✓。
     *
     * <p>★ 2026-11 重写：旧实现是"反复两两扫描，合并一次就从头再来"
     * ⇒ 40k 多边形的 CSG 网格会产生几万段边界，复杂度接近 O(n³)，
     * 实测 Render thread 在 `mergeCollinear` 里卡几分钟、游戏未响应（用户报告）。
     *
     * <p>现在按**无限直线**分组（方向 + 到原点的垂足），组内按参数 t 排序后
     * 一次扫过合并区间 ⇒ O(n log n)。圆弧段方向各不相同，不会被错误合并；
     * 直线边即使被 CSG 切成很多段也会重新接成一条。
     */
    private static void mergeCollinear(final List<double[]> raw, final List<double[]> out) {
        if (raw.isEmpty()) {
            return;
        }
        final Map<String, List<double[]>> byLine = new HashMap<>();
        for (final double[] s : raw) {
            final double dx = s[3] - s[0];
            final double dy = s[4] - s[1];
            final double dz = s[5] - s[2];
            final double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len < 1.0e-9) {
                continue;
            }
            double ux = dx / len;
            double uy = dy / len;
            double uz = dz / len;
            // 统一方向：相反朝向的段必须落到同一个 key
            if (ux < 0.0 || (ux == 0.0 && uy < 0.0)
                    || (ux == 0.0 && uy == 0.0 && uz < 0.0)) {
                ux = -ux;
                uy = -uy;
                uz = -uz;
            }
            // 直线上离原点最近的点（同一条直线的两段应得到几乎相同的点）
            final double t = s[0] * ux + s[1] * uy + s[2] * uz;
            final double px = s[0] - t * ux;
            final double py = s[1] - t * uy;
            final double pz = s[2] - t * uz;
            final String key = Math.round(ux * 10000.0) + ","
                    + Math.round(uy * 10000.0) + "," + Math.round(uz * 10000.0) + "|"
                    + Math.round(px * 1000.0) + "," + Math.round(py * 1000.0) + ","
                    + Math.round(pz * 1000.0);
            byLine.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
        }
        for (final List<double[]> group : byLine.values()) {
            if (group.size() == 1) {
                out.add(group.get(0));
                continue;
            }
            final double[] first = group.get(0);
            double ux = first[3] - first[0];
            double uy = first[4] - first[1];
            double uz = first[5] - first[2];
            final double len = Math.sqrt(ux * ux + uy * uy + uz * uz);
            if (len < 1.0e-9) {
                out.add(first);
                continue;
            }
            ux /= len;
            uy /= len;
            uz /= len;
            if (ux < 0.0 || (ux == 0.0 && uy < 0.0)
                    || (ux == 0.0 && uy == 0.0 && uz < 0.0)) {
                ux = -ux;
                uy = -uy;
                uz = -uz;
            }
            // {t0, t1, x0,y0,z0, x1,y1,z1}
            final List<double[]> intervals = new ArrayList<>(group.size());
            for (final double[] s : group) {
                final double ta = s[0] * ux + s[1] * uy + s[2] * uz;
                final double tb = s[3] * ux + s[4] * uy + s[5] * uz;
                if (Math.abs(ta - tb) < 1.0e-9) {
                    continue;
                }
                if (ta <= tb) {
                    intervals.add(new double[] {ta, tb, s[0], s[1], s[2], s[3], s[4], s[5]});
                } else {
                    intervals.add(new double[] {tb, ta, s[3], s[4], s[5], s[0], s[1], s[2]});
                }
            }
            intervals.sort((a, b) -> Double.compare(a[0], b[0]));
            final double eps = 1.0e-4;
            double curT0 = 0.0;
            double curT1 = -Double.MAX_VALUE;
            double curX0 = 0;
            double curY0 = 0;
            double curZ0 = 0;
            double curX1 = 0;
            double curY1 = 0;
            double curZ1 = 0;
            boolean have = false;
            for (final double[] seg : intervals) {
                if (!have) {
                    have = true;
                    curT0 = seg[0];
                    curT1 = seg[1];
                    curX0 = seg[2];
                    curY0 = seg[3];
                    curZ0 = seg[4];
                    curX1 = seg[5];
                    curY1 = seg[6];
                    curZ1 = seg[7];
                    continue;
                }
                if (seg[0] <= curT1 + eps) {
                    // 相接/重叠：延长终点（起点已按 t0 排序，不会更小）
                    if (seg[1] > curT1) {
                        curT1 = seg[1];
                        curX1 = seg[5];
                        curY1 = seg[6];
                        curZ1 = seg[7];
                    }
                    continue;
                }
                out.add(new double[] {curX0, curY0, curZ0, curX1, curY1, curZ1});
                curT0 = seg[0];
                curT1 = seg[1];
                curX0 = seg[2];
                curY0 = seg[3];
                curZ0 = seg[4];
                curX1 = seg[5];
                curY1 = seg[6];
                curZ1 = seg[7];
            }
            if (have) {
                out.add(new double[] {curX0, curY0, curZ0, curX1, curY1, curZ1});
            }
        }
    }

    /** 两段共线且相接 ⇒ 合并成一段；否则 null ✓。 */
    @Nullable
    private static double[] tryMerge(final double[] a, final double[] b) {
        final double[] d1 = {a[3] - a[0], a[4] - a[1], a[5] - a[2]};
        final double[] d2 = {b[3] - b[0], b[4] - b[1], b[5] - b[2]};
        final double[] c = {d1[1] * d2[2] - d1[2] * d2[1],
                d1[2] * d2[0] - d1[0] * d2[2],
                d1[0] * d2[1] - d1[1] * d2[0]};
        final double len1 = Math.sqrt(d1[0] * d1[0] + d1[1] * d1[1] + d1[2] * d1[2]);
        final double len2 = Math.sqrt(d2[0] * d2[0] + d2[1] * d2[1] + d2[2] * d2[2]);
        if (len1 < 1.0e-9 || len2 < 1.0e-9) {
            return null;
        }
        final double sin = Math.sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2]) / (len1 * len2);
        if (sin > 1.0e-3) {
            return null; // 不共线
        }
        // 找共享端点（容差 1e-4）
        final double[][] ends1 = {{a[0], a[1], a[2]}, {a[3], a[4], a[5]}};
        final double[][] ends2 = {{b[0], b[1], b[2]}, {b[3], b[4], b[5]}};
        for (int i = 0; i < 2; i++) {
            for (int j = 0; j < 2; j++) {
                if (dist(ends1[i], ends2[j]) < 1.0e-4) {
                    final double[] other1 = ends1[1 - i];
                    final double[] other2 = ends2[1 - j];
                    return new double[] {other1[0], other1[1], other1[2],
                            other2[0], other2[1], other2[2]};
                }
            }
        }
        return null;
    }

    private static double dist(final double[] a, final double[] b) {
        final double dx = a[0] - b[0];
        final double dy = a[1] - b[1];
        final double dz = a[2] - b[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static long edgeKey(final int a, final int b) {
        final int lo = Math.min(a, b);
        final int hi = Math.max(a, b);
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }

    private static String quant(final Vector3dc p) {
        return Math.round(p.x() * 10000.0) + "," + Math.round(p.y() * 10000.0) + ","
                + Math.round(p.z() * 10000.0);
    }

    private static Vector3d normal(final Vector3dc a, final Vector3dc b, final Vector3dc c) {
        final Vector3d n = new Vector3d(b).sub(a).cross(new Vector3d(c).sub(a));
        final double len = n.length();
        return len < 1.0e-12 ? new Vector3d(0, 0, 1) : n.div(len, new Vector3d());
    }
}
