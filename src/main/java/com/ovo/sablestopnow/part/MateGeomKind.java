package com.ovo.sablestopnow.part;

/**
 * 新装配配合可引用的几何元素类型（P5）。
 *
 * <p>点 / 线 / 面用于重合、距离、角度；圆与圆柱轴线用于同心。
 */
public enum MateGeomKind {
    POINT,
    LINE,
    PLANE,
    CIRCLE,
    CYLINDER_AXIS;

    public boolean directional() {
        return this != POINT;
    }

    public boolean axisLike() {
        return this == LINE || this == CYLINDER_AXIS;
    }

    public boolean circular() {
        return this == CIRCLE || this == CYLINDER_AXIS;
    }

    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    public static MateGeomKind byId(final String raw) {
        if (raw == null) {
            return POINT;
        }
        try {
            return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (final RuntimeException ignored) {
            return POINT;
        }
    }
}
