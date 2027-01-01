package com.ovo.sablestopnow.geometry;

import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.geometry.legacy.LegacyGeometryBackend;

import java.util.Objects;

/**
 * 几何门面的进程级入口。S1 固定为 legacy（CSG + Manifold）；S3 起可切换到
 * smlibpy sidecar 后端（测试/内部开关，默认仍是 legacy，直到验收通过）。
 */
public final class GeometryRuntime {

    private static final ModelGeometryBackend LEGACY = new LegacyGeometryBackend();
    private static volatile ModelGeometryBackend backend = LEGACY;

    private GeometryRuntime() {
    }

    public static ModelGeometryBackend backend() {
        return backend;
    }

    /** 仅供测试/后续阶段切换后端；传回 {@link #legacy()} 可恢复。 */
    public static void install(final ModelGeometryBackend next) {
        backend = Objects.requireNonNull(next, "next");
    }

    public static ModelGeometryBackend legacy() {
        return LEGACY;
    }
}
