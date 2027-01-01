package com.ovo.sablestopnow.geometry.api;

/** 线框采样参数（绝对弦高容差，单位方块）。 */
public record WireframeSpec(double chordTolerance, double angleDeg) {

    public WireframeSpec {
        if (!Double.isFinite(chordTolerance) || chordTolerance <= 0.0) {
            throw new IllegalArgumentException("chordTolerance must be finite and > 0");
        }
        if (!Double.isFinite(angleDeg) || angleDeg <= 0.0 || angleDeg > 180.0) {
            throw new IllegalArgumentException("angleDeg must be in (0, 180]");
        }
    }
}
