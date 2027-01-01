package com.ovo.sablestopnow.geometry.api;

/**
 * 旋转拉伸参数：草图平面内的轴 + 带符号角度（弧度，允许 ±2π 整圈）。
 */
public record RevolveSpec(Vec2 axisPoint2D, Vec2 axisDir2D, double angleRad) {

    public RevolveSpec {
        if (!Double.isFinite(angleRad) || Math.abs(angleRad) > 2.0 * Math.PI + 1.0e-9) {
            throw new IllegalArgumentException("revolve angle must be in [-2pi, 2pi]");
        }
    }
}
