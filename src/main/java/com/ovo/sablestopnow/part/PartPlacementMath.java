package com.ovo.sablestopnow.part;

import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.List;

/**
 * 零件快捷放置的纯几何逻辑（P4，可离线测试）。
 *
 * <p>约定（§5.6 / §10.2）：零件局部 +Z 对齐命中面外法线；Q/E 绕命中面法线
 * （局部 Z）旋转 90°；R / Shift+R 绕面内两轴（基准切向 X/Y）旋转 90°。
 * 放置时先按当前朝向把零件沿法线贴合到命中平面，再沿法线以固定步长外移直到
 * 不与已有几何碰撞；超过上限（默认 64 格）视为无法放置。
 */
public final class PartPlacementMath {

    public static final double DEFAULT_STEP = 0.05;
    public static final double DEFAULT_MAX_SHIFT = 64.0;

    private PartPlacementMath() {
    }

    /**
     * 基础朝向：把零件局部 +Z 对齐到给定法线，另外两轴取稳定的切向基。
     * 返回值已归一化。
     */
    public static Quaterniond baseOrientation(final Vector3dc normal) {
        final Vector3d n = safeNormal(normal, new Vector3d(0, 1, 0));
        final Vector3d ref = Math.abs(n.y) < 0.95
                ? new Vector3d(0, 1, 0) : new Vector3d(1, 0, 0);
        final Vector3d e1 = new Vector3d(ref).cross(n).normalize();
        final Vector3d e2 = new Vector3d(n).cross(e1).normalize();
        // 列向量 [e1 e2 n] 是右手正交基（e1 × e2 = n）。
        final org.joml.Matrix3d m = new org.joml.Matrix3d(
                e1.x, e1.y, e1.z,
                e2.x, e2.y, e2.z,
                n.x, n.y, n.z);
        return m.getNormalizedRotation(new Quaterniond());
    }

    /** 最终朝向 = 基准朝向 * 相对调整（相对调整在“法线为 +Z”的切向基里定义）。 */
    public static Quaterniond composeOrientation(final Vector3dc normal,
                                                 final Quaterniond relative) {
        final Quaterniond base = baseOrientation(normal);
        if (relative != null) {
            base.mul(relative);
        }
        return base.normalize();
    }

    /** Q/E：绕法线（局部 Z）旋转，quarter 为 90° 的整数倍。 */
    public static Quaterniond spin(final Quaterniond relative, final int quarter) {
        final double angle = Math.toRadians(90.0) * quarter;
        final Quaterniond step = new Quaterniond().rotationZ(angle);
        return relative == null ? step : step.mul(relative).normalize();
    }

    /**
     * R / Shift+R：绕面内切向轴旋转。axis=0 为切向 X，axis=1 为切向 Y；
     * quarter 为 90° 的整数倍。
     */
    public static Quaterniond tilt(final Quaterniond relative, final int axis, final int quarter) {
        final double angle = Math.toRadians(90.0) * quarter;
        final Quaterniond step = axis == 1
                ? new Quaterniond().rotationY(angle)
                : new Quaterniond().rotationX(angle);
        return relative == null ? step : step.mul(relative).normalize();
    }

    /**
     * 计算贴合平移：让旋转后的包围盒在法线方向上的最小支撑点刚好落在命中平面上。
     *
     * @param bounds 定义局部包围盒 {minX,minY,minZ,maxX,maxY,maxZ}；null 表示空定义，
     *               直接令实例原点位于命中点
     */
    public static Vector3d fitTranslation(final Vector3dc hitPoint, final Vector3dc normal,
                                           final double[] bounds, final Quaterniond orientation) {
        final Vector3d n = safeNormal(normal, new Vector3d(0, 1, 0));
        final Vector3d point = new Vector3d(hitPoint);
        if (bounds == null || bounds.length < 6) {
            return point;
        }
        double minSupport = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            final double x = (i & 1) == 0 ? bounds[0] : bounds[3];
            final double y = (i & 2) == 0 ? bounds[1] : bounds[4];
            final double z = (i & 4) == 0 ? bounds[2] : bounds[5];
            final Vector3d c = new Vector3d(x, y, z);
            if (orientation != null) {
                orientation.transform(c);
            }
            minSupport = Math.min(minSupport, c.dot(n));
        }
        if (!Double.isFinite(minSupport)) {
            return point;
        }
        return point.fma(-minSupport, n, new Vector3d());
    }

    /** 旋转后包围盒（轴对齐）在给定平移下的世界/体局部 AABB。 */
    public static double[] transformedBounds(final double[] bounds,
                                             final Quaterniond orientation,
                                             final Vector3dc translation) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            final double x = (i & 1) == 0 ? bounds[0] : bounds[3];
            final double y = (i & 2) == 0 ? bounds[1] : bounds[4];
            final double z = (i & 4) == 0 ? bounds[2] : bounds[5];
            final Vector3d c = new Vector3d(x, y, z);
            if (orientation != null) {
                orientation.transform(c);
            }
            if (translation != null) {
                c.add(translation);
            }
            minX = Math.min(minX, c.x);
            minY = Math.min(minY, c.y);
            minZ = Math.min(minZ, c.z);
            maxX = Math.max(maxX, c.x);
            maxY = Math.max(maxY, c.y);
            maxZ = Math.max(maxZ, c.z);
        }
        return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
    }

    /** 两个 AABB 是否相交（允许贴面；eps 为容差）。 */
    public static boolean intersects(final double[] a, final double[] b, final double eps) {
        if (a == null || b == null || a.length < 6 || b.length < 6) {
            return false;
        }
        return a[0] < b[3] - eps && a[3] > b[0] + eps
                && a[1] < b[4] - eps && a[4] > b[1] + eps
                && a[2] < b[5] - eps && a[5] > b[2] + eps;
    }

    public record FitResult(InstanceTransform transform, double shift, boolean blocked) {
        public boolean valid() {
            return transform != null && !blocked;
        }
    }

    /**
     * 完整放置解算：贴合 -> 沿法线逐步外移直到不与 colliders（体局部 AABB）相交。
     */
    public static FitResult solve(final Vector3dc hitPoint, final Vector3dc normal,
                                  final double[] bounds, final Quaterniond relative,
                                  final List<double[]> colliders,
                                  final double step, final double maxShift) {
        final Vector3d n = safeNormal(normal, new Vector3d(0, 1, 0));
        final Quaterniond orientation = composeOrientation(n, relative);
        final Vector3d base = fitTranslation(hitPoint, n, bounds, orientation);
        if (bounds == null || bounds.length < 6) {
            final InstanceTransform t = toTransform(orientation, base);
            return new FitResult(t, 0.0, false);
        }
        final double safeStep = step <= 1.0e-6 ? DEFAULT_STEP : step;
        final double limit = maxShift <= 0.0 ? DEFAULT_MAX_SHIFT : maxShift;
        final int steps = (int) Math.ceil(limit / safeStep);
        for (int i = 0; i <= steps; i++) {
            final double shift = Math.min(limit, i * safeStep);
            final Vector3d translation = new Vector3d(base).fma(shift, n, new Vector3d());
            final double[] aabb = transformedBounds(bounds, orientation, translation);
            boolean clash = false;
            if (colliders != null) {
                for (final double[] collider : colliders) {
                    if (intersects(aabb, collider, 1.0e-4)) {
                        clash = true;
                        break;
                    }
                }
            }
            if (!clash) {
                return new FitResult(toTransform(orientation, translation), shift, false);
            }
        }
        return new FitResult(null, limit, true);
    }

    public static InstanceTransform toTransform(final Quaterniond orientation,
                                                final Vector3dc translation) {
        final Quaterniond q = orientation == null ? new Quaterniond() : orientation.normalize(new Quaterniond());
        return new InstanceTransform(translation.x(), translation.y(), translation.z(),
                q.x, q.y, q.z, q.w, false);
    }

    private static Vector3d safeNormal(final Vector3dc normal, final Vector3d fallback) {
        if (normal == null) {
            return fallback;
        }
        final Vector3d out = new Vector3d(normal);
        if (out.lengthSquared() < 1.0e-12) {
            return fallback;
        }
        return out.normalize();
    }
}
