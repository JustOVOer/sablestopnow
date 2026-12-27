package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.sketch.EdgeChains;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.ReferenceOutline;
import com.ovo.sablestopnow.sketch.Solid;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 圆弧 / 圆柱识别、几何候选提取与配合引用重匹配（§6.2 / §6.5）。
 *
 * <p>纯几何逻辑，不依赖客户端渲染或世界状态；离线测试可直接构造点集/面数据。
 * 识别失败或存在歧义时宁可不暴露该元素，不猜一个近似结果。
 */
public final class MateGeometryMath {

    private static final int MAX_POINT_CANDIDATES = 192;
    private static final double DIRECTION_EPS = 2.0e-3;
    /** 拾取线/圆/点时换算到屏幕的角容差：约 10px @ 70° FOV。 */
    private static final double PICK_ANGULAR_TOL = 0.025;
    private static final double PICK_MIN_TOL = 0.06;
    private static final int PICK_CIRCLE_SEGMENTS = 48;

    private MateGeometryMath() {
    }

    /** 拾取射线到几何的最近点：{@code distance} 为垂距，{@code along} 为沿射线的参数。 */
    public record RayNearest(double distance, double along) {
    }

    /** 从某个特征（Solid）上识别出的一个可引用几何候选。 */
    public record Candidate(UUID featureId, MateGeom geom) {
        public String fingerprint() {
            return geom.fingerprint();
        }

        public PartGeomRef toRef(final UUID instanceId, final UUID partId) {
            return new PartGeomRef(instanceId, partId, featureId, geom, geom.fingerprint(), true);
        }
    }

    // ============ 圆 / 圆柱拟合 ============

    /**
     * 从三维点集拟合圆（平面 + 圆心 + 半径）。
     *
     * <p>要求至少 4 个不同点、明显非共线且到同一平面的偏差与半径残差都在容差内；
     * 三角面/方形等非圆轮廓会被拒绝。
     */
    @Nullable
    public static MateGeom fitCircle(final List<Vector3d> input, @Nullable final Vector3dc hintNormal) {
        final List<Vector3d> pts = uniqueFinite(input);
        if (pts.size() < 4) {
            return null;
        }
        final Vector3d mean = mean(pts);
        final double[][] cov = covariance(pts, mean);
        final Eigen eigen = eigenSymmetric3(cov);
        if (eigen.values[2] < 1.0e-12) {
            return null;
        }
        // 共线（第二特征值相对最大特征值可忽略）⇒ 不可能确定唯一圆。
        if (eigen.values[1] < 1.0e-6 * eigen.values[2]) {
            return null;
        }
        Vector3d normal = new Vector3d(eigen.vectors[0][0], eigen.vectors[0][1], eigen.vectors[0][2]);
        if (normal.lengthSquared() < 1.0e-18) {
            return null;
        }
        normal.normalize();
        if (hintNormal != null && hintNormal.lengthSquared() > 1.0e-18
                && normal.dot(hintNormal) < 0.0) {
            normal.negate();
        } else if (hintNormal == null) {
            normal = canonicalDirection(normal);
        }
        final Vector3d u = perpendicularTo(normal);
        final Vector3d v = new Vector3d(normal).cross(u).normalize();
        // 所有点必须基本共面。
        double maxPlane = 0.0;
        for (final Vector3d p : pts) {
            maxPlane = Math.max(maxPlane, Math.abs(new Vector3d(p).sub(mean).dot(normal)));
        }
        if (maxPlane > 2.0e-3) {
            return null;
        }
        final double[] circle = fitCircle2D(pts, mean, u, v);
        if (circle == null) {
            return null;
        }
        final double radius = circle[2];
        if (!(radius > 1.0e-4) || radius > 1.0e5) {
            return null;
        }
        final Vector3d center = new Vector3d(mean).fma(circle[0], u).fma(circle[1], v);
        double maxRadial = 0.0;
        for (final Vector3d p : pts) {
            final Vector3d d = new Vector3d(p).sub(center);
            d.fma(-d.dot(normal), normal);
            maxRadial = Math.max(maxRadial, Math.abs(d.length() - radius));
        }
        if (maxRadial > Math.max(2.5e-3, radius * 0.02)) {
            return null;
        }
        return MateGeom.circle(center, normal, radius);
    }

    @Nullable
    public static MateGeom fitCircle(final List<Vector3d> input) {
        return fitCircle(input, null);
    }

    /**
     * 从曲面点集与三角面法线拟合圆柱轴/半径。
     *
     * <p>法线协方差最小的主方向作为轴；平面（法线全同）、球（法线各向同性）等
     * 不满足“绕单一轴旋转”分布的情形会被拒绝。
     */
    @Nullable
    public static MateGeom fitCylinder(final List<Vector3d> inputPoints,
                                      final List<Vector3d> inputNormals) {
        final List<Vector3d> pts = uniqueFinite(inputPoints);
        final List<Vector3d> normals = new ArrayList<>();
        if (inputNormals != null) {
            for (final Vector3d n : inputNormals) {
                if (n == null || !finite(n) || n.lengthSquared() < 1.0e-12) {
                    continue;
                }
                normals.add(new Vector3d(n).normalize());
            }
        }
        if (pts.size() < 4 || normals.size() < 4) {
            return null;
        }
        // 法线协方差：圆柱法线都落在垂直于轴的平面内，轴向方差≈0。
        final double[][] cov = new double[3][3];
        for (final Vector3d n : normals) {
            cov[0][0] += n.x * n.x;
            cov[0][1] += n.x * n.y;
            cov[0][2] += n.x * n.z;
            cov[1][0] += n.y * n.x;
            cov[1][1] += n.y * n.y;
            cov[1][2] += n.y * n.z;
            cov[2][0] += n.z * n.x;
            cov[2][1] += n.z * n.y;
            cov[2][2] += n.z * n.z;
        }
        final double invN = 1.0 / normals.size();
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                cov[i][j] *= invN;
            }
        }
        final Eigen eigen = eigenSymmetric3(cov);
        if (eigen.values[2] < 1.0e-6) {
            return null;
        }
        // 平面：两个主特征值≈0；球/各向同性：三个主特征值接近。
        if (eigen.values[1] < 0.01 || eigen.values[0] > 0.02 * eigen.values[1]) {
            return null;
        }
        Vector3d axis = new Vector3d(eigen.vectors[0][0], eigen.vectors[0][1], eigen.vectors[0][2]);
        if (axis.lengthSquared() < 1.0e-18) {
            return null;
        }
        axis = canonicalDirection(axis.normalize());
        final Vector3d mean = mean(pts);
        final Vector3d u = perpendicularTo(axis);
        final Vector3d v = new Vector3d(axis).cross(u).normalize();
        final double[] circle = fitCircle2D(pts, mean, u, v);
        if (circle == null) {
            return null;
        }
        final double radius = circle[2];
        if (!(radius > 1.0e-4) || radius > 1.0e5) {
            return null;
        }
        final Vector3d center = new Vector3d(mean).fma(circle[0], u).fma(circle[1], v);
        double maxRadial = 0.0;
        double minAxial = Double.MAX_VALUE;
        double maxAxial = -Double.MAX_VALUE;
        for (final Vector3d p : pts) {
            final Vector3d d = new Vector3d(p).sub(center);
            final double axial = d.dot(axis);
            final Vector3d radial = new Vector3d(d).fma(-axial, axis);
            maxRadial = Math.max(maxRadial, Math.abs(radial.length() - radius));
            minAxial = Math.min(minAxial, axial);
            maxAxial = Math.max(maxAxial, axial);
        }
        if (maxRadial > Math.max(3.0e-3, radius * 0.03)) {
            return null;
        }
        final double length = maxAxial - minAxial;
        if (!(length > 1.0e-5) || !Double.isFinite(length)) {
            return null;
        }
        return MateGeom.cylinderAxis(center, axis, radius, length);
    }

    // ============ 拾取距离 / 优先级 ============

    /**
     * 射线到点的最近距离与深度（沿射线参数）。只用于拾取；调用方自行过滤 {@code along <= 0}。
     */
    public static RayNearest rayToPoint(final Vector3dc origin, final Vector3dc direction,
                                        final Vector3dc point) {
        final Vector3d d = new Vector3d(direction);
        if (origin == null || point == null || d.lengthSquared() < 1.0e-18) {
            return new RayNearest(Double.MAX_VALUE, -1.0);
        }
        d.normalize();
        final Vector3d rel = new Vector3d(point).sub(origin);
        final double t = rel.dot(d);
        final Vector3d perp = new Vector3d(rel).fma(-t, d);
        return new RayNearest(perp.length(), t);
    }

    /**
     * 射线到线段的最近距离与深度（射线最近点参数）。
     *
     * <p>与“射线打到面的交点再量到棱的距离”不同，这里量的是**射线本身**到棱的距离，
     * 因此面被斜视（掠射）时不会因为交点滑远而把近在眼前的棱判丢。
     */
    public static RayNearest rayToSegment(final Vector3dc origin, final Vector3dc direction,
                                          final Vector3dc a, final Vector3dc b) {
        if (origin == null || a == null || b == null) {
            return new RayNearest(Double.MAX_VALUE, -1.0);
        }
        final Vector3d d1 = new Vector3d(direction);
        if (d1.lengthSquared() < 1.0e-18) {
            return new RayNearest(Double.MAX_VALUE, -1.0);
        }
        d1.normalize();
        final Vector3d d2 = new Vector3d(b).sub(a);
        final double c = d2.lengthSquared();
        if (c < 1.0e-12) {
            return rayToPoint(origin, d1, a);
        }
        final Vector3d r = new Vector3d(origin).sub(a);
        final double bDot = d1.dot(d2);
        final double dDot = d1.dot(r);
        final double e = d2.dot(r);
        final double denom = c - bDot * bDot;
        if (Math.abs(denom) < 1.0e-12) {
            // 射线与线段平行：线段两端到射线的距离相同，取较近的一端。
            final RayNearest ra = rayToPoint(origin, d1, a);
            final RayNearest rb = rayToPoint(origin, d1, b);
            return ra.distance() <= rb.distance() ? ra : rb;
        }
        double u = (e - dDot * bDot) / denom;
        u = Math.max(0.0, Math.min(1.0, u));
        double t = u * bDot - dDot;
        if (t < 0.0) {
            t = 0.0;
            u = Math.max(0.0, Math.min(1.0, e / c));
        }
        final Vector3d pSeg = new Vector3d(a).fma(u, d2);
        final Vector3d pRay = new Vector3d(origin).fma(t, d1);
        return new RayNearest(pSeg.distance(pRay), t);
    }

    /**
     * 射线到圆（按内接多边形采样）的最近距离与深度。
     *
     * @param center 圆心
     * @param normal 圆平面法线
     * @param radius 半径
     */
    public static RayNearest rayToCircle(final Vector3dc origin, final Vector3dc direction,
                                         final Vector3dc center, final Vector3dc normal,
                                         final double radius) {
        if (origin == null || center == null || normal == null
                || !(radius > 0.0) || !Double.isFinite(radius)) {
            return new RayNearest(Double.MAX_VALUE, -1.0);
        }
        final Vector3d n = new Vector3d(normal);
        if (n.lengthSquared() < 1.0e-18) {
            return new RayNearest(Double.MAX_VALUE, -1.0);
        }
        n.normalize();
        final Vector3d u = perpendicularTo(n);
        final Vector3d v = new Vector3d(n).cross(u).normalize();
        final double step = Math.PI * 2.0 / PICK_CIRCLE_SEGMENTS;
        double bestDistance = Double.MAX_VALUE;
        double bestAlong = -1.0;
        double bestAngle = 0.0;
        for (int i = 0; i < PICK_CIRCLE_SEGMENTS; i++) {
            final double angle = step * i;
            final RayNearest near =
                    circleSample(origin, direction, center, u, v, radius, angle);
            if (near.along() <= 0.0) {
                continue;
            }
            if (near.distance() < bestDistance) {
                bestDistance = near.distance();
                bestAlong = near.along();
                bestAngle = angle;
            }
        }
        if (bestDistance == Double.MAX_VALUE) {
            return new RayNearest(Double.MAX_VALUE, -1.0);
        }
        // 在最近采样点两侧做三分细化：大圆（半径几格）时仅靠粗采样会漏掉落在采样点之间的射线。
        double lo = bestAngle - step;
        double hi = bestAngle + step;
        for (int iter = 0; iter < 20; iter++) {
            final double m1 = lo + (hi - lo) / 3.0;
            final double m2 = hi - (hi - lo) / 3.0;
            final double d1 = circleSample(origin, direction, center, u, v, radius, m1)
                    .distance();
            final double d2 = circleSample(origin, direction, center, u, v, radius, m2)
                    .distance();
            if (d1 <= d2) {
                hi = m2;
            } else {
                lo = m1;
            }
        }
        final RayNearest refined = circleSample(origin, direction, center, u, v, radius,
                (lo + hi) * 0.5);
        if (refined.along() > 0.0 && refined.distance() < bestDistance) {
            return refined;
        }
        return new RayNearest(bestDistance, bestAlong);
    }

    private static RayNearest circleSample(final Vector3dc origin, final Vector3dc direction,
                                           final Vector3dc center, final Vector3dc u,
                                           final Vector3dc v, final double radius,
                                           final double angle) {
        final Vector3d p = new Vector3d(center)
                .fma(Math.cos(angle) * radius, u)
                .fma(Math.sin(angle) * radius, v);
        return rayToPoint(origin, direction, p);
    }

    /** 拾取用的点到几何的距离（命中点已在该几何所在面上）。 */
    public static double surfaceDistance(final Vector3dc hit, final MateGeom geom) {
        if (hit == null || geom == null) {
            return Double.MAX_VALUE;
        }
        final Vector3d origin = geom.origin();
        final Vector3d dir = geom.direction();
        final Vector3d d = new Vector3d(hit).sub(origin);
        return switch (geom.kind()) {
            case POINT -> d.length();
            case LINE -> distancePointSegment(hit, origin, dir, geom.length());
            case PLANE -> Math.abs(d.dot(dir));
            case CIRCLE -> {
                final double axial = d.dot(dir);
                final Vector3d radial = new Vector3d(d).fma(-axial, dir);
                yield Math.hypot(radial.length() - geom.radius(), Math.abs(axial));
            }
            case CYLINDER_AXIS -> {
                // 圆柱面：轴向上的位置不影响“是否在面上”（origin 在轴段中点），
                // 只有超出轴段两端才加上越界量。旧公式把 |轴向偏移| 算进分数，
                // 导致细长圆柱只在轴向中段一小条里才算“面上”（圆角柱面极难选中）。
                final double axial = d.dot(dir);
                final Vector3d perp = new Vector3d(d).fma(-axial, dir);
                final double radial = Math.abs(perp.length() - geom.radius());
                final double half = geom.length() * 0.5;
                final double axialOut = geom.length() > 1.0e-9
                        ? Math.max(0.0, Math.abs(axial) - half) : Math.abs(axial);
                yield radial + axialOut;
            }
        };
    }

    /**
     * 拾取优先级（数字越小越优先）。
     *
     * <p>默认遵循“面 / 圆柱面 &gt; 线（含圆边）&gt; 点”；按住 Alt（{@code fine=true}）
     * 时反转，让棱线/圆边/角点从面上优先被选中。圆柱面与平面一样始终是最高级，
     * 不再因为“离轴向中点太远”而掉到线/点后面。
     */
    public static int pickPriority(final MateGeomKind kind, final double distance,
                                   final double tolerance, final boolean fine) {
        if (kind == null) {
            return 9;
        }
        final boolean near = distance <= tolerance;
        if (fine) {
            return switch (kind) {
                case LINE, CIRCLE -> near ? 0 : 4;
                case POINT -> near ? 1 : 5;
                case PLANE, CYLINDER_AXIS -> 2;
            };
        }
        return switch (kind) {
            case PLANE, CYLINDER_AXIS -> 0;
            case LINE, CIRCLE -> near ? 1 : 4;
            case POINT -> near ? 2 : 5;
        };
    }

    private static double distancePointSegment(final Vector3dc p, final Vector3dc origin,
                                               final Vector3dc dir, final double length) {
        final Vector3d d = new Vector3d(p).sub(origin);
        double t = d.dot(dir);
        if (length > 1.0e-6) {
            t = Math.max(-length * 0.5, Math.min(length * 0.5, t));
        }
        return d.fma(-t, dir).length();
    }

    /** 屏幕空间容差（世界单位）：近处不低于 0.06 格，远处随距离线性放大（≈10px）。 */
    public static double pickTolerance(final double worldDepth) {
        return Math.max(PICK_MIN_TOL, Math.max(0.0, worldDepth) * PICK_ANGULAR_TOL);
    }

    // ============ 候选提取 ============

    public static List<Candidate> candidates(final Solid.Placed placed) {
        if (placed == null || placed.solid() == null) {
            return List.of();
        }
        final Features.Graph graph = Features.ofNow(placed);
        return candidates(graph.solidId(), graph.faces(), graph.edges());
    }

    /**
     * 从特征图提取候选：平面 → PLANE/CIRCLE/LINE/POINT；曲面 → CYLINDER_AXIS
     * （并尝试其边界的圆）。
     */
    public static List<Candidate> candidates(final UUID featureId, final List<Features.Face> faces,
                                             final List<Vector3d[]> edges) {
        if (featureId == null) {
            return List.of();
        }
        final Map<String, Candidate> out = new LinkedHashMap<>();
        addFaces(out, featureId, faces);
        if (out.isEmpty() && edges != null) {
            addEdgeFallback(out, featureId, edges);
        }
        return new ArrayList<>(out.values());
    }

    /** 所有候选拼接（跳过 null）。 */
    public static List<Candidate> allCandidates(final List<Solid.Placed> placedList) {
        final List<Candidate> out = new ArrayList<>();
        if (placedList == null) {
            return out;
        }
        for (final Solid.Placed placed : placedList) {
            out.addAll(candidates(placed));
        }
        return out;
    }

    /** 从某个重建面直接提取候选（客户端拾取/高亮共用，保证与模型重建面一致）。 */
    public static List<Candidate> faceCandidates(final UUID featureId, final Features.Face face) {
        if (featureId == null || face == null) {
            return List.of();
        }
        return candidates(featureId, List.of(face), List.of());
    }

    /**
     * 在重建特征图中找出某个配合几何实际来自的那个重建面。
     *
     * <p>渲染高亮用它直接高亮鼠标所指的真实面（三角形填充 + 边界），而不是抽象线框。
     */
    @Nullable
    public static Features.Face sourceFace(final UUID featureId, final MateGeom expected,
                                           final List<Solid.Placed> placedList) {
        if (featureId == null || expected == null || placedList == null) {
            return null;
        }
        Features.Face bestFace = null;
        double bestScore = Double.MAX_VALUE;
        for (final Solid.Placed placed : placedList) {
            if (placed == null || placed.solid() == null) {
                continue;
            }
            final Features.Graph graph = Features.ofNow(placed);
            if (!featureId.equals(graph.solidId())) {
                continue;
            }
            for (final Features.Face face : graph.faces()) {
                for (final Candidate candidate : faceCandidates(featureId, face)) {
                    final MateGeom geom = candidate.geom();
                    if (expected.approxEquals(geom, DIRECTION_EPS)) {
                        return face;
                    }
                    // 渲染兜底：同 feature + 同类型里取最近的面，避免重建数值抖动时只画边框。
                    if (geom.kind() == expected.kind()) {
                        final double score = expected.origin().distance(geom.origin())
                                + expected.direction().distance(geom.direction())
                                + Math.abs(expected.radius() - geom.radius())
                                + Math.abs(expected.length() - geom.length());
                        if (score < bestScore) {
                            bestScore = score;
                            bestFace = face;
                        }
                    }
                }
            }
        }
        return bestFace;
    }

    /**
     * 严格重匹配：同 featureId 且几何近似一致；不按最近坐标猜别的几何。
     */
    @Nullable
    public static Candidate match(final UUID featureId, final MateGeom expected,
                                  final List<Candidate> candidates) {
        if (featureId == null || expected == null || candidates == null) {
            return null;
        }
        for (final Candidate candidate : candidates) {
            if (!candidate.featureId().equals(featureId)) {
                continue;
            }
            if (expected.approxEquals(candidate.geom(), DIRECTION_EPS)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 创建配合时的宽容匹配：同 featureId 且同几何类型，取几何最接近的一个候选。
     * 只用于“用户刚在模型上选中并提交”的端点（几何应由重建面重新规范化）；
     * 定义编辑后的自动重匹配仍走严格的 {@link #match}。
     */
    @Nullable
    public static Candidate matchLoose(final UUID featureId, final MateGeom expected,
                                       final List<Candidate> candidates) {
        if (featureId == null || expected == null || candidates == null) {
            return null;
        }
        Candidate best = null;
        double bestScore = Double.MAX_VALUE;
        for (final Candidate candidate : candidates) {
            if (!candidate.featureId().equals(featureId)
                    || candidate.geom().kind() != expected.kind()) {
                continue;
            }
            final MateGeom g = candidate.geom();
            final double score = expected.origin().distance(g.origin())
                    + expected.direction().distance(g.direction())
                    + Math.abs(expected.radius() - g.radius())
                    + Math.abs(expected.length() - g.length());
            if (score < bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static void addFaces(final Map<String, Candidate> out, final UUID featureId,
                                 final List<Features.Face> faces) {
        if (faces == null) {
            return;
        }
        for (final Features.Face face : faces) {
            if (face == null) {
                continue;
            }
            if (face.planar() && face.normal() != null && face.origin() != null) {
                final double half = faceHalfExtent(face);
                add(out, featureId, MateGeom.plane(face.origin(), face.normal(), half));
            }
            final List<double[]> segs = face.segments();
            if (segs != null && !segs.isEmpty()) {
                final List<Vector3d> points = uniquePoints(segs);
                // 点候选：边界角点（上限防止超大轮廓刷屏）。
                int pointCount = 0;
                for (final Vector3d p : points) {
                    if (pointCount++ >= MAX_POINT_CANDIDATES) {
                        break;
                    }
                    add(out, featureId, MateGeom.point(p));
                }
                // 直线棱候选：只取真正直边（弧的离散步不进 LINE 候选）。
                for (final double[] s : ReferenceOutline.straightEdges(segs)) {
                    final Vector3d a = new Vector3d(s[0], s[1], s[2]);
                    final Vector3d b = new Vector3d(s[3], s[4], s[5]);
                    final double len = a.distance(b);
                    if (len < 1.0e-4) {
                        continue;
                    }
                    final Vector3d dir = new Vector3d(b).sub(a).normalize();
                    final Vector3d mid = new Vector3d(a).add(b).mul(0.5);
                    add(out, featureId, MateGeom.line(mid, dir, len));
                }
                // 圆候选：仅从曲线碎段连通分量拟合。不能直接对“边界顶点”拟合——
                // 矩形/正多边形的顶点也共圆，单凭点集会把方形面误认成圆。
                final Vector3d hint = face.normal() == null ? null : new Vector3d(face.normal());
                for (final List<Vector3d> chain : curveComponents(segs)) {
                    final MateGeom circle = fitCircle(chain, hint);
                    if (circle != null) {
                        add(out, featureId, circle);
                        add(out, featureId, MateGeom.point(circle.origin()));
                    }
                }
            }
            if (!face.planar()) {
                final List<Vector3d> triPoints = new ArrayList<>();
                final List<Vector3d> triNormals = new ArrayList<>();
                if (face.triangles() != null) {
                    for (final Vector3d[] tri : face.triangles()) {
                        if (tri == null || tri.length < 3 || tri[0] == null || tri[1] == null
                                || tri[2] == null) {
                            continue;
                        }
                        triPoints.add(tri[0]);
                        triPoints.add(tri[1]);
                        triPoints.add(tri[2]);
                        final Vector3d n = new Vector3d(tri[1]).sub(tri[0])
                                .cross(new Vector3d(tri[2]).sub(tri[0]));
                        if (n.lengthSquared() > 1.0e-14) {
                            triNormals.add(n.normalize());
                        }
                    }
                }
                final MateGeom cylinder = fitCylinder(triPoints, triNormals);
                if (cylinder != null) {
                    add(out, featureId, cylinder);
                }
            }
        }
    }

    private static void addEdgeFallback(final Map<String, Candidate> out, final UUID featureId,
                                        final List<Vector3d[]> edges) {
        for (final Vector3d[] edge : edges) {
            if (edge == null || edge.length < 2 || edge[0] == null || edge[1] == null) {
                continue;
            }
            final Vector3d a = edge[0];
            final Vector3d b = edge[1];
            final double len = a.distance(b);
            if (len < 1.0e-5) {
                continue;
            }
            add(out, featureId, MateGeom.point(a));
            add(out, featureId, MateGeom.point(b));
            add(out, featureId, MateGeom.line(new Vector3d(a).add(b).mul(0.5),
                    new Vector3d(b).sub(a).normalize(), len));
        }
    }

    private static void add(final Map<String, Candidate> out, final UUID featureId,
                            final MateGeom geom) {
        final String key = featureId + "|" + geom.fingerprint();
        out.putIfAbsent(key, new Candidate(featureId, geom));
    }

    private static double faceHalfExtent(final Features.Face face) {
        final Vector3d origin = face.origin();
        double max = 0.0;
        if (face.triangles() != null) {
            for (final Vector3d[] tri : face.triangles()) {
                if (tri == null) {
                    continue;
                }
                for (final Vector3d p : tri) {
                    if (p != null) {
                        max = Math.max(max, p.distance(origin));
                    }
                }
            }
        }
        return max < 0.05 ? 0.5 : max;
    }

    private static List<Vector3d> uniquePoints(final List<double[]> segs) {
        final Map<String, Vector3d> unique = new LinkedHashMap<>();
        for (final double[] s : segs) {
            if (s == null || s.length < 6) {
                continue;
            }
            putUnique(unique, new Vector3d(s[0], s[1], s[2]));
            putUnique(unique, new Vector3d(s[3], s[4], s[5]));
        }
        return new ArrayList<>(unique.values());
    }

    private static void putUnique(final Map<String, Vector3d> map, final Vector3d p) {
        map.putIfAbsent(quantKey(p), p);
    }

    /**
     * 曲线碎段按端点连通聚合；只返回至少 4 个不同点的分量，避免把单独小圆弧
     * 或三角边界误判成圆。
     */
    private static List<List<Vector3d>> curveComponents(final List<double[]> segs) {
        final List<List<Vector3d>> out = new ArrayList<>();
        final int n = segs.size();
        if (n == 0) {
            return out;
        }
        final boolean[] curve = ReferenceOutline.curveFlags(segs);
        final int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        for (int i = 0; i < n; i++) {
            if (!curve[i]) {
                continue;
            }
            for (int j = i + 1; j < n; j++) {
                if (!curve[j]) {
                    continue;
                }
                if (segmentsTouch(segs.get(i), segs.get(j))) {
                    union(parent, i, j);
                }
            }
        }
        final Map<Integer, List<Vector3d>> groups = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            if (!curve[i]) {
                continue;
            }
            final int root = find(parent, i);
            final List<Vector3d> pts = groups.computeIfAbsent(root, k -> new ArrayList<>());
            final double[] s = segs.get(i);
            if (s != null && s.length >= 6) {
                addUnique(pts, new Vector3d(s[0], s[1], s[2]));
                addUnique(pts, new Vector3d(s[3], s[4], s[5]));
            }
        }
        for (final List<Vector3d> pts : groups.values()) {
            if (pts.size() >= 4) {
                out.add(pts);
            }
        }
        return out;
    }

    private static void addUnique(final List<Vector3d> pts, final Vector3d p) {
        for (final Vector3d existing : pts) {
            if (existing.distance(p) < 1.0e-4) {
                return;
            }
        }
        pts.add(p);
    }

    private static boolean segmentsTouch(final double[] a, final double[] b) {
        if (a == null || b == null || a.length < 6 || b.length < 6) {
            return false;
        }
        return close3(a[0], a[1], a[2], b[0], b[1], b[2])
                || close3(a[0], a[1], a[2], b[3], b[4], b[5])
                || close3(a[3], a[4], a[5], b[0], b[1], b[2])
                || close3(a[3], a[4], a[5], b[3], b[4], b[5]);
    }

    private static boolean close3(final double ax, final double ay, final double az,
                                  final double bx, final double by, final double bz) {
        final double dx = ax - bx;
        final double dy = ay - by;
        final double dz = az - bz;
        return dx * dx + dy * dy + dz * dz < 1.0e-6;
    }

    private static int find(final int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private static void union(final int[] parent, final int a, final int b) {
        final int ra = find(parent, a);
        final int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
    }

    // ============ 基础数学 ============

    private static List<Vector3d> uniqueFinite(final List<Vector3d> input) {
        final List<Vector3d> out = new ArrayList<>();
        if (input == null) {
            return out;
        }
        for (final Vector3d p : input) {
            if (p == null || !finite(p)) {
                continue;
            }
            boolean duplicate = false;
            for (final Vector3d q : out) {
                if (q.distanceSquared(p) < 1.0e-10) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                out.add(new Vector3d(p));
            }
        }
        return out;
    }

    private static boolean finite(final Vector3dc v) {
        return Double.isFinite(v.x()) && Double.isFinite(v.y()) && Double.isFinite(v.z());
    }

    private static Vector3d mean(final List<Vector3d> pts) {
        final Vector3d mean = new Vector3d();
        for (final Vector3d p : pts) {
            mean.add(p);
        }
        return mean.div(pts.size());
    }

    private static double[][] covariance(final List<Vector3d> pts, final Vector3d mean) {
        final double[][] cov = new double[3][3];
        for (final Vector3d p : pts) {
            final double x = p.x - mean.x;
            final double y = p.y - mean.y;
            final double z = p.z - mean.z;
            cov[0][0] += x * x;
            cov[0][1] += x * y;
            cov[0][2] += x * z;
            cov[1][0] += y * x;
            cov[1][1] += y * y;
            cov[1][2] += y * z;
            cov[2][0] += z * x;
            cov[2][1] += z * y;
            cov[2][2] += z * z;
        }
        final double inv = 1.0 / pts.size();
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                cov[i][j] *= inv;
            }
        }
        return cov;
    }

    /**
     * 平面内最小二乘圆：返回 {cx, cy, radius}（相对 mean 沿 u/v 的偏移）。
     */
    @Nullable
    private static double[] fitCircle2D(final List<Vector3d> pts, final Vector3d mean,
                                        final Vector3d u, final Vector3d v) {
        double sxx = 0.0;
        double sxy = 0.0;
        double syy = 0.0;
        double rhsX = 0.0;
        double rhsY = 0.0;
        final double[] xs = new double[pts.size()];
        final double[] ys = new double[pts.size()];
        for (int i = 0; i < pts.size(); i++) {
            final Vector3d d = new Vector3d(pts.get(i)).sub(mean);
            final double x = d.dot(u);
            final double y = d.dot(v);
            xs[i] = x;
            ys[i] = y;
            final double r2 = x * x + y * y;
            sxx += x * x;
            sxy += x * y;
            syy += y * y;
            rhsX += 0.5 * x * r2;
            rhsY += 0.5 * y * r2;
        }
        final double det = sxx * syy - sxy * sxy;
        if (Math.abs(det) < 1.0e-12) {
            return null;
        }
        final double cx = (rhsX * syy - rhsY * sxy) / det;
        final double cy = (rhsY * sxx - rhsX * sxy) / det;
        double radius = 0.0;
        for (int i = 0; i < pts.size(); i++) {
            radius += Math.hypot(xs[i] - cx, ys[i] - cy);
        }
        radius /= pts.size();
        return new double[] {cx, cy, radius};
    }

    private static Vector3d perpendicularTo(final Vector3d n) {
        final Vector3d ref = Math.abs(n.y) > 0.9 ? new Vector3d(1, 0, 0)
                : new Vector3d(0, 1, 0);
        final Vector3d out = new Vector3d(ref).cross(n);
        if (out.lengthSquared() < 1.0e-18) {
            out.set(n).cross(new Vector3d(1, 0, 0));
        }
        return out.normalize();
    }

    private static Vector3d canonicalDirection(final Vector3d d) {
        final Vector3d out = new Vector3d(d).normalize();
        if (out.x < -1.0e-9
                || (Math.abs(out.x) <= 1.0e-9 && out.y < -1.0e-9)
                || (Math.abs(out.x) <= 1.0e-9 && Math.abs(out.y) <= 1.0e-9 && out.z < 0.0)) {
            out.negate();
        }
        return out;
    }

    private static final class Eigen {
        final double[] values = new double[3];
        final double[][] vectors = new double[3][3]; // columns are eigenvectors
    }

    /** 3x3 对称矩阵 Jacobi 特征分解；按特征值升序返回。 */
    private static Eigen eigenSymmetric3(final double[][] input) {
        final double[][] a = new double[3][3];
        for (int i = 0; i < 3; i++) {
            System.arraycopy(input[i], 0, a[i], 0, 3);
        }
        final double[][] vec = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
        for (int sweep = 0; sweep < 64; sweep++) {
            int p = 0;
            int q = 1;
            double maxOff = Math.abs(a[0][1]);
            if (Math.abs(a[0][2]) > maxOff) {
                p = 0;
                q = 2;
                maxOff = Math.abs(a[0][2]);
            }
            if (Math.abs(a[1][2]) > maxOff) {
                p = 1;
                q = 2;
                maxOff = Math.abs(a[1][2]);
            }
            if (maxOff < 1.0e-15) {
                break;
            }
            final double app = a[p][p];
            final double aqq = a[q][q];
            final double apq = a[p][q];
            final double tau = (aqq - app) / (2.0 * apq);
            final double t = (tau >= 0.0 ? 1.0 : -1.0)
                    / (Math.abs(tau) + Math.sqrt(1.0 + tau * tau));
            final double c = 1.0 / Math.sqrt(1.0 + t * t);
            final double s = t * c;
            for (int k = 0; k < 3; k++) {
                final double akp = a[k][p];
                final double akq = a[k][q];
                a[k][p] = c * akp - s * akq;
                a[k][q] = s * akp + c * akq;
            }
            for (int k = 0; k < 3; k++) {
                final double apk = a[p][k];
                final double aqk = a[q][k];
                a[p][k] = c * apk - s * aqk;
                a[q][k] = s * apk + c * aqk;
            }
            for (int k = 0; k < 3; k++) {
                final double vkp = vec[k][p];
                final double vkq = vec[k][q];
                vec[k][p] = c * vkp - s * vkq;
                vec[k][q] = s * vkp + c * vkq;
            }
        }
        final int[] order = {0, 1, 2};
        // 3 元素简单选择排序（升序）。
        for (int i = 0; i < 3; i++) {
            for (int j = i + 1; j < 3; j++) {
                if (a[order[j]][order[j]] < a[order[i]][order[i]]) {
                    final int tmp = order[i];
                    order[i] = order[j];
                    order[j] = tmp;
                }
            }
        }
        final Eigen out = new Eigen();
        for (int c = 0; c < 3; c++) {
            final int col = order[c];
            out.values[c] = a[col][col];
            for (int r = 0; r < 3; r++) {
                out.vectors[c][r] = vec[r][col];
            }
        }
        return out;
    }

    private static String quantKey(final Vector3dc p) {
        return Math.round(p.x() * 10000.0) + ":" + Math.round(p.y() * 10000.0)
                + ":" + Math.round(p.z() * 10000.0);
    }
}
