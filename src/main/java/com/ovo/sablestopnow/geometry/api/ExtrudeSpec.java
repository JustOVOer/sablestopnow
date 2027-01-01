package com.ovo.sablestopnow.geometry.api;

/**
 * 归一化拉伸范围：沿坐标系 {@code n} 从 {@code depthMin} 拉出
 * {@code depthMax - depthMin}，要求 {@code depthMin < depthMax}。
 */
public record ExtrudeSpec(double depthMin, double depthMax) {

    public ExtrudeSpec {
        if (!Double.isFinite(depthMin) || !Double.isFinite(depthMax)) {
            throw new IllegalArgumentException("extrude depth must be finite");
        }
        if (!(depthMin < depthMax)) {
            throw new IllegalArgumentException("extrude depthMin must be < depthMax");
        }
    }
}
