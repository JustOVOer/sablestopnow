package com.ovo.sablestopnow.anim;

/**
 * CC 任意模式下的目标姿态。
 *
 * <p>坐标语义与普通动画的**状态2**完全一致：旋转是模型物体坐标系的欧拉角
 * （度，先 X 再 Y 再 Z），位置是 plot 局部空间里、沿动画坐标系 F 的平移。
 * 不是世界坐标，也不是 Sable body 坐标。
 */
public record AnimationPose(double rx, double ry, double rz,
                            double tx, double ty, double tz) {

    public static final AnimationPose ZERO = new AnimationPose(0, 0, 0, 0, 0, 0);

    public AnimationPose {
        rx = finiteOr0(rx);
        ry = finiteOr0(ry);
        rz = finiteOr0(rz);
        tx = finiteOr0(tx);
        ty = finiteOr0(ty);
        tz = finiteOr0(tz);
    }

    public static AnimationPose lerp(final AnimationPose a, final AnimationPose b,
                                     final double u) {
        final AnimationPose from = a == null ? ZERO : a;
        final AnimationPose to = b == null ? ZERO : b;
        return new AnimationPose(
                from.rx + (to.rx - from.rx) * u,
                from.ry + (to.ry - from.ry) * u,
                from.rz + (to.rz - from.rz) * u,
                from.tx + (to.tx - from.tx) * u,
                from.ty + (to.ty - from.ty) * u,
                from.tz + (to.tz - from.tz) * u);
    }

    private static double finiteOr0(final double value) {
        return Double.isFinite(value) ? value : 0.0;
    }
}
