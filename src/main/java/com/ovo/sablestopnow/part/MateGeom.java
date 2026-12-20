package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Locale;
import java.util.Objects;

/**
 * 配合引用的几何描述（定义局部 / body plot 局部）。
 *
 * <p>纯几何、不依赖 Minecraft 类之外的世界对象，可离线断言：
 * <ul>
 *   <li>{@code POINT}：origin；</li>
 *   <li>{@code LINE}：origin（线段中点）、单位 direction、length（线段长度，0=无限长）；</li>
 *   <li>{@code PLANE}：origin（面上一点）、单位 direction（法线）、length（半尺寸，仅渲染用）；</li>
 *   <li>{@code CIRCLE}：圆心 origin、平面法线 direction、半径 radius；</li>
 *   <li>{@code CYLINDER_AXIS}：轴线上一点 origin、轴向 direction、半径 radius、length（轴段长度）。</li>
 * </ul>
 */
public record MateGeom(MateGeomKind kind, Vector3d origin, Vector3d direction,
                       double radius, double length) {

    public MateGeom {
        Objects.requireNonNull(kind, "mate geom kind");
        final Vector3d o = origin == null ? new Vector3d() : new Vector3d(origin);
        final Vector3d d = direction == null ? new Vector3d(0, 0, 1) : new Vector3d(direction);
        if (!finite(o) || !finite(d)) {
            throw new IllegalArgumentException("MateGeom contains non-finite values");
        }
        if (d.lengthSquared() < 1.0e-18) {
            d.set(0, 0, 1);
        } else {
            d.normalize();
        }
        if (!Double.isFinite(radius) || radius < 0.0) {
            radius = 0.0;
        }
        if (!Double.isFinite(length) || length < 0.0) {
            length = 0.0;
        }
        origin = o;
        direction = d;
    }

    private static boolean finite(final Vector3d v) {
        return Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
    }

    public static MateGeom point(final Vector3dc p) {
        return new MateGeom(MateGeomKind.POINT, new Vector3d(p), null, 0.0, 0.0);
    }

    public static MateGeom line(final Vector3dc origin, final Vector3dc direction, final double length) {
        return new MateGeom(MateGeomKind.LINE, new Vector3d(origin), new Vector3d(direction),
                0.0, length);
    }

    public static MateGeom plane(final Vector3dc origin, final Vector3dc normal, final double halfExtent) {
        return new MateGeom(MateGeomKind.PLANE, new Vector3d(origin), new Vector3d(normal),
                0.0, halfExtent);
    }

    public static MateGeom circle(final Vector3dc center, final Vector3dc normal, final double radius) {
        return new MateGeom(MateGeomKind.CIRCLE, new Vector3d(center), new Vector3d(normal),
                radius, 0.0);
    }

    public static MateGeom cylinderAxis(final Vector3dc origin, final Vector3dc axis,
                                        final double radius, final double length) {
        return new MateGeom(MateGeomKind.CYLINDER_AXIS, new Vector3d(origin), new Vector3d(axis),
                radius, length);
    }

    /** 防御性访问器：调用方修改返回向量不会污染引用本身。 */
    @Override
    public Vector3d origin() {
        return new Vector3d(this.origin);
    }

    @Override
    public Vector3d direction() {
        return new Vector3d(this.direction);
    }

    public MateGeom withOrigin(final Vector3dc next) {
        return new MateGeom(kind, new Vector3d(next), this.direction, radius, length);
    }

    public MateGeom withDirection(final Vector3dc next) {
        return new MateGeom(kind, this.origin, new Vector3d(next), radius, length);
    }

    public MateGeom withRadius(final double next) {
        return new MateGeom(kind, this.origin, this.direction, next, length);
    }

    public MateGeom withLength(final double next) {
        return new MateGeom(kind, this.origin, this.direction, radius, next);
    }

    /**
     * 用实例变换（含镜像反射）变换到 body plot 局部。
     *
     * <p>本模组实例变换线性部分始终是正交矩阵（可含反射），所以方向与法线的
     * 变换矩阵都是同一线性部分；镜像时轴/法线方向会随反射正确翻转。
     */
    public MateGeom apply(@Nullable final InstanceTransform transform) {
        if (transform == null) {
            return this;
        }
        final Vector3d o = transform.apply(this.origin);
        final Vector3d d = transform.applyDirection(this.direction);
        if (d.lengthSquared() < 1.0e-18) {
            d.set(this.direction);
        } else {
            d.normalize();
        }
        return new MateGeom(kind, o, d, radius, length);
    }

    public double distanceTo(final MateGeom other) {
        return this.origin.distance(other.origin);
    }

    public boolean approxEquals(@Nullable final MateGeom other, final double eps) {
        if (other == null || kind != other.kind) {
            return false;
        }
        if (origin.distance(other.origin) > eps) {
            return false;
        }
        if (direction.distance(other.direction) > eps) {
            return false;
        }
        return Math.abs(radius - other.radius) <= eps
                && Math.abs(length - other.length) <= eps;
    }

    /** 稳定的几何指纹；只用于同一 feature 下的重新匹配（不凭最近邻猜目标）。 */
    public String fingerprint() {
        return kind.id() + '|'
                + f(origin.x) + ',' + f(origin.y) + ',' + f(origin.z) + '|'
                + f(direction.x) + ',' + f(direction.y) + ',' + f(direction.z) + '|'
                + f(radius) + '|' + f(length);
    }

    private static String f(final double v) {
        final double rounded = Math.round(v * 10000.0) / 10000.0;
        return String.format(Locale.ROOT, "%.4f", Math.abs(rounded) < 1.0e-9 ? 0.0 : rounded);
    }

    /** 与 direction 垂直的确定性单位向量。 */
    public Vector3d perpendicular() {
        final Vector3d ref = Math.abs(direction.y) > 0.9 ? new Vector3d(1, 0, 0)
                : new Vector3d(0, 1, 0);
        final Vector3d out = new Vector3d(ref).cross(direction);
        if (out.lengthSquared() < 1.0e-18) {
            out.set(direction).cross(new Vector3d(1, 0, 0));
        }
        if (out.lengthSquared() < 1.0e-18) {
            out.set(1, 0, 0);
        }
        return out.normalize();
    }

    public Vector3d secondPerpendicular() {
        return new Vector3d(direction).cross(perpendicular()).normalize();
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.putString("kind", kind.id());
        tag.putDouble("ox", origin.x);
        tag.putDouble("oy", origin.y);
        tag.putDouble("oz", origin.z);
        tag.putDouble("dx", direction.x);
        tag.putDouble("dy", direction.y);
        tag.putDouble("dz", direction.z);
        tag.putDouble("radius", radius);
        tag.putDouble("length", length);
        return tag;
    }

    @Nullable
    public static MateGeom load(final CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        try {
            return new MateGeom(
                    MateGeomKind.byId(tag.getString("kind")),
                    new Vector3d(tag.getDouble("ox"), tag.getDouble("oy"), tag.getDouble("oz")),
                    new Vector3d(tag.getDouble("dx"), tag.getDouble("dy"), tag.getDouble("dz")),
                    tag.getDouble("radius"), tag.getDouble("length"));
        } catch (final RuntimeException ignored) {
            return null;
        }
    }

    public String describe() {
        return kind.id() + "@" + String.format(Locale.ROOT, "%.2f,%.2f,%.2f",
                origin.x, origin.y, origin.z);
    }
}
