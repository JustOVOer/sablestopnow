package com.ovo.sablestopnow.anim;

import org.joml.Matrix3d;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * 模型动画的**纯数学**：状态2 的物体坐标系变换 + 贝塞尔曲线。
 *
 * <p>刻意不依赖 Minecraft / Sable：这样 {@code probeAnim} 可以在无头环境里逐条验证
 * （见 {@code tools/model-dump-src/AnimationProbe.java}）。
 *
 * <h2>坐标系约定（全项目统一，勿改）</h2>
 * <ul>
 *   <li>所有输入/输出都在 **plot 局部空间**；世界坐标由调用方最后乘 sublevel pose。</li>
 *   <li>{@code frame} 是 9 个 double：{@code [0..2] = X 轴，[3..5] = Y 轴，[6..8] = Z 轴}，
 *       三根轴都是单位向量、右手正交。矩阵的**列**就是这三根轴。</li>
 *   <li>旋转角度单位是**度**，且**不取模**：`0 → 720` 的插值会经过两整圈。</li>
 *   <li>欧拉顺序：先绕物体 X，再绕转动后的 Y，最后绕再转动后的 Z ⇒ {@code R = Rx·Ry·Rz}。</li>
 * </ul>
 *
 * <h2>状态2 公式</h2>
 * <pre>
 * x' = P + F · ( T + R(rx,ry,rz) · S(sx,sy,sz) · Fᵀ · (x − P) )
 * </pre>
 * `t=0` 时 `T=0, R=I, S=1`，公式恒等于 `x`（与 F 无关）——
 * 所以“点面把某轴对齐到法线”不会让物体动。
 */
public final class AnimationMath {

    /** 单位坐标系（X/Y/Z 轴 = 世界轴）。 */
    public static final double[] IDENTITY_FRAME = {
            1.0, 0.0, 0.0,
            0.0, 1.0, 0.0,
            0.0, 0.0, 1.0,
    };

    private AnimationMath() {
    }

    // ================================================================
    // 坐标系 / 矩阵
    // ================================================================

    /** 9 个数 → 3×3 矩阵（列 = X/Y/Z 轴）。 */
    public static Matrix3d frameMatrix(final double[] frame) {
        if (frame == null || frame.length < 9) {
            return new Matrix3d();
        }
        // ⚠ JOML 的构造参数与字段都是**列优先**（m00,m01,m02 = 第 0 列）：
        // 这里三组分别就是 X/Y/Z 轴（列 0/1/2）。
        return new Matrix3d(
                frame[0], frame[1], frame[2],
                frame[3], frame[4], frame[5],
                frame[6], frame[7], frame[8]);
    }

    /** 3×3 矩阵 → 9 个数（列 = 轴）。 */
    public static double[] frameOf(final Matrix3d m) {
        // JOML 字段是列优先：m00,m01,m02 = 第 0 列（X 轴）
        return new double[] {
                m.m00(), m.m01(), m.m02(),
                m.m10(), m.m11(), m.m12(),
                m.m20(), m.m21(), m.m22(),
        };
    }

    /** 欧拉角（度）→ 物体坐标系旋转：`R = Rx·Ry·Rz`。 */
    public static Matrix3d rotation(final double rxDeg, final double ryDeg, final double rzDeg) {
        return new Matrix3d().rotationX(Math.toRadians(rxDeg))
                .mul(new Matrix3d().rotationY(Math.toRadians(ryDeg)))
                .mul(new Matrix3d().rotationZ(Math.toRadians(rzDeg)));
    }

    /**
     * 9 个数（列 = X/Y/Z 轴）→ 与 {@link #rotation} 同序的欧拉角（度）。
     * 用于把“点面对齐”得到的矩阵回填到编辑器的坐标系旋转输入框。
     * <p>R = Rx·Ry·Rz 时：{@code b=asin(m02)}，{@code c=atan2(-m01,m00)}，
     * {@code a=atan2(-m12,m22)}；万向锁时令 c=0，只保留 a/b。
     */
    public static double[] eulerDegrees(final double[] frame) {
        final Matrix3d m = frameMatrix(frame);
        // JOML 的 mXY = 第 X 列、第 Y 行；下面用的是数学写法 row/col 的转置。
        // math m02 = JOML m20，math m01 = JOML m10，math m12 = JOML m21。
        final double m02 = Math.max(-1.0, Math.min(1.0, m.m20()));
        final double b = Math.asin(m02);
        double a;
        double c;
        if (Math.abs(m02) > 0.999999) {
            c = 0.0;
            a = Math.atan2(Math.signum(b) * m.m01(), m.m11());
        } else {
            c = Math.atan2(-m.m10(), m.m00());
            a = Math.atan2(-m.m21(), m.m22());
        }
        return new double[] {
                Math.toDegrees(a), Math.toDegrees(b), Math.toDegrees(c),
        };
    }

    /**
     * 状态2 在进度 {@code t} 时的矩阵（`t` 已过曲线，0=状态1，1=状态2）。
     *
     * <p>参数按 `t` 线性插值：旋转用**原始度数**乘 `t`（所以 720° 在 t=0.5 时正好 360°），
     * 平移乘 `t`，缩放从 1 线性过渡到目标值。
     */
    public static Matrix4d stateMatrix(final double px, final double py, final double pz,
                                       final double[] frame,
                                       final double rx, final double ry, final double rz,
                                       final double tx, final double ty, final double tz,
                                       final double sx, final double sy, final double sz,
                                       final double t) {
        // 不 clamp：贝塞尔允许过冲（y>1 / y<0），夹住会把回弹直接抹掉。
        // 只挡掉 NaN/∞，避免把无效值带进矩阵。
        final double u = Double.isFinite(t) ? t : 0.0;
        final Matrix3d f = frameMatrix(frame);
        final Matrix3d fT = new Matrix3d(f).transpose();
        final Matrix3d r = rotation(rx * u, ry * u, rz * u);
        final Matrix3d s = new Matrix3d().scaling(
                1.0 + (sx - 1.0) * u,
                1.0 + (sy - 1.0) * u,
                1.0 + (sz - 1.0) * u);
        final Matrix3d rs = r.mul(s);
        // 注意：translate(...) 是**右乘**（局部平移），与公式的括号顺序一致：
        // T(P) · F · T(T) · R·S · Fᵀ · T(-P)
        return new Matrix4d().identity()
                .translate(px, py, pz)
                .mul(affine(f))
                .translate(tx * u, ty * u, tz * u)
                .mul(affine(rs))
                .mul(affine(fT))
                .translate(-px, -py, -pz);
    }

    /**
     * 物体坐标系（相对全局）的额外变换：先绕枢轴旋转，再整体平移。
     * <p>{@code M' = T(ft·u) · T(P) · R(fr·u) · T(-P) · base}；
     * 这些量属于**状态2**，必须随进度 u 插值，否则状态1 就会被推走。
     * 全部为 0 或 u==0 时直接返回 base，保持原快路径。
     */
    public static Matrix4d withFrameOffset(final Matrix4d base, final double u,
                                           final double px, final double py, final double pz,
                                           final double frx, final double fry, final double frz,
                                           final double ftx, final double fty, final double ftz) {
        if (u == 0.0 || (frx == 0.0 && fry == 0.0 && frz == 0.0
                && ftx == 0.0 && fty == 0.0 && ftz == 0.0)) {
            return base;
        }
        final Matrix3d fr = rotation(frx * u, fry * u, frz * u);
        final Matrix4d frameXf = new Matrix4d().identity()
                .translate(ftx * u, fty * u, ftz * u)
                .translate(px, py, pz)
                .mul(affine(fr))
                .translate(-px, -py, -pz);
        return frameXf.mul(base);
    }

    /** 3×3 线性部分 → 4×4（平移为 0）。 */
    public static Matrix4d affine(final Matrix3d linear) {
        return new Matrix4d(
                linear.m00(), linear.m01(), linear.m02(), 0.0,
                linear.m10(), linear.m11(), linear.m12(), 0.0,
                linear.m20(), linear.m21(), linear.m22(), 0.0,
                0.0, 0.0, 0.0, 1.0);
    }

    /**
     * 点一个面，把物体坐标系的 {@code axis} 轴对齐到面法线。
     *
     * <p>只改 `F`，不改角度 —— 在 `t=0` 时物体不会动。
     *
     * @param axis 0=X, 1=Y, 2=Z
     * @param flip true = 对齐到法线的反向
     * @return 新的 9 个数（右手正交）
     */
    public static double[] alignAxis(final double[] frame, final int axis,
                                     final double nx, final double ny, final double nz,
                                     final boolean flip) {
        final Matrix3d f = frameMatrix(frame);
        final Vector3d target = new Vector3d(nx, ny, nz);
        if (target.lengthSquared() < 1.0e-12) {
            return frameOf(f);
        }
        target.normalize();
        if (flip) {
            target.negate();
        }
        final Vector3d current = f.getColumn(Math.max(0, Math.min(2, axis)), new Vector3d());
        if (current.lengthSquared() < 1.0e-12) {
            return frameOf(f);
        }
        current.normalize();
        final Quaterniond q = new Quaterniond().rotationTo(current, target);
        final Matrix3d rotated = new Matrix3d().rotation(q).mul(f);
        return frameOf(orthonormalize(rotated));
    }

    /** 列向量归一化 + Gram–Schmidt，消除浮点累计误差；保持右手系。 */
    public static Matrix3d orthonormalize(final Matrix3d m) {
        final Vector3d x = m.getColumn(0, new Vector3d());
        final Vector3d y = m.getColumn(1, new Vector3d());
        final Vector3d z = m.getColumn(2, new Vector3d());
        if (x.lengthSquared() < 1.0e-12) {
            return new Matrix3d();
        }
        x.normalize();
        y.fma(-x.dot(y), x);
        if (y.lengthSquared() < 1.0e-12) {
            // 退化：任取一根与 x 垂直的轴
            final Vector3d ref = Math.abs(x.y) > 0.9 ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
            x.cross(ref, y).normalize();
        }
        y.normalize();
        x.cross(y, z).normalize();
        // 列优先：三组分别是 X/Y/Z 轴
        return new Matrix3d(
                x.x, x.y, x.z,
                y.x, y.y, y.z,
                z.x, z.y, z.z);
    }

    // ================================================================
    // 贝塞尔
    // ================================================================

    /**
     * 三次贝塞尔缓动：给定横向进度 {@code u∈[0,1]}，返回纵向值。
     *
     * <p>`P0=(0,0), P1=(x1,y1), P2=(x2,y2), P3=(1,1)`。
     * `x1/x2` 夹在 `[0,1]` 保证横向单调可求逆；`y1/y2` **不夹**，允许冲出 0..1。
     * 先在 x 上二分解出参数 s，再取 Y(s)。
     */
    public static double bezierEase(final double u,
                                    final double x1, final double y1,
                                    final double x2, final double y2) {
        final double target = clamp01(u);
        final double cx1 = clamp01(x1);
        final double cx2 = clamp01(x2);
        if (target <= 0.0) {
            return 0.0;
        }
        if (target >= 1.0) {
            return 1.0;
        }
        double lo = 0.0;
        double hi = 1.0;
        for (int i = 0; i < 40; i++) {
            final double mid = (lo + hi) * 0.5;
            if (bezierX(mid, cx1, cx2) < target) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        final double s = (lo + hi) * 0.5;
        return bezierY(s, y1, y2);
    }

    /** 2→1 方向：同一条曲线反向使用（曲线永远从左到右）。 */
    public static double bezierEaseReverse(final double u,
                                           final double x1, final double y1,
                                           final double x2, final double y2) {
        return 1.0 - bezierEase(u, x1, y1, x2, y2);
    }

    public static double bezierX(final double s, final double x1, final double x2) {
        final double inv = 1.0 - s;
        return 3.0 * inv * inv * s * x1 + 3.0 * inv * s * s * x2 + s * s * s;
    }

    public static double bezierY(final double s, final double y1, final double y2) {
        final double inv = 1.0 - s;
        return 3.0 * inv * inv * s * y1 + 3.0 * inv * s * s * y2 + s * s * s;
    }

    // ================================================================
    // 复合 / 法线 / 工具
    // ================================================================

    /**
     * 按“先应用第一个、再应用第二个”复合（列表顺序 = 树里从上到下）。
     * 返回 `M_n · … · M_1`。
     */
    public static Matrix4d compose(final java.util.List<Matrix4d> ordered) {
        Matrix4d out = new Matrix4d();
        if (ordered == null) {
            return out;
        }
        for (final Matrix4d m : ordered) {
            if (m == null) {
                continue;
            }
            out = new Matrix4d(m).mul(out);
        }
        return out;
    }

    /** 法线变换 = 3×3 线性部分的逆转置（负缩放/镜像也正确）。 */
    public static Matrix3d normalMatrix(final Matrix4d m) {
        final Matrix3d a = new Matrix3d(
                m.m00(), m.m01(), m.m02(),
                m.m10(), m.m11(), m.m12(),
                m.m20(), m.m21(), m.m22());
        if (Math.abs(a.determinant()) < 1.0e-14) {
            return new Matrix3d(a).transpose();
        }
        return a.invert().transpose();
    }

    public static Vector3d transformPoint(final Matrix4d m, final Vector3d p) {
        return m == null ? new Vector3d(p) : m.transformPosition(new Vector3d(p));
    }

    /** 法线：逆转置 + 归一化；零向量原样返回。 */
    public static Vector3d transformNormal(final Matrix4d m, final Vector3d n) {
        if (m == null) {
            return new Vector3d(n);
        }
        final Vector3d out = normalMatrix(m).transform(new Vector3d(n));
        if (out.lengthSquared() < 1.0e-18) {
            return new Vector3d(n);
        }
        return out.normalize();
    }

    public static boolean isIdentity(final Matrix4d m, final double eps) {
        if (m == null) {
            return true;
        }
        return Math.abs(m.m00() - 1.0) <= eps && Math.abs(m.m01()) <= eps
                && Math.abs(m.m02()) <= eps && Math.abs(m.m03()) <= eps
                && Math.abs(m.m10()) <= eps && Math.abs(m.m11() - 1.0) <= eps
                && Math.abs(m.m12()) <= eps && Math.abs(m.m13()) <= eps
                && Math.abs(m.m20()) <= eps && Math.abs(m.m21()) <= eps
                && Math.abs(m.m22() - 1.0) <= eps && Math.abs(m.m23()) <= eps;
    }

    public static double clamp01(final double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        return v < 0.0 ? 0.0 : Math.min(v, 1.0);
    }
}
