package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import org.joml.Matrix3d;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * 零件实例相对物理结构 plot 局部系的变换。
 *
 * <p>第一版明确不支持实例缩放（{@code §3.2}）：只有平移、旋转与可选的
 * 镜像反射。镜像用布尔标志表示，并固定乘 {@code S = diag(-1, 1, 1)}，
 * 即任意反射正交矩阵都分解为 {@code R * S}。
 *
 * <p>本类是纯几何工具，所有调用方都通过它做点/方向/法线变换和逆变换，
 * 不要在外部各自拼矩阵后忘记镜像的绕序与法线语义。
 */
public record InstanceTransform(
        double x, double y, double z,
        double qx, double qy, double qz, double qw,
        boolean mirrored) {

    public static final InstanceTransform IDENTITY =
            new InstanceTransform(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, false);

    public InstanceTransform {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Double.isFinite(qx) || !Double.isFinite(qy) || !Double.isFinite(qz)
                || !Double.isFinite(qw)) {
            throw new IllegalArgumentException("InstanceTransform contains non-finite values");
        }
        final double len = Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
        if (len < 1.0e-12 || !Double.isFinite(len)) {
            qx = 0.0;
            qy = 0.0;
            qz = 0.0;
            qw = 1.0;
        } else if (Math.abs(len - 1.0) > 1.0e-12) {
            qx /= len;
            qy /= len;
            qz /= len;
            qw /= len;
        }
    }

    public static InstanceTransform translation(final double x, final double y, final double z) {
        return new InstanceTransform(x, y, z, 0.0, 0.0, 0.0, 1.0, false);
    }

    public static InstanceTransform rotation(final Quaterniond quaternion) {
        final Quaterniond q = quaternion == null ? new Quaterniond() : new Quaterniond(quaternion);
        return new InstanceTransform(0.0, 0.0, 0.0, q.x, q.y, q.z, q.w, false);
    }

    public boolean isIdentity() {
        return Math.abs(x) < 1.0e-12 && Math.abs(y) < 1.0e-12 && Math.abs(z) < 1.0e-12
                && Math.abs(qx) < 1.0e-12 && Math.abs(qy) < 1.0e-12 && Math.abs(qz) < 1.0e-12
                && Math.abs(Math.abs(qw) - 1.0) < 1.0e-12 && !mirrored;
    }

    /** 本实例的 4x4 矩阵：{@code T * R * S}。 */
    public Matrix4d matrix() {
        return matrix(new Matrix4d());
    }

    public Matrix4d matrix(final Matrix4d dest) {
        dest.identity();
        dest.translation(x, y, z);
        dest.rotate(new Quaterniond(qx, qy, qz, qw));
        if (mirrored) {
            dest.scale(-1.0, 1.0, 1.0);
        }
        return dest;
    }

    public Vector3d apply(final Vector3dc point) {
        return matrix().transformPosition(new Vector3d(point));
    }

    /** 方向（不含平移）；镜像时同样乘反射矩阵。 */
    public Vector3d applyDirection(final Vector3dc direction) {
        return matrix().transformDirection(new Vector3d(direction));
    }

    /**
     * 法线变换：逆 transpose。
     *
     * <p>本类的线性部分是正交矩阵（含反射），{@code M^-T = M}，
     * 所以与 {@link #applyDirection} 相同；保留独立入口是为了让调用方
     * 在代码里明确表达意图，也便于以后加入缩放时只改这里。
     */
    public Vector3d applyNormal(final Vector3dc normal) {
        return applyDirection(normal);
    }

    /**
     * 逆变换。
     *
     * <p>与镜像组合时不能只把四元数取反：{@code (T R S)^-1 = S R^T T^-1}
     * 仍必须写成 {@code T' R' S}。这里统一用矩阵求逆再分解。
     */
    public InstanceTransform inverse() {
        return fromMatrix(matrix().invert());
    }

    /** 复合：先应用 {@code other}，再应用本变换：{@code this * other}。 */
    public InstanceTransform compose(final InstanceTransform other) {
        final Matrix4d m = new Matrix4d(matrix()).mul(other.matrix());
        return fromMatrix(m);
    }

    /**
     * 从 {@code T * R * S} 形式的矩阵分解出实例变换。
     *
     * @throws IllegalArgumentException 线性部分不是正交反射（例如含缩放）
     */
    public static InstanceTransform fromMatrix(final Matrix4dc source) {
        final Matrix4d m = new Matrix4d(source);
        final Vector3d translation = m.getTranslation(new Vector3d());
        final Matrix3d linear = m.get3x3(new Matrix3d());
        final double det = linear.determinant();
        if (Math.abs(Math.abs(det) - 1.0) > 1.0e-5) {
            throw new IllegalArgumentException("InstanceTransform requires an orthonormal matrix (det=" + det + ")");
        }
        final boolean mirrored = det < 0.0;
        final Matrix3d rotation = new Matrix3d(linear);
        if (mirrored) {
            // Linear = R * diag(-1,1,1) => R = Linear * diag(-1,1,1).
            // JOML names elements m<column><row>; right-multiplying by diag(-1,1,1)
            // flips column 0, i.e. entries m00, m01, m02.
            rotation.m00(-rotation.m00());
            rotation.m01(-rotation.m01());
            rotation.m02(-rotation.m02());
        }
        final Quaterniond quaternion = rotation.getNormalizedRotation(new Quaterniond());
        return new InstanceTransform(
                translation.x, translation.y, translation.z,
                quaternion.x, quaternion.y, quaternion.z, quaternion.w,
                mirrored);
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.putDouble("x", x);
        tag.putDouble("y", y);
        tag.putDouble("z", z);
        tag.putDouble("qx", qx);
        tag.putDouble("qy", qy);
        tag.putDouble("qz", qz);
        tag.putDouble("qw", qw);
        tag.putBoolean("mirrored", mirrored);
        return tag;
    }

    public static InstanceTransform load(final CompoundTag tag) {
        if (tag == null) {
            return IDENTITY;
        }
        return new InstanceTransform(
                tag.getDouble("x"), tag.getDouble("y"), tag.getDouble("z"),
                tag.getDouble("qx"), tag.getDouble("qy"), tag.getDouble("qz"), tag.getDouble("qw"),
                tag.getBoolean("mirrored"));
    }

    public boolean approxEquals(final InstanceTransform other, final double eps) {
        if (other == null || mirrored != other.mirrored) {
            return false;
        }
        if (Math.abs(x - other.x) > eps || Math.abs(y - other.y) > eps
                || Math.abs(z - other.z) > eps) {
            return false;
        }
        final double dot = Math.abs(qx * other.qx + qy * other.qy + qz * other.qz + qw * other.qw);
        return Math.abs(dot - 1.0) < eps;
    }
}
