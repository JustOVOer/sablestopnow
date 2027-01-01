package com.ovo.sablestopnow.geometry.api;

/**
 * 绝对网格容差（单位：方块）。不要使用后端相对包围盒的默认容差。
 *
 * @param chordTolerance 弦高绝对容差
 * @param angleDeg       相邻三角面最大角度（度）
 * @param maxEdge        允许的最大边长；{@code null} 表示不限制
 */
public record TessellationSpec(double chordTolerance, double angleDeg,
                               @org.jetbrains.annotations.Nullable Double maxEdge,
                               boolean includeNormals, boolean includeFaceIds) {

    public TessellationSpec {
        if (!Double.isFinite(chordTolerance) || chordTolerance <= 0.0) {
            throw new IllegalArgumentException("chordTolerance must be finite and > 0");
        }
        if (!Double.isFinite(angleDeg) || angleDeg <= 0.0 || angleDeg > 180.0) {
            throw new IllegalArgumentException("angleDeg must be in (0, 180]");
        }
        if (maxEdge != null && (!Double.isFinite(maxEdge) || maxEdge <= 0.0)) {
            throw new IllegalArgumentException("maxEdge must be > 0");
        }
    }

    public static TessellationSpec render() {
        return new TessellationSpec(0.002, 15.0, null, true, true);
    }

    public static TessellationSpec preview() {
        return new TessellationSpec(0.01, 20.0, null, false, false);
    }
}
